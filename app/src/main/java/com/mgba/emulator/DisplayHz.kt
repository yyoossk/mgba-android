package com.mgba.emulator

import android.content.Context
import android.view.Choreographer

/**
 * 画面の本当の速さを測る（v1.14.4）。RetroArch の「推定リフレッシュレート」と同じ考え方：
 * 端末が言う速さ（60Hz・120Hz）と実際の速さが少し違うことがあり、ずれたまま画面に合わせて進めると音が途切れる。
 * アプリを起動した直後に 3 秒ほど、画面が切り替わる間隔を測って覚える（画面の設定ごと）。
 */
object DisplayHz {
    private fun key(context: Context): String {
        @Suppress("DEPRECATION")
        val d = runCatching { (context.getSystemService(Context.WINDOW_SERVICE) as android.view.WindowManager).defaultDisplay }.getOrNull()
        val m = d?.mode
        return "measuredHz_${m?.physicalWidth}x${m?.physicalHeight}_${Math.round((m?.refreshRate ?: 0f) * 100)}"
    }

    /** 測った速さ（測っていなければ null） */
    fun measured(context: Context): Float? {
        val v = runCatching { GameConfig.globalPrefs(context).getFloat(key(context), 0f) }.getOrDefault(0f)
        return if (v > 20f) v else null
    }

    /** 測る（画面の流れで。3 秒・はずれ値は除く） */
    fun measure(context: Context) {
        val k = key(context)
        val times = ArrayList<Long>(400)
        val start = System.nanoTime()
        val cb = object : Choreographer.FrameCallback {
            override fun doFrame(t: Long) {
                times += t
                if (t - start < 3_000_000_000L && times.size < 400) {
                    Choreographer.getInstance().postFrameCallback(this)
                    return
                }
                if (times.size < 60) return
                val d = (1 until times.size).map { (times[it] - times[it - 1]).toDouble() }.sorted()
                // 真ん中の 60% だけで平均（取りこぼし・重なりを除く）
                val mid = d.subList(d.size / 5, d.size * 4 / 5)
                val hz = (1e9 / mid.average()).toFloat()
                if (hz in 20f..250f) GameConfig.globalPrefs(context).edit().putFloat(k, hz).apply()
            }
        }
        Choreographer.getInstance().postFrameCallback(cb)
    }
}
