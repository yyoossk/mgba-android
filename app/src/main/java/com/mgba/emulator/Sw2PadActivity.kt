package com.mgba.emulator

import android.bluetooth.BluetoothAdapter
import android.content.Intent
import android.os.Bundle
import android.view.KeyEvent
import android.view.ViewGroup
import android.widget.Button
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import com.google.android.material.button.MaterialButton

/**
 * Switch 2 コントローラーの接続画面（設定 → 入力 → Switch 2 コントローラー）。
 * このコントローラーは Android の設定ではペアリングできない（独自の Bluetooth LE プロトコルのため）。
 * コントローラー側の SYNC ボタンを長押しして広告を出させ、この画面で探してつなぐ。
 * 切れたあとのつなぎ直しにも毎回 SYNC が要る（コントローラー側の仕様で、画面の文面で知らせる）。
 */
class Sw2PadActivity : AppCompatActivity() {
    override fun dispatchKeyEvent(event: KeyEvent): Boolean = super.dispatchKeyEvent(MenuKeys.translated(this, event))

    private lateinit var root: LinearLayout
    private var density = 1f

    private val permissionLauncher = registerForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) {
        rebuild()
    }
    private val enableBtLauncher = registerForActivityResult(ActivityResultContracts.StartActivityForResult()) {
        rebuild()
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        OledBlack.apply(this)
        setContentView(R.layout.activity_settings)
        val toolbar = findViewById<com.google.android.material.appbar.MaterialToolbar>(R.id.toolbar)
        setSupportActionBar(toolbar)
        supportActionBar?.setDisplayHomeAsUpEnabled(true)
        toolbar.setNavigationOnClickListener { finish() }
        title = getString(R.string.sw2_title)
        density = resources.displayMetrics.density

        Sw2Pads.init(this)
        val container = findViewById<ViewGroup>(R.id.container)
        root = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        val scroll = ScrollView(this)
        scroll.addView(root)
        container.addView(scroll)
        Sw2Pads.uiListener = { rebuild() }
        rebuild()
    }

    override fun onDestroy() {
        if (Sw2Pads.uiListener != null) Sw2Pads.uiListener = null
        Sw2Pads.stopScan()
        super.onDestroy()
    }

    private fun dp(v: Int): Int = (v * density).toInt()

    private fun typeName(model: Sw2Model): String = getString(
        when (model) {
            Sw2Model.JOYCON_L -> R.string.sw2_type_joycon_l
            Sw2Model.JOYCON_R -> R.string.sw2_type_joycon_r
            Sw2Model.PRO -> R.string.sw2_type_pro
            Sw2Model.GAMECUBE -> R.string.sw2_type_gc
        }
    )

    private fun label(text: String, size: Float = 14f, bold: Boolean = false): TextView =
        TextView(this).apply {
            this.text = text
            textSize = size
            if (bold) setTypeface(typeface, android.graphics.Typeface.BOLD)
            setPadding(dp(16), dp(6), dp(16), dp(6))
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
            )
        }

    private fun actionButton(text: String, onClick: () -> Unit): MaterialButton =
        MaterialButton(this).apply {
            this.text = text
            maxLines = 2
            setOnClickListener { onClick() }
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { setMargins(dp(16), dp(4), dp(16), dp(4)) }
        }

    /** 横に並ぶ小さな選択ボタン（選ばれているものは押された見た目にする） */
    private fun choiceRow(options: List<String>, selected: Int, onPick: (Int) -> Unit) {
        val row = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            setPadding(dp(16), dp(2), dp(16), dp(2))
        }
        options.forEachIndexed { i, text ->
            val b = Button(this).apply {
                this.text = text
                isEnabled = i != selected
                alpha = if (i == selected) 1f else 0.6f
                setOnClickListener { onPick(i) }
            }
            row.addView(b, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        }
        root.addView(row)
    }

    private fun rebuild() {
        if (!::root.isInitialized) return
        root.removeAllViews()
        root.addView(label(getString(R.string.sw2_note)))

        if (!Sw2Pads.bluetoothOn()) {
            root.addView(label(getString(R.string.sw2_bt_off), bold = true))
            root.addView(actionButton(getString(R.string.sw2_scan)) {
                enableBtLauncher.launch(Intent(BluetoothAdapter.ACTION_REQUEST_ENABLE))
            })
            return
        }
        if (!Sw2Pads.hasPermissions(this)) {
            root.addView(label(getString(R.string.sw2_no_permission), bold = true))
            root.addView(actionButton(getString(R.string.sw2_scan)) {
                permissionLauncher.launch(Sw2Pads.neededPermissions())
            })
            return
        }

        val scanning = Sw2Pads.isScanning()
        root.addView(actionButton(getString(if (scanning) R.string.sw2_stop_scan else R.string.sw2_scan)) {
            if (Sw2Pads.isScanning()) Sw2Pads.stopScan() else Sw2Pads.startScan()
            rebuild()
        })
        if (scanning) root.addView(label(getString(R.string.sw2_scanning)))

        val found = Sw2Pads.found()
        if (scanning && found.isEmpty()) root.addView(label(getString(R.string.sw2_not_found)))
        for (f in found) {
            root.addView(label(typeName(f.model), bold = true))
            root.addView(actionButton(getString(R.string.sw2_connect)) {
                Sw2Pads.connect(f.address, f.model)
            })
        }

        for (c in Sw2Pads.connections()) {
            val stateText = when (c.state) {
                Sw2ConnState.CONNECTING -> getString(R.string.sw2_connecting)
                Sw2ConnState.READY -> getString(R.string.sw2_connected)
                Sw2ConnState.LOST -> getString(R.string.sw2_lost)
            }
            root.addView(label("${typeName(c.model)} — $stateText", bold = true))
            c.batteryPercent?.let { root.addView(label(getString(R.string.sw2_battery, it))) }
            root.addView(label(getString(R.string.sw2_player, c.player + 1)))
            choiceRow(listOf("P1", "P2", "P3", "P4"), c.player) { Sw2Pads.setPlayer(c.address, it) }
            if (c.model.isJoycon) {
                choiceRow(
                    listOf(getString(R.string.sw2_mode_single), getString(R.string.sw2_mode_pair)),
                    if (c.pair) 1 else 0,
                ) { Sw2Pads.setPair(c.address, it == 1) }
                if (!c.pair) {
                    choiceRow(
                        listOf(getString(R.string.sw2_grip_vertical), getString(R.string.sw2_grip_sideways)),
                        if (c.grip == Sw2Grip.VERTICAL) 0 else 1,
                    ) { Sw2Pads.setGrip(c.address, if (it == 0) Sw2Grip.VERTICAL else Sw2Grip.SIDEWAYS) }
                }
            }
            root.addView(actionButton(getString(R.string.sw2_disconnect)) {
                Sw2Pads.disconnect(c.address)
            })
        }
    }
}
