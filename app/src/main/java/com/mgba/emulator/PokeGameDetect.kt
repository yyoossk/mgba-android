package com.mgba.emulator

/**
 * ポケモン判定と「ポケモン」ハブの表示マトリクス（純粋 Kotlin・Android 非依存。ホストテスト対象）。
 *
 * 動いている ROM が、どれか 1 つ以上の機能が対応するポケモンだと
 * ヘッダー（GBA は 0xAC のゲームコード、GB/GBC は 0x13F–0x142 のゲームコード）で
 * 積極的に同定できたときだけハブを出し、中の機能も「その版で動くことが確認済み」の
 * ものだけを出す。推測での表示・ほかの版への代替は一切しない。
 * 同定できない・ポケモンでない・第 1 世代のときは機能ゼロ（＝ハブ自体を出さない）。
 *
 * ゲームコードの出典（実際に読んだものだけ）：
 * - 第 3 世代（GBA）：このリポジトリ同梱の mGBA 本体
 *   `external/mgba/src/gba/overrides.c` の上書き表。
 *   ルビー AXV*／サファイア AXP*／エメラルド BPE*／ファイアレッド BPR*／リーフグリーン BPG* で、
 *   4 文字目は J（日本）・E（米国）・P（欧州共通）・F（仏）・D（独）・I（伊）・S（西）。
 *   表にある 7 言語 × 5 作 = 35 コードだけを収録する。
 * - 第 2 世代（GB/GBC）：geon の Gb Cart Serial Db
 *   https://geon.github.io/gb-cart-serial-db/ （カートリッジの製品コード一覧。本書で実際に開いて確認）
 *   金 AAU*／銀 AAX*／クリスタル BYT*。ただし日本版クリスタルだけは製品コードが
 *   CGB-BXTJ-JPN（同表で確認）なので BXTJ を別枠で収録する。
 *   言語文字は J=日本、E=米国、P=欧州共通、D=独、F=仏、I=伊、S=西、K=韓国、U=豪州。
 *   GB ヘッダーのゲームコード欄（0x13F–0x142）の位置は RGBDS の rgbfix(1)
 *   （https://rgbds.gbdev.io/docs/v0.9.4/rgbfix.1 、「game ID string (0x13F–0x142)」）で確認。
 * - 第 1 世代：題名（0x134 から）で同定する。対応する機能が無いので結果は機能ゼロ。
 */

/** ハブに出す機能 */
enum class PokeFeature {
    F1_SAVE_VIEWER,
    F2_SEED,
    F3_FRAME_SEARCH,
    F4_TIMER,
    F5_REVERSE,
    F6_CALC_GEN3,
    F6_CALC_GEN2,
    F7_GEN2_VIEWER,
    F8_LIVE_VIEWER
}

enum class PokeGen { GEN1, GEN2, GEN3 }

enum class PokeTitle {
    RUBY, SAPPHIRE, EMERALD, FIRERED, LEAFGREEN,
    GOLD, SILVER, CRYSTAL,
    RED, GREEN, BLUE, YELLOW
}

/** 判定結果 */
sealed class PokeDetection {
    /** ポケモンではない（コードが既知のポケモン表に無い） */
    object NotPokemon : PokeDetection()

    /** 判定材料が無い・短い・壊れている（同定できない） */
    object Unknown : PokeDetection()

    /** 第 1 世代のポケモン（対応機能が無いのでハブは出ない） */
    data class Gen1(val title: PokeTitle, val gameCode: String) : PokeDetection()

    /** 積極的に同定できたポケモン（第 2・第 3 世代） */
    data class Identified(
        val gen: PokeGen,
        val title: PokeTitle,
        /** 正規化済み（大文字 4 文字）のゲームコード */
        val gameCode: String,
        /** 言語文字（4 文字目）。J=日本、E=米国、P=欧州共通、F/D/I/S=欧州各言語、K=韓国、U=豪州 */
        val language: Char,
        /**
         * ROM リビジョン（GBA ヘッダー 0xBC）。GBA 経路で渡されたときだけ入り、それ以外は null。
         * F2 のゲートは BPRJ／BPGJ でこれが必須（リビジョンでシードアドレスが分かれるため）。
         */
        val revision: Int? = null
    ) : PokeDetection()
}

object PokeGameDetect {

    // ---- 第 3 世代（GBA、ヘッダー 0xAC の 4 文字） ----
    // 出典：external/mgba/src/gba/overrides.c（このリポジトリ同梱の mGBA 本体）。
    // 接頭辞 → 作品、4 文字目は言語（J/E/P/F/D/I/S の 7 種が表にある）。
    private val GEN3_PREFIX: Map<String, PokeTitle> = mapOf(
        "AXV" to PokeTitle.RUBY,
        "AXP" to PokeTitle.SAPPHIRE,
        "BPE" to PokeTitle.EMERALD,
        "BPR" to PokeTitle.FIRERED,
        "BPG" to PokeTitle.LEAFGREEN
    )
    private const val GEN3_LANGUAGES = "JEPFDIS"

    /** 第 3 世代の検証済みコード全 35 件（接頭辞 × 言語文字を展開したもの） */
    val GEN3_CODES: Set<String> =
        GEN3_PREFIX.keys.flatMap { p -> GEN3_LANGUAGES.map { p + it } }.toSet()

    // ---- 第 2 世代（GB/GBC、ヘッダー 0x13F–0x142 の 4 文字） ----
    // 出典：geon Gb Cart Serial Db（https://geon.github.io/gb-cart-serial-db/）で実際に確認した製品コード。
    // 金：DMG-AAUJ-JPN / DMG-AAUE-USA / DMG-AAUP-EUR / DMG-AAUD-NOE / DMG-AAUF-FRA /
    //     CGB-AAUI-ITA / DMG-AAUS-ESP / CGB-AAUK-KOR
    // 銀：DMG-AAXJ-JPN / DMG-AAXE-USA / DMG-AAXP-EUR / DMG-AAXD-NOE / DMG-AAXF-FRA /
    //     DMG-AAXI-ITA / DMG-AAXS-ESP / CGB-AAXK-KOR
    // クリスタル：CGB-BYTE-USA / CGB-BYTP-EUR / CGB-BYTD-NOE / CGB-BYTF-FRA /
    //     CGB-BYTI-ITA / CGB-BYTS-ESP / CGB-BYTU-AUS と、日本版だけ CGB-BXTJ-JPN
    private val GEN2_CODES: Map<String, PokeTitle> = buildMap {
        for (lang in "JEPDFISK") {
            put("AAU$lang", PokeTitle.GOLD)
            put("AAX$lang", PokeTitle.SILVER)
        }
        for (lang in "EPDFISU") put("BYT$lang", PokeTitle.CRYSTAL)
        put("BXTJ", PokeTitle.CRYSTAL) // 日本版クリスタルだけ製品コードが BXTJ（同表で確認）
    }

    /** 第 2 世代の検証済みコード全 24 件 */
    val GEN2_CODE_SET: Set<String> get() = GEN2_CODES.keys

    // ---- 第 1 世代（題名で同定。対応機能なし） ----
    private val GEN1_TITLES: Map<String, PokeTitle> = mapOf(
        "POKEMON RED" to PokeTitle.RED,
        "POKEMON GREEN" to PokeTitle.GREEN,
        "POKEMON BLUE" to PokeTitle.BLUE,
        "POKEMON YELLOW" to PokeTitle.YELLOW
    )
    // 第 1 世代の製品コード接頭辞（geon 同表：赤 APA*／青 APE*（欧）・APV* 等があるため
    // コード単独では作品を取り違える恐れがあり、題名と併せたときだけの補助に使う）
    private val GEN1_CODE_PREFIXES = setOf("APA", "APB", "APG", "APS", "APE", "APV")

    /** F8（ライブビューア）の検証済みコード。出典：~/workspace/.mgba-poke/research/feature8-addresses.md
     * （RS／エメラルド／FRLG × 日・米の 10 コード。PokeLiveTable と同じ集合をここにも持つ） */
    val LIVE_CODES: Set<String> = setOf(
        "AXVJ", "AXVE", "AXPJ", "AXPE", "BPEJ", "BPEE", "BPRJ", "BPRE", "BPGJ", "BPGE"
    )

    private fun normalize(code: String?): String? {
        val c = code?.trim()?.uppercase() ?: return null
        return if (c.length == 4 && c.all { it in 'A'..'Z' || it in '0'..'9' }) c else null
    }

    /**
     * GBA：ヘッダー 0xAC のゲームコード（4 文字）から判定する。
     * [revision] はヘッダー 0xBC のリビジョンバイト（分かる場合のみ）。
     * 判定結果にそのまま載せ、F2 のゲート（BPRJ／BPGJ はリビジョン必須）に使う。
     */
    fun detectGba(gameCode: String?, revision: Int? = null): PokeDetection {
        if (gameCode.isNullOrBlank()) return PokeDetection.Unknown
        val code = normalize(gameCode) ?: return PokeDetection.Unknown
        if (code in GEN3_CODES) {
            return PokeDetection.Identified(PokeGen.GEN3, GEN3_PREFIX.getValue(code.substring(0, 3)), code, code[3], revision)
        }
        return PokeDetection.NotPokemon
    }

    /**
     * GB/GBC：ROM 先頭からのヘッダーバイト列（0x143 まで必要）から判定する。
     * 題名は 0x134–0x13E、ゲームコードは 0x13F–0x142、CGB フラグは 0x143。
     */
    fun detectGbHeader(header: ByteArray?): PokeDetection {
        if (header == null || header.size < 0x144) return PokeDetection.Unknown
        val title = ascii(header, 0x134, 0x143 - 0x134) // 0x134–0x142（題名＋ゲームコード欄を含む範囲から題名部だけ読む下で切り直す）
        val code = ascii(header, 0x13F, 4)
        return detectGb(code, title)
    }

    /** GB/GBC：ゲームコード（0x13F–0x142）と題名（0x134 から）から判定する */
    fun detectGb(gameCode: String?, title: String?): PokeDetection {
        val t = title?.trim()?.uppercase().orEmpty()
        // 第 1 世代は題名で同定する（初期の版はゲームコード欄が題名の一部で、コードだけでは決められないため）
        for ((name, pokeTitle) in GEN1_TITLES) {
            if (t.startsWith(name)) return PokeDetection.Gen1(pokeTitle, normalize(gameCode) ?: "")
        }
        if (gameCode.isNullOrBlank()) {
            // コードが無いのに題名だけ第 2 世代風のときは、同定できたとは言わない
            return if (t.isEmpty()) PokeDetection.Unknown else PokeDetection.NotPokemon
        }
        val code = normalize(gameCode) ?: return PokeDetection.Unknown
        val gen2 = GEN2_CODES[code]
        if (gen2 != null) {
            return PokeDetection.Identified(PokeGen.GEN2, gen2, code, code[3])
        }
        if (code.substring(0, 3) in GEN1_CODE_PREFIXES && t.startsWith("POKEMON")) {
            // コード接頭辞と題名がどちらも第 1 世代を示すときだけ第 1 世代とする
            val pokeTitle = GEN1_TITLES.entries.firstOrNull { t.startsWith(it.key) }?.value
                ?: return PokeDetection.NotPokemon
            return PokeDetection.Gen1(pokeTitle, code)
        }
        return PokeDetection.NotPokemon
    }

    private fun ascii(bytes: ByteArray, offset: Int, length: Int): String {
        val sb = StringBuilder()
        for (i in offset until offset + length) {
            val b = bytes[i].toInt() and 0xFF
            if (b == 0) break
            sb.append(if (b in 0x20..0x7E) b.toChar() else ' ')
        }
        return sb.toString().trim()
    }

    /**
     * 表示マトリクス：判定結果 → 出してよい機能の集合。
     * 空集合ならハブ自体を出さない。
     * - 第 3 世代（検証済みコード全て）：F1／F3／F4／F5／F6(第3世代)
     * - F2：PokeSeedTable に対応アドレスがあるコードだけ（日・米のみ）。
     *   BPRJ／BPGJ はリビジョン（判定結果に載っているもの）が 0 か 1 のときだけ
     *   （リビジョン不明・2 以上ではアドレスを積極同定できないので出さない）
     * - F8：LIVE_CODES（RS／エメラルド／FRLG × 日・米）だけ
     * - 第 2 世代（検証済みコード全て）：F6(第2世代)
     * - F7：米版（言語文字 E）と日本版（J）の金・銀・クリスタルだけ
     *   （日本版レイアウトは実セーブで実測済み: verify-gen2/JP-OFFSETS.md。
     *    それ以外の言語はレイアウト未検証なので出さない）
     * - 第 1 世代・ポケモンでない・不明：空集合
     */
    fun featuresFor(detection: PokeDetection): Set<PokeFeature> {
        val id = detection as? PokeDetection.Identified ?: return emptySet()
        return when (id.gen) {
            PokeGen.GEN3 -> {
                val out = linkedSetOf(
                    PokeFeature.F1_SAVE_VIEWER,
                    PokeFeature.F3_FRAME_SEARCH,
                    PokeFeature.F4_TIMER,
                    PokeFeature.F5_REVERSE,
                    PokeFeature.F6_CALC_GEN3
                )
                if (PokeSeedTable.addressFor(id.gameCode, id.revision) != null) out += PokeFeature.F2_SEED
                if (id.gameCode in LIVE_CODES) out += PokeFeature.F8_LIVE_VIEWER
                out
            }
            PokeGen.GEN2 -> {
                val out = linkedSetOf<PokeFeature>(PokeFeature.F6_CALC_GEN2)
                if (id.language == 'E' || id.language == 'J') out += PokeFeature.F7_GEN2_VIEWER
                out
            }
            PokeGen.GEN1 -> emptySet() // Identified に GEN1 は入らない（防御）
        }
    }
}
