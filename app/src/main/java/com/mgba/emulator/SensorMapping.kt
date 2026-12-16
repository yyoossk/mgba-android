package com.mgba.emulator

import kotlin.math.abs
import kotlin.math.sqrt

/**
 * センサー値の変換のうち、Android に触らない純粋な計算だけをここに置く
 * （画面の向きへの付け替え・中心合わせの取り込み・ジャイロのゼロ点追従）。
 * 実機の値の流れ（EmulatorActivity）から切り離して、ハーネスでそのまま確かめられるようにする。
 * 表示回転の値は android.view.Surface と同じ数（ROTATION_0=0 / 90=1 / 180=2 / 270=3）を使う。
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
     * 端末座標の傾き (x, y) を画面座標へ付け替える。
     * SensorManager.remapCoordinateSystem の軸対応（公式ドキュメント）と一致させる:
     *   回転0:   ( x,  y)     （新しい X = 旧 X、新しい Y = 旧 Y）
     *   回転90:  ( y, -x)     （新しい X = 旧 Y、新しい Y = 旧 -X）
     *   回転180: (-x, -y)
     *   回転270: (-y,  x)     （新しい X = 旧 -Y、新しい Y = 旧 X）
     */
    fun rotateToScreen(x: Float, y: Float, rotation: Int): Pair<Float, Float> = when (rotation) {
        ROTATION_90 -> y to -x
        ROTATION_180 -> -x to -y
        ROTATION_270 -> -y to x
        else -> x to y
    }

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
     * 直近のサンプルをためる窓。平均と「平均からの最大のずれ」を出し、
     * 止まっているときだけ中心合わせを取り込むための判定に使う。
     */
    class StillWindow(private val dims: Int, private val capacity: Int = 30) {
        private val buf = Array(dims) { FloatArray(capacity) }
        private var head = 0
        var count = 0
            private set

        fun offer(values: FloatArray) {
            for (d in 0 until dims) buf[d][head] = values[d]
            head = (head + 1) % capacity
            if (count < capacity) count++
        }

        fun clear() {
            head = 0
            count = 0
        }

        fun mean(dim: Int): Float {
            if (count == 0) return 0f
            var s = 0f
            for (i in 0 until count) s += buf[dim][i]
            return s / count
        }

        /** 平均からの最大のずれ（全次元・全サンプル） */
        fun maxDeviation(): Float {
            if (count == 0) return Float.MAX_VALUE
            var m = 0f
            for (d in 0 until dims) {
                val mu = mean(d)
                for (i in 0 until count) {
                    val dev = abs(buf[d][i] - mu)
                    if (dev > m) m = dev
                }
            }
            return m
        }

        /** 窓が十分にたまっていて、ばらつきが上限以下（＝その間ずっと止まっていた）か */
        fun isStill(minSamples: Int, maxDeviation: Float): Boolean =
            count >= minSamples && maxDeviation() <= maxDeviation
    }

    /**
     * 加速度の窓から「端末が止まっているか」を判定する（ジャイロのゼロ点追従用）。
     * 止まっている間は、重力の大きさがほぼ 1g で、各軸のばらつきも小さい。
     * ひねる・傾ける動きでは重力の向きが端末の中で回るため、ばらつきが大きくなって外れる。
     */
    class StillDetector {
        private val window = StillWindow(3, 24)

        fun offer(ax: Float, ay: Float, az: Float) {
            window.offer(floatArrayOf(ax, ay, az))
        }

        fun clear() = window.clear()

        fun isStill(): Boolean {
            if (!window.isStill(24, 0.30f)) return false
            val mx = window.mean(0)
            val my = window.mean(1)
            val mz = window.mean(2)
            val mag = sqrt(mx * mx + my * my + mz * mz)
            return abs(mag - G) <= 0.6f
        }

        companion object {
            const val G = 9.80665f
        }
    }

    /**
     * ジャイロのゼロ点（静止時にも出てしまう値のずれ）を追う。
     * セッションの初めの静止で掴み、その後も静止が続いたときだけ、1 回に少しずつ寄せ直す。
     * 動いている間は決して動かさないので、遊んでいる最中に中心が歩くことはない。
     * センサーを止めて入れ直したあとに端末側のゼロ点が歩いても、次の静止で寄せ直される。
     * 手動の中心合わせがある場合はそちらが優先で、これは使われない（呼び出し側で切り替える）。
     */
    class GyroZeroTracker {
        var bias = 0f
            private set
        var locked = false
            private set
        private val run = FloatArray(RUN_SAMPLES)
        private var runCount = 0

        fun reset() {
            bias = 0f
            locked = false
            runCount = 0
        }

        /** 静止している間だけ呼ぶ。静止のサンプルが RUN_SAMPLES たまると、1 回だけゼロ点を更新する */
        fun offerWhileStill(rate: Float) {
            run[runCount++] = rate
            if (runCount >= RUN_SAMPLES) {
                var s = 0f
                for (v in run) s += v
                val m = s / RUN_SAMPLES
                if (!locked) {
                    bias = m
                    locked = true
                } else {
                    bias += (m - bias).coerceIn(-MAX_STEP, MAX_STEP)
                }
                runCount = 0
            }
        }

        /** 動き出したら、静止の数え直しをやめる（途中のサンプルはゼロ点に入れない） */
        fun offerWhileMoving() {
            runCount = 0
        }

        companion object {
            const val RUN_SAMPLES = 45
            const val MAX_STEP = 0.01f // 1 回の追従で動かす上限（rad/s）。静止が続く間に少しずつ寄せる
        }
    }
}
