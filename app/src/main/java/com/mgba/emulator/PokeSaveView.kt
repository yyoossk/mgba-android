package com.mgba.emulator

import java.util.Locale

/**
 * セーブビューア（FEATURE 1）の表示モデル。Android 非依存の純粋ロジック。
 *
 * 文言は画面側がリソースから読んで [PokeViewLabels] で渡す。
 * 種族名・性格名・めざめるパワーのタイプ名だけは「セーブの言語」で引く
 * （日本語セーブなら日本語名、海外セーブなら英語名。PokeData / PokeTypes の表を使う）。
 *
 * チェックサム不一致の記録は復号値を一切出さず、確認できない旨の印だけを返す
 * （壊れた値を本物のデータとして見せないため）。
 * 愛称と手持ちレベルは記録チェックサム（復号48B のみ対象）の外にあるため、
 * 所属セクションのチェックサムも門番にする（トレーナー情報側の
 * trainerChecksumOk と同じ流儀）。
 */
data class PokeViewLabels(
    /** チェックサム不一致の記録に出す印（例「データを確認できません」） */
    val unverified: String,
    /** 色違い（スター）の表示ラベル */
    val shinyStar: String,
    /** 色違い（スクエア）の表示ラベル */
    val shinySquare: String,
    /** レベルの書式（%1$d） */
    val levelFormat: String,
    /** 性格の書式（%1$s = 性格名） */
    val natureFormat: String,
    /** 個体値の書式（%1$d..%6$d = HP, 攻撃, 防御, 素早さ, 特攻, 特防） */
    val ivsFormat: String,
    /** 努力値の書式（%1$d..%6$d = 個体値と同じ並び） */
    val evsFormat: String,
    /** めざめるパワーの書式（%1$s = タイプ名, %2$d = 威力） */
    val hiddenPowerFormat: String,
    /** PID の書式（%1$s = 16進8桁） */
    val pidFormat: String,
)

object PokeSaveRows {

    /**
     * 1匹分の表示テキスト（複数行）。空きスロットは null。
     * [level] は手持ち形式にだけある値で、ボックス記録では null（その場合はレベルを出さない）。
     * 記録チェックサム不一致、または所属セクションのチェックサム不一致
     * （愛称・レベルは記録チェックサムの対象外のため）なら
     * [PokeViewLabels.unverified] だけを返す。
     */
    fun monText(mon: Gen3Pokemon, japanese: Boolean, labels: PokeViewLabels, level: Int?): String? {
        if (mon.isEmpty) return null
        if (!mon.checksumValid || !mon.sectionChecksumOk) return labels.unverified

        val species = mon.speciesName(japanese)
        val head = StringBuilder(species)
        if (mon.nickname.isNotBlank() && mon.nickname != species) {
            head.append(" (").append(mon.nickname).append(")")
        }
        if (level != null) {
            head.append("  ").append(String.format(Locale.US, labels.levelFormat, level))
        }
        when (mon.shinyKind()) {
            Gen3Formulas.ShinyKind.STAR -> head.append("  ").append(labels.shinyStar)
            Gen3Formulas.ShinyKind.SQUARE -> head.append("  ").append(labels.shinySquare)
            Gen3Formulas.ShinyKind.NONE -> Unit
        }

        val ivs = mon.ivs
        val evs = mon.evs
        val hp = mon.hiddenPower
        val hpType = if (japanese) hp.typeNameJp else hp.typeNameEn
        return listOf(
            head.toString(),
            String.format(Locale.US, labels.natureFormat, PokeData.natureName(mon.nature, japanese)),
            String.format(
                Locale.US, labels.ivsFormat,
                ivs.hp, ivs.atk, ivs.def, ivs.spe, ivs.spa, ivs.spd,
            ),
            String.format(
                Locale.US, labels.evsFormat,
                evs.hp, evs.atk, evs.def, evs.spe, evs.spa, evs.spd,
            ),
            String.format(Locale.US, labels.hiddenPowerFormat, hpType, hp.power),
            String.format(Locale.US, labels.pidFormat, "%08X".format(mon.pid.toLong() and 0xFFFFFFFFL)),
        ).joinToString("\n")
    }

    /** 手持ち全員分（空きは除く）。手持ち形式のレベルを使う */
    fun partyTexts(save: Sav3Save, labels: PokeViewLabels): List<String> {
        val jp = save.trainer.isJapanese
        return save.party.mapNotNull { monText(it, jp, labels, it.partyLevel) }
    }

    /** ボックス [box]（0始まり）の30枠分（空きは除く）。ボックス記録にレベルは無いので出さない */
    fun boxTexts(save: Sav3Save, box: Int, labels: PokeViewLabels): List<String> {
        val jp = save.trainer.isJapanese
        val slots = save.boxes.getOrNull(box) ?: return emptyList()
        return slots.mapNotNull { monText(it, jp, labels, null) }
    }
}
