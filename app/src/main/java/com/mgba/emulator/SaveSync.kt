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
        if (uri != null) Folders.keep(context, uri, write = true)
    }

    private fun baseName(romName: String) = romName.substringBeforeLast('.')

    private fun find(dir: DocumentFile, name: String): DocumentFile? =
        dir.listFiles().firstOrNull { it.isFile && it.name.equals(name, ignoreCase = true) }

    /** 起動する前：フォルダのほうが新しければ取り込む。取り込んだら true */
    fun syncIn(context: Context, romName: String, local: File): Boolean = runCatching {
        val tree = folder(context) ?: return false
        val dir = Folders.docFile(context, tree) ?: return false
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
        val dir = Folders.docFile(context, tree) ?: return false
        val base = baseName(romName)
        val targets = ArrayList<DocumentFile>()
        (find(dir, "$base.sav") ?: dir.createFile("application/octet-stream", "$base.sav"))?.let { targets += it }
        find(dir, "$base.srm")?.let { targets += it }
        var any = false
        for (t in targets) {
            val same = runCatching { context.contentResolver.openInputStream(t.uri)?.use { it.readBytes() }?.contentEquals(data) }.getOrNull() == true
            if (same) { any = true; continue }
            if (writeVerified(context, dir, t, data)) any = true
        }
        any
    }.getOrDefault(false)

    /*
     * 相手のファイルへ直接書くと、途中で失敗したときに相手のセーブが途中で切れた状態で残り、
     * 次の起動で syncIn がそれを「新しい」と判断して取り込んでしまう。
     * まず別のファイルに書いて読み戻して確かめ、そろってから入れ替える。
     * 入れ替え（名前の戻し）ができない提供者では、相手へ直接書く（そのときは書き戻した予備を残す）。
     */
    internal fun writeVerified(context: Context, dir: DocumentFile, target: DocumentFile, data: ByteArray): Boolean {
        val name = target.name ?: return false
        val tmpName = "$name.mgbatmp"
        find(dir, tmpName)?.delete()
        val tmp = dir.createFile("application/octet-stream", tmpName) ?: return false
        val wrote = runCatching {
            val os = context.contentResolver.openOutputStream(tmp.uri, "wt")
            if (os == null) false else { os.use { it.write(data) }; true }
        }.getOrDefault(false)
        val back = if (wrote) runCatching { context.contentResolver.openInputStream(tmp.uri)?.use { it.readBytes() } }.getOrNull() else null
        if (back == null || !back.contentEquals(data)) {
            tmp.delete()
            return false
        }
        target.delete()
        if (tmp.renameTo(name)) return true
        // 名前を戻せなかった：相手ファイルを作り直して直接書く。失敗したら、そろった予備（.mgbatmp）を残す
        val recreated = find(dir, name) ?: dir.createFile("application/octet-stream", name)
        val direct = recreated != null && runCatching {
            val os = context.contentResolver.openOutputStream(recreated.uri, "wt")
            if (os == null) false else { os.use { it.write(data) }; true }
        }.getOrDefault(false)
        if (direct) tmp.delete()
        return direct
    }
}
