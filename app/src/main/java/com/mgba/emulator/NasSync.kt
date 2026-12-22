package com.mgba.emulator

import android.content.Context
import android.os.Handler
import android.os.Looper
import android.util.Log
import jcifs.CIFSContext
import jcifs.smb.SmbFile
import jcifs.smb.SmbRandomAccessFile
import java.io.File
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean

/**
 * NAS（SMB）との同期。Google ドライブ同期（CloudSync）の NAS 版で、同期の規則はクラウドと
 * 同じにしてある：
 *   端末側：files/saves/ の .sav、files/states/ の .ss*、shared_prefs/ の game_*.xml。
 *   NAS 側：設定した共有・フォルダの下に saves / states / settings の 3 つのフォルダ。
 *   競合はファイルごとに更新時刻を比べ、新しいほうで古いほうを置き換える。
 *   アップロード時は NAS 側の更新時刻へ端末の更新時刻をそのまま書く。
 *   消したファイルは、原則として伝えない。ただし項目12の「同期先の複製も削除」が
 *   入っているときだけ、前回一致した版が端末で消えていれば NAS 側も消す。
 *   ローカルを上書きするときは .beforesync の予備を残す。
 *   きっかけもクラウドと同じ（起動時・ゲームを離れたとき・設定の「いますぐ同期」）。
 *
 * 接続そのものは [NasSmb]（DuoFileManager の LAN 接続レイヤーの移植）が担う。
 * こことは作法を変えていない。
 *
 * 接続の体験も DuoFileManager の LAN と同じ作法：
 *   設定のサーバー一覧を開くと、LAN 上のサーバーを自動で探して（[NasDiscovery]）表示し、
 *   覚えたサーバーも同じ一覧に出る。一覧のサーバーをタップすると、資格情報を先に
 *   入れさせず、自動の順序（成功した組み合わせ → 保存済み → ゲスト → 明示ゲスト →
 *   匿名）でそのまま入れるか試す。入れたらそのサーバーが「接続先」になり、名前の右に
 *   チェックが付く。サーバーに認証を求められたときだけ、その場でユーザー名とパスワードの
 *   入力ポップアップが開き、成功したら入力した対は暗号化ストアへ残して同じく接続先になる。
 *   接続に失敗してもチェックは動かない（入力ポップアップは入力を残して開き直す）。
 *   「接続先」は 1 つだけで、次回起動時もそのまま接続先であり、起動時の自動同期が
 *   ポップアップなしで使う（資格情報が要れば暗号化ストアの保存済みを使う）。
 *   同期（手動・自動）は裏でポップアップを出さない。保存済みで入れなければ認証失敗で終わる。
 *
 * 「接続」の意味（SMB のセッションは操作ごとの作りなので）：タップした時点で到達と
 * 本人確認が確かめられたサーバーを「接続先」として記録したもの。常時つながり続ける
 * セッションではない。実際の接続は同期のたびに接続エンジンが組み直す。
 *
 * 設定の置き場所：
 *   接続先のサーバー（アドレス） → 設定画面の prefs_v2（nasServer キー。従来どおり）
 *   覚えたサーバーの一覧・接続先の記録・表示名・自動の入切・前回の同期・状態 → この
 *     object の "nas_smb"（CloudSync の "cloud_drive" と同じ作り分け。一覧は設定バックアップにも乗る）
 *   フォルダパス → 設定画面の prefs_v2（nasPath キー。同期先なので設定として残す）
 *   パスワード → [NasCredentialStore]（Android Keystore で暗号化。平文は残らない）
 */
object NasSync {
    private const val PREFS = "nas_smb"
    private const val KEY_AUTO = "auto"
    private const val KEY_LAST_SYNC = "lastSync"
    private const val KEY_STATUS = "status"
    private const val KEY_LAST_FAIL_LOG = "lastFailLog"

    const val STATUS_NONE = 0
    const val STATUS_OK = 1
    const val STATUS_FAILED = 2

    /** 時刻の比べ方のゆるみ（CloudSync と同じ 2 秒） */
    private const val TOLERANCE_MS = 2000L

    private val executor = Executors.newSingleThreadExecutor { r -> Thread(r, "nas-sync").apply { isDaemon = true } }
    private val syncing = AtomicBoolean(false)

    /** 失敗の種類（設定画面の表示振り分け用） */
    enum class FailureKind { UNREACHABLE, AUTH, NOT_FOUND, OTHER }

    data class TestResult(val ok: Boolean, val kind: FailureKind?, val ntStatus: Int?)

    private fun prefs(context: Context) = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
    private fun settings(context: Context) = GameConfig.globalPrefs(context)

    // ---- 設定の読み書き ----

    fun server(context: Context): String = settings(context).getString("nasServer", "")?.trim().orEmpty()

    fun remotePath(context: Context): String =
        settings(context).getString("nasPath", "")?.trim()?.replace('\\', '/')?.trim('/').orEmpty()

    /**
     * 同期先の実効パス（項目48）。開発版は設定パスの末尾に階層名を差し込み、
     * 通常版と同じ NAS の場所へ書かない。通常版は設定パスそのまま。
     */
    private fun effectivePath(context: Context): String =
        SyncSpace.joinPath(remotePath(context), SyncSpace.segment(context))

    /** きれいなホスト名（Duo のホスト規則で確かめたもの。駄目なら null） */
    private fun cleanHost(context: Context): String? {
        val raw = server(context)
        if (raw.isBlank()) return null
        return runCatching { NasSmb.resolveHost(raw) }.getOrNull()
    }


    /** 同期できる設定になっているか（サーバーとフォルダパスが入り、ホストが規則に合う） */
    fun isConfigured(context: Context): Boolean =
        remotePath(context).isNotBlank() && cleanHost(context) != null

    /** ユーザー名をドメインとユーザー名に分ける（Duo の保存済み接続情報の解釈と同じ） */
    private fun splitDomainUser(raw: String): Pair<String, String> {
        val separator = raw.indexOf('\\')
        return if (separator > 0) raw.substring(0, separator) to raw.substring(separator + 1)
        else "" to raw
    }

    // ---- 覚えたサーバーの一覧（Duo の保存済み接続の一覧と同じ役目） ----

    private const val KEY_SERVERS = "servers"
    private const val KEY_LAST_USER = "lastUser"

    /**
     * 覚えたサーバーの一覧（表示順に並べたもの）。
     * 初回だけ、従来のフォーム形式で残っている値を取り込む：接続先だったサーバーを
     * 一覧の種にし、旧ユーザー名欄の値はポップアップの初期表示用に控えてから、
     * 旧キー（nasUser / nasGuest）は prefs_v2 から消す。
     */
    fun savedServers(context: Context): List<String> {
        val p = prefs(context)
        if (!p.contains(KEY_SERVERS)) {
            val seed = sortedSetOf<String>(String.CASE_INSENSITIVE_ORDER)
            cleanHost(context)?.let { seed += it }
            val legacyUser = settings(context).getString("nasUser", "")?.trim().orEmpty()
            p.edit()
                .putStringSet(KEY_SERVERS, seed)
                .apply { if (legacyUser.isNotBlank()) putString(KEY_LAST_USER, legacyUser) }
                .apply()
            settings(context).edit().remove("nasUser").remove("nasGuest").apply()
        }
        return p.getStringSet(KEY_SERVERS, emptySet()).orEmpty()
            .filter { it.isNotBlank() }
            .sortedWith(String.CASE_INSENSITIVE_ORDER)
    }

    /** サーバーを名前・アドレスで追加する。規則に合えばきれいなホスト名、駄目なら null */
    fun addServer(context: Context, raw: String): String? {
        val host = runCatching { NasSmb.resolveHost(raw) }.getOrNull() ?: return null
        val current = prefs(context).getStringSet(KEY_SERVERS, emptySet()).orEmpty().toMutableSet()
        if (current.none { it.equals(host, ignoreCase = true) }) {
            current += host
            prefs(context).edit().putStringSet(KEY_SERVERS, current).apply()
        }
        return host
    }

    /** 接続先のサーバーを選ぶ。資格情報はホストごとに持つので移さない（Duo と同じ） */
    fun selectServer(context: Context, host: String) {
        val old = cleanHost(context)
        settings(context).edit().putString("nasServer", host).apply()
        NasSmb.clearSmbSession(old)
        NasSmb.clearSmbSession(host)
    }

    /** 覚えたサーバーを消す。保存済みの資格情報と覚えた判断も一緒に消す（Duo の removeLanServer と同じ） */
    fun removeServer(context: Context, host: String) {
        val current = prefs(context).getStringSet(KEY_SERVERS, emptySet()).orEmpty()
            .filterNot { it.equals(host, ignoreCase = true) }.toSet()
        prefs(context).edit().putStringSet(KEY_SERVERS, current).apply()
        runCatching { NasCredentialStore(context).remove(host) }
        NasSmb.clearSmbSession(host)
        if (cleanHost(context)?.equals(host, ignoreCase = true) == true) {
            settings(context).edit().remove("nasServer").apply()
        }
        // 接続先だったら、接続先の記録と表示名も一緒に消す（状態欄は「接続していません」に戻る）
        if (connectedHost(context)?.equals(host, ignoreCase = true) == true) setConnectedHost(context, null)
        setDisplayName(context, host, null)
    }

    // ---- 接続先の記録と表示名 ----

    private const val KEY_CONNECTED_HOST = "connectedHost"
    private const val KEY_NAME_PREFIX = "name:"

    /** 接続先として記録されたホスト（タップ接続が成功したサーバー）。無ければ null */
    fun connectedHost(context: Context): String? =
        prefs(context).getString(KEY_CONNECTED_HOST, null)?.trim()?.takeIf { it.isNotBlank() }

    private fun setConnectedHost(context: Context, host: String?) {
        val e = prefs(context).edit()
        if (host.isNullOrBlank()) e.remove(KEY_CONNECTED_HOST) else e.putString(KEY_CONNECTED_HOST, host)
        e.apply()
    }

    /**
     * いま接続先になっているサーバー（チェックが付く先）。接続先の指定（nasServer）と
     * 接続の記録が一致しているときだけ返す。どちらか片方だけでは接続先とは言わない。
     */
    fun connectedServer(context: Context): String? {
        val designated = cleanHost(context) ?: return null
        val connected = connectedHost(context) ?: return null
        return if (designated.equals(connected, ignoreCase = true)) designated else null
    }

    /** 発見で分かった表示名（接続先が IP アドレスでも名前で出すため）。無ければ null */
    fun displayName(context: Context, host: String): String? =
        prefs(context).getString(KEY_NAME_PREFIX + host.trim().lowercase(), null)?.trim()?.takeIf { it.isNotBlank() }

    /** 表示名を覚える。null・空なら忘れる */
    fun setDisplayName(context: Context, host: String, name: String?) {
        val key = KEY_NAME_PREFIX + host.trim().lowercase()
        val e = prefs(context).edit()
        val clean = name?.trim()?.takeIf { it.isNotBlank() }
        if (clean == null) e.remove(key) else e.putString(key, clean)
        e.apply()
    }

    /** 表示に出す名前：発見で分かった名前があればそれ、無ければホストそのもの */
    fun displayLabel(context: Context, host: String): String = displayName(context, host) ?: host

    // ---- 資格情報（平文はメモリ内と暗号化ストアだけ。ログには絶対に出さない） ----

    /** ポップアップのユーザー名の初期表示（ホスト指定版） */
    fun savedUsernameFor(context: Context, host: String): String {
        val saved = runCatching { NasCredentialStore(context).load(host) }.getOrNull()
        if (saved != null && saved.username.isNotBlank()) return saved.username
        return prefs(context).getString(KEY_LAST_USER, "")?.trim().orEmpty()
    }

    // ---- 接続の組み立て ----

    /**
     * 今の設定から接続先を作る。ユーザー名は常に空で、本人確認は接続エンジンの
     * 自動の順序（保存済み → ゲスト → 明示ゲスト → 匿名）に任せる（Duo の chooseServer と同じ）。
     * 入力した資格情報で試すのは、ポップアップ経由の [connectWithCredentials] だけ。
     */
    private fun connection(context: Context): NasSmbConnection? {
        val host = cleanHost(context) ?: return null
        return connection(context, host)
    }

    /** ホスト指定の接続先（一覧でタップされたサーバー用。規則に合わないホストは null） */
    private fun connection(context: Context, host: String): NasSmbConnection? {
        val clean = runCatching { NasSmb.resolveHost(host) }.getOrNull() ?: return null
        installHooks(context)
        return NasSmbConnection(host = clean)
    }

    /** Duo の「保存済み接続情報」の差し込み口を NasSync のストアへつなぐ（1 回だけ） */
    @Volatile private var hooksInstalled = false
    private fun installHooks(context: Context) {
        if (hooksInstalled) return
        synchronized(this) {
            if (hooksInstalled) return
            val app = context.applicationContext
            val store = NasCredentialStore(app)
            NasSmb.savedCredentialProvider = { host -> store.load(host) }
            NasSmb.onSavedCredentialRejected = { host -> store.remove(host) }
            hooksInstalled = true
        }
    }

    // ---- 状態 ----

    fun auto(context: Context): Boolean = prefs(context).getBoolean(KEY_AUTO, true)

    fun setAuto(context: Context, value: Boolean) = prefs(context).edit().putBoolean(KEY_AUTO, value).apply()

    // ---- 同期の進め方（項目9・10・12。CloudSync と同じキー分け・同じ既定） ----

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

    /** 端末で消したファイルを NAS 側でも消すか（項目12。既定は切＝従来どおり伝えない） */
    fun propagateDeletes(context: Context): Boolean = prefs(context).getBoolean(KEY_DELETE_PROPAGATE, false)

    fun setPropagateDeletes(context: Context, value: Boolean) = prefs(context).edit().putBoolean(KEY_DELETE_PROPAGATE, value).apply()

    // ---- 消したゲームの猶予（項目45。規則は SyncGrace） ----

    private const val KEY_GRACE_DAYS = "graceDays"

    /** 消したゲームのデータを NAS 側に残す日数（-1＝ずっと残す。既定） */
    fun graceDays(context: Context): Int = prefs(context).getInt(KEY_GRACE_DAYS, SyncGrace.FOREVER)

    fun setGraceDays(context: Context, value: Int) = prefs(context).edit().putInt(KEY_GRACE_DAYS, value).apply()

    // ---- 同期する分類（項目4＋項目26：CloudSync と同じキー分け・同じ既定） ----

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

    // ---- この端末だけの一時停止（項目21。CloudSync と同じ） ----

    private const val KEY_PAUSED = "paused"

    fun paused(context: Context): Boolean = prefs(context).getBoolean(KEY_PAUSED, false)

    fun setPaused(context: Context, value: Boolean) = prefs(context).edit().putBoolean(KEY_PAUSED, value).apply()

    // ---- 競合の扱い（項目35）と端末の状態での見送り（項目36。CloudSync と同じ） ----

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

    /** 直近の実行で投げられた例外の文（失敗の理由の生の詳細として記録へ残す） */
    @Volatile private var lastFailureMessage = ""

    /** 実行中の転送件数（成功のお知らせに出す。syncInternal の始めに 0 へ戻す） */
    @Volatile private var runUpCount = 0
    @Volatile private var runDownCount = 0

    // ---- 版の保持数（項目33）と時刻のずれ（項目34） ----

    private const val KEY_HISTORY_KEEP = "historyKeep"
    private const val KEY_SKEW_MS = "skewMs"

    /** NAS 側に残す版（控え）の数（項目33。既定は従来の固定値と同じ 10） */
    fun historyKeep(context: Context): Int =
        prefs(context).getInt(KEY_HISTORY_KEEP, 10).coerceAtLeast(1)

    fun setHistoryKeep(context: Context, value: Int) =
        prefs(context).edit().putInt(KEY_HISTORY_KEEP, value.coerceAtLeast(1)).apply()

    /** 最後に検出した時刻のずれ（NAS 側 − 端末。ミリ秒）。検出していなければ 0 */
    fun skewMs(context: Context): Long = prefs(context).getLong(KEY_SKEW_MS, 0L)

    /** 時刻のずれの判定の境（項目34。CloudSync と同じ 5 分） */
    private const val SKEW_THRESHOLD_MS = 5 * 60 * 1000L

    /**
     * NAS 側の時刻（書き込んだファイルにサーバーが付けた更新時刻）と端末の時計の
     * ずれを記録する（項目34。CloudSync の noteSkew と同じ作法）。
     */
    private fun noteSkew(context: Context, serverMs: Long) {
        if (serverMs <= 0L) return
        val offset = serverMs - System.currentTimeMillis()
        val p = prefs(context)
        if (kotlin.math.abs(offset) > SKEW_THRESHOLD_MS) {
            val prev = p.getLong(KEY_SKEW_MS, 0L)
            p.edit().putLong(KEY_SKEW_MS, offset).apply()
            if (prev == 0L || kotlin.math.abs(prev - offset) > SKEW_THRESHOLD_MS) {
                SyncLog.record(context, SyncState.BACKEND_NAS, SyncLog.KIND_SKEW, "", "", false,
                    java.util.concurrent.TimeUnit.MILLISECONDS.toMinutes(offset).toString())
            }
        } else if (p.getLong(KEY_SKEW_MS, 0L) != 0L) {
            p.edit().remove(KEY_SKEW_MS).apply()
        }
    }

    /** SmbApi の組み立て（保持数＝項目33と、再開の控え置き場＝項目29を差し込む） */
    private fun newApi(context: Context, target: NasSmbConnection, ctx: CIFSContext): SmbApi {
        val api = SmbApi(target, ctx, effectivePath(context))
        api.historyKeepCount = historyKeep(context)
        api.resumePrefs = prefs(context)
        return api
    }

    fun lastSync(context: Context): Long = prefs(context).getLong(KEY_LAST_SYNC, 0L)

    fun status(context: Context): Int = prefs(context).getInt(KEY_STATUS, STATUS_NONE)

    private fun setStatus(context: Context, value: Int) = prefs(context).edit().putInt(KEY_STATUS, value).apply()

    // ---- 接続（一覧でタップされたサーバーへの接続） ----

    /**
     * 接続の確認先はサーバールート（共有の一覧）。Duo がサーバーを開く作法と同じで、
     * 同期フォルダパスの有無は「サーバーへ入れるか」には入れない（フォルダは同期側の関心）。
     */

    /**
     * 資格情報を先に入れさせない接続（ホスト指定）。自動の順序でそのまま入れるか試す。
     * 認証を求められたら FailureKind.AUTH で返り、呼び出し側（設定画面）が
     * その場で入力ポップアップを開く。裏の糸で呼ぶこと
     */
    fun testConnectionTo(context: Context, host: String): TestResult {
        val app = context.applicationContext
        val conn = connection(app, host) ?: return TestResult(false, FailureKind.OTHER, null)
        return try {
            NasSmb.listDirectory(conn, "", "")
            TestResult(true, null, null)
        } catch (e: Throwable) {
            val (kind, status) = classify(e)
            logFailure(app, "test", kind, status, e)
            TestResult(false, kind, status)
        }
    }

    /**
     * 一覧のタップからの接続。成功したらそのサーバーを接続先にする（覚えた一覧へ入れ、
     * 接続先に指定し、接続の記録を付ける＝チェックが移る）。失敗したら何も変えない
     * （チェックは動かない）。裏の糸で呼ぶこと
     */
    fun connectAndSelect(context: Context, host: String): TestResult {
        val app = context.applicationContext
        val clean = runCatching { NasSmb.resolveHost(host) }.getOrNull()
            ?: return TestResult(false, FailureKind.OTHER, null)
        val r = testConnectionTo(app, clean)
        if (r.ok) finalizeSelection(app, clean)
        return r
    }

    /**
     * ポップアップで入力された資格情報で接続する（ホスト指定。本人確認は USER のみ。Duo の
     * 認証ダイアログの「接続」と同じ）。成功したら、入力した対を暗号化ストアへ残し
     * （"DOMAIN\user" の形で保存。Duo の rememberSuccessfulLanCredentials と同じ）、
     * 覚えた判断を忘れて次からは保存済みとして自動で使われるようにし、そのサーバーを
     * 接続先にする。裏の糸で呼ぶこと
     */
    fun connectWithCredentialsTo(context: Context, host: String, userRaw: String, password: String): TestResult {
        val app = context.applicationContext
        val clean = runCatching { NasSmb.resolveHost(host) }.getOrNull()
            ?: return TestResult(false, FailureKind.OTHER, null)
        installHooks(app)
        val (domain, user) = splitDomainUser(userRaw.trim())
        if (user.isBlank()) return TestResult(false, FailureKind.AUTH, null)
        val conn = NasSmbConnection(host = clean, username = user, domain = domain)
        return try {
            NasSmb.listDirectory(conn, password, "")
            runCatching { NasCredentialStore(app).save(clean, userRaw.trim(), password) }
            prefs(app).edit().putString(KEY_LAST_USER, userRaw.trim()).apply()
            NasSmb.clearSmbSession(clean)
            finalizeSelection(app, clean)
            TestResult(true, null, null)
        } catch (e: Throwable) {
            val (kind, status) = classify(e)
            logFailure(app, "connect", kind, status, e)
            TestResult(false, kind, status)
        }
    }

    /** 接続できたサーバーを接続先にする（覚える・指定する・接続の記録を付ける） */
    private fun finalizeSelection(context: Context, host: String) {
        addServer(context, host)
        selectServer(context, host)
        setConnectedHost(context, host)
    }

    // ---- 同期先フォルダ選び（設定画面の「同期するフォルダ」） ----

    /** フォルダの一覧の結果。失敗のときは種類とステータスで理由を出す */
    data class FolderListResult(val ok: Boolean, val folders: List<String>, val kind: FailureKind?, val ntStatus: Int?)

    /** フォルダの決定の結果。[path] は決定した同期先パス（例 "share/mgba"） */
    data class FolderSetResult(val ok: Boolean, val path: String?, val kind: FailureKind?, val ntStatus: Int?)

    /** 同期先フォルダの末尾に自動で作るフォルダ名 */
    const val SYNC_FOLDER_NAME = "mgba"

    /**
     * [path] の中にあるフォルダの名前を返す（"" はサーバールート＝共有の一覧）。
     * 接続先のサーバーへ、接続確認と同じ自動の順序で入る。裏の糸で呼ぶこと。
     * 共有そのものはサーバールートではフォルダとして扱う（jcifs では共有も
     * isDirectory が立つが、念のためルートでは全件を対象にする）
     */
    fun listFolders(context: Context, path: String): FolderListResult {
        val app = context.applicationContext
        val conn = connection(app) ?: return FolderListResult(false, emptyList(), FailureKind.OTHER, null)
        val clean = path.trim().replace('\\', '/').trim('/')
        return try {
            val items = NasSmb.listDirectory(conn, "", clean)
            val names = items
                .filter { clean.isBlank() || it.isDirectory }
                .map { it.name }
                .sortedWith(String.CASE_INSENSITIVE_ORDER)
            FolderListResult(true, names, null, null)
        } catch (e: Throwable) {
            val (kind, status) = classify(e)
            logFailure(app, "browse", kind, status, e)
            FolderListResult(false, emptyList(), kind, status)
        }
    }

    /**
     * 選ばれたフォルダ [basePath] の中に [SYNC_FOLDER_NAME] フォルダを用意し、
     * その中を同期先にする（nasPath へ "basePath/mgba" を書く。手入力のパスと
     * 同じ置き場所なので、同期側の解決は従来どおり）。フォルダが既にあれば
     * そのまま使う（何度選んでも同じ結果）。裏の糸で呼ぶこと
     */
    fun useFolder(context: Context, basePath: String): FolderSetResult {
        val app = context.applicationContext
        val clean = basePath.trim().replace('\\', '/').trim('/')
        if (clean.isBlank()) return FolderSetResult(false, null, FailureKind.OTHER, null)
        val conn = connection(app) ?: return FolderSetResult(false, null, FailureKind.OTHER, null)
        val target = "$clean/$SYNC_FOLDER_NAME"
        return try {
            NasSmb.createDirectory(conn, "", target)
            settings(app).edit().putString("nasPath", target).apply()
            FolderSetResult(true, target, null, null)
        } catch (e: Throwable) {
            val (kind, status) = classify(e)
            logFailure(app, "folder", kind, status, e)
            FolderSetResult(false, null, kind, status)
        }
    }

    // ---- 同期の入り口（CloudSync と同じ形） ----

    /** 自動同期（場面の指定なし＝タイミングの制限を受けない。従来の呼び出し用） */
    fun requestSync(context: Context) = requestSync(context, null)

    /**
     * 自動同期（起動時・ゲームを離れたとき）。設定済みで、自動が入っているときだけ。
     * [source] があればタイミング設定（項目9）で場面を絞り、Wi-Fi のみ（項目10）が
     * 入っていて Wi-Fi／有線 LAN でなければ今回は見送る（手動同期は対象外）。
     */
    fun requestSync(context: Context, source: SyncMeta.Source?) {
        val app = context.applicationContext
        if (!isConfigured(app) || !auto(app)) return
        if (paused(app)) return // この端末だけの一時停止（項目21）。手動同期は対象外
        // 端末の状態での見送り（項目36。CloudSync と同じ）：手動同期は対象外
        if (batteryGuard(app) && SyncMeta.batteryLow(app, batteryThreshold(app))) return
        if (chargingOnly(app) && !SyncMeta.isCharging(app)) return
        if (source != null && !timing(app).allows(source)) return
        if (wifiOnly(app) && !SyncMeta.onWifiOrEthernet(app)) return
        enqueue(app, null)
    }

    /**
     * 手動の「いますぐ同期」。終わったら onDone をメインの糸で呼ぶ。
     * [manual] は成功のお知らせを出すかの印（記録へ残す）。時刻予約のような
     * 自動の呼び出しは false を渡す。
     */
    fun syncNow(context: Context, manual: Boolean = true, onDone: ((TestResult) -> Unit)? = null) {
        val app = context.applicationContext
        executor.execute {
            syncing.set(true)
            // クラウド同期と同じローカルファイルを触るので、共有の鍵で直列化する（SyncLock）
            SyncLock.lock.lock()
            val r = try { syncWithRetry(app, manual) } finally { SyncLock.lock.unlock() }
            syncing.set(false)
            SyncProgress.finish(SyncState.BACKEND_NAS)
            onDone?.let { cb -> Handler(Looper.getMainLooper()).post { cb(r) } }
        }
    }

    private fun enqueue(app: Context, onDone: ((Boolean) -> Unit)?) {
        if (syncing.get() && onDone == null) return // 自動の重なりは捨てる（CloudSync と同じ）
        executor.execute {
            syncing.set(true)
            SyncLock.lock.lock()
            try { syncWithRetry(app, manual = false) } finally { SyncLock.lock.unlock() }
            syncing.set(false)
            SyncProgress.finish(SyncState.BACKEND_NAS)
        }
    }

    /**
     * 同期の実行（項目16：失敗したら間を置いて最大 3 回まで試し直し、結果を
     * 同期の記録へ残す）。認証の失敗と「見つからない」は、間を置いても結果が
     * 変わらないので試し直さない（間違った資格情報を繰り返し送らないため）。
     * 失敗の知らせは、設定の状態欄（前回の失敗の表示）と記録が担う。
     */
    private fun syncWithRetry(app: Context, manual: Boolean): TestResult {
        // 失敗の理由（分類の符号＋例外の文。お知らせと記録の画面で言葉に直す）
        fun failureReasonOf(res: TestResult): String {
            val code = when {
                spaceBlockedRun -> SyncLog.REASON_SPACE
                res.kind == FailureKind.AUTH -> SyncLog.REASON_AUTH
                res.kind == FailureKind.UNREACHABLE -> SyncLog.REASON_UNREACHABLE
                res.kind == FailureKind.NOT_FOUND -> SyncLog.REASON_NOT_FOUND
                !isConfigured(app) -> SyncLog.REASON_NOT_CONFIGURED
                lastFailureMessage.isNotEmpty() -> SyncLog.REASON_ERROR
                else -> SyncLog.REASON_PARTIAL
            }
            return SyncLog.encodeReason(code, lastFailureMessage)
        }
        var attempts = 0
        var settleRetried = false
        while (true) {
            attempts++
            val r = runCatching { syncInternal(app) }.getOrElse { e ->
                lastFailureMessage = e.message ?: e.javaClass.simpleName
                val (kind, status) = classify(e)
                TestResult(false, kind, status)
            }
            val detail = if (attempts > 1) "attempts:$attempts" else ""
            if (r.ok) {
                SyncLog.record(app, SyncState.BACKEND_NAS, SyncLog.KIND_RUN, "", "", true, detail, "", runUpCount, runDownCount, manual = manual)
                return r
            }
            val reason = failureReasonOf(r)
            // 容量不足で止めたときは、間を置いても空きは増えないので試し直さない（項目38）
            val retryable = !spaceBlockedRun && (r.kind == FailureKind.UNREACHABLE || r.kind == FailureKind.OTHER)
            if (!retryable || attempts >= 3) {
                // 起動直後は、ネットワークの準備ができていないだけで届かないことがある。
                // その場合は少し置いてから 1 回だけ試し直し、それでも失敗したときだけ
                // 記録する（起動直後の失敗をそのまま知らせない）。容量不足は除く
                if (!settleRetried && !spaceBlockedRun && r.kind == FailureKind.UNREACHABLE && SyncState.inColdWindow()) {
                    settleRetried = true
                    try {
                        Thread.sleep(SyncState.COLD_SETTLE_MS)
                    } catch (e: InterruptedException) {
                        Thread.currentThread().interrupt()
                        SyncLog.record(app, SyncState.BACKEND_NAS, SyncLog.KIND_RUN, "", "", false, detail, reason, manual = manual)
                        return r
                    }
                    val r2 = runCatching { syncInternal(app) }.getOrElse { e ->
                        lastFailureMessage = e.message ?: e.javaClass.simpleName
                        val (kind, status) = classify(e)
                        TestResult(false, kind, status)
                    }
                    if (r2.ok) {
                        SyncLog.record(app, SyncState.BACKEND_NAS, SyncLog.KIND_RUN, "", "", true, detail, "", runUpCount, runDownCount, manual = manual)
                        return r2
                    }
                    SyncLog.record(app, SyncState.BACKEND_NAS, SyncLog.KIND_RUN, "", "", false, detail, failureReasonOf(r2), manual = manual)
                    return r2
                }
                SyncLog.record(app, SyncState.BACKEND_NAS, SyncLog.KIND_RUN, "", "", false, detail, reason, manual = manual)
                return r
            }
            try {
                Thread.sleep(if (attempts <= 1) 10_000L else 30_000L)
            } catch (e: InterruptedException) {
                Thread.currentThread().interrupt()
                SyncLog.record(app, SyncState.BACKEND_NAS, SyncLog.KIND_RUN, "", "", false, detail, reason, manual = manual)
                return r
            }
        }
    }

    /**
     * 同期先の使用量（項目14）：同期フォルダの下の 3 分類にあるファイルの件数と
     * 合計サイズ。フォルダが無い分類は 0 として数え、接続や一覧の取得に失敗
     * したら null（設定側は「取得できませんでした」）。フォルダは作らない。
     */
    fun usage(context: Context, onDone: (Pair<Int, Long>?) -> Unit) {
        val app = context.applicationContext
        executor.execute {
            val out = runCatching {
                if (!isConfigured(app)) null
                else {
                    val conn = connection(app)
                    if (conn == null) null
                    else NasSmb.withSmbAccess(conn, "") { target, ctx ->
                        val api = newApi(app, target, ctx)
                        api.openRoot()
                        var files = 0
                        var bytes = 0L
                        for (folder in SyncState.FOLDERS) {
                            val list = api.listFiles(folder) ?: continue
                            for ((name, rf) in list) {
                                if (!syncable(name)) continue
                                if (rf.size >= 0) { files++; bytes += rf.size }
                            }
                        }
                        files to bytes
                    }
                }
            }.getOrNull()
            Handler(Looper.getMainLooper()).post { onDone(out) }
        }
    }

    /** 同期本体の共通部。成否と（失敗なら）種類を返す。裏の糸でだけ呼ぶ */
    private fun syncInternal(context: Context): TestResult {
        lastFailureMessage = ""
        runUpCount = 0
        runDownCount = 0
        if (!isConfigured(context)) {
            setStatus(context, STATUS_FAILED)
            return TestResult(false, FailureKind.OTHER, null)
        }
        val conn = connection(context) ?: run {
            setStatus(context, STATUS_FAILED)
            return TestResult(false, FailureKind.OTHER, null)
        }
        return try {
            // 同期は裏の処理なのでポップアップは出さない。本人確認は自動の順序
            // （保存済み → ゲスト系）だけ。保存済みで入れなければ認証失敗で終わる
            val ok = NasSmb.withSmbAccess(conn, "") { target, ctx ->
                val api = newApi(context, target, ctx)
                // 開発版の階層名（項目48）が差し込まれているときだけ、その階層を用意する
                if (SyncSpace.segment(context).isNotEmpty()) api.ensureRootPath()
                api.openRoot() // ここの失敗はそのまま投げる（接続エンジンが組み直し、分類は呼び出し側）
                // 名前の付け替え（項目43）：ROM の名前変更を見分けて端末側を付け替え、
                // 積まれていた同期先の付け替えを分類の同期より先に済ませる
                runCatching { SyncRename.followRenames(context) }
                runCatching { applyRemoteRenames(context, api) }
                // 名前変更の記録（別の端末への伝達）。付け替えの後に読み書きする
                runCatching { syncRenameNotices(context, api) }
                // 時刻のずれの検出（項目34。探りのファイルにサーバーが付けた時刻と比べる。失敗しても同期は止めない）
                api.serverTimeProbe()?.let { noteSkew(context, it) }
                // 空き容量の事前確認（項目38）：送る予定の合計が NAS の空きを
                // 超えるときは、1 件も転送する前に止める。空きが取れない
                // サーバーでは確認を省く
                spaceBlockedRun = false
                if (spacePreflight(context, api)) {
                    spaceBlockedRun = true
                    return@withSmbAccess false
                }
                var allOk = true
                // 転送の順番（項目28）：セーブ → ゲームごとの設定 → ステートの順（CloudSync と同じ）
                // 電池セーブ（分類の切替が切のときは触らない）
                if (syncCategory(context, "saves")) allOk = syncDir(context, api, "saves", UserData.dir(context, "saves")) && allOk
                // ゲームごとの設定（shared_prefs の game_*.xml。NAS 側も同じ名前だけを見る。CloudSync の検索と同じ）
                if (syncCategory(context, "settings")) {
                    val prefsDir = File(context.applicationInfo.dataDir, "shared_prefs")
                    allOk = syncDir(context, api, "settings", prefsDir,
                        { it.name.startsWith("game_") && it.name.endsWith(".xml") },
                        { it.startsWith("game_") && it.endsWith(".xml") }) && allOk
                }
                // ステート（.ss* と、その画面写真 .ss*.png）
                if (syncCategory(context, "states")) allOk = syncDir(context, api, "states", UserData.dir(context, "states")) && allOk
                // チート（項目26：files/cheats の .cheats）
                if (syncCategory(context, SyncExtra.FOLDER_CHEATS)) {
                    allOk = syncDir(context, api, SyncExtra.FOLDER_CHEATS, UserData.dir(context, "cheats")) && allOk
                }
                // セーブエディタのプラグイン（項目26：入れ子を平らな同期名で扱う）
                if (syncCategory(context, SyncExtra.FOLDER_PLUGINS)) allOk = syncPlugins(context, api) && allOk
                // 画面写真（項目26：名前と大きさで判定する）
                if (syncCategory(context, SyncExtra.FOLDER_SHOTS)) allOk = syncShots(context, api) && allOk
                allOk
            }
            if (ok) {
                SyncState.clearSpaceBlock(context, SyncState.BACKEND_NAS)
                prefs(context).edit().putLong(KEY_LAST_SYNC, System.currentTimeMillis()).putInt(KEY_STATUS, STATUS_OK).apply()
                TestResult(true, null, null)
            } else {
                setStatus(context, STATUS_FAILED)
                TestResult(false, FailureKind.OTHER, null)
            }
        } catch (e: Throwable) {
            setStatus(context, STATUS_FAILED)
            lastFailureMessage = e.message ?: e.javaClass.simpleName
            val (kind, status) = classify(e)
            logFailure(context, "sync", kind, status, e)
            TestResult(false, kind, status)
        }
    }

    /**
     * 空き容量の事前確認（項目38。CloudSync と同じ）。戻り値 true は
     * 「容量不足で止める」。空きが分からないサーバー・一覧が取れないときは
     * false（確認を省く）。止めるときは記録と状態欄の控えに残す。
     */
    private fun spacePreflight(context: Context, api: SmbApi): Boolean {
        val free = api.freeSpaceBytes() ?: return false
        val planned = plannedUploadBytes(context, api) ?: return false
        if (planned <= free) return false
        SyncLog.record(context, SyncState.BACKEND_NAS, SyncLog.KIND_SPACE, "", "", false, "$planned:$free")
        SyncState.setSpaceBlock(context, SyncState.BACKEND_NAS, planned, free)
        return true
    }

    /**
     * この実行で送る予定の合計（項目38の計画量。CloudSync と同じ数え方）。
     * 一覧が取れない分類があったら null（確認そのものを省く）。ただし
     * 全ての分類で一覧が取れないとき（まだフォルダが無い等）も null。
     * フォルダは作らない（listFiles で見るだけ）。
     */
    private fun plannedUploadBytes(context: Context, api: SmbApi): Long? {
        var total = 0L
        var anyList = false
        val dirFolders = ArrayList<Triple<String, File, (File) -> Boolean>>()
        dirFolders += Triple("saves", UserData.dir(context, "saves")) { f: File -> syncable(f.name) }
        dirFolders += Triple("settings", File(context.applicationInfo.dataDir, "shared_prefs")) { f: File ->
            f.name.startsWith("game_") && f.name.endsWith(".xml")
        }
        dirFolders += Triple("states", UserData.dir(context, "states")) { f: File -> syncable(f.name) }
        dirFolders += Triple(SyncExtra.FOLDER_CHEATS, UserData.dir(context, "cheats")) { f: File -> syncable(f.name) }
        for ((folderName, localDir, filter) in dirFolders) {
            if (!syncCategory(context, folderName)) continue
            val remote = api.listFiles(folderName)
            if (remote != null) anyList = true
            val locals = (localDir.listFiles() ?: emptyArray()).filter { it.isFile && filter(it) }
            for (lf in locals) {
                if (SyncState.isExcludedFile(context, SyncState.BACKEND_NAS, folderName, lf.name)) continue
                if (SyncState.hasConflict(context, SyncState.BACKEND_NAS, folderName, lf.name)) continue
                val rf = remote?.get(lf.name)
                if (rf == null || lf.lastModified() > rf.modified + TOLERANCE_MS) total += lf.length()
            }
        }
        if (syncCategory(context, SyncExtra.FOLDER_PLUGINS)) {
            val remote = api.listFiles(SyncExtra.FOLDER_PLUGINS)
            if (remote != null) anyList = true
            for ((name, lf) in SyncExtra.pluginLocalFiles(context)) {
                if (SyncExtra.isExcludedPlugin(context, SyncState.BACKEND_NAS, name)) continue
                if (SyncState.hasConflict(context, SyncState.BACKEND_NAS, SyncExtra.FOLDER_PLUGINS, name)) continue
                val rf = remote?.get(name)
                if (rf == null || lf.lastModified() > rf.modified + TOLERANCE_MS) total += lf.length()
            }
        }
        if (syncCategory(context, SyncExtra.FOLDER_SHOTS)) {
            val remote = api.listFiles(SyncExtra.FOLDER_SHOTS)
            if (remote != null) anyList = true
            for (lf in ShotStore.localShots(context)) {
                val rf = remote?.get(lf.name)
                if (rf == null || rf.size != lf.size) total += lf.size
            }
        }
        return if (anyList) total else null
    }

    // ---- 同期本体（CloudSync の syncDir / download と同じ規則） ----

    /** 同期から外す名前（予備や一時ファイルと、端末名のサイドカー＝項目8。CloudSync と同じ） */
    private fun syncable(name: String) = !name.endsWith(".beforesync") && !name.endsWith(".mgbatmp") && !SyncMeta.isSidecar(name) && !SyncMeta.isBlockMap(name)

    /**
     * 同期先の名前の付け替え（項目43）：待ち行列の分を、分類の同期より先に済ませる。
     * 新しい名前のファイルが既にあるときは上書きしない。旧名と新名の中身が
     * 同一と確認できたときは、旧名側（同一の写し）とそのサイドカーを消して
     * 付け替えを完了させる。中身が違う・確かめられないときは、待ち行列から
     * 落とさずに残し、競合として記録する（次回以降の同期で確かめ直す）。
     * 端末名サイドカーも一緒に付け替える。失敗した分は次回の同期でやり直す。
     */
    private fun applyRemoteRenames(context: Context, api: SmbApi) {
        val pending = SyncRename.pendingRemoteRenames(context, SyncState.BACKEND_NAS)
        if (pending.isEmpty()) return
        for ((folder, items) in pending.groupBy { it.folder }) {
            if (!api.ensureDir(folder)) continue
            val remote = api.listFiles(folder) ?: continue
            for (item in items) {
                when {
                    item.newName in remote -> {
                        val newRf = remote[item.newName]!!
                        val oldRf = remote[item.oldName]
                        when {
                            // 旧名のファイルは同期先に無い：新名は既に届いているので、記録だけ移して完了
                            oldRf == null -> {
                                SyncRename.onRemoteRenamed(context, SyncState.BACKEND_NAS, item)
                                SyncLog.record(context, SyncState.BACKEND_NAS, SyncLog.KIND_RENAME,
                                    folder, item.newName, true, "already")
                            }
                            // 中身が同一と確認できた：旧名側とサイドカーを消して付け替えを完了させる
                            sameRemoteContent(context, api, folder, item.oldName, oldRf, item.newName, newRf) -> {
                                if (api.delete(folder, item.oldName)) {
                                    runCatching { api.delete(folder, SyncMeta.sidecarName(item.oldName)) }
                                    SyncRename.onRemoteRenamed(context, SyncState.BACKEND_NAS, item)
                                    SyncLog.record(context, SyncState.BACKEND_NAS, SyncLog.KIND_RENAME,
                                        folder, item.newName, true, "merged")
                                }
                            }
                            // 中身が違う・確かめられない：落とさず残し、競合として記録する
                            else -> SyncRename.recordNameConflict(
                                context, SyncState.BACKEND_NAS, folder, item.oldName)
                        }
                    }
                    item.oldName in remote -> {
                        if (api.rename(folder, item.oldName, item.newName)) {
                            runCatching {
                                api.rename(folder, SyncMeta.sidecarName(item.oldName), SyncMeta.sidecarName(item.newName))
                            }
                            SyncRename.onRemoteRenamed(context, SyncState.BACKEND_NAS, item)
                            SyncLog.record(context, SyncState.BACKEND_NAS, SyncLog.KIND_RENAME,
                                folder, item.newName, true)
                        }
                    }
                    else -> SyncRename.onRemoteRenamed(context, SyncState.BACKEND_NAS, item)
                }
            }
        }
    }

    /** 同期先の 2 ファイルの中身が同一か（大きさが違えば即不同。同じなら受けて比べる） */
    private fun sameRemoteContent(
        context: Context, api: SmbApi, folder: String,
        oldName: String, oldRf: SmbApi.Remote, newName: String, newRf: SmbApi.Remote
    ): Boolean {
        if (oldRf.size != newRf.size) return false
        val dir = File(context.cacheDir, "renamecmp").apply { mkdirs() }
        val fa = File(dir, "nas-a.bin")
        val fb = File(dir, "nas-b.bin")
        val ok = runCatching {
            api.download(folder, oldName, fa) && api.download(folder, newName, fb) &&
                SyncRename.filesIdentical(fa, fb)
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
    private fun syncRenameNotices(context: Context, api: SmbApi) {
        val backend = SyncState.BACKEND_NAS
        val readDir = File(context.cacheDir, "renameledger").apply { mkdirs() }
        val remote = api.listFiles(SyncRename.LEDGER_FOLDER) ?: emptyMap()
        val found = ArrayList<SyncRename.Notice>()
        for ((name, _) in remote) {
            if (!name.endsWith(SyncRename.LEDGER_SUFFIX)) continue
            val tmp = File(readDir, "notice.json")
            if (api.download(SyncRename.LEDGER_FOLDER, name, tmp)) {
                SyncRename.noticeFromJson(runCatching { tmp.readText() }.getOrDefault(""))?.let { found += it }
            }
        }
        for (n in found) {
            if (SyncRename.isNoticeApplied(context, n.id)) continue
            if (SyncRename.followNotice(context, n)) SyncRename.markNoticeApplied(context, n.id)
        }
        val mine = SyncRename.pendingNotices(context, backend)
        if (mine.isNotEmpty() && api.ensureDir(SyncRename.LEDGER_FOLDER)) {
            val sent = ArrayList<String>()
            for (n in mine) {
                val fileName = SyncRename.noticeFileName(n)
                if (fileName in remote) { sent += n.id; continue }
                val f = File(readDir, fileName)
                runCatching { f.writeText(SyncRename.noticeToJson(n)) }
                if (api.upload(SyncRename.LEDGER_FOLDER, f)) sent += n.id
            }
            if (sent.isNotEmpty()) SyncRename.clearNotices(context, backend, sent)
        }
        for (n in SyncRename.ledgerOverflow(found)) {
            runCatching { api.delete(SyncRename.LEDGER_FOLDER, SyncRename.noticeFileName(n)) }
        }
    }

    private fun syncDir(context: Context, api: SmbApi, folderName: String, localDir: File, filter: (File) -> Boolean = { syncable(it.name) }, remoteFilter: (String) -> Boolean = { syncable(it) }): Boolean {
        if (!localDir.exists()) localDir.mkdirs()
        if (!api.ensureDir(folderName)) return false
        val remote = api.listFiles(folderName) ?: return false
        val locals = (localDir.listFiles() ?: emptyArray()).filter { it.isFile && filter(it) }
        val localByName = locals.associateBy { it.name }
        SyncProgress.begin(SyncState.BACKEND_NAS, folderName, remote.size + localByName.keys.count { it !in remote })
        var ok = true
        for ((name, rf) in remote) {
            if (!remoteFilter(name)) continue
            // 同期から外されたゲームのファイルは触らない（項目7）
            if (SyncState.isExcludedFile(context, SyncState.BACKEND_NAS, folderName, name)) continue
            val lf = localByName[name]
            val agreed = SyncState.agreed(context, SyncState.BACKEND_NAS, folderName, name)
            val div = SyncState.diverged(context, SyncState.BACKEND_NAS, folderName, name)
            when {
                lf == null -> {
                    // 消したゲームの猶予（項目45）：猶予の間は触らず、過ぎていたら消す
                    val grace = SyncGrace.gate(context, SyncState.BACKEND_NAS, folderName, name)
                    if (grace == SyncGrace.HOLD) continue
                    if (grace == SyncGrace.EXPIRED) {
                        val r = api.delete(folderName, name)
                        if (r) {
                            runCatching { api.delete(folderName, SyncMeta.sidecarName(name)) }
                            SyncState.clearAgreed(context, SyncState.BACKEND_NAS, folderName, name)
                            SyncMeta.clearDevice(context, SyncMeta.PROVIDER_NAS, folderName, name)
                        }
                        ok = r && ok
                        continue
                    }
                    // 競合の控えがあるのに端末側が消えている場合も、勝手に決めない（解決で扱う）
                    if (SyncState.hasConflict(context, SyncState.BACKEND_NAS, folderName, name)) continue
                    // 削除の伝播（項目12。CloudSync と同じ規則）：前回一致した版がそのまま
                    // 残っているだけなら、この端末で消したとみなして NAS 側も消す
                    if (propagateDeletes(context) && agreed != null &&
                        kotlin.math.abs(rf.modified - agreed) <= TOLERANCE_MS
                    ) {
                        val r = api.delete(folderName, name)
                        if (r) {
                            runCatching { api.delete(folderName, SyncMeta.sidecarName(name)) }
                            SyncState.clearAgreed(context, SyncState.BACKEND_NAS, folderName, name)
                            SyncMeta.clearDevice(context, SyncMeta.PROVIDER_NAS, folderName, name)
                        }
                        ok = r && ok
                        continue
                    }
                    val r = download(context, api, folderName, name, rf, File(localDir, name))
                    if (r) {
                        SyncState.setAgreed(context, SyncState.BACKEND_NAS, folderName, name, rf.modified)
                        SyncState.clearDiverged(context, SyncState.BACKEND_NAS, folderName, name)
                        fetchDevice(context, api, folderName, name, remote)
                    }
                    ok = r && ok
                }
                // 「両方残す」で分かれたまま合意した組み合わせ（項目35。CloudSync と同じ）：
                // 両側ともその時刻から動いていなければ、違う版のままでも同期済みとして扱う
                div != null && SyncState.divergedUnchanged(lf.lastModified(), rf.modified, div) -> {
                    SyncState.removeConflict(context, SyncState.BACKEND_NAS, folderName, name)
                }
                // 分かれた合意から端末だけが動いた：通常の送信
                div != null && kotlin.math.abs(lf.lastModified() - div.first) > TOLERANCE_MS && kotlin.math.abs(rf.modified - div.second) <= TOLERANCE_MS -> {
                    val r = uploadAligned(context, api, folderName, name, lf)
                    ok = r && ok
                }
                // 分かれた合意から同期先だけが動いた：通常の受信
                div != null && kotlin.math.abs(rf.modified - div.second) > TOLERANCE_MS && kotlin.math.abs(lf.lastModified() - div.first) <= TOLERANCE_MS -> {
                    // 上書き保護（項目22）：保護されたゲームのセーブは受けない
                    if (SyncExtra.isProtectedFile(context, folderName, name)) {
                        SyncLog.record(context, SyncState.BACKEND_NAS, SyncLog.KIND_PROTECT, folderName, name, true)
                    } else {
                        val r = download(context, api, folderName, name, rf, lf)
                        if (r) {
                            SyncState.setAgreed(context, SyncState.BACKEND_NAS, folderName, name, rf.modified)
                            fetchDevice(context, api, folderName, name, remote)
                            SyncState.removeConflict(context, SyncState.BACKEND_NAS, folderName, name)
                            SyncState.clearDiverged(context, SyncState.BACKEND_NAS, folderName, name)
                        }
                        ok = r && ok
                    }
                }
                // 競合（項目1・項目35）。扱いが「新しい方を残す」のときはこの分岐に
                // 入らず、下の時刻比べが新しいほうへ寄せる
                ((agreed != null && SyncState.bothChanged(lf.lastModified(), rf.modified, agreed)) || div != null) &&
                    conflictPolicy(context) != SyncMeta.ConflictPolicy.NEWER -> {
                    if (!handleConflict(context, api, folderName, name, lf, rf, localDir, remote)) ok = false
                }
                rf.modified > lf.lastModified() + TOLERANCE_MS -> {
                    // 上書き保護（項目22）：保護されたゲームのセーブは受けない
                    if (SyncExtra.isProtectedFile(context, folderName, name)) {
                        SyncLog.record(context, SyncState.BACKEND_NAS, SyncLog.KIND_PROTECT, folderName, name, true)
                        continue
                    }
                    val r = download(context, api, folderName, name, rf, lf)
                    if (r) {
                        SyncState.setAgreed(context, SyncState.BACKEND_NAS, folderName, name, rf.modified)
                        fetchDevice(context, api, folderName, name, remote)
                        SyncState.removeConflict(context, SyncState.BACKEND_NAS, folderName, name)
                        SyncState.clearDiverged(context, SyncState.BACKEND_NAS, folderName, name)
                    }
                    ok = r && ok
                }
                lf.lastModified() > rf.modified + TOLERANCE_MS -> {
                    val r = uploadAligned(context, api, folderName, name, lf)
                    ok = r && ok
                }
                else -> {
                    // ほぼ同じ時刻：同期済みとみなす。合意時刻が無ければここで記録する
                    if (agreed == null) SyncState.setAgreed(context, SyncState.BACKEND_NAS, folderName, name, lf.lastModified())
                    // 更新端末の控えが無いときだけ、サイドカーを取りに行く（項目8）
                    if (SyncMeta.deviceFor(context, SyncMeta.PROVIDER_NAS, folderName, name) == null) {
                        fetchDevice(context, api, folderName, name, remote)
                    }
                    SyncState.removeConflict(context, SyncState.BACKEND_NAS, folderName, name)
                    SyncState.clearDiverged(context, SyncState.BACKEND_NAS, folderName, name)
                }
            }
        }
        for ((name, lf) in localByName) {
            if (name in remote) continue
            if (SyncState.isExcludedFile(context, SyncState.BACKEND_NAS, folderName, name)) continue
            if (SyncState.hasConflict(context, SyncState.BACKEND_NAS, folderName, name)) continue
            val r = uploadOne(context, api, folderName, lf)
            if (r) {
                SyncState.setAgreed(context, SyncState.BACKEND_NAS, folderName, name, lf.lastModified())
                pushDevice(context, api, folderName, lf)
            }
            ok = r && ok
        }
        return ok
    }

    /**
     * 送信して合意を記録する（従来の送信分岐の処理＋分かれた合意の消去）。
     * 通常の送信が済めば、正本はそろったので分かれた合意（項目35）も消す。
     */
    private fun uploadAligned(context: Context, api: SmbApi, folderName: String, name: String, lf: File): Boolean {
        val r = uploadOne(context, api, folderName, lf)
        if (r) {
            SyncState.setAgreed(context, SyncState.BACKEND_NAS, folderName, name, lf.lastModified())
            pushDevice(context, api, folderName, lf)
            SyncState.removeConflict(context, SyncState.BACKEND_NAS, folderName, name)
            SyncState.clearDiverged(context, SyncState.BACKEND_NAS, folderName, name)
        }
        return r
    }

    /**
     * 競合の処理（項目35。CloudSync と同じ規則）。相手側の端末名は
     * サイドカーから取る（項目8。無ければ不明のまま）。
     * 戻り値 false は「両方残すのに失敗して、選択ポップアップへ回した」とき。
     */
    private fun handleConflict(context: Context, api: SmbApi, folderName: String, name: String, lf: File, rf: SmbApi.Remote, localDir: File, remote: Map<String, SmbApi.Remote>): Boolean {
        if (conflictPolicy(context) == SyncMeta.ConflictPolicy.BOTH &&
            keepBoth(context, api, folderName, name, lf, rf, localDir, remote)
        ) {
            SyncState.setDiverged(context, SyncState.BACKEND_NAS, folderName, name, lf.lastModified(), rf.modified)
            SyncState.removeConflict(context, SyncState.BACKEND_NAS, folderName, name)
            return true
        }
        val dev = fetchDevice(context, api, folderName, name, remote)
        SyncState.addConflict(context, SyncState.Conflict(
            SyncState.BACKEND_NAS, folderName, name,
            lf.lastModified(), rf.modified, null, rf.size, dev, lf.length()))
        return conflictPolicy(context) != SyncMeta.ConflictPolicy.BOTH
    }

    /**
     * 「両方残す」の実体（項目35）：同期先の版は競合コピーの名前で端末へ受け、
     * 端末の版は競合コピーの名前で同期先へ送る。正本の名前の両側は触らない。
     * 名前は「元の名前.conflict-<その版の端末>-<その版の日時>」（SyncState が決める）。
     */
    private fun keepBoth(context: Context, api: SmbApi, folderName: String, name: String, lf: File, rf: SmbApi.Remote, localDir: File, remote: Map<String, SmbApi.Remote>): Boolean {
        val remoteDevice = fetchDevice(context, api, folderName, name, remote)
        val localCopyName = SyncState.conflictCopyName(name, remoteDevice ?: "remote", rf.modified) { candidate ->
            File(localDir, candidate).exists() || candidate in remote
        }
        if (!download(context, api, folderName, name, rf, File(localDir, localCopyName))) return false
        val remoteCopyName = SyncState.conflictCopyName(name, SyncMeta.deviceName(context), lf.lastModified()) { candidate ->
            candidate in remote || File(localDir, candidate).exists()
        }
        val tmpDir = File(context.cacheDir, "syncboth/nas").apply { mkdirs() }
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
        val sent = api.upload(folderName, packed ?: named)
        packed?.delete()
        named.delete()
        if (!sent) return false
        SyncLog.record(context, SyncState.BACKEND_NAS, SyncLog.KIND_BOTH, folderName, name, true)
        return true
    }

    /** プラグイン版の競合の処理（項目35。syncDir の handleConflict と同じ規則） */
    private fun handlePluginConflict(context: Context, api: SmbApi, folderName: String, name: String, lf: File, rf: SmbApi.Remote, remote: Map<String, SmbApi.Remote>): Boolean {
        if (conflictPolicy(context) == SyncMeta.ConflictPolicy.BOTH &&
            keepBothPlugins(context, api, folderName, name, lf, rf, remote)
        ) {
            SyncState.setDiverged(context, SyncState.BACKEND_NAS, folderName, name, lf.lastModified(), rf.modified)
            SyncState.removeConflict(context, SyncState.BACKEND_NAS, folderName, name)
            return true
        }
        SyncState.addConflict(context, SyncState.Conflict(
            SyncState.BACKEND_NAS, folderName, name,
            lf.lastModified(), rf.modified, null, rf.size, null, lf.length()))
        return conflictPolicy(context) != SyncMeta.ConflictPolicy.BOTH
    }

    /** プラグイン版の「両方残す」（項目35。CloudSync と同じ作り） */
    private fun keepBothPlugins(context: Context, api: SmbApi, folderName: String, name: String, lf: File, rf: SmbApi.Remote, remote: Map<String, SmbApi.Remote>): Boolean {
        val remoteDevice = SyncMeta.deviceFor(context, SyncMeta.PROVIDER_NAS, folderName, name)
        val localCopyName = SyncState.conflictCopyName(name, remoteDevice ?: "remote", rf.modified) { candidate ->
            candidate in remote || (SyncExtra.pluginLocalTarget(context, candidate)?.exists() == true)
        }
        val target = SyncExtra.pluginLocalTarget(context, localCopyName) ?: return false
        target.parentFile?.mkdirs()
        if (!download(context, api, folderName, name, rf, target)) return false
        val remoteCopyName = SyncState.conflictCopyName(name, SyncMeta.deviceName(context), lf.lastModified()) { candidate ->
            candidate in remote || (SyncExtra.pluginLocalTarget(context, candidate)?.exists() == true)
        }
        val tmpDir = File(context.cacheDir, "syncboth/nas").apply { mkdirs() }
        val named = File(tmpDir, remoteCopyName)
        val copied = runCatching {
            lf.copyTo(named, overwrite = true)
            named.setLastModified(lf.lastModified())
            true
        }.getOrDefault(false)
        if (!copied) { named.delete(); return false }
        val sent = api.upload(folderName, named)
        named.delete()
        if (!sent) return false
        SyncLog.record(context, SyncState.BACKEND_NAS, SyncLog.KIND_BOTH, folderName, name, true)
        return true
    }

    // ---- プラグインと画面写真（項目26。syncDir と同じ規則を、平らな名前と名前判定で） ----

    /** プラグインの同期（入れ子を [SyncExtra] の同期名で平らに扱う。判定は syncDir と同じ） */
    private fun syncPlugins(context: Context, api: SmbApi): Boolean {
        val folderName = SyncExtra.FOLDER_PLUGINS
        if (!api.ensureDir(folderName)) return false
        val remote = api.listFiles(folderName) ?: return false
        val locals = SyncExtra.pluginLocalFiles(context)
        SyncProgress.begin(SyncState.BACKEND_NAS, folderName, remote.size + locals.keys.count { it !in remote })
        var ok = true
        for ((name, rf) in remote) {
            if (!syncable(name)) continue
            if (SyncExtra.isExcludedPlugin(context, SyncState.BACKEND_NAS, name)) continue
            val lf = locals[name]
            val agreed = SyncState.agreed(context, SyncState.BACKEND_NAS, folderName, name)
            val div = SyncState.diverged(context, SyncState.BACKEND_NAS, folderName, name)
            when {
                lf == null -> {
                    // 消したゲームの猶予（項目45。プラグインも同じ門番を通す）
                    val grace = SyncGrace.gate(context, SyncState.BACKEND_NAS, folderName, name)
                    if (grace == SyncGrace.HOLD) continue
                    if (grace == SyncGrace.EXPIRED) {
                        val r = api.delete(folderName, name)
                        if (r) SyncState.clearAgreed(context, SyncState.BACKEND_NAS, folderName, name)
                        ok = r && ok
                        continue
                    }
                    if (SyncState.hasConflict(context, SyncState.BACKEND_NAS, folderName, name)) continue
                    if (propagateDeletes(context) && agreed != null &&
                        kotlin.math.abs(rf.modified - agreed) <= TOLERANCE_MS
                    ) {
                        val r = api.delete(folderName, name)
                        if (r) SyncState.clearAgreed(context, SyncState.BACKEND_NAS, folderName, name)
                        ok = r && ok
                        continue
                    }
                    val target = SyncExtra.pluginLocalTarget(context, name) ?: continue
                    val r = download(context, api, folderName, name, rf, target)
                    if (r) {
                        SyncState.setAgreed(context, SyncState.BACKEND_NAS, folderName, name, rf.modified)
                        SyncState.clearDiverged(context, SyncState.BACKEND_NAS, folderName, name)
                    }
                    ok = r && ok
                }
                // 分かれた合意（項目35。syncDir と同じ3分岐）
                div != null && SyncState.divergedUnchanged(lf.lastModified(), rf.modified, div) -> {
                    SyncState.removeConflict(context, SyncState.BACKEND_NAS, folderName, name)
                }
                div != null && kotlin.math.abs(lf.lastModified() - div.first) > TOLERANCE_MS && kotlin.math.abs(rf.modified - div.second) <= TOLERANCE_MS -> {
                    val r = uploadAligned(context, api, folderName, name, lf)
                    ok = r && ok
                }
                div != null && kotlin.math.abs(rf.modified - div.second) > TOLERANCE_MS && kotlin.math.abs(lf.lastModified() - div.first) <= TOLERANCE_MS -> {
                    val r = download(context, api, folderName, name, rf, lf)
                    if (r) {
                        SyncState.setAgreed(context, SyncState.BACKEND_NAS, folderName, name, rf.modified)
                        SyncState.removeConflict(context, SyncState.BACKEND_NAS, folderName, name)
                        SyncState.clearDiverged(context, SyncState.BACKEND_NAS, folderName, name)
                    }
                    ok = r && ok
                }
                // 競合（項目1・項目35）。「新しい方を残す」のときは時刻比べへ落とす
                ((agreed != null && SyncState.bothChanged(lf.lastModified(), rf.modified, agreed)) || div != null) &&
                    conflictPolicy(context) != SyncMeta.ConflictPolicy.NEWER -> {
                    if (!handlePluginConflict(context, api, folderName, name, lf, rf, remote)) ok = false
                }
                rf.modified > lf.lastModified() + TOLERANCE_MS -> {
                    val r = download(context, api, folderName, name, rf, lf)
                    if (r) {
                        SyncState.setAgreed(context, SyncState.BACKEND_NAS, folderName, name, rf.modified)
                        SyncState.removeConflict(context, SyncState.BACKEND_NAS, folderName, name)
                        SyncState.clearDiverged(context, SyncState.BACKEND_NAS, folderName, name)
                    }
                    ok = r && ok
                }
                lf.lastModified() > rf.modified + TOLERANCE_MS -> {
                    val r = uploadAligned(context, api, folderName, name, lf)
                    ok = r && ok
                }
                else -> {
                    if (agreed == null) SyncState.setAgreed(context, SyncState.BACKEND_NAS, folderName, name, lf.lastModified())
                    SyncState.removeConflict(context, SyncState.BACKEND_NAS, folderName, name)
                    SyncState.clearDiverged(context, SyncState.BACKEND_NAS, folderName, name)
                }
            }
        }
        for ((name, lf) in locals) {
            if (name in remote) continue
            if (SyncExtra.isExcludedPlugin(context, SyncState.BACKEND_NAS, name)) continue
            if (SyncState.hasConflict(context, SyncState.BACKEND_NAS, folderName, name)) continue
            val r = uploadOne(context, api, folderName, lf)
            if (r) SyncState.setAgreed(context, SyncState.BACKEND_NAS, folderName, name, lf.lastModified())
            ok = r && ok
        }
        return ok
    }

    /** 画面写真の同期（名前と大きさで判定する。[ShotStore] が写真置き場を吸収する） */
    private fun syncShots(context: Context, api: SmbApi): Boolean {
        val folderName = SyncExtra.FOLDER_SHOTS
        if (!api.ensureDir(folderName)) return false
        val remote = api.listFiles(folderName) ?: return false
        val locals = ShotStore.localShots(context)
        val localByName = locals.associateBy { it.name }
        val synced = SyncExtra.syncedShots(context, SyncState.BACKEND_NAS)
        SyncProgress.begin(SyncState.BACKEND_NAS, folderName, remote.size + locals.size)
        var ok = true
        for ((name, rf) in remote) {
            if (!syncable(name)) continue
            val lf = localByName[name]
            when {
                lf == null -> {
                    if (propagateDeletes(context) && synced[name] != null && synced[name] == rf.size) {
                        val r = api.delete(folderName, name)
                        ok = r && ok
                        SyncProgress.tick(SyncState.BACKEND_NAS, name)
                        continue
                    }
                    val tmp = File(context.cacheDir, "syncshots-in").apply { mkdirs() }.let { File(it, name) }
                    val got = api.download(folderName, name, tmp) && (rf.size < 0 || tmp.length() == rf.size)
                    val written = if (got) ShotStore.writeShot(context, name, tmp) else -1L
                    tmp.delete()
                    if (written >= 0) {
                        SyncExtra.markShotSynced(context, SyncState.BACKEND_NAS, name, rf.size)
                        runDownCount++
                        SyncLog.record(context, SyncState.BACKEND_NAS, SyncLog.KIND_DOWN, folderName, name, true)
                    } else {
                        SyncLog.record(context, SyncState.BACKEND_NAS, SyncLog.KIND_DOWN, folderName, name, false)
                        ok = false
                    }
                }
                lf.size == rf.size -> {
                    if (synced[name] != rf.size) SyncExtra.markShotSynced(context, SyncState.BACKEND_NAS, name, rf.size)
                }
                else -> {
                    SyncLog.record(context, SyncState.BACKEND_NAS, SyncLog.KIND_DOWN, folderName, name, false, "size-differs")
                    ok = false
                }
            }
            SyncProgress.tick(SyncState.BACKEND_NAS, name)
        }
        for ((name, shot) in localByName) {
            if (name in remote) continue
            val tmp = ShotStore.materialize(context, shot)
            if (tmp == null) { ok = false; continue }
            val r = uploadOne(context, api, folderName, tmp)
            tmp.delete()
            if (r) {
                SyncExtra.markShotSynced(context, SyncState.BACKEND_NAS, name, shot.size)
            } else ok = false
        }
        return ok
    }

    // ---- プレビュー（項目20：何も変えずに、次の同期の内訳を計算する） ----

    fun previewSync(context: Context, onDone: (List<SyncPreview.Item>?) -> Unit) {
        val app = context.applicationContext
        executor.execute {
            val out = runCatching {
                withApi(app) { api ->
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
            }.getOrNull()
            Handler(Looper.getMainLooper()).post { onDone(out) }
        }
    }

    /** 1 分類分のプレビュー（syncDir と同じ判定。フォルダは作らない） */
    private fun previewDir(
        context: Context,
        api: SmbApi,
        folderName: String,
        localDir: File,
        filter: (File) -> Boolean
    ): List<SyncPreview.Item>? {
        val remote = api.listFiles(folderName) ?: return emptyList()
        val locals = (localDir.listFiles() ?: emptyArray()).filter { it.isFile && filter(it) }
        val localByName = locals.associateBy { it.name }
        val out = ArrayList<SyncPreview.Item>()
        for ((name, rf) in remote) {
            if (!syncable(name)) continue
            if (SyncState.isExcludedFile(context, SyncState.BACKEND_NAS, folderName, name)) continue
            val lf = localByName[name]
            val agreed = SyncState.agreed(context, SyncState.BACKEND_NAS, folderName, name)
            when {
                SyncState.hasConflict(context, SyncState.BACKEND_NAS, folderName, name) ->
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
            if (SyncState.isExcludedFile(context, SyncState.BACKEND_NAS, folderName, name)) continue
            if (SyncState.hasConflict(context, SyncState.BACKEND_NAS, folderName, name)) continue
            out += SyncPreview.Item(folderName, name, SyncPreview.Action.UPLOAD)
        }
        return out
    }

    private fun previewPlugins(context: Context, api: SmbApi): List<SyncPreview.Item>? {
        val folderName = SyncExtra.FOLDER_PLUGINS
        val remote = api.listFiles(folderName) ?: return emptyList()
        val locals = SyncExtra.pluginLocalFiles(context)
        val out = ArrayList<SyncPreview.Item>()
        for ((name, rf) in remote) {
            if (!syncable(name)) continue
            if (SyncExtra.isExcludedPlugin(context, SyncState.BACKEND_NAS, name)) continue
            val lf = locals[name]
            val agreed = SyncState.agreed(context, SyncState.BACKEND_NAS, folderName, name)
            when {
                SyncState.hasConflict(context, SyncState.BACKEND_NAS, folderName, name) ->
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
            if (SyncExtra.isExcludedPlugin(context, SyncState.BACKEND_NAS, name)) continue
            if (SyncState.hasConflict(context, SyncState.BACKEND_NAS, folderName, name)) continue
            out += SyncPreview.Item(folderName, name, SyncPreview.Action.UPLOAD)
        }
        return out
    }

    private fun previewShots(context: Context, api: SmbApi): List<SyncPreview.Item>? {
        val folderName = SyncExtra.FOLDER_SHOTS
        val remote = api.listFiles(folderName) ?: return emptyList()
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

    /** NAS から受ける（結果は同期の記録へ残す。項目13） */
    private fun download(context: Context, api: SmbApi, folderName: String, name: String, rf: SmbApi.Remote, target: File): Boolean {
        SyncProgress.tick(SyncState.BACKEND_NAS, name)
        val r = downloadInner(context, api, folderName, name, rf, target)
        if (r) runDownCount++
        SyncLog.record(context, SyncState.BACKEND_NAS, SyncLog.KIND_DOWN, folderName, name, r)
        return r
    }

    /**
     * 受け取りの実体。上書きするときは .beforesync の予備を残し、時刻は NAS 側に合わせる
     * （CloudSync と同じ）。照合（項目15）は長さで行い、合わない受け取りは端末側へ
     * 書き込まない。圧縮済みで届いたステート（項目17）は、元の形へ戻してから置く。
     * 続きからの受け取り（項目29）：受けかけの .mgbatmp が残っていて、NAS 側の版の
     * 素性（長さと更新時刻）が前回と一致するときだけ、途中から受ける。途中で切れた
     * 受けかけは消さずに次回へ残す。
     */
    private fun downloadInner(context: Context, api: SmbApi, folderName: String, name: String, rf: SmbApi.Remote, target: File): Boolean {
        val tmp = File(target.parentFile, target.name + ".mgbatmp")
        val p = prefs(context)
        val key = "dl|$folderName|$name"
        val want = "${rf.size}|${rf.modified}"
        var resumeFrom = 0L
        if (rf.size > 0 && tmp.exists() && p.getString(key, null) == want) {
            val len = tmp.length()
            if (len in 1 until rf.size) resumeFrom = len
            else if (len == rf.size) resumeFrom = len // 受け切り済み（下の照合へ進む）
        }
        if (resumeFrom < rf.size) {
            p.edit().putString(key, want).apply()
            if (!api.download(folderName, name, tmp, resumeFrom)) {
                // 受けかけは次回のために残す（何も受けられなかったときだけ片付ける）
                if (tmp.length() == 0L) { tmp.delete(); p.edit().remove(key).apply() }
                return false
            }
        }
        if (rf.size >= 0 && tmp.length() != rf.size) { tmp.delete(); p.edit().remove(key).apply(); return false }
        p.edit().remove(key).apply()
        var incoming = tmp
        if (StateZip.isPacked(tmp)) {
            val plain = File(target.parentFile, target.name + ".mgbatmp2")
            if (!StateZip.unpack(tmp, plain)) { tmp.delete(); plain.delete(); return false }
            tmp.delete()
            incoming = plain
        }
        if (target.exists()) runCatching { target.copyTo(File(target.parentFile, target.name + ".beforesync"), overwrite = true) }
        val moved = runCatching {
            if (incoming.renameTo(target)) true
            else { incoming.copyTo(target, overwrite = true); incoming.delete(); true }
        }.getOrDefault(false)
        if (!moved) { incoming.delete(); return false }
        target.setLastModified(rf.modified)
        return true
    }

    /**
     * 同期の送信 1 件分（項目13・項目15・項目17）。ステートは圧縮した一時ファイルを
     * 送る。照合で送り直しが起きたら、その結果も記録へ残す。サイドカーの送信
     * （項目8の pushDevice）は対象外で、従来どおり api.upload を直接使う。
     */
    private fun uploadOne(context: Context, api: SmbApi, folderName: String, lf: File): Boolean {
        SyncProgress.tick(SyncState.BACKEND_NAS, lf.name)
        val packed = if (folderName == SyncState.FOLDER_STATES && StateZip.isStateName(lf.name)) {
            StateZip.packToTemp(context, lf)
        } else null
        // 上書きされる版を上げた端末（履歴の帰属用。項目31。控えが無ければ null）
        val replacedDevice = SyncMeta.deviceFor(context, SyncMeta.PROVIDER_NAS, folderName, lf.name)
        val stored = packed ?: lf
        val isState = folderName == SyncState.FOLDER_STATES && StateZip.isStateName(lf.name)
        // 大きいステートは、まず差分で送れないか試す（項目46）。差分にしない・
        // 差分が失敗したときは、従来どおり全体を送る
        var usedDelta = false
        var r = if (isState) tryDelta(context, api, folderName, stored, replacedDevice) else null
        if (r == true) usedDelta = true else r = api.upload(folderName, stored, replacedDevice)
        // 保存形のブロック対応表を最新の状態へそろえる（次の差分の土台。失敗は無視）
        if (r && isState) pushBlockMap(context, api, folderName, stored)
        packed?.delete()
        if (api.lastUploadResent) {
            SyncLog.record(context, SyncState.BACKEND_NAS, SyncLog.KIND_VERIFY, folderName, lf.name, r, "resent")
            api.lastUploadResent = false
        }
        if (r) runUpCount++
        SyncLog.record(context, SyncState.BACKEND_NAS, SyncLog.KIND_UP, folderName, lf.name, r, if (usedDelta) "delta" else "")
        return r
    }

    /**
     * 差分転送（項目46）。同期先の現物とブロック対応表があり、変わったブロックが
     * 一部だけのときに、変わったブロックだけを書き込む。戻り値：
     *   true ＝差分で送れた（読み戻して全体のハッシュまで照合済み）
     *   false＝差分を試したが照合に合わなかった（呼び出し側は全体を送り直す）
     *   null ＝差分の条件に合わない（対応表が無い・小さい・変わりすぎ。全体を送る）
     */
    private fun tryDelta(context: Context, api: SmbApi, folderName: String, stored: File, replacedDevice: String?): Boolean? {
        if (stored.length() < StateDelta.MIN_SIZE) return null
        val remote = api.listFiles(folderName) ?: return null
        val rf = remote[stored.name] ?: return null
        if (StateDelta.blockMapName(stored.name) !in remote) return null
        val dir = File(context.cacheDir, "statedelta").apply { mkdirs() }
        val mapFile = File(dir, "base-" + StateDelta.blockMapName(stored.name))
        if (!api.download(folderName, StateDelta.blockMapName(stored.name), mapFile)) return null
        val base = StateDelta.decode(runCatching { mapFile.readBytes() }.getOrDefault(ByteArray(0))) ?: return null
        mapFile.delete()
        // 対応表が同期先の現物と食い違う（長さが違う）ときは土台にできない
        if (base.size != rf.size) return null
        val changed = StateDelta.changedBlocks(base, stored)
        val changedBytes = changed.sumOf { StateDelta.blockLength(stored.length(), it).toLong() }
        if (changedBytes > (stored.length() * StateDelta.MAX_CHANGED_RATIO).toLong()) return null
        // 置き換える前に、現在の版を履歴へ控える（全体送信の [SmbApi.upload] と同じ。項目5）
        api.saveHistoryCopyFor(folderName, stored.name, replacedDevice)
        if (!api.patchBlocks(folderName, stored.name, stored, changed)) return false
        // 読み戻して全体のハッシュを照合する（項目15と同じ考え方）。
        // 合わなければ false を返し、呼び出し側が全体を送り直して正しい形に戻す
        val back = File(dir, "back-" + stored.name)
        val okBack = api.download(folderName, stored.name, back) &&
            back.length() == stored.length() &&
            StateDelta.sha256Hex(back) == StateDelta.sha256Hex(stored)
        back.delete()
        return okBack
    }

    /** 保存形のブロック対応表を同期先へ置く（項目46）。失敗しても同期そのものは止めない */
    private fun pushBlockMap(context: Context, api: SmbApi, folderName: String, stored: File) {
        runCatching {
            val dir = File(context.cacheDir, "statedelta").apply { mkdirs() }
            val f = File(dir, StateDelta.blockMapName(stored.name))
            f.writeBytes(StateDelta.encode(StateDelta.mapFor(stored)))
            f.setLastModified(stored.lastModified())
            api.upload(folderName, f)
        }
    }

    /**
     * 同期先のサイドカーから、そのファイルの更新端末を引いて控えへ入れる（項目8）。
     * サイドカーが無ければ不明として控えを消す。引けた端末名を返す（無ければ null）
     */
    private fun fetchDevice(context: Context, api: SmbApi, folderName: String, name: String, remote: Map<String, SmbApi.Remote>): String? {
        if (SyncMeta.sidecarName(name) !in remote) {
            SyncMeta.clearDevice(context, SyncMeta.PROVIDER_NAS, folderName, name)
            return null
        }
        val tmp = SyncMeta.sidecarTempTarget(context, SyncMeta.PROVIDER_NAS, folderName, name)
        if (!api.download(folderName, SyncMeta.sidecarName(name), tmp)) {
            tmp.delete()
            return SyncMeta.deviceFor(context, SyncMeta.PROVIDER_NAS, folderName, name)
        }
        SyncMeta.consumeSidecarTemp(context, SyncMeta.PROVIDER_NAS, folderName, name)
        return SyncMeta.deviceFor(context, SyncMeta.PROVIDER_NAS, folderName, name)
    }

    /** 上げたファイルのサイドカー（更新端末の記録）も一緒に上げる（項目8）。失敗しても同期そのものは止めない */
    private fun pushDevice(context: Context, api: SmbApi, folderName: String, lf: File) {
        SyncMeta.recordDevice(context, SyncMeta.PROVIDER_NAS, folderName, lf.name, SyncMeta.deviceName(context))
        runCatching {
            val tmp = SyncMeta.writeSidecarTemp(context, SyncMeta.PROVIDER_NAS, folderName, lf.name, lf.lastModified())
            api.upload(folderName, tmp)
        }
    }

    /** 端末側のフォルダ（分類名から。syncInternal と同じ置き場所） */
    private fun localDir(context: Context, folder: String): File = when (folder) {
        "settings" -> File(context.applicationInfo.dataDir, "shared_prefs")
        else -> UserData.dir(context, folder)
    }

    /** 接続を 1 回組み立てて [block] を SmbApi で走らせる（失敗は null。ポップアップは出さない） */
    private fun <T> withApi(context: Context, block: (SmbApi) -> T): T? {
        if (!isConfigured(context)) return null
        val conn = connection(context) ?: return null
        return try {
            NasSmb.withSmbAccess(conn, "") { target, ctx ->
                val api = newApi(context, target, ctx)
                api.openRoot()
                block(api)
            }
        } catch (e: Throwable) {
            val (kind, status) = classify(e)
            logFailure(context, "history", kind, status, e)
            null
        }
    }

    // ---- 接続テスト（項目27）・同期先を見る（項目30）・端末の整理（項目31）・ゲームごとの手動の上げ下げ（項目32） ----

    /**
     * 接続テスト（項目27）：同期先のルートへ小さなテストファイルを書いて、
     * 読み戻して、消す。失敗した段階と実際のエラーを返す（ポップアップは出さない）。
     */
    fun testSyncTarget(context: Context, onDone: (SyncMeta.TestOutcome) -> Unit) {
        val app = context.applicationContext
        executor.execute {
            val outcome = runCatching {
                if (!isConfigured(app)) SyncMeta.TestOutcome(1, "not configured")
                else {
                    val conn = connection(app) ?: return@runCatching SyncMeta.TestOutcome(1, "invalid server")
                    var step = 1
                    var speedBps = -1L
                    var speedFailed = false
                    try {
                        NasSmb.withSmbAccess(conn, "") { target, ctx ->
                            val api = newApi(app, target, ctx)
                            val name = "mgba-sync-test.txt"
                            val content = ("mgba sync test " + System.currentTimeMillis()).toByteArray(Charsets.UTF_8)
                            step = 1
                            api.openRoot()
                            step = 2
                            api.writeRaw("", name, content)
                            step = 3
                            val back = api.readRaw("", name)
                            if (!back.contentEquals(content)) throw IllegalStateException("content mismatch")
                            step = 4
                            if (!api.delete("", name)) throw IllegalStateException("delete failed")
                            step = 0
                            // 本体の確認が済んだら、速度も測る（項目：接続テストで速度も測る）。
                            // 同じ置き場所（同期先のルート。分類フォルダには入れない）へ 4 MiB を
                            // 上げて下げて、両方の時間から出す。計測の失敗はテストの成否にしない。
                            // 計測用のファイルは成功・失敗どちらでも最後に消す。
                            try {
                                val size = 4 * 1024 * 1024
                                val data = ByteArray(size) { (it * 31 % 251).toByte() }
                                val speedName = "mgba-sync-speed.bin"
                                try {
                                    val upStart = System.nanoTime()
                                    api.writeRaw("", speedName, data)
                                    val upNs = System.nanoTime() - upStart
                                    val downStart = System.nanoTime()
                                    val got = api.readRaw("", speedName)
                                    val downNs = System.nanoTime() - downStart
                                    if (got.size == size) {
                                        speedBps = SyncMeta.transferBps(size.toLong(), upNs, downNs)
                                        if (speedBps < 0) speedFailed = true
                                    } else speedFailed = true
                                } finally {
                                    runCatching { api.delete("", speedName) }
                                }
                            } catch (e: Throwable) {
                                speedFailed = true
                            }
                        }
                        SyncMeta.TestOutcome(0, null, speedBps, speedFailed)
                    } catch (e: Throwable) {
                        val (kind, status) = classify(e)
                        SyncMeta.TestOutcome(
                            if (step == 0) 1 else step,
                            kind.name + (status?.let { " / NT 0x" + Integer.toHexString(it) } ?: "") +
                                " / " + (e.message ?: e.javaClass.simpleName)
                        )
                    }
                }
            }.getOrElse { SyncMeta.TestOutcome(1, it.message ?: it.javaClass.simpleName) }
            Handler(Looper.getMainLooper()).post { onDone(outcome) }
        }
    }

    /** 同期先に置かれているファイル 1 件分（項目30。CloudSync.BrowseFile と同じ形） */
    data class BrowseFile(val folder: String, val name: String, val modified: Long, val size: Long)

    /** 同期先の全分類のファイル一覧を裏で取って返す（失敗は null） */
    fun browseFiles(context: Context, onDone: (List<BrowseFile>?) -> Unit) {
        val app = context.applicationContext
        executor.execute {
            val out = runCatching {
                withApi(app) { api ->
                    val all = ArrayList<BrowseFile>()
                    for (folder in SyncState.FOLDERS) {
                        val files = api.listFiles(folder) ?: return@withApi null
                        for ((name, rf) in files) {
                            if (!syncable(name)) continue
                            all += BrowseFile(folder, name, rf.modified, rf.size)
                        }
                    }
                    all
                }
            }.getOrNull()
            Handler(Looper.getMainLooper()).post { onDone(out) }
        }
    }

    /** 同期先のファイル 1 件を消す（項目30。サイドカーと控えも一緒に片付ける） */
    fun browseDelete(context: Context, folder: String, name: String, onDone: (Boolean) -> Unit) {
        val app = context.applicationContext
        executor.execute {
            syncing.set(true)
            SyncLock.lock.lock()
            val ok = try {
                runCatching {
                    val r = withApi(app) { api -> api.delete(folder, name) } ?: false
                    if (r) {
                        runCatching {
                            withApi(app) { api -> api.delete(folder, SyncMeta.sidecarName(name)) }
                        }
                        SyncState.clearAgreed(app, SyncState.BACKEND_NAS, folder, name)
                        SyncMeta.clearDevice(app, SyncMeta.PROVIDER_NAS, folder, name)
                        SyncState.removeConflict(app, SyncState.BACKEND_NAS, folder, name)
                    }
                    r
                }.getOrDefault(false)
            } finally { SyncLock.lock.unlock() }
            syncing.set(false)
            Handler(Looper.getMainLooper()).post { onDone(ok) }
        }
    }

    /**
     * 端末の整理（項目31）：[device] が上げた版の控え（履歴）を消す。
     * 根拠は、控えの横の帰属サイドカー（項目31から付け始めたもの）。
     * 帰属の付いていない古い控えは、どの端末のものか分からないので消さない。
     * いまの版そのもの（現在の共有セーブ）は対象外。戻り値は消した件数（失敗は -1）。
     */
    fun deleteDeviceHistory(context: Context, device: String, onDone: (Int) -> Unit) {
        val app = context.applicationContext
        executor.execute {
            syncing.set(true)
            SyncLock.lock.lock()
            val count = try {
                runCatching {
                    val r = withApi(app) { api ->
                        var deleted = 0
                        for (folder in SyncState.FOLDERS) {
                            val history = api.listHistory(folder) ?: continue
                            for ((name, stamps) in history) {
                                for (stamp in stamps) {
                                    val dated = "$name@$stamp"
                                    val tmp = SyncMeta.sidecarTempTarget(app, SyncMeta.PROVIDER_NAS, "history/$folder", dated)
                                    if (!api.download("history/$folder", SyncMeta.sidecarName(dated), tmp)) { tmp.delete(); continue }
                                    val owner = SyncMeta.parseDevice(runCatching { tmp.readBytes() }.getOrDefault(ByteArray(0)))
                                    tmp.delete()
                                    if (owner != device) continue
                                    if (api.delete("history/$folder", dated)) {
                                        runCatching { api.delete("history/$folder", SyncMeta.sidecarName(dated)) }
                                        deleted++
                                    }
                                }
                            }
                        }
                        deleted
                    }
                    if (r != null) SyncMeta.clearDeviceRecords(app, SyncMeta.PROVIDER_NAS, device)
                    r ?: -1
                }.getOrDefault(-1)
            } finally { SyncLock.lock.unlock() }
            syncing.set(false)
            Handler(Looper.getMainLooper()).post { onDone(count) }
        }
    }

    /**
     * ゲームごとの手動の上げ下げ（項目32。CloudSync と同じ規則）：
     * そのゲームのファイルだけを対象に、分類の切替（項目4）が切の分類は触らない。
     * 受けるとき、未解決の競合があるファイルと、上書き保護（項目22）のファイルは
     * 上書きしない。戻り値は移した件数（失敗は -1、対象が無ければ 0）。
     */
    fun syncGameNow(context: Context, store: RomStore, romName: String, upload: Boolean, onDone: (Int) -> Unit) {
        val app = context.applicationContext
        executor.execute {
            syncing.set(true)
            SyncLock.lock.lock()
            val count = try {
                runCatching { syncGameInternal(app, store, romName, upload) }.getOrDefault(-1)
            } finally { SyncLock.lock.unlock() }
            syncing.set(false)
            Handler(Looper.getMainLooper()).post { onDone(count) }
        }
    }

    private fun syncGameInternal(context: Context, store: RomStore, romName: String, upload: Boolean): Int {
        if (!isConfigured(context)) return -1
        val ex = SyncState.Exclusion(store.saveKey(romName), GameConfig.gamePrefsName(store, romName))
        val result = withApi(context) { api ->
            var count = 0
            var failed = false
            // 順番は同期本体と同じ（項目28）：セーブ → 設定 → ステート
            for (folder in listOf(SyncState.FOLDER_SAVES, SyncState.FOLDER_SETTINGS, SyncState.FOLDER_STATES)) {
                if (!syncCategory(context, folder)) continue
                if (!api.ensureDir(folder)) { failed = true; continue }
                val remote = api.listFiles(folder)
                if (remote == null) { failed = true; continue }
                val dir = localDir(context, folder)
                if (!dir.exists()) dir.mkdirs()
                if (upload) {
                    val locals = (dir.listFiles() ?: emptyArray()).filter {
                        it.isFile && syncable(it.name) && SyncState.belongsToGame(folder, it.name, ex)
                    }
                    for (lf in locals) {
                        val r = uploadOne(context, api, folder, lf)
                        if (r) {
                            count++
                            SyncState.setAgreed(context, SyncState.BACKEND_NAS, folder, lf.name, lf.lastModified())
                            pushDevice(context, api, folder, lf)
                        } else failed = true
                    }
                } else {
                    for ((name, rf) in remote) {
                        if (!syncable(name) || !SyncState.belongsToGame(folder, name, ex)) continue
                        if (SyncState.hasConflict(context, SyncState.BACKEND_NAS, folder, name)) continue
                        // 上書き保護（項目22）が付いたファイルは、手動の下げでも上書きしない
                        if (SyncExtra.isProtectedFile(context, folder, name)) continue
                        val r = download(context, api, folder, name, rf, File(dir, name))
                        if (r) {
                            count++
                            SyncState.setAgreed(context, SyncState.BACKEND_NAS, folder, name, rf.modified)
                            fetchDevice(context, api, folder, name, remote)
                        } else failed = true
                    }
                }
            }
            if (failed && count == 0) -1 else count
        }
        return result ?: -1
    }

    // ---- 競合の解決と、版の履歴（項目1・項目5。CloudSync と同じ形） ----

    fun resolveConflict(context: Context, conflict: SyncState.Conflict, keepLocal: Boolean, onDone: (Boolean) -> Unit) {
        val app = context.applicationContext
        executor.execute {
            syncing.set(true)
            SyncLock.lock.lock()
            val ok = try {
                runCatching { resolveConflictInternal(app, conflict, keepLocal) }.getOrDefault(false)
            } finally { SyncLock.lock.unlock() }
            syncing.set(false)
            Handler(Looper.getMainLooper()).post { onDone(ok) }
        }
    }

    private fun resolveConflictInternal(context: Context, conflict: SyncState.Conflict, keepLocal: Boolean): Boolean {
        val dir = localDir(context, conflict.folder)
        val lf = File(dir, conflict.name).takeIf { it.isFile }
        val result = withApi(context) { api ->
            val remote = api.listFiles(conflict.folder) ?: return@withApi false
            val rf = remote[conflict.name]
            when {
                keepLocal && lf != null -> {
                    val r = uploadOne(context, api, conflict.folder, lf)
                    if (r) SyncState.setAgreed(context, SyncState.BACKEND_NAS, conflict.folder, conflict.name, lf.lastModified())
                    r
                }
                !keepLocal && rf != null -> {
                    val r = download(context, api, conflict.folder, conflict.name, rf, File(dir, conflict.name))
                    if (r) SyncState.setAgreed(context, SyncState.BACKEND_NAS, conflict.folder, conflict.name, rf.modified)
                    r
                }
                // 選んだ側が消えている：残っている側へそろえる（無ければ控えを片付けるだけ）
                lf == null && rf != null -> {
                    val r = download(context, api, conflict.folder, conflict.name, rf, File(dir, conflict.name))
                    if (r) SyncState.setAgreed(context, SyncState.BACKEND_NAS, conflict.folder, conflict.name, rf.modified)
                    r
                }
                rf == null && lf != null -> {
                    val r = uploadOne(context, api, conflict.folder, lf)
                    if (r) SyncState.setAgreed(context, SyncState.BACKEND_NAS, conflict.folder, conflict.name, lf.lastModified())
                    r
                }
                else -> true
            }
        } ?: false
        if (result) SyncState.removeConflict(context, SyncState.BACKEND_NAS, conflict.folder, conflict.name)
        return result
    }

    /** 履歴の対象ファイル（設定画面の「前の版に戻す」用。CloudSync と同じ形） */
    data class HistoryFile(val name: String, val modified: Long)

    /** 版 1 件分（[id] は控えの日時の印） */
    data class HistoryVersion(val id: String, val modified: Long, val size: Long)

    /** 控えの日時の印から時刻へ戻す（印は "yyyyMMdd-HHmmss" の 15 文字＋衝突時の連番） */
    private fun parseStamp(stamp: String): Long =
        runCatching {
            java.text.SimpleDateFormat("yyyyMMdd-HHmmss", java.util.Locale.US)
                .parse(stamp.take(15))?.time
        }.getOrNull() ?: 0L

    /** 履歴のあるファイルの一覧を裏で取って返す（失敗は null） */
    /** 行き場のないファイル 1 件（項目39） */
    data class OrphanFile(val folder: String, val name: String, val modified: Long, val size: Long)

    /**
     * 行き場のないセーブ・ステートの一覧（項目39）：NAS 側にあるのに、
     * そのゲームがこの端末に無いもの。フォルダは作らない（listFiles で
     * 見るだけ）ので、この一覧表示が同期先を変えることは無い。
     * 取れなければ null（画面側は「取得できませんでした」）。
     */
    fun orphans(context: Context, onDone: (List<OrphanFile>?) -> Unit) {
        val app = context.applicationContext
        executor.execute {
            val out = runCatching {
                if (!isConfigured(app)) null
                else {
                    val conn = connection(app)
                    if (conn == null) null
                    else NasSmb.withSmbAccess(conn, "") { target, ctx ->
                        val api = newApi(app, target, ctx)
                        api.openRoot()
                        val store = RomStore(app)
                        val keys = store.listRoms().map { store.saveKey(it.name) }
                        val found = ArrayList<OrphanFile>()
                        var failed = false
                        for (folder in listOf(SyncState.FOLDER_SAVES, SyncState.FOLDER_STATES)) {
                            val list = api.listFiles(folder)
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
                    if (!isConfigured(app)) false
                    else {
                        val conn = connection(app) ?: return@runCatching false
                        NasSmb.withSmbAccess(conn, "") { target, ctx ->
                            val api = newApi(app, target, ctx)
                            api.openRoot()
                            val r = api.delete(folder, name)
                            if (r) {
                                runCatching { api.delete(folder, SyncMeta.sidecarName(name)) }
                                SyncState.clearAgreed(app, SyncState.BACKEND_NAS, folder, name)
                                SyncState.clearDiverged(app, SyncState.BACKEND_NAS, folder, name)
                                SyncState.removeConflict(app, SyncState.BACKEND_NAS, folder, name)
                                SyncMeta.clearDevice(app, SyncMeta.PROVIDER_NAS, folder, name)
                            }
                            r
                        } ?: false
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
                withApi(app) { api ->
                    val history = api.listHistory(folder) ?: return@withApi null
                    val current = api.listFiles(folder)
                    history.keys.map { name -> HistoryFile(name, current?.get(name)?.modified ?: 0L) }
                        .sortedBy { it.name }
                }
            }.getOrNull()
            Handler(Looper.getMainLooper()).post { onDone(out) }
        }
    }

    /** 1 ファイルの版（控え）の一覧を裏で取って返す（失敗は null） */
    fun historyVersions(context: Context, folder: String, name: String, onDone: (List<HistoryVersion>?) -> Unit) {
        val app = context.applicationContext
        executor.execute {
            val out = runCatching {
                withApi(app) { api ->
                    val stamps = api.listHistory(folder)?.get(name) ?: return@withApi null
                    stamps.map { stamp ->
                        HistoryVersion(stamp, parseStamp(stamp), api.historySize(folder, "$name@$stamp") ?: -1L)
                    }
                }
            }.getOrNull()
            Handler(Looper.getMainLooper()).post { onDone(out) }
        }
    }

    /**
     * 指定した控えの版へ端末側のファイルを戻す（CloudSync の restoreHistory と同じ規則：
     * 今の端末側は .beforesync に残し、戻したファイルの時刻は「いま」に寄せて
     * 次の同期で同期先へ送られるようにする）。
     */
    fun restoreHistory(context: Context, folder: String, name: String, versionId: String, onDone: (Boolean) -> Unit) {
        val app = context.applicationContext
        executor.execute {
            syncing.set(true)
            SyncLock.lock.lock()
            val ok = try {
                runCatching { restoreHistoryInternal(app, folder, name, versionId) }.getOrDefault(false)
            } finally { SyncLock.lock.unlock() }
            syncing.set(false)
            Handler(Looper.getMainLooper()).post { onDone(ok) }
        }
    }

    private fun restoreHistoryInternal(context: Context, folder: String, name: String, versionId: String): Boolean {
        val dir = localDir(context, folder)
        if (!dir.exists()) dir.mkdirs()
        val target = File(dir, name)
        val tmp = File(dir, name + ".mgbatmp")
        val result = withApi(context) { api ->
            val dated = "$name@$versionId"
            val size = api.historySize(folder, dated) ?: return@withApi false
            if (!api.download("history/$folder", dated, tmp)) { tmp.delete(); return@withApi false }
            if (size >= 0 && tmp.length() != size) { tmp.delete(); return@withApi false }
            // 控えの中身は同期先の形（ステートは圧縮済みのことがある。項目17）なので、戻す前に元の形へ
            var incoming = tmp
            if (StateZip.isPacked(tmp)) {
                val plain = File(dir, name + ".mgbatmp2")
                if (!StateZip.unpack(tmp, plain)) { tmp.delete(); plain.delete(); return@withApi false }
                tmp.delete()
                incoming = plain
            }
            val remoteModified = api.listFiles(folder)?.get(name)?.modified ?: 0L
            if (target.exists()) runCatching { target.copyTo(File(dir, name + ".beforesync"), overwrite = true) }
            val moved = runCatching {
                if (incoming.renameTo(target)) true
                else { incoming.copyTo(target, overwrite = true); incoming.delete(); true }
            }.getOrDefault(false)
            if (!moved) { incoming.delete(); return@withApi false }
            target.setLastModified(maxOf(System.currentTimeMillis(), remoteModified + TOLERANCE_MS + 1000L))
            true
        } ?: false
        if (result) SyncState.removeConflict(context, SyncState.BACKEND_NAS, folder, name)
        return result
    }

    // ---- 初回の復元（項目11。CloudSync と同じ形） ----

    /**
     * 初回の案内からの復元：NAS 側の内容をまとめて端末へ受ける（送りはしない）。
     * 分類の切替（項目4）が切の分類と、外す指定（項目7）のファイルは触らない。
     * 手動の操作なので、タイミング（項目9）と Wi-Fi のみ（項目10）の制限は受けない。
     */
    fun restoreAll(context: Context, onProgress: ((SyncMeta.RestoreProgress) -> Unit)? = null, onDone: (SyncMeta.RestoreResult) -> Unit) {
        val app = context.applicationContext
        executor.execute {
            syncing.set(true)
            SyncLock.lock.lock()
            val result = try {
                runCatching { restoreAllInternal(app, onProgress) }.getOrElse { e ->
                    val (kind, status) = classify(e)
                    logFailure(app, "restore", kind, status, e)
                    SyncMeta.RestoreResult(false, 0, 0)
                }
            } finally { SyncLock.lock.unlock() }
            syncing.set(false)
            Handler(Looper.getMainLooper()).post { onDone(result) }
        }
    }

    private fun restoreAllInternal(context: Context, onProgress: ((SyncMeta.RestoreProgress) -> Unit)?): SyncMeta.RestoreResult {
        if (!isConfigured(context)) { setStatus(context, STATUS_FAILED); return SyncMeta.RestoreResult(false, 0, 0) }
        val conn = connection(context) ?: run { setStatus(context, STATUS_FAILED); return SyncMeta.RestoreResult(false, 0, 0) }
        var files = 0
        var bytes = 0L
        val ok = NasSmb.withSmbAccess(conn, "") { target, ctx ->
            val api = newApi(context, target, ctx)
            api.openRoot()
            // 先に全分類の一覧を取り、受ける対象（分類の切替・外す指定・サイドカーを除く）を数える
            val jobs = ArrayList<Triple<String, String, SmbApi.Remote>>()
            val remotes = HashMap<String, Map<String, SmbApi.Remote>>()
            for (folder in SyncState.FOLDERS) {
                if (!syncCategory(context, folder)) continue
                if (!api.ensureDir(folder)) return@withSmbAccess false
                val remote = api.listFiles(folder) ?: return@withSmbAccess false
                remotes[folder] = remote
                for ((name, rf) in remote) {
                    if (!syncable(name)) continue
                    if (folder == SyncState.FOLDER_SETTINGS && !(name.startsWith("game_") && name.endsWith(".xml"))) continue
                    if (SyncState.isExcludedFile(context, SyncState.BACKEND_NAS, folder, name)) continue
                    jobs += Triple(folder, name, rf)
                }
            }
            var done = 0
            var allOk = true
            for ((folder, name, rf) in jobs) {
                val dir = localDir(context, folder)
                if (!dir.exists()) dir.mkdirs()
                val r = download(context, api, folder, name, rf, File(dir, name))
                done++
                if (r) {
                    files++
                    bytes += File(dir, name).length()
                    SyncState.setAgreed(context, SyncState.BACKEND_NAS, folder, name, rf.modified)
                    fetchDevice(context, api, folder, name, remotes[folder] ?: emptyMap())
                } else allOk = false
                onProgress?.let { cb ->
                    val p = SyncMeta.RestoreProgress(done, jobs.size)
                    Handler(Looper.getMainLooper()).post { cb(p) }
                }
            }
            allOk
        }
        if (ok) {
            prefs(context).edit().putLong(KEY_LAST_SYNC, System.currentTimeMillis()).putInt(KEY_STATUS, STATUS_OK).apply()
        } else setStatus(context, STATUS_FAILED)
        return SyncMeta.RestoreResult(ok, files, bytes)
    }

    // ---- NAS 側の読み書き（1 回の接続の中で使う） ----

    private class SmbApi(
        private val target: NasSmbConnection,
        private val ctx: CIFSContext,
        private val rootPath: String
    ) {
        data class Remote(val modified: Long, val size: Long)

        /** 直近の [upload] で、照合に失敗して送り直しが起きたかどうか（項目15。呼び出し側が記録用に読み、戻す） */
        var lastUploadResent: Boolean = false

        /** 版の保持数（項目33。NasSync が設定から差し込む。既定は従来の固定値） */
        var historyKeepCount: Int = 10

        /** 続きから送るための控え置き場（項目29。NasSync が差し込む。無ければ再開はしない） */
        var resumePrefs: android.content.SharedPreferences? = null

        private fun childPath(sub: String, name: String? = null): String =
            listOf(rootPath, sub, name).filterNot { it.isNullOrBlank() }.joinToString("/")

        /**
         * ルートの階層をたどってフォルダを用意する（項目48：開発版の階層名など、
         * 途中の階層が無いとき用。共有そのものの階層は存在するので作られない）
         */
        fun ensureRootPath(): Boolean = runCatching {
            var cur = ""
            for (part in rootPath.split('/')) {
                if (part.isEmpty()) continue
                cur = if (cur.isEmpty()) part else "$cur/$part"
                NasSmb.smbFile(target, ctx, cur, directory = true).use { d ->
                    if (!d.exists()) d.mkdir()
                }
            }
            true
        }.getOrDefault(false)

        /** 同期のルートを開く。サーバー側のエラー（認証・見つからない等）はそのまま投げる */
        fun openRoot() {
            NasSmb.smbFile(target, ctx, rootPath, directory = true).use { root ->
                root.listFiles() // 開けることの確認（中身は使わない）
            }
        }

        /**
         * 同期先の空き（項目38）：共有の空き容量（jcifs の getDiskFreeSpace）。
         * 取れない・0 以下のサーバーでは null（呼び出し側は確認を省く）。
         */
        fun freeSpaceBytes(): Long? = runCatching {
            NasSmb.smbFile(target, ctx, rootPath, directory = true).use { root ->
                root.diskFreeSpace.takeIf { it > 0L }
            }
        }.getOrNull()

        /** フォルダを作る（あれば何もしない） */
        fun ensureDir(sub: String): Boolean = runCatching {
            NasSmb.smbFile(target, ctx, childPath(sub), directory = true).use { dir ->
                if (!dir.exists()) dir.mkdir()
                true
            }
        }.getOrDefault(false)

        /** フォルダの中のファイル一覧（名前 → 情報）。フォルダは含めない（CloudSync と同じ） */
        fun listFiles(sub: String): Map<String, Remote>? = runCatching {
            NasSmb.smbFile(target, ctx, childPath(sub), directory = true).use { dir ->
                val out = LinkedHashMap<String, Remote>()
                for (child in dir.listFiles().orEmpty()) {
                    child.use { f ->
                        val name = f.name.trimEnd('/')
                        if (name.isBlank() || f.isDirectory) return@use
                        out[name] = Remote(
                            runCatching { f.lastModified() }.getOrDefault(0L),
                            runCatching { f.length() }.getOrDefault(-1L)
                        )
                    }
                }
                out
            }
        }.getOrNull()

        /** NAS から受ける（少しずつ流す。Duo の転送と同じ 1 MiB バッファ） */
        fun download(sub: String, name: String, out: File): Boolean = download(sub, name, out, 0L)

        /**
         * 続きから受ける（項目29）。[skipBytes] が正なら、読みをそこまで飛ばして
         * [out] へ付け足す。飛ばせなかったときは最初から受け直す。
         * 途中で失敗したら、受けた分は [out] に残る（呼び出し側が次回へ持ち越す）。
         */
        fun download(sub: String, name: String, out: File, skipBytes: Long): Boolean = runCatching {
            NasSmb.smbFile(target, ctx, childPath(sub, name), directory = false).use { src ->
                src.inputStream.use { input ->
                    var append = false
                    if (skipBytes > 0L) {
                        val skipped = runCatching { input.skip(skipBytes) }.getOrDefault(0L)
                        append = skipped == skipBytes
                    }
                    java.io.FileOutputStream(out, append).use { output ->
                        val buf = ByteArray(NasSmb.TRANSFER_BUFFER_BYTES)
                        while (true) {
                            val n = input.read(buf)
                            if (n < 0) break
                            output.write(buf, 0, n)
                        }
                    }
                }
                true
            }
        }.getOrDefault(false)

        /** サーバーの時計の探り（項目34）：ルートへ小さなファイルを作り、サーバーが付けた更新時刻を読んで消す。取れなければ null */
        fun serverTimeProbe(): Long? = runCatching {
            val name = ".mgba-clock-probe"
            val t = NasSmb.smbFile(target, ctx, childPath("", name), directory = false).use { f ->
                f.outputStream.use { it.write(1) }
                runCatching { f.lastModified() }.getOrDefault(0L)
            }
            runCatching {
                NasSmb.smbFile(target, ctx, childPath("", name), directory = false).use { it.delete() }
            }
            t.takeIf { it > 0L }
        }.getOrNull()

        /** 小さなファイルの書き込み（接続テスト用。項目27）。失敗は例外で伝える */
        fun writeRaw(sub: String, name: String, bytes: ByteArray) {
            NasSmb.smbFile(target, ctx, childPath(sub, name), directory = false).use { f ->
                f.outputStream.use { it.write(bytes) }
            }
        }

        /** 小さなファイルの読み戻し（接続テスト用。項目27）。失敗は例外で伝える */
        fun readRaw(sub: String, name: String): ByteArray {
            NasSmb.smbFile(target, ctx, childPath(sub, name), directory = false).use { f ->
                return f.inputStream.use { it.readBytes() }
            }
        }

        /** ファイルを消す（削除の伝播・項目12。無ければ何もしない） */
        fun delete(sub: String, name: String): Boolean = runCatching {
            NasSmb.smbFile(target, ctx, childPath(sub, name), directory = false).use { f ->
                if (runCatching { f.exists() }.getOrDefault(false)) f.delete()
                true
            }
        }.getOrDefault(false)

        /** ファイルの名前だけを付け替える（項目43） */
        fun rename(sub: String, oldName: String, newName: String): Boolean = runCatching {
            NasSmb.smbFile(target, ctx, childPath(sub, oldName), directory = false).use { src ->
                NasSmb.smbFile(target, ctx, childPath(sub, newName), directory = false).use { dst ->
                    src.renameTo(dst)
                    true
                }
            }
        }.getOrDefault(false)

        /**
         * NAS へ送る（項目29：途中で切れても続きから送れる形）。
         * まず「元の名前.mgbatmp」へ送り、長さが合ってから本体の名前へ付け替える。
         * 本体へ直接書くと、途中で切れたときに新しい時刻の欠けたファイルが残り、
         * 次の同期で「向こうが新しい」と誤認して受けてしまうため（付け替え方式なら
         * 本体は常に完全な版だけになる。.mgbatmp は同期の対象外の名前）。
         * 送りかけが残っていて、送る版の素性（長さと更新時刻）が前回と一致するとき
         * だけ、続きから送る。付け替えの直前に、NAS 側の更新時刻へ端末の更新時刻を
         * そのまま書く（CloudSync の規則）。
         * [replacedDevice] は、上書きされる版を上げた端末（履歴の帰属用。項目31）。
         */
        fun upload(sub: String, file: File, replacedDevice: String? = null): Boolean {
            // 上書きになる版は、先に履歴へ控えを残す（項目5。新しいファイルでは何もしない。
            // 控えの失敗で同期そのものは止めない）
            val replacing = NasSmb.smbFile(target, ctx, childPath(sub, file.name), directory = false).use {
                runCatching { it.exists() }.getOrDefault(false)
            }
            // 端末名のサイドカー（項目8）とブロック対応表（項目46）は履歴の対象にしない（履歴の一覧へ出さないため）
            if (replacing && !SyncMeta.isSidecar(file.name) && !SyncMeta.isBlockMap(file.name)) {
                NasSmb.smbFile(target, ctx, childPath(sub, file.name), directory = false).use { src ->
                    saveHistoryCopy(sub, file.name, src, replacedDevice)
                }
            }
            val tmpName = file.name + ".mgbatmp"
            val key = "up|$sub|${file.name}"
            val want = "${file.length()}|${file.lastModified()}"
            val rp = resumePrefs
            return runCatching {
                val tmpLen = NasSmb.smbFile(target, ctx, childPath(sub, tmpName), directory = false).use {
                    if (runCatching { it.exists() }.getOrDefault(false)) runCatching { it.length() }.getOrDefault(0L) else 0L
                }
                var offset = 0L
                if (rp != null && rp.getString(key, null) == want && tmpLen in 1..file.length()) {
                    offset = tmpLen // 同じ版の送りかけ：続きから送る
                } else if (tmpLen > 0L && tmpLen < file.length()) {
                    lastUploadResent = true // 使えない送りかけがあった：最初から送り直す
                }
                if (offset < file.length()) {
                    rp?.edit()?.putString(key, want)?.apply()
                    NasSmb.smbFile(target, ctx, childPath(sub, tmpName), directory = false).use { dst ->
                        val out = if (offset > 0L) jcifs.smb.SmbFileOutputStream(dst, true) else dst.outputStream
                        out.use { output ->
                            java.io.RandomAccessFile(file, "r").use { raf ->
                                raf.seek(offset)
                                val buf = ByteArray(NasSmb.TRANSFER_BUFFER_BYTES)
                                var left = file.length() - offset
                                while (left > 0) {
                                    val n = raf.read(buf, 0, minOf(buf.size.toLong(), left).toInt())
                                    if (n < 0) break
                                    output.write(buf, 0, n)
                                    left -= n
                                }
                            }
                        }
                    }
                }
                // 送り切れたか、長さで照合する（合わなければ送りかけを残して失敗にする）
                val stored = NasSmb.smbFile(target, ctx, childPath(sub, tmpName), directory = false).use {
                    runCatching { it.length() }.getOrDefault(-1L)
                }
                if (stored != file.length()) return@runCatching false
                // 付け替え（時刻は端末の更新時刻へ合わせてから）
                val dest = NasSmb.smbFile(target, ctx, childPath(sub, file.name), directory = false)
                NasSmb.smbFile(target, ctx, childPath(sub, tmpName), directory = false).use { tmp ->
                    runCatching { tmp.setLastModified(file.lastModified()) }
                    if (runCatching { dest.exists() }.getOrDefault(false)) runCatching { dest.delete() }
                    tmp.renameTo(dest)
                }
                val placed = runCatching { dest.exists() && dest.length() == file.length() }.getOrDefault(false)
                if (!placed) return@runCatching false
                rp?.edit()?.remove(key)?.apply()
                true
            }.getOrDefault(false)
        }

        // ---- 差分転送（項目46） ----

        /**
         * [file] の変わったブロックだけを、同期先の [name] へ位置を指定して書き込む。
         * 書き終わりに長さを [file] にそろえ、更新時刻も端末側に合わせる（[upload] と同じ）。
         * 呼び出し側は、書き込みのあと読み戻して全体のハッシュを照合すること
         * （合わなければ通常の [upload] で送り直す前提）。
         */
        fun patchBlocks(sub: String, name: String, file: File, changed: List<Int>): Boolean = runCatching {
            val smb = NasSmb.smbFile(target, ctx, childPath(sub, name), directory = false)
            val raf = SmbRandomAccessFile(smb, "rw")
            try {
                for (idx in changed) {
                    val bytes = StateDelta.readBlock(file, idx)
                    if (bytes.isEmpty()) continue
                    raf.seek(idx.toLong() * StateDelta.BLOCK_SIZE)
                    raf.write(bytes)
                }
                raf.setLength(file.length())
            } finally {
                runCatching { raf.close() }
            }
            NasSmb.smbFile(target, ctx, childPath(sub, name), directory = false).use { f ->
                runCatching { f.setLastModified(file.lastModified()) }
            }
            true
        }.getOrDefault(false)

        /** 差分で置き換える前に、現在の版を履歴へ控える（項目5。[upload] の中と同じ扱い） */
        fun saveHistoryCopyFor(sub: String, name: String, device: String? = null) {
            runCatching {
                NasSmb.smbFile(target, ctx, childPath(sub, name), directory = false).use { src ->
                    if (runCatching { src.exists() }.getOrDefault(false)) saveHistoryCopy(sub, name, src, device)
                }
            }
        }

        // ---- 版の履歴（項目5：NAS 側にはリビジョンの仕組みが無いので、日時付きの控えを置く） ----

        private fun historyStamp(): String =
            java.text.SimpleDateFormat("yyyyMMdd-HHmmss", java.util.Locale.US).format(java.util.Date())

        /** 履歴置き場（ルートの下の history/<分類>）を用意する */
        private fun ensureHistoryDir(sub: String): Boolean = runCatching {
            NasSmb.smbFile(target, ctx, childPath("history"), directory = true).use { h ->
                if (!h.exists()) h.mkdir()
            }
            NasSmb.smbFile(target, ctx, childPath("history", sub), directory = true).use { d ->
                if (!d.exists()) d.mkdir()
            }
            true
        }.getOrDefault(false)

        /**
         * [src] の中身を「元の名前@日時」の控えとして履歴へ写す。失敗は呼び出し側へ伝えない。
         * [device] が分かれば、その控えの横にサイドカー（項目8と同じ形式）で
         * 「どの端末が上げた版か」を残す（項目31の整理の根拠。分からなければ付けない）
         */
        fun saveHistoryCopy(sub: String, name: String, src: SmbFile, device: String? = null) {
            runCatching {
                if (!ensureHistoryDir(sub)) return
                val base = name + "@" + historyStamp()
                var dated = base
                var n = 2
                while (NasSmb.smbFile(target, ctx, childPath("history", sub) + "/" + dated, directory = false)
                        .use { runCatching { it.exists() }.getOrDefault(false) }
                ) {
                    dated = base + "-" + n
                    n++
                }
                NasSmb.smbFile(target, ctx, childPath("history", sub) + "/" + dated, directory = false).use { dst ->
                    src.copyTo(dst)
                }
                if (device != null) {
                    runCatching {
                        val modified = runCatching { src.lastModified() }.getOrDefault(0L)
                        NasSmb.smbFile(target, ctx, childPath("history", sub) + "/" + SyncMeta.sidecarName(dated), directory = false).use { sc ->
                            sc.outputStream.use { it.write(SyncMeta.sidecarBytes(device, modified)) }
                        }
                    }
                }
                pruneHistory(sub, name)
            }
        }

        /** 控えを新しい順に保持数（項目33）だけ残し、古いものを消す（帰属のサイドカーも一緒に） */
        private fun pruneHistory(sub: String, name: String) {
            runCatching {
                val all = listHistory(sub)?.get(name) ?: return
                for (stamp in all.drop(historyKeepCount)) {
                    runCatching {
                        NasSmb.smbFile(target, ctx, childPath("history", sub) + "/" + SyncMeta.sidecarName(name + "@" + stamp), directory = false)
                            .use { if (runCatching { it.exists() }.getOrDefault(false)) it.delete() }
                    }
                    runCatching {
                        NasSmb.smbFile(target, ctx, childPath("history", sub) + "/" + name + "@" + stamp, directory = false)
                            .use { it.delete() }
                    }
                }
            }
        }

        /** 履歴の一覧：元のファイル名 → 日時の控え（新しい順）。履歴置き場が無ければ空 */
        fun listHistory(sub: String): Map<String, List<String>>? = runCatching {
            NasSmb.smbFile(target, ctx, childPath("history", sub), directory = true).use { dir ->
                if (!runCatching { dir.exists() }.getOrDefault(false)) return@use emptyMap<String, List<String>>()
                val out = LinkedHashMap<String, MutableList<String>>()
                for (child in dir.listFiles().orEmpty()) {
                    child.use { f ->
                        val fn = f.name.trimEnd('/')
                        if (fn.isBlank() || f.isDirectory) return@use
                        if (SyncMeta.isSidecar(fn)) return@use // 帰属のサイドカー（項目31）は版として数えない
                        val at = fn.lastIndexOf('@')
                        if (at <= 0) return@use
                        out.getOrPut(fn.substring(0, at)) { ArrayList() } += fn.substring(at + 1)
                    }
                }
                out.mapValues { it.value.sortedDescending() }
            }
        }.getOrNull()

        /** 控え 1 件の大きさ（戻す前の照合用）。無ければ null */
        fun historySize(sub: String, datedName: String): Long? = runCatching {
            NasSmb.smbFile(target, ctx, childPath("history", sub) + "/" + datedName, directory = false).use { f ->
                if (!runCatching { f.exists() }.getOrDefault(false)) null
                else runCatching { f.length() }.getOrDefault(-1L)
            }
        }.getOrNull()
    }

    // ---- 失敗の分類と記録 ----

    private val NOT_FOUND_STATUSES = setOf(
        0xC0000033.toInt(), // OBJECT_NAME_INVALID
        0xC0000034.toInt(), // OBJECT_NAME_NOT_FOUND
        0xC0000035.toInt(), // OBJECT_PATH_NOT_FOUND
        0xC00000CC.toInt()  // BAD_NETWORK_NAME（共有が無い）
    )

    /** 失敗を表示用の種類に分ける。パスワードは絶対に含めない */
    fun classify(e: Throwable): Pair<FailureKind, Int?> {
        val status = NasSmb.ntStatusOf(e)
        if (e is NasSmb.SmbAuthenticationRequiredException || NasSmb.isAuthFailure(e)) {
            return FailureKind.AUTH to status
        }
        if (status != null && status in NOT_FOUND_STATUSES) return FailureKind.NOT_FOUND to status
        var current: Throwable? = e
        var notFound = false
        var unreachable = false
        repeat(10) {
            val problem = current ?: return@repeat
            if (problem is java.net.UnknownHostException || problem is java.net.ConnectException ||
                problem is java.net.NoRouteToHostException || problem is java.net.SocketTimeoutException
            ) unreachable = true
            val message = problem.message.orEmpty().lowercase(java.util.Locale.ROOT)
            if ("cannot be found" in message || "could not be found" in message || "no such file" in message ||
                "name not found" in message || "bad network name" in message
            ) notFound = true
            if ("failed to connect" in message || "connection refused" in message || "connection timed out" in message ||
                "connect timed out" in message || "no route to host" in message || "unknown host" in message ||
                "host unreachable" in message || "network is unreachable" in message || "econnrefused" in message ||
                "etimedout" in message || "ehostunreach" in message
            ) unreachable = true
            current = problem.cause
        }
        if (notFound) return FailureKind.NOT_FOUND to status
        if (unreachable) return FailureKind.UNREACHABLE to status
        return FailureKind.OTHER to status
    }

    /** 失敗を記録する（logcat と記録ファイル。パスワード・接続情報の詳細は出さない。記録ファイルは 1 日 1 回まで） */
    private fun logFailure(context: Context, what: String, kind: FailureKind, ntStatus: Int?, e: Throwable) {
        val msg = "NAS 同期（$what）に失敗しました: 種類 $kind" +
            (ntStatus?.let { " / NT ステータス 0x" + Integer.toHexString(it) } ?: "") +
            " / " + (e.message ?: e.javaClass.simpleName)
        Log.e("mGBA", msg)
        val p = prefs(context)
        if (System.currentTimeMillis() - p.getLong(KEY_LAST_FAIL_LOG, 0L) > 24 * 60 * 60 * 1000L) {
            p.edit().putLong(KEY_LAST_FAIL_LOG, System.currentTimeMillis()).apply()
            runCatching { CrashLog.write(context, "nassync", msg) }
        }
    }
}
