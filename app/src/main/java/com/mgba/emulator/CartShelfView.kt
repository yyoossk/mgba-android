package com.mgba.emulator

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.LightingColorFilter
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PorterDuff
import android.graphics.PorterDuffXfermode
import android.graphics.RadialGradient
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.Typeface
import android.media.AudioAttributes
import android.media.SoundPool
import android.provider.Settings
import android.text.Layout
import android.text.StaticLayout
import android.text.TextPaint
import android.text.TextUtils
import android.util.AttributeSet
import android.util.LruCache
import android.view.GestureDetector
import android.view.HapticFeedbackConstants
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.View
import android.widget.OverScroller
import java.io.File
import java.io.RandomAccessFile
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.Random
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sign
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * ゲーム一覧の「カートリッジ表示」：ゲームを 3D のカートリッジにして並べ、左右に送って選ぶ。
 * 真ん中のカートリッジを押すと、差し込む動きのあとでゲームが始まる。長押しでいつものメニュー。
 * カートリッジは実際の大きさ（GB 型 57×65 mm、GBA 型 57×35 mm、厚さ 8 mm）と実際の色で描く。
 * ラベルはボックスアート（なければ画面写真、なければゲームの名前）。
 */
class CartShelfView @JvmOverloads constructor(context: Context, attrs: AttributeSet? = null) : View(context, attrs) {
    var onLaunch: ((RomStore.RomEntry) -> Unit)? = null
    var onMenu: ((RomStore.RomEntry) -> Unit)? = null
    lateinit var store: RomStore
    lateinit var lib: android.content.SharedPreferences

    private var all: List<RomStore.RomEntry> = emptyList()
    private var items: List<RomStore.RomEntry> = emptyList()
    /** 絞り込み：-1 = すべて、0 = GBA、1 = GBC、2 = GB */
    private var tab = -1
    private val tabs = listOf(-1 to R.string.cart_tab_all, 2 to R.string.cart_tab_gb, 1 to R.string.cart_tab_gbc, 0 to R.string.cart_tab_gba)
    private val tabRects = ArrayList<Pair<Int, RectF>>()

    /** 今の位置（0 = 最初のカートリッジが真ん中。小数は途中） */
    private var pos = 0f
    private val scroller = OverScroller(context)
    private var insertStart = 0L
    private var inserting: RomStore.RomEntry? = null
    private val startTime = System.currentTimeMillis()
    private val d = resources.displayMetrics.density

    // ---- 外から ----
    fun submit(list: List<RomStore.RomEntry>) {
        val keep = items.getOrNull(pos.roundToInt())?.name
        all = list
        applyTab(keep)
    }

    fun refreshArt() { art.evictAll(); invalidate() }

    private fun applyTab(keep: String?) {
        items = if (tab < 0) all else all.filter { Library.platformOf(it) == tab }
        val i = items.indexOfFirst { it.name == keep }
        pos = if (i >= 0) i.toFloat() else pos.coerceIn(0f, max(0, items.size - 1).toFloat())
        scroller.forceFinished(true)
        invalidate()
    }

    // ---- 絵の用意（カートリッジの表・裏） ----
    private val art = object : LruCache<String, Bitmap>(24 * 1024 * 1024) {
        override fun sizeOf(key: String, value: Bitmap) = value.byteCount
    }

    private fun gbaShape(e: RomStore.RomEntry) = Library.platformOf(e) == 0
    private fun colorOf(e: RomStore.RomEntry) = CartColors.colorFor(lib, e)

    private fun labelFor(e: RomStore.RomEntry): Bitmap? {
        val box = BoxArt.file(store, e.name)
        val shot = store.thumbFile(e.name)
        val f = if (box.exists()) box else if (shot.exists()) shot else return null
        return runCatching {
            val o = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeFile(f.path, o)
            var s = 1
            while (max(o.outWidth, o.outHeight) / s > 700) s *= 2
            BitmapFactory.decodeFile(f.path, BitmapFactory.Options().apply { inSampleSize = s })
        }.getOrNull()
    }

    private fun frontOf(e: RomStore.RomEntry): Bitmap {
        val c = colorOf(e)
        val key = "f|${e.name}|${c.id}"
        art.get(key)?.let { return it }
        val b = CartArt.front(c, gbaShape(e), labelFor(e), e.nameWithoutExtension, Library.platformOf(e) != 1)
        art.put(key, b)
        return b
    }

    private fun backOf(e: RomStore.RomEntry): Bitmap {
        val c = colorOf(e)
        val key = "b|${c.id}|${gbaShape(e)}"
        art.get(key)?.let { return it }
        val b = CartArt.back(c, gbaShape(e))
        art.put(key, b)
        return b
    }

    // ---- 3D ----
    private class V(var x: Float, var y: Float, var z: Float)

    private val bmpPaint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
    private val glossPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val shadowPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val facePaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val path = Path()
    private val mtx = Matrix()
    private val src = FloatArray(8)
    private val dst = FloatArray(8)
    private val light = floatArrayOf(-0.35f, -0.65f, -0.67f).let { l -> val n = sqrt(l[0] * l[0] + l[1] * l[1] + l[2] * l[2]); floatArrayOf(l[0] / n, l[1] / n, l[2] / n) }

    /**
     * カートリッジを 1 本描く。
     * (ox, oy)：画面の中心、w・h・dep：大きさ（px）、yaw・pitch：向き（度）
     */
    private fun drawCart(c: Canvas, e: RomStore.RomEntry, ox: Float, oy: Float, w: Float, h: Float, dep: Float, yaw: Float, pitch: Float, alpha: Int) {
        val cy = cos(Math.toRadians(yaw.toDouble())).toFloat(); val sy = sin(Math.toRadians(yaw.toDouble())).toFloat()
        val cp = cos(Math.toRadians(pitch.toDouble())).toFloat(); val sp = sin(Math.toRadians(pitch.toDouble())).toFloat()
        val persp = max(w, h) * 3.2f
        fun rot(x: Float, y: Float, z: Float): V {
            val x1 = x * cy + z * sy
            val z1 = -x * sy + z * cy
            val y2 = y * cp - z1 * sp
            val z2 = y * sp + z1 * cp
            return V(x1, y2, z2)
        }
        fun proj(v: V, out: FloatArray, i: Int) {
            val k = persp / (persp + v.z)
            out[i] = ox + v.x * k; out[i + 1] = oy + v.y * k
        }
        val hw = w / 2; val hh = h / 2; val hd = dep / 2
        val col = colorOf(e)
        fun shadeOf(nx: Float, ny: Float, nz: Float): Float {
            val n = rot(nx, ny, nz)
            val dot = n.x * light[0] + n.y * light[1] + n.z * light[2]
            return (0.45f + 0.55f * max(0f, dot)).coerceIn(0.3f, 1f)
        }
        fun visible(nx: Float, ny: Float, nz: Float, px: Float, py: Float, pz: Float): Boolean {
            val n = rot(nx, ny, nz); val p = rot(px, py, pz)
            // カメラ（手前の z = -persp）から面の点へ向かう向きと、面の向き
            return n.x * p.x + n.y * p.y + n.z * (p.z + persp) < 0f
        }
        fun quad(a: V, b: V, cc: V, dd: V, color: Int, shade: Float) {
            proj(a, dst, 0); proj(b, dst, 2); proj(cc, dst, 4); proj(dd, dst, 6)
            path.reset()
            path.moveTo(dst[0], dst[1]); path.lineTo(dst[2], dst[3]); path.lineTo(dst[4], dst[5]); path.lineTo(dst[6], dst[7]); path.close()
            val a0 = Color.alpha(color)
            facePaint.color = Color.argb(a0 * alpha / 255, (Color.red(color) * shade).toInt().coerceIn(0, 255), (Color.green(color) * shade).toInt().coerceIn(0, 255), (Color.blue(color) * shade).toInt().coerceIn(0, 255))
            c.drawPath(path, facePaint)
        }
        fun bitmapFace(b: Bitmap, p0: V, p1: V, p2: V, p3: V, shade: Float, outline: Path, gloss: Float) {
            src[0] = 0f; src[1] = 0f; src[2] = b.width.toFloat(); src[3] = 0f
            src[4] = b.width.toFloat(); src[5] = b.height.toFloat(); src[6] = 0f; src[7] = b.height.toFloat()
            proj(p0, dst, 0); proj(p1, dst, 2); proj(p2, dst, 4); proj(p3, dst, 6)
            mtx.setPolyToPoly(src, 0, dst, 0, 4)
            c.save()
            c.concat(mtx)
            bmpPaint.alpha = alpha
            // 光の当たり方：絵そのものを暗くする（まわりの背景には色を付けない）
            val m = (255 * (1f - (1f - shade) * 0.6f)).toInt().coerceIn(0, 255)
            bmpPaint.colorFilter = if (m < 255) LightingColorFilter(Color.rgb(m, m, m), 0) else null
            c.drawBitmap(b, 0f, 0f, bmpPaint)
            bmpPaint.colorFilter = null
            // つや：向きに合わせて光の帯が動く（カートリッジの形の中だけ）
            if (gloss > 0f) {
                c.clipPath(outline)
                val bw = b.width.toFloat(); val bh = b.height.toFloat()
                val cx = bw * (0.5f - yaw / 70f)
                glossPaint.shader = LinearGradient(cx - bw * 0.45f, 0f, cx + bw * 0.25f, bh,
                    intArrayOf(Color.argb(0, 255, 255, 255), Color.argb((gloss * 80 * alpha / 255).toInt(), 255, 255, 255), Color.argb(0, 255, 255, 255)),
                    floatArrayOf(0f, 0.5f, 1f), Shader.TileMode.CLAMP)
                c.drawRect(0f, 0f, bw, bh, glossPaint)
            }
            c.restore()
        }
        // 面：表・裏・左右・上下。カメラから見えるものだけ、奥から順に
        data class Face(val depth: Float, val draw: () -> Unit)
        val faces = ArrayList<Face>(6)
        val v = { x: Float, y: Float, z: Float -> rot(x, y, z) }
        // 表（ラベルの面）：z = -hd
        if (visible(0f, 0f, -1f, 0f, 0f, -hd)) faces += Face(rot(0f, 0f, -hd).z) {
            bitmapFace(frontOf(e), v(-hw, -hh, -hd), v(hw, -hh, -hd), v(hw, hh, -hd), v(-hw, hh, -hd), shadeOf(0f, 0f, -1f), CartArt.outlineFor(gbaShape(e), Library.platformOf(e) != 1), 1f)
        }
        if (visible(0f, 0f, 1f, 0f, 0f, hd)) faces += Face(rot(0f, 0f, hd).z) {
            // 裏：左右が逆になる
            bitmapFace(backOf(e), v(hw, -hh, hd), v(-hw, -hh, hd), v(-hw, hh, hd), v(hw, hh, hd), shadeOf(0f, 0f, 1f), CartArt.outlineFor(gbaShape(e), true), 0.6f)
        }
        // 側面：2 色のものは表側の半分・裏側の半分で色を分ける
        // 側面：角が丸く面取りしてあるように、表側・裏側のふちを明るく・暗くする。2 色のものは表と裏で色を分ける
        fun side(nx: Float, ny: Float, a: (Float) -> V, b: (Float) -> V) {
            val s = shadeOf(nx, ny, 0f)
            // 丸みのある角：表側のふちがいちばん明るく、裏側へ向かって暗くなる
            val zs = floatArrayOf(-hd, -hd * 0.8f, -hd * 0.45f, 0f, hd * 0.45f, hd * 0.8f, hd)
            val k = floatArrayOf(1.22f, 1.06f, 0.96f, 0.9f, 0.82f, 0.7f)
            for (i in 0 until 6) quad(a(zs[i]), b(zs[i]), b(zs[i + 1]), a(zs[i + 1]), if (i < 3) col.front else col.back, s * k[i])
        }
        if (visible(1f, 0f, 0f, hw, 0f, 0f)) faces += Face(rot(hw, 0f, 0f).z) { side(1f, 0f, { z -> v(hw, -hh, z) }, { z -> v(hw, hh, z) }) }
        if (visible(-1f, 0f, 0f, -hw, 0f, 0f)) faces += Face(rot(-hw, 0f, 0f).z) { side(-1f, 0f, { z -> v(-hw, -hh, z) }, { z -> v(-hw, hh, z) }) }
        if (visible(0f, -1f, 0f, 0f, -hh, 0f)) faces += Face(rot(0f, -hh, 0f).z) { side(0f, -1f, { z -> v(-hw, -hh, z) }, { z -> v(hw, -hh, z) }) }
        if (visible(0f, 1f, 0f, 0f, hh, 0f)) faces += Face(rot(0f, hh, 0f).z) { side(0f, 1f, { z -> v(-hw, hh, z) }, { z -> v(hw, hh, z) }) }
        faces.sortByDescending { it.depth }
        for (f in faces) f.draw()
    }

    // ---- 並べ方 ----
    private class Slot(val e: RomStore.RomEntry, val off: Float, val x: Float, val y: Float, val scale: Float, val yaw: Float)

    private val shelfTop get() = 56 * d
    private fun baseH() = min(height * 0.40f, width * 0.75f)

    private fun layoutSlots(): List<Slot> {
        val out = ArrayList<Slot>()
        if (items.isEmpty()) return out
        val cx = width / 2f
        val cy = shelfTop + (height - shelfTop) * 0.36f
        val first = max(0, (pos - 4).toInt())
        val last = min(items.size - 1, (pos + 4).toInt() + 1)
        for (i in first..last) {
            val o = i - pos
            val ao = abs(o)
            val x = if (ao < 1f) cx + o * width * 0.30f else cx + sign(o) * (width * 0.30f + (ao - 1f) * width * 0.15f)
            val scale = if (ao < 1f) 1f - 0.38f * ao else max(0.35f, 0.62f - 0.08f * (ao - 1f))
            val yaw = -sign(o) * min(ao, 1f) * 40f
            out += Slot(items[i], o, x, cy, scale, yaw)
        }
        return out
    }

    private fun cartSize(e: RomStore.RomEntry, scale: Float): Triple<Float, Float, Float> {
        // 真ん中の GBA 型がだいたい画面の幅の 6 割、GB 型の高さが棚の高さに収まる大きさ
        val mm = min(width * 0.62f / 57f, baseH() / 65f) * scale
        return if (gbaShape(e)) Triple(57f * mm, 35f * mm, 8f * mm) else Triple(57f * mm, 65f * mm, 8f * mm)
    }

    // ---- 描く ----
    private val bgPaint = Paint()
    private val textPaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.WHITE; typeface = Typeface.DEFAULT_BOLD }
    private val subPaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply { color = 0xFFB9B6C9.toInt() }
    private val tabPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val fmt = SimpleDateFormat("yyyy/M/d", Locale.getDefault())

    override fun onDraw(canvas: Canvas) {
        val w = width.toFloat(); val h = height.toFloat()
        // 背景：暗い部屋にスポットライト
        bgPaint.shader = LinearGradient(0f, 0f, 0f, h, 0xFF1B1830.toInt(), 0xFF0C0B14.toInt(), Shader.TileMode.CLAMP)
        canvas.drawRect(0f, 0f, w, h, bgPaint)
        val floorY = shelfTop + (h - shelfTop) * 0.36f + baseH() / 2f
        bgPaint.shader = RadialGradient(w / 2, floorY - baseH() * 0.4f, max(w, h) * 0.55f, 0x553C3470, 0x00000000, Shader.TileMode.CLAMP)
        canvas.drawRect(0f, 0f, w, h, bgPaint)
        bgPaint.shader = null
        drawTabs(canvas)
        val now = System.currentTimeMillis()
        val t = (now - startTime) / 1000f
        val slots = layoutSlots().sortedByDescending { abs(it.off) }
        val ins = inserting
        val ip = if (ins != null) ((now - insertStart) / 650f).coerceIn(0f, 1f) else 0f
        // 床に映る影（映り込み）
        val layer = canvas.saveLayer(0f, floorY, w, h, null)
        for (s in slots) {
            if (ins != null && s.e == ins) continue
            val (cw, ch, cd) = cartSize(s.e, s.scale)
            val bottom = s.y + baseH() / 2f
            val y = bottom - ch / 2f
            canvas.save()
            canvas.scale(1f, -1f, 0f, bottom)
            canvas.translate(0f, bottom - floorY)
            drawCart(canvas, s.e, s.x, y, cw, ch, cd, s.yaw, 0f, 60)
            canvas.restore()
        }
        bgPaint.shader = LinearGradient(0f, floorY, 0f, floorY + baseH() * 0.22f, Color.argb(255, 0, 0, 0), Color.argb(0, 0, 0, 0), Shader.TileMode.CLAMP)
        bgPaint.xfermode = PorterDuffXfermode(PorterDuff.Mode.DST_IN)
        canvas.drawRect(0f, floorY, w, h, bgPaint)
        bgPaint.xfermode = null; bgPaint.shader = null
        canvas.restoreToCount(layer)
        // 床の影
        for (s in slots) {
            if (ins != null && s.e == ins) continue
            val (cw, _, cd) = cartSize(s.e, s.scale)
            canvas.save()
            canvas.translate(s.x, floorY)
            canvas.scale(cw * 0.62f, cd * 1.6f + 6 * d)
            shadowPaint.shader = RadialGradient(0f, 0f, 1f, intArrayOf(Color.argb(150, 0, 0, 0), Color.argb(0, 0, 0, 0)), null, Shader.TileMode.CLAMP)
            canvas.drawCircle(0f, 0f, 1f, shadowPaint)
            canvas.restore()
        }
        // カートリッジ
        for (s in slots) {
            val (cw, ch, cd) = cartSize(s.e, s.scale)
            val bottom = s.y + baseH() / 2f
            var y = bottom - ch / 2f
            var yaw = s.yaw
            var pitch = 0f
            if (abs(s.off) < 0.5f && ins == null) {
                // 真ん中のカートリッジはゆっくり揺れる
                // 真ん中は少し斜めに向けて、厚みが見えるようにする
                yaw += -24f + sin(t * 1.1f) * 10f
                pitch = -14f + cos(t * 0.8f) * 3f
                y -= (4f + sin(t * 1.6f) * 3f) * d
            }
            if (ins != null && s.e == ins) {
                // 差し込む：正面を向いて少し上がり、下の差し込み口へ入っていく
                yaw *= (1f - min(1f, ip * 3f)); pitch = -10f * (1f - ip)
                val up = if (ip < 0.25f) -ip / 0.25f * 18f * d else -18f * d + (ip - 0.25f) / 0.75f * (h - y + ch)
                y += up
                drawSlot(canvas, floorY + 30 * d, cw * 1.18f, ip)
                canvas.save()
                canvas.clipRect(0f, 0f, w, floorY + 30 * d)
                drawCart(canvas, s.e, s.x, y, cw, ch, cd, yaw, pitch, 255)
                canvas.restore()
                continue
            }
            val a = if (ins != null) (255 * (1f - ip)).toInt() else 255
            drawCart(canvas, s.e, s.x, y, cw, ch, cd, yaw, pitch, a)
        }
        // 選んでいるゲームの名前など
        items.getOrNull(pos.roundToInt())?.let { e -> drawInfo(canvas, e, floorY + 44 * d) }
        if (items.isEmpty() && all.isNotEmpty()) {
            subPaint.textSize = 15 * d
            subPaint.textAlign = Paint.Align.CENTER
            canvas.drawText(context.getString(R.string.cart_none_here), w / 2, h / 2, subPaint)
            subPaint.textAlign = Paint.Align.LEFT
        }
        // 動いている間は描き直し続ける
        if (scroller.computeScrollOffset()) {
            pos = scroller.currX / 1000f
        } else if (!dragging && ins == null) {
            val target = pos.roundToInt().toFloat().coerceIn(0f, max(0, items.size - 1).toFloat())
            if (abs(target - pos) > 0.001f) pos += (target - pos) * 0.25f else if (pos != target) { pos = target }
        }
        if (ins != null && ip >= 1f) {
            inserting = null
            pos = pos.roundToInt().toFloat()
            onLaunch?.invoke(ins)
        }
        postInvalidateOnAnimation()
    }

    private fun drawSlot(c: Canvas, y: Float, w: Float, p: Float) {
        val a = (min(1f, p * 4f) * 255).toInt()
        facePaint.color = Color.argb(a, 10, 9, 16)
        val r = RectF(width / 2f - w / 2, y - 10 * d, width / 2f + w / 2, y + 10 * d)
        c.drawRoundRect(r, 10 * d, 10 * d, facePaint)
        facePaint.color = Color.argb(a / 2, 120, 110, 180)
        facePaint.style = Paint.Style.STROKE
        facePaint.strokeWidth = 2 * d
        c.drawRoundRect(r, 10 * d, 10 * d, facePaint)
        facePaint.style = Paint.Style.FILL
    }

    private fun drawTabs(c: Canvas) {
        tabRects.clear()
        tabPaint.textSize = 14 * d
        tabPaint.typeface = Typeface.DEFAULT_BOLD
        var x = 16 * d
        val y = 16 * d
        for ((id, res) in tabs) {
            val label = context.getString(res)
            val tw = tabPaint.measureText(label) + 28 * d
            val r = RectF(x, y, x + tw, y + 32 * d)
            tabPaint.color = if (id == tab) 0xFF7C6BF0.toInt() else 0x33FFFFFF
            c.drawRoundRect(r, 16 * d, 16 * d, tabPaint)
            tabPaint.color = Color.WHITE
            c.drawText(label, r.left + 14 * d, r.centerY() + 5 * d, tabPaint)
            tabRects += id to r
            x += tw + 8 * d
        }
    }

    private fun drawInfo(c: Canvas, e: RomStore.RomEntry, top: Float) {
        val w = width - 48 * d
        textPaint.textSize = 19 * d
        val title = (if (e.name in Library.favorites(lib)) "★ " else "") + e.nameWithoutExtension
        val lay = StaticLayout.Builder.obtain(title, 0, title.length, textPaint, w.toInt()).setAlignment(Layout.Alignment.ALIGN_CENTER)
            .setMaxLines(2).setEllipsize(TextUtils.TruncateAt.END).build()
        c.save(); c.translate(24 * d, top); lay.draw(c); c.restore()
        subPaint.textSize = 13 * d
        val platform = when (Library.platformOf(e)) { 0 -> "GBA"; 1 -> "GBC"; else -> "GB" }
        val played = store.lastPlayed(e.name)
        val sub = listOf(platform, CartColors.name(context, colorOf(e)),
            if (played > 0) context.getString(R.string.last_played, fmt.format(Date(played))) else context.getString(R.string.never_played)).joinToString("　")
        val sl = StaticLayout.Builder.obtain(sub, 0, sub.length, subPaint, w.toInt()).setAlignment(Layout.Alignment.ALIGN_CENTER).setMaxLines(2).build()
        c.save(); c.translate(24 * d, top + lay.height + 6 * d); sl.draw(c); c.restore()
        subPaint.textSize = 12 * d
        val hint = context.getString(R.string.cart_hint)
        val hl = StaticLayout.Builder.obtain(hint, 0, hint.length, subPaint, w.toInt()).setAlignment(Layout.Alignment.ALIGN_CENTER).setMaxLines(2).build()
        c.save(); c.translate(24 * d, height - hl.height - 16 * d); hl.draw(c); c.restore()
    }

    // ---- 操作 ----
    private var dragging = false
    private var lastIndex = 0
    private val gestures = GestureDetector(context, object : GestureDetector.SimpleOnGestureListener() {
        override fun onDown(e: MotionEvent): Boolean {
            scroller.forceFinished(true)
            return true
        }

        override fun onScroll(e1: MotionEvent?, e2: MotionEvent, dx: Float, dy: Float): Boolean {
            if (inserting != null || items.isEmpty()) return true
            dragging = true
            pos = (pos + dx / (width * 0.30f)).coerceIn(-0.4f, items.size - 0.6f)
            tick()
            return true
        }

        override fun onFling(e1: MotionEvent?, e2: MotionEvent, vx: Float, vy: Float): Boolean {
            if (inserting != null || items.isEmpty()) return true
            dragging = false
            // 速さに合わせて何本か先まで送り、止まる所はカートリッジの位置にそろえる
            val v = -vx / (width * 0.30f)
            val end = (pos + v * 0.35f).roundToInt().coerceIn(0, items.size - 1)
            scrollTo(end)
            return true
        }

        override fun onSingleTapUp(e: MotionEvent): Boolean {
            for ((id, r) in tabRects) if (r.contains(e.x, e.y)) { selectTab(id); return true }
            if (inserting != null || items.isEmpty()) return true
            val hit = hitTest(e.x, e.y) ?: return true
            if (hit == pos.roundToInt() && abs(pos - hit) < 0.2f) insert(items[hit]) else scrollTo(hit)
            return true
        }

        override fun onLongPress(e: MotionEvent) {
            if (inserting != null) return
            val hit = hitTest(e.x, e.y) ?: return
            if (hit != pos.roundToInt()) return
            performHapticFeedback(HapticFeedbackConstants.LONG_PRESS)
            onMenu?.invoke(items[hit])
        }
    })

    private fun hitTest(x: Float, y: Float): Int? {
        // 手前のものから順に
        for (s in layoutSlots().sortedBy { abs(it.off) }) {
            val (cw, ch, _) = cartSize(s.e, s.scale)
            val bottom = s.y + baseH() / 2f
            val r = RectF(s.x - cw / 2, bottom - ch, s.x + cw / 2, bottom)
            r.inset(-8 * d, -8 * d)
            if (r.contains(x, y)) return items.indexOf(s.e)
        }
        return null
    }

    private fun scrollTo(i: Int) {
        scroller.forceFinished(true)
        scroller.startScroll((pos * 1000).toInt(), 0, (i * 1000 - pos * 1000).toInt(), 0, 350)
        tick(force = true)
    }

    private fun selectTab(id: Int) {
        if (tab == id) return
        tab = id
        applyTab(items.getOrNull(pos.roundToInt())?.name)
        tick(force = true)
    }

    fun insert(e: RomStore.RomEntry) {
        inserting = e
        insertStart = System.currentTimeMillis()
        postDelayed({ sound(1); performHapticFeedback(HapticFeedbackConstants.CONFIRM.takeIf { android.os.Build.VERSION.SDK_INT >= 30 } ?: HapticFeedbackConstants.VIRTUAL_KEY) }, 420)
    }

    private fun tick(force: Boolean = false) {
        val i = pos.roundToInt()
        if (i != lastIndex || force) {
            lastIndex = i
            sound(0)
            performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
        }
    }

    override fun onTouchEvent(event: MotionEvent): Boolean {
        val r = gestures.onTouchEvent(event)
        if (event.actionMasked == MotionEvent.ACTION_UP || event.actionMasked == MotionEvent.ACTION_CANCEL) dragging = false
        return r || super.onTouchEvent(event)
    }

    override fun onKeyDown(keyCode: Int, event: KeyEvent): Boolean {
        if (items.isEmpty() || inserting != null) return super.onKeyDown(keyCode, event)
        val i = pos.roundToInt()
        when (keyCode) {
            KeyEvent.KEYCODE_DPAD_LEFT -> { if (i > 0) scrollTo(i - 1); return true }
            KeyEvent.KEYCODE_DPAD_RIGHT -> { if (i < items.size - 1) scrollTo(i + 1); return true }
            KeyEvent.KEYCODE_BUTTON_L1 -> { val k = tabs.indexOfFirst { it.first == tab }; selectTab(tabs[(k + tabs.size - 1) % tabs.size].first); return true }
            KeyEvent.KEYCODE_BUTTON_R1 -> { val k = tabs.indexOfFirst { it.first == tab }; selectTab(tabs[(k + 1) % tabs.size].first); return true }
            KeyEvent.KEYCODE_DPAD_CENTER, KeyEvent.KEYCODE_ENTER, KeyEvent.KEYCODE_BUTTON_START -> { insert(items[i]); return true }
            KeyEvent.KEYCODE_BUTTON_X, KeyEvent.KEYCODE_BUTTON_Y, KeyEvent.KEYCODE_MENU -> { onMenu?.invoke(items[i]); return true }
        }
        return super.onKeyDown(keyCode, event)
    }

    init {
        isFocusable = true
        isFocusableInTouchMode = true
        setLayerType(LAYER_TYPE_HARDWARE, null)
    }

    // ---- 音（カチッ・ガチャン） ----
    private var pool: SoundPool? = null
    private val sounds = IntArray(2)

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        pool = SoundPool.Builder().setMaxStreams(3).setAudioAttributes(
            AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_ASSISTANCE_SONIFICATION).setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION).build()
        ).build().also { p ->
            sounds[0] = p.load(CartSound.file(context, 0).path, 1)
            sounds[1] = p.load(CartSound.file(context, 1).path, 1)
        }
    }

    override fun onDetachedFromWindow() {
        pool?.release(); pool = null
        super.onDetachedFromWindow()
    }

    private fun sound(which: Int) {
        val on = runCatching { Settings.System.getInt(context.contentResolver, Settings.System.SOUND_EFFECTS_ENABLED, 1) != 0 }.getOrDefault(true)
        if (!on || !GameConfig.globalPrefs(context).getBoolean("cartSound", true)) return
        pool?.play(sounds[which], if (which == 0) 0.35f else 0.8f, if (which == 0) 0.35f else 0.8f, 1, 0, 1f)
    }
}

/** カートリッジの絵（表・裏）を描く。大きさは 1 mm = 10 px */
object CartArt {
    private fun withAlpha(c: Int, a: Int) = Color.argb(a, Color.red(c), Color.green(c), Color.blue(c))
    private fun shade(c: Int, f: Float) = Color.argb(Color.alpha(c), (Color.red(c) * f).toInt().coerceIn(0, 255), (Color.green(c) * f).toInt().coerceIn(0, 255), (Color.blue(c) * f).toInt().coerceIn(0, 255))

    private val outlines = HashMap<String, Path>()

    /** 表・裏の絵の大きさ（570 × 350・650）での外の形（使い回す） */
    fun outlineFor(gba: Boolean, notch: Boolean): Path =
        outlines.getOrPut("$gba$notch") { outline(gba, 570f, if (gba) 350f else 650f, notch && !gba) }

    /** 外の形。GB 型は右上の角が斜めに欠けている（notch）。GBA 型は上の角が丸い */
    private fun outline(gba: Boolean, w: Float, h: Float, notch: Boolean): Path = Path().apply {
        if (gba) {
            // 上の角は大きく丸く、下のほうは左右が少しだけ細くなる（本体に差し込む部分）
            val r = 34f; val step = 8f; val sy = h - 64f
            moveTo(r, 0f); lineTo(w - r, 0f); quadTo(w, 0f, w, r)
            lineTo(w, sy); lineTo(w - step, sy + step); lineTo(w - step, h - 10f); quadTo(w - step, h, w - step - 10f, h)
            lineTo(step + 10f, h); quadTo(step, h, step, h - 10f); lineTo(step, sy + step); lineTo(0f, sy)
            lineTo(0f, r); quadTo(0f, 0f, r, 0f); close()
        } else {
            val r = 14f
            moveTo(r, 0f)
            if (notch) { lineTo(w - 46f, 0f); lineTo(w, 46f) } else { lineTo(w - r, 0f); quadTo(w, 0f, w, r) }
            lineTo(w, h - r); quadTo(w, h, w - r, h)
            lineTo(r, h); quadTo(0f, h, 0f, h - r)
            lineTo(0f, r); quadTo(0f, 0f, r, 0f)
            close()
        }
    }

    /** 透けているカートリッジの中に見える基板 */
    private fun board(c: Canvas, gba: Boolean, w: Float, h: Float) {
        val p = Paint(Paint.ANTI_ALIAS_FLAG)
        p.color = 0xFF2F6B3B.toInt()
        val b = if (gba) RectF(40f, 72f, w - 40f, h - 6f) else RectF(48f, 110f, w - 48f, h - 6f)
        c.drawRect(b, p)
        p.color = 0xFF1A1A1C.toInt()
        c.drawRect(b.left + 30f, b.top + 40f, b.left + 210f, b.top + 150f, p)
        c.drawRect(b.left + 250f, b.top + 50f, b.left + 360f, b.top + 120f, p)
        p.color = 0xFFB0B4B8.toInt()
        c.drawCircle(b.right - 80f, b.top + 90f, 34f, p) // 電池
        p.color = 0xFFD7B24A.toInt()
        val n = 32
        val cw = (b.width() - 20f) / n
        for (i in 0 until n) c.drawRect(b.left + 10f + i * cw + 2f, b.bottom - 40f, b.left + 10f + (i + 1) * cw - 2f, b.bottom - 4f, p)
    }

    private fun sparkle(c: Canvas, w: Float, h: Float, seed: Long) {
        val p = Paint(Paint.ANTI_ALIAS_FLAG)
        val r = Random(seed)
        for (i in 0 until 420) {
            p.color = Color.argb(60 + r.nextInt(140), 255, 255, 240)
            c.drawCircle(r.nextFloat() * w, r.nextFloat() * h, 0.8f + r.nextFloat() * 2.2f, p)
        }
    }

    fun front(col: CartColors.Color, gba: Boolean, label: Bitmap?, title: String, notch: Boolean): Bitmap {
        val w = 570; val h = if (gba) 350 else 650
        val b = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        val c = Canvas(b)
        val shape = outline(gba, w.toFloat(), h.toFloat(), notch && !gba)
        c.save()
        c.clipPath(shape)
        val p = Paint(Paint.ANTI_ALIAS_FLAG)
        // 透けているものは、奥（裏側のふた）と中の基板が見える
        if (col.clear) { p.color = shade(withAlpha(col.back, 255), 0.6f); c.drawPath(shape, p); board(c, gba, w.toFloat(), h.toFloat()) }
        p.color = col.front
        c.drawPath(shape, p)
        // 上から下へのやわらかい陰
        p.shader = LinearGradient(0f, 0f, 0f, h.toFloat(), Color.argb(46, 255, 255, 255), Color.argb(46, 0, 0, 0), Shader.TileMode.CLAMP)
        c.drawRect(0f, 0f, w.toFloat(), h.toFloat(), p)
        p.shader = null
        if (col.sparkle) sparkle(c, w.toFloat(), h.toFloat(), col.id.hashCode().toLong())
        // 上の滑り止めの筋
        val dark = Color.argb(70, 0, 0, 0); val lite = Color.argb(55, 255, 255, 255)
        if (gba) {
            // 上の指をかける所：丸く盛り上がった形（上は光が当たって明るく、下のふちで段になる）
            p.shader = LinearGradient(0f, 0f, 0f, 66f, intArrayOf(Color.argb(0, 255, 255, 255), Color.argb(80, 255, 255, 255), Color.argb(0, 255, 255, 255), Color.argb(50, 0, 0, 0)),
                floatArrayOf(0f, 0.25f, 0.6f, 1f), Shader.TileMode.CLAMP)
            c.drawRect(0f, 0f, w.toFloat(), 66f, p)
            p.shader = null
            p.color = Color.argb(60, 0, 0, 0); c.drawRect(14f, 64f, w - 14f, 67f, p)
            p.color = Color.argb(40, 255, 255, 255); c.drawRect(14f, 67f, w - 14f, 69f, p)
        } else {
            for (i in 0 until 6) {
                val y = 28f + i * 15f
                p.color = dark; c.drawRect(60f, y, w - 90f, y + 5f, p)
                p.color = lite; c.drawRect(60f, y + 5f, w - 90f, y + 7f, p)
            }
            // 差し込む向きの矢印
            val ap = Path().apply { moveTo(w / 2f - 22f, 140f); lineTo(w / 2f + 22f, 140f); lineTo(w / 2f, 168f); close() }
            p.color = dark; c.drawPath(ap, p)
        }
        // ラベルを貼るくぼみ
        val lr = if (gba) RectF(26f, 78f, w - 26f, h - 74f + 60f) else RectF(42f, 186f, w - 42f, h - 26f)
        // ラベルのまわりの細い影（シールが少しくぼみに貼ってある）
        p.color = Color.argb(60, 0, 0, 0)
        c.drawRoundRect(RectF(lr.left - 3f, lr.top - 3f, lr.right + 3f, lr.bottom + 3f), 10f, 10f, p)
        // ラベル
        val inner = RectF(lr.left, lr.top, lr.right, lr.bottom)
        c.save()
        c.clipPath(Path().apply { addRoundRect(inner, 8f, 8f, Path.Direction.CW) })
        if (label != null) {
            // 隙間ができないように切り取って貼る
            val s = max(inner.width() / label.width, inner.height() / label.height)
            val dw = label.width * s; val dh = label.height * s
            val left = inner.centerX() - dw / 2; val top = inner.top + min(0f, (inner.height() - dh) * 0.2f)
            c.drawBitmap(label, null, RectF(left, top, left + dw, top + dh), Paint(Paint.FILTER_BITMAP_FLAG or Paint.ANTI_ALIAS_FLAG))
        } else {
            p.shader = LinearGradient(0f, inner.top, 0f, inner.bottom, 0xFF3A3570.toInt(), 0xFF17152E.toInt(), Shader.TileMode.CLAMP)
            c.drawRect(inner, p)
            p.shader = null
            val tp = TextPaint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.WHITE; textSize = if (gba) 34f else 40f; typeface = Typeface.DEFAULT_BOLD }
            val lay = StaticLayout.Builder.obtain(title, 0, title.length, tp, (inner.width() - 40f).toInt()).setAlignment(Layout.Alignment.ALIGN_CENTER)
                .setMaxLines(4).setEllipsize(TextUtils.TruncateAt.END).build()
            c.save(); c.translate(inner.left + 20f, inner.centerY() - lay.height / 2f); lay.draw(c); c.restore()
        }
        // ラベルのつや
        p.shader = LinearGradient(inner.left, inner.top, inner.right, inner.bottom,
            intArrayOf(Color.argb(60, 255, 255, 255), Color.argb(0, 255, 255, 255), Color.argb(0, 255, 255, 255), Color.argb(25, 255, 255, 255)),
            floatArrayOf(0f, 0.35f, 0.7f, 1f), Shader.TileMode.CLAMP)
        c.drawRect(inner, p)
        p.shader = null
        c.restore()
        c.restore()
        // 面取り：上と左のふちは明るく、下と右のふちは暗く（光が左上から当たる）
        p.style = Paint.Style.STROKE
        p.strokeWidth = 10f
        p.shader = LinearGradient(0f, 0f, w.toFloat(), h.toFloat(), Color.argb(90, 255, 255, 255), Color.argb(90, 0, 0, 0), Shader.TileMode.CLAMP)
        c.save(); c.clipPath(shape); c.drawPath(shape, p); c.restore()
        p.shader = null
        // ふち
        p.strokeWidth = 4f
        p.color = withAlpha(shade(col.front, 0.55f), max(140, Color.alpha(col.front)))
        c.drawPath(shape, p)
        return b
    }

    fun back(col: CartColors.Color, gba: Boolean): Bitmap {
        val w = 570; val h = if (gba) 350 else 650
        val b = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        val c = Canvas(b)
        // 裏から見ると、欠けた角は左上になる（描いたあとで左右を入れ替えて貼るので、ここでは表と同じ向き）
        val shape = outline(gba, w.toFloat(), h.toFloat(), !gba)
        c.save()
        c.clipPath(shape)
        val p = Paint(Paint.ANTI_ALIAS_FLAG)
        if (col.clear) { p.color = shade(withAlpha(col.front, 255), 0.6f); c.drawPath(shape, p); board(c, gba, w.toFloat(), h.toFloat()) }
        p.color = col.back
        c.drawPath(shape, p)
        p.shader = LinearGradient(0f, 0f, 0f, h.toFloat(), Color.argb(30, 255, 255, 255), Color.argb(50, 0, 0, 0), Shader.TileMode.CLAMP)
        c.drawRect(0f, 0f, w.toFloat(), h.toFloat(), p)
        p.shader = null
        if (col.sparkle) sparkle(c, w.toFloat(), h.toFloat(), col.id.hashCode() * 31L)
        // ねじ・端子の窓
        p.color = Color.argb(90, 0, 0, 0)
        c.drawCircle(w / 2f, if (gba) h * 0.45f else h * 0.42f, 18f, p)
        val win = if (gba) RectF(40f, h - 46f, w - 40f, h.toFloat()) else RectF(40f, h - 70f, w - 40f, h.toFloat())
        p.color = Color.argb(160, 20, 20, 20)
        c.drawRect(win, p)
        p.color = 0xFFD7B24A.toInt()
        val n = 32
        val cw = (win.width() - 20f) / n
        for (i in 0 until n) c.drawRect(win.left + 10f + i * cw + 2f, win.top + 10f, win.left + 10f + (i + 1) * cw - 2f, win.bottom - 2f, p)
        c.restore()
        return b
    }
}

/** カートリッジの音：送ったときの「カチッ」、差し込んだときの「ガチャン」（その場で作る） */
object CartSound {
    fun file(context: Context, which: Int): File {
        val f = File(context.cacheDir, "cart_sound_$which.wav")
        if (f.exists() && f.length() > 44) return f
        val rate = 22050
        val n = if (which == 0) (rate * 0.03).toInt() else (rate * 0.22).toInt()
        val pcm = ShortArray(n)
        val r = Random(7L + which)
        for (i in 0 until n) {
            val t = i / rate.toFloat()
            val s = if (which == 0) {
                (r.nextFloat() * 2 - 1) * exp(-t * 260f) * 0.6f + sin(2 * Math.PI * 2400 * t).toFloat() * exp(-t * 400f) * 0.3f
            } else {
                val thump = sin(2 * Math.PI * (110 - 40 * t) * t).toFloat() * exp(-t * 18f) * 0.8f
                val click = (r.nextFloat() * 2 - 1) * exp(-t * 90f) * 0.5f
                val click2 = if (t > 0.06f) (r.nextFloat() * 2 - 1) * exp(-(t - 0.06f) * 120f) * 0.35f else 0f
                thump + click + click2
            }
            pcm[i] = (s.coerceIn(-1f, 1f) * 30000).toInt().toShort()
        }
        RandomAccessFile(f, "rw").use { o ->
            o.setLength(0)
            fun i32(v: Int) { o.write(byteArrayOf(v.toByte(), (v shr 8).toByte(), (v shr 16).toByte(), (v shr 24).toByte())) }
            fun i16(v: Int) { o.write(byteArrayOf(v.toByte(), (v shr 8).toByte())) }
            o.write("RIFF".toByteArray()); i32(36 + n * 2); o.write("WAVE".toByteArray())
            o.write("fmt ".toByteArray()); i32(16); i16(1); i16(1); i32(rate); i32(rate * 2); i16(2); i16(16)
            o.write("data".toByteArray()); i32(n * 2)
            val bytes = ByteArray(n * 2)
            for (i in 0 until n) { bytes[i * 2] = pcm[i].toByte(); bytes[i * 2 + 1] = (pcm[i].toInt() shr 8).toByte() }
            o.write(bytes)
        }
        return f
    }
}
