package com.mgba.emulator

import android.os.Bundle
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.result.contract.ActivityResultContracts

/**
 * ログの zip 書き出し専用の、入口だけの画面。
 * 保存先を選ぶ受け口（ActivityResult）は画面が作られるときにしか登録できないため、
 * 歯車のある全ての画面から使えるよう、書き出しだけをこの画面に切り出した
 * （設定画面では従来どおり設定のフラグメントから書き出す）。
 * 選んでいる間に画面が作り直されても、登録した受け口に結果が届く。
 */
class LogExportActivity : ComponentActivity() {

    private val exportLogZip = registerForActivityResult(ActivityResultContracts.CreateDocument("application/zip")) { uri ->
        if (uri == null) {
            finish()
            return@registerForActivityResult
        }
        val appContext = applicationContext
        Thread {
            val n = runCatching { CrashLog.writeZip(appContext, uri) }.getOrDefault(-1)
            runOnUiThread {
                Toast.makeText(
                    appContext,
                    if (n >= 0) getString(R.string.crashlog_zip_done, n) else getString(R.string.crashlog_zip_failed),
                    Toast.LENGTH_LONG,
                ).show()
                finish()
            }
        }.start()
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        // 作り直しのときは、登録済みの受け口に結果が届くので出し直さない
        if (savedInstanceState == null) exportLogZip.launch(CrashLog.zipName())
    }
}
