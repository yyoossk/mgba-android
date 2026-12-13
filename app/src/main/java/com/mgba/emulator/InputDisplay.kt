package com.mgba.emulator

import android.app.Activity
import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF
import android.view.View
import java.util.WeakHashMap

/**
 * 入力表示（押しているボタンをゲーム画面の隅に出す重ね表示）。
 *
 *   設定 `inputDisplay`（既定オフ）がオンのときだけ、EmulatorActivity が
 *   [InputDisplayView] をゲーム画面の右上に重ねる。オフのときは View 自体を
 *   作らないので、描画も入力処理も一切増えない。
 *   表示する入力は、コアへ渡す直前の合流済みマスク（EmulatorActivity.pushKeys が
 *   NativeLib.setKeys / setKeysN へ渡す値そのもの）。端末の生イベントではないので、
 *   割り当て・連射を反映した「ゲームが実際に受け取る入力」が光る。
 *   連射中はマスク自体が点滅するので、表示もそのまま点滅する（仕様どおり）。
 *   通信プレイ・リンク時も、出すのは自分の（ローカルな）入力だけ。
 *   ゲーム中のメニューやダイアログが開いている間は隠す
 *   （BatteryIndicator と対の呼び出し：[InputDisplay.menuShown] 等）。
 *   描き直しはマスクが変わったときだけ（[InputDisplayView.setKeys] が同値で弾く）。
 */

/** マスク → 光るボタンの対応（Android 非依存の純粋計算。ホストテスト対象） */
object InputDisplayMap {
    /** ボタン 1 つ分：キーのビットと、ピルに出す文字 */
    data class Button(val bit: Int, val label: String)

    /** GB / GBC のボタン並び（L・R は無い） */
    val GB_BUTTONS: List<Button> = listOf(
        Button(NativeLib.KEY_LEFT, "←"),
        Button(NativeLib.KEY_UP, "↑"),
        Button(NativeLib.KEY_DOWN, "↓"),
        Button(NativeLib.KEY_RIGHT, "→"),
        Button(NativeLib.KEY_B, "B"),
        Button(NativeLib.KEY_A, "A"),
        Button(NativeLib.KEY_SELECT, "SEL"),
        Button(NativeLib.KEY_START, "ST")
    )

    /** GBA のボタン並び（両端に L・R） */
    val GBA_BUTTONS: List<Button> = listOf(
        Button(NativeLib.KEY_L, "L"),
        Button(NativeLib.KEY_LEFT, "←"),
        Button(NativeLib.KEY_UP, "↑"),
        Button(NativeLib.KEY_DOWN, "↓"),
        Button(NativeLib.KEY_RIGHT, "→"),
        Button(NativeLib.KEY_B, "B"),
        Button(NativeLib.KEY_A, "A"),
        Button(NativeLib.KEY_SELECT, "SEL"),
        Button(NativeLib.KEY_START, "ST"),
        Button(NativeLib.KEY_R, "R")
    )

    /** 機種に応じたボタン並び */
    fun buttons(isGba: Boolean): List<Button> = if (isGba) GBA_BUTTONS else GB_BUTTONS

}

class InputDisplayView(context: Context) : View(context) {
    /** GBA か（true）／ GB・GBC か（false）。変わったら並びを作り直す */
    var isGba: Boolean = true
        set(value) {
            if (field == value) return
            field = value
            rebuild()
            requestLayout()
            invalidate()
        }

    private var keys = 0

    private val d = resources.displayMetrics.density
    private val pillH = 20f * d
    private val padX = 7f * d
    private val gap = 3f * d

    private val bgPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0x66000000; style = Paint.Style.FILL }
    private val litPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0xF2FFFFFF.toInt(); style = Paint.Style.FILL }
    private val strokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = 0x8CFFFFFF.toInt(); style = Paint.Style.STROKE; strokeWidth = 1f * d
    }
    private val textPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = 0xBFFFFFFF.toInt()
        textSize = 10.5f * resources.displayMetrics.scaledDensity
        typeface = android.graphics.Typeface.DEFAULT_BOLD
        textAlign = Paint.Align.CENTER
    }
    private val litTextPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.BLACK
        textSize = 10.5f * resources.displayMetrics.scaledDensity
        typeface = android.graphics.Typeface.DEFAULT_BOLD
        textAlign = Paint.Align.CENTER
    }

    /** 並びと各ピルの幅（isGba が変わったときだけ作り直す） */
    private var pills: List<InputDisplayMap.Button> = InputDisplayMap.GBA_BUTTONS
    private var pillWidths: FloatArray = FloatArray(0)

    init {
        isFocusable = false
        isClickable = false
        importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO
        rebuild()
    }

    private fun rebuild() {
        pills = InputDisplayMap.buttons(isGba)
        pillWidths = FloatArray(pills.size) { i -> textPaint.measureText(pills[i].label) + padX * 2 }
    }

    /** 合流済みマスクを受ける。変わったときだけ描き直す */
    fun setKeys(newKeys: Int) {
        if (newKeys == keys) return
        keys = newKeys
        invalidate()
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        var w = 0f
        for (pw in pillWidths) w += pw
        if (pillWidths.isNotEmpty()) w += gap * (pillWidths.size - 1)
        setMeasuredDimension(
            resolveSize(w.toInt(), widthMeasureSpec),
            resolveSize(pillH.toInt(), heightMeasureSpec)
        )
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        var x = 0f
        val fm = textPaint.fontMetrics
        val baseline = pillH / 2f - (fm.ascent + fm.descent) / 2f
        for (i in pills.indices) {
            val w = pillWidths[i]
            val rect = RectF(x, 0f, x + w, pillH)
            val lit = keys and pills[i].bit != 0
            if (lit) {
                canvas.drawRoundRect(rect, pillH / 2f, pillH / 2f, litPaint)
                canvas.drawText(pills[i].label, x + w / 2f, baseline, litTextPaint)
            } else {
                canvas.drawRoundRect(rect, pillH / 2f, pillH / 2f, bgPaint)
                canvas.drawRoundRect(rect, pillH / 2f, pillH / 2f, strokePaint)
                canvas.drawText(pills[i].label, x + w / 2f, baseline, textPaint)
            }
            x += w + gap
        }
    }
}

/**
 * 入力表示の出し入れの管理（BatteryIndicator と同じ形）。
 * メニュー（showDialog の集約点）が開いている間と、メニューの外で開く
 * ダイアログ（ShellPicker・LogDialog）の表示中は隠す。
 * 登録されていない画面では全て何も起きない。
 */
object InputDisplay {
    private class Holder(val view: InputDisplayView) {
        var menuOpen = false
        var external = 0

        fun refreshVisibility() {
            view.visibility = if (!menuOpen && external == 0) View.VISIBLE else View.GONE
        }
    }

    private val holders = WeakHashMap<Activity, Holder>()

    fun register(activity: Activity, view: InputDisplayView) {
        holders[activity] = Holder(view)
        // 画面が閉じたら登録を外す（BatteryIndicator・PadBatteryIndicator と同じ対。
        // 設定をオフにしたときの unregister だけだと、オンのまま閉じたときに保持が残るため）
        (activity as? androidx.lifecycle.LifecycleOwner)?.lifecycle?.addObserver(
            androidx.lifecycle.LifecycleEventObserver { _, event ->
                if (event == androidx.lifecycle.Lifecycle.Event.ON_DESTROY) holders.remove(activity)
            }
        )
    }

    fun unregister(activity: Activity) {
        holders.remove(activity)
    }

    /** ゲーム中のメニューが開いたときに呼ぶ（隠す） */
    fun menuShown(activity: Activity) {
        holders[activity]?.let { it.menuOpen = true; it.refreshVisibility() }
    }

    /** ゲーム中のメニューが閉じたときに呼ぶ（出す） */
    fun menuHidden(activity: Activity) {
        holders[activity]?.let { it.menuOpen = false; it.refreshVisibility() }
    }

    /** メニューの外で開くダイアログの表示開始（隠す） */
    fun externalShown(activity: Activity) {
        holders[activity]?.let { it.external++; it.refreshVisibility() }
    }

    /** [externalShown] と対の終了 */
    fun externalHidden(activity: Activity) {
        holders[activity]?.let { if (it.external > 0) it.external--; it.refreshVisibility() }
    }
}
