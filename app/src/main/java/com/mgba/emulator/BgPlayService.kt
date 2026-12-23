package com.mgba.emulator

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import android.os.PowerManager

/**
 * 第29弾：画面を消しても・ほかのアプリに移っても、ゲームと音を動かし続ける（設定）。
 *   フォアグラウンドサービス（音の再生）で、アプリが止められないようにし、CPU も眠らせない（部分ウェイクロック）。
 *   開発版のコアは別のプロセスで動くので、そのプロセス用に BgPlayDevService を使う。
 */
open class BgPlayService : Service() {
    private var wake: PowerManager.WakeLock? = null

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val nm = getSystemService(NotificationManager::class.java)
        if (nm?.getNotificationChannel(CHANNEL) == null) {
            nm?.createNotificationChannel(NotificationChannel(CHANNEL, getString(R.string.bg_play_channel), NotificationManager.IMPORTANCE_LOW))
        }
        val back = Intent(this, if (CoreSwitch.inDevProcess()) EmulatorDevActivity::class.java else EmulatorActivity::class.java)
            .addFlags(Intent.FLAG_ACTIVITY_REORDER_TO_FRONT or Intent.FLAG_ACTIVITY_SINGLE_TOP)
        val pi = PendingIntent.getActivity(this, 0, back, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        val n: Notification = Notification.Builder(this, CHANNEL)
            .setSmallIcon(R.drawable.ic_notification)
            .setContentTitle(getString(R.string.bg_play_title))
            .setContentText(intent?.getStringExtra(EXTRA_NAME) ?: "")
            .setContentIntent(pi)
            .setOngoing(true)
            .build()
        runCatching {
            if (Build.VERSION.SDK_INT >= 29) startForeground(ID, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK)
            else startForeground(ID, n)
        }.onFailure { stopSelf(); return START_NOT_STICKY }
        if (wake == null) {
            wake = getSystemService(PowerManager::class.java)?.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "mgba:bgplay")?.apply {
                setReferenceCounted(false)
                acquire(6L * 3600 * 1000)
            }
        }
        return START_NOT_STICKY
    }

    override fun onDestroy() {
        runCatching { wake?.release() }
        wake = null
        super.onDestroy()
    }

    companion object {
        const val CHANNEL = "bgplay"
        const val ID = 2901
        const val EXTRA_NAME = "name"

        /**
         * 裏で再生した回の「終了時に書き戻しが必要」という印と、そのゲーム名。
         * 画面（Activity）の実例変数で持つと、裏再生の間に画面が作り直された
         * ときに印が消え、書き戻しが走らなくなるため、プロセス側で持つ。
         */
        @Volatile
        private var writeBackPendingName: String? = null

        /** 裏再生の開始時に立てる */
        fun noteWriteBackPending(name: String) {
            writeBackPendingName = name
        }

        /** [name] の回の書き戻しがまだ残っているか */
        fun writeBackPendingFor(name: String): Boolean = writeBackPendingName == name

        /** 書き戻しが済んだ・不要になったときに落とす */
        fun clearWriteBackPending(name: String) {
            if (writeBackPendingName == name) writeBackPendingName = null
        }

        private fun cls(): Class<out Service> = if (CoreSwitch.inDevProcess()) BgPlayDevService::class.java else BgPlayService::class.java

        fun start(context: Context, name: String) {
            runCatching { context.startForegroundService(Intent(context, cls()).putExtra(EXTRA_NAME, name)) }
        }

        fun stop(context: Context) {
            runCatching { context.stopService(Intent(context, cls())) }
        }
    }
}

/** 開発版のコア（:devcore のプロセス）用 */
class BgPlayDevService : BgPlayService()
