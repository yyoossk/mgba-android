package com.mgba.emulator

/**
 * ポケモン共有コア（純粋ロジック、Android 非依存）。
 *
 * このファイルは第3世代の LCRNG・PID/IV 生成・性格/色違い/性別/特性スロット/
 * めざめるパワーの計算式だけを置く。バイト列の読み書きは [PokeBytes]、
 * 第3世代の個体記録とセーブ解析は PokeGen3.kt、種族・性格名は PokeData.kt、
 * 第2世代は PokeGen2.kt を参照。計算式は1か所にだけ書き、他ファイルから再利用する。
 *
 * 出典（仕様として読んだ公開資料。コードの複写はしていない）:
 * - Smogon "The Process of PID and IV Creation of Non-Bred Pokemon"
 *   (LCRNG 式、PID の組み立て、IV1/IV2 のビット配置、Method 1/2/4 の呼び出し列、
 *    性格・性別・特性・色違いの判定。検証例: seed 0x1A56B091 → 出力 01DB,7B06,5233,E470…)
 * - Glitch City Wiki "RNG oddities (Generation III)"（Method 別呼び出し番号表 1/2/4）
 * - Project Pokemon フォーラム "Brief Explanation to what is a 'Method'..."
 *   （Method H の手順: 戦闘判定 → エンカウント表照合 → 性格決定（シンクロ含む）
 *    → 性格が一致するまで PID 再抽選 → IV 生成。H-1/H-2/H-4 は IV 生成中の
 *    vBlank 割り込み位置の違い）
 * - Bulbapedia "Hidden Power (move)/Calculation"（第3世代のタイプ・威力式と計算例）
 */

/** リトル/ビッグエンディアンの素朴な読み取り。範囲外は例外にする。 */
object PokeBytes {
    fun u8(b: ByteArray, off: Int): Int = b[off].toInt() and 0xFF
    fun u16le(b: ByteArray, off: Int): Int = u8(b, off) or (u8(b, off + 1) shl 8)
    fun u32le(b: ByteArray, off: Int): Long =
        (u16le(b, off).toLong()) or (u16le(b, off + 2).toLong() shl 16)
    fun u32leInt(b: ByteArray, off: Int): Int = u32le(b, off).toInt()
    fun u16be(b: ByteArray, off: Int): Int = (u8(b, off) shl 8) or u8(b, off + 1)
    fun u24be(b: ByteArray, off: Int): Int =
        (u8(b, off) shl 16) or (u8(b, off + 1) shl 8) or u8(b, off + 2)

    fun putU32le(b: ByteArray, off: Int, v: Long) {
        for (i in 0 until 4) b[off + i] = ((v shr (8 * i)) and 0xFF).toByte()
    }
}

/** 第3世代の個体値6種。並びは HP, 攻撃, 防御, 素早さ, 特攻, 特防（作表・計算で使う順）。 */
data class IvSet(
    val hp: Int, val atk: Int, val def: Int,
    val spe: Int, val spa: Int, val spd: Int,
) {
    fun toList(): List<Int> = listOf(hp, atk, def, spe, spa, spd)
    companion object {
        fun ofList(v: List<Int>): IvSet {
            require(v.size == 6)
            return IvSet(v[0], v[1], v[2], v[3], v[4], v[5])
        }
    }
}

/** めざめるパワーのタイプ（インデックス 0..15 は第2・第3世代共通の表）。 */
object PokeTypes {
    val HP_TYPE_NAMES_EN: List<String> = listOf(
        "Fighting", "Flying", "Poison", "Ground", "Rock", "Bug", "Ghost", "Steel",
        "Fire", "Water", "Grass", "Electric", "Psychic", "Ice", "Dragon", "Dark",
    )
    val HP_TYPE_NAMES_JP: List<String> = listOf(
        "かくとう", "ひこう", "どく", "じめん", "いわ", "むし", "ゴースト", "はがね",
        "ほのお", "みず", "くさ", "でんき", "エスパー", "こおり", "ドラゴン", "あく",
    )
}

data class HiddenPower(val typeIndex: Int, val power: Int) {
    val typeNameEn: String get() = PokeTypes.HP_TYPE_NAMES_EN[typeIndex]
    val typeNameJp: String get() = PokeTypes.HP_TYPE_NAMES_JP[typeIndex]
}

/**
 * 第3世代 LCRNG: next = seed * 0x41C64E6D + 0x6073 (mod 2^32)、出力は上位16ビット。
 * 逆方向は乗数の mod 2^32 逆元（0xEEB9EB65、ニュートン反復で導出・積が1になることを確認済み）。
 * advance はアフィン変換 (a,c) の二分累乗で O(log n)。
 * countAdvances は baby-step/giant-step: 前方向の baby 表と、m ステップ逆変換の繰り返しで照合する。
 */
object LcRng {
    const val MULT: Long = 0x41C64E6DL
    const val ADD: Long = 0x6073L
    const val INV_MULT: Long = 0xEEB9EB65L // MULT の mod 2^32 逆元
    private const val MASK: Long = 0xFFFFFFFFL

    fun next(seed: Int): Int = ((seed.toLong() and MASK) * MULT + ADD).toInt()
    fun prev(seed: Int): Int =
        (((seed.toLong() and MASK) - ADD) * INV_MULT).toInt()
    /** その seed 状態から得られる出力値（上位16ビット）。 */
    fun valueOf(seed: Int): Int = (seed.toLong() and MASK).let { (it ushr 16).toInt() }
    /** (a, c) の組で表すアフィン変換 seed -> a*seed + c (mod 2^32)。 */
    private fun compose(a1: Long, c1: Long, a2: Long, c2: Long): Pair<Long, Long> =
        Pair((a2 * a1) and MASK, (a2 * c1 + c2) and MASK)

    /** n 回進めた変換の係数を返す。 */
    fun jumpCoefficients(n: Long): Pair<Long, Long> {
        require(n >= 0)
        var ra = 1L; var rc = 0L          // 結果（恒等変換）
        var ba = MULT; var bc = ADD       // 基底（1ステップ）
        var k = n
        while (k > 0) {
            if ((k and 1L) == 1L) {
                val r = compose(ra, rc, ba, bc); ra = r.first; rc = r.second
            }
            val s = compose(ba, bc, ba, bc); ba = s.first; bc = s.second
            k = k ushr 1
        }
        return Pair(ra, rc)
    }

    fun advance(seed: Int, n: Long): Int {
        if (n == 0L) return seed
        val (a, c) = jumpCoefficients(n)
        return ((a * (seed.toLong() and MASK) + c) and MASK).toInt()
    }

    /** F^n の逆変換: x -> a^{-1} * (x - c)（a は奇数なので逆元が存在する）。 */
    fun retreat(seed: Int, n: Long): Int {
        if (n == 0L) return seed
        val (a, c) = jumpCoefficients(n)
        val invA = inverseMod2pow32(a)
        val y = ((seed.toLong() and MASK) - c) and MASK
        return ((invA * y) and MASK).toInt()
    }

    /** 奇数 a の mod 2^32 逆元（ニュートン反復）。 */
    fun inverseMod2pow32(a: Long): Long {
        var inv = 1L
        repeat(5) { inv = (inv * (2L - a * inv)) and MASK }
        return inv
    }

    /**
     * from から to へ到達する進数 n（0 <= n <= maxN）を BSGS で求める。無ければ null。
     * baby: F^j(from) (j=0..m-1) を表にする。giant: to に F^{-m} を繰り返し適用し表と照合。
     */
    fun countAdvances(from: Int, to: Int, maxN: Long = 100_000_000L): Long? {
        if (from == to) return 0L
        val m = kotlin.math.sqrt(maxN.toDouble()).toLong() + 1
        val baby = HashMap<Int, Long>()
        var cur = from
        var j = 0L
        while (j < m) {
            if (!baby.containsKey(cur)) baby[cur] = j
            if (cur == to) return j
            cur = next(cur)
            j++
        }
        // F^{-m}: 係数 (a,c) の逆変換
        val (a, c) = jumpCoefficients(m)
        val invA = inverseMod2pow32(a)
        var g = to
        var i = 1L
        val maxI = maxN / m + 1
        while (i <= maxI) {
            g = ((invA * (((g.toLong() and MASK) - c) and MASK)) and MASK).toInt()
            val bj = baby[g]
            if (bj != null) {
                val n = i * m + bj
                if (n <= maxN && advance(from, n) == to) return n
            }
            i++
        }
        return null
    }
}

/** 第3世代の生成メソッド。H 系は野生専用（エンカウント消費を含む）。 */
enum class Gen3Method { METHOD_1, METHOD_2, METHOD_4, H_1, H_2, H_4 }

/** PID から決まる諸量と IV・めざパをまとめた生成結果。 */
data class Gen3Spread(
    val advance: Int,
    val pid: Int,
    val ivs: IvSet,
    /** 生成に使った RNG 出力列のうち PID/IV に対応する位置（検証用）。 */
    val pidLow: Int, val pidHigh: Int, val ivCall1: Int, val ivCall2: Int,
) {
    val nature: Int get() = Gen3Formulas.natureOf(pid)
    val abilitySlot: Int get() = Gen3Formulas.abilitySlotOf(pid)
    /** 性別判定に使う PID 最下位バイト（0..255）。 */
    val genderByte: Int get() = pid and 0xFF
    val hiddenPower: HiddenPower get() = Gen3Formulas.hiddenPowerGen3(ivs)
    fun shinyValue(tid: Int, sid: Int): Int = Gen3Formulas.shinyValue(pid, tid, sid)
    fun isShiny(tid: Int, sid: Int): Boolean = Gen3Formulas.isShiny(pid, tid, sid)
    fun shinyKind(tid: Int, sid: Int): Gen3Formulas.ShinyKind =
        Gen3Formulas.shinyKind(pid, tid, sid)
}

/** 第3世代の計算式（PID 由来・IV 由来）。出典はファイル冒頭の注記。 */
object Gen3Formulas {
    /** 性格 = PID % 25（PID は符号なし32ビットとして扱う）。 */
    fun natureOf(pid: Int): Int =
        ((pid.toLong() and 0xFFFFFFFFL) % 25L).toInt()

    /** 特性スロット = PID の最下位ビット（0=特性1, 1=特性2）。 */
    fun abilitySlotOf(pid: Int): Int = pid and 1

    /**
     * 色違い値 = PID上位16 ^ PID下位16 ^ TID ^ SID。8 未満で色違い、0 はスクエア、それ以外はスター。
     */
    fun shinyValue(pid: Int, tid: Int, sid: Int): Int {
        val hi = (pid ushr 16) and 0xFFFF
        val lo = pid and 0xFFFF
        return hi xor lo xor (tid and 0xFFFF) xor (sid and 0xFFFF)
    }

    fun isShiny(pid: Int, tid: Int, sid: Int): Boolean = shinyValue(pid, tid, sid) < 8

    enum class ShinyKind { NONE, STAR, SQUARE }
    fun shinyKind(pid: Int, tid: Int, sid: Int): ShinyKind {
        val v = shinyValue(pid, tid, sid)
        return when {
            v == 0 -> ShinyKind.SQUARE
            v < 8 -> ShinyKind.STAR
            else -> ShinyKind.NONE
        }
    }

    /**
     * 性別: PID 最下位バイトが閾値以下ならメス。
     * 閾値は種族の性別比による（Smogon: ♀12.5%→30, 25%→63, 50%→126, 75%→190。
     * 常にオス/メス/性別不明の種族は呼び出し側で扱う）。
     */
    fun isFemale(pid: Int, femaleThreshold: Int): Boolean = (pid and 0xFF) <= femaleThreshold

    /**
     * RNG 出力2つから IV を復元する（Smogon のビット配置）:
     * IV1 = x|Def(5)|Atk(5)|HP(5)（上位ビットがゴミ、下位から HP, Atk, Def）
     * IV2 = x|SpD(5)|SpA(5)|Spe(5)（下位から Spe, SpA, SpD）
     * 検証例（Smogon）: [5233],[E470] → HP19 Atk17 Def20 Spe16 SpA3 SpD25。
     */
    fun ivsFromCalls(iv1: Int, iv2: Int): IvSet = IvSet(
        hp = iv1 and 0x1F,
        atk = (iv1 shr 5) and 0x1F,
        def = (iv1 shr 10) and 0x1F,
        spe = iv2 and 0x1F,
        spa = (iv2 shr 5) and 0x1F,
        spd = (iv2 shr 10) and 0x1F,
    )

    /**
     * 第3世代めざめるパワー（Bulbapedia の計算例で検証）:
     * タイプ: 各 IV の最下位ビットを HP,Atk,Def,Spe,SpA,SpD の順に重み 1,2,4,8,16,32 で合成し ×15/63（床）。
     * 威力: 各 IV の第2ビットを同順・同重みで合成し ×40/63（床）+30。
     * 例: IV 25/2/12/17/5/8（HP/Atk/Def/Spe/SpA/SpD）→ タイプ 5（むし）、威力 31。
     */
    fun hiddenPowerGen3(ivs: IvSet): HiddenPower {
        val order = listOf(ivs.hp, ivs.atk, ivs.def, ivs.spe, ivs.spa, ivs.spd)
        var t = 0; var p = 0
        for (i in 0 until 6) {
            if ((order[i] and 1) == 1) t += (1 shl i)
            if (((order[i] shr 1) and 1) == 1) p += (1 shl i)
        }
        return HiddenPower(typeIndex = (t * 15) / 63, power = (p * 40) / 63 + 30)
    }
}

/** RNG 出力列を順に消費するカーソル（生成メソッド内部用）。 */
private class RngCursor(var state: Int) {
    fun nextCall(): Int {
        state = LcRng.next(state)
        return LcRng.valueOf(state)
    }
    fun skip(n: Int) {
        repeat(n) { state = LcRng.next(state) }
    }
}

object Gen3Generator {
    /**
     * 通常メソッド（1/2/4）の生成。advance は「seed から PID 生成直前までの進数」。
     * 呼び出し列（Smogon / Glitch City の表）:
     * Method 1: [PIDlo][PIDhi][IV1][IV2]
     * Method 2: [PIDlo][PIDhi][vBlank][IV1][IV2]
     * Method 4: [PIDlo][PIDhi][IV1][vBlank][IV2]
     * PID は (2回目の出力 shl 16) or 1回目の出力。
     */
    fun generate(seed: Int, advance: Int, method: Gen3Method): Gen3Spread {
        require(method == Gen3Method.METHOD_1 || method == Gen3Method.METHOD_2 ||
            method == Gen3Method.METHOD_4) { "generate() は通常メソッド専用です" }
        val cur = RngCursor(LcRng.advance(seed, advance.toLong()))
        val pidLo = cur.nextCall()
        val pidHi = cur.nextCall()
        val iv1: Int; val iv2: Int
        when (method) {
            Gen3Method.METHOD_1 -> { iv1 = cur.nextCall(); iv2 = cur.nextCall() }
            Gen3Method.METHOD_2 -> { cur.skip(1); iv1 = cur.nextCall(); iv2 = cur.nextCall() }
            Gen3Method.METHOD_4 -> { iv1 = cur.nextCall(); cur.skip(1); iv2 = cur.nextCall() }
            else -> error("unreachable")
        }
        val pid = (pidHi shl 16) or pidLo
        return Gen3Spread(advance, pid, Gen3Formulas.ivsFromCalls(iv1, iv2), pidLo, pidHi, iv1, iv2)
    }
}

/** 野生エンカウントのスロット定義（累積出現率の上限％とレベル範囲）。 */
data class EncounterSlot(val cumulativePercent: Int, val minLevel: Int, val maxLevel: Int)

/** 草むら等の標準12スロット（20,20,10,10,10,10,5,5,4,4,1,1 ％）。 */
val GRASS_SLOTS: List<EncounterSlot> = run {
    val rates = intArrayOf(20, 20, 10, 10, 10, 10, 5, 5, 4, 4, 1, 1)
    var acc = 0
    rates.map { r -> acc += r; EncounterSlot(acc, 2, 5) }
}

data class WildConfig(
    val slots: List<EncounterSlot> = GRASS_SLOTS,
    /** シンクロ持ちリードの性格（0..24）。null なら通常の性格決定。 */
    val synchronizeNature: Int? = null,
)

data class WildSpread(
    val spread: Gen3Spread,
    val encounterSlot: Int,
    val level: Int,
    val chosenNature: Int,
    /** 性格一致までに捨てた PID ペアの数。 */
    val pidRerolls: Int,
)

object Gen3WildGenerator {
    /**
     * Method H（野生）の生成。advance は「seed からエンカウントスロット抽選直前までの進数」
     * （PokéFinder の advance と同じ起点: この直前の呼び出しがエンカウント発生判定に当たる）。
     * 手順（Project Pokemon の Method H 説明に基づく再実装）:
     *  1. スロット抽選: 出力 % 100 を累積率表に照合
     *  2. レベル抽選: 出力 % (max-min+1) + min
     *  3. 性格決定: 通常は 出力 % 25。シンクロ時は先に 出力 % 2 を引き、
     *     0 ならリードと同じ性格、1 なら通常抽選（エメラルドの仕様として知られる 50% 判定）
     *  4. 性格が一致するまで PID ペア（lo, hi）を再抽選
     *  5. IV 生成: H-1 は割り込みなし、H-2 は PID と IV の間に1回、
     *     H-4 は IV1 と IV2 の間に1回の vBlank 消費を挟む（通常 Method 2/4 と同じ位置）
     */
    fun generateWild(seed: Int, advance: Int, method: Gen3Method, config: WildConfig = WildConfig()): WildSpread {
        require(method == Gen3Method.H_1 || method == Gen3Method.H_2 || method == Gen3Method.H_4) {
            "generateWild() は H 系メソッド専用です"
        }
        require(config.slots.isNotEmpty())
        val cur = RngCursor(LcRng.advance(seed, advance.toLong()))
        val slotRoll = cur.nextCall() % 100
        var slotIdx = config.slots.indexOfFirst { slotRoll < it.cumulativePercent }
        if (slotIdx < 0) slotIdx = config.slots.size - 1
        val slot = config.slots[slotIdx]
        val range = (slot.maxLevel - slot.minLevel + 1).coerceAtLeast(1)
        val level = slot.minLevel + cur.nextCall() % range
        val chosenNature: Int = if (config.synchronizeNature != null) {
            if (cur.nextCall() % 2 == 0) config.synchronizeNature
            else cur.nextCall() % 25
        } else {
            cur.nextCall() % 25
        }
        var rerolls = 0
        var pidLo: Int; var pidHi: Int; var pid: Int
        while (true) {
            pidLo = cur.nextCall(); pidHi = cur.nextCall()
            pid = (pidHi shl 16) or pidLo
            if (Gen3Formulas.natureOf(pid) == chosenNature) break
            rerolls++
            require(rerolls < 1_000_000) { "PID 再抽選が収束しません" }
        }
        val iv1: Int; val iv2: Int
        when (method) {
            Gen3Method.H_1 -> { iv1 = cur.nextCall(); iv2 = cur.nextCall() }
            Gen3Method.H_2 -> { cur.skip(1); iv1 = cur.nextCall(); iv2 = cur.nextCall() }
            Gen3Method.H_4 -> { iv1 = cur.nextCall(); cur.skip(1); iv2 = cur.nextCall() }
            else -> error("unreachable")
        }
        val spread = Gen3Spread(advance, pid, Gen3Formulas.ivsFromCalls(iv1, iv2), pidLo, pidHi, iv1, iv2)
        return WildSpread(spread, slotIdx, level, chosenNature, rerolls)
    }
}
