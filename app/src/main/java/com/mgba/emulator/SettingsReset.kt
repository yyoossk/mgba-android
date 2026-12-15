package com.mgba.emulator

import android.content.Context

/**
 * 設定を初期設定に戻す・使わなくなった設定を片付ける。
 *   ゲーム・セーブ・チート・ゲームごとの設定は別の場所なので、ここでは変わらない。
 */
object SettingsReset {
    /** 戻しても残すもの（ログイン・言語・遊んだ記録など、設定とは言えないもの） */
    private val KEEP = setOf("raUser", "raPassword", "raToken", "raEnabled", "language")

    /** そのキーが「戻しても残すもの」か（項目ごとのリセットでも同じ扱いにするため） */
    fun isKept(key: String): Boolean = key in KEEP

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
        turboDefaultsOnce(context)
        cleanupAudio2Once(context)
        val p = GameConfig.globalPrefs(context)
        if (p.getBoolean("cleanup_1_16_5", false)) return
        val e = p.edit()
        for (k in REMOVED) e.remove(k)
        e.putBoolean("cleanup_1_16_5", true).apply()
    }

    /**
     * v1.16.18 で音の出し方を RetroArch と同じ形に作り替えたときに使わなくなった設定。
     * 画面からも消えたので、保存してある値も 1 回だけ消す（残っていても読まれない）
     */
    private val REMOVED_AUDIO2 = listOf(
        "audioInterp", "audioStereo", "audioNormalize", "audioBass", "audioCrossfeed",
        "eqPreset", "eqLow", "eqMid", "eqHigh", "denoise", "reverb", "eqPerRoute",
        "softLimit", "interpAutoLight", "fxAutoLightAudio", "lowPass", "volumeRamp",
        "audioPlc", "drcClock", "drc", "audioAuto", "audioStartBoost", "saveBoost",
        "audioShrink", "reopenFade", "exclusiveRetry", "audioBackendFallback", "audioBackend",
        "audioFloat", "audioSpatial", "audioProMode", "usbAudioFast", "audioCbBursts",
        "audioLearn", "audioExtras", "audioHeavyLearn",
        "audioFixDevice", "audioPowerSaveLow", "lowLatency", "extDisplayAv", "rewindSound",
        "drcAlways", "drcOutput", "huc3Beep", "powerSaveAudio")

    private fun cleanupAudio2Once(context: Context) {
        val p = GameConfig.globalPrefs(context)
        if (p.getBoolean("cleanup_audio2", false)) return
        val e = p.edit()
        for (k in REMOVED_AUDIO2) e.remove(k)
        // 出力先ごとに覚えていた値（音の学習・出力先ごとのイコライザー）
        for (k in p.all.keys) if (k.startsWith("audioLearn_") || k.startsWith("eq@")) e.remove(k)
        e.putBoolean("cleanup_audio2", true).apply()
    }

    /*
     * v1.16.9：X ＝ A の連射・Y ＝ B の連射に、保存してある割り当て（全体・コントローラーごと）も合わせる（1 回だけ）。
     *   前の版で保存した割り当てでは、連射の欄が空だったり、X・Y がほかの操作（前の版の入れ替え・合わせ直し）に付いていたりして、
     *   X・Y を押しても連射にならなかった
     */
    private fun turboDefaultsOnce(context: Context) {
        val p = GameConfig.globalPrefs(context)
        if (p.getBoolean("turboDefaults_1_16_9", false)) return
        val e = p.edit()
        val x = android.view.KeyEvent.KEYCODE_BUTTON_X
        val y = android.view.KeyEvent.KEYCODE_BUTTON_Y
        val prefixes = listOf("key_") + (p.getStringSet("padProfiles", emptySet()) ?: emptySet()).map { "kp_${it}_" }
        for (pre in prefixes) {
            for (a in KeyMap.Action.values()) {
                val cur = p.getString(pre + a.name, null) ?: continue // 保存していなければ初期の割り当て（X・Y は連射）
                val codes = cur.split(',').mapNotNull { it.trim().toIntOrNull() }
                val want = when (a) {
                    KeyMap.Action.TURBO_A -> (codes - y + x).distinct()
                    KeyMap.Action.TURBO_B -> (codes - x + y).distinct()
                    else -> codes - x - y
                }
                if (want != codes) e.putString(pre + a.name, want.joinToString(","))
            }
            // 連射の欄を一度も保存していない割り当てで、ほかの操作だけ保存してある場合も、初期の割り当てが使われる
        }
        e.putBoolean("turboDefaults_1_16_9", true).apply()
    }
}
