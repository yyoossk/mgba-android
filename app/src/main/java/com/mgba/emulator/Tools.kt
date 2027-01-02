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

    /** ゲーム名などをファイル名に使える形にする（区切り・禁止文字は _ に置き、長すぎる場合は切る） */
    fun fileNamePart(title: String): String {
        val cleaned = title.map { c -> if (c in "\\/:*?\"<>|" || c.code < 0x20) '_' else c }
            .joinToString("").trim().trim('.')
        return cleaned.take(80).trimEnd().ifEmpty { "mgba" }
    }

    /** 既にできている画像を、そのまま PNG で保存する（savePng と同じ保存先・同じ圧縮） */
    fun saveBitmap(context: Context, name: String, bmp: Bitmap): String? =
        save(context, "$name.png", "image/png", Environment.DIRECTORY_PICTURES) { os -> bmp.compress(Bitmap.CompressFormat.PNG, 100, os) }

    /**
     * 画面写真の右下の隅に、ゲーム名と日時を小さく焼き込む（設定がオンのときだけ、撮る瞬間に）。
     * 文字は白に黒の影で、どんな画面でも読めるようにする。大きさは画像の幅の約 3%
     */
    fun drawStamp(bmp: Bitmap, title: String, when_: java.util.Date) {
        val text = title + "  " + java.text.SimpleDateFormat("yyyy/MM/dd HH:mm", Locale.US).format(when_)
        val paint = Paint().apply {
            color = Color.WHITE
            isAntiAlias = true
            textSize = (bmp.width * 0.03f).coerceIn(10f, 96f)
            textAlign = Paint.Align.RIGHT
            setShadowLayer(textSize * 0.12f, 0f, 0f, Color.BLACK)
        }
        val pad = paint.textSize * 0.5f
        Canvas(bmp).drawText(text, bmp.width - pad, bmp.height - pad, paint)
    }
}

/**
 * 録画（MP4：映像 H.264・音 AAC）。
 *   映像は画面写真を 2 倍に拡大して 60fps で、音はアプリが出している音をそのまま記録する。
 */
class ScreenRecorder(private val out: File, private val srcW: Int, private val srcH: Int) {
    @Volatile private var running = false
    private var worker: Thread? = null
    @Volatile var error: String? = null
        private set
    // 用意（エンコーダーと muxer の構成）が終わった時点で下りる印。用意が成功したかどうかは prepared で分かる
    private val preparedLatch = java.util.concurrent.CountDownLatch(1)
    @Volatile var prepared = false
        private set

    fun start(): Boolean {
        if (running) return true
        running = true
        worker = thread(name = "mgba-record") {
            try { loop() } catch (t: Throwable) { error = t.message ?: t.toString() } finally { preparedLatch.countDown() }
        }
        return true
    }

    /** 用意が終わるまで待ち、用意が成功したかを返す。用意に失敗した場合は error に理由が入っている */
    fun awaitPrepared(timeoutMs: Long): Boolean {
        preparedLatch.await(timeoutMs, java.util.concurrent.TimeUnit.MILLISECONDS)
        return prepared && error == null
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
        // ここまで来たら用意は成功。開始の知らせを待っている呼び出し側へ知らせる
        prepared = true
        preparedLatch.countDown()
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
 * バイト列パターンの読み取り：「3F A0 ?? C1」のような 16 進（? はその桁だけ何でもよい）。
 * 空白は区切りとして無視する。空白を除いて奇数桁・長すぎ・16 進でも ? でもない文字があれば null。
 * 戻り値は（バイト列, マスク）。マスクは桁ごとに効き、1 の桁だけを比べる。パターンは最大 32 バイト
 */
internal fun parseBytePattern(text: String): Pair<ByteArray, ByteArray>? {
    val s = text.filter { !it.isWhitespace() }
    if (s.isEmpty() || s.length % 2 != 0 || s.length > 64) return null
    val bytes = ByteArray(s.length / 2)
    val mask = ByteArray(s.length / 2)
    for (i in bytes.indices) {
        var b = 0
        var m = 0
        for (n in 0..1) {
            val c = s[i * 2 + n]
            if (c == '?') continue
            val v = c.digitToIntOrNull(16) ?: return null
            val shift = (1 - n) * 4
            b = b or (v shl shift)
            m = m or (0xF shl shift)
        }
        bytes[i] = b.toByte()
        mask[i] = m.toByte()
    }
    return bytes to mask
}

/** data の中でパターンに合う位置（data 先頭からのずれ）の一覧。重なる一致も全て返す */
internal fun findBytePattern(data: ByteArray, pattern: ByteArray, mask: ByteArray): List<Int> {
    if (pattern.isEmpty() || data.size < pattern.size) return emptyList()
    val out = ArrayList<Int>()
    val last = data.size - pattern.size
    var i = 0
    while (i <= last) {
        var ok = true
        for (j in pattern.indices) {
            val mk = mask[j].toInt() and 0xFF
            if ((data[i + j].toInt() and mk) != (pattern[j].toInt() and mk)) { ok = false; break }
        }
        if (ok) out += i
        i++
    }
    return out
}

/**
 * 領域 [start, end) を read で少しずつ読み、パターンに合うアドレスの一覧（昇順）を返す。
 *   read は（アドレス, 大きさ）→ その場所のバイト列（読めなければ null。その塊は飛ばす）。
 *   塊の境目にまたがる一致も拾うため、前の塊の末尾（パターンの長さ−1 バイト）を次の塊へ重ねる。
 *   maxMatches に達したらそこで止め、戻り値の 2 つ目（打ち切り）が true になる。
 *   shouldContinue が false を返したら打ち切る（結果はそこまでの分。打ち切りとは数えない）
 */
internal fun scanRegionForPattern(
    read: (Long, Int) -> ByteArray?,
    start: Long,
    end: Long,
    pattern: ByteArray,
    mask: ByteArray,
    maxMatches: Int,
    shouldContinue: () -> Boolean = { true },
): Pair<List<Long>, Boolean> {
    val out = ArrayList<Long>()
    if (pattern.isEmpty() || end <= start) return out to false
    val chunk = 16 * 1024
    var pos = start
    var tail = ByteArray(0) // 前の塊の末尾（境目またぎ用）
    while (pos < end) {
        if (!shouldContinue()) return out to false
        val want = minOf(chunk.toLong(), end - pos).toInt()
        val data = read(pos, want)
        if (data != null && data.isNotEmpty()) {
            val joined = if (tail.isEmpty()) data else tail + data
            val base = pos - tail.size
            for (off in findBytePattern(joined, pattern, mask)) {
                val a = base + off
                if (a >= start && (out.isEmpty() || out.last() < a)) {
                    out += a
                    if (out.size >= maxMatches) return out to true
                }
            }
            val keep = minOf(pattern.size - 1, joined.size)
            tail = joined.copyOfRange(joined.size - keep, joined.size)
        } else {
            tail = ByteArray(0)
        }
        pos += want
    }
    return out to false
}

/**
 * 書き込み用の値の解釈（10 進・符号なし）。大きさ（1・2・4 バイト）に収まらない値や、
 * 数として読めないものは null。memWrite は大きさごとにその幅で書くので、
 * ここで範囲を確かめてから渡す（黙って切り捨てない）
 */
internal fun parseWriteValue(text: String, size: Int): Long? {
    val v = text.trim().toLongOrNull() ?: return null
    if (v < 0) return null
    val max = when (size) {
        1 -> 0xFFL
        2 -> 0xFFFFL
        else -> 0xFFFFFFFFL
    }
    return if (v <= max) v else null
}

/**
 * メモリの範囲をファイルへ書き出すときの、読み取りの塊分け（readMemory は 1 回に最大でも
 * 0x40000 バイトまでなので、それ以下の塊に分ける）。戻り値は（アドレス, 長さ）の並び
 */
internal fun memExportChunks(start: Long, length: Long, chunk: Int = 0x40000): List<Pair<Long, Int>> {
    if (length <= 0 || chunk <= 0) return emptyList()
    val out = ArrayList<Pair<Long, Int>>()
    var done = 0L
    while (done < length) {
        val want = minOf(chunk.toLong(), length - done).toInt()
        out += (start + done) to want
        done += want
    }
    return out
}

/** メモリビューアのブックマーク（名前・アドレス・大きさ） */
internal data class MvBookmark(val name: String, val address: Long, val size: Int)

/**
 * ブックマークの一覧を保存用の文字列にする（1 行 1 件「名前<TAB>アドレス<TAB>大きさ」。
 * 名前の中のタブ・改行は空白に落とす）。decodeBookmarks と対
 */
internal fun encodeBookmarks(list: List<MvBookmark>): String =
    list.joinToString("\n") { b ->
        b.name.replace('\t', ' ').replace('\n', ' ').trim() + "\t" + b.address + "\t" + b.size
    }

/** encodeBookmarks の逆。形の合わない行は読み飛ばす（保存が壊れても一覧全体は失わない） */
internal fun decodeBookmarks(text: String): List<MvBookmark> {
    val out = ArrayList<MvBookmark>()
    for (line in text.lines()) {
        val parts = line.split('\t')
        if (parts.size != 3) continue
        val address = parts[1].trim().toLongOrNull() ?: continue
        val size = parts[2].trim().toIntOrNull() ?: continue
        if (address < 0 || (size != 1 && size != 2 && size != 4)) continue
        out += MvBookmark(parts[0], address, size)
    }
    return out
}

/**
 * メモリビューア（読み取りが主。書き込みは下記の 2 つだけ）。
 *   領域ごとに 16 進＋文字のダンプを見て、アドレスを入れて移動し、値を探す（絞り込みも）。
 *   読み出しは NativeLib.readMemory（コアの rawRead ＝ CPU から見える姿）と、検索は
 *   メモリ検索と同じ NativeLib.memSearch / memResults を使う。ほかに、今の領域だけを
 *   対象にしたバイト列検索（?? の任意桁つき）があり、こちらは readMemory を塊ごとに
 *   裏で読む scanRegionForPattern で行い、一致へは前へ・次へで移る。
 *   ビューアがメモリへ書くのは 2 つだけで、どちらもチートエンジンと同じ
 *   NativeLib.memWrite を 1 回呼ぶだけ（別の仕組みは作らない。memFreeze は呼ばない）：
 *   (1) 検索結果から明示的に作る「チートとして保存」の 1 回だけ書き込み（固定は
 *   チートファイル＋チートエンジン経由）、(2) 値の書き込み（アドレスと大きさを決め、
 *   実行前に確認ダイアログを挟む。ゲームが動いていないときは書けない）。
 *   ポーズの状態は変えず、メニューの既定の動きに従う。
 *   更新は 500 ミリ秒ごとに今見ている 1 ページ（最大 256 バイト）だけを読み直すので、
 *   エミュレーションを止めるほどの重さにはならない。
 */
class MemoryViewerDialog(private val activity: androidx.appcompat.app.AppCompatActivity, private val cheatFile: File? = null, private val cheatLoadPath: (() -> String)? = null, private val onExport: ((start: Long, length: Long) -> Unit)? = null, private val onClose: () -> Unit) {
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
    private fun readValue(addr: Long): Long = readValueAt(addr, searchSize)

    /** 大きさを指定して読む（ウォッチリスト用。組み立ては readValue と同じリトルエンディアン） */
    private fun readValueAt(addr: Long, size: Int): Long {
        val b = NativeLib.readMemory(addr, size) ?: return 0
        var v = 0L
        for (i in size - 1 downTo 0) {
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
        val writeBtn = android.widget.Button(ctx).apply { setText(R.string.mv_write) }
        val addrRow = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            addView(addrInput, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
            addView(goBtn)
            addView(writeBtn)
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

        // ---- 領域内のバイト列検索の状態（探す対象は今選んでいる領域だけ） ----
        val patternMatches = ArrayList<Long>()
        var patternPos = -1
        var patternLen = 0
        var patternTruncated = false
        var patternGen = 0 // 検索の世代。領域を変えた・閉じた・探し直したときに増やし、古い検索の結果を捨てる
        val patternInput = EditText(ctx).apply {
            setHint(R.string.mv_pattern_hint)
            inputType = android.text.InputType.TYPE_CLASS_TEXT or android.text.InputType.TYPE_TEXT_FLAG_CAP_CHARACTERS or android.text.InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS
        }
        val patternGoBtn = android.widget.Button(ctx).apply { setText(R.string.mv_pattern_search) }
        val patternPrevBtn = android.widget.Button(ctx).apply { setText(R.string.mv_prev) }
        val patternNextBtn = android.widget.Button(ctx).apply { setText(R.string.mv_next) }
        val patternStatus = TextView(ctx)

        /** 今のページに含まれる一致へ、バイトごとに色を付ける（dumpText の行の組み立てと桁位置を合わせる） */
        fun highlightDump() {
            if (patternMatches.isEmpty() || patternLen <= 0) return
            val bytes = lastBytes ?: return
            val t = dump.text ?: return
            val addrLen = if (gba) 8 else 4
            val lineLen = addrLen + 70 // アドレス＋空白2＋16バイト×3＋" |"＋16文字＋"|\n"
            val sp = android.text.SpannableString(t)
            val color = android.graphics.Color.argb(0x66, 0xFF, 0x8F, 0x00)
            var applied = false
            for (a in patternMatches) {
                for (k in 0 until patternLen) {
                    val ba = a + k
                    if (ba < addr || ba >= addr + bytes.size) continue
                    val rel = (ba - addr).toInt()
                    val charPos = (rel / 16) * lineLen + addrLen + 2 + (rel % 16) * 3
                    if (charPos + 2 <= sp.length) {
                        sp.setSpan(android.text.style.BackgroundColorSpan(color), charPos, charPos + 2, android.text.Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                        applied = true
                    }
                }
            }
            if (applied) dump.text = sp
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
                    highlightDump()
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

        // ---- 領域内のバイト列検索（今の領域だけを裏で少しずつ読む。読み取り専用で、書き込みはしない） ----
        fun showPatternPos() {
            if (patternPos in patternMatches.indices) {
                patternStatus.text = ctx.getString(R.string.mv_pattern_pos, patternPos + 1, patternMatches.size, fmtAddr(patternMatches[patternPos])) +
                    (if (patternTruncated) "\n" + ctx.getString(R.string.mv_pattern_too_many, PATTERN_MAX_MATCHES) else "")
            }
        }

        fun gotoPatternMatch(delta: Int) {
            if (patternMatches.isEmpty()) {
                patternStatus.setText(R.string.mv_pattern_none)
                return
            }
            patternPos = if (patternPos < 0) {
                if (delta > 0) 0 else patternMatches.lastIndex
            } else {
                ((patternPos + delta) % patternMatches.size + patternMatches.size) % patternMatches.size // 端では先頭・末尾へ回る
            }
            jumpTo(patternMatches[patternPos])
            showPatternPos()
        }

        patternGoBtn.setOnClickListener {
            val parsed = parseBytePattern(patternInput.text.toString())
            if (parsed == null) {
                patternInput.error = ctx.getString(R.string.mv_pattern_bad)
                return@setOnClickListener
            }
            val (pat, msk) = parsed
            val region = regions[regionIdx]
            val gen = ++patternGen
            patternLen = pat.size
            patternTruncated = false
            patternMatches.clear()
            patternPos = -1
            patternStatus.setText(R.string.mv_pattern_searching)
            // 領域が大きい（GBA の ROM は 32MB）と 1 回で読むと固まるので、裏で塊ごとに読む。
            // 読み取り自体（readMemory）も 1 回ごとにコアのロックを取るので、塊の合間に割り込める
            Thread {
                val (found, truncated) = scanRegionForPattern(
                    read = { a, s -> NativeLib.readMemory(a, s) },
                    start = region.start, end = region.end,
                    pattern = pat, mask = msk, maxMatches = PATTERN_MAX_MATCHES,
                    shouldContinue = { gen == patternGen && !closed },
                )
                handler.post {
                    if (gen != patternGen || closed) return@post
                    patternMatches.addAll(found)
                    if (patternMatches.isEmpty()) {
                        patternStatus.setText(R.string.mv_pattern_none)
                    } else {
                        patternTruncated = truncated
                        patternPos = 0
                        jumpTo(patternMatches[0])
                        showPatternPos()
                    }
                }
            }.apply { isDaemon = true }.start()
        }
        patternPrevBtn.setOnClickListener { gotoPatternMatch(-1) }
        patternNextBtn.setOnClickListener { gotoPatternMatch(1) }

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
                        // セッション中・実績ハードコアで書き込みが止められたときは、エントリの保存は従来どおり行い、
                        // 完了の知らせではなく失敗の知らせを出す（書けていないのに書けた表示にしないため）
                        val wrote = NativeLib.memWrite(a, searchSize, v)
                        list += Cheat(name, codes.joinToString("\n"), false)
                        val saved = CheatFile.save(file, list)
                        Toast.makeText(ctx, if (wrote && saved) R.string.mv_cheat_once_done else R.string.state_failed, Toast.LENGTH_SHORT).show()
                    } else {
                        // 固定：コードとして保存し、チートエンジンに読み直させて毎フレーム書き続けさせる
                        list += Cheat(name, codes.joinToString("\n"), true)
                        if (CheatFile.save(file, list)) {
                            NativeLib.loadCheats(cheatLoadPath?.invoke() ?: file.absolutePath)
                            Toast.makeText(ctx, R.string.mem_cheat_made, Toast.LENGTH_SHORT).show()
                        } else {
                            Toast.makeText(ctx, R.string.state_failed, Toast.LENGTH_SHORT).show()
                        }
                    }
                    dialog.dismiss()
                }
            }
            dialog.show()
        }

        // ---- 値の書き込み（チートエンジンと同じ NativeLib.memWrite で 1 回だけ書く） ----
        fun writeForm(a: Long) {
            // ゲームが動いていない（コアが無い）ときは書けない。memWrite 自体もコア無しでは何もしないが、
            // 押せてしまう見た目にしないため、入口ではっきり断る
            if (NativeLib.getPlatform() < 0) {
                Toast.makeText(ctx, R.string.mv_write_no_game, Toast.LENGTH_LONG).show()
                return
            }
            val cur = readValue(a)
            val formPad = (16 * d).toInt()
            val form = LinearLayout(ctx).apply {
                orientation = LinearLayout.VERTICAL
                setPadding(formPad, formPad / 2, formPad, 0)
            }
            val valueInput = EditText(ctx).apply {
                setHint(R.string.mv_cheat_value_hint)
                inputType = android.text.InputType.TYPE_CLASS_NUMBER
                setText(cur.toString())
            }
            form.addView(TextView(ctx).apply { text = "${fmtAddr(a)} = $cur" })
            form.addView(valueInput)
            form.addView(TextView(ctx).apply { text = ctx.getString(R.string.mv_write_size, searchSize) })
            val dialog = PadDialog(ctx)
                .setTitle(R.string.mv_write)
                .setView(form)
                .setPositiveButton(android.R.string.ok, null)
                .setNegativeButton(android.R.string.cancel, null)
                .create()
            dialog.setOnShowListener {
                dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
                    val v = parseWriteValue(valueInput.text.toString(), searchSize)
                    if (v == null) {
                        valueInput.error = ctx.getString(R.string.mem_need_value)
                        return@setOnClickListener
                    }
                    dialog.dismiss()
                    // 書き込みはゲームを止めることがあるので、実行前にもう一度だけ確認する
                    PadDialog(ctx)
                        .setTitle(R.string.mv_write)
                        .setMessage(ctx.getString(R.string.mv_write_confirm, fmtAddr(a), cur, v, searchSize))
                        .setPositiveButton(R.string.mv_write) { _, _ ->
                            if (NativeLib.getPlatform() < 0) {
                                Toast.makeText(ctx, R.string.mv_write_no_game, Toast.LENGTH_LONG).show()
                                return@setPositiveButton
                            }
                            // セッション中・実績ハードコアで止められたときは、完了ではなく失敗の知らせを出す
                            val wrote = NativeLib.memWrite(a, searchSize, v)
                            Toast.makeText(ctx, if (wrote) R.string.mv_write_done else R.string.state_failed, Toast.LENGTH_SHORT).show()
                            lastBytes = null
                            refreshDump(true)
                        }
                        .setNegativeButton(android.R.string.cancel, null)
                        .show()
                }
            }
            dialog.show()
        }

        // 検索結果を押したとき：ダンプで見るか、値を書き込むか、チートとして保存するか
        fun resultActions(a: Long) {
            val cur = readValue(a)
            val items = ArrayList<Pair<String, () -> Unit>>()
            items += ctx.getString(R.string.mv_show_dump) to { jumpTo(a) }
            items += ctx.getString(R.string.mv_write) to { writeForm(a) }
            if (cheatFile != null) items += ctx.getString(R.string.mv_save_cheat) to { cheatForm(a, cur) }
            PadDialog(ctx)
                .setTitle("${fmtAddr(a)} = $cur")
                .setItems(items.map { it.first }.toTypedArray()) { _, which -> items[which].second() }
                .setNegativeButton(android.R.string.cancel, null)
                .show()
        }

        goBtn.setOnClickListener {
            val t = addrInput.text.toString().trim().removePrefix("0x").removePrefix("0X")
            val v = t.toLongOrNull(16)
            if (v == null || !jumpTo(v)) addrInput.error = ctx.getString(R.string.mv_bad_address)
        }
        // アドレス欄のアドレスへ書き込む（値は writeForm が聞く。ゲームが動いていないときは押せないようにする）
        writeBtn.setOnClickListener {
            val t = addrInput.text.toString().trim().removePrefix("0x").removePrefix("0X")
            val v = t.toLongOrNull(16)
            if (v == null || regions.none { v >= it.start && v < it.end }) {
                addrInput.error = ctx.getString(R.string.mv_bad_address)
            } else writeForm(v)
        }
        if (NativeLib.getPlatform() < 0) writeBtn.isEnabled = false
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
                    // バイト列検索の結果は前の領域のものなので捨てる（走っている検索も世代を進めて無効にする）
                    patternGen++
                    patternMatches.clear()
                    patternPos = -1
                    patternStatus.text = ""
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

        // ---- ブックマーク（名前・アドレス・大きさ）。アドレスはゲームごとに意味が違うので、
        // 保存もゲームごと（チートファイルの場所を鍵にする。チートファイルが無いときは共通の置き場） ----
        val bookmarkPrefs = ctx.getSharedPreferences("mv_bookmarks", android.content.Context.MODE_PRIVATE)
        val bookmarkKey = "mvb:" + (cheatFile?.absolutePath ?: "global")
        fun loadBookmarks(): MutableList<MvBookmark> =
            decodeBookmarks(runCatching { bookmarkPrefs.getString(bookmarkKey, "") }.getOrNull() ?: "").toMutableList()
        fun saveBookmarks(list: List<MvBookmark>) {
            bookmarkPrefs.edit().putString(bookmarkKey, encodeBookmarks(list)).apply()
        }
        val bookmarkAddBtn = android.widget.Button(ctx).apply { setText(R.string.mv_bookmark_add) }
        val bookmarkListBtn = android.widget.Button(ctx).apply { setText(R.string.mv_bookmarks) }
        val bookmarkRow = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            addView(bookmarkAddBtn, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
            addView(bookmarkListBtn, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
        }
        bookmarkAddBtn.setOnClickListener {
            val t = addrInput.text.toString().trim().removePrefix("0x").removePrefix("0X")
            val v = t.toLongOrNull(16)
            if (v == null || regions.none { v >= it.start && v < it.end }) {
                addrInput.error = ctx.getString(R.string.mv_bad_address)
                return@setOnClickListener
            }
            val nameInput = EditText(ctx).apply {
                setHint(R.string.mv_bookmark_name)
                inputType = android.text.InputType.TYPE_CLASS_TEXT
                setText(fmtAddr(v))
            }
            PadDialog(ctx)
                .setTitle(R.string.mv_bookmark_add)
                .setView(nameInput)
                .setPositiveButton(android.R.string.ok) { _, _ ->
                    val list = loadBookmarks()
                    list += MvBookmark(nameInput.text.toString().trim().ifEmpty { fmtAddr(v) }, v, searchSize)
                    saveBookmarks(list)
                    Toast.makeText(ctx, R.string.mv_bookmark_added, Toast.LENGTH_SHORT).show()
                }
                .setNegativeButton(android.R.string.cancel, null)
                .show()
        }
        bookmarkListBtn.setOnClickListener {
            val list = loadBookmarks()
            if (list.isEmpty()) {
                Toast.makeText(ctx, R.string.mv_bookmark_none, Toast.LENGTH_SHORT).show()
                return@setOnClickListener
            }
            val labels = list.map { b -> b.name + "  " + fmtAddr(b.address) + " (" + ctx.getString(R.string.bytes_n, b.size) + ")" }
            PadDialog(ctx)
                .setTitle(R.string.mv_bookmarks)
                .setItems(labels.toTypedArray()) { _, which ->
                    val b = list[which]
                    val actions = listOf(
                        ctx.getString(R.string.mv_show_dump) to {
                            // 大きさもブックマークのものに戻す（ラジオの表示も合わせる）
                            sizeGroup.check(b.size)
                            searchSize = b.size
                            jumpTo(b.address)
                            Unit
                        },
                        ctx.getString(R.string.rom_delete) to {
                            val cur = loadBookmarks()
                            cur.removeAll { it.name == b.name && it.address == b.address && it.size == b.size }
                            saveBookmarks(cur)
                            Unit
                        }
                    )
                    PadDialog(ctx)
                        .setTitle(b.name)
                        .setItems(actions.map { it.first }.toTypedArray()) { _, w2 -> actions[w2].second() }
                        .setNegativeButton(android.R.string.cancel, null)
                        .show()
                }
                .setNegativeButton(android.R.string.cancel, null)
                .show()
        }

        // ---- ウォッチリスト（アドレスを固定して、値をいつも見えるようにする）。
        // 保存先はブックマークと同じ方針（ゲームごと。チートファイルの場所を鍵にする）で、同じ設定ファイルに置く。
        // 値の読み直しは 500 ミリ秒の更新に相乗りし、件数に上限があるので、読み直しの足しにはならない ----
        val watchKey = "mvw:" + (cheatFile?.absolutePath ?: "global")
        fun loadWatches(): MutableList<MvBookmark> =
            decodeBookmarks(runCatching { bookmarkPrefs.getString(watchKey, "") }.getOrNull() ?: "").toMutableList()
        fun saveWatches(list: List<MvBookmark>) {
            bookmarkPrefs.edit().putString(watchKey, encodeBookmarks(list)).apply()
        }
        val watchBox = LinearLayout(ctx).apply { orientation = LinearLayout.VERTICAL }
        val watchRowViews = ArrayList<TextView>()
        var watchEntries: List<MvBookmark> = loadWatches()
        val watchPrev = HashMap<Int, Long>()
        fun updateWatches() {
            val flash = android.graphics.Color.argb(0x66, 0xFF, 0x8F, 0x00)
            watchEntries.forEachIndexed { idx, w ->
                val row = watchRowViews.getOrNull(idx) ?: return@forEachIndexed
                val v = readValueAt(w.address, w.size)
                row.text = w.name + "  " + fmtAddr(w.address) + " = " + v
                val prev = watchPrev[idx]
                if (prev != null && prev != v) row.setBackgroundColor(flash) else row.setBackgroundColor(android.graphics.Color.TRANSPARENT)
                watchPrev[idx] = v
            }
        }
        fun rebuildWatches() {
            watchBox.removeAllViews()
            watchRowViews.clear()
            watchPrev.clear()
            watchEntries.forEachIndexed { idx, w ->
                val row = TextView(ctx).apply {
                    typeface = android.graphics.Typeface.MONOSPACE
                    textSize = 12f
                    setPadding(0, (2 * d).toInt(), 0, (2 * d).toInt())
                    setOnClickListener {
                        val actions = listOf(
                            ctx.getString(R.string.mv_show_dump) to { sizeGroup.check(w.size); searchSize = w.size; jumpTo(w.address); Unit },
                            ctx.getString(R.string.rom_delete) to {
                                val cur = loadWatches()
                                cur.removeAll { it.name == w.name && it.address == w.address && it.size == w.size }
                                saveWatches(cur)
                                watchEntries = cur
                                rebuildWatches()
                                Unit
                            }
                        )
                        PadDialog(ctx)
                            .setTitle(w.name)
                            .setItems(actions.map { it.first }.toTypedArray()) { _, w2 -> actions[w2].second() }
                            .setNegativeButton(android.R.string.cancel, null)
                            .show()
                    }
                }
                watchRowViews += row
                watchBox.addView(row)
            }
            updateWatches()
        }
        val watchAddBtn = android.widget.Button(ctx).apply { setText(R.string.mv_watch_add) }
        watchAddBtn.setOnClickListener {
            val t = addrInput.text.toString().trim().removePrefix("0x").removePrefix("0X")
            val v = t.toLongOrNull(16)
            if (v == null || regions.none { v >= it.start && v < it.end }) {
                addrInput.error = ctx.getString(R.string.mv_bad_address)
                return@setOnClickListener
            }
            val cur = loadWatches()
            if (cur.size >= MAX_WATCHES) {
                Toast.makeText(ctx, ctx.getString(R.string.mv_watch_limit, MAX_WATCHES), Toast.LENGTH_SHORT).show()
                return@setOnClickListener
            }
            val nameInput = EditText(ctx).apply {
                setHint(R.string.mv_bookmark_name)
                inputType = android.text.InputType.TYPE_CLASS_TEXT
                setText(fmtAddr(v))
            }
            PadDialog(ctx)
                .setTitle(R.string.mv_watch_add)
                .setView(nameInput)
                .setPositiveButton(android.R.string.ok) { _, _ ->
                    cur += MvBookmark(nameInput.text.toString().trim().ifEmpty { fmtAddr(v) }, v, searchSize)
                    saveWatches(cur)
                    watchEntries = cur
                    rebuildWatches()
                    Toast.makeText(ctx, R.string.mv_watch_added, Toast.LENGTH_SHORT).show()
                }
                .setNegativeButton(android.R.string.cancel, null)
                .show()
        }
        // ---- メモリの範囲をファイルへ書き出す（生のバイナリ）。範囲はアドレス欄と長さで決め、
        // 実際のファイル選びと書き込みは、呼び出し側（EmulatorActivity の SAF）が担う ----
        val exportBtn = android.widget.Button(ctx).apply { setText(R.string.mv_export) }
        if (onExport == null) exportBtn.isEnabled = false
        exportBtn.setOnClickListener {
            val form = LinearLayout(ctx).apply {
                orientation = LinearLayout.VERTICAL
                setPadding(pad, pad / 2, pad, 0)
            }
            val startInput = EditText(ctx).apply {
                setHint(R.string.mv_address_hint)
                inputType = android.text.InputType.TYPE_CLASS_TEXT or android.text.InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS
                setText(addrInput.text.toString().ifBlank { fmtAddr(addr).removePrefix("0x") })
            }
            val lengthInput = EditText(ctx).apply {
                setHint(R.string.mv_export_length)
                inputType = android.text.InputType.TYPE_CLASS_NUMBER
                setText(PAGE_SIZE.toString())
            }
            form.addView(startInput)
            form.addView(lengthInput)
            val dialog = PadDialog(ctx)
                .setTitle(R.string.mv_export)
                .setView(form)
                .setPositiveButton(android.R.string.ok, null)
                .setNegativeButton(android.R.string.cancel, null)
                .create()
            dialog.setOnShowListener {
                dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
                    val s = startInput.text.toString().trim().removePrefix("0x").removePrefix("0X").toLongOrNull(16)
                    val len = lengthInput.text.toString().trim().toLongOrNull()
                    if (s == null || regions.none { s >= it.start && s < it.end }) {
                        startInput.error = ctx.getString(R.string.mv_bad_address)
                        return@setOnClickListener
                    }
                    if (len == null || len < 1 || len > 0x1000000L) {
                        lengthInput.error = ctx.getString(R.string.mv_export_bad)
                        return@setOnClickListener
                    }
                    dialog.dismiss()
                    onExport?.invoke(s, len)
                }
            }
            dialog.show()
        }
        val watchRow = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            addView(watchAddBtn, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
            addView(exportBtn, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
        }
        rebuildWatches()

        root.addView(spinner)
        root.addView(addrRow)
        root.addView(bookmarkRow)
        root.addView(watchRow)
        root.addView(watchBox)
        root.addView(pageRow)
        root.addView(dump)
        root.addView(patternInput)
        root.addView(LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            addView(patternGoBtn, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
            addView(patternPrevBtn, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
            addView(patternNextBtn, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
        })
        root.addView(patternStatus)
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
                updateWatches()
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
        const val PATTERN_MAX_MATCHES = 4096 // バイト列検索で覚える一致の上限（多すぎる場合は打ち切って知らせる）
        const val MAX_WATCHES = 32 // ウォッチリストの上限（500 ミリ秒ごとの読み直しに相乗りするため、増やしすぎない）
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
        // 同じ蓄積の届け先は SGB（setSgbKeys）と通信ケーブル（setKeysN）の 2 つ。
        // 片方だけ離すと、もう片方のコアに押しっぱなしが残る
        for (p in 1..3) {
            NativeLib.setSgbKeys(p, 0)
            NativeLib.setKeysN(p, 0)
        }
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
