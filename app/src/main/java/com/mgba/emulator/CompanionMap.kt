package com.mgba.emulator

import org.json.JSONArray
import org.json.JSONObject

/**
 * GBA DS 型のプロファイル（外部 JSON・書式2）を、ネイティブの取り込みエンジン
 * （companion.c）へ渡す形に整える。エンジン側が JSON を直接読むため、ここでは
 * 索引用の項目を取り除き、地域版のアドレス差分（memShift）をメモリプローブの
 * アドレスへ加えるだけを行う。
 * memShift の対象は原本の地域版プロファイルと同じくメモリプローブ
 * （addr と mask/value を持つオブジェクト）と openPoke で、
 * ROM 空間のアドレス（パッチ類）は対象にしない。
 * スタブのパッチで絶対値として差し替えられたアドレスは、解決時に
 * CompanionFiles 側で補正済み（patchNoShift）のため、ここでは一律に加えてよい。
 */
object CompanionMap {

    private fun hex(v: Any?): Long = when (v) {
        is Number -> v.toLong()
        is String -> v.trim().removePrefix("0x").removePrefix("0X").toLongOrNull(16) ?: 0L
        else -> 0L
    }

    /** プローブらしいオブジェクト（addr と mask/value を持ち、ROM パッチではない） */
    private fun isProbe(o: JSONObject): Boolean =
        o.has("addr") && (o.has("mask") || o.has("value")) && !o.has("bytes") && !o.has("word")

    private fun shiftWalk(node: Any?, shift: Long) {
        if (shift == 0L) return
        when (node) {
            is JSONObject -> {
                if (isProbe(node)) {
                    node.put("addr", hex(node.opt("addr")) + shift)
                }
                val keys = node.keys()
                while (keys.hasNext()) shiftWalk(node.opt(keys.next()), shift)
            }
            is JSONArray -> for (i in 0 until node.length()) shiftWalk(node.opt(i), shift)
        }
    }

    /** プロファイル JSON → エンジンへ渡す JSON 文字列。書式2でなければ null */
    fun buildWire(profile: JSONObject): String? {
        if (profile.optInt("format", 1) != 2) return null
        val copy = JSONObject(profile.toString())
        copy.remove("codes")
        copy.remove("title")
        copy.remove("variants")
        copy.remove("format")
        // 旧名の互換（エンジンは "dim" を見る）
        if (!copy.has("dim") && copy.has("dimWhenUnavailable")) {
            copy.put("dim", copy.optBoolean("dimWhenUnavailable"))
        }
        val shift = copy.optInt("__memShift", 0).toLong()
        if (shift != 0L) {
            shiftWalk(copy, shift)
            copy.optJSONObject("openPoke")?.let { pk ->
                pk.put("addr", hex(pk.opt("addr")) + shift)
            }
        }
        return copy.toString()
    }
}
