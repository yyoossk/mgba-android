package com.mgba.emulator

import android.app.Presentation
import android.content.Context
import android.graphics.Color
import android.hardware.display.DisplayManager
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.Display
import android.view.Surface
import android.view.SurfaceHolder
import android.view.SurfaceView
import android.view.ViewGroup
import android.widget.FrameLayout
import androidx.appcompat.app.AppCompatActivity

/**
 * 外部ディスプレイ（HDMI・USB-C・ミラーではない画面）にゲームの画面だけを映す。
 * スマホの画面はボタンだけになる。
 */
class ExternalScreen(
    private val activity: AppCompatActivity,
    private val aspect: () -> Float,
    private val builtInToo: Boolean = false,
    private val onSurface: (Surface?) -> Unit,
) : DisplayManager.DisplayListener {
    /** 今映している画面が広い色（Display P3 など）に対応しているか */
    val wideColor: Boolean get() = presentation?.display?.isWideColorGamut == true

    /** 本体に付いている 2 つ目の画面（AYN Thor の下の画面など）か。分からなければ false（外部の画面として扱う） */
    private fun isBuiltIn(d: Display): Boolean = runCatching {
        (Display::class.java.getMethod("getType").invoke(d) as Int) == 1 // Display.TYPE_INTERNAL
    }.getOrDefault(false)

    private val dm = activity.getSystemService(DisplayManager::class.java)
    private var presentation: GamePresentation? = null

    fun start() {
        dm?.registerDisplayListener(this, Handler(Looper.getMainLooper()))
        update()
    }

    fun stop() {
        dm?.unregisterDisplayListener(this)
        dismiss()
    }

    private fun update() {
        // 本体の 2 つ目の画面には、設定で選んだときだけ映す（ふつうは手元の画面で遊ぶ）
        val d = dm?.getDisplays(DisplayManager.DISPLAY_CATEGORY_PRESENTATION)?.firstOrNull { builtInToo || !isBuiltIn(it) }
        if (d == null) {
            dismiss()
            return
        }
        if (presentation?.display?.displayId == d.displayId) return
        dismiss()
        runCatching {
            presentation = GamePresentation(activity, d, aspect, onSurface).also { it.show() }
        }.onFailure { presentation = null }
    }

    private fun dismiss() {
        presentation?.let {
            runCatching { it.dismiss() }
            onSurface(null)
        }
        presentation = null
    }

    override fun onDisplayAdded(displayId: Int) = update()
    override fun onDisplayRemoved(displayId: Int) = update()
    override fun onDisplayChanged(displayId: Int) = update()
}

private class GamePresentation(
    context: Context, display: Display,
    private val aspect: () -> Float,
    private val onSurface: (Surface?) -> Unit,
) : Presentation(context, display) {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val sv = SurfaceView(context)
        val root = object : FrameLayout(context) {
            override fun onLayout(changed: Boolean, l: Int, t: Int, r: Int, b: Int) {
                // ゲームの縦横比のまま、いちばん大きく真ん中に
                val w = r - l
                val h = b - t
                val a = aspect().takeIf { it > 0f } ?: 1.5f
                var sw = w
                var sh = (w / a).toInt()
                if (sh > h) { sh = h; sw = (h * a).toInt() }
                val x = (w - sw) / 2
                val y = (h - sh) / 2
                sv.layout(x, y, x + sw, y + sh)
            }
        }
        root.setBackgroundColor(Color.BLACK)
        root.addView(sv, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
        sv.holder.addCallback(object : SurfaceHolder.Callback {
            override fun surfaceCreated(holder: SurfaceHolder) = onSurface(holder.surface)
            override fun surfaceChanged(holder: SurfaceHolder, format: Int, width: Int, height: Int) = onSurface(holder.surface)
            override fun surfaceDestroyed(holder: SurfaceHolder) = onSurface(null)
        })
        setContentView(root)
    }
}

/**
 * 折りたたみスマホ：机に置いて半分に折った形（テーブルトップ）なら、上の画面にゲーム、下の画面にボタン。
 * onFold には折り目の上端の y（ウィンドウの中の位置。折っていなければ 0）が届く。
 */
class FoldWatcher(private val activity: AppCompatActivity, private val onFold: (Int) -> Unit) {
    private var adapter: androidx.window.java.layout.WindowInfoTrackerCallbackAdapter? = null
    private val listener = androidx.core.util.Consumer<androidx.window.layout.WindowLayoutInfo> { info ->
        val fold = info.displayFeatures.filterIsInstance<androidx.window.layout.FoldingFeature>().firstOrNull {
            it.state == androidx.window.layout.FoldingFeature.State.HALF_OPENED &&
                it.orientation == androidx.window.layout.FoldingFeature.Orientation.HORIZONTAL
        }
        onFold(fold?.bounds?.top ?: 0)
    }

    fun start() {
        runCatching {
            val a = androidx.window.java.layout.WindowInfoTrackerCallbackAdapter(androidx.window.layout.WindowInfoTracker.getOrCreate(activity))
            a.addWindowLayoutInfoListener(activity, androidx.core.content.ContextCompat.getMainExecutor(activity), listener)
            adapter = a
        }
    }

    fun stop() {
        runCatching { adapter?.removeWindowLayoutInfoListener(listener) }
        adapter = null
    }
}
