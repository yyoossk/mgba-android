package com.mgba.emulator

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Typeface
import android.util.AttributeSet
import android.view.HapticFeedbackConstants
import android.view.MotionEvent
import android.view.View
import kotlin.math.atan2
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min

/**
 * 画面上のタッチ操作パッド（十字キー・A・B・L・R・START・SELECT・早送り・メニュー）。
 * 複数の指で同時に押せる。指を滑らせてボタンを移ることもできる。
 */
class GamepadView @JvmOverloads constructor(
    context: Context, attrs: AttributeSet? = null
) : View(context, attrs) {

    /** キーが変わったとき（NativeLib.KEY_* の組み合わせ） */
    var onKeysChanged: ((Int) -> Unit)? = null
    /** 押されているボタンの場所が変わったとき（押した光り方をすぐ出すため。PadPressLayer） */
    var onPressVisual: ((List<RectF>) -> Unit)? = null
    /** 早送りボタン（押したとき true）*/
    var onFastForward: ((Boolean) -> Unit)? = null
    /** 連射・巻き戻しなど、GBA のボタン以外の押し具合（KEY_TURBO_A などの組み合わせ） */
    var onSpecialChanged: ((Int) -> Unit)? = null

    var showRewind = false
        set(value) { field = value; layoutButtons(); invalidate() }
    var haptics = true
    /** 自前の振動（くっきりした振動）。振動させたら true */
    var hapticHook: (() -> Boolean)? = null
    /** 通信ケーブルで 2 本動かしているとき、操作する側を切り替えるボタンを出す */
    var showSwap = false
        set(value) { field = value; layoutButtons(); invalidate() }
    var onSwap: (() -> Unit)? = null
    /** メニューボタン */
    var onMenu: (() -> Unit)? = null
    /** 隠す・出すアイコンを押したとき */
    var onHideToggle: (() -> Unit)? = null
    /** ボタンを隠している（隠す・出すアイコンだけを表示する） */
    var collapsed = false
        set(value) { if (field != value) { field = value; releaseAll(); invalidate() } }

    var isGba = true
        set(value) { field = value; requestLayout(); invalidate() }

    /** ボタンの不透明度 0〜255 */
    var opacity = 140
        set(value) { field = value; invalidate() }

    /** 折りたたみ（テーブルトップ）：折り目の y。0 でなければ、その下にボタンを並べる */
    var foldY = 0f
        set(value) { if (field != value) { field = value; layoutButtons(); invalidate() } }

    /** 本体の枠（スキン）。null = 使わない */
    var shellSkin: Shell.Skin? = null
        set(value) { field = value; layoutButtons(); invalidate() }
    /** 枠のボタンのうち、押したときに 1 回だけ動くもの（ターボの入・切・ステートセーブ・ロード） */
    var onShellAction: ((Int) -> Unit)? = null
    private var shellLayout: Shell.Layout? = null
    /** 枠のボタンで操作する（いつもの画面のボタンは出さない） */
    val shellActive get() = shellLayout?.overlayPad == false

    /** この大きさ・向きのときに、枠がゲームの画面を出す場所（枠を使わないなら null） */
    fun shellScreen(w: Float, h: Float, portrait: Boolean): RectF? {
        val l = shellSkin?.layoutFor(portrait) ?: return null
        return Shell.screenRect(l, w, h)
    }

    /** ゲーム画面の位置（縦画面ではその下にボタンを並べる） */
    var screenRect = RectF()
        set(value) { field = value; layoutButtons(); invalidate() }

    private class Button(val key: Int, val label: String, val round: Boolean, val id: String) {
        val rect = RectF()
    }

    private val btnA = Button(NativeLib.KEY_A, "A", true, "a")
    private val btnB = Button(NativeLib.KEY_B, "B", true, "b")
    private val btnL = Button(NativeLib.KEY_L, "L", false, "l")
    private val btnR = Button(NativeLib.KEY_R, "R", false, "r")
    private val btnStart = Button(NativeLib.KEY_START, "START", false, "start")
    private val btnSelect = Button(NativeLib.KEY_SELECT, "SELECT", false, "select")
    private val btnFast = Button(KEY_FAST, "≫", false, "fast")
    private val btnMenu = Button(KEY_MENU, "≡", false, "menu")
    private val btnRewind = Button(KEY_REWIND, "◀◀", false, "rewind")
    private val btnTurboA = Button(KEY_TURBO_A, context.getString(R.string.pad_turbo_a), true, "turboA")
    private val btnTurboB = Button(KEY_TURBO_B, context.getString(R.string.pad_turbo_b), true, "turboB")
    private val btnSwap = Button(KEY_SWAP, "1P⇄2P", false, "swap")
    private val btnHide = Button(KEY_HIDE, "", true, "hide")
    private val btnMenu2 = Button(KEY_MENU, "≡", false, "menu2") // 使っていない（メニューは 1 つだけ）

    // ---- RetroArch と同じ見た目（neo-retropad の画像と配置） ----
    private class RaPart(val id: String, val image: String) {
        val rect = RectF()
        // 十字キーの絵は、十字キーの中心からの位置と大きさ（十字キーの半径に対する割合）で持つ（動かしても付いていくように）
        var dx = 0f; var dy = 0f; var hw = 0f; var hh = 0f
    }
    private var raDpad: List<RaPart> = emptyList()
    private val raImage = HashMap<String, String>()    // ボタンの id → 絵の名前
    private val raBitmaps = HashMap<String, Bitmap?>()
    private val raPaint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)

    private fun raBitmap(name: String): Bitmap? = raBitmaps.getOrPut(name) {
        val id = resources.getIdentifier("ra_$name", "drawable", context.packageName)
        if (id == 0) null else BitmapFactory.decodeResource(resources, id, BitmapFactory.Options().apply { inScaled = false })
    }

    /** RetroArch の neo-retropad と同じ場所に並べる（overlay の縦横比を保ち、左半分は左端・右半分は右端にそろえる） */
    private fun layoutRetroArch(w: Float, h: Float, portrait: Boolean) {
        val aspect = if (portrait) RetroPadLayout.PORTRAIT_ASPECT else RetroPadLayout.LANDSCAPE_ASPECT
        var bw: Float
        var bh: Float
        if (w / h > aspect) { bh = h; bw = h * aspect } else { bw = w; bh = w / aspect }
        // タブレット級の横画面では、枠を窓の真ん中に置き、枠の中の割合だけで並べる。
        //   端にそろえる決め方だと、枠と窓の縦横比の差が割合 0.5 の境目（十字キーの上と他、
        //   X と他の真ん中）に入って固まりが裂けるため。枠の幅に上限は付けず、舞台の両端の
        //   余白は TABLET_EDGE_MARGIN_DP だけにする（電話と同じく枠いっぱいに並べ、
        //   端の余白は配置自前の寄せ分だけ）。
        //   対象外（電話・縦画面・枠スキン使用時）は従来どおり端にそろえる。
        val tabletStage = !portrait && shellLayout == null && foldY <= 0f &&
            min(w, h) / resources.displayMetrics.density >= TABLET_MIN_SIDE_DP
        var ox = 0f
        var oy = 0f
        if (tabletStage) {
            val maxBw = w - 2 * TABLET_EDGE_MARGIN_DP * resources.displayMetrics.density
            if (bw > maxBw) { bw = maxBw; bh = bw / aspect }
            ox = (w - bw) / 2f
            oy = (h - bh) / 2f
        }
        fun place(it: RetroPadLayout.Item, out: RectF) {
            val cx: Float
            val cy: Float
            if (tabletStage) {
                cx = ox + it.x * bw
                cy = oy + it.y * bh
            } else {
                cx = if (it.x < 0.5f) it.x * bw else w - (1f - it.x) * bw
                cy = if (it.y < 0.5f) it.y * bh else h - (1f - it.y) * bh
            }
            val hw = it.w * bw
            val hh = it.h * bh
            out.set(cx - hw, cy - hh, cx + hw, cy + hh)
        }
        val items = if (portrait) RetroPadLayout.portrait else RetroPadLayout.landscape
        val dpadItem = if (portrait) RetroPadLayout.portraitDpad else RetroPadLayout.landscapeDpad
        val area = RectF()
        place(dpadItem, area)
        val r = max(area.width(), area.height()) / 2
        dpad.set(area.centerX() - r, area.centerY() - r, area.centerX() + r, area.centerY() + r)
        // X・Y は GB・GBA に無いボタンだが、このアプリでは X＝A の連射・Y＝B の連射として使う（v1.16.10。前は捨てていた）
        val byId = mapOf("a" to btnA, "b" to btnB, "x" to btnTurboA, "y" to btnTurboB, "l" to btnL, "r" to btnR, "start" to btnStart, "select" to btnSelect,
            "fast" to btnFast, "menu" to btnMenu, "menu2" to btnMenu2, "hide" to btnHide)
        val dp = ArrayList<RaPart>()
        raImage.clear()
        for (it in items) {
            val b = byId[it.id]
            if (b != null) {
                place(it, b.rect)
                raImage[it.id] = it.image
                raImage[b.id] = it.image // ボタンの id（turboA など）でも引けるように
                continue
            }
            val part = RaPart(it.id, it.image)
            place(it, part.rect)
            if (it.id in setOf("up", "down", "left", "right")) {
                part.dx = (part.rect.centerX() - dpad.centerX()) / r
                part.dy = (part.rect.centerY() - dpad.centerY()) / r
                part.hw = part.rect.width() / 2 / r
                part.hh = part.rect.height() / 2 / r
                dp += part
            } // GB・GBA にないボタン（L2・R2・L3・R3・アナログ）は出さない（X・Y は連射として上の表で使う）
        }
        raDpad = dp
    }

    private fun drawRetroArch(canvas: Canvas) {
        val base = opacity
        val on = min(255, opacity * 2) // 押している間は濃く（RetroArch の alpha_mod と同じ）
        fun draw(name: String, r: RectF, a: Int) {
            val bmp = raBitmap(name) ?: return
            raPaint.alpha = a
            canvas.drawBitmap(bmp, null, r, raPaint)
        }
        if (collapsed) {
            draw("hotkey_show", btnHide.rect, base)
            // ボタンを隠していても、メニュー（設定）のボタンは出しておく（v1.11.0）
            raImage[btnMenu.id]?.let { draw(it, btnMenu.rect, base) }
            return
        }
        val rad = dpad.width() / 2
        val tmp = RectF()
        for (p in raDpad) {
            val cx = dpad.centerX() + p.dx * rad
            val cy = dpad.centerY() + p.dy * rad
            tmp.set(cx - p.hw * rad, cy - p.hh * rad, cx + p.hw * rad, cy + p.hh * rad)
            val key = when (p.id) { "up" -> NativeLib.KEY_UP; "down" -> NativeLib.KEY_DOWN; "left" -> NativeLib.KEY_LEFT; else -> NativeLib.KEY_RIGHT }
            draw(p.image, tmp, if (currentKeys and key != 0) on else base)
        }
        // GB・GBA にないボタン（L2・R2・L3・R3・アナログ）は出さない。GB では L・R も出さない
        // X・Y の絵は連射ボタン（btnTurboA・btnTurboB）の場所に置いてあるので、ここで一緒に描く（v1.16.10）
        for (b in listOf(btnA, btnB, btnTurboA, btnTurboB, btnL, btnR, btnStart, btnSelect, btnFast, btnMenu, btnMenu2, btnHide)) {
            if (!isGba && (b === btnL || b === btnR)) continue
            val img = raImage[b.id] ?: continue
            draw(img, b.rect, if (currentKeys and b.key != 0) on else base)
        }
        // RetroArch にない、このアプリのボタン（巻き戻し・1P⇄2P）はふつうの見た目で。
        // 連射ボタンは X・Y の絵で描いたときはそちらだけにする
        for (b in listOf(btnRewind, btnTurboA, btnTurboB, btnSwap)) if (b in buttons && raImage[b.id] == null) drawPlainButton(canvas, b)
    }

    // ---- 配置の変更・見た目・十字キーの方式 ----
    /** 動かした位置と大きさ（"p:a" のように 縦 p／横 l ＋部品の名前 → [中心 x の割合, 中心 y の割合, 大きさ]） */
    var layoutOverrides: MutableMap<String, FloatArray> = HashMap()
        set(value) { field = value; layoutButtons(); invalidate() }
    /** 配置を変えたとき（保存する） */
    var onLayoutChanged: ((Map<String, FloatArray>) -> Unit)? = null
    /** 配置を変える画面：ドラッグで動かす・2 本指で大きさを変える */
    var editMode = false
        set(value) { field = value; releaseAll(); editId = null; invalidate() }
    /** ボタン全体の大きさ（1.0 = ふつう） */
    var padScale = 1f
        set(value) { field = value; layoutButtons(); invalidate() }
    /** 見た目：0 = シンプル（白）、1 = GBA 風、2 = GB 風、3 = 黒、4 = ふちだけ、5 = RetroArch と同じ（neo-retropad） */
    var skin = 5
        set(value) { field = value; layoutButtons(); invalidate() }
    private val retroArch get() = skin == 5
    /** 十字キー：0 = ふつう、1 = 斜めを入れやすく、2 = 指を置いた所が中心（スライド） */
    var dpadMode = 0
        set(value) { field = value; layoutButtons(); invalidate() }

    /** 十字キーのスライドを少し先読みする（Android 14 の MotionPredictor。設定「タッチの先読み」） */
    var touchPredict = false
    private val predictor: Any? by lazy {
        if (android.os.Build.VERSION.SDK_INT >= 34) runCatching { android.view.MotionPredictor(context) }.getOrNull() else null
    }
    private var editId: String? = null
    private var editStartDist = 0f
    private var editStartScale = 1f
    private var floatPointer = -1
    private val dpad = RectF()
    /** タブレット級の横画面で舞台を両端から空けたときの、左寄せ部品の内側へのずらし（余白 0・対象外は 0） */
    private var stageOx = 0f

    private val buttons: List<Button> get() {
        val list = mutableListOf(btnA, btnB, btnStart, btnSelect, btnFast, btnMenu)
        if (isGba) list += listOf(btnL, btnR)
        if (showRewind) list += btnRewind
        // 連射ボタン（X＝A の連射・Y＝B の連射）は常に出す。
        // 前は設定「連射ボタンを表示する」（初期はオフ）のときだけ出していたので、タッチ操作では連射が「入っていない」状態だった（v1.16.10）
        list += listOf(btnTurboA, btnTurboB)
        if (showSwap) list += btnSwap
        list += btnHide
        return list
    }

    private val fill = Paint(Paint.ANTI_ALIAS_FLAG)
    private val stroke = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE }
    private val text = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        textAlign = Paint.Align.CENTER
        typeface = Typeface.DEFAULT_BOLD
    }

    private val pointerKeys = HashMap<Int, Int>()
    private var currentKeys = 0

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        layoutButtons()
    }

    private fun layoutButtons() {
        val w = width.toFloat()
        val h = height.toFloat()
        if (w <= 0 || h <= 0) return
        val portrait = h > w || foldY > 0f
        shellLayout = if (foldY > 0f) null else shellSkin?.layoutFor(h > w)
        // タブレット級の横画面では、並べる舞台を窓の両端から TABLET_EDGE_MARGIN_DP だけ空ける
        //   （右寄せの基準は stageW、左寄せは place／placeRect が stageOx だけ内側へずらす）。
        //   余白は電話と同じ 0（＝舞台は窓いっぱい）で、端の余白は unit 基準の寄せ分だけ。
        //   対象外は stageW = w・stageOx = 0 で従来どおり。
        val tabletStage = !portrait && foldY <= 0f && shellLayout == null &&
            min(w, h) / resources.displayMetrics.density >= TABLET_MIN_SIDE_DP
        val stageW = if (tabletStage) w - 2 * TABLET_EDGE_MARGIN_DP * resources.displayMetrics.density else w
        stageOx = (w - stageW) / 2f
        val unit = if (foldY > 0f) min(w / 9f, (h - foldY) / 5f) else min(w, h) / (if (portrait) 9f else 7f)

        if (portrait) {
            // 画面の下の空き場所に並べる
            val top = if (foldY > 0f) foldY else if (screenRect.height() > 0) screenRect.bottom else h * 0.45f
            val area = h - top
            val midY = top + area * 0.52f
            place(dpad, unit * 2.1f, midY, unit * 1.5f)
            place(btnA, w - unit * 1.1f, midY - unit * 0.55f, unit * 0.68f)
            place(btnB, w - unit * 2.6f, midY + unit * 0.35f, unit * 0.68f)
            val shoulderY = top + unit * 0.55f
            placeRect(btnL, unit * 1.2f, shoulderY, unit * 1.7f, unit * 0.7f)
            placeRect(btnR, w - unit * 1.2f, shoulderY, unit * 1.7f, unit * 0.7f)
            val bottomY = h - unit * 0.7f
            placeRect(btnSelect, w / 2 - unit * 1.0f, bottomY, unit * 1.6f, unit * 0.55f)
            placeRect(btnStart, w / 2 + unit * 1.0f, bottomY, unit * 1.6f, unit * 0.55f)
            placeRect(btnMenu, w / 2, shoulderY, unit * 1.0f, unit * 0.6f)
            placeRect(btnFast, w / 2 + unit * 0.6f, bottomY - unit * 1.0f, unit * 1.0f, unit * 0.6f)
            placeRect(btnRewind, w / 2 - unit * 0.6f, bottomY - unit * 1.0f, unit * 1.0f, unit * 0.6f)
            place(btnTurboA, w - unit * 1.1f, midY - unit * 1.95f, unit * 0.45f)
            place(btnTurboB, w - unit * 2.6f, midY - unit * 1.05f, unit * 0.45f)
            placeRect(btnSwap, w / 2, shoulderY + unit * 0.8f, unit * 1.6f, unit * 0.6f)
            place(btnHide, w / 2 - unit * 1.05f, shoulderY, unit * 0.32f)
        } else {
            // 横画面：左右の端に並べる（タブレット級では stageW の両端）
            val midY = h * 0.62f
            place(dpad, unit * 1.75f, midY, unit * 1.4f)
            place(btnA, stageW - unit * 0.95f, midY - unit * 0.5f, unit * 0.62f)
            place(btnB, stageW - unit * 2.3f, midY + unit * 0.35f, unit * 0.62f)
            placeRect(btnL, unit * 1.1f, unit * 0.55f, unit * 1.7f, unit * 0.7f)
            placeRect(btnR, stageW - unit * 1.1f, unit * 0.55f, unit * 1.7f, unit * 0.7f)
            val bottomY = h - unit * 0.45f
            placeRect(btnSelect, unit * 1.2f, bottomY, unit * 1.6f, unit * 0.5f)
            placeRect(btnStart, stageW - unit * 1.2f, bottomY, unit * 1.6f, unit * 0.5f)
            placeRect(btnMenu, unit * 1.1f, unit * 1.5f, unit * 1.0f, unit * 0.55f)
            placeRect(btnFast, stageW - unit * 1.1f, unit * 1.5f, unit * 1.0f, unit * 0.55f)
            placeRect(btnRewind, stageW - unit * 1.1f, unit * 2.25f, unit * 1.0f, unit * 0.55f)
            place(btnTurboA, stageW - unit * 0.95f, midY - unit * 1.75f, unit * 0.42f)
            place(btnTurboB, stageW - unit * 2.3f, midY - unit * 0.9f, unit * 0.42f)
            placeRect(btnSwap, unit * 1.1f, unit * 2.25f, unit * 1.6f, unit * 0.55f)
            place(btnHide, unit * 2.35f, unit * 1.5f, unit * 0.3f)
        }
        if (retroArch && foldY <= 0f) layoutRetroArch(w, h, h > w)
        applyOverrides(portrait, w, h)
    }

    private fun orientKey() = (if (retroArch) "ra" else "") + (if (height > width) "p" else "l")

    /** 動かした位置・大きさを当てはめる */
    private fun applyOverrides(portrait: Boolean, w: Float, h: Float) {
        val o = (if (retroArch) "ra" else "") + (if (portrait) "p" else "l")
        fun apply(id: String, r: RectF) {
            val ov = layoutOverrides["$o:$id"]
            val cx = ov?.get(0)?.times(w) ?: r.centerX()
            val cy = ov?.get(1)?.times(h) ?: r.centerY()
            val sc = (ov?.get(2) ?: 1f) * (if (id == "hide" || id == "menu") 1f else padScale)
            val hw = r.width() / 2 * sc
            val hh = r.height() / 2 * sc
            r.set(cx - hw, cy - hh, cx + hw, cy + hh)
        }
        apply("dpad", dpad)
        for (b in allButtons) apply(b.id, b.rect)
    }

    private val allButtons get() = listOf(btnA, btnB, btnL, btnR, btnStart, btnSelect, btnFast, btnMenu, btnRewind, btnTurboA, btnTurboB, btnSwap, btnHide, btnMenu2)

    /** 配置を元に戻す（今の向きだけ） */
    fun resetLayout() {
        val o = orientKey() + ":"
        layoutOverrides.keys.removeAll { it.startsWith(o) }
        layoutButtons()
        invalidate()
        onLayoutChanged?.invoke(layoutOverrides)
    }

    /** 配置を変える画面：指の下の部品を探す */
    private fun controlAt(x: Float, y: Float): String? {
        for (b in buttons.reversed()) {
            if (b.rect.contains(x, y)) return b.id
        }
        if (hypot(x - dpad.centerX(), y - dpad.centerY()) <= dpad.width() / 2) return "dpad"
        return null
    }

    /** 十字キーの押されている向きのあたり */
    private fun pressedDpadRect(k: Int): RectF {
        val cx = dpad.centerX()
        val cy = dpad.centerY()
        val r = dpad.width() / 2
        val s = r * 0.42f
        var dx = 0f
        var dy = 0f
        if (k and NativeLib.KEY_UP != 0) dy -= r * 0.6f
        if (k and NativeLib.KEY_DOWN != 0) dy += r * 0.6f
        if (k and NativeLib.KEY_LEFT != 0) dx -= r * 0.6f
        if (k and NativeLib.KEY_RIGHT != 0) dx += r * 0.6f
        return RectF(cx + dx - s, cy + dy - s, cx + dx + s, cy + dy + s)
    }

    private fun rectOf(id: String): RectF = if (id == "dpad") dpad else allButtons.first { it.id == id }.rect

    private fun handleEdit(event: MotionEvent) {
        val w = width.toFloat()
        val h = height.toFloat()
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                editId = controlAt(event.x, event.y)
            }
            MotionEvent.ACTION_POINTER_DOWN -> {
                val id = editId ?: return
                if (event.pointerCount >= 2) {
                    editStartDist = hypot(event.getX(0) - event.getX(1), event.getY(0) - event.getY(1))
                    editStartScale = layoutOverrides["${orientKey()}:$id"]?.get(2) ?: 1f
                }
            }
            MotionEvent.ACTION_MOVE -> {
                val id = editId ?: return
                val key = "${orientKey()}:$id"
                val r = rectOf(id)
                val cur = layoutOverrides[key] ?: floatArrayOf(r.centerX() / w, r.centerY() / h, 1f)
                if (event.pointerCount >= 2 && editStartDist > 0f) {
                    val d = hypot(event.getX(0) - event.getX(1), event.getY(0) - event.getY(1))
                    cur[2] = (editStartScale * d / editStartDist).coerceIn(0.5f, 2.5f)
                } else {
                    cur[0] = (event.x / w).coerceIn(0.02f, 0.98f)
                    cur[1] = (event.y / h).coerceIn(0.02f, 0.98f)
                }
                layoutOverrides[key] = cur
                layoutButtons()
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                if (editId != null) onLayoutChanged?.invoke(layoutOverrides)
                editId = null
                editStartDist = 0f
            }
        }
        invalidate()
    }

    // ---- 見た目（スキン） ----
    private fun skinFill(b: Button?, on: Boolean): Int {
        val a = if (on) min(255, opacity) else opacity / 2
        val face = b === btnA || b === btnB || b === btnTurboA || b === btnTurboB
        return when (skin) {
            1 -> if (face) Color.argb(a, 120, 100, 200) else Color.argb(a, 170, 170, 185)   // GBA 風：紫の A・B と灰色
            2 -> if (face) Color.argb(a, 160, 30, 90) else Color.argb(a, 60, 60, 70)        // GB 風：えんじ色の A・B と黒っぽい十字キー
            3 -> Color.argb(a, 20, 20, 20)                                                   // 黒
            4 -> Color.argb(if (on) a / 2 else 0, 255, 255, 255)                             // ふちだけ
            else -> Color.argb(a, 255, 255, 255)
        }
    }

    private fun place(target: Any, cx: Float, cy: Float, r: Float) {
        val rect = if (target is Button) target.rect else target as RectF
        rect.set(stageOx + cx - r, cy - r, stageOx + cx + r, cy + r)
    }

    private fun placeRect(b: Button, cx: Float, cy: Float, bw: Float, bh: Float) {
        b.rect.set(stageOx + cx - bw / 2, cy - bh / 2, stageOx + cx + bw / 2, cy + bh / 2)
    }

    override fun onDraw(canvas: Canvas) {
        val base = skinFill(null, false)
        val pressed = skinFill(null, true)
        stroke.color = if (skin == 3) Color.argb(opacity, 200, 200, 200) else Color.argb(opacity, 255, 255, 255)
        stroke.strokeWidth = resources.displayMetrics.density * 1.5f
        // 文字はボタンが薄くても読めるよう、いつも濃く・影つきで描く
        text.color = Color.argb(max(225, min(255, opacity + 90)), 255, 255, 255)
        text.setShadowLayer(resources.displayMetrics.density * 2f, 0f, 0f, Color.argb(200, 0, 0, 0))

        shellLayout?.let { l ->
            Shell.draw(canvas, l, width.toFloat(), height.toFloat(), currentKeys, screenRect.takeIf { it.width() > 0f })
            if (!l.overlayPad) return
        }
        if (retroArch && foldY <= 0f) {
            drawRetroArch(canvas)
            if (editMode) drawEditOverlay(canvas)
            return
        }
        if (collapsed) {
            // 隠しているときは「出す」アイコンと、メニュー（設定）のボタンだけ（v1.11.0）
            drawHideIcon(canvas, base, show = true)
            drawPlainButton(canvas, btnMenu)
            return
        }

        // 十字キー
        val cx = dpad.centerX()
        val cy = dpad.centerY()
        val r = dpad.width() / 2
        val arm = r * 0.36f
        drawDpadArm(canvas, RectF(cx - arm, cy - r, cx + arm, cy - arm), NativeLib.KEY_UP, base, pressed)
        drawDpadArm(canvas, RectF(cx - arm, cy + arm, cx + arm, cy + r), NativeLib.KEY_DOWN, base, pressed)
        drawDpadArm(canvas, RectF(cx - r, cy - arm, cx - arm, cy + arm), NativeLib.KEY_LEFT, base, pressed)
        drawDpadArm(canvas, RectF(cx + arm, cy - arm, cx + r, cy + arm), NativeLib.KEY_RIGHT, base, pressed)
        fill.color = base
        canvas.drawRect(cx - arm, cy - arm, cx + arm, cy + arm, fill)
        // 十字キーの向き（▲▼◀▶）
        val t = arm * 0.55f
        val mid = (r + arm) / 2
        drawArrow(canvas, cx, cy - mid, t, 0)
        drawArrow(canvas, cx, cy + mid, t, 2)
        drawArrow(canvas, cx - mid, cy, t, 3)
        drawArrow(canvas, cx + mid, cy, t, 1)

        for (b in buttons) {
            if (b === btnHide) {
                drawHideIcon(canvas, base, show = false)
                continue
            }
            drawPlainButton(canvas, b)
        }
        if (editMode) drawEditOverlay(canvas)
    }

    private fun drawPlainButton(canvas: Canvas, b: Button) {
        run {
            val on = (currentKeys and b.key) != 0
            fill.color = skinFill(b, on)
            if (b.round) {
                canvas.drawOval(b.rect, fill)
                canvas.drawOval(b.rect, stroke)
            } else {
                val rr = b.rect.height() / 2
                canvas.drawRoundRect(b.rect, rr, rr, fill)
                canvas.drawRoundRect(b.rect, rr, rr, stroke)
            }
            // ボタンの名前（A・B・L・R・START・SELECT）を中に書く。はみ出すときは小さくする
            text.textSize = if (b.label.length > 2) b.rect.height() * 0.42f else b.rect.height() * 0.55f
            val maxW = b.rect.width() * 0.86f
            val tw = text.measureText(b.label)
            if (tw > maxW) text.textSize *= maxW / tw
            canvas.drawText(b.label, b.rect.centerX(), b.rect.centerY() - (text.descent() + text.ascent()) / 2, text)
        }
    }

    private fun drawEditOverlay(canvas: Canvas) {
        run {
            // 配置を変える画面：選んでいる部品を黄色で囲み、使い方を出す
            editId?.let { id ->
                val r = rectOf(id)
                val hl = Paint(stroke).apply { color = Color.YELLOW; strokeWidth = resources.displayMetrics.density * 3f }
                canvas.drawRect(r, hl)
            }
            text.textSize = resources.displayMetrics.density * 15f
            val hint = context.getString(R.string.pad_edit_hint)
            val w = text.measureText(hint)
            if (w > width * 0.94f) text.textSize *= width * 0.94f / w // 長い言語は画面の幅に収まるよう小さく
            canvas.drawText(hint, width / 2f, height * 0.08f, text)
        }
    }

    private val arrowPath = android.graphics.Path()
    private val iconPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE }

    /** 十字キーの矢印。dir：0 = 上、1 = 右、2 = 下、3 = 左 */
    private fun drawArrow(canvas: Canvas, x: Float, y: Float, s: Float, dir: Int) {
        arrowPath.reset()
        when (dir) {
            0 -> { arrowPath.moveTo(x, y - s * 0.6f); arrowPath.lineTo(x + s * 0.6f, y + s * 0.4f); arrowPath.lineTo(x - s * 0.6f, y + s * 0.4f) }
            2 -> { arrowPath.moveTo(x, y + s * 0.6f); arrowPath.lineTo(x + s * 0.6f, y - s * 0.4f); arrowPath.lineTo(x - s * 0.6f, y - s * 0.4f) }
            3 -> { arrowPath.moveTo(x - s * 0.6f, y); arrowPath.lineTo(x + s * 0.4f, y - s * 0.6f); arrowPath.lineTo(x + s * 0.4f, y + s * 0.6f) }
            else -> { arrowPath.moveTo(x + s * 0.6f, y); arrowPath.lineTo(x - s * 0.4f, y - s * 0.6f); arrowPath.lineTo(x - s * 0.4f, y + s * 0.6f) }
        }
        arrowPath.close()
        fill.color = text.color
        canvas.drawPath(arrowPath, fill)
    }

    /** 隠す・出すアイコン（目の形。隠すときは斜線つき） */
    private fun drawHideIcon(canvas: Canvas, base: Int, show: Boolean) {
        val b = btnHide.rect
        fill.color = base
        canvas.drawOval(b, fill)
        canvas.drawOval(b, stroke)
        val cx = b.centerX()
        val cy = b.centerY()
        val rw = b.width() * 0.32f
        val rh = b.height() * 0.2f
        val icon = iconPaint.apply { color = text.color; strokeWidth = resources.displayMetrics.density * 1.8f }
        canvas.drawOval(cx - rw, cy - rh, cx + rw, cy + rh, icon)
        fill.color = text.color
        canvas.drawCircle(cx, cy, rh * 0.6f, fill)
        if (!show) {
            canvas.drawLine(cx - rw, cy + rw * 0.8f, cx + rw, cy - rw * 0.8f, icon)
        }
    }

    private fun drawDpadArm(canvas: Canvas, rect: RectF, key: Int, base: Int, pressed: Int) {
        fill.color = if ((currentKeys and key) != 0) pressed else base
        canvas.drawRoundRect(rect, rect.width() * 0.15f, rect.width() * 0.15f, fill)
        canvas.drawRoundRect(rect, rect.width() * 0.15f, rect.width() * 0.15f, stroke)
    }

    @SuppressLint("ClickableViewAccessibility")
    override fun onTouchEvent(event: MotionEvent): Boolean {
        if (editMode) {
            if (shellActive) return true
            handleEdit(event)
            return true
        }
        if (touchPredict && android.os.Build.VERSION.SDK_INT >= 34) (predictor as? android.view.MotionPredictor)?.record(event)
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN, MotionEvent.ACTION_POINTER_DOWN -> {
                if (event.actionMasked == MotionEvent.ACTION_DOWN && android.os.Build.VERSION.SDK_INT >= 30) {
                    // タッチをまとめずにすぐ受け取る（反応が 1 フレームほど早くなる）
                    requestUnbufferedDispatch(event)
                }
                val i = event.actionIndex
                val k = keysAt(event.getX(i), event.getY(i))
                if (k and KEY_HIDE != 0) {
                    releaseAll()
                    onHideToggle?.invoke()
                    return true
                }
                if (collapsed && !shellActive && k and KEY_MENU != 0) { onMenu?.invoke(); return true }
                if (collapsed && !shellActive) return false // 隠しているときは、アイコンとメニュー以外のタッチは下に通す
                val once = k and (Shell.KEY_FAST_TOGGLE or Shell.KEY_QUICK_SAVE or Shell.KEY_QUICK_LOAD)
                if (once != 0) {
                    onShellAction?.invoke(once)
                    if (haptics && hapticHook?.invoke() != true) performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY)
                    return true
                }
                if (k and KEY_MENU != 0) {
                    onMenu?.invoke()
                    return true
                }
                if (k and KEY_SWAP != 0) {
                    releaseAll()
                    onSwap?.invoke()
                    return true
                }
                // スライド式の十字キー：左側のボタンのない所に触れたら、そこを十字キーの中心にする
                if (dpadMode == 2 && floatPointer < 0 && event.getX(i) < width * 0.45f &&
                    (k == 0 || k and (NativeLib.KEY_UP or NativeLib.KEY_DOWN or NativeLib.KEY_LEFT or NativeLib.KEY_RIGHT) == k)) {
                    val r = dpad.width() / 2
                    dpad.set(event.getX(i) - r, event.getY(i) - r, event.getX(i) + r, event.getY(i) + r)
                    floatPointer = event.getPointerId(i)
                    pointerKeys[floatPointer] = 0
                    update()
                    return true
                }
                pointerKeys[event.getPointerId(i)] = k
            }
            MotionEvent.ACTION_MOVE -> {
                // 前の画面更新からの指の動き（履歴）も順にたどる：素早く通り過ぎたボタンも押したことになる
                for (hIdx in 0 until event.historySize) {
                    for (i in 0 until event.pointerCount) {
                        val id = event.getPointerId(i)
                        if (!pointerKeys.containsKey(id)) continue
                        val hx = event.getHistoricalX(i, hIdx)
                        val hy = event.getHistoricalY(i, hIdx)
                        pointerKeys[id] = if (id == floatPointer) keysAt(hx, hy, floating = true)
                            else keysAt(hx, hy) and ONCE_KEYS.inv()
                    }
                    update()
                }
                for (i in 0 until event.pointerCount) {
                    val id = event.getPointerId(i)
                    if (pointerKeys.containsKey(id)) {
                        pointerKeys[id] = if (id == floatPointer) keysAt(event.getX(i), event.getY(i), floating = true)
                            else keysAt(event.getX(i), event.getY(i)) and ONCE_KEYS.inv()
                    }
                }
                if (touchPredict && android.os.Build.VERSION.SDK_INT >= 34) applyPrediction(event)
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_POINTER_UP -> {
                val id = event.getPointerId(event.actionIndex)
                pointerKeys.remove(id)
                if (id == floatPointer) { floatPointer = -1; layoutButtons() }
            }
            MotionEvent.ACTION_CANCEL -> { pointerKeys.clear(); if (floatPointer >= 0) { floatPointer = -1; layoutButtons() } }
        }
        update()
        return true
    }

    /** 指が 1 フレーム先にいる所を予想し、十字キーの向きだけ先に変える（ボタンは予想で押さない） */
    @androidx.annotation.RequiresApi(34)
    private fun applyPrediction(event: MotionEvent) {
        val p = (predictor as? android.view.MotionPredictor)?.predict(event.eventTimeNanos + 16_000_000L) ?: return
        val dirs = NativeLib.KEY_UP or NativeLib.KEY_DOWN or NativeLib.KEY_LEFT or NativeLib.KEY_RIGHT
        for (i in 0 until p.pointerCount) {
            val id = p.getPointerId(i)
            val cur = pointerKeys[id] ?: continue
            if (cur and dirs.inv() != 0 && id != floatPointer) continue // 十字キー以外を押している指は使わない
            val k = if (id == floatPointer) keysAt(p.getX(i), p.getY(i), floating = true) else keysAt(p.getX(i), p.getY(i))
            if (k != 0 && k and dirs.inv() == 0) pointerKeys[id] = k
        }
        p.recycle()
    }

    fun releaseAll() {
        pointerKeys.clear()
        update()
    }

    private fun update() {
        var k = 0
        for (v in pointerKeys.values) k = k or v
        if (k != currentKeys) {
            val newlyPressed = k and currentKeys.inv()
            val fastChanged = (k xor currentKeys) and KEY_FAST
            val specialChanged = (k xor currentKeys) and (KEY_REWIND or KEY_TURBO_A or KEY_TURBO_B)
            currentKeys = k
            if (newlyPressed != 0 && haptics && hapticHook?.invoke() != true) performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY)
            if (fastChanged != 0) onFastForward?.invoke(k and KEY_FAST != 0)
            if (specialChanged != 0) onSpecialChanged?.invoke(k and (KEY_REWIND or KEY_TURBO_A or KEY_TURBO_B))
            onKeysChanged?.invoke(k and 0x3FF)
            onPressVisual?.let { cb ->
                val list = ArrayList<RectF>()
                val sl = shellLayout
                if (sl != null && !sl.overlayPad) {
                    cb(Shell.pressedRects(sl, width.toFloat(), height.toFloat(), k))
                    return@let
                }
                if (k and (NativeLib.KEY_UP or NativeLib.KEY_DOWN or NativeLib.KEY_LEFT or NativeLib.KEY_RIGHT) != 0) list += pressedDpadRect(k)
                for (b in allButtons) if (b.key != 0 && k and b.key == b.key && b.key and 0x3FF != 0) list += b.rect
                cb(list)
            }
            invalidate()
        }
    }

    private fun keysAt(x: Float, y: Float, floating: Boolean = false): Int {
        shellLayout?.let { l -> if (!l.overlayPad) return Shell.keysAt(l, width.toFloat(), height.toFloat(), x, y) }
        // 隠す・出すアイコン（隠しているときはこれだけ）
        if (!floating) run {
            val b = btnHide.rect
            val pad = b.height() * 0.25f
            if (x >= b.left - pad && x <= b.right + pad && y >= b.top - pad && y <= b.bottom + pad) return KEY_HIDE
        }
        if (collapsed) {
            // 隠していても、メニュー（設定）のボタンは押せる
            val m = btnMenu.rect
            return if (!m.isEmpty && m.contains(x, y)) KEY_MENU else 0
        }
        // 十字キー：中心からの角度で 8 方向を決める（少し外側まで反応させる）
        val cx = dpad.centerX()
        val cy = dpad.centerY()
        val dist = hypot(x - cx, y - cy)
        val r = dpad.width() / 2
        if (floating && dist <= r * 0.2f) return 0
        if ((floating || dist <= r * 1.25f) && dist > r * 0.15f) {
            val deg = Math.toDegrees(atan2((cy - y).toDouble(), (x - cx).toDouble())).let { if (it < 0) it + 360 else it }
            // 斜めを入れやすくするときは、上下左右の受け持ちを広げて斜めの範囲を 45° → 60° にする
            val half = if (dpadMode == 1) 75.0 else 67.5
            var k = 0
            if (deg < half || deg >= 360 - half) k = k or NativeLib.KEY_RIGHT
            if (deg in (90 - half)..(90 + half)) k = k or NativeLib.KEY_UP
            if (deg in (180 - half)..(180 + half)) k = k or NativeLib.KEY_LEFT
            if (deg in (270 - half)..(270 + half)) k = k or NativeLib.KEY_DOWN
            return k
        }
        // A と B の間を押したら両方
        var k = 0
        for (b in buttons) {
            val pad = b.rect.height() * 0.2f
            if (x >= b.rect.left - pad && x <= b.rect.right + pad && y >= b.rect.top - pad && y <= b.rect.bottom + pad) {
                k = k or b.key
            }
        }
        return k
    }

    companion object {
        /** タブレット級とみなす窓の短い辺（dp。Android の sw600dp の約束ごと） */
        const val TABLET_MIN_SIDE_DP = 600f
        /** タブレット級の横画面で操作パッドの舞台を窓の両端から空ける余白（dp）。
         *  電話の並べ方に合わせるため 0 にする：電話では舞台＝窓いっぱいで、端の余白は配置自前の
         *  寄せ分だけ（RetroArch 見た目では最外側の部品の端まで約2dp、通常見た目では最外側の
         *  L・R の端まで約13dp）。以前の幅 900dp の上限は、両端寄せにするためこの余白に置き換えた */
        const val TABLET_EDGE_MARGIN_DP = 0f
        const val KEY_FAST = 1 shl 16
        const val KEY_MENU = 1 shl 17
        const val KEY_TURBO_A = 1 shl 18
        const val KEY_TURBO_B = 1 shl 19
        const val KEY_REWIND = 1 shl 20
        const val KEY_SWAP = 1 shl 21
        const val KEY_HIDE = 1 shl 22
        /** 押したときだけ動き、指をすべらせても押さないもの */
        val ONCE_KEYS = KEY_MENU or KEY_SWAP or KEY_HIDE or Shell.KEY_FAST_TOGGLE or Shell.KEY_QUICK_SAVE or Shell.KEY_QUICK_LOAD
    }
}

/** 画面のボタンの配置（動かした位置・大きさ）を保存する */
object PadLayout {
    fun load(prefs: android.content.SharedPreferences): MutableMap<String, FloatArray> {
        val m = HashMap<String, FloatArray>()
        for (item in (runCatching { prefs.getString("padLayout", "") }.getOrNull() ?: "").split(';')) {
            val kv = item.split('=')
            if (kv.size != 2) continue
            val v = kv[1].split(',').mapNotNull { it.toFloatOrNull() }
            if (v.size == 3) m[kv[0]] = v.toFloatArray()
        }
        return m
    }

    fun save(prefs: android.content.SharedPreferences, m: Map<String, FloatArray>) {
        prefs.edit().putString("padLayout", m.entries.joinToString(";") { (k, v) -> "$k=${v[0]},${v[1]},${v[2]}" }).apply()
    }
}
