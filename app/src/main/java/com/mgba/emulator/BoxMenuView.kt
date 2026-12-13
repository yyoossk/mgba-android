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
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.View
import java.util.concurrent.Executors
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.floor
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
 *   noteLaunched(entry)   … 起動したゲームを覚える（一覧に戻ったとき、そのゲームの位置へ戻すため）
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
 *   真ん中：ボックスアートを横に並べる。いつも正面向き。真ん中のものは大きく（1.0）、離れるほど小さく（枠の線は付けない）。
 *         見えるのは真ん中と両隣だけ（|o| < 1.5。Godot の gate と同じ）で、隣は外側へ向けてだんだん消える。
 *         隣との間は、端と端の隙間が Godot の実測と同じになるように決める。影は項目の下に落ちる柔らかい楕円。
 *         アートが無い項目は、Godot の名前の板と同じ紺地に白字
 *   下：白い札（92%）にゲーム名
 *
 * ■ 操作（3D のメニューと同じ）
 *   指：左右にすべらせて選ぶ（はなすと一番近いものに止まる）。真ん中をタップ → 起動。ほかをタップ → そこへ動く。長押し → メニュー
 *   ボタン：左右 → 選ぶ、A（決定） → 起動、X → メニュー、Y → 設定を開く、L・R（L2・R2） → 機種を前後に切り替え、B では閉じない
 *   端では止まらず循環する（一番右で右 ＝ 一番左、一番左で左 ＝ 一番右）。位置は「仮想の位置」
 *   （端を越えた分も数えた位置）で持ち、描画は項目を循環で丸めて出すので、端を越えるときも
 *   反対側の項目が続いて現れる（項目が 2 つのときは、もう片方が両側に出る）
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
        // 差し替え前の移動アニメーションが残っていると、新しい並びに差し替えたあとも
        // 古い行き先へ pos を書き続けて、止まる位置と選んでいる項目が食い違う。止めておく
        // （並べ替え直後の保存→再表示でも、行き先は今の項目なので見た目は変わらない）
        anim?.cancel()
        // 触っている最中に一覧が差し替わると、押した位置の記録が新しい並びでは
        // 食い違う。差し替えの前に、進行中の操作を終わらせる
        if (touchState != 0) {
            removeCallbacks(longPressRunnable)
            touchState = 0
        }
        // タブの正は保存値（切り替えのたびに KEY_TAB_ID へ書いている）。submit は
        // onAttachedToWindow より先に呼ばれることがあり（画面が作り直された直後の
        // onResume → refresh が、窓に付くより前に走る）、そのときはフィールドの初期値
        // 「すべて」のまま絞り込んでしまい、一覧に戻ると「すべて」に戻っていた。
        // onAttachedToWindow 側の読み直しは絞り込みをやり直さないので、ここでも読み直す
        if (::lib.isInitialized) tabId = lib.getInt(KEY_TAB_ID, tabId)
        all = list
        buildTabs()
        applyFilter(keep = view.getOrNull(target)?.name ?: lib.getString(KEY_LAST, null))
    }

    /**
     * 起動したゲームを「最後に選んでいたゲーム」として覚える。
     * KEY_LAST はもともと moveToVirtual（スクロールで選択が動いたとき）でしか書いておらず、
     * タブを切り替えてそのまま起動した場合などは、起動したゲームと違うゲームが残ったままだった。
     * 遊んでいる間に MainActivity ごと作り直されると（向きの変化など。MainActivity は
     * configChanges を宣言していない）、この View の状態は消えて、戻ったときの位置は
     * KEY_LAST だけが頼りになる。そこが起動したゲームでないと、submit の復元で名前が
     * 見つからず（今のタブの一覧に無い場合）・ずれ、先頭に戻ってしまっていた。
     * 起動のたびにここで上書きすれば、戻ったときは必ず起動したゲームの位置に戻る
     * （今の絞り込みに無いときは submit 側の従来どおり先頭になる）
     */
    fun noteLaunched(entry: RomStore.RomEntry) {
        if (::lib.isInitialized) lib.edit().putString(KEY_LAST, entry.name).apply()
    }

    /** タブの構成を今のお気に入りに合わせる（お気に入りが 1 件以上あるときだけ「お気に入り」を出す） */
    private fun buildTabs() {
        tabIds = if (Library.favorites(lib).isEmpty()) listOf(TAB_ALL, 2, 1, 0) else listOf(TAB_ALL, TAB_FAV, 2, 1, 0)
        if (tabId !in tabIds) tabId = TAB_ALL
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
        const val KEY_TAB_ID = "boxMenuTabId"  // 最後のタブ（TAB_ALL / TAB_FAV / Library.platformOf の値）
        const val TAB_ALL = -1                 // すべて
        const val TAB_FAV = 3                  // お気に入り（platformOf では使わない値）
        const val SIDE_SCALE = 0.68f           // 隣のボックスの大きさ（真ん中 ＝ 1.0）
        const val FAR_SCALE = 0.52f            // 2 つ以上離れたボックスの大きさ
        const val LONG_PRESS_MS = 500L
    }

    // ---- 状態 ---------------------------------------------------------------
    private var all: List<RomStore.RomEntry> = emptyList()
    private var view: MutableList<RomStore.RomEntry> = ArrayList()   // タブで絞った一覧
    private var tabIds: List<Int> = listOf(TAB_ALL, 2, 1, 0)   // 今出ているタブ（お気に入りがあるときだけ TAB_FAV が入る）
    private var tabId = TAB_ALL                                // 今選んでいるタブ
    private var pos = 0f                                       // 今見えている位置（小数。0 ＝ 1 つ目が真ん中。循環で端を越えた分も数える）
    private var target = 0                                     // 止まる先（view の中の位置）
    private var targetV = 0                                    // 止まる先の仮想の位置（循環で端を越えた分も数えた位置。target はこれを view の範囲に丸めたもの）
    private var anim: ValueAnimator? = null

    /** 仮想の位置を view の中の位置に丸める（循環） */
    private fun wrapIndex(v: Int): Int {
        val n = view.size
        return if (n <= 0) 0 else ((v % n) + n) % n
    }

    init {
        isFocusable = true
        isFocusableInTouchMode = true
        setBackgroundColor(bgColor)
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        if (::lib.isInitialized) {
            tabId = lib.getInt(KEY_TAB_ID, TAB_ALL)
            buildTabs()
        }
    }

    private fun applyFilter(keep: String?) {
        view = when (tabId) {
            TAB_ALL -> all.toMutableList()
            TAB_FAV -> { val fav = Library.favorites(lib); all.filterTo(ArrayList()) { it.name in fav } }
            else -> all.filterTo(ArrayList()) { Library.platformOf(store, it) == tabId }
        }
        val i = keep?.let { k -> view.indexOfFirst { it.name == k } } ?: -1
        target = if (i >= 0) i else target.coerceIn(0, max(0, view.size - 1))
        targetV = target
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
        removeCallbacks(longPressRunnable)
        touchState = 0
        loader.shutdownNow()
    }

    // ---- 描く ---------------------------------------------------------------
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
    /** 床の影用（端をぼかす） */
    private val shadowPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        maskFilter = android.graphics.BlurMaskFilter(6f, android.graphics.BlurMaskFilter.Blur.NORMAL)
    }
    /** 隣を外側へ向けて消すグラデーション用（DST_IN で重ねる） */
    private val gradPaint = Paint().apply {
        xfermode = android.graphics.PorterDuffXfermode(android.graphics.PorterDuff.Mode.DST_IN)
    }
    private val textPaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply { typeface = Typeface.DEFAULT_BOLD }
    /*
     * タブと名前の札のフォントは、3D 側（shelf.gd の _japanese_font）が端末から探して
     * 読み込むのと同じ日本語フォントを使う。ピルの高さと字の位置は、このフォントの
     * 実測（FontMetrics）から出す。前は端末既定のフォント＋固定の倍率（行の高さ
     * 1.5 倍）で出していたので、3D 側（実フォントの行の高さでピルを決める）と
     * ピルの高さ・字の位置がずれていた
     *
     * 探し方も 3D 側に合わせる。3D 側は OS のフォント一覧から「Noto Sans CJK JP」を
     * 名前で引いて読み込む。前は /system/fonts/NotoSansCJK-Regular.ttc を直接開いて
     * いたが、端末によってはそのファイルが無い（既定フォントに落ちる）・同じ名前でも
     * 中身が違うことがあり、字の幅が約 3% 狭い別のフォントになっていた。そのため
     * ピルが全部細くなり、さらに「タブを小さくするか」の境目（実測幅）が 3D 側と
     * 食い違って、同じ画面でもこちらだけ大きい表示（文字 26）になり、タブ列の
     * 大きさが 3D 側（小さい表示・文字 18）と大きくずれていた
     */
    private val uiFont: Typeface by lazy {
        (if (android.os.Build.VERSION.SDK_INT >= 29) runCatching { systemJapaneseFont() }.getOrNull() else null)
            ?: run {
                val f = java.io.File("/system/fonts/NotoSansCJK-Regular.ttc")
                val fromFile = if (f.exists()) runCatching { Typeface.createFromFile(f) }.getOrNull() else null
                fromFile ?: Typeface.DEFAULT
            }
    }

    /*
     * OS のフォント一覧（SystemFonts）から、3D 側が読み込むのと同じ日本語フォントを引く。
     * Noto Sans CJK（日本語ロケール付き）を最優先し、無ければ日本語ロケールのフォント。
     * .ttc の場合は収録番号（ttcIndex）も合わせて、その書体そのものを作る
     */
    @androidx.annotation.RequiresApi(29)
    private fun systemJapaneseFont(): Typeface? {
        val fonts = runCatching { android.graphics.fonts.SystemFonts.getAvailableFonts() }.getOrNull() ?: return null
        fun isJa(f: android.graphics.fonts.Font): Boolean {
            val locs = f.localeList
            for (i in 0 until locs.size()) if (locs.get(i).language == "ja") return true
            return false
        }
        val cjk = fonts.filter { it.file?.name?.contains("NotoSansCJK") == true }
        val pick = cjk.firstOrNull { isJa(it) } ?: cjk.firstOrNull()
            ?: fonts.firstOrNull { isJa(it) && it.file?.name?.contains("Noto") == true }
            ?: fonts.firstOrNull { isJa(it) }
        val font = pick ?: return null
        val file = font.file ?: return null
        return runCatching {
            Typeface.Builder(file).setTtcIndex(font.ttcIndex).build()
        }.getOrNull() ?: runCatching { Typeface.createFromFile(file) }.getOrNull()
    }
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
    /*
     * 左右の安全な余白は、3D 側（shelf.gd の _safe_insets）と同じ取り方にする。
     * 3D 側は DisplayServer の安全領域（画面の切り欠き＋上下の帯の両方を避けた範囲）を使っている。
     * 前は「帯」の分（systemWindowInset）だけを見ていたので、切り欠きのある端末では帯が隠れている間は
     * 余白が 0 になり、タブと歯車が 3D 側より切り欠きの分だけ外側に寄って見えた。
     * こちらも「帯と切り欠きの大きいほう」を左右それぞれで取り、3D 側と同じく棚の幅の 20% で止める。
     */
    private fun safeInsetXPx(right: Boolean): Int {
        val wi = rootWindowInsets ?: return 0
        val compat = androidx.core.view.WindowInsetsCompat.toWindowInsetsCompat(wi, this)
        val bars = compat.getInsets(androidx.core.view.WindowInsetsCompat.Type.systemBars())
        val cut = compat.getInsets(androidx.core.view.WindowInsetsCompat.Type.displayCutout())
        return if (right) max(bars.right, cut.right) else max(bars.left, cut.left)
    }
    private fun insetL() = min(safeInsetXPx(false) / u, vpW * 0.2f)
    private fun insetR() = min(safeInsetXPx(true) / u, vpW * 0.2f)

    private fun tabLabelRes(id: Int): Int = when (id) {
        TAB_FAV -> R.string.boxmenu_tab_fav
        2 -> R.string.boxmenu_tab_gb
        1 -> R.string.boxmenu_tab_gbc
        0 -> R.string.boxmenu_tab_gba
        else -> R.string.boxmenu_tab_all
    }

    /*
     * 狭い画面でタブを小さくするかの判定は、3D 側（shelf.gd の _on_viewport_resized）と
     * 全く同じ式・同じ固定値で決める。必要幅はフォントの実測ではなく、3D 側の実測
     * （お気に入りなし 958 / あり 1142）に余裕を足した固定値（960 / 1144）。
     * 前は両側ともフォントの実測幅で決めていたが、境界の余裕が数単位しかない画面
     * （1920×1080 では必要 1072 に対して境界 1067）では、端末のフォント・字の
     * 詰め方・実測の丸めのわずかな違いで片側だけが小さい表示に切り替わり、
     * タブの大きさが全く違って見えた（v1.16.31 でも実機で再発した）。
     * 固定値なら、同じ画面の幅・同じお気に入りの有無・同じ帯の幅では、
     * 両側が必ず同じ判断になる
     */
    private fun compact(): Boolean {
        val required = if (TAB_FAV in tabIds) 1144f else 960f
        return 18f + insetL() + required + 96f > vpW - insetR()
    }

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
        // ラベルも Godot 側と同じ正式名称にする（cart_tab_* は略称なので、ボックス表示専用の boxmenu_tab_* を使う）
        // お気に入りタブは、お気に入りがあるときだけ「すべて」の次に出る（menu_tabs.gd と同じ並び）
        val names = tabIds.map { tabLabelRes(it) }
        val small = compact()
        textPaint.typeface = uiFont
        textPaint.textSize = (if (small) 18f else 26f) * u
        val padX = (if (small) 12f else 22f) * u
        val radius = (if (small) 22f else 28f) * u
        // ピルの高さと字の位置は、フォントの実測（FontMetrics）から出す。Godot 側は
        // Button が実フォントの行の高さで決まるので、こちらも同じ行の高さにすれば、
        // 端末のフォントが何であってもピルの高さと字の位置が 3D 側とそろう
        val fm = textPaint.fontMetrics
        // 行の高さは ascent + descent のみ（leading は Godot 側の行の高さに入らない）。
        // Godot 側は ascent と descent を別々に外側へ切り上げる（Noto CJK では
        // 31 + 8 = 39）ので、こちらも別々に切り上げる。合計してから切り上げると
        // 1 単位小さく（38）なり、字の上下位置が 3D 側と半単位ずれる
        val lineH = (ceil(-fm.ascent / u - 0.001f) + ceil(fm.descent / u - 0.001f)) * u
        // ピルの高さは Godot 側の実際の並び方に合わせる。Godot のタブ列（HBoxContainer）は
        // 最初に通常の大きさ（文字 26）で並んだときの高さのまま広がり、小さい表示
        // （文字 18）に切り替わっても列の高さは縮まない（ボタンだけが列いっぱいに伸び、
        // 字はその中で上下中央に来る）。実機のカートリッジ画面の実測でも、小さい表示で
        // ピルの高さは 61 単位（＝文字 26 の行の高さ＋上下 11×2）だった。
        // 前は今の文字の行の高さで決めていたため、小さい表示でピルが 45 単位しかなく、
        // 3D 側より 16 単位（実機で約 29px）低く見えた
        val sizeNow = if (small) 18f else 26f
        // 行の高さ（文字 26）は、Godot 側のフォント読み込み（FreeType）が ascent と descent を
        // 別々に外側へ切り上げるのに合わせ、別々に切り上げてから足す（合計を切り上げると
        // 1 単位小さくなり、実機で約 2px 低くなる）
        val k26 = 26f / sizeNow
        val lineH26 = (ceil(-fm.ascent / u * k26 - 0.001f) + ceil(fm.descent / u * k26 - 0.001f)) * u
        val h = lineH26 + 22f * u
        var x = (18f + insetL()) * u
        val y = 14f * u
        tabRects.clear()
        for ((i, res) in names.withIndex()) {
            val label = context.getString(res)
            val w = textPaint.measureText(label) + padX * 2
            val r = RectF(x, y, x + w, y + h)
            tabRects += r
            val on = tabIds[i] == tabId
            paint.color = if (on) tabOn else tabOff
            c.drawRoundRect(r, min(radius, h / 2), min(radius, h / 2), paint)
            textPaint.color = if (on) tabTextOn else tabTextOff
            // 字はピルの上下中央（Godot 側の Button が伸びたときと同じ置き方）
            c.drawText(label, r.centerX() - textPaint.measureText(label) / 2, y + (h - lineH) / 2f - fm.ascent, textPaint)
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
            // 歯車は不透明で描く。前は円と同じ paint（alpha 31 の半透明）で描いていたので、
            // 歯車まで約 12% の濃さになり、ほとんど見えなかった
            paint.color = Color.WHITE
            paint.alpha = 255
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
        textPaint.typeface = uiFont
        textPaint.textSize = 36f * u
        textPaint.color = captionText
        // 3D 側はお気に入りのゲーム名に「★ 」が付いて届く（CartMenuActivity.intent）ので、こちらも付ける
        val shown = (if (e.name in Library.favorites(lib)) "★ " else "") + store.displayTitleNoExt(e.name)
        // 新しく入ったゲームの印（このセッションだけ）：札の左端に brand 色のピルを描く。
        // 名前はピルに重ならないよう、左右対称に同じ分だけ表示幅を狭めて真ん中に置く
        var nameAvail = captionRect.width() - 56f * u
        if (Library.isNew(e.name)) {
            val label = context.getString(R.string.badge_new)
            textPaint.textSize = 22f * u
            val pillW = textPaint.measureText(label) + 24f * u
            val pillH = 34f * u
            val pill = RectF(captionRect.left + 14f * u, captionRect.centerY() - pillH / 2,
                captionRect.left + 14f * u + pillW, captionRect.centerY() + pillH / 2)
            paint.color = Color.rgb(106, 75, 196) // @color/brand（一覧の印の badge_bg と同じ色）
            c.drawRoundRect(pill, 8f * u, 8f * u, paint)
            textPaint.color = Color.WHITE
            val pfm = textPaint.fontMetrics
            val pillLineH = (ceil(-pfm.ascent / u - 0.001f) + ceil(pfm.descent / u - 0.001f)) * u
            c.drawText(label, pill.centerX() - textPaint.measureText(label) / 2,
                pill.top + (pillH - pillLineH) / 2f - pfm.ascent, textPaint)
            textPaint.textSize = 36f * u
            textPaint.color = captionText
            nameAvail -= 2f * (pillW + 14f * u)
        }
        val name = TextUtils.ellipsize(shown, textPaint, nameAvail.coerceAtLeast(0f), TextUtils.TruncateAt.END).toString()
        // 字の位置はフォントの実測（FontMetrics）で、行の箱を札の上下中央に置く
        // （Godot 側の Label が縦中央で同じことをしている）
        // 行の高さはタブと同じく ascent と descent を別々に切り上げたもの
        // （Godot 側の Label が使う行の高さ。Noto CJK の文字 36 では 42 + 11 = 53）。
        // 前は leading 込みの生の合計（約 52.1）で、字が半単位ほど下にずれていた
        val fm = textPaint.fontMetrics
        val lineH = (ceil(-fm.ascent / u - 0.001f) + ceil(fm.descent / u - 0.001f)) * u
        val baseline = captionRect.top + (captionRect.height() - lineH) / 2f - fm.ascent
        c.drawText(name, captionRect.centerX() - textPaint.measureText(name) / 2, baseline, textPaint)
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

    /*
     * 隣との間（中心どうしの距離）: Godot (shelf.gd) は中心どうしの距離が固定で、
     * 項目の幅によって「端と端の隙間」が変わる。実レンダー (960×600) の実測では
     *   中心どうしの距離 ≒ 370 単位、真ん中の高さ ≒ 266 単位、隣の高さ ≒ 175 単位
     * だったので、隙間 = 370 − (266×真ん中の比率 + 175×隣の比率) / 2 （単位）。
     * ここでは項目の実際の幅から中心どうしの距離を組み立て、隙間だけ Godot と同じにする
     * （真ん中の大きさと隣の倍率 0.68 は変えない）。
     */
    private fun gapPair(rc: Float, rn: Float): Float =
        (370f - (266f * rc + 175f * rn) / 2f).coerceAtLeast(0f) * u

    /** ドラッグの歩幅に使う、直近に描いた隣どうしの中心の間（px） */
    private var lastStepPx = 0f

    private fun drawBoxes(c: Canvas, top: Float, bottom: Float) {
        boxRects.clear()
        // 一覧が空のときは何も描かない（3D のメニューと同じ。以前は empty_list の文字を出していた）
        if (view.isEmpty()) return
        val areaH = max(40 * dp, bottom - top)
        val boxH = areaH / 1.12f                  // 真ん中のボックスの高さ（3D のメニューのカートリッジと同じ：上下のメニューのあいだの 1/1.12）
        val boxW = min(boxH * 0.92f, width * 0.62f)
        val cy = (top + bottom) / 2
        val n = view.size
        // 各項目の大きさ（ボックスの縦横は絵の比率に合わせる。GB は縦長、GBA は横長が多い。絵がなければ 0.9）
        val ws = FloatArray(n); val hs = FloatArray(n); val rs = FloatArray(n)
        for (i in 0 until n) {
            val bmp = boxOf(view[i])
            val ratio = bmp?.let { it.width.toFloat() / it.height } ?: 0.9f
            rs[i] = ratio
            var h = boxH
            var w = h * ratio
            if (w > boxW * 1.4f) { w = boxW * 1.4f; h = w / ratio }
            ws[i] = w; hs[i] = h
        }
        // 隣どうしの中心の間（仮想の位置 v と v+1 の間。今の pos での大きさで。隙間は Godot と同じ）
        // 項目の番号は循環で丸めるので、端を越えた先の歩幅もそのまま続く
        fun stepV(v: Int): Float {
            val a = wrapIndex(v); val b = wrapIndex(v + 1)
            val sk = scaleAt(v - pos); val sn = scaleAt(v + 1 - pos)
            return (ws[a] * sk + ws[b] * sn) / 2f + gapPair(rs[a], rs[b])
        }
        // 真ん中（pos の切り捨て）から外へ、中心の位置を積み上げる。描く候補は
        // 仮想の位置 baseV-1..baseV+2（|o| < 1.5 に入るのは最大 3 つ）。
        // 基点は「pos の真下にある項目が 0（真ん中）」になる位置で、右端でも
        // -frac * stepV(baseV) の式のまま（frac = 0 なら 0）になる。
        // 前は最後の項目が基点のときだけ別式で、右端に止まった瞬間に最後の項目が
        // 1 歩ぶん右へ跳んでいた。循環では最後の項目の先も同じ式で続く
        val baseV = floor(pos).toInt()
        val frac = pos - baseV
        val slots: List<Int> = if (n == 1) listOf(baseV) else (baseV - 1..baseV + 2).toList()
        val centersV = HashMap<Int, Float>()
        centersV[baseV] = if (n == 1) 0f else -frac * stepV(baseV)
        if (n > 1) {
            var acc = centersV.getValue(baseV)
            for (v in baseV + 1..baseV + 2) { acc += stepV(v - 1); centersV[v] = acc }
            centersV[baseV - 1] = centersV.getValue(baseV) - stepV(baseV - 1)
        }
        lastStepPx = if (n > 1) stepV(baseV) else 0f
        // 見えるのは |o| < 1.5 だけ（Godot の gate と同じ）。遠いものから描く（真ん中が一番上に重なる）
        val visible = slots.filter { abs(it - pos) < 1.5f }.sortedByDescending { abs(it - pos) }
        for (v in visible) {
            val i = wrapIndex(v)
            val o = v - pos
            val ao = abs(o)
            val e = view[i]
            val s = scaleAt(o)
            val w = ws[i] * s; val h = hs[i] * s
            val cx = width / 2f + centersV.getValue(v)
            // Godot では隣は少し下がる（棚の縦オフセット -1.2 ローカル ≒ 7 単位）
            val icy = cy + 6.8f * u * min(ao, 1f)
            val r = RectF(cx - w / 2, icy - h / 2, cx + w / 2, icy + h / 2)
            if (r.right < -w || r.left > width + w) continue
            boxRects[v] = r   // キーは仮想の位置（循環で同じ項目が両側に出ることがあるため）
            // |o| が 1 を超えた分は全体が薄くなる（Godot の gate: 1.0→1.5 で 1→0）
            val gate = if (ao <= 1f) 1f else ((1.5f - ao) / 0.5f).coerceIn(0f, 1f)
            val alpha = (255 * gate).roundToInt()
            // 影: Godot と同じく床に落ちる影（項目の下の、柔らかい楕円。前は右下にずれた角丸の影だった）
            shadowPaint.color = Color.argb((70 * gate).roundToInt(), 25, 25, 45)
            val shHw = w * 0.44f; val shHh = (7f * u + 2 * dp) * s
            c.drawOval(RectF(cx - shHw, r.bottom + 3 * u - shHh, cx + shHw, r.bottom + 3 * u + shHh), shadowPaint)
            // 隣は外側へ向けてだんだん消える（Godot のシェーダのグラデーション: fade = (|o|-0.15)/0.85）
            val fadeAmt = ((ao - 0.15f) / 0.85f).coerceIn(0f, 1f)
            val layered = fadeAmt > 0.01f
            if (layered) c.saveLayer(r, null)
            val bmp = boxOf(e)
            if (bmp != null) {
                paint.alpha = alpha
                c.save()
                val path = android.graphics.Path().apply { addRoundRect(r, 6 * dp, 6 * dp, android.graphics.Path.Direction.CW) }
                c.clipPath(path)
                c.drawBitmap(bmp, null, r, paint)
                c.restore()
                paint.alpha = 255
            } else {
                // ボックスアートがまだない: Godot の名前の板と同じ、紺地に白字でゲーム名。
                // 名前が長いときは省略（…化）せず、文字を小さくして箱の内側に収める
                paint.color = Color.argb(alpha, 18, 26, 77)
                c.drawRoundRect(r, 8 * dp, 8 * dp, paint)
                textPaint.color = Color.argb(alpha, 255, 255, 255)
                val textW = (w * 0.84f).roundToInt().coerceAtLeast(10)
                val availH = h * 0.86f
                var fitSize = 15 * dp * s
                val plateName = store.displayTitleNoExt(e.name)
                fun nameLayout(): android.text.StaticLayout {
                    textPaint.textSize = fitSize
                    return android.text.StaticLayout.Builder.obtain(plateName, 0, plateName.length, textPaint, textW)
                        .setAlignment(android.text.Layout.Alignment.ALIGN_CENTER).build()
                }
                var layout = nameLayout()
                var guard = 0
                while (guard < 16 && (layout.height > availH ||
                        (0 until layout.lineCount).any { layout.getLineWidth(it) > textW + 1 })) {
                    fitSize *= 0.88f
                    layout = nameLayout()
                    guard++
                }
                c.save()
                c.translate(r.left + w * 0.08f, r.centerY() - layout.height / 2f)
                layout.draw(c)
                c.restore()
            }
            if (layered) {
                // 内側の端はそのまま、外側の端へ向けて fadeAmt ぶん消す
                val inner = if (o >= 0) r.left else r.right
                val outer = if (o >= 0) r.right else r.left
                val grad = android.graphics.LinearGradient(inner, 0f, outer, 0f,
                    intArrayOf(Color.WHITE, Color.argb((255 * (1f - fadeAmt * 0.5f)).roundToInt(), 255, 255, 255), Color.argb((255 * (1f - fadeAmt)).roundToInt(), 255, 255, 255)),
                    floatArrayOf(0f, 0.5f, 1f), Shader.TileMode.CLAMP)
                gradPaint.shader = grad
                c.drawRect(r, gradPaint)
                c.restore()
            }
        }
    }

    // ---- 動き ---------------------------------------------------------------
    /**
     * 仮想の位置 v へ動く。端で止めずに循環する（一番右で右＝一番左、
     * 一番左で左＝一番右）。行き先は仮想の位置のままアニメーションするので、
     * 端を越えるときも表示がそのまま続いて動く
     */
    private fun moveToVirtual(vIn: Int) {
        if (view.isEmpty()) return
        val n = view.size
        if (n <= 1) { targetV = 0; target = 0; pos = 0f; invalidate(); return }
        var v = vIn
        // 止まっているときは、仮想の位置を 0..n-1 の範囲に畳んでから動く
        // （循環で遠くまで行っても、数の大きさが増え続けないように。
        // 畳んでも見た目は変わらない：描画は循環で丸めて出すため）
        if (anim?.isRunning != true) {
            val k = Math.floorDiv(targetV, n)
            if (k != 0) {
                pos -= k * n
                targetV -= k * n
                v -= k * n
            }
        }
        targetV = v
        target = wrapIndex(v)
        view.getOrNull(target)?.let { lib.edit().putString(KEY_LAST, it.name).apply() }
        anim?.cancel()
        val from = pos
        val dest = v.toFloat()
        anim = ValueAnimator.ofFloat(0f, 1f).apply {
            // Godot と同じ: 時間は 0.20 + 0.06×距離 秒 (0.22〜0.42 に収める)、5 次のイーズアウト
            duration = ((200 + 60 * abs(dest - from)).roundToInt()).coerceIn(220, 420).toLong()
            interpolator = android.view.animation.LinearInterpolator()
            addUpdateListener { a ->
                val u = a.animatedValue as Float
                pos = from + (dest - from) * (1f - (1f - u).pow(5))
                invalidate()
            }
            start()
        }
        invalidate()
    }

    /** タブ番号（今出ているタブの中の位置）で切り替える */
    private fun selectTabAt(index: Int) {
        if (tabIds.isEmpty()) return
        val id = tabIds[(index % tabIds.size + tabIds.size) % tabIds.size]
        if (id == tabId) return
        val keep = view.getOrNull(target)?.name
        tabId = id
        lib.edit().putInt(KEY_TAB_ID, tabId).apply()
        anim?.cancel()
        applyFilter(keep)
    }

    /** タブを前後に回す（コントローラーの L・R） */
    private fun cycleTab(d: Int) {
        selectTabAt(tabIds.indexOf(tabId).coerceAtLeast(0) + d)
    }

    // ---- 指 -----------------------------------------------------------------
    /*
     * タッチは GestureDetector に任せず、ここで状態を持つ。前は GestureDetector の
     * 長押しが、指の微振れ（システムのタッチスロップ超過）でキャンセルされ、
     * 実機では長押しが成立しなかった。3D 側（shelf.gd）と同じ考え方にする：
     * 押した場所から保持半径（44 単位）を超えて動いたら「送り」、半径の中で
     * 500ms 止まったら「長押し」（押したボックスを真ん中へ動かしてメニューを開く）。
     * 並べ替えは設定の「並び変え」（ReorderActivity）に一本化したので、
     * 長押しで順序を変えることはしない。
     */
    private var dragStartPos = 0f

    private var touchState = 0          // 0=無し 1=未定（タップか長押しか送りか） 2=送り
    private var downX = 0f
    private var downY = 0f
    private var downTime = 0L
    /** 押したボックスの仮想の位置（Int.MIN_VALUE = 当たり無し。仮想の位置は負にもなるので -1 を目印にできない） */
    private var downHit = Int.MIN_VALUE
    private var downOnUi = false
    private val holdPx: Float get() = 44f * u   // 保持半径（Godot 側の HOLD_RADIUS と同じ 44 単位）
    private val longPressRunnable = Runnable { fireLongPress() }

    /** 長押しが成立した：押したボックスを真ん中へ動かして、そのゲームのメニューを開く（順序は変えない） */
    private fun fireLongPress() {
        if (touchState != 1) return
        if (downHit == Int.MIN_VALUE || view.isEmpty()) return
        touchState = 0   // この指の残り（動かす・離す）では何もしない
        moveToVirtual(downHit)
        view.getOrNull(wrapIndex(downHit))?.let { onMenu?.invoke(it) }
    }

    /** 送りの歩幅（隣どうしの中心の間。描画で測った値。無いときは画面幅の 0.406 倍） */
    private fun stepPx(): Float = lastStepPx.takeIf { it > 1f } ?: (width * 0.406f)

    private fun scrollTo(x: Float) {
        if (view.isEmpty()) return
        if (view.size <= 1) { pos = 0f; invalidate(); return }
        // 端で止めずにそのまま送る（循環で反対側の項目が続いて現れる）
        pos = dragStartPos - (x - downX) / stepPx()
        invalidate()
    }

    private fun handleTap(x: Float, y: Float) {
        tabRects.indexOfFirst { RectF(it).apply { inset(-6 * dp, -6 * dp) }.contains(x, y) }.takeIf { it >= 0 }?.let { selectTabAt(it); return }
        if (RectF(gearRect).apply { inset(-12 * dp, -12 * dp) }.contains(x, y)) { onSettings?.invoke(); return }
        val hit = hitBox(x, y) ?: return   // 仮想の位置
        if (wrapIndex(hit) == target && abs(pos - hit) < 0.2f) view.getOrNull(target)?.let { onLaunch?.invoke(it) } // 真ん中は 1 回のタップで起動
        else moveToVirtual(hit)
    }

    /** 指の位置のボックスの仮想の位置（近いほど優先） */
    private fun hitBox(x: Float, y: Float): Int? =
        boxRects.filter { it.value.contains(x, y) }.minByOrNull { abs(it.key - pos) }?.key

    override fun onTouchEvent(event: MotionEvent): Boolean {
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                anim?.cancel()
                dragStartPos = pos
                downX = event.x; downY = event.y
                downTime = android.os.SystemClock.uptimeMillis()
                downHit = hitBox(event.x, event.y) ?: Int.MIN_VALUE
                downOnUi = tabRects.any { it.contains(event.x, event.y) } || gearRect.contains(event.x, event.y)
                touchState = 1
                removeCallbacks(longPressRunnable)
                postDelayed(longPressRunnable, LONG_PRESS_MS)
                return true
            }
            MotionEvent.ACTION_MOVE -> {
                when (touchState) {
                    1 -> if (!downOnUi && abs(event.x - downX) > holdPx) {
                        removeCallbacks(longPressRunnable)
                        touchState = 2
                        scrollTo(event.x)
                    }
                    2 -> scrollTo(event.x)
                }
                return true
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                removeCallbacks(longPressRunnable)
                val st = touchState
                touchState = 0
                when (st) {
                    2 -> moveToVirtual(pos.roundToInt()) // 惰性はない：一番近いものに吸着（端を越えていたら循環した先）
                    1 -> if (android.os.SystemClock.uptimeMillis() - downTime <= 600) handleTap(event.x, event.y)
                }
                return true
            }
        }
        return super.onTouchEvent(event)
    }

    // ---- ボタン（MainActivity が MenuKeys.translated で決定・戻るを直してから届く） ----
    override fun onKeyDown(keyCode: Int, event: KeyEvent): Boolean {
        if (view.isEmpty() && keyCode !in setOf(KeyEvent.KEYCODE_BUTTON_L1, KeyEvent.KEYCODE_BUTTON_R1, KeyEvent.KEYCODE_BUTTON_L2, KeyEvent.KEYCODE_BUTTON_R2, KeyEvent.KEYCODE_BUTTON_Y))
            return super.onKeyDown(keyCode, event)
        when (keyCode) {
            KeyEvent.KEYCODE_DPAD_LEFT -> moveToVirtual(targetV - 1)
            KeyEvent.KEYCODE_DPAD_RIGHT -> moveToVirtual(targetV + 1)
            KeyEvent.KEYCODE_DPAD_CENTER, KeyEvent.KEYCODE_ENTER, KeyEvent.KEYCODE_BUTTON_A ->
                if (event.repeatCount == 0) view.getOrNull(target)?.let { onLaunch?.invoke(it) }
            KeyEvent.KEYCODE_BUTTON_X -> if (event.repeatCount == 0) view.getOrNull(target)?.let { onMenu?.invoke(it) }
            KeyEvent.KEYCODE_BUTTON_Y -> { } // Y は MainActivity が設定を開く（v1.16.2）
            KeyEvent.KEYCODE_BUTTON_L1, KeyEvent.KEYCODE_BUTTON_L2 -> if (event.repeatCount == 0) cycleTab(-1)
            KeyEvent.KEYCODE_BUTTON_R1, KeyEvent.KEYCODE_BUTTON_R2 -> if (event.repeatCount == 0) cycleTab(1)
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
