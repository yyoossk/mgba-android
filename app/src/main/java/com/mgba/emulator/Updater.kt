package com.mgba.emulator

import android.app.Activity
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageInstaller
import android.content.pm.PackageManager
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.net.Uri
import android.os.Build
import android.provider.Settings
import android.widget.ProgressBar
import android.widget.Toast
import org.json.JSONObject
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.security.MessageDigest

/**
 * アプリの自動更新（GitHub のリリースから）
 * - 起動したとき（6 時間に 1 回まで）に最新のリリース apk-番号 を確かめる
 * - 新しければ裏でダウンロード（設定で Wi-Fi のときだけにできる）→「更新する」で入れる
 * - 入れるのは PackageInstaller（Android 12 以降、このアプリで入れた後はたいてい確認なしで更新できる）
 */
object Updater {
    private const val REPO = "yyoossk/mgba-android"
    private const val API = "https://api.github.com/repos/$REPO/releases/latest"
    private const val PAGE = "https://github.com/$REPO/releases/latest"
    private const val INTERVAL_MS = 6L * 3600 * 1000
    private const val ACTION_STATUS = "com.mgba.emulator.UPDATE_STATUS"

    class Release(val number: Int, val apkUrl: String, val size: Long, val notes: String, val version: String)

    val buildNumber: Int get() = BuildConfig.BUILD_NUMBER
    /** 表示用の版の名前（例：v1.0.0） */
    val versionLabel: String get() = "v" + BuildConfig.VERSION_NAME
    private val assetName get() = if (BuildConfig.FLAVOR == "dev") "mgba-emulator-dev.apk" else "mgba-emulator.apk"

    @Volatile private var busy = false

    private fun prefs(c: Context) = GameConfig.globalPrefs(c)
    private fun apkFile(c: Context, n: Int) = File(File(c.cacheDir, "update").apply { mkdirs() }, "apk-$n.apk")

    /** GitHub から最新のリリースを読む（裏のスレッドで呼ぶ） */
    fun fetchLatest(): Release? {
        val c = URL(API).openConnection() as HttpURLConnection
        c.connectTimeout = 10000
        c.readTimeout = 10000
        c.setRequestProperty("Accept", "application/vnd.github+json")
        try {
            if (c.responseCode != 200) throw java.io.IOException("HTTP ${c.responseCode}")
            val j = JSONObject(c.inputStream.bufferedReader().use { it.readText() })
            // ビルドの番号：説明の「Build: 番号」（v1.0.0 のような版の名前のタグ）。前のリリースはタグの「apk-番号」
            val body = j.optString("body")
            val n = Regex("""(?m)^Build: (\d+)""").find(body)?.groupValues?.get(1)?.toIntOrNull()
                ?: j.optString("tag_name").removePrefix("apk-").toIntOrNull() ?: return null
            val version = j.optString("tag_name").removePrefix("v")
            val assets = j.optJSONArray("assets") ?: return null
            for (i in 0 until assets.length()) {
                val a = assets.getJSONObject(i)
                if (a.optString("name") == assetName) {
                    val notes = body.lines().filter { it.startsWith("- ") }.take(15).joinToString("\n")
                    return Release(n, a.optString("browser_download_url"), a.optLong("size"), notes, version)
                }
            }
            return null
        } finally {
            c.disconnect()
        }
    }

    /** 起動したとき：設定が入っていて、前に確かめてから 6 時間たっていれば確かめる */
    fun checkIfDue(activity: Activity) {
        val p = prefs(activity)
        if (buildNumber <= 0 || busy || !p.getBoolean("updateAuto", true)) return
        val now = System.currentTimeMillis()
        if (now - p.getLong("updateCheckedAt", 0L) < INTERVAL_MS) {
            // ダウンロード済みで、まだ入れていない版があれば知らせる
            val n = p.getInt("updateReady", 0)
            if (n > buildNumber && n != p.getInt("updateSkip", 0) && apkFile(activity, n).exists()) offerInstall(activity, n, p.getString("updateNotes", "") ?: "")
            return
        }
        busy = true
        Thread {
            val rel = runCatching { fetchLatest() }.getOrNull()
            p.edit().putLong("updateCheckedAt", System.currentTimeMillis()).apply()
            if (rel == null || rel.number <= buildNumber || rel.number == p.getInt("updateSkip", 0)) { busy = false; return@Thread }
            val wifiOnly = p.getBoolean("updateWifiOnly", true)
            if (wifiOnly && !onUnmeteredNetwork(activity)) {
                busy = false
                activity.runOnUiThread { if (!activity.isFinishing) offer(activity, rel) }
                return@Thread
            }
            val ok = runCatching { download(activity, rel) { } }.isSuccess
            busy = false
            if (ok) activity.runOnUiThread { if (!activity.isFinishing) offerInstall(activity, rel.number, rel.notes) }
        }.apply { isDaemon = true }.start()
    }

    /** 設定の「今すぐ確かめる」 */
    fun checkNow(activity: Activity) {
        if (buildNumber <= 0) { toast(activity, activity.getString(R.string.update_local_build)); return }
        if (busy) return
        busy = true
        toast(activity, activity.getString(R.string.update_checking))
        Thread {
            val r = runCatching { fetchLatest() }
            prefs(activity).edit().putLong("updateCheckedAt", System.currentTimeMillis()).apply()
            busy = false
            activity.runOnUiThread {
                val rel = r.getOrNull()
                when {
                    r.isFailure -> toast(activity, activity.getString(R.string.update_failed, r.exceptionOrNull()?.message ?: ""))
                    rel == null || rel.number <= buildNumber -> toast(activity, activity.getString(R.string.update_latest, versionLabel))
                    else -> if (!activity.isFinishing) offer(activity, rel)
                }
            }
        }.apply { isDaemon = true }.start()
    }

    private fun onUnmeteredNetwork(c: Context): Boolean {
        val cm = c.getSystemService(ConnectivityManager::class.java) ?: return false
        val caps = cm.getNetworkCapabilities(cm.activeNetwork) ?: return false
        return caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_METERED)
    }

    private fun message(c: Context, version: String, sizeBytes: Long, notes: String): String {
        val mb = if (sizeBytes > 0) String.format(java.util.Locale.ROOT, "%.1f", sizeBytes / 1048576.0) else "?"
        return c.getString(R.string.update_message, versionLabel, "v" + version.removePrefix("v"), mb, notes).trimEnd()
    }

    /** まだダウンロードしていない新しい版：ダウンロードして入れるか聞く */
    private fun offer(activity: Activity, rel: Release) {
        PadDialog(activity)
            .setTitle(R.string.update_title)
            .setMessage(message(activity, rel.version, rel.size, rel.notes))
            .setPositiveButton(R.string.update_install) { _, _ -> downloadWithProgress(activity, rel) }
            .setNeutralButton(R.string.update_skip) { _, _ -> prefs(activity).edit().putInt("updateSkip", rel.number).apply() }
            .setNegativeButton(R.string.update_later, null)
            .show()
    }

    /** ダウンロード済みの新しい版：入れるか聞く */
    private fun offerInstall(activity: Activity, n: Int, notes: String) {
        val f = apkFile(activity, n)
        val version = prefs(activity).getString("updateVersion", "") ?: ""
        PadDialog(activity)
            .setTitle(R.string.update_ready_title)
            .setMessage(message(activity, version, f.length(), notes))
            .setPositiveButton(R.string.update_install) { _, _ -> install(activity, f) }
            .setNeutralButton(R.string.update_skip) { _, _ -> prefs(activity).edit().putInt("updateSkip", n).apply() }
            .setNegativeButton(R.string.update_later, null)
            .show()
    }

    private fun downloadWithProgress(activity: Activity, rel: Release) {
        val f = apkFile(activity, rel.number)
        if (f.exists() && (rel.size <= 0 || f.length() == rel.size)) { install(activity, f); return }
        val bar = ProgressBar(activity, null, android.R.attr.progressBarStyleHorizontal).apply {
            max = 100
            val pad = (20 * resources.displayMetrics.density).toInt()
            setPadding(pad, pad, pad, 0)
        }
        // 取り消しは画面のスレッドで立て、ダウンロードのスレッドで読む（ただの変数だと見えないことがある）
        val cancelled = java.util.concurrent.atomic.AtomicBoolean(false)
        val dlg = PadDialog(activity)
            .setTitle(activity.getString(R.string.update_downloading, 0))
            .setView(bar)
            .setNegativeButton(android.R.string.cancel) { _, _ -> cancelled.set(true) }
            .setCancelable(false)
            .show()
        Thread {
            val r = runCatching {
                download(activity, rel) { pct ->
                    if (cancelled.get()) throw java.io.InterruptedIOException()
                    activity.runOnUiThread { bar.progress = pct; dlg.setTitle(activity.getString(R.string.update_downloading, pct)) }
                }
            }
            activity.runOnUiThread {
                runCatching { dlg.dismiss() }
                if (cancelled.get() || activity.isFinishing) return@runOnUiThread
                if (r.isSuccess) install(activity, f)
                else toast(activity, activity.getString(R.string.update_download_failed, r.exceptionOrNull()?.message ?: ""))
            }
        }.apply { isDaemon = true }.start()
    }

    /** ダウンロード（途中のファイルは .part。終わったら名前を変える） */
    private fun download(c: Context, rel: Release, progress: (Int) -> Unit) {
        val f = apkFile(c, rel.number)
        if (f.exists() && (rel.size <= 0 || f.length() == rel.size)) return
        f.parentFile?.listFiles()?.forEach { if (it != f) it.delete() } // 古い版のファイルは消す
        val part = File(f.path + ".part")
        val conn = URL(rel.apkUrl).openConnection() as HttpURLConnection
        conn.connectTimeout = 15000
        conn.readTimeout = 30000
        try {
            if (conn.responseCode != 200) throw java.io.IOException("HTTP ${conn.responseCode}")
            val total = conn.contentLengthLong.takeIf { it > 0 } ?: rel.size
            var done = 0L
            var lastPct = -1
            conn.inputStream.use { input ->
                part.outputStream().use { out ->
                    val buf = ByteArray(64 * 1024)
                    while (true) {
                        val n = input.read(buf)
                        if (n < 0) break
                        out.write(buf, 0, n)
                        done += n
                        if (total > 0) {
                            val pct = (done * 100 / total).toInt()
                            if (pct != lastPct) { lastPct = pct; progress(pct) }
                        }
                    }
                }
            }
            if (total > 0 && done != total) throw java.io.IOException("$done / $total")
            if (!part.renameTo(f)) throw java.io.IOException("rename")
        } finally {
            conn.disconnect()
            part.delete()
        }
        prefs(c).edit().putInt("updateReady", rel.number).putString("updateNotes", rel.notes).putString("updateVersion", rel.version).apply()
    }

    /** 署名の鍵のかたまり（SHA-256）。読めなければ null */
    @Suppress("DEPRECATION")
    private fun signerDigests(info: android.content.pm.PackageInfo?): Set<String>? {
        info ?: return null
        val sigs = if (Build.VERSION.SDK_INT >= 28) {
            val si = info.signingInfo ?: return null
            if (si.hasMultipleSigners()) si.apkContentsSigners else si.signingCertificateHistory
        } else info.signatures
        sigs ?: return null
        val md = MessageDigest.getInstance("SHA-256")
        return sigs.map { s -> md.digest(s.toByteArray()).joinToString("") { "%02x".format(it) } }.toSet()
    }

    @Suppress("DEPRECATION")
    private fun signaturesMatch(c: Context, apk: File): Boolean {
        val flag = if (Build.VERSION.SDK_INT >= 28) PackageManager.GET_SIGNING_CERTIFICATES else PackageManager.GET_SIGNATURES
        val mine = signerDigests(runCatching { c.packageManager.getPackageInfo(c.packageName, flag) }.getOrNull()) ?: return true
        val pi = c.packageManager.getPackageArchiveInfo(apk.path, flag) ?: return true
        pi.applicationInfo?.let { it.sourceDir = apk.path; it.publicSourceDir = apk.path }
        val theirs = signerDigests(pi) ?: return true // 読めないときは入れてみる（だめなら Android が断る）
        return mine.any { it in theirs }
    }

    /** 入れる（不明なアプリのインストールの許可がなければ、許可の画面へ） */
    fun install(activity: Activity, apk: File) {
        val pm = activity.packageManager
        if (!signaturesMatch(activity, apk)) {
            PadDialog(activity)
                .setTitle(R.string.update_title)
                .setMessage(activity.getString(R.string.update_sign_mismatch, activity.getString(R.string.menu_backup_export)))
                .setPositiveButton(R.string.update_open_page) { _, _ ->
                    runCatching { activity.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(PAGE))) }
                }
                .setNegativeButton(android.R.string.cancel, null)
                .show()
            return
        }
        if (!pm.canRequestPackageInstalls()) {
            PadDialog(activity)
                .setTitle(R.string.update_title)
                .setMessage(R.string.update_allow_install)
                .setPositiveButton(R.string.update_open_settings) { _, _ ->
                    runCatching {
                        activity.startActivity(Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, Uri.parse("package:" + activity.packageName)))
                    }
                }
                .setNegativeButton(android.R.string.cancel, null)
                .show()
            return
        }
        var sessionId = -1
        var committed = false
        runCatching {
            val installer = pm.packageInstaller
            val params = PackageInstaller.SessionParams(PackageInstaller.SessionParams.MODE_FULL_INSTALL)
            params.setAppPackageName(activity.packageName)
            params.setSize(apk.length())
            if (Build.VERSION.SDK_INT >= 31) params.setRequireUserAction(PackageInstaller.SessionParams.USER_ACTION_NOT_REQUIRED)
            val id = installer.createSession(params)
            sessionId = id
            installer.openSession(id).use { s ->
                apk.inputStream().use { input ->
                    s.openWrite("update.apk", 0, apk.length()).use { out ->
                        input.copyTo(out)
                        s.fsync(out)
                    }
                }
                val flags = PendingIntent.FLAG_UPDATE_CURRENT or (if (Build.VERSION.SDK_INT >= 31) PendingIntent.FLAG_MUTABLE else 0)
                val pi = PendingIntent.getBroadcast(activity, id,
                    Intent(activity, UpdateReceiver::class.java).setAction(ACTION_STATUS), flags)
                s.commit(pi.intentSender)
                committed = true
            }
        }.onFailure {
            // 途中で失敗したらセッションを破棄する（前は閉じただけで残り、使われないセッションがたまっていた）
            if (!committed && sessionId >= 0) runCatching { pm.packageInstaller.abandonSession(sessionId) }
            toast(activity, activity.getString(R.string.update_install_failed, it.message ?: ""))
        }
    }

    private fun toast(c: Context, s: String) = Toast.makeText(c, s, Toast.LENGTH_LONG).show()

    /** PackageInstaller の結果：確認が要るときは確認の画面を出す */
    class UpdateReceiver : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            when (val st = intent.getIntExtra(PackageInstaller.EXTRA_STATUS, PackageInstaller.STATUS_FAILURE)) {
                PackageInstaller.STATUS_PENDING_USER_ACTION -> {
                    @Suppress("DEPRECATION")
                    val confirm = if (Build.VERSION.SDK_INT >= 33) intent.getParcelableExtra(Intent.EXTRA_INTENT, Intent::class.java)
                                  else intent.getParcelableExtra(Intent.EXTRA_INTENT)
                    confirm?.let { runCatching { context.startActivity(it.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) } }
                }
                PackageInstaller.STATUS_SUCCESS -> Unit
                PackageInstaller.STATUS_FAILURE_ABORTED -> Unit // 「キャンセル」を押した
                else -> {
                    val msg = intent.getStringExtra(PackageInstaller.EXTRA_STATUS_MESSAGE) ?: "status $st"
                    toast(context, context.getString(R.string.update_install_failed, msg))
                }
            }
        }
    }
}
