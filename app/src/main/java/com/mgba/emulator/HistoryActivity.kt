package com.mgba.emulator

import android.os.Bundle
import android.view.Gravity
import android.view.KeyEvent
import android.view.View
import android.view.ViewGroup
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale

/**
 * プレイ履歴（いつ・どのゲームを遊んだかの一覧）。
 * 日付ごとにまとめて出し、押すとライブラリやホーム画面ショートカットと全く同じ経路でそのゲームが始まる。
 * 一覧から消えたゲームの記録は薄く出し、押しても起動せず「見つかりません」を出す（ショートカットと同じ知らせ方）
 */
class HistoryActivity : AppCompatActivity() {
    /** コントローラーの ◯・✕ を、設定に合わせて決定・キャンセルにする */
    override fun dispatchKeyEvent(event: KeyEvent): Boolean = super.dispatchKeyEvent(MenuKeys.translated(this, event))

    private lateinit var store: RomStore
    private lateinit var list: RecyclerView
    private lateinit var empty: TextView
    private lateinit var clearButton: com.google.android.material.button.MaterialButton

    /** 一覧の1行（日付の見出し、または履歴1件） */
    private sealed class Row {
        class Header(val label: String) : Row()
        class Item(val entry: RomStore.HistoryEntry, val exists: Boolean) : Row()
    }

    private var rows: List<Row> = emptyList()
    private val timeFmt = SimpleDateFormat("HH:mm", Locale.JAPAN)
    private val dateFmt = SimpleDateFormat("yyyy/M/d", Locale.JAPAN)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        OledBlack.apply(this) // 有機EL の本当の黒（夜の面だけ・setContentView より前）
        setContentView(R.layout.activity_settings)
        val toolbar = findViewById<com.google.android.material.appbar.MaterialToolbar>(R.id.toolbar)
        setSupportActionBar(toolbar)
        supportActionBar?.setDisplayHomeAsUpEnabled(true)
        toolbar.setNavigationOnClickListener { finish() }
        title = getString(R.string.menu_history)
        store = RomStore(this)

        val container = findViewById<ViewGroup>(R.id.container)
        val root = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        val m = (4 * resources.displayMetrics.density).toInt()
        clearButton = com.google.android.material.button.MaterialButton(this).apply {
            setText(R.string.history_clear)
            maxLines = 2
            setOnClickListener { confirmClear() }
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
                .apply { setMargins(m, 0, m, 0) }
        }
        root.addView(clearButton)
        list = RecyclerView(this)
        list.layoutManager = LinearLayoutManager(this)
        list.adapter = adapter
        MenuKeys.armRecyclerInitialFocus(list) // コントローラー接続時は開いた直後から先頭の行に選択がある状態にする
        root.addView(list, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))
        empty = TextView(this).apply {
            text = getString(R.string.history_empty) + "\n" + getString(R.string.history_note)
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
        reload() // 履歴から遊んで戻ってきたら、その記録も含めて出し直す
    }

    private fun reload() {
        rows = buildRows()
        adapter.notifyDataSetChanged()
        val has = rows.isNotEmpty()
        list.visibility = if (has) View.VISIBLE else View.GONE
        empty.visibility = if (has) View.GONE else View.VISIBLE
        clearButton.visibility = if (has) View.VISIBLE else View.GONE
    }

    /** 履歴を日付の見出しつきの行に組み立てる（日付は端末のタイムゾーンで分ける） */
    private fun buildRows(): List<Row> {
        val entries = store.playHistory()
        if (entries.isEmpty()) return emptyList()
        val existing = store.listRoms().mapTo(HashSet()) { it.name }
        val out = ArrayList<Row>()
        var lastDay = Long.MIN_VALUE
        for (e in entries) {
            val day = dayStart(e.time)
            if (day != lastDay) {
                out += Row.Header(dayLabel(day))
                lastDay = day
            }
            out += Row.Item(e, e.name in existing)
        }
        return out
    }

    /** その時刻が属する日の始まり（Calendar は端末のタイムゾーンで計算する） */
    private fun dayStart(t: Long): Long {
        val c = Calendar.getInstance()
        c.timeInMillis = t
        c.set(Calendar.HOUR_OF_DAY, 0)
        c.set(Calendar.MINUTE, 0)
        c.set(Calendar.SECOND, 0)
        c.set(Calendar.MILLISECOND, 0)
        return c.timeInMillis
    }

    private fun dayLabel(day: Long): String {
        val now = Calendar.getInstance()
        val today = dayStart(now.timeInMillis)
        now.add(Calendar.DAY_OF_YEAR, -1)
        val yesterday = dayStart(now.timeInMillis)
        return when (day) {
            today -> getString(R.string.history_today)
            yesterday -> getString(R.string.history_yesterday)
            else -> dateFmt.format(Date(day))
        }
    }

    private fun onEntryTap(item: Row.Item) {
        if (!item.exists) {
            // 一覧に無いゲームは起動せず、ショートカットが見つからないときと同じ知らせを出す
            Toast.makeText(this, getString(R.string.shortcut_missing, store.displayTitle(item.entry.name)), Toast.LENGTH_LONG).show()
            return
        }
        // ライブラリ・ショートカットと全く同じ起動の Intent（MainActivity が受けて起動する）
        startActivity(GameShortcuts.intent(this, item.entry.name))
    }

    private fun confirmClear() {
        PadDialog(this)
            .setTitle(R.string.history_clear)
            .setMessage(R.string.history_clear_confirm)
            .setPositiveButton(R.string.history_clear) { _, _ ->
                store.clearHistory()
                reload()
                Toast.makeText(this, R.string.history_cleared, Toast.LENGTH_SHORT).show()
            }
            .setNegativeButton(android.R.string.cancel, null)
            .show()
    }

    private val adapter = object : RecyclerView.Adapter<RecyclerView.ViewHolder>() {
        override fun getItemViewType(position: Int) = if (rows[position] is Row.Header) 0 else 1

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
                addView(TextView(parent.context).apply {
                    textSize = 16f
                    layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
                })
                addView(TextView(parent.context).apply { textSize = 14f })
            }
            return object : RecyclerView.ViewHolder(row) {}
        }

        override fun getItemCount() = rows.size

        override fun onBindViewHolder(holder: RecyclerView.ViewHolder, position: Int) {
            when (val r = rows[position]) {
                is Row.Header -> (holder.itemView as TextView).text = r.label
                is Row.Item -> {
                    val row = holder.itemView as LinearLayout
                    val nameTv = row.getChildAt(0) as TextView
                    val timeTv = row.getChildAt(1) as TextView
                    nameTv.text = store.displayTitleNoExt(r.entry.name)
                    timeTv.text = timeFmt.format(Date(r.entry.time))
                    // 一覧から消えたゲームは薄く出す（記録自体は残す）
                    val a = if (r.exists) 1f else 0.45f
                    nameTv.alpha = a
                    timeTv.alpha = a
                    row.setOnClickListener { onEntryTap(r) }
                }
            }
        }
    }
}
