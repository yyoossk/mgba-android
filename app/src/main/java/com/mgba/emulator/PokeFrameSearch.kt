package com.mgba.emulator

/**
 * 第3世代フレーム検索（機能3）と逆引き（機能5）の純粋ロジック（Android 非依存）。
 *
 * 生成そのものは [Gen3Generator] / [Gen3WildGenerator] に任せ、ここでは
 * 「範囲を走査して条件に合う進数を集める」ことだけを行う。計算式の再実装はしない。
 * 走査は呼び出し側のスレッドで同期実行する（画面側が裏スレッドへ逃がす）。
 * [shouldCancel] が true を返した時点で打ち切り、途中までの結果を返す。
 */
object PokeFrameSearch {

    const val DEFAULT_SPAN: Long = 100_000L
    const val MAX_SPAN: Long = 10_000_000L
    const val MAX_RESULTS: Int = 500

    /** 進数1件分のヒット。野生（H系）のときだけ [encounterSlot] / [level] が入る。 */
    data class FrameHit(
        val spread: Gen3Spread,
        val encounterSlot: Int? = null,
        val level: Int? = null,
    )

    /** 機能3の絞り込み条件。null / 空欄は「条件なし」。 */
    data class SearchConditions(
        val shinyOnly: Boolean = false,
        val tid: Int = 0,
        val sid: Int = 0,
        /** 性格（0..24）。null は全性格。 */
        val nature: Int? = null,
        /** 個体値の下限（HP, 攻撃, 防御, 素早さ, 特攻, 特防）。null の欄は条件なし。 */
        val minIvs: List<Int?> = List(6) { null },
    )

    data class Outcome(
        val hits: List<FrameHit>,
        /** 走査し終えた進数の数（打ち切り時は途中まで）。 */
        val scanned: Long,
        val cancelled: Boolean,
        /** 結果が [MAX_RESULTS] に達して打ち切ったか。 */
        val capped: Boolean,
    )

    fun isWild(method: Gen3Method): Boolean =
        method == Gen3Method.H_1 || method == Gen3Method.H_2 || method == Gen3Method.H_4

    fun matches(spread: Gen3Spread, cond: SearchConditions): Boolean {
        if (cond.shinyOnly && !spread.isShiny(cond.tid, cond.sid)) return false
        if (cond.nature != null && spread.nature != cond.nature) return false
        val ivs = spread.ivs.toList()
        for (i in 0 until 6) {
            val min = cond.minIvs.getOrNull(i) ?: continue
            if (ivs[i] < min) return false
        }
        return true
    }

    private fun generateOne(
        seed: Int, advance: Int, method: Gen3Method, wildConfig: WildConfig,
    ): FrameHit = if (isWild(method)) {
        val w = Gen3WildGenerator.generateWild(seed, advance, method, wildConfig)
        FrameHit(w.spread, w.encounterSlot, w.level)
    } else {
        FrameHit(Gen3Generator.generate(seed, advance, method))
    }

    /**
     * 機能3: [startAdvance] から [span] 進数の範囲を走査し、[cond] に合う進数を集める。
     * [onProgress] には (走査済み数, span) を定期的に渡す。
     */
    fun search(
        seed: Int,
        startAdvance: Long,
        span: Long,
        method: Gen3Method,
        cond: SearchConditions,
        wildConfig: WildConfig = WildConfig(),
        shouldCancel: () -> Boolean = { false },
        onProgress: ((Long, Long) -> Unit)? = null,
    ): Outcome = scan(seed, startAdvance, span, method, wildConfig, shouldCancel, onProgress) {
        matches(it, cond)
    }

    /**
     * 機能5: 性格と個体値（と任意でめざめるパワーのタイプ）が一致する進数を逆引きする。
     * 色違い判定はしない（TID/SID が無くても引ける）。
     */
    fun reverse(
        seed: Int,
        startAdvance: Long,
        span: Long,
        method: Gen3Method,
        nature: Int,
        ivs: IvSet,
        hiddenPowerType: Int? = null,
        wildConfig: WildConfig = WildConfig(),
        shouldCancel: () -> Boolean = { false },
        onProgress: ((Long, Long) -> Unit)? = null,
    ): Outcome = scan(seed, startAdvance, span, method, wildConfig, shouldCancel, onProgress) {
        it.nature == nature && it.ivs == ivs &&
            (hiddenPowerType == null || it.hiddenPower.typeIndex == hiddenPowerType)
    }

    private fun scan(
        seed: Int,
        startAdvance: Long,
        span: Long,
        method: Gen3Method,
        wildConfig: WildConfig,
        shouldCancel: () -> Boolean,
        onProgress: ((Long, Long) -> Unit)?,
        predicate: (Gen3Spread) -> Boolean,
    ): Outcome {
        require(span in 1..MAX_SPAN) { "span は 1..$MAX_SPAN" }
        require(startAdvance >= 0L) { "startAdvance は 0 以上" }
        val hits = ArrayList<FrameHit>()
        var scanned = 0L
        var cancelled = false
        var capped = false
        var adv = startAdvance
        val end = startAdvance + span
        while (adv < end) {
            // 進数は Int で表す設計（Gen3Spread.advance）。Long 側の範囲が Int を
            // 越えたら、そこから先は生成できないので走査を終える（toInt の
            // 折り返しで負の進数になり require で落ちるのを防ぐ）
            if (adv > Int.MAX_VALUE) break
            if (shouldCancel()) { cancelled = true; break }
            val hit = generateOne(seed, adv.toInt(), method, wildConfig)
            scanned++
            if (predicate(hit.spread)) {
                hits += hit
                if (hits.size >= MAX_RESULTS) { capped = true; break }
            }
            if (onProgress != null && scanned % 4096L == 0L) onProgress(scanned, span)
            adv++
        }
        onProgress?.invoke(scanned, span)
        return Outcome(hits, scanned, cancelled, capped)
    }

    // ---------- 入力の解釈（画面とテストで共通に使う） ----------

    /** 16進シード文字列（"0x" 接頭辞可、最大8桁）を Int へ。解釈できなければ null。 */
    fun parseSeed(text: String): Int? {
        var t = text.trim()
        if (t.startsWith("0x") || t.startsWith("0X")) t = t.substring(2)
        if (t.isEmpty() || t.length > 8) return null
        if (!t.all { it in '0'..'9' || it in 'a'..'f' || it in 'A'..'F' }) return null
        return t.toLongOrNull(16)?.toInt()
    }

    /** 0..65535 の10進数。解釈できなければ null。 */
    fun parseTrainerId(text: String): Int? =
        text.trim().toIntOrNull()?.takeIf { it in 0..65535 }

    /** 個体値欄: 空欄は null（条件なし）、0..31 はその値、それ以外は解釈不能として [INVALID_IV]。 */
    const val INVALID_IV: Int = -1
    fun parseIvField(text: String): Int? {
        val t = text.trim()
        if (t.isEmpty()) return null
        val v = t.toIntOrNull() ?: return INVALID_IV
        return if (v in 0..31) v else INVALID_IV
    }

    /** めざめるパワーのタイプ名（現在の表示言語用）。 */
    fun hiddenPowerTypeName(typeIndex: Int, japanese: Boolean): String =
        if (japanese) PokeTypes.HP_TYPE_NAMES_JP[typeIndex] else PokeTypes.HP_TYPE_NAMES_EN[typeIndex]
}
