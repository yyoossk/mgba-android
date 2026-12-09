package com.mgba.emulator

import android.content.Context
import android.view.InputDevice
import org.json.JSONArray
import java.util.Locale

/**
 * コントローラーの自動設定（v1.16.0）。RetroArch の Android 用の機器別設定（retroarch-joypad-autoconfig、MIT ライセンス、
 * 215 機種：AYN Odin・Thor、Retroid Pocket、GPD、8BitDo、DualSense、Xbox、Razer Kishi、GameSir など）を
 * assets/pad_autoconfig.json にまとめたもの（作り方：android フォルダの .cfg から、ボタンの番号の置き換えだけを抜き出す）。
 *
 * つないだ機器を「製造元の番号＋製品の番号」→「名前」の順に探し、見つかったら、その機器のボタンの番号を
 * このアプリの決まり（外付けのコントローラーと同じ並び）に置き換える：
 *   右のボタン（RetroPad の A）→ BUTTON_B（ゲームの A）、下のボタン（RetroPad の B）→ BUTTON_A（ゲームの B）
 *   X・Y は書いてある文字どおり（BUTTON_X・BUTTON_Y）、L・R・L2・R2・START・SELECT はふつうの番号
 */
object PadAutoconfig {
    private class Entry(val name: String, val vendor: Int, val product: Int, val map: Map<Int, Int>, val file: String)

    @Volatile private var entries: List<Entry>? = null
    private val perDevice = HashMap<String, Entry?>()

    private fun load(context: Context): List<Entry> {
        entries?.let { return it }
        val list = runCatching {
            val a = JSONArray(context.assets.open("pad_autoconfig.json").bufferedReader().use { it.readText() })
            (0 until a.length()).map { i ->
                val o = a.getJSONObject(i)
                val m = HashMap<Int, Int>()
                o.optJSONObject("m")?.let { mo -> mo.keys().forEach { k -> m[k.toInt()] = mo.getInt(k) } }
                Entry(o.getString("n").trim(), o.optInt("v", -1), o.optInt("p", -1), m, o.optString("f"))
            }
        }.getOrDefault(emptyList())
        entries = list
        return list
    }

    private fun find(context: Context, dev: InputDevice): Entry? {
        val key = dev.descriptor ?: dev.name ?: return null
        synchronized(perDevice) { if (perDevice.containsKey(key)) return perDevice[key] }
        val all = load(context)
        val name = (dev.name ?: "").trim().lowercase(Locale.ROOT)
        val byId = all.filter { it.vendor > 0 && it.vendor == dev.vendorId && it.product == dev.productId }
        val hit = byId.firstOrNull { it.name.lowercase(Locale.ROOT) == name } ?: byId.firstOrNull()
            ?: all.firstOrNull { it.name.lowercase(Locale.ROOT) == name && it.vendor <= 0 }
            ?: all.firstOrNull { it.name.lowercase(Locale.ROOT) == name }
        synchronized(perDevice) { perDevice[key] = hit }
        return hit
    }

    /** この機器の設定が見つかった */
    fun known(context: Context, dev: InputDevice): Boolean = find(context, dev) != null

    /** 置き換えた番号（置き換えがなければそのまま）。設定が見つからなければ null */
    fun map(context: Context, dev: InputDevice, code: Int): Int? {
        val e = find(context, dev) ?: return null
        return e.map[code] ?: code
    }

    /** ボタンチェッカーなどで出す、見つかった設定の名前 */
    fun nameOf(context: Context, dev: InputDevice): String? = find(context, dev)?.file
}
