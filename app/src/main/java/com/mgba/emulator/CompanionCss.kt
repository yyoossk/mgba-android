package com.mgba.emulator

import android.graphics.Color

/**
 * GBADuo 型パックの style.css のうち、レイアウト表示に使う範囲の CSS 解釈。
 * セレクタ（タグ / .class / #id / 子孫 / カンマ）、カスケードと詳細度、
 * 状態の疑似クラス（:pressed / :active / :disabled は状態条件として保持し、
 * ノードの状態と合うときだけ規則が合う。それ以外の疑似クラスは読み飛ばす）、
 * var()（:root と、祖先・自要素のクラスに定義されたカスタムプロパティの継承）、
 * @media（orientation と、デザイン座標と比べる幅・高さ条件）に対応する。
 * 理解できない @media 条件は、本家と同じく一致しない側（読み飛ばし）に倒す。
 * 値の単位はパックのデザイン座標（px）のまま扱い、拡大縮小は View 側で行う。
 */
class CompanionCss(cssText: String, private val landscape: Boolean, private val screenWidth: Int, private val screenHeight: Int) {

    class Simple(val tag: String?, val id: String?, val classes: Set<String>, val root: Boolean = false, val states: Set<String> = emptySet()) {
        // 疑似クラスは本家と同じくクラスと同じ桁で詳細度へ数える
        val specificity: Int get() = (if (id != null) 100 else 0) + (classes.size + states.size) * 10 + (if (tag != null) 1 else 0)
    }

    class Rule(val chain: List<Simple>, val decls: Map<String, String>, val order: Int) {
        val specificity: Int get() = chain.sumOf { it.specificity }
    }

    val rules = mutableListOf<Rule>()
    val vars = mutableMapOf<String, String>()

    init {
        parse(stripComments(cssText), mediaOk = true, depth = 0)
        // :root のカスタムプロパティを集める
        for (r in rules) {
            if (r.chain.size == 1 && r.chain[0].root) {
                for ((k, v) in r.decls) if (k.startsWith("--")) vars[k] = v
            }
        }
    }

    private fun stripComments(s: String): String {
        val sb = StringBuilder()
        var i = 0
        while (i < s.length) {
            if (i + 1 < s.length && s[i] == '/' && s[i + 1] == '*') {
                val end = s.indexOf("*/", i + 2)
                i = if (end < 0) s.length else end + 2
            } else {
                sb.append(s[i]); i++
            }
        }
        return sb.toString()
    }

    private fun parse(css: String, mediaOk: Boolean, depth: Int) {
        var i = 0
        val n = css.length
        while (i < n) {
            while (i < n && css[i].isWhitespace()) i++
            if (i >= n) break
            if (css.startsWith("@media", i)) {
                val brace = css.indexOf('{', i)
                if (brace < 0) break
                val query = css.substring(i, brace)
                val (block, after) = readBlock(css, brace)
                // 入れ子が深すぎる @media は一致しないものとして読み飛ばす
                // （細工された CSS で再帰が際限なく深くなるのを防ぐ。ネイティブ側
                // JSON DOM の深さ歯止めと同じ桁）
                val ok = mediaOk && depth < MAX_MEDIA_DEPTH && mediaMatches(query)
                if (ok) parse(block, true, depth + 1)
                i = after
            } else if (css[i] == '@') {
                // @font-face 等は読み飛ばす
                val brace = css.indexOf('{', i)
                val semi = css.indexOf(';', i)
                i = when {
                    brace >= 0 && (semi < 0 || brace < semi) -> readBlock(css, brace).second
                    semi >= 0 -> semi + 1
                    else -> n
                }
            } else {
                val brace = css.indexOf('{', i)
                if (brace < 0) break
                val selectorText = css.substring(i, brace).trim()
                val (block, after) = readBlock(css, brace)
                if (mediaOk) addRule(selectorText, block)
                i = after
            }
        }
    }

    /** css[start] == '{' のブロック中身と、閉じ括弧の次の位置を返す */
    private fun readBlock(css: String, start: Int): Pair<String, Int> {
        var depth = 0
        var i = start
        while (i < css.length) {
            when (css[i]) {
                '{' -> depth++
                '}' -> {
                    depth--
                    if (depth == 0) return css.substring(start + 1, i) to i + 1
                }
            }
            i++
        }
        return css.substring(start + 1) to css.length
    }

    /**
     * @media のクエリ（"@media" から "{" の手前まで全体）への一致判定。
     * カンマ区切りの選択肢はどれか1つ合えばよい。各選択肢は媒体タイプと
     * 括弧の条件の全てが合うときに一致する。幅・高さ条件はデザイン座標
     * （screenWidth／screenHeight、この CSS の px と同じ座標系）と比べる。
     * 理解できない条件・媒体タイプは本家と同じく一致しない側へ倒す。
     */
    private fun mediaMatches(query: String): Boolean {
        val body = query.lowercase().removePrefix("@media").trim()
        if (body.isEmpty()) return true
        return splitTopLevel(body, ',').any { mediaAlternativeMatches(it) }
    }

    private fun mediaAlternativeMatches(altRaw: String): Boolean {
        var alt = altRaw.trim()
        var negated = false
        if (alt.startsWith("not ")) {
            negated = true
            alt = alt.removePrefix("not ").trim()
        } else if (alt.startsWith("only ")) {
            alt = alt.removePrefix("only ").trim()
        }
        val conds = Regex("\\(([^()]*)\\)").findAll(alt).map { it.groupValues[1].trim() }.toList()
        val bare = alt.replace(Regex("\\([^()]*\\)"), " ")
            .split(Regex("\\s+")).filter { it.isNotEmpty() && it != "and" }
        val typeOk = bare.isEmpty() || bare.all { it == "all" || it == "screen" }
        val result = typeOk && conds.all { mediaConditionMatches(it) }
        return if (negated) !result else result
    }

    private fun mediaConditionMatches(cond: String): Boolean {
        val c = cond.trim()
        // 範囲構文（width >= 400px 等）は未対応のため一致しない側へ倒す
        if (c.contains('<') || c.contains('>') || c.contains('=')) return false
        val colon = c.indexOf(':')
        if (colon < 0) {
            // 値なしの条件は width / height だけ真（本家と同じ）
            return c == "width" || c == "height"
        }
        val name = c.substring(0, colon).trim()
        val value = c.substring(colon + 1).trim()
        return when (name) {
            "orientation" -> when (value) {
                "portrait" -> !landscape
                "landscape" -> landscape
                else -> false
            }
            "width", "height", "min-width", "max-width", "min-height", "max-height" -> {
                val len = parseLength(value) ?: return false
                if (len.second) return false // % はデザイン座標と比べられないため一致しない側へ
                val actual = if (name.endsWith("width")) screenWidth.toFloat() else screenHeight.toFloat()
                when {
                    name.startsWith("min-") -> actual >= len.first
                    name.startsWith("max-") -> actual <= len.first
                    else -> kotlin.math.abs(actual - len.first) < 0.5f
                }
            }
            else -> false // aspect-ratio 等、理解できない条件は一致しない側へ倒す
        }
    }

    /** 括弧の深さ0にある区切り文字で割る */
    private fun splitTopLevel(s: String, sep: Char): List<String> {
        val out = mutableListOf<String>()
        var depth = 0
        val cur = StringBuilder()
        for (ch in s) {
            when (ch) {
                '(' -> { depth++; cur.append(ch) }
                ')' -> { depth--; cur.append(ch) }
                sep -> if (depth == 0) { out += cur.toString(); cur.clear() } else cur.append(ch)
                else -> cur.append(ch)
            }
        }
        out += cur.toString()
        return out
    }

    private fun addRule(selectorText: String, block: String) {
        val decls = parseDecls(block)
        if (decls.isEmpty()) return
        for (sel in selectorText.split(',')) {
            val chain = parseSelector(sel.trim())
            if (chain.isNotEmpty()) rules += Rule(chain, decls, rules.size)
        }
    }

    private fun parseDecls(block: String): Map<String, String> {
        val out = linkedMapOf<String, String>()
        for (part in block.split(';')) {
            val colon = part.indexOf(':')
            if (colon <= 0) continue
            val key = part.substring(0, colon).trim().lowercase()
            val value = part.substring(colon + 1).trim()
            if (key.isNotEmpty() && value.isNotEmpty()) out[key] = value
        }
        return out
    }

    private fun parseSelector(sel: String): List<Simple> {
        if (sel.isEmpty()) return emptyList()
        val out = mutableListOf<Simple>()
        for (part in sel.split(Regex("\\s+"))) {
            if (part.isEmpty() || part == ">") continue
            if (part == ":root") {
                out += Simple(null, null, emptySet(), root = true)
                continue
            }
            var tag: String? = null
            var id: String? = null
            val classes = mutableSetOf<String>()
            val states = mutableSetOf<String>()
            var i = 0
            val sb = StringBuilder()
            fun flush() {
                if (sb.isNotEmpty()) {
                    if (tag == null) tag = sb.toString()
                    sb.clear()
                }
            }
            while (i < part.length) {
                when (part[i]) {
                    '.' -> { flush(); i++; val s = i; while (i < part.length && (part[i].isLetterOrDigit() || part[i] == '-' || part[i] == '_')) i++; classes += part.substring(s, i) }
                    '#' -> { flush(); i++; val s = i; while (i < part.length && (part[i].isLetterOrDigit() || part[i] == '-' || part[i] == '_')) i++; id = part.substring(s, i) }
                    ':' -> { // 疑似クラス: 状態条件になるものだけ保持し、それ以外は読み飛ばす
                        i++; val s = i; while (i < part.length && (part[i].isLetterOrDigit() || part[i] == '-')) i++
                        val name = part.substring(s, i)
                        if (name == "pressed" || name == "active" || name == "disabled") states += name
                    }
                    '*' -> i++
                    else -> { sb.append(part[i]); i++ }
                }
            }
            flush()
            out += Simple(tag, id, classes, states = states)
        }
        return out
    }

    private fun matchesSimple(s: Simple, tag: String, id: String?, classes: Set<String>, states: Set<String>): Boolean {
        if (s.root) return false
        if (s.tag != null && s.tag != tag) return false
        if (s.id != null && s.id != id) return false
        return classes.containsAll(s.classes) && states.containsAll(s.states)
    }

    /**
     * ノードに合う宣言をカスケード順にまとめる。
     * ancestors は親→祖先の (tag, id, classes) の列。
     * states は自要素の状態（"pressed" / "active" / "disabled"）、ancestorStates は
     * ancestors と同じ並びの各祖先の状態。状態条件を持つ規則は、対象の要素が
     * その状態にあるときだけ合う。省略時は状態なし（状態条件の規則は合わない）。
     */
    fun styleFor(tag: String, id: String?, classes: Set<String>, ancestors: List<Triple<String, String?, Set<String>>>, states: Set<String> = emptySet(), ancestorStates: List<Set<String>> = emptyList()): Map<String, String> {
        val matched = mutableListOf<Rule>()
        for (r in rules) {
            val chain = r.chain
            if (chain.isEmpty()) continue
            if (!matchesSimple(chain.last(), tag, id, classes, states)) continue
            var ai = 0
            var ok = true
            for (ci in chain.size - 2 downTo 0) {
                var found = false
                while (ai < ancestors.size) {
                    val a = ancestors[ai]
                    val aStates = ancestorStates.getOrElse(ai) { emptySet() }
                    ai++
                    if (matchesSimple(chain[ci], a.first, a.second, a.third, aStates)) { found = true; break }
                }
                if (!found) { ok = false; break }
            }
            if (ok) matched += r
        }
        matched.sortWith(compareBy<Rule> { it.specificity }.thenBy { it.order })
        val out = linkedMapOf<String, String>()
        for (r in matched) out.putAll(r.decls)
        return out
    }

    /**
     * ノードが継承するカスタムプロパティ（--x）を集める。
     * 祖先（ルート側から順に）と自要素に合う規則の -- 定義を重ね、
     * 後に重ねた側（近い要素・自要素）が勝つ（CSS の継承と同じ）。
     * :root の定義は vars 側にあり、ここで集めた値がそちらより優先される
     * （resolveVars が local を先に見る）。
     * ancestors は親→祖先の列で、要素 ancestors[i] の祖先は ancestors[i+1..]。
     */
    fun varsFor(tag: String, id: String?, classes: Set<String>, ancestors: List<Triple<String, String?, Set<String>>>, states: Set<String> = emptySet(), ancestorStates: List<Set<String>> = emptyList()): Map<String, String> {
        val out = linkedMapOf<String, String>()
        for (i in ancestors.indices.reversed()) {
            val a = ancestors[i]
            val above = ancestors.subList(i + 1, ancestors.size)
            val aboveStates = ancestorStates.subList(minOf(i + 1, ancestorStates.size), ancestorStates.size)
            for ((k, v) in styleFor(a.first, a.second, a.third, above, ancestorStates.getOrElse(i) { emptySet() }, aboveStates)) {
                if (k.startsWith("--")) out[k] = v
            }
        }
        for ((k, v) in styleFor(tag, id, classes, ancestors, states, ancestorStates)) {
            if (k.startsWith("--")) out[k] = v
        }
        return out
    }

    /** var(--x) / var(--x, fallback) を解決する */
    fun resolveVars(value: String, local: Map<String, String> = emptyMap()): String {
        var v = value
        var guard = 0
        while (guard++ < 8) {
            val start = v.indexOf("var(")
            if (start < 0) break
            var depth = 0
            var end = -1
            for (i in start until v.length) {
                if (v[i] == '(') depth++
                if (v[i] == ')') { depth--; if (depth == 0) { end = i; break } }
            }
            if (end < 0) break
            val inner = v.substring(start + 4, end)
            val comma = inner.indexOf(',')
            val name = (if (comma >= 0) inner.substring(0, comma) else inner).trim()
            val fallback = if (comma >= 0) inner.substring(comma + 1).trim() else ""
            val replacement = local[name] ?: vars[name] ?: fallback
            v = v.substring(0, start) + replacement + v.substring(end + 1)
        }
        return v
    }

    companion object {
        /** @media の入れ子を潜る深さの上限 */
        private const val MAX_MEDIA_DEPTH = 64

        private val NAMED = mapOf(
            "white" to Color.WHITE, "black" to Color.BLACK, "red" to Color.RED,
            "green" to Color.GREEN, "blue" to Color.BLUE, "yellow" to Color.YELLOW,
            "cyan" to Color.CYAN, "magenta" to Color.MAGENTA, "gray" to Color.GRAY,
            "grey" to Color.GRAY, "transparent" to Color.TRANSPARENT,
            "orange" to 0xFFFFA500.toInt(), "purple" to 0xFF800080.toInt(),
            "pink" to 0xFFFFC0CB.toInt(), "brown" to 0xFFA52A2A.toInt(),
            "lime" to 0xFF00FF00.toInt(), "navy" to 0xFF000080.toInt(),
            "teal" to 0xFF008080.toInt(), "silver" to 0xFFC0C0C0.toInt(),
            "gold" to 0xFFFFD700.toInt(),
        )

        fun parseColor(raw: String?): Int? {
            if (raw == null) return null
            val s = raw.trim().lowercase()
            if (s.isEmpty()) return null
            NAMED[s]?.let { return it }
            if (s.startsWith("#")) {
                val hex = s.substring(1)
                return runCatching {
                    when (hex.length) {
                        3 -> Color.rgb(
                            Integer.parseInt(hex.substring(0, 1).repeat(2), 16),
                            Integer.parseInt(hex.substring(1, 2).repeat(2), 16),
                            Integer.parseInt(hex.substring(2, 3).repeat(2), 16),
                        )
                        4 -> Color.argb(
                            Integer.parseInt(hex.substring(3, 4).repeat(2), 16),
                            Integer.parseInt(hex.substring(0, 1).repeat(2), 16),
                            Integer.parseInt(hex.substring(1, 2).repeat(2), 16),
                            Integer.parseInt(hex.substring(2, 3).repeat(2), 16),
                        )
                        6 -> Color.rgb(
                            Integer.parseInt(hex.substring(0, 2), 16),
                            Integer.parseInt(hex.substring(2, 4), 16),
                            Integer.parseInt(hex.substring(4, 6), 16),
                        )
                        8 -> Color.argb(
                            Integer.parseInt(hex.substring(6, 8), 16),
                            Integer.parseInt(hex.substring(0, 2), 16),
                            Integer.parseInt(hex.substring(2, 4), 16),
                            Integer.parseInt(hex.substring(4, 6), 16),
                        )
                        else -> null
                    }
                }.getOrNull()
            }
            if (s.startsWith("rgb")) {
                // 読めない断片（"1.2.3" や "." 等）で例外を投げず、色指定なしに倒す
                // （# 分岐と同じ作法）
                return runCatching {
                    val nums = Regex("[0-9.]+").findAll(s).map { it.value.toDouble() }.toList()
                    if (nums.size >= 3) {
                        val a = if (nums.size >= 4) (nums[3] * 255).toInt() else 255
                        Color.argb(a, nums[0].toInt(), nums[1].toInt(), nums[2].toInt())
                    } else null
                }.getOrNull()
            }
            return null
        }

        /** "12px" / "12" / "50%" → 数値（% は percent に入れて返す） */
        fun parseLength(raw: String?): Pair<Float, Boolean>? {
            if (raw == null) return null
            val s = raw.trim().lowercase()
            if (s.isEmpty() || s == "auto") return null
            val percent = s.endsWith("%")
            val num = s.removeSuffix("%").removeSuffix("px").toFloatOrNull() ?: return null
            return num to percent
        }
    }
}
