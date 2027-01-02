package com.mgba.emulator

import java.io.File
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.channels.FileChannel
import java.security.MessageDigest

/**
 * フォルダ側 ROM の「中身の印」。ファイル名と大きさが同じでも、中身が差し替わっていれば
 * 印が変わるようにするためのもの（prepareForLaunch の一時コピーの使い回し判定に使う）。
 *
 * 差し替えは「同じ大きさのまま書き換える」ことが多く、更新時刻は道具によっては
 * 元のまま保存されることもあるため、大きさと更新時刻では見分けられない。
 * そのため印は中身全体から作る（全量の SHA-256。一部だけの見本では、
 * 見本の外の書き換えを原理上捉えられないため、見本方式は採らない）。
 * 大きな ROM では読む量がそのまま掛かるが、「古い写しが起動することは決して無い」
 * ための代償として受ける。印は "v1:<大きさ>:<SHA-256 の16進>" の形。
 * 読めなかったときは null（判定できない）。
 */
object RomFingerprint {
    private const val CHUNK = 64 * 1024

    /**
     * 大きさ [size] のファイルについて、読む範囲（開始位置と長さ）の一覧。全体を覆う。
     * 長さは Int の範囲ごとに区切る（2GB 超を size.toInt() で切り詰めると負や小さい値に
     * 化けて中身を読まない印になってしまうため、Long のまま範囲を進める）
     */
    fun sampleRanges(size: Long): List<Pair<Long, Int>> {
        if (size <= 0) return emptyList()
        val ranges = ArrayList<Pair<Long, Int>>()
        var start = 0L
        var remaining = size
        while (remaining > 0) {
            val len = minOf(remaining, Int.MAX_VALUE.toLong())
            ranges.add(start to len.toInt())
            start += len
            remaining -= len
        }
        return ranges
    }

    /** チャンネルから印を作る。途中で読めなくなったら null */
    fun ofChannel(ch: FileChannel, size: Long): String? {
        if (size <= 0) return null
        val ranges = sampleRanges(size)
        if (ranges.isEmpty()) return null
        val md = MessageDigest.getInstance("SHA-256")
        val head = ByteBuffer.allocate(16)
        head.putLong(size)
        md.update(head.array())
        val buf = ByteBuffer.allocate(CHUNK)
        for ((start, len) in ranges) {
            head.clear()
            head.putLong(start)
            head.putInt(len)
            md.update(head.array())
            // 範囲は緩衝より大きいため、区切って読む
            var done = 0
            while (done < len) {
                val want = minOf(CHUNK, len - done)
                buf.clear()
                buf.limit(want)
                var pos = start + done
                while (buf.hasRemaining()) {
                    val n = runCatching { ch.read(buf, pos) }.getOrDefault(-1)
                    if (n < 0) return null
                    pos += n
                }
                buf.flip()
                md.update(buf)
                done += want
            }
        }
        val hex = md.digest().joinToString("") { "%02x".format(it.toInt() and 0xFF) }
        return "v1:$size:$hex"
    }

    /** 通常のファイルから印を作る。読めなければ null */
    fun ofFile(f: File): String? = runCatching {
        RandomAccessFile(f, "r").use { raf -> ofChannel(raf.channel, raf.length()) }
    }.getOrNull()
}
