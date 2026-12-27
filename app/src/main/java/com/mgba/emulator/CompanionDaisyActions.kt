package com.mgba.emulator

import org.json.JSONArray
import org.json.JSONObject
import java.util.zip.CRC32

/**
 * PokeDaisy 型コンパニオンの書き込み操作（原本 PokeDaisy の FieldItems / BoxSwap / Fly /
 * GbField / BattleInputController の移植）。
 *
 * 書き込みは、利用者が画面のボタンを押したときにだけ行う:
 * - ネイティブ側の書き込み口（companionDaisyWrite / companionDaisyCall）は
 *   companionDaisyActionBegin/End の範囲内でのみ受け付けられる。
 * - その範囲に入るのは、ボタンのタップハンドラから専用スレッドで実行される処理だけ。
 * - 定期読み取り（CompanionDaisy のスナップショット）は読み取り専用 JNI しか使わない。
 *
 * Based on PokeDaisy by Lidor Itzhari - https://github.com/lidor30/pokedaisy
 * （GPL-3.0。原本の pk_call.c の移植は companion.c 側。）
 */

// ================= 呼び出し口（GameCalls 相当） =================

/**
 * 原本の GameCalls と同じ形: call はゲーム自身の関数をフレーム間に呼び r0 を返す
 * （戻らなければ -1）、read はメモリ読み、write は RAM 書き込み。
 * アクション範囲（companionDaisyActionBegin/End）の中でだけ使うこと。
 */
class DaisyCalls {
    fun call(fn: Long, a0: Int = 0, a1: Int = 0, a2: Int = 0, a3: Int = 0): Long =
        NativeLib.companionDaisyCall(fn, a0.toLong(), a1.toLong(), a2.toLong(), a3.toLong())

    fun read(addr: Long, len: Int): ByteArray =
        NativeLib.companionDaisyReadAction(addr, len, -1) ?: ByteArray(0)

    /** GB のバンク指定読み（segment = バンク）。 */
    fun readSeg(addr: Long, len: Int, segment: Int): ByteArray =
        NativeLib.companionDaisyReadAction(addr, len, segment) ?: ByteArray(0)

    fun write(addr: Long, bytes: ByteArray): Boolean =
        runCatching { NativeLib.companionDaisyWrite(addr, bytes) }.getOrDefault(false)

    fun crc(addr: Long): Long = daisyCrc32(read(addr and 1L.inv(), 32))

    /** GB カートリッジ自身のバイト列（絶対 ROM オフセット）。原本 GameCalls.rom と同じ。 */
    fun rom(off: Long, len: Int): ByteArray? {
        val bank = (off / 0x4000).toInt()
        val addr = if (bank == 0) off else 0x4000 + (off % 0x4000)
        val b = NativeLib.companionDaisyReadAction(addr, len, bank) ?: return null
        return if (b.size == len) b else null
    }

    fun u8(addr: Long): Int = read(addr, 1).let { if (it.isEmpty()) 0 else it[0].toInt() and 0xFF }
    fun u16(addr: Long): Int = read(addr, 2).let { dbU16(it, 0) }
    fun u32(addr: Long): Long = read(addr, 4).let { dbU32(it, 0) }
}

fun daisyCrc32(b: ByteArray): Long {
    val c = CRC32()
    c.update(b)
    return c.value
}

// ================= テーブル（daisy/actions/<id>.json） =================

private fun JSONObject.longArr(key: String): LongArray {
    val a = optJSONArray(key) ?: return LongArray(0)
    return LongArray(a.length()) { a.optLong(it) }
}

private fun JSONObject.intSet(key: String): Set<Int> {
    val a = optJSONArray(key) ?: return emptySet()
    return (0 until a.length()).map { a.optInt(it) }.toSet()
}

class DaisyHealWarp(o: JSONObject) {
    val toHealLocation: Long = o.optLong("toHealLocation")
    val toMapWarp: Long = o.optLong("toMapWarp")
    val returnToField: Long = o.optLong("returnToField")
    val saveBlock2Ptr: Long = o.optLong("saveBlock2Ptr")
    val special: Map<Int, Int> = o.optJSONObject("special")?.let { s ->
        val m = HashMap<Int, Int>()
        val keys = s.keys()
        while (keys.hasNext()) { val k = keys.next(); m[k.toInt()] = s.optInt(k) }
        m
    } ?: emptyMap()
    val genderMapsec: Int = o.optInt("genderMapsec")
    val maleHeal: Int = o.optInt("maleHeal")
    val femaleHeal: Int = o.optInt("femaleHeal")
    val saveBlock2Static: Boolean = o.optBoolean("saveBlock2Static", false)
}

class DaisyFlySpots(o: JSONObject) {
    val addr: Long = o.optLong("addr")
    val count: Int = o.optInt("count")
    val stride: Int = o.optInt("stride")
}

class DaisyRegionMapPin(o: JSONObject) {
    val pointer: Long = o.optLong("pointer")
    val regionOffset: Int = o.optInt("regionOffset")
    val scratch: Long = o.optLong("scratch")
}

class DaisyFlyWithoutMove(o: JSONObject) {
    val flags: List<Int> = o.optJSONArray("flags")?.let { a -> (0 until a.length()).map { a.optInt(it) } } ?: emptyList()
    val hmItem: Int = o.optInt("hmItem")
    val canLearn: Long = o.optLong("canLearn")
    val canLearnCrc: Long = o.optLong("canLearnCrc")
}

class DaisyFlyFns(o: JSONObject) {
    val flagGet: Long = o.optLong("flagGet")
    val badgeFlag: Int = o.optInt("badgeFlag")
    val setUpFieldMoveFly: Long = o.optLong("setUpFieldMoveFly")
    val getMapsecType: Long = o.optLong("getMapsecType")
    val fadeScreen: Long = o.optLong("fadeScreen")
    val lockControls: Long = o.optLong("lockControls")
    val unlockControls: Long = o.optLong("unlockControls")
    val setFlyWarpDestination: Long = o.optLong("setFlyWarpDestination")
    val partyMenuSlotId: Long = o.optLong("partyMenuSlotId")
    val destinations: Long = o.optLong("destinations")
    val firstMapsec: Int = o.optInt("firstMapsec")
    val count: Int = o.optInt("count")
    val codeCrcs: LongArray = o.longArr("codeCrcs")
    val flyTypes: Set<Int> = o.intSet("flyTypes")
    val extraMapsecs: List<Int> = o.optJSONArray("extraMapsecs")?.let { a -> (0 until a.length()).map { a.optInt(it) } } ?: emptyList()
    val healWarp: DaisyHealWarp? = o.optJSONObject("healWarp")?.let { DaisyHealWarp(it) }
    val flyMove: Int = o.optInt("flyMove", 19)
    val getMapsecTypeAltCrc: Long? = if (o.has("getMapsecTypeAltCrc") && !o.isNull("getMapsecTypeAltCrc")) o.optLong("getMapsecTypeAltCrc") else null
    val monMoveField: Int = o.optInt("monMoveField", 13)
    val monEggField: Int = o.optInt("monEggField", 45)
    val mapHeader: Long = o.optLong("mapHeader")
    val spots: DaisyFlySpots? = o.optJSONObject("spots")?.let { DaisyFlySpots(it) }
    val regionMap: DaisyRegionMapPin? = o.optJSONObject("regionMap")?.let { DaisyRegionMapPin(it) }
    val withoutMove: DaisyFlyWithoutMove? = o.optJSONObject("withoutMove")?.let { DaisyFlyWithoutMove(it) }

    val functions: List<Long>
        get() = listOf(flagGet, setUpFieldMoveFly, getMapsecType, fadeScreen, lockControls, unlockControls) +
            (healWarp?.let { listOf(it.toHealLocation, it.toMapWarp, it.returnToField) } ?: listOf(setFlyWarpDestination))
}

class DaisyPartyFns(o: JSONObject) {
    val getMonData: Long = o.optLong("getMonData")
    val setMonData: Long = o.optLong("setMonData")
    val itemNoEffect: Long? = if (o.has("itemNoEffect") && !o.isNull("itemNoEffect")) o.optLong("itemNoEffect") else null
    val itemEffect: Long = o.optLong("itemEffect")
    val addBagItem: Long = o.optLong("addBagItem")
    val party: Long = o.optLong("party")
    val partyCount: Long = o.optLong("partyCount")
    val scratch: Long = o.optLong("scratch")
    val itemCount: Int = o.optInt("itemCount")
    val unholdablePockets: Set<Int> = o.intSet("unholdablePockets")
    val codeCrcs: LongArray = o.longArr("codeCrcs")
    val medicine: Set<Int> = o.intSet("medicine")
    val ppOneMove: Set<Int> = o.intSet("ppOneMove")
    val ppAllMoves: Set<Int> = o.intSet("ppAllMoves")
    val monStride: Int = o.optInt("monStride", 100)
    val mail: Set<Int> = o.intSet("mail")
    val hpUp: Int = o.optInt("hpUp", 63)
    val shedinja: Int = o.optInt("shedinja", 303)
    val useFuncs: LongArray = o.longArr("useFuncs")
    val monFieldShift: Int = o.optInt("monFieldShift")

    val functions: List<Long>
        get() = listOf(getMonData, setMonData, itemEffect, addBagItem).filter { it != 0L } +
            listOfNotNull(itemNoEffect)
    val usable: Set<Int> get() = medicine + ppOneMove + ppAllMoves
    val speciesField: Int get() = DAISY_MON_SPECIES + monFieldShift
    val heldItemField: Int get() = DAISY_MON_HELD_ITEM + monFieldShift
    val move1Field: Int get() = DAISY_MON_MOVE1 + monFieldShift
    val isEggField: Int get() = DAISY_MON_IS_EGG + monFieldShift
    val mailField: Int get() = DAISY_MON_MAIL + monFieldShift
}

class DaisyBoxSwapFns(o: JSONObject) {
    val boxMonToMon: Long = o.optLong("boxMonToMon")
    val boxMonRestorePP: Long = o.optLong("boxMonRestorePP")
    val getBoxMonData: Long = o.optLong("getBoxMonData")
    val storagePtr: Long = o.optLong("storagePtr")
    val codeCrcs: LongArray = o.longArr("codeCrcs")
    val staticStorage: Boolean = o.optBoolean("staticStorage", false)
}

class DaisyFieldFns(o: JSONObject) {
    val varGet: Long = o.optLong("varGet")
    val varSet: Long = o.optLong("varSet")
    val checkBagHasItem: Long = o.optLong("checkBagHasItem")
    val removeBagItem: Long = o.optLong("removeBagItem")
    val fieldControlsLocked: Long = o.optLong("fieldControlsLocked")
    val repelVar: Int = o.optInt("repelVar")
    val items: Long = o.optLong("items")
    val codeCrcs: LongArray = o.longArr("codeCrcs")
    val itemNameLen: Int = o.optInt("itemNameLen", 14)
    val itemParamOffset: Int? = if (o.has("itemParamOffset") && !o.isNull("itemParamOffset")) o.optInt("itemParamOffset") else null
    val repelClearVars: List<Int> = o.optJSONArray("repelClearVars")?.let { a -> (0 until a.length()).map { a.optInt(it) } } ?: emptyList()
    val lastRepelVar: Int = o.optInt("lastRepelVar")
    val bagActions: Boolean = o.optBoolean("bagActions", false)
    val repelItems: Set<Int> = o.intSet("repelItems")
    val repelLureBit: Int = o.optInt("repelLureBit")
    val classicFly: Boolean = o.optBoolean("classicFly", true)
    val party: DaisyPartyFns? = o.optJSONObject("party")?.let { DaisyPartyFns(it) }
    val fly: DaisyFlyFns? = o.optJSONObject("fly")?.let { DaisyFlyFns(it) }
    val boxSwap: DaisyBoxSwapFns? = o.optJSONObject("boxSwap")?.let { DaisyBoxSwapFns(it) }

    val functions: List<Long>
        get() = listOf(varGet, varSet, checkBagHasItem, removeBagItem, fieldControlsLocked).filter { it != 0L }
    val itemSize: Int get() = itemNameLen + 30
    val itemParamOff: Int get() = itemParamOffset ?: (itemNameLen + 5)
    val itemImportanceOff: Int get() = itemNameLen + 10
    val itemPocketOff: Int get() = itemNameLen + 12
    val itemFieldUseOff: Int get() = itemNameLen + 14

    fun repelSteps(v: Int): Int =
        if (repelLureBit != 0 && v and repelLureBit != 0) 0
        else v and (if (repelLureBit != 0) repelLureBit - 1 else 0xFFFF)
}

private const val DAISY_MON_PERSONALITY = 0
private const val DAISY_MON_SPECIES = 11
private const val DAISY_MON_HELD_ITEM = 12
private const val DAISY_MON_MOVE1 = 13
private const val DAISY_MON_IS_EGG = 45
private const val DAISY_MON_MAIL = 64

/** daisyJson の "actions"（{"candidates":[...]}）を候補テーブル列にする。 */
fun daisyActionCandidates(actions: JSONObject?): List<DaisyFieldFns> {
    val arr: JSONArray = actions?.optJSONArray("candidates") ?: return emptyList()
    return (0 until arr.length()).mapNotNull { i ->
        arr.optJSONObject(i)?.let { runCatching { DaisyFieldFns(it) }.getOrNull() }
    }
}

/** 原本 fieldItemCodeMatches: 関数群の先頭 32 バイトの CRC が表と一致するか。 */
fun daisyFieldItemCodeMatches(fns: DaisyFieldFns, read: (Long, Int) -> ByteArray): Boolean {
    val party = fns.party
    val all = fns.functions.zip(fns.codeCrcs.toList()) +
        (party?.let { it.functions.zip(it.codeCrcs.toList()) }.orEmpty())
    return all.all { (fn, crc) -> daisyCrc32(read(fn, 32)) == crc }
}

/** 原本 flyCodeMatches。 */
fun daisyFlyCodeMatches(fly: DaisyFlyFns, read: (Long, Int) -> ByteArray): Boolean =
    fly.functions.zip(fly.codeCrcs.toList()).all { (fn, crc) ->
        val got = daisyCrc32(read(fn, 32))
        got == crc || (fn == fly.getMapsecType && got == fly.getMapsecTypeAltCrc)
    } && fly.withoutMove.let { w -> w == null || daisyCrc32(read(w.canLearn, 32)) == w.canLearnCrc }

// ================= サポート導出（原本 fieldItemSupport の移植） =================

class DaisyFieldSupport(
    val fns: DaisyFieldFns,
    private val holdable: Set<Int>,
    private val usable: Set<Int> = fns.party?.usable.orEmpty() + fns.repelItems,
    val canFly: Boolean = false,
) {
    private val party = fns.party
    fun canUse(itemId: Int): Boolean = itemId in usable && (itemId in fns.repelItems || party != null)
    fun canGive(itemId: Int): Boolean = party != null && itemId in holdable
    fun picksMon(itemId: Int): Boolean = party != null && itemId in usable && itemId !in fns.repelItems
    fun picksMove(itemId: Int): Boolean = party != null && itemId in party.ppOneMove
    fun marked(itemId: Int): Boolean = party != null && (canUse(itemId) || canGive(itemId))
}

private fun daisyHoldableItems(fns: DaisyFieldFns, items: ByteArray): Set<Int> {
    val p = fns.party ?: return emptySet()
    // 取り込んだデータの itemSize が極端な値でも Int の巻き戻しで範囲確認を
    // すり抜けないよう、ずらし量の計算は Long で行う。itemSize が正でなければ
    // 項目は1つも収まらない
    val size = fns.itemSize.toLong()
    if (size <= 0L) return emptySet()
    val out = HashSet<Int>()
    var id = 1
    while (id < p.itemCount) {
        val o = id.toLong() * size
        // ずらし量は id とともに増えるだけなので、収まらなくなった時点で打ち切る
        if (o + size > items.size) break
        val imp = o + fns.itemImportanceOff
        val pocket = o + fns.itemPocketOff
        if (imp >= 0 && imp < items.size && pocket >= 0 && pocket < items.size &&
            items[imp.toInt()].toInt() == 0 &&
            (items[pocket.toInt()].toInt() and 0xFF) !in p.unholdablePockets && id !in p.mail
        ) out += id
        id++
    }
    return out
}

private fun daisyUsableItems(fns: DaisyFieldFns, items: ByteArray): Set<Int> {
    val p = fns.party ?: return fns.repelItems
    val all = p.usable + fns.repelItems
    if (p.useFuncs.isEmpty()) return all
    return all.filter { id ->
        val o = id * fns.itemSize + fns.itemFieldUseOff
        o + 4 <= items.size && (dbU32(items, o) and 0xFFFFFFFEL) in p.useFuncs.toList()
    }.toSet()
}

/** 原本 fieldItemSupport: 候補を順に試し、最初にコードが一致したものを返す。 */
fun daisyFieldItemSupport(fns: DaisyFieldFns, read: (Long, Int) -> ByteArray): DaisyFieldSupport? {
    if (!daisyFieldItemCodeMatches(fns, read)) return null
    val party = fns.party ?: return DaisyFieldSupport(
        fns, emptySet(), if (fns.bagActions) fns.repelItems else emptySet(),
    )
    val fly = fns.fly?.let { daisyFlyCodeMatches(it, read) } == true
    if (!fns.bagActions) {
        val repels = if (fns.repelItems != DAISY_REPEL_ITEMS && fns.checkBagHasItem != 0L &&
            fns.removeBagItem != 0L && fns.items != 0L
        ) fns.repelItems else emptySet()
        return DaisyFieldSupport(fns, emptySet(), repels, canFly = fly)
    }
    val items = read(fns.items, party.itemCount * fns.itemSize)
    return DaisyFieldSupport(fns, daisyHoldableItems(fns, items), daisyUsableItems(fns, items), canFly = fly)
}

/** 原本の既定の虫よけスプレー類（REPEL_ITEMS）。 */
val DAISY_REPEL_ITEMS: Set<Int> = setOf(86, 83, 84)

// ================= フィールド操作（原本 FieldItems.kt の移植） =================

enum class DaisyItemUseResult {
    USED, STILL_ACTIVE, NOT_NOW, NONE_LEFT, FAILED, IN_BATTLE, NO_EFFECT, GIVEN, BAG_FULL, PARTY_CHANGED,
}

data class DaisyItemUseOutcome(val result: DaisyItemUseResult, val steps: Int = 0, val swapped: Int = 0)

enum class DaisySlotVerdict { OK, NO_EFFECT, EGG, HOLDS_MAIL, HOLDS_IT, BAG_FULL }

data class DaisyPartyTarget(
    val slot: Int,
    val personality: Long,
    val heldItem: Int,
    val verdict: DaisySlotVerdict,
    val moves: List<Boolean> = emptyList(),
)

data class DaisyPartyTargets(val result: DaisyItemUseResult, val targets: List<DaisyPartyTarget> = emptyList())

/** フィールドで使う（虫よけスプレー類）。原本 useFieldItem の移植。 */
fun daisyUseFieldItem(fns: DaisyFieldFns, itemId: Int, busy: Boolean, g: DaisyCalls): DaisyItemUseOutcome {
    if (itemId !in fns.repelItems || !daisyFieldItemCodeMatches(fns, g::read)) return DaisyItemUseOutcome(DaisyItemUseResult.FAILED)
    if (busy || g.call(fns.fieldControlsLocked) != 0L) return DaisyItemUseOutcome(DaisyItemUseResult.NOT_NOW)
    if (fns.repelSteps(g.call(fns.varGet, fns.repelVar).toInt()) != 0) return DaisyItemUseOutcome(DaisyItemUseResult.STILL_ACTIVE)
    if (g.call(fns.checkBagHasItem, itemId, 1) != 1L) return DaisyItemUseOutcome(DaisyItemUseResult.NONE_LEFT)
    val steps = g.read(fns.items + itemId.toLong() * fns.itemSize + fns.itemParamOff, 1)[0].toInt() and 0xFF
    if (steps == 0) return DaisyItemUseOutcome(DaisyItemUseResult.FAILED)
    val sets = fns.repelClearVars.map { it to 0 } + (fns.repelVar to steps) +
        listOfNotNull(fns.lastRepelVar.takeIf { it != 0 }?.let { it to itemId })
    if (sets.any { (v, value) -> g.call(fns.varSet, v, value) < 0 } || g.call(fns.removeBagItem, itemId, 1) != 1L) {
        return DaisyItemUseOutcome(DaisyItemUseResult.FAILED)
    }
    return DaisyItemUseOutcome(DaisyItemUseResult.USED, steps)
}

private fun daisyPartyGate(fns: DaisyFieldFns, itemId: Int, allowed: Boolean, busy: Boolean, g: DaisyCalls): DaisyItemUseResult? = when {
    fns.party == null || !allowed || !daisyFieldItemCodeMatches(fns, g::read) -> DaisyItemUseResult.FAILED
    busy || g.call(fns.fieldControlsLocked) != 0L -> DaisyItemUseResult.NOT_NOW
    g.call(fns.checkBagHasItem, itemId, 1) != 1L -> DaisyItemUseResult.NONE_LEFT
    else -> null
}

private fun DaisyPartyFns.mon(slot: Int) = (party + slot * monStride).toInt()

private fun DaisyPartyFns.get(g: DaisyCalls, slot: Int, field: Int): Long =
    g.call(getMonData, mon(slot), field).also { if (it < 0) throw IllegalStateException("GetMonData didn't return") }

private fun DaisyPartyFns.helps(g: DaisyCalls, itemId: Int, slot: Int, move: Int): Boolean {
    if (itemId == hpUp && get(g, slot, speciesField) == shedinja.toLong()) return false
    itemNoEffect?.let { return g.call(it, mon(slot), itemId, slot, move) == 0L }
    val saved = g.read(mon(slot).toLong() and 0xFFFFFFFFL, monStride)
    return try {
        g.call(itemEffect, mon(slot), itemId, slot, move) == 0L
    } finally {
        if (!g.write(mon(slot).toLong() and 0xFFFFFFFFL, saved)) throw IllegalStateException("couldn't put the Pokémon back")
    }
}

/** 使う/持たせるの対象一覧。原本 partyTargets の移植。 */
fun daisyPartyTargets(support: DaisyFieldSupport, itemId: Int, give: Boolean, busy: Boolean, g: DaisyCalls): DaisyPartyTargets {
    val fns = support.fns
    daisyPartyGate(fns, itemId, if (give) support.canGive(itemId) else support.picksMon(itemId), busy, g)?.let { return DaisyPartyTargets(it) }
    val p = fns.party!!
    return runCatching {
        val count = (g.read(p.partyCount, 1)[0].toInt() and 0xFF).coerceAtMost(6)
        DaisyPartyTargets(DaisyItemUseResult.USED, (0 until count).map { slot ->
            val personality = p.get(g, slot, DAISY_MON_PERSONALITY)
            val held = p.get(g, slot, p.heldItemField).toInt()
            val egg = p.get(g, slot, p.isEggField) != 0L
            when {
                egg -> DaisyPartyTarget(slot, personality, held, DaisySlotVerdict.EGG)
                give && held in p.mail -> DaisyPartyTarget(slot, personality, held, DaisySlotVerdict.HOLDS_MAIL)
                give && held == itemId -> DaisyPartyTarget(slot, personality, held, DaisySlotVerdict.HOLDS_IT)
                give -> DaisyPartyTarget(slot, personality, held, DaisySlotVerdict.OK)
                itemId in p.ppOneMove -> {
                    val moves = (0 until 4).map { m -> p.get(g, slot, p.move1Field + m) != 0L && p.helps(g, itemId, slot, m) }
                    DaisyPartyTarget(slot, personality, held, if (moves.any { it }) DaisySlotVerdict.OK else DaisySlotVerdict.NO_EFFECT, moves)
                }
                else -> DaisyPartyTarget(slot, personality, held, if (p.helps(g, itemId, slot, 0)) DaisySlotVerdict.OK else DaisySlotVerdict.NO_EFFECT)
            }
        })
    }.getOrElse { DaisyPartyTargets(DaisyItemUseResult.FAILED) }
}

private fun DaisyPartyFns.stillThere(g: DaisyCalls, slot: Int, personality: Long): Boolean =
    slot in 0 until (g.read(partyCount, 1)[0].toInt() and 0xFF) &&
        get(g, slot, DAISY_MON_PERSONALITY) == personality && get(g, slot, isEggField) == 0L

/** 薬・PP アイテムを使う。原本 useOnMon の移植。 */
fun daisyUseOnMon(support: DaisyFieldSupport, itemId: Int, target: DaisyPartyTarget, move: Int, busy: Boolean, g: DaisyCalls): DaisyItemUseOutcome {
    val fns = support.fns
    daisyPartyGate(fns, itemId, support.picksMon(itemId), busy, g)?.let { return DaisyItemUseOutcome(it) }
    val p = fns.party!!
    return runCatching {
        val slot = target.slot
        val m = if (itemId in p.ppOneMove) move.coerceIn(0, 3) else 0
        when {
            !p.stillThere(g, slot, target.personality) -> DaisyItemUseOutcome(DaisyItemUseResult.PARTY_CHANGED)
            !p.helps(g, itemId, slot, m) -> DaisyItemUseOutcome(DaisyItemUseResult.NO_EFFECT)
            g.call(p.itemEffect, p.mon(slot), itemId, slot, m) != 0L -> DaisyItemUseOutcome(DaisyItemUseResult.NO_EFFECT)
            g.call(fns.removeBagItem, itemId, 1) != 1L -> DaisyItemUseOutcome(DaisyItemUseResult.FAILED)
            else -> DaisyItemUseOutcome(DaisyItemUseResult.USED)
        }
    }.getOrElse { DaisyItemUseOutcome(DaisyItemUseResult.FAILED) }
}

private fun daisySetHeldItem(p: DaisyPartyFns, g: DaisyCalls, slot: Int, item: Int): Boolean = runCatching {
    val before = g.read(p.scratch, 2)
    if (!g.write(p.scratch, byteArrayOf(item.toByte(), (item shr 8).toByte()))) return false
    val called = g.call(p.setMonData, p.mon(slot), p.heldItemField, p.scratch.toInt())
    g.write(p.scratch, before)
    called >= 0 && p.get(g, slot, p.heldItemField) == item.toLong()
}.getOrDefault(false)

/** 持たせる。原本 giveToMon の移植（失敗時はバッグと手持ちを元に戻す）。 */
fun daisyGiveToMon(support: DaisyFieldSupport, itemId: Int, target: DaisyPartyTarget, busy: Boolean, g: DaisyCalls): DaisyItemUseOutcome {
    val fns = support.fns
    daisyPartyGate(fns, itemId, support.canGive(itemId), busy, g)?.let { return DaisyItemUseOutcome(it) }
    val p = fns.party!!
    val slot = target.slot
    val old = runCatching {
        if (!p.stillThere(g, slot, target.personality)) return DaisyItemUseOutcome(DaisyItemUseResult.PARTY_CHANGED)
        p.get(g, slot, p.heldItemField).toInt()
    }.getOrElse { return DaisyItemUseOutcome(DaisyItemUseResult.FAILED) }
    if (old in p.mail) return DaisyItemUseOutcome(DaisyItemUseResult.FAILED)
    if (old == itemId) return DaisyItemUseOutcome(DaisyItemUseResult.NO_EFFECT)
    if (g.call(fns.removeBagItem, itemId, 1) != 1L) return DaisyItemUseOutcome(DaisyItemUseResult.NONE_LEFT)
    if (old != 0 && g.call(p.addBagItem, old, 1) != 1L) {
        g.call(p.addBagItem, itemId, 1)
        return DaisyItemUseOutcome(DaisyItemUseResult.BAG_FULL)
    }
    if (daisySetHeldItem(p, g, slot, itemId)) return DaisyItemUseOutcome(DaisyItemUseResult.GIVEN, swapped = old)
    if (old != 0 && g.call(fns.removeBagItem, old, 1) == 1L) daisySetHeldItem(p, g, slot, old)
    g.call(p.addBagItem, itemId, 1)
    return DaisyItemUseOutcome(DaisyItemUseResult.FAILED)
}

// ================= ボックス出し入れ（原本 BoxSwap.kt の移植） =================

enum class DaisyBoxSwapResult { SWAPPED, NOT_NOW, IN_BATTLE, CHANGED, HOLDS_MAIL, LAST_MON, PARTY_FULL, BOX_FULL, FAILED }

private const val DAISY_MON_SIZE = 100
private const val DAISY_BOX_MON = 80
private const val DAISY_HP_OFF = 0x56
private const val DAISY_BOXES = 14
private const val DAISY_SLOTS = 30
private const val DAISY_PARTY_MAX = 6

private class DaisyBoxMove(val fields: DaisyFieldFns, val p: DaisyPartyFns, val fns: DaisyBoxSwapFns, val g: DaisyCalls) {
    fun u32(addr: Long) = g.read(addr, 4).let { b -> b.indices.fold(0L) { acc, i -> acc or ((b[i].toLong() and 0xFF) shl (8 * i)) } }
    fun partyMon(i: Int) = p.party + i.toLong() * DAISY_MON_SIZE
    fun mon(i: Int, field: Int) = g.call(p.getMonData, partyMon(i).toInt(), field).also { if (it < 0) throw IllegalStateException("GetMonData didn't return") }
    fun boxed(addr: Long, field: Int) = g.call(fns.getBoxMonData, addr.toInt(), field).also { if (it < 0) throw IllegalStateException("GetBoxMonData didn't return") }
    val count get() = (g.read(p.partyCount, 1)[0].toInt() and 0xFF).coerceAtMost(DAISY_PARTY_MAX)

    fun boxMon(box: Int, slot: Int): Long? {
        val storage = if (fns.staticStorage) fns.storagePtr else u32(fns.storagePtr)
        if (storage !in 0x02000000L until 0x02040000L) return null
        return storage + 4 + (box * DAISY_SLOTS + slot).toLong() * DAISY_BOX_MON
    }

    fun holdsMail(i: Int) = mon(i, DAISY_MON_HELD_ITEM).toInt() in p.mail

    fun fighterLeft(without: Int) = (0 until count).any { i ->
        i != without && mon(i, DAISY_MON_SPECIES) != 0L && mon(i, DAISY_MON_IS_EGG) == 0L &&
            g.read(partyMon(i) + DAISY_HP_OFF, 2).let { (it[0].toInt() and 0xFF) or ((it[1].toInt() and 0xFF) shl 8) } > 0
    }
}

private fun daisyBoxMove(
    fields: DaisyFieldFns, fns: DaisyBoxSwapFns, busy: Boolean, g: DaisyCalls,
    move: DaisyBoxMove.() -> DaisyBoxSwapResult,
): DaisyBoxSwapResult {
    val p = fields.party ?: return DaisyBoxSwapResult.FAILED
    val crcs = fns.codeCrcs.zip(listOf(fns.boxMonToMon, fns.boxMonRestorePP, fns.getBoxMonData))
    if (!daisyFieldItemCodeMatches(fields, g::read) ||
        crcs.any { (crc, fn) -> daisyCrc32(g.read(fn, 32)) != crc }
    ) return DaisyBoxSwapResult.FAILED
    if (busy || g.call(fields.fieldControlsLocked) != 0L) return DaisyBoxSwapResult.NOT_NOW
    return runCatching { DaisyBoxMove(fields, p, fns, g).move() }.getOrElse { DaisyBoxSwapResult.FAILED }
}

/** 交換: ボックスの1匹と手持ちの1匹を入れ替える。原本 swapWithBox の移植。 */
fun daisySwapWithBox(
    fields: DaisyFieldFns, fns: DaisyBoxSwapFns, box: Int, slot: Int, boxPersonality: Long,
    partySlot: Int, partyPersonality: Long, busy: Boolean, g: DaisyCalls,
): DaisyBoxSwapResult {
    @Suppress("NAME_SHADOWING") val boxPersonality = boxPersonality and 0xFFFFFFFFL
    @Suppress("NAME_SHADOWING") val partyPersonality = partyPersonality and 0xFFFFFFFFL
    if (box !in 0 until DAISY_BOXES || slot !in 0 until DAISY_SLOTS) return DaisyBoxSwapResult.FAILED
    return daisyBoxMove(fields, fns, busy, g) {
        val boxMon = boxMon(box, slot) ?: return@daisyBoxMove DaisyBoxSwapResult.FAILED
        val count = count
        if (partySlot !in 0 until count || mon(partySlot, DAISY_MON_PERSONALITY) != partyPersonality ||
            boxed(boxMon, DAISY_MON_SPECIES) == 0L || boxed(boxMon, DAISY_MON_PERSONALITY) != boxPersonality
        ) return@daisyBoxMove DaisyBoxSwapResult.CHANGED
        if (holdsMail(partySlot)) return@daisyBoxMove DaisyBoxSwapResult.HOLDS_MAIL
        if (boxed(boxMon, DAISY_MON_IS_EGG) != 0L && !fighterLeft(partySlot)) return@daisyBoxMove DaisyBoxSwapResult.LAST_MON

        val partyBefore = g.read(partyMon(partySlot), DAISY_MON_SIZE)
        val boxBefore = g.read(boxMon, DAISY_BOX_MON)
        if (partyBefore.size != DAISY_MON_SIZE || boxBefore.size != DAISY_BOX_MON) return@daisyBoxMove DaisyBoxSwapResult.FAILED
        fun putBack(): DaisyBoxSwapResult {
            g.write(partyMon(partySlot), partyBefore)
            g.write(boxMon, boxBefore)
            return DaisyBoxSwapResult.FAILED
        }
        if (g.call(fns.boxMonToMon, boxMon.toInt(), partyMon(partySlot).toInt()) < 0) return@daisyBoxMove putBack()
        if (!g.write(boxMon, partyBefore.copyOfRange(0, DAISY_BOX_MON))) return@daisyBoxMove putBack()
        if (g.call(fns.boxMonRestorePP, boxMon.toInt()) < 0) return@daisyBoxMove putBack()
        if (mon(partySlot, DAISY_MON_PERSONALITY) != boxPersonality || boxed(boxMon, DAISY_MON_PERSONALITY) != partyPersonality) return@daisyBoxMove putBack()
        DaisyBoxSwapResult.SWAPPED
    }
}

/** 預ける: 手持ちの1匹をボックスの最初の空きへ。原本 depositToBox の移植。 */
fun daisyDepositToBox(
    fields: DaisyFieldFns, fns: DaisyBoxSwapFns, partySlot: Int, partyPersonality: Long,
    box: Int, busy: Boolean, g: DaisyCalls,
): DaisyBoxSwapResult {
    @Suppress("NAME_SHADOWING") val partyPersonality = partyPersonality and 0xFFFFFFFFL
    if (box !in 0 until DAISY_BOXES) return DaisyBoxSwapResult.FAILED
    return daisyBoxMove(fields, fns, busy, g) {
        val count = count
        if (partySlot !in 0 until count || mon(partySlot, DAISY_MON_PERSONALITY) != partyPersonality) return@daisyBoxMove DaisyBoxSwapResult.CHANGED
        if (count <= 1 || !fighterLeft(partySlot)) return@daisyBoxMove DaisyBoxSwapResult.LAST_MON
        if (holdsMail(partySlot)) return@daisyBoxMove DaisyBoxSwapResult.HOLDS_MAIL
        boxMon(box, 0) ?: return@daisyBoxMove DaisyBoxSwapResult.FAILED
        val slot = (0 until DAISY_SLOTS).firstOrNull { s -> boxed(boxMon(box, s)!!, DAISY_MON_SPECIES) == 0L }
            ?: return@daisyBoxMove DaisyBoxSwapResult.BOX_FULL
        val boxMon = boxMon(box, slot)!!

        val partyBefore = g.read(p.party, count * DAISY_MON_SIZE)
        val boxBefore = g.read(boxMon, DAISY_BOX_MON)
        if (partyBefore.size != count * DAISY_MON_SIZE || boxBefore.size != DAISY_BOX_MON) return@daisyBoxMove DaisyBoxSwapResult.FAILED
        fun putBack(): DaisyBoxSwapResult {
            g.write(p.party, partyBefore)
            g.write(boxMon, boxBefore)
            g.write(p.partyCount, byteArrayOf(count.toByte()))
            return DaisyBoxSwapResult.FAILED
        }
        val leaving = partyBefore.copyOfRange(partySlot * DAISY_MON_SIZE, (partySlot + 1) * DAISY_MON_SIZE)
        val compacted = partyBefore.copyOfRange(0, partySlot * DAISY_MON_SIZE) +
            partyBefore.copyOfRange((partySlot + 1) * DAISY_MON_SIZE, count * DAISY_MON_SIZE) + ByteArray(DAISY_MON_SIZE)
        if (!g.write(boxMon, leaving.copyOfRange(0, DAISY_BOX_MON))) return@daisyBoxMove putBack()
        if (g.call(fns.boxMonRestorePP, boxMon.toInt()) < 0) return@daisyBoxMove putBack()
        if (boxed(boxMon, DAISY_MON_PERSONALITY) != partyPersonality) return@daisyBoxMove putBack()
        if (!g.write(p.party, compacted) || !g.write(p.partyCount, byteArrayOf((count - 1).toByte()))) return@daisyBoxMove putBack()
        if (this.count != count - 1 || mon(count - 1, DAISY_MON_SPECIES) != 0L) return@daisyBoxMove putBack()
        DaisyBoxSwapResult.SWAPPED
    }
}

/** 連れてくる: ボックスの1匹を手持ちの空きへ。原本 withdrawFromBox の移植。 */
fun daisyWithdrawFromBox(
    fields: DaisyFieldFns, fns: DaisyBoxSwapFns, box: Int, slot: Int, boxPersonality: Long,
    busy: Boolean, g: DaisyCalls,
): DaisyBoxSwapResult {
    @Suppress("NAME_SHADOWING") val boxPersonality = boxPersonality and 0xFFFFFFFFL
    if (box !in 0 until DAISY_BOXES || slot !in 0 until DAISY_SLOTS) return DaisyBoxSwapResult.FAILED
    return daisyBoxMove(fields, fns, busy, g) {
        val boxMon = boxMon(box, slot) ?: return@daisyBoxMove DaisyBoxSwapResult.FAILED
        val count = count
        if (boxed(boxMon, DAISY_MON_SPECIES) == 0L || boxed(boxMon, DAISY_MON_PERSONALITY) != boxPersonality) return@daisyBoxMove DaisyBoxSwapResult.CHANGED
        if (count >= DAISY_PARTY_MAX) return@daisyBoxMove DaisyBoxSwapResult.PARTY_FULL

        val partyBefore = g.read(partyMon(count), DAISY_MON_SIZE)
        val boxBefore = g.read(boxMon, DAISY_BOX_MON)
        if (partyBefore.size != DAISY_MON_SIZE || boxBefore.size != DAISY_BOX_MON) return@daisyBoxMove DaisyBoxSwapResult.FAILED
        fun putBack(): DaisyBoxSwapResult {
            g.write(partyMon(count), partyBefore)
            g.write(boxMon, boxBefore)
            g.write(p.partyCount, byteArrayOf(count.toByte()))
            return DaisyBoxSwapResult.FAILED
        }
        if (g.call(fns.boxMonToMon, boxMon.toInt(), partyMon(count).toInt()) < 0) return@daisyBoxMove putBack()
        if (mon(count, DAISY_MON_PERSONALITY) != boxPersonality) return@daisyBoxMove putBack()
        if (!g.write(boxMon, ByteArray(DAISY_BOX_MON)) || !g.write(p.partyCount, byteArrayOf((count + 1).toByte()))) return@daisyBoxMove putBack()
        if (this.count != count + 1 || boxed(boxMon, DAISY_MON_SPECIES) != 0L) return@daisyBoxMove putBack()
        DaisyBoxSwapResult.SWAPPED
    }
}

enum class DaisyBoxSortResult { SORTED, NOT_NOW, IN_BATTLE, EMPTY, FAILED }

/**
 * 並べ替え: 全ボックスを図鑑番号順に詰め直す。原本 sortBoxes の移植。
 * [decode] は80バイト記録→（種族, レベル）（読めなければ null）、[dexOf] は種族→図鑑番号（0=不明）。
 */
fun daisySortBoxes(
    fields: DaisyFieldFns, fns: DaisyBoxSwapFns, busy: Boolean, g: DaisyCalls,
    decode: (ByteArray, Int) -> Pair<Int, Int>?,
    dexOf: (Int) -> Int,
): DaisyBoxSortResult {
    val crcs = fns.codeCrcs.zip(listOf(fns.boxMonToMon, fns.boxMonRestorePP, fns.getBoxMonData))
    if (!daisyFieldItemCodeMatches(fields, g::read) ||
        crcs.any { (crc, fn) -> daisyCrc32(g.read(fn, 32)) != crc }
    ) return DaisyBoxSortResult.FAILED
    if (busy || g.call(fields.fieldControlsLocked) != 0L) return DaisyBoxSortResult.NOT_NOW
    return runCatching {
        val storage = if (fns.staticStorage) fns.storagePtr else g.u32(fns.storagePtr)
        if (storage !in 0x02000000L until 0x02040000L) return@runCatching DaisyBoxSortResult.FAILED
        val at = storage + 4
        val total = DAISY_BOXES * DAISY_SLOTS
        val before = g.read(at, total * DAISY_BOX_MON)
        if (before.size != total * DAISY_BOX_MON) return@runCatching DaisyBoxSortResult.FAILED
        val mons = ArrayList<ByteArray>()
        for (i in 0 until total) {
            val rec = before.copyOfRange(i * DAISY_BOX_MON, (i + 1) * DAISY_BOX_MON)
            if (rec.any { it.toInt() != 0 }) mons += rec
        }
        if (mons.isEmpty()) return@runCatching DaisyBoxSortResult.EMPTY
        val keyed = mons.map { rec ->
            val mon = decode(rec, 0)
            val key = mon?.first?.let { sp -> dexOf(sp).takeIf { it > 0 } ?: sp } ?: Int.MAX_VALUE
            Triple(rec, key, mon?.second ?: Int.MAX_VALUE)
        }
        val sorted = keyed.sortedWith(compareBy({ it.second }, { it.third })).map { it.first }
        val after = ByteArray(total * DAISY_BOX_MON)
        sorted.forEachIndexed { i, rec -> rec.copyInto(after, i * DAISY_BOX_MON) }
        if (after.contentEquals(before)) return@runCatching DaisyBoxSortResult.SORTED
        if (!g.write(at, after)) {
            g.write(at, before)
            return@runCatching DaisyBoxSortResult.FAILED
        }
        val back = g.read(at, total * DAISY_BOX_MON)
        if (!back.contentEquals(after)) {
            g.write(at, before)
            return@runCatching DaisyBoxSortResult.FAILED
        }
        DaisyBoxSortResult.SORTED
    }.getOrElse { DaisyBoxSortResult.FAILED }
}

// ================= そらをとぶ（第3世代。原本 Fly.kt の移植） =================

enum class DaisyFlyResult { OK, NOT_NOW, NO_BADGE, IN_BATTLE, CANT_FLY_HERE, PARTNER, NO_FLYER, NO_ROUTE, FAILED }

data class DaisyFlyTargets(
    val result: DaisyFlyResult,
    val destinations: List<Int> = emptyList(),
    val flyerSlot: Int = -1,
    val flyerPersonality: Long = 0,
)

/** そらをとぶのフェードが黒に届くまでのフレーム数（原本 FLY_FADE_FRAMES）。 */
const val DAISY_FLY_FADE_FRAMES = 30

private fun daisyFlyer(fns: DaisyFieldFns, fly: DaisyFlyFns, g: DaisyCalls): Pair<Int, Long>? {
    val p = fns.party ?: return null
    val count = (g.read(p.partyCount, 1)[0].toInt() and 0xFF).coerceAtMost(6)
    val mons = ArrayList<Int>()
    for (slot in 0 until count) {
        val mon = (p.party + slot * p.monStride).toInt()
        if (g.call(p.getMonData, mon, fly.monEggField) != 0L) continue
        mons += slot
        if ((0 until 4).any { g.call(p.getMonData, mon, fly.monMoveField + it) == fly.flyMove.toLong() }) {
            return slot to g.call(p.getMonData, mon, DAISY_MON_PERSONALITY)
        }
    }
    // 原本は withoutMove（CFRU の道具判定）と HmFree（秘伝不要モード）も見る。
    // HmFree は当アプリに無いモードなので対象外。withoutMove は原本どおり。
    val slot = fly.withoutMove?.let { w -> daisyWithoutMoveFlyer(fns, w, mons, g) } ?: return null
    return slot to g.call(p.getMonData, (p.party + slot * p.monStride).toInt(), DAISY_MON_PERSONALITY)
}

private fun daisyWithoutMoveFlyer(fns: DaisyFieldFns, w: DaisyFlyWithoutMove, slots: List<Int>, g: DaisyCalls): Int? {
    val p = fns.party ?: return null
    if (w.flags.any { g.call(fns.fly!!.flagGet, it) != 0L }) return slots.firstOrNull()
    if (fns.checkBagHasItem == 0L || g.call(fns.checkBagHasItem, w.hmItem, 1) == 0L) return null
    return slots.firstOrNull { g.call(w.canLearn, (p.party + it * p.monStride).toInt(), w.hmItem, 0) == 0L }
}

private fun daisyMayFlyHere(fly: DaisyFlyFns, g: DaisyCalls): Long =
    if (fly.mapHeader != 0L) g.call(fly.setUpFieldMoveFly, g.read(fly.mapHeader + 0x17, 1)[0].toInt() and 0xFF)
    else g.call(fly.setUpFieldMoveFly)

private fun daisyFlyGate(fns: DaisyFieldFns, fly: DaisyFlyFns, busy: Boolean, g: DaisyCalls): DaisyFlyResult? = when {
    !daisyFieldItemCodeMatches(fns, g::read) || !daisyFlyCodeMatches(fly, g::read) -> DaisyFlyResult.FAILED
    busy || g.call(fns.fieldControlsLocked) != 0L -> DaisyFlyResult.NOT_NOW
    g.call(fly.flagGet, fly.badgeFlag) != 1L -> DaisyFlyResult.NO_BADGE
    daisyMayFlyHere(fly, g) != 1L -> DaisyFlyResult.CANT_FLY_HERE
    else -> null
}

private fun daisyFlySections(fly: DaisyFlyFns, g: DaisyCalls): List<Int> {
    fly.spots?.let { s ->
        val t = g.read(s.addr, s.count * s.stride)
        return (0 until s.count).map { t[it * s.stride].toInt() and 0xFF }.distinct()
    }
    val table = g.read(fly.destinations, fly.count * 3)
    return (0 until fly.count).filter { i ->
        (table[i * 3].toInt() or table[i * 3 + 1].toInt() or table[i * 3 + 2].toInt()) != 0
    }.map { fly.firstMapsec + it } + fly.extraMapsecs
}

/** そらをとぶの行き先一覧と運ぶポケモン。原本 flyTargets の移植。 */
fun daisyFlyTargets(fns: DaisyFieldFns, busy: Boolean, g: DaisyCalls): DaisyFlyTargets {
    val fly = fns.fly ?: return DaisyFlyTargets(DaisyFlyResult.FAILED)
    return runCatching {
        daisyFlyGate(fns, fly, busy, g)?.let { return DaisyFlyTargets(it) }
        val (slot, personality) = daisyFlyer(fns, fly, g) ?: return DaisyFlyTargets(DaisyFlyResult.NO_FLYER)
        val towns = daisyFlySections(fly, g).filter { g.call(fly.getMapsecType, it).toInt() in fly.flyTypes }
        DaisyFlyTargets(DaisyFlyResult.OK, towns, slot, personality)
    }.getOrElse { DaisyFlyTargets(DaisyFlyResult.FAILED) }
}

/** そらをとぶ開始（フェードまで）。原本 flyStart の移植。 */
fun daisyFlyStart(fns: DaisyFieldFns, mapsec: Int, target: DaisyFlyTargets, busy: Boolean, g: DaisyCalls): DaisyFlyResult {
    val fly = fns.fly ?: return DaisyFlyResult.FAILED
    return runCatching {
        daisyFlyGate(fns, fly, busy, g)?.let { return it }
        val known = if (fly.spots != null) mapsec in daisyFlySections(fly, g)
        else mapsec - fly.firstMapsec in 0 until fly.count || mapsec in fly.extraMapsecs
        if (!known || g.call(fly.getMapsecType, mapsec).toInt() !in fly.flyTypes) return DaisyFlyResult.FAILED
        val (slot, personality) = daisyFlyer(fns, fly, g) ?: return DaisyFlyResult.NO_FLYER
        if (slot != target.flyerSlot || personality != target.flyerPersonality) return DaisyFlyResult.NO_FLYER
        g.call(fly.lockControls)
        g.call(fly.fadeScreen, 1, 0)
        DaisyFlyResult.OK
    }.getOrElse { DaisyFlyResult.FAILED }
}

private fun daisyPinned(pin: DaisyRegionMapPin?, g: DaisyCalls, block: () -> Boolean): Boolean {
    if (pin == null) return block()
    fun word(v: Long) = ByteArray(4) { (v shr (8 * it)).toByte() }
    val old = g.read(pin.pointer, 4)
    g.write(pin.scratch, byteArrayOf(0))
    g.write(pin.pointer, word(pin.scratch - pin.regionOffset))
    try {
        return block()
    } finally {
        g.write(pin.pointer, old)
    }
}

private fun daisyWarp(fly: DaisyFlyFns, mapsec: Int, g: DaisyCalls): Boolean {
    val h = fly.healWarp ?: return daisyPinned(fly.regionMap, g) { g.call(fly.setFlyWarpDestination, mapsec) >= 0 }
    fun u32(a: Long) = g.read(a, 4).let { b -> (0..3).fold(0L) { v, i -> v or ((b[i].toLong() and 0xFF) shl (8 * i)) } }
    val i = mapsec - fly.firstMapsec
    val entry = if (i in 0 until fly.count) g.read(fly.destinations + i * 3, 3).map { it.toInt() and 0xFF } else listOf(0, 0, 0)
    val heal = h.special[mapsec] ?: if (mapsec == h.genderMapsec) {
        val block = if (h.saveBlock2Static) h.saveBlock2Ptr else u32(h.saveBlock2Ptr)
        if (g.read(block + 8, 1)[0].toInt() == 0) h.maleHeal else h.femaleHeal
    } else entry[2]
    val ok = if (heal != 0) g.call(h.toHealLocation, heal) >= 0
    else entry[0] or entry[1] != 0 && g.call(h.toMapWarp, entry[0], entry[1], -1) >= 0
    return ok && g.call(h.returnToField) >= 0
}

/** そらをとぶの後半（ワープ実行）。原本 flyFinish の移植。[leftField] の間は何もしない。 */
fun daisyFlyFinish(fns: DaisyFieldFns, mapsec: Int, target: DaisyFlyTargets, g: DaisyCalls, leftField: Boolean = false): Boolean {
    val fly = fns.fly ?: return false
    if (leftField) return false
    val ok = runCatching {
        g.write(fly.partyMenuSlotId, byteArrayOf(target.flyerSlot.toByte())) && daisyWarp(fly, mapsec, g)
    }.getOrDefault(false)
    if (!ok) runCatching { g.call(fly.fadeScreen, 0, 0); g.call(fly.unlockControls) }
    return ok
}

// ================= そらをとぶ（第1・第2世代。原本 GbField.kt の移植） =================

/** GB の読み書き: アドレスが 0xFFFF を超えれば wramx 符号化（バンク<<16|オフセット）。 */
private fun DaisyCalls.gbRead(addr: Long, len: Int): ByteArray =
    if (addr > 0xFFFF) readSeg(addr and 0xFFFF, len, (addr ushr 16).toInt()) else read(addr, len)

private fun DaisyCalls.gbU8(addr: Long): Int = gbRead(addr, 1).let { if (it.isEmpty()) 0 else it[0].toInt() and 0xFF }

private fun DaisyCalls.gbPut(addr: Long, vararg v: Int) {
    write(addr, ByteArray(v.size) { v[it].toByte() })
}

private fun daisyHexBytes(hex: String): ByteArray =
    hex.chunked(2).map { it.toInt(16).toByte() }.toByteArray()

/**
 * 原本 GbField: ゲーム自身の取り方で飛ぶ（第1世代はフラグ書き込み、第2世代はスクリプトキュー）。
 * PC anywhere と野生エンカウント保持は対象外のため含まない。
 */
sealed class DaisyGbField {
    protected abstract val signatures: List<Pair<Long, String>>

    fun codeMatches(rom: (Long, Int) -> ByteArray?): Boolean = signatures.all { (off, hex) ->
        val want = daisyHexBytes(hex)
        rom(off, want.size)?.contentEquals(want) == true
    }

    abstract fun flyTargets(g: DaisyCalls): DaisyFlyTargets
    abstract fun fly(mapsec: Int, targets: DaisyFlyTargets, g: DaisyCalls): DaisyFlyResult

    /** fly の数フレーム後: ゲームが受け取ったか。受け取っていなければ取り下げる。 */
    open fun taken(g: DaisyCalls): Boolean = true

    class Gen1(
        private val walkCounter: Long,
        private val flags5: Long,
        private val inBattle: Long,
        private val badges: Long,
        private val tileset: Long,
        private val townsVisited: Long,
        private val destination: Long,
        private val flags6: Long,
        private val pikachuFlags: Long,
        private val pikachuImage: Long,
        private val partyCount: Long,
        private val partyMoves: Long,
        private val curMap: Long,
        override val signatures: List<Pair<Long, String>>,
        private val flySlots: List<Pair<Int, Int>>? = null,
        private val flyWarpMap: Map<Int, Int> = emptyMap(),
        private val flyMaps: Set<Int> = emptySet(),
        private val noFlyMaps: Set<Int> = emptySet(),
    ) : DaisyGbField() {
        private val flags7 = flags6 + 1

        private fun free(g: DaisyCalls) = g.gbU8(walkCounter) == 0 && g.gbU8(walkCounter - 1) and 1 == 0 &&
            g.gbU8(JOY_IGNORE) == 0 && g.gbU8(flags5) and 0xA0 == 0 && g.gbU8(inBattle) == 0 &&
            g.gbU8(flags6) and 0x1C == 0

        private fun flyer(g: DaisyCalls): Int {
            val n = g.gbU8(partyCount).coerceAtMost(6)
            return (0 until n).firstOrNull { i ->
                g.gbRead(partyMoves + i * PARTY_MON_SIZE, 4).any { (it.toInt() and 0xFF) == DAISY_FLY_MOVE_ID }
            } ?: -1
        }

        override fun flyTargets(g: DaisyCalls): DaisyFlyTargets {
            if (!free(g)) return DaisyFlyTargets(DaisyFlyResult.NOT_NOW)
            if (g.gbU8(badges) and 0x04 == 0) return DaisyFlyTargets(DaisyFlyResult.NO_BADGE)
            val map = g.gbU8(curMap)
            if (map in noFlyMaps || map !in flyMaps && g.gbU8(tileset) !in setOf(0, 23)) return DaisyFlyTargets(DaisyFlyResult.CANT_FLY_HERE)
            val slot = flyer(g).takeIf { it >= 0 } ?: return DaisyFlyTargets(DaisyFlyResult.NO_FLYER)
            val v = g.gbRead(townsVisited, 2).let { (it[0].toInt() and 0xFF) or ((it[1].toInt() and 0xFF) shl 8) }
            val listed = flySlots?.filter { (bit, _) -> v shr bit and 1 != 0 }?.map { it.second }
                ?: (0 until NUM_CITY_MAPS).filter { v shr it and 1 != 0 }
            return DaisyFlyTargets(DaisyFlyResult.OK, listed, slot)
        }

        private var pikachuBefore: Pair<Int, Int>? = null

        override fun fly(mapsec: Int, targets: DaisyFlyTargets, g: DaisyCalls): DaisyFlyResult {
            val now = flyTargets(g)
            if (now.result != DaisyFlyResult.OK) return now.result
            if (mapsec !in now.destinations) return DaisyFlyResult.FAILED
            g.gbPut(destination, flyWarpMap[mapsec] ?: mapsec)
            if (pikachuFlags >= 0) {
                pikachuBefore = g.gbU8(pikachuFlags) to g.gbU8(pikachuImage)
                g.gbPut(pikachuFlags, pikachuBefore!!.first or 0x80)
                g.gbPut(pikachuImage, 0xFF)
            }
            g.gbPut(flags7, g.gbU8(flags7) or 0x80)
            g.gbPut(flags6, g.gbU8(flags6) or 0x08)
            return DaisyFlyResult.OK
        }

        override fun taken(g: DaisyCalls): Boolean {
            val f6 = g.gbU8(flags6)
            if (f6 and 0x08 == 0 || f6 and 0x04 != 0) return true
            g.gbPut(flags6, f6 and 0x08.inv())
            g.gbPut(flags7, g.gbU8(flags7) and 0x80.inv())
            if (pikachuFlags >= 0) pikachuBefore?.let { (flags, image) -> g.gbPut(pikachuFlags, flags); g.gbPut(pikachuImage, image) }
            return false
        }

        companion object {
            private const val JOY_IGNORE = 0xCD6BL
            private const val PARTY_MON_SIZE = 44
            private const val NUM_CITY_MAPS = 11
        }
    }

    /** 第2世代のエンジン（Crystal 系・Gold・Silver）: スクリプトキュー経由。原本 CrystalEngine の移植。 */
    open class CrystalEngine(
        private val cfg: JSONObject,
        private val queue: Long,
        private val flyScript: Int,
        private val scriptRunning: Long,
        private val mapEventStatus: Long,
        private val visitedSpawns: Long,
        private val johtoBadges: Long,
        private val environment: Long,
        private val partyMon1Moves: Long,
        private val flypoints: Long,
        override val signatures: List<Pair<Long, String>>,
        private val defaultSpawn: Long = (1L shl 16) or 0xD001,
        private val kantoLandmark: Int = 47,
    ) : DaisyGbField() {
        private val battleMode: Long = cfg.optLong("battleMode")
        private val partyCountAddr: Long = cfg.optLong("partyCount")
        private val flyScriptBank = 0x03
        private val partyMonSize = 0x30
        private val egg = 0xFD
        private val kantoFlypoint = 12
        private val spawnIndigo = 13

        private fun free(g: DaisyCalls) = g.gbU8(scriptRunning) == 0 && g.gbU8(mapEventStatus) == 0 &&
            g.gbU8(battleMode) == 0 && g.gbU8(queue) == 0

        private fun queueScript(g: DaisyCalls, bank: Int, addr: Int) {
            g.gbPut(queue + 1, bank, addr and 0xFF, addr shr 8)
            g.gbPut(queue, 1)
        }

        override fun taken(g: DaisyCalls): Boolean {
            if (g.gbU8(queue) == 0) return true
            g.gbPut(queue, 0)
            return false
        }

        private fun flyer(g: DaisyCalls): Int {
            val n = g.gbU8(partyCountAddr).coerceAtMost(6)
            val species = g.gbRead(partyCountAddr + 1, 6)
            return (0 until n).firstOrNull { i ->
                (species[i].toInt() and 0xFF) != egg &&
                    g.gbRead(partyMon1Moves + i * partyMonSize, 4).any { (it.toInt() and 0xFF) == DAISY_FLY_MOVE_ID }
            } ?: -1
        }

        private fun visited(g: DaisyCalls, spawn: Int) = g.gbU8(visitedSpawns + spawn / 8) shr (spawn % 8) and 1 != 0

        private fun flypoints(g: DaisyCalls): List<Pair<Int, Int>> {
            val raw = g.rom(flypoints, 64) ?: return emptyList()
            return (0 until 32).map { (raw[2 * it].toInt() and 0xFF) to (raw[2 * it + 1].toInt() and 0xFF) }.takeWhile { it.first != 0xFF }
        }

        private fun landmark(g: DaisyCalls): Int {
            val map = g.gbRead(cfg.optLong("mapGroup"), 2)
            val backup = g.gbRead(cfg.optLong("backupMapGroup"), 2)
            val lm = cfg.optJSONObject("landmarks") ?: return 0
            fun of(group: Int, num: Int) = lm.optInt("${group * 256 + num}", 0)
            val v = of(map[0].toInt() and 0xFF, map[1].toInt() and 0xFF)
            return if (v == 0) of(backup[0].toInt() and 0xFF, backup[1].toInt() and 0xFF) else v
        }

        private fun shownPoints(g: DaisyCalls): List<Pair<Int, Int>> {
            val points = flypoints(g)
            return if (landmark(g) >= kantoLandmark && visited(g, spawnIndigo)) points.drop(kantoFlypoint)
            else points.take(kantoFlypoint)
        }

        override fun flyTargets(g: DaisyCalls): DaisyFlyTargets {
            if (!free(g)) return DaisyFlyTargets(DaisyFlyResult.NOT_NOW)
            if (g.gbU8(johtoBadges) and 0x20 == 0) return DaisyFlyTargets(DaisyFlyResult.NO_BADGE)
            if (g.gbU8(environment) !in 1..2) return DaisyFlyTargets(DaisyFlyResult.CANT_FLY_HERE)
            val slot = flyer(g).takeIf { it >= 0 } ?: return DaisyFlyTargets(DaisyFlyResult.NO_FLYER)
            return DaisyFlyTargets(DaisyFlyResult.OK, shownPoints(g).filter { visited(g, it.second) }.map { it.first }, slot)
        }

        override fun fly(mapsec: Int, targets: DaisyFlyTargets, g: DaisyCalls): DaisyFlyResult {
            val now = flyTargets(g)
            if (now.result != DaisyFlyResult.OK) return now.result
            val spawn = shownPoints(g).firstOrNull { it.first == mapsec && visited(g, it.second) }?.second
                ?: return DaisyFlyResult.FAILED
            g.gbPut(defaultSpawn, spawn)
            queueScript(g, flyScriptBank, flyScript)
            return DaisyFlyResult.OK
        }
    }
}

private const val DAISY_FLY_MOVE_ID = 19

private fun daisyWramx(bank: Int, addr: Long): Long = (bank.toLong() shl 16) or addr

/** 原本 GB_FIELD_* の表（アドレスと ROM 署名）。原本 GbField.kt から転記。 */
fun daisyGbFieldFor(gameId: String, cfg: JSONObject): DaisyGbField? = when (gameId) {
    "gen1_yellow" -> DaisyGbField.Gen1(
        walkCounter = 0xCFC4, flags5 = 0xD72F, inBattle = 0xD056, badges = 0xD355,
        tileset = 0xD366, townsVisited = 0xD70A, destination = 0xD719, flags6 = 0xD731,
        pikachuFlags = 0xD42F, pikachuImage = 0xC1F2, partyCount = 0xD162, partyMoves = 0xD172,
        curMap = 0xD35D,
        signatures = listOf(
            0x245L to "cd641ecd2a34cd6f1ecde10ffac4cfa7c2c303cd",
            0x3E84L to "f0b8f578e0b8ea0020cd983e",
            0x3F3AL to "e08c21673fcd543f2111cfcb",
            0x626EEL to "fa09c1fe04c0cd293c3e01ea0ccf3e21c33a3ff9",
            0x710B4L to "7eea19d72131d7cbde23cbfe",
            0x710FBL to "213dcd36ff23fa0ad75ffa0bd75701",
            0xCB62L to "21954bfa5dd34f060009092a666f2aea86d8",
            0x1510L to "e5212fd4cbfe21f2c136ffe1c9",
        ),
    )
    "gen1_yellow_de" -> DaisyGbField.Gen1(
        walkCounter = 0xCFC9, flags5 = 0xD734, inBattle = 0xD05B, badges = 0xD35A,
        tileset = 0xD36B, townsVisited = 0xD70F, destination = 0xD71E, flags6 = 0xD736,
        pikachuFlags = 0xD434, pikachuImage = 0xC1F2, partyCount = 0xD167, partyMoves = 0xD177,
        curMap = 0xD362,
        signatures = listOf(
            0x245L to "cd691ecd2f34cd741ecde10ffac9cfa7c2c303cd",
            0x3E89L to "f0b8f578e0b8ea0020cd9d3e",
            0x3F3FL to "e08c216c3fcd593f2116cfcb",
            0x626EEL to "fa09c1fe04c0cd2e3c3e01ea11cf3e21c33f3ff9",
            0x710B2L to "7eea1ed72136d7cbde23cbfe",
            0x710F9L to "213dcd36ff23fa0fd75ffa10d75701",
            0xCB62L to "21954bfa62d34f060009092a666f2aea8bd8",
            0x1510L to "e52134d4cbfe21f2c136ffe1c9",
        ),
    )
    "gen1_yellow_fr" -> DaisyGbField.Gen1(
        walkCounter = 0xCFC9, flags5 = 0xD734, inBattle = 0xD05B, badges = 0xD35A,
        tileset = 0xD36B, townsVisited = 0xD70F, destination = 0xD71E, flags6 = 0xD736,
        pikachuFlags = 0xD434, pikachuImage = 0xC1F2, partyCount = 0xD167, partyMoves = 0xD177,
        curMap = 0xD362,
        signatures = listOf(
            0x245L to "cd601ecd2d34cd6b1ecde10ffac9cfa7c2c303cd",
            0x3E87L to "f0b8f578e0b8ea0020cd9b3e",
            0x3F3DL to "e08c216a3fcd573f2116cfcb",
            0x626EEL to "fa09c1fe04c0cd2e3c3e01ea11cf3e21c33f3ff9",
            0x710B7L to "7eea1ed72136d7cbde23cbfe",
            0x710FEL to "213dcd36ff23fa0fd75ffa10d75701",
            0xCB62L to "21954bfa62d34f060009092a666f2aea8bd8",
            0x150DL to "e52134d4cbfe21f2c136ffe1c9",
        ),
    )
    "gen1_yellow_it" -> DaisyGbField.Gen1(
        walkCounter = 0xCFC9, flags5 = 0xD734, inBattle = 0xD05B, badges = 0xD35A,
        tileset = 0xD36B, townsVisited = 0xD70F, destination = 0xD71E, flags6 = 0xD736,
        pikachuFlags = 0xD434, pikachuImage = 0xC1F2, partyCount = 0xD167, partyMoves = 0xD177,
        curMap = 0xD362,
        signatures = listOf(
            0x245L to "cd641ecd2834cd6f1ecde10ffac9cfa7c2c303cd",
            0x3E82L to "f0b8f578e0b8ea0020cd963e",
            0x3F38L to "e08c21653fcd523f2116cfcb",
            0x626EEL to "fa09c1fe04c0cd273c3e01ea11cf3e21c3383ff9",
            0x710B5L to "7eea1ed72136d7cbde23cbfe",
            0x710FCL to "213dcd36ff23fa0fd75ffa10d75701",
            0xCB62L to "21954bfa62d34f060009092a666f2aea8bd8",
            0x1510L to "e52134d4cbfe21f2c136ffe1c9",
        ),
    )
    "gen1_yellow_es" -> DaisyGbField.Gen1(
        walkCounter = 0xCFC9, flags5 = 0xD734, inBattle = 0xD05B, badges = 0xD35A,
        tileset = 0xD36B, townsVisited = 0xD70F, destination = 0xD71E, flags6 = 0xD736,
        pikachuFlags = 0xD434, pikachuImage = 0xC1F2, partyCount = 0xD167, partyMoves = 0xD177,
        curMap = 0xD362,
        signatures = listOf(
            0x245L to "cd631ecd2f34cd6e1ecde10ffac9cfa7c2c303cd",
            0x3E89L to "f0b8f578e0b8ea0020cd9d3e",
            0x3F3FL to "e08c216c3fcd593f2116cfcb",
            0x626EEL to "fa09c1fe04c0cd273c3e01ea11cf3e21c33f3ff9",
            0x710B8L to "7eea1ed72136d7cbde23cbfe",
            0x710FFL to "213dcd36ff23fa0fd75ffa10d75701",
            0xCB62L to "21954bfa62d34f060009092a666f2aea8bd8",
            0x1510L to "e52134d4cbfe21f2c136ffe1c9",
        ),
    )
    "gen1_yellow_legacy" -> DaisyGbField.Gen1(
        walkCounter = 0xCFC4, flags5 = 0xD72F, inBattle = 0xD057, badges = 0xD3A3,
        tileset = 0xD3B4, townsVisited = 0xD70A, destination = 0xD719, flags6 = 0xD731,
        pikachuFlags = 0xD47D, pikachuImage = 0xC1F2, partyCount = 0xD162, partyMoves = 0xD172,
        curMap = 0xD3AB,
        signatures = listOf(
            0x23FL to "cd051ecd1534cd101ecd0810fac4cfa7c2c303cd",
            0x3E87L to "f0b8f578e0b8ea0020cd9b3e",
            0x3F39L to "e08c21663fcd533f2111cfcb",
            0x6272DL to "fa09c1fe04c0cd2e3c3e21c3393ff9",
            0x71154L to "7eea19d72131d7cbde23cbfe",
            0x7119BL to "213dcd36ff23fa0ad75ffa0bd75701",
            0xCC02L to "21354cfaabd34f060009092a666f2aea86d8",
            0x151CL to "e5217dd4cbfe21f2c136ffe1c9",
        ),
    )
    "gen1_red", "gen1_blue" -> DaisyGbField.Gen1(
        walkCounter = 0xCFC5, flags5 = 0xD730, inBattle = 0xD057, badges = 0xD356,
        tileset = 0xD367, townsVisited = 0xD70B, destination = 0xD71A, flags6 = 0xD732,
        pikachuFlags = -1, pikachuImage = -1, partyCount = 0xD163, partyMoves = 0xD173,
        curMap = 0xD35E,
        signatures = listOf(
            0x402L to "cdaf20cdba20fa36d7cb77c49e03fac5cfa7c2b5",
            0x35D6L to "f0b8f578e0b8ea002001e435",
            0x3EF5L to "e08c21223fcd0f3f2111cfcb",
            0x62516L to "fa09c1fe04c0cd3c3c3e01ea0ccf3e1fc3f53ef9",
            0x7102BL to "7eea1ad72132d7cbde23cbfe",
            0x71070L to "213dcd36ff23fa0bd75ffa0cd75701",
            0xCEB8L to "21eb4efa5ed34f060009092a666f2aea87d8",
        ),
    )
    "gen1_red_de", "gen1_blue_de" -> DaisyGbField.Gen1(
        walkCounter = 0xCFCA, flags5 = 0xD735, inBattle = 0xD05C, badges = 0xD35B,
        tileset = 0xD36C, townsVisited = 0xD710, destination = 0xD71F, flags6 = 0xD737,
        pikachuFlags = -1, pikachuImage = -1, partyCount = 0xD168, partyMoves = 0xD178,
        curMap = 0xD363,
        signatures = listOf(
            0x402L to "cdaf20cdba20fa3bd7cb77c49e03facacfa7c2b5",
            0x35F0L to "f0b8f578e0b8ea002001fe35",
            0x3F0FL to "e08c213c3fcd293f2116cfcb",
            0x62516L to "fa09c1fe04c0cd563c3e01ea11cf3e1fc30f3ff9",
            0x71029L to "7eea1fd72137d7cbde23cbfe",
            0x7106EL to "213dcd36ff23fa10d75ffa11d75701",
            0xCEB8L to "21eb4efa63d34f060009092a666f2aea8cd8",
        ),
    )
    "gen1_brown", "gen1_brown_v601" -> DaisyGbField.Gen1(
        walkCounter = 0xCFC5, flags5 = 0xD730, inBattle = 0xD057, badges = 0xD356,
        tileset = 0xD367, townsVisited = 0xD70B, destination = 0xD71A, flags6 = 0xD732,
        pikachuFlags = -1, pikachuImage = -1, partyCount = 0xD163, partyMoves = 0xD173,
        curMap = 0xD35E,
        signatures = listOf(
            0x402L to "cdaf20cdaa04fa36d7cb77c49e03fac5cfa7c2b5",
            0x35D6L to "f0b8f578e0b8ea002001e435",
            0x3EF5L to "e08c21223fcd0f3f2111cfcb",
            0x62516L to "fa09c1fe04c0cd3c3c3e01ea11cf3e1fc3f53ef9",
            0x7690EL to "626b3e8ecdb1237efed520023e21ea1ad72132d7cbde23cbfec9",
            0x76BE0L to "113dcd3eff1213210bd7cb4e3e01cdd86b",
            0x1392CL to "fa5ed3feb22811fe64c8fe7ec8fe83c8fa67d3a7c8fe17c9a7c9",
            0xCEB8L to "21eb4efa5ed34f060009092a666f2aea87d8",
        ),
        flySlots = listOf(
            1 to 0x01, 0 to 0x00, 4 to 0x04, 3 to 0x03, 7 to 0x07, 11 to 0x0B, 6 to 0x06, 2 to 0x02,
            10 to 0x0A, 5 to 0x05, 8 to 0x08, 12 to 0xD5, 9 to 0x09, 13 to 0xCA,
        ),
        flyWarpMap = mapOf(0xD5 to 0x21),
        flyMaps = setOf(0x64, 0x7E, 0x83),
        noFlyMaps = setOf(0xB2),
    )
    "gen1_pure_red", "gen1_pure_blue" -> DaisyGbField.Gen1(
        walkCounter = 0xCFC5, flags5 = daisyWramx(1, 0xD738), inBattle = daisyWramx(1, 0xD057),
        badges = daisyWramx(1, 0xD35E), tileset = daisyWramx(1, 0xD36F), townsVisited = daisyWramx(1, 0xD713),
        destination = daisyWramx(1, 0xD722), flags6 = daisyWramx(1, 0xD73A),
        pikachuFlags = -1, pikachuImage = -1, partyCount = daisyWramx(1, 0xD16B), partyMoves = daisyWramx(1, 0xD17B),
        curMap = daisyWramx(1, 0xD366),
        signatures = listOf(
            0x3D6L to "d721bd680635c7cdb01efa3ed7cb7728",
            0x3297L to "f0b8f578cda332cda932c178",
            0xCC6AFL to "fa09c1fe04c0cd9b363e05c37129",
            0x70AE8L to "7eea22d7213ad7cbde23cbfe",
            0x70B2DL to "213dcd3eff22fa13d75ffa14d757",
            0xB076AL to "214a484f060009092a666f2aea8fd8",
        ),
    )
    "gen2_crystal" -> DaisyGbField.CrystalEngine(
        cfg = cfg,
        queue = daisyWramx(1, 0xD45C), flyScript = 0x4AA3, scriptRunning = daisyWramx(1, 0xD438),
        mapEventStatus = daisyWramx(1, 0xD433), visitedSpawns = daisyWramx(1, 0xDCA5),
        johtoBadges = daisyWramx(1, 0xD857), environment = daisyWramx(1, 0xD19A),
        partyMon1Moves = daisyWramx(1, 0xDCE1),
        flypoints = 0x24 * 0x4000L + (0x5C5E - 0x4000),
        signatures = listOf(
            0x25 * 0x4000L + (0x7C30 - 0x4000) to "fa5cd4a7c8215ed42a666ffa5dd4cd1f",
            0x2F * 0x4000L + (0x41A9 - 0x4000) to "470f1c00499185",
            0x03 * 0x4000L + (0x4AA3 - 0x4000) to "7c0e0016300f3500",
            0x25 * 0x4000L + (0x68C7 - 0x4000) to "2152d47ea7c835c837c9",
            0x24 * 0x4000L + (0x5C5E - 0x4000) to "010e030f",
        ),
    )
    "gen2_crystal_de" -> DaisyGbField.CrystalEngine(
        cfg = cfg,
        queue = daisyWramx(1, 0xD45C), flyScript = 0x4AA3, scriptRunning = daisyWramx(1, 0xD438),
        mapEventStatus = daisyWramx(1, 0xD433), visitedSpawns = daisyWramx(1, 0xDCA5),
        johtoBadges = daisyWramx(1, 0xD857), environment = daisyWramx(1, 0xD19A),
        partyMon1Moves = daisyWramx(1, 0xDCE1),
        flypoints = 0x24 * 0x4000L + (0x5C7C - 0x4000),
        signatures = listOf(
            0x25 * 0x4000L + (0x7C31 - 0x4000) to "fa5cd4a7c8215ed42a666ffa5dd4c09",
            0x2F * 0x4000L + (0x41A9 - 0x4000) to "470f1c00499185",
            0x03 * 0x4000L + (0x4AA3 - 0x4000) to "7c0e0000300f3500",
            0x25 * 0x4000L + (0x68C7 - 0x4000) to "2152d47ea7c835c837c9",
            0x24 * 0x4000L + (0x5C7C - 0x4000) to "010e030f",
        ),
    )
    "gen2_crystal_legacy" -> DaisyGbField.CrystalEngine(
        cfg = cfg,
        queue = daisyWramx(1, 0xD467), flyScript = 0x4AEC, scriptRunning = daisyWramx(1, 0xD443),
        mapEventStatus = daisyWramx(1, 0xD43E), visitedSpawns = daisyWramx(1, 0xDCB0),
        johtoBadges = daisyWramx(1, 0xD862), environment = daisyWramx(1, 0xD1A5),
        partyMon1Moves = daisyWramx(1, 0xDCEC),
        flypoints = 0x24 * 0x4000L + (0x5D18 - 0x4000),
        signatures = listOf(
            0x25 * 0x4000L + (0x7C8F - 0x4000) to "fa67d4a7c82169d42a666ffa68d4cde8",
            0x2F * 0x4000L + (0x41E3 - 0x4000) to "470f1c00499185",
            0x03 * 0x4000L + (0x4AEC - 0x4000) to "7c0e00df2f0f3700",
            0x25 * 0x4000L + (0x68D9 - 0x4000) to "215dd47ea7c835c837c9",
            0x24 * 0x4000L + (0x5D18 - 0x4000) to "010e030f",
        ),
    )
    "gen2_gold" -> daisyGoldSilver(cfg, 0x4AC2)
    "gen2_silver" -> daisyGoldSilver(cfg, 0x4AC0)
    else -> null
}

private fun daisyGoldSilver(cfg: JSONObject, flyScript: Int) = DaisyGbField.CrystalEngine(
    cfg = cfg,
    queue = daisyWramx(1, 0xD183), flyScript = flyScript, scriptRunning = daisyWramx(1, 0xD15F),
    mapEventStatus = daisyWramx(1, 0xD15A), visitedSpawns = daisyWramx(1, 0xD9EE),
    johtoBadges = daisyWramx(1, 0xD57C), environment = daisyWramx(1, 0xD083),
    partyMon1Moves = daisyWramx(1, 0xDA2C),
    flypoints = 0x24 * 0x4000L + (0x5BCC - 0x4000),
    signatures = listOf(
        0x25 * 0x4000L + (0x7A61 - 0x4000) to "fa83d1a7c82185d12a666ffa84d1cd48",
        0x40 * 0x4000L + (0x4145 - 0x4000) to "470f1c00499084",
        0x03 * 0x4000L + (flyScript - 0x4000) to "7b0e000a310f3400",
        0x25 * 0x4000L + (0x67F4 - 0x4000) to "2179d17ea7c835c837c9",
        0x24 * 0x4000L + (0x5BCC - 0x4000) to "010e030f",
    ),
    defaultSpawn = 0xCEEC,
    kantoLandmark = 46,
)

// ================= バトル入力（原本 BattleInputController / 読み取りの移植） =================

const val DAISY_BATTLE_NONE = 0
const val DAISY_BATTLE_BUSY = 1
const val DAISY_BATTLE_ACTION_SELECT = 2
const val DAISY_BATTLE_MOVE_SELECT = 3
const val DAISY_BATTLE_BAG_OPEN = 4
const val DAISY_BATTLE_PARTY_OPEN = 5
const val DAISY_BATTLE_TARGET_SELECT = 6

/** 第3世代のバトル入力状態（原本 readNativeBattleInputFast の移植）。( battler, state )。 */
fun daisyReadBattleStateGen3(cfg: JSONObject, read: (Long, Int) -> ByteArray?): Pair<Int, Int>? {
    val funcs = cfg.optLong("battlerControllerFuncs")
    val wantAction0 = cfg.optLong("handleInputChooseAction")
    val wantMove0 = cfg.optLong("handleInputChooseMove")
    if (funcs == 0L || wantAction0 == 0L || wantMove0 == 0L) return null
    val inBattle = runCatching {
        val b = read(cfg.optLong("gMainInBattle"), 1)
        b != null && b.isNotEmpty() && (b[0].toInt() and 0x02) != 0
    }.getOrDefault(false)
    if (!inBattle) return 0 to DAISY_BATTLE_NONE
    val mask = 0xFFFFFFFEL
    val wantAction = wantAction0 and mask
    val wantMove = wantMove0 and mask
    val wantBag = cfg.optLong("completeWhenChoseItem") and mask
    val wantParty = cfg.optLong("waitForMonSelection") and mask
    val wantTarget = cfg.optLong("handleInputChooseTarget") and mask
    return runCatching {
        val raw = read(funcs, 16) ?: return@runCatching null
        for (i in 0 until 4) {
            val fn = dbU32(raw, i * 4) and mask
            if (fn == wantAction) return@runCatching i to DAISY_BATTLE_ACTION_SELECT
            if (fn == wantMove) return@runCatching i to DAISY_BATTLE_MOVE_SELECT
            if (wantBag != 0L && fn == wantBag) return@runCatching i to DAISY_BATTLE_BAG_OPEN
            if (wantParty != 0L && fn == wantParty) return@runCatching i to DAISY_BATTLE_PARTY_OPEN
            if (wantTarget != 0L && fn == wantTarget) return@runCatching i to DAISY_BATTLE_TARGET_SELECT
        }
        0 to DAISY_BATTLE_BUSY
    }.getOrNull()
}

// ---- GB のバトルメニュー読み取り（原本 Gen1Reader / Gen2Reader / GbPartySwitch の移植） ----

private const val DAISY_TILE_CURSOR = 0xED
private const val DAISY_G1_MENU_TOP = 0x0E
private const val DAISY_G1_MOVE_TOP = 0x0C
private const val DAISY_G1_MOVE_X = 0x05
private const val DAISY_G1_SUBMENU_TOP = 0x0C
private const val DAISY_G2_MENU_TOP = 0x0E
private const val DAISY_G2_MOVE_TOP = 0x0D
private const val DAISY_G2_MOVE_LEFT = 0x05
private const val DAISY_GB_SUBMENU_CURSOR = 0x10
private const val DAISY_GB_PARTY_CANCEL = 7
private const val DAISY_G2_SUBMENU_TOP = 0x0C
private const val DAISY_POLISHED_SUBMENU_LEFT = 0x0B
private const val DAISY_G2_CHOOSE_POKEMON = 0
private const val DAISY_G2_SWITCH = 2

private fun gbReadPlain(read: (Long, Int, Int) -> ByteArray?, addr: Long, len: Int): ByteArray? =
    if (addr > 0xFFFF) read(addr and 0xFFFF, len, (addr ushr 16).toInt()) else read(addr, len, -1)

private fun gbU8p(read: (Long, Int, Int) -> ByteArray?, addr: Long): Int =
    gbReadPlain(read, addr, 1)?.let { if (it.isEmpty()) 0 else it[0].toInt() and 0xFF } ?: 0

/** 第1世代のパーティメニュー: (submenu, cursor, pollCursor) または null。原本 readGen1PartyMenu の移植。 */
private fun daisyGen1PartyMenu(cfg: JSONObject, read: (Long, Int, Int) -> ByteArray?): Triple<Boolean, Int, Int>? {
    val topMenuItemY = cfg.optLong("topMenuItemY")
    val partyMenuType = cfg.optLong("partyMenuType")
    if (topMenuItemY == 0L || partyMenuType == 0L) return null
    val battle = gbU8p(read, cfg.optLong("isInBattle"))
    if (battle != 1 && battle != 2) return null
    val menu = gbReadPlain(read, topMenuItemY, 5) ?: return null
    val top = dbU8(menu, 0); val x = dbU8(menu, 1); val item = dbU8(menu, 2); val max = dbU8(menu, 4)
    val tileMap = cfg.optLong("tileMap")
    fun cursorShown(row: Int) = row in 0 until 18 && x < 20 &&
        gbU8p(read, tileMap + row * 20 + x) == DAISY_TILE_CURSOR
    if (top == DAISY_G1_SUBMENU_TOP && x == DAISY_G1_SUBMENU_TOP && max == 2 && item <= 2 && cursorShown(top + 2 * item)) {
        return Triple(true, item, DAISY_GB_SUBMENU_CURSOR + item)
    }
    if (top != 1 || x != 0 || item > max) return null
    val count = gbU8p(read, cfg.optLong("partyCount"))
    val type = gbU8p(read, partyMenuType)
    if (count !in 1..6 || max != count - 1) return null
    if (type != 0 && type != cfg.optInt("battlePartyMenu")) return null
    if (!cursorShown(top + 2 * item)) return null
    return Triple(false, item, item)
}

/** 第1世代のバトル入力: (state, cursor)。原本 readGen1BattleInput の移植。 */
fun daisyReadBattleGen1(cfg: JSONObject, read: (Long, Int, Int) -> ByteArray?): Pair<Int, Int> {
    if (cfg.optLong("topMenuItemY") == 0L) return DAISY_BATTLE_NONE to -1
    val battle = gbU8p(read, cfg.optLong("isInBattle"))
    if (battle != 1 && battle != 2) return DAISY_BATTLE_NONE to -1
    daisyGen1PartyMenu(cfg, read)?.let { return DAISY_BATTLE_PARTY_OPEN to it.third }
    val menu = gbReadPlain(read, cfg.optLong("topMenuItemY"), 5) ?: return DAISY_BATTLE_BUSY to -1
    val top = dbU8(menu, 0); val x = dbU8(menu, 1); val item = dbU8(menu, 2); val max = dbU8(menu, 4)
    val tileMap = cfg.optLong("tileMap")
    fun cursorShown(row: Int) = row in 0 until 18 && x < 20 &&
        gbU8p(read, tileMap + row * 20 + x) == DAISY_TILE_CURSOR
    if (top == DAISY_G1_MENU_TOP && max == 1 && item <= 1 &&
        (x == cfg.optInt("battleMenuLeftX") || x == cfg.optInt("battleMenuRightX")) && cursorShown(top + 2 * item)
    ) {
        return DAISY_BATTLE_ACTION_SELECT to ((if (x == cfg.optInt("battleMenuRightX")) 1 else 0) + 2 * item)
    }
    if (top == DAISY_G1_MOVE_TOP && x == DAISY_G1_MOVE_X && item in 1..4 &&
        gbU8p(read, cfg.optLong("moveMenuType")) == 0 && cursorShown(top + item)
    ) {
        return DAISY_BATTLE_MOVE_SELECT to item - 1
    }
    return DAISY_BATTLE_BUSY to -1
}

/** 第2世代のパーティメニュー: pollCursor または null。原本 readGen2PartyMenu の移植。 */
private fun daisyGen2PartyMenu(cfg: JSONObject, read: (Long, Int, Int) -> ByteArray?): Int? {
    val battle = gbU8p(read, cfg.optLong("battleMode"))
    if (battle != 1 && battle != 2) return null
    val m = gbReadPlain(read, cfg.optLong("menu2D"), 7) ?: return null
    val top = dbU8(m, 0); val left = dbU8(m, 1); val rows = dbU8(m, 2); val cols = dbU8(m, 3); val spacing = dbU8(m, 6)
    val y = gbU8p(read, cfg.optLong("menuCursor"))
    if (cols != 1 || spacing != 0x20 || y !in 1..rows) return null
    val ty = top + 2 * (y - 1)
    if (ty >= 18 || left >= 20 || gbU8p(read, cfg.optLong("tileMap") + ty * 20 + left) != cfg.optInt("cursorTile")) return null
    if (top == DAISY_G2_SUBMENU_TOP &&
        left == (if (cfg.optBoolean("polished", false)) DAISY_POLISHED_SUBMENU_LEFT else cfg.optInt("switchMenuLeft")) && rows == 3
    ) {
        return DAISY_GB_SUBMENU_CURSOR + (y - 1)
    }
    if (top != 1 || left != 0) return null
    val count = gbU8p(read, cfg.optLong("partyCount"))
    val action = gbU8p(read, cfg.optLong("partyMenuAction"))
    if (count !in 1..6 || rows != count + 1) return null
    if (action != DAISY_G2_CHOOSE_POKEMON && action != DAISY_G2_SWITCH) return null
    return if (y == rows) DAISY_GB_PARTY_CANCEL else y - 1
}

/** 第2世代のバトル入力: (state, cursor)。原本 readGen2BattleInput の移植。 */
fun daisyReadBattleGen2(cfg: JSONObject, read: (Long, Int, Int) -> ByteArray?): Pair<Int, Int> {
    val battle = gbU8p(read, cfg.optLong("battleMode"))
    if (battle != 1 && battle != 2) return DAISY_BATTLE_NONE to -1
    daisyGen2PartyMenu(cfg, read)?.let { return DAISY_BATTLE_PARTY_OPEN to it }
    val m = gbReadPlain(read, cfg.optLong("menu2D"), 7) ?: return DAISY_BATTLE_BUSY to -1
    val top = dbU8(m, 0); val left = dbU8(m, 1); val rows = dbU8(m, 2); val cols = dbU8(m, 3); val spacing = dbU8(m, 6)
    val cur = gbReadPlain(read, cfg.optLong("menuCursor"), 2) ?: return DAISY_BATTLE_BUSY to -1
    val y = dbU8(cur, 0); val x = dbU8(cur, 1)
    if (y !in 1..rows || x !in 1..cols) return DAISY_BATTLE_BUSY to -1
    val tx = left + (x - 1) * (spacing and 0xF)
    val ty = top + (y - 1) * (spacing shr 4)
    val shown = tx < 20 && ty < 18 && gbU8p(read, cfg.optLong("tileMap") + ty * 20 + tx) == cfg.optInt("cursorTile")
    if (!shown) return DAISY_BATTLE_BUSY to -1
    if (top == DAISY_G2_MENU_TOP && left == cfg.optInt("battleMenuLeft") && rows == 2 && cols == 2) {
        return DAISY_BATTLE_ACTION_SELECT to (x - 1) + 2 * (y - 1)
    }
    if (top == DAISY_G2_MOVE_TOP && left == DAISY_G2_MOVE_LEFT && cols == 1 && rows in 1..4 &&
        gbU8p(read, cfg.optLong("moveMenuType")) == 0
    ) {
        return DAISY_BATTLE_MOVE_SELECT to y - 1
    }
    return DAISY_BATTLE_BUSY to -1
}

// ---- バトル入力コントローラ（原本 BattleInputController の移植） ----

/**
 * BATTLE 画面のターンボタン: ゲーム自身のバトルメニューを、合成キー入力
 * （companionDaisySetScriptKeys、排他中は利用者のキーを遮断）とカーソル番地への
 * 書き込みで操作する。原本 BattleInputController の、交代（switchTo）・LAST BALL・
 * HIDE BATTLE MENU 操作を除いた移植。
 *
 * [tick] は表示側が約60Hzで呼ぶ（原本はエミュレータのフレームごと）。
 * [read] は通常読み取り、[write] はアクション範囲での書き込み（カーソル番地用）。
 * [gbBattleMenu] は GB ゲームのバトルメニュー読み（state, cursor）。
 */
class DaisyBattleController(
    private val read: (Long, Int) -> ByteArray?,
    private val write: (Long, ByteArray) -> Boolean,
    private val setKeys: (Int, Boolean) -> Unit,
    private val gbBattleMenu: (() -> Pair<Int, Int>?)? = null,
) {
    enum class MenuCells {
        GEN3, ELITE_REDUX;

        fun actionValue(index: Int): Int = when (this) {
            GEN3 -> index
            ELITE_REDUX -> when (index) { 0 -> 0; 2 -> 1; 3 -> 2; else -> -1 }
        }

        fun col(value: Int, move: Boolean): Int = when (this) {
            GEN3 -> value and 1
            ELITE_REDUX -> if (move) 0 else if (value == 2 || value == 3) 1 else 0
        }

        fun row(value: Int, move: Boolean): Int = when (this) {
            GEN3 -> (value shr 1) and 1
            ELITE_REDUX -> if (move) value else if (value == 1 || value == 2) 1 else 0
        }
    }

    data class CursorAddrs(val action: Long, val move: Long, val menus: MenuCells = MenuCells.GEN3)

    @Volatile var cursorAddrs: CursorAddrs? = null
    @Volatile var gen1: Boolean = false
    @Volatile var stateNow: (() -> Int?)? = null
    @Volatile var runAsksFirst: Boolean = false

    @Volatile var gameState: Int = DAISY_BATTLE_NONE
        private set
    @Volatile var menuCursor: Int = -1
        private set

    private data class Step(val bits: Int, val frames: Int)

    private val lock = Object()
    private val queue = ArrayDeque<Step>()
    private var currentBits = 0
    private var framesLeft = 0
    private var pendingMoveIndex: Int? = null
    private var lastKnownState: Int = DAISY_BATTLE_NONE
    private var lastBattler = 0
    private var gen1Cursor = -1

    private var pickCell = -1
    private var pickMove = false
    private var pickPresses = 0

    private var gbPickMenu = DAISY_BATTLE_NONE
    private var gbPickCell = -1
    private var gbPickPresses = 0
    private var gbPickFrames = 0
    private var gbPickA = -1

    private var awaitingTargetConfirm = false

    private var runPresses = 0
    private var runGap = 0
    private var runLeftMenu = false

    private var watchFrames = 0
    private var exclusiveFrames = 0

    val isBusy: Boolean get() = synchronized(lock) { busyLocked() }

    private fun busyLocked() = exclusiveLocked() || pendingMoveIndex != null || awaitingTargetConfirm

    private fun exclusiveLocked() = queue.isNotEmpty() || framesLeft > 0 || runPresses > 0 || pickCell >= 0 || gbPickCell >= 0

    fun tick() {
        val (bitsToSend, exclusive) = synchronized(lock) {
            readMenuCursorLocked()
            if (gbPickCell >= 0) gbPickFrames++
            if (framesLeft <= 0 && queue.isEmpty()) {
                drivePickLocked()
                driveGbPickLocked()
                if (queue.isEmpty() && gbPickCell < 0) {
                    driveRunLocked()
                }
            }
            if (framesLeft <= 0) {
                val next = if (queue.isEmpty()) null else queue.removeFirst()
                currentBits = next?.bits ?: 0
                framesLeft = next?.frames ?: 0
            }
            if (framesLeft > 0) framesLeft--
            if (queue.isEmpty() && framesLeft <= 0 && (awaitingTargetConfirm || pendingMoveIndex != null)) {
                if (++watchFrames > WATCH_TIMEOUT_FRAMES) {
                    awaitingTargetConfirm = false
                    pendingMoveIndex = null
                    watchFrames = 0
                }
            } else {
                watchFrames = 0
            }
            if (exclusiveLocked()) {
                if (++exclusiveFrames > EXCLUSIVE_TIMEOUT_FRAMES) {
                    cancelLocked()
                }
            } else {
                exclusiveFrames = 0
            }
            currentBits to exclusiveLocked()
        }
        setKeys(bitsToSend, exclusive)
    }

    private fun readMenuCursorLocked() {
        val addrs = cursorAddrs?.takeIf { it.menus == MenuCells.GEN3 }
        val at = when (lastKnownState) {
            DAISY_BATTLE_ACTION_SELECT -> addrs?.action
            DAISY_BATTLE_MOVE_SELECT -> addrs?.move
            else -> null
        }
        menuCursor = at?.let { a ->
            runCatching { read(a + lastBattler, 1)?.get(0)?.toInt()?.and(0xFF) }.getOrNull()?.takeIf { it in 0..3 }
        } ?: -1
    }

    fun onState(activeBattler: Int, state: Int, cursor: Int = -1) {
        synchronized(lock) {
            gen1Cursor = cursor
            lastKnownState = state
            lastBattler = activeBattler.coerceIn(0, 3)
            gameState = state
            if (pickCell >= 0 || gbPickCell >= 0) return

            if (awaitingTargetConfirm && queue.isEmpty() && framesLeft == 0) {
                when (state) {
                    DAISY_BATTLE_TARGET_SELECT -> {
                        awaitingTargetConfirm = false
                        pressLocked(NativeLib.KEY_A)
                    }
                    DAISY_BATTLE_BUSY -> Unit
                    else -> awaitingTargetConfirm = false
                }
            }

            val pending = pendingMoveIndex ?: return
            if (activeBattler != 0) {
                pendingMoveIndex = null
                return
            }
            if (state == DAISY_BATTLE_MOVE_SELECT && queue.isEmpty() && framesLeft == 0) {
                pendingMoveIndex = null
                queueMoveCellLocked(pending)
            }
        }
    }

    fun cancel() {
        synchronized(lock) { cancelLocked() }
    }

    private fun cancelLocked() {
        queue.clear()
        currentBits = 0
        framesLeft = 0
        pendingMoveIndex = null
        awaitingTargetConfirm = false
        pickCell = -1
        gbPickCell = -1
        runPresses = 0
        watchFrames = 0
        exclusiveFrames = 0
    }

    fun selectAction(actionIndex: Int) {
        synchronized(lock) {
            pendingMoveIndex = null
            if (gen1) queueGen1ActionLocked(actionIndex) else pickCellLocked(actionIndex, move = false)
            if (actionIndex == ACTION_RUN) {
                runPresses = if (runAsksFirst) 0 else RUN_PRESSES
                runGap = RUN_FIRST_GAP
                runLeftMenu = false
            }
        }
    }

    fun selectMove(moveIndex: Int) {
        synchronized(lock) {
            if (lastKnownState == DAISY_BATTLE_ACTION_SELECT) {
                pendingMoveIndex = moveIndex
                if (gen1) queueGen1ActionLocked(0) else pickCellLocked(0, move = false)
            } else {
                pendingMoveIndex = null
                queueMoveCellLocked(moveIndex)
            }
        }
    }

    fun back() {
        synchronized(lock) {
            pendingMoveIndex = null
            if (gen1) pressGbLocked(NativeLib.KEY_B) else pressLocked(NativeLib.KEY_B)
        }
    }

    private fun col(index: Int) = index and 1
    private fun row(index: Int) = (index shr 1) and 1

    private fun queueCellLocked(col: Int, row: Int) {
        pressAndSettleLocked(NativeLib.KEY_LEFT)
        pressAndSettleLocked(NativeLib.KEY_UP)
        if (col == 1) pressAndSettleLocked(NativeLib.KEY_RIGHT)
        if (row == 1) pressAndSettleLocked(NativeLib.KEY_DOWN)
        pressLocked(NativeLib.KEY_A)
    }

    private fun pressAndSettleLocked(bit: Int) {
        pressLocked(bit)
        waitFramesLocked(20)
    }

    private fun waitFramesLocked(frames: Int) {
        queue.addLast(Step(0, frames))
    }

    private fun queueMoveCellLocked(moveIndex: Int) {
        if (gen1) {
            if (gbPickLocked(DAISY_BATTLE_MOVE_SELECT, moveIndex)) return
            val from = gen1Cursor.takeIf { it in 0..3 } ?: 0
            repeat(kotlin.math.abs(moveIndex - from)) {
                pressAndSettleLocked(if (moveIndex > from) NativeLib.KEY_DOWN else NativeLib.KEY_UP)
            }
            pressLocked(NativeLib.KEY_A)
            return
        }
        pickCellLocked(moveIndex, move = true)
        awaitingTargetConfirm = true
    }

    private fun pickCellLocked(index: Int, move: Boolean) {
        val menus = cursorAddrs?.menus ?: MenuCells.GEN3
        val value = if (move) index else menus.actionValue(index)
        if (value < 0) return
        if (cursorAddrs == null) return queueCellLocked(col(index), row(index))
        pickCell = value
        pickMove = move
        pickPresses = 0
    }

    private fun drivePickLocked() {
        if (pickCell < 0) return
        val addrs = cursorAddrs ?: return pickFallbackLocked()
        val cur = runCatching {
            read((if (pickMove) addrs.move else addrs.action) + lastBattler, 1)?.get(0)?.toInt()?.and(0xFF)
        }.getOrNull()
        if (cur == null || cur !in 0..3) return pickFallbackLocked()
        if (cur != pickCell && pickPresses == 0) {
            val addr = (if (pickMove) addrs.move else addrs.action) + lastBattler
            val set = runCatching {
                write(addr, byteArrayOf(pickCell.toByte())) &&
                    (read(addr, 1)?.get(0)?.toInt()?.and(0xFF) == pickCell)
            }.getOrDefault(false)
            if (set) {
                pickCell = -1
                pressLocked(NativeLib.KEY_A)
                return
            }
        }
        if (cur == pickCell) {
            pickCell = -1
            pressLocked(NativeLib.KEY_A)
            return
        }
        if (++pickPresses > MAX_PICK_PRESSES) return pickFallbackLocked()
        val m = addrs.menus
        pressLocked(
            when {
                m.col(cur, pickMove) != m.col(pickCell, pickMove) ->
                    if (m.col(pickCell, pickMove) == 1) NativeLib.KEY_RIGHT else NativeLib.KEY_LEFT
                else -> if (m.row(pickCell, pickMove) > m.row(cur, pickMove)) NativeLib.KEY_DOWN else NativeLib.KEY_UP
            },
        )
    }

    private fun pickFallbackLocked() {
        val cell = pickCell
        pickCell = -1
        val m = cursorAddrs?.menus ?: MenuCells.GEN3
        if (m == MenuCells.GEN3) return queueCellLocked(col(cell), row(cell))
        if (pickMove) {
            repeat(NUM_MOVE_ROWS) { pressAndSettleLocked(NativeLib.KEY_UP) }
            repeat(m.row(cell, true)) { pressAndSettleLocked(NativeLib.KEY_DOWN) }
            pressLocked(NativeLib.KEY_A)
        } else queueCellLocked(m.col(cell, false), m.row(cell, false))
    }

    private fun queueGen1ActionLocked(actionIndex: Int) {
        val target = when (actionIndex) { 0 -> 0; 1 -> 2; 2 -> 1; else -> 3 }
        if (gbPickLocked(DAISY_BATTLE_ACTION_SELECT, target)) return
        val from = gen1Cursor.takeIf { it in 0..3 } ?: 0
        if ((from and 1) != (target and 1)) pressAndSettleLocked(if (target and 1 == 1) NativeLib.KEY_RIGHT else NativeLib.KEY_LEFT)
        if ((from shr 1) != (target shr 1)) pressAndSettleLocked(if (target shr 1 == 1) NativeLib.KEY_DOWN else NativeLib.KEY_UP)
        pressLocked(NativeLib.KEY_A)
    }

    private fun gbPickLocked(menu: Int, cell: Int): Boolean {
        if (gbBattleMenu == null) return false
        gbPickMenu = menu
        gbPickCell = cell
        gbPickPresses = 0
        gbPickFrames = 0
        gbPickA = -1
        return true
    }

    private fun driveGbPickLocked() {
        if (gbPickCell < 0) return
        val gb = gbBattleMenu ?: return endGbPickLocked()
        val (state, cur) = runCatching { gb() }.getOrNull() ?: return endGbPickLocked()
        val waiting = state == gbPickMenu
        if (gbPickA >= 0) {
            if (!waiting || cur != gbPickCell) return endGbPickLocked()
            if (gbPickFrames - gbPickA < GB_REPRESS_FRAMES) return
            if (++gbPickPresses > MAX_GB_PICK_PRESSES) return endGbPickLocked()
            pressLocked(NativeLib.KEY_A)
            gbPickA = gbPickFrames
            return
        }
        if (!waiting) {
            if (gbPickFrames > MENU_TIMEOUT_FRAMES) endGbPickLocked()
            return
        }
        if (cur == gbPickCell) {
            pressLocked(NativeLib.KEY_A)
            gbPickA = gbPickFrames
            return
        }
        if (++gbPickPresses > MAX_GB_PICK_PRESSES) return endGbPickLocked()
        pressLocked(
            when {
                gbPickMenu == DAISY_BATTLE_MOVE_SELECT -> if (gbPickCell > cur) NativeLib.KEY_DOWN else NativeLib.KEY_UP
                (cur and 1) != (gbPickCell and 1) -> if (gbPickCell and 1 == 1) NativeLib.KEY_RIGHT else NativeLib.KEY_LEFT
                else -> if (gbPickCell shr 1 == 1) NativeLib.KEY_DOWN else NativeLib.KEY_UP
            },
        )
        waitFramesLocked(GB_PICK_SETTLE_FRAMES)
    }

    private fun endGbPickLocked() {
        gbPickCell = -1
    }

    private fun driveRunLocked() {
        if (runPresses <= 0 || pickCell >= 0) return
        when {
            lastKnownState == DAISY_BATTLE_NONE -> runPresses = 0
            runLeftMenu && lastKnownState == DAISY_BATTLE_ACTION_SELECT -> runPresses = 0
            else -> {
                if (lastKnownState != DAISY_BATTLE_ACTION_SELECT) runLeftMenu = true
                if (--runGap > 0) return
                runGap = RUN_PRESS_GAP
                val read = stateNow ?: run {
                    pressLocked(NativeLib.KEY_B)
                    runPresses--
                    return
                }
                when (runCatching { read() }.getOrNull()) {
                    DAISY_BATTLE_BUSY -> {
                        runLeftMenu = true
                        pressLocked(NativeLib.KEY_A)
                        runPresses--
                    }
                    DAISY_BATTLE_ACTION_SELECT -> runPresses--
                    else -> runPresses = 0
                }
            }
        }
    }

    private fun pressGbLocked(bit: Int) {
        queue.addLast(Step(bit, GB_PRESS_FRAMES))
        queue.addLast(Step(0, GB_PRESS_FRAMES))
    }

    private fun pressLocked(bit: Int) {
        queue.addLast(Step(bit, 1))
        queue.addLast(Step(0, 1))
    }

    companion object {
        private const val ACTION_RUN = 3
        private const val NUM_MOVE_ROWS = 3
        private const val MENU_TIMEOUT_FRAMES = 240
        private const val MAX_PICK_PRESSES = 8
        private const val GB_PRESS_FRAMES = 2
        private const val GB_REPRESS_FRAMES = 8
        private const val GB_PICK_SETTLE_FRAMES = 4
        private const val MAX_GB_PICK_PRESSES = 12
        private const val RUN_PRESSES = 6
        private const val RUN_FIRST_GAP = 45
        private const val RUN_PRESS_GAP = 30
        private const val WATCH_TIMEOUT_FRAMES = 300
        private const val EXCLUSIVE_TIMEOUT_FRAMES = 1200
    }
}
