package com.mgba.emulator

import android.content.Context
import android.content.SharedPreferences
import android.view.KeyEvent

/**
 * 設定の読み出し。
 *   共通の設定 : SharedPreferences "prefs_v2"（設定画面）
 *   ゲームごと : SharedPreferences "game_<セーブ名>"。値が空なら共通の設定に従う
 */
class GameConfig(private val context: Context, val store: RomStore, val romName: String) {
    /** 元のままの ROM か（アプリの索引で中身が一致し、パッチも当てていない）。違えば改造 ROM とみなす（v1.9.2） */
    private val officialRom: Boolean by lazy {
        runCatching {
            store.patchesFor(romName).isEmpty() &&
                store.listRoms().firstOrNull { it.name == romName }?.let { RomIdent.exactName(context, it) } != null
        }.getOrDefault(false)
    }
    private fun romOfficial() = officialRom



    val global: SharedPreferences = globalPrefs(context)
    val game: SharedPreferences = gamePrefs(context, store, romName)

    /** 起動し直すときに一時的に変える設定（止まったときの自動の試し直し）。ゲームの設定より先に見る */
    var overrides: Map<String, String> = emptyMap()

    /** 互換性の表（CompatTable）で見つかった、このゲームの既定。ゲームの設定がないときに使う */
    var known: Map<String, String> = emptyMap()

    /** 画面効果の番号。既定は「なし」（ドットのまま。拡大の効果で絵がおかしく見えるため）。「自動」を選んだときは端末の性能に合わせる（余裕あり：2 段の高精細拡大、ふつう：xBR、余裕なし：なし） */
    fun screenEffect(): Int {
        val v = str("screenEffect", "0")
        if (v != "auto") return v.toIntOrNull() ?: 0
        if (!bool("autoQuality", true)) return 0
        return when (AutoQuality.tier(context, global)) { 2 -> 8; 1 -> 7; else -> 0 }
    }

    /** 互換性モード（ゲームのメニューから 1 タップ）：速さ・見た目より、正しく動くことを優先する設定 */
    private val compatOn: Boolean get() = game.getString("compatMode", "") == "1"

    /** 文字列の設定（一時的な設定 → 互換性モード → ゲームの設定 → 互換性の表 → 共通の設定 → 既定値の順） */
    fun str(key: String, def: String): String {
        overrides[key]?.let { return it }
        if (compatOn) COMPAT_MODE[key]?.let { return it }
        val g = game.getString(key, null)
        if (!g.isNullOrEmpty()) return g
        known[key]?.let { return it }
        return runCatching { global.getString(key, null) }.getOrNull() ?: def
    }

    fun int(key: String, def: Int): Int = str(key, def.toString()).toIntOrNull() ?: def

    /** オン・オフの設定（ゲームの設定は "1" / "0" / ""＝共通に従う） */
    fun bool(key: String, def: Boolean): Boolean {
        when (overrides[key]) {
            "1" -> return true
            "0" -> return false
        }
        if (compatOn) when (COMPAT_MODE[key]) {
            "1" -> return true
            "0" -> return false
        }
        when (game.getString(key, null)) {
            "1" -> return true
            "0" -> return false
        }
        when (known[key]) {
            "1" -> return true
            "0" -> return false
        }
        return runCatching { global.getBoolean(key, def) }.getOrDefault(def)
    }

    /** mGBA に渡す設定を作る */
    fun nativeConfig(gameCode: String = "", refreshRate: Float = 60f): Pair<Array<String>, Array<String>> {
        val k = ArrayList<String>()
        val v = ArrayList<String>()
        fun put(key: String, value: String) {
            k += key
            v += value
        }
        put("useBios", "1")
        // BIOS の起動画面：ゲームごとの設定があればそれ。なければ「BIOS があれば出す」（BIOS がなければ出しようがない）
        val skip = when (game.getString("skipBios", null)) {
            "1" -> true
            "0" -> false
            else -> when (str("bootScreen", "auto")) {
                "skip" -> true
                else -> false
            }
        }
        put("skipBios", if (skip) "1" else "0")
        for (b in RomStore.Bios.values()) {
            val f = store.biosFile(b)
            if (f.exists() && bool("useBiosFile", true)) put(b.configKey, f.absolutePath)
            // 自由に使える BIOS・起動 ROM（Cult-of-GBA BIOS・SameBoy、MIT ライセンス）。本物を入れていないときだけ
            else if (bool("openBios", false)) OpenBios.file(context, b)?.let { put(b.configKey, it.absolutePath) }
        }
        put("idleOptimization", str("idleOptimization", "detect"))
        // 反対向きの同時押し：mGBA には「両方とも入れる」で渡し、アプリの側で決める（socd）
        put("allowOpposingDirections", if (str("socd", if (bool("allowOpposingDirections", false)) "allow" else "last") == "cancel") "0" else "1")
        put("gba.audioHle", if (bool("audioHle", false)) "1" else "0")
        if (game.getBoolean("gbPlayer", false)) put("gba.forceGbp", "1")

        // GB の機種
        //   ゲームの設定で決めたとき：どのソフトでもこの機種で動かす
        //   決めていないとき：共通の設定の機種（既定はゲームボーイカラー。拡張子が .gb でも GBC で動かす）。
        //     GBC 専用のソフトは GBC でしか動かないので、GBA を選んだとき以外はそのまま GBC
        val model = str("gbModel", "")
        val effModel = model.ifEmpty { runCatching { global.getString("gbDefaultModel", "CGB") }.getOrNull()?.takeIf { it.isNotEmpty() } ?: "CGB" }
        if (model.isNotEmpty()) {
            for (key in listOf("gb.model", "sgb.model", "cgb.hybridModel", "cgb.sgbModel")) put(key, model)
            // GBC 専用のソフトは GBC・GBA でしか動かない（本物の SGB・GB に差すと「カラー専用」の画面になる）ので、そのほかの機種を選んでも GBC のまま（v1.16.4）
            put("cgb.model", if (model == "AGB") "AGB" else "CGB")
        } else {
            val def = effModel
            for (key in listOf("gb.model", "sgb.model", "cgb.hybridModel", "cgb.sgbModel")) put(key, def)
            if (def == "AGB") put("cgb.model", "AGB")
        }
        put("sgb.borders", if (bool("sgbBorders", true)) "1" else "0")
        put("gb.colors", str("gbColors", "0"))
        // 白黒の色：ゲームの設定で決めていなければ、ゲームボーイはふつうのモノクロ（緑っぽい）、ポケットはポケットの見た目（灰色）
        // スーパーゲームボーイは、SGB に対応していないソフトでも本物と同じ「1-A」の色（v1.16.4）
        put("android.gbPalette", str("gbPalette", "").ifEmpty { when (effModel) { "DMG" -> "1"; "MGB" -> "2"; "SGB", "SGB2" -> "16"; else -> "-1" } })
        // v1.11.12：GBC・GBA の本体を選んだときは、白黒のソフトも本物の GBC と同じように色づけする（白黒の色・色の表を自分で選んでいないとき）。
        //   1 = GBC、2 = GBA（液晶の色の式を本体に合わせるため）
        val colorizeModel = effModel == "CGB" || effModel == "AGB" || effModel == "SCGB"
        put("android.cgbColorize", if (colorizeModel && str("gbPalette", "").isEmpty() && str("gbColors", "0") == "0") (if (effModel == "AGB") "2" else "1") else "0")
        // ほかの機種でもスーパーゲームボーイの外側の枠を出す
        put("android.sgbBorderAny", if (bool("sgbBorderAny", false)) "1" else "0")
        // ゲームボーイカラーで動かすときは、スーパーゲームボーイ対応のソフトを「スーパーゲームボーイ＋カラー」（mGBA の SCGB）で動かす。
        // 色はカラーのまま、ゲームが送ってくる枠をその場で描くので、途中で枠が変わるソフトもそのとおりに変わる
        if (bool("sgbBorderAny", false) && effModel == "CGB") {
            // GBC に対応していない（白黒と SGB だけの）ソフトは、SCGB にすると起動画面を飛ばしたときに mGBA の中で白黒の機種に変わり、
            // SGB の働きがなくなって枠が出なかった。こちらは本物のスーパーゲームボーイで動かす（枠も SGB の色も出る。v1.11.12）
            put("sgb.model", "SGB")
            // GBC にも SGB にも対応したソフト（ピカチュウなど）も、同じように枠をその場で描く（v1.9.1）
            if (model.isEmpty()) put("cgb.sgbModel", "SCGB")
            put("sgb.borders", "1")
        }
        // 自分で選んだ枠があるゲームは、スーパーゲームボーイの枠は出さない（枠が二重にならないように）
        if (game.getString("customBorder", "").orEmpty().isNotEmpty()) {
            put("sgb.borders", "0")
            put("android.sgbBorderAny", "0")
        }

        // セーブ・周辺機器・時計
        // overrides.ini（取り込んだもの）の設定。ゲームの設定で決めたものが優先
        val ov = Overrides.find(store.overridesFile(), gameCode)
        val saveType = (overrides["saveType"] ?: game.getString("saveType", "-1") ?: "-1").let { if (it == "-1") known["saveType"] ?: it else it }
        put("android.savetype", if (saveType == "-1" && ov?.saveType != null) ov.saveType.toString() else saveType)
        // カートリッジまわりの互換性
        put("android.gbMbc", game.getString("gbMbc", "-1")?.ifEmpty { "-1" } ?: "-1")
        game.getString("flashId", "")?.takeIf { it.isNotEmpty() }?.let { put("android.flashId", it) }
        put("android.romPad", str("romPad", "").let { if (it == "none") "" else it })
        put("android.repairHeader", if (bool("repairHeader", true)) "1" else "0")
        put("android.rtcAlign", if (bool("rtcAlign", false)) "1" else "0")
        put("android.saveTiming", if (bool("saveTiming", false)) "1" else "0")
        // オーバークロック（%）・スプライトの数の上限をなくす（見た目だけ）
        put("android.overclock", str("overclock", "100"))
        put("android.noSpriteLimit", if (bool("noSpriteLimit", false)) "1" else "0")
        var hw = ov?.hardware ?: 0
        if (game.getBoolean("hwRumble", false) || known["hwRumble"] == "1") hw = hw or NativeLib.HW_RUMBLE
        if (game.getBoolean("hwTilt", false)) hw = hw or NativeLib.HW_TILT
        if (game.getBoolean("hwGyro", false)) hw = hw or NativeLib.HW_GYRO
        if (game.getBoolean("hwLight", false)) hw = hw or NativeLib.HW_LIGHT_SENSOR
        put("android.hardware", hw.toString())
        put("android.rtcMode", if (game.getBoolean("rtcForce", false) || known["rtcForce"] == "1") "1" else "0")
        put("android.rtcOffsetMs", rtcOffsetMs().toString())

        // 遅延・速さ
        put("android.runAhead", str("runAhead", "0"))
        put("android.rewind", if (bool("rewind", false)) "1" else "0")
        put("android.rewindSeconds", str("rewindSeconds", "30"))
        put("android.lateLatch", if (bool("lateLatch", true)) "1" else "0")
        // 音質・画質を自動で決める（端末の性能に合わせる。ゲームごとに決めてあればそちら）
        val auto = bool("autoQuality", true)
        val tier = if (auto) AutoQuality.tier(context, global) else -1
        // GBA を GPU で描くのは、設定で選んだときだけ（音質・画質の自動では使わない。端末によっては画面が真っ黒になるため）
        val hwScale = str("hwScale", "0")
        if (bool("threadedVideo", false) && (hwScale.toIntOrNull() ?: 0) <= 0) put("threadedVideo", "1")
        put("android.hwScale", hwScale)
        if (bool("frameRateAlways", false)) put("android.frameRateAlways", "1")
        // 画面に出す方式（既定は Vulkan。使えない端末は自動で OpenGL）
        // 「自動」は、最初に測って決めたほう（まだなら Vulkan で始めて測る）
        put("android.renderer", str("renderer", "auto").let { if (it == "auto") (runCatching { global.getString("rendererPicked", null) }.getOrNull() ?: "vulkan") else it })
        // 音：端末のそのままの周波数で出す（違うと Android の中で変換されて遅れる）。プロ用の低遅延の音に対応していればバッファを最小に
        val am = context.getSystemService(android.media.AudioManager::class.java)
        am?.getProperty(android.media.AudioManager.PROPERTY_OUTPUT_SAMPLE_RATE)?.toIntOrNull()?.let { put("android.audioRate", it.toString()) }
        val pro = context.packageManager.hasSystemFeature(android.content.pm.PackageManager.FEATURE_AUDIO_PRO)
        // USB の DAC・イヤホンは遅れが小さく安定しているので、バッファを最小にする
        // v1.5.2：バッファを最小（1 回分）にするとビリビリと途切れる端末が多かったので、プロ用・USB でも 2 回分、ふつうは 3 回分
        put("android.audioBursts", if ((pro && bool("audioProMode", true)) || (bool("usbAudioFast", true) && AudioRoute.isUsb(context))) "2" else "3")
        put("android.ffAudio", if (bool("turboSound", true)) "1" else "0") // ターボ中も音を出す（設定で消せる）
        // 音の加工：補間の方式・ステレオ・音量そろえ・低音・ヘッドホン向けの広がり
        put("android.audioInterp", if (auto && game.getString("audioInterp", "").isNullOrEmpty()) "0" else str("audioInterp", "0")) // v1.5.2：自動は mGBA そのままの音（独自の変換はビリビリの元になっていた）
        put("android.audioStereo", str("audioStereo", "0"))
        put("android.audioNormalize", if (bool("audioNormalize", false)) "1" else "0")
        put("android.audioBass", str("audioBass", "0"))
        put("android.audioCrossfeed", if (bool("audioCrossfeed", false)) "1" else "0")
        // 第24弾：イコライザー・ノイズ除去・リバーブ・GBA の音を細かく・8bit の音をなめらかに・浮動小数点・立体音響・ハイレゾ
        val eq = when (str("eqPreset", "flat")) {
            "bass" -> Triple(6, 0, 0)
            "clear" -> Triple(-2, 0, 4)
            "vocal" -> Triple(-2, 3, 1)
            "earphone" -> Triple(3, -1, 2)
            "speaker" -> Triple(-4, 2, 2)
            "custom" -> Triple(int("eqLow", 0), int("eqMid", 0), int("eqHigh", 0))
            else -> Triple(0, 0, 0)
        }
        put("android.eqLow", eq.first.toString())
        put("android.eqMid", eq.second.toString())
        put("android.eqHigh", eq.third.toString())
        put("android.denoise", if (bool("denoise", false)) "1" else "0")
        put("android.reverb", str("reverb", "0"))
        val autoHi = auto && tier >= 2
        put("android.gbaHiRes", if (bool("gbaHiRes", autoHi)) "1" else "0")
        put("android.dsSmooth", if (bool("dsSmooth", autoHi)) "1" else "0")
        put("android.audioFloat", if (bool("audioFloat", autoHi)) "1" else "0")
        put("android.audioSpatial", if (bool("audioSpatial", true)) "1" else "0")
        // v1.16.2：ハイレゾの周波数は、設定で入れたときだけ（RetroArch と同じく端末のそのままの周波数が既定。
        //   高い周波数では音のたまりの量（フレーム数）が足りなくなり、途切れの元になっていた）
        if (bool("hiResRate", false)) AudioRoute.hiResRate(context)?.let { put("android.audioRate", it.toString()) }
        // 画面効果（自動なら端末の性能に合わせて高精細の拡大）・120Hz の間の絵
        put("android.screenEffect", screenEffect().toString())
        put("android.frameInterp", if (bool("frameInterp", false) && refreshRate >= 110f) "1" else "0")
        // 電池セーブを一時ファイル → 入れ替えで安全に書く
        put("android.safeSave", if (bool("safeSave", true)) "1" else "0")
        // 色：GBC の起動時のボタンで色を選ぶ・SGB の色を覚えて使う・液晶の色の種類
        put("android.gbcBootCombo", if (bool("gbcBootCombo", true)) "1" else "0")
        put("android.sgbRemember", if (bool("sgbRemember", false)) "1" else "0")
        put("android.colorTarget", str("colorTarget", "0"))
        put("android.colorTone", str("colorTone", "0"))
        put("android.colorFormula", str("colorFormula", "5"))
        put("android.avSync", if (bool("avSync", true)) "1" else "0")
        put("android.audioBluetooth", if (AudioRoute.isBluetooth(context)) "1" else "0")
        put("android.threadBoost", if (bool("threadBoost", true)) "1" else "0")
        put("android.vsyncTimed", if (bool("vsyncTimed", false)) "1" else "0")
        // 第19弾：ランアヘッドの 2 本目を同時に・見せない絵は描かない・重い場面を覚える・半フレーム入力
        put("android.aheadParallel", if (bool("aheadParallel", true)) "1" else "0")
        put("android.aheadSkipDraw", if (bool("aheadSkipDraw", true)) "1" else "0")
        put("android.heavyScenes", if (bool("heavyScenes", true)) "1" else "0")
        put("android.halfFrameInput", if (bool("halfFrameInput", false)) "1" else "0")
        put("android.vsyncPacing", if (bool("vsyncPacing", true)) "1" else "0")
        put("android.dirtyUpload", if (bool("dirtyUpload", true)) "1" else "0")
        put("android.ahb", if (bool("ahb", true)) "1" else "0")
        put("android.lowLatency", if (bool("lowLatency", false)) "1" else "0")
        put("android.bigCores", if (bool("bigCores", true)) "1" else "0")

        // 互換性
        if (game.getBoolean("vbaBugCompat", false)) put("android.vbaBugCompat", "1")
        if (game.getBoolean("mirroring", false)) put("android.mirroring", "1")
        // 待機ループ：ゲームの設定 → 取り込んだ overrides.ini → 前に見つけたもの（設定「見つけた待機ループを覚える」）
        val idle = (game.getString("idleLoop", "") ?: "").trim().removePrefix("0x").ifEmpty { ov?.idleLoop ?: "" }
            .ifEmpty { if (bool("rememberIdle", true) && str("idleOptimization", "detect") == "detect") game.getString("idleLoopAuto", "") ?: "" else "" }
        if (idle.isNotEmpty()) put("android.idleLoop", idle)
        if (game.getBoolean("printer", false)) put("android.printer", "1")
        val dolphin = (game.getString("dolphinHost", "") ?: "").trim()
        if (dolphin.isNotEmpty()) put("android.dolphin", dolphin)

        // ランアヘッド（2 つ目の mGBA で先読みする方式は 1〜4 フレーム）
        val ra = int("runAhead", 0)
        if (ra < 0) {
            // 自動：ボタンを押してから画面が変わるまでを裏で測って決める
            put("android.runAhead", "0")
            if (bool("runAheadInstance", false)) {
                put("android.aheadFrames", "1")
                put("android.autoRunAhead", "2")
                put("android.autoRunAheadLimit", "4")
            } else {
                put("android.autoRunAhead", "1")
                put("android.autoRunAheadLimit", "2")
            }
        } else if (bool("runAheadInstance", false) && ra > 0) {
            put("android.aheadFrames", ra.toString())
            put("android.runAhead", "0")
        }

        // 音
        put("android.gain", str("audioGain", "100"))
        put("android.lowPass", str("lowPass", "0"))
        if (bool("drc", false)) put("android.drc", "1")
        if (bool("audioAuto", true)) put("android.audioAuto", "1")
        // 音の出し方・途切れ対策（第25弾）
        put("android.audioBackend", str("audioBackend", "0"))
        put("android.audioStretch", "0") // v1.11.4：設定から外した（2% の伸び縮みで音程が変わり、プツッと鳴っていた。速さ合わせは DRC だけ）
        put("android.audioPlc", if (bool("audioPlc", true)) "1" else "0")
        put("android.fxAutoLight", if (bool("fxAutoLight", true)) "1" else "0")
        // 音のブツブツ（第26弾）
        put("android.slowSound", if (bool("slowSound", true)) "1" else "0")
        put("android.rewindSound", if (bool("rewindSound", false)) "1" else "0")
        put("android.dcCut", "1") // v1.11.4：いつもオン（本物の本体の出力のコンデンサーと同じ。切ると GB の音にノイズのような揺れが出る）
        put("android.audioStartBoost", if (bool("audioStartBoost", true)) "1" else "0")
        put("android.drcAlways", if (bool("drcAlways", true)) "1" else "0")
        put("android.audioWatchdog", if (bool("audioWatchdog", true)) "1" else "0")
        // 音の診断（共通設定のスイッチ。オンの間だけ記録し、Download/mGBA の audio_diag.txt に出す）
        put("android.audioDiag", if (bool("audioDiagLog", false)) "1" else "0")
        put("android.audioWorker", if (bool("audioWorker", false)) "1" else "0")
        put("android.saveBoost", if (bool("saveBoost", true)) "1" else "0")
        if (bool("usbBitPerfect", false) && android.os.Build.VERSION.SDK_INT >= 34 && AudioRoute.isUsb(context)) put("android.audioUsageMedia", "1")
        if (bool("audioFixDevice", false)) AudioRoute.currentDeviceId(context)?.let { put("android.audioDeviceId", it.toString()) }
        put("android.vkPresent", str("vkPresent", "0"))
        // 遅延（第26弾）
        put("android.preemptive", if (bool("preemptive", false)) "1" else "0")
        put("android.lcdOverdrive", str("lcdOverdrive", "0"))
        put("android.presentTime", if (bool("presentTime", false)) "1" else "0")
        put("android.vkPresentWait", if (bool("vkPresentWait", false)) "1" else "0")
        put("android.netRedundant", if (bool("netRedundant", true)) "1" else "0")
        put("android.netDualPath", if (bool("netDualPath", false)) "1" else "0")
        put("android.uclampMin", str("uclampMin", "512"))
        put("android.damageRegion", if (bool("damageRegion", true)) "1" else "0")
        // 第28弾：音
        put("android.drcClock", if (bool("drcClock", true)) "1" else "0")
        put("android.saveAsync", if (bool("saveAsync", true)) "1" else "0")
        put("android.rewindThread", if (bool("rewindThread", true)) "1" else "0")
        put("android.glBinCache", if (bool("glBinCache", true)) "1" else "0")
        put("android.audioShrink", if (bool("audioShrink", true)) "1" else "0")
        put("android.interpAutoLight", if (bool("interpAutoLight", true)) "1" else "0")
        put("android.underrunDump", if (bool("underrunDump", false)) "1" else "0")
        // 第29弾
        for ((key29, def29) in listOf("romPrefault" to true, "hintSpike" to true, "audioEarly" to true, "gfxWarm" to true, "audioSameCluster" to true,
                "drcOutput" to true, "softLimit" to true, "reopenFade" to true, "rbTimeSync" to true,
                "badHeaderSkipBios" to true, "timerSlack" to true, "audioBackendFallback" to true, "audioMlock" to true, "hintGpu" to true, "fxAutoLightAudio" to true,
                "huc3Beep" to true, "volumeRamp" to true, "netQuickAck" to true,
                "rbMesh" to true, "rbSgbMulti" to true, "rbResimSkipDraw" to true, "rbStallSmooth" to true,
                "exclusiveRetry" to true)) {
            put("android.$key29", if (bool(key29, def29)) "1" else "0")
        }
        put("android.reportDir", java.io.File(context.getExternalFilesDir(null) ?: context.filesDir, "reports").absolutePath)
        // 第27弾：遅延
        put("android.vsyncTimeline", if (bool("vsyncTimeline", true)) "1" else "0")
        put("android.hintNoPowerEff", if (bool("hintNoPowerEff", true)) "1" else "0")
        put("android.netDscp", if (bool("netDscp", true)) "1" else "0")
        put("android.netSmallSndBuf", if (bool("netSmallSndBuf", true)) "1" else "0")
        put("android.preUseTimestamp", if (bool("preUseTimestamp", true)) "1" else "0")
        put("android.vkPresentFence", if (bool("vkPresentFence", true)) "1" else "0")
        put("android.vkCachePath", java.io.File(context.cacheDir, "vk_pipeline.bin").absolutePath)
        game.getString("inputReadLine", null)?.let { put("android.inputReadLine", it) }
        // 互換性（第25弾）
        put("android.gbaPrefetch", str("gbaPrefetch", "-1"))
        if (bool("noHaltBug", false)) put("android.noHaltBug", "1")
        // 改造 ROM の互換性（v1.9.2）：元のままの ROM（索引で中身が一致し、パッチも当てていない）かを伝える。
        // 違えば改造 ROM とみなし、ポケモンの改造 ROM は全地域で Flash 128KB＋時計にする
        put("android.romOfficial", if (romOfficial()) "1" else "0")
        // 電池セーブを最大に：決めていなければ、改造 ROM（元のままでない ROM）では自動で広げる（容量を増やした改造ソフト向け。v1.9.2）
        if (bool("gbSramMax", !romOfficial())) put("android.gbSramMax", "1")
        put("android.rtcSpeed", str("rtcSpeed", "100"))
        put("android.sleepMode", if (bool("sleepMode", true)) "1" else "0")
        put("android.gameDebugLog", if (bool("gameDebugLog", true)) "1" else "0")
        // 第26弾：メモリーの初期値・BIOS の起動画面を先に済ませる・時計のタイムゾーンを固定
        put("android.gbRamInit", str("gbRamInit", "0"))
        put("android.gbaRamInit", str("gbaRamInit", "0"))
        if (bool("biosFast", false)) put("android.biosFast", "1")
        if (bool("barcodeBoy", false)) put("android.barcodeBoy", "1")
        // 第28弾：GBA の汎用モードの周辺機器（1 = ソウルドールアダプタ、2 = マルチプラストオン、3 = AGB-006）
        str("gbaGpioDevice", "0").takeIf { it != "0" }?.let { dev ->
            put("android.gbaGpioDevice", dev)
            put("android.soulDollPath", java.io.File(java.io.File(context.filesDir, "souldoll").apply { mkdirs() }, romName.replace(Regex("[^A-Za-z0-9._-]"), "_") + ".bin").absolutePath)
            put("android.mposId", game.getString("mposId", "0") ?: "0")
        }
        // 第28弾：バッテリーレス化した ROM の Intel 式のフラッシュ（AMD 式はいつも受ける）
        if (bool("romFlashIntel", false)) put("android.romFlashIntel", "1")
        // 第28弾：赤外線（1 台で 2 本のとき）
        put("android.irLink", if (bool("irLink", true)) "1" else "0")
        // 第27弾：4 人用アダプタ（DMG-07）。通信プレイのときに使う
        if (bool("dmg07", false)) put("android.dmg07", "1")
        // 第27弾：ターボファイル（GB・アドバンス）。中身はゲームをまたいで 1 つ（アプリのフォルダ）
        if (bool("turboFile", false)) {
            put("android.turboFile", "1")
            put("android.turboFileCard", if (bool("turboFileCard", true)) "1" else "0")
            put("android.turboFileProtect", if (bool("turboFileProtect", false)) "1" else "0")
            put("android.turboFilePath", java.io.File(context.filesDir, "turbofile").absolutePath)
        }
        if (bool("rtcTzFix", false)) {
            // 最初に遊んだときのタイムゾーンを、ゲームごとに覚えておく
            val saved = game.getString("rtcTz", null)?.toLongOrNull()
            val tz = saved ?: (java.util.TimeZone.getDefault().getOffset(System.currentTimeMillis()) / 1000L).also { game.edit().putString("rtcTz", it.toString()).apply() }
            put("android.rtcTzFixed", tz.toString())
        }
        str("bgbLink", "").trim().takeIf { it.isNotEmpty() }?.let { put("android.bgbLink", it) }
        put("android.keepTaps", if (bool("keepTaps", true)) "1" else "0")
        // この端末・この出力先で前に覚えた量から始める（最初の途切れをなくす）
        if (bool("audioLearn", true)) AudioRoute.learned(context, global)?.let { (floor, bursts) ->
            put("android.audioLearnFloor", floor.toString())
            put("android.audioLearnBursts", bursts.toString())
        }
        // 第27弾：このゲームで覚えた量・重い場面・途切れやすいときだけ多めにためる・1 回に作る量・別の CPU
        if (bool("audioLearn", true)) game.getString("audioLearnFloor", null)?.let { put("android.audioLearnFloorGame", it) }
        put("android.audioExtras", if (bool("audioExtras", true)) "1" else "0")
        put("android.audioHeavyLearn", if (bool("audioHeavyLearn", true)) "1" else "0")
        if (bool("audioHeavyLearn", true)) game.getString("audioHeavyKeys", null)?.let { put("android.audioHeavyKeys", it) }
        put("android.audioCbBursts", str("audioCbBursts", "0"))
        put("android.audioSplitCore", if (bool("audioSplitCore", true)) "1" else "0")

        // 画面に合わせてフレームを進める（60Hz の倍数の画面だけ）
        // v1.14.4：ゲームボーイは「音に合わせて進める」を既定にする（RetroArch の Audio Sync と同じ）。
        //   画面に合わせて進めると、画面の速さのゆれがそのまま音の途切れ（ブチブチ）になっていた。
        //   ゲームごとの設定で「画面に合わせる」を入れたときだけ、ゲームボーイでも画面に合わせる
        val gbGame = romName.substringAfterLast('.', "").lowercase() in setOf("gb", "gbc", "cgb", "sgb", "dmg")
        val vsyncOn = if (gbGame) runCatching { game.getString("videoSync", "") }.getOrNull() == "1" else bool("videoSync", true)
        if (vsyncOn) { // v1.9.2：初期でオン（RetroArch と同じく、画面の切り替わりに合わせて進め、音の速さを少しだけ合わせる。スクロールがなめらか）
            // v1.14.4：画面の本当の速さ（測った値）があればそれで決める。音の速さの調整（±1%）で追いつけないほどずれていたら、画面に合わせない
            val hz = DisplayHz.measured(context) ?: refreshRate
            val n = Math.round(hz / 60f)
            if (n in 1..4 && kotlin.math.abs(hz / (60f * n) - 59.7275f / 60f) < 0.008f + 0.0046f) put("android.videoSync", n.toString())
        }
        // v1.15.1：ゲームボーイは音の余裕を 128ms から（RetroArch の Android での既定の遅れと同じ。
        //   RetroArch のソースに「ほとんどの Android 端末では 64ms では少なすぎる」とある）
        if (gbGame) put("android.minSync", "128")
        // v1.16.2：ゲームボーイは RetroArch と同じ素直な流れにする（音のたまりを自動で増減しない・途切れを予測の音で埋めない・
        //   止まったと見て出力を開き直さない・始めに多めにためない）。どれも途中で音の流れを変えるので、ブツッの元になりうる
        if (gbGame) {
            put("android.audioAuto", "0")
            put("android.audioPlc", "0")
            put("android.audioWatchdog", "0")
            put("android.audioStartBoost", "0")
            // v1.16.9：RetroArch と同じ読み出し（少し足りなくても音を止めずに続ける）。
            //   さらに RetroArch がしていないこと（音のスレッドの CPU を動かす・出力の時計を測って速さを変える・
            //   重い場面で自動でためる量を変える）もやめる
            put("android.audioRaMode", "1")
            put("android.audioSplitCore", "0")
            put("android.drcClock", "0")
            put("android.audioExtras", "0")
            put("android.audioHeavyLearn", "0")
        }
        val fd = int("frameDelay", 0)
        put("android.frameDelay", if (fd < 0) "0" else fd.toString())
        if (fd < 0) put("android.frameDelayAuto", "1")
        if (bool("bfi", false)) put("android.bfi", "1")
        if (bool("frontBuffer", false)) put("android.frontBuffer", "1")
        if (bool("swappy", false)) put("android.swappy", "1")

        // モバイルアダプタ GB（GB / GBC の通信対応ゲーム）
        if (game.getBoolean("mobileAdapter", false)) {
            put("android.mobile", "1")
            put("android.mobileDevice", str("mobileDevice", "8"))
            put("android.mobileDns1", str("mobileDns1", ""))
            put("android.mobileDns2", str("mobileDns2", ""))
            put("android.mobileRelay", str("mobileRelay", ""))
            put("android.mobileConfig", store.mobileConfigFile().absolutePath)
        }

        // バトルチップゲート
        val chip = game.getString("battlechip", "0")?.toIntOrNull() ?: 0
        if (chip > 0) {
            put("android.battlechip", chip.toString())
            put("android.battlechipFlavor", game.getString("battlechipFlavor", "4") ?: "4")
        }
        // RetroAchievements（実績）
        val raUser = global.getString("raUser", "")?.trim() ?: ""
        if (bool("raEnabled", false) && raUser.isNotEmpty()) {
            put("raUser", raUser)
            put("raToken", global.getString("raToken", "") ?: "")
            put("raPassword", global.getString("raPassword", "") ?: "")
            put("raHardcore", if (bool("raHardcore", false)) "1" else "0")
        }
        return k.toTypedArray() to v.toTypedArray()
    }

    /**
     * 時計のずれ（ミリ秒）。
     *   rtcMode = "offset"：時間でずらす / "date"：決めた日時から始める / "zone"：別のタイムゾーンの時刻にする
     */
    fun rtcOffsetMs(): Long {
        val now = System.currentTimeMillis()
        return when (game.getString("rtcMode", "offset")) {
            "date" -> {
                val text = (game.getString("rtcDate", "") ?: "").trim()
                val t = runCatching { java.text.SimpleDateFormat("yyyy-MM-dd HH:mm", java.util.Locale.US).parse(text)?.time }.getOrNull()
                if (t == null) 0L else t - now
            }
            "zone" -> {
                val id = game.getString("rtcZone", "") ?: ""
                if (id.isEmpty()) 0L else {
                    val tz = java.util.TimeZone.getTimeZone(id)
                    (tz.getOffset(now) - java.util.TimeZone.getDefault().getOffset(now)).toLong()
                }
            }
            else -> {
                val offsetHours = game.getString("rtcOffsetHours", "0")?.toDoubleOrNull() ?: 0.0
                (offsetHours * 3600_000).toLong()
            }
        }
    }

    companion object {
        /** 互換性モードで使う設定 */
        val COMPAT_MODE = mapOf(
            "renderer" to "gl", "hwScale" to "0", "threadedVideo" to "0", "screenEffect" to "0", "frameInterp" to "0",
            "runAhead" to "0", "runAheadInstance" to "0", "halfFrameInput" to "0", "lateLatch" to "0", "keepTaps" to "0",
            "overclock" to "100", "noSpriteLimit" to "0", "gbaHiRes" to "0", "dsSmooth" to "0", "gbaPrefetch" to "-1",
            "idleOptimization" to "ignore", "rememberIdle" to "0", "openBios" to "1", "audioInterp" to "0",
            "ahb" to "0", "autoQuality" to "0", "dirtyUpload" to "0", "frameDelay" to "0", "videoSync" to "0", "noHaltBug" to "0",
        )

        fun globalPrefs(context: Context): SharedPreferences =
            context.getSharedPreferences("prefs_v2", CoreSwitch.prefsMode())

        fun gamePrefsName(store: RomStore, romName: String) =
            "game_" + store.saveKey(romName).replace(Regex("[^A-Za-z0-9_\\-.]"), "_").take(80) + "_" +
                Integer.toHexString(store.saveKey(romName).hashCode())

        fun gamePrefs(context: Context, store: RomStore, romName: String): SharedPreferences =
            context.getSharedPreferences(gamePrefsName(store, romName), CoreSwitch.prefsMode())
    }
}

/** ゲームパッド・キーボードのボタン割り当て */
object KeyMap {
    /** 割り当てられる操作（GBA のボタン＋アプリの操作） */
    enum class Action(val labelRes: Int, val bit: Int) {
        A(com.mgba.emulator.R.string.act_a, NativeLib.KEY_A),
        B(com.mgba.emulator.R.string.act_b, NativeLib.KEY_B),
        L(com.mgba.emulator.R.string.act_l, NativeLib.KEY_L),
        R(com.mgba.emulator.R.string.act_r, NativeLib.KEY_R),
        START(com.mgba.emulator.R.string.act_start, NativeLib.KEY_START),
        SELECT(com.mgba.emulator.R.string.act_select, NativeLib.KEY_SELECT),
        UP(com.mgba.emulator.R.string.act_up, NativeLib.KEY_UP),
        DOWN(com.mgba.emulator.R.string.act_down, NativeLib.KEY_DOWN),
        LEFT(com.mgba.emulator.R.string.act_left, NativeLib.KEY_LEFT),
        RIGHT(com.mgba.emulator.R.string.act_right, NativeLib.KEY_RIGHT),
        TURBO_A(com.mgba.emulator.R.string.act_turbo_a, 0),
        TURBO_B(com.mgba.emulator.R.string.act_turbo_b, 0),
        FAST(com.mgba.emulator.R.string.act_fast, 0),
        FAST_HOLD(com.mgba.emulator.R.string.act_fast_hold, 0),
        REWIND(com.mgba.emulator.R.string.act_rewind, 0),
        MENU(com.mgba.emulator.R.string.act_menu, 0),
        QUICK_SAVE(com.mgba.emulator.R.string.act_quick_save, 0),
        QUICK_LOAD(com.mgba.emulator.R.string.act_quick_load, 0),
        SLOW(com.mgba.emulator.R.string.act_slow, 0),
        PAUSE(com.mgba.emulator.R.string.act_pause, 0),
        RESET(com.mgba.emulator.R.string.act_reset, 0),
        SCREENSHOT(com.mgba.emulator.R.string.act_screenshot, 0),
        MUTE(com.mgba.emulator.R.string.act_mute, 0);

        fun label(context: Context): String = context.getString(labelRes)
    }

    /*
     * 最初の割り当ては RetroArch と同じ。
     *   コントローラー：右のボタン（◯）が A、下のボタン（✕）が B、X ボタンが A の連射、Y ボタンが B の連射、R2 は押している間だけターボ、L2 は押すたびにターボの入・切（本体のボタンも外付けと同じ）
     *   キーボード：RetroArch の既定（X＝A、Z＝B、Q＝L、W＝R、Enter＝START、右 Shift＝SELECT、矢印、
     *               Space＝ターボの入・切、L＝押している間ターボ、R＝巻き戻し、E＝スロー、P＝一時停止、H＝リセット、
     *               F1＝メニュー、F2＝ステートセーブ、F4＝ステートロード、F8＝画面写真、F9＝音を消す）
     */
    private val defaults: Map<Action, List<Int>> = mapOf(
        Action.A to listOf(KeyEvent.KEYCODE_BUTTON_B, KeyEvent.KEYCODE_X),
        Action.B to listOf(KeyEvent.KEYCODE_BUTTON_A, KeyEvent.KEYCODE_Z),
        Action.L to listOf(KeyEvent.KEYCODE_BUTTON_L1, KeyEvent.KEYCODE_Q),
        Action.R to listOf(KeyEvent.KEYCODE_BUTTON_R1, KeyEvent.KEYCODE_W),
        Action.START to listOf(KeyEvent.KEYCODE_BUTTON_START, KeyEvent.KEYCODE_ENTER),
        Action.SELECT to listOf(KeyEvent.KEYCODE_BUTTON_SELECT, KeyEvent.KEYCODE_SHIFT_RIGHT),
        Action.UP to listOf(KeyEvent.KEYCODE_DPAD_UP),
        Action.DOWN to listOf(KeyEvent.KEYCODE_DPAD_DOWN),
        Action.LEFT to listOf(KeyEvent.KEYCODE_DPAD_LEFT),
        Action.RIGHT to listOf(KeyEvent.KEYCODE_DPAD_RIGHT),
        Action.FAST to listOf(KeyEvent.KEYCODE_BUTTON_L2, KeyEvent.KEYCODE_SPACE),
        Action.FAST_HOLD to listOf(KeyEvent.KEYCODE_BUTTON_R2, KeyEvent.KEYCODE_L),
        Action.TURBO_A to listOf(KeyEvent.KEYCODE_BUTTON_X), // X ボタン ＝ A の連射
        Action.TURBO_B to listOf(KeyEvent.KEYCODE_BUTTON_Y), // Y ボタン ＝ B の連射
        Action.REWIND to listOf(KeyEvent.KEYCODE_R),
        Action.SLOW to listOf(KeyEvent.KEYCODE_E),
        Action.PAUSE to listOf(KeyEvent.KEYCODE_P),
        Action.RESET to listOf(KeyEvent.KEYCODE_H),
        Action.MENU to listOf(KeyEvent.KEYCODE_BUTTON_MODE, KeyEvent.KEYCODE_MENU, KeyEvent.KEYCODE_F1, KeyEvent.KEYCODE_ESCAPE),
        Action.QUICK_SAVE to listOf(KeyEvent.KEYCODE_F2),
        Action.QUICK_LOAD to listOf(KeyEvent.KEYCODE_F4),
        Action.SCREENSHOT to listOf(KeyEvent.KEYCODE_F8),
        Action.MUTE to listOf(KeyEvent.KEYCODE_F9),
    )

    /*
     * コントローラーごとの割り当て（profile = コントローラーの識別子から作った名前。null = 共通）。
     * そのコントローラー用の割り当てがあれば、つないだときに自動でそちらを使う。
     */
    private fun prefix(profile: String?) = if (profile == null) "key_" else "kp_${profile}_"

    fun codesFor(prefs: SharedPreferences, a: Action, profile: String? = null): List<Int> {
        val s = prefs.getString(prefix(profile) + a.name, null)
            ?: return if (profile != null) codesFor(prefs, a, null) else defaults[a] ?: emptyList()
        return s.split(',').mapNotNull { it.trim().toIntOrNull() }
    }

    fun setCodes(prefs: SharedPreferences, a: Action, codes: List<Int>, profile: String? = null) {
        val e = prefs.edit().putString(prefix(profile) + a.name, codes.joinToString(","))
        if (profile != null) {
            // コントローラーの一覧に加える
            val set = HashSet(prefs.getStringSet("padProfiles", emptySet()) ?: emptySet())
            set += profile
            e.putStringSet("padProfiles", set)
        }
        e.apply()
    }

    fun resetAll(prefs: SharedPreferences, profile: String? = null) {
        val e = prefs.edit()
        Action.values().forEach { e.remove(prefix(profile) + it.name) }
        if (profile != null) {
            val set = HashSet(prefs.getStringSet("padProfiles", emptySet()) ?: emptySet())
            set -= profile
            e.putStringSet("padProfiles", set)
            e.remove("kpn_$profile")
        }
        e.apply()
    }

    /** キーコード → 操作 の表 */
    fun table(prefs: SharedPreferences, profile: String? = null): Map<Int, Action> {
        val m = HashMap<Int, Action>()
        for (a in Action.values()) for (c in codesFor(prefs, a, profile)) m[c] = a
        return m
    }

    /** コントローラーの識別子 → 割り当ての名前 */
    fun profileOf(dev: android.view.InputDevice?): String? =
        dev?.descriptor?.let { Integer.toHexString(it.hashCode()) }

    /** このコントローラー用の割り当てがある */
    fun hasProfile(prefs: SharedPreferences, profile: String?) =
        profile != null && (prefs.getStringSet("padProfiles", emptySet())?.contains(profile) == true)

    fun profileName(prefs: SharedPreferences, profile: String) = prefs.getString("kpn_$profile", profile) ?: profile

    fun setProfileName(prefs: SharedPreferences, profile: String, name: String) {
        prefs.edit().putString("kpn_$profile", name).apply()
    }

    fun describe(context: Context, codes: List<Int>): String =
        if (codes.isEmpty()) context.getString(R.string.key_none) else codes.joinToString(context.getString(R.string.list_sep)) { KeyEvent.keyCodeToString(it).removePrefix("KEYCODE_") }
}

/** 自由に使える BIOS・起動 ROM（アプリに入れてある。使うときに 1 回だけ取り出す） */
object OpenBios {
    fun file(context: Context, b: RomStore.Bios): java.io.File? {
        val name = when (b) {
            RomStore.Bios.GBA -> "gba_cultofgba.bin"
            RomStore.Bios.GB -> "sameboy_dmg.bin"
            RomStore.Bios.GBC -> "sameboy_cgb.bin"
            RomStore.Bios.SGB -> "sameboy_sgb.bin"
        }
        val dir = java.io.File(context.filesDir, "openbios").apply { mkdirs() }
        val f = java.io.File(dir, name)
        if (!f.exists() || f.length() == 0L) {
            runCatching { context.assets.open("openbios/$name").use { input -> f.outputStream().use { input.copyTo(it) } } }
                .onFailure { f.delete(); return null }
        }
        return f
    }
}

/** mGBA の overrides.ini（ゲームごとのセーブの種類・周辺機器・待機ループ） */
object Overrides {
    class Entry(val saveType: Int?, val hardware: Int?, val idleLoop: String?)

    private var cacheFile: java.io.File? = null
    private var cacheTime = 0L
    private var cache: Map<String, Map<String, String>> = emptyMap()

    /** [gba.override.XXXX] の節を読む */
    fun parse(text: String): Map<String, Map<String, String>> {
        val out = HashMap<String, HashMap<String, String>>()
        var cur: HashMap<String, String>? = null
        for (raw in text.lines()) {
            val line = raw.trim()
            if (line.startsWith("[") && line.endsWith("]")) {
                val name = line.substring(1, line.length - 1)
                cur = if (name.startsWith("gba.override.")) out.getOrPut(name.removePrefix("gba.override.").uppercase()) { HashMap() } else null
            } else if (cur != null) {
                val i = line.indexOf('=')
                if (i > 0) cur[line.substring(0, i).trim()] = line.substring(i + 1).trim()
            }
        }
        return out
    }

    fun find(file: java.io.File, code: String): Entry? {
        if (code.isEmpty() || !file.exists()) return null
        if (file != cacheFile || file.lastModified() != cacheTime) {
            cache = runCatching { parse(file.readText()) }.getOrDefault(emptyMap())
            cacheFile = file
            cacheTime = file.lastModified()
        }
        val m = cache[code.uppercase()] ?: return null
        val save = when (m["savetype"]?.uppercase()) {
            "SRAM" -> 1
            "FLASH512" -> 2
            "FLASH1M" -> 3
            "EEPROM" -> 4
            "EEPROM512" -> 5
            "NONE" -> 0
            else -> null
        }
        return Entry(save, m["hardware"]?.let { it.toIntOrNull() ?: it.removePrefix("0x").toIntOrNull(16) }, m["idleLoop"]?.removePrefix("0x"))
    }

    /** 取り込んだファイルに何本分の設定があるか */
    fun count(text: String) = parse(text).size
}


/** 音の出力先（Bluetooth のイヤホン・スピーカーかどうか） */
object AudioRoute {
    fun isUsb(context: Context): Boolean {
        val am = context.getSystemService(android.media.AudioManager::class.java) ?: return false
        return am.getDevices(android.media.AudioManager.GET_DEVICES_OUTPUTS).any {
            it.type == android.media.AudioDeviceInfo.TYPE_USB_HEADSET || it.type == android.media.AudioDeviceInfo.TYPE_USB_DEVICE ||
                it.type == android.media.AudioDeviceInfo.TYPE_USB_ACCESSORY
        }
    }

    /** USB の DAC・有線のイヤホンが 96kHz 以上に対応していれば、その周波数（192kHz まで）。なければ null */
    fun hiResRate(context: Context): Int? {
        val am = context.getSystemService(android.media.AudioManager::class.java) ?: return null
        val wired = setOf(android.media.AudioDeviceInfo.TYPE_USB_HEADSET, android.media.AudioDeviceInfo.TYPE_USB_DEVICE,
            android.media.AudioDeviceInfo.TYPE_USB_ACCESSORY, android.media.AudioDeviceInfo.TYPE_WIRED_HEADSET,
            android.media.AudioDeviceInfo.TYPE_WIRED_HEADPHONES)
        val best = am.getDevices(android.media.AudioManager.GET_DEVICES_OUTPUTS)
            .filter { it.type in wired }
            .flatMap { it.sampleRates.toList() }
            .filter { it in 88200..192000 }
            .maxOrNull()
        return best
    }

    /** 今の出力先の機器の番号（AAudio で出力先を固定するため。スピーカーなら内蔵スピーカーの番号） */
    fun currentDeviceId(context: Context): Int? {
        val am = context.getSystemService(android.media.AudioManager::class.java) ?: return null
        val outs = am.getDevices(android.media.AudioManager.GET_DEVICES_OUTPUTS)
        val order = listOf(
            android.media.AudioDeviceInfo.TYPE_USB_HEADSET, android.media.AudioDeviceInfo.TYPE_USB_DEVICE,
            android.media.AudioDeviceInfo.TYPE_BLUETOOTH_A2DP, android.media.AudioDeviceInfo.TYPE_WIRED_HEADSET,
            android.media.AudioDeviceInfo.TYPE_WIRED_HEADPHONES, 26, 27, android.media.AudioDeviceInfo.TYPE_BUILTIN_SPEAKER)
        for (t in order) outs.firstOrNull { it.type == t }?.let { return it.id }
        return null
    }

    /** 今の出力先を表す名前（スピーカー・有線・USB・Bluetooth と機器名）。出力先ごとに覚えるため */
    fun routeKey(context: Context): String {
        val am = context.getSystemService(android.media.AudioManager::class.java) ?: return "speaker"
        val outs = am.getDevices(android.media.AudioManager.GET_DEVICES_OUTPUTS)
        val order = listOf(
            android.media.AudioDeviceInfo.TYPE_USB_HEADSET, android.media.AudioDeviceInfo.TYPE_USB_DEVICE,
            android.media.AudioDeviceInfo.TYPE_BLUETOOTH_A2DP, android.media.AudioDeviceInfo.TYPE_WIRED_HEADSET,
            android.media.AudioDeviceInfo.TYPE_WIRED_HEADPHONES, 26 /* BLE_HEADSET */, 27 /* BLE_SPEAKER */)
        for (t in order) {
            outs.firstOrNull { it.type == t }?.let { return "t$t-" + it.productName.toString().filter { c -> c.isLetterOrDigit() }.take(24) }
        }
        return "speaker"
    }

    /** 覚えた量（音のたまりの下限, 出力側のバッファのバースト数）。まだなければ null */
    fun learned(context: Context, prefs: SharedPreferences): Pair<Int, Int>? {
        val v = prefs.getString("audioLearn_" + routeKey(context), null) ?: return null
        val p = v.split(',').mapNotNull { it.toIntOrNull() }
        return if (p.size == 2) p[0] to p[1] else null
    }

    /** 覚える。このゲーム中に途切れなかったら、次は少し減らして試す（増えっぱなしにしない） */
    fun remember(context: Context, prefs: SharedPreferences, floor: Int, bursts: Int, hadUnderrun: Boolean) {
        if (floor <= 0) return
        val old = learned(context, prefs)
        var f = floor
        var b = bursts
        if (!hadUnderrun && old != null) {
            f = maxOf(1200, minOf(f, old.first) - 120)
            b = if (b > 0) maxOf(1, minOf(b, old.second)) else old.second
        }
        prefs.edit().putString("audioLearn_" + routeKey(context), "$f,$b").apply()
    }

    /** 音が HDMI（外部ディスプレイ）から出ているか */
    fun isHdmi(context: Context): Boolean {
        val am = context.getSystemService(android.media.AudioManager::class.java) ?: return false
        return am.getDevices(android.media.AudioManager.GET_DEVICES_OUTPUTS).any {
            it.type == android.media.AudioDeviceInfo.TYPE_HDMI || it.type == android.media.AudioDeviceInfo.TYPE_HDMI_ARC ||
                (android.os.Build.VERSION.SDK_INT >= 31 && it.type == android.media.AudioDeviceInfo.TYPE_HDMI_EARC)
        }
    }

    fun isBluetooth(context: Context): Boolean {
        val am = context.getSystemService(android.media.AudioManager::class.java) ?: return false
        return am.getDevices(android.media.AudioManager.GET_DEVICES_OUTPUTS).any {
            it.type == android.media.AudioDeviceInfo.TYPE_BLUETOOTH_A2DP ||
                (android.os.Build.VERSION.SDK_INT >= 31 && (it.type == android.media.AudioDeviceInfo.TYPE_BLE_HEADSET || it.type == android.media.AudioDeviceInfo.TYPE_BLE_SPEAKER))
        } && !am.isWiredHeadsetOn
    }
}
