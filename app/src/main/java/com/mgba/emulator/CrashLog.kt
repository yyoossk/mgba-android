package com.mgba.emulator

import android.app.ActivityManager
import android.app.Application
import android.app.ApplicationExitInfo
import android.content.Context
import android.os.Build
import android.os.Environment
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** アプリ全体の起動時の処理：落ちたときの記録を仕掛ける（どのプロセスでも） */
class App : Application() {
    override fun onCreate() {
        super.onCreate()
        CrashLog.install(this)
        // 書き込み系の起動処理は本体プロセスだけ（副プロセス :cart3d / :devcore の
        // 古い写しからの書き込みが、本体プロセスの同時期の書き込みを巻き戻したり、
        // 他プロセスで実行中の同期の「実行中」の印を消して中断と記録したりする
        // 窓を開かないように）。読み取りだけの処理は従来どおり全プロセスで走る
        if (isMainProcess()) {
            runCatching { SettingsReset.cleanupOnce(this) }
            // 同期の記録の形式の版の控え（移行の入口）
            runCatching { SyncState.migrateIfNeeded(this) }
            // 途中で落とされた同期の実行があれば、その旨を実行の記録へ残す
            runCatching { SyncLog.sweepInterrupted(this) }
        }
        // プロセスをまたぐ進み具合の控え（同期・裏ダウンロード）の置き場所。
        // 棚（:cart3d）側のパネルから本体プロセスの状態を読むために使う
        runCatching { SyncProgress.bind(this) }
        runCatching { Updater.bindApp(this) }
        // 時刻予約は WorkManager 側の保持が失われても戻るよう、起動のたびに張り直す
        runCatching { SyncSchedule.apply(this) }
        // 利用者データの保存場所の移動（古い場所→開ける場所。移動したときだけ後で知らせる）
        UserData.migrateAsync(this)
        // ログの保存場所の移動（古い場所→利用者データの基点の下の log フォルダー、種類別）
        CrashLog.migrateAsync(this)
    }

    /** このプロセスが本体プロセスか（プロセス名がパッケージ名と一致するか） */
    private fun isMainProcess(): Boolean {
        val n = if (Build.VERSION.SDK_INT >= 28) Application.getProcessName()
            else runCatching { File("/proc/self/cmdline").readText().trim('\u0000') }.getOrDefault("")
        return n == packageName
    }
}

/**
 * 落ちたときの記録（ログファイル）。
 *  - Kotlin・Java で落ちたとき：その場で書く。
 *  - mGBA・Godot の中（ネイティブ）で落ちたときや、応答なし：次に起動したときに Android から理由を受け取って書く（Android 11 以降）。
 *  - 置き場所は利用者データの基点（[UserData.root]）の下の log フォルダーで、種類別の
 *    下位フォルダーに分ける。全体で最新の [MAX] 個だけ残し、古いものは自動で消す。
 *  - 旧来の置き場所（files/logs と reports）に残っているものは、起動時に [migrate] が
 *    新しい場所へ移す（利用者データの移動と同じ作法：移したら元の場所からは消す）。
 */
object CrashLog {
    private const val MAX = 20
    private const val PREFS = "crashlog"

    /** ログ全体の基点（利用者データの基点の下の log フォルダー） */
    fun rootDir(context: Context): File = File(UserData.root(context), "log").apply { mkdirs() }

    /** 種類別の下位フォルダー名。落ちたときの記録（crash/native/anr/lowmemory）は crash にまとめる */
    private fun subfolder(kind: String): String =
        if (kind == "crash" || kind == "native" || kind == "anr" || kind == "lowmemory") "crash" else kind

    /** 種類ごとの置き場所 */
    fun dir(context: Context, kind: String): File = File(rootDir(context), subfolder(kind)).apply { mkdirs() }

    /** 診断の記録（音の診断・止まったときの報告）の置き場所 */
    fun reportDir(context: Context): File = File(rootDir(context), "diag").apply { mkdirs() }

    /** ログフォルダー配下の記録ファイル（mgba_*.txt）全部 */
    fun allFiles(context: Context): List<File> =
        rootDir(context).walkTopDown().filter { it.isFile && it.name.startsWith("mgba_") && it.name.endsWith(".txt") }.toList()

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

    /** 1 つ書いて、古いものを消す */
    @Synchronized
    fun write(context: Context, kind: String, body: String, time: Long = System.currentTimeMillis()) {
        val stamp = SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(Date(time))
        val text = header(context) + "時刻: " + SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.US).format(Date(time)) + "\n\n" + body
        // 名前は秒までしかないので、同じ秒に 2 件書くと前のを上書きしていた。ぶつかったら番号を付けて別ファイルにする
        var f = File(dir(context, kind), "mgba_${kind}_$stamp.txt")
        var k = 2
        while (f.exists()) {
            f = File(dir(context, kind), "mgba_${kind}_${stamp}_$k.txt")
            k++
        }
        f.writeText(text)
        trimKeepingCache(context, f)
    }

    /**
     * 記録ファイルの控え（このプロセスが把握している分と、その更新時刻）。
     * write のたびに置き場所全体を歩いて（walkTopDown）一覧を作り並べ替えると、
     * 取得の糸の上で同期的に走る診断記録（ロムハック取得の記録など）の費用が、
     * 置き場所のフォルダ・ファイルの数に比例して乗り続ける。初回だけディスクから
     * 読み、以後は書いた分を控えに足すだけで済ませる。他のプロセスが書いた分は
     * 控えに入らないため、その分は上限より少し多く残り得るが、消し過ぎには
     * ならず、記録される内容も変わらない
     */
    private var knownFiles: MutableList<Pair<File, Long>>? = null

    /** 上限（[MAX]）を超えた古い記録を消す（控えを使う。write の鍵の中から呼ぶ） */
    private fun trimKeepingCache(context: Context, written: File) {
        val known = knownFiles
            ?: allFiles(context).map { it to it.lastModified() }.toMutableList().also { knownFiles = it }
        known.removeAll { it.first.absolutePath == written.absolutePath }
        known += written to written.lastModified()
        val sorted = known.sortedByDescending { it.second }
        sorted.drop(MAX).forEach { it.first.delete() }
        knownFiles = sorted.take(MAX).toMutableList()
    }

    // ── 旧来の置き場所からの移動 ──────────────────────────────────────────

    private val migrateLock = Any()
    @Volatile private var migrateRunning = false

    /** 起動時に裏で移動を試す（App から呼ぶ。二重には走らせない） */
    fun migrateAsync(context: Context) {
        synchronized(migrateLock) { if (migrateRunning) return; migrateRunning = true }
        val app = context.applicationContext
        Thread {
            // プロセスをまたいで直列化する：この移行は全プロセスの起動で
            // 走るため、プロセス内の印だけでは別プロセスの移行と同時に走り、
            // 片方が移行済みの宛先ファイルを消すことがあった
            try {
                SyncLock.withCrossProcessLock(app) { migrate(app) }
            } catch (t: Throwable) { /* 移動の失敗で起動を止めない */ }
            synchronized(migrateLock) { migrateRunning = false }
        }.start()
    }

    /**
     * 旧来の置き場所に残っているログを、新しい場所（種類別）へ移す。
     *  - files/logs の mgba_*.txt：ファイル名の種類ごとに振り分ける。
     *  - reports フォルダー（音の診断・止まったときの報告）：diag へ。
     * 作法は利用者データの移動（[UserData.migrate]）と同じ：移動先に同名があれば
     * 中身のある方・新しい方を残し、元の場所のものは必ず消す。
     * godot.log は Godot が files/logs へ書き続けるため、対象にしない（読み取りは従来どおり）。
     */
    fun migrate(context: Context) {
        // 保存先を選ぶ設定は無くなったため、残っている値も消す（lastExit の控えは同じ保存先でも別キーで残す）
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().remove("folder").apply()
        val oldLogs = File(context.filesDir, "logs")
        if (oldLogs.isDirectory) {
            for (f in oldLogs.listFiles().orEmpty()) {
                if (!f.isFile || !f.name.startsWith("mgba_") || !f.name.endsWith(".txt")) continue
                val kind = f.name.removePrefix("mgba_").substringBefore('_')
                if (kind.isEmpty()) continue
                moveOne(f, File(dir(context, kind), f.name))
            }
            // 空になった旧フォルダーは消す（godot.log が残る場合はそのまま残す）
            if (oldLogs.listFiles()?.isEmpty() == true) oldLogs.delete()
        }
        val oldReports = File(context.getExternalFilesDir(null) ?: context.filesDir, "reports")
        if (oldReports.isDirectory) {
            for (f in oldReports.listFiles().orEmpty()) {
                if (f.isFile) moveOne(f, File(reportDir(context), f.name))
            }
            if (oldReports.listFiles()?.isEmpty() == true) oldReports.delete()
        }
    }

    /** ファイル 1 件を移す（[UserData] の移動と同じ作法）。移せたら true */
    private fun moveOne(src: File, dst: File): Boolean {
        if (!src.isFile) return false
        dst.parentFile?.mkdirs()
        if (dst.isFile) {
            val srcWins = src.length() > 0L && (dst.length() == 0L || src.lastModified() >= dst.lastModified())
            if (!srcWins) {
                src.delete()
                return false
            }
            dst.delete()
        }
        if (src.renameTo(dst)) return true
        val ok = runCatching {
            src.inputStream().use { input -> dst.outputStream().use { input.copyTo(it) } }
            dst.setLastModified(src.lastModified())
        }.isSuccess
        if (ok && dst.isFile && dst.length() == src.length()) {
            src.delete()
            return true
        }
        if (!dst.exists() || dst.length() != src.length()) dst.delete()
        return false
    }

    /** 前回、mGBA・Godot の中で落ちた・応答なしになった記録を Android から受け取って書く（起動時に呼ぶ） */
    fun collectExitReasons(context: Context) {
        if (Build.VERSION.SDK_INT < 30) return
        val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val last = runCatching { prefs.getLong("lastExit", 0L) }.getOrDefault(0L)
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
    fun writeZip(context: Context, uri: android.net.Uri): Int {
        // 新しい場所（種類別）の記録と、Godot のログ（files/logs に残る）を集める
        val files = (allFiles(context) + listOfNotNull(godotFile(context))).filter { it.isFile && it.length() > 0 }.distinct()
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
                // 同期の記録・状態も入れる（同期の不具合は端末内の記録が
                // 無いと追えないため。記録そのものは端末内にしか無い）
                val prefsDir = java.io.File(context.applicationInfo.dataDir, "shared_prefs")
                for (name in listOf("sync_log.xml", "sync_state.xml", "sync_metadata.xml")) {
                    val f = java.io.File(prefsDir, name)
                    if (f.isFile && f.length() > 0) {
                        z.putNextEntry(java.util.zip.ZipEntry(name))
                        f.inputStream().use { it.copyTo(z) }
                        z.closeEntry()
                        n++
                    }
                }
            }
        } ?: throw java.io.IOException("open failed")
        return n
    }

    /** 保存先のフォルダ（固定の新しい場所）をファイルの画面で開く。開けなければ false */
    fun openFolder(context: Context): Boolean = openDir(context, rootDir(context))

    /** 落ちたときのログのフォルダ（log/crash）をファイルの画面で開く。開けなければ false */
    fun openCrashFolder(context: Context): Boolean = openDir(context, dir(context, "crash"))

    /** 指定のフォルダをファイルの画面で開く。開けなければ false */
    private fun openDir(context: Context, target: File): Boolean {
        // /storage/emulated/0/xxx → 端末のファイルの画面で開ける形にする（アプリ内にある間は開けない）
        val path = target.absolutePath
        val root = Environment.getExternalStorageDirectory().absolutePath
        val rel = if (path.startsWith(root)) path.removePrefix(root).trimStart('/') else return false
        val authority = "com.android.externalstorage.documents"
        val docUri = runCatching { android.provider.DocumentsContract.buildDocumentUri(authority, "primary:$rel") }.getOrNull()
            ?: return false
        return openDocumentDir(context, docUri)
    }

    /**
     * 文書 URI のフォルダを、端末のファイル画面で「中身を見る形」で開く。開けなければ false。
     * ログのフォルダとセーブデータの場所で共用する（開き方を1か所に揃える）。
     *
     * 標準のファイル画面（DocumentsUI の FilesActivity）は、フォルダの文書 URI への
     * ACTION_VIEW（種類 vnd.android.document/directory）を「そのフォルダを開いて見せる」
     * 形で受ける。ただし暗黙の解決だけでは端末によって受け口が見つからずに終わるため、
     * まず画面そのものを明示的に指名して試す。
     * フォルダを選ぶ画面（ACTION_OPEN_DOCUMENT_TREE）は使わない。あれは選ぶための画面で、
     * 初期位置の指定も端末によって効かず、対象フォルダで開く形にならないため。
     */
    fun openDocumentDir(context: Context, docUri: android.net.Uri): Boolean {
        val dirType = android.provider.DocumentsContract.Document.MIME_TYPE_DIR
        val tries = ArrayList<android.content.Intent>()
        // 標準のファイル画面を明示的に指名する（見る形で開く本命）
        tries += android.content.Intent(android.content.Intent.ACTION_VIEW).setDataAndType(docUri, dirType)
            .setComponent(android.content.ComponentName("com.android.documentsui", "com.android.documentsui.files.FilesActivity"))
        tries += android.content.Intent(android.content.Intent.ACTION_VIEW).setDataAndType(docUri, dirType)
            .setPackage("com.android.documentsui")
        tries += android.content.Intent(android.content.Intent.ACTION_VIEW).setDataAndType(docUri, dirType)
            .setPackage("com.google.android.documentsui")
        // 暗黙の解決（端末の他のファイル画面が受ける場合）
        tries += android.content.Intent(android.content.Intent.ACTION_VIEW).setDataAndType(docUri, "vnd.android.document/directory")
        tries += android.content.Intent(android.content.Intent.ACTION_VIEW).setDataAndType(docUri, dirType)
        tries += android.content.Intent(android.content.Intent.ACTION_VIEW, docUri)
        for (i in tries) {
            i.addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK or android.content.Intent.FLAG_GRANT_READ_URI_PERMISSION)
            if (runCatching { context.startActivity(i) }.isSuccess) return true
        }
        return false
    }

    /** 3D の棚（Godot）が書いたログのファイル（置き場所は Godot 側で決まるため、従来の場所のまま） */
    private fun godotFile(context: Context): File? =
        listOf(File(context.filesDir, "logs/godot.log"), File(context.getExternalFilesDir(null), "logs/godot.log"))
            .firstOrNull { it.exists() }

    /** 3D の棚（Godot）が書いたログの最後のほう */
    private fun godotLog(context: Context): String {
        val f = godotFile(context) ?: return ""
        val t = runCatching { f.readText() }.getOrDefault("")
        return "\n\n--- 3D の棚（Godot）のログの最後 ---\n" + t.takeLast(8000)
    }
}
