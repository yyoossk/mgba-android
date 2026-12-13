package com.mgba.emulator

import android.app.Activity
import android.content.Context
import android.content.SharedPreferences
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF
import android.view.View
import java.util.WeakHashMap

/**
 * 第 1 世代「バグ技支援」F1：メモリウォッチ表示（重ね表示）。
 *
 *   設定 `pokeGen1WatchOverlay`（既定オフ。共通設定＋ゲームごと設定）がオンで、
 *   動いている ROM が [PokeGen1Detect] で第 1 世代ポケモンと積極同定でき、
 *   F1_WATCH が使えるときだけ、EmulatorActivity が [PokeGen1WatchView] を
 *   ゲーム画面の右上（シード表示の下）に重ね、約 180ms ごとに
 *   NativeLib.readMemory でピン留めしたアドレスを読み直して出す。
 *   同定できない ROM では View 自体を作らず、メモリ読み出しも一切しない。
 *   ゲーム中のメニューやダイアログが開いている間は隠す
 *   （PokeSeedOverlay と対の呼び出し：[PokeGen1WatchOverlay.menuShown] 等）。
 *
 *   ピンはゲームごとに保存する（SharedPreferences のキー [PokeGen1WatchPins.PREF_KEY]）。
 *   ユーザーが作るピンはアドレス（GB 16 ビット）・名前・大きさ（1 か 2 バイト）・
 *   形式（16 進／10 進）。プリセット追加で作るピンは [PokeGen1Data] の
 *   レイアウトの watchPresets の大きさ・形式（所持金の BCD 3 バイト等）をそのまま持つ。
 */

/** ウォッチピンの表示形式。HEX／DECIMAL はユーザーが選べる形式、残りはプリセット専用 */
enum class Gen1WatchPinFormat { HEX, DECIMAL, MONEY_BCD3, BADGES_BITFIELD8 }

/** ウォッチピン 1 件 */
data class Gen1WatchPin(
    val address: Int,
    val name: String,
    val sizeBytes: Int,
    val format: Gen1WatchPinFormat
) {
    /** ユーザーが作るピンの検証（1 か 2 バイト、0xFFFF を越えない） */
    fun isValidUserPin(): Boolean =
        address in 0..0xFFFF && (sizeBytes == 1 || sizeBytes == 2) &&
            address + sizeBytes - 1 <= 0xFFFF && name.isNotBlank()

    /** 保存・表示に使えるピンの検証（プリセットの 3 バイト BCD も許す） */
    fun isValid(): Boolean =
        address in 0..0xFFFF && name.isNotBlank() &&
            address + sizeBytes - 1 <= 0xFFFF &&
            when (format) {
                Gen1WatchPinFormat.MONEY_BCD3 -> sizeBytes == 3
                Gen1WatchPinFormat.BADGES_BITFIELD8 -> sizeBytes == 1
                else -> sizeBytes == 1 || sizeBytes == 2
            }
}

/** ピンの保存形式と値の整形（純粋ロジック。ホストテスト対象） */
object PokeGen1WatchPins {

    /** ゲームごとの設定にピンを保存するキー */
    const val PREF_KEY = "gen1WatchPins"

    /** プリセット（PokeGen1Data の watchPresets）→ ピン。表示名は呼び出し側が言語に合わせて渡す */
    fun fromPreset(preset: Gen1WatchPreset, displayName: String): Gen1WatchPin = Gen1WatchPin(
        address = preset.address,
        name = displayName,
        sizeBytes = preset.sizeBytes,
        format = when (preset.format) {
            Gen1WatchFormat.COUNT_U8, Gen1WatchFormat.U8 -> Gen1WatchPinFormat.DECIMAL
            Gen1WatchFormat.MONEY_BCD3 -> Gen1WatchPinFormat.MONEY_BCD3
            Gen1WatchFormat.BADGES_BITFIELD8 -> Gen1WatchPinFormat.BADGES_BITFIELD8
        }
    )

    // 保存形式：1 行 1 ピン。"ADDR;SIZE;FORMAT;名前"（ADDR は 16 進 4 桁）。
    // 名前の中の '\\'・';'・改行はエスケープする。
    private fun escapeName(name: String): String {
        val sb = StringBuilder()
        for (c in name) {
            when (c) {
                '\\' -> sb.append("\\\\")
                ';' -> sb.append("\\;")
                '\n' -> sb.append("\\n")
                '\r' -> Unit
                else -> sb.append(c)
            }
        }
        return sb.toString()
    }

    private fun unescapeName(text: String): String {
        val sb = StringBuilder()
        var i = 0
        while (i < text.length) {
            val c = text[i]
            if (c == '\\' && i + 1 < text.length) {
                when (text[i + 1]) {
                    '\\' -> sb.append('\\')
                    ';' -> sb.append(';')
                    'n' -> sb.append('\n')
                    else -> sb.append(text[i + 1])
                }
                i += 2
            } else {
                sb.append(c)
                i++
            }
        }
        return sb.toString()
    }

    /** ピン一覧 → 保存文字列。使えないピンは保存しない */
    fun encode(pins: List<Gen1WatchPin>): String =
        pins.filter { it.isValid() }.joinToString("\n") { pin ->
            String.format(java.util.Locale.US, "%04X;%d;%s;%s", pin.address, pin.sizeBytes, pin.format.name, escapeName(pin.name))
        }

    /** 保存文字列 → ピン一覧。壊れた行は飛ばす（推測で埋めない） */
    fun decode(text: String?): List<Gen1WatchPin> {
        if (text.isNullOrEmpty()) return emptyList()
        val out = ArrayList<Gen1WatchPin>()
        for (line in text.split('\n')) {
            if (line.isEmpty()) continue
            // 名前側にエスケープされた ';' があり得るので、先頭 3 区切りだけを分ける
            val parts = splitEscaped(line)
            if (parts.size != 4) continue
            val address = parts[0].toIntOrNull(16) ?: continue
            val size = parts[1].toIntOrNull() ?: continue
            val format = runCatching { Gen1WatchPinFormat.valueOf(parts[2]) }.getOrNull() ?: continue
            val pin = Gen1WatchPin(address, unescapeName(parts[3]), size, format)
            if (pin.isValid()) out += pin
        }
        return out
    }

    private fun splitEscaped(line: String): List<String> {
        val parts = ArrayList<String>()
        val cur = StringBuilder()
        var i = 0
        var splits = 0
        while (i < line.length) {
            val c = line[i]
            if (c == '\\' && i + 1 < line.length && splits >= 3) {
                // 名前区画ではエスケープをそのまま残す（unescapeName で解く）
                cur.append(c).append(line[i + 1])
                i += 2
            } else if (c == ';' && splits < 3) {
                parts += cur.toString()
                cur.setLength(0)
                splits++
                i++
            } else {
                cur.append(c)
                i++
            }
        }
        parts += cur.toString()
        return parts
    }

    /** ゲームごとの設定からピンを読む */
    fun load(prefs: SharedPreferences): List<Gen1WatchPin> =
        decode(runCatching { prefs.getString(PREF_KEY, null) }.getOrNull())

    /** ゲームごとの設定へピンを保存する */
    fun save(prefs: SharedPreferences, pins: List<Gen1WatchPin>) {
        prefs.edit().putString(PREF_KEY, encode(pins)).apply()
    }

    /** 読み取ったバイト列（リトルエンディアン）→ 値。長さが足りなければ null */
    fun valueFromBytes(pin: Gen1WatchPin, bytes: ByteArray?): Int? {
        if (bytes == null || bytes.size < pin.sizeBytes) return null
        var v = 0
        for (i in pin.sizeBytes - 1 downTo 0) v = (v shl 8) or (bytes[i].toInt() and 0xFF)
        return v
    }

    /**
     * ピンの表示値。整形できないデータ（BCD の桁が 10 以上など）は null
     * （誤った数を出さないため。呼び出し側は「—」を出す）。
     */
    fun formatValue(pin: Gen1WatchPin, bytes: ByteArray?): String? {
        if (bytes == null || bytes.size < pin.sizeBytes) return null
        return when (pin.format) {
            Gen1WatchPinFormat.HEX -> {
                val v = valueFromBytes(pin, bytes) ?: return null
                "$" + v.toString(16).uppercase().padStart(pin.sizeBytes * 2, '0')
            }
            Gen1WatchPinFormat.DECIMAL -> valueFromBytes(pin, bytes)?.toString()
            Gen1WatchPinFormat.MONEY_BCD3 -> {
                // packed BCD：各バイトが 10 進 2 桁（レイアウト文書 §0）
                var v = 0
                for (i in 0 until pin.sizeBytes) {
                    val b = bytes[i].toInt() and 0xFF
                    val hi = b shr 4
                    val lo = b and 0x0F
                    if (hi > 9 || lo > 9) return null
                    v = v * 100 + hi * 10 + lo
                }
                v.toString()
            }
            Gen1WatchPinFormat.BADGES_BITFIELD8 -> {
                // バッヂのビットフィールド：立っているビットの数＝バッヂの数
                val b = bytes[0].toInt() and 0xFF
                Integer.bitCount(b).toString()
            }
        }
    }

    /** 1 行分の表示：「名前: 値」。読めない・整形できないときは「名前: —」 */
    fun displayLine(pin: Gen1WatchPin, bytes: ByteArray?): String =
        pin.name + ": " + (formatValue(pin, bytes) ?: "—")
}

/** ウォッチ表示の View（複数行のピル。PokeSeedView と同じ見た目） */
class PokeGen1WatchView(context: Context) : View(context) {
    private var lines: List<String> = emptyList()

    private val d = resources.displayMetrics.density
    private val padX = 8f * d
    private val padY = 5f * d

    private val bgPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0x66000000; style = Paint.Style.FILL }
    private val strokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = 0x8CFFFFFF.toInt(); style = Paint.Style.STROKE; strokeWidth = 1f * d
    }
    private val textPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = 0xF2FFFFFF.toInt()
        textSize = 10.5f * resources.displayMetrics.scaledDensity
        typeface = android.graphics.Typeface.MONOSPACE
        textAlign = Paint.Align.LEFT
    }
    private val lineH: Float get() {
        val fm = textPaint.fontMetrics
        return fm.descent - fm.ascent
    }

    init {
        isFocusable = false
        isClickable = false
        importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO
    }

    /** 表示行を受ける。変わったときだけ作り直す */
    fun setLines(newLines: List<String>) {
        if (newLines == lines) return
        lines = newLines
        requestLayout()
        invalidate()
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        if (lines.isEmpty()) {
            setMeasuredDimension(0, 0)
            return
        }
        val w = lines.maxOf { textPaint.measureText(it) } + padX * 2
        val h = lineH * lines.size + padY * 2
        setMeasuredDimension(
            resolveSize(w.toInt(), widthMeasureSpec),
            resolveSize(h.toInt(), heightMeasureSpec)
        )
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        if (lines.isEmpty()) return
        val rect = RectF(0f, 0f, width.toFloat(), height.toFloat())
        val r = 10f * d
        canvas.drawRoundRect(rect, r, r, bgPaint)
        canvas.drawRoundRect(rect, r, r, strokePaint)
        val fm = textPaint.fontMetrics
        var baseline = padY - fm.ascent
        for (line in lines) {
            canvas.drawText(line, padX, baseline, textPaint)
            baseline += lineH
        }
    }
}

/**
 * ウォッチ表示の出し入れの管理（PokeSeedOverlay と同じ形）。
 * メニューが開いている間と、メニューの外で開くダイアログの表示中は隠す。
 * 登録されていない画面では全て何も起きない。
 */
object PokeGen1WatchOverlay {
    private class Holder(val view: PokeGen1WatchView) {
        var menuOpen = false
        var external = 0

        fun refreshVisibility() {
            view.visibility = if (!menuOpen && external == 0) View.VISIBLE else View.GONE
        }
    }

    private val holders = WeakHashMap<Activity, Holder>()

    fun register(activity: Activity, view: PokeGen1WatchView) {
        holders[activity] = Holder(view)
        (activity as? androidx.lifecycle.LifecycleOwner)?.lifecycle?.addObserver(
            androidx.lifecycle.LifecycleEventObserver { _, event ->
                if (event == androidx.lifecycle.Lifecycle.Event.ON_DESTROY) holders.remove(activity)
            }
        )
    }

    fun unregister(activity: Activity) {
        holders.remove(activity)
    }

    /** ゲーム中のメニューが開いたときに呼ぶ（隠す） */
    fun menuShown(activity: Activity) {
        holders[activity]?.let { it.menuOpen = true; it.refreshVisibility() }
    }

    /** ゲーム中のメニューが閉じたときに呼ぶ（出す） */
    fun menuHidden(activity: Activity) {
        holders[activity]?.let { it.menuOpen = false; it.refreshVisibility() }
    }

    /** メニューの外で開くダイアログの表示開始（隠す） */
    fun externalShown(activity: Activity) {
        holders[activity]?.let { it.external++; it.refreshVisibility() }
    }

    /** [externalShown] と対の終了 */
    fun externalHidden(activity: Activity) {
        holders[activity]?.let { if (it.external > 0) it.external--; it.refreshVisibility() }
    }
}
