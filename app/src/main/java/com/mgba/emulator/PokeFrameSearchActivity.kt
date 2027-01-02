package com.mgba.emulator

import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.text.InputType
import android.view.KeyEvent
import android.view.View
import android.view.ViewGroup
import android.widget.ArrayAdapter
import android.widget.Button
import android.widget.CheckBox
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.ScrollView
import android.widget.Spinner
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import java.util.Locale
import java.util.concurrent.Executors

/**
 * 第3世代フレーム検索（機能3）と逆引き（機能5）の画面。1画面でモードを切り替える。
 *
 * 機能3（search）: 初期シード・メソッド・条件（色違い/性格/個体値下限）を入れて
 * 範囲を走査し、合う進数の一覧を出す。TID/SID は開いたときに今のゲームの
 * .sav（[Sav3Parser]）から自動で入れ、欄はそのまま編集できる。
 * 機能5（reverse）: 性格と個体値から、その個体が出る進数を逆引きする。
 * 手持ち・ボックスから選ぶとセーブ内の個体の性格・個体値で欄を埋める。
 *
 * 走査は裏スレッドで実行し、進捗表示とキャンセルを持つ。生成式は PokeCore の
 * [Gen3Generator] / [Gen3WildGenerator]、走査は [PokeFrameSearch] に任せる。
 * タマゴの生成はコアに無いため扱わない。
 *
 * 入口は [start]（mode = "search" / "reverse"）。
 */
class PokeFrameSearchActivity : AppCompatActivity() {

    override fun dispatchKeyEvent(event: KeyEvent): Boolean = super.dispatchKeyEvent(MenuKeys.translated(this, event))

    private val io = Executors.newSingleThreadExecutor()
    private val handler = Handler(Looper.getMainLooper())
    @Volatile private var cancelled = false
    @Volatile private var running = false

    private var mode: String = MODE_SEARCH
    private var loadedSave: Sav3Save? = null
    private var loadedMons: List<Gen3Pokemon> = emptyList()

    private val japanese: Boolean get() = Locale.getDefault().language == "ja"

    override fun onDestroy() {
        cancelled = true
        handler.removeCallbacksAndMessages(null)
        io.shutdownNow()
        super.onDestroy()
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        OledBlack.apply(this)
        setContentView(R.layout.activity_settings)
        val toolbar = findViewById<com.google.android.material.appbar.MaterialToolbar>(R.id.toolbar)
        setSupportActionBar(toolbar)
        supportActionBar?.setDisplayHomeAsUpEnabled(true)
        toolbar.setNavigationOnClickListener { finish() }
        mode = intent.getStringExtra(EXTRA_MODE)?.takeIf { it == MODE_REVERSE } ?: MODE_SEARCH
        title = getString(R.string.poke_search_title)

        val ctx = this
        val d = resources.displayMetrics.density
        val pad = (16 * d).toInt()
        fun dp(v: Int) = (v * d).toInt()
        fun label(textRes: Int) = TextView(ctx).apply {
            setText(textRes); setPadding(0, dp(10), 0, 0)
        }
        fun numField(hintRes: Int, hex: Boolean = false): EditText = EditText(ctx).apply {
            inputType = if (hex) InputType.TYPE_CLASS_TEXT else InputType.TYPE_CLASS_NUMBER
            setHint(hintRes)
            setSingleLine(true)
        }
        fun spinnerOf(items: List<String>): Spinner {
            val sp = Spinner(ctx)
            sp.adapter = ArrayAdapter(ctx, android.R.layout.simple_spinner_dropdown_item, items)
            return sp
        }

        val root = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(pad, pad / 2, pad, pad)
        }

        // ---- モード切替 ----
        val modeRow = LinearLayout(ctx).apply { orientation = LinearLayout.HORIZONTAL }
        val searchModeBtn = Button(ctx).apply { setText(R.string.poke_search_mode_search) }
        val reverseModeBtn = Button(ctx).apply { setText(R.string.poke_search_mode_reverse) }
        modeRow.addView(searchModeBtn, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        modeRow.addView(reverseModeBtn, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        root.addView(modeRow)

        // ---- 共通欄 ----
        root.addView(label(R.string.poke_search_seed))
        val seedField = numField(R.string.poke_search_seed_hint, hex = true)
        root.addView(seedField)
        root.addView(label(R.string.poke_search_method))
        val methodLabels = listOf("Method 1", "Method 2", "Method 4", "H-1", "H-2", "H-4")
        val methods = listOf(
            Gen3Method.METHOD_1, Gen3Method.METHOD_2, Gen3Method.METHOD_4,
            Gen3Method.H_1, Gen3Method.H_2, Gen3Method.H_4,
        )
        val methodSpinner = spinnerOf(methodLabels)
        root.addView(methodSpinner)
        root.addView(label(R.string.poke_search_start_advance))
        val startField = numField(R.string.poke_search_start_hint).apply { setText("0") }
        root.addView(startField)
        root.addView(label(R.string.poke_search_span))
        val spanField = numField(R.string.poke_search_span_hint).apply {
            setText(PokeFrameSearch.DEFAULT_SPAN.toString())
        }
        root.addView(spanField)

        val natureNames = (0 until 25).map { PokeData.natureName(it, japanese) }
        val statLabels = listOf(
            R.string.poke_search_stat_hp, R.string.poke_search_stat_atk, R.string.poke_search_stat_def,
            R.string.poke_search_stat_spe, R.string.poke_search_stat_spa, R.string.poke_search_stat_spd,
        )
        fun ivRow(): Pair<LinearLayout, List<EditText>> {
            val row = LinearLayout(ctx).apply { orientation = LinearLayout.HORIZONTAL }
            val fields = ArrayList<EditText>()
            for (i in 0 until 6) {
                val col = LinearLayout(ctx).apply { orientation = LinearLayout.VERTICAL }
                col.addView(TextView(ctx).apply { setText(statLabels[i]); textSize = 12f })
                val f = EditText(ctx).apply {
                    inputType = InputType.TYPE_CLASS_NUMBER
                    setSingleLine(true)
                }
                fields += f
                col.addView(f)
                row.addView(col, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
            }
            return row to fields
        }

        // ---- 機能3（検索）の欄 ----
        val searchSection = LinearLayout(ctx).apply { orientation = LinearLayout.VERTICAL }
        searchSection.addView(label(R.string.poke_search_tid))
        val tidField = numField(R.string.poke_search_id_hint)
        searchSection.addView(tidField)
        searchSection.addView(label(R.string.poke_search_sid))
        val sidField = numField(R.string.poke_search_id_hint)
        searchSection.addView(sidField)
        val saveNote = TextView(ctx).apply { textSize = 12f }
        searchSection.addView(saveNote)
        val shinyCheck = CheckBox(ctx).apply { setText(R.string.poke_search_shiny_only) }
        searchSection.addView(shinyCheck)
        searchSection.addView(label(R.string.poke_search_nature))
        val searchNatureSpinner = spinnerOf(listOf(getString(R.string.poke_search_any)) + natureNames)
        searchSection.addView(searchNatureSpinner)
        searchSection.addView(label(R.string.poke_search_min_ivs))
        val (minIvRow, minIvFields) = ivRow()
        searchSection.addView(minIvRow)
        root.addView(searchSection)

        // ---- 機能5（逆引き）の欄 ----
        val reverseSection = LinearLayout(ctx).apply { orientation = LinearLayout.VERTICAL }
        val pickButton = Button(ctx).apply { setText(R.string.poke_search_pick_from_save) }
        reverseSection.addView(pickButton)
        reverseSection.addView(label(R.string.poke_search_nature))
        val reverseNatureSpinner = spinnerOf(natureNames)
        reverseSection.addView(reverseNatureSpinner)
        reverseSection.addView(label(R.string.poke_search_ivs))
        val (revIvRow, revIvFields) = ivRow()
        reverseSection.addView(revIvRow)
        reverseSection.addView(label(R.string.poke_search_hp_type))
        val hpTypeNames = (0 until 16).map { PokeFrameSearch.hiddenPowerTypeName(it, japanese) }
        val hpSpinner = spinnerOf(listOf(getString(R.string.poke_search_any)) + hpTypeNames)
        reverseSection.addView(hpSpinner)
        root.addView(reverseSection)

        // ---- 実行・進捗・結果 ----
        val runButton = Button(ctx)
        root.addView(runButton)
        val progressBar = ProgressBar(ctx, null, android.R.attr.progressBarStyleHorizontal).apply {
            max = 1000
            visibility = View.GONE
        }
        root.addView(progressBar)
        val progressText = TextView(ctx)
        root.addView(progressText)
        val resultsBox = LinearLayout(ctx).apply { orientation = LinearLayout.VERTICAL }
        root.addView(resultsBox)

        fun refreshMode() {
            val search = mode == MODE_SEARCH
            searchSection.visibility = if (search) View.VISIBLE else View.GONE
            reverseSection.visibility = if (search) View.GONE else View.VISIBLE
            searchModeBtn.isEnabled = !search
            reverseModeBtn.isEnabled = search
            runButton.setText(if (search) R.string.poke_search_run_search else R.string.poke_search_run_reverse)
        }
        searchModeBtn.setOnClickListener { mode = MODE_SEARCH; refreshMode() }
        reverseModeBtn.setOnClickListener { mode = MODE_REVERSE; refreshMode() }
        refreshMode()

        pickButton.setOnClickListener {
            if (loadedMons.isEmpty()) {
                Toast.makeText(ctx, R.string.poke_search_no_save_mons, Toast.LENGTH_LONG).show()
                return@setOnClickListener
            }
            val labels = loadedMons.map { mon ->
                val species = mon.speciesName(japanese)
                val nick = mon.nickname.ifEmpty { species }
                getString(
                    R.string.poke_search_pick_line, nick, species,
                    PokeData.natureName(mon.nature, japanese),
                    mon.ivs.hp, mon.ivs.atk, mon.ivs.def, mon.ivs.spe, mon.ivs.spa, mon.ivs.spd,
                )
            }
            val adapter = ArrayAdapter(ctx, android.R.layout.simple_list_item_single_choice, labels)
            PadDialog(ctx)
                .setTitle(R.string.poke_search_pick_from_save)
                .setSingleChoiceItems(adapter, -1) { dialog, which ->
                    val mon = loadedMons[which]
                    reverseNatureSpinner.setSelection(mon.nature)
                    val ivs = mon.ivs.toList()
                    for (i in 0 until 6) revIvFields[i].setText(ivs[i].toString())
                    dialog.dismiss()
                }
                .setNegativeButton(android.R.string.cancel, null)
                .show()
        }

        fun parseCommon(): Triple<Int, Long, Long>? {
            val seed = PokeFrameSearch.parseSeed(seedField.text.toString())
            if (seed == null) { seedField.error = getString(R.string.poke_search_err_seed); return null }
            val start = startField.text.toString().trim().toLongOrNull()
            if (start == null || start < 0L || start > Int.MAX_VALUE) {
                startField.error = getString(R.string.poke_search_err_number); return null
            }
            val span = spanField.text.toString().trim().toLongOrNull()
            if (span == null || span < 1L) {
                spanField.error = getString(R.string.poke_search_err_number); return null
            }
            if (span > PokeFrameSearch.MAX_SPAN) {
                spanField.error = getString(R.string.poke_search_err_span_cap, PokeFrameSearch.MAX_SPAN)
                return null
            }
            return Triple(seed, start, span)
        }

        fun formatHit(hit: PokeFrameSearch.FrameHit, tid: Int, sid: Int): String {
            val s = hit.spread
            val sb = StringBuilder()
            sb.append(getString(
                R.string.poke_search_result_main, s.advance,
                String.format(Locale.US, "%08X", s.pid),
                PokeData.natureName(s.nature, japanese),
            ))
            when (s.shinyKind(tid, sid)) {
                Gen3Formulas.ShinyKind.STAR -> sb.append(getString(R.string.poke_search_shiny_star))
                Gen3Formulas.ShinyKind.SQUARE -> sb.append(getString(R.string.poke_search_shiny_square))
                Gen3Formulas.ShinyKind.NONE -> Unit
            }
            sb.append('\n').append(getString(
                R.string.poke_search_result_ivs,
                s.ivs.hp, s.ivs.atk, s.ivs.def, s.ivs.spe, s.ivs.spa, s.ivs.spd,
                PokeFrameSearch.hiddenPowerTypeName(s.hiddenPower.typeIndex, japanese), s.hiddenPower.power,
            ))
            if (hit.encounterSlot != null) {
                sb.append('\n').append(getString(
                    R.string.poke_search_result_wild, hit.encounterSlot, hit.level ?: 0,
                ))
            }
            return sb.toString()
        }

        runButton.setOnClickListener {
            if (running) { // 実行中はキャンセルボタンとして働く
                cancelled = true
                return@setOnClickListener
            }
            val common = parseCommon() ?: return@setOnClickListener
            val (seed, start, span) = common
            val method = methods[methodSpinner.selectedItemPosition]
            val tid: Int
            val sid: Int
            val task: () -> PokeFrameSearch.Outcome
            if (mode == MODE_SEARCH) {
                tid = PokeFrameSearch.parseTrainerId(tidField.text.toString()) ?: 0
                if (tidField.text.toString().trim().isNotEmpty() &&
                    PokeFrameSearch.parseTrainerId(tidField.text.toString()) == null
                ) { tidField.error = getString(R.string.poke_search_err_id); return@setOnClickListener }
                sid = PokeFrameSearch.parseTrainerId(sidField.text.toString()) ?: 0
                if (sidField.text.toString().trim().isNotEmpty() &&
                    PokeFrameSearch.parseTrainerId(sidField.text.toString()) == null
                ) { sidField.error = getString(R.string.poke_search_err_id); return@setOnClickListener }
                val minIvs = ArrayList<Int?>()
                var ivBad = false
                for (f in minIvFields) {
                    val v = PokeFrameSearch.parseIvField(f.text.toString())
                    if (v == PokeFrameSearch.INVALID_IV) { f.error = getString(R.string.poke_search_err_iv); ivBad = true }
                    minIvs += v
                }
                if (ivBad) return@setOnClickListener
                val cond = PokeFrameSearch.SearchConditions(
                    shinyOnly = shinyCheck.isChecked,
                    tid = tid, sid = sid,
                    nature = (searchNatureSpinner.selectedItemPosition - 1).takeIf { it >= 0 },
                    minIvs = minIvs,
                )
                task = {
                    PokeFrameSearch.search(seed, start, span, method, cond,
                        shouldCancel = { cancelled },
                        onProgress = { done, total -> postProgress(progressBar, progressText, done, total) })
                }
            } else {
                tid = PokeFrameSearch.parseTrainerId(tidField.text.toString()) ?: 0
                sid = PokeFrameSearch.parseTrainerId(sidField.text.toString()) ?: 0
                val ivVals = ArrayList<Int>()
                var ivBad = false
                for (f in revIvFields) {
                    val v = PokeFrameSearch.parseIvField(f.text.toString())
                    if (v == null || v == PokeFrameSearch.INVALID_IV) {
                        f.error = getString(R.string.poke_search_err_iv); ivBad = true
                    } else ivVals += v
                }
                if (ivBad) return@setOnClickListener
                val nature = reverseNatureSpinner.selectedItemPosition
                val hpType = (hpSpinner.selectedItemPosition - 1).takeIf { it >= 0 }
                task = {
                    PokeFrameSearch.reverse(seed, start, span, method, nature, IvSet.ofList(ivVals), hpType,
                        shouldCancel = { cancelled },
                        onProgress = { done, total -> postProgress(progressBar, progressText, done, total) })
                }
            }
            cancelled = false
            running = true
            resultsBox.removeAllViews()
            progressBar.visibility = View.VISIBLE
            progressBar.progress = 0
            progressText.text = ""
            runButton.setText(R.string.poke_search_cancel)
            io.execute {
                val outcome = runCatching { task() }.getOrNull()
                handler.post {
                    running = false
                    progressBar.visibility = View.GONE
                    refreshMode()
                    if (outcome == null) {
                        progressText.text = getString(R.string.poke_search_failed)
                        return@post
                    }
                    progressText.text = when {
                        outcome.cancelled -> getString(R.string.poke_search_cancelled, outcome.scanned)
                        outcome.capped -> getString(
                            R.string.poke_search_capped, outcome.hits.size, PokeFrameSearch.MAX_RESULTS)
                        outcome.hits.isEmpty() -> getString(R.string.poke_search_no_hits)
                        else -> getString(R.string.poke_search_done, outcome.hits.size, outcome.scanned)
                    }
                    for (hit in outcome.hits) {
                        resultsBox.addView(TextView(ctx).apply {
                            text = formatHit(hit, tid, sid)
                            setPadding(0, dp(4), 0, dp(4))
                        })
                    }
                }
            }
        }

        val container = findViewById<ViewGroup>(R.id.container)
        container.addView(
            ScrollView(ctx).apply { addView(root) },
            ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT),
        )

        // ---- 今のゲームの .sav から TID/SID と個体一覧を読み込む（裏スレッド） ----
        io.execute {
            val loaded = loadCurrentSave()
            handler.post {
                if (loaded != null) {
                    loadedSave = loaded
                    // 個体側も表示側（PokeSaveView.monText）・ライブ側（PokeLive）と同じく
                    // 記録チェックサムが合う個体だけを残す。不一致の個体は選択ダイアログに
                    // 出さず、性格・個体値を逆引きへも流用しない。
                    // 選択ダイアログは愛称（記録チェックサムの対象外）も出すため、
                    // 所属セクションのチェックサムが合う個体だけに絞る
                    loadedMons = (loaded.party + loaded.boxes.flatten())
                        .filter { !it.isEmpty && it.checksumValid && it.sectionChecksumOk }
                    // トレーナー情報のあるセクション0のチェックサムが合わない場合は
                    // TID/SID/名前を本物として流用せず、手入力を促す既存文言に落とす
                    if (loaded.trainerChecksumOk) {
                        if (tidField.text.toString().isEmpty()) tidField.setText(loaded.trainer.tid.toString())
                        if (sidField.text.toString().isEmpty()) sidField.setText(loaded.trainer.sid.toString())
                        saveNote.text = getString(R.string.poke_search_save_loaded, loaded.trainer.name)
                    } else {
                        saveNote.text = getString(R.string.poke_search_save_not_found)
                    }
                } else {
                    saveNote.text = getString(R.string.poke_search_save_not_found)
                }
            }
        }
    }

    private fun postProgress(bar: ProgressBar, text: TextView, done: Long, total: Long) {
        handler.post {
            if (!running) return@post
            bar.progress = if (total > 0) ((done * 1000L) / total).toInt() else 0
            text.text = getString(R.string.poke_search_progress, done, total)
        }
    }

    /**
     * 今のゲーム（実行中、無ければ最後に遊んだゲーム）の .sav を [Sav3Parser] で読む。
     * セーブの置き場所は [RomStore.saveFile]（SaveEditActivity と同じ経路）。読めなければ null。
     */
    private fun loadCurrentSave(): Sav3Save? {
        val store = RomStore(this)
        val roms = store.listRoms()
        if (roms.isEmpty()) return null
        val runningName = EmulatorActivity.runningRomName
        val ordered = roms.sortedWith(
            compareByDescending<RomStore.RomEntry> { it.name == runningName }
                .thenByDescending { store.lastPlayed(it.name) }
        )
        for (entry in ordered) {
            val f = store.saveFile(entry.name)
            if (!f.exists() || f.length() < Sav3Parser.FILE_SIZE) continue
            // パーサが使うのは先頭 128KiB（Sav3Parser.FILE_SIZE）だけなので、全量を
            // メモリへ読まず、その固定長までで読みを止める（RTC 尾など末尾は元々切り捨てられる）
            val bytes = runCatching {
                f.inputStream().use { input ->
                    val buf = ByteArray(Sav3Parser.FILE_SIZE)
                    var off = 0
                    while (off < buf.size) {
                        val n = input.read(buf, off, buf.size - off)
                        if (n <= 0) break
                        off += n
                    }
                    buf.copyOf(off)
                }
            }.getOrNull() ?: continue
            val result = Sav3Parser.parse(bytes)
            if (result is Sav3Result.Success) return result.save
        }
        return null
    }

    companion object {
        private const val EXTRA_MODE = "mode"
        const val MODE_SEARCH = "search"
        const val MODE_REVERSE = "reverse"

        /** フレーム検索画面を開く。mode は "search"（機能3）か "reverse"（機能5）。 */
        fun start(context: Context, mode: String) {
            context.startActivity(
                Intent(context, PokeFrameSearchActivity::class.java).putExtra(EXTRA_MODE, mode)
            )
        }
    }
}
