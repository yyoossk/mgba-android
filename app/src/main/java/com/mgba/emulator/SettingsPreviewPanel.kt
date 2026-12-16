package com.mgba.emulator

import android.app.Presentation
import android.content.Context
import android.content.SharedPreferences
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Rect
import android.graphics.RectF
import android.hardware.display.DisplayManager
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.Display
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import androidx.appcompat.app.AppCompatActivity
import java.io.File
import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.sqrt

/**
 * 設定のプレビューに出す値の控え（画面側が実際の設定から作る）。
 * ここに無い設定はプレビューに映らない（映らないものは SettingsPreviewRenderer の
 * 頭書きと、設定側の組み立て（SettingsPreviewSpecBuilder）に分けて書いてある）。
 */
class SettingsPreviewSpec(
    /** プレビュー元のゲームの表示名（ゲームが無いときは空） */
    val title: String,
    /** プレビュー元の画像（そのゲームの画面写真。無ければ null＝見本の模様で出す） */
    val imagePath: String?,
    val imageMtime: Long,
    /** プレビュー元のゲームが GBA か（枠の選択と液晶の色の向きに使う） */
    val gba: Boolean,
    /** フィルター：0 = ドット（最近傍）、1 = くっきり、2 = なめらか */
    val filter: Int,
    val integerScale: Boolean,
    /** 画面効果（表示に使う番号。7〜9 は計算を持たないので 0 にしてある） */
    val fx: Int,
    /** 画面効果に 7〜9（xBR・FSR）が選ばれているか（プレビューに出ない旨を出すため） */
    val fxNotShown: Boolean,
    /** 選ばれている画面効果の値（見出しの表示用。"auto" や "3" など） */
    val fxSelected: String,
    /** ガンマ（%） */
    val gammaPercent: Int,
    /** 液晶の色の向き（シェーダーの uColor：0 = 補正なし、1 = GBA の液晶、2 = GBC の液晶） */
    val colorKind: Float,
    /** 液晶の色の式（シェーダーの uFormula：0 = 自動、1〜5） */
    val colorFormula: Int,
    /** 色の仕上げ（シェーダーの uTone：0〜3） */
    val colorTone: Int,
    /** 本体の枠（Shell の id。"" = なし） */
    val shellId: String,
    /** ゲームごとの自分で選んだ枠（CustomBorder の名前。"" = なし。共通設定では常に ""） */
    val customBorderName: String,
) {
    /** 値が 1 つでも変われば作り直すための印 */
    fun signature(): String = listOf(
        title, imagePath ?: "", imageMtime.toString(), gba.toString(),
        filter.toString(), integerScale.toString(), fx.toString(), fxNotShown.toString(),
        fxSelected, gammaPercent.toString(), colorKind.toString(),
        colorFormula.toString(), colorTone.toString(), shellId, customBorderName,
    ).joinToString("|")
}

/**
 * 設定画面から見た、今の設定でのプレビューの控えを作る。
 * 共通設定のときは共通の値そのもの（ゲームごとの上書きが無いゲームの見え方）、
 * ゲームごとの設定のときは GameConfig の解決（ゲームごと→共通→既定）を使う。
 * 液晶の色の向き（uColor）は、本体側の colorKindNow（gbextra.c）が動いている
 * 機種で決めるのに対し、ここでは ROM の印（GBA か・カラー対応か）と機種の
 * 設定（gbModel / gbDefaultModel）から同じ決め方をなぞる（近似：色づけの
 * 状態までは見ない）。
 */
object SettingsPreviewSpecBuilder {
    /** 設定の型が混ざっていても文字列で読む（GameConfig.gameValue と同じ直し方） */
    private fun anyStr(prefs: SharedPreferences, key: String): String? =
        when (val v = runCatching { prefs.all[key] }.getOrNull()) {
            is String -> v
            is Boolean -> if (v) "1" else "0"
            is Number -> v.toString()
            else -> null
        }

    private fun anyBool(prefs: SharedPreferences, key: String, def: Boolean): Boolean =
        when (anyStr(prefs, key)) {
            "1" -> true
            "0" -> false
            else -> def
        }

    fun build(context: Context, perGame: Boolean, romArg: String?): SettingsPreviewSpec {
        val store = RomStore(context)
        val global = GameConfig.globalPrefs(context)
        val roms = store.listRoms()
        val rom = if (perGame) romArg
            else roms.maxByOrNull { store.lastPlayed(it.name) }?.name ?: roms.firstOrNull()?.name
        val entry = rom?.let { n -> roms.firstOrNull { it.name == n } }
        val header = entry?.let { store.headerBytes(it) }
        val gba = header?.let { (it[0xB2].toInt() and 0xFF) == 0x96 }
            ?: (entry?.extension == "gba" || entry?.extension == "agb")
        val cgb = header?.let { it.size > 0x143 && (it[0x143].toInt() and 0x80) != 0 }
            ?: (entry?.extension == "gbc" || entry?.extension == "cgb")
        // プレビュー元の画像：そのゲームのステートの画像とゲームの画像のうち、いちばん新しいもの
        val image = rom?.let { n ->
            val cands = (1..EmulatorActivity.SLOTS).map { store.stateThumb(n, it) } + store.thumbFile(n)
            cands.filter { it.exists() }.maxByOrNull { it.lastModified() }
        }
        val cfg = rom?.let { GameConfig(context, store, it) }
        fun str(key: String, def: String): String =
            if (perGame && cfg != null) cfg.str(key, def) else anyStr(global, key) ?: def
        fun bool(key: String, def: Boolean): Boolean =
            if (perGame && cfg != null) cfg.bool(key, def) else anyBool(global, key, def)

        val filter = (str("filter", "1").toIntOrNull() ?: 1).coerceIn(0, 2)
        val gamma = (str("gamma", "100").toIntOrNull() ?: 100).coerceIn(50, 200)
        // 画面効果：「自動」の解決は GameConfig.screenEffect と同じ決め方
        val fxSelected = str("screenEffect", "0")
        val fxResolved = if (perGame && cfg != null) cfg.screenEffect() else when {
            fxSelected != "auto" -> fxSelected.toIntOrNull() ?: 0
            !anyBool(global, "autoQuality", true) -> 0
            else -> when (AutoQuality.tier(context, global)) { 2 -> 8; 1 -> 7; else -> 0 }
        }
        // 液晶の色の向き（colorKindNow のなぞり。上の頭書き参照）
        val target = (anyStr(global, "colorTarget") ?: "0").toIntOrNull() ?: 0
        val colorKind: Float = when {
            !bool("colorCorrection", true) -> 0f
            gba -> if (target == 2) 2f else 1f
            target == 1 -> 1f
            target == 2 -> 2f
            else -> {
                val model = (if (perGame && cfg != null) cfg.str("gbModel", "") else "")
                    .ifEmpty { anyStr(global, "gbDefaultModel") ?: "CGB" }
                when {
                    model.startsWith("AGB") -> 1f
                    model.startsWith("CGB") -> 2f
                    cgb -> 2f
                    else -> 0f
                }
            }
        }
        return SettingsPreviewSpec(
            title = rom?.let { store.displayTitleNoExt(it) } ?: "",
            imagePath = image?.absolutePath,
            imageMtime = image?.lastModified() ?: 0L,
            gba = gba,
            filter = filter,
            integerScale = anyBool(global, "integerScale", false),
            fx = if (fxResolved in 7..9) 0 else fxResolved,
            fxNotShown = fxResolved in 7..9,
            fxSelected = fxSelected,
            gammaPercent = gamma,
            colorKind = colorKind,
            colorFormula = (anyStr(global, "colorFormula") ?: "5").toIntOrNull() ?: 5,
            colorTone = (anyStr(global, "colorTone") ?: "0").toIntOrNull() ?: 0,
            shellId = anyStr(global, if (gba) "shellGba" else "shellGb") ?: "",
            customBorderName = if (perGame && cfg != null) cfg.game.getString("customBorder", "") ?: "" else "",
        )
    }
}

/**
 * 表示設定の画面を開いている間だけ、2 つ目の画面に設定のプレビューを出す。
 * 仕組みはライブラリのパネル（LibrarySecondPanel）と同じ：プレゼンテーション用の
 * 画面があるかどうかだけで決め、自分の画面は避け、設定で指定した画面があれば
 * それを優先し、画面が無くなったら自動で閉じる。出すかどうかは共通設定
 * secondScreenPanel に従う。画面側（SettingsActivity）は、前面に出ている間だけ
 * start し、離れたら stop する。出す画面かどうかは spec の返り値（null = 出さない）
 * で決まり、値が変わったら印（signature）を見て作り直す。
 */
class SettingsPreviewPanel(
    private val activity: AppCompatActivity,
    /** 設定で選んだ画面の ID。-1 は自動（共通設定 panelDisplay） */
    private val chosenDisplayId: () -> Int,
    /** 共通設定 secondScreenPanel がオンか */
    private val enabled: () -> Boolean,
    /** 今のプレビューの控え。表示設定の画面でなければ null */
    private val spec: () -> SettingsPreviewSpec?,
) : DisplayManager.DisplayListener {
    private val dm = activity.getSystemService(DisplayManager::class.java)
    private var presentation: SettingsPreviewPresentation? = null
    private var shownDisplayId = -1
    private var shownSig: String? = null

    fun start() {
        dm?.registerDisplayListener(this, Handler(Looper.getMainLooper()))
        update()
    }

    fun stop() {
        dm?.unregisterDisplayListener(this)
        dismiss()
    }

    /** 設定が変わったときに呼び直す */
    fun refresh() = update()

    private fun ownDisplayId(): Int =
        (if (Build.VERSION.SDK_INT >= 30) activity.display else activity.windowManager.defaultDisplay)?.displayId
            ?: Display.DEFAULT_DISPLAY

    private fun pickDisplay(): Display? {
        val all = dm?.getDisplays(DisplayManager.DISPLAY_CATEGORY_PRESENTATION) ?: return null
        val mine = ownDisplayId()
        val candidates = all.filter { it.displayId != mine }
        val chosen = chosenDisplayId()
        if (chosen >= 0) candidates.firstOrNull { it.displayId == chosen }?.let { return it }
        return candidates.firstOrNull()
    }

    private fun update() {
        val s = if (enabled()) runCatching { spec() }.getOrNull() else null
        val d = if (s != null) pickDisplay() else null
        if (d == null || s == null) {
            dismiss()
            return
        }
        if (shownDisplayId == d.displayId && shownSig == s.signature() && presentation != null) return
        dismiss()
        shownDisplayId = d.displayId
        shownSig = s.signature()
        val created = runCatching { SettingsPreviewPresentation(activity, d, s) }.getOrElse {
            shownDisplayId = -1
            shownSig = null
            return
        }
        presentation = created
        runCatching { created.show() }.onFailure {
            runCatching { created.dismiss() }
            if (presentation === created) presentation = null
            shownDisplayId = -1
            shownSig = null
        }
    }

    private fun dismiss() {
        presentation?.let { runCatching { it.dismiss() } }
        presentation = null
        shownDisplayId = -1
        shownSig = null
    }

    override fun onDisplayAdded(displayId: Int) = update()
    override fun onDisplayRemoved(displayId: Int) = update()
    override fun onDisplayChanged(displayId: Int) = update()
}

/** プレビュー本体。中身の組み立ては SettingsPreviewContent（表示先が無くても組み立てられる形） */
private class SettingsPreviewPresentation(
    context: Context, display: Display,
    spec: SettingsPreviewSpec,
) : Presentation(context, display) {
    private val content = SettingsPreviewContent(context, spec)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        // キー入力の受け取り先にはならない（ボタン操作は上の画面の設定へ。この窓は表示だけ）
        window?.keepKeysOnMainScreen()
        setContentView(content.build())
    }
}

/**
 * プレビューの中身（題名＋プレビューの面＋今の値の見出し）。
 * 見た目はほかのパネルと同じ部品・色（面 #141218、文字 #E6E1E5、副文字 #CAC4D0）。
 */
class SettingsPreviewContent(
    private val context: Context,
    private val spec: SettingsPreviewSpec,
) {
    /** 検証用：組み立てたプレビューの面（描画の完了待ちに使う） */
    var previewView: SettingsPreviewView? = null
        private set

    private fun px(v: Int): Int = (v * context.resources.displayMetrics.density).toInt()

    private val colorBg = Color.rgb(20, 18, 24) // #141218
    private val colorText = Color.rgb(230, 225, 229) // #E6E1E5
    private val colorSub = Color.rgb(202, 196, 208) // #CAC4D0

    private fun entryOf(entriesRes: Int, valuesRes: Int, value: String): String {
        val entries = context.resources.getStringArray(entriesRes)
        val values = context.resources.getStringArray(valuesRes)
        val i = values.indexOf(value)
        return if (i >= 0 && i < entries.size) entries[i] else value
    }

    fun build(): View {
        val col = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(px(12), px(12), px(12), px(12))
            setBackgroundColor(colorBg)
        }
        if (spec.title.isNotEmpty()) {
            col.addView(TextView(context).apply {
                text = spec.title
                setTextColor(Color.WHITE)
                textSize = 14f
                maxLines = 1
                ellipsize = android.text.TextUtils.TruncateAt.END
                setPadding(px(2), 0, px(2), px(8))
            })
        }
        val pv = SettingsPreviewView(context, spec)
        previewView = pv
        col.addView(pv, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))
        // 今の値の見出し（選んでいる項目の名前そのまま。プレビューに出ないものは、その旨を別行で出す）
        val parts = ArrayList<String>()
        parts += entryOf(R.array.filter_entries, R.array.filter_values, spec.filter.toString())
        parts += entryOf(R.array.fx_entries, R.array.fx_values, spec.fxSelected)
        parts += entryOf(R.array.gamma_entries, R.array.gamma_values, spec.gammaPercent.toString())
        if (spec.integerScale) parts += context.getString(R.string.pg_integerScale_title)
        col.addView(TextView(context).apply {
            text = parts.joinToString(" · ")
            setTextColor(colorText)
            textSize = 13f
            setPadding(px(2), px(8), px(2), 0)
        })
        if (spec.fxNotShown) {
            col.addView(noteView(context.getString(R.string.setpreview_fx_not_shown)))
        }
        if (spec.imagePath == null) {
            col.addView(noteView(context.getString(R.string.setpreview_no_image)))
        }
        col.addView(noteView(context.getString(R.string.setpreview_guide)))
        return col
    }

    private fun noteView(s: String): TextView = TextView(context).apply {
        text = s
        setTextColor(colorSub)
        textSize = 12f
        setPadding(px(2), px(4), px(2), 0)
    }
}

/**
 * プレビューの面。ゲームの画像に今の設定をかけたものを、枠（本体の枠・自分で
 * 選んだ枠）があれば本番の画面と同じ置き方で合成して出す。
 * 画像の加工は裏のスレッドでやり、できるまでは加工前の画像を仮に出す。
 */
class SettingsPreviewView(
    context: Context,
    private val spec: SettingsPreviewSpec,
) : View(context) {
    private val srcBitmap: Bitmap = spec.imagePath?.let { p ->
        runCatching { android.graphics.BitmapFactory.decodeFile(p) }.getOrNull()
    } ?: SettingsPreviewRenderer.samplePattern(spec.gba)
    private val skin: Shell.Skin? =
        if (spec.shellId.isNotEmpty()) Shell.load(context, spec.shellId, spec.gba) else null
    private val border: CustomBorder.Border? =
        if (spec.customBorderName.isNotEmpty()) CustomBorder.load(context, spec.customBorderName) else null

    private val mainHandler = Handler(Looper.getMainLooper())
    @Volatile private var processed: Bitmap? = null
    @Volatile private var processedKey: String = ""
    @Volatile private var generation = 0
    private var lay: SettingsPreviewRenderer.Layout? = null
    private val fillPaint = Paint()
    private val placeholderPaint = Paint(Paint.FILTER_BITMAP_FLAG)

    /** 加工済みの画像が用意できているか（検証用） */
    fun isProcessedReady(): Boolean {
        val l = lay ?: return false
        return processed != null && processedKey == keyOf(l)
    }

    private fun keyOf(l: SettingsPreviewRenderer.Layout): String =
        spec.signature() + "|" + l.imageRect.width() + "x" + l.imageRect.height()

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        lay = SettingsPreviewRenderer.layout(spec, skin, border, srcBitmap.width, srcBitmap.height, w, h)
        requestRender()
    }

    override fun onDetachedFromWindow() {
        generation++
        super.onDetachedFromWindow()
    }

    private fun requestRender() {
        val l = lay ?: return
        if (l.imageRect.width() <= 0 || l.imageRect.height() <= 0) return
        val key = keyOf(l)
        if (processed != null && processedKey == key) return
        val gen = ++generation
        val src = srcBitmap
        val w = l.imageRect.width()
        val h = l.imageRect.height()
        Thread {
            val bmp = runCatching { SettingsPreviewRenderer.process(src, spec, w, h) }.getOrNull()
            mainHandler.post {
                if (gen == generation && bmp != null) {
                    processed = bmp
                    processedKey = key
                    invalidate()
                }
            }
        }.apply { isDaemon = true }.start()
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val l = lay ?: SettingsPreviewRenderer.layout(spec, skin, border, srcBitmap.width, srcBitmap.height, width, height).also { lay = it }
        canvas.drawColor(Color.BLACK)
        // 枠の土台（画面の穴は空けて描く。本番の GamepadView と同じ Shell.draw）
        val layout = l.shellLayout
        if (layout != null && l.shellBox != null) {
            // 先に画像を穴へ（枠は穴を空けて上から描くので、順番は画像→枠）
            drawImage(canvas, l)
            Shell.draw(canvas, layout, width.toFloat(), height.toFloat(), 0, l.shellBox)
            return
        }
        drawImage(canvas, l)
        // 自分で選んだ枠は、穴が透明なので画像の上から重ねる
        if (border != null && l.borderRect != null) {
            canvas.drawBitmap(border.bitmap, null, l.borderRect, fillPaint)
        }
    }

    private fun drawImage(canvas: Canvas, l: SettingsPreviewRenderer.Layout) {
        val r = l.imageRect
        if (r.width() <= 0 || r.height() <= 0) return
        val ready = processed != null && processedKey == keyOf(l)
        val bmp = if (ready) processed else srcBitmap
        if (bmp != null) canvas.drawBitmap(bmp, null, r, if (ready) fillPaint else placeholderPaint)
        if (!ready) requestRender()
    }
}

/**
 * ゲーム画面の描画の計算（mgba_jni.c の FRAG_SRC と LCD_FUNCS の移植）。
 *
 * 映るもの（本番と同じ計算）：
 *   ・フィルター（0 = 最近傍、1 = くっきり（シェーダーの式そのまま）、2 = なめらか（線形））
 *   ・画面効果 1（液晶の格子）・2（走査線）・3（Scale2x）・4（ブラウン管。ふちの曲げと
 *     走査線と色の縦じま。ただし縦じまの位相は本番では画面の絶対位置で決まるため、
 *     ここでは面の中の位置で代用する）・5（xBR 風）・6（HQ2x 風）・10（液晶サブピクセル。
 *     本番のシェーダーでは 10 のときも 6 の算法が先にかかるので、そのままなぞる）
 *   ・液晶の色（lcdColor）・色の仕上げ（toneFix）・ガンマ（gammaFix。pow の式そのまま）
 *   ・整数倍の拡大（置き場所の計算。本番の一覧画面と同じ式）
 * 映らないもの：
 *   ・画面効果 7〜9（xBR 本格・2 段・FSR。別の大きなシェーダーで、移植しない。
 *     選ばれているときは見出しにその旨が出る）
 *   ・残像（ghosting）・フレーム混合（frameBlend）・フレーム補間・BFI・液晶の
 *     オーバードライブ（前のフレームが要る動きの効果。静止画には出せない）
 *   ・描画の解像度を上げる設定（hwScale。中の解像度が変わるもので、手元の
 *     画面写真からは作れない）
 *   ・ピクセルシフト（時間で少しずつずれるだけのもの）
 *   ・コア側で絵に入るもの（モノクロ GB のパレット・色づけ、SGB の枠）は、
 *     元の画面写真に既に入っているので、ここでは掛け直さない
 * 色の計算は、サンプリングした色ごとに 1 回だけ行う（同じ色の使い回し）。
 */
object SettingsPreviewRenderer {
    /** 置き場所の計算結果 */
    class Layout(
        /** ゲームの画像を置く場所 */
        val imageRect: Rect,
        /** 本体の枠のレイアウト（無ければ null） */
        val shellLayout: Shell.Layout?,
        /** 本体の枠の画面の穴（面の座標。無ければ null） */
        val shellBox: RectF?,
        /** 自分で選んだ枠を置く場所（無ければ null） */
        val borderRect: Rect?,
    )

    fun layout(
        spec: SettingsPreviewSpec,
        skin: Shell.Skin?,
        border: CustomBorder.Border?,
        srcW: Int, srcH: Int, w: Int, h: Int,
    ): Layout {
        if (w <= 0 || h <= 0 || srcW <= 0 || srcH <= 0) return Layout(Rect(), null, null, null)
        val shellLayout = skin?.layoutFor(h > w) ?: skin?.layoutFor(h <= w)
        if (shellLayout != null) {
            val box = Shell.screenRect(shellLayout, w.toFloat(), h.toFloat())
            val sc = min(box.width() / srcW, box.height() / srcH)
            val sw = (srcW * sc).toInt().coerceAtLeast(1)
            val sh = (srcH * sc).toInt().coerceAtLeast(1)
            val left = (box.centerX() - sw / 2f).toInt()
            val top = (box.centerY() - sh / 2f).toInt()
            return Layout(Rect(left, top, left + sw, top + sh), shellLayout, box, null)
        }
        if (border != null) {
            val bw = border.bitmap.width.toFloat()
            val bh = border.bitmap.height.toFloat()
            val bs = min(w / bw, h / bh)
            val fw = (bw * bs).toInt().coerceAtLeast(1)
            val fh = (bh * bs).toInt().coerceAtLeast(1)
            val fl = (w - fw) / 2
            val ft = (h - fh) / 2
            val hole = RectF(
                fl + border.hole.left * fw, ft + border.hole.top * fh,
                fl + border.hole.right * fw, ft + border.hole.bottom * fh,
            )
            val sc = min(hole.width() / srcW, hole.height() / srcH)
            val sw = (srcW * sc).toInt().coerceAtLeast(1)
            val sh = (srcH * sc).toInt().coerceAtLeast(1)
            val left = (hole.centerX() - sw / 2f).toInt()
            val top = (hole.centerY() - sh / 2f).toInt()
            return Layout(Rect(left, top, left + sw, top + sh), null, null, Rect(fl, ft, fl + fw, ft + fh))
        }
        var scale = min(w.toFloat() / srcW, h.toFloat() / srcH)
        if (spec.integerScale && scale >= 1f) scale = floor(scale)
        val sw = (srcW * scale).toInt().coerceAtLeast(1)
        val sh = (srcH * scale).toInt().coerceAtLeast(1)
        val left = (w - sw) / 2
        val top = (h - sh) / 2
        return Layout(Rect(left, top, left + sw, top + sh), null, null, null)
    }

    /** 画面写真が無いときの見本の模様（色の帯・灰色の階段・斜めのグラデーション） */
    fun samplePattern(gba: Boolean): Bitmap {
        val w = if (gba) 240 else 160
        val h = if (gba) 160 else 144
        val bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        val px = IntArray(w * h)
        val bars = intArrayOf(
            Color.WHITE, Color.YELLOW, Color.CYAN, Color.GREEN,
            Color.MAGENTA, Color.RED, Color.BLUE, Color.BLACK,
        )
        for (y in 0 until h) {
            for (x in 0 until w) {
                val c = when {
                    y < h / 3 -> bars[(x * bars.size / w).coerceIn(0, bars.size - 1)]
                    y < 2 * h / 3 -> {
                        val v = (x * 255 / max(1, w - 1)).coerceIn(0, 255)
                        Color.rgb(v, v, v)
                    }
                    else -> {
                        val r = (x * 255 / max(1, w - 1)).coerceIn(0, 255)
                        val g = (y * 255 / max(1, h - 1)).coerceIn(0, 255)
                        val b = ((x + y) * 255 / max(1, w + h - 2)).coerceIn(0, 255)
                        Color.rgb(r, g, b)
                    }
                }
                px[y * w + x] = c
            }
        }
        bmp.setPixels(px, 0, w, 0, 0, w, h)
        return bmp
    }

    // ---------- シェーダーの移植 ----------

    private fun clamp01(v: Float): Float = if (v < 0f) 0f else if (v > 1f) 1f else v

    private fun fract(v: Float): Float = v - floor(v)

    private fun smoothstep(e0: Float, e1: Float, x: Float): Float {
        val t = clamp01((x - e0) / (e1 - e0))
        return t * t * (3f - 2f * t)
    }

    private fun dist(r1: Float, g1: Float, b1: Float, r2: Float, g2: Float, b2: Float): Float {
        val dr = r1 - r2
        val dg = g1 - g2
        val db = b1 - b2
        return sqrt(dr * dr + dg * dg + db * db)
    }

    /** 液晶の色の式の曲線（GBC 側） */
    private fun lcdCurveC(x: Float): Float =
        clamp01(((((1.66391f * x - 3.41913f) * x + 0.62482f) * x + 1.51163f) * x + 0.6188f) * x + 0.00153f)

    /** 液晶の色の式の曲線（GBA 側） */
    private fun lcdCurveA(x: Float): Float =
        clamp01(((((-0.69291f * x + 1.93911f) * x - 2.14529f) * x + 1.43784f) * x + 0.46313f) * x - 0.00216f)

    /**
     * 色の仕上げまで含めた、色 1 つぶんの計算（lcdColor → toneFix → gammaFix）。
     * out は長さ 3 の配列（r, g, b）を受け取る
     */
    private fun colorTransform(
        spec: SettingsPreviewSpec,
        rIn: Float, gIn: Float, bIn: Float, out: FloatArray,
    ) {
        var r = rIn
        var g = gIn
        var b = bIn
        // --- lcdColor ---
        val uColor = spec.colorKind
        if (uColor >= 0.5f) {
            val gba = uColor < 1.5f
            var f = spec.colorFormula.toFloat()
            if (f < 0.5f) f = if (gba) 4f else 1f
            if (f > 1.5f && f < 2.5f && gba) f = 4f
            if (f < 1.5f || f > 4.5f) {
                val vr = if (gba) lcdCurveA(r) else lcdCurveC(r)
                val vg = if (gba) lcdCurveA(g) else lcdCurveC(g)
                val vb = if (gba) lcdCurveA(b) else lcdCurveC(b)
                val k = if (gba) 5f else 3f
                val ng = ((vg.toDouble().pow(1.6) * k + vb.toDouble().pow(1.6)) / (k + 1f)).pow(1.0 / 1.6).toFloat()
                var nr = vr
                var nb = vb
                var ngg = ng
                if (f > 4.5f) {
                    val om = max(vr, max(vg, vb))
                    val nm = max(nr, max(ngg, nb))
                    if (nm > 0f) {
                        val s = om / nm
                        nr *= s; ngg *= s; nb *= s
                    }
                    val oi = min(vr, min(vg, vb))
                    val ni = min(nr, min(ngg, nb))
                    if (ni < 1f) {
                        val s = (1f - oi) / (1f - ni)
                        nr = 1f - (1f - nr) * s
                        ngg = 1f - (1f - ngg) * s
                        nb = 1f - (1f - nb) * s
                    }
                }
                r = clamp01(nr); g = clamp01(ngg); b = clamp01(nb)
            } else if (f < 2.5f) {
                val nr = (r * 13f + g * 2f + b) / 16f
                val ng = (g * 3f + b) / 4f
                val nb = (r * 3f + g * 2f + b * 11f) / 16f
                r = nr; g = ng; b = nb
            } else if (f < 3.5f) {
                if (gba) {
                    val lr = r.toDouble().pow(4.0).toFloat()
                    val lg = g.toDouble().pow(4.0).toFloat()
                    val lb = b.toDouble().pow(4.0).toFloat()
                    val orr = (lr * 240f + lg * 50f) / 255f
                    val og = (lr * 10f + lg * 230f + lb * 30f) / 255f
                    val ob = (lr * 50f + lg * 10f + lb * 220f) / 255f
                    val s = 255f / 280f
                    r = clamp01(orr.toDouble().pow(1.0 / 2.2).toFloat() * s)
                    g = clamp01(og.toDouble().pow(1.0 / 2.2).toFloat() * s)
                    b = clamp01(ob.toDouble().pow(1.0 / 2.2).toFloat() * s)
                } else {
                    val orr = (r * 26f + g * 4f + b * 2f) * 31f
                    val og = (g * 24f + b * 8f) * 31f
                    val ob = (r * 6f + g * 4f + b * 22f) * 31f
                    r = min(orr, 960f) / 1023f
                    g = min(og, 960f) / 1023f
                    b = min(ob, 960f) / 1023f
                }
            } else {
                if (gba) {
                    val lr = clamp01(r.toDouble().pow(2.7).toFloat() * 0.94f)
                    val lg = clamp01(g.toDouble().pow(2.7).toFloat() * 0.94f)
                    val lb = clamp01(b.toDouble().pow(2.7).toFloat() * 0.94f)
                    // mat3 は列優先：out = 列0*x + 列1*y + 列2*z
                    val orr = 0.82f * lr + 0.24f * lg - 0.06f * lb
                    val og = 0.125f * lr + 0.665f * lg + 0.21f * lb
                    val ob = 0.195f * lr + 0.075f * lg + 0.73f * lb
                    r = clamp01(orr).toDouble().pow(1.0 / 2.2).toFloat()
                    g = clamp01(og).toDouble().pow(1.0 / 2.2).toFloat()
                    b = clamp01(ob).toDouble().pow(1.0 / 2.2).toFloat()
                } else {
                    val lr = r.toDouble().pow(2.2).toFloat()
                    val lg = g.toDouble().pow(2.2).toFloat()
                    val lb = b.toDouble().pow(2.2).toFloat()
                    val orr = (0.80f * lr + 0.275f * lg - 0.075f * lb) * 0.95f
                    val og = (0.135f * lr + 0.64f * lg + 0.225f * lb) * 0.95f
                    val ob = (0.195f * lr + 0.155f * lg + 0.65f * lb) * 0.95f
                    r = clamp01(orr).toDouble().pow(1.0 / 2.2).toFloat()
                    g = clamp01(og).toDouble().pow(1.0 / 2.2).toFloat()
                    b = clamp01(ob).toDouble().pow(1.0 / 2.2).toFloat()
                }
            }
        }
        // --- toneFix ---
        val tone = spec.colorTone
        if (tone >= 1) {
            val y = 0.299f * r + 0.587f * g + 0.114f * b
            when {
                tone == 1 -> {
                    r = y + (r - y) * 1.08f
                    g = y + (g - y) * 1.08f
                    b = y + (b - y) * 1.08f
                    r = clamp01(r).toDouble().pow(1.1).toFloat()
                    g = clamp01(g).toDouble().pow(1.1).toFloat()
                    b = clamp01(b).toDouble().pow(1.1).toFloat()
                    r = clamp01((r - 0.015f) / 0.985f)
                    g = clamp01((g - 0.015f) / 0.985f)
                    b = clamp01((b - 0.015f) / 0.985f)
                }
                tone == 2 -> {
                    r = y + (r - y) * 1.3f
                    g = y + (g - y) * 1.3f
                    b = y + (b - y) * 1.3f
                    r = (r - 0.5f) * 1.06f + 0.5f
                    g = (g - 0.5f) * 1.06f + 0.5f
                    b = (b - 0.5f) * 1.06f + 0.5f
                }
                else -> {
                    r = clamp01(r).toDouble().pow(0.85).toFloat()
                    g = clamp01(g).toDouble().pow(0.85).toFloat()
                    b = clamp01(b).toDouble().pow(0.85).toFloat()
                    r = y + (r - y) * 1.05f
                    g = y + (g - y) * 1.05f
                    b = y + (b - y) * 1.05f
                }
            }
            r = clamp01(r); g = clamp01(g); b = clamp01(b)
        }
        // --- gammaFix ---
        val gp = spec.gammaPercent
        if (gp != 100) {
            val e = 100.0 / gp
            r = clamp01(r).toDouble().pow(e).toFloat()
            g = clamp01(g).toDouble().pow(e).toFloat()
            b = clamp01(b).toDouble().pow(e).toFloat()
        }
        out[0] = r
        out[1] = g
        out[2] = b
    }

    /**
     * 元の画像に今の設定をかけ、outW × outH の画像を作る。
     * 計算の順番は本番のシェーダーと同じ（サンプリング→画面効果→液晶の色→
     * 色の仕上げ→ガンマ）。
     */
    fun process(src: Bitmap, spec: SettingsPreviewSpec, outW: Int, outH: Int): Bitmap {
        val sw = src.width
        val sh = src.height
        val srcPx = IntArray(sw * sh)
        src.getPixels(srcPx, 0, sw, 0, 0, sw, sh)
        // 元の色（0..1 の float、RGB の並び）
        val sf = FloatArray(sw * sh * 3)
        for (i in srcPx.indices) {
            val c = srcPx[i]
            sf[i * 3] = Color.red(c) / 255f
            sf[i * 3 + 1] = Color.green(c) / 255f
            sf[i * 3 + 2] = Color.blue(c) / 255f
        }
        fun texel(tx: Int, ty: Int, out: FloatArray, o: Int) {
            val cx = tx.coerceIn(0, sw - 1)
            val cy = ty.coerceIn(0, sh - 1)
            val i = (cy * sw + cx) * 3
            out[o] = sf[i]
            out[o + 1] = sf[i + 1]
            out[o + 2] = sf[i + 2]
        }
        val tmp = FloatArray(3)
        // 線形サンプリング（GL の LINEAR と同じ：画素の中心基準で前後を混ぜる）
        fun sampleLinear(u: Float, v: Float, out: FloatArray) {
            val x = u * sw - 0.5f
            val y = v * sh - 0.5f
            val x0 = floor(x).toInt()
            val y0 = floor(y).toInt()
            val fx = x - x0
            val fy = y - y0
            var r = 0f
            var g = 0f
            var b = 0f
            for (dy in 0..1) {
                for (dx in 0..1) {
                    val wgt = (if (dx == 0) 1f - fx else fx) * (if (dy == 0) 1f - fy else fy)
                    if (wgt == 0f) continue
                    texel(x0 + dx, y0 + dy, tmp, 0)
                    r += tmp[0] * wgt
                    g += tmp[1] * wgt
                    b += tmp[2] * wgt
                }
            }
            out[0] = r
            out[1] = g
            out[2] = b
        }
        fun sample(u: Float, v: Float, out: FloatArray) {
            when (spec.filter) {
                0 -> texel(floor(u * sw).toInt(), floor(v * sh).toInt(), out, 0)
                1 -> {
                    // くっきり：シェーダーの式そのまま（uv を寄せてから線形で読む）
                    val scaleX = max(1, outW / sw).toFloat()
                    val scaleY = max(1, outH / sh).toFloat()
                    fun remap(t: Float, size: Int, scale: Float): Float {
                        val tex = t * size
                        val base = floor(tex)
                        val cd = fract(tex) - 0.5f
                        val rr = 0.5f - 0.5f / scale
                        val cc = cd.coerceIn(-rr, rr)
                        val f = (cd - cc) * scale + 0.5f
                        return (base + f) / size
                    }
                    sampleLinear(remap(u, sw, scaleX), remap(v, sh, scaleY), out)
                }
                else -> sampleLinear(u, v, out)
            }
        }

        val fx = spec.fx
        val outPx = IntArray(outW * outH)
        val col = FloatArray(3)
        val tcol = FloatArray(3)
        // 色の計算の使い回し（サンプリングした色 → 計算後の色。キーは float のビットそのまま）
        val colorCache = HashMap<Long, Int>()
        val needColor = spec.colorKind >= 0.5f || spec.colorTone >= 1 || spec.gammaPercent != 100
        fun finish(r0: Float, g0: Float, b0: Float): Int {
            if (!needColor) {
                return Color.rgb(
                    (clamp01(r0) * 255f + 0.5f).toInt(),
                    (clamp01(g0) * 255f + 0.5f).toInt(),
                    (clamp01(b0) * 255f + 0.5f).toInt(),
                )
            }
            // キーは 1/65535 単位に丸めた色（計算そのものは元の float で行う。
            // 丸めの誤差は出力の 1 段（1/255）より十分小さい）
            val qr = (clamp01(r0) * 65535f + 0.5f).toInt()
            val qg = (clamp01(g0) * 65535f + 0.5f).toInt()
            val qb = (clamp01(b0) * 65535f + 0.5f).toInt()
            val key = (qr.toLong() shl 32) or (qg.toLong() shl 16) or qb.toLong()
            colorCache[key]?.let { return it }
            colorTransform(spec, r0, g0, b0, tcol)
            val packed = Color.rgb(
                (clamp01(tcol[0]) * 255f + 0.5f).toInt(),
                (clamp01(tcol[1]) * 255f + 0.5f).toInt(),
                (clamp01(tcol[2]) * 255f + 0.5f).toInt(),
            )
            colorCache[key] = packed
            return packed
        }

        val e = FloatArray(3)
        val p1 = FloatArray(3)
        val p2 = FloatArray(3)
        val pc = FloatArray(3)
        val a1 = FloatArray(3)
        val a2 = FloatArray(3)
        val o1 = FloatArray(3)
        val o2 = FloatArray(3)
        for (py in 0 until outH) {
            val v01 = (py + 0.5f) / outH
            for (pxx in 0 until outW) {
                val u01 = (pxx + 0.5f) / outW
                var u = u01
                var v = v01
                var crtBlack = false
                if (fx == 4) {
                    // ブラウン管：ふちを丸く曲げる（uv の寄せ。本番と同じ式）
                    var nx = u * 2f - 1f
                    var ny = v * 2f - 1f
                    val kx = 1f + 0.035f * ny * ny
                    val ky = 1f + 0.045f * nx * nx
                    nx *= kx
                    ny *= ky
                    if (abs(nx) > 1f || abs(ny) > 1f) crtBlack = true
                    u = nx * 0.5f + 0.5f
                    v = ny * 0.5f + 0.5f
                }
                if (crtBlack) {
                    outPx[py * outW + pxx] = Color.BLACK
                    continue
                }
                // サンプリング位置は画素の範囲に収める（本番の uMaxUv と同じ）
                val cu = u.coerceIn(0.5f / sw, (sw - 0.5f) / sw)
                val cv = v.coerceIn(0.5f / sh, (sh - 0.5f) / sh)
                sample(cu, cv, col)
                // 画面効果の算法は、元の画素の座標（texel）で数える
                val texX = (if (fx == 4) cu else u01) * sw
                val texY = (if (fx == 4) cv else v01) * sh
                if (fx == 5 || fx == 6 || fx == 10) {
                    // xBR 風（5）・HQ2x 風（6）：まわり 8 画素で斜めをなめらかにする。
                    // 本番では 10（液晶サブピクセル）のときも、この算法（6 側）が先にかかる
                    val cx = floor(texX).toInt()
                    val cy = floor(texY).toInt()
                    val fxr = fract(texX)
                    val fyr = fract(texY)
                    val sgx = if (fxr - 0.5f + 0.0001f > 0f) 1 else -1
                    val sgy = if (fyr - 0.5f + 0.0001f > 0f) 1 else -1
                    val qx = if (sgx > 0) fxr else 1f - fxr
                    val qy = if (sgy > 0) fyr else 1f - fyr
                    texel(cx, cy, e, 0)
                    texel(cx + sgx, cy, p1, 0)
                    texel(cx, cy + sgy, p2, 0)
                    texel(cx + sgx, cy + sgy, pc, 0)
                    texel(cx + sgx, cy - sgy, a1, 0)
                    texel(cx - sgx, cy + sgy, a2, 0)
                    texel(cx - sgx, cy, o1, 0)
                    texel(cx, cy - sgy, o2, 0)
                    if (fx == 5) {
                        val wd1 = dist(e[0], e[1], e[2], a1[0], a1[1], a1[2]) +
                            dist(e[0], e[1], e[2], a2[0], a2[1], a2[2]) +
                            4f * dist(p2[0], p2[1], p2[2], p1[0], p1[1], p1[2])
                        val wd2 = dist(p2[0], p2[1], p2[2], o1[0], o1[1], o1[2]) +
                            dist(p1[0], p1[1], p1[2], o2[0], o2[1], o2[2]) +
                            4f * dist(e[0], e[1], e[2], pc[0], pc[1], pc[2])
                        if (wd1 < wd2 &&
                            dist(e[0], e[1], e[2], p1[0], p1[1], p1[2]) > 0.02f &&
                            dist(e[0], e[1], e[2], p2[0], p2[1], p2[2]) > 0.02f
                        ) {
                            val useP1 = dist(e[0], e[1], e[2], p1[0], p1[1], p1[2]) <=
                                dist(e[0], e[1], e[2], p2[0], p2[1], p2[2])
                            val s = smoothstep(1.25f, 1.55f, qx + qy)
                            for (ch in 0..2) {
                                val pv = if (useP1) p1[ch] else p2[ch]
                                col[ch] = e[ch] + (pv - e[ch]) * s
                            }
                        } else {
                            col[0] = e[0]; col[1] = e[1]; col[2] = e[2]
                        }
                    } else {
                        // 6 の算法（10 のときもここを通る）
                        fun lumDot(dr: Float, dg: Float, db: Float): Float =
                            abs(0.299f * dr + 0.587f * dg + 0.114f * db)
                        val s12 = (if (lumDot(p1[0] - p2[0], p1[1] - p2[1], p1[2] - p2[2]) <= 0.19f) 1f else 0f) *
                            (if (dist(p1[0], p1[1], p1[2], p2[0], p2[1], p2[2]) <= 0.12f) 1f else 0f)
                        val se1 = (if (lumDot(e[0] - p1[0], e[1] - p1[1], e[2] - p1[2]) <= 0.19f) 1f else 0f) *
                            (if (dist(e[0], e[1], e[2], p1[0], p1[1], p1[2]) <= 0.12f) 1f else 0f)
                        val se2 = (if (lumDot(e[0] - p2[0], e[1] - p2[1], e[2] - p2[2]) <= 0.19f) 1f else 0f) *
                            (if (dist(e[0], e[1], e[2], p2[0], p2[1], p2[2]) <= 0.12f) 1f else 0f)
                        if (s12 > 0.5f && se1 < 0.5f && se2 < 0.5f) {
                            val s = 0.75f * smoothstep(0.9f, 1.6f, qx + qy)
                            for (ch in 0..2) col[ch] = e[ch] + ((p1[ch] + p2[ch]) * 0.5f - e[ch]) * s
                        } else {
                            val s1 = 0.25f * se1 * smoothstep(0.5f, 1.0f, qx)
                            val s2 = 0.25f * se2 * smoothstep(0.5f, 1.0f, qy)
                            for (ch in 0..2) {
                                val n1 = e[ch] + (p1[ch] - e[ch]) * s1
                                col[ch] = n1 + (p2[ch] - n1) * s2
                            }
                        }
                    }
                } else if (fx == 3) {
                    // 輪郭なめらか（Scale2x / EPX）
                    val cx = floor(texX).toInt()
                    val cy = floor(texY).toInt()
                    val fxr = fract(texX)
                    val fyr = fract(texY)
                    texel(cx, cy, e, 0)
                    texel(cx, cy - 1, p1, 0) // B（上）
                    texel(cx - 1, cy, p2, 0) // D（左）
                    texel(cx + 1, cy, pc, 0) // F（右）
                    texel(cx, cy + 1, a1, 0) // H（下）
                    val eDB = dist(p2[0], p2[1], p2[2], p1[0], p1[1], p1[2]) <= 0.02f
                    val eBF = dist(p1[0], p1[1], p1[2], pc[0], pc[1], pc[2]) <= 0.02f
                    val eDH = dist(p2[0], p2[1], p2[2], a1[0], a1[1], a1[2]) <= 0.02f
                    val eHF = dist(a1[0], a1[1], a1[2], pc[0], pc[1], pc[2]) <= 0.02f
                    col[0] = e[0]; col[1] = e[1]; col[2] = e[2]
                    if (fxr < 0.5f && fyr < 0.5f) {
                        if (eDB && !eBF && !eDH) { col[0] = p2[0]; col[1] = p2[1]; col[2] = p2[2] }
                    } else if (fyr < 0.5f) {
                        if (eBF && !eDB && !eHF) { col[0] = pc[0]; col[1] = pc[1]; col[2] = pc[2] }
                    } else if (fxr < 0.5f) {
                        if (eDH && !eDB && !eHF) { col[0] = p2[0]; col[1] = p2[1]; col[2] = p2[2] }
                    } else {
                        if (eHF && !eDH && !eBF) { col[0] = pc[0]; col[1] = pc[1]; col[2] = pc[2] }
                    }
                }
                when (fx) {
                    1 -> {
                        val gx = abs(fract(texX) - 0.5f) * 2f
                        val gy = abs(fract(texY) - 0.5f) * 2f
                        val s = 1f - 0.35f * smoothstep(0.6f, 1.0f, max(gx, gy))
                        col[0] *= s; col[1] *= s; col[2] *= s
                    }
                    2 -> {
                        val s = 1f - 0.3f * smoothstep(0.5f, 1.0f, abs(fract(texY) - 0.5f) * 2f)
                        col[0] *= s; col[1] *= s; col[2] *= s
                    }
                    10 -> {
                        val fpx = fract(texX)
                        val fpy = fract(texY)
                        val sub = floor(fpx * 3f)
                        val mr: Float
                        val mg: Float
                        val mb: Float
                        when {
                            sub < 0.5f -> { mr = 1f; mg = 0.35f; mb = 0.35f }
                            sub < 1.5f -> { mr = 0.35f; mg = 1f; mb = 0.35f }
                            else -> { mr = 0.35f; mg = 0.35f; mb = 1f }
                        }
                        val edge = smoothstep(0.82f, 1.0f, abs(fpy - 0.5f) * 2f)
                        val k = 1f - 0.45f * edge
                        col[0] = min(col[0] * mr * 1.7f, 1f) * k
                        col[1] = min(col[1] * mg * 1.7f, 1f) * k
                        col[2] = min(col[2] * mb * 1.7f, 1f) * k
                    }
                    4 -> {
                        val lum = 0.3f * col[0] + 0.6f * col[1] + 0.1f * col[2]
                        val dy2 = (fract(texY) - 0.5f) * 2f
                        val s = exp(-dy2 * dy2 * (2.6f + (1.2f - 2.6f) * lum)).toFloat()
                        col[0] *= s; col[1] *= s; col[2] *= s
                        // 色の縦じま：本番は画面の絶対位置（gl_FragCoord）で位相が決まる。
                        // ここでは面の中の画素位置で代用する（位相はずれることがある）
                        when (pxx % 3) {
                            0 -> { col[1] *= 0.78f; col[2] *= 0.78f }
                            1 -> { col[0] *= 0.78f; col[2] *= 0.78f }
                            else -> { col[0] *= 0.78f; col[1] *= 0.78f }
                        }
                        col[0] = min(col[0] * 1.45f, 1f)
                        col[1] = min(col[1] * 1.45f, 1f)
                        col[2] = min(col[2] * 1.45f, 1f)
                    }
                }
                outPx[py * outW + pxx] = finish(col[0], col[1], col[2])
            }
        }
        val out = Bitmap.createBitmap(outW, outH, Bitmap.Config.ARGB_8888)
        out.setPixels(outPx, 0, outW, 0, 0, outW, outH)
        return out
    }
}
