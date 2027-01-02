package com.mgba.emulator

import android.app.Activity
import android.content.Context
import android.content.SharedPreferences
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
    fun show(context: Context, gba: Boolean, onPicked: (String) -> Unit, onCancel: (() -> Unit)? = null, onDismissed: (() -> Unit)? = null) =
        show(context, gba, GameConfig.globalPrefs(context), false, onPicked, onCancel, onDismissed)

    /**
     * 保存先を指定する版。ゲームごとの選択では、そのゲームの設定（prefs）を渡し、
     * perGame = true にする：先頭の「なし」の行は「全体の設定を使う」になり、
     * 選ぶと空（＝全体に従う）が保存される
     */
    fun show(context: Context, gba: Boolean, prefs: SharedPreferences, perGame: Boolean, onPicked: (String) -> Unit, onCancel: (() -> Unit)? = null, onDismissed: (() -> Unit)? = null) {
        val key = Shell.prefKey(gba)
        val current = runCatching { prefs.getString(key, "") }.getOrNull() ?: ""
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
                // ゲームごとの選択では、先頭（空）の行は「全体の設定を使う」と出す（意味が全体の「なし」と違うため）
                tv.text = (if (id == current) "✓ " else "") + if (perGame && id.isEmpty()) context.getString(R.string.shell_follow_global) else name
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
        // ゲーム画面のメニューから開いたときは、バッテリー表示を出し続ける（ほかの画面では何も起きない）
        (context as? Activity)?.let { a ->
            BatteryIndicator.externalShown(a)
            InputDisplay.externalShown(a) // 入力表示はダイアログの間は隠す（登録が無い画面では何も起きない）
            PokeSeedOverlay.externalShown(a) // シード表示もダイアログの間は隠す
            dialog.setOnDismissListener {
                BatteryIndicator.externalHidden(a)
                InputDisplay.externalHidden(a)
                PokeSeedOverlay.externalHidden(a)
                onDismissed?.invoke()
            }
        }
        dialog.show()
        val idx = choices.indexOfFirst { it.first == current }
        if (idx > 0) dialog.listView?.setSelection(idx)
    }
}
