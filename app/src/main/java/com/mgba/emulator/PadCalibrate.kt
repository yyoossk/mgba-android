package com.mgba.emulator

import android.app.Activity
import android.app.AlertDialog
import android.content.Context
import android.view.KeyEvent
import android.widget.Toast

/**
 * 本体のボタンを合わせる（v1.11.12、v1.14.1 で X・Y も）。
 *   「A」「B」「X」「Y」と書いてあるボタンを順に押してもらい、届いた番号をそのコントローラー（機器の識別子）ごとに覚える。
 *   覚えたボタンは、ファームウェア・本体の設定・入れ替えの設定・言語による決定の向きに関係なく、
 *     ゲーム中：A ＝ ゲームの A、B ＝ ゲームの B、X ＝「X ボタン」の割り当て（最初は A の連射）、Y ＝「Y ボタン」の割り当て（最初は B の連射）
 *     メニュー：A ＝ 決定、B ＝ 戻る
 *   になる。
 *   AYN の本体では、アプリを起動した直後に 1 回だけ出す（ゲームの途中では出さない）。
 */
object PadCalibrate {
    private const val KEY_DEV = "padCal3Device"
    private const val KEY_A = "padCal3A"
    private const val KEY_B = "padCal3B"
    private const val KEY_X = "padCal3X"
    private const val KEY_Y = "padCal3Y"
    private const val KEY_DONE = "padCal4Done"

    private var showing = false

    /** AYN の本体で、まだ合わせていない */
    fun needed(context: Context): Boolean = false
    // v1.15.2：起動直後に自動では出さない。AYN の本体は RetroArch の自動設定と同じ並びが既定になったので、
    // ずれていたときだけ「設定 → 入力 → 本体のボタンを合わせる」で合わせる

    /** 本体のコントローラーが AYN（Thor・Odin など） */
    fun hasAynPad(): Boolean = runCatching {
        android.view.InputDevice.getDeviceIds().any { id ->
            val d = android.view.InputDevice.getDevice(id) ?: return@any false
            !d.isVirtual && MenuKeys.isAynDevice(d)
        }
    }.getOrDefault(false)

    /** 覚えたボタンなら 1 = A、2 = B、3 = X、4 = Y。それ以外は 0 */
    fun which(context: Context, event: KeyEvent): Int {
        val dev = event.device ?: return 0
        val p = GameConfig.globalPrefs(context)
        val d = p.getString(KEY_DEV, null) ?: return 0
        if (d.isEmpty() || d != dev.descriptor) return 0
        return when (event.keyCode) {
            p.getInt(KEY_A, -1) -> 1
            p.getInt(KEY_B, -1) -> 2
            p.getInt(KEY_X, -1) -> 3
            p.getInt(KEY_Y, -1) -> 4
            else -> 0
        }
    }

    /** このコントローラーは合わせてある（覚えた番号を使う） */
    fun calibrated(context: Context, dev: android.view.InputDevice?): Boolean {
        val d = GameConfig.globalPrefs(context).getString(KEY_DEV, null) ?: return false
        return dev != null && d.isNotEmpty() && d == dev.descriptor
    }

    fun show(activity: Activity, onDone: (() -> Unit)? = null) {
        if (showing) return // 2 回続けて出さない
        showing = true
        val p = GameConfig.globalPrefs(activity)
        val msgs = listOf(R.string.padcal_msg_a, R.string.padcal_msg_b, R.string.padcal_msg_x, R.string.padcal_msg_y)
        val codes = IntArray(4) { -1 }
        var step = 0
        var dlg: AlertDialog? = null
        dlg = AlertDialog.Builder(activity)
            .setTitle(R.string.padcal_title)
            .setMessage(msgs[0])
            .setNegativeButton(android.R.string.cancel) { _, _ -> p.edit().putBoolean(KEY_DONE, true).apply() }
            .setOnKeyListener { _, keyCode, event ->
                val dev = event.device
                val face = keyCode == KeyEvent.KEYCODE_BUTTON_A || keyCode == KeyEvent.KEYCODE_BUTTON_B ||
                    keyCode == KeyEvent.KEYCODE_BUTTON_X || keyCode == KeyEvent.KEYCODE_BUTTON_Y ||
                    keyCode == KeyEvent.KEYCODE_BUTTON_C || keyCode == KeyEvent.KEYCODE_BUTTON_Z ||
                    keyCode == KeyEvent.KEYCODE_DPAD_CENTER || keyCode == KeyEvent.KEYCODE_ENTER
                if (dev == null || dev.isVirtual || !face) return@setOnKeyListener false
                if (event.action != KeyEvent.ACTION_UP) return@setOnKeyListener true
                if (codes.take(step).contains(keyCode)) return@setOnKeyListener true // 同じボタンをもう一度押した
                codes[step] = keyCode
                step++
                if (step < 4) {
                    dlg?.setMessage(activity.getString(msgs[step]))
                } else {
                    p.edit().putString(KEY_DEV, dev.descriptor ?: "").putInt(KEY_A, codes[0]).putInt(KEY_B, codes[1])
                        .putInt(KEY_X, codes[2]).putInt(KEY_Y, codes[3]).putBoolean(KEY_DONE, true).apply()
                    Toast.makeText(activity, R.string.padcal_done, Toast.LENGTH_LONG).show()
                    dlg?.dismiss()
                }
                true
            }
            .create()
        dlg.setCanceledOnTouchOutside(false)
        dlg.setOnDismissListener { showing = false; onDone?.invoke() }
        dlg.show()
    }
}
