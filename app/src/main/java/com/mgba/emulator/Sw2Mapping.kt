package com.mgba.emulator

import android.view.KeyEvent

/** 単体の Joy-Con の持ち方 */
enum class Sw2Grip { VERTICAL, SIDEWAYS }

/**
 * 1 プレイヤー分の入力の姿（このアプリのキーコード＝KeyEvent の定数で表したボタンと、軸）。
 * スティックは −1〜1（上が +）。トリガーはゲームキューブのアナログ（0〜1）だけが入る。
 */
class Sw2Frame(
    val codes: Set<Int>,
    val lx: Float, val ly: Float,
    val rx: Float, val ry: Float,
    val trigL: Float, val trigR: Float,
    val accelX: Float, val accelY: Float, val accelZ: Float,
    val gyroX: Float, val gyroY: Float, val gyroZ: Float,
    val hasMotion: Boolean,
) {
}

/**
 * Switch 2 コントローラーのボタンを、このアプリのキーコードに移す。
 * 並びはこのアプリの約束（PadAutoconfig と同じ：右のボタン＝BUTTON_B がゲームの A、
 * 下のボタン＝BUTTON_A がゲームの B、X・Y は文字どおり）に従う。
 * 横持ちの回転は仕様（virtual-gamepad.md の SidewaysMapper）に従う。
 */
object Sw2Mapping {

    private fun addIf(out: MutableSet<Int>, buttons: Long, bit: Long, code: Int) {
        if (buttons and bit != 0L) out += code
    }

    /** Pro コントローラー（とペアにした Joy-Con の合体形）の並び */
    private fun proCodes(buttons: Long, paddles: Int, out: MutableSet<Int>) {
        addIf(out, buttons, Sw2Buttons.A, KeyEvent.KEYCODE_BUTTON_B)
        addIf(out, buttons, Sw2Buttons.B, KeyEvent.KEYCODE_BUTTON_A)
        addIf(out, buttons, Sw2Buttons.X, KeyEvent.KEYCODE_BUTTON_X)
        addIf(out, buttons, Sw2Buttons.Y, KeyEvent.KEYCODE_BUTTON_Y)
        addIf(out, buttons, Sw2Buttons.DPAD_UP, KeyEvent.KEYCODE_DPAD_UP)
        addIf(out, buttons, Sw2Buttons.DPAD_DOWN, KeyEvent.KEYCODE_DPAD_DOWN)
        addIf(out, buttons, Sw2Buttons.DPAD_LEFT, KeyEvent.KEYCODE_DPAD_LEFT)
        addIf(out, buttons, Sw2Buttons.DPAD_RIGHT, KeyEvent.KEYCODE_DPAD_RIGHT)
        addIf(out, buttons, Sw2Buttons.L, KeyEvent.KEYCODE_BUTTON_L1)
        addIf(out, buttons, Sw2Buttons.R, KeyEvent.KEYCODE_BUTTON_R1)
        addIf(out, buttons, Sw2Buttons.ZL, KeyEvent.KEYCODE_BUTTON_L2)
        addIf(out, buttons, Sw2Buttons.ZR, KeyEvent.KEYCODE_BUTTON_R2)
        addIf(out, buttons, Sw2Buttons.PLUS, KeyEvent.KEYCODE_BUTTON_START)
        addIf(out, buttons, Sw2Buttons.MINUS, KeyEvent.KEYCODE_BUTTON_SELECT)
        addIf(out, buttons, Sw2Buttons.LS, KeyEvent.KEYCODE_BUTTON_THUMBL)
        addIf(out, buttons, Sw2Buttons.RS, KeyEvent.KEYCODE_BUTTON_THUMBR)
        addIf(out, buttons, Sw2Buttons.HOME, KeyEvent.KEYCODE_BUTTON_MODE)
        addIf(out, buttons, Sw2Buttons.CAPTURE, KeyEvent.KEYCODE_BUTTON_C)
        addIf(out, buttons, Sw2Buttons.CHAT, KeyEvent.KEYCODE_BUTTON_2)
        if (paddles and 0x02 != 0) out += KeyEvent.KEYCODE_BUTTON_Z // GL
        if (paddles and 0x01 != 0) out += KeyEvent.KEYCODE_BUTTON_1 // GR
    }

    fun proFrame(
        buttons: Long, paddles: Int,
        lx: Float, ly: Float, rx: Float, ry: Float,
        accelX: Float, accelY: Float, accelZ: Float,
        gyroX: Float, gyroY: Float, gyroZ: Float, hasMotion: Boolean,
    ): Sw2Frame {
        val out = HashSet<Int>()
        proCodes(buttons, paddles, out)
        return Sw2Frame(out, lx, ly, rx, ry, 0f, 0f, accelX, accelY, accelZ, gyroX, gyroY, gyroZ, hasMotion)
    }

    /** ペア：左と右のレポートを 1 人分に合わせる（左が左半分、右が右半分を受け持つ） */
    fun pairFrame(
        left: Sw2Report, right: Sw2Report,
        calL: StickCalibrator, calR: StickCalibrator,
    ): Sw2Frame {
        val buttons = (left.buttons and Sw2Buttons.LEFT_HALF) or (right.buttons and Sw2Buttons.RIGHT_HALF)
        val (lx, ly) = calL.normalize(left.leftStickRawX, left.leftStickRawY)
        val (rx, ry) = calR.normalize(right.rightStickRawX, right.rightStickRawY)
        // 傾き・回転は左の Joy-Con のものを代表にする
        return proFrame(
            buttons, 0, lx, ly, rx, ry,
            left.accelX, left.accelY, left.accelZ, left.gyroX, left.gyroY, left.gyroZ, true,
        )
    }

    fun singleFrame(
        report: Sw2Report, model: Sw2Model, grip: Sw2Grip,
        calMain: StickCalibrator, calSub: StickCalibrator,
        trigCalL: GcTriggerCalibrator, trigCalR: GcTriggerCalibrator,
    ): Sw2Frame {
        val b = report.buttons
        val out = HashSet<Int>()
        return when (model) {
            Sw2Model.PRO -> {
                val (lx, ly) = calMain.normalize(report.leftStickRawX, report.leftStickRawY)
                val (rx, ry) = calSub.normalize(report.rightStickRawX, report.rightStickRawY)
                proFrame(
                    b, report.paddles, lx, ly, rx, ry,
                    report.accelX, report.accelY, report.accelZ,
                    report.gyroX, report.gyroY, report.gyroZ, true,
                )
            }
            Sw2Model.GAMECUBE -> {
                val (lx, ly) = calMain.normalize(report.leftStickRawX, report.leftStickRawY)
                val (rx, ry) = calSub.normalize(report.rightStickRawX, report.rightStickRawY)
                addIf(out, b, Sw2Buttons.A, KeyEvent.KEYCODE_BUTTON_B)
                addIf(out, b, Sw2Buttons.B, KeyEvent.KEYCODE_BUTTON_A)
                addIf(out, b, Sw2Buttons.X, KeyEvent.KEYCODE_BUTTON_X)
                addIf(out, b, Sw2Buttons.Y, KeyEvent.KEYCODE_BUTTON_Y)
                addIf(out, b, Sw2Buttons.DPAD_UP, KeyEvent.KEYCODE_DPAD_UP)
                addIf(out, b, Sw2Buttons.DPAD_DOWN, KeyEvent.KEYCODE_DPAD_DOWN)
                addIf(out, b, Sw2Buttons.DPAD_LEFT, KeyEvent.KEYCODE_DPAD_LEFT)
                addIf(out, b, Sw2Buttons.DPAD_RIGHT, KeyEvent.KEYCODE_DPAD_RIGHT)
                // Z ボタンは ZR のビットで届く → R1。L・R のクリックはスティック押し込みの場所へ。
                // アナログの引きはトリガーの軸として出し、L2・R2 の操作はそちらから行う（仕様の AnalogTriggerMapper）
                addIf(out, b, Sw2Buttons.ZR, KeyEvent.KEYCODE_BUTTON_R1)
                addIf(out, b, Sw2Buttons.ZL, KeyEvent.KEYCODE_BUTTON_L1)
                addIf(out, b, Sw2Buttons.L, KeyEvent.KEYCODE_BUTTON_THUMBL)
                addIf(out, b, Sw2Buttons.R, KeyEvent.KEYCODE_BUTTON_THUMBR)
                addIf(out, b, Sw2Buttons.PLUS, KeyEvent.KEYCODE_BUTTON_START)
                addIf(out, b, Sw2Buttons.MINUS, KeyEvent.KEYCODE_BUTTON_SELECT)
                addIf(out, b, Sw2Buttons.HOME, KeyEvent.KEYCODE_BUTTON_MODE)
                addIf(out, b, Sw2Buttons.CAPTURE, KeyEvent.KEYCODE_BUTTON_C)
                addIf(out, b, Sw2Buttons.CHAT, KeyEvent.KEYCODE_BUTTON_2)
                val tl = trigCalL.map(report.triggerL, b and Sw2Buttons.L != 0L) / 255f
                val tr = trigCalR.map(report.triggerR, b and Sw2Buttons.R != 0L) / 255f
                Sw2Frame(
                    out, lx, ly, rx, ry, tl, tr,
                    report.accelX, report.accelY, report.accelZ,
                    report.gyroX, report.gyroY, report.gyroZ, true,
                )
            }
            Sw2Model.JOYCON_L -> {
                val (sx, sy) = calMain.normalize(report.leftStickRawX, report.leftStickRawY)
                if (grip == Sw2Grip.SIDEWAYS) {
                    // 左 Joy-Con を 90° 反時計回りに回した持ち方：スティックは (−y, x)、十字は面ボタンへ
                    addIf(out, b, Sw2Buttons.DPAD_RIGHT, KeyEvent.KEYCODE_BUTTON_X)
                    addIf(out, b, Sw2Buttons.DPAD_DOWN, KeyEvent.KEYCODE_BUTTON_B)
                    addIf(out, b, Sw2Buttons.DPAD_LEFT, KeyEvent.KEYCODE_BUTTON_A)
                    addIf(out, b, Sw2Buttons.DPAD_UP, KeyEvent.KEYCODE_BUTTON_Y)
                    addIf(out, b, Sw2Buttons.SL_L, KeyEvent.KEYCODE_BUTTON_R1)
                    addIf(out, b, Sw2Buttons.SR_L, KeyEvent.KEYCODE_BUTTON_R2)
                    addIf(out, b, Sw2Buttons.L, KeyEvent.KEYCODE_BUTTON_L1)
                    addIf(out, b, Sw2Buttons.ZL, KeyEvent.KEYCODE_BUTTON_L2)
                    addIf(out, b, Sw2Buttons.MINUS, KeyEvent.KEYCODE_BUTTON_START) // 単体では − が + の代わり
                    addIf(out, b, Sw2Buttons.LS, KeyEvent.KEYCODE_BUTTON_THUMBL)
                    addIf(out, b, Sw2Buttons.CAPTURE, KeyEvent.KEYCODE_BUTTON_C)
                    Sw2Frame(
                        out, -sy, sx, 0f, 0f, 0f, 0f,
                        report.accelX, report.accelY, report.accelZ,
                        report.gyroX, report.gyroY, report.gyroZ, true,
                    )
                } else {
                    addIf(out, b, Sw2Buttons.DPAD_UP, KeyEvent.KEYCODE_DPAD_UP)
                    addIf(out, b, Sw2Buttons.DPAD_DOWN, KeyEvent.KEYCODE_DPAD_DOWN)
                    addIf(out, b, Sw2Buttons.DPAD_LEFT, KeyEvent.KEYCODE_DPAD_LEFT)
                    addIf(out, b, Sw2Buttons.DPAD_RIGHT, KeyEvent.KEYCODE_DPAD_RIGHT)
                    addIf(out, b, Sw2Buttons.L, KeyEvent.KEYCODE_BUTTON_L1)
                    addIf(out, b, Sw2Buttons.ZL, KeyEvent.KEYCODE_BUTTON_L2)
                    addIf(out, b, Sw2Buttons.SL_L, KeyEvent.KEYCODE_BUTTON_R1) // 足りない肩を SL・SR で補う
                    addIf(out, b, Sw2Buttons.SR_L, KeyEvent.KEYCODE_BUTTON_R2)
                    addIf(out, b, Sw2Buttons.MINUS, KeyEvent.KEYCODE_BUTTON_SELECT)
                    addIf(out, b, Sw2Buttons.LS, KeyEvent.KEYCODE_BUTTON_THUMBL)
                    addIf(out, b, Sw2Buttons.CAPTURE, KeyEvent.KEYCODE_BUTTON_C)
                    Sw2Frame(
                        out, sx, sy, 0f, 0f, 0f, 0f,
                        report.accelX, report.accelY, report.accelZ,
                        report.gyroX, report.gyroY, report.gyroZ, true,
                    )
                }
            }
            Sw2Model.JOYCON_R -> {
                val (sx, sy) = calMain.normalize(report.rightStickRawX, report.rightStickRawY)
                if (grip == Sw2Grip.SIDEWAYS) {
                    // 右 Joy-Con を 90° 時計回りに回した持ち方：スティックは (y, −x) で左スティックとして出す
                    addIf(out, b, Sw2Buttons.Y, KeyEvent.KEYCODE_BUTTON_X)
                    addIf(out, b, Sw2Buttons.X, KeyEvent.KEYCODE_BUTTON_B)
                    addIf(out, b, Sw2Buttons.A, KeyEvent.KEYCODE_BUTTON_A)
                    addIf(out, b, Sw2Buttons.B, KeyEvent.KEYCODE_BUTTON_Y)
                    addIf(out, b, Sw2Buttons.SL_R, KeyEvent.KEYCODE_BUTTON_L1)
                    addIf(out, b, Sw2Buttons.SR_R, KeyEvent.KEYCODE_BUTTON_L2)
                    addIf(out, b, Sw2Buttons.R, KeyEvent.KEYCODE_BUTTON_R1)
                    addIf(out, b, Sw2Buttons.ZR, KeyEvent.KEYCODE_BUTTON_R2)
                    addIf(out, b, Sw2Buttons.PLUS, KeyEvent.KEYCODE_BUTTON_START)
                    addIf(out, b, Sw2Buttons.RS, KeyEvent.KEYCODE_BUTTON_THUMBL)
                    addIf(out, b, Sw2Buttons.HOME, KeyEvent.KEYCODE_BUTTON_MODE)
                    addIf(out, b, Sw2Buttons.CHAT, KeyEvent.KEYCODE_BUTTON_2)
                    Sw2Frame(
                        out, sy, -sx, 0f, 0f, 0f, 0f,
                        report.accelX, report.accelY, report.accelZ,
                        report.gyroX, report.gyroY, report.gyroZ, true,
                    )
                } else {
                    addIf(out, b, Sw2Buttons.A, KeyEvent.KEYCODE_BUTTON_B)
                    addIf(out, b, Sw2Buttons.B, KeyEvent.KEYCODE_BUTTON_A)
                    addIf(out, b, Sw2Buttons.X, KeyEvent.KEYCODE_BUTTON_X)
                    addIf(out, b, Sw2Buttons.Y, KeyEvent.KEYCODE_BUTTON_Y)
                    addIf(out, b, Sw2Buttons.R, KeyEvent.KEYCODE_BUTTON_R1)
                    addIf(out, b, Sw2Buttons.ZR, KeyEvent.KEYCODE_BUTTON_R2)
                    addIf(out, b, Sw2Buttons.SL_R, KeyEvent.KEYCODE_BUTTON_L1) // 足りない肩を SL・SR で補う
                    addIf(out, b, Sw2Buttons.SR_R, KeyEvent.KEYCODE_BUTTON_L2)
                    addIf(out, b, Sw2Buttons.PLUS, KeyEvent.KEYCODE_BUTTON_START)
                    addIf(out, b, Sw2Buttons.RS, KeyEvent.KEYCODE_BUTTON_THUMBR)
                    addIf(out, b, Sw2Buttons.HOME, KeyEvent.KEYCODE_BUTTON_MODE)
                    addIf(out, b, Sw2Buttons.CHAT, KeyEvent.KEYCODE_BUTTON_2)
                    Sw2Frame(
                        out, 0f, 0f, sx, sy, 0f, 0f,
                        report.accelX, report.accelY, report.accelZ,
                        report.gyroX, report.gyroY, report.gyroZ, true,
                    )
                }
            }
        }
    }
}
