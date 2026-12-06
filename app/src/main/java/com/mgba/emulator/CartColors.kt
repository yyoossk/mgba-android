package com.mgba.emulator

import android.content.Context
import android.content.SharedPreferences
import java.util.Locale

/**
 * カートリッジの色（実際に出ていたカートリッジの色）と、ゲームごとの色の決め方。
 *   ・GB 型（GB・GB と GBC の両方で動く・GBC 専用）と GBA 型
 *   ・自動：ROM の中の情報（GBC 対応の印・ゲームの名前・ゲームのコード）から、本物のカートリッジの色を選ぶ
 *   ・ゲームごとに好きな色に変えられる（一覧の長押し →「カートリッジの色」）
 */
object CartColors {
    /** words：色の名前（下の WORD_* の番号）。clear：透けている。sparkle：ラメ入り */
    class Color(
        val id: String,
        val gba: Boolean,
        val front: Int,
        val clear: Boolean = false,
        val sparkle: Boolean = false,
        val words: IntArray,
        val exampleJa: String = "",
        val exampleEn: String = "",
    )

    // 色の名前の部品（strings の cart_w_*）
    private val WORDS = intArrayOf(
        R.string.cart_w_gray, R.string.cart_w_black, R.string.cart_w_clear, R.string.cart_w_red, R.string.cart_w_blue,
        R.string.cart_w_yellow, R.string.cart_w_gold, R.string.cart_w_silver, R.string.cart_w_white, R.string.cart_w_pink,
        R.string.cart_w_lightblue, R.string.cart_w_green, R.string.cart_w_purple, R.string.cart_w_orange, R.string.cart_w_brown,
        R.string.cart_w_teal, R.string.cart_w_mediumgray, R.string.cart_w_lightgray, R.string.cart_w_darkred,
    )
    private const val GRAY = 0; private const val BLACK = 1; private const val CLEAR = 2; private const val RED = 3; private const val BLUE = 4
    private const val YELLOW = 5; private const val GOLD = 6; private const val SILVER = 7; private const val WHITE = 8; private const val PINK = 9
    private const val LIGHTBLUE = 10; private const val GREEN = 11; private const val PURPLE = 12; private const val ORANGE = 13; private const val BROWN = 14
    private const val TEAL = 15; private const val MGRAY = 16; private const val LGRAY = 17; private const val DARKRED = 18

    private fun w(vararg i: Int) = i

    val ALL = listOf(
        // ---- GB 型 ----
        Color("gb_gray", false, 0xFF8F8D8B.toInt(), words = w(GRAY), exampleJa = "ふつうの GB のソフト", exampleEn = "Most Game Boy games"),
        Color("gb_black", false, 0xFF2B2B2E.toInt(), words = w(BLACK), exampleJa = "GB・GBC 両対応のソフト", exampleEn = "Game Boy Color games that also run on Game Boy"),
        Color("gb_clear", false, 0x66D9DDE2, clear = true, words = w(CLEAR), exampleJa = "GBC 専用のソフト", exampleEn = "Game Boy Color only games"),
        Color("gb_red", false, 0xFFC3322F.toInt(), words = w(RED), exampleJa = "ポケモン 赤（海外版）", exampleEn = "Pokémon Red"),
        Color("gb_blue", false, 0xFF2F5BBE.toInt(), words = w(BLUE), exampleJa = "ポケモン 青（海外版）", exampleEn = "Pokémon Blue"),
        Color("gb_yellow", false, 0xFFF2C335.toInt(), words = w(YELLOW), exampleJa = "ポケモン ピカチュウ（海外版）・ドンキーコングランド", exampleEn = "Pokémon Yellow, Donkey Kong Land"),
        Color("gb_gold", false, 0xFFC9A443.toInt(), sparkle = true, words = w(GOLD), exampleJa = "ポケモン 金（海外版）", exampleEn = "Pokémon Gold"),
        Color("gb_silver", false, 0xFFB9BDC2.toInt(), sparkle = true, words = w(SILVER), exampleJa = "ポケモン 銀（海外版）", exampleEn = "Pokémon Silver"),
        Color("gb_crystal", false, 0x9988C8F0.toInt(), clear = true, sparkle = true, words = w(CLEAR, LIGHTBLUE), exampleJa = "ポケモン クリスタル", exampleEn = "Pokémon Crystal"),
        Color("gb_gray_blue", false, 0xFF8F8D8B.toInt(), words = w(GRAY, BLUE), exampleJa = "ポケモン 金（日本版）", exampleEn = "Pokémon Gold (Japan)"),
        Color("gb_blue_gray", false, 0xFF3B62B8.toInt(), words = w(BLUE, GRAY), exampleJa = "ポケモン 銀（日本版）", exampleEn = "Pokémon Silver (Japan)"),
        Color("gb_white", false, 0xFFEDEDEA.toInt(), words = w(WHITE), exampleJa = "たまごっち・GB メモリカートリッジ", exampleEn = "Tamagotchi, GB Memory"),
        Color("gb_pink", false, 0xFFE98DB1.toInt(), words = w(PINK), exampleJa = "たまごっち など", exampleEn = "Tamagotchi and others"),
        Color("gb_lightblue", false, 0xFF92CBEA.toInt(), words = w(LIGHTBLUE), exampleJa = "たまごっち（音の出るもの）", exampleEn = "Tamagotchi with sound"),
        Color("gb_green", false, 0xFF3F9B5B.toInt(), words = w(GREEN), exampleJa = "ポケットカメラ など", exampleEn = "Game Boy Camera and others"),
        Color("gb_clear_pink", false, 0x88F08DC2.toInt(), clear = true, words = w(CLEAR, PINK), exampleJa = "", exampleEn = ""),
        Color("gb_tilt_pink", false, 0x99F0A8C2.toInt(), clear = true, words = w(CLEAR, PINK), exampleJa = "コロコロカービィ（傾きセンサー付き）", exampleEn = "Kirby Tilt 'n' Tumble"),
        Color("gb_tilt_dark", false, 0xFF27292D.toInt(), words = w(BLACK), exampleJa = "コマンドマスター（傾きセンサー付き）", exampleEn = "Command Master"),
        Color("gb_rumble", false, 0xFF2A2A2D.toInt(), words = w(BLACK), exampleJa = "ポケモンピンボール（振動）", exampleEn = "Pokémon Pinball (rumble)"),
        Color("gb_rumble_yellow", false, 0xFFE8B52F.toInt(), words = w(YELLOW), exampleJa = "ポケモンピンボール（振動・イエロー）", exampleEn = "Pokémon Pinball (rumble, yellow)"),
        Color("gb_huc3", false, 0xFF333636.toInt(), words = w(BLACK), exampleJa = "ロボットポンコッツ（赤外線）", exampleEn = "Robopon (infrared)"),
        Color("gb_tama5", false, 0xFF47C2E9.toInt(), words = w(LIGHTBLUE), exampleJa = "たまごっち オスっちとメスっち", exampleEn = "Tamagotchi Osutchi to Mesutchi"),
        Color("gb_dq3", false, 0x88DDE3E6.toInt(), clear = true, words = w(CLEAR, WHITE), exampleJa = "ドラゴンクエストIII", exampleEn = "Dragon Quest III"),
        Color("gb_camera_red", false, 0xFFC0302C.toInt(), words = w(RED), exampleJa = "ポケットカメラ", exampleEn = "Game Boy Camera"),
        Color("gb_camera_yellow", false, 0xFFE6BE38.toInt(), words = w(YELLOW), exampleJa = "ポケットカメラ", exampleEn = "Game Boy Camera"),
        Color("gb_camera_green", false, 0xFF3A9B4F.toInt(), words = w(GREEN), exampleJa = "ポケットカメラ", exampleEn = "Game Boy Camera"),
        Color("gb_camera_blue", false, 0xFF2F5BBE.toInt(), words = w(BLUE), exampleJa = "ポケットカメラ", exampleEn = "Game Boy Camera"),
        Color("gb_camera_purple", false, 0xFF6A3FB5.toInt(), words = w(PURPLE), exampleJa = "ポケットカメラ", exampleEn = "Game Boy Camera"),
        Color("gb_camera_clearpurple", false, 0x998C6BD8.toInt(), clear = true, words = w(CLEAR, PURPLE), exampleJa = "ポケットカメラ", exampleEn = "Game Boy Camera"),
        Color("gb_camera_gold", false, 0xFFC9A443.toInt(), sparkle = true, words = w(GOLD), exampleJa = "ポケットカメラ（ゼルダ版）", exampleEn = "Game Boy Camera (Zelda edition)"),
        Color("gb_clear_blue", false, 0x885A9BE2.toInt(), clear = true, words = w(CLEAR, BLUE), exampleJa = "モバイルアダプタ GB 対応ソフト", exampleEn = "Mobile Adapter GB games"),
        Color("gb_clear_purple", false, 0x887B50C9.toInt(), clear = true, words = w(CLEAR, PURPLE), exampleJa = "ポケットカメラ（日本）", exampleEn = "Pocket Camera (Japan)"),
        Color("gb_clear_orange", false, 0x88F08B30.toInt(), clear = true, words = w(CLEAR, ORANGE, BLACK), exampleJa = "", exampleEn = "Chee-Chai Alien"),
        Color("gb_brown", false, 0xFF6C4B2F.toInt(), words = w(BROWN), exampleJa = "", exampleEn = "Wisdom Tree"),
        // ---- GBA 型 ----
        Color("gba_gray", true, 0xFF807F84.toInt(), words = w(GRAY), exampleJa = "ふつうの GBA のソフト", exampleEn = "Most Game Boy Advance games"),
        Color("gba_black", true, 0xFF27272A.toInt(), words = w(BLACK), exampleJa = "bit Generations", exampleEn = "bit Generations"),
        Color("gba_clear", true, 0x66D9DDE2, clear = true, words = w(CLEAR), exampleJa = "ボクらの太陽", exampleEn = "Boktai"),
        Color("gba_mgray", true, 0xFF9C9B9F.toInt(), words = w(MGRAY), exampleJa = "ファミコンミニ（海外版）", exampleEn = "Classic NES Series"),
        Color("gba_yellow", true, 0xFFEAC33C.toInt(), words = w(YELLOW), exampleJa = "ファミコンミニ（一部）", exampleEn = "Famicom Mini (Japan, some)"),
        Color("gba_darkred_white", true, 0xFF8F1F24.toInt(), words = w(DARKRED, WHITE), exampleJa = "ファミコンミニ", exampleEn = "Famicom Mini (Japan)"),
        Color("gba_lgray", true, 0xFFC3C3C6.toInt(), words = w(LGRAY), exampleJa = "", exampleEn = "Game Boy Advance Video"),
        Color("gba_brown", true, 0xFF6F4C2F.toInt(), words = w(BROWN), exampleJa = "スクリューブレイカー 轟振どりるれろ", exampleEn = "Drill Dozer"),
        Color("gba_emerald", true, 0xAA1F8D4B.toInt(), clear = true, words = w(CLEAR, GREEN), exampleJa = "ポケモン エメラルド", exampleEn = "Pokémon Emerald"),
        Color("gba_firered", true, 0xDDE1412F.toInt(), clear = true, words = w(RED), exampleJa = "ポケモン ファイアレッド", exampleEn = "Pokémon FireRed"),
        Color("gba_leafgreen", true, 0xDD60B141.toInt(), clear = true, words = w(GREEN), exampleJa = "ポケモン リーフグリーン", exampleEn = "Pokémon LeafGreen"),
        Color("gba_ruby", true, 0xAAC1112B.toInt(), clear = true, words = w(CLEAR, RED), exampleJa = "ポケモン ルビー", exampleEn = "Pokémon Ruby"),
        Color("gba_sapphire", true, 0xAA1F3FC1.toInt(), clear = true, words = w(CLEAR, BLUE), exampleJa = "ポケモン サファイア", exampleEn = "Pokémon Sapphire"),
        Color("gba_blue", true, 0xFF2E5CC5.toInt(), words = w(BLUE), exampleJa = "ロックマンエグゼ4 ブルームーン", exampleEn = "Mega Man Battle Network 4 Blue Moon"),
        Color("gba_red", true, 0xFFC9312F.toInt(), words = w(RED), exampleJa = "ロックマンエグゼ4 レッドサン", exampleEn = "Mega Man Battle Network 4 Red Sun"),
        Color("gba_teal", true, 0xFF2A9B9B.toInt(), words = w(TEAL), exampleJa = "ロックマンエグゼ5 チーム オブ カーネル", exampleEn = "Mega Man Battle Network 5 Team Colonel"),
        Color("gba_clear_gray", true, 0x99717176.toInt(), clear = true, words = w(CLEAR, GRAY), exampleJa = "", exampleEn = "WarioWare: Twisted!"),
        Color("gba_clear_white", true, 0xAAF1F1F1.toInt(), clear = true, words = w(CLEAR, WHITE), exampleJa = "まわるメイドインワリオ", exampleEn = "Mawaru Made in Wario (Japan)"),
        Color("gba_green_white", true, 0xFF40A64B.toInt(), words = w(GREEN, WHITE), exampleJa = "ヨッシーの万有引力", exampleEn = "Yoshi Topsy-Turvy"),
        Color("gba_white", true, 0xFFF3F3F1.toInt(), words = w(WHITE), exampleJa = "", exampleEn = "GBA Cleaner"),
        Color("gba_solar", true, 0x99A9B49B.toInt(), clear = true, words = w(CLEAR), exampleJa = "ぼくらの太陽（太陽センサー付き）", exampleEn = "Boktai (solar sensor)"),
        Color("gba_solar_dark", true, 0x998A987D.toInt(), clear = true, words = w(CLEAR, GRAY), exampleJa = "続・新・ぼくらの太陽（太陽センサー付き）", exampleEn = "Boktai 2 / 3 (solar sensor)"),
        Color("gba_drill", true, 0xFFB27352.toInt(), words = w(ORANGE, BROWN), exampleJa = "スクリューブレイカー（振動）", exampleEn = "Drill Dozer (rumble)"),
        Color("gba_famicom_disk", true, 0xFFEBC808.toInt(), words = w(YELLOW), exampleJa = "ファミコンミニ ディスクシステム", exampleEn = "Famicom Mini Disk System"),
    )

    fun byId(id: String?) = ALL.firstOrNull { it.id == id }

    /**
     * 3D のカートリッジ（本物の形と写真。assets/carts3d）。色ごとに使う形と、形が無い色に重ねる色。
     *   tint が 0 でないときは、近い形の写真に、その色を重ねて使う
     */
    class Mesh3D(val mesh: String, val tint: Int = 0)

    fun mesh3d(c: Color): Mesh3D = when (c.id) {
        "gb_pink" -> Mesh3D("gb_white", c.front)
        "gb_lightblue" -> Mesh3D("gb_white", c.front)
        "gb_green" -> Mesh3D("gb_white", c.front)
        "gb_brown" -> Mesh3D("gb_white", c.front)
        "gb_clear_orange" -> Mesh3D("gb_cheechai")
        "gba_black" -> Mesh3D("gba_lgray", c.front)
        "gba_darkred_white" -> Mesh3D("gba_famicom")
        "gba_teal" -> Mesh3D("gba_lgray", c.front)
        "gba_clear_gray" -> Mesh3D("gba_gyro_smoke")
        "gba_clear_white" -> Mesh3D("gba_gyro_white")
        "gba_green_white" -> Mesh3D("gba_tilt")
        "gba_white" -> Mesh3D("gba_lgray", c.front)
        else -> Mesh3D(c.id)
    }

    fun forType(gba: Boolean) = ALL.filter { it.gba == gba }

    /** 色の名前（例：「透明・レッド」「グレー／ブルー」「ゴールド ✦」） */
    fun name(context: Context, c: Color): String {
        val parts = c.words.toList()
        val sb = StringBuilder()
        if (parts.firstOrNull() == CLEAR && parts.size > 1) {
            val rest = parts.drop(1).joinToString(" / ") { context.getString(WORDS[it]) }
            sb.append(context.getString(R.string.cart_clear_of, rest))
        } else sb.append(parts.joinToString(" / ") { context.getString(WORDS[it]) })
        if (c.sparkle) sb.append(" ✦")
        return sb.toString()
    }

    fun example(c: Color): String = if (Locale.getDefault().language == "ja") c.exampleJa.ifEmpty { c.exampleEn } else c.exampleEn

    // ---- ゲームごとの色 ----
    private fun userKey(name: String) = "cartColor:$name"
    private fun autoKey(name: String) = "cartAuto:$name"

    fun setUser(p: SharedPreferences, name: String, id: String?) {
        p.edit().apply { if (id == null) remove(userKey(name)) else putString(userKey(name), id) }.apply()
    }

    fun userChoice(p: SharedPreferences, name: String) = p.getString(userKey(name), null)

    /** このゲームのカートリッジの色。自動の色をまだ調べていなければ、型だけで決める */
    fun colorFor(p: SharedPreferences, e: RomStore.RomEntry): Color {
        byId(p.getString(userKey(e.name), null))?.let { return it }
        return autoColor(p, e)
    }

    /** ROM から決めた色（ゲームごとに選んだ色は見ない） */
    fun autoColor(p: SharedPreferences, e: RomStore.RomEntry): Color =
        byId(p.getString(autoKey(e.name), null)) ?: byId(if (Library.platformOf(e) == 0) "gba_gray" else if (Library.platformOf(e) == 1) "gb_clear" else "gb_gray")!!

    fun needsAuto(p: SharedPreferences, e: RomStore.RomEntry) = !p.contains(autoKey(e.name))

    /** ROM の中を見て、本物のカートリッジの色を決める（裏のスレッドで呼ぶ） */
    fun detect(context: Context, p: SharedPreferences, e: RomStore.RomEntry) {
        val head = runCatching { readHead(context, e) }.getOrNull()
        val id = if (head == null) null else if (Library.platformOf(e) == 0 || isGba(head)) gbaColor(head) else gbColor(head)
        p.edit().putString(autoKey(e.name), id ?: if (Library.platformOf(e) == 0) "gba_gray" else "gb_gray").apply()
    }

    private fun readHead(context: Context, e: RomStore.RomEntry): ByteArray? {
        val ext = e.extension
        if (ext !in setOf("gb", "gbc", "cgb", "sgb", "dmg", "gba", "agb", "mb", "bin")) return null
        val input = e.file?.inputStream() ?: e.uri?.let { context.contentResolver.openInputStream(it) } ?: return null
        return input.use { s ->
            val buf = ByteArray(0x150)
            var n = 0
            while (n < buf.size) { val r = s.read(buf, n, buf.size - n); if (r <= 0) break; n += r }
            if (n < 0xC0) null else buf
        }
    }

    private fun isGba(h: ByteArray) = h.size >= 0xB3 && (h[0xB2].toInt() and 0xFF) == 0x96

    private fun ascii(h: ByteArray, from: Int, len: Int) =
        String(h, from, len.coerceAtMost(h.size - from), Charsets.ISO_8859_1).trimEnd('\u0000', ' ').uppercase(Locale.ROOT)

    /** GBA：ゲームのコード（4 文字。最後の 1 文字は地域）の頭 3 文字で決める */
    private fun gbaColor(h: ByteArray): String {
        val code = ascii(h, 0xAC, 4)
        return when (code.take(3)) {
            "AXV" -> "gba_ruby"
            "AXP" -> "gba_sapphire"
            "BPE" -> "gba_emerald"
            "BPR" -> "gba_firered"
            "BPG" -> "gba_leafgreen"
            "U3I" -> "gba_solar"                         // ボクらの太陽
            "U32", "U33" -> "gba_solar_dark"             // 続・新 ボクらの太陽
            "V49" -> "gba_drill"                         // スクリューブレイカー
            "RZW" -> if (code.endsWith("J")) "gba_clear_white" else "gba_clear_gray" // まわるメイドインワリオ
            "KYG" -> "gba_green_white"                   // ヨッシーの万有引力
            "B4W" -> "gba_red"                           // ロックマンエグゼ4 レッドサン
            "B4B" -> "gba_blue"                          // ロックマンエグゼ4 ブルームーン
            "BRK" -> "gba_teal"                          // ロックマンエグゼ5 チーム オブ カーネル
            else -> "gba_gray"
        }
    }

    /** GB・GBC：ゲームの名前・GBC 対応の印・地域で決める */
    private fun gbColor(h: ByteArray): String {
        val title = ascii(h, 0x134, 16)
        val cgb = h[0x143].toInt() and 0xFF
        val japan = (h[0x14A].toInt() and 0xFF) == 0
        val t11 = ascii(h, 0x134, 11)
        when {
            t11.startsWith("POKEMON_GLD") -> return if (japan) "gb_gray_blue" else "gb_gold"
            t11.startsWith("POKEMON_SLV") -> return if (japan) "gb_blue_gray" else "gb_silver"
            title.startsWith("PM_CRYSTAL") -> return "gb_crystal"
            title.startsWith("POKEMON RED") -> return if (japan) "gb_gray" else "gb_red"
            title.startsWith("POKEMON BLUE") -> return if (japan) "gb_gray" else "gb_blue"
            title.startsWith("POKEMON YELLOW") -> return if (japan) "gb_gray" else "gb_yellow"
            title.startsWith("POKEMON GREEN") -> return "gb_gray"
            title.startsWith("POKECARD") -> return "gb_black"
            title.startsWith("POKEMON PINBALL") || title.startsWith("POKEPINBALL") -> return "gb_rumble"
            title.startsWith("KIRBY TNT") || title.startsWith("KORO") -> return "gb_tilt_pink"
            title.startsWith("COMMANDMASTER") || title.startsWith("COMMAND MASTER") -> return "gb_tilt_dark"
            title.startsWith("GAMEBOYCAMERA") || title.startsWith("POCKETCAMERA") -> return if (japan) "gb_camera_clearpurple" else "gb_camera_red"
            title.startsWith("DRAGONQUEST3") || title.startsWith("DQ3") -> return "gb_dq3"
            title.startsWith("DONKEYKONGLAND") || title.startsWith("DONKEY KONG LAND") -> return "gb_yellow"
        }
        return when (cgb) {
            0xC0 -> "gb_clear"
            0x80 -> "gb_black"
            else -> "gb_gray"
        }
    }
}
