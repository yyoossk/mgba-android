package com.mgba.emulator

// GUIDE の手書きデータとボス進行の実行時処理（原本 Guide.kt / GuideScreen.kt の移植）。
// ガイドデータは置き場の daisy/guides/*.json（原本ソースから機械抽出したもの）。
// Based on PokeDaisy by Lidor Itzhari - https://github.com/lidor30/pokedaisy (GPL v3)

import org.json.JSONArray
import org.json.JSONObject

/** 原本 SaveBank と同じ（firstId, sb1Off, count） */
data class DaisySaveBank(val firstId: Int, val sb1Off: Long, val count: Int)

const val DAISY_GBA_VAR_HOUR = 0x10000
const val DAISY_GBA_VAR_TRAINER_ID = 0x10010

/** 原本 SaveProgress の移植：フラグと変数を、バンク付きで読む。 */
class DaisyProgress(
    private val flags: ByteArray,
    private val vars: ByteArray,
    private val flagBanks: List<Pair<DaisySaveBank, ByteArray>> = emptyList(),
    private val varBanks: List<Pair<DaisySaveBank, ByteArray>> = emptyList(),
) {
    fun flag(n: Int): Boolean {
        flagBanks.firstOrNull { (b, _) -> n - b.firstId in 0 until b.count }?.let { (b, bytes) ->
            val i = n - b.firstId
            return (if (i / 8 < bytes.size) bytes[i / 8].toInt() else 0) shr (i % 8) and 1 != 0
        }
        return (if (n >= 0 && n / 8 < flags.size) flags[n / 8].toInt() else 0) shr (n % 8) and 1 != 0
    }

    fun variable(id: Int): Int {
        varBanks.firstOrNull { (b, _) -> id - b.firstId in 0 until b.count }?.let { (b, bytes) ->
            val i = (id - b.firstId) * 2
            return if (i + 1 < bytes.size) (bytes[i].toInt() and 0xFF) or ((bytes[i + 1].toInt() and 0xFF) shl 8) else 0
        }
        val i = (id - 0x4000) * 2
        return if (i >= 0 && i + 1 < vars.size) (vars[i].toInt() and 0xFF) or ((vars[i + 1].toInt() and 0xFF) shl 8) else 0
    }
}

/** ボスの手持ち1匹（種族は全国図鑑番号、技・持ち物は原本の ID） */
data class DaisyGuideMon(val species: Int, val level: Int, val heldItem: Int, val moves: List<Int>)

// ---- 規則の評価（抽出ハーネスと同じ意味論） ----

private fun daisyWhenMatches(whenObj: JSONObject, p: DaisyProgress): Boolean {
    val keys = whenObj.keys()
    while (keys.hasNext()) {
        val k = keys.next()
        if (k.startsWith("v")) {
            val id = k.substring(1).toIntOrNull() ?: return false
            if (p.variable(id) != whenObj.optInt(k, 0)) return false
        } else {
            val n = k.toIntOrNull() ?: return false
            if ((if (p.flag(n)) 1 else 0) != whenObj.optInt(k, 0)) return false
        }
    }
    return true
}

/** done 規則 → 真偽 */
fun daisyEvalDoneRule(rule: JSONObject, p: DaisyProgress): Boolean {
    if (rule.has("flag")) return p.flag(rule.optInt("flag", 0))
    if (rule.has("const")) return rule.optBoolean("const", false)
    if (rule.has("any")) {
        // 要素はフラグ番号（原本 league 等の compact 形）または規則オブジェクト
        val arr = rule.optJSONArray("any") ?: return false
        return (0 until arr.length()).any {
            val el = arr.opt(it)
            if (el is Number) p.flag(el.toInt()) else daisyEvalDoneRule(el as? JSONObject ?: JSONObject(), p)
        }
    }
    if (rule.has("all")) {
        val arr = rule.optJSONArray("all") ?: return false
        return (0 until arr.length()).all {
            val el = arr.opt(it)
            if (el is Number) p.flag(el.toInt()) else daisyEvalDoneRule(el as? JSONObject ?: JSONObject(), p)
        }
    }
    if (rule.has("table")) {
        val t = rule.optJSONObject("table") ?: return false
        val flags = t.optJSONArray("flags") ?: return false
        var mask = 0
        for (i in 0 until flags.length()) if (p.flag(flags.optInt(i, 0))) mask = mask or (1 shl i)
        val on = t.optJSONArray("on") ?: return false
        return (0 until on.length()).any { on.optInt(it, -1) == mask }
    }
    if (rule.has("polishedRematch")) {
        val r = rule.optJSONObject("polishedRematch") ?: return false
        val badges = (0 until 16).count { p.flag(r.optInt("badgeBase", 0x10000) + it) }
        return p.flag(r.optInt("again", 0)) || (badges == 16 && p.flag(r.optInt("own", 0)))
    }
    if (rule.has("cases")) {
        val cases = rule.optJSONArray("cases") ?: return false
        for (i in 0 until cases.length()) {
            val c = cases.optJSONObject(i) ?: continue
            if (daisyWhenMatches(c.optJSONObject("when") ?: JSONObject(), p)) return c.optBoolean("out", false)
        }
        return rule.optBoolean("default", false)
    }
    return false
}

/** 値の規則 → 整数（trainer のキー） */
fun daisyEvalValueRule(rule: JSONObject, p: DaisyProgress): Int {
    if (rule.has("const")) return rule.optInt("const", 0)
    if (rule.has("flagElse")) {
        val f = rule.optJSONObject("flagElse") ?: return 0
        return if (p.flag(f.optInt("flag", 0))) f.optInt("then", 0) else f.optInt("else", 0)
    }
    if (rule.has("varMap")) {
        val v = rule.optJSONObject("varMap") ?: return 0
        val map = v.optJSONObject("map") ?: return v.optInt("default", 0)
        val value = p.variable(v.optInt("var", 0))
        return if (map.has(value.toString())) map.optInt(value.toString(), 0) else v.optInt("default", 0)
    }
    if (rule.has("badgeCount")) {
        val b = rule.optJSONObject("badgeCount") ?: return 0
        val flags = b.optJSONArray("flags") ?: return 0
        var count = 0
        for (i in 0 until flags.length()) if (p.flag(flags.optInt(i, 0))) count++
        val map = b.optJSONObject("map")
        return if (map != null && map.has(count.toString())) map.optInt(count.toString(), 0)
        else b.optInt("default", 0)
    }
    if (rule.has("badgePick")) {
        val b = rule.optJSONObject("badgePick") ?: return 0
        val flags = b.optJSONArray("flags") ?: return 0
        var count = 0
        for (i in 0 until flags.length()) if (p.flag(flags.optInt(i, 0))) count++
        var out = b.optInt("default", 0)
        var best = -1
        val th = b.optJSONArray("thresholds")
        if (th != null) for (i in 0 until th.length()) {
            val pair = th.optJSONArray(i) ?: continue
            val min = pair.optInt(0, 0)
            if (count >= min && min > best) { best = min; out = pair.optInt(1, out) }
        }
        return out
    }
    if (rule.has("flagVarAdd")) {
        val f = rule.optJSONObject("flagVarAdd") ?: return 0
        var out = f.optInt("base", 0)
        if (p.flag(f.optInt("flag", 0))) out += f.optInt("flagDelta", 0)
        val value = p.variable(f.optInt("var", 0))
        val deltas = f.optJSONObject("varDeltas")
        out += if (deltas != null && deltas.has(value.toString())) deltas.optInt(value.toString(), 0)
        else f.optInt("defaultDelta", 0)
        return out
    }
    if (rule.has("cases")) {
        val cases = rule.optJSONArray("cases") ?: return 0
        for (i in 0 until cases.length()) {
            val c = cases.optJSONObject(i) ?: continue
            if (daisyWhenMatches(c.optJSONObject("when") ?: JSONObject(), p)) return c.optInt("out", 0)
        }
        return rule.optInt("default", 0)
    }
    return 0
}

// ---- ボスページの組み立て（原本 GuideScreen の bossPage の移植） ----

class DaisyGuideBoss(
    val title: String,
    val where: String,
    val doneRule: JSONObject,
    val trainerRule: JSONObject?,
    val variants: JSONArray?,
    val variantsRule: JSONObject?,
)

fun daisyGuideBosses(guide: JSONObject?): List<DaisyGuideBoss> {
    val arr = guide?.optJSONArray("bosses") ?: return emptyList()
    return (0 until arr.length()).mapNotNull { i ->
        val b = arr.optJSONObject(i) ?: return@mapNotNull null
        DaisyGuideBoss(
            b.optString("title", ""), b.optString("where", ""),
            b.optJSONObject("done") ?: JSONObject(), b.optJSONObject("trainer"),
            b.optJSONArray("variants"), b.optJSONObject("variantsRule"),
        )
    }
}

/** 値の規則のうち、結果が (ラベル, キー) の並びになる形（variantsRule 用）。 */
private fun daisyEvalPairsRule(rule: JSONObject, p: DaisyProgress): List<Pair<String?, Int>> {
    fun pairsOf(arr: JSONArray?): List<Pair<String?, Int>> {
        if (arr == null) return emptyList()
        return (0 until arr.length()).mapNotNull { i ->
            val pair = arr.optJSONArray(i) ?: return@mapNotNull null
            if (pair.length() < 2) return@mapNotNull null
            val rawLabel = pair.opt(0)
            val label = if (rawLabel == null || rawLabel == JSONObject.NULL) null else pair.optString(0, "")
            label to pair.optInt(1, 0)
        }
    }
    if (rule.has("const")) return pairsOf(rule.optJSONArray("const"))
    if (rule.has("flagElse")) {
        val f = rule.optJSONObject("flagElse") ?: return emptyList()
        return pairsOf(f.optJSONArray(if (p.flag(f.optInt("flag", 0))) "then" else "else"))
    }
    if (rule.has("varMap")) {
        val v = rule.optJSONObject("varMap") ?: return emptyList()
        val map = v.optJSONObject("map")
        val value = p.variable(v.optInt("var", 0))
        val hit = map?.optJSONArray(value.toString())
        return if (hit != null) pairsOf(hit) else pairsOf(v.optJSONArray("default"))
    }
    if (rule.has("badgeCount")) {
        val b = rule.optJSONObject("badgeCount") ?: return emptyList()
        val flags = b.optJSONArray("flags") ?: return emptyList()
        var count = 0
        for (i in 0 until flags.length()) if (p.flag(flags.optInt(i, 0))) count++
        val hit = b.optJSONObject("map")?.optJSONArray(count.toString())
        return if (hit != null) pairsOf(hit) else pairsOf(b.optJSONArray("default"))
    }
    if (rule.has("cases")) {
        val cases = rule.optJSONArray("cases") ?: return emptyList()
        for (i in 0 until cases.length()) {
            val c = cases.optJSONObject(i) ?: continue
            if (daisyWhenMatches(c.optJSONObject("when") ?: JSONObject(), p)) {
                return pairsOf(c.optJSONArray("out"))
            }
        }
        return pairsOf(rule.optJSONArray("default"))
    }
    return emptyList()
}

/** (ラベル, トレーナーキー) の組。ラベルが無ければ null。 */
private fun daisyBossTeams(
    boss: DaisyGuideBoss, p: DaisyProgress,
): List<Pair<String?, Int>> {
    boss.variantsRule?.let { vr ->
        if (vr.has("modes")) {
            val labels = vr.optJSONArray("labels") ?: return emptyList()
            val base = boss.trainerRule?.let { daisyEvalValueRule(it, p) } ?: 0
            return (0 until labels.length()).map { k -> labels.optString(k, "") to (base or (k shl 16)) }
        }
        return daisyEvalPairsRule(vr, p)
    }
    boss.variants?.let { v ->
        if (v.length() > 0) {
            return (0 until v.length()).mapNotNull { i ->
                val pair = v.optJSONArray(i) ?: return@mapNotNull null
                pair.optString(0, "") to pair.optInt(1, 0)
            }
        }
    }
    val key = boss.trainerRule?.let { daisyEvalValueRule(it, p) } ?: return emptyList()
    return listOf(null to key)
}

/**
 * 原本の NEXT BOSS ページ。戻り値は (見出し, 注記, 手持ち) の節の並び。
 * 全て倒した場合は原本どおり ALL DONE の1節。
 */
fun daisyBossSections(
    guide: JSONObject?,
    progress: DaisyProgress,
    bestLevel: Int?,
    partyOf: (Int) -> List<DaisyGuideMon>?,
): List<Triple<String, String?, List<DaisyGuideMon>>> {
    val bosses = daisyGuideBosses(guide)
    val order = guide?.optJSONArray("bossOrder")
    val ordered = if (order != null && order.length() > 0) {
        val byTitle = bosses.associateBy { it.title }
        (0 until order.length()).mapNotNull { byTitle[order.optString(it, "")] }
            .ifEmpty { bosses }
    } else bosses
    val ahead = ordered.filter { !daisyEvalDoneRule(it.doneRule, progress) }
    if (ahead.isEmpty()) {
        return listOf(Triple("ALL DONE", "Every boss is beaten.", emptyList()))
    }
    val out = mutableListOf<Triple<String, String?, List<DaisyGuideMon>>>()
    ahead.forEachIndexed { i, boss ->
        val teams = daisyBossTeams(boss, progress)
        teams.forEachIndexed { k, (label, key) ->
            val team = partyOf(key) ?: emptyList()
            val ace = team.maxOfOrNull { it.level }
            val heading = (if (i == 0 && k == 0) "NEXT: ${boss.title}" else boss.title) +
                (if (label != null) " · $label" else "")
            val note = boss.where +
                (if (ace != null) " · ${team.size} POKéMON · UP TO LV $ace" else "") +
                (if (k == 0 && i == 0 && bestLevel != null) " · YOUR BEST LV $bestLevel" else "")
            out += Triple(heading, note, team)
        }
    }
    return out
}

// ---- 第1・第2世代の進行 ----

private fun daisyWramx(mem: DaisyMem, bank: Int, addr: Long, len: Int): ByteArray =
    mem.read(addr, len, bank) ?: ByteArray(0)

/** 原本 GuideGen1 の readGen1Progress の移植。guideRam が無いゲーム（PureRGB）は null。 */
fun daisyGen1GuideProgress(mem: DaisyMem, ram: JSONObject?): DaisyProgress? {
    ram ?: return null
    fun rd(addrKey: String, lenKey: String): ByteArray {
        val addr = ram.optLong(addrKey, 0)
        val len = ram.optInt(lenKey, 0)
        if (addr == 0L || len <= 0) return ByteArray(0)
        return if (addr in 0xD000L until 0xE000L) daisyWramx(mem, 1, addr, len) else mem.read(addr, len) ?: ByteArray(0)
    }
    val eventFlags = rd("eventFlags", "eventBytes")
    fun bank(base: Int, addrKey: String, bytesKey: String): Pair<DaisySaveBank, ByteArray> =
        DaisySaveBank(base, 0, ram.optInt(bytesKey, 0) * 8) to rd(addrKey, bytesKey)
    fun oneByte(addrKey: String): ByteArray {
        val addr = ram.optLong(addrKey, 0)
        if (addr == 0L) return byteArrayOf(0, 0)
        val b = if (addr in 0xD000L until 0xE000L) daisyWramx(mem, 1, addr, 1) else mem.read(addr, 1) ?: ByteArray(0)
        return byteArrayOf(b.firstOrNull() ?: 0, 0)
    }
    val teamVar = DaisySaveBank(0x10000, 0, 1) to oneByte("teamVar")
    return DaisyProgress(
        eventFlags, ByteArray(0),
        listOf(
            bank(0x10000, "missable", "missableBytes"),
            bank(0x20000, "hiddenItems", "hiddenItemBytes"),
            bank(0x30000, "trades", "tradeBytes"),
            DaisySaveBank(0x40000, 0, 8) to oneByte("badges"),
        ),
        listOf(teamVar),
    )
}

/** 原本 GuideCrystal 系の readCrystalProgress / readPolishedProgress の移植（ram はガイドデータ内）。 */
fun daisyGen2GuideProgress(mem: DaisyMem, guide: JSONObject?): DaisyProgress? {
    val ram = guide?.optJSONObject("ram") ?: return null
    fun crRam(addr: Long, len: Int): ByteArray =
        if (addr >= 0xD000L) daisyWramx(mem, 1, addr, len) else mem.read(addr, len) ?: ByteArray(0)
    val flags = crRam(ram.optLong("eventFlags", 0), ram.optInt("eventBytes", 0))
    val flagBanks = mutableListOf<Pair<DaisySaveBank, ByteArray>>()
    if (ram.has("badges")) flagBanks += DaisySaveBank(0x10000, 0, 16) to crRam(ram.optLong("badges", 0), 2)
    if (ram.has("tradeFlags")) flagBanks += DaisySaveBank(0x20000, 0, ram.optInt("tradeBytes", 0) * 8) to
        crRam(ram.optLong("tradeFlags", 0), ram.optInt("tradeBytes", 0))
    val varBanks = mutableListOf<Pair<DaisySaveBank, ByteArray>>()
    if (ram.has("timeOfDay")) varBanks += DaisySaveBank(0x10000, 0, 1) to
        byteArrayOf(crRam(ram.optLong("timeOfDay", 0), 1).firstOrNull() ?: 0, 0)
    return DaisyProgress(flags, ByteArray(0), flagBanks, varBanks)
}

/** ガイドデータの teams 表からボスの手持ちを引く（第1・第2世代）。Polished はレベル換算と faithful 表の上書きを行う。 */
fun daisyGuideTeamParty(guide: JSONObject?, trainerKey: Int, cfg: JSONObject): List<DaisyGuideMon>? {
    guide ?: return null
    val teams = guide.optJSONObject("teams") ?: return null
    val faithful = cfg.optBoolean("polishedFaithful", false)
    val arr = (if (faithful) guide.optJSONObject("teamsFaithful")?.optJSONArray(trainerKey.toString()) else null)
        ?: teams.optJSONArray(trainerKey.toString()) ?: return null
    val polished = guide.optJSONObject("polished")
    return (0 until arr.length()).mapNotNull { i ->
        val m = arr.optJSONObject(i) ?: return@mapNotNull null
        var level = m.optInt("level", 0)
        if (polished != null) {
            // 原本の換算は所持バッジ数が要る（表示側が daisyPolishedBadgesForParty を設定する）
            level = daisyPolishedLevel(level, daisyPolishedBadgesForParty)
        }
        val movesArr = m.optJSONArray("moves")
        DaisyGuideMon(
            m.optInt("species", 0), level, m.optInt("item", 0),
            if (movesArr != null) (0 until movesArr.length()).map { movesArr.optInt(it, 0) } else emptyList(),
        )
    }
}

/** Polished のレベル換算に使うバッジ数（daisyBossSectionsGen2 が設定する） */
var daisyPolishedBadgesForParty: Int = 0

/** 原本 GuidePolishedCrystal の level(raw, badges) の移植。 */
fun daisyPolishedLevel(raw: Int, badges: Int): Int {
    if (raw <= 100) return raw
    val base = intArrayOf(9, 11, 17, 22, 26, 30, 35, 39, 43, 46, 50, 53, 57, 60, 63, 66, 70)
    val v = base[badges.coerceIn(0, 16)] + (raw - 101)
    return when {
        v < 2 -> 2
        v < 100 -> v
        v < 101 -> 99
        else -> 2
    }
}

/** GB のタイプ ID → 第3世代のタイプ ID（CompanionDaisy.kt の gbTypeToGen3 と同じ表） */
private fun daisyGbTypeToGen3(t: Int): Int = when (t) {
    0 -> 0; 1 -> 1; 2 -> 2; 3 -> 3; 4 -> 4; 5 -> 5
    6 -> 2
    7 -> 6; 8 -> 7; 9 -> 8
    20 -> 10; 21 -> 11; 22 -> 12; 23 -> 13; 24 -> 14; 25 -> 15; 26 -> 16; 27 -> 17
    else -> 9
}

/**
 * 種族のタイプ（第3世代のタイプ ID の組）。ボス項目のタイプ表示用。
 * 第3世代: pokedex.speciesInfo + species × baseStats.stride + baseStats.typesOff の2バイト。
 * 第1世代: pokedex.baseStats [bank, addr]、図鑑番号順28バイト、タイプは +5/+6。
 * 第2世代: pokedex.baseData [bank, addr]、baseDataSize バイト、タイプは +7/+8。
 */
fun daisySpeciesTypes(mem: DaisyMem, gen: Int, cfg: JSONObject, species: Int): Pair<Int, Int>? {
    val dex = cfg.optJSONObject("pokedex") ?: return null
    return runCatching {
        when (gen) {
            1 -> {
                val bs = dex.optJSONArray("baseStats") ?: return null
                val bank = bs.optInt(0, 0)
                val addr = bs.optLong(1, 0)
                if (addr == 0L || species < 1) return null
                val raw = mem.read(addr + (species - 1) * 28L + 5, 2, bank) ?: return null
                if (raw.size < 2) return null
                daisyGbTypeToGen3(raw[0].toInt() and 0xFF) to daisyGbTypeToGen3(raw[1].toInt() and 0xFF)
            }
            2 -> {
                val bd = dex.optJSONArray("baseData") ?: return null
                val bank = bd.optInt(0, 0)
                val addr = bd.optLong(1, 0)
                val size = dex.optInt("baseDataSize", 32)
                if (addr == 0L || species < 1) return null
                val raw = mem.read(addr + (species - 1) * size.toLong() + 7, 2, bank) ?: return null
                if (raw.size < 2) return null
                daisyGbTypeToGen3(raw[0].toInt() and 0xFF) to daisyGbTypeToGen3(raw[1].toInt() and 0xFF)
            }
            else -> {
                val info = dex.optLong("speciesInfo", 0)
                val bs = dex.optJSONObject("baseStats") ?: return null
                if (info == 0L) return null
                val raw = mem.read(
                    info + species.toLong() * bs.optInt("stride", 28) + bs.optInt("typesOff", 6), 2,
                ) ?: return null
                if (raw.size < 2) return null
                (raw[0].toInt() and 0xFF) to (raw[1].toInt() and 0xFF)
            }
        }
    }.getOrNull()
}

// ---- 手書きページ ----

class DaisyGuideEntry(
    val title: String,
    val answer: String,
    val hint: String?,
    val detail: String?,
    val icon: Int,
    val owned: Boolean,
    val areas: List<String>,
    /** 所持判定の元（"flag" / "item" / "caught" と ID）。表示側がスナップショットで再判定する。 */
    val haveKind: String? = null,
    val haveId: Int = 0,
    /** caught のときの全国図鑑番号の並び（いずれか捕まえていれば所持扱い） */
    val haveIds: List<Int> = emptyList(),
)

class DaisyGuideSectionData(val heading: String, val note: String?, val entries: List<DaisyGuideEntry>)

class DaisyGuidePageData(val title: String, val sections: List<DaisyGuideSectionData>)

fun daisyAreaKey(name: String): String =
    name.uppercase().replace('É', 'E').filter { it.isLetterOrDigit() }

private fun daisyEntryFromJson(o: JSONObject, progress: DaisyProgress?): DaisyGuideEntry {
    val have = o.optJSONObject("have")
    val haveKind = when {
        have == null -> null
        have.has("flag") -> "flag"
        have.has("item") -> "item"
        have.has("caught") -> "caught"
        else -> null
    }
    val haveId = when (haveKind) {
        "flag" -> have!!.optInt("flag", 0)
        "item" -> have!!.optInt("item", 0)
        else -> 0
    }
    val haveIds = if (haveKind == "caught") {
        val arr = have!!.optJSONArray("caught")
        if (arr != null) (0 until arr.length()).map { arr.optInt(it, 0) } else emptyList()
    } else emptyList()
    val owned = haveKind == "flag" && progress != null && progress.flag(haveId)
    val areasArr = o.optJSONArray("areas")
    return DaisyGuideEntry(
        o.optString("title", ""), o.optString("answer", ""), o.optString("hint", "").ifEmpty { null },
        o.optString("detail", "").ifEmpty { null }, o.optInt("icon", 0), owned,
        if (areasArr != null) (0 until areasArr.length()).map { areasArr.optString(it, "") } else emptyList(),
        haveKind, haveId, haveIds,
    )
}

/** 手書きページ（randomized=false の通常表示。原本 GuideScreen の shownPages 相当） */
fun daisyHandwrittenPages(guide: JSONObject?, progress: DaisyProgress?): List<DaisyGuidePageData> {
    val pages = guide?.optJSONArray("pages") ?: return emptyList()
    return (0 until pages.length()).mapNotNull { pi ->
        val page = pages.optJSONObject(pi) ?: return@mapNotNull null
        val sectionsArr = page.optJSONArray("sections") ?: return@mapNotNull null
        val sections = (0 until sectionsArr.length()).mapNotNull { si ->
            val s = sectionsArr.optJSONObject(si) ?: return@mapNotNull null
            if (s.optString("randomized", "") == "ONLY") return@mapNotNull null
            val entriesArr = s.optJSONArray("entries") ?: return@mapNotNull null
            val entries = (0 until entriesArr.length()).mapNotNull { ei ->
                val e = entriesArr.optJSONObject(ei) ?: return@mapNotNull null
                if (e.optString("randomized", "") == "ONLY") return@mapNotNull null
                daisyEntryFromJson(e, progress)
            }
            DaisyGuideSectionData(s.optString("heading", ""), s.optString("note", "").ifEmpty { null }, entries)
        }
        DaisyGuidePageData(page.optString("title", ""), sections)
    }
}

/** 原本 GuideScreen の HERE（TO DO）の移植：今いるマップセクションに紐づく項目。 */
fun daisyGuideTodo(
    guide: JSONObject?,
    progress: DaisyProgress?,
    currentMapName: String,
): List<DaisyGuideEntry> {
    val key = daisyAreaKey(currentMapName)
    if (key.isEmpty()) return emptyList()
    return daisyHandwrittenPages(guide, progress)
        .filter { it.title != "TIPS" }
        .flatMap { it.sections }
        .flatMap { it.entries }
        .filter { e -> e.areas.any { daisyAreaKey(it) == key } }
        .distinctBy { it.title }
}
