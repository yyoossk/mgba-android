package com.mgba.emulator

import android.content.Context
import android.content.SharedPreferences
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

    // OS 復元で届いた型違いの保存値でも落ちない読み（型違い時は既定値。正規データでは通常の getter と同じ）
    private fun android.content.SharedPreferences.safeString(key: String): String? =
        runCatching { getString(key, null) }.getOrNull()
    private fun android.content.SharedPreferences.safeBoolean(key: String, def: Boolean): Boolean =
        runCatching { getBoolean(key, def) }.getOrDefault(def)
    private fun android.content.SharedPreferences.safeInt(key: String, def: Int): Int =
        runCatching { getInt(key, def) }.getOrDefault(def)
    private fun android.content.SharedPreferences.safeLong(key: String, def: Long): Long =
        runCatching { getLong(key, def) }.getOrDefault(def)
    private fun settings(context: Context) = GameConfig.globalPrefs(context)

    // ---- 設定の読み書き ----

    fun server(context: Context): String = settings(context).safeString("nasServer")?.trim().orEmpty()

    fun remotePath(context: Context): String =
        settings(context).safeString("nasPath")?.trim()?.replace('\\', '/')?.trim('/').orEmpty()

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

    // 保存値の型が違うと SharedPreferences の getter は ClassCastException で落ちるので、
    // サーバー一覧の読みは全てここを通す（KeyMap.readStringSet と同じ考え方）。
    // 集合そのものの型違いは runCatching で空集合に倒し、要素の型違いは文字列だけに
    // 絞る（正規の集合＝全要素が文字列なら中身はそのまま）
    private fun readServers(p: SharedPreferences): Set<String> =
        runCatching { p.getStringSet(KEY_SERVERS, emptySet()) }.getOrNull()
            ?.filterIsInstance<String>()?.toSet() ?: emptySet()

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
            val legacyUser = settings(context).safeString("nasUser")?.trim().orEmpty()
            p.edit()
                .putStringSet(KEY_SERVERS, seed)
                .apply { if (legacyUser.isNotBlank()) putString(KEY_LAST_USER, legacyUser) }
                .apply()
            settings(context).edit().remove("nasUser").remove("nasGuest").apply()
        }
        return readServers(p)
            .filter { it.isNotBlank() }
            .sortedWith(String.CASE_INSENSITIVE_ORDER)
    }

    /** サーバーを名前・アドレスで追加する。規則に合えばきれいなホスト名、駄目なら null */
    fun addServer(context: Context, raw: String): String? {
        val host = runCatching { NasSmb.resolveHost(raw) }.getOrNull() ?: return null
        val current = readServers(prefs(context)).toMutableSet()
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
        // 消すサーバーが今の接続先（指定・接続の記録のどちらか）なら、その
        // サーバーに対する同期の記録も一緒に落とす（フォルダ同期先の削除と
        // 同じ水準）。NAS の記録はバックエンド単位でサーバーを区別しないため、
        // 残すと別のサーバーの同期が旧サーバーの合意・競合で判断してしまう。
        // 接続先でないサーバーの削除では、今の接続先の記録には触らない
        val wasTarget = cleanHost(context)?.equals(host, ignoreCase = true) == true ||
            connectedHost(context)?.equals(host, ignoreCase = true) == true
        val current = readServers(prefs(context))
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
        if (wasTarget) {
            SyncState.clearBackendState(context, SyncState.BACKEND_NAS)
            SyncGrace.clearDeparted(context, SyncState.BACKEND_NAS)
            SyncRename.clearQueue(context, SyncState.BACKEND_NAS)
            SyncMeta.clearProvider(context, SyncMeta.PROVIDER_NAS)
            SyncExtra.clearSyncedShots(context, SyncState.BACKEND_NAS)
            SyncLog.clearBackend(context, SyncState.BACKEND_NAS)
            // 接続先の指紋も落とす（次の接続先は初回として記録し直す）
            prefs(context).edit().remove(KEY_BACKEND_FP).apply()
            // 初回判定の印も、そのサーバーの同期先の分を落とす（同じサーバーを
            // 登録し直したら初回として扱われるように）
            SyncFirstSetup.clearDestinationKey(context, "nas|" + destinationKeyFor(context, host))
        }
    }

    // ---- 接続先の記録と表示名 ----

    private const val KEY_CONNECTED_HOST = "connectedHost"
    private const val KEY_NAME_PREFIX = "name:"

    /** 接続先として記録されたホスト（タップ接続が成功したサーバー）。無ければ null */
    fun connectedHost(context: Context): String? =
        prefs(context).safeString(KEY_CONNECTED_HOST)?.trim()?.takeIf { it.isNotBlank() }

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
        prefs(context).safeString(KEY_NAME_PREFIX + host.trim().lowercase())?.trim()?.takeIf { it.isNotBlank() }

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
        return prefs(context).safeString(KEY_LAST_USER)?.trim().orEmpty()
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

    fun auto(context: Context): Boolean = prefs(context).safeBoolean(KEY_AUTO, true)

    fun setAuto(context: Context, value: Boolean) = prefs(context).edit().putBoolean(KEY_AUTO, value).apply()

    // ---- 同期の進め方（項目9・10・12。CloudSync と同じキー分け・同じ既定） ----

    private const val KEY_TIMING = "timing"
    private const val KEY_WIFI_ONLY = "wifiOnly"
    private const val KEY_DELETE_PROPAGATE = "deletePropagate"

    /** 自動同期のタイミング（項目9。既定は両方） */
    fun timing(context: Context): SyncMeta.Timing =
        SyncMeta.Timing.fromPref(prefs(context).safeString(KEY_TIMING))

    fun setTiming(context: Context, value: SyncMeta.Timing) =
        prefs(context).edit().putString(KEY_TIMING, value.prefValue).apply()

    /** Wi-Fi のときだけ自動同期するか（項目10。既定は切） */
    fun wifiOnly(context: Context): Boolean = prefs(context).safeBoolean(KEY_WIFI_ONLY, false)

    fun setWifiOnly(context: Context, value: Boolean) = prefs(context).edit().putBoolean(KEY_WIFI_ONLY, value).apply()

    /** 端末で消したファイルを NAS 側でも消すか（項目12。既定は切＝従来どおり伝えない） */
    fun propagateDeletes(context: Context): Boolean = prefs(context).safeBoolean(KEY_DELETE_PROPAGATE, false)

    fun setPropagateDeletes(context: Context, value: Boolean) = prefs(context).edit().putBoolean(KEY_DELETE_PROPAGATE, value).apply()

    // ---- 消したゲームの猶予（項目45。規則は SyncGrace） ----

    private const val KEY_GRACE_DAYS = "graceDays"

    /** 消したゲームのデータを NAS 側に残す日数（-1＝ずっと残す。既定） */
    fun graceDays(context: Context): Int = prefs(context).safeInt(KEY_GRACE_DAYS, SyncGrace.FOREVER)

    fun setGraceDays(context: Context, value: Int) = prefs(context).edit().putInt(KEY_GRACE_DAYS, value).apply()

    // ---- 同期する分類（項目4＋項目26：CloudSync と同じキー分け・同じ既定） ----

    private const val KEY_CAT_SAVES = "catSaves"
    private const val KEY_CAT_STATES = "catStates"
    private const val KEY_CAT_SETTINGS = "catSettings"
    private const val KEY_CAT_CHEATS = "catCheats"
    private const val KEY_CAT_PLUGINS = "catPlugins"

    private fun categoryKey(folder: String): String = when (folder) {
        SyncState.FOLDER_SAVES -> KEY_CAT_SAVES
        SyncState.FOLDER_STATES -> KEY_CAT_STATES
        SyncExtra.FOLDER_CHEATS -> KEY_CAT_CHEATS
        SyncExtra.FOLDER_PLUGINS -> KEY_CAT_PLUGINS
        else -> KEY_CAT_SETTINGS
    }

    /** 分類の入・切。既定はセーブだけ有効で、他は無効（保存済みの値があればそちらが優先） */
    fun syncCategory(context: Context, folder: String): Boolean =
        prefs(context).safeBoolean(categoryKey(folder), folder == SyncState.FOLDER_SAVES)

    fun setSyncCategory(context: Context, folder: String, value: Boolean) =
        prefs(context).edit().putBoolean(categoryKey(folder), value).apply()

    // ---- この端末だけの一時停止（項目21。CloudSync と同じ） ----

    private const val KEY_PAUSED = "paused"

    fun paused(context: Context): Boolean = prefs(context).safeBoolean(KEY_PAUSED, false)

    fun setPaused(context: Context, value: Boolean) = prefs(context).edit().putBoolean(KEY_PAUSED, value).apply()

    // ---- 競合の扱い（項目35）と端末の状態での見送り（項目36。CloudSync と同じ） ----

    private const val KEY_CONFLICT_POLICY = "conflictPolicy"
    private const val KEY_BATTERY_GUARD = "batteryGuard"
    private const val KEY_BATTERY_THRESHOLD = "batteryThreshold"
    private const val KEY_CHARGING_ONLY = "chargingOnly"

    /** 競合の扱い（項目35。既定はそのつど選ぶ） */
    fun conflictPolicy(context: Context): SyncMeta.ConflictPolicy =
        SyncMeta.ConflictPolicy.fromPref(prefs(context).safeString(KEY_CONFLICT_POLICY))

    fun setConflictPolicy(context: Context, value: SyncMeta.ConflictPolicy) =
        prefs(context).edit().putString(KEY_CONFLICT_POLICY, value.prefValue).apply()

    /** バッテリーが少ないときは自動同期を見送るか（項目36） */
    fun batteryGuard(context: Context): Boolean = prefs(context).safeBoolean(KEY_BATTERY_GUARD, false)

    fun setBatteryGuard(context: Context, value: Boolean) = prefs(context).edit().putBoolean(KEY_BATTERY_GUARD, value).apply()

    /** 見送りの境（残量 %。項目36） */
    fun batteryThreshold(context: Context): Int = prefs(context).safeInt(KEY_BATTERY_THRESHOLD, 20)

    fun setBatteryThreshold(context: Context, value: Int) = prefs(context).edit().putInt(KEY_BATTERY_THRESHOLD, value).apply()

    /** 充電中でないときは自動同期を見送るか（項目36） */
    fun chargingOnly(context: Context): Boolean = prefs(context).safeBoolean(KEY_CHARGING_ONLY, false)

    fun setChargingOnly(context: Context, value: Boolean) = prefs(context).edit().putBoolean(KEY_CHARGING_ONLY, value).apply()

    /** 直近の実行が容量不足で止まったか（項目38。試し直しの判定に使う） */
    @Volatile private var spaceBlockedRun = false

    /** 直近の実行で投げられた例外の文（失敗の理由の生の詳細として記録へ残す） */
    @Volatile private var lastFailureMessage = ""

    /** 直近の実行が失敗した理由の符号（例外ではなく経路で止まったときに syncInternal が残す） */
    @Volatile private var lastRunReason = ""

    /** 直近の転送の失敗理由（符号化済み。downloadInner が段階ごとに残し、download が消費する） */
    @Volatile private var lastTransferReason = ""

    /** 実行中の転送件数（成功のお知らせに出す。syncInternal の始めに 0 へ戻す） */
    @Volatile private var runUpCount = 0
    @Volatile private var runDownCount = 0

    // ---- 版の保持数（項目33）と時刻のずれ（項目34） ----

    private const val KEY_HISTORY_KEEP = "historyKeep"
    private const val KEY_SKEW_MS = "skewMs"

    /** NAS 側に残す版（控え）の数（項目33。既定は従来の固定値と同じ 10） */
    fun historyKeep(context: Context): Int =
        prefs(context).safeInt(KEY_HISTORY_KEEP, 10).coerceAtLeast(1)

    fun setHistoryKeep(context: Context, value: Int) =
        prefs(context).edit().putInt(KEY_HISTORY_KEEP, value.coerceAtLeast(1)).apply()

    /** 最後に検出した時刻のずれ（NAS 側 − 端末。ミリ秒）。検出していなければ 0 */
    fun skewMs(context: Context): Long = prefs(context).safeLong(KEY_SKEW_MS, 0L)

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
            val prev = p.safeLong(KEY_SKEW_MS, 0L)
            p.edit().putLong(KEY_SKEW_MS, offset).apply()
            if (prev == 0L || kotlin.math.abs(prev - offset) > SKEW_THRESHOLD_MS) {
                SyncLog.record(context, SyncState.BACKEND_NAS, SyncLog.KIND_SKEW, "", "", false,
                    java.util.concurrent.TimeUnit.MILLISECONDS.toMinutes(offset).toString())
            }
        } else if (p.safeLong(KEY_SKEW_MS, 0L) != 0L) {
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

    fun lastSync(context: Context): Long = prefs(context).safeLong(KEY_LAST_SYNC, 0L)

    /**
     * 同期先の識別子（サーバー＋実効パス）。接続先の指紋（[KEY_BACKEND_FP]）と
     * 同じ形で、初回判定（SyncFirstSetup）もこの単位で同期先を区別する。
     */
    fun destinationKey(context: Context): String =
        (cleanHost(context) ?: "") + "|" + effectivePath(context)

    /** [host] に対する同期先の識別子（サーバー削除のときに、そのサーバーの印を消す用） */
    fun destinationKeyFor(context: Context, host: String): String =
        host + "|" + effectivePath(context)

    /** 記録されている接続先の指紋（無ければ null。初回判定の種まきが参照する） */
    fun storedBackendFingerprint(context: Context): String? =
        prefs(context).safeString(KEY_BACKEND_FP)

    fun status(context: Context): Int = prefs(context).safeInt(KEY_STATUS, STATUS_NONE)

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
     * 自動同期。設定済みで、自動が入っているときだけ。
     * 自動同期はアプリ起動直後（[SyncMeta.Source.LAUNCH]）だけに絞ったため、
     * それ以外の場面（ゲームを離れたとき・間隔・場面なし）はタイミング設定に
     * かかわらず実行しない。Wi-Fi のみ（項目10）が入っていて Wi-Fi／有線 LAN で
     * なければ今回は見送る（手動同期は対象外）。
     */
    fun requestSync(context: Context, source: SyncMeta.Source?) {
        val app = context.applicationContext
        // 見送りは黙って捨てず、理由を同期の記録へ残す（同じ理由の連続は
        // SyncLog 側で 1 件にまとめられる。失敗の知らせの引き金にはならない）
        if (!isConfigured(app)) { SyncLog.noteGateSkip(app, SyncState.BACKEND_NAS, SyncLog.REASON_NOT_CONFIGURED); return }
        if (!auto(app)) { SyncLog.noteGateSkip(app, SyncState.BACKEND_NAS, "autooff"); return }
        if (paused(app)) { // この端末だけの一時停止（項目21）。手動同期は対象外
            SyncLog.noteGateSkip(app, SyncState.BACKEND_NAS, "paused"); return
        }
        // 端末の状態での見送り（項目36。CloudSync と同じ）：手動同期は対象外
        if (batteryGuard(app) && SyncMeta.batteryLow(app, batteryThreshold(app))) {
            SyncLog.noteGateSkip(app, SyncState.BACKEND_NAS, SyncLog.REASON_BATTERY); return
        }
        if (chargingOnly(app) && !SyncMeta.isCharging(app)) {
            SyncLog.noteGateSkip(app, SyncState.BACKEND_NAS, SyncLog.REASON_CHARGING); return
        }
        // 自動同期はアプリ起動直後だけ（利用者の指示）。起動時以外の場面は実行しない
        if (source != SyncMeta.Source.LAUNCH) {
            SyncLog.noteGateSkip(app, SyncState.BACKEND_NAS, "timing"); return
        }
        if (wifiOnly(app) && !SyncMeta.onWifiOrEthernet(app)) {
            SyncLog.noteGateSkip(app, SyncState.BACKEND_NAS, SyncLog.REASON_WIFI); return
        }
        // モバイル通信（携帯回線）のときは警告の確認が要るため、ここでは始めず
        // 確認待ちの印だけ立てる（CloudSync と同じ。判定できないときも安全側）
        if (SyncMeta.cellularState(app) != false) {
            SyncMeta.markMobilePending(app, SyncState.BACKEND_NAS)
            SyncLog.noteGateSkip(app, SyncState.BACKEND_NAS, SyncLog.REASON_MOBILE); return
        }
        enqueue(app, null)
    }

    /**
     * 手動の「いますぐ同期」。終わったら onDone をメインの糸で呼ぶ。
     * [manual] は成功のお知らせを出すかの印（記録へ残す）。時刻予約のような
     * 自動の呼び出しは false を渡す。
     */
    fun syncNow(context: Context, manual: Boolean = true, onDone: ((TestResult) -> Unit)? = null) {
        val app = context.applicationContext
        // 列に入った時点から進捗に出す（開始まで無表示にしない）
        SyncProgress.noteQueued(SyncState.BACKEND_NAS)
        executor.execute {
            syncing.set(true)
            // クラウド同期と同じローカルファイルを触るので、共有の鍵で直列化する（SyncLock）
            SyncLock.lock.lock()
            // 実行中マーカー：途中でプロセスが落とされたら、次回起動時に
            // 「中断された実行」として記録へ残る（結果の無い実行を残さない）
            SyncLog.noteRunStarted(app, SyncState.BACKEND_NAS)
            var r = TestResult(false, FailureKind.OTHER, null)
            try {
                r = try {
                    SyncLock.withCrossProcessLock(app) { syncWithRetry(app, manual) }
                } finally {
                    SyncLog.noteRunFinished(app, SyncState.BACKEND_NAS)
                    SyncLock.lock.unlock()
                }
                // 実行の最後に、合意記録を端末へ確定させる（SyncState.flushRecords。
                // 自動経路と他のエンジンの手動経路にはあり、手動のここだけ欠けていた）
                SyncState.flushRecords(app)
            } finally {
                // プロセス間の鍵まわりで例外が伝播した場合も、実行中印の解除・
                // 進捗の終了・完了コールバックは必ず行う（CloudSync と同じ）
                syncing.set(false)
                SyncProgress.finish(SyncState.BACKEND_NAS)
                onDone?.let { cb -> Handler(Looper.getMainLooper()).post { cb(r) } }
            }
        }
    }

    private fun enqueue(app: Context, onDone: ((Boolean) -> Unit)?) {
        if (syncing.get() && onDone == null) return // 自動の重なりは捨てる（CloudSync と同じ）
        SyncProgress.noteQueued(SyncState.BACKEND_NAS)
        executor.execute {
            syncing.set(true)
            SyncLock.lock.lock()
            SyncLog.noteRunStarted(app, SyncState.BACKEND_NAS)
            try {
                try {
                    SyncLock.withCrossProcessLock(app) { syncWithRetry(app, manual = false) }
                } finally {
                    SyncLog.noteRunFinished(app, SyncState.BACKEND_NAS)
                    SyncLock.lock.unlock()
                }
                // 実行の最後に、合意記録を端末へ確定させる（SyncState.flushRecords）
                SyncState.flushRecords(app)
            } finally {
                syncing.set(false)
                SyncProgress.finish(SyncState.BACKEND_NAS)
            }
        }
    }

    /**
     * 同期の実行（項目16：失敗したら間を置いて最大 3 回まで試し直し、結果を
     * 同期の記録へ残す）。認証の失敗と「見つからない」は、間を置いても結果が
     * 変わらないので試し直さない（間違った資格情報を繰り返し送らないため）。
     * 失敗の知らせは、設定の状態欄（前回の失敗の表示）と記録が担う。
     */
    private fun syncWithRetry(app: Context, manual: Boolean): TestResult {
        // 初回設定（同期するものを選ぶ画面）が済んでいない間は保留する
        // （画面はライブラリ表示時と設定の手動同期の前に出る。失敗としては記録しない）
        if (SyncFirstSetup.isPending(app, SyncState.BACKEND_NAS)) return TestResult(false, FailureKind.OTHER, null)
        // 失敗の理由（分類の符号＋例外の文。お知らせと記録の画面で言葉に直す）
        fun failureReasonOf(res: TestResult): String {
            if (lastRunReason.isNotEmpty()) return lastRunReason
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
            // 試し直しでは進捗の件数を引き継がず、数え直す
            if (attempts > 1) SyncProgress.restart(SyncState.BACKEND_NAS)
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
                    SyncProgress.restart(SyncState.BACKEND_NAS)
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
     * 同期先の使用量（項目14）：同期フォルダの下の全分類（セーブ・ステート・
     * 設定・チート・プラグイン）にあるファイルの件数と合計サイズ。
     * 1 分類でも一覧が取れない・長さが分からないファイルがあるときは、
     * 少なめの数字を出すくらいなら null（設定側は「取得できませんでした」）。
     * フォルダは作らない。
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
                        var failed = false
                        for (folder in SyncState.FOLDERS + listOf(SyncExtra.FOLDER_CHEATS, SyncExtra.FOLDER_PLUGINS)) {
                            val list = api.listFiles(folder)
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

    private const val KEY_BACKEND_FP = "backendFingerprint"

    /**
     * 接続先（サーバー＋実効パス）の指紋と、同期の記録の持ち主を照合する。
     * 接続先が変わっていたら、旧接続先の記録（合意・競合・刻印・付け替え
     * 待ち行列・更新端末の控え・画面写真の控え）を空にする：旧サーバーの
     * 合意で新しいサーバーを判断すると、誤って削除・付け替えが新しい側へ
     * 実行される。初回（持ち主が未定）なら今の接続先を持ち主として記録するだけ。
     * 全体同期の冒頭だけでなく、記録を使う手動操作（ゲーム別の上げ下げ・
     * 閲覧削除・孤児削除・競合の解決・復元・端末の整理・プレビュー）の
     * 冒頭でも呼ぶ（全体同期より先に手動操作が走っても旧記録で判断しない）。
     */
    private fun checkBackendIdentity(context: Context) {
        val fp = destinationKey(context)
        val p = prefs(context)
        val old = p.safeString(KEY_BACKEND_FP)
        if (old == null) {
            p.edit().putString(KEY_BACKEND_FP, fp).apply()
            return
        }
        if (old == fp) return
        SyncState.clearBackendState(context, SyncState.BACKEND_NAS)
        SyncGrace.clearDeparted(context, SyncState.BACKEND_NAS)
        SyncRename.clearQueue(context, SyncState.BACKEND_NAS)
        SyncMeta.clearProvider(context, SyncMeta.PROVIDER_NAS)
        SyncExtra.clearSyncedShots(context, SyncState.BACKEND_NAS)
        p.edit().putString(KEY_BACKEND_FP, fp).apply()
    }

    /** 同期本体の共通部。成否と（失敗なら）種類を返す。裏の糸でだけ呼ぶ */
    private fun syncInternal(context: Context): TestResult {
        lastFailureMessage = ""
        lastRunReason = ""
        lastTransferReason = ""
        runUpCount = 0
        runDownCount = 0
        checkBackendIdentity(context)
        // 実行が始まったこと自体を進捗に出す（分類の処理が始まる前でも無表示にしない）
        SyncProgress.beginRun(SyncState.BACKEND_NAS)
        if (!isConfigured(context)) {
            setStatus(context, STATUS_FAILED)
            return TestResult(false, FailureKind.OTHER, null)
        }
        val conn = connection(context) ?: run {
            setStatus(context, STATUS_FAILED)
            return TestResult(false, FailureKind.OTHER, null)
        }
        // 一時停止で打ち切ったかどうか（完了の印を書かない判定に使う。
        // withSmbAccess の中から書き換えるため、外側で宣言する）
        var pauseStopped = false
        return try {
            // 同期は裏の処理なのでポップアップは出さない。本人確認は自動の順序
            // （保存済み → ゲスト系）だけ。保存済みで入れなければ認証失敗で終わる
            val ok = NasSmb.withSmbAccess(conn, "") { target, ctx ->
                val api = newApi(context, target, ctx)
                // データの置き場所の移行が残っていれば先に済ませる
                // （F-498・F-500。CloudSync と同じ）
                runCatching { UserData.migrate(context) }
                // 開発版の階層名（項目48）が差し込まれているときだけ、その階層を用意する
                if (SyncSpace.segment(context).isNotEmpty()) api.ensureRootPath()
                // 同期先ルートが開けないときは、その旨を操作の記録へ 1 回残してから
                // そのまま投げる（接続エンジンが組み直し、分類は呼び出し側）
                try {
                    api.openRoot()
                } catch (e: Throwable) {
                    SyncLog.record(context, SyncState.BACKEND_NAS, SyncLog.KIND_OP, "", "", false,
                        "root-missing", SyncLog.encodeReason(SyncLog.REASON_ERROR, e.message ?: e.javaClass.simpleName))
                    throw e
                }
                // 残った一時ファイルの掃除（項目13。1 時間以上前のものだけ。転送の邪魔にしない）
                for (d in listOf(
                    UserData.dir(context, "saves"), UserData.dir(context, "states"),
                    UserData.dir(context, "cheats"),
                    File(context.applicationInfo.dataDir, "shared_prefs")
                )) SyncState.cleanupStaleTemps(d)
                // 空き容量の事前確認（項目38）：送る予定の合計が NAS の空きを
                // 超えるときは、1 件も転送する前に止める。空きが取れない
                // サーバーでは確認を省く。名前の付け替えより前に置く：容量不足で
                // 止まる実行では、付け替えも台帳の読み書きも進めない
                spaceBlockedRun = false
                if (spacePreflight(context, api)) {
                    spaceBlockedRun = true
                    return@withSmbAccess false
                }
                // 名前の付け替え（項目43）：ROM の名前変更を見分けて端末側を付け替え、
                // 積まれていた同期先の付け替えを分類の同期より先に済ませる。
                // ここの失敗は握り潰さず、記録へ残して実行の失敗に反映する
                var renameFailed = false
                fun renameStage(name: String, block: () -> Unit) {
                    runCatching(block).onFailure {
                        renameFailed = true
                        SyncLog.record(context, SyncState.BACKEND_NAS, SyncLog.KIND_RENAME, "", name, false, "",
                            SyncLog.encodeReason(SyncLog.REASON_ERROR, it.message ?: it.javaClass.simpleName))
                    }
                }
                renameStage("follow") { SyncRename.followRenames(context) }
                renameStage("remote") { applyRemoteRenames(context, api) }
                // 名前変更の記録（別の端末への伝達）。付け替えの後に読み書きする
                renameStage("notices") { syncRenameNotices(context, api) }
                // 時刻のずれの検出（項目34。探りのファイルにサーバーが付けた時刻と比べる。失敗しても同期は止めない）
                api.serverTimeProbe()?.let { noteSkew(context, it) }
                // この実行がこの同期先の初回同期か（初回だけの同時刻の扱いに使う）
                val firstSync = !SyncFirstSetup.hasCompleted(context, SyncState.BACKEND_NAS)
                var allOk = true
                // 分類の中で例外が出ても、残りの分類は続ける（1 分類の失敗で後段が
                // 全て飛ぶと、直せる分類まで止まってしまうため）。失敗した分類名は
                // 実行の失敗理由に残す
                val failedCats = ArrayList<String>()
                fun cat(name: String, block: () -> Boolean): Boolean =
                    runCatching(block).getOrElse { failedCats += name; false }
                // 実行の途中で一時停止が入ったら、残りの分類を飛ばして現在の
                // 結果で終える（失敗にはしない）
                var stopped = false
                fun checkStop() { if (paused(context)) { stopped = true; pauseStopped = true } }
                // 転送の順番（項目28）：セーブ → ゲームごとの設定 → ステートの順（CloudSync と同じ）
                // 電池セーブ（分類の切替が切のときは触らない）
                if (syncCategory(context, "saves")) allOk = cat("saves") { syncDir(context, api, "saves", UserData.dir(context, "saves"), firstSync = firstSync) } && allOk
                checkStop()
                // ゲームごとの設定（shared_prefs の game_*.xml。NAS 側も同じ名前だけを見る。CloudSync の検索と同じ）
                if (!stopped && syncCategory(context, "settings")) {
                    val prefsDir = File(context.applicationInfo.dataDir, "shared_prefs")
                    allOk = cat("settings") {
                        syncDir(context, api, "settings", prefsDir,
                            { it.name.startsWith("game_") && it.name.endsWith(".xml") },
                            { it.startsWith("game_") && it.endsWith(".xml") }, firstSync)
                    } && allOk
                }
                checkStop()
                // ステート（.ss* と、その画面写真 .ss*.png）
                if (!stopped && syncCategory(context, "states")) allOk = cat("states") { syncDir(context, api, "states", UserData.dir(context, "states"), firstSync = firstSync) } && allOk
                checkStop()
                // チート（項目26：files/cheats の .cheats）
                if (!stopped && syncCategory(context, SyncExtra.FOLDER_CHEATS)) {
                    // チート分類の対象は .cheats の形だけに絞る（F-127）
                    allOk = cat(SyncExtra.FOLDER_CHEATS) { syncDir(context, api, SyncExtra.FOLDER_CHEATS, UserData.dir(context, "cheats"), firstSync = firstSync, filter = {
                        it.name.endsWith(".cheats") && syncable(it.name)
                    }) } && allOk
                }
                checkStop()
                // セーブエディタのプラグイン（項目26：入れ子を平らな同期名で扱う）
                if (!stopped && syncCategory(context, SyncExtra.FOLDER_PLUGINS)) allOk = cat(SyncExtra.FOLDER_PLUGINS) { syncPlugins(context, api, firstSync) } && allOk
                if (renameFailed) allOk = false
                // 名前変更の段だけが失敗したときも、実行の記録に理由の文を残す
                if (renameFailed && lastRunReason.isEmpty()) {
                    lastRunReason = SyncLog.encodeReason(SyncLog.REASON_PARTIAL, "rename")
                }
                if (!allOk && failedCats.isNotEmpty() && lastRunReason.isEmpty()) {
                    lastRunReason = SyncLog.encodeReason(SyncLog.REASON_PARTIAL, "categories:" + failedCats.joinToString(","))
                }
                allOk
            }
            if (ok && !pauseStopped) {
                SyncState.clearSpaceBlock(context, SyncState.BACKEND_NAS)
                prefs(context).edit().putLong(KEY_LAST_SYNC, System.currentTimeMillis()).putInt(KEY_STATUS, STATUS_OK).apply()
                // この同期先（サーバー＋場所）の初回同期が終わった印
                SyncFirstSetup.noteCompleted(context, SyncState.BACKEND_NAS)
                TestResult(true, null, null)
            } else if (ok) {
                // 一時停止で打ち切った実行は、残りの分類が未実行のままなので
                // 完了の印（最終同期時刻・状態・初回同期の完了印）を書かない。
                // 失敗でもないので、状態も落とさない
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
        val dirFolders = ArrayList<Triple<String, File, (File) -> Boolean>>()
        dirFolders += Triple("saves", UserData.dir(context, "saves")) { f: File -> syncable(f.name) }
        dirFolders += Triple("settings", File(context.applicationInfo.dataDir, "shared_prefs")) { f: File ->
            f.name.startsWith("game_") && f.name.endsWith(".xml")
        }
        dirFolders += Triple("states", UserData.dir(context, "states")) { f: File -> syncable(f.name) }
        dirFolders += Triple(SyncExtra.FOLDER_CHEATS, UserData.dir(context, "cheats")) { f: File -> syncable(f.name) }
        for ((folderName, localDir, filter) in dirFolders) {
            if (!syncCategory(context, folderName)) continue
            // 一覧が取れない分類があったら確認そのものを省く（F-477：
            // 取れた分類だけで数えると、その分類の全件が送る分に数えられて
            // 過大になり、容量不足で止まり続けていた。CloudSync と同じ扱い。
            // フォルダ自体が無い場合は空として数える）
            val remote = api.listFiles(folderName) ?: run {
                if (api.dirExists(folderName) == false) emptyMap() else return null
            }
            val locals = (localDir.listFiles() ?: emptyArray()).filter { it.isFile && filter(it) }
            for (lf in locals) {
                if (SyncState.isExcludedFile(context, SyncState.BACKEND_NAS, folderName, lf.name)) continue
                if (SyncState.hasConflict(context, SyncState.BACKEND_NAS, folderName, lf.name)) continue
                val rf = remote[lf.name]
                // 計画量は実際に増える量で数える（F-454。CloudSync と同じ）
                if (rf == null) total += sendSize(context, folderName, lf)
                else if (lf.lastModified() > rf.modified + TOLERANCE_MS) {
                    total += (sendSize(context, folderName, lf) - rf.size).coerceAtLeast(0L)
                }
            }
        }
        if (syncCategory(context, SyncExtra.FOLDER_PLUGINS)) {
            val remote = api.listFiles(SyncExtra.FOLDER_PLUGINS) ?: run {
                if (api.dirExists(SyncExtra.FOLDER_PLUGINS) == false) emptyMap() else return null
            }
            for ((name, lf) in SyncExtra.pluginLocalFiles(context)) {
                if (SyncExtra.isExcludedPlugin(context, SyncState.BACKEND_NAS, name)) continue
                if (SyncState.hasConflict(context, SyncState.BACKEND_NAS, SyncExtra.FOLDER_PLUGINS, name)) continue
                val rf = remote[name]
                if (rf == null) total += lf.length()
                else if (lf.lastModified() > rf.modified + TOLERANCE_MS) {
                    total += (lf.length() - rf.size).coerceAtLeast(0L)
                }
            }
        }
        return total
    }

    /** 実際に送る形の長さ（F-454：ステートは圧縮した後の長さ。他の分類はそのまま） */
    private fun sendSize(context: Context, folderName: String, lf: File): Long {
        if (folderName == SyncState.FOLDER_STATES && StateZip.isStateName(lf.name)) {
            val packed = StateZip.packToTemp(context, lf)
            if (packed != null) {
                val len = packed.length()
                packed.delete()
                return len
            }
        }
        return lf.length()
    }

    // ---- 同期本体（CloudSync の syncDir / download と同じ規則） ----

    /** 同期から外す名前（予備や一時ファイルと、端末名のサイドカー＝項目8。CloudSync と同じ） */
    private fun syncable(name: String) = !name.startsWith(".") && !SyncState.isTempName(name) && !name.endsWith(".ssresume") && !SyncMeta.isSidecar(name) && !SyncMeta.isBlockMap(name)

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
        // 一覧の失敗と「フォルダが無い」を分ける：フォルダが無い場合だけ空として
        // 進み、一覧だけが失敗した場合は台帳に触らない（クラウドと同じ）
        val remote = api.listFiles(SyncRename.LEDGER_FOLDER) ?: run {
            if (api.dirExists(SyncRename.LEDGER_FOLDER) == false) emptyMap() else return
        }
        val found = ArrayList<SyncRename.Notice>()
        val unreadable = ArrayList<String>()
        val seenIds = HashSet<String>()
        // 適用済みの記録は読み直さない（F-461。CloudSync と同じ）
        val stubs = ArrayList<SyncRename.Notice>()
        val skipped = HashSet<String>()
        for ((name, rf) in remote) {
            if (!name.endsWith(SyncRename.LEDGER_SUFFIX)) continue
            val idFromName = name.removeSuffix(SyncRename.LEDGER_SUFFIX)
            if (idFromName.isNotEmpty() && SyncRename.isNoticeApplied(context, idFromName)) {
                if (seenIds.add(idFromName)) {
                    stubs += SyncRename.Notice(idFromName, "", "", "", "", rf.modified)
                    skipped += idFromName
                }
                continue
            }
            val tmp = File(readDir, "notice.json")
            if (!api.download(SyncRename.LEDGER_FOLDER, name, tmp)) continue
            val parsed = SyncRename.noticeFromJson(runCatching { tmp.readText() }.getOrDefault(""))
            if (parsed == null) {
                unreadable += name
                SyncRename.recordLedgerIssue(context, backend, name, "ledgerunreadable")
            } else if (seenIds.add(parsed.id)) {
                found += parsed
            }
        }
        // 適用（時刻順・連鎖の後回し・分かれた名前の記録は共通処理に寄せる）
        SyncRename.applyNotices(context, backend, found)
        val mine = SyncRename.pendingNotices(context, backend)
        if (mine.isNotEmpty() && api.ensureDir(SyncRename.LEDGER_FOLDER)) {
            val sent = ArrayList<String>()
            for (n in mine) {
                val fileName = SyncRename.noticeFileName(n)
                if (fileName in remote) {
                    // 同名のファイルは、中身が一致するときだけ送信済みとする
                    // （読み直しを省いた適用済み分は送信済みとして扱う）
                    if (n in found || n.id in skipped) { sent += n.id; continue }
                    if (fileName in unreadable) continue // 掃除で消えるので送り直しは次回
                    SyncRename.recordLedgerIssue(context, backend, fileName, "ledgerconflict")
                    continue
                }
                val f = File(readDir, fileName)
                runCatching { f.writeText(SyncRename.noticeToJson(n)) }
                if (api.upload(SyncRename.LEDGER_FOLDER, f)) sent += n.id
            }
            if (sent.isNotEmpty()) SyncRename.clearNotices(context, backend, sent)
        }
        // 掃除：読めないファイルは消し、上限を超えた記録は年齢条件つきで落とす
        // （読み直しを省いた分も件数に含める）
        val (dropNotices, dropFiles) = SyncRename.ledgerCleanup(found + stubs, unreadable.distinct())
        for (name in dropFiles) {
            if (!api.delete(SyncRename.LEDGER_FOLDER, name)) {
                SyncRename.recordLedgerIssue(context, backend, name, "ledgerdeletefailed")
            }
        }
        for (n in dropNotices) {
            val name = SyncRename.noticeFileName(n)
            if (!api.delete(SyncRename.LEDGER_FOLDER, name)) {
                SyncRename.recordLedgerIssue(context, backend, name, "ledgerdeletefailed")
            }
        }
    }

    /** 分類フォルダの同一性マーカーの名前（同期対象の名前の形ではないので、データとしては扱われない） */
    private val FOLDER_ID_MARKER = ".mgba-folder-id"

    /**
     * 分類フォルダへ同一性マーカーを置く（フォルダが作り直された検出用）。
     * 置けたかどうかを返す：置けなかった場合は「マーカーが無い」ことが
     * フォルダの作り直しを意味しないため、呼び出し側は記録を消さない。
     */
    private fun writeFolderMarker(context: Context, api: SmbApi, folderName: String): Boolean {
        return runCatching {
            val tmp = File(context.cacheDir, FOLDER_ID_MARKER)
            tmp.writeText(java.util.UUID.randomUUID().toString())
            val ok = api.upload(folderName, tmp, null)
            tmp.delete()
            ok
        }.getOrDefault(false)
    }

    private fun syncDir(context: Context, api: SmbApi, folderName: String, localDir: File, filter: (File) -> Boolean = { syncable(it.name) }, remoteFilter: (String) -> Boolean = { syncable(it) }, firstSync: Boolean = false): Boolean {
        if (!localDir.exists()) localDir.mkdirs()
        if (!api.ensureDir(folderName)) return false
        val remote = api.listFiles(folderName) ?: return false
        // 分類フォルダが作り直されていたら（マーカーが無く、その分類の記録が
        // 残っている）、その分類の記録を空にしてから判断する（CloudSync と同じ）。
        // マーカーを置けなかった場合は作り直しと断定できないため、記録は
        // 消さずに次回へ持ち越す（置けないたびに記録が消える劣化を防ぐ）
        if (FOLDER_ID_MARKER !in remote) {
            val hadRecords = SyncState.hasFolderRecords(context, SyncState.BACKEND_NAS, folderName)
            val marked = writeFolderMarker(context, api, folderName)
            if (hadRecords && marked) {
                SyncState.clearFolderRecords(context, SyncState.BACKEND_NAS, folderName)
                SyncMeta.clearProviderFolder(context, SyncMeta.PROVIDER_NAS, folderName)
            }
        }
        val locals = (localDir.listFiles() ?: emptyArray()).filter { it.isFile && filter(it) }
        val localByName = locals.associateBy { it.name }
        // 大文字小文字だけが違う名前の組は、区別しないサーバーでは片方が
        // 潰れるため、どちらも触らない（CloudSync と同じ。記録へ残す）
        val caseDupes = SyncState.caseDuplicateNames(remote.keys + localByName.keys)
        SyncProgress.begin(SyncState.BACKEND_NAS, folderName, remote.size + localByName.keys.count { it !in remote })
        var ok = true
        for ((name, rf) in remote) {
            runCatching {
                if (!remoteFilter(name)) return@runCatching
                // その分類のファイルの形をしていない遠隔名は扱わない（CloudSync と同じ）
                if (!SyncState.remoteNameFits(folderName, name)) return@runCatching
                // NAS では「\」がパス区切りに化けるため、その名前は扱わない
                // （別フォルダの中に作られて見えなくなるより、同期しない側に倒す）
                if ('\\' in name) return@runCatching
                if (name in caseDupes) {
                    val last = SyncLog.entries(context, SyncState.BACKEND_NAS)
                        .firstOrNull { it.folder == folderName && it.name == name }
                    if (last == null || last.detail != "caseduplicate") {
                        SyncLog.record(context, SyncState.BACKEND_NAS, SyncLog.KIND_OP, folderName, name, false, "caseduplicate")
                    }
                    return@runCatching
                }
                // 時刻が取れなかった版（0）は最古として扱わず、この実行では
                // 触らない（F-006。クラウドの F-005 と同じ）
                if (rf.modified <= 0L) {
                    val lastBad = SyncLog.entries(context, SyncState.BACKEND_NAS)
                        .firstOrNull { it.folder == folderName && it.name == name }
                    if (lastBad == null || lastBad.detail != "badtime") {
                        SyncLog.record(context, SyncState.BACKEND_NAS, SyncLog.KIND_OP, folderName, name, false, "badtime")
                    }
                    return@runCatching
                }
                // 同期から外されたゲームのファイルは触らない（項目7）
                if (SyncState.isExcludedFile(context, SyncState.BACKEND_NAS, folderName, name)) return@runCatching
                // いま遊んでいるゲームのセーブ・ステートは触らない（終了後に同期される）
                if (SyncState.isPlayingFile(context, folderName, name)) return@runCatching
                val lf = localByName[name]
                val agreed = SyncState.agreed(context, SyncState.BACKEND_NAS, folderName, name)
                val div = SyncState.diverged(context, SyncState.BACKEND_NAS, folderName, name)
                // 「新しい方を残す」のとき競合が時刻比べで片方へ寄る印（F-098。CloudSync と同じ）
                val newerConflict = lf != null && conflictPolicy(context) == SyncMeta.ConflictPolicy.NEWER &&
                    ((agreed != null && SyncState.bothChanged(lf.lastModified(), rf.modified, agreed)) ||
                        (div != null && kotlin.math.abs(lf.lastModified() - div.first) > TOLERANCE_MS &&
                            kotlin.math.abs(rf.modified - div.second) > TOLERANCE_MS))
                when {
                    lf == null -> {
                        // 消したゲームの猶予（項目45）：猶予の間は触らず、過ぎていたら消す
                        val grace = SyncGrace.gate(context, SyncState.BACKEND_NAS, folderName, name)
                        if (grace == SyncGrace.HOLD) return@runCatching
                        if (grace == SyncGrace.EXPIRED) {
                            // 競合の控えがある・上書き保護の対象・合意から同期先が
                            // 変わっている・合意が無い場合は消さない（CloudSync と同じ）
                            if (SyncState.hasConflict(context, SyncState.BACKEND_NAS, folderName, name)) return@runCatching
                            if (SyncExtra.isProtectedFile(context, folderName, name)) return@runCatching
                            if (agreed == null || kotlin.math.abs(rf.modified - agreed) > TOLERANCE_MS) return@runCatching
                            val r = api.delete(folderName, name)
                            if (r) {
                                runCatching { api.delete(folderName, SyncMeta.sidecarName(name)) }
                                SyncState.clearAgreed(context, SyncState.BACKEND_NAS, folderName, name)
                                SyncState.clearDiverged(context, SyncState.BACKEND_NAS, folderName, name)
                                SyncMeta.clearDevice(context, SyncMeta.PROVIDER_NAS, folderName, name)
                            }
                            ok = r && ok
                            return@runCatching
                        }
                        // 競合の控えがあるのに端末側が消えている場合も、勝手に決めない（解決で扱う）
                        if (SyncState.hasConflict(context, SyncState.BACKEND_NAS, folderName, name)) return@runCatching
                        // 削除の伝播（項目12。CloudSync と同じ規則）：前回一致した版がそのまま
                        // 残っているだけなら、この端末で消したとみなして NAS 側も消す
                        if (propagateDeletes(context) && agreed != null &&
                            kotlin.math.abs(rf.modified - agreed) <= TOLERANCE_MS &&
                            !SyncExtra.isProtectedFile(context, folderName, name)
                        ) {
                            val r = api.delete(folderName, name)
                            if (r) {
                                runCatching { api.delete(folderName, SyncMeta.sidecarName(name)) }
                                SyncState.clearAgreed(context, SyncState.BACKEND_NAS, folderName, name)
                                SyncState.clearDiverged(context, SyncState.BACKEND_NAS, folderName, name)
                                SyncMeta.clearDevice(context, SyncMeta.PROVIDER_NAS, folderName, name)
                            }
                            ok = r && ok
                            return@runCatching
                        }
                        val r = download(context, api, folderName, name, rf, File(localDir, name), expectedLocalModified = 0L)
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
                        val r = uploadAligned(context, api, folderName, name, lf, rf.modified)
                        ok = r && ok
                    }
                    // 分かれた合意から同期先だけが動いた：通常の受信
                    div != null && kotlin.math.abs(rf.modified - div.second) > TOLERANCE_MS && kotlin.math.abs(lf.lastModified() - div.first) <= TOLERANCE_MS -> {
                        // 上書き保護（項目22）：保護されたゲームのセーブは受けない
                        if (SyncExtra.isProtectedFile(context, folderName, name)) {
                            SyncLog.record(context, SyncState.BACKEND_NAS, SyncLog.KIND_PROTECT, folderName, name, true)
                        } else {
                            val r = download(context, api, folderName, name, rf, lf, expectedLocalModified = lf.lastModified())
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
                            return@runCatching
                        }
                        val r = download(context, api, folderName, name, rf, lf, expectedLocalModified = lf.lastModified())
                        if (r) {
                            SyncState.setAgreed(context, SyncState.BACKEND_NAS, folderName, name, rf.modified)
                            fetchDevice(context, api, folderName, name, remote)
                            SyncState.removeConflict(context, SyncState.BACKEND_NAS, folderName, name)
                            SyncState.clearDiverged(context, SyncState.BACKEND_NAS, folderName, name)
                            if (newerConflict) SyncLog.record(context, SyncState.BACKEND_NAS, SyncLog.KIND_OP, folderName, name, true, "conflict-newer:remote")
                        }
                        ok = r && ok
                    }
                    lf.lastModified() > rf.modified + TOLERANCE_MS -> {
                        val r = uploadAligned(context, api, folderName, name, lf, rf.modified)
                        if (r && newerConflict) SyncLog.record(context, SyncState.BACKEND_NAS, SyncLog.KIND_OP, folderName, name, true, "conflict-newer:local")
                        ok = r && ok
                    }
                    // 合意記録が無いファイル（初回同期・記録が失われた後の再同期）は、
                    // 時刻がほぼ同じでも中身が違うものを黙って同期済みにせず、競合と
                    // して残す（後で選べるように。CloudSync と同じ）
                    agreed == null &&
                        conflictPolicy(context) != SyncMeta.ConflictPolicy.NEWER &&
                        firstSyncContentDiffers(context, api, folderName, name, lf, rf) -> {
                        if (!handleConflict(context, api, folderName, name, lf, rf, localDir, remote)) ok = false
                    }
                    else -> {
                        // ほぼ同じ時刻：同期済みとみなす。合意時刻が無ければここで記録する
                        if (newerConflict) SyncLog.record(context, SyncState.BACKEND_NAS, SyncLog.KIND_OP, folderName, name, true, "conflict-newer:sametime")
                        if (agreed == null) SyncState.setAgreed(context, SyncState.BACKEND_NAS, folderName, name, lf.lastModified())
                        // 更新端末の控えが無いときだけ、サイドカーを取りに行く（項目8）
                        if (SyncMeta.deviceFor(context, SyncMeta.PROVIDER_NAS, folderName, name) == null) {
                            fetchDevice(context, api, folderName, name, remote)
                        }
                        SyncState.removeConflict(context, SyncState.BACKEND_NAS, folderName, name)
                        SyncState.clearDiverged(context, SyncState.BACKEND_NAS, folderName, name)
                    }
                }
            }.onFailure {
                ok = false
                SyncLog.record(context, SyncState.BACKEND_NAS, SyncLog.KIND_OP, folderName, name, false, "file-error",
                    SyncLog.encodeReason(SyncLog.REASON_ERROR, it.message ?: it.javaClass.simpleName))
            }
            // 進捗は「処理した件数」で数える（CloudSync と同じ）
            SyncProgress.tick(SyncState.BACKEND_NAS, name)
        }
        for ((name, lf) in localByName) {
            runCatching {
                if (name in remote) return@runCatching
                // 遠隔側と同じく、「\」を含む端末側の名前も扱わない
                // （上げると別フォルダへ化けて、端末側の元と対応しなくなるため）
                if ('\\' in name) return@runCatching
                if (name in caseDupes) return@runCatching
                if (SyncState.isExcludedFile(context, SyncState.BACKEND_NAS, folderName, name)) return@runCatching
                if (SyncState.isPlayingFile(context, folderName, name)) return@runCatching
                // 同期先で消したファイルは、端末側がそれから変わっていないうちは上げ直さない
                if (SyncState.remoteDeletedBlocks(context, SyncState.BACKEND_NAS, folderName, name, lf)) return@runCatching
                if (SyncState.hasConflict(context, SyncState.BACKEND_NAS, folderName, name)) return@runCatching
                // 1 ファイルの例外で分類の残りを飛ばさない。
                // 合意時刻は送信前に読んだ時刻を使う（CloudSync と同じ）
                val sentModified = lf.lastModified()
                val r = runCatching { uploadOne(context, api, folderName, lf) }
                    .onFailure {
                        SyncLog.record(context, SyncState.BACKEND_NAS, SyncLog.KIND_OP, folderName, name, false, "file-error",
                            SyncLog.encodeReason(SyncLog.REASON_ERROR, it.message ?: it.javaClass.simpleName))
                    }
                    .getOrDefault(false)
                if (r) {
                    SyncState.setAgreed(context, SyncState.BACKEND_NAS, folderName, name, placedModified(sentModified))
                    pushDevice(context, api, folderName, lf)
                }
                ok = r && ok
            }
            if (name !in remote) SyncProgress.tick(SyncState.BACKEND_NAS, name)
        }
        return ok
    }

    /**
     * 送信して合意を記録する（従来の送信分岐の処理＋分かれた合意の消去）。
     * 通常の送信が済めば、正本はそろったので分かれた合意（項目35）も消す。
     */
    private fun uploadAligned(context: Context, api: SmbApi, folderName: String, name: String, lf: File, rfModified: Long): Boolean {
        // 時刻だけが動いたファイル（中身は合意した版と同一で、同期先も合意から
        // 動いていない）は送り直さない（CloudSync と同じ。2026-12-28）
        val agreedT = SyncState.agreed(context, SyncState.BACKEND_NAS, folderName, name)
        if (agreedT != null && kotlin.math.abs(rfModified - agreedT) <= TOLERANCE_MS &&
            SyncState.diverged(context, SyncState.BACKEND_NAS, folderName, name) == null &&
            SyncState.agreedContentMatches(context, SyncState.BACKEND_NAS, folderName, name, lf)
        ) {
            runCatching { lf.setLastModified(rfModified) }
            SyncState.setAgreed(context, SyncState.BACKEND_NAS, folderName, name, rfModified)
            SyncState.removeConflict(context, SyncState.BACKEND_NAS, folderName, name)
            SyncState.clearDiverged(context, SyncState.BACKEND_NAS, folderName, name)
            return true
        }
        // 合意時刻は送信前に読んだ時刻を使う（送信後に読み直すと、送信中に
        // 変わった分まで合意済みになり、変化が検出されなくなるため）。
        // ただし同期先が実際に付けた時刻を読み戻せたときはそちらを使う
        // （F-468：サーバーが時刻を丸める・無視すると、合意時刻と次回の一覧が
        // 食い違い、変わっていないファイルが変わったように見えるため）
        val sentModified = lf.lastModified()
        val r = uploadOne(context, api, folderName, lf, fpName = name)
        if (r) {
            SyncState.setAgreed(context, SyncState.BACKEND_NAS, folderName, name, placedModified(sentModified))
            pushDevice(context, api, folderName, lf)
            SyncState.removeConflict(context, SyncState.BACKEND_NAS, folderName, name)
            SyncState.clearDiverged(context, SyncState.BACKEND_NAS, folderName, name)
        }
        return r
    }

    /** 直近の送信で同期先が実際に付けた更新時刻（uploadOne が控える。読み戻せなければ 0） */
    @Volatile private var lastPlacedMs = 0L

    /** 合意時刻に使う時刻：読み戻せた同期先の実時刻があればそちら、無ければ [fallback] */
    private fun placedModified(fallback: Long): Long = lastPlacedMs.takeIf { it > 0L } ?: fallback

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
        // 競合の検出自体を記録へ残す（POPUP の競合も記録画面で追える
        // ように。同じ競合で繰り返し呼ばれるため重複は抑える。F-096）
        val lastConflictLog = SyncLog.entries(context, SyncState.BACKEND_NAS)
            .firstOrNull { it.folder == folderName && it.name == name }
        if (lastConflictLog == null || lastConflictLog.detail != "conflict") {
            SyncLog.record(context, SyncState.BACKEND_NAS, SyncLog.KIND_OP, folderName, name, true, "conflict")
        }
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
        // 競合コピー自体は「両方残す」の対象にしない（コピーから次の世代の
        // コピーが生えないように。選択ポップアップ側で解決する。F-091）
        if (SyncState.conflictBaseName(name) != name) return false
        // 前回のやり直しでは、既にそろっている側のコピーを作り直さない（F-094）
        val localBase = SyncState.conflictCopyBaseName(name, remoteDevice ?: "remote", rf.modified)
        val localBaseFile = File(localDir, localBase)
        if (!(localBaseFile.isFile && kotlin.math.abs(localBaseFile.lastModified() - rf.modified) <= TOLERANCE_MS)) {
            val localCopyName = SyncState.conflictCopyName(name, remoteDevice ?: "remote", rf.modified) { candidate ->
                File(localDir, candidate).exists() || candidate in remote
            }
            if (!download(context, api, folderName, name, rf, File(localDir, localCopyName))) return false
        }
        // 同期先側も同じ（F-094。ステートは圧縮形のため長さでは確かめない）
        val remoteBase = SyncState.conflictCopyBaseName(name, SyncMeta.deviceName(context), lf.lastModified())
        val remoteExisting = remote[remoteBase]
        if (remoteExisting != null && folderName != SyncState.FOLDER_STATES && remoteExisting.size == lf.length()) {
            SyncLog.record(context, SyncState.BACKEND_NAS, SyncLog.KIND_BOTH, folderName, name, true)
            return true
        }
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
        // 競合の検出自体を記録へ残す（POPUP の競合も記録画面で追える
        // ように。同じ競合で繰り返し呼ばれるため重複は抑える。F-096）
        val lastConflictLog = SyncLog.entries(context, SyncState.BACKEND_NAS)
            .firstOrNull { it.folder == folderName && it.name == name }
        if (lastConflictLog == null || lastConflictLog.detail != "conflict") {
            SyncLog.record(context, SyncState.BACKEND_NAS, SyncLog.KIND_OP, folderName, name, true, "conflict")
        }
        SyncState.addConflict(context, SyncState.Conflict(
            SyncState.BACKEND_NAS, folderName, name,
            lf.lastModified(), rf.modified, null, rf.size, null, lf.length()))
        return conflictPolicy(context) != SyncMeta.ConflictPolicy.BOTH
    }

    /** プラグイン版の「両方残す」（項目35。CloudSync と同じ作り） */
    private fun keepBothPlugins(context: Context, api: SmbApi, folderName: String, name: String, lf: File, rf: SmbApi.Remote, remote: Map<String, SmbApi.Remote>): Boolean {
        val remoteDevice = SyncMeta.deviceFor(context, SyncMeta.PROVIDER_NAS, folderName, name)
        // 競合コピー自体は「両方残す」の対象にしない（コピーから次の世代の
        // コピーが生えないように。選択ポップアップ側で解決する。F-091）
        if (SyncState.conflictBaseName(name) != name) return false
        val localBase = SyncState.conflictCopyBaseName(name, remoteDevice ?: "remote", rf.modified)
        val localBaseTarget = SyncExtra.pluginLocalTarget(context, localBase)
        if (!(localBaseTarget != null && localBaseTarget.isFile && kotlin.math.abs(localBaseTarget.lastModified() - rf.modified) <= TOLERANCE_MS)) {
            val localCopyName = SyncState.conflictCopyName(name, remoteDevice ?: "remote", rf.modified) { candidate ->
                candidate in remote || (SyncExtra.pluginLocalTarget(context, candidate)?.exists() == true)
            }
            val target = SyncExtra.pluginLocalTarget(context, localCopyName) ?: return false
            target.parentFile?.mkdirs()
            if (!download(context, api, folderName, name, rf, target)) return false
        }
        val remoteBase = SyncState.conflictCopyBaseName(name, SyncMeta.deviceName(context), lf.lastModified())
        val remoteExisting = remote[remoteBase]
        if (remoteExisting != null && remoteExisting.size == lf.length()) {
            SyncLog.record(context, SyncState.BACKEND_NAS, SyncLog.KIND_BOTH, folderName, name, true)
            return true
        }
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

    // ---- プラグイン（項目26。syncDir と同じ規則を、平らな名前で扱う） ----

    /**
     * 初回同期で、時刻がほぼ同じファイルの中身が違うか。NAS 側にハッシュが
     * 無いため、大きさが違うときは違い確定、大きさが同じ（または分からない）
     * ときは同期先ファイルを読んでハッシュで比べる。ステートは同期先が
     * 圧縮形のため大きさでは比べられず、読んだバイト列を展開してから比べる。
     * 読み取り・展開・ハッシュのいずれかが失敗したときは、等しいと確認
     * できないので違うものとして扱う（競合側に倒す）。初回以外からは
     * 呼ばれないので、通常の同期の判定には影響しない。
     */
    private fun firstSyncContentDiffers(context: Context, api: SmbApi, folderName: String, name: String, lf: File, rf: SmbApi.Remote): Boolean {
        if (folderName != SyncState.FOLDER_STATES && rf.size >= 0 && lf.length() != rf.size) return true
        val dir = File(context.cacheDir, "firstcmp/nas").apply { mkdirs() }
        val tmp = File(dir, lf.name + ".cmp")
        val plain = File(dir, lf.name + ".cmp.plain")
        tmp.delete(); plain.delete()
        try {
            if (!api.download(folderName, name, tmp)) return true
            var remote = tmp
            if (folderName == SyncState.FOLDER_STATES && StateZip.isPacked(tmp)) {
                if (!StateZip.unpack(tmp, plain)) return true
                remote = plain
            }
            if (remote.length() != lf.length()) return true
            val remoteHash = runCatching { StateDelta.sha256Hex(remote) }.getOrNull() ?: return true
            val localHash = runCatching { StateDelta.sha256Hex(lf) }.getOrNull() ?: return true
            return remoteHash != localHash
        } finally {
            tmp.delete(); plain.delete()
        }
    }

    /** プラグインの同期（入れ子を [SyncExtra] の同期名で平らに扱う。判定は syncDir と同じ） */
    private fun syncPlugins(context: Context, api: SmbApi, firstSync: Boolean = false): Boolean {
        val folderName = SyncExtra.FOLDER_PLUGINS
        if (!api.ensureDir(folderName)) return false
        val remote = api.listFiles(folderName) ?: return false
        // 分類フォルダの同一性確認（F-025 の残り：syncDir と同じ。プラグイン
        // 分類だけ確認が無く、フォルダが作り直されても旧い記録で判断していた）
        if (FOLDER_ID_MARKER !in remote) {
            val hadRecords = SyncState.hasFolderRecords(context, SyncState.BACKEND_NAS, folderName)
            val marked = writeFolderMarker(context, api, folderName)
            if (hadRecords && marked) {
                SyncState.clearFolderRecords(context, SyncState.BACKEND_NAS, folderName)
                SyncMeta.clearProviderFolder(context, SyncMeta.PROVIDER_NAS, folderName)
            }
        }
        val locals = SyncExtra.pluginLocalFiles(context)
        // 大文字小文字だけが違う名前の組は syncDir と同じく触らない（F-243 の残り）
        val caseDupes = SyncState.caseDuplicateNames(remote.keys + locals.keys)
        SyncProgress.begin(SyncState.BACKEND_NAS, folderName, remote.size + locals.keys.count { it !in remote })
        var ok = true
        for ((name, rf) in remote) {
            runCatching {
                if (!syncable(name)) return@runCatching
                // 解釈できない遠隔名は、削除（猶予切れ・伝播）の対象にもしない
                if (SyncExtra.pluginParts(name) == null) return@runCatching
                if ('\\' in name) return@runCatching
                if (SyncExtra.isExcludedPlugin(context, SyncState.BACKEND_NAS, name)) return@runCatching
                if (name in caseDupes) {
                    val lastDupe = SyncLog.entries(context, SyncState.BACKEND_NAS)
                        .firstOrNull { it.folder == folderName && it.name == name }
                    if (lastDupe == null || lastDupe.detail != "caseduplicate") {
                        SyncLog.record(context, SyncState.BACKEND_NAS, SyncLog.KIND_OP, folderName, name, false, "caseduplicate")
                    }
                    return@runCatching
                }
                // 競合コピーは通常のプラグインとして扱わない（F-089。CloudSync と同じ）
                if (SyncState.conflictBaseName(name) != name) return@runCatching
                val lf = locals[name]
                val agreed = SyncState.agreed(context, SyncState.BACKEND_NAS, folderName, name)
                val div = SyncState.diverged(context, SyncState.BACKEND_NAS, folderName, name)
                // 「新しい方を残す」のとき競合が時刻比べで片方へ寄る印（F-098。syncDir と同じ）
                val newerConflict = lf != null && conflictPolicy(context) == SyncMeta.ConflictPolicy.NEWER &&
                    ((agreed != null && SyncState.bothChanged(lf.lastModified(), rf.modified, agreed)) ||
                        (div != null && kotlin.math.abs(lf.lastModified() - div.first) > TOLERANCE_MS &&
                            kotlin.math.abs(rf.modified - div.second) > TOLERANCE_MS))
                when {
                    lf == null -> {
                        // 消したゲームの猶予（項目45。プラグインも同じ門番を通す）
                        val grace = SyncGrace.gate(context, SyncState.BACKEND_NAS, folderName, name)
                        if (grace == SyncGrace.HOLD) return@runCatching
                        if (grace == SyncGrace.EXPIRED) {
                            // 競合の控えがある・合意から同期先が変わっている・合意が
                            // 無い場合は消さない（syncDir と同じ規則）
                            if (SyncState.hasConflict(context, SyncState.BACKEND_NAS, folderName, name)) return@runCatching
                            if (agreed == null || kotlin.math.abs(rf.modified - agreed) > TOLERANCE_MS) return@runCatching
                            val r = api.delete(folderName, name)
                            if (r) {
                                SyncState.clearAgreed(context, SyncState.BACKEND_NAS, folderName, name)
                                SyncState.clearDiverged(context, SyncState.BACKEND_NAS, folderName, name)
                            }
                            ok = r && ok
                            return@runCatching
                        }
                        if (SyncState.hasConflict(context, SyncState.BACKEND_NAS, folderName, name)) return@runCatching
                        if (propagateDeletes(context) && agreed != null &&
                            kotlin.math.abs(rf.modified - agreed) <= TOLERANCE_MS
                        ) {
                            val r = api.delete(folderName, name)
                            if (r) {
                                SyncState.clearAgreed(context, SyncState.BACKEND_NAS, folderName, name)
                                SyncState.clearDiverged(context, SyncState.BACKEND_NAS, folderName, name)
                            }
                            ok = r && ok
                            return@runCatching
                        }
                        val target = SyncExtra.pluginLocalTarget(context, name) ?: return@runCatching
                        val r = download(context, api, folderName, name, rf, target, expectedLocalModified = 0L)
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
                        val r = uploadAligned(context, api, folderName, name, lf, rf.modified)
                        ok = r && ok
                    }
                    div != null && kotlin.math.abs(rf.modified - div.second) > TOLERANCE_MS && kotlin.math.abs(lf.lastModified() - div.first) <= TOLERANCE_MS -> {
                        val r = download(context, api, folderName, name, rf, lf, expectedLocalModified = lf.lastModified())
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
                        val r = download(context, api, folderName, name, rf, lf, expectedLocalModified = lf.lastModified())
                        if (r) {
                            SyncState.setAgreed(context, SyncState.BACKEND_NAS, folderName, name, rf.modified)
                            SyncState.removeConflict(context, SyncState.BACKEND_NAS, folderName, name)
                            SyncState.clearDiverged(context, SyncState.BACKEND_NAS, folderName, name)
                            if (newerConflict) SyncLog.record(context, SyncState.BACKEND_NAS, SyncLog.KIND_OP, folderName, name, true, "conflict-newer:remote")
                        }
                        ok = r && ok
                    }
                    lf.lastModified() > rf.modified + TOLERANCE_MS -> {
                        val r = uploadAligned(context, api, folderName, name, lf, rf.modified)
                        if (r && newerConflict) SyncLog.record(context, SyncState.BACKEND_NAS, SyncLog.KIND_OP, folderName, name, true, "conflict-newer:local")
                        ok = r && ok
                    }
                    // 初回同期だけ：合意記録が無いファイルは、中身が違うものを競合として残す
                    firstSync && agreed == null &&
                        conflictPolicy(context) != SyncMeta.ConflictPolicy.NEWER &&
                        firstSyncContentDiffers(context, api, folderName, name, lf, rf) -> {
                        if (!handlePluginConflict(context, api, folderName, name, lf, rf, remote)) ok = false
                    }
                    else -> {
                        if (newerConflict) SyncLog.record(context, SyncState.BACKEND_NAS, SyncLog.KIND_OP, folderName, name, true, "conflict-newer:sametime")
                        if (agreed == null) SyncState.setAgreed(context, SyncState.BACKEND_NAS, folderName, name, lf.lastModified())
                        SyncState.removeConflict(context, SyncState.BACKEND_NAS, folderName, name)
                        SyncState.clearDiverged(context, SyncState.BACKEND_NAS, folderName, name)
                    }
                }
            }.onFailure {
                ok = false
                SyncLog.record(context, SyncState.BACKEND_NAS, SyncLog.KIND_OP, folderName, name, false, "file-error",
                    SyncLog.encodeReason(SyncLog.REASON_ERROR, it.message ?: it.javaClass.simpleName))
            }
            SyncProgress.tick(SyncState.BACKEND_NAS, name)
        }
        for ((name, lf) in locals) {
            runCatching {
                if (name in remote) return@runCatching
                if ('\\' in name) return@runCatching
                if (name in caseDupes) return@runCatching
                if (SyncExtra.isExcludedPlugin(context, SyncState.BACKEND_NAS, name)) return@runCatching
                if (SyncState.remoteDeletedBlocks(context, SyncState.BACKEND_NAS, folderName, name, lf)) return@runCatching
                if (SyncState.hasConflict(context, SyncState.BACKEND_NAS, folderName, name)) return@runCatching
                // 1 ファイルの例外で分類の残りを飛ばさない。
                // 合意時刻は送信前に読んだ時刻を使う（syncDir と同じ）
                val sentModified = lf.lastModified()
                val r = runCatching { uploadOne(context, api, folderName, lf) }
                    .onFailure {
                        SyncLog.record(context, SyncState.BACKEND_NAS, SyncLog.KIND_OP, folderName, name, false, "file-error",
                            SyncLog.encodeReason(SyncLog.REASON_ERROR, it.message ?: it.javaClass.simpleName))
                    }
                    .getOrDefault(false)
                if (r) SyncState.setAgreed(context, SyncState.BACKEND_NAS, folderName, name, placedModified(sentModified))
                ok = r && ok
            }
            if (name !in remote) SyncProgress.tick(SyncState.BACKEND_NAS, name)
        }
        return ok
    }

    // ---- プレビュー（項目20：何も変えずに、次の同期の内訳を計算する） ----

    fun previewSync(context: Context, onDone: (List<SyncPreview.Item>?) -> Unit) {
        val app = context.applicationContext
        executor.execute {
            val out = runCatching {
                // 同期の実行中は計算しない（CloudSync と同じ）
                if (syncing.get()) null
                // 手動操作でも接続先の照合を先に行う（旧サーバーの記録で判断しない）
                else {
                    runCatching { checkBackendIdentity(app) }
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
                    if (failed) null else items
                    }
                }
            }.getOrNull()
            Handler(Looper.getMainLooper()).post { onDone(out) }
        }
    }

    /** 1 分類分のプレビュー（syncDir と同じ判定＝共通の [SyncPreview.judge]。フォルダは作らない） */
    private fun previewDir(
        context: Context,
        api: SmbApi,
        folderName: String,
        localDir: File,
        filter: (File) -> Boolean
    ): List<SyncPreview.Item>? {
        // 一覧が取れないとき：フォルダ自体が無いなら空、あるのに取れないなら
        // 全体の失敗として返す（「何も無い」と誤って出さない）
        val remote = api.listFiles(folderName)
            ?: return if (api.dirExists(folderName) == false) emptyList() else null
        val locals = (localDir.listFiles() ?: emptyArray()).filter { it.isFile && filter(it) }
        val localByName = locals.associateBy { it.name }
        // 名前の付け替え待ちがある分類は、付け替え後の名前で判定する（実同期は
        // 付け替えを先に済ませてから判断するため。CloudSync と同じ）
        val renames = SyncRename.pendingRemoteRenames(context, SyncState.BACKEND_NAS)
            .filter { it.folder == folderName }
        val toNew = renames.associate { it.oldName to it.newName }
        val toOld = renames.associate { it.newName to it.oldName }
        val out = ArrayList<SyncPreview.Item>()
        for ((rawName, rf) in remote) {
            if (!syncable(rawName)) continue
            val name = toNew[rawName] ?: rawName
            if (!SyncState.remoteNameFits(folderName, name)) continue
            if ('\\' in name) continue
            if (rf.modified <= 0L) continue // 時刻が取れない版は判定しない（F-006）
            if (SyncState.isExcludedFile(context, SyncState.BACKEND_NAS, folderName, name)) continue
            if (SyncState.isPlayingFile(context, folderName, name)) continue
            val lf = localByName[name]
            val agreed = SyncState.agreed(context, SyncState.BACKEND_NAS, folderName, name)
            val div = SyncState.diverged(context, SyncState.BACKEND_NAS, folderName, name)
            val action = SyncPreview.judge(
                hasConflict = SyncState.hasConflict(context, SyncState.BACKEND_NAS, folderName, name),
                localTime = lf?.lastModified(),
                remoteTime = rf.modified,
                agreed = agreed,
                diverged = div,
                policy = conflictPolicy(context),
                propagate = propagateDeletes(context),
                grace = if (lf == null) SyncGrace.gate(context, SyncState.BACKEND_NAS, folderName, name) else 0,
                protectedFile = SyncExtra.isProtectedFile(context, folderName, name),
                contentDiffers = { lf != null && firstSyncContentDiffers(context, api, folderName, name, lf, rf) }
            )
            if (action != null) out += SyncPreview.Item(folderName, name, action)
        }
        for ((name, lf) in localByName) {
            if (name in remote || toOld[name] in remote) continue
            if (SyncState.isExcludedFile(context, SyncState.BACKEND_NAS, folderName, name)) continue
            if (SyncState.isPlayingFile(context, folderName, name)) continue
            val action = SyncPreview.judgeLocalOnly(
                hasConflict = SyncState.hasConflict(context, SyncState.BACKEND_NAS, folderName, name),
                remoteDeletedBlocks = SyncState.remoteDeletedBlocks(context, SyncState.BACKEND_NAS, folderName, name, lf)
            )
            if (action != null) out += SyncPreview.Item(folderName, name, action)
        }
        return out
    }

    private fun previewPlugins(context: Context, api: SmbApi): List<SyncPreview.Item>? {
        val folderName = SyncExtra.FOLDER_PLUGINS
        val remote = api.listFiles(folderName)
            ?: return if (api.dirExists(folderName) == false) emptyList() else null
        val locals = SyncExtra.pluginLocalFiles(context)
        val firstSync = !SyncFirstSetup.hasCompleted(context, SyncState.BACKEND_NAS)
        val out = ArrayList<SyncPreview.Item>()
        for ((name, rf) in remote) {
            if (!syncable(name)) continue
            if (SyncExtra.isExcludedPlugin(context, SyncState.BACKEND_NAS, name)) continue
            if (rf.modified <= 0L) continue // 時刻が取れない版は判定しない（F-006）
            if (SyncState.conflictBaseName(name) != name) continue // 競合コピーは対象外（F-089）
            val lf = locals[name]
            val agreed = SyncState.agreed(context, SyncState.BACKEND_NAS, folderName, name)
            val div = SyncState.diverged(context, SyncState.BACKEND_NAS, folderName, name)
            val action = SyncPreview.judge(
                hasConflict = SyncState.hasConflict(context, SyncState.BACKEND_NAS, folderName, name),
                localTime = lf?.lastModified(),
                remoteTime = rf.modified,
                agreed = agreed,
                diverged = div,
                policy = conflictPolicy(context),
                propagate = propagateDeletes(context),
                grace = if (lf == null) SyncGrace.gate(context, SyncState.BACKEND_NAS, folderName, name) else 0,
                protectedFile = false,
                contentDiffers = { firstSync && lf != null && firstSyncContentDiffers(context, api, folderName, name, lf, rf) }
            )
            if (action != null) out += SyncPreview.Item(folderName, name, action)
        }
        for ((name, lf) in locals) {
            if (name in remote) continue
            if (SyncExtra.isExcludedPlugin(context, SyncState.BACKEND_NAS, name)) continue
            val action = SyncPreview.judgeLocalOnly(
                hasConflict = SyncState.hasConflict(context, SyncState.BACKEND_NAS, folderName, name),
                remoteDeletedBlocks = SyncState.remoteDeletedBlocks(context, SyncState.BACKEND_NAS, folderName, name, lf)
            )
            if (action != null) out += SyncPreview.Item(folderName, name, action)
        }
        return out
    }

    /** NAS から受ける（結果は同期の記録へ残す。項目13） */
    private fun download(context: Context, api: SmbApi, folderName: String, name: String, rf: SmbApi.Remote, target: File, forcePlugin: Boolean = false, expectedLocalModified: Long = -1L): Boolean {
        // 進捗の件数は、呼び出し側の分類ループが「処理したファイル」として数える
        // プラグインは、受けてから検証・定義比べを行い、採用しないものは戻す（CloudSync と同じ）
        val isPlugin = folderName == SyncExtra.FOLDER_PLUGINS && !forcePlugin
        val localFp = if (isPlugin && target.isFile) SyncExtra.pluginFingerprintOf(target) else null
        val localMtime = if (isPlugin) target.lastModified() else 0L
        // ゲーム別設定の受け取り：端末固有の値はこの端末のものを残すため、
        // 上書き前の端末側の内容を控えておく（CloudSync と同じ）
        val isSettingsXml = folderName == SyncState.FOLDER_SETTINGS &&
            name.startsWith("game_") && name.endsWith(".xml") && !name.contains(".conflict-")
        val prevSettingsBytes = if (isSettingsXml && target.isFile) {
            runCatching { target.readBytes() }.getOrNull()
        } else null
        var r = downloadInner(context, api, folderName, name, rf, target, expectedLocalModified)
        // 失敗の理由（downloadInner が段階ごとに残す。取れなければ段階名で残す）
        val failReason = if (r) "" else lastTransferReason.ifEmpty {
            SyncLog.encodeReason(SyncLog.REASON_ERROR, "download")
        }
        lastTransferReason = ""
        if (r) {
            // 受けた後の端末側ファイルの書き換えは端末側の鍵の中で行う
            // （CloudSync と同じ）
            r = SyncLock.withLocalLock {
                var ok = true
                if (isPlugin) {
                    when (SyncExtra.judgePluginDownload(context, target, localFp, conflictPolicy(context) == SyncMeta.ConflictPolicy.NEWER)) {
                        SyncExtra.PluginAccept.ACCEPT -> {}
                        SyncExtra.PluginAccept.REJECT -> {
                            SyncExtra.rollbackPluginDownload(target, localMtime)
                            ok = false
                        }
                        SyncExtra.PluginAccept.CONFLICT -> {
                            SyncExtra.rollbackPluginDownload(target, localMtime)
                            SyncState.addConflict(context, SyncState.Conflict(
                                SyncState.BACKEND_NAS, folderName, name,
                                localMtime, rf.modified, null, rf.size,
                                SyncMeta.deviceFor(context, SyncMeta.PROVIDER_NAS, folderName, name), target.length()))
                            ok = false
                        }
                    }
                }
                if (ok && isSettingsXml) {
                    // 端末固有キーを端末側の値へ戻し、時刻は NAS 側に合わせ直す
                    SyncState.mergeSettingsDownload(target, prevSettingsBytes)
                    // 型違いの項目は落とす（CloudSync と同じ歯止め）
                    QrShare.sanitizeGameSettingsFile(context, target)
                    target.setLastModified(rf.modified)
                }
                ok
            }
        }
        if (r) {
            runDownCount++
            // 合意した内容の指紋を、受けた版の端末側ファイルで残す
            SyncState.noteAgreedContent(context, SyncState.BACKEND_NAS, folderName, name, target)
        }
        SyncLog.record(context, SyncState.BACKEND_NAS, SyncLog.KIND_DOWN, folderName, name, r, "", failReason)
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
    private fun downloadInner(context: Context, api: SmbApi, folderName: String, name: String, rf: SmbApi.Remote, target: File, expectedLocalModified: Long = -1L): Boolean {
        // 端末側の空き確認（F-458。CloudSync と同じ）
        if (rf.size > 0) {
            val parent = target.parentFile
            val free = if (parent == null) Long.MAX_VALUE else runCatching {
                android.os.StatFs(parent.path).availableBytes
            }.getOrDefault(Long.MAX_VALUE)
            if (rf.size > free) {
                lastTransferReason = SyncLog.encodeReason(SyncLog.REASON_ERROR, "space")
                return false
            }
        }
        val tmp = File(target.parentFile, target.name + ".mgbatmp")
        val p = prefs(context)
        val key = "dl|$folderName|$name"
        val want = "${rf.size}|${rf.modified}"
        var resumeFrom = 0L
        if (rf.size > 0 && tmp.exists() && p.safeString(key) == want) {
            val len = tmp.length()
            if (len in 1 until rf.size) resumeFrom = len
            else if (len == rf.size) resumeFrom = len // 受け切り済み（下の照合へ進む）
        }
        if (resumeFrom < rf.size) {
            p.edit().putString(key, want).apply()
            if (!api.download(folderName, name, tmp, resumeFrom)) {
                lastTransferReason = SyncLog.encodeReason(SyncLog.REASON_ERROR, "download")
                // 受けかけは次回のために残す（何も受けられなかったときだけ片付ける）
                if (tmp.length() == 0L) { tmp.delete(); p.edit().remove(key).apply() }
                return false
            }
        }
        if (rf.size >= 0 && tmp.length() != rf.size) {
            lastTransferReason = SyncLog.encodeReason(SyncLog.REASON_ERROR, "size")
            tmp.delete(); p.edit().remove(key).apply(); return false
        }
        p.edit().remove(key).apply()
        // 中身の照合（F-467）：長さだけでは黙った化けを見抜けないため、
        // もう 1 回受けた版とハッシュで照らす。合わなければ最初から
        // 1 回だけ受け直し、それでも合わなければ置かない
        if (!verifyDownloaded(context, api, folderName, name, tmp)) {
            tmp.delete()
            if (!api.download(folderName, name, tmp)) {
                lastTransferReason = SyncLog.encodeReason(SyncLog.REASON_ERROR, "download")
                if (tmp.length() == 0L) tmp.delete()
                return false
            }
            if (rf.size >= 0 && tmp.length() != rf.size) {
                lastTransferReason = SyncLog.encodeReason(SyncLog.REASON_ERROR, "size")
                tmp.delete(); return false
            }
            if (!verifyDownloaded(context, api, folderName, name, tmp)) {
                lastTransferReason = SyncLog.encodeReason(SyncLog.REASON_ERROR, "verify")
                tmp.delete(); return false
            }
        }
        var incoming = tmp
        // 展開はステート分類だけ（圧縮形で送られるのはステートだけ。他の分類で
        // 目印バイトから始まる正規ファイルを壊れた圧縮形と誤認しないため）
        if (folderName == SyncState.FOLDER_STATES && StateZip.isPacked(tmp)) {
            val plain = File(target.parentFile, target.name + ".mgbatmp2")
            if (!StateZip.unpack(tmp, plain)) {
                // 展開できない版は理由を残す（黙って失敗を繰り返さない）
                lastTransferReason = SyncLog.encodeReason(SyncLog.REASON_PACKED_BROKEN)
                tmp.delete(); plain.delete(); return false
            }
            tmp.delete()
            incoming = plain
        }
        // ここから先は端末側ファイルへの反映だけなので、端末側の鍵
        // （SyncLock.localLock）の中で行う（CloudSync と同じ）。判断した時点
        // から端末側が変わっていたら上書きしない
        return SyncLock.withLocalLock {
            if (expectedLocalModified >= 0L) {
                val cur = if (target.exists()) target.lastModified() else 0L
                if (cur != expectedLocalModified) {
                    lastTransferReason = SyncLog.encodeReason(SyncLog.REASON_ERROR, "changed")
                    incoming.delete()
                    return@withLocalLock false
                }
            }
            // 初期化形のセーブは、実データのある端末側を押しつぶさない（CloudSync と同じ）
            if (folderName == SyncState.FOLDER_SAVES && target.exists() &&
                (target.name.endsWith(".sav") || target.name.endsWith(".srm")) &&
                runCatching { SaveConvert.looksEmpty(incoming.readBytes()) }.getOrDefault(false) &&
                runCatching { target.length() > 0 && !SaveConvert.looksEmpty(target.readBytes()) }.getOrDefault(false)
            ) { incoming.delete(); return@withLocalLock false }
            // 予備（.beforesync）が作れない場合は受け取りを進めない（予備なしで
            // 端末側の唯一の写しを上書きしないため。F-255）
            if (target.exists() && !runCatching { target.copyTo(File(target.parentFile, target.name + ".beforesync"), overwrite = true); true }.getOrDefault(false)) {
                lastTransferReason = SyncLog.encodeReason(SyncLog.REASON_ERROR, "backup")
                incoming.delete(); return@withLocalLock false
            }
            val moved = runCatching {
                if (incoming.renameTo(target)) true
                else { incoming.copyTo(target, overwrite = true); incoming.delete(); true }
            }.getOrDefault(false)
            if (!moved) {
                lastTransferReason = SyncLog.encodeReason(SyncLog.REASON_ERROR, "place")
                incoming.delete(); return@withLocalLock false
            }
            target.setLastModified(rf.modified)
            // 時刻を合わせられなかった場合は成功として返さない：合意時刻が
            // 実物の時刻と違うまま記録されると、次回に誤った新旧で判断される
            // （F-009）。中身は既に同期先の版になっているため、次回は時刻の
            // 違いで再判定される
            if (kotlin.math.abs(target.lastModified() - rf.modified) > TOLERANCE_MS) {
                lastTransferReason = SyncLog.encodeReason(SyncLog.REASON_ERROR, "settime")
                return@withLocalLock false
            }
            true
        }
    }

    /**
     * 同期の送信 1 件分（項目13・項目15・項目17）。ステートは圧縮した一時ファイルを
     * 送る。照合で送り直しが起きたら、その結果も記録へ残す。サイドカーの送信
     * （項目8の pushDevice）は対象外で、従来どおり api.upload を直接使う。
     */
    private fun uploadOne(context: Context, api: SmbApi, folderName: String, lf: File, fpName: String = lf.name): Boolean {
        lastPlacedMs = 0L
        // 送る中身は、端末側の鍵（SyncLock.localLock）の中で写しを取ってから
        // 送る（CloudSync と同じ。転送の最中に端末側ファイルが差し替わっても、
        // 途中で切れた中身を送らないため。写しは同じ名前・同じ更新時刻で
        // キャッシュ側に作る）
        val snap = SyncLock.withLocalLock {
            // 設定 XML は生きた SharedPreferences ファイル：未反映の書き込みを
            // 出し切らせてから写しを取る（CloudSync と同じ。2026-12-29）
            if (folderName == SyncState.FOLDER_SETTINGS) SyncState.flushSettingsWrites(context)
            runCatching {
                val dir = File(context.cacheDir, "syncsnap/nas").apply { mkdirs() }
                val s = File(dir, lf.name)
                lf.copyTo(s, overwrite = true)
                s.setLastModified(lf.lastModified())
                s
            }.getOrNull()
        }
        val src = snap ?: lf
        val packed = if (folderName == SyncState.FOLDER_STATES && StateZip.isStateName(lf.name)) {
            StateZip.packToTemp(context, src)
        } else null
        // 上書きされる版を上げた端末（履歴の帰属用。項目31。控えが無ければ null）
        val replacedDevice = SyncMeta.deviceFor(context, SyncMeta.PROVIDER_NAS, folderName, lf.name)
        val stored = packed ?: src
        val isState = folderName == SyncState.FOLDER_STATES && StateZip.isStateName(lf.name)
        // 大きいステートは、まず差分で送れないか試す（項目46）。差分にしない・
        // 差分が失敗したときは、従来どおり全体を送る
        var usedDelta = false
        var r = if (isState) tryDelta(context, api, folderName, stored, replacedDevice) else null
        if (r == true) usedDelta = true else r = api.upload(folderName, stored, replacedDevice)
        // 同期先が実際に付けた更新時刻の控え（F-468。対応表の送信で上書き
        // される前に取る。差分の経路は patchBlocks が同じ控えへ入れる）
        lastPlacedMs = api.lastPlacedModified
        // 中身の照合（F-467：NAS にはサーバー側のハッシュが無いため、送った
        // 版を読み戻してハッシュで照らす。CloudSync の verifyUploaded と同じ
        // 考え方。差分の経路は読み戻し照合済みなので対象外）
        if (r && !usedDelta) {
            if (!verifyRemoteCopy(context, api, folderName, stored)) {
                // 合わない：1 回だけ送り直す
                val r2 = api.upload(folderName, stored, replacedDevice)
                if (r2) lastPlacedMs = api.lastPlacedModified
                if (r2 && verifyRemoteCopy(context, api, folderName, stored)) {
                    SyncLog.record(context, SyncState.BACKEND_NAS, SyncLog.KIND_VERIFY, folderName, lf.name, true, "resent")
                } else {
                    // それでも合わない：壊れた写しを正本として残さず消し、
                    // 合意も記録せず失敗にする（次回の同期で送り直す）
                    runCatching { api.delete(folderName, lf.name) }
                    SyncLog.record(context, SyncState.BACKEND_NAS, SyncLog.KIND_VERIFY, folderName, lf.name, false, "mismatch")
                    r = false
                }
            }
        }
        // 保存形のブロック対応表を最新の状態へそろえる（次の差分の土台。失敗は無視）
        if (r && isState) pushBlockMap(context, api, folderName, stored)
        packed?.delete()
        if (r) {
            // 合意した内容の指紋は、送り終わった時点で端末側の実ファイルから
            // 取り直す（CloudSync と同じ。転送の間に実ファイルが変わっていたら、
            // 実際に送った版（写し）の中身で残す。2026-12-29）
            val noted = when {
                snap == null -> lf
                lf.isFile && lf.lastModified() == snap.lastModified() -> lf
                else -> snap
            }
            SyncState.noteAgreedContent(context, SyncState.BACKEND_NAS, folderName, fpName, noted)
        }
        snap?.delete()
        if (api.lastUploadResent) {
            SyncLog.record(context, SyncState.BACKEND_NAS, SyncLog.KIND_VERIFY, folderName, lf.name, r, "resent")
            api.lastUploadResent = false
        }
        if (r) runUpCount++
        SyncLog.record(context, SyncState.BACKEND_NAS, SyncLog.KIND_UP, folderName, lf.name, r, if (usedDelta) "delta" else "",
            if (r) "" else SyncLog.encodeReason(SyncLog.REASON_ERROR, "upload"))
        return r
    }

    /** 同期先へ送った版を読み戻し、送ったファイルとハッシュで照合する（F-467） */
    private fun verifyRemoteCopy(context: Context, api: SmbApi, folderName: String, stored: File): Boolean {
        val dir = File(context.cacheDir, "syncverify/nas").apply { mkdirs() }
        val back = File(dir, stored.name)
        val ok = runCatching {
            api.download(folderName, stored.name, back) &&
                back.length() == stored.length() &&
                StateDelta.sha256Hex(back) == StateDelta.sha256Hex(stored)
        }.getOrDefault(false)
        back.delete()
        return ok
    }

    /** 受けた一時ファイルを、もう 1 回受けた版とハッシュで照合する（F-467） */
    private fun verifyDownloaded(context: Context, api: SmbApi, folderName: String, name: String, tmp: File): Boolean {
        val dir = File(context.cacheDir, "syncverify/nas").apply { mkdirs() }
        val back = File(dir, "back-$name")
        val ok = runCatching {
            api.download(folderName, name, back) &&
                back.length() == tmp.length() &&
                StateDelta.sha256Hex(back) == StateDelta.sha256Hex(tmp)
        }.getOrDefault(false)
        back.delete()
        return ok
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
        val sc = remote[SyncMeta.sidecarName(name)]
        if (sc == null) {
            SyncMeta.clearDevice(context, SyncMeta.PROVIDER_NAS, folderName, name)
            SyncMeta.clearSidecarModified(context, SyncMeta.PROVIDER_NAS, folderName, name)
            return null
        }
        // サイドカーが前回取得した版のままなら、受け直さず控えを使う（F-463）
        if (SyncMeta.sidecarModified(context, SyncMeta.PROVIDER_NAS, folderName, name) == sc.modified) {
            SyncMeta.deviceFor(context, SyncMeta.PROVIDER_NAS, folderName, name)?.let { return it }
        }
        val tmp = SyncMeta.sidecarTempTarget(context, SyncMeta.PROVIDER_NAS, folderName, name)
        if (!api.download(folderName, SyncMeta.sidecarName(name), tmp)) {
            tmp.delete()
            return SyncMeta.deviceFor(context, SyncMeta.PROVIDER_NAS, folderName, name)
        }
        SyncMeta.consumeSidecarTemp(context, SyncMeta.PROVIDER_NAS, folderName, name)
        SyncMeta.recordSidecarModified(context, SyncMeta.PROVIDER_NAS, folderName, name, sc.modified)
        return SyncMeta.deviceFor(context, SyncMeta.PROVIDER_NAS, folderName, name)
    }

    /** 上げたファイルのサイドカー（更新端末の記録）も一緒に上げる（項目8）。失敗しても同期そのものは止めない */
    private fun pushDevice(context: Context, api: SmbApi, folderName: String, lf: File) {
        SyncMeta.recordDevice(context, SyncMeta.PROVIDER_NAS, folderName, lf.name, SyncMeta.deviceName(context))
        runCatching {
            val tmp = SyncMeta.writeSidecarTemp(context, SyncMeta.PROVIDER_NAS, folderName, lf.name, lf.lastModified())
            // 自分で上げたサイドカーは、その時刻で取得済みとして控える（F-463）
            if (api.upload(folderName, tmp)) {
                SyncMeta.recordSidecarModified(context, SyncMeta.PROVIDER_NAS, folderName, lf.name, lf.lastModified())
            }
        }
    }

    /** 端末側のフォルダ（分類名から。syncInternal と同じ置き場所） */
    private fun localDir(context: Context, folder: String): File = when (folder) {
        "settings" -> File(context.applicationInfo.dataDir, "shared_prefs")
        else -> UserData.dir(context, folder)
    }

    /** 同期名から端末側の実ファイルを引く（プラグインは saveedit 側。実在しなければ null） */
    private fun localSyncFile(context: Context, folder: String, name: String): File? =
        if (folder == SyncExtra.FOLDER_PLUGINS) SyncExtra.pluginLocalTarget(context, name)?.takeIf { it.isFile }
        else File(localDir(context, folder), name).takeIf { it.isFile }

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
            SyncLog.record(app, SyncState.BACKEND_NAS, SyncLog.KIND_OP, "", "", outcome.failedStep == 0,
                "test", if (outcome.failedStep == 0) "" else SyncLog.encodeReason(SyncLog.REASON_ERROR, outcome.error ?: ""))
            Handler(Looper.getMainLooper()).post { onDone(outcome) }
        }
    }

    /** 同期先に置かれているファイル 1 件分（項目30。CloudSync.BrowseFile と同じ形） */
    data class BrowseFile(val folder: String, val name: String, val modified: Long, val size: Long)

    /**
     * 同期先の全分類のファイル一覧を裏で取って返す。分類は使用量と同じ
     * 5 分類（チート・プラグインを含む）。1 分類の一覧が取れなくても、
     * 取れた分類分は返す（全部失敗のときだけ null）。
     */
    fun browseFiles(context: Context, onDone: (List<BrowseFile>?) -> Unit) {
        val app = context.applicationContext
        executor.execute {
            val out = runCatching {
                withApi(app) { api ->
                    val all = ArrayList<BrowseFile>()
                    var anyOk = false
                    for (folder in SyncState.FOLDERS + listOf(SyncExtra.FOLDER_CHEATS, SyncExtra.FOLDER_PLUGINS)) {
                        val files = api.listFiles(folder) ?: continue
                        anyOk = true
                        for ((name, rf) in files) {
                            if (!syncable(name)) continue
                            all += BrowseFile(folder, name, rf.modified, rf.size)
                        }
                    }
                    if (anyOk) all else null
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
            // 副次操作も同期の実行として進捗へ出す（門番が起動との重なりを止められるように）
            SyncProgress.noteQueued(SyncState.BACKEND_NAS)
            SyncLock.lock.lock()
            SyncProgress.beginRun(SyncState.BACKEND_NAS)
            val ok = try {
                runCatching {
                    runCatching { checkBackendIdentity(app) }
                    val r = withApi(app) { api -> api.delete(folder, name) } ?: false
                    if (r) {
                        runCatching {
                            withApi(app) { api ->
                                api.delete(folder, SyncMeta.sidecarName(name))
                                // 履歴の控えも一緒に消す（閲覧からの削除で控えだけが
                                // 残り、「前の版に戻す」から戻せてしまう食い違いを防ぐ）
                                val stamps = api.listHistory(folder)?.get(name).orEmpty()
                                for (stamp in stamps) {
                                    val dated = "$name@$stamp"
                                    api.delete("history/$folder", dated)
                                    runCatching { api.delete("history/$folder", SyncMeta.sidecarName(dated)) }
                                }
                            }
                        }
                        SyncState.clearAgreed(app, SyncState.BACKEND_NAS, folder, name)
                        SyncMeta.clearDevice(app, SyncMeta.PROVIDER_NAS, folder, name)
                        SyncState.removeConflict(app, SyncState.BACKEND_NAS, folder, name)
                        SyncState.clearDiverged(app, SyncState.BACKEND_NAS, folder, name)
                        SyncState.noteRemoteDeleted(app, SyncState.BACKEND_NAS, folder, name, System.currentTimeMillis(), localSyncFile(app, folder, name))
                    }
                    r
                }.getOrDefault(false)
            } finally { SyncLock.lock.unlock() }
            SyncProgress.finish(SyncState.BACKEND_NAS)
            syncing.set(false)
            SyncLog.record(app, SyncState.BACKEND_NAS, SyncLog.KIND_OP, folder, name, ok, "browse-delete")
            Handler(Looper.getMainLooper()).post { onDone(ok) }
        }
    }

    /**
     * 端末の整理（項目31）：[device] が上げた版の控え（履歴）を消す。
     * 根拠は、控えの横の帰属サイドカー（項目31から付け始めたもの）。
     * 帰属の付いていない古い控えは、どの端末のものか分からないので消さない。
     * いまの版そのもの（現在の共有セーブ）は対象外。
     * 戻り値は (消した件数, 確認できず残した件数)。全体の失敗は (-1, 0)。
     * 帰属を確認できない控えは「残した件数」に入れて、黙って全部消えた
     * ように見せない。
     */
    fun deleteDeviceHistory(context: Context, device: String, onDone: (Int, Int) -> Unit) {
        val app = context.applicationContext
        executor.execute {
            syncing.set(true)
            SyncProgress.noteQueued(SyncState.BACKEND_NAS)
            SyncLock.lock.lock()
            SyncProgress.beginRun(SyncState.BACKEND_NAS)
            val result = try {
                runCatching {
                    runCatching { checkBackendIdentity(app) }
                    val r = withApi(app) { api ->
                        var deleted = 0
                        var skipped = 0
                        for (folder in SyncState.FOLDERS) {
                            val history = api.listHistory(folder)
                            if (history == null) { skipped++; continue }
                            for ((name, stamps) in history) {
                                for (stamp in stamps) {
                                    val dated = "$name@$stamp"
                                    val tmp = SyncMeta.sidecarTempTarget(app, SyncMeta.PROVIDER_NAS, "history/$folder", dated)
                                    if (!api.download("history/$folder", SyncMeta.sidecarName(dated), tmp)) { tmp.delete(); skipped++; continue }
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
                        deleted to skipped
                    }
                    if (r != null) SyncMeta.clearDeviceRecords(app, SyncMeta.PROVIDER_NAS, device)
                    r ?: (-1 to 0)
                }.getOrDefault(-1 to 0)
            } finally { SyncLock.lock.unlock() }
            SyncProgress.finish(SyncState.BACKEND_NAS)
            syncing.set(false)
            Handler(Looper.getMainLooper()).post { onDone(result.first, result.second) }
        }
    }

    /**
     * ゲームごとの手動の上げ下げ（項目32。CloudSync と同じ規則）：
     * そのゲームのファイルだけを対象に、分類の切替（項目4）が切の分類は触らない。
     * 戻り値は (移した件数, 失敗した件数)。全体の失敗は移した件数 -1。
     * 上げる：成功したら競合の控えと分かれた合意も片付ける（通常の同期と
     *   同じ後始末。控えが残ると、次回の同期で競合が再び出てしまう）。
     * 下げる：競合の控えがあるファイルは、分かれた合意の片側だけが動いた
     *   分（同期先だけが動いた分）だけを通常の下げで決着させ、それ以外は
     *   触らない。端末側が同期先より新しいファイルは下げない（古い版で
     *   上書きしない）。上書き保護（項目22）のファイルも上書きしない。
     */
    fun syncGameNow(context: Context, store: RomStore, romName: String, upload: Boolean, onDone: (Int, Int) -> Unit) {
        val app = context.applicationContext
        executor.execute {
            syncing.set(true)
            SyncProgress.noteQueued(SyncState.BACKEND_NAS)
            SyncLock.lock.lock()
            SyncProgress.beginRun(SyncState.BACKEND_NAS)
            val result = try {
                runCatching { syncGameInternal(app, store, romName, upload) }.getOrDefault(-1 to 0)
            } finally { SyncLock.lock.unlock() }
            SyncProgress.finish(SyncState.BACKEND_NAS)
            // 実行の最後に、合意記録を端末へ確定させる（SyncState.flushRecords）
            SyncState.flushRecords(app)
            syncing.set(false)
            Handler(Looper.getMainLooper()).post { onDone(result.first, result.second) }
        }
    }

    private fun syncGameInternal(context: Context, store: RomStore, romName: String, upload: Boolean): Pair<Int, Int> {
        // いま遊んでいるゲームは触らない（手動の上げ下げでも同じ。終了後に同期される）
        if (EmulatorActivity.runningRomName == romName) return 0 to 0
        if (!isConfigured(context)) return -1 to 0
        // 手動操作でも接続先の照合を先に行う（旧サーバーの記録で判断しない）
        runCatching { checkBackendIdentity(context) }
        val ex = SyncState.Exclusion(store.saveKey(romName), GameConfig.gamePrefsName(store, romName))
        val result = withApi(context) { api ->
            var count = 0
            var failed = 0
            // 順番は同期本体と同じ（項目28）：セーブ → 設定 → ステート → チート
            for (folder in listOf(SyncState.FOLDER_SAVES, SyncState.FOLDER_SETTINGS, SyncState.FOLDER_STATES, SyncExtra.FOLDER_CHEATS)) {
                if (!syncCategory(context, folder)) continue
                // 同期から外されたゲームは、手動の上げ下げでも触らない（本体と同じ門番）
                if (SyncState.isExcludedFrom(context, SyncState.BACKEND_NAS, store, romName)) continue
                if (!api.ensureDir(folder)) { failed++; continue }
                val remote = api.listFiles(folder)
                if (remote == null) { failed++; continue }
                val dir = localDir(context, folder)
                if (!dir.exists()) dir.mkdirs()
                if (upload) {
                    val locals = (dir.listFiles() ?: emptyArray()).filter {
                        it.isFile && syncable(it.name) && SyncState.belongsToGame(folder, it.name, ex)
                    }
                    for (lf in locals) {
                        val sentModified = lf.lastModified()
                        val r = uploadOne(context, api, folder, lf)
                        if (r) {
                            count++
                            SyncState.setAgreed(context, SyncState.BACKEND_NAS, folder, lf.name, placedModified(sentModified))
                            pushDevice(context, api, folder, lf)
                            // 後始末は通常の送信と同じ（控えと分かれた合意を残さない）
                            SyncState.removeConflict(context, SyncState.BACKEND_NAS, folder, lf.name)
                            SyncState.clearDiverged(context, SyncState.BACKEND_NAS, folder, lf.name)
                        } else failed++
                    }
                } else {
                    for ((name, rf) in remote) {
                        if (!syncable(name) || !SyncState.belongsToGame(folder, name, ex)) continue
                        // 上書き保護（項目22）が付いたファイルは、手動の下げでも上書きしない
                        if (SyncExtra.isProtectedFile(context, folder, name)) continue
                        val localFile = File(dir, name)
                        val div = SyncState.diverged(context, SyncState.BACKEND_NAS, folder, name)
                        if (SyncState.hasConflict(context, SyncState.BACKEND_NAS, folder, name)) {
                            // 控えがあるファイルは原則として触らない。ただし分かれた
                            // 合意があり、同期先だけが動いた分は通常の下げで決着できる
                            val remoteOnlyMoved = div != null && localFile.isFile &&
                                kotlin.math.abs(rf.modified - div.second) > TOLERANCE_MS &&
                                kotlin.math.abs(localFile.lastModified() - div.first) <= TOLERANCE_MS
                            if (!remoteOnlyMoved) continue
                        } else if (localFile.isFile && localFile.lastModified() > rf.modified + TOLERANCE_MS) {
                            // 端末側が新しいファイルは下げない（古い版で上書きしない）
                            continue
                        }
                        val r = download(context, api, folder, name, rf, localFile, expectedLocalModified = if (localFile.isFile) localFile.lastModified() else 0L)
                        if (r) {
                            count++
                            SyncState.setAgreed(context, SyncState.BACKEND_NAS, folder, name, rf.modified)
                            fetchDevice(context, api, folder, name, remote)
                            if (div != null) {
                                SyncState.removeConflict(context, SyncState.BACKEND_NAS, folder, name)
                                SyncState.clearDiverged(context, SyncState.BACKEND_NAS, folder, name)
                            }
                        } else failed++
                    }
                }
            }
            if (failed > 0 && count == 0) -1 to failed else count to failed
        }
        return result ?: (-1 to 0)
    }

    // ---- 競合の解決と、版の履歴（項目1・項目5。CloudSync と同じ形） ----

    fun resolveConflict(context: Context, conflict: SyncState.Conflict, keepLocal: Boolean, onDone: (Boolean) -> Unit) {
        val app = context.applicationContext
        executor.execute {
            syncing.set(true)
            SyncProgress.noteQueued(SyncState.BACKEND_NAS)
            SyncLock.lock.lock()
            SyncProgress.beginRun(SyncState.BACKEND_NAS)
            val ok = try {
                runCatching { resolveConflictInternal(app, conflict, keepLocal) }.getOrDefault(false)
            } finally { SyncLock.lock.unlock() }
            SyncProgress.finish(SyncState.BACKEND_NAS)
            syncing.set(false)
            Handler(Looper.getMainLooper()).post { onDone(ok) }
        }
    }

    private fun resolveConflictInternal(context: Context, conflict: SyncState.Conflict, keepLocal: Boolean): Boolean {
        runCatching { checkBackendIdentity(context) }
        // 上書き保護（項目22）が付いたファイルは、「同期先を残す」でも
        // 上書きしない（保護は通常の同期・手動の下げ・解決の全てで同じ。
        // 控えは残し、保護を外してから選び直せるようにする）
        if (!keepLocal && SyncExtra.isProtectedFile(context, conflict.folder, conflict.name)) return false
        val dir = localDir(context, conflict.folder)
        // プラグインの実ファイルは saveedit/<保存キー>/ の中（分類フォルダではない）
        val localFile = if (conflict.folder == SyncExtra.FOLDER_PLUGINS) {
            SyncExtra.pluginLocalTarget(context, conflict.name) ?: return false
        } else File(dir, conflict.name)
        val lf = localFile.takeIf { it.isFile }
        val result = withApi(context) { api ->
            val remote = api.listFiles(conflict.folder) ?: return@withApi false
            val rf = remote[conflict.name]
            when {
                keepLocal && lf != null -> {
                    val sentModified = lf.lastModified()
                    val r = uploadOne(context, api, conflict.folder, lf)
                    if (r) SyncState.setAgreed(context, SyncState.BACKEND_NAS, conflict.folder, conflict.name, placedModified(sentModified))
                    r
                }
                !keepLocal && rf != null -> {
                    val r = download(context, api, conflict.folder, conflict.name, rf, localFile, forcePlugin = true)
                    if (r) SyncState.setAgreed(context, SyncState.BACKEND_NAS, conflict.folder, conflict.name, rf.modified)
                    r
                }
                // 選んだ側が消えている：残っている側へそろえる（無ければ控えを片付けるだけ）
                lf == null && rf != null -> {
                    val r = download(context, api, conflict.folder, conflict.name, rf, localFile, forcePlugin = true)
                    if (r) SyncState.setAgreed(context, SyncState.BACKEND_NAS, conflict.folder, conflict.name, rf.modified)
                    r
                }
                rf == null && lf != null -> {
                    val sentModified = lf.lastModified()
                    val r = uploadOne(context, api, conflict.folder, lf)
                    if (r) SyncState.setAgreed(context, SyncState.BACKEND_NAS, conflict.folder, conflict.name, placedModified(sentModified))
                    r
                }
                else -> true
            }
        } ?: false
        if (result) {
            SyncState.removeConflict(context, SyncState.BACKEND_NAS, conflict.folder, conflict.name)
            // 解決で正本がそろったので、分かれた合意も片付ける（F-086）
            SyncState.clearDiverged(context, SyncState.BACKEND_NAS, conflict.folder, conflict.name)
        }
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
            SyncProgress.noteQueued(SyncState.BACKEND_NAS)
            SyncLock.lock.lock()
            SyncProgress.beginRun(SyncState.BACKEND_NAS)
            val ok = try {
                runCatching {
                    if (!isConfigured(app)) false
                    else {
                        runCatching { checkBackendIdentity(app) }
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
                                SyncState.noteRemoteDeleted(app, SyncState.BACKEND_NAS, folder, name, System.currentTimeMillis(), localSyncFile(app, folder, name))
                            }
                            r
                        } ?: false
                    }
                }.getOrDefault(false)
            } finally { SyncLock.lock.unlock() }
            SyncProgress.finish(SyncState.BACKEND_NAS)
            SyncLog.record(app, SyncState.BACKEND_NAS, SyncLog.KIND_OP, folder, name, ok, "orphan-delete")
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
            SyncProgress.noteQueued(SyncState.BACKEND_NAS)
            SyncLock.lock.lock()
            SyncProgress.beginRun(SyncState.BACKEND_NAS)
            val ok = try {
                runCatching { restoreHistoryInternal(app, folder, name, versionId) }.getOrDefault(false)
            } finally { SyncLock.lock.unlock() }
            SyncProgress.finish(SyncState.BACKEND_NAS)
            syncing.set(false)
            SyncLog.record(app, SyncState.BACKEND_NAS, SyncLog.KIND_OP, folder, name, ok, "restore")
            Handler(Looper.getMainLooper()).post { onDone(ok) }
        }
    }

    private fun restoreHistoryInternal(context: Context, folder: String, name: String, versionId: String): Boolean {
        runCatching { checkBackendIdentity(context) }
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
            if (folder == SyncState.FOLDER_STATES && StateZip.isPacked(tmp)) {
                val plain = File(dir, name + ".mgbatmp2")
                if (!StateZip.unpack(tmp, plain)) { tmp.delete(); plain.delete(); return@withApi false }
                tmp.delete()
                incoming = plain
            }
            val remoteModified = api.listFiles(folder)?.get(name)?.modified ?: 0L
            // 端末側への反映だけ端末側の鍵の中で行う（版の取得は鍵の外で済んでいる）
            val placed = SyncLock.withLocalLock {
                if (target.exists()) runCatching { target.copyTo(File(dir, name + ".beforesync"), overwrite = true) }
                val moved = runCatching {
                    if (incoming.renameTo(target)) true
                    else { incoming.copyTo(target, overwrite = true); incoming.delete(); true }
                }.getOrDefault(false)
                if (!moved) { incoming.delete(); return@withLocalLock false }
                // 設定の復元でも型違いの項目は落とす（download と同じ歯止め）
                if (folder == SyncState.FOLDER_SETTINGS && name.startsWith("game_") && name.endsWith(".xml")) {
                    QrShare.sanitizeGameSettingsFile(context, target)
                }
                target.setLastModified(maxOf(System.currentTimeMillis(), remoteModified + TOLERANCE_MS + 1000L))
                true
            }
            placed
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
            SyncProgress.noteQueued(SyncState.BACKEND_NAS)
            SyncLock.lock.lock()
            SyncProgress.beginRun(SyncState.BACKEND_NAS)
            val result = try {
                runCatching { restoreAllInternal(app, onProgress) }.getOrElse { e ->
                    val (kind, status) = classify(e)
                    logFailure(app, "restore", kind, status, e)
                    SyncMeta.RestoreResult(false, 0, 0)
                }
            } finally { SyncLock.lock.unlock() }
            SyncProgress.finish(SyncState.BACKEND_NAS)
            syncing.set(false)
            Handler(Looper.getMainLooper()).post { onDone(result) }
        }
    }

    private fun restoreAllInternal(context: Context, onProgress: ((SyncMeta.RestoreProgress) -> Unit)?): SyncMeta.RestoreResult {
        if (!isConfigured(context)) { setStatus(context, STATUS_FAILED); return SyncMeta.RestoreResult(false, 0, 0) }
        // 手動操作でも接続先の照合を先に行う（旧サーバーの記録で判断しない）
        runCatching { checkBackendIdentity(context) }
        val conn = connection(context) ?: run { setStatus(context, STATUS_FAILED); return SyncMeta.RestoreResult(false, 0, 0) }
        var files = 0
        var bytes = 0L
        val ok = NasSmb.withSmbAccess(conn, "") { target, ctx ->
            val api = newApi(context, target, ctx)
            api.openRoot()
            // 先に全分類の一覧を取り、受ける対象（分類の切替・外す指定・サイドカーを除く）を数える
            val jobs = ArrayList<Triple<String, String, SmbApi.Remote>>()
            val remotes = HashMap<String, Map<String, SmbApi.Remote>>()
            // 復元はチート分類も対象にする（同期の対象と同じにする。CloudSync と同じ）
            for (folder in SyncState.FOLDERS + SyncExtra.FOLDER_CHEATS) {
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
                // 端末側のほうが新しいものは、復元で押しつぶさない（CloudSync と同じ）
                val existing = File(dir, name)
                if (existing.isFile && existing.lastModified() > rf.modified + TOLERANCE_MS) {
                    done++
                    onProgress?.let { cb ->
                        val p = SyncMeta.RestoreProgress(done, jobs.size)
                        Handler(Looper.getMainLooper()).post { cb(p) }
                    }
                    continue
                }
                val r = download(context, api, folder, name, rf, File(dir, name), expectedLocalModified = if (existing.isFile) existing.lastModified() else 0L)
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
        // 復元は同期ではないので、成功しても「前回の同期」の時刻と状態は
        // 動かさない（失敗のときだけ状態へ残す。CloudSync と同じ）
        if (!ok) setStatus(context, STATUS_FAILED)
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

        /** 直近の [upload] / [patchBlocks] で、同期先が実際に付けた更新時刻（F-468。読み戻せなければ 0） */
        var lastPlacedModified: Long = 0L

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

        /** フォルダを作る（あれば何もしない）。同名のファイルが存在する場合は
         *  フォルダとして扱わず false（exists() だけで成功扱いにすると、その
         *  分類が理由もなく失敗し続けるため） */
        fun ensureDir(sub: String): Boolean = runCatching {
            NasSmb.smbFile(target, ctx, childPath(sub), directory = true).use { dir ->
                if (!dir.exists()) dir.mkdir()
                runCatching { dir.isDirectory }.getOrDefault(false)
            }
        }.getOrDefault(false)

        /** フォルダがあるかどうか（取れないときは null。一覧の失敗と「無い」を分けるため） */
        fun dirExists(sub: String): Boolean? = runCatching {
            NasSmb.smbFile(target, ctx, childPath(sub), directory = true).use { it.exists() }
        }.getOrNull()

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
            lastPlacedModified = 0L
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
                if (rp != null && runCatching { rp.getString(key, null) }.getOrNull() == want && tmpLen in 1..file.length()) {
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
                // 同期先が実際に付けた更新時刻を読み戻す（F-468）
                lastPlacedModified = runCatching { dest.lastModified() }.getOrDefault(0L)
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
                lastPlacedModified = runCatching { f.lastModified() }.getOrDefault(0L)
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
        if (System.currentTimeMillis() - p.safeLong(KEY_LAST_FAIL_LOG, 0L) > 24 * 60 * 60 * 1000L) {
            p.edit().putLong(KEY_LAST_FAIL_LOG, System.currentTimeMillis()).apply()
            runCatching { CrashLog.write(context, "nassync", msg) }
        }
    }
}
