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
        Color("gb_gray_blue", false, 0xFF1F2C57.toInt(), words = w(BLUE, GRAY), exampleJa = "ポケモン 金（日本版）", exampleEn = "Pokémon Gold (Japan)"),
        Color("gb_blue_gray", false, 0xFF393A3E.toInt(), words = w(GRAY, BLUE), exampleJa = "ポケモン 銀（日本版）", exampleEn = "Pokémon Silver (Japan)"),
        Color("gb_white", false, 0xFFEDEDEA.toInt(), words = w(WHITE), exampleJa = "たまごっち・GB メモリカートリッジ", exampleEn = "Tamagotchi, GB Memory"),
        Color("gb_pink", false, 0xFFE98DB1.toInt(), words = w(PINK), exampleJa = "たまごっち など", exampleEn = "Tamagotchi and others"),
        Color("gb_lightblue", false, 0xFF92CBEA.toInt(), words = w(LIGHTBLUE), exampleJa = "たまごっち（音の出るもの）", exampleEn = "Tamagotchi with sound"),
        Color("gb_green", false, 0xFF02A008.toInt(), words = w(GREEN), exampleJa = "ポケットモンスター緑", exampleEn = "Pokémon Green"),
        Color("gb_clear_pink", false, 0x88F08DC2.toInt(), clear = true, words = w(CLEAR, PINK), exampleJa = "コロコロカービィ", exampleEn = "Kirby Tilt 'n' Tumble"),
        Color("gb_clear_blue", false, 0x885A9BE2.toInt(), clear = true, words = w(CLEAR, BLUE), exampleJa = "モバイルアダプタ GB 対応ソフト", exampleEn = "Mobile Adapter GB games"),
        Color("gb_clear_purple", false, 0x887B50C9.toInt(), clear = true, words = w(CLEAR, PURPLE), exampleJa = "ポケットカメラ（日本）", exampleEn = "Pocket Camera (Japan)"),
        Color("gb_clear_orange", false, 0x88F08B30.toInt(), clear = true, words = w(CLEAR, ORANGE, BLACK), exampleJa = "", exampleEn = "Chee-Chai Alien"),
        Color("gb_brown", false, 0xFF6C4B2F.toInt(), words = w(BROWN), exampleJa = "", exampleEn = "Wisdom Tree"),
        // ---- ポケットカメラ型（レンズのある背の高い専用の殻） ----
        Color("gb_camera_red", false, 0xFFC3322F.toInt(), words = w(RED), exampleJa = "ポケットカメラ", exampleEn = "Game Boy Camera"),
        Color("gb_camera_yellow", false, 0xFFF2C335.toInt(), words = w(YELLOW), exampleJa = "ポケットカメラ（黄）", exampleEn = "Game Boy Camera (yellow)"),
        Color("gb_camera_green", false, 0xFF3F9B5B.toInt(), words = w(GREEN), exampleJa = "ポケットカメラ（緑）", exampleEn = "Game Boy Camera (green)"),
        Color("gb_camera_blue", false, 0xFF2F5BBE.toInt(), words = w(BLUE), exampleJa = "ポケットカメラ（青）", exampleEn = "Game Boy Camera (blue)"),
        Color("gb_camera_purple", false, 0xFF7B50C9.toInt(), words = w(PURPLE), exampleJa = "ポケットカメラ（紫）", exampleEn = "Game Boy Camera (purple)"),
        Color("gb_camera_clearpurple", false, 0x887B50C9.toInt(), clear = true, words = w(CLEAR, PURPLE), exampleJa = "ポケットカメラ（クリアパープル）", exampleEn = "Game Boy Camera (clear purple)"),
        Color("gb_camera_gold", false, 0xFFC9A443.toInt(), sparkle = true, words = w(GOLD), exampleJa = "ポケットカメラ（金・海外限定）", exampleEn = "Game Boy Camera (gold, overseas only)"),
        // ---- GB の特殊な形 ----
        Color("gb_rumble", false, 0xFF262A37.toInt(), words = w(BLACK), exampleJa = "ポケモンピンボール（海外版）", exampleEn = "Pokémon Pinball"),
        Color("gb_rumble_yellow", false, 0xFFF2C335.toInt(), words = w(YELLOW), exampleJa = "ポケモンピンボール", exampleEn = "Pokémon Pinball (Japan)"),
        Color("gb_tilt_pink", false, 0x88E87FA8.toInt(), clear = true, words = w(CLEAR, PINK), exampleJa = "コロコロカービィ", exampleEn = "Kirby Tilt 'n' Tumble"),
        Color("gb_tilt_dark", false, 0x882C687D.toInt(), clear = true, words = w(CLEAR, TEAL), exampleJa = "コマンドマスター", exampleEn = "Command Master"),
        Color("gb_huc3", false, 0xFF211D21.toInt(), words = w(BLACK), exampleJa = "ロボットポンコッツ", exampleEn = "Robopon"),
        Color("gb_tama5", false, 0xFF25668E.toInt(), words = w(BLUE), exampleJa = "たまごっち オスっちとメスっち", exampleEn = "Tamagotchi Osutchi to Mesutchi"),
        Color("gb_cheechai", false, 0x88F08B30.toInt(), clear = true, words = w(CLEAR, ORANGE), exampleJa = "ちっちゃいエイリアン", exampleEn = "Chee-Chai Alien"),
        Color("gb_dq3", false, 0x66D9DDE2, clear = true, words = w(CLEAR), exampleJa = "ドラゴンクエストIII", exampleEn = "Dragon Quest III"),
        // ---- GBA 型 ----
        Color("gba_gray", true, 0xFF807F84.toInt(), words = w(GRAY), exampleJa = "ふつうの GBA のソフト", exampleEn = "Most Game Boy Advance games"),
        Color("gba_black", true, 0xFF27272A.toInt(), words = w(BLACK), exampleJa = "bit Generations", exampleEn = "bit Generations"),
        Color("gba_clear", true, 0x66D9DDE2, clear = true, words = w(CLEAR), exampleJa = "ボクらの太陽", exampleEn = "Boktai"),
        Color("gba_mgray", true, 0xFF9C9B9F.toInt(), words = w(MGRAY), exampleJa = "ファミコンミニ（海外版）", exampleEn = "Classic NES Series"),
        Color("gba_famicom", true, 0xFF8F1F24.toInt(), words = w(DARKRED, WHITE), exampleJa = "ファミコンミニ", exampleEn = "Famicom Mini / Classic NES Series"),
        Color("gba_famicom_disk", true, 0xFFEAC33C.toInt(), words = w(YELLOW), exampleJa = "ファミコンミニ ディスクシステム", exampleEn = "Famicom Mini Disk System selection"),
        Color("gba_drill", true, 0xFFA05B52.toInt(), words = w(BROWN), exampleJa = "スクリューブレイカー 轟振どりるれろ", exampleEn = "Drill Dozer"),
        Color("gba_lgray", true, 0xFFC3C3C6.toInt(), words = w(LGRAY), exampleJa = "", exampleEn = "Game Boy Advance Video"),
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
    )

    fun byId(id: String?) = ALL.firstOrNull { it.id == id }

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

    // 保存に違う型の値が入っていると getString は ClassCastException を投げるため、
    // library 保存の他の読み（Library.favorites 等）と同じく runCatching で守り、
    // 型不一致のときは「記録が無い」として読む
    fun userChoice(p: SharedPreferences, name: String) = runCatching { p.getString(userKey(name), null) }.getOrNull()

    /**
     * 自動判定の直しが前の版を使っていた人にも届くよう、前に判定した結果（cartAuto:）を 1 回だけ消して、
     * 必要になったときに判定し直させる。自分で選んだ色（cartColor:）は消さない。
     * 直しが増えるたびに番号付きの消去を 1 つ足す（2 回目はポケットカメラの判定追加のため、
     * 3 回目は特殊カートリッジの判定追加のため、4 回目はポケットモンスター緑の判定追加のため、
     * 5 回目はロックマンエグゼ4の色付きを日本版だけにしたため、6 回目はポケットモンスター緑の
     * 判定の取り消しのため。元の緑は赤・青と同じく日本版はグレーで、緑カートリッジになるのは
     * フルカラーのラベル紐付けだけ）
     */
    fun resetAutoOnce(p: SharedPreferences) {
        if (!runCatching { p.getBoolean("cartAutoReset1", false) }.getOrDefault(false)) {
            val ed = p.edit()
            for (k in p.all.keys) if (k.startsWith("cartAuto:")) ed.remove(k)
            ed.putBoolean("cartAutoReset1", true).apply()
        }
        if (!runCatching { p.getBoolean("cartAutoReset2", false) }.getOrDefault(false)) {
            val ed = p.edit()
            for (k in p.all.keys) if (k.startsWith("cartAuto:")) ed.remove(k)
            ed.putBoolean("cartAutoReset2", true).apply()
        }
        if (!runCatching { p.getBoolean("cartAutoReset3", false) }.getOrDefault(false)) {
            val ed = p.edit()
            for (k in p.all.keys) if (k.startsWith("cartAuto:")) ed.remove(k)
            ed.putBoolean("cartAutoReset3", true).apply()
        }
        if (!runCatching { p.getBoolean("cartAutoReset4", false) }.getOrDefault(false)) {
            val ed = p.edit()
            for (k in p.all.keys) if (k.startsWith("cartAuto:")) ed.remove(k)
            ed.putBoolean("cartAutoReset4", true).apply()
        }
        if (!runCatching { p.getBoolean("cartAutoReset5", false) }.getOrDefault(false)) {
            val ed = p.edit()
            for (k in p.all.keys) if (k.startsWith("cartAuto:")) ed.remove(k)
            ed.putBoolean("cartAutoReset5", true).apply()
        }
        if (!runCatching { p.getBoolean("cartAutoReset6", false) }.getOrDefault(false)) {
            val ed = p.edit()
            for (k in p.all.keys) if (k.startsWith("cartAuto:")) ed.remove(k)
            ed.putBoolean("cartAutoReset6", true).apply()
        }
    }

    /** このゲームのカートリッジの色。自動の色をまだ調べていなければ、型だけで決める */
    fun colorFor(store: RomStore, p: SharedPreferences, e: RomStore.RomEntry): Color {
        byId(runCatching { p.getString(userKey(e.name), null) }.getOrNull())?.let { return it }
        return autoColor(store, p, e)
    }

    /**
     * カートリッジメニュー用の色：表示されるラベルに紐付いた色（置き場の索引の k）があれば、
     * ヘッダーからの自動判定より先に使う。自分で選んだ色があるときは、そちらが最優先
     * （紐付けは自動判定の一種として扱う）。label は CartMenuActivity.labelFor の結果
     */
    fun colorWithLabel(context: Context, store: RomStore, p: SharedPreferences, e: RomStore.RomEntry, label: java.io.File?): Color {
        val base = colorFor(store, p, e)
        if (userChoice(p, e.name) != null) return base
        val linked = runCatching { RepoArt.linkedCartColor(context, store, e, label) }.getOrNull() ?: return base
        return byId(linked) ?: base
    }

    /** ROM から決めた色（ゲームごとに選んだ色は見ない） */
    fun autoColor(store: RomStore, p: SharedPreferences, e: RomStore.RomEntry): Color =
        byId(runCatching { p.getString(autoKey(e.name), null) }.getOrNull()) ?: byId(if (Library.platformOf(store, e) == 0) "gba_gray" else if (Library.platformOf(store, e) == 1) "gb_clear" else "gb_gray")!!

    fun needsAuto(p: SharedPreferences, e: RomStore.RomEntry) = !p.contains(autoKey(e.name))

    /** ROM の中を見て、本物のカートリッジの色を決める（裏のスレッドで呼ぶ） */
    fun detect(context: Context, store: RomStore, p: SharedPreferences, e: RomStore.RomEntry) {
        val head = runCatching { readHead(context, e) }.getOrNull()
        // ヘッダーが読めなかったときは書き込まない。一時的な読み取り失敗で既定色が
        // 「自動判定済み」として固定されないよう、未判定のままにして次回に再判定させる
        if (head == null) return
        val id = if (Library.platformOf(store, e) == 0 || isGba(head)) gbaColor(head) else gbColor(head)
        p.edit().putString(autoKey(e.name), id ?: if (Library.platformOf(store, e) == 0) "gba_gray" else "gb_gray").apply()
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

    // ファミコンミニ ディスクシステム作品（全 10 作・日本だけ）のゲームコード
    private val FAMICOM_DISK = setOf("FM2J", "FNMJ", "FMRJ", "FPTJ", "FLBJ", "FFMJ", "FTKJ", "FTUJ", "FADJ", "FSDJ")

    /** GBA：ゲームのコード（4 文字。最後の 1 文字は地域）の頭 3 文字で決める */
    private fun gbaColor(h: ByteArray): String {
        val code = ascii(h, 0xAC, 4)
        // ファミコンミニ／Classic NES Series はコードの頭が F。
        // ディスクシステム作品は黄色い専用の殻、それ以外はファミコンの殻
        if (code.startsWith("F")) return if (code in FAMICOM_DISK) "gba_famicom_disk" else "gba_famicom"
        return when (code.take(3)) {
            "AXV" -> "gba_ruby"
            "AXP" -> "gba_sapphire"
            "BPE" -> "gba_emerald"
            "BPR" -> "gba_firered"
            "BPG" -> "gba_leafgreen"
            "U3I", "U32", "U33" -> "gba_clear"           // ボクらの太陽
            "RZW" -> if (code.endsWith("J")) "gba_clear_white" else "gba_clear_gray" // まわるメイドインワリオ
            "KYG" -> "gba_green_white"                   // ヨッシーの万有引力
            "V49" -> "gba_drill"                         // スクリューブレイカー／Drill Dozer（振動する専用の殻）
            "B4W" -> if (code.endsWith("J")) "gba_red" else "gba_gray" // ロックマンエグゼ4 レッドサン（色付きは日本版の初期生産分だけ。海外版は通常のグレー）
            "B4B" -> if (code.endsWith("J")) "gba_blue" else "gba_gray" // ロックマンエグゼ4 ブルームーン（同上）
            "BRK" -> if (code.endsWith("J")) "gba_teal" else "gba_gray" // ロックマンエグゼ5 チーム オブ カーネル（色付きは日本版だけ。海外版は通常のグレー）
            else -> "gba_gray"
        }
    }

    /** GB・GBC：ゲームの名前・GBC 対応の印・地域で決める */
    private fun gbColor(h: ByteArray): String {
        val title = ascii(h, 0x134, 16)
        // 特殊な形のカートリッジは、カートリッジ種別（0x147）で判定する。
        // 種別は全世界共通なので、名前（地域で違う）では判定しない。
        // ・0xFC：ポケットカメラ（海外名 Game Boy Camera）。殻の色はヘッダーに
        //   無いため標準色の赤にし、別の色はゲームごとの色の選択で選べる
        // ・0xFD：TAMA5（たまごっち オスっちとメスっち）
        // ・0xFE：HuC-3（ロボットポンコッツ等）
        // ・0x22：MBC7（傾きセンサー。コロコロカービィとコマンドマスターだけ）
        if (h.size > 0x147) {
            when (h[0x147].toInt() and 0xFF) {
                0xFC -> return "gb_camera_red"
                0xFD -> return "gb_tama5"
                0xFE -> return "gb_huc3"
                0x22 -> return if (title.startsWith("CMASTER")) "gb_tilt_dark" else "gb_tilt_pink"
            }
        }
        val cgb = h[0x143].toInt() and 0xFF
        val japan = (h[0x14A].toInt() and 0xFF) == 0
        val t11 = ascii(h, 0x134, 11)
        when {
            t11.startsWith("POKEMON_GLD") -> return if (japan) "gb_gray_blue" else "gb_gold"
            t11.startsWith("POKEMON_SLV") -> return if (japan) "gb_blue_gray" else "gb_silver"
            title.startsWith("PM_CRYSTAL") -> return "gb_crystal"
            title.startsWith("POKEMON RED") -> return if (japan) "gb_gray" else "gb_red"
            // 名前の欄が 11 文字の形（新しいヘッダー。0x13F からゲームコードが入る）では、
            // 12 文字以上の名前は途中で切れて 16 文字の照合に当たらない（金・銀は
            // POKEMON_GLD の形で最初から見ている）。青・黄・緑も先頭 11 文字で見る。
            // 緑も赤・青・黄と同じ形で、日本版はグレー。元の緑を緑カートリッジにする
            // 判定は無く、緑になるのはフルカラーのラベル紐付け（colorWithLabel）だけ
            title.startsWith("POKEMON BLUE") || t11.startsWith("POKEMON BLU") -> return if (japan) "gb_gray" else "gb_blue"
            title.startsWith("POKEMON YELLOW") || t11.startsWith("POKEMON YEL") -> return if (japan) "gb_gray" else "gb_yellow"
            title.startsWith("POKEMON GREEN") || t11.startsWith("POKEMON GRE") -> return if (japan) "gb_gray" else "gb_green"
            title.startsWith("POKECARD") -> return "gb_black"
            title.startsWith("POKEMONPINB") || title.startsWith("POKEMON PINBALL") || title.startsWith("POKEMONPINBALL") || title.startsWith("POKEPINBALL") -> return if (japan) "gb_rumble_yellow" else "gb_rumble" // ポケモンピンボール（実物の名前は全地域 POKEMONPINB。電池で振動する大きい殻で、日本版は黄色・海外版は黒）
            title.startsWith("KIRBY TNT") || title.startsWith("KORO") -> return "gb_tilt_pink" // コロコロカービィ（種別 0x22 で先に判定される。ここは予備）
            title.startsWith("C-ALIEN") -> return "gb_cheechai" // ちっちゃいエイリアン（開く殻）
            title.startsWith("GB TAMAGOTCH") || title.startsWith("TAMAGOTCHI") -> return "gb_white" // たまごっち（白い通常の殻。オスっちとメスっちは種別 0xFD で先に判定）
            title.startsWith("DONKEYKONGLAND") || title.startsWith("DONKEY KONG LAND") -> return "gb_yellow"
        }
        // ゲームのコード（0x13F からの 4 文字。GBC 世代のヘッダーだけにある）で決めるもの
        if (cgb == 0x80 || cgb == 0xC0) {
            if (ascii(h, 0x13F, 4).startsWith("BD3")) return "gb_dq3" // ドラゴンクエストIII（透けた殻）
        }
        return when (cgb) {
            0xC0 -> "gb_clear"
            0x80 -> "gb_black"
            else -> "gb_gray"
        }
    }
}
