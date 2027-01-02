package com.mgba.emulator

import android.app.Activity
import android.content.Context
import android.widget.Toast

/**
 * メニューから出す「スキン（本体の枠）」の中身（歯車メニュー・ゲーム個別メニュー・
 * ゲーム中のメニューで共用し、複製を持たない）。
 *   歯車側（showGlobal）: 設定にあるスキンの項目を全て出す
 *     （GB・GBC の枠／GBA の枠／探してダウンロード／ファイルから読み込む／
 *       フォルダから読み込む／読み込んだスキンを消す。設定画面の shellGb・shellGba・
 *       shellBrowse・shellImport・shellImportFolder・shellDelete と同じ動き）
 *   個別側（showForGame）: そのゲーム専用の選択（そのゲームの設定に保存。
 *     無ければ全体の選択に従う）と、探してダウンロードを出す
 * ファイル・フォルダ選びだけは、呼び出し側の画面に登録したランチャーが要るので引数で受け取る。
 */
object SkinMenu {

    /** 歯車メニューの「スキン」：設定のスキン項目を全て */
    fun showGlobal(activity: Activity, pickFile: () -> Unit, pickFolder: () -> Unit, onChanged: () -> Unit = {}) {
        val items = ArrayList<Pair<String, () -> Unit>>()
        items += activity.getString(R.string.pg_shellGb_title) to { ShellPicker.show(activity, false, { onChanged() }) }
        items += activity.getString(R.string.pg_shellGba_title) to { ShellPicker.show(activity, true, { onChanged() }) }
        items += activity.getString(R.string.pg_shellBrowse_title) to { SkinBrowserActivity.open(activity) }
        items += activity.getString(R.string.pg_shellImport_title) to { pickFile() }
        items += activity.getString(R.string.pg_shellImportFolder_title) to { pickFolder() }
        items += activity.getString(R.string.pg_shellDelete_title) to { showDelete(activity, onChanged) }
        PadDialog(activity)
            .setTitle(R.string.menu_shell)
            .setItems(items.map { it.first }.toTypedArray()) { _, which -> items[which].second() }
            .show()
    }

    /**
     * ゲーム個別メニューの「スキン」：そのゲーム専用の選択とダウンロード。
     * 選択は ShellPicker にそのゲームの設定を渡して行い、先頭の「全体の設定を使う」で
     * 個別の選択を無しに戻せる。ダウンロード（探す）で読み込んだスキンは、
     * 今までどおり全体の選択になる（SkinBrowserActivity 側の従来の動き）
     */
    fun showForGame(activity: Activity, store: RomStore, entry: RomStore.RomEntry, onChanged: () -> Unit = {}) {
        val gba = Library.platformOf(store, entry) == 0
        val items = ArrayList<Pair<String, () -> Unit>>()
        items += activity.getString(if (gba) R.string.pg_shellGba_title else R.string.pg_shellGb_title) to {
            ShellPicker.show(activity, gba, GameConfig.gamePrefs(activity, store, entry.name), true, { onChanged() })
        }
        items += activity.getString(R.string.pg_shellBrowse_title) to { SkinBrowserActivity.open(activity) }
        PadDialog(activity)
            .setTitle(R.string.menu_shell)
            .setItems(items.map { it.first }.toTypedArray()) { _, which -> items[which].second() }
            .show()
    }

    /** ファイル・フォルダから読み込む（設定画面の importShell と同じ流れ：読み込めたらすぐ全体の選択にする） */
    fun import(activity: Activity, work: (Context) -> ShellImport.Result, onDone: () -> Unit = {}) {
        val ctx = activity.applicationContext
        Toast.makeText(activity, R.string.shell_importing, Toast.LENGTH_SHORT).show()
        Thread {
            val r = runCatching { work(ctx) }.getOrDefault(ShellImport.Result(null, null, R.string.shell_import_failed))
            activity.runOnUiThread {
                if (activity.isFinishing || activity.isDestroyed) return@runOnUiThread
                if (r.id == null) {
                    Toast.makeText(activity, r.error ?: R.string.shell_import_failed, Toast.LENGTH_LONG).show()
                    return@runOnUiThread
                }
                ShellImport.useImported(ctx, r.id)
                Toast.makeText(activity, activity.getString(R.string.shell_imported, r.name ?: ""), Toast.LENGTH_LONG).show()
                onDone()
            }
        }.apply { isDaemon = true }.start()
    }

    /**
     * 読み込んだスキンを消す（設定画面の shellDelete と同じ：全体の選択が消したものなら外す。
     * ゲームごとの選択が消したものを指していても、Shell.effectiveId が全体へ落とすので触らない）
     */
    fun showDelete(activity: Activity, onChanged: () -> Unit = {}, onDismissed: () -> Unit = {}) {
        val list = Shell.imported(activity)
        if (list.isEmpty()) {
            Toast.makeText(activity, R.string.shell_none_imported, Toast.LENGTH_SHORT).show()
            onDismissed()
            return
        }
        val d = PadDialog(activity)
            .setTitle(R.string.pg_shellDelete_title)
            .setItems(list.map { it.second }.toTypedArray()) { _, which ->
                val id = list[which].first
                Shell.delete(activity, id)
                val prefs = GameConfig.globalPrefs(activity)
                val e = prefs.edit()
                for (gba in listOf(false, true)) if (runCatching { prefs.getString(Shell.prefKey(gba), "") }.getOrDefault("") == id) e.putString(Shell.prefKey(gba), "")
                e.apply()
                onChanged()
            }
            .create()
        d.setOnDismissListener { onDismissed() }
        d.show()
    }
}
