package com.mgba.emulator

import android.app.Activity
import android.os.Build
import android.view.WindowManager
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat

/**
 * 画面の下や横に出る Android の「戻る・ホーム・履歴」のボタン（ナビゲーションバー）と上の通知の帯を、ふだんは隠す。
 * 画面の端から内側へスライドすると少しのあいだだけ出て、また自動で隠れる。
 */
object SystemBars {
    fun hide(a: Activity) = hideWindow(a.window)

    fun hideWindow(w: android.view.Window) =
        hideWindow(w, WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE)

    /**
     * スキンのサイト画面専用。通常のタップではバーが一切出ない方式で隠す。
     * 一時表示型 (BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE) は、利用者の操作に応じてバーが一時的に出ること自体が
     * 仕様のため、隠し直してもタップのたびに一瞬出てしまう。こちらは端からのスワイプでだけ出る方式で、
     * 出た場合は隠し直されるまで残るので、呼び出し側の「見えたら隠し直す」監視と組み合わせて使う。
     */
    fun hideNoTapReveal(a: Activity) =
        hideWindow(a.window, WindowInsetsControllerCompat.BEHAVIOR_SHOW_BARS_BY_SWIPE)

    private fun hideWindow(w: android.view.Window, behavior: Int) {
        runCatching {
            if (Build.VERSION.SDK_INT >= 28) {
                w.attributes = w.attributes.apply {
                    layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES
                }
            }
            WindowInsetsControllerCompat(w, w.decorView).apply {
                systemBarsBehavior = behavior
                hide(WindowInsetsCompat.Type.systemBars())
            }
        }
    }
}
