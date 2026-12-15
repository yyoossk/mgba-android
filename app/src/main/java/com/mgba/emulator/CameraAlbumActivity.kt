package com.mgba.emulator

import android.graphics.Bitmap
import android.os.Bundle
import android.view.Gravity
import android.view.KeyEvent
import android.view.View
import android.view.ViewGroup
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import androidx.recyclerview.widget.GridLayoutManager
import androidx.recyclerview.widget.RecyclerView
import java.util.concurrent.Executors

/**
 * ポケットカメラのアルバム（ライブラリの個別メニュー →「ポケットカメラのアルバム」）。
 * ゲームの電池セーブ（.sav）から写真を取り出して並べ、押すと大きく見られる。
 * 大きい画面では、その写真をギャラリーへ PNG で保存もできる（ゲーム内の
 * 「ポケットカメラの写真をギャラリーに保存」と同じ保存先・同じ大きさ）。
 * セーブは読み取りだけで、書き換えない。
 */
class CameraAlbumActivity : AppCompatActivity() {
    /** コントローラーの ◯・✕ を、設定に合わせて決定・キャンセルにする */
    override fun dispatchKeyEvent(event: KeyEvent): Boolean = super.dispatchKeyEvent(MenuKeys.translated(this, event))

    private val io = Executors.newSingleThreadExecutor()
    private val store by lazy { RomStore(applicationContext) }
    private lateinit var list: RecyclerView
    private lateinit var empty: TextView
    private var photos: List<GbCamera.Photo> = emptyList()
    private val thumbs = HashMap<Int, Bitmap>()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        OledBlack.apply(this) // 有機EL の本当の黒（夜の面だけ・setContentView より前）
        setContentView(R.layout.activity_settings)
        val toolbar = findViewById<com.google.android.material.appbar.MaterialToolbar>(R.id.toolbar)
        setSupportActionBar(toolbar)
        supportActionBar?.setDisplayHomeAsUpEnabled(true)
        toolbar.setNavigationOnClickListener { finish() }
        title = getString(R.string.camera_album_title)

        val name = intent.getStringExtra(EXTRA_GAME)
        if (name == null) {
            finish()
            return
        }
        val container = findViewById<ViewGroup>(R.id.container)
        val root = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        list = RecyclerView(this)
        list.layoutManager = GridLayoutManager(this, 3)
        list.adapter = adapter
        MenuKeys.armRecyclerInitialFocus(list) // コントローラー接続時は開いた直後から先頭に選択がある状態にする
        root.addView(list, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))
        empty = TextView(this).apply {
            text = getString(R.string.camera_album_none)
            gravity = Gravity.CENTER
            textSize = 14f
            val p = (16 * resources.displayMetrics.density).toInt()
            setPadding(p, p, p, p)
            visibility = View.GONE
        }
        root.addView(empty, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))
        container.addView(root)

        io.execute {
            val bytes = runCatching { store.saveFile(name).takeIf { it.isFile }?.readBytes() }.getOrNull()
            val decoded = if (bytes != null) GbCamera.decodePhotos(bytes) else emptyList()
            runOnUiThread {
                if (isFinishing || isDestroyed) return@runOnUiThread
                photos = decoded
                adapter.notifyDataSetChanged()
                val has = photos.isNotEmpty()
                list.visibility = if (has) View.VISIBLE else View.GONE
                empty.visibility = if (has) View.GONE else View.VISIBLE
            }
        }
    }

    override fun onDestroy() {
        io.shutdown()
        super.onDestroy()
    }

    /** 一覧の小さい絵（2 倍・ぼかさない） */
    private fun thumb(photo: GbCamera.Photo): Bitmap = thumbs.getOrPut(photo.slot) {
        val bmp = Bitmap.createBitmap(GbCamera.PHOTO_W, GbCamera.PHOTO_H, Bitmap.Config.ARGB_8888)
        bmp.setPixels(photo.pixels, 0, GbCamera.PHOTO_W, 0, 0, GbCamera.PHOTO_W, GbCamera.PHOTO_H)
        Bitmap.createScaledBitmap(bmp, GbCamera.PHOTO_W * 2, GbCamera.PHOTO_H * 2, false)
    }

    /** 大きく見る。ギャラリーへの保存もここから（ゲーム内の取り出しと同じ形） */
    private fun showLarge(photo: GbCamera.Photo) {
        val bmp = Bitmap.createBitmap(GbCamera.PHOTO_W, GbCamera.PHOTO_H, Bitmap.Config.ARGB_8888)
        bmp.setPixels(photo.pixels, 0, GbCamera.PHOTO_W, 0, 0, GbCamera.PHOTO_W, GbCamera.PHOTO_H)
        val big = Bitmap.createScaledBitmap(bmp, GbCamera.PHOTO_W * 4, GbCamera.PHOTO_H * 4, false)
        val iv = ImageView(this).apply {
            setImageBitmap(big)
            adjustViewBounds = true
            val p = (16 * resources.displayMetrics.density).toInt()
            setPadding(p, p, p, 0)
        }
        PadDialog(this)
            .setTitle(getString(R.string.camera_album_title) + " " + photo.number)
            .setView(iv)
            .setPositiveButton(R.string.camera_album_export) { _, _ ->
                val where = MediaSaver.savePng(this, "pocketcamera_${MediaSaver.stamp()}_%02d".format(photo.slot + 1), photo.pixels, GbCamera.PHOTO_W, GbCamera.PHOTO_H, 4)
                Toast.makeText(this, if (where != null) getString(R.string.camera_album_saved, 1) else getString(R.string.screenshot_failed), Toast.LENGTH_LONG).show()
            }
            .setNegativeButton(android.R.string.cancel, null)
            .show()
    }

    private val adapter = object : RecyclerView.Adapter<RecyclerView.ViewHolder>() {
        override fun getItemCount() = photos.size
        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): RecyclerView.ViewHolder {
            val cell = LinearLayout(parent.context).apply {
                orientation = LinearLayout.VERTICAL
                gravity = Gravity.CENTER_HORIZONTAL
                val p = (6 * resources.displayMetrics.density).toInt()
                setPadding(p, p, p, p)
                isFocusable = true
                isClickable = true
            }
            val iv = ImageView(parent.context)
            iv.scaleType = ImageView.ScaleType.FIT_CENTER
            // 1 マスの幅から絵の高さを決める（128×112 の比率）
            val cellW = if (parent.width > 0) parent.width / 3 else (96 * resources.displayMetrics.density).toInt()
            cell.addView(iv, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, cellW * GbCamera.PHOTO_H / GbCamera.PHOTO_W))
            val tv = TextView(parent.context).apply {
                gravity = Gravity.CENTER
                textSize = 12f
            }
            cell.addView(tv)
            return object : RecyclerView.ViewHolder(cell) {}
        }

        override fun onBindViewHolder(holder: RecyclerView.ViewHolder, position: Int) {
            val photo = photos[position]
            val cell = holder.itemView as LinearLayout
            (cell.getChildAt(0) as ImageView).setImageBitmap(thumb(photo))
            (cell.getChildAt(1) as TextView).text = photo.number.toString()
            cell.setOnClickListener { showLarge(photo) }
        }
    }

    companion object {
        const val EXTRA_GAME = "game"

        fun open(context: android.content.Context, gameName: String) {
            context.startActivity(android.content.Intent(context, CameraAlbumActivity::class.java).putExtra(EXTRA_GAME, gameName))
        }
    }
}
