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
    // 適用済みの保持は台帳の保持（バックエンドごとに最大 LEDGER_MAX 件）より
    // 十分大きく取る（複数バックエンド分の台帳に残る記録が、適用済みから
    // 落ちて再び発火しないようにするため）
    private const val APPLIED_MAX = 1000
    /** 台帳の掃除で、作られてからこの期間を過ぎていない記録は消さない（他端末の未読分を守る） */
    private const val LEDGER_MIN_AGE_MS = 30L * 24 * 60 * 60 * 1000

    data class Rename(val oldRomName: String, val newRomName: String)

    data class RemoteRename(val folder: String, val oldName: String, val newName: String)

    private fun prefs(context: Context) = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    // ---- ROM の同一性の控え ----

    private fun loadIds(context: Context): LinkedHashMap<String, String> {
        val raw = runCatching { prefs(context).getString(KEY_ROM_IDS, null) }.getOrNull() ?: return LinkedHashMap()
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
        pruneExpiredChoices(context)
        writeDeclined(context, declinedEntries(context))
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
        // 新しく現れた ROM の中身が読めないものがあると、その回の検出では
        // 消えた名前の行き先が決められない。行き先不明のまま控えから落とすと
        // 二度と検出されなくなるため、読めなかった分がある回は消えた名前の
        // 控えを残し、次回の検出でやり直す
        var unreadableAdded = false
        val found = ArrayList<Rename>()
        if (vanished.isNotEmpty() && added.isNotEmpty()) {
            val claimed = HashSet<String>()
            for (e in added) {
                val crc = RomIdent.crc(context, e)
                if (crc == null) { unreadableAdded = true; continue }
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
        // 残っている候補の棚卸し：行き先が今回の付け替えで決まった組・
        // 新しい名前の ROM が消えた組・候補が全て戻ってきた組は落とす。
        // 候補が 1 つだけ残っている組は、もはや曖昧ではないため通常の
        // 検出と同じく付け替える（残したままでは提示され直し続ける）
        for (choice in pendingChoices(context)) {
            if (found.any { it.newRomName == choice.newRomName }) {
                removePendingChoice(context, choice)
                continue
            }
            val newEntry = entries.firstOrNull { it.name == choice.newRomName }
            if (newEntry == null) {
                removePendingChoice(context, choice)
                continue
            }
            val alive = choice.candidates.filter { it !in currentNames }
            if (alive.isEmpty()) {
                removePendingChoice(context, choice)
                continue
            }
            if (alive.size == 1) {
                val crcNow = runCatching { RomIdent.crc(context, newEntry) }.getOrNull()
                if (crcNow == choice.crc) {
                    val r = Rename(alive[0], choice.newRomName)
                    applyLocal(context, store, r)
                    queueNotice(context, r.oldRomName, r.newRomName, choice.crc)
                    found += r
                }
                removePendingChoice(context, choice)
            }
        }
        // 控えを現在の状態へ寄せる（付け替えた分は新名で残す）。
        // 中身は印（大きさ・更新日時・ヘッダーの指紋）で確かめた最新の値を
        // 優先する：前回の値をそのまま使うと、同名のまま中身を入れ替えた
        // ROM で古い CRC が残り続け、伝達記録に前の内容が載ってしまう。
        // 読めないときだけ前回の値へ倒す
        val ids = LinkedHashMap<String, String>()
        for (e in entries) {
            val crc = RomIdent.crc(context, e) ?: prev[e.name]
                ?: found.firstOrNull { it.newRomName == e.name }
                    ?.let { prev[it.oldRomName] }
            if (crc != null) ids[e.name] = crc
        }
        // 中身が読めない新しい ROM があった回は、消えた名前の控えを落とさない
        // （行き先が決められなかった名前変更を、次回に検出し直すため）
        if (unreadableAdded) {
            for (v in vanished) {
                if (v !in ids && found.none { it.oldRomName == v }) prev[v]?.let { ids[v] = it }
            }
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
            renameNameKeyedRecords(context, store, oldRomName, newRomName)
            retagShots(context, store, oldRomName, newRomName)
        }
        val ids = loadIds(context)
        var crc = ids[oldRomName]
        if (crc == null) {
            // 控えに無い（同期で一度も検出していない）ときは、付け替え後の
            // ROM から中身を求める（別の端末への伝達の材料）
            crc = runCatching {
                store.listRoms().firstOrNull { it.name == newRomName }?.let { RomIdent.crc(context, it) }
            }.getOrNull()
        }
        // 別の端末へ伝える記録を先に積む（中身が分からないときは積まない。
        // 受け側は中身の一致でしか追随しないため、材料の無い記録は意味がない）。
        // 同一性の控えの付け替えより前に積むのは、途中で落ちても伝達記録が
        // 残り、次回の検出で付け替え直しが二重に走らないようにするため
        // （followRenames の検出経路と同じ順序）
        if (crc != null) queueNotice(context, oldRomName, newRomName, crc)
        if (ids.remove(oldRomName) != null && crc != null) {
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
            renameNameKeyedRecords(context, store, newRomName, oldRomName)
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
        renameNameKeyedRecords(context, store, r.oldRomName, r.newRomName)
        retagShots(context, store, r.oldRomName, r.newRomName)
    }

    /**
     * 名前・保存キーで引く記録類の付け替え（アプリ内の名前変更 RomRename が
     * 行っているものと同じ組）。同期が検出した名前変更でも同じ記録が付いて
     * こないと、アートの選択・ライブラリの表示名の控え・CRC の控えが旧名に
     * 残り、付け替えたゲームでアートが外れたり別ゲーム扱いになったりする。
     */
    private fun renameNameKeyedRecords(context: Context, store: RomStore, oldRomName: String, newRomName: String) {
        if (oldRomName == newRomName) return
        runCatching { store.renameGameRecords(oldRomName, newRomName) }
        runCatching { Library.renameGame(Library.prefs(context), oldRomName, newRomName) }
        // 変更前の名前が当たっていたロムハック項目の同一性を、新しい保存キー側へ
        // 残す（アプリ内の名前変更 RomRename と同じ。同期が検出した付け替えでも
        // これが無いと、同一性の記録が無かったゲームは名前変更のたびに
        // 専用アートの照合から外れる）。当たっていた項目は、付け替え前の
        // 名前だけから組み立てた入口で求める（実ファイルは付け替え済みのため）
        val rhLabel = runCatching {
            RepoArt.romhackLabelImage(context, RomStore.RomEntry(oldRomName, null, null))
        }.getOrNull()
        val rhBox = runCatching {
            RepoArt.romhackBoxImage(context, RomStore.RomEntry(oldRomName, null, null))
        }.getOrNull()
        runCatching {
            RepoArt.renameChoices(context, store.saveKey(oldRomName), store.saveKey(newRomName))
        }
        if (rhLabel != null || rhBox != null) {
            runCatching {
                RepoArt.recordRomhackIdentity(context, store.saveKey(newRomName), rhLabel, rhBox)
            }
        }
        runCatching { RomIdent.renameCache(context, oldRomName, newRomName) }
    }

    /** ファイルの付け替え（結果を確認し、名前変更で移せなければ写して消す。移せなければ元のまま） */
    private fun moveFile(f: File, target: File): Boolean {
        if (target.exists()) return false
        if (runCatching { f.renameTo(target) }.getOrDefault(false)) return true
        return runCatching {
            f.copyTo(target, overwrite = false)
            if (target.length() == f.length()) { f.delete(); true } else { target.delete(); false }
        }.getOrDefault(false)
    }

    /** [applyLocal] の本体（付け替えの指定は鍵から組み立てたものを渡す） */
    private fun applyLocal(context: Context, store: RomStore, oldEx: SyncState.Exclusion, newEx: SyncState.Exclusion) {
        val oldKey = oldEx.saveKey
        val newKey = newEx.saveKey
        if (oldKey == newKey) return
        // 鍵としてあり得ない形（空・区切り文字を含む）は、付け替え自体を止める
        if (oldKey.isEmpty() || newKey.isEmpty() || '/' in oldKey || '\\' in oldKey ||
            '/' in newKey || '\\' in newKey || oldKey == "." || oldKey == ".." ||
            newKey == "." || newKey == ".."
        ) return
        // セーブ・ステート・チート・サムネイル：分類ごとの厳密な名前の形で
        // 付け替える（接頭辞の重なる別ゲームのファイルを巻き込まない。
        // .beforesync 等の付属ファイルも、元の名前に続く形なので一緒に付いてくる）
        for (dirName in listOf("saves", "states", "cheats", "thumbs")) {
            val dir = if (dirName == "thumbs") {
                store.thumbFile("x").parentFile ?: continue
            } else UserData.dir(context, dirName)
            for (f in dir.listFiles().orEmpty()) {
                if (!f.isFile) continue
                val n = f.name
                if (!n.startsWith(oldKey)) continue
                if (!SyncState.belongsToGameStrict(dirName, n, oldEx)) continue
                moveFile(f, File(dir, newKey + n.substring(oldKey.length)))
            }
        }
        // ゲームごとの設定ファイル
        val prefsDir = File(context.applicationInfo.dataDir, "shared_prefs")
        val oldPrefs = File(prefsDir, oldEx.prefsBase + ".xml")
        val newPrefs = File(prefsDir, newEx.prefsBase + ".xml")
        if (oldPrefs.isFile) moveFile(oldPrefs, newPrefs)
        // セーブエディタのプラグイン（saveedit/<保存キー>/ のフォルダごと）。
        // 付け替え先のフォルダが既にある場合は、フォルダごと付け替える代わりに
        // 中身を統合する（先にあるファイルは上書きせず、無いものだけ移す。
        // 統合せずに旧側を残すと、旧名のまま同期され続けるため）
        val oldPlugins = File(UserData.dir(context, "saveedit"), oldKey)
        val newPlugins = File(UserData.dir(context, "saveedit"), newKey)
        if (oldPlugins.isDirectory && !newPlugins.exists()) {
            runCatching { oldPlugins.renameTo(newPlugins) }
        } else if (oldPlugins.isDirectory && newPlugins.isDirectory) {
            for (f in oldPlugins.listFiles().orEmpty()) {
                if (f.isFile) moveFile(f, File(newPlugins, f.name))
            }
            if (oldPlugins.listFiles().orEmpty().isEmpty()) {
                runCatching { oldPlugins.delete() }
            }
        }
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
                if (name == oldEx.saveKey + ".cheats") newEx.saveKey + ".cheats" else null
            else -> SyncState.renamedFileName(folder, name, oldEx, newEx)
        }
    }

    // ---- 同期先の付け替え待ち行列 ----

    @Synchronized
    fun pendingRemoteRenames(context: Context, backend: String): List<RemoteRename> {
        val raw = runCatching { prefs(context).getString(KEY_QUEUE_PREFIX + backend, null) }.getOrNull() ?: return emptyList()
        val arr = runCatching { JSONArray(raw) }.getOrNull() ?: return emptyList()
        val out = ArrayList<RemoteRename>()
        for (i in 0 until arr.length()) {
            val o = arr.optJSONObject(i) ?: continue
            val f = o.optString("f"); val old = o.optString("o"); val new = o.optString("n")
            // 画面写真は同期の対象から外れたため、旧版で積まれた分は読み飛ばす
            // （同期先の screenshots フォルダには触らない）
            if (f == SyncExtra.FOLDER_SHOTS) continue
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

    /** そのバックエンドの付け替え待ち行列と伝達記録を全て消す（同期先の切り替え用） */
    @Synchronized
    fun clearQueue(context: Context, backend: String) {
        prefs(context).edit()
            .remove(KEY_QUEUE_PREFIX + backend)
            .remove(KEY_NOTICE_PREFIX + backend)
            .apply()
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
    data class PendingChoice(val newRomName: String, val crc: String, val candidates: List<String>, val time: Long = 0L)

    /** 候補と却下の記録の保持期間（過ぎたものは古い状態への誤爆を防ぐため落とす） */
    private const val CHOICE_KEEP_MS = 90L * 24 * 60 * 60 * 1000
    private const val DECLINED_MAX = 200

    @Synchronized
    fun pendingChoices(context: Context): List<PendingChoice> {
        val raw = runCatching { prefs(context).getString(KEY_CHOICES, null) }.getOrNull() ?: return emptyList()
        val arr = runCatching { JSONArray(raw) }.getOrNull() ?: return emptyList()
        val out = ArrayList<PendingChoice>()
        for (i in 0 until arr.length()) {
            val o = arr.optJSONObject(i) ?: continue
            val n = o.optString("n"); val c = o.optString("c")
            val cands = ArrayList<String>()
            val ca = o.optJSONArray("o") ?: JSONArray()
            for (j in 0 until ca.length()) ca.optString(j).takeIf { it.isNotEmpty() }?.let { cands += it }
            if (n.isNotEmpty() && c.isNotEmpty() && cands.size > 1) {
                out += PendingChoice(n, c, cands, o.optLong("t"))
            }
        }
        return out
    }

    private fun writeChoices(context: Context, items: List<PendingChoice>) {
        val now = System.currentTimeMillis()
        val arr = JSONArray()
        for (p in items) {
            val ca = JSONArray()
            for (c in p.candidates) ca.put(c)
            // 時刻の無い旧形式の記録は、書き戻すときに今の時刻を刻む
            // （移行直後に一斉に期限切れにならないようにするため）
            val t = if (p.time > 0) p.time else now
            arr.put(JSONObject().put("n", p.newRomName).put("c", p.crc).put("o", ca).put("t", t))
        }
        prefs(context).edit().putString(KEY_CHOICES, arr.toString()).apply()
    }

    /** 期限を過ぎた候補を落とす（残り続けると、後から現れた別の ROM へ古い候補が提示され直す） */
    @Synchronized
    private fun pruneExpiredChoices(context: Context) {
        val cur = pendingChoices(context)
        val kept = cur.filter { it.time <= 0 || System.currentTimeMillis() - it.time <= CHOICE_KEEP_MS }
        if (kept.size != cur.size) writeChoices(context, kept)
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

    /**
     * 「どれでもない」と答えた組の控え（キー→答えた時刻）。
     * 形式は「新しい名前\nCRC\n時刻」の文字列の配列。時刻の無い旧形式は
     * 時刻 0 として読み、書き戻すときに今の時刻を刻む。
     */
    private fun declinedEntries(context: Context): LinkedHashMap<String, Long> {
        val raw = runCatching { prefs(context).getString(KEY_DECLINED, null) }.getOrNull() ?: return LinkedHashMap()
        val arr = runCatching { JSONArray(raw) }.getOrNull() ?: return LinkedHashMap()
        val out = LinkedHashMap<String, Long>()
        for (i in 0 until arr.length()) {
            val s = arr.optString(i)
            if (s.isEmpty()) continue
            val parts = s.split("\n")
            if (parts.size < 2) continue
            out[parts[0] + "\n" + parts[1]] = parts.getOrNull(2)?.toLongOrNull() ?: 0L
        }
        return out
    }

    private fun writeDeclined(context: Context, entries: Map<String, Long>) {
        val now = System.currentTimeMillis()
        // 期限を過ぎたものは落とし、新しいものから上限件数だけ残す
        val kept = entries.entries
            .filter { it.value <= 0 || now - it.value <= CHOICE_KEEP_MS }
            .sortedBy { it.value }
            .takeLast(DECLINED_MAX)
        val arr = JSONArray()
        for ((k, t) in kept) arr.put(k + "\n" + (if (t > 0) t else now))
        prefs(context).edit().putString(KEY_DECLINED, arr.toString()).apply()
    }

    private fun isDeclined(context: Context, newRomName: String, crc: String): Boolean =
        declinedEntries(context).containsKey("$newRomName\n$crc")

    @Synchronized
    fun declineChoice(context: Context, choice: PendingChoice) {
        // 表示中の写しで答えが来た場合、保存されている現在の組と食い違って
        // いたら、変わった組への回答にはしない（現在の記録を優先する）
        val stored = pendingChoices(context)
            .firstOrNull { it.newRomName == choice.newRomName && it.crc == choice.crc }
        if (stored == null || stored.candidates != choice.candidates) return
        removePendingChoice(context, choice)
        val entries = declinedEntries(context)
        entries["${choice.newRomName}\n${choice.crc}"] = System.currentTimeMillis()
        writeDeclined(context, entries)
    }

    /**
     * 利用者が選んだ候補で付け替えを行う（端末側の付け替え＋待ち行列＋
     * 画面写真＋伝達記録＋同一性の控え）。重い処理なので裏の糸で呼ぶこと。
     * 適用の直前に、保存されている現在の組と実状態を確かめ直す：表示中の
     * 写しが古くなっていたり、ROM の状態が変わっていたりしたら、その組は
     * 落として付け替えは行わない（無関係な同名 ROM への付け替えを防ぐ）。
     */
    @Synchronized
    fun applyChosenRename(context: Context, choice: PendingChoice, chosenOld: String) {
        if (chosenOld !in choice.candidates) return
        // 保存されている現在の組と一致しなければ、表示中の写しは古い
        val stored = pendingChoices(context)
            .firstOrNull { it.newRomName == choice.newRomName && it.crc == choice.crc }
        if (stored == null || stored.candidates != choice.candidates) return
        val store = RomStore(context)
        val entries = runCatching { store.listRoms() }.getOrDefault(emptyList())
        val newEntry = entries.firstOrNull { it.name == choice.newRomName }
        // 新しい名前の ROM が無い・中身が候補の記録と違う・選んだ旧名の ROM が
        // 戻ってきている場合は、状態が変わっているため適用しない（組は落とす）
        val crcNow = newEntry?.let { runCatching { RomIdent.crc(context, it) }.getOrNull() }
        if (newEntry == null || crcNow != choice.crc ||
            entries.any { it.name == chosenOld }
        ) {
            removePendingChoice(context, choice)
            return
        }
        applyLocal(context, store, Rename(chosenOld, choice.newRomName))
        queueNotice(context, chosenOld, choice.newRomName, choice.crc)
        val ids = loadIds(context)
        if (ids.remove(chosenOld) != null || choice.newRomName !in ids) {
            ids[choice.newRomName] = choice.crc
            saveIds(context, ids)
        }
        removePendingChoice(context, choice)
        retargetChainedChoices(context, store, chosenOld, choice.newRomName)
    }

    /**
     * 付け替えの連鎖：中間名（[intermediate]）を新しい名前とする候補が
     * 残っていたら、付け替え済みの最新名（[finalNew]）へつなぎ直す。
     * 候補が 1 つに絞れていればそのまま付け替え、複数残っていれば
     * 行き先だけ最新名へ書き換えて利用者の選択を残す。
     */
    private fun retargetChainedChoices(context: Context, store: RomStore, intermediate: String, finalNew: String) {
        val currentNames = runCatching { store.listRoms() }.getOrDefault(emptyList()).map { it.name }
        for (other in pendingChoices(context)) {
            if (other.newRomName != intermediate) continue
            val alive = other.candidates.filter { it !in currentNames }
            when {
                alive.isEmpty() -> removePendingChoice(context, other)
                alive.size == 1 -> {
                    applyLocal(context, store, Rename(alive[0], finalNew))
                    queueNotice(context, alive[0], finalNew, other.crc)
                    val ids = loadIds(context)
                    if (ids.remove(alive[0]) != null || finalNew !in ids) {
                        ids[finalNew] = other.crc
                        saveIds(context, ids)
                    }
                    removePendingChoice(context, other)
                }
                else -> {
                    removePendingChoice(context, other)
                    addPendingChoice(context, PendingChoice(finalNew, other.crc, alive, other.time))
                }
            }
        }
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
        val raw = runCatching { prefs(context).getString(KEY_NOTICE_PREFIX + backend, null) }.getOrNull() ?: return emptyList()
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
        val raw = runCatching { prefs(context).getString(KEY_APPLIED_NOTICES, null) }.getOrNull() ?: return false
        val arr = runCatching { JSONArray(raw) }.getOrNull() ?: return false
        for (i in 0 until arr.length()) if (arr.optString(i) == id) return true
        return false
    }

    @Synchronized
    fun markNoticeApplied(context: Context, id: String) {
        val cur = ArrayList<String>()
        val raw = runCatching { prefs(context).getString(KEY_APPLIED_NOTICES, null) }.getOrNull()
        val arr = if (raw == null) JSONArray() else runCatching { JSONArray(raw) }.getOrDefault(JSONArray())
        for (i in 0 until arr.length()) arr.optString(i).takeIf { it.isNotEmpty() && it != id }?.let { cur += it }
        cur += id
        val kept = if (cur.size > APPLIED_MAX) cur.takeLast(APPLIED_MAX) else cur
        val out = JSONArray()
        for (k in kept) out.put(k)
        prefs(context).edit().putString(KEY_APPLIED_NOTICES, out.toString()).apply()
    }

    /** [followNoticeDetailed] の結果 */
    enum class FollowOutcome {
        /** 追随した（または追随する材料が揃い、付け替えを行った） */
        APPLIED,

        /** この端末では対象外と確定した（対象が無い・却下済み・後から入った ROM・中身違い等） */
        NOT_APPLICABLE,

        /** 新名の ROM が既にあり、この端末では別の名前へ変わっていた（名前が分かれた） */
        DIVERGED,

        /** 一時的な失敗。適用済みにせず、次回の同期でやり直す */
        FAILED
    }

    /**
     * 他の端末の名前変更の記録へ追随する。自分の ROM に旧名のものがあり、
     * 中身（CRC）が記録と一致するときだけ、アプリ内の名前変更（RomRename）と
     * 同じ手順で ROM ごと付け替える（同期対象ファイルだけを付け替えると、
     * この端末のゲームとセーブの結び付きが切れてしまうため）。
     * 戻り値：true＝処理済み（追随した／対象が無い／追随できないと確定した。
     * 呼び出し側は適用済みにしてよい）。false＝失敗したので次回に回す。
     */
    fun followNotice(context: Context, notice: Notice): Boolean =
        followNoticeDetailed(context, notice) != FollowOutcome.FAILED

    fun followNoticeDetailed(context: Context, notice: Notice): FollowOutcome {
        // 利用者が「どれでもない」と答えた組は、伝達経由でも付け替えない
        if (isDeclined(context, notice.newRomName, notice.crc)) return FollowOutcome.NOT_APPLICABLE
        val store = RomStore(context)
        val entries = runCatching { store.listRoms() }.getOrDefault(emptyList())
        val entry = entries.firstOrNull { it.name == notice.oldRomName }
            ?: return FollowOutcome.NOT_APPLICABLE
        // この端末でその ROM が現れたのが記録より後なら、記録が作られた
        // 時点では存在しなかった別物の可能性があるため付け替えない
        // （古い記録が、入れ直した同名・同内容の ROM に発火するのを防ぐ）
        if (notice.time > 0) {
            val seen = Library.firstSeen(Library.prefs(context), notice.oldRomName)
            if (seen > notice.time) return FollowOutcome.NOT_APPLICABLE
        }
        // 新名の ROM が既にあるなら、付け替えは行わない（どちらのデータも消さない）。
        // この端末では別の名前へ変わっていたということなので、分かれた扱いにする
        if (entries.any { it.name != notice.oldRomName && it.name.equals(notice.newRomName, ignoreCase = true) }) {
            return FollowOutcome.DIVERGED
        }
        // 拡張子が違うものは別のゲームとして扱う（RomRename は拡張子を変えない）。
        // 大文字小文字だけの違いは、存在確認（大小を区別しない）とそろえて同じ拡張子として扱う
        if (!entry.name.substringAfterLast('.', "")
                .equals(notice.newRomName.substringAfterLast('.', ""), ignoreCase = true)
        ) return FollowOutcome.NOT_APPLICABLE
        // 中身が一致しないものは、同名の別のゲームなので触らない
        val crc = runCatching { RomIdent.crc(context, entry) }.getOrNull()
            ?: return FollowOutcome.FAILED
        if (crc != notice.crc) return FollowOutcome.NOT_APPLICABLE
        val newBase = notice.newRomName.substringBeforeLast('.')
        val result = runCatching { RomRename.rename(context, store, entry, newBase) }.getOrNull()
            ?: return FollowOutcome.FAILED
        return when (result.outcome) {
            RomRename.Outcome.DONE -> FollowOutcome.APPLIED
            RomRename.Outcome.FAILED -> FollowOutcome.FAILED // 一時的な失敗は次回の同期でやり直す
            else -> FollowOutcome.NOT_APPLICABLE // EXISTS / INVALID / SHARED は、この端末では追随できないと確定
        }
    }

    /**
     * 台帳の記録の一覧へ追随する（エンジン共通）。時刻の古い順に適用し、
     * 連鎖（A→B の後に B→C）では前提の記録が先に済むよう、旧名の ROM が
     * この端末に無く前提の記録が未適用の間は、その記録を適用済みにせず
     * 後回しにする。名前が分かれた記録は同期の記録へ残す。
     */
    fun applyNotices(context: Context, backend: String, notices: List<Notice>) {
        val sorted = notices.sortedBy { if (it.time > 0) it.time else Long.MAX_VALUE }
        val pending = sorted.filter { !isNoticeApplied(context, it.id) }.toMutableList()
        var guard = pending.size + 1
        while (pending.isNotEmpty() && guard-- > 0) {
            val names = runCatching { RomStore(context).listRoms() }.getOrDefault(emptyList())
                .mapTo(HashSet()) { it.name }
            var progressed = false
            val iter = pending.iterator()
            while (iter.hasNext()) {
                val n = iter.next()
                val chainBlocked = n.oldRomName !in names &&
                    pending.any { it !== n && it.newRomName == n.oldRomName }
                if (chainBlocked) continue
                when (followNoticeDetailed(context, n)) {
                    FollowOutcome.APPLIED, FollowOutcome.NOT_APPLICABLE -> {
                        markNoticeApplied(context, n.id)
                        iter.remove()
                        progressed = true
                    }
                    FollowOutcome.DIVERGED -> {
                        recordLedgerIssue(context, backend, n.oldRomName, "renamediverged")
                        markNoticeApplied(context, n.id)
                        iter.remove()
                        progressed = true
                    }
                    FollowOutcome.FAILED -> iter.remove() // 次回の同期でやり直す
                }
            }
            if (!progressed) break
        }
    }

    /**
     * 台帳まわりの異常を同期の記録へ残す。同じ対象・同じ内容は、直近の
     * 記録が同じなら重ねない（同期のたびに同じ記録が増えないように）。
     */
    fun recordLedgerIssue(context: Context, backend: String, name: String, detail: String) {
        val last = SyncLog.entries(context, backend)
            .firstOrNull { it.kind == SyncLog.KIND_RENAME && it.name == name }
        if (last != null && !last.ok && last.detail == detail) return
        SyncLog.record(context, backend, SyncLog.KIND_RENAME, LEDGER_FOLDER, name, false, detail)
    }

    /**
     * 台帳の掃除で消す対象を決める。戻り値は（消す記録, 消す読めないファイル名）。
     * ・読めないファイルは、どの版でも適用できないため掃除の対象に含める。
     * ・時刻の無い記録は最も新しいものとして扱い、削除の順位から外す。
     * ・作られてから [LEDGER_MIN_AGE_MS] を過ぎていない記録は消さない
     *   （まだ読んでいない端末へ名前変更が伝わらなくなるのを防ぐ）。
     */
    fun ledgerCleanup(
        notices: List<Notice>,
        unreadable: List<String>,
        now: Long = System.currentTimeMillis()
    ): Pair<List<Notice>, List<String>> {
        // 読めないファイルは、件数に関わらず掃除の対象（どの版でも適用できない
        // 形のため、残すと同期のたびに読み直しと解釈失敗を繰り返す）
        val dropFiles = unreadable.toList()
        val excess = notices.size - LEDGER_MAX
        if (excess <= 0) return emptyList<Notice>() to dropFiles
        val ordered = notices.sortedBy { if (it.time > 0) it.time else Long.MAX_VALUE }
        val dropNotices = ordered.take(excess)
            .filter { it.time > 0 && now - it.time >= LEDGER_MIN_AGE_MS }
        return dropNotices to dropFiles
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
     * 端末側の画面写真を接頭辞で付け替える。画面写真は同期の対象から外れた
     * ため、同期先分は待ち行列に積まない（同期先の写真には触らない）。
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
    }
}
