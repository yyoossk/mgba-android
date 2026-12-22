package com.mgba.emulator

import android.content.ContentValues
import android.content.Context
import android.provider.MediaStore
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.util.UUID

/**
 * ROM の名前変更への追随（項目43）。
 *
 * 監査の結論：アプリ本体に「ROM の名前変更を見分ける」仕組みは無い。ライブラリの
 * 同一性はファイル名そのもので、消えた名前は掃除され（Library の prune 群）、
 * 端末のセーブ類も旧名のまま残る。そこで検出は同期側が持つ：
 *   ・ROM の一覧と CRC32（RomIdent.crc。中身の同一性は名前に依らない）の控えを
 *     持ち、前回の控えから「消えた名前」と「新しく現れた名前」を比べ、
 *     CRC が一致するものがちょうど 1 組だけのときに名前変更とみなす。
 *     一致が複数ある（同じ ROM の複製など）ときは自動では決めず、候補を
 *     控えて利用者に選んでもらう（[pendingChoices]。同期の裏の糸では
 *     画面を出せないため、控えだけ残し、提示は SyncUi が行う）。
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
 *      同期先に新しい名前のファイルが既にあるときは上書きしない。ただし、
 *      旧名と新名の中身が同一と確認できたときは、旧名側を消して付け替えを
 *      完了させる（消えるのは同一の写しだけ）。中身が違う・確かめられない
 *      ときは、待ち行列から落とさず残し、同期の記録（項目13）へ
 *      「nameconflict」として残す（[recordNameConflict]。同じ競合の記録は
 *      重ねない）。残った分は次回以降の同期で自動で確かめ直す。
 *   4. 別の端末への伝達：付け替えのたびに「名前変更の記録」（[Notice]）を
 *      バックエンドごとの送り待ちに積み、各エンジンが同期のときに同期先の
 *      renames フォルダへ 1 件 1 ファイルで置く。他の端末は同期のときに
 *      その記録を読み、自分の ROM の中身（CRC）が一致するものがあれば、
 *      アプリ内の名前変更（RomRename）と同じ手順で自分の側も付け替える
 *      （[followNotice]）。
 *   画面写真（項目26）も付け替えの対象に含める。名前は「表示名＋日時」で、
 *   表示名の付いていないゲームでは ROM の基名がそのまま入るため、基名の
 *   接頭辞で付け替える（表示名が付いているゲームは、名前変更でも表示名が
 *   変わらないため、画面写真の名前も変わらない）。端末側は MediaStore の
 *   表示名の変更（旧 Android では実ファイルの名前変更）で付け替え、
 *   同期先分は同期済みの控え（SyncExtra.syncedShots）から待ち行列に積む。
 */
object SyncRename {
    private const val PREFS = "sync_state"
    private const val KEY_ROM_IDS = "romIds"
    private const val KEY_QUEUE_PREFIX = "remoteRenames_"
    private const val KEY_CHOICES = "pendingRenameChoices"
    private const val KEY_DECLINED = "declinedRenames"
    private const val KEY_NOTICE_PREFIX = "renameNotices_"
    private const val KEY_APPLIED_NOTICES = "appliedRenameNotices"

    /** 名前変更の記録（Notice）を置く同期先のフォルダ名と、記録ファイルの作り */
    const val LEDGER_FOLDER = "renames"
    const val LEDGER_SUFFIX = ".json"
    private const val LEDGER_MAX = 100
    private const val APPLIED_MAX = 200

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
                } else if (candidates.size > 1 && !isDeclined(context, e.name, crc)) {
                    // 候補が複数あって自動では決められない：候補を控えて
                    // 利用者に選んでもらう（提示は SyncUi。ここは裏の糸なので控えるだけ）
                    addPendingChoice(context, PendingChoice(e.name, crc, candidates))
                }
            }
        }
        for (r in found) {
            applyLocal(context, store, r)
            // 別の端末へ伝える記録も積む（中身の控えは付け替え前のものを使う）
            prev[r.oldRomName]?.let { queueNotice(context, r.oldRomName, r.newRomName, it) }
        }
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
            retagShots(context, store, oldRomName, newRomName)
        }
        val ids = loadIds(context)
        var crc = ids.remove(oldRomName)
        if (crc != null) {
            ids[newRomName] = crc
            saveIds(context, ids)
        } else {
            // 控えに無い（同期で一度も検出していない）ときは、付け替え後の
            // ROM から中身を求める（別の端末への伝達の材料）
            crc = runCatching {
                store.listRoms().firstOrNull { it.name == newRomName }?.let { RomIdent.crc(context, it) }
            }.getOrNull()
        }
        // 別の端末へ伝える記録を積む（中身が分からないときは積まない。
        // 受け側は中身の一致でしか追随しないため、材料の無い記録は意味がない）
        if (crc != null) queueNotice(context, oldRomName, newRomName, crc)
    }

    /** [followAppRename]（鍵を渡す形）の巻き戻し。名前変更の失敗時に、端末側の付け替えを元に戻す */
    fun reverseAppRename(context: Context, store: RomStore, oldRomName: String, newRomName: String, oldKey: String, newKey: String) {
        runCatching {
            applyLocal(
                context, store,
                SyncState.Exclusion(newKey, GameConfig.gamePrefsNameForKey(newKey)),
                SyncState.Exclusion(oldKey, GameConfig.gamePrefsNameForKey(oldKey)),
            )
            unretagShots(context, store, oldRomName, newRomName)
        }
        // 巻き戻した付け替えの伝達記録は、送り待ちから取り除く
        // （まだ同期先へ出ていない分だけ。付け替え自体が無かったことになる）
        removeQueuedNotices(context, oldRomName, newRomName)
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
        retagShots(context, store, r.oldRomName, r.newRomName)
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
        // 画面写真は合意時刻ではなく専用の控え（名前→大きさ）で管理するため、そちらも移す
        if (item.folder == SyncExtra.FOLDER_SHOTS) {
            SyncExtra.renameSyncedShot(context, backend, item.oldName, item.newName)
        }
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

    // ---- 同期先の名前競合（項目1：中身が同じなら完了、違うなら残す） ----

    /**
     * 同期先の付け替えで、新名のファイルが既にあって中身が違う（または
     * 確かめられなかった）ことを記録する。待ち行列の項目は落とさない
     * （呼び出し側の責務）。同じ競合を同期のたびに重ねて記録しないよう、
     * 直近の付け替え記録が既に同じ競合なら記録を省く。
     */
    fun recordNameConflict(context: Context, backend: String, folder: String, oldName: String) {
        val last = SyncLog.entries(context, backend)
            .firstOrNull { it.kind == SyncLog.KIND_RENAME && it.folder == folder && it.name == oldName }
        if (last != null && !last.ok && last.detail == "nameconflict") return
        SyncLog.record(context, backend, SyncLog.KIND_RENAME, folder, oldName, false, "nameconflict")
    }

    /** 2 つのファイルの中身が同一か（長さ→CRC32 の順に確かめる。読めなければ同一とは言わない） */
    fun filesIdentical(a: File, b: File): Boolean {
        if (!a.isFile || !b.isFile) return false
        if (a.length() != b.length()) return false
        return runCatching { crc32(a) == crc32(b) }.getOrDefault(false)
    }

    private fun crc32(f: File): Long {
        val crc = java.util.zip.CRC32()
        f.inputStream().use { input ->
            val buf = ByteArray(64 * 1024)
            while (true) {
                val n = input.read(buf)
                if (n < 0) break
                crc.update(buf, 0, n)
            }
        }
        return crc.value
    }

    // ---- 候補が複数ある名前変更（項目3：利用者に選んでもらう） ----

    /** 自動で決められなかった名前変更 1 件分（新しい名前と、以前の名前の候補） */
    data class PendingChoice(val newRomName: String, val crc: String, val candidates: List<String>)

    @Synchronized
    fun pendingChoices(context: Context): List<PendingChoice> {
        val raw = prefs(context).getString(KEY_CHOICES, null) ?: return emptyList()
        val arr = runCatching { JSONArray(raw) }.getOrNull() ?: return emptyList()
        val out = ArrayList<PendingChoice>()
        for (i in 0 until arr.length()) {
            val o = arr.optJSONObject(i) ?: continue
            val n = o.optString("n"); val c = o.optString("c")
            val cands = ArrayList<String>()
            val ca = o.optJSONArray("o") ?: JSONArray()
            for (j in 0 until ca.length()) ca.optString(j).takeIf { it.isNotEmpty() }?.let { cands += it }
            if (n.isNotEmpty() && c.isNotEmpty() && cands.size > 1) out += PendingChoice(n, c, cands)
        }
        return out
    }

    private fun writeChoices(context: Context, items: List<PendingChoice>) {
        val arr = JSONArray()
        for (p in items) {
            val ca = JSONArray()
            for (c in p.candidates) ca.put(c)
            arr.put(JSONObject().put("n", p.newRomName).put("c", p.crc).put("o", ca))
        }
        prefs(context).edit().putString(KEY_CHOICES, arr.toString()).apply()
    }

    @Synchronized
    private fun addPendingChoice(context: Context, choice: PendingChoice) {
        val cur = pendingChoices(context)
            .filterNot { it.newRomName == choice.newRomName && it.crc == choice.crc }
        writeChoices(context, cur + choice)
    }

    @Synchronized
    private fun removePendingChoice(context: Context, choice: PendingChoice) {
        writeChoices(context, pendingChoices(context)
            .filterNot { it.newRomName == choice.newRomName && it.crc == choice.crc })
    }

    /** 「どれでもない」と答えた組は控えて、次回以降の検出で聞き直さない */
    private fun declinedKeys(context: Context): Set<String> {
        val raw = prefs(context).getString(KEY_DECLINED, null) ?: return emptySet()
        val arr = runCatching { JSONArray(raw) }.getOrNull() ?: return emptySet()
        val out = HashSet<String>()
        for (i in 0 until arr.length()) arr.optString(i).takeIf { it.isNotEmpty() }?.let { out += it }
        return out
    }

    private fun isDeclined(context: Context, newRomName: String, crc: String): Boolean =
        "$newRomName\n$crc" in declinedKeys(context)

    @Synchronized
    fun declineChoice(context: Context, choice: PendingChoice) {
        removePendingChoice(context, choice)
        val arr = JSONArray()
        for (k in declinedKeys(context) + "${choice.newRomName}\n${choice.crc}") arr.put(k)
        prefs(context).edit().putString(KEY_DECLINED, arr.toString()).apply()
    }

    /**
     * 利用者が選んだ候補で付け替えを行う（端末側の付け替え＋待ち行列＋
     * 画面写真＋伝達記録＋同一性の控え）。重い処理なので裏の糸で呼ぶこと。
     */
    @Synchronized
    fun applyChosenRename(context: Context, choice: PendingChoice, chosenOld: String) {
        if (chosenOld !in choice.candidates) return
        val store = RomStore(context)
        applyLocal(context, store, Rename(chosenOld, choice.newRomName))
        queueNotice(context, chosenOld, choice.newRomName, choice.crc)
        val ids = loadIds(context)
        if (ids.remove(chosenOld) != null || choice.newRomName !in ids) {
            ids[choice.newRomName] = choice.crc
            saveIds(context, ids)
        }
        removePendingChoice(context, choice)
    }

    // ---- 別の端末への伝達（項目2：名前変更の記録） ----

    /**
     * 名前変更の記録 1 件分。同期先の [LEDGER_FOLDER] フォルダに
     * 「<id>.json」で 1 件 1 ファイルとして置く（上書きが起きない形にし、
     * 版の履歴の控えも増やさない）。受け側は id で適用済みを管理する。
     */
    data class Notice(
        val id: String,
        val oldRomName: String,
        val newRomName: String,
        val crc: String,
        val device: String,
        val time: Long
    )

    fun noticeFileName(notice: Notice): String = notice.id + LEDGER_SUFFIX

    fun noticeToJson(notice: Notice): String = JSONObject()
        .put("id", notice.id)
        .put("old", notice.oldRomName)
        .put("new", notice.newRomName)
        .put("crc", notice.crc)
        .put("device", notice.device)
        .put("time", notice.time)
        .toString()

    fun noticeFromJson(raw: String): Notice? {
        val o = runCatching { JSONObject(raw) }.getOrNull() ?: return null
        val id = o.optString("id"); val old = o.optString("old"); val new = o.optString("new")
        val crc = o.optString("crc")
        if (id.isEmpty() || old.isEmpty() || new.isEmpty() || crc.isEmpty() || old == new) return null
        return Notice(id, old, new, crc, o.optString("device"), o.optLong("time"))
    }

    /**
     * 付け替えの伝達記録を、全バックエンド分の送り待ちに積む。
     * 自分の記録は最初から適用済みにしておく（自分の付け替えは済んでいるため、
     * 同期先から読み直しても追随し直さない）。
     */
    @Synchronized
    private fun queueNotice(context: Context, oldRomName: String, newRomName: String, crc: String) {
        if (oldRomName == newRomName) return
        val notice = Notice(
            UUID.randomUUID().toString().replace("-", ""),
            oldRomName, newRomName, crc,
            SyncMeta.deviceName(context), System.currentTimeMillis()
        )
        val backends = (SyncState.ALL_BACKENDS + FolderSync.destinationBackends(context)).distinct()
        for (backend in backends) {
            val cur = pendingNotices(context, backend)
            writeNotices(context, backend, cur + notice)
        }
        markNoticeApplied(context, notice.id)
    }

    @Synchronized
    fun pendingNotices(context: Context, backend: String): List<Notice> {
        val raw = prefs(context).getString(KEY_NOTICE_PREFIX + backend, null) ?: return emptyList()
        val arr = runCatching { JSONArray(raw) }.getOrNull() ?: return emptyList()
        val out = ArrayList<Notice>()
        for (i in 0 until arr.length()) {
            val o = arr.optJSONObject(i) ?: continue
            noticeFromJson(o.toString())?.let { out += it }
        }
        return out
    }

    private fun writeNotices(context: Context, backend: String, items: List<Notice>) {
        val arr = JSONArray()
        for (n in items) arr.put(JSONObject(noticeToJson(n)))
        prefs(context).edit().putString(KEY_NOTICE_PREFIX + backend, arr.toString()).apply()
    }

    /** 送り終えた記録を送り待ちから落とす */
    @Synchronized
    fun clearNotices(context: Context, backend: String, ids: Collection<String>) {
        if (ids.isEmpty()) return
        writeNotices(context, backend, pendingNotices(context, backend).filterNot { it.id in ids })
    }

    /** 巻き戻した付け替えの記録を送り待ちから取り除く（まだ送っていない分） */
    @Synchronized
    private fun removeQueuedNotices(context: Context, oldRomName: String, newRomName: String) {
        val backends = (SyncState.ALL_BACKENDS + FolderSync.destinationBackends(context)).distinct()
        for (backend in backends) {
            writeNotices(context, backend, pendingNotices(context, backend)
                .filterNot { it.oldRomName == oldRomName && it.newRomName == newRomName })
        }
    }

    @Synchronized
    fun isNoticeApplied(context: Context, id: String): Boolean {
        val raw = prefs(context).getString(KEY_APPLIED_NOTICES, null) ?: return false
        val arr = runCatching { JSONArray(raw) }.getOrNull() ?: return false
        for (i in 0 until arr.length()) if (arr.optString(i) == id) return true
        return false
    }

    @Synchronized
    fun markNoticeApplied(context: Context, id: String) {
        val cur = ArrayList<String>()
        val raw = prefs(context).getString(KEY_APPLIED_NOTICES, null)
        val arr = if (raw == null) JSONArray() else runCatching { JSONArray(raw) }.getOrDefault(JSONArray())
        for (i in 0 until arr.length()) arr.optString(i).takeIf { it.isNotEmpty() && it != id }?.let { cur += it }
        cur += id
        val kept = if (cur.size > APPLIED_MAX) cur.takeLast(APPLIED_MAX) else cur
        val out = JSONArray()
        for (k in kept) out.put(k)
        prefs(context).edit().putString(KEY_APPLIED_NOTICES, out.toString()).apply()
    }

    /**
     * 他の端末の名前変更の記録へ追随する。自分の ROM に旧名のものがあり、
     * 中身（CRC）が記録と一致するときだけ、アプリ内の名前変更（RomRename）と
     * 同じ手順で ROM ごと付け替える（同期対象ファイルだけを付け替えると、
     * この端末のゲームとセーブの結び付きが切れてしまうため）。
     * 戻り値：true＝処理済み（追随した／対象が無い／追随できないと確定した。
     * 呼び出し側は適用済みにしてよい）。false＝失敗したので次回に回す。
     */
    fun followNotice(context: Context, notice: Notice): Boolean {
        val store = RomStore(context)
        val entries = runCatching { store.listRoms() }.getOrDefault(emptyList())
        val entry = entries.firstOrNull { it.name == notice.oldRomName } ?: return true
        // 新名の ROM が既にあるなら、付け替えは行わない（どちらのデータも消さない）
        if (entries.any { it.name != notice.oldRomName && it.name.equals(notice.newRomName, ignoreCase = true) }) return true
        // 拡張子が違うものは別のゲームとして扱う（RomRename は拡張子を変えない）
        if (entry.name.substringAfterLast('.', "") != notice.newRomName.substringAfterLast('.', "")) return true
        // 中身が一致しないものは、同名の別のゲームなので触らない
        val crc = runCatching { RomIdent.crc(context, entry) }.getOrNull() ?: return false
        if (crc != notice.crc) return true
        val newBase = notice.newRomName.substringBeforeLast('.')
        val result = runCatching { RomRename.rename(context, store, entry, newBase) }.getOrNull() ?: return false
        return when (result.outcome) {
            RomRename.Outcome.DONE -> true
            RomRename.Outcome.FAILED -> false // 一時的な失敗は次回の同期でやり直す
            else -> true // EXISTS / INVALID / SHARED は、この端末では追随できないと確定
        }
    }

    /** 同期先の記録置き場の掃除：古いものから落として [LEDGER_MAX] 件までに保つ材料を返す */
    fun ledgerOverflow(notices: List<Notice>, keep: Int = LEDGER_MAX): List<Notice> =
        if (notices.size <= keep) emptyList() else notices.sortedBy { it.time }.take(notices.size - keep)

    // ---- 画面写真の付け替え（項目4） ----

    /**
     * 画面写真の名前の接頭辞（表示名が無いゲームだけ、ROM の基名から作る）。
     * 表示名が付いているゲームは、名前変更でも表示名が変わらず、画面写真の
     * 名前も変わらないため null（付け替え不要）。
     */
    private fun shotPrefix(store: RomStore, romName: String): String? {
        if (store.title(romName).isNotEmpty()) return null
        return MediaSaver.fileNamePart(romName.substringBeforeLast('.'))
    }

    private fun retagShots(context: Context, store: RomStore, oldRomName: String, newRomName: String) {
        val oldPrefix = shotPrefix(store, oldRomName) ?: return
        val newPrefix = MediaSaver.fileNamePart(newRomName.substringBeforeLast('.'))
        moveShots(context, oldPrefix, newPrefix)
    }

    /** [retagShots] の巻き戻し（付け替え前の表示名の記録が旧名側に残っている前提） */
    private fun unretagShots(context: Context, store: RomStore, oldRomName: String, newRomName: String) {
        val oldPrefix = shotPrefix(store, oldRomName) ?: return
        val newPrefix = MediaSaver.fileNamePart(newRomName.substringBeforeLast('.'))
        moveShots(context, newPrefix, oldPrefix)
    }

    /**
     * 端末側の画面写真を接頭辞で付け替え、同期先分は待ち行列に積む。
     * 付け替え先に同名があるものは上書きせず、その 1 件だけ飛ばす。
     */
    private fun moveShots(context: Context, oldPrefix: String, newPrefix: String) {
        if (oldPrefix == newPrefix) return
        val shots = runCatching { ShotStore.localShots(context) }.getOrDefault(emptyList())
        val existing = shots.mapTo(HashSet()) { it.name }
        for (shot in shots) {
            val n = shot.name
            if (n.length <= oldPrefix.length || !n.startsWith(oldPrefix) || n[oldPrefix.length] != '_') continue
            val target = newPrefix + n.substring(oldPrefix.length)
            if (target in existing) continue
            val moved = runCatching {
                when {
                    shot.file != null -> {
                        val to = File(shot.file.parentFile, target)
                        !to.exists() && shot.file.renameTo(to)
                    }
                    shot.uri != null -> {
                        val values = ContentValues().apply {
                            put(MediaStore.MediaColumns.DISPLAY_NAME, target)
                        }
                        context.contentResolver.update(shot.uri, values, null, null) > 0
                    }
                    else -> false
                }
            }.getOrDefault(false)
            if (moved) existing += target
        }
        // 同期先分：同期済みの控えにある名前から、このゲームのものを待ち行列へ
        val backends = (SyncState.ALL_BACKENDS + FolderSync.destinationBackends(context)).distinct()
        for (backend in backends) {
            val queue = ArrayList<RemoteRename>()
            for (name in SyncExtra.syncedShots(context, backend).keys) {
                if (name.length > oldPrefix.length && name.startsWith(oldPrefix) &&
                    name[oldPrefix.length] == '_'
                ) {
                    queue += RemoteRename(
                        SyncExtra.FOLDER_SHOTS, name, newPrefix + name.substring(oldPrefix.length)
                    )
                }
            }
            if (queue.isNotEmpty()) addToQueue(context, backend, queue)
        }
    }
}
