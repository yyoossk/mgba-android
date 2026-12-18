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
 * - 起動したときと一覧へ戻ったとき（6 時間に 1 回まで）に最新のリリース apk-番号 を確かめる
 * - 自動確認は設定で Wi-Fi のときだけにできる（初期は Wi-Fi のみ。モバイル回線では先送りし、
 *   門番も失敗記録も残さない。手動の「今すぐ確かめる」はどの回線でも確かめる）
 * - 新しければ裏でダウンロード（設定で Wi-Fi のときだけにできる）→「更新する」で入れる
 * - 裏ダウンロードの進み具合は一覧の細い帯に出し、帯から止められる（項目3）
 * - チェックの結論（日時・最新／あり／失敗）は記録し、設定の「前回の確認」に出す（項目4）
 * - 確かめるのに失敗したときは「確かめた時刻」を進めない（次に起動・再開したときにやり直す。
 *   前は失敗しても 6 時間あける決まりだったので、失敗が続くと何も出ないままになっていた）
 * - 入れるのは PackageInstaller（Android 12 以降、このアプリで入れた後はたいてい確認なしで更新できる）
 */
object Updater {
    private const val REPO = "yyoossk/mgba-android"
    private const val API = "https://api.github.com/repos/$REPO/releases/latest"
    private const val PAGE = "https://github.com/$REPO/releases/latest"
    /** 予備経路（API を使わない）：リリースの Atom フィード。先頭の項目が最新のリリース */
    private const val ATOM = "https://github.com/$REPO/releases.atom"
    private const val INTERVAL_MS = 6L * 3600 * 1000
    private const val ACTION_STATUS = "com.mgba.emulator.UPDATE_STATUS"

    class Release(val number: Int, val apkUrl: String, val size: Long, val notes: String, val version: String)

    val buildNumber: Int get() = BuildConfig.BUILD_NUMBER
    /** 表示用の版の名前（例：v1.0.0） */
    val versionLabel: String get() = "v" + BuildConfig.VERSION_NAME
    private val assetName get() = if (BuildConfig.FLAVOR == "dev") "mgba-emulator-dev.apk" else "mgba-emulator.apk"

    @Volatile private var busy = false
    /** 設定の「今すぐ確かめる」専用の実行中フラグ（裏の自動ダウンロードと取り合わない） */
    @Volatile private var checkingNow = false
    /** ダウンロード済みの版をこのプロセスで既に知らせた番号（再開のたびに出し直さない） */
    @Volatile private var offeredReady = 0
    /** いま落としている版の番号（0 = 落としていない）。古いファイルの掃除で、
     *  落としている最中の .part を消さないための印（項目4：自動掃除） */
    @Volatile private var downloading = 0

    private val mainHandler = android.os.Handler(android.os.Looper.getMainLooper())

    // ---- 裏ダウンロードの進み具合（項目3：一覧の細い帯に出す） ----
    /** 裏ダウンロードの状態。active の間だけ帯を出す。pct は 0〜100 */
    class BgState(val active: Boolean, val number: Int, val pct: Int)
    @Volatile private var bg = BgState(false, 0, -1)
    private val bgCancel = java.util.concurrent.atomic.AtomicBoolean(false)
    private val bgListeners = ArrayList<() -> Unit>()

    fun bgState(): BgState = bg
    fun addBgListener(l: () -> Unit) { synchronized(bgListeners) { if (l !in bgListeners) bgListeners += l } }
    fun removeBgListener(l: () -> Unit) { synchronized(bgListeners) { bgListeners -= l } }

    private fun setBg(active: Boolean, number: Int, pct: Int) {
        bg = BgState(active, number, pct)
        val ls = synchronized(bgListeners) { bgListeners.toList() }
        if (ls.isNotEmpty()) mainHandler.post { for (l in ls) runCatching { l() } }
    }

    /** 一覧の帯の「キャンセル」：裏ダウンロードを止める。.part は続き用に残り、
     *  「確かめた時刻」は進めない（取り消しはチェックの結論ではないため） */
    fun cancelBackgroundDownload() { bgCancel.set(true) }

    // ---- 前回のチェックの記録（項目4：設定の「前回の確認」に出す） ----
    const val CHECK_NONE = 0
    const val CHECK_LATEST = 1
    const val CHECK_AVAILABLE = 2
    const val CHECK_FAILED = 3

    class LastCheck(val at: Long, val result: Int, val number: Int, val error: String)

    fun lastCheck(c: Context): LastCheck {
        val p = prefs(c)
        return LastCheck(
            p.getLong("updateLastAt", 0L),
            p.getInt("updateLastResult", CHECK_NONE),
            p.getInt("updateLastNumber", 0),
            p.getString("updateLastError", "") ?: ""
        )
    }

    private val checkListeners = ArrayList<() -> Unit>()
    fun addCheckListener(l: () -> Unit) { synchronized(checkListeners) { if (l !in checkListeners) checkListeners += l } }
    fun removeCheckListener(l: () -> Unit) { synchronized(checkListeners) { checkListeners -= l } }

    /** チェックの結論を記録する（自動・手動の両方の結論点から呼ぶ）。
     *  updateCheckedAt（間隔の門番）とは別の置き場で、門番の意味は変えない。
     *  設定画面が開いていれば、その場で副題を直してもらうために知らせる */
    private fun recordCheck(c: Context, result: Int, number: Int, error: String) {
        prefs(c).edit()
            .putLong("updateLastAt", System.currentTimeMillis())
            .putInt("updateLastResult", result)
            .putInt("updateLastNumber", number)
            .putString("updateLastError", error)
            .apply()
        val ls = synchronized(checkListeners) { checkListeners.toList() }
        if (ls.isNotEmpty()) mainHandler.post { for (l in ls) runCatching { l() } }
    }

    private fun prefs(c: Context) = GameConfig.globalPrefs(c)
    private fun apkFile(c: Context, n: Int) = File(File(c.cacheDir, "update").apply { mkdirs() }, "apk-$n.apk")

    /**
     * 古い版のダウンロードファイルの掃除（項目4）。
     * 残すのは：いま落としている版（downloading）、入れる確認待ちの版（updateReady で
     * 今の版より新しいもの）、呼び出し側が指定した最新の版（keepLatest）。
     * それ以外の apk-N.apk / apk-N.apk.part は消す。入れた済みの版（今の版以下）の
     * 「用意できた」記録も消す（入れた後は知らせる対象ではないため）。
     * 落としている最中の版と、確認待ちの版のファイルには触らない。
     */
    private fun sweepStale(c: Context, keepLatest: Int, keepReady: Boolean = true) {
        val p = prefs(c)
        val ready = p.getInt("updateReady", 0)
        if (ready in 1..buildNumber || !keepReady) {
            p.edit().remove("updateReady").remove("updateNotes").remove("updateVersion").apply()
        }
        val keep = HashSet<Int>()
        if (keepLatest > buildNumber) keep += keepLatest
        if (keepReady && ready > buildNumber) keep += ready
        if (downloading > 0) keep += downloading
        val dir = File(c.cacheDir, "update")
        val re = Regex("""apk-(\d+)\.apk(\.part)?""")
        dir.listFiles()?.forEach { f ->
            val n = re.matchEntire(f.name)?.groupValues?.get(1)?.toIntOrNull() ?: return@forEach
            if (n !in keep) runCatching { f.delete() }
        }
    }

    /** GitHub から最新のリリースを読む（裏のスレッドで呼ぶ）。
     *  本経路は REST API。API は IP ごとの回数制限（無認証は 1 時間に 60 回）があり、
     *  制限にかかったり応答が読めなかったりするとチェック自体が失敗していた。
     *  API が失敗したときだけ、API を使わない予備経路（Atom フィード）で同じ結論を取りに行く。
     *  予備経路の成功もチェックの結論として扱う（呼び出し側の記録・門番は成功として進む）。
     *  両方とも失敗したら、本経路の失敗をそのまま投げる（失敗の理由の表示は今までどおり） */
    fun fetchLatest(): Release? {
        try {
            return fetchLatestViaApi()
        } catch (e: Exception) {
            try {
                return fetchLatestViaAtom()
            } catch (e2: Exception) {
                throw e
            }
        }
    }

    /** 本経路：REST API から最新のリリースを読む */
    private fun fetchLatestViaApi(): Release {
        val c = URL(API).openConnection() as HttpURLConnection
        c.connectTimeout = 10000
        c.readTimeout = 10000
        c.setRequestProperty("Accept", "application/vnd.github+json")
        try {
            if (c.responseCode != 200) throw java.io.IOException("HTTP ${c.responseCode}")
            val j = JSONObject(c.inputStream.bufferedReader().use { it.readText() })
            // ビルドの番号：説明の「Build: 番号」（v1.0.0 のような版の名前のタグ）。前のリリースはタグの「apk-番号」
            // 読めなかったときは null で返さず失敗として投げる（前は null が「最新です」と誤って出ていた）
            val body = j.optString("body")
            val n = Regex("""(?m)^Build: (\d+)""").find(body)?.groupValues?.get(1)?.toIntOrNull()
                ?: j.optString("tag_name").removePrefix("apk-").toIntOrNull()
                ?: throw java.io.IOException("no build number in the latest release")
            val version = j.optString("tag_name").removePrefix("v")
            val assets = j.optJSONArray("assets") ?: throw java.io.IOException("no assets in the latest release")
            for (i in 0 until assets.length()) {
                val a = assets.getJSONObject(i)
                if (a.optString("name") == assetName) {
                    val notes = body.lines().filter { it.startsWith("- ") }.take(15).joinToString("\n")
                    return Release(n, a.optString("browser_download_url"), a.optLong("size"), notes, version)
                }
            }
            throw java.io.IOException("asset $assetName not found in the latest release")
        } finally {
            c.disconnect()
        }
    }

    /** XML の実体参照を戻す（Atom フィードの本文は整形済み HTML が実体参照で入っている） */
    private fun unescapeXml(s: String): String = s
        .replace("&lt;", "<")
        .replace("&gt;", ">")
        .replace("&quot;", "\"")
        .replace("&apos;", "'")
        .replace("&#39;", "'")
        .replace("&amp;", "&")

    /** HTML のタグを取り除いて文字だけにする（予備経路のメモ用） */
    private fun stripTags(s: String): String = unescapeXml(s.replace(Regex("""<[^>]+>"""), "")).trim()

    /** ダウンロード先の大きさだけを HEAD で確かめる（予備経路用）。
     *  404 のときは素材そのものが無いので失敗として投げる。大きさが取れないときは 0（不明）で、
     *  呼び出し側とダウンロード側は大きさ不明でも動く作りになっている */
    private fun headSize(url: String): Long {
        val c = URL(url).openConnection() as HttpURLConnection
        c.connectTimeout = 10000
        c.readTimeout = 10000
        c.requestMethod = "HEAD"
        try {
            if (c.responseCode == 404) throw java.io.IOException("asset $assetName not found in the latest release")
            return if (c.responseCode == 200) c.contentLengthLong else 0L
        } catch (e: java.io.IOException) {
            if (e.message?.contains("not found") == true) throw e
            return 0L
        } finally {
            c.disconnect()
        }
    }

    /** 予備経路：REST API を使わず、リリースの Atom フィードから最新のリリースを読む。
     *  フィードの先頭の項目が最新のリリース。タグは項目のリンク（…/releases/tag/タグ）、
     *  番号は本文の「Build: 番号」から取る（API 経路と同じ決まり）。
     *  本文は整形済み HTML なので、メモは API 経路の「- 」行にあたる <li> の中身から拾う。
     *  apk の URL は API が返す browser_download_url と同じ形を組み立てる */
    private fun fetchLatestViaAtom(): Release {
        val c = URL(ATOM).openConnection() as HttpURLConnection
        c.connectTimeout = 10000
        c.readTimeout = 10000
        val xml: String
        try {
            if (c.responseCode != 200) throw java.io.IOException("HTTP ${c.responseCode} (feed)")
            xml = c.inputStream.bufferedReader().use { it.readText() }
        } finally {
            c.disconnect()
        }
        val entry = Regex("""<entry>(.*?)</entry>""", RegexOption.DOT_MATCHES_ALL)
            .find(xml)?.groupValues?.get(1)
            ?: throw java.io.IOException("no entry in the releases feed")
        val tag = Regex("""href="https://github\.com/""" + Regex.escape(REPO) + """/releases/tag/([^"]+)"""")
            .find(entry)?.groupValues?.get(1)
            ?: throw java.io.IOException("no release tag in the releases feed")
        val content = Regex("""<content[^>]*>(.*?)</content>""", RegexOption.DOT_MATCHES_ALL)
            .find(entry)?.groupValues?.get(1)
            ?: throw java.io.IOException("no content in the releases feed")
        val bodyHtml = unescapeXml(content)
        val n = Regex("""Build: (\d+)""").find(bodyHtml)?.groupValues?.get(1)?.toIntOrNull()
            ?: tag.removePrefix("apk-").toIntOrNull()
            ?: throw java.io.IOException("no build number in the releases feed")
        val notes = Regex("""<li>(.*?)</li>""", RegexOption.DOT_MATCHES_ALL).findAll(bodyHtml)
            .map { stripTags(it.groupValues[1]) }
            .filter { it.isNotEmpty() }
            .take(15)
            .joinToString("\n")
        val apkUrl = "https://github.com/$REPO/releases/download/$tag/$assetName"
        return Release(n, apkUrl, headSize(apkUrl), notes, tag.removePrefix("v"))
    }

    private fun stampChecked(p: android.content.SharedPreferences) =
        p.edit().putLong("updateCheckedAt", System.currentTimeMillis()).apply()

    /** 画面が前面にあるときだけ [block] を画面のスレッドで実行する。前面でなければ実行しない
     *  （呼び出し側は「確かめた時刻」を進めていないので、次の起動・再開で知らせ直せる） */
    private fun present(activity: Activity, block: () -> Unit) {
        activity.runOnUiThread {
            if (activity.isFinishing) return@runOnUiThread
            val state = (activity as? androidx.lifecycle.LifecycleOwner)?.lifecycle?.currentState
            if (state != null && !state.isAtLeast(androidx.lifecycle.Lifecycle.State.RESUMED)) return@runOnUiThread
            block()
        }
    }

    /** 起動したとき・一覧へ戻ったとき：設定が入っていて、前に確かめてから 6 時間たっていれば確かめる */
    fun checkIfDue(activity: Activity) {
        val p = prefs(activity)
        if (buildNumber <= 0 || busy || !p.getBoolean("updateAuto", true)) return
        val now = System.currentTimeMillis()
        if (now - p.getLong("updateCheckedAt", 0L) < INTERVAL_MS) {
            // 古い版のファイルの掃除（項目4。入れた済み・追い越された版の残り）
            val lc = lastCheck(activity)
            sweepStale(activity, if (lc.result == CHECK_AVAILABLE) lc.number else 0)
            // ダウンロード済みで、まだ入れていない版があれば知らせる（このプロセスで 1 回だけ）
            val n = p.getInt("updateReady", 0)
            if (n > buildNumber && n != p.getInt("updateSkip", 0) && n != offeredReady && apkFile(activity, n).exists()) {
                // ほかの自動の知らせと同じく、画面が前面（RESUMED）のときだけ出す。
                // 前面でなければ offeredReady も立てないので、次の再開で出し直せる
                val notes = p.getString("updateNotes", "") ?: ""
                present(activity) { offeredReady = n; offerInstall(activity, n, notes) }
            }
            return
        }
        // 自動確認は Wi-Fi のときだけ（設定。初期は有効）。モバイル回線や未接続のときは
        // 確かめずに先送りする：門番（updateCheckedAt）も失敗の記録も残さないので、
        // 次に Wi-Fi で起動・再開したときにそのまま確かめ直せる。
        // 手動の「今すぐ確かめる」（checkNow）は対象外で、どの回線でも今までどおり確かめる
        if (p.getBoolean("updateCheckWifiOnly", true) && !onWifi(activity)) return
        busy = true
        Thread {
            try {
                val r = runCatching { fetchLatest() }
                val rel = r.getOrNull()
                // 失敗したときは何も出さず、時刻も進めない（次の起動・再開でやり直す）。
                // 記録（項目4）だけは残す：設定で「前回は失敗だった」と分かるように
                if (rel == null) { recordCheck(activity, CHECK_FAILED, 0, r.exceptionOrNull()?.message ?: ""); return@Thread }
                // 最新の番号が分かったので、それ以外の版のファイルは追い越された残りとして掃除する（項目4）
                sweepStale(activity, rel.number)
                // チェックの結論はここで確定するので記録する（項目4）。
                // 飛ばすことにした版も「見つけた」こと自体は記録する
                if (rel.number > buildNumber) recordCheck(activity, CHECK_AVAILABLE, rel.number, "")
                else recordCheck(activity, CHECK_LATEST, 0, "")
                if (rel.number <= buildNumber || rel.number == p.getInt("updateSkip", 0)) { stampChecked(p); return@Thread }
                val f = apkFile(activity, rel.number)
                if (f.exists() && (rel.size <= 0 || f.length() == rel.size)) {
                    // ダウンロード済み：入れるか聞く
                    present(activity) { stampChecked(p); offeredReady = rel.number; offerInstall(activity, rel.number, rel.notes) }
                    return@Thread
                }
                val wifiOnly = p.getBoolean("updateWifiOnly", true)
                if (wifiOnly && !onUnmeteredNetwork(activity)) {
                    present(activity) { stampChecked(p); offer(activity, rel) }
                    return@Thread
                }
                // Wi-Fi のときは裏でダウンロードしてから知らせる。進み具合は一覧の帯に出し、
                // 帯の「キャンセル」で止められる（項目3）。失敗したら、手動で落とす案内に切り替える
                // （前は失敗しても黙って終わり、しかも時刻だけ進んでいたので、その後ずっと何も出なかった）
                bgCancel.set(false)
                setBg(true, rel.number, 0)
                val dr = runCatching {
                    download(activity, rel) { pct ->
                        if (bgCancel.get()) throw java.io.InterruptedIOException("cancelled")
                        setBg(true, rel.number, pct)
                    }
                }
                setBg(false, 0, -1)
                when {
                    // 取り消しはチェックの結論ではない：時刻は進めず、何も出さない。
                    // .part は download 側で残るので、次回は続きから落とせる
                    bgCancel.get() -> Unit
                    dr.isSuccess -> present(activity) { stampChecked(p); offeredReady = rel.number; offerInstall(activity, rel.number, rel.notes) }
                    else -> present(activity) { stampChecked(p); offer(activity, rel) }
                }
            } finally {
                busy = false
            }
        }.apply { isDaemon = true }.start()
    }

    /** 設定の「今すぐ確かめる」。裏の自動ダウンロード中でも確かめられ、必ず結果を出す
     *  （前は自動チェックの実行中フラグと共用だったため、その間は押しても何も起きなかった） */
    fun checkNow(activity: Activity) {
        if (buildNumber <= 0) { toast(activity, activity.getString(R.string.update_local_build)); return }
        if (checkingNow) { toast(activity, activity.getString(R.string.update_checking)); return }
        checkingNow = true
        toast(activity, activity.getString(R.string.update_checking))
        Thread {
            val r = runCatching { fetchLatest() }
            // 確かめられたときだけ時刻を進める（失敗で自動チェックまで止めない）
            if (r.isSuccess) {
                stampChecked(prefs(activity))
                r.getOrNull()?.let { sweepStale(activity, it.number) } // 追い越された版のファイルの掃除（項目4）
            }
            // 記録（項目4）は成否どちらでも残す
            val rel0 = r.getOrNull()
            when {
                r.isFailure || rel0 == null -> recordCheck(activity, CHECK_FAILED, 0, r.exceptionOrNull()?.message ?: "no release data")
                rel0.number > buildNumber -> recordCheck(activity, CHECK_AVAILABLE, rel0.number, "")
                else -> recordCheck(activity, CHECK_LATEST, 0, "")
            }
            checkingNow = false
            activity.runOnUiThread {
                val rel = r.getOrNull()
                when {
                    r.isFailure -> toast(activity, activity.getString(R.string.update_failed, r.exceptionOrNull()?.message ?: ""))
                    rel == null -> toast(activity, activity.getString(R.string.update_failed, "no release data"))
                    rel.number <= buildNumber -> toast(activity, activity.getString(R.string.update_latest, versionLabel))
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

    /** いま Wi-Fi につながっているか（自動確認の Wi-Fi 限定用）。
     *  「従量でない回線」とは別：テザリング等の従量 Wi-Fi でも Wi-Fi として扱う */
    private fun onWifi(c: Context): Boolean {
        val cm = c.getSystemService(ConnectivityManager::class.java) ?: return false
        val caps = cm.getNetworkCapabilities(cm.activeNetwork) ?: return false
        return caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI)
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
                    activity.runOnUiThread {
                        // 閉じた後のダイアログには触らない。「キャンセル」で閉じた直後にも
                        // 読み取り待ちだった塊の進捗が届くことがあり、その setTitle が
                        // 「not attached to window manager」で落ちた（v1.0.22 の実機クラッシュ）。
                        // 閉じる処理もこの進捗処理も同じ画面のスレッドで走るため、
                        // isShowing の確認で食い止められる
                        if (!dlg.isShowing || activity.isFinishing) return@runOnUiThread
                        bar.progress = pct
                        dlg.setTitle(activity.getString(R.string.update_downloading, pct))
                    }
                }
            }
            activity.runOnUiThread {
                runCatching { dlg.dismiss() }
                // 終わっている・破棄済みの画面では続き（入れる・トースト）を出さない
                if (cancelled.get() || activity.isFinishing || activity.isDestroyed) return@runOnUiThread
                if (r.isSuccess) install(activity, f)
                else toast(activity, activity.getString(R.string.update_download_failed, r.exceptionOrNull()?.message ?: ""))
            }
        }.apply { isDaemon = true }.start()
    }

    /** ダウンロード（途中のファイルは .part。終わったら名前を変える）。
     *  途中で終わっても .part は残し、次回は続きから落とす（前は毎回 0 からで、
     *  アプリを閉じるたびに 190MB を落とし直していた） */
    private fun download(c: Context, rel: Release, progress: (Int) -> Unit) {
        val f = apkFile(c, rel.number)
        if (f.exists() && (rel.size <= 0 || f.length() == rel.size)) return
        downloading = rel.number // 掃除でこの版の .part を消さないための印（項目4）。終わったら finally で戻す
        try {
        val part = File(f.path + ".part")
        // 古い版のファイルは消す（この版の .part は続きに使うので残す）
        f.parentFile?.listFiles()?.forEach { if (it != f && it != part) it.delete() }
        var resumeFrom = if (part.exists()) part.length() else 0L
        if (rel.size > 0 && resumeFrom >= rel.size) { part.delete(); resumeFrom = 0L } // 大きさが合わない残りは捨てる
        val conn = URL(rel.apkUrl).openConnection() as HttpURLConnection
        conn.connectTimeout = 15000
        conn.readTimeout = 30000
        if (resumeFrom > 0) conn.setRequestProperty("Range", "bytes=$resumeFrom-")
        try {
            val code = conn.responseCode
            // 続きが返ってきたときだけ足す。200 で全部返ってきたら最初から書く
            val append = resumeFrom > 0 && code == 206
            if (code != 200 && code != 206) throw java.io.IOException("HTTP $code")
            val remaining = conn.contentLengthLong
            val total = when {
                append && remaining > 0 -> resumeFrom + remaining
                remaining > 0 -> remaining
                else -> rel.size
            }
            var done = if (append) resumeFrom else 0L
            var lastPct = -1
            conn.inputStream.use { input ->
                java.io.FileOutputStream(part, append).use { out ->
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
            // .part は消さない（失敗したときの続きに使う）。成功時は名前を変えた後なので残っていない
        }
        prefs(c).edit().putInt("updateReady", rel.number).putString("updateNotes", rel.notes).putString("updateVersion", rel.version).apply()
        } finally {
            downloading = 0
        }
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
                PackageInstaller.STATUS_SUCCESS -> sweepStale(context, 0, keepReady = false) // 入れた版のファイルはもう要らない（項目4）
                PackageInstaller.STATUS_FAILURE_ABORTED -> Unit // 「キャンセル」を押した
                else -> {
                    val msg = intent.getStringExtra(PackageInstaller.EXTRA_STATUS_MESSAGE) ?: "status $st"
                    toast(context, context.getString(R.string.update_install_failed, msg))
                }
            }
        }
    }
}
