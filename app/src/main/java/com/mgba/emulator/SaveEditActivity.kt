package com.mgba.emulator

import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.view.KeyEvent
import android.view.ViewGroup
import android.widget.ArrayAdapter
import android.widget.Button
import android.widget.CheckBox
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.appcompat.app.AppCompatDelegate
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.util.Locale
import java.util.concurrent.Executors

/**
 * セーブエディタの画面（ゲームごと）。
 * 取り込んだプラグイン（JSON）の一覧 → 開くと今の .sav の値で項目が出る →
 * 「保存する」を押したときだけ、まとめて .sav へ反映する（書く前に自動バックアップ）。
 * 編集中は何も書かない。ゲームの実行中は編集を開けない（セーブのプロファイルと同じ歯止め）。
 * 一覧には「バックアップから戻す」もあり、保存前に取った自動バックアップ（ほかの
 * 自動バックアップと同じ置き場所）から日時を選んで戻せる（戻す前に確認を出す）。
 */
class SaveEditActivity : AppCompatActivity() {
    override fun dispatchKeyEvent(event: KeyEvent): Boolean = super.dispatchKeyEvent(MenuKeys.translated(this, event))

    private val io = Executors.newSingleThreadExecutor()
    private lateinit var store: RomStore
    private lateinit var romName: String
    private lateinit var container: ViewGroup
    private var pad = 0

    // 編集中の状態（一覧に戻ると捨てる）
    private var editing: Editing? = null

    // ダウンロード画面の状態（一覧に戻ると捨てる。言語の選択はこの画面の中だけ）
    private var dlPlatform: String? = null
    private var dlLang: String? = null
    private var dlStatus: TextView? = null
    private var dlList: LinearLayout? = null
    private var dlFetchSeq = 0

    private class Editing(
        val plugin: SaveEditCore.Plugin,
        val openedLength: Long,
        val numbers: HashMap<Int, EditText>,
        val flags: HashMap<Int, CheckBox>,
        val choiceValues: LongArray,
        val choiceButtons: HashMap<Int, Button>,
    )

    private val pickPlugin = registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri == null) return@registerForActivityResult
        io.execute {
            val result = importPlugin(uri)
            runOnUiThread {
                Toast.makeText(this, result, Toast.LENGTH_LONG).show()
                showList()
            }
        }
    }

    override fun onDestroy() {
        io.shutdown()
        super.onDestroy()
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        OledBlack.apply(this)
        store = RomStore(this)
        romName = intent.getStringExtra(EXTRA_ROM).orEmpty()
        setContentView(R.layout.activity_settings)
        val toolbar = findViewById<com.google.android.material.appbar.MaterialToolbar>(R.id.toolbar)
        setSupportActionBar(toolbar)
        supportActionBar?.setDisplayHomeAsUpEnabled(true)
        toolbar.setNavigationOnClickListener { onBack() }
        title = getString(R.string.pgm_saveEditor_title)
        pad = (12 * resources.displayMetrics.density).toInt()
        container = findViewById(R.id.container)
        showList()
    }

    private fun onBack() {
        when {
            editing != null -> {
                editing = null
                showList()
            }
            dlLang != null -> showList()
            else -> finish()
        }
    }

    @Deprecated("Deprecated in Java")
    override fun onBackPressed() {
        when {
            editing != null -> {
                editing = null
                showList()
            }
            dlLang != null -> showList()
            else -> super.onBackPressed()
        }
    }

    private fun toast(msg: Int) = Toast.makeText(this, msg, Toast.LENGTH_LONG).show()

    private fun reasonText(reason: SaveEditCore.Reason): String = getString(
        when (reason) {
            SaveEditCore.Reason.JSON -> R.string.saveedit_reason_json
            SaveEditCore.Reason.SHAPE -> R.string.saveedit_reason_shape
            SaveEditCore.Reason.RANGE -> R.string.saveedit_reason_range
            SaveEditCore.Reason.TARGET -> R.string.saveedit_reason_target
            SaveEditCore.Reason.SIZE -> R.string.saveedit_reason_size
        }
    )

    private fun invalidText(e: SaveEditCore.Invalid): String =
        getString(R.string.saveedit_invalid, reasonText(e.reason))

    // ---------- 一覧 ----------

    private fun showList() {
        editing = null
        dlPlatform = null
        dlLang = null
        dlStatus = null
        dlList = null
        dlFetchSeq++
        container.removeAllViews()
        val root = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        root.addView(TextView(this).apply {
            text = store.displayTitle(romName)
            textSize = 16f
            setPadding(pad, pad, pad, pad / 2)
        })
        root.addView(Button(this).apply {
            text = getString(R.string.saveedit_import)
            setOnClickListener { pickPlugin.launch(arrayOf("*/*")) }
        })
        root.addView(Button(this).apply {
            text = getString(R.string.saveedit_download)
            setOnClickListener { showDownloads() }
        })
        root.addView(Button(this).apply {
            text = getString(R.string.pgm_saveBackup_title)
            setOnClickListener { showBackups() }
        })
        val files = store.saveEditPlugins(romName)
        if (files.isEmpty()) {
            root.addView(TextView(this).apply {
                text = getString(R.string.saveedit_none)
                setPadding(pad, pad, pad, pad)
            })
        }
        for (f in files) root.addView(pluginRow(f))
        container.addView(
            ScrollView(this).apply { addView(root) },
            ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT),
        )
    }

    private fun pluginRow(f: File): LinearLayout {
        val plugin = runCatching { SaveEditCore.load(f.readText(Charsets.UTF_8), null) }.getOrNull()
        val row = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            setPadding(pad, pad / 2, pad, pad / 2)
            isClickable = true
            isFocusable = true
            setOnClickListener { openEditor(f) }
        }
        row.addView(TextView(this).apply {
            text = plugin?.let { getString(R.string.saveedit_plugin_line, it.name, it.entries.size) } ?: f.name
            textSize = 15f
        }, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        row.addView(Button(this).apply {
            text = getString(R.string.saveedit_delete)
            setOnClickListener { confirmDelete(f, plugin?.name ?: f.name) }
        })
        return row
    }

    private fun confirmDelete(f: File, name: String) {
        PadDialog(this)
            .setTitle(R.string.saveedit_delete)
            .setMessage(getString(R.string.saveedit_delete_msg, name))
            .setPositiveButton(R.string.saveedit_delete) { _, _ ->
                f.delete()
                showList()
            }
            .setNegativeButton(android.R.string.cancel, null)
            .show()
    }

    /**
     * バックアップから戻す。対象は自動バックアップの一覧（セーブエディタで保存する前に
     * 取ったものを含む。置き場所・残す数は RomStore 側で共通）で、日時を選んで確認してから戻す。
     * 戻す処理そのもの（今のセーブをバックアップに残してから写す）は RomStore.restoreBackup で、
     * ほかの画面の「バックアップから戻す」と全く同じ。ゲームの実行中は編集と同じく開けない。
     */
    private fun showBackups() {
        if (EmulatorActivity.runningRomName == romName) {
            toast(R.string.saveedit_running)
            return
        }
        val list = store.backups(romName)
        if (list.isEmpty()) {
            toast(R.string.backup_none)
            return
        }
        val names = list.map { backupLabel(it) }.toTypedArray()
        PadDialog(this)
            .setTitle(R.string.backup_title)
            .setItems(names) { _, which ->
                PadDialog(this)
                    .setMessage(getString(R.string.backup_confirm, names[which]))
                    .setPositiveButton(android.R.string.ok) { _, _ ->
                        io.execute {
                            // 確認を出してから実際に戻すまでの間に実行が始まっていたら戻さない
                            val target = list[which]
                            val ok = EmulatorActivity.runningRomName != romName && target.isFile &&
                                store.restoreBackup(romName, target)
                            runOnUiThread {
                                toast(if (ok) R.string.backup_restored else R.string.saveedit_failed)
                            }
                        }
                    }
                    .setNegativeButton(android.R.string.cancel, null)
                    .show()
            }
            .show()
    }

    /** バックアップの日時の表示（yyyyMMdd_HHmmss の名前を読み形にする。同秒の連番 _2 等にも対応） */
    private fun backupLabel(f: File): String {
        val m = Regex("""^(\d{4})(\d{2})(\d{2})_(\d{2})(\d{2})(\d{2})(?:_\d+)?$""")
            .matchEntire(f.nameWithoutExtension) ?: return f.name
        val g = m.groupValues
        return "${g[1]}/${g[2]}/${g[3]} ${g[4]}:${g[5]}:${g[6]}"
    }

    // ---------- 取り込み ----------

    /** 取り込んで確かめ、よければ保存する。戻り値は画面へ出す文（成功・失敗とも） */
    private fun importPlugin(uri: android.net.Uri): String {
        val save = store.saveFile(romName)
        if (!save.exists() || save.length() == 0L) return getString(R.string.saveedit_no_save)
        val bytes = runCatching {
            contentResolver.openInputStream(uri)?.use { input ->
                val buf = java.io.ByteArrayOutputStream()
                val chunk = ByteArray(64 * 1024)
                var total = 0
                while (true) {
                    val n = input.read(chunk)
                    if (n <= 0) break
                    total += n
                    if (total > MAX_PLUGIN_BYTES) return@use null
                    buf.write(chunk, 0, n)
                }
                buf.toByteArray()
            }
        }.getOrNull() ?: return getString(R.string.saveedit_invalid, reasonText(SaveEditCore.Reason.JSON))
        return validateAndStore(String(bytes, Charsets.UTF_8)).second
    }

    /**
     * プラグインの文章を確かめ、よければこのゲームのプラグインとして保存する。
     * 手動取り込みとダウンロードで共通（検証も保存場所も全く同じ）。戻り値は (成功か, 画面へ出す文)。
     * 呼び出し側で「セーブがある」ことの確認を済ませている前提。
     */
    private fun validateAndStore(text: String): Pair<Boolean, String> {
        val save = store.saveFile(romName)
        val plugin = try {
            SaveEditCore.load(text, save.length())
        } catch (e: SaveEditCore.Invalid) {
            return false to invalidText(e)
        }
        SaveEditCore.targetError(plugin, store.gameCodeOf(romName), save.length())?.let {
            return false to getString(R.string.saveedit_invalid, reasonText(it))
        }
        val folder = store.saveEditFolder(romName).apply { mkdirs() }
        var base = plugin.name.map { c -> if (c.isLetterOrDigit() || c in "_-." || c.code > 0x7F) c else '_' }.joinToString("").trim('.', ' ')
        if (base.isEmpty()) base = "plugin"
        var file = File(folder, "$base.json")
        var n = 2
        while (file.exists()) { file = File(folder, "${base}_$n.json"); n++ }
        if (!SaveEditCore.writeAtomic(file, text.toByteArray(Charsets.UTF_8))) return false to getString(R.string.saveedit_failed)
        return true to getString(R.string.saveedit_imported, plugin.name)
    }

    // ---------- ダウンロード ----------

    /** アプリの表示言語（言語設定が無ければ端末の既定） */
    private fun appLocale(): Locale {
        val locales = AppCompatDelegate.getApplicationLocales()
        if (!locales.isEmpty) locales.get(0)?.let { return it }
        return Locale.getDefault()
    }

    private fun langDisplayName(tag: String): String =
        Locale.forLanguageTag(tag).getDisplayName(appLocale())

    /** 置き場（GitHub）からこのゲームのプラグインの一覧を出す。機種はヘッダーから自動で決める */
    private fun showDownloads() {
        val entry = store.listRoms().firstOrNull { it.name == romName }
        val header = entry?.let { store.headerBytes(it) }
        val platform = header?.let { PluginRepo.platformOf(it) }
        if (platform == null) {
            toast(R.string.saveedit_dl_unknown_game)
            return
        }
        dlPlatform = platform
        dlLang = PluginRepo.localeTag(appLocale())
        buildDownloadScreen()
        fetchListing()
    }

    private fun buildDownloadScreen() {
        val lang = dlLang ?: return
        container.removeAllViews()
        val root = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        root.addView(TextView(this).apply {
            text = store.displayTitle(romName)
            textSize = 16f
            setPadding(pad, pad, pad, pad / 2)
        })
        root.addView(Button(this).apply {
            text = getString(R.string.saveedit_dl_language, langDisplayName(lang))
            setOnClickListener { pickLanguage() }
        })
        val status = TextView(this).apply {
            textSize = 14f
            setPadding(pad, pad, pad, pad)
        }
        dlStatus = status
        root.addView(status)
        val list = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        dlList = list
        root.addView(
            ScrollView(this).apply { addView(list) },
            ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT),
        )
        container.addView(
            root,
            ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT),
        )
    }

    private fun pickLanguage() {
        val tags = PluginRepo.LANGS
        val names = tags.map { langDisplayName(it) }
        val cur = tags.indexOf(dlLang).coerceAtLeast(0)
        val adapter = ArrayAdapter(this, android.R.layout.simple_list_item_single_choice, names)
        PadDialog(this)
            .setTitle(R.string.saveedit_dl_language_title)
            .setSingleChoiceItems(adapter, cur) { d, which ->
                d.dismiss()
                if (tags[which] != dlLang) {
                    dlLang = tags[which]
                    buildDownloadScreen()
                    fetchListing()
                }
            }
            .setNegativeButton(android.R.string.cancel, null)
            .show()
    }

    private fun fetchListing() {
        val platform = dlPlatform ?: return
        val lang = dlLang ?: return
        val seq = ++dlFetchSeq
        dlStatus?.text = getString(R.string.saveedit_dl_loading)
        dlList?.removeAllViews()
        io.execute {
            val bytes = httpGet(PluginRepo.listingUrl(platform, lang), LISTING_TIMEOUT_MS, MAX_LISTING_BYTES)
            val entries = bytes?.let { PluginRepo.parseListing(String(it, Charsets.UTF_8)) }
            runOnUiThread {
                // 画面を離れた・言語を切り替えたあとの遅い応答は捨てる
                if (seq != dlFetchSeq || dlLang != lang || dlStatus == null) return@runOnUiThread
                when {
                    entries == null -> dlStatus?.text = getString(R.string.saveedit_dl_failed)
                    entries.isEmpty() -> dlStatus?.text = getString(R.string.saveedit_dl_empty)
                    else -> {
                        dlStatus?.text = ""
                        for (e in entries) dlList?.addView(downloadRow(platform, lang, e))
                    }
                }
            }
        }
    }

    private fun downloadRow(platform: String, lang: String, e: PluginRepo.RemotePlugin): LinearLayout {
        val row = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(pad, pad / 2, pad, pad / 2)
            isClickable = true
            isFocusable = true
            setOnClickListener { downloadPlugin(platform, lang, e) }
        }
        row.addView(TextView(this).apply {
            text = e.displayName
            textSize = 15f
        })
        if (e.size > 0) {
            row.addView(TextView(this).apply {
                text = android.text.format.Formatter.formatFileSize(this@SaveEditActivity, e.size)
                textSize = 12f
            })
        }
        return row
    }

    private fun downloadPlugin(platform: String, lang: String, e: PluginRepo.RemotePlugin) {
        val save = store.saveFile(romName)
        if (!save.exists() || save.length() == 0L) {
            toast(R.string.saveedit_no_save)
            return
        }
        if (e.size > MAX_PLUGIN_BYTES) {
            Toast.makeText(this, getString(R.string.saveedit_invalid, reasonText(SaveEditCore.Reason.JSON)), Toast.LENGTH_LONG).show()
            return
        }
        io.execute {
            val bytes = httpGet(PluginRepo.rawUrl(platform, lang, e.fileName), FILE_TIMEOUT_MS, MAX_PLUGIN_BYTES)
            val result = if (bytes == null || bytes.isEmpty()) {
                false to getString(R.string.saveedit_dl_failed)
            } else {
                validateAndStore(String(bytes, Charsets.UTF_8))
            }
            runOnUiThread {
                Toast.makeText(this, result.second, Toast.LENGTH_LONG).show()
                if (result.first) showList()
            }
        }
    }

    /**
     * GET してバイト列で返す（CartLabels の download と同じ作法）。
     * 200 のときは中身（[cap] を超えたら null）、404 のときは空（フォルダ・ファイルが無い）、
     * それ以外と通信の失敗は null。例外は外へ出さない。
     */
    private fun httpGet(url: String, readTimeout: Int, cap: Int): ByteArray? {
        var c: HttpURLConnection? = null
        return try {
            c = URL(url).openConnection() as HttpURLConnection
            c.connectTimeout = 8000
            c.readTimeout = readTimeout
            c.setRequestProperty("User-Agent", "mGBA-for-Android")
            when (c.responseCode) {
                200 -> c.inputStream.use { s ->
                    val out = java.io.ByteArrayOutputStream()
                    val buf = ByteArray(64 * 1024)
                    var total = 0
                    var ok = true
                    while (true) {
                        val n = s.read(buf)
                        if (n < 0) break
                        total += n
                        if (total > cap) { ok = false; break }
                        out.write(buf, 0, n)
                    }
                    if (ok) out.toByteArray() else null
                }
                404 -> ByteArray(0)
                else -> null
            }
        } catch (e: Exception) {
            null
        } finally {
            c?.disconnect()
        }
    }

    // ---------- 編集 ----------

    /**
     * .sav を上限つきで読む（上限を超えたら null＝既存の失敗表示に落ちる）。
     * 上限は正規のセーブの最大（128KiB。GB/GBA とも SaveConvert の実サイズ表の最大）
     * ＋GBA の RTC 尾 16B で、第1〜3世代を含む正規のセーブは従来どおり全量読める。
     * 全量をメモリへ載せる readBytes() と違い、読みながら数えるため、
     * 異常に大きいファイルでも上限を超えた分は読まない。
     */
    private fun readSaveCapped(save: File): ByteArray? = runCatching {
        save.inputStream().use { input ->
            val buf = java.io.ByteArrayOutputStream()
            val chunk = ByteArray(64 * 1024)
            var total = 0
            var tooBig = false
            while (true) {
                val n = input.read(chunk)
                if (n <= 0) break
                total += n
                if (total > MAX_SAVE_BYTES) { tooBig = true; break }
                buf.write(chunk, 0, n)
            }
            if (tooBig) null else buf.toByteArray()
        }
    }.getOrNull()

    private fun openEditor(f: File) {
        if (EmulatorActivity.runningRomName == romName) {
            toast(R.string.saveedit_running)
            return
        }
        val save = store.saveFile(romName)
        if (!save.exists() || save.length() == 0L) {
            toast(R.string.saveedit_no_save)
            return
        }
        io.execute {
            val data = readSaveCapped(save)
            runOnUiThread {
                if (data == null) {
                    toast(R.string.saveedit_failed)
                    return@runOnUiThread
                }
                val p = try {
                    SaveEditCore.load(f.readText(Charsets.UTF_8), data.size.toLong())
                } catch (e: SaveEditCore.Invalid) {
                    Toast.makeText(this, invalidText(e), Toast.LENGTH_LONG).show()
                    return@runOnUiThread
                }
                SaveEditCore.targetError(p, store.gameCodeOf(romName), data.size.toLong())?.let {
                    Toast.makeText(this, getString(R.string.saveedit_invalid, reasonText(it)), Toast.LENGTH_LONG).show()
                    return@runOnUiThread
                }
                buildEditor(p, data)
            }
        }
    }

    private fun buildEditor(plugin: SaveEditCore.Plugin, data: ByteArray) {
        container.removeAllViews()
        val numbers = HashMap<Int, EditText>()
        val flags = HashMap<Int, CheckBox>()
        val choiceValues = LongArray(plugin.entries.size)
        val choiceButtons = HashMap<Int, Button>()
        val ed = Editing(plugin, data.size.toLong(), numbers, flags, choiceValues, choiceButtons)
        editing = ed

        val root = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        val form = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(pad, pad, pad, pad)
        }
        form.addView(TextView(this).apply {
            text = plugin.name
            textSize = 16f
        })
        if (plugin.checksums.isNotEmpty()) {
            form.addView(TextView(this).apply {
                text = getString(
                    if (SaveEditCore.checksumsValid(plugin, data)) R.string.saveedit_checksum_ok
                    else R.string.saveedit_checksum_bad
                )
                textSize = 13f
            })
        }
        for ((i, e) in plugin.entries.withIndex()) {
            when (e) {
                is SaveEditCore.Entry.Number -> {
                    form.addView(TextView(this).apply { text = e.label; textSize = 15f })
                    val field = EditText(this).apply {
                        inputType = android.text.InputType.TYPE_CLASS_NUMBER
                        setText(SaveEditCore.readNumber(e, data).toString())
                        setSingleLine(true)
                    }
                    numbers[i] = field
                    form.addView(field)
                    form.addView(TextView(this).apply {
                        text = getString(R.string.saveedit_range, e.min, e.max)
                        textSize = 12f
                    })
                    // 候補：範囲の両端はボタンからも選べる（打たずに済むように。値は入力欄へ入るだけ）
                    if (e.min < e.max) {
                        val picks = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
                        picks.addView(Button(this).apply {
                            text = getString(R.string.saveedit_pick_min, e.min)
                            setOnClickListener {
                                field.setText(e.min.toString())
                                field.setSelection(field.text.length)
                            }
                        }, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
                        picks.addView(Button(this).apply {
                            text = getString(R.string.saveedit_pick_max, e.max)
                            setOnClickListener {
                                field.setText(e.max.toString())
                                field.setSelection(field.text.length)
                            }
                        }, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
                        form.addView(picks)
                    }
                }
                is SaveEditCore.Entry.Flag -> {
                    val box = CheckBox(this).apply {
                        text = e.label
                        textSize = 15f
                        isChecked = SaveEditCore.readFlag(e, data)
                    }
                    flags[i] = box
                    form.addView(box)
                }
                is SaveEditCore.Entry.Choice -> {
                    val now = SaveEditCore.readNumber(e, data)
                    choiceValues[i] = now
                    form.addView(TextView(this).apply { text = e.label; textSize = 15f })
                    val btn = Button(this).apply {
                        text = choiceLabel(e, now)
                        setOnClickListener { pickChoice(ed, i, e) }
                    }
                    choiceButtons[i] = btn
                    form.addView(btn)
                }
            }
        }
        root.addView(
            ScrollView(this).apply { addView(form) },
            LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f),
        )
        val bar = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        bar.addView(Button(this).apply {
            text = getString(android.R.string.cancel)
            setOnClickListener { onBack() }
        }, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        bar.addView(Button(this).apply {
            text = getString(R.string.saveedit_save)
            setOnClickListener { saveEdits() }
        }, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        root.addView(bar)
        container.addView(root, ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
    }

    private fun choiceLabel(e: SaveEditCore.Entry.Choice, v: Long): String =
        e.options.firstOrNull { it.first == v }?.second ?: getString(R.string.saveedit_value_now, v)

    private fun pickChoice(ed: Editing, index: Int, e: SaveEditCore.Entry.Choice) {
        val names = e.options.map { it.second }
        val cur = e.options.indexOfFirst { it.first == ed.choiceValues[index] }
        val adapter = ArrayAdapter(this, android.R.layout.simple_list_item_single_choice, names)
        PadDialog(this)
            .setTitle(e.label)
            .setSingleChoiceItems(adapter, cur) { d, which ->
                ed.choiceValues[index] = e.options[which].first
                ed.choiceButtons[index]?.text = e.options[which].second
                d.dismiss()
            }
            .setNegativeButton(android.R.string.cancel, null)
            .show()
    }

    /** 「保存する」。値の確認 → 実行中・大きさの再確認 → 反映（バックアップ付き）の順で、途中で合わなければ何も書かない */
    private fun saveEdits() {
        val ed = editing ?: return
        val plugin = ed.plugin
        val values = LongArray(plugin.entries.size)
        for ((i, e) in plugin.entries.withIndex()) {
            when (e) {
                is SaveEditCore.Entry.Number -> {
                    val raw = ed.numbers[i]?.text?.toString()?.trim().orEmpty()
                    val v = raw.toLongOrNull()
                    if (v == null || v < e.min || v > e.max) {
                        Toast.makeText(this, getString(R.string.saveedit_bad_value, e.label, e.min, e.max), Toast.LENGTH_LONG).show()
                        return
                    }
                    values[i] = v
                }
                is SaveEditCore.Entry.Flag -> values[i] = if (ed.flags[i]?.isChecked == true) 1 else 0
                is SaveEditCore.Entry.Choice -> values[i] = ed.choiceValues[i]
            }
        }
        io.execute {
            val save = store.saveFile(romName)
            val msg: Int
            when {
                EmulatorActivity.runningRomName == romName -> msg = R.string.saveedit_running
                !save.exists() || save.length() == 0L -> msg = R.string.saveedit_no_save
                save.length() != ed.openedLength -> msg = R.string.saveedit_invalid_size
                else -> {
                    val data = readSaveCapped(save)
                    // 空白（消去された状態）のセーブには保存しない。空白のまま書き戻すと
                    // チェックサムだけが正しく付け直され、ゲームに受理される「正しい空白」に
                    // なってしまうため（実データは残っていない）。
                    val blank = data != null && SaveEditCore.isBlankImage(plugin, data)
                    val newBytes = if (blank) null else data?.let {
                        runCatching { SaveEditCore.applyAll(plugin, it, values) }.getOrNull()
                    }
                    msg = when {
                        blank -> R.string.saveedit_blank_refused
                        newBytes == null -> R.string.saveedit_failed
                        store.applyEditedSave(romName, newBytes) -> R.string.saveedit_saved
                        else -> R.string.saveedit_failed
                    }
                }
            }
            runOnUiThread {
                if (msg == R.string.saveedit_saved) {
                    toast(R.string.saveedit_saved)
                    editing = null
                    showList()
                } else {
                    toast(msg)
                }
            }
        }
    }

    companion object {
        private const val EXTRA_ROM = "romName"
        private const val MAX_PLUGIN_BYTES = 1_000_000
        private const val MAX_SAVE_BYTES = 128 * 1024 + 16
        private const val MAX_LISTING_BYTES = 4_000_000
        private const val LISTING_TIMEOUT_MS = 15_000
        private const val FILE_TIMEOUT_MS = 20_000

        fun open(context: Context, romName: String) {
            context.startActivity(Intent(context, SaveEditActivity::class.java).putExtra(EXTRA_ROM, romName))
        }
    }
}
