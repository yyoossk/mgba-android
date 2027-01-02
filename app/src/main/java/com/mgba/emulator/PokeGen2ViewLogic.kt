package com.mgba.emulator

/**
 * 第2世代セーブ DV ビューア（FEATURE 7）の純粋ロジック。Android 非依存で、ホストテスト対象。
 * セーブの解析は基盤の [Gen2SaveParser]（US レイアウト専用）に任せ、ここでは
 * 「試す版の順序」と「表示行への変換」だけを持つ。セーブへは一切書かない。
 *
 * 性別は表示しない: 第2世代の性別は種族ごとの性別比（攻撃 DV の上限）が必要だが、
 * 本ライブラリには検証済みの種族別性別比表が無いため、推測で表示しない
 * （[Gen2Formulas.gender] の注記どおり、比の表は基盤にも埋め込まれていない）。
 */
object PokeGen2ViewLogic {

    /**
     * 試す版の順序。ROM ヘッダーのタイトル（0x134〜、例 "POKEMON CRYS"）で判別できる場合は
     * その版を先にし、判別できない場合は金銀 → クリスタルの順に試す。
     * 注意: [Gen2SaveParser] は版ごとにチェックサムとリスト構造を検証するため、
     * 変種と合わない 32KiB のセーブは最初の候補で Invalid になり、次の候補が試される。
     * 64KiB はどちらの版でも JapaneseRefused になる。
     */
    fun versionsToTry(romTitle: String?): List<Gen2Version> {
        val t = romTitle?.uppercase().orEmpty()
        return when {
            t.contains("CRYS") -> listOf(Gen2Version.CRYSTAL, Gen2Version.GOLD_SILVER)
            t.contains("GOLD") || t.contains("SILV") ->
                listOf(Gen2Version.GOLD_SILVER, Gen2Version.CRYSTAL)
            else -> listOf(Gen2Version.GOLD_SILVER, Gen2Version.CRYSTAL)
        }
    }

    /** 実行中ゲームのコードから変種を決める。対応外コードは null（ビューアは開かない）。 */
    fun variantForGameCode(gameCode: String?): Gen2Variant? = Gen2Variant.forGameCode(gameCode)

    /**
     * 変種を指定して解析する（ビューアの正規経路）。
     * 変種と合わないセーブは他変種へ落とさず、そのまま失敗として返す。
     */
    fun parseForVariant(bytes: ByteArray, variant: Gen2Variant): Gen2SaveResult =
        Gen2SaveParser.parse(bytes, variant)

    /**
     * [versionsToTry] の順に解析する。Success が出たらそれを返す。
     * JapaneseRefused は版によらず確定なので即座に返す。
     * どれも成功しなければ最初の Invalid を返す。
     */
    fun parseInOrder(bytes: ByteArray, versions: List<Gen2Version>): Gen2SaveResult {
        var firstInvalid: Gen2SaveResult.Invalid? = null
        for (v in versions) {
            when (val r = Gen2SaveParser.parse(bytes, v)) {
                is Gen2SaveResult.Success -> return r
                is Gen2SaveResult.JapaneseRefused -> return r
                is Gen2SaveResult.Invalid -> if (firstInvalid == null) firstInvalid = r
            }
        }
        return firstInvalid ?: Gen2SaveResult.Invalid("解析できる版がありません")
    }

    /** 表示用の1匹分。種族名は呼び出し側が PokeData.speciesNameByNational(species, 日本語か) で引く。 */
    data class MonRow(
        /** 全国図鑑番号（第2世代はそのまま 1..251）。 */
        val species: Int,
        val nickname: String,
        val level: Int,
        val hpDv: Int,
        val atkDv: Int,
        val defDv: Int,
        val speDv: Int,
        val spcDv: Int,
        val shiny: Boolean,
        val hiddenPower: HiddenPower,
    )

    fun row(mon: Gen2Pokemon): MonRow = MonRow(
        species = mon.species,
        nickname = mon.nickname,
        level = mon.level,
        hpDv = mon.dvs.hp,
        atkDv = mon.dvs.atk,
        defDv = mon.dvs.def,
        speDv = mon.dvs.spe,
        spcDv = mon.dvs.spc,
        shiny = mon.isShiny,
        hiddenPower = mon.hiddenPower,
    )

    fun partyRows(save: Gen2Save): List<MonRow> = save.party.map(::row)

    /** ボックス番号（1始まり）→ その箱の行一覧。空の箱も含む。 */
    fun boxRows(save: Gen2Save): List<List<MonRow>> = save.boxes.map { box -> box.map(::row) }
}
