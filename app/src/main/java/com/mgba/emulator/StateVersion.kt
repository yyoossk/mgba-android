package com.mgba.emulator

import java.io.File

/**
 * ステートに「どの版（パッチ）のゲームで作ったか」を書き添える。
 *   ステートのファイルの横に「.ver」を置き、ゲームの CRC32（パッチを当てたあと）と、当てたパッチの名前を書く。
 *   読み込むときに今のゲームと比べ、違っていたら知らせる（パッチの版が変わると、ステートがおかしくなることがある）。
 */
object StateVersion {
    data class Info(val crc: Int, val patches: List<String>, val core: String? = null, val appVersion: String? = null)

    fun file(state: File) = File(state.path + ".ver")

    fun write(state: File, crc: Int, patches: List<String>, core: String? = null) {
        // アプリの版も書き添える（版の違う端末・旧版と混ざったときに、どの版で
        // 作ったステートかが .ver だけでも追えるように。読む側は未知の行を無視する）
        runCatching {
            file(state).writeText(
                "crc=%08x\npatches=%s\n".format(crc, patches.joinToString("|")) +
                    (core?.let { "core=$it\n" } ?: "") +
                    "app=${BuildConfig.VERSION_NAME}\n"
            )
        }
    }

    fun read(state: File): Info? = runCatching {
        val f = file(state)
        if (!f.exists()) return null
        var crc: Int? = null
        var patches = emptyList<String>()
        var core: String? = null
        var app: String? = null
        f.readLines().forEach { line ->
            when {
                line.startsWith("core=") -> core = line.substring(5).trim()
                line.startsWith("app=") -> app = line.substring(4).trim().ifEmpty { null }
                line.startsWith("crc=") -> crc = line.substring(4).trim().toLong(16).toInt()
                line.startsWith("patches=") -> patches = line.substring(8).split('|').map { it.trim() }.filter { it.isNotEmpty() }
            }
        }
        crc?.let { Info(it, patches, core, app) }
    }.getOrNull()

    /** 今のゲームと違う版か（書き添えがなければ分からないので false） */
    fun differs(state: File, currentCrc: Int): Info? = read(state)?.takeIf { it.crc != currentCrc }

    fun describe(patches: List<String>, crc: Int, none: String): String =
        (if (patches.isEmpty()) none else patches.joinToString("、")) + "（CRC32 %08X）".format(crc)
}
