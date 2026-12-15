package com.mgba.emulator

import android.net.Uri
import android.os.Bundle
import android.view.Gravity
import android.view.KeyEvent
import android.view.View
import android.view.ViewGroup
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import androidx.documentfile.provider.DocumentFile
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import java.io.File
import java.util.concurrent.Executors

/**
 * 見つからないゲームの整理（ライブラリの歯車 →「見つからないゲーム」）。
 * ライブラリに出ている項目を、この画面を開くときに1件ずつ実在するか調べ直し、
 * ファイルが見つからないものだけを出す（古い印ではなく、その場の確認が根拠）。
 * 実在の確認は、アプリ内の ROM はファイル、フォルダの ROM はその Uri を実際に開けるかでする。
 * 「一覧から消す」は項目だけを外し（フォルダ側は調べ直しの控えから外す）、
 * セーブ・記録などのデータには触らない。「探し直す」はフォルダの調べ直し（scanRomFolder、
 * ライブラリが普段使うのと同じ操作）をしてから、もう一度確かめる。
 */
class MissingGamesActivity : AppCompatActivity() {
    /** コントローラーの ◯・✕ を、設定に合わせて決定・キャンセルにする */
    override fun dispatchKeyEvent(event: KeyEvent): Boolean = super.dispatchKeyEvent(MenuKeys.translated(this, event))

    private lateinit var store: RomStore
    private val io = Executors.newSingleThreadExecutor()
    private lateinit var list: RecyclerView
    private lateinit var empty: TextView
    private lateinit var note: TextView
    private lateinit var rescanButton: com.google.android.material.button.MaterialButton

    private var missing: List<RomStore.RomEntry> = emptyList()
    private var checking = true

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        OledBlack.apply(this) // 有機EL の本当の黒（夜の面だけ・setContentView より前）
        setContentView(R.layout.activity_settings)
        val toolbar = findViewById<com.google.android.material.appbar.MaterialToolbar>(R.id.toolbar)
        setSupportActionBar(toolbar)
        supportActionBar?.setDisplayHomeAsUpEnabled(true)
        toolbar.setNavigationOnClickListener { finish() }
        title = getString(R.string.menu_missing_games)
        store = RomStore(this)

        val container = findViewById<ViewGroup>(R.id.container)
        val d = resources.displayMetrics.density
        val pad = (12 * d).toInt()
        val m = (4 * d).toInt()
        val root = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        note = TextView(this).apply {
            text = getString(R.string.missing_note)
            textSize = 14f
            setPadding(pad, pad, pad, pad / 2)
        }
        root.addView(note)
        rescanButton = com.google.android.material.button.MaterialButton(this).apply {
            setText(R.string.missing_rescan)
            maxLines = 2
            setOnClickListener { rescan() }
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
                .apply { setMargins(m, 0, m, 0) }
        }
        root.addView(rescanButton)
        list = RecyclerView(this)
        list.layoutManager = LinearLayoutManager(this)
        list.adapter = adapter
        MenuKeys.armRecyclerInitialFocus(list) // コントローラー接続時は開いた直後から先頭の行に選択がある状態にする
        root.addView(list, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))
        empty = TextView(this).apply {
            gravity = Gravity.CENTER
            textSize = 14f
            setPadding(pad, pad, pad, pad)
        }
        root.addView(empty, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))
        container.addView(root)
        reload()
    }

    override fun onResume() {
        super.onResume()
        reload() // 戻ってきたときも調べ直す（開くときの確認が根拠、という形を保つ）
    }

    override fun onDestroy() {
        io.shutdown()
        super.onDestroy()
    }

    /** ライブラリの全項目を調べ直し、ファイルが見つからないものだけを残す */
    private fun reload() {
        checking = true
        applyVisibility()
        io.execute {
            val gone = store.listRoms().filter { !entryExists(it) }
            runOnUiThread {
                if (isFinishing || isDestroyed) return@runOnUiThread
                missing = gone
                checking = false
                adapter.notifyDataSetChanged()
                applyVisibility()
            }
        }
    }

    private fun applyVisibility() {
        if (!::list.isInitialized) return
        val has = missing.isNotEmpty()
        list.visibility = if (has) View.VISIBLE else View.GONE
        empty.visibility = if (has) View.GONE else View.VISIBLE
        empty.text = getString(if (checking) R.string.missing_checking else R.string.missing_empty)
        // 探し直すは、フォルダのゲームを使っているときだけ意味がある
        rescanButton.visibility = if (store.romFolder() != null) View.VISIBLE else View.GONE
    }

    /** その項目のファイルが今あるか（ファイルはそのまま、Uri は実際に存在を確かめる） */
    private fun entryExists(e: RomStore.RomEntry): Boolean = when {
        e.file != null -> e.file.exists()
        e.uri != null -> uriExists(e.uri)
        else -> false
    }

    private fun uriExists(uri: Uri): Boolean = runCatching {
        if (Folders.isFile(uri)) {
            uri.path?.let { File(it).exists() } ?: false
        } else {
            DocumentFile.fromSingleUri(this, uri)?.exists() ?: false
        }
    }.getOrDefault(false)

    /** 「探し直す」：フォルダを調べ直してから、もう一度確かめる（普段のライブラリと同じ操作） */
    private fun rescan() {
        io.execute {
            val n = runCatching { store.scanRomFolder() }.getOrDefault(0)
            runOnUiThread {
                if (isFinishing || isDestroyed) return@runOnUiThread
                Toast.makeText(this, getString(R.string.folder_scanned, n), Toast.LENGTH_LONG).show()
            }
            reload()
        }
    }

    /** 「一覧から消す」：確認を出してから、項目だけを外す（データには触らない） */
    private fun confirmRemove(e: RomStore.RomEntry) {
        PadDialog(this)
            .setTitle(R.string.missing_remove)
            .setMessage(getString(R.string.missing_remove_confirm, store.displayTitle(e.name)))
            .setPositiveButton(R.string.missing_remove) { _, _ ->
                if (e.uri != null) store.removeFolderEntry(e.name) else store.deleteRom(e)
                Toast.makeText(this, R.string.missing_removed, Toast.LENGTH_SHORT).show()
                reload()
            }
            .setNegativeButton(android.R.string.cancel, null)
            .show()
    }

    private val adapter = object : RecyclerView.Adapter<RecyclerView.ViewHolder>() {
        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): RecyclerView.ViewHolder {
            val dp = parent.resources.displayMetrics.density
            val p = (12 * dp).toInt()
            val row = LinearLayout(parent.context).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                setPadding(p, p / 2, p, p / 2)
                layoutParams = RecyclerView.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
                setBackgroundResource(android.R.drawable.list_selector_background)
                val texts = LinearLayout(parent.context).apply {
                    orientation = LinearLayout.VERTICAL
                    layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
                    addView(TextView(parent.context).apply { textSize = 16f })
                    addView(TextView(parent.context).apply { textSize = 13f })
                }
                addView(texts)
                addView(com.google.android.material.button.MaterialButton(parent.context).apply {
                    setText(R.string.missing_remove)
                    maxLines = 2
                })
            }
            return object : RecyclerView.ViewHolder(row) {}
        }

        override fun getItemCount() = missing.size

        override fun onBindViewHolder(holder: RecyclerView.ViewHolder, position: Int) {
            val e = missing[position]
            val row = holder.itemView as LinearLayout
            val texts = row.getChildAt(0) as LinearLayout
            (texts.getChildAt(0) as TextView).text = store.displayTitleNoExt(e.name)
            (texts.getChildAt(1) as TextView).text =
                if (e.uri != null) e.name + " · " + getString(R.string.missing_from_folder) else e.name
            (row.getChildAt(1) as android.widget.Button).setOnClickListener { confirmRemove(e) }
        }
    }
}
