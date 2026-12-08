package com.mgba.emulator

import android.app.Activity
import android.app.AlertDialog
import android.content.Context
import android.view.KeyEvent
import android.widget.Toast

/**
 * 本体のボタンを合わせる（v1.11.12）。
 *   「A と書いてあるボタン」「B と書いてあるボタン」を順に押してもらい、届いた番号をそのコントローラー（機器の識別子）ごとに覚える。
 *   覚えたボタンは、ボタンの割り当ての表・入れ替えの設定・言語による決定の向きに関係なく、
 *     ゲーム中：A と書いてあるボタン ＝ ゲームの A、B と書いてあるボタン ＝ ゲームの B
 *     メニュー：A と書いてあるボタン ＝ 決定、B と書いてあるボタン ＝ 戻る
 *   になる（ファームウェア・本体の設定・前に変えた割り当てがどうなっていても、押したとおりに決まる）。
 */
object PadCalibrate {
    private const val KEY_DEV = "padCal3Device"
    private const val KEY_A = "padCal3A"
    private const val KEY_B = "padCal3B"
    private const val KEY_DONE = "padCal3Done"

    /** AYN Thor で、まだ合わせていなければ、最初にゲームを始めたとき 1 回だけ出す */
    fun needed(activity: Activity): Boolean =
        !GameConfig.globalPrefs(activity).getBoolean(KEY_DONE, false) && (MenuKeys.isAynThor() || hasAynPad())

    /** 本体のコントローラーが AYN（Thor・Odin など。Android には「Ayn Odin」などの名前で届く） */
    private fun hasAynPad(): Boolean = runCatching {
        android.view.InputDevice.getDeviceIds().any { id ->
            val d = android.view.InputDevice.getDevice(id) ?: return@any false
            val n = (d.name ?: "").lowercase(java.util.Locale.ROOT)
            !d.isVirtual && (n.contains("ayn") || n.contains("odin"))
        }
    }.getOrDefault(false)

    /** 覚えたボタンなら 1 = A、2 = B。それ以外は 0 */
    fun which(context: Context, event: KeyEvent): Int {
        val dev = event.device ?: return 0
        val p = GameConfig.globalPrefs(context)
        val d = p.getString(KEY_DEV, null) ?: return 0
        if (d.isEmpty() || d != dev.descriptor) return 0
        return when (event.keyCode) {
            p.getInt(KEY_A, -1) -> 1
            p.getInt(KEY_B, -1) -> 2
            else -> 0
        }
    }

    fun show(activity: Activity, onDone: (() -> Unit)? = null) {
        val p = GameConfig.globalPrefs(activity)
        var step = 0
        var codeA = -1
        var dlg: AlertDialog? = null
        dlg = AlertDialog.Builder(activity)
            .setTitle(R.string.padcal_title)
            .setMessage(R.string.padcal_msg_a)
            .setNegativeButton(android.R.string.cancel) { _, _ -> p.edit().putBoolean(KEY_DONE, true).apply(); onDone?.invoke() }
            .setOnKeyListener { _, keyCode, event ->
                val dev = event.device
                val pad = dev != null && !dev.isVirtual && keyCode != KeyEvent.KEYCODE_BACK && keyCode != KeyEvent.KEYCODE_VOLUME_UP &&
                    keyCode != KeyEvent.KEYCODE_VOLUME_DOWN && !KeyEvent.isModifierKey(keyCode) && keyCode != KeyEvent.KEYCODE_DPAD_UP &&
                    keyCode != KeyEvent.KEYCODE_DPAD_DOWN && keyCode != KeyEvent.KEYCODE_DPAD_LEFT && keyCode != KeyEvent.KEYCODE_DPAD_RIGHT
                if (!pad) return@setOnKeyListener false
                if (event.action != KeyEvent.ACTION_UP) return@setOnKeyListener true
                if (step == 0) {
                    codeA = keyCode
                    step = 1
                    dlg?.setMessage(activity.getString(R.string.padcal_msg_b))
                } else if (keyCode != codeA) {
                    p.edit().putString(KEY_DEV, dev!!.descriptor ?: "").putInt(KEY_A, codeA).putInt(KEY_B, keyCode)
                        .putBoolean(KEY_DONE, true).apply()
                    Toast.makeText(activity, R.string.padcal_done, Toast.LENGTH_LONG).show()
                    dlg?.dismiss()
                    onDone?.invoke()
                }
                true
            }
            .create()
        dlg.setCanceledOnTouchOutside(false)
        dlg.show()
    }
}
