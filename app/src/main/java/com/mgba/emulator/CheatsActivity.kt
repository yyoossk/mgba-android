package com.mgba.emulator

import android.view.KeyEvent
import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.text.InputType
import android.view.Gravity
import android.view.ViewGroup
import android.widget.CheckBox
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import java.io.File

/** チートの 1 組（名前・コード・オンオフ・形式・グループ・押し続けボタン） */
data class Cheat(var name: String, var codes: String, var enabled: Boolean, var directive: String = "", var group: String = "", var held: Int = 0)

/** 「押している間だけ効く」の対象にできるボタンのビット（NativeLib.KEY_* と同じ並び。0 = 押し続けではない） */
internal val CHEAT_HELD_BUTTONS = intArrayOf(1, 2, 4, 8, 16, 32, 64, 128, 256, 512)

/** 転送ファイルの読み取り結果（組の一覧＋プリセット（名前 → 組の鍵ごとのオン・オフ）） */
class CheatTransfer(val cheats: MutableList<Cheat>, val presets: List<Pair<String, Map<String, Boolean>>>)

/**
 * mGBA 形式のチートファイル
 *   !disabled      ← 次の組がオフ
 *   # 名前
 *   コード
 * グループ分けは、このアプリ独自の拡張として「!group:グループ名」の行を組の前に置く。
 *   コア（mGBA 本体）の読み取りでは、知らない「!」の行は形式の指定として集められるだけで、
 *   GB 側は全て無視し、GBA 側も GSAv1・PARv3 など決まった文字列にだけ反応するので、
 *   「group:…」が紛れてもコードの効き方は変わらない（実ソースで確認済み）。
 *   グループの無いファイルは従来と全く同じ読み書きになる
 *
 * 転送用の書き出し・読み込み（他の端末・他のゲームへ持ち出す）も、この形式のまま使う。
 *   書き出し = save の出力そのもの。名前・コード・オンオフ・形式・グループ・並び順の全てが入る。
 *   読み込み = parseTransfer（厳密版）。壊れたファイルは全体を断り、一部だけ取り込むことはしない。
 *   別のゲームへの読み込みは、利用者がそのゲームのチート画面でファイルを選んだときだけ起きる
 *   （自動でゲーム間にコピーする仕組みは無い）
 *
 * 「押している間だけ効く」は、組の前に「!held:ボタンのビット」の行を置く（NativeLib.KEY_* のビットで、
 *   A=1・B=2・SELECT=4・START=8・右=16・左=32・上=64・下=128・R=256・L=512）。
 *   「!group:」と同じで、コアは知らない行として集めるだけで効き方は変わらない。
 *   実行時の切り替えは HeldCheats が行い、コア側の組の有効・無効をボタンの状態で切り替える。
 *   ただし、無効にしたときに効果が元に戻るのは ROM へのパッチ型だけ（コアの mCheatRefresh が
 *   有効時に当てて無効時に元の値を戻す）。RAM へ書き込む型は書き込んだ値が残るので、
 *   押し続けにできるのは cheatHeldCapable が真になる組だけに限る
 *
 * プリセット（オン・オフの組み合わせ）はチートファイルには書かず RomStore に置くが、
 *   転送用の書き出しには末尾へ次の形で含め、読み込みで相手先の RomStore へ戻す（往復させるため）。
 *     !preset:プリセット名（\ は \\、タブ・改行は \t \n と逃がす）
 *     !state:組の鍵=1    ← その組はオン（=0 はオフ）。鍵は RomStore.cheatMemoKey（コードの組のハッシュ）
 *   通常の load では、この 2 種の行は組の形式指定とは扱わず読み飛ばす
 */
object CheatFile {
    fun load(file: File): MutableList<Cheat> {
        if (!file.exists()) return ArrayList()
        return runCatching { parse(file.readLines()) }.getOrElse { ArrayList() }
    }

    /**
     * 指紋照合用の安い印（更新時刻：長さ）。中身は一切読まないので、
     * 巨大なファイルでも定期照合に使える（load の全量読みは照合には使わない）。
     * 通常の読み込み・適用（load）は従来どおり上限なしのまま変えない
     */
    fun stamp(file: File): String =
        if (file.isFile) "${file.lastModified()}:${file.length()}" else "none"

    /** 行の集まりをチートの一覧にする（load の中身そのもの） */
    fun parse(lines: List<String>): MutableList<Cheat> {
        val list = ArrayList<Cheat>()
        var disabledNext = false
        var directiveNext = ""
        var groupNext = ""
        var heldNext = 0
        var cur: Cheat? = null
        for (raw in lines) {
            val line = raw.trimEnd()
            when {
                line == "!disabled" -> disabledNext = true
                line.startsWith("!group:") -> groupNext = line.removePrefix("!group:").trim()
                line.startsWith("!held:") -> {
                    // 値がボタンのビットとして読めるときだけ拾う。読めない行は形式指定として残す（保存で残る）
                    val v = line.removePrefix("!held:").trim().toIntOrNull()
                    if (v != null && v in CHEAT_HELD_BUTTONS) heldNext = v else directiveNext = line.removePrefix("!")
                }
                line.startsWith("!preset:") || line.startsWith("!state:") -> Unit // プリセットは RomStore の領分。組の行としては扱わない
                line.startsWith("!") -> directiveNext = line.removePrefix("!") // コードの形式（GSAv1・PARv3 など）
                line.startsWith("#") -> {
                    cur = Cheat(line.removePrefix("#").trim(), "", !disabledNext, directiveNext, groupNext, heldNext)
                    list += cur
                    disabledNext = false
                    directiveNext = ""
                    groupNext = ""
                    heldNext = 0
                }
                line.isBlank() -> Unit
                else -> {
                    if (cur == null) {
                        cur = Cheat("#", "", !disabledNext, "", groupNext, heldNext)
                        list += cur
                        disabledNext = false
                        groupNext = ""
                        heldNext = 0
                    }
                    cur.codes = if (cur.codes.isEmpty()) line.trim() else cur.codes + "\n" + line.trim()
                }
            }
        }
        return list
    }

    /** 保存できたかどうかを返す。書き込みの失敗は例外にせず false で返す（読み側の load と同じ作法） */
    fun save(file: File, list: List<Cheat>): Boolean {
        val sb = StringBuilder()
        for (c in list) {
            if (!c.enabled) sb.append("!disabled\n")
            if (c.directive.isNotEmpty()) sb.append('!').append(c.directive).append('\n')
            if (c.group.isNotEmpty()) sb.append("!group:").append(c.group.replace('\n', ' ').trim()).append('\n')
            if (c.held != 0) sb.append("!held:").append(c.held).append('\n')
            sb.append("# ").append(c.name.replace('\n', ' ')).append('\n')
            c.codes.lines().map { it.trim() }.filter { it.isNotEmpty() }.forEach { sb.append(it).append('\n') }
        }
        return runCatching { file.writeText(sb.toString()) }.isSuccess
    }

    /** グループの付いた組の数（libretro 形式への書き出しで落とす数の数え用） */
    fun groupedCount(list: List<Cheat>): Int = list.count { it.group.isNotEmpty() }

    /** 今の一覧にあるグループ名（重複なし・出てきた順） */
    fun groupNames(list: List<Cheat>): List<String> {
        val out = ArrayList<String>()
        for (c in list) if (c.group.isNotEmpty() && c.group !in out) out += c.group
        return out
    }

    /**
     * 転送用ファイル（他の端末・他のゲームへ持ち出す書き出し）の厳密な読み取り。
     * 形式は save が書く mGBA 形式そのもの（このファイルの先頭の説明が仕様）。
     * 通常の load と違い、1 行でも形式に合わない行があれば全体を null で断る
     * （途中で壊れたファイルを「読めたところまで」取り込むことはしない）。
     * コード行の形の判定は、手入力の形式チェックと同じ物差し（GB の形か GBA の形か、
     * どちらかに合えばよい。取り込む先の機種との合否は、使う側の責任として区別しない）
     */
    fun parseTransfer(text: String): MutableList<Cheat>? = parseTransferData(text)?.cheats

    /**
     * 転送ファイルの厳密な読み取り（組の一覧＋プリセット）。parseTransfer の中身で、
     * プリセットも要る読み込み（取り込みの確認・適用）はこちらを使う。
     * プリセットの検証：名前は逃がしを戻して空でないこと、状態の行は「鍵=0 か 1」で
     * プリセットの開始行より後にだけ現れること、状態の無いプリセットは認めない
     */
    fun parseTransferData(text: String): CheatTransfer? {
        val lines = text.lines()
        if (lines.size > 200_000) return null
        val presets = LinkedHashMap<String, LinkedHashMap<String, Boolean>>()
        var preset: LinkedHashMap<String, Boolean>? = null
        for (raw in lines) {
            val line = raw.trim()
            when {
                line.isEmpty() -> Unit
                line == "!disabled" -> Unit
                line.startsWith("!group:") -> if (line.removePrefix("!group:").trim().isEmpty()) return null
                line.startsWith("!held:") -> {
                    val v = line.removePrefix("!held:").trim().toIntOrNull()
                    if (v == null || v !in CHEAT_HELD_BUTTONS) return null
                }
                line.startsWith("!preset:") -> {
                    val name = transferUnescape(line.removePrefix("!preset:"))
                    if (name.isBlank() || presets.size >= 1_000) return null
                    preset = presets.getOrPut(name) { LinkedHashMap() }
                }
                line.startsWith("!state:") -> {
                    val body = line.removePrefix("!state:")
                    val eq = body.indexOf('=')
                    val key = if (eq > 0) body.substring(0, eq) else ""
                    val value = if (eq > 0) body.substring(eq + 1) else ""
                    if (preset == null || !key.matches(Regex("[0-9A-Za-z_-]{1,80}")) || (value != "0" && value != "1")) return null
                    preset[key] = value == "1"
                }
                line.startsWith("!") -> if (line.length < 2) return null // 形式の指定（中身が空はだめ）
                line.startsWith("#") -> Unit // 名前行
                else -> if (!cheatGbaShapeOk(line) && !cheatGbShapeOk(line)) return null // コード行の形が違う
            }
        }
        if (presets.values.any { it.isEmpty() }) return null // 状態の無いプリセットは形式として認めない
        val list = parse(lines)
        // 組が 1 つも無い・コードが 1 行も無いものは、チートのファイルとして扱わない
        if (list.isEmpty() || list.none { it.codes.isNotBlank() }) return null
        if (list.size > 10_000) return null
        return CheatTransfer(list, presets.map { (name, states) -> name to LinkedHashMap(states) })
    }

    /** プリセット名を転送ファイルの 1 行に収めるための逃がし（RomStore のメモと同じ方式） */
    fun transferEscape(s: String): String {
        val sb = StringBuilder()
        for (ch in s) when (ch) {
            '\\' -> sb.append("\\\\")
            '\n' -> sb.append("\\n")
            '\t' -> sb.append("\\t")
            '\r' -> sb.append("\\r")
            else -> sb.append(ch)
        }
        return sb.toString()
    }

    /** transferEscape の逆 */
    fun transferUnescape(s: String): String {
        val sb = StringBuilder()
        var i = 0
        while (i < s.length) {
            if (s[i] == '\\' && i + 1 < s.length) {
                when (s[i + 1]) {
                    'n' -> { sb.append('\n'); i += 2 }
                    't' -> { sb.append('\t'); i += 2 }
                    'r' -> { sb.append('\r'); i += 2 }
                    '\\' -> { sb.append('\\'); i += 2 }
                    else -> { sb.append(s[i]); i++ }
                }
            } else {
                sb.append(s[i]); i++
            }
        }
        return sb.toString()
    }

    /**
     * ファイルのバイト列を文字列にする（文字化け対策。取り込みは全てこれを通す）。
     *   判定順：(1) BOM（UTF-8 / UTF-16LE / UTF-16BE）→ (2) 厳密な UTF-8 → (3) Shift_JIS → GBK → Big5 → EUC-KR → windows-1252
     *   → (4) どれも合わなければ従来どおり UTF-8（置換あり）。
     *   (3) の候補は、厳密デコードが成功し、置換文字（U+FFFD）・制御文字・私用領域（外字用の領域で、
     *   標準の文字ではない）の文字を含まないものだけを採用する。
     *   複数が成功する場合は順序の早い方を優先する（例：ハングルだけの EUC-KR は GBK でも読めてしまうため GBK になる）。
     *   コード部分は ASCII なので、判定は主に名前のバイト列で決まる。変換はファイル全体に適用する。
     */
    fun decode(bytes: ByteArray): String {
        fun strict(b: ByteArray, cs: java.nio.charset.Charset): String? = try {
            cs.newDecoder()
                .onMalformedInput(java.nio.charset.CodingErrorAction.REPORT)
                .onUnmappableCharacter(java.nio.charset.CodingErrorAction.REPORT)
                .decode(java.nio.ByteBuffer.wrap(b)).toString()
        } catch (e: java.nio.charset.CharacterCodingException) {
            null
        }

        fun clean(s: String) = s.none {
            it == '\uFFFD' || it.code == 0x7F || it.code in 0x80..0x9F || it.code in 0xE000..0xF8FF ||
                (it.code < 0x20 && it != '\t' && it != '\n' && it != '\r')
        }

        fun charset(name: String) = runCatching { java.nio.charset.Charset.forName(name) }.getOrNull()

        // (1) BOM があればそれに従う
        if (bytes.size >= 3 && bytes[0] == 0xEF.toByte() && bytes[1] == 0xBB.toByte() && bytes[2] == 0xBF.toByte()) {
            strict(bytes.copyOfRange(3, bytes.size), Charsets.UTF_8)?.let { return it }
        }
        if (bytes.size >= 2 && bytes[0] == 0xFF.toByte() && bytes[1] == 0xFE.toByte()) {
            charset("UTF-16LE")?.let { cs -> strict(bytes.copyOfRange(2, bytes.size), cs)?.let { return it } }
        }
        if (bytes.size >= 2 && bytes[0] == 0xFE.toByte() && bytes[1] == 0xFF.toByte()) {
            charset("UTF-16BE")?.let { cs -> strict(bytes.copyOfRange(2, bytes.size), cs)?.let { return it } }
        }
        // (2) 厳密な UTF-8
        strict(bytes, Charsets.UTF_8)?.let { return it }
        // (3) 候補を順に試す
        for (name in listOf("Shift_JIS", "GBK", "Big5", "EUC-KR", "windows-1252")) {
            val cs = charset(name) ?: continue
            val s = strict(bytes, cs) ?: continue
            if (clean(s)) return s
        }
        // (4) どれも合わなければ従来どおり
        return String(bytes, Charsets.UTF_8)
    }

    /** libretro 形式（.cht）を読む */
    fun parseCht(text: String): List<Cheat> {
        val map = HashMap<String, String>()
        for (line in text.lines()) {
            val i = line.indexOf('=')
            if (i > 0) map[line.substring(0, i).trim()] = unquoteCht(line.substring(i + 1).trim())
        }
        // 件数の宣言が異常に大きいファイルでも画面が固まらないよう打ち切る（実際の .cht は多くても数百件）
        val n = (map["cheats"]?.toIntOrNull() ?: 0).coerceIn(0, 10000)
        return (0 until n).mapNotNull { i ->
            val code = map["cheat${i}_code"] ?: return@mapNotNull null
            Cheat(
                map["cheat${i}_desc"] ?: "#${i + 1}",
                code.split('+').joinToString("\n") { it.trim() },
                map["cheat${i}_enable"] == "true",
            )
        }
    }

    /** .cht の値の "…" を外し、\" と \\ のエスケープを戻す（引用符の無い値・途中の \ はそのまま） */
    private fun unquoteCht(v: String): String {
        if (v.length < 2 || !v.startsWith('"') || !v.endsWith('"')) return v
        val inner = v.substring(1, v.length - 1)
        val sb = StringBuilder(inner.length)
        var j = 0
        while (j < inner.length) {
            val ch = inner[j]
            if (ch == '\\' && j + 1 < inner.length && (inner[j + 1] == '"' || inner[j + 1] == '\\')) {
                sb.append(inner[j + 1])
                j += 2
            } else {
                sb.append(ch)
                j++
            }
        }
        return sb.toString()
    }

    /**
     * libretro 形式（.cht）にする。戻り値は（テキスト, 落ちた形式指定の数）。
     *   名前 → cheatN_desc（" と \ をエスケープして引用符で囲む）、コードの行は '+' でつなぐ、オン・オフ → cheatN_enable。
     *   コードの形式の指定（directive。GSAv1・PARv3 など）は、.cht に対応する項目が無いため落とし、数えて返す
     *   （libretro 側の cheatN_type は「値をどう変えるか」の種類で、コードの形式とは別物なので流用しない）。
     *   落とした数は呼び出し側が利用者へ知らせる（黙って落とさない）。
     *   グループも .cht には項目が無いため落ちる。そちらは groupedCount で別に数え、呼び出し側が同じく知らせる
     */
    fun toCht(list: List<Cheat>): Pair<String, Int> {
        var dropped = 0
        val sb = StringBuilder()
        sb.append("cheats = ").append(list.size).append('\n')
        list.forEachIndexed { i, c ->
            if (c.directive.isNotEmpty()) dropped++
            val desc = c.name.replace('\n', ' ').replace("\\", "\\\\").replace("\"", "\\\"")
            val code = c.codes.lines().map { it.trim() }.filter { it.isNotEmpty() }.joinToString("+")
            sb.append('\n')
            sb.append("cheat").append(i).append("_desc = \"").append(desc).append("\"\n")
            sb.append("cheat").append(i).append("_code = \"").append(code).append("\"\n")
            sb.append("cheat").append(i).append("_enable = ").append(if (c.enabled) "true" else "false").append('\n')
        }
        return sb.toString() to dropped
    }

    /**
     * 重複判定用の、コードの集合（行ごとに前後の空白を除いて大文字化し、空行を除いたもの。並び順は見ない）。
     * 名前と形式の指定（directive）は判定に入れない：同じコードが別の名前でも重複とする
     */
    fun codeKey(codes: String): Set<String> =
        codes.lines().map { it.trim().uppercase(java.util.Locale.ROOT) }.filter { it.isNotEmpty() }.toSet()

    /**
     * ピン留めの鍵：重複判定と同じ正規化したコードの集合（codeKey）を、決まった並びで 1 つの文字列にしたもの。
     * コードが同じ組は同じ鍵になる（＝ピン留めの状態も共有する）。名前は鍵に入れないので、名前だけの変更では外れない。
     * コードが空の組は ""（ピン留めできない）
     */
    fun pinKey(codes: String): String = codeKey(codes).sorted().joinToString("\n")

    /** そのコードの組がすでに一覧にあるか（コードが空の組は重複としない） */
    fun hasSameCodes(list: List<Cheat>, codes: String): Boolean {
        val key = codeKey(codes)
        return key.isNotEmpty() && list.any { codeKey(it.codes) == key }
    }

    /**
     * 取り込んだチートを既存の一覧へ、重複を除いて足す。
     *   既存の一覧の内容と並びは変えず、新しいものだけを後ろへ足す。
     *   取り込む側の中に重複がある場合も、足すたびに判定の集合が増えるので、後ろのものが落ちる。
     *   戻り値は（足した数, 重複で見送った数）
     */
    fun mergeNew(existing: MutableList<Cheat>, incoming: List<Cheat>): Pair<Int, Int> {
        val seen = HashSet<Set<String>>()
        for (c in existing) {
            val k = codeKey(c.codes)
            if (k.isNotEmpty()) seen += k
        }
        var added = 0
        var skipped = 0
        for (c in incoming) {
            val k = codeKey(c.codes)
            if (k.isNotEmpty() && !seen.add(k)) {
                skipped++
                continue
            }
            existing += c
            added++
        }
        return added to skipped
    }
}

/**
 * 検索の絞り込み：名前・コード・グループ名のどれかに（大文字小文字を区別せず）部分一致するチートの、モデル側の番号の一覧。
 * 表示専用で、モデル自体は並べ替えも書き換えもしない。画面側は必ずこの番号を介してモデルを触る
 */
internal fun cheatFilterIndices(cheats: List<Cheat>, query: String): List<Int> {
    val q = query.trim().lowercase()
    if (q.isEmpty()) return cheats.indices.toList()
    return cheats.indices.filter { i ->
        val c = cheats[i]
        c.name.lowercase().contains(q) || c.codes.lowercase().contains(q) || c.group.lowercase().contains(q)
    }
}

/**
 * 並べ替え：モデル側の番号 index のチートを delta（-1＝上・+1＝下）へ 1 つ動かす。
 * 隣と入れ替えるだけで、組の中身（名前・コード・オンオフ・形式）には触らない。
 * 端（先頭を上・末尾を下）や範囲外では何もせず false を返す
 */
internal fun cheatMove(list: MutableList<Cheat>, index: Int, delta: Int): Boolean {
    val target = index + delta
    if (index !in list.indices || target !in list.indices) return false
    val tmp = list[index]
    list[index] = list[target]
    list[target] = tmp
    return true
}

/**
 * 表示順：絞り込みで残ったもの（モデルの番号）を、ピン留めしたものを先に・残りを後に並べ替えたもの。
 * どちらの組の中でもファイルの並びのまま（安定）。表示専用で、ファイルの並び自体は変えない。
 * ピン留めが 1 つも無ければ、絞り込みの結果そのまま（従来どおり）
 */
internal fun cheatDisplayIndices(cheats: List<Cheat>, query: String, pins: Set<String>): List<Int> {
    val idx = cheatFilterIndices(cheats, query)
    if (pins.isEmpty()) return idx
    return idx.filter { CheatFile.pinKey(cheats[it].codes) in pins } +
        idx.filterNot { CheatFile.pinKey(cheats[it].codes) in pins }
}

/**
 * ピン留めの記録を、今の一覧に残っている組だけに絞る（消えた組・コードが変わった組のピンは落とす）。
 * 絞った結果が変わったら true
 */
internal fun cheatPrunePins(cheats: List<Cheat>, pins: MutableSet<String>): Boolean {
    val alive = cheats.mapTo(HashSet()) { CheatFile.pinKey(it.codes) }
    return pins.retainAll(alive)
}

/** 形式チェックで見つかった問題（line は入力された文章での 1 始まりの行番号、reason は下の定数） */
internal data class CheatCodeProblem(val line: Int, val reason: Int)

internal const val CHEAT_PROBLEM_CHAR = 1   // 16 進数でない文字がある
internal const val CHEAT_PROBLEM_LENGTH = 2 // 桁数が合わない
internal const val CHEAT_PROBLEM_FORMAT = 3 // 相手の機種（GB / GBA）の形式で書かれている

private fun cheatIsHex(c: Char) = c in '0'..'9' || c in 'a'..'f' || c in 'A'..'F'

/** from から連続する 16 進文字の数（ネイティブの hex32 / hex16 / hex8 は「先頭 N 文字が全て 16 進」が条件） */
private fun cheatHexRun(s: String, from: Int): Int {
    var n = 0
    while (from + n < s.length && cheatIsHex(s[from + n])) n++
    return n
}

/**
 * GBA の 1 行の形（GBACheatAddLine の自動判定と、各形式の読み取り関数の和集合を写したもの）。
 *   XXXXXXXX:XX…      生（VBA）。':' の後は 16 進 2 文字ひと組が 1・2・4 組だけ（3 組はだめ。組の後ろは見ない）
 *   XXXXXXXX XXXX     CodeBreaker（2 つ目の空白の後ろは見ない）
 *   XXXXXXXX XXXXXXXX GameShark / Action Replay（後ろは見ない）
 *   区切りの空白が無い 12 桁・16 桁も、自動判定は同じ読み方をするので通る。
 * 値そのものの正しさ（復号して命令として成り立つか、フックの重複など）は見ない。
 * そこは行ごとに変わる暗号化の状態に依存し、真似すると「本当は使えるコード」を弾く恐れがあるため広く受ける。
 * ゲーム中は従来どおりネイティブの detectCheatType が値まで見る
 */
private fun cheatGbaShapeOk(line: String): Boolean {
    if (cheatHexRun(line, 0) < 8) return false
    var i = 8
    if (i < line.length && line[i] == ':') {
        val run = cheatHexRun(line, i + 1)
        val width = if (run >= 8) 4 else run / 2
        return width == 1 || width == 2 || width == 4
    }
    while (i < line.length && (line[i] == ' ' || line[i] == '\t' || line[i] == '\r')) i++
    if (cheatHexRun(line, i) < 4) return false
    i += 4
    if (i >= line.length || line[i] == ' ' || line[i] == '\t' || line[i] == '\r') return true
    return cheatHexRun(line, i) >= 4
}

/** GB の Game Genie の形（XXX-XXX か XXX-XXX-XXX。ちょうどこの形だけが通る） */
private fun cheatGameGenieOk(line: String): Boolean {
    val parts = line.split('-')
    return (parts.size == 2 || parts.size == 3) && parts.all { it.length == 3 && it.all(::cheatIsHex) }
}

/**
 * GB の 1 行の形（GBCheatAddLine の自動判定と、各形式の読み取り関数の和集合を写したもの）。
 *   XXXX:…        生（VBA）。':' の後ろはネイティブ側の都合で実質見ないので、そのまま通る
 *   XXXXXX-XX     CodeBreaker（後ろは見ない）
 *   XXXXXXXX      GameShark（後ろは見ない）
 *   XXX-XXX(-XXX) Game Genie
 * GBA と同じく、値そのものの正しさは見ない（GB 側は値で落ちる経路自体が無い）
 */
private fun cheatGbShapeOk(line: String): Boolean {
    if (cheatHexRun(line, 0) >= 4) {
        var i = 4
        if (i < line.length && line[i] == ':') return true
        if (cheatHexRun(line, i) < 2) return false
        i += 2
        if (i < line.length && line[i] == '-') return cheatHexRun(line, i + 1) >= 2
        return cheatHexRun(line, i) >= 2
    }
    return cheatGameGenieOk(line)
}

/**
 * その組を「押している間だけ効く」にできるか。
 * コア（mCheatRefresh）は、組を無効にすると ROM へのパッチだけを元の値へ戻し、
 * RAM への書き込みは戻さない。離したときに効果が消えるのはパッチ型だけなので、
 * 全ての行がパッチ型になる組に限る
 *   GB ：全行が Game Genie（GBCheatAddGameGenieLine がパッチにする唯一の形。
 *        GameShark・CodeBreaker・生形式は全て RAM への書き込みになる）
 *   GBA：全行が生形式（XXXXXXXX:値）で、アドレスが ROM の範囲（0x08000000〜0x0DFFFFFF）。
 *        コアの生形式の読み取りは、ROM 範囲ならパッチ、RAM 範囲なら書き込みに振り分ける。
 *        GameShark・PAR は暗号化されていて、行だけではパッチか書き込みか分からず
 *        （復号はコア側の状態に依存する）、CodeBreaker は全て書き込みなので、常に不可
 */
internal fun cheatHeldCapable(codes: String, gba: Boolean): Boolean {
    val lines = codes.lines().map { it.trim() }.filter { it.isNotEmpty() }
    if (lines.isEmpty()) return false
    return if (gba) {
        lines.all { line ->
            cheatGbaShapeOk(line) && line.length > 8 && line[8] == ':' &&
                (line.substring(0, 8).toLongOrNull(16) ?: -1L) in 0x08000000L..0x0DFFFFFFL
        }
    } else {
        lines.all { cheatGameGenieOk(it) }
    }
}

/** 押し続けの組のコア側の状態はどうあるべきか（ファイルのオン・オフとボタンの状態だけから決まる） */
internal fun heldDesired(userEnabled: Boolean, heldBit: Int, keys: Int): Boolean =
    userEnabled && heldBit != 0 && (keys and heldBit) != 0

/** コードの形式の見分け結果（静的な判定。cheatDetectFormat が返す） */
internal enum class CheatFormat { AUTO, GB_GAMESHARK, GB_GAMEGENIE, GB_CODEBREAKER, GB_VBA, GBA_RAW, GBA_ENCRYPTED, MIXED }

/**
 * コードの形式を形から見分ける（ライブラリ側＝コアが無いときの検出）。
 * ゲーム中はネイティブの detectCheatType が全形式を実際に読み試して見分ける（暗号化形式と
 * マスターコードの判定まで含む）が、コアが無いライブラリの編集画面ではそれが使えないため、
 * 形だけで決まる範囲をここで見分ける
 *   GB ：Game Genie・CodeBreaker・GameShark・生（VBA）は形が互いに重ならないので決まる
 *   GBA：生形式（XXXXXXXX:値）は決まる。空白区切りの形は CodeBreaker と暗号化された
 *        GameShark・Action Replay が同じ形で、復号しないと区別できないので
 *        GBA_ENCRYPTED（候補）として返し、指定（GSAv1・PARv3）は利用者に選んでもらう
 * 全行が同じ形式のときだけその形式を返し、混ざっている・形が合わない場合は MIXED
 */
internal fun cheatDetectFormat(codes: String, gba: Boolean): CheatFormat {
    val lines = codes.lines().map { it.trim() }.filter { it.isNotEmpty() }
    if (lines.isEmpty()) return CheatFormat.AUTO
    if (!gba) {
        var kind: CheatFormat? = null
        for (line in lines) {
            val k = when {
                cheatGameGenieOk(line) -> CheatFormat.GB_GAMEGENIE
                line.length == 9 && line[6] == '-' && cheatHexRun(line, 0) == 6 && cheatHexRun(line, 7) == 2 -> CheatFormat.GB_CODEBREAKER
                line.length == 8 && line.all(::cheatIsHex) -> CheatFormat.GB_GAMESHARK
                cheatHexRun(line, 0) == 4 && line.length > 4 && line[4] == ':' -> CheatFormat.GB_VBA
                else -> return CheatFormat.MIXED
            }
            if (kind == null) kind = k else if (kind != k) return CheatFormat.MIXED
        }
        return kind ?: CheatFormat.AUTO
    }
    var raw = true
    var spaced = true
    for (line in lines) {
        if (!cheatGbaShapeOk(line)) return CheatFormat.MIXED
        if (line.length > 8 && line[8] == ':') spaced = false else raw = false
    }
    return when {
        raw -> CheatFormat.GBA_RAW
        spaced -> CheatFormat.GBA_ENCRYPTED
        else -> CheatFormat.MIXED
    }
}

/**
 * GB 専用の形（GBA では読めない形）かどうか。
 * GB の GameShark は後ろの余りを見ないため、「8 桁＋余り」の行まで GB の形としてしまうと、
 * GBA の桁不足と取り違える。ここでは GB の読み方で余りなく読める形だけを「GB の形式」とする
 *   XXXXXXXX      GameShark（ちょうど 8 桁）
 *   XXXXXX-XX     CodeBreaker（ちょうどこの形）
 *   XXX-XXX(-XXX) Game Genie
 *   XXXX:…        生（VBA。':' の後ろは GB 側の都合で見ない）
 */
private fun cheatGbDistinctShape(line: String): Boolean {
    if (cheatGameGenieOk(line)) return true
    if (line.length == 8 && line.all(::cheatIsHex)) return true
    if (line.length == 9 && line[6] == '-' && cheatHexRun(line, 0) == 6 && cheatHexRun(line, 7) == 2) return true
    return cheatHexRun(line, 0) == 4 && line.length > 4 && line[4] == ':'
}

private fun cheatGbaLineProblem(line: String): Int? {
    if (cheatGbaShapeOk(line)) return null
    // GB 専用の形で書かれているなら「このゲームでは使えない形式」
    if (cheatGbDistinctShape(line)) return CHEAT_PROBLEM_FORMAT
    return if (line.any { !cheatIsHex(it) && it != ' ' && it != '\t' && it != '\r' && it != ':' }) {
        CHEAT_PROBLEM_CHAR
    } else {
        CHEAT_PROBLEM_LENGTH
    }
}

private fun cheatGbLineProblem(line: String): Int? {
    if (cheatGbShapeOk(line)) return null
    return if (line.any { !cheatIsHex(it) && it != ' ' && it != '\t' && it != '\r' && it != ':' && it != '-' }) {
        CHEAT_PROBLEM_CHAR
    } else {
        CHEAT_PROBLEM_LENGTH
    }
}

/**
 * 手入力コードの形式チェック（編集ダイアログの保存時だけに使う。取り込みは従来どおり緩いまま）。
 * 通らない行があれば最初の 1 つを行番号つきで返す。空行はネイティブと同じく飛ばす。
 * 行の切り分けと前後の空白の扱いは、保存（CheatFile.save の行ごとの trim）と同じ物差しにする
 */
internal fun cheatValidateCodes(codes: String, gba: Boolean): CheatCodeProblem? {
    var any = false
    for ((idx, raw) in codes.split('\n').withIndex()) {
        val line = raw.trim()
        if (line.isEmpty()) continue
        any = true
        val reason = if (gba) cheatGbaLineProblem(line) else cheatGbLineProblem(line)
        if (reason != null) return CheatCodeProblem(idx + 1, reason)
    }
    return if (any) null else CheatCodeProblem(1, CHEAT_PROBLEM_LENGTH)
}

/** チートの一覧・追加・編集 */
class CheatsActivity : AppCompatActivity() {
    /** コントローラーの ◯・✕ を、設定に合わせて決定・キャンセルにする */
    override fun dispatchKeyEvent(event: KeyEvent): Boolean = super.dispatchKeyEvent(MenuKeys.translated(this, event))

    private lateinit var store: RomStore
    private lateinit var romName: String
    private lateinit var cheats: MutableList<Cheat>
    private lateinit var adapter: RecyclerView.Adapter<RecyclerView.ViewHolder>
    private val inGame get() = intent.getBooleanExtra(EXTRA_IN_GAME, false)

    /** この画面のゲームが GBA か（ゲーム中は動いているコア、それ以外は ROM の判定。Library.platformOf と同じ物差し） */
    private fun isGbaPlatform(): Boolean {
        if (inGame) return NativeLib.getPlatform() == 0
        val e = store.listRoms().firstOrNull { it.name == romName }
        if (e != null) return Library.platformOf(store, e) == 0
        return romName.substringAfterLast('.').lowercase() in setOf("gba", "agb", "mb")
    }
    private var query = ""
    private val filtered = ArrayList<Int>()
    private var emptyText: TextView? = null
    /** ピン留めした組の鍵の集合（CheatFile.pinKey）。チートファイルの外（RomStore）にだけ置く */
    private var pins: MutableSet<String> = mutableSetOf()

    /**
     * 画面を開いた時点のチートファイルの印（更新時刻：長さ）。保存のとき、
     * 裏で同期が新しい版を受けて印が変わっていたら、画面の内容で丸ごと
     * 上書きする前に、ディスク側の今の版をバックアップへ残す。
     */
    private var cheatFileStamp: String? = null

    private fun stampOf(f: java.io.File): String =
        if (f.isFile) "${f.lastModified()}:${f.length()}" else "none"

    /** 取り込みで受け付けるファイルの上限（チートのテキストとして十分すぎる大きさ） */
    private val maxImportBytes = 16 * 1024 * 1024

    /** 選ばれたファイルを上限つきで読む（* / * で選べるため、巨大なファイルや読めないファイルで落ちないように） */
    private fun readPickedCapped(uri: android.net.Uri, maxBytes: Int): ByteArray? = runCatching {
        contentResolver.openInputStream(uri)?.use { input ->
            val out = java.io.ByteArrayOutputStream()
            val buf = ByteArray(64 * 1024)
            var total = 0
            var bytes: ByteArray? = null
            while (true) {
                val n = input.read(buf)
                if (n < 0) { bytes = out.toByteArray(); break }
                total += n
                if (total > maxBytes) break
                out.write(buf, 0, n)
            }
            bytes
        }
    }.getOrNull()

    private val importFile = registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) {
            // 読みと解読・解析は裏のスレッド（コールバック＝メインスレッドで上限近いファイルを
            // 処理すると画面が固まるため。downloadCht と同じ流儀）。一覧への反映と保存・知らせは
            // UI スレッドで従来どおり
            Thread {
                val picked = readPickedCapped(uri, maxImportBytes) ?: return@Thread
                val text = CheatFile.decode(picked)
                val name = store.displayName(uri)?.lowercase() ?: ""
                val added = if (name.endsWith(".cht")) CheatFile.parseCht(text) else {
                    val tmp = File(cacheDir, "import.cheats").apply { writeText(text) }
                    CheatFile.load(tmp)
                }
                runOnUiThread {
                    if (isFinishing || isDestroyed) return@runOnUiThread
                    val (n, skipped) = CheatFile.mergeNew(cheats, added)
                    if (n > 0) saveAll()
                    toastImportResult(n, skipped)
                }
            }.apply { isDaemon = true }.start()
        }
    }

    /** 書き出しの形式（false = mGBA 形式＝従来どおり、true = libretro 形式）。exportCheatsFile が起動前に決める */
    private var exportLibretro = false

    /** 書き出し先（SAF）。選んだ形式のテキストで、そのまま取り込み直せる */
    private val exportCheats = registerForActivityResult(ActivityResultContracts.CreateDocument("text/plain")) { uri ->
        if (uri != null) {
            val libretro = exportLibretro
            // 一覧の写しを取ってから、組み立てと書き込みは裏のスレッド（コールバック＝メインスレッドで
            // 大きな一覧を組み立てて遅い書き出し先へ書くと画面が固まるため）。知らせは UI スレッドで
            // 従来どおりの順序で出す
            val snapshot = ArrayList(cheats)
            Thread {
                val (text, dropped) = if (libretro) CheatFile.toCht(snapshot) else cheatsText(snapshot) to 0
                val ok = runCatching {
                    contentResolver.openOutputStream(uri)?.use { it.write(text.toByteArray(Charsets.UTF_8)) }
                        ?: throw java.io.IOException("no stream")
                }.isSuccess
                runOnUiThread {
                    Toast.makeText(this, if (ok) R.string.cheat_exported else R.string.cheat_export_failed, Toast.LENGTH_SHORT).show()
                    if (ok && dropped > 0) toastDroppedDirectives(dropped)
                    if (ok) toastDroppedGroups(libretro)
                }
            }.apply { isDaemon = true }.start()
        }
    }

    /** 転送用の書き出し先（SAF）。中身は CheatFile.save の出力＋プリセット（形式は CheatFile の説明が仕様） */
    private val exportTransfer = registerForActivityResult(ActivityResultContracts.CreateDocument("text/plain")) { uri ->
        if (uri != null) {
            // 一覧の写しを取ってから、組み立てと書き込みは裏のスレッド（exportCheats と同じ流儀）
            val snapshot = ArrayList(cheats)
            Thread {
                val ok = runCatching {
                    contentResolver.openOutputStream(uri)?.use { it.write(transferText(snapshot).toByteArray(Charsets.UTF_8)) }
                        ?: throw java.io.IOException("no stream")
                }.isSuccess
                runOnUiThread { Toast.makeText(this, if (ok) R.string.cheat_exported else R.string.cheat_export_failed, Toast.LENGTH_SHORT).show() }
            }.apply { isDaemon = true }.start()
        }
    }

    /** 転送用のテキスト（組の一覧＋このゲームのプリセット。プリセットが無ければ組だけ＝従来どおり） */
    private fun transferText(list: List<Cheat> = cheats): String {
        val sb = StringBuilder(cheatsText(list))
        for ((presetName, states) in store.cheatPresets(romName)) {
            if (states.isEmpty()) continue
            sb.append("!preset:").append(CheatFile.transferEscape(presetName)).append('\n')
            for ((key, on) in states) sb.append("!state:").append(key).append('=').append(if (on) '1' else '0').append('\n')
        }
        return sb.toString()
    }

    /**
     * 転送用の読み込み（SAF）。厳密な読み取り（parseTransferData）で全体を確認してから、
     * 利用者の確認を取って、このゲームの一覧へそのまま足す。プリセットが入っていれば、
     * このゲームのプリセットとして保存する（鍵はコードの組から作るので、同じコードの組が
     * ある相手先でそのまま効く）。壊れたファイルは全体を断り、一覧には一切触らない。
     * 別のゲームのファイルを読むかどうかは、利用者がこの画面でファイルを選ぶかどうかで決まる
     * （自動のコピーはしない）
     */
    private val importTransfer = registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) {
            // 読みと解読・解析は裏のスレッド（importFile と同じ流儀）。知らせと確認ダイアログは
            // UI スレッドで従来どおりの順序で出す
            Thread {
                val picked = readPickedCapped(uri, maxImportBytes) ?: return@Thread
                val parsed = CheatFile.parseTransferData(CheatFile.decode(picked))
                runOnUiThread {
                    if (parsed == null) {
                        Toast.makeText(this, R.string.cheat_transfer_bad, Toast.LENGTH_LONG).show()
                        return@runOnUiThread
                    }
                    if (isFinishing || isDestroyed) return@runOnUiThread
                    var message = getString(R.string.cheat_transfer_confirm, parsed.cheats.size)
                    if (parsed.presets.isNotEmpty()) message += "\n" + getString(R.string.cheat_transfer_presets, parsed.presets.size)
                    PadDialog(this)
                        .setTitle(R.string.cheat_transfer_import)
                        .setMessage(message)
                        .setPositiveButton(R.string.cheat_transfer_add) { _, _ ->
                            cheats.addAll(parsed.cheats)
                            // プリセットは先に保存する（saveAll の prune が、今の一覧にある組の分だけを残すため）
                            for ((presetName, states) in parsed.presets) store.saveCheatPreset(romName, presetName, states)
                            saveAll()
                            Toast.makeText(this, getString(R.string.cheat_transfer_done, parsed.cheats.size), Toast.LENGTH_SHORT).show()
                        }
                        .setNegativeButton(android.R.string.cancel, null)
                        .show()
                }
            }.apply { isDaemon = true }.start()
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        OledBlack.apply(this) // 有機EL の本当の黒（夜の面だけ・setContentView より前）
        setContentView(R.layout.activity_settings)
        // 検索欄が先頭にあっても、画面を開いただけでキーボードを出さない（欄を押したときは通常どおり出る）
        window.setSoftInputMode(android.view.WindowManager.LayoutParams.SOFT_INPUT_STATE_ALWAYS_HIDDEN)
        val toolbar = findViewById<com.google.android.material.appbar.MaterialToolbar>(R.id.toolbar)
        setSupportActionBar(toolbar)
        supportActionBar?.setDisplayHomeAsUpEnabled(true)
        toolbar.setNavigationOnClickListener { finish() }
        BatteryIndicator.inToolbar(this, toolbar) // バッテリー残量（全てのメニューで共用）
        store = RomStore(this)
        romName = intent.getStringExtra(EXTRA_ROM) ?: run { finish(); return }
        title = getString(R.string.cheat_title)
        cheats = CheatFile.load(store.cheatFile(romName))
        cheatFileStamp = stampOf(store.cheatFile(romName))
        pins = store.cheatPins(romName).toMutableSet()
        // 前回の記録のうち、今の一覧に無い組のピン留めはここで落としておく
        if (cheatPrunePins(cheats, pins)) store.setCheatPins(romName, pins)

        val container = findViewById<ViewGroup>(R.id.container)
        val root = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        // ボタンは 2 つずつ 2 段（長い言語でも切れないように。幅は等分、文字は 2 行まで）
        val buttons = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        fun button(label: Int, onClick: () -> Unit) = com.google.android.material.button.MaterialButton(this).apply {
            setText(label)
            maxLines = 2
            setOnClickListener { onClick() }
        }
        val m = (4 * resources.displayMetrics.density).toInt()
        fun row(vararg b: android.view.View) = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            b.forEach { addView(it, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply { setMargins(m, 0, m, 0) }) }
        }
        buttons.addView(row(button(R.string.cheat_online) { searchOnline() }, button(R.string.cheat_db) { searchDatabase() }))
        buttons.addView(row(button(R.string.cheat_import) { importFile.launch(arrayOf("*/*")) }, button(R.string.cheat_add) { edit(null) }))
        buttons.addView(row(button(R.string.cheat_export) { exportCheatsFile() }, button(R.string.cheat_share) { shareCheats() }))
        buttons.addView(row(button(R.string.cheat_all_on) { setAllEnabled(true) }, button(R.string.cheat_all_off) { setAllEnabled(false) }))
        buttons.addView(row(button(R.string.cheat_qr_share) { shareByQr() }, button(R.string.cheat_qr_import) { importByQr() }))
        buttons.addView(row(button(R.string.cheat_preset) { showPresets() }))
        // 転送用（他の端末・他のゲームへ）。書き出しは mGBA 形式そのもの、読み込みは厳密版＋確認つき
        buttons.addView(row(
            button(R.string.cheat_transfer_export) {
                if (cheats.isEmpty()) {
                    Toast.makeText(this, R.string.cheat_export_empty, Toast.LENGTH_SHORT).show()
                } else {
                    exportTransfer.launch(romName.substringBeforeLast('.') + ".cheats")
                }
            },
            button(R.string.cheat_transfer_import) { importTransfer.launch(arrayOf("*/*")) },
        ))
        // 名前（とコード）で絞り込む検索欄。打つたびに表示だけを絞り、モデルは触らない
        val search = EditText(this).apply {
            setHint(R.string.cheat_search_hint)
            setSingleLine()
            inputType = InputType.TYPE_CLASS_TEXT
            val p = (12 * resources.displayMetrics.density).toInt()
            setPadding(p, p / 2, p, p / 2)
            addTextChangedListener(object : android.text.TextWatcher {
                override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) = Unit
                override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) = Unit
                override fun afterTextChanged(s: android.text.Editable?) {
                    query = s?.toString().orEmpty()
                    refilter()
                }
            })
        }
        root.addView(search)
        // チート全体のオン・オフ（マスター）。個別のチェックはそのまま残り、効かせるかどうかだけを切り替える
        val masterRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            val p = (12 * resources.displayMetrics.density).toInt()
            setPadding(p, p / 2, p, p / 2)
            addView(CheckBox(this@CheatsActivity).apply {
                isChecked = store.cheatsMaster(romName)
                setOnCheckedChangeListener { _, on ->
                    store.setCheatsMaster(romName, on)
                    // ゲーム中なら、その場で効かせる（オフ＝全部外す、オン＝ファイルから読み直す）。
                    // 個別の切り替えと同じく、画面を閉じたときの onResume でも同じ門番つきの読み直しが走る
                    if (inGame) NativeLib.loadCheats(store.cheatLoadPath(romName))
                }
            })
            addView(TextView(this@CheatsActivity).apply {
                setText(R.string.cheat_master)
                textSize = 16f
                layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
            })
        }
        root.addView(masterRow)
        root.addView(buttons)
        val list = RecyclerView(this)
        list.layoutManager = LinearLayoutManager(this)
        adapter = object : RecyclerView.Adapter<RecyclerView.ViewHolder>() {
            override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): RecyclerView.ViewHolder {
                val row = LinearLayout(parent.context).apply {
                    orientation = LinearLayout.HORIZONTAL
                    gravity = Gravity.CENTER_VERTICAL
                    val p = (12 * resources.displayMetrics.density).toInt()
                    setPadding(p, p / 2, p, p / 2)
                    layoutParams = RecyclerView.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
                    setBackgroundResource(android.R.drawable.list_selector_background)
                    addView(CheckBox(parent.context))
                    addView(LinearLayout(parent.context).apply {
                        orientation = LinearLayout.VERTICAL
                        layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
                        addView(TextView(parent.context).apply {
                            textSize = 16f
                            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
                        })
                        // グループ（あれば名前の下に小さく出す。無ければ出さない）
                        addView(TextView(parent.context).apply {
                            textSize = 12f
                            maxLines = 1
                            ellipsize = android.text.TextUtils.TruncateAt.END
                            visibility = android.view.View.GONE
                            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
                        })
                        // メモ（あれば名前の下に小さく出す。無ければ出さない）
                        addView(TextView(parent.context).apply {
                            textSize = 12f
                            maxLines = 2
                            ellipsize = android.text.TextUtils.TruncateAt.END
                            visibility = android.view.View.GONE
                            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
                        })
                    })
                }
                return object : RecyclerView.ViewHolder(row) {}
            }

            override fun getItemCount() = filtered.size

            override fun onBindViewHolder(holder: RecyclerView.ViewHolder, position: Int) {
                val row = holder.itemView as LinearLayout
                val check = row.getChildAt(0) as CheckBox
                val col = row.getChildAt(1) as LinearLayout
                val text = col.getChildAt(0) as TextView
                val groupText = col.getChildAt(1) as TextView
                val memoText = col.getChildAt(2) as TextView
                // 表示位置 → モデル側の番号（filtered 経由）。チェックはモデルの実体そのものを触る
                val modelIndex = filtered[position]
                val c = cheats[modelIndex]
                check.setOnCheckedChangeListener(null)
                check.isChecked = c.enabled
                check.setOnCheckedChangeListener { _, on -> c.enabled = on; saveAll(notify = false) }
                text.text = (if (isPinned(c)) "★ " else "") + c.name + "\n" + c.codes.lines().first() + if (c.codes.lines().size > 1) " …" else ""
                // グループは組そのものの属性（ファイルに保存される）なので、絞り込み・ピン留めの並びでもずれない
                groupText.text = c.group
                groupText.visibility = if (c.group.isEmpty()) android.view.View.GONE else android.view.View.VISIBLE
                // メモはコードの組を鍵に引く（表示位置ではなく組そのもので引くので、絞り込み・ピン留めの並び・並べ替えでもずれない）
                val memo = store.cheatMemo(romName, c.codes)
                memoText.text = memo.replace('\n', ' ')
                memoText.visibility = if (memo.isEmpty()) android.view.View.GONE else android.view.View.VISIBLE
                row.setOnClickListener { edit(modelIndex) }
            }
        }
        list.adapter = adapter
        root.addView(list, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))
        emptyText = TextView(this).apply {
            setText(R.string.cheat_search_none)
            val p = (12 * resources.displayMetrics.density).toInt()
            setPadding(p, p, p, p)
            textSize = 14f
            gravity = Gravity.CENTER
            visibility = android.view.View.GONE
        }
        root.addView(emptyText)
        refilter()
        root.addView(TextView(this).apply {
            setText(R.string.cheat_help)
            val p = (12 * resources.displayMetrics.density).toInt()
            setPadding(p, p, p, p)
            textSize = 12f
        })
        container.addView(root)
    }

    // ---------- チートのデータベース（libretro の .cht ファイルを集めたフォルダ） ----------
    private val pickDbFolder = registerForActivityResult(ActivityResultContracts.OpenDocumentTree()) { uri ->
        if (uri != null) {
            runCatching { contentResolver.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION) }
            getSharedPreferences("cheatdb", MODE_PRIVATE).edit().putString("folder", uri.toString()).apply()
            searchDatabase()
        }
    }

    /** ゲームの名前に近い .cht を探して選ばせる */
    private fun searchDatabase() {
        val folder = runCatching { getSharedPreferences("cheatdb", MODE_PRIVATE).getString("folder", null) }.getOrNull()?.let(android.net.Uri::parse)
        if (folder == null) {
            PadDialog(this)
                .setTitle(R.string.cheat_db)
                .setMessage(R.string.cheat_db_help)
                .setPositiveButton(R.string.cheat_db_pick) { _, _ -> pickDbFolder.launch(null) }
                .setNegativeButton(android.R.string.cancel, null)
                .show()
            return
        }
        // フォルダの中身の問い合わせは相手のアプリへの通信で、ファイルが多いと時間がかかる。画面のスレッドでは行わない
        Thread {
            val found = ArrayList<Pair<String, android.net.Uri>>()
            fun walk(docId: String, depth: Int) {
                val children = android.provider.DocumentsContract.buildChildDocumentsUriUsingTree(folder, docId)
                runCatching {
                    contentResolver.query(children, arrayOf(
                        android.provider.DocumentsContract.Document.COLUMN_DOCUMENT_ID,
                        android.provider.DocumentsContract.Document.COLUMN_DISPLAY_NAME,
                        android.provider.DocumentsContract.Document.COLUMN_MIME_TYPE,
                    ), null, null, null)?.use { c ->
                        while (c.moveToNext()) {
                            val id = c.getString(0)
                            val name = c.getString(1) ?: continue
                            if (c.getString(2) == android.provider.DocumentsContract.Document.MIME_TYPE_DIR) {
                                if (depth < 2) walk(id, depth + 1)
                            } else if (name.lowercase().endsWith(".cht") || name.lowercase().endsWith(".cheats")) {
                                found += name to android.provider.DocumentsContract.buildDocumentUriUsingTree(folder, id)
                            }
                        }
                    }
                }
            }
            walk(android.provider.DocumentsContract.getTreeDocumentId(folder), 0)
            // 名前の近い順（ゲームの名前の単語がいくつ入っているか）
            val words = romName.substringBeforeLast('.').lowercase().split(Regex("[^\\p{L}\\p{N}]+")).filter { it.length >= 2 }
            val ranked = found.map { (n, u) -> Triple(n, u, words.count { n.lowercase().contains(it) }) }
                .filter { it.third > 0 }
                .sortedByDescending { it.third }
                .take(30)
            runOnUiThread {
                if (isFinishing || isDestroyed) return@runOnUiThread
                if (ranked.isEmpty()) {
                    PadDialog(this)
                        .setMessage(getString(R.string.cheat_db_none, found.size))
                        .setPositiveButton(R.string.cheat_db_pick) { _, _ -> pickDbFolder.launch(null) }
                        .setNegativeButton(android.R.string.cancel, null)
                        .show()
                    return@runOnUiThread
                }
                PadDialog(this)
                    .setTitle(R.string.cheat_db)
                    .setItems(ranked.map { it.first.substringBeforeLast('.') }.toTypedArray()) { _, which ->
                        val uri = ranked[which].second
                        val picked = readPickedCapped(uri, maxImportBytes) ?: return@setItems
                        val text = CheatFile.decode(picked)
                        val added = if (ranked[which].first.lowercase().endsWith(".cht")) CheatFile.parseCht(text) else {
                            val tmp = File(cacheDir, "import.cheats").apply { writeText(text) }
                            CheatFile.load(tmp)
                        }
                        added.forEach { it.enabled = false }
                        val (n, skipped) = CheatFile.mergeNew(cheats, added)
                        if (n > 0) saveAll()
                        toastImportResult(n, skipped)
                    }
                    .setNeutralButton(R.string.cheat_db_pick) { _, _ -> pickDbFolder.launch(null) }
                    .setNegativeButton(android.R.string.cancel, null)
                    .show()
            }
        }.apply { isDaemon = true }.start()
    }

    /** 第29弾：チートの一覧（libretro-database の cht フォルダ）をネットから探して取り込む */
    /*
     * ネットからチートを探す（v1.16.2）：
     *   ・libretro-database の cht（GB・GBC は両方のフォルダを見る）
     *   ・OpenEmu のチート集（ROM の MD5 でぴったり合うものだけ）
     * 出すのはこのゲームのものだけ：ROM の中身から見分けた正しい名前（と、ほかの地域の名前）・ファイル名の題名と、
     * かっこ（地域・版）を除いた題名が同じものに限る（前は言葉が 1 つ合うだけで別のゲームも出ていた）
     */
    private fun searchOnline() {
        val ext = romName.substringAfterLast('.', "").lowercase()
        val systems = when (ext) {
            "gb", "dmg", "sgb", "gbc", "cgb" -> listOf("Nintendo - Game Boy", "Nintendo - Game Boy Color")
            else -> listOf("Nintendo - Game Boy Advance")
        }
        Toast.makeText(this, R.string.cheat_online_loading, Toast.LENGTH_SHORT).show()
        val app = applicationContext
        Thread {
            val list = systems.flatMap { sys -> runCatching { onlineList(app, sys) }.getOrDefault(emptyList()) }
            val entry = runCatching { RomStore(app).listRoms().firstOrNull { it.name == romName } }.getOrNull()
            val ident = entry?.let { runCatching { RomIdent.identify(app, it) }.getOrNull() }
            val exact = (ident?.let { runCatching { RomIdent.otherRegions(app, it) }.getOrDefault(emptyList()) + it } ?: emptyList()).map { it.lowercase() }.toSet()
            // GB・GBC：ヘッダーの英字の題名（ROM を改造して名前で見分けられないとき用。言葉 2 つ以上のときだけ）
            val headWords = entry?.let { runCatching { RomIdent.headerTitle(app, it) }.getOrNull() }
                ?.lowercase()?.split(Regex("[^a-z0-9]+"))?.filter { it.length >= 2 } ?: emptyList()
            /*
             * v1.16.9：地域を合わせる。チートのコードは地域で番地が違うので、日本のソフトに海外版のコードを入れても効かない（固まることもある）。
             *   前は「ほかの地域の名前」も同じゲームとして扱っていて、日本のソフトに海外版のチートが並び、日本版のチートが埋もれていた
             *   ただし、日本版のチート自体がチート集に無いゲームでは、地域で落とすと何も出なくなる。
             *   そのため日本のソフトでは落とさず、地域の合うものを先・合わないものを後に並べる（下の ranked・pool の組み立て）
             */
            val japan = entry?.let { runCatching { RomIdent.isJapan(app, it) }.getOrNull() } ?: ident?.contains("Japan")
            val regionOk = { n: String ->
                val r = Regex("\\(([^)]*)\\)").findAll(n).map { it.groupValues[1].lowercase() }.toList()
                val tagged = r.any { t -> listOf("japan", "usa", "europe", "world", "germany", "france", "spain", "italy", "korea", "china", "australia").any { it in t } } ||
                    Regex("\\((g|f|e|u|j|s|i)\\)", RegexOption.IGNORE_CASE).containsMatchIn(n)
                when (japan) {
                    true -> !tagged || r.any { "japan" in it || "world" in it } || Regex("\\(j\\)", RegexOption.IGNORE_CASE).containsMatchIn(n)
                    false -> !r.any { it == "japan" || it.startsWith("japan,") } && !Regex("\\(j\\)", RegexOption.IGNORE_CASE).containsMatchIn(n)
                    null -> true
                }
            }
            val titles = (exact + romName.substringBeforeLast('.').lowercase()).map { baseTitle(it) }.filter { it.length >= 2 }.toSet()
            val matched = list.mapNotNull { (n, u) ->
                val nn = n.substringBeforeLast('.').lowercase()
                when {
                    nn in exact -> Triple(n, u, 2)
                    baseTitle(nn) in titles -> Triple(n, u, 1)
                    headWords.size >= 2 && baseTitle(nn).let { b -> headWords.all { w -> b.contains(w) } } -> Triple(n, u, 0)
                    else -> null
                }
            }.distinctBy { it.first }.sortedByDescending { it.third }
            /*
             * 日本のソフトでは、地域の合うものを先に並べ、合わないものも後ろに続けて出す。
             *   チート集には日本版のファイル自体が無いゲームが多く（銀・GBA のポケモン等）、
             *   地域で全部落とすと「何も出ない」になっていた。順序で先後を付けるので、日本版が埋もれることもない
             */
            val ranked = (if (japan == true) matched.filter { regionOk(it.first) } + matched.filter { !regionOk(it.first) }
                else matched.filter { regionOk(it.first) }).take(40)
            // OpenEmu のチート集（MD5 でぴったり）
            val oe = entry?.let { e -> runCatching { openEmuCheats(app, e.file) }.getOrNull() } ?: emptyList()
            runOnUiThread {
                if (isFinishing || isDestroyed) return@runOnUiThread
                if (list.isEmpty() && oe.isEmpty()) {
                    Toast.makeText(this, R.string.cheat_online_failed, Toast.LENGTH_LONG).show()
                    return@runOnUiThread
                }
                val items = ArrayList<Pair<String, () -> Unit>>()
                if (oe.isNotEmpty()) items += "OpenEmu（${oe.size}）" to {
                    oe.forEach { it.enabled = false }
                    val (n, skipped) = CheatFile.mergeNew(cheats, oe)
                    if (n > 0) saveAll()
                    toastImportResult(n, skipped)
                }
                for ((n, u, _) in ranked) items += ("libretro：" + n.substringBeforeLast('.')) to { downloadCht(u) }
                // 見つからないとき・ほかを探したいとき：名前を入れて探す（地域の合うものを先に並べ、日本のソフトでは全部から探す）
                val pool = if (japan == true) list.filter { regionOk(it.first) } + list.filter { !regionOk(it.first) }
                    else list.filter { regionOk(it.first) }
                items += getString(R.string.cheat_online_by_name) to { searchByName(pool) }
                if (ranked.isEmpty() && oe.isEmpty()) Toast.makeText(this, R.string.cheat_online_none_for_game, Toast.LENGTH_LONG).show()
                PadDialog(this)
                    .setTitle(R.string.cheat_online)
                    .setItems(items.map { it.first }.toTypedArray()) { _, which -> items[which].second() }
                    .setNegativeButton(android.R.string.cancel, null)
                    .show()
            }
        }.apply { isDaemon = true }.start()
    }

    /** 名前の一部を入れて、チート集から探す（ローマ字・英語。例：pocket monsters） */
    private fun searchByName(pool: List<Pair<String, String>>) {
        val input = android.widget.EditText(this).apply {
            setSingleLine()
            hint = getString(R.string.cheat_online_by_name_hint)
            setText(romName.substringBeforeLast('.').replace(Regex("\\([^)]*\\)|\\[[^\\]]*\\]"), "").trim().takeIf { t -> t.all { it.code < 0x80 } } ?: "")
        }
        PadDialog(this)
            .setTitle(R.string.cheat_online_by_name)
            .setView(input)
            .setPositiveButton(android.R.string.ok) { _, _ ->
                val words = input.text.toString().lowercase().split(Regex("[^\\p{L}\\p{N}]+")).filter { it.isNotEmpty() }
                val hits = if (words.isEmpty()) emptyList() else pool.filter { (n, _) -> val b = baseTitle(n); words.all { b.contains(it) } }.take(60)
                if (hits.isEmpty()) {
                    Toast.makeText(this, R.string.cheat_online_none_for_game, Toast.LENGTH_LONG).show()
                    return@setPositiveButton
                }
                PadDialog(this)
                    .setTitle(R.string.cheat_online)
                    .setItems(hits.map { it.first.substringBeforeLast('.') }.toTypedArray()) { _, which -> downloadCht(hits[which].second) }
                    .setNegativeButton(android.R.string.cancel, null)
                    .show()
            }
            .setNegativeButton(android.R.string.cancel, null)
            .show()
    }

    /**
     * かっこ（地域・版・言語）と記号を除いた題名（「Pokemon - Crystal Version (USA, Europe) (Rev 1)」→「pokemoncrystal」）。
     * 表記の違いもそろえる：日本版の名前に多い「Pocket Monsters」は「Pokemon」に、「Version」は題名の一部として数えない
     * （そろえないと、日本版の名前で見分けた GBA のポケモン等が、海外版のチートと題名で一致しなかった）
     */
    private fun baseTitle(n: String): String =
        n.lowercase().replace(Regex("\\([^)]*\\)|\\[[^\\]]*\\]"), "").replace(Regex("\\band\\b"), "")
            .replace(Regex("[^\\p{L}\\p{N}]+"), "")
            .replace("pocketmonsters", "pokemon").replace("version", "")

    private fun downloadCht(url: String) {
        Thread {
            val text = runCatching { httpGet(url) }.getOrNull()
            runOnUiThread {
                if (isFinishing || isDestroyed) return@runOnUiThread
                if (text == null) {
                    Toast.makeText(this, R.string.cheat_online_failed, Toast.LENGTH_LONG).show()
                    return@runOnUiThread
                }
                val added = CheatFile.parseCht(text)
                added.forEach { it.enabled = false }
                val (n, skipped) = CheatFile.mergeNew(cheats, added)
                if (n > 0) saveAll()
                toastImportResult(n, skipped)
            }
        }.apply { isDaemon = true }.start()
    }

    private fun saveAll(notify: Boolean = true) {
        // 開いた後にディスク側が変わっていたら（裏の同期が新しい版を受けた等）、
        // 丸ごと上書きする前に今のディスク側をバックアップへ残す
        val file = store.cheatFile(romName)
        val stamp = cheatFileStamp
        if (stamp != null && stampOf(file) != stamp && file.isFile) {
            runCatching {
                val dir = java.io.File(UserData.dir(this, "backups"), store.saveKey(romName)).apply { mkdirs() }
                val ts = java.text.SimpleDateFormat("yyyyMMdd_HHmmss", java.util.Locale.JAPAN)
                    .format(java.util.Date())
                file.copyTo(java.io.File(dir, "${ts}_cheats.cheats"), overwrite = false)
            }
        }
        if (!CheatFile.save(file, cheats)) {
            // 保存できていないので、印の更新と付随記録の掃除は進めない（ファイル側の旧い一覧と食い違うため）
            Toast.makeText(this, R.string.state_failed, Toast.LENGTH_SHORT).show()
            if (notify) refilter()
            return
        }
        cheatFileStamp = stampOf(file)
        // 消えた組・コードが変わった組のピン留めは、ここで落とす（ピン留めの記録はファイルの外にある）
        if (cheatPrunePins(cheats, pins)) store.setCheatPins(romName, pins)
        // コードの編集・組の削除で孤児になったメモも同じく落とす（メモの記録もファイルの外にある）
        store.pruneCheatMemos(romName, cheats)
        // プリセットも同じく、今の一覧に無い組の分を落とす（組が残らないプリセット自体も落とす）
        store.pruneCheatPresets(romName, cheats)
        if (notify) refilter()
    }

    /** その組がピン留めされているか（コードが空の組はピン留めできない） */
    private fun isPinned(c: Cheat): Boolean {
        val k = CheatFile.pinKey(c.codes)
        return k.isNotEmpty() && k in pins
    }

    /**
     * ピン留めの付け外し。チートファイルには一切触らず、記録（RomStore）だけを書き換えて表示を並べ直す。
     * 編集ダイアログで付け外しした時点で効く（行のチェックや全体の切り替えと同じ即時反映）
     */
    private fun setPinned(c: Cheat, on: Boolean) {
        val k = CheatFile.pinKey(c.codes)
        if (k.isEmpty()) return
        val changed = if (on) pins.add(k) else pins.remove(k)
        if (changed) {
            store.setCheatPins(romName, pins)
            refilter()
        }
    }

    /** 検索の絞り込みとピン留めの並びを今のモデルから作り直し、一覧と「見つかりません」の表示を更新する。検索文字は保持される */
    private fun refilter() {
        filtered.clear()
        filtered.addAll(cheatDisplayIndices(cheats, query, pins))
        emptyText?.visibility = if (query.isNotBlank() && filtered.isEmpty()) android.view.View.VISIBLE else android.view.View.GONE
        if (::adapter.isInitialized) adapter.notifyDataSetChanged()
    }

    /** 取り込みの結果を知らせる（足した数と、重複で見送った数） */
    private fun toastImportResult(added: Int, skipped: Int) {
        if (skipped > 0) {
            Toast.makeText(this, getString(R.string.cheat_imported_skipped, added, skipped), Toast.LENGTH_LONG).show()
        } else {
            Toast.makeText(this, getString(R.string.cheat_imported, added), Toast.LENGTH_SHORT).show()
        }
    }

    /** 全てのチートをまとめてオン／オフにする（チェックを 1 つずつ切り替えるのと全く同じ保存経路） */
    private fun setAllEnabled(on: Boolean) {
        if (cheats.isEmpty()) {
            Toast.makeText(this, R.string.cheat_none, Toast.LENGTH_SHORT).show()
            return
        }
        cheats.forEach { it.enabled = on }
        saveAll()
    }

    /** 今のオン・オフの組み合わせ（組の鍵 → オン・オフ）。鍵はメモ・ピン留めと共通（コードの組から作る）。コードが空の組は鍵が無いので入れない */
    private fun currentCombination(): Map<String, Boolean> {
        val states = LinkedHashMap<String, Boolean>()
        for (c in cheats) {
            val k = store.cheatMemoKey(c.codes)
            if (k.isNotEmpty()) states[k] = c.enabled
        }
        return states
    }

    /**
     * プリセットの適用：プリセットに記録のある組だけ、記録されたオン・オフにする。
     * プリセットに無い組（保存した後に足した組）は今のままにする。個別のチェックを切り替えるのと同じく saveAll で保存する
     */
    private fun applyPreset(presetName: String) {
        val states = store.cheatPreset(romName, presetName) ?: return
        for (c in cheats) {
            val target = states[store.cheatMemoKey(c.codes)] ?: continue
            c.enabled = target
        }
        saveAll()
        Toast.makeText(this, R.string.cheat_preset_applied, Toast.LENGTH_SHORT).show()
    }

    /** プリセットの一覧（選ぶと操作が出る）と、今の組み合わせを保存する入口 */
    private fun showPresets() {
        val names = store.cheatPresetNames(romName)
        val b = PadDialog(this).setTitle(R.string.cheat_preset)
        if (names.isEmpty()) b.setMessage(R.string.cheat_preset_none)
        else b.setItems(names.toTypedArray()) { _, which -> presetActions(names[which]) }
        b.setNeutralButton(R.string.cheat_preset_save_current) { _, _ -> saveCurrentPreset() }
            .setNegativeButton(android.R.string.cancel, null)
            .show()
    }

    /** プリセット1件の操作（適用・名前を変える・削除） */
    private fun presetActions(presetName: String) {
        PadDialog(this)
            .setTitle(presetName)
            .setItems(arrayOf(getString(R.string.cheat_preset_apply), getString(R.string.cheat_preset_rename), getString(R.string.rom_delete))) { _, which ->
                when (which) {
                    0 -> applyPreset(presetName)
                    1 -> renamePreset(presetName)
                    2 -> PadDialog(this)
                        .setMessage(getString(R.string.cheat_preset_delete_confirm, presetName))
                        .setPositiveButton(R.string.rom_delete) { _, _ -> store.deleteCheatPreset(romName, presetName) }
                        .setNegativeButton(android.R.string.cancel, null)
                        .show()
                }
            }
            .setNegativeButton(android.R.string.cancel, null)
            .show()
    }

    /** 今の組み合わせに名前を付けて保存する。同名があれば上書きを確認する */
    private fun saveCurrentPreset() {
        val input = EditText(this).apply {
            setSingleLine()
            setHint(R.string.cheat_preset_name_hint)
        }
        PadDialog(this)
            .setTitle(R.string.cheat_preset_save_current)
            .setView(input)
            .setPositiveButton(android.R.string.ok) { _, _ ->
                val presetName = input.text.toString().trim()
                if (presetName.isEmpty()) {
                    Toast.makeText(this, R.string.cheat_preset_name_empty, Toast.LENGTH_SHORT).show()
                    return@setPositiveButton
                }
                val states = currentCombination()
                if (states.isEmpty()) {
                    Toast.makeText(this, R.string.cheat_none, Toast.LENGTH_SHORT).show()
                    return@setPositiveButton
                }
                if (store.cheatPreset(romName, presetName) != null) {
                    PadDialog(this)
                        .setMessage(getString(R.string.cheat_preset_overwrite, presetName))
                        .setPositiveButton(android.R.string.ok) { _, _ ->
                            store.saveCheatPreset(romName, presetName, states)
                            Toast.makeText(this, R.string.cheat_preset_saved, Toast.LENGTH_SHORT).show()
                        }
                        .setNegativeButton(android.R.string.cancel, null)
                        .show()
                } else {
                    store.saveCheatPreset(romName, presetName, states)
                    Toast.makeText(this, R.string.cheat_preset_saved, Toast.LENGTH_SHORT).show()
                }
            }
            .setNegativeButton(android.R.string.cancel, null)
            .show()
    }

    /** プリセットの名前を変える。空なら何もしない、同名が既にある場合は知らせて変えない */
    private fun renamePreset(presetName: String) {
        val input = EditText(this).apply {
            setSingleLine()
            setText(presetName)
            setHint(R.string.cheat_preset_name_hint)
        }
        PadDialog(this)
            .setTitle(R.string.cheat_preset_rename)
            .setView(input)
            .setPositiveButton(android.R.string.ok) { _, _ ->
                val newName = input.text.toString().trim()
                when {
                    newName.isEmpty() -> Toast.makeText(this, R.string.cheat_preset_name_empty, Toast.LENGTH_SHORT).show()
                    newName == presetName -> Unit
                    !store.renameCheatPreset(romName, presetName, newName) ->
                        Toast.makeText(this, R.string.cheat_preset_name_taken, Toast.LENGTH_SHORT).show()
                }
            }
            .setNegativeButton(android.R.string.cancel, null)
            .show()
    }

    /** 一覧全体を mGBA 形式のテキストにする（書き出し・共有用。そのまま取り込み直せる形） */
    private fun cheatsText(list: List<Cheat> = cheats): String {
        val tmp = File(cacheDir, "export.cheats")
        CheatFile.save(tmp, list)
        return tmp.readText()
    }

    /** 書き出し・共有の形式を選ばせる（mGBA 形式を先に並べる＝従来どおりが既定の位置） */
    private fun chooseCheatFormat(onPick: (libretro: Boolean) -> Unit) {
        PadDialog(this)
            .setTitle(R.string.cheat_export_format)
            .setItems(arrayOf(getString(R.string.cheat_format_mgba), getString(R.string.cheat_format_libretro))) { _, which -> onPick(which == 1) }
            .setNegativeButton(android.R.string.cancel, null)
            .show()
    }

    /** libretro 形式に落とした形式指定の数を知らせる（黙って落とさない） */
    private fun toastDroppedDirectives(dropped: Int) {
        Toast.makeText(this, getString(R.string.cheat_export_dropped, dropped), Toast.LENGTH_LONG).show()
    }

    /** libretro 形式に落としたグループの数を知らせる（形式指定と同じく、黙って落とさない） */
    private fun toastDroppedGroups(libretro: Boolean) {
        if (!libretro) return
        val n = CheatFile.groupedCount(cheats)
        if (n > 0) Toast.makeText(this, getString(R.string.cheat_export_dropped_group, n), Toast.LENGTH_LONG).show()
    }

    private fun exportCheatsFile() {
        if (cheats.isEmpty()) {
            Toast.makeText(this, R.string.cheat_export_empty, Toast.LENGTH_SHORT).show()
            return
        }
        chooseCheatFormat { libretro ->
            exportLibretro = libretro
            exportCheats.launch(romName.substringBeforeLast('.') + if (libretro) ".cht" else ".cheats")
        }
    }

    /** テキストとして他のアプリへ送る（ログの共有と同じ流儀） */
    private fun shareCheats() {
        if (cheats.isEmpty()) {
            Toast.makeText(this, R.string.cheat_export_empty, Toast.LENGTH_SHORT).show()
            return
        }
        chooseCheatFormat { libretro ->
            val (text, dropped) = if (libretro) CheatFile.toCht(cheats) else cheatsText() to 0
            // 取り込み上限（16MB）まで育った一覧をそのまま Intent に載せると、受け渡しの
            // 上限（約 1MB）を超えて startActivity が落ちる。大きいときはファイル書き出しへ誘導する
            if (text.toByteArray(Charsets.UTF_8).size > 900_000) {
                Toast.makeText(this, R.string.cheat_export_failed, Toast.LENGTH_LONG).show()
                return@chooseCheatFormat
            }
            startActivity(Intent.createChooser(Intent(Intent.ACTION_SEND).apply {
                type = "text/plain"
                putExtra(Intent.EXTRA_SUBJECT, romName.substringBeforeLast('.') + if (libretro) ".cht" else ".cheats")
                putExtra(Intent.EXTRA_TEXT, text)
            }, null))
            if (dropped > 0) toastDroppedDirectives(dropped)
            toastDroppedGroups(libretro)
        }
    }

    /** 送るチートを選ばせて、QR コードで出す。1 つの QR に入らないときは、一部だけ送らずに断る */
    private fun shareByQr() {
        if (cheats.isEmpty()) {
            Toast.makeText(this, R.string.cheat_export_empty, Toast.LENGTH_SHORT).show()
            return
        }
        val checked = BooleanArray(cheats.size)
        PadDialog(this)
            .setTitle(R.string.cheat_qr_pick)
            .setMultiChoiceItems(cheats.map { it.name }.toTypedArray(), checked) { _, which, on -> checked[which] = on }
            .setPositiveButton(R.string.cheat_qr_show) { _, _ ->
                val picked = cheats.filterIndexed { i, _ -> checked[i] }
                if (picked.isEmpty()) {
                    Toast.makeText(this, R.string.cheat_qr_none_selected, Toast.LENGTH_SHORT).show()
                    return@setPositiveButton
                }
                val payload = CheatQr.payload(CheatQr.textOf(picked, File(cacheDir, "qrshare.cheats")))
                if (!CheatQr.fits(payload)) {
                    Toast.makeText(this, R.string.cheat_qr_too_big, Toast.LENGTH_LONG).show()
                    return@setPositiveButton
                }
                QrCode.show(this, payload)
            }
            .setNegativeButton(android.R.string.cancel, null)
            .show()
    }

    /** カメラで読み取って取り込む（読み取り自体は通信プレイと同じ QrCode.scan を使う） */
    private fun importByQr() {
        QrCode.scan(this) { text -> onCheatQrScanned(text) }
    }

    /**
     * 読み取った中身の振り分け：チートの QR（mgbacheat:）だけを取り込む。
     * 通信プレイの QR（mgbanet://）は種類違いとして断り、それ以外もチートの QR ではないと知らせる
     */
    private fun onCheatQrScanned(text: String) {
        if (isFinishing || isDestroyed) return
        when {
            text.startsWith(CheatQr.PREFIX) -> {
                val decoded = CheatQr.decode(text)
                val parsed = decoded?.let { d ->
                    val tmp = File(cacheDir, "qrimport.cheats").apply { writeText(d) }
                    CheatFile.load(tmp)
                }
                if (parsed == null || parsed.none { it.codes.isNotBlank() }) {
                    Toast.makeText(this, R.string.cheat_qr_invalid, Toast.LENGTH_LONG).show()
                    return
                }
                val (n, skipped) = CheatFile.mergeNew(cheats, parsed)
                if (n > 0) saveAll()
                toastImportResult(n, skipped)
            }
            text.startsWith("mgbanet://") ->
                Toast.makeText(this, R.string.cheat_qr_wrong_kind, Toast.LENGTH_LONG).show()
            else ->
                Toast.makeText(this, R.string.cheat_qr_invalid, Toast.LENGTH_LONG).show()
        }
    }

    /**
     * コード入力用のボタン式キーパッド（チート編集のコード欄専用）。
     *   作業用の写しを編集し、「閉じる」を押したときだけフィールドへ戻す。キャンセル・戻る・外側タップでは写しを捨てる。
     *   キーは 16 進の文字（0〜9・A〜F）と区切り（空白・改行）だけなので、使える形式に無い文字はこの画面からは打てない。
     *   並びは 4 列でそろえ（1 2 3 A / 4 5 6 B / 7 8 9 C / D E F 0 / 空白 改行 1字消す 全て消す）、
     *   その下に幅いっぱいの「閉じる」。十字キーのフォーカス移動で全てのキーへ届く。最初のフォーカスは「1」。
     */
    private fun showCheatPad(field: EditText) {
        val work = StringBuilder(field.text.toString())
        val d = resources.displayMetrics.density
        val pad = (16 * d).toInt()
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(pad, pad / 2, pad, 0)
        }
        // 今の内容（キーを押すたびに更新する。フォーカスは当てない＝十字キーの移動先にならない）
        val preview = TextView(this).apply {
            typeface = android.graphics.Typeface.MONOSPACE
            textSize = 15f
            minLines = 3
            gravity = Gravity.TOP or Gravity.START
            isFocusable = false
            isFocusableInTouchMode = false
            val p = (8 * d).toInt()
            setPadding(p, p, p, p)
        }
        fun sync() { preview.text = work.toString() }
        sync()
        root.addView(preview)
        val grid = android.widget.GridLayout(this).apply { columnCount = 4 }
        fun key(label: String, act: () -> Unit) = com.google.android.material.button.MaterialButton(this).apply {
            text = label
            textSize = 13f
            maxLines = 2
            minWidth = 0
            setPadding(0, 0, 0, 0)
            setOnClickListener { act(); sync() }
        }
        fun cell(v: android.view.View) {
            grid.addView(v, android.widget.GridLayout.LayoutParams(
                android.widget.GridLayout.spec(android.widget.GridLayout.UNDEFINED),
                android.widget.GridLayout.spec(android.widget.GridLayout.UNDEFINED, 1f)).apply {
                width = 0
                val m = (2 * d).toInt()
                setMargins(m, m, m, m)
            })
        }
        var firstKey: android.view.View? = null
        for (ch in listOf('1', '2', '3', 'A', '4', '5', '6', 'B', '7', '8', '9', 'C', 'D', 'E', 'F', '0')) {
            val b = key(ch.toString()) { work.append(ch) }
            if (firstKey == null) firstKey = b
            cell(b)
        }
        cell(key(getString(R.string.cheat_pad_space)) { work.append(' ') })
        cell(key(getString(R.string.cheat_pad_enter)) { work.append('\n') })
        cell(key(getString(R.string.cheat_pad_del)) { if (work.isNotEmpty()) work.deleteCharAt(work.length - 1) })
        cell(key(getString(R.string.cheat_pad_clear)) { work.setLength(0) })
        root.addView(grid)
        val dialog = PadDialog(this)
            .setTitle(R.string.cheat_pad_title)
            .setView(root)
            .setNegativeButton(android.R.string.cancel, null)
            .create()
        // 「閉じる」だけが確定：写しをフィールドへ戻し、カーソルを末尾へ置く。保存は編集ダイアログの OK がそのまま行う
        root.addView(com.google.android.material.button.MaterialButton(this).apply {
            setText(R.string.cheat_pad_close)
            setOnClickListener {
                field.setText(work.toString())
                field.setSelection(field.text.length)
                dialog.dismiss()
            }
        })
        dialog.show()
        firstKey?.post { firstKey?.requestFocus() }
    }

    private fun edit(index: Int?) {
        val c = index?.let { cheats[it] }
        // 並べ替えで動いた後の今の位置（削除もこの番号で指す。開いた時点の index のままでは、動かした後に別の組を消してしまう）
        var curIndex = index
        val pad = (16 * resources.displayMetrics.density).toInt()
        val form = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(pad, pad / 2, pad, 0)
        }
        val name = EditText(this).apply {
            setHint(R.string.cheat_name)
            setText(c?.name ?: "")
            inputType = InputType.TYPE_CLASS_TEXT
        }
        val codes = EditText(this).apply {
            setHint(R.string.cheat_codes)
            setText(c?.codes ?: "")
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_MULTI_LINE or InputType.TYPE_TEXT_FLAG_CAP_CHARACTERS or InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS
            minLines = 3
            typeface = android.graphics.Typeface.MONOSPACE
        }
        form.addView(name)
        form.addView(codes)
        // メモ（何をするコードか等。チートファイルには書かず、コードの組を鍵にして別に保存する）
        val memo = EditText(this).apply {
            setHint(R.string.cheat_memo)
            setText(if (c != null) store.cheatMemo(romName, c.codes) else "")
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_MULTI_LINE
            minLines = 1
            maxLines = 3
        }
        form.addView(memo)
        // グループ（フォルダ分け。メモと違い、チートファイルに「!group:」として組と一緒に保存される。
        // 空にすればグループ無しに戻る）
        val group = EditText(this).apply {
            setHint(R.string.cheat_group_hint)
            setText(c?.group ?: "")
            inputType = InputType.TYPE_CLASS_TEXT
            setSingleLine()
        }
        form.addView(group)
        // すでにあるグループから選ぶ（手入力でも新しいグループを作れる。選ぶのは入力の補助だけ）
        val existingGroups = CheatFile.groupNames(cheats)
        if (existingGroups.isNotEmpty()) {
            form.addView(com.google.android.material.button.MaterialButton(this).apply {
                setText(R.string.cheat_group_pick)
                setOnClickListener {
                    val items = listOf(getString(R.string.cheat_group_none)) + existingGroups
                    PadDialog(this@CheatsActivity)
                        .setTitle(R.string.cheat_group)
                        .setItems(items.toTypedArray()) { _, which ->
                            group.setText(if (which == 0) "" else items[which])
                            group.setSelection(group.text.length)
                        }
                        .setNegativeButton(android.R.string.cancel, null)
                        .show()
                }
            })
        }
        // 押している間だけ効く（ボタン）。離したときに効果が元に戻るのは ROM へのパッチ型だけなので、
        // 対象にできる組のときだけ選べる（判定は cheatHeldCapable。コードを直した場合は OK のときに再判定する）
        var heldSel = c?.held ?: 0
        fun heldName(bit: Int): String = when (bit) {
            1 -> "A"
            2 -> "B"
            4 -> "SELECT"
            8 -> "START"
            16 -> getString(R.string.cheat_btn_right)
            32 -> getString(R.string.cheat_btn_left)
            64 -> getString(R.string.cheat_btn_up)
            128 -> getString(R.string.cheat_btn_down)
            256 -> "R"
            512 -> "L"
            else -> getString(R.string.key_none)
        }
        val heldBtn = com.google.android.material.button.MaterialButton(this).apply {
            text = getString(R.string.cheat_held) + ": " + heldName(heldSel)
        }
        heldBtn.setOnClickListener {
            if (!cheatHeldCapable(codes.text.toString(), isGbaPlatform())) {
                PadDialog(this@CheatsActivity)
                    .setTitle(R.string.cheat_held)
                    .setMessage(R.string.cheat_held_note)
                    .setPositiveButton(android.R.string.ok, null)
                    .show()
                return@setOnClickListener
            }
            val bits = intArrayOf(0) + CHEAT_HELD_BUTTONS
            PadDialog(this@CheatsActivity)
                .setTitle(R.string.cheat_held)
                .setItems(bits.map { heldName(it) }.toTypedArray()) { _, which ->
                    heldSel = bits[which]
                    heldBtn.text = getString(R.string.cheat_held) + ": " + heldName(heldSel)
                }
                .setNegativeButton(android.R.string.cancel, null)
                .show()
        }
        form.addView(heldBtn)
        // コードの形式（自動で見分ける）。ゲーム中は OK のときにネイティブが読み試して見分けるので、
        // ここはライブラリ側（コアが無いとき）の入口：形から決まる形式は自動で示し、
        // 暗号化形式（GameShark・Action Replay）だけは形では区別できないので利用者に選んでもらう。
        // 選んだ指定は directive としてファイルに残る（ゲーム中の自動判定と同じ置き場）
        var directiveSel = c?.directive ?: ""
        fun detectedName(f: CheatFormat): String = when (f) {
            CheatFormat.GB_GAMESHARK -> getString(R.string.cheat_format_gameshark)
            CheatFormat.GB_GAMEGENIE -> getString(R.string.cheat_format_gamegenie)
            CheatFormat.GB_CODEBREAKER -> getString(R.string.cheat_format_codebreaker)
            CheatFormat.GB_VBA, CheatFormat.GBA_RAW -> getString(R.string.cheat_format_vba)
            else -> getString(R.string.cheat_format_auto)
        }
        fun formatLabel(): String {
            val name = when (directiveSel) {
                "GSAv1" -> getString(R.string.cheat_format_gameshark)
                "PARv3" -> getString(R.string.cheat_format_par)
                else -> detectedName(cheatDetectFormat(codes.text.toString(), isGbaPlatform()))
            }
            return getString(R.string.cheat_format) + ": " + name
        }
        val formatBtn = com.google.android.material.button.MaterialButton(this).apply { text = formatLabel() }
        formatBtn.setOnClickListener {
            when (val f = cheatDetectFormat(codes.text.toString(), isGbaPlatform())) {
                CheatFormat.GBA_ENCRYPTED -> {
                    val items = arrayOf(getString(R.string.cheat_format_auto), getString(R.string.cheat_format_gameshark), getString(R.string.cheat_format_par))
                    PadDialog(this@CheatsActivity)
                        .setTitle(R.string.cheat_format)
                        .setItems(items) { _, which ->
                            directiveSel = when (which) { 1 -> "GSAv1"; 2 -> "PARv3"; else -> "" }
                            formatBtn.text = formatLabel()
                        }
                        .setNegativeButton(android.R.string.cancel, null)
                        .show()
                }
                CheatFormat.MIXED -> Toast.makeText(this@CheatsActivity, R.string.cheat_format_unknown, Toast.LENGTH_SHORT).show()
                else -> {
                    Toast.makeText(this@CheatsActivity, getString(R.string.cheat_format_detected, detectedName(f)), Toast.LENGTH_SHORT).show()
                    formatBtn.text = formatLabel()
                }
            }
        }
        form.addView(formatBtn)
        // コントローラーだけでもコードを打てるボタン式キーパッド（編集するのはこのフィールドの文字列そのもの）
        form.addView(com.google.android.material.button.MaterialButton(this).apply {
            setText(R.string.cheat_pad_open)
            setOnClickListener { showCheatPad(codes) }
        })
        // ピン留めの付け外し（既存の組だけ。押した時点で記録され、一覧の並びに反映される。
        // コードを書き換えて保存すると、鍵が変わるのでピンは外れる）
        if (c != null) {
            form.addView(CheckBox(this).apply {
                setText(R.string.cheat_pin)
                isChecked = isPinned(c)
                isEnabled = CheatFile.pinKey(c.codes).isNotEmpty()
                setOnCheckedChangeListener { _, on -> setPinned(c, on) }
            })
        }
        // 並べ替え（既存の組だけ・検索の絞り込み中は出さない：隠れた隣が見えない状態での移動は危ないため）。
        // 動かすのはファイルの並び（モデル順）で、押した時点で保存される。名前・コードの編集中の内容は、
        // 対象の組そのもの（c）を触るので、移動しても OK でそのまま保存できる
        if (index != null && query.isBlank()) {
            val up = com.google.android.material.button.MaterialButton(this).apply { setText(R.string.cheat_move_up) }
            val down = com.google.android.material.button.MaterialButton(this).apply { setText(R.string.cheat_move_down) }
            fun refreshMove() {
                up.isEnabled = curIndex != null && curIndex!! > 0
                down.isEnabled = curIndex != null && curIndex!! < cheats.lastIndex
            }
            up.setOnClickListener {
                val i = curIndex ?: return@setOnClickListener
                if (cheatMove(cheats, i, -1)) { curIndex = i - 1; saveAll(); refreshMove() }
            }
            down.setOnClickListener {
                val i = curIndex ?: return@setOnClickListener
                if (cheatMove(cheats, i, +1)) { curIndex = i + 1; saveAll(); refreshMove() }
            }
            val mm = (4 * resources.displayMetrics.density).toInt()
            val moveRow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
            moveRow.addView(up, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply { setMargins(mm, 0, mm, 0) })
            moveRow.addView(down, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply { setMargins(mm, 0, mm, 0) })
            refreshMove()
            form.addView(moveRow)
        }
        val b = PadDialog(this)
            .setTitle(if (c == null) R.string.cheat_add else R.string.cheat_edit)
            .setView(form)
            .setPositiveButton(android.R.string.ok, null)
            .setNegativeButton(android.R.string.cancel, null)
        if (index != null) b.setNeutralButton(R.string.rom_delete) { _, _ ->
            curIndex?.let { cheats.removeAt(it) }
            saveAll()
        }
        val dialog = b.create()
        dialog.setOnShowListener {
            dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
                val code = codes.text.toString().trim()
                if (code.isEmpty()) {
                    codes.error = getString(R.string.cheat_empty)
                    return@setOnClickListener
                }
                // 形式チェック（ネイティブの受け入れ規則を写したもの）。通らない行は保存せず、
                // 行番号と理由をコード欄のエラーに出して、文章はそのまま残す
                val problem = cheatValidateCodes(codes.text.toString(), isGbaPlatform())
                if (problem != null) {
                    codes.error = getString(
                        R.string.cheat_invalid_line, problem.line, getString(
                            when (problem.reason) {
                                CHEAT_PROBLEM_CHAR -> R.string.cheat_valid_reason_char
                                CHEAT_PROBLEM_FORMAT -> R.string.cheat_valid_reason_format
                                else -> R.string.cheat_valid_reason_length
                            }
                        )
                    )
                    return@setOnClickListener
                }
                // ゲーム中ならコードの形式を見分ける（GameShark・Action Replay を自動で。マスターコードは外す）
                var finalCode = code
                var directive = c?.directive ?: ""
                if (!inGame) {
                    // ライブラリ側では、形式の行で決めた指定（自動見分け＋暗号化形式の選択）を使う
                    directive = directiveSel
                }
                if (inGame) {
                    val t = runCatching { NativeLib.detectCheatType(code) }.getOrDefault(0)
                    if (t < 0) {
                        codes.error = getString(R.string.cheat_invalid)
                        return@setOnClickListener
                    }
                    if (t and 0x100 != 0) {
                        finalCode = code.lines().filter { it.isNotBlank() }.drop(1).joinToString("\n")
                        Toast.makeText(this, R.string.cheat_master_removed, Toast.LENGTH_LONG).show()
                    }
                    directive = if (NativeLib.getPlatform() == 0) when (t and 0xFF) { 2 -> "GSAv1"; 3 -> "PARv3"; else -> "" } else ""
                }
                // 同じコードの組がほかにもうある場合は、重複になるので足さない（編集中の自分自身は除く）
                if (CheatFile.hasSameCodes(cheats.filter { it !== c }, finalCode)) {
                    Toast.makeText(this, R.string.cheat_dupe_exists, Toast.LENGTH_LONG).show()
                    return@setOnClickListener
                }
                val n = name.text.toString().trim().ifEmpty { getString(R.string.cheat_default_name, cheats.size + 1) }
                val g = group.text.toString().trim()
                // 押し続けは、最終的なコードで対象にできる場合だけ残す（コードを直して対象外になったら外れる）
                val heldFinal = if (cheatHeldCapable(finalCode, isGbaPlatform())) heldSel else 0
                // メモだけの変更ではチートファイルを書き直さない（メモはファイルの外にだけあるため）
                val entryChanged = c == null || c.name != n || c.codes != finalCode || c.directive != directive || c.group != g || c.held != heldFinal
                if (c == null) cheats += Cheat(n, finalCode, true, directive, g, heldFinal) else { c.name = n; c.codes = finalCode; c.directive = directive; c.group = g; c.held = heldFinal }
                // メモは新しいコードの組を鍵にして保存する（空なら消える。古い鍵の分は saveAll の prune で落ちる）
                store.setCheatMemo(romName, finalCode, memo.text.toString())
                if (entryChanged) saveAll() else refilter()
                dialog.dismiss()
            }
        }
        dialog.show()
    }

    companion object {
        /** 一覧（名前 → ダウンロード先）。1 日のあいだは覚えておいたものを使う */
        fun onlineList(context: Context, system: String): List<Pair<String, String>> {
            val cache = File(context.cacheDir, "cht_" + system.replace(Regex("[^A-Za-z0-9]"), "_") + ".json")
            // フォルダの中身の一覧は、contents では 1000 件で切れる（GBA のチート集はそれより多い）ので、tree で全部取る（v1.11.0）
            val enc = java.net.URLEncoder.encode(system, "UTF-8").replace("+", "%20")
            val json = if (cache.exists() && System.currentTimeMillis() - cache.lastModified() < 24L * 3600 * 1000) cache.readText() else {
                httpGet("https://api.github.com/repos/libretro/libretro-database/git/trees/master:cht/$enc").also { cache.writeText(it) }
            }
            val out = ArrayList<Pair<String, String>>()
            val root = runCatching { org.json.JSONObject(json) }.getOrNull()
            val arr = root?.optJSONArray("tree") ?: runCatching { org.json.JSONArray(json) }.getOrNull() ?: return out
            for (i in 0 until arr.length()) {
                val o = arr.optJSONObject(i) ?: continue
                val name = o.optString("path").ifEmpty { o.optString("name") }
                if (!name.lowercase().endsWith(".cht")) continue
                val dl = o.optString("download_url").takeIf { it.startsWith("https://") }
                    ?: ("https://raw.githubusercontent.com/libretro/libretro-database/master/cht/$enc/" + java.net.URLEncoder.encode(name, "UTF-8").replace("+", "%20"))
                out += name to dl
            }
            return out
        }

        /** OpenEmu のチート集から、ROM の MD5 がぴったり合うゲームのチート（1 日のあいだは覚えておいたものを使う） */
        fun openEmuCheats(context: Context, rom: File?): List<Cheat> {
            if (rom == null || !rom.exists()) return emptyList()
            val md5 = java.security.MessageDigest.getInstance("MD5").let { d ->
                rom.inputStream().use { input -> val buf = ByteArray(65536); while (true) { val n = input.read(buf); if (n < 0) break; d.update(buf, 0, n) } }
                d.digest().joinToString("") { "%02x".format(it) }
            }
            val cache = File(context.cacheDir, "openemu_cheats.xml")
            val xml = if (cache.exists() && System.currentTimeMillis() - cache.lastModified() < 24L * 3600 * 1000) cache.readText() else
                httpGet("https://raw.githubusercontent.com/OpenEmu/OpenEmu/master/OpenEmu/Other%20Assets/cheats-database.xml").also { cache.writeText(it) }
            val out = ArrayList<Cheat>()
            for (g in Regex("<game\\b[\\s\\S]*?</game>").findAll(xml)) {
                val block = g.value
                if (!Regex("md5=\"$md5\"", RegexOption.IGNORE_CASE).containsMatchIn(block)) continue
                for (c in Regex("<cheat\\b[^>]*>").findAll(block)) {
                    fun attr(a: String) = Regex("$a=\"([^\"]*)\"").find(c.value)?.groupValues?.get(1)?.let { android.text.Html.fromHtml(it, 0).toString() } ?: ""
                    val code = attr("code").replace("+", "\n")
                    if (code.isNotBlank()) out += Cheat(attr("description").ifEmpty { "OpenEmu" }, code, false)
                }
            }
            return out
        }

        fun httpGet(url: String): String {
            val c = java.net.URL(url).openConnection() as java.net.HttpURLConnection
            c.connectTimeout = 10000
            c.readTimeout = 20000
            c.setRequestProperty("User-Agent", "mGBA-Android")
            c.setRequestProperty("Accept", "application/vnd.github+json")
            try {
                if (c.responseCode !in 200..299) throw java.io.IOException("HTTP " + c.responseCode)
                return c.inputStream.use { it.readBytes().toString(Charsets.UTF_8) }
            } finally {
                c.disconnect()
            }
        }

        const val EXTRA_ROM = "rom"
        const val EXTRA_IN_GAME = "inGame"

        fun open(context: Context, romName: String, inGame: Boolean = false) {
            context.startActivity(Intent(context, CheatsActivity::class.java).putExtra(EXTRA_ROM, romName).putExtra(EXTRA_IN_GAME, inGame))
        }
    }
}

/**
 * 「押している間だけ効く」チートの実行時の切り替え。
 * EmulatorActivity のキー適用（pushKeys）から、コアへ渡したのと同じキーの合流マスクで呼ばれる。
 * チートファイル（パス・更新時刻・大きさ）が変わったら読み直し、コア側の組の状態は
 * ファイルの状態から始まったものとして扱う（loadCheats の直後はそうなっている）。
 * 押し続けの組だけを対象に、コア側の有効・無効（NativeLib.setCheatSetEnabled）を
 * 「ファイルでオン かつ ボタンを押している」に合わせる。普通の組には触らない。
 * 対象は cheatHeldCapable の組だけ（パッチ型はコアが無効時に元の値へ戻すので、離せば効果が消える）。
 * 写し（applied）は「渡したはず」ではなく「実際に渡った」状態に揃える：受け口が実際に
 * 切り替えたときだけ進める（通信セッション中の歯止めで切り替わらなかったときは進めず、
 * 次のキーの変化で渡し直す）。ファイルが変わらない loadCheats の読み直しでコア側が
 * ファイルの状態へ戻ったときは、resyncToFileState で写しも読み直させる
 */
object HeldCheats {
    private var path: String = ""
    private var stamp: Long = -1L
    private var entries: List<Cheat> = emptyList()
    private val applied = HashMap<Int, Boolean>()

    fun onKeys(cheatFile: File, keys: Int) {
        val platform = NativeLib.getPlatform()
        if (platform < 0) return // ゲームが動いていないときは何もしない
        val stampNow = if (cheatFile.exists()) cheatFile.lastModified() * 4096 + cheatFile.length() else -1L
        if (cheatFile.absolutePath != path || stampNow != stamp) {
            path = cheatFile.absolutePath
            stamp = stampNow
            entries = if (stampNow >= 0) CheatFile.load(cheatFile) else emptyList()
            applied.clear()
            // 読み直しの直後は、コア側はファイルの状態どおりとみなす
            entries.forEachIndexed { i, c -> applied[i] = c.enabled }
        }
        val gba = platform == 0 // getPlatform は GBA=0・GB=1・コア無し=-1
        entries.forEachIndexed { i, c ->
            if (c.held == 0 || !cheatHeldCapable(c.codes, gba)) return@forEachIndexed
            val want = heldDesired(c.enabled, c.held, keys)
            if (applied[i] != want) {
                // 実際に切り替わったときだけ写しを進める（歯止めで止められたときは
                // 写しを進めず、次のキーの変化で改めて渡す）
                if (NativeLib.setCheatSetEnabled(i, want)) applied[i] = want
            }
        }
    }

    /**
     * ファイルを変えずに loadCheats がコア側をファイルの状態へ読み直したときに呼ぶ
     * （EmulatorActivity の onResume と大きな ROM の読み込み側。実際に読み直しが走った
     * ときだけ、呼び出し側が loadCheats の戻り値で判定して呼ぶ）。
     * コア側はファイルの状態へ戻っているので、写しも次の onKeys でファイルから
     * 読み直させる（ここでは印を戻すだけ）
     */
    fun resyncToFileState() {
        stamp = -1L
    }
}
