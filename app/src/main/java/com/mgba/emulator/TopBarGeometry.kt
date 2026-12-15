package com.mgba.emulator

import android.app.Activity
import android.content.Context
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.PixelFormat
import android.graphics.RectF
import android.graphics.drawable.Drawable
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import org.json.JSONObject

/**
 * 上の帯の配置を、シンプルなメニュー（MainActivity のツールバー）と同じ
 * 部品で実測する。カートリッジメニュー（Godot の棚）は帯を自前で描くため、
 * ツールバーそのものを画面外で組み立てて測り、結果をピクセルで棚へ渡す
 * （CartMenuActivity → CartMenuPlugin の top_layout_set → menu_bridge.gd）。
 * 測るのは本物の MaterialToolbar・本物のメニュー（res/menu/main.xml）・
 * 本物の BatteryView・本物の歯車アイコンなので、密度・言語・画面の大きさが
 * 変わってもシンプル側と必ず同じ値になる。
 *
 * 歯車アイコンの描き方（[gearOverflowDrawable]）もここに置き、
 * MainActivity のツールバーと共用する（複製を持たない）。
 */

/**
 * 右上のメニューボタンの印（ボックス／カートリッジの歯車と同じ見た目）。
 * BoxMenuView.drawGear と同じ描き方：半透明の暗い紫（argb 31,42,36,64）の円の中に、
 * 歯車（R.drawable.box_menu_gear）を内側 12/60 あけて描く。
 * 大きさは円が 28dp、歯車の字形はその 36/60 で約 16.8dp。
 * 正方形に近い画面では円をカートリッジ側（棚）とピクセルで同じ大きさにする
 * （44.8 単位 × u。720×720 の窓では約 34px）。
 * 歯車は円と別の paint で不透明に描く（円と同じ paint だと alpha 31 が歯車にも効いて、
 * 約 12% の濃さになり、ボックス／カートリッジの歯車と色が違って見えた）
 */
internal fun gearOverflowDrawable(context: Context, square: Boolean): Drawable {
    val dm0 = context.resources.displayMetrics
    val size = if (square) (SquareUi.GEAR_CIRCLE_UNITS * SquareUi.unitPx(dm0.widthPixels, dm0.heightPixels) + 0.5f).toInt()
        else (28f * dm0.density + 0.5f).toInt()
    val gearBmp = BitmapFactory.decodeResource(context.resources, R.drawable.box_menu_gear)
    return object : Drawable() {
        private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply { isFilterBitmap = true }
        private val gearPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { isFilterBitmap = true; color = Color.WHITE; alpha = 255 }
        override fun getIntrinsicWidth() = size
        override fun getIntrinsicHeight() = size
        override fun draw(canvas: Canvas) {
            paint.color = Color.argb(31, 42, 36, 64)
            canvas.drawOval(bounds.left.toFloat(), bounds.top.toFloat(), bounds.right.toFloat(), bounds.bottom.toFloat(), paint)
            if (gearBmp != null) {
                val padX = bounds.width() * 12f / 60f
                val padY = bounds.height() * 12f / 60f
                canvas.drawBitmap(gearBmp, null, RectF(bounds.left + padX, bounds.top + padY, bounds.right - padX, bounds.bottom - padY), gearPaint)
            }
        }
        override fun setAlpha(alpha: Int) { paint.alpha = alpha }
        override fun setColorFilter(filter: android.graphics.ColorFilter?) { paint.colorFilter = filter }
        override fun getOpacity() = PixelFormat.TRANSLUCENT
    }
}

object TopBarGeometry {
    /** 中央寄せの軸を測るための探り部品の幅（px）。実物のタブ列の代わりに入れ、
     * ツールバーがどこを中心に置くか（全体の中央か、残りの中央か）を
     * 部品の実位置から読み取るためのもの */
    private const val PROBE_W = 200

    data class SearchRect(val x: Int, val w: Int, val textPx: Float, val label: String)
    data class GearRect(val x: Int, val w: Int, val circle: Int)

    data class TopLayout(
        val winW: Int,
        val winH: Int,
        val bandH: Int,
        /** 帯の開始位置（窓の上の端から帯までの量 px）。シンプル側は端まで
         * 描かず (fitsSystemWindows)、ツールバーはステータスバーの分だけ下から
         * 始まる。棚の画面は端まで描くので、帯を同じ量だけ下げるために渡す */
        val topOffset: Int,
        /** タブ列の中央寄せの軸（px）。タブ列はこの軸を中心に置かれる */
        val tabCenterX: Float,
        /** タブ列の領域（左端・右端 px）。右端はバッテリーの左端 */
        val tabRegionLeft: Int,
        val tabRegionRight: Int,
        /** バッテリー表示の右端（px）。右端までの距離＝窓幅 − この値 */
        val batteryRight: Int,
        /** タブの文字の大きさ（px）と左右の余白（px）。MainActivity のタブと
         * 同じ作り方の部品から読み取る */
        val tabTextPx: Float,
        val tabPadPx: Int,
        /** 帯の地の色（テーマの colorSurface。純白ではない） */
        val bandColor: Int,
        /** 検索項目の場所（ツールバーに題字ボタンとして出ているときだけ。無いときは null） */
        val search: SearchRect?,
        val gear: GearRect,
    )

    /**
     * 今の画面（activity の表示メトリクス）での上の帯の配置を測る。
     * level / charging はバッテリー表示の幅に効くので、実表示と同じ値を渡す。
     * 測れなければ null（呼び出し側は従来の配置に倒す）。
     */
    fun measure(activity: Activity, level: Int, charging: Boolean): TopLayout? = runCatching {
        val dm = activity.resources.displayMetrics
        val winW = dm.widthPixels
        val winH = dm.heightPixels
        if (winW <= 0 || winH <= 0) return null
        val square = SquareUi.isNearSquare(activity)
        val bandH = if (square) {
            (SquareUi.BAND_UNITS * SquareUi.unitPx(winW, winH)).toInt()
        } else {
            // activity_main.xml のツールバーと同じ ?attr/actionBarSize
            val tv = TypedValue()
            if (!activity.theme.resolveAttribute(androidx.appcompat.R.attr.actionBarSize, tv, true)) return null
            TypedValue.complexToDimensionPixelSize(tv.data, dm)
        }
        val toolbar = com.google.android.material.appbar.MaterialToolbar(activity)
        toolbar.overflowIcon = gearOverflowDrawable(activity, square)
        // 実物のメニュー（探すは ifRoom の題字ボタンとして出る）
        activity.menuInflater.inflate(R.menu.main, toolbar.menu)
        // タブ列の代わりの探り（layout_gravity="center" は実物の platformTabs と同じ）
        val probe = View(activity)
        toolbar.addView(probe, androidx.appcompat.widget.Toolbar.LayoutParams(
            PROBE_W, ViewGroup.LayoutParams.MATCH_PARENT, Gravity.CENTER))
        // バッテリー（MainActivity.placeBattery と同じ置き方・同じ倍率）
        val bv = BatteryView(activity, if (square) SquareUi.batteryUiScale(dm.widthPixels, dm.heightPixels, dm.density) else 1f)
        bv.setBattery(level, charging)
        val blp = androidx.appcompat.widget.Toolbar.LayoutParams(
            ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT,
            Gravity.END or Gravity.CENTER_VERTICAL)
        if (square) toolbar.addView(bv, 0, blp) else toolbar.addView(bv, blp)
        fun layoutBar() {
            toolbar.measure(
                View.MeasureSpec.makeMeasureSpec(winW, View.MeasureSpec.EXACTLY),
                View.MeasureSpec.makeMeasureSpec(bandH, View.MeasureSpec.EXACTLY))
            toolbar.layout(0, 0, winW, bandH)
        }
        layoutBar()
        // 正方形では「探す」の文字をタブと同じ大きさにする（MainActivity の
        // alignSearchItemTextSize と同じ。大きさが変わると項目の幅も変わるので、
        // 合わせてから測り直す）
        var searchView: androidx.appcompat.view.menu.ActionMenuItemView? = null
        var overflow: View? = null
        var amv: androidx.appcompat.widget.ActionMenuView? = null
        fun collect() {
            searchView = null; overflow = null; amv = null
            fun walk(v: View) {
                if (v is androidx.appcompat.widget.ActionMenuView) amv = v
                if (v is androidx.appcompat.view.menu.ActionMenuItemView &&
                    v.itemData?.itemId == R.id.action_search) searchView = v
                if (v is ViewGroup) for (i in 0 until v.childCount) walk(v.getChildAt(i))
            }
            walk(toolbar)
            val a = amv ?: return
            for (i in 0 until a.childCount) {
                val c = a.getChildAt(i)
                if (c !is androidx.appcompat.view.menu.ActionMenuItemView) { overflow = c; break }
            }
        }
        collect()
        if (square) {
            val px = SquareUi.TAB_FONT_UNITS * SquareUi.unitPx(winW, winH)
            val sv = searchView
            if (sv != null && sv.textSize != px) {
                sv.setTextSize(TypedValue.COMPLEX_UNIT_PX, px)
                layoutBar()
                collect()
            }
        }
        // ツールバーの左端から見た絶対位置（このツールバーは単体で置くので、
        // 親をたどって left を足す）
        fun absLeft(v: View): Int {
            var x = 0
            var cur: View? = v
            while (cur != null && cur !== toolbar) { x += cur.left; cur = cur.parent as? View }
            return x
        }
        val ov = overflow ?: return null
        val circle = if (square) (SquareUi.GEAR_CIRCLE_UNITS * SquareUi.unitPx(winW, winH) + 0.5f).toInt()
            else (28f * dm.density + 0.5f).toInt()
        val search = searchView?.let { sv ->
            SearchRect(absLeft(sv), sv.width, sv.textSize, activity.getString(R.string.menu_search))
        }
        // タブの文字と余白（MainActivity.setupPlatformTabs のタブと同じ作り方で
        // 部品を作り、実値を読み取る。通常は 15sp・10dp、正方形では単位系）
        val tabProbe = android.widget.TextView(activity).apply {
            if (square) {
                val u = SquareUi.unitPx(winW, winH)
                setTextSize(TypedValue.COMPLEX_UNIT_PX, SquareUi.TAB_FONT_UNITS * u)
                val p = (SquareUi.TAB_PAD_UNITS * u).toInt()
                setPadding(p, 0, p, 0)
            } else {
                textSize = 15f
                val p = (10f * dm.density).toInt()
                setPadding(p, 0, p, 0)
            }
        }
        // 帯の地の色：ツールバー自体は透明で、地はテーマの colorSurface
        // （AppBarLayout／画面の地と同じ色。実測レンダーでも (254,247,255)
        // ＝ colorSurface の基準値と一致する）。テーマから解決した値を使う
        // ので、端末のテーマが変わってもシンプル側と同じ色になる
        val surfTv = TypedValue()
        val bandColor = if (activity.theme.resolveAttribute(
                com.google.android.material.R.attr.colorSurface, surfTv, true)) surfTv.data
            else android.graphics.Color.WHITE
        TopLayout(
            winW = winW, winH = winH, bandH = bandH,
            topOffset = topInsetOf(activity),
            tabCenterX = absLeft(probe) + PROBE_W / 2f,
            // タブ列の左端はツールバーの中身の余白（contentInsetStart）から。
            // 正方形で横スクロールになるとき、棚側も同じ位置から並べるため
            tabRegionLeft = toolbar.contentInsetStart,
            tabRegionRight = bv.left,
            batteryRight = bv.right,
            tabTextPx = tabProbe.textSize,
            tabPadPx = tabProbe.paddingLeft,
            bandColor = bandColor,
            search = search,
            gear = GearRect(absLeft(ov), ov.width, circle),
        )
    }.getOrNull()

    /**
     * シンプル側の窓が帯の上に空ける量（ステータスバーの高さ px）。
     * MainActivity はシステムのバーを出し、土台 (fitsSystemWindows) がこの分を
     * 上に空けてからツールバーを置く。棚の画面 (CartMenuActivity) はバーを
     * 隠して端まで描くので、窓に届いたインセットから「バーが見えているときの
     * 高さ」を読む（隠れている今の見た目ではなく、シンプル側が受ける量）。
     * 窓のインセットがまだ無いときは、システムの status_bar_height の寸法で代用する
     */
    private fun topInsetOf(activity: Activity): Int {
        val insets = runCatching {
            androidx.core.view.ViewCompat.getRootWindowInsets(activity.window.decorView)
        }.getOrNull()
        if (insets != null) {
            return insets.getInsetsIgnoringVisibility(
                androidx.core.view.WindowInsetsCompat.Type.systemBars()).top.coerceAtLeast(0)
        }
        val res = activity.resources
        val id = res.getIdentifier("status_bar_height", "dimen", "android")
        if (id > 0) return runCatching { res.getDimensionPixelSize(id) }.getOrDefault(0).coerceAtLeast(0)
        return 0
    }

    /** 棚（Godot）へ渡す JSON（menu_bridge.gd の top_layout と同じ形） */
    fun toJson(t: TopLayout): String {
        val o = JSONObject()
        o.put("win_w", t.winW)
        o.put("win_h", t.winH)
        o.put("band_h", t.bandH.toDouble())
        o.put("top_offset", t.topOffset.toDouble())
        o.put("tab_center_x", t.tabCenterX.toDouble())
        o.put("tab_region_left", t.tabRegionLeft.toDouble())
        o.put("tab_region_right", t.tabRegionRight.toDouble())
        o.put("battery_right", t.batteryRight.toDouble())
        o.put("tab_text_px", t.tabTextPx.toDouble())
        o.put("tab_pad_px", t.tabPadPx.toDouble())
        o.put("band_rgb", org.json.JSONArray()
            .put(android.graphics.Color.red(t.bandColor))
            .put(android.graphics.Color.green(t.bandColor))
            .put(android.graphics.Color.blue(t.bandColor)))
        t.search?.let { s ->
            o.put("search", JSONObject()
                .put("x", s.x.toDouble())
                .put("w", s.w.toDouble())
                .put("text_px", s.textPx.toDouble())
                .put("label", s.label))
        }
        o.put("gear", JSONObject()
            .put("x", t.gear.x.toDouble())
            .put("w", t.gear.w.toDouble())
            .put("circle", t.gear.circle.toDouble()))
        return o.toString()
    }
}
