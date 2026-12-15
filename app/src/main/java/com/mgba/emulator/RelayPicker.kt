package com.mgba.emulator

import java.net.InetSocketAddress
import java.net.Socket
import kotlin.concurrent.thread

/**
 * 中継サーバーの自動選択。
 *   中継サーバーのアドレス欄に「a.example.com, b.example.com:7841, [2001:db8::1]:7840」のように
 *   いくつか並べると、全部へ同時につないでみて、いちばん早く返事があったものを使う。
 *   （中継サーバーは同じポートで TCP と UDP を受けるので、穴あけのときも TCP の速さで比べる）
 */
object RelayPicker {
    data class Candidate(val host: String, val port: Int)
    data class Result(val candidate: Candidate, val ms: Long?)

    /** アドレス欄の文字を分ける（ポートを書いていないものは defPort） */
    fun candidates(text: String, defPort: Int): List<Candidate> =
        text.split(',', ';', ' ', '\n', '、').map { it.trim() }.filter { it.isNotEmpty() }.mapNotNull { parse(it, defPort) }.distinct()

    fun parse(s: String, defPort: Int): Candidate? {
        // [IPv6]:ポート
        if (s.startsWith("[")) {
            val end = s.indexOf(']')
            if (end < 0) return null
            val h = s.substring(1, end)
            val rest = s.substring(end + 1)
            val p = if (rest.startsWith(":")) rest.substring(1).toIntOrNull() else defPort
            return if (h.isNotEmpty() && p != null && p in 1..65535) Candidate(h, p) else null
        }
        // コロンが 2 つ以上：ポートなしの IPv6
        if (s.count { it == ':' } >= 2) return Candidate(s, defPort)
        val i = s.lastIndexOf(':')
        if (i < 0) return Candidate(s, defPort)
        val p = s.substring(i + 1).toIntOrNull() ?: return null
        val h = s.substring(0, i)
        return if (h.isNotEmpty() && p in 1..65535) Candidate(h, p) else null
    }

    /**
     * アドレス欄の候補に、履歴（RecentRooms）にある中継サーバーを足す。
     * この端末が知っている中継サーバーは、設定欄に書かれたものと、前に使った
     * 部屋の履歴だけ（公開サーバーの一覧のようなものは無い・作らない）。
     * 重複は欄の候補を先に残す形で除く。
     */
    fun withHistory(field: List<Candidate>, history: List<Candidate>): List<Candidate> =
        (field + history).distinct()

    /** つながるまでの時間（ミリ秒）。つながらなければ null */
    fun measure(c: Candidate, timeoutMs: Int = 2000): Long? = runCatching {
        Socket().use { s ->
            val addr = InetSocketAddress(c.host, c.port) // 名前の解決は先にすませる（つながる速さだけを比べる）
            val t = System.nanoTime()
            s.connect(addr, timeoutMs)
            (System.nanoTime() - t) / 1_000_000
        }
    }.getOrNull()

    /** 速い順に並べる（つながらなかったものは最後） */
    fun rank(results: List<Result>): List<Result> =
        results.sortedWith(compareBy<Result> { it.ms == null }.thenBy { it.ms ?: Long.MAX_VALUE })

    /** 全部を同時に測って、結果を done に渡す（別のスレッドから呼ばれる） */
    fun pick(list: List<Candidate>, done: (List<Result>) -> Unit) {
        thread(isDaemon = true, name = "relay-pick") {
            val results = arrayOfNulls<Result>(list.size)
            val threads = list.mapIndexed { i, c -> thread(isDaemon = true) { results[i] = Result(c, measure(c)) } }
            threads.forEach { it.join(2500) }
            done(rank(results.mapIndexed { i, r -> r ?: Result(list[i], null) }))
        }
    }
}
