package com.mgba.emulator

import org.json.JSONArray
import org.json.JSONObject
import kotlin.math.min

/**
 * PokeDaisy 型コンパニオンのリーダー。
 * 原本（PokeDaisy by Lidor Itzhari）と同じ仕組みで、実行中コアのメモリを読み、
 * PARTY / BATTLE / MAP / GUIDE / DEX / BAG / BOXES / CARD のデータを組み立てる。
 * 読み取りはここだけ。ゲームへの書き込みは CompanionDaisyActions.kt にあり、
 * 利用者がボタンを押したときだけ、ネイティブ側のアクション範囲の中で行う。
 *
 * Based on PokeDaisy by Lidor Itzhari - https://github.com/lidor30/pokedaisy
 */

/** メモリ読み取りの抽象（実機は JNI、ハーネスは差し替え可能にする）。 */
interface DaisyMem {
    /** segment: GB の WRAM/ROM バンク指定。-1 は現在のバンク。 */
    fun read(addr: Long, len: Int, segment: Int = -1): ByteArray?
}

object NativeDaisyMem : DaisyMem {
    override fun read(addr: Long, len: Int, segment: Int): ByteArray? =
        runCatching { NativeLib.companionDaisyRead(addr, len, segment) }.getOrNull()
}

/**
 * 図鑑件数（daisy.json の nationalCount / speciesCount / dexCount）の上限。
 * 外部データの巨大な値で、スナップショットの図鑑走査と図鑑ページの組み立てが
 * UI スレッドで際限なく回らないための歯止め。配布分の実値の最大
 * （speciesCount 2902、nationalCount 1222、dexCount 252）より十分大きく取る。
 */
internal const val DAISY_MAX_DEX_COUNT = 10000

// ---------- バイト読み取り（範囲外は 0） ----------
internal fun dbU8(b: ByteArray?, off: Int): Int =
    if (b == null || off < 0 || off >= b.size) 0 else b[off].toInt() and 0xFF

internal fun dbU16(b: ByteArray?, off: Int): Int = dbU8(b, off) or (dbU8(b, off + 1) shl 8)

internal fun dbU32(b: ByteArray?, off: Int): Long =
    dbU16(b, off).toLong() or (dbU16(b, off + 2).toLong() shl 16)

internal fun dbBe16(b: ByteArray?, off: Int): Int = (dbU8(b, off) shl 8) or dbU8(b, off + 1)

// ---------- データモデル ----------
class DaisyMon(
    val species: Int,
    val level: Int,
    val hp: Int,
    val maxHp: Int,
    val status: Long,
    val moves: IntArray,
    val pp: IntArray,
    val exp: Long = 0,
    val heldItem: Int = 0,
    val nickname: String? = null,
    val shiny: Boolean = false,
    val isEgg: Boolean = false,
    /** 個体値 [HP, 攻撃, 防御, 素早さ, 特攻, 特防]（第1/2世代は [HP, 攻撃, 防御, 素早さ, 特殊] 相当を 6 枠に展開） */
    val ivs: List<Int>? = null,
    val evs: List<Int>? = null,
    /** 性格番号（第3世代のみ。それ以外は -1） */
    val nature: Int = -1,
    /** 実数値 [HP, 攻撃, 防御, 素早さ, 特攻, 特防] */
    val stats: List<Int>? = null,
    val abilityNum: Int = 0,
    /** 第1/2世代の性別記号（"♂" / "♀" / ""） */
    val gender: String = "",
)

class DaisyBattleMon(
    val species: Int,
    val level: Int,
    val hp: Int,
    val maxHp: Int,
    val status1: Long,
    val moves: IntArray,
    val pp: IntArray,
    val type1: Int,
    val type2: Int,
    val item: Int = 0,
    val stats: IntArray? = null,
    val statStages: IntArray? = null,
    val ability: Int = 0,
    val shiny: Boolean = false,
)

class DaisyItem(val id: Int, val qty: Int, val pocket: Int)

class DaisyBox(val name: String, val mons: List<DaisyMon?>)

class DaisyEncounter(val species: Int, val minLv: Int, val maxLv: Int, val percent: Int, val method: String)

/** トレーナーカードの全項目（原本 TrainerCard.readTrainerCard の計算結果） */
class DaisyCardFull(
    /** 星の数（カードの色を決める数。原本 stars） */
    val stars: Int,
    /** 描画される星の数（ゲーム独自の数え方がある場合のみ stars と異なる。原本 drawnStars） */
    val drawnStars: Int,
    /** 初回殿堂入りのプレイ時間（h<<16|m<<8|s パック。0 = 殿堂入りなし） */
    val hofDebut: Int,
    val enteredHof: Long,
    val trades: Int,
    val linkWins: Int,
    val linkLosses: Int,
    val pokeblocks: Int,
    val linkContests: Int,
    val unionRoom: Int,
    val berryCrush: Int,
    /** バトルポイント（-1 = このゲームには無い） */
    val battlePoints: Int,
    /** ステッカー（VAR 3 つ。各 0 = なし） */
    val stickers: List<Int>,
    /** 美術館の絵画が揃った数（-1 = このゲームには無い） */
    val museumPaintings: Int,
    /** フロンティア施設ごとの (銀, 金) シンボル取得（施設が無いゲームは空） */
    val frontierSymbols: List<Pair<Boolean, Boolean>>,
    /** フロンティア記録の星（対象外のゲームは null） */
    val frontierRecord: Boolean?,
    /** 実績の星: (達成数, 必要数)（対象外のゲームは null） */
    val achievements: Pair<Int, Int>?,
    /** カードに出る図鑑捕獲数（ポケモン図鑑未所持なら null） */
    val dexCaughtShown: Int?,
    val national: Boolean,
    /** 地域図鑑コンプリート（星の条件） */
    val allRegional: Boolean,
)

class DaisySnapshot(
    val title: String,
    val gen: Int,
    val party: List<DaisyMon> = emptyList(),
    val inBattle: Boolean = false,
    val isTrainer: Boolean = false,
    val isDouble: Boolean = false,
    /** 位置 0=自分左, 1=相手左, 2=自分右, 3=相手右 */
    val battleMons: Array<DaisyBattleMon?> = arrayOfNulls(4),
    val enemyParty: List<DaisyMon> = emptyList(),
    val enemyActive: Int = -1,
    val enemyNext: Int = -1,
    val mapName: String = "",
    val mapGroup: Int = 0,
    val mapNum: Int = 0,
    val x: Int = 0,
    val y: Int = 0,
    val items: List<DaisyItem> = emptyList(),
    val money: Long = 0,
    val dexSeen: Set<Int> = emptySet(),
    val dexCaught: Set<Int> = emptySet(),
    val dexTotal: Int = 0,
    val boxes: List<DaisyBox>? = null,
    val currentBox: Int = 0,
    val encounters: List<DaisyEncounter> = emptyList(),
    val trainerName: String = "",
    val trainerId: Int = 0,
    val playSeconds: Long = 0,
    val badges: Int = -1,
    /** トレーナーカード全項目（第3世代のみ。それ以外は null） */
    val cardFull: DaisyCardFull? = null,
)

// ---------- 名前表 ----------
class DaisyNames(private val root: JSONObject?) {
    private fun table(kind: String): JSONObject? = root?.optJSONObject(kind)
    fun species(id: Int): String = table("species")?.optString(id.toString(), "") ?: ""
    fun item(id: Int): String = table("items")?.optString(id.toString(), "") ?: ""
    fun move(id: Int): JSONObject? = table("moves")?.optJSONObject(id.toString())
    fun moveName(id: Int): String = move(id)?.optString("n", "") ?: ""
    fun moveType(id: Int): Int = move(id)?.optInt("t", -1) ?: -1
    fun movePower(id: Int): Int = move(id)?.optInt("p", 0) ?: 0
    fun mapSec(id: Int): JSONObject? = table("mapsec")?.optJSONObject(id.toString())
    fun mapName(id: Int): String = mapSec(id)?.optString("n", "") ?: ""
    fun speciesName(id: Int, egg: Boolean = false): String = when {
        egg -> "タマゴ"
        species(id).isNotEmpty() -> species(id)
        else -> "No.$id"
    }
}

// ---------- 第3世代テキスト ----------
object DaisyGen3Text {
    const val UNKNOWN = '�'

    private val westernTable = CharArray(256) { UNKNOWN }.also { t ->
        t[0x00] = ' '
        t[0x1B] = 'é'
        for (i in 0..9) t[0xA1 + i] = '0' + i
        t[0xAB] = '!'; t[0xAC] = '?'; t[0xAD] = '.'; t[0xAE] = '-'; t[0xB0] = '…'
        t[0xB1] = '“'; t[0xB2] = '”'; t[0xB3] = '‘'; t[0xB4] = '’'
        t[0xB5] = '♂'; t[0xB6] = '♀'; t[0xB8] = ','; t[0xBA] = '/'
        for (i in 0 until 26) { t[0xBB + i] = 'A' + i; t[0xD5 + i] = 'a' + i }
        t[0xF0] = ':'
        t[0x2D] = '&'; t[0x2E] = '+'; t[0x5B] = '%'; t[0x5C] = '('; t[0x5D] = ')'
        t[0x2A] = '°'; t[0x35] = '='; t[0x36] = ';'
        "ÀÁÂÇÈÉÊËÌ ÎÏÒÓÔŒÙÚÛÑßàá çèéêëì îïòóôœùúûñ".forEachIndexed { i, c -> if (c != ' ') t[0x01 + i] = c }
        t[0x2B] = 'ª'; t[0x51] = '¿'; t[0x52] = '¡'; t[0x5A] = 'Í'; t[0x68] = 'â'; t[0x6F] = 'í'
        t[0x85] = '<'; t[0x86] = '>'; t[0xAF] = '·'; t[0xB9] = '×'
        "ÄÖÜäöü".forEachIndexed { i, c -> t[0xF1 + i] = c }
    }

    private val japaneseTable = westernTable.copyOf().also { t ->
        ("　あいうえおかきくけこさしすせそたちつてとなにぬねのはひふへほまみむめもやゆよらりるれろわをん" +
            "ぁぃぅぇぉゃゅょがぎぐげござじずぜぞだぢづでどばびぶべぼぱぴぷぺぽっ" +
            "アイウエオカキクケコサシスセソタチツテトナニヌネノハヒフヘホマミムメモヤユヨラリルレロワヲン" +
            "ァィゥェォャュョガギグゲゴザジズゼゾダヂヅデドバビブベボパピプペポッ").forEachIndexed { i, c -> t[i] = c }
        t[0xAB] = '！'; t[0xAC] = '？'; t[0xAD] = '。'; t[0xAE] = 'ー'; t[0xB0] = '⋯'
    }

    private val FC_ARGS = intArrayOf(0, 1, 1, 1, 3, 1, 1, 0, 1, 0, 0, 2, 1, 1, 1, 0, 2, 1, 1, 1, 1, 0, 0, 0, 0, 0)

    private val westernGlyphs = mapOf(
        0x53 to "PK", 0x54 to "MN", 0x55 to "PO", 0x56 to "Ké", 0x34 to "Lv", 0x2C to "er",
        0x84 to "e", 0xA0 to "re", 0x79 to "↑", 0x7A to "↓", 0x7B to "←", 0x7C to "→",
        0x77 to "", 0xB7 to "¥",
    )

    private val pokeblock = mapOf(
        'E' to mapOf(0x57 to "BL", 0x58 to "OC", 0x59 to "K"),
        'S' to mapOf(0x57 to "CU", 0x58 to "BO", 0x59 to "", 0x2A to "º"),
        'D' to mapOf(0x57 to "RIE", 0x58 to "GE", 0x59 to "L", 0x2A to "º"),
        'F' to mapOf(0x57 to "BL", 0x58 to "O", 0x59 to "C", 0x2A to "º"),
        'I' to mapOf(0x5E to "PO", 0x5F to "Ké", 0x60 to "ME", 0x61 to "LL", 0x62 to "A", 0x63 to "E", 0x2A to "º"),
    )

    /** [raw] の [off] から最大 [max] バイト。0xFF で終端。制御コードは読み飛ばす。 */
    fun decode(raw: ByteArray, off: Int, max: Int, japanese: Boolean, romLanguage: Char = 'E'): String {
        val t = if (japanese) japaneseTable else westernTable
        val sb = StringBuilder()
        var i = off
        val end = min(raw.size, off + max)
        while (i < end) {
            val b = raw[i].toInt() and 0xFF
            when {
                b == 0xFF -> return sb.toString()
                b == 0xFC -> { // 制御コード: 本体 1 + 引数
                    val code = if (i + 1 < end) raw[i + 1].toInt() and 0xFF else 0
                    i += 2 + (FC_ARGS.getOrElse(code) { 0 })
                }
                b == 0xFD -> i += 2 // プレースホルダ
                b == 0xFE || b == 0xFA || b == 0xFB -> { sb.append(if (japanese) '　' else ' '); i++ }
                !japanese && westernGlyphs.containsKey(b) -> { sb.append(westernGlyphs[b]); i++ }
                !japanese && pokeblock[romLanguage]?.containsKey(b) == true -> { sb.append(pokeblock[romLanguage]!![b]); i++ }
                else -> { sb.append(t[b]); i++ }
            }
        }
        return sb.toString()
    }
}

// ---------- 第1/2世代テキスト（GB  charmap） ----------
object DaisyGbText {
    private fun base(): MutableMap<Int, String> {
        val m = mutableMapOf<Int, String>()
        for (i in 0 until 26) { m[0x80 + i] = ('A' + i).toString(); m[0xA0 + i] = ('a' + i).toString() }
        for (i in 0 until 10) m[0xF6 + i] = ('0' + i).toString()
        m.putAll(mapOf(
            0x7F to " ", 0x9A to "(", 0x9B to ")", 0x9C to ":", 0x9D to ";", 0x9E to "[", 0x9F to "]",
            0xE0 to "'", 0xE3 to "-", 0xE6 to "?", 0xE7 to "!", 0xE8 to ".", 0xEC to "▷", 0xED to "▶",
            0xEE to "▼", 0xEF to "♂", 0xF0 to "¥", 0xF1 to "×", 0xF2 to ".", 0xF3 to "/", 0xF4 to ",", 0xF5 to "♀",
            0x54 to "POKé", 0x75 to "…", 0x4E to " ", 0x4F to " ", 0x49 to " ", 0x51 to " ",
        ))
        return m
    }

    private fun zipCodes(m: MutableMap<Int, String>, first: Int, s: String) {
        s.forEachIndexed { i, c -> m[first + i] = c.toString() }
    }

    private val en: Map<Int, String> = base().also { m ->
        m.putAll(mapOf(0xBA to "é", 0xBB to "'d", 0xBC to "'l", 0xBD to "'s", 0xBE to "'t", 0xBF to "'v", 0xE4 to "'r", 0xE5 to "'m"))
    }
    private val df: Map<Int, String> = base().also { m ->
        zipCodes(m, 0xBA, "àèéùßçÄÖÜäöüëïâôûêî"); m[0xE4] = "+"
        listOf("c'", "d'", "j'", "l'", "m'", "n'", "p'", "s'", "'s", "t'", "u'", "y'").forEachIndexed { i, v -> m[0xD4 + i] = v }
    }
    private val is_: Map<Int, String> = base().also { m ->
        zipCodes(m, 0xBA, "àèéùÀÁÄÖÜäöüÈÉÌÍÑÒÓÙÚáìíñòóúº&"); m[0xE4] = "¿"; m[0xE5] = "¡"
        listOf("'d", "'l", "'m", "'r", "'s", "'t", "'v").forEachIndexed { i, v -> m[0xD8 + i] = v }
    }
    private val pure: Map<Int, String> = en + listOf(
        "like", "an", "You", "er", "with", "at", "ight", "have", " a ", "here", "to ", " to", "or", "ing",
        "the", "you", "opponent", "user", "POKéMON", "TRAINER TIPS", "TEAM ",
    ).mapIndexed { i, v -> (0x33 + i) to v }.toMap() + mapOf(
        0x48 to " ", 0x4D to "is", 0x56 to "...", 0x5B to "PC", 0x5C to "TM", 0x5D to "TRAINER", 0x5E to "ROCKET",
        0x74 to "·", 0x9E to "“", 0x9F to "”", 0xE9 to "→", 0xEA to "+", 0xEB to "%",
    )

    fun charset(language: Char, pureRgb: Boolean = false): Map<Int, String> = when {
        pureRgb -> pure
        language == 'D' || language == 'F' -> df
        language == 'I' || language == 'S' -> is_
        else -> en
    }

    /** 0x50 終端のニックネーム。[raw] の [off] から最大 [len] バイト。 */
    fun nickname(raw: ByteArray, off: Int, len: Int, charset: Map<Int, String>): String? {
        if (off + len > raw.size && off >= raw.size) return null
        val sb = StringBuilder()
        for (i in 0 until len) {
            if (off + i >= raw.size) break
            val c = raw[off + i].toInt() and 0xFF
            if (c == 0x00 || c == 0x50) break
            charset[c]?.let { sb.append(it) }
        }
        return sb.toString().trim().takeIf { it.isNotEmpty() }
    }
}

// ---------- タイプ・性格・状態 ----------
object DaisyTypes {
    /** 第3世代のタイプ番号（0..17。通常,格闘,飛行,毒,地面,岩,虫,ゴースト,鋼,炎,水,草,電,超,氷,竜,悪,？？？） */
    val NAMES_EN = listOf(
        "NORMAL", "FIGHTING", "FLYING", "POISON", "GROUND", "ROCK", "BUG", "GHOST", "STEEL",
        "???", "FIRE", "WATER", "GRASS", "ELECTRIC", "PSYCHIC", "ICE", "DRAGON", "DARK",
    )
    val NAMES_JA = listOf(
        "ノーマル", "かくとう", "ひこう", "どく", "じめん", "いわ", "むし", "ゴースト", "はがね",
        "？？？", "ほのお", "みず", "くさ", "でんき", "エスパー", "こおり", "ドラゴン", "あく",
    )

    fun name(type: Int, ja: Boolean): String =
        (if (ja) NAMES_JA else NAMES_EN).getOrElse(type) { "???" }

    // 攻撃側 × 防御側（第2〜5世代の相性表。行=攻撃タイプ 0..17、列=防御タイプ、値は 2 倍を単位とする: 0=無効,1=半分,2=等倍,4=2倍）
    private val CHART: Array<IntArray> = arrayOf(
        intArrayOf(2, 2, 2, 2, 2, 1, 2, 0, 1, 2, 2, 2, 2, 2, 2, 2, 2, 1), // NORMAL
        intArrayOf(4, 2, 1, 1, 2, 4, 1, 0, 4, 2, 2, 2, 2, 1, 4, 2, 2, 4), // FIGHTING
        intArrayOf(2, 4, 2, 2, 2, 1, 4, 2, 1, 2, 2, 4, 1, 2, 2, 2, 2, 2), // FLYING
        intArrayOf(2, 2, 2, 1, 1, 1, 2, 1, 0, 2, 2, 4, 2, 2, 2, 2, 2, 2), // POISON
        intArrayOf(2, 2, 0, 4, 2, 4, 1, 2, 4, 2, 4, 1, 4, 2, 2, 2, 2, 2), // GROUND
        intArrayOf(2, 1, 4, 2, 1, 2, 4, 2, 1, 2, 4, 2, 2, 2, 4, 2, 2, 2), // ROCK
        intArrayOf(2, 1, 1, 1, 2, 2, 2, 1, 1, 2, 1, 4, 2, 4, 2, 2, 2, 4), // BUG
        intArrayOf(0, 2, 2, 2, 2, 2, 2, 4, 1, 2, 2, 2, 2, 4, 2, 2, 2, 1), // GHOST
        intArrayOf(2, 2, 2, 2, 2, 4, 2, 2, 1, 2, 1, 1, 1, 2, 4, 2, 2, 2), // STEEL
        intArrayOf(2, 2, 2, 2, 2, 2, 2, 2, 2, 2, 2, 2, 2, 2, 2, 2, 2, 2), // ???
        intArrayOf(2, 2, 2, 2, 2, 1, 4, 2, 4, 2, 1, 1, 4, 2, 2, 4, 1, 2), // FIRE
        intArrayOf(2, 2, 2, 2, 4, 4, 2, 2, 2, 2, 4, 1, 1, 2, 2, 2, 1, 2), // WATER
        intArrayOf(2, 2, 1, 1, 4, 4, 1, 2, 1, 2, 1, 4, 1, 2, 2, 2, 1, 2), // GRASS
        intArrayOf(2, 2, 4, 2, 0, 2, 2, 2, 2, 2, 2, 4, 1, 2, 2, 2, 1, 2), // ELECTRIC
        intArrayOf(2, 4, 2, 4, 2, 2, 2, 2, 1, 2, 2, 2, 2, 2, 1, 2, 2, 0), // PSYCHIC
        intArrayOf(2, 2, 4, 2, 4, 2, 2, 2, 1, 2, 1, 1, 4, 2, 2, 1, 4, 2), // ICE
        intArrayOf(2, 2, 2, 2, 2, 2, 2, 2, 1, 2, 2, 2, 2, 2, 2, 2, 4, 2), // DRAGON
        intArrayOf(2, 1, 2, 2, 2, 2, 2, 4, 1, 2, 2, 2, 2, 4, 2, 2, 2, 1), // DARK
    )

    /** 攻撃タイプ [atk] が防御タイプ [def1]/[def2] に与える倍率（0, 0.25, 0.5, 1, 2, 4）。 */
    fun effectiveness(atk: Int, def1: Int, def2: Int): Double {
        if (atk !in 0..17) return 1.0
        fun one(d: Int): Double = if (d in 0..17) CHART[atk][d] / 2.0 else 1.0
        return one(def1) * (if (def2 == def1) 1.0 else one(def2))
    }
}

object DaisyNatures {
    val NAMES_EN = listOf(
        "Hardy", "Lonely", "Brave", "Adamant", "Naughty", "Bold", "Docile", "Relaxed", "Impish", "Lax",
        "Timid", "Hasty", "Serious", "Jolly", "Naive", "Modest", "Mild", "Quiet", "Bashful", "Rash",
        "Calm", "Gentle", "Sassy", "Careful", "Quirky",
    )
    val NAMES_JA = listOf(
        "がんばりや", "さみしがり", "ゆうかん", "いじっぱり", "やんちゃ", "ずぶとい", "すなお", "のんき", "わんぱく", "のうてんき",
        "おくびょう", "せっかち", "まじめ", "ようき", "むじゃき", "ひかえめ", "おっとり", "れいせい", "てれや", "うっかりや",
        "おだやか", "おとなしい", "なまいき", "しんちょう", "きまぐれ",
    )

    fun name(nature: Int, ja: Boolean): String =
        (if (ja) NAMES_JA else NAMES_EN).getOrElse(nature) { "" }

    /** 上昇する能力（0=攻撃,1=防御,2=素早さ,3=特攻,4=特防）。中立は -1。 */
    fun raises(nature: Int): Int = if (nature !in 0..24 || nature % 6 == 0) -1 else nature / 5
    fun lowers(nature: Int): Int = if (nature !in 0..24 || nature % 6 == 0) -1 else nature % 5
}

/** 第3世代の状態異常ビット（ねむり 0-2, どく 3, やけど 4, こおり 5, まひ 6, どくどく 7） */
fun daisyStatusName(status: Long, ja: Boolean): String {
    val s = status and 0xFFFFFFFFL
    if (s == 0L) return ""
    val sleep = (s and 0x7).toInt()
    return when {
        sleep != 0 -> if (ja) "ねむり" else "SLP"
        s and 0x08L != 0L -> if (ja) "どく" else "PSN"
        s and 0x10L != 0L -> if (ja) "やけど" else "BRN"
        s and 0x20L != 0L -> if (ja) "こおり" else "FRZ"
        s and 0x40L != 0L -> if (ja) "まひ" else "PAR"
        s and 0x80L != 0L -> if (ja) "どくどく" else "TOX"
        else -> ""
    }
}

/** ポケット番号（原本の POCKET_* と同じ） */
object DaisyPockets {
    const val ITEMS = 0
    const val POKE_BALLS = 1
    const val TM_HM = 2
    const val BERRIES = 3
    const val KEY_ITEMS = 4
    const val MEDICINE = 5
    const val MAIL = 6
    const val BATTLE_ITEMS = 7
    const val MEGA_STONES = 8

    val NAMES_JA = mapOf(
        ITEMS to "どうぐ", POKE_BALLS to "ボール", TM_HM to "わざマシン", BERRIES to "きのみ",
        KEY_ITEMS to "たいせつなもの", MEDICINE to "くすり", MAIL to "メール",
        BATTLE_ITEMS to "バトルどうぐ", MEGA_STONES to "メガストーン",
    )
    val NAMES_EN = mapOf(
        ITEMS to "Items", POKE_BALLS to "Poké Balls", TM_HM to "TMs & HMs", BERRIES to "Berries",
        KEY_ITEMS to "Key Items", MEDICINE to "Medicine", MAIL to "Mail",
        BATTLE_ITEMS to "Battle Items", MEGA_STONES to "Mega Stones",
    )

    fun name(pocket: Int, ja: Boolean): String =
        (if (ja) NAMES_JA else NAMES_EN)[pocket] ?: if (ja) "どうぐ" else "Items"
}

internal fun JSONObject.longOr(key: String, def: Long = 0): Long {
    val v = opt(key)
    return when (v) {
        is Number -> v.toLong()
        else -> def
    }
}

internal fun JSONObject.intOr(key: String, def: Int = 0): Int {
    val v = opt(key)
    return when (v) {
        is Number -> v.toInt()
        else -> def
    }
}

internal fun JSONArray?.intList(): List<Int> {
    if (this == null) return emptyList()
    return (0 until length()).map { optInt(it) }
}

internal fun JSONArray?.longList(): List<Long> {
    if (this == null) return emptyList()
    return (0 until length()).map { optLong(it) }
}

// ================= 第3世代リーダー =================

private class Gen3SubData(
    val species: Int, val exp: Long, val moves: IntArray, val pp: IntArray,
    val evs: List<Int>, val ivWord: Long, val heldItem: Int,
)

private val GEN3_SUBSTRUCT_ORDER = arrayOf(
    intArrayOf(0, 1, 2, 3), intArrayOf(0, 1, 3, 2), intArrayOf(0, 2, 1, 3),
    intArrayOf(0, 2, 3, 1), intArrayOf(0, 3, 1, 2), intArrayOf(0, 3, 2, 1),
    intArrayOf(1, 0, 2, 3), intArrayOf(1, 0, 3, 2), intArrayOf(1, 2, 0, 3),
    intArrayOf(1, 2, 3, 0), intArrayOf(1, 3, 0, 2), intArrayOf(1, 3, 2, 0),
    intArrayOf(2, 0, 1, 3), intArrayOf(2, 0, 3, 1), intArrayOf(2, 1, 0, 3),
    intArrayOf(2, 1, 3, 0), intArrayOf(2, 3, 0, 1), intArrayOf(2, 3, 1, 0),
    intArrayOf(3, 0, 1, 2), intArrayOf(3, 0, 2, 1), intArrayOf(3, 1, 0, 2),
    intArrayOf(3, 1, 2, 0), intArrayOf(3, 2, 0, 1), intArrayOf(3, 2, 1, 0),
)

private fun monomythKey(personality: Long, otId: Long): Long {
    fun ror(x: Long, n: Int): Long = ((x ushr n) or (x shl (32 - n))) and 0xFFFFFFFFL
    var r3 = (otId + ror(personality xor 0x690, 7)) and 0xFFFFFFFFL
    r3 = ror((r3 + ror(personality, 11)) and 0xFFFFFFFFL, 13)
    r3 = (personality + ror(0x5A000000L xor r3 xor otId, 17)) and 0xFFFFFFFFL
    return r3 xor ror(otId, 5)
}

private fun monomythNature(personality: Long): Int {
    var x = personality xor (personality ushr 16)
    x = (x * 0x7FEB352DL) and 0xFFFFFFFFL
    x = x xor (x ushr 15)
    x = (x * 0x846CA68BL) and 0xFFFFFFFFL
    x = x xor (x ushr 16)
    return (x % 250).toInt()
}

private fun shinyValue(personality: Long, otId: Long): Long =
    ((otId shr 16) xor (otId and 0xFFFF) xor (personality shr 16) xor (personality and 0xFFFF)) and 0xFFFF

class DaisyGen3Reader(
    private val mem: DaisyMem,
    private val cfg: JSONObject,
    private val names: DaisyNames,
    private val expData: JSONObject?,
    private val cardTables: JSONObject? = null,
) {
    private val romLanguage: Char = cfg.optString("language", "E").firstOrNull() ?: 'E'
    private val layout: JSONObject = cfg.optJSONObject("partyMonLayout") ?: JSONObject()
    private val battleLayout: JSONObject = cfg.optJSONObject("battleMonLayout") ?: JSONObject()
    private val monStride: Int = cfg.intOr("monStride", 100)
    private val cfgShinyBelow: Int = cfg.intOr("shinyBelow", 0)
    private val speciesMask: Int = cfg.intOr("speciesMask", 0xFFFF)
    private val moveMask: Int = cfg.intOr("moveMask", 0xFFFF)
    private val ppMask: Int = cfg.intOr("ppMask", 0xFF)

    private fun rd(addr: Long, len: Int): ByteArray? =
        if (addr == 0L || len <= 0) null else mem.read(addr, len, -1)

    private fun inEwram(a: Long): Boolean = a in 0x02000000L until 0x04000000L

    fun saveBlock1(): Long {
        val p = cfg.longOr("saveBlock1Ptr")
        return if (cfg.optBoolean("staticSaveBlocks", false)) p else dbU32(rd(p, 4), 0)
    }

    fun saveBlock2(): Long {
        val p = cfg.longOr("saveBlock2Ptr")
        return if (cfg.optBoolean("staticSaveBlocks", false)) p else dbU32(rd(p, 4), 0)
    }

    private fun encryptionKey(): Long {
        val off = cfg.intOr("encryptionKeyOff", -1)
        if (off < 0) return 0
        val sb2 = saveBlock2()
        return if (inEwram(sb2)) dbU32(rd(sb2 + off, 4), 0) else 0
    }

    // ---- サブストラクト復号 ----
    private fun decryptSubstructs(raw: ByteArray, off: Int, monomyth: Boolean): Gen3SubData? {
        val personality = dbU32(raw, off)
        val otId = dbU32(raw, off + 4)
        val stored = dbU16(raw, off + 28)
        val key = if (monomyth) monomythKey(personality, otId) else personality xor otId
        val block = ByteArray(48)
        var sum = 0
        for (i in 0 until 12) {
            val w = (dbU32(raw, off + 0x20 + i * 4) xor key) and 0xFFFFFFFFL
            block[i * 4] = (w and 0xFF).toByte()
            block[i * 4 + 1] = ((w shr 8) and 0xFF).toByte()
            block[i * 4 + 2] = ((w shr 16) and 0xFF).toByte()
            block[i * 4 + 3] = ((w shr 24) and 0xFF).toByte()
            sum = (sum + (w.toInt() and 0xFFFF) + ((w ushr 16).toInt() and 0xFFFF)) and 0xFFFF
        }
        if (sum != stored || stored == 0) return null
        val order = GEN3_SUBSTRUCT_ORDER[(personality % 24).toInt()]
        var g = 0; var a = 0; var e = 0; var m = 0
        for (slot in 0 until 4) when (order[slot]) {
            0 -> g = slot * 12; 1 -> a = slot * 12; 2 -> e = slot * 12; 3 -> m = slot * 12
        }
        return Gen3SubData(
            species = dbU16(block, g),
            exp = dbU32(block, g + 4),
            moves = IntArray(4) { dbU16(block, a + it * 2) },
            pp = IntArray(4) { dbU8(block, a + 8 + it) },
            evs = List(6) { dbU8(block, e + it) },
            ivWord = dbU32(block, m + 4),
            heldItem = dbU16(block, g + 2),
        )
    }

    private fun plainAttacks(raw: ByteArray, a: Int): Pair<IntArray, IntArray> {
        if (!layout.optBoolean("packedAttacks", false)) {
            return IntArray(4) { dbU16(raw, a + it * 2) } to IntArray(4) { dbU8(raw, a + 8 + it) }
        }
        val w = IntArray(4) { dbU16(raw, a + it * 2) }
        val moves = intArrayOf(w[0] and 0x7FF, w[1] and 0x7FF, w[2] and 0x7FF, ((w[2] ushr 11) or (w[3] shl 5)) and 0x7FF)
        val ppWord = dbU32(raw, a + 8)
        return moves to IntArray(4) { ((ppWord ushr (7 * it)) and 0x7F).toInt() }
    }

    private fun plainSubstructs(raw: ByteArray, off: Int): Gen3SubData? {
        val box = off + layout.intOr("plainBox", 0x20)
        val species = dbU16(raw, box) and layout.intOr("plainSpeciesMask", 0xFFFF)
        if (species > 4000) return null
        val (moves, pp) = plainAttacks(raw, box + 0x0C)
        return Gen3SubData(
            species = species,
            exp = if (layout.optBoolean("plainExp", false)) dbU32(raw, box + 4) else 0,
            moves = moves, pp = pp,
            evs = List(6) { dbU8(raw, box + 0x18 + it) },
            ivWord = dbU32(raw, box + 0x28),
            heldItem = dbU16(raw, box + 2) and layout.intOr("plainItemMask", 0xFFFF),
        )
    }

    private fun cfruSubstructs(raw: ByteArray, off: Int, movePp: (Int) -> Int?): Gen3SubData? {
        if (raw.size < off + 58) return null
        val species = dbU16(raw, off + 0x1C)
        if (species > 4000) return null
        var packed = 0L
        for (i in 0 until 5) packed = packed or ((dbU8(raw, off + 0x27 + i).toLong()) shl (8 * i))
        val moves = IntArray(4) { ((packed shr (10 * it)) and 0x3FF).toInt() }
        val bonuses = dbU8(raw, off + 0x24)
        return Gen3SubData(
            species = species,
            exp = dbU32(raw, off + 0x20),
            moves = moves,
            pp = IntArray(4) { i ->
                val base = if (moves[i] == 0) 0 else movePp(moves[i]) ?: 0
                base + base * 20 * ((bonuses shr (2 * i)) and 3) / 100
            },
            evs = List(6) { dbU8(raw, off + 0x2C + it) },
            ivWord = dbU32(raw, off + 0x36),
            heldItem = dbU16(raw, off + 0x1E),
        )
    }

    private fun nickname(raw: ByteArray, off: Int): String? {
        val langOff = layout.intOr("language", 0x12)
        if (langOff >= 0) {
            val isJp = dbU8(raw, off + langOff) == 1
            if (isJp != (romLanguage == 'J')) return null
        }
        val len = layout.intOr("nicknameLen", 10)
        val s = DaisyGen3Text.decode(raw, off + layout.intOr("nicknameOff", 0x08), len, romLanguage == 'J', romLanguage)
        val t = s.trim()
        return t.takeIf { it.isNotEmpty() && !it.contains(DaisyGen3Text.UNKNOWN) }
    }

    private fun natureOf(raw: ByteArray, off: Int, ivWord: Long): Pair<Int, List<Int>> {
        val ivs = List(6) { ((ivWord shr (5 * it)) and 0x1F).toInt() }
        val pidNature = (dbU32(raw, off) % 25).toInt()
        val nature = when {
            layout.optBoolean("monomythKey", false) -> 25 + monomythNature(dbU32(raw, off))
            !layout.optBoolean("natureModifier", true) -> pidNature
            else -> {
                val x = pidNature xor ((dbU8(raw, off + 0x12) ushr 3))
                if (x < 25) x else pidNature
            }
        }
        return nature to ivs
    }

    private fun masked(mon: DaisyMon): DaisyMon {
        if (speciesMask == 0xFFFF && moveMask == 0xFFFF && ppMask == 0xFF) return mon
        return DaisyMon(
            species = mon.species and speciesMask,
            level = mon.level, hp = mon.hp, maxHp = mon.maxHp, status = mon.status,
            moves = IntArray(4) { mon.moves[it] and moveMask },
            pp = IntArray(4) { mon.pp[it] and ppMask },
            exp = mon.exp and 0x1FFFFF, heldItem = mon.heldItem, nickname = mon.nickname,
            shiny = mon.shiny, isEgg = mon.isEgg, ivs = mon.ivs, evs = mon.evs,
            nature = mon.nature, stats = mon.stats, abilityNum = mon.abilityNum, gender = mon.gender,
        )
    }

    fun decodePartyMon(raw: ByteArray, off: Int): DaisyMon? {
        if (layout.optBoolean("rowe", false)) return decodeRoweMon(raw, off)
        if (layout.optBoolean("eliteRedux", false)) return decodeEliteReduxMon(raw, off)
        val dec = decryptSubstructs(raw, off, layout.optBoolean("monomythKey", false))
        val sub: Gen3SubData
        val plain: Boolean
        if (dec != null) { sub = dec; plain = false } else {
            sub = plainSubstructs(raw, off) ?: return null; plain = true
        }
        if (sub.species == 0) return null
        val hpBits = layout.intOr("hpBits", 16)
        val hpMask = if (hpBits >= 16) 0xFFFF else (1 shl hpBits) - 1
        val status = ((dbU32(raw, off + layout.intOr("status", 0x50)) ushr layout.intOr("statusShift", 0)) and
            layout.longOr("statusMask", 0xFFFFFFFFL))
        val (nature, ivs) = natureOf(raw, off, sub.ivWord)
        val egg = if (layout.optBoolean("eggInIvWord", false)) ((sub.ivWord shr 30) and 1L) == 1L
            else (dbU8(raw, off + layout.intOr("flags", 0x13)) and layout.intOr("eggMask", 0x04)) != 0 ||
                ((sub.ivWord shr 30) and 1L) == 1L
        val shiny = when {
            layout.intOr("shinyBits", -1) >= 0 ->
                cfgShinyBelow > 0 && (dbU8(raw, off + layout.intOr("shinyBits")) and layout.intOr("shinyBitsMask")) != 0
            cfgShinyBelow > 0 -> {
                var sh = shinyValue(dbU32(raw, off), dbU32(raw, off + 4)) < cfgShinyBelow
                if (plain && layout.intOr("shinyModifier", 0) > 0 &&
                    (dbU8(raw, off + layout.intOr("shinyModifier")) and 0x40) != 0) sh = !sh
                sh
            }
            else -> false
        }
        val hasStats = layout.optBoolean("hasStats", true)
        return masked(DaisyMon(
            species = sub.species,
            level = dbU8(raw, off + layout.intOr("level", 0x54)),
            hp = dbU16(raw, off + layout.intOr("hp", 0x56)) and hpMask,
            maxHp = dbU16(raw, off + layout.intOr("maxHp", 0x58)),
            status = status,
            moves = sub.moves, pp = sub.pp, exp = sub.exp, heldItem = sub.heldItem,
            nickname = nickname(raw, off), shiny = shiny, isEgg = egg,
            ivs = ivs, evs = sub.evs, nature = nature,
            stats = if (hasStats) List(6) { dbU16(raw, off + layout.intOr("maxHp", 0x58) + 2 * it) } else null,
            abilityNum = ((sub.ivWord shr 31) and 1L).toInt(),
        ))
    }

    private fun decodeRoweMon(raw: ByteArray, off: Int): DaisyMon? {
        val w14 = dbU32(raw, off + 0x14)
        val w18 = dbU32(raw, off + 0x18)
        val species = (dbU32(raw, off + 0x1C) and 0xFFF).toInt()
        if (species == 0) return null
        return DaisyMon(
            species = species,
            level = dbU8(raw, off + 0x3C),
            hp = dbU16(raw, off + 0x3E), maxHp = dbU16(raw, off + 0x40),
            status = dbU32(raw, off + 0x38),
            moves = intArrayOf(
                (w14 and 0x3FF).toInt(), (w18 and 0x3FF).toInt(),
                ((w18 shr 10) and 0x3FF).toInt(), (dbU16(raw, off + 0x1E) shr 1) and 0x3FF,
            ),
            pp = IntArray(4) { dbU8(raw, off + 0x34 + it) },
            exp = (w14 shr 10) and 0x1FFFFF,
            nickname = nickname(raw, off),
            shiny = cfgShinyBelow > 0 && layout.intOr("shinyBits", -1) >= 0 &&
                (dbU8(raw, off + layout.intOr("shinyBits")) and layout.intOr("shinyBitsMask")) != 0,
            ivs = List(6) { 0 },
            evs = List(6) { dbU8(raw, off + 0x20 + it) },
            nature = ((dbU8(raw, off + 0x27) shr 2) and 0x1F),
            stats = List(6) { dbU16(raw, off + 0x40 + 2 * it) },
        )
    }

    private fun decodeEliteReduxMon(raw: ByteArray, off: Int): DaisyMon? {
        val w08 = dbU32(raw, off + 0x08)
        val w0c = dbU32(raw, off + 0x0C)
        val w10 = dbU32(raw, off + 0x10)
        val w14 = dbU32(raw, off + 0x14)
        val species = (w10 and 0xFFFF).toInt()
        if (species == 0) return null
        val speedDown = (dbU8(raw, off + 0x32) and 0x20) != 0
        return DaisyMon(
            species = species,
            level = dbU8(raw, off + 0x3C),
            hp = dbU16(raw, off + 0x3E), maxHp = dbU16(raw, off + 0x40),
            status = dbU32(raw, off + 0x38),
            moves = intArrayOf(
                (w08 and 0x7FF).toInt(), (w0c and 0x7FF).toInt(),
                ((w0c shr 11) and 0x7FF).toInt(), ((w10 shr 16) and 0x7FF).toInt(),
            ),
            pp = IntArray(4) { dbU8(raw, off + 0x34 + it) },
            exp = (w08 shr 11) and 0x1FFFFF,
            heldItem = (w14 and 0x3FF).toInt(),
            nickname = nickname(raw, off),
            shiny = cfgShinyBelow > 0 && layout.intOr("shinyBits", -1) >= 0 &&
                (dbU8(raw, off + layout.intOr("shinyBits")) and layout.intOr("shinyBitsMask")) != 0,
            ivs = List(6) { if (it == 3 && speedDown) 0 else 31 },
            evs = List(6) { dbU8(raw, off + 0x18 + it) },
            nature = ((w14 shr 10) and 0x1F).toInt(),
            stats = List(6) { dbU16(raw, off + 0x40 + 2 * it) },
        )
    }

    fun readParty(): List<DaisyMon> {
        val countAddr = cfg.longOr("playerPartyCount")
        val count = dbU8(rd(countAddr, 1), 0).coerceAtMost(6)
        if (count <= 0) return emptyList()
        val raw = rd(cfg.longOr("playerParty"), count * monStride) ?: return emptyList()
        return (0 until count).mapNotNull { decodePartyMon(raw, it * monStride) }
    }

    // ---- バトル ----
    fun decodeBattleMon(raw: ByteArray, off: Int): DaisyBattleMon? {
        val bl = battleLayout
        val size = bl.intOr("size", 88)
        if (raw.size < off + size) return null
        val species = dbU16(raw, off + bl.intOr("species", 0)) and bl.intOr("speciesMask", 0xFFFF)
        if (species == 0) return null
        val pidShiny = if (layout.intOr("shinyBits", -1) < 0) cfgShinyBelow else 0
        val personality = bl.intOr("personality", -1)
        val otIdOff = bl.intOr("otId", -1)
        return DaisyBattleMon(
            species = species,
            level = dbU8(raw, off + bl.intOr("level", 0x2A)),
            hp = dbU16(raw, off + bl.intOr("hp", 0x28)),
            maxHp = dbU16(raw, off + bl.intOr("maxHp", 0x2C)),
            status1 = dbU32(raw, off + bl.intOr("status1", 0x4C)),
            moves = IntArray(4) { dbU16(raw, off + bl.intOr("moves", 0x0C) + it * 2) },
            pp = IntArray(4) { dbU8(raw, off + bl.intOr("pp", 0x24) + it) },
            type1 = dbU8(raw, off + bl.intOr("type1", 0x21)),
            type2 = dbU8(raw, off + bl.intOr("type2", 0x22)),
            item = dbU16(raw, off + bl.intOr("item", 0x2E)),
            stats = IntArray(5) { dbU16(raw, off + bl.intOr("stats", 0x02) + it * 2) },
            statStages = IntArray(7) { dbU8(raw, off + bl.intOr("statStages", 0x18) + 1 + it) },
            ability = if (bl.optBoolean("abilityU16", false)) dbU16(raw, off + bl.intOr("ability", 0x20))
                else dbU8(raw, off + bl.intOr("ability", 0x20)),
            shiny = pidShiny > 0 && personality >= 0 && otIdOff >= 0 &&
                shinyValue(dbU32(raw, off + personality), dbU32(raw, off + otIdOff)) < pidShiny,
        )
    }

    // ---- バッグ ----
    private fun bagKey16(): Int {
        val off = cfg.intOr("encryptionKeyOff", -1)
        if (off < 0) return 0
        val sb2 = saveBlock2()
        return if (inEwram(sb2)) (dbU32(rd(sb2 + off, 4), 0) and 0xFFFF).toInt() else 0
    }

    fun readBag(): List<DaisyItem> {
        cfg.optJSONObject("bag4")?.let { return readBag4(it) ?: emptyList() }
        cfg.optJSONObject("bag3")?.let { return readBag3(it) }
        cfg.optJSONObject("itemFlagsBag")?.let { return readItemFlagsBag(it) }
        val key = bagKey16()
        cfg.optJSONObject("packedBag")?.let { return readPackedBag(it, key) }
        return readVanillaBag(key)
    }

    private fun readVanillaBag(key: Int): List<DaisyItem> {
        val pocketCount = cfg.intOr("bagPocketCount", 5)
        val pocketsRaw = rd(cfg.longOr("bagPockets"), pocketCount * 8) ?: return emptyList()
        val order = cfg.optJSONArray("bagPocketOrder").intList()
        val out = mutableListOf<DaisyItem>()
        for (p in 0 until pocketCount) {
            val slotsPtr = dbU32(pocketsRaw, p * 8)
            val capacity = dbU8(pocketsRaw, p * 8 + 4)
            if (!inEwram(slotsPtr) || capacity == 0) continue
            val readSlots = min(capacity, 255)
            val raw = rd(slotsPtr, readSlots * 4) ?: continue
            val pocket = order.getOrElse(p) { DaisyPockets.ITEMS }
            var i = 0
            while (i < readSlots && out.size < 300) {
                val id = dbU16(raw, i * 4)
                if (id != 0) out.add(DaisyItem(id, dbU16(raw, i * 4 + 2) xor key, pocket))
                i++
            }
        }
        return out
    }

    private fun readItemFlagsBag(b: JSONObject): List<DaisyItem> {
        val sb1 = saveBlock1()
        if (!inEwram(sb1)) return emptyList()
        val count = b.intOr("count")
        val raw = rd(sb1 + b.longOr("off"), (count + 7) / 8) ?: return emptyList()
        val pockets = b.optJSONObject("pockets")
        val out = mutableListOf<DaisyItem>()
        for (id in 1 until count) {
            if ((dbU8(raw, id / 8) shr (id % 8)) and 1 != 0) {
                val pocket = pockets?.intOr(id.toString(), DaisyPockets.ITEMS) ?: DaisyPockets.ITEMS
                out.add(DaisyItem(id, 1, pocket))
                if (out.size >= 300) break
            }
        }
        return out
    }

    private fun readPackedBag(b: JSONObject, key: Int): List<DaisyItem> {
        val stride = b.intOr("stride", 8)
        val pocketCount = cfg.intOr("bagPocketCount", 5)
        val pocketsRaw = rd(cfg.longOr("bagPockets"), pocketCount * stride) ?: return emptyList()
        val order = cfg.optJSONArray("bagPocketOrder").intList()
        val flagItems = b.optJSONArray("flagItems").intList()
        val itemPockets = b.optJSONObject("itemPockets")
        val out = mutableListOf<DaisyItem>()
        for (p in 0 until pocketCount) {
            val slotsPtr = dbU32(pocketsRaw, p * stride)
            val capacity = dbU16(pocketsRaw, p * stride + 4)
            if (!inEwram(slotsPtr) || capacity == 0) continue
            val pocket = order.getOrElse(p) { DaisyPockets.ITEMS }
            if (p == b.intOr("flagPocket", -1)) {
                val n = min(capacity, flagItems.size)
                val raw = rd(slotsPtr, (n + 7) / 8) ?: continue
                for (i in 0 until n) {
                    if ((dbU8(raw, i / 8) shr (i % 8)) and 1 != 0 && out.size < 300) {
                        out.add(DaisyItem(flagItems[i], 1, pocket))
                    }
                }
                continue
            }
            val readSlots = min(capacity, 255)
            val raw = rd(slotsPtr, readSlots * 4) ?: continue
            for (i in 0 until readSlots) {
                val id = dbU16(raw, i * 4)
                if (id == 0 || out.size >= 300) continue
                val ip = itemPockets?.intOr(id.toString(), pocket) ?: pocket
                if (ip != pocket) continue
                out.add(DaisyItem(id, dbU16(raw, i * 4 + 2) xor key, pocket))
            }
        }
        return out
    }

    private fun readBag3(b: JSONObject): List<DaisyItem> {
        val sb1 = saveBlock1(); val sb2 = saveBlock2()
        if (!inEwram(sb1) || !inEwram(sb2)) return emptyList()
        val key = if (cfg.intOr("encryptionKeyOff", -1) < 0) 0 else dbU32(rd(sb2 + cfg.intOr("encryptionKeyOff"), 4), 0).toInt()
        val off = b.longOr("off"); val splitAt = b.intOr("splitAt"); val tailOff = b.longOr("tailOff")
        val head = rd(sb1 + off, splitAt) ?: return emptyList()
        val tailLen = (b.intOr("keyItemsBit") + 11 * 256) / 8 + 8 - splitAt
        val tail = rd(sb1 + tailOff + splitAt, tailLen) ?: ByteArray(0)
        fun byte(o: Int): Int = if (o < splitAt) dbU8(head, o) else dbU8(tail, o - splitAt)
        fun bits(pos: Int, n: Int): Int {
            var v = 0L
            for (k in 0 until 5) v = v or (byte((pos ushr 3) + k).toLong() shl (8 * k))
            return ((v ushr (pos and 7)) and ((1L shl n) - 1)).toInt()
        }
        if (byte(0) != 'B'.code || byte(1) != 'A'.code || byte(2) != 'G'.code || byte(3) != '3'.code) return emptyList()
        val bagSlots = byte(0xC) or (byte(0xD) shl 8)
        val bagKeys = byte(0xE) or (byte(0xF) shl 8)
        val pockets = b.optJSONObject("pockets")
        val out = mutableListOf<DaisyItem>()
        for (i in 0 until min(bagSlots, 300)) {
            val v = bits(0x80 + 25 * i, 25)
            val id = v and 0x7FF
            if (id != 0) out.add(DaisyItem(id, ((v ushr 11) xor key) and 0x3FFF,
                pockets?.intOr(id.toString(), DaisyPockets.ITEMS) ?: DaisyPockets.ITEMS))
        }
        for (i in 0 until min(bagKeys, 256)) {
            val id = bits(b.intOr("keyItemsBit") + 11 * i, 11)
            if (id != 0) out.add(DaisyItem(id, 1, DaisyPockets.KEY_ITEMS))
        }
        return out
    }

    private fun readBag4(b: JSONObject): List<DaisyItem>? {
        val sb1 = saveBlock1(); val sb2 = saveBlock2()
        if (!inEwram(sb1) || !inEwram(sb2)) return null
        val key = (dbU32(rd(sb2 + cfg.intOr("encryptionKeyOff"), 4), 0) and 0x3FFF).toInt()
        val off = b.longOr("off"); val midOff = b.longOr("midOff"); val tailOff = b.longOr("tailOff")
        val head = rd(sb1 + off, 0xC08) ?: return null
        val mid = rd(sb1 + midOff, 0x4D8) ?: ByteArray(0)
        val tail = rd(sb1 + tailOff + 0x4D8, 0x400) ?: ByteArray(0)
        fun byte(o: Int): Int = when {
            o < 0xC08 -> dbU8(head, o)
            o - 0xC08 < 0x4D8 -> dbU8(mid, o - 0xC08)
            else -> dbU8(tail, o - 0xC08 - 0x4D8)
        }
        fun u16(o: Int) = byte(o) or (byte(o + 1) shl 8)
        if (byte(0) != 'B'.code || byte(1) != 'A'.code || byte(2) != 'G'.code || byte(3) != '4'.code || byte(4) != 4) return null
        val bag = byte(5)
        if (bag > 2) return null
        val lists = rd(b.longOr("lists"), 11 * 4) ?: return null
        val counts = rd(b.longOr("counts"), 11 * 2) ?: return null
        fun itemAt(list: Int, index: Int): Int {
            if (index >= dbU16(counts, 2 * list)) return 0
            return dbU16(rd(dbU32(lists, 4 * list) + 2L * index, 2), 0)
        }
        val pockets = b.optJSONObject("pockets")
        val out = mutableListOf<DaisyItem>()
        var n = if (bag == 0) 0 else u16(0x10 + 2 * (10 * bag - 1))
        for (p in 0 until 10) {
            val end = u16(0x10 + 2 * (10 * bag + p))
            while (n < end && n < 0x5BC && out.size < 300) {
                val bit = 0x300 * 8 + 22 * n
                var v = 0L
                for (k in 0 until 4) v = v or (byte((bit ushr 3) + k).toLong() shl (8 * k))
                val e = ((v ushr (bit and 7)) and 0x3FFFFF).toInt()
                val id = itemAt(p, e and 0xFF)
                if (id != 0) out.add(DaisyItem(id, ((e ushr 8) xor key) and 0x3FFF,
                    pockets?.intOr(id.toString(), DaisyPockets.ITEMS) ?: DaisyPockets.ITEMS))
                n++
            }
        }
        for (j in 0 until min(byte(8 + bag), 128)) {
            val id = itemAt(10, byte(0x100 + 128 * bag + j) and 0x7F)
            if (id != 0) out.add(DaisyItem(id, 1, DaisyPockets.KEY_ITEMS))
        }
        return out
    }

    // ---- お金・場所 ----
    fun readMoney(): Long {
        val sb1 = saveBlock1()
        if (!inEwram(sb1)) return 0
        val v = dbU32(rd(sb1 + cfg.intOr("moneyOff"), 4), 0)
        val key = encryptionKey()
        return (v xor key) and 0xFFFFFFFFL
    }

    fun readLocation(): IntArray {
        val sb1 = saveBlock1()
        if (!inEwram(sb1)) return intArrayOf(0, 0, 0, 0)
        val b = rd(sb1 + cfg.intOr("saveBlock1PosOff"), 6) ?: return intArrayOf(0, 0, 0, 0)
        return intArrayOf(dbU16(b, 0), dbU16(b, 2), dbU8(b, 4), dbU8(b, 5))
    }

    fun readMapSectionId(mapGroup: Int): Int {
        val mh = cfg.longOr("mapHeader")
        if (mh == 0L) return 0
        val b = rd(mh + 0x14, 2) ?: return 0
        val id = if (cfg.optBoolean("mapSecWide", false)) dbU16(b, 0) else dbU8(b, 0)
        val alt = cfg.optJSONArray("altMapSecGroups")
        if (alt != null) for (i in 0 until alt.length()) if (alt.optInt(i) == mapGroup) return 0x100 + id
        return id
    }

    // ---- 図鑑 ----
    fun readDex(): Triple<Set<Int>, Set<Int>, Int> {
        val dex = cfg.optJSONObject("pokedex") ?: return Triple(emptySet(), emptySet(), 0)
        val total = dex.intOr("nationalCount", 0).coerceIn(0, DAISY_MAX_DEX_COUNT)
        val f = dex.optJSONObject("flags") ?: return Triple(emptySet(), emptySet(), total)
        val sb1 = saveBlock1(); val sb2 = saveBlock2()
        val base = when (f.optString("block")) {
            "DexFlagBlock.SAVE_BLOCK_1" -> sb1
            "DexFlagBlock.FIXED" -> 0L
            else -> sb2
        }
        val bytes = f.intOr("bytes", 52)
        val firstBit = f.intOr("firstBit", 1)
        val seenLevels = f.optBoolean("seenLevels", false)
        val caughtFromLevel = f.optBoolean("caughtFromLevel", false)
        val seenBits = rd(base + f.longOr("seen"), if (seenLevels) bytes * 4 else bytes) ?: ByteArray(0)
        val caughtBits: ByteArray = when {
            caughtFromLevel -> ByteArray(0)
            f.optJSONArray("caughtRegions") == null || f.optJSONArray("caughtRegions")!!.length() == 0 ->
                rd(base + f.longOr("caught"), bytes) ?: ByteArray(0)
            else -> {
                var acc: ByteArray? = null
                val regions = f.optJSONArray("caughtRegions")!!
                for (i in 0 until regions.length()) {
                    val part = rd(base + regions.optLong(i), bytes) ?: continue
                    if (acc == null) acc = part.copyOf()
                    else for (j in acc.indices) if (j < part.size) acc[j] = (acc[j].toInt() or part[j].toInt()).toByte()
                }
                acc ?: ByteArray(0)
            }
        }
        val copies = mutableListOf<ByteArray>()
        f.optJSONArray("seenCopies")?.let { arr ->
            for (i in 0 until arr.length()) rd(sb1 + arr.optLong(i), bytes)?.let { copies.add(it) }
        }
        fun bit(arr: ByteArray, n: Int, isCaughtArr: Boolean): Boolean {
            val idx = n - firstBit
            if (seenLevels && (!isCaughtArr || caughtFromLevel)) {
                val w = idx / 8
                if (idx < 0 || w * 4 + 3 >= arr.size) return false
                val least = if (isCaughtArr) 2L else 1L
                return ((dbU32(arr, w * 4) ushr (3 * (idx % 8))) and 7L) >= least
            }
            return idx >= 0 && idx / 8 < arr.size && ((dbU8(arr, idx / 8) shr (idx % 8)) and 1) != 0
        }
        val bySpecies = f.optBoolean("bySpecies", false)
        val seenOrCaught = f.optBoolean("seenOrCaught", false)
        val seen = mutableSetOf<Int>(); val caught = mutableSetOf<Int>()
        for (n in 1..total) {
            val i = if (bySpecies) speciesForNational(dex, n).takeIf { it > 0 } ?: continue else n
            val c = if (caughtFromLevel) bit(seenBits, i, true) else bit(caughtBits, i, false)
            val s = bit(seenBits, i, false) || (seenOrCaught && c)
            if (copies.isEmpty()) {
                if (s) seen.add(n)
                if (c) caught.add(n)
            } else if (s && copies.all { bit(it, i, false) }) {
                seen.add(n)
                if (c) caught.add(n)
            }
        }
        return Triple(seen, caught, total)
    }

    private fun speciesForNational(dex: JSONObject, national: Int): Int {
        val table = dex.longOr("nationalToSpecies")
        if (table == 0L) return national
        return dbU16(rd(table + (national - 1) * 2L, 2), 0)
    }

    // ---- ボックス ----
    private fun baseStats(species: Int): IntArray? {
        val dex = cfg.optJSONObject("pokedex") ?: return null
        val info = dex.longOr("speciesInfo")
        if (info == 0L) return null
        val bs = dex.optJSONObject("baseStats") ?: return null
        val stride = bs.intOr("stride", 28)
        val raw = rd(info + species.toLong() * stride, 12) ?: return null
        return IntArray(6) {
            if (bs.optBoolean("statsU16", false)) dbU16(raw, it * 2) else dbU8(raw, it)
        }
    }

    private fun growthRate(species: Int): Int? {
        val dex = cfg.optJSONObject("pokedex") ?: return null
        val info = dex.longOr("speciesInfo")
        val bs = dex.optJSONObject("baseStats")
        if (info != 0L && bs != null && !bs.optBoolean("statsU16", false)) {
            val stride = bs.intOr("stride", 28)
            val off = bs.intOr("eggGroupsOff", 0x14) - 1
            rd(info + species.toLong() * stride + off, 1)?.let { return dbU8(it, 0) }
        }
        val rates = expData?.optJSONArray("growthRates")
        return if (rates != null && species in 0 until rates.length()) rates.optInt(species) else null
    }

    private fun expTables(): List<List<Int>>? {
        val arr = expData?.optJSONArray("expTables") ?: return null
        return (0 until arr.length()).map { i ->
            val row = arr.optJSONArray(i) ?: return null
            (0 until row.length()).map { row.optInt(it) }
        }
    }

    private fun boxLevel(tables: List<List<Int>>?, rate: Int?, exp: Long): Int {
        if (tables == null || rate == null || rate !in tables.indices) return 0
        val table = tables[rate]
        var lv = 0
        for (l in 1..100) if (exp >= table[l]) lv = l
        return lv
    }

    private fun gen3Stats(species: Int, base: IntArray, ivs: List<Int>, evs: List<Int>, nature: Int, level: Int): List<Int> =
        List(6) { s ->
            val n = (2 * base[s] + ivs[s] + evs[s] / 4) * level / 100
            if (s == 0) {
                if (species == 292) 1 else n + level + 10
            } else {
                val v = n + 5
                val idx = s - 1
                when {
                    DaisyNatures.raises(nature) == idx -> v * 110 / 100
                    DaisyNatures.lowers(nature) == idx -> v * 90 / 100
                    else -> v
                }
            }
        }

    private fun decodeBoxMon(raw: ByteArray, off: Int, format: String, tables: List<List<Int>>?, movePp: (Int) -> Int?): DaisyMon? {
        val dec: Gen3SubData = when (format) {
            "PLAIN" -> plainSubstructs(raw, off) ?: return null
            "CFRU" -> cfruSubstructs(raw, off, movePp) ?: return null
            else -> decryptSubstructs(raw, off, layout.optBoolean("monomythKey", false)) ?: return null
        }
        if (dec.species == 0) return null
        val egg = ((dec.ivWord shr 30) and 1L) == 1L ||
            (format != "CFRU" && !layout.optBoolean("eggInIvWord", false) &&
                (dbU8(raw, off + layout.intOr("flags", 0x13)) and layout.intOr("eggMask", 0x04)) != 0)
        val rate = growthRate(dec.species)
        val level = boxLevel(tables, rate, dec.exp)
        val ivs = List(6) { ((dec.ivWord shr (5 * it)) and 0x1F).toInt() }
        val nature = (dbU32(raw, off) % 25).toInt()
        val base = baseStats(dec.species)
        val stats = base?.let { gen3Stats(dec.species, it, ivs, dec.evs, nature, if (egg) 5 else level) }
        val shiny = cfgShinyBelow > 0 &&
            (shinyValue(dbU32(raw, off), dbU32(raw, off + 4)) < cfgShinyBelow) !=
            (format == "PLAIN" && layout.intOr("shinyModifier", 0) > 0 &&
                (dbU8(raw, off + layout.intOr("shinyModifier")) and 0x40) != 0)
        return masked(DaisyMon(
            species = dec.species, level = level,
            hp = stats?.get(0) ?: 0, maxHp = stats?.get(0) ?: 0, status = 0,
            moves = dec.moves, pp = dec.pp, exp = dec.exp, heldItem = dec.heldItem,
            nickname = nickname(raw, off), shiny = shiny, isEgg = egg,
            ivs = ivs, evs = dec.evs, nature = nature, stats = stats,
            abilityNum = ((dec.ivWord shr 31) and 1L).toInt(),
        ))
    }

    fun readBoxes(): Pair<List<DaisyBox>, Int>? {
        val ptr = cfg.longOr("pokemonStoragePtr")
        if (ptr == 0L) return null
        val ps = cfg.optJSONObject("pcStorage") ?: return null
        // daisy.json は外部データなので、件数系の値は実在の範囲へ寄せてから使う
        // (配布分の実測: boxes は最大25、recordSize は最大80)。
        // 寄せないと巨大な値で確保とデコードが UI スレッドで際限なく大きくなる。
        val boxes = ps.intOr("boxes", 14).coerceIn(1, 64)
        val rec = ps.intOr("recordSize", 80).coerceIn(1, 256)
        val format = ps.optString("format", "ENCRYPTED")
        val cfru = ps.optJSONObject("cfru")
        val at = if (ps.optBoolean("direct", false)) ptr else dbU32(rd(ptr, 4), 0)
        if (!inEwram(at)) return null
        if (cfru != null && at != cfru.longOr("storage")) return null
        val boxSlots = 30
        val boxBytes = boxSlots * rec
        val structSize = if (cfru != null) 0x83C2 + 14 else 4 + boxes * boxBytes + boxes * 9 + boxes
        val raw = ByteArray(structSize + (cfru?.optJSONArray("extraBoxes")?.length() ?: 0) * boxBytes)
        fun readInto(addr: Long, off: Int, len: Int) {
            var o = 0
            while (o < len) {
                val n = min(4096, len - o)
                val part = rd(addr + o, n) ?: return
                part.copyInto(raw, off + o, 0, min(n, part.size))
                o += n
            }
        }
        readInto(at, 0, structSize)
        val tables = expTables()
        val movePp: (Int) -> Int? = { move ->
            cfru?.let {
                runCatching { dbU8(rd(it.longOr("movesTable") + 12L * move + 4, 1), 0) }.getOrNull()
            }
        }
        cfru?.optJSONArray("extraBoxes")?.let { arr ->
            for (i in 0 until arr.length()) readInto(arr.optLong(i), structSize + i * boxBytes, boxBytes)
        }
        val inPlace = 19
        fun slot(b: Int, s: Int): Int = when {
            cfru == null || b < inPlace -> 4 + (b * boxSlots + s) * rec
            else -> structSize + ((b - inPlace) * boxSlots + s) * rec
        }
        val namesOff = 4 + boxes * boxBytes
        fun nameOff(b: Int): Int = when {
            cfru == null -> namesOff + b * 9
            b < 14 -> 0x8344 + b * 9
            else -> 0x8344 - (b - 14 + 1) * 9
        }
        val jp = romLanguage == 'J'
        val out = List(boxes) { b ->
            DaisyBox(
                name = DaisyGen3Text.decode(raw, nameOff(b), 9, jp, romLanguage).trim(),
                mons = List(boxSlots) { s -> decodeBoxMon(raw, slot(b, s), format, tables, movePp) },
            )
        }
        val current = dbU8(raw, 0).coerceIn(0, boxes - 1)
        return out to current
    }

    /** ボックス整理（書き込み側）用: readBoxes と同じ引数で1体をデコードする。 */
    fun decodeBoxMonAt(raw: ByteArray, off: Int): DaisyMon? {
        val ps = cfg.optJSONObject("pcStorage") ?: return null
        val format = ps.optString("format", "ENCRYPTED")
        val cfru = ps.optJSONObject("cfru")
        val movePp: (Int) -> Int? = { move ->
            cfru?.let {
                runCatching { dbU8(rd(it.longOr("movesTable") + 12L * move + 4, 1), 0) }.getOrNull()
            }
        }
        return decodeBoxMon(raw, off, format, expTables(), movePp)
    }

    /** ボックス整理（書き込み側）用: 種族IDから全国図鑑番号（無ければ 0）。 */
    fun nationalOfSpecies(species: Int): Int {
        val dex = cfg.optJSONObject("pokedex") ?: return 0
        val count = dex.intOr("nationalCount", 0).coerceIn(0, DAISY_MAX_DEX_COUNT)
        for (n in 1..count) if (speciesForNational(dex, n) == species) return n
        return 0
    }

    // ---- GUIDE の進行とボスの手持ち（原本 GuideRom.kt の移植） ----

    /** 原本 readSaveProgress の移植。ガイド表が無い／セーブブロックが範囲外なら null。 */
    fun guideProgress(): DaisyProgress? {
        val t = cfg.optJSONObject("guideTables") ?: return null
        val sb1 = saveBlock1()
        if (sb1 !in 0x02000000L until 0x04000000L) return null
        fun bankList(key: String, bytesPer: (Int) -> Int): List<Pair<DaisySaveBank, ByteArray>> {
            val arr = t.optJSONArray(key) ?: return emptyList()
            return (0 until arr.length()).mapNotNull { i ->
                val b = arr.optJSONObject(i) ?: return@mapNotNull null
                val bank = DaisySaveBank(b.intOr("firstId", 0), b.longOr("sb1Off", 0), b.intOr("count", 0))
                bank to (rd(sb1 + bank.sb1Off, bytesPer(bank.count)) ?: ByteArray(0))
            }
        }
        val flagBanks = bankList("flagBanks") { (it + 7) / 8 }
        val varBanks = bankList("varBanks") { it * 2 }.toMutableList()
        t.optJSONObject("nightWild")?.let { nw ->
            val hour = rd(nw.longOr("hourAddr", 0), 1) ?: ByteArray(0)
            varBanks += DaisySaveBank(DAISY_GBA_VAR_HOUR, 0, 1) to
                byteArrayOf(if (hour.isNotEmpty()) hour[0] else -1, 0)
        }
        if (t.optBoolean("trainerIdVar", false)) {
            varBanks += DaisySaveBank(DAISY_GBA_VAR_TRAINER_ID, 0, 2) to (rd(saveBlock2() + 0xA, 4) ?: ByteArray(0))
        }
        return DaisyProgress(
            rd(sb1 + t.intOr("sb1FlagsOff", 0xEE0), t.intOr("flagBytes", 0x120)) ?: ByteArray(0),
            rd(sb1 + t.intOr("sb1VarsOff", 0x1000), t.intOr("varCount", 0x100) * 2) ?: ByteArray(0),
            flagBanks, varBanks,
        )
    }

    /** 原本 GuideRomSource.party の移植（CreateNPCTrainerParty の組み立てどおり）。 */
    fun guideParty(id: Int): List<DaisyGuideMon>? {
        val t = cfg.optJSONObject("guideTables") ?: return null
        return runCatching {
            val local = (id and 0xFFFF).toLong()
            val stride = t.intOr("trainerStride", 40)
            val partyOff = t.intOr("trainerPartyOff", 0x24)
            val altArr = t.optJSONArray("altTrainers")
            val alt = if (altArr != null && (id shr 16) - 1 in 0 until altArr.length())
                altArr.optLong((id shr 16) - 1, 0) else 0L
            var rec = if (alt != 0L) rd(alt + local * stride, stride) ?: ByteArray(0) else ByteArray(0)
            if (rec.size < stride || (dbU8(rec, 0) == 0 && dbU32(rec, partyOff) == 0L)) {
                rec = rd(t.longOr("trainers", 0) + local * stride, stride) ?: ByteArray(0)
            }
            if (rec.size < stride) return@runCatching emptyList()
            val flags = dbU8(rec, 0)
            val sizeByte = dbU8(rec, t.intOr("trainerSizeOff", 0x20))
            val hardOff = t.intOr("trainerHardPartyOff", -1)
            val hard = hardOff >= 0 && (id shr 16) == 1
            val size = when {
                hardOff < 0 -> sizeByte
                hard -> sizeByte shr 4
                else -> sizeByte and 0x0F
            }
            val ptr = dbU32(rec, if (hard) hardOff else partyOff)
            if (size !in 1..6 || ptr !in 0x08000000L until 0x0A000000L) return@runCatching emptyList<DaisyGuideMon>()
            t.optJSONObject("trainerMon")?.let { m ->
                val mStride = m.intOr("stride", 0)
                val raw = rd(ptr, size * mStride) ?: ByteArray(0)
                return@runCatching (0 until size).map { i ->
                    val o = i * mStride
                    val species = dbU16(raw, o + m.intOr("speciesOff", 4))
                    val level = dbU8(raw, o + m.intOr("levelOff", 2))
                    DaisyGuideMon(
                        nationalOfSpecies(species).takeIf { it > 0 } ?: species,
                        level,
                        dbU16(raw, o + m.intOr("itemOff", 6)),
                        (0 until 4).map { dbU16(raw, o + m.intOr("movesOff", 8) + 2 * it) }.filter { it != 0 }
                            .ifEmpty { guideDefaultMoves(t, species, level) },
                    )
                }
            }
            val custom = flags and 0x2 != 0
            val hasItem = flags and 0x1 != 0
            val strides = t.optJSONArray("trainerMonStrides")
            val mStride = if (strides != null && (flags and 3) < strides.length() && strides.optInt(flags and 3, 0) > 0)
                strides.optInt(flags and 3) else if (custom) 16 else 8
            val raw = rd(ptr, size * mStride) ?: ByteArray(0)
            val header = t.intOr("trainerMonHeader", 0)
            (0 until size).map { i ->
                val o = i * mStride + header
                val species = dbU16(raw, o + 4)
                val level = dbU8(raw, o + 2)
                val movesOff = if (hasItem) o + 8 else o + 6
                DaisyGuideMon(
                    nationalOfSpecies(species).takeIf { it > 0 } ?: species,
                    level,
                    if (hasItem) dbU16(raw, o + 6) else 0,
                    if (custom) (0 until 4).map { dbU16(raw, movesOff + 2 * it) }.filter { it != 0 }
                    else guideDefaultMoves(t, species, level),
                )
            }
        }.getOrNull()
    }

    /** 原本 GuideRomSource.defaultMoves の移植（レベルアップ習得技、上位4つ・重複なし）。 */
    private fun guideDefaultMoves(t: JSONObject, species: Int, level: Int): List<Int> {
        val learnsets = t.longOr("learnsets", 0)
        if (learnsets == 0L) return emptyList()
        val ptrBytes = rd(learnsets + species.toLong() * t.intOr("learnsetStride", 4), 4) ?: return emptyList()
        val ptr = dbU32(ptrBytes, 0)
        if (ptr !in 0x08000000L until 0x0A000000L) return emptyList()
        val moves = ArrayDeque<Int>()
        fun learn(move: Int) {
            if (move in moves) return
            if (moves.size == 4) moves.removeFirst()
            moves.addLast(move)
        }
        if (t.optBoolean("learnsetPairs", false)) {
            val raw = rd(ptr, 4 * 64) ?: return emptyList()
            var o = 0
            while (o + 3 < raw.size) {
                val move = dbU16(raw, o)
                if (move == 0xFFFF || dbU16(raw, o + 2) > level) break
                learn(move)
                o += 4
            }
            return moves.toList()
        }
        if (t.optBoolean("learnsetCfru", false)) {
            val raw = rd(ptr, 3 * 64) ?: return emptyList()
            var o = 0
            while (o + 2 < raw.size) {
                val lv = dbU8(raw, o + 2)
                if (lv == 0xFF || lv > level) break
                learn(dbU16(raw, o))
                o += 3
            }
            return moves.toList()
        }
        val raw = rd(ptr, 2 * 64) ?: return emptyList()
        var o = 0
        while (o + 1 < raw.size) {
            val v = dbU16(raw, o); o += 2
            if (v == 0xFFFF) break
            if (v shr 9 > level) break
            learn(v and 0x1FF)
        }
        return moves.toList()
    }

    // ---- 野生エンカウント（GUIDE） ----
    fun readEncounters(mapGroup: Int, mapNum: Int): List<DaisyEncounter> {
        val guide = cfg.optJSONObject("guideTables") ?: return emptyList()
        val headersAddr = guide.longOr("wildHeaders")
        if (headersAddr == 0L) return emptyList()
        val wl = guide.optJSONObject("wildLayout")
        val stride = wl?.intOr("stride", 20) ?: 20
        val landSlot = wl?.intOr("land", 0) ?: 0
        val waterSlot = wl?.intOr("water", 1) ?: 1
        val rockSlot = wl?.intOr("rockSmash", 2) ?: 2
        val fishSlot = wl?.intOr("fishing", 3) ?: 3
        // ヘッダ列を走査（最大 512 件、0xFF 終端）
        val raw = rd(headersAddr, stride * 512) ?: return emptyList()
        var headerOff = -1
        var idx = 0
        while (idx < 512) {
            val o = idx * stride
            val g = dbU8(raw, o)
            if (g == 0xFF) break
            if (g == mapGroup && dbU8(raw, o + 1) == mapNum) { headerOff = o; break }
            idx++
        }
        if (headerOff < 0) return emptyList()
        val out = mutableListOf<DaisyEncounter>()
        fun table(ptrOff: Int, slots: Int, rates: IntArray, method: String) {
            val ptr = dbU32(raw, headerOff + 4 + ptrOff * 4)
            if (ptr == 0L) return
            val t = rd(ptr, 4 + slots * 4) ?: return
            for (i in 0 until slots) {
                val minLv = dbU8(t, 4 + i * 4)
                val maxLv = dbU8(t, 4 + i * 4 + 1)
                val species = dbU16(t, 4 + i * 4 + 2)
                if (species != 0) out.add(DaisyEncounter(species, minLv, maxLv, rates.getOrElse(i) { 0 }, method))
            }
        }
        table(landSlot, 12, intArrayOf(20, 20, 10, 10, 10, 10, 5, 5, 4, 4, 1, 1), "land")
        table(waterSlot, 5, intArrayOf(60, 30, 5, 4, 1), "water")
        table(rockSlot, 5, intArrayOf(60, 30, 5, 4, 1), "rock")
        table(fishSlot, 10, intArrayOf(70, 30, 60, 20, 20, 40, 40, 15, 4, 1), "fish")
        return out
    }

    // ---- トレーナーカード（基本項目） ----
    fun readTrainerName(): String {
        val sb2 = saveBlock2()
        if (!inEwram(sb2)) return ""
        val raw = rd(sb2, 8) ?: return ""
        return DaisyGen3Text.decode(raw, 0, 8, romLanguage == 'J', romLanguage).trim()
    }

    fun readTrainerId(): Int {
        val sb2 = saveBlock2()
        if (!inEwram(sb2)) return 0
        return dbU16(rd(sb2 + 0xA, 2), 0)
    }

    fun readPlaySeconds(): Long {
        val sb2 = saveBlock2()
        if (!inEwram(sb2)) return 0
        val raw = rd(sb2 + 0xE, 6) ?: return 0
        return dbU16(raw, 0) * 3600L + dbU8(raw, 2) * 60L + dbU8(raw, 3)
    }

    fun readBadgeCount(): Int {
        val card = cfg.optJSONObject("trainerCard") ?: return -1
        val badgeFlag = card.intOr("badgeFlag", -1)
        if (badgeFlag < 0) return -1
        val sb1 = saveBlock1()
        if (!inEwram(sb1)) return -1
        val flagsOff = card.intOr("flagsOff", 0)
        val flags = rd(sb1 + flagsOff, card.intOr("flagBytes", 300)) ?: return -1
        var n = 0
        for (i in 0 until 8) {
            val f = badgeFlag + i
            if ((dbU8(flags, f / 8) shr (f % 8)) and 1 != 0) n++
        }
        return n
    }

    // ---- トレーナーカード（全項目。原本 TrainerCard.readTrainerCard の移植） ----
    fun readTrainerCardFull(): DaisyCardFull? {
        val s = cfg.optJSONObject("trainerCard") ?: return null
        val sb1 = saveBlock1()
        val sb2 = saveBlock2()
        if (!inEwram(sb1) || !inEwram(sb2)) return null
        val key = encryptionKey()
        val statBytes = rd(sb1 + s.longOr("gameStatsOff"), 4 * 52) ?: return null
        fun stat(id: Int) = dbU32(statBytes, id * 4) xor key
        fun capped(id: Int, max: Long) = min(stat(id), max).toInt()
        val flags = rd(sb1 + s.longOr("flagsOff"), s.intOr("flagBytes", 0x12C)) ?: return null
        fun flag(n: Int) = (dbU8(flags, n / 8) shr (n % 8)) and 1 != 0
        fun variable(id: Int) = dbU16(rd(sb1 + s.longOr("varsOff") + (id - 0x4000) * 2L, 2), 0)

        // GetSetPokedexFlag(n, FLAG_GET_CAUGHT): 所持ビットと、全ての seen コピーの一致
        // （caughtOnly のゲームは所持ビットのみ。原本 TrainerCard.readCaught の移植）
        val df = s.optJSONObject("dexFlags") ?: return null
        val base = if (df.optString("block").contains("SAVE_BLOCK_1")) sb1 else sb2
        val dBytes = df.intOr("bytes", 0)
        val owned = rd(base + df.longOr("caught"), dBytes)
        val caughtOnly = s.optBoolean("caughtOnly", false)
        val seenArr: List<ByteArray?> = if (caughtOnly) emptyList() else
            listOf(rd(base + df.longOr("seen"), dBytes)) +
                (df.optJSONArray("seenCopies")?.longList() ?: emptyList()).map { rd(sb1 + it, dBytes) }
        val strayBit = s.optBoolean("regionalStrayBit", false) &&
            ((dbU8(rd(base + df.longOr("caught") + 0x1FFF, 1), 0) shr 7) and 1 != 0)
        fun caught(n: Int): Boolean {
            if (n == 0) return strayBit
            if (n !in 1..dBytes * 8) return false
            fun bit(b: ByteArray?) = (dbU8(b, (n - 1) / 8) shr ((n - 1) % 8)) and 1 != 0
            return bit(owned) && seenArr.all { bit(it) }
        }

        val regional: List<Int> = when (val r = s.opt("regionalDex")) {
            is JSONArray -> r.intList()
            is String -> cardTables?.optJSONArray(r)?.intList() ?: emptyList()
            else -> emptyList()
        }
        val nationalFlagOnly = s.optBoolean("nationalFlagOnly", false)
        val national = s.optBoolean("nationalAlways", false) ||
            (nationalFlagOnly && flag(s.intOr("nationalFlag"))) ||
            (!nationalFlagOnly &&
                dbU8(rd(sb2 + s.longOr("nationalMagicOff"), 1), 0) == s.intOr("nationalMagic") &&
                variable(s.intOr("nationalVar")) == s.intOr("nationalVarValue") && flag(s.intOr("nationalFlag")))
        val stray = if (s.optBoolean("regionalStrayBit", false) && caught(0)) 1 else 0
        val dexCount = if (national) (1..s.intOr("nationalCount", 386).coerceIn(0, DAISY_MAX_DEX_COUNT)).count { caught(it) }
            else regional.count { caught(it) } + stray

        // GAME_STAT_FIRST_HOF_PLAY_TIME は ENTERED_HOF が立って初めて数える。時キャップは 999:59:59
        var hof = if (stat(10) != 0L) stat(1).toInt() else 0
        if ((hof ushr 16) > 999) hof = (999 shl 16) or (59 shl 8) or 59
        // 地域図鑑コンプリート（原本 HasAllHoennMons: 末尾 allRegionalDrop 件を除き、skip 対象は所持扱い）
        val drop = s.intOr("allRegionalDrop", 2)
        val skip = s.optJSONArray("allRegionalSkip")?.intList()?.toSet() ?: emptySet()
        val allRegional = regional.take((regional.size - drop).coerceAtLeast(0))
            .all { it in skip || caught(it) } &&
            (!s.optBoolean("regionalStrayBit", false) || caught(0))
        var stars = (if (hof != 0) 1 else 0) + (if (allRegional) 1 else 0)
        var museumCount = -1
        val museumOff = s.longOr("museumWinnersOff", -1)
        if (museumOff >= 0) {
            val winners = rd(sb1 + museumOff, 5 * 32)
            museumCount = (0 until 5).count { dbU16(winners, it * 32 + 8) != 0 }
            if (museumCount == 5) stars++
        }
        val symFlag = s.intOr("frontierSymbolFlag", -1)
        val symbols = if (symFlag >= 0) (0 until 7).map { flag(symFlag + 2 * it) to flag(symFlag + 2 * it + 1) }
            else emptyList()
        val symbolsAll = symFlag >= 0 && symbols.all { it.first && it.second }
        if (symbolsAll) stars++
        val extraStar = s.intOr("extraStarFlag", -1)
        if (extraStar >= 0 && flag(extraStar)) stars++
        var frontierRecord: Boolean? = null
        val recOffs = s.optJSONArray("frontierRecordOffs")?.longList() ?: emptyList()
        if (recOffs.isNotEmpty()) {
            val first = recOffs.min()
            val rec = rd(sb2 + first, (recOffs.max() - first + 2).toInt())
            frontierRecord = recOffs.any { dbU16(rec, (it - first).toInt()) > 49 }
            if (frontierRecord) stars++
        }
        s.optJSONArray("allCaughtStar")?.intList()?.let { all -> if (all.all { caught(it) }) stars++ }
        var achievements: Pair<Int, Int>? = null
        val achOff = s.longOr("achievementBitsOff", -1)
        if (achOff >= 0) {
            val magicOff = s.longOr("achievementMagicOff", -1)
            if (magicOff < 0 || dbU16(rd(sb1 + magicOff, 2), 0) == 0xACE1) {
                val ids = s.optJSONArray("achievementIds")?.intList() ?: emptyList()
                if (ids.isNotEmpty()) {
                    val bits = rd(sb1 + achOff, (ids.max() / 8) + 1)
                    val cnt = ids.count { (dbU8(bits, it / 8) shr (it % 8)) and 1 != 0 }
                    val needed = s.intOr("achievementsNeeded", 80)
                    achievements = cnt to needed
                    if (cnt >= needed) stars++
                }
            }
        }
        val drawnFlags = s.optJSONArray("drawnStarFlags")?.intList()
        val drawn = drawnFlags?.let { f ->
            (if (stat(10) != 0L) 1 else 0) + f.count { flag(it) } + (if (symbolsAll) 1 else 0)
        } ?: stars

        val styleName = s.optString("style").substringAfterLast('.')
        val hoenn = styleName in setOf(
            "HOENN", "HOENN_DE", "HOENN_ES", "HOENN_FR", "HOENN_IT",
            "GLAZED", "IMPERIUM", "LEGACY", "LAZARUS", "SOULGOLD",
        )
        val linkLines = s.optBoolean("linkLines", true)
        val stickerVar = s.intOr("stickerVar", -1)
        val bpOff = s.longOr("frontierBpOff", -1)
        return DaisyCardFull(
            stars = stars,
            drawnStars = drawn,
            hofDebut = hof,
            enteredHof = stat(10),
            trades = capped(21, 0xFFFF),
            linkWins = capped(23, 9999),
            linkLosses = capped(24, 9999),
            pokeblocks = if (hoenn) capped(34, 0xFFFF) else 0,
            linkContests = if (hoenn) capped(35, 999) else 0,
            unionRoom = if (!hoenn && linkLines) capped(50, 0xFFFF) else 0,
            berryCrush = if (!hoenn && linkLines) capped(51, 0xFFFF) else 0,
            battlePoints = if (bpOff >= 0) dbU16(rd(sb2 + bpOff, 2), 0) else -1,
            stickers = if (stickerVar >= 0) (0 until 3).map { variable(stickerVar + it) } else emptyList(),
            museumPaintings = museumCount,
            frontierSymbols = symbols,
            frontierRecord = frontierRecord,
            achievements = achievements,
            dexCaughtShown = dexCount.takeIf { flag(s.intOr("pokedexFlag")) },
            national = national,
            allRegional = allRegional,
        )
    }

    // ---- スナップショット ----
    fun snapshot(title: String): DaisySnapshot {
        val party = readParty()
        val inBattle = (dbU8(rd(cfg.longOr("inBattleAddr"), 1), 0) and 0x02) != 0
        var isDouble = false; var isTrainer = false
        val battleMons = arrayOfNulls<DaisyBattleMon>(4)
        var enemyParty = emptyList<DaisyMon>()
        var enemyActive = -1; var enemyNext = -1
        if (inBattle && cfg.longOr("battleMons") != 0L) {
            val flags = dbU32(rd(cfg.longOr("battleTypeFlags"), 4), 0)
            isDouble = (flags and 0x1) != 0L
            isTrainer = (flags and 0x8) != 0L
            val bl = battleLayout
            val bSize = bl.intOr("size", 88)
            val nRaw = rd(cfg.longOr("battlersCount"), 1)
            val posRaw = rd(cfg.longOr("battlerPositions"), 4)
            val monsRaw = rd(cfg.longOr("battleMons"), 4 * bSize)
            val n = dbU8(nRaw, 0).takeIf { it in 1..4 } ?: 4
            var foeBattler = -1
            val battlerAt = IntArray(4) { -1 }
            if (monsRaw != null) for (battler in 0 until n) {
                val pos = dbU8(posRaw, battler).takeIf { it < 4 } ?: battler
                decodeBattleMon(monsRaw, battler * bSize)?.let { battleMons[pos] = it }
                if (pos == 1) foeBattler = battler
                battlerAt[pos] = battler
            }
            if (cfg.longOr("enemyParty") != 0L) {
                val raw = rd(cfg.longOr("enemyParty"), 6 * monStride)
                if (raw != null) {
                    val foes = (0 until 6).mapNotNull { i -> decodePartyMon(raw, i * monStride)?.let { i to it } }
                        .filter { it.second.species != 0 }
                    if (isTrainer) enemyParty = foes.map { it.second }
                    if (enemyParty.isNotEmpty() && foeBattler >= 0 && cfg.longOr("battlerPartyIndexes") != 0L) {
                        val idxRaw = rd(cfg.longOr("battlerPartyIndexes") + foeBattler * 2L, 2)
                        enemyActive = dbU16(idxRaw, 0).takeIf { it in enemyParty.indices } ?: -1
                        val bs = if (cfg.optBoolean("battleStructStatic", false)) cfg.longOr("battleStructPtr")
                            else dbU32(rd(cfg.longOr("battleStructPtr"), 4), 0)
                        if (inEwram(bs)) {
                            enemyNext = dbU8(rd(bs + cfg.intOr("monToSwitchIntoOff") + foeBattler, 1), 0)
                                .takeIf { it in enemyParty.indices } ?: -1
                        }
                    }
                }
            }
        }
        val loc = readLocation()
        val mapSecId = readMapSectionId(loc[2])
        val boxesPair = runCatching { readBoxes() }.getOrNull()
        val (seen, caught, dexTotal) = runCatching { readDex() }.getOrDefault(Triple(emptySet(), emptySet(), 0))
        return DaisySnapshot(
            title = title, gen = 3,
            party = party,
            inBattle = inBattle, isTrainer = isTrainer, isDouble = isDouble,
            battleMons = battleMons,
            enemyParty = enemyParty, enemyActive = enemyActive, enemyNext = enemyNext,
            mapName = names.mapName(mapSecId),
            mapGroup = loc[2], mapNum = loc[3], x = loc[0], y = loc[1],
            items = runCatching { readBag() }.getOrDefault(emptyList()),
            money = runCatching { readMoney() }.getOrDefault(0),
            dexSeen = seen, dexCaught = caught, dexTotal = dexTotal,
            boxes = boxesPair?.first, currentBox = boxesPair?.second ?: 0,
            encounters = runCatching { readEncounters(loc[2], loc[3]) }.getOrDefault(emptyList()),
            trainerName = runCatching { readTrainerName() }.getOrDefault(""),
            trainerId = runCatching { readTrainerId() }.getOrDefault(0),
            playSeconds = runCatching { readPlaySeconds() }.getOrDefault(0),
            badges = runCatching { readBadgeCount() }.getOrDefault(-1),
            cardFull = runCatching { readTrainerCardFull() }.getOrNull(),
        )
    }
}

// ================= GB 共通 =================

/** wramx(bank, addr) = (bank<<16)|addr の符号化をバス読み取りに変換する。 */
private fun DaisyMem.readGb(addr: Long, len: Int): ByteArray? =
    if (addr > 0xFFFF) read(addr and 0xFFFF, len, (addr ushr 16).toInt())
    else read(addr, len, -1)

/** ROM バンク読み取り（第1世代の種族値表など）。bank はセグメントで指定する。 */
private fun DaisyMem.readRom(bank: Int, addr: Long, len: Int): ByteArray? = read(addr, len, bank)

private fun gbDvs(b0: Int, b1: Int): List<Int> {
    val atk = (b0 shr 4) and 0xF
    val def = b0 and 0xF
    val spd = (b1 shr 4) and 0xF
    val spc = b1 and 0xF
    val hp = ((atk and 1) shl 3) or ((def and 1) shl 2) or ((spd and 1) shl 1) or (spc and 1)
    return listOf(hp, atk, def, spd, spc, spc)
}

/** 第1/2世代のタイプ番号 → 第3世代のタイプ番号（相性表・名前用）。 */
private fun gbTypeToGen3(t: Int): Int = when (t) {
    0 -> 0; 1 -> 1; 2 -> 2; 3 -> 3; 4 -> 4; 5 -> 5
    6 -> 2   // BIRD（未使用）
    7 -> 6; 8 -> 7; 9 -> 8
    20 -> 10; 21 -> 11; 22 -> 12; 23 -> 13; 24 -> 14; 25 -> 15; 26 -> 16; 27 -> 17
    else -> 9
}

// ================= 第1世代リーダー =================

class DaisyGen1Reader(
    private val mem: DaisyMem,
    private val cfg: JSONObject,
    private val names: DaisyNames,
) {
    private val language: Char = cfg.optString("language", "E").firstOrNull() ?: 'E'
    private val pureRgb: Boolean = cfg.optString("gameCode", "") == "PURE" ||
        cfg.keys().asSequence().any { it == "internalToDex" } && cfg.optString("id", "") == "pure_rgb"
    private val charset = DaisyGbText.charset(language, pureRgb)
    private val internalToDex: List<Int> = cfg.optJSONArray("internalToDex").intList()

    private fun rd(addr: Long, len: Int): ByteArray? = if (addr == 0L) null else mem.readGb(addr, len)

    private fun dexOf(internal: Int): Int =
        if (internal in internalToDex.indices) internalToDex[internal] else 0

    fun decodePartyMon(raw: ByteArray, off: Int): DaisyMon? {
        val species = dexOf(dbU8(raw, off))
        if (species == 0) return null
        val level = dbU8(raw, off + 33)
        if (level !in 1..100) return null
        val statExp = List(5) { dbBe16(raw, off + 17 + 2 * it) }
        val s = List(5) { dbBe16(raw, off + 34 + 2 * it) }
        return DaisyMon(
            species = species, level = level,
            hp = dbBe16(raw, off + 1), maxHp = dbBe16(raw, off + 34),
            status = dbU8(raw, off + 4).toLong(),
            moves = IntArray(4) { dbU8(raw, off + 8 + it) },
            pp = IntArray(4) { dbU8(raw, off + 29 + it) and 0x3F },
            exp = ((dbU8(raw, off + 14).toLong() shl 16) or (dbU8(raw, off + 15).toLong() shl 8) or
                dbU8(raw, off + 16).toLong()),
            ivs = gbDvs(dbU8(raw, off + 27), dbU8(raw, off + 28)),
            evs = statExp + statExp[4],
            stats = s + s[4],
        )
    }

    private fun decodeBattleMon(raw: ByteArray): DaisyBattleMon? {
        val species = dexOf(dbU8(raw, 0))
        if (species == 0) return null
        return DaisyBattleMon(
            species = species, level = dbU8(raw, 14),
            hp = dbBe16(raw, 1), maxHp = dbBe16(raw, 15),
            status1 = dbU8(raw, 4).toLong(),
            moves = IntArray(4) { dbU8(raw, 8 + it) },
            pp = IntArray(4) { dbU8(raw, 25 + it) and 0x3F },
            type1 = gbTypeToGen3(dbU8(raw, 5)), type2 = gbTypeToGen3(dbU8(raw, 6)),
        )
    }

    fun snapshot(title: String): DaisySnapshot {
        val count = dbU8(rd(cfg.longOr("partyCount"), 1), 0).coerceAtMost(6)
        val partyRaw = rd(cfg.longOr("partyMons"), 6 * 44) ?: ByteArray(0)
        val nickRaw = rd(cfg.longOr("partyMons") + 6 * 44 + 6 * 11, 6 * 11) ?: ByteArray(0)
        val party = (0 until count).mapNotNull { i ->
            decodePartyMon(partyRaw, i * 44)?.let { mon ->
                DaisyMon(
                    species = mon.species, level = mon.level, hp = mon.hp, maxHp = mon.maxHp,
                    status = mon.status, moves = mon.moves, pp = mon.pp, exp = mon.exp,
                    nickname = DaisyGbText.nickname(nickRaw, i * 11, 11, charset),
                    ivs = mon.ivs, evs = mon.evs, stats = mon.stats,
                )
            }
        }
        // バッグ
        val bagSlots = cfg.intOr("bagSlots", 20)
        val bagN = dbU8(rd(cfg.longOr("bagCount"), 1), 0).coerceAtMost(bagSlots)
        val bagRaw = rd(cfg.longOr("bagCount") + 1, bagSlots * 2) ?: ByteArray(0)
        val items = mutableListOf<DaisyItem>()
        for (i in 0 until bagN) {
            val id = dbU8(bagRaw, 2 * i)
            if (id == 0xFF) break
            items.add(DaisyItem(id, dbU8(bagRaw, 2 * i + 1), DaisyPockets.ITEMS))
        }
        // お金（BCD 3 バイト）
        val moneyRaw = rd(cfg.longOr("money"), 3) ?: ByteArray(0)
        var money = 0L
        for (i in 0 until 3) {
            val v = dbU8(moneyRaw, i)
            money = money * 100 + ((v shr 4) and 0xF) * 10 + (v and 0xF)
        }
        // バトル
        val battle = dbU8(rd(cfg.longOr("isInBattle"), 1), 0)
        val inBattle = battle == 1 || battle == 2
        val battleMons = arrayOfNulls<DaisyBattleMon>(4)
        var enemyParty = emptyList<DaisyMon>()
        var enemyActive = -1
        if (inBattle) {
            rd(cfg.longOr("battleMon"), 29)?.let { decodeBattleMon(it) }?.let { battleMons[0] = it }
            rd(cfg.longOr("enemyMon"), 29)?.let { decodeBattleMon(it) }?.let { battleMons[1] = it }
            if (battle == 2) {
                val n = dbU8(rd(cfg.longOr("enemyPartyCount"), 1), 0).coerceAtMost(6)
                val raw = rd(cfg.longOr("enemyMons"), 6 * 44) ?: ByteArray(0)
                enemyParty = (0 until n).mapNotNull { decodePartyMon(raw, it * 44) }
                enemyActive = dbU8(rd(cfg.longOr("enemyMonPartyPos"), 1), 0)
                    .takeIf { it < enemyParty.size } ?: -1
            }
        }
        // 図鑑
        var seen = emptySet<Int>(); var caught = emptySet<Int>(); var dexTotal = 0
        cfg.optJSONObject("pokedex")?.let { dex ->
            dexTotal = dex.intOr("dexCount", 151).coerceIn(0, DAISY_MAX_DEX_COUNT)
            val flagBytes = dex.intOr("flagBytes", 19)
            val ownedRaw = rd(dex.longOr("owned"), flagBytes) ?: ByteArray(0)
            val seenRaw = rd(dex.longOr("seen"), flagBytes) ?: ByteArray(0)
            val s = mutableSetOf<Int>(); val c = mutableSetOf<Int>()
            for (n in 1..dexTotal) {
                val bit = n - 1
                if ((dbU8(seenRaw, bit / 8) shr (bit % 8)) and 1 != 0) s.add(n)
                if ((dbU8(ownedRaw, bit / 8) shr (bit % 8)) and 1 != 0) c.add(n)
            }
            seen = s; caught = c
        }
        // 進行
        val badgesRaw = dbU8(rd(cfg.longOr("badges"), 1), 0)
        var badgeCount = 0
        for (i in 0 until 8) if ((badgesRaw shr i) and 1 != 0) badgeCount++
        val t = rd(cfg.longOr("playTime"), 5) ?: ByteArray(0)
        val playSeconds = dbU8(t, 0) * 3600L + dbU8(t, 2) * 60L + dbU8(t, 3)
        val map = dbU8(rd(cfg.longOr("curMap"), 1), 0)
        return DaisySnapshot(
            title = title, gen = 1, party = party,
            inBattle = inBattle, isTrainer = inBattle && battle == 2, isDouble = false,
            battleMons = battleMons, enemyParty = enemyParty, enemyActive = enemyActive,
            mapName = names.mapName(map), mapGroup = 0, mapNum = map,
            x = dbU8(rd(cfg.longOr("xCoord"), 1), 0), y = dbU8(rd(cfg.longOr("yCoord"), 1), 0),
            items = items, money = money,
            dexSeen = seen, dexCaught = caught, dexTotal = dexTotal,
            playSeconds = playSeconds, badges = badgeCount,
        )
    }
}

// ================= 第2世代リーダー =================

class DaisyGen2Reader(
    private val mem: DaisyMem,
    private val cfg: JSONObject,
    private val names: DaisyNames,
) {
    private val language: Char = cfg.optString("language", "E").let { if (it == "null" || it.isEmpty()) 'E' else it.first() }
    private val charset = DaisyGbText.charset(language)
    private val speciesCount: Int = cfg.intOr("speciesCount", 251).coerceIn(0, DAISY_MAX_DEX_COUNT)
    private val polished: Boolean = cfg.optBoolean("polished", false)
    private val genderRatios: List<Int> = cfg.optJSONArray("genderRatios").intList()
    private val landmarks: JSONObject? = cfg.optJSONObject("landmarks")

    private fun rd(addr: Long, len: Int): ByteArray? = if (addr == 0L) null else mem.readGb(addr, len)

    private fun gen2Shiny(dv0: Int, dv1: Int): Boolean =
        dv0 and 0x0F == 10 && dv1 == 0xAA && dv0 and 0x20 != 0

    private fun gender(species: Int, dv0: Int, dv1: Int): String {
        val r = genderRatios.getOrNull(species) ?: return ""
        return when (r) {
            255 -> ""
            0 -> "♂"
            254 -> "♀"
            else -> if (r < ((dv0 and 0xF0) or (dv1 shr 4))) "♂" else "♀"
        }
    }

    fun decodePartyMon(raw: ByteArray, off: Int, egg: Boolean = false): DaisyMon? {
        val species = dbU8(raw, off)
        if (species !in 1..speciesCount) return null
        val level = dbU8(raw, off + 31)
        if (level !in 1..100) return null
        val statExp = List(5) { dbBe16(raw, off + 11 + 2 * it) }
        val s = List(6) { dbBe16(raw, off + 36 + 2 * it) }
        val dv0 = dbU8(raw, off + 21); val dv1 = dbU8(raw, off + 22)
        return DaisyMon(
            species = if (egg) 253 else species, level = level,
            hp = dbBe16(raw, off + 34), maxHp = dbBe16(raw, off + 36),
            status = dbU8(raw, off + 32).toLong(),
            moves = IntArray(4) { dbU8(raw, off + 2 + it) },
            pp = IntArray(4) { dbU8(raw, off + 23 + it) and 0x3F },
            exp = ((dbU8(raw, off + 8).toLong() shl 16) or (dbU8(raw, off + 9).toLong() shl 8) or
                dbU8(raw, off + 10).toLong()),
            heldItem = dbU8(raw, off + 1),
            shiny = !egg && gen2Shiny(dv0, dv1), isEgg = egg,
            ivs = gbDvs(dv0, dv1), evs = statExp + statExp[4], stats = s,
            gender = if (egg) "" else gender(species, dv0, dv1),
        )
    }

    private fun decodeBattleMon(raw: ByteArray): DaisyBattleMon? {
        val species = dbU8(raw, 0)
        if (species !in 1..speciesCount) return null
        return DaisyBattleMon(
            species = species, level = dbU8(raw, 13),
            hp = dbBe16(raw, 16), maxHp = dbBe16(raw, 18),
            status1 = dbU8(raw, 14).toLong(),
            moves = IntArray(4) { dbU8(raw, 2 + it) },
            pp = IntArray(4) { dbU8(raw, 8 + it) and 0x3F },
            type1 = gbTypeToGen3(dbU8(raw, 30)), type2 = gbTypeToGen3(dbU8(raw, 31)),
            item = dbU8(raw, 1),
            stats = IntArray(5) { dbBe16(raw, 20 + 2 * it) },
            shiny = gen2Shiny(dbU8(raw, 6), dbU8(raw, 7)),
        )
    }

    private fun readBag(): List<DaisyItem> {
        fun pairs(addr: Long, max: Int, pocket: Int): List<DaisyItem>? {
            if (addr == 0L) return null
            val raw = rd(addr, 2 + 2 * max) ?: return null
            val n = dbU8(raw, 0)
            if (n > max || dbU8(raw, 1 + 2 * n) != 0xFF) return null
            return (0 until n).map { DaisyItem(dbU8(raw, 1 + 2 * it), dbU8(raw, 2 + 2 * it), pocket) }
        }
        val items = pairs(cfg.longOr("numItems"), cfg.intOr("itemsMax", 20), DaisyPockets.ITEMS) ?: return emptyList()
        val balls = pairs(cfg.longOr("numBalls"), cfg.intOr("ballsMax", 12), DaisyPockets.POKE_BALLS) ?: return emptyList()
        if (polished) {
            val medicine = pairs(cfg.longOr("numMedicine"), cfg.intOr("medicineMax"), DaisyPockets.ITEMS) ?: return emptyList()
            val berries = pairs(cfg.longOr("numBerries"), cfg.intOr("berriesMax"), DaisyPockets.BERRIES) ?: return emptyList()
            val keyRaw = rd(cfg.longOr("numKeyItems"), cfg.intOr("keyItemsMax", 25) + 1) ?: return emptyList()
            val nk = (0..cfg.intOr("keyItemsMax", 25)).firstOrNull { dbU8(keyRaw, it) == 0 } ?: return emptyList()
            val keys = (0 until nk).map { DaisyItem(0x200 + dbU8(keyRaw, it), 1, DaisyPockets.KEY_ITEMS) }
            val tmItems = cfg.optJSONArray("tmItems").intList()
            val bits = rd(cfg.longOr("tmsHms"), (tmItems.size + 7) / 8) ?: ByteArray(0)
            val tms = tmItems.indices.filter { (dbU8(bits, it / 8) shr (it % 8)) and 1 != 0 }
                .map { DaisyItem(tmItems[it], 1, DaisyPockets.TM_HM) }
            return (items + medicine + balls + berries).filter { it.id in 1..0xFE } + keys + tms
        }
        val keyRaw = rd(cfg.longOr("numKeyItems"), 2 + cfg.intOr("keyItemsMax", 25)) ?: return emptyList()
        val nKeys = dbU8(keyRaw, 0)
        if (nKeys > cfg.intOr("keyItemsMax", 25) || dbU8(keyRaw, 1 + nKeys) != 0xFF) return emptyList()
        val keys = (0 until nKeys).map { DaisyItem(dbU8(keyRaw, 1 + it), 1, DaisyPockets.KEY_ITEMS) }
        val tmItems = cfg.optJSONArray("tmItems").intList()
        if (cfg.optBoolean("tmBits", false)) {
            val bits = rd(cfg.longOr("tmsHms"), (tmItems.size + 7) / 8) ?: ByteArray(0)
            val tms = tmItems.indices.filter { (dbU8(bits, it / 8) shr (it % 8)) and 1 != 0 }
                .map { DaisyItem(tmItems[it], 1, DaisyPockets.TM_HM) }
            return (items + balls + keys).filter { it.id in 1..0xFE } + tms
        }
        val tmRaw = rd(cfg.longOr("tmsHms"), 57) ?: ByteArray(0)
        if ((0 until 57).any { dbU8(tmRaw, it) > 99 }) return emptyList()
        val tms = (0 until min(57, tmItems.size)).filter { dbU8(tmRaw, it) > 0 }
            .map { DaisyItem(tmItems[it], dbU8(tmRaw, it), DaisyPockets.TM_HM) }
        return (items + balls + keys).filter { it.id in 1..0xFE } + tms
    }

    fun snapshot(title: String): DaisySnapshot {
        val countRaw = rd(cfg.longOr("partyCount"), 1 + 6) ?: ByteArray(0)
        val countByte = dbU8(countRaw, 0)
        val count = if (countByte <= 6 && (polished || countByte == 6 || dbU8(countRaw, 1 + countByte) == 0xFF)) countByte else 0
        val partyRaw = rd(cfg.longOr("partyMons"), 6 * 48) ?: ByteArray(0)
        val nickRaw = rd(cfg.longOr("partyMons") + 6 * 48 + 6 * 11, 6 * 11) ?: ByteArray(0)
        val party = (0 until count).mapNotNull { i ->
            val egg = dbU8(countRaw, 1 + i) == 0xFD
            decodePartyMon(partyRaw, i * 48, egg)?.let { mon ->
                DaisyMon(
                    species = mon.species, level = mon.level, hp = mon.hp, maxHp = mon.maxHp,
                    status = mon.status, moves = mon.moves, pp = mon.pp, exp = mon.exp,
                    heldItem = mon.heldItem, nickname = DaisyGbText.nickname(nickRaw, i * 11, 11, charset),
                    shiny = mon.shiny, isEgg = mon.isEgg, ivs = mon.ivs, evs = mon.evs,
                    stats = mon.stats, gender = mon.gender,
                )
            }
        }
        // バトル
        val battle = dbU8(rd(cfg.longOr("battleMode"), 1), 0)
        val inBattle = battle == 1 || battle == 2
        val battleMons = arrayOfNulls<DaisyBattleMon>(4)
        var enemyParty = emptyList<DaisyMon>()
        var enemyActive = -1
        if (inBattle) {
            rd(cfg.longOr("battleMon"), 32)?.let { decodeBattleMon(it) }?.let { battleMons[0] = it }
            rd(cfg.longOr("enemyMon"), 32)?.let { decodeBattleMon(it) }?.let { battleMons[1] = it }
            if (battle == 2) {
                val ot = rd(cfg.longOr("otPartyCount"), 1 + 6) ?: ByteArray(0)
                val n = dbU8(ot, 0).coerceAtMost(6)
                val raw = rd(cfg.longOr("otPartyMons"), 6 * 48) ?: ByteArray(0)
                enemyParty = (0 until n).mapNotNull { decodePartyMon(raw, it * 48) }
                enemyActive = dbU8(rd(cfg.longOr("curOTMon"), 1), 0)
                    .takeIf { it < enemyParty.size } ?: -1
            }
        }
        // 場所
        val mapRaw: ByteArray
        val coordsAddr = cfg.longOr("coords")
        if (coordsAddr < 0) {
            mapRaw = rd(cfg.longOr("mapGroup"), 4) ?: ByteArray(0)
        } else {
            val a = rd(cfg.longOr("mapGroup"), 2) ?: ByteArray(0)
            val b = rd(coordsAddr, 2) ?: ByteArray(0)
            mapRaw = a + b
        }
        val group = dbU8(mapRaw, 0); val num = dbU8(mapRaw, 1)
        val backup = rd(cfg.longOr("backupMapGroup"), 2) ?: ByteArray(0)
        var landmark = landmarks?.intOr((group * 256 + num).toString(), 0) ?: 0
        if (landmark == 0) {
            landmark = landmarks?.intOr((dbU8(backup, 0) * 256 + dbU8(backup, 1)).toString(), 0) ?: 0
        }
        // お金（3 バイト big-endian バイナリ）
        val m = rd(cfg.longOr("money"), 3) ?: ByteArray(0)
        val money = ((dbU8(m, 0).toLong() shl 16) or (dbU8(m, 1).toLong() shl 8) or dbU8(m, 2).toLong())
        // 図鑑（32 バイトのビットフィールド）
        val caughtRaw = rd(cfg.longOr("dexCaught"), 32) ?: ByteArray(0)
        val seenRaw = rd(cfg.longOr("dexSeen"), 32) ?: ByteArray(0)
        val seen = mutableSetOf<Int>(); val caught = mutableSetOf<Int>()
        for (n in 1..speciesCount) {
            val bit = n - 1
            if ((dbU8(seenRaw, bit / 8) shr (bit % 8)) and 1 != 0) seen.add(n)
            if ((dbU8(caughtRaw, bit / 8) shr (bit % 8)) and 1 != 0) caught.add(n)
        }
        val t = rd(cfg.longOr("gameTime"), 5) ?: ByteArray(0)
        val playSeconds = dbBe16(t, 0) * 3600L + dbU8(t, 2) * 60L + dbU8(t, 3)
        return DaisySnapshot(
            title = title, gen = 2, party = party,
            inBattle = inBattle, isTrainer = inBattle && battle == 2, isDouble = false,
            battleMons = battleMons, enemyParty = enemyParty, enemyActive = enemyActive,
            mapName = names.mapName(landmark), mapGroup = group, mapNum = num,
            x = dbU8(mapRaw, 3), y = dbU8(mapRaw, 2),
            items = runCatching { readBag() }.getOrDefault(emptyList()), money = money,
            dexSeen = seen, dexCaught = caught, dexTotal = speciesCount,
            playSeconds = playSeconds,
        )
    }
}

// ================= ファサード =================

class CompanionDaisy(private val daisyJson: JSONObject, private val mem: DaisyMem = NativeDaisyMem) {
    val title: String = daisyJson.optJSONObject("game")?.optString("title", "") ?: ""
    val gen: Int = daisyJson.optJSONObject("game")?.optInt("gen", 3) ?: 3
    val screens: JSONObject? = daisyJson.optJSONObject("game")?.optJSONObject("screens")
    val attribution: String = daisyJson.optString("attribution", "")

    fun hasScreen(name: String): Boolean = screens?.optBoolean(name, false) ?: false

    /** 表示側が名前引きに使う名前表（daisy.json の "names"） */
    fun namesForView(): org.json.JSONObject? = daisyJson.optJSONObject("names")

    /** 索引でのゲーム ID（GB のそらをとぶ等のゲーム別表の引き当てに使う） */
    val gameId: String get() = daisyJson.optJSONObject("game")?.optString("id", "") ?: ""

    /** ゲーム設定そのもの（バトル入力のアドレス、GUIDE の表など） */
    fun configForView(): JSONObject? = daisyJson.optJSONObject("config")

    /** 書き込み操作のデータ（索引に actions があるゲームだけ入る） */
    fun actionsForView(): JSONObject? = daisyJson.optJSONObject("actions")

    /** 手書きガイドのデータ（索引に guide があるゲームだけ入る） */
    fun guideForView(): JSONObject? = daisyJson.optJSONObject("guide")

    /** ガイドの進行読み取り用 RAM（ゲームごとに違う分） */
    fun guideRamForView(): JSONObject? = daisyJson.optJSONObject("guideRam")

    /** GUIDE の進行（原本 readSaveProgress / readGen1Progress / readCrystalProgress 相当） */
    fun guideProgress(): DaisyProgress? {
        val cfg = daisyJson.optJSONObject("config") ?: return null
        return runCatching {
            when (gen) {
                1 -> daisyGen1GuideProgress(mem, guideRamForView())
                2 -> daisyGen2GuideProgress(mem, guideForView())
                else -> DaisyGen3Reader(mem, cfg, DaisyNames(daisyJson.optJSONObject("names")),
                    daisyJson.optJSONObject("exp"), daisyJson.optJSONObject("cardTables")).guideProgress()
            }
        }.getOrNull()
    }

    /** GUIDE のボスの手持ち（第3世代は ROM のトレーナーデータから、他はガイドデータの表から） */
    fun guideParty(trainerId: Int): List<DaisyGuideMon>? {
        val cfg = daisyJson.optJSONObject("config") ?: return null
        return runCatching {
            when (gen) {
                1, 2 -> daisyGuideTeamParty(guideForView(), trainerId, cfg)
                else -> DaisyGen3Reader(mem, cfg, DaisyNames(daisyJson.optJSONObject("names")),
                    daisyJson.optJSONObject("exp"), daisyJson.optJSONObject("cardTables")).guideParty(trainerId)
            }
        }.getOrNull()
    }

    /** ボックス並べ替え用：80バイト記録→（種族=全国図鑑番号, レベル）。第3世代のみ。 */
    fun boxDecodePair(raw: ByteArray, off: Int): Pair<Int, Int>? {
        if (gen != 3) return null
        val cfg = daisyJson.optJSONObject("config") ?: return null
        return runCatching {
            val reader = DaisyGen3Reader(mem, cfg, DaisyNames(daisyJson.optJSONObject("names")),
                daisyJson.optJSONObject("exp"), daisyJson.optJSONObject("cardTables"))
            val mon = reader.decodeBoxMonAt(raw, off) ?: return null
            mon.species to mon.level
        }.getOrNull()
    }

    fun snapshot(): DaisySnapshot {
        val cfg = daisyJson.optJSONObject("config") ?: return DaisySnapshot(title, gen)
        val names = DaisyNames(daisyJson.optJSONObject("names"))
        return runCatching {
            when (gen) {
                1 -> DaisyGen1Reader(mem, cfg, names).snapshot(title)
                2 -> DaisyGen2Reader(mem, cfg, names).snapshot(title)
                else -> DaisyGen3Reader(mem, cfg, names, daisyJson.optJSONObject("exp"),
                    daisyJson.optJSONObject("cardTables")).snapshot(title)
            }
        }.getOrElse { DaisySnapshot(title, gen) }
    }
}
