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
 * （[pendingFailure] / [markFailuresSeen]）。ライブラリ側の差し込みは
 * MainActivity の onResume（SyncUi.presentConflictsIfAny の隣）が受け口で、
 * 理由つきのダイアログ（SyncUi.presentFailureIfAny）で知らせる。
 * 実行の失敗には理由（[Entry.reason]：符号＋生の詳細）も残し、ダイアログと
 * この記録の画面の両方で言葉に直して出す。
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
    private const val KEY_SEEN_SUCCESS = "seenSuccessAt"

    /** 失敗の理由の符号（表示のときに言葉へ直す。生の詳細は符号の後ろに "|" で添える） */
    const val REASON_PARTIAL = "partial"
    const val REASON_AUTH = "auth"
    const val REASON_UNREACHABLE = "unreachable"
    const val REASON_NOT_FOUND = "notfound"
    const val REASON_NOT_SIGNED_IN = "notsignedin"
    const val REASON_ACCOUNT_PENDING = "accountpending"
    const val REASON_SPACE = "space"
    const val REASON_NOT_CONFIGURED = "notconfigured"
    const val REASON_ERROR = "error"

    /** 理由の符号と生の詳細（例外の文など）を、記録に残す 1 本の形にまとめる */
    fun encodeReason(code: String, raw: String = ""): String {
        val clean = raw.replace('\n', ' ').replace('|', '/').trim().take(300)
        return if (clean.isEmpty()) code else "$code|$clean"
    }

    /** 記録した理由の符号の部分 */
    fun reasonCode(reason: String): String = reason.substringBefore('|')

    /** 記録した理由の生の詳細の部分（無ければ空） */
    fun reasonRaw(reason: String): String = reason.substringAfter('|', "")

    data class Entry(
        val time: Long,
        val kind: String,
        val folder: String,
        val name: String,
        val ok: Boolean,
        /** 実行の再試行回数や、照合の送り直し回数などの補足（表示用。そのまま出す） */
        val detail: String,
        /** 失敗の理由（符号＋生の詳細。[encodeReason] の形。成功の記録では空） */
        val reason: String = "",
        /** その実行で送った件数（実行の成功の記録だけ。数えていないときは -1） */
        val up: Int = -1,
        /** その実行で受けた件数（実行の成功の記録だけ。数えていないときは -1） */
        val down: Int = -1,
        /** 利用者が明示的に始めた実行か（成功のお知らせを出すのは手動のときだけ。
         *  印の無い古い記録は自動扱いにする） */
        val manual: Boolean = false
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
        detail: String = "",
        reason: String = "",
        upCount: Int = -1,
        downCount: Int = -1,
        manual: Boolean = false
    ) {
        val arr = readArray(context, backend)
        val next = JSONArray()
        next.put(JSONObject()
            .put("t", System.currentTimeMillis())
            .put("k", kind)
            .put("f", folder)
            .put("n", name)
            .put("ok", ok)
            .put("d", detail)
            .put("e", reason)
            .put("up", upCount)
            .put("dn", downCount)
            .put("m", manual))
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
                o.optString("n"), o.optBoolean("ok", true), o.optString("d"),
                o.optString("e"), o.optInt("up", -1), o.optInt("dn", -1),
                o.optBoolean("m", false)
            )
        }
        return out
    }

    /** まだ知らせていない失敗（バックエンドと、その失敗の記録） */
    data class PendingFailure(val backend: String, val entry: Entry)

    /**
     * まだ知らせていない失敗（クラウド→NAS→フォルダの順で最初の 1 つ）。
     * そのバックエンドの最新の実行が失敗で、最後に見たと記録した時刻より
     * 新しければ知らせる。最新の実行が成功なら、それより前の失敗は成功で
     * 消えたものとして知らせない（古い失敗が起動のたびに出るのを防ぐ）。
     */
    fun pendingFailure(context: Context): PendingFailure? {
        val seen = prefs(context).getLong(KEY_SEEN_FAILURE, 0L)
        // 追加のフォルダ同期先（"folder#<番号>"）の失敗も拾うため、記録の保存先を走査する
        val backends = ArrayList<String>()
        backends += SyncState.BACKEND_CLOUD
        backends += SyncState.BACKEND_NAS
        backends += SyncState.BACKEND_FOLDER
        for (key in prefs(context).all.keys) {
            if (key.startsWith("entries_folder#")) backends += key.removePrefix("entries_")
        }
        for (backend in backends) {
            val latest = entries(context, backend).firstOrNull { it.kind == KIND_RUN } ?: continue
            if (!latest.ok && latest.time > seen) return PendingFailure(backend, latest)
        }
        return null
    }

    /** 1 つのバックエンド分の記録をまとめて消す（フォルダ同期先を取り除いたとき） */
    @Synchronized
    fun clearBackend(context: Context, backend: String) {
        prefs(context).edit().remove(key(backend)).apply()
    }

    /** まだ知らせていない失敗があるバックエンド（[pendingFailure] のバックエンドだけ版） */
    fun pendingFailureBackend(context: Context): String? = pendingFailure(context)?.backend

    /** 失敗のお知らせを出した（またはライブラリで確認した）印 */
    fun markFailuresSeen(context: Context) {
        prefs(context).edit().putLong(KEY_SEEN_FAILURE, System.currentTimeMillis()).apply()
    }

    /** まだ知らせていない成功（バックエンドと、その成功の記録） */
    data class PendingSuccess(val backend: String, val entry: Entry)

    /**
     * まだ知らせていない同期の成功（クラウド→NAS の順で最初の 1 つ）。
     * 対象は件数を数えて記録した実行の成功のうち、利用者が明示的に始めた
     * （手動の）実行だけ。自動同期の成功は知らせない（記録には従来どおり残る）。
     * 新しい順に実行の記録をたどり、自動の成功は読み飛ばす。途中で失敗の
     * 実行があれば、それより前の成功はその失敗に譲る（知らせない）。
     * 既に見た印より新しい手動の成功が無ければ null。
     */
    fun pendingSuccess(context: Context): PendingSuccess? {
        val seen = prefs(context).getLong(KEY_SEEN_SUCCESS, 0L)
        for (backend in listOf(SyncState.BACKEND_CLOUD, SyncState.BACKEND_NAS)) {
            for (entry in entries(context, backend)) {
                if (entry.kind != KIND_RUN) continue
                if (!entry.ok) break // 新しい失敗があれば、それより前の成功は出さない
                if (entry.up < 0) continue // 件数を数えていない実行は対象外（従来どおり）
                if (!entry.manual) continue // 自動同期の成功は無音（読み飛ばす）
                if (entry.time > seen) return PendingSuccess(backend, entry)
                break // 既に見た手動の成功。それより前はもっと古い
            }
        }
        return null
    }

    /** 成功のお知らせを出した印 */
    fun markSuccessesSeen(context: Context) {
        prefs(context).edit().putLong(KEY_SEEN_SUCCESS, System.currentTimeMillis()).apply()
    }
}
