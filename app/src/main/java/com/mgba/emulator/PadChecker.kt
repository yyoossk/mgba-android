package com.mgba.emulator

import android.app.Activity
import android.app.AlertDialog
import android.content.Context
import android.view.InputDevice
import android.view.KeyEvent
import android.view.MotionEvent
import android.widget.TextView

/**
 * ボタンチェッカー（v1.14.1）：外付けのコントローラーのボタンを押すと、
 * 届いた番号・どのコントローラーか・ゲームでの働き（今の割り当て）を表示する。スティック・トリガーの値も出す。
 * 設定の「入力」に、外付けのコントローラーがつながっているときだけ出る。
 */
object PadChecker {
    /** 外付けのコントローラー（ゲームパッド・ジョイスティック）がつながっている */
    fun hasExternalPad(): Boolean = runCatching {
        InputDevice.getDeviceIds().any { id ->
            val d = InputDevice.getDevice(id) ?: return@any false
            val pad = d.sources and InputDevice.SOURCE_GAMEPAD == InputDevice.SOURCE_GAMEPAD ||
                d.sources and InputDevice.SOURCE_JOYSTICK == InputDevice.SOURCE_JOYSTICK
            pad && !d.isVirtual
        }
    }.getOrDefault(false)

    private fun actionText(context: Context, event: KeyEvent): String {
        val prefs = GameConfig.globalPrefs(context)
        return when (PadCalibrate.which(context, event)) {
            1 -> KeyMap.Action.A.label(context)
            2 -> KeyMap.Action.B.label(context)
            else -> {
                val code = MenuKeys.padKey(context, event)
                val profile = KeyMap.profileOf(event.device)
                val table = if (KeyMap.hasProfile(prefs, profile)) KeyMap.table(prefs, profile) else KeyMap.table(prefs)
                table[code]?.label(context) ?: "—"
            }
        }
    }

    fun show(activity: Activity) {
        if (!hasExternalPad()) {
            android.widget.Toast.makeText(activity, R.string.padcheck_none, android.widget.Toast.LENGTH_LONG).show()
            return
        }
        val pad = (16 * activity.resources.displayMetrics.density).toInt()
        val tv = TextView(activity).apply {
            setPadding(pad, pad, pad, pad)
            textSize = 15f
            setText(R.string.padcheck_wait)
            isFocusable = true
            isFocusableInTouchMode = true
        }
        val keyLines = ArrayDeque<String>()
        var axisLine = ""
        fun render() {
            tv.text = (keyLines.toList() + listOfNotNull(axisLine.ifEmpty { null })).joinToString("\n\n")
        }
        tv.setOnGenericMotionListener { _, ev ->
            if (ev.source and InputDevice.SOURCE_JOYSTICK != InputDevice.SOURCE_JOYSTICK || ev.action != MotionEvent.ACTION_MOVE) return@setOnGenericMotionListener false
            val axes = listOf(
                MotionEvent.AXIS_X to "X", MotionEvent.AXIS_Y to "Y", MotionEvent.AXIS_Z to "Z", MotionEvent.AXIS_RZ to "RZ",
                MotionEvent.AXIS_HAT_X to "HAT_X", MotionEvent.AXIS_HAT_Y to "HAT_Y",
                MotionEvent.AXIS_LTRIGGER to "LTRIGGER", MotionEvent.AXIS_RTRIGGER to "RTRIGGER",
                MotionEvent.AXIS_BRAKE to "BRAKE", MotionEvent.AXIS_GAS to "GAS")
            val moved = axes.mapNotNull { (a, n) -> ev.getAxisValue(a).takeIf { kotlin.math.abs(it) > 0.2f }?.let { "$n ${"%.2f".format(it)}" } }
            axisLine = if (moved.isEmpty()) "" else "🕹 " + moved.joinToString("  ")
            render()
            true
        }
        val dlg = AlertDialog.Builder(activity)
            .setTitle(R.string.padcheck_title)
            .setView(tv)
            .setPositiveButton(R.string.padcheck_close, null)
            .create()
        dlg.setOnKeyListener { d, keyCode, event ->
            if (event.device == null || event.device.isVirtual) {
                if (keyCode == KeyEvent.KEYCODE_BACK && event.action == KeyEvent.ACTION_UP) d.dismiss()
                return@setOnKeyListener keyCode == KeyEvent.KEYCODE_BACK
            }
            if (event.action == KeyEvent.ACTION_DOWN && event.repeatCount == 0) {
                val name = KeyEvent.keyCodeToString(keyCode).removePrefix("KEYCODE_")
                val auto = PadAutoconfig.nameOf(activity, event.device)?.let { "（自動設定：$it）" } ?: ""
                val line = "${event.device.name}$auto\n$name（$keyCode・scan ${event.scanCode}） → ${actionText(activity, event)}"
                keyLines.addFirst(line)
                while (keyLines.size > 4) keyLines.removeLast()
                render()
            }
            true // チェッカーの中ではボタンを何にも使わない（B でも閉じない）
        }
        dlg.setOnShowListener { tv.requestFocus() }
        dlg.show()
    }
}
