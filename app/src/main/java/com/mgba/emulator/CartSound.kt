package com.mgba.emulator

import android.content.Context
import java.io.File
import java.io.RandomAccessFile
import java.util.Random
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sign
import kotlin.math.sin

/** カートリッジの音：送ったときの「カチッ」、差し込んだときの「ガチャン」（その場で作る） */
object CartSound {
    fun file(context: Context, which: Int): File {
        val f = File(context.cacheDir, "cart_sound_$which.wav")
        if (f.exists() && f.length() > 44) return f
        val rate = 22050
        val n = if (which == 0) (rate * 0.03).toInt() else (rate * 0.22).toInt()
        val pcm = ShortArray(n)
        val r = Random(7L + which)
        for (i in 0 until n) {
            val t = i / rate.toFloat()
            val s = if (which == 0) {
                (r.nextFloat() * 2 - 1) * exp(-t * 260f) * 0.6f + sin(2 * Math.PI * 2400 * t).toFloat() * exp(-t * 400f) * 0.3f
            } else {
                val thump = sin(2 * Math.PI * (110 - 40 * t) * t).toFloat() * exp(-t * 18f) * 0.8f
                val click = (r.nextFloat() * 2 - 1) * exp(-t * 90f) * 0.5f
                val click2 = if (t > 0.06f) (r.nextFloat() * 2 - 1) * exp(-(t - 0.06f) * 120f) * 0.35f else 0f
                thump + click + click2
            }
            pcm[i] = (s.coerceIn(-1f, 1f) * 30000).toInt().toShort()
        }
        RandomAccessFile(f, "rw").use { o ->
            o.setLength(0)
            fun i32(v: Int) { o.write(byteArrayOf(v.toByte(), (v shr 8).toByte(), (v shr 16).toByte(), (v shr 24).toByte())) }
            fun i16(v: Int) { o.write(byteArrayOf(v.toByte(), (v shr 8).toByte())) }
            o.write("RIFF".toByteArray()); i32(36 + n * 2); o.write("WAVE".toByteArray())
            o.write("fmt ".toByteArray()); i32(16); i16(1); i16(1); i32(rate); i32(rate * 2); i16(2); i16(16)
            o.write("data".toByteArray()); i32(n * 2)
            val bytes = ByteArray(n * 2)
            for (i in 0 until n) { bytes[i * 2] = pcm[i].toByte(); bytes[i * 2 + 1] = (pcm[i].toInt() shr 8).toByte() }
            o.write(bytes)
        }
        return f
    }
}
