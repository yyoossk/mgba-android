package com.mgba.emulator

import android.content.Context
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.Worker
import androidx.work.WorkerParameters
import java.util.Calendar
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/**
 * 同期の時刻予約の計算だけの部分（Android に触れないので、単体で確かめられる）。
 */
object SyncScheduleMath {

    const val MINUTES_PER_DAY = 24 * 60

    /**
     * [nowMillis] から、次に [minutesOfDay]（0〜1439、その日の 0 時からの分）になるまでの
     * 待ち時間（ミリ秒）。今日のその時刻がまだなら今日、過ぎていれば明日。
     * ちょうどその時刻ちょうどのときは「過ぎた」として明日へ回す（即時に走らせない）。
     */
    fun delayMillis(nowMillis: Long, minutesOfDay: Int): Long {
        val m = ((minutesOfDay % MINUTES_PER_DAY) + MINUTES_PER_DAY) % MINUTES_PER_DAY
        val cal = Calendar.getInstance()
        cal.timeInMillis = nowMillis
        cal.set(Calendar.HOUR_OF_DAY, m / 60)
        cal.set(Calendar.MINUTE, m % 60)
        cal.set(Calendar.SECOND, 0)
        cal.set(Calendar.MILLISECOND, 0)
        if (cal.timeInMillis <= nowMillis) cal.add(Calendar.DAY_OF_YEAR, 1)
        return cal.timeInMillis - nowMillis
    }

    /** 1 つの同期先を予約実行で走らせるか（設定済みで、いま走っていないときだけ） */
    fun shouldRun(configured: Boolean, running: Boolean): Boolean = configured && !running
}

/**
 * 同期の時刻予約（項目：同期の時刻予約）。
 *
 * 毎日、決めた時刻に、設定画面の「いますぐ同期」と同じ入口
 * （CloudSync / NasSync / FolderSync の syncNow）を全同期先ぶん走らせる。
 * お知らせは、起動時の自動同期と同じ扱いにする：その場では何も出さず、
 * 結果は各エンジンが SyncLog に残す。自動同期なので成功は知らせず、
 * 次にライブラリが表に出たときに失敗ダイアログ
 * （SyncUi.presentFailureIfAny）で知らせるだけにする。競合も同じく
 * 次回のライブラリ表示で出す。
 * 時刻の保持と実行は WorkManager の定期実行に任せる（再起動・アプリ更新を
 * またいで OS 側が保持する。正確な時刻ではなく、OS の都合で前後する）。
 * 保存先は設定画面と同じ prefs_v2（キーは SyncSchedule 側で持つ）。
 */
object SyncSchedule {

    private const val KEY_ENABLED = "syncScheduleEnabled"
    private const val KEY_MINUTES = "syncScheduleMinutes"

    /** 既定の時刻（2:00） */
    const val DEFAULT_MINUTES = 2 * 60

    private const val WORK_NAME = "sync_schedule_daily"

    private fun prefs(context: Context) =
        context.getSharedPreferences("prefs_v2", CoreSwitch.prefsMode())

    fun enabled(context: Context): Boolean =
        prefs(context).getBoolean(KEY_ENABLED, false)

    fun minutesOfDay(context: Context): Int =
        prefs(context).getInt(KEY_MINUTES, DEFAULT_MINUTES)

    fun setEnabled(context: Context, on: Boolean) {
        prefs(context).edit().putBoolean(KEY_ENABLED, on).apply()
        apply(context)
    }

    fun setMinutesOfDay(context: Context, minutes: Int) {
        val m = ((minutes % SyncScheduleMath.MINUTES_PER_DAY) + SyncScheduleMath.MINUTES_PER_DAY) %
            SyncScheduleMath.MINUTES_PER_DAY
        prefs(context).edit().putInt(KEY_MINUTES, m).apply()
        if (enabled(context)) apply(context)
    }

    /**
     * 設定の状態に合わせて予約を登録し直す／取り消す。
     * 定期実行（24 時間周期）の初回を「次のその時刻」に合わせる。
     * UPDATE なので、時刻を変えたときも古い予約が残らない。
     */
    fun apply(context: Context) {
        val app = context.applicationContext
        val wm = WorkManager.getInstance(app)
        if (!enabled(app)) {
            wm.cancelUniqueWork(WORK_NAME)
            return
        }
        val delay = SyncScheduleMath.delayMillis(System.currentTimeMillis(), minutesOfDay(app))
        val request = PeriodicWorkRequestBuilder<SyncScheduleWorker>(1, TimeUnit.DAYS)
            .setInitialDelay(delay, TimeUnit.MILLISECONDS)
            .build()
        wm.enqueueUniquePeriodicWork(WORK_NAME, ExistingPeriodicWorkPolicy.UPDATE, request)
    }

    /**
     * 予約の時刻に走らせる同期そのもの（Worker から呼ばれる）。
     * 設定済みの同期先だけを対象にし、その同期先がいま走っている最中なら
     * 二重には始めない（SyncProgress の実行中表示で判定する。判定のあとで
     * 手動同期が割り込んだ場合は、各エンジンの入口が SyncLock で直列化し、
     * 手動と同じく列に入る――エンジン側の既存の作りに従う）。
     * 全同期先の完了を待つ（Worker の実行上限に当たらないよう上限つき。
     * 時間切れでも同期自体はエンジン側の糸で続く）。
     */
    /**
     * 予約実行でも自動同期の門番（この端末だけの一時停止・バッテリー・
     * 充電中のみ・Wi-Fi のみ）は効かせる。見送ったときは理由を同期の記録へ
     * 残す（同じ理由の連続は SyncLog 側で 1 件にまとめられる）。
     * 場面の絞り（タイミング設定）は予約実行には場面の概念が無いため対象外。
     */
    private fun gateSkipCode(
        paused: Boolean,
        batteryGuard: Boolean, batteryLow: Boolean,
        chargingOnly: Boolean, charging: Boolean,
        wifiOnly: Boolean, onWifi: Boolean
    ): String? = when {
        paused -> "paused"
        batteryGuard && batteryLow -> SyncLog.REASON_BATTERY
        chargingOnly && !charging -> SyncLog.REASON_CHARGING
        wifiOnly && !onWifi -> SyncLog.REASON_WIFI
        else -> null
    }

    fun runAll(context: Context) {
        val app = context.applicationContext
        val latch = CountDownLatch(3)
        val cloudSkip = gateSkipCode(
            CloudSync.paused(app),
            CloudSync.batteryGuard(app), SyncMeta.batteryLow(app, CloudSync.batteryThreshold(app)),
            CloudSync.chargingOnly(app), SyncMeta.isCharging(app),
            CloudSync.wifiOnly(app), SyncMeta.onWifiOrEthernet(app)
        )
        if (cloudSkip != null) SyncLog.noteGateSkip(app, SyncState.BACKEND_CLOUD, cloudSkip)
        if (cloudSkip == null && SyncScheduleMath.shouldRun(
                CloudSync.isSignedIn(app),
                SyncProgress.state(SyncState.BACKEND_CLOUD).running)) {
            CloudSync.syncNow(app, onDone = { latch.countDown() }, manual = false)
        } else {
            latch.countDown()
        }
        val nasSkip = gateSkipCode(
            NasSync.paused(app),
            NasSync.batteryGuard(app), SyncMeta.batteryLow(app, NasSync.batteryThreshold(app)),
            NasSync.chargingOnly(app), SyncMeta.isCharging(app),
            NasSync.wifiOnly(app), SyncMeta.onWifiOrEthernet(app)
        )
        if (nasSkip != null) SyncLog.noteGateSkip(app, SyncState.BACKEND_NAS, nasSkip)
        if (nasSkip == null && SyncScheduleMath.shouldRun(
                NasSync.isConfigured(app),
                SyncProgress.state(SyncState.BACKEND_NAS).running)) {
            NasSync.syncNow(app, onDone = { latch.countDown() }, manual = false)
        } else {
            latch.countDown()
        }
        val folderSkip = gateSkipCode(
            FolderSync.paused(app),
            FolderSync.batteryGuard(app), SyncMeta.batteryLow(app, FolderSync.batteryThreshold(app)),
            FolderSync.chargingOnly(app), SyncMeta.isCharging(app),
            FolderSync.wifiOnly(app), SyncMeta.onWifiOrEthernet(app)
        )
        if (folderSkip != null) {
            for (b in FolderSync.destinationBackends(app)) SyncLog.noteGateSkip(app, b, folderSkip)
        }
        val folderRunning = SyncProgress.state(SyncState.BACKEND_FOLDER).running ||
            FolderSync.destinationBackends(app).any { SyncProgress.state(it).running }
        if (folderSkip == null && SyncScheduleMath.shouldRun(FolderSync.isConfigured(app), folderRunning)) {
            FolderSync.syncNow(app) { latch.countDown() }
        } else {
            latch.countDown()
        }
        latch.await(8, TimeUnit.MINUTES)
    }
}

/** 時刻予約の実行役。予約が切られていたら何もしない（登録の残り対策） */
class SyncScheduleWorker(context: Context, params: WorkerParameters) : Worker(context, params) {
    override fun doWork(): Result {
        if (!SyncSchedule.enabled(applicationContext)) return Result.success()
        SyncSchedule.runAll(applicationContext)
        // 同期の成否は各エンジンが SyncLog に残す。ここで再試行させると
        // 同じ同期が二重に走るので、結果はいつも success にする
        return Result.success()
    }
}
