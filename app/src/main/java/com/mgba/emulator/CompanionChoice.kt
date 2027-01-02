package com.mgba.emulator

import android.content.Context
import android.net.Uri
import androidx.documentfile.provider.DocumentFile
import org.json.JSONObject
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * 下画面コンパニオンの「直接取り込み」と「使うコンパニオンの選択」。
 *
 * 自動取得分（CompanionFiles が romDir へ置いた map.json / pack / daisy.json）とは別に、
 * ユーザーが端末から取り込んだコンパニオンを romDir/imported/<id>/ へそのゲーム用として置く。
 * 取り込める形は、自動取得分と同じ3方式:
 *   ・pack: GBADuo 型パック（zip、または manifest.json のあるフォルダ）
 *   ・map:  GBA DS 型プロファイル（書式2の JSON ファイル）
 *   ・daisy: PokeDaisy 型の解決済みデータ（daisy.json と同じ形の JSON ファイル）
 * 帳簿は imported/index.txt（id・方式・名前）。
 *
 * 選択は romDir/choice.txt に1行で持つ。無い・空のときは「未選択」で、従来どおり
 * 自動取得分の全方式が使える。値を入れると、そのコンパニオンだけが使われる:
 *   "map" / "pack" / "daisy" … 自動取得分のその方式
 *   "imp:<id>" … 取り込んだコンパニオン
 * パネルとエンジンの起動は、ここの chosen* を通して実物を得る。
 */
object CompanionChoice {

    const val KIND_MAP = "map"
    const val KIND_PACK = "pack"
    const val KIND_DAISY = "daisy"

    /** 取り込んだコンパニオン1件 */
    data class Imported(val id: String, val kind: String, val name: String, val dir: File)

    /** 選択肢1件（設定画面の一覧用）。choice が choice.txt に書く値 */
    data class ChoiceItem(val choice: String, val kind: String, val name: String, val imported: Boolean)

    /** 使うパックの実物と、それが取り込み分かどうかの印 */
    data class ChosenPack(val dir: File, val imported: Boolean)

    private fun importedRoot(context: Context, saveKey: String) =
        File(CompanionFiles.romDir(context, saveKey), "imported")

    private fun bookFile(context: Context, saveKey: String) = File(importedRoot(context, saveKey), "index.txt")

    private fun cleanName(name: String) =
        name.replace('\t', ' ').replace('\n', ' ').replace('\r', ' ').trim()

    /** 取り込んだコンパニオンの一覧（取り込んだ順） */
    fun imported(context: Context, saveKey: String): List<Imported> {
        val f = bookFile(context, saveKey)
        if (!f.isFile) return emptyList()
        val out = ArrayList<Imported>()
        runCatching {
            for (raw in f.readLines()) {
                val parts = raw.split('\t')
                if (parts.size < 3) continue
                val id = parts[0]
                val kind = parts[1]
                if (kind != KIND_MAP && kind != KIND_PACK && kind != KIND_DAISY) continue
                val dir = File(importedRoot(context, saveKey), id)
                if (dir.isDirectory) out += Imported(id, kind, parts.subList(2, parts.size).joinToString("\t"), dir)
            }
        }
        return out
    }

    private fun writeBook(context: Context, saveKey: String, list: List<Imported>) {
        val root = importedRoot(context, saveKey).apply { mkdirs() }
        val sb = StringBuilder()
        for (e in list) sb.append(e.id).append('\t').append(e.kind).append('\t').append(cleanName(e.name)).append('\n')
        val out = bookFile(context, saveKey)
        val tmp = File(root, "index.txt.mgbatmp")
        tmp.writeText(sb.toString())
        if (!tmp.renameTo(out)) { tmp.copyTo(out, overwrite = true); tmp.delete() }
    }

    private fun newId(existing: List<Imported>): String {
        val base = SimpleDateFormat("yyyyMMdd_HHmmss", Locale.JAPAN).format(Date())
        var id = base
        var n = 2
        while (existing.any { it.id == id }) { id = base + "_" + n; n++ }
        return id
    }

    private fun register(context: Context, saveKey: String, kind: String, name: String, dir: File): Imported {
        val list = imported(context, saveKey)
        val entry = Imported(dir.name, kind, cleanName(name).ifEmpty { dir.name }, dir)
        writeBook(context, saveKey, list + entry)
        return entry
    }

    // ---------- 取り込み ----------

    private fun readBytes(context: Context, uri: Uri, limit: Int): ByteArray? = runCatching {
        context.contentResolver.openInputStream(uri)?.use { input ->
            val out = java.io.ByteArrayOutputStream()
            val buf = ByteArray(64 * 1024)
            var total = 0
            var bytes: ByteArray? = null
            while (true) {
                val n = input.read(buf)
                if (n < 0) { bytes = out.toByteArray(); break }
                total += n
                if (total > limit) break
                out.write(buf, 0, n)
            }
            bytes
        }
    }.getOrNull()

    /**
     * ファイルからの取り込み（zip のパック / daisy の JSON / マッププロファイルの JSON）。
     * ネットワークと同程度の読み込みがあるので、裏のスレッドで呼ぶこと。失敗したら null
     */
    fun importFromFile(context: Context, saveKey: String, uri: Uri): Imported? {
        val store = RomStore(context)
        val display = store.displayName(uri) ?: ""
        val bytes = readBytes(context, uri, 64 * 1024 * 1024) ?: return null
        val isZip = display.lowercase().endsWith(".zip") ||
            (bytes.size >= 2 && bytes[0] == 0x50.toByte() && bytes[1] == 0x4B.toByte())
        if (isZip) return importPackZip(context, saveKey, bytes)
        val json = runCatching { JSONObject(String(bytes)) }.getOrNull() ?: return null
        val root = importedRoot(context, saveKey).apply { mkdirs() }
        val id = newId(imported(context, saveKey))
        val dir = File(root, id)
        // PokeDaisy 型: 解決済みデータ（game と config を持つ JSON）
        if (json.has("game") && json.has("config")) {
            val game = json.optJSONObject("game")
            val name = game?.optString("title")?.ifEmpty { null }
                ?: game?.optString("name")?.ifEmpty { null }
                ?: display.substringBeforeLast('.')
            return runCatching {
                dir.mkdirs()
                File(dir, "daisy.json").writeBytes(bytes)
                register(context, saveKey, KIND_DAISY, name, dir)
            }.getOrElse { dir.deleteRecursively(); null }
        }
        // GBA DS 型: 書式2のプロファイル（エンジンへ渡せる形かで確かめる）
        if (CompanionMap.buildWire(json) != null) {
            val name = json.optString("title").ifEmpty { display.substringBeforeLast('.') }
            return runCatching {
                dir.mkdirs()
                File(dir, "profile.json").writeBytes(bytes)
                register(context, saveKey, KIND_MAP, name, dir)
            }.getOrElse { dir.deleteRecursively(); null }
        }
        return null
    }

    /** zip のパックを取り込む（manifest.json のある階層を pack の実物にする） */
    private fun importPackZip(context: Context, saveKey: String, bytes: ByteArray): Imported? {
        val root = importedRoot(context, saveKey).apply { mkdirs() }
        val id = newId(imported(context, saveKey))
        val dir = File(root, id)
        val tmp = File(root, "$id.tmp")
        var ok = false
        try {
            tmp.deleteRecursively()
            tmp.mkdirs()
            var total = 0L
            var tooBig = false
            var entries = 0
            java.util.zip.ZipInputStream(java.io.ByteArrayInputStream(bytes)).use { z ->
                while (true) {
                    val e = z.nextEntry ?: break
                    // エントリ数の歯止め（CompanionFiles.unzipPack と同じ上限・同じ数え方）
                    entries++
                    if (entries > CompanionFiles.MAX_PACK_ZIP_ENTRIES) { tooBig = true; break }
                    val name = e.name.replace('\\', '/')
                    if (name.contains("..")) continue
                    val out = File(tmp, name).canonicalFile
                    if (!out.path.startsWith(tmp.canonicalPath + File.separator)) continue
                    if (e.isDirectory) { out.mkdirs(); continue }
                    out.parentFile?.mkdirs()
                    out.outputStream().use { o ->
                        val buf = ByteArray(1 shl 16)
                        while (true) {
                            val n = z.read(buf)
                            if (n <= 0) break
                            total += n
                            if (total > 64L * 1024 * 1024) { tooBig = true; break }
                            o.write(buf, 0, n)
                        }
                    }
                    if (tooBig) break
                }
            }
            if (!tooBig) {
                val src = if (File(tmp, "manifest.json").isFile) tmp
                    else tmp.listFiles()?.firstOrNull { File(it, "manifest.json").isFile }
                if (src != null) {
                    dir.mkdirs()
                    src.listFiles()?.forEach { it.copyRecursively(File(dir, it.name), overwrite = true) }
                    ok = CompanionPack.parse(dir) != null
                }
            }
        } catch (t: Throwable) {
            ok = false
        } finally {
            tmp.deleteRecursively()
        }
        if (!ok) { dir.deleteRecursively(); return null }
        val name = CompanionPack.parse(dir)?.name ?: id
        return register(context, saveKey, KIND_PACK, name, dir)
    }

    /**
     * フォルダからの取り込み（GBADuo 型パックのフォルダ。manifest.json が直下か1階層下にあること）。
     * 裏のスレッドで呼ぶこと。失敗したら null
     */
    fun importFromTree(context: Context, saveKey: String, treeUri: Uri): Imported? {
        val tree = runCatching { DocumentFile.fromTreeUri(context, treeUri) }.getOrNull() ?: return null
        // manifest.json のあるフォルダを探す（直下 → 1階層下）
        fun hasManifest(d: DocumentFile) = d.findFile("manifest.json")?.isFile == true
        val src = when {
            hasManifest(tree) -> tree
            else -> tree.listFiles().firstOrNull { it.isDirectory && hasManifest(it) }
        } ?: return null
        val root = importedRoot(context, saveKey).apply { mkdirs() }
        val id = newId(imported(context, saveKey))
        val dir = File(root, id)
        var total = 0L
        fun copyInto(doc: DocumentFile, out: File): Boolean {
            if (doc.isDirectory) {
                out.mkdirs()
                for (child in doc.listFiles()) {
                    if (!copyInto(child, File(out, child.name ?: return false))) return false
                }
                return true
            }
            // 上限は残り容量とし、読みながら中断する受け口で読む（読み切ってから
            // 合計を比べると、大きなファイル1つでメモリを使い切るため）
            val remaining = 64L * 1024 * 1024 - total
            if (remaining <= 0) return false
            val bytes = readBytes(context, doc.uri, remaining.toInt()) ?: return false
            total += bytes.size
            out.parentFile?.mkdirs()
            out.writeBytes(bytes)
            return true
        }
        val ok = runCatching {
            dir.mkdirs()
            copyInto(src, dir) && CompanionPack.parse(dir) != null
        }.getOrDefault(false)
        if (!ok) { dir.deleteRecursively(); return null }
        val name = CompanionPack.parse(dir)?.name ?: src.name ?: id
        return register(context, saveKey, KIND_PACK, name, dir)
    }

    // ---------- 選択 ----------

    private fun choiceFile(context: Context, saveKey: String) = File(CompanionFiles.romDir(context, saveKey), "choice.txt")

    /** 今の選択（"" = 未選択で従来どおり） */
    fun choice(context: Context, saveKey: String): String =
        runCatching { choiceFile(context, saveKey).readText().trim() }.getOrDefault("")

    fun setChoice(context: Context, saveKey: String, value: String) {
        runCatching {
            val f = choiceFile(context, saveKey)
            if (value.isEmpty()) f.delete() else f.writeText(value)
        }
    }

    /** 選択肢の一覧（自動取得分 → 取り込み分の順。未選択の「自動」は含まない） */
    fun choices(context: Context, saveKey: String): List<ChoiceItem> {
        val out = ArrayList<ChoiceItem>()
        if (CompanionFiles.hasMap(context, saveKey)) {
            val title = CompanionFiles.mapProfileJson(context, saveKey)?.optString("title").orEmpty()
            out += ChoiceItem(KIND_MAP, KIND_MAP, title, imported = false)
        }
        if (CompanionFiles.hasPack(context, saveKey)) {
            val name = CompanionFiles.packManifestJson(context, saveKey)?.optString("name").orEmpty()
            out += ChoiceItem(KIND_PACK, KIND_PACK, name, imported = false)
        }
        if (CompanionFiles.hasDaisy(context, saveKey)) {
            val game = CompanionFiles.daisyJson(context, saveKey)?.optJSONObject("game")
            val name = game?.optString("title")?.ifEmpty { null } ?: game?.optString("name").orEmpty()
            out += ChoiceItem(KIND_DAISY, KIND_DAISY, name, imported = false)
        }
        for (imp in imported(context, saveKey)) {
            out += ChoiceItem("imp:" + imp.id, imp.kind, imp.name, imported = true)
        }
        return out
    }

    private fun chosenImported(context: Context, saveKey: String): Imported? {
        val c = choice(context, saveKey)
        if (!c.startsWith("imp:")) return null
        val id = c.removePrefix("imp:")
        return imported(context, saveKey).firstOrNull { it.id == id }
    }

    /** 使うマッププロファイル（選択が無い・合わないときは自動取得分。使わないときは null） */
    fun chosenMapJson(context: Context, saveKey: String): JSONObject? {
        val c = choice(context, saveKey)
        return when {
            c.isEmpty() || c == KIND_MAP ->
                if (CompanionFiles.hasMap(context, saveKey)) CompanionFiles.mapProfileJson(context, saveKey) else null
            c.startsWith("imp:") -> chosenImported(context, saveKey)
                ?.takeIf { it.kind == KIND_MAP }
                ?.let { runCatching { JSONObject(File(it.dir, "profile.json").readText()) }.getOrNull() }
            else -> null
        }
    }

    /** 使うパック（選択が無い・合わないときは自動取得分。使わないときは null） */
    fun chosenPack(context: Context, saveKey: String): ChosenPack? {
        val c = choice(context, saveKey)
        return when {
            c.isEmpty() || c == KIND_PACK ->
                CompanionFiles.packDir(context, saveKey)?.let { ChosenPack(it, imported = false) }
            c.startsWith("imp:") -> chosenImported(context, saveKey)
                ?.takeIf { it.kind == KIND_PACK }
                ?.let { ChosenPack(it.dir, imported = true) }
            else -> null
        }
    }

    /** 使うパックの名前（パネルに出す表示名） */
    fun chosenPackName(context: Context, saveKey: String): String {
        val pack = chosenPack(context, saveKey) ?: return ""
        return runCatching { JSONObject(File(pack.dir, "manifest.json").readText()).optString("name") }.getOrDefault("")
    }

    /** 使う PokeDaisy 型データ（選択が無い・合わないときは自動取得分。使わないときは null） */
    fun chosenDaisyJson(context: Context, saveKey: String): JSONObject? {
        val c = choice(context, saveKey)
        return when {
            c.isEmpty() || c == KIND_DAISY ->
                if (CompanionFiles.hasDaisy(context, saveKey)) CompanionFiles.daisyJson(context, saveKey) else null
            c.startsWith("imp:") -> chosenImported(context, saveKey)
                ?.takeIf { it.kind == KIND_DAISY }
                ?.let { runCatching { JSONObject(File(it.dir, "daisy.json").readText()) }.getOrNull() }
            else -> null
        }
    }
}
