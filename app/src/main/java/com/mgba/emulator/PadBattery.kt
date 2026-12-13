package com.mgba.emulator

import android.app.Activity
import android.content.Context
import android.graphics.Color
import android.hardware.BatteryState
import android.os.Build
import android.view.Gravity
import android.view.InputDevice
import android.view.View
import android.widget.LinearLayout
import android.widget.TextView
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import java.util.WeakHashMap
import kotlin.math.roundToInt

/**
 * コントローラーの電池残量（InputDevice の BatteryState から取る）。
 *
 *   取れる条件がそろった機器だけが対象で、残量が分からない機器については
 *   何も出さない（100% や「不明」のような当て推量は表示しない）。
 *   条件：Android 12（API 31）以上で、ゲームパッド／ジョイスティックの
 *   入力機器（仮想でないもの）で、電池が存在し（isPresent）、容量が
 *   有効な数（NaN でない 0.0〜1.0）で返ること。
 *   公開 SDK には入力機器の電池変化を知らせる受け手が無いため、ポーリングは
 *   せず、メニューを開いたとき（と、メニュー表示中の機器の抜き差し時）に
 *   読み直すだけ。
 *   Switch 2 コントローラー（Sw2Pads）は InputDevice ではない（アプリ内の
 *   BLE 経由）ため、ここでは対象外。
 */
object PadBattery {
    /** 取れた残量 1 件分（機器名・パーセント・充電中か） */
    data class Reading(val name: String, val level: Int, val charging: Boolean)

    /** 容量（0.0〜1.0）→ パーセント。NaN や範囲外は「分からない」として null（Android 非依存・ホストテスト対象） */
    fun percentOf(capacity: Float): Int? =
        if (capacity.isNaN() || capacity < 0f || capacity > 1f) null
        else (capacity * 100f).roundToInt().coerceIn(0, 100)

    /** コントローラーらしい入力機器か（PadChecker.hasExternalPad と同じ判定） */
    private fun isController(dev: InputDevice?): Boolean {
        if (dev == null || dev.isVirtual) return false
        val s = dev.sources
        return (s and InputDevice.SOURCE_GAMEPAD) == InputDevice.SOURCE_GAMEPAD ||
            (s and InputDevice.SOURCE_JOYSTICK) == InputDevice.SOURCE_JOYSTICK
    }

    /** 1 台分の残量。取れなければ null（＝その機器については何も出さない） */
    private fun readingOf(dev: InputDevice): Reading? {
        if (Build.VERSION.SDK_INT < 31) return null
        val bs: BatteryState = runCatching { dev.batteryState }.getOrNull() ?: return null
        if (!runCatching { bs.isPresent }.getOrDefault(false)) return null
        val level = percentOf(runCatching { bs.capacity }.getOrDefault(Float.NaN)) ?: return null
        val status = runCatching { bs.status }.getOrDefault(BatteryState.STATUS_UNKNOWN)
        val charging = status == BatteryState.STATUS_CHARGING || status == BatteryState.STATUS_FULL
        return Reading(dev.name, level, charging)
    }

    /** つながっているコントローラーのうち、残量が取れるもの全部（機器の並び順のまま） */
    fun readings(): List<Reading> {
        if (Build.VERSION.SDK_INT < 31) return emptyList()
        return runCatching {
            InputDevice.getDeviceIds().toList().mapNotNull { id ->
                val dev = InputDevice.getDevice(id)
                if (isController(dev)) readingOf(dev!!) else null
            }
        }.getOrDefault(emptyList())
    }
}

/**
 * ゲーム中のメニューに出すコントローラー電池の一覧（本体の電池表示の下に重ねる）。
 * 行は「機器名＋ [BatteryView]」で、電池アイコンと数字の描画は本体用の
 * [BatteryView] をそのまま使う。残量が取れる機器が 1 つも無ければ丸ごと隠れる。
 */
class PadBatteryView(context: Context) : LinearLayout(context) {
    /** 今出している行数（0 なら表示自体をしない） */
    var rowCount = 0
        private set

    init {
        orientation = VERTICAL
        gravity = Gravity.END
        isFocusable = false
        isClickable = false
    }

    /** 残量を読み直して行を作り直す。読むのはこの呼び出しのときだけ（ポーリングなし） */
    fun refresh() {
        removeAllViews()
        val d = resources.displayMetrics.density
        val list = PadBattery.readings()
        for (r in list) {
            val row = LinearLayout(context).apply {
                orientation = HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL or Gravity.END
                contentDescription = context.getString(R.string.padbat_desc, r.name, r.level)
            }
            val name = TextView(context).apply {
                text = r.name
                setTextColor(Color.WHITE)
                setShadowLayer(3f, 1f, 1f, Color.BLACK)
                textSize = 12f
                maxWidth = (150 * d).toInt()
                maxLines = 1
                ellipsize = android.text.TextUtils.TruncateAt.END
            }
            row.addView(name)
            val batt = BatteryView(context)
            batt.setBattery(r.level, r.charging)
            // BatteryView 自身の読み上げは本体の電池の文言になるため消し、行側の説明（機器名つき）を使う
            batt.contentDescription = null
            row.addView(batt, LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT).apply {
                leftMargin = (4 * d).toInt()
            })
            addView(row, LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT).apply {
                topMargin = (4 * d).toInt()
            })
        }
        rowCount = list.size
    }
}

/**
 * [PadBatteryView] の出し入れの管理（BatteryIndicator と同じ形）。
 * ゲーム中のメニューが開いている間だけ出し、開くたびに読み直す。
 * メニュー表示中に機器が抜き差しされたときは [refreshIfShown] で合わせる
 * （どちらもイベント駆動で、定期ポーリングはしない）。
 * 登録されていない画面では全て何も起きない。
 */
object PadBatteryIndicator {
    private class Holder(val view: PadBatteryView) {
        var shown = false

        fun applyVisibility() {
            view.visibility = if (shown && view.rowCount > 0) View.VISIBLE else View.GONE
        }
    }

    private val holders = WeakHashMap<Activity, Holder>()

    /** 部品を作る。最初は隠れた状態で、メニューが開いたときに初めて読む */
    fun create(activity: AppCompatActivity): PadBatteryView {
        val view = PadBatteryView(activity)
        view.visibility = View.GONE
        holders[activity] = Holder(view)
        activity.lifecycle.addObserver(LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_DESTROY) holders.remove(activity)
        })
        return view
    }

    /** ゲーム中のメニューが開いたときに呼ぶ（読み直して、取れる機器があるときだけ出す） */
    fun menuShown(activity: Activity) {
        holders[activity]?.let {
            it.shown = true
            it.view.refresh()
            it.applyVisibility()
        }
    }

    /** ゲーム中のメニューが閉じたときに呼ぶ（隠す） */
    fun menuHidden(activity: Activity) {
        holders[activity]?.let {
            it.shown = false
            it.applyVisibility()
        }
    }

    /** メニュー表示中にコントローラーが抜き差しされたときに呼ぶ（開いているときだけ読み直す） */
    fun refreshIfShown(activity: Activity) {
        holders[activity]?.let {
            if (!it.shown) return
            it.view.refresh()
            it.applyVisibility()
        }
    }
}
