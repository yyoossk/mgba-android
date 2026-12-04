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

    fun prefs(context: Context): SharedPreferences = context.getSharedPreferences("library", Context.MODE_PRIVATE)

    fun favorites(p: SharedPreferences): Set<String> = p.getStringSet("favorites", emptySet()) ?: emptySet()

    fun toggleFavorite(p: SharedPreferences, name: String): Boolean {
        val set = HashSet(favorites(p))
        val on = !set.remove(name)
        if (on) set += name
        p.edit().putStringSet("favorites", set).apply()
        return on
    }

    fun platformOf(e: RomStore.RomEntry) = when (e.extension) {
        "gba", "agb", "mb" -> 0
        "gbc", "cgb" -> 1
        else -> 2
    }

    /** 絞り込み（名前の一部・お気に入りだけ）と並べ替え。お気に入りはいつも上 */
    fun arrange(store: RomStore, p: SharedPreferences, list: List<RomStore.RomEntry>, query: String): List<RomStore.RomEntry> {
        val fav = favorites(p)
        val onlyFav = p.getBoolean("onlyFavorites", false)
        val q = query.trim().lowercase()
        val filtered = list.filter { (q.isEmpty() || it.name.lowercase().contains(q)) && (!onlyFav || it.name in fav) }
        val byMode: Comparator<RomStore.RomEntry> = when (p.getInt("sort", SORT_RECENT)) {
            SORT_NAME -> compareBy { it.name.lowercase() }
            SORT_PLATFORM -> compareBy<RomStore.RomEntry> { platformOf(it) }.thenBy { it.name.lowercase() }
            SORT_ADDED -> compareByDescending<RomStore.RomEntry> { it.file?.lastModified() ?: 0L }.thenBy { it.name.lowercase() }
            else -> compareByDescending<RomStore.RomEntry> { store.lastPlayed(it.name) }.thenBy { it.name.lowercase() }
        }
        return filtered.sortedWith(compareBy<RomStore.RomEntry> { if (it.name in fav) 0 else 1 }.then(byMode))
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

    private fun info(context: Context, store: RomStore, name: String) =
        ShortcutInfoCompat.Builder(context, "rom:" + name.hashCode())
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
        runCatching { ShortcutManagerCompat.pushDynamicShortcut(context, info(context, store, name)) }
    }
}

/**
 * ボックスアート（パッケージの画像）を取ってくる。
 *   まず ScreenScraper の画像集（GitHub の ss-media-*。設定で選んだ種類・ROM に合う地域）、無ければ libretro の画像集から。
 *   ScreenScraper にカートリッジのラベルの画像があれば、それも取ってカートリッジ表示に使う。
 */
object BoxArt {
    private const val BASE = "https://thumbnails.libretro.com/"
    const val MANUAL = "manual"

    fun file(store: RomStore, romName: String): File = File(store.thumbFile(romName).parentFile, store.saveKey(romName) + ".box.png")

    /** カートリッジのラベル（ScreenScraper の support-texture） */
    fun labelFile(store: RomStore, romName: String): File = File(store.thumbFile(romName).parentFile, store.saveKey(romName) + ".label.png")

    /** 今の画像を、どの設定（画像の種類）で取ってきたか。manual は自分で選んだもの */
    private fun srcFile(store: RomStore, romName: String) = File(store.thumbFile(romName).parentFile, store.saveKey(romName) + ".box.src")

    fun source(store: RomStore, romName: String): String = runCatching { srcFile(store, romName).readText().trim() }.getOrDefault("")

    fun setSource(store: RomStore, romName: String, src: String) {
        runCatching { srcFile(store, romName).apply { parentFile?.mkdirs() }.writeText(src) }
    }

    /** 設定の「ボックスアートの種類」（libretro なら ScreenScraper を使わない） */
    fun wanted(context: Context): String = GameConfig.globalPrefs(context).getString("boxArtType", "box-2D") ?: "box-2D"

    /** 探したのに見つからなかった印（何度も探しに行かないように） */
    private fun missFile(store: RomStore, romName: String) = File(store.thumbFile(romName).parentFile, store.saveKey(romName) + ".box.none")

    /**
     * 自動で探しに行くか：今の設定の画像がまだ無くて、最近（7日以内）探して見つからなかったのでもない。
     * libretro の画像で間に合わせているものは、7日ごとに ScreenScraper の画像集に増えていないか見直す。
     */
    fun shouldTry(context: Context, store: RomStore, romName: String): Boolean {
        val src = source(store, romName)
        val want = wanted(context)
        val week = 7L * 24 * 3600 * 1000
        if (file(store, romName).exists()) {
            if (src == MANUAL || src == want) return false
            if (want == "libretro") return !(src.isEmpty() || src.endsWith(LR))
            if (src == want + LR) return System.currentTimeMillis() - srcFile(store, romName).lastModified() > week
            return true
        }
        val m = missFile(store, romName)
        val missFor = runCatching { m.readText().trim() }.getOrDefault("")
        return !m.exists() || missFor != want || System.currentTimeMillis() - m.lastModified() > week
    }

    /** 印：libretro の画像で間に合わせている */
    private const val LR = "|lr"

    /** 一覧に出す小さい画像（縦横の比はそのまま）。読み込んだものは覚えておく */
    private val cache = object : android.util.LruCache<String, android.graphics.Bitmap>(8 * 1024 * 1024) {
        override fun sizeOf(key: String, value: android.graphics.Bitmap) = value.byteCount
    }

    fun thumb(f: File, maxPx: Int): android.graphics.Bitmap? {
        if (!f.exists()) return null
        val key = f.absolutePath + "@" + f.lastModified() + "@" + maxPx
        cache.get(key)?.let { return it }
        val o = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(f.absolutePath, o)
        if (o.outWidth <= 0 || o.outHeight <= 0) return null
        var sample = 1
        while (maxOf(o.outWidth, o.outHeight) / (sample * 2) >= maxPx) sample *= 2
        val bmp = BitmapFactory.decodeFile(f.absolutePath, BitmapFactory.Options().apply { inSampleSize = sample }) ?: return null
        cache.put(key, bmp)
        return bmp
    }

    private fun system(e: RomStore.RomEntry) = when (Library.platformOf(e)) {
        0 -> "Nintendo - Game Boy Advance"
        1 -> "Nintendo - Game Boy Color"
        else -> "Nintendo - Game Boy"
    }

    /** libretro の画像の名前：No-Intro の名前で、使えない文字は _ にする */
    fun libretroName(name: String) = name.replace(Regex("[&*/:`<>?\\\\|\"]"), "_")

    private fun enc(s: String) = URLEncoder.encode(s, "UTF-8").replace("+", "%20")

    /** 取ってこられたら true（裏のスレッドで呼ぶ）。自分で選んだ画像はそのまま */
    fun fetch(context: Context, store: RomStore, e: RomStore.RomEntry): Boolean {
        val out = file(store, e.name)
        if (!shouldTry(context, store, e.name) && out.exists()) return true
        val want = wanted(context)
        val miss = missFile(store, e.name)
        val dat = datName(context, e)
        if (want != "libretro" && fetchScreenScraper(context, store, e, out, want, dat)) {
            miss.delete()
            setSource(store, e.name, want)
            return true
        }
        val lrSource = if (want == "libretro") want else want + LR
        // 前の画像（libretro）があれば、取り直さずにそのまま使う
        if (out.exists()) {
            setSource(store, e.name, lrSource)
            return true
        }
        val ok = fetchLibretro(e, out, dat)
        if (ok) {
            miss.delete()
            setSource(store, e.name, lrSource)
        } else {
            runCatching { miss.parentFile?.mkdirs(); miss.writeText(want); miss.setLastModified(System.currentTimeMillis()) }
        }
        return ok
    }

    /** No-Intro の DAT を取り込んでいれば、その正しい名前 */
    fun datName(context: Context, e: RomStore.RomEntry): String? =
        if (RomCheck.datCount(context) > 0) e.file?.let { f -> runCatching { RomCheck.check(context, f, e.name).datName }.getOrNull() } else null

    private fun fetchLibretro(e: RomStore.RomEntry, out: File, dat: String?): Boolean {
        val names = linkedSetOf(e.nameWithoutExtension)
        dat?.let { names += it }
        for (n in names) {
            for (kind in listOf("Named_Boxarts", "Named_Titles")) {
                val url = BASE + enc(system(e)) + "/" + kind + "/" + enc(libretroName(n)) + ".png"
                val bytes = runCatching { download(url) }.getOrNull() ?: continue
                if (BitmapFactory.decodeByteArray(bytes, 0, bytes.size) == null) continue
                out.parentFile?.mkdirs()
                out.writeBytes(bytes)
                return true
            }
        }
        return false
    }

    private fun fetchScreenScraper(context: Context, store: RomStore, e: RomStore.RomEntry, out: File, want: String, dat: String?): Boolean {
        val game = runCatching { SsMedia.findGame(context, e, dat) }.getOrNull() ?: return false
        val platform = Library.platformOf(e)
        val regions = SsMedia.regionOrder(context, e, dat)
        // カートリッジのラベル（まだ無ければ）
        val label = labelFile(store, e.name)
        if (!label.exists()) SsMedia.pick(game, "support-texture", regions)?.let { SsMedia.save(platform, it, label) }
        for (type in linkedSetOf(want, "box-2D", "box-3D", "mixrbv2", "support-2D", "sstitle", "ss")) {
            val m = SsMedia.pick(game, type, regions) ?: continue
            if (SsMedia.save(platform, m, out)) return true
        }
        return false
    }

    private fun download(url: String): ByteArray? {
        val c = URL(url).openConnection() as HttpURLConnection
        c.connectTimeout = 8000
        c.readTimeout = 15000
        c.setRequestProperty("User-Agent", "mGBA-for-Android")
        return try {
            if (c.responseCode != 200) null else c.inputStream.use { it.readBytes() }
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

    /** zip から戻す（今のファイルは backups に退避してから上書き） */
    fun import(context: Context, uri: Uri): Int {
        var n = 0
        val stash = File(context.filesDir, "backups/before_import_" + System.currentTimeMillis()).apply { mkdirs() }
        context.contentResolver.openInputStream(uri)?.use { input ->
            ZipInputStream(input).use { zip ->
                while (true) {
                    val e = zip.nextEntry ?: break
                    val top = e.name.substringBefore('/')
                    if (e.isDirectory || top !in DIRS || e.name.contains("..")) continue
                    val out = File(context.filesDir, e.name)
                    if (out.exists()) {
                        val keep = File(stash, e.name)
                        keep.parentFile?.mkdirs()
                        out.copyTo(keep, overwrite = true)
                    }
                    out.parentFile?.mkdirs()
                    out.outputStream().use { zip.copyTo(it) }
                    ++n
                }
            }
        }
        return n
    }
}
