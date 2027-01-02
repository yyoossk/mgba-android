package com.mgba.emulator

import android.content.Context
import org.json.JSONObject
import java.io.File
import java.io.InputStream
import java.net.HttpURLConnection
import java.net.URL
import java.util.Locale

/**
 * ROM がどのソフトかを見分ける（ボックスアート・ラベルを正しく探すため）。
 *   索引は assets/rom_names.json（libretro-database の No-Intro の DAT から、週に 1 回 GitHub Actions が作る）。
 *   見分け方（上から順に）：
 *     1. ROM の CRC32 → No-Intro の正しい名前（ファイル名が日本語・短い名前でも分かる）
 *     2. GBA：ヘッダーのゲームコード（例 BPEJ）→ 名前（改造した ROM でもコードは残っていることが多い）
 *     3. ファイル名を、索引の名前と言葉の重なりで比べる（地域は日本を先に）
 *     4. GB・GBC：ヘッダーのゲームコード → geon の題名（CartLabels の型番引きと同じ鍵）→ 名前。
 *        型番が無い古いソフトは、ヘッダーの題名 → geon の題名 → 名前
 *        それでも決まらなければ、型番 → geon の CRC 表 → 製品版の CRC → 名前
 *        （題名の表記に依存しない渡し方。geon の題名が短い英語名のソフト用）
 *     5. GB のヘッダーの題名を、索引の名前と言葉の重なりで比べる
 *   CRC32 は ROM ごとに覚えておく（大きい GBA の ROM を何度も読まない）。
 */
object RomIdent {
    private const val UPDATE_URL = "https://raw.githubusercontent.com/yyoossk/mgba-android/main/app/src/main/assets/rom_names.json"
    private const val WEEK = 7L * 24 * 3600 * 1000

    private class Index(val names: List<String>, val plat: IntArray, val crc: Map<String, Int>, val code: Map<String, Int>,
                        val tokens: List<Set<String>>)

    @Volatile private var index: Index? = null
    private var checkedAt = 0L

    /**
     * 見分け（identify）の結果の控え（プロセス内）。キーは [stamp] の印、値は名前
     * （分からなかった場合も null として覚える）。従来は控えが無く、1 回の自動取得で
     * 同じゲームの見分けが 6〜12 回繰り返されていた（CRC・コードが外れるゲームでは
     * そのたびに索引の全件走査が走った）
     */
    private val identifyMemo = HashMap<String, String?>()

    /** 他の地域の名前（otherRegions）の結果の控え（プロセス内）。キーは見分けた名前 */
    private val otherRegionsMemo = HashMap<String, List<String>>()

    /** 見分けの控えが対象にしている索引の実体（取り直しで実体が変わったら控えを捨てる） */
    @Volatile private var memoIndex: Index? = null

    /** 索引の実体が変わっていたら、見分けの控えを捨てる */
    private fun syncMemoIndex(idx: Index) {
        if (memoIndex === idx) return
        memoIndex = idx
        synchronized(identifyMemo) { identifyMemo.clear() }
        synchronized(otherRegionsMemo) { otherRegionsMemo.clear() }
    }

    private fun cacheFile(context: Context) = File(context.filesDir, "rom_names.json")

    @Synchronized
    private fun index(context: Context): Index? {
        val f = cacheFile(context)
        val now = System.currentTimeMillis()
        if (now - checkedAt > 3600 * 1000 && (!f.exists() || now - f.lastModified() > WEEK)) {
            checkedAt = now
            runCatching { download(UPDATE_URL) }.getOrNull()?.let { bytes ->
                if (runCatching { JSONObject(String(bytes)).getJSONArray("names").length() > 0 }.getOrDefault(false)) {
                    // 写しは一時ファイル経由で入れ替える（直接上書きだと、書いている
                    // 途中でプロセスが落ちると写しが欠けたまま残る。RepoArt・CartLabels
                    // の索引と同じ作り）
                    val tmp = File(f.path + ".romident.tmp")
                    tmp.writeBytes(bytes)
                    if (!tmp.renameTo(f)) { f.delete(); tmp.renameTo(f) }
                    index = null
                }
            }
        }
        index?.let { return it }
        val text = runCatching { if (f.exists()) f.readText() else null }.getOrNull()
            ?: runCatching { context.assets.open("rom_names.json").use { String(it.readBytes()) } }.getOrNull()
            ?: return null
        return runCatching { parse(text) }.getOrNull()?.also { index = it }
    }

    private fun parse(text: String): Index {
        val o = JSONObject(text)
        val na = o.getJSONArray("names")
        val names = List(na.length()) { na.getString(it) }
        val plat = IntArray(names.size) { -1 }
        val crc = HashMap<String, Int>()
        o.optJSONObject("crc")?.let { c ->
            val it = c.keys()
            while (it.hasNext()) {
                val k = it.next()
                val a = c.getJSONArray(k)
                val i = a.getInt(1)
                crc[k] = i
                if (i in plat.indices) plat[i] = a.getInt(0)
            }
        }
        val code = HashMap<String, Int>()
        o.optJSONObject("code")?.let { c ->
            val it = c.keys()
            while (it.hasNext()) { val k = it.next(); code[k] = c.getInt(k); if (plat.getOrNull(code[k]!!) == -1) plat[code[k]!!] = 0 }
        }
        return Index(names, plat, crc, code, names.map { words(it) })
    }

    /** 名前を言葉に分ける（（地域）などは外す。英数字だけ・小文字） */
    private fun words(s: String): Set<String> =
        s.replace(Regex("\\([^)]*\\)|\\[[^\\]]*\\]"), " ")
            .replace("&", " and ").replace("'", "")
            .lowercase(Locale.ROOT)
            .split(Regex("[^a-z0-9]+"))
            .filter { it.isNotEmpty() && it !in setOf("the", "of", "a", "version", "rev", "v") }
            .toSet()

    /**
     * ファイル名の変更（RomRename）に合わせて、CRC の控えのキー（"<名前>|<大きさと日時とヘッダーの印>"）を
     * 旧名から新名へ付け替える。付け替えはファイルの更新日時を変えないので、印はそのまま合う
     */
    fun renameCache(context: Context, oldName: String, newName: String) {
        if (oldName == newName) return
        val p = context.getSharedPreferences("rom_crc", Context.MODE_PRIVATE)
        val e = p.edit()
        var touched = false
        for (k in p.all.keys) {
            if (!k.startsWith(oldName + "|")) continue
            val v = runCatching { p.getString(k, null) }.getOrNull() ?: continue
            e.remove(k)
            e.putString(newName + k.removePrefix(oldName), v)
            touched = true
        }
        if (touched) e.apply()
        // 見分けの控えも同じ付け替えをする（キーの形は CRC の控えと同じ）
        synchronized(identifyMemo) {
            val moved = identifyMemo.keys.filter { it.startsWith(oldName + "|") }
            for (k in moved) {
                val v = identifyMemo.remove(k)
                identifyMemo[newName + k.removePrefix(oldName)] = v
            }
        }
    }

    /**
     * 控えの印（名前＋大きさ・更新日時＋ヘッダーの指紋）。[crc] の控えと同じ印で、
     * 見分け（identify）の結果の控えのキーにも使う。印が作れなければ null。
     * 印にはヘッダー（先頭 0x150 バイト）の指紋も入れる。大きさと更新日時が同じまま
     * 中身だけ別のゲームに入れ替わったファイルがあると、古い結果が返り続けて
     * その先の照合が全部別のゲームとして当たってしまうため。ヘッダーが読めない
     * ときは従来の印の形にする
     */
    private fun stamp(context: Context, e: RomStore.RomEntry): String? {
        val f = e.file
        val fp = header(context, e)?.let { h ->
            String.format(Locale.US, "%08X", java.util.zip.CRC32().apply { update(h) }.value)
        } ?: ""
        val s = if (f != null) "${f.length()}_${f.lastModified()}_$fp" else e.uri?.let { "u" + Folders.fileSize(context, it) + "_" + fp } ?: return null
        return e.name + "|" + s
    }

    /** ROM の CRC32（覚えておく。名前・大きさ・更新日時が同じなら読み直さない） */
    fun crc(context: Context, e: RomStore.RomEntry): String? {
        val p = context.getSharedPreferences("rom_crc", Context.MODE_PRIVATE)
        val f = e.file
        val key = stamp(context, e) ?: return null
        runCatching { p.getString(key, null) }.getOrNull()?.let { return it }
        val c = runCatching {
            val input: InputStream = f?.inputStream() ?: e.uri?.let { context.contentResolver.openInputStream(it) } ?: return null
            val crc = java.util.zip.CRC32()
            input.use { s -> val buf = ByteArray(1 shl 16); while (true) { val n = s.read(buf); if (n <= 0) break; crc.update(buf, 0, n) } }
            String.format(Locale.US, "%08X", crc.value)
        }.getOrNull() ?: return null
        p.edit().putString(key, c).apply()
        return c
    }

    private fun header(context: Context, e: RomStore.RomEntry): ByteArray? = runCatching {
        val input: InputStream = e.file?.inputStream() ?: e.uri?.let { context.contentResolver.openInputStream(it) } ?: return null
        val head = ByteArray(0x150)
        input.use { var off = 0; while (off < head.size) { val n = it.read(head, off, head.size - off); if (n <= 0) break; off += n } }
        head
    }.getOrNull()

    /** CRC32 でぴったり合ったときだけ、その正しい名前 */
    fun exactName(context: Context, e: RomStore.RomEntry): String? {
        val idx = index(context) ?: return null
        return crc(context, e)?.let { idx.crc[it] }?.let { idx.names[it] }
    }

    /** どのソフトか（No-Intro の名前）。分からなければ null（裏のスレッドで呼ぶ） */
    fun identify(context: Context, e: RomStore.RomEntry): String? {
        val idx = index(context) ?: return null
        syncMemoIndex(idx)
        // 同じ ROM への見分けは控えで済ませる（印が変われば自動的にやり直す）
        val key = stamp(context, e)
        if (key != null) synchronized(identifyMemo) { if (identifyMemo.containsKey(key)) return identifyMemo[key] }
        val result = identifyNow(context, e, idx)
        if (key != null) synchronized(identifyMemo) { identifyMemo[key] = result }
        return result
    }

    /** 見分けの実体（[identify] が控えを見た後に呼ぶ） */
    private fun identifyNow(context: Context, e: RomStore.RomEntry, idx: Index): String? {
        crc(context, e)?.let { c -> idx.crc[c]?.let { return idx.names[it] } }
        val head = header(context, e)
        val platform = Library.platformOf(RomStore(context), e) // 0 = GBA、1 = GBC、2 = GB
        if (platform == 0 && head != null) {
            val code = String(head, 0xAC, 4, Charsets.US_ASCII)
            if (code.all { it in 'A'..'Z' || it in '0'..'9' }) idx.code[code]?.let { return idx.names[it] }
        }
        // 言葉の重なりで探す：ファイル名と、GB のヘッダーの題名
        val japan = (head != null && platform != 0 && head[0x14A].toInt() == 0) ||
            (head != null && platform == 0 && head[0xAF].toInt().toChar() == 'J') ||
            context.resources.configuration.locales[0].language == "ja"
        // 1つの照会（言葉の組）で索引を走査し、（番号, 点）を返す。点の付け方は従来どおり：
        // 番号（数字の言葉の組）が違う候補は別のゲームとして外し、ファイル名の照合は
        // 言葉の重なり（Jaccard）0.75 以上、ヘッダーの題名は題名の言葉が全部そろうときだけ。
        // ここで決めた名前は、その先の全ての照合（libretro・置き場・geon の題名引き）で
        // 「正しい名前」として使われるため、緩く当てると別のゲームの画像が
        // 完全一致で保存されてしまう（番号違い・部分一致の取り違えがその経路）
        fun scan(q: Set<String>, isTitle: Boolean): Pair<Int, Double> {
            if (q.isEmpty()) return -1 to 0.0
            val qDigits = q.filter { it.all { c -> c.isDigit() } }.toSet()
            var b = -1
            var bs = 0.0
            for (i in idx.names.indices) {
                val pl = idx.plat[i]
                // GB と GBC は行き来がある（両対応のソフト）ので、GBA とだけ分ける
                if ((platform == 0) != (pl == 0) && pl != -1) continue
                val w = idx.tokens[i]
                if (w.isEmpty()) continue
                if (w.filter { it.all { c -> c.isDigit() } }.toSet() != qDigits) continue
                val inter = q.count { it in w }
                if (inter == 0) continue
                val jac = inter.toDouble() / (q.size + w.size - inter)
                // ファイル名の照合は、箱の緩い照合（BoxArt の bestMatch）と同じ 0.75 まで上げる。
                // ヘッダーの題名は、題名の言葉が全部そろうときだけ候補にする
                // （一部の言葉だけでは、別のゲームの名前にも当たってしまうため）
                if (isTitle) { if (inter < q.size) continue } else if (jac < 0.75) continue
                var score = if (isTitle) (inter.toDouble() / q.size) * 0.6 + jac * 0.4 else jac
                val n = idx.names[i]
                if (japan && n.contains("Japan")) score += 0.05
                if (n.contains("(Beta") || n.contains("(Proto") || n.contains("(Demo") || n.contains("(Sample")) score -= 0.1
                if (score > bs) { bs = score; b = i }
            }
            return b to bs
        }
        var (best, bestScore) = scan(words(e.nameWithoutExtension), false)
        if (best < 0 && platform != 0) {
            // GB・GBC の予備：ヘッダーのゲームコードは、この索引のコード表（GBA 用）には
            // 載っていない（ADQJ のように GBA の別ゲームと重なるため、コード表で引くことは
            // しない）。代わりに、ラベル側（CartLabels）が型番で引いている geon の題名を
            // 借りて、名前の照合にかける。型番が無い古いソフトは、ヘッダーの題名で
            // geon を引いた題名で同じことをする。どちらも、ファイル名の照合で
            // 分からなかったときだけ使う（今まで当たっていた結果は変えない）。
            // 照合はファイル名の照合と同じ条件（言葉の重なり 0.75 以上・番号の一致）で、
            // 試作版などの名前は、同点でも製品版の名前を先にする
            val g = runCatching { CartLabels.titleForHeaderCode(context, e) }.getOrNull()
                ?: runCatching { CartLabels.titleForHeaderTitle(context, e) }.getOrNull()
            if (g != null) {
                val q = words(g)
                val qDigits = q.filter { it.all { c -> c.isDigit() } }.toSet()
                var gi = -1
                var gj = 0.0
                var pi = -1
                var pj = 0.0
                for (i in idx.names.indices) {
                    val pl = idx.plat[i]
                    if ((platform == 0) != (pl == 0) && pl != -1) continue
                    val w = idx.tokens[i]
                    if (w.isEmpty()) continue
                    if (w.filter { it.all { c -> c.isDigit() } }.toSet() != qDigits) continue
                    val inter = q.count { it in w }
                    if (inter == 0) continue
                    val jac = inter.toDouble() / (q.size + w.size - inter)
                    if (jac < 0.75) continue
                    val n = idx.names[i]
                    if (n.contains("Proto") || n.contains("(Beta") || n.contains("(Demo") || n.contains("(Sample")) {
                        if (jac > pj) { pj = jac; pi = i }
                    } else if (jac > gj) { gj = jac; gi = i }
                }
                val pick = if (gi >= 0) gi else pi
                if (pick >= 0) return idx.names[pick]
            }
            // 型番 → geon の CRC 表 → 製品版の CRC → この索引の名前、という橋渡し。
            // geon の題名が短い英語名のソフト（例：クリスタルの "Pokémon Crystal
            // Version"）は、題名の言葉の重なりでは索引の名前（No-Intro 形式）に
            // 届かないが、CRC の表は題名の表記に依存しないので決定的に渡れる。
            // 上の題名の照合で決まった場合はそちらが従来の結果なので、ここは
            // 外れたときだけ使う（今まで当たっていた結果は変えない）
            val bridged = runCatching { CartLabels.retailCrcsForHeaderCode(context, e) }.getOrNull()
            if (!bridged.isNullOrEmpty()) {
                val names = LinkedHashSet<String>()
                for (c in bridged) {
                    val i = idx.crc[c] ?: continue
                    val pl = idx.plat[i]
                    if ((platform == 0) != (pl == 0) && pl != -1) continue
                    names += idx.names[i]
                }
                // 試作版などの名前は、製品版の候補がある限り選ばない（上の照合と同じ扱い）
                val stable = names.filter { !it.contains("(Beta") && !it.contains("(Proto") && !it.contains("(Demo") && !it.contains("(Sample") }
                val pool = if (stable.isNotEmpty()) stable else names.toList()
                val pick = (if (japan) pool.firstOrNull { it.contains("Japan") } else null) ?: pool.firstOrNull()
                if (pick != null) return pick
            }
        }
        // ヘッダーの題名は 15〜16 文字で切れているので、題名の言葉がすべて名前に入っていればよい
        if (head != null && platform != 0) {
            val t = String(head, 0x134, 16, Charsets.ISO_8859_1).takeWhile { it.code in 0x20..0x7E }.trim()
            if (t.length >= 3) {
                val (ti, ts) = scan(words(t), true)
                if (ts > bestScore) { best = ti; bestScore = ts }
            }
        }
        return if (best >= 0 && bestScore >= 0.5) idx.names[best] else null
    }

    /** 見分け方を良くしたので、前に「見つからなかった」として探すのをやめていたボックスアート・ラベルを 1 回だけ探し直す */
    fun resetMissOnce(context: Context, store: RomStore) {
        val p = context.getSharedPreferences("rom_crc", Context.MODE_PRIVATE)
        if (runCatching { p.getBoolean("identRetry6", false) }.getOrDefault(false)) return
        store.thumbFile("x").parentFile?.listFiles { f -> f.name.endsWith(".box.none") || f.name.endsWith(".label.none") }?.forEach { it.delete() }
        p.edit().putBoolean("identRetry6", true).apply()
    }

    /** 日本のソフトか（GB・GBC：ヘッダーの仕向け地が 0、GBA：ゲームのコードの 4 文字目が J）。分からなければ null */
    fun isJapan(context: Context, e: RomStore.RomEntry): Boolean? {
        val head = header(context, e) ?: return null
        return if (Library.platformOf(RomStore(context), e) == 0) head[0xAF].toInt().toChar() == 'J' else head[0x14A].toInt() == 0
    }

    /** GB・GBC のヘッダーの題名（英字。日本のソフトも多くは海外版と同じ英字の題名が入っている。例：ポケットモンスター ピカチュウ ＝ POKEMON YELLOW） */
    fun headerTitle(context: Context, e: RomStore.RomEntry): String? {
        if (Library.platformOf(RomStore(context), e) == 0) return null
        val head = header(context, e) ?: return null
        val t = String(head, 0x134, 16, Charsets.ISO_8859_1).takeWhile { it.code in 0x20..0x7E }.trim()
        return t.takeIf { it.length >= 3 }
    }

    /** 同じソフトのほかの地域の名前（画像が無いとき、ほかの地域の画像で代わりにする） */
    fun otherRegions(context: Context, name: String): List<String> {
        val idx = index(context) ?: return emptyList()
        syncMemoIndex(idx)
        // 索引が変わらない限り結果は同じなので、控えで済ませる（従来は全件走査が毎回走った）
        synchronized(otherRegionsMemo) { otherRegionsMemo[name]?.let { return it } }
        val base = name.substringBefore(" (").trim()
        if (base.isEmpty()) return emptyList()
        val result = idx.names.filter { it != name && it.substringBefore(" (").trim() == base && !it.contains("(Beta") && !it.contains("(Proto") }
            .sortedBy { if (it.contains("Japan")) 0 else if (it.contains("USA")) 1 else 2 }
            .take(4)
        synchronized(otherRegionsMemo) { otherRegionsMemo[name] = result }
        return result
    }

    private fun download(url: String): ByteArray? {
        val c = URL(url).openConnection() as HttpURLConnection
        c.connectTimeout = 8000
        c.readTimeout = 30000
        c.setRequestProperty("User-Agent", "mGBA-for-Android")
        return try {
            // 索引は大きくても 32MB を超えない。際限なく読み続けて落ちないよう上限を付ける
            if (c.responseCode != 200) { drainBody(c); null } else c.inputStream.use { s ->
                val out = java.io.ByteArrayOutputStream()
                val buf = ByteArray(64 * 1024)
                while (true) {
                    val n = s.read(buf)
                    if (n < 0) break
                    out.write(buf, 0, n)
                    if (out.size() > 32 * 1024 * 1024) return null
                }
                out.toByteArray()
            }
        } finally {
            c.disconnect()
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
}
