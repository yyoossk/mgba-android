package com.mgba.emulator

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.os.Looper
import org.json.JSONObject
import java.io.File
import java.io.InputStream
import java.net.HttpURLConnection
import java.net.URL
import java.util.concurrent.CompletableFuture

/**
 * 自前の画像置き場（GitHub の yyoossk/mgba-art-labels）から、ボックスアートとカートリッジのラベルを取る。
 * 既存の取得元（ラベルは geon → slot.、箱は libretro → slot.）に無い画像のための受け皿で、
 * そちらで見つからなかったときだけ使う（CartLabels.fetch / BoxArt.fetchNow の最後）。
 *
 * 置き場の構成：boxart / labels → original / custom / romhack → 地域（JPN・USA・EUR など）。
 * 索引は置き場の最上位の index_labels.json / index_boxart.json（週に 1 回取り直す）。
 *   ラベルの項目：r = 型番（AGB-xxxx 等。無ければ空）、g = 地域、t = 名前の照合に使う題名、
 *                 i = 画像の道（置き場の最上位から）、c = 種類（original / custom / romhack）、
 *                 a = 作者（分からなければ空。項目自体が無くても同じ）、
 *                 k = そのラベルと対になるカートリッジの色の id（CartColors の id。無ければ空）
 *   箱の項目：n = 名前の照合に使う名前、g = 地域、i = 画像の道、c = 種類、a = 作者
 *   どちらの索引にも crc の対応表（ROM の CRC32 → 配列の位置）がある。
 *
 * 照合の順番：
 *   1. CRC32（索引に登録があれば、ロムハックでもぴったり見分けられる）
 *   2. ラベルだけ：型番（ROM のヘッダーのゲームコードから。original の項目）
 *   3. 名前（ロムハック → original の順。ロムハックはヘッダーでは市販版と判別できないことが多いので名前で引く）
 * custom の項目：ラベルは CartLabels.fetch の最後（既存の取得元と original / romhack の後ろ）で試す。
 * 本来のラベル（geon 等）より優先しない（2026-12-19 ユーザー決定：geon のオリジナルを優先）。
 * 箱の custom は照合の仕組みだけ用意し、自動の取得には入れていない（fetchCustomBox は候補の確認と手動用）。
 *
 * 複数候補と選択：custom と romhack は、同じゲームに作者ごとの複数候補がありうる。
 * 個別設定の項目から候補（小さい画像と作者名）の一覧で選べ、選択はゲームごとに保存する
 * （SharedPreferences の repo_art、キーは種類と ROM の保存キー、値は画像の道）。
 * 以降の自動の取得は、その選択を使う。未選択なら索引の先頭の候補を使う。
 * original は従来どおり最初に当たったものを使う（選択の対象にしない）。
 *
 * 表示先の振り分け（確定事項）：選んだカスタムラベルはカートリッジメニューでのみ使う
 * （専用ファイル .labelrepo.png に保存し、CartMenuActivity.labelFor だけが読む。
 * ライブラリの行・ウィジェットは読まない）。選んだカスタムボックスアートは
 * カートリッジメニュー以外（ボックスメニュー・シンプルメニュー等）でのみ使う
 * （保存先は通常のボックスアートの場所で、カートリッジメニューはボックスアートを読まない）。
 * ボックスアートの custom は未選択のまま自動で当てない（2026-12-19 ユーザー決定）。自動の取得には入れていない。
 * 通信はブロッキングなので、必ず裏のスレッドから呼ぶこと。
 */
object RepoArt {
    private const val BASE = "https://raw.githubusercontent.com/yyoossk/mgba-art-labels/main/"
    private const val WEEK = 7L * 24 * 3600 * 1000

    /** 種類：市販（original）・自作（custom）・ロムハック（romhack）。author は作者（無ければ空）、
     * cart はそのラベルと対になるカートリッジの色の id（無ければ空） */
    private class Entry(val category: String, val region: String, val key: String, val name: String, val image: String, val author: String, val cart: String)

    /** 選ぶ画面に出す候補（custom / romhack の項目だけ） */
    class Candidate(val category: String, val author: String, val name: String, val image: String, val cart: String = "") {
        /** 画面に出す名前（作者があれば作者名、無ければ題名・名前） */
        val caption: String get() = author.ifEmpty { name }
    }

    private fun entryOf(c: Candidate) = Entry(c.category, "", "", c.name, c.image, c.author, c.cart)

    private class Index(val entries: List<Entry>, val byCrc: Map<String, Entry>)

    /**
     * 索引の状態（ラベル側・ボックス側で 1 つずつ）。
     * 取り直しは裏の糸で走らせ、この箱の鍵の中でだけ状態を触る。照合側（labels / boxarts）は
     * この鍵を短く取るだけで、索引の取得（読み取り 60 秒・最大 3 回）が終わるのを待たない
     * （従来は RepoArt 全体の @Synchronized の中で取り直していたため、取り直しの間は
     * 索引を使う全ての照合が後ろに並んで止まっていた）
     */
    private class IndexSlot(val cacheName: String, val remoteName: String, val arrayName: String, val isLabel: Boolean) {
        var index: Index? = null
        var checkedAt = 0L
        /** 取り直し中なら、その結果を待つための控え（手元に索引が無い呼び出しだけが待つ） */
        var refresh: CompletableFuture<Index?>? = null
    }

    private val labelSlot = IndexSlot("repo_index_labels.json", "index_labels.json", "labels", true)
    private val boxSlot = IndexSlot("repo_index_boxart.json", "index_boxart.json", "boxarts", false)

    /**
     * 索引の中身が変わった回数（新しい索引を取り込んだときと、写しを消したときに増える）。
     * MainActivity が、索引の取り直し後にロムハックの振り分けを判定し直すために使う
     */
    @Volatile private var epochCounter = 0L

    /** 索引の中身の世代（[epochCounter] の読み出し） */
    fun indexEpoch(): Long = epochCounter

    // ── 索引 ─────────────────────────────────────────────

    /** 索引の中身を解釈する（ラベルとボックスで項目のキーが違う） */
    private fun parseIndex(text: String, slot: IndexSlot): Index? = runCatching {
        val o = JSONObject(text)
        val arr = o.getJSONArray(slot.arrayName)
        val entries = ArrayList<Entry>(arr.length())
        // crc の表は元の配列の位置で引くため、壊れた要素を落としても位置がずれないよう元の位置に合わせた表も残す
        val aligned = ArrayList<Entry?>(arr.length())
        for (i in 0 until arr.length()) {
            // 要素ごとに守る：オブジェクトでない等の型違いの1件だけを落とし、索引全体は生かす
            val entry = runCatching {
                val j = arr.getJSONObject(i)
                if (slot.isLabel) Entry(j.optString("c"), j.optString("g"), j.optString("r"), j.optString("t"), j.optString("i"), j.optString("a"), j.optString("k"))
                    else Entry(j.optString("c"), j.optString("g"), "", j.optString("n"), j.optString("i"), j.optString("a"), "")
            }.getOrNull()
            aligned += entry
            if (entry != null) entries += entry
        }
        Index(entries, crcMap(o, aligned))
    }.getOrNull()

    /** 手元の写しを読む（鍵は取らない。解釈できなければ null） */
    private fun readCache(context: Context, slot: IndexSlot): Index? {
        val f = UserData.file(context, slot.cacheName)
        val text = runCatching { if (f.exists()) f.readText() else null }.getOrNull() ?: return null
        return parseIndex(text, slot)
    }

    /**
     * 索引の写しを一時ファイル経由で保存する。従来は写しそのものへ直接書いていたため、
     * 書いている途中でプロセスが落ちると写しが欠けたまま残り、次に読むときに索引が
     * 無い扱いになっていた（棚のプロセスが書きかけを読む可能性もあった）
     */
    private fun writeCacheAtomic(context: Context, slot: IndexSlot, bytes: ByteArray) {
        runCatching {
            val f = UserData.file(context, slot.cacheName)
            f.parentFile?.mkdirs()
            val tmp = File(f.path + ".repoart.tmp")
            tmp.writeBytes(bytes)
            if (!tmp.renameTo(f)) { f.delete(); tmp.renameTo(f) }
        }
    }

    /**
     * 取り直しが必要なら裏の糸で始める。取り直しの条件は従来どおり
     * （確認から 1 時間より前、かつ写しが無いか 1 週間より古い）。
     * メインスレッドでは始めない：通信は必ず NetworkOnMainThreadException で失敗するうえ、
     * 試す前に確認時刻を進めてしまうと、その後 1 時間は裏の呼び出しでも取り直せなくなる
     * （v1.0.43 の実機で、表示側の呼び出しがこの経路に入り裏の取得側まで止まった）。
     * ここでは手元の写しに任せ、取り直しは裏の呼び出しに任せる
     */
    private fun maybeRefresh(context: Context, slot: IndexSlot) {
        if (Looper.myLooper() == Looper.getMainLooper()) return
        synchronized(slot) {
            if (slot.refresh != null) return
            val now = System.currentTimeMillis()
            if (now - slot.checkedAt <= 3600 * 1000) return
            val f = UserData.file(context, slot.cacheName)
            if (f.exists() && now - f.lastModified() <= WEEK) return
            slot.refresh = CompletableFuture()
        }
        Thread { refreshIndex(context, slot) }.start()
    }

    /** 索引の取り直し（裏の糸で 1 回だけ走る）。終わったら、待っている呼び出しへ結果を渡す */
    private fun refreshIndex(context: Context, slot: IndexSlot) {
        val fut = synchronized(slot) { slot.refresh } ?: return
        var result: Index? = null
        try {
            // 確認時刻は試す前に進める（失敗しても、そのプロセスでは 1 時間取り直さない。従来どおり）
            synchronized(slot) { slot.checkedAt = System.currentTimeMillis() }
            // 相手のプロセス（棚 :cart3d）が先に取り直して写しを新しくしていたら、
            // それを使って取り直しを省く。索引の状態（checkedAt）はプロセスごとの
            // メモリにあるため、従来は同じ索引を 2 プロセスが別々にダウンロード
            // し得た。判断した時点の写しは古かった（または無かった）が、取り直しを
            // 始めるまでの間に相手が新しい写しを置いていたら、それが最新の索引
            var adopted: Index? = null
            val cacheFile = UserData.file(context, slot.cacheName)
            if (cacheFile.exists() && System.currentTimeMillis() - cacheFile.lastModified() <= WEEK) {
                adopted = readCache(context, slot)
                if (adopted != null) {
                    synchronized(slot) { slot.index = adopted }
                    epochCounter++
                }
            }
            val fetched = if (adopted != null) null else fetchIndex(BASE + slot.remoteName)
            val bytes = fetched?.bytes
            if (adopted != null) {
                result = adopted
            } else if (bytes == null) {
                // 取り直しに失敗した記録（失敗したまま古い写しや無い状態が続くと、ロムハックの
                // 振り分けが当たらずに終わるため、実機のログで失敗と分かるようにする）。
                // 理由（HTTP の応答コード、または例外の種類と内容）も残す：理由が無いと、
                // 取得元の問題か端末側の問題かが切り分けられないため
                runCatching { CrashLog.write(context, "romhack", "index download failed: remote=${slot.remoteName} reason=${fetched?.reason ?: "unknown"}") }
            } else {
                val text = String(bytes)
                val parsed = if (runCatching { JSONObject(text).length() > 0 }.getOrDefault(false)) parseIndex(text, slot) else null
                if (parsed != null) {
                    writeCacheAtomic(context, slot, bytes)
                    synchronized(slot) { slot.index = parsed }
                    epochCounter++
                    result = parsed
                } else {
                    // 落ちてきた中身が索引として読めなかった記録（失敗と同じ扱い）
                    runCatching { CrashLog.write(context, "romhack", "index download invalid: remote=${slot.remoteName} bytes=${bytes.size}") }
                }
            }
            if (result == null) {
                // 取り直せなかったときは手元の索引・写しで済ませる
                result = synchronized(slot) { slot.index } ?: readCache(context, slot)?.also { c ->
                    synchronized(slot) { if (slot.index == null) slot.index = c }
                }
            }
        } catch (t: Throwable) {
            result = synchronized(slot) { slot.index }
        } finally {
            synchronized(slot) { if (slot.refresh === fut) slot.refresh = null }
            fut.complete(result)
        }
    }

    /**
     * 索引を返す。解釈済みの索引が手元にあれば即座に返し（取り直しは裏で走らせる）、
     * 写しが読めればそれで済ませる。手元に何も無いときだけ、取り直しの完了を待って返す
     * （最初の表示で索引が要るため。メインスレッドでは待たずに null を返す）
     */
    private fun indexFor(context: Context, slot: IndexSlot): Index? {
        synchronized(slot) { slot.index }?.let { current ->
            maybeRefresh(context, slot)
            return current
        }
        readCache(context, slot)?.let { cached ->
            synchronized(slot) { if (slot.index == null) slot.index = cached }
            maybeRefresh(context, slot)
            return synchronized(slot) { slot.index } ?: cached
        }
        if (Looper.myLooper() == Looper.getMainLooper()) return null
        maybeRefresh(context, slot)
        val fut = synchronized(slot) { slot.refresh } ?: return readCache(context, slot)
        return runCatching { fut.get() }.getOrNull()
    }

    /**
     * 「1 回だけのリセット」をプロセス間でそろえるための共有記録（置き場所の実ファイル）。
     * リセットの判定に使う SharedPreferences はプロセスごとの写しのため、棚（:cart3d）側が
     * 古い写しで後からリセットを走らせると、本体が取り直した直後の索引ファイルを
     * 消してしまうことがあった。リセットの対象（[key]）と時刻を実ファイルに残し、
     * 最初に記録したプロセスの時刻を全プロセスで共有する。写しの削除は
     * [deleteCacheIfNotNewer] で、その時刻より新しい写し（＝リセット後に相手が
     * 取り直した写し）を消さない形にする
     */
    private fun claimSharedReset(context: Context, fileName: String, key: String): Long {
        fun read(): Long? = runCatching {
            val f = UserData.file(context, fileName)
            if (!f.exists()) return null
            val parts = f.readText().trim().split(' ')
            if (parts.size == 2 && parts[0] == key) parts[1].toLongOrNull() else null
        }.getOrNull()
        read()?.let { return it }
        val now = System.currentTimeMillis()
        runCatching {
            val f = UserData.file(context, fileName)
            f.parentFile?.mkdirs()
            val tmp = File(f.path + ".repoart.tmp")
            tmp.writeText("$key $now")
            if (!tmp.renameTo(f)) { f.delete(); tmp.renameTo(f) }
        }
        // ほぼ同時に相手も書いていた場合は、先に着いた記録の時刻にそろえる
        return read() ?: now
    }

    /** 索引の写しを消す（リセット時刻より新しい写しは、リセット後に取り直されたものなので消さない） */
    private fun deleteCacheIfNotNewer(context: Context, slot: IndexSlot, resetAt: Long) {
        runCatching {
            val f = UserData.file(context, slot.cacheName)
            if (!f.exists() || f.lastModified() <= resetAt) f.delete()
        }
    }

    /**
     * 索引の項目に k（ラベルとカートリッジの色の紐付け）が増える前の索引を手元に
     * 持っていると、週 1 回の取り直しまで紐付けが効かない（k の無い項目は色なしとして
     * 読まれる）。版の更新では索引は取り直されないため、紐付けの仕組みが入ったあとの
     * 最初の利用で 1 回だけ、手元の索引を捨てて取り直させる
     */
    private fun resetLabelIndexOnce(context: Context) {
        val p = choicePrefs(context)
        if (runCatching { p.getBoolean("indexResetK1", false) }.getOrDefault(false)) return
        p.edit().putBoolean("indexResetK1", true).apply()
        // プロセス間でそろえる（共有記録の時刻より新しい写しは消さない）
        val resetAt = claimSharedReset(context, "repo_index_reset_k1.txt", "k1")
        deleteCacheIfNotNewer(context, labelSlot, resetAt)
        synchronized(labelSlot) { labelSlot.index = null; labelSlot.checkedAt = 0L }
        epochCounter++
    }

    /** アプリ自身の版番号（索引の取り直しの判定用。取れなければ null） */
    private fun ownVersionCode(context: Context): Long? = runCatching {
        val info = context.packageManager.getPackageInfo(context.packageName, 0)
        if (android.os.Build.VERSION.SDK_INT >= 28) info.longVersionCode
        else @Suppress("DEPRECATION") info.versionCode.toLong()
    }.getOrNull()

    /**
     * アプリの版が前回から変わっていたら、索引の写し（ラベル・ボックスとも）を捨てて
     * 取り直させる。索引は週 1 回しか取り直さないため、版を上げても端末の写しが古いままだと、
     * 置き場へ後から足した項目（ロムハックのラベル等）が実機でいつまでも当たらなかった
     * （コンパニオンの索引には同じ仕組みの resetCachesOnVersionChange があるが、
     * こちらの索引には無かった）。判定は版ごとに 1 回だけ（記録が今の版と一致すれば素通り）。
     * 初回（記録が無い）でも写しは消す：この仕組みが入る前から端末に残っていた写しが
     * あると、記録だけして終わる作りでは、その写しが次の版変更まで残り続けてしまう
     * （v1.0.37 が初回に当たった端末で、ソウルフレイムのラベルが当たらなかった原因）。
     * 本当の初回（入れた直後）は写し自体が無いので、消す処理は空振りで害は無い
     */
    private fun resetIndexesOnVersionChange(context: Context) {
        val cur = ownVersionCode(context) ?: return
        val p = choicePrefs(context)
        val prev = runCatching { p.getLong("indexVersionCode", -1L) }.getOrDefault(-1L)
        if (prev == cur) return
        p.edit().putLong("indexVersionCode", cur).apply()
        // プロセス間でそろえる: 版ごとのリセット時刻を共有記録に残し、その時刻より
        // 新しい写し（相手のプロセスがこの版で取り直した直後の写し）は消さない
        val resetAt = claimSharedReset(context, "repo_index_reset.txt", cur.toString())
        deleteCacheIfNotNewer(context, labelSlot, resetAt)
        deleteCacheIfNotNewer(context, boxSlot, resetAt)
        synchronized(labelSlot) { labelSlot.index = null; labelSlot.checkedAt = 0L }
        synchronized(boxSlot) { boxSlot.index = null; boxSlot.checkedAt = 0L }
        epochCounter++
    }

    private fun labels(context: Context): Index? {
        resetLabelIndexOnce(context)
        resetIndexesOnVersionChange(context)
        return indexFor(context, labelSlot)
    }

    private fun boxarts(context: Context): Index? {
        resetIndexesOnVersionChange(context)
        return indexFor(context, boxSlot)
    }

    private fun crcMap(o: JSONObject, entries: List<Entry?>): Map<String, Entry> {
        val byCrc = HashMap<String, Entry>()
        o.optJSONObject("crc")?.let { c ->
            val it = c.keys()
            while (it.hasNext()) { val k = it.next(); entries.getOrNull(c.optInt(k, -1))?.let { e -> byCrc[k.uppercase()] = e } }
        }
        return byCrc
    }

    // ── 照合 ─────────────────────────────────────────────

    /**
     * 名前の照合用の形：括弧書きを外し、空白と記号を除き、英字は小文字にする。
     * geon の索引の norm と違い、日本語の文字は残す（日本語の名前のロムハックを名前で引くため）
     */
    private fun norm(s: String): String = s.replace(Regex("\\([^)]*\\)|\\[[^\\]]*\\]"), " ")
        .replace("&", "and").lowercase()
        .filter { it.isLetterOrDigit() }

    /** ROM の先頭（ヘッダー）を読む */
    private fun header(context: Context, e: RomStore.RomEntry): ByteArray? = runCatching {
        val input: InputStream = e.file?.inputStream() ?: e.uri?.let { context.contentResolver.openInputStream(it) } ?: return null
        val head = ByteArray(0x150)
        input.use { var off = 0; while (off < head.size) { val n = it.read(head, off, head.size - off); if (n <= 0) break; off += n } }
        head
    }.getOrNull()

    private fun code(head: ByteArray, from: Int): String? {
        val s = String(head, from, 4, Charsets.US_ASCII)
        return if (s.all { it in 'A'..'Z' || it in '0'..'9' }) s else null
    }

    /** 型番の候補（AGB-xxxx / CGB-xxxx / DMG-xxxx）。ヘッダーから決められなければ空 */
    private fun releaseKeys(context: Context, e: RomStore.RomEntry, head: ByteArray?): List<String> {
        head ?: return emptyList()
        return if (Library.platformOf(RomStore(context), e) == 0) {
            code(head, 0xAC)?.let { listOf("AGB-$it") } ?: emptyList()
        } else {
            // 新しい GB・GBC のソフトはヘッダーにゲームコードがある（新しいメーカーコード 0x33 のとき）。
            // 索引の型番は CGB- と DMG- のどちらで載っているか分からないので両方見る
            head.takeIf { (it[0x14B].toInt() and 0xFF) == 0x33 }?.let { code(it, 0x13F) }
                ?.let { listOf("CGB-$it", "DMG-$it") } ?: emptyList()
        }
    }

    /** どの地域の項目を先に使うか（ファイル名の地域 → 日本のソフトか → 端末の言語） */
    private fun preferredRegion(context: Context, e: RomStore.RomEntry, name: String?): String? {
        when (SlotArt.regionOf(name) ?: SlotArt.regionOf(e.name)) {
            "jp" -> return "JPN"; "us" -> return "USA"; "eu" -> return "EUR"
            "de" -> return "NOE"; "fr" -> return "FAH"
        }
        if (RomIdent.isJapan(context, e) == true) return "JPN"
        if (context.resources.configuration.locales[0].language == "ja") return "JPN"
        return null
    }

    private fun pick(entries: List<Entry>, region: String?): Entry? =
        (if (region != null) entries.firstOrNull { it.region == region } else null) ?: entries.firstOrNull()

    /**
     * ロムハック項目との名前の当たり（正規化済みの登録名 t と、比べる名前 q）。
     * 登録名は「ポケットモンスター ソウルフレイム」のような正式な題名だが、端末のファイル名は
     * 「ソウルフレイム」のような、そのハック自体の短い題名になっていることがある。その形でも
     * 当たるよう、通常の照合（一致、またはファイル名が登録名を含む）に加えて、登録名が
     * ファイル名を含む逆向きも当たるものとする。逆向きはロムハック項目だけに使う
     * （市販・カスタムの項目では、短い名前が別のゲームに当たる危険があるため従来どおり見ない）。
     * 「ポケットモンスター」と「ポケモン」の表記違いも同一視する。
     * 地域は当たり外れには使わない（当たった項目の中での優先順位だけに使う。pick を見ること）。
     * ヘッダーが海外版のハックでも、名前が項目に当たれば地域に関係なく当たる
     */
    private fun hackNameHit(t: String, q: String): Boolean {
        if (t.length < 4 || q.length < 4) return false
        // 逆向き（登録名がファイル名を含む）は、ファイル名が5文字以上のときだけ使う。
        // 「ポケモン」のような総称の短いファイル名（4文字）が、複数のロムハック項目に
        // 当たってしまうのを防ぐため（「ソウルフレイム」6文字は従来どおり当たる）
        if (t == q || q.contains(t) || (q.length >= 5 && t.contains(q))) return true
        val t2 = t.replace("ポケットモンスター", "ポケモン")
        val q2 = q.replace("ポケットモンスター", "ポケモン")
        return t2 == q2 || q2.contains(t2) || (q2.length >= 5 && t2.contains(q2))
    }

    /** 名前を言葉に分ける（括弧書きを外し、英数字と日本語の連なりを1つの言葉とする） */
    private fun nameTokens(s: String): List<String> =
        s.replace(Regex("\\([^)]*\\)|\\[[^\\]]*\\]"), " ").lowercase()
            .split(Regex("[^\\p{L}\\p{N}]+")).filter { it.isNotEmpty() }

    /** 登録名の後ろに付いても、同じゲームとみなせる汎用の続き */
    private val NAME_SUFFIX_OK = setOf("version", "ver", "rev", "special", "edition", "dx", "plus")

    /**
     * 非ロムハックの名前の当たり（登録名 rawT と、比べる名前 rawQ。どちらも正規化前）。
     * 当たるのは、潰した形が完全に同じか、登録名の言葉の並びの後ろに汎用の続き
     * （Version など）だけが付いた形だけ。
     * 前は「比べる名前に登録名が含まれていれば当たる」という片方向の部分一致で、
     * 短い題名のゲームが長い題名の別のゲームに当たった（例：Dragon Quest が
     * Dragon Quest Monsters 2 に、Tetris が Tetris Attack に、DuckTales が
     * DuckTales 2 に）。部分一致そのものは当たりにしない
     */
    private fun nameHit(rawT: String, rawQ: String): Boolean {
        val t = norm(rawT)
        val q = norm(rawQ)
        if (t.length < 4 || q.length < 4) return false
        if (t == q) return true
        val tt = nameTokens(rawT)
        val qt = nameTokens(rawQ)
        if (tt.isEmpty() || qt.size <= tt.size) return false
        if (qt.subList(0, tt.size) != tt) return false
        return qt.drop(tt.size).all { it in NAME_SUFFIX_OK }
    }

    /**
     * 名前で照合する。
     * 非ロムハックは nameHit（完全一致か、汎用の続きだけが付いた形）。
     * 登録名のほうがファイル名を含む形（短いファイル名への部分一致）は、別物の名前に当たることがあるので見ない。
     * 短すぎる名前も誤爆するので見ない。
     * loose のとき（ロムハック項目の照合だけ）は hackNameHit の緩い当たりも使う
     */
    private fun byName(entries: List<Entry>, names: List<String>, region: String?, loose: Boolean = false): Entry? {
        for (n in names) {
            val q = norm(n)
            if (q.length < 4) continue
            val hits = entries.filter { e ->
                val t = norm(e.name)
                t.length >= 4 && (if (loose) hackNameHit(t, q) else nameHit(e.name, n))
            }
            if (hits.isNotEmpty()) return pick(hits, region)
        }
        return null
    }

    private fun findLabel(context: Context, e: RomStore.RomEntry, categories: List<String>): Entry? {
        val idx = labels(context) ?: return null
        // 見分け（datName）は 1 回だけ計算して、地域の判定と名前の照合で使い回す
        // （従来は同じ find の中で 2 回呼んでいた）
        val dn = BoxArt.datName(context, e)
        val region = preferredRegion(context, e, dn)
        // 1. CRC32（登録があれば、その ROM そのもの）
        RomIdent.crc(context, e)?.uppercase()?.let { c -> idx.byCrc[c]?.takeIf { it.category in categories }?.let { return it } }
        // 2. 型番（ヘッダーのゲームコードから）
        val head = header(context, e)
        for (k in releaseKeys(context, e, head)) {
            for (cat in categories) pick(idx.entries.filter { it.category == cat && it.key == k }, region)?.let { return it }
        }
        // 3. 名前（種類の順に。ロムハック項目だけは、短い題名でも当たる緩い照合も使う）
        val names = listOfNotNull(dn, e.nameWithoutExtension)
        for (cat in categories) byName(idx.entries.filter { it.category == cat }, names, region, loose = cat == "romhack")?.let { return it }
        // 4. 記録（名前変更で現在のファイル名が登録名に当たらなくなったゲーム。
        // 変更前の名前が当たっていた項目の同一性、または自動取得の出所の記録から辿る。
        // 記録の画像が今の索引のロムハック項目として実在するときだけ使う）
        if ("romhack" in categories) {
            identityImage(context, RomStore(context), e, "label")?.let { img ->
                idx.entries.firstOrNull { it.category == "romhack" && it.image == img }?.let { return it }
            }
        }
        return null
    }

    private fun findBox(context: Context, e: RomStore.RomEntry, categories: List<String>): Entry? {
        val idx = boxarts(context) ?: return null
        // 見分け（datName）は 1 回だけ計算して使い回す（findLabel と対）
        val dn = BoxArt.datName(context, e)
        val region = preferredRegion(context, e, dn)
        // 1. CRC32
        RomIdent.crc(context, e)?.uppercase()?.let { c -> idx.byCrc[c]?.takeIf { it.category in categories }?.let { return it } }
        // 2. 名前（種類の順に。ロムハック項目だけは、短い題名でも当たる緩い照合も使う）
        val names = listOfNotNull(dn, e.nameWithoutExtension)
        for (cat in categories) byName(idx.entries.filter { it.category == cat }, names, region, loose = cat == "romhack")?.let { return it }
        // 3. 記録（findLabel の 4 と対。記録の画像が今の索引のロムハック項目として
        // 実在するときだけ使う）
        if ("romhack" in categories) {
            identityImage(context, RomStore(context), e, "box")?.let { img ->
                idx.entries.firstOrNull { it.category == "romhack" && it.image == img }?.let { return it }
            }
        }
        return null
    }

    // ── 複数候補（custom / romhack）と選択 ──────────────────

    /**
     * そのゲームに合う項目を全部集める（findLabel と同じ当たりの付け方で、当たったものを全部）。
     * 並びは、種類の順（引数���並び。自動の取得で試す順）に大分けし、その中では当たりの強さ
     * （CRC → 型番 → 名前）、最後に索引の並び。
     * CRC で当たった項目と同じ型番の項目も同じゲームの候補に入れる（作者違い・ダンプ違い）
     */
    private fun collectLabels(context: Context, e: RomStore.RomEntry, categories: List<String>): List<Entry> {
        val idx = labels(context) ?: return emptyList()
        val out = ArrayList<Entry>()
        val seen = HashSet<String>()
        fun add(en: Entry?) {
            if (en != null && en.category in categories && seen.add(en.image)) out += en
        }
        // 1. CRC32
        val crcHit = RomIdent.crc(context, e)?.uppercase()?.let { idx.byCrc[it] }
        add(crcHit)
        // 2. 型番（ヘッダーのゲームコードと、CRC で当たった項目の型番）
        val keys = releaseKeys(context, e, header(context, e)).toMutableList()
        crcHit?.key?.takeIf { it.isNotEmpty() && it !in keys }?.let { keys += it }
        for (k in keys) for (en in idx.entries) if (en.key == k) add(en)
        // 3. 名前（ロムハック項目だけは、短い題名でも当たる緩い照合も使う。findLabel と同じ当たり方）
        val names = listOfNotNull(BoxArt.datName(context, e), e.nameWithoutExtension)
        for (n in names) {
            val q = norm(n)
            if (q.length < 4) continue
            for (en in idx.entries) {
                val t = norm(en.name)
                if (t.length >= 4 && (if (en.category == "romhack") hackNameHit(t, q) else nameHit(en.name, n))) add(en)
            }
        }
        // 種類の順（引数の並び）に並べ直す（並べ替えは安定なので、種類の中の順は崩れない）
        return out.sortedBy { categories.indexOf(it.category) }
    }

    /** ボックスアート版（CRC → 名前） */
    private fun collectBox(context: Context, e: RomStore.RomEntry, categories: List<String>): List<Entry> {
        val idx = boxarts(context) ?: return emptyList()
        val out = ArrayList<Entry>()
        val seen = HashSet<String>()
        fun add(en: Entry?) {
            if (en != null && en.category in categories && seen.add(en.image)) out += en
        }
        RomIdent.crc(context, e)?.uppercase()?.let { add(idx.byCrc[it]) }
        val names = listOfNotNull(BoxArt.datName(context, e), e.nameWithoutExtension)
        for (n in names) {
            val q = norm(n)
            if (q.length < 4) continue
            for (en in idx.entries) {
                val t = norm(en.name)
                if (t.length >= 4 && (if (en.category == "romhack") hackNameHit(t, q) else nameHit(en.name, n))) add(en)
            }
        }
        return out.sortedBy { categories.indexOf(it.category) }
    }

    /** ラベルの候補（romhack → custom の順。選ぶ画面用。裏のスレッドで呼ぶ） */
    fun labelCandidates(context: Context, e: RomStore.RomEntry): List<Candidate> =
        collectLabels(context, e, listOf("romhack", "custom")).map { Candidate(it.category, it.author, it.name, it.image, it.cart) }

    /** ボックスアートの候補（romhack → custom の順。選ぶ画面用。裏のスレッドで呼ぶ） */
    fun boxCandidates(context: Context, e: RomStore.RomEntry): List<Candidate> =
        collectBox(context, e, listOf("romhack", "custom")).map { Candidate(it.category, it.author, it.name, it.image) }

    // ── 選択の保存（ゲームごと） ────────────────────────────

    private fun choicePrefs(context: Context) = context.getSharedPreferences("repo_art", Context.MODE_PRIVATE)

    /** 選択のキー（kind は "label" か "box"） */
    private fun choiceKey(store: RomStore, e: RomStore.RomEntry, kind: String) = kind + ":" + store.saveKey(e.name)

    /** 保存してある選択（画像の道）。無ければ null */
    private fun chosenImage(context: Context, store: RomStore, e: RomStore.RomEntry, kind: String): String? =
        runCatching { choicePrefs(context).getString(choiceKey(store, e, kind), null) }.getOrNull()

    private fun setChoice(context: Context, store: RomStore, e: RomStore.RomEntry, kind: String, image: String) {
        choicePrefs(context).edit().putString(choiceKey(store, e, kind), image).apply()
    }

    /** 候補の中から、保存してある選択があればそれを、無ければ先頭を使う */
    private fun chosenOrFirst(cands: List<Entry>, chosen: String?): Entry? =
        (if (chosen != null) cands.firstOrNull { it.image == chosen } else null) ?: cands.firstOrNull()

    /** 候補の画像を、選ぶ画面に出すための PNG ファイルに用意する（裏のスレッドで呼ぶ） */
    fun candidateThumb(cand: Candidate, out: File): Boolean = fetchImage(entryOf(cand), out)

    /**
     * 個別設定で選んだ置き場のラベルの保存先（カートリッジメニューだけが使う。
     * ライブラリの行やウィジェットは読まないので、カスタムラベルはカートリッジ表示にだけ出る）
     */
    fun choiceLabelFile(store: RomStore, romName: String): File =
        File(store.thumbFile(romName).parentFile, store.saveKey(romName) + ".labelrepo.png")

    /**
     * 選んだ置き場のラベルがあるか。ファイルがあるだけでは足りず、選択の記録
     * （SharedPreferences の "label:<保存キー>"）も残っているときだけ「選んだラベル」
     * として扱う。記録は端末側にあって再インストール等で消える一方、ファイルは
     * 共有の置き場所に残るため、記録の無いファイルだけが残った状態では、実際には
     * 選ばれていないラベルが自動の取得（ロムハック優先の分岐を含む）を止め続けていた
     */
    fun hasChoiceLabel(context: Context, store: RomStore, romName: String): Boolean =
        choiceLabelFile(store, romName).exists() &&
            !freshChoiceString(context, "label:" + store.saveKey(romName)).isNullOrEmpty()

    /** 保存してある選択を消す（kind は "label" か "box"） */
    fun clearChoice(context: Context, store: RomStore, e: RomStore.RomEntry, kind: String) {
        choicePrefs(context).edit().remove(choiceKey(store, e, kind)).apply()
    }

    // ── 「自分で選んだラベル」（.labeluser.png）の出所の記録 ──────────
    //
    // .labeluser.png には、ユーザーが意図して付けた分（候補から選ぶ・URL 指定・
    // 画像から選ぶ）と、「ラベルを取ってくる」で geon の候補が1つだけのときに
    // 確認なしでそのまま付けた分（自動保存）が混ざっている。後者では、元のゲームの
    // ラベル（GBA のハックロムでは geon がゲームコードで元のゲームのものを返す）が
    // 「自分で選んだラベル」として表示で最優先になり続け、置き場の専用ラベルが
    // 取れていても表示が切り替わらなかった（ポケットモンスター ソウルフレイム）。
    // 出所を記録して区別し、自動保存の分は「選んだラベル」として扱わない。
    // キーは他の記録と同じ形（"<種類>:<保存キー>"）で、renameChoices が付け替える

    /** 出所の記録のキー（値は "auto"＝候補1つの自動保存、"user"＝意図した選択） */
    private fun labelOriginKey(store: RomStore, romName: String) = "labelorigin:" + store.saveKey(romName)

    /** 「自分で選んだラベル」の出所を記録する（付けた経路から呼ぶ。裏のスレッドで呼ぶ） */
    fun markLabelOrigin(context: Context, store: RomStore, romName: String, auto: Boolean) {
        choicePrefs(context).edit().putString(labelOriginKey(store, romName), if (auto) "auto" else "user").apply()
    }

    /** 「自分で選んだラベル」の出所（"auto" / "user" / 記録が無ければ null） */
    fun labelOrigin(context: Context, store: RomStore, romName: String): String? =
        runCatching { choicePrefs(context).getString(labelOriginKey(store, romName), null) }.getOrNull()

    /** 候補1つの自動保存で付けた「自分で選んだラベル」か（表示では選んだラベルとして扱わない）。
     * 表示の判定なので、別プロセスの古さ対策として読み直した値で見る（freshChoiceString） */
    fun isAutoPickedLabel(context: Context, store: RomStore, romName: String): Boolean =
        freshChoiceString(context, labelOriginKey(store, romName)) == "auto"

    // ── 記録の読み直し（別プロセスの古さ対策） ──────────────────────
    //
    // repo_art は MODE_PRIVATE の通常の SharedPreferences で、プロセスごとに
    // 読み込んで保持される。カートリッジメニュー（棚）は :cart3d プロセスで動き、
    // 本体プロセスが書いた新しい記録（labelorigin: / label: / labelcart: 等）を
    // 保持した古い値のまま判定し続け、ファイルが残る形の変更（出所の記録だけが
    // 変わる場合）では表示の切替が妨げられる（CartMenuActivity.freshGlobalString
    // と同じ問題で、あちらは全体設定用）。表示の判定に使う読み取りは、保存
    // ファイルを直接読んで、ファイルにキーがあればその値を正とする。ファイルに
    // キーが無い場合だけ保持している値に倒す（本体プロセスで書いた直後は
    // ファイルへの反映が遅れるため）。消去の判定（clearAutoSavedUserLabel）は
    // 従来どおり保持している値で見る（書き手のプロセス側の判定のため）

    @Volatile private var freshCacheStamp = ""
    @Volatile private var freshCache: Map<String, String> = emptyMap()

    /** 保存ファイル（repo_art.xml）の中身を、更新時刻と大きさが変わったときだけ読み直して返す */
    private fun freshChoiceFile(context: Context): Map<String, String> {
        val f = File(context.applicationInfo.dataDir, "shared_prefs/repo_art.xml")
        if (!f.exists()) return emptyMap()
        val stamp = f.lastModified().toString() + ":" + f.length()
        if (stamp == freshCacheStamp) return freshCache
        val map = HashMap<String, String>()
        val ok = runCatching {
            val parser = android.util.Xml.newPullParser()
            f.inputStream().use { input ->
                parser.setInput(input, "utf-8")
                var event = parser.eventType
                while (event != org.xmlpull.v1.XmlPullParser.END_DOCUMENT) {
                    if (event == org.xmlpull.v1.XmlPullParser.START_TAG && parser.name == "string") {
                        val name = parser.getAttributeValue(null, "name")
                        val value = parser.nextText()
                        if (name != null) map[name] = value ?: ""
                    }
                    event = parser.next()
                }
            }
        }.isSuccess
        if (ok) synchronized(this) { freshCache = map; freshCacheStamp = stamp }
        return map
    }

    /** 記録を読み直して返す（保存ファイルにキーがあればその値、無ければ保持している値） */
    private fun freshChoiceString(context: Context, key: String): String? {
        val fromFile = freshChoiceFile(context)
        if (fromFile.containsKey(key)) return fromFile[key]
        // 保持している値の型が違うと getString が投げるため、labelOrigin と同じく守る
        return runCatching { choicePrefs(context).getString(key, null) }.getOrNull()
    }

    /**
     * ファイル名の変更（RomRename）に合わせて、選択の記録のキー（"<kind>:<保存キー>"）を
     * 旧い保存キーから新しい保存キーへ付け替える（label: / box: / labelcart: の全て）
     */
    fun renameChoices(context: Context, oldKey: String, newKey: String) {
        if (oldKey == newKey) return
        val p = choicePrefs(context)
        val e = p.edit()
        var touched = false
        for (k in p.all.keys) {
            if (!k.endsWith(":" + oldKey)) continue
            val v = runCatching { p.getString(k, null) }.getOrNull() ?: continue
            e.remove(k)
            e.putString(k.removeSuffix(oldKey) + newKey, v)
            touched = true
        }
        if (touched) e.apply()
    }

    // ── ロムハック項目の同一性の記録（名前変更で照合が外れる件への対策） ──────────
    //
    // ロムハックのアートの振り分け・取り直しは、対象を「現在のファイル名が登録名に
    // 当たるか」で決めるため、名前を変更して登録名に当たらなくなったゲームは、
    // アートのファイルが付け替えられて存在することと合わせて二重に対象から外れ、
    // 付け替えられた元のゲームのアートが残り続けていた。
    // 名前変更の時点で、変更前の名前が当たっていた項目の同一性（画像の道）を新しい
    // 保存キー側に記録しておき、照合（findLabel / findBox の記録の段）と対象判定
    // （romhackLabelRecordHit / romhackBoxRecordHit）が、現在のファイル名に加えて
    // この記録でも当たるようにする。記録のキーは "labelid:" / "boxid:" + 保存キーで、
    // renameChoices が他の記録と同じく付け替えるため、続けて名前を変えても付いてくる

    /** 同一性の記録のキー（kind は "label" か "box"） */
    private fun identityKey(store: RomStore, e: RomStore.RomEntry, kind: String) =
        (if (kind == "label") "labelid:" else "boxid:") + store.saveKey(e.name)

    /**
     * 名前変更の成功後に、変更前の名前が当たっていたロムハック項目の同一性を
     * 新しい保存キー側へ記録する（RomRename から呼ぶ。当たっていなかった側は書かない）
     */
    fun recordRomhackIdentity(context: Context, newKey: String, labelImage: String?, boxImage: String?) {
        if (labelImage == null && boxImage == null) return
        val ed = choicePrefs(context).edit()
        if (labelImage != null) ed.putString("labelid:" + newKey, labelImage)
        if (boxImage != null) ed.putString("boxid:" + newKey, boxImage)
        ed.apply()
    }

    /**
     * そのゲームが当たるロムハック項目の同一性（画像の道）。
     * 名前変更のときに記録した同一性があればそれを使い、無ければ自動取得で置き場の
     * 項目を入れたときの出所の記録（ラベルは labelcart:、ボックスは autobox:）を使う。
     * 出所の記録は、この仕組みが入る前に名前変更で外れたゲームについても、変更前に
     * 正しく当たって取得できていた分は同一性として辿れる。
     * 自分で選んだボックス（autobox: が "user"）は同一性にしない
     * （ユーザーの選択を自動の対象判定の材料にしないため）
     */
    private fun identityImage(context: Context, store: RomStore, e: RomStore.RomEntry, kind: String): String? {
        runCatching { choicePrefs(context).getString(identityKey(store, e, kind), null) }.getOrNull()
            ?.takeIf { it.isNotEmpty() }?.let { return it }
        return if (kind == "label") autoLabelImage(context, store, e)
        else autoBoxRecord(context, store, e)?.takeIf { it.isNotEmpty() && it != "user" }
    }

    // ── ラベルとカートリッジの色の紐付け（索引の k） ──────────

    /** 自動のラベルの場所に置き場の項目を入れたときの記録のキー（値は画像の道） */
    private fun autoLabelKey(store: RomStore, e: RomStore.RomEntry) = "labelcart:" + store.saveKey(e.name)

    /**
     * 自動のラベルの場所（BoxArt.labelFile）へ置き場の項目を保存したときに、その項目を記録する。
     * 紐付けの色（k）の無い項目を入れたときは、前の記録が残らないよう消す
     */
    private fun recordAutoLabel(context: Context, store: RomStore, e: RomStore.RomEntry, entry: Entry) {
        val p = choicePrefs(context)
        if (entry.cart.isEmpty()) p.edit().remove(autoLabelKey(store, e)).apply()
        else p.edit().putString(autoLabelKey(store, e), entry.image).apply()
    }

    /**
     * 自動のラベルが置き場以外のもの（geon・slot.）になったときに、その印を残す（CartLabels.fetch から呼ぶ）。
     * 記録が「無い」ことと区別するため、消すのではなく空の値を入れる（下の移行用の予備判定が
     * geon 等のラベルに効いてしまわないように）
     */
    fun clearAutoLabel(context: Context, store: RomStore, e: RomStore.RomEntry) {
        choicePrefs(context).edit().putString(autoLabelKey(store, e), "").apply()
    }

    /** 自動のラベルの場所に記録されている置き場の項目の画像の道（記録が無い・置き場以外の印なら null） */
    fun autoLabelImage(context: Context, store: RomStore, e: RomStore.RomEntry): String? =
        runCatching { choicePrefs(context).getString(autoLabelKey(store, e), null) }.getOrNull()?.ifEmpty { null }

    // ── ボックスアートの自動取得の記録（ラベルの autoLabelKey と同じ仕組み） ──────────

    /** 自動のボックスアートの場所に置き場の項目を入れたときの記録のキー（値は画像の道。
     * 自分で選んだ画像のときは "user"、置き場以外のときは "" を入れる） */
    private fun autoBoxKey(store: RomStore, e: RomStore.RomEntry) = "autobox:" + store.saveKey(e.name)

    private fun recordAutoBox(context: Context, store: RomStore, e: RomStore.RomEntry, entry: Entry) {
        choicePrefs(context).edit().putString(autoBoxKey(store, e), entry.image).apply()
    }

    /** 自動のボックスアートが置き場以外のもの（libretro・slot.）になったときに、その印を残す */
    fun clearAutoBox(context: Context, store: RomStore, e: RomStore.RomEntry) {
        choicePrefs(context).edit().putString(autoBoxKey(store, e), "").apply()
    }

    /** 自分で選んだ画像をボックスアートにしたときに、その印を残す（自動の取り直しで消さないため） */
    fun markUserBox(context: Context, store: RomStore, romName: String) {
        choicePrefs(context).edit().putString("autobox:" + store.saveKey(romName), "user").apply()
    }

    /** 自動のボックスアートの記録（画像の道。"user" は自分で選んだ画像、"" は置き場以外、無ければ null） */
    fun autoBoxRecord(context: Context, store: RomStore, e: RomStore.RomEntry): String? =
        runCatching { choicePrefs(context).getString(autoBoxKey(store, e), null) }.getOrNull()

    /**
     * 保存キーに、自動取得の出所以外の記録があるか（ファイル単位の掃除用。
     * BoxArt.resetSlotBoxOnce が、消してはいけない箱を見分けるために使う）。
     * 出所の記録（置き場から取った自動分の画像の道・自分で選んだ印 "user"）か、
     * 置き場の候補から選んだ記録があれば true。
     * autobox: の空文字列は「置き場以外（libretro・slot.）で取れた」という印
     * （clearAutoBox の定義どおり）で、出所の記録には数えない
     */
    fun hasBoxProvenance(context: Context, key: String): Boolean {
        val p = choicePrefs(context)
        val auto = runCatching { p.getString("autobox:" + key, null) }.getOrNull()
        return !auto.isNullOrEmpty() || runCatching { p.getString("box:" + key, null) }.getOrNull() != null
    }

    /** 画像の道からラベルの項目を引く（索引に無ければ null） */
    private fun labelEntryByImage(context: Context, image: String): Entry? =
        labels(context)?.entries?.firstOrNull { it.image == image }

    /**
     * カートリッジメニューで表示されるラベル（labelFile）に紐付いたカートリッジの色の id。
     * 紐付けが効くのは、表示中のラベルが置き場の項目そのものであるときだけ：
     *   ・選んだラベル専用の場所（.labelrepo.png）→ 保存してある選択の項目の色
     *   ・自動のラベルの場所（.label.png）→ 取得時に記録した項目の色（索引で実在を確認してから）
     * 自分で用意した画像や、候補から手で選んだ geon のラベルには効かない。無ければ null
     */
    fun linkedCartColor(context: Context, store: RomStore, e: RomStore.RomEntry, labelFile: File?): String? {
        labelFile ?: return null
        val path = labelFile.absolutePath
        if (path == choiceLabelFile(store, e.name).absolutePath) {
            // 記録は読み直して見る（棚の別プロセスでは保持した値が古いことがある）
            val img = freshChoiceString(context, choiceKey(store, e, "label")) ?: return null
            return labelEntryByImage(context, img)?.cart?.ifEmpty { null }
        }
        if (path == BoxArt.labelFile(store, e.name).absolutePath) {
            val key = autoLabelKey(store, e)
            val rec = freshChoiceString(context, key)
            if (rec != null) {
                // 記録がある（空なら置き場以外のラベルという印）→ 記録の項目の色だけを使う
                val img = rec.ifEmpty { return null }
                return labelEntryByImage(context, img)?.cart?.ifEmpty { null }
            }
            // 記録が無いのは、紐付けの仕組みより前に取得したラベル。照合し直して、
            // 紐付けのある項目に当たるときだけその色を使う。今の登録（フルカラー版）は
            // ハックの ROM で、CRC もゲームコードも既存の取得元に無いため、その ROM の
            // 自動のラベルは置き場の項目でしかあり得ない。取得し直したときは上の記録と
            // geon・slot. の印が優先するので、ここは移行用の予備に限られる
            return findLabel(context, e, listOf("romhack", "original"))?.cart?.ifEmpty { null }
        }
        return null
    }

    /**
     * ラベルで選んだ候補を付ける（選択を保存し、選んだラベル専用の場所へ保存する。
     * カートリッジメニューの表示だけがこのファイルを使う）
     */
    fun applyLabelCandidate(context: Context, store: RomStore, e: RomStore.RomEntry, cand: Candidate): Boolean {
        setChoice(context, store, e, "label", cand.image)
        val ok = fetchImage(entryOf(cand), choiceLabelFile(store, e.name))
        if (ok) CartLabels.clearMiss(store, e.name)
        return ok
    }

    /** ボックスアートで選んだ候補を付ける（選択を保存し、ボックスアートとして保存する） */
    fun applyBoxCandidate(context: Context, store: RomStore, e: RomStore.RomEntry, cand: Candidate): Boolean {
        setChoice(context, store, e, "box", cand.image)
        val bytes = runCatching { download(BASE + cand.image, 20000) }.getOrNull() ?: return false
        return BoxArt.saveFetched(context, store, e, bytes)
    }

    /**
     * ラベルで選んだ候補を、用意済みのファイル（選ぶ画面用に candidateThumb で取った中身）
     * から付ける。candidateThumb の中身は fetchImage と同じ保存処理（savePng）を通っているため、
     * applyLabelCandidate のように取り直す必要は無い。選択の保存・印の消し方は同じ
     */
    fun applyLabelCandidateFile(context: Context, store: RomStore, e: RomStore.RomEntry, cand: Candidate, src: File): Boolean {
        setChoice(context, store, e, "label", cand.image)
        val out = choiceLabelFile(store, e.name)
        val ok = runCatching {
            out.parentFile?.mkdirs()
            val tmp = File(out.path + ".repoart.tmp")
            src.inputStream().use { input -> tmp.outputStream().use { output -> input.copyTo(output) } }
            if (!tmp.renameTo(out)) { out.delete(); tmp.renameTo(out) }
            out.exists()
        }.getOrDefault(false)
        if (ok) CartLabels.clearMiss(store, e.name)
        return ok
    }

    /**
     * ボックスアートで選んだ候補を、用意済みのファイル（選ぶ画面用に candidateThumb で
     * 取った中身）から付ける。candidateThumb の中身は保存処理（savePng）を通った PNG で、
     * 保存は applyBoxCandidate と同じ saveFetched に寄せるため、保存先・出所の記録・
     * 印の消し方は従来と同じ（従来は選んだ後に同じ画像をもう一度ダウンロードしていた）。
     * 置き場の画像が PNG でない形式だった場合は、従来は元のバイト列のまま保存されていた
     * のに対し、用意済みの中身（PNG に直したもの）が保存される。画像そのものは同じ
     */
    fun applyBoxCandidateFile(context: Context, store: RomStore, e: RomStore.RomEntry, cand: Candidate, src: File): Boolean {
        setChoice(context, store, e, "box", cand.image)
        val bytes = runCatching { src.readBytes() }.getOrNull() ?: return false
        return BoxArt.saveFetched(context, store, e, bytes)
    }

    // ── 取得 ─────────────────────────────────────────────

    /** ラベルを取ってきて保存する（既存の取得元の予備。裏のスレッドで呼ぶ）。取れたら true */
    fun fetchLabel(context: Context, store: RomStore, e: RomStore.RomEntry): Boolean {
        val out = BoxArt.labelFile(store, e.name)
        if (out.exists()) return true
        // 保存してある選択（romhack の候補）があれば、それを選んだラベル専用の場所へ入れる
        // （カートリッジメニューだけが使う。自動のラベルの場所には混ぜない）
        chosenImage(context, store, e, "label")?.let { img ->
            collectLabels(context, e, listOf("romhack")).firstOrNull { it.image == img }
                ?.let { return fetchImage(it, choiceLabelFile(store, e.name)) }
        }
        val entry = findLabel(context, e, listOf("romhack", "original")) ?: return false
        val ok = fetchImage(entry, out)
        if (ok) recordAutoLabel(context, store, e, entry)
        return ok
    }

    /** ボックスアートを取ってきて保存する（既存の取得元の予備。裏のスレッドで呼ぶ）。取れたら true */
    fun fetchBox(context: Context, store: RomStore, e: RomStore.RomEntry): Boolean {
        val out = BoxArt.file(store, e.name)
        if (out.exists()) return true
        // 保存してある選択（romhack の候補）があれば、それを先に使う
        chosenImage(context, store, e, "box")?.let { img ->
            collectBox(context, e, listOf("romhack")).firstOrNull { it.image == img }
                ?.let { en -> if (fetchImage(en, out)) { recordAutoBox(context, store, e, en); return true } }
        }
        val entry = findBox(context, e, listOf("romhack", "original")) ?: return false
        val ok = fetchImage(entry, out)
        if (ok) recordAutoBox(context, store, e, entry)
        return ok
    }

    /** custom のラベル（CartLabels.fetch の最後で試す。既存の取得元より先には使わない） */
    fun fetchCustomLabel(context: Context, store: RomStore, e: RomStore.RomEntry): Boolean {
        val out = BoxArt.labelFile(store, e.name)
        if (out.exists()) return true
        val cands = collectLabels(context, e, listOf("custom"))
        // 保存してある選択があれば、それを選んだラベル専用の場所へ入れる（カートリッジメニューだけが使う）
        chosenImage(context, store, e, "label")?.let { img ->
            cands.firstOrNull { it.image == img }?.let { return fetchImage(it, choiceLabelFile(store, e.name)) }
        }
        // 未選択のときは従来どおり（先頭の候補を自動のラベルの場所へ）
        val entry = cands.firstOrNull() ?: return false
        val ok = fetchImage(entry, out)
        if (ok) recordAutoLabel(context, store, e, entry)
        return ok
    }

    /** custom のボックスアート（自動の取得の順番には入れていない。候補の確認と手動用） */
    fun fetchCustomBox(context: Context, store: RomStore, e: RomStore.RomEntry): Boolean {
        val out = BoxArt.file(store, e.name)
        if (out.exists()) return true
        val entry = chosenOrFirst(collectBox(context, e, listOf("custom")), chosenImage(context, store, e, "box")) ?: return false
        val ok = fetchImage(entry, out)
        if (ok) recordAutoBox(context, store, e, entry)
        return ok
    }

    // ── ロムハックの項目を元のゲームより先に使う経路 ──────────────────
    //
    // GBA のハックロムは、ヘッダーのゲームコードが元のゲームのまま残る。そのため通常の順番では
    // ラベルは geon がゲームコードで、ボックスアートは RomIdent がゲームコードで見分けた
    // 元のゲームの名前で libretro が、それぞれ元のゲームの画像を返してしまい、後ろにある
    // 置き場のロムハックの項目には永遠に届かなかった（ポケットモンスター ソウルフレイムで確認）。
    // CRC で正規のダンプとぴったり合う ROM は従来通り元のゲームとして扱い（geon 優先の決定も不変）、
    // ぴったり合わない ROM だけ、置き場のロムハックの項目が名前で当たればそちらを先に使う。
    // 当てる名前は従来の照合と同じ（DAT の名前 → ファイル名）で、当たらなければ呼び出し側が
    // 従来の順番に進む。

    /** ロムハックのラベルの項目が当たれば、その画像の道（当たらなければ null） */
    fun romhackLabelImage(context: Context, e: RomStore.RomEntry): String? =
        findLabel(context, e, listOf("romhack"))?.image

    /** ロムハックのボックスアートの項目が当たれば、その画像の道（当たらなければ null） */
    fun romhackBoxImage(context: Context, e: RomStore.RomEntry): String? =
        findBox(context, e, listOf("romhack"))?.image

    /**
     * ロムハック項目がファイル名に当たるか（ラベル側。索引を読み、無ければ取り直してから見る）。
     * 自動取得の振り分け専用：既にアートがあるゲームでも、ロムハック項目に当たるものは
     * 取得側（CartLabels.fetch の先頭の分岐）に一度判定させないと、移行で消し損ねた側が
     * 元のゲームの画像のまま二度と直らないため。ファイル名だけで見る（CRC は読まない）ので軽い。
     * 索引を取り直すことがあるため、必ず裏のスレッドから呼ぶこと
     */
    fun romhackLabelNameHit(context: Context, fileName: String): Boolean {
        val q = norm(fileName)
        if (q.length < 4) return false
        val idx = labels(context) ?: return false
        val hit = idx.entries.any { it.category == "romhack" && hackNameHit(norm(it.name), q) }
        // 発火の記録（当たったときだけ。実機で振り分けが動いたかをログで確かめられるように）
        if (hit) runCatching { CrashLog.write(context, "romhack", "label triage hit: file=$fileName") }
        return hit
    }

    /** ロムハック項目がファイル名に当たるか（ボックスアート側。romhackLabelNameHit と対） */
    fun romhackBoxNameHit(context: Context, fileName: String): Boolean {
        val q = norm(fileName)
        if (q.length < 4) return false
        val idx = boxarts(context) ?: return false
        val hit = idx.entries.any { it.category == "romhack" && hackNameHit(norm(it.name), q) }
        // 発火の記録（当たったときだけ。romhackLabelNameHit と対）
        if (hit) runCatching { CrashLog.write(context, "romhack", "box triage hit: file=$fileName") }
        return hit
    }

    /**
     * ロムハック項目に、記録（名前変更で残した同一性、または自動取得の出所）で当たるか
     * （ラベル側。自動取得の振り分け専用で、romhackLabelNameHit と対）。
     * 名前が登録名に当たらなくなったゲームを対象に戻すための判定。
     * 記録はあるのに今の索引にその画像の項目が無い場合は、確実に特定できないため
     * 当たらないものとし、その旨を診断ログに残す（別のゲームの画像は取らない）。
     * 索引を読むため、必ず裏のスレッドから呼ぶこと
     */
    fun romhackLabelRecordHit(context: Context, store: RomStore, e: RomStore.RomEntry): Boolean {
        val img = identityImage(context, store, e, "label") ?: return false
        val idx = labels(context) ?: return false
        val entry = idx.entries.firstOrNull { it.image == img }
        if (entry == null) {
            // 記録の出所が索引から消えている（項目の削除・画像の道の変更）。
            // 別の項目へは落とさず、取得しないで記録だけ残す
            runCatching { CrashLog.write(context, "romhack", "label identity unresolved: game=${e.name} image=$img") }
            return false
        }
        if (entry.category != "romhack") return false
        // 発火の記録（記録で当たったことが分かる印を付ける。romhackLabelNameHit と対）
        runCatching { CrashLog.write(context, "romhack", "label triage hit (record): game=${e.name} image=$img") }
        return true
    }

    /** ロムハック項目に記録で当たるか（ボックスアート側。romhackLabelRecordHit と対） */
    fun romhackBoxRecordHit(context: Context, store: RomStore, e: RomStore.RomEntry): Boolean {
        val img = identityImage(context, store, e, "box") ?: return false
        val idx = boxarts(context) ?: return false
        val entry = idx.entries.firstOrNull { it.image == img }
        if (entry == null) {
            runCatching { CrashLog.write(context, "romhack", "box identity unresolved: game=${e.name} image=$img") }
            return false
        }
        if (entry.category != "romhack") return false
        // 発火の記録（記録で当たったことが分かる印を付ける。romhackBoxNameHit と対）
        runCatching { CrashLog.write(context, "romhack", "box triage hit (record): game=${e.name} image=$img") }
        return true
    }

    /** ラベルの索引が今読めるか（取得側が、分岐を見送った理由の切り分けに使う。裏のスレッドで呼ぶ） */
    fun labelIndexAvailable(context: Context): Boolean = labels(context) != null

    /**
     * ロムハックのラベルを自動のラベルの場所へ保存する（呼び出し側が順番を決める版。
     * fetchLabel と違い、既にあるファイルでは止まらない）。取れたら true
     */
    fun fetchRomhackLabel(context: Context, store: RomStore, e: RomStore.RomEntry): Boolean {
        val entry = findLabel(context, e, listOf("romhack")) ?: return false
        val ok = fetchLabelImage(context, entry, BoxArt.labelFile(store, e.name))
        if (ok) recordAutoLabel(context, store, e, entry)
        return ok
    }

    /**
     * ロムハックのラベル画像の取得。索引と同じ取得元で、応答が返るまで長く止まることが
     * ある（索引で実測 80 秒超）ため、従来の画像取得（読み取り 20 秒・1 回きり）ではなく、
     * 索引と同じく読み取り 60 秒・間を置いて最大 3 回で取る。保存まで含めて失敗したときは、
     * その理由を romhack の記録に残す（従来は失敗しても記録が残らず、振り分けの後の
     * どの段で止まったかが実機で切り分けられなかった）
     */
    private fun fetchLabelImage(context: Context, entry: Entry, out: File): Boolean {
        // 索引（置き場側のデータ）に「../」のような道が入っていても、置き場の外は読まない
        if (entry.image.isBlank() || entry.image.contains("..")) return false
        var reason: String? = null
        for (attempt in 1..3) {
            val r = fetch(BASE + entry.image, 60000)
            val bytes = r.bytes
            if (bytes != null) {
                if (savePng(bytes, out)) return true
                reason = "save failed"
            } else {
                reason = r.reason
            }
            if (attempt < 3) runCatching { Thread.sleep(if (attempt == 1) 3000L else 6000L) }
        }
        runCatching { CrashLog.write(context, "romhack", "label image failed: image=${entry.image} reason=${reason ?: "unknown"}") }
        return false
    }

    /** ロムハックのボックスアートを保存する（fetchRomhackLabel のボックス版。選択があればそれを先に使う） */
    fun fetchRomhackBox(context: Context, store: RomStore, e: RomStore.RomEntry): Boolean {
        val out = BoxArt.file(store, e.name)
        chosenImage(context, store, e, "box")?.let { img ->
            collectBox(context, e, listOf("romhack")).firstOrNull { it.image == img }
                ?.let { en -> if (fetchImage(en, out)) { recordAutoBox(context, store, e, en); return true } }
        }
        val entry = findBox(context, e, listOf("romhack")) ?: return false
        val ok = fetchImage(entry, out)
        if (ok) recordAutoBox(context, store, e, entry)
        return ok
    }

    /** 手元の索引の控えだけで、ロムハックの項目がファイル名に当たるか（通信はしない） */
    private fun cachedRomhackHit(context: Context, cacheName: String, arrayName: String, titleKey: String, fileName: String): Boolean {
        val f = UserData.file(context, cacheName)
        if (!f.exists()) return false
        val q = norm(fileName)
        if (q.length < 4) return false
        return runCatching {
            val arr = JSONObject(f.readText()).getJSONArray(arrayName)
            (0 until arr.length()).any { i ->
                // 要素ごとに守る：オブジェクトでない等の型違いの1件だけを落とし、残りの要素で照合する（parseIndex と同じ倒し方）
                runCatching {
                    val j = arr.getJSONObject(i)
                    if (j.optString("c") != "romhack") false
                    else hackNameHit(norm(j.optString(titleKey)), q)
                }.getOrDefault(false)
            }
        }.getOrDefault(false)
    }

    /**
     * ロムハック優先の順番が入る前に、元のゲームのラベル・ボックスアートが自動で保存されて
     * しまったゲームについて、その自動分を 1 回だけ消して取り直させる（上の経路の変更だけでは、
     * 既にあるファイルが「取得済み」として残り続け、端末の表示が直らないため）。
     * 消すのは、ファイル名が置き場のロムハックの項目に当たるゲームの、自動で取ってきた
     * ラベル（.label.png）とボックスアート（.box.png）と見つからなかった印だけ。
     * 自分で選んだラベル（.labeluser.png）と置き場で選んだラベル（.labelrepo.png）は消さない。
     * 自分で選んだボックスアート（自分の画像・候補から選んだもの）も、自動の場所に
     * 入っているため記録と選択で見分けて消さない。
     * 索引は手元の控えだけで判定し、控えが無ければ印を付けずに次回へ回す
     */
    fun resetRomhackArtOnce(context: Context, store: RomStore, roms: List<RomStore.RomEntry>) {
        val p = choicePrefs(context)
        // 鍵は romhackFirst2：最初の取り直し（romhackFirst1）は、短い題名のファイル名では
        // 照合が当たらず、消す対象が無いまま実施済みになっていた（ヘッダーが海外版の
        // ソウルフレイムで確認）。照合を直したので、もう 1 回だけやり直す
        if (runCatching { p.getBoolean("romhackFirst2", false) }.getOrDefault(false)) return
        val hasCache = UserData.file(context, "repo_index_labels.json").exists() ||
            UserData.file(context, "repo_index_boxart.json").exists()
        if (!hasCache) return
        for (e in roms) {
            val dir = store.thumbFile(e.name).parentFile
            if (cachedRomhackHit(context, "repo_index_labels.json", "labels", "t", e.nameWithoutExtension)) {
                runCatching { BoxArt.labelFile(store, e.name).delete() }
                runCatching { File(dir, store.saveKey(e.name) + ".label.none").delete() }
            }
            if (cachedRomhackHit(context, "repo_index_boxart.json", "boxarts", "n", e.nameWithoutExtension)) {
                // 自分で選んだボックスアート（自分の画像＝記録が "user"、候補から選んだもの＝選択の保存あり）は
                // 自動の場所（.box.png）に入っているため、自動分と区別して消さない
                val userBox = autoBoxRecord(context, store, e) == "user" ||
                    chosenImage(context, store, e, "box") != null
                if (!userBox) {
                    runCatching { BoxArt.file(store, e.name).delete() }
                    runCatching { File(dir, store.saveKey(e.name) + ".box.none").delete() }
                }
            }
        }
        p.edit().putBoolean("romhackFirst2", true).apply()
    }

    private fun fetchImage(entry: Entry, out: File): Boolean {
        // 索引（置き場側のデータ）に「../」のような道が入っていても、置き場の外は読まない
        if (entry.image.isBlank() || entry.image.contains("..")) return false
        val bytes = runCatching { download(BASE + entry.image, 20000) }.getOrNull() ?: return false
        return savePng(bytes, out)
    }

    /** 取ってきた中身が PNG で、長い辺が上限以内か（大きさだけ先に読んで確かめる） */
    private fun isPngWithin(bytes: ByteArray, maxSide: Int): Boolean {
        val o = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size, o)
        return o.outMimeType == "image/png" && o.outWidth > 0 && maxOf(o.outWidth, o.outHeight) <= maxSide
    }

    /** 画像を本物の PNG にして保存する（表示側が拡張子どおりの形式で読むため、JPEG・WebP・AVIF も PNG に直す） */
    private fun savePng(bytes: ByteArray, out: File): Boolean = runCatching {
        // 既に PNG で上限内なら、デコードと再圧縮をせずそのまま保存する（保存される中身は全く同じ）
        if (isPngWithin(bytes, 1024)) {
            out.parentFile?.mkdirs()
            val tmp = File(out.path + ".repoart.tmp")
            tmp.writeBytes(bytes)
            if (!tmp.renameTo(out)) { out.delete(); tmp.renameTo(out) }
            return@runCatching out.exists()
        }
        // 寸法だけ先に読み、間引いてからデコードする（単色の大寸法画像は小さい
        // バイト数に圧縮できるため、原寸デコードはメモリ確保で落ち得る。
        // Library の pickedBitmap と同じ作法。読めない形式は AVIF 用の縮小読みへ）
        val o = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size, o)
        var sample = 1
        while (o.outWidth > 0 && maxOf(o.outWidth, o.outHeight) / (sample * 2) >= 1024) sample *= 2
        val src = BitmapFactory.decodeByteArray(bytes, 0, bytes.size, BitmapFactory.Options().apply { inSampleSize = sample })
            ?: runCatching { AvifDecode.decodeBounded(bytes, 1024) }.getOrNull() ?: return false
        val big = maxOf(src.width, src.height)
        val bmp = if (big > 1024) Bitmap.createScaledBitmap(src, src.width * 1024 / big, src.height * 1024 / big, true) else src
        out.parentFile?.mkdirs()
        val tmp = File(out.path + ".repoart.tmp")
        // バッファを挟む（バッファ無しだと圧縮の書き込みがそのまま書き込みの
        // システムコールになり、共有ストレージ（FUSE 経由）では回数分だけ経由の
        // 費用が乗る。書かれる中身は同じ）
        java.io.BufferedOutputStream(tmp.outputStream()).use { bmp.compress(Bitmap.CompressFormat.PNG, 100, it) }
        if (bmp !== src) src.recycle()
        bmp.recycle()
        if (!tmp.renameTo(out)) { out.delete(); tmp.renameTo(out) }
        out.exists()
    }.getOrDefault(false)

    /** 取得の結果（取れた中身か、失敗の理由か。理由は HTTP の応答コードか例外の種類と内容） */
    private class Fetch(val bytes: ByteArray?, val reason: String?)

    private fun fetch(url: String, readTimeout: Int): Fetch {
        var c: HttpURLConnection? = null
        return try {
            val conn = URL(url).openConnection() as HttpURLConnection
            c = conn
            conn.connectTimeout = 8000
            conn.readTimeout = readTimeout
            conn.setRequestProperty("User-Agent", "mGBA-for-Android")
            val code = conn.responseCode
            if (code != 200) {
                drainBody(conn)
                Fetch(null, "HTTP $code")
            } else {
                conn.inputStream.use { s ->
                    val out = java.io.ByteArrayOutputStream()
                    val buf = ByteArray(64 * 1024)
                    var tooBig = false
                    while (true) {
                        val n = s.read(buf)
                        if (n < 0) break
                        out.write(buf, 0, n)
                        if (out.size() > 32 * 1024 * 1024) { tooBig = true; break }
                    }
                    if (tooBig) Fetch(null, "too large") else Fetch(out.toByteArray(), null)
                }
            }
        } catch (e: Exception) {
            // 通信そのものができなかった場合は、ラベル側の「見つからなかった印」を
            // 付けるかの判定（ArtNet）用に記録する（HTTP の応答コードで失敗した
            // 場合は記録しない。ボックス側の netFailed と同じ区別）
            if (e is java.io.IOException) ArtNet.noteFailure()
            Fetch(null, "${e.javaClass.simpleName}: ${e.message ?: ""}".trim())
        } finally {
            c?.disconnect()
        }
    }

    /** drainBody で読み切る量の上限（1MB）。エラー本文は通常は数百バイトしかない */
    private const val DRAIN_MAX_BYTES = 1024 * 1024

    /**
     * 失敗の応答の本文を読み切って捨てる。本文を読み切っていない接続はプールへ
     * 戻らずソケットごと閉じられるため、404 が続く経路では次の要求のたびに
     * 接続の確立からやり直しになっていた。読み切れば接続を使い回せる。
     * 読み切る量には上限を付ける：本文を細切れに送り続ける相手では、読み取りの
     * 制限時間（1 回の読み取りごと）だけでは際限なく待ちが伸びるため。
     * 上限を超えた分は読み切らずに切る（その接続は使い回せないが、上限に当たる
     * 時点で既に異常な応答なので実害は無い）
     */
    private fun drainBody(c: HttpURLConnection) {
        runCatching {
            val s = c.errorStream ?: return
            val buf = ByteArray(16 * 1024)
            var left = DRAIN_MAX_BYTES
            while (left > 0) {
                val n = s.read(buf, 0, minOf(buf.size, left))
                if (n < 0) break
                left -= n
            }
            s.close()
        }
    }

    private fun download(url: String, readTimeout: Int): ByteArray? = fetch(url, readTimeout).bytes

    /**
     * 索引専用の取得。取得元（raw.githubusercontent.com）は応答が返るまで非常に
     * 長く止まることがある（実測で 80 秒超。同じ取得元の他のファイルは速いこともあり、
     * ファイルごとのキャッシュの状態で変わる）。従来は制限時間 30 秒・1 回きりだったため、
     * 止まった回はそのまま失敗になり、索引が無いまま振り分けが当たらずに終わっていた。
     * 索引は小さい（数 KB）ため、読み取りの制限時間を 60 秒に伸ばし、間を置いて
     * 最大 3 回まで試す。最後の失敗の理由を呼び出し側へ返す（記録に残すため）
     */
    private fun fetchIndex(url: String): Fetch {
        var last = Fetch(null, "unknown")
        for (attempt in 1..3) {
            last = fetch(url, 60000)
            if (last.bytes != null) return last
            if (attempt < 3) runCatching { Thread.sleep(if (attempt == 1) 3000L else 6000L) }
        }
        return last
    }
}
