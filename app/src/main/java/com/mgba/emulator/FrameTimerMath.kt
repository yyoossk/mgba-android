package com.mgba.emulator

import kotlin.math.ceil
import kotlin.math.roundToLong

/**
 * フレームタイマーの純粋計算（Android 非依存。ホストテスト対象）。
 *
 * ポケモンの乱数調整で使う「目標フレームまで数える」タイマーの計算だけをここに置く。
 * 時刻そのものは持たない：呼び出し側が単調時計（System.nanoTime）の値を渡し、
 * ここは締切との差だけから残りを計算する。コールバックのたびにカウンタを減らす方式だと
 * 遅延が積み上がってずれるため、必ず「締切 − 現在時刻」で残りを求める。
 */
object FrameTimerMath {

    /** GBA のフレームレート（Hz） */
    const val FPS: Double = 59.7275

    /** 最後の何フレームで予告音を鳴らすか */
    const val PRE_CUE_FRAMES: Long = 10L

    /** 1 フレームの長さ（ナノ秒） */
    fun nanosPerFrame(): Double = 1_000_000_000.0 / FPS

    /** フレーム数 → ミリ秒 */
    fun framesToMs(frames: Double): Double = frames * 1000.0 / FPS

    /** フレーム数 → ミリ秒 */
    fun framesToMs(frames: Long): Double = framesToMs(frames.toDouble())

    /** ミリ秒 → フレーム数（[framesToMs] の逆） */
    fun msToFrames(ms: Double): Double = ms * FPS / 1000.0

    /** フレーム数 → ナノ秒（締切計算用。四捨五入） */
    fun framesToNanos(frames: Long): Long = (frames * nanosPerFrame()).roundToLong()

    /** 開始時刻と実効フレーム数から締切（ナノ秒）を求める */
    fun deadlineNanos(startNanos: Long, effectiveFrames: Long): Long =
        startNanos + framesToNanos(effectiveFrames)

    /** 締切までの残りナノ秒（過ぎていたら 0） */
    fun remainingNanos(deadlineNanos: Long, nowNanos: Long): Long =
        maxOf(0L, deadlineNanos - nowNanos)

    /**
     * 締切までの残りフレーム数。
     * 締切前に 0 と表示しないよう切り上げる（残りが 1 ナノ秒でも 1 フレームと数える）。
     * 締切を過ぎていたら 0。
     */
    fun remainingFrames(deadlineNanos: Long, nowNanos: Long): Long {
        val rem = remainingNanos(deadlineNanos, nowNanos)
        if (rem <= 0L) return 0L
        return ceil(rem / nanosPerFrame()).toLong()
    }

    /** 締切までの残り秒 */
    fun remainingSeconds(deadlineNanos: Long, nowNanos: Long): Double =
        remainingNanos(deadlineNanos, nowNanos) / 1_000_000_000.0

    /** 締切に達したか */
    fun isFinished(deadlineNanos: Long, nowNanos: Long): Boolean = nowNanos >= deadlineNanos

    /**
     * ズレ（オフセット）：実際に当たったフレーム − 目標フレーム。
     * プラスなら遅く当たった（次回はその分だけ早く鳴らす）、マイナスなら早く当たった。
     */
    fun offsetFrames(nominalTargetFrames: Long, actualHitFrames: Long): Long =
        actualHitFrames - nominalTargetFrames

    /** ズレをミリ秒で表したもの */
    fun offsetMs(nominalTargetFrames: Long, actualHitFrames: Long): Double =
        framesToMs(offsetFrames(nominalTargetFrames, actualHitFrames).toDouble())

    /**
     * 補正を適用した実効目標フレーム数。
     * 遅く当たった（補正がプラス）ときは次回のカウントダウンをその分だけ短くする。
     * 0 未満にはしない。
     */
    fun effectiveTargetFrames(nominalTargetFrames: Long, correctionFrames: Long): Long =
        maxOf(0L, nominalTargetFrames - correctionFrames)

    /** 予告音を鳴らす残りフレームか（残り 1〜[PRE_CUE_FRAMES] フレーム） */
    fun isPreCueFrame(remainingFrames: Long): Boolean =
        remainingFrames in 1..PRE_CUE_FRAMES

    /** 段階数：単段なら 1、2 段階（FRLG）なら 2 */
    fun stageCount(twoStage: Boolean): Int = if (twoStage) 2 else 1

    /**
     * 次の段階の番号（0 始まり）。もう次の段階が無ければ null（＝全体の終了）。
     * 2 段階モードでは段階 0 の終了後に必ず段階 1 が続く。
     */
    fun nextStageIndex(currentStage: Int, twoStage: Boolean): Int? {
        val next = currentStage + 1
        return if (next < stageCount(twoStage)) next else null
    }
}
