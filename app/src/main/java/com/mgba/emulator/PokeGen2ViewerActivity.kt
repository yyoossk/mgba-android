package com.mgba.emulator

import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.view.KeyEvent
import android.view.ViewGroup
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import androidx.appcompat.app.AppCompatActivity
import java.util.Locale
import java.util.concurrent.Executors

/**
 * 第2世代セーブ DV ビューア（FEATURE 7）。読み取り専用で、セーブへは一切書かない。
 *
 * 今のゲームの .sav を [RomStore.saveFile] で読み、基盤の [Gen2SaveParser] で
 * 解析して、手持ちとボックスの種族・DV（HP は導出）・色違い・めざめるパワーを
 * 一覧する。レイアウト変種は実行中ゲームのコード（[RomStore.gameCodeOf]）から
 * [PokeGen2ViewLogic.variantForGameCode] で決める（US: AAUE/AAXE/BYTE、
 * JP: AAUJ/AAXJ/BXTJ）。対応外のゲームでは開かず、その旨を表示する。
 * 日本語版セーブはトレーナーと手持ちのみ（ボックスは未対応の注記を出す）。
 * 解析できない場合は、その旨をそのまま文章で表示する。
 *
 * 性別は表示しない: 第2世代の性別には種族ごとの性別比表が必要で、検証済みの表が
 * 本ライブラリに無いため、推測で表示しない（[PokeGen2ViewLogic] の注記参照）。
 *
 * ゲームの指定は [start] の romName か、無ければ最後に遊んだゲームを使う。
 * 入口は [start] のみ。ゲーム中メニューへの組み込みは「ポケモン」ハブ側が行う。
 */
class PokeGen2ViewerActivity : AppCompatActivity() {

    override fun dispatchKeyEvent(event: KeyEvent): Boolean = super.dispatchKeyEvent(MenuKeys.translated(this, event))

    private val io = Executors.newSingleThreadExecutor()

    override fun onDestroy() {
        io.shutdownNow()
        super.onDestroy()
    }

    private fun japanese(): Boolean = Locale.getDefault().language == "ja"

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        OledBlack.apply(this)
        setContentView(R.layout.activity_settings)
        val toolbar = findViewById<com.google.android.material.appbar.MaterialToolbar>(R.id.toolbar)
        setSupportActionBar(toolbar)
        supportActionBar?.setDisplayHomeAsUpEnabled(true)
        toolbar.setNavigationOnClickListener { finish() }
        title = getString(R.string.poke_gen2_title)

        val ctx = this
        val d = resources.displayMetrics.density
        val pad = (16 * d).toInt()
        val dp: (Int) -> Int = { v -> (v * d).toInt() }

        val root = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(pad, pad / 2, pad, pad)
        }
        val status = TextView(ctx).apply { text = getString(R.string.poke_gen2_loading) }
        root.addView(status)
        val container = findViewById<ViewGroup>(R.id.container)
        container.addView(
            ScrollView(ctx).apply { addView(root) },
            ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT),
        )

        val store = RomStore(this)
        val romName = intent.getStringExtra(EXTRA_ROM)?.takeIf { it.isNotEmpty() }
            ?: store.listRoms().firstOrNull { store.lastPlayed(it.name) > 0L }?.name
        if (romName == null) {
            status.text = getString(R.string.poke_gen2_no_game)
            return
        }
        val saveFile = store.saveFile(romName)
        if (!saveFile.exists() || saveFile.length() == 0L) {
            status.text = getString(R.string.poke_gen2_no_save)
            return
        }
        // 変種は実行中ゲームのコードから決める（対応外なら開かない）
        val variant = PokeGen2ViewLogic.variantForGameCode(store.gameCodeOf(romName))
        if (variant == null) {
            status.text = getString(R.string.poke_gen2_unsupported_game)
            return
        }

        // パーサが使う先頭の本体は最大で JP クリスタルの 64KiB（他変種は 32KiB）＋RTC 尾 48B。
        // 上限はその最大に合わせるため、上限以下のファイルに対するパーサの判定
        // （US 変種での 64KiB の日本語版拒否を含む）は従来どおり変わらない。
        // 上限を超えるファイルは上限つき読みで null にし、既存の「セーブが無い」表示に落とす
        val maxBytes = Gen2SaveParser.JP_CRYSTAL_SIZE + 48
        io.execute {
            val bytes = readSaveCapped(saveFile, maxBytes)
            val result = bytes?.let { PokeGen2ViewLogic.parseForVariant(it, variant) }
            runOnUiThread {
                if (isFinishing || isDestroyed) return@runOnUiThread
                when (result) {
                    null -> status.text = getString(R.string.poke_gen2_no_save)
                    is Gen2SaveResult.JapaneseRefused -> status.text =
                        getString(R.string.poke_gen2_refused, result.reason)
                    is Gen2SaveResult.Invalid -> status.text =
                        getString(R.string.poke_gen2_invalid, result.reason)
                    is Gen2SaveResult.Success -> {
                        status.text = ""
                        showSave(root, result.save, dp)
                    }
                }
            }
        }
    }

    /**
     * .sav を上限つきで読む（上限を超えたら null）。
     * 全量をメモリへ載せる readBytes() と違い、読みながら数えるため、
     * 異常に大きいファイルでも上限を超えた分は読まない。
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

    private fun showSave(root: LinearLayout, save: Gen2Save, dp: (Int) -> Int) {
        // 種族名はセーブの言語で出す（JP セーブ→日本語名、US セーブ→英語名）
        val jp = save.variant.japanese || japanese()
        fun heading(res: Int, vararg args: Any) = TextView(this).apply {
            text = getString(res, *args)
            textSize = 17f
            setPadding(0, dp(12), 0, dp(2))
        }
        fun monView(row: PokeGen2ViewLogic.MonRow) = TextView(this).apply {
            val name = PokeData.speciesNameByNational(row.species, jp)
            val title = if (row.nickname.isNotEmpty() && row.nickname != name) {
                getString(R.string.poke_gen2_mon_named, row.species, name, row.nickname, row.level)
            } else {
                getString(R.string.poke_gen2_mon, row.species, name, row.level)
            }
            val lines = ArrayList<String>()
            lines.add(title)
            lines.add(
                getString(
                    R.string.poke_gen2_dvs, row.hpDv, row.atkDv, row.defDv, row.speDv, row.spcDv,
                ),
            )
            lines.add(
                getString(
                    R.string.poke_gen2_hp,
                    if (jp) row.hiddenPower.typeNameJp else row.hiddenPower.typeNameEn,
                    row.hiddenPower.power,
                ),
            )
            if (row.shiny) lines.add(getString(R.string.poke_gen2_shiny))
            text = lines.joinToString("\n")
            setPadding(0, dp(3), 0, dp(3))
        }

        root.addView(TextView(this).apply {
            text = getString(
                R.string.poke_gen2_player, save.playerName, save.playerId,
                getString(
                    if (save.version == Gen2Version.CRYSTAL) R.string.poke_gen2_version_crystal
                    else R.string.poke_gen2_version_gs,
                ),
            )
        })
        root.addView(heading(R.string.poke_gen2_party))
        val party = PokeGen2ViewLogic.partyRows(save)
        if (party.isEmpty()) root.addView(TextView(this).apply { text = getString(R.string.poke_gen2_empty) })
        party.forEach { root.addView(monView(it)) }
        if (!save.boxesSupported) {
            root.addView(TextView(this).apply {
                text = getString(R.string.poke_gen2_boxes_unsupported_jp)
                setPadding(0, dp(12), 0, 0)
            })
        }
        val boxes = if (save.boxesSupported) PokeGen2ViewLogic.boxRows(save) else emptyList()
        boxes.forEachIndexed { idx, box ->
            root.addView(heading(R.string.poke_gen2_box, idx + 1, box.size))
            if (box.isEmpty()) {
                root.addView(TextView(this).apply { text = getString(R.string.poke_gen2_empty) })
            } else {
                box.forEach { root.addView(monView(it)) }
            }
        }
        root.addView(TextView(this).apply {
            text = getString(R.string.poke_gen2_no_gender_note)
            setPadding(0, dp(12), 0, 0)
        })
    }

    companion object {
        private const val EXTRA_ROM = "romName"

        /** DV ビューアを開く（今のゲームは最後に遊んだゲームから決める）。 */
        fun start(context: Context) {
            context.startActivity(Intent(context, PokeGen2ViewerActivity::class.java))
        }

        /** DV ビューアをゲームを指定して開く（ハブが romName を渡せる場合）。 */
        fun start(context: Context, romName: String) {
            context.startActivity(
                Intent(context, PokeGen2ViewerActivity::class.java).putExtra(EXTRA_ROM, romName),
            )
        }
    }
}
