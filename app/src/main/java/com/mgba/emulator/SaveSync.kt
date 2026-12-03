package com.mgba.emulator

import android.content.Context
import android.net.Uri
import androidx.documentfile.provider.DocumentFile
import java.io.File

/**
 * 第28弾：電池セーブを、パソコンの mGBA・RetroArch と同じフォルダで共有する。
 *   ・起動するとき：フォルダの「ROM の名前.sav」（RetroArch は .srm）のほうが新しければ、それを使う
 *   ・止めたとき：今のセーブをフォルダに書く（.srm があれば .srm も）
 *   フォルダは Android のフォルダ選び（OpenDocumentTree）で選び、許可を残しておく。
 */
object SaveSync {
    private const val KEY = "saveSyncTree"

    fun folder(context: Context): Uri? = GameConfig.globalPrefs(context).getString(KEY, null)?.let(Uri::parse)

    fun setFolder(context: Context, uri: Uri?) {
        GameConfig.globalPrefs(context).edit().apply { if (uri == null) remove(KEY) else putString(KEY, uri.toString()) }.apply()
        if (uri != null) runCatching {
            context.contentResolver.takePersistableUriPermission(uri, android.content.Intent.FLAG_GRANT_READ_URI_PERMISSION or android.content.Intent.FLAG_GRANT_WRITE_URI_PERMISSION)
        }
    }

    private fun baseName(romName: String) = romName.substringBeforeLast('.')

    private fun find(dir: DocumentFile, name: String): DocumentFile? =
        dir.listFiles().firstOrNull { it.isFile && it.name.equals(name, ignoreCase = true) }

    /** 起動する前：フォルダのほうが新しければ取り込む。取り込んだら true */
    fun syncIn(context: Context, romName: String, local: File): Boolean = runCatching {
        val tree = folder(context) ?: return false
        val dir = DocumentFile.fromTreeUri(context, tree) ?: return false
        val base = baseName(romName)
        val remote = listOfNotNull(find(dir, "$base.sav"), find(dir, "$base.srm")).maxByOrNull { it.lastModified() } ?: return false
        if (remote.length() <= 0) return false
        if (local.exists() && remote.lastModified() <= local.lastModified() + 2000) return false
        val bytes = context.contentResolver.openInputStream(remote.uri)?.use { it.readBytes() } ?: return false
        local.parentFile?.mkdirs()
        if (local.exists()) local.copyTo(File(local.path + ".beforesync"), overwrite = true)
        local.writeBytes(bytes)
        local.setLastModified(remote.lastModified())
        true
    }.getOrDefault(false)

    /** 止めたとき：今のセーブをフォルダに書く */
    fun syncOut(context: Context, romName: String, data: ByteArray?): Boolean = runCatching {
        if (data == null || data.isEmpty()) return false
        val tree = folder(context) ?: return false
        val dir = DocumentFile.fromTreeUri(context, tree) ?: return false
        val base = baseName(romName)
        val targets = ArrayList<DocumentFile>()
        (find(dir, "$base.sav") ?: dir.createFile("application/octet-stream", "$base.sav"))?.let { targets += it }
        find(dir, "$base.srm")?.let { targets += it }
        for (t in targets) {
            val same = runCatching { context.contentResolver.openInputStream(t.uri)?.use { it.readBytes() }?.contentEquals(data) }.getOrNull() == true
            if (same) continue
            context.contentResolver.openOutputStream(t.uri, "wt")?.use { it.write(data) }
        }
        targets.isNotEmpty()
    }.getOrDefault(false)
}
