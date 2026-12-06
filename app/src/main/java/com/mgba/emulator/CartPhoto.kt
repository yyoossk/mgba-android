package com.mgba.emulator

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.PorterDuff
import android.graphics.PorterDuffXfermode
import android.graphics.Shader
import android.graphics.Typeface
import android.text.Layout
import android.text.StaticLayout
import android.text.TextPaint
import android.text.TextUtils
import org.json.JSONObject
import kotlin.math.hypot
import kotlin.math.max

/**
 * カートリッジの写真からカートリッジの絵を作る。写真はすべて真正面を向くように直してある（向きがそろう）。
 *   assets/carts/<色の id>.webp：その色のカートリッジの写真（背景を切り抜いたもの）
 *   assets/carts/<色の id>_label.png：ラベルを貼る所（白いほど貼る）
 *   assets/carts/carts.json：ラベルの四すみ（左上・右上・右下・左下）と、本体の明るさの真ん中の値
 * 写真のない色は、同じ形の写真の明るさを保ったまま色を塗り替える（透けている色はクリアの写真に色を付ける）。
 * ラベルの所には、ゲームの絵（ボックスアート・画面写真）を写真の傾きに合わせて貼る。
 */
object CartPhoto {
    private class Base(val body: Bitmap, val mask: Bitmap, val quad: FloatArray, val lb: Float)

    private val bases = HashMap<String, Base>()
    private var metaAll: JSONObject? = null

    private fun meta(context: Context): JSONObject = metaAll ?: JSONObject(context.assets.open("carts/carts.json").bufferedReader().readText()).also { metaAll = it }

    private fun base(context: Context, kind: String): Base = bases.getOrPut(kind) {
        val meta = meta(context).getJSONObject(kind)
        val q = meta.getJSONArray("label")
        val opts = BitmapFactory.Options().apply { inPreferredConfig = Bitmap.Config.ARGB_8888 }
        val body = context.assets.open("carts/$kind.webp").use { BitmapFactory.decodeStream(it, null, opts) }!!
        val mask = context.assets.open("carts/${kind}_label.png").use { BitmapFactory.decodeStream(it) }!!
        Base(body, mask, FloatArray(8) { q.getDouble(it).toFloat() }, meta.getDouble("lb").toFloat())
    }

    /** どの写真を使うか：その色の写真があればそれ、なければ同じ形の写真（あとで色を塗り替える） */
    private fun kindOf(context: Context, gba: Boolean, c: CartColors.Color) = when {
        meta(context).has(c.id) -> c.id
        gba -> "gba_gray"
        c.clear -> "gb_clear"
        else -> "gb_gray"
    }

    /** 写真の縦横比（高さ ÷ 幅） */
    fun aspect(context: Context, gba: Boolean, c: CartColors.Color): Float = base(context, kindOf(context, gba, c)).let { it.body.height.toFloat() / it.body.width }

    fun render(context: Context, gba: Boolean, c: CartColors.Color, label: Bitmap?, title: String, wholeLabel: Boolean = false): Bitmap {
        val kind = kindOf(context, gba, c)
        val b = base(context, kind)
        val w = b.body.width; val h = b.body.height
        val px = IntArray(w * h)
        b.body.getPixels(px, 0, w, 0, 0, w, h)
        if (kind != c.id) {
            val m = IntArray(w * h)
            b.mask.getPixels(m, 0, w, 0, 0, w, h)
            val cr = Color.red(c.front) / 255f; val cg = Color.green(c.front) / 255f; val cb = Color.blue(c.front) / 255f
            val tint = kind == "gb_clear"
            val lb = b.lb
            for (i in px.indices) {
                val p = px[i]
                val a = p ushr 24
                if (a == 0) continue
                val r = (p shr 16 and 255) / 255f; val g = (p shr 8 and 255) / 255f; val bl = (p and 255) / 255f
                val nr: Float; val ng: Float; val nb: Float
                if (tint) {
                    // 透けている：中の基板ごと色が付く
                    nr = r * (0.3f + 0.7f * cr) + cr * 0.06f; ng = g * (0.3f + 0.7f * cg) + cg * 0.06f; nb = bl * (0.3f + 0.7f * cb) + cb * 0.06f
                } else {
                    // 塗り替え：写真の明るさ（陰・つや）はそのまま、色だけ変える
                    val l = (r + g + bl) / 3f
                    if (l <= lb) { val k = l / lb; nr = cr * k; ng = cg * k; nb = cb * k }
                    else { val k = ((l - lb) / (1f - lb)).coerceIn(0f, 1f) * 0.8f; nr = cr + (1 - cr) * k; ng = cg + (1 - cg) * k; nb = cb + (1 - cb) * k }
                }
                // ラベルの所は塗り替えない（あとでラベルを貼る）
                val lw = 1f - (m[i] and 255) / 255f
                val fr = r + (nr - r) * lw; val fg = g + (ng - g) * lw; val fb = bl + (nb - bl) * lw
                px[i] = (a shl 24) or ((fr.coerceIn(0f, 1f) * 255).toInt() shl 16) or ((fg.coerceIn(0f, 1f) * 255).toInt() shl 8) or (fb.coerceIn(0f, 1f) * 255).toInt()
            }
        }
        val out = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        out.setPixels(px, 0, w, 0, 0, w, h)
        val canvas = Canvas(out)
        // ラベル：四すみを少し外へ広げてから（角の丸みの外まで）、写真の傾きに合わせて貼る
        val q = b.quad.copyOf()
        val cx = (q[0] + q[2] + q[4] + q[6]) / 4f; val cy = (q[1] + q[3] + q[5] + q[7]) / 4f
        for (i in 0 until 4) { q[i * 2] = cx + (q[i * 2] - cx) * 1.03f; q[i * 2 + 1] = cy + (q[i * 2 + 1] - cy) * 1.03f }
        val lw = (hypot(q[2] - q[0], q[3] - q[1]) + hypot(q[4] - q[6], q[5] - q[7])) / 2f
        val lh = (hypot(q[6] - q[0], q[7] - q[1]) + hypot(q[4] - q[2], q[5] - q[3])) / 2f
        val art = if (wholeLabel && label != null) label else fit(label, lw / lh, title, gba) // 本物のラベルは切り取らずにそのまま貼る
        val layer = canvas.saveLayer(0f, 0f, w.toFloat(), h.toFloat(), null)
        val mtx = Matrix()
        mtx.setPolyToPoly(floatArrayOf(0f, 0f, art.width.toFloat(), 0f, art.width.toFloat(), art.height.toFloat(), 0f, art.height.toFloat()), 0, q, 0, 4)
        canvas.drawBitmap(art, mtx, Paint(Paint.FILTER_BITMAP_FLAG or Paint.ANTI_ALIAS_FLAG))
        // 貼る所の形で切り抜く
        canvas.drawBitmap(maskAlpha(b.mask), 0f, 0f, Paint().apply { xfermode = PorterDuffXfermode(PorterDuff.Mode.DST_IN) })
        canvas.restoreToCount(layer)
        return out
    }

    private val maskAlphaCache = HashMap<Bitmap, Bitmap>()

    /** 白黒のマスクを、白いほど不透明な絵にする */
    private fun maskAlpha(mask: Bitmap): Bitmap = maskAlphaCache.getOrPut(mask) {
        val w = mask.width; val h = mask.height
        val p = IntArray(w * h)
        mask.getPixels(p, 0, w, 0, 0, w, h)
        for (i in p.indices) p[i] = (p[i] and 255) shl 24 or 0xFFFFFF
        Bitmap.createBitmap(p, w, h, Bitmap.Config.ARGB_8888)
    }

    /** ゲームの絵をラベルの縦横比に切り取る（なければ名前のラベルを作る） */
    private fun fit(label: Bitmap?, ratio: Float, title: String, gba: Boolean): Bitmap {
        if (label != null) {
            val lw = label.width; val lh = label.height
            return if (lw.toFloat() / lh > ratio) {
                val nw = (lh * ratio).toInt().coerceAtLeast(1)
                Bitmap.createBitmap(label, (lw - nw) / 2, 0, nw, lh)
            } else {
                val nh = (lw / ratio).toInt().coerceAtLeast(1)
                Bitmap.createBitmap(label, 0, 0, lw, nh)
            }
        }
        val w = 600; val h = max(1, (w / ratio).toInt())
        val b = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        val c = Canvas(b)
        c.drawRect(0f, 0f, w.toFloat(), h.toFloat(), Paint().apply { shader = LinearGradient(0f, 0f, 0f, h.toFloat(), 0xFF3A3570.toInt(), 0xFF17152E.toInt(), Shader.TileMode.CLAMP) })
        val tp = TextPaint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.WHITE; textSize = if (gba) 44f else 52f; typeface = Typeface.DEFAULT_BOLD }
        val lay = StaticLayout.Builder.obtain(title, 0, title.length, tp, w - 60).setAlignment(Layout.Alignment.ALIGN_CENTER)
            .setMaxLines(4).setEllipsize(TextUtils.TruncateAt.END).build()
        c.save(); c.translate(30f, (h - lay.height) / 2f); lay.draw(c); c.restore()
        return b
    }
}
