package com.mgba.emulator

import java.util.Locale

/**
 * セーブエディタのプラグイン置き場（GitHub リポジトリ）まわりの純粋な部分（Android に依存しない）。
 *
 * 置き場は yyoossk/mgba-saveedit-plugins で、構成は <機種>/<言語>/<プラグイン>.json。
 * 機種は "gb" / "gbc" / "gba"、言語はこのアプリの19言語のタグ。
 * ここにあるのは「機種の判定・言語タグへの変換・URL の組み立て・一覧 JSON の読み取り」だけで、
 * 通信そのものは SaveEditActivity が持つ。落としたファイルの検証と保存は手動取り込みと全く同じ
 * （SaveEditCore.load / targetError を通して files/saveedit/<印>/ へ）。
 */
object PluginRepo {

    const val OWNER = "yyoossk"
    const val REPO = "mgba-saveedit-plugins"
    const val BRANCH = "main"

    /** 置き場の言語フォルダ（このアプリの19言語。並びは言語ピッカーの表示順） */
    val LANGS: List<String> = listOf(
        "ja", "en", "zh-CN", "zh-TW", "ko", "es", "pt-BR", "fr", "de", "it",
        "ru", "uk", "pl", "tr", "ar", "id", "vi", "th", "hi",
    )

    private val SIMPLE_LANGS = setOf(
        "ja", "en", "ko", "es", "fr", "de", "it", "ru", "uk", "pl", "tr", "ar", "vi", "th", "hi",
    )

    /** 一覧に出すプラグイン1件分 */
    data class RemotePlugin(val fileName: String, val displayName: String, val size: Long)

    /**
     * ROM ヘッダーから機種を決める（RomStore.gameCodeOf / Library と同じ見方）。
     * 0xB2 が 0x96 なら GBA。そうでなければ 0x143 の CGB フラグが 0x80 / 0xC0 のとき GBC、それ以外は GB。
     * ヘッダーが短くて判断できないときは null。
     */
    fun platformOf(header: ByteArray): String? {
        if (header.size > 0xB2 && (header[0xB2].toInt() and 0xFF) == 0x96) return "gba"
        if (header.size > 0x143) {
            val cgb = header[0x143].toInt() and 0xFF
            return if (cgb == 0x80 || cgb == 0xC0) "gbc" else "gb"
        }
        return null
    }

    /**
     * アプリの表示言語を置き場の言語タグへ写す。
     * 中国語は繁体（台・港・澳／Hant）なら zh-TW、それ以外は zh-CN。ポルトガル語はアプリが
     * ブラジル用しか無いので pt-BR。インドネシア語は古い言語コード "in" でも "id" でも id。
     * 対応が無い言語は en に落とす。
     */
    fun localeTag(locale: Locale): String {
        return when (val lang = locale.language) {
            "zh" -> {
                val country = locale.country
                if (locale.script == "Hant" || country == "TW" || country == "HK" || country == "MO") "zh-TW" else "zh-CN"
            }
            "pt" -> "pt-BR"
            "in", "id" -> "id"
            else -> if (lang in SIMPLE_LANGS) lang else "en"
        }
    }

    /** フォルダ一覧を取る GitHub API の URL */
    fun listingUrl(platform: String, lang: String): String =
        "https://api.github.com/repos/$OWNER/$REPO/contents/$platform/$lang"

    /** プラグイン本体（raw）の URL。ファイル名は URL 用にエンコードする */
    fun rawUrl(platform: String, lang: String, fileName: String): String =
        "https://raw.githubusercontent.com/$OWNER/$REPO/$BRANCH/$platform/$lang/${encodeSegment(fileName)}"

    private fun encodeSegment(s: String): String {
        val hex = "0123456789ABCDEF"
        val sb = StringBuilder()
        for (b in s.toByteArray(Charsets.UTF_8)) {
            val c = b.toInt() and 0xFF
            val ch = c.toChar()
            if (ch in 'A'..'Z' || ch in 'a'..'z' || ch in '0'..'9' || ch == '.' || ch == '_' || ch == '-') {
                sb.append(ch)
            } else {
                sb.append('%').append(hex[c shr 4]).append(hex[c and 0xF])
            }
        }
        return sb.toString()
    }

    /**
     * GitHub の contents API の応答（一覧）を読む。
     * "type" が "file" で名前が ".json" で終わるものだけを、表示名（.json を除いた名前）の順で返す。
     * 応答が配列でない（エラー応答など）・壊れているときは空の一覧を返す（落とさない）。
     */
    fun parseListing(text: String): List<RemotePlugin> {
        val root = try {
            JsonReader(text).read()
        } catch (e: Exception) {
            return emptyList()
        }
        val arr = root as? List<*> ?: return emptyList()
        val out = ArrayList<RemotePlugin>()
        for (item in arr) {
            val obj = item as? Map<*, *> ?: continue
            if (obj["type"] != "file") continue
            val name = obj["name"] as? String ?: continue
            if (!name.endsWith(".json")) continue
            val size = (obj["size"] as? Number)?.toLong() ?: 0L
            out += RemotePlugin(name, name.removeSuffix(".json"), size)
        }
        return out.sortedBy { it.displayName.lowercase() }
    }

    // ---------- 一覧 JSON を読むための最小の読み取り（この応答の形に必要な分だけ） ----------

    private class JsonReader(private val text: String) {
        private var i = 0
        private val maxDepth = 32

        fun read(): Any? {
            val v = value(0)
            ws()
            if (i != text.length) throw IllegalArgumentException("trailing characters")
            return v
        }

        private fun ws() {
            while (i < text.length && (text[i] == ' ' || text[i] == '\t' || text[i] == '\n' || text[i] == '\r')) i++
        }

        private fun value(depth: Int): Any? {
            if (depth > maxDepth) throw IllegalArgumentException("too deeply nested")
            ws()
            if (i >= text.length) throw IllegalArgumentException("unexpected end")
            return when (text[i]) {
                '{' -> obj(depth)
                '[' -> arr(depth)
                '"' -> string()
                't' -> { literal("true"); true }
                'f' -> { literal("false"); false }
                'n' -> { literal("null"); null }
                else -> number()
            }
        }

        private fun literal(word: String) {
            if (!text.regionMatches(i, word, 0, word.length)) throw IllegalArgumentException("bad literal")
            i += word.length
        }

        private fun obj(depth: Int): Map<String, Any?> {
            i++ // '{'
            val map = LinkedHashMap<String, Any?>()
            ws()
            if (i < text.length && text[i] == '}') { i++; return map }
            while (true) {
                ws()
                if (i >= text.length || text[i] != '"') throw IllegalArgumentException("object key must be a string")
                val key = string()
                ws()
                if (i >= text.length || text[i] != ':') throw IllegalArgumentException("missing ':'")
                i++
                map[key] = value(depth + 1)
                ws()
                if (i >= text.length) throw IllegalArgumentException("unterminated object")
                when (text[i]) {
                    ',' -> i++
                    '}' -> { i++; return map }
                    else -> throw IllegalArgumentException("expected ',' or '}'")
                }
            }
        }

        private fun arr(depth: Int): List<Any?> {
            i++ // '['
            val list = ArrayList<Any?>()
            ws()
            if (i < text.length && text[i] == ']') { i++; return list }
            while (true) {
                list += value(depth + 1)
                ws()
                if (i >= text.length) throw IllegalArgumentException("unterminated array")
                when (text[i]) {
                    ',' -> i++
                    ']' -> { i++; return list }
                    else -> throw IllegalArgumentException("expected ',' or ']'")
                }
            }
        }

        private fun string(): String {
            i++ // '"'
            val sb = StringBuilder()
            while (true) {
                if (i >= text.length) throw IllegalArgumentException("unterminated string")
                val c = text[i]
                when {
                    c == '"' -> { i++; return sb.toString() }
                    c == '\\' -> {
                        i++
                        if (i >= text.length) throw IllegalArgumentException("bad escape")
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
                                if (i + 4 >= text.length) throw IllegalArgumentException("bad unicode escape")
                                val code = text.substring(i + 1, i + 5).toIntOrNull(16)
                                    ?: throw IllegalArgumentException("bad unicode escape")
                                i += 4
                                sb.append(code.toChar())
                            }
                            else -> throw IllegalArgumentException("bad escape")
                        }
                        i++
                    }
                    c < ' ' -> throw IllegalArgumentException("control character in string")
                    else -> { sb.append(c); i++ }
                }
            }
        }

        private fun number(): Number {
            val start = i
            if (i < text.length && text[i] == '-') i++
            while (i < text.length && text[i].isDigit()) i++
            var real = false
            if (i < text.length && text[i] == '.') {
                real = true
                i++
                while (i < text.length && text[i].isDigit()) i++
            }
            if (i < text.length && (text[i] == 'e' || text[i] == 'E')) {
                real = true
                i++
                if (i < text.length && (text[i] == '+' || text[i] == '-')) i++
                while (i < text.length && text[i].isDigit()) i++
            }
            if (i == start) throw IllegalArgumentException("bad value")
            val raw = text.substring(start, i)
            return if (real) raw.toDoubleOrNull() ?: throw IllegalArgumentException("bad number")
            else raw.toLongOrNull() ?: raw.toDoubleOrNull() ?: throw IllegalArgumentException("bad number")
        }
    }
}
