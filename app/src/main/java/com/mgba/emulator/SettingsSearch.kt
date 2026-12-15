package com.mgba.emulator

import android.content.Context
import android.text.Editable
import android.text.TextWatcher
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.widget.ArrayAdapter
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ListView
import android.widget.TextView
import androidx.preference.ListPreference
import androidx.preference.Preference
import androidx.preference.PreferenceGroup
import androidx.preference.PreferenceManager
import androidx.preference.PreferenceScreen

/**
 * 設定内の検索（項目11）。
 *   索引は設定の XML（prefs_global / prefs_game）を、実データとは別の仮の保存先へ読み込んで作る。
 *   そうすると、見出し・説明・選択肢の文言が「今の言語で実際に表示される文字列」として取れ、
 *   実の設定値には一切触らない（読み込みで仮の保存先に初期値が書かれても、作り終わったら消す）。
 *   一致は見出し・説明・分類の名前・選択肢の文言に対して、言葉を空白で分けた全部を含むものとする。
 *   結果を選ぶと SettingsActivity.navigateToSetting が、その項目のある分類を開いて行まで寄せる。
 */
object SettingsSearch {

    /** 検索結果の1件。isScreen のときは分類そのもの（key = 分類のキー、screenKey = その親） */
    data class Entry(
        val key: String,
        val title: String,
        val summary: String?,
        val screenKey: String?,
        val screenTitle: String?,
        val isScreen: Boolean,
        val haystack: String,
    )

    private const val PROBE_PREFS = "mgba_search_probe"

    /** 設定 XML から索引を作る（仮の保存先を使うので、実の設定は変わらない） */
    fun buildIndex(context: Context, xmlRes: Int): List<Entry> {
        val pm = PreferenceManager(context)
        pm.setSharedPreferencesName(PROBE_PREFS)
        pm.setSharedPreferencesMode(Context.MODE_PRIVATE)
        val root = pm.inflateFromResource(context, xmlRes, null) ?: return emptyList()
        val out = ArrayList<Entry>()
        walk(root, null, null, out)
        // 仮の保存先に書かれた初期値を消す（次回も空の状態から作るため）
        runCatching { context.getSharedPreferences(PROBE_PREFS, Context.MODE_PRIVATE).edit().clear().commit() }
        return out
    }

    private fun walk(group: PreferenceGroup, screenKey: String?, screenTitle: String?, out: ArrayList<Entry>) {
        for (i in 0 until group.preferenceCount) {
            val p = group.getPreference(i)
            if (p is PreferenceScreen) {
                // 分類そのものも結果に出す（分類の名前で探せるように）。中身はその分類に属するものとして辿る
                val t = p.title?.toString().orEmpty()
                if (p.key != null && t.isNotEmpty()) {
                    val hay = listOfNotNull(t, p.summary?.toString(), screenTitle).joinToString(" ").lowercase()
                    out += Entry(p.key!!, t, p.summary?.toString(), screenKey, screenTitle, true, hay)
                }
                walk(p, p.key ?: screenKey, p.title?.toString() ?: screenTitle, out)
                continue
            }
            if (p is PreferenceGroup) { // PreferenceCategory など：所属は変えずに中へ
                walk(p, screenKey, screenTitle, out)
                continue
            }
            val key = p.key ?: continue
            val title = p.title?.toString().orEmpty()
            if (title.isEmpty()) continue
            val summary = p.summary?.toString()
            val choices = (p as? ListPreference)?.entries?.joinToString(" ") { it.toString() }
            val hay = listOfNotNull(title, summary, screenTitle, choices).joinToString(" ").lowercase()
            out += Entry(key, title, summary, screenKey, screenTitle, false, hay)
        }
    }

    /** 言葉（空白区切り・全部含む）で探す。見出しに含むものを先に並べる */
    fun search(index: List<Entry>, query: String): List<Entry> {
        val words = query.trim().lowercase().split(Regex("\\s+")).filter { it.isNotEmpty() }
        if (words.isEmpty()) return emptyList()
        return index.filter { e -> words.all { w -> e.haystack.contains(w) } }
            .sortedBy { e -> if (words.all { w -> e.title.lowercase().contains(w) }) 0 else 1 }
    }

    /** 検索ダイアログを出す（設定画面のツールバーから呼ばれる） */
    fun show(activity: SettingsActivity) {
        val ctx = activity
        val isGame = activity.intent.getStringExtra(SettingsActivity.EXTRA_ROM) != null
        val index = buildIndex(ctx, if (isGame) R.xml.prefs_game else R.xml.prefs_global)
        val density = ctx.resources.displayMetrics.density
        fun dp(v: Int) = (v * density).toInt()
        val box = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(20), dp(8), dp(20), dp(4))
        }
        val input = EditText(ctx).apply {
            hint = ctx.getString(R.string.settings_search_hint)
            isSingleLine = true
            setTextSize(android.util.TypedValue.COMPLEX_UNIT_SP, 17f)
        }
        val list = ListView(ctx).apply {
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(340))
            dividerHeight = 0
        }
        val empty = TextView(ctx).apply {
            text = ctx.getString(R.string.settings_search_empty)
            setPadding(0, dp(14), 0, dp(10))
            visibility = View.GONE
        }
        box.addView(input)
        box.addView(list)
        box.addView(empty)
        val adapter = object : ArrayAdapter<Entry>(ctx, android.R.layout.simple_list_item_2, ArrayList<Entry>()) {
            override fun getView(position: Int, convertView: View?, parent: ViewGroup): View {
                val v = super.getView(position, convertView, parent)
                val e = getItem(position)!!
                (v.findViewById<TextView>(android.R.id.text1)).text = e.title
                (v.findViewById<TextView>(android.R.id.text2)).text = e.screenTitle ?: e.summary ?: ""
                return v
            }
        }
        list.adapter = adapter
        val dialog = PadDialog(ctx)
            .setTitle(R.string.settings_search_title)
            .setView(box)
            .setNegativeButton(android.R.string.cancel, null)
            .create()
        fun refresh() {
            val r = search(index, input.text?.toString().orEmpty())
            adapter.clear()
            adapter.addAll(r)
            adapter.notifyDataSetChanged()
            empty.visibility = if (r.isEmpty() && !input.text.isNullOrBlank()) View.VISIBLE else View.GONE
        }
        input.addTextChangedListener(object : TextWatcher {
            override fun afterTextChanged(s: Editable?) { refresh() }
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {}
        })
        list.setOnItemClickListener { _, _, pos, _ ->
            val e = adapter.getItem(pos) ?: return@setOnItemClickListener
            dialog.dismiss()
            activity.navigateToSetting(e)
        }
        dialog.show()
        dialog.window?.setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_STATE_VISIBLE)
        input.requestFocus()
    }
}
