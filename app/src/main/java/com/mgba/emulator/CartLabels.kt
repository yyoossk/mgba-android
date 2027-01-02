package com.mgba.emulator

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import org.json.JSONObject
import java.io.File
import java.io.InputStream
import java.net.HttpURLConnection
import java.net.URL

/**
 * カートリッジのラベルの画像を取ってくる（カートリッジ表示に使う）。
 *   画像は geon さんの「Game Boy labels」（https://github.com/geon/gameboy-cartridge-labels ）。
 *   実物のカートリッジの写真から、ラベルを真正面から見た画像に作り直したもの。
 *   索引（型番 → 画像）は assets/cart_labels.json。週に 1 回 GitHub Actions が作り直し、アプリも週に 1 回取り直す。
 *
 *   照らし合わせ方：
 *     GB / GBC … ROM の CRC32 → 型番 → ラベル（索引の crc の表。libretro-database の型番の DAT から作る）
 *                それで無ければヘッダーのゲームコード（新しいソフト）→ ゲーム名（No-Intro の名前・ファイル名）
 *                それも無ければヘッダーの題名の言葉（型番がヘッダーに無い古いソフト。例：テリーのワンダーランド）
 *     GBA      … ヘッダーのゲームコード（0xAC〜）→ 型番 AGB-xxxx。無ければ CRC32 → ゲーム名
 *   画像は AVIF。Android 12 より前など AVIF を読めない端末では、アプリの中で PNG に変換して使う（元の AVIF とキャッシュは変換後に消す）。
 */
object CartLabels {
    private const val UPDATE_URL = "https://raw.githubusercontent.com/yyoossk/mgba-android/main/app/src/main/assets/cart_labels.json"
    private const val WEEK = 7L * 24 * 3600 * 1000

    /**
     * slot. の素材サーバーが「ラベル」として箱の絵を登録しているソフト（ROM の CRC32）。
     * ポケモンピンボール（日本 13C70DE9・アメリカ 03CE8D9A・ヨーロッパ 39C432A4）：
     * geon のラベル集にはこのソフトのラベルが日・米・欧とも無い（2026-12-17 に geon の
     * 実物の索引 index.json で確認。型番 VPB・VPH・箱型番 B07E・タイトルの全てで 0 件）。
     * 一方 slot. は、取得元1（art.slot-android.app）と取得元2（art.slot-cfw.fyi）の両方で、
     * 3 地域とも同じアメリカ版の箱の絵（箱の型番 CGB-B07E-USA が写っている）を
     * support-texture として返してくる（実物をダウンロードして目視で確認済み）。
     * 箱の絵をラベルとして保存しないよう、このソフトだけラベルの slot. 予備を使わない。
     * geon にラベルが載れば、索引の CRC の表に載った時点で通常どおり geon から取る。
     */
    private val SLOT_LABEL_IS_BOX = setOf("13C70DE9", "03CE8D9A", "39C432A4")

    private class Label(val release: String, val region: String, val title: String, val image: String)

    private class Index(val base: String, val byRelease: Map<String, List<Label>>, val byTitle: Map<String, List<Label>>, val byCrc: Map<String, Label>)

    private var index: Index? = null
    private var checkedAt = 0L

    private fun cacheFile(context: Context) = UserData.file(context, "cart_labels.json")

    /** 索引を読む（手元に新しいものがあればそれ、無ければアプリに入っているもの） */
    @Synchronized
    private fun index(context: Context): Index? {
        val f = cacheFile(context)
        // 週に 1 回、新しい索引を取り直す
        val now = System.currentTimeMillis()
        if (now - checkedAt > 3600 * 1000 && (!f.exists() || now - f.lastModified() > WEEK)) {
            checkedAt = now
            runCatching { download(UPDATE_URL, 30000) }.getOrNull()?.let { bytes ->
                if (runCatching { JSONObject(String(bytes)).getJSONArray("labels").length() > 0 }.getOrDefault(false)) {
                    // 写しは一時ファイル経由で入れ替える（直接上書きだと、書いている
                    // 途中でプロセスが落ちると写しが欠けたまま残り、棚（:cart3d）の
                    // プロセスが書きかけを読むこともあった。RepoArt の索引と同じ作り）
                    val tmp = File(f.path + ".cartlabels.tmp")
                    tmp.writeBytes(bytes)
                    if (!tmp.renameTo(f)) { f.delete(); tmp.renameTo(f) }
                    index = null
                }
            }
        }
        index?.let { return it }
        // 前の形（crc の表が無い）の索引を持っていたら、アプリに入っているほうを使う
        val cacheText = runCatching { if (f.exists()) f.readText().takeIf { it.contains("\"crc\"") } else null }.getOrNull()
        if (cacheText != null) {
            runCatching { parse(cacheText) }.getOrNull()?.let { return it.also { parsed -> index = parsed } }
            // 壊れた写しが選ばれた場合は、同梱アセットへ倒れる（写しの解釈失敗で
            // 索引全体を null にしてラベルが全件付かなくなるのを防ぐ）
        }
        val text = runCatching { context.assets.open("cart_labels.json").use { String(it.readBytes()) } }.getOrNull()
            ?: return null
        return runCatching { parse(text) }.getOrNull()?.also { index = it }
    }

    private fun parse(text: String): Index {
        val o = JSONObject(text)
        val arr = o.getJSONArray("labels")
        val byRelease = HashMap<String, MutableList<Label>>()
        val byTitle = HashMap<String, MutableList<Label>>()
        val all = ArrayList<Label>(arr.length())
        // crc の表は元の配列の位置で引くため、壊れた要素を落としても位置がずれないよう元の位置も残す
        val byIndex = HashMap<Int, Label>()
        for (i in 0 until arr.length()) {
            // 要素ごとに守る：オブジェクトでない等の型違いの1件だけを落とし、索引全体は生かす
            val l = runCatching {
                val j = arr.getJSONObject(i)
                Label(j.optString("r"), j.optString("g"), j.optString("t"), j.optString("i"))
            }.getOrNull() ?: continue
            all += l
            byIndex[i] = l
            byRelease.getOrPut(l.release) { ArrayList() } += l
            val key = norm(l.title)
            if (key.isNotEmpty()) byTitle.getOrPut(key) { ArrayList() } += l
        }
        // ROM の CRC32 → ラベル（libretro-database の型番の表から作ったもの）
        val byCrc = HashMap<String, Label>()
        o.optJSONObject("crc")?.let { c ->
            val it = c.keys()
            while (it.hasNext()) { val k = it.next(); byIndex[c.optInt(k, -1)]?.let { l -> byCrc[k] = l } }
        }
        return Index(o.optString("base", "https://geon.github.io/gameboy-cartridge-labels/"), byRelease, byTitle, byCrc)
    }

    /** 名前を比べやすい形に：（地域）などを外し、英数字だけ小文字で */
    private fun norm(s: String): String = s.replace(Regex("\\([^)]*\\)|\\[[^\\]]*\\]"), " ")
        .replace("&", "and").lowercase()
        .replace(Regex("^the\\s+|,\\s*the\\b"), " ")
        .filter { it.isLetterOrDigit() && it.code < 128 }

    /** 題名を言葉に分ける（ヘッダーの題名で引く予備の照合用。RomIdent の words と同じ切り方） */
    private fun titleWords(s: String): Set<String> =
        s.replace(Regex("\\([^)]*\\)|\\[[^\\]]*\\]"), " ")
            .replace("&", " and ").replace("'", "")
            .lowercase()
            .split(Regex("[^a-z0-9]+"))
            .filter { it.isNotEmpty() && it !in setOf("the", "of", "a", "version", "rev", "v") }
            .toSet()

    /**
     * ヘッダーの題名（例 "DQ/MONSTERS"）の言葉で geon の索引の題名を引く予備。
     * 型番がヘッダーに入っていない古い GB・GBC のソフト（テリーのワンダーランド等）用。
     * 条件：題名の言葉が全て候補の題名に含まれ、番号（数字の言葉の組）が一致し、
     * 地域の優先で絞ったうえで、いちばん近い項目が1つだけに決まること。
     * 決まらなければ null（別のゲームの画像を保存しないため）。
     * DQ は Dragon Quest の略として広げて比べる
     */
    private fun headerTitlePool(idx: Index, head: ByteArray, regions: List<String>): List<Label>? {
        val t = String(head, 0x134, 16, Charsets.ISO_8859_1).takeWhile { it.code in 0x20..0x7E }.trim()
        if (t.length < 3) return null
        var q = titleWords(t)
        if ("dq" in q) q = q - "dq" + setOf("dragon", "quest")
        if (q.size < 2) return null
        val qDigits = q.filter { it.all { c -> c.isDigit() } }.toSet()
        val passed = ArrayList<Pair<String, Double>>()
        for ((release, labels) in idx.byRelease) {
            if (release.startsWith("AGB")) continue
            var bestJac = 0.0
            for (l in labels) {
                val cw = titleWords(l.title)
                if (cw.isEmpty()) continue
                if (cw.filter { it.all { c -> c.isDigit() } }.toSet() != qDigits) continue
                if (!cw.containsAll(q)) continue
                // 題名の言葉が全て含まれているので、近さは言葉の組の比そのもの
                val jac = q.size.toDouble() / cw.size
                if (jac > bestJac) bestJac = jac
            }
            if (bestJac >= 0.5) passed += release to bestJac
        }
        if (passed.isEmpty()) return null
        // 地域の優先で絞る：題名が短い分だけ近さで勝ってしまう地域違いの項目
        // （例：ドイツ版だけ題名が "Dragon Quest Monsters"）を、ROM に合う地域の
        // ラベルを持つ項目より先に選ばないため
        var pool: List<Pair<String, Double>> = passed
        for (r in regions) {
            if (r.isEmpty()) break
            val withRegion = passed.filter { (rel, _) -> idx.byRelease[rel]?.any { it.region == r } == true }
            if (withRegion.isNotEmpty()) { pool = withRegion; break }
        }
        val top = pool.maxOf { it.second }
        val winners = pool.filter { it.second == top }
        if (winners.size != 1) return null
        return idx.byRelease[winners[0].first]
    }

    /**
     * ヘッダーのゲームコード（GB・GBC）で geon の索引を引いたときの題名。
     * 型番引きと同じ鍵で、名前の見分け（RomIdent）の予備に使う。無ければ null
     */
    fun titleForHeaderCode(context: Context, e: RomStore.RomEntry): String? {
        val idx = index(context) ?: return null
        if (Library.platformOf(RomStore(context), e) == 0) return null
        val head = header(context, e) ?: return null
        val c = head.takeIf { (it[0x14B].toInt() and 0xFF) == 0x33 }?.let { code(it, 0x13F) } ?: return null
        val list = idx.byRelease["CGB-$c"] ?: idx.byRelease["DMG-$c"] ?: return null
        return list.firstOrNull { it.title.isNotEmpty() }?.title
    }

    /**
     * ヘッダーの題名で geon の索引を引いたときの題名（型番がヘッダーに無い古いソフト用）。
     * [headerTitlePool] と同じ当たり方で、ROM に合う地域のラベルの題名を返す。無ければ null
     */
    fun titleForHeaderTitle(context: Context, e: RomStore.RomEntry): String? {
        val idx = index(context) ?: return null
        if (Library.platformOf(RomStore(context), e) == 0) return null
        val head = header(context, e) ?: return null
        val regions = regionOrder(context, e, null, head, false)
        val pool = headerTitlePool(idx, head, regions) ?: return null
        return pickRegion(pool, regions)?.title?.takeIf { it.isNotEmpty() }
    }

    /**
     * ヘッダーのゲームコード（GB・GBC）で当たる geon のラベルが持つ、製品版 ROM の
     * CRC32 の組。型番 → その型番のラベル → 索引の crc の表を逆に引いたもの。
     * 名前の見分け（RomIdent）の予備で、型番から製品版の名前へ、題名の表記を
     * 経由せずに渡すために使う（geon の題名が短い英語名のソフトは、題名の言葉の
     * 重なりでは No-Intro 形式の名前に届かないため。例：クリスタル）。
     * 並びは ROM に合う地域のラベルを先にする（[regionOrder] と同じ優先）。
     * 当たらなければ空
     */
    fun retailCrcsForHeaderCode(context: Context, e: RomStore.RomEntry): List<String> {
        val idx = index(context) ?: return emptyList()
        if (Library.platformOf(RomStore(context), e) == 0) return emptyList()
        val head = header(context, e) ?: return emptyList()
        val c = head.takeIf { (it[0x14B].toInt() and 0xFF) == 0x33 }?.let { code(it, 0x13F) } ?: return emptyList()
        val key = when {
            idx.byRelease.containsKey("CGB-$c") -> "CGB-$c"
            idx.byRelease.containsKey("DMG-$c") -> "DMG-$c"
            else -> return emptyList()
        }
        val regions = regionOrder(context, e, null, head, false)
        val hits = idx.byCrc.entries.filter { it.value.release == key }
        if (hits.isEmpty()) return emptyList()
        // 地域の優先順（pickRegion と同じ）に並べる。同順位は CRC の文字列順で決める
        return hits.sortedWith(
            compareBy<Map.Entry<String, Label>> { val i = regions.indexOf(it.value.region); if (i < 0) regions.size else i }
                .thenBy { it.key }
        ).map { it.key }
    }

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

    /** どの地域のラベルを先に使うか */
    private fun regionOrder(context: Context, e: RomStore.RomEntry, name: String?, head: ByteArray?, gba: Boolean): List<String> {
        val out = LinkedHashSet<String>()
        val tags = mapOf("japan" to "JPN", "usa" to "USA", "europe" to "EUR", "germany" to "NOE", "france" to "FAH",
            "spain" to "ESP", "italy" to "ITA", "uk" to "UKV", "australia" to "AUS", "korea" to "KOR")
        for (n in listOfNotNull(name, e.nameWithoutExtension)) {
            Regex("\\(([^)]*)\\)").findAll(n).forEach { m ->
                m.groupValues[1].split(',').forEach { t -> tags[t.trim().lowercase()]?.let { out += it } }
            }
        }
        if (head != null && !gba && head[0x14A].toInt() == 0) out += "JPN"
        if (context.resources.configuration.locales[0].language == "ja") out += "JPN"
        out += listOf("USA", "EUR", "JPN", "")
        return out.toList()
    }

    private fun pickRegion(list: List<Label>, regions: List<String>): Label? {
        for (r in regions) list.firstOrNull { it.region == r }?.let { return it }
        return list.firstOrNull()
    }

    /** ROM の CRC32 */
    private fun crcOf(context: Context, e: RomStore.RomEntry): String? = RomIdent.crc(context, e) ?: runCatching {
        val input: InputStream = e.file?.inputStream() ?: e.uri?.let { context.contentResolver.openInputStream(it) } ?: return null
        val crc = java.util.zip.CRC32()
        input.use { s -> val buf = ByteArray(1 shl 16); while (true) { val n = s.read(buf); if (n <= 0) break; crc.update(buf, 0, n) } }
        String.format(java.util.Locale.US, "%08X", crc.value)
    }.getOrNull()

    /** ROM に合うラベルの画像の URL（見つからなければ null） */
    fun findUrl(context: Context, e: RomStore.RomEntry, datName: String?): String? {
        val idx = index(context) ?: return null
        val head = header(context, e)
        val gba = Library.platformOf(RomStore(context), e) == 0
        // GB・GBC はまず CRC32 から、どのソフトかを決めてそのラベルへ（ファイル名が何でも見つかる）
        if (!gba) crcOf(context, e)?.let { c -> idx.byCrc[c]?.let { return idx.base + it.image } }
        val regions = regionOrder(context, e, datName, head, gba)
        val byCode: Label? = if (gba) {
            head?.let { code(it, 0xAC) }?.let { c -> idx.byRelease["AGB-$c"]?.let { pickRegion(it, regions) } }
        } else {
            // 新しい GB・GBC のソフトはヘッダーにゲームコードがある（新しいメーカーコード 0x33 のとき）
            val c = head?.takeIf { (it[0x14B].toInt() and 0xFF) == 0x33 }?.let { code(it, 0x13F) }
            c?.let { (idx.byRelease["CGB-$it"] ?: idx.byRelease["DMG-$it"])?.let { l -> pickRegion(l, regions) } }
        }
        // GBA は ヘッダーのゲームコード → CRC32 の順（GBA の ROM は大きいので CRC は後で）
        val label: Label? = byCode ?: (if (gba) crcOf(context, e)?.let { idx.byCrc[it] } else null) ?: run {
            // ゲーム名で探す（No-Intro の名前 → ファイル名）
            val prefix = if (gba) "AGB" else null
            for (n in listOfNotNull(datName, e.nameWithoutExtension)) {
                val list = idx.byTitle[norm(n)]?.filter { prefix == null || it.release.startsWith(prefix) }
                    ?.filter { gba || !it.release.startsWith("AGB") }
                if (!list.isNullOrEmpty()) return@run pickRegion(list, regions)
            }
            null
        } ?: (if (!gba && head != null) headerTitlePool(idx, head, regions)?.let { pickRegion(it, regions) } else null)
        return label?.let { idx.base + it.image }
    }

    /** 候補のラベル（geon の索引の1枚。型番・地域・画像の URL） */
    class Print(val release: String, val region: String, val title: String, val url: String) {
        /** 画面に出す名前（型番と地域） */
        val caption: String get() = if (region.isEmpty()) release else "$release ($region)"
    }

    /**
     * 選べる候補（findUrl が当たりを付ける相手の、全部の版）を地域の優先順に並べて返す（裏のスレッドで呼ぶ）。
     * 自動の取得（findUrl）はこの中から地域の優先順で1枚を選ぶ。こちらはカートリッジの設定の
     * 「ラベルを取ってくる」で、候補が複数あるときに選んでもらうためのもの。当たりの付け方は findUrl と同じ
     */
    fun candidates(context: Context, e: RomStore.RomEntry, datName: String?): List<Print> {
        val idx = index(context) ?: return emptyList()
        val head = header(context, e)
        val gba = Library.platformOf(RomStore(context), e) == 0
        val regions = regionOrder(context, e, datName, head, gba)
        val pool: List<Label>? = run {
            // GB・GBC はまず CRC32 から（findUrl と同じ順番）
            if (!gba) crcOf(context, e)?.let { c -> idx.byCrc[c] }?.let { hit ->
                return@run idx.byRelease[hit.release] ?: listOf(hit)
            }
            val byCode: List<Label>? = if (gba) {
                head?.let { code(it, 0xAC) }?.let { c -> idx.byRelease["AGB-$c"] }
            } else {
                val c = head?.takeIf { (it[0x14B].toInt() and 0xFF) == 0x33 }?.let { code(it, 0x13F) }
                c?.let { idx.byRelease["CGB-$it"] ?: idx.byRelease["DMG-$it"] }
            }
            if (byCode != null) return@run byCode
            // GBA は CRC32 は後（findUrl と同じ）
            if (gba) crcOf(context, e)?.let { idx.byCrc[it] }?.let { hit ->
                return@run idx.byRelease[hit.release] ?: listOf(hit)
            }
            // ゲーム名で探す（No-Intro の名前 → ファイル名）
            val prefix = if (gba) "AGB" else null
            for (n in listOfNotNull(datName, e.nameWithoutExtension)) {
                val list = idx.byTitle[norm(n)]?.filter { prefix == null || it.release.startsWith(prefix) }
                    ?.filter { gba || !it.release.startsWith("AGB") }
                if (!list.isNullOrEmpty()) return@run list
            }
            // 型番がヘッダーに無い古いソフトは、ヘッダーの題名の言葉で引く（findUrl と同じ予備）
            if (!gba && head != null) headerTitlePool(idx, head, regions)?.let { return@run it }
            null
        }
        if (pool.isNullOrEmpty()) return emptyList()
        // 地域の優先順（pickRegion と同じ）に並べる。同順位のものは索引の並びのまま
        val ordered = pool.withIndex().sortedWith(
            compareBy<IndexedValue<Label>> { iv -> val i = regions.indexOf(iv.value.region); if (i < 0) regions.size else i }
                .thenBy { it.index }
        )
        return ordered.map { Print(it.value.release, it.value.region, it.value.title, idx.base + it.value.image) }
    }

    /**
     * URL の画像（AVIF）を取ってきて、PNG にして out へ保存する（裏のスレッドで呼ぶ）。
     * いったん AVIF のままキャッシュに置き、PNG に変換して保存する。変換したら元の AVIF は消す
     */
    private fun downloadPng(context: Context, url: String, key: String, out: File): Boolean = runCatching {
        val bytes = download(url, 20000) ?: return@runCatching false
        // 既に PNG で上限内なら、変換せずそのまま保存する（保存される中身は全く同じ）
        if (isPngWithin(bytes, 1024)) {
            out.parentFile?.mkdirs()
            val tmp = File(out.path + ".cartlabels.tmp")
            tmp.writeBytes(bytes)
            if (!tmp.renameTo(out)) { out.delete(); tmp.renameTo(out) }
            return@runCatching out.exists()
        }
        val dl = File(context.cacheDir, "label_dl").apply { mkdirs() }
        val src = File(dl, key + ".avif")
        try {
            src.writeBytes(bytes)
            val decoded = decodeAvif(src) ?: return@runCatching false
            // 置き場の保存（RepoArt.savePng）と同じく、長い辺 1024 を上限に縮小する
            // （geon 経由だけ縮小が無く、大きな画像では PNG 圧縮が画素数に比例して重くなっていた）
            val big = maxOf(decoded.width, decoded.height)
            val bmp = if (big > 1024) Bitmap.createScaledBitmap(decoded, decoded.width * 1024 / big, decoded.height * 1024 / big, true) else decoded
            out.parentFile?.mkdirs()
            val tmp = File(out.path + ".cartlabels.tmp")
            // バッファを挟む（共有ストレージ（FUSE 経由）では、バッファ無しの
            // 書き込みは回数分だけ経由の費用が乗る。書かれる中身は同じ）
            java.io.BufferedOutputStream(tmp.outputStream()).use { bmp.compress(Bitmap.CompressFormat.PNG, 100, it) }
            if (bmp !== decoded) decoded.recycle()
            bmp.recycle()
            if (!tmp.renameTo(out)) { out.delete(); tmp.renameTo(out) }
            out.exists()
        } finally {
            src.delete() // 自分のファイルだけ（同時に取っているほかのラベルを消さない。v1.13.0）
        }
    }.getOrDefault(false)

    /** 取ってきた中身が PNG で、長い辺が上限以内か（大きさだけ先に読んで確かめる） */
    private fun isPngWithin(bytes: ByteArray, maxSide: Int): Boolean {
        val o = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size, o)
        return o.outMimeType == "image/png" && o.outWidth > 0 && maxOf(o.outWidth, o.outHeight) <= maxSide
    }

    /**
     * 候補から選んだラベルを付ける（自分で選んだラベルとして保存し、自動のものより先に使う。裏のスレッドで呼ぶ）。
     * auto が true のときは、候補が1つだけで確認なしにそのまま付けた分（自動保存）で、
     * 出所を "auto" として記録する（表示では「選んだラベル」として扱わない。
     * RepoArt.markLabelOrigin のコメント参照）。候補から選んだ・URL 指定の分は "user"
     */
    fun savePicked(context: Context, store: RomStore, e: RomStore.RomEntry, url: String, auto: Boolean = false): Boolean {
        val ok = downloadPng(context, url, store.saveKey(e.name) + "_" + Thread.currentThread().id, BoxArt.labelUserFile(store, e.name))
        if (ok) {
            clearMiss(store, e.name)
            runCatching { RepoArt.markLabelOrigin(context, store, e.name, auto) }
        }
        return ok
    }

    /**
     * 候補から選んだラベルを、用意済みのファイル（選ぶ画面用に savePrintThumb で取った中身）
     * から付ける。savePrintThumb の中身は downloadPng と全く同じ変換を通っているため、
     * savePicked のように取り直す必要は無い（従来は選んだ後に同じ画像をもう一度
     * ダウンロードしていた）。保存先・出所の記録・印の消し方は savePicked と同じ
     */
    fun savePickedFromFile(context: Context, store: RomStore, e: RomStore.RomEntry, src: File, auto: Boolean = false): Boolean {
        val out = BoxArt.labelUserFile(store, e.name)
        val ok = runCatching {
            out.parentFile?.mkdirs()
            val tmp = File(out.path + ".cartlabels.tmp")
            src.inputStream().use { input -> tmp.outputStream().use { output -> input.copyTo(output) } }
            if (!tmp.renameTo(out)) { out.delete(); tmp.renameTo(out) }
            out.exists()
        }.getOrDefault(false)
        if (ok) {
            clearMiss(store, e.name)
            runCatching { RepoArt.markLabelOrigin(context, store, e.name, auto) }
        }
        return ok
    }

    /**
     * 既にラベルが付いているか（自動の場所にあるか、選んだ置き場のラベルがあるか）。
     * 手動の一括取得が「見つからなかった印」を見て飛ばすときの、結果の判定に使う
     * （fetch が取得せずに true を返す条件と揃えてある）
     */
    fun hasLabel(context: Context, store: RomStore, romName: String): Boolean =
        usableLabelFile(store, romName) || RepoArt.hasChoiceLabel(context, store, romName)

    /**
     * ロムハックの専用ラベルが自動の場所に付いた（既に付いている）ときに、「自分で
     * 選んだラベル」として残っている自動保存分を取り除く（裏のスレッドで呼ぶ）。
     * - 出所の記録が "auto"（候補1つの自動保存）の分は、そのまま消す。
     * - 記録の無い従来分は、中身が geon の候補（元のゲームのラベル）のどれかと
     *   画素単位で一致するときだけ、取得の流れで付いた分とみなして消す。
     *   画像から選んだ・URL で付けた分は候補と一致しないので残る。候補が取れない
     *   ときも残す（意図した選択かもしれない分は消さない側に倒す）。
     * - 意図した選択（記録が "user"）は消さない。
     * 消したときは romhack の記録に残す（実機で切り分けられるように）
     */
    fun clearAutoSavedUserLabel(context: Context, store: RomStore, e: RomStore.RomEntry) {
        val userFile = BoxArt.labelUserFile(store, e.name)
        if (!userFile.exists()) return
        when (RepoArt.labelOrigin(context, store, e.name)) {
            "user" -> return
            "auto" -> {
                runCatching { userFile.delete() }
                runCatching { CrashLog.write(context, "romhack", "label user auto removed: game=${e.name} origin=recorded") }
                return
            }
        }
        // 記録の無い従来分: geon の候補と中身が一致するかで見分ける
        val dn = runCatching { BoxArt.datName(context, e) }.getOrNull()
        val cands = runCatching { candidates(context, e, dn) }.getOrDefault(emptyList())
        if (cands.isEmpty()) return
        val userBmp = runCatching { BitmapFactory.decodeFile(userFile.absolutePath) }.getOrNull() ?: return
        val dir = File(context.cacheDir, "label_dl").apply { mkdirs() }
        for ((i, p) in cands.withIndex()) {
            val f = File(dir, "userlabel_cmp_" + i + ".png")
            val got = runCatching { savePrintThumb(context, p.url, f) }.getOrDefault(false)
            val match = got && runCatching {
                val b = BitmapFactory.decodeFile(f.absolutePath)
                b != null && sameLabelImage(userBmp, b)
            }.getOrDefault(false)
            runCatching { f.delete() }
            if (match) {
                runCatching { userFile.delete() }
                runCatching { CrashLog.write(context, "romhack", "label user auto removed: game=${e.name} origin=legacy-geon") }
                return
            }
        }
    }

    /**
     * 2つの画像が同じラベルか（画素で比べる）。寸法が同じで画素が完全一致すれば
     * そのまま true。取得元で再変換（AVIF の再エンコード等）が入ると画素がわずかに
     * 変わるため、16x16 に縮めた平均の差が小さい場合も同じ画像とみなす
     * （全く別のラベル同士はこの差が大きく開く）
     */
    private fun sameLabelImage(a: Bitmap, b: Bitmap): Boolean {
        if (a.width != b.width || a.height != b.height) return false
        if (a.sameAs(b)) return true
        return runCatching {
            val sa = Bitmap.createScaledBitmap(a, 16, 16, true)
            val sb = Bitmap.createScaledBitmap(b, 16, 16, true)
            val pa = IntArray(16 * 16)
            val pb = IntArray(16 * 16)
            sa.getPixels(pa, 0, 16, 0, 0, 16, 16)
            sb.getPixels(pb, 0, 16, 0, 0, 16, 16)
            var diff = 0L
            for (i in pa.indices) {
                diff += kotlin.math.abs(android.graphics.Color.red(pa[i]) - android.graphics.Color.red(pb[i]))
                diff += kotlin.math.abs(android.graphics.Color.green(pa[i]) - android.graphics.Color.green(pb[i]))
                diff += kotlin.math.abs(android.graphics.Color.blue(pa[i]) - android.graphics.Color.blue(pb[i]))
            }
            // 1画素・1色あたりの平均の差が 20 以下なら同じ画像の再変換とみなす
            diff <= 20L * pa.size * 3
        }.getOrDefault(false)
    }

    /** 候補の画像を、選ぶ画面に出すための PNG ファイルに用意する（裏のスレッドで呼ぶ） */
    fun savePrintThumb(context: Context, url: String, out: File): Boolean =
        downloadPng(context, url, "thumb_" + Math.abs(url.hashCode()) + "_" + Thread.currentThread().id, out)

    private fun missFile(store: RomStore, romName: String) = File(store.thumbFile(romName).parentFile, store.saveKey(romName) + ".label.none")

    /** AVIF をアプリの中で変換できるようになったので、前に「読めなかった」として探すのをやめていたものを 1 回だけ探し直す */
    fun resetMissOnce(context: Context, store: RomStore) {
        val p = context.getSharedPreferences("cart_labels", Context.MODE_PRIVATE)
        if (runCatching { p.getBoolean("avifRetry", false) }.getOrDefault(false)) return
        store.thumbFile("x").parentFile?.listFiles { f -> f.name.endsWith(".label.none") }?.forEach { it.delete() }
        p.edit().putBoolean("avifRetry", true).apply()
    }

    /**
     * slot. を geon より先に使っていた時期に、別々のゲームのラベルを取り違えて保存したものが残っているので、
     * 自動で取ってきたラベルを 1 回だけ全部消して、正しい順番で取り直させる。
     * 自分で選んだラベル（.labeluser.png）は消さない
     */
    fun resetLabelsOnce(context: Context, store: RomStore) {
        val p = context.getSharedPreferences("cart_labels", Context.MODE_PRIVATE)
        if (runCatching { p.getBoolean("geonFirst1", false) }.getOrDefault(false)) return
        store.thumbFile("x").parentFile?.listFiles { f -> f.name.endsWith(".label.png") || f.name.endsWith(".label.none") }?.forEach { it.delete() }
        p.edit().putBoolean("geonFirst1", true).apply()
    }

    /**
     * geon に項目があるのにダウンロードが失敗したとき、予備の取得元（slot. 等）の画像を
     * 代わりに保存してしまう作りだった時期に、別ゲームのラベルが保存されたまま残っている
     * 端末があるので、自動で取ってきたラベルを 1 回だけ全部消して取り直させる
     * （fetch 側は、geon に項目がある場合は予備へ落とさないよう直し済み）。
     * 自分で選んだラベル（.labeluser.png）は消さない
     */
    fun resetLabelsOnce2(context: Context, store: RomStore) {
        val p = context.getSharedPreferences("cart_labels", Context.MODE_PRIVATE)
        if (runCatching { p.getBoolean("geonDlFail1", false) }.getOrDefault(false)) return
        store.thumbFile("x").parentFile?.listFiles { f -> f.name.endsWith(".label.png") || f.name.endsWith(".label.none") }?.forEach { it.delete() }
        p.edit().putBoolean("geonDlFail1", true).apply()
    }

    /**
     * slot. の箱の絵をラベルとして保存してしまった分を 1 回だけ消す（SLOT_LABEL_IS_BOX のソフト）。
     * 消したあとは geon だけを探し直し、見つからなければラベル無し（名前のラベル）になる。
     * 自分で選んだラベル（.labeluser.png）は消さない。対象は GB・GBC のソフトだけ（GBA は見ない）
     */
    fun resetBoxLabelsOnce(context: Context, store: RomStore, roms: List<RomStore.RomEntry>) {
        val p = context.getSharedPreferences("cart_labels", Context.MODE_PRIVATE)
        if (runCatching { p.getBoolean("slotBoxLabel1", false) }.getOrDefault(false)) return
        for (e in roms) {
            if (Library.platformOf(store, e) == 0) continue
            val crc = runCatching { crcOf(context, e)?.uppercase() }.getOrNull() ?: continue
            if (crc in SLOT_LABEL_IS_BOX) {
                runCatching { BoxArt.labelFile(store, e.name).delete() }
                runCatching { missFile(store, e.name).delete() }
            }
        }
        p.edit().putBoolean("slotBoxLabel1", true).apply()
    }

    /** 「探して見つからなかった印」を消す（自分で選んだラベルをやめたときなどに、すぐ探し直せるように） */
    fun clearMiss(store: RomStore, romName: String) {
        runCatching { missFile(store, romName).delete() }
    }

    /** 本物の PNG か（先頭の印だけ見る） */
    private fun isRealPng(f: File): Boolean = runCatching {
        if (!f.isFile || f.length() < 8) return@runCatching false
        val head = ByteArray(8)
        val read = f.inputStream().use { s ->
            var off = 0
            while (off < head.size) { val n = s.read(head, off, head.size - off); if (n <= 0) break; off += n }
            off
        }
        read == head.size && head.contentEquals(byteArrayOf(0x89.toByte(), 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A))
    }.getOrDefault(false)

    /**
     * 自動のラベルとして使えるファイルがあるか。
     * 3D のメニュー（Godot）は拡張子どおりの形式でないと読めないため、JPEG・WebP の
     * まま .label.png に保存された古いファイル（PNG への直しを入れる前の版が残したもの）は、
     * アプリ側（BitmapFactory）では読めてしまうのに棚では永遠に読めず、しかも「ある」扱いで
     * 取り直しもされなかった。PNG でないものは消して、無いものとして扱う
     */
    private fun usableLabelFile(store: RomStore, romName: String): Boolean {
        val f = BoxArt.labelFile(store, romName)
        if (!f.exists()) return false
        if (isRealPng(f)) return true
        runCatching { f.delete() }
        return false
    }

    /** 自動で探しに行くか：まだ無くて、最近（7日以内）探して見つからなかったのでもない。
     *  個別設定で選んだ置き場のラベルがあるときも探しに行かない（その選択がカートリッジ表示に出る） */
    fun shouldTry(context: Context, store: RomStore, romName: String): Boolean {
        if (usableLabelFile(store, romName)) return false
        if (RepoArt.hasChoiceLabel(context, store, romName)) return false
        val m = missFile(store, romName)
        return !m.exists() || System.currentTimeMillis() - m.lastModified() > WEEK
    }

    /** ラベルを取ってきて保存する（裏のスレッドで呼ぶ）。取れたら true */
    fun fetch(context: Context, store: RomStore, e: RomStore.RomEntry): Boolean {
        // 取得中の印（自動と手動で同じゲームを二重に取りに行かないため。ArtInFlight）
        val key = ArtInFlight.key(store, e.name, "label")
        if (!ArtInFlight.begin(key)) return hasLabel(context, store, e.name) // ほかが取得中
        try {
            return fetchNow(context, store, e)
        } finally {
            ArtInFlight.end(key)
        }
    }

    /** fetch の中身（取得中の印は fetch 側で取る） */
    private fun fetchNow(context: Context, store: RomStore, e: RomStore.RomEntry): Boolean {
        ArtNet.reset() // この取得での通信失敗の記録を消してから始める（印の判定用）
        val out = BoxArt.labelFile(store, e.name)
        // ロムハックの項目が名前で当たる ROM は、元のゲームのラベルより先に置き場のラベルを使う。
        // GBA のハックロムはヘッダーのゲームコードが元のゲームのままなので、この先の geon が
        // ゲームコードで元のゲームのラベルを返してしまい、置き場のロムハックのラベルが
        // 永遠に付かなかった（ポケットモンスター ソウルフレイム）。CRC で正規のダンプと
        // ぴったり合う ROM は従来通り元のゲームとして扱う（geon 優先の決定は不変）。
        // 当たった項目の取得に失敗したときは、別ゲームの画像を返しうる予備へは落とさず、
        // 見つからなかった印を残して次回取り直す（geon に項目があって取得だけ失敗した場合と同じ扱い）
        val hasChoice = RepoArt.hasChoiceLabel(context, store, e.name)
        val exact = if (hasChoice) null else runCatching { RomIdent.exactName(context, e) }.getOrNull()
        if (!hasChoice && exact == null) {
            val rhImage = runCatching { RepoArt.romhackLabelImage(context, e) }.getOrNull()
            if (rhImage != null) {
                // 既にそのラベルが付いているなら取り直さない
                if (usableLabelFile(store, e.name) &&
                    runCatching { RepoArt.autoLabelImage(context, store, e) }.getOrNull() == rhImage) {
                    // 専用ラベルが付いているのに「自分で選んだラベル」の自動保存分が
                    // 表示を塞いでいることがあるので、そちらも取り除く
                    runCatching { clearAutoSavedUserLabel(context, store, e) }
                    // 「既に付いている」扱いで終わったことも記録に残す（開始の記録が
                    // 無いことと「分岐が走らなかった」ことの切り分けのため。
                    // 「自分で選んだラベル」が残っているときだけ書く）
                    if (BoxArt.labelUserFile(store, e.name).exists()) {
                        runCatching { CrashLog.write(context, "romhack", "label branch: game=${e.name} image=$rhImage ok=true (already applied)") }
                    }
                    return true
                }
                // 取得の開始の記録（取得の途中でプロセスが終わっても、どの段まで
                // 進んだかが記録に残るように。結果の記録は下にある）
                runCatching { CrashLog.write(context, "romhack", "label branch fetch: game=${e.name} image=$rhImage") }
                val okRh = runCatching { RepoArt.fetchRomhackLabel(context, store, e) }.getOrDefault(false)
                val missRh = missFile(store, e.name)
                // 通信そのものができなかっただけのときは印を付けない（ボックス側と同じ区別。
                // 従来はラベル側にこの区別が無く、一時的な通信失敗でも 7 日間探し直さなかった）
                if (okRh) missRh.delete() else if (!ArtNet.wasFailed()) runCatching { missRh.parentFile?.mkdirs(); missRh.writeText(""); missRh.setLastModified(System.currentTimeMillis()) }
                // 発火の記録（ロムハック優先の分岐が実機で動いたか・取れたかをログで確かめられるように）
                runCatching { CrashLog.write(context, "romhack", "label branch: game=${e.name} image=$rhImage ok=$okRh") }
                // 専用ラベルが取れたら、「自分で選んだラベル」の自動保存分（元のゲームの
                // ラベルが確認なしで付いた分）が表示を塞がないよう取り除く
                if (okRh) runCatching { clearAutoSavedUserLabel(context, store, e) }
                return okRh
            }
            // 分岐を見送った理由を記録する（項目が当たらなかった場合と区別するため。
            // v1.0.43 の実機では、索引が読めないことが原因で分岐が見送られ続け、
            // 記録が何も残らなかった）。対象はロムハック項目に当たるゲームだけ
            // （振り分けの当たりの判定と同じ関数で見る。通常のゲームでは何も残さない）
            if (runCatching { !RepoArt.labelIndexAvailable(context) }.getOrDefault(false)) {
                runCatching { CrashLog.write(context, "romhack", "label branch skipped: game=${e.name} reason=index unavailable") }
            } else if (runCatching { RepoArt.romhackLabelNameHit(context, e.nameWithoutExtension) }.getOrDefault(false) ||
                runCatching { RepoArt.romhackLabelRecordHit(context, store, e) }.getOrDefault(false)) {
                // 索引は読めるのに項目が引けなかった（照合の途中で例外が null に
                // 化けた場合を含む）。振り分けは当たっているのに分岐に入らない形
                runCatching { CrashLog.write(context, "romhack", "label branch skipped: game=${e.name} reason=no-entry") }
            }
        } else if (runCatching { RepoArt.romhackLabelNameHit(context, e.nameWithoutExtension) }.getOrDefault(false) ||
            runCatching { RepoArt.romhackLabelRecordHit(context, store, e) }.getOrDefault(false)) {
            // 門番（選んだ置き場のラベルがある／CRC が正規のダンプと一致）で分岐に
            // 入らなかった場合も、ロムハック項目に当たるゲームなら理由を残す
            // （従来はこの形の見送りには記録が一切無かった）
            val reason = if (hasChoice) "choice-label" else "exact-name"
            runCatching { CrashLog.write(context, "romhack", "label branch skipped: game=${e.name} reason=$reason") }
        }
        if (usableLabelFile(store, e.name)) return true
        // 個別設定で選んだ置き場のラベルがあるときは、それがカートリッジ表示に出るので探し直さない
        if (RepoArt.hasChoiceLabel(context, store, e.name)) return true
        val ok = runCatching {
            val dn = BoxArt.datName(context, e)
            // まず geon のラベル集から取る（CRC32・型番で引く。索引は libretro-database の型番の表から
            // このアプリ用に作ったもので、別々のゲームが同じラベルになることはないと照合済み）
            // geon に項目があるのにダウンロードだけ失敗した（通信の混雑・タイムアウト等）場合は、
            // 予備の取得元へ落とさない。予備（slot.）はサーバー側で別ゲームの画像を返すことが
            // 実物で確認できており、混雑時に落とすと誤ったラベルがそのまま保存され、二度と
            // 取り直されない（保存済みのラベルは正しいものとして扱われ続ける）ため。
            // この場合は「見つからなかった」として印を残し、次回 geon から取り直す
            // geon の索引自体が読めなかった場合も、予備へは落とさず取り直し対象にする
            // （索引が読めない＝ geon に項目があるかどうか自体が分からないため）
            if (runCatching { index(context) }.getOrNull() == null) return@runCatching false
            val geonUrl = runCatching { findUrl(context, e, dn) }.getOrNull()
            if (geonUrl != null) {
                val fromGeon = runCatching {
                    downloadPng(context, geonUrl, store.saveKey(e.name) + "_" + Thread.currentThread().id, out)
                }.getOrDefault(false)
                // 置き場のラベルとの紐付け（カートリッジの色）が、置き場以外のラベルに効かないよう印を残す
                if (fromGeon) { runCatching { RepoArt.clearAutoLabel(context, store, e) }; return@runCatching true }
                return@runCatching false
            }
            // geon に無いときだけ slot. の素材サーバーから取る（CRC で引く）。
            // slot. 側のデータは、別々のゲーム（ドラゴンクエストモンスターズ2 のルカとイル等）を同じ画像に
            // まとめていることが実物で確認できたので、geon より先には使わない（v1.13.0 で先にしたのを戻す）
            // ただし、slot. が箱の絵をラベルとして登録しているソフト（SLOT_LABEL_IS_BOX）は使わない
            val slot = if (crcOf(context, e)?.uppercase() in SLOT_LABEL_IS_BOX) null
                else runCatching { SlotArt.label(context, e, SlotArt.regionOf(dn ?: e.name)) }.getOrNull()
            if (slot != null && SlotArt.savePng(slot, out)) { runCatching { RepoArt.clearAutoLabel(context, store, e) }; return@runCatching true }
            // geon にも slot. にも無いときは、自前の画像置き場（mgba-art-labels）から取る
            if (runCatching { RepoArt.fetchLabel(context, store, e) }.getOrDefault(false)) return@runCatching true
            // 最後に、自前の画像置き場のカスタム（型番・CRC で登録されたもの）を試す。
            // 既存の取得元より先には使わない（カスタムを本来のラベルより優先するかは未決定）
            if (runCatching { RepoArt.fetchCustomLabel(context, store, e) }.getOrDefault(false)) return@runCatching true
            false
        }.getOrDefault(false)
        val miss = missFile(store, e.name)
        // 通信そのものができなかっただけのときは印を付けない（ボックス側と同じ区別）
        if (ok) miss.delete() else if (!ArtNet.wasFailed()) runCatching { miss.parentFile?.mkdirs(); miss.writeText(""); miss.setLastModified(System.currentTimeMillis()) }
        return ok
    }

    /**
     * AVIF を読む：Android 12 以降は Android の機能で。読めない端末（Android 11 以前など）は
     * アプリに入れた AVIF の部品（avif-coder）で読む
     */
    private fun decodeAvif(f: File): Bitmap? {
        // 寸法だけ先に読み、間引いてからデコードする（原寸デコードは、大寸法の
        // 画像でメモリ確保に失敗し得るため。ShellImport の decodeLimited と同じ作法。
        // 呼び出し側は長い辺 1024 へ縮小するので、読みもその物差しに合わせる）
        val o = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(f.absolutePath, o)
        if (o.outWidth > 0) {
            var s = 1
            while (maxOf(o.outWidth, o.outHeight) / (s * 2) >= 1024) s *= 2
            BitmapFactory.decodeFile(f.absolutePath, BitmapFactory.Options().apply { inSampleSize = s })?.let { return it }
        }
        return runCatching { AvifDecode.decodeBounded(f.readBytes(), 1024) }.getOrNull()
    }

    private fun download(url: String, readTimeout: Int): ByteArray? {
        val c = URL(url).openConnection() as HttpURLConnection
        c.connectTimeout = 8000
        c.readTimeout = readTimeout
        c.setRequestProperty("User-Agent", "mGBA-for-Android")
        return try {
            // 索引でもラベルでも 32MB を超えることはない。際限なく読み続けて落ちないよう上限を付ける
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
        } catch (e: java.io.IOException) {
            // 通信そのものができなかった（見つからなかったのではない）。ラベル側の
            // 「見つからなかった印」を付けるかの判定（ArtNet）用に記録してから投げ直す
            ArtNet.noteFailure()
            throw e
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
