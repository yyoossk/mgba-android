package com.mgba.emulator

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.Typeface
import android.media.AudioAttributes
import android.media.SoundPool
import android.opengl.GLES20
import android.opengl.GLSurfaceView
import android.opengl.GLUtils
import android.opengl.Matrix
import android.os.SystemClock
import android.provider.Settings
import android.text.Layout
import android.text.StaticLayout
import android.text.TextPaint
import android.text.TextUtils
import android.util.AttributeSet
import android.view.GestureDetector
import android.view.HapticFeedbackConstants
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.View
import android.widget.FrameLayout
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.FloatBuffer
import java.nio.ShortBuffer
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import javax.microedition.khronos.egl.EGLConfig
import javax.microedition.khronos.opengles.GL10
import kotlin.math.abs
import kotlin.math.atan
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlin.math.tan

/**
 * ゲーム一覧の「カートリッジ表示」（3D）。
 *   本物のカートリッジの写真から作った形（assets/carts3d：表の写真・輪郭を押し出した側面）を OpenGL で描く。
 *   見た目と動きは Godot の試作（shelf.gd）と同じ：
 *     ・無地にドットの壁と床、カメラの画角 26 度、真ん中と左右の 3 本（左右は薄く、奥へ下がる）
 *     ・真ん中のカートリッジは小さく揺れている（待機の動き）
 *     ・切り替えは速く寄って、少し行き過ぎてから収まる（0.40 秒）
 *     ・上に絞り込みのボタン（白い丸い札。選んでいるものは紺）、下に「番号 / 本数　名前」の白い札
 *   このアプリで決めたこと（そのまま）：
 *     ・ラベルは本物のラベルの画像 → ボックスアート → 画面写真 → ゲームの名前 の順
 *     ・色は ROM から自動で決め、ゲームごとに変えられる（長押し →「カートリッジの色」）
 *     ・絞り込みは すべて／GB／GBC／GBA、真ん中を押すと遊ぶ、長押しでメニュー、送るとカチッ・遊ぶとガチャン
 */
class Cart3DView @JvmOverloads constructor(context: Context, attrs: AttributeSet? = null) : FrameLayout(context, attrs) {
    var onLaunch: ((RomStore.RomEntry) -> Unit)? = null
    var onMenu: ((RomStore.RomEntry) -> Unit)? = null
    lateinit var store: RomStore
    lateinit var lib: android.content.SharedPreferences

    private val d = resources.displayMetrics.density

    // ---- 状態（UI のスレッドと描く方のスレッドで共有。lock で守る） ----
    private val lock = Any()
    private var all: List<RomStore.RomEntry> = emptyList()
    private var items: List<RomStore.RomEntry> = emptyList()
    /** 絞り込み：-1 = すべて、2 = GB、1 = GBC、0 = GBA */
    private var tab = -1
    private val tabs = listOf(-1, 2, 1, 0)
    private var pos = 0f
    private var animFrom = 0f
    private var animTo = 0f
    private var animStart = -1L
    private var artVersion = 0
    private var inserting = false
    private val t0 = SystemClock.uptimeMillis()

    private val gl = GLSurfaceView(context)
    private val overlay = Overlay(context)
    private val renderer = Renderer()

    init {
        gl.setEGLContextClientVersion(2)
        gl.setEGLConfigChooser(8, 8, 8, 8, 16, 0)
        gl.preserveEGLContextOnPause = true
        gl.setRenderer(renderer)
        gl.renderMode = GLSurfaceView.RENDERMODE_CONTINUOUSLY
        addView(gl, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))
        addView(overlay, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))
        isFocusable = true
        isFocusableInTouchMode = true
    }

    // ---- 外から ----
    fun submit(list: List<RomStore.RomEntry>) {
        synchronized(lock) {
            val keep = items.getOrNull(pos.roundToInt())?.name
            all = list
            applyTabLocked(keep)
        }
        overlay.invalidate()
    }

    fun refreshArt() {
        synchronized(lock) { artVersion++ }
        overlay.invalidate()
    }

    fun insert(e: RomStore.RomEntry) {
        synchronized(lock) { if (inserting) return; inserting = true }
        sound(1)
        performHapticFeedback(if (android.os.Build.VERSION.SDK_INT >= 30) HapticFeedbackConstants.CONFIRM else HapticFeedbackConstants.VIRTUAL_KEY)
        postDelayed({
            synchronized(lock) { inserting = false }
            onLaunch?.invoke(e)
        }, 380)
    }

    private fun applyTabLocked(keep: String?) {
        items = if (tab < 0) all else all.filter { Library.platformOf(it) == tab }
        val i = items.indexOfFirst { it.name == keep }
        pos = if (i >= 0) i.toFloat() else pos.coerceIn(0f, max(0, items.size - 1).toFloat())
        animStart = -1L
    }

    private fun current(): RomStore.RomEntry? = synchronized(lock) { items.getOrNull(pos.roundToInt().coerceIn(0, max(0, items.size - 1))) }

    // ---- 見えている間だけ描く ----
    override fun onVisibilityChanged(changedView: View, visibility: Int) {
        super.onVisibilityChanged(changedView, visibility)
        updateRunning()
    }

    override fun onWindowVisibilityChanged(visibility: Int) {
        super.onWindowVisibilityChanged(visibility)
        updateRunning()
    }

    private var running = true
    private fun updateRunning() {
        val want = isShown && windowVisibility == View.VISIBLE
        if (want == running) return
        running = want
        if (want) gl.onResume() else gl.onPause()
    }

    // ---- 動き ----
    private fun easeOutBack(u0: Float): Float {
        val s = 1.35f
        val u = u0.coerceIn(0f, 1f)
        return 1f + (s + 1f) * (u - 1f).pow(3) + s * (u - 1f).pow(2)
    }

    /** 描くたびに今の位置を進める（描く方のスレッド） */
    private fun stepLocked(now: Long) {
        if (animStart >= 0) {
            val u = (now - animStart) / 400f
            if (u >= 1f) { pos = animTo; animStart = -1L } else pos = animFrom + (animTo - animFrom) * easeOutBack(u)
        }
    }

    private var lastIndex = -1
    private fun scrollTo(i: Int) {
        synchronized(lock) {
            if (items.isEmpty()) return
            val to = i.coerceIn(0, items.size - 1).toFloat()
            animFrom = pos; animTo = to; animStart = SystemClock.uptimeMillis()
        }
        tick(force = true, index = i)
    }

    private fun tick(force: Boolean = false, index: Int = synchronized(lock) { pos.roundToInt() }) {
        if (index != lastIndex || force) {
            lastIndex = index
            sound(0)
            performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
            overlay.invalidate()
        }
    }

    private fun selectTab(id: Int) {
        synchronized(lock) {
            if (tab == id) return
            val keep = items.getOrNull(pos.roundToInt())?.name
            tab = id
            applyTabLocked(keep)
        }
        tick(force = true)
    }

    // ---- 操作 ----
    private val gestures = GestureDetector(context, object : GestureDetector.SimpleOnGestureListener() {
        override fun onDown(e: MotionEvent): Boolean {
            synchronized(lock) { if (animStart >= 0) { animStart = -1L } }
            return true
        }

        override fun onScroll(e1: MotionEvent?, e2: MotionEvent, dx: Float, dy: Float): Boolean {
            synchronized(lock) {
                if (inserting || items.isEmpty()) return true
                pos = (pos + dx / (width * 0.32f)).coerceIn(-0.4f, items.size - 0.6f)
            }
            tick()
            return true
        }

        override fun onFling(e1: MotionEvent?, e2: MotionEvent, vx: Float, vy: Float): Boolean {
            val end = synchronized(lock) {
                if (inserting || items.isEmpty()) return true
                (pos - vx / (width * 0.32f) * 0.30f).roundToInt().coerceIn(0, items.size - 1)
            }
            scrollTo(end)
            return true
        }

        override fun onSingleTapUp(e: MotionEvent): Boolean {
            overlay.tabAt(e.x, e.y)?.let { selectTab(it); return true }
            val (hit, center) = synchronized(lock) {
                if (inserting || items.isEmpty()) return true
                val i = pos.roundToInt()
                // 真ん中の 3 割より左右なら隣へ
                val third = width * 0.22f
                val target = when {
                    e.x < width / 2f - third -> i - 1
                    e.x > width / 2f + third -> i + 1
                    else -> i
                }
                target to (target == i && abs(pos - i) < 0.2f)
            }
            if (center) current()?.let { insert(it) } else scrollTo(hit)
            return true
        }

        override fun onLongPress(e: MotionEvent) {
            if (synchronized(lock) { inserting }) return
            if (abs(e.x - width / 2f) > width * 0.22f) return
            val c = current() ?: return
            performHapticFeedback(HapticFeedbackConstants.LONG_PRESS)
            onMenu?.invoke(c)
        }
    })

    override fun onInterceptTouchEvent(ev: MotionEvent): Boolean = true

    override fun onTouchEvent(event: MotionEvent): Boolean {
        val r = gestures.onTouchEvent(event)
        if (event.actionMasked == MotionEvent.ACTION_UP || event.actionMasked == MotionEvent.ACTION_CANCEL) {
            // 指を離したら、いちばん近いカートリッジにそろえる
            val snap = synchronized(lock) { if (animStart < 0 && items.isNotEmpty() && abs(pos - pos.roundToInt()) > 0.001f) pos.roundToInt() else null }
            if (snap != null) scrollTo(snap)
        }
        return r || super.onTouchEvent(event)
    }

    override fun onKeyDown(keyCode: Int, event: KeyEvent): Boolean {
        val (n, i) = synchronized(lock) { items.size to pos.roundToInt() }
        if (n == 0 || synchronized(lock) { inserting }) return super.onKeyDown(keyCode, event)
        when (keyCode) {
            KeyEvent.KEYCODE_DPAD_LEFT -> { if (i > 0) scrollTo(i - 1); return true }
            KeyEvent.KEYCODE_DPAD_RIGHT -> { if (i < n - 1) scrollTo(i + 1); return true }
            KeyEvent.KEYCODE_BUTTON_L1 -> { val k = tabs.indexOf(tab); selectTab(tabs[(k + tabs.size - 1) % tabs.size]); return true }
            KeyEvent.KEYCODE_BUTTON_R1 -> { val k = tabs.indexOf(tab); selectTab(tabs[(k + 1) % tabs.size]); return true }
            KeyEvent.KEYCODE_DPAD_CENTER, KeyEvent.KEYCODE_ENTER, KeyEvent.KEYCODE_BUTTON_START, KeyEvent.KEYCODE_BUTTON_A -> { current()?.let { insert(it) }; return true }
            KeyEvent.KEYCODE_BUTTON_X, KeyEvent.KEYCODE_BUTTON_Y, KeyEvent.KEYCODE_MENU -> { current()?.let { onMenu?.invoke(it) }; return true }
        }
        return super.onKeyDown(keyCode, event)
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

    // ---- 上の絞り込みと、下の名前の札（ふつうの View で重ねて描く） ----
    private inner class Overlay(context: Context) : View(context) {
        private val pill = Paint(Paint.ANTI_ALIAS_FLAG)
        private val text = TextPaint(Paint.ANTI_ALIAS_FLAG).apply { typeface = Typeface.DEFAULT_BOLD }
        private val sub = TextPaint(Paint.ANTI_ALIAS_FLAG).apply { color = 0xFF4A4E60.toInt() }
        private val rects = ArrayList<Pair<Int, RectF>>()
        private val fmt = SimpleDateFormat("yyyy/MM/dd", Locale.getDefault())
        private val dark = 0xFF1F1F2B.toInt()
        private val navy = 0xF2293870.toInt()

        fun tabAt(x: Float, y: Float): Int? = rects.firstOrNull { it.second.contains(x, y) }?.first

        private fun names(full: Boolean) = tabs.map { id ->
            when (id) {
                -1 -> context.getString(R.string.cart_tab_all)
                2 -> if (full) context.getString(R.string.cart_tab_gb_full) else context.getString(R.string.cart_tab_gb)
                1 -> if (full) context.getString(R.string.model_cgb) else context.getString(R.string.cart_tab_gbc)
                else -> if (full) context.getString(R.string.model_agb) else context.getString(R.string.cart_tab_gba)
            }
        }

        override fun onDraw(c: Canvas) {
            val (sel, n, i, e) = synchronized(lock) {
                val idx = pos.roundToInt().coerceIn(0, max(0, items.size - 1))
                listOf(tab, items.size, idx, items.getOrNull(idx))
            }
            // 上：絞り込み（入りきらなければ短い名前）
            rects.clear()
            text.textSize = 15 * d
            val padX = 18 * d
            val gap = 8 * d
            var labels = names(true)
            var total = labels.sumOf { (text.measureText(it) + padX * 2).toDouble() }.toFloat() + gap * (labels.size - 1)
            if (total > width - 16 * d) {
                labels = names(false)
                total = labels.sumOf { (text.measureText(it) + padX * 2).toDouble() }.toFloat() + gap * (labels.size - 1)
            }
            var x = (width - total) / 2f
            val top = 14 * d
            val h = 38 * d
            for ((k, id) in tabs.withIndex()) {
                val w = text.measureText(labels[k]) + padX * 2
                val r = RectF(x, top, x + w, top + h)
                pill.color = if (id == sel) navy else 0xEBFFFFFF.toInt()
                c.drawRoundRect(r, h / 2, h / 2, pill)
                text.color = if (id == sel) 0xFFFFFFFF.toInt() else dark
                c.drawText(labels[k], r.left + padX, r.centerY() + text.textSize * 0.36f, text)
                rects += id as Int to r
                x += w + gap
            }
            // 下：番号 / 本数　名前（白い札）と、機種・色・最後に遊んだ日、操作の説明
            val entry = e as RomStore.RomEntry?
            val maxW = width - 32 * d
            sub.textSize = 12 * d
            val hint = context.getString(R.string.cart_hint)
            val hl = StaticLayout.Builder.obtain(hint, 0, hint.length, sub, maxW.toInt()).setAlignment(Layout.Alignment.ALIGN_CENTER).setMaxLines(2).build()
            var bottom = height - 12 * d - hl.height
            c.save(); c.translate(16 * d, bottom); hl.draw(c); c.restore()
            if (entry == null) {
                text.textSize = 16 * d; text.color = dark
                val msg = context.getString(R.string.cart_none_here)
                c.drawText(msg, (width - text.measureText(msg)) / 2f, height / 2f, text)
                return
            }
            sub.textSize = 13 * d
            val platform = when (Library.platformOf(entry)) { 0 -> "GBA"; 1 -> "GBC"; else -> "GB" }
            val played = store.lastPlayed(entry.name)
            val info = listOf(platform, CartColors.name(context, CartColors.colorFor(lib, entry)),
                if (played > 0) context.getString(R.string.last_played, fmt.format(Date(played))) else context.getString(R.string.never_played)).joinToString("　")
            val il = StaticLayout.Builder.obtain(info, 0, info.length, sub, maxW.toInt()).setAlignment(Layout.Alignment.ALIGN_CENTER).setMaxLines(2).build()
            bottom -= il.height + 8 * d
            c.save(); c.translate(16 * d, bottom); il.draw(c); c.restore()
            text.textSize = 17 * d; text.color = dark
            val title = "${(i as Int) + 1} / $n　" + (if (entry.name in Library.favorites(lib)) "★ " else "") + entry.nameWithoutExtension
            val shown = TextUtils.ellipsize(title, text, maxW - 44 * d, TextUtils.TruncateAt.END).toString()
            val tw = text.measureText(shown)
            val ph = 46 * d
            val r = RectF((width - tw) / 2f - 22 * d, bottom - 8 * d - ph, (width + tw) / 2f + 22 * d, bottom - 8 * d)
            pill.color = 0xEBFFFFFF.toInt()
            c.drawRoundRect(r, ph / 2, ph / 2, pill)
            c.drawText(shown, r.left + 22 * d, r.centerY() + text.textSize * 0.36f, text)
        }
    }

    // ---- 3D ----
    private class Mesh(
        val vbo: Int, val count: Int, val frontStart: Int, val frontCount: Int,
        val wmm: Float, val hmm: Float, val quad: FloatArray, val lz: FloatArray,
        var tex: Int = 0,
    )

    private class LabelTex(val tex: Int, val version: Int)

    private inner class Renderer : GLSurfaceView.Renderer {
        private var prog = 0
        private var bgProg = 0
        private var shadowProg = 0
        private val meshes = HashMap<String, Mesh?>()
        private val labels = object : LinkedHashMap<String, LabelTex>(16, 0.75f, true) {}
        private var labelVbo = 0
        private val proj = FloatArray(16)
        private val view = FloatArray(16)
        private val vp = FloatArray(16)
        private val model = FloatArray(16)
        private val mvp = FloatArray(16)
        private val tmp = FloatArray(16)
        private var w = 1
        private var h = 1
        private val eye = floatArrayOf(0f, 0.4f, 1.5f)

        override fun onSurfaceCreated(unused: GL10?, config: EGLConfig?) {
            meshes.clear(); labels.clear()
            prog = program(VS, FS)
            bgProg = program(BG_VS, BG_FS)
            shadowProg = program(SH_VS, SH_FS)
            labelVbo = buildLabelGrid()
            GLES20.glClearColor(0.945f, 0.945f, 0.965f, 1f)
        }

        override fun onSurfaceChanged(unused: GL10?, width: Int, height: Int) {
            w = max(1, width); h = max(1, height)
            GLES20.glViewport(0, 0, w, h)
            val aspect = w.toFloat() / h
            // 横長（試作は 960×600）は縦の画角 26 度。それより縦に長い画面は、横の見え方を合わせて広げる
            // （縦長のスマホでは真ん中を大きめにして、左右のカートリッジは端で少し切れる）
            val tanHalf = tan(Math.toRadians(13.0)).toFloat()
            val fovY = when {
                aspect >= 1.6f -> 26f
                aspect >= 1f -> Math.toDegrees(2.0 * atan(tanHalf * 1.6f / aspect)).toFloat()
                else -> Math.toDegrees(2.0 * atan(tanHalf * 1.0f / aspect)).toFloat()
            }
            Matrix.perspectiveM(proj, 0, fovY, aspect, 0.05f, 400f)
            Matrix.setLookAtM(view, 0, eye[0], eye[1], eye[2], 0f, -0.8f, -20.5f, 0f, 1f, 0f)
            Matrix.multiplyMM(vp, 0, proj, 0, view, 0)
        }

        override fun onDrawFrame(unused: GL10?) {
            val now = SystemClock.uptimeMillis()
            val tSec = (now - t0) / 1000f
            val snapshot: List<RomStore.RomEntry>
            val p: Float
            val ver: Int
            synchronized(lock) { stepLocked(now); snapshot = items; p = pos; ver = artVersion }
            val idx = p.roundToInt()
            if (idx != lastIndex && idx in snapshot.indices) post { tick(index = idx) }

            GLES20.glClear(GLES20.GL_COLOR_BUFFER_BIT or GLES20.GL_DEPTH_BUFFER_BIT)
            drawBackground()

            // 並べる（奥から描く）
            val sway = sin(tSec * 1.5f) * 2.2f
            class Slot(val e: RomStore.RomEntry, val rel: Float, val m: Mesh, val tint: Int, val clear: Boolean)
            val slots = ArrayList<Slot>()
            for (i in snapshot.indices) {
                val rel = i - p
                if (abs(rel) > 1.5f) continue
                val e = snapshot[i]
                val col = CartColors.colorFor(lib, e)
                val m3 = CartColors.mesh3d(col)
                val m = mesh(m3.mesh) ?: mesh(if (col.gba) "gba_gray" else "gb_gray") ?: continue
                slots += Slot(e, rel, m, m3.tint, col.clear)
            }
            slots.sortByDescending { abs(it.rel) }
            GLES20.glEnable(GLES20.GL_DEPTH_TEST)
            GLES20.glEnable(GLES20.GL_BLEND)
            GLES20.glBlendFunc(GLES20.GL_SRC_ALPHA, GLES20.GL_ONE_MINUS_SRC_ALPHA)
            for (s in slots) {
                val rel = s.rel
                val ar = abs(rel)
                val x = SPACING * rel * (1f + 0.12f * ar)
                val z = -DEPTH - DROP * ar.pow(1.6f)
                val fit = min(1f, 65.5f / s.m.hmm)
                var y = -38.5f + s.m.hmm * fit / 2f
                var yaw = BASE_YAW + rel * 40f
                if (ar < 0.5f) {
                    yaw += sway * (0.5f - ar) * 2f
                    y += sin(sway * 2.6f) * 0.7f * (0.5f - ar) * 2f
                }
                val fade = if (ar <= 1f) 1f - 0.22f * ar else max(0f, 0.78f - (ar - 1f) * 1.56f)
                if (fade <= 0.01f) continue
                // 影（床に落ちる、ぼかした楕円）
                drawShadow(x, z, s.m.wmm * fit, fade)
                // 形
                Matrix.setIdentityM(model, 0)
                Matrix.scaleM(model, 0, SCALE, SCALE, SCALE)
                Matrix.translateM(model, 0, x, y, z)
                Matrix.rotateM(model, 0, yaw, 0f, 1f, 0f)
                Matrix.rotateM(model, 0, BASE_PITCH, 1f, 0f, 0f)
                Matrix.scaleM(model, 0, fit, fit, fit)
                Matrix.multiplyMM(mvp, 0, vp, 0, model, 0)
                drawCart(s.m, s.tint, fade, s.clear)
                // ラベル
                val lt = label(s.e, s.m, ver)
                if (lt != 0) drawLabel(s.m, lt, fade)
            }
            GLES20.glDisable(GLES20.GL_BLEND)
        }

        // ---- 壁と床（無地にドット。陰影なし） ----
        private val bgQuad: FloatBuffer = floats(floatArrayOf(
            // 壁（z = -70、400×200、中心 y = 20）
            -200f, -80f, -70f, 200f, -80f, -70f, 200f, 120f, -70f,
            -200f, -80f, -70f, 200f, 120f, -70f, -200f, 120f, -70f,
            // 床（y = -3.4、400×400、中心 z = -20）
            -200f, -3.4f, -220f, 200f, -3.4f, -220f, 200f, -3.4f, 180f,
            -200f, -3.4f, -220f, 200f, -3.4f, 180f, -200f, -3.4f, 180f,
        ))

        private fun drawBackground() {
            GLES20.glDisable(GLES20.GL_DEPTH_TEST)
            GLES20.glUseProgram(bgProg)
            GLES20.glUniformMatrix4fv(GLES20.glGetUniformLocation(bgProg, "uVP"), 1, false, vp, 0)
            val a = GLES20.glGetAttribLocation(bgProg, "aPos")
            GLES20.glBindBuffer(GLES20.GL_ARRAY_BUFFER, 0)
            bgQuad.position(0)
            GLES20.glEnableVertexAttribArray(a)
            GLES20.glVertexAttribPointer(a, 3, GLES20.GL_FLOAT, false, 12, bgQuad)
            GLES20.glUniform1f(GLES20.glGetUniformLocation(bgProg, "uFloor"), 0f)
            GLES20.glDrawArrays(GLES20.GL_TRIANGLES, 0, 6)
            GLES20.glUniform1f(GLES20.glGetUniformLocation(bgProg, "uFloor"), 1f)
            GLES20.glDrawArrays(GLES20.GL_TRIANGLES, 6, 6)
            GLES20.glDisableVertexAttribArray(a)
        }

        private val shadowQuad: FloatBuffer = floats(floatArrayOf(-1f, -1f, 1f, -1f, 1f, 1f, -1f, -1f, 1f, 1f, -1f, 1f))

        private fun drawShadow(x: Float, z: Float, wmm: Float, fade: Float) {
            // 太陽は左手前の上から：影は少し右の奥へ伸びる
            GLES20.glDepthMask(false)
            GLES20.glUseProgram(shadowProg)
            Matrix.setIdentityM(model, 0)
            Matrix.scaleM(model, 0, SCALE, SCALE, SCALE)
            Matrix.translateM(model, 0, x + 9f, -33.95f, z - 26f)
            Matrix.scaleM(model, 0, wmm * 0.62f, 1f, 34f)
            Matrix.multiplyMM(mvp, 0, vp, 0, model, 0)
            GLES20.glUniformMatrix4fv(GLES20.glGetUniformLocation(shadowProg, "uMVP"), 1, false, mvp, 0)
            GLES20.glUniform1f(GLES20.glGetUniformLocation(shadowProg, "uAlpha"), 0.20f * fade)
            val a = GLES20.glGetAttribLocation(shadowProg, "aXZ")
            GLES20.glBindBuffer(GLES20.GL_ARRAY_BUFFER, 0)
            shadowQuad.position(0)
            GLES20.glEnableVertexAttribArray(a)
            GLES20.glVertexAttribPointer(a, 2, GLES20.GL_FLOAT, false, 8, shadowQuad)
            GLES20.glDrawArrays(GLES20.GL_TRIANGLES, 0, 6)
            GLES20.glDisableVertexAttribArray(a)
            GLES20.glDepthMask(true)
        }

        // ---- カートリッジ ----
        private fun bindCommon(stride: Int) {
            GLES20.glUseProgram(prog)
            GLES20.glUniformMatrix4fv(GLES20.glGetUniformLocation(prog, "uMVP"), 1, false, mvp, 0)
            GLES20.glUniformMatrix4fv(GLES20.glGetUniformLocation(prog, "uModel"), 1, false, model, 0)
            GLES20.glUniform3f(GLES20.glGetUniformLocation(prog, "uEye"), eye[0], eye[1], eye[2])
            val aPos = GLES20.glGetAttribLocation(prog, "aPos")
            val aNrm = GLES20.glGetAttribLocation(prog, "aNrm")
            val aUv = GLES20.glGetAttribLocation(prog, "aUv")
            val aCol = GLES20.glGetAttribLocation(prog, "aCol")
            GLES20.glEnableVertexAttribArray(aPos); GLES20.glVertexAttribPointer(aPos, 3, GLES20.GL_FLOAT, false, stride, 0)
            GLES20.glEnableVertexAttribArray(aNrm); GLES20.glVertexAttribPointer(aNrm, 3, GLES20.GL_FLOAT, false, stride, 12)
            GLES20.glEnableVertexAttribArray(aUv); GLES20.glVertexAttribPointer(aUv, 2, GLES20.GL_FLOAT, false, stride, 24)
            GLES20.glEnableVertexAttribArray(aCol); GLES20.glVertexAttribPointer(aCol, 3, GLES20.GL_FLOAT, false, stride, 32)
        }

        private fun drawCart(m: Mesh, tint: Int, fade: Float, clear: Boolean) {
            GLES20.glBindBuffer(GLES20.GL_ARRAY_BUFFER, m.vbo)
            bindCommon(STRIDE)
            GLES20.glActiveTexture(GLES20.GL_TEXTURE0)
            GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, m.tex)
            GLES20.glUniform1i(GLES20.glGetUniformLocation(prog, "uTex"), 0)
            val uTint = GLES20.glGetUniformLocation(prog, "uTint")
            if (tint != 0) GLES20.glUniform4f(uTint, ((tint shr 16) and 255) / 255f, ((tint shr 8) and 255) / 255f, (tint and 255) / 255f, 1f)
            else GLES20.glUniform4f(uTint, 0f, 0f, 0f, 0f)
            val uUse = GLES20.glGetUniformLocation(prog, "uUseTex")
            val uAlpha = GLES20.glGetUniformLocation(prog, "uAlpha")
            // 側面（頂点の色）。透ける色の側面は殻の断面なので、ほぼ不透明のまま
            GLES20.glUniform1f(uUse, 0f)
            GLES20.glUniform1f(uAlpha, (1f - (1f - fade) * 0.30f) * (if (clear) 0.62f else 1f))
            GLES20.glDrawArrays(GLES20.GL_TRIANGLES, 0, m.frontStart)
            // 表（写真）
            GLES20.glUniform1f(uUse, 1f)
            GLES20.glUniform1f(uAlpha, fade)
            GLES20.glDrawArrays(GLES20.GL_TRIANGLES, m.frontStart, m.frontCount)
        }

        private fun drawLabel(m: Mesh, tex: Int, fade: Float) {
            // ラベル面の網（11×11）を、このカートリッジのラベルの四隅と高さに合わせる
            GLES20.glBindBuffer(GLES20.GL_ARRAY_BUFFER, labelVbo)
            GLES20.glUseProgram(prog)
            bindLabel(m)
            GLES20.glActiveTexture(GLES20.GL_TEXTURE0)
            GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, tex)
            GLES20.glUniform1i(GLES20.glGetUniformLocation(prog, "uTex"), 0)
            GLES20.glUniform4f(GLES20.glGetUniformLocation(prog, "uTint"), 0f, 0f, 0f, 0f)
            GLES20.glUniform1f(GLES20.glGetUniformLocation(prog, "uUseTex"), 1f)
            GLES20.glUniform1f(GLES20.glGetUniformLocation(prog, "uAlpha"), fade)
            GLES20.glDrawArrays(GLES20.GL_TRIANGLES, 0, LABEL_SEG * LABEL_SEG * 6)
        }

        private val labelData = FloatArray(LABEL_SEG * LABEL_SEG * 6 * 11)
        private val labelBuf: FloatBuffer = ByteBuffer.allocateDirect(labelData.size * 4).order(ByteOrder.nativeOrder()).asFloatBuffer()

        private fun bindLabel(m: Mesh) {
            // 四隅（TL, TR, BR, BL）を双一次で補間し、高さは網の値（少しだけ手前に浮かせる）
            fun vx(u: Float, v: Float): FloatArray {
                val q = m.quad
                val x = (q[0] * (1 - u) + q[2] * u) * (1 - v) + (q[6] * (1 - u) + q[4] * u) * v
                val y = (q[1] * (1 - u) + q[3] * u) * (1 - v) + (q[7] * (1 - u) + q[5] * u) * v
                val gx = (u * LABEL_SEG).roundToInt().coerceIn(0, LABEL_SEG)
                val gy = (v * LABEL_SEG).roundToInt().coerceIn(0, LABEL_SEG)
                val z = m.lz[gy * (LABEL_SEG + 1) + gx] + 0.06f
                return floatArrayOf(x, y, z)
            }
            var k = 0
            for (gy in 0 until LABEL_SEG) for (gx in 0 until LABEL_SEG) {
                val u0 = gx / LABEL_SEG.toFloat(); val u1 = (gx + 1) / LABEL_SEG.toFloat()
                val v0 = gy / LABEL_SEG.toFloat(); val v1 = (gy + 1) / LABEL_SEG.toFloat()
                for ((u, v) in listOf(u0 to v0, u1 to v0, u1 to v1, u0 to v0, u1 to v1, u0 to v1)) {
                    val p = vx(u, v)
                    labelData[k++] = p[0]; labelData[k++] = p[1]; labelData[k++] = p[2]
                    labelData[k++] = 0f; labelData[k++] = 0f; labelData[k++] = 1f
                    labelData[k++] = u; labelData[k++] = v
                    labelData[k++] = 1f; labelData[k++] = 1f; labelData[k++] = 1f
                }
            }
            labelBuf.position(0); labelBuf.put(labelData); labelBuf.position(0)
            GLES20.glBufferData(GLES20.GL_ARRAY_BUFFER, labelData.size * 4, labelBuf, GLES20.GL_DYNAMIC_DRAW)
            bindCommon(STRIDE)
        }

        private fun buildLabelGrid(): Int {
            val ids = IntArray(1)
            GLES20.glGenBuffers(1, ids, 0)
            return ids[0]
        }

        // ---- 読み込み ----
        private fun mesh(id: String): Mesh? {
            if (meshes.containsKey(id)) return meshes[id]
            val m = runCatching { loadMesh(id) }.getOrNull()
            meshes[id] = m
            return m
        }

        private fun loadMesh(id: String): Mesh {
            val bytes = context.assets.open("carts3d/$id.bin").use { it.readBytes() }
            val b = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
            val magic = ByteArray(4); b.get(magic)
            check(String(magic) == "C3D2")
            val wmm = b.float; val hmm = b.float; b.float
            val quad = FloatArray(8) { b.float }
            val lz = FloatArray(121) { b.float }
            val nv = b.int
            val pos = FloatArray(nv * 3) { b.float }
            val uv = FloatArray(nv * 2) { b.float }
            val col = FloatArray(nv * 3) { (b.get().toInt() and 255) / 255f }
            val nf = b.int
            val front = ShortArray(nf * 3) { b.short }
            val ns = b.int
            val side = ShortArray(ns * 3) { b.short }
            // 面ごとの法線にするため、三角形ごとに頂点をばらす（側面 → 表の順）
            val out = FloatArray((ns + nf) * 3 * 11)
            var k = 0
            fun emit(tri: ShortArray, t: Int) {
                val a = tri[t * 3].toInt() and 0xFFFF; val bb = tri[t * 3 + 1].toInt() and 0xFFFF; val c = tri[t * 3 + 2].toInt() and 0xFFFF
                val ux = pos[bb * 3] - pos[a * 3]; val uy = pos[bb * 3 + 1] - pos[a * 3 + 1]; val uz = pos[bb * 3 + 2] - pos[a * 3 + 2]
                val vx = pos[c * 3] - pos[a * 3]; val vy = pos[c * 3 + 1] - pos[a * 3 + 1]; val vz = pos[c * 3 + 2] - pos[a * 3 + 2]
                var nx = uy * vz - uz * vy; var ny = uz * vx - ux * vz; var nz = ux * vy - uy * vx
                val l = kotlin.math.sqrt(nx * nx + ny * ny + nz * nz).takeIf { it > 1e-9f } ?: 1f
                nx /= l; ny /= l; nz /= l
                for (vi in intArrayOf(a, bb, c)) {
                    out[k++] = pos[vi * 3]; out[k++] = pos[vi * 3 + 1]; out[k++] = pos[vi * 3 + 2]
                    out[k++] = nx; out[k++] = ny; out[k++] = nz
                    out[k++] = uv[vi * 2]; out[k++] = uv[vi * 2 + 1]
                    out[k++] = col[vi * 3]; out[k++] = col[vi * 3 + 1]; out[k++] = col[vi * 3 + 2]
                }
            }
            for (t in 0 until ns) emit(side, t)
            for (t in 0 until nf) emit(front, t)
            val ids = IntArray(1)
            GLES20.glGenBuffers(1, ids, 0)
            GLES20.glBindBuffer(GLES20.GL_ARRAY_BUFFER, ids[0])
            GLES20.glBufferData(GLES20.GL_ARRAY_BUFFER, out.size * 4, floats(out), GLES20.GL_STATIC_DRAW)
            val m = Mesh(ids[0], (ns + nf) * 3, ns * 3, nf * 3, wmm, hmm, quad, lz)
            val bmp = context.assets.open("carts3d/$id.webp").use { BitmapFactory.decodeStream(it) }
            m.tex = upload(bmp)
            bmp.recycle()
            return m
        }

        private fun upload(bmp: Bitmap): Int {
            val ids = IntArray(1)
            GLES20.glGenTextures(1, ids, 0)
            GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, ids[0])
            GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_MIN_FILTER, GLES20.GL_LINEAR_MIPMAP_LINEAR)
            GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_MAG_FILTER, GLES20.GL_LINEAR)
            GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_WRAP_S, GLES20.GL_CLAMP_TO_EDGE)
            GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_WRAP_T, GLES20.GL_CLAMP_TO_EDGE)
            GLUtils.texImage2D(GLES20.GL_TEXTURE_2D, 0, bmp, 0)
            GLES20.glGenerateMipmap(GLES20.GL_TEXTURE_2D)
            return ids[0]
        }

        /** ラベルの絵（本物のラベル → ボックスアート → 画面写真 → ゲームの名前）。ラベルの形に合わせて切り抜く */
        private fun label(e: RomStore.RomEntry, m: Mesh, ver: Int): Int {
            val key = e.name + "|" + m.wmm + "x" + m.hmm
            labels[key]?.let { if (it.version == ver) return it.tex else { GLES20.glDeleteTextures(1, intArrayOf(it.tex), 0); labels.remove(key) } }
            val q = m.quad
            val lw = abs((q[2] - q[0] + q[4] - q[6]) / 2f)
            val lh = abs((q[1] - q[7] + q[3] - q[5]) / 2f)
            val bmp = runCatching { labelBitmap(e, lw / lh) }.getOrNull() ?: return 0
            val t = upload(bmp)
            bmp.recycle()
            labels[key] = LabelTex(t, ver)
            // 古いものを捨てる（12 枚まで）
            while (labels.size > 12) {
                val first = labels.entries.iterator().next()
                GLES20.glDeleteTextures(1, intArrayOf(first.value.tex), 0)
                labels.remove(first.key)
            }
            return t
        }

        private fun labelBitmap(e: RomStore.RomEntry, aspect: Float): Bitmap {
            val outW = 512
            val outH = (outW / aspect).roundToInt().coerceIn(64, 1024)
            val out = Bitmap.createBitmap(outW, outH, Bitmap.Config.ARGB_8888)
            val c = Canvas(out)
            val lf = BoxArt.labelFile(store, e.name)
            val bf = BoxArt.file(store, e.name)
            val sf = store.thumbFile(e.name)
            val f = if (lf.exists()) lf else if (bf.exists()) bf else if (sf.exists()) sf else null
            val src = f?.let {
                val o = BitmapFactory.Options().apply { inJustDecodeBounds = true }
                BitmapFactory.decodeFile(it.path, o)
                var s = 1
                while (max(o.outWidth, o.outHeight) / (s * 2) >= 700) s *= 2
                BitmapFactory.decodeFile(it.path, BitmapFactory.Options().apply { inSampleSize = s })
            }
            if (src != null) {
                // ラベルの形いっぱいに（はみ出す所は切る）
                val sc = max(outW / src.width.toFloat(), outH / src.height.toFloat())
                val dw = src.width * sc; val dh = src.height * sc
                c.drawBitmap(src, null, RectF((outW - dw) / 2f, (outH - dh) / 2f, (outW + dw) / 2f, (outH + dh) / 2f), Paint(Paint.FILTER_BITMAP_FLAG))
                src.recycle()
            } else {
                // 名前のラベル（試作と同じ紺のラベルに白い字）
                val p = Paint(Paint.ANTI_ALIAS_FLAG)
                p.shader = LinearGradient(0f, 0f, 0f, outH.toFloat(), 0xFF2C2F66.toInt(), 0xFF16173A.toInt(), Shader.TileMode.CLAMP)
                c.drawRect(0f, 0f, outW.toFloat(), outH.toFloat(), p)
                val tp = TextPaint(Paint.ANTI_ALIAS_FLAG).apply { color = 0xFFFFFFFF.toInt(); typeface = Typeface.DEFAULT_BOLD; textSize = outW * 0.085f }
                val name = e.nameWithoutExtension
                val lay = StaticLayout.Builder.obtain(name, 0, name.length, tp, (outW * 0.84f).toInt()).setAlignment(Layout.Alignment.ALIGN_CENTER)
                    .setMaxLines(3).setEllipsize(TextUtils.TruncateAt.END).build()
                c.save(); c.translate(outW * 0.08f, (outH - lay.height) / 2f); lay.draw(c); c.restore()
            }
            return out
        }
    }

    companion object {
        private const val DEPTH = 205f
        private const val SPACING = 76f
        private const val DROP = 185f
        private const val BASE_YAW = 14f
        private const val BASE_PITCH = -8f
        private const val SCALE = 0.1f
        private const val STRIDE = 11 * 4
        private const val LABEL_SEG = 10

        private fun floats(a: FloatArray): FloatBuffer =
            ByteBuffer.allocateDirect(a.size * 4).order(ByteOrder.nativeOrder()).asFloatBuffer().apply { put(a); position(0) }

        @Suppress("unused")
        private fun shorts(a: ShortArray): ShortBuffer =
            ByteBuffer.allocateDirect(a.size * 2).order(ByteOrder.nativeOrder()).asShortBuffer().apply { put(a); position(0) }

        private fun shader(type: Int, src: String): Int {
            val s = GLES20.glCreateShader(type)
            GLES20.glShaderSource(s, src)
            GLES20.glCompileShader(s)
            return s
        }

        private fun program(vs: String, fs: String): Int {
            val p = GLES20.glCreateProgram()
            GLES20.glAttachShader(p, shader(GLES20.GL_VERTEX_SHADER, vs))
            GLES20.glAttachShader(p, shader(GLES20.GL_FRAGMENT_SHADER, fs))
            GLES20.glLinkProgram(p)
            return p
        }

        // カートリッジ：表は写真、側面は頂点の色。明かりは試作と同じ（環境光が強く、太陽と正面の弱い光）
        private const val VS = """
            uniform mat4 uMVP; uniform mat4 uModel;
            attribute vec3 aPos; attribute vec3 aNrm; attribute vec2 aUv; attribute vec3 aCol;
            varying vec3 vN; varying vec2 vUv; varying vec3 vCol; varying vec3 vW;
            void main() {
                gl_Position = uMVP * vec4(aPos, 1.0);
                vW = (uModel * vec4(aPos, 1.0)).xyz;
                vN = (uModel * vec4(aNrm, 0.0)).xyz;
                vUv = aUv; vCol = aCol;
            }"""
        private const val FS = """
            precision mediump float;
            uniform sampler2D uTex; uniform float uUseTex; uniform float uAlpha; uniform vec4 uTint; uniform vec3 uEye;
            varying vec3 vN; varying vec2 vUv; varying vec3 vCol; varying vec3 vW;
            void main() {
                vec4 c = uUseTex > 0.5 ? texture2D(uTex, vUv) : vec4(vCol, 1.0);
                if (c.a < 0.35) discard;
                if (uTint.a > 0.5) {
                    float l = dot(c.rgb, vec3(0.299, 0.587, 0.114));
                    c.rgb = clamp(uTint.rgb * (l / 0.78) * 1.05, 0.0, 1.0);
                }
                vec3 n = normalize(vN);
                vec3 v = normalize(uEye - vW);
                if (dot(n, v) < 0.0) n = -n;
                vec3 l1 = normalize(vec3(-0.185, 0.643, 0.743));
                vec3 l2 = normalize(vec3(0.0, 0.309, 0.951));
                float diff = 0.80 + 0.32 * max(dot(n, l1), 0.0) + 0.12 * max(dot(n, l2), 0.0);
                vec3 hv = normalize(l1 + v);
                float spec = pow(max(dot(n, hv), 0.0), 40.0) * 0.10;
                gl_FragColor = vec4(min(c.rgb * diff + spec, 1.0), uAlpha);
            }"""

        // 壁と床：無地にドット（5 の間隔、0.6 の四角）
        private const val BG_VS = """
            uniform mat4 uVP; attribute vec3 aPos; varying vec3 vW;
            void main() { gl_Position = uVP * vec4(aPos, 1.0); vW = aPos; }"""
        private const val BG_FS = """
            precision highp float;
            uniform float uFloor; varying vec3 vW;
            void main() {
                vec2 p = uFloor > 0.5 ? vW.xz : vW.xy;
                vec2 f = fract(p / 5.0);
                vec3 base = vec3(0.945, 0.945, 0.965);
                bool dot = f.x >= 0.4375 && f.x < 0.5625 && f.y >= 0.4375 && f.y < 0.5625;
                gl_FragColor = vec4(dot ? mix(base, vec3(0.62, 0.68, 0.82), 0.45) : base, 1.0);
            }"""

        // 影：ぼかした楕円
        private const val SH_VS = """
            uniform mat4 uMVP; attribute vec2 aXZ; varying vec2 vP;
            void main() { gl_Position = uMVP * vec4(aXZ.x, 0.0, aXZ.y, 1.0); vP = aXZ; }"""
        private const val SH_FS = """
            precision mediump float;
            uniform float uAlpha; varying vec2 vP;
            void main() { float r = length(vP); float a = uAlpha * smoothstep(1.0, 0.25, r); gl_FragColor = vec4(0.18, 0.20, 0.30, a); }"""
    }
}
