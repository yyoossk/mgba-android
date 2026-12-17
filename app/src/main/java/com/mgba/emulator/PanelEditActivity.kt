package com.mgba.emulator

import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.view.KeyEvent
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.Button
import android.widget.LinearLayout
import android.widget.TextView
import androidx.appcompat.app.AppCompatActivity
import androidx.recyclerview.widget.ItemTouchHelper
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView

/**
 * 2 つ目の画面のパネルに出すボタンの編集画面（並び変え画面と同じ作り）。
 *
 *   出す項目・順番・長押しの割り当てはこの画面の中だけで変わり、「保存」を押したときだけ記録する。
 *   「キャンセル」か戻る操作では捨てられる。
 *   項目の元は PanelItems.panelActions（「機能の割り当て」から一時停止を除いたもの）で、追加はその中から選ぶ。
 *   並び変えは長押しの引っ張りと、行の「上へ／下へ」の両方でできる。
 *   長押しの割り当ては、行の「長押し：…」をタップして選ぶ（「なし」で消える）。
 *
 *   開き方は 2 通り：
 *     EXTRA_ROM なし＝共通の並び（設定から）。EXTRA_ROM あり＝そのゲームだけの並び（ゲームごとの設定から）。
 *     ゲーム側は、専用の並びが無ければ共通の並びから始めて、保存で専用になる。
 *     「共通の並びに戻す」で専用の記録を消すと、また共通の並びに戻る。
 */
class PanelEditActivity : AppCompatActivity() {
    private lateinit var adapter: PanelAdapter
    private val items: MutableList<KeyMap.Action> = mutableListOf()
    private val longMap: MutableMap<KeyMap.Action, KeyMap.Action> = LinkedHashMap()
    private var romName: String? = null
    private var store: RomStore? = null

    override fun dispatchKeyEvent(event: KeyEvent): Boolean = super.dispatchKeyEvent(MenuKeys.translated(this, event))

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        OledBlack.apply(this) // 有機EL の本当の黒（夜の面だけ・画面を作る前）
        SystemBars.hide(this)
        romName = intent.getStringExtra(EXTRA_ROM)
        if (romName != null) store = RomStore(this)
        loadCurrent()

        val dp = resources.displayMetrics.density
        fun px(v: Int) = (v * dp).toInt()
        fun compact(b: Button) = b.apply { minimumHeight = px(40); minHeight = px(40) }
        val root = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        // 題名と「キャンセル」「保存」（並び変え画面と同じ並び）
        val header = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = android.view.Gravity.CENTER_VERTICAL
            setPadding(px(16), px(6), px(16), px(2))
        }
        header.addView(TextView(this).apply {
            text = getString(R.string.panel_title)
            setTextAppearance(androidx.appcompat.R.style.TextAppearance_AppCompat_Title)
        }, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        // バッテリー残量（全てのメニューで共用の部品）
        header.addView(BatteryIndicator.create(this, gated = false),
            LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { marginStart = px(12); marginEnd = px(4) })
        header.addView(compact(Button(this).apply {
            text = getString(android.R.string.cancel)
            setOnClickListener { finish() }
        }))
        header.addView(compact(Button(this).apply {
            text = getString(R.string.reorder_save)
            setOnClickListener { saveAndFinish() }
        }), LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { marginStart = px(8) })
        root.addView(header)
        root.addView(TextView(this).apply {
            setPadding(px(16), 0, px(16), px(4))
            setTextAppearance(androidx.appcompat.R.style.TextAppearance_AppCompat_Caption)
            text = getString(R.string.panel_hint)
        })
        adapter = PanelAdapter()
        val list = RecyclerView(this)
        list.layoutManager = LinearLayoutManager(this)
        list.adapter = adapter
        root.addView(list, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))
        // ゲーム側だけ：専用の並びを消して共通に戻す
        if (romName != null) {
            root.addView(compact(Button(this).apply {
                text = getString(R.string.panel_clear_game)
                setOnClickListener { clearGameLayout() }
            }), LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                marginStart = px(16); marginEnd = px(16); topMargin = px(6)
            })
        }
        // 追加は一番下に 1 つ（機能の割り当ての中から、まだ出していないものを選ぶ）
        root.addView(compact(Button(this).apply {
            text = getString(R.string.panel_add)
            setOnClickListener { showAddPicker() }
        }), LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
            marginStart = px(16); marginEnd = px(16); topMargin = px(6); bottomMargin = px(10)
        })
        setContentView(root)

        // 長押しで掴んで並び変え（タッチ。並び変え画面と同じ）
        ItemTouchHelper(object : ItemTouchHelper.SimpleCallback(ItemTouchHelper.UP or ItemTouchHelper.DOWN, 0) {
            override fun isLongPressDragEnabled() = true
            override fun onMove(rv: RecyclerView, vh: RecyclerView.ViewHolder, target: RecyclerView.ViewHolder): Boolean {
                val from = vh.bindingAdapterPosition
                val to = target.bindingAdapterPosition
                if (from < 0 || to < 0) return false
                adapter.moveItem(from, to)
                return true
            }
            override fun onSwiped(vh: RecyclerView.ViewHolder, dir: Int) {}
        }).attachToRecyclerView(list)
    }

    override fun onResume() {
        super.onResume()
        SystemBars.hide(this)
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (hasFocus) SystemBars.hide(this)
    }

    /** 今効いている並びと長押しを読む（ゲーム側は専用があればそれ、無ければ共通） */
    private fun loadCurrent() {
        val global = GameConfig.globalPrefs(this)
        val rom = romName
        val st = store
        items.clear()
        longMap.clear()
        if (rom != null && st != null) {
            items += PanelItems.parse(st.panelItemsRaw(rom)) ?: PanelItems.load(global)
            longMap.putAll(
                if (st.panelLongRaw(rom) != null) PanelItems.parseLong(st.panelLongRaw(rom))
                else PanelItems.loadLong(global)
            )
        } else {
            items += PanelItems.load(global)
            longMap.putAll(PanelItems.loadLong(global))
        }
        // パネルに出ていない項目の長押しは意味を持たないので落とす
        longMap.keys.retainAll(items.toSet())
    }

    /** 「保存」：今の並びと長押しをそのまま記録して閉じる */
    private fun saveAndFinish() {
        val rom = romName
        val st = store
        // 出していない項目の長押しは記録しない
        longMap.keys.retainAll(items.toSet())
        if (rom != null && st != null) {
            st.setPanelItems(rom, PanelItems.serialize(items))
            st.setPanelLong(rom, PanelItems.serializeLong(longMap))
        } else {
            val global = GameConfig.globalPrefs(this)
            PanelItems.save(global, items)
            PanelItems.saveLong(global, longMap)
        }
        finish()
    }

    /** ゲーム側の専用の並びを消し、共通の並びで編集を続ける */
    private fun clearGameLayout() {
        val rom = romName ?: return
        val st = store ?: return
        st.setPanelItems(rom, null)
        st.setPanelLong(rom, null)
        loadCurrent()
        adapter.notifyDataSetChanged()
    }

    /** 追加：パネルに出せる操作の一覧から、まだパネルに出していないものを 1 つ選ぶ
     * （一時停止はパネルには出さないので、候補にも入れない。PanelItems.panelActions を参照） */
    private fun showAddPicker() {
        val rest = PanelItems.panelActions.filter { it !in items }
        if (rest.isEmpty()) {
            android.widget.Toast.makeText(this, R.string.panel_add_none, android.widget.Toast.LENGTH_SHORT).show()
            return
        }
        PadDialog(this)
            .setTitle(R.string.panel_add)
            .setItems(rest.map { it.label(this) }.toTypedArray()) { _, which ->
                items += rest[which]
                adapter.notifyItemInserted(items.size - 1)
            }
            .setNegativeButton(android.R.string.cancel, null)
            .show()
    }

    /** 長押しの割り当てを選ぶ（先頭の「なし」で消える）。候補はパネルに出せる操作だけ */
    private fun showLongPicker(action: KeyMap.Action) {
        val labels = mutableListOf(getString(R.string.panel_long_unset))
        labels += PanelItems.panelActions.map { it.label(this) }
        PadDialog(this)
            .setTitle(R.string.panel_long_title)
            .setItems(labels.toTypedArray()) { _, which ->
                if (which == 0) longMap.remove(action)
                else longMap[action] = PanelItems.panelActions[which - 1]
                val pos = items.indexOf(action)
                if (pos >= 0) adapter.notifyItemChanged(pos)
            }
            .setNegativeButton(android.R.string.cancel, null)
            .show()
    }

    private inner class PanelAdapter : RecyclerView.Adapter<PanelHolder>() {
        fun moveItem(from: Int, to: Int) {
            if (from == to || from !in items.indices || to !in items.indices) return
            val e = items.removeAt(from)
            items.add(to, e)
            notifyItemMoved(from, to)
        }

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int) =
            PanelHolder(LayoutInflater.from(parent.context).inflate(R.layout.item_panel_action, parent, false))

        override fun getItemCount() = items.size

        override fun onBindViewHolder(h: PanelHolder, position: Int) {
            val action = items[position]
            h.title.text = action.label(this@PanelEditActivity)
            val long = longMap[action]
            h.longLabel.text = getString(
                R.string.panel_long_label,
                long?.label(this@PanelEditActivity) ?: getString(R.string.panel_long_unset),
            )
            h.longLabel.setOnClickListener {
                val p = h.bindingAdapterPosition
                if (p in items.indices) showLongPicker(items[p])
            }
            h.up.isEnabled = position > 0
            h.down.isEnabled = position < items.size - 1
            h.up.setOnClickListener { val p = h.bindingAdapterPosition; if (p > 0) moveItem(p, p - 1) }
            h.down.setOnClickListener { val p = h.bindingAdapterPosition; if (p in 0 until items.size - 1) moveItem(p, p + 1) }
            h.remove.setOnClickListener {
                val p = h.bindingAdapterPosition
                if (p in items.indices) {
                    longMap.remove(items[p])
                    items.removeAt(p)
                    notifyItemRemoved(p)
                    notifyItemRangeChanged(p, items.size - p)
                }
            }
        }
    }

    private class PanelHolder(view: View) : RecyclerView.ViewHolder(view) {
        val title: TextView = view.findViewById(R.id.panel_item_title)
        val longLabel: TextView = view.findViewById(R.id.panel_item_long)
        val up: Button = view.findViewById(R.id.panel_item_up)
        val down: Button = view.findViewById(R.id.panel_item_down)
        val remove: Button = view.findViewById(R.id.panel_item_remove)
    }

    companion object {
        const val EXTRA_ROM = "rom"

        /** ゲームごとの設定から、そのゲームの並びの編集を開く */
        fun openGame(context: Context, romName: String) {
            context.startActivity(Intent(context, PanelEditActivity::class.java).putExtra(EXTRA_ROM, romName))
        }
    }
}
