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

/**
 * 「対戦後の再戦」の提案を出す場面かどうか（Android に依存しない純粋な判定）。
 *
 * 対象は「正常な終わり」だけ：セッションが今まさにつながっている最中に、
 * ユーザー自身が終了（一覧に戻る）を選んだとき。その場で再戦を選べば、
 * コードを入れ直さずに同じ設定で起動し直す（rematchNetplay）。
 * 切れてしまった（異常な）終わりは、自動再接続と RematchTracker の提案が
 * 受け持つので、ここでは扱わない（境界をはっきりさせるため、つながって
 * いないときは絶対に true を返さない）。
 * Wi-Fi Direct・Wi-Fi Aware は接続の準備を通信プレイの画面側で行い、この画面から
 * 同じ設定で起動し直してもつながらないため除く。観戦だけの参加も除く
 * （再戦は対戦する側のもの）。
 */
object RematchOffer {
    fun onCleanExit(method: Int, connected: Boolean, spectator: Boolean): Boolean =
        connected && !spectator &&
            method != NetMethod.WIFI_DIRECT && method != NetMethod.WIFI_AWARE
}
