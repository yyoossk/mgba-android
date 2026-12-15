package com.mgba.emulator

/**
 * ポケットカメラ（海外名 Game Boy Camera）の電池セーブの読み取り。
 *
 * セーブの形式（実機の記録 "Structure of the Game Boy Camera Save Data" による。
 * 日本版・海外版で共通）：
 *   セーブ全体は 128KB（0x20000）。
 *   0x11B2 から 30 バイトが「ベクター」：メモリ枠ごとのバイトで、その写真の
 *   アルバム内の番号（0 始まり）を表す。0xFF は空き・消したもの。
 *   写真は 0x2000 から 0x1000 バイトずつ 30 枠。枠の先頭 0xE00 バイトが
 *   128×112 の絵（8×8 タイル 16×14 個、GB の 2bpp 形式）。
 *   残りは小さい絵（0xE00 から）と情報（0xF00 から）で、ここでは使わない。
 *
 * このファイルは Android に依存しない（テストから直接呼べるように）。
 */
object GbCamera {
    const val PHOTO_W = 128
    const val PHOTO_H = 112
    const val SLOTS = 30
    const val SAVE_SIZE = 0x20000
    private const val VECTOR_AT = 0x11B2
    private const val FIRST_SLOT_AT = 0x2000
    private const val SLOT_SIZE = 0x1000

    /** GB の濃淡（色番号 0〜3 → ARGB）。ゲーム内の取り出し（exportCameraAlbum）と同じ */
    private val SHADES = intArrayOf(
        0xFFFFFFFF.toInt(), 0xFFAAAAAA.toInt(), 0xFF555555.toInt(), 0xFF000000.toInt(),
    )

    /** 1 枚の写真。[number] はアルバム内の番号（1 始まり）、[slot] はメモリ枠の番号（0 始まり） */
    class Photo(val slot: Int, val number: Int, val pixels: IntArray)

    /** カートリッジ種別（ヘッダー 0x147）がポケットカメラ（0xFC）か */
    fun isCameraHeader(h: ByteArray?): Boolean =
        h != null && h.size > 0x147 && (h[0x147].toInt() and 0xFF) == 0xFC

    /**
     * セーブから写真を取り出す。アルバム内の番号の順に並べて返す。
     * セーブが短い・写真が無いときは空のリスト。
     */
    fun decodePhotos(sram: ByteArray): List<Photo> {
        if (sram.size < SAVE_SIZE) return emptyList()
        val out = ArrayList<Photo>()
        for (slot in 0 until SLOTS) {
            val v = sram[VECTOR_AT + slot].toInt() and 0xFF
            if (v == 0xFF) continue // 空き・消したもの
            out += Photo(slot, v + 1, decodeImage(sram, FIRST_SLOT_AT + slot * SLOT_SIZE))
        }
        return out.sortedBy { it.number }
    }

    /** 枠の先頭から 128×112 の絵を取り出す（タイルは左上から右へ、段ごとに下へ） */
    fun decodeImage(sram: ByteArray, base: Int): IntArray {
        val px = IntArray(PHOTO_W * PHOTO_H)
        for (ty in 0 until 14) for (tx in 0 until 16) {
            val t = base + (ty * 16 + tx) * 16
            for (row in 0 until 8) {
                val lo = sram[t + row * 2].toInt() and 0xFF
                val hi = sram[t + row * 2 + 1].toInt() and 0xFF
                for (bit in 0 until 8) {
                    val c = ((lo shr (7 - bit)) and 1) or (((hi shr (7 - bit)) and 1) shl 1)
                    px[(ty * 8 + row) * PHOTO_W + tx * 8 + bit] = SHADES[c]
                }
            }
        }
        return px
    }
}
