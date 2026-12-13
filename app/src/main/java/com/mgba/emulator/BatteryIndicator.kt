package com.mgba.emulator

import android.app.Activity
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.os.BatteryManager
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import com.google.android.material.appbar.MaterialToolbar
import java.util.WeakHashMap
import kotlin.math.max
import kotlin.math.min

/**
 * バッテリー残量の表示部品（全てのメニュー画面で共用する 1 つの部品）。
 *
 *   電池の輪郭＋残量で変わる詰め物の色＋パーセントの数字を、暗い半透明の丸い帯の上に描く。
 *   帯の色は棚の歯車やゲーム画面の重ね表示（scriptOverlay の 0x66000000）と同じ流儀で、
 *   明るい面でも暗い面でも読めるようにしてある。
 *   色の段階は [BatteryIndicator.levelColor] の 1 か所だけで決める（充電中＝緑、
 *   50% 以上＝白、20〜49%＝橙、20% 未満＝赤）。
 *   更新は ACTION_BATTERY_CHANGED の放送だけ（定期ポーリングはしない）。
 *   受け手の登録／解除は画面のライフサイクル（RESUME／PAUSE）に結び付けて対にする。
 *
 *   gated=true の画面（ゲーム画面）では、メニューが開いている間だけ出す。
 *   出し入れは [BatteryIndicator.menuShown] / [BatteryIndicator.menuHidden] と、
 *   メニューの外で開くダイアログ（ShellPicker・LogDialog）用の
 *   [BatteryIndicator.externalShown] / [BatteryIndicator.externalHidden] で数える。
 *   gated でない画面では常に表示で、この出し入れは無効（何も起きない）。
 */
class BatteryView(context: Context) : View(context) {
    private var level = -1
    private var charging = false

    private val d = resources.displayMetrics.density
    private val pillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0x8A000000.toInt(); style = Paint.Style.FILL }
    private val outlinePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.WHITE; style = Paint.Style.STROKE; strokeWidth = 1.4f * d
    }
    private val fillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
    private val tipPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.WHITE; style = Paint.Style.FILL }
    private val boltPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.WHITE; style = Paint.Style.FILL }
    private val textPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.WHITE
        textSize = 12.5f * resources.displayMetrics.scaledDensity
        typeface = android.graphics.Typeface.DEFAULT_BOLD
    }

    private val iconW = 25f * d   // 電池の胴の幅
    private val iconH = 13f * d   // 電池の胴の高さ
    private val tipW = 2.6f * d   // 端子の幅
    private val tipH = 6f * d
    private val padH = 8f * d     // 帯の左右の余白
    private val padV = 5f * d     // 帯の上下の余白
    private val gapBolt = 11f * d // 充電の雷を置く間（充電中だけ）
    private val gapText = 5f * d  // 電池と数字の間

    private fun percentText() = if (level in 0..100) "$level%" else "--%"

    /** 残量と充電の有無を受ける。変わったときだけ描き直す（大きさが変わる場合は測り直す） */
    fun setBattery(newLevel: Int, newCharging: Boolean) {
        if (newLevel == level && newCharging == charging) return
        val sizeChanged = (newCharging != charging) || (percentText() != (if (newLevel in 0..100) "$newLevel%" else "--%") && level == -1)
        level = newLevel
        charging = newCharging
        contentDescription = if (level in 0..100) context.getString(R.string.battery_desc, level) else null
        if (sizeChanged) requestLayout()
        invalidate()
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val textW = textPaint.measureText(percentText())
        val w = padH * 2 + iconW + tipW + (if (charging) gapBolt else gapText) + textW
        val h = maxOf(iconH, textPaint.fontMetrics.let { it.descent - it.ascent }) + padV * 2
        setMeasuredDimension(
            resolveSize(w.toInt(), widthMeasureSpec),
            resolveSize(h.toInt(), heightMeasureSpec)
        )
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val w = width.toFloat()
        val h = height.toFloat()
        // 帯（暗い半透明の丸）
        canvas.drawRoundRect(RectF(0f, 0f, w, h), h / 2f, h / 2f, pillPaint)
        // 電池の胴
        val bodyY = (h - iconH) / 2f
        val body = RectF(padH, bodyY, padH + iconW, bodyY + iconH)
        // 詰め物（残量の割合。色は BatteryIndicator.levelColor で一元化）
        if (level > 0) {
            val inset = 2f * d
            val inner = RectF(body.left + inset, body.top + inset, body.right - inset, body.bottom - inset)
            val fillW = inner.width() * (level.coerceIn(0, 100) / 100f)
            if (fillW > 0f) {
                fillPaint.color = BatteryIndicator.levelColor(level, charging)
                canvas.save()
                val clip = Path().apply { addRoundRect(inner, 1.5f * d, 1.5f * d, Path.Direction.CW) }
                canvas.clipPath(clip)
                canvas.drawRect(inner.left, inner.top, inner.left + fillW, inner.bottom, fillPaint)
                canvas.restore()
            }
        }
        // 輪郭と端子
        canvas.drawRoundRect(body, 3f * d, 3f * d, outlinePaint)
        val tipY = (h - tipH) / 2f
        canvas.drawRoundRect(RectF(body.right + 1f * d, tipY, body.right + 1f * d + tipW, tipY + tipH), 1f * d, 1f * d, tipPaint)
        var x = body.right + 1f * d + tipW
        // 充電中は雷の印
        if (charging) {
            val boltW = 7f * d
            val boltH = 11f * d
            val bx = x + (gapBolt - boltW) / 2f
            val by = (h - boltH) / 2f
            val bolt = Path().apply {
                moveTo(bx + boltW * 0.58f, by)
                lineTo(bx + boltW * 0.16f, by + boltH * 0.58f)
                lineTo(bx + boltW * 0.42f, by + boltH * 0.58f)
                lineTo(bx + boltW * 0.30f, by + boltH)
                lineTo(bx + boltW * 0.88f, by + boltH * 0.40f)
                lineTo(bx + boltW * 0.58f, by + boltH * 0.40f)
                close()
            }
            canvas.drawPath(bolt, boltPaint)
            x += gapBolt
        } else {
            x += gapText
        }
        // パーセントの数字
        val fm = textPaint.fontMetrics
        canvas.drawText(percentText(), x, h / 2f - (fm.ascent + fm.descent) / 2f, textPaint)
    }
}

object BatteryIndicator {
    /** 残量の段階 → 詰め物の色。全部の画面でこの 1 関数だけを使う */
    fun levelColor(level: Int, charging: Boolean): Int = when {
        charging -> 0xFF66BB6A.toInt()  // 充電中は緑
        level >= 50 -> Color.WHITE
        level >= 20 -> 0xFFFFB300.toInt() // 橙
        else -> 0xFFFF5252.toInt()        // 赤（残りわずか・不明も含む）
    }

    private class Holder(val view: BatteryView, val gated: Boolean) {
        var sessionOpen = false
        var external = 0
        var receiver: BroadcastReceiver? = null

        fun refreshVisibility() {
            view.visibility = if (!gated || sessionOpen || external > 0) View.VISIBLE else View.GONE
        }
    }

    private val holders = WeakHashMap<Activity, Holder>()

    /** 今の残量（% と充電中か）を貼り付けインテントから読む */
    private fun readBattery(context: Context): Pair<Int, Boolean> {
        val intent = runCatching {
            context.registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED))
        }.getOrNull() ?: return -1 to false
        val raw = intent.getIntExtra(BatteryManager.EXTRA_LEVEL, -1)
        val scale = intent.getIntExtra(BatteryManager.EXTRA_SCALE, 100)
        val level = if (raw >= 0 && scale > 0) raw * 100 / scale else -1
        val status = intent.getIntExtra(BatteryManager.EXTRA_STATUS, -1)
        val charging = status == BatteryManager.BATTERY_STATUS_CHARGING || status == BatteryManager.BATTERY_STATUS_FULL
        return level to charging
    }

    private fun applyIntent(view: BatteryView, intent: Intent?) {
        if (intent == null) return
        val raw = intent.getIntExtra(BatteryManager.EXTRA_LEVEL, -1)
        val scale = intent.getIntExtra(BatteryManager.EXTRA_SCALE, 100)
        val level = if (raw >= 0 && scale > 0) raw * 100 / scale else -1
        val status = intent.getIntExtra(BatteryManager.EXTRA_STATUS, -1)
        val charging = status == BatteryManager.BATTERY_STATUS_CHARGING || status == BatteryManager.BATTERY_STATUS_FULL
        view.setBattery(level, charging)
    }

    /**
     * 部品を作って、画面のライフサイクルに結び付ける。
     * RESUME で受け手登録＋即時読み直し、PAUSE で解除（必ず対になる）。
     * 最初の表示用に、作った時点で貼り付けインテントから 1 回読む。
     */
    fun create(activity: AppCompatActivity, gated: Boolean): BatteryView {
        val view = BatteryView(activity)
        view.isFocusable = false
        view.isClickable = false
        val holder = Holder(view, gated)
        holders[activity] = holder
        val (level, charging) = readBattery(activity)
        view.setBattery(level, charging)
        holder.refreshVisibility()
        activity.lifecycle.addObserver(LifecycleEventObserver { _, event ->
            when (event) {
                Lifecycle.Event.ON_RESUME -> {
                    if (holder.receiver == null) {
                        val r = object : BroadcastReceiver() {
                            override fun onReceive(c: Context, intent: Intent) = applyIntent(view, intent)
                        }
                        holder.receiver = r
                        runCatching {
                            ContextCompat.registerReceiver(activity, r, IntentFilter(Intent.ACTION_BATTERY_CHANGED), ContextCompat.RECEIVER_NOT_EXPORTED)
                        }
                    }
                    val (l, ch) = readBattery(activity)
                    view.setBattery(l, ch)
                }
                Lifecycle.Event.ON_PAUSE -> {
                    holder.receiver?.let { r -> runCatching { activity.unregisterReceiver(r) } }
                    holder.receiver = null
                }
                Lifecycle.Event.ON_DESTROY -> holders.remove(activity)
                else -> Unit
            }
        })
        return view
    }

    /** ツールバーの右端（メニューボタンの左）へ置く */
    fun inToolbar(activity: AppCompatActivity, toolbar: MaterialToolbar): BatteryView {
        val view = create(activity, gated = false)
        toolbar.addView(view, androidx.appcompat.widget.Toolbar.LayoutParams(
            ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT,
            Gravity.END or Gravity.CENTER_VERTICAL
        ))
        return view
    }

    /** 画面の隅へ重ねて置く（内容の FrameLayout の一番上）。タッチは受けないので下の画面へ通る */
    fun overlay(activity: AppCompatActivity, gravity: Int, marginDp: Int): BatteryView {
        val view = create(activity, gated = false)
        val parent = activity.findViewById<ViewGroup>(android.R.id.content) as? FrameLayout
        if (parent != null) {
            val m = (marginDp * activity.resources.displayMetrics.density).toInt()
            parent.addView(view, FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT, gravity
            ).apply { setMargins(m, m, m, m) })
        }
        return view
    }

    /**
     * 棚（ボックス／カートリッジメニュー）の歯車の左隣に置くための配置。
     * 歯車は棚の座標（960×600 基準）で (画面幅 − 78 − 右の安全余白, 12) に 60×60。
     * 高さは歯車の円と同じ 60 単位にし、上端も歯車にそろえる。右端は歯車の左端から
     * 10 単位（棚のタブの間隔）あける。拡大率と安全余白の取り方は棚自身
     * （BoxMenuView の u・safeInsetXPx、Godot 側 shelf.gd の _safe_insets）と全く同じ式で、
     * host（棚のビュー）から大きさと窓の余白を読むので、棚の歯車と必ず同じ場所に出る。
     */
    fun gearSideLayout(host: View): FrameLayout.LayoutParams {
        val w = host.width.coerceAtLeast(1)
        val h = host.height.coerceAtLeast(1)
        val u = maxOf(min(w / 960f, h / 600f), 0.1f)
        val vpW = w / u
        var insetR = 0f
        host.rootWindowInsets?.let { wi ->
            val compat = androidx.core.view.WindowInsetsCompat.toWindowInsetsCompat(wi, host)
            val bars = compat.getInsets(androidx.core.view.WindowInsetsCompat.Type.systemBars())
            val cut = compat.getInsets(androidx.core.view.WindowInsetsCompat.Type.displayCutout())
            insetR = min(max(bars.right, cut.right) / u, vpW * 0.2f)
        }
        return FrameLayout.LayoutParams(
            ViewGroup.LayoutParams.WRAP_CONTENT, (60f * u).toInt(), Gravity.TOP or Gravity.END
        ).apply {
            // 右端までの距離 ＝ 歯車の右余白 (18＋安全余白) ＋ 歯車 60 ＋ 間 10
            setMargins(0, (12f * u).toInt(), ((88f + insetR) * u).toInt(), 0)
        }
    }

    /** gated な画面で、メニューが開いたときに呼ぶ */
    fun menuShown(activity: Activity) {
        holders[activity]?.let { it.sessionOpen = true; it.refreshVisibility() }
    }

    /** gated な画面で、メニューが閉じたときに呼ぶ */
    fun menuHidden(activity: Activity) {
        holders[activity]?.let { it.sessionOpen = false; it.refreshVisibility() }
    }

    /** メニューの外で開くダイアログ（ShellPicker・LogDialog）の表示開始 */
    fun externalShown(activity: Activity) {
        holders[activity]?.let { it.external++; it.refreshVisibility() }
    }

    /** [externalShown] と対の終了 */
    fun externalHidden(activity: Activity) {
        holders[activity]?.let { if (it.external > 0) it.external--; it.refreshVisibility() }
    }
}
