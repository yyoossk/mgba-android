package com.mgba.emulator

import android.content.Context
import androidx.work.WorkManager
import androidx.work.Worker
import androidx.work.WorkerParameters
import java.util.Calendar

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
 * 【停止中】自動同期はアプリ起動直後だけになった（利用者の指示）ため、
 * 時刻予約での実行は行わない。[apply] は過去の登録を取り消すだけ、
 * [SyncScheduleWorker] も何もしない。以下の説明は停止前の仕組みの記録。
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
        runCatching { prefs(context).getBoolean(KEY_ENABLED, false) }.getOrDefault(false)

    fun minutesOfDay(context: Context): Int =
        runCatching { prefs(context).getInt(KEY_MINUTES, DEFAULT_MINUTES) }.getOrDefault(DEFAULT_MINUTES)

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
     * 自動同期はアプリ起動直後だけになった（利用者の指示）ため、時刻予約の
     * 実行は登録しない。以前の版で登録された予約が残っていれば取り消す
     * （この関数は起動のたびに呼ばれるので、更新後最初の起動で消える）。
     * 設定値（有効・時刻）自体は従来どおり保持する。
     */
    fun apply(context: Context) {
        val app = context.applicationContext
        WorkManager.getInstance(app).cancelUniqueWork(WORK_NAME)
    }

    // 予約実行の本体（runAll）は削除した：syncNow を直接呼ぶ形だったため、
    // 呼び出しが復活すると「自動同期は起動直後だけ」の門番（LAUNCH 限定）を
    // 迂回してしまう。予約の登録取消（apply）と Worker の停止は上のとおり残す。
}

/** 時刻予約の実行役。自動同期はアプリ起動直後だけになったため、予約では実行しない（登録の残り対策） */
class SyncScheduleWorker(context: Context, params: WorkerParameters) : Worker(context, params) {
    override fun doWork(): Result {
        // 以前の版で登録された予約が発火しても、ここで止まる
        return Result.success()
    }
}
