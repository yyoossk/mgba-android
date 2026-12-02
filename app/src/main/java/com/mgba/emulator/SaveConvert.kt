package com.mgba.emulator

/**
 * ほかのエミュレーター・機器のセーブを、mGBA の形（そのままの電池セーブ）にそろえる。
 *   ・DeSmuME（.dsv）：末尾の 122 バイトを取り除く
 *   ・NO$GBA：先頭の見出しを取り除き、縮めてあれば元に戻す
 *   ・Gambatte など（GB の時計つき）：時計の書き方を mGBA・VBA・BGB の形（48 バイト）に直す
 *   ・GameShark・アクションリプレイ（.sps・.xps・.gsv）：見分けるだけ（中身はゲームの ROM と合わせて mGBA が読む）
 *   ・半端な大きさ：よくある大きさに切りそろえる（GB の時計の 44・48 バイトは残す）
 */
object SaveConvert {
    enum class Kind { RAW, DESMUME, NOCASH, GB_RTC_GAMBATTE, GB_RTC_KEPT, TRIMMED, SHARKPORT, GSV }

    data class Result(val data: ByteArray, val kind: Kind)

    private val SIZES = intArrayOf(512, 8192, 32768, 65536, 131072)
    private val GB_SRAM = intArrayOf(512, 2048, 8192, 32768, 65536, 131072)

    fun isSharkPort(d: ByteArray): Boolean =
        d.size > 0x20 && le32(d, 0) == 0x0D && String(d, 4, 13, Charsets.ISO_8859_1) == "SharkPortSave"

    fun isGsv(d: ByteArray): Boolean = d.size > 0x20 && String(d, 0, 8, Charsets.ISO_8859_1) == "ADVSAVEG"

    fun isNocash(d: ByteArray): Boolean =
        d.size > 0x50 && String(d, 0, 31, Charsets.ISO_8859_1) == "NocashGbaBackupMediaSavDataFile"

    /** nowSec：今の時刻（秒）。GB の時計を直すときに使う */
    fun convert(name: String, input: ByteArray, isGb: Boolean, nowSec: Long = System.currentTimeMillis() / 1000): Result {
        var data = input
        val lower = name.lowercase()
        if (isSharkPort(data) || lower.endsWith(".sps") || lower.endsWith(".xps")) return Result(data, Kind.SHARKPORT)
        if (isGsv(data) || lower.endsWith(".gsv")) return Result(data, Kind.GSV)
        if (lower.endsWith(".dsv") && data.size > 122) {
            val footer = String(data, data.size - 122, 122, Charsets.ISO_8859_1)
            if (footer.contains("|-DESMUME SAVE-|")) return Result(trim(data.copyOf(data.size - 122), isGb), Kind.DESMUME)
        }
        if (isNocash(data)) {
            nocash(data)?.let { return Result(it, Kind.NOCASH) }
        }
        if (isGb) {
            // GB の時計：SRAM の後ろに 44・48 バイト（mGBA・VBA・BGB の形）ならそのまま、8 バイト（Gambatte）なら直す
            val base = GB_SRAM.firstOrNull { data.size - it in setOf(0, 44, 48, 8) && data.size >= it }
            if (base != null) {
                when (data.size - base) {
                    44, 48 -> return Result(data, Kind.GB_RTC_KEPT)
                    8 -> return Result(data.copyOf(base) + gambatteToVba(le64(data, base), nowSec), Kind.GB_RTC_GAMBATTE)
                }
            }
        }
        val t = trim(data, isGb)
        return Result(t, if (t.size != data.size) Kind.TRIMMED else Kind.RAW)
    }

    /** 一部のエミュレーターが付ける余分な末尾を、よくある大きさに切りそろえる */
    private fun trim(data: ByteArray, isGb: Boolean): ByteArray {
        if (data.size in SIZES) return data
        if (isGb && GB_SRAM.any { data.size - it == 44 || data.size - it == 48 }) return data
        val s = SIZES.firstOrNull { data.size in (it + 1)..(it + 64) } ?: return data
        return data.copyOf(s)
    }

    /**
     * NO$GBA の形を戻す。
     *   0x00 "NocashGbaBackupMediaSavDataFile"、0x40 "SRAM"、0x44 縮め方（0 = そのまま、1 = 縮めてある）
     *   そのまま：0x48 大きさ、0x4C から中身
     *   縮めてある：0x4C 大きさ、0x50 から [n（1〜7F）＋ n バイト] / [80h ＋ 長さ 2 ＋ 値] / [81h〜FFh ＋ 値（n−80h 回）] / [00h = 終わり]
     */
    fun nocash(d: ByteArray): ByteArray? {
        if (!isNocash(d) || String(d, 0x40, 4, Charsets.ISO_8859_1) != "SRAM") return null
        return when (le32(d, 0x44)) {
            0 -> {
                val size = le32(d, 0x48)
                if (size <= 0 || 0x4C + size > d.size) null else d.copyOfRange(0x4C, 0x4C + size)
            }
            1 -> {
                val size = le32(d, 0x4C)
                if (size <= 0 || size > 0x40000) return null
                val out = ByteArray(size)
                var src = 0x50
                var dst = 0
                while (src < d.size && dst < size) {
                    val cc = d[src].toInt() and 0xFF
                    when {
                        cc == 0 -> break
                        cc == 0x80 -> {
                            if (src + 3 >= d.size) return null
                            val len = (d[src + 1].toInt() and 0xFF) or ((d[src + 2].toInt() and 0xFF) shl 8)
                            val v = d[src + 3]
                            for (i in 0 until len) if (dst < size) out[dst++] = v
                            src += 4
                        }
                        cc > 0x80 -> {
                            if (src + 1 >= d.size) return null
                            val v = d[src + 1]
                            for (i in 0 until cc - 0x80) if (dst < size) out[dst++] = v
                            src += 2
                        }
                        else -> {
                            if (src + 1 + cc > d.size) return null
                            for (i in 0 until cc) if (dst < size) out[dst++] = d[src + 1 + i]
                            src += 1 + cc
                        }
                    }
                }
                if (dst != size) null else out
            }
            else -> null
        }
    }

    /**
     * Gambatte の時計（「時計が 0 だった時刻」8 バイト）を、VBA・BGB・mGBA の 48 バイトの形にする。
     *   [秒][分][時][日（下 8 ビット）][日（上 1 ビット）・止まっている・繰り上がり] を 4 バイトずつ 2 組（今・ラッチ）＋保存した時刻 8 バイト
     */
    fun gambatteToVba(baseTime: Long, nowSec: Long): ByteArray {
        var e = nowSec - baseTime
        if (e < 0) e = 0
        val sec = (e % 60).toInt()
        val min = (e / 60 % 60).toInt()
        val hour = (e / 3600 % 24).toInt()
        var days = e / 86400
        var carry = 0
        if (days > 511) {
            days %= 512
            carry = 0x80
        }
        val dh = ((days shr 8).toInt() and 1) or carry
        val regs = intArrayOf(sec, min, hour, (days and 0xFF).toInt(), dh)
        val out = ByteArray(48)
        for (i in 0 until 5) {
            putLe32(out, i * 4, regs[i])
            putLe32(out, 20 + i * 4, regs[i])
        }
        putLe64(out, 40, nowSec)
        return out
    }

    private fun le32(d: ByteArray, o: Int): Int =
        (d[o].toInt() and 0xFF) or ((d[o + 1].toInt() and 0xFF) shl 8) or ((d[o + 2].toInt() and 0xFF) shl 16) or ((d[o + 3].toInt() and 0xFF) shl 24)

    private fun le64(d: ByteArray, o: Int): Long {
        var v = 0L
        for (i in 7 downTo 0) v = (v shl 8) or (d[o + i].toLong() and 0xFF)
        return v
    }

    private fun putLe32(d: ByteArray, o: Int, v: Int) {
        for (i in 0 until 4) d[o + i] = (v shr (8 * i)).toByte()
    }

    private fun putLe64(d: ByteArray, o: Int, v: Long) {
        for (i in 0 until 8) d[o + i] = (v shr (8 * i)).toByte()
    }

    // ---------- 電池セーブが壊れていないか ----------

    /** 中身が全部同じ値（0x00 や 0xFF だけ）か、大きさが 0 */
    fun looksEmpty(d: ByteArray): Boolean = d.isEmpty() || d.all { it == d[0] }
}
