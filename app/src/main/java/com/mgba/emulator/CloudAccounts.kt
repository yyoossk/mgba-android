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
 *   "sync_state" の agreed_cloud / conflicts_cloud
 *   "sync_metadata" の device|cloud| で始まる控えと lastDevice|cloud
 * 同期の履歴（SyncLog）は端末側の出来事の記録なので、アカウントでは分けない。
 */
object CloudAccounts {
    private const val PREFS_CLOUD = "cloud_drive"
    private const val KEY_ACCOUNT = "account"
    private const val KEY_OWNER = "spaceOwner"
    private const val KEY_PENDING_FROM = "pendingSwitchFrom"

    private const val PREFS_STATE = "sync_state"
    private const val PREFS_META = "sync_metadata"
    private val STATE_KEYS = listOf("agreed_cloud", "conflicts_cloud")
    private const val META_PREFIX = "device|cloud|"
    private const val META_LAST = "lastDevice|cloud"

    private val executor = Executors.newSingleThreadExecutor { r ->
        Thread(r, "cloud-account-switch").apply { isDaemon = true }
    }

    private fun cloudPrefs(context: Context) = context.getSharedPreferences(PREFS_CLOUD, Context.MODE_PRIVATE)

    /** 同期の記録の持ち主（アカウント）。まだ決まっていなければ null */
    fun owner(context: Context): String? =
        cloudPrefs(context).getString(KEY_OWNER, null)?.takeIf { it.isNotEmpty() }

    /**
     * 切り替え待ちの前の持ち主。null でなければ、アカウントが変わっていて
     * 利用者の確認まではクラウド同期を止める状態。
     */
    fun pendingFrom(context: Context): String? =
        cloudPrefs(context).getString(KEY_PENDING_FROM, null)?.takeIf { it.isNotEmpty() }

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
            cur == null -> p.edit().putString(KEY_OWNER, clean).apply()
            cur == clean -> p.edit().remove(KEY_PENDING_FROM).apply()
            else -> p.edit().putString(KEY_PENDING_FROM, cur).apply()
        }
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
        val to = cloudPrefs(context).getString(KEY_ACCOUNT, null)?.takeIf { it.isNotEmpty() } ?: return
        if (from == to) {
            cloudPrefs(context).edit().remove(KEY_PENDING_FROM).apply()
            return
        }
        archive(context, from)
        restore(context, to)
        cloudPrefs(context).edit().putString(KEY_OWNER, to).remove(KEY_PENDING_FROM).apply()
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
            val v = st.getString(k, null)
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
    }

    /** [email] 用の予備置き場から記録を取り出す。無ければ有効な記録を空にする */
    private fun restore(context: Context, email: String) {
        val prefix = archivePrefix(email)
        val st = context.getSharedPreferences(PREFS_STATE, Context.MODE_PRIVATE)
        val se = st.edit()
        for (k in STATE_KEYS) {
            val v = st.getString(prefix + k, null)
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
    }
}
