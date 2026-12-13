package com.mgba.emulator

import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.KeyEvent
import android.view.ViewGroup
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import androidx.appcompat.app.AppCompatActivity

/**
 * ポケモン第3世代のライブ表示（手持ち＋相手）の対応表と画面。
 *
 * 動いているゲームを GBA ROM ヘッダー（0x080000AC のゲームコード4文字）を
 * エミュレータのメモリから読んで特定し、対応表 [PokeLiveTable] にある
 * 日・米版だけについて、固定アドレスの手持ち／相手先頭から 600 バイト
 * （100 バイト × 6 匹の手持ち形式）を約 500ms ごとに読み直して表示する。
 * 対応表に無い版（欧州言語版など）は「未対応」と出すだけでメモリは読まない。
 * ほかの版のアドレスへフォールバックすることは絶対にしない。読み取り専用で、
 * メモリへは一切書かない。
 *
 * アドレスの出典（各行とも公開資料2件以上で一致を確認済み。詳細は
 * 調査記録 feature8-addresses.md）:
 * - MKDasher/PokemonBizhawkLua `pkmgen3/GameSettings.lua` の pstats/estats 配列
 * - yling/yPokeStats `data/gamesdata.lua` 第3世代の表
 * - エメラルド日版の相手アドレスは上記 Lua と ProjectPokemon の手順が
 *   0x020243E8 で一致（yPokeStats の 0x020242E8 は誤記として不採用）
 * - Bulbapedia「Pokémon data structure (Generation III)」の Data location 表
 * 注意: ファイアレッド／リーフグリーン日版は v1.0/v1.1 で EWRAM 配置が
 * 変わらないか公開資料では未確認（IWRAM 側ポインタが版で違うことは flag3 の
 * 記事で確認済み）。表には含めるが、実機確認は版ごとに必要。
 */

/** 対応表（Android 非依存の純粋データ。ホストテスト対象） */
object PokeLiveTable {

    /**
     * 対応する 1 版ぶん。
     * @param gameCode ヘッダー 0xAC のゲームコード（4 文字目が言語：J=日本、E=米国）
     * @param partyAddress 手持ち先頭（gPlayerParty）のアドレス
     * @param enemyAddress 相手先頭（gEnemyParty）のアドレス。先頭スロットが今の相手
     */
    data class Entry(
        val gameCode: String,
        val title: String,
        val region: String,
        val partyAddress: Long,
        val enemyAddress: Long,
    ) {
        /** 日本語版かどうか（名前の言語の切り替えに使う） */
        val isJapanese: Boolean get() = region == "JP"
    }

    /** 1 陣営ぶんの読み取りサイズ（100 バイト × 6 匹） */
    const val TEAM_BYTES = Gen3PokemonCodec.PARTY_SIZE * 6

    /** GBA ROM ヘッダーのゲームコード（0xAC）のメモリアドレス（ROM 先頭 0x08000000 + 0xAC） */
    const val HEADER_GAME_CODE_ADDRESS = 0x080000ACL

    val ENTRIES: List<Entry> = listOf(
        // ルビー／サファイア（IWRAM。日・米でアドレスが違う）
        Entry("AXVJ", "Ruby", "JP", 0x03004290L, 0x030044F0L),
        Entry("AXVE", "Ruby", "US", 0x03004360L, 0x030045C0L),
        Entry("AXPJ", "Sapphire", "JP", 0x03004290L, 0x030044F0L),
        Entry("AXPE", "Sapphire", "US", 0x03004360L, 0x030045C0L),
        // エメラルド（EWRAM）
        Entry("BPEJ", "Emerald", "JP", 0x02024190L, 0x020243E8L),
        Entry("BPEE", "Emerald", "US", 0x020244ECL, 0x02024744L),
        // ファイアレッド／リーフグリーン（EWRAM）
        Entry("BPRJ", "FireRed", "JP", 0x020241E4L, 0x02023F8CL),
        Entry("BPRE", "FireRed", "US", 0x02024284L, 0x0202402CL),
        Entry("BPGJ", "LeafGreen", "JP", 0x020241E4L, 0x02023F8CL),
        Entry("BPGE", "LeafGreen", "US", 0x02024284L, 0x0202402CL),
    )

    private val byCode: Map<String, Entry> = ENTRIES.associateBy { it.gameCode }

    /**
     * ゲームコードから対応表を引く。表に無いコード（欧州言語版・ほかのソフト）は null。
     * ほかの版のアドレスへフォールバックすることは絶対にしない。
     */
    fun forGameCode(gameCode: String): Entry? = byCode[gameCode.trim().uppercase()]

    /** メモリから読んだヘッダー先頭バイト列（0xAC から4バイト）→ ゲームコード。長さ不足・非 ASCII は null */
    fun gameCodeFromHeaderBytes(bytes: ByteArray?): String? {
        if (bytes == null || bytes.size < 4) return null
        val code = String(bytes, 0, 4, Charsets.US_ASCII).trim { it <= ' '  }
        return code.takeIf { it.length == 4 && it.all { c -> c in 'A'..'Z' || c in '0'..'9' } }
    }

    /**
     * 600 バイトのチームバッファを6件に復号する（ホストテスト対象）。
     * 戻り値は常に6要素で、空きスロット（種族0）とチェックサム不一致は
     * そのまま [Gen3Pokemon] として返る（表示側で振り分ける）。
     * バッファが短い場合は null。
     */
    fun decodeTeam(buffer: ByteArray?): List<Gen3Pokemon>? {
        if (buffer == null || buffer.size < TEAM_BYTES) return null
        return (0 until 6).map { i ->
            Gen3PokemonCodec.decode(buffer, i * Gen3PokemonCodec.PARTY_SIZE, partyFormat = true)
        }
    }
}

/**
 * ライブ表示画面。開いた時点で動いているゲームを特定し、
 * 対応版のときだけ約 500ms ごとに手持ちと相手を読み直して表示する。
 * 入口は [start] のみ。読み取り専用。
 */
class PokeLiveViewerActivity : AppCompatActivity() {

    /** コントローラーの ◯・✕ を、設定に合わせて決定・キャンセルにする（他の画面と同じ） */
    override fun dispatchKeyEvent(event: KeyEvent): Boolean = super.dispatchKeyEvent(MenuKeys.translated(this, event))

    private val handler = Handler(Looper.getMainLooper())
    private var entry: PokeLiveTable.Entry? = null
    private var content: LinearLayout? = null
    private var polling = false
    /** 前回表示したときの読み取りバイト列。中身が変わっていないときは作り直さない */
    private var lastPartyBytes: ByteArray? = null
    private var lastEnemyBytes: ByteArray? = null
    private var lastShown = false

    private val poll = object : Runnable {
        override fun run() {
            if (!polling) return
            refresh()
            handler.postDelayed(this, POLL_MS)
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        OledBlack.apply(this) // 有機EL の本当の黒（他の画面と同じ・setContentView より前）
        setContentView(R.layout.activity_settings)
        val toolbar = findViewById<com.google.android.material.appbar.MaterialToolbar>(R.id.toolbar)
        setSupportActionBar(toolbar)
        supportActionBar?.setDisplayHomeAsUpEnabled(true)
        toolbar.setNavigationOnClickListener { finish() }
        title = getString(R.string.poke_live_title)

        val ctx = this
        val d = resources.displayMetrics.density
        val pad = (16 * d).toInt()
        val root = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(pad, pad / 2, pad, pad)
        }
        content = root
        val container = findViewById<ViewGroup>(R.id.container)
        container.addView(
            ScrollView(ctx).apply { addView(root) },
            ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)
        )

        // 動いているゲームを特定する。対応表に無ければ未対応の表示だけで、メモリは読まない。
        val code = PokeLiveTable.gameCodeFromHeaderBytes(
            NativeLib.readMemory(PokeLiveTable.HEADER_GAME_CODE_ADDRESS, 4)
        )
        entry = code?.let { PokeLiveTable.forGameCode(it) }
        if (entry == null) {
            root.addView(TextView(ctx).apply { setText(R.string.poke_live_unsupported) })
        }
    }

    override fun onResume() {
        super.onResume()
        if (entry != null && !polling) {
            polling = true
            handler.post(poll)
        }
    }

    override fun onPause() {
        polling = false
        handler.removeCallbacks(poll)
        super.onPause()
    }

    override fun onDestroy() {
        polling = false
        handler.removeCallbacksAndMessages(null)
        super.onDestroy()
    }

    /** 1 回ぶん読み直して表示を作り直す（最新の取得結果だけを出す） */
    private fun refresh() {
        val e = entry ?: return
        val root = content ?: return
        val jp = e.isJapanese
        val partyBytes = NativeLib.readMemory(e.partyAddress, PokeLiveTable.TEAM_BYTES)
        val enemyBytes = NativeLib.readMemory(e.enemyAddress, PokeLiveTable.TEAM_BYTES)
        // 前回と同じバイト列なら、復号も表示の作り直しもしない
        if (lastShown && partyBytes.contentEquals(lastPartyBytes) && enemyBytes.contentEquals(lastEnemyBytes)) return
        lastPartyBytes = partyBytes
        lastEnemyBytes = enemyBytes
        lastShown = true
        val party = PokeLiveTable.decodeTeam(partyBytes)
        val enemy = PokeLiveTable.decodeTeam(enemyBytes)
        root.removeAllViews()
        if (party == null && enemy == null) {
            root.addView(TextView(this).apply { setText(R.string.poke_live_waiting) })
            return
        }
        addSection(root, getString(R.string.poke_live_party), party, jp)
        addSection(root, getString(R.string.poke_live_enemy), enemy, jp)
    }

    private fun addSection(root: LinearLayout, heading: String, team: List<Gen3Pokemon>?, jp: Boolean) {
        val d = resources.displayMetrics.density
        root.addView(TextView(this).apply {
            text = heading
            textSize = 18f
            setPadding(0, (12 * d).toInt(), 0, (4 * d).toInt())
        })
        if (team == null) {
            root.addView(TextView(this).apply { setText(R.string.poke_live_waiting) })
            return
        }
        for (mon in team) {
            if (mon.speciesInternal == 0) continue // 空きスロットは出さない
            root.addView(TextView(this).apply { text = monLine(mon, jp) })
        }
    }

    /** 1 匹ぶんの表示。チェックサム不一致の記録は値を出さず「読み取り不可」とだけ出す */
    private fun monLine(mon: Gen3Pokemon, jp: Boolean): String {
        val name = mon.speciesName(jp)
        if (!mon.checksumValid) {
            return "$name " + getString(R.string.poke_live_unreadable)
        }
        val sb = StringBuilder()
        sb.append(name)
        if (mon.nickname.isNotEmpty() && mon.nickname != name) sb.append(" (").append(mon.nickname).append(")")
        mon.partyLevel?.let { sb.append("  Lv").append(it) }
        sb.append("  ").append(getString(R.string.poke_live_nature, PokeData.natureName(mon.nature, jp)))
        sb.append("\n").append(
            getString(
                R.string.poke_live_ivs,
                mon.ivs.hp, mon.ivs.atk, mon.ivs.def, mon.ivs.spe, mon.ivs.spa, mon.ivs.spd
            )
        )
        sb.append("  ").append(
            getString(R.string.poke_live_pid, (mon.pid.toLong() and 0xFFFFFFFFL).toString(16).uppercase().padStart(8, '0'))
        )
        when (mon.shinyKind()) {
            Gen3Formulas.ShinyKind.STAR -> sb.append("  ").append(getString(R.string.poke_live_shiny_star))
            Gen3Formulas.ShinyKind.SQUARE -> sb.append("  ").append(getString(R.string.poke_live_shiny_square))
            Gen3Formulas.ShinyKind.NONE -> {}
        }
        return sb.toString()
    }

    companion object {
        private const val POLL_MS = 500L

        /** ライブ表示画面を開く（「ポケモン」ハブからの入口） */
        fun start(context: Context) {
            context.startActivity(Intent(context, PokeLiveViewerActivity::class.java))
        }
    }
}
