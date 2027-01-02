package com.mgba.emulator

/**
 * 第3世代の文字コード・個体記録（PK3）・セーブ（SAV3）解析。
 *
 * 出典（仕様として読んだ公開資料。コードの複写はしていない）:
 * - Bulbapedia "Character encoding (Generation III)"
 *   （日本語表・国際表を全行読んで転記。0xFF が終端、固定長欄は 0x00 埋め）
 * - Bulbapedia "Pokémon data structure (Generation III)"（80B/100B 記録の欄配置）
 * - Bulbapedia "Pokémon data substructures (Generation III)"
 *   （G/A/E/M 各12B の欄配置、PID % 24 の24通り順序表、XOR 暗号化、チェックサム、
 *    M 欄の IV/タマゴ/特性ビット配置）
 * - Bulbapedia "Save data structure (Generation III)"
 *   （セクション表・サイズ表・フッタ・チェックサム式・セクション0/1/5-13 のオフセット）
 * - reverseengineering.wiki "Format:Pokémon Generation 3 save file"
 *   （PKHeX 方式: セクションはフッタ ID で探す、スロットはセクタ0のカウンタで決める、
 *    同値なら A、日本語判定は small object 先頭から 6 の u16 == 0）
 */

/** 第3世代の文字列デコード。名前欄（終端 0xFF、残り 0x00 埋め）専用。 */
object Gen3Text {
    // 日本語表（Bulbapedia の表を行ごとに転記。0x00 は空白として扱う）
    private val JP_TABLE: String =
        " あいうえおかきくけこさしすせそ" +
        "たちつてとなにぬねのはひふへほま" +
        "みむめもやゆよらりるれろわをんぁ" +
        "ぃぅぇぉゃゅょがぎぐげござじずぜ" +
        "ぞだぢづでどばびぶべぼぱぴぷぺぽ" +
        "っアイウエオカキクケコサシスセソ" +
        "タチツテトナニヌネノハヒフヘホマ" +
        "ミムメモヤユヨラリルレロワヲンァ" +
        "ィゥェォャュョガギグゲゴザジズゼ" +
        "ゾダヂヅデドバビブベボパピプペポ" +
        "ッ０１２３４５６７８９！？。ー・" +
        "‥『』「」♂♀円．×／ＡＢＣＤＥ" +
        "ＦＧＨＩＪＫＬＭＮＯＰＱＲＳＴＵ" +
        "ＶＷＸＹＺａｂｃｄｅｆｇｈｉｊｋ" +
        "ｌｍｎｏｐｑｒｓｔｕｖｗｘｙｚ►" +
        "：ÄÖÜäöü" + " ".repeat(9)

    // 国際表（英語版 Emerald の表。複合グリフは文字列で保持し、未使用値は空白）
    private val INTL_TABLE: Array<String> = Array(256) { " " }.apply {
        val rows: List<Pair<Int, String>> = listOf(
            0x01 to "À", 0x02 to "Á", 0x03 to "Â", 0x04 to "Ç", 0x05 to "È",
            0x06 to "É", 0x07 to "Ê", 0x08 to "Ë", 0x09 to "Ì", 0x0B to "Î",
            0x0C to "Ï", 0x0D to "Ò", 0x0E to "Ó", 0x0F to "Ô",
            0x10 to "Œ", 0x11 to "Ù", 0x12 to "Ú", 0x13 to "Û", 0x14 to "Ñ",
            0x15 to "ß", 0x16 to "à", 0x17 to "á", 0x19 to "ç", 0x1A to "è",
            0x1B to "é", 0x1C to "ê", 0x1D to "ë", 0x1E to "ì",
            0x20 to "î", 0x21 to "ï", 0x22 to "ò", 0x23 to "ó", 0x24 to "ô",
            0x25 to "œ", 0x26 to "ù", 0x27 to "ú", 0x28 to "û", 0x29 to "ñ",
            0x2A to "º", 0x2B to "ª", 0x2C to "ᵉʳ", 0x2D to "&", 0x2E to "+",
            0x34 to "Lv", 0x35 to "=", 0x36 to ";",
            0x51 to "¿", 0x52 to "¡", 0x53 to "PK", 0x54 to "MN",
            0x5A to "Í", 0x5B to "%", 0x5C to "(", 0x5D to ")",
            0x68 to "â", 0x6F to "í",
            0x79 to "↑", 0x7A to "↓", 0x7B to "←", 0x7C to "→",
            0x84 to "ᵉ", 0x85 to "<", 0x86 to ">",
            0xA0 to "ᵉʳ",
            0xAB to "!", 0xAC to "?", 0xAD to ".", 0xAE to "-", 0xAF to "･",
            0xB0 to "‥", 0xB1 to "“", 0xB2 to "”", 0xB3 to "‘", 0xB4 to "'",
            0xB5 to "♂", 0xB6 to "♀", 0xB7 to "$", 0xB8 to ",", 0xB9 to "×", 0xBA to "/",
            0xF0 to ":", 0xF1 to "Ä", 0xF2 to "Ö", 0xF3 to "Ü",
            0xF4 to "ä", 0xF5 to "ö", 0xF6 to "ü",
        )
        for ((code, s) in rows) this[code] = s
        for (i in 0..9) this[0xA1 + i] = ('0' + i).toString()
        for (i in 0..25) this[0xBB + i] = ('A' + i).toString() // BB..D4 = A..Z
        for (i in 0..25) this[0xD5 + i] = ('a' + i).toString() // D5..EE = a..z
        this[0xEF] = "►"
    }

    fun decode(bytes: ByteArray, offset: Int, length: Int, japanese: Boolean): String {
        val sb = StringBuilder()
        for (i in 0 until length) {
            val c = bytes[offset + i].toInt() and 0xFF
            if (c == 0xFF) break
            if (japanese) {
                sb.append(if (c < JP_TABLE.length) JP_TABLE[c] else ' ')
            } else {
                sb.append(INTL_TABLE[c])
            }
        }
        return sb.toString().trimEnd(' ', '　')
    }

    fun decode(bytes: ByteArray, japanese: Boolean): String =
        decode(bytes, 0, bytes.size, japanese)
}

/** 第3世代の個体記録（80B ボックス形式 / 100B 手持ち形式）の復号結果。 */
data class Gen3Pokemon(
    val pid: Int,
    val otId: Int,
    val nickname: String,
    val language: Int,
    val otName: String,
    val markings: Int,
    val checksumStored: Int,
    val checksumValid: Boolean,
    val speciesInternal: Int,
    val heldItem: Int,
    val experience: Int,
    val ppBonuses: Int,
    val friendship: Int,
    val moves: List<Int>,
    val pp: List<Int>,
    val evs: IvSet,
    val contest: List<Int>, // かっこよさ, うつくしさ, かわいさ, かしこさ, たくましさ, 毛づや
    val pokerus: Int,
    val metLocation: Int,
    val levelMet: Int,
    val gameOfOrigin: Int,
    val ball: Int,
    val otGenderFemale: Boolean,
    val ivs: IvSet,
    val isEgg: Boolean,
    val abilityBit: Int,
    val ribbons: Int,
    // 手持ち形式（100B）のみ。ボックス形式では null
    val partyLevel: Int? = null,
    val partyStatus: Long? = null,
    val currentHp: Int? = null,
    val stats: List<Int>? = null, // 最大HP, 攻撃, 防御, 素早さ, 特攻, 特防
    /**
     * セーブ由来の個体について、その記録が属するセクションのチェックサムが
     * 合っていたかどうか。愛称（記録 0x08）と手持ちレベル（0x54）は記録
     * チェックサム（復号48B のみ対象）の外にあるため、表示側はこの値も
     * 門番にする。セーブパーサだけが実値を入れ、セクションという概念の
     * 無いライブ RAM 由来の個体は既定の true（従来どおり門番なし）。
     */
    val sectionChecksumOk: Boolean = true,
) {
    val tid: Int get() = otId and 0xFFFF
    val sid: Int get() = (otId ushr 16) and 0xFFFF
    val isEmpty: Boolean get() = speciesInternal == 0
    val nature: Int get() = Gen3Formulas.natureOf(pid)
    val speciesNational: Int get() = PokeData.gen3InternalToNational(speciesInternal)
    fun speciesName(japanese: Boolean): String =
        PokeData.speciesNameByGen3Internal(speciesInternal, japanese)
    fun shinyKind(): Gen3Formulas.ShinyKind = Gen3Formulas.shinyKind(pid, tid, sid)
    val hiddenPower: HiddenPower get() = Gen3Formulas.hiddenPowerGen3(ivs)
}

object Gen3PokemonCodec {
    const val BOX_SIZE = 80
    const val PARTY_SIZE = 100

    /** PID % 24 で決まるサブ構造の格納順（G=育成, A=技, E=努力値・コンディション, M=その他）。 */
    val SUBSTRUCTURE_ORDERS: List<String> = listOf(
        "GAEM", "GAME", "GEAM", "GEMA", "GMAE", "GMEA",
        "AGEM", "AGME", "AEGM", "AEMG", "AMGE", "AMEG",
        "EGAM", "EGMA", "EAGM", "EAMG", "EMGA", "EMAG",
        "MGAE", "MGEA", "MAGE", "MAEG", "MEGA", "MEAG",
    )

    /** 復号済みデータ48B（論理順 G,A,E,M の連結）に対するチェックサム（u16 ワード合計 mod 0x10000）。 */
    fun checksumOfDecryptedData(data48: ByteArray): Int {
        var sum = 0
        for (i in 0 until 24) sum += PokeBytes.u16le(data48, i * 2)
        return sum and 0xFFFF
    }

    /** partyFormat=true のときだけ 100B 形式の手持ち追加欄（0x50 以降）を読む。 */
    fun decode(record: ByteArray, offset: Int = 0, partyFormat: Boolean = false): Gen3Pokemon {
        require(offset + BOX_SIZE <= record.size) { "記録が80バイト未満です" }
        val pid = PokeBytes.u32leInt(record, offset + 0x00)
        val otId = PokeBytes.u32leInt(record, offset + 0x04)
        val language = PokeBytes.u8(record, offset + 0x12)
        val japanese = language == 1
        val nickname = Gen3Text.decode(record, offset + 0x08, 10, japanese)
        val otName = Gen3Text.decode(record, offset + 0x14, 7, japanese)
        val markings = PokeBytes.u8(record, offset + 0x1B)
        val checksumStored = PokeBytes.u16le(record, offset + 0x1C)

        // 暗号化データ 48B を XOR 復号（鍵 = PID ^ OT ID、u32 ワード単位）
        val key = pid xor otId
        val decrypted = ByteArray(48)
        for (w in 0 until 12) {
            val word = PokeBytes.u32leInt(record, offset + 0x20 + w * 4) xor key
            PokeBytes.putU32le(decrypted, w * 4, word.toLong() and 0xFFFFFFFFL)
        }
        val checksumValid = checksumOfDecryptedData(decrypted) == checksumStored

        // 格納順に従って論理サブ構造 G/A/E/M へ振り分け
        val order = SUBSTRUCTURE_ORDERS[((pid.toLong() and 0xFFFFFFFFL) % 24L).toInt()]
        val subs = HashMap<Char, ByteArray>()
        for (k in 0 until 4) {
            subs[order[k]] = decrypted.copyOfRange(k * 12, k * 12 + 12)
        }
        val g = subs['G']!!; val a = subs['A']!!; val e = subs['E']!!; val m = subs['M']!!

        val ivWord = PokeBytes.u32le(m, 4)
        val ivs = IvSet(
            hp = (ivWord and 0x1F).toInt(),
            atk = ((ivWord shr 5) and 0x1F).toInt(),
            def = ((ivWord shr 10) and 0x1F).toInt(),
            spe = ((ivWord shr 15) and 0x1F).toInt(),
            spa = ((ivWord shr 20) and 0x1F).toInt(),
            spd = ((ivWord shr 25) and 0x1F).toInt(),
        )
        val origins = PokeBytes.u16le(m, 2)
        val hasParty = partyFormat && offset + PARTY_SIZE <= record.size
        return Gen3Pokemon(
            pid = pid, otId = otId, nickname = nickname, language = language,
            otName = otName, markings = markings,
            checksumStored = checksumStored, checksumValid = checksumValid,
            speciesInternal = PokeBytes.u16le(g, 0),
            heldItem = PokeBytes.u16le(g, 2),
            experience = PokeBytes.u32le(g, 4).toInt(),
            ppBonuses = PokeBytes.u8(g, 8),
            friendship = PokeBytes.u8(g, 9),
            moves = (0 until 4).map { PokeBytes.u16le(a, it * 2) },
            pp = (0 until 4).map { PokeBytes.u8(a, 8 + it) },
            evs = IvSet(
                PokeBytes.u8(e, 0), PokeBytes.u8(e, 1), PokeBytes.u8(e, 2),
                PokeBytes.u8(e, 3), PokeBytes.u8(e, 4), PokeBytes.u8(e, 5),
            ),
            contest = (0 until 6).map { PokeBytes.u8(e, 6 + it) },
            pokerus = PokeBytes.u8(m, 0),
            metLocation = PokeBytes.u8(m, 1),
            levelMet = origins and 0x7F,
            gameOfOrigin = (origins shr 7) and 0xF,
            ball = (origins shr 11) and 0xF,
            otGenderFemale = ((origins shr 15) and 1) == 1,
            ivs = ivs,
            isEgg = ((ivWord shr 30) and 1L) == 1L,
            abilityBit = ((ivWord shr 31) and 1L).toInt(),
            ribbons = PokeBytes.u32leInt(m, 8),
            partyLevel = if (hasParty) PokeBytes.u8(record, offset + 0x54) else null,
            partyStatus = if (hasParty) PokeBytes.u32le(record, offset + 0x50) else null,
            currentHp = if (hasParty) PokeBytes.u16le(record, offset + 0x56) else null,
            stats = if (hasParty) (0 until 6).map { PokeBytes.u16le(record, offset + 0x58 + it * 2) } else null,
        )
    }
}

/** SAV3 のゲーム種別（手持ちオフセットが異なる）。 */
enum class Sav3Variant { RUBY_SAPPHIRE_EMERALD, FIRERED_LEAFGREEN }

data class Sav3Trainer(
    val name: String,
    val gender: Int,
    val tid: Int,
    val sid: Int,
    val isJapanese: Boolean,
)

data class Sav3Save(
    val slot: Int, // 0 = A, 1 = B
    val saveCounter: Long,
    val variant: Sav3Variant,
    val trainer: Sav3Trainer,
    val party: List<Gen3Pokemon>,
    val boxes: List<List<Gen3Pokemon>>, // 14箱 × 30匹（空きは speciesInternal == 0）
    val currentBox: Int,
    val sectionChecksumOk: Map<Int, Boolean>,
) {
    /**
     * トレーナー情報（名前・TID・SID・言語）はセクション0にだけ入っているため、
     * そのセクションのチェックサムが合うときだけ本物として扱える。
     * 個体側の checksumValid と同じ歯止めを ID 側にも効かせるための判定。
     */
    val trainerChecksumOk: Boolean get() = sectionChecksumOk[0] == true
}

sealed class Sav3Result {
    data class Success(val save: Sav3Save) : Sav3Result()
    data class Invalid(val reason: String) : Sav3Result()
}

object Sav3Parser {
    const val FILE_SIZE = 0x20000
    const val SECTOR_SIZE = 0x1000
    const val SECTOR_DATA_SIZE = 0xF80
    const val SIGNATURE: Long = 0x08012025L

    /** セクション ID ごとのチェックサム対象バイト数（Bulbapedia のサイズ表）。 */
    val SECTION_SIZES: IntArray = intArrayOf(
        3884, 3968, 3968, 3968, 3848, 3968, 3968, 3968, 3968, 3968, 3968, 3968, 3968, 2000,
    )

    /** セクタチェックサム: 対象範囲を u32 LE ワードで加算（32ビットで折り返し）し、上位16+下位16 に畳む。 */
    fun sectorChecksum(data: ByteArray, offset: Int, size: Int): Int {
        var sum = 0L
        var i = 0
        while (i + 4 <= size) {
            sum = (sum + PokeBytes.u32le(data, offset + i)) and 0xFFFFFFFFL
            i += 4
        }
        return (((sum ushr 16) + (sum and 0xFFFFL)) and 0xFFFFL).toInt()
    }

    private class Sector(val id: Int, val data: ByteArray, val counter: Long, val checksumOk: Boolean)

    private fun readSlot(bytes: ByteArray, slot: Int): Map<Int, Sector>? {
        val baseSector = slot * 14
        val map = HashMap<Int, Sector>()
        for (s in 0 until 14) {
            val base = (baseSector + s) * SECTOR_SIZE
            if (base + SECTOR_SIZE > bytes.size) return null
            val sig = PokeBytes.u32le(bytes, base + 0xFF8)
            if (sig != SIGNATURE) continue
            val id = PokeBytes.u16le(bytes, base + 0xFF4)
            if (id !in 0..13) continue
            val stored = PokeBytes.u16le(bytes, base + 0xFF6)
            val calc = sectorChecksum(bytes, base, SECTION_SIZES[id])
            val counter = PokeBytes.u32le(bytes, base + 0xFFC)
            val data = bytes.copyOfRange(base, base + SECTOR_DATA_SIZE)
            // 同一 ID が重複した場合はカウンタの大きい方を残す
            val prev = map[id]
            if (prev == null || counter >= prev.counter) {
                map[id] = Sector(id, data, counter, stored == calc)
            }
        }
        return if (map.size == 14) map else null
    }

    /**
     * 連結済みブロック内の [start] から [length] バイトの範囲が属する
     * セクション（[firstSection] を先頭とする、1セクション = [SECTOR_DATA_SIZE]
     * バイトの並び）すべてのチェックサムが合っているか。記録がセクション
     * 境界をまたぐ場合は、またぐ両方のセクションが合うことを要求する。
     */
    private fun rangeSectionsOk(
        slotMap: Map<Int, Sector>, firstSection: Int, start: Int, length: Int,
    ): Boolean {
        if (length <= 0) return true
        val first = start / SECTOR_DATA_SIZE
        val last = (start + length - 1) / SECTOR_DATA_SIZE
        return (first..last).all { slotMap.getValue(firstSection + it).checksumOk }
    }

    private fun concat(slotMap: Map<Int, Sector>, ids: IntRange, lastSize: Int? = null): ByteArray {
        val out = java.io.ByteArrayOutputStream()
        for (id in ids) {
            val sec = slotMap.getValue(id)
            val n = if (lastSize != null && id == ids.last) lastSize else SECTOR_DATA_SIZE
            out.write(sec.data, 0, n)
        }
        return out.toByteArray()
    }

    /**
     * 128KiB の .sav を解析する。variant が null の場合は自動判定
     * （セクション0 の 0xAC にあるゲームコードが 1 なら FRLG、それ以外は RSE）。
     * 手持ちオフセット: RSE は SaveBlock1 の 0x234（数, u32）/0x238（一覧）、
     * FRLG は 0x34（数）/0x38（一覧）— Bulbapedia のセクション1表による。
     */
    fun parse(bytes: ByteArray, variant: Sav3Variant? = null): Sav3Result {
        if (bytes.size < FILE_SIZE) {
            return Sav3Result.Invalid("サイズ不足: ${bytes.size} バイト（128KiB 必要）")
        }
        // mGBA は RTC 搭載タイトル（RS/エメラルド）で末尾に 16B の RTC 尾を付ける
        // （131088B ファイルになる。同梱 mGBA の GBASavedataRTCWrite）。
        // セクタは先頭 128KiB 内に全てあるため、尾は切り捨てて読む。
        val bytes = if (bytes.size == FILE_SIZE) bytes else bytes.copyOf(FILE_SIZE)
        val slotA = readSlot(bytes, 0)
        val slotB = readSlot(bytes, 1)
        if (slotA == null && slotB == null) {
            return Sav3Result.Invalid("有効なスロットがありません（署名またはセクション不足）")
        }
        val chosenSlot: Int
        val slotMap: Map<Int, Sector>
        if (slotA != null && slotB != null) {
            val counterA = slotA.getValue(0).counter
            val counterB = slotB.getValue(0).counter
            // PKHeX 方式: セクタ0（セクション0）のカウンタが大きい方。同値なら A。
            if (counterB > counterA) { chosenSlot = 1; slotMap = slotB }
            else { chosenSlot = 0; slotMap = slotA }
        } else if (slotA != null) {
            chosenSlot = 0; slotMap = slotA
        } else {
            chosenSlot = 1; slotMap = slotB!!
        }

        val block2 = slotMap.getValue(0).data // セクション0（トレーナー情報）
        val isJapanese = PokeBytes.u16le(block2, 6) == 0
        val otId = PokeBytes.u32le(block2, 0x0A)
        val trainer = Sav3Trainer(
            name = Gen3Text.decode(block2, 0, 7, isJapanese),
            gender = PokeBytes.u8(block2, 0x08),
            tid = (otId and 0xFFFF).toInt(),
            sid = ((otId ushr 16) and 0xFFFF).toInt(),
            isJapanese = isJapanese,
        )
        val resolvedVariant = variant ?: if (PokeBytes.u32le(block2, 0xAC) == 1L) {
            Sav3Variant.FIRERED_LEAFGREEN
        } else {
            Sav3Variant.RUBY_SAPPHIRE_EMERALD
        }

        val block1 = concat(slotMap, 1..4)
        val countOff: Int; val listOff: Int
        when (resolvedVariant) {
            Sav3Variant.RUBY_SAPPHIRE_EMERALD -> { countOff = 0x234; listOff = 0x238 }
            Sav3Variant.FIRERED_LEAFGREEN -> { countOff = 0x34; listOff = 0x38 }
        }
        val partyCount = PokeBytes.u32le(block1, countOff).toInt().coerceIn(0, 6)
        val party = (0 until partyCount).map { i ->
            val offset = listOff + i * Gen3PokemonCodec.PARTY_SIZE
            Gen3PokemonCodec.decode(block1, offset, partyFormat = true)
                .copy(
                    sectionChecksumOk = rangeSectionsOk(
                        slotMap, 1, offset, Gen3PokemonCodec.PARTY_SIZE,
                    ),
                )
        }

        val storage = concat(slotMap, 5..13, lastSize = SECTION_SIZES[13])
        val currentBox = PokeBytes.u32le(storage, 0).toInt()
        val boxes = (0 until 14).map { box ->
            (0 until 30).map { slot ->
                val idx = box * 30 + slot
                val offset = 4 + idx * Gen3PokemonCodec.BOX_SIZE
                Gen3PokemonCodec.decode(storage, offset)
                    .copy(
                        sectionChecksumOk = rangeSectionsOk(
                            slotMap, 5, offset, Gen3PokemonCodec.BOX_SIZE,
                        ),
                    )
            }
        }
        return Sav3Result.Success(
            Sav3Save(
                slot = chosenSlot,
                saveCounter = slotMap.getValue(0).counter,
                variant = resolvedVariant,
                trainer = trainer,
                party = party,
                boxes = boxes,
                currentBox = currentBox,
                sectionChecksumOk = (0..13).associateWith { slotMap.getValue(it).checksumOk },
            ),
        )
    }
}
