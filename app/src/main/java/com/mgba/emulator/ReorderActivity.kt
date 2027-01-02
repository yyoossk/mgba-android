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
 * 並び変え専用の画面（3 つのメニュー共通。歯車／メニューの「手動で並び変え」から開く）。
 *
 *   見た目はシンプルなメニューのゲーム一覧と同じ（item_rom の行・同じ並び）。
 *   ただし、ここではタップしてもゲームは起動しない。順序は画面の中だけで変わり、
 *   「保存」を押したときだけ手動の順序（library の manualOrder）へ記録する。
 *   「キャンセル」か戻る操作で保存せずに閉じると、変えた順序は捨てられる。
 *   この画面で直すのは手動の順序だけ（3 つのメニュー共通で 1 つ。全メニューが読む）。
 *   並び順（最近遊んだ順・名前の順など）の選択はこの画面には無く、各メニューの
 *   「並び順」から変える（この画面は並び順の選択には関わらない）。
 *   お気に入りがあるときは「お気に入り」の一覧も切り替えて出せて、そちらの並びは
 *   お気に入り専用の順序（library の favoritesOrder）へ記録し、3 つのメニューの
 *   お気に入り表示に反映される。お気に入りが 0 件のときは切り替え自体を出さない。
 *   保存では、手動の順序（manualOrder・favoritesOrder）をまとめて記録する。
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
    /** コレクションごとの作業用の並び（コレクションがあるときだけ。保存で初めて記録される） */
    private var colItems: MutableMap<String, MutableList<RomStore.RomEntry>> = mutableMapOf()
    /** いま出している一覧の鍵（"all" / "fav" / "col:<id>"） */
    private var currentTab = "all"
    private var tabAll: Button? = null
    private var tabFav: Button? = null
    private var colTabBtns: MutableMap<String, Button> = mutableMapOf()

    companion object {
        /** このコレクションのタブで開く（コレクションの中の並び替え） */
        const val EXTRA_COLLECTION = "reorderCollection"
        /** お気に入りのタブで開く（お気に入りの並び替え） */
        const val EXTRA_FAVORITES = "reorderFavorites"

        // 作り直しを越えて作業中の状態を残すための鍵（onSaveInstanceState）
        private const val STATE_TAB = "reorderTab"
        private const val STATE_ALL = "reorderAll"
        private const val STATE_FAV = "reorderFav"
        private const val STATE_COL_PREFIX = "reorderCol:"
        private const val STATE_SCROLL_POS = "reorderScrollPos"
        private const val STATE_SCROLL_OFFSET = "reorderScrollOffset"
        private const val STATE_GRAB_POS = "reorderGrabPos"
        private const val STATE_GRAB_ORIGIN = "reorderGrabOrigin"
    }

    private var hintView: TextView? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        OledBlack.apply(this) // 有機EL の本当の黒（夜の面だけ・画面を作る前）
        store = RomStore(this)
        lib = Library.prefs(this)
        SystemBars.hide(this)

        val dp = resources.displayMetrics.density
        fun px(v: Int) = (v * dp).toInt()
        // この画面のボタンは少し低くし、上の段数を減らして、一覧の表示領域を広げる
        fun compact(b: Button) = b.apply { minimumHeight = px(40); minHeight = px(40) }
        val root = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        // 題名と「キャンセル」「保存」（余白を詰めた 1 行。キャンセルは保存の左）
        val header = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = android.view.Gravity.CENTER_VERTICAL
            setPadding(px(16), px(6), px(16), px(2))
        }
        header.addView(TextView(this).apply {
            text = getString(R.string.menu_reorder)
            setTextAppearance(androidx.appcompat.R.style.TextAppearance_AppCompat_Title)
        }, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        // バッテリー残量（題名とボタンの間。全てのメニューで共用の部品）
        header.addView(BatteryIndicator.create(this, gated = false),
            LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { marginStart = px(12); marginEnd = px(4) })
        // 「キャンセル」：変更は保存するまで記録されないので、そのまま閉じれば破棄になる
        header.addView(compact(Button(this).apply {
            text = getString(android.R.string.cancel)
            setOnClickListener { finish() }
        }))
        header.addView(compact(Button(this).apply {
            text = getString(R.string.reorder_save)
            setOnClickListener { saveAndFinish() }
        }), LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { marginStart = px(8) })
        root.addView(header)
        // 説明文は小さい文字で添える（一覧の邪魔をしない。要点の文面はそのまま）
        hintView = TextView(this).apply {
            setPadding(px(16), 0, px(16), px(4))
            setTextAppearance(androidx.appcompat.R.style.TextAppearance_AppCompat_Caption)
            text = getString(R.string.reorder_hint)
        }
        root.addView(hintView)
        // 一覧（シンプルなメニューと同じ並び・同じ行。並びはいつも手動の順序）
        val entries = manualLists()
        allItems = entries.first
        favItems = entries.second
        // コレクションの作業用リスト（コレクションがあるときだけ作る。ゲートはここ：
        // コレクションが 1 つも無ければ、この画面にコレクションの切り替えは一切出ない）
        val cols = Library.collections(lib)
        for (c in cols) colItems[c.id] = collectionList(c.id)
        // 開始するタブ（コレクション指定／お気に入り指定があればそこから。無ければ従来どおり「すべて」）
        val startCol = intent.getStringExtra(EXTRA_COLLECTION)?.takeIf { id -> cols.any { it.id == id } }
        currentTab = when {
            startCol != null -> "col:$startCol"
            intent.getBooleanExtra(EXTRA_FAVORITES, false) && favItems.isNotEmpty() -> "fav"
            else -> "all"
        }
        // 作り直し（configChanges で防げない変更など）で戻ってきたときは、覚えておいた
        // 作業中の並び・タブ・掴みを引き継ぐ（記録済みの並びへ黙って戻らないように）
        if (savedInstanceState != null) {
            savedInstanceState.getStringArrayList(STATE_ALL)?.let { applySavedOrder(allItems, it) }
            savedInstanceState.getStringArrayList(STATE_FAV)?.let { applySavedOrder(favItems, it) }
            for ((id, items) in colItems) {
                savedInstanceState.getStringArrayList(STATE_COL_PREFIX + id)?.let { applySavedOrder(items, it) }
            }
            val savedTab = savedInstanceState.getString(STATE_TAB)
            currentTab = when {
                savedTab == "fav" && favItems.isNotEmpty() -> "fav"
                savedTab != null && savedTab.startsWith("col:") && colItems.containsKey(savedTab.substring(4)) -> savedTab
                savedTab == "all" -> "all"
                else -> currentTab
            }
            grabPos = savedInstanceState.getInt(STATE_GRAB_POS, -1)
            grabOrigin = savedInstanceState.getInt(STATE_GRAB_ORIGIN, -1)
            val tabItems = when {
                currentTab == "fav" -> favItems
                currentTab.startsWith("col:") -> colItems[currentTab.substring(4)] ?: allItems
                else -> allItems
            }
            if (grabPos !in tabItems.indices) { grabPos = -1; grabOrigin = -1 }
        }
        // 「すべて／お気に入り／コレクション」の切り替えを 1 行に出す
        // （お気に入りもコレクションも無ければ従来どおり出さない）
        if (favItems.isNotEmpty() || cols.isNotEmpty()) {
            val controls = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = android.view.Gravity.CENTER_VERTICAL
                setPadding(px(16), 0, px(16), px(6))
            }
            // 切り替えは従来どおり右寄せにするための空き（コレクションがあって横に長いときはスクロール側が優先）
            if (cols.isEmpty()) controls.addView(View(this), LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
            tabAll = compact(Button(this).apply { setOnClickListener { showList("all") } })
            controls.addView(tabAll)
            if (favItems.isNotEmpty()) {
                tabFav = compact(Button(this).apply { setOnClickListener { showList("fav") } })
                controls.addView(tabFav, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { marginStart = px(8) })
            }
            for (c in cols) {
                val b = compact(Button(this).apply { setOnClickListener { showList("col:" + c.id) } })
                colTabBtns[c.id] = b
                controls.addView(b, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { marginStart = px(8) })
            }
            if (cols.isNotEmpty()) {
                val scroll = android.widget.HorizontalScrollView(this).apply { isHorizontalScrollBarEnabled = false }
                scroll.addView(controls)
                root.addView(scroll)
            } else {
                root.addView(controls)
            }
            updateTabLabels()
        }
        adapter = ReorderAdapter(when {
            currentTab == "fav" -> favItems
            currentTab.startsWith("col:") -> colItems[currentTab.substring(4)] ?: allItems
            else -> allItems
        })
        list = recyclerView()
        root.addView(list, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))
        if (allItems.isEmpty()) {
            root.addView(TextView(this).apply {
                text = getString(R.string.empty_list)
                setPadding(px(16), px(16), px(16), px(16))
            })
        }
        // 窓は端まで使い、帯と切り欠きの分の余白は内容側で受ける（MainActivity・
        // SkinBrowserActivity と同じ切り離し。システムバーの出入りで内容全体の
        // 大きさが変わらないように）
        androidx.core.view.WindowCompat.setDecorFitsSystemWindows(window, false)
        setContentView(root)
        androidx.core.view.ViewCompat.setOnApplyWindowInsetsListener(root) { v, insets ->
            val ins = insets.getInsets(
                androidx.core.view.WindowInsetsCompat.Type.systemBars() or
                    androidx.core.view.WindowInsetsCompat.Type.displayCutout())
            v.setPadding(ins.left, ins.top, ins.right, ins.bottom)
            insets
        }
        androidx.core.view.ViewCompat.requestApplyInsets(root)
        // 作り直しで戻ってきたときは、スクロール位置も元の場所へ戻す
        if (savedInstanceState != null) {
            val pos = savedInstanceState.getInt(STATE_SCROLL_POS, -1)
            if (pos >= 0) (list.layoutManager as? LinearLayoutManager)
                ?.scrollToPositionWithOffset(pos, savedInstanceState.getInt(STATE_SCROLL_OFFSET, 0))
        }

        // 長押しで掴んで並び変え（タッチ）。離しても保存はしない（保存は「保存」を押したときだけ）
        ItemTouchHelper(object : ItemTouchHelper.SimpleCallback(ItemTouchHelper.UP or ItemTouchHelper.DOWN, 0) {
            // この画面はいつも手動の順序を直す画面なので、引っ張っての並び変えは常時有効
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

    /**
     * 作り直し（configChanges で防げない変更や、プロセスの作り直し）でも、保存前の
     * 作業中の並び・タブ・スクロール・掴みが黙って消えないように覚えておく
     */
    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.putString(STATE_TAB, currentTab)
        outState.putStringArrayList(STATE_ALL, ArrayList(allItems.map { it.name }))
        outState.putStringArrayList(STATE_FAV, ArrayList(favItems.map { it.name }))
        for ((id, items) in colItems) {
            outState.putStringArrayList(STATE_COL_PREFIX + id, ArrayList(items.map { it.name }))
        }
        val lm = list.layoutManager as? LinearLayoutManager
        val pos = lm?.findFirstVisibleItemPosition() ?: -1
        outState.putInt(STATE_SCROLL_POS, pos)
        outState.putInt(STATE_SCROLL_OFFSET, if (pos >= 0) lm?.findViewByPosition(pos)?.top ?: 0 else 0)
        outState.putInt(STATE_GRAB_POS, grabPos)
        outState.putInt(STATE_GRAB_ORIGIN, grabOrigin)
    }

    /**
     * 作り直しの前に覚えた並び（ROM 名の並び）を、作り直した作業用リストへ当て直す。
     * 覚えた並びに無いゲームは元の並びのまま後ろに残り、消えたゲームは落ちる
     * （collectionList の手動順序の当て方と同じ考え方）
     */
    private fun applySavedOrder(items: MutableList<RomStore.RomEntry>, names: List<String>) {
        if (names.isEmpty() || items.isEmpty()) return
        val idx = HashMap<String, Int>(names.size)
        names.forEachIndexed { i, n -> idx[n] = i }
        items.sortWith(compareBy { idx[it.name] ?: Int.MAX_VALUE })
    }

    override fun onDestroy() {
        thumbLoader.shutdownNow()
        super.onDestroy()
    }

    /**
     * 「保存」：今の並びそのものを記録して閉じる（ボックス／カートリッジのメニューが読むのと同じ場所・形式）。
     * 手動の順序を記録すると並び順の方式も「手動」になる（Library.setManualOrder の決まり。
     * 方式そのものは各メニューの「並び順」からいつでも変えられる。この画面は方式の選択を持たない）
     */
    private fun saveAndFinish() {
        if (allItems.isNotEmpty()) Library.setManualOrder(lib, allItems.map { it.name })
        // "sort" はプロセスをまたぐ項目なので、ほかの書き込みと同じく commit() で
        // ファイルまで同期させる（Library.syncCrossKeysFromFile の説明を参照）
        else lib.edit().putInt("sort", Library.SORT_MANUAL).commit()
        // お気に入りの並びは専用の順序へ（3 つのメニューのお気に入り表示が読む）
        if (favItems.isNotEmpty()) Library.setFavoritesOrder(lib, favItems.map { it.name })
        // コレクションの並びはコレクションごとの専用の順序へ（全体の順序・ほかの
        // コレクションの順序には触らない。そのコレクションを手動の順序で見るときだけ効く）
        for ((id, items) in colItems) Library.setCollectionManualOrder(lib, id, items.map { it.name })
        RecentGamesWidget.refresh(applicationContext) // お気に入りモードのウィジェットの並びへ反映
        finish()
    }

    /** 手動の順序で並べた「すべて」と「お気に入り」の一覧（お気に入りは「すべて」の中のお気に入り分） */
    private fun manualLists(): Pair<MutableList<RomStore.RomEntry>, MutableList<RomStore.RomEntry>> {
        val all = Library.sortedEntries(store, lib, store.listRoms(), Library.SORT_MANUAL).toMutableList()
        val favs = Library.favorites(lib)
        return all to all.filter { it.name in favs }.toMutableList()
    }

    /**
     * コレクションの作業用リスト：所属しているゲームを、そのコレクションの中の
     * 手動の順序（記録が無ければ全体の手動の順序）で並べたもの
     */
    private fun collectionList(id: String): MutableList<RomStore.RomEntry> {
        val members = Library.collectionMembers(lib, id)
        val base = Library.sortedEntries(store, lib, store.listRoms(), Library.SORT_MANUAL).filter { it.name in members }
        val order = Library.collectionManualOrder(lib, id)
        if (order.isEmpty()) return base.toMutableList()
        val idx = HashMap<String, Int>(order.size)
        order.forEachIndexed { i, n -> idx[n] = i }
        return base.sortedWith(compareBy { idx[it.name] ?: Int.MAX_VALUE }).toMutableList()
    }

    /** 一覧の切り替え（作業中の並びは全部覚えたまま。掴みは外す） */
    private fun showList(tab: String) {
        if (currentTab == tab) return
        if (grabPos >= 0) dropGrab()
        currentTab = tab
        adapter.submitList(
            when {
                tab == "fav" -> favItems
                tab.startsWith("col:") -> colItems[tab.substring(4)] ?: allItems
                else -> allItems
            }
        )
        list.scrollToPosition(0)
        updateTabLabels()
    }

    private fun updateTabLabels() {
        tabAll?.text = (if (currentTab == "all") "✓ " else "") + getString(R.string.boxmenu_tab_all)
        tabFav?.text = (if (currentTab == "fav") "✓ " else "") + getString(R.string.boxmenu_tab_fav)
        val cols = Library.collections(lib)
        for ((id, b) in colTabBtns) {
            val name = cols.firstOrNull { it.id == id }?.name ?: id
            b.text = (if (currentTab == "col:$id") "✓ " else "") + name
        }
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
                KeyEvent.KEYCODE_BACK -> if (grabPos >= 0) { cancelGrab(); return true } // 掴んでいないときは通常の「戻る」（保存せず閉じる＝キャンセルと同じ）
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

        /**
         * 行の中身（画像・印・文字）だけを拡大／縮小する。行そのもの（枠・背景）は
         * 元の大きさのままなので、拡大しても中身は行の余白の内側に収まり、
         * 枠を超えてはみ出さない
         */
        private fun setRowContentScale(row: View, scale: Float) {
            val g = row as? ViewGroup ?: return
            for (i in 0 until g.childCount) {
                val c = g.getChildAt(i)
                c.scaleX = scale
                c.scaleY = scale
            }
        }

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int) =
            RomHolder(LayoutInflater.from(parent.context).inflate(R.layout.item_rom, parent, false))

        override fun getItemCount() = items.size

        override fun onBindViewHolder(h: RomHolder, position: Int) {
            val rom = items[position]
            h.title.text = (if (rom.name in Library.favorites(lib)) "★ " else "") + store.displayTitleNoExt(rom.name)
            // 機種の印もタブの振り分けと同じくヘッダーで決める（拡張子と中身が食い違うと印とタブが食い違っていた）
            h.badge.text = when (Library.platformOf(store, rom)) {
                0 -> "GBA"
                1 -> "GBC"
                else -> "GB"
            }
            // 画像はシンプルなメニューと同じ選び方（設定で画面写真を優先にもできる）
            val box = BoxArt.file(store, rom.name)
            val preferShot = runCatching { GameConfig.globalPrefs(this@ReorderActivity).getString("listImage", "box") }.getOrNull() == "shot"
            val shot = store.thumbFile(rom.name)
            val thumb = if (preferShot && shot.exists()) shot else box
            val px = (88 * resources.displayMetrics.density).toInt()
            h.thumb.tag = thumb.absolutePath
            val cached = BoxArt.thumbCached(thumb, px)
            val sameRow = h.thumb.getTag(R.id.title) == rom.name
            if (cached != null) { h.thumb.setImageBitmap(cached); h.thumb.setTag(R.id.thumb, thumb.absolutePath) }
            else if (!thumb.exists()) { if (!sameRow || h.thumb.drawable == null) h.thumb.setImageResource(R.drawable.ic_no_boxart) }
            else if (!thumbLoader.isShutdown) {
                // 読み込みが終わるまで、使い回された行に前のゲームの画像が残らないよう、
                // 先に「画像なし」の印へ戻す（同じ行の組み直しで、もうこの画像が
                // 出ているときはそのままにしてちらつかせない）
                if (!sameRow || h.thumb.getTag(R.id.thumb) != thumb.absolutePath) {
                    h.thumb.setImageResource(R.drawable.ic_no_boxart)
                }
                thumbLoader.execute {
                    val bmp = runCatching { BoxArt.thumb(thumb, px) }.getOrNull()
                    h.thumb.post {
                        if (h.thumb.tag != thumb.absolutePath) return@post
                        if (bmp != null) h.thumb.setImageBitmap(bmp) else h.thumb.setImageResource(R.drawable.ic_no_boxart)
                        h.thumb.setTag(R.id.thumb, thumb.absolutePath)
                    }
                }
            }
            h.thumb.setTag(R.id.title, rom.name)
            val played = store.lastPlayed(rom.name)
            val parts = mutableListOf<String>()
            parts += if (played > 0) getString(R.string.last_played, fmt.format(Date(played))) else getString(R.string.never_played)
            parts += getString(R.string.play_time, PlayTimeFormat.format(this@ReorderActivity, store.playTimeMs(rom.name)))
            parts += getString(R.string.play_count, store.playCount(rom.name))
            val patches = store.patchesFor(rom.name)
            if (patches.isNotEmpty()) parts += getString(R.string.patch_label, patches.joinToString("・") { store.patchDisplayName(it) })
            if (rom.uri != null) parts += getString(R.string.from_folder)
            h.sub.text = parts.joinToString("　")
            // コントローラーのフォーカスを当てられるようにする。タップでは何も起きない（起動しない）
            h.itemView.isFocusable = true
            h.itemView.isFocusableInTouchMode = false
            // パッドで掴んでいる行は、色と大きさで分かるようにする。
            // 行そのものを拡大すると枠（行の背景）を超えてはみ出すため、拡大は
            // 行の余白の内側にある中身だけにかけ、枠は元の大きさのままにする
            if (position == grabPos) {
                h.itemView.setBackgroundColor(0x3D448AFF.toInt())
                setRowContentScale(h.itemView, 1.03f)
            } else {
                val tv = TypedValue()
                if (theme.resolveAttribute(android.R.attr.selectableItemBackground, tv, true)) h.itemView.setBackgroundResource(tv.resourceId)
                setRowContentScale(h.itemView, 1f)
            }
        }
    }
}
