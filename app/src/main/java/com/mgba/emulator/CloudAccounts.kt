package com.mgba.emulator

import android.content.Context
import android.os.Handler
import android.os.Looper
import java.security.MessageDigest
import java.util.concurrent.Executors

/**
 * Google アカウントの切り替えへの対応（項目47）。
 *
 * ドライブ側の置き場所（アプリデータフォルダ）はアカウントごとに分かれて
 * いるので、データそのものが混ざることはない。混ざる恐れがあるのは端末側の
 * 同期の記録（SyncState の合意時刻・競合の控え、SyncMeta の更新端末の控え）で、
 * こちらはバックエンド単位でしか分かれていない。別のアカウントでサインイン
 * したまま同期すると、前の記録を根拠に「変わっていない」「競合」と誤認したり、
 * 前のアカウントのファイル ID を指す競合の控えが残ったりする。
 *
 * そこで、同期の記録の持ち主（アカウント）を "cloud_drive" に控え、
 * サインインしたアカウントが持ち主と違う間はクラウド同期を止める。
 * 設定画面に知らせを出し、利用者が切り替えを認めたら、現在の記録を
 * 前のアカウント用にしまい（アカウントのハッシュを鍵にした予備置き場）、
 * 新しいアカウント用の記録があれば取り出す（無ければ空から始める）。
 * アカウントを戻せば、記録もそのまま戻る（A → B → A で A の記録が復活する）。
 *
 * 対象の記録：
 *   "sync_state" の agreed_cloud / conflicts_cloud / diverged_cloud /
 *     departed_cloud / spaceblock_cloud / remoteRenames_cloud /
 *     renameNotices_cloud（クラウド向けの記録は全て。1つでも残ると、
 *     別アカウントのファイルを根拠に削除・付け替えが起きる）
 *   "sync_metadata" の device|cloud| で始まる控えと lastDevice|cloud
 *   "sync_extra" の shots_cloud（画面写真の控え）
 *   "cloud_resume"（再開可能アップロードのセッション）はアカウントに
 *     紐づくため、切り替え時にしまうのではなく消す。
 * 同期の履歴（SyncLog）は端末側の出来事の記録なので、アカウントでは分けない。
 */
object CloudAccounts {
    private const val PREFS_CLOUD = "cloud_drive"
    private const val KEY_ACCOUNT = "account"
    private const val KEY_OWNER = "spaceOwner"
    private const val KEY_PENDING_FROM = "pendingSwitchFrom"
    private const val KEY_UNRESOLVED = "accountUnresolved"

    private const val PREFS_STATE = "sync_state"
    private const val PREFS_META = "sync_metadata"
    private const val PREFS_EXTRA = "sync_extra"
    private const val PREFS_RESUME = "cloud_resume"
    private val STATE_KEYS = listOf(
        "agreed_cloud", "conflicts_cloud", "diverged_cloud", "departed_cloud",
        "spaceblock_cloud", "remoteRenames_cloud", "renameNotices_cloud", "deleted_cloud",
    )
    private const val META_PREFIX = "device|cloud|"
    private const val META_LAST = "lastDevice|cloud"
    private const val EXTRA_SHOTS = "shots_cloud"

    private val executor = Executors.newSingleThreadExecutor { r ->
        Thread(r, "cloud-account-switch").apply { isDaemon = true }
    }

    private fun cloudPrefs(context: Context) = context.getSharedPreferences(PREFS_CLOUD, Context.MODE_PRIVATE)

    // OS 復元で届いた型違いの保存値でも落ちない読み（型違い時は既定値。正規データでは通常の getter と同じ）
    private fun android.content.SharedPreferences.safeString(key: String): String? =
        runCatching { getString(key, null) }.getOrNull()
    private fun android.content.SharedPreferences.safeBoolean(key: String, def: Boolean): Boolean =
        runCatching { getBoolean(key, def) }.getOrDefault(def)

    /** 同期の記録の持ち主（アカウント）。まだ決まっていなければ null */
    fun owner(context: Context): String? =
        cloudPrefs(context).safeString(KEY_OWNER)?.takeIf { it.isNotEmpty() }

    /**
     * 切り替え待ちの前の持ち主。null でなければ、アカウントが変わっていて
     * 利用者の確認まではクラウド同期を止める状態。
     */
    fun pendingFrom(context: Context): String? =
        cloudPrefs(context).safeString(KEY_PENDING_FROM)?.takeIf { it.isNotEmpty() }

    /**
     * サインインが済んだときに CloudSync から呼ぶ。[email] は接続したアカウント。
     * アドレスが取れていないサインイン（空・「@」無し）では判定しない。
     * 持ち主が未定なら、このアカウントを持ち主として引き受ける（初回は知らせなし）。
     * 持ち主と違うアカウントなら切り替え待ちにし、持ち主へ戻ったのなら待ちを消す。
     */
    fun noteSignIn(context: Context, email: String) {
        val clean = email.trim()
        if (clean.isEmpty() || '@' !in clean) return
        val p = cloudPrefs(context)
        val cur = owner(context)
        when {
            cur == null -> p.edit().putString(KEY_OWNER, clean).remove(KEY_UNRESOLVED).apply()
            cur == clean -> p.edit().remove(KEY_PENDING_FROM).remove(KEY_UNRESOLVED).apply()
            else -> p.edit().putString(KEY_PENDING_FROM, cur).remove(KEY_UNRESOLVED).apply()
        }
    }

    /**
     * アカウントのアドレスがどこからも取れなかったサインイン。
     * 仮の識別子を持ち主に据えることはしない（据えると、後で本物の
     * アドレスが取れたときに「別アカウントへの切り替え」と誤認され、
     * 仮の期間に積まれた記録が退避・消去されてしまう）。
     * 代わりに、持ち主が確定するまで切り替え判定を保留し、その間は
     * クラウド同期を止める。持ち主が既に居る場合は切り替え待ちも立て、
     * 設定画面の知らせから利用者が判断できるようにする。
     */
    fun noteSignInUnknown(context: Context) {
        val p = cloudPrefs(context)
        val cur = owner(context)
        val e = p.edit().putBoolean(KEY_UNRESOLVED, true)
        if (cur != null && pendingFrom(context) == null) e.putString(KEY_PENDING_FROM, cur)
        e.apply()
    }

    /** アカウントが確定していない（保留中）かどうか */
    fun unresolved(context: Context): Boolean =
        cloudPrefs(context).safeBoolean(KEY_UNRESOLVED, false)

    /**
     * クラウド同期を止めるべき状態か。切り替え待ちと、アカウント未確定の
     * 保留のどちらかであれば止める（記録の持ち主が分からないまま同期すると、
     * 別アカウントの記録で判断してしまうため）。
     */
    fun syncHeld(context: Context): Boolean =
        pendingFrom(context) != null || unresolved(context)

    /** サインアウト時に保留だけを解く（持ち主の記録は従来どおり残す） */
    fun clearUnresolved(context: Context) {
        cloudPrefs(context).edit().remove(KEY_UNRESOLVED).apply()
    }

    /**
     * 切り替え待ちだけを解く（F-211）。サインアウトした時点で待ちは意味を
     * 失う：次にサインインしたときに、持ち主と違えば [noteSignIn] が待ちを
     * 立て直す。待ちを残したままだと、サインアウト中は承認もできず状態が
     * 固定されてしまう。持ち主の記録は従来どおり残す。
     */
    fun clearPending(context: Context) {
        cloudPrefs(context).edit().remove(KEY_PENDING_FROM).apply()
    }

    /**
     * 切り替えの実行（設定画面の確認から呼ぶ）。同期と同じ鍵（SyncLock）の
     * 内側で記録を入れ替え、終わったら [onDone] をメインの糸で呼ぶ。
     */
    fun acknowledge(context: Context, onDone: () -> Unit) {
        val app = context.applicationContext
        executor.execute {
            SyncLock.lock.lock()
            try {
                runCatching { swap(app) }
            } finally {
                SyncLock.lock.unlock()
            }
            Handler(Looper.getMainLooper()).post { onDone() }
        }
    }

    /** 記録の入れ替え。前の持ち主の記録をしまい、今のアカウントの記録を取り出す */
    private fun swap(context: Context) {
        val from = pendingFrom(context) ?: return
        val to = cloudPrefs(context).safeString(KEY_ACCOUNT)?.takeIf { it.isNotEmpty() }
        if (to == null) {
            // サインアウト中の承認：入れ替える先が無いので、記録は今の持ち主の
            // ままにして待ちだけを解く（F-211）
            cloudPrefs(context).edit().remove(KEY_PENDING_FROM).remove(KEY_UNRESOLVED).apply()
            return
        }
        if (from == to) {
            cloudPrefs(context).edit().remove(KEY_PENDING_FROM).remove(KEY_UNRESOLVED).apply()
            return
        }
        // 切り替え先の予備置き場がある＝そのアカウントで同期したことがある、
        // という証拠（初回判定の引き継ぎに使う）
        val hadArchive = STATE_KEYS.any {
            context.getSharedPreferences(PREFS_STATE, Context.MODE_PRIVATE)
                .safeString(archivePrefix(to) + it) != null
        }
        archive(context, from)
        restore(context, to)
        // 再開可能アップロードのセッションは前のアカウントのものなので消す
        runCatching {
            context.getSharedPreferences(PREFS_RESUME, Context.MODE_PRIVATE).edit().clear().apply()
        }
        cloudPrefs(context).edit().putString(KEY_OWNER, to).remove(KEY_PENDING_FROM).remove(KEY_UNRESOLVED).apply()
        // 切り替え先に以前の同期の記録があるなら、そのアカウントの同期先は
        // 初回扱いにしない（A → B → A で A に画面が再び出ないように）
        if (hadArchive) SyncFirstSetup.noteCompleted(context, SyncState.BACKEND_CLOUD)
    }

    /** アカウントの予備置き場の鍵（アドレスそのものは鍵に残さない） */
    private fun accountKey(email: String): String {
        val d = MessageDigest.getInstance("SHA-256")
            .digest(email.trim().lowercase().toByteArray(Charsets.UTF_8))
        return d.joinToString("") { "%02x".format(it) }.substring(0, 16)
    }

    private fun archivePrefix(email: String) = "acct|" + accountKey(email) + "|"

    /** いま有効な記録を [email] 用の予備置き場へしまう */
    private fun archive(context: Context, email: String) {
        val prefix = archivePrefix(email)
        val st = context.getSharedPreferences(PREFS_STATE, Context.MODE_PRIVATE)
        val se = st.edit()
        for (k in STATE_KEYS) {
            val v = st.safeString(k)
            if (v != null) se.putString(prefix + k, v) else se.remove(prefix + k)
        }
        se.apply()
        val mt = context.getSharedPreferences(PREFS_META, Context.MODE_PRIVATE)
        val snapshot = mt.all
        val me = mt.edit()
        for (k in snapshot.keys) if (k.startsWith(prefix)) me.remove(k)
        for ((k, v) in snapshot) {
            if ((k.startsWith(META_PREFIX) || k == META_LAST) && v is String) me.putString(prefix + k, v)
        }
        me.apply()
        val xt = context.getSharedPreferences(PREFS_EXTRA, Context.MODE_PRIVATE)
        val xv = xt.safeString(EXTRA_SHOTS)
        val xe = xt.edit()
        if (xv != null) xe.putString(prefix + EXTRA_SHOTS, xv) else xe.remove(prefix + EXTRA_SHOTS)
        xe.apply()
    }

    /** [email] 用の予備置き場から記録を取り出す。無ければ有効な記録を空にする */
    private fun restore(context: Context, email: String) {
        val prefix = archivePrefix(email)
        val st = context.getSharedPreferences(PREFS_STATE, Context.MODE_PRIVATE)
        val se = st.edit()
        for (k in STATE_KEYS) {
            val v = st.safeString(prefix + k)
            if (v != null) se.putString(k, v) else se.remove(k)
        }
        se.apply()
        val mt = context.getSharedPreferences(PREFS_META, Context.MODE_PRIVATE)
        val snapshot = mt.all
        val me = mt.edit()
        for (k in snapshot.keys) if (k.startsWith(META_PREFIX) || k == META_LAST) me.remove(k)
        for ((k, v) in snapshot) {
            if (k.startsWith(prefix) && v is String) me.putString(k.removePrefix(prefix), v)
        }
        me.apply()
        val xt = context.getSharedPreferences(PREFS_EXTRA, Context.MODE_PRIVATE)
        val xv = xt.safeString(prefix + EXTRA_SHOTS)
        val xe = xt.edit()
        if (xv != null) xe.putString(EXTRA_SHOTS, xv) else xe.remove(EXTRA_SHOTS)
        xe.apply()
    }
}
