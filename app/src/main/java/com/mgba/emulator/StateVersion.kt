package com.mgba.emulator

import java.io.File

/**
 * ステートに「どの版（パッチ）のゲームで作ったか」を書き添える。
 *   ステートのファイルの横に「.ver」を置き、ゲームの CRC32（パッチを当てたあと）と、当てたパッチの名前を書く。
 *   読み込むときに今のゲームと比べ、違っていたら知らせる（パッチの版が変わると、ステートがおかしくなることがある）。
 */
object StateVersion {
    data class Info(val crc: Int, val patches: List<String>)

    fun file(state: File) = File(state.path + ".ver")

    fun write(state: File, crc: Int, patches: List<String>) {
        runCatching { file(state).writeText("crc=%08x\npatches=%s\n".format(crc, patches.joinToString("|"))) }
    }

    fun read(state: File): Info? = runCatching {
        val f = file(state)
        if (!f.exists()) return null
        var crc: Int? = null
        var patches = emptyList<String>()
        f.readLines().forEach { line ->
            when {
                line.startsWith("crc=") -> crc = line.substring(4).trim().toLong(16).toInt()
                line.startsWith("patches=") -> patches = line.substring(8).split('|').map { it.trim() }.filter { it.isNotEmpty() }
            }
        }
        crc?.let { Info(it, patches) }
    }.getOrNull()

    /** 今のゲームと違う版か（書き添えがなければ分からないので false） */
    fun differs(state: File, currentCrc: Int): Info? = read(state)?.takeIf { it.crc != currentCrc }

    fun describe(patches: List<String>, crc: Int, none: String): String =
        (if (patches.isEmpty()) none else patches.joinToString("、")) + "（CRC32 %08X）".format(crc)
}
