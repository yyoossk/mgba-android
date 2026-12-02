package com.mgba.emulator

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.PixelFormat
import android.graphics.PorterDuff
import android.graphics.RectF
import android.os.Build
import android.view.SurfaceView
import androidx.annotation.RequiresApi
import androidx.graphics.lowlatency.CanvasFrontBufferedRenderer

/**
 * 画面のボタンを押した光り方を、ゲームの絵や画面の更新を待たずにすぐ出す（Android 10 以降）。
 *   ふつうの描き方では、押してから光るまでに画面の更新 2〜3 回ぶんかかる。
 *   ここではフロントバッファ（画面に出ている絵そのもの）に直接描くので、次の切り替わりで出る。
 *   ボタンの上に透明な層を重ねて、押されているボタンに輪を描く（触れたことはボタンの層へそのまま通す）。
 */
class PadPressLayer(context: Context) : SurfaceView(context) {
    private var renderer: Any? = null
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        color = Color.argb(230, 255, 255, 255)
    }
    private val fill = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.argb(90, 255, 255, 255) }
    private var shown = false

    init {
        setZOrderOnTop(true)
        holder.setFormat(PixelFormat.TRANSLUCENT)
        isClickable = false
        isFocusable = false
        if (Build.VERSION.SDK_INT >= 29) runCatching { renderer = make() }
    }

    override fun onTouchEvent(event: android.view.MotionEvent?): Boolean = false

    @RequiresApi(29)
    private fun make() = CanvasFrontBufferedRenderer(this, object : CanvasFrontBufferedRenderer.Callback<List<RectF>> {
        override fun onDrawFrontBufferedLayer(canvas: Canvas, bufferWidth: Int, bufferHeight: Int, param: List<RectF>) {
            canvas.drawColor(Color.TRANSPARENT, PorterDuff.Mode.CLEAR)
            for (r in param) {
                paint.strokeWidth = r.width() * 0.08f
                canvas.drawOval(r, fill)
                canvas.drawOval(r, paint)
            }
        }

        override fun onDrawMultiBufferedLayer(canvas: Canvas, bufferWidth: Int, bufferHeight: Int, params: Collection<List<RectF>>) {
            // ふつうの層は何も描かない（押した光り方は、ボタンの層が描く）
            canvas.drawColor(Color.TRANSPARENT, PorterDuff.Mode.CLEAR)
        }
    })

    /** 押されているボタンの場所（なければ空）。押した瞬間に輪を描き、離したら消す */
    fun show(rects: List<RectF>) {
        if (Build.VERSION.SDK_INT < 29) return
        @Suppress("UNCHECKED_CAST")
        val r = renderer as? CanvasFrontBufferedRenderer<List<RectF>> ?: return
        runCatching {
            if (rects.isEmpty()) {
                if (shown) r.clear()
                shown = false
            } else {
                r.renderFrontBufferedLayer(rects.map { RectF(it) })
                shown = true
            }
        }
    }

    fun release() {
        if (Build.VERSION.SDK_INT < 29) return
        @Suppress("UNCHECKED_CAST")
        (renderer as? CanvasFrontBufferedRenderer<List<RectF>>)?.let { runCatching { it.release(true) } }
        renderer = null
    }
}
