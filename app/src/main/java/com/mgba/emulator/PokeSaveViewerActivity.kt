package com.mgba.emulator

import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.view.KeyEvent
import android.view.ViewGroup
import android.widget.ArrayAdapter
import android.widget.Button
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import androidx.appcompat.app.AppCompatActivity
import java.util.Locale
import java.util.concurrent.Executors

/**
 * 第3世代セーブのポケモン表示（FEATURE 1）。読み取り専用。
 *
 * 今のゲーム（実行中の ROM、無ければ最後に遊んだ ROM）の .sav を
 * [RomStore.saveFile] で探し、[Sav3Parser] で解析して、トレーナー情報
 * （TID / SID を両方とも表示するのがこの機能の目的）と手持ち・ボックスを出す。
 * この画面はセーブファイルへ一切書かない（読み取りだけ）。
 *
 * 入口は [start] のみ。「ポケモン」ハブ側が呼ぶ想定で、この画面自体は
 * メニュー項目を持たない（PokeTimerActivity と同じ作法）。
 */
class PokeSaveViewerActivity : AppCompatActivity() {
    override fun dispatchKeyEvent(event: KeyEvent): Boolean = super.dispatchKeyEvent(MenuKeys.translated(this, event))

    private val io = Executors.newSingleThreadExecutor()
    private lateinit var container: ViewGroup
    private var pad = 0

    private var save: Sav3Save? = null
    private var selectedBox = 0
    private var boxList: LinearLayout? = null
    private var boxButton: Button? = null

    override fun onDestroy() {
        io.shutdown()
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
        title = getString(R.string.poke_viewer_title)
        pad = (12 * resources.displayMetrics.density).toInt()
        container = findViewById(R.id.container)
        showMessage(getString(R.string.poke_viewer_loading))
        load()
    }

    private fun labels(): PokeViewLabels = PokeViewLabels(
        unverified = getString(R.string.poke_viewer_unverified),
        shinyStar = getString(R.string.poke_viewer_shiny_star),
        shinySquare = getString(R.string.poke_viewer_shiny_square),
        levelFormat = getString(R.string.poke_viewer_level),
        natureFormat = getString(R.string.poke_viewer_nature),
        ivsFormat = getString(R.string.poke_viewer_ivs),
        evsFormat = getString(R.string.poke_viewer_evs),
        hiddenPowerFormat = getString(R.string.poke_viewer_hidden_power),
        pidFormat = getString(R.string.poke_viewer_pid),
    )

    private fun showMessage(msg: String) {
        container.removeAllViews()
        val tv = TextView(this).apply {
            text = msg
            textSize = 15f
            setPadding(pad, pad, pad, pad)
        }
        container.addView(
            ScrollView(this).apply { addView(tv) },
            ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT),
        )
    }

    /** 今のゲームの .sav を読み、解析する。失敗は全てエラー文表示に落とし、落ちない */
    private fun load() {
        io.execute {
            val store = RomStore(this)
            // ハブから開かれる前提: 実行中のゲームを最優先し、無ければ最後に遊んだゲーム
            val romName = EmulatorActivity.runningRomName ?: store.listRoms().firstOrNull()?.name
            val error: String?
            var loaded: Sav3Save? = null
            var gameTitle = ""
            when {
                romName == null -> error = getString(R.string.poke_viewer_error_no_game)
                else -> {
                    gameTitle = store.displayTitle(romName)
                    val file = store.saveFile(romName)
                    error = when {
                        !file.exists() || file.length() == 0L -> getString(R.string.poke_viewer_error_no_save)
                        // RTC 尾付き（128KiB+16B = 131088B）も正とする。パーサが先頭 128KiB を読む
                        file.length() < Sav3Parser.FILE_SIZE.toLong() ->
                            getString(R.string.poke_viewer_error_bad_size)
                        // 上限（128KiB+RTC 尾 16B）を超えるファイルは異常として同じエラーに落とす
                        file.length() > (Sav3Parser.FILE_SIZE + 16).toLong() ->
                            getString(R.string.poke_viewer_error_bad_size)
                        else -> {
                            val bytes = readSaveCapped(file, Sav3Parser.FILE_SIZE + 16)
                            val result = bytes?.let { runCatching { Sav3Parser.parse(it) }.getOrNull() }
                            when (result) {
                                is Sav3Result.Success -> {
                                    loaded = result.save
                                    null
                                }
                                else -> getString(R.string.poke_viewer_error_invalid)
                            }
                        }
                    }
                }
            }
            val resultSave = loaded
            val resultError = error
            val resultTitle = gameTitle
            runOnUiThread {
                if (isFinishing || isDestroyed) return@runOnUiThread
                if (resultSave == null) {
                    showMessage(resultError ?: getString(R.string.poke_viewer_error_invalid))
                } else {
                    save = resultSave
                    selectedBox = resultSave.currentBox.coerceIn(0, 13)
                    buildScreen(resultSave, resultTitle)
                }
            }
        }
    }

    /**
     * .sav を上限つきで読む（上限を超えたら null）。
     * 全量をメモリへ載せる readBytes() と違い、読みながら数えるため、
     * 確認後にファイルが大きくなっていても上限を超えた分は読まない。
     */
    private fun readSaveCapped(file: java.io.File, cap: Int): ByteArray? = runCatching {
        file.inputStream().use { input ->
            val buf = java.io.ByteArrayOutputStream()
            val chunk = ByteArray(64 * 1024)
            var total = 0
            var tooBig = false
            while (true) {
                val n = input.read(chunk)
                if (n <= 0) break
                total += n
                if (total > cap) { tooBig = true; break }
                buf.write(chunk, 0, n)
            }
            if (tooBig) null else buf.toByteArray()
        }
    }.getOrNull()

    private fun buildScreen(s: Sav3Save, gameTitle: String) {
        container.removeAllViews()
        boxList = null
        boxButton = null
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(pad, pad, pad, pad)
        }
        if (gameTitle.isNotEmpty()) {
            root.addView(TextView(this).apply {
                text = gameTitle
                textSize = 16f
            })
        }
        // ヘッダー: トレーナー名・TID・SID（SID も伏せずに表示する）・セーブの言語
        // トレーナー情報のあるセクション0のチェックサムが合わない場合は、
        // 個体側（monText の checksumValid）と同じく値を出さず確認できない旨だけを出す
        if (!s.trainerChecksumOk) {
            root.addView(TextView(this).apply {
                text = getString(R.string.poke_viewer_unverified)
                textSize = 15f
                setPadding(0, pad / 2, 0, 0)
            })
        } else {
            root.addView(TextView(this).apply {
                text = getString(R.string.poke_viewer_trainer, s.trainer.name)
                textSize = 15f
                setPadding(0, pad / 2, 0, 0)
            })
            root.addView(TextView(this).apply {
                text = String.format(
                    Locale.US, getString(R.string.poke_viewer_ids), s.trainer.tid, s.trainer.sid,
                )
                textSize = 15f
            })
            root.addView(TextView(this).apply {
                text = getString(
                    if (s.trainer.isJapanese) R.string.poke_viewer_lang_jp
                    else R.string.poke_viewer_lang_overseas
                )
                textSize = 13f
            })
        }

        // 手持ち
        root.addView(sectionHeader(getString(R.string.poke_viewer_party)))
        val party = PokeSaveRows.partyTexts(s, labels())
        if (party.isEmpty()) {
            root.addView(bodyText(getString(R.string.poke_viewer_empty_party)))
        } else {
            for (t in party) root.addView(bodyText(t))
        }

        // ボックス（1〜14 を選ぶ）
        root.addView(sectionHeader(getString(R.string.poke_viewer_boxes)))
        val btn = Button(this).apply {
            setOnClickListener { pickBox() }
        }
        boxButton = btn
        root.addView(btn)
        val list = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        boxList = list
        root.addView(list)
        refreshBox()

        container.addView(
            ScrollView(this).apply { addView(root) },
            ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT),
        )
    }

    private fun sectionHeader(text: String) = TextView(this).apply {
        this.text = text
        textSize = 16f
        setPadding(0, pad, 0, pad / 2)
    }

    private fun bodyText(text: String) = TextView(this).apply {
        this.text = text
        textSize = 14f
        setPadding(0, pad / 2, 0, pad / 2)
    }

    private fun refreshBox() {
        val s = save ?: return
        boxButton?.text = getString(R.string.poke_viewer_box, selectedBox + 1)
        val list = boxList ?: return
        list.removeAllViews()
        val rows = PokeSaveRows.boxTexts(s, selectedBox, labels())
        if (rows.isEmpty()) {
            list.addView(bodyText(getString(R.string.poke_viewer_empty_box)))
        } else {
            for (t in rows) list.addView(bodyText(t))
        }
    }

    private fun pickBox() {
        val names = (1..14).map { getString(R.string.poke_viewer_box, it) }
        val adapter = ArrayAdapter(this, android.R.layout.simple_list_item_single_choice, names)
        PadDialog(this)
            .setTitle(R.string.poke_viewer_boxes)
            .setSingleChoiceItems(adapter, selectedBox) { d, which ->
                d.dismiss()
                if (which != selectedBox) {
                    selectedBox = which
                    refreshBox()
                }
            }
            .setNegativeButton(android.R.string.cancel, null)
            .show()
    }

    companion object {
        /** セーブのポケモン表示を開く（「ポケモン」ハブからの入口） */
        fun start(context: Context) {
            context.startActivity(Intent(context, PokeSaveViewerActivity::class.java))
        }
    }
}
