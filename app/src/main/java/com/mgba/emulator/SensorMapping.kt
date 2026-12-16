package com.mgba.emulator

import kotlin.math.abs
import kotlin.math.sqrt

/**
 * センサー値の変換のうち、Android に触らない純粋な計算だけをここに置く
 * （画面の向きへの付け替え・中心合わせの取り込み）。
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
     * SensorManager.remapCoordinateSystem の実際の計算（AOSP 実装は outR = inR · r で、
     * 新しい軸は r の列が決める）に合わせる。回転90 の指定（AXIS_Y, AXIS_MINUS_X）では
     * 新しい X 軸 = 旧 -Y、新しい Y 軸 = 旧 +X になるため、ベクトルの成分は次のとおり:
     *   回転0:   ( x,  y)
     *   回転90:  (-y,  x)
     *   回転180: (-x, -y)
     *   回転270: ( y, -x)
     * 指定の字面（新しい X = 旧 Y）どおりに成分を組み替えると転置になり、90/270 では
     * 両成分の符号が逆になる（縦・180 では一致するため表れない）。
     */
    fun rotateToScreen(x: Float, y: Float, rotation: Int): Pair<Float, Float> = when (rotation) {
        ROTATION_90 -> -y to x
        ROTATION_180 -> -x to -y
        ROTATION_270 -> y to -x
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

    /**
     * 傾きの中心として取り込める／読み込める、画面内成分の大きさの上限（m/s²）。
     * 実機の中心は水平で固定であり、中心合わせの正当な用途はセンサーの個体差
     * （1 m/s² 未満の桁）の吸収だけ。傾いた姿勢そのものを中心にすると、その軸の
     * 片方向の可動域が幾何学的に頭打ちになる（下方向は上限が (g − 中心) になる）。
     * 画面内成分が両方ともこの上限以下＝水平から約18°以内を「水平に近い」とする。
     */
    const val TILT_CENTER_LIMIT = 3.0f

    /** 画面内成分 (x, y) が、傾きの中心として取り込める水平に近い姿勢か */
    fun isLevelForTiltCenter(x: Float, y: Float): Boolean =
        abs(x) <= TILT_CENTER_LIMIT && abs(y) <= TILT_CENTER_LIMIT

    /** 保存済みの傾きの中心を、取り込める範囲へ丸める（読み込み時に使う） */
    fun clampTiltCenter(v: Float): Float = v.coerceIn(-TILT_CENTER_LIMIT, TILT_CENTER_LIMIT)

    /**
     * ジャイロの中心としてあり得る大きさの上限（rad/s）。手動の中心合わせの取り込みは
     * この範囲に丸めて保存するため、読み込みでも同じ上限を当てる。追従機能があった版や
     * 取り込みの上限が緩かった版が保存した大きな値は、そのまま読み込むと定常的な
     * ずれとして効き続けてしまう。
     */
    const val GYRO_CENTER_LIMIT = 0.05f

    /** 保存済みのジャイロの中心を、取り込める範囲へ丸める（読み込み時に使う） */
    fun clampGyroCenter(v: Float): Float = v.coerceIn(-GYRO_CENTER_LIMIT, GYRO_CENTER_LIMIT)

    /**
     * 付け替えに使う表示回転を、実測値から凍結するための判定。
     * 固定した向きから逆算した値は、パネルの取り付け方が前提と違う端末（横向きが自然で
     * パネルが回して取り付けられている端末など）では、ロック後に OS が実際に適用する
     * 表示回転と 180° ずれることがある。そこで逆算値は使わず、センサーイベントのたびに
     * 実測の表示回転を受け取って凍結する。凍結の条件は次の 2 つ:
     *   採用: 「固定した向きと矛盾しない」同じ実測値が、連続で STABLE_OFFERS 回続くこと。
     *         最初の 1 回では採用しない。端末によっては、固定ロックが効く瞬間に画面が
     *         180° 回って反対の横回転に落ち着くことがあり、その反転前に来た実測値は
     *         （対応表の上では）矛盾しない値である。安定を待てば、反転前の値は
     *         途中で途切れて採用に届かない。
     *   やり直し: 採用した後も実測値を渡し続け、凍結値と違う値が連続で
     *         CONTRADICTION_OFFERS 回続いたら、凍結を解いて採用をやり直す。
     *         1 回だけの混入では絶対に解けない。
     * 矛盾する値は、向きの移り変わり途中のものとして候補にしない。
     * 採用待ちの間に矛盾した回数が上限に達したら、凍結は諦める（fellBack）。
     * 凍結していない間（採用前・やり直し中・諦めた後）、呼び出し側は毎回の実測値を
     * 使うため、採用が遅れても軸の正しさには影響しない。
     */
    class RotationFreezer(
        private val lockOrientation: Int,
        private val naturalLandscape: Boolean,
        private val maxInconsistent: Int = MAX_INCONSISTENT,
        private val stableNeeded: Int = STABLE_OFFERS,
        private val contradictionNeeded: Int = CONTRADICTION_OFFERS
    ) {
        /** 凍結した表示回転。未確定の間は -1 */
        var frozen = -1
            private set

        /** 凍結を諦めたかどうか（以後は毎回の実測値を使う） */
        var fellBack = false
            private set
        // 採用待ち: 候補の値と、その値が連続した回数
        private var candidate = -1
        private var candidateStreak = 0
        // 採用待ちの間に来た、固定した向きと矛盾する値の累計（諦めるまでの予算）
        private var inconsistent = 0
        // 凍結後: 凍結値と違う値が連続した回数
        private var contradictionStreak = 0

        /** 実測の表示回転が、固定した向きと矛盾しないか */
        fun isConsistent(measuredRotation: Int): Boolean =
            lockForRotation(measuredRotation, naturalLandscape) == lockOrientation

        /**
         * 実測の表示回転を 1 イベント分渡す。
         * 戻り値: 凍結値が決まっていればその値、未確定（採用待ち・やり直し中・諦めた）なら -1。
         */
        fun offer(measuredRotation: Int): Int {
            if (fellBack) return -1
            if (frozen >= 0) {
                if (measuredRotation == frozen) {
                    contradictionStreak = 0
                    return frozen
                }
                contradictionStreak++
                if (contradictionStreak < contradictionNeeded) return frozen
                // 凍結値と違う値が続いた = 採用した値が実態と違う。凍結を解き、採用をやり直す
                frozen = -1
                contradictionStreak = 0
                candidate = -1
                candidateStreak = 0
                inconsistent = 0
                return -1
            }
            if (isConsistent(measuredRotation)) {
                if (measuredRotation == candidate) {
                    candidateStreak++
                } else {
                    candidate = measuredRotation
                    candidateStreak = 1
                }
                if (candidateStreak >= stableNeeded) {
                    frozen = measuredRotation
                    candidate = -1
                    candidateStreak = 0
                    contradictionStreak = 0
                    return frozen
                }
                return -1
            }
            candidate = -1
            candidateStreak = 0
            inconsistent++
            if (inconsistent >= maxInconsistent) fellBack = true
            return -1
        }

        companion object {
            // SENSOR_DELAY_GAME（約 60 回/秒）で約 2 秒分。向きの移り変わりはその前に終わる
            const val MAX_INCONSISTENT = 120
            // 採用の安定条件: 同じ「矛盾しない」実測値が連続する回数。
            // SENSOR_DELAY_GAME（約 60 回/秒）で約 0.5 秒分。画面の回転・反転が
            // 落ち着くまでの時間は数十〜数百ミリ秒（同レートで最大でも 20 回程度）で、
            // それより十分に長く、遊び始めて 1 秒以内には収まる。採用前は毎回の
            // 実測値を使うため、この待ち時間が軸の誤りを生むことはない
            const val STABLE_OFFERS = 30
            // 凍結のやり直し条件: 凍結値と違う実測値が連続する回数（同じく約 0.5 秒分）。
            // 本物の反転なら違う値が続くため、この回数で必ず解ける。逆に、1 回だけの
            // 混入や散発的なずれでは連続に届かず、凍結は保たれる
            const val CONTRADICTION_OFFERS = 30
        }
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
     * 加速度の窓から「端末が止まっているか」を判定する（中心合わせの取り込み用）。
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
}
