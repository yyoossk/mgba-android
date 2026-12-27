package com.mgba.emulator

import android.content.Context
import android.content.SharedPreferences
import androidx.appcompat.app.AppCompatDelegate
import androidx.core.os.LocaleListCompat
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

/**
 * 設定のバックアップと復元（1 つの JSON ファイル）。
 *
 * 対象は設定だけ：共通の設定（prefs_v2）・ゲームごとの設定（game_*）・ライブラリ（お気に入り・
 * コレクション）・遊んだ記録（roms）・フレンド（friends）・通信の設定（net）・クラウド同期の
 * 設定（cloud_drive）・NAS 同期の設定（nas_smb）・フォルダ同期の設定（folder_sync）・同期の
 * 間隔など（sync_extra）・ログ／チートのフォルダ設定（crashlog / cheatdb）。
 * アプリの言語も入れる。言語は保存場所ではなく AppCompat 側（setApplicationLocales）に
 * 保存されるので、JSON の "locales"（言語タグ、空文字は端末の言語に合わせる）に分けて持ち、
 * 復元では setApplicationLocales で適用する。"locales" が無い旧版のバックアップでは
 * 言語を変えない。
 * ROM・セーブデータ・セーブステートのファイル自体は入れない（そちらは別の仕組みとクラウド同期がある）。
 *
 * 対象外の保存場所：
 *   rom_crc    … ROM の CRC のキャッシュ（名前と大きさから自動で作り直せる）
 *   cart_labels … ラベルの一度きりの移行フラグだけ（設定ではない）
 * RetroAchievements のパスワードとトークン（raPassword / raToken）は資格情報なので
 * 書き出さず、復元でも今の値を消さない。保存場所は全体設定（prefs_v2）とは別の
 * 専用の保存場所（ra_credentials）で、そもそもバックアップの対象に含めない。
 * 念のため、キー単位の除外も両方の保存場所について残してある。
 *
 * 形式：{ "format": "mgba-settings-backup", "version": 1, "app": パッケージ名,
 *        "appVersion": 版, "created": ミリ秒, "locales": 言語タグ（任意）,
 *        "stores": { ストア名: { キー: {"t": 型, "v": 値} } } }
 * 型は s=文字列 i=整数 l=長い整数 f=小数 b=真偽 ss=文字列の組。
 * 読み込みは全体を検証してからでないと何も変えない。形式の版が新しいものは断る。
 */
object SettingsBackup {
    private const val FORMAT = "mgba-settings-backup"
    private const val FORMAT_VERSION = 1
    const val FILE_NAME = "mgba_settings_backup.json"

    /** 読み込みで受け付ける大きさの上限（設定だけなので十分すぎる大きさ） */
    const val MAX_BYTES = 16 * 1024 * 1024
    private const val MAX_ENTRIES = 100_000

    /** 常に対象にする保存場所（空でも書き出し、復元では空に戻す） */
    private val FIXED_STORES = listOf("prefs_v2", "library", "roms", "friends", "net", "cloud_drive", "nas_smb", "folder_sync", "sync_extra", "crashlog", "cheatdb")

    /** 書き出さず、復元でも今の値を残すキー（資格情報） */
    private val EXCLUDED_KEYS = mapOf(
        "prefs_v2" to setOf("raPassword", "raToken"),
        GameConfig.RA_PREFS_NAME to setOf("raPassword", "raToken")
    )

    /**
     * クラウド同期の保存場所で、書き出さず復元でも今の値を残すキー。
     * アカウントのアドレスそのものと、アカウント切り替えの控え一式
     * （持ち主・切り替え元・アカウントごとの保管 "acct|…"）は、設定の
     * バックアップへ混ぜない（別の端末へ設定を持ち運んだとき、同期の
     * 持ち主まで移ってしまうため）。
     */
    private val CLOUD_EXCLUDED_KEYS = setOf("account", "spaceOwner", "pendingSwitchFrom", "accountUnresolved")

    /**
     * sync_extra の中で、書き出さず復元でも今の値を残すキーの接頭辞。
     * "acct|" で始まるのはアカウントごとの予備置き場（CloudAccounts が
     * アカウント連携として分けて残す控え）で、cloud_drive 側の同じ接頭辞と
     * 同じくアカウント連携そのものなので、設定のバックアップへ混ぜない。
     */
    private const val EXTRA_ACCOUNT_PREFIX = "acct|"

    private fun isExcludedKey(store: String, key: String): Boolean {
        if (key in (EXCLUDED_KEYS[store] ?: emptySet())) return true
        if (store == "cloud_drive" && (key in CLOUD_EXCLUDED_KEYS || key.startsWith("acct|"))) return true
        if (store == "sync_extra" && key.startsWith(EXTRA_ACCOUNT_PREFIX)) return true
        return false
    }

    /** ゲームごとの設定のストア名として受け付ける形（パスの文字は入れない） */
    private val GAME_STORE = Regex("game_[A-Za-z0-9_.\\-]+")

    /** 型つきの値 1 つ */
    class Entry(val type: String, val value: Any)

    /**
     * 検証済みのバックアップ。
     * locales は言語タグ（空文字は端末の言語に合わせる）。ファイルに "locales" が
     * 無い旧版では null で、復元では言語を変えない。
     */
    class Parsed(val appVersion: String, val created: Long, val stores: Map<String, Map<String, Entry>>, val locales: String? = null)

    sealed class Result {
        class Ok(val parsed: Parsed) : Result()
        object NotBackup : Result()
        object NewerVersion : Result()
    }

    // ---------- 集める・書き出す（純粋な変換） ----------

    /** 保存場所ごとの中身（キー → 値）を JSON 文字列にする。locales は言語タグ（null なら入れない） */
    fun encode(stores: Map<String, Map<String, Any?>>, app: String, appVersion: String, created: Long, locales: String? = null): String {
        val storesJson = JSONObject()
        for ((name, entries) in stores) {
            val storeJson = JSONObject()
            for ((key, value) in entries) {
                val e = entryOf(value) ?: continue // 対応しない型と null は入れない（読み戻しても既定値になる）
                val o = JSONObject()
                o.put("t", e.type.toString())
                when (e.type) {
                    "s" -> o.put("v", e.value as String)
                    "i" -> o.put("v", e.value as Int)
                    "l" -> o.put("v", e.value as Long)
                    "f" -> o.put("v", (e.value as Float).toDouble())
                    "b" -> o.put("v", e.value as Boolean)
                    "ss" -> o.put("v", JSONArray((e.value as Set<*>).map { it.toString() }.sorted()))
                }
                storeJson.put(key, o)
            }
            storesJson.put(name, storeJson)
        }
        val root = JSONObject()
        root.put("format", FORMAT)
        root.put("version", FORMAT_VERSION)
        root.put("app", app)
        root.put("appVersion", appVersion)
        root.put("created", created)
        if (locales != null) root.put("locales", locales)
        root.put("stores", storesJson)
        return root.toString(2)
    }

    private fun entryOf(value: Any?): Entry? = when (value) {
        is String -> Entry("s", value)
        is Int -> Entry("i", value)
        is Long -> Entry("l", value)
        is Float -> Entry("f", value)
        is Boolean -> Entry("b", value)
        is Set<*> -> if (value.all { it is String }) Entry("ss", value.filterIsInstance<String>().toSet()) else null
        else -> null
    }

    // ---------- 読み込み・検証（全体を通してからでないと Ok にならない） ----------

    fun decode(text: String): Result {
        if (text.isEmpty() || text.length > MAX_BYTES) return Result.NotBackup
        val root = runCatching { JSONObject(text) }.getOrNull() ?: return Result.NotBackup
        if (root.optString("format", "") != FORMAT) return Result.NotBackup
        val version = root.opt("version") as? Number ?: return Result.NotBackup
        if (version.toDouble() != version.toLong().toDouble()) return Result.NotBackup
        if (version.toLong() > FORMAT_VERSION) return Result.NewerVersion
        if (version.toLong() < 1) return Result.NotBackup
        // 言語タグは任意。文字列でない形が入っていたらバックアップとして扱わない。
        // キー自体が無い旧版では null（復元で言語を変えない）。
        val localesRaw = root.opt("locales")
        val locales: String? = when {
            localesRaw == null || localesRaw == JSONObject.NULL -> null
            localesRaw is String -> localesRaw
            else -> return Result.NotBackup
        }
        val storesJson = root.optJSONObject("stores") ?: return Result.NotBackup
        val stores = LinkedHashMap<String, Map<String, Entry>>()
        var total = 0
        val names = storesJson.keys()
        while (names.hasNext()) {
            val name = names.next()
            if (name !in FIXED_STORES && !GAME_STORE.matches(name)) continue // 知らない保存場所は飛ばす（古い版でも読める分だけ戻す）
            val storeJson = storesJson.optJSONObject(name) ?: return Result.NotBackup
            val entries = LinkedHashMap<String, Entry>()
            val keys = storeJson.keys()
            while (keys.hasNext()) {
                val key = keys.next()
                val e = parseEntry(storeJson.opt(key)) ?: return Result.NotBackup
                entries[key] = e
                if (++total > MAX_ENTRIES) return Result.NotBackup
            }
            stores[name] = entries
        }
        return Result.Ok(Parsed(root.optString("appVersion", ""), (root.opt("created") as? Number)?.toLong() ?: 0L, stores, locales))
    }

    private fun parseEntry(raw: Any?): Entry? {
        val o = raw as? JSONObject ?: return null
        val v = o.opt("v") ?: return null
        return when (o.optString("t", "")) {
            "s" -> (v as? String)?.let { Entry("s", it) }
            "i" -> (v as? Number)?.let { n -> if (isIntegral(n) && n.toLong() in Int.MIN_VALUE..Int.MAX_VALUE) Entry("i", n.toInt()) else null }
            "l" -> (v as? Number)?.let { n -> if (isIntegral(n)) Entry("l", n.toLong()) else null }
            "f" -> (v as? Number)?.let { Entry("f", it.toFloat()) }
            "b" -> (v as? Boolean)?.let { Entry("b", it) }
            "ss" -> {
                val arr = v as? JSONArray ?: return null
                val set = LinkedHashSet<String>()
                for (i in 0 until arr.length()) set += (arr.opt(i) as? String) ?: return null
                Entry("ss", set)
            }
            else -> null
        }
    }

    private fun isIntegral(n: Number): Boolean = when (n) {
        is Int, is Long -> true
        is Double -> n == n.toLong().toDouble()
        is Float -> n == n.toLong().toFloat()
        else -> false
    }

    // ---------- 端末側（集める・適用する・保険のコピー） ----------

    private fun prefsFor(context: Context, name: String): SharedPreferences =
        if (name == "prefs_v2" || name.startsWith("game_")) context.getSharedPreferences(name, CoreSwitch.prefsMode())
        else context.getSharedPreferences(name, Context.MODE_PRIVATE)

    private fun appVersion(context: Context): String =
        runCatching { context.packageManager.getPackageInfo(context.packageName, 0).versionName ?: "" }.getOrDefault("")

    /** ゲームごとの設定のストア名の一覧（shared_prefs の game_*.xml から） */
    private fun gameStoreNames(context: Context): List<String> {
        val dir = File(context.applicationInfo.dataDir, "shared_prefs")
        return dir.listFiles { f -> f.name.startsWith("game_") && f.name.endsWith(".xml") }
            ?.map { it.name.removeSuffix(".xml") }?.sorted() ?: emptyList()
    }

    /** 今の設定を集める（書き出しと保険のコピーの共用） */
    fun collect(context: Context): Map<String, Map<String, Any?>> {
        val out = LinkedHashMap<String, Map<String, Any?>>()
        for (name in FIXED_STORES + gameStoreNames(context)) {
            out[name] = prefsFor(context, name).all.filterKeys { !isExcludedKey(name, it) }
        }
        return out
    }

    /** 書き出す文字列を作る（今のアプリ言語も含める） */
    fun buildText(context: Context): String =
        encode(
            collect(context), context.packageName, appVersion(context), System.currentTimeMillis(),
            AppCompatDelegate.getApplicationLocales().toLanguageTags()
        )

    /** 復元の前に今の設定を残す保険のコピー（アプリの中だけ・画面には出さない） */
    private fun safetyFile(context: Context) = File(context.filesDir, "settings_safety_backup.json")

    /**
     * 検証済みのバックアップを適用する。先に今の設定の保険コピーを取る。
     * 資格情報のキーは、ファイルに入っていないので今の値を残す。
     * 固定ストアは、ファイルに無いものも空に戻す（頭書きの仕様どおり。
     * 旧版のバックアップには folder_sync / sync_extra が入っていない）。
     * ゲームごとの保存場所は、ファイルに無いものには触らない。
     * 全ての保存場所へ書けたときだけ true。
     */
    fun apply(context: Context, parsed: Parsed): Boolean {
        runCatching { safetyFile(context).writeText(buildText(context)) }
        var ok = true
        // 適用対象：固定ストアはファイルに無ければ空の対象として加える
        // （下のループで消して書き直すため、空の対象＝空に戻すになる。
        // 除外キーはループ内の keep で今の値が残る）。ゲームごとの保存場所は
        // ファイルにあるものだけが対象で、無いものは従来どおり触らない。
        val targets = LinkedHashMap<String, Map<String, Entry>>()
        for (name in FIXED_STORES) targets[name] = parsed.stores[name] ?: emptyMap()
        for ((name, entries) in parsed.stores) if (name !in targets) targets[name] = entries
        for ((name, entries) in targets) {
            val p = prefsFor(context, name)
            // 除外キーは今の値を残す。ファイル側に同じキーが入っていても書かない
            // （古いバックアップに混ざった資格情報を、復元で持ち込まないため）
            val keep = p.all.filterKeys { isExcludedKey(name, it) }
            val e = p.edit().clear()
            for ((key, entry) in entries) {
                if (isExcludedKey(name, key)) continue
                when (entry.type) {
                    "s" -> e.putString(key, entry.value as String)
                    "i" -> e.putInt(key, entry.value as Int)
                    "l" -> e.putLong(key, entry.value as Long)
                    "f" -> e.putFloat(key, entry.value as Float)
                    "b" -> e.putBoolean(key, entry.value as Boolean)
                    "ss" -> e.putStringSet(key, (entry.value as Set<*>).filterIsInstance<String>().toSet())
                }
            }
            for ((key, value) in keep) {
                when (value) {
                    is String -> e.putString(key, value)
                    is Int -> e.putInt(key, value)
                    is Long -> e.putLong(key, value)
                    is Float -> e.putFloat(key, value)
                    is Boolean -> e.putBoolean(key, value)
                    is Set<*> -> e.putStringSet(key, value.filterIsInstance<String>().toSet())
                }
            }
            if (!e.commit()) ok = false
        }
        // 復元したゲーム別設定のファイルの時刻を、バックアップを作った
        // 時刻へ戻す（F-508）。「いま」の時刻のままにすると、同期で全ての
        // ゲーム設定が「端末側が新しい」と判定され、他端末の新しい設定を
        // 古い中身で上書きしてしまう（AllSaveBackup の復元と同じ考え方）。
        // ただし "created" は検証では範囲を見ていない。未来の時刻（書き出し側の
        // 時計の狂いや手作りファイル）をそのまま書き戻すと、その未来まで
        // この端末の設定が同期の新旧判定で勝ち続けてしまうため、書き戻す
        // 時刻は復元時点の現在時刻までに丸める。過去の正しい値は従来どおり。
        if (parsed.created > 0) {
            val stamp = minOf(parsed.created, System.currentTimeMillis())
            val dir = File(context.applicationInfo.dataDir, "shared_prefs")
            for (name in parsed.stores.keys) {
                if (!name.startsWith("game_")) continue
                runCatching { File(dir, "$name.xml").setLastModified(stamp) }
            }
        }
        // 言語は保存場所ではなく AppCompat 側にあるので、最後に適用する
        // （適用で画面が作り直されても、設定の書き込みは済んでいる）。
        // "locales" が無い旧版のバックアップでは今の言語のまま。
        if (parsed.locales != null) {
            runCatching {
                AppCompatDelegate.setApplicationLocales(LocaleListCompat.forLanguageTags(parsed.locales))
            }.onFailure { ok = false }
        }
        return ok
    }
}
