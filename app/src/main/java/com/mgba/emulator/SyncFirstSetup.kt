package com.mgba.emulator

import android.content.Context

/**
 * 初回同期の設定（同期する分類の既定の見直しに伴う部品）：
 * その同期先で一度も同期が完了していない間は「初回」として扱い、
 * 同期の前に「同期するものを選ぶ画面」（SyncUi）を出す。裏の自動実行は
 * 画面を出せないので、初回が済むまでその同期先の同期は保留にする。
 *
 * 初回かどうかは既存の記録から決める：
 *   ・クラウド／NAS は各エンジンの最終同期時刻（同期が完了したときにだけ
 *     記録される）。0 のままなら一度も完了していない。
 *   ・フォルダは同期先ごと（バックエンド名ごと）に、同期の記録
 *     （SyncLog の実行の成功）か、この部品が完了のたびに残す印で決める。
 *     この版より前から使っている利用者は、最終同期時刻が記録されている
 *     時点で、登録済みの同期先を全て完了済みとして種をまく（既に同期
 *     済みの利用者に画面が出ないようにするため）。
 * 画面で OK が押されたら、その同期先は「承認済み」として印を残し、
 * 初回同期がそのまま走れるようにする（同期が失敗しても、次回は
 * 画面を出さずにやり直せる）。
 */
object SyncFirstSetup {

    private const val PREFS = "sync_first_setup"
    private const val KEY_APPROVED_PREFIX = "approved_"
    private const val KEY_COMPLETED_PREFIX = "completed_"
    private const val KEY_FOLDER_SEEDED = "folderSeeded"

    /** 初回設定の画面に出す分類（スクリーンショットを除いた残り 5 分類） */
    val CATEGORIES: List<String> = listOf(
        SyncState.FOLDER_SAVES, SyncState.FOLDER_SETTINGS, SyncState.FOLDER_STATES,
        SyncExtra.FOLDER_CHEATS, SyncExtra.FOLDER_PLUGINS
    )

    private fun prefs(context: Context) = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    /** その同期先で同期が完了したことがあるか（初回判定の材料） */
    fun hasCompleted(context: Context, backend: String): Boolean = when {
        backend == SyncState.BACKEND_CLOUD -> CloudSync.lastSync(context) > 0
        backend == SyncState.BACKEND_NAS -> NasSync.lastSync(context) > 0
        FolderSync.isFolderBackend(backend) -> {
            seedFolderCompletions(context)
            prefs(context).getBoolean(KEY_COMPLETED_PREFIX + backend, false) ||
                SyncLog.entries(context, backend).any { it.kind == SyncLog.KIND_RUN && it.ok }
        }
        else -> true
    }

    /**
     * フォルダ同期先の種まき（1 回だけ）：最終同期時刻が記録済みなら、
     * その時点で登録されている同期先は全て完了済みとして印を付ける。
     * 後から追加された同期先には印が無いので、初回として扱われる。
     */
    @Synchronized
    private fun seedFolderCompletions(context: Context) {
        val p = prefs(context)
        if (p.getBoolean(KEY_FOLDER_SEEDED, false)) return
        val e = p.edit().putBoolean(KEY_FOLDER_SEEDED, true)
        if (FolderSync.lastSync(context) > 0) {
            for (backend in FolderSync.destinationBackends(context)) {
                e.putBoolean(KEY_COMPLETED_PREFIX + backend, true)
            }
        }
        e.apply()
    }

    /** 同期先 1 件の同期が完了したことを残す（フォルダは同期先ごとに要る） */
    fun noteCompleted(context: Context, backend: String) {
        if (!FolderSync.isFolderBackend(backend)) return
        prefs(context).edit().putBoolean(KEY_COMPLETED_PREFIX + backend, true).apply()
    }

    /** 初回設定の画面で OK が押された印 */
    fun approve(context: Context, backend: String) {
        prefs(context).edit().putBoolean(KEY_APPROVED_PREFIX + backend, true).apply()
    }

    /** 初回（未完了・未承認）か。true の間、その同期先の同期は保留される */
    fun isPending(context: Context, backend: String): Boolean =
        !hasCompleted(context, backend) &&
            !prefs(context).getBoolean(KEY_APPROVED_PREFIX + backend, false)

    /**
     * 初回のまま残っているフォルダ同期先（バックエンド名の一覧）。
     * 無効にした同期先は初回設定の画面の対象から外す（同期の実行側が
     * 無効の同期先を飛ばすのと合わせる。有効に戻せば初回のまま残って
     * いるので、その時点で対象に戻る）。
     */
    fun pendingFolderBackends(context: Context): List<String> =
        FolderSync.destinations(context).filter { it.enabled }.map { it.backend }
            .filter { isPending(context, it) }

    /** 分類の入・切（バックエンドで振り分け。フォルダは同期先共通の 1 設定） */
    fun category(context: Context, backend: String, folder: String): Boolean = when {
        backend == SyncState.BACKEND_CLOUD -> CloudSync.syncCategory(context, folder)
        backend == SyncState.BACKEND_NAS -> NasSync.syncCategory(context, folder)
        else -> FolderSync.syncCategory(context, folder)
    }

    fun setCategory(context: Context, backend: String, folder: String, value: Boolean) {
        when {
            backend == SyncState.BACKEND_CLOUD -> CloudSync.setSyncCategory(context, folder, value)
            backend == SyncState.BACKEND_NAS -> NasSync.setSyncCategory(context, folder, value)
            else -> FolderSync.setSyncCategory(context, folder, value)
        }
    }
}
