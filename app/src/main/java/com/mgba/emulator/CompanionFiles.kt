package com.mgba.emulator

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.util.Locale
import java.util.zip.CRC32

/**
 * 下画面コンパニオンの外部ファイル（GBA DS 型のプロファイル / GBADuo 型のパック）の
 * 索引・ダウンロード・照合・キャッシュ。置き場所は GitHub リポジトリ
 * yyoossk/mgba-companions（種類別 → 国別のフォルダ構成）。
 * 取得の流儀はボックスアート/ラベルと同じ: 索引を週1で取り直し、
 * ゲームコード → CRC32 の順に照合し、filesDir にキャッシュする。
 * 解決結果は ROM ごとに filesDir/companion/rom/<saveKey>/ へ置き、
 * パネルや設定画面はその有無だけを見て項目を出すかどうか決める。
 */
object CompanionFiles {
    const val REPO_RAW = "https://raw.githubusercontent.com/yyoossk/mgba-companions/main/"
    private const val WEEK = 7L * 24 * 3600 * 1000
    private const val DAY = 24L * 3600 * 1000

    fun baseDir(context: Context) = File(context.filesDir, "companion")
    private fun indexDir(context: Context) = File(baseDir(context), "index").apply { mkdirs() }
    fun romDir(context: Context, saveKey: String) = File(File(baseDir(context), "rom"), saveKey).apply { mkdirs() }

    fun hasMap(context: Context, saveKey: String): Boolean =
        File(romDir(context, saveKey), "map.json").isFile

    fun hasPack(context: Context, saveKey: String): Boolean =
        File(File(romDir(context, saveKey), "pack"), "manifest.json").isFile

    fun mapProfileJson(context: Context, saveKey: String): JSONObject? = runCatching {
        JSONObject(File(romDir(context, saveKey), "map.json").readText())
    }.getOrNull()

    fun packDir(context: Context, saveKey: String): File? =
        File(romDir(context, saveKey), "pack").takeIf { File(it, "manifest.json").isFile }

    fun packManifestJson(context: Context, saveKey: String): JSONObject? = runCatching {
        JSONObject(File(File(romDir(context, saveKey), "pack"), "manifest.json").readText())
    }.getOrNull()

    /** 地域の優先順（ラベルと同じ: 端末ロケールが日本語なら JP を先に） */
    private fun regionOrder(context: Context): List<String> {
        val ja = context.resources.configuration.locales[0].language == "ja"
        return if (ja) listOf("JP", "US", "EU") else listOf("US", "EU", "JP")
    }

    private fun download(url: String): ByteArray? = runCatching {
        val conn = URL(url).openConnection() as HttpURLConnection
        conn.connectTimeout = 8000
        conn.readTimeout = 15000
        conn.setRequestProperty("User-Agent", "mGBA-for-Android")
        conn.inputStream.use { s ->
            val out = java.io.ByteArrayOutputStream()
            val buf = ByteArray(1 shl 16)
            var total = 0
            while (true) {
                val n = s.read(buf)
                if (n <= 0) break
                total += n
                if (total > 32 * 1024 * 1024) return null
                out.write(buf, 0, n)
            }
            out.toByteArray()
        }
    }.getOrNull()

    /** 索引（gbads/index.json / gbduo/index.json）。週1で取り直す */
    private fun index(context: Context, kind: String): JSONObject? {
        val f = File(indexDir(context), "$kind.json")
        if (!f.exists() || System.currentTimeMillis() - f.lastModified() > WEEK) {
            download(REPO_RAW + kind + "/index.json")?.let { bytes ->
                runCatching { JSONObject(String(bytes)) }.getOrNull()?.let { f.writeBytes(bytes) }
            }
        }
        return runCatching { JSONObject(f.readText()) }.getOrNull()
    }

    /** ROM ヘッダーのゲームコード（GBA は 0xAC の4文字） */
    fun gameCode(context: Context, e: RomStore.RomEntry): String? = runCatching {
        val head = ByteArray(0xC0)
        val input = e.file?.inputStream() ?: e.uri?.let { context.contentResolver.openInputStream(it) } ?: return null
        val n = input.use { it.read(head) }
        if (n < 0xB0) return null
        val code = String(head, 0xAC, 4, Charsets.US_ASCII).trim { it <= ' ' || it == '\u0000' }
        code.takeIf { it.length == 4 && it.all { c -> c.isLetterOrDigit() } }
    }.getOrNull()

    /** ROM の CRC32（16進8桁・大文字）。ラベルと同じ流儀 */
    fun crcOf(context: Context, e: RomStore.RomEntry): String? = RomIdent.crc(context, e) ?: runCatching {
        val input = e.file?.inputStream() ?: e.uri?.let { context.contentResolver.openInputStream(it) } ?: return null
        val crc = CRC32()
        input.use { s ->
            val buf = ByteArray(1 shl 16)
            while (true) {
                val n = s.read(buf)
                if (n <= 0) break
                crc.update(buf, 0, n)
            }
        }
        String.format(Locale.US, "%08X", crc.value)
    }.getOrNull()

    private fun saveKey(context: Context, e: RomStore.RomEntry): String =
        GameConfig.gamePrefsName(RomStore(context), e.name)

    /**
     * この ROM 用のファイルを探して romDir へ置く（片方だけ見つかってもよい）。
     * ネットワークを使うので必ずバックグラウンドで呼ぶこと。
     * 24時間以内の解決済み（無しマーカー含む）はやり直さない。
     * @return 見つかった種類（"map" / "pack"）の集合
     */
    @Synchronized
    fun resolve(context: Context, e: RomStore.RomEntry, force: Boolean = false): Set<String> {
        val key = saveKey(context, e)
        val dir = romDir(context, key)
        val stamp = File(dir, "resolved.stamp")
        if (!force && stamp.exists() && System.currentTimeMillis() - stamp.lastModified() < DAY) {
            return foundKinds(context, key)
        }
        val code = gameCode(context, e)
        val found = mutableSetOf<String>()
        // --- GBA DS 型 ---
        if (code != null) resolveMap(context, dir, code)?.let { found += it }
        // --- GBADuo 型 ---
        resolvePack(context, dir, code, crcOf(context, e))?.let { found += it }
        runCatching { stamp.writeText(System.currentTimeMillis().toString()) }
        return found
    }

    fun foundKinds(context: Context, saveKey: String): Set<String> {
        val out = mutableSetOf<String>()
        if (hasMap(context, saveKey)) out += "map"
        if (hasPack(context, saveKey)) out += "pack"
        return out
    }

    /** GBA DS 型: 索引の codes で引き、地域別のスタブがあればそれを優先する */
    private fun resolveMap(context: Context, dir: File, code: String): String? {
        val idx = index(context, "gbads") ?: return null
        val profiles = idx.optJSONArray("profiles") ?: return null
        var entry: JSONObject? = null
        for (i in 0 until profiles.length()) {
            val p = profiles.optJSONObject(i) ?: continue
            val codes = p.optJSONArray("codes") ?: continue
            for (j in 0 until codes.length()) if (codes.optString(j) == code) entry = p
            if (entry != null) break
        }
        val base = entry?.optString("file")?.takeIf { it.isNotEmpty() } ?: return null
        val baseName = base.substringAfterLast('/')
        // 地域フォルダのスタブ（variantOf + memShift）を地域順に試す
        var memShift: Int? = null
        var basePath = base
        for (region in regionOrder(context)) {
            val stubPath = "$region/$baseName"
            if (stubPath == base) continue
            val bytes = download(REPO_RAW + "gbads/" + stubPath) ?: continue
            val stub = runCatching { JSONObject(String(bytes)) }.getOrNull() ?: continue
            memShift = stub.optInt("memShift", 0)
            stub.optString("variantOf").takeIf { it.isNotEmpty() }?.let { rel ->
                // variantOf はスタブからの相対パス（例 ../US/xxx.json）
                basePath = normalizeRel("gbads/$region/", rel).removePrefix("gbads/")
            }
            break
        }
        val bytes = download(REPO_RAW + "gbads/" + basePath) ?: return null
        val profile = runCatching { JSONObject(String(bytes)) }.getOrNull() ?: return null
        // ベース側の variants にも memShift がある（スタブが無い地域向け）
        if (memShift == null) {
            val variants = profile.optJSONArray("variants")
            if (variants != null) for (i in 0 until variants.length()) {
                val v = variants.optJSONObject(i) ?: continue
                if (v.optString("code") == code) memShift = v.optInt("memShift", 0)
            }
        }
        profile.put("__code", code)
        profile.put("__memShift", memShift ?: 0)
        File(dir, "map.json").writeText(profile.toString())
        return "map"
    }

    /** GBADuo 型: 索引の codes / crc32 で引き、パックのファイルを一式落とす */
    private fun resolvePack(context: Context, dir: File, code: String?, crc: String?): String? {
        val idx = index(context, "gbduo") ?: return null
        val packs = idx.optJSONArray("packs") ?: return null
        var hit: JSONObject? = null
        for (i in 0 until packs.length()) {
            val p = packs.optJSONObject(i) ?: continue
            val codes = p.optJSONArray("codes")
            var ok = false
            if (code != null && codes != null) for (j in 0 until codes.length()) if (codes.optString(j) == code) ok = true
            if (!ok && crc != null) {
                val crcs = p.optJSONArray("crc32")
                if (crcs != null) for (j in 0 until crcs.length()) if (crcs.optString(j).equals(crc, ignoreCase = true)) ok = true
            }
            if (ok) { hit = p; break }
        }
        val rel = hit?.optString("dir")?.takeIf { it.isNotEmpty() } ?: return null
        val target = File(dir, "pack")
        val manifestBytes = download(REPO_RAW + "gbduo/" + rel + "/manifest.json") ?: return null
        val manifest = runCatching { JSONObject(String(manifestBytes)) }.getOrNull() ?: return null
        target.mkdirs()
        File(target, "manifest.json").writeBytes(manifestBytes)
        // パックの構成ファイル（原本の形式のまま）: レイアウト・スタイル・スクリプト
        val files = linkedSetOf<String>()
        files += manifest.optString("layout", "layout.json")
        manifest.optJSONArray("styles")?.let { a -> for (i in 0 until a.length()) files += a.optString(i) }
        files += manifest.optString("script", "main.lua")
        manifest.optString("gameScript").takeIf { it.isNotEmpty() }?.let { files += it }
        for (name in files) {
            if (name.isEmpty() || name.contains("..") || name.contains("/")) continue
            download(REPO_RAW + "gbduo/" + rel + "/" + name)?.let { File(target, name).writeBytes(it) }
        }
        if (!File(target, files.first()).isFile) return null
        return "pack"
    }

    /** "gbads/JP/" + "../US/x.json" → "gbads/US/x.json" */
    private fun normalizeRel(baseDir: String, rel: String): String {
        val parts = mutableListOf<String>()
        for (seg in (baseDir + rel).split('/')) {
            when (seg) {
                "", "." -> Unit
                ".." -> if (parts.isNotEmpty()) parts.removeAt(parts.size - 1)
                else -> parts += seg
            }
        }
        return parts.joinToString("/")
    }

    /** 文字列の JSON 配列を List にする小物（索引・manifest 共用） */
    fun stringList(a: JSONArray?): List<String> {
        if (a == null) return emptyList()
        return (0 until a.length()).map { a.optString(it) }.filter { it.isNotEmpty() }
    }
}
