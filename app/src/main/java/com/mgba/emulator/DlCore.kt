package com.mgba.emulator

import java.io.File
import java.io.FileOutputStream
import java.io.InputStream

/**
 * ダウンロードの受け渡しそのもの（Android の画面・設定・通信の実物には触らない部分）。
 * 接続は [Conn] で抽象化してあり、検証用のハーネスからも同じコードをそのまま呼べる。
 *
 * 守ること：
 * - 途中のファイル（.part）があれば続きから落とし、終わったら名前を変える。
 *   途中で止まっても .part は残し、次回は続きから落とす
 * - 完了の判定は、自分の数えた量だけでなく実ファイルの長さでも確かめる。
 *   数えた量だけだと、ほかが同じファイルへ割り込んで書いた分に気づけない
 * - 照合用の SHA-256 が分かっている版では、中身の照合まで行う。
 *   長さだけでは「書き済みの場所を後から書き換えられた」壊れ方を見抜けないため。
 *   合わなければ .part ごと消して失敗にする（壊れた残りから続きを落としても直らない）
 * - 大きさが分かっている版では、名前を変えた後の実ファイルも確かめ、
 *   合わなければ完成品を消して失敗にする（壊れた完成品を渡さない）
 * - 呼び出し側の中身の確かめ（verifyContent）が渡された場合は、既にある完成品と
 *   落とし終えた物の中身も確かめる。長さが合っていても中身が壊れている完成品を
 *   完成扱いにすると、使う段階で毎回同じ失敗になるため、確かめを通らない
 *   完成品は消して落とし直し、落とし終えた物は失敗にする
 * - 止める指示（shouldStop）があれば、.part を残して中断する
 *
 * 同じファイルへ同時に書く者がいないことは、呼び出し側（Updater の
 * ダウンロード管理）が保証する。ここでは 1 本の受け渡しだけを行う。
 */
internal object DlCore {

    /** 接続の抽象（HTTP の応答コード・残りの長さ・入力・閉じる） */
    interface Conn {
        val code: Int
        val length: Long
        val input: InputStream
        fun close()
    }

    sealed class Result {
        object Success : Result()
        object Cancelled : Result()
        class Failed(val message: String) : Result()
    }

    /**
     * [part] へ受け取り、そろったら [dest] へ名前を変える。
     * [expectedSize] は版の大きさ（0 以下は不明）。
     * [expectedSha256] は版の中身の照合値（16進。小文字）。null は照合なし。
     * [verifyContent] は呼び出し側の中身の確かめ（任意）。渡された場合は、
     * 既にある完成品と落とし終えた物の中身をこれでも確かめる。
     * [open] は続きの開始位置を受けて接続を開く。
     * [shouldStop] が true を返したら中断する（塊ごとに確かめる）。
     * [progress] には 0〜100 を渡す（全体が分からないときは呼ばない）。
     */
    fun transfer(
        part: File,
        dest: File,
        expectedSize: Long,
        expectedSha256: String? = null,
        verifyContent: ((File) -> Boolean)? = null,
        open: (from: Long) -> Conn,
        shouldStop: () -> Boolean,
        progress: (Int) -> Unit
    ): Result {
        if (dest.exists()) {
            val sizeOk = expectedSize <= 0 || dest.length() == expectedSize
            if (verifyContent == null) {
                if (sizeOk) return Result.Success
            } else {
                // 完成品が既にある場合も、中身の確かめを通ったものだけを完成とする。
                // 長さだけで完成扱いにすると、壊れた完成品（長さは合っている）が
                // 残り続け、使う段階で毎回同じ失敗になっていた。
                // 確かめ自体が読み取りエラー等で例外になった場合も「通らなかった」扱いに
                // する（ここは本体の try の外なので、例外が呼び出し側へ出てしまうと
                // 壊れた完成品が消されずに残り、落とし直しへ進めなくなる）
                val contentOk = sizeOk && runCatching { verifyContent(dest) }.getOrDefault(false)
                if (contentOk) return Result.Success
                dest.delete() // 確かめを通らない完成品は消して、落とし直す
            }
        }
        // この版以外の古いファイルは消す（この版の .part は続きに使うので残す）
        part.parentFile?.listFiles()?.forEach { if (it != dest && it != part) it.delete() }
        var resumeFrom = if (part.exists()) part.length() else 0L
        if (expectedSize > 0 && resumeFrom >= expectedSize) { part.delete(); resumeFrom = 0L } // 大きさが合わない残りは捨てる
        val conn = open(resumeFrom)
        try {
            val code = conn.code
            // 続きが返ってきたときだけ足す。200 で全部返ってきたら最初から書く
            val append = resumeFrom > 0 && code == 206
            if (code != 200 && code != 206) return Result.Failed("HTTP $code")
            val remaining = conn.length
            val total = when {
                append && remaining > 0 -> resumeFrom + remaining
                remaining > 0 -> remaining
                else -> expectedSize
            }
            var done = if (append) resumeFrom else 0L
            var lastPct = -1
            conn.input.use { input ->
                FileOutputStream(part, append).use { out ->
                    val buf = ByteArray(64 * 1024)
                    while (true) {
                        if (shouldStop()) return Result.Cancelled
                        val n = input.read(buf)
                        if (n < 0) break
                        out.write(buf, 0, n)
                        done += n
                        if (total > 0) {
                            val pct = (done * 100 / total).toInt()
                            if (pct != lastPct) { lastPct = pct; progress(pct) }
                        }
                    }
                }
            }
            if (shouldStop()) return Result.Cancelled
            // 完了の判定：自分の数えた量と、実ファイルの長さの両方を確かめる
            val actual = part.length()
            if (actual != done) return Result.Failed("size mismatch: counted $done, file is $actual")
            if (total > 0 && actual != total) return Result.Failed("$actual / $total")
            // 中身の照合（照合値が分かっている版だけ）。長さが合っていても
            // 中身が壊れているものを、入れる段階へ渡さない
            if (expectedSha256 != null) {
                val digest = sha256(part)
                if (!digest.equals(expectedSha256, ignoreCase = true)) {
                    part.delete()
                    return Result.Failed("checksum mismatch")
                }
            }
            // 呼び出し側の中身の確かめ（渡された場合）。落とした物が使う段階で
            // 弾かれる中身なら、完成にせずここで失敗にする（.part も消す：
            // 壊れた残りから続きを落としても直らない）。
            // 確かめが例外になった場合も、通らなかったものとして同じ扱いにする
            if (verifyContent != null && !runCatching { verifyContent(part) }.getOrDefault(false)) {
                part.delete()
                return Result.Failed("content check failed")
            }
            if (!part.renameTo(dest)) return Result.Failed("rename")
            if (expectedSize > 0) {
                val placed = dest.length()
                if (placed != expectedSize) {
                    // 壊れた完成品は入れる段階へ渡さない（残すと次回も同じ失敗を繰り返す）
                    dest.delete(); part.delete()
                    return Result.Failed("size mismatch after rename: $placed / $expectedSize")
                }
            }
            return Result.Success
        } catch (e: Exception) {
            if (shouldStop()) return Result.Cancelled
            return Result.Failed(e.message ?: e.javaClass.simpleName)
        } finally {
            conn.close()
        }
    }

    /** ファイルの SHA-256（16進・小文字）を流れ読みで計算する */
    private fun sha256(f: File): String {
        val md = java.security.MessageDigest.getInstance("SHA-256")
        f.inputStream().use { input ->
            val buf = ByteArray(256 * 1024)
            while (true) {
                val n = input.read(buf)
                if (n < 0) break
                md.update(buf, 0, n)
            }
        }
        return md.digest().joinToString("") { "%02x".format(it) }
    }
}
