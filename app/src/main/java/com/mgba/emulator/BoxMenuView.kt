package com.mgba.emulator

import android.animation.ValueAnimator
import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapShader
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Rect
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.Typeface
import android.text.TextPaint
import android.text.TextUtils
import android.util.AttributeSet
import android.util.LruCache
import android.view.GestureDetector
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.View
import android.view.animation.DecelerateInterpolator
import java.util.concurrent.Executors
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.roundToInt

/**
 * ボックスアートのメニュー（v1.15.0）
 * =====================================================================
 * 3D のカートリッジメニュー（cart3d/godot/shelf.gd）と同じ見た目で、カートリッジの代わりにボックスアートを横に並べる 2D の画面。
 * Godot（3D）は使わず、この 1 つのファイルだけで描く（Canvas）。設定 → 「メニューの見た目」 → 「ボックスアートのメニュー」で出る。
 *
 * ■ ほかの AI・人が作り直すとき
 *   - この View だけを差し替えればよい。外とのやり取りは下の「外から使うもの」だけ（MainActivity が使う）。
 *   - 詳しい仕様は docs/box-menu.md（見た目の数値・操作・つなぎ方）。
 *
 * ■ 外から使うもの（MainActivity から）
 *   store / lib           … ROM の置き場所・ライブラリの設定（setup で渡す）
 *   submit(list)          … 表示するゲームの一覧（並べ替え・お気に入りの絞り込みは済んだもの）
 *   refreshArt(names)     … ボックスアートが届いたゲームだけ描き直す（null なら全部）
 *   onLaunch(entry)       … ゲームを起動する
 *   onMenu(entry)         … ゲームの長押しメニュー（名前の変更・削除など）
 *   onSettings()          … 右上の歯車（シンプルなメニューに切り替える・設定・並べ替え・お気に入りだけ・ゲームを追加）
 *
 * ■ 見た目（3D のメニューと同じ値）
 *   背景：#F1F1F6 の無地に、91 単位（Godot の 960×600 基準）ごとの小さな点（約 10 単位。#F1F1F6 と #9EADD1 を 45% まぜた色）
 *         ※ 3D 側は壁のテクスチャの点を投影したもの。実レンダー（960×600 と 1920×1200）で間隔 91・大きさ約 10 を実測した値
 *   左上：機種のタブ（すべて・ゲームボーイ・ゲームボーイカラー・ゲームボーイアドバンス）。選んでいるものは紫 #7C6BF0 に白い字、
 *         ほかは半透明の暗い紫（#2A2440 の 12%）に #3A3648 の字。角はまるい
 *   右上：歯車（半透明の暗い紫の円）
 *   真ん中：ボックスアートを横に並べる。いつも正面向き。真ん中のものは大きく（1.0）、離れるほど小さく・少しうすく（枠の線は付けない）
 *   下：白い札（92%）にゲーム名
 *
 * ■ 操作（3D のメニューと同じ）
 *   指：左右にすべらせて選ぶ（はなすと一番近いものに止まる）。真ん中をタップ → 起動。ほかをタップ → そこへ動く。長押し → メニュー
 *   ボタン：左右 → 選ぶ、A（決定） → 起動、X → メニュー、Y → 設定を開く、L・R（L2・R2） → 機種を前後に切り替え、B では閉じない
 */
class BoxMenuView @JvmOverloads constructor(context: Context, attrs: AttributeSet? = null) : View(context, attrs) {

    // ---- 外から使うもの ------------------------------------------------------
    var onLaunch: ((RomStore.RomEntry) -> Unit)? = null
    var onMenu: ((RomStore.RomEntry) -> Unit)? = null
    var onSettings: (() -> Unit)? = null
    lateinit var store: RomStore
    lateinit var lib: android.content.SharedPreferences

    /** 表示するゲームを渡す。今選んでいるゲームはそのまま選んだままにする */
    fun submit(list: List<RomStore.RomEntry>) {
        all = list
        applyFilter(keep = view.getOrNull(target)?.name ?: lib.getString(KEY_LAST, null))
    }

    /** ボックスアートが届いたゲームだけ描き直す（null なら全部） */
    fun refreshArt(names: Collection<String>? = null) {
        if (names == null) { art.evictAll(); missing.clear() }
        else for (n in names) { art.remove(n); missing.remove(n) }
        invalidate()
    }

    // ---- 値（3D のメニューと同じ色。大きさは dp） ------------------------------
    private val dp = resources.displayMetrics.density
    private val bgColor = Color.rgb(241, 241, 246)
    private val dotColor = mix(bgColor, Color.rgb(158, 173, 209), 0.45f)
    private val tabOn = Color.rgb(124, 107, 240)
    private val tabOff = Color.argb(31, 42, 36, 64)
    private val tabTextOn = Color.WHITE
    private val tabTextOff = Color.rgb(58, 54, 72)
    private val captionText = Color.rgb(31, 31, 43)

    private companion object {
        const val KEY_LAST = "boxMenuLast"     // 最後に選んでいたゲーム（次に開いたときもそこから）
        const val KEY_TAB = "boxMenuTab"       // 最後の機種のタブ
        val TAB_IDS = intArrayOf(-1, 2, 1, 0)  // すべて・GB・GBC・GBA（Library.platformOf の値）
        const val SIDE_SCALE = 0.68f           // 隣のボックスの大きさ（真ん中 ＝ 1.0）
        const val FAR_SCALE = 0.52f            // 2 つ以上離れたボックスの大きさ
        const val LONG_PRESS_MS = 500L
    }

    // ---- 状態 ---------------------------------------------------------------
    private var all: List<RomStore.RomEntry> = emptyList()
    private var view: List<RomStore.RomEntry> = emptyList()   // タブで絞った一覧
    private var tab = 0                                        // TAB_IDS の何番目
    private var pos = 0f                                       // 今見えている位置（小数。0 ＝ 1 つ目が真ん中）
    private var target = 0                                     // 止まる先
    private var anim: ValueAnimator? = null

    init {
        isFocusable = true
        isFocusableInTouchMode = true
        setBackgroundColor(bgColor)
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        if (::lib.isInitialized) tab = lib.getInt(KEY_TAB, 0).coerceIn(0, TAB_IDS.size - 1)
    }

    private fun applyFilter(keep: String?) {
        val id = TAB_IDS[tab]
        view = if (id < 0) all else all.filter { Library.platformOf(it) == id }
        val i = keep?.let { k -> view.indexOfFirst { it.name == k } } ?: -1
        target = if (i >= 0) i else target.coerceIn(0, max(0, view.size - 1))
        pos = target.toFloat()
        invalidate()
    }

    // ---- ボックスアートの読み込み（裏で。読めたら描き直す） ----------------------
    private val art = object : LruCache<String, Bitmap>(24 * 1024 * 1024) {
        override fun sizeOf(key: String, value: Bitmap) = value.byteCount
    }
    private val missing = HashSet<String>()
    private val loading = HashSet<String>()
    private val loader = Executors.newFixedThreadPool(2)

    private fun boxOf(e: RomStore.RomEntry): Bitmap? {
        art.get(e.name)?.let { return it }
        if (e.name in missing || e.name in loading || loader.isShutdown) return null
        loading += e.name
        val maxPx = (min(width, height) * 0.8f).roundToInt().coerceIn(256, 1024)
        loader.execute {
            val f = BoxArt.file(store, e.name)
            val bmp = if (f.exists()) runCatching { BoxArt.thumb(f, maxPx) }.getOrNull() else null
            post {
                loading -= e.name
                if (bmp != null) art.put(e.name, bmp) else missing += e.name
                invalidate()
            }
        }
        return null
    }

    override fun onDetachedFromWindow() {
        super.onDetachedFromWindow()
        anim?.cancel()
        loader.shutdownNow()
    }

    // ---- 描く ---------------------------------------------------------------
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
    private val textPaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply { typeface = Typeface.DEFAULT_BOLD }
    private var dots: BitmapShader? = null
    private val gear: Bitmap? by lazy { runCatching { android.graphics.BitmapFactory.decodeResource(resources, R.drawable.box_menu_gear) }.getOrNull() }
    private val tabRects = ArrayList<RectF>()
    private val gearRect = RectF()
    private val captionRect = RectF()
    private val boxRects = HashMap<Int, RectF>()   // 見えているボックスの位置（タップの判定用）

    /*
     * 3D のメニュー（Godot）は 960×600 を基準に、画面に合わせて全体を拡大している（stretch：canvas_items・expand）。
     * 同じ位置・大きさにするため、ここでも「Godot の 1 単位 ＝ u ピクセル」で描く（v1.16.1）
     */
    private val u: Float get() = min(width / 960f, height / 600f).coerceAtLeast(0.1f)
    private val vpW: Float get() = width / u
    private val vpH: Float get() = height / u
    private fun insetL() = (rootWindowInsets?.systemWindowInsetLeft ?: 0) / u
    private fun insetR() = (rootWindowInsets?.systemWindowInsetRight ?: 0) / u
    private fun compact() = vpW - insetL() - insetR() < 1060f

    override fun onDraw(canvas: Canvas) {
        drawBackground(canvas)
        drawTabs(canvas)
        drawGear(canvas)
        val menuBottom = max(76f * u, max(tabRects.maxOfOrNull { it.bottom } ?: 0f, gearRect.bottom))
        layoutCaption()
        drawBoxes(canvas, menuBottom + 12f * u, captionRect.top - 12f * u)
        drawCaption(canvas)
    }

    private var dotsTilePx = 0

    private fun drawBackground(c: Canvas) {
        // 3D のメニュー（Godot）の実レンダーで実測：点は 91 単位ごと・大きさ約 10 単位、中心の位置は (69, 99) から 91 ごと
        // （タイル内では中心 (69, 8)）。dp 基準だと画面の拡大率（u）とずれて、3D 側と間隔・大きさが違って見えた
        val s = (91f * u).roundToInt().coerceAtLeast(16)
        if (dots == null || s != dotsTilePx) {
            dotsTilePx = s
            val b = Bitmap.createBitmap(s, s, Bitmap.Config.ARGB_8888)
            b.eraseColor(bgColor)
            val d = (10f * u).roundToInt().coerceAtLeast(1)
            val cx = (69f / 91f * s).roundToInt()
            val cy = (8f / 91f * s).roundToInt()
            Canvas(b).drawRect(Rect(cx - d / 2, cy - d / 2, cx - d / 2 + d, cy - d / 2 + d), Paint().apply { color = dotColor })
            dots = BitmapShader(b, Shader.TileMode.REPEAT, Shader.TileMode.REPEAT)
        }
        paint.shader = dots
        c.drawRect(0f, 0f, width.toFloat(), height.toFloat(), paint)
        paint.shader = null
    }

    private fun drawTabs(c: Canvas) {
        // menu_tabs.gd と同じ：左上 (18, 14)、間 10（狭い画面は 6）、文字 26（18）、左右の余白 22（12）、上下 11（9）、角 28（22）
        val names = intArrayOf(R.string.cart_tab_all, R.string.cart_tab_gb, R.string.cart_tab_gbc, R.string.cart_tab_gba)
        val small = compact()
        textPaint.typeface = Typeface.DEFAULT
        textPaint.textSize = (if (small) 18f else 26f) * u
        val padX = (if (small) 12f else 22f) * u
        val padY = (if (small) 9f else 11f) * u
        val radius = (if (small) 22f else 28f) * u
        val fm = textPaint.fontMetrics
        val h = (fm.descent - fm.ascent) + padY * 2
        var x = (18f + insetL()) * u
        val y = 14f * u
        tabRects.clear()
        for ((i, res) in names.withIndex()) {
            val label = context.getString(res)
            val w = textPaint.measureText(label) + padX * 2
            val r = RectF(x, y, x + w, y + h)
            tabRects += r
            paint.color = if (i == tab) tabOn else tabOff
            c.drawRoundRect(r, min(radius, h / 2), min(radius, h / 2), paint)
            textPaint.color = if (i == tab) tabTextOn else tabTextOff
            c.drawText(label, r.centerX() - textPaint.measureText(label) / 2, r.centerY() - (fm.descent + fm.ascent) / 2, textPaint)
            x += w + (if (small) 6f else 10f) * u
        }
    }

    private fun drawGear(c: Canvas) {
        // menu_settings_button.gd と同じ：(画面の幅 − 78 − 右の帯, 12) に 60×60 の円、歯車は内側 12 あけて
        val left = (vpW - 78f - insetR()) * u
        gearRect.set(left, 12f * u, left + 60f * u, 72f * u)
        paint.color = tabOff
        c.drawOval(gearRect, paint)
        gear?.let { g ->
            val pad = 12f * u
            c.drawBitmap(g, null, RectF(gearRect.left + pad, gearRect.top + pad, gearRect.right - pad, gearRect.bottom - pad), paint)
        }
    }

    private fun layoutCaption() {
        // shelf.gd と同じ：下から 84 の所に、高さ 60・画面の幅いっぱいの札
        captionRect.set(0f, (vpH - 84f) * u, width.toFloat(), (vpH - 24f) * u)
    }

    private fun drawCaption(c: Canvas) {
        // shelf.gd と同じ：白（92%）・角 32・左右の余白 28・文字 36（ふつうの太さ）・#1F1F2B
        // 札は一覧が空でも常に出す（Godot 側は Label の地を常に出している）
        paint.color = Color.argb(235, 255, 255, 255)
        c.drawRoundRect(captionRect, 32f * u, 32f * u, paint)
        val e = view.getOrNull(target) ?: return
        textPaint.typeface = Typeface.DEFAULT
        textPaint.textSize = 36f * u
        textPaint.color = captionText
        // 3D 側はお気に入りのゲーム名に「★ 」が付いて届く（CartMenuActivity.intent）ので、こちらも付ける
        val shown = (if (e.name in Library.favorites(lib)) "★ " else "") + e.nameWithoutExtension
        val name = TextUtils.ellipsize(shown, textPaint, captionRect.width() - 56f * u, TextUtils.TruncateAt.END).toString()
        c.drawText(name, captionRect.centerX() - textPaint.measureText(name) / 2, captionRect.centerY() - (textPaint.descent() + textPaint.ascent()) / 2, textPaint)
    }

    /** 真ん中からの離れ具合 o（小数）→ 大きさ */
    private fun scaleAt(o: Float): Float {
        val a = abs(o)
        return when {
            a <= 1f -> 1f + (SIDE_SCALE - 1f) * a
            a <= 2f -> SIDE_SCALE + (FAR_SCALE - SIDE_SCALE) * (a - 1f)
            else -> FAR_SCALE
        }
    }

    /** 真ん中からの離れ具合 o → 横の位置（真ん中からの距離。1 つ目は大きいので広め） */
    private fun offsetAt(o: Float, boxW: Float): Float {
        val a = abs(o)
        val step1 = boxW * (0.5f + SIDE_SCALE * 0.5f) + 18 * dp   // 真ん中と隣の中心の間
        val stepN = boxW * SIDE_SCALE * 0.5f + boxW * FAR_SCALE * 0.5f + 12 * dp
        val d = if (a <= 1f) step1 * a else step1 + stepN * (a - 1f)
        return if (o < 0) -d else d
    }

    private fun drawBoxes(c: Canvas, top: Float, bottom: Float) {
        boxRects.clear()
        // 一覧が空のときは何も描かない（3D のメニューと同じ。以前は empty_list の文字を出していた）
        if (view.isEmpty()) return
        val areaH = max(40 * dp, bottom - top)
        val boxH = areaH / 1.12f                  // 真ん中のボックスの高さ（3D のメニューのカートリッジと同じ：上下のメニューのあいだの 1/1.12）
        val boxW = min(boxH * 0.92f, width * 0.62f)
        val cy = (top + bottom) / 2
        val first = max(0, (pos - 4).toInt())
        val last = min(view.size - 1, (pos + 4).toInt() + 1)
        // 遠いものから描く（真ん中が一番上に重なる）
        val order = (first..last).sortedByDescending { abs(it - pos) }
        for (i in order) {
            val o = i - pos
            if (abs(o) > 3.6f) continue
            val e = view[i]
            val s = scaleAt(o)
            val cx = width / 2f + offsetAt(o, boxW)
            val bmp = boxOf(e)
            // ボックスの縦横は絵の比率に合わせる（GB は縦長、GBA は横長が多い）。絵がなければ正方形に近い札
            val ratio = bmp?.let { it.width.toFloat() / it.height } ?: 0.9f
            var h = boxH * s
            var w = h * ratio
            if (w > boxW * 1.4f * s) { w = boxW * 1.4f * s; h = w / ratio }
            val r = RectF(cx - w / 2, cy - h / 2, cx + w / 2, cy + h / 2)
            if (r.right < -w || r.left > width + w) continue
            boxRects[i] = r
            val fade = (1f - (abs(o) - 1f).coerceIn(0f, 2f) * 0.25f)
            val alpha = (255 * fade).roundToInt()
            // 影
            paint.color = Color.argb((60 * fade).roundToInt(), 20, 20, 40)
            c.drawRoundRect(RectF(r.left + 3 * dp, r.top + 6 * dp, r.right + 3 * dp, r.bottom + 6 * dp), 8 * dp, 8 * dp, paint)
            if (bmp != null) {
                paint.alpha = alpha
                c.save()
                val path = android.graphics.Path().apply { addRoundRect(r, 6 * dp, 6 * dp, android.graphics.Path.Direction.CW) }
                c.clipPath(path)
                c.drawBitmap(bmp, null, r, paint)
                c.restore()
                paint.alpha = 255
            } else {
                // ボックスアートがまだない：白い札にゲーム名
                paint.color = Color.argb(alpha, 255, 255, 255)
                c.drawRoundRect(r, 8 * dp, 8 * dp, paint)
                textPaint.color = Color.argb(alpha, 58, 54, 72)
                textPaint.textSize = 15 * dp * s
                val layout = android.text.StaticLayout.Builder.obtain(e.nameWithoutExtension, 0, e.nameWithoutExtension.length, textPaint, (w * 0.84f).roundToInt().coerceAtLeast(10))
                    .setAlignment(android.text.Layout.Alignment.ALIGN_CENTER).setMaxLines(5).setEllipsize(TextUtils.TruncateAt.END).build()
                c.save()
                c.translate(r.left + w * 0.08f, r.centerY() - layout.height / 2f)
                layout.draw(c)
                c.restore()
            }
        }
    }

    // ---- 動き ---------------------------------------------------------------
    private fun moveTo(i: Int) {
        if (view.isEmpty()) return
        val t = i.coerceIn(0, view.size - 1)
        target = t
        view.getOrNull(t)?.let { lib.edit().putString(KEY_LAST, it.name).apply() }
        anim?.cancel()
        val from = pos
        anim = ValueAnimator.ofFloat(0f, 1f).apply {
            duration = (180 + 70 * min(4f, abs(t - from))).toLong()
            interpolator = DecelerateInterpolator()
            addUpdateListener { a ->
                val u = a.animatedValue as Float
                pos = from + (t - from) * (1f - (1f - u).pow(3))
                invalidate()
            }
            start()
        }
        invalidate()
    }

    private fun selectTab(i: Int) {
        if (i == tab) return
        val keep = view.getOrNull(target)?.name
        tab = (i + TAB_IDS.size) % TAB_IDS.size
        lib.edit().putInt(KEY_TAB, tab).apply()
        anim?.cancel()
        applyFilter(keep)
    }

    // ---- 指 -----------------------------------------------------------------
    private var dragging = false
    private var dragStartPos = 0f
    private val gestures = GestureDetector(context, object : GestureDetector.SimpleOnGestureListener() {
        override fun onDown(e: MotionEvent): Boolean {
            anim?.cancel()
            dragging = false
            dragStartPos = pos
            return true
        }

        override fun onScroll(e1: MotionEvent?, e2: MotionEvent, dx: Float, dy: Float): Boolean {
            if (e1 == null || view.isEmpty()) return false
            if (tabRects.any { it.contains(e1.x, e1.y) } || gearRect.contains(e1.x, e1.y)) return false
            dragging = true
            val step = width * 0.32f
            pos = (dragStartPos - (e2.x - e1.x) / step).coerceIn(-0.3f, view.size - 0.7f)
            invalidate()
            return true
        }

        override fun onFling(e1: MotionEvent?, e2: MotionEvent, vx: Float, vy: Float): Boolean {
            if (!dragging) return false
            dragging = false
            val extra = (-vx / (width * 1.6f)).coerceIn(-6f, 6f)
            moveTo((pos + extra).roundToInt())
            return true
        }

        override fun onSingleTapUp(e: MotionEvent): Boolean {
            tabRects.indexOfFirst { RectF(it).apply { inset(-6 * dp, -6 * dp) }.contains(e.x, e.y) }.takeIf { it >= 0 }?.let { selectTab(it); return true }
            if (RectF(gearRect).apply { inset(-12 * dp, -12 * dp) }.contains(e.x, e.y)) { onSettings?.invoke(); return true }
            val hit = hitBox(e.x, e.y) ?: return false
            if (hit == target && abs(pos - target) < 0.2f) view.getOrNull(hit)?.let { onLaunch?.invoke(it) } // 真ん中は 1 回のタップで起動
            else moveTo(hit)
            return true
        }

        override fun onLongPress(e: MotionEvent) {
            if (dragging) return
            val hit = hitBox(e.x, e.y) ?: return
            moveTo(hit)
            view.getOrNull(hit)?.let { onMenu?.invoke(it) }
        }
    }).apply { setIsLongpressEnabled(true) }

    /** 指の位置のボックス（近いほど優先） */
    private fun hitBox(x: Float, y: Float): Int? =
        boxRects.filter { it.value.contains(x, y) }.minByOrNull { abs(it.key - pos) }?.key

    override fun onTouchEvent(event: MotionEvent): Boolean {
        val used = gestures.onTouchEvent(event)
        if ((event.actionMasked == MotionEvent.ACTION_UP || event.actionMasked == MotionEvent.ACTION_CANCEL) && dragging) {
            dragging = false
            moveTo(pos.roundToInt())
        }
        return used || super.onTouchEvent(event)
    }

    // ---- ボタン（MainActivity が MenuKeys.translated で決定・戻るを直してから届く） ----
    override fun onKeyDown(keyCode: Int, event: KeyEvent): Boolean {
        if (view.isEmpty() && keyCode !in setOf(KeyEvent.KEYCODE_BUTTON_L1, KeyEvent.KEYCODE_BUTTON_R1, KeyEvent.KEYCODE_BUTTON_L2, KeyEvent.KEYCODE_BUTTON_R2, KeyEvent.KEYCODE_BUTTON_Y))
            return super.onKeyDown(keyCode, event)
        when (keyCode) {
            KeyEvent.KEYCODE_DPAD_LEFT -> moveTo(target - 1)
            KeyEvent.KEYCODE_DPAD_RIGHT -> moveTo(target + 1)
            KeyEvent.KEYCODE_DPAD_CENTER, KeyEvent.KEYCODE_ENTER, KeyEvent.KEYCODE_BUTTON_A ->
                if (event.repeatCount == 0) view.getOrNull(target)?.let { onLaunch?.invoke(it) }
            KeyEvent.KEYCODE_BUTTON_X -> if (event.repeatCount == 0) view.getOrNull(target)?.let { onMenu?.invoke(it) }
            KeyEvent.KEYCODE_BUTTON_Y -> { } // Y は MainActivity が設定を開く（v1.16.2）
            KeyEvent.KEYCODE_BUTTON_L1, KeyEvent.KEYCODE_BUTTON_L2 -> if (event.repeatCount == 0) selectTab(tab - 1)
            KeyEvent.KEYCODE_BUTTON_R1, KeyEvent.KEYCODE_BUTTON_R2 -> if (event.repeatCount == 0) selectTab(tab + 1)
            KeyEvent.KEYCODE_MENU, KeyEvent.KEYCODE_BUTTON_START -> if (event.repeatCount == 0) onSettings?.invoke()
            else -> return super.onKeyDown(keyCode, event)
        }
        return true
    }

    private fun mix(a: Int, b: Int, t: Float) = Color.rgb(
        (Color.red(a) + (Color.red(b) - Color.red(a)) * t).roundToInt(),
        (Color.green(a) + (Color.green(b) - Color.green(a)) * t).roundToInt(),
        (Color.blue(a) + (Color.blue(b) - Color.blue(a)) * t).roundToInt())
}
