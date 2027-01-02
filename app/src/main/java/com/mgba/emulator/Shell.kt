package com.mgba.emulator

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import kotlin.math.max
import kotlin.math.min

/**
 * 本体の枠（スキン）：ゲームの画面を「携帯ゲーム機の画面の中」に出し、枠に描かれたボタンをそのまま押せるようにする。
 *   ・読み込んだスキン（「スキンを探す」でダウンロードしたものも）（Delta の .deltaskin、RetroArch のオーバーレイ、Pizza Boy などの画像のスキン）。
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
        val screen: RectF?,       // ゲームの画面を出す場所（null = 上のほうに自動で）
        val items: List<Item>,
        val overlayPad: Boolean,  // 枠にボタンがない（いつもの画面のボタンを上に重ねる）
        val topColor: Int,
        val bottomColor: Int,
    )

    class Skin(val id: String, val name: String, val gb: Boolean, val gba: Boolean, val portrait: Layout?, val landscape: Layout?) {
        fun layoutFor(portrait: Boolean) = if (portrait) this.portrait else landscape
    }

    /** 画面（w × h）に置いたときの拡大率と位置。画面の場所が決まっているスキンは縦と横を別々に伸ばす */
    class Fit(val sx: Float, val sy: Float, val ox: Float, val oy: Float) {
        fun map(r: RectF) = RectF(ox + r.left * sx, oy + r.top * sy, ox + r.right * sx, oy + r.bottom * sy)
    }

    fun fit(l: Layout, w: Float, h: Float): Fit {
        if (l.screen != null) {
            // 画面の場所が定義されているスキン：元の大きさ（mappingSize）を画面いっぱいに広げる。
            // 縦横を別々に伸ばすのは Delta 本体（ControllerView）と同じ決め方で、
            // 縦横比を保って真ん中に置くと画面の穴もボタンも定義と違う場所・間隔になる
            return Fit(w / l.mw, h / l.mh, 0f, 0f)
        }
        // 画面の場所がないスキンは操作だけの台（デッキ）：縦横比を保って幅に合わせ、下に寄せる。
        // ゲームの画面は台の上の空きに出す（screenRect を参照）
        val s = min(w / l.mw, h / l.mh)
        return Fit(s, s, (w - l.mw * s) / 2f, h - l.mh * s)
    }

    /** ゲームの画面の場所（画面の座標） */
    fun screenRect(l: Layout, w: Float, h: Float): RectF {
        val f = fit(l, w, h)
        l.screen?.let { return f.map(it) }
        // 台だけのスキン：縦向きでは台の上の空き全体が画面の場所。
        // 横向きの台は絵のほとんどが透明で操作が左右に寄る作りなので、画面は全体（真ん中に置かれる）
        if (w > h && l.items.isNotEmpty()) return RectF(0f, 0f, w, h)
        if (w <= h && f.oy > 1f) return RectF(0f, 0f, w, f.oy)
        // 台が画面いっぱいのときの予備：いちばん上のボタンより上の空きに置く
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

    fun dir(context: Context) = UserData.dir(context, "skins")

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
        for ((id, name, sys) in imported(context)) if (if (gba) sys.second else sys.first) out += id to name
        return out
    }

    fun prefKey(gba: Boolean) = if (gba) "shellGba" else "shellGb"

    /**
     * このゲームに使うスキンの id。ゲームごとの選択（そのゲームの設定＝保存キーで引く
     * SharedPreferences に、全体と同じキーで保存）があればそれを、無ければ全体の選択を使う。
     * ゲームごとの選択が消されたスキンを指していたときは、全体の選択へ落とす
     * （選べないものを指し続けて、全体の選択まで効かなくなるのを防ぐ）
     */
    fun effectiveId(context: Context, store: RomStore, romName: String, gba: Boolean): String {
        val own = runCatching { GameConfig.gamePrefs(context, store, romName).getString(prefKey(gba), "") }.getOrNull() ?: ""
        if (own.isNotEmpty() && choices(context, gba).any { it.first == own }) return own
        return runCatching { GameConfig.globalPrefs(context).getString(prefKey(gba), "") }.getOrNull() ?: ""
    }

    fun load(context: Context, id: String?, gba: Boolean): Skin? {
        if (id.isNullOrEmpty()) return null
        val key = "$id|$gba"
        cache[key]?.let { return it }
        if (!id.startsWith("i:")) return null
        val s = runCatching { loadImported(File(dir(context), id.removePrefix("i:"))) }.getOrNull()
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
        return Layout(mw, mh, bg, rectOf(j.optJSONArray("screen")), items,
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
        // 余った所は枠の端の色で塗る
        if (l.screen != null) {
            // 画面いっぱいに広がるスキン：余白はないが、絵の透明な所の地として今までどおり画面全体を塗る
            pressPaint.color = l.topColor
            canvas.drawRect(0f, 0f, w, h / 2f, pressPaint)
            pressPaint.color = l.bottomColor
            canvas.drawRect(0f, h / 2f, w, h, pressPaint)
        } else {
            // 台だけのスキン：台より上は上の端の色、台より下は下の端の色（境目は台の位置）
            pressPaint.color = l.topColor
            canvas.drawRect(0f, 0f, w, f.oy, pressPaint)
            pressPaint.color = l.bottomColor
            canvas.drawRect(0f, f.oy + l.mh * f.sy, w, h, pressPaint)
        }
        canvas.save()
        canvas.translate(f.ox, f.oy)
        canvas.scale(f.sx, f.sy)
        // v1.14.2：ゲームの画面の場所は黒で塗ってから枠の絵を重ねる（Delta と同じ）。
        // Delta のスキンはここが透明なことが多く、ゲームの縦横比と合わない分が灰色の帯になっていた
        run {
            val top = l.items.minOfOrNull { it.frame.top } ?: (l.mh * 0.5f)
            val box = l.screen ?: RectF(0f, 0f, l.mw, max(l.mh * 0.3f, top - l.mh * 0.02f))
            pressPaint.color = Color.BLACK
            canvas.drawRect(box, pressPaint)
        }
        l.bg?.let { canvas.drawBitmap(it, null, RectF(0f, 0f, l.mw, l.mh), bmpPaint) }
        run {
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
        val mx = (x - f.ox) / f.sx
        val my = (y - f.oy) / f.sy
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
