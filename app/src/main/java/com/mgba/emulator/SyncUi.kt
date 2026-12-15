package com.mgba.emulator

import android.app.Activity
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.widget.Toast
import java.text.DateFormat
import java.util.Date
import java.util.concurrent.atomic.AtomicBoolean

/**
 * 同期まわりの画面部品（CloudSync / NasSync / SyncState の上に載る表示だけの層）：
 *   ・競合の選択ポップアップ（項目1）：未解決の競合を 1 件ずつ出し、
 *     この端末と同期先の日時（クラウドは相手の端末名も）を見せて選んでもらう。
 *     同期は裏で走るので、ここは「次にライブラリが表示されたとき」
 *     （MainActivity の onResume）と、設定の手動同期の直後に呼ばれる。
 *   ・前の版に戻す（項目5）：分類 → ファイル → 版 → 確認、の順に選ぶ流れ。
 *   ・ゲームごとの同期の状態（項目2）：個別メニューに出す 1 行と詳細。
 */
object SyncUi {

    private fun fmt(time: Long): String =
        if (time <= 0) "—"
        else DateFormat.getDateTimeInstance(DateFormat.MEDIUM, DateFormat.SHORT).format(Date(time))

    fun categoryLabel(context: Context, folder: String): String = context.getString(
        when (folder) {
            SyncState.FOLDER_SAVES -> R.string.sync_cat_saves
            SyncState.FOLDER_STATES -> R.string.sync_cat_states
            SyncExtra.FOLDER_CHEATS -> R.string.sync_cat_cheats
            SyncExtra.FOLDER_PLUGINS -> R.string.sync_cat_plugins
            SyncExtra.FOLDER_SHOTS -> R.string.sync_cat_screenshots
            else -> R.string.sync_cat_settings
        })

    // ---- 競合の選択ポップアップ ----

    private val presenting = AtomicBoolean(false)

    /** 未解決の競合があれば、1 件ずつ選択ポップアップを出す（二重表示はしない） */
    fun presentConflictsIfAny(activity: Activity) {
        if (activity.isFinishing || activity.isDestroyed) return
        if (!presenting.compareAndSet(false, true)) return
        val list = SyncState.allConflicts(activity)
        if (list.isEmpty()) {
            presenting.set(false)
            return
        }
        showConflict(activity, list, 0)
    }

    private fun showConflict(activity: Activity, list: List<SyncState.Conflict>, index: Int) {
        if (index >= list.size || activity.isFinishing || activity.isDestroyed) {
            presenting.set(false)
            return
        }
        val c = list[index]
        val msg = StringBuilder()
        msg.append(activity.getString(R.string.sync_conflict_message, c.name))
        msg.append("\n\n")
        msg.append(activity.getString(R.string.sync_conflict_local, fmt(c.localTime)))
        msg.append("\n")
        if (c.device != null) msg.append(activity.getString(R.string.sync_conflict_remote_device, c.device, fmt(c.remoteTime)))
        else msg.append(activity.getString(R.string.sync_conflict_remote, fmt(c.remoteTime)))
        PadDialog(activity)
            .setTitle(R.string.sync_conflict_title)
            .setMessage(msg.toString())
            .setPositiveButton(R.string.sync_conflict_keep_local) { _, _ -> resolve(activity, list, index, keepLocal = true) }
            .setNegativeButton(R.string.sync_conflict_keep_remote) { _, _ -> resolve(activity, list, index, keepLocal = false) }
            .setNeutralButton(R.string.sync_conflict_later) { _, _ -> showConflict(activity, list, index + 1) }
            .setOnCancelListener { presenting.set(false) }
            .show()
    }

    private fun resolve(activity: Activity, list: List<SyncState.Conflict>, index: Int, keepLocal: Boolean) {
        val c = list[index]
        val done: (Boolean) -> Unit = { ok ->
            if (!ok && !activity.isFinishing) {
                Toast.makeText(activity, R.string.sync_resolve_failed, Toast.LENGTH_LONG).show()
            }
            showConflict(activity, list, index + 1)
        }
        when (c.backend) {
            SyncState.BACKEND_CLOUD -> CloudSync.resolveConflict(activity, c, keepLocal, done)
            SyncState.BACKEND_FOLDER -> FolderSync.resolveConflict(activity, c, keepLocal, done)
            else -> NasSync.resolveConflict(activity, c, keepLocal, done)
        }
    }

    // ---- 同期失敗のお知らせ ----

    private val failurePresenting = AtomicBoolean(false)

    /**
     * まだ知らせていない同期の失敗があれば、理由つきのダイアログで知らせる。
     * トーストはすぐ消えて理由も載らないため使わず、閉じるまで残るダイアログにし、
     * 失敗した同期先・日時・理由（記録に残した符号と生の詳細を言葉に直したもの）を出す。
     * 出したら見た印を付けるので、同じ失敗は 2 度出ない（二重表示もしない）。
     */
    fun presentFailureIfAny(activity: Activity) {
        if (activity.isFinishing || activity.isDestroyed) return
        if (!failurePresenting.compareAndSet(false, true)) return
        val pending = SyncLog.pendingFailure(activity)
        if (pending == null) {
            failurePresenting.set(false)
            return
        }
        SyncLog.markFailuresSeen(activity)
        val backendLabel = activity.getString(
            when (pending.backend) {
                SyncState.BACKEND_NAS -> R.string.sync_backend_nas
                SyncState.BACKEND_FOLDER -> R.string.sync_backend_folder
                else -> R.string.sync_backend_cloud
            })
        val msg = activity.getString(R.string.sync_failure_message, backendLabel, fmt(pending.entry.time)) +
            "\n\n" + failureReasonText(activity, pending.entry.reason)
        PadDialog(activity)
            .setTitle(R.string.sync_status_failed)
            .setMessage(msg)
            .setPositiveButton(android.R.string.ok) { _, _ -> failurePresenting.set(false) }
            .setOnCancelListener { failurePresenting.set(false) }
            .setOnDismissListener { failurePresenting.set(false) }
            .show()
    }

    // ---- 同期成功のお知らせ ----

    private val successPresenting = AtomicBoolean(false)

    /**
     * まだ知らせていない同期の成功（クラウド・NAS）があれば、結果のダイアログで知らせる。
     * 送った・受けた件数（変更が無ければその旨）を出し、閉じるまで残る（失敗と同じ作り）。
     * 失敗のお知らせが残っているときはそちらを先に出し、成功は次の機会に回す。
     * 同期が走らなかったとき（未接続・一時停止・間隔内）は記録自体が無いので出ない。
     */
    fun presentSuccessIfAny(activity: Activity) {
        if (activity.isFinishing || activity.isDestroyed) return
        // 失敗のお知らせを出した直後は、そちらが先（重ねて出さない）。
        // presentFailureIfAny は出す前に見た印を付けるため、同じ onResume の続きで
        // 呼ばれた時点では pendingFailure が既に消えていて、その判定だけでは
        // 重なりを防げない。失敗の窓が出ている間は成功を次の機会に回す
        if (failurePresenting.get()) return
        if (SyncLog.pendingFailure(activity) != null) return
        if (!successPresenting.compareAndSet(false, true)) return
        val pending = SyncLog.pendingSuccess(activity)
        if (pending == null) {
            successPresenting.set(false)
            return
        }
        SyncLog.markSuccessesSeen(activity)
        val backendLabel = activity.getString(
            when (pending.backend) {
                SyncState.BACKEND_NAS -> R.string.sync_backend_nas
                else -> R.string.sync_backend_cloud
            })
        val counts = if (pending.entry.up == 0 && pending.entry.down == 0) {
            activity.getString(R.string.sync_success_no_changes)
        } else {
            activity.getString(R.string.sync_success_counts, pending.entry.up, pending.entry.down)
        }
        val msg = activity.getString(R.string.sync_success_message, backendLabel, fmt(pending.entry.time)) +
            "\n\n" + counts
        PadDialog(activity)
            .setTitle(R.string.sync_success_title)
            .setMessage(msg)
            .setPositiveButton(android.R.string.ok) { _, _ -> successPresenting.set(false) }
            .setOnCancelListener { successPresenting.set(false) }
            .setOnDismissListener { successPresenting.set(false) }
            .show()
    }

    /** 記録に符号で残した失敗の理由を、表示の言葉へ直す（生の詳細があれば後ろに添える） */
    fun failureReasonText(context: Context, reason: String): String {
        val phrase = context.getString(
            when (SyncLog.reasonCode(reason)) {
                SyncLog.REASON_PARTIAL -> R.string.sync_fail_reason_partial
                SyncLog.REASON_AUTH -> R.string.sync_fail_reason_auth
                SyncLog.REASON_UNREACHABLE -> R.string.sync_fail_reason_unreachable
                SyncLog.REASON_NOT_FOUND -> R.string.sync_fail_reason_notfound
                SyncLog.REASON_NOT_SIGNED_IN -> R.string.sync_fail_reason_notsignedin
                SyncLog.REASON_ACCOUNT_PENDING -> R.string.sync_fail_reason_accountpending
                SyncLog.REASON_SPACE -> R.string.sync_fail_reason_space
                SyncLog.REASON_NOT_CONFIGURED -> R.string.sync_fail_reason_notconfigured
                SyncLog.REASON_ERROR -> R.string.sync_fail_reason_error
                else -> R.string.sync_fail_reason_unknown
            })
        val raw = SyncLog.reasonRaw(reason)
        return if (raw.isEmpty()) phrase else "$phrase: $raw"
    }

    // ---- 前の版に戻す ----

    /** 履歴の読み書きの差し込み口（クラウドと NAS で同じ流れにするため） */
    private interface HistorySource {
        fun files(folder: String, cb: (List<Pair<String, Long>>?) -> Unit)
        fun versions(folder: String, name: String, cb: (List<Triple<String, Long, Long>>?) -> Unit)
        fun restore(folder: String, name: String, versionId: String, cb: (Boolean) -> Unit)
    }

    private fun cloudSource(context: Context): HistorySource = object : HistorySource {
        override fun files(folder: String, cb: (List<Pair<String, Long>>?) -> Unit) =
            CloudSync.historyFiles(context, folder) { l -> cb(l?.map { it.name to it.modified }) }
        override fun versions(folder: String, name: String, cb: (List<Triple<String, Long, Long>>?) -> Unit) =
            CloudSync.historyVersions(context, folder, name) { l -> cb(l?.map { Triple(it.id, it.modified, it.size) }) }
        override fun restore(folder: String, name: String, versionId: String, cb: (Boolean) -> Unit) =
            CloudSync.restoreHistory(context, folder, name, versionId, cb)
    }

    private fun nasSource(context: Context): HistorySource = object : HistorySource {
        override fun files(folder: String, cb: (List<Pair<String, Long>>?) -> Unit) =
            NasSync.historyFiles(context, folder) { l -> cb(l?.map { it.name to it.modified }) }
        override fun versions(folder: String, name: String, cb: (List<Triple<String, Long, Long>>?) -> Unit) =
            NasSync.historyVersions(context, folder, name) { l -> cb(l?.map { Triple(it.id, it.modified, it.size) }) }
        override fun restore(folder: String, name: String, versionId: String, cb: (Boolean) -> Unit) =
            NasSync.restoreHistory(context, folder, name, versionId, cb)
    }

    fun showCloudHistory(activity: Activity) = showHistory(activity, cloudSource(activity))

    fun showNasHistory(activity: Activity) = showHistory(activity, nasSource(activity))

    private fun showHistory(activity: Activity, src: HistorySource) {
        val folders = SyncState.FOLDERS
        PadDialog(activity)
            .setTitle(R.string.sync_history_title)
            .setItems(folders.map { categoryLabel(activity, it) }.toTypedArray()) { _, which ->
                pickFile(activity, src, folders[which])
            }
            .setNegativeButton(android.R.string.cancel, null)
            .show()
    }

    private fun pickFile(activity: Activity, src: HistorySource, folder: String) {
        Toast.makeText(activity, R.string.sync_history_loading, Toast.LENGTH_SHORT).show()
        src.files(folder) { files ->
            if (activity.isFinishing || activity.isDestroyed) return@files
            when {
                files == null -> Toast.makeText(activity, R.string.sync_history_failed, Toast.LENGTH_LONG).show()
                files.isEmpty() -> PadDialog(activity)
                    .setTitle(R.string.sync_history_title)
                    .setMessage(R.string.sync_history_empty)
                    .setPositiveButton(android.R.string.ok, null)
                    .show()
                else -> PadDialog(activity)
                    .setTitle(R.string.sync_history_files_title)
                    .setItems(files.map { it.first }.toTypedArray()) { _, which ->
                        pickVersion(activity, src, folder, files[which].first)
                    }
                    .setNegativeButton(android.R.string.cancel, null)
                    .show()
            }
        }
    }

    private fun pickVersion(activity: Activity, src: HistorySource, folder: String, name: String) {
        src.versions(folder, name) { versions ->
            if (activity.isFinishing || activity.isDestroyed) return@versions
            when {
                versions == null -> Toast.makeText(activity, R.string.sync_history_failed, Toast.LENGTH_LONG).show()
                versions.isEmpty() -> PadDialog(activity)
                    .setTitle(R.string.sync_history_title)
                    .setMessage(R.string.sync_history_empty)
                    .setPositiveButton(android.R.string.ok, null)
                    .show()
                else -> {
                    val labels = versions.map { v ->
                        if (v.third >= 0) fmt(v.second) + " (" + android.text.format.Formatter.formatShortFileSize(activity, v.third) + ")"
                        else fmt(v.second)
                    }
                    PadDialog(activity)
                        .setTitle(R.string.sync_history_versions_title)
                        .setItems(labels.toTypedArray()) { _, which ->
                            val v = versions[which]
                            PadDialog(activity)
                                .setTitle(R.string.sync_history_title)
                                .setMessage(activity.getString(R.string.sync_history_confirm, name, fmt(v.second)))
                                .setPositiveButton(android.R.string.ok) { _, _ ->
                                    src.restore(folder, name, v.first) { ok ->
                                        if (!activity.isFinishing) {
                                            Toast.makeText(activity,
                                                if (ok) R.string.sync_history_done else R.string.sync_history_failed,
                                                Toast.LENGTH_LONG).show()
                                        }
                                    }
                                }
                                .setNegativeButton(android.R.string.cancel, null)
                                .show()
                        }
                        .setNegativeButton(android.R.string.cancel, null)
                        .show()
                }
            }
        }
    }

    // ---- ゲームごとの同期の状態 ----

    fun stateWord(context: Context, s: SyncState.GameSync): String = context.getString(
        when (s) {
            SyncState.GameSync.SYNCED -> R.string.sync_state_synced
            SyncState.GameSync.PENDING -> R.string.sync_state_pending
            SyncState.GameSync.CONFLICT -> R.string.sync_state_conflict
            SyncState.GameSync.NONE -> R.string.sync_state_none
        })

    private fun rank(s: SyncState.GameSync): Int = when (s) {
        SyncState.GameSync.CONFLICT -> 0
        SyncState.GameSync.PENDING -> 1
        SyncState.GameSync.NONE -> 2
        SyncState.GameSync.SYNCED -> 3
    }

    /** 個別メニューの項目名：全バックエンドを通して一番進んでいない状態で代表させる */
    fun gameMenuLabel(context: Context, store: RomStore, romName: String): String {
        val states = listOf(
            SyncState.gameState(context, SyncState.BACKEND_CLOUD, store, romName),
            SyncState.gameState(context, SyncState.BACKEND_NAS, store, romName),
            SyncState.gameState(context, SyncState.BACKEND_FOLDER, store, romName)
        )
        val worst = states.minByOrNull { rank(it) } ?: SyncState.GameSync.NONE
        return context.getString(R.string.sync_state_title) + ": " + stateWord(context, worst)
    }

    /** ゲームごとの同期の状態の詳細（バックエンドごと＋最終同期） */
    fun showGameState(activity: Activity, store: RomStore, romName: String) {
        val lines = ArrayList<String>()
        if (SyncState.isExcludedGame(activity, store, romName)) {
            lines += activity.getString(R.string.sync_state_excluded)
            lines += ""
        }
        if (SyncExtra.isProtectedGame(activity, store, romName)) {
            lines += activity.getString(R.string.sync_state_protected)
            lines += ""
        }
        fun backendLine(labelRes: Int, backend: String, lastSync: Long) {
            lines += activity.getString(labelRes) + ": " +
                stateWord(activity, SyncState.gameState(activity, backend, store, romName))
            if (lastSync > 0) lines += activity.getString(R.string.cloud_last, fmt(lastSync))
            SyncMeta.lastDevice(activity, backend)?.let {
                lines += activity.getString(R.string.sync_last_device, it)
            }
        }
        backendLine(R.string.sync_backend_cloud, SyncState.BACKEND_CLOUD, CloudSync.lastSync(activity))
        lines += ""
        backendLine(R.string.sync_backend_nas, SyncState.BACKEND_NAS, NasSync.lastSync(activity))
        lines += ""
        backendLine(R.string.sync_backend_folder, SyncState.BACKEND_FOLDER, FolderSync.lastSync(activity))
        PadDialog(activity)
            .setTitle(R.string.sync_state_title)
            .setMessage(lines.joinToString("\n"))
            .setPositiveButton(android.R.string.ok, null)
            // ゲームごとの手動の上げ下げ（項目32）
            .setNegativeButton(R.string.sync_pull_now) { _, _ -> syncGameNow(activity, store, romName, upload = false) }
            .setNeutralButton(R.string.sync_push_now) { _, _ -> syncGameNow(activity, store, romName, upload = true) }
            .show()
    }

    /**
     * このゲームのデータを、使える同期先すべてへ手動で上げる／下げる（項目32）。
     * 同期から外されたゲーム（項目7）は対象外。結果は件数で知らせる。
     * 上書き保護（項目22）のファイルは、下げでも各同期先の側で守られる。
     */
    private fun syncGameNow(activity: Activity, store: RomStore, romName: String, upload: Boolean) {
        if (SyncState.isExcludedGame(activity, store, romName)) {
            Toast.makeText(activity, R.string.sync_state_excluded, Toast.LENGTH_LONG).show()
            return
        }
        Toast.makeText(activity, R.string.cloud_syncing, Toast.LENGTH_SHORT).show()
        var total = 0
        var ran = 0
        var attempted = 0
        var failed = false
        fun finish() {
            if (activity.isFinishing || activity.isDestroyed) return
            val msg = when {
                attempted == 0 || (failed && total == 0) -> R.string.sync_game_sync_failed
                total == 0 -> R.string.sync_game_sync_none
                upload -> R.string.sync_game_push_done
                else -> R.string.sync_game_pull_done
            }
            Toast.makeText(activity, msg, Toast.LENGTH_LONG).show()
        }
        fun step(done: () -> Unit) {
            // 使える同期先を順に回す（クラウド→NAS→フォルダ）
            when (ran) {
                0 -> {
                    ran++
                    if (CloudSync.isSignedIn(activity)) {
                        attempted++
                        CloudSync.syncGameNow(activity, store, romName, upload) { n ->
                            if (n < 0) failed = true else total += n
                            step(done)
                        }
                    } else step(done)
                }
                1 -> {
                    ran++
                    if (NasSync.isConfigured(activity)) {
                        attempted++
                        NasSync.syncGameNow(activity, store, romName, upload) { n ->
                            if (n < 0) failed = true else total += n
                            step(done)
                        }
                    } else step(done)
                }
                2 -> {
                    ran++
                    if (FolderSync.isConfigured(activity)) {
                        attempted++
                        FolderSync.syncGameNow(activity, store, romName, upload) { n ->
                            if (n < 0) failed = true else total += n
                            step(done)
                        }
                    } else step(done)
                }
                else -> done()
            }
        }
        step { finish() }
    }

    // ---- セーブの共有（項目40。クラウドだけ） ----

    /**
     * 共有の入口（設定のクラウド節から）。端末にセーブのあるゲームを選ばせ、
     * そのゲームのセーブの共有画面へ進む。NAS・フォルダには共有リンクの
     * 仕組みが無いので、入口はクラウド節だけに置く。個別メニューの同期状態
     * ダイアログはボタン3つ（閉じる・下げる・上げる）で埋まっているため、
     * ここには足さない。
     */
    fun showCloudSharePicker(activity: Activity, store: RomStore) {
        val games = store.listRoms().filter { store.saveFile(it.name).isFile }
        if (games.isEmpty()) {
            PadDialog(activity)
                .setTitle(R.string.sync_share_title)
                .setMessage(R.string.sync_share_empty)
                .setPositiveButton(android.R.string.ok, null)
                .show()
            return
        }
        val labels = games.map { e ->
            val t = store.title(e.name)
            if (t.isNotEmpty()) t else e.name
        }.toTypedArray()
        PadDialog(activity)
            .setTitle(R.string.sync_share_title)
            .setItems(labels) { _, which -> showCloudShare(activity, store, games[which].name) }
            .setNegativeButton(android.R.string.cancel, null)
            .show()
    }

    private fun showCloudShare(activity: Activity, store: RomStore, romName: String) {
        val save = store.saveFile(romName)
        if (!save.isFile) {
            Toast.makeText(activity, R.string.sync_share_no_save, Toast.LENGTH_LONG).show()
            return
        }
        val title = store.title(romName).ifEmpty { romName }
        Toast.makeText(activity, R.string.cloud_syncing, Toast.LENGTH_SHORT).show()
        CloudSync.shareStatus(activity, save.name) { outcome, status ->
            if (activity.isFinishing || activity.isDestroyed) return@shareStatus
            when (outcome) {
                CloudSync.ShareOutcome.NEED_CONSENT -> showShareConsent(activity)
                CloudSync.ShareOutcome.FAILED ->
                    Toast.makeText(activity, R.string.sync_share_failed, Toast.LENGTH_LONG).show()
                CloudSync.ShareOutcome.DONE -> {
                    val link = status?.link
                    if (status?.shared == true && !link.isNullOrEmpty()) showShareLink(activity, title, save, link)
                    else showShareStart(activity, title, save)
                }
            }
        }
    }

    /** 許可が足りないときの案内（サインインし直すと、足りない許可の画面が出る） */
    private fun showShareConsent(activity: Activity) {
        PadDialog(activity)
            .setTitle(R.string.sync_share_title)
            .setMessage(R.string.sync_share_need_consent)
            .setPositiveButton(android.R.string.ok, null)
            .show()
    }

    /** まだ共有していないときの確認。押すとコピーを置いてリンクを取る */
    private fun showShareStart(activity: Activity, title: String, save: java.io.File) {
        PadDialog(activity)
            .setTitle(R.string.sync_share_title)
            .setMessage(activity.getString(R.string.sync_share_explain, title))
            .setPositiveButton(R.string.sync_share_action) { _, _ -> doShare(activity, title, save) }
            .setNegativeButton(android.R.string.cancel, null)
            .show()
    }

    /** 共有する（既に共有中なら、コピーを最新のセーブで差し替える＝更新） */
    private fun doShare(activity: Activity, title: String, save: java.io.File) {
        Toast.makeText(activity, R.string.cloud_syncing, Toast.LENGTH_SHORT).show()
        CloudSync.shareSave(activity, save) { outcome, link ->
            if (activity.isFinishing || activity.isDestroyed) return@shareSave
            when {
                outcome == CloudSync.ShareOutcome.NEED_CONSENT -> showShareConsent(activity)
                outcome == CloudSync.ShareOutcome.DONE && !link.isNullOrEmpty() ->
                    showShareLink(activity, title, save, link)
                else -> Toast.makeText(activity, R.string.sync_share_failed, Toast.LENGTH_LONG).show()
            }
        }
    }

    /** 共有中の画面：リンクの表示と、コピー・送信・更新・やめる の4操作 */
    private fun showShareLink(activity: Activity, title: String, save: java.io.File, link: String) {
        val items = arrayOf(
            activity.getString(R.string.sync_share_copy),
            activity.getString(R.string.sync_share_send),
            activity.getString(R.string.sync_share_refresh),
            activity.getString(R.string.sync_share_revoke)
        )
        PadDialog(activity)
            .setTitle(R.string.sync_share_title)
            .setMessage(activity.getString(R.string.sync_share_shared_message, title, link))
            .setItems(items) { _, which ->
                when (which) {
                    0 -> {
                        val cm = activity.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                        cm.setPrimaryClip(ClipData.newPlainText(title, link))
                        Toast.makeText(activity, R.string.sync_share_copied, Toast.LENGTH_SHORT).show()
                    }
                    1 -> {
                        val send = Intent(Intent.ACTION_SEND)
                            .setType("text/plain")
                            .putExtra(Intent.EXTRA_TEXT, link)
                        activity.startActivity(Intent.createChooser(send, activity.getString(R.string.sync_share_send)))
                    }
                    2 -> doShare(activity, title, save)
                    3 -> {
                        PadDialog(activity)
                            .setTitle(R.string.sync_share_title)
                            .setMessage(activity.getString(R.string.sync_share_revoke_confirm, title))
                            .setPositiveButton(R.string.sync_share_revoke) { _, _ ->
                                CloudSync.revokeShare(activity, save.name) { outcome ->
                                    if (activity.isFinishing || activity.isDestroyed) return@revokeShare
                                    Toast.makeText(activity,
                                        if (outcome == CloudSync.ShareOutcome.DONE) R.string.sync_share_revoked
                                        else R.string.sync_share_failed,
                                        Toast.LENGTH_LONG).show()
                                }
                            }
                            .setNegativeButton(android.R.string.cancel, null)
                            .show()
                    }
                }
            }
            .setNegativeButton(android.R.string.cancel, null)
            .show()
    }

    // ---- 同期先を見る（項目30） ----

    /** 同期先のファイル 1 件分（表示用に3つの同期先で共通化した形） */
    data class BrowseEntry(val folder: String, val name: String, val modified: Long, val size: Long)

    private interface BrowseSource {
        fun files(cb: (List<BrowseEntry>?) -> Unit)
        fun delete(folder: String, name: String, cb: (Boolean) -> Unit)
    }

    private fun cloudBrowseSource(context: Context): BrowseSource = object : BrowseSource {
        override fun files(cb: (List<BrowseEntry>?) -> Unit) =
            CloudSync.browseFiles(context) { l -> cb(l?.map { BrowseEntry(it.folder, it.name, it.modified, it.size) }) }
        override fun delete(folder: String, name: String, cb: (Boolean) -> Unit) =
            CloudSync.browseDelete(context, folder, name, cb)
    }

    private fun nasBrowseSource(context: Context): BrowseSource = object : BrowseSource {
        override fun files(cb: (List<BrowseEntry>?) -> Unit) =
            NasSync.browseFiles(context) { l -> cb(l?.map { BrowseEntry(it.folder, it.name, it.modified, it.size) }) }
        override fun delete(folder: String, name: String, cb: (Boolean) -> Unit) =
            NasSync.browseDelete(context, folder, name, cb)
    }

    private fun folderBrowseSource(context: Context): BrowseSource = object : BrowseSource {
        override fun files(cb: (List<BrowseEntry>?) -> Unit) =
            FolderSync.browseFiles(context) { l -> cb(l?.map { BrowseEntry(it.folder, it.name, it.modified, it.size) }) }
        override fun delete(folder: String, name: String, cb: (Boolean) -> Unit) =
            FolderSync.browseDelete(context, folder, name, cb)
    }

    fun showCloudBrowse(activity: Activity, store: RomStore) = showBrowse(activity, store, cloudBrowseSource(activity))
    fun showNasBrowse(activity: Activity, store: RomStore) = showBrowse(activity, store, nasBrowseSource(activity))
    fun showFolderBrowse(activity: Activity, store: RomStore) = showBrowse(activity, store, folderBrowseSource(activity))

    /** ファイルがどのゲームのものか（表示用のゲーム名。どのゲームでもなければ null） */
    private fun gameLabel(context: Context, store: RomStore, folder: String, name: String): String? {
        for (e in store.listRoms()) {
            val ex = SyncState.Exclusion(store.saveKey(e.name), GameConfig.gamePrefsName(store, e.name))
            if (SyncState.belongsToGame(folder, name, ex)) {
                val title = store.title(e.name)
                return if (title.isNotEmpty()) title else e.name
            }
        }
        return null
    }

    private fun showBrowse(activity: Activity, store: RomStore, src: BrowseSource) {
        val folders = SyncState.FOLDERS
        PadDialog(activity)
            .setTitle(R.string.sync_browse_title)
            .setItems(folders.map { categoryLabel(activity, it) }.toTypedArray()) { _, which ->
                pickBrowseFile(activity, store, src, folders[which])
            }
            .setNegativeButton(android.R.string.cancel, null)
            .show()
    }

    private fun pickBrowseFile(activity: Activity, store: RomStore, src: BrowseSource, folder: String) {
        Toast.makeText(activity, R.string.sync_history_loading, Toast.LENGTH_SHORT).show()
        src.files { all ->
            if (activity.isFinishing || activity.isDestroyed) return@files
            when {
                all == null -> Toast.makeText(activity, R.string.sync_browse_failed, Toast.LENGTH_LONG).show()
                else -> {
                    val inFolder = all.filter { it.folder == folder && !SyncMeta.isBlockMap(it.name) && !SyncMeta.isSidecar(it.name) }
                    if (inFolder.isEmpty()) {
                        PadDialog(activity)
                            .setTitle(R.string.sync_browse_title)
                            .setMessage(R.string.sync_browse_empty)
                            .setPositiveButton(android.R.string.ok, null)
                            .show()
                        return@files
                    }
                    // ゲームごとにまとめて並べる（ゲーム名 → ファイル名の順）
                    val sorted = inFolder.sortedWith(compareBy(
                        { gameLabel(activity, store, folder, it.name) ?: "￿" },
                        { it.name }
                    ))
                    val labels = sorted.map { e ->
                        val g = gameLabel(activity, store, folder, e.name)
                        val base = if (g != null) "$g — ${e.name}" else "${activity.getString(R.string.sync_browse_other)} — ${e.name}"
                        if (e.size >= 0) base + " (" + android.text.format.Formatter.formatShortFileSize(activity, e.size) + ")"
                        else base
                    }
                    PadDialog(activity)
                        .setTitle(R.string.sync_browse_title)
                        .setItems(labels.toTypedArray()) { _, which ->
                            val e = sorted[which]
                            PadDialog(activity)
                                .setTitle(R.string.sync_browse_title)
                                .setMessage(activity.getString(R.string.sync_browse_delete_confirm, e.name))
                                .setPositiveButton(R.string.sync_browse_delete) { _, _ ->
                                    src.delete(e.folder, e.name) { ok ->
                                        if (!activity.isFinishing) {
                                            Toast.makeText(activity,
                                                if (ok) R.string.sync_browse_deleted else R.string.sync_browse_delete_failed,
                                                Toast.LENGTH_LONG).show()
                                        }
                                    }
                                }
                                .setNegativeButton(android.R.string.cancel, null)
                                .show()
                        }
                        .setNegativeButton(android.R.string.cancel, null)
                        .show()
                }
            }
        }
    }

    // ---- 端末の一覧と整理（項目31） ----

    fun showCloudDevices(activity: Activity) = showDevices(activity, SyncState.BACKEND_CLOUD) { device, cb ->
        CloudSync.deleteDeviceHistory(activity, device, cb)
    }

    fun showNasDevices(activity: Activity) = showDevices(activity, SyncState.BACKEND_NAS) { device, cb ->
        NasSync.deleteDeviceHistory(activity, device, cb)
    }

    fun showFolderDevices(activity: Activity) = showDevices(activity, SyncState.BACKEND_FOLDER) { device, cb ->
        FolderSync.deleteDeviceHistory(activity, device, cb)
    }

    /**
     * 同期したことのある端末の一覧（根拠は SyncMeta の控え）。
     * 選んだ端末について、その端末が関わった版の履歴の整理を聞く。
     */
    private fun showDevices(activity: Activity, provider: String, cleanup: (String, (Int) -> Unit) -> Unit) {
        val devices = SyncMeta.knownDevices(activity, provider)
        if (devices.isEmpty()) {
            PadDialog(activity)
                .setTitle(R.string.sync_devices_title)
                .setMessage(R.string.sync_devices_empty)
                .setPositiveButton(android.R.string.ok, null)
                .show()
            return
        }
        val own = SyncMeta.deviceName(activity)
        val labels = devices.map { d ->
            if (d == own) d + " (" + activity.getString(R.string.sync_devices_this) + ")" else d
        }
        PadDialog(activity)
            .setTitle(R.string.sync_devices_title)
            .setItems(labels.toTypedArray()) { _, which ->
                val device = devices[which]
                PadDialog(activity)
                    .setTitle(R.string.sync_devices_title)
                    .setMessage(activity.getString(R.string.sync_devices_cleanup_confirm, device))
                    .setPositiveButton(R.string.sync_browse_delete) { _, _ ->
                        cleanup(device) { count ->
                            if (activity.isFinishing || activity.isDestroyed) return@cleanup
                            val msg = when {
                                count < 0 -> R.string.sync_devices_failed
                                count == 0 -> R.string.sync_devices_cleanup_none
                                else -> null
                            }
                            if (msg != null) Toast.makeText(activity, msg, Toast.LENGTH_LONG).show()
                            else Toast.makeText(activity, activity.getString(R.string.sync_devices_cleanup_done, count), Toast.LENGTH_LONG).show()
                        }
                    }
                    .setNegativeButton(android.R.string.cancel, null)
                    .show()
            }
            .setNegativeButton(android.R.string.cancel, null)
            .show()
    }
}
