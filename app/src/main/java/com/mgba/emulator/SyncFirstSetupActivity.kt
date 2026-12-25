package com.mgba.emulator

import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.view.KeyEvent
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.widget.Button
import android.widget.CheckBox
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import androidx.appcompat.app.AppCompatActivity

/**
 * 初回同期の設定ページ：その同期先で初めて同期する前に開き、同期する
 * 分類を選んでもらう画面（ポップアップではなくページ）。
 * 分類の一覧と切り替えを並べ、画面の下に OK ボタンを置く。初期状態は
 * その同期先の現在の分類の入・切（未保存なら既定値＝セーブのみ有効）。
 * OK をタップしたら選択を保存し、その同期先を承認済みにしてページを
 * 閉じ、開いた側（SyncUi）に続き（最初の同期）を任せる。戻る等で
 * OK 以外で閉じた場合は、保存も承認もせず、同期は始まらない
 * （その同期先は初回のまま残り、次の機会にまたこのページが開く）。
 * 画面の作り直し（回転等）では、保存前のチェックの切り替えを
 * onSaveInstanceState で引き継ぐ（チェックはコードから作り ID を
 * 持たないため、自動の状態保存では残らない）。
 * 初回かどうかの判定そのものは SyncFirstSetup が持つ。
 */
class SyncFirstSetupActivity : AppCompatActivity() {

    override fun dispatchKeyEvent(event: KeyEvent): Boolean = super.dispatchKeyEvent(MenuKeys.translated(this, event))

    private var backend: String = SyncState.BACKEND_CLOUD
    private val checks = mutableListOf<CheckBox>()
    /** SyncUi へ閉じたことを報告済みか（OK と onDestroy の二重報告を防ぐ） */
    private var reported = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        backend = intent.getStringExtra(EXTRA_BACKEND) ?: SyncState.BACKEND_CLOUD
        title = getString(R.string.sync_first_title)
        val app = applicationContext
        val folders = SyncFirstSetup.CATEGORIES
        val pad = (16 * resources.displayMetrics.density).toInt()

        val content = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(pad, pad, pad, pad)
        }
        content.addView(TextView(this).apply {
            text = getString(
                R.string.sync_first_message,
                SyncUi.conflictDestinationLabel(this@SyncFirstSetupActivity, backend)
            )
            textSize = 16f
        })
        for (folder in folders) {
            val cb = CheckBox(this).apply {
                text = SyncUi.categoryLabel(this@SyncFirstSetupActivity, folder)
                isChecked = SyncFirstSetup.category(app, backend, folder)
                textSize = 16f
            }
            checks.add(cb)
            content.addView(cb, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply {
                topMargin = pad / 2
            })
        }
        // 作り直しのときは、保存済みの値ではなく作り直す前の切り替えを引き継ぐ
        val savedChecks = savedInstanceState?.getBooleanArray(STATE_CHECKS)
        if (savedChecks != null) {
            for (i in checks.indices) {
                if (i < savedChecks.size) checks[i].isChecked = savedChecks[i]
            }
        }

        val root = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        root.addView(ScrollView(this).apply {
            addView(content)
        }, LinearLayout.LayoutParams(MATCH_PARENT, 0, 1f))
        root.addView(Button(this).apply {
            setText(android.R.string.ok)
            setOnClickListener { onOkPressed() }
        }, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply {
            setMargins(pad, pad / 2, pad, pad)
        })
        setContentView(root)
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        // 作り直し（回転等）でも保存前のチェックの切り替えを引き継ぐ
        outState.putBooleanArray(STATE_CHECKS, BooleanArray(checks.size) { checks[it].isChecked })
    }

    /** OK：選択を保存し、承認済みにして、続き（最初の同期）を SyncUi に任せて閉じる */
    private fun onOkPressed() {
        val app = applicationContext
        val folders = SyncFirstSetup.CATEGORIES
        for (i in folders.indices) {
            SyncFirstSetup.setCategory(app, backend, folders[i], checks[i].isChecked)
        }
        if (FolderSync.isFolderBackend(backend)) {
            for (b in SyncFirstSetup.pendingFolderBackends(app)) SyncFirstSetup.approve(app, b)
        } else {
            SyncFirstSetup.approve(app, backend)
        }
        reportClosed(true)
        finish()
    }

    private fun reportClosed(ok: Boolean) {
        if (reported) return
        reported = true
        SyncUi.onFirstSetupPageClosed(ok)
    }

    override fun onDestroy() {
        // OK 以外で閉じた場合は同期を始めない。画面の作り直し（回転等）の
        // ときは、新しい側の OK／終了で報告するので、ここでは報告しない
        if (!isChangingConfigurations) reportClosed(false)
        super.onDestroy()
    }

    companion object {
        private const val EXTRA_BACKEND = "backend"
        private const val STATE_CHECKS = "checks"

        fun intent(context: Context, backend: String): Intent =
            Intent(context, SyncFirstSetupActivity::class.java).putExtra(EXTRA_BACKEND, backend)
    }
}
