package com.mgba.emulator

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject

/**
 * 同期の記録（項目13）：クラウド同期と NAS 同期が「いつ・何を同期したか」と
 * 失敗を、バックエンドごとに端末へ残す控え。設定の各節の中の入口
 * （cloudSyncLog / nasSyncLog）から [SyncLogActivity] で見る。
 * 版の復元（項目5の「前の版に戻す」）とは別の物で、そちらは SyncUi が担う。
 *
 * 置き場所は専用の SharedPreferences（"sync_log"）。1 バックエンドにつき
 * 新しい順に最大 [MAX_ENTRIES] 件まで（古いものから落ちる）。
 * 記録するのは：同期全体の実行結果（run。再試行の回数つき）、ファイルごとの
 * 送信（up）・受信（down）、転送後の照合に失敗して送り直した結果（verify）。
 *
 * 失敗の控えは、次にライブラリが表示されたときのお知らせにも使う
 * （[pendingFailureBackend] / [markFailuresSeen]）。ライブラリ側の差し込みは
 * MainActivity の onResume（SyncUi.presentConflictsIfAny の隣）が受け口。
 */
object SyncLog {
    const val KIND_RUN = "run"
    const val KIND_UP = "up"
    const val KIND_DOWN = "down"
    const val KIND_VERIFY = "verify"
    /** 上書き保護（項目22）で受け取りを見送った記録 */
    const val KIND_PROTECT = "protect"
    /** 時刻のずれの注意（項目34） */
    const val KIND_SKEW = "skew"
    /** 名前の付け替え（項目43）。detail が "nameconflict" のときは新しい名前の
     *  ファイルが同期先に既にあったため付け替えなかった記録 */
    const val KIND_RENAME = "rename"
    /** 競合で両方の版を残した記録（項目35） */
    const val KIND_BOTH = "both"
    /** 容量不足で同期を止めた記録（項目38） */
    const val KIND_SPACE = "space"

    const val MAX_ENTRIES = 100

    private const val PREFS = "sync_log"
    private const val KEY_SEEN_FAILURE = "seenFailureAt"

    data class Entry(
        val time: Long,
        val kind: String,
        val folder: String,
        val name: String,
        val ok: Boolean,
        /** 実行の再試行回数や、照合の送り直し回数などの補足（表示用。そのまま出す） */
        val detail: String
    )

    private fun prefs(context: Context) = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    private fun key(backend: String) = "entries_$backend"

    @Synchronized
    fun record(
        context: Context,
        backend: String,
        kind: String,
        folder: String,
        name: String,
        ok: Boolean,
        detail: String = ""
    ) {
        val arr = readArray(context, backend)
        val next = JSONArray()
        next.put(JSONObject()
            .put("t", System.currentTimeMillis())
            .put("k", kind)
            .put("f", folder)
            .put("n", name)
            .put("ok", ok)
            .put("d", detail))
        var i = 0
        while (i < arr.length() && next.length() < MAX_ENTRIES) {
            arr.optJSONObject(i)?.let { next.put(it) }
            i++
        }
        prefs(context).edit().putString(key(backend), next.toString()).apply()
    }

    private fun readArray(context: Context, backend: String): JSONArray {
        val raw = prefs(context).getString(key(backend), null) ?: return JSONArray()
        return runCatching { JSONArray(raw) }.getOrDefault(JSONArray())
    }

    /** 新しい順の一覧 */
    @Synchronized
    fun entries(context: Context, backend: String): List<Entry> {
        val arr = readArray(context, backend)
        val out = ArrayList<Entry>()
        for (i in 0 until arr.length()) {
            val o = arr.optJSONObject(i) ?: continue
            out += Entry(
                o.optLong("t"), o.optString("k"), o.optString("f"),
                o.optString("n"), o.optBoolean("ok", true), o.optString("d")
            )
        }
        return out
    }

    /**
     * まだ知らせていない失敗があるバックエンド（クラウド→NAS の順で最初の 1 つ）。
     * 「失敗した実行」の記録が、最後に見たと記録した時刻より新しければ知らせる。
     */
    fun pendingFailureBackend(context: Context): String? {
        val seen = prefs(context).getLong(KEY_SEEN_FAILURE, 0L)
        for (backend in listOf(SyncState.BACKEND_CLOUD, SyncState.BACKEND_NAS, SyncState.BACKEND_FOLDER)) {
            val failed = entries(context, backend).firstOrNull { it.kind == KIND_RUN && !it.ok } ?: continue
            if (failed.time > seen) return backend
        }
        return null
    }

    /** 失敗のお知らせを出した（またはライブラリで確認した）印 */
    fun markFailuresSeen(context: Context) {
        prefs(context).edit().putLong(KEY_SEEN_FAILURE, System.currentTimeMillis()).apply()
    }
}
