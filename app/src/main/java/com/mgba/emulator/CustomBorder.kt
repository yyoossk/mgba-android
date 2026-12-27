package com.mgba.emulator

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.PorterDuff
import android.graphics.PorterDuffXfermode
import android.graphics.RectF
import android.net.Uri
import org.json.JSONObject
import java.io.File
import kotlin.math.abs
import kotlin.math.max

/**
 * ゲームごとの「自分で選んだ枠」（個人が作った枠の画像）。
 *
 *   取り込み：画像（PNG・JPEG・WebP など）を選ぶと、画面を入れる場所（穴）を探して、アプリの中（borders）にしまう。
 *     穴の探し方：透明なところ → 真っ黒な四角 → どちらも無くて縦横比がスーパーゲームボーイの枠（256×224）と同じなら、その画面の位置。
 *     穴は透明にしておく（そこからゲームの画面が見える）。
 *   ゲームの設定「画面の枠」で選ぶと、そのゲームを遊ぶときに、枠の穴にゲームの画面を縦横比を保って入れる。
 */
object CustomBorder {
    class Border(val bitmap: Bitmap, val hole: RectF) // hole は 0〜1 の割合

    fun dir(context: Context) = UserData.dir(context, "borders")

    /** 取り込んである枠（名前の順） */
    fun list(context: Context): List<String> =
        dir(context).listFiles { f -> f.name.endsWith(".png") }?.map { it.name.removeSuffix(".png") }?.sorted() ?: emptyList()

    private fun png(context: Context, name: String) = File(dir(context), "$name.png")
    private fun meta(context: Context, name: String) = File(dir(context), "$name.json")

    private val cache = HashMap<String, Border?>()

    fun load(context: Context, name: String?): Border? {
        if (name.isNullOrEmpty()) return null
        cache[name]?.let { return it }
        val f = png(context, name)
        val m = meta(context, name)
        if (!f.exists() || !m.exists()) return null
        val b = runCatching {
            val j = JSONObject(m.readText())
            val bmp = BitmapFactory.decodeFile(f.absolutePath) ?: return null
            Border(bmp, RectF(j.getDouble("l").toFloat(), j.getDouble("t").toFloat(), j.getDouble("r").toFloat(), j.getDouble("b").toFloat()))
        }.getOrNull()
        cache[name] = b
        return b
    }

    /** 一覧に出す小さい見本 */
    fun preview(context: Context, name: String, maxSide: Int): Bitmap? = runCatching {
        val f = png(context, name)
        val o = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(f.absolutePath, o)
        var s = 1
        while (max(o.outWidth, o.outHeight) / (s * 2) >= maxSide) s *= 2
        BitmapFactory.decodeFile(f.absolutePath, BitmapFactory.Options().apply { inSampleSize = s })
    }.getOrNull()

    fun delete(context: Context, name: String) {
        png(context, name).delete()
        meta(context, name).delete()
        cache.remove(name)
    }

    sealed class Result {
        class Ok(val name: String) : Result()
        object NoImage : Result()
        object NoHole : Result()
    }

    /** 取り込みで受け付けるファイルの上限（他の取り込み経路と同じ 16MB） */
    private const val MAX_IMPORT_BYTES = 16 * 1024 * 1024

    /** 選ばれたファイルを上限つきで読む（巨大なファイルや読めないファイルで落ちないように。他の取り込み経路と同じ作法） */
    private fun readCapped(context: Context, uri: Uri): ByteArray? = runCatching {
        context.contentResolver.openInputStream(uri)?.use { input ->
            val out = java.io.ByteArrayOutputStream()
            val buf = ByteArray(64 * 1024)
            var total = 0
            var bytes: ByteArray? = null
            while (true) {
                val n = input.read(buf)
                if (n < 0) { bytes = out.toByteArray(); break }
                total += n
                if (total > MAX_IMPORT_BYTES) break
                out.write(buf, 0, n)
            }
            bytes
        }
    }.getOrNull()

    /** 画像を取り込む（重いので裏で呼ぶ） */
    fun import(context: Context, uri: Uri): Result {
        val bytes = readCapped(context, uri) ?: return Result.NoImage
        val o = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size, o)
        if (o.outWidth <= 0 || o.outHeight <= 0) return Result.NoImage
        var s = 1
        while (max(o.outWidth, o.outHeight) / s > 4096) s *= 2
        val src = BitmapFactory.decodeByteArray(bytes, 0, bytes.size, BitmapFactory.Options().apply { inSampleSize = s; inMutable = true })
            ?: return Result.NoImage
        val bmp = if (src.isMutable && src.config == Bitmap.Config.ARGB_8888) src else src.copy(Bitmap.Config.ARGB_8888, true)
        val w = bmp.width.toFloat()
        val h = bmp.height.toFloat()
        // 穴を探す
        var hole = ShellImport.findHole(bmp)
        if (hole == null && abs(w / h - 256f / 224f) < 0.02f) {
            hole = RectF(48f / 256f * w, 40f / 224f * h, 208f / 256f * w, 184f / 224f * h)
        }
        if (hole == null) return Result.NoHole
        // 穴を透明にする（黒い四角のときも、そこからゲームが見えるように）
        Canvas(bmp).drawRect(hole, Paint().apply { xfermode = PorterDuffXfermode(PorterDuff.Mode.CLEAR) })
        // 名前（ファイルの名前から。同じ名前があれば番号を付ける）
        val base = (displayName(context, uri) ?: "border").substringBeforeLast('.')
            .replace(Regex("[\\\\/:*?\"<>|]"), "_").trim().ifEmpty { "border" }.take(60)
        var name = base
        var n = 2
        while (png(context, name).exists()) name = "$base ($n)".also { n++ }
        png(context, name).outputStream().use { bmp.compress(Bitmap.CompressFormat.PNG, 100, it) }
        meta(context, name).writeText(JSONObject()
            .put("l", (hole.left / w).toDouble()).put("t", (hole.top / h).toDouble())
            .put("r", (hole.right / w).toDouble()).put("b", (hole.bottom / h).toDouble()).toString())
        cache.remove(name)
        return Result.Ok(name)
    }

    private fun displayName(context: Context, uri: Uri): String? {
        if (Folders.isFile(uri)) return uri.lastPathSegment
        return runCatching {
            context.contentResolver.query(uri, arrayOf(android.provider.OpenableColumns.DISPLAY_NAME), null, null, null)?.use { c ->
                if (c.moveToFirst()) c.getString(0) else null
            }
        }.getOrNull()
    }
}
