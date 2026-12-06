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
    private val art = object : LruCache<String, Bitmap>(40 * 1024 * 1024) {
        override fun sizeOf(key: String, value: Bitmap) = value.byteCount
    }

    private fun gbaShape(e: RomStore.RomEntry) = Library.platformOf(e) == 0
    private fun colorOf(e: RomStore.RomEntry) = CartColors.colorFor(lib, e)

    private fun labelFor(e: RomStore.RomEntry): Bitmap? {
        val label = BoxArt.labelFile(store, e.name) // 本物のラベルの画像があれば、それをいちばんに
        val box = BoxArt.file(store, e.name)
        val shot = store.thumbFile(e.name)
        val f = if (label.exists()) label else if (box.exists()) box else if (shot.exists()) shot else return null
        return runCatching {
            val o = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeFile(f.path, o)
            var s = 1
            while (max(o.outWidth, o.outHeight) / s > 700) s *= 2
            BitmapFactory.decodeFile(f.path, BitmapFactory.Options().apply { inSampleSize = s })
        }.getOrNull()
    }

    /** カートリッジの絵（本物の写真に色とラベル） */
    private fun photoOf(e: RomStore.RomEntry): Bitmap {
        val c = colorOf(e)
        val key = "p|${e.name}|${c.id}"
        art.get(key)?.let { return it }
        val full = CartPhoto.render(context, gbaShape(e), c, labelFor(e), e.nameWithoutExtension, BoxArt.labelFile(store, e.name).exists())
        // 画面に出す大きさに合わせて小さくしておく（たくさん並べてもメモリが足りるように）
        val b = if (full.width > 720) Bitmap.createScaledBitmap(full, 720, full.height * 720 / full.width, true) else full
        art.put(key, b)
        return b
    }

    // ---- 3D（写真の板を傾けて描く） ----
    private val bmpPaint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
    private val shadowPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val facePaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val camera = android.graphics.Camera()
    private val mtx = Matrix()

    /**
     * カートリッジを 1 本描く。
     * (ox, oy)：画面の中心、w・h：大きさ（px）、yaw・pitch：向き（度）
     */
    private fun drawCart(c: Canvas, e: RomStore.RomEntry, ox: Float, oy: Float, w: Float, h: Float, yaw: Float, pitch: Float, alpha: Int) {
        val b = photoOf(e)
        camera.save()
        camera.setLocation(0f, 0f, -max(w, h) * 3.2f / 72f)
        camera.rotateY(yaw)
        camera.rotateX(pitch)
        camera.getMatrix(mtx)
        camera.restore()
        mtx.preScale(w / b.width, h / b.height)
        mtx.preTranslate(-b.width / 2f, -b.height / 2f)
        mtx.postTranslate(ox, oy)
        bmpPaint.alpha = alpha
        // 横を向くほど少し暗く
        val m = (255 * (1f - abs(yaw) / 180f)).toInt().coerceIn(0, 255)
        bmpPaint.colorFilter = if (m < 255) LightingColorFilter(Color.rgb(m, m, m), 0) else null
        c.drawBitmap(b, mtx, bmpPaint)
        bmpPaint.colorFilter = null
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
            val yaw = -sign(o) * min(ao, 1f) * 35f
            out += Slot(items[i], o, x, cy, scale, yaw)
        }
        return out
    }

    private fun cartSize(e: RomStore.RomEntry, scale: Float): Triple<Float, Float, Float> {
        // 写真の幅：真ん中で画面の幅の 7 割（高さが棚に収まらなければ縮める）。3 つ目は床の影の大きさ用
        val asp = CartPhoto.aspect(context, gbaShape(e), colorOf(e))
        val w = min(width * 0.70f, baseH() / asp) * scale
        return Triple(w, w * asp, w * 0.12f)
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
            val (cw, ch, _) = cartSize(s.e, s.scale)
            val bottom = s.y + baseH() / 2f
            val y = bottom - ch / 2f
            canvas.save()
            canvas.scale(1f, -1f, 0f, bottom)
            canvas.translate(0f, bottom - floorY)
            drawCart(canvas, s.e, s.x, y, cw, ch, s.yaw, 0f, 60)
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
            canvas.scale(cw * 0.5f, cd + 6 * d)
            shadowPaint.shader = RadialGradient(0f, 0f, 1f, intArrayOf(Color.argb(150, 0, 0, 0), Color.argb(0, 0, 0, 0)), null, Shader.TileMode.CLAMP)
            canvas.drawCircle(0f, 0f, 1f, shadowPaint)
            canvas.restore()
        }
        // カートリッジ
        for (s in slots) {
            val (cw, ch, _) = cartSize(s.e, s.scale)
            val bottom = s.y + baseH() / 2f
            var y = bottom - ch / 2f
            var yaw = s.yaw
            var pitch = 0f
            if (abs(s.off) < 0.5f && ins == null) {
                // 真ん中のカートリッジはゆっくり揺れる
                // 真ん中は少し斜めに向けて、厚みが見えるようにする
                yaw += sin(t * 1.1f) * 8f
                pitch = cos(t * 0.8f) * 4f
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
                drawCart(canvas, s.e, s.x, y, cw, ch, yaw, pitch, 255)
                canvas.restore()
                continue
            }
            val a = if (ins != null) (255 * (1f - ip)).toInt() else 255
            drawCart(canvas, s.e, s.x, y, cw, ch, yaw, pitch, a)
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
