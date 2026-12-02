package com.mgba.emulator

/**
 * GB メモリカートリッジ（ニンテンドウパワーで書き換えたもの）のまとめ ROM から、中のゲームを探す。
 *   まとめ ROM は、先頭にメニュー、そのあと 128KB ごとの区切りにゲームが並んでいる。
 *   本物のメニューの切り替え（専用の回路）は動かさず、選んだゲームだけを取り出して、ふつうのカートリッジとして動かす。
 */
object GbMemory {
    data class Game(val offset: Int, val size: Int, val title: String)

    private val LOGO = intArrayOf(0xCE, 0xED, 0x66, 0x66, 0xCC, 0x0D, 0x00, 0x0B, 0x03, 0x73, 0x00, 0x83, 0x00, 0x0C, 0x00, 0x0D)

    private fun hasHeader(d: ByteArray, o: Int): Boolean {
        if (o + 0x150 > d.size) return false
        for (i in LOGO.indices) if ((d[o + 0x104 + i].toInt() and 0xFF) != LOGO[i]) return false
        // 見出しのチェックサム（0x134〜0x14C）
        var x = 0
        for (i in 0x134..0x14C) x = (x - (d[o + i].toInt() and 0xFF) - 1) and 0xFF
        return x == (d[o + 0x14D].toInt() and 0xFF)
    }

    private fun title(d: ByteArray, o: Int): String {
        val sb = StringBuilder()
        for (i in 0x134 until 0x144) {
            val c = d[o + i].toInt() and 0xFF
            if (c == 0 || c >= 0x80) break
            sb.append(c.toChar())
        }
        return sb.toString().trim().ifEmpty { "GAME" }
    }

    /** 中のゲーム（メニューの後ろにあるもの）。2 本以上なければ空（ふつうの ROM） */
    fun find(d: ByteArray): List<Game> {
        if (d.size < 0x40000 || !hasHeader(d, 0)) return emptyList()
        val out = ArrayList<Game>()
        var o = 0x20000
        while (o < d.size) {
            if (hasHeader(d, o)) {
                val code = d[o + 0x148].toInt() and 0xFF
                val size = if (code <= 8) 0x8000 shl code else 0
                if (size > 0 && o + size <= d.size) {
                    out += Game(o, size, title(d, o))
                    o += maxOf(size, 0x20000)
                    continue
                }
            }
            o += 0x20000
        }
        return if (out.size >= 1 && d.size >= 0x80000) out else emptyList()
    }

    fun extract(d: ByteArray, g: Game): ByteArray = d.copyOfRange(g.offset, g.offset + g.size)
}
