package com.mgba.emulator

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import kotlin.math.abs

/**
 * クラウド同期（CloudSync）と NAS 同期（NasSync）で共用する「同期の記録」。
 *
 * 置き場所は専用の SharedPreferences（"sync_state"）。中身は 3 種類：
 *   1. 合意時刻：ファイルごとに「前回の同期で両側が一致した更新時刻」。
 *      これがあると、次回の同期で「端末だけ変わった／同期先だけ変わった／
 *      両方変わった（競合）」を見分けられる。記録が無いファイルは従来どおり
 *      時刻の直接比べで決める（初回の同期は競合にならない）。
 *   2. 未解決の競合：両方変わったファイルの控え。同期ではそのファイルを
 *      飛ばして両側とも触らず、次にライブラリが表示されたときに
 *      どちらを残すか利用者に選んでもらう（SyncUi）。
 *   3. 同期から外すゲーム：ゲームごとに、そのゲームのセーブ・ステート・
 *      設定ファイルを同期対象から外す指定（保存キーと設定ファイル名の対）。
 *
 * 時刻の比べ方のゆるみは両エンジンと同じ 2 秒。
 */
object SyncState {
    const val BACKEND_CLOUD = "cloud"
    const val BACKEND_NAS = "nas"
    /** フォルダ同期（項目25）。SyncMeta の提供者キーとしても同じ文字列を使う */
    const val BACKEND_FOLDER = "folder"

    const val FOLDER_SAVES = "saves"
    const val FOLDER_STATES = "states"
    const val FOLDER_SETTINGS = "settings"

    /** 同期対象のフォルダ（クラウド・NAS で共通の 3 分類） */
    val FOLDERS = listOf(FOLDER_SAVES, FOLDER_STATES, FOLDER_SETTINGS)

    private const val PREFS = "sync_state"
    private const val TOLERANCE_MS = 2000L

    /**
     * このプロセスが始まった時刻（この object が最初に触られた時刻で近似する）。
     * 起動直後は認可やネットワークの準備ができていないことがあるため、その間の
     * 失敗は「準備不足かもしれない」として、少し置いてからの試し直しの対象にする。
     */
    @Volatile var processStartedAt: Long = System.currentTimeMillis()

    /** 起動直後とみなす幅 */
    const val COLD_WINDOW_MS = 120_000L

    /** 起動直後の失敗を試し直すまでの待ち時間 */
    const val COLD_SETTLE_MS = 20_000L

    /** いまが起動直後の幅の中かどうか */
    fun inColdWindow(): Boolean = System.currentTimeMillis() - processStartedAt < COLD_WINDOW_MS

    private fun prefs(context: Context) = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    private fun id(folder: String, name: String) = "$folder/$name"

    // ---- 1. 合意時刻 ----

    private fun agreedMap(context: Context, backend: String): JSONObject {
        val raw = prefs(context).getString("agreed_$backend", null) ?: return JSONObject()
        return runCatching { JSONObject(raw) }.getOrDefault(JSONObject())
    }

    /** 前回の同期で一致した更新時刻。記録が無ければ null */
    @Synchronized
    fun agreed(context: Context, backend: String, folder: String, name: String): Long? {
        val m = agreedMap(context, backend)
        return if (m.has(id(folder, name))) m.optLong(id(folder, name)) else null
    }

    @Synchronized
    fun setAgreed(context: Context, backend: String, folder: String, name: String, time: Long) {
        val m = agreedMap(context, backend)
        m.put(id(folder, name), time)
        prefs(context).edit().putString("agreed_$backend", m.toString()).apply()
    }

    @Synchronized
    fun clearAgreed(context: Context, backend: String, folder: String, name: String) {
        val m = agreedMap(context, backend)
        if (!m.has(id(folder, name))) return
        m.remove(id(folder, name))
        prefs(context).edit().putString("agreed_$backend", m.toString()).apply()
    }

    /** 両側とも合意時刻から動いたか（片方だけなら false）。記録が無いときは判定できないので false */
    fun bothChanged(localTime: Long, remoteTime: Long, agreed: Long): Boolean =
        abs(localTime - agreed) > TOLERANCE_MS && abs(remoteTime - agreed) > TOLERANCE_MS

    // ---- 2. 未解決の競合 ----

    data class Conflict(
        val backend: String,
        val folder: String,
        val name: String,
        val localTime: Long,
        val remoteTime: Long,
        /** クラウドだけ：ドライブ側のファイル ID（解決時の受け先）。NAS では null */
        val remoteId: String?,
        val remoteSize: Long,
        /** クラウドだけ：相手側の端末名（アップロード時の appProperties 由来）。無ければ null */
        val device: String?,
        /** 端末側の大きさ（競合の比較表示用。大きさの分からない古い記録では -1） */
        val localSize: Long = -1
    )

    private fun conflictsArray(context: Context, backend: String): JSONArray {
        val raw = prefs(context).getString("conflicts_$backend", null) ?: return JSONArray()
        return runCatching { JSONArray(raw) }.getOrDefault(JSONArray())
    }

    private fun parseConflict(backend: String, o: JSONObject): Conflict? {
        val folder = o.optString("folder")
        val name = o.optString("name")
        if (folder.isEmpty() || name.isEmpty()) return null
        return Conflict(
            backend, folder, name,
            o.optLong("localTime"), o.optLong("remoteTime"),
            o.optString("remoteId").takeIf { it.isNotEmpty() },
            o.optLong("remoteSize", -1L),
            o.optString("device").takeIf { it.isNotEmpty() },
            o.optLong("localSize", -1L)
        )
    }

    @Synchronized
    fun conflicts(context: Context, backend: String): List<Conflict> {
        val arr = conflictsArray(context, backend)
        val out = ArrayList<Conflict>()
        for (i in 0 until arr.length()) {
            val o = arr.optJSONObject(i) ?: continue
            parseConflict(backend, o)?.let { out += it }
        }
        return out
    }

    /** 全バックエンド分の未解決の競合（クラウド→NAS→フォルダ の順。追加のフォルダ同期先分も含む） */
    fun allConflicts(context: Context): List<Conflict> {
        val out = ArrayList<Conflict>()
        out += conflicts(context, BACKEND_CLOUD)
        out += conflicts(context, BACKEND_NAS)
        out += conflicts(context, BACKEND_FOLDER)
        // 追加のフォルダ同期先は "folder#<番号>" のキーで記録されるので、保存先を走査して拾う
        for (key in prefs(context).all.keys) {
            if (key.startsWith("conflicts_folder#")) {
                out += conflicts(context, key.removePrefix("conflicts_"))
            }
        }
        return out
    }

    /**
     * 1 つのバックエンド分の記録（合意時刻・競合・分かれた合意・容量の控え）を
     * まとめて消す。フォルダ同期先を取り除いたときに、その同期先の分だけを落とす。
     */
    @Synchronized
    fun clearBackendState(context: Context, backend: String) {
        prefs(context).edit()
            .remove("agreed_$backend")
            .remove("conflicts_$backend")
            .remove("diverged_$backend")
            .remove("spaceblock_$backend")
            .apply()
    }

    fun hasConflict(context: Context, backend: String, folder: String, name: String): Boolean =
        conflicts(context, backend).any { it.folder == folder && it.name == name }

    /** 競合を記録する（同じファイルの古い記録は新しい控えで置き換える） */
    @Synchronized
    fun addConflict(context: Context, conflict: Conflict) {
        val kept = conflicts(context, conflict.backend)
            .filterNot { it.folder == conflict.folder && it.name == conflict.name }
        val arr = JSONArray()
        for (c in kept + conflict) {
            arr.put(JSONObject()
                .put("folder", c.folder)
                .put("name", c.name)
                .put("localTime", c.localTime)
                .put("remoteTime", c.remoteTime)
                .put("remoteId", c.remoteId ?: "")
                .put("remoteSize", c.remoteSize)
                .put("device", c.device ?: "")
                .put("localSize", c.localSize))
        }
        prefs(context).edit().putString("conflicts_${conflict.backend}", arr.toString()).apply()
    }

    @Synchronized
    fun removeConflict(context: Context, backend: String, folder: String, name: String) {
        val kept = conflicts(context, backend)
            .filterNot { it.folder == folder && it.name == name }
        val arr = JSONArray()
        for (c in kept) {
            arr.put(JSONObject()
                .put("folder", c.folder)
                .put("name", c.name)
                .put("localTime", c.localTime)
                .put("remoteTime", c.remoteTime)
                .put("remoteId", c.remoteId ?: "")
                .put("remoteSize", c.remoteSize)
                .put("device", c.device ?: "")
                .put("localSize", c.localSize))
        }
        prefs(context).edit().putString("conflicts_$backend", arr.toString()).apply()
    }

    // ---- 3. 同期から外すゲーム ----

    /**
     * 外す指定 1 件分：セーブ等のファイル名の接頭辞（保存キー）と、設定ファイルの基名。
     * [blocked] は同期しない同期先（バックエンド名）の組で、null は
     * 「すべての同期先から外す」（従来の除外そのもの。将来増える同期先にも効く）。
     * 記録の無いゲームは、すべての同期先と同期する（従来どおり）。
     */
    data class Exclusion(val saveKey: String, val prefsBase: String, val blocked: Set<String>? = null) {
        /** その同期先と同期しないか */
        fun blocks(backend: String): Boolean = blocked == null || backend in blocked
    }

    @Synchronized
    fun exclusions(context: Context): List<Exclusion> {
        val raw = prefs(context).getString("excluded", null) ?: return emptyList()
        val arr = runCatching { JSONArray(raw) }.getOrNull() ?: return emptyList()
        val out = ArrayList<Exclusion>()
        for (i in 0 until arr.length()) {
            val o = arr.optJSONObject(i) ?: continue
            val k = o.optString("key")
            if (k.isEmpty()) continue
            // "blocked" の無い記録は従来の除外（全同期先）として読む＝移行なしで従来どおり
            val blocked: Set<String>? = if (o.has("blocked")) {
                val ba = o.optJSONArray("blocked")
                val set = LinkedHashSet<String>()
                if (ba != null) for (j in 0 until ba.length()) {
                    val b = ba.optString(j)
                    if (b.isNotEmpty()) set += b
                }
                set
            } else null
            out += Exclusion(k, o.optString("prefs"), blocked)
        }
        return out
    }

    private fun writeExclusions(context: Context, list: List<Exclusion>) {
        val arr = JSONArray()
        for (e in list) {
            val o = JSONObject().put("key", e.saveKey).put("prefs", e.prefsBase)
            e.blocked?.let { b ->
                val ba = JSONArray()
                for (x in b) ba.put(x)
                o.put("blocked", ba)
            }
            arr.put(o)
        }
        prefs(context).edit().putString("excluded", arr.toString()).apply()
    }

    /** ゲームの外す指定（無ければ null） */
    fun gameExclusion(context: Context, store: RomStore, romName: String): Exclusion? {
        val key = store.saveKey(romName)
        return exclusions(context).firstOrNull { it.saveKey == key }
    }

    fun isExcludedGame(context: Context, store: RomStore, romName: String): Boolean =
        gameExclusion(context, store, romName) != null

    /** ゲームがその同期先と同期しないか（記録が無ければ同期する） */
    fun isExcludedFrom(context: Context, backend: String, store: RomStore, romName: String): Boolean =
        gameExclusion(context, store, romName)?.blocks(backend) == true

    /**
     * ゲームの同期先の選択を保存する。
     * blocked = null → すべての同期先から外す。空の組 → すべてと同期する（記録を消す）。
     * それ以外 → その同期先だけ外し、他とは同期する。
     */
    @Synchronized
    fun setGameDestinations(context: Context, store: RomStore, romName: String, blocked: Set<String>?) {
        val key = store.saveKey(romName)
        val prefsBase = GameConfig.gamePrefsName(store, romName)
        val cur = exclusions(context).filterNot { it.saveKey == key }
        val next = when {
            blocked != null && blocked.isEmpty() -> cur
            else -> cur + Exclusion(key, prefsBase, blocked)
        }
        writeExclusions(context, next)
    }

    @Synchronized
    fun setExcludedGame(context: Context, store: RomStore, romName: String, excluded: Boolean) {
        setGameDestinations(context, store, romName, if (excluded) null else emptySet())
    }

    /**
     * ファイルが、あるゲームのものかどうか。
     * セーブは「保存キー.sav」と「保存キー_2P.sav」の形、ステートは「保存キー.」で
     * 始まる形（.ss0・.ss0.png・.ssnames 等）、設定は設定ファイル名そのもの。
     * 接頭辞の一致だけで決めると別のゲーム（例：キーが "AB" で相手が "AB2"）を
     * 巻き込むので、区切りの文字まで見る。
     */
    fun belongsToGame(folder: String, name: String, e: Exclusion): Boolean {
        val key = e.saveKey
        return when (folder) {
            FOLDER_SAVES -> name == "$key.sav" ||
                (name.length > key.length && name.startsWith(key) && name[key.length] == '_')
            FOLDER_STATES -> name.length > key.length && name.startsWith(key) && name[key.length] == '.'
            FOLDER_SETTINGS -> e.prefsBase.isNotEmpty() && name == e.prefsBase + ".xml"
            else -> false
        }
    }

    /** その同期先との同期から外されたゲームのファイルかどうか（エンジンの絞り込み用） */
    fun isExcludedFile(context: Context, backend: String, folder: String, name: String): Boolean {
        val list = exclusions(context)
        if (list.isEmpty()) return false
        return list.any { it.blocks(backend) && belongsToGame(folder, name, it) }
    }

    // ---- 4. 「両方残す」で分かれたままの合意（項目35） ----

    /**
     * 競合の扱いが「両方残す」のとき、正本の名前では両側が違う版を持ち続ける。
     * その状態を「この組み合わせ（端末の時刻：同期先の時刻）で合意済み」として
     * 記録しておき、次回の同期では、どちらもその時刻から動いていなければ
     * 同期済みとして扱う（片方だけ動いていれば通常の片側変更、両方動いて
     * いれば改めて競合として扱う）。記録はバックエンドごとに持つ。
     */
    private fun divergedMap(context: Context, backend: String): JSONObject {
        val raw = prefs(context).getString("diverged_$backend", null) ?: return JSONObject()
        return runCatching { JSONObject(raw) }.getOrDefault(JSONObject())
    }

    /** 分かれたまま合意した組み合わせ（端末の時刻, 同期先の時刻）。記録が無ければ null */
    @Synchronized
    fun diverged(context: Context, backend: String, folder: String, name: String): Pair<Long, Long>? {
        val m = divergedMap(context, backend)
        if (!m.has(id(folder, name))) return null
        val parts = m.optString(id(folder, name)).split(":")
        if (parts.size != 2) return null
        val local = parts[0].toLongOrNull() ?: return null
        val remote = parts[1].toLongOrNull() ?: return null
        return local to remote
    }

    @Synchronized
    fun setDiverged(context: Context, backend: String, folder: String, name: String, localTime: Long, remoteTime: Long) {
        val m = divergedMap(context, backend)
        m.put(id(folder, name), "$localTime:$remoteTime")
        prefs(context).edit().putString("diverged_$backend", m.toString()).apply()
    }

    @Synchronized
    fun clearDiverged(context: Context, backend: String, folder: String, name: String) {
        val m = divergedMap(context, backend)
        if (!m.has(id(folder, name))) return
        m.remove(id(folder, name))
        prefs(context).edit().putString("diverged_$backend", m.toString()).apply()
    }

    /** 両側とも、分かれた合意の時刻から動いていないか（ゆるみ以内） */
    fun divergedUnchanged(localTime: Long, remoteTime: Long, pair: Pair<Long, Long>): Boolean =
        abs(localTime - pair.first) <= TOLERANCE_MS && abs(remoteTime - pair.second) <= TOLERANCE_MS

    // ---- 5. 競合コピーの名前（項目35「両方残す」） ----

    private const val CONFLICT_MARK = ".conflict-"

    /**
     * 競合で残す片側の版の名前：元の名前＋".conflict-"＋作った端末＋"-"＋その版の
     * 更新時刻（yyyyMMdd-HHmmss）。同じ名前が既にあれば "-2"、"-3" と続ける。
     * 端末名はファイル名に使える文字だけに整える（空なら "device"、相手側の
     * 端末名が分からないときは呼び出し側が "remote" を渡す）。
     */
    fun conflictCopyName(name: String, device: String?, modified: Long, exists: (String) -> Boolean): String {
        val cleanDevice = (device ?: "").trim()
            .replace(Regex("[^A-Za-z0-9_\\-]"), "-")
            .trim('-')
            .ifEmpty { "device" }
        val stamp = java.text.SimpleDateFormat("yyyyMMdd-HHmmss", java.util.Locale.US)
            .format(java.util.Date(modified))
        val base = name + CONFLICT_MARK + cleanDevice + "-" + stamp
        if (!exists(base)) return base
        var n = 2
        while (exists("$base-$n")) n++
        return "$base-$n"
    }

    /** 競合コピーの名前から元の名前へ戻す。競合コピーでなければそのまま */
    fun conflictBaseName(name: String): String {
        val at = name.indexOf(CONFLICT_MARK)
        return if (at > 0) name.substring(0, at) else name
    }

    // ---- 6. 容量不足で止めた記録（項目38） ----

    /** 容量不足で同期を止めた記録（必要バイト, 空きバイト, 時刻） */
    data class SpaceBlock(val needed: Long, val free: Long, val time: Long)

    @Synchronized
    fun setSpaceBlock(context: Context, backend: String, needed: Long, free: Long) {
        prefs(context).edit()
            .putString("spaceblock_$backend", "$needed:$free:${System.currentTimeMillis()}")
            .apply()
    }

    fun spaceBlock(context: Context, backend: String): SpaceBlock? {
        val raw = prefs(context).getString("spaceblock_$backend", null) ?: return null
        val parts = raw.split(":")
        if (parts.size != 3) return null
        val needed = parts[0].toLongOrNull() ?: return null
        val free = parts[1].toLongOrNull() ?: return null
        val time = parts[2].toLongOrNull() ?: return null
        return SpaceBlock(needed, free, time)
    }

    @Synchronized
    fun clearSpaceBlock(context: Context, backend: String) {
        prefs(context).edit().remove("spaceblock_$backend").apply()
    }

    // ---- 7. 行き場のないファイルの判定（項目39） ----

    /**
     * 同期先のファイルが、この端末にある どのゲームのものでもないか。
     * [localSaveKeys] は端末側の全ゲームの保存キー。競合コピー（項目35）は
     * 元の名前で判定する。判定はセーブとステートだけが対象（設定は呼び出し側で
     * 扱わない）。読み取り専用の判定で、何も変えない。
     */
    fun isOrphan(folder: String, name: String, localSaveKeys: Collection<String>): Boolean {
        if (folder != FOLDER_SAVES && folder != FOLDER_STATES) return false
        val base = conflictBaseName(name)
        return localSaveKeys.none { key ->
            belongsToGame(folder, base, Exclusion(key, "")) ||
                (base != name && belongsToGame(folder, name, Exclusion(key, "")))
        }
    }

    // ---- ゲームごとの同期の状態（項目2のゲーム別表示の根拠） ----

    enum class GameSync { SYNCED, PENDING, CONFLICT, NONE }

    /**
     * 1 本のゲームについて、そのバックエンドでの同期の状態を、合意時刻の記録と
     * 未解決の競合から判定する。根拠はこの記録だけ（実地の通信はしない）：
     *   ・そのゲームのファイルに未解決の競合がある → CONFLICT
     *   ・端末側にファイルが 1 つも無い、または記録が 1 つも無い → NONE
     *   ・全ファイルの記録が現在の更新時刻と一致（ゆるみ以内） → SYNCED
     *   ・それ以外（変わったファイル・記録の無いファイルが混ざる） → PENDING
     */
    fun gameState(context: Context, backend: String, store: RomStore, romName: String): GameSync {
        val key = store.saveKey(romName)
        // その同期先から外されたゲームは、その同期先では対象外（状態なし）
        val stored = exclusions(context).firstOrNull { it.saveKey == key }
        if (stored != null && stored.blocks(backend)) return GameSync.NONE
        val ex = Exclusion(key, GameConfig.gamePrefsName(store, romName))
        if (conflicts(context, backend).any { belongsToGame(it.folder, it.name, ex) }) return GameSync.CONFLICT
        val locals = ArrayList<Pair<String, File>>()
        for (folder in listOf(FOLDER_SAVES, FOLDER_STATES)) {
            val dir = File(context.filesDir, folder)
            for (f in dir.listFiles().orEmpty()) {
                if (f.isFile && belongsToGame(folder, f.name, ex) &&
                    !f.name.endsWith(".beforesync") && !f.name.endsWith(".mgbatmp")
                ) locals += folder to f
            }
        }
        val settingsFile = File(File(context.applicationInfo.dataDir, "shared_prefs"), ex.prefsBase + ".xml")
        if (settingsFile.isFile) locals += FOLDER_SETTINGS to settingsFile
        if (locals.isEmpty()) return GameSync.NONE
        var anyRecord = false
        var allSynced = true
        for ((folder, f) in locals) {
            val a = agreed(context, backend, folder, f.name)
            if (a == null) { allSynced = false } else {
                anyRecord = true
                if (abs(f.lastModified() - a) > TOLERANCE_MS) allSynced = false
            }
        }
        if (!anyRecord) return GameSync.NONE
        return if (allSynced) GameSync.SYNCED else GameSync.PENDING
    }

    // ---- 名前の付け替え（項目43：ROM の名前変更への追随） ----

    val ALL_BACKENDS = listOf(BACKEND_CLOUD, BACKEND_NAS, BACKEND_FOLDER)

    /**
     * ゲームの名前が変わったとき、ファイル名がどう変わるか。
     * セーブ・ステートは保存キーの接頭辞の付け替え、設定は基名そのものの付け替え。
     * そのゲームのファイルでなければ null。
     */
    fun renamedFileName(folder: String, name: String, oldEx: Exclusion, newEx: Exclusion): String? {
        if (!belongsToGame(folder, name, oldEx)) return null
        return when (folder) {
            FOLDER_SETTINGS -> newEx.prefsBase + ".xml"
            else -> newEx.saveKey + name.substring(oldEx.saveKey.length)
        }
    }

    /** 合意時刻の記録がある「フォルダ/名前」の一覧（付け替えの列挙用） */
    fun agreedNames(context: Context, backend: String): Set<String> {
        val m = agreedMap(context, backend)
        val out = LinkedHashSet<String>()
        val it = m.keys()
        while (it.hasNext()) out += it.next()
        return out
    }

    /**
     * 1 ファイル分の記録（合意時刻・未解決の競合）を旧名から新名へ付け替える。
     * 同期先の付け替えが済んだファイルについて、エンジンが呼ぶ。
     * 新名の合意時刻が既にあるときは合意時刻は上書きしない（競合として扱えるよう残す）。
     */
    @Synchronized
    fun renameFileRecord(context: Context, backend: String, folder: String, oldName: String, newName: String) {
        val m = agreedMap(context, backend)
        val ok = id(folder, oldName)
        if (m.has(ok)) {
            val nk = id(folder, newName)
            if (!m.has(nk)) m.put(nk, m.optLong(ok))
            m.remove(ok)
            prefs(context).edit().putString("agreed_$backend", m.toString()).apply()
        }
        val cur = conflicts(context, backend)
        if (cur.any { it.folder == folder && it.name == oldName }) {
            val arr = JSONArray()
            for (c in cur) {
                val out = if (c.folder == folder && c.name == oldName)
                    Conflict(c.backend, c.folder, newName, c.localTime, c.remoteTime, c.remoteId, c.remoteSize, c.device)
                else c
                arr.put(JSONObject()
                    .put("folder", out.folder)
                    .put("name", out.name)
                    .put("localTime", out.localTime)
                    .put("remoteTime", out.remoteTime)
                    .put("remoteId", out.remoteId ?: "")
                    .put("remoteSize", out.remoteSize)
                    .put("device", out.device ?: ""))
            }
            prefs(context).edit().putString("conflicts_$backend", arr.toString()).apply()
        }
    }

    /** 外す指定（バックエンド共通の記録）を旧名から新名へ付け替える。同期先の選択も引き継ぐ */
    @Synchronized
    fun renameExclusionRecord(context: Context, oldEx: Exclusion, newEx: Exclusion) {
        if (exclusions(context).none { it.saveKey == oldEx.saveKey }) return
        val next = exclusions(context).map {
            if (it.saveKey == oldEx.saveKey) newEx.copy(blocked = it.blocked) else it
        }
        writeExclusions(context, next)
    }
}
