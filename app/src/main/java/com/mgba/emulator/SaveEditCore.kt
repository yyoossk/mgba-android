package com.mgba.emulator

import java.io.File

/**
 * セーブエディタのプラグインの中核（Android に依存しない純粋な部分）。
 *
 * プラグインは JSON ファイル1つで、項目は次の3種類だけ。
 *   数値:   { "label", "offset", "type": "u8"|"u16"|"u32", "min"?, "max"?, "endian"? }
 *   フラグ: { "label", "offset", "bit": 0〜7 }
 *   選択肢: { "label", "offset", "type": "u8"|"u16", "options": { "値": "表示名", ... }, "endian"? }
 * どの種類かは "bit" があればフラグ、"options" があれば選択肢、それ以外は数値、で決まる。
 * "endian" は数値・選択肢のバイト並びで、"little"（小さい桁が先）か "big"。
 * 書かなければ "little"。"u8" の項目には書けない（チェックサム側と同じ決まり）。
 * ゲームによっては値がビッグエンディアンで入っている（DQM の能力値など）。
 * 数は10進数の数か、"0x…" の16進文字列で書ける（offset・min・max・saveSize・options の鍵）。
 *
 * チェックサムは "checksum" にブロックの並びで書く（任意。ゲームに無ければ書かない）。
 *   { "offset": 格納場所, "type": "u8"|"u16"|"u32", "endian"?: "little"|"big",
 *     "algorithm": "sum"|"fold"|"xor"|"crc16"|"crc32",
 *     "from": 範囲の始まり, "to": 範囲の終わり（含まない）  …または "ranges": [{ "from", "to" }, …],
 *     "unit"?: "byte"|"u16"|"u32"（sum / xor のみ）, "add"?: 定数（sum / fold のみ）,
 *     "invert"?: true（sum / xor / fold のみ。計算値をビット反転して格納する）,
 *     "poly"?, "init"?, "xorout"?, "reflect"?（crc16 のみ） }
 * "sum" は対象範囲を "unit" の大きさずつ読んだ値の合計、"xor" はその XOR、
 * "fold" は4バイトずつリトルエンディアンで読んだ合計を16ビットへ折り畳んだもの
 * （GBA のポケモン第3世代のセクタチェックサムと同じ形）。
 * "crc16" は CRC-16（既定は多項式 0x1021・初期値 0xFFFF で、FF7 の GENIBUS などと同じ系統）、
 * "crc32" は標準の CRC-32（IEEE）。"ranges" は離れた複数の範囲を1つの対象にできる
 * （ポケットモンスター 金・銀の英語版の副チェックサムの形）。
 * チェックサムは項目のあるプラグインへの付け足しで、項目は必須（チェックサムだけのプラグインは不可）。
 *
 * コード実行・式は持たない。ここにあるのは「読む・確かめる・バイト列へ反映する・
 * 一時ファイル経由で書く」だけで、画面と保存場所の都合は SaveEditActivity と RomStore が持つ。
 */
object SaveEditCore {

    /** 使えない理由（画面では文案に振り分ける） */
    enum class Reason { JSON, SHAPE, RANGE, TARGET, SIZE }

    class Invalid(val reason: Reason, message: String) : Exception(message)

    private fun fail(reason: Reason, message: String): Nothing = throw Invalid(reason, message)

    /** 項目の最大数（手書きの想定を大きく超えるものは壊れたファイルとして扱う） */
    const val MAX_ENTRIES = 500

    /** チェックサムブロックの最大数（GBA ポケモン第3世代の 14セクタ×2スロット+予備でも32個で足りる） */
    const val MAX_CHECKSUMS = 128

    /** 1ブロックの対象範囲の最大数 */
    const val MAX_RANGES = 16

    /** チェックサムの計算の種類 */
    const val ALGO_SUM = 0
    const val ALGO_FOLD = 1
    const val ALGO_XOR = 2
    const val ALGO_CRC16 = 3
    const val ALGO_CRC32 = 4

    /**
     * チェックサム1ブロック分。
     * [offset] に [width] バイトで格納する（[bigEndian] は u16 / u32 の並びと、単位読みの並び）。
     * 対象は [ranges] の各範囲（[from] から [to] の手前まで）。格納場所が対象範囲に入る書き方は
     * 自己参照になるため不可。
     * [algorithm] は ALGO_* のどれか。"sum" は [unit] バイトずつ読んだ値の合計 + [add]、
     * "xor" はその XOR、"fold" は4バイトワード合計の折り畳み（格納は u16 のみ）、
     * "crc16" / "crc32" は CRC（crc16 は [crcPoly] / [crcInit] / [crcXorout] / [crcReflect] で調整できる）。
     * [add] は合計へ足す定数（DQM の 0x4638 のようなもの）。
     * [invert] が true なら、計算値を格納幅でビット反転してから格納する
     * （ポケットモンスター 第1世代の ~合計 や、MOTHER3 の補数の形）。
     */
    data class Checksum(
        val offset: Int,
        val width: Int,
        val bigEndian: Boolean,
        val algorithm: Int,
        val ranges: List<Pair<Int, Int>>,
        val unit: Int,
        val add: Long,
        val invert: Boolean,
        val crcPoly: Int,
        val crcInit: Int,
        val crcXorout: Int,
        val crcReflect: Boolean,
    ) {
        /** "fold" かどうか（従来の呼び方） */
        val fold: Boolean get() = algorithm == ALGO_FOLD

        /** 最初の範囲の始まり（範囲が1つのときの従来の呼び方） */
        val from: Int get() = ranges[0].first

        /** 最初の範囲の終わり（含まない） */
        val to: Int get() = ranges[0].second
    }

    sealed class Entry {
        abstract val label: String
        abstract val offset: Int
        abstract val width: Int

        /** 数値・選択肢のバイト並び（true = ビッグエンディアン）。フラグでは使わない */
        open val bigEndian: Boolean get() = false

        data class Number(
            override val label: String, override val offset: Int,
            override val width: Int, val min: Long, val max: Long,
            override val bigEndian: Boolean = false,
        ) : Entry()

        data class Flag(
            override val label: String, override val offset: Int, val bit: Int,
        ) : Entry() {
            override val width: Int get() = 1
        }

        data class Choice(
            override val label: String, override val offset: Int,
            override val width: Int, val options: List<Pair<Long, String>>,
            override val bigEndian: Boolean = false,
        ) : Entry()
    }

    data class Plugin(
        val name: String,
        val game: String?,
        val saveSize: Long?,
        val entries: List<Entry>,
        val checksums: List<Checksum>,
    )

    // ---------- 最小の JSON 読み取り（この形式に必要な分だけ） ----------

    private sealed class Json {
        class Obj(val map: LinkedHashMap<String, Json>) : Json()
        class Arr(val list: List<Json>) : Json()
        class Str(val value: String) : Json()
        class Num(val raw: String) : Json()
        class Bool(val value: Boolean) : Json()
        object Null : Json()
    }

    private class JsonParser(private val text: String) {
        private var i = 0

        /** 入れ子の深さの上限（細工されたファイルで再帰が際限なく深くなり、積み重ねが溢れて落ちるのを防ぐ） */
        private val maxDepth = 32

        fun parse(): Json {
            val v = value(0)
            ws()
            if (i != text.length) fail(Reason.JSON, "trailing characters")
            return v
        }

        private fun ws() {
            while (i < text.length && (text[i] == ' ' || text[i] == '\t' || text[i] == '\n' || text[i] == '\r')) i++
        }

        private fun value(depth: Int): Json {
            if (depth > maxDepth) fail(Reason.JSON, "too deeply nested")
            ws()
            if (i >= text.length) fail(Reason.JSON, "unexpected end")
            return when (text[i]) {
                '{' -> obj(depth)
                '[' -> arr(depth)
                '"' -> Json.Str(string())
                't' -> { literal("true"); Json.Bool(true) }
                'f' -> { literal("false"); Json.Bool(false) }
                'n' -> { literal("null"); Json.Null }
                else -> number()
            }
        }

        private fun literal(word: String) {
            if (!text.regionMatches(i, word, 0, word.length)) fail(Reason.JSON, "bad literal")
            i += word.length
        }

        private fun obj(depth: Int): Json {
            i++ // '{'
            val map = LinkedHashMap<String, Json>()
            ws()
            if (i < text.length && text[i] == '}') { i++; return Json.Obj(map) }
            while (true) {
                ws()
                if (i >= text.length || text[i] != '"') fail(Reason.JSON, "object key must be a string")
                val key = string()
                ws()
                if (i >= text.length || text[i] != ':') fail(Reason.JSON, "missing ':'")
                i++
                map[key] = value(depth + 1)
                ws()
                if (i >= text.length) fail(Reason.JSON, "unterminated object")
                when (text[i]) {
                    ',' -> i++
                    '}' -> { i++; return Json.Obj(map) }
                    else -> fail(Reason.JSON, "expected ',' or '}'")
                }
            }
        }

        private fun arr(depth: Int): Json {
            i++ // '['
            val list = ArrayList<Json>()
            ws()
            if (i < text.length && text[i] == ']') { i++; return Json.Arr(list) }
            while (true) {
                list += value(depth + 1)
                ws()
                if (i >= text.length) fail(Reason.JSON, "unterminated array")
                when (text[i]) {
                    ',' -> i++
                    ']' -> { i++; return Json.Arr(list) }
                    else -> fail(Reason.JSON, "expected ',' or ']'")
                }
            }
        }

        private fun string(): String {
            i++ // '"'
            val sb = StringBuilder()
            while (true) {
                if (i >= text.length) fail(Reason.JSON, "unterminated string")
                val c = text[i]
                when {
                    c == '"' -> { i++; return sb.toString() }
                    c == '\\' -> {
                        i++
                        if (i >= text.length) fail(Reason.JSON, "bad escape")
                        when (text[i]) {
                            '"' -> sb.append('"')
                            '\\' -> sb.append('\\')
                            '/' -> sb.append('/')
                            'b' -> sb.append('\b')
                            'f' -> sb.append('\u000C')
                            'n' -> sb.append('\n')
                            'r' -> sb.append('\r')
                            't' -> sb.append('\t')
                            'u' -> {
                                if (i + 4 >= text.length) fail(Reason.JSON, "bad unicode escape")
                                val hex = text.substring(i + 1, i + 5)
                                val code = hex.toIntOrNull(16) ?: fail(Reason.JSON, "bad unicode escape")
                                i += 4
                                // サロゲート対はそのまま2文字として出す（結合はしない。ラベル表示には足りる）
                                sb.append(code.toChar())
                            }
                            else -> fail(Reason.JSON, "bad escape")
                        }
                        i++
                    }
                    c < ' ' -> fail(Reason.JSON, "control character in string")
                    else -> { sb.append(c); i++ }
                }
            }
        }

        private fun number(): Json {
            val start = i
            if (i < text.length && text[i] == '-') i++
            while (i < text.length && text[i].isDigit()) i++
            if (i < text.length && text[i] == '.') {
                i++
                while (i < text.length && text[i].isDigit()) i++
            }
            if (i < text.length && (text[i] == 'e' || text[i] == 'E')) {
                i++
                if (i < text.length && (text[i] == '+' || text[i] == '-')) i++
                while (i < text.length && text[i].isDigit()) i++
            }
            if (i == start) fail(Reason.JSON, "bad value")
            return Json.Num(text.substring(start, i))
        }
    }

    // ---------- プラグインの読み込みと検証 ----------

    /** 数として読む（10進の数か、"0x…" の16進文字列。整数でないものは null） */
    private fun longOf(v: Json?): Long? = when (v) {
        is Json.Num -> if (v.raw.any { it == '.' || it == 'e' || it == 'E' }) null else v.raw.toLongOrNull()
        is Json.Str -> {
            val s = v.value.trim()
            if (s.startsWith("0x") || s.startsWith("0X")) s.substring(2).toLongOrNull(16)
            else s.toLongOrNull()
        }
        else -> null
    }

    private fun widthOf(type: String?): Int? = when (type) {
        "u8" -> 1
        "u16" -> 2
        "u32" -> 4
        else -> null
    }

    private fun typeMax(width: Int): Long = when (width) {
        1 -> 0xFFL
        2 -> 0xFFFFL
        else -> 0xFFFFFFFFL
    }

    /**
     * プラグインを読む。形の検証はここで全部行う。
     * 範囲（offset の収まり）の物差しは、プラグイン自身の saveSize があればそれ、
     * 無ければ [actualSaveSize]（実際の .sav の大きさ）。どちらも無ければ範囲の確認はしない。
     */
    fun load(text: String, actualSaveSize: Long?): Plugin {
        val root = JsonParser(text.removePrefix("﻿")).parse()
        val obj = (root as? Json.Obj)?.map ?: fail(Reason.JSON, "top level is not an object")
        val name = (obj["name"] as? Json.Str)?.value?.trim().orEmpty()
        if (name.isEmpty()) fail(Reason.SHAPE, "name is missing")
        val game = (obj["game"] as? Json.Str)?.value?.trim()?.takeIf { it.isNotEmpty() }
        val saveSize = if (obj.containsKey("saveSize")) {
            longOf(obj["saveSize"]) ?: fail(Reason.SHAPE, "saveSize is not a number")
        } else null
        if (saveSize != null && saveSize <= 0) fail(Reason.SHAPE, "saveSize must be positive")
        if (game == null && saveSize == null) fail(Reason.SHAPE, "neither game nor saveSize is given")
        val checksums = parseChecksums(obj)
        val entriesNode = obj["entries"]
        val entries = when {
            entriesNode == null -> emptyList()
            entriesNode is Json.Arr -> {
                if (entriesNode.list.size > MAX_ENTRIES) fail(Reason.SHAPE, "too many entries")
                entriesNode.list.map { parseEntry(it) }
            }
            else -> fail(Reason.SHAPE, "entries is not an array")
        }
        // 項目が必須。チェックサムは項目のあるプラグインへの付け足しで、それだけのプラグインは不可
        if (entries.isEmpty()) fail(Reason.SHAPE, "entries is empty")
        val plugin = Plugin(name, game, saveSize, entries, checksums)
        val limit = saveSize ?: actualSaveSize
        if (limit != null) checkBounds(plugin, limit)
        return plugin
    }

    private fun parseEntry(v: Json): Entry {
        val o = (v as? Json.Obj)?.map ?: fail(Reason.SHAPE, "entry is not an object")
        val label = (o["label"] as? Json.Str)?.value?.trim().orEmpty()
        if (label.isEmpty()) fail(Reason.SHAPE, "label is missing")
        val offset = longOf(o["offset"]) ?: fail(Reason.SHAPE, "offset is not a number")
        if (offset < 0 || offset > Int.MAX_VALUE) fail(Reason.RANGE, "offset is out of range")
        val hasBit = o.containsKey("bit")
        val hasOptions = o.containsKey("options")
        if (hasBit && hasOptions) fail(Reason.SHAPE, "entry has both bit and options")
        if (hasBit) {
            val bit = longOf(o["bit"]) ?: fail(Reason.SHAPE, "bit is not a number")
            if (bit < 0 || bit > 7) fail(Reason.SHAPE, "bit is out of 0-7")
            return Entry.Flag(label, offset.toInt(), bit.toInt())
        }
        val type = (o["type"] as? Json.Str)?.value
        if (hasOptions) {
            val width = widthOf(type) ?: fail(Reason.SHAPE, "choice type must be u8 or u16")
            if (width > 2) fail(Reason.SHAPE, "choice type must be u8 or u16")
            val opts = (o["options"] as? Json.Obj)?.map ?: fail(Reason.SHAPE, "options is not an object")
            if (opts.isEmpty()) fail(Reason.SHAPE, "options is empty")
            val list = ArrayList<Pair<Long, String>>()
            for ((k, disp) in opts) {
                val value = parseKeyNumber(k) ?: fail(Reason.SHAPE, "option value is not a number")
                if (value < 0 || value > typeMax(width)) fail(Reason.RANGE, "option value does not fit the type")
                val text = (disp as? Json.Str)?.value ?: fail(Reason.SHAPE, "option name is not a string")
                if (text.isEmpty()) fail(Reason.SHAPE, "option name is empty")
                list += value to text
            }
            // 同じ値が2つあるときは後のものを残す（表示名の付け直しとして扱う）
            val byValue = LinkedHashMap<Long, String>()
            for ((value, text) in list) byValue[value] = text
            return Entry.Choice(
                label, offset.toInt(), width,
                byValue.entries.map { it.key to it.value }.sortedBy { it.first },
                entryEndian(o, width),
            )
        }
        val width = widthOf(type) ?: fail(Reason.SHAPE, "type must be u8, u16 or u32")
        val maxFit = typeMax(width)
        val min = if (o.containsKey("min")) longOf(o["min"]) ?: fail(Reason.SHAPE, "min is not a number") else 0L
        val max = if (o.containsKey("max")) longOf(o["max"]) ?: fail(Reason.SHAPE, "max is not a number") else maxFit
        if (min < 0 || max < 0 || min > maxFit || max > maxFit) fail(Reason.RANGE, "min/max do not fit the type")
        if (min > max) fail(Reason.SHAPE, "min is greater than max")
        return Entry.Number(label, offset.toInt(), width, min, max, entryEndian(o, width))
    }

    /** 項目の "endian" を読む（数値・選択肢用。チェックサム側と同じ決まり：書かなければ little、u8 には書けない） */
    private fun entryEndian(o: Map<String, Json>, width: Int): Boolean {
        val endian = (o["endian"] as? Json.Str)?.value ?: return false
        if (endian != "little" && endian != "big") fail(Reason.SHAPE, "entry endian must be little or big")
        if (width == 1) fail(Reason.SHAPE, "endian is only for u16 or u32")
        return endian == "big"
    }

    private fun parseKeyNumber(k: String): Long? {
        val s = k.trim()
        return if (s.startsWith("0x") || s.startsWith("0X")) s.substring(2).toLongOrNull(16) else s.toLongOrNull()
    }

    /** "checksum" の並びを読む（無ければ空。書いてあれば1つ以上が必須） */
    private fun parseChecksums(obj: Map<String, Json>): List<Checksum> {
        val node = obj["checksum"] ?: return emptyList()
        val arr = (node as? Json.Arr)?.list ?: fail(Reason.SHAPE, "checksum is not an array")
        if (arr.isEmpty()) fail(Reason.SHAPE, "checksum is empty")
        if (arr.size > MAX_CHECKSUMS) fail(Reason.SHAPE, "too many checksums")
        val list = arr.map { parseChecksum(it) }
        // 格納場所どうしが重なるものは、どちらが正か決められないので不可
        for (i in list.indices) {
            for (j in i + 1 until list.size) {
                val a = list[i]
                val b = list[j]
                if (a.offset < b.offset + b.width && b.offset < a.offset + a.width) {
                    fail(Reason.SHAPE, "checksum storages overlap each other")
                }
            }
        }
        return list
    }

    private fun parseChecksum(v: Json): Checksum {
        val o = (v as? Json.Obj)?.map ?: fail(Reason.SHAPE, "checksum is not an object")
        val offset = longOf(o["offset"]) ?: fail(Reason.SHAPE, "checksum offset is not a number")
        if (offset < 0 || offset > Int.MAX_VALUE) fail(Reason.RANGE, "checksum offset is out of range")
        val type = (o["type"] as? Json.Str)?.value ?: fail(Reason.SHAPE, "checksum type is missing")
        val width = widthOf(type) ?: fail(Reason.SHAPE, "checksum type must be u8, u16 or u32")
        val endian = (o["endian"] as? Json.Str)?.value
        if (endian != null && endian != "little" && endian != "big") fail(Reason.SHAPE, "checksum endian must be little or big")
        if (endian != null && width == 1) fail(Reason.SHAPE, "endian is only for u16 or u32")
        val algorithmName = (o["algorithm"] as? Json.Str)?.value ?: fail(Reason.SHAPE, "checksum algorithm is missing")
        val algorithm = when (algorithmName) {
            "sum" -> ALGO_SUM
            "fold" -> ALGO_FOLD
            "xor" -> ALGO_XOR
            "crc16" -> ALGO_CRC16
            "crc32" -> ALGO_CRC32
            else -> fail(Reason.SHAPE, "checksum algorithm must be sum, fold, xor, crc16 or crc32")
        }
        if (algorithm == ALGO_FOLD && width != 2) fail(Reason.SHAPE, "fold checksum must be stored as u16")
        if (algorithm == ALGO_CRC16 && width != 2) fail(Reason.SHAPE, "crc16 checksum must be stored as u16")
        if (algorithm == ALGO_CRC32 && width != 4) fail(Reason.SHAPE, "crc32 checksum must be stored as u32")
        // 単位（sum / xor のみ。対象を何バイトずつ読むか）
        val unitName = (o["unit"] as? Json.Str)?.value
        if (unitName != null && unitName != "byte" && unitName != "u16" && unitName != "u32") {
            fail(Reason.SHAPE, "checksum unit must be byte, u16 or u32")
        }
        val unit = when (unitName) {
            "u16" -> 2
            "u32" -> 4
            else -> 1
        }
        if (unit != 1 && algorithm != ALGO_SUM && algorithm != ALGO_XOR) {
            fail(Reason.SHAPE, "unit is only for sum or xor")
        }
        // 対象範囲（"from"/"to" の1範囲か、"ranges" の複数範囲か。両方は不可）
        val hasFromTo = o.containsKey("from") || o.containsKey("to")
        val hasRanges = o.containsKey("ranges")
        if (hasFromTo && hasRanges) fail(Reason.SHAPE, "checksum has both from/to and ranges")
        val ranges = ArrayList<Pair<Int, Int>>()
        if (hasRanges) {
            val arr = (o["ranges"] as? Json.Arr)?.list ?: fail(Reason.SHAPE, "checksum ranges is not an array")
            if (arr.isEmpty()) fail(Reason.SHAPE, "checksum ranges is empty")
            if (arr.size > MAX_RANGES) fail(Reason.SHAPE, "too many checksum ranges")
            for (r in arr) {
                val ro = (r as? Json.Obj)?.map ?: fail(Reason.SHAPE, "checksum range is not an object")
                val rf = longOf(ro["from"]) ?: fail(Reason.SHAPE, "checksum range from is not a number")
                val rt = longOf(ro["to"]) ?: fail(Reason.SHAPE, "checksum range to is not a number")
                ranges += checkedRange(rf, rt, algorithm, unit)
            }
            // 範囲どうしが重なると二重に数えてしまうので不可
            val sorted = ranges.sortedBy { it.first }
            for (i in 1 until sorted.size) {
                if (sorted[i].first < sorted[i - 1].second) fail(Reason.SHAPE, "checksum ranges overlap each other")
            }
        } else {
            val from = longOf(o["from"]) ?: fail(Reason.SHAPE, "checksum from is not a number")
            val to = longOf(o["to"]) ?: fail(Reason.SHAPE, "checksum to is not a number")
            ranges += checkedRange(from, to, algorithm, unit)
        }
        // 定数（sum / fold のみ）
        val hasAdd = o.containsKey("add")
        if (hasAdd && algorithm != ALGO_SUM && algorithm != ALGO_FOLD) {
            fail(Reason.SHAPE, "add is only for sum or fold")
        }
        val add = if (hasAdd) {
            longOf(o["add"]) ?: fail(Reason.SHAPE, "checksum add is not a number")
        } else 0L
        // ビット反転（sum / xor / fold のみ。crc16 は xorout、crc32 は固定形で表す）
        val hasInvert = o.containsKey("invert")
        if (hasInvert && algorithm != ALGO_SUM && algorithm != ALGO_XOR && algorithm != ALGO_FOLD) {
            fail(Reason.SHAPE, "invert is only for sum, xor or fold")
        }
        val invertNode = o["invert"]
        val invert = when {
            !hasInvert -> false
            invertNode is Json.Bool -> invertNode.value
            else -> fail(Reason.SHAPE, "checksum invert must be true or false")
        }
        // CRC-16 のパラメータ（crc16 のみ。それ以外に書かれていたら書き間違いとして落とす）
        val crcKeys = listOf("poly", "init", "xorout", "reflect").filter { o.containsKey(it) }
        if (crcKeys.isNotEmpty() && algorithm != ALGO_CRC16) {
            fail(Reason.SHAPE, "crc parameters are only for crc16")
        }
        fun crcParam(key: String, default: Int): Int {
            if (!o.containsKey(key)) return default
            val n = longOf(o[key]) ?: fail(Reason.SHAPE, "checksum $key is not a number")
            if (n < 0 || n > 0xFFFF) fail(Reason.RANGE, "checksum $key is out of range")
            return n.toInt()
        }
        val crcPoly = crcParam("poly", 0x1021)
        val crcInit = crcParam("init", 0xFFFF)
        val crcXorout = crcParam("xorout", 0)
        val reflectNode = o["reflect"]
        val crcReflect = when {
            !o.containsKey("reflect") -> false
            reflectNode is Json.Bool -> reflectNode.value
            else -> fail(Reason.SHAPE, "checksum reflect must be true or false")
        }
        val c = Checksum(
            offset.toInt(), width, endian == "big", algorithm, ranges, unit, add, invert,
            crcPoly, crcInit, crcXorout, crcReflect,
        )
        // 格納場所が自分の対象範囲（どれか1つでも）に入っていると、値が自分自身に依存して決まらないので不可
        // （DQM のように格納場所の直後から範囲が始まる書き方は、範囲に格納場所が含まれないので可）
        for ((rf, rt) in ranges) {
            if (c.offset < rt && rf < c.offset + c.width) fail(Reason.SHAPE, "checksum storage overlaps its own range")
        }
        return c
    }

    /** 対象範囲1つの検証（範囲外・空・割り切れない長さを落とす） */
    private fun checkedRange(from: Long, to: Long, algorithm: Int, unit: Int): Pair<Int, Int> {
        if (from < 0 || to < 0 || from > Int.MAX_VALUE || to > Int.MAX_VALUE) {
            fail(Reason.RANGE, "checksum range is out of range")
        }
        if (from >= to) fail(Reason.SHAPE, "checksum range is empty")
        if (algorithm == ALGO_FOLD && (to - from) % 4L != 0L) {
            fail(Reason.SHAPE, "fold range length is not a multiple of 4")
        }
        if (unit > 1 && (to - from) % unit.toLong() != 0L) {
            fail(Reason.SHAPE, "checksum range length is not a multiple of the unit size")
        }
        return from.toInt() to to.toInt()
    }

    /** 全項目と全チェックサムが [limit] バイトの中に収まるか（1つでもはみ出せば RANGE で落とす） */
    fun checkBounds(p: Plugin, limit: Long) {
        for (e in p.entries) {
            if (e.offset.toLong() + e.width > limit) fail(Reason.RANGE, "entry '${e.label}' points outside the save")
        }
        for (c in p.checksums) {
            if (c.offset.toLong() + c.width > limit) fail(Reason.RANGE, "checksum storage points outside the save")
            for ((_, rt) in c.ranges) {
                if (rt.toLong() > limit) fail(Reason.RANGE, "checksum range points outside the save")
            }
        }
    }

    /**
     * 対象の合否。game が書かれていればゲームコードと（大文字小文字は見ない）、
     * saveSize が書かれていれば実際の大きさと比べる。合わなければ理由を返し、合えば null。
     */
    fun targetError(p: Plugin, gameCode: String, actualSaveSize: Long): Reason? {
        if (p.game != null && !p.game.equals(gameCode, ignoreCase = true)) return Reason.TARGET
        if (p.saveSize != null && p.saveSize != actualSaveSize) return Reason.SIZE
        return null
    }

    // ---------- 読み取りと反映 ----------

    /** 数値・選択肢の今の値（項目のバイト並びに従う、符号なし） */
    fun readNumber(e: Entry, data: ByteArray): Long {
        var v = 0L
        if (e.bigEndian) {
            for (i in 0 until e.width) v = (v shl 8) or (data[e.offset + i].toLong() and 0xFF)
        } else {
            for (i in e.width - 1 downTo 0) v = (v shl 8) or (data[e.offset + i].toLong() and 0xFF)
        }
        return v
    }

    fun readFlag(e: Entry.Flag, data: ByteArray): Boolean =
        (data[e.offset].toInt() shr e.bit) and 1 == 1

    // ---------- チェックサム ----------

    /**
     * チェックサムの計算値（格納幅で切った符号なし値）。
     * "sum": [add] + 対象範囲を [Checksum.unit] バイトずつ読んだ値の合計。
     * "xor": 対象範囲を [Checksum.unit] バイトずつ読んだ値の XOR。
     * "fold": [add] + 対象範囲を4バイトずつリトルエンディアンで読んだ合計を、
     * 上位16ビットを足し戻して16ビットに折り畳む（(合計 + (合計 >> 16)) の下位16ビット）。
     * "crc16": CRC-16（パラメータはブロックの指定どおり。既定は多項式 0x1021・初期値 0xFFFF）。
     * "crc32": 標準の CRC-32（反射形の多項式 0xEDB88320、初期値・最終 XOR ともに 0xFFFFFFFF）。
     * 対象が複数の範囲（ranges）のときは、書かれた順につなげて計算する。
     * [Checksum.invert] が true なら、最後に格納幅でビット反転する。
     */
    fun computeChecksum(c: Checksum, data: ByteArray): Long {
        val mask = typeMax(c.width)
        val raw = when (c.algorithm) {
            ALGO_FOLD -> {
                var s = c.add
                for ((from, to) in c.ranges) {
                    var i = from
                    while (i < to) {
                        var w = 0L
                        for (k in 0 until 4) w = w or ((data[i + k].toLong() and 0xFF) shl (8 * k))
                        s += w
                        i += 4
                    }
                }
                (s + (s ushr 16)) and 0xFFFFL
            }
            ALGO_XOR -> {
                var s = 0L
                for ((from, to) in c.ranges) {
                    var i = from
                    while (i < to) {
                        s = s xor readUnit(data, i, c.unit, c.bigEndian)
                        i += c.unit
                    }
                }
                s and mask
            }
            ALGO_CRC16 -> crc16(c, data)
            ALGO_CRC32 -> crc32(data, c.ranges)
            else -> {
                var s = c.add
                for ((from, to) in c.ranges) {
                    var i = from
                    while (i < to) {
                        s += readUnit(data, i, c.unit, c.bigEndian)
                        i += c.unit
                    }
                }
                s and mask
            }
        }
        return if (c.invert) raw xor mask else raw
    }

    /** [unit] バイトを符号なしで読む（並びは [bigEndian] に従う） */
    private fun readUnit(data: ByteArray, at: Int, unit: Int, bigEndian: Boolean): Long {
        var v = 0L
        if (bigEndian) {
            for (k in 0 until unit) v = (v shl 8) or (data[at + k].toLong() and 0xFF)
        } else {
            for (k in unit - 1 downTo 0) v = (v shl 8) or (data[at + k].toLong() and 0xFF)
        }
        return v
    }

    /** CRC-16。reflect が false なら上位ビットから、true なら下位ビットから処理する（標準形） */
    private fun crc16(c: Checksum, data: ByteArray): Long {
        var crc = c.crcInit
        if (c.crcReflect) {
            val polyR = reflectBits(c.crcPoly, 16)
            for ((from, to) in c.ranges) {
                for (i in from until to) {
                    crc = crc xor (data[i].toInt() and 0xFF)
                    repeat(8) {
                        crc = if (crc and 1 != 0) (crc ushr 1) xor polyR else crc ushr 1
                    }
                }
            }
        } else {
            for ((from, to) in c.ranges) {
                for (i in from until to) {
                    crc = crc xor ((data[i].toInt() and 0xFF) shl 8)
                    repeat(8) {
                        crc = if (crc and 0x8000 != 0) ((crc shl 1) xor c.crcPoly) and 0xFFFF
                        else (crc shl 1) and 0xFFFF
                    }
                }
            }
        }
        return ((crc xor c.crcXorout) and 0xFFFF).toLong()
    }

    /** 標準の CRC-32（IEEE 802.3。反射形で処理する） */
    private fun crc32(data: ByteArray, ranges: List<Pair<Int, Int>>): Long {
        var crc = 0xFFFFFFFFL
        for ((from, to) in ranges) {
            for (i in from until to) {
                crc = crc xor (data[i].toLong() and 0xFF)
                repeat(8) {
                    crc = if (crc and 1L != 0L) (crc ushr 1) xor 0xEDB88320L else crc ushr 1
                }
            }
        }
        return (crc xor 0xFFFFFFFFL) and 0xFFFFFFFFL
    }

    private fun reflectBits(v: Int, bits: Int): Int {
        var r = 0
        for (i in 0 until bits) {
            if (v and (1 shl i) != 0) r = r or (1 shl (bits - 1 - i))
        }
        return r
    }

    /** 格納されているチェックサムの値（格納幅・並びに従って読む） */
    fun readStoredChecksum(c: Checksum, data: ByteArray): Long {
        var v = 0L
        if (c.bigEndian) {
            for (i in 0 until c.width) v = (v shl 8) or (data[c.offset + i].toLong() and 0xFF)
        } else {
            for (i in c.width - 1 downTo 0) v = (v shl 8) or (data[c.offset + i].toLong() and 0xFF)
        }
        return v
    }

    /** 全チェックサムが今のデータと合っているか（チェックサムの無いプラグインでは常に true） */
    fun checksumsValid(p: Plugin, data: ByteArray): Boolean =
        p.checksums.all { readStoredChecksum(it, data) == computeChecksum(it, data) }

    /**
     * セーブ全体が「空白」（消去された状態）かどうか。
     * チェックサムの格納場所を除く全バイトが 0xFF で一様、または 0x00 で一様な場合に true。
     * 実データのあるセーブは決してこの形にはならない。空白のまま保存すると、
     * チェックサムだけが正しく付け直されて「正しい空白セーブ」になり、元に戻せなくなるため、
     * 保存側でこの判定を使って止める。
     */
    fun isBlankImage(p: Plugin, data: ByteArray): Boolean {
        if (data.isEmpty()) return false
        val stored = BooleanArray(data.size)
        for (c in p.checksums) {
            val end = minOf(c.offset + c.width, data.size)
            for (i in c.offset until end) stored[i] = true
        }
        var allFf = true
        var allZero = true
        for (i in data.indices) {
            if (stored[i]) continue
            if (data[i] != 0xFF.toByte()) allFf = false
            if (data[i] != 0.toByte()) allZero = false
            if (!allFf && !allZero) return false
        }
        return allFf || allZero
    }

    private fun writeStoredChecksum(out: ByteArray, c: Checksum, v: Long) {
        for (i in 0 until c.width) {
            val shift = if (c.bigEndian) 8 * (c.width - 1 - i) else 8 * i
            out[c.offset + i] = (v shr shift).toByte()
        }
    }

    /**
     * チェックサムだけを計算し直して書き込んだ新しいバイト列を返す（元の [data] は変えない）。
     * ブロックは書かれた順に処理し、後のブロックは前のブロックが書いた値も含めて計算する。
     */
    fun fixChecksums(p: Plugin, data: ByteArray): ByteArray {
        val out = data.copyOf()
        for (c in p.checksums) writeStoredChecksum(out, c, computeChecksum(c, out))
        return out
    }

    /**
     * 全項目を1回で反映した新しいバイト列を返す（元の [data] は変えない）。
     * [values] は項目と同じ並びで、数値・選択肢は値、フラグは 0/1。
     * 値が範囲に合わないものが1つでもあれば Invalid で落とし、何も書いたことにならない。
     * 項目の反映のあと、チェックサムは書かれた順に全部計算し直して書き込む。
     */
    fun applyAll(p: Plugin, data: ByteArray, values: LongArray): ByteArray {
        if (values.size != p.entries.size) fail(Reason.SHAPE, "value count does not match entries")
        val out = data.copyOf()
        for ((i, e) in p.entries.withIndex()) {
            val v = values[i]
            when (e) {
                is Entry.Number -> {
                    if (v < e.min || v > e.max) fail(Reason.RANGE, "value for '${e.label}' is out of range")
                    writeNumber(out, e, v)
                }
                is Entry.Choice -> {
                    if (v < 0 || v > typeMax(e.width)) fail(Reason.RANGE, "value for '${e.label}' does not fit the type")
                    writeNumber(out, e, v)
                }
                is Entry.Flag -> {
                    if (v != 0L && v != 1L) fail(Reason.SHAPE, "flag value must be 0 or 1")
                    val b = out[e.offset].toInt() and 0xFF
                    out[e.offset] = (if (v == 1L) b or (1 shl e.bit) else b and (1 shl e.bit).inv()).toByte()
                }
            }
        }
        for (c in p.checksums) writeStoredChecksum(out, c, computeChecksum(c, out))
        return out
    }

    private fun writeNumber(out: ByteArray, e: Entry, v: Long) {
        for (i in 0 until e.width) {
            val shift = if (e.bigEndian) 8 * (e.width - 1 - i) else 8 * i
            out[e.offset + i] = (v shr shift).toByte()
        }
    }

    /** 一時ファイル経由で書く（途中で止まっても、元のファイルが半端な中身にならない） */
    fun writeAtomic(file: File, bytes: ByteArray): Boolean = runCatching {
        file.parentFile?.mkdirs()
        val tmp = File(file.path + ".mgbatmp")
        tmp.writeBytes(bytes)
        if (!tmp.renameTo(file)) {
            tmp.copyTo(file, overwrite = true)
            tmp.delete()
        }
        true
    }.getOrDefault(false)
}
