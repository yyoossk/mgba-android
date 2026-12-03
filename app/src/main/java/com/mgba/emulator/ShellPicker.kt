package com.mgba.emulator

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Color
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.BaseAdapter
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView

/** 本体の枠を、見本の絵を見ながら選ぶ一覧 */
object ShellPicker {
    fun show(context: Context, gba: Boolean, onPicked: (String) -> Unit, onCancel: (() -> Unit)? = null) {
        val prefs = GameConfig.globalPrefs(context)
        val key = Shell.prefKey(gba)
        val current = prefs.getString(key, "") ?: ""
        val choices = Shell.choices(context, gba)
        val d = context.resources.displayMetrics.density
        val thumbs = HashMap<String, Bitmap?>()
        val adapter = object : BaseAdapter() {
            override fun getCount() = choices.size
            override fun getItem(p: Int) = choices[p]
            override fun getItemId(p: Int) = p.toLong()
            override fun getView(p: Int, convert: View?, parent: ViewGroup?): View {
                val row = (convert as? LinearLayout) ?: LinearLayout(context).apply {
                    orientation = LinearLayout.HORIZONTAL
                    gravity = Gravity.CENTER_VERTICAL
                    setPadding((16 * d).toInt(), (6 * d).toInt(), (16 * d).toInt(), (6 * d).toInt())
                    addView(ImageView(context).apply { scaleType = ImageView.ScaleType.FIT_CENTER }, LinearLayout.LayoutParams((54 * d).toInt(), (96 * d).toInt()))
                    addView(TextView(context).apply { textSize = 16f; setPadding((14 * d).toInt(), 0, 0, 0) }, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
                }
                val (id, name) = choices[p]
                val img = row.getChildAt(0) as ImageView
                val tv = row.getChildAt(1) as TextView
                tv.text = (if (id == current) "✓ " else "") + name
                if (id.isEmpty()) { img.setImageDrawable(null); img.setBackgroundColor(Color.TRANSPARENT) }
                else img.setImageBitmap(thumbs.getOrPut(id) { runCatching { Shell.preview(context, id, gba, (54 * d).toInt() * 2, (96 * d).toInt() * 2) }.getOrNull() })
                return row
            }
        }
        val dialog = PadDialog(context)
            .setTitle(if (gba) R.string.shell_pick_title_gba else R.string.shell_pick_title_gb)
            .setAdapter(adapter) { _, which ->
                val id = choices[which].first
                prefs.edit().putString(key, id).apply()
                onPicked(id)
            }
            .setNeutralButton(R.string.shell_browse_button) { _, _ -> SkinBrowserActivity.open(context) }
            .setNegativeButton(android.R.string.cancel) { _, _ -> onCancel?.invoke() }
            .create()
        onCancel?.let { cb -> dialog.setOnCancelListener { cb() } }
        dialog.show()
        val idx = choices.indexOfFirst { it.first == current }
        if (idx > 0) dialog.listView?.setSelection(idx)
    }
}
