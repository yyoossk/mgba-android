package com.mgba.emulator

/**
 * 取り込む電池セーブの大きさが、そのゲームのセーブの仕組みに合っているかを確かめる。
 * ほかのエミュレーターのセーブは形をそろえても（SaveConvert）、大きさが合わなければ
 * 別のゲームのセーブや壊れたファイルを書き込んでしまうため、書く前にここで止める。
 *
 * GB・GBC：ROM ヘッダーのカートリッジ種別（0x147）と RAM の大きさ（0x149）から決める。
 *   ・MBC2（0x05・0x06）は本体内蔵の 512 バイト、MBC7（0x22）は 512 バイトの EEPROM
 *   ・時計つき（MBC3 の 0x0F・0x10）は、本体の後ろに時計の 44・48 バイトが付いた形も受ける
 * GBA：大きさの候補は Diagnose.saveTypeBySize が知っている 5 種類だけ。
 *   ゲームごとの設定でセーブの種類が決められているときは、その種類の大きさだけを受ける。
 *
 * このアプリ自身がすでに作ったセーブと同じ大きさなら、そのゲームではその大きさで
 * 保存される証拠があるので受ける（ヘッダーと違う大きさで動く改造 ROM など）。
 */
object SaveSizeCheck {

    /** GB の RAM の大きさ（ヘッダー 0x149 の値 → バイト数。0 は電池セーブなし） */
    fun gbRamBaseSize(cartType: Int, ramSizeCode: Int): Int = when {
        cartType == 0x05 || cartType == 0x06 -> 512 // MBC2（内蔵 RAM）
        cartType == 0x22 -> 512 // MBC7（EEPROM）
        else -> when (ramSizeCode) {
            1 -> 2048
            2 -> 8192
            3 -> 32768
            4 -> 131072
            5 -> 65536
            else -> 0
        }
    }

    /** GB・GBC で受けられる大きさの一覧（電池セーブがなければ空） */
    fun gbExpectedSizes(cartType: Int, ramSizeCode: Int): Set<Int> {
        val base = gbRamBaseSize(cartType, ramSizeCode)
        if (base <= 0) return emptySet()
        val out = hashSetOf(base)
        if (cartType == 0x0F || cartType == 0x10) { // MBC3＋タイマー：時計の 44・48 バイト付きも受ける
            out += base + 44
            out += base + 48
        }
        return out
    }

    /** ヘッダーが読めない GB ゲームでの予備（SaveConvert の GB_SRAM と時計の分） */
    val GB_FALLBACK_SIZES: Set<Int> = run {
        val base = intArrayOf(512, 2048, 8192, 32768, 65536, 131072)
        val out = hashSetOf<Int>()
        for (b in base) {
            out += b
            out += b + 44
            out += b + 48
        }
        out
    }

    /** GBA の電池セーブの大きさはこの 5 種類だけ（Diagnose.saveTypeBySize と同じ） */
    val GBA_SIZES: Set<Int> = setOf(512, 8192, 32768, 65536, 131072)

    /** GBA で受けられる大きさ。saveType はゲームごとの設定の値（"1"〜"5"。自動は "-1"） */
    fun gbaExpectedSizes(saveType: String?): Set<Int> = when (saveType) {
        "5" -> setOf(512) // EEPROM 512B
        "4" -> setOf(8192) // EEPROM 8KB
        "1" -> setOf(32768) // SRAM
        "2" -> setOf(65536) // フラッシュ 512K
        "3" -> setOf(131072) // フラッシュ 1M
        else -> GBA_SIZES
    }

    /**
     * 大きさが合っているか。
     * existingSize：このアプリがすでに持っているそのゲームのセーブの大きさ（なければ 0）。
     * 期待どおりでなくても、すでにあるセーブと同じ大きさなら受ける。
     */
    fun accepts(size: Int, expected: Set<Int>, existingSize: Int = 0): Boolean =
        size > 0 && (size in expected || (existingSize > 0 && size == existingSize))
}
