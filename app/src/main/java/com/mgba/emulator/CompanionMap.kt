package com.mgba.emulator

import org.json.JSONArray
import org.json.JSONObject

/**
 * GBA DS 型のプロファイル（外部 JSON）を、ネイティブの取り込みエンジン
 * （companion.c）へ渡す1行1項目のテキスト形式へ変換する。
 * プロファイルの項目と意味は原本 GBA DS が内部に持つゲーム別データと同一で、
 * ファイル形式だけが当方の設計（JSON）。memShift は地域版のアドレス差分で、
 * 全てのメモリアドレスへ一律に加える（原本の地域版プロファイルと同じ扱い）。
 */
object CompanionMap {

    private fun hex(v: Any?): Long = when (v) {
        is Number -> v.toLong()
        is String -> v.trim().removePrefix("0x").removePrefix("0X").toLongOrNull(16) ?: 0L
        else -> 0L
    }

    /** キー名 → GBA キーのビット（NativeLib の KEY_* と同じ並び） */
    private val KEY_BITS = mapOf(
        "A" to 0x1, "B" to 0x2, "SELECT" to 0x4, "START" to 0x8,
        "RIGHT" to 0x10, "LEFT" to 0x20, "UP" to 0x40, "DOWN" to 0x80,
        "R" to 0x100, "L" to 0x200,
    )

    /** ステップ列: "<キーのビット（16進）>:<フレーム数>" をカンマでつなぐ（C 側の解釈形式） */
    private fun steps(a: JSONArray?): String {
        if (a == null) return ""
        val out = StringBuilder()
        for (i in 0 until a.length()) {
            val s = a.optJSONObject(i) ?: continue
            if (out.isNotEmpty()) out.append(',')
            var mask = 0
            val keys = s.optJSONArray("keys")
            if (keys != null) for (j in 0 until keys.length()) {
                mask = mask or (KEY_BITS[keys.optString(j).uppercase()] ?: 0)
            }
            out.append(java.lang.Integer.toHexString(mask)).append(':').append(s.optInt("frames", 1))
        }
        return out.toString()
    }

    /** MemProbe 列: addr,mask,value,size,hasAlt,alt,range（16進は addr/mask/value/alt） */
    private fun probes(a: JSONArray?, shift: Long): String {
        if (a == null) return ""
        val out = StringBuilder()
        for (i in 0 until a.length()) {
            val p = a.optJSONObject(i) ?: continue
            if (out.isNotEmpty()) out.append(';')
            val addr = hex(p.opt("addr")) + shift
            val mask = if (p.has("mask")) hex(p.opt("mask")) else 0xFFFFFFFFL
            val value = hex(p.opt("value"))
            val size = p.optInt("size", 1)
            val hasAlt = if (p.has("alt")) 1 else 0
            val alt = hex(p.opt("alt"))
            val range = if (p.optBoolean("range", false)) 1 else 0
            out.append(java.lang.Long.toHexString(addr)).append(',')
                .append(java.lang.Long.toHexString(mask)).append(',')
                .append(java.lang.Long.toHexString(value)).append(',')
                .append(size).append(',').append(hasAlt).append(',')
                .append(java.lang.Long.toHexString(alt)).append(',').append(range)
        }
        return out.toString()
    }

    private fun pixelProbes(a: JSONArray?): String {
        if (a == null) return ""
        val out = StringBuilder()
        for (i in 0 until a.length()) {
            val p = a.optJSONObject(i) ?: continue
            if (out.isNotEmpty()) out.append(';')
            out.append(p.optInt("x")).append(',').append(p.optInt("y")).append(',')
                .append(java.lang.Long.toHexString(hex(p.opt("rgb"))))
        }
        return out.toString()
    }

    /** プロファイル JSON → エンジンへ渡すテキスト。変換できなければ null */
    fun buildWire(profile: JSONObject): String? {
        val open = steps(profile.optJSONArray("open"))
        if (open.isEmpty()) return null
        val shift = profile.optInt("__memShift", 0).toLong()
        val sb = StringBuilder()
        fun line(k: String, v: String) { if (v.isNotEmpty()) sb.append(k).append('=').append(v).append('\n') }
        fun num(k: String, key: String) { if (profile.has(key)) line(k, profile.optInt(key).toString()) }
        line("open", open)
        line("openalt", steps(profile.optJSONArray("openAlt")))
        line("openaltif", probes(profile.optJSONArray("openAltIf"), shift))
        line("open2", steps(profile.optJSONArray("open2")))
        line("open2if", probes(profile.optJSONArray("open2If"), shift))
        num("open2delay", "open2Delay")
        profile.optJSONObject("openPoke")?.let { pk ->
            val v = when (val raw = pk.opt("value")) {
                is Number -> raw.toLong()
                is String -> raw.trim().toLongOrNull() ?: 0L
                else -> 0L
            }
            line("poke", java.lang.Long.toHexString(hex(pk.opt("addr")) + shift) + "," + v)
        }
        num("settleMax", "settleMax")
        num("openWithin", "openWithin")
        num("openTries", "openTries")
        num("stableFrames", "stableFrames")
        num("maxDiff", "maxDiff")
        num("interval", "interval")
        profile.optJSONObject("crop")?.let { c ->
            line("crop", "${c.optInt("x")},${c.optInt("y")},${c.optInt("w")},${c.optInt("h")}")
        }
        line("mem", probes(profile.optJSONArray("mem"), shift))
        line("live", probes(profile.optJSONArray("live"), shift))
        line("menu", probes(profile.optJSONArray("menu"), shift))
        line("room", probes(profile.optJSONArray("room"), shift))
        line("probes", pixelProbes(profile.optJSONArray("probes")))
        num("minProbes", "minProbes")
        num("tolerance", "tolerance")
        if (profile.has("bgColor")) line("bgColor", java.lang.Long.toHexString(hex(profile.opt("bgColor"))))
        num("minForeground", "minForeground")
        num("animFrames", "animFrames")
        num("animStep", "animStep")
        if (profile.has("dimWhenUnavailable")) line("dim", if (profile.optBoolean("dimWhenUnavailable")) "1" else "0")
        num("captureLayers", "captureLayers")
        if (profile.has("captureBack")) line("captureBack", java.lang.Long.toHexString(hex(profile.opt("captureBack"))))
        return sb.toString()
    }
}
