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
        return MenuKeys.isAynThor() && !p.getBoolean("padCalibrated", false)
    }

    fun show(activity: Activity, onDone: (() -> Unit)? = null) {
        val p = GameConfig.globalPrefs(activity)
        var dlg: AlertDialog? = null
        dlg = AlertDialog.Builder(activity)
            .setTitle(R.string.padcal_title)
            .setMessage(R.string.padcal_msg)
            .setNegativeButton(android.R.string.cancel) { _, _ -> p.edit().putBoolean("padCalibrated", true).apply(); onDone?.invoke() }
            .setOnKeyListener { _, keyCode, event ->
                if (event.action != KeyEvent.ACTION_DOWN) return@setOnKeyListener keyCode == KeyEvent.KEYCODE_BUTTON_A || keyCode == KeyEvent.KEYCODE_BUTTON_B
                val dev = event.device
                val builtin = dev != null && !dev.isVirtual && !(android.os.Build.VERSION.SDK_INT >= 29 && dev.isExternal)
                when (keyCode) {
                    KeyEvent.KEYCODE_BUTTON_A, KeyEvent.KEYCODE_BUTTON_B -> {
                        if (builtin) {
                            val swap = keyCode == KeyEvent.KEYCODE_BUTTON_A
                            p.edit().putString("builtinPadLayout", if (swap) "swap" else "off").putBoolean("padCalibrated", true).apply()
                            Toast.makeText(activity, if (swap) R.string.padcal_done_swap else R.string.padcal_done_keep, Toast.LENGTH_LONG).show()
                            dlg?.dismiss()
                            onDone?.invoke()
                        } else {
                            Toast.makeText(activity, R.string.padcal_external, Toast.LENGTH_SHORT).show()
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
