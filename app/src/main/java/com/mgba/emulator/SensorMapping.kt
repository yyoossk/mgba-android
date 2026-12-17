package com.mgba.emulator

/**
 * センサー値の変換のうち、Android に触らない純粋な計算だけをここに置く。
 * 実機の値の流れ（EmulatorActivity）から切り離して、ハーネスでそのまま確かめられるようにする。
 * 表示回転の値は android.view.Surface と同じ数（ROTATION_0=0 / 90=1 / 180=2 / 270=3）を使う。
 *
 * 傾き・ジャイロの変換は、参考実装の方式をそのまま写した2方式だけを持つ
 * （設定 sensorMethod で切り替える。当アプリ独自の変換・調整は持たない）:
 * - GBA.emu 方式（gbaEmu*）: GBA.emu 本体（emu-ex-plus-alpha の GBA.emu/src/main/Main.cc）と
 *   Imagine フレームワークの付け替え・写像を写したもの。
 * - レトロアーチ方式（retro*）: mGBA libretro コア（src/platform/libretro/libretro.c の
 *   _updateRotation）の固定定数を写したもの。
 * コア側の消費式（GB: src/gb/mbc.c、GBA: src/gba/cart/gpio.c）に合わせて、
 * ここでの戻り値は NativeLib.setTilt / setGyro へ渡す入力そのものにする。
 */
object SensorMapping {
    const val ROTATION_0 = 0
    const val ROTATION_90 = 1
    const val ROTATION_180 = 2
    const val ROTATION_270 = 3

    // 固定する向き（ActivityInfo と同じ数）: LANDSCAPE=0 / PORTRAIT=1 / REVERSE_LANDSCAPE=8 / REVERSE_PORTRAIT=9
    const val LOCK_LANDSCAPE = 0
    const val LOCK_PORTRAIT = 1
    const val LOCK_REVERSE_LANDSCAPE = 8
    const val LOCK_REVERSE_PORTRAIT = 9

    /**
     * GBA.emu 方式の付け替え: 端末座標の傾き (x, y) を、その時点の表示回転に合わせて付け替える。
     * Imagine フレームワークの ApplicationContext::remapSensorValuesForDeviceRotation
     * （imagine/src/base/android/ApplicationContext.cc）の表そのまま。Imagine の Rotation は
     * Surface の回転と数値が一致する（UP=0 / RIGHT=1 / DOWN=2 / LEFT=3）:
     *   回転0:   ( x,  y)
     *   回転90:  (-y,  x)
     *   回転180: ( x, -y)
     *   回転270: ( y,  x)
     * 回転180・270 は Android 標準の remapCoordinateSystem と符号が違うが、参考実装の
     * 表をそのまま採用する（当アプリ側で直さない）。
     * ジャイロの Z は GBA.emu でも付け替えず、そのまま使う（この関数を通さない）。
     */
    fun remapGbaEmu(x: Float, y: Float, rotation: Int): Pair<Float, Float> = when (rotation) {
        ROTATION_90 -> -y to x
        ROTATION_180 -> x to -y
        ROTATION_270 -> y to x
        else -> x to y
    }

    /**
     * GBA.emu 方式の傾き写像。付け替え済みの加速度（m/s²）から、コアへ渡す入力を作る。
     * GBA.emu 本体（GBA.emu/src/main/Main.cc の setSensorActive）は、加速度を
     * 実機の ADC 値へ線形に写す（X: -9.807〜+9.807 → 1897〜2197、Y: 同じ範囲で逆向き。
     * 中心 2047、±1g で ±150 カウント）。その ADC 値を当コア（mGBA）の消費式に合わせて
     * 入力へ逆算する:
     *   GBA（gpio.c）: ゲームの値 = 0x3A0 - (入力 >> 22)
     *   GB（mbc.c）:   ゲームの値 = 0x81D0 - (入力 >> 21)
     * 中心は当コア側の値（GBA 0x3A0）を使うため、写し取るのは中心からの振れ
     * （ADC 値 − 2047）と尺度・飽和だけにする。GB は GBA.emu に対応物が無いため、
     * MBC7 の確立済みの尺度（112 カウント/g、DoubleCherryGB コアと従来の較正で一致）を使い、
     * 飽和は mGBA フロントエンドのフルスケール（入力 0xE0 << 21 = ±224 カウント）とする。
     * 範囲の外は端の値で飽和させる（GBA.emu の写像範囲と同じ考え方）。
     */
    fun gbaEmuTiltInput(rx: Float, ry: Float, gba: Boolean): Pair<Int, Int> {
        return if (gba) {
            // GBA.emu の remap(val, -9.807, 9.807, 1897, 2197) と同じ式（float の切り捨てまで含む）
            val adcX = (1897f + (rx + 9.807f) * 300f / 19.614f).coerceIn(1897f, 2197f).toInt()
            val adcY = (2197f - (ry + 9.807f) * 300f / 19.614f).coerceIn(1897f, 2197f).toInt()
            (-(adcX - 2047) shl 22) to (-(adcY - 2047) shl 22)
        } else {
            val cx = (112f * rx / 9.807f).toInt().coerceIn(-224, 224)
            val cy = (-112f * ry / 9.807f).toInt().coerceIn(-224, 224)
            (-cx shl 21) to (-cy shl 21)
        }
    }

    /**
     * GBA.emu 方式のジャイロ写像。Z 軸の角速度（rad/s）から、コアへ渡す入力を作る。
     * GBA.emu 本体は sensorZ = remap(val, -20, 20, 1800, -1800)、つまり
     * −90 カウント/(rad/s) で ±1800（±20 rad/s）まで。当コアの消費式
     * （gpio.c: ゲームの値 = (入力 >> 21) + 0x700）に合わせて逆算する。
     * 中心 0x700 は当コア側の値を使うため、写し取るのは振れだけにする。
     * ただし入力は int32 で、>> 21 で取り出せる振れは −1024〜+1023 カウントまでしか
     * 表せない（±1800 をそのまま << 21 すると桁あふれして符号が反転する）。
     * そのため飽和は表せる端（約 ±11.4 rad/s）で止める。これは従来の ±2.1e9 の
     * 制限（≒ ±1001 カウント）でも事実上同じ天井だった。
     */
    fun gbaEmuGyroInput(gz: Float): Int {
        val sz = (-90f * gz).coerceIn(-1024f, 1023f).toInt()
        return sz shl 21
    }

    /**
     * レトロアーチ方式の傾き。mGBA libretro コアの _updateRotation そのまま:
     * 付け替えはせず、端末座標の加速度（g 単位）を固定定数で換算する。
     *   tiltX = ACCEL_X × −2e8、tiltY = ACCEL_Y × +2e8
     * クランプは無い（libretro.c に無い）。float の切り捨てまで含めて同じにする。
     * 引数は Android の生値（m/s²）で受け、g への換算（÷9.80665）だけを行う。
     */
    fun retroTiltInput(ax: Float, ay: Float): Pair<Int, Int> {
        val gx = ax / 9.80665f
        val gy = ay / 9.80665f
        return (gx * -2e8f).toInt() to (gy * 2e8f).toInt()
    }

    /**
     * レトロアーチ方式のジャイロ。_updateRotation そのまま:
     *   gyroZ = GYRO_Z × −5.5e8（rad/s のまま、クランプなし）
     */
    fun retroGyroInput(gz: Float): Int = (gz * -5.5e8f).toInt()

    /** 端末の自然な向きが横かどうか（今の表示回転と画面の縦横から逆算する） */
    fun isNaturalLandscape(rotation: Int, landscapeNow: Boolean): Boolean = when (rotation) {
        ROTATION_0, ROTATION_180 -> landscapeNow
        else -> !landscapeNow
    }

    /**
     * 固定した画面の向きから、そのときの表示回転を逆算する。
     * EmulatorActivity.currentFixedOrientation の対応表（回転→固定）と対になる（固定→回転）:
     *   自然な向きが縦の端末: 縦=0 / 横=90 / 逆縦=180 / 逆横=270
     *   自然な向きが横の端末: 横=0 / 縦=90 / 逆横=180 / 逆縦=270
     */
    fun rotationForLock(lockOrientation: Int, naturalLandscape: Boolean): Int = when (lockOrientation) {
        LOCK_LANDSCAPE -> if (naturalLandscape) ROTATION_0 else ROTATION_90
        LOCK_PORTRAIT -> if (naturalLandscape) ROTATION_90 else ROTATION_0
        LOCK_REVERSE_LANDSCAPE -> if (naturalLandscape) ROTATION_180 else ROTATION_270
        LOCK_REVERSE_PORTRAIT -> if (naturalLandscape) ROTATION_270 else ROTATION_180
        else -> ROTATION_0
    }

    /**
     * 表示回転から、それを生む「固定した向き」を求める（EmulatorActivity.currentFixedOrientation の
     * 対応表そのもの。rotationForLock の逆写像）:
     *   自然な向きが縦の端末: 回転0=縦 / 90=横 / 180=逆縦 / 270=逆横
     *   自然な向きが横の端末: 回転0=横 / 90=縦 / 180=逆横 / 270=逆縦
     */
    fun lockForRotation(rotation: Int, naturalLandscape: Boolean): Int = if (naturalLandscape) when (rotation) {
        ROTATION_90 -> LOCK_PORTRAIT
        ROTATION_180 -> LOCK_REVERSE_LANDSCAPE
        ROTATION_270 -> LOCK_REVERSE_PORTRAIT
        else -> LOCK_LANDSCAPE
    } else when (rotation) {
        ROTATION_90 -> LOCK_LANDSCAPE
        ROTATION_180 -> LOCK_REVERSE_PORTRAIT
        ROTATION_270 -> LOCK_REVERSE_LANDSCAPE
        else -> LOCK_PORTRAIT
    }
}
