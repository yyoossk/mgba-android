package com.mgba.emulator

/**
 * 第 1 世代（GB ポケモン）の積極同定。純粋 Kotlin・Android 非依存。
 *
 * 出典：調査文書 ~/workspace/.mgba-poke/research/gen1-identification.md（以下「同定文書」）、
 * gen1-ram-layouts.md（機能可否の根拠）、gen1-routes.md（F5 の GO 判定と §8b 追補）。
 *
 * 同定手順（同定文書 §2.4）：
 * 1. 題名 0x0134–0x0142（0x00 で終端）を POKEMON RED / GREEN / BLUE / YELLOW と照合。
 * 2. 宛先コード 0x014A：0x00 = 日本、0x01 = 海外。
 * 3. CGB フラグ 0x0143：0x80 は EN Yellow で文書化（JP Yellow の値は出典なし → 仮定しない）。
 * 4. EN と欧州（FR/DE/ES/IT）の分離はヘッダーバイトだけではできない（文書化された限界）。
 *    グローバルチェックサム（0x014E–0x014F）を yPokeStats の言語別リストと照合する。
 *    どちらのリストにも無い海外版は「海外・言語不明」とし、レイアウトが言語で変わる
 *    機能（F1/F2/F5）は出さず、言語に依存しない機能だけを出す。
 * 5. 言語そのものの確定（2026-12-14 追加）：ROM 全体の CRC32 が No-Intro DAT の
 *    市販目録（[PokeGen1Catalog]、24 本）と題名まで一致した場合のみ言語を確定する。
 *    目録に無い CRC は無視して手順 4 に落ちる。PAL のレイアウトとガイドは言語に
 *    よらず共通のため、CRC が無くても PAL 家族として同定できれば全機能を出す。
 *
 * 題名の粒度について：赤／緑／青／ピカチュウは題名文字列そのもので分離できる
 * （同定文書 §2.2 の題名前方一致キー）。ただし RAM レイアウトは JP 赤・緑・青で共通の
 * 1 ファミリーであり、本実装もレイアウト単位ではそのファミリーとして扱う。
 * GREEN は海外発売が無い（同定文書 §2.3）ため、海外 GREEN は同定しない。
 */

/** 第 1 世代の作品（題名で分離できる粒度） */
enum class Gen1Title { RED, GREEN, BLUE, YELLOW }

/** 地域／言語ファミリー */
enum class Gen1Region {
    /** 日本（宛先コード 0x00） */
    JP,
    /** 英語（グローバルチェックサムが yPokeStats の "E" リストに一致） */
    EN,
    /** 欧州非英語 FR/DE/ES/IT を 1 ファミリーとして（チェックサムが "F" リストに一致。
     * 言語別の分離は出典なし — レイアウト文書 §3 も PAL を 1 レイアウトとして扱う） */
    PAL,
    /** 海外だが EN/PAL どちらのチェックサムリストにも一致せず言語を確定できない */
    OVERSEAS_UNKNOWN
}

/**
 * 同定できた言語。CRC32 目録（[PokeGen1Catalog]）に一致した場合のみ確定する。
 * PAL 家族として同定できても言語が確定しない場合は [UNKNOWN] のままにし、
 * 言語で変わる表示（F3 の文字コード表の絞り込み）だけを家族単位に留める。
 */
enum class Gen1Language { JAPANESE, ENGLISH, FRENCH, GERMAN, ITALIAN, SPANISH, UNKNOWN }

/** 第 1 世代サポートの機能（本タスクの F1–F5） */
enum class Gen1Feature {
    /** F1 ウォッチ（プリセット値の監視） */
    F1_WATCH,
    /** F2 ビューア（かばん／手持ち／ボックス表示） */
    F2_VIEWER,
    /** F3 変換（コードビルダー変換） */
    F3_CONVERTER,
    /** F4 一括書き込み */
    F4_BULK_WRITE,
    /** F5 ガイド */
    F5_GUIDES
}

/** F2 ビューアで表示できる部分 */
enum class Gen1ViewerPart { BAG, PARTY, BOX_LIST, BOX_BODIES, BOX_COUNT_ONLY }

/** F5 ガイドの提供レベル（ルート文書 §7 / §8b） */
enum class Gen1GuideAvailability {
    /** 完全な手順が文書化されている */
    FULL,
    /** ブートストラップのみ文書化（EU：§8b で完全ルートの主張は未検証と明記） */
    BOOTSTRAP_ONLY_CONDITIONAL,
    NONE
}

sealed class Gen1Detection {
    /** 第 1 世代ポケモンとして積極同定できた */
    data class Identified(
        val title: Gen1Title,
        val region: Gen1Region,
        /** 同定できた言語。CRC32 目録で確定した場合のみ具体言語。既定は UNKNOWN */
        val language: Gen1Language = Gen1Language.UNKNOWN,
        /** 使用できる RAM レイアウト。OVERSEAS_UNKNOWN では言語で変わるため null */
        val layoutId: Gen1LayoutId?,
        val features: Set<Gen1Feature>,
        val viewerParts: Set<Gen1ViewerPart>,
        val guide: Gen1GuideAvailability,
        /** F3 で使える文字コード表（言語が確定しない場合は西洋の全バリエーション） */
        val charMaps: List<Gen1CharMapVariant>,
        val cgbFlag: Int,
        val destinationCode: Int,
        val globalChecksum: Int
    ) : Gen1Detection()

    /** 同定できない（非ポケモン／第 2・3 世代／不明／切断・破損ヘッダー）。機能はゼロ */
    object NotGen1 : Gen1Detection()
}

object PokeGen1Detect {

    /** 判定に必要な最小バイト数（グローバルチェックサム 0x014E–0x014F まで） */
    const val MIN_HEADER_SIZE = 0x150

    // yPokeStats data/gamesdata.lua の言語別グローバルチェックサムリスト（同定文書 §2.2）。
    // "F"（PAL）は当初 2 値のみ転記されていたが、2026-12-14 に gamesdata.lua 本体を
    // 直接読み、12 値全てを確認したため全値を格納形式（バイト交換済み）で持つ。
    // この集合は PAL 家族単位であり、個々の値と言語・タイトルの対応表は公開されて
    // いないため、言語の確定には使わない（言語は CRC32 目録でのみ確定する）。
    //
    // 【バイト順の訂正：2026-12-14 実 ROM 検証で確定（verify-gen1/RESULTS.md §1）】
    // yPokeStats のリスト値はリトルエンディアン読み（0x14F を上位とする読み）の転記だったが、
    // 実 ROM の格納形式はビッグエンディアン（0x14E が上位バイト）であり、ROM 全バイトの
    // 合計（チェックサム 2 バイトを除く）ともビッグエンディアン読みで一致する。
    // 実測（格納バイト 0x14E,0x14F）：EN Red US = 91 E6、Blue US = 9D 0A、Yellow US = 04 7C。
    // 旧リスト {E691, 0A9D, 7C04} のままだと実 EN ROM が全て OVERSEAS_UNKNOWN に落ちていた。
    // 以下のリストは転記値をバイト交換した格納形式の値で持つ。
    // PAL：実 ROM 未着のため未検証。EN と同じ転記元・同じ転記形式のため同じ交換を適用した。
    // JP：同定経路では未使用だが同じ転記形式のため一貫して交換済みの値で持つ
    // （赤 r0 = A2C1、青 = DC36、緑 r0 = DDD5、緑 r1 = F547 は実 ROM と一致を確認。
    // 0x9C29 に対応する実 ROM は手元の 11 本に無く未検証）。
    private val CHECKSUMS_JP = setOf(0xA2C1, 0xDC36, 0xDDD5, 0x9C29, 0xF547)
    private val CHECKSUMS_EN = setOf(0x91E6, 0x9D0A, 0x047C)
    private val CHECKSUMS_PAL = setOf(
        0x89D2, 0x5E9C, 0x5CDC, 0x2EBC, 0x384A, 0x14D7,
        0x7AFC, 0x56A4, 0x4E8F, 0x66FB, 0x5637, 0xB7C1
    )

    private val TITLES: List<Pair<String, Gen1Title>> = listOf(
        "POKEMON RED" to Gen1Title.RED,
        "POKEMON GREEN" to Gen1Title.GREEN,
        "POKEMON BLUE" to Gen1Title.BLUE,
        "POKEMON YELLOW" to Gen1Title.YELLOW
    )

    /**
     * ROM 先頭からのバイト列で判定する。0x150 バイト未満は切断として同定しない。
     * 題名が一致しても、題名欄のパディング破損・宛先コード異常があれば同定しない。
     */
    fun detect(romHeader: ByteArray?, romCrc32: Long? = null): Gen1Detection {
        if (romHeader == null || romHeader.size < MIN_HEADER_SIZE) return Gen1Detection.NotGen1

        // 題名 0x0134–0x0142（15 バイト、0x00 終端。同定文書 §1）
        val titleBytes = ByteArray(15) { romHeader[0x134 + it] }
        val nul = titleBytes.indexOfFirst { it.toInt() == 0 }
        val titleLen = if (nul < 0) 15 else nul
        val titleStr = String(titleBytes, 0, titleLen, Charsets.US_ASCII)
        val title = TITLES.firstOrNull { it.first == titleStr }?.second
            ?: return Gen1Detection.NotGen1
        // 終端以降は全て 0x00 でなければならない（破損ヘッダーの排除）
        for (i in titleLen until 15) {
            if (titleBytes[i].toInt() != 0) return Gen1Detection.NotGen1
        }

        val cgbFlag = romHeader[0x143].toInt() and 0xFF
        val destination = romHeader[0x14A].toInt() and 0xFF
        val globalChecksum = ((romHeader[0x14E].toInt() and 0xFF) shl 8) or
            (romHeader[0x14F].toInt() and 0xFF)

        // 0x0143：RGB では題名パディングの一部（pret の rgbfix に -c 無し → 0x00。同定文書 §2.1）。
        // Yellow では EN で 0x80 が文書化されているが JP の値は出典なし → 0x00/0x80 の両方を許す。
        if (title != Gen1Title.YELLOW && cgbFlag != 0x00) return Gen1Detection.NotGen1
        if (title == Gen1Title.YELLOW && cgbFlag != 0x00 && cgbFlag != 0x80) {
            return Gen1Detection.NotGen1
        }

        return when (destination) {
            0x00 -> identifiedJp(title, cgbFlag, destination, globalChecksum)
            0x01 -> identifiedOverseas(title, cgbFlag, destination, globalChecksum, romCrc32)
            else -> Gen1Detection.NotGen1
        }
    }

    private fun identifiedJp(
        title: Gen1Title, cgbFlag: Int, destination: Int, checksum: Int
    ): Gen1Detection {
        val layoutId = if (title == Gen1Title.YELLOW) Gen1LayoutId.JP_YELLOW else Gen1LayoutId.JP_RGB
        // F2：JP 赤緑青・ピカチュウとも かばん＋手持ち＋ボックス一覧（種族）まで。
        // ボックス実体は出典なし（レイアウト文書 §4）。
        // JP ピカチュウの種族リスト基点 D9B3 は当初「内部分割は出典なし」（§5）だったが、
        // 2026-12-14 の実 ROM 検証で空状態の終端（D9B3 = FF）が実測され確定したため
        // BOX_LIST を出す（verify-gen1/RESULTS.md §2）。
        val viewerParts = setOf(
            Gen1ViewerPart.BAG, Gen1ViewerPart.PARTY, Gen1ViewerPart.BOX_LIST
        )
        return Gen1Detection.Identified(
            title = title,
            region = Gen1Region.JP,
            language = Gen1Language.JAPANESE,
            layoutId = layoutId,
            // F1：プリセットあり（レイアウト文書 §4/§5）。F5：JP 赤緑青・ピカチュウとも
            // flag3 の完全手順が文書化（ルート文書 §7）。
            features = setOf(
                Gen1Feature.F1_WATCH, Gen1Feature.F2_VIEWER, Gen1Feature.F3_CONVERTER,
                Gen1Feature.F4_BULK_WRITE, Gen1Feature.F5_GUIDES
            ),
            viewerParts = viewerParts,
            guide = Gen1GuideAvailability.FULL,
            charMaps = listOf(Gen1CharMapVariant.JP),
            cgbFlag = cgbFlag, destinationCode = destination, globalChecksum = checksum
        )
    }

    private fun identifiedOverseas(
        title: Gen1Title, cgbFlag: Int, destination: Int, checksum: Int, romCrc32: Long?
    ): Gen1Detection {
        // GREEN の海外版は存在しない（同定文書 §2.3）
        if (title == Gen1Title.GREEN) return Gen1Detection.NotGen1
        val yellow = title == Gen1Title.YELLOW
        val allFeatures = setOf(
            Gen1Feature.F1_WATCH, Gen1Feature.F2_VIEWER, Gen1Feature.F3_CONVERTER,
            Gen1Feature.F4_BULK_WRITE, Gen1Feature.F5_GUIDES
        )

        fun enIdentified(): Gen1Detection.Identified = Gen1Detection.Identified(
            title = title, region = Gen1Region.EN,
            language = Gen1Language.ENGLISH,
            layoutId = if (yellow) Gen1LayoutId.EN_YELLOW else Gen1LayoutId.EN_RB,
            features = allFeatures,
            // F2：EN RB = フル（レイアウト文書 §1）。EN Yellow = かばん＋手持ち＋
            // ボックス一覧（種族）。ボックス実体は出典なし。
            // EN Yellow のボックス count DA7F／種族リスト基点 DA80 は当初「基点のみで
            // count/種族の分割は出典なし」（§2）だったが、2026-12-14 の実 ROM 検証で
            // 空状態（DA7F = 0、DA80 = FF 終端）が実測され確定した
            // （verify-gen1/RESULTS.md §2）。
            viewerParts = if (yellow) {
                setOf(Gen1ViewerPart.BAG, Gen1ViewerPart.PARTY, Gen1ViewerPart.BOX_LIST)
            } else {
                setOf(
                    Gen1ViewerPart.BAG, Gen1ViewerPart.PARTY,
                    Gen1ViewerPart.BOX_LIST, Gen1ViewerPart.BOX_BODIES
                )
            },
            guide = Gen1GuideAvailability.FULL, // ルート文書 §7（EN RB / EN Yellow とも完全手順）
            charMaps = listOf(Gen1CharMapVariant.EN),
            cgbFlag = cgbFlag, destinationCode = destination, globalChecksum = checksum
        )

        fun palIdentified(language: Gen1Language): Gen1Detection.Identified =
            Gen1Detection.Identified(
                title = title, region = Gen1Region.PAL,
                language = language,
                layoutId = if (yellow) Gen1LayoutId.PAL_YELLOW else Gen1LayoutId.PAL_RB,
                features = allFeatures,
                // F2：手持ち・かばんに加え、ボックス一覧（個数＋種族）も出す。
                // ボックス基点は 2026-12-14 に Safari Escape ガイドの言語別後始末
                // コード（EN の DA80/DA7F と同位置で DA85/DA84）から確定した。
                // ボックス実体は出典なしのまま。
                viewerParts = setOf(
                    Gen1ViewerPart.BAG, Gen1ViewerPart.PARTY, Gen1ViewerPart.BOX_LIST
                ),
                // F5：Safari Escape ガイド（Glitch City Wiki）が英・仏・独・伊・西の
                // 完全手順を言語別表付きで文書化していることを 2026-12-14 に全文
                // 確認したため FULL（旧 §8b の「未検証」は同ガイド未読に基づく記述で、
                // 実物確認により解消）。
                guide = Gen1GuideAvailability.FULL,
                // F3：言語が確定していれば対応する文字コード表だけに絞る。
                // 家族単位（UNKNOWN）の場合は従来どおり両方を出す。
                charMaps = when (language) {
                    Gen1Language.FRENCH, Gen1Language.GERMAN ->
                        listOf(Gen1CharMapVariant.FR_DE)
                    Gen1Language.ITALIAN, Gen1Language.SPANISH ->
                        listOf(Gen1CharMapVariant.IT_ES)
                    else -> listOf(Gen1CharMapVariant.FR_DE, Gen1CharMapVariant.IT_ES)
                },
                cgbFlag = cgbFlag, destinationCode = destination, globalChecksum = checksum
            )

        // CRC32 目録（No-Intro DAT の市販 24 本）が題名まで一致すれば言語を確定する。
        // 目録に無い・題名が違う CRC は無視し、下のヘッダー判定に落ちる（推測はしない）。
        val release = romCrc32?.let { PokeGen1Catalog.byCrc32(it) }
        if (release != null && release.title == title) {
            when (release.language) {
                Gen1Language.ENGLISH -> return enIdentified()
                Gen1Language.FRENCH, Gen1Language.GERMAN,
                Gen1Language.ITALIAN, Gen1Language.SPANISH ->
                    return palIdentified(release.language)
                else -> Unit // 日本版エントリは宛先 0 専用。宛先 1 では CRC を使わない
            }
        }
        return when {
            checksum in CHECKSUMS_EN -> enIdentified()
            checksum in CHECKSUMS_PAL -> palIdentified(Gen1Language.UNKNOWN)
            else -> Gen1Detection.Identified(
                // 題名と宛先では第 1 世代ポケモン（海外）と分かるが、EN か PAL かで
                // レイアウト・文字コード表・ガイドが変わるため、言語に依存しない
                // F3（西洋表の選択式）/ F4 だけを出す（同定文書 §2.2 の文書化された限界）。
                title = title, region = Gen1Region.OVERSEAS_UNKNOWN,
                language = Gen1Language.UNKNOWN,
                layoutId = null,
                features = setOf(Gen1Feature.F3_CONVERTER, Gen1Feature.F4_BULK_WRITE),
                viewerParts = emptySet(),
                guide = Gen1GuideAvailability.NONE,
                charMaps = listOf(
                    Gen1CharMapVariant.EN, Gen1CharMapVariant.FR_DE, Gen1CharMapVariant.IT_ES
                ),
                cgbFlag = cgbFlag, destinationCode = destination, globalChecksum = checksum
            )
        }
    }
}
