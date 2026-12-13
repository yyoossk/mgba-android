package com.mgba.emulator

import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.view.KeyEvent
import android.view.ViewGroup
import android.widget.Button
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import androidx.appcompat.app.AppCompatActivity
import java.util.Locale

/**
 * 動いている第 1 世代ゲームの同定（3 画面共通）。
 * GB の ROM ヘッダーは CPU アドレス 0x0000 から読める（メモリビューアが
 * GB アドレスをそのまま [NativeLib.readMemory] に渡すのと同じ方式）。
 * 第 1 世代でなければ [Gen1Detection.NotGen1]。
 */
object Gen1Live {

    /**
     * 起動時に CRC32 まで使って同定した結果（EmulatorActivity が設定する）。
     * 実行中ヘッダーだけでは言語が確定できない PAL 版などで、ハブ（起動時判定）と
     * 各画面（実行時判定）の同定が食い違わないようにするための控え。
     * 使うのは「実行時判定が OVERSEAS_UNKNOWN で、題名・宛先・チェックサムが
     * 完全一致する場合」だけ（別 ROM の控えを誤用しないための照合）。
     */
    @Volatile
    private var bootDetection: Gen1Detection? = null

    fun rememberBootDetection(det: Gen1Detection) {
        bootDetection = det
    }

    fun detectRunning(): Gen1Detection {
        val live = PokeGen1Detect.detect(NativeLib.readMemory(0L, PokeGen1Detect.MIN_HEADER_SIZE))
        val boot = bootDetection
        if (live is Gen1Detection.Identified &&
            live.region == Gen1Region.OVERSEAS_UNKNOWN &&
            boot is Gen1Detection.Identified &&
            boot.region != Gen1Region.OVERSEAS_UNKNOWN &&
            boot.title == live.title &&
            boot.destinationCode == live.destinationCode &&
            boot.globalChecksum == live.globalChecksum
        ) {
            return boot
        }
        return live
    }

    /**
     * WRAM（0xC000–0xDFFF）を読んで、GB アドレス空間の添字で引ける
     * スナップショット（0x10000 バイト）にして返す。読めなければ null。
     * 第 1 世代のレイアウトは全てこの範囲内にある。
     */
    fun readRamSnapshot(): ByteArray? {
        val wram = NativeLib.readMemory(0xC000L, 0x2000) ?: return null
        if (wram.size < 0x2000) return null
        val ram = ByteArray(0x10000)
        System.arraycopy(wram, 0, ram, 0xC000, 0x2000)
        return ram
    }
}

/**
 * 第 1 世代ビューア（FEATURE 2）。読み取り専用で、メモリへは一切書かない。
 *
 * 動いているゲームを [PokeGen1Detect] で同定し、その版で出典のある部分
 * （かばん／手持ち／ボックス一覧／ボックス個数。同定結果の viewerParts）
 * だけをライブ RAM から読んで表示する。解析が Failure/Unsupported の部分は
 * その旨を文章で出すだけで、推測の行は出さない。
 *
 * アイテム名・わざ名の検証済みの表は本アプリに無いため ID を 16 進で出す。
 * 種族名は内部インデックス番号を [PokeGen1SpeciesTable] で全国番号に直してから
 * [PokeData] の名前を引く（内部番号のまま全国表を引くと別種族の名前になる）。
 *
 * 入口は [start] のみ。ゲーム中メニューへの組み込みは「ポケモン」ハブ側が行う。
 */
class PokeGen1ViewerActivity : AppCompatActivity() {

    override fun dispatchKeyEvent(event: KeyEvent): Boolean = super.dispatchKeyEvent(MenuKeys.translated(this, event))

    private var detection: Gen1Detection.Identified? = null
    private var content: LinearLayout? = null

    private fun japanese(): Boolean = Locale.getDefault().language == "ja"

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        OledBlack.apply(this)
        setContentView(R.layout.activity_settings)
        val toolbar = findViewById<com.google.android.material.appbar.MaterialToolbar>(R.id.toolbar)
        setSupportActionBar(toolbar)
        supportActionBar?.setDisplayHomeAsUpEnabled(true)
        toolbar.setNavigationOnClickListener { finish() }
        title = getString(R.string.poke_gen1view_title)

        val ctx = this
        val d = resources.displayMetrics.density
        val pad = (16 * d).toInt()
        val root = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(pad, pad / 2, pad, pad)
        }
        content = root
        root.addView(Button(ctx).apply {
            setText(R.string.poke_gen1view_refresh)
            setOnClickListener { refresh() }
        })
        val container = findViewById<ViewGroup>(R.id.container)
        container.addView(
            ScrollView(ctx).apply { addView(root) },
            ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)
        )

        detection = Gen1Live.detectRunning() as? Gen1Detection.Identified
        refresh()
    }

    private fun refresh() {
        val root = content ?: return
        // 先頭の更新ボタンだけ残して作り直す
        while (root.childCount > 1) root.removeViewAt(1)
        val det = detection
        if (det == null || det.layoutId == null) {
            root.addView(TextView(this).apply { setText(R.string.poke_gen1view_not_gen1) })
            return
        }
        val ram = Gen1Live.readRamSnapshot()
        if (ram == null) {
            root.addView(TextView(this).apply { setText(R.string.poke_gen1view_no_data) })
            return
        }
        val snap = PokeGen1ViewLogic.buildViewerSnapshot(ram, det)
        val d = resources.displayMetrics.density
        fun heading(res: Int) = TextView(this).apply {
            setText(res)
            textSize = 17f
            setPadding(0, (12 * d).toInt(), 0, (2 * d).toInt())
        }
        fun line(text: String) = TextView(this).apply {
            this.text = text
            setPadding(0, (2 * d).toInt(), 0, (2 * d).toInt())
        }
        fun <T> showResult(result: Gen1RamResult<T>, render: (T) -> Unit) {
            when (result) {
                is Gen1RamResult.Success -> render(result.value)
                is Gen1RamResult.Failure ->
                    root.addView(line(getString(R.string.poke_gen1view_failed, result.reason)))
                is Gen1RamResult.Unsupported ->
                    root.addView(line(getString(R.string.poke_gen1view_unsupported, result.what)))
            }
        }

        snap.bag?.let { bag ->
            root.addView(heading(R.string.poke_gen1view_bag))
            showResult(bag) { items ->
                if (items.isEmpty()) {
                    root.addView(line(getString(R.string.poke_gen1view_empty)))
                } else {
                    for (item in items) {
                        root.addView(
                            line(
                                getString(
                                    R.string.poke_gen1view_item_qty,
                                    "%02X".format(item.itemId), item.quantity
                                )
                            )
                        )
                    }
                }
            }
        }
        snap.party?.let { party ->
            root.addView(heading(R.string.poke_gen1view_party))
            showResult(party) { mons ->
                if (mons.isEmpty()) {
                    root.addView(line(getString(R.string.poke_gen1view_empty)))
                } else {
                    for (mon in mons) {
                        root.addView(line(speciesLine(mon.species)))
                        val moves = mon.moves.filter { it != 0 }
                        root.addView(
                            line(
                                if (moves.isEmpty()) getString(R.string.poke_gen1view_moves_none)
                                else getString(
                                    R.string.poke_gen1view_moves,
                                    moves.joinToString(" ") { "%02X".format(it) }
                                )
                            )
                        )
                    }
                }
            }
        }
        snap.boxList?.let { box ->
            root.addView(heading(R.string.poke_gen1view_box_heading))
            showResult(box) { species ->
                root.addView(line(getString(R.string.poke_gen1view_box_count, species.size)))
                if (species.isEmpty()) {
                    root.addView(line(getString(R.string.poke_gen1view_empty)))
                } else {
                    for (s in species) root.addView(line(speciesLine(s)))
                }
            }
        }
        snap.boxCount?.let { boxCount ->
            root.addView(heading(R.string.poke_gen1view_box_heading))
            showResult(boxCount) { count ->
                root.addView(line(getString(R.string.poke_gen1view_box_count, count)))
            }
        }
    }

    /** 種族バイト → 表示行。実在する種族なら全国番号＋名前、無ければ 16 進のみ */
    private fun speciesLine(speciesByte: Int): String {
        val national = PokeGen1SpeciesTable.toNational(speciesByte)
        return if (national > 0) {
            getString(
                R.string.poke_gen1view_species,
                national, PokeData.speciesNameByNational(national, japanese())
            )
        } else {
            getString(R.string.poke_gen1view_species_unknown, "%02X".format(speciesByte))
        }
    }

    companion object {
        /** ビューアを開く（「ポケモン」ハブからの入口） */
        fun start(context: Context) {
            context.startActivity(Intent(context, PokeGen1ViewerActivity::class.java))
        }
    }
}
