package com.mgba.emulator

/**
 * ポケモン手計算機（FEATURE 6）の純粋ロジック。Android 非依存で、ホストテスト対象。
 *
 * 計算式そのものは基盤（PokeCore.kt の [Gen3Formulas]、PokeGen2.kt の [Gen2Formulas]）を
 * 再利用し、ここでは「入力文字列の解釈」と「性別比セレクタ → 各世代の閾値」の対応付けだけを持つ。
 * 性別比の閾値の出典:
 * - 第3世代: [Gen3Formulas.isFemale] の注記（Smogon: ♀12.5%→30, 25%→63, 50%→126, 75%→190。
 *   ♀87.5% は同表の並びから 222）。オスのみは -1（バイト値が -1 以下になることは無く常にオス）、
 *   メスのみは 255（常にメス）。
 * - 第2世代: [Gen2Formulas.gender] の注記（「メスになる攻撃 DV の上限」: 7:1→1, 3:1→3,
 *   1:1→7, 1:3→11, メスのみ→15。1:7（♀87.5%）は同間隔から 13、オスのみは -1）。
 */

enum class PokeGender { MALE, FEMALE, GENDERLESS }

/** 性別比セレクタの選択肢。並びは画面表示順（♂:♀ の比）。 */
enum class GenderRatio(
    /** 第3世代: [Gen3Formulas.isFemale] へ渡す閾値。null = 性別不明。 */
    val gen3FemaleThreshold: Int?,
    /** 第2世代: [Gen2Formulas.gender] へ渡す上限値。null = 性別不明、-1 = オスのみ。 */
    val gen2MaxFemaleAttackDv: Int?,
) {
    RATIO_1_1(126, 7),       // ♀ 50%
    RATIO_1_3(190, 11),      // ♀ 75%
    RATIO_3_1(63, 3),        // ♀ 25%
    RATIO_1_7(222, 13),      // ♀ 87.5%
    RATIO_7_1(30, 1),        // ♀ 12.5%
    ALL_MALE(-1, -1),
    ALL_FEMALE(255, 15),
    GENDERLESS(null, null),
}

object PokeCalcLogic {

    /** 10進の範囲付き入力。空・非数・範囲外は null（呼び出し側がインラインエラーにする）。 */
    fun parseBounded(text: String, min: Int, max: Int): Int? {
        val v = text.trim().toIntOrNull() ?: return null
        return if (v in min..max) v else null
    }

    /** PID 入力: 16進（"0x" 接頭辞可、1〜8桁）。不正は null。 */
    fun parsePid(text: String): Int? {
        var t = text.trim()
        if (t.startsWith("0x") || t.startsWith("0X")) t = t.substring(2)
        if (t.isEmpty() || t.length > 8) return null
        val v = t.toLongOrNull(16) ?: return null
        return v.toInt()
    }

    /** 第3世代の性別: PID 最下位バイトと種族の性別比閾値で決まる。 */
    fun gen3Gender(pid: Int, ratio: GenderRatio): PokeGender {
        val th = ratio.gen3FemaleThreshold ?: return PokeGender.GENDERLESS
        return if (Gen3Formulas.isFemale(pid, th)) PokeGender.FEMALE else PokeGender.MALE
    }

    data class PidResult(
        val shinyValue: Int,
        val shinyKind: Gen3Formulas.ShinyKind,
        /** 性格インデックス（0..24）。名前は PokeData.natureName で引く。 */
        val nature: Int,
        /** 特性スロット（0 = 特性1, 1 = 特性2）。 */
        val abilitySlot: Int,
        val gender: PokeGender,
        /** 性別判定に使った PID 最下位バイト。 */
        val genderByte: Int,
    )

    /** (a) PID + TID + SID → 色違い（スター/スクエア区別）・性格・性別・特性スロット。 */
    fun calcPid(pid: Int, tid: Int, sid: Int, ratio: GenderRatio): PidResult = PidResult(
        shinyValue = Gen3Formulas.shinyValue(pid, tid, sid),
        shinyKind = Gen3Formulas.shinyKind(pid, tid, sid),
        nature = Gen3Formulas.natureOf(pid),
        abilitySlot = Gen3Formulas.abilitySlotOf(pid),
        gender = gen3Gender(pid, ratio),
        genderByte = pid and 0xFF,
    )

    /** (b) 第3世代: IV → めざめるパワー。 */
    fun hiddenPowerGen3(ivs: IvSet): HiddenPower = Gen3Formulas.hiddenPowerGen3(ivs)

    data class Gen2Result(
        /** 導出される HP DV。 */
        val hpDv: Int,
        val shiny: Boolean,
        val gender: PokeGender,
        /** アンノーンの文字（種族がアンノーンのとき意味を持つ）。 */
        val unownLetter: Char,
        val hiddenPower: HiddenPower,
    )

    /** (b) 第2世代: DV → めざめるパワー。(c) DV → 色違い・性別・アンノーン文字も同時に出す。 */
    fun calcGen2(dv: DvSet, ratio: GenderRatio): Gen2Result {
        val g = Gen2Formulas.gender(dv, ratio.gen2MaxFemaleAttackDv)
        return Gen2Result(
            hpDv = dv.hp,
            shiny = Gen2Formulas.isShiny(dv),
            gender = when (g) {
                Gen2Formulas.Gender.MALE -> PokeGender.MALE
                Gen2Formulas.Gender.FEMALE -> PokeGender.FEMALE
                null -> PokeGender.GENDERLESS
            },
            unownLetter = Gen2Formulas.unownLetter(dv),
            hiddenPower = Gen2Formulas.hiddenPower(dv),
        )
    }
}
