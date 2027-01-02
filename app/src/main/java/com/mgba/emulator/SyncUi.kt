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
            else -> R.string.sync_cat_settings
        })

    // ---- 競合の選択ポップアップ ----

    private val presenting = AtomicBoolean(false)

    /** 未解決の競合があれば、1 件ずつ選択ポップアップを出す（二重表示はしない） */
    fun presentConflictsIfAny(activity: Activity) {
        if (activity.isFinishing || activity.isDestroyed) return
        if (!presenting.compareAndSet(false, true)) return
        // その同期先から外されたゲームの控えは出さない（外した後に残った控えを
        // 選ばせても、その同期先では解決できないため）
        val list = SyncState.allConflicts(activity).filterNot { c ->
            if (c.folder == SyncExtra.FOLDER_PLUGINS) {
                SyncExtra.isExcludedPlugin(activity, c.backend, c.name)
            } else {
                SyncState.exclusions(activity).any {
                    it.blocks(c.backend) && SyncState.belongsToGame(c.folder, c.name, it)
                }
            }
        }
        if (list.isEmpty()) {
            presenting.set(false)
            return
        }
        showConflict(activity, list, 0)
    }

    /** 競合 1 件の同期先の表示名（フォルダ同期先は、どのフォルダかまで付ける） */
    fun conflictDestinationLabel(context: Context, backend: String): String =
        if (FolderSync.isFolderBackend(backend)) {
            context.getString(R.string.sync_backend_folder) +
                FolderSync.backendDisplayName(context, backend)?.let { "（$it）" }.orEmpty()
        } else context.getString(
            when (backend) {
                SyncState.BACKEND_NAS -> R.string.sync_backend_nas
                else -> R.string.sync_backend_cloud
            })

    private fun sizeSuffix(context: Context, size: Long): String =
        if (size >= 0) " · " + android.text.format.Formatter.formatShortFileSize(context, size) else ""

    /**
     * 競合ポップアップの本文：同期先と分類、両側の端末名・日時・大きさを並べ、
     * 選ぶ前に見比べられるようにする（項目：競合の比較表示）。
     * 大きさの分からない古い記録では、その側の大きさだけ省く。
     */
    fun conflictMessage(context: Context, c: SyncState.Conflict): String {
        val msg = StringBuilder()
        msg.append(context.getString(R.string.sync_conflict_message, c.name))
        msg.append("\n\n")
        msg.append(context.getString(R.string.sync_conflict_where,
            conflictDestinationLabel(context, c.backend), categoryLabel(context, c.folder)))
        msg.append("\n")
        msg.append(context.getString(R.string.sync_conflict_local_device,
            SyncMeta.deviceName(context), fmt(c.localTime)) + sizeSuffix(context, c.localSize))
        msg.append("\n")
        val remote = if (c.device != null) {
            context.getString(R.string.sync_conflict_remote_device, c.device, fmt(c.remoteTime))
        } else {
            context.getString(R.string.sync_conflict_remote, fmt(c.remoteTime))
        }
        msg.append(remote + sizeSuffix(context, c.remoteSize))
        return msg.toString()
    }

    private fun showConflict(activity: Activity, list: List<SyncState.Conflict>, index: Int) {
        if (index >= list.size || activity.isFinishing || activity.isDestroyed) {
            presenting.set(false)
            return
        }
        val c = list[index]
        val msg = conflictMessage(activity, c)
        PadDialog(activity)
            .setTitle(R.string.sync_conflict_title)
            .setMessage(msg)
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
        when {
            c.backend == SyncState.BACKEND_CLOUD -> CloudSync.resolveConflict(activity, c, keepLocal, done)
            FolderSync.isFolderBackend(c.backend) -> FolderSync.resolveConflict(activity, c, keepLocal, done)
            else -> NasSync.resolveConflict(activity, c, keepLocal, done)
        }
    }

    // ---- 名前変更の候補の選択ポップアップ（項目3） ----

    private val renameChoicePresenting = AtomicBoolean(false)
    private val renameChoiceExecutor = java.util.concurrent.Executors.newSingleThreadExecutor()

    /**
     * 自動で決められなかった名前変更（以前の名前の候補が複数）があれば、
     * 1 件ずつ候補を出して選んでもらう（二重表示はしない）。
     * 候補の組は同期の裏の糸が控えたもので、ここでは現在の ROM 一覧と
     * 照らして、まだ意味のある組（新しい名前があり、候補が消えたまま）だけ出す。
     */
    fun presentRenameChoicesIfAny(activity: Activity) {
        if (activity.isFinishing || activity.isDestroyed) return
        if (!renameChoicePresenting.compareAndSet(false, true)) return
        val current = runCatching { RomStore(activity).listRoms().map { it.name } }
            .getOrDefault(emptyList())
        val list = SyncRename.pendingChoices(activity).mapNotNull { choice ->
            if (choice.newRomName !in current) return@mapNotNull null
            val alive = choice.candidates.filter { it !in current }
            if (alive.size < 2) null else choice.copy(candidates = alive)
        }
        if (list.isEmpty()) {
            renameChoicePresenting.set(false)
            return
        }
        showRenameChoice(activity, list, 0)
    }

    private fun showRenameChoice(activity: Activity, list: List<SyncRename.PendingChoice>, index: Int) {
        if (index >= list.size || activity.isFinishing || activity.isDestroyed) {
            renameChoicePresenting.set(false)
            return
        }
        val choice = list[index]
        val items = choice.candidates + activity.getString(R.string.sync_rename_choice_none)
        PadDialog(activity)
            .setTitle(R.string.sync_rename_choice_title)
            .setMessage(activity.getString(R.string.sync_rename_choice_message, choice.newRomName))
            .setItems(items.toTypedArray()) { _, which ->
                val app = activity.applicationContext
                when {
                    which < choice.candidates.size -> {
                        // 付け替えは重い処理なので裏の糸で行う
                        val chosen = choice.candidates[which]
                        renameChoiceExecutor.execute {
                            runCatching { SyncRename.applyChosenRename(app, choice, chosen) }
                        }
                    }
                    else -> SyncRename.declineChoice(app, choice)
                }
                showRenameChoice(activity, list, index + 1)
            }
            .setNegativeButton(R.string.sync_conflict_later) { _, _ -> showRenameChoice(activity, list, index + 1) }
            .setOnCancelListener { renameChoicePresenting.set(false) }
            .show()
    }

    // ---- 同期失敗のお知らせ ----

    private val failurePresenting = AtomicBoolean(false)

    /**
     * まだ知らせていない同期の失敗があれば、理由つきのダイアログで知らせる。
     * トーストはすぐ消えて理由も載らないため使わず、閉じるまで残るダイアログにし、
     * 失敗した同期先・日時・理由（記録に残した符号と生の詳細を言葉に直したもの）を出す。
     * 見た印はダイアログが閉じられたときに、そのバックエンド分だけ・出した
     * 失敗の時刻で付けるので、同じ失敗は 2 度出ず、他の同期先の失敗や表示中に
     * 来た新しい失敗が消えることもない。
     */
    fun presentFailureIfAny(activity: Activity) {
        if (activity.isFinishing || activity.isDestroyed) return
        if (!failurePresenting.compareAndSet(false, true)) return
        val pending = SyncLog.pendingFailure(activity)
        if (pending == null) {
            failurePresenting.set(false)
            return
        }
        // 容量不足は、要る量・空きが同じ間は繰り返し知らせない（直すには
        // 利用者が容量を空けるしかなく、起動のたびに出すと煩いだけのため）。
        // 量が変わったら再び知らせる
        if (SyncLog.reasonCode(pending.entry.reason) == SyncLog.REASON_SPACE) {
            val block = SyncState.spaceBlock(activity, pending.backend)
            if (block != null && SyncLog.spaceNoticeAlreadyShown(activity, pending.backend, block.needed, block.free)) {
                SyncLog.markFailureSeen(activity, pending.backend, pending.entry.time)
                failurePresenting.set(false)
                return
            }
            if (block != null) SyncLog.noteSpaceNoticeShown(activity, pending.backend, block.needed, block.free)
        }
        // フォルダの同期先は、どのフォルダで失敗したかまで出す（複数登録に対応）
        val backendLabel = if (FolderSync.isFolderBackend(pending.backend)) {
            activity.getString(R.string.sync_backend_folder) +
                FolderSync.backendDisplayName(activity, pending.backend)?.let { "（$it）" }.orEmpty()
        } else activity.getString(
            when (pending.backend) {
                SyncState.BACKEND_NAS -> R.string.sync_backend_nas
                else -> R.string.sync_backend_cloud
            })
        var msg = activity.getString(R.string.sync_failure_message, backendLabel, fmt(pending.entry.time)) +
            "\n\n" + failureReasonText(activity, pending.entry.reason)
        // 直し方が分かっている失敗には、その案内も添える（項目：失敗の表示に直し方）
        val guidance = failureGuidance(pending.backend, pending.entry.reason)
        if (guidance != null) msg += "\n\n" + activity.getString(guidance.textRes)
        val dialog = PadDialog(activity)
            .setTitle(R.string.sync_status_failed)
            .setMessage(msg)
            .setPositiveButton(android.R.string.ok) { _, _ -> failurePresenting.set(false) }
            .setOnCancelListener { failurePresenting.set(false) }
            // 見た印は、出す前ではなく実際に閉じられたときに、そのバックエンド
            // 分だけ・出した失敗の時刻で付ける（開いている間に来た新しい失敗や、
            // 他の同期先の失敗まで見たことにしないため）
            .setOnDismissListener {
                SyncLog.markFailureSeen(activity, pending.backend, pending.entry.time)
                failurePresenting.set(false)
            }
        // 直す場所が設定の中にある失敗は、その分類の設定をそのまま開けるようにする
        if (guidance?.screenKey != null) {
            dialog.setNegativeButton(R.string.sync_fix_open_settings) { _, _ ->
                failurePresenting.set(false)
                SettingsActivity.openScreen(activity, guidance.screenKey)
            }
        }
        dialog.show()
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
        // 失敗の窓が出ている間は成功を次の機会に回す
        if (failurePresenting.get()) return
        if (SyncLog.pendingFailure(activity) != null) return
        if (!successPresenting.compareAndSet(false, true)) return
        val pending = SyncLog.pendingSuccess(activity)
        if (pending == null) {
            successPresenting.set(false)
            return
        }
        // フォルダの同期先は、どのフォルダかまで出す（失敗のお知らせと同じ）
        val backendLabel = if (FolderSync.isFolderBackend(pending.backend)) {
            activity.getString(R.string.sync_backend_folder) +
                FolderSync.backendDisplayName(activity, pending.backend)?.let { "（$it）" }.orEmpty()
        } else activity.getString(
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
            // 見た印は失敗と同じく、閉じられたときにそのバックエンド分だけ付ける
            .setOnDismissListener {
                SyncLog.markSuccessSeen(activity, pending.backend, pending.entry.time)
                successPresenting.set(false)
            }
            .show()
    }

    // ---- 初回同期の設定（同期するものを選ぶページ） ----

    private val firstSetupPresenting = AtomicBoolean(false)

    /** 初回設定のページで OK が押されたときに続ける処理（ページを開いた側で持つ） */
    private var firstSetupContinuation: (() -> Unit)? = null

    /**
     * 初回のままの同期先があれば、設定ページを開く（ライブラリ表示時用）。
     * 開いたら true（他のお知らせは次の機会に回す）。OK のたびにその同期先の
     * 初回同期を始め、終わったら残りの初回分も続けて開く。やめた場合は
     * その同期先は初回のまま残り、次の表示でまた開く。
     */
    fun presentFirstSetupIfAny(activity: Activity): Boolean {
        if (activity.isFinishing || activity.isDestroyed) return false
        val app = activity.applicationContext
        val backend = when {
            CloudSync.isSignedIn(app) && SyncFirstSetup.isPending(app, SyncState.BACKEND_CLOUD) ->
                SyncState.BACKEND_CLOUD
            NasSync.isConfigured(app) && SyncFirstSetup.isPending(app, SyncState.BACKEND_NAS) ->
                SyncState.BACKEND_NAS
            FolderSync.isConfigured(app) && SyncFirstSetup.pendingFolderBackends(app).isNotEmpty() ->
                SyncState.BACKEND_FOLDER
            else -> return false
        }
        if (!firstSetupPresenting.compareAndSet(false, true)) return true
        openFirstSetupPage(activity, backend) {
            syncNow(activity, backend) { presentFirstSetupIfAny(activity) }
        }
        return true
    }

    /**
     * 手動同期の前に初回設定が要る場合はページを開き、OK されたら [onProceed] を
     * 呼ぶ。ページを開いたら true（呼び出し側は同期を始めない）。やめた場合は
     * 何もしない（次回も初回のまま）。
     */
    fun presentFirstSetupIfNeeded(activity: Activity, backend: String, onProceed: () -> Unit): Boolean {
        if (activity.isFinishing || activity.isDestroyed) return false
        val app = activity.applicationContext
        val needed = if (FolderSync.isFolderBackend(backend)) {
            SyncFirstSetup.pendingFolderBackends(app).isNotEmpty()
        } else {
            SyncFirstSetup.isPending(app, backend)
        }
        if (!needed) return false
        if (!firstSetupPresenting.compareAndSet(false, true)) return true
        openFirstSetupPage(activity, backend, onProceed)
        return true
    }

    /** 初回設定のページ（SyncFirstSetupActivity）を開き、OK 時の続きを預かる */
    private fun openFirstSetupPage(activity: Activity, backend: String, onOk: () -> Unit) {
        firstSetupContinuation = onOk
        val launched = runCatching {
            activity.startActivity(SyncFirstSetupActivity.intent(activity, backend))
        }.isSuccess
        if (!launched) {
            // 開けなかった場合は預かりを解く（その同期先は初回のまま残り、
            // 次の機会にまた開く。呼び出し側へは開いた扱いで返す）
            firstSetupContinuation = null
            firstSetupPresenting.set(false)
        }
    }

    /**
     * 初回設定のページが閉じたときの受け口（SyncFirstSetupActivity から呼ばれる）。
     * OK で閉じた場合だけ、預かった続き（最初の同期）を呼ぶ。
     */
    fun onFirstSetupPageClosed(ok: Boolean) {
        val cont = firstSetupContinuation
        firstSetupContinuation = null
        firstSetupPresenting.set(false)
        if (ok) cont?.invoke()
    }

    // ---- モバイル通信（携帯回線）の警告 ----

    /**
     * モバイル通信のときだけ警告ダイアログを出し、「このまま同期する」が
     * 選ばれたときだけ [onProceed] を呼ぶ。モバイル通信でなければ即座に呼ぶ。
     * 判定できないときも安全側として警告を出す。画面が終わりかけている、
     * またはダイアログ表示に失敗したときは [onProceed] を呼ばない
     * （その回の同期は行わず、同期済みの印や状態も付けない）。
     */
    fun confirmMobileIfNeeded(activity: Activity, onProceed: () -> Unit) {
        if (activity.isFinishing || activity.isDestroyed) return
        if (SyncMeta.cellularState(activity) == false) {
            onProceed()
            return
        }
        val shown = runCatching {
            PadDialog(activity)
                .setMessage(R.string.sync_mobile_warn_message)
                .setPositiveButton(R.string.sync_mobile_warn_continue) { _, _ -> onProceed() }
                .setNegativeButton(R.string.sync_mobile_warn_stop, null)
                .show()
        }.isSuccess
        if (!shown) {
            // 安全側：警告を出せなかったときは同期を始めない
            return
        }
    }

    private val mobilePendingPresenting = AtomicBoolean(false)

    /**
     * 自動同期がモバイル通信のため確認待ちにしている同期先があれば、
     * 1 件ずつ警告ダイアログを出す。「このまま同期する」でその同期先の
     * 自動同期を始め、「やめる」では印を消すだけにする（同期済みの印や
     * 状態は付けないので、次回起動時にまた聞く）。呼び出し側は、棚表示中
     * など前面に出してよいタイミングでないときは呼ばないこと。
     */
    fun presentPendingMobileWarnings(activity: Activity) {
        if (activity.isFinishing || activity.isDestroyed) return
        if (!mobilePendingPresenting.compareAndSet(false, true)) return
        val list = SyncMeta.mobilePendingBackends(activity)
        if (list.isEmpty()) {
            mobilePendingPresenting.set(false)
            return
        }
        // 印が立った時点ではモバイル通信でも、提示の時点では Wi-Fi 等に
        // 切り替わっていることがある。その場合は警告を出さず（Wi-Fi のときは
        // 警告を出さない決まり）、印を消して見送った自動同期をそのまま始める
        if (SyncMeta.cellularState(activity) == false) {
            for (backend in list) {
                SyncMeta.clearMobilePending(activity, backend)
                startPendingMobileSync(activity, backend)
            }
            mobilePendingPresenting.set(false)
            return
        }
        showPendingMobileWarning(activity, list, 0)
    }

    private fun showPendingMobileWarning(activity: Activity, list: List<String>, index: Int) {
        if (index >= list.size || activity.isFinishing || activity.isDestroyed) {
            mobilePendingPresenting.set(false)
            return
        }
        val backend = list[index]
        val shown = runCatching {
            PadDialog(activity)
                .setMessage(R.string.sync_mobile_warn_message)
                .setPositiveButton(R.string.sync_mobile_warn_continue) { _, _ ->
                    SyncMeta.clearMobilePending(activity, backend)
                    startPendingMobileSync(activity, backend)
                    showPendingMobileWarning(activity, list, index + 1)
                }
                .setNegativeButton(R.string.sync_mobile_warn_stop) { _, _ ->
                    SyncMeta.clearMobilePending(activity, backend)
                    showPendingMobileWarning(activity, list, index + 1)
                }
                .setOnCancelListener {
                    SyncMeta.clearMobilePending(activity, backend)
                    showPendingMobileWarning(activity, list, index + 1)
                }
                .show()
        }.isSuccess
        if (!shown) {
            // 安全側：警告を出せなかったときは印を残したまま同期しない
            // （次の前面化の機会にまた出す）
            mobilePendingPresenting.set(false)
        }
    }

    /** 確認待ちで承認された自動同期を、自動扱い（manual = false）で始める */
    private fun startPendingMobileSync(activity: Activity, backend: String) {
        val app = activity.applicationContext
        runCatching {
            when (backend) {
                SyncState.BACKEND_CLOUD -> CloudSync.syncNow(app, manual = false)
                SyncState.BACKEND_NAS -> NasSync.syncNow(app, manual = false)
                else -> FolderSync.syncNow(app, manual = false)
            }
        }
    }

    // ---- ライブラリの下画面パネルからの手動同期 ----

    /**
     * 同期先 1 つの手動同期を、設定画面の「いますぐ同期」と同じエンジンで走らせる
     * （ライブラリの下画面パネルの同期ボード用。エンジンもお知らせも、こちらに
     * 別の実装は持たない）。準備ができていない同期先は、設定画面と同じ文言の
     * トーストで知らせる。走り終わったら、競合・失敗・成功のお知らせを
     * ライブラリと同じ関数（presentConflictsIfAny / presentFailureIfAny /
     * presentSuccessIfAny）で出し、最後に onDone（パネルの作り直し用）を呼ぶ。
     * 設定画面のクラウド同期にある「許可の画面が要るときの取り直し」は、
     * 設定画面側の受け口（ActivityResultLauncher）でしか完結しないため、
     * ここでは扱わない（失敗のお知らせには理由として残る）。
     */
    fun syncNow(activity: Activity, backend: String, mayPresent: () -> Boolean = { true }, onDone: () -> Unit) {
        // モバイル通信（携帯回線）のときは、警告で確認してから始める
        confirmMobileIfNeeded(activity) { syncNowAfterMobileCheck(activity, backend, mayPresent, onDone) }
    }

    private fun syncNowAfterMobileCheck(activity: Activity, backend: String, mayPresent: () -> Boolean = { true }, onDone: () -> Unit) {
        // 初回の同期先は、先に同期するものを選んでもらう（OK されたら続けて同期する）
        if (presentFirstSetupIfNeeded(activity, backend) { syncNowAfterMobileCheck(activity, backend, mayPresent, onDone) }) return
        val app = activity.applicationContext
        fun notices() {
            if (activity.isFinishing || activity.isDestroyed) return
            // 呼び出し側が「今は出すときでない」と言っている間は出さない
            // （ゲームの起動の途中など。記録は未表示のまま残り、次の前面化で出る）
            if (!mayPresent()) return
            presentConflictsIfAny(activity)
            presentRenameChoicesIfAny(activity)
            presentFailureIfAny(activity)
            presentSuccessIfAny(activity)
        }
        fun doneToast(ok: Boolean) {
            if (activity.isFinishing || activity.isDestroyed) return
            Toast.makeText(app, if (ok) R.string.cloud_done else R.string.cloud_failed,
                if (ok) Toast.LENGTH_SHORT else Toast.LENGTH_LONG).show()
        }
        when (backend) {
            SyncState.BACKEND_CLOUD -> {
                if (!CloudSync.isSignedIn(app)) {
                    Toast.makeText(app, R.string.cloud_need_signin, Toast.LENGTH_SHORT).show()
                    onDone()
                    return
                }
                Toast.makeText(app, R.string.cloud_syncing, Toast.LENGTH_SHORT).show()
                CloudSync.syncNow(app) { ok ->
                    doneToast(ok)
                    notices()
                    onDone()
                }
            }
            SyncState.BACKEND_NAS -> {
                if (!NasSync.isConfigured(app)) {
                    Toast.makeText(app, R.string.nas_need_config, Toast.LENGTH_SHORT).show()
                    onDone()
                    return
                }
                Toast.makeText(app, R.string.cloud_syncing, Toast.LENGTH_SHORT).show()
                NasSync.syncNow(app) { r ->
                    doneToast(r.ok)
                    notices()
                    onDone()
                }
            }
            else -> {
                if (!FolderSync.isConfigured(app)) {
                    Toast.makeText(app, R.string.folder_not_set, Toast.LENGTH_SHORT).show()
                    onDone()
                    return
                }
                Toast.makeText(app, R.string.cloud_syncing, Toast.LENGTH_SHORT).show()
                FolderSync.syncNow(app) { ok ->
                    doneToast(ok)
                    notices()
                    onDone()
                }
            }
        }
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
                SyncLog.REASON_TOKEN -> R.string.sync_fail_reason_token
                SyncLog.REASON_ACCOUNT_PENDING -> R.string.sync_fail_reason_accountpending
                SyncLog.REASON_SPACE -> R.string.sync_fail_reason_space
                SyncLog.REASON_NOT_CONFIGURED -> R.string.sync_fail_reason_notconfigured
                SyncLog.REASON_ERROR -> R.string.sync_fail_reason_error
                else -> R.string.sync_fail_reason_unknown
            })
        val raw = SyncLog.reasonRaw(reason)
        return if (raw.isEmpty()) phrase else "$phrase: $raw"
    }

    // ---- 失敗の直し方（項目：失敗の表示に直し方も出す） ----

    /** 設定の分類のキー（prefs_global.xml の画面キー。直す場所をそのまま開くために使う） */
    const val SCREEN_CLOUD = "scr_cloud"
    const val SCREEN_NAS = "scr_nas"
    const val SCREEN_FOLDER = "scr_folder"

    /**
     * 失敗の直し方 1 件分。[textRes] は案内の文、[screenKey] は直す場所の設定の
     * 分類（設定を開くボタンを出すときだけ。無ければ null）。
     */
    data class FailureGuidance(val textRes: Int, val screenKey: String?)

    /**
     * 失敗の理由の符号と同期先から、具体的な直し方を引く。
     * 直し方の無い理由（一部の失敗・汎用のエラー・理由なし）は null を返し、
     * 案内をでっち上げない。案内の文は同期先ごとに違うものだけ出し分ける。
     */
    fun failureGuidance(backend: String, reason: String): FailureGuidance? {
        val folder = FolderSync.isFolderBackend(backend)
        val nas = backend == SyncState.BACKEND_NAS
        return when (SyncLog.reasonCode(reason)) {
            SyncLog.REASON_NOT_SIGNED_IN ->
                FailureGuidance(R.string.sync_fix_notsignedin, SCREEN_CLOUD)
            SyncLog.REASON_ACCOUNT_PENDING ->
                FailureGuidance(R.string.sync_fix_accountpending, SCREEN_CLOUD)
            SyncLog.REASON_AUTH -> when {
                folder -> FailureGuidance(R.string.sync_fix_auth_folder, SCREEN_FOLDER)
                nas -> FailureGuidance(R.string.sync_fix_auth_nas, SCREEN_NAS)
                else -> FailureGuidance(R.string.sync_fix_auth_cloud, SCREEN_CLOUD)
            }
            SyncLog.REASON_UNREACHABLE -> when {
                folder -> FailureGuidance(R.string.sync_fix_unreachable_folder, SCREEN_FOLDER)
                nas -> FailureGuidance(R.string.sync_fix_unreachable_nas, SCREEN_NAS)
                // クラウドは届かない原因が端末のネットワーク側なので、開く設定は無い
                else -> FailureGuidance(R.string.sync_fix_unreachable_cloud, null)
            }
            SyncLog.REASON_NOT_FOUND -> when {
                folder -> FailureGuidance(R.string.sync_fix_notfound_folder, SCREEN_FOLDER)
                nas -> FailureGuidance(R.string.sync_fix_notfound_nas, SCREEN_NAS)
                else -> null // クラウドではこの符号は付かない
            }
            SyncLog.REASON_NOT_CONFIGURED -> FailureGuidance(
                R.string.sync_fix_notconfigured,
                when {
                    folder -> SCREEN_FOLDER
                    nas -> SCREEN_NAS
                    else -> SCREEN_CLOUD
                })
            SyncLog.REASON_SPACE ->
                FailureGuidance(R.string.sync_fix_space, null)
            else -> null
        }
    }

    /** 直し方の文だけ（記録の画面やパネルのような、ボタンを置けない表示用） */
    fun failureGuidanceText(context: Context, backend: String, reason: String): String? =
        failureGuidance(backend, reason)?.let { context.getString(it.textRes) }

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

    /** ゲームが同期する同期先すべてのバックエンド名（クラウド・NAS・フォルダ同期先） */
    private fun gameBackends(context: Context): List<String> =
        listOf(SyncState.BACKEND_CLOUD, SyncState.BACKEND_NAS) + FolderSync.destinationBackends(context)

    /** 個別メニューの項目名：そのゲームが同期する全同期先を通して一番進んでいない状態で代表させる */
    fun gameMenuLabel(context: Context, store: RomStore, romName: String): String {
        val states = gameBackends(context)
            .filterNot { SyncState.isExcludedFrom(context, it, store, romName) }
            .map { SyncState.gameState(context, it, store, romName) }
        val worst = states.minByOrNull { rank(it) } ?: SyncState.GameSync.NONE
        return context.getString(R.string.sync_state_title) + ": " + stateWord(context, worst)
    }

    /**
     * ゲームごとの同期の状態の詳細（バックエンドごと＋最終同期）。
     * [setBusy] は手動同期の間だけ呼び出し側へ知らせる（棚の上のメニューは、窓に
     * 焦点が戻ると自動で閉じるため、その間は閉じない印が要る。SaveDataUi の
     * setBusy と同じ受け口）。[onSyncFinished] は結果の通知を出したあとに呼ばれる
     * （棚の上のメニューが自分を閉じる用。一覧側は渡さない）
     */
    fun showGameState(activity: Activity, store: RomStore, romName: String,
                      setBusy: (Boolean) -> Unit = {}, onSyncFinished: () -> Unit = {}) {
        val lines = ArrayList<String>()
        val exclusion = SyncState.gameExclusion(activity, store, romName)
        if (exclusion != null) {
            lines += activity.getString(
                if (exclusion.blocked == null) R.string.sync_state_excluded else R.string.sync_state_partial)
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
        // 設定されていない同期先の状態行は出さない（同期していないのに
        // 「同期済み／なし」と並ぶと、設定したように見えてしまうため）
        var shownAny = false
        if (CloudSync.isSignedIn(activity)) {
            if (shownAny) lines += ""
            backendLine(R.string.sync_backend_cloud, SyncState.BACKEND_CLOUD, CloudSync.lastSync(activity))
            shownAny = true
        }
        if (NasSync.isConfigured(activity)) {
            if (shownAny) lines += ""
            backendLine(R.string.sync_backend_nas, SyncState.BACKEND_NAS, NasSync.lastSync(activity))
            shownAny = true
        }
        // フォルダの同期先は登録分すべて（場所つき）出す
        for (dest in FolderSync.destinations(activity)) {
            if (lines.isNotEmpty()) lines += ""
            lines += activity.getString(R.string.sync_backend_folder) + "（${dest.label}）: " +
                stateWord(activity, SyncState.gameState(activity, dest.backend, store, romName))
            SyncMeta.lastDevice(activity, dest.backend)?.let {
                lines += activity.getString(R.string.sync_last_device, it)
            }
        }
        PadDialog(activity)
            .setTitle(R.string.sync_state_title)
            .setMessage(lines.joinToString("\n"))
            .setPositiveButton(android.R.string.ok, null)
            // ゲームごとの手動の上げ下げ（項目32）
            .setNegativeButton(R.string.sync_pull_now) { _, _ -> syncGameNow(activity, store, romName, upload = false, setBusy, onSyncFinished) }
            .setNeutralButton(R.string.sync_push_now) { _, _ -> syncGameNow(activity, store, romName, upload = true, setBusy, onSyncFinished) }
            .show()
    }

    /**
     * このゲームのデータを、使える同期先すべてへ手動で上げる／下げる（項目32）。
     * すべての同期先から外されたゲームは対象外。一部の同期先から外された
     * ゲームは、残りの同期先だけを回る。結果は件数で知らせる。
     * 上書き保護（項目22）のファイルは、下げでも各同期先の側で守られる。
     */
    private fun syncGameNow(activity: Activity, store: RomStore, romName: String, upload: Boolean,
                            setBusy: (Boolean) -> Unit = {}, onSyncFinished: () -> Unit = {}) {
        val exclusion = SyncState.gameExclusion(activity, store, romName)
        if (exclusion != null && exclusion.blocked == null) {
            Toast.makeText(activity, R.string.sync_state_excluded, Toast.LENGTH_LONG).show()
            return
        }
        // 同期が終わって結果を出すまでは、呼び出し側の画面を閉じない
        // （棚の上のメニューは自動で閉じる作りのため、印が無いと結果の通知が捨てられる）
        setBusy(true)
        Toast.makeText(activity, R.string.cloud_syncing, Toast.LENGTH_SHORT).show()
        var total = 0
        var failedCount = 0
        var ran = 0
        var attempted = 0
        var failed = false
        fun finish() {
            setBusy(false)
            if (activity.isFinishing || activity.isDestroyed) return
            when {
                attempted == 0 || (failed && total == 0) ->
                    Toast.makeText(activity, R.string.sync_game_sync_failed, Toast.LENGTH_LONG).show()
                // 一部だけ移ったときは、成功と失敗の件数を分けて知らせる
                failedCount > 0 && total > 0 ->
                    Toast.makeText(activity,
                        activity.getString(R.string.sync_game_partial, total, failedCount),
                        Toast.LENGTH_LONG).show()
                failedCount > 0 ->
                    Toast.makeText(activity, R.string.sync_game_sync_failed, Toast.LENGTH_LONG).show()
                total == 0 ->
                    Toast.makeText(activity, R.string.sync_game_sync_none, Toast.LENGTH_LONG).show()
                upload -> Toast.makeText(activity, R.string.sync_game_push_done, Toast.LENGTH_LONG).show()
                else -> Toast.makeText(activity, R.string.sync_game_pull_done, Toast.LENGTH_LONG).show()
            }
            onSyncFinished()
        }
        fun step(done: () -> Unit) {
            // 使える同期先を順に回す（クラウド→NAS→フォルダ）
            when (ran) {
                0 -> {
                    ran++
                    if (CloudSync.isSignedIn(activity) &&
                        !SyncState.isExcludedFrom(activity, SyncState.BACKEND_CLOUD, store, romName)) {
                        attempted++
                        CloudSync.syncGameNow(activity, store, romName, upload) { n, f ->
                            if (n < 0) failed = true else { total += n; failedCount += f }
                            step(done)
                        }
                    } else step(done)
                }
                1 -> {
                    ran++
                    if (NasSync.isConfigured(activity) &&
                        !SyncState.isExcludedFrom(activity, SyncState.BACKEND_NAS, store, romName)) {
                        attempted++
                        NasSync.syncGameNow(activity, store, romName, upload) { n, f ->
                            if (n < 0) failed = true else { total += n; failedCount += f }
                            step(done)
                        }
                    } else step(done)
                }
                2 -> {
                    ran++
                    if (FolderSync.isConfigured(activity) &&
                        FolderSync.destinations(activity).any {
                            it.enabled && !SyncState.isExcludedFrom(activity, it.backend, store, romName)
                        }) {
                        attempted++
                        FolderSync.syncGameNow(activity, store, romName, upload) { n, f ->
                            if (n < 0) failed = true else { total += n; failedCount += f }
                            step(done)
                        }
                    } else step(done)
                }
                else -> done()
            }
        }
        step { finish() }
    }

    // ---- ゲームごとの同期先の選択（リスト11の8） ----

    /**
     * ゲームごとに、どの同期先と同期するかを選ぶ窓。
     * 同期先の一覧（クラウド・NAS・登録済みのフォルダ同期先すべて）へ
     * チェックを付け外しする。すべて外す＝すべての同期先から外す（従来の
     * 除外と同じ記録）、すべて付ける＝記録を消して全同期先と同期する。
     */
    fun showGameDestinations(activity: Activity, store: RomStore, romName: String, onChanged: () -> Unit) {
        val dests = ArrayList<Pair<String, String>>() // バックエンド名 → 表示名
        dests += SyncState.BACKEND_CLOUD to activity.getString(R.string.sync_backend_cloud)
        dests += SyncState.BACKEND_NAS to activity.getString(R.string.sync_backend_nas)
        for (d in FolderSync.destinations(activity)) {
            dests += d.backend to (activity.getString(R.string.sync_backend_folder) + "（${d.label}）")
        }
        val checked = BooleanArray(dests.size) { i ->
            !SyncState.isExcludedFrom(activity, dests[i].first, store, romName)
        }
        PadDialog(activity)
            .setTitle(R.string.sync_game_destinations)
            .setMultiChoiceItems(dests.map { it.second }.toTypedArray(), checked) { _, which, on ->
                checked[which] = on
            }
            .setPositiveButton(android.R.string.ok) { _, _ ->
                val blocked = dests.filterIndexed { i, _ -> !checked[i] }.map { it.first }.toSet()
                SyncState.setGameDestinations(activity, store, romName,
                    when {
                        blocked.isEmpty() -> emptySet() // すべてと同期する（記録を消す）
                        blocked.size == dests.size -> null // すべての同期先から外す
                        else -> blocked
                    })
                onChanged()
            }
            .setNegativeButton(android.R.string.cancel, null)
            .show()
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

    /** 同期先のファイル 1 件分（表示用に3つの同期先で共通化した形）。
     * [id] はクラウドの同名重複を見分けるためのファイル ID（他では空） */
    data class BrowseEntry(val folder: String, val name: String, val modified: Long, val size: Long, val id: String = "")

    private interface BrowseSource {
        /** 削除で版の履歴も一緒に消える同期先か（確認文を替えるため） */
        val deletesHistoryToo: Boolean
        fun files(cb: (List<BrowseEntry>?) -> Unit)
        fun delete(folder: String, name: String, id: String, cb: (Boolean) -> Unit)
    }

    private fun cloudBrowseSource(context: Context): BrowseSource = object : BrowseSource {
        override val deletesHistoryToo = true
        override fun files(cb: (List<BrowseEntry>?) -> Unit) =
            CloudSync.browseFiles(context) { l -> cb(l?.map { BrowseEntry(it.folder, it.name, it.modified, it.size, it.id) }) }
        override fun delete(folder: String, name: String, id: String, cb: (Boolean) -> Unit) =
            CloudSync.browseDelete(context, folder, name, id, cb)
    }

    private fun nasBrowseSource(context: Context): BrowseSource = object : BrowseSource {
        override val deletesHistoryToo = true
        override fun files(cb: (List<BrowseEntry>?) -> Unit) =
            NasSync.browseFiles(context) { l -> cb(l?.map { BrowseEntry(it.folder, it.name, it.modified, it.size) }) }
        override fun delete(folder: String, name: String, id: String, cb: (Boolean) -> Unit) =
            NasSync.browseDelete(context, folder, name, cb)
    }

    private fun folderBrowseSource(context: Context, backend: String?): BrowseSource = object : BrowseSource {
        override val deletesHistoryToo = true
        override fun files(cb: (List<BrowseEntry>?) -> Unit) =
            if (backend == null) FolderSync.browseFiles(context) { l -> cb(l?.map { BrowseEntry(it.folder, it.name, it.modified, it.size) }) }
            else FolderSync.browseFiles(context, backend) { l -> cb(l?.map { BrowseEntry(it.folder, it.name, it.modified, it.size) }) }
        override fun delete(folder: String, name: String, id: String, cb: (Boolean) -> Unit) =
            if (backend == null) FolderSync.browseDelete(context, folder, name, cb)
            else FolderSync.browseDelete(context, backend, folder, name, cb)
    }

    fun showCloudBrowse(activity: Activity, store: RomStore) = showBrowse(activity, store, cloudBrowseSource(activity))
    fun showNasBrowse(activity: Activity, store: RomStore) = showBrowse(activity, store, nasBrowseSource(activity))

    /** フォルダ同期先が複数あるときは、先にどの同期先を見るか選んでもらう */
    fun showFolderBrowse(activity: Activity, store: RomStore) {
        val dests = FolderSync.destinations(activity)
        if (dests.size <= 1) {
            showBrowse(activity, store, folderBrowseSource(activity, dests.firstOrNull()?.backend))
            return
        }
        PadDialog(activity)
            .setTitle(R.string.folder_destinations_title)
            .setItems(dests.map { it.label }.toTypedArray()) { _, which ->
                showBrowse(activity, store, folderBrowseSource(activity, dests[which].backend))
            }
            .setNegativeButton(android.R.string.cancel, null)
            .show()
    }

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
        // 閲覧できる分類は同期できる分類と同じ（セーブ・ステート・設定・チート・プラグイン）
        val folders = SyncState.FOLDERS + listOf(SyncExtra.FOLDER_CHEATS, SyncExtra.FOLDER_PLUGINS)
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
                        val shownName = if (folder == SyncExtra.FOLDER_PLUGINS) {
                            SyncExtra.pluginDisplayName(e.name)
                        } else e.name
                        val g = gameLabel(activity, store, folder, e.name)
                        val base = if (g != null) "$g — $shownName" else "${activity.getString(R.string.sync_browse_other)} — $shownName"
                        if (e.size >= 0) base + " (" + android.text.format.Formatter.formatShortFileSize(activity, e.size) + ")"
                        else base
                    }
                    PadDialog(activity)
                        .setTitle(R.string.sync_browse_title)
                        .setItems(labels.toTypedArray()) { _, which ->
                            val e = sorted[which]
                            val shownName = if (folder == SyncExtra.FOLDER_PLUGINS) {
                                SyncExtra.pluginDisplayName(e.name)
                            } else e.name
                            PadDialog(activity)
                                .setTitle(R.string.sync_browse_title)
                                .setMessage(activity.getString(
                                    if (src.deletesHistoryToo) R.string.sync_browse_delete_confirm_cloud
                                    else R.string.sync_browse_delete_confirm, shownName))
                                .setPositiveButton(R.string.sync_browse_delete) { _, _ ->
                                    src.delete(e.folder, e.name, e.id) { ok ->
                                        if (!activity.isFinishing) {
                                            Toast.makeText(activity,
                                                if (ok) R.string.sync_browse_deleted else R.string.sync_browse_delete_failed,
                                                Toast.LENGTH_LONG).show()
                                            // 消えたファイルが一覧に残らないよう、取り直して出し直す
                                            if (ok) pickBrowseFile(activity, store, src, folder)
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
     * 整理の結果は（消した件数, 確認できず残した件数）。消した件数が -1 なら失敗。
     */
    private fun showDevices(activity: Activity, provider: String, cleanup: (String, (Int, Int) -> Unit) -> Unit) {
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
                        cleanup(device) { count, skipped ->
                            if (activity.isFinishing || activity.isDestroyed) return@cleanup
                            when {
                                count < 0 -> Toast.makeText(activity, R.string.sync_devices_failed, Toast.LENGTH_LONG).show()
                                // 確認できず残した分があるときは、その件数も知らせる
                                skipped > 0 -> Toast.makeText(activity,
                                    activity.getString(R.string.sync_devices_history_partial, count, skipped),
                                    Toast.LENGTH_LONG).show()
                                count == 0 -> Toast.makeText(activity, R.string.sync_devices_cleanup_none, Toast.LENGTH_LONG).show()
                                else -> Toast.makeText(activity,
                                    activity.getString(R.string.sync_devices_cleanup_done, count), Toast.LENGTH_LONG).show()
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
