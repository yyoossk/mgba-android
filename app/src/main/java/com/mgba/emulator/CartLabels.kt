package com.mgba.emulator

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import org.json.JSONObject
import java.io.File
import java.io.InputStream
import java.net.HttpURLConnection
import java.net.URL

/**
 * カートリッジのラベルの画像を取ってくる（カートリッジ表示に使う）。
 *   画像は geon さんの「Game Boy labels」（https://github.com/geon/gameboy-cartridge-labels ）。
 *   実物のカートリッジの写真から、ラベルを真正面から見た画像に作り直したもの。
 *   索引（型番 → 画像）は assets/cart_labels.json。週に 1 回 GitHub Actions が作り直し、アプリも週に 1 回取り直す。
 *
 *   照らし合わせ方：
 *     GB / GBC … ROM の CRC32 → 型番 → ラベル（索引の crc の表。libretro-database の型番の DAT から作る）
 *                それで無ければヘッダーのゲームコード（新しいソフト）→ ゲーム名（No-Intro の名前・ファイル名）
 *     GBA      … ヘッダーのゲームコード（0xAC〜）→ 型番 AGB-xxxx。無ければ CRC32 → ゲーム名
 *   画像は AVIF なので、表示できるのは Android 12 以上（それより前はボックスアートのまま）。
 */
object CartLabels {
    private const val UPDATE_URL = "https://raw.githubusercontent.com/yyoossk/mgba-android/main/app/src/main/assets/cart_labels.json"
    private const val WEEK = 7L * 24 * 3600 * 1000

    private class Label(val release: String, val region: String, val title: String, val image: String)

    private class Index(val base: String, val byRelease: Map<String, List<Label>>, val byTitle: Map<String, List<Label>>, val byCrc: Map<String, Label>)

    private var index: Index? = null
    private var checkedAt = 0L

    private fun cacheFile(context: Context) = File(context.filesDir, "cart_labels.json")

    /** 索引を読む（手元に新しいものがあればそれ、無ければアプリに入っているもの） */
    @Synchronized
    private fun index(context: Context): Index? {
        val f = cacheFile(context)
        // 週に 1 回、新しい索引を取り直す
        val now = System.currentTimeMillis()
        if (now - checkedAt > 3600 * 1000 && (!f.exists() || now - f.lastModified() > WEEK)) {
            checkedAt = now
            runCatching { download(UPDATE_URL, 30000) }.getOrNull()?.let { bytes ->
                if (runCatching { JSONObject(String(bytes)).getJSONArray("labels").length() > 0 }.getOrDefault(false)) {
                    f.writeBytes(bytes)
                    index = null
                }
            }
        }
        index?.let { return it }
        // 前の形（crc の表が無い）の索引を持っていたら、アプリに入っているほうを使う
        val text = runCatching { if (f.exists()) f.readText().takeIf { it.contains("\"crc\"") } else null }.getOrNull()
            ?: runCatching { context.assets.open("cart_labels.json").use { String(it.readBytes()) } }.getOrNull()
            ?: return null
        return runCatching { parse(text) }.getOrNull()?.also { index = it }
    }

    private fun parse(text: String): Index {
        val o = JSONObject(text)
        val arr = o.getJSONArray("labels")
        val byRelease = HashMap<String, MutableList<Label>>()
        val byTitle = HashMap<String, MutableList<Label>>()
        val all = ArrayList<Label>(arr.length())
        for (i in 0 until arr.length()) {
            val j = arr.getJSONObject(i)
            val l = Label(j.optString("r"), j.optString("g"), j.optString("t"), j.optString("i"))
            all += l
            byRelease.getOrPut(l.release) { ArrayList() } += l
            val key = norm(l.title)
            if (key.isNotEmpty()) byTitle.getOrPut(key) { ArrayList() } += l
        }
        // ROM の CRC32 → ラベル（libretro-database の型番の表から作ったもの）
        val byCrc = HashMap<String, Label>()
        o.optJSONObject("crc")?.let { c ->
            val it = c.keys()
            while (it.hasNext()) { val k = it.next(); all.getOrNull(c.optInt(k, -1))?.let { l -> byCrc[k] = l } }
        }
        return Index(o.optString("base", "https://geon.github.io/gameboy-cartridge-labels/"), byRelease, byTitle, byCrc)
    }

    /** 名前を比べやすい形に：（地域）などを外し、英数字だけ小文字で */
    private fun norm(s: String): String = s.replace(Regex("\\([^)]*\\)|\\[[^\\]]*\\]"), " ")
        .replace("&", "and").lowercase()
        .replace(Regex("^the\\s+|,\\s*the\\b"), " ")
        .filter { it.isLetterOrDigit() && it.code < 128 }

    /** ROM の先頭（ヘッダー）を読む */
    private fun header(context: Context, e: RomStore.RomEntry): ByteArray? = runCatching {
        val input: InputStream = e.file?.inputStream() ?: e.uri?.let { context.contentResolver.openInputStream(it) } ?: return null
        val head = ByteArray(0x150)
        input.use { var off = 0; while (off < head.size) { val n = it.read(head, off, head.size - off); if (n <= 0) break; off += n } }
        head
    }.getOrNull()

    private fun code(head: ByteArray, from: Int): String? {
        val s = String(head, from, 4, Charsets.US_ASCII)
        return if (s.all { it in 'A'..'Z' || it in '0'..'9' }) s else null
    }

    /** どの地域のラベルを先に使うか */
    private fun regionOrder(context: Context, e: RomStore.RomEntry, name: String?, head: ByteArray?, gba: Boolean): List<String> {
        val out = LinkedHashSet<String>()
        val tags = mapOf("japan" to "JPN", "usa" to "USA", "europe" to "EUR", "germany" to "NOE", "france" to "FAH",
            "spain" to "ESP", "italy" to "ITA", "uk" to "UKV", "australia" to "AUS", "korea" to "KOR")
        for (n in listOfNotNull(name, e.nameWithoutExtension)) {
            Regex("\\(([^)]*)\\)").findAll(n).forEach { m ->
                m.groupValues[1].split(',').forEach { t -> tags[t.trim().lowercase()]?.let { out += it } }
            }
        }
        if (head != null && !gba && head[0x14A].toInt() == 0) out += "JPN"
        if (context.resources.configuration.locales[0].language == "ja") out += "JPN"
        out += listOf("USA", "EUR", "JPN", "")
        return out.toList()
    }

    private fun pickRegion(list: List<Label>, regions: List<String>): Label? {
        for (r in regions) list.firstOrNull { it.region == r }?.let { return it }
        return list.firstOrNull()
    }

    /** ROM の CRC32 */
    private fun crcOf(context: Context, e: RomStore.RomEntry): String? = runCatching {
        val input: InputStream = e.file?.inputStream() ?: e.uri?.let { context.contentResolver.openInputStream(it) } ?: return null
        val crc = java.util.zip.CRC32()
        input.use { s -> val buf = ByteArray(1 shl 16); while (true) { val n = s.read(buf); if (n <= 0) break; crc.update(buf, 0, n) } }
        String.format(java.util.Locale.US, "%08X", crc.value)
    }.getOrNull()

    /** ROM に合うラベルの画像の URL（見つからなければ null） */
    fun findUrl(context: Context, e: RomStore.RomEntry, datName: String?): String? {
        val idx = index(context) ?: return null
        val head = header(context, e)
        val gba = Library.platformOf(e) == 0
        // GB・GBC はまず CRC32 から、どのソフトかを決めてそのラベルへ（ファイル名が何でも見つかる）
        if (!gba) crcOf(context, e)?.let { c -> idx.byCrc[c]?.let { return idx.base + it.image } }
        val regions = regionOrder(context, e, datName, head, gba)
        val byCode: Label? = if (gba) {
            head?.let { code(it, 0xAC) }?.let { c -> idx.byRelease["AGB-$c"]?.let { pickRegion(it, regions) } }
        } else {
            // 新しい GB・GBC のソフトはヘッダーにゲームコードがある（新しいメーカーコード 0x33 のとき）
            val c = head?.takeIf { (it[0x14B].toInt() and 0xFF) == 0x33 }?.let { code(it, 0x13F) }
            c?.let { (idx.byRelease["CGB-$it"] ?: idx.byRelease["DMG-$it"])?.let { l -> pickRegion(l, regions) } }
        }
        // GBA は ヘッダーのゲームコード → CRC32 の順（GBA の ROM は大きいので CRC は後で）
        val label: Label? = byCode ?: (if (gba) crcOf(context, e)?.let { idx.byCrc[it] } else null) ?: run {
            // ゲーム名で探す（No-Intro の名前 → ファイル名）
            val prefix = if (gba) "AGB" else null
            for (n in listOfNotNull(datName, e.nameWithoutExtension)) {
                val list = idx.byTitle[norm(n)]?.filter { prefix == null || it.release.startsWith(prefix) }
                    ?.filter { gba || !it.release.startsWith("AGB") }
                if (!list.isNullOrEmpty()) return@run pickRegion(list, regions)
            }
            null
        }
        return label?.let { idx.base + it.image }
    }

    private fun missFile(store: RomStore, romName: String) = File(store.thumbFile(romName).parentFile, store.saveKey(romName) + ".label.none")

    /** 自動で探しに行くか：まだ無くて、最近（7日以内）探して見つからなかったのでもない */
    fun shouldTry(store: RomStore, romName: String): Boolean {
        if (BoxArt.labelFile(store, romName).exists()) return false
        val m = missFile(store, romName)
        return !m.exists() || System.currentTimeMillis() - m.lastModified() > WEEK
    }

    /** ラベルを取ってきて保存する（裏のスレッドで呼ぶ）。取れたら true */
    fun fetch(context: Context, store: RomStore, e: RomStore.RomEntry): Boolean {
        val out = BoxArt.labelFile(store, e.name)
        if (out.exists()) return true
        val ok = runCatching {
            val url = findUrl(context, e, BoxArt.datName(context, e)) ?: return@runCatching false
            val bytes = download(url, 20000) ?: return@runCatching false
            // AVIF を読んで PNG で保存（Android 12 より前は読めない）
            val bmp = BitmapFactory.decodeByteArray(bytes, 0, bytes.size) ?: return@runCatching false
            out.parentFile?.mkdirs()
            val tmp = File(out.path + ".tmp")
            tmp.outputStream().use { bmp.compress(Bitmap.CompressFormat.PNG, 100, it) }
            tmp.renameTo(out)
        }.getOrDefault(false)
        val miss = missFile(store, e.name)
        if (ok) miss.delete() else runCatching { miss.parentFile?.mkdirs(); miss.writeText(""); miss.setLastModified(System.currentTimeMillis()) }
        return ok
    }

    private fun download(url: String, readTimeout: Int): ByteArray? {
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
