package com.mgba.emulator

/**
 * 第 1 世代ポケモンの市販リリース目録（言語同定用）。
 *
 * 出典は事実データのみ（ライセンスのあるコードは一切転記していない）:
 *  - CRC32 / サイズ: No-Intro「Nintendo - Game Boy.dat」(2026.11.14、
 *    libretro-database リポジトリ metadat/no-intro/) の各エントリ。
 *    JP 9 本の SHA1 は同 DAT の値と pret 系逆アセンブリ（pokered / pokeyellow /
 *    einstein95/pokered-fr・pokered-de / alechieffi/pokered-it /
 *    Brianum/pokeyellow-de / Narishma-gb/pokeyellow-fr）の roms.sha1 が一致する
 *    ことでも裏取りした。
 *  - デバッグ版（Blue Debug / Yellow Debug）と海賊版は市販品でないため含めない。
 *
 * 使い方は [PokeGen1Detect.detect] の romCrc32 引数。目録に無い CRC は
 * 「同定できない」であり、ヘッダーだけの従来判定に落ちる（推測で言語を
 * 決めることは絶対にしない）。
 */
object PokeGen1Catalog {

    /** 市販リリース 1 本分。crc32 は DAT の crc 欄（符号なし 32bit）。 */
    data class Release(
        val crc32: Long,
        val title: Gen1Title,
        val language: Gen1Language,
        /** DAT のリリース名（文書・テスト用。表示には使わない）。 */
        val releaseName: String
    )

    /** 全市販リリース（24 本 = JP 9 + 海外 15）。 */
    val RELEASES: List<Release> = listOf(
        // ---- 日本版（行き先コード 0x00 でも同定できるが、目録の完全性のため含める） ----
        Release(0x13652705, Gen1Title.RED, Gen1Language.JAPANESE, "Pocket Monsters - Aka (Japan)"),
        Release(0xB77BE1E0, Gen1Title.RED, Gen1Language.JAPANESE, "Pocket Monsters - Aka (Japan) (Rev 1)"),
        Release(0xBAEACD2B, Gen1Title.GREEN, Gen1Language.JAPANESE, "Pocket Monsters - Midori (Japan)"),
        Release(0x37AE8DC4, Gen1Title.GREEN, Gen1Language.JAPANESE, "Pocket Monsters - Midori (Japan) (Rev 1)"),
        Release(0xE4468D14, Gen1Title.BLUE, Gen1Language.JAPANESE, "Pocket Monsters - Ao (Japan)"),
        Release(0x4EC85504, Gen1Title.YELLOW, Gen1Language.JAPANESE, "Pocket Monsters - Pikachu (Japan)"),
        Release(0xA2545D33, Gen1Title.YELLOW, Gen1Language.JAPANESE, "Pocket Monsters - Pikachu (Japan) (Rev 1)"),
        Release(0xFD3DA7FF, Gen1Title.YELLOW, Gen1Language.JAPANESE, "Pocket Monsters - Pikachu (Japan) (Rev 2)"),
        Release(0xE9E6483A, Gen1Title.YELLOW, Gen1Language.JAPANESE, "Pocket Monsters - Pikachu (Japan) (Rev 3)"),
        // ---- 英語版 (USA, Europe) ----
        Release(0x9F7FDD53, Gen1Title.RED, Gen1Language.ENGLISH, "Pokemon - Red Version (USA, Europe)"),
        Release(0xD6DA8A1A, Gen1Title.BLUE, Gen1Language.ENGLISH, "Pokemon - Blue Version (USA, Europe)"),
        Release(0x7D527D62, Gen1Title.YELLOW, Gen1Language.ENGLISH, "Pokemon - Yellow Version (USA, Europe)"),
        // ---- フランス版 ----
        Release(0x337FCE11, Gen1Title.RED, Gen1Language.FRENCH, "Pokemon - Version Rouge (France)"),
        Release(0x50E2FC1D, Gen1Title.BLUE, Gen1Language.FRENCH, "Pokemon - Version Bleue (France)"),
        Release(0xD03426E9, Gen1Title.YELLOW, Gen1Language.FRENCH, "Pokemon - Version Jaune (France)"),
        // ---- ドイツ版 ----
        Release(0x89197825, Gen1Title.RED, Gen1Language.GERMAN, "Pokemon - Rote Edition (Germany)"),
        Release(0x9C336307, Gen1Title.BLUE, Gen1Language.GERMAN, "Pokemon - Blaue Edition (Germany)"),
        Release(0x7A01E45A, Gen1Title.YELLOW, Gen1Language.GERMAN, "Pokemon - Gelbe Edition (Germany)"),
        // ---- イタリア版 ----
        Release(0x2945ACEB, Gen1Title.RED, Gen1Language.ITALIAN, "Pokemon - Versione Rossa (Italy)"),
        Release(0x4D0984A9, Gen1Title.BLUE, Gen1Language.ITALIAN, "Pokemon - Versione Blu (Italy)"),
        Release(0x8B56FE33, Gen1Title.YELLOW, Gen1Language.ITALIAN, "Pokemon - Versione Gialla (Italy)"),
        // ---- スペイン版 ----
        Release(0xD8507D8A, Gen1Title.RED, Gen1Language.SPANISH, "Pokemon - Edicion Roja (Spain)"),
        Release(0xD95416F9, Gen1Title.BLUE, Gen1Language.SPANISH, "Pokemon - Edicion Azul (Spain)"),
        Release(0x964B7A10, Gen1Title.YELLOW, Gen1Language.SPANISH, "Pokemon - Edicion Amarilla (Spain)")
    )

    private val BY_CRC: Map<Long, Release> = RELEASES.associateBy { it.crc32 }

    /** CRC32 から市販リリースを引く。目録に無ければ null（= 同定しない）。 */
    fun byCrc32(crc32: Long): Release? = BY_CRC[crc32 and 0xFFFFFFFFL]
}
