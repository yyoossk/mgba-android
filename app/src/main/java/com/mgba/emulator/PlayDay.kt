package com.mgba.emulator

import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Locale
import java.util.TimeZone

/**
 * プレイ時間の日別集計のための純粋な計算（Android に依存しないのでホスト側でも検証できる）。
 *
 * 日の区切りは端末のローカルタイムゾーン（[Calendar] の既定）で決める。履歴画面
 * （HistoryActivity.dayStart）が Calendar で日の始まりを求めるのと同じ流儀。
 * 鍵は "yyyy-MM-dd" 形式で、文字列の大小比較がそのまま日付の前後になる。
 */
object PlayDay {

    /** 日別の記録を残す日数（今日を含めてこの日数より古い日は書き込み時に消す） */
    const val KEEP_DAYS = 35

    /** その時刻が属する日の鍵（"yyyy-MM-dd"、端末のローカル日付） */
    fun keyFor(timeMs: Long, tz: TimeZone = TimeZone.getDefault()): String {
        val fmt = SimpleDateFormat("yyyy-MM-dd", Locale.US)
        fmt.timeZone = tz
        return fmt.format(java.util.Date(timeMs))
    }

    /** その時刻が属する日の始まり（ローカル 0 時）のミリ秒 */
    fun dayStart(timeMs: Long, tz: TimeZone = TimeZone.getDefault()): Long {
        val c = Calendar.getInstance(tz)
        c.timeInMillis = timeMs
        c.set(Calendar.HOUR_OF_DAY, 0)
        c.set(Calendar.MINUTE, 0)
        c.set(Calendar.SECOND, 0)
        c.set(Calendar.MILLISECOND, 0)
        return c.timeInMillis
    }

    /** 次の日の始まり（ローカル 0 時）。夏時間で 1 日が 24 時間ちょうどでない日も Calendar が吸収する */
    private fun nextDayStart(timeMs: Long, tz: TimeZone): Long {
        val c = Calendar.getInstance(tz)
        c.timeInMillis = dayStart(timeMs, tz)
        c.add(Calendar.DAY_OF_YEAR, 1)
        return c.timeInMillis
    }

    /**
     * 区間 [startMs, endMs) を日の境界で割る。戻り値は（日の鍵, その日に属するミリ秒）の並びで、
     * 合計は必ず endMs - startMs と一致する。endMs <= startMs なら空。
     */
    fun split(startMs: Long, endMs: Long, tz: TimeZone = TimeZone.getDefault()): List<Pair<String, Long>> {
        if (endMs <= startMs) return emptyList()
        val out = ArrayList<Pair<String, Long>>()
        var cur = startMs
        while (cur < endMs) {
            val segEnd = minOf(nextDayStart(cur, tz), endMs)
            out += keyFor(cur, tz) to (segEnd - cur)
            cur = segEnd
        }
        return out
    }

    /**
     * 残してよい最も古い日の鍵。[KEEP_DAYS] 日分（今日を含む）を残すので、
     * これより小さい鍵（= 古い日）は消してよい。鍵は "yyyy-MM-dd" なので文字列比較で判定できる。
     */
    fun cutoffKey(nowMs: Long, tz: TimeZone = TimeZone.getDefault()): String {
        val c = Calendar.getInstance(tz)
        c.timeInMillis = dayStart(nowMs, tz)
        c.add(Calendar.DAY_OF_YEAR, -(KEEP_DAYS - 1))
        return keyFor(c.timeInMillis, tz)
    }
}
