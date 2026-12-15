package com.mgba.emulator

/**
 * 通信プレイの自動再接続の進行（Android に依存しない純粋な状態機械。RematchTracker と同じ形）。
 *
 * 役割分担：
 *   - 「つながっていたセッションが切れた」ことの検出は RematchTracker（EmulatorActivity 側）。
 *   - このクラスは、切れたあとの進み方だけを決める。何回まで・どれだけ待って・
 *     1 回の試行にどれだけ時間をかけるかを持ち、画面側はイベントを渡して
 *     返ってきた Action のとおりに動く（カウントダウン表示・起動し直し・あきらめ）。
 *   - 起動し直した画面では resumeAttempt で試行を引き継ぎ、つながるか制限時間が
 *     来るまで onPoll で見張る。
 *
 * 時刻は全て呼び出し側が渡す（ミリ秒。SystemClock.uptimeMillis のような単調時計）。
 * 試行は最大 MAX_ATTEMPTS 回まで。全部失敗したら GIVE_UP を 1 回だけ返し、
 * あとは呼び出し側の今までの振る舞い（「もう一度」の提案）に任せる。
 */
class ReconnectMachine(
    val maxAttempts: Int = MAX_ATTEMPTS,
    val windowMs: Long = ATTEMPT_WINDOW_MS,
) {
    enum class State { IDLE, BACKOFF, ATTEMPTING, CONNECTED, EXHAUSTED, CANCELLED }

    enum class Action { NONE, START_ATTEMPT, GIVE_UP, SUCCEEDED }

    var state: State = State.IDLE
        private set

    /** 今まさに試している／次に試す回数（1 始まり）。IDLE のときは 0 */
    var attempt: Int = 0
        private set

    private var deadlineMs = 0L

    /** 次の試行までの待ち時間（回数が進むほど長くなる。短いバックオフ） */
    fun backoffMs(): Long = when (attempt) {
        1 -> 2_000L
        2 -> 5_000L
        3 -> 10_000L
        else -> 20_000L
    }

    /** 切れた（つながっていたセッションが終わった）。IDLE からのみ始まる。始まったら true */
    fun onDrop(): Boolean {
        if (state != State.IDLE) return false
        attempt = 1
        state = State.BACKOFF
        return true
    }

    /**
     * 起動し直した画面で試行を引き継ぐ（この画面が n 回目の試行そのもの）。
     * 範囲外の n は受け付けない（壊れた引き継ぎで勝手に始めない）。
     */
    fun resumeAttempt(n: Int, nowMs: Long): Boolean {
        if (n !in 1..maxAttempts) return false
        attempt = n
        deadlineMs = nowMs + windowMs
        state = State.ATTEMPTING
        return true
    }

    /** カウントダウンが終わった。起動し直してよければ START_ATTEMPT を返す */
    fun onBackoffElapsed(nowMs: Long): Action {
        if (state != State.BACKOFF) return Action.NONE
        deadlineMs = nowMs + windowMs
        state = State.ATTEMPTING
        return Action.START_ATTEMPT
    }

    /**
     * 試行中の観測（EmulatorActivity.updateNetLabel のたびに呼ばれる）。
     * つながれば SUCCEEDED。制限時間を過ぎたら、次の試行の BACKOFF へ移って NONE、
     * 最後の試行なら GIVE_UP を返す。
     */
    fun onPoll(connected: Boolean, nowMs: Long): Action {
        if (state != State.ATTEMPTING) return Action.NONE
        if (connected) {
            state = State.CONNECTED
            return Action.SUCCEEDED
        }
        if (nowMs >= deadlineMs) {
            if (attempt >= maxAttempts) {
                state = State.EXHAUSTED
                return Action.GIVE_UP
            }
            attempt++
            state = State.BACKOFF
        }
        return Action.NONE
    }

    /** ユーザーがやめた。止まれば GIVE_UP（呼び出し側は今までの提案へ戻る） */
    fun onCancel(): Action {
        if (state == State.BACKOFF || state == State.ATTEMPTING) {
            state = State.CANCELLED
            return Action.GIVE_UP
        }
        return Action.NONE
    }

    companion object {
        const val MAX_ATTEMPTS = 4
        const val ATTEMPT_WINDOW_MS = 30_000L
    }
}
