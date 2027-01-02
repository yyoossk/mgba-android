package com.mgba.emulator

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.View
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.RadioButton
import android.widget.RadioGroup
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.appcompat.widget.SwitchCompat
import androidx.core.content.ContextCompat
import com.google.android.material.button.MaterialButton

/**
 * QR コードで共有する中身の受け渡し（表示画面への受け渡し）。
 * コードの文字列は枚数が多いと Intent に載せきれないため、画面間の受け渡しは
 * この控え経由にする（QrScanCamera と同じ考え方）。
 */
object QrShareShow {
    private var pending: List<String>? = null

    @Synchronized
    fun open(activity: AppCompatActivity, codes: List<String>) {
        pending = codes
        activity.startActivity(Intent(activity, QrShareShowActivity::class.java))
    }

    @Synchronized
    internal fun take(): List<String>? {
        val v = pending
        pending = null
        return v
    }
}

/**
 * 「QRコードで共有」のページ（設定の同期先一覧、NAS の下から開く）。
 * 同期先の設定と同じ全画面の形で、対象（1 本か全ゲームか）と共有する項目
 * （セーブ・チート・設定）を選び、「QRコードを表示」と「QRコードを読み取る」
 * の 2 つを行う。カメラの許可は初回起動時の一括確認には足さず、
 * 「QRコードを読み取る」を押した時点で（無ければ）求める。
 */
class QrShareActivity : AppCompatActivity() {

    private var games: List<String> = emptyList()
    private var selectedGame: String? = null
    private lateinit var radioPick: RadioButton
    private lateinit var gameButton: MaterialButton
    private lateinit var switchSaves: SwitchCompat
    private lateinit var switchCheats: SwitchCompat
    private lateinit var switchSettings: SwitchCompat

    /** 読み取り中の組み立て（読み取り画面からの呼び出しで進む） */
    private val assembler = QrShare.Assembler()

    private val cameraPermission = registerForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        if (granted) startScan()
        else Toast.makeText(this, R.string.qrscan_denied, Toast.LENGTH_LONG).show()
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        OledBlack.apply(this)
        setContentView(R.layout.activity_settings)
        val toolbar = findViewById<com.google.android.material.appbar.MaterialToolbar>(R.id.toolbar)
        setSupportActionBar(toolbar)
        supportActionBar?.setDisplayHomeAsUpEnabled(true)
        toolbar.setNavigationOnClickListener { finish() }
        setTitle(R.string.qrshare_title)

        games = RomStore(this).listRoms().map { it.name }
        selectedGame = games.firstOrNull()

        val d = resources.displayMetrics.density
        fun dp(v: Int) = (v * d).toInt()
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(16), dp(12), dp(16), dp(24))
        }

        root.addView(sectionLabel(getString(R.string.qrshare_target_title), dp(0)))
        val group = RadioGroup(this).apply { orientation = RadioGroup.VERTICAL }
        radioPick = RadioButton(this).apply {
            id = View.generateViewId()
            setText(R.string.qrshare_target_pick)
            textSize = 16f
        }
        val radioAll = RadioButton(this).apply {
            id = View.generateViewId()
            setText(R.string.qrshare_target_all)
            textSize = 16f
        }
        group.addView(radioPick)
        group.addView(radioAll)
        group.check(radioPick.id)
        root.addView(group)
        gameButton = MaterialButton(this).apply {
            isAllCaps = false
            setOnClickListener { pickGame() }
        }
        root.addView(gameButton, LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT
        ).apply { topMargin = dp(4) })
        group.setOnCheckedChangeListener { _, _ -> updateGameButton() }

        root.addView(sectionLabel(getString(R.string.sync_items_title), dp(20)))
        switchSaves = itemSwitch(getString(R.string.sync_cat_saves), true)
        switchCheats = itemSwitch(getString(R.string.sync_cat_cheats), false)
        switchSettings = itemSwitch(getString(R.string.sync_cat_settings), false)
        root.addView(switchSaves)
        root.addView(switchCheats)
        root.addView(switchSettings)

        val showButton = MaterialButton(this).apply {
            setText(R.string.qrshare_show)
            isAllCaps = false
            setOnClickListener { buildAndShow() }
        }
        root.addView(showButton, LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT
        ).apply { topMargin = dp(28) })
        val scanButton = MaterialButton(this).apply {
            setText(R.string.qrshare_scan)
            isAllCaps = false
            setOnClickListener { onScanTapped() }
        }
        root.addView(scanButton, LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT
        ).apply { topMargin = dp(12) })

        val scroll = ScrollView(this).apply { addView(root) }
        findViewById<android.view.ViewGroup>(R.id.container).addView(scroll)
        updateGameButton()
    }

    private fun sectionLabel(text: String, topMargin: Int): TextView = TextView(this).apply {
        this.text = text
        textSize = 13f
        setPadding(0, topMargin, 0, (6 * resources.displayMetrics.density).toInt())
    }

    private fun itemSwitch(text: String, checked: Boolean): SwitchCompat = SwitchCompat(this).apply {
        this.text = text
        textSize = 16f
        isChecked = checked
        setPadding(0, (6 * resources.displayMetrics.density).toInt(), 0, (6 * resources.displayMetrics.density).toInt())
    }

    private fun updateGameButton() {
        val picking = radioPick.isChecked
        gameButton.visibility = if (picking) View.VISIBLE else View.GONE
        if (picking) {
            gameButton.text = selectedGame ?: getString(R.string.qrshare_game_none)
        }
    }

    private fun pickGame() {
        if (games.isEmpty()) {
            Toast.makeText(this, R.string.qrshare_no_games, Toast.LENGTH_LONG).show()
            return
        }
        PadDialog(this)
            .setTitle(R.string.qrshare_target_pick)
            .setItems(games.toTypedArray()) { _, which ->
                selectedGame = games[which]
                updateGameButton()
            }
            .show()
    }

    private fun categories(): Set<String> {
        val out = LinkedHashSet<String>()
        if (switchSaves.isChecked) out += SyncState.FOLDER_SAVES
        if (switchCheats.isChecked) out += SyncExtra.FOLDER_CHEATS
        if (switchSettings.isChecked) out += SyncState.FOLDER_SETTINGS
        return out
    }

    /** 表示側：中身を集めて QR の列を作り、表示画面へ渡す（裏で実行） */
    private fun buildAndShow() {
        val cats = categories()
        val target = if (radioPick.isChecked) selectedGame else null
        if (radioPick.isChecked && target == null) {
            Toast.makeText(this, R.string.qrshare_no_games, Toast.LENGTH_LONG).show()
            return
        }
        if (cats.isEmpty()) {
            Toast.makeText(this, R.string.qrshare_empty, Toast.LENGTH_LONG).show()
            return
        }
        Toast.makeText(this, R.string.qrshare_building, Toast.LENGTH_SHORT).show()
        val app = applicationContext
        Thread {
            val codes = runCatching { QrShare.encode(QrShare.collect(app, target, cats)) }.getOrDefault(emptyList())
            runOnUiThread {
                if (isFinishing) return@runOnUiThread
                if (codes.isEmpty()) {
                    Toast.makeText(this, R.string.qrshare_empty, Toast.LENGTH_LONG).show()
                } else {
                    QrShareShow.open(this, codes)
                }
            }
        }.apply { isDaemon = true }.start()
    }

    /** 読み取り側：カメラの許可が無ければ、このボタンを押した時点で求める */
    private fun onScanTapped() {
        if (ContextCompat.checkSelfPermission(this, Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED) {
            startScan()
        } else {
            cameraPermission.launch(Manifest.permission.CAMERA)
        }
    }

    private fun startScan() {
        assembler.reset()
        QrScanMulti.start(
            this,
            onCode = { text -> onScannedCode(text) },
            status = {
                if (assembler.active) getString(R.string.qrshare_scan_progress, assembler.received, assembler.expected)
                else getString(R.string.qrshare_scan_waiting)
            },
            onClosed = { }
        )
    }

    /** 読めたコード 1 枚分。true を返すと読み取り画面が閉じる（完了・検証失敗のとき） */
    private fun onScannedCode(text: String): Boolean {
        if (!QrShare.isShareCode(text)) return false
        if (!assembler.add(text)) return false
        if (!assembler.isComplete()) return false
        // assemble 内のメモリ不足（OutOfMemoryError）も検証失敗として扱い、
        // この読み取りスレッドで未捕捉のままプロセスを落とさない
        val entries = runCatching { assembler.assemble() }.getOrNull()
        assembler.reset()
        if (entries == null) {
            PadDialog(this)
                .setTitle(R.string.qrshare_title)
                .setMessage(R.string.qrshare_verify_failed)
                .setPositiveButton(android.R.string.ok, null)
                .show()
            return true
        }
        val app = applicationContext
        Thread {
            val done = runCatching { QrShare.importEntries(app, entries) }.getOrDefault(0)
            runOnUiThread {
                if (isFinishing) return@runOnUiThread
                Toast.makeText(this, getString(R.string.qrshare_imported, done), Toast.LENGTH_LONG).show()
            }
        }.apply { isDaemon = true }.start()
        return true
    }
}

/**
 * QR コードの表示画面。まず全枚数を示し、開始ボタンで表示を始める。
 * 表示中は一定間隔で次の枚へ自動で切り替わり、最後の次は最初へ戻る。
 * 画像を押すと止まる／再開する。
 */
class QrShareShowActivity : AppCompatActivity() {
    private var codes: List<String> = emptyList()
    private var index = 0
    private var playing = false
    private val handler = Handler(Looper.getMainLooper())
    private lateinit var image: ImageView
    private lateinit var countText: TextView
    private lateinit var actionButton: MaterialButton

    private val tick = object : Runnable {
        override fun run() {
            if (!playing || codes.isEmpty()) return
            index = (index + 1) % codes.size
            render()
            handler.postDelayed(this, ADVANCE_MS)
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        OledBlack.apply(this)
        setContentView(R.layout.activity_settings)
        val toolbar = findViewById<com.google.android.material.appbar.MaterialToolbar>(R.id.toolbar)
        setSupportActionBar(toolbar)
        supportActionBar?.setDisplayHomeAsUpEnabled(true)
        toolbar.setNavigationOnClickListener { finish() }
        setTitle(R.string.qrshare_title)
        window.addFlags(android.view.WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)

        codes = QrShareShow.take().orEmpty()
        if (codes.isEmpty()) {
            finish()
            return
        }
        val d = resources.displayMetrics.density
        fun dp(v: Int) = (v * d).toInt()
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(16), dp(16), dp(16), dp(24))
        }
        countText = TextView(this).apply { textSize = 16f }
        root.addView(countText)
        val size = (resources.displayMetrics.widthPixels - dp(32)).coerceAtMost(dp(420))
        image = ImageView(this).apply {
            visibility = View.GONE
            setOnClickListener {
                if (playing) stop() else start()
            }
        }
        root.addView(image, LinearLayout.LayoutParams(size, size).apply {
            gravity = android.view.Gravity.CENTER_HORIZONTAL
            topMargin = dp(16)
        })
        actionButton = MaterialButton(this).apply {
            setText(R.string.qrshare_start)
            isAllCaps = false
            setOnClickListener { if (playing) stop() else start() }
        }
        root.addView(actionButton, LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT
        ).apply { topMargin = dp(20) })
        findViewById<android.view.ViewGroup>(R.id.container).addView(root)
        countText.text = getString(R.string.qrshare_show_count, codes.size)
    }

    private fun start() {
        if (codes.isEmpty()) return
        playing = true
        image.visibility = View.VISIBLE
        actionButton.setText(R.string.qrshare_pause)
        render()
        handler.removeCallbacks(tick)
        if (codes.size > 1) handler.postDelayed(tick, ADVANCE_MS)
    }

    private fun stop() {
        playing = false
        handler.removeCallbacks(tick)
        actionButton.setText(R.string.qrshare_start)
    }

    private fun render() {
        val size = image.layoutParams.width
        image.setImageBitmap(QrCode.bitmap(codes[index], size))
        countText.text = getString(R.string.qrshare_show_progress, index + 1, codes.size)
    }

    override fun onPause() {
        // 画面を離れている間は切り替えを止める（戻ったら再開する）
        handler.removeCallbacks(tick)
        super.onPause()
    }

    override fun onResume() {
        super.onResume()
        if (playing && codes.size > 1) handler.postDelayed(tick, ADVANCE_MS)
    }

    override fun onDestroy() {
        handler.removeCallbacks(tick)
        super.onDestroy()
    }

    private companion object {
        const val ADVANCE_MS = 2500L
    }
}
