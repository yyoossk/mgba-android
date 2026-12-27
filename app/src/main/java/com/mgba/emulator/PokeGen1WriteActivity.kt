package com.mgba.emulator

import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.view.KeyEvent
import android.view.ViewGroup
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import androidx.appcompat.app.AppCompatActivity
import java.util.Locale

/**
 * 第 1 世代「バグ技支援」F4：一括書き込み。
 *
 * 開始アドレス（GB 16 ビット）と 16 進バイト列を入れて、書き込む前に
 * アドレス・バイト数・バイト列そのものを出す確認ダイアログで明示的に
 * 確認した場合だけ書く。書き込みは既存のメモリ書き込み経路
 * （NativeLib.memWrite、メモリビューアの 1 回だけ書き込みと同じ）で
 * 1 バイトずつ行う。新しいネイティブコードは足さない。
 *
 * 検証：16 進バイト列は [PokeGen1Convert.parseHex]（奇数桁・不正文字は
 * 位置付きで失敗）を使い、アドレス＋長さが 0xFFFF を越える場合は
 * 書き込む前に弾く（[Gen1BulkWrite.validateRange]）。
 * 入口は [start] のみ（ハブの F4 行から開く。ハブは同定済みの
 * 第 1 世代ポケモンでしか出ない）。
 */
class PokeGen1WriteActivity : AppCompatActivity() {

    override fun dispatchKeyEvent(event: KeyEvent): Boolean = super.dispatchKeyEvent(MenuKeys.translated(this, event))

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        OledBlack.apply(this)
        setContentView(R.layout.activity_settings)
        val toolbar = findViewById<com.google.android.material.appbar.MaterialToolbar>(R.id.toolbar)
        setSupportActionBar(toolbar)
        supportActionBar?.setDisplayHomeAsUpEnabled(true)
        toolbar.setNavigationOnClickListener { finish() }
        title = getString(R.string.gen1_write_title)

        val ctx = this
        val d = resources.displayMetrics.density
        val pad = (16 * d).toInt()

        val root = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(pad, pad / 2, pad, pad)
        }
        val container = findViewById<ViewGroup>(R.id.container)
        container.addView(
            ScrollView(ctx).apply { addView(root) },
            ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)
        )

        val addrInput = EditText(ctx).apply {
            setHint(R.string.gen1_write_address_hint)
            inputType = android.text.InputType.TYPE_CLASS_TEXT or android.text.InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS
        }
        val hexInput = EditText(ctx).apply {
            setHint(R.string.gen1_write_hex_hint)
            inputType = android.text.InputType.TYPE_CLASS_TEXT or android.text.InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS or
                android.text.InputType.TYPE_TEXT_FLAG_MULTI_LINE
            minLines = 3
        }
        val errorView = TextView(ctx)
        val resultView = TextView(ctx)
        root.addView(addrInput)
        root.addView(hexInput)
        root.addView(errorView)
        root.addView(Button(ctx).apply {
            text = getString(R.string.gen1_write_button)
            setOnClickListener {
                errorView.text = ""
                resultView.text = ""
                val start = Gen1BulkWrite.parseAddress(addrInput.text.toString())
                if (start == null) {
                    errorView.text = getString(R.string.gen1_write_error_address)
                    return@setOnClickListener
                }
                val bytes = when (val r = PokeGen1Convert.parseHex(hexInput.text.toString())) {
                    is Gen1ConvertResult.Success -> r.value
                    is Gen1ConvertResult.Failure -> {
                        // 位置は 1 始まりで出す（入力文字列の中の文字位置）
                        val pos = if (r.position >= 0) r.position + 1 else 0
                        errorView.text = when (r.reason) {
                            "odd_hex_length" -> getString(R.string.gen1_write_error_hex_odd, pos)
                            else -> getString(R.string.gen1_write_error_hex_invalid, pos)
                        }
                        return@setOnClickListener
                    }
                }
                when (Gen1BulkWrite.validateRange(start, bytes.size)) {
                    null -> Unit
                    "empty_data" -> {
                        errorView.text = getString(R.string.gen1_write_error_empty)
                        return@setOnClickListener
                    }
                    else -> {
                        errorView.text = getString(R.string.gen1_write_error_overflow)
                        return@setOnClickListener
                    }
                }
                // 書く前に必ず確認する（アドレス・バイト数・バイト列そのもの）
                PadDialog(ctx)
                    .setTitle(R.string.gen1_write_confirm_title)
                    .setMessage(
                        getString(
                            R.string.gen1_write_confirm_message,
                            String.format(Locale.US, "%04X", start),
                            bytes.size,
                            PokeGen1Convert.toHex(bytes)
                        )
                    )
                    .setNegativeButton(android.R.string.cancel, null)
                    .setPositiveButton(R.string.gen1_write_button) { _, _ ->
                        // memWrite はセッション中・実績ハードコアでは黙って止まるため、戻り値で
                        // 全バイト書けたかを確認する（1 バイトでも止められたら失敗として出す）
                        val ok = runCatching {
                            var all = true
                            for (i in bytes.indices) {
                                if (!NativeLib.memWrite(
                                        (start + i).toLong(), 1,
                                        (bytes[i].toInt() and 0xFF).toLong()
                                    )
                                ) all = false
                            }
                            all
                        }.getOrDefault(false)
                        resultView.text = getString(
                            if (ok) R.string.gen1_write_done else R.string.gen1_write_failed
                        )
                    }
                    .show()
            }
        })
        root.addView(resultView)
    }

    companion object {
        /** 一括書き込みを開く */
        fun start(context: Context) {
            context.startActivity(Intent(context, PokeGen1WriteActivity::class.java))
        }
    }
}
