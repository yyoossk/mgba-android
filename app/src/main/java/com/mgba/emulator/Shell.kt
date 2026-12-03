package com.mgba.emulator

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.Typeface
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import kotlin.math.max
import kotlin.math.min

/**
 * 本体の枠（スキン）：ゲームの画面を「携帯ゲーム機の画面の中」に出し、枠に描かれたボタンをそのまま押せるようにする。
 *   ・アプリに入っているオリジナルの枠（形 3 種 × 色 10 種。GB・GBC 用と GBA 用）。絵はプログラムで描く
 *   ・読み込んだスキン（Delta の .deltaskin、RetroArch のオーバーレイ、Pizza Boy などの画像のスキン）。
 *     読み込むときにこのアプリの形（skin.json と画像）に変えて filesDir/skins/<id>/ に置く（ShellImport）
 * 座標はスキンの「元の大きさ」（mw × mh）で持ち、表示するときに画面に合わせて拡大する（縦横比は保つ）。
 */
object Shell {
    const val KEY_FAST_TOGGLE = 1 shl 23
    const val KEY_QUICK_SAVE = 1 shl 24
    const val KEY_QUICK_LOAD = 1 shl 25

    class Item(
        val keys: Int,
        val dpad: Boolean,
        val frame: RectF,   // 絵の場所（元の大きさの座標）
        val hit: RectF,     // 押せる範囲（少し広げたもの）
        val img: Bitmap? = null,
        val imgOn: Bitmap? = null,
    )

    class Layout(
        val mw: Float,
        val mh: Float,
        val bg: Bitmap?,
        val painter: ((Canvas, Int) -> Unit)?,
        val screen: RectF?,       // ゲームの画面を出す場所（null = 上のほうに自動で）
        val items: List<Item>,
        val overlayPad: Boolean,  // 枠にボタンがない（いつもの画面のボタンを上に重ねる）
        val topColor: Int,
        val bottomColor: Int,
    )

    class Skin(val id: String, val name: String, val gb: Boolean, val gba: Boolean, val portrait: Layout?, val landscape: Layout?) {
        fun layoutFor(portrait: Boolean) = if (portrait) this.portrait else landscape
    }

    /** 画面（w × h）に置いたときの拡大率と位置 */
    class Fit(val s: Float, val ox: Float, val oy: Float) {
        fun map(r: RectF) = RectF(ox + r.left * s, oy + r.top * s, ox + r.right * s, oy + r.bottom * s)
    }

    fun fit(l: Layout, w: Float, h: Float): Fit {
        val s = min(w / l.mw, h / l.mh)
        return Fit(s, (w - l.mw * s) / 2f, (h - l.mh * s) / 2f)
    }

    /** ゲームの画面の場所（画面の座標）。枠が決めていなければ、いちばん上のボタンより上の空きに置く */
    fun screenRect(l: Layout, w: Float, h: Float): RectF {
        val f = fit(l, w, h)
        l.screen?.let { return f.map(it) }
        val top = l.items.minOfOrNull { it.frame.top } ?: (l.mh * 0.5f)
        return f.map(RectF(0f, 0f, l.mw, max(l.mh * 0.3f, top - l.mh * 0.02f)))
    }

    // ---- キーの名前 ----
    fun keyOf(name: String): Int = when (name.trim().lowercase()) {
        "a" -> NativeLib.KEY_A
        "b" -> NativeLib.KEY_B
        "l", "l1" -> NativeLib.KEY_L
        "r", "r1" -> NativeLib.KEY_R
        "start" -> NativeLib.KEY_START
        "select" -> NativeLib.KEY_SELECT
        "up" -> NativeLib.KEY_UP
        "down" -> NativeLib.KEY_DOWN
        "left" -> NativeLib.KEY_LEFT
        "right" -> NativeLib.KEY_RIGHT
        "menu", "menu_toggle" -> GamepadView.KEY_MENU
        "fastforward", "hold_fast_forward" -> GamepadView.KEY_FAST
        "togglefastforward", "toggle_fast_forward" -> KEY_FAST_TOGGLE
        "quicksave", "save_state" -> KEY_QUICK_SAVE
        "quickload", "load_state" -> KEY_QUICK_LOAD
        "rewind" -> GamepadView.KEY_REWIND
        "turboa", "turbo_a" -> GamepadView.KEY_TURBO_A
        "turbob", "turbo_b" -> GamepadView.KEY_TURBO_B
        else -> 0
    }

    private fun keyNames(keys: Int): List<String> {
        val all = listOf("a", "b", "l", "r", "start", "select", "up", "down", "left", "right", "menu", "fastForward",
            "toggleFastForward", "quickSave", "quickLoad", "rewind", "turboA", "turboB")
        return all.filter { keys and keyOf(it) != 0 }
    }

    // ---- 一覧・選ぶ ----
    private val cache = HashMap<String, Skin?>()

    fun dir(context: Context) = File(context.filesDir, "skins").apply { mkdirs() }

    /** 読み込んだスキンの一覧（id, 名前, GB 用, GBA 用） */
    fun imported(context: Context): List<Triple<String, String, Pair<Boolean, Boolean>>> =
        (dir(context).listFiles() ?: emptyArray()).filter { File(it, "skin.json").exists() }.sortedBy { it.lastModified() }.mapNotNull { d ->
            runCatching {
                val j = JSONObject(File(d, "skin.json").readText())
                val sys = j.optJSONArray("systems")
                val list = (0 until (sys?.length() ?: 0)).map { sys!!.getString(it) }
                Triple("i:" + d.name, j.optString("name", d.name), Pair(list.isEmpty() || "gb" in list, list.isEmpty() || "gba" in list))
            }.getOrNull()
        }

    /** 選べる枠の一覧（GB 用か GBA 用か）：id と表示名 */
    fun choices(context: Context, gba: Boolean): List<Pair<String, String>> {
        val out = ArrayList<Pair<String, String>>()
        out += "" to context.getString(R.string.shell_none)
        for (s in STYLES.indices) for (c in COLORS.indices)
            out += "b:$s:$c" to context.getString(R.string.shell_builtin_name, context.getString(STYLES[s]), context.getString(COLORS[c].name))
        for ((id, name, sys) in imported(context)) if (if (gba) sys.second else sys.first) out += id to name
        return out
    }

    fun prefKey(gba: Boolean) = if (gba) "shellGba" else "shellGb"

    fun load(context: Context, id: String?, gba: Boolean): Skin? {
        if (id.isNullOrEmpty()) return null
        val key = "$id|$gba"
        cache[key]?.let { return it }
        val s = runCatching {
            if (id.startsWith("b:")) {
                val p = id.split(':')
                builtin(context, p.getOrNull(1)?.toIntOrNull() ?: 0, p.getOrNull(2)?.toIntOrNull() ?: 0, gba)
            } else loadImported(File(dir(context), id.removePrefix("i:")))
        }.getOrNull()
        if (cache.size > 6) cache.clear()
        cache[key] = s
        return s
    }

    fun forget(id: String) { cache.keys.removeAll { it.startsWith("$id|") } }

    fun delete(context: Context, id: String) {
        forget(id)
        File(dir(context), id.removePrefix("i:")).deleteRecursively()
    }

    // ---- 読み込んだスキン（skin.json） ----
    private fun decode(f: File): Bitmap? {
        if (!f.exists()) return null
        val o = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(f.path, o)
        var sample = 1
        while (max(o.outWidth, o.outHeight) / sample > 3200) sample *= 2
        return BitmapFactory.decodeFile(f.path, BitmapFactory.Options().apply { inSampleSize = sample })
    }

    private fun rectOf(a: JSONArray?) = if (a == null || a.length() < 4) null
        else RectF(a.getDouble(0).toFloat(), a.getDouble(1).toFloat(), (a.getDouble(0) + a.getDouble(2)).toFloat(), (a.getDouble(1) + a.getDouble(3)).toFloat())

    private fun edgeColor(b: Bitmap, top: Boolean): Int {
        val y = if (top) 1 else b.height - 2
        var r = 0L; var g = 0L; var bl = 0L; var n = 0
        val step = max(1, b.width / 32)
        var x = 0
        while (x < b.width) {
            val c = b.getPixel(x, y.coerceIn(0, b.height - 1))
            if (Color.alpha(c) > 200) { r += Color.red(c); g += Color.green(c); bl += Color.blue(c); n++ }
            x += step
        }
        return if (n == 0) Color.BLACK else Color.rgb((r / n).toInt(), (g / n).toInt(), (bl / n).toInt())
    }

    private fun loadLayout(dir: File, j: JSONObject?): Layout? {
        j ?: return null
        val mw = j.optDouble("w", 0.0).toFloat()
        val mh = j.optDouble("h", 0.0).toFloat()
        if (mw <= 0f || mh <= 0f) return null
        val bg = j.optString("bg", "").takeIf { it.isNotEmpty() }?.let { decode(File(dir, it)) }
        val items = ArrayList<Item>()
        val arr = j.optJSONArray("items") ?: JSONArray()
        for (i in 0 until arr.length()) {
            val it = arr.getJSONObject(i)
            val f = rectOf(it.optJSONArray("f")) ?: continue
            val names = it.optJSONArray("keys") ?: JSONArray()
            var keys = 0
            for (k in 0 until names.length()) keys = keys or keyOf(names.getString(k))
            val dpad = it.optBoolean("dpad", false)
            if (keys == 0 && !dpad) continue
            val e = it.optJSONArray("e")
            val hit = RectF(f)
            if (e != null && e.length() >= 4) {
                hit.top -= e.getDouble(0).toFloat(); hit.bottom += e.getDouble(1).toFloat()
                hit.left -= e.getDouble(2).toFloat(); hit.right += e.getDouble(3).toFloat()
            }
            val img = it.optString("img", "").takeIf { s -> s.isNotEmpty() }?.let { s -> decode(File(dir, s)) }
            val imgOn = it.optString("imgOn", "").takeIf { s -> s.isNotEmpty() }?.let { s -> decode(File(dir, s)) }
            items += Item(if (dpad) NativeLib.KEY_UP or NativeLib.KEY_DOWN or NativeLib.KEY_LEFT or NativeLib.KEY_RIGHT else keys, dpad, f, hit, img, imgOn)
        }
        return Layout(mw, mh, bg, null, rectOf(j.optJSONArray("screen")), items,
            j.optBoolean("overlayPad", items.isEmpty()),
            bg?.let { edgeColor(it, true) } ?: Color.BLACK, bg?.let { edgeColor(it, false) } ?: Color.BLACK)
    }

    private fun loadImported(d: File): Skin? {
        val j = JSONObject(File(d, "skin.json").readText())
        val sys = j.optJSONArray("systems")
        val list = (0 until (sys?.length() ?: 0)).map { sys!!.getString(it) }
        val p = loadLayout(d, j.optJSONObject("portrait"))
        val l = loadLayout(d, j.optJSONObject("landscape"))
        if (p == null && l == null) return null
        return Skin("i:" + d.name, j.optString("name", d.name), list.isEmpty() || "gb" in list, list.isEmpty() || "gba" in list, p, l)
    }

    /** 読み込むときに使う：このアプリの形で書き出す */
    class OutItem(val keys: Int, val dpad: Boolean, val f: RectF, val e: FloatArray? = null, val img: String? = null, val imgOn: String? = null)
    class OutLayout(val w: Float, val h: Float, val bg: String?, val screen: RectF?, val items: List<OutItem>, val overlayPad: Boolean)

    fun writeSkin(dir: File, name: String, systems: List<String>, portrait: OutLayout?, landscape: OutLayout?) {
        fun r(rc: RectF) = JSONArray().put(rc.left.toDouble()).put(rc.top.toDouble()).put(rc.width().toDouble()).put(rc.height().toDouble())
        fun lay(o: OutLayout?): JSONObject? {
            o ?: return null
            val j = JSONObject().put("w", o.w.toDouble()).put("h", o.h.toDouble()).put("overlayPad", o.overlayPad)
            o.bg?.let { j.put("bg", it) }
            o.screen?.let { j.put("screen", r(it)) }
            val a = JSONArray()
            for (it in o.items) {
                val ij = JSONObject().put("f", r(it.f)).put("dpad", it.dpad).put("keys", JSONArray(keyNames(it.keys)))
                it.e?.let { e -> ij.put("e", JSONArray().put(e[0].toDouble()).put(e[1].toDouble()).put(e[2].toDouble()).put(e[3].toDouble())) }
                it.img?.let { s -> ij.put("img", s) }
                it.imgOn?.let { s -> ij.put("imgOn", s) }
                a.put(ij)
            }
            return j.put("items", a)
        }
        val j = JSONObject().put("name", name).put("systems", JSONArray(systems))
        lay(portrait)?.let { j.put("portrait", it) }
        lay(landscape)?.let { j.put("landscape", it) }
        File(dir, "skin.json").writeText(j.toString(1))
    }

    // ---- アプリに入っているオリジナルの枠 ----
    class ColorSet(val name: Int, val body: Int, val bezel: Int, val dpad: Int, val ab: Int, val pill: Int, val label: Int)

    val STYLES = intArrayOf(R.string.shell_style_standard, R.string.shell_style_slim, R.string.shell_style_round)
    val COLORS = arrayOf(
        ColorSet(R.string.shell_color_grey, 0xFFC9C7C1.toInt(), 0xFF6C6C76.toInt(), 0xFF2A2A2E.toInt(), 0xFF3B3B6E.toInt(), 0xFF8C8C93.toInt(), 0xFF3D3D4A.toInt()),
        ColorSet(R.string.shell_color_black, 0xFF2B2B30.toInt(), 0xFF141417.toInt(), 0xFF0E0E10.toInt(), 0xFFB8403F.toInt(), 0xFF55555C.toInt(), 0xFFB9B9C0.toInt()),
        ColorSet(R.string.shell_color_white, 0xFFEEEDE9.toInt(), 0xFF5A5A62.toInt(), 0xFF2A2A2E.toInt(), 0xFF4A86D8.toInt(), 0xFF9C9CA2.toInt(), 0xFF55555E.toInt()),
        ColorSet(R.string.shell_color_red, 0xFFC9343B.toInt(), 0xFF3A2A2E.toInt(), 0xFF2A2A2E.toInt(), 0xFFF2C230.toInt(), 0xFF8A2A2E.toInt(), 0xFFFDECEC.toInt()),
        ColorSet(R.string.shell_color_yellow, 0xFFF1C62E.toInt(), 0xFF4A4540.toInt(), 0xFF2A2A2E.toInt(), 0xFF3A6FD8.toInt(), 0xFFA8862A.toInt(), 0xFF4A3A10.toInt()),
        ColorSet(R.string.shell_color_green, 0xFF3FA66B.toInt(), 0xFF2E3A34.toInt(), 0xFF1E2A24.toInt(), 0xFFF0F0F0.toInt(), 0xFF2C7A4E.toInt(), 0xFFEAF7EE.toInt()),
        ColorSet(R.string.shell_color_blue, 0xFF2F6CC9.toInt(), 0xFF23324A.toInt(), 0xFF18202E.toInt(), 0xFFF3C64A.toInt(), 0xFF24508F.toInt(), 0xFFEAF1FC.toInt()),
        ColorSet(R.string.shell_color_purple, 0xFF6A4BC4.toInt(), 0xFF2E2846.toInt(), 0xFF1E1A30.toInt(), 0xFFE8E6F5.toInt(), 0xFF4E3896.toInt(), 0xFFEEE9FF.toInt()),
        ColorSet(R.string.shell_color_pink, 0xFFEF8DB4.toInt(), 0xFF4A3A44.toInt(), 0xFF2A2A2E.toInt(), 0xFFFFFFFF.toInt(), 0xFFC9668E.toInt(), 0xFF4A2433.toInt()),
        ColorSet(R.string.shell_color_clear, 0xFFD3DAE2.toInt(), 0xFF4E5662.toInt(), 0xFF39414C.toInt(), 0xFF5A6470.toInt(), 0xFF97A1AD.toInt(), 0xFF3A4450.toInt()),
    )

    private fun shade(c: Int, f: Float) = Color.rgb((Color.red(c) * f).toInt().coerceIn(0, 255), (Color.green(c) * f).toInt().coerceIn(0, 255), (Color.blue(c) * f).toInt().coerceIn(0, 255))

    private fun builtin(context: Context, style: Int, colorIdx: Int, gba: Boolean): Skin {
        val st = style.coerceIn(0, STYLES.size - 1)
        val cs = COLORS[colorIdx.coerceIn(0, COLORS.size - 1)]
        val mw = 1000f
        val mh = 1800f
        // 画面とまわりの黒い枠
        val screen: RectF
        val bezel: RectF
        if (!gba) {
            if (st == 1) { screen = RectF(120f, 110f, 880f, 794f); bezel = RectF(80f, 70f, 920f, 840f) }
            else { screen = RectF(190f, 150f, 810f, 708f); bezel = RectF(100f, 90f, 900f, 800f) }
        } else {
            if (st == 1) { screen = RectF(70f, 110f, 930f, 683f); bezel = RectF(40f, 70f, 960f, 720f) }
            else { screen = RectF(110f, 135f, 890f, 655f); bezel = RectF(60f, 90f, 940f, 700f) }
        }
        val cTop = bezel.bottom + 40f
        val shoulderY = cTop + 55f
        val dy = if (gba) cTop + 360f else cTop + 320f
        val dpadC = floatArrayOf(250f, dy)
        val arm = 140f
        val armW = 48f
        val abR = if (st == 2) 92f else 82f
        val aC = floatArrayOf(800f, dy - 60f)
        val bC = floatArrayOf(612f, dy + 40f)
        val pillY = dy + 300f
        val selC = floatArrayOf(400f, pillY)
        val staC = floatArrayOf(600f, pillY)
        val pillW = 124f
        val pillH = 38f
        val extraY = pillY + 160f
        val menuC = floatArrayOf(430f, extraY)
        val fastC = floatArrayOf(570f, extraY)
        val lC = floatArrayOf(190f, shoulderY)
        val rC = floatArrayOf(810f, shoulderY)
        val shW = 250f
        val shH = 78f

        fun around(cx: Float, cy: Float, hw: Float, hh: Float) = RectF(cx - hw, cy - hh, cx + hw, cy + hh)
        val items = ArrayList<Item>()
        val dpadFrame = around(dpadC[0], dpadC[1], arm, arm)
        items += Item(NativeLib.KEY_UP or NativeLib.KEY_DOWN or NativeLib.KEY_LEFT or NativeLib.KEY_RIGHT, true, dpadFrame, around(dpadC[0], dpadC[1], arm + 50f, arm + 50f))
        items += Item(NativeLib.KEY_A, false, around(aC[0], aC[1], abR, abR), around(aC[0], aC[1], abR + 34f, abR + 34f))
        items += Item(NativeLib.KEY_B, false, around(bC[0], bC[1], abR, abR), around(bC[0], bC[1], abR + 34f, abR + 34f))
        items += Item(NativeLib.KEY_SELECT, false, around(selC[0], selC[1], pillW / 2, pillH / 2), around(selC[0], selC[1], pillW / 2 + 20f, pillH / 2 + 40f))
        items += Item(NativeLib.KEY_START, false, around(staC[0], staC[1], pillW / 2, pillH / 2), around(staC[0], staC[1], pillW / 2 + 20f, pillH / 2 + 40f))
        items += Item(GamepadView.KEY_MENU, false, around(menuC[0], menuC[1], 52f, 26f), around(menuC[0], menuC[1], 66f, 56f))
        items += Item(KEY_FAST_TOGGLE, false, around(fastC[0], fastC[1], 52f, 26f), around(fastC[0], fastC[1], 66f, 56f))
        if (gba) {
            items += Item(NativeLib.KEY_L, false, around(lC[0], lC[1], shW / 2, shH / 2), around(lC[0], lC[1], shW / 2 + 30f, shH / 2 + 30f))
            items += Item(NativeLib.KEY_R, false, around(rC[0], rC[1], shW / 2, shH / 2), around(rC[0], rC[1], shW / 2 + 30f, shH / 2 + 30f))
        }

        val paint = Paint(Paint.ANTI_ALIAS_FLAG)
        val text = Paint(Paint.ANTI_ALIAS_FLAG).apply { textAlign = Paint.Align.CENTER; typeface = Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD) }
        val bodyDark = shade(cs.body, 0.86f)
        val painter: (Canvas, Int) -> Unit = { c, pressed ->
            // 本体（画面いっぱい。上から下へ少し暗く）
            paint.shader = LinearGradient(0f, 0f, 0f, mh, cs.body, bodyDark, Shader.TileMode.CLAMP)
            c.drawRect(0f, 0f, mw, mh, paint)
            paint.shader = null
            if (cs.name == R.string.shell_color_clear) {
                // クリア：中の基板が透けて見えるような細い線
                paint.color = Color.argb(28, 40, 60, 80)
                paint.strokeWidth = 3f
                var y = cTop + 20f
                while (y < mh) { c.drawLine(60f, y, mw - 60f, y + 40f, paint); y += 70f }
            }
            // 画面の枠
            val br = when (st) { 2 -> 80f; 1 -> 22f; else -> 36f }
            paint.color = shade(cs.bezel, 0.75f)
            c.drawRoundRect(RectF(bezel.left - 4f, bezel.top - 4f, bezel.right + 4f, bezel.bottom + 4f), br + 4f, br + 4f, paint)
            paint.color = cs.bezel
            c.drawRoundRect(bezel, br, br, paint)
            // 電源のランプ
            paint.color = 0xFFE5484D.toInt()
            val ledX = (bezel.left + screen.left) / 2f
            if (screen.left - bezel.left > 30f) c.drawCircle(ledX, screen.centerY() - 60f, 9f, paint)
            // 画面（ゲームが出る所。ゲームの絵はこの下に出るので、ここは黒で塗るだけ）
            paint.color = Color.BLACK
            c.drawRect(screen, paint)
            // 名前（このアプリの名前）
            text.color = cs.label
            text.textSize = 40f
            text.alpha = 200
            c.drawText("mGBA", mw / 2f, bezel.bottom + 34f + (if (gba) 0f else 6f), text)
            text.alpha = 255
            // L・R（GBA）
            if (gba) {
                for ((cc, label, key) in listOf(Triple(lC, "L", NativeLib.KEY_L), Triple(rC, "R", NativeLib.KEY_R))) {
                    val on = pressed and key != 0
                    paint.color = if (on) shade(cs.pill, 0.7f) else cs.pill
                    val rr = around(cc[0], cc[1] + (if (on) 4f else 0f), shW / 2, shH / 2)
                    c.drawRoundRect(rr, shH / 2, shH / 2, paint)
                    text.color = cs.label; text.textSize = 42f
                    c.drawText(label, rr.centerX(), rr.centerY() + 15f, text)
                }
            }
            // 十字キー
            val dx = dpadC[0]; val dyy = dpadC[1]
            if (st == 2) { paint.color = shade(cs.body, 0.78f); c.drawCircle(dx, dyy, arm + 26f, paint) }
            paint.color = Color.argb(60, 0, 0, 0)
            c.drawRoundRect(RectF(dx - armW, dyy - arm + 6f, dx + armW, dyy + arm + 6f), 14f, 14f, paint)
            c.drawRoundRect(RectF(dx - arm, dyy - armW + 6f, dx + arm, dyy + armW + 6f), 14f, 14f, paint)
            paint.color = cs.dpad
            c.drawRoundRect(RectF(dx - armW, dyy - arm, dx + armW, dyy + arm), 14f, 14f, paint)
            c.drawRoundRect(RectF(dx - arm, dyy - armW, dx + arm, dyy + armW), 14f, 14f, paint)
            // 押している向きを少し明るく
            paint.color = Color.argb(70, 255, 255, 255)
            if (pressed and NativeLib.KEY_UP != 0) c.drawRoundRect(RectF(dx - armW, dyy - arm, dx + armW, dyy - armW), 12f, 12f, paint)
            if (pressed and NativeLib.KEY_DOWN != 0) c.drawRoundRect(RectF(dx - armW, dyy + armW, dx + armW, dyy + arm), 12f, 12f, paint)
            if (pressed and NativeLib.KEY_LEFT != 0) c.drawRoundRect(RectF(dx - arm, dyy - armW, dx - armW, dyy + armW), 12f, 12f, paint)
            if (pressed and NativeLib.KEY_RIGHT != 0) c.drawRoundRect(RectF(dx + armW, dyy - armW, dx + arm, dyy + armW), 12f, 12f, paint)
            paint.color = shade(cs.dpad, 1.6f)
            c.drawCircle(dx, dyy, 18f, paint)
            // A・B
            for ((cc, label, key) in listOf(Triple(aC, "A", NativeLib.KEY_A), Triple(bC, "B", NativeLib.KEY_B))) {
                val on = pressed and key != 0
                paint.color = Color.argb(70, 0, 0, 0)
                c.drawCircle(cc[0], cc[1] + 8f, abR, paint)
                if (st == 2) { paint.color = shade(cs.body, 0.78f); c.drawCircle(cc[0], cc[1], abR + 14f, paint) }
                paint.color = if (on) shade(cs.ab, 0.72f) else cs.ab
                c.drawCircle(cc[0], cc[1] + (if (on) 6f else 0f), abR, paint)
                paint.color = Color.argb(if (on) 0 else 45, 255, 255, 255)
                c.drawCircle(cc[0] - abR * 0.25f, cc[1] - abR * 0.3f, abR * 0.45f, paint)
                text.color = cs.label; text.textSize = 46f
                c.drawText(label, cc[0] + abR * 0.2f, cc[1] + abR + 58f, text)
            }
            // SELECT・START・メニュー・ターボ
            fun pill(cc: FloatArray, w: Float, h: Float, label: String, key: Int, under: Boolean) {
                val on = pressed and key != 0
                paint.color = if (on) shade(cs.pill, 0.65f) else cs.pill
                val rr = around(cc[0], cc[1] + (if (on) 3f else 0f), w / 2, h / 2)
                c.drawRoundRect(rr, h / 2, h / 2, paint)
                text.color = cs.label
                if (under) { text.textSize = 30f; c.drawText(label, cc[0], cc[1] + h / 2 + 40f, text) }
                else { text.textSize = 34f; text.color = if (Color.luminance(cs.pill) > 0.5f) 0xFF333333.toInt() else Color.WHITE; c.drawText(label, rr.centerX(), rr.centerY() + 12f, text) }
            }
            pill(selC, pillW, pillH, "SELECT", NativeLib.KEY_SELECT, true)
            pill(staC, pillW, pillH, "START", NativeLib.KEY_START, true)
            pill(menuC, 104f, 52f, "≡", GamepadView.KEY_MENU, false)
            pill(fastC, 104f, 52f, "≫", KEY_FAST_TOGGLE, false)
            // スピーカーの穴
            paint.color = Color.argb(70, 0, 0, 0)
            val sx0 = 760f; val sy0 = extraY - 40f
            if (sy0 + 5 * 34f < mh - 20f) for (i in 0 until 5) for (k in 0 until 5) {
                if ((i == 0 || i == 4) && (k == 0 || k == 4)) continue
                c.drawCircle(sx0 + k * 34f, sy0 + i * 34f, 9f, paint)
            }
        }
        val layout = Layout(mw, mh, null, painter, screen, items, false, cs.body, bodyDark)
        val name = context.getString(R.string.shell_builtin_name, context.getString(STYLES[st]), context.getString(cs.name))
        return Skin("b:$st:$colorIdx", name, true, true, layout, null)
    }

    /** 一覧に出す小さな見本 */
    fun preview(context: Context, id: String, gba: Boolean, w: Int, h: Int): Bitmap? {
        val s = load(context, id, gba) ?: return null
        val l = s.portrait ?: s.landscape ?: return null
        val bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        val c = Canvas(bmp)
        draw(c, l, w.toFloat(), h.toFloat(), 0, null)
        // 画面の所に、ゲームの代わりの色
        val sr = screenRect(l, w.toFloat(), h.toFloat())
        c.drawRect(sr, Paint().apply { color = 0xFF9BBC0F.toInt() })
        return bmp
    }

    private val bmpPaint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
    private val pressPaint = Paint(Paint.ANTI_ALIAS_FLAG)

    /** 枠を描く（ゲームの画面の所は空けておく：hole） */
    fun draw(canvas: Canvas, l: Layout, w: Float, h: Float, pressed: Int, hole: RectF?) {
        val f = fit(l, w, h)
        canvas.save()
        if (hole != null && android.os.Build.VERSION.SDK_INT >= 26) canvas.clipOutRect(hole)
        // 余った所（上下・左右）は枠の端の色で塗る
        pressPaint.color = l.topColor
        canvas.drawRect(0f, 0f, w, h / 2f, pressPaint)
        pressPaint.color = l.bottomColor
        canvas.drawRect(0f, h / 2f, w, h, pressPaint)
        canvas.save()
        canvas.translate(f.ox, f.oy)
        canvas.scale(f.s, f.s)
        l.painter?.invoke(canvas, pressed)
        l.bg?.let { canvas.drawBitmap(it, null, RectF(0f, 0f, l.mw, l.mh), bmpPaint) }
        if (l.painter == null) {
            for (it in l.items) {
                val on = if (it.dpad) pressed and it.keys != 0 else it.keys != 0 && pressed and it.keys == it.keys
                val pic = if (on && it.imgOn != null) it.imgOn else it.img
                pic?.let { p -> canvas.drawBitmap(p, null, it.frame, bmpPaint) }
                if (on && it.imgOn == null) {
                    // 押している間は少し暗く（絵に押した形がないとき）
                    pressPaint.color = Color.argb(70, 0, 0, 0)
                    if (it.dpad) {
                        val cx = it.frame.centerX(); val cy = it.frame.centerY()
                        val r = min(it.frame.width(), it.frame.height()) / 2f
                        var ox = 0f; var oy = 0f
                        if (pressed and NativeLib.KEY_UP != 0) oy -= r * 0.6f
                        if (pressed and NativeLib.KEY_DOWN != 0) oy += r * 0.6f
                        if (pressed and NativeLib.KEY_LEFT != 0) ox -= r * 0.6f
                        if (pressed and NativeLib.KEY_RIGHT != 0) ox += r * 0.6f
                        canvas.drawCircle(cx + ox, cy + oy, r * 0.38f, pressPaint)
                    } else {
                        val rr = min(it.frame.width(), it.frame.height()) / 2f
                        canvas.drawRoundRect(it.frame, rr, rr, pressPaint)
                    }
                }
            }
        }
        canvas.restore()
        canvas.restore()
    }

    /** 指の場所で押しているボタン（画面の座標） */
    fun keysAt(l: Layout, w: Float, h: Float, x: Float, y: Float): Int {
        val f = fit(l, w, h)
        val mx = (x - f.ox) / f.s
        val my = (y - f.oy) / f.s
        var k = 0
        // 十字キーを先に：中心からの角度で 8 方向
        for (it in l.items) {
            if (!it.dpad || !it.hit.contains(mx, my)) continue
            val cx = it.frame.centerX(); val cy = it.frame.centerY()
            val dist = kotlin.math.hypot(mx - cx, my - cy)
            if (dist < min(it.frame.width(), it.frame.height()) * 0.08f) return 0
            val deg = Math.toDegrees(kotlin.math.atan2((cy - my).toDouble(), (mx - cx).toDouble())).let { d -> if (d < 0) d + 360 else d }
            val half = 67.5
            if (deg < half || deg >= 360 - half) k = k or NativeLib.KEY_RIGHT
            if (deg in (90 - half)..(90 + half)) k = k or NativeLib.KEY_UP
            if (deg in (180 - half)..(180 + half)) k = k or NativeLib.KEY_LEFT
            if (deg in (270 - half)..(270 + half)) k = k or NativeLib.KEY_DOWN
            return k
        }
        for (it in l.items) if (!it.dpad && it.hit.contains(mx, my)) k = k or it.keys
        return k
    }

    /** 押しているボタンの場所（画面の座標。押した光り方用） */
    fun pressedRects(l: Layout, w: Float, h: Float, pressed: Int): List<RectF> {
        val f = fit(l, w, h)
        return l.items.filter { if (it.dpad) pressed and it.keys != 0 else it.keys and 0x3FF != 0 && pressed and it.keys == it.keys }.map { f.map(it.frame) }
    }
}
