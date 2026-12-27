package com.mgba.emulator

import android.graphics.Bitmap
import android.util.Log
import java.lang.reflect.Modifier

/**
 * AVIF を読めない端末（Android 11 以前など）のための読み込み。
 *   アプリに入れた AVIF の部品（avif-coder）の HeifCoder().decode(バイト列) を使う。
 *   部品の版でクラスの場所や引数が変わっても動くように、名前で探して呼ぶ。
 */
object AvifDecode {
    private val names = listOf(
        "com.radzivon.bartoshyk.avif.coder.HeifCoder",
        "io.github.awxkee.avif.coder.HeifCoder",
        "com.awxkee.avif.coder.HeifCoder",
    )

    /** 部品の実体を作る（引数なし、無ければ一番引数の少ないコンストラクタに既定値を渡す） */
    private fun newCoder(cls: Class<*>): Any? =
        runCatching { cls.getConstructor().newInstance() }.getOrNull()
            ?: runCatching {
                val c = cls.constructors.minByOrNull { it.parameterTypes.size } ?: return@runCatching null
                c.newInstance(*c.parameterTypes.map { defaultOf(it) }.toTypedArray())
            }.getOrNull()

    /** 列挙の引数の既定値（DEFAULT、無ければ FIT、無ければ先頭の値） */
    private fun enumDefault(t: Class<*>): Any? {
        val consts = runCatching { t.enumConstants }.getOrNull() ?: return null
        fun nameOf(c: Any) = runCatching { t.getMethod("name").invoke(c) as? String }.getOrNull()
        return consts.firstOrNull { nameOf(it) == "DEFAULT" }
            ?: consts.firstOrNull { nameOf(it) == "FIT" }
            ?: consts.firstOrNull()
    }

    private fun defaultOf(t: Class<*>): Any? = when (t) {
        java.lang.Boolean.TYPE -> false
        java.lang.Integer.TYPE -> 0
        java.lang.Long.TYPE -> 0L
        java.lang.Float.TYPE -> 0f
        java.lang.Double.TYPE -> 0.0
        java.lang.Short.TYPE -> 0.toShort()
        java.lang.Byte.TYPE -> 0.toByte()
        java.lang.Character.TYPE -> 0.toChar()
        else -> null
    }

    fun decode(bytes: ByteArray): Bitmap? {
        for (n in names) {
            val cls = runCatching { Class.forName(n) }.getOrNull() ?: continue
            val coder = newCoder(cls) ?: continue
            // decode(ByteArray) そのもの
            cls.methods.firstOrNull { it.name == "decode" && it.parameterTypes.size == 1 && it.parameterTypes[0] == ByteArray::class.java }?.let { m ->
                (runCatching { m.invoke(coder, bytes) }.getOrNull() as? Bitmap)?.let { return toArgb(it) }
            }
            // 省略できる引数があるとき（Kotlin の decode$default）
            cls.declaredMethods.firstOrNull {
                it.name == "decode\$default" && Modifier.isStatic(it.modifiers) && it.parameterTypes.size >= 4 && it.parameterTypes[1] == ByteArray::class.java
            }?.let { m ->
                val p = m.parameterTypes
                val count = p.size - 3 // 受け手・印・最後の 1 つを除いた引数の数
                val mask = ((1 shl count) - 1) and 1.inv()
                val args = Array<Any?>(p.size) { i -> defaultOf(p[i]) }
                args[0] = coder; args[1] = bytes; args[p.size - 2] = mask; args[p.size - 1] = null
                (runCatching { m.isAccessible = true; m.invoke(null, *args) }.getOrNull() as? Bitmap)?.let { return toArgb(it) }
            }
            Log.w("mGBA", "AVIF の部品は見つかったが読めなかった: $n")
        }
        return null
    }

    /** 画像の寸法だけを読む（部品の getSize。デコードはしない）。読めなければ null */
    fun imageSize(bytes: ByteArray): Pair<Int, Int>? {
        for (n in names) {
            val cls = runCatching { Class.forName(n) }.getOrNull() ?: continue
            val coder = newCoder(cls) ?: continue
            val m = cls.methods.firstOrNull {
                it.name == "getSize" && it.parameterTypes.size == 1 && it.parameterTypes[0] == ByteArray::class.java
            } ?: continue
            val size = runCatching { m.invoke(coder, bytes) }.getOrNull() ?: continue
            val w = runCatching { size.javaClass.getMethod("getWidth").invoke(size) as? Int }.getOrNull() ?: continue
            val h = runCatching { size.javaClass.getMethod("getHeight").invoke(size) as? Int }.getOrNull() ?: continue
            if (w > 0 && h > 0) return w to h
        }
        return null
    }

    /**
     * 縮小読み（部品の decodeSampled。縦横の比はそのまま、指定した寸法に収まる大きさで読む）。
     * 戻り値の2つ目は「縮小読みの受け口が見つかったか」（失敗とは別に、部品の版に受け口自体が
     * 無い場合だけ false になる）
     */
    private fun decodeSampled(bytes: ByteArray, width: Int, height: Int): Pair<Bitmap?, Boolean> {
        var found = false
        for (n in names) {
            val cls = runCatching { Class.forName(n) }.getOrNull() ?: continue
            val coder = newCoder(cls) ?: continue
            // decodeSampled(ByteArray, int, int, 列挙, 列挙, 列挙) そのもの
            cls.methods.firstOrNull {
                it.name == "decodeSampled" && it.parameterTypes.size == 6 &&
                    it.parameterTypes[0] == ByteArray::class.java &&
                    it.parameterTypes[1] == Integer.TYPE && it.parameterTypes[2] == Integer.TYPE
            }?.let { m ->
                found = true
                val args = arrayOfNulls<Any>(6)
                args[0] = bytes; args[1] = width; args[2] = height
                for (i in 3 until 6) args[i] = enumDefault(m.parameterTypes[i])
                if (args.all { it != null }) {
                    (runCatching { m.invoke(coder, *args) }.getOrNull() as? Bitmap)?.let { return toArgb(it) to true }
                }
            }
            // 省略できる引数があるとき（Kotlin の decodeSampled$default）
            cls.declaredMethods.firstOrNull {
                it.name == "decodeSampled\$default" && Modifier.isStatic(it.modifiers) && it.parameterTypes.size == 9 &&
                    it.parameterTypes[1] == ByteArray::class.java &&
                    it.parameterTypes[2] == Integer.TYPE && it.parameterTypes[3] == Integer.TYPE
            }?.let { m ->
                found = true
                val p = m.parameterTypes
                val args = Array<Any?>(p.size) { i -> defaultOf(p[i]) }
                args[0] = coder; args[1] = bytes; args[2] = width; args[3] = height
                args[p.size - 2] = 0b111000 // 色設定・縮小方法・品質の3つだけ省略して既定値にする
                args[p.size - 1] = null
                (runCatching { m.isAccessible = true; m.invoke(null, *args) }.getOrNull() as? Bitmap)?.let { return toArgb(it) to true }
            }
        }
        return null to found
    }

    /**
     * 大きすぎる画像は maxPx に収まる大きさへ縮小して読む。全解像度のまま読むと、端末のメモリに
     * 収まる寸法でも読み込みに秒単位かかり、大きな PNG への書き戻しも起きるため。
     * 寸法が分からない場合と、もともと maxPx に収まる大きさの場合は通常の decode と同じ。
     */
    fun decodeBounded(bytes: ByteArray, maxPx: Int): Bitmap? {
        val size = imageSize(bytes) ?: return decode(bytes)
        val longest = maxOf(size.first, size.second)
        if (longest <= maxPx) return decode(bytes)
        val scale = maxPx.toDouble() / longest
        val w = maxOf(1, (size.first * scale).toInt())
        val h = maxOf(1, (size.second * scale).toInt())
        val (bmp, found) = decodeSampled(bytes, w, h)
        if (bmp != null) return bmp
        // 縮小読みの受け口自体が無い部品の版では通常読みに倒す。受け口があるのに失敗したら null のまま
        return if (found) null else decode(bytes)
    }

    /**
     * 取ってきた画像を保存する。PNG などはそのまま。AVIF は、いったんキャッシュに置いて PNG に変換し
     * （Android が読めない古いスマホなどでは、アプリに入れた部品で読む）、元の AVIF とキャッシュを消す
     */
    fun saveImage(context: android.content.Context, bytes: ByteArray, out: java.io.File, key: String): Boolean {
        out.parentFile?.mkdirs()
        val o = android.graphics.BitmapFactory.Options().apply { inJustDecodeBounds = true }
        android.graphics.BitmapFactory.decodeByteArray(bytes, 0, bytes.size, o)
        val avif = o.outMimeType?.contains("avif") == true || o.outMimeType?.contains("heif") == true || o.outMimeType?.contains("heic") == true
        if (o.outWidth > 0 && !avif) {
            val tmp = java.io.File(out.path + ".avifdecode.tmp")
            tmp.writeBytes(bytes)
            return tmp.renameTo(out) || run { out.delete(); tmp.renameTo(out) }
        }
        val dl = java.io.File(context.cacheDir, "image_dl").apply { mkdirs() }
        val src = java.io.File(dl, key.replace(Regex("[\\\\/:*?\"<>|]"), "_") + "_" + Thread.currentThread().id + ".avif")
        try {
            src.writeBytes(bytes)
            val bmp = android.graphics.BitmapFactory.decodeFile(src.path) ?: decode(src.readBytes()) ?: return false
            val tmp = java.io.File(out.path + ".avifdecode.tmp")
            // バッファを挟む（共有ストレージ（FUSE 経由）では、バッファ無しの
            // 書き込みは回数分だけ経由の費用が乗る。書かれる中身は同じ）
            java.io.BufferedOutputStream(tmp.outputStream()).use { bmp.compress(Bitmap.CompressFormat.PNG, 100, it) }
            bmp.recycle()
            return tmp.renameTo(out) || run { out.delete(); tmp.renameTo(out) }
        } finally {
            // v1.11.12：自分のファイルだけ消す（前はフォルダごと消していて、4 本同時に取っているほかの画像まで消え、
            // ボックスアートの多くが「見つからなかった」扱いになって 7 日間取り直されなかった）
            src.delete()
        }
    }

    private fun toArgb(b: Bitmap): Bitmap =
        if (b.config == Bitmap.Config.ARGB_8888) b else b.copy(Bitmap.Config.ARGB_8888, false) ?: b
}
