package com.mgba.emulator

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Handler
import android.os.Looper
import androidx.documentfile.provider.DocumentFile
import java.io.File
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.math.abs

/**
 * フォルダとの同期（項目25）：利用者が選んだフォルダ（SAF）を、クラウド・NAS に
 * 並ぶ 3 つ目の同期先として扱う。同期の規則は他の 2 つと同じ：
 *   端末側：files/saves/ の .sav、files/states/ の .ss*、shared_prefs/ の game_*.xml、
 *     files/cheats/ の .cheats、files/saveedit/ のプラグイン、写真置き場の画面写真。
 *   フォルダ側：選んだフォルダの直下に saves / states / settings / cheats /
 *     plugins / screenshots のフォルダを作って、同じ名前で置く
 *     （プラグインは入れ子にできないので [SyncExtra] の同期名で平らに置く）。
 *   競合は合意時刻（SyncState、バックエンド "folder"）で見分け、両方変わって
 *   いたら触らずに利用者の選択を待つ。消したファイルは、伝播の設定（項目12）が
 *   入っているときだけ、合意時刻の版がそのまま残っている場合に限って伝える。
 *   ローカルを上書きするときは .beforesync の予備を残す。
 *
 * SAF の制約への対処：
 *   ・フォルダ側ファイルの更新時刻は書き込めない（DocumentFile に口が無い）。
 *     そのため、上げたあとは向こうの更新時刻を読み直し、端末側ファイルの
 *     更新時刻をそちらへ寄せてから合意時刻にする（受けるときの規則と対称）。
 *     これで「上げた直後に向こうが新しいと誤認して受け直す」ことが起きない。
 *   ・書き込みは SaveSync と同じ作法：一時名で書いて長さを照合し、そろって
 *     から名前を戻す。名前を戻せない提供者では、予備を残して直接書く。
 *
 * 設定の置き場所は専用の SharedPreferences（"folder_sync"）。フォルダの URI は
 * ここに残し、許可は Folders.keep で保持する。
 * 同期の直列化は SyncLock を他の 2 つと共用する。
 *
 * 同期先は複数登録できる（[Destination]）。同期は有効な同期先を 1 件ずつ
 * 同じ規則で回し、1 件の失敗は他を止めない。分類の切替・競合の扱いなどの
 * 設定は全同期先で共用し、合意時刻・競合・記録だけを同期先ごとに分ける。
 * プレビュー・閲覧・履歴・初回の復元・ゲームごとの手動同期は、先頭の
 * 同期先だけを対象にする（従来の入口のまま）。
 */
object FolderSync {
    private const val PREFS = "folder_sync"
    private const val KEY_TREE = "treeUri"
    private const val KEY_AUTO = "auto"
    private const val KEY_LAST_SYNC = "lastSync"
    private const val KEY_STATUS = "status"
    private const val KEY_TIMING = "timing"
    private const val KEY_WIFI_ONLY = "wifiOnly"
    private const val KEY_DELETE_PROPAGATE = "deletePropagate"
    private const val KEY_PAUSED = "paused"

    const val STATUS_NONE = 0
    const val STATUS_OK = 1
    const val STATUS_FAILED = 2

    private const val TOLERANCE_MS = 2000L

    private val executor = Executors.newSingleThreadExecutor { r -> Thread(r, "folder-sync").apply { isDaemon = true } }
    private val syncing = AtomicBoolean(false)

    /** 直近の実行が失敗した理由の符号（例外ではなく経路で止まったときに doSync が残す） */
    @Volatile private var lastRunReason = ""

    /** 直近の受け取りの失敗理由（符号化済み。downloadInner が段階ごとに残し、download が消費する） */
    @Volatile private var lastTransferReason = ""

    /** この実行で移した件数（同期の記録の実行行へ載せる。CloudSync・NasSync と同じ） */
    @Volatile private var runUpCount = 0
    @Volatile private var runDownCount = 0

    /** 直近の doSyncDest が一時停止で打ち切ったか（完了の印を書かない判定に使う） */
    @Volatile private var destPauseStopped = false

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

    // ---- 同期先フォルダの一覧（複数登録） ----

    /**
     * 同期先 1 件分。[id] が [LEGACY_ID] のものは従来の単一の同期先で、
     * 同期の記録のバックエンド名は従来どおり "folder"（[SyncState.BACKEND_FOLDER]）。
     * 追加した同期先は "folder#<id>" をバックエンド名にする。合意時刻・競合・
     * 記録は同期先ごとに分けなければならない：フォルダ側の更新時刻は提供者が
     * 付けるので同期先ごとに違い、1 つの記録を使い回すと、片方の同期先に
     * 合わせた合意時刻で他方を誤判定する（消したファイルの復活など）。
     */
    data class Destination(val id: String, val uri: Uri, val enabled: Boolean) {
        /** 同期の記録（合意時刻・競合・同期の記録）で使うバックエンド名 */
        val backend: String
            get() = if (id == LEGACY_ID) SyncState.BACKEND_FOLDER else "folder#$id"

        /** 表示用のフォルダ名（場所の説明） */
        val label: String get() = Folders.label(uri)
    }

    private const val LEGACY_ID = "legacy"
    private const val KEY_DESTINATIONS = "destinations"
    private const val KEY_NEXT_DEST_ID = "nextDestId"

    /**
     * 同期先の一覧。保存が一覧の形でなければ、従来の単一設定（[KEY_TREE]）を
     * 1 件の一覧として読み、その場で一覧の形へ移す（移行）。従来の同期先は
     * バックエンド名も記録も従来どおりなので、移行で振る舞いは変わらない。
     */
    @Synchronized
    fun destinations(context: Context): List<Destination> {
        val p = prefs(context)
        val raw = p.safeString(KEY_DESTINATIONS)
        if (raw != null) {
            val arr = runCatching { org.json.JSONArray(raw) }.getOrNull() ?: return emptyList()
            val out = ArrayList<Destination>()
            for (i in 0 until arr.length()) {
                val o = arr.optJSONObject(i) ?: continue
                val id = o.optString("id")
                val uriText = o.optString("uri")
                if (id.isEmpty() || uriText.isEmpty()) continue
                out += Destination(id, Uri.parse(uriText), o.optBoolean("enabled", true))
            }
            return out
        }
        val legacy = p.safeString(KEY_TREE)?.takeIf { it.isNotEmpty() }
            ?.let { Destination(LEGACY_ID, Uri.parse(it), true) }
        val list = listOfNotNull(legacy)
        saveDestinations(context, list)
        return list
    }

    @Synchronized
    private fun saveDestinations(context: Context, list: List<Destination>) {
        val arr = org.json.JSONArray()
        for (d in list) {
            arr.put(org.json.JSONObject()
                .put("id", d.id)
                .put("uri", d.uri.toString())
                .put("enabled", d.enabled))
        }
        prefs(context).edit().putString(KEY_DESTINATIONS, arr.toString()).apply()
    }

    /** 先頭の同期先（従来の単一の同期先。プレビュー・閲覧・履歴などの入口はこちら） */
    fun primaryDestination(context: Context): Destination? = destinations(context).firstOrNull()

    /** 同期先を追加する（許可は保持する）。追加した同期先を返す */
    @Synchronized
    fun addDestination(context: Context, uri: Uri): Destination {
        val p = prefs(context)
        val next = p.safeInt(KEY_NEXT_DEST_ID, 2)
        p.edit().putInt(KEY_NEXT_DEST_ID, next + 1).apply()
        val dest = Destination(next.toString(), uri, true)
        saveDestinations(context, destinations(context) + dest)
        Folders.keep(context, uri, write = true)
        return dest
    }

    /** 同期先のフォルダを変える */
    @Synchronized
    fun updateDestination(context: Context, id: String, uri: Uri) {
        val old = destinations(context).firstOrNull { it.id == id }
        saveDestinations(context, destinations(context).map {
            if (it.id == id) it.copy(uri = uri) else it
        })
        // 同期先のフォルダが差し替わったら、旧フォルダの記録で新しいフォルダを
        // 判断しない（合意・競合・刻印・付け替え待ち行列・更新端末の控えを空にする）
        if (old != null && old.uri != uri) {
            SyncState.clearBackendState(context, old.backend)
            SyncGrace.clearDeparted(context, old.backend)
            SyncRename.clearQueue(context, old.backend)
            SyncMeta.clearProvider(context, old.backend)
            // フォルダが変われば別の同期先なので、初回扱いに戻す
            SyncFirstSetup.clearDestination(context, old.backend)
        }
        Folders.keep(context, uri, write = true)
    }

    /** 同期先の有効・無効（無効の同期先は同期で飛ばす。記録は残る） */
    @Synchronized
    fun setDestinationEnabled(context: Context, id: String, enabled: Boolean) {
        saveDestinations(context, destinations(context).map {
            if (it.id == id) it.copy(enabled = enabled) else it
        })
    }

    /**
     * 同期先を削除する。その同期先の合意時刻・競合・記録も一緒に落とす
     * （同期先そのものが無くなるので、残しても解決のしようがない）。
     * フォルダの中のファイルは消さない。
     */
    @Synchronized
    fun removeDestination(context: Context, id: String) {
        val cur = destinations(context)
        val target = cur.firstOrNull { it.id == id } ?: return
        saveDestinations(context, cur.filterNot { it.id == id })
        SyncState.clearBackendState(context, target.backend)
        SyncGrace.clearDeparted(context, target.backend)
        SyncRename.clearQueue(context, target.backend)
        SyncMeta.clearProvider(context, target.backend)
        SyncLog.clearBackend(context, target.backend)
        // 初回判定の印も落とす（同じ場所を登録し直したら初回として扱われるように）
        SyncFirstSetup.clearDestination(context, target.backend)
        // 掴んだままのフォルダ許可は解放する（残すと、消した同期先への
        // アクセス許可が端末に残り続ける。従来の単一の同期先も同じ）
        runCatching {
            context.contentResolver.releasePersistableUriPermission(
                target.uri, Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION)
        }
    }

    /** 登録のある全同期先のバックエンド名（先頭＝従来の "folder"） */
    fun destinationBackends(context: Context): List<String> = destinations(context).map { it.backend }

    /** バックエンド名から同期先を引く（無ければ null） */
    fun destinationForBackend(context: Context, backend: String): Destination? =
        destinations(context).firstOrNull { it.backend == backend }

    /** 失敗のお知らせなどで使う、同期先を特定できる表示名（フォルダの場所つき） */
    fun backendDisplayName(context: Context, backend: String): String? {
        val dest = destinationForBackend(context, backend) ?: return null
        return dest.label
    }

    /** バックエンド名がフォルダ同期のものか（従来分と追加分） */
    fun isFolderBackend(backend: String): Boolean =
        backend == SyncState.BACKEND_FOLDER || backend.startsWith("folder#")

    // ---- フォルダの選択（従来の単一の入口。先頭の同期先を指す） ----

    fun treeUri(context: Context): Uri? =
        destinations(context).firstOrNull { it.id == LEGACY_ID }?.uri
            ?: destinations(context).firstOrNull()?.uri

    fun setTree(context: Context, uri: Uri?) {
        val cur = destinations(context)
        val oldUri = cur.firstOrNull { it.id == LEGACY_ID }?.uri
        when {
            uri == null -> saveDestinations(context, cur.filterNot { it.id == LEGACY_ID })
            cur.any { it.id == LEGACY_ID } -> saveDestinations(context, cur.map {
                if (it.id == LEGACY_ID) it.copy(uri = uri) else it
            })
            else -> saveDestinations(context, listOf(Destination(LEGACY_ID, uri, true)) + cur)
        }
        // フォルダを選び直したら（登録・削除を含む）、バックエンド名が同じ
        // "folder" でも別の同期先なので、初回扱いに戻す。あわせて、旧フォルダの
        // 記録で新しいフォルダを判断しないよう、updateDestination と同じ一式
        // （合意・競合・付け替え待ち行列・更新端末の控え）を空にする
        if (oldUri != uri) {
            SyncState.clearBackendState(context, SyncState.BACKEND_FOLDER)
            SyncGrace.clearDeparted(context, SyncState.BACKEND_FOLDER)
            SyncRename.clearQueue(context, SyncState.BACKEND_FOLDER)
            SyncMeta.clearProvider(context, SyncState.BACKEND_FOLDER)
            SyncFirstSetup.clearDestination(context, SyncState.BACKEND_FOLDER)
        }
        if (uri != null) Folders.keep(context, uri, write = true)
    }

    /** 表示用のフォルダ名（場所の説明。先頭の同期先） */
    fun treeLabel(context: Context): String? = primaryDestination(context)?.label

    /** [dest] の同期先ルート（開けなければ null） */
    private fun rootOf(context: Context, dest: Destination): DocumentFile? {
        val doc = Folders.docFile(context, dest.uri) ?: return null
        if (!doc.exists()) return null
        // 開発版は、選んだフォルダの下に階層名のフォルダを差し込んで通常版と
        // 分ける（項目48）。通常版は選んだフォルダそのまま（従来どおり）
        val segment = SyncSpace.segment(context)
        if (segment.isEmpty()) return doc
        return doc.findFile(segment)?.takeIf { it.isDirectory } ?: doc.createDirectory(segment)
    }

    /** 先頭の同期先のルート（プレビュー・閲覧・履歴などの従来の入口用） */
    private fun root(context: Context): DocumentFile? =
        primaryDestination(context)?.let { rootOf(context, it) }

    /** 先頭の同期先のバックエンド名（従来の入口用。通常は "folder"） */
    private fun primaryBackend(context: Context): String =
        primaryDestination(context)?.backend ?: SyncState.BACKEND_FOLDER

    /** 同期できる設定になっているか（開ける同期先が 1 つでもある） */
    fun isConfigured(context: Context): Boolean =
        destinations(context).any { rootOf(context, it) != null }

    // ---- 設定と状態（他の 2 つと同じキー分け） ----

    fun auto(context: Context): Boolean = prefs(context).safeBoolean(KEY_AUTO, true)

    fun setAuto(context: Context, value: Boolean) = prefs(context).edit().putBoolean(KEY_AUTO, value).apply()

    fun timing(context: Context): SyncMeta.Timing =
        SyncMeta.Timing.fromPref(prefs(context).safeString(KEY_TIMING))

    fun setTiming(context: Context, value: SyncMeta.Timing) =
        prefs(context).edit().putString(KEY_TIMING, value.prefValue).apply()

    fun wifiOnly(context: Context): Boolean = prefs(context).safeBoolean(KEY_WIFI_ONLY, false)

    fun setWifiOnly(context: Context, value: Boolean) = prefs(context).edit().putBoolean(KEY_WIFI_ONLY, value).apply()

    fun propagateDeletes(context: Context): Boolean = prefs(context).safeBoolean(KEY_DELETE_PROPAGATE, false)

    fun setPropagateDeletes(context: Context, value: Boolean) = prefs(context).edit().putBoolean(KEY_DELETE_PROPAGATE, value).apply()

    // ---- 消したゲームの猶予（項目45。規則は SyncGrace） ----

    private const val KEY_GRACE_DAYS = "graceDays"

    /** 消したゲームのデータをフォルダ側に残す日数（-1＝ずっと残す。既定） */
    fun graceDays(context: Context): Int = prefs(context).safeInt(KEY_GRACE_DAYS, SyncGrace.FOREVER)

    fun setGraceDays(context: Context, value: Int) = prefs(context).edit().putInt(KEY_GRACE_DAYS, value).apply()

    /** この端末だけ同期を止める（項目21）。サインアウトも設定の消去もしない */
    fun paused(context: Context): Boolean = prefs(context).safeBoolean(KEY_PAUSED, false)

    fun setPaused(context: Context, value: Boolean) = prefs(context).edit().putBoolean(KEY_PAUSED, value).apply()

    // ---- 競合の扱い（項目35）と端末の状態での見送り（項目36） ----

    private const val KEY_CONFLICT_POLICY = "conflictPolicy"
    private const val KEY_BATTERY_GUARD = "batteryGuard"
    private const val KEY_BATTERY_THRESHOLD = "batteryThreshold"
    private const val KEY_CHARGING_ONLY = "chargingOnly"

    /** 競合の扱い（項目35。既定はポップアップで選ぶ） */
    fun conflictPolicy(context: Context): SyncMeta.ConflictPolicy =
        SyncMeta.ConflictPolicy.fromPref(prefs(context).safeString(KEY_CONFLICT_POLICY))

    fun setConflictPolicy(context: Context, value: SyncMeta.ConflictPolicy) =
        prefs(context).edit().putString(KEY_CONFLICT_POLICY, value.prefValue).apply()

    /** バッテリーが少ないときは自動同期しないか（項目36。既定は切） */
    fun batteryGuard(context: Context): Boolean = prefs(context).safeBoolean(KEY_BATTERY_GUARD, false)

    fun setBatteryGuard(context: Context, value: Boolean) = prefs(context).edit().putBoolean(KEY_BATTERY_GUARD, value).apply()

    /** バッテリーの境（百分率。項目36。既定は 20） */
    fun batteryThreshold(context: Context): Int = prefs(context).safeInt(KEY_BATTERY_THRESHOLD, 20)

    fun setBatteryThreshold(context: Context, value: Int) = prefs(context).edit().putInt(KEY_BATTERY_THRESHOLD, value).apply()

    /** 充電中だけ自動同期するか（項目36。既定は切） */
    fun chargingOnly(context: Context): Boolean = prefs(context).safeBoolean(KEY_CHARGING_ONLY, false)

    fun setChargingOnly(context: Context, value: Boolean) = prefs(context).edit().putBoolean(KEY_CHARGING_ONLY, value).apply()

    // ---- 同期する分類（項目4＋項目26：6 分類） ----

    private fun categoryKey(folder: String): String = when (folder) {
        SyncState.FOLDER_SAVES -> "catSaves"
        SyncState.FOLDER_STATES -> "catStates"
        SyncState.FOLDER_SETTINGS -> "catSettings"
        SyncExtra.FOLDER_CHEATS -> "catCheats"
        SyncExtra.FOLDER_PLUGINS -> "catPlugins"
        else -> "catSettings"
    }

    /** 分類の入・切。既定はセーブだけ有効で、他は無効（保存済みの値があればそちらが優先） */
    fun syncCategory(context: Context, folder: String): Boolean =
        prefs(context).safeBoolean(categoryKey(folder), folder == SyncState.FOLDER_SAVES)

    fun setSyncCategory(context: Context, folder: String, value: Boolean) =
        prefs(context).edit().putBoolean(categoryKey(folder), value).apply()

    // ---- 版の保持数（項目33） ----

    private const val KEY_HISTORY_KEEP = "historyKeep"

    /** フォルダ側に残す版（控え）の数（項目33。既定は従来の固定値と同じ 10） */
    fun historyKeep(context: Context): Int =
        prefs(context).safeInt(KEY_HISTORY_KEEP, 10).coerceAtLeast(1)

    fun setHistoryKeep(context: Context, value: Int) =
        prefs(context).edit().putInt(KEY_HISTORY_KEEP, value.coerceAtLeast(1)).apply()

    fun lastSync(context: Context): Long = prefs(context).safeLong(KEY_LAST_SYNC, 0L)

    // ---- 時刻のずれ（F-472：フォルダ同期にも検出を持たせる。他の 2 方式と同じ作法） ----

    /** 時刻のずれの判定の境（他の 2 方式と同じ 5 分） */
    private const val SKEW_THRESHOLD_MS = 5 * 60 * 1000L

    /** [destId] の同期先で最後に検出した時刻のずれ（同期先 − 端末。ミリ秒）。検出していなければ 0 */
    fun skewMs(context: Context, destId: String): Long =
        prefs(context).safeLong("skewMs|$destId", 0L)

    /** どれかの同期先で検出したずれのうち、絶対値が最大のもの（設定画面の表示用） */
    fun skewNoticeMs(context: Context): Long {
        var best = 0L
        for (d in destinations(context)) {
            val v = skewMs(context, d.id)
            if (kotlin.math.abs(v) > kotlin.math.abs(best)) best = v
        }
        return best
    }

    /** 同期先の時計（探りのファイルに提供者が付けた更新時刻）と端末の時計のずれを記録する */
    private fun noteSkew(context: Context, dest: Destination, serverMs: Long) {
        if (serverMs <= 0L) return
        val offset = serverMs - System.currentTimeMillis()
        val p = prefs(context)
        val key = "skewMs|${dest.id}"
        if (kotlin.math.abs(offset) > SKEW_THRESHOLD_MS) {
            val prev = p.safeLong(key, 0L)
            p.edit().putLong(key, offset).apply()
            if (prev == 0L || kotlin.math.abs(prev - offset) > SKEW_THRESHOLD_MS) {
                SyncLog.record(context, dest.backend, SyncLog.KIND_SKEW, "", "", false,
                    java.util.concurrent.TimeUnit.MILLISECONDS.toMinutes(offset).toString())
            }
        } else if (p.safeLong(key, 0L) != 0L) {
            p.edit().remove(key).apply()
        }
    }

    fun status(context: Context): Int = prefs(context).safeInt(KEY_STATUS, STATUS_NONE)

    private fun setStatus(context: Context, value: Int) = prefs(context).edit().putInt(KEY_STATUS, value).apply()

    // ---- 同期の入り口 ----

    /** 自動同期（場面の指定なし。起動直後だけに絞ったため、場面なしも実行しない） */
    fun requestSync(context: Context) = requestSync(context, null)

    /**
     * 自動同期。設定済みで、自動が入っていて、一時停止（項目21）でなく、
     * Wi-Fi のみ（項目10）の条件に合うときだけ。自動同期はアプリ起動直後
     * （[SyncMeta.Source.LAUNCH]）だけに絞ったため、それ以外の場面
     * （ゲームを離れたとき・間隔・場面なし）はタイミング設定にかかわらず実行しない。
     */
    fun requestSync(context: Context, source: SyncMeta.Source?) {
        val app = context.applicationContext
        // 見送りは黙って捨てず、理由を同期の記録へ残す（同じ理由の連続は
        // SyncLog 側で 1 件にまとめられる。失敗の知らせの引き金にはならない）。
        // 同期先が複数あるため、記録先は先頭の同期先のバックエンドにする
        val gateBackend = primaryBackend(app)
        if (!isConfigured(app)) { SyncLog.noteGateSkip(app, gateBackend, SyncLog.REASON_NOT_CONFIGURED); return }
        if (!auto(app)) { SyncLog.noteGateSkip(app, gateBackend, "autooff"); return }
        if (paused(app)) { // この端末だけの一時停止（項目21）。手動同期は対象外
            SyncLog.noteGateSkip(app, gateBackend, "paused"); return
        }
        // 端末の状態での見送り（項目36）。手動同期は対象外
        if (batteryGuard(app) && SyncMeta.batteryLow(app, batteryThreshold(app))) {
            SyncLog.noteGateSkip(app, gateBackend, SyncLog.REASON_BATTERY); return
        }
        if (chargingOnly(app) && !SyncMeta.isCharging(app)) {
            SyncLog.noteGateSkip(app, gateBackend, SyncLog.REASON_CHARGING); return
        }
        // 自動同期はアプリ起動直後だけ（利用者の指示）。起動時以外の場面は実行しない
        if (source != SyncMeta.Source.LAUNCH) {
            SyncLog.noteGateSkip(app, gateBackend, "timing"); return
        }
        if (wifiOnly(app) && !SyncMeta.onWifiOrEthernet(app)) {
            SyncLog.noteGateSkip(app, gateBackend, SyncLog.REASON_WIFI); return
        }
        // モバイル通信（携帯回線）のときは警告の確認が要るため、ここでは始めず
        // 確認待ちの印だけ立てる（CloudSync と同じ。判定できないときも安全側。
        // 印のキーは同期先が複数でも全体で 1 つの "folder" とする）
        if (SyncMeta.cellularState(app) != false) {
            SyncMeta.markMobilePending(app, SyncState.BACKEND_FOLDER)
            SyncLog.noteGateSkip(app, gateBackend, SyncLog.REASON_MOBILE); return
        }
        enqueue(app, null)
    }

    /**
     * 手動の「いますぐ同期」。一時停止中でも、利用者が明示的に押した操作なので
     * そのまま実行する（項目21の選択：手動は止めない）。
     */
    fun syncNow(context: Context, manual: Boolean = true, onDone: ((Boolean) -> Unit)? = null) {
        enqueue(context.applicationContext, onDone, manual = manual)
    }

    private fun enqueue(app: Context, onDone: ((Boolean) -> Unit)?, manual: Boolean = false) {
        if (syncing.get() && onDone == null) return // 自動の重なりは捨てる（手動は列に入れる）
        // 列に入った時点から進捗に出す（同期先ごと＋全体の印。開始まで無表示にしない）
        for (b in destinationBackends(app)) SyncProgress.noteQueued(b)
        SyncProgress.noteQueued(SyncState.BACKEND_FOLDER)
        executor.execute {
            syncing.set(true)
            SyncLock.lock.lock()
            // 実行中マーカーは同期先ごとに残す：途中でプロセスが落とされたら、
            // 次回起動時にその同期先の「中断された実行」として記録へ残る。
            // 開発コアの別プロセスからも同期が走るため、プロセス間の鍵も併用する
            val runBackends = destinationBackends(app).ifEmpty { listOf(SyncState.BACKEND_FOLDER) }
            for (b in runBackends) SyncLog.noteRunStarted(app, b)
            var ok = false
            try {
                ok = try {
                    SyncLock.withCrossProcessLock(app) { runAllDestinations(app, manual) }
                } finally {
                    for (b in runBackends) SyncLog.noteRunFinished(app, b)
                    SyncLock.lock.unlock()
                }
                // 実行の最後に、合意記録を端末へ確定させる（SyncState.flushRecords）
                SyncState.flushRecords(app)
            } finally {
                // プロセス間の鍵まわりで例外が伝播した場合も、実行中印の解除・
                // 進捗の終了・完了コールバックは必ず行う（CloudSync と同じ）
                syncing.set(false)
                for (b in destinationBackends(app)) SyncProgress.finish(b)
                SyncProgress.finish(SyncState.BACKEND_FOLDER)
                onDone?.let { cb -> Handler(Looper.getMainLooper()).post { cb(ok) } }
            }
        }
    }

    /**
     * 有効な同期先を 1 件ずつ同期する。1 件の失敗は他の同期先を止めない。
     * 開ける同期先が 1 つも無いときは、従来どおり未設定の失敗として
     * 先頭のバックエンドへ記録する（自動同期は isConfigured の門で
     * ここへ来ないので、記録が残るのは手動のときだけ）。
     * 全体の状態と最終同期時刻は、まとめて最後に更新する。
     */
    private fun runAllDestinations(app: Context, manual: Boolean = false): Boolean {
        // データの置き場所の移行が残っていれば先に済ませる
        // （F-498・F-500。他の 2 方式と同じ）
        runCatching { UserData.migrate(app) }
        // 実行の冒頭で、端末側の同期対象フォルダに残った古い一時ファイルを掃除する
        for (d in listOf(
            UserData.dir(app, "saves"), UserData.dir(app, "states"),
            UserData.dir(app, "cheats"),
            File(app.applicationInfo.dataDir, "shared_prefs")
        )) SyncState.cleanupStaleTemps(d)
        val registered = destinations(app)
        // 初回設定（同期するものを選ぶ画面）が済んでいない同期先は保留する
        // （画面はライブラリ表示時と設定の手動同期の前に出る。失敗としては記録しない）
        val targets = ArrayList<Pair<Destination, DocumentFile>>()
        for (d in registered.filter { it.enabled }
            .filter { !SyncFirstSetup.isPending(app, it.backend) }) {
            val r = rootOf(app, d)
            if (r == null) {
                // 同期先のルートが開けないことを黙って飛ばさず、その同期先の
                // バックエンドで操作の記録へ残す（案内 UI は作らない）
                SyncLog.record(app, d.backend, SyncLog.KIND_OP, "", "", false, "root-missing")
            } else targets += d to r
        }
        if (targets.isEmpty() && registered.any { it.enabled && SyncFirstSetup.isPending(app, it.backend) }) {
            // 開ける同期先が初回保留だけのときは、静かに終わる（最終同期時刻も動かさない）
            return true
        }
        if (targets.isEmpty()) {
            // 登録はあるが全部無効なら、利用者の選択どおり何もしない（失敗ではない）
            if (registered.isNotEmpty() && registered.none { it.enabled }) return true
            lastRunReason = SyncLog.REASON_NOT_CONFIGURED
            SyncLog.record(app, primaryBackend(app), SyncLog.KIND_RUN, "", "", false, "", lastRunReason)
            setStatus(app, STATUS_FAILED)
            return false
        }
        // 代表バックエンドにも実行の開始を記録する（他の 2 方式と同じ）。
        // 同期先ごとの beginRun だけだと、進み具合ページが読む代表（"folder"）の
        // 状態が実行中ずっと「順番待ち」のままになり、件数も出ない形になる
        SyncProgress.beginRun(SyncState.BACKEND_FOLDER)
        // 名前の付け替えの検出は端末側の話なので、同期先を回る前に 1 回だけ（従来どおり）。
        // 失敗は握り潰さず記録へ残し、実行全体の結果にも反映する
        var renameFollowFailed = false
        runCatching { SyncRename.followRenames(app) }.onFailure {
            renameFollowFailed = true
            SyncLog.record(app, primaryBackend(app), SyncLog.KIND_RENAME, "", "follow", false, "",
                SyncLog.encodeReason(SyncLog.REASON_ERROR, it.message ?: it.javaClass.simpleName))
        }
        var allOk = !renameFollowFailed
        var anyPauseStopped = false
        for ((dest, rootDoc) in targets) {
            if (!runDestWithRetry(app, dest, rootDoc, manual)) allOk = false
            if (destPauseStopped) anyPauseStopped = true
        }
        // 一時停止で打ち切った同期先がある実行は、残りの分類が未実行のまま
        // なので完了の印（最終同期時刻・状態）を書かない。失敗でもないので、
        // 状態は落とさない
        if (allOk && !anyPauseStopped) {
            prefs(app).edit().putLong(KEY_LAST_SYNC, System.currentTimeMillis())
                .putInt(KEY_STATUS, STATUS_OK).apply()
        } else if (!allOk) setStatus(app, STATUS_FAILED)
        return allOk
    }

    /** 同期先 1 件の実行（項目16：失敗したら間を置いて最大 3 回まで試し直し、結果を記録へ残す） */
    private fun runDestWithRetry(app: Context, dest: Destination, rootDoc: DocumentFile, manual: Boolean = false): Boolean {
        var attempts = 0
        while (true) {
            attempts++
            // 試し直しでは進捗の件数を引き継がず、数え直す
            if (attempts > 1) SyncProgress.restart(dest.backend)
            var thrown: Throwable? = null
            val ok = runCatching { doSyncDest(app, dest, rootDoc) }.onFailure { thrown = it }.getOrDefault(false)
            // 追加の同期先は、記録の補足にフォルダの場所を残して見分けられるようにする
            val detail = when {
                dest.id == LEGACY_ID -> if (attempts > 1) "attempts:$attempts" else ""
                attempts > 1 -> "${dest.label} attempts:$attempts"
                else -> dest.label
            }
            if (ok) {
                // 実行の記録は他の 2 つと同じ形（移した件数と手動かどうかを含む）
                SyncLog.record(app, dest.backend, SyncLog.KIND_RUN, "", "", true, detail, "", runUpCount, runDownCount, manual = manual)
                // 一時停止で打ち切った実行は初回同期の完了印を書かない
                // （残りの分類が未実行のまま「初回が終わった」ことにしない）
                if (!destPauseStopped) SyncFirstSetup.noteCompleted(app, dest.backend)
                return true
            }
            // 失敗の理由も記録へ残す（CloudSync と同じ：例外の文／doSync の符号／一部の失敗）
            val reason = thrown?.let {
                SyncLog.encodeReason(SyncLog.REASON_ERROR, it.message ?: it.javaClass.simpleName)
            } ?: lastRunReason.ifEmpty { SyncLog.REASON_PARTIAL }
            if (attempts >= 3 || rootOf(app, dest) == null) {
                SyncLog.record(app, dest.backend, SyncLog.KIND_RUN, "", "", false, detail, reason, manual = manual)
                return false
            }
            try {
                Thread.sleep(if (attempts <= 1) 10_000L else 30_000L)
            } catch (e: InterruptedException) {
                Thread.currentThread().interrupt()
                SyncLog.record(app, dest.backend, SyncLog.KIND_RUN, "", "", false, detail, reason, manual = manual)
                return false
            }
        }
    }

    // ---- 同期本体（裏の糸でだけ呼ぶ） ----

    /** 同期先 1 件分の同期本体。規則は従来の単一の同期先のときと全く同じ */
    private fun doSyncDest(context: Context, dest: Destination, rootDoc: DocumentFile): Boolean {
        lastRunReason = ""
        runUpCount = 0
        runDownCount = 0
        destPauseStopped = false
        // 実行が始まったこと自体を進捗に出す（分類の処理が始まる前でも無表示にしない）
        SyncProgress.beginRun(dest.backend)
        val api = SafApi(context, rootDoc, dest.backend)
        // 時刻のずれの検出（F-472：フォルダ同期だけ検出が無かった。NAS と
        // 同じ作法で、同期先ルートへ探りのファイルを作って時刻を読む）
        runCatching { api.clockProbe()?.let { noteSkew(context, dest, it) } }
        // 名前の付け替えまわりの段（項目43）：失敗は握り潰さず、記録へ残して
        // この同期先の実行の失敗に反映する（CloudSync の renameStage と同じ形）
        var renameFailed = false
        fun renameStage(name: String, block: () -> Unit) {
            runCatching(block).onFailure {
                renameFailed = true
                SyncLog.record(context, dest.backend, SyncLog.KIND_RENAME, "", name, false, "",
                    SyncLog.encodeReason(SyncLog.REASON_ERROR, it.message ?: it.javaClass.simpleName))
            }
        }
        // 同期先の付け替え（項目43）：積まれていた分を分類の同期より先に済ませる
        // （端末側の付け替え検出は runAllDestinations で 1 回だけ済ませてある）
        renameStage("remote") { applyRemoteRenames(context, api) }
        // 名前変更の記録（別の端末への伝達）。付け替えの後に読み書きする
        renameStage("notices") { syncRenameNotices(context, api) }
        // この実行がこの同期先の初回同期か（初回だけの同時刻の扱いに使う）
        val firstSync = !SyncFirstSetup.hasCompleted(context, dest.backend)
        var ok = true
        // 分類の中で例外が出ても、残りの分類は続ける（1 分類の失敗で後段が
        // 全て飛ぶと、直せる分類まで止まってしまうため）。失敗した分類名は
        // 実行の失敗理由に残す（CloudSync の cat と同じ形）
        val failedCats = ArrayList<String>()
        fun cat(name: String, block: () -> Boolean): Boolean =
            runCatching(block).getOrElse { failedCats += name; false }
        // 実行中に一時停止が入ったら、分類の区切りで止める（失敗にはしない。
        // CloudSync・NasSync の checkStop と同じ。F-300 のフォルダ分）
        var stopped = false
        fun checkStop() { if (paused(context)) stopped = true }
        // 転送の順番（項目28）：セーブ → ゲームごとの設定 → ステートの順（他と同じ）
        if (!stopped && syncCategory(context, SyncState.FOLDER_SAVES)) {
            ok = cat(SyncState.FOLDER_SAVES) { syncDir(context, api, SyncState.FOLDER_SAVES, UserData.dir(context, "saves"), firstSync = firstSync) } && ok
        }
        checkStop()
        if (!stopped && syncCategory(context, SyncState.FOLDER_SETTINGS)) {
            val prefsDir = File(context.applicationInfo.dataDir, "shared_prefs")
            ok = cat(SyncState.FOLDER_SETTINGS) { syncDir(context, api, SyncState.FOLDER_SETTINGS, prefsDir, firstSync = firstSync) {
                it.name.startsWith("game_") && it.name.endsWith(".xml")
            } } && ok
        }
        checkStop()
        if (!stopped && syncCategory(context, SyncState.FOLDER_STATES)) {
            ok = cat(SyncState.FOLDER_STATES) { syncDir(context, api, SyncState.FOLDER_STATES, UserData.dir(context, "states"), firstSync = firstSync) } && ok
        }
        checkStop()
        if (!stopped && syncCategory(context, SyncExtra.FOLDER_CHEATS)) {
            // チート分類の対象は .cheats の形だけに絞る（F-127）
            ok = cat(SyncExtra.FOLDER_CHEATS) { syncDir(context, api, SyncExtra.FOLDER_CHEATS, UserData.dir(context, "cheats"), firstSync = firstSync) {
                it.name.endsWith(".cheats") && syncable(it.name)
            } } && ok
        }
        checkStop()
        if (!stopped && syncCategory(context, SyncExtra.FOLDER_PLUGINS)) {
            ok = cat(SyncExtra.FOLDER_PLUGINS) { syncPlugins(context, api, firstSync) } && ok
        }
        if (renameFailed) ok = false
        // 名前変更の段だけが失敗したときも、実行の記録に理由の文を残す
        if (renameFailed && lastRunReason.isEmpty()) {
            lastRunReason = SyncLog.encodeReason(SyncLog.REASON_PARTIAL, "rename")
        }
        if (!ok && failedCats.isNotEmpty() && lastRunReason.isEmpty()) {
            lastRunReason = SyncLog.encodeReason(SyncLog.REASON_PARTIAL, "categories:" + failedCats.joinToString(","))
        }
        // 一時停止で打ち切ったか（この同期先では stopped は一時停止でしか立たない）
        destPauseStopped = stopped
        // 状態と最終同期時刻は、全同期先を通した結果として呼び出し側が更新する
        return ok
    }

    /**
     * 同期先の名前の付け替え（項目43）：待ち行列の分を、分類の同期より先に済ませる。
     * 新しい名前のファイルが既にあるときは上書きしない。旧名と新名の中身が
     * 同一と確認できたときは、旧名側（同一の写し）とそのサイドカーを消して
     * 付け替えを完了させる。中身が違う・確かめられないときは、待ち行列から
     * 落とさずに残し、競合として記録する（次回以降の同期で確かめ直す）。
     * 名前を戻せない提供者では付け替えに失敗し、待ち行列に残って次回に回る。
     */
    private fun applyRemoteRenames(context: Context, api: SafApi) {
        val pending = SyncRename.pendingRemoteRenames(context, api.backend)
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
                                SyncRename.onRemoteRenamed(context, api.backend, item)
                                SyncLog.record(context, api.backend, SyncLog.KIND_RENAME,
                                    folder, item.newName, true, "already")
                            }
                            // 中身が同一と確認できた：旧名側とサイドカーを消して付け替えを完了させる
                            sameRemoteContent(context, api, folder, item.oldName, oldRf, item.newName, newRf) -> {
                                if (api.delete(folder, item.oldName)) {
                                    runCatching { api.delete(folder, SyncMeta.sidecarName(item.oldName)) }
                                    SyncRename.onRemoteRenamed(context, api.backend, item)
                                    SyncLog.record(context, api.backend, SyncLog.KIND_RENAME,
                                        folder, item.newName, true, "merged")
                                }
                            }
                            // 中身が違う・確かめられない：落とさず残し、競合として記録する
                            else -> SyncRename.recordNameConflict(
                                context, api.backend, folder, item.oldName)
                        }
                    }
                    item.oldName in remote -> {
                        if (api.rename(folder, item.oldName, item.newName)) {
                            runCatching {
                                api.rename(folder, SyncMeta.sidecarName(item.oldName), SyncMeta.sidecarName(item.newName))
                            }
                            SyncRename.onRemoteRenamed(context, api.backend, item)
                            SyncLog.record(context, api.backend, SyncLog.KIND_RENAME,
                                folder, item.newName, true)
                        }
                    }
                    else -> SyncRename.onRemoteRenamed(context, api.backend, item)
                }
            }
        }
    }

    /** 同期先の 2 ファイルの中身が同一か（大きさが違えば即不同。同じなら受けて比べる） */
    private fun sameRemoteContent(
        context: Context, api: SafApi, folder: String,
        oldName: String, oldRf: SafApi.Remote, newName: String, newRf: SafApi.Remote
    ): Boolean {
        if (oldRf.size != newRf.size) return false
        val dir = File(context.cacheDir, "renamecmp").apply { mkdirs() }
        val fa = File(dir, "folder-a.bin")
        val fb = File(dir, "folder-b.bin")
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
    private fun syncRenameNotices(context: Context, api: SafApi) {
        val backend = api.backend
        val readDir = File(context.cacheDir, "renameledger").apply { mkdirs() }
        val remote = api.listFiles(SyncRename.LEDGER_FOLDER) ?: emptyMap()
        val found = ArrayList<SyncRename.Notice>()
        val unreadable = ArrayList<String>()
        val seenIds = HashSet<String>()
        // 適用済みの記録は読み直さない（F-461。他の 2 方式と同じ）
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

    /** 同期から外す名前（予備や一時ファイルと、端末名のサイドカー） */
    private fun syncable(name: String) = !name.startsWith(".") && !SyncState.isTempName(name) && !name.endsWith(".ssresume") && !SyncMeta.isSidecar(name)

    /** 分類フォルダの同一性マーカーの名前（NasSync と同じ） */
    private val FOLDER_ID_MARKER = ".mgba-folder-id"

    /**
     * 分類フォルダへ同一性マーカーを置く（フォルダが作り直された検出用）。
     * 置けたかどうかを返す：置けなかった場合は「マーカーが無い」ことが
     * フォルダの作り直しを意味しないため、呼び出し側は記録を消さない。
     */
    private fun writeFolderMarker(context: Context, api: SafApi, folderName: String): Boolean {
        return runCatching {
            val tmp = File(context.cacheDir, FOLDER_ID_MARKER)
            tmp.writeText(java.util.UUID.randomUUID().toString())
            val ok = api.upload(folderName, tmp)
            tmp.delete()
            ok
        }.getOrDefault(false)
    }

    private fun syncDir(
        context: Context,
        api: SafApi,
        folderName: String,
        localDir: File,
        firstSync: Boolean = false,
        filter: (File) -> Boolean = { syncable(it.name) }
    ): Boolean {
        if (!localDir.exists()) localDir.mkdirs()
        if (!api.ensureDir(folderName)) return false
        val remote = api.listFiles(folderName) ?: return false
        // 分類フォルダが作り直されていたら（マーカーが無く、その分類の記録が
        // 残っている）、その分類の記録を空にしてから判断する（CloudSync と同じ）。
        // マーカーを置けなかった場合は作り直しと断定できないため、記録は
        // 消さずに次回へ持ち越す（置けないたびに記録が消える劣化を防ぐ）
        if (FOLDER_ID_MARKER !in remote) {
            val hadRecords = SyncState.hasFolderRecords(context, api.backend, folderName)
            val marked = writeFolderMarker(context, api, folderName)
            if (hadRecords && marked) {
                SyncState.clearFolderRecords(context, api.backend, folderName)
                SyncMeta.clearProviderFolder(context, api.backend, folderName)
            }
        }
        val locals = (localDir.listFiles() ?: emptyArray()).filter { it.isFile && filter(it) }
        val localByName = locals.associateBy { it.name }
        // 大文字小文字だけが違う名前の組は、区別しないファイルシステムでは
        // 片方が潰れるため、どちらも触らない（CloudSync と同じ。記録へ残す）
        val caseDupes = SyncState.caseDuplicateNames(remote.keys + localByName.keys)
        SyncProgress.begin(api.backend, folderName, remote.size + localByName.keys.count { it !in remote })
        var ok = true
        for ((name, rf) in remote) {
            // 1 ファイルの例外で分類の残りが飛ばないように包む（CloudSync の syncDir と同じ形）
            try {
            if (!syncable(name)) continue
            // その分類のファイルの形をしていない遠隔名は扱わない（CloudSync と同じ）
            if (!SyncState.remoteNameFits(folderName, name)) continue
            if (name in caseDupes) {
                val last = SyncLog.entries(context, api.backend)
                    .firstOrNull { it.folder == folderName && it.name == name }
                if (last == null || last.detail != "caseduplicate") {
                    SyncLog.record(context, api.backend, SyncLog.KIND_OP, folderName, name, false, "caseduplicate")
                }
                continue
            }
            if (SyncState.isExcludedFile(context, api.backend, folderName, name)) continue
            // いま遊んでいるゲームのセーブ・ステートは触らない（終了後に同期される）
            if (SyncState.isPlayingFile(context, folderName, name)) continue
            val lf = localByName[name]
            val agreed = SyncState.agreed(context, api.backend, folderName, name)
            val div = SyncState.diverged(context, api.backend, folderName, name)
            // 「新しい方を残す」のとき競合が時刻比べで片方へ寄る印（F-098。他と同じ）
            val newerConflict = lf != null && conflictPolicy(context) == SyncMeta.ConflictPolicy.NEWER &&
                ((agreed != null && SyncState.bothChanged(lf.lastModified(), rf.modified, agreed)) ||
                    (div != null && abs(lf.lastModified() - div.first) > TOLERANCE_MS &&
                        abs(rf.modified - div.second) > TOLERANCE_MS))
            when {
                lf == null -> {
                    // 消したゲームの猶予（項目45）：猶予の間は触らず、過ぎていたら消す
                    val grace = SyncGrace.gate(context, api.backend, folderName, name)
                    if (grace == SyncGrace.HOLD) continue
                    if (grace == SyncGrace.EXPIRED) {
                        // 競合の控えがある・上書き保護の対象・合意から同期先が
                        // 変わっている・合意が無い場合は消さない（CloudSync と同じ）
                        if (SyncState.hasConflict(context, api.backend, folderName, name)) continue
                        if (SyncExtra.isProtectedFile(context, folderName, name)) continue
                        if (agreed == null || abs(rf.modified - agreed) > TOLERANCE_MS) continue
                        val r = api.delete(folderName, name)
                        if (r) {
                            runCatching { api.delete(folderName, SyncMeta.sidecarName(name)) }
                            SyncState.clearAgreed(context, api.backend, folderName, name)
                            SyncState.clearDiverged(context, api.backend, folderName, name)
                            SyncMeta.clearDevice(context, api.backend, folderName, name)
                        }
                        ok = r && ok
                        continue
                    }
                    if (SyncState.hasConflict(context, api.backend, folderName, name)) continue
                    // 削除の伝播（項目12）：合意時刻の版がそのまま残っている場合だけ、
                    // この端末で消したとみなしてフォルダ側も消す
                    if (propagateDeletes(context) && agreed != null && abs(rf.modified - agreed) <= TOLERANCE_MS &&
                        !SyncExtra.isProtectedFile(context, folderName, name)
                    ) {
                        val r = api.delete(folderName, name)
                        if (r) {
                            runCatching { api.delete(folderName, SyncMeta.sidecarName(name)) }
                            SyncState.clearAgreed(context, api.backend, folderName, name)
                            SyncState.clearDiverged(context, api.backend, folderName, name)
                            SyncMeta.clearDevice(context, api.backend, folderName, name)
                        }
                        ok = r && ok
                        continue
                    }
                    val r = download(context, api, folderName, name, rf, File(localDir, name), remote, expectedLocalModified = 0L)
                    if (r) {
                        SyncState.setAgreed(context, api.backend, folderName, name, rf.modified)
                        SyncState.clearDiverged(context, api.backend, folderName, name)
                    }
                    ok = r && ok
                }
                // 「両方残す」で分かれたまま合意した組み合わせ（項目35）：両側とも
                // その時刻から動いていなければ、違う版のままでも同期済みとして扱う
                div != null && SyncState.divergedUnchanged(lf.lastModified(), rf.modified, div) -> {
                    SyncState.removeConflict(context, api.backend, folderName, name)
                }
                // 分かれた合意から端末だけが動いた：通常の送信
                div != null && abs(lf.lastModified() - div.first) > TOLERANCE_MS && abs(rf.modified - div.second) <= TOLERANCE_MS -> {
                    val r = uploadAligned(context, api, folderName, name, lf, rf.modified)
                    ok = r && ok
                }
                // 分かれた合意から同期先だけが動いた：通常の受信
                div != null && abs(rf.modified - div.second) > TOLERANCE_MS && abs(lf.lastModified() - div.first) <= TOLERANCE_MS -> {
                    // 上書き保護（項目22）：保護されたゲームのセーブは受けない
                    if (SyncExtra.isProtectedFile(context, folderName, name)) {
                        SyncLog.record(context, api.backend, SyncLog.KIND_PROTECT, folderName, name, true)
                    } else {
                        val r = download(context, api, folderName, name, rf, lf, remote, expectedLocalModified = lf.lastModified())
                        if (r) {
                            SyncState.setAgreed(context, api.backend, folderName, name, rf.modified)
                            SyncState.removeConflict(context, api.backend, folderName, name)
                            SyncState.clearDiverged(context, api.backend, folderName, name)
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
                        SyncLog.record(context, api.backend, SyncLog.KIND_PROTECT, folderName, name, true)
                        continue
                    }
                    val r = download(context, api, folderName, name, rf, lf, remote, expectedLocalModified = lf.lastModified())
                    if (r) {
                        SyncState.setAgreed(context, api.backend, folderName, name, rf.modified)
                        SyncState.removeConflict(context, api.backend, folderName, name)
                        SyncState.clearDiverged(context, api.backend, folderName, name)
                        if (newerConflict) SyncLog.record(context, api.backend, SyncLog.KIND_OP, folderName, name, true, "conflict-newer:remote")
                    }
                    ok = r && ok
                }
                lf.lastModified() > rf.modified + TOLERANCE_MS -> {
                    val r = uploadAligned(context, api, folderName, name, lf, rf.modified)
                    if (r && newerConflict) SyncLog.record(context, api.backend, SyncLog.KIND_OP, folderName, name, true, "conflict-newer:local")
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
                    if (newerConflict) SyncLog.record(context, api.backend, SyncLog.KIND_OP, folderName, name, true, "conflict-newer:sametime")
                    if (agreed == null) SyncState.setAgreed(context, api.backend, folderName, name, lf.lastModified())
                    fetchDevice(context, api, folderName, name, remote)
                    SyncState.removeConflict(context, api.backend, folderName, name)
                    SyncState.clearDiverged(context, api.backend, folderName, name)
                }
            }
            } catch (e: Throwable) {
                ok = false
                SyncLog.record(context, api.backend, SyncLog.KIND_OP, folderName, name, false, "file-error",
                    SyncLog.encodeReason(SyncLog.REASON_ERROR, e.message ?: e.javaClass.simpleName))
            }
            // 進捗は「処理した件数」で数える（他の 2 つと同じ）
            SyncProgress.tick(api.backend, name)
        }
        for ((name, lf) in localByName) {
            try {
            if (name in remote) continue
            if (name in caseDupes) continue
            if (SyncState.isExcludedFile(context, api.backend, folderName, name)) continue
            if (SyncState.isPlayingFile(context, folderName, name)) continue
            // 同期先で消したファイルは、端末側がそれから変わっていないうちは上げ直さない
            if (SyncState.remoteDeletedBlocks(context, api.backend, folderName, name, lf)) continue
            if (SyncState.hasConflict(context, api.backend, folderName, name)) continue
            val r = uploadAligned(context, api, folderName, name, lf)
            ok = r && ok
            } catch (e: Throwable) {
                ok = false
                SyncLog.record(context, api.backend, SyncLog.KIND_OP, folderName, name, false, "file-error",
                    SyncLog.encodeReason(SyncLog.REASON_ERROR, e.message ?: e.javaClass.simpleName))
            }
            if (name !in remote) SyncProgress.tick(api.backend, name)
        }
        return ok
    }

    /**
     * 送信して、向こうに書かれた更新時刻へ端末側を寄せて合意を記録する
     * （フォルダ側は更新時刻を書き込めないための合わせ方）。通常の送信が
     * 済めば、正本はそろったので分かれた合意（項目35）も消す。
     */
    private fun uploadAligned(context: Context, api: SafApi, folderName: String, name: String, lf: File, rfModified: Long = -1L): Boolean {
        // 時刻だけが動いたファイル（中身は合意した版と同一で、同期先も合意から
        // 動いていない）は送り直さない（CloudSync と同じ。2026-12-28）
        val agreedT = SyncState.agreed(context, api.backend, folderName, name)
        if (rfModified >= 0L && agreedT != null && kotlin.math.abs(rfModified - agreedT) <= TOLERANCE_MS &&
            SyncState.diverged(context, api.backend, folderName, name) == null &&
            SyncState.agreedContentMatches(context, api.backend, folderName, name, lf)
        ) {
            runCatching { lf.setLastModified(rfModified) }
            SyncState.setAgreed(context, api.backend, folderName, name, rfModified)
            SyncState.removeConflict(context, api.backend, folderName, name)
            SyncState.clearDiverged(context, api.backend, folderName, name)
            return true
        }
        val r = uploadOne(context, api, folderName, lf, fpName = name)
        if (r) {
            // 同期先の実時刻は単一ファイルの照会で取る（F-464：分類全体の
            // 一覧し直しは、送信のたびに全件走査になっていた）
            val stored = api.stat(folderName, name)
            if (stored != null) {
                lf.setLastModified(stored.modified)
                SyncState.setAgreed(context, api.backend, folderName, name, stored.modified)
            } else {
                SyncState.setAgreed(context, api.backend, folderName, name, lf.lastModified())
            }
            pushDevice(context, api, folderName, lf)
            SyncState.removeConflict(context, api.backend, folderName, name)
            SyncState.clearDiverged(context, api.backend, folderName, name)
        }
        return r
    }

    /**
     * 競合の処理（項目35）。扱いは設定（[conflictPolicy]）で決まる：
     *   POPUP＝控えを残して利用者の選択を待つ（項目1の従来どおり）。
     *   BOTH＝両方の版を競合コピーの名前で残し、正本は両側とも今のまま。
     *     組み合わせを「分かれた合意」として記録するので、次回は両方とも
     *     動いていなければ同期済みとして扱われる。
     *   NEWER＝呼び出し側の条件でこの関数には来ない（時刻比べが寄せる）。
     * 戻り値 false は「両方残すのに失敗して、選択ポップアップへ回した」とき。
     */
    private fun handleConflict(context: Context, api: SafApi, folderName: String, name: String, lf: File, rf: SafApi.Remote, localDir: File, remote: Map<String, SafApi.Remote>): Boolean {
        if (conflictPolicy(context) == SyncMeta.ConflictPolicy.BOTH &&
            keepBoth(context, api, folderName, name, lf, rf, localDir, remote)
        ) {
            SyncState.setDiverged(context, api.backend, folderName, name, lf.lastModified(), rf.modified)
            SyncState.removeConflict(context, api.backend, folderName, name)
            return true
        }
        // POPUP のときと、両方残すのに失敗したときは、勝手にどちらかを
        // 潰さず、控えを残して利用者の選択を待つ
        // 競合の検出自体を記録へ残す（POPUP の競合も記録画面で追える
        // ように。同じ競合で繰り返し呼ばれるため重複は抑える。F-096）
        val lastConflictLog = SyncLog.entries(context, api.backend)
            .firstOrNull { it.folder == folderName && it.name == name }
        if (lastConflictLog == null || lastConflictLog.detail != "conflict") {
            SyncLog.record(context, api.backend, SyncLog.KIND_OP, folderName, name, true, "conflict")
        }
        SyncState.addConflict(context, SyncState.Conflict(
            api.backend, folderName, name,
            lf.lastModified(), rf.modified, null, rf.size,
            SyncMeta.deviceFor(context, api.backend, folderName, name), lf.length()))
        return conflictPolicy(context) != SyncMeta.ConflictPolicy.BOTH
    }

    /**
     * 「両方残す」の実体（項目35）：同期先の版は競合コピーの名前で端末へ受け、
     * 端末の版は競合コピーの名前で同期先へ送る。正本の名前の両側は触らない。
     * 名前は「元の名前.conflict-<端末>-<その版の日時>」（SyncState が決める）。
     * コピーは通常のファイルとして次回以降の同期でも行き来するので、
     * 最終的には両方の版が両側にそろう。
     */
    private fun keepBoth(context: Context, api: SafApi, folderName: String, name: String, lf: File, rf: SafApi.Remote, localDir: File, remote: Map<String, SafApi.Remote>): Boolean {
        val remoteDevice = SyncMeta.deviceFor(context, api.backend, folderName, name)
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
            if (!downloadInner(api, folderName, name, rf, File(localDir, localCopyName))) return false
        }
        // 同期先側も同じ（F-094。ステートは圧縮形のため長さでは確かめない）
        val remoteBase = SyncState.conflictCopyBaseName(name, SyncMeta.deviceName(context), lf.lastModified())
        val remoteExisting = remote[remoteBase]
        if (remoteExisting != null && folderName != SyncState.FOLDER_STATES && remoteExisting.size == lf.length()) {
            SyncLog.record(context, api.backend, SyncLog.KIND_BOTH, folderName, name, true)
            return true
        }
        val remoteCopyName = SyncState.conflictCopyName(name, SyncMeta.deviceName(context), lf.lastModified()) { candidate ->
            candidate in remote || File(localDir, candidate).exists()
        }
        val tmpDir = File(context.cacheDir, "syncboth/folder").apply { mkdirs() }
        val tmp = File(tmpDir, remoteCopyName)
        val copied = runCatching {
            lf.copyTo(tmp, overwrite = true)
            tmp.setLastModified(lf.lastModified())
            true
        }.getOrDefault(false)
        if (!copied) { tmp.delete(); return false }
        // ステートは通常の送信と同じく、圧縮した形で送る（項目17）
        val packed = if (folderName == SyncState.FOLDER_STATES && StateZip.isStateName(remoteCopyName)) {
            StateZip.packToTemp(context, tmp)
        } else null
        val sent = api.upload(folderName, packed ?: tmp)
        packed?.delete()
        tmp.delete()
        if (!sent) return false
        SyncLog.record(context, api.backend, SyncLog.KIND_BOTH, folderName, name, true)
        return true
    }

    /** フォルダ側から受ける（結果は同期の記録へ残す。項目13） */
    private fun download(context: Context, api: SafApi, folderName: String, name: String, rf: SafApi.Remote, target: File, remote: Map<String, SafApi.Remote>, forcePlugin: Boolean = false, expectedLocalModified: Long = -1L): Boolean {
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
        var r = downloadInner(api, folderName, name, rf, target, expectedLocalModified)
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
                                api.backend, folderName, name,
                                localMtime, rf.modified, null, rf.size,
                                SyncMeta.deviceFor(context, api.backend, folderName, name), target.length()))
                            ok = false
                        }
                    }
                }
                if (ok && isSettingsXml) {
                    // 端末固有キーを端末側の値へ戻し、時刻はフォルダ側に合わせ直す
                    // （提供者が時刻を返さない場合は合わせ直さない。downloadInner と同じ）
                    SyncState.mergeSettingsDownload(target, prevSettingsBytes)
                    // 型違いの項目は落とす（CloudSync と同じ歯止め）
                    QrShare.sanitizeGameSettingsFile(context, target)
                    if (rf.modified > 0L) target.setLastModified(rf.modified)
                }
                ok
            }
        }
        if (r) {
            fetchDevice(context, api, folderName, name, remote)
            runDownCount++
            // 合意した内容の指紋を、受けた版の端末側ファイルで残す
            SyncState.noteAgreedContent(context, api.backend, folderName, name, target)
        }
        SyncLog.record(context, api.backend, SyncLog.KIND_DOWN, folderName, name, r, "", failReason)
        return r
    }

    /** 受け取りの実体（NAS と同じ：長さの照合、圧縮済みステートの展開、.beforesync の予備） */
    private fun downloadInner(api: SafApi, folderName: String, name: String, rf: SafApi.Remote, target: File, expectedLocalModified: Long = -1L): Boolean {
        target.parentFile?.mkdirs()
        // 端末側の空き確認（F-458。他の 2 方式と同じ）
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
        if (!api.download(folderName, name, tmp)) {
            lastTransferReason = SyncLog.encodeReason(SyncLog.REASON_ERROR, "download")
            tmp.delete(); return false
        }
        if (rf.size >= 0 && tmp.length() != rf.size) {
            lastTransferReason = SyncLog.encodeReason(SyncLog.REASON_ERROR, "size")
            tmp.delete(); return false
        }
        // 中身の照合（F-467。NAS と同じ：もう 1 回受けた版とハッシュで照らす。
        // 合わなければ 1 回だけ受け直し、それでも合わなければ置かない）
        if (!verifyDownloaded(api, folderName, name, tmp)) {
            tmp.delete()
            if (!api.download(folderName, name, tmp)) {
                lastTransferReason = SyncLog.encodeReason(SyncLog.REASON_ERROR, "download")
                tmp.delete(); return false
            }
            if (rf.size >= 0 && tmp.length() != rf.size) {
                lastTransferReason = SyncLog.encodeReason(SyncLog.REASON_ERROR, "size")
                tmp.delete(); return false
            }
            if (!verifyDownloaded(api, folderName, name, tmp)) {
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
            // 提供者が時刻を返さない（rf.modified が 0）場合は、合わせる材料が
            // 無いため、時刻合わせの成否で転送を失敗にしない（F-009 のフォルダ
            // 同期への適用。NAS の F-006 門番と同じ考え方）。中身は長さと
            // ハッシュで照合済みで、端末側の時刻は置いた時点のまま残る
            if (rf.modified > 0L) {
                target.setLastModified(rf.modified)
                // 時刻を合わせられなかった場合は成功として返さない：合意時刻が
                // 実物の時刻と違うまま記録されると、次回に誤った新旧で判断される
                // （F-009）。中身は既に同期先の版になっているため、次回は時刻の
                // 違いで再判定される
                if (kotlin.math.abs(target.lastModified() - rf.modified) > TOLERANCE_MS) {
                    lastTransferReason = SyncLog.encodeReason(SyncLog.REASON_ERROR, "settime")
                    return@withLocalLock false
                }
            }
            true
        }
    }

    /** 送信 1 件分（項目13・項目17。ステートは圧縮した一時ファイルを送る） */
    private fun uploadOne(context: Context, api: SafApi, folderName: String, lf: File, fpName: String = lf.name): Boolean {
        // 送る中身は、端末側の鍵（SyncLock.localLock）の中で写しを取ってから
        // 送る（CloudSync と同じ。写しは同じ名前・同じ更新時刻で作る）
        val snap = SyncLock.withLocalLock {
            // 設定 XML は生きた SharedPreferences ファイル：未反映の書き込みを
            // 出し切らせてから写しを取る（CloudSync と同じ。2026-12-29）
            if (folderName == SyncState.FOLDER_SETTINGS) SyncState.flushSettingsWrites(context)
            runCatching {
                val dir = File(context.cacheDir, "syncsnap/folder").apply { mkdirs() }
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
        val stored = packed ?: src
        var r = api.upload(folderName, stored)
        // 中身の照合（F-467。NAS と同じ：送った版を読み戻してハッシュで照らす）
        if (r && !verifyRemoteCopy(context, api, folderName, stored)) {
            val r2 = api.upload(folderName, stored)
            if (r2 && verifyRemoteCopy(context, api, folderName, stored)) {
                SyncLog.record(context, api.backend, SyncLog.KIND_VERIFY, folderName, lf.name, true, "resent")
            } else {
                runCatching { api.delete(folderName, lf.name) }
                SyncLog.record(context, api.backend, SyncLog.KIND_VERIFY, folderName, lf.name, false, "mismatch")
                r = false
            }
        }
        packed?.delete()
        if (r) {
            runUpCount++
            // 合意した内容の指紋は、送り終わった時点で端末側の実ファイルから
            // 取り直す（CloudSync と同じ。転送の間に実ファイルが変わっていたら、
            // 実際に送った版（写し）の中身で残す。2026-12-29）
            val noted = when {
                snap == null -> lf
                lf.isFile && lf.lastModified() == snap.lastModified() -> lf
                else -> snap
            }
            SyncState.noteAgreedContent(context, api.backend, folderName, fpName, noted)
        }
        snap?.delete()
        SyncLog.record(context, api.backend, SyncLog.KIND_UP, folderName, lf.name, r, "",
            if (r) "" else SyncLog.encodeReason(SyncLog.REASON_ERROR, "upload"))
        return r
    }

    /** 同期先へ送った版を読み戻し、送ったファイルとハッシュで照合する（F-467） */
    private fun verifyRemoteCopy(context: Context, api: SafApi, folderName: String, stored: File): Boolean {
        val dir = File(context.cacheDir, "syncverify/folder").apply { mkdirs() }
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
    private fun verifyDownloaded(api: SafApi, folderName: String, name: String, tmp: File): Boolean {
        val back = File(tmp.parentFile, tmp.name + ".verify")
        val ok = runCatching {
            api.download(folderName, name, back) &&
                back.length() == tmp.length() &&
                StateDelta.sha256Hex(back) == StateDelta.sha256Hex(tmp)
        }.getOrDefault(false)
        back.delete()
        return ok
    }

    /** 同期先のサイドカーから更新端末を引く（項目8。NAS と同じ） */
    private fun fetchDevice(context: Context, api: SafApi, folderName: String, name: String, remote: Map<String, SafApi.Remote>): String? {
        val sc = remote[SyncMeta.sidecarName(name)]
        if (sc == null) {
            SyncMeta.clearDevice(context, api.backend, folderName, name)
            SyncMeta.clearSidecarModified(context, api.backend, folderName, name)
            return null
        }
        // サイドカーが前回取得した版のままなら、受け直さず控えを使う（F-463）
        if (SyncMeta.sidecarModified(context, api.backend, folderName, name) == sc.modified) {
            SyncMeta.deviceFor(context, api.backend, folderName, name)?.let { return it }
        }
        val tmp = SyncMeta.sidecarTempTarget(context, api.backend, folderName, name)
        if (!api.download(folderName, SyncMeta.sidecarName(name), tmp)) {
            tmp.delete()
            return SyncMeta.deviceFor(context, api.backend, folderName, name)
        }
        SyncMeta.consumeSidecarTemp(context, api.backend, folderName, name)
        SyncMeta.recordSidecarModified(context, api.backend, folderName, name, sc.modified)
        return SyncMeta.deviceFor(context, api.backend, folderName, name)
    }

    /** 上げたファイルのサイドカーも一緒に上げる（項目8）。失敗しても同期は止めない */
    private fun pushDevice(context: Context, api: SafApi, folderName: String, lf: File) {
        SyncMeta.recordDevice(context, api.backend, folderName, lf.name, SyncMeta.deviceName(context))
        runCatching {
            val tmp = SyncMeta.writeSidecarTemp(context, api.backend, folderName, lf.name, lf.lastModified())
            api.upload(folderName, tmp)
        }
    }

    /** 端末側のフォルダ（分類名から。他の 2 つと同じ置き場所） */
    private fun localDir(context: Context, folder: String): File = when (folder) {
        SyncState.FOLDER_SETTINGS -> File(context.applicationInfo.dataDir, "shared_prefs")
        else -> UserData.dir(context, folder)
    }

    /** 同期名から端末側の実ファイルを引く（プラグインは saveedit 側。実在しなければ null） */
    private fun localSyncFile(context: Context, folder: String, name: String): File? =
        if (folder == SyncExtra.FOLDER_PLUGINS) SyncExtra.pluginLocalTarget(context, name)?.takeIf { it.isFile }
        else File(localDir(context, folder), name).takeIf { it.isFile }

    // ---- プラグイン（項目26。入れ子を平らな同期名で扱い、規則は syncDir と同じ） ----

    /**
     * 初回同期で、時刻がほぼ同じファイルの中身が違うか。同期先にハッシュが
     * 無いため、大きさが違うときは違い確定、大きさが同じ（または分からない）
     * ときは同期先ファイルを読んでハッシュで比べる。ステートは同期先が
     * 圧縮形のため大きさでは比べられず、読んだバイト列を展開してから比べる。
     * 読み取り・展開・ハッシュのいずれかが失敗したときは、等しいと確認
     * できないので違うものとして扱う（競合側に倒す）。初回以外からは
     * 呼ばれないので、通常の同期の判定には影響しない。
     */
    private fun firstSyncContentDiffers(context: Context, api: SafApi, folderName: String, name: String, lf: File, rf: SafApi.Remote): Boolean {
        if (folderName != SyncState.FOLDER_STATES && rf.size >= 0 && lf.length() != rf.size) return true
        val dir = File(context.cacheDir, "firstcmp/folder").apply { mkdirs() }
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

    private fun syncPlugins(context: Context, api: SafApi, firstSync: Boolean = false): Boolean {
        val folderName = SyncExtra.FOLDER_PLUGINS
        if (!api.ensureDir(folderName)) return false
        val remote = api.listFiles(folderName) ?: return false
        // 分類フォルダの同一性確認（F-025 の残り：syncDir と同じ。プラグイン
        // 分類だけ確認が無く、フォルダが作り直されても旧い記録で判断していた）
        if (FOLDER_ID_MARKER !in remote) {
            val hadRecords = SyncState.hasFolderRecords(context, api.backend, folderName)
            val marked = writeFolderMarker(context, api, folderName)
            if (hadRecords && marked) {
                SyncState.clearFolderRecords(context, api.backend, folderName)
                SyncMeta.clearProviderFolder(context, api.backend, folderName)
            }
        }
        val locals = SyncExtra.pluginLocalFiles(context)
        // 大文字小文字だけが違う名前の組は syncDir と同じく触らない（F-243 の残り）
        val caseDupes = SyncState.caseDuplicateNames(remote.keys + locals.keys)
        SyncProgress.begin(api.backend, folderName, remote.size + locals.keys.count { it !in remote })
        var ok = true
        for ((name, rf) in remote) {
            try {
            if (!syncable(name)) continue
            // 解釈できない遠隔名は、削除（猶予切れ・伝播）の対象にもしない
            if (SyncExtra.pluginParts(name) == null) continue
            if (SyncExtra.isExcludedPlugin(context, api.backend, name)) continue
            if (name in caseDupes) {
                val lastDupe = SyncLog.entries(context, api.backend)
                    .firstOrNull { it.folder == folderName && it.name == name }
                if (lastDupe == null || lastDupe.detail != "caseduplicate") {
                    SyncLog.record(context, api.backend, SyncLog.KIND_OP, folderName, name, false, "caseduplicate")
                }
                continue
            }
            // 競合コピーは通常のプラグインとして扱わない（F-089。他の 2 つと同じ）
            if (SyncState.conflictBaseName(name) != name) continue
            val lf = locals[name]
            val agreed = SyncState.agreed(context, api.backend, folderName, name)
            val div = SyncState.diverged(context, api.backend, folderName, name)
            // 「新しい方を残す」のとき競合が時刻比べで片方へ寄る印（F-098。syncDir と同じ）
            val newerConflict = lf != null && conflictPolicy(context) == SyncMeta.ConflictPolicy.NEWER &&
                ((agreed != null && SyncState.bothChanged(lf.lastModified(), rf.modified, agreed)) ||
                    (div != null && abs(lf.lastModified() - div.first) > TOLERANCE_MS &&
                        abs(rf.modified - div.second) > TOLERANCE_MS))
            when {
                lf == null -> {
                    // 消したゲームの猶予（項目45。プラグインも同じ門番を通す）
                    val grace = SyncGrace.gate(context, api.backend, folderName, name)
                    if (grace == SyncGrace.HOLD) continue
                    if (grace == SyncGrace.EXPIRED) {
                        // 競合の控えがある・合意から同期先が変わっている・合意が
                        // 無い場合は消さない（syncDir と同じ規則）
                        if (SyncState.hasConflict(context, api.backend, folderName, name)) continue
                        if (agreed == null || abs(rf.modified - agreed) > TOLERANCE_MS) continue
                        val r = api.delete(folderName, name)
                        if (r) {
                            SyncState.clearAgreed(context, api.backend, folderName, name)
                            SyncState.clearDiverged(context, api.backend, folderName, name)
                        }
                        ok = r && ok
                        continue
                    }
                    if (SyncState.hasConflict(context, api.backend, folderName, name)) continue
                    if (propagateDeletes(context) && agreed != null && abs(rf.modified - agreed) <= TOLERANCE_MS) {
                        val r = api.delete(folderName, name)
                        if (r) {
                            SyncState.clearAgreed(context, api.backend, folderName, name)
                            SyncState.clearDiverged(context, api.backend, folderName, name)
                        }
                        ok = r && ok
                        continue
                    }
                    val target = SyncExtra.pluginLocalTarget(context, name) ?: continue
                    val r = download(context, api, folderName, name, rf, target, remote, expectedLocalModified = 0L)
                    if (r) {
                        SyncState.setAgreed(context, api.backend, folderName, name, rf.modified)
                        SyncState.clearDiverged(context, api.backend, folderName, name)
                    }
                    ok = r && ok
                }
                // 「両方残す」で分かれたまま合意した組み合わせ（項目35。syncDir と同じ）
                div != null && SyncState.divergedUnchanged(lf.lastModified(), rf.modified, div) -> {
                    SyncState.removeConflict(context, api.backend, folderName, name)
                }
                // 分かれた合意から端末だけが動いた：通常の送信
                div != null && abs(lf.lastModified() - div.first) > TOLERANCE_MS && abs(rf.modified - div.second) <= TOLERANCE_MS -> {
                    val r = uploadOne(context, api, folderName, lf, fpName = name)
                    if (r) {
                        val stored = api.stat(folderName, name)
                        if (stored != null) {
                            lf.setLastModified(stored.modified)
                            SyncState.setAgreed(context, api.backend, folderName, name, stored.modified)
                        } else {
                            SyncState.setAgreed(context, api.backend, folderName, name, lf.lastModified())
                        }
                        SyncState.removeConflict(context, api.backend, folderName, name)
                        SyncState.clearDiverged(context, api.backend, folderName, name)
                    }
                    ok = r && ok
                }
                // 分かれた合意から同期先だけが動いた：通常の受信
                div != null && abs(rf.modified - div.second) > TOLERANCE_MS && abs(lf.lastModified() - div.first) <= TOLERANCE_MS -> {
                    val r = download(context, api, folderName, name, rf, lf, remote, expectedLocalModified = lf.lastModified())
                    if (r) {
                        SyncState.setAgreed(context, api.backend, folderName, name, rf.modified)
                        SyncState.removeConflict(context, api.backend, folderName, name)
                        SyncState.clearDiverged(context, api.backend, folderName, name)
                    }
                    ok = r && ok
                }
                ((agreed != null && SyncState.bothChanged(lf.lastModified(), rf.modified, agreed)) || div != null) &&
                    conflictPolicy(context) != SyncMeta.ConflictPolicy.NEWER -> {
                    if (!handlePluginConflict(context, api, folderName, name, lf, rf, remote)) ok = false
                }
                rf.modified > lf.lastModified() + TOLERANCE_MS -> {
                    val r = download(context, api, folderName, name, rf, lf, remote, expectedLocalModified = lf.lastModified())
                    if (r) {
                        SyncState.setAgreed(context, api.backend, folderName, name, rf.modified)
                        SyncState.removeConflict(context, api.backend, folderName, name)
                        SyncState.clearDiverged(context, api.backend, folderName, name)
                        if (newerConflict) SyncLog.record(context, api.backend, SyncLog.KIND_OP, folderName, name, true, "conflict-newer:remote")
                    }
                    ok = r && ok
                }
                lf.lastModified() > rf.modified + TOLERANCE_MS -> {
                    val r = uploadOne(context, api, folderName, lf, fpName = name)
                    if (r) {
                        val stored = api.stat(folderName, name)
                        if (stored != null) {
                            lf.setLastModified(stored.modified)
                            SyncState.setAgreed(context, api.backend, folderName, name, stored.modified)
                        } else {
                            SyncState.setAgreed(context, api.backend, folderName, name, lf.lastModified())
                        }
                        SyncState.removeConflict(context, api.backend, folderName, name)
                        SyncState.clearDiverged(context, api.backend, folderName, name)
                        if (newerConflict) SyncLog.record(context, api.backend, SyncLog.KIND_OP, folderName, name, true, "conflict-newer:local")
                    }
                    ok = r && ok
                }
                // 初回同期だけ：合意記録が無いファイルは、中身が違うものを競合として残す
                firstSync && agreed == null &&
                    conflictPolicy(context) != SyncMeta.ConflictPolicy.NEWER &&
                    firstSyncContentDiffers(context, api, folderName, name, lf, rf) -> {
                    if (!handlePluginConflict(context, api, folderName, name, lf, rf, remote)) ok = false
                }
                else -> {
                    if (newerConflict) SyncLog.record(context, api.backend, SyncLog.KIND_OP, folderName, name, true, "conflict-newer:sametime")
                    if (agreed == null) SyncState.setAgreed(context, api.backend, folderName, name, lf.lastModified())
                    SyncState.removeConflict(context, api.backend, folderName, name)
                    SyncState.clearDiverged(context, api.backend, folderName, name)
                }
            }
            } catch (e: Throwable) {
                ok = false
                SyncLog.record(context, api.backend, SyncLog.KIND_OP, folderName, name, false, "file-error",
                    SyncLog.encodeReason(SyncLog.REASON_ERROR, e.message ?: e.javaClass.simpleName))
            }
            SyncProgress.tick(api.backend, name)
        }
        for ((name, lf) in locals) {
            try {
            if (name in remote) continue
            if (name in caseDupes) continue
            if (SyncExtra.isExcludedPlugin(context, api.backend, name)) continue
            if (SyncState.remoteDeletedBlocks(context, api.backend, folderName, name, lf)) continue
            if (SyncState.hasConflict(context, api.backend, folderName, name)) continue
            val r = uploadOne(context, api, folderName, lf, fpName = name)
            if (r) {
                val stored = api.stat(folderName, name)
                if (stored != null) {
                    lf.setLastModified(stored.modified)
                    SyncState.setAgreed(context, api.backend, folderName, name, stored.modified)
                } else {
                    SyncState.setAgreed(context, api.backend, folderName, name, lf.lastModified())
                }
                SyncState.clearDiverged(context, api.backend, folderName, name)
            }
            ok = r && ok
            } catch (e: Throwable) {
                ok = false
                SyncLog.record(context, api.backend, SyncLog.KIND_OP, folderName, name, false, "file-error",
                    SyncLog.encodeReason(SyncLog.REASON_ERROR, e.message ?: e.javaClass.simpleName))
            }
            if (name !in remote) SyncProgress.tick(api.backend, name)
        }
        return ok
    }

    /** プラグインの競合の処理（項目35。[handleConflict] のプラグイン版） */
    private fun handlePluginConflict(context: Context, api: SafApi, folderName: String, name: String, lf: File, rf: SafApi.Remote, remote: Map<String, SafApi.Remote>): Boolean {
        if (conflictPolicy(context) == SyncMeta.ConflictPolicy.BOTH &&
            keepBothPlugins(context, api, folderName, name, lf, rf, remote)
        ) {
            SyncState.setDiverged(context, api.backend, folderName, name, lf.lastModified(), rf.modified)
            SyncState.removeConflict(context, api.backend, folderName, name)
            return true
        }
        // 競合の検出自体を記録へ残す（POPUP の競合も記録画面で追える
        // ように。同じ競合で繰り返し呼ばれるため重複は抑える。F-096）
        val lastConflictLog = SyncLog.entries(context, api.backend)
            .firstOrNull { it.folder == folderName && it.name == name }
        if (lastConflictLog == null || lastConflictLog.detail != "conflict") {
            SyncLog.record(context, api.backend, SyncLog.KIND_OP, folderName, name, true, "conflict")
        }
        SyncState.addConflict(context, SyncState.Conflict(
            api.backend, folderName, name,
            lf.lastModified(), rf.modified, null, rf.size,
            SyncMeta.deviceFor(context, api.backend, folderName, name), lf.length()))
        return conflictPolicy(context) != SyncMeta.ConflictPolicy.BOTH
    }

    /**
     * プラグインの「両方残す」（項目35）：同期先の版は競合コピーの名前で
     * 端末へ受け（置き先は [SyncExtra.pluginLocalTarget] が決める）、
     * 端末の版は競合コピーの名前で同期先へ送る。正本は触らない。
     * 端末側のコピーは .json で終わらないため、プラグインの一覧には
     * 出てこない（保存だけが目的のコピーとして残る）。
     */
    private fun keepBothPlugins(context: Context, api: SafApi, folderName: String, name: String, lf: File, rf: SafApi.Remote, remote: Map<String, SafApi.Remote>): Boolean {
        val remoteDevice = SyncMeta.deviceFor(context, api.backend, folderName, name)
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
            if (!downloadInner(api, folderName, name, rf, target)) return false
        }
        val remoteBase = SyncState.conflictCopyBaseName(name, SyncMeta.deviceName(context), lf.lastModified())
        val remoteExisting = remote[remoteBase]
        if (remoteExisting != null && remoteExisting.size == lf.length()) {
            SyncLog.record(context, api.backend, SyncLog.KIND_BOTH, folderName, name, true)
            return true
        }
        val remoteCopyName = SyncState.conflictCopyName(name, SyncMeta.deviceName(context), lf.lastModified()) { candidate ->
            candidate in remote || (SyncExtra.pluginLocalTarget(context, candidate)?.exists() == true)
        }
        val tmpDir = File(context.cacheDir, "syncboth/folder").apply { mkdirs() }
        val tmp = File(tmpDir, remoteCopyName)
        val copied = runCatching {
            lf.copyTo(tmp, overwrite = true)
            tmp.setLastModified(lf.lastModified())
            true
        }.getOrDefault(false)
        if (!copied) { tmp.delete(); return false }
        val sent = api.upload(folderName, tmp)
        tmp.delete()
        if (!sent) return false
        SyncLog.record(context, api.backend, SyncLog.KIND_BOTH, folderName, name, true)
        return true
    }

    // ---- プレビュー（項目20：何も変えずに、次の同期の内訳を計算する） ----

    fun previewSync(context: Context, onDone: (List<SyncPreview.Item>?) -> Unit) {
        val app = context.applicationContext
        executor.execute {
            val out = runCatching {
                // 同期の実行中は計算しない（他の 2 つと同じ）
                if (syncing.get()) return@runCatching null
                // 有効な同期先を全部計算する（代表の 1 件だけでは、追加の同期先で
                // 起きることが見えない）。項目には同期先の場所名を付ける
                val dests = destinations(app).filter { it.enabled }
                if (dests.isEmpty()) return@runCatching null
                val items = ArrayList<SyncPreview.Item>()
                for (dest in dests) {
                    val rootDoc = rootOf(app, dest) ?: return@runCatching null
                    val api = SafApi(app, rootDoc, dest.backend)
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
                        val part = previewDir(app, api, folder, dir, filter) ?: return@runCatching null
                        items += part.map { it.copy(source = dest.label) }
                    }
                    if (syncCategory(app, SyncExtra.FOLDER_PLUGINS)) {
                        val part = previewPlugins(app, api) ?: return@runCatching null
                        items += part.map { it.copy(source = dest.label) }
                    }
                }
                items
            }.getOrNull()
            Handler(Looper.getMainLooper()).post { onDone(out) }
        }
    }

    /** 1 分類分のプレビュー（syncDir と同じ判定＝共通の [SyncPreview.judge]。変更はしない） */
    private fun previewDir(
        context: Context,
        api: SafApi,
        folderName: String,
        localDir: File,
        filter: (File) -> Boolean
    ): List<SyncPreview.Item>? {
        val remote = api.listFiles(folderName) ?: return null
        val locals = (localDir.listFiles() ?: emptyArray()).filter { it.isFile && filter(it) }
        val localByName = locals.associateBy { it.name }
        // 名前の付け替え待ちがある分類は、付け替え後の名前で判定する（実同期は
        // 付け替えを先に済ませてから判断するため。他の 2 つと同じ）
        val renames = SyncRename.pendingRemoteRenames(context, api.backend)
            .filter { it.folder == folderName }
        val toNew = renames.associate { it.oldName to it.newName }
        val toOld = renames.associate { it.newName to it.oldName }
        val out = ArrayList<SyncPreview.Item>()
        for ((rawName, rf) in remote) {
            if (!syncable(rawName)) continue
            val name = toNew[rawName] ?: rawName
            if (!SyncState.remoteNameFits(folderName, name)) continue
            if (SyncState.isExcludedFile(context, api.backend, folderName, name)) continue
            if (SyncState.isPlayingFile(context, folderName, name)) continue
            val lf = localByName[name]
            val agreed = SyncState.agreed(context, api.backend, folderName, name)
            val div = SyncState.diverged(context, api.backend, folderName, name)
            val action = SyncPreview.judge(
                hasConflict = SyncState.hasConflict(context, api.backend, folderName, name),
                localTime = lf?.lastModified(),
                remoteTime = rf.modified,
                agreed = agreed,
                diverged = div,
                policy = conflictPolicy(context),
                propagate = propagateDeletes(context),
                grace = if (lf == null) SyncGrace.gate(context, api.backend, folderName, name) else 0,
                protectedFile = SyncExtra.isProtectedFile(context, folderName, name),
                contentDiffers = { lf != null && firstSyncContentDiffers(context, api, folderName, name, lf, rf) }
            )
            if (action != null) out += SyncPreview.Item(folderName, name, action)
        }
        for ((name, lf) in localByName) {
            if (name in remote || toOld[name] in remote) continue
            if (SyncState.isExcludedFile(context, api.backend, folderName, name)) continue
            if (SyncState.isPlayingFile(context, folderName, name)) continue
            val action = SyncPreview.judgeLocalOnly(
                hasConflict = SyncState.hasConflict(context, api.backend, folderName, name),
                remoteDeletedBlocks = SyncState.remoteDeletedBlocks(context, api.backend, folderName, name, lf)
            )
            if (action != null) out += SyncPreview.Item(folderName, name, action)
        }
        return out
    }

    private fun previewPlugins(context: Context, api: SafApi): List<SyncPreview.Item>? {
        val folderName = SyncExtra.FOLDER_PLUGINS
        val remote = api.listFiles(folderName) ?: return null
        val locals = SyncExtra.pluginLocalFiles(context)
        val firstSync = !SyncFirstSetup.hasCompleted(context, api.backend)
        val out = ArrayList<SyncPreview.Item>()
        for ((name, rf) in remote) {
            if (!syncable(name)) continue
            if (SyncExtra.isExcludedPlugin(context, api.backend, name)) continue
            if (SyncState.conflictBaseName(name) != name) continue // 競合コピーは対象外（F-089）
            val lf = locals[name]
            val agreed = SyncState.agreed(context, api.backend, folderName, name)
            val div = SyncState.diverged(context, api.backend, folderName, name)
            val action = SyncPreview.judge(
                hasConflict = SyncState.hasConflict(context, api.backend, folderName, name),
                localTime = lf?.lastModified(),
                remoteTime = rf.modified,
                agreed = agreed,
                diverged = div,
                policy = conflictPolicy(context),
                propagate = propagateDeletes(context),
                grace = if (lf == null) SyncGrace.gate(context, api.backend, folderName, name) else 0,
                protectedFile = false,
                contentDiffers = { firstSync && lf != null && firstSyncContentDiffers(context, api, folderName, name, lf, rf) }
            )
            if (action != null) out += SyncPreview.Item(folderName, name, action)
        }
        for ((name, lf) in locals) {
            if (name in remote) continue
            if (SyncExtra.isExcludedPlugin(context, api.backend, name)) continue
            val action = SyncPreview.judgeLocalOnly(
                hasConflict = SyncState.hasConflict(context, api.backend, folderName, name),
                remoteDeletedBlocks = SyncState.remoteDeletedBlocks(context, api.backend, folderName, name, lf)
            )
            if (action != null) out += SyncPreview.Item(folderName, name, action)
        }
        return out
    }

    // ---- 競合の解決と、版の履歴（項目1・項目5。他の 2 つと同じ形） ----

    fun resolveConflict(context: Context, conflict: SyncState.Conflict, keepLocal: Boolean, onDone: (Boolean) -> Unit) {
        val app = context.applicationContext
        executor.execute {
            syncing.set(true)
            // 副次操作も同期の実行として、その同期先の進捗へ出す（門番が起動との重なりを止められるように）
            SyncProgress.noteQueued(conflict.backend)
            SyncLock.lock.lock()
            SyncProgress.beginRun(conflict.backend)
            val ok = try {
                runCatching { resolveConflictInternal(app, conflict, keepLocal) }.getOrDefault(false)
            } finally { SyncLock.lock.unlock() }
            SyncProgress.finish(conflict.backend)
            syncing.set(false)
            Handler(Looper.getMainLooper()).post { onDone(ok) }
        }
    }

    private fun resolveConflictInternal(context: Context, conflict: SyncState.Conflict, keepLocal: Boolean): Boolean {
        // 上書き保護（項目22）が付いたファイルは、「同期先を残す」でも
        // 上書きしない（保護は通常の同期・手動の下げ・解決の全てで同じ）
        if (!keepLocal && SyncExtra.isProtectedFile(context, conflict.folder, conflict.name)) return false
        // 競合のあった同期先そのものを開く（追加の同期先の競合は、そのフォルダで解く）
        val dest = destinationForBackend(context, conflict.backend) ?: return false
        val rootDoc = rootOf(context, dest) ?: return false
        val api = SafApi(context, rootDoc, dest.backend)
        val remote = api.listFiles(conflict.folder) ?: return false
        val rf = remote[conflict.name]
        val dir = if (conflict.folder == SyncExtra.FOLDER_PLUGINS) null else localDir(context, conflict.folder)
        val lf = when {
            conflict.folder == SyncExtra.FOLDER_PLUGINS -> SyncExtra.pluginLocalFiles(context)[conflict.name]
            dir != null -> File(dir, conflict.name).takeIf { it.isFile }
            else -> null
        }
        val target = when {
            conflict.folder == SyncExtra.FOLDER_PLUGINS -> SyncExtra.pluginLocalTarget(context, conflict.name)
            dir != null -> File(dir, conflict.name)
            else -> null
        } ?: return false
        val done = when {
            keepLocal && lf != null -> {
                val r = api.upload(conflict.folder, lf)
                if (r) {
                    val stored = api.listFiles(conflict.folder)?.get(conflict.name)
                    if (stored != null) {
                        lf.setLastModified(stored.modified)
                        SyncState.setAgreed(context, api.backend, conflict.folder, conflict.name, stored.modified)
                    } else {
                        SyncState.setAgreed(context, api.backend, conflict.folder, conflict.name, lf.lastModified())
                    }
                }
                r
            }
            !keepLocal && rf != null -> {
                val r = downloadInner(api, conflict.folder, conflict.name, rf, target)
                if (r) SyncState.setAgreed(context, api.backend, conflict.folder, conflict.name, rf.modified)
                r
            }
            lf == null && rf != null -> {
                val r = downloadInner(api, conflict.folder, conflict.name, rf, target)
                if (r) SyncState.setAgreed(context, api.backend, conflict.folder, conflict.name, rf.modified)
                r
            }
            rf == null && lf != null -> {
                val r = api.upload(conflict.folder, lf)
                if (r) SyncState.setAgreed(context, api.backend, conflict.folder, conflict.name, lf.lastModified())
                r
            }
            else -> true
        }
        // この経路は download を通らず downloadInner で直接受けるため、
        // 設定の型検証もここで行う（download と同じ歯止め）。
        // 端末側ファイルが無く同期先版を受けた分岐（keepLocal でも届く）も
        // 受けたことに変わりはないため、検証の対象に含める
        if (done && (!keepLocal || (lf == null && rf != null)) && conflict.folder == SyncState.FOLDER_SETTINGS &&
            conflict.name.startsWith("game_") && conflict.name.endsWith(".xml")
        ) {
            QrShare.sanitizeGameSettingsFile(context, target)
        }
        if (done) {
            SyncState.removeConflict(context, api.backend, conflict.folder, conflict.name)
            // 解決で正本がそろったので、分かれた合意も片付ける（F-086）
            SyncState.clearDiverged(context, api.backend, conflict.folder, conflict.name)
        }
        return done
    }

    /** 履歴の対象ファイル（設定画面の「前の版に戻す」用） */
    data class HistoryFile(val name: String, val modified: Long)

    /** 版 1 件分（[id] は控えの日時の印） */
    data class HistoryVersion(val id: String, val modified: Long, val size: Long)

    private fun parseStamp(stamp: String): Long =
        runCatching {
            java.text.SimpleDateFormat("yyyyMMdd-HHmmss", java.util.Locale.US).parse(stamp.take(15))?.time
        }.getOrNull() ?: 0L

    fun historyFiles(context: Context, folder: String, onDone: (List<HistoryFile>?) -> Unit) {
        val app = context.applicationContext
        executor.execute {
            val out = runCatching {
                val rootDoc = root(app) ?: return@runCatching null
                val api = SafApi(app, rootDoc, primaryBackend(app))
                val history = api.listHistory(folder) ?: return@runCatching null
                val current = api.listFiles(folder)
                history.keys.map { name -> HistoryFile(name, current?.get(name)?.modified ?: 0L) }.sortedBy { it.name }
            }.getOrNull()
            Handler(Looper.getMainLooper()).post { onDone(out) }
        }
    }

    fun historyVersions(context: Context, folder: String, name: String, onDone: (List<HistoryVersion>?) -> Unit) {
        val app = context.applicationContext
        executor.execute {
            val out = runCatching {
                val rootDoc = root(app) ?: return@runCatching null
                val api = SafApi(app, rootDoc, primaryBackend(app))
                val stamps = api.listHistory(folder)?.get(name) ?: return@runCatching null
                stamps.map { stamp -> HistoryVersion(stamp, parseStamp(stamp), api.historySize(folder, "$name@$stamp") ?: -1L) }
            }.getOrNull()
            Handler(Looper.getMainLooper()).post { onDone(out) }
        }
    }

    fun restoreHistory(context: Context, folder: String, name: String, versionId: String, onDone: (Boolean) -> Unit) {
        val app = context.applicationContext
        executor.execute {
            syncing.set(true)
            SyncProgress.noteQueued(primaryBackend(app))
            SyncLock.lock.lock()
            SyncProgress.beginRun(primaryBackend(app))
            val ok = try {
                runCatching { restoreHistoryInternal(app, folder, name, versionId) }.getOrDefault(false)
            } finally { SyncLock.lock.unlock() }
            SyncProgress.finish(primaryBackend(app))
            syncing.set(false)
            SyncLog.record(app, primaryBackend(app), SyncLog.KIND_OP, folder, name, ok, "restore")
            Handler(Looper.getMainLooper()).post { onDone(ok) }
        }
    }

    private fun restoreHistoryInternal(context: Context, folder: String, name: String, versionId: String): Boolean {
        val rootDoc = root(context) ?: return false
        val api = SafApi(context, rootDoc, primaryBackend(context))
        val dir = localDir(context, folder)
        if (!dir.exists()) dir.mkdirs()
        val target = File(dir, name)
        val tmp = File(dir, name + ".mgbatmp")
        val dated = "$name@$versionId"
        val size = api.historySize(folder, dated) ?: return false
        if (!api.download("history/$folder", dated, tmp)) { tmp.delete(); return false }
        if (size >= 0 && tmp.length() != size) { tmp.delete(); return false }
        var incoming = tmp
        // 展開はステート分類だけ（downloadInner と同じ）
        if (folder == SyncState.FOLDER_STATES && StateZip.isPacked(tmp)) {
            val plain = File(dir, name + ".mgbatmp2")
            if (!StateZip.unpack(tmp, plain)) { tmp.delete(); plain.delete(); return false }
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
        if (!placed) return false
        SyncState.removeConflict(context, api.backend, folder, name)
        return true
    }

    // ---- 初回の復元（項目11：フォルダ側の内容をまとめて受ける） ----

    fun restoreAll(context: Context, onProgress: ((SyncMeta.RestoreProgress) -> Unit)? = null, onDone: (SyncMeta.RestoreResult) -> Unit) {
        val app = context.applicationContext
        executor.execute {
            syncing.set(true)
            SyncProgress.noteQueued(primaryBackend(app))
            SyncLock.lock.lock()
            SyncProgress.beginRun(primaryBackend(app))
            val result = try {
                runCatching { restoreAllInternal(app, onProgress) }.getOrDefault(SyncMeta.RestoreResult(false, 0, 0))
            } finally { SyncLock.lock.unlock() }
            SyncProgress.finish(primaryBackend(app))
            syncing.set(false)
            Handler(Looper.getMainLooper()).post { onDone(result) }
        }
    }

    private fun restoreAllInternal(context: Context, onProgress: ((SyncMeta.RestoreProgress) -> Unit)?): SyncMeta.RestoreResult {
        val rootDoc = root(context) ?: run { setStatus(context, STATUS_FAILED); return SyncMeta.RestoreResult(false, 0, 0) }
        val api = SafApi(context, rootDoc, primaryBackend(context))
        data class Job(val folder: String, val dir: File, val name: String, val rf: SafApi.Remote, val remote: Map<String, SafApi.Remote>)
        val jobs = ArrayList<Job>()
        // 復元はチート分類も対象にする（同期の対象と同じにする。他の 2 つと同じ）
        for (folder in SyncState.FOLDERS + SyncExtra.FOLDER_CHEATS) {
            if (!syncCategory(context, folder)) continue
            val remote = api.listFiles(folder) ?: run { setStatus(context, STATUS_FAILED); return SyncMeta.RestoreResult(false, 0, 0) }
            val dir = localDir(context, folder)
            if (!dir.exists()) dir.mkdirs()
            for ((name, rf) in remote) {
                if (!syncable(name)) continue
                if (folder == SyncState.FOLDER_SETTINGS && !(name.startsWith("game_") && name.endsWith(".xml"))) continue
                if (SyncState.isExcludedFile(context, api.backend, folder, name)) continue
                jobs += Job(folder, dir, name, rf, remote)
            }
        }
        var done = 0
        var files = 0
        var bytes = 0L
        var ok = true
        for (job in jobs) {
            // 端末側のほうが新しいものは、復元で押しつぶさない（CloudSync と同じ）
            val existing = File(job.dir, job.name)
            if (existing.isFile && existing.lastModified() > job.rf.modified + TOLERANCE_MS) {
                done++
                onProgress?.let { cb ->
                    val p = SyncMeta.RestoreProgress(done, jobs.size)
                    Handler(Looper.getMainLooper()).post { cb(p) }
                }
                continue
            }
            val r = download(context, api, job.folder, job.name, job.rf, File(job.dir, job.name), job.remote)
            done++
            if (r) {
                files++
                bytes += File(job.dir, job.name).length()
                SyncState.setAgreed(context, api.backend, job.folder, job.name, job.rf.modified)
            } else ok = false
            onProgress?.let { cb ->
                val p = SyncMeta.RestoreProgress(done, jobs.size)
                Handler(Looper.getMainLooper()).post { cb(p) }
            }
        }
        // 復元は同期ではないので、成功しても「前回の同期」の時刻と状態は
        // 動かさない（失敗のときだけ状態へ残す。他の 2 つと同じ）
        if (!ok) setStatus(context, STATUS_FAILED)
        return SyncMeta.RestoreResult(ok, files, bytes)
    }

    // ---- 接続テスト（項目27）・同期先を見る（項目30）・端末の整理（項目31）・ゲームごとの手動の上げ下げ（項目32） ----

    /**
     * 接続テスト（項目27）：フォルダ側のルートへ小さなテストファイルを書いて、
     * 読み戻して、消す。SAF は失敗の細かい中身を返さないので、エラーは段階の
     * 説明だけになる。
     */
    fun testSyncTarget(context: Context, onDone: (SyncMeta.TestOutcome) -> Unit) {
        val app = context.applicationContext
        executor.execute {
            val outcome = runCatching {
                val rootDoc = root(app) ?: return@runCatching SyncMeta.TestOutcome(1, "no folder selected")
                val api = SafApi(app, rootDoc, primaryBackend(app))
                val name = "mgba-sync-test.txt"
                val content = ("mgba sync test " + System.currentTimeMillis()).toByteArray(Charsets.UTF_8)
                val tmp = File(app.cacheDir, name)
                val back = File(app.cacheDir, "$name.back")
                try {
                    tmp.writeBytes(content)
                    if (!api.upload("", tmp)) return@runCatching SyncMeta.TestOutcome(2, "write failed")
                    if (!api.download("", name, back)) return@runCatching SyncMeta.TestOutcome(3, "read failed")
                    if (!back.readBytes().contentEquals(content)) return@runCatching SyncMeta.TestOutcome(3, "content mismatch")
                    if (!api.delete("", name)) return@runCatching SyncMeta.TestOutcome(4, "delete failed")
                    SyncMeta.TestOutcome(0, null)
                } finally {
                    tmp.delete()
                    back.delete()
                }
            }.getOrElse { SyncMeta.TestOutcome(1, it.message ?: it.javaClass.simpleName) }
            SyncLog.record(app, primaryBackend(app), SyncLog.KIND_OP, "", "", outcome.failedStep == 0,
                "test", if (outcome.failedStep == 0) "" else SyncLog.encodeReason(SyncLog.REASON_ERROR, outcome.error ?: ""))
            Handler(Looper.getMainLooper()).post { onDone(outcome) }
        }
    }

    /** 同期先に置かれているファイル 1 件分（項目30。他の同期先と同じ形） */
    data class BrowseFile(val folder: String, val name: String, val modified: Long, val size: Long)

    /** 同期先の全分類のファイル一覧を裏で取って返す（失敗は null） */
    fun browseFiles(context: Context, onDone: (List<BrowseFile>?) -> Unit) {
        browseFiles(context, primaryBackend(context), onDone)
    }

    /**
     * 指定した同期先（バックエンド）のファイル一覧。分類は使用量と同じ
     * 5 分類（チート・プラグインを含む）。1 分類の一覧が取れなくても、
     * 取れた分類分は返す（全部失敗のときだけ null）。
     */
    fun browseFiles(context: Context, backend: String, onDone: (List<BrowseFile>?) -> Unit) {
        val app = context.applicationContext
        executor.execute {
            val out = runCatching {
                val dest = destinationForBackend(app, backend) ?: return@runCatching null
                val rootDoc = rootOf(app, dest) ?: return@runCatching null
                val api = SafApi(app, rootDoc, dest.backend)
                val all = ArrayList<BrowseFile>()
                var anyOk = false
                for (folder in SyncState.FOLDERS + listOf(SyncExtra.FOLDER_CHEATS, SyncExtra.FOLDER_PLUGINS)) {
                    val files = runCatching { api.listFiles(folder) }.getOrNull() ?: continue
                    anyOk = true
                    for ((name, rf) in files) {
                        if (!syncable(name)) continue
                        all += BrowseFile(folder, name, rf.modified, rf.size)
                    }
                }
                if (anyOk) all else null
            }.getOrNull()
            Handler(Looper.getMainLooper()).post { onDone(out) }
        }
    }

    /** 同期先のファイル 1 件を消す（項目30。サイドカーと控えも一緒に片付ける） */
    fun browseDelete(context: Context, folder: String, name: String, onDone: (Boolean) -> Unit) {
        browseDelete(context, primaryBackend(context), folder, name, onDone)
    }

    /** 指定した同期先（バックエンド）のファイル 1 件を消す */
    fun browseDelete(context: Context, backend: String, folder: String, name: String, onDone: (Boolean) -> Unit) {
        val app = context.applicationContext
        executor.execute {
            SyncProgress.noteQueued(backend)
            SyncLock.lock.lock()
            SyncProgress.beginRun(backend)
            val ok = try {
                runCatching {
                    val dest = destinationForBackend(app, backend) ?: return@runCatching false
                    val rootDoc = rootOf(app, dest) ?: return@runCatching false
                    val api = SafApi(app, rootDoc, dest.backend)
                    val r = api.delete(folder, name)
                    if (r) {
                        runCatching {
                            api.delete(folder, SyncMeta.sidecarName(name))
                            // 履歴の控えも一緒に消す（閲覧からの削除で控えだけが
                            // 残り、「前の版に戻す」から戻せてしまう食い違いを防ぐ）
                            val stamps = runCatching { api.listHistory(folder)?.get(name) }.getOrNull().orEmpty()
                            for (stamp in stamps) {
                                val dated = "$name@$stamp"
                                api.delete("history/$folder", dated)
                                runCatching { api.delete("history/$folder", SyncMeta.sidecarName(dated)) }
                            }
                        }
                        SyncState.clearAgreed(app, api.backend, folder, name)
                        SyncState.removeConflict(app, api.backend, folder, name)
                        SyncState.clearDiverged(app, api.backend, folder, name)
                        SyncMeta.clearDevice(app, api.backend, folder, name)
                        SyncState.noteRemoteDeleted(app, api.backend, folder, name, System.currentTimeMillis(), localSyncFile(app, folder, name))
                    }
                    r
                }.getOrDefault(false)
            } finally { SyncLock.lock.unlock() }
            SyncProgress.finish(backend)
            SyncLog.record(app, backend, SyncLog.KIND_OP, folder, name, ok, "browse-delete")
            Handler(Looper.getMainLooper()).post { onDone(ok) }
        }
    }

    /**
     * 端末の整理（項目31）：[device] が上げた版の控え（履歴）を消す。
     * 根拠は控えの横の帰属サイドカー（NAS と同じ）。いまの版そのものは消さない。
     * 戻り値は (消した件数, 確認できず残した件数)。全体の失敗は (-1, 0)。
     * 帰属を確認できない控えは「残した件数」に入れて、黙って全部消えた
     * ように見せない（他の 2 つと同じ）。
     */
    fun deleteDeviceHistory(context: Context, device: String, onDone: (Int, Int) -> Unit) {
        val app = context.applicationContext
        executor.execute {
            SyncProgress.noteQueued(primaryBackend(app))
            SyncLock.lock.lock()
            SyncProgress.beginRun(primaryBackend(app))
            val result = try {
                runCatching {
                    val rootDoc = root(app) ?: return@runCatching (-1 to 0)
                    val api = SafApi(app, rootDoc, primaryBackend(app))
                    var deleted = 0
                    var skipped = 0
                    for (folder in SyncState.FOLDERS) {
                        val history = api.listHistory(folder)
                        if (history == null) { skipped++; continue }
                        for ((name, stamps) in history) {
                            for (stamp in stamps) {
                                val dated = "$name@$stamp"
                                val tmp = SyncMeta.sidecarTempTarget(app, api.backend, "history/$folder", dated)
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
                    SyncMeta.clearDeviceRecords(app, api.backend, device)
                    deleted to skipped
                }.getOrDefault(-1 to 0)
            } finally { SyncLock.lock.unlock() }
            SyncProgress.finish(primaryBackend(app))
            Handler(Looper.getMainLooper()).post { onDone(result.first, result.second) }
        }
    }

    /**
     * ゲームごとの手動の上げ下げ（項目32。他の同期先と同じ規則）。
     * 戻り値は (移した件数, 失敗した件数)。全体の失敗は移した件数 -1。
     * 上げる：成功したら競合の控えと分かれた合意も片付ける（通常の同期と
     *   同じ後始末）。
     * 下げる：競合の控えがあるファイルは、分かれた合意の片側だけが動いた
     *   分（同期先だけが動いた分）だけを通常の下げで決着させ、それ以外は
     *   触らない。端末側が同期先より新しいファイルは下げない。
     *   上書き保護（項目22）のファイルも上書きしない。
     */
    fun syncGameNow(context: Context, store: RomStore, romName: String, upload: Boolean, onDone: (Int, Int) -> Unit) {
        val app = context.applicationContext
        executor.execute {
            // 通常の実行と同じく、同期先ごと＋全体の印を出す
            for (b in destinationBackends(app)) SyncProgress.noteQueued(b)
            SyncProgress.noteQueued(SyncState.BACKEND_FOLDER)
            SyncLock.lock.lock()
            SyncProgress.beginRun(SyncState.BACKEND_FOLDER)
            val result = try {
                runCatching { syncGameInternal(app, store, romName, upload) }.getOrDefault(-1 to 0)
            } finally { SyncLock.lock.unlock() }
            for (b in destinationBackends(app)) SyncProgress.finish(b)
            SyncProgress.finish(SyncState.BACKEND_FOLDER)
            // 実行の最後に、合意記録を端末へ確定させる（SyncState.flushRecords）
            SyncState.flushRecords(app)
            Handler(Looper.getMainLooper()).post { onDone(result.first, result.second) }
        }
    }

    private fun syncGameInternal(context: Context, store: RomStore, romName: String, upload: Boolean): Pair<Int, Int> {
        // いま遊んでいるゲームは触らない（手動の上げ下げでも同じ。終了後に同期される）
        if (EmulatorActivity.runningRomName == romName) return 0 to 0
        // ゲームごとに選ばれた同期先だけを回る（外された同期先には触れない）
        var count = 0
        var failed = 0
        var opened = false
        for (dest in destinations(context)) {
            if (!dest.enabled) continue
            if (SyncState.isExcludedFrom(context, dest.backend, store, romName)) continue
            val rootDoc = rootOf(context, dest) ?: continue
            opened = true
            val (n, f) = syncGameWithDest(context, SafApi(context, rootDoc, dest.backend), store, romName, upload)
            if (n < 0) failed += maxOf(f, 1) else { count += n; failed += f }
        }
        if (!opened) return -1 to 0
        return if (failed > 0 && count == 0) -1 to failed else count to failed
    }

    private fun syncGameWithDest(context: Context, api: SafApi, store: RomStore, romName: String, upload: Boolean): Pair<Int, Int> {
        val ex = SyncState.Exclusion(store.saveKey(romName), GameConfig.gamePrefsName(store, romName))
        var count = 0
        var failed = 0
        // 順番は同期本体と同じ（項目28）：セーブ → 設定 → ステート → チート
        for (folder in listOf(SyncState.FOLDER_SAVES, SyncState.FOLDER_SETTINGS, SyncState.FOLDER_STATES, SyncExtra.FOLDER_CHEATS)) {
            if (!syncCategory(context, folder)) continue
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
                    val r = uploadOne(context, api, folder, lf)
                    if (r) {
                        count++
                        // 手動の上げも通常の送信と同じく、同期先の実時刻へ
                        // 端末側を寄せてから合意を記録する（F-476）
                        val stored = api.stat(folder, lf.name)
                        if (stored != null) {
                            lf.setLastModified(stored.modified)
                            SyncState.setAgreed(context, api.backend, folder, lf.name, stored.modified)
                        } else {
                            SyncState.setAgreed(context, api.backend, folder, lf.name, lf.lastModified())
                        }
                        pushDevice(context, api, folder, lf)
                        // 後始末は通常の送信と同じ（控えと分かれた合意を残さない）
                        SyncState.removeConflict(context, api.backend, folder, lf.name)
                        SyncState.clearDiverged(context, api.backend, folder, lf.name)
                    } else failed++
                }
            } else {
                for ((name, rf) in remote) {
                    if (!syncable(name) || !SyncState.belongsToGame(folder, name, ex)) continue
                    if (SyncExtra.isProtectedFile(context, folder, name)) continue
                    val localFile = File(dir, name)
                    val div = SyncState.diverged(context, api.backend, folder, name)
                    if (SyncState.hasConflict(context, api.backend, folder, name)) {
                        // 控えがあるファイルは原則として触らない。ただし分かれた
                        // 合意があり、同期先だけが動いた分は通常の下げで決着できる
                        val remoteOnlyMoved = div != null && localFile.isFile &&
                            abs(rf.modified - div.second) > TOLERANCE_MS &&
                            abs(localFile.lastModified() - div.first) <= TOLERANCE_MS
                        if (!remoteOnlyMoved) continue
                    } else if (localFile.isFile && localFile.lastModified() > rf.modified + TOLERANCE_MS) {
                        // 端末側が新しいファイルは下げない（古い版で上書きしない）
                        continue
                    }
                    val r = download(context, api, folder, name, rf, localFile, remote, expectedLocalModified = if (localFile.isFile) localFile.lastModified() else 0L)
                    if (r) {
                        count++
                        SyncState.setAgreed(context, api.backend, folder, name, rf.modified)
                        if (div != null) {
                            SyncState.removeConflict(context, api.backend, folder, name)
                            SyncState.clearDiverged(context, api.backend, folder, name)
                        }
                    } else failed++
                }
            }
        }
        return if (failed > 0 && count == 0) -1 to failed else count to failed
    }

    // ---- 行き場のないセーブ・ステート（項目39） ----

    /** 行き場のないファイル 1 件分 */
    data class OrphanFile(val folder: String, val name: String, val modified: Long, val size: Long)

    /**
     * 行き場のないセーブ・ステートの一覧（項目39）：フォルダ側のセーブと
     * ステートのうち、この端末にある どのゲームのものでもないもの。
     * 一覧は読むだけで、フォルダ側にも端末側にも何も作らない・変えない。
     * 失敗は null。
     * なお容量の事前確認（項目38）は、SAF には同期先の空き容量を取る
     * 口が無いため、この同期先では行わない（クラウドと NAS だけ）。
     */
    fun orphans(context: Context, onDone: (List<OrphanFile>?) -> Unit) {
        val app = context.applicationContext
        executor.execute {
            val out = runCatching {
                val rootDoc = root(app) ?: return@runCatching null
                val api = SafApi(app, rootDoc, primaryBackend(app))
                val store = RomStore(app)
                val keys = store.listRoms().map { store.saveKey(it.name) }
                val found = ArrayList<OrphanFile>()
                for (folder in listOf(SyncState.FOLDER_SAVES, SyncState.FOLDER_STATES)) {
                    val remote = api.listFiles(folder) ?: return@runCatching null
                    for ((name, rf) in remote) {
                        if (!syncable(name)) continue
                        if (SyncState.isOrphan(folder, name, keys)) found += OrphanFile(folder, name, rf.modified, rf.size)
                    }
                }
                found.sortedWith(compareBy({ it.folder }, { it.name }))
            }.getOrNull()
            Handler(Looper.getMainLooper()).post { onDone(out) }
        }
    }

    /** 行き場のないファイルをフォルダ側から消す（項目39。確認は画面側が取る） */
    fun deleteOrphan(context: Context, folder: String, name: String, onDone: (Boolean) -> Unit) {
        val app = context.applicationContext
        executor.execute {
            SyncProgress.noteQueued(primaryBackend(app))
            SyncLock.lock.lock()
            SyncProgress.beginRun(primaryBackend(app))
            val ok = try {
                runCatching {
                    val rootDoc = root(app) ?: return@runCatching false
                    val api = SafApi(app, rootDoc, primaryBackend(app))
                    val r = api.delete(folder, name)
                    if (r) {
                        runCatching { api.delete(folder, SyncMeta.sidecarName(name)) }
                        SyncState.clearAgreed(app, api.backend, folder, name)
                        SyncState.clearDiverged(app, api.backend, folder, name)
                        SyncState.removeConflict(app, api.backend, folder, name)
                        SyncMeta.clearDevice(app, api.backend, folder, name)
                        SyncState.noteRemoteDeleted(app, api.backend, folder, name, System.currentTimeMillis(), localSyncFile(app, folder, name))
                    }
                    r
                }.getOrDefault(false)
            } finally { SyncLock.lock.unlock() }
            SyncProgress.finish(primaryBackend(app))
            SyncLog.record(app, primaryBackend(app), SyncLog.KIND_OP, folder, name, ok, "orphan-delete")
            Handler(Looper.getMainLooper()).post { onDone(ok) }
        }
    }

    // ---- フォルダ側の読み書き（SAF。1 回の同期の中で使う） ----

    private class SafApi(private val context: Context, private val rootDoc: DocumentFile, val backend: String) {
        data class Remote(val modified: Long, val size: Long)

        private val resolver get() = context.contentResolver

        /** 同名フォルダの重複を知らせ済みのパス（この Api の間だけ） */
        private val dupDirNoted = HashSet<String>()

        /** [path]（"/" 区切り）のフォルダを辿る。無ければ null */
        private fun findDir(path: String): DocumentFile? {
            var cur: DocumentFile = rootDoc
            for (part in path.split('/')) {
                if (part.isEmpty()) continue
                // 同名フォルダが複数ある場合は、提供者の返却順で先頭のものが
                // 使われ、もう一方は見えなくなる（F-270）。検出して記録へ残す
                val matches = runCatching {
                    cur.listFiles().filter { it.name == part && it.isDirectory }
                }.getOrDefault(emptyList())
                if (matches.size > 1 && dupDirNoted.add(path)) {
                    SyncLog.record(context, backend, SyncLog.KIND_OP, "", part, false, "dupfolder:${matches.size}")
                }
                cur = matches.firstOrNull() ?: cur.findFile(part)?.takeIf { it.isDirectory } ?: return null
            }
            return cur
        }

        /** [path] のフォルダを用意する（無ければ作る） */
        fun ensureDir(path: String): Boolean = runCatching {
            var cur: DocumentFile = rootDoc
            for (part in path.split('/')) {
                if (part.isEmpty()) continue
                val existing = cur.findFile(part)
                if (existing != null) {
                    // 作ろうとする名前のファイルが既にある場合は失敗にする
                    // （別名フォルダを作ってそちらへ書くと、同期先が分裂する）
                    if (!existing.isDirectory) return false
                    cur = existing
                } else {
                    cur = cur.createDirectory(part) ?: return false
                }
            }
            true
        }.getOrDefault(false)

        /** フォルダの中のファイル一覧（名前 → 情報）。フォルダは含めない */
        fun listFiles(sub: String): Map<String, Remote>? {
            val dir = findDir(sub) ?: return emptyMap()
            val out = LinkedHashMap<String, Remote>()
            for (child in dir.listFiles()) {
                if (!child.isFile) continue
                val name = child.name ?: continue
                out[name] = Remote(
                    runCatching { child.lastModified() }.getOrDefault(0L),
                    runCatching { child.length() }.getOrDefault(-1L)
                )
            }
            return out
        }

        /** 1 ファイルだけの情報（F-464：一覧し直さずに同期先の実時刻を取る用） */
        fun stat(sub: String, name: String): Remote? = runCatching {
            val dir = findDir(sub) ?: return null
            val f = dir.findFile(name)?.takeIf { it.isFile } ?: return null
            Remote(
                runCatching { f.lastModified() }.getOrDefault(0L),
                runCatching { f.length() }.getOrDefault(-1L)
            )
        }.getOrNull()

        /**
         * 同期先の時計の探り（F-472）：ルートへ小さなファイルを作り、提供者が
         * 付けた更新時刻を読んで消す（NAS の serverTimeProbe と同じ）。取れなければ null
         */
        fun clockProbe(): Long? = runCatching {
            val name = ".mgba-clock-probe"
            runCatching { rootDoc.findFile(name)?.delete() }
            val f = rootDoc.createFile("application/octet-stream", name) ?: return null
            val os = resolver.openOutputStream(f.uri, "wt")
            if (os == null) {
                runCatching { f.delete() }
                return null
            }
            os.use { it.write(1) }
            val t = runCatching { f.lastModified() }.getOrDefault(0L)
            runCatching { f.delete() }
            t.takeIf { it > 0L }
        }.getOrNull()

        /** フォルダ側から受ける（少しずつ流す） */
        fun download(sub: String, name: String, out: File): Boolean = runCatching {
            val dir = findDir(sub) ?: return false
            val src = dir.findFile(name)?.takeIf { it.isFile } ?: return false
            val input = resolver.openInputStream(src.uri) ?: return false
            input.use { i ->
                out.outputStream().use { o ->
                    val buf = ByteArray(256 * 1024)
                    while (true) {
                        val n = i.read(buf)
                        if (n < 0) break
                        o.write(buf, 0, n)
                    }
                }
            }
            true
        }.getOrDefault(false)

        /**
         * フォルダ側へ送る。上書きになる版は先に履歴へ控えを残す（項目5）。
         * 書き込みは SaveSync と同じ作法：一時名で書いて長さを照合し、そろって
         * から名前を戻す。戻せない提供者では直接書く（そのときは書き戻した
         * 予備＝一時ファイルを残す）。
         */
        fun upload(sub: String, file: File): Boolean = runCatching {
            if (!ensureDir(sub)) return false
            val dir = findDir(sub) ?: return false
            val existing = dir.findFile(file.name)?.takeIf { it.isFile }
            if (existing != null && !SyncMeta.isSidecar(file.name)) saveHistoryCopy(sub, file.name, existing)
            val tmpName = file.name + ".mgbatmp"
            dir.findFile(tmpName)?.delete()
            val tmp = dir.createFile("application/octet-stream", tmpName) ?: return false
            val wrote = writeTo(tmp, file)
            val stored = if (wrote) runCatching { tmp.length() }.getOrDefault(-1L) else -1L
            // 長さが取れない場合も照合を通った扱いにしない（F-469：取れない＝
            // 確かめられていない、として失敗に倒す。次回の同期で送り直す）
            if (!wrote || stored != file.length()) {
                tmp.delete()
                return false
            }
            existing?.delete()
            if (tmp.renameTo(file.name)) return true
            // 名前を戻せなかった：受け先を作り直して直接書く（こちらも同じ照合）
            val recreated = dir.findFile(file.name) ?: dir.createFile("application/octet-stream", file.name)
            val direct = recreated != null && writeTo(recreated, file) &&
                runCatching { recreated.length() }.getOrDefault(-1L) == file.length()
            if (direct) {
                tmp.delete()
            } else {
                // 照合できない直接書きは、欠けたまま残さず消す
                runCatching { recreated?.delete() }
            }
            direct
        }.getOrDefault(false)

        private fun writeTo(doc: DocumentFile, file: File): Boolean = runCatching {
            val os = resolver.openOutputStream(doc.uri, "wt") ?: return false
            os.use { o -> file.inputStream().use { it.copyTo(o) } }
            true
        }.getOrDefault(false)

        /** フォルダ側のファイルを消す（削除の伝播用） */
        fun delete(sub: String, name: String): Boolean = runCatching {
            val dir = findDir(sub) ?: return false
            val f = dir.findFile(name)?.takeIf { it.isFile } ?: return false
            f.delete()
        }.getOrDefault(false)

        /** フォルダ側のファイルの名前だけを付け替える（項目43。戻せない提供者では false） */
        fun rename(sub: String, oldName: String, newName: String): Boolean = runCatching {
            val dir = findDir(sub) ?: return false
            val f = dir.findFile(oldName)?.takeIf { it.isFile } ?: return false
            f.renameTo(newName)
        }.getOrDefault(false)

        // ---- 版の履歴（項目5：NAS と同じく、日時付きの控えを history/<分類> に置く） ----

        private fun historyStamp(): String =
            java.text.SimpleDateFormat("yyyyMMdd-HHmmss", java.util.Locale.US).format(java.util.Date())

        /**
         * [src] の中身を「元の名前@日時」の控えとして履歴へ写す。失敗は呼び出し側へ伝えない。
         * 上書きされる版を上げた端末が控えに残っていれば、その控えの横に
         * サイドカーで帰属を残す（項目31。NAS と同じ）
         */
        fun saveHistoryCopy(sub: String, name: String, src: DocumentFile) {
            runCatching {
                if (!ensureDir("history/$sub")) return
                val dir = findDir("history/$sub") ?: return
                val base = name + "@" + historyStamp()
                var dated = base
                var n = 2
                while (dir.findFile(dated) != null) {
                    dated = base + "-" + n
                    n++
                }
                val dst = dir.createFile("application/octet-stream", dated) ?: return
                val input = resolver.openInputStream(src.uri) ?: return
                val os = resolver.openOutputStream(dst.uri, "wt") ?: return
                input.use { i -> os.use { o -> i.copyTo(o) } }
                val device = SyncMeta.deviceFor(context, backend, sub, name)
                if (device != null) {
                    runCatching {
                        val sc = dir.createFile("application/json", SyncMeta.sidecarName(dated)) ?: return@runCatching
                        val sos = resolver.openOutputStream(sc.uri, "wt") ?: return@runCatching
                        val modified = runCatching { src.lastModified() }.getOrDefault(0L)
                        sos.use { it.write(SyncMeta.sidecarBytes(device, modified)) }
                    }
                }
                pruneHistory(sub, name)
            }
        }

        private fun pruneHistory(sub: String, name: String) {
            runCatching {
                val all = listHistory(sub)?.get(name) ?: return
                val dir = findDir("history/$sub") ?: return
                for (stamp in all.drop(historyKeep(context))) {
                    runCatching { dir.findFile("$name@$stamp")?.delete() }
                    runCatching { dir.findFile(SyncMeta.sidecarName("$name@$stamp"))?.delete() }
                }
            }
        }

        /** 履歴の一覧：元のファイル名 → 日時の控え（新しい順）。履歴置き場が無ければ空 */
        fun listHistory(sub: String): Map<String, List<String>>? {
            val dir = findDir("history/$sub") ?: return emptyMap()
            val out = LinkedHashMap<String, MutableList<String>>()
            for (child in dir.listFiles()) {
                if (!child.isFile) continue
                val fn = child.name ?: continue
                if (SyncMeta.isSidecar(fn)) continue // 帰属のサイドカー（項目31）は版として数えない
                val at = fn.lastIndexOf('@')
                if (at <= 0) continue
                out.getOrPut(fn.substring(0, at)) { ArrayList() } += fn.substring(at + 1)
            }
            return out.mapValues { it.value.sortedDescending() }
        }

        /** 控え 1 件の大きさ（戻す前の照合用）。無ければ null */
        fun historySize(sub: String, datedName: String): Long? = runCatching {
            val dir = findDir("history/$sub") ?: return null
            val f = dir.findFile(datedName)?.takeIf { it.isFile } ?: return null
            runCatching { f.length() }.getOrDefault(-1L)
        }.getOrNull()
    }
}
