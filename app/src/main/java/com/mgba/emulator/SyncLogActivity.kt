package com.mgba.emulator

import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.text.Editable
import android.text.TextWatcher
import android.view.KeyEvent
import android.view.View
import android.view.ViewGroup
import android.widget.BaseAdapter
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ListView
import android.widget.TextView
import androidx.appcompat.app.AppCompatActivity
import com.google.android.material.button.MaterialButton
import com.google.android.material.button.MaterialButtonToggleGroup
import java.text.DateFormat
import java.util.Date

/** 同期の記録の 1 行（どの同期先の記録かと、記録そのもの） */
data class SyncLogRow(val backend: String, val entry: SyncLog.Entry)

/**
 * 同期の記録の表示だけの絞り込み（検索・同期先・結果）。
 * 記録の保存や残し方には触らない、表示専用の純粋関数。
 * dest が null なら同期先は全て、ok が null なら結果は全て。
 * 並びは新しい順（時刻の降順。同点は元の並びを保つ）。
 * query は [searchText] が返す文字列に対して大文字小文字を区別せずに部分一致で探す。
 */
/**
 * 結果の区分：true＝成功、false＝失敗、null＝成否の対象外。
 * 時刻のずれ・保護・操作の記録と、自動同期の見送りは、成功にも失敗にも
 * 数えない（「全て」でのみ出す）。
 */
fun syncLogResultOk(entry: SyncLog.Entry): Boolean? {
    if (entry.kind == SyncLog.KIND_SKEW || entry.kind == SyncLog.KIND_PROTECT ||
        entry.kind == SyncLog.KIND_OP || entry.detail.startsWith("skipped:")
    ) return null
    return entry.ok
}

fun filterSyncLogRows(
    rows: List<SyncLogRow>,
    dest: String?,
    ok: Boolean?,
    query: String,
    searchText: (SyncLogRow) -> String
): List<SyncLogRow> {
    val q = query.trim().lowercase()
    return rows.filter { row ->
        // フォルダ同期先の絞り込みは "folder" と追加分 "folder#番号" の両方を対象にする
        val destOk = when {
            dest == null -> true
            dest == SyncState.BACKEND_FOLDER ->
                row.backend == SyncState.BACKEND_FOLDER || row.backend.startsWith("folder#")
            else -> row.backend == dest
        }
        destOk &&
            (ok == null || syncLogResultOk(row.entry) == ok) &&
            (q.isEmpty() || searchText(row).lowercase().contains(q))
    }.sortedByDescending { it.entry.time }
}

/**
 * 同期の記録の画面（項目13）。設定のクラウドの節・NAS の節、それぞれの中の
 * 入口から開く。開いた節のバックエンドが初期の絞り込みになり、画面の中で
 * 同期先（全て／クラウド／NAS／フォルダ）と結果（全て／成功／失敗）で
 * 絞り込み、ゲーム名やファイル名で探せる（表示だけ。記録には触らない）。
 * 版の復元（項目5）の画面とは別で、こちらは「いつ・何が同期されたか」の控え。
 */
class SyncLogActivity : AppCompatActivity() {
    override fun dispatchKeyEvent(event: KeyEvent): Boolean = super.dispatchKeyEvent(MenuKeys.translated(this, event))

    /** 入口のバックエンド（タイトルと初期の絞り込みに使う） */
    private var backend: String = SyncState.BACKEND_CLOUD
    /** 全バックエンド分の記録（新しい順の元の一覧はバックエンドごと） */
    private var rows: List<SyncLogRow> = emptyList()
    /** 同期先の絞り込み（null は全て） */
    private var destFilter: String? = null
    /** 結果の絞り込み（null は全て、true は成功、false は失敗） */
    private var okFilter: Boolean? = null
    private var query: String = ""

    private lateinit var adapter: EntryAdapter
    private lateinit var listView: ListView
    private lateinit var emptyView: TextView

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        backend = intent.getStringExtra(EXTRA_BACKEND)?.takeIf {
            it == SyncState.BACKEND_NAS || FolderSync.isFolderBackend(it)
        } ?: SyncState.BACKEND_CLOUD
        destFilter = backend
        OledBlack.apply(this)
        setContentView(R.layout.activity_settings)
        val toolbar = findViewById<com.google.android.material.appbar.MaterialToolbar>(R.id.toolbar)
        setSupportActionBar(toolbar)
        supportActionBar?.setDisplayHomeAsUpEnabled(true)
        toolbar.setNavigationOnClickListener { finish() }
        updateTitle()

        rows = loadRows()

        val d = resources.displayMetrics.density
        fun dp(v: Int) = (v * d).toInt()
        val root = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }

        // 探す欄（チート画面と同じ作り：打つたびに表示だけを絞り、記録は触らない）
        val search = EditText(this).apply {
            setHint(R.string.sync_log_search_hint)
            setSingleLine()
            inputType = android.text.InputType.TYPE_CLASS_TEXT
            setPadding(dp(16), dp(8), dp(16), dp(8))
            addTextChangedListener(object : TextWatcher {
                override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) = Unit
                override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) = Unit
                override fun afterTextChanged(s: Editable?) {
                    query = s?.toString().orEmpty()
                    refilter()
                }
            })
        }
        root.addView(search)

        // 同期先の絞り込み
        root.addView(filterLabel(R.string.sync_log_filter_dest))
        root.addView(filterGroup(
            listOf(
                null to R.string.sync_log_filter_all,
                SyncState.BACKEND_CLOUD to R.string.sync_backend_cloud,
                SyncState.BACKEND_NAS to R.string.sync_backend_nas,
                SyncState.BACKEND_FOLDER to R.string.sync_backend_folder
            ),
            initial = destFilter
        ) { destFilter = it; updateTitle(); refilter() })

        // 結果の絞り込み
        root.addView(filterLabel(R.string.sync_log_filter_result))
        root.addView(filterGroup(
            listOf(
                null to R.string.sync_log_filter_all,
                true to R.string.sync_log_filter_success,
                false to R.string.sync_log_filter_failed
            ),
            initial = okFilter
        ) { okFilter = it; refilter() })

        // 記録の全消去（全バックエンド分。確認を取ってから消し、表示も空にする）
        root.addView(MaterialButton(this, null,
            com.google.android.material.R.attr.materialButtonOutlinedStyle).apply {
            setText(R.string.sync_log_clear_all)
            setPadding(dp(16), dp(4), dp(16), dp(4))
            setOnClickListener {
                PadDialog(this@SyncLogActivity)
                    .setMessage(R.string.sync_log_clear_confirm)
                    .setNegativeButton(android.R.string.cancel, null)
                    .setPositiveButton(R.string.sync_log_clear_all) { _, _ ->
                        SyncLog.clearAll(this@SyncLogActivity)
                        rows = loadRows()
                        refilter()
                    }
                    .show()
            }
        })

        adapter = EntryAdapter()
        listView = ListView(this).apply {
            adapter = this@SyncLogActivity.adapter
            divider = null
        }
        MenuKeys.armListViewInitialFocus(listView) // コントローラー接続時は開いた直後から先頭の行に選択がある状態にする
        root.addView(listView, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))
        emptyView = TextView(this).apply { setPadding(dp(16), dp(16), dp(16), dp(16)) }
        root.addView(emptyView, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))
        findViewById<ViewGroup>(R.id.container).addView(root)
        refilter()
    }

    private fun filterLabel(textRes: Int): TextView {
        val d = resources.displayMetrics.density
        return TextView(this).apply {
            setText(textRes)
            textSize = 13f
            setPadding((16 * d).toInt(), (10 * d).toInt(), (16 * d).toInt(), (2 * d).toInt())
        }
    }

    /** 択一の絞り込みボタン列（選んでいるものが分かる Material のトグル列） */
    private fun <T> filterGroup(
        options: List<Pair<T?, Int>>,
        initial: T?,
        onSelect: (T?) -> Unit
    ): MaterialButtonToggleGroup {
        val d = resources.displayMetrics.density
        val group = MaterialButtonToggleGroup(this).apply {
            isSingleSelection = true
            isSelectionRequired = true
            setPadding((16 * d).toInt(), (4 * d).toInt(), (16 * d).toInt(), (4 * d).toInt())
        }
        val ids = HashMap<Int, T?>()
        var initialId = View.NO_ID
        for ((value, textRes) in options) {
            val id = View.generateViewId()
            ids[id] = value
            if (value == initial) initialId = id
            group.addView(MaterialButton(this, null,
                com.google.android.material.R.attr.materialButtonOutlinedStyle).apply {
                this.id = id
                setText(textRes)
                isCheckable = true
            })
        }
        if (initialId != View.NO_ID) group.check(initialId)
        group.addOnButtonCheckedListener { _, checkedId, isChecked ->
            if (isChecked && ids.containsKey(checkedId)) onSelect(ids[checkedId])
        }
        return group
    }

    private fun updateTitle() {
        val dest = destFilter
        title = if (dest == null) getString(R.string.sync_log_title)
        else getString(R.string.sync_log_title) + " — " + backendLabel(dest)
    }

    private fun loadRows(): List<SyncLogRow> =
        (listOf(SyncState.BACKEND_CLOUD, SyncState.BACKEND_NAS) + FolderSync.destinationBackends(this))
            .flatMap { b -> SyncLog.entries(this, b).map { SyncLogRow(b, it) } }

    /** 戻ってきたときに記録を読み直す（裏で同期が進んでいても古い一覧のままにしない） */
    override fun onResume() {
        super.onResume()
        if (::adapter.isInitialized) {
            rows = loadRows()
            refilter()
        }
    }

    private fun backendLabelRes(backend: String): Int = when (backend) {
        SyncState.BACKEND_NAS -> R.string.sync_backend_nas
        SyncState.BACKEND_FOLDER -> R.string.sync_backend_folder
        else -> R.string.sync_backend_cloud
    }

    /** 同期先の表示名（追加のフォルダ同期先は、どのフォルダかまで出す） */
    private fun backendLabel(backend: String): String {
        if (FolderSync.isFolderBackend(backend) && backend != SyncState.BACKEND_FOLDER) {
            FolderSync.backendDisplayName(this, backend)?.let {
                return getString(R.string.sync_backend_folder) + "（$it）"
            }
        }
        return getString(backendLabelRes(backend))
    }

    /** 検索の対象文字列（表示されている言葉と、記録に残っている言葉の両方） */
    private fun searchTextOf(row: SyncLogRow): String {
        val e = row.entry
        val parts = ArrayList<String>()
        parts += e.name
        parts += e.folder
        if (e.folder.isNotEmpty()) parts += SyncUi.categoryLabel(this, e.folder)
        parts += e.detail
        parts += backendLabel(row.backend)
        parts += kindLabel(e)
        // 失敗理由の表示文でも探せるようにする
        if (e.kind == SyncLog.KIND_RUN && e.reason.isNotEmpty()) {
            parts += SyncUi.failureReasonText(this, e.reason)
        }
        detailText(e)?.let { parts += it }
        return parts.joinToString(" ")
    }

    private fun refilter() {
        val filtered = filterSyncLogRows(rows, destFilter, okFilter, query) { searchTextOf(it) }
        adapter.submit(filtered)
        if (filtered.isNotEmpty()) {
            listView.visibility = View.VISIBLE
            emptyView.visibility = View.GONE
        } else {
            listView.visibility = View.GONE
            emptyView.visibility = View.VISIBLE
            // 同期先の範囲内に記録自体が無く、検索も結果の絞り込みもしていないときは従来の空文。
            // それ以外（探して当たらなかった・絞って当たらなかった）は「条件に合う記録がない」
            val destRows = if (destFilter == null) rows else rows.filter {
                if (destFilter == SyncState.BACKEND_FOLDER) {
                    it.backend == SyncState.BACKEND_FOLDER || it.backend.startsWith("folder#")
                } else it.backend == destFilter
            }
            emptyView.setText(
                if (destRows.isEmpty() && query.isBlank() && okFilter == null) R.string.sync_log_empty
                else R.string.sync_log_no_match
            )
        }
    }

    private inner class EntryAdapter : BaseAdapter() {
        private var shown: List<SyncLogRow> = emptyList()

        fun submit(list: List<SyncLogRow>) {
            shown = list
            notifyDataSetChanged()
        }

        override fun getCount(): Int = shown.size
        override fun getItem(position: Int): Any = shown[position]
        override fun getItemId(position: Int): Long = position.toLong()

        override fun getView(position: Int, convertView: View?, parent: ViewGroup): View {
            val view = convertView ?: layoutInflater.inflate(android.R.layout.simple_list_item_2, parent, false)
            val row = shown[position]
            val title = view.findViewById<TextView>(android.R.id.text1)
            val sub = view.findViewById<TextView>(android.R.id.text2)
            title.text = titleFor(row.entry)
            sub.text = subtitleFor(row)
            return view
        }
    }

    private fun kindLabel(e: SyncLog.Entry): String = getString(
        when (e.kind) {
            SyncLog.KIND_UP -> R.string.sync_log_upload
            SyncLog.KIND_DOWN -> R.string.sync_log_download
            SyncLog.KIND_VERIFY -> R.string.sync_log_verify
            SyncLog.KIND_SKEW -> R.string.sync_log_skew
            SyncLog.KIND_PROTECT -> R.string.sync_log_protect
            SyncLog.KIND_RENAME -> R.string.sync_log_rename
            SyncLog.KIND_BOTH -> R.string.sync_log_both
            SyncLog.KIND_SPACE -> R.string.sync_log_detail_space
            SyncLog.KIND_OP -> R.string.sync_log_op
            else -> R.string.sync_log_run
        })

    private fun titleFor(e: SyncLog.Entry): String {
        val label = kindLabel(e)
        if (e.name.isEmpty()) return label
        val cat = if (e.folder.isNotEmpty()) SyncUi.categoryLabel(this, e.folder) + " / " else ""
        return label + ": " + cat + e.name
    }

    private fun subtitleFor(row: SyncLogRow): String {
        val e = row.entry
        val parts = ArrayList<String>()
        parts += DateFormat.getDateTimeInstance(DateFormat.MEDIUM, DateFormat.SHORT).format(Date(e.time))
        // 同期先を混ぜて出しているときは、各行に同期先も出す
        if (destFilter == null) parts += backendLabel(row.backend)
        // 成否の対象外の記録（ずれ・保護・操作・見送り）には「失敗」を付けない
        if (syncLogResultOk(e) == false) parts += getString(R.string.sync_status_failed)
        detailText(e)?.let { parts += it }
        // 実行の失敗には理由も出す（お知らせのダイアログと同じ言葉）
        if (!e.ok && e.kind == SyncLog.KIND_RUN) {
            parts += SyncUi.failureReasonText(this, e.reason)
            // 直し方が分かっている失敗には案内も添える（お知らせのダイアログと同じ対応表）
            SyncUi.failureGuidanceText(this, row.backend, e.reason)?.let { parts += it }
        }
        return parts.joinToString(" · ")
    }

    /** 記録の補足は符号で残してあるので、表示のときに言葉へ直す */
    private fun detailText(e: SyncLog.Entry): String? {
        val detail = e.detail
        return when {
            detail.isEmpty() -> null
            detail == "resent" -> getString(R.string.sync_log_detail_resent)
            detail == "nameconflict" -> getString(R.string.sync_log_detail_nameconflict)
            detail == "mismatch" -> getString(R.string.sync_log_detail_mismatch)
            detail == "interrupted" -> null // 理由は subtitleFor が理由文で出す
            detail.startsWith("skipped:") -> getString(
                R.string.sync_log_detail_skipped,
                SyncUi.failureReasonText(this, SyncLog.encodeReason(detail.removePrefix("skipped:")))
            )
            detail.startsWith("attempts:") ->
                detail.removePrefix("attempts:").toIntOrNull()?.let { getString(R.string.sync_log_attempts, it) }
            // 容量の記録は「必要量:空き」の生の数字で残してあるので、大きさの言葉へ直す
            e.kind == SyncLog.KIND_SPACE && detail.count { it == ':' } == 1 -> {
                val needed = detail.substringBefore(':').toLongOrNull()
                val free = detail.substringAfter(':').toLongOrNull()
                if (needed != null && free != null) getString(
                    R.string.sync_space_blocked,
                    android.text.format.Formatter.formatShortFileSize(this, needed),
                    android.text.format.Formatter.formatShortFileSize(this, free)
                ) else detail
            }
            else -> detail
        }
    }

    companion object {
        private const val EXTRA_BACKEND = "backend"

        fun intent(context: Context, backend: String): Intent =
            Intent(context, SyncLogActivity::class.java).putExtra(EXTRA_BACKEND, backend)
    }
}
