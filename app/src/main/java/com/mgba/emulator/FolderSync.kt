package com.mgba.emulator

import android.content.Context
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

    private fun prefs(context: Context) = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    // ---- フォルダの選択 ----

    fun treeUri(context: Context): Uri? =
        prefs(context).getString(KEY_TREE, null)?.takeIf { it.isNotEmpty() }?.let { Uri.parse(it) }

    fun setTree(context: Context, uri: Uri?) {
        prefs(context).edit().apply {
            if (uri == null) remove(KEY_TREE) else putString(KEY_TREE, uri.toString())
        }.apply()
        if (uri != null) Folders.keep(context, uri, write = true)
    }

    /** 表示用のフォルダ名（場所の説明） */
    fun treeLabel(context: Context): String? = treeUri(context)?.let { Folders.label(it) }

    private fun root(context: Context): DocumentFile? {
        val uri = treeUri(context) ?: return null
        val doc = Folders.docFile(context, uri) ?: return null
        if (!doc.exists()) return null
        // 開発版は、選んだフォルダの下に階層名のフォルダを差し込んで通常版と
        // 分ける（項目48）。通常版は選んだフォルダそのまま（従来どおり）
        val segment = SyncSpace.segment(context)
        if (segment.isEmpty()) return doc
        return doc.findFile(segment)?.takeIf { it.isDirectory } ?: doc.createDirectory(segment)
    }

    /** 同期できる設定になっているか（フォルダが選ばれ、開ける） */
    fun isConfigured(context: Context): Boolean = root(context) != null

    // ---- 設定と状態（他の 2 つと同じキー分け） ----

    fun auto(context: Context): Boolean = prefs(context).getBoolean(KEY_AUTO, true)

    fun setAuto(context: Context, value: Boolean) = prefs(context).edit().putBoolean(KEY_AUTO, value).apply()

    fun timing(context: Context): SyncMeta.Timing =
        SyncMeta.Timing.fromPref(prefs(context).getString(KEY_TIMING, null))

    fun setTiming(context: Context, value: SyncMeta.Timing) =
        prefs(context).edit().putString(KEY_TIMING, value.prefValue).apply()

    fun wifiOnly(context: Context): Boolean = prefs(context).getBoolean(KEY_WIFI_ONLY, false)

    fun setWifiOnly(context: Context, value: Boolean) = prefs(context).edit().putBoolean(KEY_WIFI_ONLY, value).apply()

    fun propagateDeletes(context: Context): Boolean = prefs(context).getBoolean(KEY_DELETE_PROPAGATE, false)

    fun setPropagateDeletes(context: Context, value: Boolean) = prefs(context).edit().putBoolean(KEY_DELETE_PROPAGATE, value).apply()

    // ---- 消したゲームの猶予（項目45。規則は SyncGrace） ----

    private const val KEY_GRACE_DAYS = "graceDays"

    /** 消したゲームのデータをフォルダ側に残す日数（-1＝ずっと残す。既定） */
    fun graceDays(context: Context): Int = prefs(context).getInt(KEY_GRACE_DAYS, SyncGrace.FOREVER)

    fun setGraceDays(context: Context, value: Int) = prefs(context).edit().putInt(KEY_GRACE_DAYS, value).apply()

    /** この端末だけ同期を止める（項目21）。サインアウトも設定の消去もしない */
    fun paused(context: Context): Boolean = prefs(context).getBoolean(KEY_PAUSED, false)

    fun setPaused(context: Context, value: Boolean) = prefs(context).edit().putBoolean(KEY_PAUSED, value).apply()

    // ---- 競合の扱い（項目35）と端末の状態での見送り（項目36） ----

    private const val KEY_CONFLICT_POLICY = "conflictPolicy"
    private const val KEY_BATTERY_GUARD = "batteryGuard"
    private const val KEY_BATTERY_THRESHOLD = "batteryThreshold"
    private const val KEY_CHARGING_ONLY = "chargingOnly"

    /** 競合の扱い（項目35。既定はポップアップで選ぶ） */
    fun conflictPolicy(context: Context): SyncMeta.ConflictPolicy =
        SyncMeta.ConflictPolicy.fromPref(prefs(context).getString(KEY_CONFLICT_POLICY, null))

    fun setConflictPolicy(context: Context, value: SyncMeta.ConflictPolicy) =
        prefs(context).edit().putString(KEY_CONFLICT_POLICY, value.prefValue).apply()

    /** バッテリーが少ないときは自動同期しないか（項目36。既定は切） */
    fun batteryGuard(context: Context): Boolean = prefs(context).getBoolean(KEY_BATTERY_GUARD, false)

    fun setBatteryGuard(context: Context, value: Boolean) = prefs(context).edit().putBoolean(KEY_BATTERY_GUARD, value).apply()

    /** バッテリーの境（百分率。項目36。既定は 20） */
    fun batteryThreshold(context: Context): Int = prefs(context).getInt(KEY_BATTERY_THRESHOLD, 20)

    fun setBatteryThreshold(context: Context, value: Int) = prefs(context).edit().putInt(KEY_BATTERY_THRESHOLD, value).apply()

    /** 充電中だけ自動同期するか（項目36。既定は切） */
    fun chargingOnly(context: Context): Boolean = prefs(context).getBoolean(KEY_CHARGING_ONLY, false)

    fun setChargingOnly(context: Context, value: Boolean) = prefs(context).edit().putBoolean(KEY_CHARGING_ONLY, value).apply()

    // ---- 同期する分類（項目4＋項目26：6 分類） ----

    private fun categoryKey(folder: String): String = when (folder) {
        SyncState.FOLDER_SAVES -> "catSaves"
        SyncState.FOLDER_STATES -> "catStates"
        SyncState.FOLDER_SETTINGS -> "catSettings"
        SyncExtra.FOLDER_CHEATS -> "catCheats"
        SyncExtra.FOLDER_PLUGINS -> "catPlugins"
        SyncExtra.FOLDER_SHOTS -> "catShots"
        else -> "catSettings"
    }

    fun syncCategory(context: Context, folder: String): Boolean =
        prefs(context).getBoolean(categoryKey(folder), true)

    fun setSyncCategory(context: Context, folder: String, value: Boolean) =
        prefs(context).edit().putBoolean(categoryKey(folder), value).apply()

    // ---- 版の保持数（項目33） ----

    private const val KEY_HISTORY_KEEP = "historyKeep"

    /** フォルダ側に残す版（控え）の数（項目33。既定は従来の固定値と同じ 10） */
    fun historyKeep(context: Context): Int =
        prefs(context).getInt(KEY_HISTORY_KEEP, 10).coerceAtLeast(1)

    fun setHistoryKeep(context: Context, value: Int) =
        prefs(context).edit().putInt(KEY_HISTORY_KEEP, value.coerceAtLeast(1)).apply()

    fun lastSync(context: Context): Long = prefs(context).getLong(KEY_LAST_SYNC, 0L)

    fun status(context: Context): Int = prefs(context).getInt(KEY_STATUS, STATUS_NONE)

    private fun setStatus(context: Context, value: Int) = prefs(context).edit().putInt(KEY_STATUS, value).apply()

    // ---- 同期の入り口 ----

    /** 自動同期（場面の指定なし＝タイミングの制限を受けない） */
    fun requestSync(context: Context) = requestSync(context, null)

    /**
     * 自動同期。設定済みで、自動が入っていて、一時停止（項目21）でなく、
     * タイミング（項目9）と Wi-Fi のみ（項目10）の条件に合うときだけ。
     */
    fun requestSync(context: Context, source: SyncMeta.Source?) {
        val app = context.applicationContext
        if (!isConfigured(app) || !auto(app) || paused(app)) return
        if (source != null && !timing(app).allows(source)) return
        if (wifiOnly(app) && !SyncMeta.onWifiOrEthernet(app)) return
        // 端末の状態での見送り（項目36）。手動同期は対象外
        if (batteryGuard(app) && SyncMeta.batteryLow(app, batteryThreshold(app))) return
        if (chargingOnly(app) && !SyncMeta.isCharging(app)) return
        enqueue(app, null)
    }

    /**
     * 手動の「いますぐ同期」。一時停止中でも、利用者が明示的に押した操作なので
     * そのまま実行する（項目21の選択：手動は止めない）。
     */
    fun syncNow(context: Context, onDone: ((Boolean) -> Unit)? = null) {
        enqueue(context.applicationContext, onDone)
    }

    private fun enqueue(app: Context, onDone: ((Boolean) -> Unit)?) {
        if (syncing.get() && onDone == null) return // 自動の重なりは捨てる（手動は列に入れる）
        executor.execute {
            syncing.set(true)
            SyncLock.lock.lock()
            val ok = try { runSyncWithRetry(app) } finally { SyncLock.lock.unlock() }
            syncing.set(false)
            SyncProgress.finish(SyncState.BACKEND_FOLDER)
            onDone?.let { cb -> Handler(Looper.getMainLooper()).post { cb(ok) } }
        }
    }

    /** 同期の実行（項目16：失敗したら間を置いて最大 3 回まで試し直し、結果を記録へ残す） */
    private fun runSyncWithRetry(app: Context): Boolean {
        var attempts = 0
        while (true) {
            attempts++
            var thrown: Throwable? = null
            val ok = runCatching { doSync(app) }.onFailure { thrown = it }.getOrDefault(false)
            val detail = if (attempts > 1) "attempts:$attempts" else ""
            if (ok) {
                SyncLog.record(app, SyncState.BACKEND_FOLDER, SyncLog.KIND_RUN, "", "", true, detail)
                return true
            }
            // 失敗の理由も記録へ残す（CloudSync と同じ：例外の文／doSync の符号／一部の失敗）
            val reason = thrown?.let {
                SyncLog.encodeReason(SyncLog.REASON_ERROR, it.message ?: it.javaClass.simpleName)
            } ?: lastRunReason.ifEmpty { SyncLog.REASON_PARTIAL }
            if (!isConfigured(app) || attempts >= 3) {
                SyncLog.record(app, SyncState.BACKEND_FOLDER, SyncLog.KIND_RUN, "", "", false, detail, reason)
                return false
            }
            try {
                Thread.sleep(if (attempts <= 1) 10_000L else 30_000L)
            } catch (e: InterruptedException) {
                Thread.currentThread().interrupt()
                SyncLog.record(app, SyncState.BACKEND_FOLDER, SyncLog.KIND_RUN, "", "", false, detail, reason)
                return false
            }
        }
    }

    // ---- 同期本体（裏の糸でだけ呼ぶ） ----

    private fun doSync(context: Context): Boolean {
        lastRunReason = ""
        val rootDoc = root(context) ?: run {
            lastRunReason = SyncLog.REASON_NOT_CONFIGURED
            setStatus(context, STATUS_FAILED)
            return false
        }
        val api = SafApi(context, rootDoc)
        // 名前の付け替え（項目43）：ROM の名前変更を見分けて端末側を付け替え、
        // 積まれていた同期先の付け替えを分類の同期より先に済ませる
        runCatching { SyncRename.followRenames(context) }
        runCatching { applyRemoteRenames(context, api) }
        var ok = true
        // 転送の順番（項目28）：セーブ → ゲームごとの設定 → ステートの順（他と同じ）
        if (syncCategory(context, SyncState.FOLDER_SAVES)) {
            ok = syncDir(context, api, SyncState.FOLDER_SAVES, File(context.filesDir, "saves")) && ok
        }
        if (syncCategory(context, SyncState.FOLDER_SETTINGS)) {
            val prefsDir = File(context.applicationInfo.dataDir, "shared_prefs")
            ok = syncDir(context, api, SyncState.FOLDER_SETTINGS, prefsDir) {
                it.name.startsWith("game_") && it.name.endsWith(".xml")
            } && ok
        }
        if (syncCategory(context, SyncState.FOLDER_STATES)) {
            ok = syncDir(context, api, SyncState.FOLDER_STATES, File(context.filesDir, "states")) && ok
        }
        if (syncCategory(context, SyncExtra.FOLDER_CHEATS)) {
            ok = syncDir(context, api, SyncExtra.FOLDER_CHEATS, File(context.filesDir, "cheats")) && ok
        }
        if (syncCategory(context, SyncExtra.FOLDER_PLUGINS)) {
            ok = syncPlugins(context, api) && ok
        }
        if (syncCategory(context, SyncExtra.FOLDER_SHOTS)) {
            ok = syncShots(context, api) && ok
        }
        if (ok) {
            prefs(context).edit().putLong(KEY_LAST_SYNC, System.currentTimeMillis()).putInt(KEY_STATUS, STATUS_OK).apply()
        } else setStatus(context, STATUS_FAILED)
        return ok
    }

    /**
     * 同期先の名前の付け替え（項目43）：待ち行列の分を、分類の同期より先に済ませる。
     * 新しい名前のファイルが既にあるときは上書きせず、記録へ残して待ち行列から落とす。
     * 名前を戻せない提供者では付け替えに失敗し、待ち行列に残って次回に回る。
     */
    private fun applyRemoteRenames(context: Context, api: SafApi) {
        val pending = SyncRename.pendingRemoteRenames(context, SyncState.BACKEND_FOLDER)
        if (pending.isEmpty()) return
        for ((folder, items) in pending.groupBy { it.folder }) {
            if (!api.ensureDir(folder)) continue
            val remote = api.listFiles(folder) ?: continue
            for (item in items) {
                when {
                    item.newName in remote -> {
                        SyncLog.record(context, SyncState.BACKEND_FOLDER, SyncLog.KIND_RENAME,
                            folder, item.oldName, false, "nameconflict")
                        SyncRename.removeRemoteRename(context, SyncState.BACKEND_FOLDER, item)
                    }
                    item.oldName in remote -> {
                        if (api.rename(folder, item.oldName, item.newName)) {
                            runCatching {
                                api.rename(folder, SyncMeta.sidecarName(item.oldName), SyncMeta.sidecarName(item.newName))
                            }
                            SyncRename.onRemoteRenamed(context, SyncState.BACKEND_FOLDER, item)
                            SyncLog.record(context, SyncState.BACKEND_FOLDER, SyncLog.KIND_RENAME,
                                folder, item.newName, true)
                        }
                    }
                    else -> SyncRename.onRemoteRenamed(context, SyncState.BACKEND_FOLDER, item)
                }
            }
        }
    }

    /** 同期から外す名前（予備や一時ファイルと、端末名のサイドカー） */
    private fun syncable(name: String) = !name.endsWith(".beforesync") && !name.endsWith(".mgbatmp") && !SyncMeta.isSidecar(name)

    private fun syncDir(
        context: Context,
        api: SafApi,
        folderName: String,
        localDir: File,
        filter: (File) -> Boolean = { syncable(it.name) }
    ): Boolean {
        if (!localDir.exists()) localDir.mkdirs()
        if (!api.ensureDir(folderName)) return false
        val remote = api.listFiles(folderName) ?: return false
        val locals = (localDir.listFiles() ?: emptyArray()).filter { it.isFile && filter(it) }
        val localByName = locals.associateBy { it.name }
        SyncProgress.begin(SyncState.BACKEND_FOLDER, folderName, remote.size + localByName.keys.count { it !in remote })
        var ok = true
        for ((name, rf) in remote) {
            if (!syncable(name)) continue
            if (SyncState.isExcludedFile(context, folderName, name)) continue
            val lf = localByName[name]
            val agreed = SyncState.agreed(context, SyncState.BACKEND_FOLDER, folderName, name)
            val div = SyncState.diverged(context, SyncState.BACKEND_FOLDER, folderName, name)
            when {
                lf == null -> {
                    // 消したゲームの猶予（項目45）：猶予の間は触らず、過ぎていたら消す
                    val grace = SyncGrace.gate(context, SyncState.BACKEND_FOLDER, folderName, name)
                    if (grace == SyncGrace.HOLD) continue
                    if (grace == SyncGrace.EXPIRED) {
                        val r = api.delete(folderName, name)
                        if (r) {
                            runCatching { api.delete(folderName, SyncMeta.sidecarName(name)) }
                            SyncState.clearAgreed(context, SyncState.BACKEND_FOLDER, folderName, name)
                            SyncState.clearDiverged(context, SyncState.BACKEND_FOLDER, folderName, name)
                            SyncMeta.clearDevice(context, SyncState.BACKEND_FOLDER, folderName, name)
                        }
                        ok = r && ok
                        continue
                    }
                    if (SyncState.hasConflict(context, SyncState.BACKEND_FOLDER, folderName, name)) continue
                    // 削除の伝播（項目12）：合意時刻の版がそのまま残っている場合だけ、
                    // この端末で消したとみなしてフォルダ側も消す
                    if (propagateDeletes(context) && agreed != null && abs(rf.modified - agreed) <= TOLERANCE_MS) {
                        val r = api.delete(folderName, name)
                        if (r) {
                            runCatching { api.delete(folderName, SyncMeta.sidecarName(name)) }
                            SyncState.clearAgreed(context, SyncState.BACKEND_FOLDER, folderName, name)
                            SyncState.clearDiverged(context, SyncState.BACKEND_FOLDER, folderName, name)
                            SyncMeta.clearDevice(context, SyncState.BACKEND_FOLDER, folderName, name)
                        }
                        ok = r && ok
                        continue
                    }
                    val r = download(context, api, folderName, name, rf, File(localDir, name), remote)
                    if (r) {
                        SyncState.setAgreed(context, SyncState.BACKEND_FOLDER, folderName, name, rf.modified)
                        SyncState.clearDiverged(context, SyncState.BACKEND_FOLDER, folderName, name)
                    }
                    ok = r && ok
                }
                // 「両方残す」で分かれたまま合意した組み合わせ（項目35）：両側とも
                // その時刻から動いていなければ、違う版のままでも同期済みとして扱う
                div != null && SyncState.divergedUnchanged(lf.lastModified(), rf.modified, div) -> {
                    SyncState.removeConflict(context, SyncState.BACKEND_FOLDER, folderName, name)
                }
                // 分かれた合意から端末だけが動いた：通常の送信
                div != null && abs(lf.lastModified() - div.first) > TOLERANCE_MS && abs(rf.modified - div.second) <= TOLERANCE_MS -> {
                    val r = uploadAligned(context, api, folderName, name, lf)
                    ok = r && ok
                }
                // 分かれた合意から同期先だけが動いた：通常の受信
                div != null && abs(rf.modified - div.second) > TOLERANCE_MS && abs(lf.lastModified() - div.first) <= TOLERANCE_MS -> {
                    // 上書き保護（項目22）：保護されたゲームのセーブは受けない
                    if (SyncExtra.isProtectedFile(context, folderName, name)) {
                        SyncLog.record(context, SyncState.BACKEND_FOLDER, SyncLog.KIND_PROTECT, folderName, name, true)
                    } else {
                        val r = download(context, api, folderName, name, rf, lf, remote)
                        if (r) {
                            SyncState.setAgreed(context, SyncState.BACKEND_FOLDER, folderName, name, rf.modified)
                            SyncState.removeConflict(context, SyncState.BACKEND_FOLDER, folderName, name)
                            SyncState.clearDiverged(context, SyncState.BACKEND_FOLDER, folderName, name)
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
                        SyncLog.record(context, SyncState.BACKEND_FOLDER, SyncLog.KIND_PROTECT, folderName, name, true)
                        continue
                    }
                    val r = download(context, api, folderName, name, rf, lf, remote)
                    if (r) {
                        SyncState.setAgreed(context, SyncState.BACKEND_FOLDER, folderName, name, rf.modified)
                        SyncState.removeConflict(context, SyncState.BACKEND_FOLDER, folderName, name)
                        SyncState.clearDiverged(context, SyncState.BACKEND_FOLDER, folderName, name)
                    }
                    ok = r && ok
                }
                lf.lastModified() > rf.modified + TOLERANCE_MS -> {
                    val r = uploadAligned(context, api, folderName, name, lf)
                    ok = r && ok
                }
                else -> {
                    if (agreed == null) SyncState.setAgreed(context, SyncState.BACKEND_FOLDER, folderName, name, lf.lastModified())
                    fetchDevice(context, api, folderName, name, remote)
                    SyncState.removeConflict(context, SyncState.BACKEND_FOLDER, folderName, name)
                    SyncState.clearDiverged(context, SyncState.BACKEND_FOLDER, folderName, name)
                }
            }
        }
        for ((name, lf) in localByName) {
            if (name in remote) continue
            if (SyncState.isExcludedFile(context, folderName, name)) continue
            if (SyncState.hasConflict(context, SyncState.BACKEND_FOLDER, folderName, name)) continue
            val r = uploadAligned(context, api, folderName, name, lf)
            ok = r && ok
        }
        return ok
    }

    /**
     * 送信して、向こうに書かれた更新時刻へ端末側を寄せて合意を記録する
     * （フォルダ側は更新時刻を書き込めないための合わせ方）。通常の送信が
     * 済めば、正本はそろったので分かれた合意（項目35）も消す。
     */
    private fun uploadAligned(context: Context, api: SafApi, folderName: String, name: String, lf: File): Boolean {
        val r = uploadOne(context, api, folderName, lf)
        if (r) {
            val stored = api.listFiles(folderName)?.get(name)
            if (stored != null) {
                lf.setLastModified(stored.modified)
                SyncState.setAgreed(context, SyncState.BACKEND_FOLDER, folderName, name, stored.modified)
            } else {
                SyncState.setAgreed(context, SyncState.BACKEND_FOLDER, folderName, name, lf.lastModified())
            }
            pushDevice(context, api, folderName, lf)
            SyncState.removeConflict(context, SyncState.BACKEND_FOLDER, folderName, name)
            SyncState.clearDiverged(context, SyncState.BACKEND_FOLDER, folderName, name)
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
            SyncState.setDiverged(context, SyncState.BACKEND_FOLDER, folderName, name, lf.lastModified(), rf.modified)
            SyncState.removeConflict(context, SyncState.BACKEND_FOLDER, folderName, name)
            return true
        }
        // POPUP のときと、両方残すのに失敗したときは、勝手にどちらかを
        // 潰さず、控えを残して利用者の選択を待つ
        SyncState.addConflict(context, SyncState.Conflict(
            SyncState.BACKEND_FOLDER, folderName, name,
            lf.lastModified(), rf.modified, null, rf.size,
            SyncMeta.deviceFor(context, SyncState.BACKEND_FOLDER, folderName, name)))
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
        val remoteDevice = SyncMeta.deviceFor(context, SyncState.BACKEND_FOLDER, folderName, name)
        val localCopyName = SyncState.conflictCopyName(name, remoteDevice ?: "remote", rf.modified) { candidate ->
            File(localDir, candidate).exists() || candidate in remote
        }
        if (!downloadInner(api, folderName, name, rf, File(localDir, localCopyName))) return false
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
        SyncLog.record(context, SyncState.BACKEND_FOLDER, SyncLog.KIND_BOTH, folderName, name, true)
        return true
    }

    /** フォルダ側から受ける（結果は同期の記録へ残す。項目13） */
    private fun download(context: Context, api: SafApi, folderName: String, name: String, rf: SafApi.Remote, target: File, remote: Map<String, SafApi.Remote>): Boolean {
        SyncProgress.tick(SyncState.BACKEND_FOLDER, name)
        val r = downloadInner(api, folderName, name, rf, target)
        if (r) fetchDevice(context, api, folderName, name, remote)
        SyncLog.record(context, SyncState.BACKEND_FOLDER, SyncLog.KIND_DOWN, folderName, name, r)
        return r
    }

    /** 受け取りの実体（NAS と同じ：長さの照合、圧縮済みステートの展開、.beforesync の予備） */
    private fun downloadInner(api: SafApi, folderName: String, name: String, rf: SafApi.Remote, target: File): Boolean {
        target.parentFile?.mkdirs()
        val tmp = File(target.parentFile, target.name + ".mgbatmp")
        if (!api.download(folderName, name, tmp)) { tmp.delete(); return false }
        if (rf.size >= 0 && tmp.length() != rf.size) { tmp.delete(); return false }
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

    /** 送信 1 件分（項目13・項目17。ステートは圧縮した一時ファイルを送る） */
    private fun uploadOne(context: Context, api: SafApi, folderName: String, lf: File): Boolean {
        SyncProgress.tick(SyncState.BACKEND_FOLDER, lf.name)
        val packed = if (folderName == SyncState.FOLDER_STATES && StateZip.isStateName(lf.name)) {
            StateZip.packToTemp(context, lf)
        } else null
        val r = api.upload(folderName, packed ?: lf)
        packed?.delete()
        SyncLog.record(context, SyncState.BACKEND_FOLDER, SyncLog.KIND_UP, folderName, lf.name, r)
        return r
    }

    /** 同期先のサイドカーから更新端末を引く（項目8。NAS と同じ） */
    private fun fetchDevice(context: Context, api: SafApi, folderName: String, name: String, remote: Map<String, SafApi.Remote>): String? {
        if (SyncMeta.sidecarName(name) !in remote) {
            SyncMeta.clearDevice(context, SyncState.BACKEND_FOLDER, folderName, name)
            return null
        }
        val tmp = SyncMeta.sidecarTempTarget(context, SyncState.BACKEND_FOLDER, folderName, name)
        if (!api.download(folderName, SyncMeta.sidecarName(name), tmp)) {
            tmp.delete()
            return SyncMeta.deviceFor(context, SyncState.BACKEND_FOLDER, folderName, name)
        }
        SyncMeta.consumeSidecarTemp(context, SyncState.BACKEND_FOLDER, folderName, name)
        return SyncMeta.deviceFor(context, SyncState.BACKEND_FOLDER, folderName, name)
    }

    /** 上げたファイルのサイドカーも一緒に上げる（項目8）。失敗しても同期は止めない */
    private fun pushDevice(context: Context, api: SafApi, folderName: String, lf: File) {
        SyncMeta.recordDevice(context, SyncState.BACKEND_FOLDER, folderName, lf.name, SyncMeta.deviceName(context))
        runCatching {
            val tmp = SyncMeta.writeSidecarTemp(context, SyncState.BACKEND_FOLDER, folderName, lf.name, lf.lastModified())
            api.upload(folderName, tmp)
        }
    }

    /** 端末側のフォルダ（分類名から。他の 2 つと同じ置き場所） */
    private fun localDir(context: Context, folder: String): File = when (folder) {
        SyncState.FOLDER_SETTINGS -> File(context.applicationInfo.dataDir, "shared_prefs")
        else -> File(context.filesDir, folder)
    }

    // ---- プラグイン（項目26。入れ子を平らな同期名で扱い、規則は syncDir と同じ） ----

    private fun syncPlugins(context: Context, api: SafApi): Boolean {
        val folderName = SyncExtra.FOLDER_PLUGINS
        if (!api.ensureDir(folderName)) return false
        val remote = api.listFiles(folderName) ?: return false
        val locals = SyncExtra.pluginLocalFiles(context)
        SyncProgress.begin(SyncState.BACKEND_FOLDER, folderName, remote.size + locals.keys.count { it !in remote })
        var ok = true
        for ((name, rf) in remote) {
            if (!syncable(name)) continue
            if (SyncExtra.isExcludedPlugin(context, name)) continue
            val lf = locals[name]
            val agreed = SyncState.agreed(context, SyncState.BACKEND_FOLDER, folderName, name)
            val div = SyncState.diverged(context, SyncState.BACKEND_FOLDER, folderName, name)
            when {
                lf == null -> {
                    // 消したゲームの猶予（項目45。プラグインも同じ門番を通す）
                    val grace = SyncGrace.gate(context, SyncState.BACKEND_FOLDER, folderName, name)
                    if (grace == SyncGrace.HOLD) continue
                    if (grace == SyncGrace.EXPIRED) {
                        val r = api.delete(folderName, name)
                        if (r) {
                            SyncState.clearAgreed(context, SyncState.BACKEND_FOLDER, folderName, name)
                            SyncState.clearDiverged(context, SyncState.BACKEND_FOLDER, folderName, name)
                        }
                        ok = r && ok
                        continue
                    }
                    if (SyncState.hasConflict(context, SyncState.BACKEND_FOLDER, folderName, name)) continue
                    if (propagateDeletes(context) && agreed != null && abs(rf.modified - agreed) <= TOLERANCE_MS) {
                        val r = api.delete(folderName, name)
                        if (r) {
                            SyncState.clearAgreed(context, SyncState.BACKEND_FOLDER, folderName, name)
                            SyncState.clearDiverged(context, SyncState.BACKEND_FOLDER, folderName, name)
                        }
                        ok = r && ok
                        continue
                    }
                    val target = SyncExtra.pluginLocalTarget(context, name) ?: continue
                    val r = download(context, api, folderName, name, rf, target, remote)
                    if (r) {
                        SyncState.setAgreed(context, SyncState.BACKEND_FOLDER, folderName, name, rf.modified)
                        SyncState.clearDiverged(context, SyncState.BACKEND_FOLDER, folderName, name)
                    }
                    ok = r && ok
                }
                // 「両方残す」で分かれたまま合意した組み合わせ（項目35。syncDir と同じ）
                div != null && SyncState.divergedUnchanged(lf.lastModified(), rf.modified, div) -> {
                    SyncState.removeConflict(context, SyncState.BACKEND_FOLDER, folderName, name)
                }
                // 分かれた合意から端末だけが動いた：通常の送信
                div != null && abs(lf.lastModified() - div.first) > TOLERANCE_MS && abs(rf.modified - div.second) <= TOLERANCE_MS -> {
                    val r = uploadOne(context, api, folderName, lf)
                    if (r) {
                        val stored = api.listFiles(folderName)?.get(name)
                        if (stored != null) {
                            lf.setLastModified(stored.modified)
                            SyncState.setAgreed(context, SyncState.BACKEND_FOLDER, folderName, name, stored.modified)
                        } else {
                            SyncState.setAgreed(context, SyncState.BACKEND_FOLDER, folderName, name, lf.lastModified())
                        }
                        SyncState.removeConflict(context, SyncState.BACKEND_FOLDER, folderName, name)
                        SyncState.clearDiverged(context, SyncState.BACKEND_FOLDER, folderName, name)
                    }
                    ok = r && ok
                }
                // 分かれた合意から同期先だけが動いた：通常の受信
                div != null && abs(rf.modified - div.second) > TOLERANCE_MS && abs(lf.lastModified() - div.first) <= TOLERANCE_MS -> {
                    val r = download(context, api, folderName, name, rf, lf, remote)
                    if (r) {
                        SyncState.setAgreed(context, SyncState.BACKEND_FOLDER, folderName, name, rf.modified)
                        SyncState.removeConflict(context, SyncState.BACKEND_FOLDER, folderName, name)
                        SyncState.clearDiverged(context, SyncState.BACKEND_FOLDER, folderName, name)
                    }
                    ok = r && ok
                }
                ((agreed != null && SyncState.bothChanged(lf.lastModified(), rf.modified, agreed)) || div != null) &&
                    conflictPolicy(context) != SyncMeta.ConflictPolicy.NEWER -> {
                    if (!handlePluginConflict(context, api, folderName, name, lf, rf, remote)) ok = false
                }
                rf.modified > lf.lastModified() + TOLERANCE_MS -> {
                    val r = download(context, api, folderName, name, rf, lf, remote)
                    if (r) {
                        SyncState.setAgreed(context, SyncState.BACKEND_FOLDER, folderName, name, rf.modified)
                        SyncState.removeConflict(context, SyncState.BACKEND_FOLDER, folderName, name)
                        SyncState.clearDiverged(context, SyncState.BACKEND_FOLDER, folderName, name)
                    }
                    ok = r && ok
                }
                lf.lastModified() > rf.modified + TOLERANCE_MS -> {
                    val r = uploadOne(context, api, folderName, lf)
                    if (r) {
                        val stored = api.listFiles(folderName)?.get(name)
                        if (stored != null) {
                            lf.setLastModified(stored.modified)
                            SyncState.setAgreed(context, SyncState.BACKEND_FOLDER, folderName, name, stored.modified)
                        } else {
                            SyncState.setAgreed(context, SyncState.BACKEND_FOLDER, folderName, name, lf.lastModified())
                        }
                        SyncState.removeConflict(context, SyncState.BACKEND_FOLDER, folderName, name)
                        SyncState.clearDiverged(context, SyncState.BACKEND_FOLDER, folderName, name)
                    }
                    ok = r && ok
                }
                else -> {
                    if (agreed == null) SyncState.setAgreed(context, SyncState.BACKEND_FOLDER, folderName, name, lf.lastModified())
                    SyncState.removeConflict(context, SyncState.BACKEND_FOLDER, folderName, name)
                    SyncState.clearDiverged(context, SyncState.BACKEND_FOLDER, folderName, name)
                }
            }
        }
        for ((name, lf) in locals) {
            if (name in remote) continue
            if (SyncExtra.isExcludedPlugin(context, name)) continue
            if (SyncState.hasConflict(context, SyncState.BACKEND_FOLDER, folderName, name)) continue
            val r = uploadOne(context, api, folderName, lf)
            if (r) {
                val stored = api.listFiles(folderName)?.get(name)
                if (stored != null) {
                    lf.setLastModified(stored.modified)
                    SyncState.setAgreed(context, SyncState.BACKEND_FOLDER, folderName, name, stored.modified)
                } else {
                    SyncState.setAgreed(context, SyncState.BACKEND_FOLDER, folderName, name, lf.lastModified())
                }
                SyncState.clearDiverged(context, SyncState.BACKEND_FOLDER, folderName, name)
            }
            ok = r && ok
        }
        return ok
    }

    /** プラグインの競合の処理（項目35。[handleConflict] のプラグイン版） */
    private fun handlePluginConflict(context: Context, api: SafApi, folderName: String, name: String, lf: File, rf: SafApi.Remote, remote: Map<String, SafApi.Remote>): Boolean {
        if (conflictPolicy(context) == SyncMeta.ConflictPolicy.BOTH &&
            keepBothPlugins(context, api, folderName, name, lf, rf, remote)
        ) {
            SyncState.setDiverged(context, SyncState.BACKEND_FOLDER, folderName, name, lf.lastModified(), rf.modified)
            SyncState.removeConflict(context, SyncState.BACKEND_FOLDER, folderName, name)
            return true
        }
        SyncState.addConflict(context, SyncState.Conflict(
            SyncState.BACKEND_FOLDER, folderName, name,
            lf.lastModified(), rf.modified, null, rf.size,
            SyncMeta.deviceFor(context, SyncState.BACKEND_FOLDER, folderName, name)))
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
        val remoteDevice = SyncMeta.deviceFor(context, SyncState.BACKEND_FOLDER, folderName, name)
        val localCopyName = SyncState.conflictCopyName(name, remoteDevice ?: "remote", rf.modified) { candidate ->
            candidate in remote || (SyncExtra.pluginLocalTarget(context, candidate)?.exists() == true)
        }
        val target = SyncExtra.pluginLocalTarget(context, localCopyName) ?: return false
        target.parentFile?.mkdirs()
        if (!downloadInner(api, folderName, name, rf, target)) return false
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
        SyncLog.record(context, SyncState.BACKEND_FOLDER, SyncLog.KIND_BOTH, folderName, name, true)
        return true
    }

    // ---- 画面写真（項目26。名前と大きさで判定する。SyncExtra の控えを使う） ----

    private fun syncShots(context: Context, api: SafApi): Boolean {
        val folderName = SyncExtra.FOLDER_SHOTS
        if (!api.ensureDir(folderName)) return false
        val remote = api.listFiles(folderName) ?: return false
        val locals = ShotStore.localShots(context)
        val localByName = locals.associateBy { it.name }
        val synced = SyncExtra.syncedShots(context, SyncState.BACKEND_FOLDER)
        SyncProgress.begin(SyncState.BACKEND_FOLDER, folderName, remote.size + locals.size)
        var ok = true
        for ((name, rf) in remote) {
            if (!syncable(name)) continue
            val lf = localByName[name]
            when {
                lf == null -> {
                    // 削除の伝播（項目12）：同期済みの控えがあり、大きさがそのままなら、
                    // この端末で消したとみなしてフォルダ側も消す
                    if (propagateDeletes(context) && synced[name] != null && synced[name] == rf.size) {
                        val r = api.delete(folderName, name)
                        ok = r && ok
                        continue
                    }
                    val tmp = File(context.cacheDir, "syncshots-in").apply { mkdirs() }.let { File(it, name) }
                    val got = api.download(folderName, name, tmp) && (rf.size < 0 || tmp.length() == rf.size)
                    val written = if (got) ShotStore.writeShot(context, name, tmp) else -1L
                    tmp.delete()
                    if (written >= 0) {
                        SyncExtra.markShotSynced(context, SyncState.BACKEND_FOLDER, name, rf.size)
                        SyncLog.record(context, SyncState.BACKEND_FOLDER, SyncLog.KIND_DOWN, folderName, name, true)
                    } else {
                        SyncLog.record(context, SyncState.BACKEND_FOLDER, SyncLog.KIND_DOWN, folderName, name, false)
                        ok = false
                    }
                }
                lf.size == rf.size -> {
                    if (synced[name] != rf.size) SyncExtra.markShotSynced(context, SyncState.BACKEND_FOLDER, name, rf.size)
                }
                else -> {
                    // 同じ名前で大きさが違う：画面写真は本来変わらないので、衝突として
                    // どちらも触らず記録だけ残す（利用者の写真を勝手に潰さない）
                    SyncLog.record(context, SyncState.BACKEND_FOLDER, SyncLog.KIND_DOWN, folderName, name, false, "size-differs")
                    ok = false
                }
            }
            SyncProgress.tick(SyncState.BACKEND_FOLDER, name)
        }
        for ((name, shot) in localByName) {
            if (name in remote) continue
            val tmp = ShotStore.materialize(context, shot)
            if (tmp == null) { ok = false; continue }
            val r = api.upload(folderName, tmp)
            if (tmp.parentFile?.name == "syncshots") tmp.delete()
            if (r) {
                SyncExtra.markShotSynced(context, SyncState.BACKEND_FOLDER, name, shot.size)
                SyncLog.record(context, SyncState.BACKEND_FOLDER, SyncLog.KIND_UP, folderName, name, true)
            } else {
                SyncLog.record(context, SyncState.BACKEND_FOLDER, SyncLog.KIND_UP, folderName, name, false)
                ok = false
            }
            SyncProgress.tick(SyncState.BACKEND_FOLDER, name)
        }
        return ok
    }

    // ---- プレビュー（項目20：何も変えずに、次の同期の内訳を計算する） ----

    fun previewSync(context: Context, onDone: (List<SyncPreview.Item>?) -> Unit) {
        val app = context.applicationContext
        executor.execute {
            val out = runCatching {
                val rootDoc = root(app) ?: return@runCatching null
                val api = SafApi(app, rootDoc)
                val items = ArrayList<SyncPreview.Item>()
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
                    previewDir(app, api, folder, dir, filter)?.let { items += it } ?: return@runCatching null
                }
                if (syncCategory(app, SyncExtra.FOLDER_PLUGINS)) {
                    previewPlugins(app, api)?.let { items += it } ?: return@runCatching null
                }
                if (syncCategory(app, SyncExtra.FOLDER_SHOTS)) {
                    previewShots(app, api)?.let { items += it } ?: return@runCatching null
                }
                items
            }.getOrNull()
            Handler(Looper.getMainLooper()).post { onDone(out) }
        }
    }

    /** 1 分類分のプレビュー（syncDir と同じ判定。変更はしない） */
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
        val out = ArrayList<SyncPreview.Item>()
        for ((name, rf) in remote) {
            if (!syncable(name)) continue
            if (SyncState.isExcludedFile(context, folderName, name)) continue
            val lf = localByName[name]
            val agreed = SyncState.agreed(context, SyncState.BACKEND_FOLDER, folderName, name)
            when {
                SyncState.hasConflict(context, SyncState.BACKEND_FOLDER, folderName, name) ->
                    out += SyncPreview.Item(folderName, name, SyncPreview.Action.CONFLICT)
                lf == null -> {
                    if (propagateDeletes(context) && agreed != null && abs(rf.modified - agreed) <= TOLERANCE_MS) {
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
            if (SyncState.isExcludedFile(context, folderName, name)) continue
            if (SyncState.hasConflict(context, SyncState.BACKEND_FOLDER, folderName, name)) continue
            out += SyncPreview.Item(folderName, name, SyncPreview.Action.UPLOAD)
        }
        return out
    }

    private fun previewPlugins(context: Context, api: SafApi): List<SyncPreview.Item>? {
        val folderName = SyncExtra.FOLDER_PLUGINS
        val remote = api.listFiles(folderName) ?: return null
        val locals = SyncExtra.pluginLocalFiles(context)
        val out = ArrayList<SyncPreview.Item>()
        for ((name, rf) in remote) {
            if (!syncable(name)) continue
            if (SyncExtra.isExcludedPlugin(context, name)) continue
            val lf = locals[name]
            val agreed = SyncState.agreed(context, SyncState.BACKEND_FOLDER, folderName, name)
            when {
                SyncState.hasConflict(context, SyncState.BACKEND_FOLDER, folderName, name) ->
                    out += SyncPreview.Item(folderName, name, SyncPreview.Action.CONFLICT)
                lf == null -> {
                    if (propagateDeletes(context) && agreed != null && abs(rf.modified - agreed) <= TOLERANCE_MS) {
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
            if (SyncExtra.isExcludedPlugin(context, name)) continue
            if (SyncState.hasConflict(context, SyncState.BACKEND_FOLDER, folderName, name)) continue
            out += SyncPreview.Item(folderName, name, SyncPreview.Action.UPLOAD)
        }
        return out
    }

    private fun previewShots(context: Context, api: SafApi): List<SyncPreview.Item>? {
        val folderName = SyncExtra.FOLDER_SHOTS
        val remote = api.listFiles(folderName) ?: return null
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

    // ---- 競合の解決と、版の履歴（項目1・項目5。他の 2 つと同じ形） ----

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
        val rootDoc = root(context) ?: return false
        val api = SafApi(context, rootDoc)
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
                        SyncState.setAgreed(context, SyncState.BACKEND_FOLDER, conflict.folder, conflict.name, stored.modified)
                    } else {
                        SyncState.setAgreed(context, SyncState.BACKEND_FOLDER, conflict.folder, conflict.name, lf.lastModified())
                    }
                }
                r
            }
            !keepLocal && rf != null -> {
                val r = downloadInner(api, conflict.folder, conflict.name, rf, target)
                if (r) SyncState.setAgreed(context, SyncState.BACKEND_FOLDER, conflict.folder, conflict.name, rf.modified)
                r
            }
            lf == null && rf != null -> {
                val r = downloadInner(api, conflict.folder, conflict.name, rf, target)
                if (r) SyncState.setAgreed(context, SyncState.BACKEND_FOLDER, conflict.folder, conflict.name, rf.modified)
                r
            }
            rf == null && lf != null -> {
                val r = api.upload(conflict.folder, lf)
                if (r) SyncState.setAgreed(context, SyncState.BACKEND_FOLDER, conflict.folder, conflict.name, lf.lastModified())
                r
            }
            else -> true
        }
        if (done) SyncState.removeConflict(context, SyncState.BACKEND_FOLDER, conflict.folder, conflict.name)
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
                val api = SafApi(app, rootDoc)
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
                val api = SafApi(app, rootDoc)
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
            SyncLock.lock.lock()
            val ok = try {
                runCatching { restoreHistoryInternal(app, folder, name, versionId) }.getOrDefault(false)
            } finally { SyncLock.lock.unlock() }
            syncing.set(false)
            Handler(Looper.getMainLooper()).post { onDone(ok) }
        }
    }

    private fun restoreHistoryInternal(context: Context, folder: String, name: String, versionId: String): Boolean {
        val rootDoc = root(context) ?: return false
        val api = SafApi(context, rootDoc)
        val dir = localDir(context, folder)
        if (!dir.exists()) dir.mkdirs()
        val target = File(dir, name)
        val tmp = File(dir, name + ".mgbatmp")
        val dated = "$name@$versionId"
        val size = api.historySize(folder, dated) ?: return false
        if (!api.download("history/$folder", dated, tmp)) { tmp.delete(); return false }
        if (size >= 0 && tmp.length() != size) { tmp.delete(); return false }
        var incoming = tmp
        if (StateZip.isPacked(tmp)) {
            val plain = File(dir, name + ".mgbatmp2")
            if (!StateZip.unpack(tmp, plain)) { tmp.delete(); plain.delete(); return false }
            tmp.delete()
            incoming = plain
        }
        val remoteModified = api.listFiles(folder)?.get(name)?.modified ?: 0L
        if (target.exists()) runCatching { target.copyTo(File(dir, name + ".beforesync"), overwrite = true) }
        val moved = runCatching {
            if (incoming.renameTo(target)) true
            else { incoming.copyTo(target, overwrite = true); incoming.delete(); true }
        }.getOrDefault(false)
        if (!moved) { incoming.delete(); return false }
        target.setLastModified(maxOf(System.currentTimeMillis(), remoteModified + TOLERANCE_MS + 1000L))
        SyncState.removeConflict(context, SyncState.BACKEND_FOLDER, folder, name)
        return true
    }

    // ---- 初回の復元（項目11：フォルダ側の内容をまとめて受ける） ----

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
        val rootDoc = root(context) ?: run { setStatus(context, STATUS_FAILED); return SyncMeta.RestoreResult(false, 0, 0) }
        val api = SafApi(context, rootDoc)
        data class Job(val folder: String, val dir: File, val name: String, val rf: SafApi.Remote, val remote: Map<String, SafApi.Remote>)
        val jobs = ArrayList<Job>()
        for (folder in SyncState.FOLDERS) {
            if (!syncCategory(context, folder)) continue
            val remote = api.listFiles(folder) ?: run { setStatus(context, STATUS_FAILED); return SyncMeta.RestoreResult(false, 0, 0) }
            val dir = localDir(context, folder)
            if (!dir.exists()) dir.mkdirs()
            for ((name, rf) in remote) {
                if (!syncable(name)) continue
                if (folder == SyncState.FOLDER_SETTINGS && !(name.startsWith("game_") && name.endsWith(".xml"))) continue
                if (SyncState.isExcludedFile(context, folder, name)) continue
                jobs += Job(folder, dir, name, rf, remote)
            }
        }
        var done = 0
        var files = 0
        var bytes = 0L
        var ok = true
        for (job in jobs) {
            val r = download(context, api, job.folder, job.name, job.rf, File(job.dir, job.name), job.remote)
            done++
            if (r) {
                files++
                bytes += File(job.dir, job.name).length()
                SyncState.setAgreed(context, SyncState.BACKEND_FOLDER, job.folder, job.name, job.rf.modified)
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
                val api = SafApi(app, rootDoc)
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
            Handler(Looper.getMainLooper()).post { onDone(outcome) }
        }
    }

    /** 同期先に置かれているファイル 1 件分（項目30。他の同期先と同じ形） */
    data class BrowseFile(val folder: String, val name: String, val modified: Long, val size: Long)

    /** 同期先の全分類のファイル一覧を裏で取って返す（失敗は null） */
    fun browseFiles(context: Context, onDone: (List<BrowseFile>?) -> Unit) {
        val app = context.applicationContext
        executor.execute {
            val out = runCatching {
                val rootDoc = root(app) ?: return@runCatching null
                val api = SafApi(app, rootDoc)
                val all = ArrayList<BrowseFile>()
                for (folder in SyncState.FOLDERS) {
                    val files = api.listFiles(folder) ?: return@runCatching null
                    for ((name, rf) in files) {
                        if (!syncable(name)) continue
                        all += BrowseFile(folder, name, rf.modified, rf.size)
                    }
                }
                all
            }.getOrNull()
            Handler(Looper.getMainLooper()).post { onDone(out) }
        }
    }

    /** 同期先のファイル 1 件を消す（項目30。サイドカーと控えも一緒に片付ける） */
    fun browseDelete(context: Context, folder: String, name: String, onDone: (Boolean) -> Unit) {
        val app = context.applicationContext
        executor.execute {
            SyncLock.lock.lock()
            val ok = try {
                runCatching {
                    val rootDoc = root(app) ?: return@runCatching false
                    val api = SafApi(app, rootDoc)
                    val r = api.delete(folder, name)
                    if (r) {
                        runCatching { api.delete(folder, SyncMeta.sidecarName(name)) }
                        SyncState.clearAgreed(app, SyncState.BACKEND_FOLDER, folder, name)
                        SyncState.removeConflict(app, SyncState.BACKEND_FOLDER, folder, name)
                        SyncMeta.clearDevice(app, SyncState.BACKEND_FOLDER, folder, name)
                    }
                    r
                }.getOrDefault(false)
            } finally { SyncLock.lock.unlock() }
            Handler(Looper.getMainLooper()).post { onDone(ok) }
        }
    }

    /**
     * 端末の整理（項目31）：[device] が上げた版の控え（履歴）を消す。
     * 根拠は控えの横の帰属サイドカー（NAS と同じ）。いまの版そのものは消さない。
     * 戻り値は消した件数（失敗は -1）。
     */
    fun deleteDeviceHistory(context: Context, device: String, onDone: (Int) -> Unit) {
        val app = context.applicationContext
        executor.execute {
            SyncLock.lock.lock()
            val count = try {
                runCatching {
                    val rootDoc = root(app) ?: return@runCatching -1
                    val api = SafApi(app, rootDoc)
                    var deleted = 0
                    for (folder in SyncState.FOLDERS) {
                        val history = api.listHistory(folder) ?: continue
                        for ((name, stamps) in history) {
                            for (stamp in stamps) {
                                val dated = "$name@$stamp"
                                val tmp = SyncMeta.sidecarTempTarget(app, SyncState.BACKEND_FOLDER, "history/$folder", dated)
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
                    SyncMeta.clearDeviceRecords(app, SyncState.BACKEND_FOLDER, device)
                    deleted
                }.getOrDefault(-1)
            } finally { SyncLock.lock.unlock() }
            Handler(Looper.getMainLooper()).post { onDone(count) }
        }
    }

    /**
     * ゲームごとの手動の上げ下げ（項目32。他の同期先と同じ規則）：
     * 分類の切替（項目4）が切の分類は触らず、受けるときは未解決の競合と
     * 上書き保護（項目22）のファイルを上書きしない。
     * 戻り値は移した件数（失敗は -1、対象が無ければ 0）。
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
        val rootDoc = root(context) ?: return -1
        val api = SafApi(context, rootDoc)
        val ex = SyncState.Exclusion(store.saveKey(romName), GameConfig.gamePrefsName(store, romName))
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
                        SyncState.setAgreed(context, SyncState.BACKEND_FOLDER, folder, lf.name, lf.lastModified())
                        pushDevice(context, api, folder, lf)
                    } else failed = true
                }
            } else {
                for ((name, rf) in remote) {
                    if (!syncable(name) || !SyncState.belongsToGame(folder, name, ex)) continue
                    if (SyncState.hasConflict(context, SyncState.BACKEND_FOLDER, folder, name)) continue
                    if (SyncExtra.isProtectedFile(context, folder, name)) continue
                    val r = download(context, api, folder, name, rf, File(dir, name), remote)
                    if (r) {
                        count++
                        SyncState.setAgreed(context, SyncState.BACKEND_FOLDER, folder, name, rf.modified)
                    } else failed = true
                }
            }
        }
        return if (failed && count == 0) -1 else count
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
                val api = SafApi(app, rootDoc)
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
            SyncLock.lock.lock()
            val ok = try {
                runCatching {
                    val rootDoc = root(app) ?: return@runCatching false
                    val api = SafApi(app, rootDoc)
                    val r = api.delete(folder, name)
                    if (r) {
                        runCatching { api.delete(folder, SyncMeta.sidecarName(name)) }
                        SyncState.clearAgreed(app, SyncState.BACKEND_FOLDER, folder, name)
                        SyncState.clearDiverged(app, SyncState.BACKEND_FOLDER, folder, name)
                        SyncState.removeConflict(app, SyncState.BACKEND_FOLDER, folder, name)
                        SyncMeta.clearDevice(app, SyncState.BACKEND_FOLDER, folder, name)
                    }
                    r
                }.getOrDefault(false)
            } finally { SyncLock.lock.unlock() }
            Handler(Looper.getMainLooper()).post { onDone(ok) }
        }
    }

    // ---- フォルダ側の読み書き（SAF。1 回の同期の中で使う） ----

    private class SafApi(private val context: Context, private val rootDoc: DocumentFile) {
        data class Remote(val modified: Long, val size: Long)

        private val resolver get() = context.contentResolver

        /** [path]（"/" 区切り）のフォルダを辿る。無ければ null */
        private fun findDir(path: String): DocumentFile? {
            var cur: DocumentFile = rootDoc
            for (part in path.split('/')) {
                if (part.isEmpty()) continue
                cur = cur.findFile(part)?.takeIf { it.isDirectory } ?: return null
            }
            return cur
        }

        /** [path] のフォルダを用意する（無ければ作る） */
        fun ensureDir(path: String): Boolean = runCatching {
            var cur: DocumentFile = rootDoc
            for (part in path.split('/')) {
                if (part.isEmpty()) continue
                val next = cur.findFile(part)?.takeIf { it.isDirectory }
                cur = next ?: cur.createDirectory(part) ?: return false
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
            if (!wrote || (stored >= 0 && stored != file.length())) {
                tmp.delete()
                return false
            }
            existing?.delete()
            if (tmp.renameTo(file.name)) return true
            // 名前を戻せなかった：受け先を作り直して直接書く
            val recreated = dir.findFile(file.name) ?: dir.createFile("application/octet-stream", file.name)
            val direct = recreated != null && writeTo(recreated, file)
            if (direct) tmp.delete()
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
                val device = SyncMeta.deviceFor(context, SyncState.BACKEND_FOLDER, sub, name)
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
