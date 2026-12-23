package com.mgba.emulator

import android.content.Context
import java.io.File
import java.util.zip.CRC32

/**
 * ROM を調べる：CRC32 を No-Intro の一覧（DAT）と照らし合わせ、ヘッダーのおかしな所を見つける。
 *   DAT は設定の「No-Intro の DAT を取り込む」で入れる（何個でも）。CRC と名前だけを覚える。
 */
object RomCheck {
    class Result(
        val crc: Long,
        val size: Long,
        val datName: String?,  // 一覧で見つかった名前（なければ null）
        val datLoaded: Boolean,
        val problems: List<String>,
        val platform: String,
    )

    private fun indexFile(context: Context) = File(context.filesDir, "dat_index.txt")
    private fun systemsFile(context: Context) = File(context.filesDir, "dat_systems.txt")

    /** 照合に使う 3 機種の一覧（名前は libretro-database のファイル名そのまま） */
    val SYSTEMS = listOf("Nintendo - Game Boy Advance", "Nintendo - Game Boy Color", "Nintendo - Game Boy")

    private fun systemForPlatform(platform: String): String? = when (platform) {
        "GBA" -> "Nintendo - Game Boy Advance"
        "GBC" -> "Nintendo - Game Boy Color"
        "GB" -> "Nintendo - Game Boy"
        else -> null
    }

    /**
     * 取り込み済みの機種。索引は全機種分が 1 つのファイルに混ざるため、機種ごとの有無は別に覚える。
     * 記録ファイルが無いのに索引がある場合は、この仕組みより前に取り込んだものなので全部あるものとする。
     */
    fun haveSystems(context: Context): Set<String> {
        val f = systemsFile(context)
        if (!f.exists()) return if (datCount(context) > 0) SYSTEMS.toSet() else emptySet()
        return runCatching { f.readLines().map { it.trim() }.filter { it in SYSTEMS }.toSet() }.getOrDefault(emptySet())
    }

    private fun recordSystems(context: Context, systems: Collection<String>) {
        if (systems.isEmpty()) return
        val now = haveSystems(context) + systems
        runCatching { systemsFile(context).writeText(SYSTEMS.filter { it in now }.joinToString("\n")) }
    }

    /** DAT の頭のほうに書いてある機種名を探す（長い名前から。"Nintendo - Game Boy" が他の 2 つの頭に含まれるため） */
    private fun detectSystem(text: String): String? {
        val head = text.substring(0, minOf(text.length, 8192))
        return SYSTEMS.sortedByDescending { it.length }.firstOrNull { head.contains(it) }
    }

    /** その機種の ROM を調べるのに必要な DAT が欠けている分（機種名の一覧）。空なら揃っている */
    fun missingSystems(context: Context, platform: String): List<String> {
        val have = haveSystems(context)
        val need = systemForPlatform(platform)
        return if (need != null) listOf(need).filter { it !in have } else SYSTEMS.filter { it !in have }
    }

    /** 索引ファイルの印（大きさと更新日時）。DAT の取り込み・消去で変わる */
    private fun indexStamp(context: Context): String {
        val f = indexFile(context)
        return if (f.exists()) "${f.length()}_${f.lastModified()}" else "none"
    }

    /** datCount の控え（印が同じ間は数え直さない） */
    @Volatile private var datCountMemo: Pair<String, Int>? = null

    /** 取り込んである DAT の本数（ゲームの数） */
    fun datCount(context: Context): Int {
        // 従来は呼ぶたびに索引ファイルの全行を数えていた（見分けのたびに走り、重さの一因だった）
        val stamp = indexStamp(context)
        datCountMemo?.let { if (it.first == stamp) return it.second }
        val n = runCatching { indexFile(context).useLines { lines -> lines.count { it.isNotBlank() } } }.getOrDefault(0)
        datCountMemo = stamp to n
        return n
    }

    /** DAT（No-Intro の XML か clrmamepro の形式）を取り込む。戻り値は増えたゲームの数 */
    fun importDat(context: Context, text: String): Int {
        val found = LinkedHashMap<String, String>()
        // XML：<game name="…"> … <rom … crc="…"/>
        val xmlGame = Regex("""<(?:game|machine)\s+name="([^"]*)"[^>]*>(.*?)</(?:game|machine)>""", RegexOption.DOT_MATCHES_ALL)
        val xmlCrc = Regex("""crc="([0-9A-Fa-f]{8})"""")
        for (m in xmlGame.findAll(text)) {
            val name = unescape(m.groupValues[1])
            xmlCrc.findAll(m.groupValues[2]).forEach { found[it.groupValues[1].uppercase()] = name }
        }
        // clrmamepro：game ( name "…" … rom ( name "…" size 123 crc ABCD1234 … ) )
        if (found.isEmpty()) {
            val cmpGame = Regex("""game\s*\(\s*name\s+"([^"]*)"(.*?)\n\)""", RegexOption.DOT_MATCHES_ALL)
            val cmpCrc = Regex("""crc\s+([0-9A-Fa-f]{8})""")
            for (m in cmpGame.findAll(text)) {
                val name = m.groupValues[1]
                cmpCrc.findAll(m.groupValues[2]).forEach { found[it.groupValues[1].uppercase()] = name }
            }
        }
        if (found.isEmpty()) return 0
        detectSystem(text)?.let { recordSystems(context, listOf(it)) }
        val f = indexFile(context)
        val existing = HashMap<String, String>()
        if (f.exists()) f.forEachLine { line -> line.split('\t', limit = 2).takeIf { it.size == 2 }?.let { existing[it[0]] = it[1] } }
        val before = existing.size
        existing.putAll(found)
        f.writeText(existing.entries.joinToString("\n") { it.key + "\t" + it.value.replace('\t', ' ').replace('\n', ' ') })
        return existing.size - before
    }

    /** 第31弾：No-Intro の照合表を libretro-database（metadat/no-intro）から取ってきて取り込む。戻り値は増えた数（取れなければ -1） */
    fun downloadDats(context: Context): Int = downloadDats(context, SYSTEMS)

    /** 指定した機種分だけ取ってくる。取れた機種は取り込み済みとして覚える。戻り値は増えた数（1 つも取れなければ -1） */
    fun downloadDats(context: Context, systems: List<String>): Int {
        var added = 0
        var any = false
        for (system in systems) {
            val url = "https://raw.githubusercontent.com/libretro/libretro-database/master/metadat/no-intro/" +
                java.net.URLEncoder.encode(system, "UTF-8").replace("+", "%20") + ".dat"
            val text = runCatching { CheatsActivity.httpGet(url) }.getOrNull() ?: continue
            any = true
            added += importDat(context, text)
            recordSystems(context, listOf(system))
        }
        return if (any) added else -1
    }

    fun clearDats(context: Context) {
        indexFile(context).delete()
        systemsFile(context).delete()
    }

    private fun unescape(s: String) = s.replace("&amp;", "&").replace("&lt;", "<").replace("&gt;", ">").replace("&quot;", "\"").replace("&apos;", "'")

    /** 索引の表（CRC→名前）の控え。印が変わったら作り直す */
    @Volatile private var datTableMemo: Pair<String, Map<String, String>>? = null

    private fun datTable(context: Context): Map<String, String> {
        val stamp = indexStamp(context)
        datTableMemo?.let { if (it.first == stamp) return it.second }
        val f = indexFile(context)
        val map = HashMap<String, String>()
        // 従来の lookup と同じく、同じ CRC の行が複数あれば先に現れた行を使う
        if (f.exists()) runCatching {
            f.forEachLine { line ->
                val parts = line.split('\t', limit = 2)
                if (parts.size == 2 && parts[0] !in map) map[parts[0]] = parts[1]
            }
        }
        datTableMemo = stamp to map
        return map
    }

    private fun lookup(context: Context, crc: String): String? = datTable(context)[crc]

    /**
     * check の結果の控え（プロセス内）。キーは、ファイルの道・大きさ・更新日時と、
     * 索引の印、表示言語、調べる名前。従来は控えが無く、見分け（datName）のたびに
     * ROM の全読み＋CRC＋索引の走査が繰り返されていた
     */
    private val checkMemo = HashMap<String, Result>()

    fun check(context: Context, rom: File, name: String = rom.name): Result {
        val key = rom.absolutePath + "|" + rom.length() + "_" + rom.lastModified() + "|" + indexStamp(context) +
            "|" + context.resources.configuration.locales[0].language + "|" + name
        synchronized(checkMemo) { checkMemo[key]?.let { return it } }
        val result = checkNow(context, rom, name)
        synchronized(checkMemo) { checkMemo[key] = result }
        return result
    }

    private fun checkNow(context: Context, rom: File, name: String): Result {
        val data = rom.readBytes()
        val crc = CRC32().apply { update(data) }.value
        val crcText = String.format(java.util.Locale.US, "%08X", crc)
        val problems = ArrayList<String>()
        val ext = name.substringAfterLast('.', "").lowercase()
        val isGba = (data.size >= 0xC0 && (data[0xB2].toInt() and 0xFF) == 0x96) || ext in setOf("gba", "agb", "mb")
        if (isGba && data.size >= 0xC0 && (data[0xB2].toInt() and 0xFF) != 0x96) problems += context.getString(R.string.check_gba_fixed)
        val platform: String
        if (isGba && data.size < 0xC0) {
            // 拡張子だけで GBA と判断した小さすぎるファイル：見出しの場所を読む前に止める（前は範囲外を読んで結果が消えた）
            platform = "GBA"
            problems += context.getString(R.string.check_not_rom)
        } else if (isGba) {
            platform = "GBA"
            var c = 0
            for (k in 0xA0..0xBC) c -= data[k].toInt() and 0xFF
            if (((c - 0x19) and 0xFF) != (data[0xBD].toInt() and 0xFF)) problems += context.getString(R.string.check_gba_complement)
            val logoSum = (0x04 until 0xA0).sumOf { data[it].toInt() and 0xFF }
            if (logoSum == 0 || (0x04 until 0xA0).all { data[it] == data[0x04] }) problems += context.getString(R.string.check_logo)
            if (data.size > 32 * 1024 * 1024) problems += context.getString(R.string.check_too_big)
            val pow2 = data.size and (data.size - 1) == 0
            if (!pow2) problems += context.getString(R.string.check_odd_size, data.size / 1024)
        } else if (data.size >= 0x150) {
            platform = if ((data[0x143].toInt() and 0x80) != 0) "GBC" else "GB"
            var x = 0
            for (k in 0x134..0x14C) x = x - (data[k].toInt() and 0xFF) - 1
            if ((x and 0xFF) != (data[0x14D].toInt() and 0xFF)) problems += context.getString(R.string.check_gb_header)
            var sum = 0
            for (k in data.indices) if (k != 0x14E && k != 0x14F) sum += data[k].toInt() and 0xFF
            val want = ((data[0x14E].toInt() and 0xFF) shl 8) or (data[0x14F].toInt() and 0xFF)
            if ((sum and 0xFFFF) != want) problems += context.getString(R.string.check_gb_global)
            val romSizeCode = data[0x148].toInt() and 0xFF
            if (romSizeCode <= 8) {
                val expected = 32 * 1024 shl romSizeCode
                if (expected != data.size) problems += context.getString(R.string.check_gb_size, data.size / 1024, expected / 1024)
            }
        } else {
            platform = "?"
            problems += context.getString(R.string.check_not_rom)
        }
        return Result(crc, data.size.toLong(), lookup(context, crcText), datCount(context) > 0, problems, platform)
    }
}

/**
 * ゲームごとのおすすめ設定（アプリに入れてある一覧）。
 *   GBA はゲームコードの先頭 3 文字、GB はヘッダーの名前で探す。
 *   周辺機器（時計・振動・センサー）は mGBA 本体が自動で合わせるので、ここではアプリの設定だけを扱う。
 */
object Recommend {
    class Item(val key: String, val value: Any, val label: Int)

    private val gba: Map<String, List<Item>> = mapOf(
        // 傾き（コロコロパズル ハッピィパネッチュ！・ヨッシーの万有引力）
        "KHP" to listOf(Item("hwTilt", true, R.string.rec_tilt)),
        "KYG" to listOf(Item("hwTilt", true, R.string.rec_tilt)),
        // 回転（まわるメイドインワリオ）
        "RZW" to listOf(Item("hwGyro", true, R.string.rec_gyro), Item("hwRumble", true, R.string.rec_rumble)),
        // 振動（ドリルドーザー）
        "V49" to listOf(Item("hwRumble", true, R.string.rec_rumble)),
        // 太陽センサー（ボクらの太陽シリーズ）
        "U3I" to listOf(Item("hwLight", true, R.string.rec_light)),
        "U32" to listOf(Item("hwLight", true, R.string.rec_light)),
        "U33" to listOf(Item("hwLight", true, R.string.rec_light)),
        // ファミコンミニ（ROM の折り返し）
        "FBM" to listOf(Item("mirroring", true, R.string.rec_mirroring)),
        "FSM" to listOf(Item("mirroring", true, R.string.rec_mirroring)),
        "FZL" to listOf(Item("mirroring", true, R.string.rec_mirroring)),
        "FMR" to listOf(Item("mirroring", true, R.string.rec_mirroring)),
        "FDK" to listOf(Item("mirroring", true, R.string.rec_mirroring)),
        "FDM" to listOf(Item("mirroring", true, R.string.rec_mirroring)),
        "FXV" to listOf(Item("mirroring", true, R.string.rec_mirroring)),
        "FLB" to listOf(Item("mirroring", true, R.string.rec_mirroring)),
    )

    private val gb: Map<String, List<Item>> = mapOf(
        // ポケットプリンター対応
        "POKEMON YELLOW" to listOf(Item("printer", true, R.string.rec_printer)),
        "POKEMON_GLDAAUJ" to listOf(Item("printer", true, R.string.rec_printer)),
        "POKEMON_SLVAAXJ" to listOf(Item("printer", true, R.string.rec_printer)),
        "GAMEBOYCAMERA" to listOf(Item("printer", true, R.string.rec_printer)),
        "POCKETCAMERA" to listOf(Item("printer", true, R.string.rec_printer)),
        // モバイルアダプタ GB 対応（ポケモンクリスタル 日本版）
        "PM_CRYSTAL" to listOf(Item("mobileAdapter", true, R.string.rec_mobile), Item("printer", true, R.string.rec_printer)),
        // コロコロカービィ（傾き）
        "KIRBY TNT" to listOf(Item("hwTilt", true, R.string.rec_tilt)),
        "KORO2 KIRBY" to listOf(Item("hwTilt", true, R.string.rec_tilt)),
    )

    /** ROM から探す。見つからなければ空 */
    fun find(rom: File): List<Item> {
        val head = runCatching {
            java.io.RandomAccessFile(rom, "r").use { f ->
                val b = ByteArray(minOf(0x150L, f.length()).toInt())
                f.readFully(b)
                b
            }
        }.getOrNull() ?: return emptyList()
        if (head.size >= 0xC0 && (head[0xB2].toInt() and 0xFF) == 0x96) {
            val code = String(head, 0xAC, 3, Charsets.US_ASCII)
            return gba[code].orEmpty()
        }
        if (head.size >= 0x144) {
            val title = String(head, 0x134, 16, Charsets.US_ASCII).trimEnd { it <= ' ' || it == '\u0000' }
            gb[title]?.let { return it }
            // GBC のゲームは名前が 11 文字＋ゲームコードのこともある
            return gb.entries.firstOrNull { title.startsWith(it.key) }?.value.orEmpty()
        }
        return emptyList()
    }
}

/** 動作の記録（ログ）を見て、うまく動かない理由と直し方を挙げる */
object Diagnose {
    fun run(context: Context, log: String, isGba: Boolean): List<String> {
        val out = ArrayList<String>()
        fun has(s: String) = log.contains(s, ignoreCase = true)
        if (has("Savedata: Switching save types") || has("Unknown save")) out += context.getString(R.string.diag_savetype)
        if (has("Couldn't map ROM") || has("ROM 読み込み失敗")) out += context.getString(R.string.diag_rom)
        if (has("Bad memory") || has("Bad cartridge") || has("Unhandled")) out += context.getString(R.string.diag_badmem)
        if (has("illegal opcode") || has("Undefined instruction") || has("Hit illegal")) out += context.getString(R.string.diag_illegal)
        if (has("Invalid DMA")) out += context.getString(R.string.diag_dma)
        if (has("BIOS") && (has("checksum") || has("Couldn't"))) out += context.getString(R.string.diag_bios)
        if (has("Unknown MBC") || has("unknown mapper") || has("MBC: Unknown")) out += context.getString(R.string.diag_mbc)
        if (has("RTC") && has("dead")) out += context.getString(R.string.diag_rtc)
        if (has("SIO") && (has("Unknown") || has("not implemented"))) out += context.getString(R.string.diag_sio)
        if (has("Stub") || has("unimplemented")) out += context.getString(R.string.diag_stub)
        if (out.isEmpty()) out += context.getString(R.string.diag_nothing)
        return out.distinct()
    }

    /** 電池セーブの大きさから GBA のセーブの種類を言い当てる（mGBA の設定の値。分からなければ null） */
    fun saveTypeBySize(size: Long): Pair<String, Int>? = when (size) {
        512L -> "5" to R.string.savetype_eeprom512
        8192L -> "4" to R.string.savetype_eeprom
        32768L -> "1" to R.string.savetype_sram
        65536L -> "2" to R.string.savetype_flash512
        131072L -> "3" to R.string.savetype_flash1m
        else -> null
    }
}

/**
 * 互換性の表（assets/compat.json と、ネットから取った新しい版）。
 *   ゲームコード・ヘッダーの名前で探し、見つかった設定を「ゲームの設定がないときの既定」にする。
 *   新しい版は GitHub のこのアプリの置き場から週に 1 回取る（設定でオフにできる）。
 */
object CompatTable {
    /** 設定に混ぜて持つ「理由」のキー（設定としては使わない） */
    const val WHY = "_why"
    private const val UPDATE_URL = "https://raw.githubusercontent.com/yyoossk/mgba-android/main/app/src/main/assets/compat.json"
    private var cache: List<Pair<String, Map<String, String>>>? = null // (キー, 設定)。キーは "gba:XXXX" / "gb:NAME" / "device:メーカー/機種"

    private fun updateFile(context: Context) = File(context.filesDir, "compat_update.json")

    private fun parse(text: String): Pair<Int, List<Pair<String, Map<String, String>>>> {
        val root = org.json.JSONObject(text)
        val out = ArrayList<Pair<String, Map<String, String>>>()
        val games = org.json.JSONArray()
        root.optJSONArray("games")?.let { for (i in 0 until it.length()) games.put(it.get(i)) }
        root.optJSONArray("devices")?.let { for (i in 0 until it.length()) games.put(it.get(i)) } // 端末ごと（途切れやすい端末の安全な設定など）
        for (i in 0 until games.length()) {
            val g = games.optJSONObject(i) ?: continue
            val key = g.optString("device").takeIf { it.isNotEmpty() }?.let { "device:" + it.uppercase() }
                ?: g.optString("gba").takeIf { it.isNotEmpty() }?.let { "gba:" + it.uppercase() }
                ?: g.optString("gbaTitle").takeIf { it.isNotEmpty() }?.let { "gbatitle:" + it.uppercase() }
                ?: g.optString("gb").takeIf { it.isNotEmpty() }?.let { "gb:" + it.uppercase() }
                ?: g.optString("gbPrefix").takeIf { it.isNotEmpty() }?.let { "gbprefix:" + it.uppercase() } ?: continue
            val set = g.optJSONObject("set") ?: continue
            val m = HashMap<String, String>()
            set.keys().forEach { k -> m[k] = set.optString(k) }
            g.optString("why").takeIf { it.isNotEmpty() }?.let { m[WHY] = it } // なぜその設定にしたか（起動時に知らせる）
            out += key to m
        }
        return root.optInt("version") to out
    }

    private fun table(context: Context): List<Pair<String, Map<String, String>>> {
        cache?.let { return it }
        val builtIn = runCatching { parse(context.assets.open("compat.json").bufferedReader().readText()) }.getOrNull()
        val updated = runCatching { parse(updateFile(context).readText()) }.getOrNull()
        // 新しいほう（version が大きいほう）を使う
        val t = (if (updated != null && (builtIn == null || updated.first >= builtIn.first)) updated else builtIn)?.second ?: emptyList()
        cache = t
        return t
    }

    /** ROM から探す。見つからなければ空 */
    fun lookup(context: Context, rom: File): Map<String, String> {
        val head = runCatching {
            java.io.RandomAccessFile(rom, "r").use { f ->
                val b = ByteArray(minOf(0x150L, f.length()).toInt())
                f.readFully(b)
                b
            }
        }.getOrNull() ?: return emptyMap()
        val keys = ArrayList<String>()
        if (head.size >= 0xC0 && (head[0xB2].toInt() and 0xFF) == 0x96) {
            val code = String(head, 0xAC, 4, Charsets.ISO_8859_1).uppercase()
            val title = String(head, 0xA0, 12, Charsets.ISO_8859_1).trimEnd { it <= ' ' || it == '\u0000' }.uppercase()
            // 改造 ROM でゲームコードが壊れている（英数字でない）ときは、名前から元のゲームを推定する
            val codeOk = code.all { it in 'A'..'Z' || it in '0'..'9' }
            if (codeOk) {
                keys += "gba:$code"
                keys += "gba:" + code.take(3)
            }
            if (title.isNotEmpty()) keys += "gbatitle:$title"
            if (!codeOk) RomTitles.guessCode(title)?.let { keys += "gba:$it"; keys += "gba:" + it.take(3) }
        } else if (head.size >= 0x144) {
            keys += "gb:" + String(head, 0x134, 16, Charsets.US_ASCII).trimEnd { it <= ' ' || it == '\u0000' }.uppercase()
        }
        val t = table(context)
        // 端末ごとの設定（「メーカー/機種」の前の方が合えば当てる）を下に敷き、ゲームの設定を上に重ねる
        val dev = (android.os.Build.MANUFACTURER + "/" + android.os.Build.MODEL).uppercase()
        val out = HashMap<String, String>()
        val whys = ArrayList<String>()
        t.filter { it.first.startsWith("device:") && dev.startsWith(it.first.removePrefix("device:")) }.forEach { out.putAll(it.second); it.second[WHY]?.let(whys::add) }
        // 第29弾：GB のヘッダーの名前の前の方で合わせる（GBC のソフトは名前のうしろにメーカーの番号などが続くため）
        val gbName = keys.firstOrNull { it.startsWith("gb:") }?.removePrefix("gb:")
        if (gbName != null) t.filter { it.first.startsWith("gbprefix:") && gbName.startsWith(it.first.removePrefix("gbprefix:")) }.forEach { out.putAll(it.second); it.second[WHY]?.let(whys::add) }
        for (k in keys) {
            val e = t.firstOrNull { it.first == k } ?: continue
            out.putAll(e.second)
            e.second[WHY]?.let(whys::add)
            break
        }
        if (whys.isNotEmpty()) out[WHY] = whys.distinct().joinToString(" / ") else out.remove(WHY)
        return out
    }

    /** 週に 1 回、新しい表を取ってくる（裏のスレッドで。失敗しても何もしない） */
    fun updateIfOld(context: Context, prefs: android.content.SharedPreferences) {
        if (!prefs.getBoolean("compatUpdate", true)) return
        val last = prefs.getLong("compatUpdatedAt", 0L)
        if (System.currentTimeMillis() - last < 7L * 24 * 3600 * 1000) return
        val app = context.applicationContext
        Thread {
            runCatching {
                val c = java.net.URL(UPDATE_URL).openConnection() as java.net.HttpURLConnection
                c.connectTimeout = 8000
                c.readTimeout = 8000
                val text = c.inputStream.bufferedReader().use { it.readText() }
                parse(text) // 読めることを確かめてから置く
                updateFile(app).writeText(text)
                cache = null
            }
            prefs.edit().putLong("compatUpdatedAt", System.currentTimeMillis()).apply()
        }.apply { isDaemon = true }.start()
    }
}

/** RetroArch の圧縮したステート（RZIP）・RetroArch 1.17 以降の入れ物（RASTATE）をふつうのステートに戻す。どちらでもなければそのまま */
object StateImport {
    /** RASTATE：「RASTATE」＋版、そのあと [4 文字の種類][大きさ 4 バイト][中身（8 バイトにそろえる）] のくり返し。"MEM " がコアのステート */
    private fun unwrapRaState(file: File): Boolean {
        val data = file.readBytes()
        if (data.size < 16 || String(data, 0, 7, Charsets.US_ASCII) != "RASTATE") return false
        val bb = java.nio.ByteBuffer.wrap(data).order(java.nio.ByteOrder.LITTLE_ENDIAN)
        bb.position(8)
        while (bb.remaining() >= 8) {
            val tag = String(data, bb.position(), 4, Charsets.US_ASCII)
            bb.position(bb.position() + 4)
            val len = bb.int
            if (len < 0 || len > bb.remaining()) return false
            if (tag == "MEM ") {
                file.writeBytes(data.copyOfRange(bb.position(), bb.position() + len))
                // 中身がさらに RZIP のこともある
                unwrapRzipOnly(file)
                return true
            }
            if (tag == "END ") return false
            bb.position(bb.position() + ((len + 7) and 7.inv()))
        }
        return false
    }
    private fun unwrapRzipOnly(file: File) { runCatching { unwrapRzip(file) } }

    private val MAGIC = byteArrayOf('#'.code.toByte(), 'R'.code.toByte(), 'Z'.code.toByte(), 'I'.code.toByte(), 'P'.code.toByte(), 'v'.code.toByte(), 1, '#'.code.toByte())

    fun unwrap(file: File): Boolean {
        if (unwrapRaState(file)) return true
        return unwrapRzip(file)
    }

    private fun unwrapRzip(file: File): Boolean {
        val data = file.readBytes()
        if (data.size < 20 || !data.copyOfRange(0, 8).contentEquals(MAGIC)) return false
        val bb = java.nio.ByteBuffer.wrap(data).order(java.nio.ByteOrder.LITTLE_ENDIAN)
        bb.position(8)
        bb.int // 1 つの塊の大きさ
        val total = bb.long
        if (total <= 0 || total > 64L * 1024 * 1024) return false
        val out = java.io.ByteArrayOutputStream(total.toInt())
        val buf = ByteArray(1 shl 16)
        while (bb.remaining() >= 4 && out.size() < total) {
            val len = bb.int
            if (len <= 0 || len > bb.remaining()) break
            val inf = java.util.zip.Inflater()
            inf.setInput(data, bb.position(), len)
            while (!inf.finished()) {
                val n = inf.inflate(buf)
                if (n == 0 && (inf.needsInput() || inf.needsDictionary())) break
                out.write(buf, 0, n)
            }
            inf.end()
            bb.position(bb.position() + len)
        }
        if (out.size().toLong() != total) return false
        file.writeBytes(out.toByteArray())
        return true
    }
}


/** 名前（ヘッダーの 12 文字）からゲームコードを推定する（ゲームコードが壊れた改造 ROM 用）。
 *  互換性の表とおすすめ設定に載っているゲームの、よく知られた名前だけ */
object RomTitles {
    private val known = mapOf(
        "POKEMON RUBY" to "AXVJ", "POKEMON SAPP" to "AXPJ", "POKEMON EMER" to "BPEJ",
        "POKEMON FIRE" to "BPRJ", "POKEMON LEAF" to "BPGJ",
    )

    fun guessCode(title: String): String? = known[title] ?: known.entries.firstOrNull { title.startsWith(it.key) }?.value
}
