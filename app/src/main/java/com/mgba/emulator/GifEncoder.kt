package com.mgba.emulator

import android.graphics.Bitmap
import java.io.OutputStream

/**
 * アニメーション GIF（GIF89a）の書き出し。外部ライブラリは使わない。
 * 色は、全フレームから標本を取って作る共通の 256 色（メディアンカット）を使う。
 * 圧縮は GIF の LZW（最小符号長 8）。フレームは全て同じ大きさで渡すこと。
 */
object GifEncoder {

    /** フレーム列を GIF として書く。書けたら true（フレームが空・大きさが揃わないときは false） */
    fun encode(frames: List<Bitmap>, delayMs: Int, out: OutputStream): Boolean {
        if (frames.isEmpty()) return false
        val w = frames[0].width
        val h = frames[0].height
        if (w <= 0 || h <= 0 || frames.any { it.width != w || it.height != h }) return false
        val palette = buildPalette(frames)
        val binIndex = IntArray(32768) { -1 }
        // 5bit に丸めた色 → パレットの番号（パレット色との近さで決める）
        for (bin in 0 until 32768) {
            val r = ((bin shr 10) and 31) * 255 / 31
            val g = ((bin shr 5) and 31) * 255 / 31
            val b = (bin and 31) * 255 / 31
            binIndex[bin] = nearest(palette, r, g, b)
        }
        out.write("GIF89a".toByteArray(Charsets.US_ASCII))
        writeShort(out, w)
        writeShort(out, h)
        out.write(0xF7) // 大域色表あり（256 色）・色解像度 8bit
        out.write(0) // 背景色
        out.write(0) // 縦横比
        for (i in 0 until 256) {
            val c = if (i < palette.size) palette[i] else 0
            out.write((c shr 16) and 0xFF)
            out.write((c shr 8) and 0xFF)
            out.write(c and 0xFF)
        }
        // NETSCAPE2.0：無限に繰り返す
        out.write(0x21)
        out.write(0xFF)
        out.write(11)
        out.write("NETSCAPE2.0".toByteArray(Charsets.US_ASCII))
        out.write(3)
        out.write(1)
        writeShort(out, 0)
        out.write(0)
        val delay = (delayMs / 10).coerceIn(2, 0xFFFF)
        val px = IntArray(w * h)
        for (frame in frames) {
            // 画像制御拡張（待ち時間）
            out.write(0x21)
            out.write(0xF9)
            out.write(4)
            out.write(0)
            writeShort(out, delay)
            out.write(0)
            out.write(0)
            // 画像記述子
            out.write(0x2C)
            writeShort(out, 0)
            writeShort(out, 0)
            writeShort(out, w)
            writeShort(out, h)
            out.write(0)
            frame.getPixels(px, 0, w, 0, 0, w, h)
            val indices = ByteArray(w * h)
            for (i in px.indices) {
                val c = px[i]
                val bin = (((c shr 16) and 0xFF) shr 3 shl 10) or (((c shr 8) and 0xFF) shr 3 shl 5) or ((c and 0xFF) shr 3)
                indices[i] = binIndex[bin].toByte()
            }
            out.write(8) // LZW の最小符号長
            lzw(indices, 8, out)
        }
        out.write(0x3B)
        out.flush()
        return true
    }

    private fun writeShort(out: OutputStream, v: Int) {
        out.write(v and 0xFF)
        out.write((v shr 8) and 0xFF)
    }

    private fun nearest(palette: IntArray, r: Int, g: Int, b: Int): Int {
        var best = 0
        var bestD = Int.MAX_VALUE
        for (i in palette.indices) {
            val c = palette[i]
            val dr = ((c shr 16) and 0xFF) - r
            val dg = ((c shr 8) and 0xFF) - g
            val db = (c and 0xFF) - b
            val d = dr * dr + dg * dg + db * db
            if (d < bestD) {
                bestD = d
                best = i
                if (d == 0) break
            }
        }
        return best
    }

    /**
     * 共通パレット（最大 256 色）。先頭の数フレームから標本を取り、
     * 5bit に丸めた色のヒストグラムをメディアンカットで分ける
     */
    private fun buildPalette(frames: List<Bitmap>): IntArray {
        val count = IntArray(32768)
        val sumR = IntArray(32768)
        val sumG = IntArray(32768)
        val sumB = IntArray(32768)
        val samples = frames.take(4)
        for (bmp in samples) {
            val w = bmp.width
            val h = bmp.height
            val total = w * h
            val step = maxOf(1, total / 20000)
            val px = IntArray(total)
            bmp.getPixels(px, 0, w, 0, 0, w, h)
            var i = 0
            while (i < total) {
                val c = px[i]
                val r = (c shr 16) and 0xFF
                val g = (c shr 8) and 0xFF
                val b = c and 0xFF
                val bin = ((r shr 3) shl 10) or ((g shr 3) shl 5) or (b shr 3)
                count[bin]++
                sumR[bin] += r
                sumG[bin] += g
                sumB[bin] += b
                i += step
            }
        }
        val bins = (0 until 32768).filter { count[it] > 0 }
        if (bins.isEmpty()) return intArrayOf(0)
        // 箱（bin の集まり）を、画素数の多いものから中央で分けていく
        class Box(val members: MutableList<Int>) {
            val total: Long = members.sumOf { count[it].toLong() }
        }
        val boxes = ArrayList<Box>()
        boxes += Box(bins.toMutableList())
        while (boxes.size < 256) {
            // いちばん画素数が多く、2 つ以上に分けられる箱を選ぶ
            val box = boxes.filter { it.members.size > 1 }.maxByOrNull { it.total } ?: break
            // いちばん幅のある色成分で分ける
            var channel = 0
            var widest = -1
            for (ch in 0..2) {
                var lo = Int.MAX_VALUE
                var hi = Int.MIN_VALUE
                for (bin in box.members) {
                    val v = comp(bin, ch)
                    if (v < lo) lo = v
                    if (v > hi) hi = v
                }
                if (hi - lo > widest) {
                    widest = hi - lo
                    channel = ch
                }
            }
            if (widest <= 0) break
            val sorted = box.members.sortedBy { comp(it, channel) }
            // 画素数の累積が半分を超える所で分ける
            var acc = 0L
            var cut = sorted.size - 1
            for (j in sorted.indices) {
                acc += count[sorted[j]]
                if (acc >= box.total / 2) {
                    cut = j
                    break
                }
            }
            if (cut >= sorted.size - 1) cut = sorted.size - 2
            boxes.remove(box)
            boxes += Box(sorted.subList(0, cut + 1).toMutableList())
            boxes += Box(sorted.subList(cut + 1, sorted.size).toMutableList())
        }
        val palette = IntArray(boxes.size)
        for ((i, box) in boxes.withIndex()) {
            var r = 0L
            var g = 0L
            var b = 0L
            var n = 0L
            for (bin in box.members) {
                r += sumR[bin]
                g += sumG[bin]
                b += sumB[bin]
                n += count[bin]
            }
            if (n == 0L) n = 1
            palette[i] = ((r / n).toInt() shl 16) or ((g / n).toInt() shl 8) or (b / n).toInt()
        }
        return palette
    }

    /** bin（5bit×3）の色成分を取り出す（0=R, 1=G, 2=B） */
    private fun comp(bin: Int, ch: Int): Int = when (ch) {
        0 -> (bin shr 10) and 31
        1 -> (bin shr 5) and 31
        else -> bin and 31
    }

    /** GIF の LZW（J. Poskanzer の GIFENCODER と同じ進め方） */
    private fun lzw(indices: ByteArray, minCodeSize: Int, out: OutputStream) {
        val clear = 1 shl minCodeSize
        val eoi = clear + 1
        var codeSize = minCodeSize + 1
        var maxCode = (1 shl codeSize) - 1
        var freeEnt = eoi + 1
        val dict = HashMap<Int, Int>()
        var bitBuf = 0
        var bitCnt = 0
        val block = ByteArray(255)
        var blockLen = 0
        fun emit(code: Int) {
            bitBuf = bitBuf or (code shl bitCnt)
            bitCnt += codeSize
            while (bitCnt >= 8) {
                block[blockLen++] = (bitBuf and 0xFF).toByte()
                if (blockLen == 255) {
                    out.write(blockLen)
                    out.write(block, 0, blockLen)
                    blockLen = 0
                }
                bitBuf = bitBuf ushr 8
                bitCnt -= 8
            }
        }
        emit(clear)
        var prefix = indices[0].toInt() and 0xFF
        for (i in 1 until indices.size) {
            val k = indices[i].toInt() and 0xFF
            val key = (prefix shl 8) or k
            val existing = dict[key]
            if (existing != null) {
                prefix = existing
                continue
            }
            emit(prefix)
            if (freeEnt < 4096) {
                dict[key] = freeEnt++
                // 追加した直後の freeEnt が今の符号長で表せる最大を超えたら、次の符号から長くする
                // （GIFENCODER と同じ条件。ここが 1 つずれると読み手と合わなくなる）
                if (freeEnt > maxCode && codeSize < 12) {
                    codeSize++
                    maxCode = (1 shl codeSize) - 1
                }
            } else {
                emit(clear)
                dict.clear()
                freeEnt = eoi + 1
                codeSize = minCodeSize + 1
                maxCode = (1 shl codeSize) - 1
            }
            prefix = k
        }
        emit(prefix)
        emit(eoi)
        if (bitCnt > 0) block[blockLen++] = (bitBuf and 0xFF).toByte()
        if (blockLen > 0) {
            out.write(blockLen)
            out.write(block, 0, blockLen)
        }
        out.write(0)
    }
}
