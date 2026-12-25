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
import android.view.Window
import android.view.WindowManager
import android.widget.FrameLayout
import androidx.appcompat.app.AppCompatActivity

/**
 * 2 つ目の画面に出す窓（パネル・プレビュー・外部画面）は、キー入力の受け取り先にしない。
 * 受け取りのままにしておくと、下の画面を触った後にコントローラーやキーボードのキーが
 * 下の画面の窓へ行ってしまい、上の画面のメニューやゲームがボタンで動かなくなる。
 * タッチは受け取り（フォーカス）と無関係に届くので、パネルのタッチ操作はそのまま効く。
 */
fun Window.keepKeysOnMainScreen() {
    addFlags(WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE)
}

/**
 * キーの受け取りを切り替える（ライブラリパネルのメモ入力など、
 * その窓で文字入力が要るときだけ受け取りに戻す）
 */
fun Window.setPanelKeyFocusable(focusable: Boolean) {
    val lp = attributes
    val flag = WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE
    val next = if (focusable) lp.flags and flag.inv() else lp.flags or flag
    if (lp.flags != next) {
        lp.flags = next
        attributes = lp
    }
}

/**
 * 外部ディスプレイ（HDMI・USB-C・ミラーではない画面）にゲームの画面だけを映す。
 * スマホの画面はボタンだけになる。
 */
class ExternalScreen(
    private val activity: AppCompatActivity,
    private val aspect: () -> Float,
    private val onSurface: (Surface?) -> Unit,
    /** クイック操作のパネルが使用中の画面の ID（避ける）。使っていなければ -1。
     * パネル側は外部画面の使用中画面を避ける作りになっており、こちらも避けないと
     * 同じ画面にゲーム画面とパネルが重なる（1 画面 1 役割）。渡さなければ避けない */
    private val avoidDisplayId: () -> Int = { -1 },
) : DisplayManager.DisplayListener {
    /** 本体に付いている 2 つ目の画面か。分からなければ false（外部の画面として扱う） */
    private fun isBuiltIn(d: Display): Boolean = runCatching {
        (Display::class.java.getMethod("getType").invoke(d) as Int) == 1 // Display.TYPE_INTERNAL
    }.getOrDefault(false)

    private val dm = activity.getSystemService(DisplayManager::class.java)
    private var presentation: GamePresentation? = null

    /** いまゲームを映している画面の ID（映していなければ -1）。クイック操作のパネルが同じ画面を避けるために読む */
    fun activeDisplayId(): Int = presentation?.display?.displayId ?: -1

    fun start() {
        dm?.registerDisplayListener(this, Handler(Looper.getMainLooper()))
        update()
    }

    fun stop() {
        dm?.unregisterDisplayListener(this)
        dismiss()
    }

    /**
     * 画面の取り合いを合わせ直す再評価の受け口（パネル側の refresh() と対）。
     * 相手（クイック操作のパネル）が画面を離した・使い始めたときに、表示イベントが
     * 起きなくても映し直せるようにするためのもの。start() 済みでなくても安全に呼べる
     * （映す画面が無ければ何もせず、選んだ画面が同じなら作り直さない）。
     */
    fun refresh() = update()

    private fun update() {
        // 外部の画面だけに映す（本体の 2 つ目の画面はクイック操作のパネルの担当）。
        // パネルが使用中の画面も避ける（パネル側の避け方と対にする）
        val avoid = avoidDisplayId()
        val candidates = dm?.getDisplays(DisplayManager.DISPLAY_CATEGORY_PRESENTATION)
            ?.filter { !isBuiltIn(it) && it.displayId != avoid }
        // 今映している画面が候補に残っている間はそちらを優先する。候補の先頭は
        // システムの優先順で決まるため、新しい画面を挿すと並びが変わり、表示先が
        // パネルと入れ替わる余地がある（パネル側の pickDisplay と対の扱い）
        val currentId = presentation?.display?.displayId ?: -1
        val d = candidates?.firstOrNull { it.displayId == currentId } ?: candidates?.firstOrNull()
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
        window?.keepKeysOnMainScreen()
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
