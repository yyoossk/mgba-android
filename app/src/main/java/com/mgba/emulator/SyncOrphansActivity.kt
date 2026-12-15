package com.mgba.emulator

import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.view.KeyEvent
import android.view.View
import android.view.ViewGroup
import android.widget.BaseAdapter
import android.widget.ListView
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import java.text.DateFormat
import java.util.Date

/**
 * 行き場のないセーブ・ステートの画面（項目39）。設定のクラウドの節・NAS の節・
 * フォルダの節、それぞれの中の入口から開き、そのバックエンド分だけを出す。
 * 「行き場のない」とは、同期先にあるのに、対応するゲームがこの端末に無いもの。
 * 一覧は同期先を読むだけで何も変えない。消すときは 1 件ずつ確認を取り、
 * 消すのは同期先のそのファイルだけ（端末側には何もしない）。
 */
class SyncOrphansActivity : AppCompatActivity() {
    override fun dispatchKeyEvent(event: KeyEvent): Boolean = super.dispatchKeyEvent(MenuKeys.translated(this, event))

    private var backend: String = SyncState.BACKEND_CLOUD
    private lateinit var container: ViewGroup

    /** 一覧の 1 件（エンジンごとの形をこの画面の形へそろえたもの） */
    private data class Row(val folder: String, val name: String, val modified: Long, val size: Long)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        backend = intent.getStringExtra(EXTRA_BACKEND)?.takeIf {
            it == SyncState.BACKEND_NAS || it == SyncState.BACKEND_FOLDER
        } ?: SyncState.BACKEND_CLOUD
        OledBlack.apply(this)
        setContentView(R.layout.activity_settings)
        val toolbar = findViewById<com.google.android.material.appbar.MaterialToolbar>(R.id.toolbar)
        setSupportActionBar(toolbar)
        supportActionBar?.setDisplayHomeAsUpEnabled(true)
        toolbar.setNavigationOnClickListener { finish() }
        title = getString(R.string.sync_orphans_title) + " — " +
            getString(when (backend) {
                SyncState.BACKEND_NAS -> R.string.sync_backend_nas
                SyncState.BACKEND_FOLDER -> R.string.sync_backend_folder
                else -> R.string.sync_backend_cloud
            })
        container = findViewById(R.id.container)
        load()
    }

    private fun load() {
        container.removeAllViews()
        val tv = TextView(this).apply {
            text = getString(R.string.sync_history_loading)
            setPadding(48, 48, 48, 48)
        }
        container.addView(tv)
        val done: (List<Row>?) -> Unit = { rows -> if (!isFinishing && !isDestroyed) show(rows) }
        when (backend) {
            SyncState.BACKEND_NAS -> NasSync.orphans(this) { l -> done(l?.map { Row(it.folder, it.name, it.modified, it.size) }) }
            SyncState.BACKEND_FOLDER -> FolderSync.orphans(this) { l -> done(l?.map { Row(it.folder, it.name, it.modified, it.size) }) }
            else -> CloudSync.orphans(this) { l -> done(l?.map { Row(it.folder, it.name, it.modified, it.size) }) }
        }
    }

    private fun show(rawRows: List<Row>?) {
        container.removeAllViews()
        val rows = rawRows?.filter { !SyncMeta.isBlockMap(it.name) && !SyncMeta.isSidecar(it.name) }
        // 消えたゲームの猶予の残り日数（項目45）もこの画面に出す
        val departed = runCatching { SyncGrace.departed(this, backend) }.getOrDefault(emptyList())
        if (departed.isNotEmpty()) {
            val tv = TextView(this).apply {
                text = departed.joinToString("\n") {
                    if (it.daysLeft < 0) it.ex.saveKey
                    else getString(R.string.sync_grace_left, it.ex.saveKey, maxOf(it.daysLeft, 0))
                }
                setPadding(48, 48, 48, 24)
            }
            container.addView(tv)
        }
        when {
            rows == null -> {
                Toast.makeText(this, R.string.sync_orphans_load_failed, Toast.LENGTH_LONG).show()
                finish()
            }
            rows.isEmpty() -> {
                val tv = TextView(this).apply {
                    text = getString(R.string.sync_orphans_empty)
                    setPadding(48, 48, 48, 48)
                }
                container.addView(tv)
            }
            else -> {
                val list = ListView(this)
                list.adapter = RowAdapter(rows)
                MenuKeys.armListViewInitialFocus(list) // コントローラー接続時は開いた直後から先頭の行に選択がある状態にする
                list.divider = null
                list.setOnItemClickListener { _, _, position, _ -> confirmDelete(rows[position]) }
                container.addView(list)
            }
        }
    }

    private fun confirmDelete(row: Row) {
        PadDialog(this)
            .setTitle(R.string.sync_orphans_title)
            .setMessage(getString(R.string.sync_orphans_delete_confirm, row.name))
            .setPositiveButton(R.string.sync_orphans_delete) { _, _ -> delete(row) }
            .setNegativeButton(android.R.string.cancel, null)
            .show()
    }

    private fun delete(row: Row) {
        val done: (Boolean) -> Unit = { ok ->
            if (!isFinishing && !isDestroyed) {
                Toast.makeText(this,
                    if (ok) R.string.sync_orphans_deleted else R.string.sync_orphans_delete_failed,
                    Toast.LENGTH_SHORT).show()
                if (ok) load()
            }
        }
        when (backend) {
            SyncState.BACKEND_NAS -> NasSync.deleteOrphan(this, row.folder, row.name, done)
            SyncState.BACKEND_FOLDER -> FolderSync.deleteOrphan(this, row.folder, row.name, done)
            else -> CloudSync.deleteOrphan(this, row.folder, row.name, done)
        }
    }

    private inner class RowAdapter(private val rows: List<Row>) : BaseAdapter() {
        override fun getCount(): Int = rows.size
        override fun getItem(position: Int): Any = rows[position]
        override fun getItemId(position: Int): Long = position.toLong()

        override fun getView(position: Int, convertView: View?, parent: ViewGroup): View {
            val view = convertView ?: layoutInflater.inflate(android.R.layout.simple_list_item_2, parent, false)
            val r = rows[position]
            view.findViewById<TextView>(android.R.id.text1).text = r.name
            val parts = ArrayList<String>()
            parts += SyncUi.categoryLabel(this@SyncOrphansActivity, r.folder)
            if (r.modified > 0) parts += DateFormat.getDateTimeInstance(DateFormat.MEDIUM, DateFormat.SHORT).format(Date(r.modified))
            if (r.size >= 0) parts += android.text.format.Formatter.formatShortFileSize(this@SyncOrphansActivity, r.size)
            view.findViewById<TextView>(android.R.id.text2).text = parts.joinToString(" · ")
            return view
        }
    }

    companion object {
        private const val EXTRA_BACKEND = "backend"

        fun intent(context: Context, backend: String): Intent =
            Intent(context, SyncOrphansActivity::class.java).putExtra(EXTRA_BACKEND, backend)
    }
}
