package com.mgba.emulator

import android.content.Context
import android.content.SharedPreferences
import androidx.appcompat.app.AppCompatDelegate
import androidx.core.os.LocaleListCompat
import org.json.JSONArray
import org.json.JSONObject
import org.xmlpull.v1.XmlPullParser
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

    /**
     * 設定項目の定義（prefs_global.xml / prefs_game.xml）から、キーごとの本来の型を取る。
     * 型タグはバックアップ形式と同じ表記（s=文字列 i=整数 l=長い整数 f=小数 b=真偽 ss=文字列の組）。
     * スイッチは真偽値、一覧と文字入力は文字列、複数選択は文字列の組。
     * それ以外の要素（ただの項目・画面・分類）は値を保存しないので対象外。
     * 定義が読めなかったときは空（型の手当てをしない）に戻す。
     */
    private fun xmlKeyTypes(context: Context, xmlRes: Int): Map<String, String> {
        val out = HashMap<String, String>()
        runCatching {
            val parser = context.resources.getXml(xmlRes)
            var event = parser.eventType
            while (event != XmlPullParser.END_DOCUMENT) {
                if (event == XmlPullParser.START_TAG) {
                    val type = when (parser.name) {
                        "SwitchPreferenceCompat", "SwitchPreference", "CheckBoxPreference" -> "b"
                        "ListPreference", "EditTextPreference" -> "s"
                        "MultiSelectListPreference" -> "ss"
                        else -> null
                    }
                    val key = parser.getAttributeValue("http://schemas.android.com/apk/res-auto", "key")
                    if (type != null && key != null) out[key] = type
                }
                event = parser.next()
            }
        }
        return out
    }

    @Volatile private var globalKeyTypes: Map<String, String>? = null
    @Volatile private var gameKeyTypes: Map<String, String>? = null

    private fun keyTypesFor(context: Context, store: String): Map<String, String> = when {
        store == "prefs_v2" -> globalKeyTypes ?: xmlKeyTypes(context, R.xml.prefs_global).also { globalKeyTypes = it }
        store.startsWith("game_") -> gameKeyTypes ?: xmlKeyTypes(context, R.xml.prefs_game).also { gameKeyTypes = it }
        else -> emptyMap()
    }

    /**
     * そのキー本来の型（分からなければ null＝手当てしない）。
     * 定義 XML の項目種別が正本。XML に項目として出てこないがアプリが決まった型で
     * 読み書きするキー（キーマップの割り当て一式・枠の選択・パネルを出す画面）は、
     * 読み書き側の実コードに合わせてここで補う。
     */
    private fun expectedType(context: Context, store: String, key: String): String? {
        keyTypesFor(context, store)[key]?.let { return it }
        fixedStoreType(store, key)?.let { return it }
        // 片付けフラグ3件は定義 XML に項目として出てこないが、SettingsReset が
        // prefs_v2 へ真偽値で書くキーなので、ここで真偽値として補う
        // （文字列など型違いの項目は apply で書き込まない）。
        if (store == "prefs_v2" && (key == "cleanup_1_16_5" || key == "cleanup_audio2" || key == "turboDefaults_1_16_9")) return "b"
        // ラウンド4 D1: 定義 XML に項目として出てこないが、アプリが決まった型で
        // 無防備な型付き getter で読むプログラムキー（全体設定）。読み書き側の
        // 実コード（OledBlack／AutoQuality／DisplayHz／Updater／NasSync／
        // SyncSchedule／Shell と、各画面のパネルページ記録）に合わせて補う。
        if (store == "prefs_v2") {
            // DisplayHz の動的キー measuredHz_<幅>x<高さ>_<速度> は小数で保存される
            if (key.startsWith("measuredHz_")) return "f"
            // ラウンド5 D1: 動的キー（接頭辞で決まる型。measuredHz_ と同じ流儀）
            // compatWhy_<ROM名> は EmulatorActivity が getString／putString、
            // btTip_<経路キー> と companionBackup_<保存キー> は getBoolean／
            // putBoolean で読み書きする
            if (key.startsWith("compatWhy_")) return "s"
            if (key.startsWith("btTip_") || key.startsWith("companionBackup_")) return "b"
            when (key) {
                "oledPanelMqm", "notifAsked", "btLatencyAsked", "syncScheduleEnabled" -> return "b"
                "aqCap", "libraryPanelPage", "panelPage",
                "updateLastResult", "updateLastNumber",
                "updateReady", "updateSkip", "updateReadyOffered",
                "syncScheduleMinutes" -> return "i"
                "updateLastAt", "updateCheckedAt" -> return "l"
                "updateLastError", "updateVersion", "updateNotes",
                "nasServer", "nasUser", "shellGba", "shellGb" -> return "s"
                // ラウンド5 D1: OtherSaves／SaveSync／PadCalibrate／GamepadView／
                // SecondScreenPanel（PanelItems）が無防備な型付き getter で読む
                // プログラムキー（各ファイルの get／put の型に合わせる）
                "otherSaveAsked" -> return "b"
                "padCal3A", "padCal3B", "padCal3X", "padCal3Y" -> return "i"
                "otherSaveTree", "otherSaveScan", "saveSyncTree",
                "padCal3Device", "padLayout",
                "panelItems", "panelLongPress" -> return "s"
            }
        }
        // ラウンド4 D1: ゲームごとの設定のプログラムキー。読み書き側の実コード
        // （EmulatorActivity の stateSlot／compatMode／lastScript／mposId と
        // Shell の shellGba／shellGb）に合わせて補う。shellGba／shellGb は
        // 定義 XML では値を持たない Preference 項目のため型が決まらない。
        if (store.startsWith("game_")) {
            when (key) {
                "stateSlot" -> return "i"
                "compatMode", "lastScript", "mposId", "shellGba", "shellGb" -> return "s"
                // ラウンド5 D1: EmulatorActivity が getBoolean／putBoolean で
                // 読み書きするプログラムキー
                "recommendAsked" -> return "b"
            }
        }
        return when {
            key == "padProfiles" || key == "padSeeded" -> "ss"
            key == "customBorder" || key == "panelDisplay" -> "s"
            key.startsWith("key_") || key.startsWith("kp_") || key.startsWith("kpn_") -> "s"
            else -> null
        }
    }

    /**
     * prefs_v2／game_* 以外の固定ストアの、キーごとの本来の型。
     * 各ストアの読み書き側の実コードに合わせて定義する（同期3系統の共通キーは
     * CloudSync／NasSync／FolderSync で同じ名前・同じ型）。ここに無いキーは
     * null（型の手当てをしない＝従来どおりそのまま書く）。
     */
    private fun fixedStoreType(store: String, key: String): String? = when (store) {
        "library" -> when {
            key == "sort" -> "i"
            key == "onlyFavorites" -> "b"
            key == "favorites" || key == "hidden" -> "ss"
            key == "manualOrder" || key == "favoritesOrder" || key == "collections" || key == "collectionFilter" -> "s"
            key.startsWith("manualOrderCol:") || key.startsWith("collectionCover:") -> "s"
            key.startsWith("collectionMembers:") -> "ss"
            key == "lastSessionStart" || key.startsWith("firstSeen:") -> "l"
            // ラウンド4 D1: BoxMenuView／MainActivity が無防備な型付き getter で
            // 読むプログラムキー（実コードの put/get の型に合わせる）
            key == "boxMenuTabId" -> "i"
            key == "boxMenuColTab" || key == "boxMenuLast" -> "s"
            // ラウンド5 D1: MainActivity が無防備な型付き getter で読む
            // プログラムキー（書き込み側の putInt／putString／putBoolean と一致）
            key == "listTab" -> "i"
            key == "listColTab" || key == "cartReturnFilter" ||
                key == "cartReturnGame" || key == "cartReturnSearch" -> "s"
            key == "cartReturnPending" -> "b"
            key == "cart3dBrokenVer" -> "l"
            key == "cart3dUnsupportedShown" -> "b"
            else -> null
        }
        "roms" -> when {
            key.startsWith("played:") || key.startsWith("ptime:") || key.startsWith("pday:") || key.startsWith("crc:") -> "l"
            key.startsWith("pcount:") -> "i"
            key.startsWith("cheatmaster:") || key.startsWith("hidden:") -> "b"
            key.startsWith("cheatpins:") -> "ss"
            else -> "s"
        }
        "friends" -> when (key) {
            "my_code" -> "l"
            "my_name", "list" -> "s"
            "sort" -> "i"
            else -> null
        }
        "net" -> when (key) {
            "speculate", "multiSpec", "rbSpectate", "ipv6", "rbLink", "rbDelayAuto" -> "b"
            "rbDelay", "rbShare", "rbPlayers", "port", "method", "role" -> "i"
            "room" -> "l"
            // ラウンド5 D-R5-1: lastHost は NetLink が getString／putString で
            // 読み書きする正規のプログラムキー（従来この表から漏れていた）
            "relayHost", "recentRooms", "lastHost" -> "s"
            else -> null
        }
        "cloud_drive", "nas_smb", "folder_sync" -> syncStoreType(store, key)
        "sync_extra" -> when {
            key == "protected" -> "s"
            key == "intervalMinutes" -> "i"
            key.startsWith("shots_") || key.startsWith("corrupt_") -> "s"
            else -> null
        }
        "crashlog" -> when (key) {
            "lastExit" -> "l"
            else -> null
        }
        "cheatdb" -> when (key) {
            "folder" -> "s"
            else -> null
        }
        else -> null
    }

    /** 同期3系統（cloud_drive／nas_smb／folder_sync）のキーごとの本来の型。共通キーは3系統とも同じ型 */
    private fun syncStoreType(store: String, key: String): String? {
        when (key) {
            "auto", "wifiOnly", "deletePropagate", "paused", "batteryGuard", "chargingOnly",
            "catSaves", "catStates", "catSettings", "catCheats", "catPlugins" -> return "b"
            "status", "graceDays", "batteryThreshold", "historyKeep" -> return "i"
            "lastSync", "skewMs" -> return "l"
            "timing", "conflictPolicy" -> return "s"
        }
        if (key.startsWith("folderId_")) return "s"
        return when (store) {
            "cloud_drive" -> when (key) {
                "lastAuthLog" -> "l"
                else -> null
            }
            "nas_smb" -> when {
                key == "servers" -> "ss"
                key == "lastUser" || key == "connectedHost" || key == "backendFingerprint" -> "s"
                key.startsWith("name:") -> "s"
                key == "lastFailLog" -> "l"
                else -> null
            }
            "folder_sync" -> when {
                key == "treeUri" || key == "destinations" -> "s"
                key == "nextDestId" -> "i"
                key.startsWith("skewMs|") -> "l"
                else -> null
            }
            else -> null
        }
    }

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
     * 固定ストアとゲームごとの設定では、項目本来の型（設定項目の定義が正本）と
     * 違う型の項目は書き込まない（型違いの値で設定画面が開けなくなるのを防ぐため）。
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
                // 固定ストアとゲームごとの設定では、項目本来の型と違う型の項目は書かない。
                // 型違いの値が入ると、設定画面（AndroidX の読み）や型確認なしの読みが
                // ClassCastException で落ち、設定画面からは直せなくなるため。
                // 型の決まらないキーは従来どおりそのまま書く。
                val expected = expectedType(context, name, key)
                if (expected != null && entry.type != expected) continue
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
