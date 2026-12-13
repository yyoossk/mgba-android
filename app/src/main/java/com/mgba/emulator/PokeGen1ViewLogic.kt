package com.mgba.emulator

/**
 * 第 1 世代サポートの画面用ロジック（F2 ビューア／F3 変換／F5 ガイド）。
 * 純粋 Kotlin・Android 非依存で、ホストテスト対象。基盤は [PokeGen1Detect] /
 * [PokeGen1Data] / [PokeGen1Ram] / [PokeGen1Convert] / [PokeGen1Text]。
 *
 * 種族バイトについて：第 1 世代の RAM 内の種族バイトは全国図鑑番号ではなく
 * 内部インデックス番号である（Bulbapedia「List of Pokémon by index number in
 * Generation I」を 2026-12-13 に全文確認し、各行のミニスプライト画像ファイル名
 * 〈全国番号〉MS3.png とも照合済み）。名前を引く前に必ず
 * [gen1SpeciesNational] で全国番号へ変換すること。内部番号に無い値
 * （0、MissingNo. のスロット、0xBF 以降）は 0 を返し、画面側は名前を出さない。
 *
 * アイテム名・わざ名の検証済みの表は本リポジトリに無いため、ここでも作らない。
 * 画面側は ID を 16 進で表示する（F2/F3 共通）。
 */

/** 第 1 世代の内部インデックス番号 → 全国図鑑番号（0 = 実在する種族ではない） */
object PokeGen1SpeciesTable {
    private val INTERNAL_TO_NATIONAL = intArrayOf(
        0, 112, 115, 32, 35, 21, 100, 34, 80, 2, 103, 108, 102, 88, 94, 29, // 0x00-0x0F
        31, 104, 111, 131, 59, 151, 130, 90, 72, 92, 123, 120, 9, 127, 114, 0, // 0x10-0x1F
        0, 58, 95, 22, 16, 79, 64, 75, 113, 67, 122, 106, 107, 24, 47, 54, // 0x20-0x2F
        96, 76, 0, 126, 0, 125, 82, 109, 0, 56, 86, 50, 128, 0, 0, 0, // 0x30-0x3F
        83, 48, 149, 0, 0, 0, 84, 60, 124, 146, 144, 145, 132, 52, 98, 0, // 0x40-0x4F
        0, 0, 37, 38, 25, 26, 0, 0, 147, 148, 140, 141, 116, 117, 0, 0, // 0x50-0x5F
        27, 28, 138, 139, 39, 40, 133, 136, 135, 134, 66, 41, 23, 46, 61, 62, // 0x60-0x6F
        13, 14, 15, 0, 85, 57, 51, 49, 87, 0, 0, 10, 11, 12, 68, 0, // 0x70-0x7F
        55, 97, 42, 150, 143, 129, 0, 0, 89, 0, 99, 91, 0, 101, 36, 110, // 0x80-0x8F
        53, 105, 0, 93, 63, 65, 17, 18, 121, 1, 3, 73, 0, 118, 119, 0, // 0x90-0x9F
        0, 0, 0, 77, 78, 19, 20, 33, 30, 74, 137, 142, 0, 81, 0, 0, // 0xA0-0xAF
        4, 7, 5, 8, 6, 0, 0, 0, 0, 43, 44, 45, 69, 70, 71, 0, // 0xB0-0xBF
        0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, // 0xC0-0xCF
        0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, // 0xD0-0xDF
        0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, // 0xE0-0xEF
        0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0 // 0xF0-0xFF
    )

    /** 内部インデックス番号（種族バイト）→ 全国図鑑番号。範囲外・実在しない種族は 0 */
    fun toNational(internal: Int): Int =
        if (internal in 0..0xFF) INTERNAL_TO_NATIONAL[internal] else 0

    /** 検証用：実在する種族として対応付けられた内部番号の数（151 のはず） */
    fun mappedCount(): Int = INTERNAL_TO_NATIONAL.count { it > 0 }
}

/** F2 ビューアの 1 回ぶんの解析結果。null の部分はその版の viewerParts に無い（出さない） */
data class Gen1ViewerSnapshot(
    val bag: Gen1RamResult<List<Gen1BagItem>>?,
    val party: Gen1RamResult<List<Gen1PartyMon>>?,
    val boxList: Gen1RamResult<List<Int>>?,
    val boxCount: Gen1RamResult<Int>?
)

object PokeGen1ViewLogic {

    /**
     * 同定結果が許可する部分だけを RAM スナップショットから解析する。
     * ram は GB アドレス空間の添字（[PokeGen1Ram] と同じ形式）。
     * layoutId が null の同定（OVERSEAS_UNKNOWN）では何も解析しない。
     */
    fun buildViewerSnapshot(
        ram: ByteArray,
        det: Gen1Detection.Identified
    ): Gen1ViewerSnapshot {
        val layoutId = det.layoutId
            ?: return Gen1ViewerSnapshot(null, null, null, null)
        val layout = PokeGen1Data.layout(layoutId)
        val parts = det.viewerParts
        return Gen1ViewerSnapshot(
            bag = if (Gen1ViewerPart.BAG in parts) PokeGen1Ram.parseBag(ram, layout) else null,
            party = if (Gen1ViewerPart.PARTY in parts) PokeGen1Ram.parseParty(ram, layout) else null,
            boxList = if (Gen1ViewerPart.BOX_LIST in parts) {
                PokeGen1Ram.parseBoxSpeciesList(ram, layout)
            } else null,
            boxCount = if (Gen1ViewerPart.BOX_COUNT_ONLY in parts) {
                PokeGen1Ram.parseBoxCount(ram, layout)
            } else null
        )
    }
}

/** F3 変換画面のロジック（16 進 ⇄ ペア列／名前文字列） */
object PokeGen1ConvertLogic {

    /** 16 進 → 両表現。片方だけ失敗があり得るので、成否は別々に持つ */
    data class HexOutcome(
        val pairs: Gen1ConvertResult<List<Gen1ItemQuantity>>,
        val name: Gen1ConvertResult<String>
    )

    fun hexToOutputs(hex: String, variant: Gen1CharMapVariant): Gen1ConvertResult<HexOutcome> {
        val parsed = PokeGen1Convert.parseHex(hex)
        if (parsed !is Gen1ConvertResult.Success) return parsed as Gen1ConvertResult.Failure
        val bytes = parsed.value
        return Gen1ConvertResult.Success(
            HexOutcome(
                pairs = PokeGen1Convert.toItemQuantityPairs(bytes),
                name = PokeGen1Convert.toNameString(bytes, variant)
            )
        )
    }

    /** 名前文字列 → 16 進（終端 0x50 で埋めた固定長欄のバイト列） */
    fun nameToHex(text: String, variant: Gen1CharMapVariant): Gen1ConvertResult<String> =
        when (val r = PokeGen1Convert.fromNameString(text, variant)) {
            is Gen1ConvertResult.Success -> Gen1ConvertResult.Success(PokeGen1Convert.toHex(r.value))
            is Gen1ConvertResult.Failure -> r
        }

    /** ペア列の表示形式：1 行に 1 組「ID(16進2桁) 個数(10進)」。[parsePairsText] と対 */
    fun formatPairs(pairs: List<Gen1ItemQuantity>): String =
        pairs.joinToString("\n") { "%02X %d".format(it.itemId, it.quantity) }

    /**
     * ペア列テキスト → ペア列。各行「ID 個数」（ID は 16 進、個数は 10 進、
     * 空行は無視）。読めない行は行番号（0 始まり）を position にして失敗する。
     */
    fun parsePairsText(text: String): Gen1ConvertResult<List<Gen1ItemQuantity>> {
        val out = ArrayList<Gen1ItemQuantity>()
        val lines = text.split('\n')
        for (i in lines.indices) {
            val line = lines[i].trim()
            if (line.isEmpty()) continue
            val tokens = line.split(Regex("\\s+"))
            if (tokens.size != 2) return Gen1ConvertResult.Failure("pairs_line_invalid", i)
            val id = tokens[0].toIntOrNull(16)
            val qty = tokens[1].toIntOrNull(10)
            if (id == null || qty == null) return Gen1ConvertResult.Failure("pairs_line_invalid", i)
            if (id !in 0..0xFF || qty !in 0..0xFF) {
                return Gen1ConvertResult.Failure("pair_value_out_of_range", i)
            }
            out.add(Gen1ItemQuantity(id, qty))
        }
        if (out.size > PokeGen1Convert.MAX_ITEM_PAIRS) {
            return Gen1ConvertResult.Failure("too_many_pairs")
        }
        return Gen1ConvertResult.Success(out)
    }

    /** ペア列テキスト → 16 進 */
    fun pairsToHex(text: String): Gen1ConvertResult<String> =
        when (val p = parsePairsText(text)) {
            is Gen1ConvertResult.Failure -> p
            is Gen1ConvertResult.Success -> when (val b = PokeGen1Convert.fromItemQuantityPairs(p.value)) {
                is Gen1ConvertResult.Success -> Gen1ConvertResult.Success(PokeGen1Convert.toHex(b.value))
                is Gen1ConvertResult.Failure -> b
            }
        }
}

/** F5 ガイドのルート（strings 側の手順配列と 1 対 1） */
enum class Gen1GuideRoute { JP_RGB, JP_YELLOW_NSC, JP_YELLOW_SRAM, EN_RB, EN_YELLOW, PAL_BOOTSTRAP }

object PokeGen1GuideLogic {

    /**
     * 同定結果に対して出すルート一覧。guide レベルが NONE の版と
     * 第 1 世代でない場合は空（画面は「ガイド無し」を出す）。
     * JP ピカチュウは文書化された 2 ルート（NSC／SRAM）を両方出す。
     */
    fun routesFor(det: Gen1Detection): List<Gen1GuideRoute> {
        if (det !is Gen1Detection.Identified) return emptyList()
        return when (det.guide) {
            Gen1GuideAvailability.NONE -> emptyList()
            Gen1GuideAvailability.BOOTSTRAP_ONLY_CONDITIONAL -> listOf(Gen1GuideRoute.PAL_BOOTSTRAP)
            Gen1GuideAvailability.FULL -> when (det.layoutId) {
                Gen1LayoutId.JP_RGB -> listOf(Gen1GuideRoute.JP_RGB)
                Gen1LayoutId.JP_YELLOW -> listOf(Gen1GuideRoute.JP_YELLOW_NSC, Gen1GuideRoute.JP_YELLOW_SRAM)
                Gen1LayoutId.EN_RB -> listOf(Gen1GuideRoute.EN_RB)
                Gen1LayoutId.EN_YELLOW -> listOf(Gen1GuideRoute.EN_YELLOW)
                // PAL は 2026-12-14 に Safari Escape ガイドの全文確認で FULL に
                // 格上げされた。ルート ID は従来の PAL_BOOTSTRAP をそのまま使う
                // （strings 側のタイトル・手順は Safari ルートの内容に差し替え済み）。
                Gen1LayoutId.PAL_RB, Gen1LayoutId.PAL_YELLOW ->
                    listOf(Gen1GuideRoute.PAL_BOOTSTRAP)
                else -> emptyList()
            }
        }
    }
}
