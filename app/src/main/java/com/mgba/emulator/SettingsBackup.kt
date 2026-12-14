package com.mgba.emulator

import android.content.Context
import android.content.SharedPreferences
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

/**
 * 設定のバックアップと復元（1 つの JSON ファイル）。
 *
 * 対象は設定だけ：共通の設定（prefs_v2）・ゲームごとの設定（game_*）・ライブラリ（お気に入り・
 * コレクション）・遊んだ記録（roms）・フレンド（friends）・通信の設定（net）・クラウド同期の
 * 設定（cloud_drive）・ログ／チートのフォルダ設定（crashlog / cheatdb）。
 * ROM・セーブデータ・セーブステートのファイル自体は入れない（そちらは別の仕組みとクラウド同期がある）。
 *
 * 対象外の保存場所：
 *   rom_crc    … ROM の CRC のキャッシュ（名前と大きさから自動で作り直せる）
 *   cart_labels … ラベルの一度きりの移行フラグだけ（設定ではない）
 * prefs_v2 の中でも RetroAchievements のパスワードとトークン（raPassword / raToken）は
 * 資格情報なので書き出さず、復元でも今の値を消さない。
 *
 * 形式：{ "format": "mgba-settings-backup", "version": 1, "app": パッケージ名,
 *        "appVersion": 版, "created": ミリ秒, "stores": { ストア名: { キー: {"t": 型, "v": 値} } } }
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
    private val FIXED_STORES = listOf("prefs_v2", "library", "roms", "friends", "net", "cloud_drive", "nas_smb", "crashlog", "cheatdb")

    /** 書き出さず、復元でも今の値を残すキー（資格情報） */
    private val EXCLUDED_KEYS = mapOf("prefs_v2" to setOf("raPassword", "raToken"))

    /** ゲームごとの設定のストア名として受け付ける形（パスの文字は入れない） */
    private val GAME_STORE = Regex("game_[A-Za-z0-9_.\\-]+")

    /** 型つきの値 1 つ */
    class Entry(val type: String, val value: Any)

    /** 検証済みのバックアップ */
    class Parsed(val appVersion: String, val created: Long, val stores: Map<String, Map<String, Entry>>)

    sealed class Result {
        class Ok(val parsed: Parsed) : Result()
        object NotBackup : Result()
        object NewerVersion : Result()
    }

    // ---------- 集める・書き出す（純粋な変換） ----------

    /** 保存場所ごとの中身（キー → 値）を JSON 文字列にする */
    fun encode(stores: Map<String, Map<String, Any?>>, app: String, appVersion: String, created: Long): String {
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
        return Result.Ok(Parsed(root.optString("appVersion", ""), (root.opt("created") as? Number)?.toLong() ?: 0L, stores))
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
            val excluded = EXCLUDED_KEYS[name] ?: emptySet()
            out[name] = prefsFor(context, name).all.filterKeys { it !in excluded }
        }
        return out
    }

    /** 書き出す文字列を作る */
    fun buildText(context: Context): String =
        encode(collect(context), context.packageName, appVersion(context), System.currentTimeMillis())

    /** 復元の前に今の設定を残す保険のコピー（アプリの中だけ・画面には出さない） */
    private fun safetyFile(context: Context) = File(context.filesDir, "settings_safety_backup.json")

    /**
     * 検証済みのバックアップを適用する。先に今の設定の保険コピーを取る。
     * 資格情報のキーは、ファイルに入っていないので今の値を残す。
     * 全ての保存場所へ書けたときだけ true。
     */
    fun apply(context: Context, parsed: Parsed): Boolean {
        runCatching { safetyFile(context).writeText(buildText(context)) }
        var ok = true
        for ((name, entries) in parsed.stores) {
            val p = prefsFor(context, name)
            val keep = (EXCLUDED_KEYS[name] ?: emptySet()).associateWith { p.all[it] }
            val e = p.edit().clear()
            for ((key, entry) in entries) {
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
        return ok
    }
}
