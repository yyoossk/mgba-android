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
import androidx.appcompat.app.AppCompatActivity
import java.text.DateFormat
import java.util.Date

/**
 * 同期の記録の画面（項目13）。設定のクラウドの節・NAS の節、それぞれの中の
 * 入口から開き、そのバックエンド分だけを新しい順に出す。
 * 版の復元（項目5）の画面とは別で、こちらは「いつ・何が同期されたか」の控え。
 */
class SyncLogActivity : AppCompatActivity() {
    override fun dispatchKeyEvent(event: KeyEvent): Boolean = super.dispatchKeyEvent(MenuKeys.translated(this, event))

    private var backend: String = SyncState.BACKEND_CLOUD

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
        title = getString(R.string.sync_log_title) + " — " +
            getString(when (backend) {
                SyncState.BACKEND_NAS -> R.string.sync_backend_nas
                SyncState.BACKEND_FOLDER -> R.string.sync_backend_folder
                else -> R.string.sync_backend_cloud
            })

        val container = findViewById<ViewGroup>(R.id.container)
        val entries = SyncLog.entries(this, backend)
        if (entries.isEmpty()) {
            val tv = TextView(this).apply {
                text = getString(R.string.sync_log_empty)
                setPadding(48, 48, 48, 48)
            }
            container.addView(tv)
        } else {
            val list = ListView(this)
            list.adapter = EntryAdapter(entries)
            MenuKeys.armListViewInitialFocus(list) // コントローラー接続時は開いた直後から先頭の行に選択がある状態にする
            list.divider = null
            container.addView(list)
        }
    }

    private inner class EntryAdapter(private val entries: List<SyncLog.Entry>) : BaseAdapter() {
        override fun getCount(): Int = entries.size
        override fun getItem(position: Int): Any = entries[position]
        override fun getItemId(position: Int): Long = position.toLong()

        override fun getView(position: Int, convertView: View?, parent: ViewGroup): View {
            val view = convertView ?: layoutInflater.inflate(android.R.layout.simple_list_item_2, parent, false)
            val e = entries[position]
            val title = view.findViewById<TextView>(android.R.id.text1)
            val sub = view.findViewById<TextView>(android.R.id.text2)
            title.text = titleFor(e)
            sub.text = subtitleFor(e)
            return view
        }
    }

    private fun titleFor(e: SyncLog.Entry): String {
        val label = getString(
            when (e.kind) {
                SyncLog.KIND_UP -> R.string.sync_log_upload
                SyncLog.KIND_DOWN -> R.string.sync_log_download
                SyncLog.KIND_VERIFY -> R.string.sync_log_verify
                SyncLog.KIND_SKEW -> R.string.sync_log_skew
                SyncLog.KIND_PROTECT -> R.string.sync_log_protect
                SyncLog.KIND_RENAME -> R.string.sync_log_rename
                SyncLog.KIND_BOTH -> R.string.sync_log_both
                SyncLog.KIND_SPACE -> R.string.sync_log_detail_space
                else -> R.string.sync_log_run
            })
        if (e.name.isEmpty()) return label
        val cat = if (e.folder.isNotEmpty()) SyncUi.categoryLabel(this, e.folder) + " / " else ""
        return label + ": " + cat + e.name
    }

    private fun subtitleFor(e: SyncLog.Entry): String {
        val parts = ArrayList<String>()
        parts += DateFormat.getDateTimeInstance(DateFormat.MEDIUM, DateFormat.SHORT).format(Date(e.time))
        if (!e.ok) parts += getString(R.string.sync_status_failed)
        detailText(e.detail)?.let { parts += it }
        // 実行の失敗には理由も出す（お知らせのダイアログと同じ言葉）
        if (!e.ok && e.kind == SyncLog.KIND_RUN) parts += SyncUi.failureReasonText(this, e.reason)
        return parts.joinToString(" · ")
    }

    /** 記録の補足は符号で残してあるので、表示のときに言葉へ直す */
    private fun detailText(detail: String): String? = when {
        detail.isEmpty() -> null
        detail == "resent" -> getString(R.string.sync_log_detail_resent)
        detail == "nameconflict" -> getString(R.string.sync_log_detail_nameconflict)
        detail == "mismatch" -> getString(R.string.sync_log_detail_mismatch)
        detail.startsWith("attempts:") ->
            detail.removePrefix("attempts:").toIntOrNull()?.let { getString(R.string.sync_log_attempts, it) }
        else -> detail
    }

    companion object {
        private const val EXTRA_BACKEND = "backend"

        fun intent(context: Context, backend: String): Intent =
            Intent(context, SyncLogActivity::class.java).putExtra(EXTRA_BACKEND, backend)
    }
}
