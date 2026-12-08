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

/** ボックスアート（パッケージの画像）を libretro の画像集から取ってくる */
object BoxArt {
    private const val BASE = "https://thumbnails.libretro.com/"

    fun file(store: RomStore, romName: String): File = File(store.thumbFile(romName).parentFile, store.saveKey(romName) + ".box.png")

    /** カートリッジのラベル（CartLabels が取ってくる。カートリッジ表示に使う） */
    fun labelFile(store: RomStore, romName: String): File = File(store.thumbFile(romName).parentFile, store.saveKey(romName) + ".label.png")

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
    fun setFromImage(context: Context, store: RomStore, romName: String, uri: android.net.Uri): Boolean = runCatching {
        val bytes = context.contentResolver.openInputStream(uri)?.use { it.readBytes() } ?: return false
        val o = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size, o)
        var sample = 1
        while (o.outWidth > 0 && maxOf(o.outWidth, o.outHeight) / (sample * 2) >= 1024) sample *= 2
        val bmp = BitmapFactory.decodeByteArray(bytes, 0, bytes.size, BitmapFactory.Options().apply { inSampleSize = sample })
            ?: runCatching { AvifDecode.decode(bytes) }.getOrNull() // AVIF・HEIC を読めない端末
            ?: return false
        val out = file(store, romName)
        out.parentFile?.mkdirs()
        val tmp = File(out.path + ".tmp")
        tmp.outputStream().use { bmp.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, it) }
        if (!tmp.renameTo(out)) { out.delete(); tmp.renameTo(out) }
        missFile(store, romName).delete()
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

    /** 取ってこられたら true（裏のスレッドで呼ぶ） */
    fun fetch(context: Context, store: RomStore, e: RomStore.RomEntry): Boolean {
        val out = file(store, e.name)
        if (out.exists()) return true
        val ok = fetchNow(context, store, e, out)
        val miss = missFile(store, e.name)
        if (ok) miss.delete() else runCatching { miss.parentFile?.mkdirs(); miss.writeText(""); miss.setLastModified(System.currentTimeMillis()) }
        return ok
    }

    private fun fetchNow(context: Context, store: RomStore, e: RomStore.RomEntry, out: File): Boolean {
        // 見分けた正しい名前を先に、次にファイル名、最後に同じソフトのほかの地域の名前で探す
        val names = linkedSetOf<String>()
        val dn = datName(context, e)
        dn?.let { names += it }
        names += e.nameWithoutExtension
        dn?.let { names += RomIdent.otherRegions(context, it) }
        for (n in names) {
            for (kind in listOf("Named_Boxarts", "Named_Titles")) {
                val url = BASE + enc(system(e)) + "/" + kind + "/" + enc(libretroName(n)) + ".png"
                val bytes = runCatching { download(url) }.getOrNull() ?: continue
                // PNG はそのまま。AVIF を読めない端末では、アプリの中で PNG に変換して元の AVIF とキャッシュを消す
                if (runCatching { AvifDecode.saveImage(context, bytes, out, store.saveKey(e.name) + ".box") }.getOrDefault(false)) return true
            }
        }
        return false
    }

    private fun download(url: String): ByteArray? {
        val c = URL(url).openConnection() as HttpURLConnection
        c.connectTimeout = 5000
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
