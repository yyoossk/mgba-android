package com.mgba.emulator

import android.Manifest
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Environment
import android.provider.DocumentsContract
import android.provider.Settings
import android.view.ViewGroup
import android.widget.ArrayAdapter
import android.widget.LinearLayout
import android.widget.ListView
import android.widget.TextView
import androidx.activity.result.ActivityResultCaller
import androidx.activity.result.contract.ActivityResultContracts
import androidx.documentfile.provider.DocumentFile
import java.io.File

/**
 * フォルダの指定。2 つの選び方がある：
 *   ・Android のファイル選択の画面（content:// の木）。ふつうはこれ。ただし「Download」やストレージのいちばん上などは選べない
 *   ・「すべてのファイルへのアクセス」を許可してもらって、このアプリの中の一覧から選ぶ（file:// のフォルダ）。どのフォルダでも選べる
 * どちらで選んだフォルダも、この中の関数（walk・docFile）で同じように扱える。
 */
object Folders {
    fun isFile(uri: Uri) = uri.scheme == "file"

    /** 「すべてのファイルへのアクセス」が許可されているか（Android 10 以下はストレージの許可） */
    fun hasAllFiles(context: Context): Boolean =
        if (Build.VERSION.SDK_INT >= 30) Environment.isExternalStorageManager()
        else context.checkSelfPermission(Manifest.permission.WRITE_EXTERNAL_STORAGE) == PackageManager.PERMISSION_GRANTED

    /** 表示用の名前（フォルダの場所） */
    fun label(uri: Uri): String =
        if (isFile(uri)) uri.path ?: uri.toString()
        else Uri.decode(uri.lastPathSegment ?: uri.toString())

    /** フォルダを DocumentFile として開く（書き込みにも使える） */
    fun docFile(context: Context, uri: Uri): DocumentFile? =
        if (isFile(uri)) uri.path?.let { DocumentFile.fromFile(File(it)) } else DocumentFile.fromTreeUri(context, uri)

    /** ファイルの名前（file:// と content:// のどちらでも） */
    fun fileName(context: Context, uri: Uri): String? {
        if (isFile(uri)) return uri.path?.let { File(it).name }
        return runCatching {
            context.contentResolver.query(uri, arrayOf(android.provider.OpenableColumns.DISPLAY_NAME), null, null, null)?.use { c ->
                if (c.moveToFirst()) c.getString(0) else null
            }
        }.getOrNull()
    }

    /** ファイルの大きさ（分からなければ -1） */
    fun fileSize(context: Context, uri: Uri): Long {
        if (isFile(uri)) return uri.path?.let { File(it).length() } ?: -1L
        return runCatching {
            context.contentResolver.query(uri, arrayOf(android.provider.OpenableColumns.SIZE), null, null, null)?.use { c ->
                if (c.moveToFirst()) c.getLong(0) else -1L
            } ?: -1L
        }.getOrDefault(-1L)
    }

    class Entry(val name: String, val uri: Uri, val size: Long, val modified: Long)

    /** フォルダの中を下りながら、ファイルを 1 つずつ渡す（maxDepth 階層まで） */
    fun walk(context: Context, folder: Uri, maxDepth: Int, visit: (Entry) -> Unit) {
        if (isFile(folder)) {
            fun go(dir: File, depth: Int) {
                for (f in dir.listFiles() ?: return) {
                    if (f.isDirectory) { if (depth < maxDepth && !f.name.startsWith(".")) go(f, depth + 1) }
                    else visit(Entry(f.name, Uri.fromFile(f), f.length(), f.lastModified()))
                }
            }
            folder.path?.let { go(File(it), 0) }
            return
        }
        val cols = arrayOf(
            DocumentsContract.Document.COLUMN_DOCUMENT_ID,
            DocumentsContract.Document.COLUMN_DISPLAY_NAME,
            DocumentsContract.Document.COLUMN_MIME_TYPE,
            DocumentsContract.Document.COLUMN_LAST_MODIFIED,
            DocumentsContract.Document.COLUMN_SIZE,
        )
        fun go(docId: String, depth: Int) {
            val children = DocumentsContract.buildChildDocumentsUriUsingTree(folder, docId)
            runCatching {
                context.contentResolver.query(children, cols, null, null, null)?.use { c ->
                    while (c.moveToNext()) {
                        val id = c.getString(0)
                        val name = c.getString(1) ?: continue
                        if (c.getString(2) == DocumentsContract.Document.MIME_TYPE_DIR) { if (depth < maxDepth) go(id, depth + 1) }
                        else visit(Entry(name, DocumentsContract.buildDocumentUriUsingTree(folder, id), c.getLong(4), c.getLong(3)))
                    }
                }
            }
        }
        go(DocumentsContract.getTreeDocumentId(folder), 0)
    }

    /** 選んだ Android の木のフォルダを、アプリを閉じても使えるようにしておく */
    fun keep(context: Context, uri: Uri, write: Boolean) {
        if (isFile(uri)) return
        val flags = Intent.FLAG_GRANT_READ_URI_PERMISSION or (if (write) Intent.FLAG_GRANT_WRITE_URI_PERMISSION else 0)
        runCatching { context.contentResolver.takePersistableUriPermission(uri, flags) }
    }
}

/**
 * フォルダを選ぶ流れ（画面ごとに 1 つ作る。作るのは画面ができるとき＝プロパティの初期化で）。
 * pick() を呼ぶと、「ふつうに選ぶ」「どのフォルダでも選ぶ（許可が必要）」のどちらにするか聞いてから選んでもらう。
 */
class FolderPicker(caller: ActivityResultCaller, private val context: () -> Context) {
    private var onPicked: ((Uri) -> Unit)? = null
    private var onCancel: (() -> Unit)? = null

    /*
     * 画面の再生成（回転・プロセスの作り直し）をまたぐためのキー方式。
     * ラムダは再生成で消えてしまうので、呼び出しに名前（キー）と文字列の引数を付け、
     * ホストが onSaveInstanceState でキーを残し、作り直された画面が on() で登録し直した受け口へ届ける。
     * （設定の BIOS 選択で使った保存・復元方式と同じ考え方）
     */
    private val keyed = HashMap<String, Pair<(Uri, String?) -> Unit, ((String?) -> Unit)?>>()
    private var pendingKey: String? = null
    private var pendingArg: String? = null

    /** キーに対する受け口を登録する（画面ができるときに呼ぶ。再生成のたびに登録し直される） */
    fun on(key: String, onPicked: (Uri, String?) -> Unit, onCancel: ((String?) -> Unit)? = null) {
        keyed[key] = onPicked to onCancel
    }

    /** 選択中（キー方式）の状態を残す。ホストの onSaveInstanceState から呼ぶ */
    fun savePending(outState: Bundle) {
        pendingKey?.let { outState.putString(STATE_KEY, it) }
        pendingArg?.let { outState.putString(STATE_ARG, it) }
    }

    /** 残した状態を戻す。ホストの onCreate で呼ぶ（結果はこの後に届く） */
    fun restorePending(savedInstanceState: Bundle?) {
        pendingKey = savedInstanceState?.getString(STATE_KEY)
        pendingArg = savedInstanceState?.getString(STATE_ARG)
    }

    private fun deliver(uri: Uri) {
        val key = pendingKey
        if (key != null) {
            pendingKey = null
            val arg = pendingArg; pendingArg = null
            keyed[key]?.first?.invoke(uri, arg)
            return
        }
        val cb = onPicked
        onPicked = null; onCancel = null
        cb?.invoke(uri)
    }

    private fun deliverCancel() {
        val key = pendingKey
        if (key != null) {
            pendingKey = null
            val arg = pendingArg; pendingArg = null
            keyed[key]?.second?.invoke(arg)
            return
        }
        val c = onCancel
        onPicked = null; onCancel = null
        c?.invoke()
    }

    private val tree = caller.registerForActivityResult(ActivityResultContracts.OpenDocumentTree()) { uri ->
        if (uri != null) deliver(uri) else deliverCancel()
    }

    /** 許可の画面から戻ってきたとき（Android 11 以上） */
    private val allFiles = caller.registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { afterPermission() }

    /** ストレージの許可（Android 10 以下） */
    private val storagePerm = caller.registerForActivityResult(ActivityResultContracts.RequestPermission()) { afterPermission() }

    private fun afterPermission() {
        if (Folders.hasAllFiles(context())) browse(Environment.getExternalStorageDirectory())
        else {
            android.widget.Toast.makeText(context(), R.string.folder_perm_denied, android.widget.Toast.LENGTH_LONG).show()
            deliverCancel()
        }
    }

    fun pick(initial: Uri? = null, onCancel: (() -> Unit)? = null, onPicked: (Uri) -> Unit) {
        this.onPicked = onPicked
        this.onCancel = onCancel
        pendingKey = null; pendingArg = null
        showHowToPick(initial)
    }

    /** キー方式で選ぶ（再生成されても、残したキーと引数で受け口へ届く） */
    fun pickKey(key: String, initial: Uri? = null, arg: String? = null) {
        onPicked = null; onCancel = null
        pendingKey = key
        pendingArg = arg
        showHowToPick(initial)
    }

    private fun showHowToPick(initial: Uri?) {
        val ctx = context()
        PadDialog(ctx)
            .setTitle(R.string.folder_pick_how)
            .setItems(arrayOf(ctx.getString(R.string.folder_pick_system), ctx.getString(R.string.folder_pick_any))) { _, which ->
                if (which == 0) tree.launch(initial) else pickAny()
            }
            .setOnCancelListener { cancel() }
            .show()
    }

    private fun cancel() = deliverCancel()

    /** どのフォルダでも選ぶ：許可がなければ、わけを説明してから許可の画面を出す */
    private fun pickAny() {
        val ctx = context()
        if (Folders.hasAllFiles(ctx)) { browse(Environment.getExternalStorageDirectory()); return }
        PadDialog(ctx)
            .setTitle(R.string.folder_perm_title)
            .setMessage(R.string.folder_perm_message)
            .setPositiveButton(R.string.folder_perm_open) { _, _ ->
                if (Build.VERSION.SDK_INT >= 30) {
                    val pkg = Uri.parse("package:" + ctx.packageName)
                    val intent = Intent(Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION, pkg)
                    runCatching { allFiles.launch(intent) }.onFailure { allFiles.launch(Intent(Settings.ACTION_MANAGE_ALL_FILES_ACCESS_PERMISSION)) }
                } else storagePerm.launch(Manifest.permission.WRITE_EXTERNAL_STORAGE)
            }
            .setNegativeButton(android.R.string.cancel) { _, _ -> cancel() }
            .setOnCancelListener { cancel() }
            .show()
    }

    /** このアプリの中のフォルダ一覧（上へ・中へ入る・このフォルダにする） */
    private fun browse(start: File) {
        val ctx = context()
        var dir = start
        val d = ctx.resources.displayMetrics.density
        val path = TextView(ctx).apply { setPadding((24 * d).toInt(), (8 * d).toInt(), (24 * d).toInt(), (8 * d).toInt()); textSize = 13f }
        val list = ListView(ctx)
        val root = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            addView(path)
            addView(list, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, (360 * d).toInt()))
        }
        val names = ArrayList<String>()
        val adapter = ArrayAdapter(ctx, android.R.layout.simple_list_item_1, names)
        list.adapter = adapter
        val storageRoots = listOf(File("/storage"))
        fun show(f: File) {
            dir = f
            path.text = f.path
            names.clear()
            if (f.parentFile != null && f.path != "/storage") names += ".."
            val children = if (f.path == "/storage") {
                // ストレージの一覧（本体・SD カード）
                (f.listFiles() ?: emptyArray()).filter { it.isDirectory && it.name != "self" && it.canRead() }
                    .map { it.name } + listOf("emulated/0")
            } else (f.listFiles() ?: emptyArray()).filter { it.isDirectory && !it.name.startsWith(".") }.map { it.name }.sortedBy { it.lowercase() }
            names += children.distinct()
            adapter.notifyDataSetChanged()
        }
        list.setOnItemClickListener { _, _, pos, _ ->
            val n = names[pos]
            show(if (n == "..") (dir.parentFile?.takeIf { dir.path != "/storage/emulated/0" } ?: storageRoots[0]) else File(dir, n))
        }
        show(start)
        PadDialog(ctx)
            .setTitle(R.string.folder_browse_title)
            .setView(root)
            .setPositiveButton(R.string.folder_browse_use) { _, _ ->
                deliver(Uri.fromFile(dir))
            }
            .setNegativeButton(android.R.string.cancel) { _, _ -> cancel() }
            .setOnCancelListener { cancel() }
            .show()
    }

    private companion object {
        const val STATE_KEY = "folderPickerKey"
        const val STATE_ARG = "folderPickerArg"
    }
}
