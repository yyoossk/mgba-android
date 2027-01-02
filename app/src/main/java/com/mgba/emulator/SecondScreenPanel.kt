package com.mgba.emulator

import android.app.Presentation
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.SharedPreferences
import android.content.res.ColorStateList
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.StateListDrawable
import android.hardware.display.DisplayManager
import android.os.BatteryManager
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.text.StaticLayout
import android.text.TextPaint
import android.util.TypedValue
import android.view.Display
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.view.ViewGroup
import android.widget.Button
import android.widget.FrameLayout
import android.widget.HorizontalScrollView
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.SeekBar
import android.widget.Switch
import android.widget.TextView
import androidx.appcompat.app.AppCompatActivity
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * パネルの出し方（項目・長押し・列・ボタンの大きさ・モード・自動で暗くする・表示位置）。
 * 1 つでも変わればパネルを作り直すので、まとめて data class で持つ
 */
data class PanelConfig(
    val items: List<KeyMap.Action>,
    val longPress: Map<KeyMap.Action, KeyMap.Action>,
    val cols: Int,
    val btnScale: Float,
    val padMode: Boolean,
    val dimMinutes: Int,
    val pos: String, // "top" / "center" / "bottom"
    /** このゲームで使えるコンパニオンの選択肢（データがある種類と取り込んだ分だけ。
     * 空なら「コンパニオン」項目自体を出さない） */
    val companionChoices: List<CompanionChoice.ChoiceItem> = emptyList(),
    /** 今のコンパニオンの選択（choice.txt の値。"" = 未選択で自動） */
    val companionChoice: String = "",
)

/** ステートスロット 1 つの情報（パネルのステートページ用。画面側が RomStore から作る） */
class PanelSlot(
    val slot: Int,
    val exists: Boolean,
    val name: String?,
    val locked: Boolean,
    val modified: Long,
    val thumbPath: String?,
)

/** チート 1 組（パネルのチートページ用。並びはチートファイル＝モデルの順） */
class PanelCheat(val name: String, val enabled: Boolean)

/** クイック設定 1 行（押すと画面側が切り替えて、ページを作り直す） */
class PanelQuickSetting(val id: String, val label: String, val value: String)

/**
 * パネルが画面側（EmulatorActivity）から受け取る窓口のまとめ。
 * 実行・保存・設定の変更は全て画面側の既存の経路にそのまま渡す（パネル側に別の実装は持たない）
 */
class PanelLinks(
    /** ボタンの実行口。EmulatorActivity の runAction（機能の割り当てと同じ実行路） */
    val onAction: (KeyMap.Action, Boolean, Boolean) -> Unit,
    /** 状態表示：ゲームの題名 */
    val gameTitle: () -> String,
    /** 状態表示：この起動で遊んだ時間（ms） */
    val sessionPlayMs: () -> Long,
    /** ステートページ：スロットの一覧 */
    val slots: () -> List<PanelSlot>,
    /** ステートページ：指紋照合用の安い印（.ssnames／.sslocks の更新時刻・長さ。中身は読まない。
     * チートページの cheatsStamp と同じ流儀）。渡されなければ空文字で、その場合も画面側の
     * slots() は RomStore の印控えにより、印が変わらない間は書き添えの中身を読まない */
    val slotsStamp: () -> String = { "" },
    /** ステートページ：タップ＝ロード（画面側の loadSlot） */
    val onSlotLoad: (Int) -> Unit,
    /** ステートページ：長押し＝セーブ（画面側の saveSlot。ロックの拒否・履歴の取り込みもそちら） */
    val onSlotSave: (Int) -> Unit,
    /** 情報ページ：今のゲームのメモ */
    val memo: () -> String,
    /** チートページ：全体スイッチ（マスター）がオンか */
    val cheatsMaster: () -> Boolean,
    /** チートページ：全体スイッチ（マスター）の書き換え（画面側が保存と読み直しまで行う） */
    val onCheatsMaster: (Boolean) -> Unit,
    /** チートページ：チートの一覧（モデルの順） */
    val cheats: () -> List<PanelCheat>,
    /** チートページ：指紋照合用の安い印（ファイルの更新時刻・長さ。中身は読まない） */
    val cheatsStamp: () -> String,
    /** チートページ：オン・オフの切り替え（画面側が CheatFile の保存と読み直しまで行う） */
    val onCheatToggle: (Int, Boolean) -> Unit,
    /** クイック設定ページ：行の一覧 */
    val quickSettings: () -> List<PanelQuickSetting>,
    /** クイック設定ページ：行を押したとき（画面側が設定を書き換えて反映する） */
    val onQuickSetting: (String) -> Unit,
    /** 情報ページ：ゲーム画面の明るさ（0..1。-1 = 端末の設定どおり） */
    val brightness: () -> Float,
    /** 情報ページ：明るさの変更（ゲームのウィンドウにその場で効く） */
    val onBrightness: (Float) -> Unit,
    /** 情報ページ：メディア音量の今の段階と最大 */
    val volume: () -> Int,
    val volumeMax: () -> Int,
    /** 情報ページ：音量の変更 */
    val onVolume: (Int) -> Unit,
    /** モード切り替え（true = タッチコントローラー）。設定への記録と作り直しは画面側 */
    val onModeChange: (Boolean) -> Unit,
    /** タッチコントローラーの実体（GamepadView）を作ったときに画面側へ渡す（配線と見た目の反映は画面側） */
    val wirePad: (GamepadView) -> Unit,
    /** タッチコントローラーが消えたとき */
    val padGone: () -> Unit,
    /** タッチコントローラーで何か押され続けているか（自動で暗くするのを待たせるため） */
    val padHeld: () -> Boolean,
    /** コンパニオン表示の状態："map" / "pack" / "daisy" / null（通常のパネル） */
    val companionMode: () -> String?,
    /** コンパニオン表示の切り替え（null で通常のパネルへ戻る） */
    val onCompanionMode: (String?) -> Unit,
    /** コンパニオンの選択肢を選んだとき（画面側が選択の保存・準備し直し・表示までを行う） */
    val onCompanionSelect: (CompanionChoice.ChoiceItem) -> Unit,
    /** コンパニオン表示中の定期処理（マップのアニメ進行・パックの tick・確認キーの受け取り） */
    val companionTick: () -> Unit,
    /** マップ表示：今出すフレームの画像 */
    val mapBitmap: () -> android.graphics.Bitmap?,
    /** マップ表示のタップ：ページ送り／見え方の切り替え（GEN-14 トグル） */
    val mapToggle: () -> Unit,
    /** パック表示：画面側が持つパックの View（付け替えはパネル側） */
    val packView: () -> View?,
    /** デイジー表示：画面側が持つ PokeDaisy 型の View（付け替えはパネル側） */
    val daisyView: () -> View?,
    /** パネルを出す画面が無くなったとき（表示していた画面が消えた・外れた）。
     * 表示先が無いままではコンパニオン機構（第2コア・Lua・裏スレッド）を止める
     * 経路が無いため、画面側はこれを受けて止める。渡さなければ何もしない */
    val onDisplayGone: () -> Unit = {},
    /** パネルを出す画面が戻ったとき（無くなった後に再び出せた）。
     * 画面側はコンパニオンの準備し直しができる。渡さなければ何もしない */
    val onDisplayBack: () -> Unit = {},
)

/**
 * 2 つ目の画面（本体の 2 画面機の下の画面・外部の画面）に出すクイック操作のパネル。
 *
 * ゲームは手元の画面のまま、もう一方の画面に操作のパネルを出す。
 * 機種名での判定は一切しない：Android が見せているプレゼンテーション用の画面があるかどうかだけで決める。
 * どちらの画面がメインかは機種で違うので、自分（ゲーム）の画面と、外部ディスプレイ機能が
 * ゲームを映している画面は避け、残りから選ぶ。設定で画面を指定したときはそれを優先する。
 * 画面が無くなったら自動で閉じる。設定がオフ・画面が無いときは一切何もしない。
 * 開いていたページとロックの状態はここで持つ（パネルを作り直しても引き継がれる）。
 */
class SecondScreenPanel(
    private val activity: AppCompatActivity,
    /** 設定で選んだ画面の ID。-1 は自動 */
    private val chosenDisplayId: () -> Int,
    /** パネルの出し方（設定から毎回読み直す） */
    private val panelConfig: () -> PanelConfig,
    /** 外部ディスプレイ機能がゲームを映している画面の ID（避ける）。使っていなければ -1 */
    private val busyDisplayId: () -> Int,
    private val links: PanelLinks,
    /** 最後に開いていたページ（記録の読み）。初めては 0（クイック操作） */
    private val initialPage: () -> Int,
    /** ページが変わったときの記録 */
    private val onPageChange: (Int) -> Unit,
    /** パネルの操作を受け付けない状態か（ゲーム中のメニュー・前面でない間。画面側の門番） */
    private val panelBlocked: () -> Boolean,
) : DisplayManager.DisplayListener {
    private val dm = activity.getSystemService(DisplayManager::class.java)
    private var presentation: PanelPresentation? = null
    private var shownDisplayId = -1
    private var shownConfig: PanelConfig? = null
    private var page = -1 // -1 = まだ記録を読んでいない
    /** パネルのロック（この起動の間だけ。記録には残さない） */
    var locked = false
    /** コンパニオン表示の状態："map" / "pack" / null（この起動の間だけ） */
    var companionMode: String? = null
    /** コンパニオン選択肢のページを出しているか（パネルを作り直しても引き継ぐ。ページ・ロックと同じ） */
    var chooserShown = false
    /** 表示中のページのスクロール位置（パネルを作り直しても引き継ぐ） */
    var pageScrollY = 0
    /** 出す画面が無くなっている間か（消失と復帰を 1 回ずつだけ画面側へ知らせるため） */
    private var displayGone = false

    fun start() {
        dm?.registerDisplayListener(this, Handler(Looper.getMainLooper()))
        update()
    }

    fun stop() {
        dm?.unregisterDisplayListener(this)
        dismiss()
    }

    /** 設定（出す画面・項目・出し方）が変わったときに呼び直す */
    fun refresh() = update()

    /** いまパネルを出している画面の ID（出していなければ -1） */
    fun activeDisplayId(): Int = presentation?.display?.displayId ?: -1

    /** コンパニオン表示を開く（画面側のコンパニオン選択処理から呼ばれる） */
    fun openCompanion(kind: String) {
        companionMode = kind
        // 開いたことも閉じたときと同じ受け口へ知らせる（ネイティブ側が
        // 「開いている間だけ取り込む」判定に使う）
        links.onCompanionMode(kind)
        presentation?.refreshCompanion()
    }

    /** 押下中のパネル操作を全部離す（画面が前面を離れたときに画面側から呼ばれる） */
    fun releaseHeldInputs() { presentation?.releaseHeldInputs() }

    /** コンパニオン表示を閉じて通常のパネルへ戻す（上の画面のゲーム中のメニューから呼ばれる） */
    fun closeCompanion() {
        companionMode = null
        // 他の閉じる経路と同じく画面側へ通知し、ネイティブのコンパニオン機構も止めてもらう
        links.onCompanionMode(null)
        presentation?.refreshCompanion()
    }

    private fun currentPage(): Int {
        if (page < 0) page = initialPage().coerceIn(0, PanelPresentation.PAGE_COUNT - 1)
        return page
    }

    private fun ownDisplayId(): Int =
        (if (Build.VERSION.SDK_INT >= 30) activity.display else activity.windowManager.defaultDisplay)?.displayId
            ?: Display.DEFAULT_DISPLAY

    private fun pickDisplay(): Display? {
        val all = dm?.getDisplays(DisplayManager.DISPLAY_CATEGORY_PRESENTATION) ?: return null
        val mine = ownDisplayId()
        val busy = busyDisplayId()
        val candidates = all.filter { it.displayId != mine && it.displayId != busy }
        val chosen = chosenDisplayId()
        if (chosen >= 0) candidates.firstOrNull { it.displayId == chosen }?.let { return it }
        // 今出している画面が候補に残っている間はそちらを優先する。候補の先頭は
        // システムの優先順で決まるため、新しい画面を挿すと並びが変わり、表示先が
        // 外部画面と入れ替わる余地がある（設定で選んだ画面がある場合は上の分岐で
        // 既に決まっているので、そちらが優先）
        if (shownDisplayId >= 0) candidates.firstOrNull { it.displayId == shownDisplayId }?.let { return it }
        return candidates.firstOrNull()
    }

    private fun update() {
        val cfg = panelConfig()
        // コントローラーモードでは項目が空でも出す。それ以外は、項目が無ければ出さない（従来どおり）
        val d = if (cfg.padMode || cfg.items.isNotEmpty()) pickDisplay() else null
        if (d == null) {
            // 出していた画面が無くなったときは、画面側へ 1 回だけ知らせる
            // （表示先が無いままコンパニオン機構が動き続けないように、止めるのは画面側）
            val wasShown = presentation != null
            dismiss()
            if (wasShown && !displayGone) {
                displayGone = true
                links.onDisplayGone()
            }
            return
        }
        if (shownDisplayId == d.displayId && shownConfig == cfg) {
            // パネル自体は作り直さないが、開いているページの表示は実状態に合わせ直す
            // （上の画面で変えた内容が、パネルを開いたままでは古いままになるため）
            presentation?.syncPageWithState()
            return
        }
        // 作り直しで前の表示を閉じる場合は、その有無を控えておく
        // （生成・表示に失敗した経路でも「表示先が無くなった」を知らせるため）
        val wasShown = presentation != null
        dismiss()
        shownDisplayId = d.displayId
        shownConfig = cfg
        val created = runCatching {
            PanelPresentation(
                activity, d, cfg, links,
                getPage = { currentPage() },
                setPage = { p -> page = p; onPageChange(p) },
                isLocked = { locked },
                setLocked = { locked = it },
                getCompanionMode = { companionMode },
                setCompanionMode = { m -> companionMode = m },
                isBlocked = panelBlocked,
                getChooserShown = { chooserShown },
                setChooserShown = { chooserShown = it },
                getScrollY = { pageScrollY },
                setScrollY = { pageScrollY = it },
            )
        }.getOrElse {
            shownDisplayId = -1
            shownConfig = null
            // 生成に失敗した経路でも、前の表示があった場合は通常経路（出す画面が
            // 無くなった場合）と同じく「表示先が無くなった」を1回だけ知らせる。
            // 知らせないと、表示先が無いままコンパニオン機構が動き続ける
            if (wasShown && !displayGone) {
                displayGone = true
                links.onDisplayGone()
            }
            return
        }
        presentation = created
        runCatching { created.show() }.onFailure {
            // 表示に失敗したときも閉じる（onCreate まで進んでいた場合の受け手・タイマーの後片付けを onStop にやらせる）
            runCatching { created.dismiss() }
            if (presentation === created) presentation = null
            shownDisplayId = -1
            shownConfig = null
            // 表示に失敗した経路でも、前の表示があった場合は同じく1回だけ知らせる
            if (wasShown && !displayGone) {
                displayGone = true
                links.onDisplayGone()
            }
        }
        // 画面が無くなっていた間の後に再び出せたら、画面側へ知らせる
        // （止めてあったコンパニオン機構を準備し直せるように）
        if (presentation === created && displayGone) {
            displayGone = false
            links.onDisplayBack()
        }
    }

    private fun dismiss() {
        presentation?.let { runCatching { it.dismiss() } }
        presentation = null
        shownDisplayId = -1
        shownConfig = null
    }

    override fun onDisplayAdded(displayId: Int) = update()
    override fun onDisplayRemoved(displayId: Int) = update()
    override fun onDisplayChanged(displayId: Int) = update()
}

/** パネル本体。状態表示の帯＋ページ（クイック操作／ステート／チート／クイック設定／情報）、またはタッチコントローラー */
private class PanelPresentation(
    context: Context, display: Display,
    private val cfg: PanelConfig,
    private val links: PanelLinks,
    private val getPage: () -> Int,
    private val setPage: (Int) -> Unit,
    private val isLocked: () -> Boolean,
    private val setLocked: (Boolean) -> Unit,
    private val getCompanionMode: () -> String?,
    private val setCompanionMode: (String?) -> Unit,
    /** パネルの操作を受け付けない状態か（ゲーム中のメニュー・前面でない間。画面側の門番） */
    private val isBlocked: () -> Boolean,
    private val getChooserShown: () -> Boolean,
    private val setChooserShown: (Boolean) -> Unit,
    private val getScrollY: () -> Int,
    private val setScrollY: (Int) -> Unit,
) : Presentation(context, display) {
    private val handler = Handler(Looper.getMainLooper())
    private val longMs = ViewConfiguration.getLongPressTimeout().toLong()

    private var titleTv: TextView? = null
    private var playTv: TextView? = null
    private var battView: BatteryView? = null
    private var clockTv: TextView? = null
    private var tabBtns: List<Button> = emptyList()
    /** 「コンパニオン」項目のボタン（使えるコンパニオンがあるゲームのときだけ、クイック操作の右横に出す） */
    private var companionBtn: Button? = null
    /** 状態表示の帯（コンパニオンの全画面表示中は隠す） */
    private var statusBar: View? = null
    /** コンパニオンの選択肢のページを出しているか（実体は外側で持つ。パネルを作り直しても引き継がれる） */
    private var chooserShown: Boolean
        get() = getChooserShown()
        set(v) = setChooserShown(v)
    /** いま表示しているページ（同じページの作り直しか、ページの切り替えかを見分けるため） */
    private var shownPage = -1
    private var tabScroll: HorizontalScrollView? = null
    private var lockBtn: Button? = null
    private var lockBtnBg: android.graphics.drawable.Drawable? = null
    private var pageHolder: FrameLayout? = null
    /** コンパニオン表示（マップ/パック）の置き場所。ページの上に重ね、ロックの覆いより下 */
    private var companionHolder: FrameLayout? = null
    /** パネルの土台の列（コンパニオンの全画面表示中は余白を無くし、下画面いっぱいに使う） */
    private var panelCol: LinearLayout? = null
    private var companionMapImage: ImageView? = null
    /** 画面側から受け取って付けているパックの View（閉じるときに外す） */
    private var attachedPackView: View? = null
    /** 画面側から受け取って付けているデイジーの View（閉じるときに外す） */
    private var attachedDaisyView: View? = null
    private val companionTicker = object : Runnable {
        override fun run() {
            if (getCompanionMode() == null) return
            links.companionTick()
            if (getCompanionMode() == "map") companionMapImage?.setImageBitmap(links.mapBitmap())
            handler.postDelayed(this, 150)
        }
    }
    private var lockOverlay: View? = null
    private var dimOverlay: View? = null
    private var dimmed = false
    private var padView: GamepadView? = null
    private var brightBar: SeekBar? = null
    private var volBar: SeekBar? = null
    private var brightTracking = false
    private var volTracking = false
    private var battLevel = -1
    private var battCharging = false
    /** スロット画像の控え（パス → 更新時刻と読み込み済み画像）。ページを作り直すたびの読み直しを避ける */
    private val thumbCache = HashMap<String, Pair<Long, android.graphics.Bitmap>>()
    /** いま押し続けている操作と、その操作を押しているボタンの数（ロックしたときに離すため）。
     * 同じ操作が 2 つのボタンに割り当たることがある（タップと長押し、長押しどうし）ため、
     * 操作単位の有無ではなく数で管理する：最後のボタンが離れたときだけ「離した」を送る */
    private val pressedActions = HashMap<KeyMap.Action, Int>()
    /** 長押し判定待ちの処理（閉じるときに取り消すため） */
    private val pendingLongs = HashSet<Runnable>()
    /** ロックが付いた回数（押下の途中でロックが付いたかを見分けるため） */
    private var lockEpoch = 0
    /** 画面側の門番（isBlocked）が閉じた回数（押下が門番を跨いだかを見分けるため）。
     * ロックの lockEpoch と同じ考え方だが、門番は画面側の状態で、付け外しの知らせは
     * パネル側へ来ない。そのため押下の間だけ見張り（gateWatch）が状態を読み、
     * 閉じるたびに世代を進める */
    private var gateEpoch = 0
    /** 見張りが直近に観測した門番の状態（閉じている = true） */
    private var gateClosedSeen = false
    /** 見張りの対象になっている押下の数（0 になったら見張りは自分で止まる） */
    private var gateWatchCount = 0
    /** 見張りの処理が予約済みか */
    private var gateWatchRunning = false
    private val gateWatch = object : Runnable {
        override fun run() {
            sampleGate()
            if (gateWatchCount > 0) handler.postDelayed(this, 50)
            else gateWatchRunning = false
        }
    }

    /** 門番の今の状態を読み、開→閉の変わり目で世代を進める */
    private fun sampleGate() {
        val closed = isBlocked()
        if (closed && !gateClosedSeen) gateEpoch++
        gateClosedSeen = closed
    }

    /** 押下の開始。門番の見張りを始め、その時点の世代を返す（離したときの照合用） */
    private fun beginGateWatch(): Int {
        sampleGate()
        gateWatchCount++
        if (!gateWatchRunning) {
            gateWatchRunning = true
            handler.postDelayed(gateWatch, 50)
        }
        return gateEpoch
    }

    /** 押下の終了。見張りの対象から外す */
    private fun endGateWatch() {
        if (gateWatchCount > 0) gateWatchCount--
    }

    /**
     * 行・スイッチ・素のクリック式の操作用の押下の門番。クリック・長押し・
     * スイッチの切り替わりは「離した時点（長押しは判定時刻）」に届くため、
     * 押下開始時点の門番とロックの状態をここで控え、発火側が照合できるようにする。
     * 戻り値は発火してよいかの判定で、押下開始時点で閉じていた押下と、
     * 押下の間に門番が閉じた押下、押下の間にロックが付け外しされた押下は false
     * （クイック操作のボタンと同じ作法）。
     * タッチ自体は消費しない（行のクリック・スイッチの既定処理はそのまま通す）。
     * gateOnly の場合は、押下開始時点で閉じていたかの判定を門番だけにする
     * （ロック中も押せることが決まりのボタン用：ロックボタンとパッドモードの
     * 「パネルへ戻る」。ロックを跨いだかどうかは世代の照合で見分ける）
     */
    private fun pressGateGuard(view: View, gateOnly: Boolean = false): () -> Boolean {
        var downEpoch = -1
        var downLockEpoch = -1
        var downBlocked = false
        var watching = false
        view.setOnTouchListener { _, e ->
            when (e.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    downEpoch = beginGateWatch()
                    downLockEpoch = lockEpoch
                    downBlocked = if (gateOnly) isBlocked() else opBlocked()
                    watching = true
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    if (watching) {
                        endGateWatch()
                        watching = false
                    }
                }
            }
            false
        }
        return { !downBlocked && gateEpoch == downEpoch && lockEpoch == downLockEpoch }
    }

    /** 操作を受け付けない状態か（ロック中、または画面側の門番が閉じている間） */
    private fun opBlocked(): Boolean = isLocked() || isBlocked()
    /** 表示中のページの材料（スロット・チート・クイック設定の実状態と、情報ページのメモ）の指紋。
     * ページは作った時点の写しで組み立てるため、上の画面で内容が変わっても
     * 作り直すまでは古いままになる。作った時点の指紋と実状態の指紋が食い違えば
     * 開いたまま作り直して合わせる（作り直しでは見ている位置を引き継ぐ） */
    private var shownPageSig: String? = null
    /** ページの合わせ直しを予約済みか（重ねて予約しないため） */
    private var pageSyncQueued = false
    /** 開いているページの材料を定期的に実状態と照らす処理（対象ページ以外では何もしない） */
    private val pageSyncRunnable = object : Runnable {
        override fun run() {
            syncPageWithState()
            handler.postDelayed(this, 2_000)
        }
    }

    private val ticker = object : Runnable {
        override fun run() {
            updateStatus()
            // 時計（HH:mm）とプレイ時間はどちらも分単位の表示なので、次に起きるのは
            // 次の分の境目の直後に合わせる（従来の 10 秒ごとの起床はやめ、1 分に 1 回にする）。
            // バッテリーは ACTION_BATTERY_CHANGED の放送で即時に受けるので、
            // ここの間隔を伸ばしても残量表示の新しさは変わらない
            val now = System.currentTimeMillis()
            handler.postDelayed(this, 60_000L - (now % 60_000L) + 100L)
        }
    }
    /** 情報ページのスライダーの合わせ直し専用の処理。ticker は分単位の表示に合わせて
     * 1 分間隔のため、音量キー等で変わった実値へスライダーの表示が追いつくのが
     * 最大で約 1 分遅れる。合わせ直しだけは情報ページを開いている間は
     * 短い間隔で別に回す（時計・プレイ時間の間隔は ticker のまま変えない） */
    private val sliderSyncRunnable = object : Runnable {
        override fun run() {
            if (shownPage == 4) syncSliders()
            handler.postDelayed(this, 2_000)
        }
    }
    private val dimRunnable = object : Runnable {
        override fun run() {
            // 何かを押し続けている間は暗くしない（少し待って確かめ直す）
            if (pressedActions.isNotEmpty() || links.padHeld()) handler.postDelayed(this, 5_000)
            else setDimmed(true)
        }
    }
    private val battReceiver = object : BroadcastReceiver() {
        override fun onReceive(c: Context?, intent: Intent?) {
            readBattery(intent)
            updateStatus()
        }
    }

    private fun px(v: Int): Int = (v * context.resources.displayMetrics.density).toInt()

    // ---------- 見た目（アプリの他のメニューと同じ、Material3 の暗い面＋ブランド色） ----------
    // 面の色はダイアログ面（#2B2930）や夜の専用色（dialog_accent #CDBFF5）と揃えてある。
    // 以前は素の Button（端末標準の薄いグレー）だったため、黒背景に浮いて見えた
    private val colorBg = Color.rgb(20, 18, 24) // #141218（Material3 の暗い面）
    private val colorBtn = Color.rgb(43, 41, 48) // #2B2930（ダイアログ面と同じ）
    private val colorBtnPressed = Color.rgb(62, 58, 74)
    private val colorBrand = Color.rgb(106, 75, 196) // #6A4BC4（@color/brand）
    private val colorBrandPressed = Color.rgb(125, 99, 210)
    private val colorText = Color.rgb(230, 225, 229) // #E6E1E5
    private val colorSub = Color.rgb(202, 196, 208) // #CAC4D0
    private val colorAccent = Color.rgb(205, 191, 245) // #CDBFF5（dialog_accent の夜色）
    private val colorRow = Color.rgb(33, 31, 38) // #211F26（一覧の行の面）
    private val colorRowPressed = Color.rgb(50, 47, 58)

    private fun rounded(color: Int, radiusDp: Int): GradientDrawable =
        GradientDrawable().apply { setColor(color); cornerRadius = px(radiusDp).toFloat() }

    private fun stateBg(normal: Int, pressed: Int, radiusDp: Int): StateListDrawable =
        StateListDrawable().apply {
            addState(intArrayOf(android.R.attr.state_pressed), rounded(pressed, radiusDp))
            addState(intArrayOf(), rounded(normal, radiusDp))
        }

    // 見た目の統一ルール（2026-12-14 の作り直し）：角の丸みは全ての面で 16dp の 1 種類だけ、
    // 要素どうしの間隔は 8dp、上の段のボタンは高さ 56dp・文字 15sp で全部そろえる。
    // 面ごとに違う丸み・間隔・大きさが混ざると、穴や凹みのあるばらばらな見た目になるため

    /** 小さいボタン（タブ・モード・ロック・パネルへ戻る）共通の見た目。文字は必ず 1 行で全部出す */
    private fun styleSmallButton(b: Button) {
        b.background = stateBg(colorBtn, colorBtnPressed, 16)
        b.setTextColor(colorText)
        b.textSize = 15f
        b.isAllCaps = false
        b.maxLines = 1
        b.setPadding(px(16), 0, px(16), 0)
        b.minimumWidth = 0
        b.setMinWidth(0)
    }

    /** タブの見た目。選んでいるタブはブランド色の面＋白文字（色だけで区別し、太字にはしない＝幅が変わらない） */
    private fun styleTab(b: Button, selected: Boolean) {
        if (selected) {
            b.background = stateBg(colorBrand, colorBrandPressed, 16)
            b.setTextColor(Color.WHITE)
        } else {
            b.background = stateBg(colorBtn, colorBtnPressed, 16)
            b.setTextColor(colorText)
        }
        b.textSize = 15f
        b.isAllCaps = false
        b.maxLines = 1
        b.setPadding(px(16), 0, px(16), 0)
        b.minimumWidth = 0
        b.setMinWidth(0)
    }

    /** スライダーの色（暗い面で読める明るい専用色。つまみ・進み具合とも同じ） */
    private fun styleSeekBar(bar: SeekBar) {
        bar.progressTintList = ColorStateList.valueOf(colorAccent)
        bar.progressBackgroundTintList = ColorStateList.valueOf(colorBtnPressed)
        bar.thumbTintList = ColorStateList.valueOf(colorAccent)
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        // キー入力の受け取り先にはならない（ボタン操作は上の画面のゲーム・メニューへ。タッチはそのまま効く）
        window?.keepKeysOnMainScreen()
        if (cfg.padMode) buildPadMode() else buildPanelMode()
        readBattery(null)
        runCatching { context.registerReceiver(battReceiver, IntentFilter(Intent.ACTION_BATTERY_CHANGED)) }
        handler.post(ticker)
        handler.postDelayed(pageSyncRunnable, 2_000)
        handler.postDelayed(sliderSyncRunnable, 2_000)
        applyLock()
        resetDimTimer()
    }

    /**
     * 戻る／ESC キーでは閉じない。この窓は通常キー受け取り不可だが、パックの
     * 入力欄にフォーカスがある間だけキー受け取りに戻るため、入力欄でも IME
     * でも消費されなかった戻る／ESC が Dialog の既定動作（onBackPressed →
     * 自分を閉じる）に届く経路がある。閉じられると外側（SecondScreenPanel）
     * は閉じられた実体を指したままになり出し直す経路が無く、表示が無くなった
     * 印も立たないためコンパニオン機構も表示先なしで動き続ける。このパネルを
     * 閉じるのは外側の判断だけとし、ここでは何もしない（プログラムからの
     * dismiss には影響しない。入力欄が消費したキーはここへ届かないため、
     * パック入力の動きも変わらない。一覧側パネルと同じ手当て）
     */
    @Deprecated("Deprecated in Java")
    override fun onBackPressed() {
        // 何もしない（上のコメント参照）
    }

    override fun onStop() {
        runCatching { context.unregisterReceiver(battReceiver) }
        handler.removeCallbacks(ticker)
        handler.removeCallbacks(pageSyncRunnable)
        handler.removeCallbacks(sliderSyncRunnable)
        handler.removeCallbacks(companionTicker)
        // パックの View は画面側の持ち物なので、閉じる前に外して返す。
        // 入力欄のためにキー受け取りを戻していた場合は、既定（受け取り不可）へ戻す
        (attachedPackView as? CompanionPackView)?.onInputFocusChange = null
        window?.setPanelKeyFocusable(false)
        attachedPackView?.let { v -> (v.parent as? ViewGroup)?.removeView(v) }
        attachedPackView = null
        attachedDaisyView?.let { v -> (v.parent as? ViewGroup)?.removeView(v) }
        attachedDaisyView = null
        handler.removeCallbacks(dimRunnable)
        // 作り直しに備え、いま見ている位置を外側へ残す（ページ番号・ロック・選択肢ページと同じ扱い）
        (pageHolder?.getChildAt(0) as? ScrollView)?.let { setScrollY(it.scrollY) }
        // 長押し判定待ちは取り消す（閉じた後に長押し側の操作が入りっぱなしになるのを防ぐ）
        for (r in pendingLongs.toList()) handler.removeCallbacks(r)
        pendingLongs.clear()
        // 門番の見張りも止める（押下の途中で閉じた場合の後始末）
        gateWatchCount = 0
        gateWatchRunning = false
        handler.removeCallbacks(gateWatch)
        // 押し続けている操作は全部離す（ロック時と同じ。閉じた後に巻き戻し・押している間ターボ等が効き続けないように）
        releaseAllActions()
        padView?.let {
            it.releaseAll()
            links.padGone()
            padView = null
        }
        super.onStop()
    }

    // ---------- 土台 ----------

    private fun newDimOverlay(): View = View(context).apply {
        setBackgroundColor(Color.BLACK)
        alpha = 0.92f
        visibility = View.GONE
    }

    private fun newLockOverlay(): FrameLayout {
        val o = FrameLayout(context).apply {
            setBackgroundColor(0xB3000000.toInt())
            isClickable = true
            visibility = View.GONE
        }
        val col = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
        }
        col.addView(TextView(context).apply {
            text = context.getString(R.string.panel_locked)
            setTextColor(Color.WHITE)
            textSize = 22f
            typeface = android.graphics.Typeface.DEFAULT_BOLD
            gravity = Gravity.CENTER
        })
        col.addView(TextView(context).apply {
            text = context.getString(R.string.panel_locked_hint)
            setTextColor(colorSub)
            textSize = 13f
            gravity = Gravity.CENTER
        }, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = px(6) })
        o.addView(col, FrameLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.CENTER))
        return o
    }

    private fun newLockButton(): Button {
        val b = Button(context)
        styleSmallButton(b)
        lockBtnBg = b.background
        // ロックの付け外しは、タップでも長押しでもできる。
        // 長押しは true を返して消費されるので、1 回の操作で 2 回切り替わることはない。
        // 押下開始時点の門番とロックの世代も見る（門番・ロックを跨いだ押下では
        // 切り替えない）。ロック中も押せるボタンなので、開始時点で閉じていたかの
        // 判定は門番だけにする（gateOnly）
        val gateOk = pressGateGuard(b, gateOnly = true)
        val toggleLock = {
            if (!isBlocked() && gateOk()) {
                val now = !isLocked()
                setLocked(now)
                applyLock()
            }
        }
        b.setOnClickListener { toggleLock() }
        b.setOnLongClickListener { toggleLock(); true }
        lockBtn = b
        return b
    }

    private fun buildPanelMode() {
        val rootF = FrameLayout(context)
        val col = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(px(12), px(12), px(12), px(12))
            setBackgroundColor(colorBg)
        }
        panelCol = col
        // 状態表示の帯（全ページ共通で常に出す）
        val status = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(px(2), 0, px(2), px(8))
        }
        titleTv = TextView(context).apply {
            setTextColor(Color.WHITE)
            textSize = 14f
            maxLines = 1
            ellipsize = android.text.TextUtils.TruncateAt.END
        }
        status.addView(titleTv, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        playTv = statusText()
        status.addView(playTv, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { marginStart = px(10) })
        // バッテリーは他の全メニューと共用の部品（アイコンと % のみ・箱型にしない）で出す。
        // 下画面では白い枠（ハロー）を付けず % も白にする（lowerPanel。2026-12-17 のユーザー指示）
        battView = BatteryView(context, lowerPanel = true)
        status.addView(battView, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { marginStart = px(10) })
        clockTv = statusText()
        status.addView(clockTv, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { marginStart = px(10) })
        statusBar = status
        col.addView(status)
        // ページの切り替え＋ロックは、全部を 1 段に同じ高さ (56dp)・同じ文字 (15sp)・
        // 同じ間隔 (8dp) で並べ、入り切らない分は横スクロールにする。
        // 以前はタブ (48dp) とモード/ロック (40dp) が別々の段にあり、2 段目は右寄せで
        // 左側が空き、段ごとに大きさも違うため、穴の開いたばらばらな見た目になっていた。
        // コントローラーへの切り替えボタンは置かない（2026-12-14 のユーザー指示で、
        // 下の画面のパネルにコントローラーは出さないことにしたため）。
        // パッドモード自体は残す：panelMode が "pad" で保存済みの場合はそちらで開き、
        // パッド側の「パネルへ戻る」で戻れる（入り口だけを無くし、状態は宙に浮かせない）
        val labels = listOf(
            R.string.panel_tab_actions, R.string.panel_tab_states, R.string.panel_tab_cheats,
            R.string.panel_tab_quickset, R.string.panel_tab_info,
        )
        tabBtns = labels.mapIndexed { i, res ->
            Button(context).apply {
                text = context.getString(res)
                styleTab(this, false)
                // クリックは離した時点で届くため、押下開始時点の門番とロックの状態も見る
                // （閉じている間に始まった押下・門番やロックを跨いだ押下は発火させない）
                val gateOk = pressGateGuard(this)
                setOnClickListener {
                    if (!opBlocked() && gateOk()) {
                        // タブでページへ移るときはコンパニオン表示を閉じる
                        if (getCompanionMode() != null) {
                            setCompanionMode(null)
                            links.onCompanionMode(null)
                            applyCompanionMode()
                        }
                        showPage(i)
                    }
                }
            }
        }
        // 「コンパニオン」項目（このゲームで使えるコンパニオンがあるときだけ、
        // クイック操作の右横に出す。タップで選択肢のページを開く。無いゲームには出さない）
        companionBtn = if (cfg.companionChoices.isNotEmpty()) {
            Button(context).apply {
                text = context.getString(R.string.panel_companion_tab)
                styleTab(this, false)
                // タブと同じく、押下開始時点の門番とロックの状態も見る
                val gateOk = pressGateGuard(this)
                setOnClickListener {
                    if (!opBlocked() && gateOk()) {
                        // 項目で移るときはコンパニオン表示を閉じる（タブと同じ）
                        if (getCompanionMode() != null) {
                            setCompanionMode(null)
                            links.onCompanionMode(null)
                            applyCompanionMode()
                        }
                        showCompanionChooser()
                    }
                }
            }
        } else null
        val tabRow = LinearLayout(context).apply { orientation = LinearLayout.HORIZONTAL }
        for ((i, b) in tabBtns.withIndex()) {
            tabRow.addView(b, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, px(56)).apply {
                if (i > 0) marginStart = px(8)
            })
            if (i == 0) companionBtn?.let { cb ->
                tabRow.addView(cb, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, px(56)).apply { marginStart = px(8) })
            }
        }
        tabRow.addView(newLockButton(), LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, px(56)).apply { marginStart = px(8) })
        val scroll = HorizontalScrollView(context).apply {
            isHorizontalScrollBarEnabled = false
            isHorizontalFadingEdgeEnabled = true
            setFadingEdgeLength(px(28))
        }
        scroll.addView(tabRow)
        tabScroll = scroll
        col.addView(scroll, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
            bottomMargin = px(8)
        })
        // ページの中身（ロック中はこの上に覆いを出す）
        val holder = FrameLayout(context)
        pageHolder = holder
        val compHolder = FrameLayout(context).apply {
            setBackgroundColor(colorBg)
            visibility = View.GONE
        }
        companionHolder = compHolder
        val lo = newLockOverlay()
        lockOverlay = lo
        val wrap = FrameLayout(context)
        wrap.addView(holder, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
        wrap.addView(compHolder, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
        wrap.addView(lo, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
        col.addView(wrap, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))
        rootF.addView(col)
        val dim = newDimOverlay()
        dimOverlay = dim
        rootF.addView(dim, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
        setContentView(rootF)
        // コンパニオン選択肢のページを開いたまま作り直されたときは、そのページから出す
        if (chooserShown && cfg.companionChoices.isNotEmpty()) showCompanionChooser() else showPage(getPage())
        applyCompanionMode()
    }

    private fun buildPadMode() {
        val rootF = FrameLayout(context)
        val pad = GamepadView(context)
        padView = pad
        links.wirePad(pad)
        rootF.addView(pad, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
        val lo = newLockOverlay()
        lockOverlay = lo
        rootF.addView(lo, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
        val dim = newDimOverlay()
        dimOverlay = dim
        rootF.addView(dim, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
        // パネルへ戻すボタン（上の中央。ロック中も押せるよう覆いより上に出す）
        val back = Button(context).apply {
            text = context.getString(R.string.panel_to_panel)
            styleSmallButton(this)
            alpha = 0.85f
            // クリックは離した時点で届くため、押下開始時点の門番とロックの状態も見る
            // （門番・ロックを跨いだ押下では戻さない）。ロック中も押せるボタンなので、
            // 開始時点で閉じていたかの判定は門番だけにする（gateOnly）
            val gateOk = pressGateGuard(this, gateOnly = true)
            setOnClickListener { if (!isBlocked() && gateOk()) links.onModeChange(false) }
        }
        rootF.addView(back, FrameLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, px(44), Gravity.TOP or Gravity.CENTER_HORIZONTAL).apply { topMargin = px(6) })
        // ロックボタン（戻すボタンの右隣ではなく、右上。覆いより上）
        rootF.addView(newLockButton(), FrameLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, px(44), Gravity.TOP or Gravity.END).apply { topMargin = px(6); marginEnd = px(6) })
        setContentView(rootF)
    }

    private fun statusText(): TextView = TextView(context).apply {
        setTextColor(colorSub)
        textSize = 13f
        maxLines = 1
    }

    // ---------- ロック・暗転 ----------

    private fun applyLock() {
        val locked = isLocked()
        lockOverlay?.visibility = if (locked) View.VISIBLE else View.GONE
        lockBtn?.let { b ->
            b.text = context.getString(if (locked) R.string.panel_locked else R.string.panel_lock_btn)
            if (locked) b.background = rounded(0xFFB3261E.toInt(), 16) else b.background = lockBtnBg
        }
        val a = if (locked) 0.45f else 1f
        for (b in tabBtns) b.alpha = a
        companionBtn?.alpha = a
        if (locked) {
            // 長押し判定待ちは取り消し、押下の世代を進める（ロックを挟んだ押下が、
            // 離したときにタップや長押しとして発火しないように）
            lockEpoch++
            for (r in pendingLongs.toList()) handler.removeCallbacks(r)
            pendingLongs.clear()
            // 押し続けている操作は全部離す（ロック中に効き続けないように）
            releaseAllActions()
            padView?.releaseAll()
        }
    }

    private fun setDimmed(on: Boolean) {
        dimmed = on
        dimOverlay?.visibility = if (on) View.VISIBLE else View.GONE
    }

    private fun resetDimTimer() {
        handler.removeCallbacks(dimRunnable)
        if (cfg.dimMinutes > 0) handler.postDelayed(dimRunnable, cfg.dimMinutes * 60_000L)
    }

    override fun dispatchTouchEvent(ev: MotionEvent): Boolean {
        if (dimmed) {
            // 暗くなっている間は、触れても戻すだけ（下のボタンには渡さない）。
            // 戻したときはタイマーも仕切り直す（この分岐は下の resetDimTimer を
            // 通らないため、仕切り直さないと戻した後は二度と暗くならない）
            if (ev.actionMasked == MotionEvent.ACTION_DOWN) {
                setDimmed(false)
                resetDimTimer()
            }
            return true
        }
        resetDimTimer()
        // コンパニオン表示の中身（パック/デイジーのボタン）は View 側にクリック処理があり、
        // パネル側の各ハンドラの門番（opBlocked）を通らない。コンパニオン表示中は
        // 他のパネル操作（タブ・ロック等）は画面に出ておらず、中身のボタンもクリック式で
        // 押し続けの後始末は無いため、画面側の門番が閉じている間は入口で全て止める。
        // ロック中は覆いがコンパニオン置き場より上に重なり物理的に届かないので、
        // ここで止める対象は isBlocked（メニュー表示中・前面でない間）だけ
        if (getCompanionMode() != null && isBlocked()) return true
        return super.dispatchTouchEvent(ev)
    }

    // ---------- 状態表示 ----------

    private fun readBattery(intent: Intent?) {
        val it = intent ?: runCatching {
            context.registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED))
        }.getOrNull() ?: return
        val level = it.getIntExtra(BatteryManager.EXTRA_LEVEL, -1)
        val scale = it.getIntExtra(BatteryManager.EXTRA_SCALE, -1)
        if (level >= 0 && scale > 0) battLevel = level * 100 / scale
        val st = it.getIntExtra(BatteryManager.EXTRA_STATUS, -1)
        battCharging = st == BatteryManager.BATTERY_STATUS_CHARGING || st == BatteryManager.BATTERY_STATUS_FULL
    }

    private fun updateStatus() {
        titleTv?.text = links.gameTitle()
        playTv?.text = context.getString(R.string.play_time, PlayTimeFormat.format(context, links.sessionPlayMs()))
        clockTv?.text = SimpleDateFormat("HH:mm", Locale.getDefault()).format(Date())
        battView?.setBattery(battLevel, battCharging)
        syncSliders()
    }

    /** スライダーは、触っていないときだけ今の値に合わせ直す */
    private fun syncSliders() {
        if (!brightTracking) brightBar?.let { it.progress = brightnessProgress() }
        if (!volTracking) volBar?.let { it.progress = links.volume().coerceIn(0, it.max) }
    }

    private fun brightnessProgress(): Int {
        val b = links.brightness()
        val v = if (b >= 0f) b else runCatching {
            Settings.System.getInt(context.contentResolver, Settings.System.SCREEN_BRIGHTNESS, 128) / 255f
        }.getOrDefault(0.5f)
        return (v * 100).toInt().coerceIn(0, 100)
    }

    // ---------- ページ ----------

    private fun showPage(p: Int) {
        setPage(p)
        chooserShown = false
        tabBtns.forEachIndexed { i, b -> styleTab(b, i == p) }
        // コンパニオン表示中は「コンパニオン」項目を選んだ表示にする（タブで移るときは
        // 呼び出し側が先にコンパニオン表示を閉じるので、その場合は通常の表示に戻る）
        companionBtn?.let { styleTab(it, getCompanionMode() != null) }
        // 選んだタブが横スクロールの外にあるときは、見える位置まで寄せる
        tabBtns.getOrNull(p)?.let { btn ->
            tabScroll?.post {
                btn.requestRectangleOnScreen(android.graphics.Rect(0, 0, btn.width, btn.height), false)
            }
        }
        val holder = pageHolder ?: return
        // 同じページの作り直し（クイック設定の値を変えた・ステートを保存した後の反映）では、
        // いま見ている位置を引き継ぐ。新しい ScrollView は常に一番上から始まるため、
        // 引き継がないとタップするたびに表示位置が一番上に戻ってしまう。
        // ページの切り替えでは引き継がない（切り替えた先は一番上から出す）
        val keepY = when {
            p == shownPage -> (holder.getChildAt(0) as? ScrollView)?.scrollY ?: 0
            // パネル自体の作り直し直後は、外側に残した位置を引き継ぐ
            shownPage == -1 -> getScrollY()
            else -> 0
        }
        holder.removeAllViews()
        brightBar = null
        volBar = null
        val view = when (p) {
            1 -> statesView()
            2 -> cheatsView()
            3 -> quickSetView()
            4 -> infoView()
            else -> actionsView()
        }
        val lp = FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
        lp.gravity = when (cfg.pos) {
            "center" -> Gravity.CENTER
            "bottom" -> Gravity.BOTTOM
            else -> Gravity.TOP
        }
        if (view is ScrollView) lp.height = ViewGroup.LayoutParams.MATCH_PARENT
        holder.addView(view, lp)
        shownPage = p
        shownPageSig = pageSignature(p)
        if (keepY > 0 && view is ScrollView) {
            // 配置が済んでからでないと scrollTo が効かない（中身の高さで頭打ちになる）ため、
            // 最初のレイアウトが終わった時点で 1 回だけ戻す
            view.viewTreeObserver.addOnGlobalLayoutListener(object : android.view.ViewTreeObserver.OnGlobalLayoutListener {
                override fun onGlobalLayout() {
                    view.viewTreeObserver.removeOnGlobalLayoutListener(this)
                    view.scrollTo(0, keepY)
                }
            })
        }
    }

    /**
     * ページの材料の指紋（ページを組み立てる材料そのものから作る）。
     * 材料が実状態で変わりうるページ（ステート・チート・クイック設定と、情報ページのメモ）
     * だけが対象で、それ以外（クイック操作は出し方の設定、情報ページのメモ以外の項目は
     * 定期表示で合わせ直す）は null。
     */
    private fun pageSignature(p: Int): String? = when (p) {
        // ステートの指紋は、書き添え（.ssnames／.sslocks）の安い印（更新時刻・長さ）を先頭に置く。
        // slots() 経由の名前・ロックも RomStore 側で印が変わらない間は控えから返るため、
        // 2 秒周期の照合では書き添えの中身（readLines の全量読み）は読まない。
        // 中身を読むのは印が変わったとき（＝ページの作り直しが必要なとき）の組み立て時だけ
        1 -> links.slotsStamp() + "\u0001" + links.slots().joinToString("\u0001") { s ->
            "${s.slot}|${s.exists}|${s.name}|${s.locked}|${s.modified}|${s.thumbPath}"
        }
        // チートの指紋はファイルの安い印（更新時刻・長さ）だけで作る。
        // 一覧の全量読み（CheatFile.load）はページの組み立て時だけにし、
        // 2 秒周期の照合では中身を読まない（巨大な .cheats でもメインスレッドを塞がない）
        2 -> buildString {
            append(links.cheatsMaster())
            append('\u0001').append(links.cheatsStamp())
        }
        3 -> links.quickSettings().joinToString("\u0001") { q -> "${q.id}|${q.label}|${q.value}" }
        // 情報ページは題名・時計・電池・スライダーを定期表示で合わせ直すが、メモだけは
        // 組み立て時に 1 回入れるだけなので、指紋の対象にして作り直しで合わせる
        4 -> links.memo()
        else -> null
    }

    /**
     * 開いているページの表示を実状態に合わせ直す。
     * 上の画面の操作（このゲームの設定・チート画面・ステートのセーブ等）で材料が
     * 変わっていたら、そのページを作り直す。作り直しは予約してから行う
     * （スイッチの切り替え処理の最中など、材料を変えた呼び出しの内側で
     * ページを壊さないため。既存の作り直しと同じ作法）。
     * 定期処理と、設定から戻ったときの SecondScreenPanel.update() から呼ばれる。
     */
    fun syncPageWithState() {
        val p = shownPage
        if (p != 1 && p != 2 && p != 3 && p != 4) return
        if (chooserShown || getCompanionMode() != null) return
        if (pageSyncQueued) return
        pageSyncQueued = true
        handler.post {
            pageSyncQueued = false
            if (shownPage != p || chooserShown || getCompanionMode() != null) return@post
            val sig = pageSignature(p) ?: return@post
            if (sig != shownPageSig) showPage(p)
        }
    }

    /** クイック操作：項目を格子に並べる（従来のページ）。入り切らないときは縦にスクロールする */
    private fun actionsView(): View {
        val scroll = ScrollView(context)
        scroll.isFillViewport = true
        val root = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL }
        // 表示位置（上・中央・下）は従来どおり効かせる（中身が画面より小さいときの寄せ方）
        root.gravity = when (cfg.pos) {
            "center" -> Gravity.CENTER_VERTICAL
            "bottom" -> Gravity.BOTTOM
            else -> Gravity.TOP
        }
        val cols = cfg.cols.coerceIn(2, 4)
        val baseH = px((76 * cfg.btnScale).toInt().coerceAtLeast(48))
        // セルの文字幅（表示前なので、この画面の幅から計算する）。
        // 高さは全行で 1 つに統一する：ラベルが 15sp のまま 3 行まで収まる高さを
        // 全項目の中で一番大きいものに合わせ、全てのボタンを同じ大きさにする
        // （行ごとに高さが違うと格子が凸凹して見えるため。狭い画面・多い列・
        // 長い言語でも、文字が固定高さの中で見切れないように底上げはする）
        val dm = context.resources.displayMetrics
        val panelWDp = if (dm.density > 0) dm.widthPixels / dm.density else 0f
        val cellTextWDp = (panelWDp - 24f - cols * 8f) / cols - 16f
        val btnH = maxOf(baseH, rowTextHeight(cfg.items, cellTextWDp))
        // 間隔は全方向 8dp で統一（各ボタンの余白 4dp ずつで、隣どうし・上下とも 8dp）
        for (rowItems in cfg.items.chunked(cols)) {
            // ベースライン整列は切る：ラベルが 2 行に折り返すボタン（狭い画面での
            // スローモーション・巻き戻し等）は 1 行のボタンと文字のベースラインが
            // 違い、横並びの LinearLayout の既定の整列で箱ごと下にずれるため
            val row = LinearLayout(context).apply { orientation = LinearLayout.HORIZONTAL; isBaselineAligned = false }
            for (action in rowItems) row.addView(panelButton(action, cfg.longPress[action]), LinearLayout.LayoutParams(0, btnH, 1f).apply {
                marginStart = px(4); marginEnd = px(4); topMargin = px(4); bottomMargin = px(4)
            })
            repeat(cols - rowItems.size) { row.addView(View(context), LinearLayout.LayoutParams(0, btnH, 1f).apply { marginStart = px(4); marginEnd = px(4) }) }
            root.addView(row, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        }
        scroll.addView(root)
        return scroll
    }

    /**
     * コンパニオンの選択肢のページを開く（「コンパニオン」項目から）。
     * ページの記録（タブの番号）は変えない：これはページではなく項目の中身のため
     */
    private fun showCompanionChooser() {
        chooserShown = true
        tabBtns.forEach { styleTab(it, false) }
        companionBtn?.let { b ->
            styleTab(b, true)
            // 選んだ項目が横スクロールの外にあるときは、見える位置まで寄せる（タブと同じ）
            tabScroll?.post { b.requestRectangleOnScreen(android.graphics.Rect(0, 0, b.width, b.height), false) }
        }
        val holder = pageHolder ?: return
        // 作り直しで見ている位置が失われないように引き継ぐ（通常のページと同じ扱い）
        val keepY = when {
            shownPage == -2 -> (holder.getChildAt(0) as? ScrollView)?.scrollY ?: 0
            shownPage == -1 -> getScrollY()
            else -> 0
        }
        holder.removeAllViews()
        brightBar = null
        volBar = null
        val view = companionChooserView()
        val lp = FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
        lp.gravity = when (cfg.pos) {
            "center" -> Gravity.CENTER
            "bottom" -> Gravity.BOTTOM
            else -> Gravity.TOP
        }
        if (view is ScrollView) lp.height = ViewGroup.LayoutParams.MATCH_PARENT
        holder.addView(view, lp)
        if (keepY > 0 && view is ScrollView) {
            view.viewTreeObserver.addOnGlobalLayoutListener(object : android.view.ViewTreeObserver.OnGlobalLayoutListener {
                override fun onGlobalLayout() {
                    view.viewTreeObserver.removeOnGlobalLayoutListener(this)
                    view.scrollTo(0, keepY)
                }
            })
        }
        shownPage = -2 // どのページでもない（同じページの作り直しと誤認させない）
        shownPageSig = null
    }

    /** コンパニオンの選択肢の一覧（データがある種類と取り込んだ分だけ。無い種類は絶対に出さない） */
    private fun companionChooserView(): View {
        val scroll = ScrollView(context)
        val col = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(px(4), px(2), px(4), px(4))
        }
        for (item in cfg.companionChoices) {
            // 他のページの行と同じ面・丸み・間隔にする
            val row = LinearLayout(context).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                setPadding(px(10), px(8), px(10), px(8))
                background = stateBg(colorRow, colorRowPressed, 16)
            }
            var label = companionChoiceLabel(item)
            // 今使っているものには「使用中」の印を付ける（設定画面の選択と同じ）
            if (cfg.companionChoice.isNotEmpty() && cfg.companionChoice == item.choice) {
                label = context.getString(R.string.profile_active_row, label)
            }
            row.addView(TextView(context).apply {
                text = label
                setTextColor(colorText)
                textSize = 15f
            }, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
            // クリックは離した時点で届くため、押下開始時点の門番の状態も見る
            // （門番が閉じている間に始まった押下・門番を跨いだ押下は発火させない）
            val gateOk = pressGateGuard(row)
            row.setOnClickListener {
                if (opBlocked() || !gateOk()) return@setOnClickListener
                // 選択の保存・準備し直し・表示は画面側の既存の経路（コンパニオンの選択）で行う
                links.onCompanionSelect(item)
            }
            col.addView(row, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                topMargin = px(4); bottomMargin = px(4)
            })
        }
        scroll.addView(col)
        return scroll
    }

    /** コンパニオンの選択肢1件の表示名（設定画面の選択と同じ：名前＋方式＋出どころ） */
    private fun companionChoiceLabel(item: CompanionChoice.ChoiceItem): String {
        val kind = when (item.kind) {
            CompanionChoice.KIND_MAP -> context.getString(R.string.companion_map_title)
            CompanionChoice.KIND_PACK -> context.getString(R.string.companion_pack_title)
            else -> context.getString(R.string.companion_daisy_title)
        }
        val src = context.getString(if (item.imported) R.string.companion_source_imported else R.string.companion_source_auto)
        return context.getString(R.string.companion_choice_label, item.name.ifEmpty { kind }, kind, src)
    }

    /** 押下中の操作を全部離す（画面が前面を離れたときに画面側から呼ばれる） */
    fun releaseHeldInputs() {
        for (r in pendingLongs.toList()) handler.removeCallbacks(r)
        pendingLongs.clear()
        releaseAllActions()
        padView?.releaseAll()
    }

    /** コンパニオン表示の付け替えを外から行う（画面側からの開く・閉じる） */
    fun refreshCompanion() = applyCompanionMode()

    /** コンパニオン表示の付け替え（モードに応じて中身を作り、定期処理を回す） */
    private fun applyCompanionMode() {
        val holderC = companionHolder ?: return
        handler.removeCallbacks(companionTicker)
        companionMapImage = null
        // 外すパックの入力欄の受け口は解き、キー受け取りを戻していた場合は既定へ戻す
        (attachedPackView as? CompanionPackView)?.onInputFocusChange = null
        window?.setPanelKeyFocusable(false)
        attachedPackView?.let { v -> (v.parent as? ViewGroup)?.removeView(v) }
        attachedPackView = null
        attachedDaisyView?.let { v -> (v.parent as? ViewGroup)?.removeView(v) }
        attachedDaisyView = null
        holderC.removeAllViews()
        val mode = getCompanionMode()
        // コンパニオンを開いている間は全画面表示にする：状態表示の帯とタブの段を隠し、
        // 土台の余白も無くして、下画面の全部をコンパニオンの中身だけで使う。
        // 閉じたら帯とタブと余白を戻す
        val full = mode != null
        statusBar?.visibility = if (full) View.GONE else View.VISIBLE
        tabScroll?.visibility = if (full) View.GONE else View.VISIBLE
        val pad = if (full) 0 else px(12)
        panelCol?.setPadding(pad, pad, pad, pad)
        companionBtn?.let { styleTab(it, full || chooserShown) }
        if (mode == null) {
            holderC.visibility = View.GONE
            return
        }
        holderC.visibility = View.VISIBLE
        // 全画面表示の中には閉じる操作を置かない。解除は上の画面のゲーム中の
        // メニューの項目（コンパニオン表示中だけ出る）だけで行う（2026-12-19 のユーザー指示）
        val fullParams = FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)
        when (mode) {
            "map" -> {
                val iv = ImageView(context).apply {
                    scaleType = ImageView.ScaleType.FIT_CENTER
                    setBackgroundColor(Color.BLACK)
                    // クリックは離した時点で届くため、押下開始時点の門番とロックの状態も見る
                    // （閉じている間に始まった押下・門番やロックを跨いだ押下は発火させない）
                    val gateOk = pressGateGuard(this)
                    setOnClickListener { if (!isBlocked() && gateOk()) links.mapToggle() }
                }
                companionMapImage = iv
                holderC.addView(iv, fullParams)
            }
            "pack" -> {
                val pv = links.packView()
                if (pv != null) {
                    (pv.parent as? ViewGroup)?.removeView(pv)
                    attachedPackView = pv
                    // パックの入力欄（input 部品）に触れた間だけ、この窓のキー受け取りを
                    // 戻す（一覧側パネルのメモ入力と同じ仕組み）。欄を離れたら既定へ戻す
                    (pv as? CompanionPackView)?.onInputFocusChange = { focusable ->
                        window?.setPanelKeyFocusable(focusable)
                    }
                    holderC.addView(pv, fullParams)
                } else {
                    holderC.addView(unavailableText(), FrameLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.CENTER))
                }
            }
            "daisy" -> {
                val dv = links.daisyView()
                if (dv != null) {
                    (dv.parent as? ViewGroup)?.removeView(dv)
                    attachedDaisyView = dv
                    holderC.addView(dv, fullParams)
                } else {
                    holderC.addView(unavailableText(), FrameLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.CENTER))
                }
            }
        }
        handler.post(companionTicker)
    }

    /** コンパニオンの準備がまだ出来ていないときの表示（全画面の中央に出す） */
    private fun unavailableText(): TextView = TextView(context).apply {
        text = context.getString(R.string.panel_companion_unavailable)
        setTextColor(colorSub)
        textSize = 15f
    }

    /** 行内のラベルが 15sp で必要とする高さ（最大 3 行ぶん＋上下の余白）。収まる場合は 0（底上げなし） */
    private fun rowTextHeight(items: List<KeyMap.Action>, textWDp: Float): Int {
        if (textWDp <= 0) return 0
        val dm = context.resources.displayMetrics
        val paint = TextPaint().apply {
            textSize = 15f * dm.scaledDensity
            typeface = android.graphics.Typeface.DEFAULT
        }
        val widthPx = (textWDp * dm.density).toInt().coerceAtLeast(1)
        var h = 0
        for (a in items) {
            val label = a.label(context)
            val layout = StaticLayout.Builder.obtain(label, 0, label.length, paint, widthPx)
                .setMaxLines(3)
                .setIncludePad(true)
                .build()
            if (layout.height > h) h = layout.height
        }
        return h + px(12)
    }

    /** 操作を押し始める。最初に押したボタンでのみ画面側へ「押した」を送る */
    private fun pressAction(a: KeyMap.Action) {
        val n = (pressedActions[a] ?: 0) + 1
        pressedActions[a] = n
        if (n == 1) links.onAction(a, true, true)
    }

    /** 操作を離す。押しているボタンが全部離れたときだけ画面側へ「離した」を送る */
    private fun releaseAction(a: KeyMap.Action) {
        val n = pressedActions[a] ?: return
        if (n > 1) {
            pressedActions[a] = n - 1
        } else {
            pressedActions.remove(a)
            links.onAction(a, false, false)
        }
    }

    /** 押し続けている操作を全部離す（ロックしたとき・閉じるとき） */
    private fun releaseAllActions() {
        for (act in pressedActions.keys.toList()) links.onAction(act, false, false)
        pressedActions.clear()
    }

    private fun panelButton(action: KeyMap.Action, longAction: KeyMap.Action?): Button {
        val b = Button(context)
        b.text = action.label(context)
        b.background = stateBg(colorBtn, colorBtnPressed, 16)
        b.setTextColor(colorText)
        b.textSize = 15f
        b.isAllCaps = false
        // 最大 4 行まで。入り切らないときは切り捨てず、自動で文字を小さくして全部出す
        b.maxLines = 4
        b.setPadding(px(8), px(6), px(8), px(6))
        b.setAutoSizeTextTypeUniformWithConfiguration(8, 15, 1, TypedValue.COMPLEX_UNIT_SP)
        var longFired = false
        var pending: Runnable? = null
        /** この押下が始まった時点のロックの世代（途中でロックが付いた押下を見分けるため） */
        var downEpoch = -1
        /** この押下が始まった時点の門番の世代（途中で門番が閉じた押下を見分けるため） */
        var downGateEpoch = -1
        /** この押下が始まった時点で門番が閉じていたか（閉じていた押下は離しても発火させない） */
        var downBlocked = false
        /** この押下で門番の見張りを始めているか（見張りの数の後始末用） */
        var watching = false
        // 押している間だけ効く操作（巻き戻し・押している間ターボ）もあるので、クリックではなく押す・離すをそのまま渡す。
        // 長押しの操作があるボタンは、押した瞬間にはまだ出さず、長押しと判定されたら長押し側、
        // それより早く離したらタップ側を押してすぐ離す（長押し側が無いボタンは押した瞬間に効く）。
        // タップは即反応するのが既定の挙動（v1.0.25 で入れた 200ms の最低押しは、
        // 2026-12-19 のユーザー指示で撤去した）
        b.setOnTouchListener { v, e ->
            if (isLocked()) {
                // ロック中は全イベントを消費するが、ロックが付く前に始まった押下の
                // 見張りは、離す・キャンセルの時点でここでも終わらせる
                // （終わらせないと見張りの数が残り、見張りがパネルを閉じるまで
                // 回り続ける）。ロック中に始まった押下は見張りを始めていないので
                // そのまま消費するだけ
                if (watching && (e.actionMasked == MotionEvent.ACTION_UP || e.actionMasked == MotionEvent.ACTION_CANCEL)) {
                    endGateWatch()
                    watching = false
                }
                return@setOnTouchListener true
            }
            when (e.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    // 門番が閉じている間に始まった押下は、離した時点でも発火させない。
                    // その見分けのため、消費して終わる場合でも開始時点の世代と
                    // 閉じていたことを先に控える（控えないと、離した側が前の押下の
                    // 状態を引き継いでタップ合成が通ってしまう）
                    downEpoch = lockEpoch
                    downGateEpoch = beginGateWatch()
                    watching = true
                    downBlocked = isBlocked()
                    longFired = false
                    if (downBlocked) return@setOnTouchListener true
                    v.isPressed = true
                    // 親（クイック操作ページの ScrollView）にジェスチャを横取りさせない。
                    // 横取りされると ACTION_CANCEL が届いて長押し判定が取り消され、
                    // 押し続けているのに発火しなくなるため（離す・キャンセルで自動的に解除される）
                    v.parent?.requestDisallowInterceptTouchEvent(true)
                    if (longAction == null) {
                        pressAction(action)
                    } else {
                        val r = Runnable {
                            if (isLocked()) return@Runnable
                            // 門番が閉じている間・門番を跨いだ押下では長押しを発火させない
                            // （発火させると画面側で「押した」が飲み込まれ、離した側だけが
                            // 届いて、離す側で発火する操作が突然出るため）
                            if (isBlocked() || gateEpoch != downGateEpoch) return@Runnable
                            longFired = true
                            pressAction(longAction)
                        }
                        pending = r
                        pendingLongs += r
                        handler.postDelayed(r, longMs)
                    }
                    true
                }
                MotionEvent.ACTION_UP -> {
                    v.isPressed = false
                    pending?.let { handler.removeCallbacks(it); pendingLongs.remove(it) }
                    pending = null
                    if (watching) {
                        endGateWatch()
                        watching = false
                    }
                    if (downEpoch != lockEpoch) {
                        // 押している間にロックが付いた押下は、離しても発火させない
                        // （押し続けていた操作は applyLock の側で全部離し済み）
                        longFired = false
                    } else if (longFired && longAction != null) {
                        // 長押し側の「押した」は門番が開いているときに届いている
                        // （閉じている間は判定側で発火させない）ので、離す側は必ず送る
                        releaseAction(longAction)
                    } else if (longAction != null) {
                        // 押下開始時点で門番が閉じていた押下と、押下の間に門番が
                        // 閉じた押下は、離した時点でタップとして発火させない
                        if (!downBlocked && gateEpoch == downGateEpoch) {
                            // タップ合成も数管理を通す。直接送ると、別のボタンが同じ操作を
                            // 押し続けているときに「離した」が届いてその操作が離れてしまう
                            pressAction(action)
                            releaseAction(action)
                        }
                    } else if (!downBlocked) {
                        // 長押し割り当ての無いボタンは「押した」を DOWN の時点で
                        // 数に入れている。そのため、門番が閉じていて消費された押下
                        // （数に入っていない）では「離した」を数から引かない
                        // （引くと、別のボタンが押し続けている同じ操作が離れてしまう）。
                        // 数に入った押下は、途中で門番が閉じても「離した」を必ず送る
                        // （長押し側と同じ作法。送らないと操作が押されたままになるため、
                        // ここでは門番の世代の照合はしない。ロックの世代は上の分岐で見ている）
                        releaseAction(action)
                    }
                    v.performClick()
                    true
                }
                MotionEvent.ACTION_CANCEL -> {
                    v.isPressed = false
                    pending?.let { handler.removeCallbacks(it); pendingLongs.remove(it) }
                    pending = null
                    if (watching) {
                        endGateWatch()
                        watching = false
                    }
                    val a = if (longFired && longAction != null) longAction else action
                    // 「離した」を送るのは、この押下で「押した」が数に入った操作だけ。
                    // 長押し割り当てのあるボタンで長押しがまだ発火していない場合、
                    // タップ側は数に入っていない（タップ合成は UP の時点で初めて
                    // 数を通す）ため、キャンセルで「離した」を送ると、対応する
                    // 「押した」が無いまま別のボタンが押し続けている同じ操作が
                    // 離れてしまう。門番が閉じていて消費された押下（downBlocked）も
                    // 同じく数に入っていない。長押し割り当ての無いボタンでも、
                    // 門番が閉じていて消費された押下は数から引かない（UP 側と同じ）
                    if (longFired && longAction != null) releaseAction(a)
                    else if (longAction == null && !downBlocked) releaseAction(a)
                    true
                }
                else -> false
            }
        }
        return b
    }

    /** スロット画像を読む（表示枠に合わせて間引いて読み、同じファイルは控えを使い回す） */
    private fun thumbFor(path: String): android.graphics.Bitmap? {
        val mtime = runCatching { java.io.File(path).lastModified() }.getOrDefault(0L)
        thumbCache[path]?.let { (t, bmp) -> if (t == mtime) return bmp }
        val bmp = runCatching {
            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeFile(path, bounds)
            var sample = 1
            while (bounds.outWidth / (sample * 2) >= px(84) && bounds.outHeight / (sample * 2) >= px(63)) sample *= 2
            // 片辺だけが極端に大きい画像は上の「幅・高さ両方」条件では間引けない
            // （短い辺が目標の2倍未満だとループが回らず、全量デコードになる）ため、
            // 画素数の上限でも止める。上限は目標の長い辺（px(84)）の2倍四方×1.25で、
            // 通常のサムネイルや正方形に近い大きな画像は従来の間引き結果のまま
            // 上限以下に収まるため、この追加で結果は変わらない
            if (bounds.outWidth > 0 && bounds.outHeight > 0) {
                val maxSide = maxOf(px(84), px(63)).toLong()
                val maxPixels = 5L * maxSide * maxSide
                while ((bounds.outWidth / sample).toLong() * (bounds.outHeight / sample) > maxPixels) sample *= 2
            }
            BitmapFactory.decodeFile(path, BitmapFactory.Options().apply { inSampleSize = sample })
        }.getOrNull()
        if (bmp != null) thumbCache[path] = mtime to bmp else thumbCache.remove(path)
        return bmp
    }

    /** ステート：スロットの一覧（画像・名前つき）。タップ＝ロード、長押し＝セーブ（どちらも画面側の経路） */
    private fun statesView(): View {
        val scroll = ScrollView(context)
        val col = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(px(4), px(2), px(4), px(4))
        }
        col.addView(TextView(context).apply {
            text = context.getString(R.string.panel_slot_hint)
            setTextColor(colorSub)
            textSize = 12f
            setPadding(px(6), 0, px(6), px(4))
        })
        val fmt = SimpleDateFormat("M/d HH:mm", Locale.JAPAN)
        for (s in links.slots()) {
            val row = LinearLayout(context).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                setPadding(px(10), px(8), px(10), px(8))
                background = stateBg(colorRow, colorRowPressed, 16)
            }
            val bmp = s.thumbPath?.let { thumbFor(it) }
            if (bmp != null) {
                row.addView(ImageView(context).apply {
                    setImageBitmap(bmp)
                    scaleType = ImageView.ScaleType.FIT_CENTER
                    setBackgroundColor(colorBtn)
                }, LinearLayout.LayoutParams(px(84), px(63)))
            } else {
                row.addView(TextView(context).apply {
                    text = context.getString(R.string.slot_label, s.slot)
                    setTextColor(colorSub)
                    textSize = 12f
                    maxLines = 2
                    gravity = Gravity.CENTER
                    setBackgroundColor(colorBtn)
                }, LinearLayout.LayoutParams(px(84), px(63)))
            }
            val texts = LinearLayout(context).apply {
                orientation = LinearLayout.VERTICAL
                setPadding(px(10), 0, 0, 0)
            }
            var title = context.getString(R.string.slot_label, s.slot)
            if (!s.name.isNullOrEmpty()) title += ": " + s.name
            if (s.locked) title += context.getString(R.string.slot_locked_suffix)
            texts.addView(TextView(context).apply {
                text = title
                setTextColor(Color.WHITE)
                textSize = 15f
                maxLines = 1
                ellipsize = android.text.TextUtils.TruncateAt.END
            })
            texts.addView(TextView(context).apply {
                text = if (s.exists) fmt.format(Date(s.modified)) else context.getString(R.string.slot_empty)
                setTextColor(colorSub)
                textSize = 12f
            })
            row.addView(texts, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
            // クリック・長押しは離した時点（長押しは判定時刻）に届くため、押下開始時点の
            // 門番の状態も見る（門番が閉じている間に始まった押下・門番を跨いだ押下は発火させない）
            val gateOk = pressGateGuard(row)
            row.setOnClickListener {
                if (opBlocked() || !gateOk()) return@setOnClickListener
                links.onSlotLoad(s.slot)
            }
            row.setOnLongClickListener {
                if (opBlocked() || !gateOk()) return@setOnLongClickListener true
                links.onSlotSave(s.slot)
                // 保存すると画像と日時が変わるので、このページを作り直す
                handler.post { if (getPage() == 1) showPage(1) }
                true
            }
            col.addView(row, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                topMargin = px(4); bottomMargin = px(4)
            })
        }
        scroll.addView(col)
        return scroll
    }

    /** チート：今のゲームのチートのオン・オフ。一番上に全体スイッチ（マスター）を出し、
     *  オフのときはその下に案内だけを出す（ライブラリ側のパネルと同じ作り） */
    private fun cheatsView(): View {
        val master = links.cheatsMaster()
        val scroll = ScrollView(context)
        val col = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(px(4), px(2), px(4), px(4))
        }
        // 全体スイッチの行（個別の行と同じ面・スイッチの色にする）
        val masterRow = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(px(10), px(8), px(10), px(8))
            background = stateBg(colorRow, colorRowPressed, 16)
        }
        val masterSw = Switch(context)
        masterSw.trackTintList = ColorStateList(
            arrayOf(intArrayOf(android.R.attr.state_checked), intArrayOf()),
            intArrayOf(colorBrand, colorBtnPressed),
        )
        masterSw.thumbTintList = ColorStateList(
            arrayOf(intArrayOf(android.R.attr.state_checked), intArrayOf()),
            intArrayOf(Color.WHITE, colorSub),
        )
        masterSw.isChecked = master
        var masterReverting = false
        // 切り替わりは離した時点で届くため、押下開始時点の門番の状態も見る
        // （門番が閉じている間に始まった押下・門番を跨いだ押下は発火させない）
        val masterGateOk = pressGateGuard(masterSw)
        masterSw.setOnCheckedChangeListener { _, on ->
            if (masterReverting) return@setOnCheckedChangeListener
            if (opBlocked() || !masterGateOk()) {
                // ロック中・門番を跨いだ押下では変えない（スイッチの見た目だけ元に戻す。個別の切り替えと同じ）
                masterReverting = true
                masterSw.isChecked = !on
                masterReverting = false
            } else {
                links.onCheatsMaster(on)
                // 全体のオン・オフで出す中身が変わるので、このページを作り直す
                handler.post { if (getPage() == 2) showPage(2) }
            }
        }
        masterRow.addView(masterSw)
        masterRow.addView(TextView(context).apply {
            text = context.getString(R.string.cheat_master)
            setTextColor(colorText)
            textSize = 15f
        }, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply { marginStart = px(8) })
        col.addView(masterRow, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
            topMargin = px(4); bottomMargin = px(4)
        })
        if (!master) {
            col.addView(TextView(context).apply {
                text = context.getString(R.string.panel_cheat_master_off)
                setTextColor(colorText)
                textSize = 15f
                setPadding(px(20), px(20), px(20), px(20))
            })
            scroll.addView(col)
            return scroll
        }
        val list = links.cheats()
        if (list.isEmpty()) {
            col.addView(TextView(context).apply {
                text = context.getString(R.string.panel_cheat_none)
                setTextColor(colorText)
                textSize = 15f
                setPadding(px(20), px(20), px(20), px(20))
            })
            scroll.addView(col)
            return scroll
        }
        list.forEachIndexed { index, c ->
            // 他のページの行と同じ面・丸み・間隔にする（このページだけ素の行だと浮いて見えるため）
            val row = LinearLayout(context).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                setPadding(px(10), px(8), px(10), px(8))
                background = stateBg(colorRow, colorRowPressed, 16)
            }
            val sw = Switch(context)
            // スイッチの色も面の色に揃える（入＝ブランド色の溝＋白いつまみ、切＝暗い溝）
            sw.trackTintList = ColorStateList(
                arrayOf(intArrayOf(android.R.attr.state_checked), intArrayOf()),
                intArrayOf(colorBrand, colorBtnPressed),
            )
            sw.thumbTintList = ColorStateList(
                arrayOf(intArrayOf(android.R.attr.state_checked), intArrayOf()),
                intArrayOf(Color.WHITE, colorSub),
            )
            sw.isChecked = c.enabled
            var reverting = false
            // 切り替わりは離した時点で届くため、押下開始時点の門番の状態も見る
            // （門番が閉じている間に始まった押下・門番を跨いだ押下は発火させない）
            val gateOk = pressGateGuard(sw)
            sw.setOnCheckedChangeListener { _, on ->
                if (reverting) return@setOnCheckedChangeListener
                if (opBlocked() || !gateOk()) {
                    // ロック中・門番を跨いだ押下では変えない（スイッチの見た目だけ元に戻す）
                    reverting = true
                    sw.isChecked = !on
                    reverting = false
                } else links.onCheatToggle(index, on)
            }
            row.addView(sw)
            row.addView(TextView(context).apply {
                text = c.name
                setTextColor(colorText)
                textSize = 15f
            }, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply { marginStart = px(8) })
            col.addView(row, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                topMargin = px(4); bottomMargin = px(4)
            })
        }
        scroll.addView(col)
        return scroll
    }

    /** クイック設定：押すたびに画面側が設定を切り替える行の一覧 */
    private fun quickSetView(): View {
        val scroll = ScrollView(context)
        val col = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(px(4), px(2), px(4), px(4))
        }
        for (qs in links.quickSettings()) {
            // 設定画面と同じく、項目名の下に今の値を出す（値は説明文で長いことがあり、
            // 1 行に押し込むと読めなくなるため。どちらも折り返して全部出す）
            val row = LinearLayout(context).apply {
                orientation = LinearLayout.VERTICAL
                setPadding(px(12), px(10), px(12), px(10))
                background = stateBg(colorRow, colorRowPressed, 16)
            }
            row.addView(TextView(context).apply {
                text = qs.label
                setTextColor(Color.WHITE)
                textSize = 15f
            })
            row.addView(TextView(context).apply {
                text = qs.value
                setTextColor(colorAccent)
                textSize = 13f
            }, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = px(2) })
            // クリックは離した時点で届くため、押下開始時点の門番の状態も見る
            // （門番が閉じている間に始まった押下・門番を跨いだ押下は発火させない）
            val gateOk = pressGateGuard(row)
            row.setOnClickListener {
                if (opBlocked() || !gateOk()) return@setOnClickListener
                links.onQuickSetting(qs.id)
                // 値が変わるので、このページを作り直す
                handler.post { if (getPage() == 3) showPage(3) }
            }
            col.addView(row, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                topMargin = px(4); bottomMargin = px(4)
            })
        }
        scroll.addView(col)
        return scroll
    }

    /** 情報：明るさ・音量のスライダーと、今のゲームのメモ */
    private fun infoView(): View {
        val scroll = ScrollView(context)
        val col = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(px(12), px(6), px(12), px(10))
        }
        col.addView(sliderLabel(R.string.panel_brightness))
        val bb = SeekBar(context)
        styleSeekBar(bb)
        bb.max = 100
        bb.progress = brightnessProgress()
        // ドラッグは変化が連続して届くため、変化のたびの確認だけでは
        // 「閉じている間に始めたドラッグが、途中で開いた後の変化から効く」
        // 跨ぎが残る。ボタン・行と同じく押下開始時点の門番の状態も見る
        val brightGateOk = pressGateGuard(bb)
        bb.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(bar: SeekBar?, progress: Int, fromUser: Boolean) {
                if (!fromUser) return
                if (opBlocked() || !brightGateOk()) {
                    bar?.progress = brightnessProgress()
                } else links.onBrightness((progress.coerceAtLeast(1)) / 100f)
            }
            override fun onStartTrackingTouch(bar: SeekBar?) { brightTracking = true }
            override fun onStopTrackingTouch(bar: SeekBar?) { brightTracking = false }
        })
        brightBar = bb
        col.addView(bb, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        col.addView(sliderLabel(R.string.panel_volume))
        val vb = SeekBar(context)
        styleSeekBar(vb)
        vb.max = links.volumeMax().coerceAtLeast(1)
        vb.progress = links.volume().coerceIn(0, vb.max)
        // 明るさと同じく、押下開始時点の門番の状態も見る（跨いだドラッグは効かせない）
        val volGateOk = pressGateGuard(vb)
        vb.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(bar: SeekBar?, progress: Int, fromUser: Boolean) {
                if (!fromUser) return
                if (opBlocked() || !volGateOk()) {
                    bar?.let { b -> b.progress = links.volume().coerceIn(0, b.max) }
                } else links.onVolume(progress)
            }
            override fun onStartTrackingTouch(bar: SeekBar?) { volTracking = true }
            override fun onStopTrackingTouch(bar: SeekBar?) { volTracking = false }
        })
        volBar = vb
        col.addView(vb, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        col.addView(TextView(context).apply {
            text = context.getString(R.string.panel_memo_title)
            setTextColor(Color.WHITE)
            textSize = 14f
            typeface = android.graphics.Typeface.DEFAULT_BOLD
            setPadding(0, px(14), 0, px(4))
        })
        col.addView(TextView(context).apply {
            val m = links.memo()
            text = if (m.isBlank()) context.getString(R.string.panel_memo_empty) else m
            setTextColor(colorText)
            textSize = 14f
        })
        scroll.addView(col)
        return scroll
    }

    private fun sliderLabel(res: Int): TextView = TextView(context).apply {
        text = context.getString(res)
        setTextColor(colorSub)
        textSize = 13f
        setPadding(0, px(8), 0, 0)
    }

    private fun messageView(res: Int): View = TextView(context).apply {
        text = context.getString(res)
        setTextColor(colorText)
        textSize = 15f
        gravity = Gravity.CENTER
        setPadding(px(20), px(20), px(20), px(20))
    }

    companion object {
        const val PAGE_COUNT = 5
    }
}

/** パネルに出す項目の並びと長押しの割り当て。共通の設定（prefs_v2）に、操作の名前で持つ */
object PanelItems {
    const val KEY = "panelItems"
    const val KEY_LONG = "panelLongPress"

    /** 最初の並び（設定で項目を保存したことがないとき）。
     * 「このゲームの設定」は別の画面へ移る操作として「メニュー」の隣に置き、
     * 末尾の 3 つはゲーム中のメニューの末尾と同じ並び（リセット→一覧に戻る→状態を保存して一覧に戻る） */
    val DEFAULT: List<KeyMap.Action> = listOf(
        KeyMap.Action.QUICK_SAVE, KeyMap.Action.QUICK_LOAD, KeyMap.Action.FAST,
        KeyMap.Action.SLOW, KeyMap.Action.REWIND,
        KeyMap.Action.SCREENSHOT, KeyMap.Action.RECORD, KeyMap.Action.MENU,
        KeyMap.Action.GAME_SETTINGS, KeyMap.Action.RESET,
        KeyMap.Action.QUIT_TO_LIST, KeyMap.Action.SAVE_QUIT_TO_LIST,
    )

    /**
     * パネルに出せる操作（機能の割り当てから、一時停止を除いたもの）。
     * 一時停止は下画面のパネルには出さない（2026-12-18 のユーザー指示）。
     * 上の画面のメニューとキー割り当ての一時停止は従来どおりで、KeyMap.functionActions は変えない。
     * 保存済みの並び・長押しの読み込みもここで絞るので、過去に保存した並びに
     * 一時停止が入っていても、読み込んだ時点で落ちる（共通・ゲームごとの両方）
     */
    val panelActions: List<KeyMap.Action> = KeyMap.functionActions.filter { it != KeyMap.Action.PAUSE }

    /** 保存された文字列を並びにする。保存が無ければ null（呼び出し側が既定や共通の並びに倒す） */
    fun parse(raw: String?): List<KeyMap.Action>? {
        if (raw == null) return null
        return raw.split(',')
            .mapNotNull { name -> runCatching { KeyMap.Action.valueOf(name.trim()) }.getOrNull() }
            .filter { it in panelActions }
            .distinct()
    }

    fun serialize(items: List<KeyMap.Action>): String = items.joinToString(",") { it.name }

    /**
     * 共通の並びを読む。保存が無ければ DEFAULT。
     * 壊れた名前・機能ではない操作は捨てる。全部外した状態（空）もそのまま尊重する。
     */
    fun load(prefs: SharedPreferences): List<KeyMap.Action> = parse(runCatching { prefs.getString(KEY, null) }.getOrNull()) ?: DEFAULT

    fun save(prefs: SharedPreferences, items: List<KeyMap.Action>) {
        prefs.edit().putString(KEY, serialize(items)).apply()
    }

    /** 長押しの割り当て（"押す操作=長押しの操作" をカンマでつないだ文字列）を読み解く */
    fun parseLong(raw: String?): Map<KeyMap.Action, KeyMap.Action> {
        if (raw.isNullOrEmpty()) return emptyMap()
        val out = LinkedHashMap<KeyMap.Action, KeyMap.Action>()
        for (part in raw.split(',')) {
            val kv = part.split('=', limit = 2)
            if (kv.size != 2) continue
            val tap = runCatching { KeyMap.Action.valueOf(kv[0].trim()) }.getOrNull() ?: continue
            val long = runCatching { KeyMap.Action.valueOf(kv[1].trim()) }.getOrNull() ?: continue
            if (tap in panelActions && long in panelActions) out[tap] = long
        }
        return out
    }

    fun serializeLong(map: Map<KeyMap.Action, KeyMap.Action>): String =
        map.entries.joinToString(",") { (tap, long) -> "${tap.name}=${long.name}" }

    fun loadLong(prefs: SharedPreferences): Map<KeyMap.Action, KeyMap.Action> =
        parseLong(runCatching { prefs.getString(KEY_LONG, null) }.getOrNull())

    fun saveLong(prefs: SharedPreferences, map: Map<KeyMap.Action, KeyMap.Action>) {
        prefs.edit().putString(KEY_LONG, serializeLong(map)).apply()
    }
}
