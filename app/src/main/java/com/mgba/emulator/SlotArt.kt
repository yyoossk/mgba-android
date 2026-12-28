package com.mgba.emulator

import android.content.Context
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.io.File
import java.net.HttpURLConnection
import java.net.URL

/**
 * slot. for Android の素材サーバーから、ROM の CRC32 でラベル・箱の画像を取る（v1.13.0）。
 * 仕様はユーザーから受け取った slot-label-kit（slot. for Android の SlotArtSet.kt・CartStudioArtProxy.kt を元にしたもの）に従う。
 *
 *   取得先1（優先）：https://art.slot-android.app/{GB|GBC|GBA}.json
 *     キー：CRC32（大文字16進8桁）、値：[type, region, file] の配列。ラベルは type == "support-texture"
 *   取得先2（予備）：https://art.slot-cfw.fyi/index.json（全機種で 1 つ、約 2.3MB）
 *     キー：CRC32、値：{ "support-texture": パス, "box-3D": パス, ... }。パスが .png でも .webp 版が正しいことが多い
 *
 * 名前ではなく CRC で引くので、ファイル名が何でも、そのソフトの画像になるはずのもの。
 * ただしサーバー側のデータは、別々のゲーム（ドラゴンクエストモンスターズ2 のルカとイル等）を
 * 同じ画像にまとめていることが実物で確認できているため、CRC で引けても「ぴったり」とは限らない。
 * より確かな取得元（ラベルは geon、箱は libretro の名前一致）がある場合は、そちらを先に使うこと。
 * 索引は 6 時間ごとに取り直し（失敗したら前のまま）、画像は一度取ったら取り直さない。
 * 通信はブロッキングなので、必ず裏のスレッドから呼ぶ。
 */
object SlotArt {
    private const val BASE1 = "https://art.slot-android.app/"
    private const val BASE2 = "https://art.slot-cfw.fyi/"
    private const val INDEX_FRESH_MS = 6L * 60 * 60 * 1000
    private const val MAX_INDEX_BYTES = 24 * 1024 * 1024
    private const val MAX_FILE_BYTES = 8 * 1024 * 1024

    /** 読んだ索引（大きいので、何本も続けて探すときに毎回読み直さない） */
    private val parsed = HashMap<String, Pair<Long, JSONObject>>()

    private fun cacheDir(context: Context) = File(context.cacheDir, "slot-art").apply { mkdirs() }

    /** 機種の索引の名前。GB と GBC はどちらの索引にあるか分からないので両方見る */
    private fun platforms(context: Context, e: RomStore.RomEntry): List<String> = when (Library.platformOf(RomStore(context), e)) {
        0 -> listOf("GBA")
        1 -> listOf("GBC", "GB")
        else -> listOf("GB", "GBC")
    }

    /** ラベル（カートリッジに貼ってある絵）。見つからなければ null */
    fun label(context: Context, e: RomStore.RomEntry, region: String?): ByteArray? {
        val crc = RomIdent.crc(context, e)?.uppercase() ?: return null
        val dir = cacheDir(context)
        for (p in platforms(context, e)) fromSource1(dir, p, crc, region, "support-texture")?.let { return it }
        return fromSource2(dir, crc, "support-texture")
    }

    /** 箱（立体の箱の絵）。見つからなければ null */
    fun box(context: Context, e: RomStore.RomEntry): ByteArray? {
        val crc = RomIdent.crc(context, e)?.uppercase() ?: return null
        return fromSource2(cacheDir(context), crc, "box-3D")
    }

    /** ROM の地域（ファイル名・正しい名前の「(Japan)」など）→ 索引の地域の名前 */
    fun regionOf(name: String?): String? {
        val n = name ?: return null
        return when {
            n.contains("(Japan") -> "jp"
            n.contains("(USA") -> "us"
            n.contains("(Europe") -> "eu"
            n.contains("(World") -> "wor"
            n.contains("(Germany") -> "de"
            n.contains("(France") -> "fr"
            else -> null
        }
    }

    private fun fromSource1(dir: File, platform: String, crc: String, region: String?, type: String): ByteArray? {
        val index = index(dir, "idx1_$platform.json", BASE1 + platform + ".json") ?: return null
        val entries = index.optJSONArray(crc) ?: return null
        var first: String? = null
        var match: String? = null
        for (i in 0 until entries.length()) {
            val a = entries.optJSONArray(i) ?: continue
            if (a.length() < 3 || a.optString(0) != type) continue
            val file = a.optString(2)
            if (file.isBlank()) continue
            if (first == null) first = file
            if (region != null && a.optString(1).equals(region, ignoreCase = true)) { match = file; break }
        }
        val file = match ?: first ?: return null
        return cachedFile(dir, "files1/$file", BASE1 + file)
    }

    private fun fromSource2(dir: File, crc: String, type: String): ByteArray? {
        val index = index(dir, "idx2_index.json", BASE2 + "index.json") ?: return null
        val path = index.optJSONObject(crc)?.optString(type)?.takeIf { it.isNotBlank() } ?: return null
        if (path.endsWith(".png", ignoreCase = true)) {
            val webp = path.dropLast(4) + ".webp"
            cachedFile(dir, "files2/$webp", BASE2 + webp)?.let { return it }
        }
        return cachedFile(dir, "files2/$path", BASE2 + path)
    }

    @Synchronized
    private fun index(dir: File, name: String, url: String): JSONObject? {
        val file = File(dir, name)
        val fresh = file.isFile && System.currentTimeMillis() - file.lastModified() < INDEX_FRESH_MS
        if (!fresh) download(url, MAX_INDEX_BYTES)?.let { writeAtomic(file, it) }
        if (!file.isFile) return null
        parsed[name]?.let { (stamp, obj) -> if (stamp == file.lastModified()) return obj }
        val obj = runCatching { JSONObject(String(file.readBytes(), Charsets.UTF_8)) }.getOrNull() ?: return null
        parsed[name] = file.lastModified() to obj
        return obj
    }

    private fun cachedFile(dir: File, rel: String, url: String): ByteArray? {
        val file = File(dir, rel)
        // 索引（サーバー側のデータ）に「../」のような道が入っていても、置き場所の外には読み書きしない
        val base = dir.canonicalPath + File.separator
        if (!file.canonicalPath.startsWith(base)) return null
        if (file.isFile && file.length() > 0) return file.readBytes()
        val data = download(url, MAX_FILE_BYTES) ?: return null
        if (!looksLikeImage(data)) return null
        writeAtomic(file, data)
        return data
    }

    private fun writeAtomic(file: File, data: ByteArray) {
        file.parentFile?.mkdirs()
        val tmp = File(file.parentFile, file.name + "." + Thread.currentThread().id + ".tmp")
        tmp.writeBytes(data)
        if (!tmp.renameTo(file)) { tmp.copyTo(file, overwrite = true); tmp.delete() }
    }

    private fun download(url: String, maxBytes: Int): ByteArray? {
        var c: HttpURLConnection? = null
        return try {
            c = (URL(url).openConnection() as HttpURLConnection).apply {
                connectTimeout = 15000
                readTimeout = 30000
                instanceFollowRedirects = true
                setRequestProperty("User-Agent", "mGBA-for-Android")
            }
            if (c.responseCode != HttpURLConnection.HTTP_OK) { drainBody(c); return null }
            val out = ByteArrayOutputStream()
            val buf = ByteArray(16 * 1024)
            c.inputStream.use { input ->
                while (true) {
                    val n = input.read(buf)
                    if (n < 0) break
                    out.write(buf, 0, n)
                    if (out.size() > maxBytes) return null
                }
            }
            out.toByteArray()
        } catch (t: java.io.IOException) {
            // 通信そのものができなかった（見つからなかったのではない）。ラベル側の
            // 「見つからなかった印」を付けるかの判定（ArtNet）用に記録する
            ArtNet.noteFailure()
            null
        } catch (t: Exception) {
            null
        } finally {
            c?.disconnect()
        }
    }

    /** drainBody で読み切る量の上限（1MB）。エラー本文は通常は数百バイトしかない */
    private const val DRAIN_MAX_BYTES = 1024 * 1024

    /**
     * 失敗の応答の本文を読み切って捨てる。本文を読み切っていない接続はプールへ
     * 戻らずソケットごと閉じられるため、404 が続く経路では次の要求のたびに
     * 接続の確立からやり直しになっていた。読み切れば接続を使い回せる。
     * 読み切る量には上限を付ける：本文を細切れに送り続ける相手では、読み取りの
     * 制限時間（1 回の読み取りごと）だけでは際限なく待ちが伸びるため。
     * 上限を超えた分は読み切らずに切る（その接続は使い回せないが、上限に当たる
     * 時点で既に異常な応答なので実害は無い）
     */
    private fun drainBody(c: HttpURLConnection) {
        runCatching {
            val s = c.errorStream ?: return
            val buf = ByteArray(16 * 1024)
            var left = DRAIN_MAX_BYTES
            while (left > 0) {
                val n = s.read(buf, 0, minOf(buf.size, left))
                if (n < 0) break
                left -= n
            }
            s.close()
        }
    }

    /** 取ってきた中身が PNG で、長い辺が上限以内か（大きさだけ先に読んで確かめる） */
    private fun isPngWithin(bytes: ByteArray, maxSide: Int): Boolean {
        val o = android.graphics.BitmapFactory.Options().apply { inJustDecodeBounds = true }
        android.graphics.BitmapFactory.decodeByteArray(bytes, 0, bytes.size, o)
        return o.outMimeType == "image/png" && o.outWidth > 0 && maxOf(o.outWidth, o.outHeight) <= maxSide
    }

    /** 本物の PNG にして保存する（3D のメニュー（Godot）は拡張子どおりの形式でないと読めないため、WebP・JPEG も PNG に直す） */
    fun savePng(bytes: ByteArray, out: File): Boolean = runCatching {
        // 既に PNG で上限内なら、デコードと再圧縮をせずそのまま保存する（保存される中身は全く同じ）
        if (isPngWithin(bytes, 720)) {
            out.parentFile?.mkdirs()
            val tmp = File(out.path + "." + Thread.currentThread().id + ".tmp")
            tmp.writeBytes(bytes)
            return@runCatching tmp.renameTo(out) || run { out.delete(); tmp.renameTo(out) }
        }
        // 寸法だけ先に読み、間引いてからデコードする（原寸デコードは、大寸法の
        // 画像でメモリ確保に失敗し得るため。ShellImport の decodeLimited と同じ作法）
        val o = android.graphics.BitmapFactory.Options().apply { inJustDecodeBounds = true }
        android.graphics.BitmapFactory.decodeByteArray(bytes, 0, bytes.size, o)
        var sample = 1
        while (o.outWidth > 0 && maxOf(o.outWidth, o.outHeight) / (sample * 2) >= 720) sample *= 2
        val src = android.graphics.BitmapFactory.decodeByteArray(bytes, 0, bytes.size, android.graphics.BitmapFactory.Options().apply { inSampleSize = sample }) ?: return false
        // 表示に十分な大きさ（長い辺 720）まで小さくしておく（一覧・棚で読むのが速くなり、表示のたびにかくつかない）
        val big = maxOf(src.width, src.height)
        val bmp = if (big > 720) android.graphics.Bitmap.createScaledBitmap(src, src.width * 720 / big, src.height * 720 / big, true).also { src.recycle() } else src
        out.parentFile?.mkdirs()
        val tmp = File(out.path + "." + Thread.currentThread().id + ".tmp")
        // バッファを挟む（共有ストレージ（FUSE 経由）では、バッファ無しの
        // 書き込みは回数分だけ経由の費用が乗る。書かれる中身は同じ）
        java.io.BufferedOutputStream(tmp.outputStream()).use { bmp.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, it) }
        bmp.recycle()
        tmp.renameTo(out) || run { out.delete(); tmp.renameTo(out) }
    }.getOrDefault(false)

    /** PNG・JPEG・WebP か（エラーの HTML を画像として保存しない） */
    private fun looksLikeImage(d: ByteArray): Boolean {
        if (d.size < 12) return false
        val png = d[0] == 0x89.toByte() && d[1] == 0x50.toByte() && d[2] == 0x4E.toByte() && d[3] == 0x47.toByte()
        val jpg = d[0] == 0xFF.toByte() && d[1] == 0xD8.toByte()
        val webp = String(d, 0, 4, Charsets.US_ASCII) == "RIFF" && String(d, 8, 4, Charsets.US_ASCII) == "WEBP"
        return png || jpg || webp
    }
}
