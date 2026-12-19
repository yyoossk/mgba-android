package com.mgba.emulator

import android.app.ActivityManager
import android.app.Application
import android.app.ApplicationExitInfo
import android.content.Context
import android.net.Uri
import android.os.Build
import androidx.documentfile.provider.DocumentFile
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** アプリ全体の起動時の処理：落ちたときの記録を仕掛ける（どのプロセスでも） */
class App : Application() {
    override fun onCreate() {
        super.onCreate()
        CrashLog.install(this)
        runCatching { SettingsReset.cleanupOnce(this) }
        // 利用者データの保存場所の移動（古い場所→開ける場所。移動したときだけ後で知らせる）
        UserData.migrateAsync(this)
    }
}

/**
 * 落ちたときの記録（ログファイル）。
 *  - Kotlin・Java で落ちたとき：その場で書く。
 *  - mGBA・Godot の中（ネイティブ）で落ちたときや、応答なし：次に起動したときに Android から理由を受け取って書く（Android 11 以降）。
 *  - アプリの中（files/logs）に最新の [MAX] 個だけ残し、古いものは自動で消す。
 *  - 設定で保存先のフォルダを選んでいれば、そこにも写す（そちらも最新の [MAX] 個まで）。
 */
object CrashLog {
    private const val MAX = 20
    private const val PREFS = "crashlog"

    fun dir(context: Context): File = File(context.filesDir, "logs").apply { mkdirs() }

    fun install(app: Application) {
        val prev = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { t, e ->
            runCatching {
                val sw = java.io.StringWriter()
                e.printStackTrace(java.io.PrintWriter(sw))
                write(app, "crash", "スレッド: ${t.name}\n\n$sw")
            }
            prev?.uncaughtException(t, e)
        }
    }

    private fun header(context: Context): String {
        val ver = runCatching { context.packageManager.getPackageInfo(context.packageName, 0).versionName }.getOrNull()
        return "mGBA for Android $ver\n" +
            "端末: ${Build.MANUFACTURER} / ${Build.BRAND} / ${Build.MODEL} / ${Build.DEVICE}\n" +
            "Android ${Build.VERSION.RELEASE} (API ${Build.VERSION.SDK_INT})\n" +
            "プロセス: ${processName()}\n"
    }

    private fun processName(): String =
        if (Build.VERSION.SDK_INT >= 28) Application.getProcessName() else runCatching { File("/proc/self/cmdline").readText().trim('\u0000') }.getOrDefault("?")

    /** 1 つ書いて、古いものを消し、保存先のフォルダにも写す */
    @Synchronized
    fun write(context: Context, kind: String, body: String, time: Long = System.currentTimeMillis()) {
        val stamp = SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(Date(time))
        val text = header(context) + "時刻: " + SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.US).format(Date(time)) + "\n\n" + body
        // 名前は秒までしかないので、同じ秒に 2 件書くと前のを上書きしていた。ぶつかったら番号を付けて別ファイルにする
        var f = File(dir(context), "mgba_${kind}_$stamp.txt")
        var k = 2
        while (f.exists()) {
            f = File(dir(context), "mgba_${kind}_${stamp}_$k.txt")
            k++
        }
        f.writeText(text)
        trim(dir(context).listFiles()?.toList() ?: emptyList()) { it.delete() }
        copyOut(context, f)
    }

    private fun trim(files: List<File>, delete: (File) -> Unit) {
        files.filter { it.name.startsWith("mgba_") && it.name.endsWith(".txt") }
            .sortedByDescending { it.lastModified() }.drop(MAX).forEach(delete)
    }

    /** 保存先のフォルダ（設定）。未設定なら null */
    fun folder(context: Context): Uri? =
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getString("folder", null)?.let(Uri::parse)

    fun setFolder(context: Context, uri: Uri?) {
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putString("folder", uri?.toString()).apply()
        if (uri != null) dir(context).listFiles()?.forEach { copyOut(context, it) }
    }

    private fun copyOut(context: Context, f: File) {
        val uri = folder(context) ?: return
        runCatching {
            if (Folders.isFile(uri)) {
                val d = File(uri.path ?: return)
                d.mkdirs()
                f.copyTo(File(d, f.name), overwrite = true)
                trim(d.listFiles()?.toList() ?: emptyList()) { it.delete() }
            } else {
                val d = DocumentFile.fromTreeUri(context, uri) ?: return
                if (d.findFile(f.name) == null) {
                    val out = d.createFile("text/plain", f.name.removeSuffix(".txt")) ?: return
                    context.contentResolver.openOutputStream(out.uri)?.use { o -> f.inputStream().use { it.copyTo(o) } }
                }
                d.listFiles().filter { (it.name ?: "").startsWith("mgba_") }
                    .sortedByDescending { it.lastModified() }.drop(MAX).forEach { it.delete() }
            }
        }
    }

    /** 前回、mGBA・Godot の中で落ちた・応答なしになった記録を Android から受け取って書く（起動時に呼ぶ） */
    fun collectExitReasons(context: Context) {
        if (Build.VERSION.SDK_INT < 30) return
        val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val last = prefs.getLong("lastExit", 0L)
        var newest = last
        val am = context.getSystemService(ActivityManager::class.java) ?: return
        val list = runCatching { am.getHistoricalProcessExitReasons(context.packageName, 0, 20) }.getOrNull() ?: return
        for (info in list.sortedBy { it.timestamp }) {
            if (info.timestamp <= last) continue
            newest = maxOf(newest, info.timestamp)
            val kind = when (info.reason) {
                ApplicationExitInfo.REASON_CRASH_NATIVE -> "native"
                ApplicationExitInfo.REASON_CRASH -> "crash"
                ApplicationExitInfo.REASON_ANR -> "anr"
                ApplicationExitInfo.REASON_LOW_MEMORY -> "lowmemory"
                else -> continue
            }
            if (kind == "crash") continue // Kotlin・Java の分はその場で書いている
            val trace = runCatching {
                info.traceInputStream?.use { s ->
                    if (kind == "native") "--- 落ちた場所（tombstone から読める文字だけ） ---\n" + printable(s.readBytes())
                    else s.bufferedReader().readText()
                }
            }.getOrNull() ?: ""
            val body = "理由: ${info.description ?: kind}\nプロセス: ${info.processName}\n状態: ${info.status}\n" +
                "メモリ: ${info.pss / 1024} MB\n\n" + trace + godotLog(context)
            runCatching { write(context, kind, body, info.timestamp) }
        }
        prefs.edit().putLong("lastExit", newest).apply()
    }

    /** 中身の読める文字の並び（4 文字以上）だけを取り出す（関数名・ライブラリ名など） */
    private fun printable(b: ByteArray): String {
        val out = StringBuilder()
        val cur = StringBuilder()
        for (x in b) {
            val c = x.toInt() and 0xFF
            if (c in 0x20..0x7E) cur.append(c.toChar())
            else {
                if (cur.length >= 4) out.append(cur).append('\n')
                cur.setLength(0)
            }
            if (out.length > 60000) break
        }
        if (cur.length >= 4) out.append(cur)
        return out.toString()
    }

    fun zipName(): String = "mgba_logs_" + SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(Date()) + ".zip"

    /** ログ（落ちたときの記録・3D の棚のログ・ふだんのログ）を zip にまとめて書く。入れた数を返す */
    fun writeZip(context: Context, uri: Uri): Int {
        val files = (dir(context).listFiles()?.toList() ?: emptyList()).filter { it.isFile && it.length() > 0 }
        var n = 0
        context.contentResolver.openOutputStream(uri)?.use { os ->
            java.util.zip.ZipOutputStream(os).use { z ->
                // 端末の情報と、今のアプリのログ（logcat）も入れる
                z.putNextEntry(java.util.zip.ZipEntry("device.txt"))
                z.write(header(context).toByteArray())
                z.closeEntry()
                runCatching {
                    val p = Runtime.getRuntime().exec(arrayOf("logcat", "-d", "-t", "3000"))
                    val bytes = p.inputStream.readBytes()
                    z.putNextEntry(java.util.zip.ZipEntry("logcat.txt"))
                    z.write(bytes)
                    z.closeEntry()
                }
                for (f in files.sortedBy { it.name }) {
                    z.putNextEntry(java.util.zip.ZipEntry(f.name))
                    f.inputStream().use { it.copyTo(z) }
                    z.closeEntry()
                    n++
                }
            }
        } ?: throw java.io.IOException("open failed")
        return n
    }

    /** 保存先のフォルダをファイルの画面で開く。開けなければ false */
    fun openFolder(context: Context): Boolean {
        val uri = folder(context) ?: return false
        val docUri: Uri = runCatching {
            if (Folders.isFile(uri)) {
                // /storage/emulated/0/xxx → 端末のファイルの画面で開ける形にする
                val path = uri.path ?: return false
                val root = android.os.Environment.getExternalStorageDirectory().absolutePath
                val rel = if (path.startsWith(root)) path.removePrefix(root).trimStart('/') else return false
                android.provider.DocumentsContract.buildDocumentUri("com.android.externalstorage.documents", "primary:$rel")
            } else {
                android.provider.DocumentsContract.buildDocumentUriUsingTree(uri, android.provider.DocumentsContract.getTreeDocumentId(uri))
            }
        }.getOrNull() ?: return false
        val tries = listOf(
            android.content.Intent(android.content.Intent.ACTION_VIEW).setDataAndType(docUri, "vnd.android.document/directory"),
            android.content.Intent(android.content.Intent.ACTION_VIEW).setDataAndType(docUri, android.provider.DocumentsContract.Document.MIME_TYPE_DIR),
            android.content.Intent(android.content.Intent.ACTION_VIEW, docUri),
        )
        for (i in tries) {
            i.addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK or android.content.Intent.FLAG_GRANT_READ_URI_PERMISSION)
            if (runCatching { context.startActivity(i) }.isSuccess) return true
        }
        return false
    }

    /** 3D の棚（Godot）が書いたログの最後のほう */
    private fun godotLog(context: Context): String {
        val f = listOf(File(context.filesDir, "logs/godot.log"), File(context.getExternalFilesDir(null), "logs/godot.log"))
            .firstOrNull { it.exists() } ?: return ""
        val t = runCatching { f.readText() }.getOrDefault("")
        return "\n\n--- 3D の棚（Godot）のログの最後 ---\n" + t.takeLast(8000)
    }
}
