package com.mgba.emulator

import android.content.SharedPreferences
import android.os.Bundle
import android.util.TypedValue
import android.view.HapticFeedbackConstants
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
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.Executors

/**
 * 並び変え専用の画面（3 つのメニュー共通。歯車／メニューの「並び変え」から開く）。
 *
 *   見た目はシンプルなメニューのゲーム一覧と同じ（item_rom の行・同じ並び）。
 *   ただし、ここではタップしてもゲームは起動しない。順序は画面の中だけで変わり、
 *   「保存」を押したときだけ手動の順序（library の manualOrder）へ記録する。
 *   保存せずに戻ると、変えた順序は捨てられる。
 *   並び順は 3 つのメニュー共通で 1 つ（manualOrder を全メニューが読む）。
 *   お気に入りがあるときは「お気に入り」の一覧も切り替えて出せて、そちらの並びは
 *   お気に入り専用の順序（library の favoritesOrder）へ記録し、3 つのメニューの
 *   お気に入り表示に反映される。お気に入りが 0 件のときは切り替え自体を出さない。
 *
 *   コントローラーでも並び変えできる（シンプルなメニューとはボタンの効果が違う）：
 *     十字キー上下 … フォーカスの移動（掴んでいる間は、掴んだ項目の移動）
 *     A（決定）    … 項目を掴む／置く（ゲームは起動しない）
 *     B（戻る）    … 掴んでいる項目を元の場所に戻す。掴んでいなければ保存せずに閉じる
 *     Y            … 保存して閉じる
 */
class ReorderActivity : AppCompatActivity() {
    private lateinit var store: RomStore
    private lateinit var lib: SharedPreferences
    private lateinit var list: RecyclerView
    private lateinit var adapter: ReorderAdapter
    private val thumbLoader = Executors.newSingleThreadExecutor()

    /** コントローラーで掴んでいる行（-1 = 掴んでいない）と、掴んだときの場所 */
    private var grabPos = -1
    private var grabOrigin = -1

    /** 「すべて」の並びと「お気に入り」の並び（どちらも画面の中だけの作業用。保存で初めて記録される） */
    private lateinit var allItems: MutableList<RomStore.RomEntry>
    private var favItems: MutableList<RomStore.RomEntry> = mutableListOf()
    private var showingFav = false
    private var tabAll: Button? = null
    private var tabFav: Button? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        store = RomStore(this)
        lib = Library.prefs(this)
        SystemBars.hide(this)

        val dp = resources.displayMetrics.density
        fun px(v: Int) = (v * dp).toInt()
        val root = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        // 題名と「保存」
        val header = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = android.view.Gravity.CENTER_VERTICAL
            setPadding(px(16), px(12), px(16), px(4))
        }
        header.addView(TextView(this).apply {
            text = getString(R.string.menu_reorder)
            setTextAppearance(androidx.appcompat.R.style.TextAppearance_AppCompat_Title)
        }, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        header.addView(Button(this).apply {
            text = getString(R.string.reorder_save)
            setOnClickListener { saveAndFinish() }
        })
        root.addView(header)
        root.addView(TextView(this).apply {
            text = getString(R.string.reorder_hint)
            setPadding(px(16), 0, px(16), px(8))
            setTextAppearance(androidx.appcompat.R.style.TextAppearance_AppCompat_Body1)
        })
        // 一覧（シンプルなメニューと同じ並び・同じ行）
        val entries = Library.sortedEntries(store, lib, store.listRoms())
        allItems = entries.toMutableList()
        val favs = Library.favorites(lib)
        favItems = allItems.filter { it.name in favs }.toMutableList()
        // お気に入りがあるときだけ、「すべて／お気に入り」の切り替えを出す（0 件なら出さない）
        if (favItems.isNotEmpty()) {
            val tabs = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                setPadding(px(16), 0, px(16), px(8))
            }
            tabAll = Button(this).apply { setOnClickListener { showList(false) } }
            tabFav = Button(this).apply { setOnClickListener { showList(true) } }
            tabs.addView(tabAll, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
            tabs.addView(tabFav, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
            root.addView(tabs)
            updateTabLabels()
        }
        adapter = ReorderAdapter(allItems)
        list = recyclerView()
        root.addView(list, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))
        if (entries.isEmpty()) {
            root.addView(TextView(this).apply {
                text = getString(R.string.empty_list)
                setPadding(px(16), px(16), px(16), px(16))
            })
        }
        setContentView(root)

        // 長押しで掴んで並び変え（タッチ）。離しても保存はしない（保存は「保存」を押したときだけ）
        ItemTouchHelper(object : ItemTouchHelper.SimpleCallback(ItemTouchHelper.UP or ItemTouchHelper.DOWN, 0) {
            override fun isLongPressDragEnabled() = true
            override fun onMove(rv: RecyclerView, vh: RecyclerView.ViewHolder, target: RecyclerView.ViewHolder): Boolean {
                val from = vh.bindingAdapterPosition
                val to = target.bindingAdapterPosition
                if (from < 0 || to < 0) return false
                adapter.moveItem(from, to)
                if (grabPos == from) grabPos = to // パッドで掴んでいる行をタッチで動かしたら、印も付いていく
                return true
            }
            override fun onSwiped(vh: RecyclerView.ViewHolder, dir: Int) {}
            override fun onSelectedChanged(vh: RecyclerView.ViewHolder?, actionState: Int) {
                super.onSelectedChanged(vh, actionState)
                // パッドで掴んでいる最中にタッチのドラッグが始まったら、掴みはその場で置く（取り消しにはしない）
                if (actionState == ItemTouchHelper.ACTION_STATE_DRAG && grabPos >= 0) dropGrab()
            }
        }).attachToRecyclerView(list)
    }

    private fun recyclerView(): RecyclerView {
        val rv = RecyclerView(this)
        rv.layoutManager = LinearLayoutManager(this)
        rv.adapter = adapter
        return rv
    }

    override fun onResume() {
        super.onResume()
        SystemBars.hide(this)
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (hasFocus) SystemBars.hide(this)
    }

    override fun onDestroy() {
        thumbLoader.shutdownNow()
        super.onDestroy()
    }

    /** 「保存」：今の並びを手動の順序として記録して閉じる（ボックス／カートリッジのメニューが読むのと同じ場所・形式） */
    private fun saveAndFinish() {
        if (allItems.isNotEmpty()) Library.setManualOrder(lib, allItems.map { it.name })
        // お気に入りの並びは専用の順序へ（3 つのメニューのお気に入り表示が読む）
        if (favItems.isNotEmpty()) Library.setFavoritesOrder(lib, favItems.map { it.name })
        finish()
    }

    /** 「すべて／お気に入り」の一覧の切り替え（作業中の並びは両方とも覚えたまま。掴みは外す） */
    private fun showList(fav: Boolean) {
        if (showingFav == fav) return
        if (grabPos >= 0) dropGrab()
        showingFav = fav
        adapter.submitList(if (fav) favItems else allItems)
        list.scrollToPosition(0)
        updateTabLabels()
    }

    private fun updateTabLabels() {
        tabAll?.text = (if (!showingFav) "✓ " else "") + getString(R.string.boxmenu_tab_all)
        tabFav?.text = (if (showingFav) "✓ " else "") + getString(R.string.boxmenu_tab_fav)
    }

    // ---- コントローラーでの並び変え ----
    override fun dispatchKeyEvent(event: KeyEvent): Boolean {
        if (event.action == KeyEvent.ACTION_DOWN) {
            // Y は保存して閉じる（決定・キャンセルの置き換え対象ではないボタンなので、元のキーで見る）
            if (event.keyCode == KeyEvent.KEYCODE_BUTTON_Y) { saveAndFinish(); return true }
            // 決定・キャンセルは設定に合わせて置き換える（設定画面と同じ MenuKeys.translated）
            when (MenuKeys.translated(this, event).keyCode) {
                KeyEvent.KEYCODE_DPAD_UP -> if (grabPos >= 0) { moveGrabbed(-1); return true }
                KeyEvent.KEYCODE_DPAD_DOWN -> if (grabPos >= 0) { moveGrabbed(1); return true }
                KeyEvent.KEYCODE_DPAD_CENTER, KeyEvent.KEYCODE_ENTER -> { toggleGrab(); return true }
                KeyEvent.KEYCODE_BACK -> if (grabPos >= 0) { cancelGrab(); return true } // 掴んでいないときは通常の「戻る」（保存せず閉じる）
            }
        }
        return super.dispatchKeyEvent(event)
    }

    /** フォーカスのある行の位置（無ければ -1） */
    private fun focusedPos(): Int {
        val f = list.findFocus() ?: return -1
        return list.getChildAdapterPosition(f)
    }

    private fun focusRow(pos: Int) {
        if (pos !in 0 until adapter.itemCount) return
        list.scrollToPosition(pos)
        list.post { list.findViewHolderForAdapterPosition(pos)?.itemView?.requestFocus() }
    }

    /** A：掴む／置く */
    private fun toggleGrab() {
        if (grabPos >= 0) { dropGrab(); return }
        val pos = focusedPos()
        if (pos < 0) { focusRow(0); return } // フォーカスが無ければ、まず先頭に合わせる（掴むのは次の A）
        grabPos = pos
        grabOrigin = pos
        adapter.notifyItemChanged(pos)
        window.decorView.performHapticFeedback(HapticFeedbackConstants.LONG_PRESS)
    }

    /** 掴みを置く（今の場所で確定。この画面を出るまでは保存されない） */
    private fun dropGrab() {
        val pos = grabPos
        grabPos = -1
        grabOrigin = -1
        if (pos >= 0) adapter.notifyItemChanged(pos)
        window.decorView.performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY)
    }

    /** B：掴んだ項目を、掴んだときの場所へ戻す */
    private fun cancelGrab() {
        val from = grabPos
        val to = grabOrigin
        grabPos = -1
        grabOrigin = -1
        if (from >= 0 && to >= 0 && from != to) adapter.moveItem(from, to)
        if (from >= 0) adapter.notifyItemChanged(to)
        if (to >= 0) { focusRow(to); list.scrollToPosition(to) }
    }

    /** 十字キー：掴んだ項目を 1 つ上／下へ動かす */
    private fun moveGrabbed(dir: Int) {
        val from = grabPos
        val to = from + dir
        if (from < 0 || to !in 0 until adapter.itemCount) return
        adapter.moveItem(from, to)
        grabPos = to
        // 掴んだ行が見えるように付いていく
        val lm = list.layoutManager as LinearLayoutManager
        if (to < lm.findFirstVisibleItemPosition() || to > lm.findLastVisibleItemPosition()) list.scrollToPosition(to)
        list.post { list.findViewHolderForAdapterPosition(to)?.itemView?.requestFocus() }
    }

    /** シンプルなメニューの一覧と同じ行（item_rom）。タップしても起動しない（フォーカスだけ） */
    private inner class ReorderAdapter(private var items: MutableList<RomStore.RomEntry>) :
        RecyclerView.Adapter<RomHolder>() {
        private val fmt = SimpleDateFormat("yyyy/M/d HH:mm", Locale.JAPAN)

        /** 出す一覧を差し替える（すべて ⇔ お気に入り） */
        fun submitList(newItems: MutableList<RomStore.RomEntry>) {
            items = newItems
            notifyDataSetChanged()
        }

        fun moveItem(from: Int, to: Int) {
            if (from == to || from !in items.indices || to !in items.indices) return
            val e = items.removeAt(from)
            items.add(to, e)
            notifyItemMoved(from, to)
        }

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int) =
            RomHolder(LayoutInflater.from(parent.context).inflate(R.layout.item_rom, parent, false))

        override fun getItemCount() = items.size

        override fun onBindViewHolder(h: RomHolder, position: Int) {
            val rom = items[position]
            h.title.text = (if (rom.name in Library.favorites(lib)) "★ " else "") + rom.nameWithoutExtension
            h.badge.text = when (rom.extension) {
                "gba", "agb", "mb" -> "GBA"
                "gbc", "cgb" -> "GBC"
                else -> "GB"
            }
            // 画像はシンプルなメニューと同じ選び方（設定で画面写真を優先にもできる）
            val box = BoxArt.file(store, rom.name)
            val preferShot = GameConfig.globalPrefs(this@ReorderActivity).getString("listImage", "box") == "shot"
            val shot = store.thumbFile(rom.name)
            val thumb = if (preferShot && shot.exists()) shot else box
            val px = (88 * resources.displayMetrics.density).toInt()
            h.thumb.tag = thumb.absolutePath
            val cached = BoxArt.thumbCached(thumb, px)
            val sameRow = h.thumb.getTag(R.id.title) == rom.name
            if (cached != null) { h.thumb.setImageBitmap(cached); h.thumb.setTag(R.id.thumb, thumb.absolutePath) }
            else if (!thumb.exists()) { if (!sameRow || h.thumb.drawable == null) h.thumb.setImageResource(R.drawable.ic_no_boxart) }
            else if (!thumbLoader.isShutdown) thumbLoader.execute {
                val bmp = runCatching { BoxArt.thumb(thumb, px) }.getOrNull()
                h.thumb.post {
                    if (h.thumb.tag != thumb.absolutePath) return@post
                    if (bmp != null) h.thumb.setImageBitmap(bmp) else h.thumb.setImageResource(R.drawable.ic_no_boxart)
                    h.thumb.setTag(R.id.thumb, thumb.absolutePath)
                }
            }
            h.thumb.setTag(R.id.title, rom.name)
            val played = store.lastPlayed(rom.name)
            val parts = mutableListOf<String>()
            parts += if (played > 0) getString(R.string.last_played, fmt.format(Date(played))) else getString(R.string.never_played)
            val patches = store.patchesFor(rom.name)
            if (patches.isNotEmpty()) parts += getString(R.string.patch_label, patches.joinToString("・") { store.patchDisplayName(it) })
            if (rom.uri != null) parts += getString(R.string.from_folder)
            h.sub.text = parts.joinToString("　")
            // コントローラーのフォーカスを当てられるようにする。タップでは何も起きない（起動しない）
            h.itemView.isFocusable = true
            h.itemView.isFocusableInTouchMode = false
            // パッドで掴んでいる行は、色と大きさで分かるようにする
            if (position == grabPos) {
                h.itemView.setBackgroundColor(0x3D448AFF.toInt())
                h.itemView.scaleX = 1.03f
                h.itemView.scaleY = 1.03f
            } else {
                val tv = TypedValue()
                if (theme.resolveAttribute(android.R.attr.selectableItemBackground, tv, true)) h.itemView.setBackgroundResource(tv.resourceId)
                h.itemView.scaleX = 1f
                h.itemView.scaleY = 1f
            }
        }
    }
}
