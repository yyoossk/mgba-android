package com.mgba.emulator

import android.app.Presentation
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.SharedPreferences
import android.graphics.BitmapFactory
import android.graphics.Color
import android.hardware.display.DisplayManager
import android.os.BatteryManager
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.view.Display
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.view.ViewGroup
import android.widget.Button
import android.widget.FrameLayout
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
    /** ステートページ：タップ＝ロード（画面側の loadSlot） */
    val onSlotLoad: (Int) -> Unit,
    /** ステートページ：長押し＝セーブ（画面側の saveSlot。ロックの拒否・履歴の取り込みもそちら） */
    val onSlotSave: (Int) -> Unit,
    /** 情報ページ：今のゲームのメモ */
    val memo: () -> String,
    /** チートページ：全体スイッチ（マスター）がオンか */
    val cheatsMaster: () -> Boolean,
    /** チートページ：チートの一覧（モデルの順） */
    val cheats: () -> List<PanelCheat>,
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
) : DisplayManager.DisplayListener {
    private val dm = activity.getSystemService(DisplayManager::class.java)
    private var presentation: PanelPresentation? = null
    private var shownDisplayId = -1
    private var shownConfig: PanelConfig? = null
    private var page = -1 // -1 = まだ記録を読んでいない
    /** パネルのロック（この起動の間だけ。記録には残さない） */
    var locked = false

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
        return candidates.firstOrNull()
    }

    private fun update() {
        val cfg = panelConfig()
        // コントローラーモードでは項目が空でも出す。それ以外は、項目が無ければ出さない（従来どおり）
        val d = if (cfg.padMode || cfg.items.isNotEmpty()) pickDisplay() else null
        if (d == null) {
            dismiss()
            return
        }
        if (shownDisplayId == d.displayId && shownConfig == cfg) return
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
            )
        }.getOrElse {
            shownDisplayId = -1
            shownConfig = null
            return
        }
        presentation = created
        runCatching { created.show() }.onFailure {
            // 表示に失敗したときも閉じる（onCreate まで進んでいた場合の受け手・タイマーの後片付けを onStop にやらせる）
            runCatching { created.dismiss() }
            if (presentation === created) presentation = null
            shownDisplayId = -1
            shownConfig = null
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
) : Presentation(context, display) {
    private val handler = Handler(Looper.getMainLooper())
    private val longMs = ViewConfiguration.getLongPressTimeout().toLong()

    private var titleTv: TextView? = null
    private var playTv: TextView? = null
    private var battTv: TextView? = null
    private var clockTv: TextView? = null
    private var tabBtns: List<Button> = emptyList()
    private var modeBtn: Button? = null
    private var lockBtn: Button? = null
    private var lockBtnBg: android.graphics.drawable.Drawable? = null
    private var pageHolder: FrameLayout? = null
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
    /** いま押し続けている操作（ロックしたときに離すため） */
    private val pressedActions = HashSet<KeyMap.Action>()
    /** 長押し判定待ちの処理（閉じるときに取り消すため） */
    private val pendingLongs = HashSet<Runnable>()

    private val ticker = object : Runnable {
        override fun run() {
            updateStatus()
            handler.postDelayed(this, 10_000)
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

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (cfg.padMode) buildPadMode() else buildPanelMode()
        readBattery(null)
        runCatching { context.registerReceiver(battReceiver, IntentFilter(Intent.ACTION_BATTERY_CHANGED)) }
        handler.post(ticker)
        applyLock()
        resetDimTimer()
    }

    override fun onStop() {
        runCatching { context.unregisterReceiver(battReceiver) }
        handler.removeCallbacks(ticker)
        handler.removeCallbacks(dimRunnable)
        // 長押し判定待ちは取り消す（閉じた後に長押し側の操作が入りっぱなしになるのを防ぐ）
        for (r in pendingLongs.toList()) handler.removeCallbacks(r)
        pendingLongs.clear()
        // 押し続けている操作は全部離す（ロック時と同じ。閉じた後に巻き戻し・押している間ターボ等が効き続けないように）
        for (act in pressedActions.toList()) links.onAction(act, false, false)
        pressedActions.clear()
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
            setTextColor(0xFFB0BEC5.toInt())
            textSize = 13f
            gravity = Gravity.CENTER
        }, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = px(6) })
        o.addView(col, FrameLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.CENTER))
        return o
    }

    private fun newLockButton(): Button {
        val b = Button(context)
        b.textSize = 13f
        b.isAllCaps = false
        lockBtnBg = b.background
        // ロックの付け外しは、どちらも長押しだけ（誤って触れただけでは変わらない）
        b.setOnLongClickListener {
            val now = !isLocked()
            setLocked(now)
            applyLock()
            true
        }
        b.setOnClickListener { /* 長押し専用。タップでは何もしない */ }
        lockBtn = b
        return b
    }

    private fun buildPanelMode() {
        val rootF = FrameLayout(context)
        val col = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(px(10), px(8), px(10), px(10))
            setBackgroundColor(Color.rgb(13, 17, 23))
        }
        // 状態表示の帯（全ページ共通で常に出す）
        val status = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(px(2), 0, px(2), px(4))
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
        battTv = statusText()
        status.addView(battTv, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { marginStart = px(10) })
        clockTv = statusText()
        status.addView(clockTv, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { marginStart = px(10) })
        col.addView(status)
        // ページの切り替え＋モード切り替え＋ロック
        val tabs = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            setPadding(0, px(2), 0, px(6))
        }
        val labels = listOf(
            R.string.panel_tab_actions, R.string.panel_tab_states, R.string.panel_tab_cheats,
            R.string.panel_tab_quickset, R.string.panel_tab_info,
        )
        tabBtns = labels.mapIndexed { i, res ->
            Button(context).apply {
                text = context.getString(res)
                textSize = 13f
                isAllCaps = false
                setOnClickListener { if (!isLocked()) showPage(i) }
            }
        }
        for (b in tabBtns) tabs.addView(b, LinearLayout.LayoutParams(0, px(48), 1f).apply { marginStart = px(2); marginEnd = px(2) })
        modeBtn = Button(context).apply {
            text = context.getString(R.string.panel_to_controller)
            textSize = 13f
            isAllCaps = false
            setOnClickListener { if (!isLocked()) links.onModeChange(true) }
        }
        tabs.addView(modeBtn, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, px(48)).apply { marginStart = px(4) })
        tabs.addView(newLockButton(), LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, px(48)).apply { marginStart = px(4) })
        col.addView(tabs)
        // ページの中身（ロック中はこの上に覆いを出す）
        val holder = FrameLayout(context)
        pageHolder = holder
        val lo = newLockOverlay()
        lockOverlay = lo
        val wrap = FrameLayout(context)
        wrap.addView(holder, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
        wrap.addView(lo, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
        col.addView(wrap, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))
        rootF.addView(col)
        val dim = newDimOverlay()
        dimOverlay = dim
        rootF.addView(dim, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
        setContentView(rootF)
        showPage(getPage())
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
            textSize = 13f
            isAllCaps = false
            alpha = 0.85f
            setOnClickListener { links.onModeChange(false) }
        }
        rootF.addView(back, FrameLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, px(44), Gravity.TOP or Gravity.CENTER_HORIZONTAL).apply { topMargin = px(6) })
        // ロックボタン（戻すボタンの右隣ではなく、右上。覆いより上）
        rootF.addView(newLockButton(), FrameLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, px(44), Gravity.TOP or Gravity.END).apply { topMargin = px(6); marginEnd = px(6) })
        setContentView(rootF)
    }

    private fun statusText(): TextView = TextView(context).apply {
        setTextColor(0xFFCFD8DC.toInt())
        textSize = 13f
        maxLines = 1
    }

    // ---------- ロック・暗転 ----------

    private fun applyLock() {
        val locked = isLocked()
        lockOverlay?.visibility = if (locked) View.VISIBLE else View.GONE
        lockBtn?.let { b ->
            b.text = context.getString(if (locked) R.string.panel_locked else R.string.panel_lock_btn)
            if (locked) b.setBackgroundColor(0xFFB3261E.toInt()) else b.background = lockBtnBg
        }
        val a = if (locked) 0.45f else 1f
        for (b in tabBtns) b.alpha = a
        modeBtn?.alpha = a
        if (locked) {
            // 押し続けている操作は全部離す（ロック中に効き続けないように）
            for (act in pressedActions.toList()) links.onAction(act, false, false)
            pressedActions.clear()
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
            // 暗くなっている間は、触れても戻すだけ（下のボタンには渡さない）
            if (ev.actionMasked == MotionEvent.ACTION_DOWN) setDimmed(false)
            return true
        }
        resetDimTimer()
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
        if (battLevel >= 0) {
            battTv?.text = "$battLevel%"
            battTv?.setTextColor(BatteryIndicator.levelColor(battLevel, battCharging))
        }
        // スライダーは、触っていないときだけ今の値に合わせ直す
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
        tabBtns.forEachIndexed { i, b ->
            val on = i == p
            b.setTextColor(if (on) Color.WHITE else 0xFF90A4AE.toInt())
            b.typeface = if (on) android.graphics.Typeface.DEFAULT_BOLD else android.graphics.Typeface.DEFAULT
        }
        val holder = pageHolder ?: return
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
    }

    /** クイック操作：項目を格子に並べる（従来のページ） */
    private fun actionsView(): View {
        val root = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL }
        val cols = cfg.cols.coerceIn(2, 4)
        val btnH = px((76 * cfg.btnScale).toInt().coerceAtLeast(48))
        for (rowItems in cfg.items.chunked(cols)) {
            val row = LinearLayout(context).apply { orientation = LinearLayout.HORIZONTAL }
            for (action in rowItems) row.addView(panelButton(action, cfg.longPress[action]), LinearLayout.LayoutParams(0, btnH, 1f).apply {
                marginStart = px(5); marginEnd = px(5); topMargin = px(5); bottomMargin = px(5)
            })
            repeat(cols - rowItems.size) { row.addView(View(context), LinearLayout.LayoutParams(0, btnH, 1f).apply { marginStart = px(5); marginEnd = px(5) }) }
            root.addView(row, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        }
        return root
    }

    private fun panelButton(action: KeyMap.Action, longAction: KeyMap.Action?): Button {
        val b = Button(context)
        b.text = action.label(context)
        b.textSize = 15f
        b.isAllCaps = false
        var longFired = false
        var pending: Runnable? = null
        // 押している間だけ効く操作（巻き戻し・押している間ターボ）もあるので、クリックではなく押す・離すをそのまま渡す。
        // 長押しの操作があるボタンは、押した瞬間にはまだ出さず、長押しと判定されたら長押し側、
        // それより早く離したらタップ側を押してすぐ離す（長押し側が無いボタンは従来どおり押した瞬間に効く）
        b.setOnTouchListener { v, e ->
            if (isLocked()) return@setOnTouchListener true
            when (e.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    v.isPressed = true
                    if (longAction == null) {
                        pressedActions += action
                        links.onAction(action, true, true)
                    } else {
                        longFired = false
                        val r = Runnable {
                            if (isLocked()) return@Runnable
                            longFired = true
                            pressedActions += longAction
                            links.onAction(longAction, true, true)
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
                    if (longAction != null && !longFired) {
                        links.onAction(action, true, true)
                        links.onAction(action, false, false)
                    } else {
                        val a = if (longFired && longAction != null) longAction else action
                        if (pressedActions.remove(a)) links.onAction(a, false, false)
                    }
                    v.performClick()
                    true
                }
                MotionEvent.ACTION_CANCEL -> {
                    v.isPressed = false
                    pending?.let { handler.removeCallbacks(it); pendingLongs.remove(it) }
                    pending = null
                    val a = if (longFired && longAction != null) longAction else action
                    if (pressedActions.remove(a)) links.onAction(a, false, false)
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
            setTextColor(0xFF90A4AE.toInt())
            textSize = 12f
            setPadding(px(6), 0, px(6), px(4))
        })
        val fmt = SimpleDateFormat("M/d HH:mm", Locale.JAPAN)
        for (s in links.slots()) {
            val row = LinearLayout(context).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                setPadding(px(8), px(6), px(8), px(6))
                setBackgroundResource(android.R.drawable.list_selector_background)
            }
            val bmp = s.thumbPath?.let { thumbFor(it) }
            if (bmp != null) {
                row.addView(ImageView(context).apply {
                    setImageBitmap(bmp)
                    scaleType = ImageView.ScaleType.FIT_CENTER
                    setBackgroundColor(0xFF263238.toInt())
                }, LinearLayout.LayoutParams(px(84), px(63)))
            } else {
                row.addView(TextView(context).apply {
                    text = context.getString(R.string.slot_label, s.slot)
                    setTextColor(0xFF78909C.toInt())
                    textSize = 12f
                    gravity = Gravity.CENTER
                    setBackgroundColor(0xFF263238.toInt())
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
                setTextColor(0xFF90A4AE.toInt())
                textSize = 12f
            })
            row.addView(texts, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
            row.setOnClickListener {
                if (isLocked()) return@setOnClickListener
                links.onSlotLoad(s.slot)
            }
            row.setOnLongClickListener {
                if (isLocked()) return@setOnLongClickListener true
                links.onSlotSave(s.slot)
                // 保存すると画像と日時が変わるので、このページを作り直す
                handler.post { if (getPage() == 1) showPage(1) }
                true
            }
            col.addView(row, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        }
        scroll.addView(col)
        return scroll
    }

    /** チート：今のゲームのチートのオン・オフ（全体がオフなら、その旨だけ出す） */
    private fun cheatsView(): View {
        if (!links.cheatsMaster()) return messageView(R.string.panel_cheat_master_off)
        val list = links.cheats()
        if (list.isEmpty()) return messageView(R.string.panel_cheat_none)
        val scroll = ScrollView(context)
        val col = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(px(4), px(2), px(4), px(4))
        }
        list.forEachIndexed { index, c ->
            val row = LinearLayout(context).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                setPadding(px(8), px(4), px(8), px(4))
            }
            val sw = Switch(context)
            sw.isChecked = c.enabled
            var reverting = false
            sw.setOnCheckedChangeListener { _, on ->
                if (reverting) return@setOnCheckedChangeListener
                if (isLocked()) {
                    // ロック中は変えない（スイッチの見た目だけ元に戻す）
                    reverting = true
                    sw.isChecked = !on
                    reverting = false
                } else links.onCheatToggle(index, on)
            }
            row.addView(sw)
            row.addView(TextView(context).apply {
                text = c.name
                setTextColor(Color.WHITE)
                textSize = 15f
            }, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply { marginStart = px(8) })
            col.addView(row, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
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
            val row = LinearLayout(context).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                setPadding(px(10), px(10), px(10), px(10))
                setBackgroundResource(android.R.drawable.list_selector_background)
            }
            row.addView(TextView(context).apply {
                text = qs.label
                setTextColor(Color.WHITE)
                textSize = 15f
            }, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
            row.addView(TextView(context).apply {
                text = qs.value
                setTextColor(0xFF82B1FF.toInt())
                textSize = 15f
                maxLines = 1
                ellipsize = android.text.TextUtils.TruncateAt.END
            }, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT))
            row.setOnClickListener {
                if (isLocked()) return@setOnClickListener
                links.onQuickSetting(qs.id)
                // 値が変わるので、このページを作り直す
                handler.post { if (getPage() == 3) showPage(3) }
            }
            col.addView(row, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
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
        bb.max = 100
        bb.progress = brightnessProgress()
        bb.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(bar: SeekBar?, progress: Int, fromUser: Boolean) {
                if (!fromUser) return
                if (isLocked()) {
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
        vb.max = links.volumeMax().coerceAtLeast(1)
        vb.progress = links.volume().coerceIn(0, vb.max)
        vb.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(bar: SeekBar?, progress: Int, fromUser: Boolean) {
                if (!fromUser) return
                if (isLocked()) {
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
            setTextColor(0xFFECEFF1.toInt())
            textSize = 14f
        })
        scroll.addView(col)
        return scroll
    }

    private fun sliderLabel(res: Int): TextView = TextView(context).apply {
        text = context.getString(res)
        setTextColor(0xFFCFD8DC.toInt())
        textSize = 13f
        setPadding(0, px(8), 0, 0)
    }

    private fun messageView(res: Int): View = TextView(context).apply {
        text = context.getString(res)
        setTextColor(0xFFCFD8DC.toInt())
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

    /** 最初の並び（設定で項目を保存したことがないとき） */
    val DEFAULT: List<KeyMap.Action> = listOf(
        KeyMap.Action.QUICK_SAVE, KeyMap.Action.QUICK_LOAD, KeyMap.Action.FAST,
        KeyMap.Action.SCREENSHOT, KeyMap.Action.PAUSE, KeyMap.Action.MENU,
    )

    /** 保存された文字列を並びにする。保存が無ければ null（呼び出し側が既定や共通の並びに倒す） */
    fun parse(raw: String?): List<KeyMap.Action>? {
        if (raw == null) return null
        return raw.split(',')
            .mapNotNull { name -> runCatching { KeyMap.Action.valueOf(name.trim()) }.getOrNull() }
            .filter { it in KeyMap.functionActions }
            .distinct()
    }

    fun serialize(items: List<KeyMap.Action>): String = items.joinToString(",") { it.name }

    /**
     * 共通の並びを読む。保存が無ければ DEFAULT。
     * 壊れた名前・機能ではない操作は捨てる。全部外した状態（空）もそのまま尊重する。
     */
    fun load(prefs: SharedPreferences): List<KeyMap.Action> = parse(prefs.getString(KEY, null)) ?: DEFAULT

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
            if (tap in KeyMap.functionActions && long in KeyMap.functionActions) out[tap] = long
        }
        return out
    }

    fun serializeLong(map: Map<KeyMap.Action, KeyMap.Action>): String =
        map.entries.joinToString(",") { (tap, long) -> "${tap.name}=${long.name}" }

    fun loadLong(prefs: SharedPreferences): Map<KeyMap.Action, KeyMap.Action> =
        parseLong(prefs.getString(KEY_LONG, null))

    fun saveLong(prefs: SharedPreferences, map: Map<KeyMap.Action, KeyMap.Action>) {
        prefs.edit().putString(KEY_LONG, serializeLong(map)).apply()
    }
}
