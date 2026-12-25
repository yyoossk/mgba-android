package com.mgba.emulator

import android.app.Activity
import android.os.Build
import android.view.View
import android.view.WindowManager
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat

/**
 * 画面の下や横に出る Android の「戻る・ホーム・履歴」のボタン（ナビゲーションバー）と上の通知の帯を、ふだんは隠す。
 * 画面の端から内側へスライドすると少しのあいだだけ出て、また自動で隠れる。
 */
object SystemBars {
    fun hide(a: Activity) = hideWindow(a.window)

    fun hideWindow(w: android.view.Window) {
        runCatching {
            if (Build.VERSION.SDK_INT >= 28) {
                w.attributes = w.attributes.apply {
                    layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES
                }
            }
            WindowInsetsControllerCompat(w, w.decorView).apply {
                systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
                hide(WindowInsetsCompat.Type.systemBars())
            }
        }
    }

    /**
     * 別の窓の中にあるビューに対して、その窓の帯を隠す（ポップアップ窓のように、
     * Window そのものが手に入らない表示物向け）。中身は hideWindow と同じ
     * （端からスライドで一時的に出る＋システムバーを隠す）。
     * ビューがまだ窓に付いていないときは何も起きないので、付いた直後に
     * 呼び直すのは呼び出し側の役目。
     */
    fun hideInWindowOf(v: View) {
        runCatching {
            ViewCompat.getWindowInsetsController(v)?.apply {
                systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
                hide(WindowInsetsCompat.Type.systemBars())
            }
        }
    }
}
