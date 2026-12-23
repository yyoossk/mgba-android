package com.mgba.emulator

import android.os.Bundle
import android.text.format.Formatter
import android.view.KeyEvent
import android.view.ViewGroup
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import java.io.File
import java.text.DateFormat
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.Executors

/**
 * セーブデータ全体のバックアップの画面（設定 → ファイル・フォルダ → セーブデータのバックアップ）。
 * 書き出しは SAF で 1 つの ZIP ファイルへ、復元は SAF で選んだ ZIP から。
 * 対象は全ゲームの電池セーブ・セーブステート・セーブの自動バックアップ・セーブのプロファイルだけ
 * （ROM・設定・ボックスアートは入らない。設定のバックアップとは別の仕組み）。
 * 中身の集め方・検証・退避・書き込みは AllSaveBackup が担当する。
 *
 * 復元は、ゲームの実行中は受け付けない（実行中のゲームは電池セーブをメモリに持ち、
 * 終わるときに本体へ書き戻すため、その間にファイルを入れ替えると戻しで潰れてしまう）。
 * 判定はセーブのプロファイル切り替えと同じ印（EmulatorActivity.runningRomName）を使う。
 */
class AllBackupActivity : AppCompatActivity() {
    /** コントローラーの ◯・✕ を、設定に合わせて決定・キャンセルにする */
    override fun dispatchKeyEvent(event: KeyEvent): Boolean = super.dispatchKeyEvent(MenuKeys.translated(this, event))

    private val io = Executors.newSingleThreadExecutor()

    /** 復元の検証が済んだ一時ファイルと、その中身の要約（確認を出すまでの間だけ持つ） */
    private var stagedFile: File? = null
    private var stagedParsed: AllSaveBackup.Parsed? = null

    private val exportLauncher = registerForActivityResult(ActivityResultContracts.CreateDocument("application/zip")) { uri ->
        if (uri != null) {
            val appCtx = applicationContext
            io.execute {
                val now = System.currentTimeMillis()
                val result = runCatching {
                    val snap = AllSaveBackup.snapshot(UserData.root(appCtx))
                    appCtx.contentResolver.openOutputStream(uri)?.use { out ->
                        AllSaveBackup.writeZip(snap, out, appCtx.packageName, now)
                    } ?: throw java.io.IOException("no stream")
                }
                runOnUiThread {
                    if (isFinishing || isDestroyed) return@runOnUiThread
                    val wr = result.getOrNull()
                    if (wr != null) Toast.makeText(this, getString(R.string.asb_exported, wr.written), Toast.LENGTH_LONG).show()
                    else Toast.makeText(this, R.string.asb_export_failed, Toast.LENGTH_LONG).show()
                }
            }
        }
    }

    private val restoreLauncher = registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) {
            val appCtx = applicationContext
            io.execute {
                val staged = File(appCtx.cacheDir, "allbackup_stage.zip")
                val result = runCatching {
                    val stagedOk = appCtx.contentResolver.openInputStream(uri)?.use { input ->
                        AllSaveBackup.stageTo(input, staged, AllSaveBackup.MAX_ZIP_BYTES)
                    } ?: false
                    if (!stagedOk) {
                        staged.delete()
                        AllSaveBackup.Result.NotBackup
                    } else AllSaveBackup.inspect(staged)
                }.getOrElse { staged.delete(); AllSaveBackup.Result.NotBackup }
                runOnUiThread {
                    if (isFinishing || isDestroyed) {
                        staged.delete()
                        return@runOnUiThread
                    }
                    when (result) {
                        is AllSaveBackup.Result.Ok -> {
                            stagedFile = staged
                            stagedParsed = result.parsed
                            confirmRestore()
                        }
                        AllSaveBackup.Result.NewerVersion -> {
                            staged.delete()
                            Toast.makeText(this, R.string.asb_newer, Toast.LENGTH_LONG).show()
                        }
                        else -> {
                            staged.delete()
                            Toast.makeText(this, R.string.asb_not_backup, Toast.LENGTH_LONG).show()
                        }
                    }
                }
            }
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        OledBlack.apply(this) // 有機EL の本当の黒（夜の面だけ・setContentView より前）
        setContentView(R.layout.activity_settings)
        val toolbar = findViewById<com.google.android.material.appbar.MaterialToolbar>(R.id.toolbar)
        setSupportActionBar(toolbar)
        supportActionBar?.setDisplayHomeAsUpEnabled(true)
        toolbar.setNavigationOnClickListener { finish() }
        title = getString(R.string.asb_title)

        val d = resources.displayMetrics.density
        val pad = (12 * d).toInt()
        val root = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        root.addView(TextView(this).apply {
            text = getString(R.string.asb_scope)
            textSize = 15f
            setPadding(pad, pad, pad, pad / 2)
        })
        root.addView(com.google.android.material.button.MaterialButton(this).apply {
            setText(R.string.asb_export)
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                setMargins(pad, pad / 2, pad, pad / 2)
            }
            setOnClickListener { exportLauncher.launch(AllSaveBackup.defaultFileName(System.currentTimeMillis())) }
        })
        root.addView(com.google.android.material.button.MaterialButton(this).apply {
            setText(R.string.asb_restore)
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                setMargins(pad, pad / 2, pad, pad / 2)
            }
            setOnClickListener {
                if (gameRunning()) Toast.makeText(this@AllBackupActivity, R.string.asb_running, Toast.LENGTH_LONG).show()
                else restoreLauncher.launch(arrayOf("application/zip", "*/*"))
            }
        })
        findViewById<ViewGroup>(R.id.container).addView(
            ScrollView(this).apply { addView(root) },
            ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT),
        )
    }

    override fun onDestroy() {
        io.shutdown()
        super.onDestroy()
    }

    /** ゲームが実行中か（同じプロセスの印。プロファイル切り替えの歯止めと同じもの） */
    private fun gameRunning(): Boolean = EmulatorActivity.runningRomName != null

    /** 復元の確認（対象範囲・件数と容量・今のデータの退避先を明記する） */
    private fun confirmRestore() {
        val parsed = stagedParsed ?: return
        val staged = stagedFile ?: return
        val date = if (parsed.created > 0) {
            DateFormat.getDateTimeInstance(DateFormat.MEDIUM, DateFormat.SHORT).format(Date(parsed.created))
        } else "?"
        PadDialog(this)
            .setTitle(R.string.asb_confirm_title)
            .setMessage(getString(R.string.asb_confirm_msg, date, parsed.count, Formatter.formatFileSize(this, parsed.totalBytes)))
            .setNegativeButton(android.R.string.cancel) { _, _ -> discardStaged() }
            .setOnCancelListener { discardStaged() }
            .setPositiveButton(R.string.asb_restore) { _, _ ->
                if (gameRunning()) {
                    Toast.makeText(this, R.string.asb_running, Toast.LENGTH_LONG).show()
                    discardStaged()
                } else {
                    val appCtx = applicationContext
                    io.execute {
                        val stamp = SimpleDateFormat("yyyyMMdd_HHmmss", Locale.JAPAN).format(Date())
                        val ok = runCatching {
                            val safety = AllSaveBackup.preserve(UserData.root(appCtx), stamp)
                                ?: throw java.io.IOException("preserve failed")
                            AllSaveBackup.extract(staged, UserData.root(appCtx))
                            // 一括復元で消えたファイルを「この端末で消した」と
                            // 誤認して同期先まで消さないため、実ファイルの無い
                            // 合意記録を落とす（F-506。合意が無ければ削除の
                            // 伝播も期限切れ削除も働かず、同期先の版が受け直される）
                            for (backend in (SyncState.ALL_BACKENDS + FolderSync.destinationBackends(appCtx)).distinct()) {
                                SyncState.clearAgreedForMissingLocal(appCtx, backend) { folder, name ->
                                    when (folder) {
                                        SyncExtra.FOLDER_PLUGINS ->
                                            SyncExtra.pluginLocalTarget(appCtx, name)?.isFile == true
                                        SyncState.FOLDER_SETTINGS ->
                                            File(File(appCtx.applicationInfo.dataDir, "shared_prefs"), name).isFile
                                        else -> runCatching {
                                            File(UserData.dir(appCtx, folder), name).isFile
                                        }.getOrDefault(false)
                                    }
                                }
                            }
                            true
                        }.getOrDefault(false)
                        runOnUiThread {
                            discardStaged()
                            if (!isFinishing && !isDestroyed) {
                                Toast.makeText(this, if (ok) R.string.asb_done else R.string.asb_failed, Toast.LENGTH_LONG).show()
                            }
                        }
                    }
                }
            }
            .show()
    }

    /** 検証済みの一時ファイルを片付ける */
    private fun discardStaged() {
        stagedFile?.delete()
        stagedFile = null
        stagedParsed = null
    }
}
