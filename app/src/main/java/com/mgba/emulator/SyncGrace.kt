package com.mgba.emulator

import android.content.Context
import org.json.JSONObject
import java.io.File

/**
 * 消したゲームの同期先データの猶予（項目45）。
 *
 * 規則（この実装で確定させた相互作用）：
 *   ・猶予はバックエンドごとに持つ（CloudSync / NasSync / FolderSync の各設定に
 *     日数を置く。-1＝ずっと残す、が既定で、従来どおり同期先は消えない）。
 *   ・「端末から消えたゲーム」とは、そのバックエンドで同期した記録（合意時刻）が
 *     あり、今は端末にそのゲームのファイル（セーブ・ステート・設定・チート・
 *     プラグイン）が 1 つも無く、ROM も一覧に無いゲーム。ほかの端末でだけ
 *     遊んだゲームは、この端末に合意時刻の記録が無いので対象にならない。
 *   ・猶予が有限の日数の間は、消えたゲームのファイルは同期で触らない
 *     （消さない・受け直さない）。項目12（削除の伝播）が入っていても、猶予の
 *     間はそのゲームのファイルだけ即時の削除から守られる。
 *   ・有限の日数を過ぎたら、同期先のそのゲームのファイルは消える。有限の
 *     日数を選ぶこと自体が、この削除への独立した許可になる（項目12の入・切
 *     には依らない）。
 *   ・猶予が「ずっと」（既定）のときは、この仕組みは何もしない：従来どおり
 *     項目12と受け直しの規則がそのまま効き、消えた日の控えも残さない。
 *     有限の日数へ切り替えたとき、消えたことに気づいた日（最初に同期で
 *     観測した日）から数え始める。残り日数は [departed] で数えられる。
 *     ゲームが戻ってきたら控えは消える。
 *   ・画面写真は MediaStore 側で名前の形が違うため、猶予の対象にしない
 *     （同期先に残り続ける）。
 *
 * エンジンとの接点は [gate] だけ：同期先にあって端末に無いファイルについて、
 * エンジンが削除／受け取りの判断の前に呼び、HOLD ならそのファイルを飛ばし、
 * EXPIRED なら自分の削除の手段で消して合意時刻を落とす。
 */
object SyncGrace {
    const val NORMAL = 0
    const val HOLD = 1
    const val EXPIRED = 2

    const val FOREVER = -1

    private const val PREFS = "sync_state"
    private const val KEY_DEPARTED_PREFIX = "departed_"
    private const val DAY_MS = 24L * 3600 * 1000

    private fun prefs(context: Context) = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    /** 猶予の日数（バックエンドごと。-1＝ずっと残す） */
    fun graceDays(context: Context, backend: String): Int = when (backend) {
        SyncState.BACKEND_CLOUD -> CloudSync.graceDays(context)
        SyncState.BACKEND_NAS -> NasSync.graceDays(context)
        else -> FolderSync.graceDays(context)
    }

    // ---- 消えたゲームの控え ----

    private data class Stamp(val ex: SyncState.Exclusion, val since: Long)

    @Synchronized
    private fun stamps(context: Context, backend: String): LinkedHashMap<String, Stamp> {
        val raw = runCatching { prefs(context).getString(KEY_DEPARTED_PREFIX + backend, null) }.getOrNull() ?: return LinkedHashMap()
        val o = runCatching { JSONObject(raw) }.getOrNull() ?: return LinkedHashMap()
        val out = LinkedHashMap<String, Stamp>()
        val it = o.keys()
        while (it.hasNext()) {
            val k = it.next()
            val v = o.optJSONObject(k) ?: continue
            out[k] = Stamp(SyncState.Exclusion(k, v.optString("prefs")), v.optLong("since"))
        }
        return out
    }

    @Synchronized
    private fun saveStamps(context: Context, backend: String, map: Map<String, Stamp>) {
        val o = JSONObject()
        for ((k, v) in map) o.put(k, JSONObject().put("prefs", v.ex.prefsBase).put("since", v.since))
        prefs(context).edit().putString(KEY_DEPARTED_PREFIX + backend, o.toString()).apply()
    }

    // ---- ゲームの判定 ----

    /**
     * そのバックエンドで同期したことのあるゲームの候補（保存キー→指定）。
     * 合意時刻の記録（セーブ名から保存キーを復元）と、外す指定・上書き保護の
     * 記録から集める。
     */
    private fun candidateGames(context: Context, backend: String): Map<String, SyncState.Exclusion> {
        val out = LinkedHashMap<String, SyncState.Exclusion>()
        fun add(key: String) {
            if (key.isNotEmpty() && key !in out) {
                out[key] = SyncState.Exclusion(key, GameConfig.gamePrefsNameForKey(key))
            }
        }
        for (k in SyncState.agreedNames(context, backend)) {
            val folder = k.substringBefore('/')
            val name = k.substringAfter('/', "")
            if (folder == SyncState.FOLDER_SAVES && name.endsWith(".sav")) {
                val base = name.removeSuffix(".sav")
                add(base.replace(Regex("_\\d+P$"), ""))
                add(base)
            }
        }
        for (e in SyncState.exclusions(context)) out.putIfAbsent(e.saveKey, e)
        for (e in SyncExtra.protections(context)) out.putIfAbsent(e.saveKey, e)
        return out
    }

    /** ファイルがそのゲームのものか（分類ごとの名前の形に合わせる） */
    private fun fileOfGame(folder: String, name: String, ex: SyncState.Exclusion): Boolean {
        return when (folder) {
            SyncExtra.FOLDER_PLUGINS -> SyncExtra.pluginParts(name)?.first == ex.saveKey
            SyncExtra.FOLDER_CHEATS ->
                name.length > ex.saveKey.length && name.startsWith(ex.saveKey) && name[ex.saveKey.length] == '.'
            else -> SyncState.belongsToGame(folder, name, ex)
        }
    }

    /** 端末にそのゲームのファイルが残っているか（同期対象の分類だけを見る） */
    private fun hasLocalFiles(context: Context, ex: SyncState.Exclusion): Boolean {
        for (folder in listOf(SyncState.FOLDER_SAVES, SyncState.FOLDER_STATES, SyncExtra.FOLDER_CHEATS)) {
            val dir = UserData.dir(context, folder)
            for (f in dir.listFiles().orEmpty()) {
                if (f.isFile && fileOfGame(folder, f.name, ex) &&
                    !f.name.endsWith(".beforesync") && !f.name.endsWith(".mgbatmp")
                ) return true
            }
        }
        if (File(UserData.dir(context, "saveedit"), ex.saveKey).isDirectory) return true
        val settings = File(File(context.applicationInfo.dataDir, "shared_prefs"), ex.prefsBase + ".xml")
        return settings.isFile
    }

    private fun hasAgreed(context: Context, backend: String, ex: SyncState.Exclusion): Boolean {
        for (k in SyncState.agreedNames(context, backend)) {
            val folder = k.substringBefore('/')
            val name = k.substringAfter('/', "")
            if (name.isNotEmpty() && fileOfGame(folder, name, ex)) return true
        }
        return false
    }

    private fun romPresent(context: Context, ex: SyncState.Exclusion): Boolean =
        ex.saveKey in romSaveKeys(context)

    /** 消えたゲームの一覧（残り日数つき。-1 は「ずっと残す」） */
    data class Departed(val ex: SyncState.Exclusion, val since: Long, val daysLeft: Int)

    // ROM の一覧（listRoms）は重いので、ROM フォルダの指紋（件数・合計の長さ・
    // 最終更新）が変わらない間は使い回す。端末のファイルの走査は毎回行う
    private var romMemoStamp: String? = null
    private var romMemoKeys: Set<String> = emptySet()

    private fun romSaveKeys(context: Context): Set<String> {
        val store = RomStore(context)
        val files = UserData.dir(context, "roms").listFiles().orEmpty()
        val fp = files.size.toString() + ":" + files.sumOf { it.length() } + ":" +
            (files.maxOfOrNull { it.lastModified() } ?: 0L)
        if (fp == romMemoStamp) return romMemoKeys
        val keys = runCatching { store.listRoms() }.getOrDefault(emptyList())
            .map { store.saveKey(it.name) }.toSet()
        romMemoStamp = fp
        romMemoKeys = keys
        return keys
    }

    /**
     * いま「消えたゲーム」と判定されるものの一覧。観測の副作用として、
     * 新しく消えたゲームには今日の印を付け、戻ってきたゲームの印は落とす。
     * 同期の裏の糸か、設定画面の表示のときに呼ぶ。
     */
    @Synchronized
    fun departed(context: Context, backend: String): List<Departed> {
        val days = graceDays(context, backend)
        val map = stamps(context, backend)
        val now = System.currentTimeMillis()
        val out = ArrayList<Departed>()
        var changed = false
        val seen = HashSet<String>()
        for ((key, ex) in candidateGames(context, backend)) {
            if (!hasAgreed(context, backend, ex)) continue
            if (hasLocalFiles(context, ex) || romPresent(context, ex)) {
                if (map.remove(key) != null) changed = true
                continue
            }
            seen += key
            if (days == FOREVER) {
                // 「ずっと」の間は数え始めない（有限へ切り替えたときに観測し直す）
                if (map.remove(key) != null) changed = true
                out += Departed(ex, 0L, -1)
                continue
            }
            val stamp = map[key] ?: Stamp(ex, now).also { map[key] = it; changed = true }
            val left = ((stamp.since + days * DAY_MS - now + DAY_MS - 1) / DAY_MS).toInt()
            out += Departed(ex, stamp.since, left)
        }
        // 候補から外れた印（記録が消えた等）は掃除する
        for (k in map.keys.filter { it !in seen && it !in candidateGames(context, backend) }) {
            map.remove(k); changed = true
        }
        if (changed) saveStamps(context, backend, map)
        return out
    }

    /**
     * 同期先にあって端末に無いファイルへの門番。
     * そのファイルのゲームが「消えたゲーム」でなければ NORMAL。
     * 消えたゲームなら、猶予の間は HOLD、過ぎていれば EXPIRED。
     */
    /** そのバックエンドの「消えたゲーム」の刻印を全て消す（同期先の切り替え用） */
    fun clearDeparted(context: Context, backend: String) {
        prefs(context).edit().remove(KEY_DEPARTED_PREFIX + backend).apply()
    }

    fun gate(context: Context, backend: String, folder: String, name: String): Int {
        // 「ずっと」のときは門番をしない（従来の規則がそのまま効く）
        if (graceDays(context, backend) == FOREVER) return NORMAL
        val list = departed(context, backend)
        val hit = list.firstOrNull { fileOfGame(folder, name, it.ex) } ?: return NORMAL
        return if (hit.daysLeft > 0) HOLD else EXPIRED
    }
}
