package com.mgba.emulator

import android.app.Activity
import android.content.Context
import android.content.DialogInterface
import android.view.KeyEvent
import androidx.appcompat.app.AlertDialog
import java.util.Locale

/**
 * メニュー（ダイアログ・一覧）をコントローラーで操作するときの「決定」と「キャンセル」のボタン。
 *   国内式：◯（右のボタン）で決定、✕（下のボタン）でキャンセル
 *   国外式：✕（下のボタン）で決定、◯（右のボタン）でキャンセル
 *   設定「メニューの決定ボタン」：自動（日本語なら国内式）・国内式・国外式
 */
object MenuKeys {
    /** ◯（右のボタン）で決定するか */
    fun circleConfirms(context: Context): Boolean =
        when (runCatching { GameConfig.globalPrefs(context).getString("menuConfirm", "auto") }.getOrDefault("auto")) {
            "circle" -> true
            "cross" -> false
            else -> Locale.getDefault().language == "ja" // 外付けのコントローラーと同じ（端末で変えない）
        }

    /** AYN Thor（ボタンの名前が任天堂式：右 = A、下 = B、上 = X、左 = Y） */
    fun isAynThor(): Boolean = thor

    /**
     * 端末の名前（メーカー・ブランド・型番・機種コード・製品名・基板）のどこかに「thor」があれば AYN Thor とみなす。
     * 前は「ayn」も要るようにしていたが、Thor の中にはメーカー名に「AYN」が入っていないものがあり、見分けられていなかった
     * （LineageOS などの機種コードは odin2thor）。
     */
    private val thor: Boolean by lazy {
        val b = android.os.Build::class.java
        val parts = listOf(android.os.Build.MANUFACTURER, android.os.Build.BRAND, android.os.Build.MODEL, android.os.Build.DEVICE,
            android.os.Build.PRODUCT, android.os.Build.HARDWARE, android.os.Build.BOARD) + runCatching { b.getField("SOC_MODEL").get(null) as? String }.getOrNull()
        parts.filterNotNull().joinToString(" ").lowercase(Locale.ROOT).contains("thor")
    }

    /** 端末の名前（このアプリについて に出す。ボタンの扱いを確かめるため） */
    fun deviceInfo(): String = listOf(android.os.Build.MANUFACTURER, android.os.Build.BRAND, android.os.Build.MODEL, android.os.Build.DEVICE)
        .joinToString(" / ")

    /**
     * ゲーム機の本体のボタン（AYN Thor など）の番号（v1.11.5）。
     * これまでの報告（どの版でも同じ説明で筋が通るもの）：
     *   Thor は本体のボタンを、書いてある文字の位置（右が A、下が B）ではなく、Xbox の並び（下が A、右が B）の番号で届けない。
     *   書いてある文字どおり（右の A ＝ BUTTON_A、下の B ＝ BUTTON_B）で届くため、そのまま使うと
     *   ゲームでは A と B が逆、メニューでは A で戻る、になっていた（v1.4.1・v1.5.0・v1.5.2・v1.11.3 で報告）。
     *   外付けのコントローラー（右のボタン ＝ BUTTON_B ＝ ゲームの A・決定）と同じ動きにするには、A・B と X・Y を入れ替える。
     * 設定「本体のボタン」：auto ＝ AYN Thor だけ入れ替え、ほかはそのまま／swap ＝ 入れ替え／off ＝ そのまま
     */
    fun padKey(context: Context, event: KeyEvent): Int {
        val code = event.keyCode
        val face = code == KeyEvent.KEYCODE_BUTTON_A || code == KeyEvent.KEYCODE_BUTTON_B || code == KeyEvent.KEYCODE_BUTTON_X || code == KeyEvent.KEYCODE_BUTTON_Y
        val dev = event.device ?: return code
        if (dev.isVirtual) return code
        // 「本体のボタンを合わせる」で覚えたコントローラー：覚えた番号から、外付けと同じ番号に直す
        //   A → BUTTON_B（外付けの右）、B → BUTTON_A（外付けの下）、X → BUTTON_X、Y → BUTTON_Y
        when (PadCalibrate.which(context, event)) {
            1 -> return KeyEvent.KEYCODE_BUTTON_B
            2 -> return KeyEvent.KEYCODE_BUTTON_A
            3 -> return KeyEvent.KEYCODE_BUTTON_X
            4 -> return KeyEvent.KEYCODE_BUTTON_Y
        }
        if (PadCalibrate.calibrated(context, dev)) return code
        val prefs = GameConfig.globalPrefs(context)
        val mode = runCatching { prefs.getString("builtinPadLayout", "auto") }.getOrNull() ?: "auto"
        if (mode == "swap") return if (face) swapFace(code) else code
        if (mode == "off") return code
        // v1.16.0：RetroArch の機器別の自動設定（215 機種）にある機器なら、それに従う
        PadAutoconfig.map(context, dev, code)?.let { return it }
        if (!face) return code
        // 自動設定にない AYN の本体（名前が違うときなど）：RetroArch の Odin と同じ並び
        //   任天堂の並び：右の A ＝ BUTTON_A で届く → A・B を入れ替える。Xbox の並び：そのまま。X・Y は書いてある文字どおり
        if (isAynDevice(dev)) return if (aynXboxMode(dev)) code else when (code) {
            KeyEvent.KEYCODE_BUTTON_A -> KeyEvent.KEYCODE_BUTTON_B
            KeyEvent.KEYCODE_BUTTON_B -> KeyEvent.KEYCODE_BUTTON_A
            else -> code
        }
        return code
    }

    /**
     * コントローラー（ゲームパッド・ジョイスティック・十字キー付き入力）が
     * 1 つでもつながっているか。エミュレーター画面側の判定と同じ条件。
     */
    fun controllerConnected(context: Context): Boolean {
        for (id in android.view.InputDevice.getDeviceIds()) {
            val dev = android.view.InputDevice.getDevice(id) ?: continue
            val s = dev.sources
            if (s and android.view.InputDevice.SOURCE_GAMEPAD != 0 ||
                s and android.view.InputDevice.SOURCE_JOYSTICK != 0 ||
                s and android.view.InputDevice.SOURCE_DPAD != 0
            ) return true
        }
        return false
    }

    // ---- ダイアログを開いた入力の種類（タッチかキーか）の記録と判定 ----
    // 青い表示（フォーカス中のボタンのピル）はタップでは移らないため、タップで開いた
    // ダイアログに初期フォーカスを入れると「タップしていない方が青い」見え方になる。
    // そこで「最後に使われた入力の種類」を記録し、タップで開かれたときは入れない。

    @Volatile private var lastInputTouch: Boolean? = null
    @Volatile private var lastInputAtMs: Long = 0L

    /** 入力があったことを記録する（タッチ＝true、キー＝false）。窓の受け口の包みから呼ばれる */
    fun noteDialogInput(touch: Boolean) {
        lastInputTouch = touch
        lastInputAtMs = android.os.SystemClock.uptimeMillis()
    }

    /** 記録した入力が「この入力でダイアログが開かれた」と言える新しさ（ミリ秒） */
    private const val INPUT_FRESH_MS = 1500L

    /**
     * ダイアログがタップ（タッチ）で開かれたかどうか。
     * ・直近（[INPUT_FRESH_MS] 以内）に記録された入力があれば、それが開いた入力なのでその種類で決める
     * ・記録が古い／無いときは、画面の窓がいまタッチモードかどうかで決める
     *   （タップで開かれたときは、そのタップで画面の窓がタッチモードになっている。
     *    コントローラーのキーで開かれたときはタッチモードではない）
     * ・画面が取れないときは false（従来どおりフォーカスを入れる側に倒す）
     */
    fun openedByTouch(context: Context): Boolean =
        resolveOpenedByTouch(lastInputTouch, lastInputAtMs, android.os.SystemClock.uptimeMillis(),
            activityOf(context)?.window?.decorView?.isInTouchMode)

    /** [openedByTouch] の判定だけを切り出したもの（ハーネスで両側を確認するため） */
    fun resolveOpenedByTouch(lastTouch: Boolean?, lastAtMs: Long, nowMs: Long, activityInTouchMode: Boolean?): Boolean {
        if (lastTouch != null && nowMs - lastAtMs in 0..INPUT_FRESH_MS) return lastTouch
        return activityInTouchMode ?: false
    }

    /** 初期フォーカスを入れるのは、コントローラー接続時で、タップで開かれていないときだけ */
    fun shouldArmInitialFocus(controller: Boolean, openedByTouch: Boolean): Boolean =
        controller && !openedByTouch

    private fun activityOf(context: Context): Activity? {
        var c: Context? = context
        while (c is android.content.ContextWrapper) {
            if (c is Activity) return c
            c = c.baseContext
        }
        return null
    }

    private val watchedWindows: MutableSet<android.view.Window> =
        java.util.Collections.synchronizedSet(
            java.util.Collections.newSetFromMap(java.util.WeakHashMap<android.view.Window, Boolean>()))

    /**
     * 窓に届く入力の種類を記録し始める（同じ窓には一度だけ）。
     * 受け口（Window.Callback）を包むだけで、処理そのものは元の受け口へ全てそのまま渡す。
     */
    fun watchWindowInput(window: android.view.Window?) {
        val w = window ?: return
        val base = w.callback ?: return
        if (base is InputKindCallback) return
        if (!watchedWindows.add(w)) return
        w.callback = InputKindCallback(base)
    }

    /** 画面（Activity）の窓の入力を記録し始める */
    fun watchActivityInput(context: Context) {
        watchWindowInput(activityOf(context)?.window)
    }

    /** 入力の種類だけを見て記録する受け口の包み。中身の処理は全て元の受け口に委ねる */
    private class InputKindCallback(private val base: android.view.Window.Callback) : android.view.Window.Callback {
        override fun dispatchTouchEvent(event: android.view.MotionEvent): Boolean {
            if (event.actionMasked == android.view.MotionEvent.ACTION_DOWN) noteDialogInput(true)
            return base.dispatchTouchEvent(event)
        }

        override fun dispatchKeyEvent(event: KeyEvent): Boolean {
            if (event.action == KeyEvent.ACTION_DOWN) noteDialogInput(false)
            return base.dispatchKeyEvent(event)
        }

        override fun dispatchGenericMotionEvent(event: android.view.MotionEvent): Boolean {
            // マウスのボタンはタップと同じ扱いにする（軸の動きだけでは記録しない）
            if (event.actionMasked == android.view.MotionEvent.ACTION_BUTTON_PRESS) noteDialogInput(true)
            return base.dispatchGenericMotionEvent(event)
        }

        override fun dispatchKeyShortcutEvent(event: KeyEvent): Boolean = base.dispatchKeyShortcutEvent(event)
        override fun dispatchTrackballEvent(event: android.view.MotionEvent): Boolean = base.dispatchTrackballEvent(event)
        override fun dispatchPopulateAccessibilityEvent(event: android.view.accessibility.AccessibilityEvent): Boolean =
            base.dispatchPopulateAccessibilityEvent(event)
        override fun onCreatePanelView(featureId: Int): android.view.View? = base.onCreatePanelView(featureId)
        override fun onCreatePanelMenu(featureId: Int, menu: android.view.Menu): Boolean = base.onCreatePanelMenu(featureId, menu)
        override fun onPreparePanel(featureId: Int, view: android.view.View?, menu: android.view.Menu): Boolean =
            base.onPreparePanel(featureId, view, menu)
        override fun onMenuOpened(featureId: Int, menu: android.view.Menu): Boolean = base.onMenuOpened(featureId, menu)
        override fun onMenuItemSelected(featureId: Int, item: android.view.MenuItem): Boolean = base.onMenuItemSelected(featureId, item)
        override fun onWindowAttributesChanged(attrs: android.view.WindowManager.LayoutParams) = base.onWindowAttributesChanged(attrs)
        override fun onContentChanged() = base.onContentChanged()
        override fun onWindowFocusChanged(hasFocus: Boolean) = base.onWindowFocusChanged(hasFocus)
        override fun onAttachedToWindow() = base.onAttachedToWindow()
        override fun onDetachedFromWindow() = base.onDetachedFromWindow()
        override fun onPanelClosed(featureId: Int, menu: android.view.Menu) = base.onPanelClosed(featureId, menu)
        override fun onSearchRequested(): Boolean = base.onSearchRequested()
        override fun onSearchRequested(searchEvent: android.view.SearchEvent): Boolean = base.onSearchRequested(searchEvent)
        override fun onWindowStartingActionMode(callback: android.view.ActionMode.Callback): android.view.ActionMode? =
            base.onWindowStartingActionMode(callback)
        override fun onWindowStartingActionMode(callback: android.view.ActionMode.Callback, type: Int): android.view.ActionMode? =
            base.onWindowStartingActionMode(callback, type)
        override fun onActionModeStarted(mode: android.view.ActionMode) = base.onActionModeStarted(mode)
        override fun onActionModeFinished(mode: android.view.ActionMode) = base.onActionModeFinished(mode)
    }

    /**
     * コントローラー接続時だけ、開いた直後のダイアログに最初の選択を入れる。
     * 何も選択されていない状態（ボタンや十字キーを 1 回押して初めて選択が出る）を直すための共通処理。
     * ・一覧（ListView）があるダイアログ：チェック済みの行（無ければ先頭の行）を選ぶ
     * ・ボタンだけのダイアログ：画面で一番左のボタンを選ぶ（選択肢は左が初期選択）
     *   ただし呼び出し側が [preferredButton]（AlertDialog.BUTTON_*）を指定した場合は
     *   そのボタンを選ぶ。中立ボタンが一番左に来るダイアログ（更新の案内など）で、
     *   左端のボタンを選んだことに見せたくない場合に使う
     * 既にどこかへフォーカスがある場合（呼び出し側が位置を復元した場合・入力欄など）は何もしない。
     * 位置の記憶がある画面では、呼び出し側の復元がこの後（同じレイアウト内）に走って上書きするので壊れない。
     * タッチのみのときは今までどおり何もしない（ハイライトを強制しない）。
     * タップで開かれたとき（[openedByTouch]）も何もしない：選択の表示（青いピル）は
     * タップしたボタンへ移らないため、開いたときに付けると「タップしていない方が青い」
     * 見え方になる（実機報告）。コントローラーのキーで開かれたときは今までどおり付ける。
     */
    fun armDialogInitialFocus(d: androidx.appcompat.app.AlertDialog, preferredButton: Int = 0, openedByTouch: Boolean = false) {
        val w = d.window ?: return
        val decor = w.decorView
        decor.viewTreeObserver.addOnGlobalLayoutListener(object : android.view.ViewTreeObserver.OnGlobalLayoutListener {
            override fun onGlobalLayout() {
                decor.viewTreeObserver.removeOnGlobalLayoutListener(this)
                if (!d.isShowing) return
                if (!shouldArmInitialFocus(controllerConnected(d.context), openedByTouch)) return
                val focused = w.currentFocus
                if (focused != null && focused !== decor) return // 既に選択・入力先がある
                val lv = findListView(decor)
                if (lv != null && lv.adapter != null && lv.adapter.count > 0) {
                    if (lv.hasFocus()) return
                    var pos = -1
                    if (lv.choiceMode == android.widget.AbsListView.CHOICE_MODE_SINGLE) {
                        val cp = lv.checkedItemPosition
                        if (cp in 0 until lv.adapter.count) pos = cp
                    } else if (lv.choiceMode == android.widget.AbsListView.CHOICE_MODE_MULTIPLE) {
                        val checks = lv.checkedItemPositions
                        for (i in 0 until lv.adapter.count) if (checks.get(i, false)) { pos = i; break }
                    }
                    if (pos < 0) {
                        for (i in 0 until lv.adapter.count) if (lv.adapter.isEnabled(i)) { pos = i; break }
                    }
                    if (pos >= 0) {
                        lv.requestFocusFromTouch()
                        lv.setSelection(pos)
                    }
                    return
                }
                // ボタンだけのダイアログ：一番左のボタン（出ているものだけ）
                val buttons = listOfNotNull(
                    d.getButton(androidx.appcompat.app.AlertDialog.BUTTON_POSITIVE),
                    d.getButton(androidx.appcompat.app.AlertDialog.BUTTON_NEGATIVE),
                    d.getButton(androidx.appcompat.app.AlertDialog.BUTTON_NEUTRAL),
                ).filter { it.visibility == android.view.View.VISIBLE && it.isEnabled }
                if (buttons.isEmpty()) return
                if (buttons.any { it.hasFocus() }) return
                // 呼び出し側がボタンを指定していて、それが出ていて使えるならそちらを選ぶ
                if (preferredButton != 0) {
                    val preferred = d.getButton(preferredButton)
                    if (preferred != null && preferred in buttons) {
                        preferred.requestFocusFromTouch()
                        preferred.requestFocus()
                        return
                    }
                }
                val xy = IntArray(2)
                val leftmost = buttons.minByOrNull { it.getLocationOnScreen(xy); xy[0] } ?: return
                leftmost.requestFocusFromTouch()
                leftmost.requestFocus()
            }
        })
    }

    /**
     * 一覧だけの画面（履歴・重複・同期の記録など）用：コントローラー接続時だけ、
     * 行が出た最初の表示で先頭の行へ選択を入れる。行がまだ無い間は待つ。
     * 既にどこかへ選択があるとき・タッチのみのときは何もしない。
     */
    fun armRecyclerInitialFocus(rv: androidx.recyclerview.widget.RecyclerView) {
        rv.viewTreeObserver.addOnGlobalLayoutListener(object : android.view.ViewTreeObserver.OnGlobalLayoutListener {
            override fun onGlobalLayout() {
                val adapter = rv.adapter
                if (adapter == null || adapter.itemCount == 0) return // 行が出るまで待つ
                rv.viewTreeObserver.removeOnGlobalLayoutListener(this)
                if (!controllerConnected(rv.context)) return
                if (rv.focusedChild != null) return // 既にどこかの行が選択を持っている（一覧自身が持っている状態は除く）
                rv.scrollToPosition(0)
                rv.postOnAnimation(object : Runnable {
                    private var tries = 0
                    override fun run() {
                        val holder = rv.findViewHolderForAdapterPosition(0)
                        if (holder != null) {
                            holder.itemView.requestFocusFromTouch()
                            holder.itemView.requestFocus()
                        } else if (++tries < 10) {
                            rv.postOnAnimation(this)
                        }
                    }
                })
            }
        })
    }

    /** [armRecyclerInitialFocus] の ListView 版 */
    fun armListViewInitialFocus(lv: android.widget.ListView) {
        lv.viewTreeObserver.addOnGlobalLayoutListener(object : android.view.ViewTreeObserver.OnGlobalLayoutListener {
            override fun onGlobalLayout() {
                if (lv.adapter == null || lv.adapter.count == 0) return
                lv.viewTreeObserver.removeOnGlobalLayoutListener(this)
                if (!controllerConnected(lv.context)) return
                if (lv.hasFocus()) return
                lv.requestFocusFromTouch()
                lv.setSelection(0)
            }
        })
    }

    private fun findListView(root: android.view.View): android.widget.ListView? {
        if (root is android.widget.ListView) return root
        if (root is android.view.ViewGroup) {
            for (i in 0 until root.childCount) findListView(root.getChildAt(i))?.let { return it }
        }
        return null
    }

    /**
     * 端末自身の「戻る」操作か（仮想デバイスから来たもの）。
     * コントローラーの B が「戻る」(KEYCODE_BACK) のキーそのもので届くことがあり、それは false。
     * アプリを閉じてよいのは端末自身の「戻る」だけ、の見分けに使う（v1.16.11）
     */
    fun isSystemBack(event: KeyEvent): Boolean {
        val d = event.device ?: return true
        if (!d.isVirtual) return false
        val src = event.source
        return src and android.view.InputDevice.SOURCE_GAMEPAD == 0 &&
            src and android.view.InputDevice.SOURCE_JOYSTICK == 0
    }

    /** コントローラー（ゲームパッド・本体のボタン）から来たボタンか（画面の「戻る」操作・キーボードではない） */
    fun fromPad(event: KeyEvent): Boolean {
        val d = event.device ?: return false
        if (d.isVirtual) return false
        val src = event.source
        return src and android.view.InputDevice.SOURCE_GAMEPAD == android.view.InputDevice.SOURCE_GAMEPAD ||
            src and android.view.InputDevice.SOURCE_JOYSTICK == android.view.InputDevice.SOURCE_JOYSTICK ||
            (event.keyCode in KeyEvent.KEYCODE_BUTTON_A..KeyEvent.KEYCODE_BUTTON_MODE)
    }

    /** AYN の本体のコントローラー（Android には「Odin Handheld」「Odin Controller」「Ayn Odin」などの名前で届く） */
    fun isAynDevice(dev: android.view.InputDevice): Boolean {
        val n = (dev.name ?: "").lowercase(Locale.ROOT)
        return n.contains("ayn") || n.contains("odin") || (dev.vendorId == 8224 && (dev.productId == 273 || dev.productId == 274))
    }

    /** AYN の本体が Xbox の並びになっている（本体の設定） */
    private fun aynXboxMode(dev: android.view.InputDevice): Boolean =
        dev.productId == 274 || (dev.name ?: "").lowercase(Locale.ROOT).contains("xbox")

    private fun swapFace(code: Int): Int {
        // 入れ替えるのは A・B だけ。X・Y は書いてある文字どおり（X＝A の連射・Y＝B の連射が入れ替わらないように。v1.16.10）
        // （自動の AYN の扱いでも、X・Y はそのままにしている）
        return when (code) {
            KeyEvent.KEYCODE_BUTTON_A -> KeyEvent.KEYCODE_BUTTON_B
            KeyEvent.KEYCODE_BUTTON_B -> KeyEvent.KEYCODE_BUTTON_A
            else -> code
        }
    }

    /** メニュー用のボタンの番号：ゲーム中と同じ（外付けのコントローラーと同じ扱い） */
    fun menuPadKey(context: Context, event: KeyEvent): Int = padKey(context, event)

    /** コントローラーのボタンを、決定（DPAD_CENTER）・キャンセル（BACK）に置き換える。それ以外は null */
    fun translate(context: Context, keyCode: Int): Int? {
        val circle = circleConfirms(context)
        return when (keyCode) {
            KeyEvent.KEYCODE_BUTTON_B -> if (circle) KeyEvent.KEYCODE_DPAD_CENTER else KeyEvent.KEYCODE_BACK
            KeyEvent.KEYCODE_BUTTON_A -> if (circle) KeyEvent.KEYCODE_BACK else KeyEvent.KEYCODE_DPAD_CENTER
            else -> null
        }
    }

    /** 画面（Activity）でのキー：置き換えたキーを返す（置き換えないなら元のまま） */
    /** メニューでの決定・戻る（覚えた本体の A・B を先に見る。A ＝ 決定、B ＝ 戻る） */
    fun menuTranslate(context: Context, event: KeyEvent): Int? = when (PadCalibrate.which(context, event)) {
        1 -> KeyEvent.KEYCODE_DPAD_CENTER
        2 -> KeyEvent.KEYCODE_BACK
        3, 4 -> null
        else -> translate(context, menuPadKey(context, event))
    }

    fun translated(context: Context, event: KeyEvent): KeyEvent {
        val to = menuTranslate(context, event) ?: return event
        return KeyEvent(event.downTime, event.eventTime, event.action, to, event.repeatCount, event.metaState,
            event.deviceId, event.scanCode, event.flags, event.source)
    }
}

/** コントローラーの決定・キャンセルの設定に従うダイアログ（アプリのダイアログはすべてこれで作る） */
open class PadDialog(context: Context) : AlertDialog.Builder(context) {
    private var userKeys = false

    /** 初期の選択を入れるボタン（AlertDialog.BUTTON_*。0 = 従来通り一番左のボタン）。
     *  中立ボタンが一番左に置かれるダイアログで、左端のボタンを選んだことに
     *  見せたくない場合に、呼び出し側が主ボタン（肯定）を指定する */
    var initialFocusButton: Int = 0

    override fun setOnKeyListener(onKeyListener: DialogInterface.OnKeyListener?): AlertDialog.Builder {
        userKeys = onKeyListener != null // ボタンの割り当ての画面など、キーをそのまま受け取るダイアログ
        return super.setOnKeyListener(onKeyListener)
    }

    override fun create(): AlertDialog {
        val d = super.create()
        // 開いた入力の種類（タッチかキーか）を判定できるよう、このダイアログの窓と
        // 後ろの画面の窓に届く入力を記録し始める（判定は MenuKeys.openedByTouch）
        MenuKeys.watchWindowInput(d.window)
        MenuKeys.watchActivityInput(context)
        // コントローラー接続時は開いた直後から選択がある状態にする（共通処理）。
        // 呼び出し側が OnShowListener を後から差し替える経路があるため、表示ではなくレイアウトに付ける
        // タップで開かれたときは選択を入れない（青い表示がタップしていない側に残るため）
        MenuKeys.armDialogInitialFocus(d, initialFocusButton, MenuKeys.openedByTouch(context))
        // ダイアログを出しても「戻る・ホーム」の帯を出さない（端からスライドで出る）
        // v1.16.11：帯を隠す設定は、ダイアログが見える前（この時点）にも入れておく。
        // 前は表示されたあと (OnShowListener) でしか入れていなかったので、ダイアログの窓が
        // 一瞬だけ帯ありの状態で前面に出て、後ろの画面（特に Godot の描画）が 1 フレーム乱れた。
        // 表示後の処理はそのまま残す
        d.window?.let { w -> SystemBars.hideWindow(w) }
        d.setOnShowListener { (it as? AlertDialog)?.window?.let { w -> SystemBars.hideWindow(w) } }
        if (!userKeys) {
            d.setOnKeyListener { dialog, keyCode, event ->
                // 既に「戻る・決定」のキーそのものは置き換えない（既定の動きにそのまま渡す）。
                // 置き換えたキーを送り直した分にも同じ置き換えがかかると、処理が二重になるため
                if (event.keyCode == KeyEvent.KEYCODE_BACK || event.keyCode == KeyEvent.KEYCODE_DPAD_CENTER ||
                    event.keyCode == KeyEvent.KEYCODE_ENTER) return@setOnKeyListener false
                val to = MenuKeys.menuTranslate(context, event) ?: return@setOnKeyListener false
                // 置き換えたキーとして送り直す（BACK は「閉じられないダイアログ」なら閉じない、ふつうの動きになる）
                (dialog as AlertDialog).dispatchKeyEvent(KeyEvent(event.action, to))
                true
            }
        }
        return d
    }

    /**
     * 指定した行を灰色にして選べなくする版の setItems。
     * お気に入りが 1 件も無いときの「お気に入りだけ表示」の行などに使う。
     * 行が選べないのは ListAdapter.isEnabled の仕組み（区切り行と同じ扱いで、タップしても反応しない）
     */
    fun setItemsGreyed(items: Array<String>, disabled: Set<Int>, onPick: (Int) -> Unit): AlertDialog.Builder {
        var normalColor: Int? = null // ふだんの字の色（行が使い回されたときに灰色が残らないよう戻すため）
        val adapter = object : android.widget.ArrayAdapter<String>(context, android.R.layout.simple_list_item_1, items) {
            override fun isEnabled(position: Int): Boolean = position !in disabled
            override fun getView(position: Int, convertView: android.view.View?, parent: android.view.ViewGroup): android.view.View {
                val v = super.getView(position, convertView, parent)
                val tv = v as? android.widget.TextView
                if (convertView == null && normalColor == null) normalColor = tv?.currentTextColor
                if (position in disabled) {
                    tv?.setTextColor(0xFF9E9E9E.toInt())
                    v.alpha = 0.55f
                } else {
                    normalColor?.let { tv?.setTextColor(it) }
                    v.alpha = 1f
                }
                return v
            }
        }
        return setAdapter(adapter) { _, which -> onPick(which) }
    }
}

/**
 * 「mGBAを終了」：シンプル・ボックスアート・カートリッジの各メニューの一番下に入る項目。
 * 確認と終了の処理はここ 1 か所だけに置き、どのメニューからでも同じものを使う
 * （v1.16.31 で設定画面の中から各メニューへ移した）。
 * ゲーム中のメニューには出さない（そちらは一番下が「状態を保存して一覧に戻る」）。
 */
object ExitApp {
    /** 終了の確認ダイアログを作る（出し方は呼び出し側の流儀に合わせるため、作るだけにする） */
    fun dialog(activity: Activity, onConfirmed: () -> Unit): AlertDialog.Builder =
        PadDialog(activity)
            .setTitle(R.string.exit_app_confirm_title)
            .setMessage(R.string.exit_app_confirm_msg)
            .setNegativeButton(android.R.string.cancel, null)
            .setPositiveButton(R.string.exit_app_do) { _, _ -> onConfirmed() }

    /** 確認を出して、確定でアプリを終わる */
    fun confirm(activity: Activity) {
        dialog(activity) { now(activity) }.show()
    }

    /**
     * 終了そのもの：タスクごと終わり、本体のプロセスも終える。
     * 設定画面の中に項目があったときと同じ処理（棚の画面はタスクごと終わり、向こうの onDestroy で自プロセスも終わる）
     */
    fun now(activity: Activity) {
        activity.finishAffinity()
        android.os.Handler(android.os.Looper.getMainLooper()).postDelayed({
            android.os.Process.killProcess(android.os.Process.myPid())
        }, 300)
    }
}
