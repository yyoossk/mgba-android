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
            val coder = runCatching { cls.getConstructor().newInstance() }.getOrNull()
                ?: runCatching {
                    val c = cls.constructors.minByOrNull { it.parameterTypes.size } ?: return@runCatching null
                    c.newInstance(*c.parameterTypes.map { defaultOf(it) }.toTypedArray())
                }.getOrNull()
                ?: continue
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

    private fun toArgb(b: Bitmap): Bitmap =
        if (b.config == Bitmap.Config.ARGB_8888) b else b.copy(Bitmap.Config.ARGB_8888, false) ?: b
}
