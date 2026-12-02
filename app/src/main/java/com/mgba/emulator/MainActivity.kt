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
        // フォルダの ROM：コピーせずに開けるならそのまま（設定で切り替え）
        if (GameConfig.globalPrefs(this).getBoolean("safDirect", true)) {
            store.openDirect(entry)?.let { direct ->
                startActivity(EmulatorActivity.intent(this, direct).putExtra(EmulatorActivity.EXTRA_ROM_NAME, entry.name))
                return
            }
        }
        // 開けなければ一時コピーを作ってから起動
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
            getString(R.string.rom_net) to { NetDialog.show(this, ::withPermissions) { plan -> launchNet(entry, plan) } },
            getString(R.string.rom_check) to { checkRom(entry) },
            getString(R.string.rom_settings) to { SettingsActivity.open(this, entry.name) },
            getString(R.string.menu_cheats) to { CheatsActivity.open(this, entry.name) },
            getString(R.string.rom_delete) to { confirmDelete(entry) },
        )
        AlertDialog.Builder(this)
            .setTitle(entry.name)
            .setItems(items.map { it.first }.toTypedArray()) { _, which -> items[which].second() }
            .show()
    }

    /** 通信プレイで起動 */
    private fun launchNet(entry: RomStore.RomEntry, plan: NetPlan) {
        io.execute {
            val f = store.prepareForLaunch(entry)
            runOnUiThread {
                if (f == null) {
                    Toast.makeText(this, R.string.load_failed, Toast.LENGTH_LONG).show()
                    return@runOnUiThread
                }
                startActivity(EmulatorActivity.intent(this, f).apply { plan.putInto(this) })
            }
        }
    }

    // ---------- 許可（Wi-Fi Direct・Bluetooth） ----------
    private var afterPermission: (() -> Unit)? = null
    private val permissionLauncher = registerForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { result ->
        val next = afterPermission
        afterPermission = null
        if (result.values.all { it }) next?.invoke()
        else Toast.makeText(this, R.string.permission_denied, Toast.LENGTH_LONG).show()
    }

    private fun withPermissions(perms: Array<String>, then: () -> Unit) {
        if (NetDialog.hasPermissions(this, perms)) {
            then()
        } else {
            afterPermission = then
            permissionLauncher.launch(perms)
        }
    }

    /** 通信ケーブルの相手（2P）のゲームを選ぶ。同じ機種（GBA どうし / GB・GBC どうし）だけ */
    private fun chooseLinkPartner(first: RomStore.RomEntry) {
        fun isGba(e: RomStore.RomEntry) = e.extension in setOf("gba", "agb", "mb")
        val candidates = store.listRoms().filter { isGba(it) == isGba(first) }
        AlertDialog.Builder(this)
            .setTitle(R.string.link_choose)
            .setItems(candidates.map { if (it.name == first.name) getString(R.string.link_same, it.nameWithoutExtension) else it.nameWithoutExtension }.toTypedArray()) { _, which ->
                val partners = arrayListOf(candidates[which])
                // GBA は 4 人まで：続けて 3P・4P を選べる
                fun next() {
                    if (!isGba(first) || partners.size >= 3) {
                        startLinked(first, partners)
                        return
                    }
                    AlertDialog.Builder(this)
                        .setTitle(getString(R.string.link_choose_more, partners.size + 2))
                        .setItems(candidates.map { it.nameWithoutExtension }.toTypedArray()) { _, w ->
                            partners += candidates[w]
                            next()
                        }
                        .setPositiveButton(getString(R.string.link_start_now, partners.size + 1)) { _, _ -> startLinked(first, partners) }
                        .setNegativeButton(android.R.string.cancel, null)
                        .show()
                }
                next()
            }
            .setNegativeButton(android.R.string.cancel, null)
            .show()
    }

    private fun startLinked(first: RomStore.RomEntry, partners: List<RomStore.RomEntry>) {
        io.execute {
            val f1 = store.prepareForLaunch(first)
            val others = partners.map { store.prepareForLaunch(it) }
            runOnUiThread {
                if (f1 == null || others.any { it == null }) Toast.makeText(this, R.string.load_failed, Toast.LENGTH_LONG).show()
                else startActivity(EmulatorActivity.intentLinked(this, f1, others.filterNotNull()))
            }
        }
    }

    /** ROM を調べる（No-Intro の一覧・ヘッダー） */
    private fun checkRom(entry: RomStore.RomEntry) {
        io.execute {
            val f = store.prepareForLaunch(entry)
            val r = f?.let { runCatching { RomCheck.check(this, it, entry.name) }.getOrNull() }
            runOnUiThread {
                if (r == null) {
                    Toast.makeText(this, R.string.load_failed, Toast.LENGTH_LONG).show()
                    return@runOnUiThread
                }
                val sb = StringBuilder()
                sb.append(getString(R.string.check_basic, r.platform, r.size / 1024, String.format(java.util.Locale.US, "%08X", r.crc))).append("\n\n")
                sb.append(when {
                    r.datName != null -> getString(R.string.check_dat_ok, r.datName)
                    r.datLoaded -> getString(R.string.check_dat_missing)
                    else -> getString(R.string.check_dat_none)
                }).append("\n\n")
                if (r.problems.isEmpty()) sb.append(getString(R.string.check_header_ok)) else r.problems.forEach { sb.append("・").append(it).append("\n") }
                AlertDialog.Builder(this)
                    .setTitle(entry.name)
                    .setMessage(sb.toString().trim())
                    .setPositiveButton(android.R.string.ok, null)
                    .show()
            }
        }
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
