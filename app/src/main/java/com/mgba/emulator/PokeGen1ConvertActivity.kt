package com.mgba.emulator

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.text.InputType
import android.view.KeyEvent
import android.view.ViewGroup
import android.widget.ArrayAdapter
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.Spinner
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity

/**
 * 第 1 世代コードビルダー変換（FEATURE 3）。読み取り・変換のみで、
 * メモリへは一切書かない。
 *
 * - 16 進バイト文字列 → アイテム／個数ペア表現と名前文字列表現（[PokeGen1Convert]）。
 * - 名前文字列 → 16 進、ペア列テキスト → 16 進（逆変換）。
 * 文字コード表は動いているゲームの同定結果に合わせ、EN／FR_DE／IT_ES／JP から
 * 選べる（既定は同定された版の表）。表現できないバイト／文字は、基盤の失敗型が
 * 持つ位置と理由を表示し、黙って代用しない。
 *
 * 入口は [start] のみ。ゲーム中メニューへの組み込みは「ポケモン」ハブ側が行う。
 */
class PokeGen1ConvertActivity : AppCompatActivity() {

    override fun dispatchKeyEvent(event: KeyEvent): Boolean = super.dispatchKeyEvent(MenuKeys.translated(this, event))

    private var variants: List<Gen1CharMapVariant> = Gen1CharMapVariant.values().toList()
    private lateinit var variantSpinner: Spinner

    private fun variant(): Gen1CharMapVariant =
        variants.getOrElse(variantSpinner.selectedItemPosition) { Gen1CharMapVariant.EN }

    private fun variantLabel(v: Gen1CharMapVariant): String = getString(
        when (v) {
            Gen1CharMapVariant.EN -> R.string.poke_gen1conv_variant_en
            Gen1CharMapVariant.FR_DE -> R.string.poke_gen1conv_variant_fr_de
            Gen1CharMapVariant.IT_ES -> R.string.poke_gen1conv_variant_it_es
            Gen1CharMapVariant.JP -> R.string.poke_gen1conv_variant_jp
        }
    )

    /** 基盤の失敗（理由キー＋位置）を画面の文章にする */
    private fun errorText(f: Gen1ConvertResult.Failure): String {
        val reasonRes = when (f.reason) {
            "invalid_hex_char" -> R.string.poke_gen1conv_reason_invalid_hex_char
            "odd_hex_length" -> R.string.poke_gen1conv_reason_odd_hex_length
            "odd_byte_count" -> R.string.poke_gen1conv_reason_odd_byte_count
            "too_many_pairs" -> R.string.poke_gen1conv_reason_too_many_pairs
            "pair_value_out_of_range" -> R.string.poke_gen1conv_reason_pair_value_out_of_range
            "unrepresentable_byte" -> R.string.poke_gen1conv_reason_unrepresentable_byte
            "unrepresentable_char" -> R.string.poke_gen1conv_reason_unrepresentable_char
            "name_too_long" -> R.string.poke_gen1conv_reason_name_too_long
            "pairs_line_invalid" -> R.string.poke_gen1conv_reason_pairs_line_invalid
            else -> R.string.poke_gen1conv_reason_unknown
        }
        val reason = getString(reasonRes)
        return if (f.position >= 0) {
            getString(R.string.poke_gen1conv_error_at, reason, f.position)
        } else {
            getString(R.string.poke_gen1conv_error, reason)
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
        title = getString(R.string.poke_gen1conv_title)

        val ctx = this
        val d = resources.displayMetrics.density
        val pad = (16 * d).toInt()
        fun dp(v: Int) = (v * d).toInt()
        val root = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(pad, pad / 2, pad, pad)
        }

        // 同定された版の文字コード表を既定にする（同定できなければ全表を選べるようにする）
        val det = Gen1Live.detectRunning()
        if (det is Gen1Detection.Identified && det.charMaps.isNotEmpty()) {
            variants = det.charMaps
        }
        root.addView(TextView(ctx).apply { setText(R.string.poke_gen1conv_variant_label) })
        variantSpinner = Spinner(ctx).apply {
            adapter = ArrayAdapter(
                ctx, android.R.layout.simple_spinner_dropdown_item,
                variants.map { variantLabel(it) }
            )
        }
        root.addView(variantSpinner)

        fun heading(res: Int) = TextView(ctx).apply {
            setText(res)
            textSize = 16f
            setPadding(0, dp(12), 0, dp(2))
        }
        fun multiInput(hintRes: Int) = EditText(ctx).apply {
            setHint(hintRes)
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_MULTI_LINE
            minLines = 2
        }
        fun output() = TextView(ctx).apply { setPadding(0, dp(4), 0, dp(4)) }
        fun copyButton(target: TextView) = Button(ctx).apply {
            setText(R.string.poke_gen1conv_copy)
            setOnClickListener {
                val text = target.text.toString()
                if (text.isEmpty()) return@setOnClickListener
                val cm = getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                cm.setPrimaryClip(ClipData.newPlainText("gen1", text))
                Toast.makeText(ctx, R.string.poke_gen1conv_copied, Toast.LENGTH_SHORT).show()
            }
        }

        // ---- 16 進 → ペア表現／名前表現 ----
        root.addView(heading(R.string.poke_gen1conv_hex_heading))
        val hexInput = multiInput(R.string.poke_gen1conv_hex_hint)
        root.addView(hexInput)
        val pairsOut = output()
        val nameOut = output()
        root.addView(Button(ctx).apply {
            setText(R.string.poke_gen1conv_convert)
            setOnClickListener {
                when (val r = PokeGen1ConvertLogic.hexToOutputs(hexInput.text.toString(), variant())) {
                    is Gen1ConvertResult.Failure -> {
                        pairsOut.text = errorText(r)
                        nameOut.text = ""
                    }
                    is Gen1ConvertResult.Success -> {
                        pairsOut.text = when (val p = r.value.pairs) {
                            is Gen1ConvertResult.Success ->
                                getString(R.string.poke_gen1conv_pairs_label) + "\n" +
                                    PokeGen1ConvertLogic.formatPairs(p.value)
                            is Gen1ConvertResult.Failure -> errorText(p)
                        }
                        nameOut.text = when (val n = r.value.name) {
                            is Gen1ConvertResult.Success ->
                                getString(R.string.poke_gen1conv_name_label) + "\n" + n.value
                            is Gen1ConvertResult.Failure -> errorText(n)
                        }
                    }
                }
            }
        })
        root.addView(pairsOut)
        root.addView(copyButton(pairsOut))
        root.addView(nameOut)
        root.addView(copyButton(nameOut))

        // ---- 名前文字列 → 16 進 ----
        root.addView(heading(R.string.poke_gen1conv_name_heading))
        val nameInput = EditText(ctx).apply {
            setHint(R.string.poke_gen1conv_name_hint)
            inputType = InputType.TYPE_CLASS_TEXT
        }
        root.addView(nameInput)
        val nameHexOut = output()
        root.addView(Button(ctx).apply {
            setText(R.string.poke_gen1conv_convert)
            setOnClickListener {
                nameHexOut.text = when (val r = PokeGen1ConvertLogic.nameToHex(nameInput.text.toString(), variant())) {
                    is Gen1ConvertResult.Success -> r.value
                    is Gen1ConvertResult.Failure -> errorText(r)
                }
            }
        })
        root.addView(nameHexOut)
        root.addView(copyButton(nameHexOut))

        // ---- ペア列テキスト → 16 進 ----
        root.addView(heading(R.string.poke_gen1conv_pairs_heading))
        val pairsInput = multiInput(R.string.poke_gen1conv_pairs_hint)
        root.addView(pairsInput)
        val pairsHexOut = output()
        root.addView(Button(ctx).apply {
            setText(R.string.poke_gen1conv_convert)
            setOnClickListener {
                pairsHexOut.text = when (val r = PokeGen1ConvertLogic.pairsToHex(pairsInput.text.toString())) {
                    is Gen1ConvertResult.Success -> r.value
                    is Gen1ConvertResult.Failure -> errorText(r)
                }
            }
        })
        root.addView(pairsHexOut)
        root.addView(copyButton(pairsHexOut))

        val container = findViewById<ViewGroup>(R.id.container)
        container.addView(
            ScrollView(ctx).apply { addView(root) },
            ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)
        )
    }

    companion object {
        /** 変換画面を開く（「ポケモン」ハブからの入口） */
        fun start(context: Context) {
            context.startActivity(Intent(context, PokeGen1ConvertActivity::class.java))
        }
    }
}
