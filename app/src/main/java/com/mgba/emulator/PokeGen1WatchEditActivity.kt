package com.mgba.emulator

import android.content.Context
import android.content.Intent
import android.content.SharedPreferences
import android.os.Bundle
import android.view.KeyEvent
import android.view.ViewGroup
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.RadioButton
import android.widget.RadioGroup
import android.widget.ScrollView
import android.widget.TextView
import androidx.appcompat.app.AppCompatActivity
import java.util.Locale

/**
 * 第 1 世代「バグ技支援」F1 のピン編集画面。
 *
 * ピンはゲームごとに保存する（[PokeGen1WatchPins]、保存先は GameConfig の
 * ゲームごと設定）。ユーザーが作るピンはアドレス（GB 16 ビット）・名前・
 * 大きさ（1 か 2 バイト）・形式（16 進／10 進）。
 * 起動中の版のレイアウトにプリセット（[Gen1Layout.watchPresets]）がある場合は、
 * 1 タップで追加できる一覧も出す。プリセットが無いレイアウトではその欄自体を出さない。
 * この画面はメモリの読み書きを一切しない（ピンの編集だけ）。
 * 入口は [start] のみ（ハブの F1 行から開く）。
 */
class PokeGen1WatchEditActivity : AppCompatActivity() {

    override fun dispatchKeyEvent(event: KeyEvent): Boolean = super.dispatchKeyEvent(MenuKeys.translated(this, event))

    private var pins: MutableList<Gen1WatchPin> = mutableListOf()
    private var prefs: SharedPreferences? = null
    private var layout: Gen1Layout? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        OledBlack.apply(this)
        setContentView(R.layout.activity_settings)
        val toolbar = findViewById<com.google.android.material.appbar.MaterialToolbar>(R.id.toolbar)
        setSupportActionBar(toolbar)
        supportActionBar?.setDisplayHomeAsUpEnabled(true)
        toolbar.setNavigationOnClickListener { finish() }
        title = getString(R.string.gen1_watch_edit_title)

        val ctx = this
        val d = resources.displayMetrics.density
        val pad = (16 * d).toInt()
        val dp: (Int) -> Int = { v -> (v * d).toInt() }

        val root = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(pad, pad / 2, pad, pad)
        }
        val container = findViewById<ViewGroup>(R.id.container)
        container.addView(
            ScrollView(ctx).apply { addView(root) },
            ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)
        )

        val store = RomStore(this)
        val romName = intent.getStringExtra(EXTRA_ROM)?.takeIf { it.isNotEmpty() }
            ?: store.listRoms().firstOrNull { store.lastPlayed(it.name) > 0L }?.name
        if (romName == null) {
            root.addView(TextView(ctx).apply { text = getString(R.string.gen1_watch_no_game) })
            return
        }
        val p = GameConfig.gamePrefs(this, store, romName)
        prefs = p
        pins = PokeGen1WatchPins.load(p).toMutableList()
        layout = intent.getStringExtra(EXTRA_LAYOUT)?.let { name ->
            runCatching { Gen1LayoutId.valueOf(name) }.getOrNull()
        }?.let { PokeGen1Data.layout(it) }

        // ---- 追加フォーム（再構築しても入力を保つため、欄は一度だけ作る） ----
        val addrInput = EditText(ctx).apply {
            setHint(R.string.gen1_watch_address_hint)
            inputType = android.text.InputType.TYPE_CLASS_TEXT or android.text.InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS
        }
        val nameInput = EditText(ctx).apply {
            setHint(R.string.gen1_watch_name_hint)
            inputType = android.text.InputType.TYPE_CLASS_TEXT
        }
        val sizeGroup = RadioGroup(ctx).apply { orientation = RadioGroup.HORIZONTAL }
        val size1 = RadioButton(ctx).apply { text = getString(R.string.gen1_watch_size_1); isChecked = true }
        val size2 = RadioButton(ctx).apply { text = getString(R.string.gen1_watch_size_2) }
        sizeGroup.addView(size1)
        sizeGroup.addView(size2)
        val formatGroup = RadioGroup(ctx).apply { orientation = RadioGroup.HORIZONTAL }
        val fmtHex = RadioButton(ctx).apply { text = getString(R.string.gen1_watch_format_hex); isChecked = true }
        val fmtDec = RadioButton(ctx).apply { text = getString(R.string.gen1_watch_format_dec) }
        formatGroup.addView(fmtHex)
        formatGroup.addView(fmtDec)
        val formError = TextView(ctx)

        val listBox = LinearLayout(ctx).apply { orientation = LinearLayout.VERTICAL }
        root.addView(listBox)

        fun save() {
            prefs?.let { PokeGen1WatchPins.save(it, pins) }
        }

        fun presetName(preset: Gen1WatchPreset): String = when (preset.nameKey) {
            "party_count" -> getString(R.string.gen1_watch_preset_party_count)
            "bag_count" -> getString(R.string.gen1_watch_preset_bag_count)
            "money" -> getString(R.string.gen1_watch_preset_money)
            "badges" -> getString(R.string.gen1_watch_preset_badges)
            "options" -> getString(R.string.gen1_watch_preset_options)
            "current_map" -> getString(R.string.gen1_watch_preset_current_map)
            "pikachu_happiness" -> getString(R.string.gen1_watch_preset_pikachu_happiness)
            "box_count" -> getString(R.string.gen1_watch_preset_box_count)
            else -> preset.nameKey
        }

        lateinit var rebuild: () -> Unit
        rebuild = {
            listBox.removeAllViews()
            if (pins.isEmpty()) {
                listBox.addView(TextView(ctx).apply { text = getString(R.string.gen1_watch_empty) })
            }
            pins.forEachIndexed { idx, pin ->
                val row = LinearLayout(ctx).apply { orientation = LinearLayout.HORIZONTAL }
                row.addView(TextView(ctx).apply {
                    text = String.format(Locale.US, "%s  $%04X", pin.name, pin.address) +
                        " (" + pin.sizeBytes + "B, " + pin.format.name + ")"
                    setPadding(0, dp(6), dp(8), dp(6))
                }, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
                row.addView(Button(ctx).apply {
                    text = getString(R.string.gen1_watch_remove)
                    setOnClickListener {
                        pins.removeAt(idx)
                        save()
                        rebuild()
                    }
                })
                listBox.addView(row)
            }
            // ---- プリセット（この版に文書化されたプリセットがあるときだけ） ----
            val presets = layout?.watchPresets.orEmpty()
            if (presets.isNotEmpty()) {
                listBox.addView(TextView(ctx).apply {
                    text = getString(R.string.gen1_watch_presets)
                    textSize = 16f
                    setPadding(0, dp(16), 0, dp(4))
                })
                for (preset in presets) {
                    val name = presetName(preset)
                    val already = pins.any {
                        it.address == preset.address && it.sizeBytes == preset.sizeBytes
                    }
                    val row = LinearLayout(ctx).apply { orientation = LinearLayout.HORIZONTAL }
                    row.addView(TextView(ctx).apply {
                        text = String.format(Locale.US, "%s  $%04X", name, preset.address)
                        setPadding(0, dp(6), dp(8), dp(6))
                    }, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
                    if (!already) {
                        row.addView(Button(ctx).apply {
                            text = getString(R.string.gen1_watch_add)
                            setOnClickListener {
                                pins += PokeGen1WatchPins.fromPreset(preset, name)
                                save()
                                rebuild()
                            }
                        })
                    }
                    listBox.addView(row)
                }
            }
        }
        rebuild()

        // ---- 追加フォーム本体 ----
        root.addView(TextView(ctx).apply {
            text = getString(R.string.gen1_watch_add_title)
            textSize = 16f
            setPadding(0, dp(16), 0, dp(4))
        })
        root.addView(addrInput)
        root.addView(nameInput)
        root.addView(TextView(ctx).apply { text = getString(R.string.gen1_watch_size) })
        root.addView(sizeGroup)
        root.addView(TextView(ctx).apply { text = getString(R.string.gen1_watch_format) })
        root.addView(formatGroup)
        root.addView(formError)
        root.addView(Button(ctx).apply {
            text = getString(R.string.gen1_watch_add)
            setOnClickListener {
                val addrText = addrInput.text.toString().trim()
                    .removePrefix("0x").removePrefix("0X").removePrefix("$")
                val addr = addrText.toIntOrNull(16)
                if (addr == null || addr !in 0..0xFFFF) {
                    formError.text = getString(R.string.gen1_watch_error_address)
                    return@setOnClickListener
                }
                val name = nameInput.text.toString().trim()
                if (name.isEmpty()) {
                    formError.text = getString(R.string.gen1_watch_error_name)
                    return@setOnClickListener
                }
                val size = if (size2.isChecked) 2 else 1
                if (addr + size - 1 > 0xFFFF) {
                    formError.text = getString(R.string.gen1_watch_error_range)
                    return@setOnClickListener
                }
                val pin = Gen1WatchPin(
                    addr, name, size,
                    if (fmtDec.isChecked) Gen1WatchPinFormat.DECIMAL else Gen1WatchPinFormat.HEX
                )
                if (!pin.isValidUserPin()) {
                    formError.text = getString(R.string.gen1_watch_error_address)
                    return@setOnClickListener
                }
                pins += pin
                save()
                formError.text = ""
                nameInput.text.clear()
                rebuild()
            }
        })
    }

    companion object {
        private const val EXTRA_ROM = "romName"
        private const val EXTRA_LAYOUT = "gen1Layout"

        /** ピン編集を開く（ゲームと、その版のレイアウトを指定する） */
        fun start(context: Context, romName: String, layoutId: Gen1LayoutId?) {
            context.startActivity(
                Intent(context, PokeGen1WatchEditActivity::class.java)
                    .putExtra(EXTRA_ROM, romName)
                    .apply { if (layoutId != null) putExtra(EXTRA_LAYOUT, layoutId.name) }
            )
        }
    }
}
