package com.mgba.emulator

import android.content.Context
import android.content.Intent
import android.content.SharedPreferences
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import androidx.core.content.pm.ShortcutInfoCompat
import androidx.core.content.pm.ShortcutManagerCompat
import androidx.core.graphics.drawable.IconCompat
import java.io.File
import java.util.Locale
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import java.util.zip.ZipEntry
import java.util.zip.ZipInputStream
import java.util.zip.ZipOutputStream

/** ROM 一覧：検索・並べ替え・お気に入り */
object Library {
    const val SORT_RECENT = 0
    const val SORT_NAME = 1
    const val SORT_PLATFORM = 2
    const val SORT_ADDED = 3
    /** ドラッグで並べ替えた手動の順序（manualOrder に保存した並び） */
    const val SORT_MANUAL = 4

    private const val KEY_MANUAL_ORDER = "manualOrder"
    /** お気に入りだけの並び順（favoritesOrder に保存した並び。3 つのメニューのお気に入り表示で共通） */
    private const val KEY_FAVORITES_ORDER = "favoritesOrder"

    fun prefs(context: Context): SharedPreferences = context.getSharedPreferences("library", Context.MODE_PRIVATE)

    /*
     * 保存値が壊れていても落ちないようにする。getStringSet は、同じ名前で違う型の値が
     * 入っていると ClassCastException を投げる（古い版の書き方や保存の破損）。
     * そのときは「お気に入り無し」として読み、次の toggleFavorite / pruneFavorites の
     * 書き込みで正しい形に戻る
     */
    fun favorites(p: SharedPreferences): Set<String> =
        runCatching { p.getStringSet("favorites", emptySet()) ?: emptySet() }.getOrDefault(emptySet())

    fun toggleFavorite(p: SharedPreferences, name: String): Boolean {
        val set = HashSet(favorites(p))
        val on = !set.remove(name)
        if (on) set += name
        p.edit().putStringSet("favorites", set).apply()
        return on
    }

    /*
     * 一覧にもう無いゲームのお気に入りを掃除する。消したゲームの名前が残っていると、
     * 実際のお気に入りが 0 件でも「集合が空でない」判定の一覧とボックスは
     * お気に入りタブを出し続け、ゲームごとの印で判定する 3D 側と食い違っていた
     */
    fun pruneFavorites(p: SharedPreferences, validNames: Set<String>) {
        val cur = favorites(p)
        if (cur.isNotEmpty()) {
            val kept = cur.filterTo(HashSet()) { it in validNames }
            if (kept.size != cur.size) p.edit().putStringSet("favorites", kept).apply()
        }
        // お気に入りの並び順からも、消えたゲームを落とす
        val order = favoritesOrder(p)
        if (order.isNotEmpty()) {
            val keptOrder = order.filter { it in validNames }
            if (keptOrder.size != order.size) setFavoritesOrder(p, keptOrder)
        }
    }

    /*
     * 0 = GBA、1 = ゲームボーイカラー、2 = ゲームボーイ。
     * GB と GBC は拡張子ではなく、ROM のヘッダー（0x143 の CGB フラグ）で分ける。
     *   0x80（ゲームボーイ＆カラー両対応として発売されたもの）・0xC0（カラー専用） → ゲームボーイカラー
     *   それ以外（0x00 など、カラー発売前のもの・両対応として発売されたもの以外） → ゲームボーイ
     * ヘッダーは RomStore.headerBytes で読むので、アプリ内に取り込んだ ROM でも
     * フォルダの ROM（uri だけのもの）でも同じ判定になる。
     * 前はファイルのある ROM しかヘッダーを読んでおらず、フォルダの ROM は拡張子で
     * 分けていたため、拡張子と中身が食い違うと違うタブに入っていた。
     * ヘッダーが読めないときだけ、拡張子で決める（従来どおり）。
     */
    // 覚えるのは最近の 512 件まで（前は際限なく増え続けた）。読み書きは鍵で守る
    private val gbcCache = object : LinkedHashMap<String, Int>(64, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, Int>?) = size > 512
    }

    fun platformOf(store: RomStore, e: RomStore.RomEntry): Int {
        when (e.extension) {
            "gba", "agb", "mb" -> return 0
        }
        val byExt = if (e.extension == "gbc" || e.extension == "cgb") 1 else 2
        val f = e.file
        val key = when {
            f != null -> f.path + "@" + f.length() + "@" + f.lastModified()
            e.uri != null -> "uri:" + e.uri.toString() + "@" + e.name
            else -> return byExt
        }
        synchronized(gbcCache) { gbcCache[key] }?.let { return it }
        val h = store.headerBytes(e)
        val v = if (h != null && h.size > 0x143) {
            when (h[0x143].toInt() and 0xFF) {
                0x80, 0xC0 -> 1
                else -> 2
            }
        } else byExt
        synchronized(gbcCache) { gbcCache[key] = v }
        return v
    }

    /** 絞り込み（名前の一部・お気に入りだけ）と並べ替え。お気に入りはいつも上（手動の順序のときは並べ替えた順そのまま） */
    fun arrange(store: RomStore, p: SharedPreferences, list: List<RomStore.RomEntry>, query: String): List<RomStore.RomEntry> {
        val fav = favorites(p)
        val onlyFav = p.getBoolean("onlyFavorites", false)
        val q = query.trim().lowercase()
        val filtered = list.filter { (q.isEmpty() || it.name.lowercase().contains(q)) && (!onlyFav || it.name in fav) }
        return sortedEntries(store, p, filtered)
    }

    /** 並べ替えだけ（絞り込みなし）。手動の順序が選ばれているときは、その順序が最優先 */
    fun sortedEntries(store: RomStore, p: SharedPreferences, list: List<RomStore.RomEntry>): List<RomStore.RomEntry> =
        sortedEntries(store, p, list, p.getInt("sort", SORT_RECENT))

    /** 並べ替えの方式を呼び出し側が決める版（並び変え画面のプレビュー用。保存値は読まない） */
    fun sortedEntries(store: RomStore, p: SharedPreferences, list: List<RomStore.RomEntry>, mode: Int): List<RomStore.RomEntry> {
        val base: List<RomStore.RomEntry>
        if (mode == SORT_MANUAL) {
            val manual = manualOrder(p)
            if (manual.isNotEmpty()) {
                val idx = HashMap<String, Int>(manual.size)
                manual.forEachIndexed { i, n -> idx[n] = i }
                // 手動の順序に無い ROM（あとから追加したもの）は末尾に、最近遊んだ順で付ける
                base = list.sortedWith(compareBy<RomStore.RomEntry> { idx[it.name] ?: Int.MAX_VALUE }
                    .thenByDescending { store.lastPlayed(it.name) }.thenBy { it.name.lowercase() })
                return applyFavoritesOrder(p, base)
            }
        }
        val fav = favorites(p)
        val byMode: Comparator<RomStore.RomEntry> = when (mode) {
            SORT_NAME -> compareBy { it.name.lowercase() }
            SORT_PLATFORM -> compareBy<RomStore.RomEntry> { platformOf(store, it) }.thenBy { it.name.lowercase() }
            SORT_ADDED -> compareByDescending<RomStore.RomEntry> { it.file?.lastModified() ?: 0L }.thenBy { it.name.lowercase() }
            else -> compareByDescending<RomStore.RomEntry> { store.lastPlayed(it.name) }.thenBy { it.name.lowercase() }
        }
        base = list.sortedWith(compareBy<RomStore.RomEntry> { if (it.name in fav) 0 else 1 }.then(byMode))
        return applyFavoritesOrder(p, base)
    }

    /**
     * お気に入り同士の並びを、専用の順序（favoritesOrder）に合わせる。
     * お気に入りが占める場所はそのままに、中身の順番だけ入れ替えるので、
     * 「すべて」の見え方は変えずに、3 つのメニューのお気に入り表示（タブ・絞り込み）の
     * 並びがどこでも同じになる。順序に無いお気に入りは、今の並びのまま後ろに置く
     */
    private fun applyFavoritesOrder(p: SharedPreferences, list: List<RomStore.RomEntry>): List<RomStore.RomEntry> {
        val order = favoritesOrder(p)
        if (order.isEmpty()) return list
        val fav = favorites(p)
        if (fav.isEmpty()) return list
        val favs = list.filter { it.name in fav }
        if (favs.size < 2) return list
        val idx = HashMap<String, Int>(order.size)
        order.forEachIndexed { i, n -> idx[n] = i }
        val sortedFavs = favs.sortedBy { idx[it.name] ?: Int.MAX_VALUE } // sortedBy は安定：順序に無いものは今の並びを保つ
        val it = sortedFavs.iterator()
        return list.map { e -> if (e.name in fav) it.next() else e }
    }

    /** ドラッグで並べ替えた順序（ROM 名の並び）。JSON の配列で保存する */
    fun manualOrder(p: SharedPreferences): List<String> {
        // getString 自体も、違う型の値が入っていると例外になるので読み取りごと守る
        return runCatching {
            val raw = p.getString(KEY_MANUAL_ORDER, null) ?: return@runCatching emptyList()
            val arr = org.json.JSONArray(raw)
            (0 until arr.length()).map { arr.optString(it) }.filter { it.isNotEmpty() }
        }.getOrDefault(emptyList())
    }

    /** 並べ替えた順序を保存し、並べ替えの方式も「手動」にする（ほかの方式を選べば、その方式が優先される） */
    fun setManualOrder(p: SharedPreferences, names: List<String>) {
        val arr = org.json.JSONArray()
        for (n in names) arr.put(n)
        p.edit().putString(KEY_MANUAL_ORDER, arr.toString()).putInt("sort", SORT_MANUAL).apply()
    }

    /** お気に入りだけの並び順（ROM 名の並び）。manualOrder と同じく JSON の配列で保存する */
    fun favoritesOrder(p: SharedPreferences): List<String> {
        return runCatching {
            val raw = p.getString(KEY_FAVORITES_ORDER, null) ?: return@runCatching emptyList()
            val arr = org.json.JSONArray(raw)
            (0 until arr.length()).map { arr.optString(it) }.filter { it.isNotEmpty() }
        }.getOrDefault(emptyList())
    }

    /** お気に入りの並び順を保存する（全体の並べ替え方式は変えない。お気に入り同士の順番だけの記録） */
    fun setFavoritesOrder(p: SharedPreferences, names: List<String>) {
        val arr = org.json.JSONArray()
        for (n in names) arr.put(n)
        p.edit().putString(KEY_FAVORITES_ORDER, arr.toString()).apply()
    }

}

/** ホーム画面のショートカット（押すとそのゲームがすぐ始まる） */
object GameShortcuts {
    const val ACTION_PLAY = "com.mgba.emulator.PLAY"
    const val EXTRA_ROM_NAME = "romName"

    private fun intent(context: Context, name: String) = Intent(ACTION_PLAY).apply {
        setClass(context, MainActivity::class.java)
        putExtra(EXTRA_ROM_NAME, name)
        addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP)
    }

    private fun icon(context: Context, store: RomStore, name: String): IconCompat {
        val f = BoxArt.file(store, name).takeIf { it.exists() } ?: store.thumbFile(name).takeIf { it.exists() }
        val bmp = f?.let { BitmapFactory.decodeFile(it.absolutePath) }
        if (bmp != null) {
            // 正方形に切り抜く
            val s = minOf(bmp.width, bmp.height)
            val sq = Bitmap.createBitmap(bmp, (bmp.width - s) / 2, (bmp.height - s) / 2, s, s)
            return IconCompat.createWithBitmap(Bitmap.createScaledBitmap(sq, 192, 192, true))
        }
        return IconCompat.createWithResource(context, R.mipmap.ic_launcher)
    }

    // 印は名前の SHA-256 の先頭 16 桁（前は hashCode で、違うゲームと偶然ぶつかると片方のショートカットが化けた。
    // 印の付け方が変わったため、前に出したショートカットは次にそのゲームで遊んだとき新しい印で出し直される）
    private fun shortcutId(name: String): String {
        val d = java.security.MessageDigest.getInstance("SHA-256").digest(name.toByteArray(Charsets.UTF_8))
        return "rom:" + d.joinToString("") { "%02x".format(it) }.take(16)
    }

    private fun info(context: Context, store: RomStore, name: String) =
        ShortcutInfoCompat.Builder(context, shortcutId(name))
            .setShortLabel(name.substringBeforeLast('.').take(24))
            .setLongLabel(name.substringBeforeLast('.'))
            .setIcon(icon(context, store, name))
            .setIntent(intent(context, name))
            .build()

    /** ホーム画面に置く（ランチャーが確認を出す） */
    fun pin(context: Context, store: RomStore, name: String): Boolean =
        ShortcutManagerCompat.isRequestPinShortcutSupported(context) &&
            ShortcutManagerCompat.requestPinShortcut(context, info(context, store, name), null)

    /** アイコンを長押ししたときのメニューに、最近遊んだゲームを出す */
    fun pushRecent(context: Context, store: RomStore, name: String) {
        runCatching {
            // 印の付け方を変えた（hashCode → SHA-256）ので、古い印の動的ショートカットが残っていたら消す
            // （残ると、同じゲームが長押しメニューに 2 つ並ぶ。ホーム画面に置いたものはアプリからは消せないが、
            //   印ではなく行き先（ROM 名）で動くので、そのまま使える）
            val stale = ShortcutManagerCompat.getDynamicShortcuts(context).map { it.id }.filter { isOldId(it) }
            if (stale.isNotEmpty()) ShortcutManagerCompat.removeDynamicShortcuts(context, stale)
            ShortcutManagerCompat.pushDynamicShortcut(context, info(context, store, name))
        }
    }

    /** 旧方式の印か（旧：rom: の後に符号付き10進で最大11文字。新：16桁の16進なので形で見分けられる） */
    private fun isOldId(id: String): Boolean {
        if (!id.startsWith("rom:")) return false
        return id.removePrefix("rom:").matches(Regex("-?\\d{1,10}"))
    }
}

/** ボックスアート（パッケージの画像）を libretro の画像集から取ってくる */
object BoxArt {
    private const val BASE = "https://thumbnails.libretro.com/"
    private const val GH_RAW = "https://raw.githubusercontent.com/libretro-thumbnails/"

    /** 通信そのものができなかった（見つからなかったのではない）。そのときは「見つからなかった印」を付けない */
    private val netFailed = ThreadLocal<Boolean>()

    fun file(store: RomStore, romName: String): File = File(store.thumbFile(romName).parentFile, store.saveKey(romName) + ".box.png")

    /** カートリッジのラベル（CartLabels が取ってくる。カートリッジ表示に使う） */
    fun labelFile(store: RomStore, romName: String): File = File(store.thumbFile(romName).parentFile, store.saveKey(romName) + ".label.png")

    /** 自分で選んだカートリッジのラベル（あれば、自動で取ってきたものより先に使う） */
    fun labelUserFile(store: RomStore, romName: String): File = File(store.thumbFile(romName).parentFile, store.saveKey(romName) + ".labeluser.png")

    /** No-Intro の DAT を取り込んでいれば、その正しい名前 */
    fun datName(context: Context, e: RomStore.RomEntry): String? =
        (if (RomCheck.datCount(context) > 0) e.file?.let { f -> runCatching { RomCheck.check(context, f, e.name).datName }.getOrNull() } else null)
            ?: runCatching { RomIdent.identify(context, e) }.getOrNull() // アプリに入っている索引で見分ける（ファイル名が何でも）

    /** 探したのに見つからなかった印（何度も探しに行かないように） */
    private fun missFile(store: RomStore, romName: String) = File(store.thumbFile(romName).parentFile, store.saveKey(romName) + ".box.none")

    /** 自動で探しに行くか：まだ無くて、最近（7日以内）探して見つからなかったのでもない */
    fun shouldTry(store: RomStore, romName: String): Boolean {
        if (file(store, romName).exists()) return false
        val m = missFile(store, romName)
        return !m.exists() || System.currentTimeMillis() - m.lastModified() > 7L * 24 * 3600 * 1000
    }

    /** 自分で選んだ画像をボックスアートにする（縦横の比はそのまま。大きすぎる画像は 1024 に縮める） */
    fun setFromImage(context: Context, store: RomStore, romName: String, uri: android.net.Uri): Boolean {
        val bmp = pickedBitmap(context, uri) ?: return false
        if (!writePicked(bmp, file(store, romName))) return false
        missFile(store, romName).delete()
        return true
    }

    /** 自分で選んだ画像をカートリッジのラベルにする（ボックスアートと同じ形。自動で取ってきたものより先に使う） */
    fun setLabelFromImage(context: Context, store: RomStore, romName: String, uri: android.net.Uri): Boolean {
        val bmp = pickedBitmap(context, uri) ?: return false
        return writePicked(bmp, labelUserFile(store, romName))
    }

    /** 選んだ画像を読む（縦横の比はそのまま。大きすぎる画像は 1024 に縮める） */
    private fun pickedBitmap(context: Context, uri: android.net.Uri): android.graphics.Bitmap? = runCatching {
        val bytes = context.contentResolver.openInputStream(uri)?.use { it.readBytes() } ?: return null
        val o = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size, o)
        var sample = 1
        while (o.outWidth > 0 && maxOf(o.outWidth, o.outHeight) / (sample * 2) >= 1024) sample *= 2
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size, BitmapFactory.Options().apply { inSampleSize = sample })
            ?: runCatching { AvifDecode.decode(bytes) }.getOrNull() // AVIF・HEIC を読めない端末
    }.getOrNull()

    /** 読んだ画像を PNG で保存する（一時ファイルに書いてから入れ替える） */
    private fun writePicked(bmp: android.graphics.Bitmap, out: File): Boolean = runCatching {
        out.parentFile?.mkdirs()
        val tmp = File(out.path + ".tmp")
        tmp.outputStream().use { bmp.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, it) }
        if (!tmp.renameTo(out)) { out.delete(); tmp.renameTo(out) }
        out.exists()
    }.getOrDefault(false)

    /** 一覧に出す小さい画像（縦横の比はそのまま）。読み込んだものは覚えておく */
    private val cache = object : android.util.LruCache<String, android.graphics.Bitmap>(8 * 1024 * 1024) {
        override fun sizeOf(key: String, value: android.graphics.Bitmap) = value.byteCount
    }

    /** 読み込み済みなら、その絵（画面の流れを止めないように、まだなら null） */
    fun thumbCached(f: File, maxPx: Int): android.graphics.Bitmap? =
        if (!f.exists()) null else cache.get(f.absolutePath + "@" + f.lastModified() + "@" + maxPx)

    fun thumb(f: File, maxPx: Int): android.graphics.Bitmap? {
        if (!f.exists()) return null
        val key = f.absolutePath + "@" + f.lastModified() + "@" + maxPx
        cache.get(key)?.let { return it }
        val o = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(f.absolutePath, o)
        if (o.outWidth <= 0 || o.outHeight <= 0) {
            // この端末では読めない形式（AVIF など）のまま保存されていたら、アプリの中で読んで PNG に直す（v1.11.12）
            val bmp = runCatching { AvifDecode.decode(f.readBytes()) }.getOrNull() ?: return null
            runCatching { f.outputStream().use { bmp.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, it) } }
            cache.put(key, bmp)
            return bmp
        }
        var sample = 1
        while (maxOf(o.outWidth, o.outHeight) / (sample * 2) >= maxPx) sample *= 2
        val bmp = BitmapFactory.decodeFile(f.absolutePath, BitmapFactory.Options().apply { inSampleSize = sample }) ?: return null
        cache.put(key, bmp)
        return bmp
    }

    private fun system(store: RomStore, e: RomStore.RomEntry) = when (Library.platformOf(store, e)) {
        0 -> "Nintendo - Game Boy Advance"
        1 -> "Nintendo - Game Boy Color"
        else -> "Nintendo - Game Boy"
    }

    /** libretro の画像の名前：No-Intro の名前で、使えない文字は _ にする */
    fun libretroName(name: String) = name.replace(Regex("[&*/:`<>?\\\\|\"]"), "_")

    private fun enc(s: String) = URLEncoder.encode(s, "UTF-8").replace("+", "%20")

    /** 取ってこられたら true（裏のスレッドで呼ぶ） */
    fun fetch(context: Context, store: RomStore, e: RomStore.RomEntry): Boolean {
        val out = file(store, e.name)
        if (out.exists()) return true
        netFailed.set(false)
        val ok = fetchNow(context, store, e, out)
        val miss = missFile(store, e.name)
        if (ok) miss.delete() else if (netFailed.get() == true) return false // 通信できなかっただけ：次にまた探す
        else runCatching { miss.parentFile?.mkdirs(); miss.writeText(""); miss.setLastModified(System.currentTimeMillis()) }
        return ok
    }

    private fun fetchNow(context: Context, store: RomStore, e: RomStore.RomEntry, out: File): Boolean {
        // 見分けた正しい名前を先に、次にファイル名、最後に同じソフトのほかの地域の名前で探す
        val names = linkedSetOf<String>()
        val dn = datName(context, e)
        dn?.let { names += it }
        names += e.nameWithoutExtension
        dn?.let { names += RomIdent.otherRegions(context, it) }
        for (kind in listOf("Named_Boxarts", "Named_Titles")) {
            // 1. 名前がぴったり合うもの
            for (n in names) {
                if (tryGet(context, store, e, out, system(store, e), kind, libretroName(n))) return true
            }
            // 2. libretro の画像の一覧から、いちばん近い名前を探す（v1.11.11）。
            //    画像の名前は古い No-Intro の名前のままのことがあり（例：「Fushigi na」と「Fushigina」、「(SGB Enhanced)」の有無）、
            //    ぴったりでは見つからないものが多かった。GB と GBC の両方の一覧から探す
            val systems = if (Library.platformOf(store, e) == 0) listOf(system(store, e)) else listOf(system(store, e), if (system(store, e).endsWith("Color")) "Nintendo - Game Boy" else "Nintendo - Game Boy Color")
            for (sys in systems) {
                val list = runCatching { listing(context, sys, kind) }.getOrNull() ?: continue
                val best = bestMatch(list, names.toList()) ?: continue
                if (tryGet(context, store, e, out, sys, kind, best)) return true
            }
            // v1.13.0：箱の絵が libretro に無いときは、slot. の素材サーバーの立体の箱の絵（CRC でぴったり）
            if (kind == "Named_Boxarts") {
                val slot = runCatching { SlotArt.box(context, e) }.getOrNull()
                if (slot != null && SlotArt.savePng(slot, out)) return true
            }
        }
        return false
    }

    private fun tryGet(context: Context, store: RomStore, e: RomStore.RomEntry, out: File, sys: String, kind: String, name: String): Boolean {
        val url = BASE + enc(sys) + "/" + kind + "/" + enc(name) + ".png"
        // v1.11.12：libretro のサーバーに届かない・断られるときは、同じ画像を置いている GitHub（libretro-thumbnails）から取る
        val bytes = runCatching { download(url) }.getOrNull()
            ?: runCatching { download(GH_RAW + sys.replace(' ', '_') + "/master/" + kind + "/" + enc(name) + ".png") }.getOrNull()
            ?: return false
        // PNG はそのまま。AVIF を読めない端末では、アプリの中で PNG に変換して元の AVIF とキャッシュを消す
        return runCatching { AvifDecode.saveImage(context, bytes, out, store.saveKey(e.name) + ".box") }.getOrDefault(false)
    }

    /** libretro の画像の一覧（名前。.png を除く）。1 週間ごとに取り直す */
    @Synchronized
    private fun listing(context: Context, sys: String, kind: String): List<String> {
        val f = File(context.cacheDir, "thumbs_" + (sys + "_" + kind).replace(Regex("[^A-Za-z0-9]"), "_") + ".txt")
        if (f.exists() && System.currentTimeMillis() - f.lastModified() < 7L * 24 * 3600 * 1000) return f.readLines().filter { it.isNotEmpty() }
        val html = runCatching { download(BASE + enc(sys) + "/" + kind + "/") }.getOrNull()?.let { String(it, Charsets.UTF_8) }
        var names = html?.let { h ->
            Regex("href=\"([^\"]+)\\.png\"").findAll(h)
                .map { java.net.URLDecoder.decode(it.groupValues[1].replace("+", "%2B"), "UTF-8") }
                .filter { !it.contains("/") }.toList()
        } ?: emptyList()
        if (names.isEmpty()) {
            // v1.11.12：libretro のサーバーの一覧が取れないときは、GitHub の一覧（libretro-thumbnails）から
            val json = runCatching { download("https://api.github.com/repos/libretro-thumbnails/" + sys.replace(' ', '_') + "/git/trees/master?recursive=1") }
                .getOrNull()?.let { String(it, Charsets.UTF_8) }
            if (json != null) {
                val prefix = "$kind/"
                names = runCatching {
                    val tree = org.json.JSONObject(json).getJSONArray("tree")
                    (0 until tree.length()).map { tree.getJSONObject(it).optString("path") }
                        .filter { it.startsWith(prefix) && it.endsWith(".png") && it.indexOf('/', prefix.length) < 0 }
                        .map { it.removePrefix(prefix).removeSuffix(".png") }
                }.getOrDefault(emptyList())
            }
        }
        if (names.isNotEmpty()) f.writeText(names.joinToString("\n"))
        return names
    }

    private fun normTitle(n: String) = n.substringBefore(" (").lowercase(Locale.ROOT).replace(Regex("[^a-z0-9]"), "")
    private fun words(n: String) = n.replace(Regex("\\([^)]*\\)"), " ").lowercase(Locale.ROOT).split(Regex("[^a-z0-9]+")).filter { it.length > 1 }.toSet()
    private fun regions(n: String) = Regex("\\(([^)]*)\\)").findAll(n).map { it.groupValues[1] }.firstOrNull() ?: ""

    /** いちばん近い名前（題名が同じなら地域・版で選ぶ。無ければ言葉の重なり。弱ければ null） */
    private fun bestMatch(list: List<String>, wants: List<String>): String? {
        var best: String? = null
        var bestScore = 0.0
        for (want in wants) {
            val wt = normTitle(want)
            val ww = words(want)
            val wr = regions(want)
            if (wt.isEmpty()) continue
            for (n in list) {
                // 当てるかどうかの判定は、言葉の重なりそのもの（raw）で行う。地域の加点は候補の中での
                // 順位付けだけに使う（加点でしきい値を超えさせると、言葉の重なりが弱い別々のゲーム
                // ―― 例：ドラゴンクエストモンスターズ2 のルカとイル ―― を取り違えるため）
                val raw = if (normTitle(n) == wt) 2.0 else {
                    val nw = words(n)
                    val inter = ww.count { it in nw }
                    if (inter == 0) continue
                    inter.toDouble() / (ww.size + nw.size - inter)
                }
                if (raw < 0.75) continue
                var score = raw
                val nr = regions(n)
                if (wr.isNotEmpty() && nr == wr) score += 0.3
                else if (wr.contains("Japan") && nr.contains("Japan")) score += 0.2
                if (n.contains("(Beta") || n.contains("(Proto") || n.contains("(Demo")) score -= 0.2
                if (score > bestScore) { bestScore = score; best = n }
            }
        }
        return best
    }

    private fun download(url: String): ByteArray? {
        val c = URL(url).openConnection() as HttpURLConnection
        c.connectTimeout = 5000
        c.readTimeout = 15000
        c.setRequestProperty("User-Agent", "mGBA-for-Android")
        return try {
            // 画像でも一覧でも 32MB を超えることはない。際限なく読み続けて落ちないよう上限を付ける
            if (c.responseCode != 200) null else c.inputStream.use { s ->
                val out = java.io.ByteArrayOutputStream()
                val buf = ByteArray(64 * 1024)
                while (true) {
                    val n = s.read(buf)
                    if (n < 0) break
                    out.write(buf, 0, n)
                    if (out.size() > 32 * 1024 * 1024) return null
                }
                out.toByteArray()
            }
        } catch (t: java.io.IOException) {
            netFailed.set(true)
            null
        } finally {
            c.disconnect()
        }
    }
}

/**
 * セーブのまとめて書き出し・読み込み（zip）。
 * 書き出し先に Google ドライブなどを選べば、そのままクラウドに置ける。
 * Android の自動バックアップ（Google ドライブ）にも電池セーブ・チート・設定が入る（backup_rules.xml）。
 */
object SaveBackup {
    private val DIRS = listOf("saves", "states", "cheats", "patches", "scripts")

    fun export(context: Context, uri: Uri, withStates: Boolean): Int {
        var n = 0
        context.contentResolver.openOutputStream(uri)?.use { os ->
            ZipOutputStream(os).use { zip ->
                for (d in DIRS) {
                    if (d == "states" && !withStates) continue
                    val dir = File(context.filesDir, d)
                    dir.walkTopDown().filter { it.isFile }.forEach { f ->
                        zip.putNextEntry(ZipEntry(d + "/" + f.relativeTo(dir).path))
                        f.inputStream().use { it.copyTo(zip) }
                        zip.closeEntry()
                        ++n
                    }
                }
            }
        }
        return n
    }

    /** 戻すときに書き出す合計の上限（細工した zip で内部の領域を埋め尽くさないように） */
    private const val MAX_IMPORT_BYTES = 512L * 1024 * 1024

    /** zip から戻す（今のファイルは backups に退避してから上書き） */
    fun import(context: Context, uri: Uri): Int {
        var n = 0
        var total = 0L
        val stash = File(context.filesDir, "backups/before_import_" + System.currentTimeMillis()).apply { mkdirs() }
        context.contentResolver.openInputStream(uri)?.use { input ->
            ZipInputStream(input).use { zip ->
                val buf = ByteArray(64 * 1024)
                while (true) {
                    val e = zip.nextEntry ?: break
                    val top = e.name.substringBefore('/')
                    if (e.isDirectory || top !in DIRS || e.name.contains("..")) continue
                    val out = File(context.filesDir, e.name)
                    if (out.isDirectory) continue // フォルダそのものの項目（末尾に / が付いていない形）で落ちないように
                    out.parentFile?.mkdirs()
                    // まず別のファイルに書き出し、最後まで書けたときだけ今のファイルと入れ替える
                    // （途中で例外・上限超過があっても、今のセーブなどが書きかけで残らない）
                    val tmp = File(out.parentFile, out.name + ".mgbaimport")
                    var exceeded = false
                    try {
                        tmp.outputStream().use { os ->
                            while (true) {
                                val r = zip.read(buf)
                                if (r < 0) break
                                total += r
                                if (total > MAX_IMPORT_BYTES) { exceeded = true; break }
                                os.write(buf, 0, r)
                            }
                        }
                    } catch (t: Throwable) {
                        tmp.delete()
                        throw t
                    }
                    if (exceeded) {
                        tmp.delete()
                        break
                    }
                    if (out.exists()) {
                        val keep = File(stash, e.name)
                        keep.parentFile?.mkdirs()
                        out.copyTo(keep, overwrite = true)
                    }
                    if (!tmp.renameTo(out)) {
                        tmp.copyTo(out, overwrite = true)
                        tmp.delete()
                    }
                    ++n
                }
            }
        }
        return n
    }
}
