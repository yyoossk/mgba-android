package com.mgba.emulator

import android.content.Intent
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.media.MediaMetadataRetriever
import android.os.Bundle
import android.text.format.Formatter
import android.view.Gravity
import android.view.KeyEvent
import android.view.View
import android.view.ViewGroup
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.FileProvider
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.Executors

/**
 * 画面写真と録画の管理（ライブラリの歯車 →「画面写真と録画の管理」）。
 * 置き場は MediaSaver と同じ（Android 10 以降は MediaStore の Pictures/mGBA・Movies/mGBA、
 * 以前はアプリ専用フォルダの下の mGBA）で、列挙は ShotStore / MovieStore に寄せる。
 * 行を押すと端末のビューアで開き、「消す」は確認を出してから消す（ほかの破壊的な操作と同じ流儀）。
 */
class MediaActivity : AppCompatActivity() {
    /** コントローラーの ◯・✕ を、設定に合わせて決定・キャンセルにする */
    override fun dispatchKeyEvent(event: KeyEvent): Boolean = super.dispatchKeyEvent(MenuKeys.translated(this, event))

    private val io = Executors.newSingleThreadExecutor()
    private lateinit var list: RecyclerView
    private lateinit var empty: TextView

    /** 一覧の1行（見出し、画面写真、録画） */
    private sealed class Row {
        class Header(val label: String) : Row()
        class ShotItem(val shot: ShotStore.Shot) : Row()
        class MovieItem(val movie: MovieStore.Movie) : Row()
    }

    private var rows: List<Row> = emptyList()
    private val thumbs = HashMap<String, Bitmap?>()
    private val fmt = SimpleDateFormat("yyyy/M/d HH:mm", Locale.JAPAN)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        OledBlack.apply(this) // 有機EL の本当の黒（夜の面だけ・setContentView より前）
        setContentView(R.layout.activity_settings)
        val toolbar = findViewById<com.google.android.material.appbar.MaterialToolbar>(R.id.toolbar)
        setSupportActionBar(toolbar)
        supportActionBar?.setDisplayHomeAsUpEnabled(true)
        toolbar.setNavigationOnClickListener { finish() }
        title = getString(R.string.media_manage_title)

        val container = findViewById<ViewGroup>(R.id.container)
        val root = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        list = RecyclerView(this)
        list.layoutManager = LinearLayoutManager(this)
        list.adapter = adapter
        MenuKeys.armRecyclerInitialFocus(list) // コントローラー接続時は開いた直後から先頭の行に選択がある状態にする
        root.addView(list, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))
        empty = TextView(this).apply {
            text = getString(R.string.media_empty)
            gravity = Gravity.CENTER
            textSize = 14f
            val p = (16 * resources.displayMetrics.density).toInt()
            setPadding(p, p, p, p)
        }
        root.addView(empty, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))
        container.addView(root)
        reload()
    }

    override fun onResume() {
        super.onResume()
        reload() // ほかのアプリで消された場合も含めて、戻ってきたら調べ直す
    }

    override fun onDestroy() {
        io.shutdown()
        super.onDestroy()
    }

    private fun reload() {
        io.execute {
            val shots = ShotStore.localShots(this)
            val movies = MovieStore.localMovies(this)
            val out = ArrayList<Row>()
            if (shots.isNotEmpty()) {
                out += Row.Header(getString(R.string.media_section_shots))
                for (s in shots) out += Row.ShotItem(s)
            }
            if (movies.isNotEmpty()) {
                out += Row.Header(getString(R.string.media_section_movies))
                for (m in movies) out += Row.MovieItem(m)
            }
            runOnUiThread {
                if (isFinishing || isDestroyed) return@runOnUiThread
                rows = out
                adapter.notifyDataSetChanged()
                val has = rows.isNotEmpty()
                list.visibility = if (has) View.VISIBLE else View.GONE
                empty.visibility = if (has) View.GONE else View.VISIBLE
            }
        }
    }

    /** 行を押したとき：端末のビューアで開く */
    private fun openShot(shot: ShotStore.Shot) {
        val uri = shot.uri ?: shot.file?.let { FileProvider.getUriForFile(this, "$packageName.files", it) } ?: return openFailed()
        openExternal(uri, "image/png")
    }

    private fun openMovie(movie: MovieStore.Movie) {
        val uri = movie.uri ?: movie.file?.let { FileProvider.getUriForFile(this, "$packageName.files", it) } ?: return openFailed()
        openExternal(uri, "video/mp4")
    }

    private fun openExternal(uri: android.net.Uri, mime: String) {
        val intent = Intent(Intent.ACTION_VIEW).setDataAndType(uri, mime)
            .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        if (runCatching { startActivity(intent) }.isFailure) openFailed()
    }

    private fun openFailed() {
        Toast.makeText(this, R.string.media_open_failed, Toast.LENGTH_SHORT).show()
    }

    /** 「消す」：確認を出してから消す（ROM の削除などと同じ流儀） */
    private fun confirmDeleteShot(shot: ShotStore.Shot) {
        PadDialog(this)
            .setTitle(R.string.rom_delete)
            .setMessage(getString(R.string.media_delete_confirm, shot.name))
            .setPositiveButton(R.string.rom_delete) { _, _ ->
                io.execute {
                    val ok = ShotStore.deleteShot(this, shot)
                    runOnUiThread {
                        if (ok) Toast.makeText(this, R.string.media_deleted, Toast.LENGTH_SHORT).show()
                        reload()
                    }
                }
            }
            .setNegativeButton(android.R.string.cancel, null)
            .show()
    }

    /** 録画から GIF を作る：区間（開始・長さ）と大きさを聞いてから、裏で作る */
    private fun showGifDialog(movie: MovieStore.Movie) {
        val d = resources.displayMetrics.density
        val pad = (16 * d).toInt()
        val view = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(pad, pad / 2, pad, 0)
        }
        fun labeled(labelRes: Int, initial: String): android.widget.EditText {
            view.addView(TextView(this).apply { text = getString(labelRes); textSize = 14f })
            val et = android.widget.EditText(this).apply {
                setText(initial)
                inputType = android.text.InputType.TYPE_CLASS_NUMBER or android.text.InputType.TYPE_NUMBER_FLAG_DECIMAL
                layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
            }
            view.addView(et)
            return et
        }
        val startInput = labeled(R.string.media_gif_start, "0")
        val lengthInput = labeled(R.string.media_gif_length, "5")
        view.addView(TextView(this).apply { text = getString(R.string.media_gif_size); textSize = 14f })
        val sizeSpinner = android.widget.Spinner(this).apply {
            adapter = android.widget.ArrayAdapter(
                this@MediaActivity, android.R.layout.simple_spinner_dropdown_item,
                listOf(getString(R.string.media_gif_size_full), getString(R.string.media_gif_size_half))
            )
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
        }
        view.addView(sizeSpinner)
        PadDialog(this)
            .setTitle(R.string.media_make_gif)
            .setView(view)
            .setPositiveButton(android.R.string.ok) { _, _ ->
                val start = startInput.text.toString().toDoubleOrNull()?.coerceIn(0.0, 3600.0) ?: 0.0
                val len = lengthInput.text.toString().toDoubleOrNull()?.coerceIn(0.5, GifMaker.MAX_SECONDS) ?: 5.0
                createGif(movie, start, len, sizeSpinner.selectedItemPosition == 1)
            }
            .setNegativeButton(android.R.string.cancel, null)
            .show()
    }

    /** GIF 作り（進み具合のダイアログつき。中止できる）。できたら画面写真と同じ場所へ保存する */
    private fun createGif(movie: MovieStore.Movie, start: Double, len: Double, half: Boolean) {
        val label = TextView(this).apply {
            setPadding(48, 32, 48, 32)
            text = getString(R.string.media_gif_creating)
        }
        var cancelled = false
        val dlg = PadDialog(this).setTitle(R.string.media_make_gif).setView(label)
            .setNegativeButton(android.R.string.cancel) { _, _ -> cancelled = true }.show()
        io.execute {
            val tmp = GifMaker.make(this, movie, start, len, half,
                progress = { done, total ->
                    runOnUiThread { label.text = getString(R.string.media_gif_progress, done, total) }
                },
                cancelled = { cancelled })
            val where = if (tmp != null) {
                val saved = MediaSaver.saveFile(this, tmp, movie.name.removeSuffix(".mp4") + "_" + MediaSaver.stamp() + ".gif", "image/gif", android.os.Environment.DIRECTORY_PICTURES)
                tmp.delete()
                saved
            } else null
            runOnUiThread {
                if (isFinishing || isDestroyed) return@runOnUiThread
                runCatching { dlg.dismiss() }
                Toast.makeText(
                    this,
                    if (where != null) getString(R.string.screenshot_saved, where) else getString(R.string.media_gif_failed),
                    Toast.LENGTH_LONG
                ).show()
            }
        }
    }

    private fun confirmDeleteMovie(movie: MovieStore.Movie) {
        PadDialog(this)
            .setTitle(R.string.rom_delete)
            .setMessage(getString(R.string.media_delete_confirm, movie.name))
            .setPositiveButton(R.string.rom_delete) { _, _ ->
                io.execute {
                    val ok = MovieStore.deleteMovie(this, movie)
                    runOnUiThread {
                        if (ok) Toast.makeText(this, R.string.media_deleted, Toast.LENGTH_SHORT).show()
                        reload()
                    }
                }
            }
            .setNegativeButton(android.R.string.cancel, null)
            .show()
    }

    /** 小さい画像（行の高さに合わせた大きさで読み、覚えておく。取れなければ null のまま） */
    private fun thumbFor(key: String, load: () -> Bitmap?): Bitmap? {
        if (thumbs.containsKey(key)) return thumbs[key]
        thumbs[key] = null // 読み込み中・失敗の印（何度も読み直さない）
        io.execute {
            val bmp = runCatching { load() }.getOrNull()
            if (bmp != null) {
                thumbs[key] = bmp
                runOnUiThread { if (!isFinishing && !isDestroyed) adapter.notifyDataSetChanged() }
            }
        }
        return null
    }

    private fun shotThumb(shot: ShotStore.Shot): Bitmap? = thumbFor("s:" + shot.name) {
        val input = ShotStore.openShot(this, shot) ?: return@thumbFor null
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        val bytes = input.use { it.readBytes() }
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
        if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return@thumbFor null
        var sample = 1
        while (bounds.outWidth / sample > 192 || bounds.outHeight / sample > 192) sample *= 2
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size, BitmapFactory.Options().apply { inSampleSize = sample })
    }

    private fun movieThumb(movie: MovieStore.Movie): Bitmap? = thumbFor("m:" + movie.name) {
        val r = MediaMetadataRetriever()
        try {
            when {
                movie.file != null -> r.setDataSource(movie.file.absolutePath)
                movie.uri != null -> r.setDataSource(this, movie.uri)
                else -> return@thumbFor null
            }
            r.getFrameAtTime(0, MediaMetadataRetriever.OPTION_CLOSEST_SYNC)
        } finally {
            runCatching { r.release() }
        }
    }

    private val adapter = object : RecyclerView.Adapter<RecyclerView.ViewHolder>() {
        override fun getItemViewType(position: Int) = when (rows[position]) {
            is Row.Header -> 0
            is Row.ShotItem -> 1
            is Row.MovieItem -> 2
        }

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): RecyclerView.ViewHolder {
            val dp = parent.resources.displayMetrics.density
            val p = (12 * dp).toInt()
            if (viewType == 0) {
                val tv = TextView(parent.context).apply {
                    textSize = 14f
                    setTypeface(typeface, android.graphics.Typeface.BOLD)
                    setPadding(p, p, p, p / 2)
                    layoutParams = RecyclerView.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
                }
                return object : RecyclerView.ViewHolder(tv) {}
            }
            val row = LinearLayout(parent.context).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                setPadding(p, p / 2, p, p / 2)
                layoutParams = RecyclerView.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
                setBackgroundResource(android.R.drawable.list_selector_background)
                addView(ImageView(parent.context).apply {
                    scaleType = ImageView.ScaleType.CENTER_CROP
                    layoutParams = LinearLayout.LayoutParams((64 * dp).toInt(), (48 * dp).toInt())
                        .apply { marginEnd = p }
                })
                val texts = LinearLayout(parent.context).apply {
                    orientation = LinearLayout.VERTICAL
                    layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
                    addView(TextView(parent.context).apply { textSize = 15f })
                    addView(TextView(parent.context).apply { textSize = 13f })
                }
                addView(texts)
                if (viewType == 2) { // 録画の行だけ「GIFを作る」も出す
                    addView(com.google.android.material.button.MaterialButton(parent.context).apply {
                        setText(R.string.media_make_gif)
                        maxLines = 2
                    })
                }
                addView(com.google.android.material.button.MaterialButton(parent.context).apply {
                    setText(R.string.rom_delete)
                    maxLines = 2
                })
            }
            return object : RecyclerView.ViewHolder(row) {}
        }

        override fun getItemCount() = rows.size

        override fun onBindViewHolder(holder: RecyclerView.ViewHolder, position: Int) {
            when (val r = rows[position]) {
                is Row.Header -> (holder.itemView as TextView).text = r.label
                is Row.ShotItem -> {
                    val row = holder.itemView as LinearLayout
                    val img = row.getChildAt(0) as ImageView
                    val texts = row.getChildAt(1) as LinearLayout
                    (texts.getChildAt(0) as TextView).text = r.shot.name
                    (texts.getChildAt(1) as TextView).text = subLine(r.shot.size, r.shot.modified)
                    img.setImageBitmap(shotThumb(r.shot))
                    row.setOnClickListener { openShot(r.shot) }
                    (row.getChildAt(2) as android.widget.Button).setOnClickListener { confirmDeleteShot(r.shot) }
                }
                is Row.MovieItem -> {
                    val row = holder.itemView as LinearLayout
                    val img = row.getChildAt(0) as ImageView
                    val texts = row.getChildAt(1) as LinearLayout
                    (texts.getChildAt(0) as TextView).text = r.movie.name
                    (texts.getChildAt(1) as TextView).text = subLine(r.movie.size, r.movie.modified)
                    img.setImageBitmap(movieThumb(r.movie))
                    row.setOnClickListener { openMovie(r.movie) }
                    (row.getChildAt(2) as android.widget.Button).setOnClickListener { showGifDialog(r.movie) }
                    (row.getChildAt(3) as android.widget.Button).setOnClickListener { confirmDeleteMovie(r.movie) }
                }
            }
        }

        private fun subLine(size: Long, modified: Long): String {
            val s = Formatter.formatFileSize(this@MediaActivity, size)
            return if (modified > 0) s + " · " + fmt.format(Date(modified)) else s
        }
    }
}
