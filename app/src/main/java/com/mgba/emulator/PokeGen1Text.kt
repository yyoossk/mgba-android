package com.mgba.emulator

/**
 * 第 1 世代の文字コード表と名前文字列の相互変換。純粋 Kotlin・Android 非依存。
 *
 * 出典：調査文書 ~/workspace/.mgba-poke/research/gen1-charmaps.md（以下「文字コード文書」）。
 * - 終端／パディングは 0x50（§0）。名前欄の幅は EN 11 バイト、JP 6 バイト（§0）。
 * - 0x00 は null／エラーコードで、名前文字列の中では使わない（§0）。
 * - 制御コード 0x49–0x5F は文字として表現しない（§3）。変換表に無いバイト／文字は
 *   「位置付きの失敗」で返し、決して黙って代用しない。
 * - 西洋どうし以外（JP↔西洋）の変換は壊れる（§0）ので、表は版ごとに分離する。
 */

/** 文字コード表のバリエーション（文字コード文書 §1 / §1a / §1b / §2） */
enum class Gen1CharMapVariant {
    /** 英語／西洋ベースライン（§1） */
    EN,
    /** フランス語＋ドイツ語（§1a。EN との差分のみ上書き） */
    FR_DE,
    /** イタリア語＋スペイン語（§1b。EN との差分のみ上書き） */
    IT_ES,
    /** 日本語（§2） */
    JP
}

sealed class Gen1DecodeResult {
    /** terminated = 0x50 終端が見つかった（固定長欄の通常形） */
    data class Success(val text: String, val terminated: Boolean) : Gen1DecodeResult()
    /** position = 表現できないバイトの位置（入力バイト列内） */
    data class Unrepresentable(val position: Int, val byteValue: Int) : Gen1DecodeResult()
}

sealed class Gen1EncodeResult {
    data class Success(val bytes: ByteArray) : Gen1EncodeResult() {
        override fun equals(other: Any?): Boolean =
            other is Success && bytes.contentEquals(other.bytes)
        override fun hashCode(): Int = bytes.contentHashCode()
    }
    /** position = 表現できない文字の位置（入力文字列内、UTF-16 インデックス） */
    data class Unrepresentable(val position: Int, val char: Char) : Gen1EncodeResult()
    /** 固定長欄に収まらない */
    data class TooLong(val length: Int, val maxLength: Int) : Gen1EncodeResult()
}

object PokeGen1Text {

    /** 文字列終端／パディング（文字コード文書 §0） */
    const val TERMINATOR: Int = 0x50

    /** 名前欄の幅：EN 11 バイト（§0、NAME_LENGTH） */
    const val NAME_FIELD_EN: Int = 11

    /** 名前欄の幅：JP 6 バイト = 5 文字＋終端（§0、NAME_LENGTH_JP） */
    const val NAME_FIELD_JP: Int = 6

    fun nameFieldLength(variant: Gen1CharMapVariant): Int =
        if (variant == Gen1CharMapVariant.JP) NAME_FIELD_JP else NAME_FIELD_EN

    // ================= 表の構築 =================

    /** 西洋ベースライン（§1）。複数文字トークン（PK / MN / 'd 等）は 1 バイトに割り当てる。 */
    private fun buildWesternBase(): MutableMap<Int, String> {
        val m = HashMap<Int, String>()
        // 0x60–0x6C 全角英字ほか、0x6D '：'、0x6E 'ぃ'、0x6F 'ぅ'（§1 行 0x6_）
        val row6 = "ＡＢＣＤＥＦＧＨＩＶＳＬＭ"
        for (i in row6.indices) m[0x60 + i] = row6[i].toString()
        m[0x6D] = "："; m[0x6E] = "ぃ"; m[0x6F] = "ぅ"
        // 0x70–0x7E 記号、0x7F 空白（§1 行 0x7_）
        val row7 = listOf("‘", "’", "“", "”", "・", "…", "ぁ", "ぇ", "ぉ", "╔", "═", "╗", "║", "╚", "╝")
        for (i in row7.indices) m[0x70 + i] = row7[i]
        m[0x7F] = " "
        // 0x80–0x99 A–Z、0xA0–0xB9 a–z（§1）
        for (i in 0 until 26) {
            m[0x80 + i] = ('A' + i).toString()
            m[0xA0 + i] = ('a' + i).toString()
        }
        // 0x9A–0x9F ( ) : ; [ ]（§1 行 0x9_）
        val punct9 = listOf("(", ")", ":", ";", "[", "]")
        for (i in punct9.indices) m[0x9A + i] = punct9[i]
        // 0xBA é、0xBB–0xBF 'd 'l 's 't 'v（§1 注記）
        m[0xBA] = "é"
        val contractions = listOf("'d", "'l", "'s", "'t", "'v")
        for (i in contractions.indices) m[0xBB + i] = contractions[i]
        // 0xE0–0xEF（§1 行 0xE_）。'.' は復号では 0xE8 と 0xF2 の両方、符号化では 0xF2（§1 注記）
        m[0xE0] = "'"; m[0xE1] = "PK"; m[0xE2] = "MN"; m[0xE3] = "-"
        m[0xE4] = "'r"; m[0xE5] = "'m"; m[0xE6] = "?"; m[0xE7] = "!"
        m[0xE8] = "."; m[0xE9] = "ァ"; m[0xEA] = "ゥ"; m[0xEB] = "ェ"
        m[0xEC] = "▷"; m[0xED] = "▶"; m[0xEE] = "▼"; m[0xEF] = "♂"
        // 0xF0 PokéDollar、0xF1 ×、0xF2 .、0xF3 /、0xF4 ,、0xF5 ♀、0xF6–0xFF 数字（§1）
        m[0xF0] = "₽"; m[0xF1] = "×"; m[0xF2] = "."; m[0xF3] = "/"; m[0xF4] = ","; m[0xF5] = "♀"
        for (i in 0 until 10) m[0xF6 + i] = ('0' + i).toString()
        return m
    }

    private fun buildFrDe(): MutableMap<Int, String> {
        val m = buildWesternBase()
        // §1a：0xBA–0xBF、0xC0–0xCC、0xD4–0xDF が差分。0xE4 = '+'、0xE5 は未使用
        val ba = listOf("à", "è", "é", "ù", "ß", "ç")
        for (i in ba.indices) m[0xBA + i] = ba[i]
        val c0 = listOf("Ä", "Ö", "Ü", "ä", "ö", "ü", "ë", "ï", "â", "ô", "û", "ê")
        for (i in c0.indices) m[0xC0 + i] = c0[i]
        m[0xCC] = "î"
        val d4 = listOf("c'", "d'", "j'", "l'", "m'", "n'", "p'", "s'", "'s", "t'", "u'", "y'")
        for (i in d4.indices) m[0xD4 + i] = d4[i]
        m[0xE4] = "+"; m.remove(0xE5)
        return m
    }

    private fun buildItEs(): MutableMap<Int, String> {
        val m = buildWesternBase()
        // §1b：0xBA–0xBF、0xC0–0xCF、0xD0–0xDE が差分。0xE4 = '¿'、0xE5 = '¡'
        val ba = listOf("à", "è", "é", "ù", "À", "Á")
        for (i in ba.indices) m[0xBA + i] = ba[i]
        val c0 = listOf("Ä", "Ö", "Ü", "ä", "ö", "ü", "È", "É", "Ì", "Í", "Ñ", "Ò", "Ó", "Ù", "Ú", "á")
        for (i in c0.indices) m[0xC0 + i] = c0[i]
        val d0 = listOf("ì", "í", "ñ", "ò", "ó", "ú", "º", "&", "'d", "'l", "'m", "'r", "'s", "'t", "'v")
        for (i in d0.indices) m[0xD0 + i] = d0[i]
        m[0xE4] = "¿"; m[0xE5] = "¡"
        return m
    }

    /** 日本語（§2）。濁点・半濁点かなは 0x00–0x4F の合成グリフバイト（゛/゜ は U+3099/U+309A で表す）。 */
    private fun buildJp(): MutableMap<Int, String> {
        val m = HashMap<Int, String>()
        val daku = "゙" // 結合濁点
        val handaku = "゚" // 結合半濁点
        // 行 0x0_（§2）。0x00 は null なので入れない
        val row0 = listOf(
            "イ$daku", "ヴ", "エ$daku", "オ$daku", "ガ", "ギ", "グ", "ゲ", "ゴ",
            "ザ", "ジ", "ズ", "ゼ", "ゾ", "ダ"
        )
        for (i in row0.indices) m[0x01 + i] = row0[i]
        // 行 0x1_
        val row1 = listOf(
            "ヂ", "ヅ", "デ", "ド", "ナ$daku", "ニ$daku", "ヌ$daku", "ネ$daku", "ノ$daku",
            "バ", "ビ", "ブ", "ボ", "マ$daku", "ミ$daku", "ム$daku"
        )
        for (i in row1.indices) m[0x10 + i] = row1[i]
        // 行 0x2_
        val row2 = listOf(
            "ィ$daku", "あ$daku", "い$daku", "ゔ", "え$daku", "お$daku", "が", "ぎ", "ぐ", "げ", "ご",
            "ざ", "じ", "ず", "ぜ", "ぞ"
        )
        for (i in row2.indices) m[0x20 + i] = row2[i]
        // 行 0x3_
        val row3 = listOf(
            "だ", "ぢ", "づ", "で", "ど", "な$daku", "に$daku", "ぬ$daku", "ね$daku", "の$daku",
            "ば", "び", "ぶ", "べ", "ぼ", "ま$daku"
        )
        for (i in row3.indices) m[0x30 + i] = row3[i]
        // 行 0x4_（0x4A–0x4C, 0x4E, 0x4F は表で '–' = 未割当なので入れない）
        val row4 = listOf("パ", "ピ", "プ", "ポ", "ぱ", "ぴ", "ぷ", "ぺ", "ぽ", "ま$handaku")
        for (i in row4.indices) m[0x40 + i] = row4[i]
        m[0x4D] = "も$handaku"
        // 0x60–0x6F は西洋と共通（§2 行 0x6_）
        val row6 = "ＡＢＣＤＥＦＧＨＩＶＳＬＭ"
        for (i in row6.indices) m[0x60 + i] = row6[i].toString()
        m[0x6D] = "："; m[0x6E] = "ぃ"; m[0x6F] = "ぅ"
        // 0x70–0x7E（§2 行 0x7_）、0x7F 空白
        val row7 = listOf("「", "」", "『", "』", "・", "…", "ぁ", "ぇ", "ぉ", "╔", "═", "╗", "║", "╚", "╝")
        for (i in row7.indices) m[0x70 + i] = row7[i]
        m[0x7F] = " "
        // 本体かなブロック 0x80–0xFF（§2）
        val blocks = listOf(
            "アイウエオカキクケコサシスセソタ", // 0x80–
            "チツテトナニヌネノハヒフホマミム", // 0x90–
            "メモヤユヨラルレロワヲンッャュョ", // 0xA0–
            "ィあいうえおかきくけこさしすせそ", // 0xB0–
            "たちつてとなにぬねのはひふへほま", // 0xC0–
            "みむめもやゆよらリるれろわをんっ", // 0xD0–
            "ゃゅょー゜゛？！。ァゥェ▷▶▼♂", // 0xE0–
            "円×．／ォ♀０１２３４５６７８９"  // 0xF0–
        )
        for (b in blocks.indices) {
            val row = blocks[b]
            for (i in row.indices) m[0x80 + b * 16 + i] = row[i].toString()
        }
        return m
    }

    private val DECODE: Map<Gen1CharMapVariant, Map<Int, String>> = mapOf(
        Gen1CharMapVariant.EN to buildWesternBase(),
        Gen1CharMapVariant.FR_DE to buildFrDe(),
        Gen1CharMapVariant.IT_ES to buildItEs(),
        Gen1CharMapVariant.JP to buildJp()
    )

    /**
     * 符号化表（文字列 → バイト）。最長一致で引くため、キーは長さ降順で走査する。
     * 同じ文字列に複数バイトがある場合（EN の '.' = 0xE8/0xF2 等）は文書指定の優先を先に登録する。
     */
    private fun buildEncode(variant: Gen1CharMapVariant): Map<String, Int> {
        val decode = DECODE.getValue(variant)
        val m = LinkedHashMap<String, Int>()
        // 文書指定の優先（§1 注記：名前の '.' は 0xF2）
        if (variant != Gen1CharMapVariant.JP) m["."] = 0xF2
        for ((byte, s) in decode.entries.sortedBy { it.key }) {
            if (!m.containsKey(s)) m[s] = byte
        }
        if (variant == Gen1CharMapVariant.JP) {
            // §2 注記：内部では へ/ヘ、り/リ は同じバイト（0xCD / 0xD8）
            m["ヘ"] = 0xCD
            m["り"] = 0xD8
        }
        return m
    }

    private val ENCODE: Map<Gen1CharMapVariant, Map<String, Int>> =
        Gen1CharMapVariant.values().associateWith { buildEncode(it) }

    /** 復号表（バイト → 文字列）。終端 0x50 と未定義バイトは含まれない。 */

    // ================= 変換 =================

    /**
     * バイト列 → 名前文字列。0x50 で終端（以降は読まない）。
     * 表に無いバイト（制御コード 0x49–0x5F、未定義域、0x00）は位置付きで失敗する。
     */
    fun decodeName(bytes: ByteArray, variant: Gen1CharMapVariant, offset: Int = 0, length: Int = bytes.size - offset): Gen1DecodeResult {
        val table = DECODE.getValue(variant)
        val sb = StringBuilder()
        var i = 0
        while (i < length) {
            val b = bytes[offset + i].toInt() and 0xFF
            if (b == TERMINATOR) return Gen1DecodeResult.Success(sb.toString(), terminated = true)
            val s = table[b] ?: return Gen1DecodeResult.Unrepresentable(offset + i, b)
            sb.append(s)
            i++
        }
        return Gen1DecodeResult.Success(sb.toString(), terminated = false)
    }

    /**
     * 名前文字列 → バイト列（終端なし）。最長一致でトークンを引く。
     * 表現できない文字は位置付きで失敗する（黙って代用しない）。
     */
    fun encodeName(text: String, variant: Gen1CharMapVariant): Gen1EncodeResult {
        val table = ENCODE.getValue(variant)
        val maxToken = table.keys.maxOf { it.length }
        val out = ArrayList<Byte>()
        var i = 0
        while (i < text.length) {
            var matched: Int? = null
            var matchedLen = 0
            var len = minOf(maxToken, text.length - i)
            while (len >= 1) {
                val sub = text.substring(i, i + len)
                val v = table[sub]
                if (v != null) { matched = v; matchedLen = len; break }
                len--
            }
            if (matched == null) return Gen1EncodeResult.Unrepresentable(i, text[i])
            out.add(matched.toByte())
            i += matchedLen
        }
        return Gen1EncodeResult.Success(ByteArray(out.size) { out[it] })
    }

    /**
     * 固定長欄向け：符号化して 0x50 で埋める（§0）。
     * 欄幅に収まらない場合は TooLong（終端 1 バイト分を含むため最大文字バイト数は fieldLength−1 ではなく
     * fieldLength まで許すが、終端で埋める前提なので符号化結果が fieldLength を超えたら失敗）。
     */
    fun encodeNameField(text: String, variant: Gen1CharMapVariant, fieldLength: Int = nameFieldLength(variant)): Gen1EncodeResult {
        val enc = encodeName(text, variant)
        if (enc !is Gen1EncodeResult.Success) return enc
        if (enc.bytes.size > fieldLength) return Gen1EncodeResult.TooLong(enc.bytes.size, fieldLength)
        val out = ByteArray(fieldLength) { TERMINATOR.toByte() }
        System.arraycopy(enc.bytes, 0, out, 0, enc.bytes.size)
        return Gen1EncodeResult.Success(out)
    }
}
