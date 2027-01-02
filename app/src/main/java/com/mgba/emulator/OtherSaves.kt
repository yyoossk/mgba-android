package com.mgba.emulator

import android.content.Context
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

    fun enabled(context: Context) = runCatching { GameConfig.globalPrefs(context).getBoolean("autoImportSaves", true) }.getOrDefault(true)
    fun folder(context: Context): Uri? = runCatching { GameConfig.globalPrefs(context).getString(KEY_TREE, null) }.getOrNull()?.let(Uri::parse)

    fun setFolder(context: Context, uri: Uri?) {
        val p = GameConfig.globalPrefs(context)
        p.edit().apply { if (uri == null) remove(KEY_TREE).remove(KEY_SCAN) else putString(KEY_TREE, uri.toString()) }.putBoolean(KEY_ASKED, true).apply()
        if (uri != null) Folders.keep(context, uri, write = false)
    }

    /**
     * 選んだフォルダの使い方を聞いて決める：
     *   取り込む：セーブのないゲームを始めるとき、そのフォルダのセーブをこのアプリにコピーする（元のフォルダには書かない）
     *   使う：そのフォルダのセーブで遊び、止めたときにそのフォルダへ書き戻す（SaveSync）
     */
    fun chooseMode(context: Context, uri: Uri, done: () -> Unit) {
        PadDialog(context)
            .setTitle(R.string.other_save_mode_title)
            .setItems(arrayOf(context.getString(R.string.other_save_mode_import), context.getString(R.string.other_save_mode_use))) { _, which ->
                if (which == 0) {
                    setFolder(context, uri)
                    SaveSync.setFolder(context, null)
                } else {
                    SaveSync.setFolder(context, uri)
                    setFolder(context, null)
                    markAsked(context)
                }
                done()
            }
            .setOnCancelListener { done() }
            .show()
    }

    /** 今の設定の説明（設定の画面に出す） */
    fun summary(context: Context): String? {
        SaveSync.folder(context)?.let { return context.getString(R.string.other_save_using, Folders.label(it)) }
        folder(context)?.let { return context.getString(R.string.other_save_importing, Folders.label(it)) }
        return null
    }

    /** フォルダを選ぶ画面を、RetroArch のフォルダから開く（ないときは端末の一番上） */
    val retroArchUri: Uri = DocumentsContract.buildDocumentUri("com.android.externalstorage.documents", "primary:RetroArch")

    /** まだ一度も聞いていない・フォルダを選んでいない */
    fun shouldAsk(context: Context) = enabled(context) && folder(context) == null && !(runCatching { GameConfig.globalPrefs(context).getBoolean(KEY_ASKED, false) }.getOrDefault(false))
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
        Folders.walk(context, tree, 5) { e -> if (isSaveName(e.name) && e.size > 0) found += Found(e.name, e.modified, e.uri) }
        GameConfig.globalPrefs(context).edit().putString(KEY_SCAN, encode(found)).apply()
        return found.size
    }

    /**
     * 名前変更（RomRename）に合わせて、全体走査の控えから、その基名のセーブの行を捨てる。
     * 行の中の場所（URI）は文書の名前そのものを含むため、付け替え後の文書を指す形に
     * 書き換えることができない。控えは次回の走査で作り直されるもので、残しておくと
     * 旧名の行が実在しない場所を指し続けるため、捨てるのが正しい
     */
    fun forgetScanCache(context: Context, base: String) {
        val p = GameConfig.globalPrefs(context)
        val kept = decode(runCatching { p.getString(KEY_SCAN, null) }.getOrNull()).filter {
            !it.name.substringBeforeLast('.').equals(base, ignoreCase = true)
        }
        p.edit().putString(KEY_SCAN, encode(kept)).apply()
    }

    /** このゲームのセーブを探す（いちばん新しいもの） */
    fun find(context: Context, folderSaves: String?, romName: String): Found? {
        val base = romName.substringBeforeLast('.').lowercase()
        val all = decode(folderSaves) + decode(runCatching { GameConfig.globalPrefs(context).getString(KEY_SCAN, null) }.getOrNull())
        return all.filter { it.name.substringBeforeLast('.').lowercase() == base }.maxByOrNull { it.modified }
    }
}
