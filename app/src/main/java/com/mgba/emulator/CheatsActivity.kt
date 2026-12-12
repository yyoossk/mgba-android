package com.mgba.emulator

import android.view.KeyEvent
import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.text.InputType
import android.view.Gravity
import android.view.ViewGroup
import android.widget.CheckBox
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import java.io.File

/** チートの 1 組（名前・コード・オンオフ） */
data class Cheat(var name: String, var codes: String, var enabled: Boolean, var directive: String = "")

/**
 * mGBA 形式のチートファイル
 *   !disabled      ← 次の組がオフ
 *   # 名前
 *   コード
 */
object CheatFile {
    fun load(file: File): MutableList<Cheat> {
        val list = ArrayList<Cheat>()
        if (!file.exists()) return list
        var disabledNext = false
        var directiveNext = ""
        var cur: Cheat? = null
        for (raw in file.readLines()) {
            val line = raw.trimEnd()
            when {
                line == "!disabled" -> disabledNext = true
                line.startsWith("!") -> directiveNext = line.removePrefix("!") // コードの形式（GSAv1・PARv3 など）
                line.startsWith("#") -> {
                    cur = Cheat(line.removePrefix("#").trim(), "", !disabledNext, directiveNext)
                    list += cur
                    disabledNext = false
                    directiveNext = ""
                }
                line.isBlank() -> Unit
                else -> {
                    if (cur == null) {
                        cur = Cheat("#", "", !disabledNext)
                        list += cur
                        disabledNext = false
                    }
                    cur.codes = if (cur.codes.isEmpty()) line.trim() else cur.codes + "\n" + line.trim()
                }
            }
        }
        return list
    }

    fun save(file: File, list: List<Cheat>) {
        val sb = StringBuilder()
        for (c in list) {
            if (!c.enabled) sb.append("!disabled\n")
            if (c.directive.isNotEmpty()) sb.append('!').append(c.directive).append('\n')
            sb.append("# ").append(c.name.replace('\n', ' ')).append('\n')
            c.codes.lines().map { it.trim() }.filter { it.isNotEmpty() }.forEach { sb.append(it).append('\n') }
        }
        file.writeText(sb.toString())
    }

    /** libretro 形式（.cht）を読む */
    fun parseCht(text: String): List<Cheat> {
        val map = HashMap<String, String>()
        for (line in text.lines()) {
            val i = line.indexOf('=')
            if (i > 0) map[line.substring(0, i).trim()] = line.substring(i + 1).trim().trim('"')
        }
        val n = map["cheats"]?.toIntOrNull() ?: 0
        return (0 until n).mapNotNull { i ->
            val code = map["cheat${i}_code"] ?: return@mapNotNull null
            Cheat(
                map["cheat${i}_desc"] ?: "#${i + 1}",
                code.split('+').joinToString("\n") { it.trim() },
                map["cheat${i}_enable"] == "true",
            )
        }
    }
}

/** チートの一覧・追加・編集 */
class CheatsActivity : AppCompatActivity() {
    /** コントローラーの ◯・✕ を、設定に合わせて決定・キャンセルにする */
    override fun dispatchKeyEvent(event: KeyEvent): Boolean = super.dispatchKeyEvent(MenuKeys.translated(this, event))

    private lateinit var store: RomStore
    private lateinit var romName: String
    private lateinit var cheats: MutableList<Cheat>
    private lateinit var adapter: RecyclerView.Adapter<RecyclerView.ViewHolder>
    private val inGame get() = intent.getBooleanExtra(EXTRA_IN_GAME, false)

    private val importFile = registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) {
            val text = contentResolver.openInputStream(uri)?.use { it.readBytes().toString(Charsets.UTF_8) } ?: return@registerForActivityResult
            val name = store.displayName(uri)?.lowercase() ?: ""
            val added = if (name.endsWith(".cht")) CheatFile.parseCht(text) else {
                val tmp = File(cacheDir, "import.cheats").apply { writeText(text) }
                CheatFile.load(tmp)
            }
            cheats.addAll(added)
            saveAll()
            Toast.makeText(this, getString(R.string.cheat_imported, added.size), Toast.LENGTH_SHORT).show()
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        OledBlack.apply(this) // 有機EL の本当の黒（夜の面だけ・setContentView より前）
        setContentView(R.layout.activity_settings)
        val toolbar = findViewById<com.google.android.material.appbar.MaterialToolbar>(R.id.toolbar)
        setSupportActionBar(toolbar)
        supportActionBar?.setDisplayHomeAsUpEnabled(true)
        toolbar.setNavigationOnClickListener { finish() }
        store = RomStore(this)
        romName = intent.getStringExtra(EXTRA_ROM) ?: run { finish(); return }
        title = getString(R.string.cheat_title)
        cheats = CheatFile.load(store.cheatFile(romName))

        val container = findViewById<ViewGroup>(R.id.container)
        val root = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        // ボタンは 2 つずつ 2 段（長い言語でも切れないように。幅は等分、文字は 2 行まで）
        val buttons = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        fun button(label: Int, onClick: () -> Unit) = com.google.android.material.button.MaterialButton(this).apply {
            setText(label)
            maxLines = 2
            setOnClickListener { onClick() }
        }
        val m = (4 * resources.displayMetrics.density).toInt()
        fun row(vararg b: android.view.View) = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            b.forEach { addView(it, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply { setMargins(m, 0, m, 0) }) }
        }
        buttons.addView(row(button(R.string.cheat_online) { searchOnline() }, button(R.string.cheat_db) { searchDatabase() }))
        buttons.addView(row(button(R.string.cheat_import) { importFile.launch(arrayOf("*/*")) }, button(R.string.cheat_add) { edit(null) }))
        root.addView(buttons)
        val list = RecyclerView(this)
        list.layoutManager = LinearLayoutManager(this)
        adapter = object : RecyclerView.Adapter<RecyclerView.ViewHolder>() {
            override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): RecyclerView.ViewHolder {
                val row = LinearLayout(parent.context).apply {
                    orientation = LinearLayout.HORIZONTAL
                    gravity = Gravity.CENTER_VERTICAL
                    val p = (12 * resources.displayMetrics.density).toInt()
                    setPadding(p, p / 2, p, p / 2)
                    layoutParams = RecyclerView.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
                    setBackgroundResource(android.R.drawable.list_selector_background)
                    addView(CheckBox(parent.context))
                    addView(TextView(parent.context).apply {
                        textSize = 16f
                        layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
                    })
                }
                return object : RecyclerView.ViewHolder(row) {}
            }

            override fun getItemCount() = cheats.size

            override fun onBindViewHolder(holder: RecyclerView.ViewHolder, position: Int) {
                val row = holder.itemView as LinearLayout
                val check = row.getChildAt(0) as CheckBox
                val text = row.getChildAt(1) as TextView
                val c = cheats[position]
                check.setOnCheckedChangeListener(null)
                check.isChecked = c.enabled
                check.setOnCheckedChangeListener { _, on -> c.enabled = on; saveAll(notify = false) }
                text.text = c.name + "\n" + c.codes.lines().first() + if (c.codes.lines().size > 1) " …" else ""
                row.setOnClickListener { edit(holder.bindingAdapterPosition) }
            }
        }
        list.adapter = adapter
        root.addView(list, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))
        root.addView(TextView(this).apply {
            setText(R.string.cheat_help)
            val p = (12 * resources.displayMetrics.density).toInt()
            setPadding(p, p, p, p)
            textSize = 12f
        })
        container.addView(root)
    }

    // ---------- チートのデータベース（libretro の .cht ファイルを集めたフォルダ） ----------
    private val pickDbFolder = registerForActivityResult(ActivityResultContracts.OpenDocumentTree()) { uri ->
        if (uri != null) {
            runCatching { contentResolver.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION) }
            getSharedPreferences("cheatdb", MODE_PRIVATE).edit().putString("folder", uri.toString()).apply()
            searchDatabase()
        }
    }

    /** ゲームの名前に近い .cht を探して選ばせる */
    private fun searchDatabase() {
        val folder = getSharedPreferences("cheatdb", MODE_PRIVATE).getString("folder", null)?.let(android.net.Uri::parse)
        if (folder == null) {
            PadDialog(this)
                .setTitle(R.string.cheat_db)
                .setMessage(R.string.cheat_db_help)
                .setPositiveButton(R.string.cheat_db_pick) { _, _ -> pickDbFolder.launch(null) }
                .setNegativeButton(android.R.string.cancel, null)
                .show()
            return
        }
        // フォルダの中身の問い合わせは相手のアプリへの通信で、ファイルが多いと時間がかかる。画面のスレッドでは行わない
        Thread {
            val found = ArrayList<Pair<String, android.net.Uri>>()
            fun walk(docId: String, depth: Int) {
                val children = android.provider.DocumentsContract.buildChildDocumentsUriUsingTree(folder, docId)
                runCatching {
                    contentResolver.query(children, arrayOf(
                        android.provider.DocumentsContract.Document.COLUMN_DOCUMENT_ID,
                        android.provider.DocumentsContract.Document.COLUMN_DISPLAY_NAME,
                        android.provider.DocumentsContract.Document.COLUMN_MIME_TYPE,
                    ), null, null, null)?.use { c ->
                        while (c.moveToNext()) {
                            val id = c.getString(0)
                            val name = c.getString(1) ?: continue
                            if (c.getString(2) == android.provider.DocumentsContract.Document.MIME_TYPE_DIR) {
                                if (depth < 2) walk(id, depth + 1)
                            } else if (name.lowercase().endsWith(".cht") || name.lowercase().endsWith(".cheats")) {
                                found += name to android.provider.DocumentsContract.buildDocumentUriUsingTree(folder, id)
                            }
                        }
                    }
                }
            }
            walk(android.provider.DocumentsContract.getTreeDocumentId(folder), 0)
            // 名前の近い順（ゲームの名前の単語がいくつ入っているか）
            val words = romName.substringBeforeLast('.').lowercase().split(Regex("[^\\p{L}\\p{N}]+")).filter { it.length >= 2 }
            val ranked = found.map { (n, u) -> Triple(n, u, words.count { n.lowercase().contains(it) }) }
                .filter { it.third > 0 }
                .sortedByDescending { it.third }
                .take(30)
            runOnUiThread {
                if (isFinishing || isDestroyed) return@runOnUiThread
                if (ranked.isEmpty()) {
                    PadDialog(this)
                        .setMessage(getString(R.string.cheat_db_none, found.size))
                        .setPositiveButton(R.string.cheat_db_pick) { _, _ -> pickDbFolder.launch(null) }
                        .setNegativeButton(android.R.string.cancel, null)
                        .show()
                    return@runOnUiThread
                }
                PadDialog(this)
                    .setTitle(R.string.cheat_db)
                    .setItems(ranked.map { it.first.substringBeforeLast('.') }.toTypedArray()) { _, which ->
                        val uri = ranked[which].second
                        val text = contentResolver.openInputStream(uri)?.use { it.readBytes().toString(Charsets.UTF_8) } ?: return@setItems
                        val added = if (ranked[which].first.lowercase().endsWith(".cht")) CheatFile.parseCht(text) else {
                            val tmp = File(cacheDir, "import.cheats").apply { writeText(text) }
                            CheatFile.load(tmp)
                        }
                        added.forEach { it.enabled = false }
                        cheats.addAll(added)
                        saveAll()
                        Toast.makeText(this, getString(R.string.cheat_imported, added.size), Toast.LENGTH_SHORT).show()
                    }
                    .setNeutralButton(R.string.cheat_db_pick) { _, _ -> pickDbFolder.launch(null) }
                    .setNegativeButton(android.R.string.cancel, null)
                    .show()
            }
        }.apply { isDaemon = true }.start()
    }

    /** 第29弾：チートの一覧（libretro-database の cht フォルダ）をネットから探して取り込む */
    /*
     * ネットからチートを探す（v1.16.2）：
     *   ・libretro-database の cht（GB・GBC は両方のフォルダを見る）
     *   ・OpenEmu のチート集（ROM の MD5 でぴったり合うものだけ）
     * 出すのはこのゲームのものだけ：ROM の中身から見分けた正しい名前（と、ほかの地域の名前）・ファイル名の題名と、
     * かっこ（地域・版）を除いた題名が同じものに限る（前は言葉が 1 つ合うだけで別のゲームも出ていた）
     */
    private fun searchOnline() {
        val ext = romName.substringAfterLast('.', "").lowercase()
        val systems = when (ext) {
            "gb", "dmg", "sgb", "gbc", "cgb" -> listOf("Nintendo - Game Boy", "Nintendo - Game Boy Color")
            else -> listOf("Nintendo - Game Boy Advance")
        }
        Toast.makeText(this, R.string.cheat_online_loading, Toast.LENGTH_SHORT).show()
        val app = applicationContext
        Thread {
            val list = systems.flatMap { sys -> runCatching { onlineList(app, sys) }.getOrDefault(emptyList()) }
            val entry = runCatching { RomStore(app).listRoms().firstOrNull { it.name == romName } }.getOrNull()
            val ident = entry?.let { runCatching { RomIdent.identify(app, it) }.getOrNull() }
            val exact = (ident?.let { runCatching { RomIdent.otherRegions(app, it) }.getOrDefault(emptyList()) + it } ?: emptyList()).map { it.lowercase() }.toSet()
            // GB・GBC：ヘッダーの英字の題名（ROM を改造して名前で見分けられないとき用。言葉 2 つ以上のときだけ）
            val headWords = entry?.let { runCatching { RomIdent.headerTitle(app, it) }.getOrNull() }
                ?.lowercase()?.split(Regex("[^a-z0-9]+"))?.filter { it.length >= 2 } ?: emptyList()
            /*
             * v1.16.9：地域を合わせる。チートのコードは地域で番地が違うので、日本のソフトに海外版のコードを入れても効かない（固まることもある）。
             *   前は「ほかの地域の名前」も同じゲームとして扱っていて、日本のソフトに海外版のチートが並び、日本版のチートが埋もれていた
             *   ただし、日本版のチート自体がチート集に無いゲームでは、地域で落とすと何も出なくなる。
             *   そのため日本のソフトでは落とさず、地域の合うものを先・合わないものを後に並べる（下の ranked・pool の組み立て）
             */
            val japan = entry?.let { runCatching { RomIdent.isJapan(app, it) }.getOrNull() } ?: ident?.contains("Japan")
            val regionOk = { n: String ->
                val r = Regex("\\(([^)]*)\\)").findAll(n).map { it.groupValues[1].lowercase() }.toList()
                val tagged = r.any { t -> listOf("japan", "usa", "europe", "world", "germany", "france", "spain", "italy", "korea", "china", "australia").any { it in t } } ||
                    Regex("\\((g|f|e|u|j|s|i)\\)", RegexOption.IGNORE_CASE).containsMatchIn(n)
                when (japan) {
                    true -> !tagged || r.any { "japan" in it || "world" in it } || Regex("\\(j\\)", RegexOption.IGNORE_CASE).containsMatchIn(n)
                    false -> !r.any { it == "japan" || it.startsWith("japan,") } && !Regex("\\(j\\)", RegexOption.IGNORE_CASE).containsMatchIn(n)
                    null -> true
                }
            }
            val titles = (exact + romName.substringBeforeLast('.').lowercase()).map { baseTitle(it) }.filter { it.length >= 2 }.toSet()
            val matched = list.mapNotNull { (n, u) ->
                val nn = n.substringBeforeLast('.').lowercase()
                when {
                    nn in exact -> Triple(n, u, 2)
                    baseTitle(nn) in titles -> Triple(n, u, 1)
                    headWords.size >= 2 && baseTitle(nn).let { b -> headWords.all { w -> b.contains(w) } } -> Triple(n, u, 0)
                    else -> null
                }
            }.distinctBy { it.first }.sortedByDescending { it.third }
            /*
             * 日本のソフトでは、地域の合うものを先に並べ、合わないものも後ろに続けて出す。
             *   チート集には日本版のファイル自体が無いゲームが多く（銀・GBA のポケモン等）、
             *   地域で全部落とすと「何も出ない」になっていた。順序で先後を付けるので、日本版が埋もれることもない
             */
            val ranked = (if (japan == true) matched.filter { regionOk(it.first) } + matched.filter { !regionOk(it.first) }
                else matched.filter { regionOk(it.first) }).take(40)
            // OpenEmu のチート集（MD5 でぴったり）
            val oe = entry?.let { e -> runCatching { openEmuCheats(app, e.file) }.getOrNull() } ?: emptyList()
            runOnUiThread {
                if (isFinishing || isDestroyed) return@runOnUiThread
                if (list.isEmpty() && oe.isEmpty()) {
                    Toast.makeText(this, R.string.cheat_online_failed, Toast.LENGTH_LONG).show()
                    return@runOnUiThread
                }
                val items = ArrayList<Pair<String, () -> Unit>>()
                if (oe.isNotEmpty()) items += "OpenEmu（${oe.size}）" to {
                    oe.forEach { it.enabled = false }
                    cheats.addAll(oe)
                    saveAll()
                    Toast.makeText(this, getString(R.string.cheat_imported, oe.size), Toast.LENGTH_SHORT).show()
                }
                for ((n, u, _) in ranked) items += ("libretro：" + n.substringBeforeLast('.')) to { downloadCht(u) }
                // 見つからないとき・ほかを探したいとき：名前を入れて探す（地域の合うものを先に並べ、日本のソフトでは全部から探す）
                val pool = if (japan == true) list.filter { regionOk(it.first) } + list.filter { !regionOk(it.first) }
                    else list.filter { regionOk(it.first) }
                items += getString(R.string.cheat_online_by_name) to { searchByName(pool) }
                if (ranked.isEmpty() && oe.isEmpty()) Toast.makeText(this, R.string.cheat_online_none_for_game, Toast.LENGTH_LONG).show()
                PadDialog(this)
                    .setTitle(R.string.cheat_online)
                    .setItems(items.map { it.first }.toTypedArray()) { _, which -> items[which].second() }
                    .setNegativeButton(android.R.string.cancel, null)
                    .show()
            }
        }.apply { isDaemon = true }.start()
    }

    /** 名前の一部を入れて、チート集から探す（ローマ字・英語。例：pocket monsters） */
    private fun searchByName(pool: List<Pair<String, String>>) {
        val input = android.widget.EditText(this).apply {
            setSingleLine()
            hint = getString(R.string.cheat_online_by_name_hint)
            setText(romName.substringBeforeLast('.').replace(Regex("\\([^)]*\\)|\\[[^\\]]*\\]"), "").trim().takeIf { t -> t.all { it.code < 0x80 } } ?: "")
        }
        PadDialog(this)
            .setTitle(R.string.cheat_online_by_name)
            .setView(input)
            .setPositiveButton(android.R.string.ok) { _, _ ->
                val words = input.text.toString().lowercase().split(Regex("[^\\p{L}\\p{N}]+")).filter { it.isNotEmpty() }
                val hits = if (words.isEmpty()) emptyList() else pool.filter { (n, _) -> val b = baseTitle(n); words.all { b.contains(it) } }.take(60)
                if (hits.isEmpty()) {
                    Toast.makeText(this, R.string.cheat_online_none_for_game, Toast.LENGTH_LONG).show()
                    return@setPositiveButton
                }
                PadDialog(this)
                    .setTitle(R.string.cheat_online)
                    .setItems(hits.map { it.first.substringBeforeLast('.') }.toTypedArray()) { _, which -> downloadCht(hits[which].second) }
                    .setNegativeButton(android.R.string.cancel, null)
                    .show()
            }
            .setNegativeButton(android.R.string.cancel, null)
            .show()
    }

    /**
     * かっこ（地域・版・言語）と記号を除いた題名（「Pokemon - Crystal Version (USA, Europe) (Rev 1)」→「pokemoncrystal」）。
     * 表記の違いもそろえる：日本版の名前に多い「Pocket Monsters」は「Pokemon」に、「Version」は題名の一部として数えない
     * （そろえないと、日本版の名前で見分けた GBA のポケモン等が、海外版のチートと題名で一致しなかった）
     */
    private fun baseTitle(n: String): String =
        n.lowercase().replace(Regex("\\([^)]*\\)|\\[[^\\]]*\\]"), "").replace(Regex("\\band\\b"), "")
            .replace(Regex("[^\\p{L}\\p{N}]+"), "")
            .replace("pocketmonsters", "pokemon").replace("version", "")

    private fun downloadCht(url: String) {
        Thread {
            val text = runCatching { httpGet(url) }.getOrNull()
            runOnUiThread {
                if (isFinishing || isDestroyed) return@runOnUiThread
                if (text == null) {
                    Toast.makeText(this, R.string.cheat_online_failed, Toast.LENGTH_LONG).show()
                    return@runOnUiThread
                }
                val added = CheatFile.parseCht(text)
                added.forEach { it.enabled = false }
                cheats.addAll(added)
                saveAll()
                Toast.makeText(this, getString(R.string.cheat_imported, added.size), Toast.LENGTH_SHORT).show()
            }
        }.apply { isDaemon = true }.start()
    }

    private fun saveAll(notify: Boolean = true) {
        CheatFile.save(store.cheatFile(romName), cheats)
        if (notify) adapter.notifyDataSetChanged()
    }

    private fun edit(index: Int?) {
        val c = index?.let { cheats[it] }
        val pad = (16 * resources.displayMetrics.density).toInt()
        val form = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(pad, pad / 2, pad, 0)
        }
        val name = EditText(this).apply {
            setHint(R.string.cheat_name)
            setText(c?.name ?: "")
            inputType = InputType.TYPE_CLASS_TEXT
        }
        val codes = EditText(this).apply {
            setHint(R.string.cheat_codes)
            setText(c?.codes ?: "")
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_MULTI_LINE or InputType.TYPE_TEXT_FLAG_CAP_CHARACTERS or InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS
            minLines = 3
            typeface = android.graphics.Typeface.MONOSPACE
        }
        form.addView(name)
        form.addView(codes)
        val b = PadDialog(this)
            .setTitle(if (c == null) R.string.cheat_add else R.string.cheat_edit)
            .setView(form)
            .setPositiveButton(android.R.string.ok, null)
            .setNegativeButton(android.R.string.cancel, null)
        if (index != null) b.setNeutralButton(R.string.rom_delete) { _, _ ->
            cheats.removeAt(index)
            saveAll()
        }
        val dialog = b.create()
        dialog.setOnShowListener {
            dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
                val code = codes.text.toString().trim()
                if (code.isEmpty()) {
                    codes.error = getString(R.string.cheat_empty)
                    return@setOnClickListener
                }
                // ゲーム中ならコードの形式を見分ける（GameShark・Action Replay を自動で。マスターコードは外す）
                var finalCode = code
                var directive = c?.directive ?: ""
                if (inGame) {
                    val t = runCatching { NativeLib.detectCheatType(code) }.getOrDefault(0)
                    if (t < 0) {
                        codes.error = getString(R.string.cheat_invalid)
                        return@setOnClickListener
                    }
                    if (t and 0x100 != 0) {
                        finalCode = code.lines().filter { it.isNotBlank() }.drop(1).joinToString("\n")
                        Toast.makeText(this, R.string.cheat_master_removed, Toast.LENGTH_LONG).show()
                    }
                    directive = if (NativeLib.getPlatform() == 0) when (t and 0xFF) { 2 -> "GSAv1"; 3 -> "PARv3"; else -> "" } else ""
                }
                val n = name.text.toString().trim().ifEmpty { getString(R.string.cheat_default_name, cheats.size + 1) }
                if (c == null) cheats += Cheat(n, finalCode, true, directive) else { c.name = n; c.codes = finalCode; c.directive = directive }
                saveAll()
                dialog.dismiss()
            }
        }
        dialog.show()
    }

    companion object {
        /** 一覧（名前 → ダウンロード先）。1 日のあいだは覚えておいたものを使う */
        fun onlineList(context: Context, system: String): List<Pair<String, String>> {
            val cache = File(context.cacheDir, "cht_" + system.replace(Regex("[^A-Za-z0-9]"), "_") + ".json")
            // フォルダの中身の一覧は、contents では 1000 件で切れる（GBA のチート集はそれより多い）ので、tree で全部取る（v1.11.0）
            val enc = java.net.URLEncoder.encode(system, "UTF-8").replace("+", "%20")
            val json = if (cache.exists() && System.currentTimeMillis() - cache.lastModified() < 24L * 3600 * 1000) cache.readText() else {
                httpGet("https://api.github.com/repos/libretro/libretro-database/git/trees/master:cht/$enc").also { cache.writeText(it) }
            }
            val out = ArrayList<Pair<String, String>>()
            val root = runCatching { org.json.JSONObject(json) }.getOrNull()
            val arr = root?.optJSONArray("tree") ?: runCatching { org.json.JSONArray(json) }.getOrNull() ?: return out
            for (i in 0 until arr.length()) {
                val o = arr.optJSONObject(i) ?: continue
                val name = o.optString("path").ifEmpty { o.optString("name") }
                if (!name.lowercase().endsWith(".cht")) continue
                val dl = o.optString("download_url").takeIf { it.startsWith("https://") }
                    ?: ("https://raw.githubusercontent.com/libretro/libretro-database/master/cht/$enc/" + java.net.URLEncoder.encode(name, "UTF-8").replace("+", "%20"))
                out += name to dl
            }
            return out
        }

        /** OpenEmu のチート集から、ROM の MD5 がぴったり合うゲームのチート（1 日のあいだは覚えておいたものを使う） */
        fun openEmuCheats(context: Context, rom: File?): List<Cheat> {
            if (rom == null || !rom.exists()) return emptyList()
            val md5 = java.security.MessageDigest.getInstance("MD5").let { d ->
                rom.inputStream().use { input -> val buf = ByteArray(65536); while (true) { val n = input.read(buf); if (n < 0) break; d.update(buf, 0, n) } }
                d.digest().joinToString("") { "%02x".format(it) }
            }
            val cache = File(context.cacheDir, "openemu_cheats.xml")
            val xml = if (cache.exists() && System.currentTimeMillis() - cache.lastModified() < 24L * 3600 * 1000) cache.readText() else
                httpGet("https://raw.githubusercontent.com/OpenEmu/OpenEmu/master/OpenEmu/Other%20Assets/cheats-database.xml").also { cache.writeText(it) }
            val out = ArrayList<Cheat>()
            for (g in Regex("<game\\b[\\s\\S]*?</game>").findAll(xml)) {
                val block = g.value
                if (!Regex("md5=\"$md5\"", RegexOption.IGNORE_CASE).containsMatchIn(block)) continue
                for (c in Regex("<cheat\\b[^>]*>").findAll(block)) {
                    fun attr(a: String) = Regex("$a=\"([^\"]*)\"").find(c.value)?.groupValues?.get(1)?.let { android.text.Html.fromHtml(it, 0).toString() } ?: ""
                    val code = attr("code").replace("+", "\n")
                    if (code.isNotBlank()) out += Cheat(attr("description").ifEmpty { "OpenEmu" }, code, false)
                }
            }
            return out
        }

        fun httpGet(url: String): String {
            val c = java.net.URL(url).openConnection() as java.net.HttpURLConnection
            c.connectTimeout = 10000
            c.readTimeout = 20000
            c.setRequestProperty("User-Agent", "mGBA-Android")
            c.setRequestProperty("Accept", "application/vnd.github+json")
            try {
                if (c.responseCode !in 200..299) throw java.io.IOException("HTTP " + c.responseCode)
                return c.inputStream.use { it.readBytes().toString(Charsets.UTF_8) }
            } finally {
                c.disconnect()
            }
        }

        const val EXTRA_ROM = "rom"
        const val EXTRA_IN_GAME = "inGame"

        fun open(context: Context, romName: String, inGame: Boolean = false) {
            context.startActivity(Intent(context, CheatsActivity::class.java).putExtra(EXTRA_ROM, romName).putExtra(EXTRA_IN_GAME, inGame))
        }
    }
}
