package com.mgba.emulator

import android.content.Context
import android.graphics.BitmapFactory
import org.json.JSONObject
import java.io.File
import java.io.InputStream
import java.net.HttpURLConnection
import java.net.URL
import java.util.Locale
import java.util.zip.CRC32

/**
 * ScreenScraper の画像集（GitHub の ss-media-gb / ss-media-gbc / ss-media-gba）から、ゲームの画像を取ってくる。
 *   画像集は mgba-android の .github/workflows/ss-media.yml が毎日自動で増やす。
 *   index.json：crc（ROM の CRC32 → ゲーム番号）・names（No-Intro の名前 → ゲーム番号）・games（ゲーム番号 → 名前と画像の一覧）
 *   画像：media/<ゲーム番号>/<種類>_<地域>.webp
 */
object SsMedia {
    const val OWNER = "yyoossk"
    private const val INDEX_MAX_AGE = 3L * 24 * 3600 * 1000 // 索引は 3 日ごとに取り直す

    fun repo(platform: Int) = OWNER + "/ss-media-" + when (platform) { 0 -> "gba"; 1 -> "gbc"; else -> "gb" }
    private fun raw(platform: Int) = "https://raw.githubusercontent.com/" + repo(platform) + "/main/"

    class Game(val id: String, val name: String, val files: List<String>)

    /** 1 枚の画像（種類と地域） */
    class Media(val game: Game, val file: String) {
        val type: String get() = file.substringBeforeLast('.').substringBeforeLast('_').let { t ->
            // ss_wor_2.webp のように同じ種類が 2 枚以上あるとき
            if (file.substringBeforeLast('.').substringAfterLast('_').all { it.isDigit() }) t.substringBeforeLast('_') else t
        }
        val region: String get() {
            val parts = file.substringBeforeLast('.').split('_')
            return if (parts.size >= 3 && parts.last().all { it.isDigit() }) parts[parts.size - 2] else parts.last()
        }
    }

    private class Index(val crc: Map<String, String>, val names: Map<String, String>, val games: Map<String, Game>)

    private val loaded = HashMap<Int, Index>()
    private val failedAt = HashMap<Int, Long>()

    private fun cacheFile(context: Context, platform: Int) = File(context.filesDir, "ssmedia/index_$platform.json")

    /** 索引を読む（古ければネットから取り直す。取れなければ手元のもの） */
    @Synchronized
    private fun index(context: Context, platform: Int): Index? {
        val f = cacheFile(context, platform)
        val fresh = f.exists() && System.currentTimeMillis() - f.lastModified() < INDEX_MAX_AGE
        loaded[platform]?.let { if (fresh) return it }
        val recentlyFailed = System.currentTimeMillis() - (failedAt[platform] ?: 0L) < 10 * 60 * 1000
        if (!fresh && !recentlyFailed) {
            val bytes = runCatching { download(raw(platform) + "index.json", 60000) }.getOrNull()
            if (bytes != null && bytes.isNotEmpty()) {
                f.parentFile?.mkdirs()
                f.writeBytes(bytes)
                loaded.remove(platform)
            } else {
                failedAt[platform] = System.currentTimeMillis()
            }
        }
        loaded[platform]?.let { return it }
        if (!f.exists()) return null
        val idx = runCatching { parse(f.readText()) }.getOrNull() ?: return null
        loaded[platform] = idx
        return idx
    }

    private fun parse(text: String): Index {
        val o = JSONObject(text)
        fun strMap(key: String): Map<String, String> {
            val m = HashMap<String, String>()
            val j = o.optJSONObject(key) ?: return m
            val it = j.keys()
            while (it.hasNext()) { val k = it.next(); m[k] = j.get(k).toString() }
            return m
        }
        val games = HashMap<String, Game>()
        o.optJSONObject("games")?.let { g ->
            val it = g.keys()
            while (it.hasNext()) {
                val id = it.next()
                val e = g.getJSONObject(id)
                val arr = e.optJSONArray("m")
                val files = ArrayList<String>()
                if (arr != null) for (i in 0 until arr.length()) files += arr.getString(i)
                games[id] = Game(id, e.optString("n"), files)
            }
        }
        return Index(strMap("crc"), strMap("names"), games)
    }

    /** 索引を次に使うときに取り直す */
    @Synchronized
    fun forgetIndex(context: Context) {
        loaded.clear()
        failedAt.clear()
        for (p in 0..2) cacheFile(context, p).delete()
    }

    /** ROM の CRC32（ファイルでも、フォルダから選んだ ROM でも） */
    fun crcOf(context: Context, e: RomStore.RomEntry): String? {
        val input: InputStream = e.file?.inputStream() ?: e.uri?.let { context.contentResolver.openInputStream(it) } ?: return null
        val crc = CRC32()
        input.use { s ->
            val buf = ByteArray(1 shl 16)
            while (true) { val n = s.read(buf); if (n <= 0) break; crc.update(buf, 0, n) }
        }
        return String.format(Locale.US, "%08X", crc.value)
    }

    /** ROM のヘッダーに書いてある地域（GBA：ゲームコードの 4 文字目、GB：仕向け地） */
    private fun headerRegion(context: Context, e: RomStore.RomEntry): String? = runCatching {
        val input = e.file?.inputStream() ?: e.uri?.let { context.contentResolver.openInputStream(it) } ?: return null
        val head = ByteArray(0x150)
        input.use { var off = 0; while (off < head.size) { val n = it.read(head, off, head.size - off); if (n <= 0) break; off += n } }
        if (Library.platformOf(e) == 0) when (head[0xAF].toInt().toChar()) {
            'J' -> "jp"; 'E' -> "us"; 'P' -> "eu"; 'D' -> "de"; 'F' -> "fr"; 'I' -> "it"; 'S' -> "sp"; 'K' -> "kr"; 'C' -> "cn"; else -> null
        } else if (head[0x14A].toInt() == 0) "jp" else null
    }.getOrNull()

    private val TAGS = mapOf(
        "japan" to "jp", "usa" to "us", "europe" to "eu", "world" to "wor", "korea" to "kr", "france" to "fr",
        "germany" to "de", "spain" to "sp", "italy" to "it", "netherlands" to "nl", "sweden" to "se", "brazil" to "br",
        "australia" to "au", "china" to "cn", "taiwan" to "tw", "uk" to "uk", "canada" to "ca", "asia" to "asi",
    )

    /** どの地域の画像を先に使うか：ROM 名の（Japan）など → ヘッダー → 端末の言語 → 全世界 */
    fun regionOrder(context: Context, e: RomStore.RomEntry, name: String?): List<String> {
        val out = LinkedHashSet<String>()
        for (n in listOfNotNull(name, e.nameWithoutExtension)) {
            Regex("\\(([^)]*)\\)").findAll(n).forEach { m ->
                m.groupValues[1].split(',').forEach { t -> TAGS[t.trim().lowercase()]?.let { out += it } }
            }
        }
        headerRegion(context, e)?.let { out += it }
        val loc = context.resources.configuration.locales[0]
        out += when (loc.language) {
            "ja" -> listOf("jp")
            "ko" -> listOf("kr")
            "zh" -> if (loc.country in setOf("TW", "HK", "MO")) listOf("tw", "cn") else listOf("cn", "tw")
            "en" -> if (loc.country == "US" || loc.country == "CA") listOf("us") else listOf("uk", "eu", "us")
            "de" -> listOf("de", "eu"); "fr" -> listOf("fr", "eu"); "es" -> listOf("sp", "eu"); "it" -> listOf("it", "eu")
            "pt" -> listOf("br", "eu"); "nl" -> listOf("nl", "eu")
            else -> listOf("eu")
        }
        out += listOf("wor", "ss", "us", "eu", "jp", "all")
        return out.toList()
    }

    /** ROM に合うゲームを探す（CRC → No-Intro の名前 → ファイル名） */
    fun findGame(context: Context, e: RomStore.RomEntry, datName: String? = null): Game? {
        val platform = Library.platformOf(e)
        val idx = index(context, platform) ?: return null
        val crc = runCatching { crcOf(context, e) }.getOrNull()
        val id = crc?.let { idx.crc[it] }
            ?: datName?.let { idx.names[it] }
            ?: idx.names[e.nameWithoutExtension]
            ?: return null
        return idx.games[id]
    }

    /** 種類（例 box-2D）の画像のうち、地域の順番でいちばん合うもの */
    fun pick(game: Game, type: String, regions: List<String>): Media? {
        val all = game.files.map { Media(game, it) }.filter { it.type == type }
        if (all.isEmpty()) return null
        for (r in regions) all.firstOrNull { it.region == r }?.let { return it }
        return all.first()
    }

    fun url(platform: Int, m: Media) = raw(platform) + "media/" + m.game.id + "/" + m.file

    /** 画像を取ってきて保存する。取れたら true */
    fun save(platform: Int, m: Media, out: File): Boolean {
        val bytes = runCatching { download(url(platform, m), 20000) }.getOrNull() ?: return false
        val o = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size, o)
        if (o.outWidth <= 0) return false
        out.parentFile?.mkdirs()
        val tmp = File(out.path + ".tmp")
        tmp.writeBytes(bytes)
        return tmp.renameTo(out)
    }

    /** 画面に出す名前（種類） */
    fun typeLabel(context: Context, type: String): String {
        val keys = context.resources.getStringArray(R.array.ss_type_keys)
        val names = context.resources.getStringArray(R.array.ss_type_names)
        val i = keys.indexOf(type)
        return if (i >= 0 && i < names.size) names[i] else type
    }

    /** 画面に出す名前（地域） */
    fun regionLabel(context: Context, region: String): String {
        val keys = context.resources.getStringArray(R.array.ss_region_keys)
        val names = context.resources.getStringArray(R.array.ss_region_names)
        val i = keys.indexOf(region)
        return if (i >= 0 && i < names.size) names[i] else region
    }

    fun download(url: String, readTimeout: Int): ByteArray? {
        val c = URL(url).openConnection() as HttpURLConnection
        c.connectTimeout = 8000
        c.readTimeout = readTimeout
        c.setRequestProperty("User-Agent", "mGBA-for-Android")
        return try {
            if (c.responseCode != 200) null else c.inputStream.use { it.readBytes() }
        } finally {
            c.disconnect()
        }
    }
}
