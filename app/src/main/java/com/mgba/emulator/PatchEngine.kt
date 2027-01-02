package com.mgba.emulator

import java.io.File

/**
 * パッチを当てる（アプリの中で処理する）。
 *   IPS / UPS / BPS / APS（GBA）/ PPF（1〜3）/ RUP（NINJA 2.0）/ xdelta（VCDIFF・二次圧縮なし）
 *   ヘッダーのチェックサム直しもここで行う。
 */
object PatchEngine {
    class PatchException(message: String) : Exception(message)

    /** パッチに書いてある大きさをそのまま信じないための上限（GB・GBA の ROM は最大でも 32MB 程度。壊れた・細工したパッチで何 GB も確保して落ちるのを防ぐ） */
    private const val MAX_SIZE = 128 * 1024 * 1024

    private fun checkSize(n: Long, what: String) {
        if (n < 0 || n > MAX_SIZE) throw PatchException("$what の大きさがおかしいです（$n）")
    }

    val EXTS = listOf("ips", "ups", "bps", "aps", "ppf", "rup", "xdelta", "vcdiff", "xdelta3", "delta")

    /** mGBA 本体が当てられる形式（それ以外はアプリで当てる） */
    val NATIVE_EXTS = setOf("ips", "ups", "bps")

    fun apply(rom: ByteArray, patch: ByteArray, nameHint: String = ""): ByteArray {
        fun magic(s: String) = patch.size >= s.length && s.indices.all { patch[it] == s[it].code.toByte() }
        return when {
            magic("PATCH") -> ips(rom, patch)
            magic("UPS1") -> ups(rom, patch)
            magic("BPS1") -> bps(rom, patch)
            magic("APS1") -> apsGba(rom, patch)
            magic("PPF") -> ppf(rom, patch)
            magic("NINJA2") -> rup(rom, patch)
            patch.size >= 4 && (patch[0].toInt() and 0xFF) == 0xD6 && (patch[1].toInt() and 0xFF) == 0xC3 && (patch[2].toInt() and 0xFF) == 0xC4 -> vcdiff(rom, patch)
            else -> throw PatchException("対応していない形式です: $nameHint")
        }
    }

    /** ROM にパッチを順番に当てて out に書き出す */
    fun applyAll(romFile: File, patches: List<File>, out: File, fixChecksum: Boolean, onPatchDone: ((done: Int, total: Int) -> Unit)? = null) {
        var data = romFile.readBytes()
        for ((idx, p) in patches.withIndex()) {
            // 読み込む前に大きさを確認する（フォルダに直接置かれたパッチには取り込み時の
            // 上限が効かないため）。上限を超えるものは落とさず読み飛ばす（起動のたびの処理）
            if (p.length() > MAX_SIZE) { onPatchDone?.invoke(idx + 1, patches.size); continue }
            val bytes = p.readBytes()
            checkSource(data, bytes).fixedRom?.let { data = it } // 大きさを直せば合う ROM
            data = apply(data, bytes, p.name)
            onPatchDone?.invoke(idx + 1, patches.size)
        }
        if (fixChecksum) fixHeaderChecksum(data)
        out.writeBytes(data)
    }

    // ---------------- IPS ----------------
    private fun ips(rom: ByteArray, p: ByteArray): ByteArray {
        var out = rom.copyOf()
        var i = 5
        fun ensure(n: Int) {
            if (n > out.size) out = out.copyOf(n)
        }
        while (i + 3 <= p.size) {
            if (p[i] == 'E'.code.toByte() && p[i + 1] == 'O'.code.toByte() && p[i + 2] == 'F'.code.toByte()) {
                i += 3
                if (i + 3 <= p.size) {
                    val trunc = u8(p, i) shl 16 or (u8(p, i + 1) shl 8) or u8(p, i + 2)
                    if (trunc < out.size) out = out.copyOf(trunc)
                }
                return out
            }
            // 記録の見出し（場所 3 バイト＋大きさ 2 バイト）がそろっていないものは、そこで終わりにする（前は範囲外を読んで落ちた）
            if (i + 5 > p.size) break
            val off = u8(p, i) shl 16 or (u8(p, i + 1) shl 8) or u8(p, i + 2)
            val size = u8(p, i + 3) shl 8 or u8(p, i + 4)
            i += 5
            if (size == 0) {
                if (i + 3 > p.size) break
                val run = u8(p, i) shl 8 or u8(p, i + 1)
                val v = p[i + 2]
                i += 3
                ensure(off + run)
                out.fill(v, off, off + run)
            } else {
                if (i + size > p.size) break
                ensure(off + size)
                System.arraycopy(p, i, out, off, size)
                i += size
            }
        }
        return out
    }

    // ---------------- UPS / BPS ----------------
    private class Reader(val p: ByteArray, var pos: Int) {
        fun byte(): Int {
            // 途中で終わっているパッチは、範囲外の読み出しではなく「壊れている」として扱う
            // （pos が負に振れた細工パッチも同じ。メタデータの大きさ分だけ進める処理で負になりうる）
            if (pos < 0 || pos >= p.size) throw PatchException("パッチが壊れています（途中で終わっています）")
            return p[pos++].toInt() and 0xFF
        }
        /** beat 形式の可変長整数 */
        fun varint(): Long {
            var data = 0L
            var shift = 1L
            while (true) {
                val x = byte()
                data += (x and 0x7F) * shift
                if (x and 0x80 != 0) break
                shift = shift shl 7
                data += shift
            }
            return data
        }
    }

    private fun ups(rom: ByteArray, p: ByteArray): ByteArray {
        val r = Reader(p, 4)
        val srcSizeL = r.varint()
        val dstSizeL = r.varint()
        checkSize(srcSizeL, "UPS")
        checkSize(dstSizeL, "UPS")
        val srcSize = srcSizeL.toInt()
        val dstSize = dstSizeL.toInt()
        // 逆向き（当てたあとの ROM に当てた）ときは元に戻す
        val outSize = if (rom.size == dstSize && srcSize != dstSize) srcSize else dstSize
        val out = rom.copyOf(outSize)
        var pos = 0
        val end = p.size - 12
        while (r.pos < end) {
            pos += r.varint().toInt()
            while (r.pos < end) {
                val x = r.byte()
                if (x == 0) {
                    pos++
                    break
                }
                // 位置が負に振れた細工パッチでも落ちないよう、範囲の中のときだけ書く
                if (pos in 0 until out.size) out[pos] = ((if (pos in 0 until rom.size) rom[pos].toInt() else 0) xor x).toByte()
                pos++
            }
        }
        return out
    }

    private fun bps(rom: ByteArray, p: ByteArray): ByteArray {
        val r = Reader(p, 4)
        r.varint() // 元の大きさ
        val dstSizeL = r.varint()
        checkSize(dstSizeL, "BPS")
        val dstSize = dstSizeL.toInt()
        val meta = r.varint().toInt()
        r.pos += meta
        val out = ByteArray(dstSize)
        var outPos = 0
        var srcRel = 0
        var dstRel = 0
        val end = p.size - 12
        while (r.pos < end) {
            val data = r.varint()
            val cmd = (data and 3).toInt()
            val lenL = (data shr 2) + 1
            if (lenL < 1 || lenL > MAX_SIZE) throw PatchException("BPS が壊れています")
            val len = lenL.toInt()
            // 宣言した大きさより多く書こうとするものは壊れている（前は範囲外の書き込みで落ちた）
            if (outPos + len > out.size) throw PatchException("BPS が壊れています")
            when (cmd) {
                0 -> { // SourceRead
                    for (k in 0 until len) {
                        out[outPos] = if (outPos < rom.size) rom[outPos] else 0
                        outPos++
                    }
                }
                1 -> { // TargetRead
                    if (r.pos < 0 || r.pos + len > end + 12) throw PatchException("BPS が壊れています")
                    System.arraycopy(p, r.pos, out, outPos, len)
                    r.pos += len
                    outPos += len
                }
                2 -> { // SourceCopy
                    val d = r.varint()
                    srcRel += (if (d and 1L != 0L) -1 else 1) * (d shr 1).toInt()
                    for (k in 0 until len) {
                        out[outPos++] = if (srcRel in 0 until rom.size) rom[srcRel] else 0
                        srcRel++
                    }
                }
                3 -> { // TargetCopy
                    val d = r.varint()
                    dstRel += (if (d and 1L != 0L) -1 else 1) * (d shr 1).toInt()
                    for (k in 0 until len) {
                        // 相手先が範囲外なら 0（未書き込みの所はもともと 0）。前は範囲外を読んで落ちた
                        out[outPos++] = if (dstRel in 0 until out.size) out[dstRel] else 0
                        dstRel++
                    }
                }
            }
        }
        return out
    }

    // ---------------- APS（GBA 用） ----------------
    private fun apsGba(rom: ByteArray, p: ByteArray): ByteArray {
        // 見出しは 12 バイト（印＋予備＋新しい大きさ）。短いものは le32 の範囲外読みで落ちていた
        if (p.size < 12) throw PatchException("APS が壊れています")
        val newSizeL = le32(p, 8)
        checkSize(newSizeL, "APS")
        val newSize = newSizeL.toInt()
        val out = rom.copyOf(maxOf(newSize, 0))
        var i = 12
        while (i + 8 + 0x10000 <= p.size) {
            // オフセットは符号なし 32 ビット。Long のまま範囲を確かめ、出力の範囲外なら
            // 「壊れている」として扱う（前は toInt() で負数に化けて範囲外読みで落ちた）
            val offL = le32(p, i)
            if (offL >= out.size.toLong()) throw PatchException("APS が壊れています")
            val off = offL.toInt()
            i += 8 // オフセット・CRC16 ×2
            for (k in 0 until 0x10000) {
                val at = off + k
                if (at >= out.size) break
                val src = if (at < rom.size) rom[at].toInt() else 0
                out[at] = (src xor p[i + k].toInt()).toByte()
            }
            i += 0x10000
        }
        return out
    }

    // ---------------- PPF ----------------
    private fun ppf(rom: ByteArray, p: ByteArray): ByteArray {
        if (p.size < 56) throw PatchException("PPF が壊れています")
        val version = p[3].toInt() - '0'.code
        var out = rom.copyOf()
        var i: Int
        var undo = false
        var off64 = false
        when (version) {
            1 -> i = 56
            2 -> i = 56 + 4 + 1024
            3 -> {
                if (p.size < 60) throw PatchException("PPF が壊れています")
                val blockCheck = p[57].toInt() != 0
                undo = p[58].toInt() != 0
                off64 = true
                i = 60 + if (blockCheck) 1024 else 0
            }
            else -> throw PatchException("PPF の版（$version）に対応していません")
        }
        var end = p.size
        // 最後に説明文（file_id.diz）がついていることがある
        val marker = "@BEGIN_FILE_ID.DIZ".toByteArray()
        for (k in i until p.size - marker.size + 1) {
            if (marker.indices.all { p[k + it] == marker[it] }) {
                end = k
                break
            }
        }
        while (i < end) {
            val off: Long
            if (off64) {
                if (i + 8 > end) break
                off = le32(p, i) or (le32(p, i + 4) shl 32)
                i += 8
            } else {
                if (i + 4 > end) break
                off = le32(p, i)
                i += 4
            }
            if (i >= end) break
            val len = u8(p, i++)
            // 場所がおかしい・中身が足りないものは壊れている（前は範囲外のコピーで落ちた）
            checkSize(off, "PPF")
            if (i + len > end) throw PatchException("PPF が壊れています")
            val o = off.toInt()
            if (o + len > out.size) out = out.copyOf(o + len)
            System.arraycopy(p, i, out, o, len)
            i += len
            if (undo) i += len
        }
        return out
    }

    // ---------------- RUP（NINJA 2.0） ----------------
    private fun rup(rom: ByteArray, p: ByteArray): ByteArray {
        var i = 0x800
        fun num(): Long {
            // 途中で終わっているものは範囲外読みではなく「壊れている」として扱う
            if (i >= p.size) throw PatchException("RUP が壊れています")
            val n = u8(p, i++)
            if (n > 8 || i + n > p.size) throw PatchException("RUP が壊れています")
            var v = 0L
            for (k in 0 until n) v = v or (u8(p, i + k).toLong() shl (8 * k))
            i += n
            return v
        }
        var out = rom.copyOf()
        var first = true
        while (i < p.size) {
            when (u8(p, i++)) {
                0x00 -> return out
                0x01 -> {
                    if (!first) return out // 複数ファイルのパッチは最初の 1 つだけ
                    first = false
                    val nameLen = num().toInt()
                    // 名前の長さが負や残りより大きい細工パッチは「壊れている」として扱う
                    // （そのまま進めると i が負や範囲外に振れて範囲外読みになる）
                    if (nameLen < 0 || i + nameLen > p.size) throw PatchException("RUP が壊れています")
                    i += nameLen
                    i++ // ROM の種類
                    val srcSizeL = num()
                    val dstSizeL = num()
                    checkSize(srcSizeL, "RUP")
                    checkSize(dstSizeL, "RUP")
                    val srcSize = srcSizeL.toInt()
                    val dstSize = dstSizeL.toInt()
                    i += 32 // MD5 ×2
                    if (srcSize != dstSize) {
                        if (i >= p.size) throw PatchException("RUP が壊れています")
                        val mode = p[i++].toInt().toChar()
                        val n = num().toInt()
                        if (n < 0 || i + n > p.size) throw PatchException("RUP が壊れています")
                        out = out.copyOf(dstSize)
                        if (mode == 'A') {
                            // 増えた部分（0xFF と XOR してある）
                            for (k in 0 until n) {
                                val at = srcSize + k
                                if (at in 0 until out.size) out[at] = (p[i + k].toInt() xor 0xFF).toByte()
                            }
                        }
                        i += n
                    }
                }
                0x02 -> {
                    val offL = num()
                    val lenL = num()
                    if (offL < 0 || lenL < 0 || offL + lenL > MAX_SIZE) throw PatchException("RUP が壊れています")
                    if (i + lenL > p.size) throw PatchException("RUP が壊れています")
                    val off = offL.toInt()
                    val len = lenL.toInt()
                    if (off + len > out.size) out = out.copyOf(off + len)
                    for (k in 0 until len) out[off + k] = (out[off + k].toInt() xor p[i + k].toInt()).toByte()
                    i += len
                }
                else -> throw PatchException("RUP が壊れています")
            }
        }
        return out
    }

    // ---------------- xdelta（VCDIFF） ----------------
    private const val NOOP = 0
    private const val ADD = 1
    private const val RUN = 2
    private const val COPY = 3

    private class Inst(val type1: Int, val size1: Int, val mode1: Int, val type2: Int, val size2: Int, val mode2: Int)

    /** RFC 3284 の標準の命令表 */
    private val codeTable: Array<Inst> by lazy {
        val t = ArrayList<Inst>(256)
        t += Inst(RUN, 0, 0, NOOP, 0, 0)
        for (s in 0..17) t += Inst(ADD, s, 0, NOOP, 0, 0)
        for (m in 0..8) {
            t += Inst(COPY, 0, m, NOOP, 0, 0)
            for (s in 4..18) t += Inst(COPY, s, m, NOOP, 0, 0)
        }
        for (m in 0..5) for (a in 1..4) for (c in 4..6) t += Inst(ADD, a, 0, COPY, c, m)
        for (m in 6..8) for (a in 1..4) t += Inst(ADD, a, 0, COPY, 4, m)
        for (m in 0..8) t += Inst(COPY, 4, m, ADD, 1, 0)
        t.toTypedArray()
    }

    private fun vcdiff(src: ByteArray, p: ByteArray): ByteArray {
        var i = 4
        // 途中で終わっているものは範囲外読みではなく「壊れている」として扱う
        fun byteAt(idx: Int): Int {
            if (idx !in p.indices) throw PatchException("xdelta が壊れています")
            return u8(p, idx)
        }
        fun int(): Long {
            var v = 0L
            var n = 0
            while (true) {
                if (++n > 10) throw PatchException("xdelta が壊れています")
                val b = byteAt(i++)
                v = (v shl 7) or (b and 0x7F).toLong()
                if (b and 0x80 == 0) return v
            }
        }
        val hdr = byteAt(i++)
        if (hdr and 0x01 != 0) throw PatchException("二次圧縮した xdelta には対応していません（xdelta3 -S none で作り直してください）")
        if (hdr and 0x02 != 0) throw PatchException("独自の命令表を使う xdelta には対応していません")
        if (hdr and 0x04 != 0) {
            // 飛ばす長さも符号なしのまま範囲を確かめてから変換する（segPos と同じ。
            // 前は toInt() の切り詰めで別の位置から読み直すことがあった）
            val appLenL = int()
            if (appLenL < 0 || i + appLenL > p.size) throw PatchException("xdelta が壊れています")
            i += appLenL.toInt()
        }
        val target = java.io.ByteArrayOutputStream(src.size)
        var targetSoFar = ByteArray(0)
        while (i < p.size) {
            val win = byteAt(i++)
            var segLen = 0
            var segPos = 0L
            var segFromTarget = false
            if (win and 0x03 != 0) {
                val segLenL = int()
                checkSize(segLenL, "xdelta")
                segLen = segLenL.toInt()
                segPos = int()
                segFromTarget = win and 0x02 != 0
            }
            int() // 差分の長さ
            val winLenL = int()
            checkSize(winLenL, "xdelta")
            if (target.size() + winLenL > MAX_SIZE) throw PatchException("xdelta の大きさがおかしいです")
            val winLen = winLenL.toInt()
            val deltaInd = byteAt(i++)
            if (deltaInd != 0) throw PatchException("圧縮した xdelta には対応していません")
            val dataLenL = int()
            val instLenL = int()
            val addrLenL = int()
            // 負（int() の Long 溢れで化けたもの）も含めて範囲を確かめてから変換する（segPos と同じ）
            if (dataLenL < 0 || instLenL < 0 || addrLenL < 0 || dataLenL > p.size || instLenL > p.size || addrLenL > p.size) throw PatchException("xdelta が壊れています")
            val dataLen = dataLenL.toInt()
            val instLen = instLenL.toInt()
            val addrLen = addrLenL.toInt()
            if (win and 0x04 != 0) i += 4 // adler32
            var dataPos = i
            var instPos = i + dataLen
            val instEnd = instPos + instLen
            var addrPos = instEnd
            i = addrPos + addrLen
            if (i > p.size) throw PatchException("xdelta が壊れています")

            if (segFromTarget && targetSoFar.size != target.size()) targetSoFar = target.toByteArray()
            val segment = if (segFromTarget) targetSoFar else src
            // segPos は符号なしのまま範囲を確かめてから変換する（APS と同じ。前は toInt() の
            // 切り詰めで負や別の位置に化け、黙って違う位置のバイトを読むことがあった）
            if (segPos < 0 || segPos > segment.size.toLong()) throw PatchException("xdelta が壊れています")
            val seg = segPos.toInt()
            val out = ByteArray(winLen)
            var o = 0
            val near = IntArray(4)
            var nextNear = 0
            val same = IntArray(3 * 256)

            fun addrInt(): Int {
                var v = 0
                var n = 0
                while (true) {
                    if (++n > 5) throw PatchException("xdelta が壊れています")
                    val b = byteAt(addrPos++)
                    v = (v shl 7) or (b and 0x7F)
                    if (b and 0x80 == 0) return v
                }
            }
            fun decodeAddr(here: Int, mode: Int): Int {
                val addr = when (mode) {
                    0 -> addrInt()
                    1 -> here - addrInt()
                    in 2..5 -> near[mode - 2] + addrInt()
                    else -> same[(mode - 6) * 256 + byteAt(addrPos++)]
                }
                near[nextNear] = addr
                nextNear = (nextNear + 1) % 4
                same[Math.floorMod(addr, 3 * 256)] = addr
                return addr
            }
            fun instSize(): Int {
                var v = 0
                var n = 0
                while (true) {
                    if (++n > 5) throw PatchException("xdelta が壊れています")
                    val b = byteAt(instPos++)
                    v = (v shl 7) or (b and 0x7F)
                    if (b and 0x80 == 0) return v
                }
            }
            fun exec(type: Int, size0: Int, mode: Int) {
                if (type == NOOP) return
                val size = if (size0 == 0) instSize() else size0
                // 命令の大きさがこの窓の大きさを超えるものは壊れている（前は範囲外の読み書きで落ちた）
                if (size < 0 || o + size > out.size) throw PatchException("xdelta が壊れています")
                when (type) {
                    ADD -> {
                        if (dataPos + size > p.size) throw PatchException("xdelta が壊れています")
                        System.arraycopy(p, dataPos, out, o, size)
                        dataPos += size
                        o += size
                    }
                    RUN -> {
                        out.fill(byteAt(dataPos++).toByte(), o, o + size)
                        o += size
                    }
                    COPY -> {
                        val addr = decodeAddr(segLen + o, mode)
                        for (k in 0 until size) {
                            val a = addr + k
                            out[o++] = when {
                                a in 0 until segLen -> {
                                    val at = seg + a
                                    if (at !in segment.indices) throw PatchException("xdelta が壊れています")
                                    segment[at]
                                }
                                a - segLen in 0 until out.size -> out[a - segLen]
                                else -> throw PatchException("xdelta が壊れています")
                            }
                        }
                    }
                }
            }
            while (instPos < instEnd) {
                val e = codeTable[byteAt(instPos++)]
                exec(e.type1, e.size1, e.mode1)
                exec(e.type2, e.size2, e.mode2)
            }
            target.write(out, 0, o)
        }
        return target.toByteArray()
    }

    // ---------------- 当てる前の確かめ（第22弾） ----------------

    /** UPS・BPS に書いてある、元の ROM と当てたあとの ROM の大きさ・CRC32 */
    class Expect(val format: String, val srcSize: Long, val dstSize: Long, val srcCrc: Long, val dstCrc: Long)

    fun expectOf(patch: ByteArray): Expect? {
        fun magic(s: String) = patch.size >= s.length && s.indices.all { patch[it] == s[it].code.toByte() }
        if (patch.size < 4 + 12) return null
        val fmt = when { magic("UPS1") -> "UPS"; magic("BPS1") -> "BPS"; else -> return null }
        return runCatching {
            val r = Reader(patch, 4)
            val src = r.varint()
            val dst = r.varint()
            val end = patch.size - 12
            Expect(fmt, src, dst, le32(patch, end), le32(patch, end + 4))
        }.getOrNull()
    }

    fun crc32(b: ByteArray, size: Int = b.size): Long {
        val c = java.util.zip.CRC32()
        c.update(b, 0, minOf(size, b.size))
        return c.value
    }

    enum class SourceState { OK, ALREADY_PATCHED, FIXED_SIZE, WRONG_ROM }

    /** 元の ROM が合っているか。大きさを直せば合うなら、直した ROM も返す */
    class SourceCheck(val state: SourceState, val expect: Expect?, val actualCrc: Long, val fixedRom: ByteArray? = null)

    /**
     * ROM ファイルの CRC32 を、全体をメモリに載せずに少しずつ読んで計算する。
     * onProgress は読み進み（読んだ量／全体）を時々知らせる（大きな ROM の進み具合表示用。計算そのものは変えない）。
     */
    fun crc32File(romFile: java.io.File, limit: Long = Long.MAX_VALUE, onProgress: ((read: Long, total: Long) -> Unit)? = null): Long {
        val c = java.util.zip.CRC32()
        val buf = ByteArray(64 * 1024)
        val total = minOf(limit, romFile.length())
        var readSoFar = 0L
        var nextReport = 4L * 1024 * 1024
        var left = limit
        romFile.inputStream().buffered().use { ins ->
            while (left > 0) {
                val n = ins.read(buf, 0, minOf(buf.size.toLong(), left).toInt())
                if (n < 0) break
                c.update(buf, 0, n)
                left -= n
                readSoFar += n
                if (onProgress != null && readSoFar >= nextReport) {
                    onProgress(readSoFar, total)
                    nextReport = readSoFar + 4L * 1024 * 1024
                }
            }
        }
        onProgress?.invoke(readSoFar, total)
        return c.value
    }

    /**
     * ファイルのまま確かめる（大きな ROM でも全体をメモリに載せない）。
     * 判定は [checkSource] と同じで、大きさを直した ROM そのものは返さない（fixedRom は null）。
     */
    fun checkSourceFile(romFile: java.io.File, patch: ByteArray, onProgress: ((read: Long, total: Long) -> Unit)? = null): SourceCheck {
        val e = expectOf(patch) ?: return SourceCheck(SourceState.OK, null, 0)
        val size = romFile.length()
        val crc = crc32File(romFile, onProgress = onProgress)
        if (crc == e.srcCrc) return SourceCheck(SourceState.OK, e, crc)
        if (crc == e.dstCrc) return SourceCheck(SourceState.ALREADY_PATCHED, e, crc)
        // 大きさだけ違うなら、末尾を切る／0xFF や 0x00 で埋めると合うことがある（checkSource と同じ条件・同じ順番）
        if (e.srcSize in 1..(64L shl 20) && e.srcSize != size) {
            val n = e.srcSize
            for (fill in listOf(0xFF.toByte(), 0.toByte())) {
                if (crc32Resized(romFile, size, n, fill) == e.srcCrc) return SourceCheck(SourceState.FIXED_SIZE, e, crc)
            }
        }
        return SourceCheck(SourceState.WRONG_ROM, e, crc)
    }

    /** 大きさを n に直した ROM の CRC32（先頭 min(n, size) バイト＋足りない分は fill で埋める）を、ファイルから計算する */
    private fun crc32Resized(romFile: java.io.File, size: Long, n: Long, fill: Byte): Long {
        val c = java.util.zip.CRC32()
        val buf = ByteArray(64 * 1024)
        // 先頭の min(n, size) バイト
        var left = minOf(n, size)
        romFile.inputStream().buffered().use { ins ->
            while (left > 0) {
                val r = ins.read(buf, 0, minOf(buf.size.toLong(), left).toInt())
                if (r < 0) break
                c.update(buf, 0, r)
                left -= r
            }
        }
        // 足りない分は fill で埋める
        if (n > size) {
            val fillBuf = ByteArray(64 * 1024) { fill }
            var extra = n - size
            while (extra > 0) {
                val take = minOf(fillBuf.size.toLong(), extra).toInt()
                c.update(fillBuf, 0, take)
                extra -= take
            }
        }
        return c.value
    }

    fun checkSource(rom: ByteArray, patch: ByteArray): SourceCheck {
        val e = expectOf(patch) ?: return SourceCheck(SourceState.OK, null, 0)
        val crc = crc32(rom)
        if (crc == e.srcCrc) return SourceCheck(SourceState.OK, e, crc)
        if (crc == e.dstCrc) return SourceCheck(SourceState.ALREADY_PATCHED, e, crc)
        // 大きさだけ違う（末尾を切った・0xFF や 0x00 で埋めた ROM）なら、合わせると合うことがある
        if (e.srcSize in 1..(64L shl 20) && e.srcSize != rom.size.toLong()) {
            val n = e.srcSize.toInt()
            for (fill in listOf(0xFF.toByte(), 0.toByte())) {
                val r = rom.copyOf(n)
                if (n > rom.size) r.fill(fill, rom.size, n)
                if (crc32(r) == e.srcCrc) return SourceCheck(SourceState.FIXED_SIZE, e, crc, r)
            }
        }
        return SourceCheck(SourceState.WRONG_ROM, e, crc)
    }

    /** ROM の見出し（名前・ゲームの番号・版） */
    fun romLabel(rom: ByteArray): String {
        fun ascii(from: Int, until: Int) = (from until minOf(until, rom.size)).map { rom[it].toInt() and 0xFF }
            .takeWhile { it != 0 }.filter { it in 0x20..0x7E }.map { it.toChar() }.joinToString("").trim()
        return if (rom.size >= 0xC0 && (rom[0xB2].toInt() and 0xFF) == 0x96) {
            "${ascii(0xA0, 0xAC)}（${ascii(0xAC, 0xB0)}、版 1.${rom[0xBC].toInt() and 0xFF}）"
        } else if (rom.size >= 0x150) {
            "${ascii(0x134, 0x144)}（版 1.${rom[0x14C].toInt() and 0xFF}）"
        } else ""
    }

    /** パッチどうしで同じ場所を書き換えているか：(名前 1, 名前 2, 重なったバイト数) */
    fun conflicts(rom: ByteArray, patches: List<Pair<String, ByteArray>>): List<Triple<String, String, Int>> {
        val changed = patches.mapNotNull { (name, p) ->
            runCatching {
                val src = checkSource(rom, p).let { it.fixedRom ?: rom }
                val out = apply(src, p, name)
                val bits = java.util.BitSet(maxOf(out.size, src.size))
                for (i in 0 until maxOf(out.size, src.size)) {
                    val a = if (i < src.size) src[i] else 0
                    val b = if (i < out.size) out[i] else 0
                    if (a != b) bits.set(i)
                }
                name to bits
            }.getOrNull()
        }
        val out = ArrayList<Triple<String, String, Int>>()
        for (i in changed.indices) for (j in i + 1 until changed.size) {
            val x = changed[i].second.clone() as java.util.BitSet
            x.and(changed[j].second)
            if (!x.isEmpty) out += Triple(changed[i].first, changed[j].first, x.cardinality())
        }
        return out
    }

    // ---------------- ヘッダーのチェックサム ----------------
    /** GBA（0xBD の補数）と GB（0x14D のヘッダー・0x14E の全体）を直す。直したら true */
    fun fixHeaderChecksum(rom: ByteArray): Boolean {
        if (rom.size >= 0xC0 && (rom[0xB2].toInt() and 0xFF) == 0x96) {
            var c = 0
            for (k in 0xA0..0xBC) c -= rom[k].toInt() and 0xFF
            val v = ((c - 0x19) and 0xFF).toByte()
            val changed = rom[0xBD] != v
            rom[0xBD] = v
            return changed
        }
        if (rom.size >= 0x150) {
            var x = 0
            for (k in 0x134..0x14C) x = x - (rom[k].toInt() and 0xFF) - 1
            val hv = (x and 0xFF).toByte()
            var changed = rom[0x14D] != hv
            rom[0x14D] = hv
            var sum = 0
            for (k in rom.indices) if (k != 0x14E && k != 0x14F) sum += rom[k].toInt() and 0xFF
            val hi = ((sum shr 8) and 0xFF).toByte()
            val lo = (sum and 0xFF).toByte()
            if (rom[0x14E] != hi || rom[0x14F] != lo) changed = true
            rom[0x14E] = hi
            rom[0x14F] = lo
            return changed
        }
        return false
    }

    private fun u8(b: ByteArray, i: Int) = b[i].toInt() and 0xFF
    private fun le32(b: ByteArray, i: Int): Long =
        (u8(b, i).toLong()) or (u8(b, i + 1).toLong() shl 8) or (u8(b, i + 2).toLong() shl 16) or (u8(b, i + 3).toLong() shl 24)
}
