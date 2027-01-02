package com.mgba.emulator

import android.content.Context

/**
 * 初回同期の設定（同期する分類の既定の見直しに伴う部品）：
 * その同期先で一度も同期が完了していない間は「初回」として扱い、
 * 同期の前に「同期するものを選ぶ画面」（SyncUi）を出す。裏の自動実行は
 * 画面を出せないので、初回が済むまでその同期先の同期は保留にする。
 *
 * 初回かどうかは「同期先ごと」に判定する（v1.0.47 で方式単位から変更）：
 *   ・クラウドはアカウントごと。判定の識別子は、同期の記録の持ち主
 *     （CloudAccounts の owner。無ければサインイン中のアカウント）。
 *     アカウントを切り替えると、切り替え先は初回として扱われる。
 *   ・NAS はサーバー＋場所（実効パス）ごと。識別子は接続先の指紋
 *     （NasSync.destinationKey）と同じ形で、サーバーや場所を変えると
 *     初回として扱われる。
 *   ・フォルダは同期先（バックエンド名）ごと。フォルダを選び直すと
 *     初回扱いに戻る（FolderSync 側で印を消す）。
 * 完了・承認の印は識別子ごとに残す（[destKey]）。
 *
 * 移行（v1.0.46 以前から使っている利用者）：以前は方式単位の最終同期時刻
 * だけで判定していたため、識別子ごとの印は無い。そこで初回の判定の際に
 * 1 回だけ種まきをし、最終同期時刻の実績を「今の同期先」の分としてだけ
 * 引き継ぐ（同期先もアカウントも変えていない利用者に画面が再び出ない
 * ようにするため）。引き継ぎ先は今の同期先だけなので、使っていない
 * 同期先まで完了扱いにはならない。フォルダは同期先ごとの証拠（実行の
 * 成功記録・合意記録）がある同期先だけを引き継ぎ、証拠が無く同期先が
 * 複数ある場合は最終同期時刻をどの同期先のものとも決めない。v1.0.46 の
 * 種まきで付いた印のうち、証拠の無いものはこの種まきで取り除く。
 * 画面で OK が押されたら、その同期先は「承認済み」として印を残し、
 * 初回同期がそのまま走れるようにする（同期が失敗しても、次回は
 * 画面を出さずにやり直せる）。
 */
object SyncFirstSetup {

    private const val PREFS = "sync_first_setup"
    private const val KEY_APPROVED_PREFIX = "approved_"
    private const val KEY_COMPLETED_PREFIX = "completed_"
    private const val KEY_CLOUD_SEEDED = "cloudSeeded2"
    private const val KEY_NAS_SEEDED = "nasSeeded2"
    private const val KEY_FOLDER_SEEDED = "folderSeeded2"

    /** v1.0.46 の種まきが走ったかを示す旧い印（種まきの修復の判定にだけ使う） */
    private const val KEY_FOLDER_SEEDED_LEGACY = "folderSeeded"

    /** 初回設定の画面に出す分類（スクリーンショットを除いた残り 5 分類） */
    val CATEGORIES: List<String> = listOf(
        SyncState.FOLDER_SAVES, SyncState.FOLDER_SETTINGS, SyncState.FOLDER_STATES,
        SyncExtra.FOLDER_CHEATS, SyncExtra.FOLDER_PLUGINS
    )

    private fun prefs(context: Context) = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    // OS 復元で届いた型違いの保存値でも落ちない読み（型違い時は既定値。正規データでは通常の getter と同じ）
    private fun android.content.SharedPreferences.safeBoolean(key: String, def: Boolean): Boolean =
        runCatching { getBoolean(key, def) }.getOrDefault(def)

    /**
     * 初回判定で使う同期先の識別子。完了・承認の印はこの単位で残す。
     * クラウドでアカウントがまだ分からない間は null（印の付けようがない）。
     * フォルダはバックエンド名そのもの（同期先ごとに分かれている）。
     */
    private fun destKey(context: Context, backend: String): String? = when {
        backend == SyncState.BACKEND_CLOUD ->
            cloudIdentity(context)?.let { "cloud|$it" }
        backend == SyncState.BACKEND_NAS -> "nas|" + NasSync.destinationKey(context)
        else -> backend
    }

    /** クラウドの同期先を決めるアカウント（記録の持ち主を優先する） */
    private fun cloudIdentity(context: Context): String? =
        (CloudAccounts.owner(context) ?: CloudSync.accountEmail(context))
            ?.trim()?.lowercase()?.takeIf { it.isNotEmpty() }

    /** その同期先で同期が完了したことがあるか（初回判定の材料） */
    fun hasCompleted(context: Context, backend: String): Boolean = when {
        backend == SyncState.BACKEND_CLOUD -> {
            seedCloud(context)
            val key = destKey(context, backend)
            if (key != null) {
                prefs(context).safeBoolean(KEY_COMPLETED_PREFIX + key, false)
            } else {
                // アカウントが分からない間は、従来どおり最終同期時刻で判定する
                // （サインアウトで最終同期時刻も消えるため、実質は未完了になる）
                CloudSync.lastSync(context) > 0
            }
        }
        backend == SyncState.BACKEND_NAS -> {
            seedNas(context)
            val key = destKey(context, backend) ?: backend
            prefs(context).safeBoolean(KEY_COMPLETED_PREFIX + key, false)
        }
        FolderSync.isFolderBackend(backend) -> {
            seedFolderCompletions(context)
            prefs(context).safeBoolean(KEY_COMPLETED_PREFIX + backend, false) ||
                SyncLog.entries(context, backend).any { it.kind == SyncLog.KIND_RUN && it.ok }
        }
        else -> true
    }

    /**
     * クラウドの種まき（1 回だけ）：最終同期時刻の実績を、今の記録の持ち主
     * （アカウント）の同期先の分として引き継ぐ。v1.0.46 の方式単位の承認の
     * 印も、今のアカウントの分として引き継ぐ。アカウントがまだ分からない
     * 間は種まきをせず、サインインして分かるようになってから行う。
     */
    @Synchronized
    private fun seedCloud(context: Context) {
        val p = prefs(context)
        if (p.safeBoolean(KEY_CLOUD_SEEDED, false)) return
        val identity = cloudIdentity(context) ?: return
        val key = "cloud|$identity"
        val e = p.edit().putBoolean(KEY_CLOUD_SEEDED, true)
        if (p.safeBoolean(KEY_APPROVED_PREFIX + SyncState.BACKEND_CLOUD, false)) {
            e.putBoolean(KEY_APPROVED_PREFIX + key, true)
            e.remove(KEY_APPROVED_PREFIX + SyncState.BACKEND_CLOUD)
        }
        if (CloudSync.lastSync(context) > 0) {
            e.putBoolean(KEY_COMPLETED_PREFIX + key, true)
        }
        e.apply()
    }

    /**
     * NAS の種まき（1 回だけ）：最終同期時刻の実績を、今のサーバー＋場所の
     * 同期先の分として引き継ぐ。接続先の指紋が残っていて今の同期先と違う
     * 場合は、その実績は別の同期先のものなので引き継がない。v1.0.46 の
     * 方式単位の承認の印も、今の同期先の分として引き継ぐ。
     */
    @Synchronized
    private fun seedNas(context: Context) {
        val p = prefs(context)
        if (p.safeBoolean(KEY_NAS_SEEDED, false)) return
        val dest = NasSync.destinationKey(context)
        val key = "nas|$dest"
        val e = p.edit().putBoolean(KEY_NAS_SEEDED, true)
        if (p.safeBoolean(KEY_APPROVED_PREFIX + SyncState.BACKEND_NAS, false)) {
            e.putBoolean(KEY_APPROVED_PREFIX + key, true)
            e.remove(KEY_APPROVED_PREFIX + SyncState.BACKEND_NAS)
        }
        if (NasSync.lastSync(context) > 0) {
            val fp = NasSync.storedBackendFingerprint(context)
            if (fp == null || fp == dest) {
                e.putBoolean(KEY_COMPLETED_PREFIX + key, true)
            }
        }
        e.apply()
    }

    /**
     * フォルダ同期先の種まき（1 回だけ、同期先ごと）：完了扱いにするのは、
     * その同期先自身の証拠（実行の成功記録か合意記録）がある場合だけ。
     * 証拠が無い場合でも、登録されている同期先が 1 件だけなら、方式全体の
     * 最終同期時刻はその同期先のものと決まるので引き継ぐ。
     * v1.0.46 の種まき（方式全体の最終同期時刻で登録済み全件に印を付けた）が
     * 実際に走った端末では、その種まきで付いた可能性のある印を、証拠の無い
     * 同期先について取り除く（使っていない同期先を完了扱いにしないため）。
     * v1.0.46 の種まきが走っていない端末では、完了の印は本物の完了でしか
     * 付かないので、取り除くことはしない。
     */
    @Synchronized
    private fun seedFolderCompletions(context: Context) {
        val p = prefs(context)
        if (p.safeBoolean(KEY_FOLDER_SEEDED, false)) return
        val oldSeedRan = p.safeBoolean(KEY_FOLDER_SEEDED_LEGACY, false)
        val e = p.edit().putBoolean(KEY_FOLDER_SEEDED, true)
        val backends = FolderSync.destinationBackends(context)
        val sole = backends.singleOrNull()
        for (backend in backends) {
            val hasEvidence =
                SyncLog.entries(context, backend).any { it.kind == SyncLog.KIND_RUN && it.ok } ||
                    SyncState.agreedNames(context, backend).isNotEmpty()
            when {
                hasEvidence -> e.putBoolean(KEY_COMPLETED_PREFIX + backend, true)
                backend == sole && FolderSync.lastSync(context) > 0 ->
                    e.putBoolean(KEY_COMPLETED_PREFIX + backend, true)
                oldSeedRan -> e.remove(KEY_COMPLETED_PREFIX + backend)
            }
        }
        e.apply()
    }

    /** 同期先 1 件の同期が完了したことを残す（同期先の識別子の単位で残す） */
    fun noteCompleted(context: Context, backend: String) {
        val key = destKey(context, backend) ?: return
        prefs(context).edit().putBoolean(KEY_COMPLETED_PREFIX + key, true).apply()
    }

    /** 初回設定の画面で OK が押された印（同期先の識別子の単位で残す） */
    fun approve(context: Context, backend: String) {
        val key = destKey(context, backend)
        val e = prefs(context).edit()
        if (key != null) e.putBoolean(KEY_APPROVED_PREFIX + key, true)
        else e.putBoolean(KEY_APPROVED_PREFIX + backend, true)
        e.apply()
    }

    /**
     * その同期先の初回の印（承認・完了）を消し、初回扱いに戻す。
     * 同期先の差し替え・削除と、同期の記録の初期化から呼ぶ。
     * v1.0.46 の方式単位の印（識別子なし）が残っていれば、それも一緒に消す。
     */
    fun clearDestination(context: Context, backend: String) {
        val key = destKey(context, backend) ?: backend
        val e = prefs(context).edit()
            .remove(KEY_APPROVED_PREFIX + key)
            .remove(KEY_COMPLETED_PREFIX + key)
        if (key != backend) {
            e.remove(KEY_APPROVED_PREFIX + backend)
            e.remove(KEY_COMPLETED_PREFIX + backend)
        }
        e.apply()
    }

    /** 識別子を直接指定して初回の印を消す（NAS のサーバー削除用） */
    fun clearDestinationKey(context: Context, key: String) {
        prefs(context).edit()
            .remove(KEY_APPROVED_PREFIX + key)
            .remove(KEY_COMPLETED_PREFIX + key)
            .apply()
    }

    /** 初回（未完了・未承認）か。true の間、その同期先の同期は保留される */
    fun isPending(context: Context, backend: String): Boolean {
        if (hasCompleted(context, backend)) return false
        val p = prefs(context)
        val key = destKey(context, backend)
        val approved = if (key != null) {
            p.safeBoolean(KEY_APPROVED_PREFIX + key, false)
        } else {
            // アカウントが分からない間は、v1.0.46 の方式単位の印で判定する
            p.safeBoolean(KEY_APPROVED_PREFIX + backend, false)
        }
        return !approved
    }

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
