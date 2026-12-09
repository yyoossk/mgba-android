package com.mgba.emulator

import android.content.Context

/**
 * 設定を初期設定に戻す・使わなくなった設定を片付ける。
 *   ゲーム・セーブ・チート・ゲームごとの設定は別の場所なので、ここでは変わらない。
 */
object SettingsReset {
    /** 戻しても残すもの（ログイン・言語・遊んだ記録など、設定とは言えないもの） */
    private val KEEP = setOf("raUser", "raPassword", "raToken", "raEnabled", "language")

    fun resetAll(context: Context) {
        val p = GameConfig.globalPrefs(context)
        val e = p.edit()
        for (k in p.all.keys) if (k !in KEEP) e.remove(k)
        e.commit()
    }

    /**
     * v1.11.0 で設定の画面から外した項目（中の仕組みの細かい調整で、初期の値のままがいちばん良いもの）。
     * 前に変えていた人も初期の値に戻るよう、1 回だけ消す
     */
    private val REMOVED = listOf("audioMlock", "audioSameCluster", "audioSplitCore", "audioWorker", "underrunDump", "leAudioInfo",
        "btAudioTip", "gameDebugLog", "compatWhyToast", "uiPriority", "tickerAdaptive", "hintGpu", "hintSpike", "gfxWarm",
        "gameState", "uclampMin", "timerSlack", "preUseTimestamp",
        // v1.11.4：音の直しで要らなくなった（いつも決まった値で動かす）
        "audioStretch", "dcCut",
        // v1.16.5：前のボタン合わせ（自動で出していたもの・入れ替えだけを覚えていたもの）の印。今は使わない
        "padSwapDevice2", "padSwapDeviceName2", "padSwapOn", "padCalibrated2", "padCal3Done", "padCal4Done")

    fun cleanupOnce(context: Context) {
        val p = GameConfig.globalPrefs(context)
        if (p.getBoolean("cleanup_1_16_5", false)) return
        val e = p.edit()
        for (k in REMOVED) e.remove(k)
        e.putBoolean("cleanup_1_16_5", true).apply()
    }
}
