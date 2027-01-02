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

    /**
     * スーパーゲームボーイ対応のソフト（ヘッダーの 0x146 が 0x03 で、旧ライセンシ 0x14B が 0x33）。
     * 設定画面の sgbCapable() と同じ判定（RomStore.sgbCapable）。ヘッダーが読めないときは「対応」とみなす（枠を消さない）。
     * フォルダの ROM はファイルを持たない（uri だけ）ので、uri からヘッダーを読む。
     * 前はファイルしか見ておらず、フォルダの ROM では常に「対応」になって枠の門番が効かなかった。
     */
    val sgbCapable: Boolean by lazy {
        store.sgbCapable(store.listRoms().firstOrNull { it.name == romName })
    }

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
    private val compatOn: Boolean get() = gameValue("compatMode") == "1"

    /**
     * ゲームの設定を読む。基本は "1" / "0" の文字列で入っているが、項目によってはスイッチ（真偽値）や
     * 数で入っていることもある。SharedPreferences の getString / getBoolean は、入っている型が違うと
     * ClassCastException で落ちるので、ここでは型を見て文字列に直してから返す（型が混ざっても落ちない）
     */
    private fun gameValue(key: String): String? = when (val v = runCatching { game.all[key] }.getOrNull()) {
        is String -> v
        is Boolean -> if (v) "1" else "0"
        is Number -> v.toString()
        else -> null
    }

    /** ゲームの設定のオン・オフを読む（スイッチの真偽値でも "1" / "0" の文字列でも読める） */
    private fun gameBool(key: String, def: Boolean): Boolean = when (gameValue(key)) {
        "1" -> true
        "0" -> false
        else -> def
    }

    /** 文字列の設定（一時的な設定 → 互換性モード → ゲームの設定 → 互換性の表 → 共通の設定 → 既定値の順） */
    fun str(key: String, def: String): String {
        overrides[key]?.let { return it }
        if (compatOn) COMPAT_MODE[key]?.let { return it }
        val g = gameValue(key)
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
        when (gameValue(key)) {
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
        val skip = when (gameValue("skipBios")) {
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
        if (gameBool("gbPlayer", false)) put("gba.forceGbp", "1")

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
        // sgb.borders は最後に 1 回だけ渡す（途中の条件で値が上書きされるため、変数に集めてから渡す。ネイティブ側は後勝ち）
        var sgbBordersValue = if (bool("sgbBorders", true)) "1" else "0"
        put("gb.colors", str("gbColors", "0"))
        // 白黒の色：ゲームの設定で決めていなければ、ゲームボーイはふつうのモノクロ（緑っぽい）、ポケットはポケットの見た目（灰色）
        // スーパーゲームボーイは、SGB に対応していないソフトでも本物と同じ「1-A」の色（v1.16.4）
        put("android.gbPalette", str("gbPalette", "").ifEmpty { when (effModel) { "DMG" -> "1"; "MGB" -> "2"; "SGB", "SGB2" -> "16"; else -> "-1" } })
        // v1.11.12：GBC・GBA の本体を選んだときは、白黒のソフトも本物の GBC と同じように色づけする（白黒の色・色の表を自分で選んでいないとき）。
        //   1 = GBC、2 = GBA（液晶の色の式を本体に合わせるため）
        val colorizeModel = effModel == "CGB" || effModel == "AGB" || effModel == "SCGB"
        put("android.cgbColorize", if (colorizeModel && str("gbPalette", "").isEmpty() && str("gbColors", "0") == "0") (if (effModel == "AGB") "2" else "1") else "0")
        // ほかの機種でもスーパーゲームボーイの外側の枠を出す
        // 全体設定に項目はなく、ゲームの個別設定だけで決まる：個別設定で枠をオン（明示の "1"）にした
        // ゲームだけ、ほかの機種でも枠が出る。オフ・未設定のゲームは、ほかの機種では枠は出ない
        // android.sgbBorderAny は sgb.borders と同じく最後に 1 回だけ渡す（自分で選んだ枠があるときは 0 に上書きされるため）
        // スーパーゲームボーイに対応していないソフトは、個別設定で枠をオンにしていても対象にしない
        val borderAny = gameBool("sgbBorders", false) && sgbCapable
        var sgbBorderAnyValue = if (borderAny) "1" else "0"
        // ゲームボーイカラーで動かすときは、スーパーゲームボーイ対応のソフトを「スーパーゲームボーイ＋カラー」（mGBA の SCGB）で動かす。
        // 色はカラーのまま、ゲームが送ってくる枠をその場で描くので、途中で枠が変わるソフトもそのとおりに変わる
        if (borderAny && effModel == "CGB") {
            // GBC に対応していない（白黒と SGB だけの）ソフトは、SCGB にすると起動画面を飛ばしたときに mGBA の中で白黒の機種に変わり、
            // SGB の働きがなくなって枠が出なかった。こちらは本物のスーパーゲームボーイで動かす（枠も SGB の色も出る。v1.11.12）
            put("sgb.model", "SGB")
            // GBC にも SGB にも対応したソフト（ピカチュウなど）も、同じように枠をその場で描く（v1.9.1）
            // 機種を CGB と明示したときも同じ（明示しなかったときだけ SCGB になると、枠の出方が変わってしまうため）
            if (model.isEmpty() || model == "CGB") put("cgb.sgbModel", "SCGB")
            sgbBordersValue = "1"
        }
        // 自分で選んだ枠があるゲームは、スーパーゲームボーイの枠は出さない（枠が二重にならないように）
        if ((gameValue("customBorder") ?: "").isNotEmpty()) {
            sgbBordersValue = "0"
            sgbBorderAnyValue = "0"
        }
        // スーパーゲームボーイに対応していないソフトでは、どの機種・どの設定でも枠を出さない。
        // 機種が SGB のときは sgb.borders が入っていると、ゲームが枠を送らなくても mGBA の
        // 既定の枠が出てしまう（sgbBorders の既定値はオンで、非対応のソフトでは設定項目自体が
        // 出ないため切る手段がなかった）。設定の出どころにかかわらず、ここで両方とも切る。
        // 自分で選んだ枠（customBorder）は別の仕組みで画面に重ねるので、ここでは触らない
        if (!sgbCapable) {
            sgbBordersValue = "0"
            sgbBorderAnyValue = "0"
        }
        put("android.sgbBorderAny", sgbBorderAnyValue)
        put("sgb.borders", sgbBordersValue)

        // セーブ・周辺機器・時計
        // overrides.ini（取り込んだもの）の設定。ゲームの設定で決めたものが優先
        val ov = Overrides.find(store.overridesFile(), gameCode)
        val saveType = (overrides["saveType"] ?: gameValue("saveType") ?: "-1").let { if (it == "-1") known["saveType"] ?: it else it }
        put("android.savetype", if (saveType == "-1" && ov?.saveType != null) ov.saveType.toString() else saveType)
        // カートリッジまわりの互換性
        put("android.gbMbc", (gameValue("gbMbc") ?: "-1").ifEmpty { "-1" })
        gameValue("flashId")?.takeIf { it.isNotEmpty() }?.let { put("android.flashId", it) }
        put("android.romPad", str("romPad", "").let { if (it == "none") "" else it })
        put("android.repairHeader", if (bool("repairHeader", true)) "1" else "0")
        put("android.rtcAlign", if (bool("rtcAlign", false)) "1" else "0")
        put("android.saveTiming", if (bool("saveTiming", false)) "1" else "0")
        // オーバークロック（%）・スプライトの数の上限をなくす（見た目だけ）
        put("android.overclock", str("overclock", "100"))
        put("android.noSpriteLimit", if (bool("noSpriteLimit", false)) "1" else "0")
        var hw = ov?.hardware ?: 0
        if (gameBool("hwRumble", false) || known["hwRumble"] == "1") hw = hw or NativeLib.HW_RUMBLE
        if (gameBool("hwTilt", false) || known["hwTilt"] == "1") hw = hw or NativeLib.HW_TILT
        if (gameBool("hwGyro", false) || known["hwGyro"] == "1") hw = hw or NativeLib.HW_GYRO
        // 太陽センサー：カートリッジ自体に光センサーが付いているゲーム（ボクらの太陽シリーズ）は、
        // コアの内蔵表まかせにせず、アプリ側でも最初から有効にする（おすすめ設定の了承や、
        // ゲームごとの設定のスイッチに依存しない）。判定はゲームコードの先頭 3 文字
        // （おすすめ設定の表と同じ。U3I = 1 作目・U32 = 2 作目・U33 = 3 作目で、日本版も同じ）。
        // ゲームの設定で明示的にオフにしたとき（"0" が保存されているとき）だけ従い、未設定とは区別する
        when (gameValue("hwLight")) {
            "1" -> hw = hw or NativeLib.HW_LIGHT_SENSOR
            "0" -> Unit // 明示的にオフ
            else -> if (known["hwLight"] == "1" || gameCode.take(3).uppercase() in LIGHT_SENSOR_CODES) hw = hw or NativeLib.HW_LIGHT_SENSOR
        }
        put("android.hardware", hw.toString())
        put("android.rtcMode", if (gameBool("rtcForce", false) || known["rtcForce"] == "1") "1" else "0")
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
        // 音：端末のそのままの周波数で出す（違うと Android の中で変換されて遅れる）
        // android.audioRate は最後に 1 回だけ渡す（ハイレゾ設定があるときはそちらが勝つため、変数に集めてから渡す。ネイティブ側は後勝ち）
        val am = context.getSystemService(android.media.AudioManager::class.java)
        var audioRate: String? = null
        am?.getProperty(android.media.AudioManager.PROPERTY_OUTPUT_SAMPLE_RATE)?.toIntOrNull()?.let { audioRate = it.toString() }
        // RetroArch と同じく、端末のバースト（1 回の出力の量）をドライバへ渡す
        am?.getProperty(android.media.AudioManager.PROPERTY_OUTPUT_FRAMES_PER_BUFFER)?.toIntOrNull()?.let { put("android.audioBlockFrames", it.toString()) }
        put("android.ffAudio", if (bool("turboSound", true)) "1" else "0") // ターボ中も音を出す（設定で消せる）
        val autoHi = auto && tier >= 2
        put("android.gbaHiRes", if (bool("gbaHiRes", autoHi)) "1" else "0")
        put("android.dsSmooth", if (bool("dsSmooth", autoHi)) "1" else "0")
        // v1.16.2：ハイレゾの周波数は、設定で入れたときだけ（RetroArch と同じく端末のそのままの周波数が既定。
        //   高い周波数では音のたまりの量（フレーム数）が足りなくなり、途切れの元になっていた）
        if (bool("hiResRate", false)) AudioRoute.hiResRate(context)?.let { audioRate = it.toString() }
        audioRate?.let { put("android.audioRate", it) }
        // 画面効果（自動なら端末の性能に合わせて高精細の拡大）・120Hz の間の絵
        put("android.screenEffect", screenEffect().toString())
        // 画面の明るさ（ガンマ）：100 = そのまま、50〜200（%）
        put("android.gamma", str("gamma", "100"))
        // 有機ELの焼き付き対策（ピクセルシフト）：ゲーム画面をゆっくり少しずつずらす（既定はオフ）
        put("android.pixelShift", if (bool("pixelShift", false)) "1" else "0")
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
        put("android.bigCores", if (bool("bigCores", true)) "1" else "0")

        // 互換性
        if (gameBool("vbaBugCompat", false)) put("android.vbaBugCompat", "1")
        if (gameBool("mirroring", false)) put("android.mirroring", "1")
        // 待機ループ：ゲームの設定 → 取り込んだ overrides.ini → 前に見つけたもの（設定「見つけた待機ループを覚える」）
        val idle = (gameValue("idleLoop") ?: "").trim().removePrefix("0x").ifEmpty { ov?.idleLoop ?: "" }
            .ifEmpty { if (bool("rememberIdle", true) && str("idleOptimization", "detect") == "detect") gameValue("idleLoopAuto") ?: "" else "" }
        if (idle.isNotEmpty()) put("android.idleLoop", idle)
        if (gameBool("printer", false)) put("android.printer", "1")
        val dolphin = (gameValue("dolphinHost") ?: "").trim()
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
        put("android.fxAutoLight", if (bool("fxAutoLight", true)) "1" else "0")
        // 音のブツブツ（第26弾）
        put("android.slowSound", if (bool("slowSound", true)) "1" else "0")
        put("android.audioWatchdog", if (bool("audioWatchdog", true)) "1" else "0")
        // 音の診断（共通設定のスイッチ。オンの間だけ記録し、Download/mGBA の audio_diag.txt に出す）
        put("android.audioDiag", if (bool("audioDiagLog", false)) "1" else "0")
        put("android.vkPresent", str("vkPresent", "0"))
        // 遅延（第26弾）
        put("android.preemptive", if (bool("preemptive", false)) "1" else "0")
        put("android.lcdOverdrive", str("lcdOverdrive", "0"))
        put("android.presentTime", if (bool("presentTime", false)) "1" else "0")
        put("android.vkPresentWait", if (bool("vkPresentWait", false)) "1" else "0")
        put("android.netRedundant", if (bool("netRedundant", true)) "1" else "0")
        put("android.netDualPath", if (bool("netDualPath", false)) "1" else "0")
        put("android.damageRegion", if (bool("damageRegion", true)) "1" else "0")
        put("android.saveAsync", if (bool("saveAsync", true)) "1" else "0")
        put("android.rewindThread", if (bool("rewindThread", false)) "1" else "0")
        put("android.glBinCache", if (bool("glBinCache", true)) "1" else "0")
        // 第29弾（設定画面から外した項目 hintSpike・gfxWarm・timerSlack・audioMlock・hintGpu は渡さない。
        //   ネイティブ側はキーが無ければ静的初期値のままで、その値が従来渡していた既定値と一致する）
        for ((key29, def29) in listOf("romPrefault" to true, "audioEarly" to true,
                "rbTimeSync" to true,
                "badHeaderSkipBios" to true,
                "netQuickAck" to true,
                "rbMesh" to true, "rbSgbMulti" to true, "rbResimSkipDraw" to true, "rbStallSmooth" to true)) {
            put("android.$key29", if (bool(key29, def29)) "1" else "0")
        }
        put("android.reportDir", CrashLog.reportDir(context).absolutePath)
        // 第27弾：遅延
        put("android.vsyncTimeline", if (bool("vsyncTimeline", true)) "1" else "0")
        put("android.hintNoPowerEff", if (bool("hintNoPowerEff", true)) "1" else "0")
        put("android.netDscp", if (bool("netDscp", true)) "1" else "0")
        put("android.netSmallSndBuf", if (bool("netSmallSndBuf", true)) "1" else "0")
        put("android.vkPresentFence", if (bool("vkPresentFence", true)) "1" else "0")
        put("android.vkCachePath", java.io.File(context.cacheDir, "vk_pipeline.bin").absolutePath)
        gameValue("inputReadLine")?.let { put("android.inputReadLine", it) }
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
        // 第26弾：メモリーの初期値・BIOS の起動画面を先に済ませる・時計のタイムゾーンを固定
        put("android.gbRamInit", str("gbRamInit", "0"))
        put("android.gbaRamInit", str("gbaRamInit", "0"))
        if (bool("biosFast", false)) put("android.biosFast", "1")
        if (bool("barcodeBoy", false)) put("android.barcodeBoy", "1")
        // 第28弾：GBA の汎用モードの周辺機器（1 = ソウルドールアダプタ、2 = マルチプラストオン、3 = AGB-006）
        str("gbaGpioDevice", "0").takeIf { it != "0" }?.let { dev ->
            put("android.gbaGpioDevice", dev)
            put("android.soulDollPath", java.io.File(UserData.dir(context, "souldoll"), romName.replace(Regex("[^A-Za-z0-9._-]"), "_") + ".bin").absolutePath)
            put("android.mposId", gameValue("mposId") ?: "0")
        }
        // 第28弾：バッテリーレス化した ROM の Intel 式のフラッシュ（AMD 式はいつも受ける）
        if (bool("romFlashIntel", false)) put("android.romFlashIntel", "1")
        // 第28弾：赤外線（1 台で 2 本のとき）
        put("android.irLink", if (bool("irLink", true)) "1" else "0")
        // 第27弾：4 人用アダプタ（DMG-07）。通信プレイのときに使う
        if (bool("dmg07", false)) put("android.dmg07", "1")
        // ワイヤレスアダプタ（GBA）。通信プレイ（ネット・同じ端末）のときに使う
        if (bool("wirelessAdapter", false)) put("android.rfu", "1")
        // 第27弾：ターボファイル（GB・アドバンス）。中身はゲームをまたいで 1 つ（アプリのフォルダ）
        if (bool("turboFile", false)) {
            put("android.turboFile", "1")
            put("android.turboFileCard", if (bool("turboFileCard", true)) "1" else "0")
            put("android.turboFileProtect", if (bool("turboFileProtect", false)) "1" else "0")
            put("android.turboFilePath", UserData.file(context, "turbofile").absolutePath)
        }
        if (bool("rtcTzFix", false)) {
            // 最初に遊んだときのタイムゾーンを、ゲームごとに覚えておく
            val saved = gameValue("rtcTz")?.toLongOrNull()
            val tz = saved ?: (java.util.TimeZone.getDefault().getOffset(System.currentTimeMillis()) / 1000L).also { game.edit().putString("rtcTz", it.toString()).apply() }
            put("android.rtcTzFixed", tz.toString())
        }
        str("bgbLink", "").trim().takeIf { it.isNotEmpty() }?.let { put("android.bgbLink", it) }
        put("android.keepTaps", if (bool("keepTaps", true)) "1" else "0")

        // 画面に合わせてフレームを進める（60Hz の倍数の画面だけ）
        // v1.14.4：ゲームボーイは「音に合わせて進める」を既定にする（RetroArch の Audio Sync と同じ）。
        //   画面に合わせて進めると、画面の速さのゆれがそのまま音の途切れ（ブチブチ）になっていた。
        //   ゲームごとの設定で「画面に合わせる」を入れたときだけ、ゲームボーイでも画面に合わせる
        val vsyncOn = bool("videoSync", true)
        if (vsyncOn) { // v1.9.2：初期でオン（RetroArch と同じく、画面の切り替わりに合わせて進め、音の速さを少しだけ合わせる。スクロールがなめらか）
            // v1.14.4：画面の本当の速さ（測った値）があればそれで決める。音の速さの調整（±1%）で追いつけないほどずれていたら、画面に合わせない
            val hz = DisplayHz.measured(context) ?: refreshRate
            val n = Math.round(hz / 60f)
            if (n in 1..4 && kotlin.math.abs(hz / (60f * n) - 59.7275f / 60f) < 0.008f + 0.0046f) put("android.videoSync", n.toString())
        }
        val fd = int("frameDelay", 0)
        put("android.frameDelay", if (fd < 0) "0" else fd.toString())
        if (fd < 0) put("android.frameDelayAuto", "1")
        if (bool("bfi", false)) put("android.bfi", "1")
        if (bool("frontBuffer", false)) put("android.frontBuffer", "1")
        if (bool("swappy", false)) put("android.swappy", "1")

        // モバイルアダプタ GB（GB / GBC の通信対応ゲーム）
        if (gameBool("mobileAdapter", false)) {
            put("android.mobile", "1")
            put("android.mobileDevice", str("mobileDevice", "8"))
            put("android.mobileDns1", str("mobileDns1", ""))
            put("android.mobileDns2", str("mobileDns2", ""))
            put("android.mobileRelay", str("mobileRelay", ""))
            put("android.mobileConfig", store.mobileConfigFile().absolutePath)
        }

        // バトルチップゲート
        val chip = gameValue("battlechip")?.toIntOrNull() ?: 0
        if (chip > 0) {
            put("android.battlechip", chip.toString())
            put("android.battlechipFlavor", gameValue("battlechipFlavor") ?: "4")
        }
        // RetroAchievements（実績）
        val raUser = runCatching { global.getString("raUser", "")?.trim() }.getOrNull() ?: ""
        if (bool("raEnabled", false) && raUser.isNotEmpty()) {
            put("raUser", raUser)
            val ra = raPrefs(context)
            put("raToken", ra.getString("raToken", "") ?: "")
            put("raPassword", ra.getString("raPassword", "") ?: "")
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
        return when (gameValue("rtcMode") ?: "offset") {
            "date" -> {
                val text = (gameValue("rtcDate") ?: "").trim()
                val t = runCatching { java.text.SimpleDateFormat("yyyy-MM-dd HH:mm", java.util.Locale.US).parse(text)?.time }.getOrNull()
                if (t == null) 0L else t - now
            }
            "zone" -> {
                val id = gameValue("rtcZone") ?: ""
                if (id.isEmpty()) 0L else {
                    val tz = java.util.TimeZone.getTimeZone(id)
                    (tz.getOffset(now) - java.util.TimeZone.getDefault().getOffset(now)).toLong()
                }
            }
            else -> {
                val offsetHours = gameValue("rtcOffsetHours")?.toDoubleOrNull() ?: 0.0
                (offsetHours * 3600_000).toLong()
            }
        }
    }

    companion object {
        /** カートリッジに太陽センサーが付いているゲーム（ゲームコードの先頭 3 文字。ボクらの太陽シリーズ） */
        private val LIGHT_SENSOR_CODES = setOf("U3I", "U32", "U33")

        /** 互換性モードで使う設定 */
        val COMPAT_MODE = mapOf(
            "renderer" to "gl", "hwScale" to "0", "threadedVideo" to "0", "screenEffect" to "0", "gamma" to "100", "pixelShift" to "0", "frameInterp" to "0",
            "runAhead" to "0", "runAheadInstance" to "0", "halfFrameInput" to "0", "lateLatch" to "0", "keepTaps" to "0",
            "overclock" to "100", "noSpriteLimit" to "0", "gbaHiRes" to "0", "dsSmooth" to "0", "gbaPrefetch" to "-1",
            "idleOptimization" to "ignore", "rememberIdle" to "0", "openBios" to "1",
            "ahb" to "0", "autoQuality" to "0", "dirtyUpload" to "0", "frameDelay" to "0", "videoSync" to "0", "noHaltBug" to "0",
        )

        fun globalPrefs(context: Context): SharedPreferences =
            context.getSharedPreferences("prefs_v2", CoreSwitch.prefsMode())

        /** RetroAchievements の資格情報（raPassword / raToken）の専用保存場所の名前。
         *  全体設定（prefs_v2）とは分けるのは、Android の自動バックアップの規則が
         *  キー単位で除外できずファイル単位のため（backup_rules.xml /
         *  data_extraction_rules.xml でこのファイルを除外する）。 */
        const val RA_PREFS_NAME = "ra_credentials"

        /**
         * RA の資格情報の保存場所。初回に、以前 prefs_v2 に入っていた値を移す
         * （専用側に既にある値があればそちらを残す）。移したら旧側のキーは消す。
         */
        fun raPrefs(context: Context): SharedPreferences {
            val ra = context.getSharedPreferences(RA_PREFS_NAME, CoreSwitch.prefsMode())
            val global = globalPrefs(context)
            if (global.contains("raPassword") || global.contains("raToken")) {
                val e = ra.edit()
                if (!ra.contains("raPassword")) runCatching { global.getString("raPassword", null) }.getOrNull()?.let { e.putString("raPassword", it) }
                if (!ra.contains("raToken")) runCatching { global.getString("raToken", null) }.getOrNull()?.let { e.putString("raToken", it) }
                e.apply()
                global.edit().remove("raPassword").remove("raToken").apply()
            }
            return ra
        }

        fun gamePrefsName(store: RomStore, romName: String) =
            "game_" + store.saveKey(romName).replace(Regex("[^A-Za-z0-9_\\-.]"), "_").take(80) + "_" +
                Integer.toHexString(store.saveKey(romName).hashCode())

        /** 保存キーだけから設定ファイルの基名を求める（[gamePrefsName] と同じ組み立て。
         *  同期側の記録のように ROM 名を持っていない場所で使う） */
        fun gamePrefsNameForKey(saveKey: String) =
            "game_" + saveKey.replace(Regex("[^A-Za-z0-9_\\-.]"), "_").take(80) + "_" +
                Integer.toHexString(saveKey.hashCode())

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
        MUTE(com.mgba.emulator.R.string.act_mute, 0),
        RECORD(com.mgba.emulator.R.string.act_record, 0),
        // このゲームの設定。ラベルはゲーム中のメニューの設定カテゴリと同じ文字列を使う
        GAME_SETTINGS(com.mgba.emulator.R.string.menu_game_settings, 0),
        // 一覧へ戻る 2 つ。ラベルはゲーム中のメニューと同じ文字列を使う（言い回しを揃えるため、act_ 系は作らない）
        QUIT_TO_LIST(com.mgba.emulator.R.string.menu_quit, 0),
        SAVE_QUIT_TO_LIST(com.mgba.emulator.R.string.menu_save_quit, 0);

        fun label(context: Context): String = context.getString(labelRes)
    }

    /** ゲームのボタン（十字・A・B など＋連射）。割り当て画面ではこちらを出す */
    val gameActions: List<Action> = listOf(
        Action.A, Action.B, Action.L, Action.R, Action.START, Action.SELECT,
        Action.UP, Action.DOWN, Action.LEFT, Action.RIGHT, Action.TURBO_A, Action.TURBO_B,
    )

    /** アプリの機能（ゲームのボタンではない操作）。割り当て画面では「機能の割り当て」として分けて出す */
    val functionActions: List<Action> = listOf(
        Action.SCREENSHOT, Action.QUICK_SAVE, Action.QUICK_LOAD, Action.FAST, Action.FAST_HOLD,
        Action.REWIND, Action.PAUSE, Action.MENU, Action.SLOW, Action.RESET, Action.MUTE,
        Action.RECORD, Action.GAME_SETTINGS, Action.QUIT_TO_LIST, Action.SAVE_QUIT_TO_LIST,
    )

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

    // 保存値の型が違うと SharedPreferences の getter は ClassCastException で落ちるので、
    // 割り当ての読みは全てここを通す（型違いは「保存が無い」と同じ扱いに倒す）
    private fun readString(prefs: SharedPreferences, key: String): String? =
        runCatching { prefs.getString(key, null) }.getOrNull()

    // getStringSet は、集合そのものの型が違うときだけ例外になり、要素に型違いが混ざっている
    // 集合はそのまま返ってくる（取り出す側で ClassCastException になる）。要素も文字列だけに
    // 絞ってから返す（正規の集合＝全要素が文字列なら中身はそのまま）
    private fun readStringSet(prefs: SharedPreferences, key: String): Set<String> =
        runCatching { prefs.getStringSet(key, emptySet()) }.getOrNull()
            ?.filterIsInstance<String>()?.toSet() ?: emptySet()

    fun codesFor(prefs: SharedPreferences, a: Action, profile: String? = null): List<Int> {
        val s = readString(prefs, prefix(profile) + a.name)
            ?: return if (profile != null) codesFor(prefs, a, null) else defaults[a] ?: emptyList()
        return s.split(',').mapNotNull { it.trim().toIntOrNull() }
    }

    fun setCodes(prefs: SharedPreferences, a: Action, codes: List<Int>, profile: String? = null) {
        val e = prefs.edit().putString(prefix(profile) + a.name, codes.joinToString(","))
        if (profile != null) {
            // コントローラーの一覧に加える
            val set = HashSet(readStringSet(prefs, "padProfiles"))
            set += profile
            e.putStringSet("padProfiles", set)
            // 手で変えたものは、もう自動の初期割り当て（PadSeed）を入れない
            markSeedHandled(e, prefs, profile)
        }
        e.apply()
    }

    // ---- 機種に合わせた初期割り当て（PadSeed）の記録 ----
    // 「padSeeded」＝初期割り当てを入れたか、手で変えた・消したことがあるプロファイルの一覧。
    // ここに載っているものには、二度と自動で初期割り当てを入れない（使う人の割り当てが常に勝つ）。

    /** 初期割り当ての対象外になっている（入れた・手で触った・消した） */
    fun seedHandled(prefs: SharedPreferences, profile: String): Boolean =
        readStringSet(prefs, "padSeeded").contains(profile)

    private fun markSeedHandled(e: SharedPreferences.Editor, prefs: SharedPreferences, profile: String) {
        val set = HashSet(readStringSet(prefs, "padSeeded"))
        set += profile
        e.putStringSet("padSeeded", set)
    }

    /**
     * 機種に合わせた初期割り当てを、そのコントローラー用の割り当てとして入れる（PadSeed から使う）。
     * 割り当てがすでにある・対象外の記録があるときは何もしない。入れたら true。
     * 書くのは渡された操作ぶんだけで、ほかの操作は共通→最初の割り当てへ落ちる（codesFor の仕様）。
     */
    fun seedProfile(prefs: SharedPreferences, profile: String, seed: Map<Action, List<Int>>, displayName: String?): Boolean {
        if (hasProfile(prefs, profile) || seedHandled(prefs, profile)) return false
        val e = prefs.edit()
        for ((a, codes) in seed) e.putString(prefix(profile) + a.name, codes.joinToString(","))
        val set = HashSet(readStringSet(prefs, "padProfiles"))
        set += profile
        e.putStringSet("padProfiles", set)
        markSeedHandled(e, prefs, profile)
        if (displayName != null && readString(prefs, "kpn_$profile") == null) e.putString("kpn_$profile", displayName)
        e.apply()
        return true
    }

    fun resetAll(prefs: SharedPreferences, profile: String? = null) {
        val e = prefs.edit()
        Action.values().forEach { e.remove(prefix(profile) + it.name) }
        if (profile != null) {
            val set = HashSet(readStringSet(prefs, "padProfiles"))
            set -= profile
            e.putStringSet("padProfiles", set)
            e.remove("kpn_$profile")
            // 消したのも使う人の判断：自動の初期割り当ては入れ直さない
            markSeedHandled(e, prefs, profile)
        }
        e.apply()
    }

    /** 指定した操作だけを最初に戻す（ほかの操作の割り当てはそのまま）。専用割り当てで何も残らなくなったら一覧からも外す */
    fun resetActions(prefs: SharedPreferences, actions: List<Action>, profile: String? = null) {
        val e = prefs.edit()
        actions.forEach { e.remove(prefix(profile) + it.name) }
        if (profile != null) {
            // この編集で消す分はまだ prefs に残っているので、残り（消さない操作）に保存済みのものがあるかで判断する
            val rest = Action.values().filter { it !in actions }
            if (rest.none { prefs.contains(prefix(profile) + it.name) }) {
                val set = HashSet(readStringSet(prefs, "padProfiles"))
                set -= profile
                e.putStringSet("padProfiles", set)
                e.remove("kpn_$profile")
            }
            // 一部でも手で戻したら、自動の初期割り当ては入れない
            markSeedHandled(e, prefs, profile)
        }
        e.apply()
    }

    // ---- ゲームごとの割り当て ----
    // 保存先は、そのゲームの設定（game_… の SharedPreferences）で、キーの形は共通と全く同じ
    // （key_<操作>・kp_<コントローラー>_<操作>・padProfiles・kpn_<コントローラー>）。
    // ゲームの設定に割り当てがあればそのゲーム専用として使い、無ければ共通を使う。

    /** このゲーム専用の割り当てがあるか */
    fun hasGameOverride(game: SharedPreferences): Boolean =
        game.all.keys.any { it == "padProfiles" || it.startsWith("key_") || it.startsWith("kp_") || it.startsWith("kpn_") }

    /** ゲームで使う割り当ての保存先（専用があればゲームの設定、無ければ共通） */
    fun effectivePrefs(global: SharedPreferences, game: SharedPreferences): SharedPreferences =
        if (hasGameOverride(game)) game else global

    /**
     * ゲーム専用の割り当てを初めて作る：今の共通の割り当て（コントローラーごとの分も含む）を写す。
     * 写した後は独立したコピーになるので、共通を変えてもゲーム専用は変わらず、逆も同じ。
     */
    fun ensureGameCopy(global: SharedPreferences, game: SharedPreferences) {
        if (hasGameOverride(game)) return
        val e = game.edit()
        for (a in Action.values()) e.putString("key_" + a.name, codesFor(global, a).joinToString(","))
        val profiles = readStringSet(global, "padProfiles")
        if (profiles.isNotEmpty()) {
            e.putStringSet("padProfiles", HashSet(profiles))
            for (p in profiles) {
                for (a in Action.values()) readString(global, "kp_${p}_" + a.name)?.let { e.putString("kp_${p}_" + a.name, it) }
                readString(global, "kpn_$p")?.let { e.putString("kpn_$p", it) }
            }
        }
        // 初期割り当ての対象外の記録も写す（ゲーム側で消したときに、入れ直されないように）
        val seeded = readStringSet(global, "padSeeded")
        if (seeded.isNotEmpty()) e.putStringSet("padSeeded", HashSet(seeded))
        e.apply()
    }

    /**
     * ゲーム専用の中で保存が消えた操作を、共通の今の値で埋め直す。
     * ゲーム側の編集画面で「最初に戻す」をしたとき用：消えた操作が初期値ではなく共通の割り当てに戻り、
     * 専用が「一部の操作だけ保存された中途半端な状態」にならない（専用は常に全操作ぶん揃っている前提で使うため）
     */
    fun refillGameFromGlobal(global: SharedPreferences, game: SharedPreferences) {
        val e = game.edit()
        var any = false
        for (a in Action.values()) if (!game.contains("key_" + a.name)) {
            e.putString("key_" + a.name, codesFor(global, a).joinToString(","))
            any = true
        }
        if (any) e.apply()
    }

    /** ゲーム専用の割り当てだけを消して、共通に戻す（ゲームのほかの設定は消さない） */
    fun resetGameOverride(game: SharedPreferences) {
        val e = game.edit()
        for (k in game.all.keys) if (k == "padProfiles" || k.startsWith("key_") || k.startsWith("kp_") || k.startsWith("kpn_")) e.remove(k)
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
        profile != null && (readStringSet(prefs, "padProfiles").contains(profile))

    fun profileName(prefs: SharedPreferences, profile: String) = readString(prefs, "kpn_$profile") ?: profile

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

    /** 今の出力先を表す名前（スピーカー・有線・USB・Bluetooth と機器名） */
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
