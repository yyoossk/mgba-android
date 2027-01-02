package com.mgba.emulator

import android.content.Context
import android.content.SharedPreferences
import android.graphics.Bitmap
import android.net.Uri
import android.provider.OpenableColumns
import java.io.File
import java.io.InputStream
import java.nio.charset.Charset
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.zip.GZIPInputStream
import java.util.zip.ZipInputStream

/**
 * アプリ内に取り込んだ ROM・セーブ・ステート・パッチ・BIOS などの置き場所をまとめて扱う。
 * 置き場所は利用者データの場所（[UserData]。内蔵ストレージ直下の mGBA フォルダー、
 * 許可が無い間は files/）で、下の名前の下位フォルダーに分かれる。
 *   roms/            ROM 本体（取り込んだもの）
 *   saves/           電池セーブ（.sav）
 *   backups/<名前>/  電池セーブの自動バックアップ
 *   profiles/<名前>/ 電池セーブのプロファイル（使い分け。index.txt と <id>.sav）
 *   states/          ステートセーブ（.ssN）と画面写真（.ssN.png）。ss0 は終了時の自動セーブ
 *   thumbs/          一覧に出す画面写真
 *   patches/<ROM>/   ROM ごとのパッチ（番号順に当てる）
 *   cheats/          チート（mGBA 形式）
 *   bios/            BIOS
 * フォルダから読み込んだ ROM の一時コピーだけは cache/folder_roms/（起動のたびに更新）。
 */
class RomStore(private val context: Context) {

    val romDir = dir("roms")
    private val folderCache = File(context.cacheDir, "folder_roms").apply { mkdirs() }
    private val saveDir = dir("saves")
    private val backupDir = dir("backups")
    private val profileDir = dir("profiles")
    private val stateDir = dir("states")
    private val thumbDir = dir("thumbs")
    private val patchDir = dir("patches")
    private val cheatDir = dir("cheats")
    private val biosDir = dir("bios")
    private val prefs = context.getSharedPreferences("roms", Context.MODE_PRIVATE)

    private fun dir(name: String) = UserData.dir(context, name)

    /** 一覧の 1 件。フォルダから読み込んだものは uri を持つ */
    data class RomEntry(val name: String, val file: File?, val uri: Uri?) {
        val nameWithoutExtension get() = name.substringBeforeLast('.')
        val extension get() = name.substringAfterLast('.', "").lowercase()
    }

    fun listRoms(): List<RomEntry> {
        val local = (romDir.listFiles() ?: emptyArray())
            .filter { it.isFile && isRomName(it.name) }
            .map { RomEntry(it.name, it, null) }
        val names = local.map { it.name }.toHashSet()
        val folder = folderRoms().filter { it.name !in names }
        val all = local + folder
        // 比べるための値は先に 1 件ずつそろえる（Library.sortedEntries と同じ理由。
        // 比べるたびに読み直すと、件数が多いとき何万回にもなる。並びの意味は従来と全く同じ）
        val played = HashMap<String, Long>(all.size)
        val lower = HashMap<String, String>(all.size)
        for (e in all) { played[e.name] = lastPlayed(e.name); lower[e.name] = e.name.lowercase() }
        return all.sortedWith(compareByDescending<RomEntry> { played[it.name] ?: 0L }.thenBy { lower[it.name] })
    }

    /**
     * ROM のヘッダー先頭 [count] バイトを読む。
     * アプリ内に取り込んだ ROM はファイルから、フォルダの ROM（file が無いもの）は uri から読む。
     * 前はファイルしか見ていなかったため、フォルダの ROM ではヘッダーが読めず、
     * 判定が常に「読めないときの既定」に落ちていた（スーパーゲームボーイの枠の門番が効かなかった原因）
     */
    fun headerBytes(e: RomEntry, count: Int = 0x150): ByteArray? {
        val src: java.io.InputStream? = when {
            e.file != null -> runCatching { java.io.FileInputStream(e.file) }.getOrNull()
            e.uri != null -> runCatching { context.contentResolver.openInputStream(e.uri) }.getOrNull()
            else -> null
        }
        return src?.use { s ->
            runCatching {
                val b = ByteArray(count)
                var n = 0
                while (n < count) {
                    val rd = s.read(b, n, count - n)
                    if (rd <= 0) break
                    n += rd
                }
                if (n == 0) null else if (n == count) b else b.copyOf(n)
            }.getOrNull()
        }
    }

    /**
     * スーパーゲームボーイ対応のソフトか（ヘッダーの 0x146 が 0x03 で、旧ライセンシ 0x14B が 0x33。
     * コアの GBValidModels と同じ判定）。ヘッダーが読めないときは「対応」とみなす（枠を消さない）
     */
    fun sgbCapable(e: RomEntry?): Boolean {
        val h = e?.let { headerBytes(it) } ?: return true
        if (h.size < 0x150) return true
        return h[0x146] == 0x03.toByte() && h[0x14B] == 0x33.toByte()
    }

    fun lastPlayed(name: String): Long = runCatching { prefs.getLong("played:$name", 0L) }.getOrDefault(0L)

    /** ライブラリの ROM から CRC32 で探す（大きさが合うものだけ計算する。結果は覚えておく） */
    fun findRomByCrc(crc: Long, size: Long): RomEntry? {
        for (r in listRoms()) {
            val f = r.file ?: continue
            if (size > 0 && f.length() != size) continue
            val key = "crc:" + f.name + ":" + f.length() + ":" + f.lastModified()
            val c = runCatching { prefs.getLong(key, -1L) }.getOrDefault(-1L).takeIf { it >= 0 } ?: runCatching {
                val crc32 = java.util.zip.CRC32()
                f.inputStream().use { input -> val buf = ByteArray(1 shl 16); while (true) { val n = input.read(buf); if (n <= 0) break; crc32.update(buf, 0, n) } }
                crc32.value.also { prefs.edit().putLong(key, it).apply() }
            }.getOrNull() ?: continue
            if (c == crc) return r
        }
        return null
    }

    fun markPlayed(name: String) {
        // 起動回数もここで数える（呼び出し元は読み込み成功直後の1か所だけなので、起動1回＝+1 になる）
        val now = System.currentTimeMillis()
        val e = prefs.edit().putLong("played:$name", now)
            .putInt("pcount:$name", playCount(name) + 1)
        // プレイ履歴もここでだけ記録する（記録する場所はこの1か所に保つ）。
        // 履歴の分も同じ editor に入れて、書き込み（ファイル全体の書き直し）は1回にまとめる
        recordHistory(e, name, now)
        e.apply()
    }

    /** 起動した回数。最終プレイ日時と同じ置き場所・同じ鍵の付け方 */
    fun playCount(name: String): Int = runCatching { prefs.getInt("pcount:$name", 0) }.getOrDefault(0)

    /** プレイ履歴の上限（件数）。書くときに古い方から落とす */
    val HISTORY_MAX = 500

    /** 同じゲームの連続した記録をまとめる間隔（ミリ秒）。この間隔未満の再起動は最初の1件にまとめる */
    val HISTORY_MERGE_MS = 5 * 60 * 1000L

    /** プレイ履歴の1件（ゲーム名と遊んだ時刻） */
    data class HistoryEntry(val name: String, val time: Long)

    /**
     * プレイ履歴（新しい順）。「roms」の "history" キーに「時刻<TAB>名前」の行で保存する
     * （folderScan と同じ流儀。名前は最初の TAB の後ろ全部なので、名前に TAB があっても壊れない）
     */
    fun playHistory(): List<HistoryEntry> {
        val raw = runCatching { prefs.getString("history", "") }.getOrNull() ?: ""
        return raw.lines().filter { it.isNotBlank() }.mapNotNull {
            val i = it.indexOf('\t')
            if (i <= 0) return@mapNotNull null
            val t = it.substring(0, i).toLongOrNull() ?: return@mapNotNull null
            HistoryEntry(it.substring(i + 1), t)
        }
    }

    /** プレイ履歴を全部消す */
    fun clearHistory() {
        prefs.edit().remove("history").apply()
    }

    /**
     * 履歴に1件足す（markPlayed からだけ呼ぶ）。
     * 直前の記録が同じゲームで [HISTORY_MERGE_MS] 未満なら、新しい記録は足さず最初の1件にまとめる
     * （落とした直後の入れ直しなどで、同じゲームが短時間に何件も並ばないようにするため。時刻は最初のものが残る）。
     * 上限 [HISTORY_MAX] 件を超える分は古い方から落とす（書くときに切り詰めるので、無制限には増えない）
     */
    private fun recordHistory(editor: SharedPreferences.Editor, name: String, now: Long) {
        val cur = playHistory()
        if (cur.firstOrNull()?.let { it.name == name && now - it.time < HISTORY_MERGE_MS } == true) return
        val sb = StringBuilder()
        sb.append(now).append('\t').append(name.replace('\n', ' ')).append('\n')
        for (e in cur.take(HISTORY_MAX - 1)) sb.append(e.time).append('\t').append(e.name).append('\n')
        editor.putString("history", sb.toString())
    }

    /** 遊んだ時間の合計（ミリ秒）。最終プレイ日時と同じ置き場所・同じ鍵の付け方 */
    fun playTimeMs(name: String): Long = runCatching { prefs.getLong("ptime:$name", 0L) }.getOrDefault(0L)

    /** 遊んだ時間を足す（EmulatorActivity が「動いている区間」を確定させるたびに呼ぶ） */
    fun addPlayTime(name: String, deltaMs: Long) {
        if (deltaMs <= 0) return
        prefs.edit().putLong("ptime:$name", playTimeMs(name) + deltaMs).apply()
    }

    /**
     * 確定した区間を、ゲーム別の合計と日別の合計の両方に足す（EmulatorActivity の確定箇所から呼ぶ）。
     * [startWallMs]〜[endWallMs] は壁時計の区間で、長さ（endWallMs - startWallMs）が
     * 従来の deltaMs と一致するよう呼び出し側が組み立てる。
     * ゲーム別の合計（ptime:）と日別（pday:yyyy-MM-dd、全ゲーム合算）は同じ書き込みで
     * 一緒に保存する（どちらも表示専用の記録）。
     * 日をまたぐ区間は [PlayDay.split] で日の境界で割ってから各日に足す。
     * [PlayDay.KEEP_DAYS] 日より古い pday: は、境界の日が進んだときに消すので、増え続けることはない。
     */
    fun addPlayTimeInterval(name: String, startWallMs: Long, endWallMs: Long) {
        val deltaMs = endWallMs - startWallMs
        if (deltaMs <= 0) return
        val e = prefs.edit()
        // ゲーム別の合計（ptime:）も同じ editor に入れ、書き込みは1回にまとめる（値は従来と同一）
        e.putLong("ptime:$name", playTimeMs(name) + deltaMs)
        for ((day, ms) in PlayDay.split(startWallMs, endWallMs)) {
            val key = "pday:$day"
            e.putLong(key, runCatching { prefs.getLong(key, 0L) }.getOrDefault(0L) + ms)
        }
        val cutoff = PlayDay.cutoffKey(endWallMs)
        // 古い pday: の掃除は、境界の日が進んだときだけ行う（毎回の全キー走査はしない）。
        // 消えるのは 35 日より前の表示専用データで、掃除が次の区間確定まで遅れても見え方は変わらない
        if (cutoff != lastPdayPruneCutoff) {
            lastPdayPruneCutoff = cutoff
            for (key in prefs.all.keys) {
                if (key.startsWith("pday:") && key.substring(5) < cutoff) e.remove(key)
            }
        }
        e.apply()
    }

    /** 今日（端末のローカル日付）遊んだ時間の合計（ミリ秒、全ゲーム合算）。記録が無ければ 0 */
    fun todayPlayTimeMs(nowMs: Long = System.currentTimeMillis()): Long =
        runCatching { prefs.getLong("pday:" + PlayDay.keyFor(nowMs), 0L) }.getOrDefault(0L)

    /** 全ゲームのプレイ時間の合計（ミリ秒）。各ゲームの記録をそのまま足したもの */
    fun totalPlayTimeMs(): Long = listRoms().sumOf { playTimeMs(it.name) }

    /** ゲームごとのメモ（自由な文章）。最終プレイ日時と同じ置き場所・同じ鍵の付け方 */
    fun memo(name: String): String = runCatching { prefs.getString("memo:$name", "") }.getOrNull() ?: ""

    /**
     * メモを、保存ファイル（"roms"）から直接読む。棚（:cart3d プロセス）の
     * 下画面パネルが使う。メモの編集は本体プロセスの個別メニュー
     * （GameMenuActivity）で行われるため、このプロセスが保持した "roms" の
     * 写しは編集前のままになり、棚を開き直すまでパネルの表示が古いままに
     * なる。ファイルから読み直せば、その時点の最新のメモが読める
     * （FreshPrefs の説明も参照）。ファイルが読めないときだけ通常の読み取りに倒す。
     * ファイルが読めたのにキーが無いのは「メモが消された」が正しい答えなので、
     * その場合は空を返す（古い写しへ倒すと、消したメモが蘇ってしまう）
     */
    fun freshMemo(name: String): String {
        val snap = FreshPrefs.snapshot(context, "roms") ?: return memo(name)
        return snap["memo:$name"] as? String ?: ""
    }

    /** メモを保存する。空（空白だけ）なら消す */
    fun setMemo(name: String, text: String) {
        if (text.isBlank()) prefs.edit().remove("memo:$name").apply()
        else prefs.edit().putString("memo:$name", text).apply()
    }

    /** ゲームごとの 2 つ目の画面パネルの並び（PanelItems の文字列そのもの）。無ければ null＝共通の並びを使う */
    fun panelItemsRaw(name: String): String? = runCatching { prefs.getString("panelitems:$name", null) }.getOrNull()

    /** ゲームごとの並びを保存する。null なら消して、共通の並びに戻す */
    fun setPanelItems(name: String, raw: String?) {
        val e = prefs.edit()
        if (raw == null) e.remove("panelitems:$name") else e.putString("panelitems:$name", raw)
        e.apply()
    }

    /** ゲームごとのパネルの長押しの割り当て（PanelItems の文字列そのもの）。無ければ null＝共通の割り当てを使う */
    fun panelLongRaw(name: String): String? = runCatching { prefs.getString("panellong:$name", null) }.getOrNull()

    /** ゲームごとの長押しの割り当てを保存する。null なら消して、共通の割り当てに戻す */
    fun setPanelLong(name: String, raw: String?) {
        val e = prefs.edit()
        if (raw == null) e.remove("panellong:$name") else e.putString("panellong:$name", raw)
        e.apply()
    }

    /** ゲームごとの表示名（自分で付けた名前）。最終プレイ日時と同じ置き場所・同じ鍵の付け方 */
    fun title(name: String): String = runCatching { prefs.getString("title:$name", "") }.getOrNull() ?: ""

    /** 表示名を保存する。空（空白だけ）なら消して、ファイル名の表示に戻す。改行は空白にする（1行の名前として出すため） */
    fun setTitle(name: String, text: String) {
        val t = text.trim().replace('\n', ' ')
        if (t.isEmpty()) prefs.edit().remove("title:$name").apply()
        else prefs.edit().putString("title:$name", t).apply()
    }

    /** チート全体のオン・オフ（マスター）。記録が無ければオン（従来どおり）。個別のオン・オフはチートファイル側にあり、ここでは触らない */
    fun cheatsMaster(name: String): Boolean = runCatching { prefs.getBoolean("cheatmaster:$name", true) }.getOrDefault(true)

    /** チート全体のオン・オフを保存する。オンのときは鍵を消す（記録なし＝オンと一致させる） */
    fun setCheatsMaster(name: String, on: Boolean) {
        if (on) prefs.edit().remove("cheatmaster:$name").apply()
        else prefs.edit().putBoolean("cheatmaster:$name", false).apply()
    }

    /**
     * チート全体のオン・オフを、保存ファイル（"roms"）から直接読む。棚（:cart3d
     * プロセス）の下画面パネルが使う。切り替えは本体プロセスのチート画面
     * （CheatsActivity）でも行われるため、このプロセスが保持した "roms" の
     * 写しは切り替え前のままになる（freshMemo と同じ理由）。ファイルから
     * 読み直せば、その時点の最新の値が読める。ファイルが読めないときだけ
     * 通常の読み取りに倒す。ファイルが読めたのにキーが無いのは「記録なし＝
     * オン」が正しい答えなので、その場合はオンを返す（古い写しへ倒すと、
     * オンに戻したのにオフ表示のままになってしまう）
     */
    fun freshCheatsMaster(name: String): Boolean {
        val snap = FreshPrefs.snapshot(context, "roms") ?: return cheatsMaster(name)
        return snap["cheatmaster:$name"] as? Boolean ?: true
    }

    /**
     * チートのピン留め（上に固定する組の鍵の集合。鍵は CheatFile.pinKey＝コードから作る）。
     * チートファイルには書かず、ここにだけ置く（書き出し・取り込み直しに影響しない）
     */
    fun cheatPins(name: String): Set<String> = runCatching { prefs.getStringSet("cheatpins:$name", emptySet()) }.getOrNull() ?: emptySet()

    /** ピン留めを保存する。空なら鍵を消す。渡された集合は複写してから入れる（呼び出し側の変更が漏れないように） */
    fun setCheatPins(name: String, pins: Set<String>) {
        if (pins.isEmpty()) prefs.edit().remove("cheatpins:$name").apply()
        else prefs.edit().putStringSet("cheatpins:$name", HashSet(pins)).apply()
    }

    /**
     * ネイティブの loadCheats へ渡すパス。全体がオフなら ""（空パス＝チートを全部外す）、
     * ファイルが無ければ ""。チートを読み込む側は全てこれを通す
     */
    fun cheatLoadPath(name: String): String {
        if (!cheatsMaster(name)) return ""
        val f = cheatFile(name)
        return if (f.exists()) f.absolutePath else ""
    }

    // ---------- チートごとのメモ（チートファイルには書かない。コードの組を鍵にして「roms」に置く） ----------

    /**
     * チート1組のメモの鍵。ピン留めと共通の鍵（[CheatFile.pinKey]＝コードの組を並べてつないだ文字列）を
     * SHA-256 にしたもの（メモの保存が1行形式のため、改行を含む元の鍵をそのままは使えないので潰す）。
     * 名前では引かないので、名前を変えてもメモは付いてくる。
     * コードが空の組は ""（メモを持たない）。同じコードの組は同じ鍵になる（＝メモを共有する）
     */
    internal fun cheatMemoKey(codes: String): String {
        val base = CheatFile.pinKey(codes)
        if (base.isEmpty()) return ""
        val digest = java.security.MessageDigest.getInstance("SHA-256").digest(base.toByteArray(Charsets.UTF_8))
        return digest.joinToString("") { "%02x".format(it) }
    }

    /** メモを1行に収めるための逃がし（\ は \\、改行・タブ・CR は \n \t \r の2文字にする） */
    private fun escapeCheatMemo(s: String): String {
        val sb = StringBuilder()
        for (ch in s) {
            when (ch) {
                '\\' -> sb.append("\\\\")
                '\n' -> sb.append("\\n")
                '\t' -> sb.append("\\t")
                '\r' -> sb.append("\\r")
                else -> sb.append(ch)
            }
        }
        return sb.toString()
    }

    /** [escapeCheatMemo] の逆変換。知らない逃がしはそのまま残す */
    private fun unescapeCheatMemo(s: String): String {
        val sb = StringBuilder()
        var i = 0
        while (i < s.length) {
            val ch = s[i]
            if (ch == '\\' && i + 1 < s.length) {
                when (s[i + 1]) {
                    'n' -> { sb.append('\n'); i += 2 }
                    't' -> { sb.append('\t'); i += 2 }
                    'r' -> { sb.append('\r'); i += 2 }
                    '\\' -> { sb.append('\\'); i += 2 }
                    else -> { sb.append(ch); i++ }
                }
            } else {
                sb.append(ch); i++
            }
        }
        return sb.toString()
    }

    /** 保存済みのメモを（鍵→メモ）で読む。保存形式は1行に「鍵<TAB>逃がしたメモ」 */
    private fun cheatMemoMap(name: String): LinkedHashMap<String, String> {
        val out = LinkedHashMap<String, String>()
        val raw = runCatching { prefs.getString("cheatmemo:$name", null) }.getOrNull() ?: return out
        for (line in raw.lines()) {
            val t = line.indexOf('\t')
            if (t <= 0) continue
            out[line.substring(0, t)] = unescapeCheatMemo(line.substring(t + 1))
        }
        return out
    }

    private fun saveCheatMemoMap(name: String, map: Map<String, String>) {
        if (map.isEmpty()) {
            prefs.edit().remove("cheatmemo:$name").apply()
            return
        }
        val sb = StringBuilder()
        for ((k, v) in map) {
            if (sb.isNotEmpty()) sb.append('\n')
            sb.append(k).append('\t').append(escapeCheatMemo(v))
        }
        prefs.edit().putString("cheatmemo:$name", sb.toString()).apply()
    }

    /** そのチート（コードの組）のメモ。無ければ "" */
    fun cheatMemo(name: String, codes: String): String {
        val key = cheatMemoKey(codes)
        if (key.isEmpty()) return ""
        return cheatMemoMap(name)[key] ?: ""
    }

    /**
     * メモを保存する。空（空白だけ）ならその組の記録を消す。
     * コードを変えた組は新しいコードで呼ぶこと（古い鍵の分は [pruneCheatMemos] で落ちる）
     */
    fun setCheatMemo(name: String, codes: String, text: String) {
        val key = cheatMemoKey(codes)
        if (key.isEmpty()) return
        val map = cheatMemoMap(name)
        val t = text.trim()
        if (t.isEmpty()) map.remove(key) else map[key] = t
        saveCheatMemoMap(name, map)
    }

    /**
     * 一覧に残っていないコードの組のメモを落とす（コードの編集・組の削除で孤児になった分）。
     * チートの保存（CheatsActivity の saveAll）から毎回呼ぶ
     */
    /** 掃除で外れたメモの控え（組が戻れば [pruneCheatMemos] が自動で戻す） */
    private fun cheatMemoOrphanMap(name: String): LinkedHashMap<String, String> {
        val out = LinkedHashMap<String, String>()
        val raw = runCatching { prefs.getString("cheatmemo_orphan:$name", null) }.getOrNull() ?: return out
        for (line in raw.lines()) {
            val t = line.indexOf('\t')
            if (t <= 0) continue
            out[line.substring(0, t)] = unescapeCheatMemo(line.substring(t + 1))
        }
        return out
    }

    private fun saveCheatMemoOrphanMap(name: String, map: Map<String, String>) {
        if (map.isEmpty()) {
            prefs.edit().remove("cheatmemo_orphan:$name").apply()
            return
        }
        val sb = StringBuilder()
        for ((k, v) in map) {
            if (sb.isNotEmpty()) sb.append('\n')
            sb.append(k).append('\t').append(escapeCheatMemo(v))
        }
        prefs.edit().putString("cheatmemo_orphan:$name", sb.toString()).apply()
    }

    fun pruneCheatMemos(name: String, cheats: List<Cheat>) {
        if (!prefs.contains("cheatmemo:$name")) return
        val live = HashSet<String>()
        for (c in cheats) {
            val k = cheatMemoKey(c.codes)
            if (k.isNotEmpty()) live += k
        }
        // 控えの中で、鍵が今の組に合うようになったものは戻す
        val orphans = cheatMemoOrphanMap(name)
        if (orphans.isNotEmpty()) {
            val back = orphans.filterKeys { it in live }
            if (back.isNotEmpty()) {
                val cur = cheatMemoMap(name)
                var changed = false
                for ((k, v) in back) if (!cur.containsKey(k)) { cur[k] = v; changed = true }
                if (changed) saveCheatMemoMap(name, cur)
                orphans.keys.removeAll(back.keys)
                saveCheatMemoOrphanMap(name, orphans)
            }
        }
        // 外れるメモは消さず、控えへ移す（組が他端末の版で変わっても失わない）
        val map = cheatMemoMap(name)
        val dropped = map.filterKeys { it !in live }
        if (dropped.isNotEmpty()) {
            val o = cheatMemoOrphanMap(name)
            o.putAll(dropped)
            saveCheatMemoOrphanMap(name, o)
        }
        if (map.keys.retainAll(live)) saveCheatMemoMap(name, map)
    }

    // ---------- チートのプリセット（オン・オフの組み合わせ。チートファイルには書かず「roms」に置く） ----------

    /**
     * 保存済みのプリセットを（名前 → 組ごとのオン・オフ）で読む。並びは保存した順。
     * 保存形式はメモと同じ1行形式で、1行が「逃がした名前<TAB>鍵=1;鍵=0;…」。
     * 鍵はメモと同じ [cheatMemoKey]（コードの組から作るハッシュ）。コードが同じ組は同じ鍵になる（＝状態も共有する）
     */
    fun cheatPresets(name: String): List<Pair<String, Map<String, Boolean>>> {
        val out = ArrayList<Pair<String, Map<String, Boolean>>>()
        val raw = runCatching { prefs.getString("cheatpresets:$name", null) }.getOrNull() ?: return out
        for (line in raw.lines()) {
            val t = line.indexOf('\t')
            if (t < 0) continue
            val states = LinkedHashMap<String, Boolean>()
            for (part in line.substring(t + 1).split(';')) {
                val eq = part.indexOf('=')
                if (eq <= 0) continue
                states[part.substring(0, eq)] = part.substring(eq + 1) == "1"
            }
            out += unescapeCheatMemo(line.substring(0, t)) to states
        }
        return out
    }

    private fun saveCheatPresets(name: String, presets: List<Pair<String, Map<String, Boolean>>>) {
        if (presets.isEmpty()) {
            prefs.edit().remove("cheatpresets:$name").apply()
            return
        }
        val sb = StringBuilder()
        for ((presetName, states) in presets) {
            if (sb.isNotEmpty()) sb.append('\n')
            sb.append(escapeCheatMemo(presetName)).append('\t')
            sb.append(states.entries.joinToString(";") { (k, v) -> k + "=" + if (v) "1" else "0" })
        }
        prefs.edit().putString("cheatpresets:$name", sb.toString()).apply()
    }

    /** プリセットの名前の一覧（保存した順） */
    fun cheatPresetNames(name: String): List<String> = cheatPresets(name).map { it.first }

    /** そのプリセットの（組ごとのオン・オフ）。無ければ null */
    fun cheatPreset(name: String, preset: String): Map<String, Boolean>? =
        cheatPresets(name).firstOrNull { it.first == preset }?.second

    /**
     * 組み合わせをプリセットとして保存する。同名があれば中身を置き換える（並びは元の位置のまま）。
     * states は（[cheatMemoKey] の鍵 → オン・オフ）。空の組み合わせは保存しない
     */
    fun saveCheatPreset(name: String, preset: String, states: Map<String, Boolean>) {
        if (states.isEmpty()) return
        val list = cheatPresets(name).toMutableList()
        val i = list.indexOfFirst { it.first == preset }
        if (i >= 0) list[i] = preset to LinkedHashMap(states) else list += preset to LinkedHashMap(states)
        saveCheatPresets(name, list)
    }

    /** プリセットの名前を変える。新しい名前が空・同名が既にある・元のプリセットが無い場合は false（何も変えない） */
    fun renameCheatPreset(name: String, old: String, new: String): Boolean {
        val trimmed = new.trim()
        if (trimmed.isEmpty() || trimmed == old) return false
        val list = cheatPresets(name).toMutableList()
        val i = list.indexOfFirst { it.first == old }
        if (i < 0 || list.any { it.first == trimmed }) return false
        list[i] = trimmed to list[i].second
        saveCheatPresets(name, list)
        return true
    }

    /** プリセットを消す（そのプリセットだけ。他のプリセット・チート本体には触らない） */
    fun deleteCheatPreset(name: String, preset: String) {
        val list = cheatPresets(name)
        val kept = list.filterNot { it.first == preset }
        if (kept.size != list.size) saveCheatPresets(name, kept)
    }

    /**
     * 一覧に残っていないコードの組の分をプリセットから落とす（メモ・ピン留めと同じ掃除）。
     * 組が1つも残らなくなったプリセット自体も落とす。チートの保存（CheatsActivity の saveAll）から毎回呼ぶ
     */
    /** 掃除で外れたプリセットの状態の控え（組が戻れば [pruneCheatPresets] が自動で戻す） */
    private fun cheatPresetOrphans(name: String): List<Pair<String, Map<String, Boolean>>> {
        val out = ArrayList<Pair<String, Map<String, Boolean>>>()
        val raw = runCatching { prefs.getString("cheatpresets_orphan:$name", null) }.getOrNull() ?: return out
        for (line in raw.lines()) {
            val t = line.indexOf('\t')
            if (t < 0) continue
            val states = LinkedHashMap<String, Boolean>()
            for (part in line.substring(t + 1).split(';')) {
                val eq = part.indexOf('=')
                if (eq <= 0) continue
                states[part.substring(0, eq)] = part.substring(eq + 1) == "1"
            }
            out += unescapeCheatMemo(line.substring(0, t)) to states
        }
        return out
    }

    private fun saveCheatPresetOrphans(name: String, presets: List<Pair<String, Map<String, Boolean>>>) {
        if (presets.isEmpty()) {
            prefs.edit().remove("cheatpresets_orphan:$name").apply()
            return
        }
        val sb = StringBuilder()
        for ((presetName, states) in presets) {
            if (sb.isNotEmpty()) sb.append('\n')
            sb.append(escapeCheatMemo(presetName)).append('\t')
            sb.append(states.entries.joinToString(";") { (k, v) -> k + "=" + if (v) "1" else "0" })
        }
        prefs.edit().putString("cheatpresets_orphan:$name", sb.toString()).apply()
    }

    fun pruneCheatPresets(name: String, cheats: List<Cheat>) {
        if (!prefs.contains("cheatpresets:$name")) return
        val live = HashSet<String>()
        for (c in cheats) {
            val k = cheatMemoKey(c.codes)
            if (k.isNotEmpty()) live += k
        }
        // 控えの中で、鍵が今の組に合うようになった状態は戻す
        val orphans = cheatPresetOrphans(name)
        if (orphans.isNotEmpty()) {
            val cur = cheatPresets(name).map { it.first to LinkedHashMap(it.second) }
            val curMap = LinkedHashMap<String, LinkedHashMap<String, Boolean>>()
            for ((n, s) in cur) curMap[n] = s
            var restored = false
            val remainOrphans = ArrayList<Pair<String, Map<String, Boolean>>>()
            for ((presetName, states) in orphans) {
                val back = states.filterKeys { it in live }
                val remain = states.filterKeys { it !in live }
                if (back.isNotEmpty()) {
                    val target = curMap.getOrPut(presetName) { LinkedHashMap() }
                    for ((k, v) in back) if (!target.containsKey(k)) { target[k] = v; restored = true }
                }
                if (remain.isNotEmpty()) remainOrphans += presetName to remain
            }
            if (restored) {
                saveCheatPresets(name, curMap.map { it.key to it.value })
            }
            saveCheatPresetOrphans(name, remainOrphans)
        }
        // 外れる状態は消さず、控えへ移す（組が他端末の版で変わっても失わない）
        var changed = false
        val kept = ArrayList<Pair<String, Map<String, Boolean>>>()
        val newOrphans = ArrayList<Pair<String, Map<String, Boolean>>>()
        for ((presetName, states) in cheatPresets(name)) {
            val aliveStates = states.filterKeys { it in live }
            val deadStates = states.filterKeys { it !in live }
            if (deadStates.isNotEmpty()) {
                changed = true
                newOrphans += presetName to deadStates
            }
            if (aliveStates.isEmpty()) {
                changed = true
                continue
            }
            kept += presetName to aliveStates
        }
        if (newOrphans.isNotEmpty()) {
            val merged = LinkedHashMap<String, LinkedHashMap<String, Boolean>>()
            for ((n, s) in cheatPresetOrphans(name)) merged[n] = LinkedHashMap(s)
            for ((n, s) in newOrphans) merged.getOrPut(n) { LinkedHashMap() }.putAll(s)
            saveCheatPresetOrphans(name, merged.map { it.key to it.value })
        }
        if (changed) saveCheatPresets(name, kept)
    }

    /**
     * 画面に出すゲームの名前。表示名が付いていればそれ、無ければファイル名そのまま。
     * セーブ・設定・ラベルなどのデータの鍵はファイル名のままなので、これは表示専用の入口
     * （ゲームを指す表示は全てここを通す。ファイルを指す表示・鍵には使わない）
     */
    fun displayTitle(name: String): String = title(name).ifEmpty { name }

    /** 画面に出すゲームの名前（拡張子なし版。一覧などがファイル名の拡張子を落として出すのと同じ形） */
    fun displayTitleNoExt(name: String): String = title(name).ifEmpty { name.substringBeforeLast('.') }

    fun deleteRom(entry: RomEntry) {
        entry.file?.delete()
        // チートファイル本体も消す（下の記録だけ消しても、同じ名前の ROM を入れ直すと前のチートが復活してしまう）
        cheatFile(entry.name).delete()
        if (entry.uri != null) {
            // フォルダのものは元のファイルを消さず、一覧から隠す
            prefs.edit().putBoolean("hidden:" + entry.name, true).apply()
        }
        prefs.edit().remove("played:" + entry.name).remove("ptime:" + entry.name).remove("pcount:" + entry.name).remove("memo:" + entry.name).remove("title:" + entry.name).remove("cheatmaster:" + entry.name).remove("cheatpins:" + entry.name).remove("cheatmemo:" + entry.name).remove("cheatpresets:" + entry.name).remove("panelitems:" + entry.name).remove("panellong:" + entry.name).apply()
    }

    /**
     * ファイル名の変更（[RomRename]）に合わせて、この保存（「roms」）の中のゲーム名で引く記録を
     * 旧名から新名へ付け替える。対象は [deleteRom] が消すのと同じゲームごとの記録と、
     * 履歴（行の中の名前）と、パッチの表示名（patchName: は置き場の緩いパッチの基名＝ROM 名で引く）。
     * 値の型はそのまま写す。付け替え先に既に記録がある場合は、そちらを残して旧名の分は消す
     * （付け替えはファイル側の確認を通ってから呼ばれるので、通常は起きない）
     */
    fun renameGameRecords(oldName: String, newName: String) {
        if (oldName == newName) return
        val e = prefs.edit()
        val prefixes = listOf(
            "played:", "ptime:", "pcount:", "memo:", "title:", "cheatmaster:", "cheatpins:",
            "cheatmemo:", "cheatpresets:", "panelitems:", "panellong:", "hidden:", "patchName:",
        )
        for (prefix in prefixes) {
            val k = prefix + oldName
            if (!prefs.contains(k)) continue
            val nk = prefix + newName
            if (!prefs.contains(nk)) {
                when (val v = prefs.all[k]) {
                    is Long -> e.putLong(nk, v)
                    is Int -> e.putInt(nk, v)
                    is Boolean -> e.putBoolean(nk, v)
                    is Float -> e.putFloat(nk, v)
                    is String -> e.putString(nk, v)
                    is Set<*> -> e.putStringSet(nk, v.filterIsInstance<String>().toHashSet())
                }
            }
            e.remove(k)
        }
        // CRC の控え（crc:<ファイル名>:<大きさ>:<更新日時>）。ファイル名の部分だけ付け替える
        for (k in prefs.all.keys.filter { it.startsWith("crc:$oldName:") }) {
            val nk = "crc:$newName:" + k.removePrefix("crc:$oldName:")
            if (!prefs.contains(nk)) {
                (prefs.all[k] as? Long)?.let { e.putLong(nk, it) }
            }
            e.remove(k)
        }
        // 履歴は「時刻<TAB>名前」の行の集まりなので、名前の部分だけ付け替えて書き直す
        val hist = playHistory()
        if (hist.any { it.name == oldName }) {
            val sb = StringBuilder()
            for (h in hist) sb.append(h.time).append('\t').append(if (h.name == oldName) newName else h.name).append('\n')
            e.putString("history", sb.toString())
        }
        e.apply()
    }

    /**
     * 名前変更の検証用に、patchName: の記録だけを先に付け替える。緩いパッチの表示名は
     * 保存キーの材料になるため、パッチのファイルを付け替えた後の保存キーの検証が
     * 通るには、この記録が先に新しい名前へ付いている必要がある。付け替えたら true。
     * 残りの記録は [renameGameRecords] が付け替える（この記録は付け替え済みなので対象にならない）
     */
    fun renamePatchNameRecord(oldName: String, newName: String): Boolean {
        val k = "patchName:" + oldName
        if (oldName == newName || !prefs.contains(k)) return false
        val nk = "patchName:" + newName
        val e = prefs.edit()
        if (!prefs.contains(nk)) {
            when (val v = prefs.all[k]) {
                is Long -> e.putLong(nk, v)
                is Int -> e.putInt(nk, v)
                is Boolean -> e.putBoolean(nk, v)
                is Float -> e.putFloat(nk, v)
                is String -> e.putString(nk, v)
                is Set<*> -> e.putStringSet(nk, v.filterIsInstance<String>().toHashSet())
            }
        }
        e.remove(k)
        e.apply()
        return true
    }

    /** 調べ直しの控え（folderPatches）の一覧（パッチのファイル名と URI） */
    fun folderPatchRecords(): List<Pair<String, Uri>> {
        val raw = runCatching { prefs.getString("folderPatches", "") }.getOrNull() ?: ""
        return raw.lines().filter { it.isNotBlank() }.mapNotNull {
            val i = it.indexOf('\t')
            if (i <= 0) null else it.substring(0, i) to Uri.parse(it.substring(i + 1))
        }
    }

    /** パッチの記録が指す文書が実在するか（file:// は実ファイル、SAF は文書として引けるか） */
    fun patchRecordTargetExists(uri: Uri): Boolean =
        if (Folders.isFile(uri)) uri.path?.let { File(it).exists() } == true
        else runCatching {
            androidx.documentfile.provider.DocumentFile.fromSingleUri(context, uri)?.exists() == true
        }.getOrDefault(false)

    /**
     * パッチ関係の記録のうち、実在しないものを指している行を落とす（名前変更の前に呼ぶ）。
     * folderPatches は調べ直しの控えで、フォルダ側で消えたパッチの行が残っていると、
     * 名前変更の実行段がその文書の付け替えで必ず失敗していた（事前確認は実フォルダの
     * 一覧で見るため、その行は素通りする）。patchName: は、置き場の緩いパッチの
     * 実ファイルが無いものを落とす（実ファイルが無い記録は、保存キーの計算でも
     * 引かれない）。落とした行の説明（診断ログ用）を返す
     */
    fun pruneStalePatchRecords(): List<String> {
        val dropped = ArrayList<String>()
        val e = prefs.edit()
        val raw = runCatching { prefs.getString("folderPatches", "") }.getOrNull() ?: ""
        if (raw.isNotBlank()) {
            val kept = ArrayList<String>()
            var changed = false
            for (line in raw.lines()) {
                if (line.isBlank()) continue
                val i = line.indexOf('\t')
                if (i > 0 && patchRecordTargetExists(Uri.parse(line.substring(i + 1)))) {
                    kept += line
                } else {
                    dropped += "folderPatches: " + line.substringBefore('\t')
                    changed = true
                }
            }
            if (changed) e.putString("folderPatches", kept.joinToString("\n"))
        }
        for (k in prefs.all.keys.filter { it.startsWith("patchName:") }) {
            val romName = k.removePrefix("patchName:")
            if (PATCH_EXTS.none { File(patchDir, "$romName.$it").isFile }) {
                e.remove(k)
                dropped += "patchName: $romName"
            }
        }
        e.apply()
        // 調べ直しが歩いている間に割り込んだら、落とした行を含む古い結果で
        // 控えが上書きされないように知らせる（renameFolderRecords と同じ）
        if (dropped.any { it.startsWith("folderPatches:") }) noteFolderRecordsChanged()
        return dropped
    }

    /**
     * folderPatches の行を 1 行だけ落とす（名前変更の実行段で、記録はあるのに文書が
     * 実在しないことに当たったとき。付け替えはせず、その行だけを捨てて続ける）
     */
    fun dropFolderPatchRecord(name: String, uri: Uri) {
        val raw = runCatching { prefs.getString("folderPatches", "") }.getOrNull() ?: ""
        if (raw.isBlank()) return
        val before = raw.lines().count { it.isNotBlank() }
        val kept = raw.lines().filter { line ->
            if (line.isBlank()) return@filter false
            val i = line.indexOf('\t')
            !(i > 0 && line.substring(0, i) == name && line.substring(i + 1) == uri.toString())
        }
        if (kept.size != before) {
            prefs.edit().putString("folderPatches", kept.joinToString("\n")).apply()
            noteFolderRecordsChanged()
        }
    }

    /**
     * 控えの行の URI が入っているフォルダを表す鍵（実体の振り分け用）。
     * SAF の文書 URI は文書 ID の親部分（[uriFolder]）で、file:// などはパスの親で比べる。
     * どちらの形でもフォルダが分からなければ null（その行はフォルダでは振り分けられない）
     */
    private fun recordParentKey(uriText: String): String? {
        uriFolder(uriText)?.let { return "doc:$it" }
        // パスの親をフォルダと見てよいのは file:// だけ（content:// のパスは
        // 「/document/<ID>」の形で、親の部分は全行共通になり振り分けにならない）
        val uri = runCatching { Uri.parse(uriText) }.getOrNull() ?: return null
        if (uri.scheme != "file") return null
        val path = uri.path ?: return null
        val parent = path.substringBeforeLast('/', "")
        return if (parent.isEmpty()) null else "path:$parent"
    }

    /**
     * ファイル名の変更（[RomRename]）に合わせて、フォルダ側の控えを付け替える。
     * folderScan はそのゲームの行を新名と新しい URI へ書き換える。
     * folderPatches と folderSaves は、[fileRenames]（旧ファイル名 → 新ファイル名と新しい URI）に
     * ある行だけ、名前と URI を付け替える（folderSaves の真ん中の時刻はそのまま）。
     *
     * 書き換えは名前だけでは行わない。別サブフォルダに同名の別実体があると、名前だけの
     * 照合ではその行まで付け替えた側の URI へ置き換わり、別実体が一覧から消えてしまうため、
     * 対象実体の行だけを次の順で特定する：
     *   1. [oldRomUri] が渡されていれば、名前＋旧 URI の完全一致（folderPatches／folderSaves は
     *      対象外。こちらは 2 のフォルダ照合で振り分ける）
     *   2. 付け替え後の URI と同じフォルダに入っている行（付け替えは同じフォルダの中で
     *      名前だけが変わるので、対象実体は必ず新しい URI と同じフォルダにあり、同名の
     *      別実体は別のフォルダにある）
     *   3. その名前の行が 1 行しか無い場合だけ、その行（同名別実体が無い通常の経路で、
     *      従来の挙動と一致する）
     * どれでも特定できない行は書き換えずに残す（別実体を巻き込むより、付け替え側の
     * 古い行が次の調べ直しで作り直される方が安全なため）。
     * [oldRomUri] は省略可能で、既存の呼び出し（RomRename）は従来どおり呼べる。
     * RomRename 側で entry.uri を渡すようになれば 1 の照合が効く（範囲外のため未実施）。
     */
    fun renameFolderRecords(oldName: String, newName: String, newRomUri: Uri, fileRenames: Map<String, Pair<String, Uri>>, oldRomUri: Uri? = null) {
        val e = prefs.edit()
        val newParent = recordParentKey(newRomUri.toString())
        val scan = runCatching { prefs.getString("folderScan", "") }.getOrNull() ?: ""
        if (scan.isNotBlank()) {
            val rows = scan.lines().filter { it.isNotBlank() }
            val nameCount = rows.count { line ->
                val i = line.indexOf('\t')
                i > 0 && line.substring(0, i) == oldName
            }
            val lines = rows.map { line ->
                val i = line.indexOf('\t')
                if (i <= 0 || line.substring(0, i) != oldName) return@map line
                val lineUri = line.substring(i + 1)
                val hit = when {
                    oldRomUri != null && lineUri == oldRomUri.toString() -> true
                    newParent != null && recordParentKey(lineUri) == newParent -> true
                    oldRomUri == null && newParent == null && nameCount == 1 -> true
                    else -> false
                }
                if (hit) newName + "\t" + newRomUri else line
            }
            e.putString("folderScan", lines.joinToString("\n"))
        }
        for (key in listOf("folderPatches", "folderSaves")) {
            val raw = runCatching { prefs.getString(key, "") }.getOrNull() ?: ""
            if (raw.isBlank()) continue
            val rows = raw.lines().filter { it.isNotBlank() }
            val lines = rows.map { line ->
                val parts = line.split('\t')
                val r = fileRenames[parts[0]] ?: return@map line
                // 行自身の URI（末尾の欄）と付け替え後の URI のフォルダが一致する行だけを
                // 付け替える。同名のパッチ／セーブが別サブフォルダにある行は対象外。
                // フォルダがどちらかで分からないときは、その名前の行が 1 行だけの
                // ときに限って付け替える（同名別実体が無い場合の従来の挙動）
                val lineParent = recordParentKey(parts.last())
                val newFileParent = recordParentKey(r.second.toString())
                val hit = when {
                    lineParent != null && newFileParent != null -> lineParent == newFileParent
                    else -> rows.count { it.substringBefore('\t') == parts[0] } == 1
                }
                if (!hit) return@map line
                if (parts.size >= 3) r.first + "\t" + parts[1] + "\t" + r.second else r.first + "\t" + r.second
            }
            e.putString(key, lines.joinToString("\n"))
        }
        e.apply()
        // 調べ直し（scanRomFolder）が歩いている間にこの付け替えが割り込むと、
        // 歩いた結果（変更前の名前）で控えが上書きされてしまう。割り込みを
        // 調べ直し側へ知らせ、古い結果を捨てて歩き直させる
        noteFolderRecordsChanged()
    }

    // ---------- フォルダから読み込む（コピーしない） ----------

    fun romFolder(): Uri? = runCatching { prefs.getString("romFolder", null) }.getOrNull()?.let(Uri::parse)

    fun setRomFolder(uri: Uri?) {
        // 書き込みも残す：フォルダのゲームのセーブは、その場所のセーブファイルへ書き戻すため
        if (uri != null) Folders.keep(context, uri, write = true)
        prefs.edit().putString("romFolder", uri?.toString()).apply()
        if (uri == null) prefs.edit().remove("folderScan").apply()
    }

    /** 前回調べた結果（起動を速くするため保存しておく） */
    private fun folderRoms(): List<RomEntry> {
        val raw = runCatching { prefs.getString("folderScan", "") }.getOrNull() ?: ""
        return raw.lines().filter { it.isNotBlank() }.mapNotNull {
            val i = it.indexOf('\t')
            if (i <= 0) null else RomEntry(it.substring(0, i), null, Uri.parse(it.substring(i + 1)))
        }.filter { !runCatching { prefs.getBoolean("hidden:" + it.name, false) }.getOrDefault(false) }
    }

    /**
     * フォルダ側の項目を一覧から外す（見つからないゲームの整理から使う）。
     * 外すのは「前回調べた結果」の中の該当行だけで、元のファイル・セーブ・記録には触らない。
     * フォルダを調べ直せば、実在するファイルはまた出てくる（scanRomFolder が全体を書き直すため）
     */
    fun removeFolderEntry(name: String) {
        val raw = runCatching { prefs.getString("folderScan", "") }.getOrNull() ?: ""
        val kept = raw.lines().filter { it.isNotBlank() }.filter { line ->
            val i = line.indexOf('\t')
            if (i <= 0) true else line.substring(0, i) != name
        }
        prefs.edit().putString("folderScan", kept.joinToString("\n")).apply()
        // 調べ直し以外の経路での書き換えなので、歩行中の調べ直しへ知らせる
        // （知らせないと、歩き終えた調べ直しが外した行を書き戻してしまう）
        noteFolderRecordsChanged()
    }

    /** フォルダの中（4 階層まで）の ROM を調べ直す。時間がかかるので裏で呼ぶ */
    fun scanRomFolder(): Int {
        val tree = romFolder() ?: return 0
        // 調べ直したら写しの使い回し記録は捨てる（次回は全量で確かめ直す）。
        // ついでに、既に選んであるフォルダの書き込み許可の残し直しも試す（セーブの書き戻し用）
        verifiedMemo.clear()
        Folders.keep(context, tree, write = true)
        // 歩いている間にファイル名の変更（renameFolderRecords）が割り込むと、
        // 歩いた結果は変更前の名前と場所のままなので、それで控えを書き直すと
        // 変更が一覧へ反映されず（古い名前へ戻る）、実物と食い違ったままになる
        // （その状態で名前を付け替え直そうとすると、実物の新しい名前が
        // 「既にある」になって直せない）。割り込みがあったら結果を捨てて
        // 歩き直す。変更は滅多に無いので、通常は 1 回で済む。歩き直しは
        // 最大 3 回まで（それでも割り込みが続くときは、次回の調べ直しに任せる）
        var tries = 0
        while (true) {
            val v0 = folderRecordsVersion
            val found = ArrayList<Pair<String, Uri>>()
            val patches = ArrayList<Pair<String, Uri>>()
            val saves = ArrayList<OtherSaves.Found>() // ほかのエミュレーターが ROM の隣に作ったセーブ
            Folders.walk(context, tree, 4) { e ->
                when {
                    isRomName(e.name) -> found += e.name to e.uri
                    e.name.substringAfterLast('.', "").lowercase() in PATCH_EXTS -> patches += e.name to e.uri
                    OtherSaves.isSaveName(e.name) && e.size > 0 -> saves += OtherSaves.Found(e.name, e.modified, e.uri)
                }
            }
            if (folderRecordsVersion != v0 && tries < 3) {
                tries++
                continue
            }
            prefs.edit()
                .putString("folderScan", found.joinToString("\n") { it.first + "\t" + it.second })
                .putString("folderPatches", patches.joinToString("\n") { it.first + "\t" + it.second })
                .putString("folderSaves", OtherSaves.encode(saves))
                .apply()
            return found.size
        }
    }

    /**
     * フォルダの ROM をコピーせずに開く（/proc/self/fd/N の形で mGBA に渡す）。
     * 開けなければ null（そのときは prepareForLaunch でコピーする）
     */
    fun openDirect(entry: RomEntry): File? {
        val uri = entry.uri ?: return null
        return runCatching {
            val pfd = context.contentResolver.openFileDescriptor(uri, "r") ?: return null
            if (pfd.statSize <= 0) {
                pfd.close()
                return null
            }
            DirectRom.hold(pfd)
            File("/proc/self/fd/" + pfd.fd)
        }.getOrNull()
    }

    /** 起動用のファイルを用意する（フォルダのものは一時コピーを作る。中身が同じなら作り直さない） */
    fun prepareForLaunch(entry: RomEntry): File? = prepareFolderRom(entry, strict = false)

    /**
     * 起動専用の用意。こちらは毎回、中身全体の印で写しの新しさを確かめる
     * （表示や調べ物用の [prepareForLaunch] にある「この起動中は確かめ済み」の使い回しをしない）。
     * ゲームとして起動するバイト列は、常にその場所の現在のファイルと同一であることを保証する
     */
    fun prepareForLaunchVerified(entry: RomEntry): File? = prepareFolderRom(entry, strict = true)

    private fun prepareFolderRom(entry: RomEntry, strict: Boolean): File? {
        entry.file?.let { return it }
        val uri = entry.uri ?: return null
        val out = File(folderCache, entry.name)
        val size = Folders.fileSize(context, uri)
        // 大きさが同じでも中身が差し替わっていることがあるため、使い回す前に中身の印で確かめる
        if (out.exists() && size > 0 && out.length() == size && cacheCopyFresh(uri, out, size, strict)) return out
        // 写しは本体へ直接書かず、一時側へ書いてから差し替える。途中で失敗しても
        // 前回の正常な写しが切り捨てで失われないようにするため
        val tmp = File(folderCache, entry.name + ".mgbatmp")
        val result = runCatching {
            val copied = context.contentResolver.openInputStream(uri)?.use { input -> tmp.outputStream().use { input.copyTo(it) } }
            if (copied == null) {
                tmp.delete()
                return@runCatching null
            }
            // 大きさの照合：問い合わせで分からなければ、開いた記述子側の大きさでも確かめる
            val knownSize = if (size > 0) size else sourceStatSize(uri)
            val complete = if (knownSize > 0) {
                tmp.length() == knownSize
            } else {
                // どちらでも大きさが確認できないときは、写しの中身の印が元の先頭から
                // 写しの長さまでの印と一致し、元の写しの位置に続きが無いこと（＝最後まで
                // 写せていること）を確認できたときだけ完全とする
                val fpTmp = RomFingerprint.ofFile(tmp)
                fpTmp != null && sourceFingerprint(uri, tmp.length()) == fpTmp && sourceBeyond(uri, tmp.length()) == false
            }
            if (!complete) {
                // 写しが途中で終わっていたら（例外なしに短く終わる提供者もある）、
                // 書きかけは渡さず、前回の写しが残っていればそちらを使う
                tmp.delete()
                if (out.exists()) out else null
            } else {
                if (!tmp.renameTo(out)) { tmp.copyTo(out, overwrite = true); tmp.delete() }
                val fp = RomFingerprint.ofFile(out)
                writeFingerprint(out, fp, sourceModified(uri).takeIf { it > 0 })
                if (fp != null && size > 0) {
                    verifiedMemo[uri.toString()] = VerifiedMemo(size, sourceModified(uri), fp)
                }
                out
            }
        }
        if (result.isFailure) tmp.delete()
        return result.getOrNull()
    }

    /** 開いた記述子側で分かる元の大きさ。分からなければ -1（[Folders.fileSize] の問い合わせが
     *  大きさを返さない提供者でも、こちらで取れることがあるための予備） */
    private fun sourceStatSize(uri: Uri): Long {
        if (Folders.isFile(uri)) return uri.path?.let { File(it).length() } ?: -1L
        return runCatching {
            context.contentResolver.openFileDescriptor(uri, "r")?.use { it.statSize } ?: -1L
        }.getOrDefault(-1L)
    }

    /** 元ファイルに位置 [pos] 以降の続きがあるか。確かめられなければ null */
    private fun sourceBeyond(uri: Uri, pos: Long): Boolean? {
        if (Folders.isFile(uri)) {
            val path = uri.path ?: return null
            val f = File(path)
            return if (f.exists()) f.length() > pos else null
        }
        return runCatching {
            context.contentResolver.openFileDescriptor(uri, "r")?.use { pfd ->
                java.io.FileInputStream(pfd.fileDescriptor).use { ins ->
                    val n = ins.channel.read(java.nio.ByteBuffer.allocate(1), pos)
                    if (n > 0) true else if (n < 0) false else null
                }
            }
        }.getOrNull()
    }

    /** [prepareForLaunch]（表示・調べ物用）の使い回し記録：この起動中に全量で確かめた写し。
     *  起動専用の [prepareForLaunchVerified] はこれを見ない（毎回全量で確かめる）。
     *  フォルダを調べ直したら記録は捨てる（scanRomFolder） */
    private data class VerifiedMemo(val size: Long, val modified: Long, val fp: String)
    private val verifiedMemo = java.util.concurrent.ConcurrentHashMap<String, VerifiedMemo>()

    /** 一時コピーの横に置く「中身の印」のファイル（1行目：中身の印、2行目：元ファイルの更新時刻） */
    private fun fingerprintFile(out: File) = File(out.parentFile, out.name + ".fp")

    private fun readFingerprint(out: File): Pair<String?, Long?> {
        val lines = runCatching { fingerprintFile(out).readLines() }.getOrNull() ?: return null to null
        return (lines.getOrNull(0)?.takeIf { it.isNotBlank() }) to lines.getOrNull(1)?.toLongOrNull()
    }

    private fun writeFingerprint(out: File, fp: String?, modified: Long?) {
        runCatching {
            fingerprintFile(out).writeText((fp ?: "") + "\n" + (modified?.toString() ?: "") + "\n")
        }
    }

    /** 元ファイル（SAF）の更新時刻。分からなければ -1 */
    private fun sourceModified(uri: Uri): Long {
        if (Folders.isFile(uri)) return uri.path?.let { File(it).lastModified() } ?: -1L
        return runCatching {
            androidx.documentfile.provider.DocumentFile.fromSingleUri(context, uri)?.lastModified() ?: -1L
        }.getOrDefault(-1L)
    }

    /** 元ファイルの中身の印。SAF のファイルを位置読みできなければ null */
    private fun sourceFingerprint(uri: Uri, size: Long): String? {
        if (Folders.isFile(uri)) {
            val path = uri.path ?: return null
            return RomFingerprint.ofFile(File(path))
        }
        return runCatching {
            context.contentResolver.openFileDescriptor(uri, "r")?.use { pfd ->
                java.io.FileInputStream(pfd.fileDescriptor).use { ins ->
                    RomFingerprint.ofChannel(ins.channel, size)
                }
            }
        }.getOrNull()
    }

    /**
     * 一時コピー（[out]、大きさは元ファイルと一致済み）が、今の元ファイルの中身と一致しているか。
     * 中身全体の印（RomFingerprint）で比べるので、大きさが同じままの書き換えや、
     * 更新時刻が元のまま保存される差し替えでも見分けられる。
     * [strict]（起動専用）は毎回全量で確かめる。そうでない呼び出しは、この起動中に
     * 全量で確かめた記録（大きさ・更新時刻・横の印ファイルが全て一致するときだけ）を使い回せる。
     * 印が取れない提供者では更新時刻で比べ、どちらも分からなければ従来どおり大きさだけでよいことにする
     */
    private fun cacheCopyFresh(uri: Uri, out: File, size: Long, strict: Boolean): Boolean {
        val (storedFp, storedModified) = readFingerprint(out)
        if (!strict && storedFp != null) {
            val memo = verifiedMemo[uri.toString()]
            if (memo != null && memo.size == size && memo.fp == storedFp && memo.modified == sourceModified(uri)) return true
        }
        val srcFp = sourceFingerprint(uri, size)
        if (srcFp != null) {
            if (strict) {
                // 起動用：横の印ではなく、写し自体の中身と元のファイルの中身を直接照合する。
                // 印ファイルの無い写し（欠陥版が残した写しを含む）も、中身が本当に同じときだけ使い回す
                val cacheFp = RomFingerprint.ofFile(out)
                if (cacheFp != null && cacheFp == srcFp) {
                    if (storedFp != srcFp) writeFingerprint(out, srcFp, sourceModified(uri).takeIf { it > 0 })
                    verifiedMemo[uri.toString()] = VerifiedMemo(size, sourceModified(uri), srcFp)
                    return true
                }
                return false
            }
            if (storedFp != null) {
                if (storedFp == srcFp) {
                    verifiedMemo[uri.toString()] = VerifiedMemo(size, sourceModified(uri), srcFp)
                    return true
                }
                return false
            }
            // 印ファイルが無い（旧版の写し）：写し自体の印と比べ、合えば印を残して使い回す
            val cacheFp = RomFingerprint.ofFile(out)
            if (cacheFp != null && cacheFp == srcFp) {
                writeFingerprint(out, srcFp, sourceModified(uri).takeIf { it > 0 })
                verifiedMemo[uri.toString()] = VerifiedMemo(size, sourceModified(uri), srcFp)
                return true
            }
            return false
        }
        // 元の中身を読めない提供者：この版で作って更新時刻を記録した写しだけを、時刻の一致で使い回す。
        // 記録の無い写し（欠陥版が残した写しを含む）は信用せず、必ず作り直す
        val modified = sourceModified(uri)
        if (storedModified == null || modified <= 0) return false
        return storedModified == modified
    }

    // ---------- 取り込み ----------

    /** Uri から ROM を取り込む。zip / 7z / gz なら中の ROM を取り出す。成功したら取り込んだファイルを返す */
    fun importRom(uri: Uri): File? {
        val name = displayName(uri) ?: "game.gba"
        val lower = name.lowercase()
        when {
            lower.endsWith(".zip") ->
                return extractRomFromZip(uri, Charsets.UTF_8) ?: extractRomFromZip(uri, Charset.forName("MS932"))
            lower.endsWith(".7z") -> {
                val tmp = File(context.cacheDir, "import.7z")
                // 一時コピーにも zip / gz と同じ上限を付ける（上限を超えたら -1）
                val copied = context.contentResolver.openInputStream(uri)?.use { input -> tmp.outputStream().use { copyCapped(input, it, MAX_IMPORT_BYTES) } } ?: return null
                if (copied < 0) { tmp.delete(); return null }
                val raw = File(context.cacheDir, "import.bin")
                val ok = NativeLib.extractRom(tmp.absolutePath, raw.absolutePath)
                tmp.delete()
                if (!ok) { raw.delete(); return null }
                return finishImport(raw, name.substringBeforeLast('.'))
            }
            lower.endsWith(".rar") -> {
                // RAR（RAR4 まで。RAR5 は読めない）の中の ROM を取り出す
                val tmp = File(context.cacheDir, "import.rar")
                // 一時コピーにも zip / gz と同じ上限を付ける（上限を超えたら -1）
                val copied = context.contentResolver.openInputStream(uri)?.use { input -> tmp.outputStream().use { copyCapped(input, it, MAX_IMPORT_BYTES) } } ?: return null
                if (copied < 0) { tmp.delete(); return null }
                val raw = File(context.cacheDir, "import.bin")
                var inner: String? = null
                val ok = runCatching {
                    com.github.junrar.Archive(tmp).use { ar ->
                        val h = ar.fileHeaders.firstOrNull { !it.isDirectory && isRomName(it.fileName) } ?: return@use false
                        inner = h.fileName.substringAfterLast('\\').substringAfterLast('/')
                        // 展開後の量にも zip / gz と同じ上限を付ける（数えながら書き、
                        // 上限を超えたら例外で止める。小さな rar が大きく膨らむ形で
                        // 空き容量を使い切るのを防ぐ）
                        val capped = object : java.io.FilterOutputStream(raw.outputStream()) {
                            var total = 0L
                            private fun add(n: Int) {
                                total += n
                                if (total > MAX_IMPORT_BYTES) throw java.io.IOException("rar extract too large")
                            }
                            override fun write(b: Int) { add(1); out.write(b) }
                            override fun write(b: ByteArray) { write(b, 0, b.size) }
                            override fun write(b: ByteArray, off: Int, len: Int) { add(len); out.write(b, off, len) }
                        }
                        capped.use { ar.extractFile(h, it) }
                        true
                    }
                }.getOrDefault(false)
                tmp.delete()
                if (!ok) { raw.delete(); return null }
                return finishImport(raw, (inner ?: name).substringBeforeLast('.'))
            }
            lower.endsWith(".gz") -> {
                val raw = File(context.cacheDir, "import.bin")
                // 展開後の量に上限を付ける（上限を超えたら -1。細工された gzip が
                // 空き容量を使い切るまで膨らむのを防ぐ。物差しは復元と同じ 512MB）
                val n = context.contentResolver.openInputStream(uri)?.use { input ->
                    GZIPInputStream(input).use { gz -> raw.outputStream().use { copyCapped(gz, it, MAX_IMPORT_BYTES) } }
                } ?: return null
                if (n < 0) { raw.delete(); return null }
                return finishImport(raw, name.substringBeforeLast('.'))
            }
        }
        val out = uniqueFile(romDir, sanitize(name))
        // 直接コピーにも zip / gz と同じ上限を付ける（上限を超えたら -1）
        val copied = runCatching {
            context.contentResolver.openInputStream(uri)?.use { input -> out.outputStream().use { copyCapped(input, it, MAX_IMPORT_BYTES) } }
        }.getOrNull()
        if (copied == null || copied < 0) {
            out.delete() // 書きかけのファイルが一覧に残らないように
            return null
        }
        if (isRomName(out.name)) return out
        // 拡張子が違っても中身が GBA / GB なら拡張子を付け直す
        return finishImport(out, out.name)
    }

    /** 取り出したファイルの中身を見て、正しい拡張子で ROM フォルダに置く */
    private fun finishImport(raw: File, baseName: String): File? {
        val type = raw.inputStream().use { romType(it) }
        if (type == null) {
            raw.delete()
            return null
        }
        val base = if (isRomName(baseName)) baseName.substringBeforeLast('.') else baseName
        val out = uniqueFile(romDir, sanitize("$base.$type"))
        if (!raw.renameTo(out)) {
            raw.copyTo(out, overwrite = true)
            raw.delete()
        }
        return out
    }

    private fun extractRomFromZip(uri: Uri, charset: Charset): File? = try {
        context.contentResolver.openInputStream(uri)?.use { raw ->
            ZipInputStream(raw, charset).use { zip ->
                var entry = zip.nextEntry
                var result: File? = null
                var overflow = false
                while (entry != null) {
                    val entryName = entry.name.substringAfterLast('/')
                    if (!entry.isDirectory && isRomName(entryName)) {
                        val out = uniqueFile(romDir, sanitize(entryName))
                        // 展開後の量に上限を付ける（上限を超えたら -1。zip 爆弾が
                        // 空き容量を使い切るまで膨らむのを防ぐ。物差しは復元と同じ 512MB）
                        val n = try {
                            out.outputStream().use { copyCapped(zip, it, MAX_IMPORT_BYTES) }
                        } catch (t: Throwable) {
                            out.delete() // 書きかけは残さない（文字コードを変えて読み直すときも邪魔になる）
                            throw t
                        }
                        if (n < 0) { out.delete(); overflow = true } else result = out
                        break
                    }
                    entry = zip.nextEntry
                }
                if (overflow) null else result
            }
        }
    } catch (e: IllegalArgumentException) {
        null // ファイル名の文字コードが違う → 別の文字コードで読み直す
    }

    // ---------- パッチ（複数可。番号順に当てる） ----------

    private fun patchFolder(romName: String) = File(patchDir, sanitize(romName))

    /** [patchesFor] の控え（ゲーム名 → フォルダ側と置き場側の更新時刻の組と結果）。
     *  一覧の行表示やセーブ先の決定から何度も呼ばれるため、フォルダが変わっていなければ使い回す */
    private val patchesCache = java.util.concurrent.ConcurrentHashMap<String, Pair<Long, List<File>>>()

    fun patchesFor(romName: String): List<File> {
        val folder = patchFolder(romName)
        // フォルダ内の追加・削除・改名と、旧形式ファイルの追加・削除は、どちらも親フォルダの更新時刻に出る
        val stamp = folder.lastModified() * 31 + patchDir.lastModified()
        patchesCache[romName]?.let { (s, list) -> if (s == stamp) return list }
        val list = (folder.listFiles() ?: emptyArray()).filter { it.isFile }.sortedBy { it.name }.toMutableList()
        // 前の版の置き方（patches/ROM名.ips）も読む
        PATCH_EXTS.map { File(patchDir, "$romName.$it") }.firstOrNull { it.exists() }?.let { list.add(0, it) }
        patchesCache[romName] = stamp to list
        return list
    }

    /**
     * ROM と同じ名前のパッチ（例：ゲーム.gba と ゲーム.ips）。自動で当てる。
     * 当てるのは「ROM と同じ場所」にあるものだけ：
     *   取り込んだ ROM → roms の中にあるもの
     *   フォルダの ROM → その ROM と同じフォルダにあるもの
     *     （フォルダは SAF の文書 ID から比べる。文書 ID の形からフォルダが
     *      分からない提供者では、従来どおり名前だけで合わせる）
     */
    fun sameNamePatches(romName: String): List<File> {
        val base = romName.substringBeforeLast('.')
        val list = ArrayList<File>()
        // 一覧では取り込んだ ROM が同名のフォルダ側より先に出る（listRoms と同じ優先）ので、
        // 取り込んだ ROM があるときはフォルダ側のパッチは見ない
        val localRom = File(romDir, romName).exists()
        val folderEntry = if (localRom) null else folderRoms().firstOrNull { it.name == romName }
        if (localRom || folderEntry == null) {
            PATCH_EXTS.map { File(romDir, "$base.$it") }.filter { it.exists() }.forEach { list += it }
        }
        if (localRom) return list
        val romFolder = folderEntry?.uri?.let { uriFolder(it.toString()) }
        val raw = runCatching { prefs.getString("folderPatches", "") }.getOrNull() ?: ""
        for (line in raw.lines()) {
            val i = line.indexOf('\t')
            if (i <= 0) continue
            val name = line.substring(0, i)
            if (name.substringBeforeLast('.') != base) continue
            val uriText = line.substring(i + 1)
            // ROM と別のフォルダにあるものは当てない（両方のフォルダが分かるときだけ振り分ける）
            if (romFolder != null) {
                val patchFolder = uriFolder(uriText)
                if (patchFolder != null && patchFolder != romFolder) continue
            }
            val out = File(folderCache, "patch_" + sanitize(name))
            // 取り込み側（addPatch）と揃える：上限（128MB）つきで、一時ファイルへ書いてから
            // 差し替える。無制限に写すと大きな（または終わらない）SAF 文書で空き容量を
            // 使い切るまで書き続け、本体へ直接上書きすると途中の失敗で前回の正常な写しが
            // 切り捨て済みになり、欠けた写しがキャッシュに残るため
            val tmp = File(folderCache, out.name + ".mgbatmp")
            val copied = runCatching {
                context.contentResolver.openInputStream(Uri.parse(uriText))?.use { input -> tmp.outputStream().use { copyCapped(input, it, MAX_PATCH_BYTES) } }
            }.getOrNull()
            val ok = if (copied == null || copied < 0) {
                tmp.delete() // 書きかけは残さない（前回の写しはそのまま残る）
                false
            } else {
                if (!tmp.renameTo(out)) { tmp.copyTo(out, overwrite = true); tmp.delete() }
                true
            }
            if (ok) list += out
        }
        return list
    }

    /**
     * SAF の文書 URI から、入っているフォルダ（文書 ID の親の部分）を取り出す。
     *   例：…/document/primary%3AGames%2FSub%2Fgame.gba → "primary:Games/Sub"
     * 数字だけの ID など、フォルダが分からない形式なら null。
     */
    internal fun uriFolder(uriText: String): String? {
        val doc = uriText.substringAfterLast("/document/", "")
        if (doc.isEmpty()) return null
        val id = percentDecode(doc) ?: return null
        val slash = id.lastIndexOf('/')
        if (slash < 0) return null
        return id.substring(0, slash)
    }

    /** %XX の形だけを戻す（'+' はそのまま。URI のパス部分の戻し方） */
    private fun percentDecode(s: String): String? {
        if ('%' !in s) return s
        val bytes = java.io.ByteArrayOutputStream(s.length)
        var i = 0
        while (i < s.length) {
            if (s[i] == '%') {
                if (i + 2 >= s.length) return null
                val hi = Character.digit(s[i + 1], 16)
                val lo = Character.digit(s[i + 2], 16)
                if (hi < 0 || lo < 0) return null
                bytes.write(hi shl 4 or lo)
                i += 3
            } else {
                bytes.write(s[i].code)
                i++
            }
        }
        return String(bytes.toByteArray(), Charsets.UTF_8)
    }

    /**
     * 起動する ROM とパッチを決める。
     *   mGBA が当てられる形式（IPS / UPS / BPS）だけならそのまま渡す。
     *   ほかの形式やヘッダー直しがあれば、アプリで当てたコピーを作る。
     *   戻り値：（起動する ROM, mGBA に当ててもらうパッチ）
     */
    /**
     * ROM とパッチを用意する。progress は大きな ROM の読み込み中の進み具合（段階と割合）を知らせるためのもので、
     * 渡されなければ今までどおり何も知らせない。段階の番号は NativeLib の STAGE_* と共通。
     */
    fun preparePatched(rom: File, romName: String, autoPatch: Boolean, fixChecksum: Boolean, progress: ((stage: Int, fraction: Float) -> Unit)? = null, forceAppSide: Boolean = false): Pair<File, List<File>> {
        // 当てる順番：先に自動（ROM と同じ名前）、あとに明示の登録（patchesFor）。
        // 明示の登録が優先される：同じ場所を書き換えるときは後に当てた明示側が残り、
        // 明示側に同名のファイルがあれば自動側のそのファイルは使わない
        val explicit = patchesFor(romName)
        val patches: List<File> = if (autoPatch) {
            sameNamePatches(romName).filter { p -> explicit.none { it.name == p.name } } + explicit
        } else explicit
        lastPatchWarning = null
        // 通信ケーブル側（forceAppSide）でパッチが無いときは、今までどおり ROM そのものを渡す
        if (forceAppSide && patches.isEmpty()) return rom to emptyList()
        // UPS・BPS が別の版の ROM 用でないか確かめる（大きさを直せば合うなら、アプリの側で直して当てる）
        var needAppSide = false
        if (patches.any { it.extension.lowercase() in setOf("ups", "bps") }) runCatching {
            // 大きな ROM でも全体をメモリに載せない：確かめはファイルのまま、伝える文には先頭（見出し）だけ
            val headBuf = ByteArray(0x150)
            val headLen = rom.inputStream().use { ins ->
                var off = 0
                while (off < headBuf.size) {
                    val r = ins.read(headBuf, off, headBuf.size - off)
                    if (r < 0) break
                    off += r
                }
                off
            }
            val head = headBuf.copyOf(headLen)
            val notes = ArrayList<String>()
            val checkTargets = patches.filter { it.extension.lowercase() in setOf("ups", "bps") }
            for ((idx, p) in checkTargets.withIndex()) {
                // 読み込む前に大きさを確認し、上限（取り込みと同じ 128MB）を
                // 超えるものは読み飛ばす（起動のたびの処理のため）
                if (p.length() > MAX_PATCH_BYTES) continue
                val c = PatchEngine.checkSourceFile(rom, p.readBytes()) { read, total ->
                    if (progress != null && total > 0) {
                        progress(NativeLib.STAGE_CHECK, (idx + read.toFloat() / total) / checkTargets.size)
                    }
                }
                when (c.state) {
                    PatchEngine.SourceState.FIXED_SIZE -> needAppSide = true
                    PatchEngine.SourceState.WRONG_ROM, PatchEngine.SourceState.ALREADY_PATCHED -> notes += patchSourceMessage(p.name, c, rom.length(), head)
                    else -> Unit
                }
            }
            if (notes.isNotEmpty()) lastPatchWarning = notes.joinToString("\n")
        }
        val allNative = patches.all { it.extension.lowercase() in PatchEngine.NATIVE_EXTS }
        if (allNative && !fixChecksum && !needAppSide && !forceAppSide) return rom to patches
        // 通信ケーブル側のコピーは通常用と置き名を分ける（1P と同じゲーム名でも上書きし合わないように）
        val out = if (forceAppSide) {
            File(context.cacheDir, "patched_link_" + Integer.toHexString(rom.absolutePath.hashCode()) + "_" + sanitize(romName))
        } else {
            File(context.cacheDir, "patched_" + sanitize(romName))
        }
        return runCatching {
            PatchEngine.applyAll(rom, patches, out, fixChecksum) { done, total ->
                if (progress != null && total > 0) progress(NativeLib.STAGE_APPLY, done.toFloat() / total)
            }
            out to emptyList<File>()
        }.getOrElse { e ->
            android.util.Log.e("mGBA", "パッチを当てられませんでした", e)
            lastPatchError = e.message
            rom to patches.filter { it.extension.lowercase() in PatchEngine.NATIVE_EXTS }
        }
    }

    var lastPatchError: String? = null
    /** パッチが別の版の ROM 用らしいときの知らせ（起動するときに出す） */
    var lastPatchWarning: String? = null

    /** パッチの元の ROM が合わないときの説明 */
    fun patchSourceMessage(name: String, c: PatchEngine.SourceCheck, rom: ByteArray): String =
        patchSourceMessage(name, c, rom.size.toLong(), rom)

    /** [patchSourceMessage] の、大きさと先頭（見出し）だけを使う版（大きな ROM を全体読みしないため） */
    fun patchSourceMessage(name: String, c: PatchEngine.SourceCheck, romSize: Long, head: ByteArray): String {
        val e = c.expect ?: return ""
        return when (c.state) {
            PatchEngine.SourceState.ALREADY_PATCHED -> context.getString(R.string.patch_already, name)
            PatchEngine.SourceState.FIXED_SIZE -> context.getString(R.string.patch_fixed_size, name, e.srcSize / 1024, romSize / 1024)
            PatchEngine.SourceState.WRONG_ROM -> context.getString(R.string.patch_wrong_rom, name,
                String.format(java.util.Locale.US, "%08X", e.srcCrc), e.srcSize / 1024,
                String.format(java.util.Locale.US, "%08X", c.actualCrc), romSize / 1024, PatchEngine.romLabel(head)) +
                // ライブラリの中に、このパッチの元の ROM があれば教える
                (findRomByCrc(e.srcCrc, e.srcSize)?.let { "\n" + context.getString(R.string.patch_found_rom, it.name) } ?: "")
            else -> ""
        }
    }

    /** パッチを足したときの確かめ：元の ROM が合うか・ほかのパッチと同じ場所を書き換えていないか */
    fun checkPatches(romFile: File, romName: String): List<String> {
        val rom = runCatching { romFile.readBytes() }.getOrNull() ?: return emptyList()
        val patches = patchesFor(romName)
        val out = ArrayList<String>()
        for (p in patches) {
            val c = PatchEngine.checkSource(rom, p.readBytes())
            if (c.state != PatchEngine.SourceState.OK) out += patchSourceMessage(patchDisplayName(p), c, rom)
        }
        if (patches.size >= 2) {
            for ((a, b, n) in PatchEngine.conflicts(rom, patches.map { patchDisplayName(it) to it.readBytes() })) {
                out += context.getString(R.string.patch_conflict, a, b, n)
            }
        }
        return out
    }

    /** 表示用の名前（先頭の番号を除く） */
    fun patchDisplayName(f: File): String =
        if (f.parentFile == patchDir) runCatching { prefs.getString("patchName:" + f.name.substringBeforeLast('.'), f.name) }.getOrNull() ?: f.name
        else f.name.substringAfter('_')

    /** 写しながら数え、上限を超えたら中断して -1 を返す。戻り値は実際に写した量（ShellImport の copyCapped と同じ作法） */
    private fun copyCapped(input: java.io.InputStream, out: java.io.OutputStream, limit: Long): Long {
        var total = 0L
        val buf = ByteArray(65536)
        while (true) {
            val n = input.read(buf)
            if (n <= 0) break
            total += n
            if (total > limit) return -1
            out.write(buf, 0, n)
        }
        return total
    }

    fun addPatch(romName: String, uri: Uri): Boolean {
        val name = displayName(uri) ?: return false
        val ext = name.substringAfterLast('.', "").lowercase()
        if (ext !in PATCH_EXTS) return false
        val folder = patchFolder(romName).apply { mkdirs() }
        // 番号は「ファイルの数 + 1」ではなく「今ある最大の番号 + 1」（数が合わないと既にあるファイルと同名になり、上書きして消してしまう）
        var next = (folder.listFiles()?.mapNotNull { it.name.substringBefore('_').toIntOrNull() }?.maxOrNull() ?: 0) + 1
        var out = File(folder, "%02d_%s".format(next, sanitize(name)))
        while (out.exists()) {
            next++
            out = File(folder, "%02d_%s".format(next, sanitize(name)))
        }
        // 上限つきで写す（パッチは起動のたびに丸ごとメモリへ読まれるので、巨大なファイルを
        // そのまま取り込むと次にそのゲームを始めるときに落ちる。上限は PatchEngine の
        // MAX_SIZE と同じ 128MB。それを超えるパッチはこのエンジンでは正規の結果を生まない）
        val copied = runCatching {
            context.contentResolver.openInputStream(uri)?.use { input -> out.outputStream().use { copyCapped(input, it, MAX_PATCH_BYTES) } }
        }.getOrNull()
        if (copied == null || copied < 0) {
            out.delete() // 書きかけのパッチが残ると、次にそのゲームを始めるとき当たらず（または壊れて）しまう
            return false
        }
        patchesCache.remove(romName)
        return true
    }

    fun removePatch(f: File) {
        f.delete()
        patchesCache.clear() // どのゲームの分かはファイルからは決めない（控えは小さいので全部捨てる）
        // 番号を詰め直す
        val folder = f.parentFile ?: return
        if (folder == patchDir) return
        (folder.listFiles() ?: emptyArray()).sortedBy { it.name }.forEachIndexed { i, p ->
            val target = File(folder, "%02d_%s".format(i + 1, p.name.substringAfter('_')))
            if (target != p) p.renameTo(target)
        }
    }

    fun removeAllPatches(romName: String) {
        patchesFor(romName).forEach { it.delete() }
        patchesCache.remove(romName)
    }

    // ---------- BIOS ----------

    enum class Bios(val fileName: String, val sizes: Set<Long>, val configKey: String) {
        GBA("gba_bios.bin", setOf(16384L), "gba.bios"),
        GB("gb_bios.bin", setOf(256L), "gb.bios"),
        GBC("gbc_bios.bin", setOf(2048L, 2304L), "gbc.bios"),
        SGB("sgb_bios.bin", setOf(256L), "sgb.bios"),
    }

    fun biosFile(b: Bios) = File(biosDir, b.fileName)

    fun importBios(b: Bios, uri: Uri): Boolean {
        val out = biosFile(b)
        // まず別のファイルに書いて、大きさが合ったときだけ入れ替える（前は直接上書きしていたので、
        // 違うファイルを選ぶ・途中で失敗すると、今まで使えていた BIOS まで消えたり壊れたりした）
        val tmp = File(biosDir, b.fileName + ".tmp")
        // 正規の大きさは最大でも 16KB と決まっているので、写しながら数え、それを超えたら
        // 中断する（前は全部写してから大きさを見ていたので、巨大なファイルを選ぶと
        // 弾かれるまでの間ずっと写し続けていた）。写した後の正確な照合は下で従来どおり行う
        val copied = runCatching {
            context.contentResolver.openInputStream(uri)?.use { input -> tmp.outputStream().use { copyCapped(input, it, b.sizes.max()) } }
        }.getOrNull()
        if (copied == null || copied < 0) {
            tmp.delete()
            return false
        }
        if (tmp.length() !in b.sizes) {
            tmp.delete()
            return false
        }
        if (!tmp.renameTo(out)) {
            tmp.copyTo(out, overwrite = true)
            tmp.delete()
        }
        return true
    }

    // ---------- セーブ・ステート・バックアップ・チート ----------

    /** パッチを当てているときは元の ROM と別のセーブにする */
    fun saveKey(romName: String): String {
        val patches = patchesFor(romName)
        val base = romName.substringBeforeLast('.')
        if (patches.isEmpty()) return base
        return base + "+" + patches.joinToString("+") { patchDisplayName(it).substringBeforeLast('.') }
    }

    /**
     * ファイル名を [asName] へ変えたあとに [saveKey] が返すはずの値を、まだ変えていない状態から求める
     * （名前変更の付け替え先を先に全部確かめるために使う）。
     * パッチのフォルダの中身はファイル名が変わらないので、表示名はそのまま。
     * 置き場の緩いパッチ（patches/<ROM名>.<拡張子>）だけはファイル名が ROM 名そのものなので、
     * 表示名の記録（patchName:）が無ければ、新しい ROM 名がそのまま表示名になる
     */
    fun saveKeyForName(romName: String, asName: String): String {
        val patches = patchesFor(romName)
        val base = asName.substringBeforeLast('.')
        if (patches.isEmpty()) return base
        val parts = patches.map { f ->
            if (f.parentFile == patchDir && !prefs.contains("patchName:" + f.name.substringBeforeLast('.'))) asName
            else patchDisplayName(f).substringBeforeLast('.')
        }
        return base + "+" + parts.joinToString("+")
    }

    /** パッチの置き場そのもの（名前変更の付け替え用） */
    fun patchRoot(): File = patchDir

    /** ROM ごとのパッチのフォルダ（名前変更の付け替え用） */
    fun patchFolderOf(romName: String): File = patchFolder(romName)

    /** フォルダの ROM の一時写しの置き場所（名前変更の付け替え用） */
    fun folderCacheDir(): File = folderCache

    fun saveFile(romName: String) = File(saveDir, saveKey(romName) + ".sav")
    /** 通信ケーブルの 2P のセーブ（1P と同じ ROM なら別のファイルにする） */
    fun linkSaveFile(romName: String, sameAsP1: Boolean) =
        if (sameAsP1) File(saveDir, saveKey(romName) + "_2P.sav") else saveFile(romName)
    /** 通信ケーブルの 2P〜4P のセーブ。前の人と同じゲームなら「_3P」などの別ファイル */
    fun linkSaveFile(romName: String, player: Int, sameAsEarlier: Boolean) =
        if (sameAsEarlier) File(saveDir, saveKey(romName) + "_${player}P.sav") else saveFile(romName)
    fun stateFile(romName: String, slot: Int) = File(stateDir, saveKey(romName) + ".ss" + slot)
    fun stateThumb(romName: String, slot: Int) = File(stateDir, saveKey(romName) + ".ss" + slot + ".png")

    /** スロットの名前の書き添え（ステート本体には触らない。.ver などと同じ流儀で states の中に置くので、
     *  クラウド同期とセーブのまとめて書き出しにもそのまま載る。スロットの列挙は番号で決まるため、
     *  このファイルがステートと間違われることはない） */
    fun stateNamesFile(romName: String) = File(stateDir, saveKey(romName) + ".ssnames")

    /** 書き添えファイルの指紋照合用の安い印（更新時刻：長さ。CheatFile.stamp と同じ流儀）。
     *  中身は一切読まないので、巨大な書き添えでも定期照合に使える */
    private fun sidecarStamp(f: File): String =
        if (f.isFile) "${f.lastModified()}:${f.length()}" else "none"

    /** [stateNamesFile] の安い印（中身は読まない） */
    fun stateNamesStamp(romName: String): String = sidecarStamp(stateNamesFile(romName))

    /** [stateLocksFile] の安い印（中身は読まない） */
    fun stateLocksStamp(romName: String): String = sidecarStamp(stateLocksFile(romName))

    /** ステートの書き添え 2 つ（名前・ロック）を合わせた安い印。パネルのページ指紋用 */
    fun stateSidecarsStamp(romName: String): String =
        stateNamesStamp(romName) + "/" + stateLocksStamp(romName)

    /** [stateNames] の控え（ゲーム名 → 印と結果）。印が変わっていなければ中身を読み直さない */
    private val stateNamesCache = java.util.concurrent.ConcurrentHashMap<String, Pair<String, Map<Int, String>>>()

    /** [stateLocks] の控え（ゲーム名 → 印と結果）。印が変わっていなければ中身を読み直さない */
    private val stateLocksCache = java.util.concurrent.ConcurrentHashMap<String, Pair<String, Set<Int>>>()

    /** スロットの名前（スロット番号→名前）。書き添えが無ければ空。
     *  印（更新時刻・長さ）が前回と同じなら控えを返し、全量読みは印が変わったときだけにする
     *  （パネルの 2 秒周期の指紋照合から呼ばれても、メインスレッドで中身を読み続けないため）。
     *  戻り値は読み取り専用：控えをそのまま包んで返す（全件複写はしない）ので、呼び出し側は
     *  変更してはならない。変更が必要な側は [setStateName] のように toMutableMap() で写しを作る
     *  （全呼び出しを確認済み：EmulatorActivity の各表示箇所は読み取りのみ、
     *  RomStore 内の変更側は toMutableMap() 経由） */
    fun stateNames(romName: String): Map<Int, String> {
        val stamp = stateNamesStamp(romName)
        if (stamp == "none") {
            stateNamesCache.remove(romName)
            return emptyMap()
        }
        stateNamesCache[romName]?.let { (s, cached) -> if (s == stamp) return java.util.Collections.unmodifiableMap(cached) }
        val f = stateNamesFile(romName)
        val map = LinkedHashMap<Int, String>()
        runCatching {
            f.readLines().forEach { line ->
                val i = line.indexOf('=')
                if (i > 0) {
                    val slot = line.substring(0, i).trim().toIntOrNull() ?: return@forEach
                    val name = line.substring(i + 1).trim()
                    if (name.isNotEmpty()) map[slot] = name
                }
            }
        }
        stateNamesCache[romName] = stamp to map
        return java.util.Collections.unmodifiableMap(map)
    }

    fun stateName(romName: String, slot: Int): String? = stateNames(romName)[slot]

    /** スロットの名前を付ける（空なら消す）。名前はスロットに付くものなので、ステートを
     *  上書きしても残る。残りが無くなれば書き添えファイル自体を消す */
    fun setStateName(romName: String, slot: Int, name: String?) {
        val map = stateNames(romName).toMutableMap()
        val clean = name?.replace('\n', ' ')?.replace('\r', ' ')?.trim().orEmpty()
        if (clean.isEmpty()) map.remove(slot) else map[slot] = clean
        val f = stateNamesFile(romName)
        runCatching {
            if (map.isEmpty()) f.delete()
            else f.writeText(map.entries.sortedBy { it.key }.joinToString("\n") { "${it.key}=${it.value}" } + "\n")
        }
    }
    /** スロットのロックの書き添え（ステート本体には触らない。.ssnames と同じ流儀で states の中に置くので、
     *  クラウド同期とセーブのまとめて書き出しにもそのまま載る。中身はロック中のスロット番号を1行に1つ書く） */
    fun stateLocksFile(romName: String) = File(stateDir, saveKey(romName) + ".sslocks")

    /** ロック中のスロット番号の集合。書き添えが無ければ空。
     *  [stateNames] と同じく、印が変わったときだけ全量読みし、それ以外は控えを返す。
     *  戻り値は読み取り専用：控えをそのまま包んで返す（全件複写はしない）ので、呼び出し側は
     *  変更してはならない。変更が必要な側は [setStateLocked] のように toMutableSet() で写しを作る
     *  （全呼び出しを確認済み：EmulatorActivity の各表示箇所は読み取りのみ、
     *  RomStore 内の変更側は toMutableSet() 経由） */
    fun stateLocks(romName: String): Set<Int> {
        val stamp = stateLocksStamp(romName)
        if (stamp == "none") {
            stateLocksCache.remove(romName)
            return emptySet()
        }
        stateLocksCache[romName]?.let { (s, cached) -> if (s == stamp) return java.util.Collections.unmodifiableSet(cached) }
        val f = stateLocksFile(romName)
        val set = LinkedHashSet<Int>()
        runCatching {
            f.readLines().forEach { line ->
                line.trim().toIntOrNull()?.let { set += it }
            }
        }
        stateLocksCache[romName] = stamp to set
        return java.util.Collections.unmodifiableSet(set)
    }

    fun stateLocked(romName: String, slot: Int): Boolean = stateLocks(romName).contains(slot)

    /** スロットのロックを付け外しする。残りが無くなれば書き添えファイル自体を消す */
    fun setStateLocked(romName: String, slot: Int, locked: Boolean) {
        val set = stateLocks(romName).toMutableSet()
        if (locked) set += slot else set -= slot
        val f = stateLocksFile(romName)
        runCatching {
            if (set.isEmpty()) f.delete()
            else f.writeText(set.sorted().joinToString("\n") + "\n")
        }
    }

    /** ステートの履歴（世代）の上限（スロットごと） */
    val STATE_HISTORY_MAX = 5

    /**
     * スロットのステートの履歴（世代）。上書きする前のステートを、states の中に
     * 「<印>.ss<スロット>.hist-<日時>」として残す（電池セーブのバックアップと同じ考え方だが、
     * 置き場所は .ssnames と同じ states の中なので、クラウド同期とセーブのまとめて書き出しにそのまま載る）。
     * スロットの列挙は番号で決まるため、この名前のファイルがステートと間違われることはない。
     * 書き添え（.ver・.cfgsig・.png）も本体と同じ付け方で一緒に残し、戻すときにそろって戻す
     */
    fun stateHistoryFile(romName: String, slot: Int, stamp: String) =
        File(stateDir, saveKey(romName) + ".ss" + slot + ".hist-" + stamp)

    /** そのスロットの履歴（新しい順）。本体だけを返す（書き添えは含めない） */
    fun stateHistory(romName: String, slot: Int): List<File> {
        val prefix = saveKey(romName) + ".ss" + slot + ".hist-"
        return (stateDir.listFiles() ?: emptyArray())
            .filter { it.isFile && it.name.startsWith(prefix) && !it.name.endsWith(".ver") && !it.name.endsWith(".cfgsig") && !it.name.endsWith(".png") }
            .sortedByDescending { it.name }
    }

    /** 履歴1件と、その書き添えを消す */
    private fun deleteStateHistory(hist: File) {
        runCatching { hist.delete() }
        runCatching { File(hist.path + ".ver").delete() }
        runCatching { File(hist.path + ".cfgsig").delete() }
        runCatching { File(hist.path + ".png").delete() }
    }

    /**
     * 今スロットにあるステートを履歴へ写す（上書きする直前に呼ぶ）。
     * 本体は一時ファイルへ写してから名前を付けるので、途中で止まっても履歴が壊れない。
     * 失敗しても保存そのものは止めない（履歴は保険であり、本体の保存を妨げない）。
     * 上限を超えた分は古いものから消す
     */
    fun captureStateHistory(romName: String, slot: Int) {
        val cur = stateFile(romName, slot)
        if (!cur.exists() || cur.length() == 0L) return
        runCatching {
            // 履歴の名前に端末の区別も入れる（秒まで同じ時刻に 2 台の端末が
            // 取ると、同期先で同じ名前になって衝突するため）
            val device = SyncMeta.deviceName(context)
                .replace(Regex("[^A-Za-z0-9_\\-]"), "-").trim('-').ifEmpty { "device" }
            val base = SimpleDateFormat("yyyyMMdd_HHmmss", Locale.JAPAN).format(Date()) + "-" + device
            var stamp = base
            var hist = stateHistoryFile(romName, slot, stamp)
            var n = 2
            while (hist.exists()) { stamp = base + "_" + n; hist = stateHistoryFile(romName, slot, stamp); n++ }
            val tmp = File(hist.path + ".mgbatmp")
            cur.copyTo(tmp, overwrite = true)
            if (!tmp.renameTo(hist)) { tmp.copyTo(hist, overwrite = true); tmp.delete() }
            for (ext in listOf(".ver", ".cfgsig", ".png")) {
                val side = File(cur.path + ext)
                if (side.exists()) runCatching { side.copyTo(File(hist.path + ext), overwrite = true) }
            }
            stateHistory(romName, slot).drop(STATE_HISTORY_MAX).forEach { deleteStateHistory(it) }
        }
    }

    /**
     * 履歴のステートをスロットへ戻す。今スロットにあるものは先に履歴へ写すので、戻す操作も取り消せる。
     * 本体は一時ファイル経由で入れ替え、途中で止まってもスロットが壊れないようにする。
     * 書き添えは、履歴側に無ければスロット側のものを消す（違うステートの書き添えを残さないため）
     */
    fun restoreStateHistory(romName: String, slot: Int, hist: File): Boolean {
        if (!hist.exists()) return false
        // ロック中のスロットへは戻さない（戻す＝スロットへの上書きのため。呼び出し側でも知らせる）
        if (stateLocked(romName, slot)) return false
        val target = stateFile(romName, slot)
        // 先に選んだ世代を一時ファイルへ写してから、今のものを履歴へ写す。
        // 逆の順だと、履歴が上限いっぱいのときに一番古い世代（選んだもの自身）が
        // 上限の掃除で消えてしまい、戻せなくなるため
        val staged = runCatching {
            val tmp = File(target.path + ".mgbatmp")
            hist.copyTo(tmp, overwrite = true)
            for (ext in listOf(".ver", ".cfgsig", ".png")) {
                val from = File(hist.path + ext)
                val st = File(target.path + ext + ".mgbatmp")
                if (from.exists()) from.copyTo(st, overwrite = true) else st.delete()
            }
            true
        }.getOrDefault(false)
        if (!staged) return false
        captureStateHistory(romName, slot)
        val ok = runCatching {
            val tmp = File(target.path + ".mgbatmp")
            if (!tmp.renameTo(target)) { tmp.copyTo(target, overwrite = true); tmp.delete() }
            for (ext in listOf(".ver", ".cfgsig", ".png")) {
                val st = File(target.path + ext + ".mgbatmp")
                val to = File(target.path + ext)
                if (st.exists()) { if (!st.renameTo(to)) { st.copyTo(to, overwrite = true); st.delete() } } else to.delete()
            }
            true
        }.getOrDefault(false)
        // 戻した世代の時刻を中身の時刻へ合わせる（F-507：写したての時刻の
        // ままだと、古い世代が同期で「端末側が新しい」と判定され、他端末の
        // 新しい進行を古い世代で上書きしてしまう）
        if (ok) {
            runCatching { target.setLastModified(hist.lastModified()) }
            for (ext in listOf(".ver", ".cfgsig", ".png")) {
                val from = File(hist.path + ext)
                val to = File(target.path + ext)
                if (from.exists() && to.exists()) runCatching { to.setLastModified(from.lastModified()) }
            }
        }
        return ok
    }

    /**
     * スロットのステートを別のスロットへ写す（ファイル単位の複写。ゲームが動いていなくてもよい）。
     * 写すのは本体と書き添え（.ver・.cfgsig・.png）だけで、履歴（.hist-）は写さない。
     * コピー先は上書きになるため、先にコピー先の今のものを履歴へ写す（コピーを取り消せる）。
     * ロック中のコピー先へは写さない（呼び出し側でも知らせる）。自分自身へのコピーもしない。
     * 名前はステートを表すものとして一緒に移す（コピー元に名前が無ければ、コピー先の名前も消える）。
     * 手順は restoreStateHistory と同じで、先にコピー元を一時ファイルへ写してから履歴を取り、
     * 名前を付け替えるので、途中で止まってもコピー先の元のステートは履歴から戻せる
     */
    fun copyStateToSlot(romName: String, fromSlot: Int, toSlot: Int): Boolean {
        if (fromSlot == toSlot) return false
        // ロック中のスロットへは写さない（写す＝スロットへの上書きのため）
        if (stateLocked(romName, toSlot)) return false
        val src = stateFile(romName, fromSlot)
        if (!src.exists() || src.length() == 0L) return false
        val target = stateFile(romName, toSlot)
        val staged = runCatching {
            val tmp = File(target.path + ".mgbatmp")
            src.copyTo(tmp, overwrite = true)
            for (ext in listOf(".ver", ".cfgsig", ".png")) {
                val from = File(src.path + ext)
                val st = File(target.path + ext + ".mgbatmp")
                if (from.exists()) from.copyTo(st, overwrite = true) else st.delete()
            }
            true
        }.getOrDefault(false)
        if (!staged) return false
        captureStateHistory(romName, toSlot)
        val ok = runCatching {
            val tmp = File(target.path + ".mgbatmp")
            if (!tmp.renameTo(target)) { tmp.copyTo(target, overwrite = true); tmp.delete() }
            for (ext in listOf(".ver", ".cfgsig", ".png")) {
                val st = File(target.path + ext + ".mgbatmp")
                val to = File(target.path + ext)
                if (st.exists()) { if (!st.renameTo(to)) { st.copyTo(to, overwrite = true); st.delete() } } else to.delete()
            }
            true
        }.getOrDefault(false)
        // 写した世代の時刻をコピー元の時刻へ合わせる（F-507。履歴の復元と同じ）
        if (ok) {
            runCatching { target.setLastModified(src.lastModified()) }
            for (ext in listOf(".ver", ".cfgsig", ".png")) {
                val from = File(src.path + ext)
                val to = File(target.path + ext)
                if (from.exists() && to.exists()) runCatching { to.setLastModified(from.lastModified()) }
            }
        }
        // 名前はコピー元のものをそのまま付ける（無ければ消す＝上書きとして扱う）
        if (ok) setStateName(romName, toSlot, stateName(romName, fromSlot))
        return ok
    }

    /** 「状態を保存して一覧に戻る」専用のステート。スロット（.ss0〜6）とは別で、スロットの一覧には出ない。次回起動時に読み込むか聞く */
    fun resumeStateFile(romName: String) = File(stateDir, saveKey(romName) + ".ssresume")
    fun thumbFile(romName: String) = File(thumbDir, saveKey(romName) + ".png")
    fun cheatFile(romName: String) = File(cheatDir, saveKey(romName) + ".cheats")

    // ---------- セーブエディタのプラグイン ----------

    private val editDir = dir("saveedit")

    /** プラグインの置き場所（ゲームごと）。中身は取り込んだ .json そのまま */
    fun saveEditFolder(romName: String) = File(editDir, saveKey(romName))

    /** 取り込み済みのプラグインのファイル（名前順） */
    fun saveEditPlugins(romName: String): List<File> =
        (saveEditFolder(romName).listFiles() ?: emptyArray())
            .filter { it.isFile && it.name.endsWith(".json") }
            .sortedBy { it.name.lowercase() }

    /**
     * プラグインの照合に使うゲームコード。
     * GBA はヘッダー 0xAC の4文字。GB/GBC は 0x13F からの4文字（カラー用ソフトのゲームコード。
     * 古いソフトでは題名の一部になるため、GB では大きさだけの照合が確実）。
     * 読めない・空白のときは空文字（照合では「合わない」扱いになる）。
     */
    fun gameCodeOf(romName: String): String {
        val e = listRoms().firstOrNull { it.name == romName } ?: return ""
        val h = headerBytes(e) ?: return ""
        if (h.size < 0x144) return ""
        val gba = (h[0xB2].toInt() and 0xFF) == 0x96
        val at = if (gba) 0xAC else 0x13F
        return String(h, at, 4, Charsets.US_ASCII).trim { it <= ' ' || it == '\u0000' }
    }

    /**
     * セーブエディタの反映。書く前に今のセーブを自動バックアップへ写し（files/backups/<印>/<日時>.sav、
     * 既存の自動バックアップと同じ置き場所・名前付けで、残す数も同じ10件）、
     * 本体は一時ファイル経由で入れ替える。セーブが無い・長さが変わっているときは書かない。
     */
    fun applyEditedSave(romName: String, newBytes: ByteArray): Boolean {
        val save = saveFile(romName)
        if (!save.exists() || save.length() == 0L) return false
        if (save.length() != newBytes.size.toLong()) return false
        val folder = File(backupDir, saveKey(romName)).apply { mkdirs() }
        val stamp = SimpleDateFormat("yyyyMMdd_HHmmss", Locale.JAPAN).format(Date())
        var name = "$stamp.sav"
        var n = 2
        while (File(folder, name).exists()) { name = "${stamp}_$n.sav"; n++ }
        val backed = runCatching { save.copyTo(File(folder, name)); true }.getOrDefault(false)
        if (!backed) return false
        backups(romName).drop(10).forEach { it.delete() }
        return SaveEditCore.writeAtomic(save, newBytes)
    }
    fun overridesFile() = File(context.filesDir, "overrides.ini")
    /** モバイルアダプタ GB の設定（本体の記憶。番号の登録など） */
    fun mobileConfigFile() = File(context.filesDir, "mobile_adapter.cfg")
    val scriptDir get() = dir("scripts")
    val movieDir get() = dir("movies")

    /** ROM のゲームコード（GBA は 0xAC の 4 文字。GB は空） */
    fun gameCode(rom: File): String {
        return runCatching {
            java.io.RandomAccessFile(rom, "r").use { f ->
                if (f.length() < 0xC0) return ""
                val b = ByteArray(0xC0)
                f.readFully(b)
                if ((b[0xB2].toInt() and 0xFF) != 0x96) return ""
                String(b, 0xAC, 4, Charsets.US_ASCII).trim { it <= ' ' }
            }
        }.getOrDefault("")
    }

    fun writePng(file: File, pixels: IntArray, w: Int, h: Int) {
        val bmp = Bitmap.createBitmap(pixels, w, h, Bitmap.Config.ARGB_8888)
        file.outputStream().use { bmp.compress(Bitmap.CompressFormat.PNG, 100, it) }
        bmp.recycle()
    }

    /**
     * 起動前に電池セーブのバックアップを取る（新しい順に 10 個残す）。
     * 戻り値: 失敗したら false（呼び出し側が失敗の扱いへ倒せるよう、例外は外へ出さない）。
     * バックアップが要らない場合（セーブが無い・空に見えて残さない・最新と同じ）は成功扱いの true。
     */
    fun backupSave(romName: String): Boolean {
        return runCatching {
            val save = saveFile(romName)
            if (!save.exists() || save.length() == 0L) return@runCatching true
            // 空（全部同じ値）に見えるセーブは、中身のあるバックアップを押し出さないよう残さない
            if (runCatching { SaveConvert.looksEmpty(save.readBytes()) }.getOrDefault(false) && backups(romName).isNotEmpty()) return@runCatching true
            val folder = File(backupDir, saveKey(romName)).apply { mkdirs() }
            val latest = backups(romName).firstOrNull()
            if (latest != null && latest.length() == save.length() && latest.readBytes().contentEquals(save.readBytes())) return@runCatching true
            val stamp = SimpleDateFormat("yyyyMMdd_HHmmss", Locale.JAPAN).format(Date())
            save.copyTo(File(folder, "$stamp.sav"), overwrite = true)
            backups(romName).drop(10).forEach { it.delete() }
            true
        }.getOrDefault(false)
    }

    fun backups(romName: String): List<File> =
        (File(backupDir, saveKey(romName)).listFiles() ?: emptyArray()).sortedByDescending { it.name }

    /**
     * バックアップから戻す。今のセーブをバックアップに残してから写す。
     * 戻り値: 書き込みまで成功したら true、失敗したら false（例外は外へ出さない）。
     * 今のセーブのバックアップが失敗したら、戻しも行わない。
     */
    fun restoreBackup(romName: String, backup: File): Boolean {
        return runCatching {
            if (!backupSave(romName)) return@runCatching false
            // 本体へ直接上書きせず、一時ファイルへ写してから差し替える
            // （途中で失敗・強制終了しても、中途半端なファイルが本物として残らない）
            val target = saveFile(romName)
            copySaveAtomic(backup, target)
            // 差し替え後の本体が控えと一致しているか確かめる
            val a = saveDigest(target)
            val b = saveDigest(backup)
            a != null && b != null && a.contentEquals(b)
        }.getOrDefault(false)
    }

    // ---------- 電池セーブのプロファイル（使い分け） ----------

    /** セーブのプロファイル1件。<id>.sav が無ければ「空」のプロファイル（セーブなしで始める） */
    data class SaveProfile(val id: String, val name: String, val file: File) {
        /** 中身のセーブがあるか（0 バイトはセーブなしとして扱う。ほかの各所の扱いに合わせる） */
        val hasSave: Boolean get() = file.exists() && file.length() > 0
    }

    /** プロファイルの帳簿（index.txt の中身）。pending は切り替えの途中印（相と相手の id） */
    private class SaveProfileBook(
        var active: String?,
        val entries: MutableList<SaveProfile>,
        var pendingPhase: Int = 0,
        var pendingTarget: String? = null,
    )

    /**
     * プロファイルの置き場所は files/profiles/<印>/ で、セーブ本体（files/saves）とは分ける。
     *   ・セーブ本体のフォルダに入れると、クラウド同期（saves を名前のまま写す）でほかの機器へ渡り、
     *     そちらのセーブと紛らわしくなるため。代わりに、プロファイル自体はクラウド同期の対象にならない
     *     （同期されるのは、今使っているセーブ本体だけになる）
     *   ・自動バックアップ（files/backups）は「自動で残す世代」、プロファイルは「名前を付けて分ける枝」で、
     *     考え方が違うので置き場所も分ける。バックアップが相手にするのは今のセーブ本体だけ（従来どおり）
     *   ・通信の _2P などのセーブとも無関係（あちらは saves の中の別名ファイルで、ここには一切触らない）
     * フォルダの中身: index.txt（名前・使用中の印・切り替えの途中印）と <id>.sav（プロファイルのセーブ）
     */
    fun saveProfileFolder(romName: String) = File(profileDir, saveKey(romName))
    private fun saveProfileIndexFile(romName: String) = File(saveProfileFolder(romName), "index.txt")
    private fun saveProfileFile(romName: String, id: String) = File(saveProfileFolder(romName), "$id.sav")

    private fun readSaveProfileBook(romName: String): SaveProfileBook {
        val book = SaveProfileBook(null, mutableListOf())
        val f = saveProfileIndexFile(romName)
        if (!f.exists()) return book
        runCatching {
            for (raw in f.readLines()) {
                val parts = raw.split('\t')
                when {
                    parts.size >= 2 && parts[0] == "active" -> book.active = parts[1].ifEmpty { null }
                    parts.size >= 3 && parts[0] == "pending" -> {
                        book.pendingPhase = parts[1].toIntOrNull() ?: 0
                        book.pendingTarget = parts[2].ifEmpty { null }
                    }
                    parts.size >= 2 && parts[0].isNotEmpty() -> {
                        val name = parts.subList(1, parts.size).joinToString("\t").trim()
                        if (name.isNotEmpty()) book.entries += SaveProfile(parts[0], name, saveProfileFile(romName, parts[0]))
                    }
                }
            }
        }
        // 使用中の印が、もう無いプロファイルを指していたら落とす
        if (book.active != null && book.entries.none { it.id == book.active }) book.active = null
        return book
    }

    /** 帳簿を書く（一時ファイル→名前を付け替え。途中で止まっても半端な帳簿にならない） */
    private fun writeSaveProfileBook(romName: String, book: SaveProfileBook) {
        val folder = saveProfileFolder(romName).apply { mkdirs() }
        val sb = StringBuilder()
        sb.append("active\t").append(book.active ?: "").append('\n')
        if (book.pendingPhase > 0 && book.pendingTarget != null) {
            sb.append("pending\t").append(book.pendingPhase).append('\t').append(book.pendingTarget).append('\n')
        }
        for (e in book.entries) sb.append(e.id).append('\t').append(e.name).append('\n')
        val out = saveProfileIndexFile(romName)
        val tmp = File(folder, "index.txt.mgbatmp")
        tmp.writeText(sb.toString())
        if (!tmp.renameTo(out)) { tmp.copyTo(out, overwrite = true); tmp.delete() }
    }

    /** ファイルの中身の要約（切り替えの途中印の判定に使う。同値なら中身も同じ） */
    private fun saveDigest(f: File): ByteArray? {
        if (!f.exists()) return null
        return runCatching {
            val md = java.security.MessageDigest.getInstance("SHA-256")
            f.inputStream().use { input ->
                val buf = ByteArray(64 * 1024)
                while (true) {
                    val n = input.read(buf)
                    if (n <= 0) break
                    md.update(buf, 0, n)
                }
            }
            md.digest()
        }.getOrNull()
    }

    /**
     * 切り替えの途中で止まっていたら、帳簿を実態に合わせて直す
     * （プロファイルを読むたびと、ゲームの読み込み前に呼ばれる）。
     *   相1・2: 本体はまだ元のセーブのままなので、途中印を消すだけ
     *   相3: 本体が相手のセーブと同内容なら入れ替えは済んでいるので、使用中を相手にする。
     *         違えば入れ替えの前で止まったので、途中印を消すだけ（使用中は元のまま）
     * 切り替えの順序（switchSaveProfile）により、どの相で止まっても、セーブの中身は
     * 本体かどれかのプロファイルに必ず残る
     */
    fun recoverSaveProfileSwitch(romName: String) {
        runCatching {
            val book = readSaveProfileBook(romName)
            if (book.pendingPhase == 0) return
            val target = book.entries.firstOrNull { it.id == book.pendingTarget }
            if (book.pendingPhase >= 3 && target != null) {
                val live = saveFile(romName)
                val installed = if (target.hasSave) {
                    val a = saveDigest(live)
                    val b = saveDigest(target.file)
                    a != null && b != null && a.contentEquals(b)
                } else {
                    // 空のプロファイルへの入れ替えは、本体を消すこと。無ければ済んでいる
                    !live.exists() || live.length() == 0L
                }
                if (installed) book.active = target.id
            }
            book.pendingPhase = 0
            book.pendingTarget = null
            writeSaveProfileBook(romName, book)
        }
    }

    /** 帳簿を読み、途中の切り替えがあれば直してから返す */
    private fun loadSaveProfileBook(romName: String): SaveProfileBook {
        recoverSaveProfileSwitch(romName)
        return readSaveProfileBook(romName)
    }

    /** プロファイルの一覧（作った順） */
    fun saveProfiles(romName: String): List<SaveProfile> = loadSaveProfileBook(romName).entries

    /** 今使っているプロファイル（プロファイルを使っていないときは null） */
    fun activeSaveProfile(romName: String): SaveProfile? {
        val book = loadSaveProfileBook(romName)
        return book.entries.firstOrNull { it.id == book.active }
    }

    private fun cleanProfileName(name: String) =
        name.replace('\t', ' ').replace('\n', ' ').replace('\r', ' ').trim()

    private fun newProfileId(romName: String, book: SaveProfileBook): String {
        val base = SimpleDateFormat("yyyyMMdd_HHmmss", Locale.JAPAN).format(Date())
        var id = base
        var n = 2
        while (book.entries.any { it.id == id } || saveProfileFile(romName, id).exists()) { id = base + "_" + n; n++ }
        return id
    }

    /** ファイルを一時ファイル経由で写す（途中で止まっても、写し先が半端な中身にならない） */
    private fun copySaveAtomic(from: File, to: File) {
        to.parentFile?.mkdirs()
        val tmp = File(to.path + ".mgbatmp")
        from.copyTo(tmp, overwrite = true)
        // 写しが元の長さと違う（書き込み途中で止まった等）ときは差し替えず、呼び出し側の失敗にする
        if (tmp.length() != from.length()) { tmp.delete(); throw java.io.IOException("copySaveAtomic: length mismatch") }
        if (!tmp.renameTo(to)) { tmp.copyTo(to, overwrite = true); tmp.delete() }
    }

    /**
     * プロファイルを作る。fromCurrent のときは今のセーブを写し、そのプロファイルが使用中になる
     * （今のセーブが、そのままそのプロファイルとして続く）。空で作ったものは使用中にはならない。
     * 今のセーブが無いのに fromCurrent のときは作らず null
     */
    fun createSaveProfile(romName: String, name: String, fromCurrent: Boolean): SaveProfile? {
        val clean = cleanProfileName(name)
        if (clean.isEmpty()) return null
        val live = saveFile(romName)
        if (fromCurrent && (!live.exists() || live.length() == 0L)) return null
        val book = loadSaveProfileBook(romName)
        val id = newProfileId(romName, book)
        val file = saveProfileFile(romName, id)
        if (fromCurrent) {
            val ok = runCatching { copySaveAtomic(live, file); true }.getOrDefault(false)
            if (!ok) return null
        }
        val profile = SaveProfile(id, clean, file)
        book.entries += profile
        if (fromCurrent) book.active = id
        writeSaveProfileBook(romName, book)
        return profile
    }

    /** プロファイルの名前を変える（帳簿だけの変更で、セーブの中身には触らない） */
    fun renameSaveProfile(romName: String, id: String, name: String): Boolean {
        val clean = cleanProfileName(name)
        if (clean.isEmpty()) return false
        val book = loadSaveProfileBook(romName)
        val i = book.entries.indexOfFirst { it.id == id }
        if (i < 0) return false
        book.entries[i] = book.entries[i].copy(name = clean)
        writeSaveProfileBook(romName, book)
        return true
    }

    /**
     * プロファイルを消す。今使っているセーブ本体には一切触らない。
     * 使用中だったものを消すと、使用中なしになる（本体はそのまま残り、次に切り替えるときに自動で守られる）
     */
    fun deleteSaveProfile(romName: String, id: String) {
        val book = loadSaveProfileBook(romName)
        val removed = book.entries.firstOrNull { it.id == id } ?: return
        book.entries.remove(removed)
        if (book.active == id) book.active = null
        runCatching { removed.file.delete() }
        writeSaveProfileBook(romName, book)
    }

    /**
     * 使うプロファイルを切り替える。今のセーブは、必ず先に今のプロファイルへ書き戻すので、
     * 切り替えでセーブが消えることはない。使用中のプロファイルが無いのに中身のあるセーブがあるときは、
     * autoName の名前で自動的にプロファイルにして守ってから切り替える。
     * 途中で止まっても壊れないよう、帳簿に途中印（相）を残しながら進める（直し方は recoverSaveProfileSwitch）。
     * ゲームの実行中に呼んではいけない（実行中のゲームはセーブをメモリに持ち、終わるときに本体へ書き戻すため。
     * 画面側で実行中は止める）
     */
    fun switchSaveProfile(romName: String, targetId: String, autoName: String): Boolean {
        val book = loadSaveProfileBook(romName)
        val target = book.entries.firstOrNull { it.id == targetId } ?: return false
        if (book.active == targetId) return true
        val live = saveFile(romName)
        return runCatching {
            var activeId = book.active
            // 使用中が無いのに中身のあるセーブがあるなら、まず「最初に遊んでいたセーブデータ」の
            // 控えとして守る（控えが既にあるときは、今の既定のセーブで控えを新しくし直す）
            if (activeId == null && live.exists() && live.length() > 0) {
                copySaveAtomic(live, saveProfileFile(romName, ORIGINAL_SAVE_ID))
                if (book.entries.none { it.id == ORIGINAL_SAVE_ID }) {
                    book.entries.add(0, SaveProfile(ORIGINAL_SAVE_ID, cleanProfileName(autoName).ifEmpty { ORIGINAL_SAVE_ID }, saveProfileFile(romName, ORIGINAL_SAVE_ID)))
                }
                book.active = ORIGINAL_SAVE_ID
                activeId = ORIGINAL_SAVE_ID
                writeSaveProfileBook(romName, book) // この時点で「今のセーブ＝最初のセーブの控え」が確定する
            }
            // 相1: 途中印を立てる（この時点では本体も使用中も元のまま）
            book.pendingPhase = 1
            book.pendingTarget = targetId
            writeSaveProfileBook(romName, book)
            // 相2: 今のセーブを、今のプロファイルへ書き戻す（今のセーブが無ければ、相手側も空にする）
            if (activeId != null) {
                val slot = saveProfileFile(romName, activeId)
                if (live.exists() && live.length() > 0) copySaveAtomic(live, slot) else runCatching { slot.delete() }
            }
            book.pendingPhase = 2
            writeSaveProfileBook(romName, book)
            // 相3: 印を進めてから、本体を相手のセーブに入れ替える（空の相手なら本体を消す＝セーブなしで始める）
            book.pendingPhase = 3
            writeSaveProfileBook(romName, book)
            if (target.hasSave) {
                copySaveAtomic(target.file, live)
                // 本体の時刻を中身の時刻に合わせる（フォルダのセーブとの起動時の突き合わせで、
                // 写したての本体が「新しい」と誤られて、フォルダ側の新しいセーブを押しつぶさないため）
                runCatching { live.setLastModified(target.file.lastModified()) }
            } else runCatching { live.delete() }
            // 完了: 使用中を相手にして、途中印を消す
            book.active = targetId
            book.pendingPhase = 0
            book.pendingTarget = null
            writeSaveProfileBook(romName, book)
            true
        }.getOrDefault(false)
    }

    /** 「最初に遊んでいたセーブデータ」の控え（切り替えるときに自動で作られる。無ければ null） */
    fun originalSaveProfile(romName: String): SaveProfile? =
        loadSaveProfileBook(romName).entries.firstOrNull { it.id == ORIGINAL_SAVE_ID }

    /**
     * 「最初に遊んでいたセーブデータ」が選ばれているか。
     * プロファイルを使っていないとき（使用中なし）と、最初のセーブの控えが使用中のときが該当し、
     * どちらのときも読み書きは従来どおり（本体のセーブ＋フォルダ運用ならフォルダ側と突き合わせ）になる
     */
    fun isOriginalSaveSelected(romName: String): Boolean {
        val active = loadSaveProfileBook(romName).active
        return active == null || active == ORIGINAL_SAVE_ID
    }

    /** 選択中のセーブ（取り込んだセーブ・プロファイル）。最初のセーブが選ばれているときは null */
    fun selectedSaveProfile(romName: String): SaveProfile? {
        val book = loadSaveProfileBook(romName)
        val active = book.active ?: return null
        if (active == ORIGINAL_SAVE_ID) return null
        return book.entries.firstOrNull { it.id == active }
    }

    /**
     * 「最初に遊んでいたセーブデータ」に戻す。
     * 控えがあるときは通常の切り替え（switchSaveProfile）でその中身に戻す。
     * 控えが無いとき（プロファイルを作っただけで、まだ切り替えていない等）は、今のセーブを
     * 今のプロファイルへ書き戻してから使用中を外す。今のセーブ自体がそのまま既定のセーブに
     * 戻るので、どちらのセーブの中身も消えない。
     * ゲームの実行中に呼んではいけない（switchSaveProfile と同じ）
     */
    fun selectOriginalSave(romName: String, autoName: String): Boolean {
        val book = loadSaveProfileBook(romName)
        if (book.active == null || book.active == ORIGINAL_SAVE_ID) return true
        if (book.entries.any { it.id == ORIGINAL_SAVE_ID }) {
            return switchSaveProfile(romName, ORIGINAL_SAVE_ID, autoName)
        }
        val activeId = book.active ?: return true
        val live = saveFile(romName)
        return runCatching {
            // 今のセーブは今のプロファイルのものとして残し、本体は既定のセーブに戻す
            if (live.exists() && live.length() > 0) copySaveAtomic(live, saveProfileFile(romName, activeId))
            book.active = null
            writeSaveProfileBook(romName, book)
            true
        }.getOrDefault(false)
    }

    /**
     * 終了時の書き戻し先を、選択中のセーブだけへ向ける。
     * 選択中のプロファイルの控えへ今のセーブの中身を書く（ほかのセーブには一切触らない）。
     * 最初のセーブが選ばれているときは何もしない（従来どおり、本体とフォルダ側が書き戻し先）
     */
    fun writeSelectedSaveData(romName: String, data: ByteArray?): Boolean {
        if (data == null || data.isEmpty()) return false
        val profile = selectedSaveProfile(romName) ?: return false
        return runCatching {
            val target = profile.file
            target.parentFile?.mkdirs()
            val tmp = File(target.path + ".mgbatmp")
            tmp.writeBytes(data)
            if (!tmp.renameTo(target)) { tmp.copyTo(target, overwrite = true); tmp.delete() }
            true
        }.getOrDefault(false)
    }

    /**
     * ほかのエミュレーター・機器のセーブを読み込む（SaveConvert で mGBA の形にそろえる）。
     * 形をそろえたあと、そのゲームのセーブの仕組みに合った大きさか確かめてから書く
     * （SaveSizeCheck。合わなければ書かずに失敗にする）。
     * GameShark・アクションリプレイのセーブは、ゲームの ROM と合わせて mGBA に読んでもらう。
     */
    fun importSave(romName: String, uri: Uri): Boolean {
        val data = convertImportedSave(romName, uri) ?: return false
        // 上書き前の控えが作れなかったら、上書きしない（控え無しで今のセーブを失わないため）
        if (!backupSave(romName)) return false
        // 本体へ直接上書きせず、一時ファイルへ書いて長さを確かめてから差し替える
        // （途中で失敗・強制終了しても、中途半端なファイルが本物として残らない）
        return runCatching {
            val target = saveFile(romName)
            target.parentFile?.mkdirs()
            val tmp = File(target.path + ".mgbatmp")
            tmp.writeBytes(data)
            if (tmp.length() != data.size.toLong()) { tmp.delete(); return@runCatching false }
            if (!tmp.renameTo(target)) { tmp.copyTo(target, overwrite = true); tmp.delete() }
            target.length() == data.size.toLong()
        }.getOrDefault(false)
    }

    /**
     * 選ばれたセーブファイルを読み、mGBA の形にそろえ、大きさまで確かめた中身を返す。
     * importSave と importSaveAsProfile の共通部分（lastImportKind / lastImportSizeRejected の
     * 更新もここで行う）。失敗したら null
     */
    private fun convertImportedSave(romName: String, uri: Uri): ByteArray? {
        lastImportSizeRejected = false
        val name = displayName(uri)?.lowercase() ?: ""
        // 上限つきで読む（選ばれたファイルが巨大・読めないときに落ちないように。セーブとして十分すぎる上限）
        val raw = runCatching {
            context.contentResolver.openInputStream(uri)?.use { input ->
                val out = java.io.ByteArrayOutputStream()
                val buf = ByteArray(64 * 1024)
                var total = 0
                var bytes: ByteArray? = null
                while (true) {
                    val n = input.read(buf)
                    if (n < 0) { bytes = out.toByteArray(); break }
                    total += n
                    if (total > 32 * 1024 * 1024) break
                    out.write(buf, 0, n)
                }
                bytes
            }
        }.getOrNull() ?: return null
        val isGb = romName.substringAfterLast('.').lowercase() in setOf("gb", "gbc", "sgb", "cgb", "dmg")
        val r = SaveConvert.convert(name, raw, isGb)
        var data = r.data
        if (r.kind == SaveConvert.Kind.SHARKPORT || r.kind == SaveConvert.Kind.GSV) {
            if (isGb) return null
            val entry = listRoms().firstOrNull { it.name == romName } ?: return null
            val rom = prepareForLaunch(entry) ?: return null
            val tmpIn = File(context.cacheDir, "import_shark.bin")
            val tmpOut = File(context.cacheDir, "import_shark.sav")
            tmpIn.writeBytes(data)
            tmpOut.delete()
            val ok = NativeLib.convertSharkSave(rom.absolutePath, tmpIn.absolutePath, tmpOut.absolutePath)
            tmpIn.delete()
            if (!ok || !tmpOut.exists()) return null
            data = tmpOut.readBytes()
            tmpOut.delete()
        }
        if (!importSizeOk(romName, isGb, data.size)) {
            lastImportSizeRejected = true
            return null
        }
        lastImportKind = r.kind
        return data
    }

    /**
     * セーブファイルを、選択できるセーブ（プロファイル）として取り込む。
     * 本体のセーブには触らず、使用中の切り替えもしない（使うかどうかは「セーブデータを選択する」で決める）。
     * 名前は選ばれたファイルの名前（拡張子を除く）を使う。作れたらそのプロファイルを返す
     */
    fun importSaveAsProfile(romName: String, uri: Uri): SaveProfile? {
        val data = convertImportedSave(romName, uri) ?: return null
        val base = displayName(uri)?.substringBeforeLast('.')?.trim().orEmpty()
        val book = loadSaveProfileBook(romName)
        val id = newProfileId(romName, book)
        val file = saveProfileFile(romName, id)
        val ok = runCatching {
            file.parentFile?.mkdirs()
            val tmp = File(file.path + ".mgbatmp")
            tmp.writeBytes(data)
            if (!tmp.renameTo(file)) { tmp.copyTo(file, overwrite = true); tmp.delete() }
            true
        }.getOrDefault(false)
        if (!ok) return null
        val profile = SaveProfile(id, cleanProfileName(base).ifEmpty { id }, file)
        book.entries += profile
        writeSaveProfileBook(romName, book)
        return profile
    }

    /**
     * 取り込むセーブの大きさが、そのゲームに合っているか（SaveSizeCheck への橋渡し）。
     * GB・GBC は ROM ヘッダー（種別 0x147・RAM 0x149）から、GBA はゲームごとの設定の
     * セーブの種類から期待する大きさを求める。ヘッダーが読めないときは候補全体で確かめる。
     */
    private fun importSizeOk(romName: String, isGb: Boolean, size: Int): Boolean {
        val existing = saveFile(romName).let { if (it.exists()) it.length().toInt() else 0 }
        if (isGb) {
            val entry = listRoms().firstOrNull { it.name == romName }
            val h = entry?.let { headerBytes(it) }
            if (h == null || h.size < 0x14A) return SaveSizeCheck.accepts(size, SaveSizeCheck.GB_FALLBACK_SIZES, existing)
            val expected = SaveSizeCheck.gbExpectedSizes(h[0x147].toInt() and 0xFF, h[0x149].toInt() and 0xFF)
            return SaveSizeCheck.accepts(size, expected, existing)
        }
        val saveType = runCatching { GameConfig.gamePrefs(context, this, romName).getString("saveType", "-1") }.getOrNull()
        return SaveSizeCheck.accepts(size, SaveSizeCheck.gbaExpectedSizes(saveType), existing)
    }

    /**
     * このゲームのセーブがない（または空っぽ）とき、ほかのエミュレーター（RetroArch・My Boy! など）のセーブを取り込む。
     * 取り込んだらそのファイル名を返す
     */
    fun autoImportSave(romName: String): String? {
        // 端末側の鍵の下で取り込む（F-503）：同期の受け取りと同時に走ると、
        // 受けたばかりの版を取り込み対象と誤ったり、取り込んだ版を同期が
        // 古い版で戻したりする奪い合いになるため。鍵は再入可能なので、
        // 呼び出し側が既に取っている場合もそのまま通る。
        // 起動時の主スレッドから呼ばれるため、同期の実行全体を包む鍵
        // （SyncLock.lock、ネットワーク待ちを含む）は取らない（2026-12-28）
        SyncLock.localLock.lock()
        try {
            if (!OtherSaves.enabled(context)) return null
            val local = saveFile(romName)
            if (local.exists() && local.length() > 0 && !SaveConvert.looksEmpty(local.readBytes())) return null
            val found = OtherSaves.find(context, runCatching { prefs.getString("folderSaves", null) }.getOrNull(), romName) ?: return null
            return if (runCatching { importSave(romName, found.uri) }.getOrDefault(false)) found.name else null
        } finally {
            SyncLock.localLock.unlock()
        }
    }

    /** 最後に読み込んだセーブの形（知らせる用） */
    var lastImportKind: SaveConvert.Kind = SaveConvert.Kind.RAW

    /** 最後の取り込みが「大きさが合わない」で止まったか（知らせる用） */
    var lastImportSizeRejected: Boolean = false

    /** 電池セーブが空・壊れているように見えて、中身のあるバックアップがあれば、いちばん新しいものを返す */
    fun brokenSaveBackup(romName: String): File? {
        val save = saveFile(romName)
        if (!save.exists()) return null
        val data = runCatching { save.readBytes() }.getOrNull() ?: return null
        if (!SaveConvert.looksEmpty(data)) return null
        return backups(romName).firstOrNull { b -> runCatching { !SaveConvert.looksEmpty(b.readBytes()) }.getOrDefault(false) }
    }

    fun exportSave(romName: String, uri: Uri): Boolean {
        val save = saveFile(romName)
        if (!save.exists()) return false
        context.contentResolver.openOutputStream(uri, "w")?.use { out -> save.inputStream().use { it.copyTo(out) } } ?: return false
        return true
    }

    // ---------- 小物 ----------

    fun displayName(uri: Uri): String? {
        if (Folders.isFile(uri)) return Folders.fileName(context, uri)
        runCatching {
            context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { c ->
                if (c.moveToFirst()) {
                    val i = c.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                    if (i >= 0) return c.getString(i)
                }
            }
        }
        return uri.lastPathSegment?.substringAfterLast('/')
    }

    private fun romType(input: InputStream): String? {
        val head = ByteArray(0x150)
        var read = 0
        while (read < head.size) {
            val n = input.read(head, read, head.size - read)
            if (n <= 0) break
            read += n
        }
        if (read >= 0xB3 && (head[3].toInt() and 0xFF) == 0xEA && (head[0xB2].toInt() and 0xFF) == 0x96) return "gba"
        // GB の任天堂ロゴの先頭
        if (read >= 0x108 && (head[0x104].toInt() and 0xFF) == 0xCE && (head[0x105].toInt() and 0xFF) == 0xED) {
            return if (read > 0x143 && (head[0x143].toInt() and 0x80) != 0) "gbc" else "gb"
        }
        return null
    }

    private fun sanitize(name: String) = name.replace(Regex("[\\\\/:*?\"<>|]"), "_")

    private fun uniqueFile(dir: File, name: String): File {
        var f = File(dir, name)
        if (!f.exists()) return f
        val base = name.substringBeforeLast('.')
        val ext = name.substringAfterLast('.', "")
        var i = 2
        while (f.exists()) {
            f = File(dir, "$base ($i)" + if (ext.isNotEmpty()) ".$ext" else "")
            i++
        }
        return f
    }

    companion object {
        /** pday: の掃除を最後に行ったときの境界キー（プロセス内だけの控え） */
        @Volatile private var lastPdayPruneCutoff: String? = null

        /**
         * フォルダ側の控え（folderScan・folderPatches・folderSaves）を、調べ直し以外の
         * 経路（ファイル名の変更）が書き換えた回数（プロセス内だけの控え）。
         * 調べ直し（scanRomFolder）が歩き始める前と歩き終えた後で比べて、
         * 間に変更が割り込んだかどうかを見分けるために使う
         */
        @Volatile var folderRecordsVersion: Int = 0
            private set

        /** ファイル名の変更でフォルダ側の控えを書き換えたときに呼ぶ（調べ直し側への割り込みの知らせ） */
        fun noteFolderRecordsChanged() {
            folderRecordsVersion++
        }

        val ROM_EXTS = setOf("gba", "agb", "gb", "gbc", "cgb", "sgb", "dmg", "mb")
        val PATCH_EXTS = PatchEngine.EXTS

        /** パッチ取り込みの上限（PatchEngine の MAX_SIZE と同じ物差し。正規のパッチは当て先 ROM と同じ程度までの大きさで、それを超えるものは正規の結果を生まない） */
        private const val MAX_PATCH_BYTES = 128L * 1024 * 1024

        /** ROM 取り込み（zip / gz 展開後）の上限（設定バックアップ復元と同じ 512MB の物差し。128MB の ROM でも収まる） */
        private const val MAX_IMPORT_BYTES = 512L * 1024 * 1024
        fun isRomName(name: String) = name.substringAfterLast('.', "").lowercase() in ROM_EXTS

        /**
         * ゲームの実体を特定する文字列（アプリ内の ROM はファイルの絶対パス、
         * フォルダの ROM は uri）。ファイル名（name）は、登録フォルダ内の
         * 別の場所に同名のファイルがあると別実体と重なるため、対象を
         * 引き直すときの鍵にはならない。棚から個別メニューへ渡すときなど、
         * 実体そのものを指す必要がある経路はこちらを使う。
         * どちらも無い項目（通常は無い）では名前に倒す
         */
        fun locatorOf(e: RomEntry): String = e.file?.absolutePath ?: e.uri?.toString() ?: e.name

        /**
         * 「最初に遊んでいたセーブデータ」の控えの id（プロファイルの帳簿の中で固定）。
         * 別のセーブへ切り替えるときに、今の既定のセーブはこの id の控えとして守られる。
         * 選択の扱いでは、使用中が無い（null）ときと、この id が使用中のときが、どちらも
         * 「最初のセーブが選ばれている」状態（従来どおりの読み書き）になる
         */
        const val ORIGINAL_SAVE_ID = "original"
    }
}

/** コピーせずに開いたフォルダの ROM（遊んでいる間だけ開いておく） */
object DirectRom {
    private var pfd: android.os.ParcelFileDescriptor? = null

    fun hold(p: android.os.ParcelFileDescriptor) {
        release()
        pfd = p
    }

    fun release() {
        runCatching { pfd?.close() }
        pfd = null
    }
}

/** プレイ時間の表示文字列（「12時間34分」「45分」「0分」）。単位は文字列リソース側で持つ */
object PlayTimeFormat {
    fun format(context: Context, ms: Long): String {
        val minutes = (ms / 60000L).toInt()
        val h = minutes / 60
        val m = minutes % 60
        return if (h > 0) context.getString(R.string.play_time_hm, h, m)
        else context.getString(R.string.play_time_m, m)
    }
}
