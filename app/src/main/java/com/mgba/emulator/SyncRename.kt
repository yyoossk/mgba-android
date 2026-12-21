package com.mgba.emulator

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

/**
 * ROM の名前変更への追随（項目43）。
 *
 * 監査の結論：アプリ本体に「ROM の名前変更を見分ける」仕組みは無い。ライブラリの
 * 同一性はファイル名そのもので、消えた名前は掃除され（Library の prune 群）、
 * 端末のセーブ類も旧名のまま残る。そこで検出は同期側が持つ：
 *   ・ROM の一覧と CRC32（RomIdent.crc。中身の同一性は名前に依らない）の控えを
 *     持ち、前回の控えから「消えた名前」と「新しく現れた名前」を比べ、
 *     CRC が一致するものがちょうど 1 組だけのときに名前変更とみなす。
 *     一致が複数ある（同じ ROM の複製など）ときは決められないので追随しない。
 *   ・見分けは同期の裏の糸でだけ行う（CRC の読みは重い。ただし控えにある名前は
 *     読み直さないので、通常の同期では新しい ROM が増えたときだけ読む）。
 *
 * 追随の手順：
 *   1. 端末側のファイルを旧名から新名へ付け替える（セーブ・ステート・チート・
 *      設定ファイル・プラグインのフォルダ・端末名サイドカー）。付け替え先に
 *      既にファイルがあるものは上書きせず、そのファイルだけ付け替えない。
 *   2. 外す指定（項目7）と上書き保護（項目22）の記録を新名へ付け替える。
 *   3. 同期先の付け替えは、合意時刻の記録から「そのバックエンドで同期した
 *      ことのあるファイル」を列挙して待ち行列に積む。各エンジンが自分の同期の
 *      冒頭で [pendingRemoteRenames] を消費し、付け替えに成功したファイルだけ
 *      合意時刻・競合・端末名の控えを新名へ移す（SyncState.renameFileRecord）。
 *      同期先に新しい名前のファイルが既にあるときは上書きせず、待ち行列から
 *      落として同期の記録（項目13）へ「nameconflict」として残す。この場合、
 *      旧名の同期先ファイルは従来どおりの規則で扱われる（端末に旧名の
 *      ファイルは無いので、次回の同期で受け直す形になる。失われるものはない）。
 *   画面写真（項目26）は MediaStore 側の名前（ROM 名＋日時）で端末側の
 *   ファイルの形をしていないため、付け替えの対象にしない。
 */
object SyncRename {
    private const val PREFS = "sync_state"
    private const val KEY_ROM_IDS = "romIds"
    private const val KEY_QUEUE_PREFIX = "remoteRenames_"

    data class Rename(val oldRomName: String, val newRomName: String)

    data class RemoteRename(val folder: String, val oldName: String, val newName: String)

    private fun prefs(context: Context) = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    // ---- ROM の同一性の控え ----

    private fun loadIds(context: Context): LinkedHashMap<String, String> {
        val raw = prefs(context).getString(KEY_ROM_IDS, null) ?: return LinkedHashMap()
        val o = runCatching { JSONObject(raw) }.getOrNull() ?: return LinkedHashMap()
        val out = LinkedHashMap<String, String>()
        val it = o.keys()
        while (it.hasNext()) { val k = it.next(); out[k] = o.optString(k) }
        return out
    }

    private fun saveIds(context: Context, ids: Map<String, String>) {
        val o = JSONObject()
        for ((k, v) in ids) o.put(k, v)
        prefs(context).edit().putString(KEY_ROM_IDS, o.toString()).apply()
    }

    // ---- 検出と端末側の付け替え（同期の裏の糸で呼ぶ） ----

    /**
     * 名前変更を見分け、端末側の付け替えと待ち行列の積み込みまでを行う。
     * 戻り値は見分けた付け替えの一覧。エンジンの同期の冒頭（SyncLock の内側）で呼ぶ。
     */
    @Synchronized
    fun followRenames(context: Context): List<Rename> {
        val store = RomStore(context)
        val entries = runCatching { store.listRoms() }.getOrDefault(emptyList())
        if (entries.isEmpty()) return emptyList()
        val prev = loadIds(context)
        val currentNames = entries.map { it.name }
        if (prev.isEmpty()) {
            // 初回は控えを作るだけ（付け替えの判定材料が無い）
            val ids = LinkedHashMap<String, String>()
            for (e in entries) RomIdent.crc(context, e)?.let { ids[e.name] = it }
            saveIds(context, ids)
            return emptyList()
        }
        val vanished = prev.keys.filter { it !in currentNames }
        val added = entries.filter { it.name !in prev.keys }
        val found = ArrayList<Rename>()
        if (vanished.isNotEmpty() && added.isNotEmpty()) {
            val claimed = HashSet<String>()
            for (e in added) {
                val crc = RomIdent.crc(context, e) ?: continue
                val candidates = vanished.filter { prev[it] == crc && it !in claimed }
                if (candidates.size == 1) {
                    claimed += candidates[0]
                    found += Rename(candidates[0], e.name)
                }
            }
        }
        for (r in found) applyLocal(context, store, r)
        // 控えを現在の状態へ寄せる（付け替えた分は新名で残す）
        val ids = LinkedHashMap<String, String>()
        for (e in entries) {
            val crc = prev[e.name] ?: found.firstOrNull { it.newRomName == e.name }
                ?.let { prev[it.oldRomName] }
                ?: RomIdent.crc(context, e)
            if (crc != null) ids[e.name] = crc
        }
        saveIds(context, ids)
        return found
    }

    /**
     * アプリの中の名前変更（個別メニューの「ファイル名を変更」。RomRename）から使う付け替え。
     * 端末側の付け替え（[applyLocal]：セーブ・ステート・チート・設定ファイル・プラグインの
     * フォルダ・指定の記録・同期先の待ち行列）を行い、同一性の控えの名前も付け替える
     * （付け替え済みのものを、次回の同期でもう一度「名前変更」と見分けないため）
     */
    fun followAppRename(context: Context, store: RomStore, oldRomName: String, newRomName: String) {
        followAppRename(context, store, oldRomName, newRomName, store.saveKey(oldRomName), store.saveKey(newRomName))
    }

    /**
     * [followAppRename] の鍵を渡す形。RomRename はパッチを先に付け替えてから呼ぶため、
     * その後に名前から鍵を求め直すと、旧名の鍵はパッチ無しの形（基名だけ）になってしまい、
     * パッチ付きのゲームではセーブ類が付いてこなくなる。付け替え前の状態から求めた
     * 鍵（旧・新）をそのまま使う。
     */
    fun followAppRename(context: Context, store: RomStore, oldRomName: String, newRomName: String, oldKey: String, newKey: String) {
        runCatching {
            applyLocal(
                context, store,
                SyncState.Exclusion(oldKey, GameConfig.gamePrefsNameForKey(oldKey)),
                SyncState.Exclusion(newKey, GameConfig.gamePrefsNameForKey(newKey)),
            )
        }
        val ids = loadIds(context)
        val crc = ids.remove(oldRomName)
        if (crc != null) {
            ids[newRomName] = crc
            saveIds(context, ids)
        }
    }

    /** [followAppRename]（鍵を渡す形）の巻き戻し。名前変更の失敗時に、端末側の付け替えを元に戻す */
    fun reverseAppRename(context: Context, store: RomStore, oldRomName: String, newRomName: String, oldKey: String, newKey: String) {
        runCatching {
            applyLocal(
                context, store,
                SyncState.Exclusion(newKey, GameConfig.gamePrefsNameForKey(newKey)),
                SyncState.Exclusion(oldKey, GameConfig.gamePrefsNameForKey(oldKey)),
            )
        }
        val ids = loadIds(context)
        val crc = ids.remove(newRomName)
        if (crc != null) {
            ids[oldRomName] = crc
            saveIds(context, ids)
        }
    }

    /** 端末側のファイルと指定の付け替え＋同期先の待ち行列への積み込み */
    private fun applyLocal(context: Context, store: RomStore, r: Rename) {
        applyLocal(
            context, store,
            SyncState.Exclusion(store.saveKey(r.oldRomName), GameConfig.gamePrefsName(store, r.oldRomName)),
            SyncState.Exclusion(store.saveKey(r.newRomName), GameConfig.gamePrefsName(store, r.newRomName)),
        )
    }

    /** [applyLocal] の本体（付け替えの指定は鍵から組み立てたものを渡す） */
    private fun applyLocal(context: Context, store: RomStore, oldEx: SyncState.Exclusion, newEx: SyncState.Exclusion) {
        val oldKey = oldEx.saveKey
        val newKey = newEx.saveKey
        if (oldKey == newKey) return
        // セーブ・ステート・チート：保存キーの接頭辞で付け替える（サイドカーや
        // .beforesync 等の付属ファイルも、元の名前に続く形なので一緒に付いてくる）
        for (dirName in listOf("saves", "states", "cheats")) {
            val dir = UserData.dir(context, dirName)
            for (f in dir.listFiles().orEmpty()) {
                if (!f.isFile) continue
                val n = f.name
                val belongs = n.length > oldKey.length && n.startsWith(oldKey) &&
                    (n[oldKey.length] == '.' || n[oldKey.length] == '_')
                if (!belongs) continue
                val target = File(dir, newKey + n.substring(oldKey.length))
                if (!target.exists()) runCatching { f.renameTo(target) }
            }
        }
        // ゲームごとの設定ファイル
        val prefsDir = File(context.applicationInfo.dataDir, "shared_prefs")
        val oldPrefs = File(prefsDir, oldEx.prefsBase + ".xml")
        val newPrefs = File(prefsDir, newEx.prefsBase + ".xml")
        if (oldPrefs.isFile && !newPrefs.exists()) runCatching { oldPrefs.renameTo(newPrefs) }
        // セーブエディタのプラグイン（saveedit/<保存キー>/ のフォルダごと）
        val oldPlugins = File(UserData.dir(context, "saveedit"), oldKey)
        val newPlugins = File(UserData.dir(context, "saveedit"), newKey)
        if (oldPlugins.isDirectory && !newPlugins.exists()) runCatching { oldPlugins.renameTo(newPlugins) }
        // 指定の付け替え（端末側の記録）
        SyncState.renameExclusionRecord(context, oldEx, newEx)
        SyncExtra.renameProtection(context, oldEx, newEx)
        // 同期先の待ち行列：合意時刻と競合の記録から、そのバックエンドで
        // 同期したことのあるファイルを列挙する（追加のフォルダ同期先も含む）
        val backends = (SyncState.ALL_BACKENDS + FolderSync.destinationBackends(context)).distinct()
        for (backend in backends) {
            val queue = ArrayList<RemoteRename>()
            val names = LinkedHashSet<String>()
            for (k in SyncState.agreedNames(context, backend)) names += k
            for (c in SyncState.conflicts(context, backend)) names += "${c.folder}/${c.name}"
            for (k in names) {
                val folder = k.substringBefore('/')
                val name = k.substringAfter('/', "")
                if (name.isEmpty()) continue
                val nn = remoteNewName(folder, name, oldEx, newEx) ?: continue
                if (nn != name) queue += RemoteRename(folder, name, nn)
            }
            if (queue.isNotEmpty()) addToQueue(context, backend, queue)
        }
    }

    /** 同期先での新しい名前。分類ごとに名前の組み立てが違う */
    private fun remoteNewName(
        folder: String, name: String,
        oldEx: SyncState.Exclusion, newEx: SyncState.Exclusion
    ): String? {
        return when (folder) {
            SyncExtra.FOLDER_PLUGINS -> {
                val (key, file) = SyncExtra.pluginParts(name) ?: return null
                if (key != oldEx.saveKey) null else SyncExtra.pluginSyncName(newEx.saveKey, file)
            }
            SyncExtra.FOLDER_CHEATS ->
                if (name.length > oldEx.saveKey.length && name.startsWith(oldEx.saveKey) &&
                    name[oldEx.saveKey.length] == '.'
                ) newEx.saveKey + name.substring(oldEx.saveKey.length) else null
            else -> SyncState.renamedFileName(folder, name, oldEx, newEx)
        }
    }

    // ---- 同期先の付け替え待ち行列 ----

    @Synchronized
    fun pendingRemoteRenames(context: Context, backend: String): List<RemoteRename> {
        val raw = prefs(context).getString(KEY_QUEUE_PREFIX + backend, null) ?: return emptyList()
        val arr = runCatching { JSONArray(raw) }.getOrNull() ?: return emptyList()
        val out = ArrayList<RemoteRename>()
        for (i in 0 until arr.length()) {
            val o = arr.optJSONObject(i) ?: continue
            val f = o.optString("f"); val old = o.optString("o"); val new = o.optString("n")
            if (f.isNotEmpty() && old.isNotEmpty() && new.isNotEmpty()) out += RemoteRename(f, old, new)
        }
        return out
    }

    @Synchronized
    private fun addToQueue(context: Context, backend: String, items: List<RemoteRename>) {
        val cur = pendingRemoteRenames(context, backend)
            .filterNot { old -> items.any { it.folder == old.folder && it.oldName == old.oldName } }
        writeQueue(context, backend, cur + items)
    }

    @Synchronized
    fun removeRemoteRename(context: Context, backend: String, item: RemoteRename) {
        val cur = pendingRemoteRenames(context, backend)
            .filterNot { it.folder == item.folder && it.oldName == item.oldName }
        writeQueue(context, backend, cur)
    }

    private fun writeQueue(context: Context, backend: String, items: List<RemoteRename>) {
        val arr = JSONArray()
        for (i in items) arr.put(JSONObject().put("f", i.folder).put("o", i.oldName).put("n", i.newName))
        prefs(context).edit().putString(KEY_QUEUE_PREFIX + backend, arr.toString()).apply()
    }

    /**
     * 同期先の 1 ファイルの付け替えが済んだあとの記録の付け替え。
     * 合意時刻・競合（SyncState）と、端末名の控え（SyncMeta）を新名へ移す。
     * エンジンが自分の付け替えに成功したときに呼ぶ。
     */
    fun onRemoteRenamed(context: Context, backend: String, item: RemoteRename) {
        SyncState.renameFileRecord(context, backend, item.folder, item.oldName, item.newName)
        val provider = when (backend) {
            SyncState.BACKEND_CLOUD -> SyncMeta.PROVIDER_CLOUD
            SyncState.BACKEND_NAS -> SyncMeta.PROVIDER_NAS
            else -> backend
        }
        SyncMeta.deviceFor(context, provider, item.folder, item.oldName)?.let { dev ->
            SyncMeta.recordDevice(context, provider, item.folder, item.newName, dev)
            SyncMeta.clearDevice(context, provider, item.folder, item.oldName)
        }
        removeRemoteRename(context, backend, item)
    }
}
