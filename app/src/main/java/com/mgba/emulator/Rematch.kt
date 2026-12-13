package com.mgba.emulator

/**
 * 通信プレイの「もう一度」を出すかどうかの判定（Android に依存しない純粋な状態機械）。
 *
 * 通信の状態は EmulatorActivity.updateNetLabel が定期的に読んでいるので、そこから
 * 「今つながっているか」だけを feed で渡す。つながった実績のないセッション
 * （入るのに失敗した・ずっと相手待ち）では絶対に true を返さない。
 * つながったあと切れたときも、読み取りの瞬間的な揺れで誤って出さないよう、
 * 切れた状態が debouncePolls 回続いて初めて true を返す。
 * true は 1 セッションにつき 1 回だけ。再びつながれば（新しいセッションが始まれば）
 * 備え直し、次の終了でまた 1 回だけ true を返す。
 */
class RematchTracker(private val debouncePolls: Int = 3) {
    private var armed = false   // このセッションで一度でもつながった
    private var downPolls = 0   // 切れた状態が続いた回数
    private var latched = false // このセッション分はもう出した

    /** 状態の観測を 1 回分進める。「もう一度」を出すべき瞬間に一度だけ true を返す */
    fun feed(connected: Boolean): Boolean {
        if (connected) {
            armed = true
            latched = false // 新しいセッションが始まった：次の終了に備え直す
            downPolls = 0
            return false
        }
        if (!armed || latched) {
            downPolls = 0
            return false
        }
        downPolls++
        if (downPolls >= debouncePolls) {
            latched = true
            downPolls = 0
            return true
        }
        return false
    }
}
