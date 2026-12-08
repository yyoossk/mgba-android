package com.mgba.emulator

import android.app.Activity
import android.app.AlertDialog
import android.view.KeyEvent
import android.widget.Toast

/**
 * 本体のボタンを合わせる（v1.11.7）。
 *   「本体の A ボタンを押してください」と出し、実際に届いた番号から、A・B を入れ替えるかを決めて覚える。
 *   ファームウェアや本体の設定（ボタンの並びの切り替え）で番号の付け方が変わっても、押したボタンで正しく決まる。
 *     A を押して BUTTON_B が届いた → 外付けのコントローラーと同じ（右 ＝ B ＝ ゲームの A）→ 入れ替えない
 *     A を押して BUTTON_A が届いた → 書いてある文字どおりの番号 → 入れ替える
 */
object PadCalibrate {
    fun needed(activity: Activity): Boolean {
        val p = GameConfig.globalPrefs(activity)
        // v1.11.9：AYN のコントローラーは名前で見分けて自動で合わせるので、最初の確認はもう出さない（設定からはやり直せる）
        return false && !p.getBoolean("padCalibrated2", false)
    }

    fun show(activity: Activity, onDone: (() -> Unit)? = null) {
        val p = GameConfig.globalPrefs(activity)
        var dlg: AlertDialog? = null
        dlg = AlertDialog.Builder(activity)
            .setTitle(R.string.padcal_title)
            .setMessage(R.string.padcal_msg)
            .setNegativeButton(android.R.string.cancel) { _, _ -> p.edit().putBoolean("padCalibrated2", true).apply(); onDone?.invoke() }
            .setOnKeyListener { _, keyCode, event ->
                if (event.action != KeyEvent.ACTION_DOWN) return@setOnKeyListener keyCode == KeyEvent.KEYCODE_BUTTON_A || keyCode == KeyEvent.KEYCODE_BUTTON_B
                // v1.11.8：AYN Thor の本体のボタンは、Android からは「外付けのコントローラー」として届く（中で USB の
                // コントローラーとしてつながっているため）。そのため本体のボタンだけを直す処理がこれまで一度も効いていなかった。
                // 押されたコントローラーそのもの（機器の識別子）を覚えて、その機器にだけ入れ替えを使う
                val dev = event.device
                when (keyCode) {
                    KeyEvent.KEYCODE_BUTTON_A, KeyEvent.KEYCODE_BUTTON_B -> {
                        if (dev != null && !dev.isVirtual) {
                            val swap = keyCode == KeyEvent.KEYCODE_BUTTON_A
                            p.edit()
                                .putString("padSwapDevice2", dev.descriptor ?: "")
                                .putString("padSwapDeviceName2", dev.name ?: "")
                                .putBoolean("padSwapOn", swap)
                                .putBoolean("padCalibrated2", true).apply()
                            Toast.makeText(activity, if (swap) R.string.padcal_done_swap else R.string.padcal_done_keep, Toast.LENGTH_LONG).show()
                            dlg?.dismiss()
                            onDone?.invoke()
                        }
                        true
                    }
                    else -> false
                }
            }
            .create()
        dlg.setCanceledOnTouchOutside(false)
        dlg.show()
    }
}
