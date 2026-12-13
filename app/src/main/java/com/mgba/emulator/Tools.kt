package com.mgba.emulator

import android.content.ContentValues
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Rect
import android.media.MediaCodec
import android.media.MediaCodecInfo
import android.media.MediaFormat
import android.media.MediaMuxer
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import android.widget.AdapterView
import android.widget.ArrayAdapter
import android.widget.EditText
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.Spinner
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AlertDialog
import java.io.File
import java.util.Locale
import kotlin.concurrent.thread

/** 写真・動画をギャラリー（Pictures/mGBA・Movies/mGBA）に保存する */
object MediaSaver {
    /** 保存できたら保存先の説明を返す */
    fun savePng(context: Context, name: String, pixels: IntArray, w: Int, h: Int, scale: Int = 1): String? {
        val bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        bmp.setPixels(pixels.map { it or (0xFF shl 24) }.toIntArray(), 0, w, 0, 0, w, h)
        val out = if (scale > 1) Bitmap.createScaledBitmap(bmp, w * scale, h * scale, false) else bmp
        return save(context, "$name.png", "image/png", Environment.DIRECTORY_PICTURES) { os -> out.compress(Bitmap.CompressFormat.PNG, 100, os) }
    }

    fun saveFile(context: Context, file: File, name: String, mime: String, dir: String): String? =
        save(context, name, mime, dir) { os -> file.inputStream().use { it.copyTo(os) } }

    /**
     * テキストを Download/mGBA に出す（ファイルアプリで見られる場所。音の診断用）。
     *   MediaStore 経由なので Android/data の制限を受けない。呼ぶたびに全体を書き直す。
     *   保存できたら保存先の説明を返す
     */
    fun publishText(context: Context, name: String, text: String): String? = runCatching {
        if (Build.VERSION.SDK_INT >= 29) {
            val resolver = context.contentResolver
            val rel = Environment.DIRECTORY_DOWNLOADS + "/mGBA/"
            var uri = findDownload(context, name, rel)
            val created = uri == null
            if (uri == null) {
                val values = ContentValues().apply {
                    put(MediaStore.MediaColumns.DISPLAY_NAME, name)
                    put(MediaStore.MediaColumns.MIME_TYPE, "text/plain")
                    put(MediaStore.MediaColumns.RELATIVE_PATH, rel)
                }
                uri = resolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values) ?: return@runCatching null
            }
            val written = try {
                val os = resolver.openOutputStream(uri, "wt")
                if (os == null) false else { os.use { it.write(text.toByteArray(Charsets.UTF_8)) }; true }
            } catch (t: Throwable) {
                false
            }
            if (!written) {
                // 今回作ったばかりの項目なら、書けなかった空の項目を残さない（前からあったファイルはそのまま）
                if (created) runCatching { resolver.delete(uri, null, null) }
                return@runCatching null
            }
            lastUri = uri
            "${Environment.DIRECTORY_DOWNLOADS}/mGBA/$name"
        } else {
            // Android 9 以前：アプリ専用のフォルダに置く（写真・動画と同じ扱い）
            val folder = File(context.getExternalFilesDir(Environment.DIRECTORY_DOWNLOADS), "mGBA").apply { mkdirs() }
            val f = File(folder, name)
            f.writeText(text)
            f.absolutePath
        }
    }.getOrNull()

    /** Download/mGBA に既にある同名ファイルの Uri（無ければ null。二重に作って名前が変わるのを防ぐ） */
    private fun findDownload(context: Context, name: String, rel: String): android.net.Uri? = runCatching {
        val proj = arrayOf(MediaStore.MediaColumns._ID)
        val sel = "${MediaStore.MediaColumns.DISPLAY_NAME}=? AND ${MediaStore.MediaColumns.RELATIVE_PATH}=?"
        context.contentResolver.query(MediaStore.Downloads.EXTERNAL_CONTENT_URI, proj, sel, arrayOf(name, rel), null)?.use { c ->
            if (c.moveToFirst()) android.content.ContentUris.withAppendedId(MediaStore.Downloads.EXTERNAL_CONTENT_URI, c.getLong(0)) else null
        }
    }.getOrNull()

    /** 最後に保存したものの場所（共有するとき用。Android 10 以降） */
    var lastUri: android.net.Uri? = null

    private fun save(context: Context, name: String, mime: String, dir: String, write: (java.io.OutputStream) -> Unit): String? = runCatching {
        lastUri = null
        if (Build.VERSION.SDK_INT >= 29) {
            val values = ContentValues().apply {
                put(MediaStore.MediaColumns.DISPLAY_NAME, name)
                put(MediaStore.MediaColumns.MIME_TYPE, mime)
                put(MediaStore.MediaColumns.RELATIVE_PATH, "$dir/mGBA")
            }
            val collection = if (dir == Environment.DIRECTORY_MOVIES) MediaStore.Video.Media.EXTERNAL_CONTENT_URI else MediaStore.Images.Media.EXTERNAL_CONTENT_URI
            val uri = context.contentResolver.insert(collection, values) ?: return@runCatching null
            // 書き込む先が開けない・書いている途中で失敗したら、書いていないのに「保存できた」ことにせず、
            // 作っただけの空の項目もギャラリーに残さない
            val written = try {
                val os = context.contentResolver.openOutputStream(uri)
                if (os == null) false else { os.use(write); true }
            } catch (t: Throwable) {
                false
            }
            if (!written) {
                runCatching { context.contentResolver.delete(uri, null, null) }
                return@runCatching null
            }
            lastUri = uri
            "$dir/mGBA/$name"
        } else {
            // Android 9 以前：アプリ専用のフォルダに置く
            val folder = File(context.getExternalFilesDir(dir), "mGBA").apply { mkdirs() }
            val f = File(folder, name)
            f.outputStream().use(write)
            f.absolutePath
        }
    }.getOrNull()

    fun stamp(): String = java.text.SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(java.util.Date())
}

/**
 * 録画（MP4：映像 H.264・音 AAC）。
 *   映像は画面写真を 2 倍に拡大して 60fps で、音はアプリが出している音をそのまま記録する。
 */
class ScreenRecorder(private val out: File, private val srcW: Int, private val srcH: Int) {
    @Volatile private var running = false
    private var worker: Thread? = null
    var error: String? = null
        private set

    fun start(): Boolean {
        if (running) return true
        running = true
        worker = thread(name = "mgba-record") { runCatching { loop() }.onFailure { error = it.message ?: it.toString() } }
        return true
    }

    fun stop() {
        running = false
        val w = worker
        worker = null
        w?.join(3000)
        // 止めきれなかったら、書きかけのファイルを「できた」ことにしない（呼び出し側は失敗として扱い、コピーしない）
        if (w != null && w.isAlive && error == null) error = "timeout"
    }

    private fun loop() {
        val w = (srcW * 2 + 15) / 16 * 16
        val h = (srcH * 2 + 15) / 16 * 16
        val video = MediaCodec.createEncoderByType(MediaFormat.MIMETYPE_VIDEO_AVC)
        val vf = MediaFormat.createVideoFormat(MediaFormat.MIMETYPE_VIDEO_AVC, w, h).apply {
            setInteger(MediaFormat.KEY_COLOR_FORMAT, MediaCodecInfo.CodecCapabilities.COLOR_FormatSurface)
            setInteger(MediaFormat.KEY_BIT_RATE, 6_000_000)
            setInteger(MediaFormat.KEY_FRAME_RATE, 60)
            setInteger(MediaFormat.KEY_I_FRAME_INTERVAL, 1)
        }
        var surfaceNew: android.view.Surface? = null
        var audioNew: MediaCodec? = null
        var muxerNew: MediaMuxer? = null
        try {
            video.configure(vf, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
            surfaceNew = video.createInputSurface()
            video.start()

            audioNew = MediaCodec.createEncoderByType(MediaFormat.MIMETYPE_AUDIO_AAC)
            val af = MediaFormat.createAudioFormat(MediaFormat.MIMETYPE_AUDIO_AAC, 48000, 2).apply {
                setInteger(MediaFormat.KEY_AAC_PROFILE, MediaCodecInfo.CodecProfileLevel.AACObjectLC)
                setInteger(MediaFormat.KEY_BIT_RATE, 160_000)
                setInteger(MediaFormat.KEY_MAX_INPUT_SIZE, 16384)
            }
            audioNew!!.configure(af, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
            audioNew!!.start()

            muxerNew = MediaMuxer(out.absolutePath, MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4)
        } catch (t: Throwable) {
            // 用意の途中で失敗したら、作りかけのコーデック・入力面・出力ファイルを解放してから投げ直す（前は残ったままだった）
            runCatching { muxerNew?.release() }
            runCatching { audioNew?.stop() }
            runCatching { audioNew?.release() }
            runCatching { surfaceNew?.release() }
            runCatching { video.stop() }
            runCatching { video.release() }
            throw t
        }
        val surface = surfaceNew!!
        val audio = audioNew!!
        val muxer = muxerNew!!
        var videoTrack = -1
        var audioTrack = -1
        var muxing = false
        val info = MediaCodec.BufferInfo()

        fun drain(codec: MediaCodec, isVideo: Boolean, endOfStream: Boolean) {
            var stalls = 0
            while (true) {
                val idx = codec.dequeueOutputBuffer(info, if (endOfStream) 10_000 else 0)
                if (idx == MediaCodec.INFO_TRY_AGAIN_LATER) {
                    if (!endOfStream) return
                    // 終わりの印がいつまでも来ないコーデックでは無限に回っていた（止める処理が終わらず、ファイルも閉じられなかった）。
                    // 約 1 秒（10 ミリ秒 × 100 回）待っても来なければ諦める
                    if (++stalls > 100) return
                    continue
                }
                if (idx < 0 && idx != MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) {
                    // 終了処理では、他の負の印（バッファー一覧の変更など）が返り続けても無限に回らないよう、同じ打ち切りで数える
                    // （進展があったときの数え直しより前に置くこと。後だと毎回 0 に戻って数えられない）
                    if (endOfStream && ++stalls > 100) return
                    continue
                }
                stalls = 0
                if (idx == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) {
                    if (isVideo) videoTrack = muxer.addTrack(codec.outputFormat) else audioTrack = muxer.addTrack(codec.outputFormat)
                    if (videoTrack >= 0 && audioTrack >= 0 && !muxing) {
                        muxer.start()
                        muxing = true
                    }
                    continue
                }
                val buf = codec.getOutputBuffer(idx)
                if (buf != null && info.size > 0 && muxing && info.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG == 0) {
                    buf.position(info.offset)
                    buf.limit(info.offset + info.size)
                    muxer.writeSampleData(if (isVideo) videoTrack else audioTrack, buf, info)
                }
                codec.releaseOutputBuffer(idx, false)
                if (info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0) return
            }
        }

        val bmp = Bitmap.createBitmap(srcW, srcH, Bitmap.Config.ARGB_8888)
        val paint = Paint().apply { isFilterBitmap = false }
        val dst = Rect(0, 0, w, h)
        val pcm = ShortArray(4096 * 2)
        val startUs = System.nanoTime() / 1000
        var samples = 0L
        NativeLib.setAudioCapture(true)
        try {
            var next = System.nanoTime()
            while (running) {
                // 映像
                NativeLib.getScreenshot()?.let { px ->
                    if (px.size >= srcW * srcH) {
                        bmp.setPixels(px, 0, srcW, 0, 0, srcW, srcH)
                        val c: Canvas = if (Build.VERSION.SDK_INT >= 23) surface.lockHardwareCanvas() else surface.lockCanvas(null)
                        c.drawColor(Color.BLACK)
                        c.drawBitmap(bmp, null, dst, paint)
                        surface.unlockCanvasAndPost(c)
                    }
                }
                // 音
                while (true) {
                    val n = NativeLib.readAudioCapture(pcm)
                    if (n <= 0) break
                    val idx = audio.dequeueInputBuffer(5_000)
                    if (idx < 0) break
                    val ib = audio.getInputBuffer(idx) ?: break
                    ib.clear()
                    val frames = minOf(n, ib.capacity() / 4)
                    for (i in 0 until frames * 2) ib.putShort(pcm[i])
                    audio.queueInputBuffer(idx, 0, frames * 4, startUs + samples * 1_000_000 / 48000, 0)
                    samples += frames
                }
                drain(video, true, false)
                drain(audio, false, false)
                next += 16_666_667L
                val wait = next - System.nanoTime()
                if (wait > 0) Thread.sleep(wait / 1_000_000, (wait % 1_000_000).toInt()) else next = System.nanoTime()
            }
        } finally {
            NativeLib.setAudioCapture(false)
            runCatching {
                video.signalEndOfInputStream()
                val idx = audio.dequeueInputBuffer(10_000)
                if (idx >= 0) audio.queueInputBuffer(idx, 0, 0, startUs + samples * 1_000_000 / 48000, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
                drain(video, true, true)
                drain(audio, false, true)
            }
            runCatching { video.stop() }
            runCatching { audio.stop() }
            video.release()
            audio.release()
            surface.release()
            if (muxing) runCatching { muxer.stop() }
            muxer.release()
        }
    }
}

/** タイル・スプライト・パレット・IO レジスタを見る */
class ViewerDialog(private val activity: androidx.appcompat.app.AppCompatActivity, private val onClose: () -> Unit) {
    private val gba = NativeLib.getPlatform() == 0
    private var page = 0
    private var bank = 0

    fun show() {
        val ctx = activity
        val d = ctx.resources.displayMetrics.density
        val root = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            setPadding((12 * d).toInt(), (8 * d).toInt(), (12 * d).toInt(), 0)
        }
        val pages = Spinner(ctx).apply {
            adapter = ArrayAdapter(ctx, android.R.layout.simple_spinner_dropdown_item, ctx.resources.getStringArray(R.array.viewer_pages))
        }
        val banks = Spinner(ctx).apply {
            adapter = ArrayAdapter(ctx, android.R.layout.simple_spinner_dropdown_item, (0 until 16).map { ctx.getString(R.string.viewer_palette_n, it) })
        }
        val image = ImageView(ctx).apply {
            adjustViewBounds = true
            scaleType = ImageView.ScaleType.FIT_START
        }
        val text = TextView(ctx).apply {
            typeface = android.graphics.Typeface.MONOSPACE
            textSize = 12f
        }
        root.addView(pages)
        root.addView(banks)
        root.addView(image, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT))
        root.addView(text)
        fun refresh() {
            banks.visibility = if (page == 0 && gba) android.view.View.VISIBLE else android.view.View.GONE
            text.text = ""
            image.setImageBitmap(null)
            when (page) {
                0 -> image.setImageBitmap(scale(tiles()))
                1 -> image.setImageBitmap(scale(sprites()))
                2 -> image.setImageBitmap(scale(palettes()))
                3 -> text.text = ioText()
            }
        }
        pages.onItemSelectedListener = object : AdapterView.OnItemSelectedListener {
            override fun onItemSelected(p: AdapterView<*>?, v: android.view.View?, pos: Int, id: Long) { page = pos; refresh() }
            override fun onNothingSelected(p: AdapterView<*>?) = Unit
        }
        banks.onItemSelectedListener = object : AdapterView.OnItemSelectedListener {
            override fun onItemSelected(p: AdapterView<*>?, v: android.view.View?, pos: Int, id: Long) { bank = pos; refresh() }
            override fun onNothingSelected(p: AdapterView<*>?) = Unit
        }
        PadDialog(ctx)
            .setTitle(R.string.menu_viewer)
            .setView(ScrollView(ctx).apply { addView(root) })
            .setPositiveButton(R.string.mem_close, null)
            .setNeutralButton(R.string.viewer_refresh, null)
            .setOnDismissListener { onClose() }
            .show().also { dlg ->
                dlg.getButton(AlertDialog.BUTTON_NEUTRAL).setOnClickListener { refresh() }
            }
    }

    private fun scale(b: Bitmap?): Bitmap? {
        b ?: return null
        val f = maxOf(1, 512 / maxOf(b.width, 1))
        return Bitmap.createScaledBitmap(b, b.width * f, b.height * f, false)
    }

    // ゲームが読み込まれていないときは null ではなく「0 件」が返る。0 件だと見る側の計算（丸め・行数）が壊れて落ちるので、空なら予備の大きさにする
    private fun colors(): IntArray = NativeLib.getPalettes()?.takeIf { it.isNotEmpty() } ?: IntArray(512)

    private fun mem(addr: Long, size: Int) = NativeLib.readMemory(addr, size) ?: ByteArray(size)

    private fun u8(b: ByteArray, i: Int) = b[i].toInt() and 0xFF

    /** 4bpp（GBA）／2bpp（GB）のタイルを並べる */
    private fun tiles(): Bitmap {
        val pal = colors()
        if (gba) {
            // 背景 64KB（2048 枚）＋スプライト 32KB（1024 枚）を 32 枚ずつ並べる
            val vram = mem(0x06000000, 0x18000)
            val count = 0x18000 / 32
            val cols = 32
            val rows = count / cols
            val bmp = Bitmap.createBitmap(cols * 8, rows * 8, Bitmap.Config.ARGB_8888)
            val px = IntArray(cols * 8 * rows * 8)
            for (t in 0 until count) {
                val obj = t >= 2048
                val base = (if (obj) 256 else 0) + bank * 16
                for (y in 0 until 8) for (x in 0 until 8) {
                    val b = u8(vram, t * 32 + y * 4 + x / 2)
                    val c = if (x and 1 == 0) b and 15 else b shr 4
                    px[((t / cols) * 8 + y) * cols * 8 + (t % cols) * 8 + x] = if (c == 0) 0xFF202020.toInt() else pal[(base + c).coerceAtMost(pal.size - 1)] or (0xFF shl 24)
                }
            }
            bmp.setPixels(px, 0, cols * 8, 0, 0, cols * 8, rows * 8)
            return bmp
        }
        val vram = mem(0x8000, 0x1800)
        val count = 384
        val cols = 16
        val rows = count / cols
        val bmp = Bitmap.createBitmap(cols * 8, rows * 8, Bitmap.Config.ARGB_8888)
        val px = IntArray(cols * 8 * rows * 8)
        for (t in 0 until count) for (y in 0 until 8) {
            val lo = u8(vram, t * 16 + y * 2)
            val hi = u8(vram, t * 16 + y * 2 + 1)
            for (x in 0 until 8) {
                val c = ((lo shr (7 - x)) and 1) or (((hi shr (7 - x)) and 1) shl 1)
                px[((t / cols) * 8 + y) * cols * 8 + (t % cols) * 8 + x] = pal[c.coerceAtMost(pal.size - 1)] or (0xFF shl 24)
            }
        }
        bmp.setPixels(px, 0, cols * 8, 0, 0, cols * 8, rows * 8)
        return bmp
    }

    /** スプライト（GBA 128 個・GB 40 個）を 1 つずつ枠に描く */
    private fun sprites(): Bitmap {
        val pal = colors()
        val cell = if (gba) 64 else 16
        val n = if (gba) 128 else 40
        val cols = if (gba) 8 else 8
        val rows = (n + cols - 1) / cols
        val bmp = Bitmap.createBitmap(cols * cell, rows * cell, Bitmap.Config.ARGB_8888)
        bmp.eraseColor(0xFF202020.toInt())
        if (gba) {
            val oam = mem(0x07000000, 1024)
            val vram = mem(0x06010000, 0x8000)
            val io = mem(0x04000000, 2)
            val oneD = u8(io, 0) and 0x40 != 0
            val sizes = arrayOf(
                arrayOf(8 to 8, 16 to 16, 32 to 32, 64 to 64),
                arrayOf(16 to 8, 32 to 8, 32 to 16, 64 to 32),
                arrayOf(8 to 16, 8 to 32, 16 to 32, 32 to 64),
            )
            for (i in 0 until n) {
                val a0 = u8(oam, i * 8) or (u8(oam, i * 8 + 1) shl 8)
                val a1 = u8(oam, i * 8 + 2) or (u8(oam, i * 8 + 3) shl 8)
                val a2 = u8(oam, i * 8 + 4) or (u8(oam, i * 8 + 5) shl 8)
                val shape = (a0 shr 14) and 3
                if (shape == 3) continue
                val (w, h) = sizes[shape][(a1 shr 14) and 3]
                val bpp8 = a0 and 0x2000 != 0
                val tile = a2 and 0x3FF
                val palBank = (a2 shr 12) and 15
                val ox = (i % cols) * cell
                val oy = (i / cols) * cell
                val tw = w / 8
                for (ty in 0 until h / 8) for (tx in 0 until tw) {
                    val t = if (oneD) tile + (ty * tw + tx) * (if (bpp8) 2 else 1) else tile + ty * 32 + tx * (if (bpp8) 2 else 1)
                    for (y in 0 until 8) for (x in 0 until 8) {
                        val c = if (bpp8) {
                            val addr = (t and 0x3FF) * 32 + y * 8 + x
                            if (addr < vram.size) u8(vram, addr) else 0
                        } else {
                            val addr = (t and 0x3FF) * 32 + y * 4 + x / 2
                            val b = if (addr < vram.size) u8(vram, addr) else 0
                            val v = if (x and 1 == 0) b and 15 else b shr 4
                            if (v == 0) 0 else palBank * 16 + v
                        }
                        val px = ox + tx * 8 + x
                        val py = oy + ty * 8 + y
                        if (c != 0 && px < bmp.width && py < bmp.height) bmp.setPixel(px, py, pal[(256 + c).coerceAtMost(pal.size - 1)] or (0xFF shl 24))
                    }
                }
            }
        } else {
            val oam = mem(0xFE00, 160)
            val vram = mem(0x8000, 0x1000)
            val lcdc = u8(mem(0xFF40, 1), 0)
            val tall = lcdc and 4 != 0
            for (i in 0 until n) {
                val tile = u8(oam, i * 4 + 2) and (if (tall) 0xFE else 0xFF)
                val attr = u8(oam, i * 4 + 3)
                val palBase = 32 + (if (attr and 0x10 != 0) 4 else 0) + (attr and 7) * 4
                val ox = (i % cols) * cell
                val oy = (i / cols) * cell
                for (y in 0 until if (tall) 16 else 8) {
                    val addr = tile * 16 + y * 2
                    val lo = u8(vram, addr)
                    val hi = u8(vram, addr + 1)
                    for (x in 0 until 8) {
                        val c = ((lo shr (7 - x)) and 1) or (((hi shr (7 - x)) and 1) shl 1)
                        if (c != 0) bmp.setPixel(ox + x + 4, oy + y, pal[(palBase + c).coerceAtMost(pal.size - 1)] or (0xFF shl 24))
                    }
                }
            }
        }
        return bmp
    }

    private fun palettes(): Bitmap {
        val pal = colors()
        val cols = 16
        val rows = (pal.size + cols - 1) / cols
        val bmp = Bitmap.createBitmap(cols * 8, rows * 8, Bitmap.Config.ARGB_8888)
        for (i in pal.indices) for (y in 0 until 7) for (x in 0 until 7) bmp.setPixel((i % cols) * 8 + x, (i / cols) * 8 + y, pal[i] or (0xFF shl 24))
        return bmp
    }

    private val gbaNames = mapOf(
        0x000 to "DISPCNT", 0x004 to "DISPSTAT", 0x006 to "VCOUNT", 0x008 to "BG0CNT", 0x00A to "BG1CNT", 0x00C to "BG2CNT", 0x00E to "BG3CNT",
        0x050 to "BLDCNT", 0x052 to "BLDALPHA", 0x060 to "SOUND1CNT_L", 0x080 to "SOUNDCNT_L", 0x082 to "SOUNDCNT_H", 0x084 to "SOUNDCNT_X",
        0x0B8 to "DMA0CNT_H", 0x0C4 to "DMA1CNT_H", 0x0D0 to "DMA2CNT_H", 0x0DC to "DMA3CNT_H",
        0x100 to "TM0CNT_L", 0x102 to "TM0CNT_H", 0x104 to "TM1CNT_L", 0x106 to "TM1CNT_H", 0x108 to "TM2CNT_L", 0x10A to "TM2CNT_H", 0x10C to "TM3CNT_L", 0x10E to "TM3CNT_H",
        0x120 to "SIODATA32_L", 0x122 to "SIODATA32_H", 0x128 to "SIOCNT", 0x12A to "SIODATA8", 0x130 to "KEYINPUT", 0x132 to "KEYCNT", 0x134 to "RCNT",
        0x200 to "IE", 0x202 to "IF", 0x204 to "WAITCNT", 0x208 to "IME",
    )
    private val gbNames = mapOf(
        0x00 to "P1", 0x01 to "SB", 0x02 to "SC", 0x04 to "DIV", 0x05 to "TIMA", 0x06 to "TMA", 0x07 to "TAC", 0x0F to "IF",
        0x10 to "NR10", 0x11 to "NR11", 0x12 to "NR12", 0x14 to "NR14", 0x24 to "NR50", 0x25 to "NR51", 0x26 to "NR52",
        0x40 to "LCDC", 0x41 to "STAT", 0x42 to "SCY", 0x43 to "SCX", 0x44 to "LY", 0x45 to "LYC", 0x47 to "BGP", 0x48 to "OBP0", 0x49 to "OBP1",
        0x4A to "WY", 0x4B to "WX", 0x4D to "KEY1", 0x4F to "VBK", 0x55 to "HDMA5", 0x68 to "BCPS", 0x6A to "OCPS", 0x70 to "SVBK", 0xFF to "IE",
    )

    private fun ioText(): String {
        val regs = NativeLib.getIoRegisters() ?: return ""
        val sb = StringBuilder()
        if (gba) {
            for (i in regs.indices) {
                val off = i * 2
                val name = gbaNames[off] ?: continue
                sb.append(String.format(Locale.US, "%08X %-12s %04X\n", 0x04000000 + off, name, regs[i] and 0xFFFF))
            }
        } else {
            for (i in regs.indices) {
                val off = if (i < 0x80) i else 0xFF
                val name = gbNames[off] ?: continue
                sb.append(String.format(Locale.US, "FF%02X %-6s %02X\n", off, name, regs[i] and 0xFF))
            }
        }
        return sb.toString()
    }
}

/**
 * 見つけたアドレス＋値を、チートファイルに書けるコードへ変える
 * （メモリ検索の MemorySearchDialog.makeCheat と同じ変換。GBA は CodeBreaker、GB は GameShark 形式。
 *   コードはチートエンジンが毎フレーム書き続けるので、保存すれば「固定」になる）
 */
internal fun memCheatCodes(gba: Boolean, addr: Long, size: Int, value: Long): List<String> {
    val codes = ArrayList<String>()
    if (gba) {
        when (size) {
            1 -> codes += String.format(Locale.US, "3%07X %04X", addr and 0x0FFFFFFF, value and 0xFF)
            2 -> codes += String.format(Locale.US, "8%07X %04X", addr and 0x0FFFFFFF, value and 0xFFFF)
            else -> {
                codes += String.format(Locale.US, "8%07X %04X", addr and 0x0FFFFFFF, value and 0xFFFF)
                codes += String.format(Locale.US, "8%07X %04X", (addr + 2) and 0x0FFFFFFF, (value shr 16) and 0xFFFF)
            }
        }
    } else {
        for (i in 0 until size) {
            val a = addr + i
            codes += String.format(Locale.US, "01%02X%02X%02X", (value shr (8 * i)) and 0xFF, a and 0xFF, (a shr 8) and 0xFF)
        }
    }
    return codes
}

/**
 * メモリビューア（基本は読み取り専用）。
 *   領域ごとに 16 進＋文字のダンプを見て、アドレスを入れて移動し、値を探す（絞り込みも）。
 *   読み出しは NativeLib.readMemory（コアの rawRead ＝ CPU から見える姿）と、検索は
 *   メモリ検索と同じ NativeLib.memSearch / memResults を使う。ビューア自体はメモリを
 *   書き換えない（memFreeze は呼ばない）。唯一の例外は検索結果から明示的に作る
 *   「チートとして保存」だけで、固定はチートファイル＋チートエンジン経由で効かせ、
 *   1 回だけの書き込みもその作成画面で確定したときだけ memWrite を 1 回呼ぶ。
 *   ポーズの状態は変えず、メニューの既定の動きに従う。
 *   更新は 500 ミリ秒ごとに今見ている 1 ページ（最大 256 バイト）だけを読み直すので、
 *   エミュレーションを止めるほどの重さにはならない。
 */
class MemoryViewerDialog(private val activity: androidx.appcompat.app.AppCompatActivity, private val cheatFile: File? = null, private val cheatLoadPath: (() -> String)? = null, private val onClose: () -> Unit) {
    private data class Region(val name: String, val start: Long, val end: Long)

    private val gba = NativeLib.getPlatform() == 0
    private val regions: List<Region> = if (gba) listOf(
        Region("BIOS", 0x00000000L, 0x00004000L),
        Region("EWRAM", 0x02000000L, 0x02040000L),
        Region("IWRAM", 0x03000000L, 0x03008000L),
        Region("I/O", 0x04000000L, 0x04000400L),
        Region(activity.getString(R.string.mv_region_palette), 0x05000000L, 0x05000400L),
        Region("VRAM", 0x06000000L, 0x06018000L),
        Region("OAM", 0x07000000L, 0x07000400L),
        Region("ROM", 0x08000000L, 0x0A000000L),
        Region(activity.getString(R.string.mv_region_saveram), 0x0E000000L, 0x0E010000L),
    ) else listOf(
        Region("ROM", 0x0000L, 0x8000L),
        Region("VRAM", 0x8000L, 0xA000L),
        Region(activity.getString(R.string.mv_region_cartram), 0xA000L, 0xC000L),
        Region("WRAM", 0xC000L, 0xE000L),
        Region("OAM", 0xFE00L, 0xFEA0L),
        Region("I/O", 0xFF00L, 0xFF80L),
        Region("HRAM", 0xFF80L, 0x10000L),
    )
    private var regionIdx = if (gba) 1 else 3 // ふだん見るのは本体 RAM（GBA = EWRAM、GB = WRAM）
    private var addr: Long = regions[regionIdx].start
    private var lastBytes: ByteArray? = null

    private var searchSize = 1
    private var searched = false
    private var resultCount = 0
    private val resultRows = ArrayList<Pair<Long, TextView>>()

    private val handler = android.os.Handler(android.os.Looper.getMainLooper())
    private var closed = false

    private fun fmtAddr(a: Long): String =
        if (gba) String.format(Locale.US, "%08X", a) else String.format(Locale.US, "%04X", a)

    /** 今の検索の大きさでアドレスの値を読む（リトルエンディアン・符号なし） */
    private fun readValue(addr: Long): Long {
        val b = NativeLib.readMemory(addr, searchSize) ?: return 0
        var v = 0L
        for (i in searchSize - 1 downTo 0) {
            val byte = if (i < b.size) b[i].toInt() and 0xFF else 0
            v = (v shl 8) or byte.toLong()
        }
        return v
    }

    fun show() {
        val ctx = activity
        val d = ctx.resources.displayMetrics.density
        val pad = (12 * d).toInt()
        val root = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(pad, pad / 2, pad, 0)
        }
        val spinner = Spinner(ctx).apply {
            adapter = ArrayAdapter(ctx, android.R.layout.simple_spinner_dropdown_item,
                regions.map { "${it.name}  ${fmtAddr(it.start)}–${fmtAddr(it.end - 1)}" })
            setSelection(regionIdx)
        }
        val addrInput = EditText(ctx).apply {
            setHint(R.string.mv_address_hint)
            inputType = android.text.InputType.TYPE_CLASS_TEXT or android.text.InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS
        }
        val goBtn = android.widget.Button(ctx).apply { setText(R.string.mv_go) }
        val addrRow = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            addView(addrInput, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
            addView(goBtn)
        }
        val prevBtn = android.widget.Button(ctx).apply { setText(R.string.mv_prev) }
        val nextBtn = android.widget.Button(ctx).apply { setText(R.string.mv_next) }
        val pageLabel = TextView(ctx).apply { gravity = android.view.Gravity.CENTER }
        val pageRow = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            addView(prevBtn)
            addView(pageLabel, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
            addView(nextBtn)
        }
        val dump = TextView(ctx).apply {
            typeface = android.graphics.Typeface.MONOSPACE
            textSize = 11.5f
        }

        lateinit var refreshDump: (Boolean) -> Unit
        refreshDump = { force ->
            val region = regions[regionIdx]
            val size = minOf(PAGE_SIZE.toLong(), region.end - addr).toInt()
            if (size > 0) {
                val bytes = NativeLib.readMemory(addr, size) ?: ByteArray(size)
                if (force || lastBytes == null || !bytes.contentEquals(lastBytes)) {
                    lastBytes = bytes
                    dump.text = dumpText(addr, bytes)
                    pageLabel.text = "${fmtAddr(addr)} – ${fmtAddr(addr + size - 1)}"
                }
            }
        }

        fun jumpTo(target: Long): Boolean {
            val idx = regions.indexOfFirst { target >= it.start && target < it.end }
            if (idx < 0) return false
            regionIdx = idx
            spinner.setSelection(idx)
            addr = target and -16L
            lastBytes = null
            refreshDump(true)
            return true
        }

        // ---- チートとして保存（検索結果から作る。この画面で明示的に確定したときだけ書く） ----
        fun cheatForm(a: Long, cur: Long) {
            val file = cheatFile ?: return
            val formPad = (16 * d).toInt()
            val form = LinearLayout(ctx).apply {
                orientation = LinearLayout.VERTICAL
                setPadding(formPad, formPad / 2, formPad, 0)
            }
            val nameInput = EditText(ctx).apply {
                setHint(R.string.cheat_name)
                setText("${fmtAddr(a)} = $cur")
                inputType = android.text.InputType.TYPE_CLASS_TEXT
            }
            val valueInput = EditText(ctx).apply {
                setHint(R.string.mv_cheat_value_hint)
                inputType = android.text.InputType.TYPE_CLASS_NUMBER
                setText(cur.toString())
            }
            val sizeLabel = TextView(ctx).apply { text = ctx.getString(R.string.mv_cheat_size, searchSize) }
            val modeGroup = android.widget.RadioGroup(ctx).apply { orientation = LinearLayout.VERTICAL }
            val freezeRadio = android.widget.RadioButton(ctx).apply {
                setText(R.string.mv_cheat_freeze)
                isChecked = true
            }
            val onceRadio = android.widget.RadioButton(ctx).apply {
                setText(R.string.mv_cheat_once)
            }
            modeGroup.addView(freezeRadio)
            modeGroup.addView(onceRadio)
            form.addView(nameInput)
            form.addView(valueInput)
            form.addView(sizeLabel)
            form.addView(modeGroup)
            val dialog = PadDialog(ctx)
                .setTitle(R.string.mv_save_cheat)
                .setView(form)
                .setPositiveButton(android.R.string.ok, null)
                .setNegativeButton(android.R.string.cancel, null)
                .create()
            dialog.setOnShowListener {
                dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
                    val v = valueInput.text.toString().toLongOrNull()
                    if (v == null) {
                        valueInput.error = ctx.getString(R.string.mem_need_value)
                        return@setOnClickListener
                    }
                    // 入れた値がチートの値になる（今メモリにある値と違っていても、入れた方を使う）
                    val name = nameInput.text.toString().trim().ifEmpty { "${fmtAddr(a)} = $v" }
                    val codes = memCheatCodes(gba, a, searchSize, v)
                    val list = CheatFile.load(file)
                    // 同じコードのチートがすでにある場合は、二重に作らない（1 回だけ書き込みもしない）
                    if (CheatFile.hasSameCodes(list, codes.joinToString("\n"))) {
                        Toast.makeText(ctx, R.string.cheat_dupe_exists, Toast.LENGTH_LONG).show()
                        dialog.dismiss()
                        return@setOnClickListener
                    }
                    if (onceRadio.isChecked) {
                        // 1 回だけ：今すぐ 1 回書き込み、エントリはオフで保存する（チート一覧でオンにすれば固定として効く）
                        NativeLib.memWrite(a, searchSize, v)
                        list += Cheat(name, codes.joinToString("\n"), false)
                        CheatFile.save(file, list)
                        Toast.makeText(ctx, R.string.mv_cheat_once_done, Toast.LENGTH_SHORT).show()
                    } else {
                        // 固定：コードとして保存し、チートエンジンに読み直させて毎フレーム書き続けさせる
                        list += Cheat(name, codes.joinToString("\n"), true)
                        CheatFile.save(file, list)
                        NativeLib.loadCheats(cheatLoadPath?.invoke() ?: file.absolutePath)
                        Toast.makeText(ctx, R.string.mem_cheat_made, Toast.LENGTH_SHORT).show()
                    }
                    dialog.dismiss()
                }
            }
            dialog.show()
        }

        // 検索結果を押したとき：チートとして保存するか、ダンプで見るか
        fun resultActions(a: Long) {
            val cur = readValue(a)
            val b = PadDialog(ctx)
                .setTitle(fmtAddr(a))
                .setMessage("${fmtAddr(a)} = $cur")
            if (cheatFile != null) b.setPositiveButton(R.string.mv_save_cheat) { _, _ -> cheatForm(a, cur) }
            b.setNeutralButton(R.string.mv_show_dump) { _, _ -> jumpTo(a) }
            b.setNegativeButton(android.R.string.cancel, null)
            b.show()
        }

        goBtn.setOnClickListener {
            val t = addrInput.text.toString().trim().removePrefix("0x").removePrefix("0X")
            val v = t.toLongOrNull(16)
            if (v == null || !jumpTo(v)) addrInput.error = ctx.getString(R.string.mv_bad_address)
        }
        prevBtn.setOnClickListener {
            val region = regions[regionIdx]
            addr = maxOf(region.start, addr - PAGE_SIZE)
            lastBytes = null
            refreshDump(true)
        }
        nextBtn.setOnClickListener {
            val region = regions[regionIdx]
            val next = addr + PAGE_SIZE
            if (next < region.end) addr = next
            lastBytes = null
            refreshDump(true)
        }
        spinner.onItemSelectedListener = object : AdapterView.OnItemSelectedListener {
            override fun onItemSelected(p: AdapterView<*>?, v: android.view.View?, pos: Int, id: Long) {
                if (pos != regionIdx) {
                    regionIdx = pos
                    addr = regions[pos].start
                    lastBytes = null
                    refreshDump(true)
                }
            }
            override fun onNothingSelected(p: AdapterView<*>?) = Unit
        }

        // ---- 値の検索（メモリ検索と同じネイティブ側の状態を使う。書き込み・固定はしない） ----
        val value = EditText(ctx).apply {
            setHint(R.string.mem_value_hint)
            inputType = android.text.InputType.TYPE_CLASS_NUMBER
        }
        val sizeGroup = android.widget.RadioGroup(ctx).apply { orientation = LinearLayout.HORIZONTAL }
        listOf(1, 2, 4).forEach { s ->
            sizeGroup.addView(android.widget.RadioButton(ctx).apply {
                text = ctx.getString(R.string.bytes_n, s)
                id = s
                isChecked = s == searchSize
            }, android.widget.RadioGroup.LayoutParams(0, android.widget.RadioGroup.LayoutParams.WRAP_CONTENT, 1f))
        }
        val status = TextView(ctx).apply { setText(R.string.mem_help) }
        val results = LinearLayout(ctx).apply { orientation = LinearLayout.VERTICAL }

        lateinit var showResults: (Int) -> Unit
        showResults = { count ->
            resultCount = count
            status.text = ctx.getString(R.string.mv_found, count)
            results.removeAllViews()
            resultRows.clear()
            if (count in 1..200) {
                val r = NativeLib.memResults(searchSize, 200)
                for (i in 0 until r.size / 2) {
                    val a = r[i * 2]
                    val cur = r[i * 2 + 1]
                    val row = TextView(ctx).apply {
                        textSize = 15f
                        typeface = android.graphics.Typeface.MONOSPACE
                        setPadding(0, pad / 2, 0, pad / 2)
                        text = "${fmtAddr(a)} = $cur"
                        isFocusable = true
                        setOnClickListener { resultActions(a) }
                    }
                    resultRows += a to row
                    results.addView(row)
                }
            }
        }

        fun search(mode: Int) {
            val v = value.text.toString().toLongOrNull()
            if ((mode == 0 || mode == 1) && v == null) {
                value.error = ctx.getString(R.string.mem_need_value)
                return
            }
            if (mode != 0 && !searched) {
                // 絞り込みは、このビューア（またはメモリ検索）で新規検索をしてから
                status.setText(R.string.mem_help)
                return
            }
            val count = NativeLib.memSearch(mode, searchSize, v ?: 0)
            searched = true
            showResults(count)
        }

        sizeGroup.setOnCheckedChangeListener { _, id ->
            if (id != searchSize) {
                // 大きさを変えたら、前回の検索の写し（ネイティブ側）はその大きさ専用なのでやり直し
                searchSize = id
                searched = false
                resultCount = 0
                resultRows.clear()
                results.removeAllViews()
                status.setText(R.string.mem_help)
            }
        }
        val grid = android.widget.GridLayout(ctx).apply { columnCount = 2 }
        val buttons = listOf(
            R.string.mem_new to 0, R.string.mem_equal to 1, R.string.mem_increased to 2,
            R.string.mem_decreased to 3, R.string.mem_changed to 4, R.string.mem_unchanged to 5,
        )
        for ((label, mode) in buttons) {
            grid.addView(com.google.android.material.button.MaterialButton(ctx).apply {
                setText(label)
                textSize = 12f
                maxLines = 2
                setOnClickListener { search(mode) }
            }, android.widget.GridLayout.LayoutParams(
                android.widget.GridLayout.spec(android.widget.GridLayout.UNDEFINED),
                android.widget.GridLayout.spec(android.widget.GridLayout.UNDEFINED, 1f)).apply {
                width = 0
                setMargins((2 * d).toInt(), 0, (2 * d).toInt(), 0)
            })
        }

        root.addView(spinner)
        root.addView(addrRow)
        root.addView(pageRow)
        root.addView(dump)
        root.addView(value)
        root.addView(sizeGroup)
        root.addView(grid)
        root.addView(status)
        root.addView(results)

        // 500 ミリ秒ごとの更新：今のページ（最大 256 バイト）と、表示中の検索結果の値だけ
        val tick = object : Runnable {
            override fun run() {
                if (closed) return
                refreshDump(false)
                if (resultRows.isNotEmpty()) {
                    val r = NativeLib.memResults(searchSize, 200)
                    val now = HashMap<Long, Long>()
                    for (i in 0 until r.size / 2) now[r[i * 2]] = r[i * 2 + 1]
                    for ((a, row) in resultRows) {
                        val cur = now[a] ?: continue
                        val t = "${fmtAddr(a)} = $cur"
                        if (row.text.toString() != t) row.text = t
                    }
                }
                handler.postDelayed(this, REFRESH_MS)
            }
        }

        PadDialog(ctx)
            .setTitle(R.string.menu_memview)
            .setView(ScrollView(ctx).apply { addView(root) })
            .setPositiveButton(R.string.mem_close, null)
            .setOnDismissListener {
                closed = true
                handler.removeCallbacksAndMessages(null)
                onClose()
            }
            .show()
        refreshDump(true)
        handler.postDelayed(tick, REFRESH_MS)
    }

    private fun dumpText(base: Long, bytes: ByteArray): String {
        val sb = StringBuilder()
        var i = 0
        while (i < bytes.size) {
            val n = minOf(16, bytes.size - i)
            sb.append(fmtAddr(base + i)).append("  ")
            for (j in 0 until 16) {
                if (j < n) sb.append(String.format(Locale.US, "%02X ", bytes[i + j].toInt() and 0xFF))
                else sb.append("   ")
            }
            sb.append(" |")
            for (j in 0 until n) {
                val c = bytes[i + j].toInt() and 0xFF
                sb.append(if (c in 0x20..0x7E) c.toChar() else '.')
            }
            sb.append("|\n")
            i += 16
        }
        return sb.toString()
    }

    private companion object {
        const val PAGE_SIZE = 256
        const val REFRESH_MS = 500L
    }
}

/** ゲームパッドごとに 1P〜4P を分ける（スーパーゲームボーイの多人数用） */
class MultiPad {
    private val players = LinkedHashMap<Int, Int>()
    private val keys = IntArray(4)

    /** その機器が何 P か（初めて押した順に 0〜3） */
    fun playerOf(deviceId: Int): Int = players.getOrPut(deviceId) { players.size.coerceAtMost(3) }

    fun set(player: Int, bit: Int, down: Boolean): Int {
        keys[player] = if (down) keys[player] or bit else keys[player] and bit.inv()
        return keys[player]
    }

    fun setAxis(player: Int, axisBits: Int): Int {
        val dir = NativeLib.KEY_UP or NativeLib.KEY_DOWN or NativeLib.KEY_LEFT or NativeLib.KEY_RIGHT
        keys[player] = (keys[player] and dir.inv()) or axisBits
        return keys[player]
    }

    fun reset() {
        keys.fill(0)
        for (p in 1..3) NativeLib.setSgbKeys(p, 0)
    }
}

/** 画像を白黒にしてポケットカメラに渡す（カメラの代わり） */
object CameraImage {
    fun gray(src: Bitmap, tw: Int, th: Int): ByteArray {
        // 縦横比を合わせて真ん中を切り抜く
        val scale = minOf(src.width.toFloat() / tw, src.height.toFloat() / th)
        val offX = (src.width - tw * scale) / 2
        val offY = (src.height - th * scale) / 2
        val out = ByteArray(tw * th)
        for (y in 0 until th) for (x in 0 until tw) {
            val c = src.getPixel((offX + x * scale).toInt().coerceIn(0, src.width - 1), (offY + y * scale).toInt().coerceIn(0, src.height - 1))
            val g = (Color.red(c) * 299 + Color.green(c) * 587 + Color.blue(c) * 114) / 1000
            out[y * tw + x] = g.toByte()
        }
        return out
    }
}
