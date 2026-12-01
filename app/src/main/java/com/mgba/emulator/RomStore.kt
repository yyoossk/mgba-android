package com.mgba.emulator

import android.content.Context
import android.graphics.Bitmap
import android.net.Uri
import android.provider.OpenableColumns
import java.io.File
import java.io.InputStream
import java.nio.charset.Charset
import java.util.zip.ZipInputStream

/**
 * アプリ内に取り込んだ ROM・セーブ・ステート・パッチ・BIOS の置き場所をまとめて扱う。
 *   files/roms/      ROM 本体
 *   files/saves/     電池セーブ（.sav）
 *   files/states/    ステートセーブ（.ssN）と画面写真（.ssN.png）
 *   files/patches/   ROM ごとのパッチ（.ips / .ups / .bps）
 *   files/bios/      gba_bios.bin
 */
class RomStore(private val context: Context) {

    val romDir = dir("roms")
    private val saveDir = dir("saves")
    private val stateDir = dir("states")
    private val patchDir = dir("patches")
    private val biosDir = dir("bios")
    private val prefs = context.getSharedPreferences("roms", Context.MODE_PRIVATE)

    private fun dir(name: String) = File(context.filesDir, name).apply { mkdirs() }

    fun listRoms(): List<File> =
        (romDir.listFiles() ?: emptyArray())
            .filter { it.isFile && isRomName(it.name) }
            .sortedWith(compareByDescending<File> { lastPlayed(it) }.thenBy { it.name.lowercase() })

    fun lastPlayed(rom: File): Long = prefs.getLong("played:" + rom.name, 0L)

    fun markPlayed(rom: File) {
        prefs.edit().putLong("played:" + rom.name, System.currentTimeMillis()).apply()
    }

    fun deleteRom(rom: File) {
        rom.delete()
        patchFor(rom)?.delete()
        prefs.edit().remove("played:" + rom.name).apply()
    }

    // ---------- 取り込み ----------

    /** Uri から ROM を取り込む。zip なら中の ROM を取り出す。成功したら取り込んだファイルを返す */
    fun importRom(uri: Uri): File? {
        val name = displayName(uri) ?: "game.gba"
        if (name.lowercase().endsWith(".zip")) {
            return extractRomFromZip(uri, Charsets.UTF_8) ?: extractRomFromZip(uri, Charset.forName("MS932"))
        }
        val out = uniqueFile(romDir, sanitize(name))
        context.contentResolver.openInputStream(uri)?.use { input -> out.outputStream().use { input.copyTo(it) } }
            ?: return null
        if (isRomName(out.name)) return out
        // 拡張子が違っても中身が GBA / GB なら拡張子を付け直す
        val type = out.inputStream().use { romType(it) }
        if (type == null) {
            out.delete()
            return null
        }
        val renamed = uniqueFile(romDir, out.name + "." + type)
        return if (out.renameTo(renamed)) renamed else out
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
                        out.outputStream().use { zip.copyTo(it) }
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

    /** ROM にパッチを結びつける（起動時に自動で当てる） */
    fun importPatch(rom: File, uri: Uri): Boolean {
        val name = displayName(uri) ?: return false
        val ext = name.substringAfterLast('.', "").lowercase()
        if (ext !in PATCH_EXTS) return false
        patchFor(rom)?.delete()
        val out = File(patchDir, rom.name + "." + ext)
        context.contentResolver.openInputStream(uri)?.use { input -> out.outputStream().use { input.copyTo(it) } }
            ?: return false
        prefs.edit().putString("patchName:" + rom.name, name).apply()
        return true
    }

    fun patchFor(rom: File): File? =
        PATCH_EXTS.map { File(patchDir, rom.name + "." + it) }.firstOrNull { it.exists() }

    fun patchDisplayName(rom: File): String? =
        if (patchFor(rom) != null) prefs.getString("patchName:" + rom.name, null) else null

    fun removePatch(rom: File) {
        patchFor(rom)?.delete()
        prefs.edit().remove("patchName:" + rom.name).apply()
    }

    fun importBios(uri: Uri): Boolean {
        val out = biosFile()
        context.contentResolver.openInputStream(uri)?.use { input -> out.outputStream().use { input.copyTo(it) } }
            ?: return false
        if (out.length() != 16384L) { // GBA BIOS は 16KB
            out.delete()
            return false
        }
        return true
    }

    fun biosFile() = File(biosDir, "gba_bios.bin")
    fun hasBios() = biosFile().exists()
    fun removeBios() = biosFile().delete()

    // ---------- セーブ・ステート ----------

    /** パッチを当てているときは元の ROM と別のセーブにする */
    private fun saveKey(rom: File): String {
        val patch = patchFor(rom)
        val base = rom.name.substringBeforeLast('.')
        return if (patch != null) base + "+" + (patchDisplayName(rom)?.substringBeforeLast('.') ?: "patch") else base
    }

    fun saveFile(rom: File) = File(saveDir, saveKey(rom) + ".sav")
    fun stateFile(rom: File, slot: Int) = File(stateDir, saveKey(rom) + ".ss" + slot)
    fun stateThumb(rom: File, slot: Int) = File(stateDir, saveKey(rom) + ".ss" + slot + ".png")

    fun writeThumb(rom: File, slot: Int, pixels: IntArray, w: Int, h: Int) {
        val bmp = Bitmap.createBitmap(pixels, w, h, Bitmap.Config.ARGB_8888)
        stateThumb(rom, slot).outputStream().use { bmp.compress(Bitmap.CompressFormat.PNG, 100, it) }
        bmp.recycle()
    }

    // ---------- 小物 ----------

    private fun displayName(uri: Uri): String? {
        context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { c ->
            if (c.moveToFirst()) {
                val i = c.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                if (i >= 0) return c.getString(i)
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
        val ROM_EXTS = setOf("gba", "agb", "gb", "gbc", "cgb", "sgb", "dmg")
        val PATCH_EXTS = listOf("ips", "ups", "bps")
        fun isRomName(name: String) = name.substringAfterLast('.', "").lowercase() in ROM_EXTS
    }
}
