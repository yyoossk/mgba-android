package com.mgba.emulator

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.text.format.Formatter
import android.view.Gravity
import android.view.KeyEvent
import android.view.View
import android.view.ViewGroup
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.TextView
import androidx.appcompat.app.AppCompatActivity
import androidx.documentfile.provider.DocumentFile
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import java.io.File
import java.io.FileInputStream
import java.io.InputStream
import java.security.MessageDigest
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.Executors

/**
 * 重複したゲームを探す画面（ライブラリの ︙ メニュー →「重複を探す」）。
 * ライブラリの ROM を「中身」で比べ、同じ中身のファイル（名前違い・フォルダ違いのコピー）を
 * まとめて出す。比べ方は、まず大きさで分け、同じ大きさのものだけ中身の SHA-256 を比べて確かめる
 * （大きさが違う時点で別物なので、ハッシュを取るのは大きさが重なったものだけ）。
 * ハッシュは少しずつ読みながら取るので、128MB の ROM でもメモリには載せない。
 * 取ったハッシュは（場所・大きさ・更新日時）と組で覚えておき、次回は変わったものだけ取り直す。
 * この画面は消したりまとめたりはしない。ファイルを押すと結果を持ってライブラリへ戻り、
 * そちらの個別メニュー（開いた時点で今の状態を読み直す）が開くので、消すかどうかはそこで決める。
 * フォルダの ROM（content://）も、ContentResolver のストリームで同じように比べる。
 */
class DupesActivity : AppCompatActivity() {
    /** コントローラーの ◯・✕ を、設定に合わせて決定・キャンセルにする */
    override fun dispatchKeyEvent(event: KeyEvent): Boolean = super.dispatchKeyEvent(MenuKeys.translated(this, event))

    private lateinit var store: RomStore
    private val io = Executors.newSingleThreadExecutor()

    @Volatile private var cancelled = false
    private var scanning = false

    private lateinit var progressArea: LinearLayout
    private lateinit var statusLabel: TextView
    private lateinit var progressBar: ProgressBar
    private lateinit var list: RecyclerView
    private lateinit var empty: TextView
    private lateinit var rescanButton: com.google.android.material.button.MaterialButton

    /** 一覧の1行（重複の組の見出し、またはファイル1件） */
    private sealed class Row {
        class Header(val count: Int, val size: Long) : Row()
        class Item(val info: DupeScan.FileInfo, val entry: RomStore.RomEntry, val folder: String) : Row()
    }

    private var rows: List<Row> = emptyList()
    private val fmt = SimpleDateFormat("yyyy/M/d HH:mm", Locale.JAPAN)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        OledBlack.apply(this) // 有機EL の本当の黒（夜の面だけ・setContentView より前）
        setContentView(R.layout.activity_settings)
        val toolbar = findViewById<com.google.android.material.appbar.MaterialToolbar>(R.id.toolbar)
        setSupportActionBar(toolbar)
        supportActionBar?.setDisplayHomeAsUpEnabled(true)
        toolbar.setNavigationOnClickListener { finish() }
        title = getString(R.string.dupes_title)
        store = RomStore(this)

        val d = resources.displayMetrics.density
        val pad = (12 * d).toInt()
        val m = (4 * d).toInt()
        val root = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }

        progressArea = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        statusLabel = TextView(this).apply {
            textSize = 15f
            setPadding(pad, pad, pad, pad / 2)
        }
        progressArea.addView(statusLabel)
        progressBar = ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal).apply {
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
                .apply { setMargins(pad, 0, pad, 0) }
        }
        progressArea.addView(progressBar)
        val cancelButton = com.google.android.material.button.MaterialButton(this).apply {
            setText(android.R.string.cancel)
            maxLines = 2
            setOnClickListener { cancelled = true }
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
                .apply { setMargins(m, m, m, 0) }
        }
        progressArea.addView(cancelButton)
        root.addView(progressArea)

        rescanButton = com.google.android.material.button.MaterialButton(this).apply {
            setText(R.string.dupes_rescan)
            maxLines = 2
            setOnClickListener { startScan() }
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
                .apply { setMargins(m, m, m, 0) }
            visibility = View.GONE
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
            visibility = View.GONE
        }
        root.addView(empty, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))
        findViewById<ViewGroup>(R.id.container).addView(root)
        startScan()
    }

    override fun onDestroy() {
        cancelled = true
        io.shutdown()
        super.onDestroy()
    }

    /** ハッシュの覚え（この画面専用の保存。1行 = 大きさ<TAB>更新日時<TAB>ハッシュ<TAB>場所） */
    private fun loadCache(): HashMap<String, String> {
        val prefs = getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val map = HashMap<String, String>()
        val raw = runCatching { prefs.getString(KEY_HASHES, "") }.getOrNull() ?: ""
        for (line in raw.lines()) {
            val p = line.split('\t', limit = 4)
            if (p.size == 4) map[p[3]] = p[0] + '\t' + p[1] + '\t' + p[2]
        }
        return map
    }

    private fun saveCache(cache: Map<String, String>, liveIds: Set<String>) {
        val sb = StringBuilder()
        for ((id, v) in cache) if (id in liveIds) sb.append(v).append('\t').append(id).append('\n')
        getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putString(KEY_HASHES, sb.toString()).apply()
    }

    /** 1件分の素性（場所・大きさ・更新日時）を取る。取れなければ null（飛ばす） */
    private fun statOf(entry: RomStore.RomEntry): DupeScan.FileInfo? {
        val f = entry.file
        if (f != null) {
            if (!f.exists()) return null
            return DupeScan.FileInfo(f.absolutePath, entry.name, f.length(), f.lastModified())
        }
        val uri = entry.uri ?: return null
        val size = Folders.fileSize(this, uri)
        val mtime = runCatching { DocumentFile.fromSingleUri(this, uri)?.lastModified() ?: 0L }.getOrDefault(0L)
        return DupeScan.FileInfo(uri.toString(), entry.name, size, mtime)
    }

    /** 中身を読むストリームを開く（アプリ内はファイル、フォルダの ROM は ContentResolver） */
    private fun openStream(info: DupeScan.FileInfo, entry: RomStore.RomEntry): InputStream? = runCatching {
        when {
            entry.file != null -> FileInputStream(entry.file)
            entry.uri != null -> contentResolver.openInputStream(entry.uri)
            else -> null
        }
    }.getOrNull()

    private fun startScan() {
        if (scanning) return
        scanning = true
        cancelled = false
        rows = emptyList()
        adapter.notifyDataSetChanged()
        progressArea.visibility = View.VISIBLE
        rescanButton.visibility = View.GONE
        list.visibility = View.GONE
        empty.visibility = View.GONE
        statusLabel.text = getString(R.string.dupes_scanning, 0, 0)
        progressBar.progress = 0
        io.execute { runScan() }
    }

    private fun runScan() {
        val entries = store.listRoms()
        var skipped = 0
        // 素性を取る（消えている・読めないものは飛ばす）
        val known = ArrayList<DupeScan.FileInfo>()
        val unknown = ArrayList<Pair<DupeScan.FileInfo, RomStore.RomEntry>>()
        val infos = ArrayList<Pair<DupeScan.FileInfo, RomStore.RomEntry>>()
        for (e in entries) {
            val info = runCatching { statOf(e) }.getOrNull()
            if (info == null) {
                skipped++
                continue
            }
            infos += info to e
            if (info.size >= 0) known += info else unknown += info to e
        }
        val cache = loadCache()
        val hashed = HashMap<String, String>() // 場所 → ハッシュ（この回の結果）
        var total = unknown.size
        var done = 0
        fun progress() {
            val dn = done
            val tt = total
            runOnUiThread {
                if (isFinishing || isDestroyed) return@runOnUiThread
                statusLabel.text = getString(R.string.dupes_scanning, dn, tt)
                progressBar.max = maxOf(tt, 1)
                progressBar.progress = dn
            }
        }
        // 大きさの分からないものは、読みながら数えて大きさを決める（ハッシュもここで取る）
        for ((info, e) in unknown) {
            if (cancelled) break
            val counted = longArrayOf(0L)
            val stream = openStream(info, e)
            val h = stream?.use { s ->
                runCatching { DupeScan.hashStream(CountingStream(s, counted)) { cancelled } }.getOrNull()
            }
            done++
            progress()
            if (h == null) {
                if (cancelled) break
                skipped++
                continue
            }
            val sized = DupeScan.FileInfo(info.id, info.name, counted[0], info.mtime)
            known += sized
            infos.remove(info to e)
            infos += sized to e
            hashed[info.id] = h
        }
        // 大きさが重なったものだけ、ハッシュを取る（覚えがあれば取り直さない）。
        // 引くときは場所（id）で引く。名前は同名の別ファイルがありうるので鍵には使わない
        val entryById = infos.associate { it.first.id to it.second }
        val candidates = DupeScan.sizeGroups(known).flatten()
        total += candidates.count { it.id !in hashed }
        progress()
        for (info in candidates) {
            if (cancelled) break
            if (info.id in hashed) continue
            val e = entryById[info.id] ?: continue
            val key = info.size.toString() + '\t' + info.mtime
            // 覚えは、大きさと更新日時が両方とも今と同じときだけ使う（どちらか変われば取り直す）。
            // 更新日時が取れていないもの（0）は覚えを使わない・残さない（古い覚えで誤判定しないため）
            val cached = if (info.mtime > 0) cache[info.id]?.let { if (it.startsWith(key + '\t')) it.substring(key.length + 1) else null } else null
            if (cached != null) {
                hashed[info.id] = cached
                done++
                progress()
                continue
            }
            val stream = openStream(info, e)
            val h = stream?.use { s -> runCatching { DupeScan.hashStream(s) { cancelled } }.getOrNull() }
            done++
            progress()
            if (h == null) {
                if (cancelled) break
                skipped++
                continue
            }
            hashed[info.id] = h
            if (info.mtime > 0) cache[info.id] = key + '\t' + h
        }
        if (!cancelled) saveCache(cache, infos.mapTo(HashSet()) { it.first.id })
        val groups = if (cancelled) emptyList() else DupeScan.dupeGroups(infos.mapNotNull { (info, _) -> hashed[info.id]?.let { info to it } })
        val built = ArrayList<Row>()
        for (g in groups) {
            built += Row.Header(g.size, g[0].size)
            for (info in g) {
                val e = entryById[info.id] ?: continue
                built += Row.Item(info, e, folderOf(e))
            }
        }
        val wasCancelled = cancelled
        val skippedCount = skipped
        runOnUiThread {
            scanning = false
            if (isFinishing || isDestroyed) return@runOnUiThread
            progressArea.visibility = View.GONE
            rescanButton.visibility = View.VISIBLE
            rows = built
            adapter.notifyDataSetChanged()
            when {
                wasCancelled -> {
                    empty.text = getString(R.string.dupes_cancelled)
                    empty.visibility = View.VISIBLE
                    list.visibility = View.GONE
                }
                built.isEmpty() -> {
                    empty.text = if (skippedCount > 0)
                        getString(R.string.dupes_none) + "\n" + getString(R.string.dupes_skipped, skippedCount)
                    else getString(R.string.dupes_none)
                    empty.visibility = View.VISIBLE
                    list.visibility = View.GONE
                }
                else -> {
                    list.visibility = View.VISIBLE
                    empty.visibility = View.GONE
                }
            }
        }
    }

    /** ファイルの置き場所の表示（アプリ内はフォルダのパス、フォルダの ROM はドキュメントの場所） */
    private fun folderOf(entry: RomStore.RomEntry): String {
        entry.file?.let { return it.parentFile?.absolutePath ?: "" }
        val uri = entry.uri ?: return ""
        // content://…/document/primary:Roms/game.gba の形から、フォルダ部分を取り出す
        val seg = runCatching { android.net.Uri.decode(uri.lastPathSegment ?: "") }.getOrDefault("")
        val folder = seg.substringBeforeLast('/', "")
        return if (folder.isNotEmpty()) folder else uri.toString()
    }

    private fun onItemTap(item: Row.Item) {
        // 結果を持ってライブラリへ戻る。個別メニューは MainActivity が今の状態を読み直して開く
        // （この画面の結果が古くても、消すなどの操作はそちらで今のファイルに対して行われる）。
        // 名前だけでなく場所（loc）も一緒に返す。名前だけでは、別フォルダにある同名の
        // 実体を取り違えて、選んだのとは別の実体に起動・削除などの操作が効いてしまう
        setResult(Activity.RESULT_OK, Intent().putExtra(RESULT_ROM, item.entry.name)
            .putExtra(RESULT_LOC, RomStore.locatorOf(item.entry)))
        finish()
    }

    private val adapter = object : RecyclerView.Adapter<RecyclerView.ViewHolder>() {
        override fun getItemViewType(position: Int) = if (rows[position] is Row.Header) 0 else 1

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): RecyclerView.ViewHolder {
            val dp = parent.resources.displayMetrics.density
            val p = (12 * dp).toInt()
            if (viewType == 0) {
                val tv = TextView(parent.context).apply {
                    textSize = 14f
                    setTypeface(typeface, android.graphics.Typeface.BOLD)
                    setPadding(p, p, p, p / 2)
                    layoutParams = RecyclerView.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
                }
                return object : RecyclerView.ViewHolder(tv) {}
            }
            val row = LinearLayout(parent.context).apply {
                orientation = LinearLayout.VERTICAL
                setPadding(p, p / 2, p, p / 2)
                layoutParams = RecyclerView.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
                setBackgroundResource(android.R.drawable.list_selector_background)
                addView(TextView(parent.context).apply { textSize = 16f })
                addView(TextView(parent.context).apply { textSize = 12f })
                addView(TextView(parent.context).apply { textSize = 12f })
            }
            return object : RecyclerView.ViewHolder(row) {}
        }

        override fun getItemCount() = rows.size

        override fun onBindViewHolder(holder: RecyclerView.ViewHolder, position: Int) {
            when (val r = rows[position]) {
                is Row.Header -> (holder.itemView as TextView).text =
                    getString(R.string.dupes_group, r.count, Formatter.formatFileSize(this@DupesActivity, r.size))
                is Row.Item -> {
                    val row = holder.itemView as LinearLayout
                    (row.getChildAt(0) as TextView).text = r.info.name
                    (row.getChildAt(1) as TextView).text = r.folder
                    val played = store.lastPlayed(r.entry.name)
                    val playedText = if (played > 0) getString(R.string.last_played, fmt.format(Date(played))) else getString(R.string.never_played)
                    (row.getChildAt(2) as TextView).text =
                        Formatter.formatFileSize(this@DupesActivity, r.info.size) + "　" + playedText + "　" +
                            getString(R.string.play_time, PlayTimeFormat.format(this@DupesActivity, store.playTimeMs(r.entry.name)))
                    row.setOnClickListener { onItemTap(r) }
                }
            }
        }
    }

    /** 読みながらバイト数を数える包み（大きさの分からないフォルダ ROM 用） */
    private class CountingStream(private val src: InputStream, private val counted: LongArray) : InputStream() {
        override fun read(): Int {
            val b = src.read()
            if (b >= 0) counted[0]++
            return b
        }

        override fun read(b: ByteArray, off: Int, len: Int): Int {
            val n = src.read(b, off, len)
            if (n > 0) counted[0] += n
            return n
        }

        override fun close() = src.close()
    }

    companion object {
        const val RESULT_ROM = "dupesRom"
        /** RESULT_ROM の実体の場所（RomStore.locatorOf）。受け口の引き直しはこちらを優先する */
        const val RESULT_LOC = "dupesRomLoc"
        private const val PREFS = "dupe_scan"
        private const val KEY_HASHES = "hashes"
    }
}

/**
 * 重複の判定の純粋な部分（Context に触らない。ホスト側のテストで確かめられる）。
 * ハッシュに SHA-256 を使う理由: 「中身が同じ」と言い切るための判定なので、
 * 衝突の心配がほぼ無いものを選ぶ。取るのは大きさが重なったファイルだけなので、
 * 速さよりも確かさを優先しても実用上の重さにはならない。
 */
object DupeScan {
    /** 1ファイル分の素性（場所の識別・名前・大きさ・更新日時） */
    data class FileInfo(val id: String, val name: String, val size: Long, val mtime: Long)

    /**
     * ストリームを 64KB ずつ読みながら SHA-256 を取り、16進文字列で返す。
     * [cancelled] が true を返したら中止して null を返す（呼び出し側が「中止」と分かるように）。
     * ファイル全体をメモリに載せることはしない。
     */
    fun hashStream(input: InputStream, cancelled: () -> Boolean = { false }): String? {
        val md = MessageDigest.getInstance("SHA-256")
        val buf = ByteArray(1 shl 16)
        while (true) {
            if (cancelled()) return null
            val n = input.read(buf)
            if (n <= 0) break
            md.update(buf, 0, n)
        }
        return md.digest().joinToString("") { "%02x".format(it.toInt() and 0xFF) }
    }

    /** 大きさでまとめ、2件以上ある大きさの組だけ返す（大きさが違う時点で別物） */
    fun sizeGroups(files: List<FileInfo>): List<List<FileInfo>> =
        files.filter { it.size >= 0 }.groupBy { it.size }.values.filter { it.size >= 2 }

    /**
     * （大きさ・ハッシュ）が一致する組を重複として返す。
     * 組は「無駄になっている容量（大きさ × 余りの件数）」の大きい順、中は名前順。
     */
    fun dupeGroups(hashed: List<Pair<FileInfo, String>>): List<List<FileInfo>> =
        hashed.groupBy { it.first.size to it.second }.values
            .map { g -> g.map { it.first }.sortedBy { it.name.lowercase() } }
            .filter { it.size >= 2 }
            .sortedByDescending { it[0].size * (it.size - 1) }
}
