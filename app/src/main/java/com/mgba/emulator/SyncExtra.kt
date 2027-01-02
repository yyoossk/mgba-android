package com.mgba.emulator

import android.content.ContentValues
import android.content.Context
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.InputStream
import java.net.URLDecoder
import java.net.URLEncoder

/**
 * 同期の第 4 弾（項目19〜26）で増えた、バックエンド共通の小さな部品。
 *
 * ・セーブの上書き保護（項目22）：ゲームごとに指定し、そのゲームの電池セーブ
 *   （saves 分類）については、同期先のほうが新しくても端末側を上書きしない。
 *   送信（端末→同期先）は従来どおり行う。指定の置き場所は専用の
 *   SharedPreferences（"sync_extra"）で、形は項目7の除外指定（SyncState）と
 *   同じ（保存キーと設定ファイル名の対）。判定の区切り規則も SyncState の
 *   belongsToGame をそのまま使う。
 * ・同期の間隔（項目23）：前面にいる間の追加の自動同期の間隔（分）。
 *   0＝切（既定）。バックエンド共通の 1 つの設定。
 * ・プラグイン（項目26）の同期名：置き場所が「saveedit/<保存キー>/<名前>.json」
 *   の入れ子なので、同期先では平らな 1 フォルダに
 *   「URLEncoder で符号化した保存キー + "!" + ファイル名」で置く。
 *   プラグインのファイル名には "!" は現れない（取り込み時の整形で "_" に
 *   なる）ため、最初の "!" が区切りとして一意に決まる。
 * ・画面写真（項目26）：保存先は端末の写真置き場（MediaStore の
 *   Pictures/mGBA。Android 9 以前はアプリ専用フォルダ）で、ファイルの形を
 *   していないため、[ShotStore] が列挙と読み書きを吸収する。画面写真は
 *   撮ったあと変わらない（名前は ROM 名＋日時）ので、同期の判定は
 *   「名前と大きさ」で行い、時刻比べはしない（MediaStore 側の更新時刻は
 *   受け取りで再現できないため）。同期済みの控えはバックエンドごとに
 *   名前→大きさで残す。
 */
object SyncExtra {
    private const val PREFS = "sync_extra"
    private const val KEY_PROTECTED = "protected"
    private const val KEY_INTERVAL = "intervalMinutes"
    private const val KEY_SHOTS_PREFIX = "shots_"

    const val FOLDER_CHEATS = "cheats"
    const val FOLDER_PLUGINS = "plugins"
    const val FOLDER_SHOTS = "screenshots"

    private fun prefs(context: Context) = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    /** 型の違う値が入っていても落ちない getString */
    private fun getStr(context: Context, key: String): String? =
        runCatching { prefs(context).getString(key, null) }.getOrNull()

    /** 解釈できなかった記録の原文の退避（SyncState と同じ作法） */
    private fun stashCorrupt(context: Context, key: String, raw: String) {
        runCatching {
            val p = prefs(context)
            val ck = "corrupt_$key"
            if (runCatching { p.getString(ck, null) }.getOrNull() != raw) {
                p.edit().putString(ck, raw).apply()
            }
        }
    }

    // ---- セーブの上書き保護（項目22） ----

    @Synchronized
    fun protections(context: Context): List<SyncState.Exclusion> {
        val raw = getStr(context, KEY_PROTECTED) ?: return emptyList()
        val arr = runCatching { JSONArray(raw) }.getOrElse {
            stashCorrupt(context, KEY_PROTECTED, raw); return emptyList()
        }
        val out = ArrayList<SyncState.Exclusion>()
        for (i in 0 until arr.length()) {
            val o = arr.optJSONObject(i) ?: continue
            val k = o.optString("key")
            if (k.isNotEmpty()) out += SyncState.Exclusion(k, o.optString("prefs"))
        }
        return out
    }

    fun isProtectedGame(context: Context, store: RomStore, romName: String): Boolean {
        val key = store.saveKey(romName)
        return protections(context).any { it.saveKey == key }
    }

    @Synchronized
    fun setProtectedGame(context: Context, store: RomStore, romName: String, protected: Boolean) {
        val key = store.saveKey(romName)
        val prefsBase = GameConfig.gamePrefsName(store, romName)
        val cur = protections(context).filterNot { it.saveKey == key }
        val next = if (protected) cur + SyncState.Exclusion(key, prefsBase) else cur
        val arr = JSONArray()
        for (e in next) arr.put(JSONObject().put("key", e.saveKey).put("prefs", e.prefsBase))
        prefs(context).edit().putString(KEY_PROTECTED, arr.toString()).apply()
    }

    /**
     * ファイルが上書き保護の対象か。対象はそのゲームのセーブ・ステート・
     * 設定・チート（プラグインは対象外）。ステートや設定まで守らないと、
     * 保護したゲームのデータが同期先の版で上書きされる経路が残るため、
     * ファイル単位の判定はゲームの全分類に広げる。
     */
    fun isProtectedFile(context: Context, folder: String, name: String): Boolean {
        if (folder != SyncState.FOLDER_SAVES && folder != SyncState.FOLDER_STATES &&
            folder != SyncState.FOLDER_SETTINGS && folder != FOLDER_CHEATS
        ) return false
        val list = protections(context)
        if (list.isEmpty()) return false
        return list.any { SyncState.belongsToGame(folder, name, it) }
    }

    /** ゲームの状態表示用：そのゲームのセーブが保護されているか */
    /** 名前の付け替え（項目43）：上書き保護の指定を旧名から新名へ付け替える */
    @Synchronized
    fun renameProtection(context: Context, oldEx: SyncState.Exclusion, newEx: SyncState.Exclusion) {
        if (protections(context).none { it.saveKey == oldEx.saveKey }) return
        val next = protections(context).map { if (it.saveKey == oldEx.saveKey) newEx else it }
        val arr = JSONArray()
        for (e in next) arr.put(JSONObject().put("key", e.saveKey).put("prefs", e.prefsBase))
        prefs(context).edit().putString(KEY_PROTECTED, arr.toString()).apply()
    }

    // ---- 起動前の注意（項目24） ----

    /**
     * そのゲームの同期が終わっていないか。対象は「自動同期が効いている
     * バックエンド」（設定済み・自動入・一時停止でない）だけ：手動だけの
     * 使い方や一時停止中にまで毎回知らせない。状態は SyncState.gameState
     * （合意時刻と競合の控え）から判定し、未同期（PENDING）か競合
     * （CONFLICT）があれば注意が要る。
     */
    fun launchWarningNeeded(context: Context, store: RomStore, romName: String): Boolean =
        launchWarningKind(context, store, romName) != null

    /**
     * 起動前の注意の内訳：対象バックエンドのうち競合（CONFLICT）が
     * 1つでもあれば CONFLICT、無ければ未同期（PENDING）があれば
     * PENDING、どちらも無ければ null。警告の文言を出し分けるために
     * [launchWarningNeeded] の判定を種類つきで返す受け口。
     */
    fun launchWarningKind(context: Context, store: RomStore, romName: String): SyncState.GameSync? {
        // 判定が設定 XML の実ファイルを読む前に、このプロセスの未反映の
        // 書き込みを出し切るのが本来だが、ここは起動経路で UI スレッドから
        // 呼ばれるため、commit() の同期書き出しで起動を止めないよう、
        // 出し切りは裏スレッドへ依頼だけして待たない（D3。分類は
        // SyncState の「確定（commit）の分類」参照）。判定はその時点で
        // ディスクにある設定 XML で行う：設定の書き込み自体は apply() の
        // 非同期書き出しで永続化され、sync_state の記録の確定は同期実行
        // 末尾の flushRecords（実行スレッド）が担うため、ここで待たなくても
        // 失われる記録はない。未反映だった変更は次の同期・次の起動判定で
        // 拾われる（助言判定が 1 回分の書き込みだけ古い版で下る余地は残る）
        SyncState.requestFlushSettingsWrites(context)
        val states = ArrayList<SyncState.GameSync>()
        fun collect(backend: String, configured: Boolean, autoOn: Boolean, pausedNow: Boolean) {
            if (!configured || !autoOn || pausedNow) return
            states.add(SyncState.gameState(context, backend, store, romName))
        }
        collect(SyncState.BACKEND_CLOUD, CloudSync.isSignedIn(context), CloudSync.auto(context), CloudSync.paused(context))
        collect(SyncState.BACKEND_NAS, NasSync.isConfigured(context), NasSync.auto(context), NasSync.paused(context))
        // フォルダ同期は同期先ごとに記録が分かれる（追加の同期先は
        // "folder#…"）。従来の "folder" だけでなく、有効な同期先を全て見る
        // （無効な同期先は実行側も飛ばすので、判定からも外す）
        if (FolderSync.isConfigured(context) && FolderSync.auto(context) && !FolderSync.paused(context)) {
            for (dest in FolderSync.destinations(context)) {
                if (!dest.enabled) continue
                states.add(SyncState.gameState(context, dest.backend, store, romName))
            }
        }
        if (states.any { it == SyncState.GameSync.CONFLICT }) return SyncState.GameSync.CONFLICT
        if (states.any { it == SyncState.GameSync.PENDING }) return SyncState.GameSync.PENDING
        return null
    }

    // ---- 同期の間隔（項目23） ----

    /** 前面にいる間の追加の自動同期の間隔（分）。0＝切 */
    fun intervalMinutes(context: Context): Int = prefs(context).getInt(KEY_INTERVAL, 0)

    fun setIntervalMinutes(context: Context, minutes: Int) =
        prefs(context).edit().putInt(KEY_INTERVAL, minutes).apply()

    // ---- プラグインの同期名（項目26） ----

    /** 同期先でのプラグインの名前（平らな 1 フォルダに置くための符号化） */
    fun pluginSyncName(saveKey: String, fileName: String): String =
        URLEncoder.encode(saveKey, "UTF-8") + "!" + fileName

    /** 同期名から（保存キー, ファイル名）へ戻す。形が合わなければ null */
    fun pluginParts(syncName: String): Pair<String, String>? {
        val at = syncName.indexOf('!')
        if (at <= 0 || at == syncName.length - 1) return null
        val key = runCatching { URLDecoder.decode(syncName.substring(0, at), "UTF-8") }.getOrNull() ?: return null
        val file = syncName.substring(at + 1)
        // 同期先から来た名前をそのままフォルダ名・ファイル名に使うため、
        // 経路を抜ける形（区切り文字・「.」「..」）は受け付けない
        if (key.isEmpty() || key == "." || key == ".." || '/' in key || '\\' in key) return null
        if (file.isEmpty() || file == "." || file == ".." || '/' in file || '\\' in file) return null
        return key to file
    }

    /** 表示用の名前（プレビューなどで、符号化のまま出さないため） */
    fun pluginDisplayName(syncName: String): String {
        val (key, file) = pluginParts(syncName) ?: return syncName
        return "$key/$file"
    }

    /** 端末側のプラグインの一覧（同期名 → 実ファイル） */
    fun pluginLocalFiles(context: Context): Map<String, File> {
        val root = UserData.dir(context, "saveedit")
        val out = LinkedHashMap<String, File>()
        for (gameDir in root.listFiles().orEmpty()) {
            if (!gameDir.isDirectory) continue
            for (f in gameDir.listFiles().orEmpty()) {
                if (f.isFile && f.name.endsWith(".json")) out[pluginSyncName(gameDir.name, f.name)] = f
            }
        }
        return out
    }

    /** 同期名に対応する端末側の置き先（受け取り用） */
    fun pluginLocalTarget(context: Context, syncName: String): File? {
        val (key, file) = pluginParts(syncName) ?: return null
        val root = UserData.dir(context, "saveedit")
        val target = File(File(root, key), file)
        // 異常なキーで置き場の外（親フォルダ等）を指さないようにする（F-253）。
        // pluginParts が区切り文字や "." / ".." を既に拒否しているため通常は
        // 当たらないが、組み立て側でも正規パスで囲いを確かめる
        val rootPath = runCatching { root.canonicalPath }.getOrNull() ?: return null
        val targetPath = runCatching { target.canonicalPath }.getOrNull() ?: return null
        if (!targetPath.startsWith(rootPath + File.separator)) return null
        return target
    }

    /** プラグインが、その同期先との同期から外されたゲームのものか（項目7と連動） */
    fun isExcludedPlugin(context: Context, backend: String, syncName: String): Boolean {
        val (key, _) = pluginParts(syncName) ?: return false
        return SyncState.exclusions(context).any { it.saveKey == key && it.blocks(backend) }
    }

    /** プラグイン定義の指紋（名前・対象・項目の並び・チェックサム定義を並べたもの。解釈できなければ null） */
    fun pluginFingerprint(text: String): String? {
        val p = runCatching { SaveEditCore.load(text, null) }.getOrNull() ?: return null
        val sb = StringBuilder()
        sb.append(p.name).append('|').append(p.game ?: "").append('|').append(p.saveSize ?: -1L)
        for (e in p.entries) {
            sb.append('|').append(e.label).append(':').append(e.offset).append(':').append(e.width)
        }
        for (c in p.checksums) sb.append("|cs:").append(c.toString())
        return sb.toString()
    }

    /** ファイルのプラグイン定義の指紋（読めなければ null） */
    fun pluginFingerprintOf(file: File): String? =
        runCatching { pluginFingerprint(file.readText(Charsets.UTF_8)) }.getOrNull()

    /**
     * 同期で受けるプラグインの検証（手動取り込みと同じ：SaveEditCore.load の
     * 形・上限の確認＋、端末にそのゲームのセーブがあれば対象ゲーム・大きさの
     * 照合）。通らなければ false（壊れた・対象外のプラグインで正しい版を
     * 上書きしないため）。
     */
    fun validatePluginDownload(context: Context, target: File): Boolean {
        val text = runCatching { target.readText(Charsets.UTF_8) }.getOrNull() ?: return false
        val key = target.parentFile?.name ?: return false
        val store = RomStore(context)
        val romName = store.listRoms().firstOrNull { store.saveKey(it.name) == key }?.name
        val save = romName?.let { store.saveFile(it) }?.takeIf { it.isFile }
        val plugin = runCatching { SaveEditCore.load(text, save?.length()) }.getOrNull() ?: return false
        if (romName != null && save != null) {
            if (SaveEditCore.targetError(plugin, store.gameCodeOf(romName), save.length()) != null) return false
        }
        return true
    }

    /** 同期で受けたプラグインの判定結果 */
    enum class PluginAccept { ACCEPT, REJECT, CONFLICT }

    /**
     * 受け取り済みのプラグインを採用してよいか。
     * ・検証を通らない → REJECT（採用しない）
     * ・定義が端末側と違い、競合の扱いが「新しい方を残す」でもない → CONFLICT
     *   （定義の違う版同士は、時刻で勝っても黙って置き換えない）
     * ・それ以外 → ACCEPT
     * [localFingerprint] は受け取り前の端末側の指紋（無ければ null）。
     */
    fun judgePluginDownload(context: Context, target: File, localFingerprint: String?, policyIsNewer: Boolean): PluginAccept {
        if (!validatePluginDownload(context, target)) return PluginAccept.REJECT
        if (localFingerprint != null && !policyIsNewer) {
            val newFp = pluginFingerprintOf(target)
            if (newFp != null && newFp != localFingerprint) return PluginAccept.CONFLICT
        }
        return PluginAccept.ACCEPT
    }

    /** 採用しなかった受け取りの巻き戻し（.beforesync から端末側を戻す。無ければ消す） */
    fun rollbackPluginDownload(target: File, localModified: Long) {
        val bak = File(target.parentFile, target.name + ".beforesync")
        if (bak.isFile) {
            runCatching {
                bak.copyTo(target, overwrite = true)
                target.setLastModified(localModified)
            }
        } else {
            runCatching { target.delete() }
        }
    }

    // ---- 画面写真の同期済みの控え（項目26。名前→大きさ） ----

    @Synchronized
    fun syncedShots(context: Context, backend: String): Map<String, Long> {
        val raw = getStr(context, KEY_SHOTS_PREFIX + backend) ?: return emptyMap()
        val o = runCatching { JSONObject(raw) }.getOrElse {
            stashCorrupt(context, KEY_SHOTS_PREFIX + backend, raw); return emptyMap()
        }
        val out = HashMap<String, Long>()
        val keys = o.keys()
        while (keys.hasNext()) {
            val k = keys.next()
            // 数値でない値は「記録なし」として読み込む（-1 の記録を作らない）
            val v = o.opt(k)
            if (v is Number) out[k] = v.toLong()
        }
        return out
    }

    /** そのバックエンド分の画面写真の控えを全て落とす（同期先の入れ替え・削除のとき） */
    @Synchronized
    fun clearSyncedShots(context: Context, backend: String) {
        prefs(context).edit().remove(KEY_SHOTS_PREFIX + backend).apply()
    }

    @Synchronized
    fun markShotSynced(context: Context, backend: String, name: String, size: Long) {
        val cur = syncedShots(context, backend).toMutableMap()
        cur[name] = size
        val o = JSONObject()
        for ((k, v) in cur) o.put(k, v)
        prefs(context).edit().putString(KEY_SHOTS_PREFIX + backend, o.toString()).apply()
    }

    /**
     * 同期済みの控えの名前を付け替える（名前変更への追随で、同期先の画面写真を
     * 付け替えたときに使う）。旧名の控えが無ければ何もしない。新名の控えが
     * 既にあれば、旧名の控えを落とすだけにする（大きさの記録は新しい方を残す）。
     */
    @Synchronized
    fun renameSyncedShot(context: Context, backend: String, oldName: String, newName: String) {
        val cur = syncedShots(context, backend).toMutableMap()
        val size = cur.remove(oldName) ?: return
        if (newName !in cur) cur[newName] = size
        val o = JSONObject()
        for ((k, v) in cur) o.put(k, v)
        prefs(context).edit().putString(KEY_SHOTS_PREFIX + backend, o.toString()).apply()
    }
}

/**
 * 画面写真の置き場（項目26）。MediaSaver と同じ場所：
 * Android 10 以降は MediaStore の Pictures/mGBA、以前はアプリ専用の
 * Pictures フォルダの下の mGBA。列挙・読み・書きをここへ寄せる。
 * 取れない環境（許可が無い等）では空の一覧として扱い、同期そのものは
 * 止めない。
 */
object ShotStore {

    data class Shot(val name: String, val size: Long, val uri: Uri?, val file: File?, val modified: Long = 0L)

    private fun legacyDir(context: Context): File =
        File(context.getExternalFilesDir(Environment.DIRECTORY_PICTURES), "mGBA").apply { mkdirs() }

    /** 端末側の画面写真の一覧（名前順） */
    fun localShots(context: Context): List<Shot> {
        if (Build.VERSION.SDK_INT < 29) {
            return legacyDir(context).listFiles().orEmpty()
                .filter { it.isFile && it.name.endsWith(".png", ignoreCase = true) }
                .map { Shot(it.name, it.length(), null, it, it.lastModified()) }
                .sortedBy { it.name }
        }
        val out = ArrayList<Shot>()
        runCatching {
            val proj = arrayOf(
                MediaStore.MediaColumns._ID,
                MediaStore.MediaColumns.DISPLAY_NAME,
                MediaStore.MediaColumns.SIZE,
                MediaStore.MediaColumns.DATE_MODIFIED
            )
            val sel = MediaStore.MediaColumns.RELATIVE_PATH + "=?"
            val args = arrayOf(Environment.DIRECTORY_PICTURES + "/mGBA/")
            context.contentResolver.query(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, proj, sel, args, null)?.use { c ->
                val idAt = c.getColumnIndexOrThrow(MediaStore.MediaColumns._ID)
                val nameAt = c.getColumnIndexOrThrow(MediaStore.MediaColumns.DISPLAY_NAME)
                val sizeAt = c.getColumnIndexOrThrow(MediaStore.MediaColumns.SIZE)
                val modAt = c.getColumnIndexOrThrow(MediaStore.MediaColumns.DATE_MODIFIED)
                while (c.moveToNext()) {
                    val name = c.getString(nameAt) ?: continue
                    if (!name.endsWith(".png", ignoreCase = true)) continue
                    val uri = Uri.withAppendedPath(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, c.getLong(idAt).toString())
                    out += Shot(name, c.getLong(sizeAt), uri, null, c.getLong(modAt) * 1000L)
                }
            }
        }
        return out.sortedBy { it.name }
    }

    /** 画面写真の中身を開く */
    fun openShot(context: Context, shot: Shot): InputStream? = runCatching {
        when {
            shot.file != null -> shot.file.inputStream()
            shot.uri != null -> context.contentResolver.openInputStream(shot.uri)
            else -> null
        }
    }.getOrNull()

    /** 画面写真を一時ファイルへ写す（アップロードの部品がファイルで受けるため） */
    fun materialize(context: Context, shot: Shot): File? {
        val input = openShot(context, shot) ?: return null
        val dir = File(context.cacheDir, "syncshots").apply { mkdirs() }
        val out = File(dir, shot.name)
        return runCatching {
            input.use { i -> out.outputStream().use { o -> i.copyTo(o) } }
            out
        }.getOrNull()
    }

    /**
     * 同期先から受けた画面写真を端末の写真置き場へ入れる。同名が既にあれば
     * 何もしない（画面写真は名前が同じなら同じものとして扱う）。
     * 戻り値は、入れたファイルの大きさ（既にあった場合はその大きさ。失敗は -1）
     */
    fun writeShot(context: Context, name: String, source: File): Long {
        if (Build.VERSION.SDK_INT < 29) {
            val target = File(legacyDir(context), name)
            if (target.exists()) return target.length()
            return runCatching {
                source.copyTo(target, overwrite = false)
                target.length()
            }.getOrDefault(-1L)
        }
        val existing = localShots(context).firstOrNull { it.name == name }
        if (existing != null) return existing.size
        return runCatching {
            val values = ContentValues().apply {
                put(MediaStore.MediaColumns.DISPLAY_NAME, name)
                put(MediaStore.MediaColumns.MIME_TYPE, "image/png")
                put(MediaStore.MediaColumns.RELATIVE_PATH, Environment.DIRECTORY_PICTURES + "/mGBA")
                put(MediaStore.MediaColumns.IS_PENDING, 1)
            }
            val uri = context.contentResolver.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, values)
                ?: return@runCatching -1L
            val written = try {
                val os = context.contentResolver.openOutputStream(uri)
                if (os == null) false else {
                    os.use { o -> source.inputStream().use { it.copyTo(o) } }
                    true
                }
            } catch (t: Throwable) {
                false
            }
            if (!written) {
                runCatching { context.contentResolver.delete(uri, null, null) }
                return@runCatching -1L
            }
            val done = ContentValues().apply { put(MediaStore.MediaColumns.IS_PENDING, 0) }
            context.contentResolver.update(uri, done, null, null)
            source.length()
        }.getOrDefault(-1L)
    }

    /** 画面写真を消す（管理の画面から。置き場がファイルならファイル、MediaStore ならその項目を消す） */
    fun deleteShot(context: Context, shot: Shot): Boolean = runCatching {
        when {
            shot.file != null -> shot.file.delete()
            shot.uri != null -> context.contentResolver.delete(shot.uri, null, null) > 0
            else -> false
        }
    }.getOrDefault(false)
}

/**
 * 録画の置き場。MediaSaver と同じ場所：
 * Android 10 以降は MediaStore の Movies/mGBA、以前はアプリ専用の
 * Movies フォルダの下の mGBA。ShotStore と同じ作りで、列挙と削除だけを持つ。
 */
object MovieStore {

    data class Movie(val name: String, val size: Long, val modified: Long, val uri: Uri?, val file: File?)

    private fun legacyDir(context: Context): File =
        File(context.getExternalFilesDir(Environment.DIRECTORY_MOVIES), "mGBA").apply { mkdirs() }

    /** 端末側の録画の一覧（名前順） */
    fun localMovies(context: Context): List<Movie> {
        if (Build.VERSION.SDK_INT < 29) {
            return legacyDir(context).listFiles().orEmpty()
                .filter { it.isFile && it.name.endsWith(".mp4", ignoreCase = true) }
                .map { Movie(it.name, it.length(), it.lastModified(), null, it) }
                .sortedBy { it.name }
        }
        val out = ArrayList<Movie>()
        runCatching {
            val proj = arrayOf(
                MediaStore.MediaColumns._ID,
                MediaStore.MediaColumns.DISPLAY_NAME,
                MediaStore.MediaColumns.SIZE,
                MediaStore.MediaColumns.DATE_MODIFIED
            )
            val sel = MediaStore.MediaColumns.RELATIVE_PATH + "=?"
            val args = arrayOf(Environment.DIRECTORY_MOVIES + "/mGBA/")
            context.contentResolver.query(MediaStore.Video.Media.EXTERNAL_CONTENT_URI, proj, sel, args, null)?.use { c ->
                val idAt = c.getColumnIndexOrThrow(MediaStore.MediaColumns._ID)
                val nameAt = c.getColumnIndexOrThrow(MediaStore.MediaColumns.DISPLAY_NAME)
                val sizeAt = c.getColumnIndexOrThrow(MediaStore.MediaColumns.SIZE)
                val modAt = c.getColumnIndexOrThrow(MediaStore.MediaColumns.DATE_MODIFIED)
                while (c.moveToNext()) {
                    val name = c.getString(nameAt) ?: continue
                    if (!name.endsWith(".mp4", ignoreCase = true)) continue
                    val uri = Uri.withAppendedPath(MediaStore.Video.Media.EXTERNAL_CONTENT_URI, c.getLong(idAt).toString())
                    out += Movie(name, c.getLong(sizeAt), c.getLong(modAt) * 1000L, uri, null)
                }
            }
        }
        return out.sortedBy { it.name }
    }

    /** 録画を消す（管理の画面から。ShotStore.deleteShot と同じ扱い） */
    fun deleteMovie(context: Context, movie: Movie): Boolean = runCatching {
        when {
            movie.file != null -> movie.file.delete()
            movie.uri != null -> context.contentResolver.delete(movie.uri, null, null) > 0
            else -> false
        }
    }.getOrDefault(false)
}
