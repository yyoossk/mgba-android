package com.mgba.emulator

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.DocumentsContract

/**
 * セーブがないゲームを始めるとき、ほかのエミュレーターのセーブを自動で取り込む。
 * 探す場所：
 *  1) ROM フォルダの中（My Boy!・John GBA・Pizza Boy・RetroArch の「ROM と同じ場所に保存」は、ROM の隣に .sav / .srm を作る）
 *  2) 選んでもらったフォルダ（RetroArch の saves など。中のフォルダも 5 階層まで）
 * ROM と同じ名前（拡張子を除く。大文字・小文字は区別しない）の .srm / .sav のうち、いちばん新しいものを使う。
 * 形の違い（時計のデータ付きなど）は RomStore.importSave（SaveConvert）でそろえる。
 */
object OtherSaves {
    private const val KEY_TREE = "otherSaveTree"
    private const val KEY_SCAN = "otherSaveScan"
    private const val KEY_ASKED = "otherSaveAsked"
    val EXTS = setOf("srm", "sav")

    class Found(val name: String, val modified: Long, val uri: Uri)

    fun enabled(context: Context) = GameConfig.globalPrefs(context).getBoolean("autoImportSaves", true)
    fun folder(context: Context): Uri? = GameConfig.globalPrefs(context).getString(KEY_TREE, null)?.let(Uri::parse)

    fun setFolder(context: Context, uri: Uri?) {
        val p = GameConfig.globalPrefs(context)
        p.edit().apply { if (uri == null) remove(KEY_TREE).remove(KEY_SCAN) else putString(KEY_TREE, uri.toString()) }.putBoolean(KEY_ASKED, true).apply()
        if (uri != null) runCatching { context.contentResolver.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION) }
    }

    /** フォルダを選ぶ画面を、RetroArch のフォルダから開く（ないときは端末の一番上） */
    val retroArchUri: Uri = DocumentsContract.buildDocumentUri("com.android.externalstorage.documents", "primary:RetroArch")

    /** まだ一度も聞いていない・フォルダを選んでいない */
    fun shouldAsk(context: Context) = enabled(context) && folder(context) == null && !GameConfig.globalPrefs(context).getBoolean(KEY_ASKED, false)
    fun markAsked(context: Context) = GameConfig.globalPrefs(context).edit().putBoolean(KEY_ASKED, true).apply()

    fun isSaveName(name: String) = name.substringAfterLast('.', "").lowercase() in EXTS

    /** 見つけたセーブの一覧を文字にする（名前・更新日時・場所） */
    fun encode(list: List<Found>) = list.joinToString("\n") { it.name + "\t" + it.modified + "\t" + it.uri }
    private fun decode(s: String?) = (s ?: "").lines().mapNotNull { line ->
        val p = line.split('\t')
        if (p.size < 3) null else Found(p[0], p[1].toLongOrNull() ?: 0L, Uri.parse(p[2]))
    }

    /** 選んだフォルダの中を調べ直す（時間がかかるので裏で呼ぶ） */
    fun scan(context: Context): Int {
        val tree = folder(context) ?: return 0
        val found = ArrayList<Found>()
        walk(context, tree, DocumentsContract.getTreeDocumentId(tree), 0, found)
        GameConfig.globalPrefs(context).edit().putString(KEY_SCAN, encode(found)).apply()
        return found.size
    }

    /** フォルダの木を下りながら、セーブのファイルを集める（RomStore の ROM フォルダの調べ直しからも使う） */
    fun walk(context: Context, tree: Uri, docId: String, depth: Int, out: MutableList<Found>) {
        val children = DocumentsContract.buildChildDocumentsUriUsingTree(tree, docId)
        val cols = arrayOf(
            DocumentsContract.Document.COLUMN_DOCUMENT_ID,
            DocumentsContract.Document.COLUMN_DISPLAY_NAME,
            DocumentsContract.Document.COLUMN_MIME_TYPE,
            DocumentsContract.Document.COLUMN_LAST_MODIFIED,
            DocumentsContract.Document.COLUMN_SIZE,
        )
        runCatching {
            context.contentResolver.query(children, cols, null, null, null)?.use { c ->
                while (c.moveToNext()) {
                    val id = c.getString(0)
                    val name = c.getString(1) ?: continue
                    if (c.getString(2) == DocumentsContract.Document.MIME_TYPE_DIR) {
                        if (depth < 5) walk(context, tree, id, depth + 1, out)
                    } else if (isSaveName(name) && c.getLong(4) > 0) {
                        out += Found(name, c.getLong(3), DocumentsContract.buildDocumentUriUsingTree(tree, id))
                    }
                }
            }
        }
    }

    /** このゲームのセーブを探す（いちばん新しいもの） */
    fun find(context: Context, folderSaves: String?, romName: String): Found? {
        val base = romName.substringBeforeLast('.').lowercase()
        val all = decode(folderSaves) + decode(GameConfig.globalPrefs(context).getString(KEY_SCAN, null))
        return all.filter { it.name.substringBeforeLast('.').lowercase() == base }.maxByOrNull { it.modified }
    }
}
