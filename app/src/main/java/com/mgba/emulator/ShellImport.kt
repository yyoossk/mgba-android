package com.mgba.emulator

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Color
import android.graphics.RectF
import android.graphics.pdf.PdfRenderer
import android.net.Uri
import android.os.ParcelFileDescriptor
import android.provider.DocumentsContract
import android.provider.OpenableColumns
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.util.zip.ZipInputStream
import kotlin.math.max
import kotlin.math.min

/**
 * スキンを読み込んで、このアプリの形（Shell の skin.json と画像）に変える。
 *   ・Delta（iOS）の .deltaskin：info.json（ボタン・画面の場所）と PDF・PNG の絵
 *   ・RetroArch のオーバーレイ：.cfg と画像（zip にまとめたもの、またはフォルダ）。画面の場所は絵の透明な所から探す
 *   ・Pizza Boy などの画像のスキン、ただの画像：絵だけを使い、ボタンはいつもの画面のボタンを上に重ねる
 */
object ShellImport {
    class Result(val id: String?, val name: String?, val error: Int?)

    /** 読み込んだスキンをすぐ使う（GB 用・GBA 用のうち、使えるほう） */
    fun useImported(context: Context, id: String) {
        Shell.forget(id)
        val skin = Shell.imported(context).firstOrNull { it.first == id }
        val e = GameConfig.globalPrefs(context).edit()
        if (skin?.third?.first != false) e.putString(Shell.prefKey(false), id)
        if (skin?.third?.second != false) e.putString(Shell.prefKey(true), id)
        e.apply()
    }

    private val IMAGE_EXT = setOf("png", "jpg", "jpeg", "webp")
    private const val MAX_TOTAL = 300L * 1024 * 1024

    private fun displayName(context: Context, uri: Uri): String =
        runCatching {
            context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { c -> if (c.moveToFirst()) c.getString(0) else null }
        }.getOrNull() ?: uri.lastPathSegment?.substringAfterLast('/') ?: "skin"

    /** zip を取り出す（外に書き出そうとする名前は無視） */
    private fun unzip(input: java.io.InputStream, dest: File): Boolean {
        var total = 0L
        var any = false
        ZipInputStream(input.buffered()).use { z ->
            while (true) {
                val e = z.nextEntry ?: break
                val name = e.name.replace('\\', '/')
                if (e.isDirectory || name.startsWith("__MACOSX/") || name.substringAfterLast('/').startsWith("._")) continue
                val out = File(dest, name).canonicalFile
                if (!out.path.startsWith(dest.canonicalPath + File.separator)) continue
                out.parentFile?.mkdirs()
                out.outputStream().use { o ->
                    val buf = ByteArray(65536)
                    while (true) {
                        val n = z.read(buf)
                        if (n <= 0) break
                        total += n
                        if (total > MAX_TOTAL) return false
                        o.write(buf, 0, n)
                    }
                }
                any = true
            }
        }
        return any
    }

    /** 写しながら数え、上限を超えたら中断して -1 を返す。戻り値は実際に写した量 */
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

    fun importFile(context: Context, uri: Uri): Result {
        val name = displayName(context, uri)
        val tmp = File(context.cacheDir, "skinimp/" + System.currentTimeMillis()).apply { mkdirs() }
        try {
            val head = context.contentResolver.openInputStream(uri)?.use { s -> ByteArray(4).also { s.read(it) } } ?: return Result(null, null, R.string.shell_import_failed)
            val isZip = head[0] == 'P'.code.toByte() && head[1] == 'K'.code.toByte()
            if (isZip) {
                val ok = context.contentResolver.openInputStream(uri)?.use { unzip(it, tmp) } ?: false
                if (!ok) return Result(null, null, R.string.shell_import_failed)
            } else {
                val ext = name.substringAfterLast('.', "").lowercase()
                if (ext == "cfg") return Result(null, null, R.string.shell_import_cfg_alone)
                val ok = context.contentResolver.openInputStream(uri)?.use { s -> File(tmp, name).outputStream().use { o -> copyCapped(s, o, MAX_TOTAL) >= 0 } } ?: false
                if (!ok) return Result(null, null, R.string.shell_import_failed)
            }
            return convert(context, tmp, name.substringBeforeLast('.'))
        } catch (e: Throwable) {
            return Result(null, null, R.string.shell_import_failed)
        } finally {
            tmp.deleteRecursively()
        }
    }

    fun importFolder(context: Context, tree: Uri): Result {
        val tmp = File(context.cacheDir, "skinimp/" + System.currentTimeMillis()).apply { mkdirs() }
        try {
            val rootId = DocumentsContract.getTreeDocumentId(tree)
            var total = 0L
            // 上限で打ち切った印：立っていたら欠けたまま成功にせず、失敗に倒す（zip 経路・単体ファイル経路と同じ）
            var overLimit = false
            fun walk(docId: String, dir: File, depth: Int) {
                val children = DocumentsContract.buildChildDocumentsUriUsingTree(tree, docId)
                context.contentResolver.query(children, arrayOf(DocumentsContract.Document.COLUMN_DOCUMENT_ID, DocumentsContract.Document.COLUMN_DISPLAY_NAME,
                    DocumentsContract.Document.COLUMN_MIME_TYPE, DocumentsContract.Document.COLUMN_SIZE), null, null, null)?.use { c ->
                    while (c.moveToNext()) {
                        if (overLimit) return
                        val id = c.getString(0)
                        val n = c.getString(1) ?: continue
                        if (n.contains('/') || n.startsWith(".")) continue
                        if (c.getString(2) == DocumentsContract.Document.MIME_TYPE_DIR) {
                            if (depth < 5) walk(id, File(dir, n).apply { mkdirs() }, depth + 1)
                            continue
                        }
                        val ext = n.substringAfterLast('.', "").lowercase()
                        if (ext !in IMAGE_EXT && ext != "cfg" && ext != "json" && ext != "pdf") continue
                        // 申告サイズで先に確かめ、実際に写した量でも数える（申告が小さくても上限で止まる）
                        if (total + c.getLong(3) > MAX_TOTAL) { overLimit = true; return }
                        val dst = File(dir, n)
                        val written = context.contentResolver.openInputStream(DocumentsContract.buildDocumentUriUsingTree(tree, id))?.use { s ->
                            dst.outputStream().use { o -> copyCapped(s, o, MAX_TOTAL - total) }
                        } ?: 0L
                        if (written < 0) { dst.delete(); overLimit = true; return }
                        total += written
                    }
                }
            }
            walk(rootId, tmp, 0)
            if (overLimit) return Result(null, null, R.string.shell_import_failed)
            val name = rootId.substringAfterLast(':').substringAfterLast('/').ifEmpty { "skin" }
            return convert(context, tmp, name)
        } catch (e: Throwable) {
            return Result(null, null, R.string.shell_import_failed)
        } finally {
            tmp.deleteRecursively()
        }
    }

    private fun convert(context: Context, src: File, fallbackName: String): Result {
        val files = src.walkTopDown().filter { it.isFile }.toList()
        val out = File(Shell.dir(context), "s" + System.currentTimeMillis())
        out.mkdirs()
        val r = runCatching {
            val info = files.firstOrNull { it.name.equals("info.json", true) }
            val cfgs = files.filter { it.extension.equals("cfg", true) && it.readText().contains("overlays") }
            when {
                info != null -> delta(info, out, fallbackName)
                cfgs.isNotEmpty() -> retroArch(cfgs, out, fallbackName)
                else -> images(files, out, fallbackName)
            }
        }.getOrElse { Result(null, null, R.string.shell_import_failed) }
        if (r.id == null) out.deleteRecursively()
        return r
    }

    // ---- 絵の保存・画面の場所を探す ----
    private fun savePng(b: Bitmap, f: File) { f.outputStream().use { b.compress(Bitmap.CompressFormat.PNG, 100, it) } }

    private fun decodeLimited(f: File, maxSide: Int = 3200): Bitmap? {
        val o = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(f.path, o)
        if (o.outWidth <= 0) return null
        var s = 1
        while (max(o.outWidth, o.outHeight) / s > maxSide) s *= 2
        return BitmapFactory.decodeFile(f.path, BitmapFactory.Options().apply { inSampleSize = s })
    }

    private fun renderPdf(f: File, targetW: Int): Bitmap? {
        val pfd = ParcelFileDescriptor.open(f, ParcelFileDescriptor.MODE_READ_ONLY)
        val r = try { PdfRenderer(pfd) } catch (e: Throwable) { pfd.close(); return null }
        try {
            if (r.pageCount == 0) return null
            val p = r.openPage(0)
            try {
                // decodeLimited と同じ最大辺 3200 の物差し：高さが超える場合は縦横比を保って横幅を比例で縮める
                var w = targetW
                var h = targetW.toLong() * p.height / max(1, p.width)
                if (h > 3200) { w = (targetW.toLong() * 3200 / h).toInt().coerceAtLeast(1); h = 3200 }
                val b = Bitmap.createBitmap(w, h.toInt().coerceAtLeast(1), Bitmap.Config.ARGB_8888)
                p.render(b, null, null, PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY)
                return b
            } finally { p.close() }
        } finally { r.close(); pfd.close() }
    }

    /**
     * 絵の中で、ゲームの画面を出す所を探す：いちばん大きな透明の四角（なければ真っ黒の四角）。
     * 見つからなければ null。返すのは絵の座標
     */
    fun findHole(b: Bitmap, transparentOnly: Boolean = false): RectF? {
        val cols = 120
        val cell = max(1f, b.width / cols.toFloat())
        val rows = max(1, (b.height / cell).toInt())
        fun scan(test: (Int) -> Boolean): RectF? {
            val hgt = IntArray(cols)
            var best = 0; var bl = 0; var br = 0; var bt = 0; var bb = 0
            for (y in 0 until rows) {
                val py = ((y + 0.5f) * cell).toInt().coerceIn(0, b.height - 1)
                for (x in 0 until cols) {
                    val px = ((x + 0.5f) * cell).toInt().coerceIn(0, b.width - 1)
                    hgt[x] = if (test(b.getPixel(px, py))) hgt[x] + 1 else 0
                }
                // 棒グラフの中のいちばん大きな四角
                val st = ArrayDeque<Int>()
                for (x in 0..cols) {
                    val hcur = if (x == cols) 0 else hgt[x]
                    while (st.isNotEmpty() && hgt[st.last()] >= hcur) {
                        val top = st.removeLast()
                        val left = if (st.isEmpty()) 0 else st.last() + 1
                        val area = hgt[top] * (x - left)
                        if (area > best) { best = area; bl = left; br = x; bb = y + 1; bt = y + 1 - hgt[top] }
                    }
                    st.addLast(x)
                }
            }
            if (best < cols * rows * 0.06f) return null
            return RectF(bl * cell, bt * cell, br * cell, bb * cell)
        }
        return scan { Color.alpha(it) < 40 }
            ?: if (transparentOnly) null else scan { Color.alpha(it) > 200 && Color.red(it) < 18 && Color.green(it) < 18 && Color.blue(it) < 18 }
    }

    // ---- Delta ----
    private fun delta(info: File, out: File, fallbackName: String): Result {
        val dir = info.parentFile!!
        val j = JSONObject(info.readText())
        val gt = j.optString("gameTypeIdentifier", "").lowercase()
        val systems = when {
            gt.endsWith(".gba") -> listOf("gba")
            gt.endsWith(".gbc") || gt.endsWith(".gb") -> listOf("gb")
            else -> return Result(null, null, R.string.shell_import_unsupported)
        }
        val reps = j.optJSONObject("representations") ?: return Result(null, null, R.string.shell_import_failed)
        // 定義の置き場所：ふつうは iphone の edgeToEdge・standard、ipad の standard。
        // 折りたたみ端末向け（Duo など）のスキンは outer・inner・cover の下にだけ定義があり、
        // ipad の edgeToEdge にだけあるものもあるので、そちらも予備として見る。
        // この並びが、向きごとの探索の優先順位になる（orient が向き専用に順に探す）
        val devices = listOfNotNull(
            reps.optJSONObject("iphone")?.optJSONObject("edgeToEdge"),
            reps.optJSONObject("iphone")?.optJSONObject("standard"),
            reps.optJSONObject("ipad")?.optJSONObject("standard"),
            reps.optJSONObject("iphone")?.optJSONObject("outer"),
            reps.optJSONObject("iphone")?.optJSONObject("inner"),
            reps.optJSONObject("iphone")?.optJSONObject("cover"),
            reps.optJSONObject("ipad")?.optJSONObject("edgeToEdge"),
            reps.optJSONObject("ipad")?.optJSONObject("outer"),
            reps.optJSONObject("ipad")?.optJSONObject("inner"),
            reps.optJSONObject("ipad")?.optJSONObject("cover"),
        )
        // 向き専用の探索：縦向きは縦向きの定義だけを、横向きは横向きの定義だけを、
        // 置き場所の優先順位どおりに全か所から探し、レイアウトを作れる最初の定義を使う。
        // 縦と横が別々の置き場所に書かれているスキンでも、両方を拾える。
        fun orient(key: String, file: String, targetW: Int): Shell.OutLayout? {
            for (dev in devices) {
                val o = dev.optJSONObject(key) ?: continue
                val ms = o.optJSONObject("mappingSize") ?: continue
                val mw = ms.optDouble("width").toFloat()
                val mh = ms.optDouble("height").toFloat()
                if (mw <= 0 || mh <= 0) continue
                val assets = o.optJSONObject("assets")
                val bmp: Bitmap? = assets?.let { a ->
                    val pdf = a.optString("resizable", "")
                    if (pdf.isNotEmpty()) File(dir, pdf).takeIf { it.exists() }?.let { renderPdf(it, targetW) }
                    else listOf("large", "medium", "small").firstNotNullOfOrNull { k -> a.optString(k, "").takeIf { it.isNotEmpty() }?.let { File(dir, it) }?.takeIf { it.exists() } }?.let { decodeLimited(it) }
                }
                bmp?.let { savePng(it, File(out, file)) }
                val defE = o.optJSONObject("extendedEdges")
                fun edges(e: JSONObject?) = (e ?: defE)?.let { floatArrayOf(it.optDouble("top", 0.0).toFloat(), it.optDouble("bottom", 0.0).toFloat(), it.optDouble("left", 0.0).toFloat(), it.optDouble("right", 0.0).toFloat()) }
                val items = ArrayList<Shell.OutItem>()
                val arr = o.optJSONArray("items") ?: JSONArray()
                for (i in 0 until arr.length()) {
                    val it = arr.getJSONObject(i)
                    val fr = it.optJSONObject("frame") ?: continue
                    val f = RectF(fr.optDouble("x").toFloat(), fr.optDouble("y").toFloat(), (fr.optDouble("x") + fr.optDouble("width")).toFloat(), (fr.optDouble("y") + fr.optDouble("height")).toFloat())
                    val inputs = it.opt("inputs")
                    if (inputs is JSONArray) {
                        var k = 0
                        for (n in 0 until inputs.length()) k = k or Shell.keyOf(inputs.getString(n))
                        if (k != 0) items += Shell.OutItem(k, false, f, edges(it.optJSONObject("extendedEdges")))
                    } else if (inputs is JSONObject && inputs.has("up") && inputs.has("left")) {
                        items += Shell.OutItem(0, true, f, edges(it.optJSONObject("extendedEdges")))
                    }
                }
                val sc = o.optJSONArray("screens")?.optJSONObject(0)?.optJSONObject("outputFrame") ?: o.optJSONObject("gameScreenFrame")
                val screen = sc?.let { RectF(it.optDouble("x").toFloat(), it.optDouble("y").toFloat(), (it.optDouble("x") + it.optDouble("width")).toFloat(), (it.optDouble("y") + it.optDouble("height")).toFloat()) }
                // 画面の場所が書いていない Delta スキンは「操作だけの台」として扱うのが Delta の決め方で、
                // ゲームは台の上の空きに出る。絵の透明な所を画面とみなすと、横向きの台（絵のほとんどが透明で
                // 操作が左右に寄る作り）で大きな透明部分を画面と誤判定するため、定義どおり screens だけを見る
                return Shell.OutLayout(mw, mh, if (bmp != null) file else null, screen, items, items.isEmpty())
            }
            return null
        }
        val p = orient("portrait", "p.png", 1440)
        val l = orient("landscape", "l.png", 2560)
        if (p == null && l == null) return Result(null, null, R.string.shell_import_failed)
        val name = j.optString("name", fallbackName).ifEmpty { fallbackName }
        Shell.writeSkin(out, name, systems, p, l)
        return Result("i:" + out.name, name, null)
    }

    // ---- RetroArch のオーバーレイ ----
    private fun parseCfg(f: File): Map<String, String> {
        val m = HashMap<String, String>()
        for (raw in f.readLines()) {
            val line = raw.substringBefore('#').trim()
            val eq = line.indexOf('=')
            if (eq <= 0) continue
            m[line.substring(0, eq).trim().lowercase()] = line.substring(eq + 1).trim().trim('"')
        }
        return m
    }

    private fun retroArch(cfgs: List<File>, out: File, fallbackName: String): Result {
        class Cand(val cfg: File, val m: Map<String, String>, val idx: Int, val portrait: Boolean, val descs: Int)
        val cands = ArrayList<Cand>()
        for (cfg in cfgs) {
            val m = parseCfg(cfg)
            val n = m["overlays"]?.toIntOrNull() ?: continue
            for (i in 0 until n) {
                val p = "overlay$i"
                val nm = (m["${p}_name"] ?: "").lowercase() + " " + cfg.name.lowercase()
                val img = m["${p}_overlay"]?.let { File(cfg.parentFile, it) }?.takeIf { it.exists() }
                var portrait = when {
                    nm.contains("portrait") -> true
                    nm.contains("landscape") -> false
                    else -> null
                }
                if (portrait == null && img != null) {
                    val o = BitmapFactory.Options().apply { inJustDecodeBounds = true }
                    BitmapFactory.decodeFile(img.path, o)
                    portrait = o.outHeight > o.outWidth
                }
                if (nm.contains("hide") || nm.contains("hidden")) continue
                cands += Cand(cfg, m, i, portrait ?: true, m["${p}_descs"]?.toIntOrNull() ?: 0)
            }
        }
        fun build(c: Cand?, file: String): Shell.OutLayout? {
            c ?: return null
            val p = "overlay${c.idx}"
            val m = c.m
            val dir = c.cfg.parentFile!!
            val bgFile = m["${p}_overlay"]?.let { File(dir, it) }?.takeIf { it.exists() }
            val bg = bgFile?.let { decodeLimited(it) }
            val w = bg?.width?.toFloat() ?: if (c.portrait) 1080f else 1920f
            val h = bg?.height?.toFloat() ?: if (c.portrait) 1920f else 1080f
            // 元の絵の大きさ（間引いて読んだときの割合）
            val scale = bgFile?.let { f ->
                val o = BitmapFactory.Options().apply { inJustDecodeBounds = true }
                BitmapFactory.decodeFile(f.path, o)
                if (o.outWidth > 0) w / o.outWidth else 1f
            } ?: 1f
            bg?.let { savePng(it, File(out, file)) }
            val normalized = m["${p}_normalized"].equals("true", true)
            val items = ArrayList<Shell.OutItem>()
            for (k in 0 until c.descs) {
                val v = m["${p}_desc$k"] ?: continue
                val parts = v.split(',').map { it.trim() }
                if (parts.size < 6) continue
                val names = parts[0].split('|')
                val dpad = names.any { it.startsWith("analog_") }
                var keys = 0
                for (nm in names) keys = keys or Shell.keyOf(nm)
                if (keys == 0 && !dpad) continue
                var cx = parts[1].toFloatOrNull() ?: continue
                var cy = parts[2].toFloatOrNull() ?: continue
                var rw = parts[4].toFloatOrNull() ?: continue
                var rh = parts[5].toFloatOrNull() ?: continue
                if (normalized) { cx *= w; cy *= h; rw *= w; rh *= h } else { cx *= scale; cy *= scale; rw *= scale; rh *= scale }
                val f = RectF(cx - rw, cy - rh, cx + rw, cy + rh)
                val imgName = m["${p}_desc${k}_overlay"]?.let { File(dir, it) }?.takeIf { it.exists() }?.let { src ->
                    val dst = "d${c.idx}_$k.png"
                    decodeLimited(src, 1024)?.let { b -> savePng(b, File(out, dst)); dst }
                }
                val pad = min(f.width(), f.height()) * 0.15f
                items += Shell.OutItem(keys, dpad, f, floatArrayOf(pad, pad, pad, pad), imgName)
            }
            val screen = bg?.let { findHole(it) }
            return Shell.OutLayout(w, h, if (bg != null) file else null, screen, items, items.isEmpty())
        }
        val pc = cands.filter { it.portrait }.maxByOrNull { it.descs }
        val lc = cands.filter { !it.portrait }.maxByOrNull { it.descs }
        val p = build(pc, "p.png")
        val l = build(lc, "l.png")
        if (p == null && l == null) return Result(null, null, R.string.shell_import_failed)
        Shell.writeSkin(out, fallbackName, emptyList(), p, l)
        return Result("i:" + out.name, fallbackName, null)
    }

    // ---- 画像だけのスキン（Pizza Boy の背景など） ----
    private fun images(files: List<File>, out: File, fallbackName: String): Result {
        class Img(val f: File, val w: Int, val h: Int)
        val imgs = files.filter { it.extension.lowercase() in IMAGE_EXT }.mapNotNull { f ->
            val o = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeFile(f.path, o)
            if (o.outWidth > 0) Img(f, o.outWidth, o.outHeight) else null
        }
        if (imgs.isEmpty()) return Result(null, null, R.string.shell_import_failed)
        fun pick(portrait: Boolean): Img? {
            val words = if (portrait) listOf("portrait", "port", "vertical") else listOf("landscape", "land", "horizontal")
            val fit = imgs.filter { if (portrait) it.h > it.w else it.w >= it.h }
            return fit.firstOrNull { i -> words.any { i.f.name.lowercase().contains(it) } } ?: fit.maxByOrNull { it.w.toLong() * it.h }
        }
        fun build(i: Img?, file: String): Shell.OutLayout? {
            i ?: return null
            // 小さな画像（ボタンの絵など）は背景にしない
            if (max(i.w, i.h) < 600) return null
            val b = decodeLimited(i.f) ?: return null
            savePng(b, File(out, file))
            return Shell.OutLayout(b.width.toFloat(), b.height.toFloat(), file, findHole(b), emptyList(), true)
        }
        val p = build(pick(true), "p.png")
        val l = build(pick(false), "l.png")
        if (p == null && l == null) return Result(null, null, R.string.shell_import_failed)
        Shell.writeSkin(out, fallbackName, emptyList(), p, l)
        return Result("i:" + out.name, fallbackName, null)
    }
}
