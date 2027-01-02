package com.mgba.emulator

import android.content.Context
import android.content.SharedPreferences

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
        resetSyncStores(context)
    }

    /**
     * 同期の設定も初期値に戻す（「全てリセット」の確認文が「すべての設定が初期の
     * 値に戻ります」と言う以上、別の保存先にある同期の設定も対象にする）。
     * 同期の設定の保存先は全体設定とは別: CloudSync は "cloud_drive"、NasSync は
     * "nas_smb"、FolderSync は "folder_sync"、同期の間隔などは SyncExtra の
     * "sync_extra"。
     *
     * ただし、アカウント連携そのものは消さない。消すと、設定の初期化を超えて
     * 連携のやり直し（パスワードの入れ直し）が必要になるためで、全体設定側で
     * RetroAchievements のログインを残すのと同じ扱い:
     *   cloud_drive: 接続中の Google アカウントと、その持ち主の控え
     *     （SettingsBackup がバックアップ対象から外している組と同じ）。
     *     トークン自体は端末に保存されていない。
     *   nas_smb: 覚えたサーバー・前回のユーザー名・サーバーの表示名。
     *     パスワード本体は別の保存先 "nas_credentials_secure" に暗号化してあり、
     *     そちらには触らない。サーバー一覧だけ消すと資格情報だけが残るので組で残す。
     *   sync_extra: アカウントごとの予備置き場（"acct|" で始まる鍵）。
     * 同期先フォルダの指定（folder_sync）は資格情報ではないので、初期値（無し）に
     * 戻す。同期の記録（SyncState 等の別の保存先）は設定ではないので対象外。
     */
    private val SYNC_KEEP_CLOUD = setOf("account", "spaceOwner", "pendingSwitchFrom", "accountUnresolved")
    private val SYNC_KEEP_NAS = setOf("servers", "lastUser")
    private const val SYNC_KEEP_NAS_NAME_PREFIX = "name:"
    private const val SYNC_KEEP_EXTRA_PREFIX = "acct|"

    private fun resetSyncStores(context: Context) {
        clearStoreExcept(context, "cloud_drive") { it in SYNC_KEEP_CLOUD }
        clearStoreExcept(context, "nas_smb") { it in SYNC_KEEP_NAS || it.startsWith(SYNC_KEEP_NAS_NAME_PREFIX) }
        clearStoreExcept(context, "folder_sync") { false }
        clearStoreExcept(context, "sync_extra") { it.startsWith(SYNC_KEEP_EXTRA_PREFIX) }
    }

    private fun clearStoreExcept(context: Context, name: String, keep: (String) -> Boolean) {
        val p = context.getSharedPreferences(name, Context.MODE_PRIVATE)
        val e = p.edit()
        for (k in p.all.keys) if (!keep(k)) e.remove(k)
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

    /**
     * 片付けフラグの読み。型違いの値が入っていても落ちず、未実施として扱う
     * （その後の片付けが putBoolean で正しい型へ書き直す）。
     */
    private fun flagDone(p: SharedPreferences, key: String): Boolean =
        runCatching { p.getBoolean(key, false) }.getOrDefault(false)

    fun cleanupOnce(context: Context) {
        turboDefaultsOnce(context)
        cleanupAudio2Once(context)
        val p = GameConfig.globalPrefs(context)
        if (flagDone(p, "cleanup_1_16_5")) return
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
        if (flagDone(p, "cleanup_audio2")) return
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
        if (flagDone(p, "turboDefaults_1_16_9")) return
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
