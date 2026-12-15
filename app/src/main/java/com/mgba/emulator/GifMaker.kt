package com.mgba.emulator

import android.content.Context
import android.graphics.Bitmap
import android.media.MediaMetadataRetriever
import java.io.File
import java.io.FileOutputStream

/**
 * 録画（MP4）からアニメーション GIF を作る。
 * フレームの取り出しは端末の MediaMetadataRetriever、符号化は GifEncoder（どちらも追加ライブラリ無し）。
 * 出力は一時ファイル（キャッシュ）で、保存は呼び出し側が MediaSaver で行う。
 * 条件：12fps・最大 10 秒・幅は最大 640（半分指定のときは元の半分）。長い録画でも
 * 指定した区間だけを対象にするので、メモリにはフレームを丸ごと持たず2回に分けて読む
 * （1回目で大きさを決め、2回目で取りながら書く、ではなく、フレーム数が最大でも
 * 120 枚に収まるため、一度集めてから GifEncoder の共通パレットで書く）。
 */
object GifMaker {
    const val FPS = 12
    const val MAX_SECONDS = 10.0
    const val MAX_WIDTH = 640

    /**
     * GIF を作る。進み具合は (済んだフレーム数, 全部のフレーム数) で知らせる。
     * 中止（cancelled が true を返した）・失敗は null
     */
    fun make(
        context: Context,
        movie: MovieStore.Movie,
        startSec: Double,
        lengthSec: Double,
        halfSize: Boolean,
        progress: (Int, Int) -> Unit,
        cancelled: () -> Boolean,
    ): File? {
        val retriever = MediaMetadataRetriever()
        try {
            when {
                movie.file != null -> retriever.setDataSource(movie.file.absolutePath)
                movie.uri != null -> retriever.setDataSource(context, movie.uri)
                else -> return null
            }
            val durationMs = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull() ?: -1L
            val start = startSec.coerceAtLeast(0.0)
            var len = lengthSec.coerceIn(0.5, MAX_SECONDS)
            if (durationMs > 0) {
                val remain = durationMs / 1000.0 - start
                if (remain <= 0.1) return null
                len = minOf(len, remain)
            }
            val count = (len * FPS).toInt().coerceIn(1, (MAX_SECONDS * FPS).toInt())
            val frames = ArrayList<Bitmap>()
            var targetW = -1
            var targetH = -1
            for (i in 0 until count) {
                if (cancelled()) return null
                val tUs = ((start + i.toDouble() / FPS) * 1_000_000).toLong()
                val frame = runCatching {
                    retriever.getFrameAtTime(tUs, MediaMetadataRetriever.OPTION_CLOSEST_SYNC)
                }.getOrNull() ?: continue
                if (targetW < 0) {
                    var w = frame.width
                    if (halfSize) w = maxOf(1, w / 2)
                    if (w > MAX_WIDTH) w = MAX_WIDTH
                    targetW = w
                    targetH = maxOf(1, (frame.height * (w.toFloat() / frame.width)).toInt())
                }
                val scaled = if (frame.width == targetW && frame.height == targetH) frame
                    else Bitmap.createScaledBitmap(frame, targetW, targetH, true)
                frames += scaled
                progress(frames.size, count)
            }
            if (frames.isEmpty()) return null
            val out = File(context.cacheDir, "gif_" + movie.name.removeSuffix(".mp4") + ".gif")
            val ok = runCatching {
                FileOutputStream(out).use { GifEncoder.encode(frames, 1000 / FPS, it) }
            }.getOrDefault(false)
            return if (ok) out else null
        } catch (t: Throwable) {
            return null
        } finally {
            runCatching { retriever.release() }
        }
    }
}
