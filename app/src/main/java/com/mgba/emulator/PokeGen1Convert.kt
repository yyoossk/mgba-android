package com.mgba.emulator

/**
 * 第 1 世代のコードビルダー変換（純粋ロジック）。純粋 Kotlin・Android 非依存。
 *
 * 出典：調査文書 ~/workspace/.mgba-poke/research/gen1-routes.md §6（ペイロードの表現方法）と
 * gen1-ram-layouts.md §0（かばんリスト形式）、gen1-charmaps.md（名前文字列）。
 *
 * 文書化された表現は 2 つ：
 * 1. アイテム／個数ペア列（EN/EU の標準。ルート文書 §6.1）：ペイロードは固定スロット
 *    （通常 3 番目）から読まれる (アイテム ID, 個数) のペア列で、各ペアが機械語 2 バイト
 *    （ID = 命令／第 1 オペランド、個数 = 第 2 バイト）に対応する。
 * 2. 名前文字列（JP の標準。ルート文書 §6.3）：ニックネーム等のかな文字列で、各文字が
 *    第 1 世代 JP 文字コード 1 バイトに対応する（PokeGen1Text 経由）。
 *
 * 長さ制限は文書由来：かばん容量 20（レイアウト文書 §0）→ ペアは最大 20 組。
 * 名前欄は EN 11 バイト／JP 6 バイト（文字コード文書 §0）。
 */

data class Gen1ItemQuantity(val itemId: Int, val quantity: Int)

sealed class Gen1ConvertResult<out T> {
    data class Success<T>(val value: T) : Gen1ConvertResult<T>()
    /** reason は機械可読キー、position は該当する場合の入力内位置 */
    data class Failure(val reason: String, val position: Int = -1) : Gen1ConvertResult<Nothing>()
}

object PokeGen1Convert {

    /** かばん容量（レイアウト文書 §0：BAG_ITEM_CAPACITY = 20） */
    const val MAX_ITEM_PAIRS = 20

    /**
     * 16 進バイト文字列 → バイト列。空白は区切りとして無視する。
     * 奇数桁・不正文字は位置付きで失敗する。
     */
    fun parseHex(input: String): Gen1ConvertResult<ByteArray> {
        val digits = StringBuilder()
        val digitPositions = ArrayList<Int>()
        for (i in input.indices) {
            val c = input[i]
            if (c == ' ' || c == '\t' || c == '\n') continue
            if (c !in '0'..'9' && c !in 'a'..'f' && c !in 'A'..'F') {
                return Gen1ConvertResult.Failure("invalid_hex_char", i)
            }
            digits.append(c)
            digitPositions.add(i)
        }
        if (digits.length % 2 != 0) {
            return Gen1ConvertResult.Failure("odd_hex_length", digitPositions.lastOrNull() ?: -1)
        }
        val out = ByteArray(digits.length / 2)
        for (i in out.indices) {
            out[i] = digits.substring(i * 2, i * 2 + 2).toInt(16).toByte()
        }
        return Gen1ConvertResult.Success(out)
    }

    /** バイト列 → 16 進文字列（大文字、区切りなし） */
    fun toHex(bytes: ByteArray): String {
        val sb = StringBuilder(bytes.size * 2)
        for (b in bytes) sb.append("%02X".format(b.toInt() and 0xFF))
        return sb.toString()
    }

    /**
     * バイト列 → アイテム／個数ペア列（表現 1）。
     * バイト数が奇数なら失敗（ペアにならない）。ペア数が かばん容量 20 を超えたら失敗。
     */
    fun toItemQuantityPairs(bytes: ByteArray): Gen1ConvertResult<List<Gen1ItemQuantity>> {
        if (bytes.size % 2 != 0) return Gen1ConvertResult.Failure("odd_byte_count", bytes.size - 1)
        val count = bytes.size / 2
        if (count > MAX_ITEM_PAIRS) return Gen1ConvertResult.Failure("too_many_pairs", MAX_ITEM_PAIRS * 2)
        val out = ArrayList<Gen1ItemQuantity>(count)
        for (i in 0 until count) {
            out.add(
                Gen1ItemQuantity(
                    bytes[i * 2].toInt() and 0xFF,
                    bytes[i * 2 + 1].toInt() and 0xFF
                )
            )
        }
        return Gen1ConvertResult.Success(out)
    }

    /** アイテム／個数ペア列 → バイト列（toItemQuantityPairs の逆） */
    fun fromItemQuantityPairs(pairs: List<Gen1ItemQuantity>): Gen1ConvertResult<ByteArray> {
        if (pairs.size > MAX_ITEM_PAIRS) return Gen1ConvertResult.Failure("too_many_pairs")
        val out = ByteArray(pairs.size * 2)
        for (i in pairs.indices) {
            val p = pairs[i]
            if (p.itemId !in 0..0xFF || p.quantity !in 0..0xFF) {
                return Gen1ConvertResult.Failure("pair_value_out_of_range", i)
            }
            out[i * 2] = p.itemId.toByte()
            out[i * 2 + 1] = p.quantity.toByte()
        }
        return Gen1ConvertResult.Success(out)
    }

    /**
     * バイト列 → 名前文字列（表現 2）。その版の文字コード表で表現できるバイトだけが対象で、
     * 表現できないバイト（制御コード等）は位置付きで失敗する。0x50 は終端として扱う。
     */
    fun toNameString(bytes: ByteArray, variant: Gen1CharMapVariant): Gen1ConvertResult<String> {
        return when (val r = PokeGen1Text.decodeName(bytes, variant)) {
            is Gen1DecodeResult.Success -> Gen1ConvertResult.Success(r.text)
            is Gen1DecodeResult.Unrepresentable ->
                Gen1ConvertResult.Failure("unrepresentable_byte", r.position)
        }
    }

    /**
     * 名前文字列 → バイト列（表現 2 の逆）。名前欄の幅（EN 11／JP 6 バイト、終端込み）を超える
     * 文字列、表現できない文字は失敗する。戻り値は終端 0x50 で埋めた固定長欄。
     */
    fun fromNameString(text: String, variant: Gen1CharMapVariant): Gen1ConvertResult<ByteArray> {
        return when (val r = PokeGen1Text.encodeNameField(text, variant)) {
            is Gen1EncodeResult.Success -> Gen1ConvertResult.Success(r.bytes)
            is Gen1EncodeResult.Unrepresentable ->
                Gen1ConvertResult.Failure("unrepresentable_char", r.position)
            is Gen1EncodeResult.TooLong -> Gen1ConvertResult.Failure("name_too_long")
        }
    }

    /** 16 進文字列 → 両表現（アイテムペア列と、可能なら名前文字列）をまとめて返す便利関数 */
    data class Gen1Representations(
        val bytes: ByteArray,
        /** ペア列として表現できる場合のみ非 null（JP の名前ペイロード等、奇数バイトでは null） */
        val itemPairs: List<Gen1ItemQuantity>?,
        /** その版の文字コードで全バイト表現できる場合のみ非 null */
        val nameString: String?
    ) {
        override fun equals(other: Any?): Boolean =
            other is Gen1Representations && bytes.contentEquals(other.bytes) &&
                itemPairs == other.itemPairs && nameString == other.nameString
        override fun hashCode(): Int =
            31 * (31 * bytes.contentHashCode() + itemPairs.hashCode()) + (nameString?.hashCode() ?: 0)
    }

    fun convertHex(hex: String, variant: Gen1CharMapVariant): Gen1ConvertResult<Gen1Representations> {
        val parsed = parseHex(hex)
        if (parsed !is Gen1ConvertResult.Success) return parsed as Gen1ConvertResult.Failure
        val bytes = parsed.value
        val pairs = when (val p = toItemQuantityPairs(bytes)) {
            is Gen1ConvertResult.Success -> p.value
            is Gen1ConvertResult.Failure -> null
        }
        val name = when (val n = toNameString(bytes, variant)) {
            is Gen1ConvertResult.Success -> n.value
            is Gen1ConvertResult.Failure -> null
        }
        return Gen1ConvertResult.Success(Gen1Representations(bytes, pairs, name))
    }
}
