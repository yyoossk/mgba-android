package com.mgba.emulator

import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.view.LayoutInflater
import android.view.Menu
import android.view.MenuItem
import android.view.View
import android.view.ViewGroup
import android.widget.TextView
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.google.android.material.floatingactionbutton.ExtendedFloatingActionButton
import java.io.File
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
    private var patchTarget: File? = null

    private val pickRoms = registerForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { uris ->
        if (uris.isNotEmpty()) importRoms(uris)
    }
    private val pickPatch = registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        val rom = patchTarget ?: return@registerForActivityResult
        if (uri != null) {
            io.execute {
                val ok = store.importPatch(rom, uri)
                runOnUiThread {
                    Toast.makeText(this, if (ok) R.string.patch_set else R.string.patch_failed, Toast.LENGTH_SHORT).show()
                    refresh()
                }
            }
        }
    }
    private val pickBios = registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) {
            io.execute {
                val ok = store.importBios(uri)
                runOnUiThread { Toast.makeText(this, if (ok) R.string.bios_set else R.string.bios_failed, Toast.LENGTH_LONG).show() }
            }
        }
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
    }

    override fun onCreateOptionsMenu(menu: Menu): Boolean {
        menuInflater.inflate(R.menu.main, menu)
        return true
    }

    override fun onOptionsItemSelected(item: MenuItem): Boolean {
        when (item.itemId) {
            R.id.action_bios -> showBiosDialog()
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
                if (launchAfter && done.size == 1) launch(done[0])
            }
        }
    }

    private fun launch(rom: File) {
        startActivity(Intent(this, EmulatorActivity::class.java).putExtra(EmulatorActivity.EXTRA_ROM, rom.absolutePath))
    }

    private fun showRomMenu(rom: File) {
        val hasPatch = store.patchFor(rom) != null
        val items = mutableListOf(getString(R.string.rom_play), getString(R.string.rom_set_patch))
        if (hasPatch) items += getString(R.string.rom_remove_patch)
        items += getString(R.string.rom_delete)
        AlertDialog.Builder(this)
            .setTitle(rom.name)
            .setItems(items.toTypedArray()) { _, which ->
                when (items[which]) {
                    getString(R.string.rom_play) -> launch(rom)
                    getString(R.string.rom_set_patch) -> {
                        patchTarget = rom
                        pickPatch.launch(arrayOf("*/*"))
                    }
                    getString(R.string.rom_remove_patch) -> {
                        store.removePatch(rom)
                        refresh()
                    }
                    getString(R.string.rom_delete) -> confirmDelete(rom)
                }
            }
            .show()
    }

    private fun confirmDelete(rom: File) {
        AlertDialog.Builder(this)
            .setTitle(R.string.rom_delete)
            .setMessage(getString(R.string.rom_delete_confirm, rom.name))
            .setPositiveButton(R.string.rom_delete) { _, _ ->
                store.deleteRom(rom)
                refresh()
            }
            .setNegativeButton(android.R.string.cancel, null)
            .show()
    }

    private fun showBiosDialog() {
        val b = AlertDialog.Builder(this)
            .setTitle(R.string.bios_title)
            .setMessage(if (store.hasBios()) R.string.bios_installed else R.string.bios_none)
            .setPositiveButton(R.string.bios_pick) { _, _ -> pickBios.launch(arrayOf("*/*")) }
            .setNegativeButton(android.R.string.cancel, null)
        if (store.hasBios()) b.setNeutralButton(R.string.bios_remove) { _, _ -> store.removeBios() }
        b.show()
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
        private var items: List<File> = emptyList()
        private val fmt = SimpleDateFormat("yyyy/M/d HH:mm", Locale.JAPAN)

        fun submit(list: List<File>) {
            items = list
            notifyDataSetChanged()
        }

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int) =
            RomHolder(LayoutInflater.from(parent.context).inflate(R.layout.item_rom, parent, false))

        override fun getItemCount() = items.size

        override fun onBindViewHolder(h: RomHolder, position: Int) {
            val rom = items[position]
            h.title.text = rom.nameWithoutExtension
            val ext = rom.extension.lowercase()
            h.badge.text = when (ext) {
                "gba", "agb" -> "GBA"
                "gbc", "cgb" -> "GBC"
                else -> "GB"
            }
            val played = store.lastPlayed(rom)
            val parts = mutableListOf<String>()
            parts += if (played > 0) getString(R.string.last_played, fmt.format(Date(played))) else getString(R.string.never_played)
            store.patchDisplayName(rom)?.let { parts += getString(R.string.patch_label, it) }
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
}

/** バージョン名の取得（BuildConfig を使わずに済ませる） */
object BuildConfigInfo {
    fun versionName(activity: AppCompatActivity): String =
        runCatching { activity.packageManager.getPackageInfo(activity.packageName, 0).versionName }.getOrNull() ?: ""
}
