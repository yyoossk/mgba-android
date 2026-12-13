package com.mgba.emulator

import android.app.Activity
import android.text.InputType
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.BaseAdapter
import android.widget.EditText
import android.widget.GridView
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import java.io.File
import java.util.concurrent.Executors

/**
 * 取ってくる画像の候補を、小さい画像で並べて選んでもらう画面。
 * ボックスアート（個別メニューの「ボックスアートを取ってくる」）と
 * カートリッジのラベル（カートリッジの設定の「ラベルを取ってくる」）で共通に使う。
 *   画像は呼び出し側が裏で用意したファイル（キャッシュ）から読み、読めない・無いものは「無い」アイコンを出す
 *   （読み込みで画面の流れは止めない）。
 *   コントローラーでは十字キーで選び、決定で確定する（ボタンの置き換えは PadDialog がする）。
 *   触って選んでも同じ。
 */
object ArtPicker {
    /** 候補1件（小さい画像のファイルと、その下に出す名前） */
    class Item(val thumb: File?, val caption: String)

    private val loader = Executors.newCachedThreadPool { r -> Thread(r, "artpick").apply { isDaemon = true } }

    /**
     * 候補の画面を出す。選んだら onPick（候補の番号）、やめたら onCancel。
     * 呼び出しは画面のスレッドで
     */
    fun show(activity: Activity, title: String, items: List<Item>, onCancel: () -> Unit = {}, onPick: (Int) -> Unit) {
        val density = activity.resources.displayMetrics.density
        fun dp(v: Int) = (v * density).toInt()
        val grid = GridView(activity)
        grid.numColumns = GridView.AUTO_FIT
        grid.columnWidth = dp(118)
        grid.horizontalSpacing = dp(8)
        grid.verticalSpacing = dp(8)
        grid.setPadding(dp(8), dp(8), dp(8), dp(8))
        grid.stretchMode = GridView.STRETCH_COLUMN_WIDTH
        grid.isFocusable = true
        grid.isFocusableInTouchMode = true
        // ダイアログの中で高さが潰れないよう、画面の広さは固定で持つ（中はスクロールする）
        grid.layoutParams = ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(340))
        val px = dp(220)
        grid.adapter = object : BaseAdapter() {
            override fun getCount() = items.size
            override fun getItem(position: Int) = items[position]
            override fun getItemId(position: Int) = position.toLong()
            override fun getView(position: Int, convertView: View?, parent: ViewGroup): View {
                val item = items[position]
                val cell: LinearLayout
                val img: ImageView
                val label: TextView
                if (convertView is LinearLayout) {
                    cell = convertView
                    img = cell.getChildAt(0) as ImageView
                    label = cell.getChildAt(1) as TextView
                } else {
                    cell = LinearLayout(activity)
                    cell.orientation = LinearLayout.VERTICAL
                    cell.setPadding(dp(4), dp(4), dp(4), dp(4))
                    img = ImageView(activity)
                    img.layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(104))
                    img.scaleType = ImageView.ScaleType.FIT_CENTER
                    cell.addView(img)
                    label = TextView(activity)
                    label.layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
                    label.gravity = Gravity.CENTER
                    label.textSize = 11f
                    label.maxLines = 2
                    label.ellipsize = android.text.TextUtils.TruncateAt.END
                    cell.addView(label)
                }
                label.text = item.caption
                val f = item.thumb
                img.tag = f?.absolutePath ?: ""
                val cached = if (f != null) BoxArt.thumbCached(f, px) else null
                when {
                    cached != null -> img.setImageBitmap(cached)
                    f == null || !f.exists() -> img.setImageResource(R.drawable.ic_no_boxart)
                    else -> {
                        img.setImageResource(R.drawable.ic_no_boxart)
                        loader.execute {
                            val bmp = runCatching { BoxArt.thumb(f, px) }.getOrNull()
                            img.post {
                                if (img.tag != f.absolutePath) return@post
                                if (bmp != null) img.setImageBitmap(bmp)
                            }
                        }
                    }
                }
                return cell
            }
        }
        var picked = false
        val dialog = PadDialog(activity)
            .setTitle(title)
            .setView(grid)
            .setNegativeButton(android.R.string.cancel, null)
            .setOnDismissListener { if (!picked) onCancel() }
            .create()
        grid.setOnItemClickListener { _, _, position, _ ->
            picked = true
            dialog.dismiss()
            onPick(position)
        }
        dialog.show()
        // コントローラーでそのまま選べるよう、格子に焦点を渡す
        grid.post {
            grid.requestFocus()
            grid.setSelection(0)
        }
    }

    /**
     * 画像の URL を入れてもらう窓（ボックスアートとラベルで共通）。
     * OK で、空白を除いた文字列を onUrl へ渡す。http / https かどうかや取れるかは呼び出し側が確かめる
     */
    fun showUrlInput(activity: Activity, onUrl: (String) -> Unit) {
        val input = EditText(activity).apply {
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_URI
            hint = "https://"
            setSingleLine(true)
        }
        PadDialog(activity)
            .setTitle(R.string.art_url_title)
            .setView(input)
            .setPositiveButton(android.R.string.ok) { _, _ -> onUrl(input.text.toString().trim()) }
            .setNegativeButton(android.R.string.cancel, null)
            .show()
    }
}
