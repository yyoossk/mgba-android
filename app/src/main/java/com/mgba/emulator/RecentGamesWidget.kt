package com.mgba.emulator

import android.app.PendingIntent
import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProvider
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.widget.RemoteViews
import android.widget.RemoteViewsService

/**
 * ホーム画面ウィジェット：ゲームを並べ、押すとそのゲームがすぐ始まる。
 *   表示モードは2つ（全ウィジェット共通の1つの値。設定 → 画面・UI の「ホーム画面ウィジェットの表示」と、
 *   配置時の設定画面（WidgetConfigActivity）が同じ保存先・同じ鍵を読み書きする）：
 *     recent    ＝ 最近遊んだゲームを新しい順（並び順は一覧の「最近遊んだ順」と同じ最終プレイ日時）
 *     favorites ＝ お気に入りを、ライブラリのお気に入り表示と同じ並びで
 *   起動の Intent はホーム画面ショートカットと全く同じもの（GameShortcuts.intent）を使うので、
 *   押したあとの動き（ROM が無ければ知らせる等）もショートカットと同一になる。
 *   一覧の更新は、ゲームが始まったとき（EmulatorActivity が markPlayed した直後）と、
 *   お気に入りの付け外し・並び替えのときに refresh で知らせる。
 */
class RecentGamesWidget : AppWidgetProvider() {
    override fun onUpdate(context: Context, manager: AppWidgetManager, appWidgetIds: IntArray) {
        for (id in appWidgetIds) manager.updateAppWidget(id, views(context, id))
    }

    companion object {
        const val MODE_RECENT = "recent"
        const val MODE_FAVORITES = "favorites"

        /** 表示モードの保存鍵（設定の ListPreference「widgetMode」と同じ。保存先も同じ prefs_v2） */
        const val KEY_MODE = "widgetMode"

        /** 今の表示モード（全ウィジェット共通。未設定なら最近遊んだ順。保存値の型が違っても落ちないよう受けて読む） */
        fun mode(context: Context): String =
            runCatching { GameConfig.globalPrefs(context).getString(KEY_MODE, MODE_RECENT) }.getOrNull() ?: MODE_RECENT

        /** 表示モードを保存する（配置時の設定画面から使う。設定の ListPreference と同じ場所へ書く） */
        fun setMode(context: Context, mode: String) {
            GameConfig.globalPrefs(context).edit().putString(KEY_MODE, mode).apply()
        }

        /** ウィジェットの RemoteViews（一覧の中身は RecentWidgetService が作る） */
        fun views(context: Context, appWidgetId: Int): RemoteViews {
            val v = RemoteViews(context.packageName, R.layout.widget_recent)
            // 見出しと空表示はモードで切り替える（一覧の中身は RecentWidgetFactory がモードで分ける）
            if (mode(context) == MODE_FAVORITES) {
                v.setTextViewText(R.id.widget_title, context.getString(R.string.widget_favorites_title))
                v.setTextViewText(R.id.widget_empty, context.getString(R.string.widget_favorites_empty))
            } else {
                v.setTextViewText(R.id.widget_title, context.getString(R.string.widget_recent_label))
                v.setTextViewText(R.id.widget_empty, context.getString(R.string.widget_recent_empty))
            }
            val svc = Intent(context, RecentWidgetService::class.java).apply {
                putExtra(AppWidgetManager.EXTRA_APPWIDGET_ID, appWidgetId)
                // ウィジェットごとに別のサービスとして扱われるよう、行き先を ID で分ける
                data = Uri.parse("mgba://recent-widget/$appWidgetId")
            }
            v.setRemoteAdapter(R.id.widget_list, svc)
            v.setEmptyView(R.id.widget_list, R.id.widget_empty)
            // 行を押したときの土台（行ごとに ROM 名だけ差し替える。作りはショートカットと同一）
            val template = GameShortcuts.intent(context, "")
            val pi = PendingIntent.getActivity(
                context, appWidgetId, template,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_MUTABLE,
            )
            v.setPendingIntentTemplate(R.id.widget_list, pi)
            // 見出しを押すとアプリを開く
            val open = Intent(context, MainActivity::class.java).apply {
                action = Intent.ACTION_MAIN
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            v.setOnClickPendingIntent(
                R.id.widget_title,
                PendingIntent.getActivity(context, appWidgetId, open, PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE),
            )
            return v
        }

        /** 遊んだ履歴が変わったときに呼ぶ（一覧の並び直しと、空表示の切り替え） */
        fun refresh(context: Context) {
            runCatching {
                val mgr = AppWidgetManager.getInstance(context)
                val ids = mgr.getAppWidgetIds(ComponentName(context, RecentGamesWidget::class.java))
                if (ids.isEmpty()) return
                for (id in ids) mgr.updateAppWidget(id, views(context, id))
                mgr.notifyAppWidgetViewDataChanged(ids, R.id.widget_list)
            }
        }
    }
}

/** ウィジェットの一覧の中身を作るサービス */
class RecentWidgetService : RemoteViewsService() {
    override fun onGetViewFactory(intent: Intent): RemoteViewsFactory = RecentWidgetFactory(applicationContext)
}

private class RecentWidgetFactory(private val context: Context) : RemoteViewsService.RemoteViewsFactory {
    private var entries: List<RomStore.RomEntry> = emptyList()
    private lateinit var store: RomStore

    override fun onCreate() {
        store = RomStore(context)
    }

    override fun onDataSetChanged() {
        // 隠したゲームはどちらのモードでも出さない（ライブラリの表示と同じ。データには触らない）
        val lib = Library.prefs(context)
        val hidden = Library.hidden(lib)
        entries = if (RecentGamesWidget.mode(context) == RecentGamesWidget.MODE_FAVORITES) {
            // お気に入りを、ライブラリのお気に入り表示と全く同じ並び（絞り込み＋並べ替え＋お気に入りの専用順序）で
            val fav = Library.favorites(lib)
            Library.sortedEntries(store, lib, store.listRoms().filter { it.name in fav && it.name !in hidden }).take(MAX_ITEMS)
        } else {
            // 一覧と同じ並び（最終プレイ日時の新しい順）から、遊んだことのあるものだけ
            store.listRoms().filter { store.lastPlayed(it.name) > 0 && it.name !in hidden }.take(MAX_ITEMS)
        }
    }

    override fun onDestroy() {
        entries = emptyList()
    }

    override fun getCount(): Int = entries.size

    /** 行の画像（一覧と同じ順：ボックスアート → 自分で選んだラベル → ラベル → 画面写真）。
     * 候補1つの自動保存で付いた「自分で選んだラベル」は、選んだラベルとして扱わない（カートリッジ表示と同じ） */
    private fun artFile(name: String): java.io.File? {
        val box = BoxArt.file(store, name)
        if (box.exists()) return box
        val userLabel = BoxArt.labelUserFile(store, name)
        if (userLabel.exists() && !RepoArt.isAutoPickedLabel(context, store, name)) return userLabel
        val label = BoxArt.labelFile(store, name)
        if (label.exists()) return label
        val shot = store.thumbFile(name)
        if (shot.exists()) return shot
        return null
    }

    override fun getViewAt(position: Int): RemoteViews {
        val e = entries[position]
        val v = RemoteViews(context.packageName, R.layout.widget_recent_item)
        v.setTextViewText(R.id.widget_name, store.displayTitleNoExt(e.name))
        val px = (56 * context.resources.displayMetrics.density).toInt()
        val bmp = artFile(e.name)?.let { runCatching { BoxArt.thumb(it, px) }.getOrNull() }
        if (bmp != null) v.setImageViewBitmap(R.id.widget_thumb, bmp)
        else v.setImageViewResource(R.id.widget_thumb, R.drawable.ic_no_boxart)
        // 土台の Intent に ROM 名を差し込む（ショートカットの行き先と同一になる）
        v.setOnClickFillInIntent(R.id.widget_row, Intent().putExtra(GameShortcuts.EXTRA_ROM_NAME, e.name))
        return v
    }

    override fun getLoadingView(): RemoteViews? = null

    override fun getViewTypeCount(): Int = 1

    override fun getItemId(position: Int): Long = position.toLong()

    override fun hasStableIds(): Boolean = false

    companion object {
        private const val MAX_ITEMS = 50
    }
}
