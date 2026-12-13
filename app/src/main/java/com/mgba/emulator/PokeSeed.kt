package com.mgba.emulator

import android.app.Activity
import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF
import android.view.View
import java.util.WeakHashMap

/**
 * ポケモン第3世代の「今のシード」表示（重ね表示）。
 *
 *   設定 `pokeSeedOverlay`（既定オフ）がオンで、動いている ROM が対応する
 *   第3世代ポケモン（ルビー／サファイア／エメラルド／ファイアレッド／
 *   リーフグリーンの日・米版だけ）のときだけ、EmulatorActivity が
 *   [PokeSeedView] をゲーム画面の右上（入力表示の下）に重ね、
 *   約 150ms ごとに NativeLib.readMemory で乱数シード（32bit）を読み直して出す。
 *   エメラルド（初期シードは常に 0）と、電池切れのルビー／サファイア
 *   （初期シード 0x5A0）は、初期シードからの消費数（ADV）も併せて出す。
 *   消費数が上限を超える・見つからないときはシードだけ出す（誤った数は出さない）。
 *   対応表に無い版（欧州言語版など）では View 自体を作らない。
 *   ゲーム中のメニューやダイアログが開いている間は隠す
 *   （InputDisplay と対の呼び出し：[PokeSeedOverlay.menuShown] 等）。
 *
 *   シードのアドレスと初期シードの出典：
 *     Glitch City Wiki「Luck manipulation (Generation III)」のメモリ表
 *     https://glitchcity.wiki/wiki/Luck_manipulation_(Generation_III)
 *   ただしファイアレッド／リーフグリーン日本版はリビジョンでアドレスが分かれる
 *   （2026-12-13 実測。詳細は [PokeSeedTable] の FRLG_JP 付近の注記）。
 *   ゲームコード（ヘッダー 0xAC の 4 文字）の出典：
 *     mGBA 本体の gba-overrides.c（AXVJ/AXVE/AXPJ/AXPE/BPEJ/BPEE/BPRJ/BPRE/BPGJ/BPGE）、
 *     および gbhwdb のカートリッジ記録（AGB-BPEJ 等）。
 */

/** 対応表（Android 非依存の純粋データ。ホストテスト対象） */
object PokeSeedTable {
    /**
     * 対応する 1 版ぶん。
     * @param gameCode ヘッダー 0xAC のゲームコード（4 文字目が言語：J=日本、E=米国）
     * @param seedAddress 今のシード（32bit）のアドレス
     * @param initialSeed 初期シードが固定の版だけ（エメラルド=0、ルビー／サファイア電池切れ=0x5A0）。
     *   ファイアレッド／リーフグリーンは初期シードが固定でないので null（消費数は出さない）
     */
    data class Entry(
        val gameCode: String,
        val title: String,
        val region: String,
        val seedAddress: Long,
        val initialSeed: Long?
    )

    val ENTRIES: List<Entry> = listOf(
        // ルビー／サファイア（日・米でアドレスが違う。初期シード 0x5A0 は電池切れのとき）
        Entry("AXVJ", "Ruby", "JP", 0x03004748L, 0x5A0L),
        Entry("AXVE", "Ruby", "US", 0x03004818L, 0x5A0L),
        Entry("AXPJ", "Sapphire", "JP", 0x03004748L, 0x5A0L),
        Entry("AXPE", "Sapphire", "US", 0x03004818L, 0x5A0L),
        // エメラルド（初期シードは常に 0）
        Entry("BPEJ", "Emerald", "JP", 0x03005AE0L, 0L),
        Entry("BPEE", "Emerald", "US", 0x03005D80L, 0L),
        // ファイアレッド／リーフグリーン（初期シードは固定でないので消費数は出さない）
        // 日本版の seedAddress はリビジョン 0 の値で、実際に使うアドレスは必ず
        // [addressFor]（リビジョン対応）で決めること（下記の実測注記を参照）。
        Entry("BPRJ", "FireRed", "JP", 0x03005040L, null),
        Entry("BPRE", "FireRed", "US", 0x03005000L, null),
        Entry("BPGJ", "LeafGreen", "JP", 0x03005040L, null),
        Entry("BPGE", "LeafGreen", "US", 0x03005000L, null)
    )

    private val byCode: Map<String, Entry> = ENTRIES.associateBy { it.gameCode }

    /**
     * ファイアレッド／リーフグリーン日本版（BPRJ／BPGJ）のシードアドレスは
     * ROM リビジョン（ヘッダー 0xBC）で分かれる（2026-12-13 実測、
     * ~/workspace/.mgba-poke/verify-frlgjp/RESULTS.md）：
     * リビジョン 0（v1.0）→ 0x03005040、リビジョン 1（v1.1）→ 0x03004FA0。
     * もう一方のアドレスは常時 0 で、±0x100 走査でも候補はこの 1 つだけだった。
     * ルビー／サファイア日本版は v1.0／v1.1 とも 0x03004748 で不変（実測済み）なので、
     * リビジョンで分かれるのはこの 2 コードだけ。
     */
    val FRLG_JP_CODES: Set<String> = setOf("BPRJ", "BPGJ")
    const val FRLG_JP_SEED_REV0: Long = 0x03005040L
    const val FRLG_JP_SEED_REV1: Long = 0x03004FA0L

    /**
     * ゲームコードから対応表を引く。表に無いコード（欧州言語版・ほかのソフト）は null。
     * ほかの版のアドレスへフォールバックすることは絶対にしない。
     * 注意：BPRJ／BPGJ の Entry.seedAddress はリビジョン 0 の値であり、
     * アドレスとして使うときは必ず [addressFor]（リビジョン対応）を通すこと。
     */
    fun forGameCode(gameCode: String): Entry? = byCode[gameCode.trim().uppercase()]

    /**
     * ゲームコード＋ROM リビジョン → 今のシードのアドレス（リビジョン対応の正規 API）。
     * BPRJ／BPGJ はリビジョン 0 → 0x03005040、1 → 0x03004FA0、
     * それ以外（null を含む）は積極同定できないので null（シードを出さない）。
     * それ以外のコードではリビジョンは無視され、従来の対応表がそのまま適用される。
     * 対応しないコードは null（フォールバックなし）。ハブ画面などからも使う公開 API。
     */
    fun addressFor(gameCode: String, revision: Int?): Long? {
        val code = gameCode.trim().uppercase()
        if (code in FRLG_JP_CODES) {
            return when (revision) {
                0 -> FRLG_JP_SEED_REV0
                1 -> FRLG_JP_SEED_REV1
                else -> null
            }
        }
        return forGameCode(code)?.seedAddress
    }

    /**
     * リビジョン無しの旧 API。BPRJ／BPGJ はリビジョンが分からなければ
     * アドレスを積極同定できないため null を返す（誤ったアドレスを出さない）。
     * 実動経路（重ね表示・ハブ）は全て [addressFor]（リビジョン対応）を使うこと。
     */
    fun addressFor(gameCode: String): Long? = addressFor(gameCode, null)

    /**
     * ゲームコード → 固定の初期シード。エメラルド（常に 0）とルビー／サファイア
     * （電池切れのとき 0x5A0）だけ値があり、ファイアレッド／リーフグリーンと
     * 対応しないコードは null（消費数を出さない）。
     */
    fun initialSeedFor(gameCode: String): Int? = forGameCode(gameCode)?.initialSeed?.toInt()

    /** 消費数（初期シードから何回進んだか）。初期シードが固定でない版・見つからないときは null */
    fun advancesFor(gameCode: String, currentSeed: Long): Long? {
        val init = initialSeedFor(gameCode) ?: return null
        return Lcrng.advancesBetween(init.toLong() and 0xFFFFFFFFL, currentSeed)
    }
}

/**
 * 第3世代の線形合同乱数と、消費数（初期シードから何回進んだか）の計算の公開 API。
 * 計算の実体は共有コアの [LcRng]（PokeCore.kt）に一本化されている（W9 最終監査で重複を解消）。
 * ここでは Long のシードを受ける従来の公開 API と表示文字列だけを保ち、計算は全て [LcRng] に委譲する。
 */
object Lcrng {
    const val MULT = LcRng.MULT
    const val INC = LcRng.ADD
    private const val MASK = 0xFFFFFFFFL

    /** 消費数として数える上限。これを超える・見つからないときは消費数を出さない */
    const val MAX_ADVANCES = 100_000_000L

    /** 乗数の逆元（mod 2^32）。コアの [LcRng.INV_MULT] と同一の値 */
    val INV_MULT: Long = LcRng.INV_MULT

    /** 1 回進める */
    fun next(seed: Long): Long = LcRng.next(seed.toInt()).toLong() and MASK

    /** 1 回戻す（逆元を使う） */
    fun prev(seed: Long): Long = LcRng.prev(seed.toInt()).toLong() and MASK

    /**
     * initial から current まで何回進んだか（0 以上 [maxAdvances] 以下）を返す。
     * 見つからなければ null（誤った数を出さないため）。実体は [LcRng.countAdvances]。
     */
    fun advancesBetween(initial: Long, current: Long, maxAdvances: Long = MAX_ADVANCES): Long? =
        LcRng.countAdvances(initial.toInt(), current.toInt(), maxAdvances)

    /** メモリから読んだ 4 バイト（リトルエンディアン）をシードにする。長さが足りなければ null */
    fun seedFromBytes(bytes: ByteArray?): Long? {
        if (bytes == null || bytes.size < 4) return null
        return PokeBytes.u32le(bytes, 0)
    }

    /** 表示文字列：「SEED 1234ABCD」、消費数が分かるときは「SEED 1234ABCD  ADV 123456」 */
    fun displayText(seed: Long, advances: Long?): String {
        val base = "SEED " + (seed and MASK).toString(16).uppercase().padStart(8, '0')
        return if (advances != null) "$base  ADV $advances" else base
    }
}

class PokeSeedView(context: Context) : View(context) {
    private var text = ""

    private val d = resources.displayMetrics.density
    private val pillH = 20f * d
    private val padX = 8f * d

    private val bgPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0x66000000; style = Paint.Style.FILL }
    private val strokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = 0x8CFFFFFF.toInt(); style = Paint.Style.STROKE; strokeWidth = 1f * d
    }
    private val textPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = 0xF2FFFFFF.toInt()
        textSize = 10.5f * resources.displayMetrics.scaledDensity
        typeface = android.graphics.Typeface.MONOSPACE
        textAlign = Paint.Align.CENTER
    }

    init {
        isFocusable = false
        isClickable = false
        importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO
    }

    /** 表示文字列を受ける。変わったときだけ作り直す */
    fun setDisplay(newText: String) {
        if (newText == text) return
        text = newText
        requestLayout()
        invalidate()
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val w = if (text.isEmpty()) 0f else textPaint.measureText(text) + padX * 2
        setMeasuredDimension(
            resolveSize(w.toInt(), widthMeasureSpec),
            resolveSize(pillH.toInt(), heightMeasureSpec)
        )
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        if (text.isEmpty()) return
        val rect = RectF(0f, 0f, width.toFloat(), pillH)
        canvas.drawRoundRect(rect, pillH / 2f, pillH / 2f, bgPaint)
        canvas.drawRoundRect(rect, pillH / 2f, pillH / 2f, strokePaint)
        val fm = textPaint.fontMetrics
        val baseline = pillH / 2f - (fm.ascent + fm.descent) / 2f
        canvas.drawText(text, width / 2f, baseline, textPaint)
    }
}

/**
 * シード表示の出し入れの管理（InputDisplay と同じ形）。
 * メニューが開いている間と、メニューの外で開くダイアログの表示中は隠す。
 * 登録されていない画面では全て何も起きない。
 */
object PokeSeedOverlay {
    private class Holder(val view: PokeSeedView) {
        var menuOpen = false
        var external = 0

        fun refreshVisibility() {
            view.visibility = if (!menuOpen && external == 0) View.VISIBLE else View.GONE
        }
    }

    private val holders = WeakHashMap<Activity, Holder>()

    fun register(activity: Activity, view: PokeSeedView) {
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
