package com.mgba.emulator

import android.accounts.Account
import android.accounts.AccountManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.Process
import android.os.SystemClock
import android.util.Log
import com.google.android.gms.auth.api.identity.AuthorizationRequest
import com.google.android.gms.auth.api.identity.AuthorizationResult
import com.google.android.gms.auth.api.identity.Identity
import com.google.android.gms.common.GoogleApiAvailability
import com.google.android.gms.common.api.ApiException
import com.google.android.gms.common.api.Scope
import com.google.android.gms.tasks.Tasks
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Google ドライブとの同期（電池セーブ・ステート・ゲームごとの設定）。
 *
 * 置き場所はドライブの「アプリデータフォルダ」（このアプリだけが使える隠しフォルダ）で、
 * 中に saves / states / settings の 3 つのフォルダを作って、端末側と同じ名前で置く。
 * 端末側の置き場所は RomStore と同じ：
 *   files/saves/ の .sav、files/states/ の .ss*、shared_prefs/ の game_*.xml。
 *
 * 競合の規則：ファイルごとに更新時刻を比べ、新しいほうで古いほうを置き換える。
 * アップロード時にドライブ側の更新時刻へ端末の更新時刻をそのまま書くので、
 * 時刻の比べ方は端末が変わっても同じになる。消したファイルは伝えない
 * （片方で消しても、もう片方のセーブを消さないための割り切り）。
 * ローカルを上書きするときは、横に .beforesync の予備を残す（SaveSync と同じ）。
 *
 * 同期のきっかけ：アプリの起動時（MainActivity）とゲームを離れたとき
 * （EmulatorActivity の終了処理でセーブが書き出された後）に自動で、
 * あとは設定の「いますぐ同期」。遊んでいる最中は走らない。
 * 登録情報（パッケージ名・署名 SHA-1）は CloudConfig にまとめてある。
 *
 * 許可の取り方は DuoFileManager と同じ AuthorizationClient の二段構え：
 * 段1で端末の Google アカウントを選ばせ、段2で Identity の authorize() に
 * アプリデータフォルダのスコープを渡して許可を取る（画面が要るときは
 * その PendingIntent を設定画面に出してもらう）。同期のトークンも
 * authorize() の結果から取る。旧 GoogleSignIn / GoogleAuthUtil は使わない
 * （play-services-auth 22.0.0 で削除された方式で、実機ではアカウント選択の
 * 画面自体が出なかった）。
 */
object CloudSync {
    private const val PREFS = "cloud_drive"
    private const val KEY_ACCOUNT = "account"
    private const val KEY_AUTO = "auto"
    private const val KEY_LAST_SYNC = "lastSync"
    private const val KEY_STATUS = "status"
    private const val KEY_LAST_AUTH_LOG = "lastAuthLog"

    const val STATUS_NONE = 0
    const val STATUS_OK = 1
    const val STATUS_FAILED = 2
    const val STATUS_NOT_REGISTERED = 3

    /** 時刻の比べ方のゆるみ（SaveSync と同じ 2 秒。ファイルシステムの時刻の粗さ対策） */
    private const val TOLERANCE_MS = 2000L

    private val executor = Executors.newSingleThreadExecutor { r -> Thread(r, "cloud-sync").apply { isDaemon = true } }
    private val syncing = AtomicBoolean(false)

    /**
     * 同期の裏でトークンを取ったとき、ユーザーの操作（許可の画面）が要る状態になった印。
     * 裏では画面を出せないので、設定画面が手動同期の失敗時に拾って許可の流れを出し直す。
     */
    @Volatile var authResolutionPending: Boolean = false

    private fun prefs(context: Context) = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    // ---- アカウント（AuthorizationClient の二段構え。DuoFileManager と同じ） ----

    sealed class SignInResult {
        object OK : SignInResult()
        object CANCELLED : SignInResult()
        object NOT_REGISTERED : SignInResult()
        /** それ以外の失敗。[code] は Google Play 開発者サービスのエラーコード（画面に出して原因を追えるようにする。0 はコードの無い内部の失敗） */
        data class FAILED(val code: Int, val detail: String?) : SignInResult()
    }

    /** サインイン中かどうか。接続したアカウント（セッション）は端末側に残す（Duo と同じ） */
    fun isSignedIn(context: Context): Boolean =
        !prefs(context).getString(KEY_ACCOUNT, null).isNullOrEmpty()

    fun accountEmail(context: Context): String? =
        prefs(context).getString(KEY_ACCOUNT, null)?.takeIf { it.isNotEmpty() }

    // 進行中のサインインの状態（設定画面からだけ使うので、メインの糸の上でだけ触る）
    private var pendingAccount: Account? = null
    private var pendingLaunchedAt = 0L
    private var retriedUnbound = false

    /**
     * 段1：端末の Google アカウントを選ぶ画面。
     * authorize() はアカウントを決めないと前回のアカウントを黙って再利用するので、先に選ばせる。
     */
    fun accountChooserIntent(): Intent? = runCatching {
        // Duo は compileSdk 37 の 7 引数版を使っている。こちらは compileSdk 36 までにずっとある
        // 8 引数版（4 つ目は「常に選択画面を出す」）で同じ意味にする
        AccountManager.newChooseAccountIntent(null, null, arrayOf("com.google"), true, null, null, null, null)
    }.getOrNull()

    /**
     * 段2の入口。[account] は段1で選んだアカウント（null なら Google 側の画面で選ばせる）。
     * 許可の画面が要るときは [launch] にその PendingIntent が渡る（設定画面が出す）。
     * 画面なしで終われば [done] が直接呼ばれる。
     */
    fun authorize(context: Context, account: Account?, launch: (PendingIntent) -> Unit, done: (SignInResult) -> Unit) {
        pendingAccount = account
        retriedUnbound = false
        authorizeAttempt(context, account, launch, done)
    }

    private fun authorizeAttempt(context: Context, account: Account?, launch: (PendingIntent) -> Unit, done: (SignInResult) -> Unit) {
        val builder = AuthorizationRequest.builder()
            .setRequestedScopes(listOf(Scope(CloudConfig.SCOPE_APPDATA)))
            .setOptOutIncludingGrantedScopes(true)
        if (account != null) builder.setAccount(account)
        Identity.getAuthorizationClient(context.applicationContext).authorize(builder.build())
            .addOnSuccessListener { result ->
                if (result.hasResolution()) {
                    val pi = result.pendingIntent
                    if (pi == null) {
                        logSignInFailure(context, 0, "consent_intent_missing")
                        done(SignInResult.FAILED(0, "consent_intent_missing"))
                    } else {
                        pendingLaunchedAt = SystemClock.elapsedRealtime()
                        launch(pi)
                    }
                } else finishSignIn(context, result, done)
            }
            .addOnFailureListener { e ->
                // 選んだアカウントに紐付けた要求が落ちたら、アカウント無しでやり直す（Duo と同じ）
                if (account != null && !retriedUnbound) {
                    retriedUnbound = true
                    pendingAccount = null
                    authorizeAttempt(context, null, launch, done)
                } else done(signInFailure(context, e))
            }
    }

    /** 段2（許可の画面）から戻ったとき。設定画面の StartIntentSenderForResult から呼ぶ */
    fun onResolutionResult(context: Context, resultCode: Int, data: Intent?, launch: (PendingIntent) -> Unit, done: (SignInResult) -> Unit) {
        if (resultCode == android.app.Activity.RESULT_OK && data != null) {
            try {
                val result = Identity.getAuthorizationClient(context.applicationContext).getAuthorizationResultFromIntent(data)
                finishSignIn(context, result, done)
            } catch (e: ApiException) {
                done(signInFailure(context, e))
            }
            return
        }
        // 選んだアカウント付きの画面が、操作なしですぐ閉じたときは、アカウント無しで 1 回だけ出し直す（Duo と同じ）
        val closedFast = SystemClock.elapsedRealtime() - pendingLaunchedAt < 2500L
        if (pendingAccount != null && closedFast && !retriedUnbound) {
            retriedUnbound = true
            pendingAccount = null
            authorizeAttempt(context, null, launch, done)
            return
        }
        if (resultCode == android.app.Activity.RESULT_CANCELED && data == null) {
            done(SignInResult.CANCELLED) // 許可の画面で戻るのは利用者の選択で、失敗ではない
            return
        }
        val ex = data?.let {
            runCatching { Identity.getAuthorizationClient(context.applicationContext).getAuthorizationResultFromIntent(it) }.exceptionOrNull()
        }
        if (ex is ApiException) done(signInFailure(context, ex))
        else {
            logSignInFailure(context, 0, "consent_result_$resultCode")
            done(SignInResult.FAILED(0, "consent_result_$resultCode"))
        }
    }

    /** 許可が取れたら、セッション（アカウントのメールアドレス）を端末に残す */
    private fun finishSignIn(context: Context, result: AuthorizationResult, done: (SignInResult) -> Unit) {
        val token = result.accessToken?.trim().orEmpty()
        if (token.isEmpty() || CloudConfig.SCOPE_APPDATA !in result.grantedScopes.orEmpty()) {
            // 同意画面でドライブの許可が付かなかった（またはトークンが無い）
            val why = if (token.isEmpty()) "no_access_token" else "scope_not_granted"
            logSignInFailure(context, 0, why)
            done(SignInResult.FAILED(0, why))
            return
        }
        val app = context.applicationContext
        val chosen = pendingAccount?.name
        pendingAccount = null
        executor.execute {
            // アドレスの出所：許可の結果に付くアカウント → 段1で選んだアカウント → ドライブの about の順
            val email = runCatching { result.toGoogleSignInAccount()?.email ?: result.toGoogleSignInAccount()?.account?.name }.getOrNull()
                ?: chosen
                ?: aboutEmail(app, token)
                ?: ""
            prefs(app).edit().putString(KEY_ACCOUNT, email).apply()
            Handler(Looper.getMainLooper()).post { done(SignInResult.OK) }
        }
    }

    /** ドライブの about から自分のメールアドレスを引く（このトークンで引ける。アドレス取得の最後の手段） */
    private fun aboutEmail(context: Context, token: String): String? = try {
        val url = "https://www.googleapis.com/drive/v3/about?fields=" + URLEncoder.encode("user(emailAddress)", "UTF-8")
        val conn = URL(url).openConnection() as HttpURLConnection
        conn.connectTimeout = 15000
        conn.readTimeout = 30000
        conn.setRequestProperty("Authorization", "Bearer $token")
        if (conn.responseCode !in 200..299) null
        else conn.inputStream.use { input ->
            JSONObject(input.readBytes().toString(Charsets.UTF_8)).optJSONObject("user")
                ?.optString("emailAddress")?.takeIf { '@' in it }
        }
    } catch (e: Exception) {
        null
    }

    /** 失敗を SignInResult に変える（コードは捨てない。10 と 12501 だけ特別扱い） */
    private fun signInFailure(context: Context, e: Exception): SignInResult {
        if (e !is ApiException) {
            logSignInFailure(context, 0, e.message ?: e.javaClass.simpleName)
            return SignInResult.FAILED(0, e.message)
        }
        val detail = e.status.statusMessage ?: e.message
        // 記録には Status の全文も残す（statusMessage が無いと、どのサービスがどう返したか追えなくなる）
        if (e.statusCode != 12501) logSignInFailure(context, e.statusCode, (detail ?: "") + " | status=" + e.status)
        return when (e.statusCode) {
            // 10 = DEVELOPER_ERROR：Google Cloud Console への登録が無い（または SHA-1 が違う）
            10 -> { setStatus(context, STATUS_NOT_REGISTERED); SignInResult.NOT_REGISTERED }
            12501 -> SignInResult.CANCELLED
            else -> SignInResult.FAILED(e.statusCode, detail)
        }
    }

    /** サインインの失敗を記録する（logcat と、設定の「ログ」で書き出せる記録ファイルの両方。コードを捨てると原因が追えなくなる） */
    private fun logSignInFailure(context: Context, code: Int, detail: String?) {
        val msg = "Google サインインに失敗しました: エラー $code" + (detail?.let { " / $it" } ?: "")
        Log.e("mGBA", msg)
        // 失敗の記録には、このアプリから見た Google まわりの状態も一緒に残す。
        // エラー 17 (SERVICE_INVALID) は「このアプリのプロセスから Play ストアが見えるか」で変わり得るため、
        // 端末の事実ではなく「このアプリからどう見えたか」を次回の書き出しで判定できるようにする
        val body = msg + "\n\n[GMS診断]\n" + runCatching { gmsDiagnostics(context) }.getOrElse { "診断の取得に失敗: $it" }
        runCatching { CrashLog.write(context, "signin", body) }
    }

    /**
     * このアプリのプロセスから見た Google Play ストア / Play サービスの状態。
     * PackageManager の答えは、呼び出し側のアプリのパッケージ可視性（Android 11 以降）で変わる。
     * ここに残るのは「端末にあるか」ではなく「このアプリから見えたか」である点に注意。
     */
    private fun gmsDiagnostics(context: Context): String {
        val pm = context.packageManager
        fun pkgLine(label: String, pkg: String): String {
            val info = runCatching { pm.getPackageInfo(pkg, 0) }.getOrNull()
                ?: return "$label ($pkg): 見えない/無い (NameNotFoundException)"
            val vc = if (Build.VERSION.SDK_INT >= 28) info.longVersionCode else @Suppress("DEPRECATION") info.versionCode.toLong()
            val appInfo = runCatching { pm.getApplicationInfo(pkg, 0) }.getOrNull()
            val enabledSetting = runCatching { pm.getApplicationEnabledSetting(pkg) }.getOrNull()
            val installer = if (Build.VERSION.SDK_INT >= 30) {
                runCatching { pm.getInstallSourceInfo(pkg).installingPackageName }.getOrNull()
            } else {
                @Suppress("DEPRECATION") runCatching { pm.getInstallerPackageName(pkg) }.getOrNull()
            }
            return "$label ($pkg): versionCode=$vc versionName=${info.versionName} " +
                "appInfo.enabled=${appInfo?.enabled} enabledSetting=$enabledSetting installer=$installer"
        }
        val avail = runCatching { GoogleApiAvailability.getInstance().isGooglePlayServicesAvailable(context) }.getOrNull()
        val availResolvable = avail?.let { runCatching { GoogleApiAvailability.getInstance().isUserResolvableError(it) }.getOrNull() }
        val ownInstaller = if (Build.VERSION.SDK_INT >= 30) {
            runCatching { pm.getInstallSourceInfo(context.packageName).installingPackageName }.getOrNull()
        } else {
            @Suppress("DEPRECATION") runCatching { pm.getInstallerPackageName(context.packageName) }.getOrNull()
        }
        return listOf(
            pkgLine("Play ストア", "com.android.vending"),
            pkgLine("Play サービス", "com.google.android.gms"),
            "isGooglePlayServicesAvailable=$avail (userResolvable=$availResolvable)",
            "user=${Process.myUserHandle()} uid=${Process.myUid()}",
            "自アプリのインストール元=$ownInstaller"
        ).joinToString("\n")
    }

    /**
     * サインアウト。端末に残したセッションを消すだけ（Google 側の許可は Duo と同じく取り消さない）。
     * 次回は段1のアカウント選択から始まるので、別のアカウントも選べる。
     * 以後の自動同期はアカウントが無いので止まる。
     */
    fun signOut(context: Context, onDone: () -> Unit) {
        prefs(context).edit().remove(KEY_ACCOUNT).remove(KEY_LAST_SYNC).putInt(KEY_STATUS, STATUS_NONE).apply()
        authResolutionPending = false
        pendingAccount = null
        onDone()
    }

    // ---- 設定と状態 ----

    fun auto(context: Context): Boolean = prefs(context).getBoolean(KEY_AUTO, true)

    fun setAuto(context: Context, value: Boolean) = prefs(context).edit().putBoolean(KEY_AUTO, value).apply()

    fun lastSync(context: Context): Long = prefs(context).getLong(KEY_LAST_SYNC, 0L)

    fun status(context: Context): Int = prefs(context).getInt(KEY_STATUS, STATUS_NONE)

    private fun setStatus(context: Context, value: Int) = prefs(context).edit().putInt(KEY_STATUS, value).apply()

    // ---- 同期の入り口 ----

    /** 自動同期（起動時・ゲームを離れたとき）。サインインしていて、自動が入っているときだけ */
    fun requestSync(context: Context) {
        val app = context.applicationContext
        if (!isSignedIn(app) || !auto(app)) return
        enqueue(app, null)
    }

    /** 手動の「いますぐ同期」。終わったら onDone をメインの糸で呼ぶ */
    fun syncNow(context: Context, onDone: ((Boolean) -> Unit)? = null) {
        enqueue(context.applicationContext, onDone)
    }

    private fun enqueue(app: Context, onDone: ((Boolean) -> Unit)?) {
        if (syncing.get() && onDone == null) return // 自動の重なりは捨てる（手動は列に入れる）
        executor.execute {
            syncing.set(true)
            // NAS 同期と同じローカルファイルを触るので、共有の鍵で直列化する（SyncLock）
            SyncLock.lock.lock()
            val ok = try { runCatching { doSync(app) }.getOrDefault(false) } finally { SyncLock.lock.unlock() }
            syncing.set(false)
            onDone?.let { cb -> Handler(Looper.getMainLooper()).post { cb(ok) } }
        }
    }

    // ---- 同期本体（裏の糸でだけ呼ぶ） ----

    private fun doSync(context: Context): Boolean {
        if (!isSignedIn(context)) {
            setStatus(context, STATUS_FAILED)
            return false
        }
        val api = DriveApi(context) { token(context, it) }
        if (api.token() == null) { setStatus(context, STATUS_FAILED); return false }
        var ok = true
        // 電池セーブ
        ok = syncDir(api, "saves", File(context.filesDir, "saves")) && ok
        // ステート（.ss* と、その画面写真 .ss*.png）
        ok = syncDir(api, "states", File(context.filesDir, "states")) && ok
        // ゲームごとの設定（shared_prefs の game_*.xml）
        val prefsDir = File(context.applicationInfo.dataDir, "shared_prefs")
        ok = syncDir(api, "settings", prefsDir) { it.name.startsWith("game_") && it.name.endsWith(".xml") } && ok
        if (ok) {
            prefs(context).edit().putLong(KEY_LAST_SYNC, System.currentTimeMillis()).putInt(KEY_STATUS, STATUS_OK).apply()
        } else setStatus(context, STATUS_FAILED)
        return ok
    }

    /** 同期から外す名前（予備や一時ファイル） */
    private fun syncable(name: String) = !name.endsWith(".beforesync") && !name.endsWith(".mgbatmp")

    private fun syncDir(api: DriveApi, folderName: String, localDir: File, filter: (File) -> Boolean = { syncable(it.name) }): Boolean {
        if (!localDir.exists()) localDir.mkdirs()
        val folderId = api.ensureFolder(folderName) ?: return false
        val remote = api.listFiles(folderId) ?: return false
        val locals = (localDir.listFiles() ?: emptyArray()).filter { it.isFile && filter(it) }
        val localByName = locals.associateBy { it.name }
        var ok = true
        for ((name, rf) in remote) {
            if (!syncable(name)) continue
            val lf = localByName[name]
            when {
                lf == null -> ok = download(api, rf, File(localDir, name)) && ok
                rf.modified > lf.lastModified() + TOLERANCE_MS -> ok = download(api, rf, lf) && ok
                lf.lastModified() > rf.modified + TOLERANCE_MS -> ok = api.upload(folderId, rf.id, lf) && ok
                else -> Unit // ほぼ同じ時刻：同期済みとみなす
            }
        }
        for ((name, lf) in localByName) {
            if (name !in remote) ok = api.upload(folderId, null, lf) && ok
        }
        return ok
    }

    /** ドライブから受ける。上書きするときは .beforesync の予備を残し、時刻はドライブ側に合わせる */
    private fun download(api: DriveApi, rf: DriveApi.Remote, target: File): Boolean {
        val tmp = File(target.parentFile, target.name + ".mgbatmp")
        if (!api.download(rf.id, tmp)) { tmp.delete(); return false }
        if (rf.size >= 0 && tmp.length() != rf.size) { tmp.delete(); return false }
        if (target.exists()) runCatching { target.copyTo(File(target.parentFile, target.name + ".beforesync"), overwrite = true) }
        // 先に消してから付け替えると、その間に止まったとき受け先が無くなる。
        // 付け替えは上書きでそのまま行い、できないときだけ写しに切り替える（SaveEditCore.writeAtomic と同じ流儀）
        val moved = runCatching {
            if (tmp.renameTo(target)) true
            else { tmp.copyTo(target, overwrite = true); tmp.delete(); true }
        }.getOrDefault(false)
        if (!moved) { tmp.delete(); return false }
        target.setLastModified(rf.modified)
        return true
    }

    // ---- トークン ----

    /**
     * 同期用のトークン。AuthorizationClient に、許可済みの分を黙って取りに行く（Duo の refreshToken と同じ）。
     * トークンは端末に貯めないので、401 の取り直しも「もう一度取る」だけになる。
     * @param invalidate 前のトークン（401 のとき渡る。捨てる対象は無いので使わない）
     */
    private fun token(context: Context, invalidate: String?): String? {
        val builder = AuthorizationRequest.builder()
            .setRequestedScopes(listOf(Scope(CloudConfig.SCOPE_APPDATA)))
            .setOptOutIncludingGrantedScopes(true)
        // 接続中のアカウントに紐付ける（別のアカウントの許可と取り違えないため。Duo と同じ）
        accountEmail(context)?.takeIf { '@' in it }?.let { builder.setAccount(Account(it, "com.google")) }
        return try {
            val result = Tasks.await(
                Identity.getAuthorizationClient(context.applicationContext).authorize(builder.build()),
                30, java.util.concurrent.TimeUnit.SECONDS
            )
            when {
                // 許可の画面が要る状態。裏では出せないので印だけ残す（設定の手動同期が拾う）
                result.hasResolution() -> { authResolutionPending = true; null }
                CloudConfig.SCOPE_APPDATA !in result.grantedScopes.orEmpty() -> null
                else -> result.accessToken?.trim()?.takeIf { it.isNotEmpty() }
            }
        } catch (e: Exception) {
            // 原因を残す（記録ファイルは 1 日に 1 回まで。自動同期のたびに増やさない）
            Log.e("mGBA", "Google のトークンを取れませんでした: ${e.message}", e)
            val p = prefs(context)
            if (System.currentTimeMillis() - p.getLong(KEY_LAST_AUTH_LOG, 0L) > 24 * 60 * 60 * 1000L) {
                p.edit().putLong(KEY_LAST_AUTH_LOG, System.currentTimeMillis()).apply()
                val apiEx = e as? ApiException ?: e.cause as? ApiException
                val msg = "Google のトークンを取れませんでした\n" + (e.message ?: e.javaClass.simpleName) +
                    (apiEx?.let { "\nエラー ${it.statusCode}" } ?: "")
                runCatching { CrashLog.write(context, "cloudauth", msg) }
            }
            null
        }
    }

    // ---- ドライブ REST（素の HTTPS） ----

    private class DriveApi(private val context: Context, private val tokenProvider: (String?) -> String?) {
        private var current: String? = null

        fun token(): String? {
            if (current == null) current = tokenProvider(null)
            return current
        }

        private fun refresh(): String? {
            val old = current
            current = tokenProvider(old)
            return current
        }

        data class Remote(val id: String, val modified: Long, val size: Long)

        /** アプリデータフォルダ直下のフォルダを探す（無ければ作る） */
        fun ensureFolder(name: String): String? {
            val q = "name = '${esc(name)}' and 'appDataFolder' in parents and mimeType = 'application/vnd.google-apps.folder' and trashed = false"
            val found = listQuery(q)
            if (found != null && found.length() > 0) return found.getJSONObject(0).optString("id").ifEmpty { null }
            val meta = JSONObject()
                .put("name", name)
                .put("mimeType", "application/vnd.google-apps.folder")
                .put("parents", JSONArray().put("appDataFolder"))
            val (code, body) = request("POST", "https://www.googleapis.com/drive/v3/files", meta.toString().toByteArray(Charsets.UTF_8), "application/json; charset=UTF-8") ?: return null
            if (code !in 200..299) return null
            return runCatching { JSONObject(body.toString(Charsets.UTF_8)).optString("id").ifEmpty { null } }.getOrNull()
        }

        /** フォルダの中のファイル一覧（名前 → 情報） */
        fun listFiles(folderId: String): Map<String, Remote>? {
            val q = "'$folderId' in parents and mimeType != 'application/vnd.google-apps.folder' and trashed = false"
            val arr = listQuery(q) ?: return null
            val out = LinkedHashMap<String, Remote>()
            for (i in 0 until arr.length()) {
                val o = arr.getJSONObject(i)
                val name = o.optString("name")
                if (name.isEmpty()) continue
                out[name] = Remote(o.optString("id"), parseTime(o.optString("modifiedTime")), o.optLong("size", -1L))
            }
            return out
        }

        private fun listQuery(q: String): JSONArray? {
            val all = JSONArray()
            var page: String? = null
            while (true) {
                var url = "https://www.googleapis.com/drive/v3/files?spaces=appDataFolder&fields=nextPageToken,files(id,name,modifiedTime,size)&pageSize=1000&q=" +
                    URLEncoder.encode(q, "UTF-8")
                if (page != null) url += "&pageToken=" + URLEncoder.encode(page, "UTF-8")
                val (code, body) = request("GET", url, null, null) ?: return null
                if (code !in 200..299) return null
                val json = runCatching { JSONObject(body.toString(Charsets.UTF_8)) }.getOrNull() ?: return null
                val files = json.optJSONArray("files") ?: JSONArray()
                for (i in 0 until files.length()) all.put(files.get(i))
                page = json.optString("nextPageToken").ifEmpty { null }
                if (page == null) break
            }
            return all
        }

        /** アップロード（新規は folderId の下、更新は existingId）。ドライブ側の更新時刻＝端末の更新時刻にする。
         *  ファイルの中身は少しずつ流して送る（ステートは大きくなることがあるので、全体をメモリへ載せない） */
        fun upload(folderId: String, existingId: String?, file: File): Boolean {
            val meta = JSONObject().put("name", file.name).put("modifiedTime", formatTime(file.lastModified()))
            if (existingId == null) meta.put("parents", JSONArray().put(folderId))
            val boundary = "mgba" + System.nanoTime().toString(16)
            val head = ("--$boundary\r\nContent-Type: application/json; charset=UTF-8\r\n\r\n" + meta.toString() +
                "\r\n--$boundary\r\nContent-Type: application/octet-stream\r\n\r\n").toByteArray(Charsets.UTF_8)
            val tail = "\r\n--$boundary--\r\n".toByteArray(Charsets.UTF_8)
            val url = if (existingId == null) "https://www.googleapis.com/upload/drive/v3/files?uploadType=multipart"
                else "https://www.googleapis.com/upload/drive/v3/files/$existingId?uploadType=multipart"
            val (code, _) = requestStreaming(if (existingId == null) "POST" else "PATCH", url, head, file, tail, "multipart/related; boundary=$boundary") ?: return false
            return code in 200..299
        }

        fun download(id: String, out: File): Boolean {
            val (code, body) = request("GET", "https://www.googleapis.com/drive/v3/files/$id?alt=media", null, null) ?: return false
            if (code !in 200..299) return false
            return runCatching { out.writeBytes(body); true }.getOrDefault(false)
        }

        /** 401 が返ったらトークンを取り直して 1 回だけやり直す */
        private fun request(method: String, url: String, body: ByteArray?, contentType: String?): Pair<Int, ByteArray>? {
            var retried = false
            while (true) {
                val t = token() ?: return null
                val r = raw(method, url, body, contentType, t) ?: return null
                if (r.first == 401 && !retried) { retried = true; refresh() ?: return null; continue }
                return r
            }
        }

        /** [request] の流し送り版（401 のときだけ、頭から送り直して 1 回だけやり直す。ファイルは読み直せるので再送できる） */
        private fun requestStreaming(method: String, url: String, head: ByteArray, file: File, tail: ByteArray, contentType: String?): Pair<Int, ByteArray>? {
            var retried = false
            while (true) {
                val t = token() ?: return null
                val r = rawStreaming(method, url, head, file, tail, contentType, t) ?: return null
                if (r.first == 401 && !retried) { retried = true; refresh() ?: return null; continue }
                return r
            }
        }

        private fun rawStreaming(method: String, url: String, head: ByteArray, file: File, tail: ByteArray, contentType: String?, token: String): Pair<Int, ByteArray>? = try {
            val conn = URL(url).openConnection() as HttpURLConnection
            conn.requestMethod = method
            conn.connectTimeout = 15000
            conn.readTimeout = 60000
            conn.setRequestProperty("Authorization", "Bearer $token")
            conn.doOutput = true
            if (contentType != null) conn.setRequestProperty("Content-Type", contentType)
            conn.setFixedLengthStreamingMode(head.size.toLong() + file.length() + tail.size.toLong())
            conn.outputStream.use { out ->
                out.write(head)
                file.inputStream().use { input ->
                    val buf = ByteArray(64 * 1024)
                    while (true) {
                        val n = input.read(buf)
                        if (n < 0) break
                        out.write(buf, 0, n)
                    }
                }
                out.write(tail)
            }
            val code = conn.responseCode
            val data = (if (code in 200..299) conn.inputStream else conn.errorStream)?.use { it.readBytes() } ?: ByteArray(0)
            conn.disconnect()
            code to data
        } catch (e: Exception) {
            null
        }

        private fun raw(method: String, url: String, body: ByteArray?, contentType: String?, token: String): Pair<Int, ByteArray>? = try {
            val conn = URL(url).openConnection() as HttpURLConnection
            conn.requestMethod = method
            conn.connectTimeout = 15000
            conn.readTimeout = 60000
            conn.setRequestProperty("Authorization", "Bearer $token")
            if (body != null) {
                conn.doOutput = true
                if (contentType != null) conn.setRequestProperty("Content-Type", contentType)
                conn.outputStream.use { it.write(body) }
            }
            val code = conn.responseCode
            val data = (if (code in 200..299) conn.inputStream else conn.errorStream)?.use { it.readBytes() } ?: ByteArray(0)
            conn.disconnect()
            code to data
        } catch (e: Exception) {
            null
        }

        private fun esc(s: String) = s.replace("\\", "\\\\").replace("'", "\\'")

        private fun parseTime(s: String): Long {
            for (fmt in arrayOf("yyyy-MM-dd'T'HH:mm:ss.SSSXXX", "yyyy-MM-dd'T'HH:mm:ssXXX")) {
                val r = runCatching { SimpleDateFormat(fmt, Locale.US).parse(s)?.time }.getOrNull()
                if (r != null) return r
            }
            return 0L
        }

        private fun formatTime(millis: Long): String =
            SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss.SSS'Z'", Locale.US).apply { timeZone = TimeZone.getTimeZone("UTC") }.format(Date(millis))
    }
}
