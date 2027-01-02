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
 * （[pendingFailure] / [markFailureSeen]）。ライブラリ側の差し込みは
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
    /** 同期以外の操作の記録（閲覧削除・孤児削除・接続テスト・版の整理と復元・
     *  自動同期の見送り）。実行の記録とは別枠で残し、成否の知らせの対象にもしない */
    const val KIND_OP = "op"

    const val MAX_ENTRIES = 100

    private const val PREFS = "sync_log"
    private const val KEY_SEEN_FAILURE = "seenFailureAt"
    private const val KEY_SEEN_SUCCESS = "seenSuccessAt"

    /** 見た印はバックエンドごとに持つ（全体で 1 つだと、1 つの同期先の失敗を
     * 見ただけで他の同期先の失敗まで見たことになってしまうため）。
     * 移行前の全体の印も下限として読む（既に見た失敗が再び出ないように） */
    private fun seenFailureKey(backend: String) = "seenFailureAt_$backend"
    private fun seenSuccessKey(backend: String) = "seenSuccessAt_$backend"

    private fun seenFailureAt(context: Context, backend: String): Long = maxOf(
        runCatching { prefs(context).getLong(seenFailureKey(backend), 0L) }.getOrDefault(0L),
        runCatching { prefs(context).getLong(KEY_SEEN_FAILURE, 0L) }.getOrDefault(0L)
    )

    private fun seenSuccessAt(context: Context, backend: String): Long = maxOf(
        runCatching { prefs(context).getLong(seenSuccessKey(backend), 0L) }.getOrDefault(0L),
        runCatching { prefs(context).getLong(KEY_SEEN_SUCCESS, 0L) }.getOrDefault(0L)
    )

    private val URL_RE = Regex("https?://\\S+")
    private val MAIL_RE = Regex("[A-Za-z0-9._%+\\-]+@[A-Za-z0-9.\\-]+\\.[A-Za-z]{2,}")

    /** 記録へ残す文から、URL とメールアドレスを伏せる（例外の文に混ざることがあるため） */
    fun redact(text: String): String = text.replace(URL_RE, "(url)").replace(MAIL_RE, "(mail)")

    /** 失敗の理由の符号（表示のときに言葉へ直す。生の詳細は符号の後ろに "|" で添える） */
    const val REASON_PARTIAL = "partial"
    const val REASON_AUTH = "auth"
    const val REASON_UNREACHABLE = "unreachable"
    const val REASON_NOT_FOUND = "notfound"
    const val REASON_NOT_SIGNED_IN = "notsignedin"
    const val REASON_ACCOUNT_PENDING = "accountpending"
    const val REASON_SPACE = "space"
    const val REASON_NOT_CONFIGURED = "notconfigured"
    /** サインイン済みだがログイン情報（トークン）の取得に失敗した */
    const val REASON_TOKEN = "token"
    const val REASON_ERROR = "error"
    /** 実行の途中でプロセスが落とされ、結果が残らなかった実行 */
    const val REASON_INTERRUPTED = "interrupted"
    /** 展開できなかった圧縮形ステート（壊れた MGBZ1）を受けた */
    const val REASON_PACKED_BROKEN = "packedbroken"
    /** 自動同期の見送りの理由：バッテリーの門番 */
    const val REASON_BATTERY = "battery"
    /** 自動同期の見送りの理由：充電中のみ */
    const val REASON_CHARGING = "charging"
    /** 自動同期の見送りの理由：Wi-Fi のみ */
    const val REASON_WIFI = "wifi"
    /** モバイル通信の警告で確認待ちのため見送った */
    const val REASON_MOBILE = "mobile"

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

    /** 実行の記録専用の置き場所（ファイル単位の記録とは枠を分ける：
     *  1 回の実行で 100 件超の転送があっても、実行の記録が押し出されないため） */
    private fun runsKey(backend: String) = "runs_$backend"

    private fun keyFor(backend: String, kind: String) =
        if (kind == KIND_RUN) runsKey(backend) else key(backend)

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
        val k = keyFor(backend, kind)
        val arr = readArray(context, k)
        val next = JSONArray()
        next.put(JSONObject()
            .put("t", System.currentTimeMillis())
            .put("k", kind)
            .put("f", folder)
            .put("n", name)
            .put("ok", ok)
            .put("d", redact(detail))
            .put("e", redact(reason))
            .put("up", upCount)
            .put("dn", downCount)
            .put("m", manual))
        var i = 0
        while (i < arr.length() && next.length() < MAX_ENTRIES) {
            arr.optJSONObject(i)?.let { next.put(it) }
            i++
        }
        prefs(context).edit().putString(k, next.toString()).apply()
    }

    private fun readArray(context: Context, k: String): JSONArray {
        // 型の違う値が入っている（外部から書かれた）場合も落ちないようにする
        val raw = runCatching { prefs(context).getString(k, null) }.getOrNull() ?: return JSONArray()
        return runCatching { JSONArray(raw) }.getOrElse {
            // 壊れた記録は、黙って空として上書きせず原文を退避しておく
            stashCorrupt(context, k, raw)
            JSONArray()
        }
    }

    /** 解釈できなかった記録の原文の退避（同じ原文は 1 回だけ。復旧の材料） */
    private fun stashCorrupt(context: Context, k: String, raw: String) {
        runCatching {
            val p = prefs(context)
            val ck = "corrupt_$k"
            if (p.getString(ck, null) != raw) p.edit().putString(ck, raw).apply()
        }
    }

    private fun parseEntries(arr: JSONArray): List<Entry> {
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

    /** 新しい順の一覧（実行の記録とファイル単位の記録を時刻順に混ぜて返す） */
    @Synchronized
    fun entries(context: Context, backend: String): List<Entry> {
        val out = ArrayList<Entry>()
        out += parseEntries(readArray(context, runsKey(backend)))
        out += parseEntries(readArray(context, key(backend)))
        return out.sortedByDescending { it.time }
    }

    // ---- 実行中・見送りの控え ----

    private fun runningKey(backend: String) = "running_$backend"

    /** 実行の開始の印（終われば [noteRunFinished] で落とす。残っていたら中断された実行） */
    fun noteRunStarted(context: Context, backend: String) {
        runCatching {
            prefs(context).edit().putLong(runningKey(backend), System.currentTimeMillis()).apply()
        }
    }

    /** 実行の終了の印落とし（結果の記録は呼び出し側が従来どおり残す） */
    fun noteRunFinished(context: Context, backend: String) {
        runCatching { prefs(context).edit().remove(runningKey(backend)).apply() }
    }

    /**
     * 起動時の後片付け：開始の印だけが残っている実行は、途中でプロセスが
     * 落とされて結果が残らなかった実行なので、その旨を実行の記録として残す
     * （設定画面が前回の成功を表示し続ける食い違いを防ぐ）。
     */
    @Synchronized
    fun sweepInterrupted(context: Context) {
        val p = prefs(context)
        val marked = p.all.keys.filter { it.startsWith("running_") }
        if (marked.isEmpty()) return
        val e = p.edit()
        for (k in marked) e.remove(k)
        e.apply()
        for (k in marked) {
            val backend = k.removePrefix("running_")
            record(context, backend, KIND_RUN, "", "", false, "interrupted",
                encodeReason(REASON_INTERRUPTED))
        }
    }

    /**
     * 自動同期の門番での見送りの記録。見送りは頻繁に起きるので、同じ理由の
     * 見送りが新しい順の先頭にある間は記録しない（1 件にまとめる）。
     */
    @Synchronized
    fun noteGateSkip(context: Context, backend: String, code: String) {
        runCatching {
            val latest = entries(context, backend).firstOrNull { it.kind == KIND_OP }
            if (latest != null && latest.detail == "skipped:$code" &&
                System.currentTimeMillis() - latest.time < 3600_000L
            ) return
            record(context, backend, KIND_OP, "", "", false, "skipped:$code", encodeReason(code))
        }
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
            // 見た印はバックエンドごと：その同期先で見た時刻より新しい失敗だけ出す
            if (!latest.ok && latest.time > seenFailureAt(context, backend)) return PendingFailure(backend, latest)
        }
        return null
    }

    /** 1 つのバックエンド分の記録をまとめて消す（フォルダ同期先を取り除いたとき） */
    @Synchronized
    fun clearBackend(context: Context, backend: String) {
        prefs(context).edit().remove(key(backend)).remove(runsKey(backend))
            .remove(runningKey(backend))
            .remove(seenFailureKey(backend)).remove(seenSuccessKey(backend))
            .remove(spaceNoticeKey(backend)).apply()
    }

    /** 全バックエンド分の記録をまとめて消す（記録の画面の「全て消す」用） */
    @Synchronized
    fun clearAll(context: Context) {
        val p = prefs(context)
        val e = p.edit()
        for (k in p.all.keys) {
            if (k.startsWith("entries_") || k.startsWith("runs_") || k.startsWith("running_") ||
                k.startsWith("seenFailureAt") || k.startsWith("seenSuccessAt") || k.startsWith("spaceNotice_")
            ) e.remove(k)
        }
        e.apply()
    }

    /** まだ知らせていない失敗があるバックエンド（[pendingFailure] のバックエンドだけ版） */
    fun pendingFailureBackend(context: Context): String? = pendingFailure(context)?.backend

    /**
     * 失敗のお知らせを実際に見た印。そのバックエンド分だけに付け、時刻は
     * 出した失敗の記録の時刻にする（ダイアログを開いている間に来た新しい
     * 失敗まで見たことにしないため）。
     */
    fun markFailureSeen(context: Context, backend: String, entryTime: Long) {
        prefs(context).edit().putLong(seenFailureKey(backend), entryTime).apply()
    }

    // ---- 容量不足の知らせの重なり防止 ----

    private fun spaceNoticeKey(backend: String) = "spaceNotice_$backend"

    /** そのバックエンドで、同じ要る量・空きの容量不足を既に知らせたか */
    fun spaceNoticeAlreadyShown(context: Context, backend: String, needed: Long, free: Long): Boolean =
        runCatching { prefs(context).getString(spaceNoticeKey(backend), null) }.getOrNull() == "$needed:$free"

    /** 容量不足を知らせた印（要る量・空きが変わったら再び知らせる） */
    fun noteSpaceNoticeShown(context: Context, backend: String, needed: Long, free: Long) {
        prefs(context).edit().putString(spaceNoticeKey(backend), "$needed:$free").apply()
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
        // フォルダ同期先（従来分と追加分）も対象に含める
        val backends = ArrayList<String>()
        backends += SyncState.BACKEND_CLOUD
        backends += SyncState.BACKEND_NAS
        backends += SyncState.BACKEND_FOLDER
        for (key in prefs(context).all.keys) {
            if (key.startsWith("entries_folder#")) backends += key.removePrefix("entries_")
        }
        for (backend in backends) {
            val seen = seenSuccessAt(context, backend)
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

    /** 成功のお知らせを実際に見た印（そのバックエンド分だけ・出した記録の時刻で付ける） */
    fun markSuccessSeen(context: Context, backend: String, entryTime: Long) {
        prefs(context).edit().putLong(seenSuccessKey(backend), entryTime).apply()
    }
}
