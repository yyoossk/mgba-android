package com.mgba.emulator

import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.view.KeyEvent
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.widget.Button
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import androidx.appcompat.app.AppCompatActivity

/**
 * 起動時の承諾の記録。承諾したことが記録されるまでは「承諾していない」。
 * 記録は端末内にだけ置き、同意しない場合は何も書かない（次の起動でも
 * ページが出る）。データ消去をすれば記録も消え、ページがまた出る。
 */
object ConsentStore {
    private const val PREFS = "startup_consent"
    private const val KEY_ACCEPTED = "accepted"

    fun isAccepted(context: Context): Boolean =
        runCatching { context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getBoolean(KEY_ACCEPTED, false) }.getOrDefault(false)

    fun setAccepted(context: Context) {
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .edit().putBoolean(KEY_ACCEPTED, true).apply()
    }
}

/**
 * 初回起動の承諾ページ（ポップアップではなく丸々一ページ）。
 * 起動時に求める権限について「何の機能を使うのに必要か」を1件ずつ書き、
 * 何が起きても自己責任である旨も書く。「同意する」を押したときだけ承諾を
 * 記録して RESULT_OK で閉じ、開いた側（MainActivity）が権限を求める流れに
 * 入る。「同意しない」や戻るで閉じた場合は記録せず RESULT_CANCELED で閉じ、
 * 開いた側がアプリを閉じる（記録が無いので、次の起動でもこのページが出る）。
 */
class ConsentActivity : AppCompatActivity() {

    override fun dispatchKeyEvent(event: KeyEvent): Boolean = super.dispatchKeyEvent(MenuKeys.translated(this, event))

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        title = getString(R.string.consent_title)
        val pad = (16 * resources.displayMetrics.density).toInt()

        val content = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(pad, pad, pad, pad)
        }
        content.addView(TextView(this).apply {
            text = getString(R.string.consent_title)
            textSize = 20f
        })
        content.addView(TextView(this).apply {
            text = getString(R.string.consent_intro)
            textSize = 16f
        }, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply {
            topMargin = pad / 2
        })
        val permLines = intArrayOf(
            R.string.consent_perm_notifications,
            R.string.consent_perm_bluetooth,
            R.string.consent_perm_wifi,
            R.string.consent_perm_camera,
            R.string.consent_perm_storage,
            R.string.consent_perm_allfiles,
            R.string.consent_perm_install
        )
        for (line in permLines) {
            content.addView(TextView(this).apply {
                text = getString(line)
                textSize = 16f
            }, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply {
                topMargin = pad / 2
            })
        }
        content.addView(TextView(this).apply {
            text = getString(R.string.consent_disclaimer)
            textSize = 16f
        }, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply {
            topMargin = pad
        })

        val buttons = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            setPadding(pad, pad / 2, pad, pad)
        }
        buttons.addView(Button(this).apply {
            setText(R.string.consent_disagree)
            setOnClickListener { onDisagreePressed() }
        }, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f).apply {
            marginEnd = pad / 2
        })
        buttons.addView(Button(this).apply {
            setText(R.string.consent_agree)
            setOnClickListener { onAgreePressed() }
        }, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f))

        val root = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        root.addView(ScrollView(this).apply {
            addView(content)
        }, LinearLayout.LayoutParams(MATCH_PARENT, 0, 1f))
        root.addView(buttons, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))
        setContentView(root)
    }

    /** 同意する：承諾を記録して OK で閉じる（開いた側が権限の流れに入る） */
    private fun onAgreePressed() {
        ConsentStore.setAccepted(applicationContext)
        setResult(RESULT_OK)
        finish()
    }

    /** 同意しない：何も記録せずキャンセルで閉じる（開いた側がアプリを閉じる） */
    private fun onDisagreePressed() {
        setResult(RESULT_CANCELED)
        finish()
    }

    companion object {
        fun intent(context: Context): Intent = Intent(context, ConsentActivity::class.java)
    }
}
