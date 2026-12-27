package com.mgba.emulator

import org.json.JSONObject
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder

/**
 * GBADuo 型コンパニオンパックの manifest 解釈と実行時の窓口。
 * パック形式は原本 GBADuo と同一（manifest.json + layout.json + style.css + main.lua）。
 * manifest の検証規則（formatVersion 1..5、id の形、match、values、permissions、
 * tickHz のクランプ等）は原本の PackManifest と同じにしてある。
 * Lua の実行そのものはネイティブ側（companion.c）が行う。
 */
class CompanionPack private constructor(
    val dir: File,
    val id: String,
    val name: String,
    val formatVersion: Int,
    val layoutFile: String,
    val styleFiles: List<String>,
    val scriptFile: String?,
    val gameScriptFile: String?,
    val permissions: Set<String>,
    val tickHz: Int,
    val screenWidth: Int,
    val screenHeight: Int,
    val screenFit: String,
    val matchCodes: List<String>,
    val matchCrcs: List<String>,
    val variants: List<Variant>,
    val values: Map<String, ValueSpec>,
) {
    class Variant(val id: String, val gameCodes: List<String>, val versions: List<String>, val crc32s: List<String>)

    class ValueSpec(
        val addr: Long?,
        val ptr: Long?,
        val offset: Long,
        val type: String,
        val mask: Long?,
        val shift: Int,
    )

    /** この ROM に合う variant（最初の一致。無ければ null） */
    fun variantFor(code: String?, crcHex: String?): Variant? {
        if (variants.isEmpty()) return null
        return variants.firstOrNull { v ->
            (code == null || v.gameCodes.isEmpty() || code in v.gameCodes) &&
                (crcHex == null || v.crc32s.isEmpty() || v.crc32s.any { it.equals(crcHex, ignoreCase = true) })
        }
    }

    fun matches(code: String?, crcHex: String?): Boolean {
        val codeOk = code != null && code in matchCodes
        val crcOk = crcHex != null && matchCrcs.any { it.equals(crcHex, ignoreCase = true) }
        if (matchCodes.isNotEmpty() && matchCrcs.isNotEmpty()) return codeOk || crcOk
        if (matchCodes.isNotEmpty()) return codeOk
        if (matchCrcs.isNotEmpty()) return crcOk
        return variants.any { variantFor(code, crcHex) != null }
    }

    val canWrite: Boolean get() = "memory-write" in permissions

    /** values の定義に従って本体メモリを読み、JSON で返す（update() の入力データ） */
    fun readValues(): JSONObject {
        val out = JSONObject()
        for ((key, spec) in values) {
            readValue(spec)?.let { out.put(key, it) }
        }
        return out
    }

    private fun readValue(spec: ValueSpec): Any? {
        val base: Long = if (spec.ptr != null) {
            val p = readMem(spec.ptr, 4) ?: return null
            (ByteBuffer.wrap(p).order(ByteOrder.LITTLE_ENDIAN).int.toLong() and 0xFFFFFFFFL) + spec.offset
        } else spec.addr ?: return null
        val size = when (spec.type) {
            "u8", "s8" -> 1
            "u16", "s16" -> 2
            "u32", "s32", "f32" -> 4
            else -> return null
        }
        val bytes = readMem(base, size) ?: return null
        val bb = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
        var v: Any = when (spec.type) {
            "u8" -> bytes[0].toInt() and 0xFF
            "s8" -> bytes[0].toInt()
            "u16" -> bb.short.toInt() and 0xFFFF
            "s16" -> bb.short.toInt()
            "u32" -> bb.int.toLong() and 0xFFFFFFFFL
            "s32" -> bb.int
            "f32" -> bb.float.toDouble()
            else -> return null
        }
        if (spec.mask != null && v is Number && spec.type != "f32") {
            var lv = v.toLong() and spec.mask
            if (spec.shift > 0) lv = lv ushr spec.shift else if (spec.shift < 0) lv = lv shl -spec.shift
            v = lv
        }
        return v
    }

    private fun readMem(addr: Long, size: Int): ByteArray? =
        runCatching { NativeLib.readMemory(addr, size) }.getOrNull()

    /** スクリプトを読み込んで実行開始する。成功したら true */
    fun load(code: String?, variantId: String?): Boolean {
        val script = scriptFile?.let { f -> File(dir, f).takeIf { it.isFile }?.readText() } ?: ""
        if (scriptFile != null && script.isEmpty()) return false
        // game.lua（ゲーム側スクリプト）も本体と同じ作法で読み、並べて渡す。
        // 宣言があるのにファイルが無い・空なら、本体と同じく読み込み失敗にする
        val gameScript = gameScriptFile?.let { f -> File(dir, f).takeIf { it.isFile }?.readText() }
        if (gameScriptFile != null && gameScript.isNullOrEmpty()) return false
        return runCatching {
            NativeLib.companionPackLoad(dir.absolutePath, script, gameScript, code ?: "", variantId)
        }.getOrDefault(false)
    }

    /** game.lua の frame() からの書き込みを許可するか（門番の結果をネイティブへ渡す） */
    fun setGameWriteAllowed(allowed: Boolean) {
        runCatching { NativeLib.companionPackSetGameWrite(allowed) }
    }

    fun unload() = runCatching { NativeLib.companionPackUnload() }

    fun probe(): String? = runCatching { NativeLib.companionPackProbe() }.getOrNull()

    fun setUi(ui: Map<String, Any?>) {
        if (ui.isEmpty()) return
        runCatching {
            NativeLib.companionPackSetUi(ui.keys.toTypedArray(), ui.values.toTypedArray())
        }
    }

    /** update(ui) を呼び、values とマージした表示データを返す。失敗したら null */
    fun tick(ui: Map<String, Any?>): JSONObject? {
        setUi(ui)
        val data = readValues()
        if (scriptFile == null) return data
        val json = runCatching { NativeLib.companionPackUpdate() }.getOrNull() ?: return null
        val upd = runCatching { JSONObject(json) }.getOrNull() ?: return null
        val keys = upd.keys()
        while (keys.hasNext()) {
            val k = keys.next()
            data.put(k, upd.get(k))
        }
        return data
    }

    /** actions.<name> を呼ぶ。結果 JSON（あれば）。書き込みは mayWrite のときだけ許可される */
    fun call(name: String, argsJson: String?, mayWrite: Boolean): String? =
        runCatching { NativeLib.companionPackCall(name, argsJson, mayWrite) }.getOrNull()

    fun lastError(): String? = runCatching { NativeLib.companionPackLastError() }.getOrNull()

    companion object {
        private val ID_RE = Regex("^[a-z0-9-]{1,64}$")
        const val PERM_MEMORY_WRITE = "memory-write"
        private val KNOWN_PERMISSIONS = setOf(PERM_MEMORY_WRITE)

        private fun num(v: Any?): Long? = when (v) {
            is Number -> v.toLong()
            is String -> v.trim().removePrefix("0x").removePrefix("0X").toLongOrNull(16)
            else -> null
        }

        /** manifest.json を解釈する。原本の規則で無効なら null */
        fun parse(dir: File): CompanionPack? = runCatching {
            val m = JSONObject(File(dir, "manifest.json").readText())
            val formatVersion = m.optInt("formatVersion", 1)
            require(formatVersion in 1..5) { "unsupported formatVersion" }
            val id = m.optString("id")
            require(ID_RE.matches(id)) { "bad id" }
            val name = m.optString("name").ifEmpty { id }
            val match = m.optJSONObject("match")
            val codes = CompanionFiles.stringList(match?.optJSONArray("gameCode"))
            val crcs = CompanionFiles.stringList(match?.optJSONArray("crc32"))
            val variants = mutableListOf<Variant>()
            match?.optJSONArray("variants")?.let { a ->
                for (i in 0 until a.length()) {
                    val v = a.optJSONObject(i) ?: continue
                    if (formatVersion < 5) break
                    variants += Variant(
                        v.optString("id"),
                        CompanionFiles.stringList(v.optJSONArray("gameCodes")),
                        CompanionFiles.stringList(v.optJSONArray("versions")),
                        CompanionFiles.stringList(v.optJSONArray("crc32s")),
                    )
                }
            }
            val layoutFile = m.optString("layout", "layout.json")
            val styles = if (formatVersion >= 2) CompanionFiles.stringList(m.optJSONArray("styles")) else emptyList()
            val permissions = mutableSetOf<String>()
            if (formatVersion >= 3) {
                val pa = m.optJSONArray("permissions")
                if (pa != null) for (i in 0 until pa.length()) {
                    val p = pa.optString(i)
                    require(p in KNOWN_PERMISSIONS) { "unknown permission: $p" }
                    permissions += p
                }
            }
            val scriptFile = m.optString("script").ifEmpty { if (File(dir, "main.lua").isFile) "main.lua" else null }
            val gameScriptFile = if (formatVersion >= 4) m.optString("gameScript").ifEmpty { null } else null
            // ファイル参照はパックフォルダ内のファイル名だけが仕様で、フォルダ外を指す
            // 参照（.. / / \ を含むもの）は他の require 違反と同じくパック無効にする
            // （取得側・取り込み側・Lua の pack.require は全て同じ作法で弾いている）。
            fun badRef(s: String) = s.contains("..") || s.contains('/') || s.contains('\\')
            require(!badRef(layoutFile)) { "bad layout" }
            require(styles.none(::badRef)) { "bad styles" }
            require(scriptFile == null || !badRef(scriptFile)) { "bad script" }
            require(gameScriptFile == null || !badRef(gameScriptFile)) { "bad gameScript" }
            val tickHz = m.optInt("tickHz", 4).coerceIn(1, 30)
            val screen = m.optJSONObject("screen")
            // screen の寸法はデザイン座標の土台で、使う側はこれで拡大率を割り算する。
            // 0以下や極端な値だと割り算が Infinity／NaN になり表示が壊れるため、
            // 他の項目と同じく歯止めを置く（正でない値は既定値、大きすぎる値は上限へ寄せる）
            val screenWidth = (screen?.optInt("width", 538) ?: 538)
                .let { if (it > 0) minOf(it, 4096) else 538 }
            val screenHeight = (screen?.optInt("height", 468) ?: 468)
                .let { if (it > 0) minOf(it, 4096) else 468 }
            val values = linkedMapOf<String, ValueSpec>()
            m.optJSONObject("values")?.let { vs ->
                val keys = vs.keys()
                while (keys.hasNext()) {
                    val k = keys.next()
                    val s = vs.optJSONObject(k) ?: continue
                    val type = s.optString("type", "u8")
                    require(type in setOf("u8", "s8", "u16", "s16", "u32", "s32", "f32")) { "bad value type: $type" }
                    values[k] = ValueSpec(
                        addr = num(s.opt("addr")),
                        ptr = num(s.opt("ptr")),
                        offset = num(s.opt("offset")) ?: 0L,
                        type = type,
                        mask = num(s.opt("mask")),
                        shift = s.optInt("shift", 0),
                    )
                }
            }
            CompanionPack(
                dir = dir,
                id = id,
                name = name,
                formatVersion = formatVersion,
                layoutFile = layoutFile,
                styleFiles = styles,
                scriptFile = scriptFile,
                gameScriptFile = gameScriptFile,
                permissions = permissions,
                tickHz = tickHz,
                screenWidth = screenWidth,
                screenHeight = screenHeight,
                screenFit = screen?.optString("fit", "contain") ?: "contain",
                matchCodes = codes,
                matchCrcs = crcs,
                variants = variants,
                values = values,
            )
        }.getOrNull()
    }
}
