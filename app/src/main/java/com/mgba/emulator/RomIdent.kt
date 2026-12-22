package com.mgba.emulator

import android.content.Context
import org.json.JSONObject
import java.io.File
import java.io.InputStream
import java.net.HttpURLConnection
import java.net.URL
import java.util.Locale

/**
 * ROM がどのソフトかを見分ける（ボックスアート・ラベルを正しく探すため）。
 *   索引は assets/rom_names.json（libretro-database の No-Intro の DAT から、週に 1 回 GitHub Actions が作る）。
 *   見分け方（上から順に）：
 *     1. ROM の CRC32 → No-Intro の正しい名前（ファイル名が日本語・短い名前でも分かる）
 *     2. GBA：ヘッダーのゲームコード（例 BPEJ）→ 名前（改造した ROM でもコードは残っていることが多い）
 *     3. ファイル名・GB のヘッダーの題名を、索引の名前と言葉の重なりで比べる（地域は日本を先に）
 *   CRC32 は ROM ごとに覚えておく（大きい GBA の ROM を何度も読まない）。
 */
object RomIdent {
    private const val UPDATE_URL = "https://raw.githubusercontent.com/yyoossk/mgba-android/main/app/src/main/assets/rom_names.json"
    private const val WEEK = 7L * 24 * 3600 * 1000

    private class Index(val names: List<String>, val plat: IntArray, val crc: Map<String, Int>, val code: Map<String, Int>,
                        val tokens: List<Set<String>>)

    @Volatile private var index: Index? = null
    private var checkedAt = 0L

    private fun cacheFile(context: Context) = File(context.filesDir, "rom_names.json")

    @Synchronized
    private fun index(context: Context): Index? {
        val f = cacheFile(context)
        val now = System.currentTimeMillis()
        if (now - checkedAt > 3600 * 1000 && (!f.exists() || now - f.lastModified() > WEEK)) {
            checkedAt = now
            runCatching { download(UPDATE_URL) }.getOrNull()?.let { bytes ->
                if (runCatching { JSONObject(String(bytes)).getJSONArray("names").length() > 0 }.getOrDefault(false)) {
                    f.writeBytes(bytes)
                    index = null
                }
            }
        }
        index?.let { return it }
        val text = runCatching { if (f.exists()) f.readText() else null }.getOrNull()
            ?: runCatching { context.assets.open("rom_names.json").use { String(it.readBytes()) } }.getOrNull()
            ?: return null
        return runCatching { parse(text) }.getOrNull()?.also { index = it }
    }

    private fun parse(text: String): Index {
        val o = JSONObject(text)
        val na = o.getJSONArray("names")
        val names = List(na.length()) { na.getString(it) }
        val plat = IntArray(names.size) { -1 }
        val crc = HashMap<String, Int>()
        o.optJSONObject("crc")?.let { c ->
            val it = c.keys()
            while (it.hasNext()) {
                val k = it.next()
                val a = c.getJSONArray(k)
                val i = a.getInt(1)
                crc[k] = i
                if (i in plat.indices) plat[i] = a.getInt(0)
            }
        }
        val code = HashMap<String, Int>()
        o.optJSONObject("code")?.let { c ->
            val it = c.keys()
            while (it.hasNext()) { val k = it.next(); code[k] = c.getInt(k); if (plat.getOrNull(code[k]!!) == -1) plat[code[k]!!] = 0 }
        }
        return Index(names, plat, crc, code, names.map { words(it) })
    }

    /** 名前を言葉に分ける（（地域）などは外す。英数字だけ・小文字） */
    private fun words(s: String): Set<String> =
        s.replace(Regex("\\([^)]*\\)|\\[[^\\]]*\\]"), " ")
            .replace("&", " and ").replace("'", "")
            .lowercase(Locale.ROOT)
            .split(Regex("[^a-z0-9]+"))
            .filter { it.isNotEmpty() && it !in setOf("the", "of", "a", "version", "rev", "v") }
            .toSet()

    /**
     * ファイル名の変更（RomRename）に合わせて、CRC の控えのキー（"<名前>|<大きさと日時とヘッダーの印>"）を
     * 旧名から新名へ付け替える。付け替えはファイルの更新日時を変えないので、印はそのまま合う
     */
    fun renameCache(context: Context, oldName: String, newName: String) {
        if (oldName == newName) return
        val p = context.getSharedPreferences("rom_crc", Context.MODE_PRIVATE)
        val e = p.edit()
        var touched = false
        for (k in p.all.keys) {
            if (!k.startsWith(oldName + "|")) continue
            val v = p.getString(k, null) ?: continue
            e.remove(k)
            e.putString(newName + k.removePrefix(oldName), v)
            touched = true
        }
        if (touched) e.apply()
    }

    /** ROM の CRC32（覚えておく。名前・大きさ・更新日時が同じなら読み直さない） */
    fun crc(context: Context, e: RomStore.RomEntry): String? {
        val p = context.getSharedPreferences("rom_crc", Context.MODE_PRIVATE)
        val f = e.file
        // 印にはヘッダー（先頭 0x150 バイト）の指紋も入れる。大きさと更新日時が同じまま
        // 中身だけ別のゲームに入れ替わったファイルがあると、古い CRC が返り続けて
        // その先の照合が全部別のゲームとして当たってしまうため。ヘッダーが読めない
        // ときは従来の印の形にする
        val fp = header(context, e)?.let { h ->
            String.format(Locale.US, "%08X", java.util.zip.CRC32().apply { update(h) }.value)
        } ?: ""
        val stamp = if (f != null) "${f.length()}_${f.lastModified()}_$fp" else e.uri?.let { "u" + Folders.fileSize(context, it) + "_" + fp } ?: return null
        val key = e.name + "|" + stamp
        p.getString(key, null)?.let { return it }
        val c = runCatching {
            val input: InputStream = f?.inputStream() ?: e.uri?.let { context.contentResolver.openInputStream(it) } ?: return null
            val crc = java.util.zip.CRC32()
            input.use { s -> val buf = ByteArray(1 shl 16); while (true) { val n = s.read(buf); if (n <= 0) break; crc.update(buf, 0, n) } }
            String.format(Locale.US, "%08X", crc.value)
        }.getOrNull() ?: return null
        p.edit().putString(key, c).apply()
        return c
    }

    private fun header(context: Context, e: RomStore.RomEntry): ByteArray? = runCatching {
        val input: InputStream = e.file?.inputStream() ?: e.uri?.let { context.contentResolver.openInputStream(it) } ?: return null
        val head = ByteArray(0x150)
        input.use { var off = 0; while (off < head.size) { val n = it.read(head, off, head.size - off); if (n <= 0) break; off += n } }
        head
    }.getOrNull()

    /** CRC32 でぴったり合ったときだけ、その正しい名前 */
    fun exactName(context: Context, e: RomStore.RomEntry): String? {
        val idx = index(context) ?: return null
        return crc(context, e)?.let { idx.crc[it] }?.let { idx.names[it] }
    }

    /** どのソフトか（No-Intro の名前）。分からなければ null（裏のスレッドで呼ぶ） */
    fun identify(context: Context, e: RomStore.RomEntry): String? {
        val idx = index(context) ?: return null
        crc(context, e)?.let { c -> idx.crc[c]?.let { return idx.names[it] } }
        val head = header(context, e)
        val platform = Library.platformOf(RomStore(context), e) // 0 = GBA、1 = GBC、2 = GB
        if (platform == 0 && head != null) {
            val code = String(head, 0xAC, 4, Charsets.US_ASCII)
            if (code.all { it in 'A'..'Z' || it in '0'..'9' }) idx.code[code]?.let { return idx.names[it] }
        }
        // 言葉の重なりで探す：ファイル名と、GB のヘッダーの題名
        val japan = (head != null && platform != 0 && head[0x14A].toInt() == 0) ||
            (head != null && platform == 0 && head[0xAF].toInt().toChar() == 'J') ||
            context.resources.configuration.locales[0].language == "ja"
        // （言葉, ヘッダーの題名か）。ヘッダーの題名は 15〜16 文字で切れているので、題名の言葉がすべて名前に入っていればよい
        val queries = ArrayList<Pair<Set<String>, Boolean>>()
        queries += words(e.nameWithoutExtension) to false
        if (head != null && platform != 0) {
            val t = String(head, 0x134, 16, Charsets.ISO_8859_1).takeWhile { it.code in 0x20..0x7E }.trim()
            if (t.length >= 3) queries += words(t) to true
        }
        var best = -1
        var bestScore = 0.0
        for ((q, isTitle) in queries) {
            if (q.isEmpty()) continue
            val qDigits = q.filter { it.all { c -> c.isDigit() } }.toSet()
            for (i in idx.names.indices) {
                val pl = idx.plat[i]
                // GB と GBC は行き来がある（両対応のソフト）ので、GBA とだけ分ける
                if ((platform == 0) != (pl == 0) && pl != -1) continue
                val w = idx.tokens[i]
                if (w.isEmpty()) continue
                // 番号（数字の言葉の組）が違う候補は別のゲームとして外す。
                // ここで決めた名前は、その先の全ての照合（libretro・置き場・geon の題名引き）で
                // 「正しい名前」として使われるため、緩く当てると別のゲームの画像が
                // 完全一致で保存されてしまう（番号違い・部分一致の取り違えがその経路）
                if (w.filter { it.all { c -> c.isDigit() } }.toSet() != qDigits) continue
                val inter = q.count { it in w }
                if (inter == 0) continue
                val jac = inter.toDouble() / (q.size + w.size - inter)
                // ファイル名の照合は、箱の緩い照合（BoxArt の bestMatch）と同じ 0.75 まで上げる。
                // ヘッダーの題名は、題名の言葉が全部そろうときだけ候補にする
                // （一部の言葉だけでは、別のゲームの名前にも当たってしまうため）
                if (isTitle) { if (inter < q.size) continue } else if (jac < 0.75) continue
                var score = if (isTitle) (inter.toDouble() / q.size) * 0.6 + jac * 0.4 else jac
                val n = idx.names[i]
                if (japan && n.contains("Japan")) score += 0.05
                if (n.contains("(Beta") || n.contains("(Proto") || n.contains("(Demo") || n.contains("(Sample")) score -= 0.1
                if (score > bestScore) { bestScore = score; best = i }
            }
        }
        return if (best >= 0 && bestScore >= 0.5) idx.names[best] else null
    }

    /** 見分け方を良くしたので、前に「見つからなかった」として探すのをやめていたボックスアート・ラベルを 1 回だけ探し直す */
    fun resetMissOnce(context: Context, store: RomStore) {
        val p = context.getSharedPreferences("rom_crc", Context.MODE_PRIVATE)
        if (p.getBoolean("identRetry4", false)) return
        store.thumbFile("x").parentFile?.listFiles { f -> f.name.endsWith(".box.none") || f.name.endsWith(".label.none") }?.forEach { it.delete() }
        p.edit().putBoolean("identRetry4", true).apply()
    }

    /** 日本のソフトか（GB・GBC：ヘッダーの仕向け地が 0、GBA：ゲームのコードの 4 文字目が J）。分からなければ null */
    fun isJapan(context: Context, e: RomStore.RomEntry): Boolean? {
        val head = header(context, e) ?: return null
        return if (Library.platformOf(RomStore(context), e) == 0) head[0xAF].toInt().toChar() == 'J' else head[0x14A].toInt() == 0
    }

    /** GB・GBC のヘッダーの題名（英字。日本のソフトも多くは海外版と同じ英字の題名が入っている。例：ポケットモンスター ピカチュウ ＝ POKEMON YELLOW） */
    fun headerTitle(context: Context, e: RomStore.RomEntry): String? {
        if (Library.platformOf(RomStore(context), e) == 0) return null
        val head = header(context, e) ?: return null
        val t = String(head, 0x134, 16, Charsets.ISO_8859_1).takeWhile { it.code in 0x20..0x7E }.trim()
        return t.takeIf { it.length >= 3 }
    }

    /** 同じソフトのほかの地域の名前（画像が無いとき、ほかの地域の画像で代わりにする） */
    fun otherRegions(context: Context, name: String): List<String> {
        val idx = index(context) ?: return emptyList()
        val base = name.substringBefore(" (").trim()
        if (base.isEmpty()) return emptyList()
        return idx.names.filter { it != name && it.substringBefore(" (").trim() == base && !it.contains("(Beta") && !it.contains("(Proto") }
            .sortedBy { if (it.contains("Japan")) 0 else if (it.contains("USA")) 1 else 2 }
            .take(4)
    }

    private fun download(url: String): ByteArray? {
        val c = URL(url).openConnection() as HttpURLConnection
        c.connectTimeout = 8000
        c.readTimeout = 30000
        c.setRequestProperty("User-Agent", "mGBA-for-Android")
        return try {
            // 索引は大きくても 32MB を超えない。際限なく読み続けて落ちないよう上限を付ける
            if (c.responseCode != 200) null else c.inputStream.use { s ->
                val out = java.io.ByteArrayOutputStream()
                val buf = ByteArray(64 * 1024)
                while (true) {
                    val n = s.read(buf)
                    if (n < 0) break
                    out.write(buf, 0, n)
                    if (out.size() > 32 * 1024 * 1024) return null
                }
                out.toByteArray()
            }
        } finally {
            c.disconnect()
        }
    }
}
