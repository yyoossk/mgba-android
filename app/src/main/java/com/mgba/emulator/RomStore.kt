package com.mgba.emulator

import android.content.Context
import android.graphics.Bitmap
import android.net.Uri
import android.provider.OpenableColumns
import java.io.File
import java.io.InputStream
import java.nio.charset.Charset
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.zip.GZIPInputStream
import java.util.zip.ZipInputStream

/**
 * アプリ内に取り込んだ ROM・セーブ・ステート・パッチ・BIOS などの置き場所をまとめて扱う。
 *   files/roms/            ROM 本体（取り込んだもの）
 *   cache/folder_roms/     フォルダから読み込んだ ROM の一時コピー（起動のたびに更新）
 *   files/saves/           電池セーブ（.sav）
 *   files/backups/<名前>/  電池セーブの自動バックアップ
 *   files/states/          ステートセーブ（.ssN）と画面写真（.ssN.png）。ss0 は終了時の自動セーブ
 *   files/thumbs/          一覧に出す画面写真
 *   files/patches/<ROM>/   ROM ごとのパッチ（番号順に当てる）
 *   files/cheats/          チート（mGBA 形式）
 *   files/bios/            BIOS
 */
class RomStore(private val context: Context) {

    val romDir = dir("roms")
    private val folderCache = File(context.cacheDir, "folder_roms").apply { mkdirs() }
    private val saveDir = dir("saves")
    private val backupDir = dir("backups")
    private val stateDir = dir("states")
    private val thumbDir = dir("thumbs")
    private val patchDir = dir("patches")
    private val cheatDir = dir("cheats")
    private val biosDir = dir("bios")
    private val prefs = context.getSharedPreferences("roms", Context.MODE_PRIVATE)

    private fun dir(name: String) = File(context.filesDir, name).apply { mkdirs() }

    /** 一覧の 1 件。フォルダから読み込んだものは uri を持つ */
    data class RomEntry(val name: String, val file: File?, val uri: Uri?) {
        val nameWithoutExtension get() = name.substringBeforeLast('.')
        val extension get() = name.substringAfterLast('.', "").lowercase()
    }

    fun listRoms(): List<RomEntry> {
        val local = (romDir.listFiles() ?: emptyArray())
            .filter { it.isFile && isRomName(it.name) }
            .map { RomEntry(it.name, it, null) }
        val names = local.map { it.name }.toHashSet()
        val folder = folderRoms().filter { it.name !in names }
        return (local + folder)
            .sortedWith(compareByDescending<RomEntry> { lastPlayed(it.name) }.thenBy { it.name.lowercase() })
    }

    /**
     * ROM のヘッダー先頭 [count] バイトを読む。
     * アプリ内に取り込んだ ROM はファイルから、フォルダの ROM（file が無いもの）は uri から読む。
     * 前はファイルしか見ていなかったため、フォルダの ROM ではヘッダーが読めず、
     * 判定が常に「読めないときの既定」に落ちていた（スーパーゲームボーイの枠の門番が効かなかった原因）
     */
    fun headerBytes(e: RomEntry, count: Int = 0x150): ByteArray? {
        val src: java.io.InputStream? = when {
            e.file != null -> runCatching { java.io.FileInputStream(e.file) }.getOrNull()
            e.uri != null -> runCatching { context.contentResolver.openInputStream(e.uri) }.getOrNull()
            else -> null
        }
        return src?.use { s ->
            runCatching {
                val b = ByteArray(count)
                var n = 0
                while (n < count) {
                    val rd = s.read(b, n, count - n)
                    if (rd <= 0) break
                    n += rd
                }
                if (n == 0) null else if (n == count) b else b.copyOf(n)
            }.getOrNull()
        }
    }

    /**
     * スーパーゲームボーイ対応のソフトか（ヘッダーの 0x146 が 0x03 で、旧ライセンシ 0x14B が 0x33。
     * コアの GBValidModels と同じ判定）。ヘッダーが読めないときは「対応」とみなす（枠を消さない）
     */
    fun sgbCapable(e: RomEntry?): Boolean {
        val h = e?.let { headerBytes(it) } ?: return true
        if (h.size < 0x150) return true
        return h[0x146] == 0x03.toByte() && h[0x14B] == 0x33.toByte()
    }

    fun lastPlayed(name: String): Long = prefs.getLong("played:$name", 0L)

    /** ライブラリの ROM から CRC32 で探す（大きさが合うものだけ計算する。結果は覚えておく） */
    fun findRomByCrc(crc: Long, size: Long): RomEntry? {
        for (r in listRoms()) {
            val f = r.file ?: continue
            if (size > 0 && f.length() != size) continue
            val key = "crc:" + f.name + ":" + f.length() + ":" + f.lastModified()
            val c = prefs.getLong(key, -1L).takeIf { it >= 0 } ?: runCatching {
                val crc32 = java.util.zip.CRC32()
                f.inputStream().use { input -> val buf = ByteArray(1 shl 16); while (true) { val n = input.read(buf); if (n <= 0) break; crc32.update(buf, 0, n) } }
                crc32.value.also { prefs.edit().putLong(key, it).apply() }
            }.getOrNull() ?: continue
            if (c == crc) return r
        }
        return null
    }

    fun markPlayed(name: String) {
        prefs.edit().putLong("played:$name", System.currentTimeMillis()).apply()
    }

    fun deleteRom(entry: RomEntry) {
        entry.file?.delete()
        if (entry.uri != null) {
            // フォルダのものは元のファイルを消さず、一覧から隠す
            prefs.edit().putBoolean("hidden:" + entry.name, true).apply()
        }
        prefs.edit().remove("played:" + entry.name).apply()
    }

    // ---------- フォルダから読み込む（コピーしない） ----------

    fun romFolder(): Uri? = prefs.getString("romFolder", null)?.let(Uri::parse)

    fun setRomFolder(uri: Uri?) {
        if (uri != null) Folders.keep(context, uri, write = false)
        prefs.edit().putString("romFolder", uri?.toString()).apply()
        if (uri == null) prefs.edit().remove("folderScan").apply()
    }

    /** 前回調べた結果（起動を速くするため保存しておく） */
    private fun folderRoms(): List<RomEntry> {
        val raw = prefs.getString("folderScan", "") ?: ""
        return raw.lines().filter { it.isNotBlank() }.mapNotNull {
            val i = it.indexOf('\t')
            if (i <= 0) null else RomEntry(it.substring(0, i), null, Uri.parse(it.substring(i + 1)))
        }.filter { !prefs.getBoolean("hidden:" + it.name, false) }
    }

    /** フォルダの中（4 階層まで）の ROM を調べ直す。時間がかかるので裏で呼ぶ */
    fun scanRomFolder(): Int {
        val tree = romFolder() ?: return 0
        val found = ArrayList<Pair<String, Uri>>()
        val patches = ArrayList<Pair<String, Uri>>()
        val saves = ArrayList<OtherSaves.Found>() // ほかのエミュレーターが ROM の隣に作ったセーブ
        Folders.walk(context, tree, 4) { e ->
            when {
                isRomName(e.name) -> found += e.name to e.uri
                e.name.substringAfterLast('.', "").lowercase() in PATCH_EXTS -> patches += e.name to e.uri
                OtherSaves.isSaveName(e.name) && e.size > 0 -> saves += OtherSaves.Found(e.name, e.modified, e.uri)
            }
        }
        prefs.edit()
            .putString("folderScan", found.joinToString("\n") { it.first + "\t" + it.second })
            .putString("folderPatches", patches.joinToString("\n") { it.first + "\t" + it.second })
            .putString("folderSaves", OtherSaves.encode(saves))
            .apply()
        return found.size
    }

    /**
     * フォルダの ROM をコピーせずに開く（/proc/self/fd/N の形で mGBA に渡す）。
     * 開けなければ null（そのときは prepareForLaunch でコピーする）
     */
    fun openDirect(entry: RomEntry): File? {
        val uri = entry.uri ?: return null
        return runCatching {
            val pfd = context.contentResolver.openFileDescriptor(uri, "r") ?: return null
            if (pfd.statSize <= 0) {
                pfd.close()
                return null
            }
            DirectRom.hold(pfd)
            File("/proc/self/fd/" + pfd.fd)
        }.getOrNull()
    }

    /** 起動用のファイルを用意する（フォルダのものは一時コピーを作る。中身が同じなら作り直さない） */
    fun prepareForLaunch(entry: RomEntry): File? {
        entry.file?.let { return it }
        val uri = entry.uri ?: return null
        val out = File(folderCache, entry.name)
        val size = Folders.fileSize(context, uri)
        if (out.exists() && size > 0 && out.length() == size) return out
        return runCatching {
            val copied = context.contentResolver.openInputStream(uri)?.use { input -> out.outputStream().use { input.copyTo(it) } }
            // 写しが途中で終わっていたら（例外なしに短く終わる提供者もある）、書きかけを渡さない
            if (copied == null || (size > 0 && out.length() != size)) {
                out.delete()
                null
            } else out
        }.getOrNull()
    }

    // ---------- 取り込み ----------

    /** Uri から ROM を取り込む。zip / 7z / gz なら中の ROM を取り出す。成功したら取り込んだファイルを返す */
    fun importRom(uri: Uri): File? {
        val name = displayName(uri) ?: "game.gba"
        val lower = name.lowercase()
        when {
            lower.endsWith(".zip") ->
                return extractRomFromZip(uri, Charsets.UTF_8) ?: extractRomFromZip(uri, Charset.forName("MS932"))
            lower.endsWith(".7z") -> {
                val tmp = File(context.cacheDir, "import.7z")
                context.contentResolver.openInputStream(uri)?.use { input -> tmp.outputStream().use { input.copyTo(it) } } ?: return null
                val raw = File(context.cacheDir, "import.bin")
                val ok = NativeLib.extractRom(tmp.absolutePath, raw.absolutePath)
                tmp.delete()
                if (!ok) return null
                return finishImport(raw, name.substringBeforeLast('.'))
            }
            lower.endsWith(".rar") -> {
                // RAR（RAR4 まで。RAR5 は読めない）の中の ROM を取り出す
                val tmp = File(context.cacheDir, "import.rar")
                context.contentResolver.openInputStream(uri)?.use { input -> tmp.outputStream().use { input.copyTo(it) } } ?: return null
                val raw = File(context.cacheDir, "import.bin")
                var inner: String? = null
                val ok = runCatching {
                    com.github.junrar.Archive(tmp).use { ar ->
                        val h = ar.fileHeaders.firstOrNull { !it.isDirectory && isRomName(it.fileName) } ?: return@use false
                        inner = h.fileName.substringAfterLast('\\').substringAfterLast('/')
                        raw.outputStream().use { ar.extractFile(h, it) }
                        true
                    }
                }.getOrDefault(false)
                tmp.delete()
                if (!ok) return null
                return finishImport(raw, (inner ?: name).substringBeforeLast('.'))
            }
            lower.endsWith(".gz") -> {
                val raw = File(context.cacheDir, "import.bin")
                context.contentResolver.openInputStream(uri)?.use { input ->
                    GZIPInputStream(input).use { gz -> raw.outputStream().use { gz.copyTo(it) } }
                } ?: return null
                return finishImport(raw, name.substringBeforeLast('.'))
            }
        }
        val out = uniqueFile(romDir, sanitize(name))
        val copied = runCatching {
            context.contentResolver.openInputStream(uri)?.use { input -> out.outputStream().use { input.copyTo(it) } }
        }.getOrNull()
        if (copied == null) {
            out.delete() // 書きかけのファイルが一覧に残らないように
            return null
        }
        if (isRomName(out.name)) return out
        // 拡張子が違っても中身が GBA / GB なら拡張子を付け直す
        return finishImport(out, out.name)
    }

    /** 取り出したファイルの中身を見て、正しい拡張子で ROM フォルダに置く */
    private fun finishImport(raw: File, baseName: String): File? {
        val type = raw.inputStream().use { romType(it) }
        if (type == null) {
            raw.delete()
            return null
        }
        val base = if (isRomName(baseName)) baseName.substringBeforeLast('.') else baseName
        val out = uniqueFile(romDir, sanitize("$base.$type"))
        if (!raw.renameTo(out)) {
            raw.copyTo(out, overwrite = true)
            raw.delete()
        }
        return out
    }

    private fun extractRomFromZip(uri: Uri, charset: Charset): File? = try {
        context.contentResolver.openInputStream(uri)?.use { raw ->
            ZipInputStream(raw, charset).use { zip ->
                var entry = zip.nextEntry
                var result: File? = null
                while (entry != null) {
                    val entryName = entry.name.substringAfterLast('/')
                    if (!entry.isDirectory && isRomName(entryName)) {
                        val out = uniqueFile(romDir, sanitize(entryName))
                        try {
                            out.outputStream().use { zip.copyTo(it) }
                        } catch (t: Throwable) {
                            out.delete() // 書きかけは残さない（文字コードを変えて読み直すときも邪魔になる）
                            throw t
                        }
                        result = out
                        break
                    }
                    entry = zip.nextEntry
                }
                result
            }
        }
    } catch (e: IllegalArgumentException) {
        null // ファイル名の文字コードが違う → 別の文字コードで読み直す
    }

    // ---------- パッチ（複数可。番号順に当てる） ----------

    private fun patchFolder(romName: String) = File(patchDir, sanitize(romName))

    fun patchesFor(romName: String): List<File> {
        val list = (patchFolder(romName).listFiles() ?: emptyArray()).filter { it.isFile }.sortedBy { it.name }.toMutableList()
        // 前の版の置き方（patches/ROM名.ips）も読む
        PATCH_EXTS.map { File(patchDir, "$romName.$it") }.firstOrNull { it.exists() }?.let { list.add(0, it) }
        return list
    }

    /** ROM と同じ名前のパッチ（例：ゲーム.gba と ゲーム.ips）。自動で当てる */
    fun sameNamePatches(romName: String): List<File> {
        val base = romName.substringBeforeLast('.')
        val list = ArrayList<File>()
        PATCH_EXTS.map { File(romDir, "$base.$it") }.filter { it.exists() }.forEach { list += it }
        val raw = prefs.getString("folderPatches", "") ?: ""
        for (line in raw.lines()) {
            val i = line.indexOf('\t')
            if (i <= 0) continue
            val name = line.substring(0, i)
            if (name.substringBeforeLast('.') != base) continue
            val out = File(folderCache, "patch_" + sanitize(name))
            val ok = runCatching {
                context.contentResolver.openInputStream(Uri.parse(line.substring(i + 1)))?.use { input -> out.outputStream().use { input.copyTo(it) } }
            }.getOrNull() != null
            if (ok) list += out
        }
        return list
    }

    /**
     * 起動する ROM とパッチを決める。
     *   mGBA が当てられる形式（IPS / UPS / BPS）だけならそのまま渡す。
     *   ほかの形式やヘッダー直しがあれば、アプリで当てたコピーを作る。
     *   戻り値：（起動する ROM, mGBA に当ててもらうパッチ）
     */
    fun preparePatched(rom: File, romName: String, autoPatch: Boolean, fixChecksum: Boolean): Pair<File, List<File>> {
        val patches = patchesFor(romName).toMutableList()
        if (autoPatch) sameNamePatches(romName).forEach { p -> if (patches.none { it.name == p.name }) patches += p }
        lastPatchWarning = null
        // UPS・BPS が別の版の ROM 用でないか確かめる（大きさを直せば合うなら、アプリの側で直して当てる）
        var needAppSide = false
        if (patches.any { it.extension.lowercase() in setOf("ups", "bps") }) runCatching {
            val data = rom.readBytes()
            val notes = ArrayList<String>()
            for (p in patches.filter { it.extension.lowercase() in setOf("ups", "bps") }) {
                val c = PatchEngine.checkSource(data, p.readBytes())
                when (c.state) {
                    PatchEngine.SourceState.FIXED_SIZE -> needAppSide = true
                    PatchEngine.SourceState.WRONG_ROM, PatchEngine.SourceState.ALREADY_PATCHED -> notes += patchSourceMessage(p.name, c, data)
                    else -> Unit
                }
            }
            if (notes.isNotEmpty()) lastPatchWarning = notes.joinToString("\n")
        }
        val allNative = patches.all { it.extension.lowercase() in PatchEngine.NATIVE_EXTS }
        if (allNative && !fixChecksum && !needAppSide) return rom to patches
        val out = File(context.cacheDir, "patched_" + sanitize(romName))
        return runCatching {
            PatchEngine.applyAll(rom, patches, out, fixChecksum)
            out to emptyList<File>()
        }.getOrElse { e ->
            android.util.Log.e("mGBA", "パッチを当てられませんでした", e)
            lastPatchError = e.message
            rom to patches.filter { it.extension.lowercase() in PatchEngine.NATIVE_EXTS }
        }
    }

    var lastPatchError: String? = null
    /** パッチが別の版の ROM 用らしいときの知らせ（起動するときに出す） */
    var lastPatchWarning: String? = null

    /** パッチの元の ROM が合わないときの説明 */
    fun patchSourceMessage(name: String, c: PatchEngine.SourceCheck, rom: ByteArray): String {
        val e = c.expect ?: return ""
        return when (c.state) {
            PatchEngine.SourceState.ALREADY_PATCHED -> context.getString(R.string.patch_already, name)
            PatchEngine.SourceState.FIXED_SIZE -> context.getString(R.string.patch_fixed_size, name, e.srcSize / 1024, rom.size / 1024)
            PatchEngine.SourceState.WRONG_ROM -> context.getString(R.string.patch_wrong_rom, name,
                String.format(java.util.Locale.US, "%08X", e.srcCrc), e.srcSize / 1024,
                String.format(java.util.Locale.US, "%08X", c.actualCrc), rom.size / 1024, PatchEngine.romLabel(rom)) +
                // ライブラリの中に、このパッチの元の ROM があれば教える
                (findRomByCrc(e.srcCrc, e.srcSize)?.let { "\n" + context.getString(R.string.patch_found_rom, it.name) } ?: "")
            else -> ""
        }
    }

    /** パッチを足したときの確かめ：元の ROM が合うか・ほかのパッチと同じ場所を書き換えていないか */
    fun checkPatches(romFile: File, romName: String): List<String> {
        val rom = runCatching { romFile.readBytes() }.getOrNull() ?: return emptyList()
        val patches = patchesFor(romName)
        val out = ArrayList<String>()
        for (p in patches) {
            val c = PatchEngine.checkSource(rom, p.readBytes())
            if (c.state != PatchEngine.SourceState.OK) out += patchSourceMessage(patchDisplayName(p), c, rom)
        }
        if (patches.size >= 2) {
            for ((a, b, n) in PatchEngine.conflicts(rom, patches.map { patchDisplayName(it) to it.readBytes() })) {
                out += context.getString(R.string.patch_conflict, a, b, n)
            }
        }
        return out
    }

    /** 表示用の名前（先頭の番号を除く） */
    fun patchDisplayName(f: File): String =
        if (f.parentFile == patchDir) prefs.getString("patchName:" + f.name.substringBeforeLast('.'), f.name) ?: f.name
        else f.name.substringAfter('_')

    fun addPatch(romName: String, uri: Uri): Boolean {
        val name = displayName(uri) ?: return false
        val ext = name.substringAfterLast('.', "").lowercase()
        if (ext !in PATCH_EXTS) return false
        val folder = patchFolder(romName).apply { mkdirs() }
        // 番号は「ファイルの数 + 1」ではなく「今ある最大の番号 + 1」（数が合わないと既にあるファイルと同名になり、上書きして消してしまう）
        var next = (folder.listFiles()?.mapNotNull { it.name.substringBefore('_').toIntOrNull() }?.maxOrNull() ?: 0) + 1
        var out = File(folder, "%02d_%s".format(next, sanitize(name)))
        while (out.exists()) {
            next++
            out = File(folder, "%02d_%s".format(next, sanitize(name)))
        }
        val copied = runCatching {
            context.contentResolver.openInputStream(uri)?.use { input -> out.outputStream().use { input.copyTo(it) } }
        }.getOrNull()
        if (copied == null) {
            out.delete() // 書きかけのパッチが残ると、次にそのゲームを始めるとき当たらず（または壊れて）しまう
            return false
        }
        return true
    }

    fun removePatch(f: File) {
        f.delete()
        // 番号を詰め直す
        val folder = f.parentFile ?: return
        if (folder == patchDir) return
        (folder.listFiles() ?: emptyArray()).sortedBy { it.name }.forEachIndexed { i, p ->
            val target = File(folder, "%02d_%s".format(i + 1, p.name.substringAfter('_')))
            if (target != p) p.renameTo(target)
        }
    }

    fun removeAllPatches(romName: String) {
        patchesFor(romName).forEach { it.delete() }
    }

    // ---------- BIOS ----------

    enum class Bios(val fileName: String, val sizes: Set<Long>, val configKey: String) {
        GBA("gba_bios.bin", setOf(16384L), "gba.bios"),
        GB("gb_bios.bin", setOf(256L), "gb.bios"),
        GBC("gbc_bios.bin", setOf(2048L, 2304L), "gbc.bios"),
        SGB("sgb_bios.bin", setOf(256L), "sgb.bios"),
    }

    fun biosFile(b: Bios) = File(biosDir, b.fileName)

    fun importBios(b: Bios, uri: Uri): Boolean {
        val out = biosFile(b)
        // まず別のファイルに書いて、大きさが合ったときだけ入れ替える（前は直接上書きしていたので、
        // 違うファイルを選ぶ・途中で失敗すると、今まで使えていた BIOS まで消えたり壊れたりした）
        val tmp = File(biosDir, b.fileName + ".tmp")
        val copied = runCatching {
            context.contentResolver.openInputStream(uri)?.use { input -> tmp.outputStream().use { input.copyTo(it) } }
        }.getOrNull()
        if (copied == null) {
            tmp.delete()
            return false
        }
        if (tmp.length() !in b.sizes) {
            tmp.delete()
            return false
        }
        if (!tmp.renameTo(out)) {
            tmp.copyTo(out, overwrite = true)
            tmp.delete()
        }
        return true
    }

    // ---------- セーブ・ステート・バックアップ・チート ----------

    /** パッチを当てているときは元の ROM と別のセーブにする */
    fun saveKey(romName: String): String {
        val patches = patchesFor(romName)
        val base = romName.substringBeforeLast('.')
        if (patches.isEmpty()) return base
        return base + "+" + patches.joinToString("+") { patchDisplayName(it).substringBeforeLast('.') }
    }

    fun saveFile(romName: String) = File(saveDir, saveKey(romName) + ".sav")
    /** 通信ケーブルの 2P のセーブ（1P と同じ ROM なら別のファイルにする） */
    fun linkSaveFile(romName: String, sameAsP1: Boolean) =
        if (sameAsP1) File(saveDir, saveKey(romName) + "_2P.sav") else saveFile(romName)
    /** 通信ケーブルの 2P〜4P のセーブ。前の人と同じゲームなら「_3P」などの別ファイル */
    fun linkSaveFile(romName: String, player: Int, sameAsEarlier: Boolean) =
        if (sameAsEarlier) File(saveDir, saveKey(romName) + "_${player}P.sav") else saveFile(romName)
    fun stateFile(romName: String, slot: Int) = File(stateDir, saveKey(romName) + ".ss" + slot)
    fun stateThumb(romName: String, slot: Int) = File(stateDir, saveKey(romName) + ".ss" + slot + ".png")
    /** 「状態を保存して一覧に戻る」専用のステート。スロット（.ss0〜6）とは別で、スロットの一覧には出ない。次回起動時に読み込むか聞く */
    fun resumeStateFile(romName: String) = File(stateDir, saveKey(romName) + ".ssresume")
    fun thumbFile(romName: String) = File(thumbDir, saveKey(romName) + ".png")
    fun cheatFile(romName: String) = File(cheatDir, saveKey(romName) + ".cheats")
    fun overridesFile() = File(context.filesDir, "overrides.ini")
    /** モバイルアダプタ GB の設定（本体の記憶。番号の登録など） */
    fun mobileConfigFile() = File(context.filesDir, "mobile_adapter.cfg")
    val scriptDir get() = dir("scripts")
    val movieDir get() = dir("movies")

    /** ROM のゲームコード（GBA は 0xAC の 4 文字。GB は空） */
    fun gameCode(rom: File): String {
        return runCatching {
            java.io.RandomAccessFile(rom, "r").use { f ->
                if (f.length() < 0xC0) return ""
                val b = ByteArray(0xC0)
                f.readFully(b)
                if ((b[0xB2].toInt() and 0xFF) != 0x96) return ""
                String(b, 0xAC, 4, Charsets.US_ASCII).trim { it <= ' ' }
            }
        }.getOrDefault("")
    }

    fun writePng(file: File, pixels: IntArray, w: Int, h: Int) {
        val bmp = Bitmap.createBitmap(pixels, w, h, Bitmap.Config.ARGB_8888)
        file.outputStream().use { bmp.compress(Bitmap.CompressFormat.PNG, 100, it) }
        bmp.recycle()
    }

    /** 起動前に電池セーブのバックアップを取る（新しい順に 10 個残す） */
    fun backupSave(romName: String) {
        val save = saveFile(romName)
        if (!save.exists() || save.length() == 0L) return
        // 空（全部同じ値）に見えるセーブは、中身のあるバックアップを押し出さないよう残さない
        if (runCatching { SaveConvert.looksEmpty(save.readBytes()) }.getOrDefault(false) && backups(romName).isNotEmpty()) return
        val folder = File(backupDir, saveKey(romName)).apply { mkdirs() }
        val latest = backups(romName).firstOrNull()
        if (latest != null && latest.length() == save.length() && latest.readBytes().contentEquals(save.readBytes())) return
        val stamp = SimpleDateFormat("yyyyMMdd_HHmmss", Locale.JAPAN).format(Date())
        save.copyTo(File(folder, "$stamp.sav"), overwrite = true)
        backups(romName).drop(10).forEach { it.delete() }
    }

    fun backups(romName: String): List<File> =
        (File(backupDir, saveKey(romName)).listFiles() ?: emptyArray()).sortedByDescending { it.name }

    fun restoreBackup(romName: String, backup: File) {
        backupSave(romName)
        backup.copyTo(saveFile(romName), overwrite = true)
    }

    /**
     * ほかのエミュレーター・機器のセーブを読み込む（SaveConvert で mGBA の形にそろえる）。
     * GameShark・アクションリプレイのセーブは、ゲームの ROM と合わせて mGBA に読んでもらう。
     */
    fun importSave(romName: String, uri: Uri): Boolean {
        val name = displayName(uri)?.lowercase() ?: ""
        val raw = context.contentResolver.openInputStream(uri)?.use { it.readBytes() } ?: return false
        val isGb = romName.substringAfterLast('.').lowercase() in setOf("gb", "gbc", "sgb", "cgb", "dmg")
        val r = SaveConvert.convert(name, raw, isGb)
        var data = r.data
        if (r.kind == SaveConvert.Kind.SHARKPORT || r.kind == SaveConvert.Kind.GSV) {
            if (isGb) return false
            val entry = listRoms().firstOrNull { it.name == romName } ?: return false
            val rom = prepareForLaunch(entry) ?: return false
            val tmpIn = File(context.cacheDir, "import_shark.bin")
            val tmpOut = File(context.cacheDir, "import_shark.sav")
            tmpIn.writeBytes(data)
            tmpOut.delete()
            val ok = NativeLib.convertSharkSave(rom.absolutePath, tmpIn.absolutePath, tmpOut.absolutePath)
            tmpIn.delete()
            if (!ok || !tmpOut.exists()) return false
            data = tmpOut.readBytes()
            tmpOut.delete()
        }
        lastImportKind = r.kind
        backupSave(romName)
        saveFile(romName).writeBytes(data)
        return true
    }

    /**
     * このゲームのセーブがない（または空っぽ）とき、ほかのエミュレーター（RetroArch・My Boy! など）のセーブを取り込む。
     * 取り込んだらそのファイル名を返す
     */
    fun autoImportSave(romName: String): String? {
        if (!OtherSaves.enabled(context)) return null
        val local = saveFile(romName)
        if (local.exists() && local.length() > 0 && !SaveConvert.looksEmpty(local.readBytes())) return null
        val found = OtherSaves.find(context, prefs.getString("folderSaves", null), romName) ?: return null
        return if (runCatching { importSave(romName, found.uri) }.getOrDefault(false)) found.name else null
    }

    /** 最後に読み込んだセーブの形（知らせる用） */
    var lastImportKind: SaveConvert.Kind = SaveConvert.Kind.RAW

    /** 電池セーブが空・壊れているように見えて、中身のあるバックアップがあれば、いちばん新しいものを返す */
    fun brokenSaveBackup(romName: String): File? {
        val save = saveFile(romName)
        if (!save.exists()) return null
        val data = runCatching { save.readBytes() }.getOrNull() ?: return null
        if (!SaveConvert.looksEmpty(data)) return null
        return backups(romName).firstOrNull { b -> runCatching { !SaveConvert.looksEmpty(b.readBytes()) }.getOrDefault(false) }
    }

    fun exportSave(romName: String, uri: Uri): Boolean {
        val save = saveFile(romName)
        if (!save.exists()) return false
        context.contentResolver.openOutputStream(uri, "w")?.use { out -> save.inputStream().use { it.copyTo(out) } } ?: return false
        return true
    }

    // ---------- 小物 ----------

    fun displayName(uri: Uri): String? {
        if (Folders.isFile(uri)) return Folders.fileName(context, uri)
        runCatching {
            context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { c ->
                if (c.moveToFirst()) {
                    val i = c.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                    if (i >= 0) return c.getString(i)
                }
            }
        }
        return uri.lastPathSegment?.substringAfterLast('/')
    }

    private fun romType(input: InputStream): String? {
        val head = ByteArray(0x150)
        var read = 0
        while (read < head.size) {
            val n = input.read(head, read, head.size - read)
            if (n <= 0) break
            read += n
        }
        if (read >= 0xB3 && (head[3].toInt() and 0xFF) == 0xEA && (head[0xB2].toInt() and 0xFF) == 0x96) return "gba"
        // GB の任天堂ロゴの先頭
        if (read >= 0x108 && (head[0x104].toInt() and 0xFF) == 0xCE && (head[0x105].toInt() and 0xFF) == 0xED) {
            return if (read > 0x143 && (head[0x143].toInt() and 0x80) != 0) "gbc" else "gb"
        }
        return null
    }

    private fun sanitize(name: String) = name.replace(Regex("[\\\\/:*?\"<>|]"), "_")

    private fun uniqueFile(dir: File, name: String): File {
        var f = File(dir, name)
        if (!f.exists()) return f
        val base = name.substringBeforeLast('.')
        val ext = name.substringAfterLast('.', "")
        var i = 2
        while (f.exists()) {
            f = File(dir, "$base ($i)" + if (ext.isNotEmpty()) ".$ext" else "")
            i++
        }
        return f
    }

    companion object {
        val ROM_EXTS = setOf("gba", "agb", "gb", "gbc", "cgb", "sgb", "dmg", "mb")
        val PATCH_EXTS = PatchEngine.EXTS
        fun isRomName(name: String) = name.substringAfterLast('.', "").lowercase() in ROM_EXTS
    }
}

/** コピーせずに開いたフォルダの ROM（遊んでいる間だけ開いておく） */
object DirectRom {
    private var pfd: android.os.ParcelFileDescriptor? = null

    fun hold(p: android.os.ParcelFileDescriptor) {
        release()
        pfd = p
    }

    fun release() {
        runCatching { pfd?.close() }
        pfd = null
    }
}
