package com.mgba.emulator

import android.app.ActivityManager
import android.content.Context
import android.os.Build

/**
 * 端末の性能に合わせて音質・画質を自動で決める（設定「音質・画質を自動で決める」）。
 *   2 = 余裕がある端末：音は sinc（いちばん正確）、GBA は GPU で 2 倍の細かさで描く
 *   1 = ふつう：音は 3 次の補間、描き方はふつう
 *   0 = 余裕がない：どちらも軽い方式
 * 遊んでいて計算が重かったら、次からは 1 段下げる（その端末で覚えておく）
 */
object AutoQuality {
    fun deviceTier(context: Context): Int {
        val cores = Runtime.getRuntime().availableProcessors()
        val ram = runCatching {
            val mi = ActivityManager.MemoryInfo()
            context.getSystemService(ActivityManager::class.java)?.getMemoryInfo(mi)
            mi.totalMem
        }.getOrDefault(0L)
        val gb = 1024L * 1024 * 1024
        val pc = if (Build.VERSION.SDK_INT >= 31) Build.VERSION.MEDIA_PERFORMANCE_CLASS else 0
        return when {
            pc >= 33 || (cores >= 8 && ram >= 6 * gb) -> 2
            pc >= 30 || (cores >= 6 && ram >= 4 * gb) -> 1
            else -> 0
        }
    }

    /** 今使う段（端末の段と、重かったときに下げた上限の小さいほう） */
    fun tier(context: Context, global: android.content.SharedPreferences): Int =
        minOf(deviceTier(context), global.getInt("aqCap", 2))

    fun audioInterp(tier: Int) = when (tier) { 2 -> "4"; 1 -> "3"; else -> "0" }
    /** GBA を GPU で描く倍率：余裕がある端末なら、画面の大きさに合わせていちばん細かく（2〜4 倍） */
    fun hwScale(context: Context, tier: Int): String {
        if (tier < 2) return "0"
        val dm = context.resources.displayMetrics
        val long = maxOf(dm.widthPixels, dm.heightPixels)
        val short = minOf(dm.widthPixels, dm.heightPixels)
        val fit = minOf(long / 240, short / 160)
        return fit.coerceIn(2, 4).toString()
    }

    /** HDR か広い色に対応した画面か */
    fun wideScreen(context: Context): Boolean = runCatching {
        val d = context.getSystemService(android.hardware.display.DisplayManager::class.java)?.getDisplay(android.view.Display.DEFAULT_DISPLAY)
        d != null && (d.isHdr || d.isWideColorGamut || (d.hdrCapabilities?.supportedHdrTypes?.isNotEmpty() == true))
    }.getOrDefault(false)

    /** 重かった：次からは 1 段下げる */
    fun lower(global: android.content.SharedPreferences, current: Int) {
        if (current > 0) global.edit().putInt("aqCap", current - 1).apply()
    }
}
