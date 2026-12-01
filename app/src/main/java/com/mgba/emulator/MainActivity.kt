package com.mgba.emulator

import android.content.Intent
import android.graphics.BitmapFactory
import android.net.Uri
import android.os.Bundle
import android.view.LayoutInflater
import android.view.Menu
import android.view.MenuItem
import android.view.View
import android.view.ViewGroup
import android.widget.ImageView
import android.widget.TextView
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.google.android.material.floatingactionbutton.ExtendedFloatingActionButton
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.Executors

/** ROM の一覧画面 */
class MainActivity : AppCompatActivity() {

    private lateinit var store: RomStore
    private lateinit var adapter: RomAdapter
    private lateinit var empty: TextView
    private val io = Executors.newSingleThreadExecutor()

    private val pickRoms = registerForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { uris ->
        if (uris.isNotEmpty()) importRoms(uris)
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)
        setSupportActionBar(findViewById(R.id.toolbar))
        store = RomStore(this)

        empty = findViewById(R.id.empty)
        val list = findViewById<RecyclerView>(R.id.list)
        list.layoutManager = LinearLayoutManager(this)
        adapter = RomAdapter()
        list.adapter = adapter

        findViewById<ExtendedFloatingActionButton>(R.id.add).setOnClickListener {
            pickRoms.launch(arrayOf("*/*"))
        }

        // ファイルマネージャーなどから「開く」で渡されたとき
        handleViewIntent(intent)
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        handleViewIntent(intent)
    }

    private fun handleViewIntent(intent: Intent?) {
        if (intent?.action == Intent.ACTION_VIEW) {
            intent.data?.let { importRoms(listOf(it), launchAfter = true) }
        }
    }

    override fun onResume() {
        super.onResume()
        refresh()
        // ROM フォルダを選んでいれば、裏で調べ直す
        if (store.romFolder() != null) {
            io.execute {
                store.scanRomFolder()
                runOnUiThread { refresh() }
            }
        }
    }

    override fun onCreateOptionsMenu(menu: Menu): Boolean {
        menuInflater.inflate(R.menu.main, menu)
        return true
    }

    override fun onOptionsItemSelected(item: MenuItem): Boolean {
        when (item.itemId) {
            R.id.action_settings -> SettingsActivity.open(this, null)
            R.id.action_log -> LogDialog.show(this)
            R.id.action_about -> showAbout()
            else -> return super.onOptionsItemSelected(item)
        }
        return true
    }

    private fun refresh() {
        val roms = store.listRoms()
        adapter.submit(roms)
        empty.visibility = if (roms.isEmpty()) View.VISIBLE else View.GONE
    }

    private fun importRoms(uris: List<Uri>, launchAfter: Boolean = false) {
        Toast.makeText(this, R.string.importing, Toast.LENGTH_SHORT).show()
        io.execute {
            val done = uris.mapNotNull { runCatching { store.importRom(it) }.getOrNull() }
            runOnUiThread {
                val failed = uris.size - done.size
                if (failed > 0) Toast.makeText(this, getString(R.string.import_failed, failed), Toast.LENGTH_LONG).show()
                refresh()
                if (launchAfter && done.size == 1) startActivity(EmulatorActivity.intent(this, done[0]))
            }
        }
    }

    private fun launch(entry: RomStore.RomEntry) {
        val file = entry.file
        if (file != null) {
            startActivity(EmulatorActivity.intent(this, file))
            return
        }
        // フォルダの ROM は一時コピーを作ってから起動
        io.execute {
            val f = store.prepareForLaunch(entry)
            runOnUiThread {
                if (f == null) Toast.makeText(this, R.string.load_failed, Toast.LENGTH_LONG).show()
                else startActivity(EmulatorActivity.intent(this, f))
            }
        }
    }

    private fun showRomMenu(entry: RomStore.RomEntry) {
        val items = listOf<Pair<String, () -> Unit>>(
            getString(R.string.rom_play) to { launch(entry) },
            getString(R.string.rom_link) to { chooseLinkPartner(entry) },
            getString(R.string.rom_net_host) to { launchNet(entry, 0, null) },
            getString(R.string.rom_net_join) to { askNetHost(entry) },
            getString(R.string.rom_settings) to { SettingsActivity.open(this, entry.name) },
            getString(R.string.menu_cheats) to { CheatsActivity.open(this, entry.name) },
            getString(R.string.rom_delete) to { confirmDelete(entry) },
        )
        AlertDialog.Builder(this)
            .setTitle(entry.name)
            .setItems(items.map { it.first }.toTypedArray()) { _, which -> items[which].second() }
            .show()
    }

    /** Wi-Fi の通信ケーブルで起動（mode 0 = 部屋を作る、1 = 入る） */
    private fun launchNet(entry: RomStore.RomEntry, mode: Int, host: String?) {
        io.execute {
            val f = store.prepareForLaunch(entry)
            runOnUiThread {
                if (f == null) {
                    Toast.makeText(this, R.string.load_failed, Toast.LENGTH_LONG).show()
                    return@runOnUiThread
                }
                startActivity(EmulatorActivity.intent(this, f).apply {
                    putExtra(EmulatorActivity.EXTRA_NET_MODE, mode)
                    if (host != null) putExtra(EmulatorActivity.EXTRA_NET_HOST, host)
                })
            }
        }
    }

    private fun askNetHost(entry: RomStore.RomEntry) {
        val prefs = getSharedPreferences("net", MODE_PRIVATE)
        val input = android.widget.EditText(this).apply {
            setText(prefs.getString("lastHost", ""))
            hint = "192.168.0.10"
            inputType = android.text.InputType.TYPE_CLASS_TEXT or android.text.InputType.TYPE_TEXT_VARIATION_URI
        }
        AlertDialog.Builder(this)
            .setTitle(R.string.net_join_title)
            .setMessage(R.string.net_join_help)
            .setView(input)
            .setPositiveButton(android.R.string.ok) { _, _ ->
                val host = input.text.toString().trim()
                if (host.isEmpty()) return@setPositiveButton
                prefs.edit().putString("lastHost", host).apply()
                launchNet(entry, 1, host)
            }
            .setNegativeButton(android.R.string.cancel, null)
            .show()
    }

    /** 通信ケーブルの相手（2P）のゲームを選ぶ。同じ機種（GBA どうし / GB・GBC どうし）だけ */
    private fun chooseLinkPartner(first: RomStore.RomEntry) {
        fun isGba(e: RomStore.RomEntry) = e.extension in setOf("gba", "agb", "mb")
        val candidates = store.listRoms().filter { isGba(it) == isGba(first) }
        AlertDialog.Builder(this)
            .setTitle(R.string.link_choose)
            .setItems(candidates.map { if (it.name == first.name) getString(R.string.link_same, it.nameWithoutExtension) else it.nameWithoutExtension }.toTypedArray()) { _, which ->
                val second = candidates[which]
                io.execute {
                    val f1 = store.prepareForLaunch(first)
                    val f2 = store.prepareForLaunch(second)
                    runOnUiThread {
                        if (f1 == null || f2 == null) Toast.makeText(this, R.string.load_failed, Toast.LENGTH_LONG).show()
                        else startActivity(EmulatorActivity.intent(this, f1, f2))
                    }
                }
            }
            .setNegativeButton(android.R.string.cancel, null)
            .show()
    }

    private fun confirmDelete(entry: RomStore.RomEntry) {
        AlertDialog.Builder(this)
            .setTitle(R.string.rom_delete)
            .setMessage(getString(if (entry.uri != null) R.string.rom_hide_confirm else R.string.rom_delete_confirm, entry.name))
            .setPositiveButton(R.string.rom_delete) { _, _ ->
                store.deleteRom(entry)
                refresh()
            }
            .setNegativeButton(android.R.string.cancel, null)
            .show()
    }

    private fun showAbout() {
        AlertDialog.Builder(this)
            .setTitle(R.string.app_name)
            .setMessage(getString(R.string.about_text, BuildConfigInfo.versionName(this)))
            .setPositiveButton(android.R.string.ok, null)
            .show()
    }

    // ---------- 一覧 ----------

    private inner class RomAdapter : RecyclerView.Adapter<RomHolder>() {
        private var items: List<RomStore.RomEntry> = emptyList()
        private val fmt = SimpleDateFormat("yyyy/M/d HH:mm", Locale.JAPAN)

        fun submit(list: List<RomStore.RomEntry>) {
            items = list
            notifyDataSetChanged()
        }

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int) =
            RomHolder(LayoutInflater.from(parent.context).inflate(R.layout.item_rom, parent, false))

        override fun getItemCount() = items.size

        override fun onBindViewHolder(h: RomHolder, position: Int) {
            val rom = items[position]
            h.title.text = rom.nameWithoutExtension
            h.badge.text = when (rom.extension) {
                "gba", "agb", "mb" -> "GBA"
                "gbc", "cgb" -> "GBC"
                else -> "GB"
            }
            val thumb = store.thumbFile(rom.name)
            if (thumb.exists()) {
                h.thumb.setImageBitmap(BitmapFactory.decodeFile(thumb.absolutePath))
                h.thumb.visibility = View.VISIBLE
            } else {
                h.thumb.setImageDrawable(null)
                h.thumb.visibility = View.GONE
            }
            val played = store.lastPlayed(rom.name)
            val parts = mutableListOf<String>()
            parts += if (played > 0) getString(R.string.last_played, fmt.format(Date(played))) else getString(R.string.never_played)
            val patches = store.patchesFor(rom.name)
            if (patches.isNotEmpty()) parts += getString(R.string.patch_label, patches.joinToString("・") { store.patchDisplayName(it) })
            if (rom.uri != null) parts += getString(R.string.from_folder)
            h.sub.text = parts.joinToString("　")
            h.itemView.setOnClickListener { launch(rom) }
            h.itemView.setOnLongClickListener { showRomMenu(rom); true }
        }
    }
}

class RomHolder(v: View) : RecyclerView.ViewHolder(v) {
    val title: TextView = v.findViewById(R.id.title)
    val sub: TextView = v.findViewById(R.id.sub)
    val badge: TextView = v.findViewById(R.id.badge)
    val thumb: ImageView = v.findViewById(R.id.thumb)
}

/** バージョン名の取得（BuildConfig を使わずに済ませる） */
object BuildConfigInfo {
    fun versionName(activity: AppCompatActivity): String =
        runCatching { activity.packageManager.getPackageInfo(activity.packageName, 0).versionName }.getOrNull() ?: ""
}
