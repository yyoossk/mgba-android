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

    enum class Action { UPLOAD, DOWNLOAD, CONFLICT, PROTECTED, DELETE_REMOTE }

    data class Item(val folder: String, val name: String, val action: Action)

    /** エンジンごとの差し込み口 */
    interface Source {
        fun preview(cb: (List<Item>?) -> Unit)
        fun runSync()
    }

    fun cloudSource(activity: Activity): Source = object : Source {
        override fun preview(cb: (List<Item>?) -> Unit) = CloudSync.previewSync(activity) { cb(it) }
        override fun runSync() = CloudSync.syncNow(activity)
    }

    fun nasSource(activity: Activity): Source = object : Source {
        override fun preview(cb: (List<Item>?) -> Unit) = NasSync.previewSync(activity) { cb(it) }
        override fun runSync() { NasSync.syncNow(activity) }
    }

    fun folderSource(activity: Activity): Source = object : Source {
        override fun preview(cb: (List<Item>?) -> Unit) = FolderSync.previewSync(activity) { cb(it) }
        override fun runSync() = FolderSync.syncNow(activity)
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
                    val lines = items.map { line(activity, it) }
                    PadDialog(activity)
                        .setTitle(R.string.sync_preview_title)
                        .setItems(lines.toTypedArray(), null)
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
        }
        return "$label: $body"
    }
}
