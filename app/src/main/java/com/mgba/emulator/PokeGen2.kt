package com.mgba.emulator

/**
 * 第2世代（金・銀・クリスタル）の DV と記録・セーブ解析。
 *
 * 出典（仕様として読んだ公開資料。コードの複写はしていない）:
 * - Bulbapedia "Individual values"（DV の定義、HP DV の導出、性別・色違い・アンノーン文字の規則と計算例）
 * - Bulbapedia "Hidden Power (move)/Calculation"（第2世代のタイプ・威力式と Shellder の計算例）
 * - Bulbapedia "Pokémon data structure (Generation II)"（手持ち48B/ボックス32B の欄配置、DV の格納順）
 * - Bulbapedia "Save data structure (Generation II)"（英語版セーブのオフセット表。
 *   日本語版はボックス数・サイズが異なり、日本語版クリスタルは 64KiB）
 * - Bulbapedia "Character encoding (Generation II)"（日本語版の文字表を全行読んで転記。
 *   https://bulbapedia.bulbagarden.net/wiki/Character_encoding_(Generation_II) の Japanese 表）
 * - 日本語版オフセットは実セーブ実測（~/workspace/.mgba-poke/verify-gen2/JP-OFFSETS.md）:
 *   プレイヤー ID 0x2009・名前 0x200B（最大5文字+0x50、6バイト欄）、チェックサム 0x2D0D
 *   （u16LE = sum(0x2009..0x2D0C)）、金銀の手持ち 0x283E／記録 0x2846／親名 0x2966／
 *   ニックネーム 0x298A、クリスタルの手持ち 0x281A／記録 0x2822／親名 0x2942／
 *   ニックネーム 0x2966。ボックス内記録・現在ボックス番号は未観測のため日本語版では
 *   ボックスを表示しない。
 *
 * 日本語版は [Gen2Variant] で明示的に選んだときだけそのレイアウトで読む。
 * 変種と合わないセーブは英語版レイアウトへ落とさず、明示的に失敗させる。
 */

/** 第2世代の DV（0..15）。HP は他4つから導出されるため保持しない。 */
data class DvSet(val atk: Int, val def: Int, val spe: Int, val spc: Int) {
    val hp: Int get() = Gen2Formulas.hpDv(this)
}

object Gen2Formulas {
    /**
     * HP DV = 他4 DV の最下位ビットを Atk,Def,Spe,Spc の順に並べた4ビット値
     * （奇数なら Atk +8, Def +4, Spe +2, Spc +1）。出典: Bulbapedia "Individual values"。
     */
    fun hpDv(dv: DvSet): Int =
        ((dv.atk and 1) shl 3) or ((dv.def and 1) shl 2) or
            ((dv.spe and 1) shl 1) or (dv.spc and 1)

    /** 色違い: Def=Spe=Spc=10 かつ Atk ∈ {2,3,6,7,10,11,14,15}。 */
    fun isShiny(dv: DvSet): Boolean =
        dv.def == 10 && dv.spe == 10 && dv.spc == 10 &&
            dv.atk in intArrayOf(2, 3, 6, 7, 10, 11, 14, 15)

    /**
     * 第2世代めざめるパワー（Bulbapedia の式と Shellder 例で検証）:
     * タイプ = 4*(Atk mod 4) + (Def mod 4)（0..15、タイプ表は第3世代と共通）。
     * 威力 = floor((5*(v + 2w + 4x + 8y) + Z) / 2) + 31。
     *  v,w,x,y は各 DV の最上位ビット（8以上で1）で v=Spc, w=Spe, x=Def, y=Atk。Z = Spc mod 4。
     * 例: HP2/Atk10/Def10/Spe13/Spc8 → タイプ 10（くさ）、威力 68。
     */
    fun hiddenPower(dv: DvSet): HiddenPower {
        val type = 4 * (dv.atk % 4) + (dv.def % 4)
        val v = if (dv.spc >= 8) 1 else 0
        val w = if (dv.spe >= 8) 1 else 0
        val x = if (dv.def >= 8) 1 else 0
        val y = if (dv.atk >= 8) 1 else 0
        val z = dv.spc % 4
        val power = (5 * (v + 2 * w + 4 * x + 8 * y) + z) / 2 + 31
        return HiddenPower(type, power)
    }

    /**
     * 性別: 攻撃 DV が種族の「メスになる攻撃 DV の上限」以下ならメス。
     * ratio として渡すのは上限値そのもの（例: オス:メス=7:1 の種族は 1、3:1 は 3、
     * 1:1 は 7、1:3 は 11、メスのみは 15）。オスのみは -1、性別不明は null を渡し、
     * その場合は null を返す（呼び出し側で扱う）。種族ごとの比の表は本ライブラリに埋め込まない。
     */
    enum class Gender { MALE, FEMALE }
    fun gender(dv: DvSet, maxFemaleAttackDv: Int?): Gender? {
        if (maxFemaleAttackDv == null) return null
        if (maxFemaleAttackDv < 0) return Gender.MALE
        return if (dv.atk <= maxFemaleAttackDv) Gender.FEMALE else Gender.MALE
    }

    /**
     * アンノーンの文字: 各 DV の中央2ビット（ビット1-2）を Atk,Def,Spe,Spc の順に
     * 並べた8ビット値を10で割った商（0..25）が A..Z に対応する。
     * 検証例（Bulbapedia）: Atk10 Def9 Spe1 Spc14 → 結合 67 → 6 → 'G'。
     */
    fun unownLetter(dv: DvSet): Char {
        fun mid(v: Int) = (v shr 1) and 0x3
        val combined = (mid(dv.atk) shl 6) or (mid(dv.def) shl 4) or
            (mid(dv.spe) shl 2) or mid(dv.spc)
        return 'A' + (combined / 10)
    }
    fun unownCombinedValue(dv: DvSet): Int {
        fun mid(v: Int) = (v shr 1) and 0x3
        return (mid(dv.atk) shl 6) or (mid(dv.def) shl 4) or
            (mid(dv.spe) shl 2) or mid(dv.spc)
    }
}

/** 第2世代の個体記録（手持ち48B / ボックス32B）の復号結果。 */
data class Gen2Pokemon(
    val species: Int, // 第2世代は全国図鑑番号そのもの（1..251）
    val heldItem: Int,
    val moves: List<Int>,
    val otId: Int,
    val experience: Int,
    val evs: List<Int>, // HP, Atk, Def, Spe, Spc（各 u16 BE）
    val dvs: DvSet,
    val pp: List<Int>,
    val friendship: Int,
    val pokerus: Int,
    val caughtData: Int,
    val level: Int,
    // 手持ち形式（48B）のみ
    val status: Int? = null,
    val currentHp: Int? = null,
    val stats: List<Int>? = null, // 最大HP, Atk, Def, Spe, SpA, SpD
    var nickname: String = "",
    var otName: String = "",
) {
    val isShiny: Boolean get() = Gen2Formulas.isShiny(dvs)
    val hiddenPower: HiddenPower get() = Gen2Formulas.hiddenPower(dvs)
}

object Gen2PokemonCodec {
    const val PARTY_SIZE = 48
    const val BOX_SIZE = 32

    /** DV は 0x15 の u16 BE に Atk,Def,Spe,Spc の順で4ビットずつ格納される。 */
    fun decode(record: ByteArray, offset: Int = 0, partyFormat: Boolean = false): Gen2Pokemon {
        require(offset + BOX_SIZE <= record.size) { "記録が32バイト未満です" }
        val dvWord = PokeBytes.u16be(record, offset + 0x15)
        val dvs = DvSet(
            atk = (dvWord shr 12) and 0xF,
            def = (dvWord shr 8) and 0xF,
            spe = (dvWord shr 4) and 0xF,
            spc = dvWord and 0xF,
        )
        val hasParty = partyFormat && offset + PARTY_SIZE <= record.size
        return Gen2Pokemon(
            species = PokeBytes.u8(record, offset + 0x00),
            heldItem = PokeBytes.u8(record, offset + 0x01),
            moves = (0 until 4).map { PokeBytes.u8(record, offset + 0x02 + it) },
            otId = PokeBytes.u16be(record, offset + 0x06),
            experience = PokeBytes.u24be(record, offset + 0x08),
            evs = (0 until 5).map { PokeBytes.u16be(record, offset + 0x0B + it * 2) },
            dvs = dvs,
            pp = (0 until 4).map { PokeBytes.u8(record, offset + 0x17 + it) },
            friendship = PokeBytes.u8(record, offset + 0x1B),
            pokerus = PokeBytes.u8(record, offset + 0x1C),
            caughtData = PokeBytes.u16be(record, offset + 0x1D),
            level = PokeBytes.u8(record, offset + 0x1F),
            status = if (hasParty) PokeBytes.u8(record, offset + 0x20) else null,
            currentHp = if (hasParty) PokeBytes.u16be(record, offset + 0x22) else null,
            stats = if (hasParty) (0 until 6).map { PokeBytes.u16be(record, offset + 0x24 + it * 2) } else null,
        )
    }
}

/** 第2世代セーブのテキスト（英語版の主要文字のみ。他は '?' に落とす簡易デコード）。 */
object Gen2Text {
    fun decode(bytes: ByteArray, offset: Int, length: Int): String {
        val sb = StringBuilder()
        for (i in 0 until length) {
            val c = bytes[offset + i].toInt() and 0xFF
            if (c == 0x50) break
            sb.append(
                when {
                    c == 0x7F -> ' '
                    c in 0x80..0x99 -> 'A' + (c - 0x80)
                    c in 0xA0..0xB9 -> 'a' + (c - 0xA0)
                    c in 0xF6..0xFF -> '0' + (c - 0xF6)
                    else -> '?'
                },
            )
        }
        return sb.toString()
    }
}

/**
 * 第2世代セーブの日本語テキスト。出典: Bulbapedia "Character encoding (Generation II)"
 * の Japanese 表（全行を読んで転記）。0x50 が終端。
 * 0x01–0x5F は同表の注記どおり濁点・半濁点付きかな（基底かな + 結合濁点/半濁点で表す）:
 * 0x01–0x1F はカタカナ 0x81–0x9F + ゛、0x20–0x3F はひらがな 0xB0–0xCF + ゛、
 * 0x40–0x43 はカタカナ 0x99–0x9C + ゜、0x44–0x5F はひらがな 0xCA–0xE5 + ゜。
 */
object Gen2TextJp {
    private val TABLE: Array<String> = Array(256) { "?" }.apply {
        val rows: List<Pair<Int, String>> = listOf(
            0x60 to "█▲?ＤＥＦＧＨＩＶＳＬＭ：ぃぅ",
            0x70 to "「」『』・…ぁぇぉ╔═╗║╚╝ ",
            0x80 to "アイウエオカキクケコサシスセソタ",
            0x90 to "チツテトナニヌネノハヒフホマミム",
            0xA0 to "メモヤユヨラルレロワヲンッャュョ",
            0xB0 to "ィあいうえおかきくけこさしすせそ",
            0xC0 to "たちつてとなにぬねのはひふへほま",
            0xD0 to "みむめもやゆよらリるれろわをんっ",
            0xE0 to "ゃゅょー゜゛？！。ァゥェ▷▶▼♂",
            0xF0 to "円×．／ォ♀０１２３４５６７８９",
        )
        for ((base, row) in rows) {
            require(row.length == 16) { "JP表の行長が16ではありません: $base" }
            for (i in 0 until 16) this[base + i] = row[i].toString()
        }
        this[0x7F] = " "
        // 濁点・半濁点付きかな（基底かな + 結合記号 U+3099/U+309A）
        for (c in 0x01..0x1F) this[c] = this[0x80 + c] + "゙"
        for (c in 0x20..0x3F) this[c] = this[0xB0 + (c - 0x20)] + "゙"
        for (c in 0x40..0x43) this[c] = this[0x99 + (c - 0x40)] + "゚"
        for (c in 0x44..0x5F) this[c] = this[0xB0 + 0x1A + (c - 0x44)] + "゚"
        this[0x02] = "ヴ" // 表では単独字形
    }

    fun decode(bytes: ByteArray, offset: Int, length: Int): String {
        val sb = StringBuilder()
        for (i in 0 until length) {
            val c = bytes[offset + i].toInt() and 0xFF
            if (c == 0x50) break
            sb.append(TABLE[c])
        }
        return sb.toString()
    }
}

enum class Gen2Version { GOLD_SILVER, CRYSTAL }

/**
 * セーブレイアウトの変種。呼び出し側が実行中ゲームのコードから明示的に選ぶ。
 * 変種を誤ると黙って誤読するため、パーサは他変種への代替を一切しない。
 */
enum class Gen2Variant(val version: Gen2Version, val japanese: Boolean) {
    US_GS(Gen2Version.GOLD_SILVER, false),
    US_CRYSTAL(Gen2Version.CRYSTAL, false),
    JP_GS(Gen2Version.GOLD_SILVER, true),
    JP_CRYSTAL(Gen2Version.CRYSTAL, true),
    ;

    companion object {
        /** ゲームコード（GB ヘッダー 0x13F–0x142）→ 変種。対応外は null。 */
        fun forGameCode(gameCode: String?): Gen2Variant? = when (gameCode?.trim()?.uppercase()) {
            "AAUE", "AAXE" -> US_GS
            "BYTE" -> US_CRYSTAL
            "AAUJ", "AAXJ" -> JP_GS
            "BXTJ" -> JP_CRYSTAL
            else -> null
        }
    }
}

data class Gen2Save(
    val version: Gen2Version,
    val playerName: String,
    val playerId: Int,
    val party: List<Gen2Pokemon>,
    val boxes: List<List<Gen2Pokemon>>, // 14箱 × 最大20匹（英語版のみ。日本語版は空）
    val currentBoxNumber: Int, // 0始まり（保存値そのまま。日本語版は未観測のため -1）
    val variant: Gen2Variant = if (version == Gen2Version.CRYSTAL) Gen2Variant.US_CRYSTAL else Gen2Variant.US_GS,
    /** ボックスを読めたか。日本語版は実測が無いため false（ボックスは表示しない）。 */
    val boxesSupported: Boolean = true,
)

sealed class Gen2SaveResult {
    data class Success(val save: Gen2Save) : Gen2SaveResult()
    /** 日本語版と判定したため解析を拒否した（オフセットを推測で読まない）。 */
    data class JapaneseRefused(val reason: String) : Gen2SaveResult()
    data class Invalid(val reason: String) : Gen2SaveResult()
}

object Gen2SaveParser {
    const val INTL_SIZE = 0x8000
    const val JP_CRYSTAL_SIZE = 0x10000

    // 英語版ボックス一覧の先頭オフセット（Bulbapedia の表。金銀・クリスタル共通）
    private val BOX_OFFSETS: IntArray = intArrayOf(
        0x4000, 0x4450, 0x48A0, 0x4CF0, 0x5140, 0x5590, 0x59E0,
        0x6000, 0x6450, 0x68A0, 0x6CF0, 0x7140, 0x7590, 0x79E0,
    )

    /** ポケモンリストを読む: 数, 種族列, 記録列, 親名列, ニックネーム列。名前欄は US=11B / JP=6B。 */
    private fun parsePokemonList(
        bytes: ByteArray, base: Int, capacity: Int, entrySize: Int, partyFormat: Boolean,
        nameLength: Int = 11, japanese: Boolean = false,
    ): List<Gen2Pokemon> {
        val count = PokeBytes.u8(bytes, base).coerceIn(0, capacity)
        val speciesOff = base + 1
        val recordsOff = speciesOff + capacity + 1
        val otNamesOff = recordsOff + capacity * entrySize
        val nickOff = otNamesOff + capacity * nameLength
        val out = ArrayList<Gen2Pokemon>()
        for (i in 0 until count) {
            val mon = Gen2PokemonCodec.decode(bytes, recordsOff + i * entrySize, partyFormat)
            mon.otName = decodeName(bytes, otNamesOff + i * nameLength, nameLength, japanese)
            mon.nickname = decodeName(bytes, nickOff + i * nameLength, nameLength, japanese)
            // 種族はリスト側の種族列を正とする（卵は 0xFD）
            // 0xFD は種族番号ではなく卵の標識（Gen2Pokemon.species は 1..251）なので、
            // 卵のときだけ記録側の実種族を保持し、それ以外は種族列の値を結果へ反映する。
            val listedSpecies = PokeBytes.u8(bytes, speciesOff + i)
            out.add(if (listedSpecies == 0xFD) mon else mon.copy(species = listedSpecies))
        }
        return out
    }

    private fun decodeName(bytes: ByteArray, offset: Int, length: Int, japanese: Boolean): String =
        if (japanese) Gen2TextJp.decode(bytes, offset, length) else Gen2Text.decode(bytes, offset, length)

    /**
     * ポケモンリストの構造検証（種族列の終端 0xFF と各種族の範囲）。
     * 手持ち・ボックス共通の形式に使う。
     * 変種を取り違えたセーブを黙って誤読しないための明示失敗に使う。
     */
    private fun partyListLooksValid(bytes: ByteArray, base: Int, capacity: Int): Boolean {
        val count = PokeBytes.u8(bytes, base)
        if (count > capacity) return false
        for (i in 0 until count) {
            val s = PokeBytes.u8(bytes, base + 1 + i)
            if (s !in 1..251 && s != 0xFD) return false
        }
        return PokeBytes.u8(bytes, base + 1 + count) == 0xFF
    }

    /** 日本語版チェックサム: 0x2D0D の u16LE = sum(0x2009..0x2D0C) & 0xFFFF（実測）。 */
    private fun jpChecksumOk(bytes: ByteArray): Boolean {
        var sum = 0
        for (i in 0x2009..0x2D0C) sum += bytes[i].toInt() and 0xFF
        return (sum and 0xFFFF) == PokeBytes.u16le(bytes, 0x2D0D)
    }

    /**
     * 英語版（US）主チェックサム（Bulbapedia "Save data structure (Generation II)" の
     * Checksums 節・Checksum 1 の位置表）: いずれも u16LE の単純合計。
     * 金銀: sum(0x2009..0x2D68) を 0x2D69 に格納。クリスタル: sum(0x2009..0x2B82) を 0x2D0D に格納。
     * 日本語版と同じく主コピーのみを検証する（副コピーは検証しない）。
     */
    private fun usChecksumOk(bytes: ByteArray, version: Gen2Version): Boolean {
        val end: Int
        val storedOff: Int
        when (version) {
            Gen2Version.GOLD_SILVER -> { end = 0x2D68; storedOff = 0x2D69 }
            Gen2Version.CRYSTAL -> { end = 0x2B82; storedOff = 0x2D0D }
        }
        var sum = 0
        for (i in 0x2009..end) sum += bytes[i].toInt() and 0xFF
        return (sum and 0xFFFF) == PokeBytes.u16le(bytes, storedOff)
    }

    /**
     * 英語版（US）レイアウト専用の解析。
     * オフセット（Bulbapedia の表）: プレイヤー ID は 0x2009 の u16 BE
     * （表では 0x2008 から3バイトの欄として記載）、名前は 0x200B から11バイト。
     * 手持ち一覧: 金銀 0x288A / クリスタル 0x2865。現在のボックス一覧:
     * 金銀 0x2D6C / クリスタル 0x2D10。ボックス番号: 金銀 0x2724 / クリスタル 0x2700
     * （3バイト欄の先頭バイト）。
     * 日本語版クリスタル（64KiB）はサイズで検出して拒否する。32KiB の日本語版は
     * サイズだけでは英語版と区別できないため、本関数は英語版前提であることを明記する。
     */
    fun parse(bytes: ByteArray, version: Gen2Version): Gen2SaveResult {
        // 64KiB 以上は日本語版クリスタル（RTC 尾 48B 付きの 65584B を含む）。
        // 変種 API を使わない旧経路では従来どおり拒否する。
        if (bytes.size >= JP_CRYSTAL_SIZE) {
            return Gen2SaveResult.JapaneseRefused(
                "64KiB のセーブは日本語版クリスタルです。英語版レイアウトでは読みません",
            )
        }
        return parse(bytes, if (version == Gen2Version.CRYSTAL) Gen2Variant.US_CRYSTAL else Gen2Variant.US_GS)
    }

    /**
     * 変種を指定して解析する。サイズは RTC 尾付き（+48B）を許し、先頭の本体だけを読む:
     * GS は 32KiB 本体、JP クリスタルは 64KiB 本体が必要。
     * 変種と合わないセーブは他変種へ落とさず [Gen2SaveResult.Invalid] で明示的に失敗する。
     * 日本語版はチェックサム（実測位置 0x2D0D）を検証し、手持ちはトレーナー+手持ちのみ
     * （ボックスは実測が無いため返さない）。
     */
    fun parse(bytes: ByteArray, variant: Gen2Variant): Gen2SaveResult {
        // US 変種に 64KiB 以上のセーブが来たら日本語版クリスタルとして明示拒否する
        // （先頭 32KiB だけ US として読む黙った誤読をしない）
        if (!variant.japanese && bytes.size >= JP_CRYSTAL_SIZE) {
            return Gen2SaveResult.JapaneseRefused(
                "64KiB のセーブは日本語版クリスタルです。${variant.name} レイアウトでは読みません",
            )
        }
        val bodySize = if (variant == Gen2Variant.JP_CRYSTAL) JP_CRYSTAL_SIZE else INTL_SIZE
        if (bytes.size < bodySize) {
            return Gen2SaveResult.Invalid(
                "サイズ不足: ${bytes.size} バイト（${variant.name} には $bodySize バイト必要）",
            )
        }
        val body = if (bytes.size == bodySize) bytes else bytes.copyOf(bodySize)
        val playerId = PokeBytes.u16be(body, 0x2009)
        return if (variant.japanese) parseJp(body, variant, playerId) else parseUs(body, variant, playerId)
    }

    private fun parseUs(bytes: ByteArray, variant: Gen2Variant, playerId: Int): Gen2SaveResult {
        val playerName = Gen2Text.decode(bytes, 0x200B, 11)
        val partyBase: Int
        val currentBoxBase: Int
        val boxNumberOff: Int
        when (variant.version) {
            Gen2Version.GOLD_SILVER -> { partyBase = 0x288A; currentBoxBase = 0x2D6C; boxNumberOff = 0x2724 }
            Gen2Version.CRYSTAL -> { partyBase = 0x2865; currentBoxBase = 0x2D10; boxNumberOff = 0x2700 }
        }
        if (!usChecksumOk(bytes, variant.version)) {
            return Gen2SaveResult.Invalid("チェックサムが ${variant.name} レイアウトと一致しません（${variant.name} として読めません）")
        }
        if (!partyListLooksValid(bytes, partyBase, 6)) {
            return Gen2SaveResult.Invalid("手持ちリストの構造が ${variant.name} レイアウトと一致しません")
        }
        // ボックス側も最低限の構造検証を行う（個数を丸めるだけでは壊れたセーブを Success にするため）
        for (off in BOX_OFFSETS + currentBoxBase) {
            if (!partyListLooksValid(bytes, off, 20)) {
                return Gen2SaveResult.Invalid("ボックスリストの構造が ${variant.name} レイアウトと一致しません")
            }
        }
        val party = parsePokemonList(bytes, partyBase, 6, Gen2PokemonCodec.PARTY_SIZE, partyFormat = true)
        val boxes = BOX_OFFSETS.map { off ->
            parsePokemonList(bytes, off, 20, Gen2PokemonCodec.BOX_SIZE, partyFormat = false)
        }
        // 現在ボックスの一覧は重複保存されるため、内容の検証用に読むだけ（返却は保存ボックス列を正とする）
        parsePokemonList(bytes, currentBoxBase, 20, Gen2PokemonCodec.BOX_SIZE, partyFormat = false)
        return Gen2SaveResult.Success(
            Gen2Save(
                version = variant.version,
                playerName = playerName,
                playerId = playerId,
                party = party,
                boxes = boxes,
                currentBoxNumber = PokeBytes.u8(bytes, boxNumberOff),
                variant = variant,
                boxesSupported = true,
            ),
        )
    }

    private fun parseJp(bytes: ByteArray, variant: Gen2Variant, playerId: Int): Gen2SaveResult {
        if (!jpChecksumOk(bytes)) {
            return Gen2SaveResult.Invalid("チェックサムが日本語版レイアウトと一致しません（${variant.name} として読めません）")
        }
        // 名前は最大5文字+0x50終端の6バイト欄（実測）
        val playerName = Gen2TextJp.decode(bytes, 0x200B, 6)
        val partyBase = if (variant == Gen2Variant.JP_CRYSTAL) 0x281A else 0x283E
        if (!partyListLooksValid(bytes, partyBase, 6)) {
            return Gen2SaveResult.Invalid("手持ちリストの構造が ${variant.name} レイアウトと一致しません")
        }
        val party = parsePokemonList(
            bytes, partyBase, 6, Gen2PokemonCodec.PARTY_SIZE,
            partyFormat = true, nameLength = 6, japanese = true,
        )
        return Gen2SaveResult.Success(
            Gen2Save(
                version = variant.version,
                playerName = playerName,
                playerId = playerId,
                party = party,
                boxes = emptyList(),
                currentBoxNumber = -1, // 現在ボックス番号のオフセットは未観測
                variant = variant,
                boxesSupported = false, // ボックス内記録は未観測のため表示しない
            ),
        )
    }
}
