package com.mgba.emulator

import android.annotation.SuppressLint
import android.content.Context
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
    /** 早送りボタン（押したとき true）*/
    var onFastForward: ((Boolean) -> Unit)? = null
    /** 連射・巻き戻しなど、GBA のボタン以外の押し具合（KEY_TURBO_A などの組み合わせ） */
    var onSpecialChanged: ((Int) -> Unit)? = null

    var showRewind = false
        set(value) { field = value; layoutButtons(); invalidate() }
    var showTurbo = false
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

    /** ゲーム画面の位置（縦画面ではその下にボタンを並べる） */
    var screenRect = RectF()
        set(value) { field = value; layoutButtons(); invalidate() }

    private class Button(val key: Int, val label: String, val round: Boolean) {
        val rect = RectF()
    }

    private val btnA = Button(NativeLib.KEY_A, "A", true)
    private val btnB = Button(NativeLib.KEY_B, "B", true)
    private val btnL = Button(NativeLib.KEY_L, "L", false)
    private val btnR = Button(NativeLib.KEY_R, "R", false)
    private val btnStart = Button(NativeLib.KEY_START, "START", false)
    private val btnSelect = Button(NativeLib.KEY_SELECT, "SELECT", false)
    private val btnFast = Button(KEY_FAST, "≫", false)
    private val btnMenu = Button(KEY_MENU, "≡", false)
    private val btnRewind = Button(KEY_REWIND, "◀◀", false)
    private val btnTurboA = Button(KEY_TURBO_A, "連A", true)
    private val btnTurboB = Button(KEY_TURBO_B, "連B", true)
    private val btnSwap = Button(KEY_SWAP, "1P⇄2P", false)
    private val btnHide = Button(KEY_HIDE, "", true)
    private val dpad = RectF()

    private val buttons: List<Button> get() {
        val list = mutableListOf(btnA, btnB, btnStart, btnSelect, btnFast, btnMenu)
        if (isGba) list += listOf(btnL, btnR)
        if (showRewind) list += btnRewind
        if (showTurbo) list += listOf(btnTurboA, btnTurboB)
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
        val portrait = h > w
        val unit = min(w, h) / (if (portrait) 9f else 7f)

        if (portrait) {
            // 画面の下の空き場所に並べる
            val top = if (screenRect.height() > 0) screenRect.bottom else h * 0.45f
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
            // 横画面：左右の端に並べる
            val midY = h * 0.62f
            place(dpad, unit * 1.75f, midY, unit * 1.4f)
            place(btnA, w - unit * 0.95f, midY - unit * 0.5f, unit * 0.62f)
            place(btnB, w - unit * 2.3f, midY + unit * 0.35f, unit * 0.62f)
            placeRect(btnL, unit * 1.1f, unit * 0.55f, unit * 1.7f, unit * 0.7f)
            placeRect(btnR, w - unit * 1.1f, unit * 0.55f, unit * 1.7f, unit * 0.7f)
            val bottomY = h - unit * 0.45f
            placeRect(btnSelect, unit * 1.2f, bottomY, unit * 1.6f, unit * 0.5f)
            placeRect(btnStart, w - unit * 1.2f, bottomY, unit * 1.6f, unit * 0.5f)
            placeRect(btnMenu, unit * 1.1f, unit * 1.5f, unit * 1.0f, unit * 0.55f)
            placeRect(btnFast, w - unit * 1.1f, unit * 1.5f, unit * 1.0f, unit * 0.55f)
            placeRect(btnRewind, w - unit * 1.1f, unit * 2.25f, unit * 1.0f, unit * 0.55f)
            place(btnTurboA, w - unit * 0.95f, midY - unit * 1.75f, unit * 0.42f)
            place(btnTurboB, w - unit * 2.3f, midY - unit * 0.9f, unit * 0.42f)
            placeRect(btnSwap, unit * 1.1f, unit * 2.25f, unit * 1.6f, unit * 0.55f)
            place(btnHide, unit * 2.35f, unit * 1.5f, unit * 0.3f)
        }
    }

    private fun place(target: Any, cx: Float, cy: Float, r: Float) {
        val rect = if (target is Button) target.rect else target as RectF
        rect.set(cx - r, cy - r, cx + r, cy + r)
    }

    private fun placeRect(b: Button, cx: Float, cy: Float, bw: Float, bh: Float) {
        b.rect.set(cx - bw / 2, cy - bh / 2, cx + bw / 2, cy + bh / 2)
    }

    override fun onDraw(canvas: Canvas) {
        val base = Color.argb(opacity / 2, 255, 255, 255)
        val pressed = Color.argb(min(255, opacity), 255, 255, 255)
        stroke.color = Color.argb(opacity, 255, 255, 255)
        stroke.strokeWidth = resources.displayMetrics.density * 1.5f
        // 文字はボタンが薄くても読めるよう、いつも濃く・影つきで描く
        text.color = Color.argb(max(225, min(255, opacity + 90)), 255, 255, 255)
        text.setShadowLayer(resources.displayMetrics.density * 2f, 0f, 0f, Color.argb(200, 0, 0, 0))

        if (collapsed) {
            // 隠しているときは「出す」アイコンだけ
            drawHideIcon(canvas, base, show = true)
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
            val on = (currentKeys and b.key) != 0
            fill.color = if (on) pressed else base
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
                if (collapsed) return false // 隠しているときは、アイコン以外のタッチは下に通す
                if (k and KEY_MENU != 0) {
                    onMenu?.invoke()
                    return true
                }
                if (k and KEY_SWAP != 0) {
                    releaseAll()
                    onSwap?.invoke()
                    return true
                }
                pointerKeys[event.getPointerId(i)] = k
            }
            MotionEvent.ACTION_MOVE -> {
                for (i in 0 until event.pointerCount) {
                    val id = event.getPointerId(i)
                    if (pointerKeys.containsKey(id)) {
                        pointerKeys[id] = keysAt(event.getX(i), event.getY(i)) and (KEY_MENU or KEY_SWAP or KEY_HIDE).inv()
                    }
                }
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_POINTER_UP -> pointerKeys.remove(event.getPointerId(event.actionIndex))
            MotionEvent.ACTION_CANCEL -> pointerKeys.clear()
        }
        update()
        return true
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
            invalidate()
        }
    }

    private fun keysAt(x: Float, y: Float): Int {
        // 隠す・出すアイコン（隠しているときはこれだけ）
        run {
            val b = btnHide.rect
            val pad = b.height() * 0.25f
            if (x >= b.left - pad && x <= b.right + pad && y >= b.top - pad && y <= b.bottom + pad) return KEY_HIDE
        }
        if (collapsed) return 0
        // 十字キー：中心からの角度で 8 方向を決める（少し外側まで反応させる）
        val cx = dpad.centerX()
        val cy = dpad.centerY()
        val dist = hypot(x - cx, y - cy)
        val r = dpad.width() / 2
        if (dist <= r * 1.25f && dist > r * 0.15f) {
            val deg = Math.toDegrees(atan2((cy - y).toDouble(), (x - cx).toDouble())).let { if (it < 0) it + 360 else it }
            var k = 0
            if (deg < 67.5 || deg >= 292.5) k = k or NativeLib.KEY_RIGHT
            if (deg in 22.5..157.5) k = k or NativeLib.KEY_UP
            if (deg in 112.5..247.5) k = k or NativeLib.KEY_LEFT
            if (deg in 202.5..337.5) k = k or NativeLib.KEY_DOWN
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
        const val KEY_FAST = 1 shl 16
        const val KEY_MENU = 1 shl 17
        const val KEY_TURBO_A = 1 shl 18
        const val KEY_TURBO_B = 1 shl 19
        const val KEY_REWIND = 1 shl 20
        const val KEY_SWAP = 1 shl 21
        const val KEY_HIDE = 1 shl 22
    }
}
