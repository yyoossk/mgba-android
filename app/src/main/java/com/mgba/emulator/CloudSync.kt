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
 * 時刻の比べ方は端末が変わっても同じになる。消したファイルは、原則として伝えない
 * （片方で消しても、もう片方のセーブを消さないための割り切り）。ただし項目12の
 * 「同期先の複製も削除」が入っているときだけ、前回一致した版が端末で消えていれば
 * 同期先も消す。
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
            .setRequestedScopes(listOf(Scope(CloudConfig.SCOPE_APPDATA), Scope(CloudConfig.SCOPE_FILE)))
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
            // アカウントが前の持ち主と違えば、同期の記録の切り替え待ちにする（項目47）
            CloudAccounts.noteSignIn(app, email)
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
        // 同期の記録の持ち主（CloudAccounts の spaceOwner）は消さない：次に別の
        // アカウントで入ったとき、切り替え待ちとして検出するため（項目47）
        prefs(context).edit().remove(KEY_ACCOUNT).remove(KEY_LAST_SYNC).putInt(KEY_STATUS, STATUS_NONE).apply()
        authResolutionPending = false
        pendingAccount = null
        onDone()
    }

    // ---- 設定と状態 ----

    fun auto(context: Context): Boolean = prefs(context).getBoolean(KEY_AUTO, true)

    fun setAuto(context: Context, value: Boolean) = prefs(context).edit().putBoolean(KEY_AUTO, value).apply()

    // ---- 同期の進め方（項目9・10・12。NAS と同じキー分け・同じ既定） ----

    private const val KEY_TIMING = "timing"
    private const val KEY_WIFI_ONLY = "wifiOnly"
    private const val KEY_DELETE_PROPAGATE = "deletePropagate"

    /** 自動同期のタイミング（項目9。既定は両方） */
    fun timing(context: Context): SyncMeta.Timing =
        SyncMeta.Timing.fromPref(prefs(context).getString(KEY_TIMING, null))

    fun setTiming(context: Context, value: SyncMeta.Timing) =
        prefs(context).edit().putString(KEY_TIMING, value.prefValue).apply()

    /** Wi-Fi のときだけ自動同期するか（項目10。既定は切） */
    fun wifiOnly(context: Context): Boolean = prefs(context).getBoolean(KEY_WIFI_ONLY, false)

    fun setWifiOnly(context: Context, value: Boolean) = prefs(context).edit().putBoolean(KEY_WIFI_ONLY, value).apply()

    /** 端末で消したファイルを同期先でも消すか（項目12。既定は切＝従来どおり伝えない） */
    fun propagateDeletes(context: Context): Boolean = prefs(context).getBoolean(KEY_DELETE_PROPAGATE, false)

    fun setPropagateDeletes(context: Context, value: Boolean) = prefs(context).edit().putBoolean(KEY_DELETE_PROPAGATE, value).apply()

    // ---- 消したゲームの猶予（項目45。規則は SyncGrace） ----

    private const val KEY_GRACE_DAYS = "graceDays"

    /** 消したゲームのデータをドライブ側に残す日数（-1＝ずっと残す。既定） */
    fun graceDays(context: Context): Int = prefs(context).getInt(KEY_GRACE_DAYS, SyncGrace.FOREVER)

    fun setGraceDays(context: Context, value: Int) = prefs(context).edit().putInt(KEY_GRACE_DAYS, value).apply()

    // ---- 同期する分類（項目4＋項目26：分類ごとに入・切） ----

    private const val KEY_CAT_SAVES = "catSaves"
    private const val KEY_CAT_STATES = "catStates"
    private const val KEY_CAT_SETTINGS = "catSettings"
    private const val KEY_CAT_CHEATS = "catCheats"
    private const val KEY_CAT_PLUGINS = "catPlugins"
    private const val KEY_CAT_SHOTS = "catShots"

    private fun categoryKey(folder: String): String = when (folder) {
        SyncState.FOLDER_SAVES -> KEY_CAT_SAVES
        SyncState.FOLDER_STATES -> KEY_CAT_STATES
        SyncExtra.FOLDER_CHEATS -> KEY_CAT_CHEATS
        SyncExtra.FOLDER_PLUGINS -> KEY_CAT_PLUGINS
        SyncExtra.FOLDER_SHOTS -> KEY_CAT_SHOTS
        else -> KEY_CAT_SETTINGS
    }

    fun syncCategory(context: Context, folder: String): Boolean =
        prefs(context).getBoolean(categoryKey(folder), true)

    fun setSyncCategory(context: Context, folder: String, value: Boolean) =
        prefs(context).edit().putBoolean(categoryKey(folder), value).apply()

    // ---- この端末だけの一時停止（項目21） ----

    private const val KEY_PAUSED = "paused"

    /** この端末だけ同期を止めているか。サインインと設定はそのまま残る */
    fun paused(context: Context): Boolean = prefs(context).getBoolean(KEY_PAUSED, false)

    fun setPaused(context: Context, value: Boolean) = prefs(context).edit().putBoolean(KEY_PAUSED, value).apply()

    // ---- 競合の扱い（項目35）と端末の状態での見送り（項目36） ----

    private const val KEY_CONFLICT_POLICY = "conflictPolicy"
    private const val KEY_BATTERY_GUARD = "batteryGuard"
    private const val KEY_BATTERY_THRESHOLD = "batteryThreshold"
    private const val KEY_CHARGING_ONLY = "chargingOnly"

    /** 競合の扱い（項目35。既定はそのつど選ぶ） */
    fun conflictPolicy(context: Context): SyncMeta.ConflictPolicy =
        SyncMeta.ConflictPolicy.fromPref(prefs(context).getString(KEY_CONFLICT_POLICY, null))

    fun setConflictPolicy(context: Context, value: SyncMeta.ConflictPolicy) =
        prefs(context).edit().putString(KEY_CONFLICT_POLICY, value.prefValue).apply()

    /** バッテリーが少ないときは自動同期を見送るか（項目36） */
    fun batteryGuard(context: Context): Boolean = prefs(context).getBoolean(KEY_BATTERY_GUARD, false)

    fun setBatteryGuard(context: Context, value: Boolean) = prefs(context).edit().putBoolean(KEY_BATTERY_GUARD, value).apply()

    /** 見送りの境（残量 %。項目36） */
    fun batteryThreshold(context: Context): Int = prefs(context).getInt(KEY_BATTERY_THRESHOLD, 20)

    fun setBatteryThreshold(context: Context, value: Int) = prefs(context).edit().putInt(KEY_BATTERY_THRESHOLD, value).apply()

    /** 充電中でないときは自動同期を見送るか（項目36） */
    fun chargingOnly(context: Context): Boolean = prefs(context).getBoolean(KEY_CHARGING_ONLY, false)

    fun setChargingOnly(context: Context, value: Boolean) = prefs(context).edit().putBoolean(KEY_CHARGING_ONLY, value).apply()

    /** 直近の実行が容量不足で止まったか（項目38。試し直しの判定に使う） */
    @Volatile private var spaceBlockedRun = false

    /** 直近の実行が失敗した理由の符号（例外ではなく経路で止まったときに doSync が残す） */
    @Volatile private var lastRunReason = ""

    /** 実行中の転送件数（成功のお知らせに出す。doSync の始めに 0 へ戻す） */
    @Volatile private var runUpCount = 0
    @Volatile private var runDownCount = 0

    // ---- 版の保持数（項目33）と時刻のずれ（項目34） ----

    private const val KEY_HISTORY_KEEP = "historyKeep"
    private const val KEY_SKEW_MS = "skewMs"

    /** 同期先に残す版の数（項目33。既定は NAS 側の従来の保持数と同じ 10） */
    fun historyKeep(context: Context): Int =
        prefs(context).getInt(KEY_HISTORY_KEEP, 10).coerceAtLeast(1)

    fun setHistoryKeep(context: Context, value: Int) =
        prefs(context).edit().putInt(KEY_HISTORY_KEEP, value.coerceAtLeast(1)).apply()

    /** 最後に検出した時刻のずれ（同期先 − 端末。ミリ秒）。検出していなければ 0 */
    fun skewMs(context: Context): Long = prefs(context).getLong(KEY_SKEW_MS, 0L)

    /** 時刻のずれの判定の境（項目34）。これを超えたら、時刻比べの前提が崩れる大きさとみなす */
    private const val SKEW_THRESHOLD_MS = 5 * 60 * 1000L

    /**
     * 同期先の時刻（ドライブの応答の Date）と端末の時計のずれを記録する（項目34）。
     * 境を超えたら控えに残し、同期の記録（項目13）にも 1 回だけ入れる
     * （同じずれを同期のたびに入れない。前回と違うずれになったら入れ直す）。
     * 比べ方の規則そのものは変えない。
     */
    private fun noteSkew(context: Context, serverMs: Long) {
        if (serverMs <= 0L) return
        val offset = serverMs - System.currentTimeMillis()
        val p = prefs(context)
        if (kotlin.math.abs(offset) > SKEW_THRESHOLD_MS) {
            val prev = p.getLong(KEY_SKEW_MS, 0L)
            p.edit().putLong(KEY_SKEW_MS, offset).apply()
            if (prev == 0L || kotlin.math.abs(prev - offset) > SKEW_THRESHOLD_MS) {
                SyncLog.record(context, SyncState.BACKEND_CLOUD, SyncLog.KIND_SKEW, "", "", false,
                    java.util.concurrent.TimeUnit.MILLISECONDS.toMinutes(offset).toString())
            }
        } else if (p.getLong(KEY_SKEW_MS, 0L) != 0L) {
            p.edit().remove(KEY_SKEW_MS).apply()
        }
    }

    fun lastSync(context: Context): Long = prefs(context).getLong(KEY_LAST_SYNC, 0L)

    fun status(context: Context): Int = prefs(context).getInt(KEY_STATUS, STATUS_NONE)

    private fun setStatus(context: Context, value: Int) = prefs(context).edit().putInt(KEY_STATUS, value).apply()

    // ---- 同期の入り口 ----

    /** 自動同期（場面の指定なし＝タイミングの制限を受けない。従来の呼び出し用） */
    fun requestSync(context: Context) = requestSync(context, null)

    /**
     * 自動同期（起動時・ゲームを離れたとき）。サインインしていて、自動が入っているときだけ。
     * [source] があればタイミング設定（項目9）で場面を絞り、Wi-Fi のみ（項目10）が
     * 入っていて Wi-Fi／有線 LAN でなければ今回は見送る（手動同期は対象外）。
     */
    fun requestSync(context: Context, source: SyncMeta.Source?) {
        val app = context.applicationContext
        if (!isSignedIn(app) || !auto(app)) return
        if (paused(app)) return // この端末だけの一時停止（項目21）。手動同期は対象外
        // 端末の状態での見送り（項目36）：バッテリーが境以下、または充電中でないとき。
        // 手動同期（syncNow）はこの判定を通らないので、いつでも実行できる
        if (batteryGuard(app) && SyncMeta.batteryLow(app, batteryThreshold(app))) return
        if (chargingOnly(app) && !SyncMeta.isCharging(app)) return
        if (source != null && !timing(app).allows(source)) return
        if (wifiOnly(app) && !SyncMeta.onWifiOrEthernet(app)) return
        enqueue(app, null, manual = false)
    }

    /**
     * 手動の「いますぐ同期」。終わったら onDone をメインの糸で呼ぶ。
     * [manual] は成功のお知らせを出すかの印（記録へ残す）。時刻予約のような
     * 自動の呼び出しは false を渡す。
     */
    fun syncNow(context: Context, manual: Boolean = true, onDone: ((Boolean) -> Unit)? = null) {
        enqueue(context.applicationContext, onDone, manual)
    }

    private fun enqueue(app: Context, onDone: ((Boolean) -> Unit)?, manual: Boolean) {
        if (syncing.get() && onDone == null) return // 自動の重なりは捨てる（手動は列に入れる）
        executor.execute {
            syncing.set(true)
            // NAS 同期と同じローカルファイルを触るので、共有の鍵で直列化する（SyncLock）
            SyncLock.lock.lock()
            val ok = try { runSyncWithRetry(app, manual) } finally { SyncLock.lock.unlock() }
            syncing.set(false)
            SyncProgress.finish(SyncState.BACKEND_CLOUD)
            onDone?.let { cb -> Handler(Looper.getMainLooper()).post { cb(ok) } }
        }
    }

    /**
     * 同期の実行（項目16：失敗したら間を置いて最大 3 回まで試し直し、結果を
     * 同期の記録へ残す）。サインインが無い・許可の画面が要る状態では、
     * 試し直しても結果は変わらないので、その場で失敗として終える。
     * 失敗の知らせは、設定の状態欄（前回の失敗の表示）と記録が担う。
     */
    private fun runSyncWithRetry(app: Context, manual: Boolean): Boolean {
        var attempts = 0
        var settleRetried = false
        while (true) {
            attempts++
            var thrown: Throwable? = null
            val ok = runCatching { doSync(app) }.onFailure { thrown = it }.getOrDefault(false)
            val detail = if (attempts > 1) "attempts:$attempts" else ""
            if (ok) {
                SyncLog.record(app, SyncState.BACKEND_CLOUD, SyncLog.KIND_RUN, "", "", true, detail, "", runUpCount, runDownCount, manual = manual)
                return true
            }
            // 失敗の理由も記録へ残す（お知らせのダイアログと記録の画面で言葉に直す）。
            // 例外が投げられたときはその文を、経路で止まったときは doSync が残した符号を、
            // どちらでもなければ「一部のファイルが同期できなかった」とする
            val reason = thrown?.let {
                SyncLog.encodeReason(SyncLog.REASON_ERROR, it.message ?: it.javaClass.simpleName)
            } ?: lastRunReason.ifEmpty { SyncLog.REASON_PARTIAL }
            // 容量不足で止めたときは、間を置いても空きは増えないので試し直さない（項目38）
            if (!isSignedIn(app) || authResolutionPending || spaceBlockedRun || attempts >= 3) {
                // 起動直後は、認可（トークン取得）の準備ができていないだけで失敗することが
                // ある。その場合は少し置いてから 1 回だけ試し直し、それでも失敗したとき
                // だけ記録する（起動直後の失敗をそのまま知らせない）。容量不足は除く
                val readiness = lastRunReason == SyncLog.REASON_NOT_SIGNED_IN ||
                    lastRunReason == SyncLog.REASON_ACCOUNT_PENDING || authResolutionPending
                if (!settleRetried && !spaceBlockedRun && readiness && SyncState.inColdWindow()) {
                    settleRetried = true
                    try {
                        Thread.sleep(SyncState.COLD_SETTLE_MS)
                    } catch (e: InterruptedException) {
                        Thread.currentThread().interrupt()
                        SyncLog.record(app, SyncState.BACKEND_CLOUD, SyncLog.KIND_RUN, "", "", false, detail, reason, manual = manual)
                        return false
                    }
                    var thrown2: Throwable? = null
                    val ok2 = runCatching { doSync(app) }.onFailure { thrown2 = it }.getOrDefault(false)
                    if (ok2) {
                        SyncLog.record(app, SyncState.BACKEND_CLOUD, SyncLog.KIND_RUN, "", "", true, detail, "", runUpCount, runDownCount, manual = manual)
                        return true
                    }
                    val reason2 = thrown2?.let {
                        SyncLog.encodeReason(SyncLog.REASON_ERROR, it.message ?: it.javaClass.simpleName)
                    } ?: lastRunReason.ifEmpty { SyncLog.REASON_PARTIAL }
                    SyncLog.record(app, SyncState.BACKEND_CLOUD, SyncLog.KIND_RUN, "", "", false, detail, reason2, manual = manual)
                    return false
                }
                SyncLog.record(app, SyncState.BACKEND_CLOUD, SyncLog.KIND_RUN, "", "", false, detail, reason, manual = manual)
                return false
            }
            try {
                Thread.sleep(if (attempts <= 1) 10_000L else 30_000L)
            } catch (e: InterruptedException) {
                Thread.currentThread().interrupt()
                SyncLog.record(app, SyncState.BACKEND_CLOUD, SyncLog.KIND_RUN, "", "", false, detail, reason, manual = manual)
                return false
            }
        }
    }

    /**
     * 同期先の使用量（項目14）：アプリデータフォルダの 3 分類にあるファイルの
     * 件数と合計サイズ。フォルダが無い分類は 0 として数え、一覧が取れない・
     * 長さが分からないファイルがあるときは null（設定側は「取得できませんでした」）。
     * フォルダは作らない（見るだけ）。
     */
    fun usage(context: Context, onDone: (Pair<Int, Long>?) -> Unit) {
        val app = context.applicationContext
        executor.execute {
            val out = runCatching {
                if (!isSignedIn(app)) null
                else {
                    val api = DriveApi(app) { token(app, it) }
                    if (api.token() == null) null
                    else {
                        var files = 0
                        var bytes = 0L
                        var failed = false
                        for (folder in SyncState.FOLDERS) {
                            val fid = api.findFolder(folder) ?: continue
                            val list = api.listFiles(fid)
                            if (list == null) { failed = true; break }
                            for ((name, rf) in list) {
                                if (!syncable(name)) continue
                                if (rf.size < 0) { failed = true; break }
                                files++
                                bytes += rf.size
                            }
                            if (failed) break
                        }
                        if (failed) null else files to bytes
                    }
                }
            }.getOrNull()
            Handler(Looper.getMainLooper()).post { onDone(out) }
        }
    }

    // ---- 同期本体（裏の糸でだけ呼ぶ） ----

    private fun doSync(context: Context): Boolean {
        lastRunReason = ""
        runUpCount = 0
        runDownCount = 0
        if (!isSignedIn(context)) {
            lastRunReason = SyncLog.REASON_NOT_SIGNED_IN
            setStatus(context, STATUS_FAILED)
            return false
        }
        // アカウントの切り替え待ちの間は同期しない（項目47：知らせ→確認→記録の
        // 切り替えが済むまで、前の持ち主の記録で新しいアカウントを同期しないため）
        if (CloudAccounts.pendingFrom(context) != null) {
            lastRunReason = SyncLog.REASON_ACCOUNT_PENDING
            setStatus(context, STATUS_FAILED)
            return false
        }
        val api = DriveApi(context) { token(context, it) }
        if (api.token() == null) {
            lastRunReason = SyncLog.REASON_NOT_SIGNED_IN
            setStatus(context, STATUS_FAILED)
            return false
        }
        // 名前の付け替え（項目43）：ROM の名前変更を見分けて端末側を付け替え、
        // 積まれていた同期先の付け替えを分類の同期より先に済ませる
        runCatching { SyncRename.followRenames(context) }
        runCatching { applyRemoteRenames(context, api) }
        // 名前変更の記録（項目2：別の端末への伝達）。付け替えの後に読み書きする
        runCatching { syncRenameNotices(context, api) }
        // 空き容量の事前確認（項目38）：送る予定の合計がドライブの空きを超える
        // ときは、1 件も転送する前に止める。空きが取れないときは確認を省く
        spaceBlockedRun = false
        if (spacePreflight(context, api)) {
            spaceBlockedRun = true
            lastRunReason = SyncLog.REASON_SPACE
            setStatus(context, STATUS_FAILED)
            return false
        }
        var ok = true
        // 転送の順番（項目28）：セーブ → ゲームごとの設定 → ステートの順に回す。
        // 途中で切れても、セーブ（と設定）が先にそろっているようにするため
        // 電池セーブ（分類の切替が切のときは触らない）
        if (syncCategory(context, "saves")) ok = syncDir(context, api, "saves", UserData.dir(context, "saves")) && ok
        // ゲームごとの設定（shared_prefs の game_*.xml）
        if (syncCategory(context, "settings")) {
            val prefsDir = File(context.applicationInfo.dataDir, "shared_prefs")
            ok = syncDir(context, api, "settings", prefsDir) { it.name.startsWith("game_") && it.name.endsWith(".xml") } && ok
        }
        // ステート（.ss* と、その画面写真 .ss*.png）
        if (syncCategory(context, "states")) ok = syncDir(context, api, "states", UserData.dir(context, "states")) && ok
        // チート（項目26：files/cheats の .cheats）
        if (syncCategory(context, SyncExtra.FOLDER_CHEATS)) {
            ok = syncDir(context, api, SyncExtra.FOLDER_CHEATS, UserData.dir(context, "cheats")) && ok
        }
        // セーブエディタのプラグイン（項目26：入れ子を平らな同期名で扱う）
        if (syncCategory(context, SyncExtra.FOLDER_PLUGINS)) ok = syncPlugins(context, api) && ok
        // 画面写真（項目26：名前と大きさで判定する）
        if (syncCategory(context, SyncExtra.FOLDER_SHOTS)) ok = syncShots(context, api) && ok
        // 時刻のずれの検出（項目34。応答の Date ヘッダと端末の時計を比べる）
        noteSkew(context, api.serverDateMs)
        if (ok) {
            SyncState.clearSpaceBlock(context, SyncState.BACKEND_CLOUD)
            prefs(context).edit().putLong(KEY_LAST_SYNC, System.currentTimeMillis()).putInt(KEY_STATUS, STATUS_OK).apply()
        } else setStatus(context, STATUS_FAILED)
        return ok
    }

    /**
     * 空き容量の事前確認（項目38）。戻り値 true は「容量不足で止める」。
     * 空きが分からない（上限の無い契約など）・一覧が取れないときは false
     * （確認を省いて通常どおり同期する）。止めるときは、同期の記録（項目13）と
     * 状態欄の控え（SyncState の SpaceBlock）に、要る量と空きを残す。
     */
    private fun spacePreflight(context: Context, api: DriveApi): Boolean {
        val free = api.freeSpaceBytes() ?: return false
        val planned = plannedUploadBytes(context, api) ?: return false
        if (planned <= free) return false
        SyncLog.record(context, SyncState.BACKEND_CLOUD, SyncLog.KIND_SPACE, "", "", false, "$planned:$free")
        SyncState.setSpaceBlock(context, SyncState.BACKEND_CLOUD, planned, free)
        return true
    }

    /**
     * この実行で送る予定の合計（項目38の計画量）：分類ごとの切替が入っている
     * 分類だけを数え、同期先に無いものと、端末側が新しい（許容を超える）もの
     * の長さの合計。競合の控えがあるもの・同期から外されたものは送らないので
     * 数えない。一覧が取れない分類があったら null（確認そのものを省く）。
     * フォルダは作らない（findFolder で見るだけ）。
     */
    private fun plannedUploadBytes(context: Context, api: DriveApi): Long? {
        var total = 0L
        // syncDir で扱う分類（フォルダ名 → 端末側の置き場所と絞り込み）
        val dirFolders = ArrayList<Triple<String, File, (File) -> Boolean>>()
        dirFolders += Triple("saves", UserData.dir(context, "saves")) { f: File -> syncable(f.name) }
        dirFolders += Triple("settings", File(context.applicationInfo.dataDir, "shared_prefs")) { f: File ->
            f.name.startsWith("game_") && f.name.endsWith(".xml")
        }
        dirFolders += Triple("states", UserData.dir(context, "states")) { f: File -> syncable(f.name) }
        dirFolders += Triple(SyncExtra.FOLDER_CHEATS, UserData.dir(context, "cheats")) { f: File -> syncable(f.name) }
        for ((folderName, localDir, filter) in dirFolders) {
            if (!syncCategory(context, folderName)) continue
            val fid = api.findFolder(folderName)
            val remote: Map<String, DriveApi.Remote> = if (fid == null) emptyMap() else api.listFiles(fid) ?: return null
            val locals = (localDir.listFiles() ?: emptyArray()).filter { it.isFile && filter(it) }
            for (lf in locals) {
                if (SyncState.isExcludedFile(context, SyncState.BACKEND_CLOUD, folderName, lf.name)) continue
                if (SyncState.hasConflict(context, SyncState.BACKEND_CLOUD, folderName, lf.name)) continue
                val rf = remote[lf.name]
                if (rf == null || lf.lastModified() > rf.modified + TOLERANCE_MS) total += lf.length()
            }
        }
        // プラグイン（項目26。平らな同期名で数える）
        if (syncCategory(context, SyncExtra.FOLDER_PLUGINS)) {
            val fid = api.findFolder(SyncExtra.FOLDER_PLUGINS)
            val remote: Map<String, DriveApi.Remote> = if (fid == null) emptyMap() else api.listFiles(fid) ?: return null
            for ((name, lf) in SyncExtra.pluginLocalFiles(context)) {
                if (SyncExtra.isExcludedPlugin(context, SyncState.BACKEND_CLOUD, name)) continue
                if (SyncState.hasConflict(context, SyncState.BACKEND_CLOUD, SyncExtra.FOLDER_PLUGINS, name)) continue
                val rf = remote[name]
                if (rf == null || lf.lastModified() > rf.modified + TOLERANCE_MS) total += lf.length()
            }
        }
        // 画面写真（項目26。名前と大きさで判定するので、大きさが違うものも送る）
        if (syncCategory(context, SyncExtra.FOLDER_SHOTS)) {
            val fid = api.findFolder(SyncExtra.FOLDER_SHOTS)
            val remote: Map<String, DriveApi.Remote> = if (fid == null) emptyMap() else api.listFiles(fid) ?: return null
            for (lf in ShotStore.localShots(context)) {
                val rf = remote[lf.name]
                if (rf == null || rf.size != lf.size) total += lf.size
            }
        }
        return total
    }

    /**
     * 同期先の名前の付け替え（項目43）：待ち行列の分を、分類の同期より先に済ませる。
     * 新しい名前のファイルが既にあるときは上書きしない。旧名と新名の中身が
     * 同一と確認できたときは、旧名側（同一の写し）を消して付け替えを完了させる。
     * 中身が違う・確かめられないときは、待ち行列から落とさずに残し、競合として
     * 記録する（次回以降の同期で確かめ直す）。付け替えに失敗した分も次回に回る。
     */
    private fun applyRemoteRenames(context: Context, api: DriveApi) {
        val pending = SyncRename.pendingRemoteRenames(context, SyncState.BACKEND_CLOUD)
        if (pending.isEmpty()) return
        for ((folder, items) in pending.groupBy { it.folder }) {
            val folderId = api.ensureFolder(folder) ?: continue
            val remote = api.listFiles(folderId) ?: continue
            for (item in items) {
                when {
                    item.newName in remote -> {
                        val newRf = remote[item.newName]!!
                        val oldRf = remote[item.oldName]
                        when {
                            // 旧名のファイルは同期先に無い：新名は既に届いているので、記録だけ移して完了
                            oldRf == null -> {
                                SyncRename.onRemoteRenamed(context, SyncState.BACKEND_CLOUD, item)
                                SyncLog.record(context, SyncState.BACKEND_CLOUD, SyncLog.KIND_RENAME,
                                    folder, item.newName, true, "already")
                            }
                            // 中身が同一と確認できた：旧名側を消して付け替えを完了させる
                            sameRemoteContent(context, api, oldRf, newRf) -> {
                                if (api.deleteFile(oldRf.id)) {
                                    SyncRename.onRemoteRenamed(context, SyncState.BACKEND_CLOUD, item)
                                    SyncLog.record(context, SyncState.BACKEND_CLOUD, SyncLog.KIND_RENAME,
                                        folder, item.newName, true, "merged")
                                }
                            }
                            // 中身が違う・確かめられない：落とさず残し、競合として記録する
                            else -> SyncRename.recordNameConflict(
                                context, SyncState.BACKEND_CLOUD, folder, item.oldName)
                        }
                    }
                    item.oldName in remote -> {
                        val rf = remote[item.oldName]!!
                        if (api.renameFile(rf.id, item.newName)) {
                            SyncRename.onRemoteRenamed(context, SyncState.BACKEND_CLOUD, item)
                            SyncLog.record(context, SyncState.BACKEND_CLOUD, SyncLog.KIND_RENAME,
                                folder, item.newName, true)
                        }
                    }
                    else -> SyncRename.onRemoteRenamed(context, SyncState.BACKEND_CLOUD, item)
                }
            }
        }
    }

    /** 同期先の 2 ファイルの中身が同一か（MD5 が両方にあればそれで比べ、無ければ受けて比べる） */
    private fun sameRemoteContent(context: Context, api: DriveApi, a: DriveApi.Remote, b: DriveApi.Remote): Boolean {
        if (a.size != b.size) return false
        val am = a.md5
        val bm = b.md5
        if (am != null && bm != null) return am.equals(bm, ignoreCase = true)
        val dir = File(context.cacheDir, "renamecmp").apply { mkdirs() }
        val fa = File(dir, "cloud-a.bin")
        val fb = File(dir, "cloud-b.bin")
        val ok = runCatching {
            api.download(a.id, fa) && api.download(b.id, fb) && SyncRename.filesIdentical(fa, fb)
        }.getOrDefault(false)
        runCatching { fa.delete(); fb.delete() }
        return ok
    }

    /**
     * 名前変更の記録（別の端末への伝達）：同期先の renames フォルダにある
     * 記録（1 件 1 ファイル）を読み、未適用のものへ追随する。自分の送り待ちは
     * ファイルとして置き、置けた分だけ送り待ちから落とす。置き場が
     * [SyncRename.LEDGER_MAX] 件を超えたら、古い記録から消す。
     */
    private fun syncRenameNotices(context: Context, api: DriveApi) {
        val backend = SyncState.BACKEND_CLOUD
        val readDir = File(context.cacheDir, "renameledger").apply { mkdirs() }
        var folderId = api.findFolder(SyncRename.LEDGER_FOLDER)
        // フォルダがあるのに一覧が取れなかったときは、記録の重複を避けるため今回は見送る
        val remote = if (folderId == null) emptyMap() else api.listFiles(folderId) ?: return
        val found = ArrayList<SyncRename.Notice>()
        for ((name, rf) in remote) {
            if (!name.endsWith(SyncRename.LEDGER_SUFFIX)) continue
            val tmp = File(readDir, "notice.json")
            if (api.download(rf.id, tmp)) {
                SyncRename.noticeFromJson(runCatching { tmp.readText() }.getOrDefault(""))?.let { found += it }
            }
        }
        for (n in found) {
            if (SyncRename.isNoticeApplied(context, n.id)) continue
            if (SyncRename.followNotice(context, n)) SyncRename.markNoticeApplied(context, n.id)
        }
        val mine = SyncRename.pendingNotices(context, backend)
        if (mine.isNotEmpty()) {
            val fid = folderId ?: api.ensureFolder(SyncRename.LEDGER_FOLDER)
            if (fid != null) {
                folderId = fid
                val sent = ArrayList<String>()
                for (n in mine) {
                    val fileName = SyncRename.noticeFileName(n)
                    if (fileName in remote) { sent += n.id; continue }
                    val f = File(readDir, fileName)
                    runCatching { f.writeText(SyncRename.noticeToJson(n)) }
                    if (api.upload(fid, null, f, SyncRename.LEDGER_FOLDER)) sent += n.id
                }
                if (sent.isNotEmpty()) SyncRename.clearNotices(context, backend, sent)
            }
        }
        // 古い記録の掃除（読み取れた分を対象に、古いものから落とす）
        val overflow = SyncRename.ledgerOverflow(found)
        if (overflow.isNotEmpty() && folderId != null) {
            val now = api.listFiles(folderId) ?: emptyMap()
            for (n in overflow) {
                now[SyncRename.noticeFileName(n)]?.let { runCatching { api.deleteFile(it.id) } }
            }
        }
    }

    /** 同期から外す名前（予備や一時ファイルと、端末名のサイドカー＝項目8） */
    private fun syncable(name: String) = !name.endsWith(".beforesync") && !name.endsWith(".mgbatmp") && !SyncMeta.isSidecar(name)

    private fun syncDir(context: Context, api: DriveApi, folderName: String, localDir: File, filter: (File) -> Boolean = { syncable(it.name) }): Boolean {
        if (!localDir.exists()) localDir.mkdirs()
        val folderId = api.ensureFolder(folderName) ?: return false
        val remote = api.listFiles(folderId) ?: return false
        val locals = (localDir.listFiles() ?: emptyArray()).filter { it.isFile && filter(it) }
        val localByName = locals.associateBy { it.name }
        SyncProgress.begin(SyncState.BACKEND_CLOUD, folderName, remote.size + localByName.keys.count { it !in remote })
        var ok = true
        for ((name, rf) in remote) {
            if (!syncable(name)) continue
            // 同期から外されたゲームのファイルは触らない（項目7）
            if (SyncState.isExcludedFile(context, SyncState.BACKEND_CLOUD, folderName, name)) continue
            val lf = localByName[name]
            val agreed = SyncState.agreed(context, SyncState.BACKEND_CLOUD, folderName, name)
            val div = SyncState.diverged(context, SyncState.BACKEND_CLOUD, folderName, name)
            when {
                lf == null -> {
                    // 消したゲームの猶予（項目45）：猶予の間は触らず、過ぎていたら消す
                    val grace = SyncGrace.gate(context, SyncState.BACKEND_CLOUD, folderName, name)
                    if (grace == SyncGrace.HOLD) continue
                    if (grace == SyncGrace.EXPIRED) {
                        val r = api.deleteFile(rf.id)
                        if (r) {
                            SyncState.clearAgreed(context, SyncState.BACKEND_CLOUD, folderName, name)
                            SyncMeta.clearDevice(context, SyncMeta.PROVIDER_CLOUD, folderName, name)
                        }
                        ok = r && ok
                        continue
                    }
                    // 競合の控えがあるのに端末側が消えている場合も、勝手に決めない（解決で扱う）
                    if (SyncState.hasConflict(context, SyncState.BACKEND_CLOUD, folderName, name)) continue
                    // 削除の伝播（項目12）が入っていて、前回一致した版がそのまま残っている
                    // だけなら、この端末で消したとみなしてドライブ側も消す。合意時刻が無い
                    // （この端末では初めて見る）・向こうが変わっている場合は、従来どおり受け直す
                    if (propagateDeletes(context) && agreed != null &&
                        kotlin.math.abs(rf.modified - agreed) <= TOLERANCE_MS
                    ) {
                        val r = api.deleteFile(rf.id)
                        if (r) {
                            SyncState.clearAgreed(context, SyncState.BACKEND_CLOUD, folderName, name)
                            SyncMeta.clearDevice(context, SyncMeta.PROVIDER_CLOUD, folderName, name)
                        }
                        ok = r && ok
                        continue
                    }
                    val r = download(context, api, folderName, rf, File(localDir, name))
                    if (r) {
                        SyncState.setAgreed(context, SyncState.BACKEND_CLOUD, folderName, name, rf.modified)
                        SyncState.clearDiverged(context, SyncState.BACKEND_CLOUD, folderName, name)
                        noteDevice(context, folderName, name, rf.device)
                    }
                    ok = r && ok
                }
                // 「両方残す」で分かれたまま合意した組み合わせ（項目35）：両側とも
                // その時刻から動いていなければ、違う版のままでも同期済みとして扱う
                div != null && SyncState.divergedUnchanged(lf.lastModified(), rf.modified, div) -> {
                    SyncState.removeConflict(context, SyncState.BACKEND_CLOUD, folderName, name)
                }
                // 分かれた合意から端末だけが動いた：通常の送信
                div != null && kotlin.math.abs(lf.lastModified() - div.first) > TOLERANCE_MS && kotlin.math.abs(rf.modified - div.second) <= TOLERANCE_MS -> {
                    val r = uploadAligned(context, api, folderId, folderName, name, lf, rf)
                    ok = r && ok
                }
                // 分かれた合意から同期先だけが動いた：通常の受信
                div != null && kotlin.math.abs(rf.modified - div.second) > TOLERANCE_MS && kotlin.math.abs(lf.lastModified() - div.first) <= TOLERANCE_MS -> {
                    // 上書き保護（項目22）：保護されたゲームのセーブは受けない
                    if (SyncExtra.isProtectedFile(context, folderName, name)) {
                        SyncLog.record(context, SyncState.BACKEND_CLOUD, SyncLog.KIND_PROTECT, folderName, name, true)
                    } else {
                        val r = download(context, api, folderName, rf, lf)
                        if (r) {
                            SyncState.setAgreed(context, SyncState.BACKEND_CLOUD, folderName, name, rf.modified)
                            noteDevice(context, folderName, name, rf.device)
                            SyncState.removeConflict(context, SyncState.BACKEND_CLOUD, folderName, name)
                            SyncState.clearDiverged(context, SyncState.BACKEND_CLOUD, folderName, name)
                        }
                        ok = r && ok
                    }
                }
                // 競合（項目1・項目35）。扱いが「新しい方を残す」のときはこの分岐に
                // 入らず、下の時刻比べが新しいほうへ寄せる
                ((agreed != null && SyncState.bothChanged(lf.lastModified(), rf.modified, agreed)) || div != null) &&
                    conflictPolicy(context) != SyncMeta.ConflictPolicy.NEWER -> {
                    if (!handleConflict(context, api, folderId, folderName, name, lf, rf, localDir, remote)) ok = false
                }
                rf.modified > lf.lastModified() + TOLERANCE_MS -> {
                    // 上書き保護（項目22）：保護されたゲームのセーブは受けない
                    if (SyncExtra.isProtectedFile(context, folderName, name)) {
                        SyncLog.record(context, SyncState.BACKEND_CLOUD, SyncLog.KIND_PROTECT, folderName, name, true)
                        continue
                    }
                    val r = download(context, api, folderName, rf, lf)
                    if (r) {
                        SyncState.setAgreed(context, SyncState.BACKEND_CLOUD, folderName, name, rf.modified)
                        noteDevice(context, folderName, name, rf.device)
                        // 片側だけの変化に戻っていたら、古い競合の控えは要らない
                        SyncState.removeConflict(context, SyncState.BACKEND_CLOUD, folderName, name)
                        SyncState.clearDiverged(context, SyncState.BACKEND_CLOUD, folderName, name)
                    }
                    ok = r && ok
                }
                lf.lastModified() > rf.modified + TOLERANCE_MS -> {
                    val r = uploadAligned(context, api, folderId, folderName, name, lf, rf)
                    ok = r && ok
                }
                else -> {
                    // ほぼ同じ時刻：同期済みとみなす。合意時刻が無ければここで記録する
                    if (agreed == null) SyncState.setAgreed(context, SyncState.BACKEND_CLOUD, folderName, name, lf.lastModified())
                    noteDevice(context, folderName, name, rf.device)
                    SyncState.removeConflict(context, SyncState.BACKEND_CLOUD, folderName, name)
                    SyncState.clearDiverged(context, SyncState.BACKEND_CLOUD, folderName, name)
                }
            }
        }
        for ((name, lf) in localByName) {
            if (name in remote) continue
            if (SyncState.isExcludedFile(context, SyncState.BACKEND_CLOUD, folderName, name)) continue
            // 競合の控えがあるファイルは、片側が消えていても勝手に決めない（解決で扱う）
            if (SyncState.hasConflict(context, SyncState.BACKEND_CLOUD, folderName, name)) continue
            val r = uploadOne(context, api, folderId, null, folderName, lf)
            if (r) {
                SyncState.setAgreed(context, SyncState.BACKEND_CLOUD, folderName, name, lf.lastModified())
                noteDevice(context, folderName, name, deviceName(context))
            }
            ok = r && ok
        }
        return ok
    }

    /**
     * 送信して合意を記録する（ドライブは端末の更新時刻をそのまま持つので、
     * 合意時刻は端末側の時刻）。通常の送信が済めば、正本はそろったので
     * 分かれた合意（項目35）も消す。古い版の整理（項目33）も従来どおり行う。
     */
    private fun uploadAligned(context: Context, api: DriveApi, folderId: String, folderName: String, name: String, lf: File, rf: DriveApi.Remote): Boolean {
        val r = uploadOne(context, api, folderId, rf.id, folderName, lf)
        if (r) {
            SyncState.setAgreed(context, SyncState.BACKEND_CLOUD, folderName, name, lf.lastModified())
            noteDevice(context, folderName, name, deviceName(context))
            SyncState.removeConflict(context, SyncState.BACKEND_CLOUD, folderName, name)
            SyncState.clearDiverged(context, SyncState.BACKEND_CLOUD, folderName, name)
            // 古い版の整理（項目33）：保持数を超えた版は、上げたついでに消す
            api.pruneRevisions(rf.id, historyKeep(context))
        }
        return r
    }

    /**
     * 競合の処理（項目35。FolderSync と同じ規則）。扱いは設定（[conflictPolicy]）：
     *   POPUP＝控えを残して利用者の選択を待つ（項目1の従来どおり）。
     *   BOTH＝両方の版を競合コピーの名前で残し、正本は両側とも今のまま。
     *     組み合わせを「分かれた合意」として記録する。
     *   NEWER＝呼び出し側の条件でこの関数には来ない。
     * 戻り値 false は「両方残すのに失敗して、選択ポップアップへ回した」とき。
     */
    private fun handleConflict(context: Context, api: DriveApi, folderId: String, folderName: String, name: String, lf: File, rf: DriveApi.Remote, localDir: File, remote: Map<String, DriveApi.Remote>): Boolean {
        if (conflictPolicy(context) == SyncMeta.ConflictPolicy.BOTH &&
            keepBoth(context, api, folderId, folderName, name, lf, rf, localDir, remote)
        ) {
            SyncState.setDiverged(context, SyncState.BACKEND_CLOUD, folderName, name, lf.lastModified(), rf.modified)
            SyncState.removeConflict(context, SyncState.BACKEND_CLOUD, folderName, name)
            return true
        }
        SyncState.addConflict(context, SyncState.Conflict(
            SyncState.BACKEND_CLOUD, folderName, name,
            lf.lastModified(), rf.modified, rf.id, rf.size, rf.device, lf.length()))
        return conflictPolicy(context) != SyncMeta.ConflictPolicy.BOTH
    }

    /**
     * 「両方残す」の実体（項目35）：同期先の版は競合コピーの名前で端末へ受け、
     * 端末の版は競合コピーの名前で同期先へ送る。正本の名前の両側は触らない。
     * 名前は「元の名前.conflict-<その版の端末>-<その版の日時>」（SyncState が決める）。
     * コピーは通常のファイルとして次回以降の同期でも行き来する。
     */
    private fun keepBoth(context: Context, api: DriveApi, folderId: String, folderName: String, name: String, lf: File, rf: DriveApi.Remote, localDir: File, remote: Map<String, DriveApi.Remote>): Boolean {
        // 同期先の版 → 端末へ（競合コピーの名前で。受け取りは download が
        // ステートの圧縮を戻すので、端末側の形で置かれる）
        val localCopyName = SyncState.conflictCopyName(name, rf.device ?: "remote", rf.modified) { candidate ->
            File(localDir, candidate).exists() || candidate in remote
        }
        if (!download(context, api, folderName, rf, File(localDir, localCopyName))) return false
        // 端末の版 → 同期先へ（競合コピーの名前で。ドライブ側の名前は
        // ファイル名で決まるので、名前付きの一時ファイルを用意する）
        val remoteCopyName = SyncState.conflictCopyName(name, deviceName(context), lf.lastModified()) { candidate ->
            candidate in remote || File(localDir, candidate).exists()
        }
        val tmpDir = File(context.cacheDir, "syncboth/cloud").apply { mkdirs() }
        val named = File(tmpDir, remoteCopyName)
        val copied = runCatching {
            lf.copyTo(named, overwrite = true)
            named.setLastModified(lf.lastModified())
            true
        }.getOrDefault(false)
        if (!copied) { named.delete(); return false }
        // ステートは通常の送信と同じく、圧縮した形で送る（項目17）
        val packed = if (folderName == SyncState.FOLDER_STATES && StateZip.isStateName(remoteCopyName)) {
            StateZip.packToTemp(context, named)
        } else null
        val sent = api.upload(folderId, null, packed ?: named, folderName)
        packed?.delete()
        named.delete()
        if (!sent) return false
        SyncLog.record(context, SyncState.BACKEND_CLOUD, SyncLog.KIND_BOTH, folderName, name, true)
        return true
    }

    /** プラグイン版の競合の処理（項目35。syncDir の handleConflict と同じ規則） */
    private fun handlePluginConflict(context: Context, api: DriveApi, folderId: String, folderName: String, name: String, lf: File, rf: DriveApi.Remote, remote: Map<String, DriveApi.Remote>): Boolean {
        if (conflictPolicy(context) == SyncMeta.ConflictPolicy.BOTH &&
            keepBothPlugins(context, api, folderId, folderName, name, lf, rf, remote)
        ) {
            SyncState.setDiverged(context, SyncState.BACKEND_CLOUD, folderName, name, lf.lastModified(), rf.modified)
            SyncState.removeConflict(context, SyncState.BACKEND_CLOUD, folderName, name)
            return true
        }
        SyncState.addConflict(context, SyncState.Conflict(
            SyncState.BACKEND_CLOUD, folderName, name,
            lf.lastModified(), rf.modified, rf.id, rf.size, rf.device, lf.length()))
        return conflictPolicy(context) != SyncMeta.ConflictPolicy.BOTH
    }

    /**
     * プラグイン版の「両方残す」（項目35）：同期先の版は競合コピーの同期名で
     * 端末へ受け、端末の版は競合コピーの同期名で同期先へ送る。端末側のコピーの
     * 置き先は [SyncExtra.pluginLocalTarget]（コピーは .json で終わらない名前の
     * ため、プラグインの一覧には出ない＝保存専用）。
     */
    private fun keepBothPlugins(context: Context, api: DriveApi, folderId: String, folderName: String, name: String, lf: File, rf: DriveApi.Remote, remote: Map<String, DriveApi.Remote>): Boolean {
        val localCopyName = SyncState.conflictCopyName(name, rf.device ?: "remote", rf.modified) { candidate ->
            candidate in remote || (SyncExtra.pluginLocalTarget(context, candidate)?.exists() == true)
        }
        val target = SyncExtra.pluginLocalTarget(context, localCopyName) ?: return false
        target.parentFile?.mkdirs()
        if (!download(context, api, folderName, rf, target)) return false
        val remoteCopyName = SyncState.conflictCopyName(name, deviceName(context), lf.lastModified()) { candidate ->
            candidate in remote || (SyncExtra.pluginLocalTarget(context, candidate)?.exists() == true)
        }
        val tmpDir = File(context.cacheDir, "syncboth/cloud").apply { mkdirs() }
        val named = File(tmpDir, remoteCopyName)
        val copied = runCatching {
            lf.copyTo(named, overwrite = true)
            named.setLastModified(lf.lastModified())
            true
        }.getOrDefault(false)
        if (!copied) { named.delete(); return false }
        val sent = api.upload(folderId, null, named, folderName)
        named.delete()
        if (!sent) return false
        SyncLog.record(context, SyncState.BACKEND_CLOUD, SyncLog.KIND_BOTH, folderName, name, true)
        return true
    }

    // ---- プラグインと画面写真（項目26。syncDir と同じ規則を、平らな名前と名前判定で） ----

    /** プラグインの同期（入れ子を [SyncExtra] の同期名で平らに扱う。判定は syncDir と同じ） */
    private fun syncPlugins(context: Context, api: DriveApi): Boolean {
        val folderName = SyncExtra.FOLDER_PLUGINS
        val folderId = api.ensureFolder(folderName) ?: return false
        val remote = api.listFiles(folderId) ?: return false
        val locals = SyncExtra.pluginLocalFiles(context)
        SyncProgress.begin(SyncState.BACKEND_CLOUD, folderName, remote.size + locals.keys.count { it !in remote })
        var ok = true
        for ((name, rf) in remote) {
            if (!syncable(name)) continue
            if (SyncExtra.isExcludedPlugin(context, SyncState.BACKEND_CLOUD, name)) continue
            val lf = locals[name]
            val agreed = SyncState.agreed(context, SyncState.BACKEND_CLOUD, folderName, name)
            val div = SyncState.diverged(context, SyncState.BACKEND_CLOUD, folderName, name)
            when {
                lf == null -> {
                    // 消したゲームの猶予（項目45。プラグインも同じ門番を通す）
                    val grace = SyncGrace.gate(context, SyncState.BACKEND_CLOUD, folderName, name)
                    if (grace == SyncGrace.HOLD) continue
                    if (grace == SyncGrace.EXPIRED) {
                        val r = api.deleteFile(rf.id)
                        if (r) SyncState.clearAgreed(context, SyncState.BACKEND_CLOUD, folderName, name)
                        ok = r && ok
                        continue
                    }
                    if (SyncState.hasConflict(context, SyncState.BACKEND_CLOUD, folderName, name)) continue
                    if (propagateDeletes(context) && agreed != null &&
                        kotlin.math.abs(rf.modified - agreed) <= TOLERANCE_MS
                    ) {
                        val r = api.deleteFile(rf.id)
                        if (r) SyncState.clearAgreed(context, SyncState.BACKEND_CLOUD, folderName, name)
                        ok = r && ok
                        continue
                    }
                    val target = SyncExtra.pluginLocalTarget(context, name) ?: continue
                    val r = download(context, api, folderName, rf, target)
                    if (r) {
                        SyncState.setAgreed(context, SyncState.BACKEND_CLOUD, folderName, name, rf.modified)
                        SyncState.clearDiverged(context, SyncState.BACKEND_CLOUD, folderName, name)
                        noteDevice(context, folderName, name, rf.device)
                    }
                    ok = r && ok
                }
                // 分かれた合意（項目35。syncDir と同じ3分岐）
                div != null && SyncState.divergedUnchanged(lf.lastModified(), rf.modified, div) -> {
                    SyncState.removeConflict(context, SyncState.BACKEND_CLOUD, folderName, name)
                }
                div != null && kotlin.math.abs(lf.lastModified() - div.first) > TOLERANCE_MS && kotlin.math.abs(rf.modified - div.second) <= TOLERANCE_MS -> {
                    val r = uploadAligned(context, api, folderId, folderName, name, lf, rf)
                    ok = r && ok
                }
                div != null && kotlin.math.abs(rf.modified - div.second) > TOLERANCE_MS && kotlin.math.abs(lf.lastModified() - div.first) <= TOLERANCE_MS -> {
                    val r = download(context, api, folderName, rf, lf)
                    if (r) {
                        SyncState.setAgreed(context, SyncState.BACKEND_CLOUD, folderName, name, rf.modified)
                        noteDevice(context, folderName, name, rf.device)
                        SyncState.removeConflict(context, SyncState.BACKEND_CLOUD, folderName, name)
                        SyncState.clearDiverged(context, SyncState.BACKEND_CLOUD, folderName, name)
                    }
                    ok = r && ok
                }
                // 競合（項目1・項目35）。「新しい方を残す」のときは時刻比べへ落とす
                ((agreed != null && SyncState.bothChanged(lf.lastModified(), rf.modified, agreed)) || div != null) &&
                    conflictPolicy(context) != SyncMeta.ConflictPolicy.NEWER -> {
                    if (!handlePluginConflict(context, api, folderId, folderName, name, lf, rf, remote)) ok = false
                }
                rf.modified > lf.lastModified() + TOLERANCE_MS -> {
                    val r = download(context, api, folderName, rf, lf)
                    if (r) {
                        SyncState.setAgreed(context, SyncState.BACKEND_CLOUD, folderName, name, rf.modified)
                        noteDevice(context, folderName, name, rf.device)
                        SyncState.removeConflict(context, SyncState.BACKEND_CLOUD, folderName, name)
                        SyncState.clearDiverged(context, SyncState.BACKEND_CLOUD, folderName, name)
                    }
                    ok = r && ok
                }
                lf.lastModified() > rf.modified + TOLERANCE_MS -> {
                    val r = uploadAligned(context, api, folderId, folderName, name, lf, rf)
                    ok = r && ok
                }
                else -> {
                    if (agreed == null) SyncState.setAgreed(context, SyncState.BACKEND_CLOUD, folderName, name, lf.lastModified())
                    noteDevice(context, folderName, name, rf.device)
                    SyncState.removeConflict(context, SyncState.BACKEND_CLOUD, folderName, name)
                    SyncState.clearDiverged(context, SyncState.BACKEND_CLOUD, folderName, name)
                }
            }
        }
        for ((name, lf) in locals) {
            if (name in remote) continue
            if (SyncExtra.isExcludedPlugin(context, SyncState.BACKEND_CLOUD, name)) continue
            if (SyncState.hasConflict(context, SyncState.BACKEND_CLOUD, folderName, name)) continue
            val r = uploadOne(context, api, folderId, null, folderName, lf)
            if (r) {
                SyncState.setAgreed(context, SyncState.BACKEND_CLOUD, folderName, name, lf.lastModified())
                noteDevice(context, folderName, name, deviceName(context))
            }
            ok = r && ok
        }
        return ok
    }

    /** 画面写真の同期（名前と大きさで判定する。[ShotStore] が写真置き場を吸収する） */
    private fun syncShots(context: Context, api: DriveApi): Boolean {
        val folderName = SyncExtra.FOLDER_SHOTS
        val folderId = api.ensureFolder(folderName) ?: return false
        val remote = api.listFiles(folderId) ?: return false
        val locals = ShotStore.localShots(context)
        val localByName = locals.associateBy { it.name }
        val synced = SyncExtra.syncedShots(context, SyncState.BACKEND_CLOUD)
        SyncProgress.begin(SyncState.BACKEND_CLOUD, folderName, remote.size + locals.size)
        var ok = true
        for ((name, rf) in remote) {
            if (!syncable(name)) continue
            val lf = localByName[name]
            when {
                lf == null -> {
                    if (propagateDeletes(context) && synced[name] != null && synced[name] == rf.size) {
                        val r = api.deleteFile(rf.id)
                        ok = r && ok
                        SyncProgress.tick(SyncState.BACKEND_CLOUD, name)
                        continue
                    }
                    val tmp = File(context.cacheDir, "syncshots-in").apply { mkdirs() }.let { File(it, name) }
                    val got = api.download(rf.id, tmp) && (rf.size < 0 || tmp.length() == rf.size)
                    val written = if (got) ShotStore.writeShot(context, name, tmp) else -1L
                    tmp.delete()
                    if (written >= 0) {
                        SyncExtra.markShotSynced(context, SyncState.BACKEND_CLOUD, name, rf.size)
                        runDownCount++
                        SyncLog.record(context, SyncState.BACKEND_CLOUD, SyncLog.KIND_DOWN, folderName, name, true)
                    } else {
                        SyncLog.record(context, SyncState.BACKEND_CLOUD, SyncLog.KIND_DOWN, folderName, name, false)
                        ok = false
                    }
                }
                lf.size == rf.size -> {
                    if (synced[name] != rf.size) SyncExtra.markShotSynced(context, SyncState.BACKEND_CLOUD, name, rf.size)
                }
                else -> {
                    SyncLog.record(context, SyncState.BACKEND_CLOUD, SyncLog.KIND_DOWN, folderName, name, false, "size-differs")
                    ok = false
                }
            }
            SyncProgress.tick(SyncState.BACKEND_CLOUD, name)
        }
        for ((name, shot) in localByName) {
            if (name in remote) continue
            val tmp = ShotStore.materialize(context, shot)
            if (tmp == null) { ok = false; continue }
            val r = uploadOne(context, api, folderId, null, folderName, tmp)
            tmp.delete()
            if (r) {
                SyncExtra.markShotSynced(context, SyncState.BACKEND_CLOUD, name, shot.size)
            } else ok = false
        }
        return ok
    }

    // ---- プレビュー（項目20：何も変えずに、次の同期の内訳を計算する） ----

    fun previewSync(context: Context, onDone: (List<SyncPreview.Item>?) -> Unit) {
        val app = context.applicationContext
        executor.execute {
            val out = runCatching {
                if (!isSignedIn(app)) null
                else {
                    val api = DriveApi(app) { token(app, it) }
                    if (api.token() == null) null
                    else {
                        val items = ArrayList<SyncPreview.Item>()
                        var failed = false
                        for (folder in listOf(
                            SyncState.FOLDER_SAVES, SyncState.FOLDER_STATES, SyncState.FOLDER_SETTINGS, SyncExtra.FOLDER_CHEATS
                        )) {
                            if (!syncCategory(app, folder)) continue
                            val dir = localDir(app, folder)
                            val filter: (File) -> Boolean = if (folder == SyncState.FOLDER_SETTINGS) {
                                { it.name.startsWith("game_") && it.name.endsWith(".xml") && syncable(it.name) }
                            } else {
                                { syncable(it.name) }
                            }
                            val part = previewDir(app, api, folder, dir, filter)
                            if (part == null) { failed = true; break }
                            items += part
                        }
                        if (!failed && syncCategory(app, SyncExtra.FOLDER_PLUGINS)) {
                            val part = previewPlugins(app, api)
                            if (part == null) failed = true else items += part
                        }
                        if (!failed && syncCategory(app, SyncExtra.FOLDER_SHOTS)) {
                            val part = previewShots(app, api)
                            if (part == null) failed = true else items += part
                        }
                        if (failed) null else items
                    }
                }
            }.getOrNull()
            Handler(Looper.getMainLooper()).post { onDone(out) }
        }
    }

    /** 1 分類分のプレビュー（syncDir と同じ判定。フォルダは作らない） */
    private fun previewDir(
        context: Context,
        api: DriveApi,
        folderName: String,
        localDir: File,
        filter: (File) -> Boolean
    ): List<SyncPreview.Item>? {
        val folderId = api.findFolder(folderName) ?: return emptyList()
        val remote = api.listFiles(folderId) ?: return null
        val locals = (localDir.listFiles() ?: emptyArray()).filter { it.isFile && filter(it) }
        val localByName = locals.associateBy { it.name }
        val out = ArrayList<SyncPreview.Item>()
        for ((name, rf) in remote) {
            if (!syncable(name)) continue
            if (SyncState.isExcludedFile(context, SyncState.BACKEND_CLOUD, folderName, name)) continue
            val lf = localByName[name]
            val agreed = SyncState.agreed(context, SyncState.BACKEND_CLOUD, folderName, name)
            when {
                SyncState.hasConflict(context, SyncState.BACKEND_CLOUD, folderName, name) ->
                    out += SyncPreview.Item(folderName, name, SyncPreview.Action.CONFLICT)
                lf == null -> {
                    if (propagateDeletes(context) && agreed != null &&
                        kotlin.math.abs(rf.modified - agreed) <= TOLERANCE_MS
                    ) {
                        out += SyncPreview.Item(folderName, name, SyncPreview.Action.DELETE_REMOTE)
                    } else {
                        out += SyncPreview.Item(folderName, name, SyncPreview.Action.DOWNLOAD)
                    }
                }
                agreed != null && SyncState.bothChanged(lf.lastModified(), rf.modified, agreed) ->
                    out += SyncPreview.Item(folderName, name, SyncPreview.Action.CONFLICT)
                rf.modified > lf.lastModified() + TOLERANCE_MS -> {
                    out += if (SyncExtra.isProtectedFile(context, folderName, name)) {
                        SyncPreview.Item(folderName, name, SyncPreview.Action.PROTECTED)
                    } else {
                        SyncPreview.Item(folderName, name, SyncPreview.Action.DOWNLOAD)
                    }
                }
                lf.lastModified() > rf.modified + TOLERANCE_MS ->
                    out += SyncPreview.Item(folderName, name, SyncPreview.Action.UPLOAD)
            }
        }
        for ((name, _) in localByName) {
            if (name in remote) continue
            if (SyncState.isExcludedFile(context, SyncState.BACKEND_CLOUD, folderName, name)) continue
            if (SyncState.hasConflict(context, SyncState.BACKEND_CLOUD, folderName, name)) continue
            out += SyncPreview.Item(folderName, name, SyncPreview.Action.UPLOAD)
        }
        return out
    }

    private fun previewPlugins(context: Context, api: DriveApi): List<SyncPreview.Item>? {
        val folderName = SyncExtra.FOLDER_PLUGINS
        val folderId = api.findFolder(folderName) ?: return emptyList()
        val remote = api.listFiles(folderId) ?: return null
        val locals = SyncExtra.pluginLocalFiles(context)
        val out = ArrayList<SyncPreview.Item>()
        for ((name, rf) in remote) {
            if (!syncable(name)) continue
            if (SyncExtra.isExcludedPlugin(context, SyncState.BACKEND_CLOUD, name)) continue
            val lf = locals[name]
            val agreed = SyncState.agreed(context, SyncState.BACKEND_CLOUD, folderName, name)
            when {
                SyncState.hasConflict(context, SyncState.BACKEND_CLOUD, folderName, name) ->
                    out += SyncPreview.Item(folderName, name, SyncPreview.Action.CONFLICT)
                lf == null -> {
                    if (propagateDeletes(context) && agreed != null &&
                        kotlin.math.abs(rf.modified - agreed) <= TOLERANCE_MS
                    ) {
                        out += SyncPreview.Item(folderName, name, SyncPreview.Action.DELETE_REMOTE)
                    } else {
                        out += SyncPreview.Item(folderName, name, SyncPreview.Action.DOWNLOAD)
                    }
                }
                agreed != null && SyncState.bothChanged(lf.lastModified(), rf.modified, agreed) ->
                    out += SyncPreview.Item(folderName, name, SyncPreview.Action.CONFLICT)
                rf.modified > lf.lastModified() + TOLERANCE_MS ->
                    out += SyncPreview.Item(folderName, name, SyncPreview.Action.DOWNLOAD)
                lf.lastModified() > rf.modified + TOLERANCE_MS ->
                    out += SyncPreview.Item(folderName, name, SyncPreview.Action.UPLOAD)
            }
        }
        for ((name, _) in locals) {
            if (name in remote) continue
            if (SyncExtra.isExcludedPlugin(context, SyncState.BACKEND_CLOUD, name)) continue
            if (SyncState.hasConflict(context, SyncState.BACKEND_CLOUD, folderName, name)) continue
            out += SyncPreview.Item(folderName, name, SyncPreview.Action.UPLOAD)
        }
        return out
    }

    private fun previewShots(context: Context, api: DriveApi): List<SyncPreview.Item>? {
        val folderName = SyncExtra.FOLDER_SHOTS
        val folderId = api.findFolder(folderName) ?: return emptyList()
        val remote = api.listFiles(folderId) ?: return null
        val locals = ShotStore.localShots(context).associateBy { it.name }
        val out = ArrayList<SyncPreview.Item>()
        for ((name, rf) in remote) {
            if (!syncable(name)) continue
            val lf = locals[name]
            if (lf == null) out += SyncPreview.Item(folderName, name, SyncPreview.Action.DOWNLOAD)
            else if (lf.size != rf.size) out += SyncPreview.Item(folderName, name, SyncPreview.Action.CONFLICT)
        }
        for ((name, _) in locals) {
            if (name !in remote) out += SyncPreview.Item(folderName, name, SyncPreview.Action.UPLOAD)
        }
        return out
    }

    /** ドライブから受ける（結果は同期の記録へ残す。項目13） */
    private fun download(context: Context, api: DriveApi, folderName: String, rf: DriveApi.Remote, target: File): Boolean {
        SyncProgress.tick(SyncState.BACKEND_CLOUD, target.name)
        val r = downloadInner(api, rf, target)
        if (r) runDownCount++
        SyncLog.record(context, SyncState.BACKEND_CLOUD, SyncLog.KIND_DOWN, folderName, target.name, r)
        return r
    }

    /**
     * 受け取りの実体。上書きするときは .beforesync の予備を残し、時刻はドライブ側に合わせる。
     * 照合（項目15）：長さと、ドライブが持っている MD5 があれば中身のハッシュも照らす。
     * 合わない受け取りは端末側へ書き込まない。圧縮済みで届いたステート（項目17）は、
     * 元の形へ戻してから置く。
     */
    private fun downloadInner(api: DriveApi, rf: DriveApi.Remote, target: File): Boolean {
        val tmp = File(target.parentFile, target.name + ".mgbatmp")
        // 続きからの受け取り（項目29）：受けかけが残っていれば、そこから続ける
        if (!api.download(rf.id, tmp, rf.size, rf.modified)) {
            // 受けかけ（版の素性が合う途中までの分）は次回のために残し、それ以外は片付ける
            if (!(rf.size > 0 && tmp.length() in 1 until rf.size)) tmp.delete()
            return false
        }
        if (rf.size >= 0 && tmp.length() != rf.size) { tmp.delete(); return false }
        if (rf.md5 != null && md5Hex(tmp)?.equals(rf.md5, ignoreCase = true) != true) { tmp.delete(); return false }
        var incoming = tmp
        if (StateZip.isPacked(tmp)) {
            val plain = File(target.parentFile, target.name + ".mgbatmp2")
            if (!StateZip.unpack(tmp, plain)) { tmp.delete(); plain.delete(); return false }
            tmp.delete()
            incoming = plain
        }
        if (target.exists()) runCatching { target.copyTo(File(target.parentFile, target.name + ".beforesync"), overwrite = true) }
        // 先に消してから付け替えると、その間に止まったとき受け先が無くなる。
        // 付け替えは上書きでそのまま行い、できないときだけ写しに切り替える（SaveEditCore.writeAtomic と同じ流儀）
        val moved = runCatching {
            if (incoming.renameTo(target)) true
            else { incoming.copyTo(target, overwrite = true); incoming.delete(); true }
        }.getOrDefault(false)
        if (!moved) { incoming.delete(); return false }
        target.setLastModified(rf.modified)
        return true
    }

    /**
     * 同期の送信 1 件分（項目13・項目17）。ステートは圧縮した一時ファイルを送り、
     * 結果を同期の記録へ残す。サイドカーの送信（項目8）は対象外で、呼び出し側が
     * 従来どおり api.upload を直接使う。
     */
    private fun uploadOne(context: Context, api: DriveApi, folderId: String, existingId: String?, folderName: String, lf: File): Boolean {
        SyncProgress.tick(SyncState.BACKEND_CLOUD, lf.name)
        val packed = if (folderName == SyncState.FOLDER_STATES && StateZip.isStateName(lf.name)) {
            StateZip.packToTemp(context, lf)
        } else null
        val r = api.upload(folderId, existingId, packed ?: lf, folderName)
        packed?.delete()
        if (r) runUpCount++
        SyncLog.record(context, SyncState.BACKEND_CLOUD, SyncLog.KIND_UP, folderName, lf.name, r)
        return r
    }

    /** ファイルの MD5（16 進小文字）。取れなければ null */
    private fun md5Hex(file: File): String? = runCatching {
        val digest = java.security.MessageDigest.getInstance("MD5")
        file.inputStream().use { input ->
            val buf = ByteArray(64 * 1024)
            while (true) {
                val n = input.read(buf)
                if (n < 0) break
                digest.update(buf, 0, n)
            }
        }
        digest.digest().joinToString("") { "%02x".format(it) }
    }.getOrNull()

    /** 更新端末の控え（項目8）。同期先の版に端末名が付いていればそれを、無ければ不明として消す */
    private fun noteDevice(context: Context, folder: String, name: String, device: String?) {
        if (device.isNullOrBlank()) SyncMeta.clearDevice(context, SyncMeta.PROVIDER_CLOUD, folder, name)
        else SyncMeta.recordDevice(context, SyncMeta.PROVIDER_CLOUD, folder, name, device)
    }

    /** この端末の表示名（競合のときに相手側の端末を出すための控え。取れなければ null） */
    private fun deviceName(context: Context): String? =
        runCatching { android.provider.Settings.Global.getString(context.contentResolver, "device_name") }.getOrNull()
            ?.trim()?.takeIf { it.isNotEmpty() }
            ?: Build.MODEL?.trim()?.takeIf { it.isNotEmpty() }

    /** 端末側のフォルダ（分類名から。doSync と同じ置き場所） */
    private fun localDir(context: Context, folder: String): File = when (folder) {
        "settings" -> File(context.applicationInfo.dataDir, "shared_prefs")
        else -> UserData.dir(context, folder)
    }

    // ---- 競合の解決と、版の履歴（項目1・項目5。裏の糸で走り、結果はメインの糸で返す） ----

    /**
     * 競合の解決。[keepLocal] なら端末側を同期先へ送り、でなければ同期先を端末へ受ける。
     * 選んだ側が既に消えているときは、残っている側へそろえて控えだけ片付ける
     * （消したことは伝えない、という同期の規則はここでも守る）。
     */
    fun resolveConflict(context: Context, conflict: SyncState.Conflict, keepLocal: Boolean, onDone: (Boolean) -> Unit) {
        val app = context.applicationContext
        executor.execute {
            SyncLock.lock.lock()
            val ok = try {
                runCatching { resolveConflictInternal(app, conflict, keepLocal) }.getOrDefault(false)
            } finally { SyncLock.lock.unlock() }
            Handler(Looper.getMainLooper()).post { onDone(ok) }
        }
    }

    private fun resolveConflictInternal(context: Context, conflict: SyncState.Conflict, keepLocal: Boolean): Boolean {
        if (!isSignedIn(context)) return false
        // 切り替え待ちの競合の控えは前のアカウントのものなので触らない（項目47）
        if (CloudAccounts.pendingFrom(context) != null) return false
        val api = DriveApi(context) { token(context, it) }
        if (api.token() == null) return false
        val folderId = api.ensureFolder(conflict.folder) ?: return false
        val remote = api.listFiles(folderId) ?: return false
        val rf = remote[conflict.name]
        val dir = localDir(context, conflict.folder)
        val lf = File(dir, conflict.name).takeIf { it.isFile }
        val done = when {
            keepLocal && lf != null -> {
                val r = uploadOne(context, api, folderId, rf?.id, conflict.folder, lf)
                if (r) SyncState.setAgreed(context, SyncState.BACKEND_CLOUD, conflict.folder, conflict.name, lf.lastModified())
                r
            }
            !keepLocal && rf != null -> {
                val r = download(context, api, conflict.folder, rf, File(dir, conflict.name))
                if (r) SyncState.setAgreed(context, SyncState.BACKEND_CLOUD, conflict.folder, conflict.name, rf.modified)
                r
            }
            // 選んだ側が消えている：残っている側へそろえる（無ければ控えを片付けるだけ）
            lf == null && rf != null -> {
                val r = download(context, api, conflict.folder, rf, File(dir, conflict.name))
                if (r) SyncState.setAgreed(context, SyncState.BACKEND_CLOUD, conflict.folder, conflict.name, rf.modified)
                r
            }
            rf == null && lf != null -> {
                val r = uploadOne(context, api, folderId, null, conflict.folder, lf)
                if (r) SyncState.setAgreed(context, SyncState.BACKEND_CLOUD, conflict.folder, conflict.name, lf.lastModified())
                r
            }
            else -> true // 両方とも無い：片付けるだけ
        }
        if (done) SyncState.removeConflict(context, SyncState.BACKEND_CLOUD, conflict.folder, conflict.name)
        return done
    }

    /** 履歴の対象ファイル（設定画面の「前の版に戻す」用） */
    data class HistoryFile(val name: String, val modified: Long)

    /** 初回復元の仕事 1 件分（項目11） */
    private data class RestoreJob(val folder: String, val dir: File, val name: String, val rf: DriveApi.Remote)

    /** 版 1 件分（設定画面用） */
    data class HistoryVersion(val id: String, val modified: Long, val size: Long)

    /** 分類フォルダの中のファイル一覧を裏で取って返す（失敗は null） */
    /** 行き場のないファイル 1 件（項目39） */
    data class OrphanFile(val folder: String, val name: String, val modified: Long, val size: Long)

    /**
     * 行き場のないセーブ・ステートの一覧（項目39）：ドライブ側にあるのに、
     * そのゲームがこの端末に無いもの。フォルダは作らない（findFolder で
     * 見るだけ）ので、この一覧表示が同期先を変えることは無い。
     * 取れなければ null（画面側は「取得できませんでした」）。
     */
    fun orphans(context: Context, onDone: (List<OrphanFile>?) -> Unit) {
        val app = context.applicationContext
        executor.execute {
            val out = runCatching {
                if (!isSignedIn(app)) null
                else {
                    val api = DriveApi(app) { token(app, it) }
                    if (api.token() == null) null
                    else {
                        val store = RomStore(app)
                        val keys = store.listRoms().map { store.saveKey(it.name) }
                        val found = ArrayList<OrphanFile>()
                        var failed = false
                        for (folder in listOf(SyncState.FOLDER_SAVES, SyncState.FOLDER_STATES)) {
                            val fid = api.findFolder(folder) ?: continue
                            val list = api.listFiles(fid)
                            if (list == null) { failed = true; break }
                            for ((name, rf) in list) {
                                if (!syncable(name)) continue
                                if (SyncState.isOrphan(folder, name, keys)) found += OrphanFile(folder, name, rf.modified, rf.size)
                            }
                        }
                        if (failed) null else found.sortedWith(compareBy({ it.folder }, { it.name }))
                    }
                }
            }.getOrNull()
            Handler(Looper.getMainLooper()).post { onDone(out) }
        }
    }

    /** 行き場のないファイルの削除（項目39。画面側で確認を取ってから呼ばれる） */
    fun deleteOrphan(context: Context, folder: String, name: String, onDone: (Boolean) -> Unit) {
        val app = context.applicationContext
        executor.execute {
            SyncLock.lock.lock()
            val ok = try {
                runCatching {
                    if (!isSignedIn(app)) false
                    else {
                        val api = DriveApi(app) { token(app, it) }
                        val fid = if (api.token() == null) null else api.findFolder(folder)
                        val rf = fid?.let { api.listFiles(it) }?.get(name)
                        if (rf == null) false
                        else {
                            val r = api.deleteFile(rf.id)
                            if (r) {
                                SyncState.clearAgreed(app, SyncState.BACKEND_CLOUD, folder, name)
                                SyncState.clearDiverged(app, SyncState.BACKEND_CLOUD, folder, name)
                                SyncState.removeConflict(app, SyncState.BACKEND_CLOUD, folder, name)
                                SyncMeta.clearDevice(app, SyncMeta.PROVIDER_CLOUD, folder, name)
                            }
                            r
                        }
                    }
                }.getOrDefault(false)
            } finally { SyncLock.lock.unlock() }
            Handler(Looper.getMainLooper()).post { onDone(ok) }
        }
    }

    fun historyFiles(context: Context, folder: String, onDone: (List<HistoryFile>?) -> Unit) {
        val app = context.applicationContext
        executor.execute {
            val out = runCatching {
                if (!isSignedIn(app)) null
                else {
                    val api = DriveApi(app) { token(app, it) }
                    if (api.token() == null) null
                    else api.ensureFolder(folder)?.let { fid ->
                        api.listFiles(fid)?.map { (name, rf) -> HistoryFile(name, rf.modified) }
                            ?.sortedBy { it.name }
                    }
                }
            }.getOrNull()
            Handler(Looper.getMainLooper()).post { onDone(out) }
        }
    }

    /** 1 ファイルの版の一覧を裏で取って返す（いまの版も含む。失敗は null） */
    fun historyVersions(context: Context, folder: String, name: String, onDone: (List<HistoryVersion>?) -> Unit) {
        val app = context.applicationContext
        executor.execute {
            val out = runCatching {
                if (!isSignedIn(app)) null
                else {
                    val api = DriveApi(app) { token(app, it) }
                    if (api.token() == null) null
                    else api.ensureFolder(folder)?.let { fid ->
                        val rf = api.listFiles(fid)?.get(name)
                        rf?.let { api.listRevisions(it.id)?.map { r -> HistoryVersion(r.id, r.modified, r.size) } }
                    }
                }
            }.getOrNull()
            Handler(Looper.getMainLooper()).post { onDone(out) }
        }
    }

    /**
     * 指定した版へ端末側のファイルを戻す。今の端末側は .beforesync に残す。
     * 戻したファイルの更新時刻は「いま」に寄せ、次の同期で同期先へ送られて
     * 戻した版が全体の正になるようにする（合意時刻は触らない：端末だけが
     * 変わった扱いになり、通常の規則で送られる）。
     */
    fun restoreHistory(context: Context, folder: String, name: String, versionId: String, onDone: (Boolean) -> Unit) {
        val app = context.applicationContext
        executor.execute {
            SyncLock.lock.lock()
            val ok = try {
                runCatching { restoreHistoryInternal(app, folder, name, versionId) }.getOrDefault(false)
            } finally { SyncLock.lock.unlock() }
            Handler(Looper.getMainLooper()).post { onDone(ok) }
        }
    }

    private fun restoreHistoryInternal(context: Context, folder: String, name: String, versionId: String): Boolean {
        if (!isSignedIn(context)) return false
        if (CloudAccounts.pendingFrom(context) != null) return false // 切り替え待ち（項目47）
        val api = DriveApi(context) { token(context, it) }
        if (api.token() == null) return false
        val folderId = api.ensureFolder(folder) ?: return false
        val rf = api.listFiles(folderId)?.get(name) ?: return false
        val revisions = api.listRevisions(rf.id) ?: return false
        val rev = revisions.firstOrNull { it.id == versionId } ?: return false
        val dir = localDir(context, folder)
        if (!dir.exists()) dir.mkdirs()
        val target = File(dir, name)
        val tmp = File(dir, name + ".mgbatmp")
        if (!api.downloadRevision(rf.id, rev.id, tmp)) { tmp.delete(); return false }
        if (rev.size >= 0 && tmp.length() != rev.size) { tmp.delete(); return false }
        // 版の中身は同期先の形（ステートは圧縮済みのことがある。項目17）なので、戻す前に元の形へ
        var incoming = tmp
        if (StateZip.isPacked(tmp)) {
            val plain = File(dir, name + ".mgbatmp2")
            if (!StateZip.unpack(tmp, plain)) { tmp.delete(); plain.delete(); return false }
            tmp.delete()
            incoming = plain
        }
        if (target.exists()) runCatching { target.copyTo(File(dir, name + ".beforesync"), overwrite = true) }
        val moved = runCatching {
            if (incoming.renameTo(target)) true
            else { incoming.copyTo(target, overwrite = true); incoming.delete(); true }
        }.getOrDefault(false)
        if (!moved) { incoming.delete(); return false }
        target.setLastModified(maxOf(System.currentTimeMillis(), rf.modified + TOLERANCE_MS + 1000L))
        SyncState.removeConflict(context, SyncState.BACKEND_CLOUD, folder, name)
        return true
    }

    // ---- 初回の復元（項目11） ----

    /**
     * 初回の案内からの復元：ドライブ側の内容をまとめて端末へ受ける（送りはしない）。
     * 分類の切替（項目4）が切の分類と、外す指定（項目7）のファイルは触らない。
     * 進み具合と結果はメインの糸で返す。手動の操作なので、タイミング（項目9）と
     * Wi-Fi のみ（項目10）の制限は受けない。
     */
    fun restoreAll(context: Context, onProgress: ((SyncMeta.RestoreProgress) -> Unit)? = null, onDone: (SyncMeta.RestoreResult) -> Unit) {
        val app = context.applicationContext
        executor.execute {
            syncing.set(true)
            SyncLock.lock.lock()
            val result = try {
                runCatching { restoreAllInternal(app, onProgress) }.getOrDefault(SyncMeta.RestoreResult(false, 0, 0))
            } finally { SyncLock.lock.unlock() }
            syncing.set(false)
            Handler(Looper.getMainLooper()).post { onDone(result) }
        }
    }

    private fun restoreAllInternal(context: Context, onProgress: ((SyncMeta.RestoreProgress) -> Unit)?): SyncMeta.RestoreResult {
        if (!isSignedIn(context)) { setStatus(context, STATUS_FAILED); return SyncMeta.RestoreResult(false, 0, 0) }
        // 切り替え待ちの間は、別のアカウントの内容で記録を上書きしない（項目47）
        if (CloudAccounts.pendingFrom(context) != null) { setStatus(context, STATUS_FAILED); return SyncMeta.RestoreResult(false, 0, 0) }
        val api = DriveApi(context) { token(context, it) }
        if (api.token() == null) { setStatus(context, STATUS_FAILED); return SyncMeta.RestoreResult(false, 0, 0) }
        // 先に全分類の一覧を取り、受ける対象（分類の切替・外す指定・サイドカーを除く）を数える
        val jobs = ArrayList<RestoreJob>()
        for (folder in SyncState.FOLDERS) {
            if (!syncCategory(context, folder)) continue
            val folderId = api.ensureFolder(folder) ?: run { setStatus(context, STATUS_FAILED); return SyncMeta.RestoreResult(false, 0, 0) }
            val remote = api.listFiles(folderId) ?: run { setStatus(context, STATUS_FAILED); return SyncMeta.RestoreResult(false, 0, 0) }
            val dir = localDir(context, folder)
            if (!dir.exists()) dir.mkdirs()
            for ((name, rf) in remote) {
                if (!syncable(name)) continue
                if (folder == SyncState.FOLDER_SETTINGS && !(name.startsWith("game_") && name.endsWith(".xml"))) continue
                if (SyncState.isExcludedFile(context, SyncState.BACKEND_CLOUD, folder, name)) continue
                jobs += RestoreJob(folder, dir, name, rf)
            }
        }
        var done = 0
        var files = 0
        var bytes = 0L
        var ok = true
        for (job in jobs) {
            val r = download(context, api, job.folder, job.rf, File(job.dir, job.name))
            done++
            if (r) {
                files++
                bytes += File(job.dir, job.name).length()
                SyncState.setAgreed(context, SyncState.BACKEND_CLOUD, job.folder, job.name, job.rf.modified)
                noteDevice(context, job.folder, job.name, job.rf.device)
            } else ok = false
            onProgress?.let { cb ->
                val p = SyncMeta.RestoreProgress(done, jobs.size)
                Handler(Looper.getMainLooper()).post { cb(p) }
            }
        }
        if (ok) {
            prefs(context).edit().putLong(KEY_LAST_SYNC, System.currentTimeMillis()).putInt(KEY_STATUS, STATUS_OK).apply()
        } else setStatus(context, STATUS_FAILED)
        return SyncMeta.RestoreResult(ok, files, bytes)
    }

    // ---- 接続テスト（項目27）・同期先を見る（項目30）・端末の整理（項目31）・ゲームごとの手動の上げ下げ（項目32） ----

    /** 接続テスト：小さなファイルを書いて、読み戻して、消す。結果はメインの糸で返す */
    fun testConnection(context: Context, onDone: (SyncMeta.TestOutcome) -> Unit) {
        val app = context.applicationContext
        executor.execute {
            val outcome = runCatching {
                if (!isSignedIn(app)) SyncMeta.TestOutcome(1, "not signed in")
                else {
                    val api = DriveApi(app) { token(app, it) }
                    val (step, error) = api.probe()
                    if (step != 0) SyncMeta.TestOutcome(step, error)
                    else {
                        // 本体の確認が済んだら、速度も測る（測れなければ、その旨だけを結果に載せる）
                        val bps = api.probeSpeed()
                        if (bps != null) SyncMeta.TestOutcome(0, null, bps)
                        else SyncMeta.TestOutcome(0, null, speedFailed = true)
                    }
                }
            }.getOrElse { SyncMeta.TestOutcome(1, it.message ?: it.javaClass.simpleName) }
            Handler(Looper.getMainLooper()).post { onDone(outcome) }
        }
    }

    /** 同期先に置かれているファイル 1 件分（項目30） */
    data class BrowseFile(val folder: String, val name: String, val modified: Long, val size: Long)

    /** 同期先の全分類のファイル一覧を裏で取って返す（失敗は null） */
    fun browseFiles(context: Context, onDone: (List<BrowseFile>?) -> Unit) {
        val app = context.applicationContext
        executor.execute {
            val out = runCatching {
                if (!isSignedIn(app)) null
                else {
                    val api = DriveApi(app) { token(app, it) }
                    if (api.token() == null) null
                    else {
                        val all = ArrayList<BrowseFile>()
                        var failed = false
                        for (folder in SyncState.FOLDERS) {
                            val fid = api.findFolder(folder)
                            if (fid == null) continue // フォルダ自体が無い＝その分類は空
                            val files = api.listFiles(fid)
                            if (files == null) { failed = true; break }
                            for ((name, rf) in files) {
                                if (!syncable(name)) continue
                                all += BrowseFile(folder, name, rf.modified, rf.size)
                            }
                        }
                        if (failed) null else all
                    }
                }
            }.getOrNull()
            Handler(Looper.getMainLooper()).post { onDone(out) }
        }
    }

    /** 同期先のファイル 1 件を消す（項目30。明示の操作なので、削除の伝播の設定とは無関係に消す） */
    fun browseDelete(context: Context, folder: String, name: String, onDone: (Boolean) -> Unit) {
        val app = context.applicationContext
        executor.execute {
            SyncLock.lock.lock()
            val ok = try {
                runCatching {
                    if (!isSignedIn(app)) false
                    else {
                        val api = DriveApi(app) { token(app, it) }
                        if (api.token() == null) false
                        else {
                            val fid = api.ensureFolder(folder) ?: return@runCatching false
                            val rf = api.listFiles(fid)?.get(name) ?: return@runCatching false
                            val r = api.deleteFile(rf.id)
                            if (r) {
                                SyncState.clearAgreed(app, SyncState.BACKEND_CLOUD, folder, name)
                                SyncMeta.clearDevice(app, SyncMeta.PROVIDER_CLOUD, folder, name)
                                SyncState.removeConflict(app, SyncState.BACKEND_CLOUD, folder, name)
                            }
                            r
                        }
                    }
                }.getOrDefault(false)
            } finally { SyncLock.lock.unlock() }
            Handler(Looper.getMainLooper()).post { onDone(ok) }
        }
    }

    /**
     * 端末の整理（項目31）：[device] が上げたと記録されているファイルについて、
     * いまの版以外の版（その端末が関わった版の履歴）を消す。いまの版そのもの
     * （＝現在の共有セーブ）は消さない。戻り値は消した版の数（失敗は -1）。
     * ドライブの版には端末の記録が付かないので、根拠は「いまの版の端末が
     * その端末であるファイル」の版一覧である（SyncMeta の控えと同じ出所）。
     */
    fun deleteDeviceHistory(context: Context, device: String, onDone: (Int) -> Unit) {
        val app = context.applicationContext
        executor.execute {
            SyncLock.lock.lock()
            val count = try {
                runCatching {
                    if (!isSignedIn(app)) -1
                    else {
                        val api = DriveApi(app) { token(app, it) }
                        if (api.token() == null) -1
                        else {
                            var deleted = 0
                            for (folder in SyncState.FOLDERS) {
                                val fid = api.findFolder(folder) ?: continue
                                val files = api.listFiles(fid) ?: continue
                                for ((_, rf) in files) {
                                    if (rf.device != device) continue
                                    val revs = api.listRevisions(rf.id) ?: continue
                                    // 先頭（新しい順の最初）はいまの版：残す
                                    for (rev in revs.drop(1)) {
                                        if (api.deleteRevision(rf.id, rev.id)) deleted++
                                    }
                                }
                            }
                            SyncMeta.clearDeviceRecords(app, SyncMeta.PROVIDER_CLOUD, device)
                            deleted
                        }
                    }
                }.getOrDefault(-1)
            } finally { SyncLock.lock.unlock() }
            Handler(Looper.getMainLooper()).post { onDone(count) }
        }
    }

    /**
     * ゲームごとの手動の上げ下げ（項目32）。[upload] なら端末→同期先、
     * でなければ同期先→端末。そのゲームのファイル（セーブ・設定・ステート）だけが対象で、
     * 分類の切替（項目4）が切の分類は触らない。受けるとき、未解決の競合がある
     * ファイルは上書きしない（競合の選択が優先）。戻り値は移した件数（失敗は -1、
     * 対象が無ければ 0）。同期から外されたゲームは呼び出し側で止めること。
     */
    fun syncGameNow(context: Context, store: RomStore, romName: String, upload: Boolean, onDone: (Int) -> Unit) {
        val app = context.applicationContext
        executor.execute {
            SyncLock.lock.lock()
            val count = try {
                runCatching { syncGameInternal(app, store, romName, upload) }.getOrDefault(-1)
            } finally { SyncLock.lock.unlock() }
            Handler(Looper.getMainLooper()).post { onDone(count) }
        }
    }

    private fun syncGameInternal(context: Context, store: RomStore, romName: String, upload: Boolean): Int {
        if (!isSignedIn(context)) return -1
        val api = DriveApi(context) { token(context, it) }
        if (api.token() == null) return -1
        val ex = SyncState.Exclusion(store.saveKey(romName), GameConfig.gamePrefsName(store, romName))
        var count = 0
        var failed = false
        // 順番は同期本体と同じ（項目28）：セーブ → 設定 → ステート
        for (folder in listOf(SyncState.FOLDER_SAVES, SyncState.FOLDER_SETTINGS, SyncState.FOLDER_STATES)) {
            if (!syncCategory(context, folder)) continue
            val folderId = api.ensureFolder(folder)
            if (folderId == null) { failed = true; continue }
            val remote = api.listFiles(folderId)
            if (remote == null) { failed = true; continue }
            val dir = localDir(context, folder)
            if (!dir.exists()) dir.mkdirs()
            if (upload) {
                val locals = (dir.listFiles() ?: emptyArray()).filter {
                    it.isFile && syncable(it.name) && SyncState.belongsToGame(folder, it.name, ex)
                }
                for (lf in locals) {
                    val r = uploadOne(context, api, folderId, remote[lf.name]?.id, folder, lf)
                    if (r) {
                        count++
                        SyncState.setAgreed(context, SyncState.BACKEND_CLOUD, folder, lf.name, lf.lastModified())
                        noteDevice(context, folder, lf.name, deviceName(context))
                    } else failed = true
                }
            } else {
                for ((name, rf) in remote) {
                    if (!syncable(name) || !SyncState.belongsToGame(folder, name, ex)) continue
                    // 競合の控えがあるファイルは手動でも上書きしない（項目1の選択が優先）
                    if (SyncState.hasConflict(context, SyncState.BACKEND_CLOUD, folder, name)) continue
                    // 上書き保護（項目22）が付いたファイルは、手動の下げでも上書きしない
                    if (SyncExtra.isProtectedFile(context, folder, name)) continue
                    val r = download(context, api, folder, rf, File(dir, name))
                    if (r) {
                        count++
                        SyncState.setAgreed(context, SyncState.BACKEND_CLOUD, folder, name, rf.modified)
                        noteDevice(context, folder, name, rf.device)
                    } else failed = true
                }
            }
        }
        return if (failed && count == 0) -1 else count
    }

    // ---- セーブの共有（項目40） ----

    /** 共有のコピーを置く、ドライブの見えるフォルダの名前 */
    const val SHARE_FOLDER_NAME = "mGBA shared saves"

    /** 共有の操作の結果。NEED_CONSENT は drive.file の許可が足りないとき（サインインし直しが必要） */
    enum class ShareOutcome { DONE, NEED_CONSENT, FAILED }

    /** あるセーブの共有の状態（リンクと、リンクが生きているかどうか） */
    data class ShareStatus(val link: String?, val shared: Boolean)

    /**
     * 共有まわりの入口の共通の門番。サインインしていて、アカウント切り替え
     * 待ち（項目47）でなく、共有用のトークンが取れたときだけ API を返す。
     * 切り替え待ちの間は、同期の記録と同じくクラウドへは書かない。
     */
    private fun shareApi(context: Context): DriveApi? {
        if (!isSignedIn(context)) return null
        if (CloudAccounts.pendingFrom(context) != null) return null
        val api = DriveApi(context) { shareToken(context) }
        return if (api.token() != null) api else null
    }

    /** [shareApi] が null を返した理由を、画面側の結果へ変える */
    private fun shareTokenOutcome(context: Context): ShareOutcome = when {
        !isSignedIn(context) -> ShareOutcome.FAILED
        CloudAccounts.pendingFrom(context) != null -> ShareOutcome.FAILED
        shareConsentNeeded -> { shareConsentNeeded = false; ShareOutcome.NEED_CONSENT }
        else -> ShareOutcome.FAILED
    }

    /** セーブの共有の状態を裏で調べて返す（コピーが無ければ「共有していない」） */
    fun shareStatus(context: Context, saveName: String, onDone: (ShareOutcome, ShareStatus?) -> Unit) {
        val app = context.applicationContext
        executor.execute {
            var outcome = ShareOutcome.FAILED
            var status: ShareStatus? = null
            val api = shareApi(app)
            if (api == null) outcome = shareTokenOutcome(app)
            else runCatching {
                val fid = api.findVisibleFolder(SHARE_FOLDER_NAME)
                val copy = fid?.let { api.listFiles(it, "drive") }?.get(saveName)
                if (copy == null) {
                    outcome = ShareOutcome.DONE
                    status = ShareStatus(null, false)
                } else {
                    val info = api.shareInfo(copy.id)
                    if (info != null) {
                        outcome = ShareOutcome.DONE
                        status = ShareStatus(info.link, info.shared)
                    }
                }
            }
            val o = outcome
            val s = status
            Handler(Looper.getMainLooper()).post { onDone(o, s) }
        }
    }

    /**
     * セーブを共有する：見えるフォルダ「mGBA shared saves」へコピーを置き
     * （既にあれば中身だけ差し替えるので、再共有でコピーは最新になる）、
     * 誰でも読める権限を付けてリンクを返す。元のセーブには一切触らない。
     * 以後の同期で元のセーブが変わっても、コピーは変わらない
     * （変えるのは、もう一度共有したときだけ）。
     */
    fun shareSave(context: Context, saveFile: File, onDone: (ShareOutcome, String?) -> Unit) {
        val app = context.applicationContext
        executor.execute {
            SyncLock.lock.lock()
            var outcome = ShareOutcome.FAILED
            var link: String? = null
            try {
                val api = shareApi(app)
                if (api == null) outcome = shareTokenOutcome(app)
                else runCatching {
                    val fid = api.ensureVisibleFolder(SHARE_FOLDER_NAME)
                    if (fid != null) {
                        val existing = api.listFiles(fid, "drive")?.get(saveFile.name)
                        val id = api.uploadCopy(fid, existing?.id, saveFile)
                        if (id != null) {
                            var info = api.shareInfo(id)
                            if (info != null && !info.shared && api.createAnyoneReader(id)) {
                                info = api.shareInfo(id)
                            }
                            val l = info?.link
                            if (info?.shared == true && !l.isNullOrEmpty()) {
                                outcome = ShareOutcome.DONE
                                link = l
                            }
                        }
                    }
                }
            } finally {
                SyncLock.lock.unlock()
            }
            val o = outcome
            val l = link
            Handler(Looper.getMainLooper()).post { onDone(o, l) }
        }
    }

    /**
     * 共有をやめる：「誰でも」の権限を外してリンクを使えなくする。
     * コピー自体は共有フォルダに残る（再共有はすぐできる）。元のセーブには触らない。
     * 共有フォルダもコピーも無ければ、やめるものが無いので成功として返す。
     */
    fun revokeShare(context: Context, saveName: String, onDone: (ShareOutcome) -> Unit) {
        val app = context.applicationContext
        executor.execute {
            SyncLock.lock.lock()
            var outcome = ShareOutcome.FAILED
            try {
                val api = shareApi(app)
                if (api == null) outcome = shareTokenOutcome(app)
                else runCatching {
                    val fid = api.findVisibleFolder(SHARE_FOLDER_NAME)
                    val copy = fid?.let { api.listFiles(it, "drive") }?.get(saveName)
                    outcome = when {
                        copy == null -> ShareOutcome.DONE
                        api.removeAnyonePermissions(copy.id) -> ShareOutcome.DONE
                        else -> ShareOutcome.FAILED
                    }
                }
            } finally {
                SyncLock.lock.unlock()
            }
            val o = outcome
            Handler(Looper.getMainLooper()).post { onDone(o) }
        }
    }

    // ---- トークン ----

    /**
     * 同期用のトークン。AuthorizationClient に、許可済みの分を黙って取りに行く（Duo の refreshToken と同じ）。
     * トークンは端末に貯めないので、401 の取り直しも「もう一度取る」だけになる。
     * @param invalidate 前のトークン（401 のとき渡る。捨てる対象は無いので使わない）
     */
    private fun token(context: Context, invalidate: String?): String? {
        val builder = AuthorizationRequest.builder()
            .setRequestedScopes(listOf(Scope(CloudConfig.SCOPE_APPDATA), Scope(CloudConfig.SCOPE_FILE)))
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

    /**
     * 共有（項目40）用のトークン。同期用と違い、drive.file の許可も付いている
     * ときだけ返す。許可の画面が要る・drive.file が付いていないときは null を
     * 返し、[shareConsentNeeded] に印を残す（画面側が、サインインし直して
     * 許可を足すよう案内する）。印は呼び出し側が読んだら消える一時もの。
     */
    @Volatile private var shareConsentNeeded = false

    private fun shareToken(context: Context): String? {
        val builder = AuthorizationRequest.builder()
            .setRequestedScopes(listOf(Scope(CloudConfig.SCOPE_APPDATA), Scope(CloudConfig.SCOPE_FILE)))
            .setOptOutIncludingGrantedScopes(true)
        // 同期用と同じく、接続中のアカウントに紐付ける
        accountEmail(context)?.takeIf { '@' in it }?.let { builder.setAccount(Account(it, "com.google")) }
        return try {
            val result = Tasks.await(
                Identity.getAuthorizationClient(context.applicationContext).authorize(builder.build()),
                30, java.util.concurrent.TimeUnit.SECONDS
            )
            when {
                result.hasResolution() -> { shareConsentNeeded = true; authResolutionPending = true; null }
                CloudConfig.SCOPE_APPDATA !in result.grantedScopes.orEmpty() ||
                    CloudConfig.SCOPE_FILE !in result.grantedScopes.orEmpty() -> { shareConsentNeeded = true; null }
                else -> {
                    shareConsentNeeded = false
                    result.accessToken?.trim()?.takeIf { it.isNotEmpty() }
                }
            }
        } catch (e: Exception) {
            Log.e("mGBA", "共有用のトークンを取れませんでした: ${e.message}", e)
            null
        }
    }

    // ---- ドライブ REST（素の HTTPS） ----

    private class DriveApi(private val context: Context, private val tokenProvider: (String?) -> String?) {
        private var current: String? = null

        /** 最後に受けた応答の Date ヘッダ（同期先の時計。項目34のずれ検出用。無ければ 0） */
        var serverDateMs: Long = 0L
            private set

        /** 続きから転送するための控え（項目29。セッションの置き場所と、受けかけの素性） */
        private val resumePrefs get() = context.getSharedPreferences("cloud_resume", Context.MODE_PRIVATE)

        private fun noteServerDate(conn: HttpURLConnection) {
            val d = runCatching { conn.date }.getOrDefault(0L)
            if (d > 0L) serverDateMs = d
        }

        fun token(): String? {
            if (current == null) current = tokenProvider(null)
            return current
        }

        /**
         * ドライブ全体の空き（項目38）：about の storageQuota の上限 − 使用量。
         * 上限が無い契約（無制限など）・取得に失敗したときは null（確認を省く）。
         */
        fun freeSpaceBytes(): Long? = runCatching {
            val (code, body) = request("GET",
                "https://www.googleapis.com/drive/v3/about?fields=storageQuota", null, null) ?: return null
            if (code !in 200..299) return null
            val quota = JSONObject(body.toString(Charsets.UTF_8)).optJSONObject("storageQuota") ?: return null
            if (!quota.has("limit")) return null
            val limit = quota.optLong("limit", -1L)
            if (limit < 0L) null else (limit - quota.optLong("usage", 0L)).coerceAtLeast(0L)
        }.getOrNull()

        private fun refresh(): String? {
            val old = current
            current = tokenProvider(old)
            return current
        }

        /** [device] はアップロードした端末名（appProperties 由来。競合の表示用。無ければ null） */
        data class Remote(val id: String, val modified: Long, val size: Long, val device: String? = null, val md5: String? = null)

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

        /** フォルダの中のファイル一覧（名前 → 情報）。[spaces] は通常 "appDataFolder"、見えるフォルダは "drive" */
        fun listFiles(folderId: String, spaces: String = "appDataFolder"): Map<String, Remote>? {
            val q = "'$folderId' in parents and mimeType != 'application/vnd.google-apps.folder' and trashed = false"
            val arr = listQuery(q, spaces) ?: return null
            val out = LinkedHashMap<String, Remote>()
            for (i in 0 until arr.length()) {
                val o = arr.getJSONObject(i)
                val name = o.optString("name")
                if (name.isEmpty()) continue
                val device = o.optJSONObject("appProperties")?.optString("device")?.takeIf { it.isNotEmpty() }
                val md5 = o.optString("md5Checksum").takeIf { it.isNotEmpty() }
                out[name] = Remote(o.optString("id"), parseTime(o.optString("modifiedTime")), o.optLong("size", -1L), device, md5)
            }
            return out
        }

        private fun listQuery(q: String, spaces: String = "appDataFolder"): JSONArray? {
            val all = JSONArray()
            var page: String? = null
            while (true) {
                var url = "https://www.googleapis.com/drive/v3/files?spaces=$spaces&fields=nextPageToken,files(id,name,modifiedTime,size,md5Checksum,appProperties)&pageSize=1000&q=" +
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
         *  ファイルの中身は少しずつ流して送る（ステートは大きくなることがあるので、全体をメモリへ載せない）。
         *  転送後の照合（項目15）：送ったあと、ドライブ側の長さと MD5 を手元と照らす。
         *  合わなければ 1 回だけ送り直し、結果を同期の記録へ残す。照合の材料
         *  （ファイル情報）が取れないときは、送れたことを優先して成功とする。 */
        fun upload(folderId: String, existingId: String?, file: File, folder: String = ""): Boolean {
            // 大きなファイルは、途中で切れても続きから送れる方式（項目29）で送る。
            // セッション自体が作れなかったときだけ、従来の一括の送り方へ落ちる
            if (file.length() >= RESUME_MIN_BYTES) {
                val r = uploadResumable(folderId, existingId, file, fresh = false)
                if (r != null) {
                    if (!r.first) return false
                    when (verifyUploaded(r.second ?: existingId, file)) {
                        false -> {
                            // 照合で合わなかった：新しいセッションで丸ごと送り直す（項目15と同じ、1回だけ）
                            val r2 = uploadResumable(folderId, r.second ?: existingId, file, fresh = true)
                            if (r2 == null || !r2.first) return false
                            val ok2 = verifyUploaded(r2.second ?: existingId, file) != false
                            SyncLog.record(context, SyncState.BACKEND_CLOUD, SyncLog.KIND_VERIFY, folder, file.name, ok2, if (ok2) "resent" else "mismatch")
                            return ok2
                        }
                        else -> return true
                    }
                }
            }
            var targetId = existingId
            var attempt = 0
            while (true) {
                attempt++
                val meta = JSONObject().put("name", file.name).put("modifiedTime", formatTime(file.lastModified()))
                // アップロードした端末名を控える（競合のときに「どちらの端末の版か」を出すため）
                deviceName(context)?.let { meta.put("appProperties", JSONObject().put("device", it)) }
                if (targetId == null) meta.put("parents", JSONArray().put(folderId))
                val boundary = "mgba" + System.nanoTime().toString(16)
                val head = ("--$boundary\r\nContent-Type: application/json; charset=UTF-8\r\n\r\n" + meta.toString() +
                    "\r\n--$boundary\r\nContent-Type: application/octet-stream\r\n\r\n").toByteArray(Charsets.UTF_8)
                val tail = "\r\n--$boundary--\r\n".toByteArray(Charsets.UTF_8)
                val url = if (targetId == null) "https://www.googleapis.com/upload/drive/v3/files?uploadType=multipart"
                    else "https://www.googleapis.com/upload/drive/v3/files/$targetId?uploadType=multipart"
                val (code, body) = requestStreaming(if (targetId == null) "POST" else "PATCH", url, head, file, tail, "multipart/related; boundary=$boundary") ?: return false
                if (code !in 200..299) return false
                if (targetId == null) {
                    targetId = runCatching { JSONObject(body.toString(Charsets.UTF_8)).optString("id") }
                        .getOrNull()?.takeIf { it.isNotEmpty() }
                }
                when (verifyUploaded(targetId, file)) {
                    true -> {
                        if (attempt > 1) SyncLog.record(context, SyncState.BACKEND_CLOUD, SyncLog.KIND_VERIFY, folder, file.name, true, "resent")
                        return true
                    }
                    null -> return true // 照合の材料が取れない：送れたことを優先する
                    false -> {
                        if (attempt >= 2 || targetId == null) {
                            SyncLog.record(context, SyncState.BACKEND_CLOUD, SyncLog.KIND_VERIFY, folder, file.name, false, "mismatch")
                            return false
                        }
                        // 合わないので、同じファイル ID へもう 1 回だけ送り直す
                    }
                }
            }
        }

        // ---- 続きから送れるアップロード（項目29：ドライブの resumable upload） ----

        /** この大きさ以上のファイルは再開できる方式で送る */
        private val RESUME_MIN_BYTES = 256L * 1024L
        /** 1 回に送る塊（256 KiB の倍数である必要がある） */
        private val RESUME_CHUNK_BYTES = 1024L * 1024L

        private data class RawResult(val code: Int, val location: String?, val range: String?, val body: ByteArray)

        /**
         * 再開できる方式で送る。戻り値：null＝セッションが作れず（呼び出し側が従来の
         * 送り方へ落ちる）、Pair(true, ファイルID)＝送り切り、Pair(false, null)＝
         * 途中で失敗（セッションは控えに残り、次回は続きから送る）。
         * [fresh] のときは前のセッションを捨てて最初から送る。
         */
        private fun uploadResumable(folderId: String, existingId: String?, file: File, fresh: Boolean): Pair<Boolean, String?>? {
            val total = file.length()
            val key = "up|" + file.name + "|" + total + "|" + file.lastModified()
            var session: String? = if (fresh) null else resumePrefs.getString(key, null)
            var offset = 0L
            if (session != null) {
                when (val st = resumableStatus(session, total)) {
                    -1L -> { resumePrefs.edit().remove(key).apply(); return true to existingId } // 既に届いていた
                    -2L -> { resumePrefs.edit().remove(key).apply(); session = null } // 失効：作り直す
                    -3L -> return false to null // 通信の失敗：セッションは残して次回へ
                    else -> offset = st
                }
            }
            if (session == null) {
                session = resumableStart(folderId, existingId, file) ?: return null
                resumePrefs.edit().putString(key, session).apply()
                offset = 0L
            }
            while (offset < total) {
                val chunk = minOf(RESUME_CHUNK_BYTES, total - offset)
                val r = rawPutChunk(session, file, offset, chunk, total) ?: return false to null
                when (r.code) {
                    308 -> offset = parseRangeEnd(r.range)?.plus(1L) ?: (offset + chunk)
                    200, 201 -> {
                        resumePrefs.edit().remove(key).apply()
                        val id = runCatching { JSONObject(r.body.toString(Charsets.UTF_8)).optString("id") }
                            .getOrNull()?.takeIf { it.isNotEmpty() } ?: existingId
                        return true to id
                    }
                    else -> return false to null
                }
            }
            // 全部送ったのに完了が返らなかった：状態を聞いて確かめる
            return when (resumableStatus(session, total)) {
                -1L -> { resumePrefs.edit().remove(key).apply(); true to existingId }
                else -> false to null
            }
        }

        /** セッションの状態を聞く。戻り値：続きの開始位置、-1＝完了、-2＝失効、-3＝通信の失敗 */
        private fun resumableStatus(session: String, total: Long): Long {
            val r = resumableCall("PUT", session, null, mapOf("Content-Range" to "bytes */$total")) ?: return -3L
            return when (r.code) {
                200, 201 -> -1L
                308 -> parseRangeEnd(r.range)?.plus(1L) ?: 0L
                404 -> -2L
                else -> -3L
            }
        }

        /** セッションを作る。作れたらその置き場所（URL）、駄目なら null */
        private fun resumableStart(folderId: String, existingId: String?, file: File): String? {
            val meta = JSONObject().put("name", file.name).put("modifiedTime", formatTime(file.lastModified()))
            deviceName(context)?.let { meta.put("appProperties", JSONObject().put("device", it)) }
            if (existingId == null) meta.put("parents", JSONArray().put(folderId))
            val url = if (existingId == null) "https://www.googleapis.com/upload/drive/v3/files?uploadType=resumable"
                else "https://www.googleapis.com/upload/drive/v3/files/$existingId?uploadType=resumable"
            val headers = mapOf(
                "X-Upload-Content-Type" to "application/octet-stream",
                "X-Upload-Content-Length" to file.length().toString()
            )
            var retried = false
            while (true) {
                val t = token() ?: return null
                val r = resumableCall(if (existingId == null) "POST" else "PATCH", url,
                    meta.toString().toByteArray(Charsets.UTF_8), headers, t) ?: return null
                if (r.code == 401 && !retried) { retried = true; refresh() ?: return null; continue }
                if (r.code !in 200..299) return null
                return r.location?.takeIf { it.isNotEmpty() }
            }
        }

        /** セッションへの要求（JSON の体あり／なし）。セッションの URL 自体が許可を兼ねるので、開始以外はトークンを付けない */
        private fun resumableCall(method: String, url: String, body: ByteArray?, headers: Map<String, String>, token: String? = null): RawResult? = try {
            val conn = URL(url).openConnection() as HttpURLConnection
            conn.requestMethod = method
            conn.connectTimeout = 15000
            conn.readTimeout = 60000
            conn.instanceFollowRedirects = false
            if (token != null) conn.setRequestProperty("Authorization", "Bearer $token")
            for ((k, v) in headers) conn.setRequestProperty(k, v)
            if (body != null) {
                conn.doOutput = true
                conn.setRequestProperty("Content-Type", "application/json; charset=UTF-8")
                conn.outputStream.use { it.write(body) }
            } else if (method == "PUT" || method == "POST") {
                conn.doOutput = true
                conn.setFixedLengthStreamingMode(0)
            }
            val code = conn.responseCode
            noteServerDate(conn)
            val location = conn.getHeaderField("Location")
            val range = conn.getHeaderField("Range")
            val data = (if (code in 200..299) conn.inputStream else conn.errorStream)?.use { it.readBytes() } ?: ByteArray(0)
            conn.disconnect()
            RawResult(code, location, range, data)
        } catch (e: Exception) {
            null
        }

        /** ファイルの [offset] から [length] バイトを、セッションへ 1 塊送る */
        private fun rawPutChunk(session: String, file: File, offset: Long, length: Long, total: Long): RawResult? = try {
            val conn = URL(session).openConnection() as HttpURLConnection
            conn.requestMethod = "PUT"
            conn.connectTimeout = 15000
            conn.readTimeout = 120000
            conn.instanceFollowRedirects = false
            conn.doOutput = true
            conn.setRequestProperty("Content-Type", "application/octet-stream")
            conn.setRequestProperty("Content-Range", "bytes $offset-${offset + length - 1}/$total")
            conn.setFixedLengthStreamingMode(length)
            java.io.RandomAccessFile(file, "r").use { raf ->
                raf.seek(offset)
                conn.outputStream.use { out ->
                    val buf = ByteArray(64 * 1024)
                    var left = length
                    while (left > 0) {
                        val n = raf.read(buf, 0, minOf(buf.size.toLong(), left).toInt())
                        if (n < 0) break
                        out.write(buf, 0, n)
                        left -= n
                    }
                }
            }
            val code = conn.responseCode
            noteServerDate(conn)
            val range = conn.getHeaderField("Range")
            val data = (if (code in 200..299) conn.inputStream else conn.errorStream)?.use { it.readBytes() } ?: ByteArray(0)
            conn.disconnect()
            RawResult(code, null, range, data)
        } catch (e: Exception) {
            null
        }

        /** Range ヘッダ（"bytes=0-123"）の末尾。取れなければ null */
        private fun parseRangeEnd(range: String?): Long? {
            if (range.isNullOrEmpty()) return null
            val dash = range.lastIndexOf('-')
            if (dash < 0) return null
            return range.substring(dash + 1).trim().toLongOrNull()
        }

        /** 上げた直後のファイル情報（長さ・MD5）と手元を照らす。一致=true、不一致=false、材料が取れない=null */
        private fun verifyUploaded(id: String?, file: File): Boolean? {
            if (id == null) return null
            val fields = URLEncoder.encode("size,md5Checksum", "UTF-8")
            val (code, body) = request("GET", "https://www.googleapis.com/drive/v3/files/$id?fields=$fields", null, null) ?: return null
            if (code !in 200..299) return null
            val o = runCatching { JSONObject(body.toString(Charsets.UTF_8)) }.getOrNull() ?: return null
            val size = o.optLong("size", -1L)
            if (size >= 0 && size != file.length()) return false
            val remoteMd5 = o.optString("md5Checksum").takeIf { it.isNotEmpty() } ?: return true // ハッシュの無い種類は長さで見る
            val localMd5 = md5Hex(file) ?: return null
            return localMd5.equals(remoteMd5, ignoreCase = true)
        }

        /** フォルダを探すだけ（作らない。使用量の表示用。項目14） */
        fun findFolder(name: String): String? {
            val q = "name = '${esc(name)}' and 'appDataFolder' in parents and mimeType = 'application/vnd.google-apps.folder' and trashed = false"
            val found = listQuery(q)
            if (found != null && found.length() > 0) return found.getJSONObject(0).optString("id").ifEmpty { null }
            return null
        }

        fun download(id: String, out: File): Boolean {
            val (code, body) = request("GET", "https://www.googleapis.com/drive/v3/files/$id?alt=media", null, null) ?: return false
            if (code !in 200..299) return false
            return runCatching { out.writeBytes(body); true }.getOrDefault(false)
        }

        /**
         * 続きから受けられるダウンロード（項目29）。[out] に受けかけが残っていて、
         * 受け先の版の素性（長さと更新時刻）が前回と一致するときだけ、Range で
         * 続きから受ける。版が変わっていたら最初から受け直す。途中で切れたら
         * 受けかけは [out] に残り、次回に持ち越す（呼び出し側で消さないこと）。
         * 中身は少しずつ流して書く（全体をメモリへ載せない）。
         */
        fun download(id: String, out: File, expectedSize: Long, expectedModified: Long): Boolean {
            val key = "dl|" + out.absolutePath
            val want = "$expectedSize|$expectedModified"
            var from = 0L
            if (expectedSize > 0L && out.exists() && resumePrefs.getString(key, null) == want) {
                val len = out.length()
                if (len in 1 until expectedSize) from = len
                else if (len == expectedSize) return true // 受け切り済み
            }
            if (from == 0L) resumePrefs.edit().putString(key, want).apply()
            var retried = false
            while (true) {
                val t = token() ?: return false
                val r = rawDownload(id, out, from, t)
                if (r == null) return false // 受けかけは残す
                if (r == 401 && !retried) { retried = true; refresh() ?: return false; continue }
                // 200 は（Range を付けていても）全体を書き直した、という意味なので受け切り
                if (r == 206 || r == 200) break
                return false
            }
            val complete = expectedSize < 0L || out.length() == expectedSize
            if (complete) resumePrefs.edit().remove(key).apply()
            return complete
        }

        /** [download] の実体。Range の開始位置から流して書く。応答コードを返す（例外は null） */
        private fun rawDownload(id: String, out: File, from: Long, token: String): Int? = try {
            val conn = URL("https://www.googleapis.com/drive/v3/files/$id?alt=media").openConnection() as HttpURLConnection
            conn.connectTimeout = 15000
            conn.readTimeout = 60000
            conn.setRequestProperty("Authorization", "Bearer $token")
            if (from > 0L) conn.setRequestProperty("Range", "bytes=$from-")
            val code = conn.responseCode
            noteServerDate(conn)
            if (code == 200 || code == 206) {
                val append = code == 206 && from > 0L
                java.io.FileOutputStream(out, append).use { fos ->
                    conn.inputStream.use { input ->
                        val buf = ByteArray(64 * 1024)
                        while (true) {
                            val n = input.read(buf)
                            if (n < 0) break
                            fos.write(buf, 0, n)
                        }
                    }
                }
            }
            conn.disconnect()
            code
        } catch (e: Exception) {
            null
        }

        /** ファイルを消す（削除の伝播・項目12） */
        fun deleteFile(id: String): Boolean {
            val (code, _) = request("DELETE", "https://www.googleapis.com/drive/v3/files/$id", null, null) ?: return false
            return code in 200..299
        }

        /** ファイルの名前だけを付け替える（項目43。メタデータの PATCH） */
        fun renameFile(id: String, newName: String): Boolean {
            val body = JSONObject().put("name", newName).toString().toByteArray(Charsets.UTF_8)
            val (code, _) = request("PATCH", "https://www.googleapis.com/drive/v3/files/$id", body, "application/json") ?: return false
            return code in 200..299
        }

        // ---- 共有（項目40。アプリデータフォルダの外、見えるフォルダで行う） ----

        /** ドライブのルート直下の見えるフォルダを探す（作らない。無ければ null） */
        fun findVisibleFolder(name: String): String? {
            val q = "name = '${esc(name)}' and 'root' in parents and mimeType = 'application/vnd.google-apps.folder' and trashed = false"
            val found = listQuery(q, "drive")
            if (found != null && found.length() > 0) return found.getJSONObject(0).optString("id").ifEmpty { null }
            return null
        }

        /** ドライブのルート直下の見えるフォルダを探す（無ければ作る） */
        fun ensureVisibleFolder(name: String): String? {
            findVisibleFolder(name)?.let { return it }
            val meta = JSONObject()
                .put("name", name)
                .put("mimeType", "application/vnd.google-apps.folder")
                .put("parents", JSONArray().put("root"))
            val (code, body) = request("POST", "https://www.googleapis.com/drive/v3/files", meta.toString().toByteArray(Charsets.UTF_8), "application/json; charset=UTF-8") ?: return null
            if (code !in 200..299) return null
            return runCatching { JSONObject(body.toString(Charsets.UTF_8)).optString("id").ifEmpty { null } }.getOrNull()
        }

        /**
         * 共有用のコピーを上げる（新規は [folderId] の下、更新は [existingId] の中身差し替え）。
         * アプリデータ用と違い、端末名（appProperties）も更新時刻の寄せも付けない
         * （アプリデータの外では付けられない・要らない）。返り値はファイル ID。
         */
        fun uploadCopy(folderId: String, existingId: String?, file: File): String? {
            val meta = JSONObject().put("name", file.name)
            if (existingId == null) meta.put("parents", JSONArray().put(folderId))
            val boundary = "mgba" + System.nanoTime().toString(16)
            val head = ("--$boundary\r\nContent-Type: application/json; charset=UTF-8\r\n\r\n" + meta.toString() +
                "\r\n--$boundary\r\nContent-Type: application/octet-stream\r\n\r\n").toByteArray(Charsets.UTF_8)
            val tail = "\r\n--$boundary--\r\n".toByteArray(Charsets.UTF_8)
            val url = if (existingId == null) "https://www.googleapis.com/upload/drive/v3/files?uploadType=multipart"
                else "https://www.googleapis.com/upload/drive/v3/files/$existingId?uploadType=multipart"
            val (code, body) = requestStreaming(if (existingId == null) "POST" else "PATCH", url, head, file, tail, "multipart/related; boundary=$boundary") ?: return null
            if (code !in 200..299) return null
            if (existingId != null) return existingId
            return runCatching { JSONObject(body.toString(Charsets.UTF_8)).optString("id") }.getOrNull()?.takeIf { it.isNotEmpty() }
        }

        /** ファイルの共有の状態（開くためのリンクと、「誰でも読める」権限の有無）。取れなければ null */
        data class ShareInfo(val link: String?, val shared: Boolean)

        fun shareInfo(id: String): ShareInfo? {
            val fields = URLEncoder.encode("webViewLink,permissions(id,type,role)", "UTF-8")
            val (code, body) = request("GET", "https://www.googleapis.com/drive/v3/files/$id?fields=$fields", null, null) ?: return null
            if (code !in 200..299) return null
            val json = runCatching { JSONObject(body.toString(Charsets.UTF_8)) }.getOrNull() ?: return null
            var shared = false
            val perms = json.optJSONArray("permissions")
            if (perms != null) {
                for (i in 0 until perms.length()) {
                    val p = perms.getJSONObject(i)
                    if (p.optString("type") == "anyone" && p.optString("role") == "reader") shared = true
                }
            }
            return ShareInfo(json.optString("webViewLink").ifEmpty { null }, shared)
        }

        /** 「リンクを知っている全員が読める」権限を付ける */
        fun createAnyoneReader(id: String): Boolean {
            val body = JSONObject().put("type", "anyone").put("role", "reader").toString().toByteArray(Charsets.UTF_8)
            val (code, _) = request("POST", "https://www.googleapis.com/drive/v3/files/$id/permissions", body, "application/json; charset=UTF-8") ?: return false
            return code in 200..299
        }

        /** 「誰でも」の権限を全て外す（コピー自体は残す）。外すものが無くても成功 */
        fun removeAnyonePermissions(id: String): Boolean {
            val fields = URLEncoder.encode("permissions(id,type,role)", "UTF-8")
            val (code, body) = request("GET", "https://www.googleapis.com/drive/v3/files/$id?fields=$fields", null, null) ?: return false
            if (code !in 200..299) return false
            val perms = runCatching { JSONObject(body.toString(Charsets.UTF_8)).optJSONArray("permissions") }.getOrNull() ?: return true
            var ok = true
            for (i in 0 until perms.length()) {
                val p = perms.getJSONObject(i)
                if (p.optString("type") != "anyone") continue
                val pid = p.optString("id")
                if (pid.isEmpty()) continue
                val (dc, _) = request("DELETE", "https://www.googleapis.com/drive/v3/files/$id/permissions/$pid", null, null) ?: return false
                if (dc !in 200..299) ok = false
            }
            return ok
        }

        /** 版の控え 1 件分（項目5：ドライブのリビジョン） */
        data class Revision(val id: String, val modified: Long, val size: Long)

        /** ファイルの版の一覧（新しい順）。ドライブはアップロードのたびに版を残すので、それをそのまま使う */
        fun listRevisions(fileId: String): List<Revision>? {
            val url = "https://www.googleapis.com/drive/v3/files/$fileId/revisions?fields=" +
                URLEncoder.encode("revisions(id,modifiedTime,size)", "UTF-8") + "&pageSize=200"
            val (code, body) = request("GET", url, null, null) ?: return null
            if (code !in 200..299) return null
            val arr = runCatching { JSONObject(body.toString(Charsets.UTF_8)).optJSONArray("revisions") }.getOrNull() ?: return null
            val out = ArrayList<Revision>()
            for (i in 0 until arr.length()) {
                val o = arr.getJSONObject(i)
                val id = o.optString("id")
                if (id.isEmpty()) continue
                out += Revision(id, parseTime(o.optString("modifiedTime")), o.optLong("size", -1L))
            }
            return out.sortedByDescending { it.modified }
        }

        /** 指定した版の中身を受ける */
        fun downloadRevision(fileId: String, revisionId: String, out: File): Boolean {
            val (code, body) = request("GET", "https://www.googleapis.com/drive/v3/files/$fileId/revisions/$revisionId?alt=media", null, null) ?: return false
            if (code !in 200..299) return false
            return runCatching { out.writeBytes(body); true }.getOrDefault(false)
        }

        /** 版を 1 件消す（項目31・項目33） */
        fun deleteRevision(fileId: String, revisionId: String): Boolean {
            val (code, _) = request("DELETE", "https://www.googleapis.com/drive/v3/files/$fileId/revisions/$revisionId", null, null) ?: return false
            return code in 200..299
        }

        /**
         * 版の整理（項目33）：新しい順に [keep] 件だけ残し、古い版を消す。
         * 先頭（いまの版）は常に対象外。消した件数を返す（材料が取れなければ 0）
         */
        fun pruneRevisions(fileId: String, keep: Int): Int {
            val revs = listRevisions(fileId) ?: return 0
            var deleted = 0
            for (rev in revs.drop(keep.coerceAtLeast(1))) {
                if (deleteRevision(fileId, rev.id)) deleted++
            }
            return deleted
        }

        /**
         * 接続テスト（項目27）：テスト用の小さなファイルを書いて、読み戻して、消す。
         * 戻り値は (失敗した段階, エラーの中身)。段階は SyncMeta.TestOutcome と同じ番号
         * （0＝全部成功、1＝接続、2＝書き込み、3＝読み戻し、4＝削除）。
         * エラーは HTTP のコードか、応答の抜粋（実際のエラーをそのまま出す）。
         */
        fun probe(): Pair<Int, String?> {
            if (token() == null) return 1 to "no access token (not signed in, or consent is needed)"
            val name = "mgba-sync-test.txt"
            val content = ("mgba sync test " + System.currentTimeMillis()).toByteArray(Charsets.UTF_8)
            // 書き込み：アプリデータフォルダの直下へ作る（同期の分類フォルダは汚さない）
            val meta = JSONObject().put("name", name).put("parents", JSONArray().put("appDataFolder"))
            val boundary = "mgba" + System.nanoTime().toString(16)
            val head = ("--$boundary\r\nContent-Type: application/json; charset=UTF-8\r\n\r\n" + meta.toString() +
                "\r\n--$boundary\r\nContent-Type: application/octet-stream\r\n\r\n").toByteArray(Charsets.UTF_8)
            val tail = "\r\n--$boundary--\r\n".toByteArray(Charsets.UTF_8)
            val tmp = File(context.cacheDir, name)
            val id: String
            try {
                tmp.writeBytes(content)
                val (code, body) = requestStreaming("POST", "https://www.googleapis.com/upload/drive/v3/files?uploadType=multipart",
                    head, tmp, tail, "multipart/related; boundary=$boundary")
                    ?: return 2 to "network error"
                if (code !in 200..299) return 2 to ("HTTP " + code + ": " + body.toString(Charsets.UTF_8).take(200))
                id = runCatching { JSONObject(body.toString(Charsets.UTF_8)).optString("id") }.getOrNull().orEmpty()
                if (id.isEmpty()) return 2 to "no file id in response"
            } finally {
                tmp.delete()
            }
            // 読み戻し
            val (dcode, dbody) = request("GET", "https://www.googleapis.com/drive/v3/files/$id?alt=media", null, null)
                ?: return 3 to "network error"
            if (dcode !in 200..299) return 3 to ("HTTP " + dcode + ": " + dbody.toString(Charsets.UTF_8).take(200))
            if (!dbody.contentEquals(content)) return 3 to "content mismatch"
            // 削除
            val (xcode, xbody) = request("DELETE", "https://www.googleapis.com/drive/v3/files/$id", null, null)
                ?: return 4 to "network error"
            if (xcode !in 200..299) return 4 to ("HTTP " + xcode + ": " + xbody.toString(Charsets.UTF_8).take(200))
            return 0 to null
        }

        /**
         * 速度の計測（項目：接続テストで速度も測る）：[probe] と同じ置き場所
         * （アプリデータフォルダの直下。同期の分類フォルダには入れない）へ
         * 1 MiB の決まった中身を上げて、下げて、両方の時間から速度（バイト/秒）を出す。
         * 計測用のファイルは成功・失敗どちらでも最後に消す。測れなければ null。
         */
        fun probeSpeed(): Long? {
            if (token() == null) return null
            val name = "mgba-sync-speed.bin"
            val size = 1024 * 1024
            val meta = JSONObject().put("name", name).put("parents", JSONArray().put("appDataFolder"))
            val boundary = "mgba" + System.nanoTime().toString(16)
            val head = ("--$boundary\r\nContent-Type: application/json; charset=UTF-8\r\n\r\n" + meta.toString() +
                "\r\n--$boundary\r\nContent-Type: application/octet-stream\r\n\r\n").toByteArray(Charsets.UTF_8)
            val tail = "\r\n--$boundary--\r\n".toByteArray(Charsets.UTF_8)
            val tmp = File(context.cacheDir, name)
            var id: String? = null
            try {
                val data = ByteArray(size) { (it * 31 % 251).toByte() }
                tmp.writeBytes(data)
                val upStart = System.nanoTime()
                val (code, body) = requestStreaming("POST", "https://www.googleapis.com/upload/drive/v3/files?uploadType=multipart",
                    head, tmp, tail, "multipart/related; boundary=$boundary") ?: return null
                val upNs = System.nanoTime() - upStart
                if (code !in 200..299) return null
                id = runCatching { JSONObject(body.toString(Charsets.UTF_8)).optString("id") }.getOrNull()?.takeIf { it.isNotEmpty() }
                    ?: return null
                val downStart = System.nanoTime()
                val (dcode, dbody) = request("GET", "https://www.googleapis.com/drive/v3/files/$id?alt=media", null, null)
                    ?: return null
                val downNs = System.nanoTime() - downStart
                if (dcode !in 200..299 || dbody.size != size) return null
                return SyncMeta.transferBps(size.toLong(), upNs, downNs).takeIf { it >= 0 }
            } finally {
                tmp.delete()
                id?.let { runCatching { request("DELETE", "https://www.googleapis.com/drive/v3/files/$it", null, null) } }
            }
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
            noteServerDate(conn)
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
            noteServerDate(conn)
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
