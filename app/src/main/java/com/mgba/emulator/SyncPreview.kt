package com.mgba.emulator

import android.app.Activity
import android.widget.Toast

/**
 * 同期のプレビュー（項目20）：各同期の設定の節から、次の同期で
 * 「何が上がり、何が下りるか」を、実際には何も変えずに計算して見せる。
 * 一覧の下の「いますぐ同期」を押すと、そのまま通常の同期が走る
 * （プレビューの計算結果そのものを実行するのではなく、通常の同期を
 * 改めて走らせる。プレビューと実行の間に変わった分は、通常の規則で
 * 扱われる）。
 *
 * 計算は各エンジンが自分の接続部品で read-only に行う
 * （CloudSync.previewSync / NasSync.previewSync / FolderSync.previewSync）。
 * ここは結果の形と表示だけを持つ。
 */
object SyncPreview {

    enum class Action { UPLOAD, DOWNLOAD, CONFLICT, PROTECTED, DELETE_REMOTE, KEEP_BOTH }

    /** [source] は同期先が複数あるときの見分け（フォルダ同期先の場所名。無ければ空） */
    data class Item(val folder: String, val name: String, val action: Action, val source: String = "")

    /** エンジン側の時刻比べのゆるみ（各エンジンの TOLERANCE_MS と同じ 2 秒） */
    private const val TOL_MS = 2000L

    /**
     * 1 ファイル分のプレビューの判定（各エンジンの syncDir と同じ分岐順・同じ規則。
     * プレビューと実同期で結論が食い違わないよう、判定はここへ寄せる）。
     * 戻り値 null は「次の同期では何もしない」。
     *
     * @param localTime 端末側の更新時刻（ファイルが無ければ null）
     * @param grace 同期先だけにある場合の猶予の門番（SyncGrace.gate の戻り値）
     * @param contentDiffers 合意記録が無い場合に、中身が違うかどうか（実同期の
     *   firstSyncContentDiffers。呼び出し側が自分の接続部品で確かめる）
     */
    fun judge(
        hasConflict: Boolean,
        localTime: Long?,
        remoteTime: Long,
        agreed: Long?,
        diverged: Pair<Long, Long>?,
        policy: SyncMeta.ConflictPolicy,
        propagate: Boolean,
        grace: Int,
        protectedFile: Boolean,
        contentDiffers: () -> Boolean
    ): Action? {
        if (localTime == null) {
            // 猶予の間は触らない。猶予切れの削除は、実同期の防御（競合の控え・
            // 上書き保護・合意から同期先が変わっている）と同じ条件でのみ出す
            if (grace == SyncGrace.HOLD) return null
            if (grace == SyncGrace.EXPIRED) {
                return if (!hasConflict && !protectedFile && agreed != null &&
                    kotlin.math.abs(remoteTime - agreed) <= TOL_MS
                ) Action.DELETE_REMOTE else null
            }
            // 競合の控えがある場合、実同期もそのファイルには転送しない
            // （解決は利用者の操作側）。次の同期で起きることは無いので出さない
            if (hasConflict) return null
            if (propagate && agreed != null && kotlin.math.abs(remoteTime - agreed) <= TOL_MS &&
                !protectedFile
            ) return Action.DELETE_REMOTE
            return Action.DOWNLOAD
        }
        val div = diverged
        // 「両方残す」で分かれたまま合意した組み合わせ：両側とも動いていなければ同期済み
        if (div != null && SyncState.divergedUnchanged(localTime, remoteTime, div)) return null
        // 分かれた合意から片側だけが動いた：通常の片側変更
        if (div != null && kotlin.math.abs(localTime - div.first) > TOL_MS &&
            kotlin.math.abs(remoteTime - div.second) <= TOL_MS
        ) return Action.UPLOAD
        if (div != null && kotlin.math.abs(remoteTime - div.second) > TOL_MS &&
            kotlin.math.abs(localTime - div.first) <= TOL_MS
        ) return if (protectedFile) Action.PROTECTED else Action.DOWNLOAD
        // 競合。扱いが「新しい方を残す」のときは時刻比べへ落とす
        val conflictHit = (agreed != null && SyncState.bothChanged(localTime, remoteTime, agreed)) || div != null
        if (conflictHit && policy != SyncMeta.ConflictPolicy.NEWER) {
            return if (policy == SyncMeta.ConflictPolicy.BOTH) Action.KEEP_BOTH else Action.CONFLICT
        }
        if (remoteTime > localTime + TOL_MS) {
            return if (protectedFile) Action.PROTECTED else Action.DOWNLOAD
        }
        if (localTime > remoteTime + TOL_MS) return Action.UPLOAD
        // 合意記録が無い場合：時刻がほぼ同じでも中身が違うものは競合として出す
        if (agreed == null && policy != SyncMeta.ConflictPolicy.NEWER && contentDiffers()) {
            return if (policy == SyncMeta.ConflictPolicy.BOTH) Action.KEEP_BOTH else Action.CONFLICT
        }
        return null
    }

    /** 端末側だけにあるファイルの判定（競合の控え・墓標があるものは上げない） */
    fun judgeLocalOnly(hasConflict: Boolean, remoteDeletedBlocks: Boolean): Action? =
        if (hasConflict || remoteDeletedBlocks) null else Action.UPLOAD

    /** エンジンごとの差し込み口 */
    interface Source {
        fun preview(cb: (List<Item>?) -> Unit)
        fun runSync()
    }

    fun cloudSource(activity: Activity): Source = object : Source {
        override fun preview(cb: (List<Item>?) -> Unit) = CloudSync.previewSync(activity) { cb(it) }
        override fun runSync() {
            // モバイル通信（携帯回線）のときは、警告で確認してから始める
            SyncUi.confirmMobileIfNeeded(activity) {
                // 初回の同期先は、先に同期するものを選んでもらう（OK されたら続けて同期する）
                if (!SyncUi.presentFirstSetupIfNeeded(activity, SyncState.BACKEND_CLOUD) { CloudSync.syncNow(activity) }) {
                    CloudSync.syncNow(activity)
                }
            }
        }
    }

    fun nasSource(activity: Activity): Source = object : Source {
        override fun preview(cb: (List<Item>?) -> Unit) = NasSync.previewSync(activity) { cb(it) }
        override fun runSync() {
            // モバイル通信（携帯回線）のときは、警告で確認してから始める
            SyncUi.confirmMobileIfNeeded(activity) {
                // 初回の同期先は、先に同期するものを選んでもらう（OK されたら続けて同期する）
                if (!SyncUi.presentFirstSetupIfNeeded(activity, SyncState.BACKEND_NAS) { NasSync.syncNow(activity) }) {
                    NasSync.syncNow(activity)
                }
            }
        }
    }

    fun folderSource(activity: Activity): Source = object : Source {
        override fun preview(cb: (List<Item>?) -> Unit) = FolderSync.previewSync(activity) { cb(it) }
        override fun runSync() {
            // モバイル通信（携帯回線）のときは、警告で確認してから始める
            SyncUi.confirmMobileIfNeeded(activity) {
                // 初回の同期先は、先に同期するものを選んでもらう（OK されたら続けて同期する）
                if (!SyncUi.presentFirstSetupIfNeeded(activity, SyncState.BACKEND_FOLDER) { FolderSync.syncNow(activity) }) {
                    FolderSync.syncNow(activity)
                }
            }
        }
    }

    /** プレビューを計算して一覧を出す（裏で計算し、結果はメインの糸で出す） */
    fun show(activity: Activity, source: Source) {
        Toast.makeText(activity, R.string.sync_preview_loading, Toast.LENGTH_SHORT).show()
        source.preview { items ->
            if (activity.isFinishing || activity.isDestroyed) return@preview
            when {
                items == null -> Toast.makeText(activity, R.string.sync_preview_failed, Toast.LENGTH_LONG).show()
                items.isEmpty() -> PadDialog(activity)
                    .setTitle(R.string.sync_preview_title)
                    .setMessage(R.string.sync_preview_none)
                    .setPositiveButton(android.R.string.ok, null)
                    .show()
                else -> {
                    // 件数と計算した時刻を先頭に出す（古い計算結果と見分けられるように）
                    val timeText = java.text.DateFormat.getTimeInstance(java.text.DateFormat.SHORT)
                        .format(java.util.Date())
                    val head = activity.getString(R.string.sync_preview_count_time, items.size, timeText)
                    val body = items.joinToString("\n") { line(activity, it) }
                    PadDialog(activity)
                        .setTitle(R.string.sync_preview_title)
                        .setMessage(head + "\n\n" + body)
                        .setPositiveButton(R.string.sync_preview_run) { _, _ -> source.runSync() }
                        .setNegativeButton(android.R.string.cancel, null)
                        .show()
                }
            }
        }
    }

    private fun line(activity: Activity, item: Item): String {
        val shown = if (item.folder == SyncExtra.FOLDER_PLUGINS) {
            SyncExtra.pluginDisplayName(item.name)
        } else item.name
        val label = SyncUi.categoryLabel(activity, item.folder)
        val body = when (item.action) {
            Action.UPLOAD -> activity.getString(R.string.sync_preview_upload, shown)
            Action.DOWNLOAD -> activity.getString(R.string.sync_preview_download, shown)
            Action.CONFLICT -> activity.getString(R.string.sync_preview_conflict, shown)
            Action.PROTECTED -> activity.getString(R.string.sync_preview_protected, shown)
            Action.DELETE_REMOTE -> activity.getString(R.string.sync_preview_delete, shown)
            Action.KEEP_BOTH -> activity.getString(R.string.sync_preview_keep_both, shown)
        }
        return if (item.source.isNotEmpty()) "[${item.source}] $label: $body" else "$label: $body"
    }
}
