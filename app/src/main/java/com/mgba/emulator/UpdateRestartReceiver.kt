package com.mgba.emulator

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent

/**
 * 自分のパッケージが入れ替わった（更新された）あと、アプリを起動し直す受け口。
 *
 * 入れ替えが終わるとアプリのプロセスは閉じられ、画面は戻らなかったため、
 * 入れ替えの完了（MY_PACKAGE_REPLACED）を受けてランチャーの入口から
 * 起動し直す。ただし、裏からの画面起動は端末側の制限（Android 10 以降の
 * 背景起動の制限）で前面に出せない場合がある。前面に出せたかどうかは
 * この場では確かめようがないため、試行したことと、呼び出しが例外に
 * なったかどうかを診断ログ（種類 updatepresent）に必ず残し、
 * 次のログ書き出しで端末ごとの結果を追えるようにする。
 */
class UpdateRestartReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != Intent.ACTION_MY_PACKAGE_REPLACED) return
        val launch = context.packageManager.getLaunchIntentForPackage(context.packageName)
        if (launch == null) {
            runCatching { CrashLog.write(context, "updatepresent", "restart result=no-launch-intent") }
            return
        }
        launch.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        val result = runCatching { context.startActivity(launch) }
        runCatching {
            CrashLog.write(
                context, "updatepresent",
                "restart result=" + if (result.isSuccess) "launch-attempted"
                else "launch-threw:" + (result.exceptionOrNull()?.javaClass?.simpleName ?: "unknown")
            )
        }
    }
}
