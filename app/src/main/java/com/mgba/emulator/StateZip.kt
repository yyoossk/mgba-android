package com.mgba.emulator

import android.content.Context
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.util.zip.GZIPInputStream
import java.util.zip.GZIPOutputStream

/**
 * ステートの同期時圧縮（項目17）。ステート本体（mGBA の直列化した状態：
 * GBA で 0x61000 バイト、GB で 0x11800 バイトの固定長ブロック＋画面写真 PNG）は
 * 同期先では圧縮した形で置き、受けたら元の形へ戻す。端末側のファイルは
 * 一切変えない（圧縮は同期の転送・保存だけの話）。
 *
 * 形式：先頭に目印 "MGBZ1"（5 バイト）＋元の長さ（8 バイト、ビッグエンディアン）
 * ＋ gzip の中身。目印の無いファイルは今までどおり無圧縮として扱うので、
 * 旧版が置いた無圧縮のステートと、この版が置いた圧縮済みが混ざっても、
 * この版は両方読める。圧縮して小さくならないファイルは圧縮しない
 * （[packToTemp] が null を返す＝無圧縮のまま送る）。
 *
 * 対象はステートのスロットファイル（.ss の後に数字）と再開用ステート。
 * 画面写真（.png。既に PNG 圧縮済み）と名前・ロックの小さなファイルは対象外。
 */
object StateZip {
    private val MAGIC = byteArrayOf('M'.code.toByte(), 'G'.code.toByte(), 'B'.code.toByte(), 'Z'.code.toByte(), '1'.code.toByte())
    private const val HEADER_SIZE = 13 // 目印 5 ＋ 元の長さ 8

    /** 展開後の絶対の上限（宣言された長さ自体が細工されている場合の歯止め） */
    private const val MAX_UNPACKED = 128L * 1024 * 1024

    private val SLOT_PATTERN = Regex("""\.ss[0-9]""")

    /** 圧縮の対象にする名前か */
    fun isStateName(name: String): Boolean {
        if (name.endsWith(".png")) return false
        return SLOT_PATTERN.containsMatchIn(name) || name.endsWith(".ssresume")
    }

    /**
     * [src] を圧縮した一時ファイル（キャッシュ置き場。名前と更新時刻は [src] と同じ：
     * アップロードの部品はファイル名と更新時刻をそのまま同期先へ使うため）。
     * 圧縮しても小さくならない・失敗したときは null（呼び出し側は無圧縮で送る）。
     */
    fun packToTemp(context: Context, src: File): File? {
        val dir = File(context.cacheDir, "statezip").apply { mkdirs() }
        val out = File(dir, src.name)
        val ok = runCatching {
            FileOutputStream(out).use { fos ->
                fos.write(MAGIC)
                var v = src.length()
                val lenBytes = ByteArray(8)
                for (i in 7 downTo 0) { lenBytes[i] = (v and 0xFF).toByte(); v = v ushr 8 }
                fos.write(lenBytes)
                GZIPOutputStream(fos).use { gz ->
                    FileInputStream(src).use { input -> input.copyTo(gz) }
                }
            }
            true
        }.getOrDefault(false)
        if (!ok || !out.isFile || out.length() >= src.length()) {
            out.delete()
            return null
        }
        out.setLastModified(src.lastModified())
        return out
    }

    /** 先頭の目印を見て、圧縮済みかどうかを返す */
    fun isPacked(file: File): Boolean {
        if (!file.isFile || file.length() <= HEADER_SIZE) return false
        return runCatching {
            FileInputStream(file).use { input ->
                val head = ByteArray(MAGIC.size)
                if (input.read(head) != MAGIC.size) false else head.contentEquals(MAGIC)
            }
        }.getOrDefault(false)
    }

    /**
     * 圧縮済みの [src] を [dst] へ戻す。先頭の長さと戻した長さが合わなければ失敗
     * （壊れた受け取りを、そのままステートとして置かないため）。
     */
    fun unpack(src: File, dst: File): Boolean {
        return runCatching {
            FileInputStream(src).use { input ->
                val head = ByteArray(HEADER_SIZE)
                if (input.read(head) != HEADER_SIZE) return false
                if (!head.copyOfRange(0, MAGIC.size).contentEquals(MAGIC)) return false
                var expected = 0L
                for (i in MAGIC.size until HEADER_SIZE) expected = (expected shl 8) or (head[i].toLong() and 0xFF)
                var written = 0L
                var overflow = false
                GZIPInputStream(input).use { gz ->
                    FileOutputStream(dst).use { out ->
                        val buf = ByteArray(64 * 1024)
                        while (true) {
                            val n = gz.read(buf)
                            if (n < 0) break
                            written += n
                            // 宣言された長さを超えた分と、絶対の上限（パッチ取り込みと
                            // 同じ 128MB）を超えた分は、その場で止める。最後まで書き終えて
                            // から照合するだけでは、細工された gzip が空き容量を
                            // 使い切るまで膨らんでしまうため
                            if (written > expected || written > MAX_UNPACKED) { overflow = true; break }
                            out.write(buf, 0, n)
                        }
                    }
                }
                if (overflow || written != expected) { dst.delete(); return false }
                true
            }
        }.getOrElse { dst.delete(); false }
    }
}
