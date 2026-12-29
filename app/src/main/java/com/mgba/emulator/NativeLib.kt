package com.mgba.emulator

import android.view.Surface

/** mGBA 本体（libmgbadroid.so）への入口 */
object NativeLib {
    /** 開発版のコア（libmgbadroid_dev.so）を使っているか */
    val isDevCore: Boolean

    init {
        // 開発版のコアを動かす別のプロセス（:devcore）、または開発版のアプリでは libmgbadroid_dev.so を使う
        val wantDev = CoreSwitch.inDevProcess()
        isDevCore = if (wantDev) {
            System.loadLibrary("mgbadroid_dev"); true
        } else try {
            System.loadLibrary("mgbadroid"); false
        } catch (e: UnsatisfiedLinkError) {
            System.loadLibrary("mgbadroid_dev"); true
        }
    }

    // 止まったことを見つける（guard.c）
    const val GUARD_HALT_NO_IRQ = 1
    const val GUARD_LOOP_NO_IRQ = 2
    const val GUARD_BAD_JUMP = 3
    const val GUARD_ILLEGAL = 4
    const val GUARD_BIOS_STUB = 5
    const val GUARD_NO_PICTURE = 6
    /** [理由, PC, 起動からの秒数, 一度でも画面が描かれたか]。理由 0 = 動いている */
    @JvmStatic external fun guardPoll(): IntArray
    @JvmStatic external fun guardSetEnabled(on: Boolean)

    // キーのビット（GBA / GB 共通）
    const val KEY_A = 1 shl 0
    const val KEY_B = 1 shl 1
    const val KEY_SELECT = 1 shl 2
    const val KEY_START = 1 shl 3
    const val KEY_RIGHT = 1 shl 4
    const val KEY_LEFT = 1 shl 5
    const val KEY_UP = 1 shl 6
    const val KEY_DOWN = 1 shl 7
    const val KEY_R = 1 shl 8
    const val KEY_L = 1 shl 9

    // 周辺機器（getHardware の戻り値）
    const val HW_RUMBLE = 2
    const val HW_LIGHT_SENSOR = 4
    const val HW_GYRO = 8
    const val HW_TILT = 16
    const val HW_EREADER = 128
    const val HW_POCKETCAM = 0x10000

    // 大きな ROM の読み込み中の進み具合（段階）。Kotlin 側の用意とネイティブ側で共通の番号
    const val STAGE_CHECK = 0 // パッチの元の ROM が合うか確かめている（割合あり）
    const val STAGE_APPLY = 1 // アプリの側でパッチを当てている（割合あり：当てた数／全部）
    const val STAGE_READ = 2 // ネイティブが ROM を読み込んでいる（割合あり）
    const val STAGE_NATIVE_APPLY = 3 // ネイティブがパッチを当てている（割合あり：当てた数／全部）
    const val STAGE_CORE = 4 // コアが ROM を読み込んでいる（割合は出せない）

    /** 読み込みの進み具合の受け取り手（大きな ROM のときだけ EmulatorActivity が入れる） */
    @Volatile var loadProgressListener: ((stage: Int, done: Long, total: Long) -> Unit)? = null

    /** ネイティブから呼ばれる進み具合の知らせ（total <= 0 は割合なし） */
    @JvmStatic fun onNativeLoadProgress(stage: Int, done: Long, total: Long) {
        loadProgressListener?.invoke(stage, done, total)
    }

    /** ネイティブ側の進み具合の知らせを出すかどうか（大きな ROM の読み込み中だけ true にする） */
    @JvmStatic external fun setLoadProgressEnabled(on: Boolean)

    /**
     * ゲームを読み込む。
     * patches は順番に当てるパッチ。keys / vals は設定（mGBA の設定名、または android. で始まるアプリ独自の設定）
     */
    @JvmStatic external fun loadGame(romPath: String, savePath: String, patches: Array<String>?, keys: Array<String>?, vals: Array<String>?): Boolean
    @JvmStatic external fun unloadGame()
    @JvmStatic external fun setPaused(paused: Boolean)
    @JvmStatic external fun setKeys(keys: Int)
    @JvmStatic external fun setFastForward(speed: Int)
    @JvmStatic external fun setRewinding(on: Boolean)
    @JvmStatic external fun isRewindEnabled(): Boolean
    @JvmStatic external fun setAudioEnabled(on: Boolean)
    @JvmStatic external fun setAudioDiag(on: Boolean)
    @JvmStatic external fun reset()
    @JvmStatic external fun saveState(path: String): Boolean
    @JvmStatic external fun loadState(path: String): Boolean
    @JvmStatic external fun getSaveData(): ByteArray?
    @JvmStatic external fun restoreSaveData(data: ByteArray): Boolean
    @JvmStatic external fun getPlatform(): Int
    @JvmStatic external fun getVideoWidth(): Int
    @JvmStatic external fun getVideoHeight(): Int
    @JvmStatic external fun getGameTitle(): String
    @JvmStatic external fun getGameCode(): String
    /* 待ちなし版: コアのロックが取れなければ null を返す（表示専用） */
    @JvmStatic external fun tryGetGameTitle(): String?
    @JvmStatic external fun tryGetGameCode(): String?
    @JvmStatic external fun getScreenshot(): IntArray?
    @JvmStatic external fun setSurface(surface: Surface?)
    /** 0 = ドット、1 = くっきり、2 = なめらか */
    @JvmStatic external fun setFilterMode(mode: Int)
    @JvmStatic external fun setColorCorrection(on: Boolean)
    @JvmStatic external fun setFrameBlend(on: Boolean)
    @JvmStatic external fun setPowerSave(on: Boolean)

    // チート
    @JvmStatic external fun loadCheats(path: String): Boolean

    /** コア側のチートの組（読み込み順の番号）の有効・無効を切り替える。「押している間だけ効く」用。
     *  戻り値：実際に切り替えたかどうか（セッション中の歯止めで切り替えなかったとき・組が無いときは false） */
    @JvmStatic external fun setCheatSetEnabled(index: Int, enabled: Boolean): Boolean

    // センサー・周辺機器
    /** ワリオ（GBA ジャイロ）: GBARecomp の製品経路で作った sample offset を渡す。
     *  コア側（パッチ後の gpio.c の GbaGyro 移植）が capture の瞬間に最新値を読む */
    @JvmStatic external fun setGyroOffset(offset: Int)
    /** カービィ（GB MBC7）: 確立済み尺度で作った傾き入力を渡す。
     *  消費はコア素の mbc.c（値 = 0x81D0 + ((−入力) >> 21)、ラッチ込み） */
    @JvmStatic external fun setTilt(x: Int, y: Int)
    /** GBA 傾き: GBE+ のモデルで作った sensor_x / sensor_y を渡す。
     *  コア側（パッチ後の gpio.c）がラッチの瞬間に最新値を読む */
    @JvmStatic external fun setGbaTiltSensor(x: Int, y: Int)
    /** 0（真っ暗）〜 255（直射日光） */
    @JvmStatic external fun setLight(level: Int)
    /** ビット 0 = 今振動中、それより上 = 振動を始めた回数 */
    @JvmStatic external fun getRumble(): Int
    @JvmStatic external fun getRumbleDuty(): Int
    /** 入力が起きた時刻（SystemClock.uptimeMillis）を伝える */
    @JvmStatic external fun noteInputTime(uptimeMs: Long)
    /** Java の GC の回数 */
    @JvmStatic external fun setGcCount(n: Int)
    /** フルチェンジャー：コズミックキャラクターの番号（1〜70）の光を送る */
    @JvmStatic external fun fullChangerSend(id: Int)
    /** マルチプラストオンシステムのプラスターの番号 */
    @JvmStatic external fun setMposId(id: Int)
    /** AGB-006 でゾイドが受け取った動き（-1 = なし） */
    @JvmStatic external fun getZoidAction(): Int
    /** ソウルドールのファイルを読み直す・書き出す前に書く */
    @JvmStatic external fun soulDollReload()
    /** 見えないところで ROM を動かして確かめる（0 = 動いた） */
    @JvmStatic external fun bootTest(path: String, frames: Int): Int
    /** VBA-M のステート（.sgm）を取り込む */
    @JvmStatic external fun importVbaState(path: String): Boolean
    @JvmStatic external fun soulDollFlush()
    @JvmStatic external fun getHardware(): Int
    @JvmStatic external fun scanEReaderCard(data: ByteArray): Boolean
    @JvmStatic external fun setBattlechip(chip: Int)
    /** ポケットカメラが要求している大きさ（幅 shl 16 or 高さ）。要求がなければ 0 */
    @JvmStatic external fun getCameraRequest(): Int
    /** 白黒の明るさ（0〜255）を w×h で渡す */
    @JvmStatic external fun setCameraImage(gray: ByteArray, w: Int, h: Int)

    // メモリ検索
    /** mode: 0 = 新規（値が等しい）、1 = 等しい、2 = 増えた、3 = 減った、4 = 変わった、5 = 変わらない */
    @JvmStatic external fun memSearch(mode: Int, size: Int, value: Long): Int
    @JvmStatic external fun memResults(size: Int, max: Int): LongArray
    /** 書けたかどうか（セッション中・実績ハードコアで止められたときと、コアが無いときは false） */
    @JvmStatic external fun memWrite(address: Long, size: Int, value: Long): Boolean
    /** 頼まれた固定の状態になったかどうか（セッション中で止められたときと、固定の枠が満杯のときは false） */
    @JvmStatic external fun memFreeze(address: Long, size: Int, value: Long, enable: Boolean): Boolean

    // 通信ケーブル（Wi-Fi）
    /** 下位 16 ビット：0 = 使っていない、1 = 相手を待っている、2 = つながっている。上位：やりとりの回数 */
    @JvmStatic external fun getNetStatus(): Int
    /** 通信プレイで自分が何人目か（0 = 1P） */
    @JvmStatic external fun getNetPlayerId(): Int
    /** 通信の詳しい様子 [往復(µs), 今のつなぎ方, 選んだつなぎ方, 先回り成功, 待った, 食い違い] */
    @JvmStatic external fun getNetDetail(): IntArray?
    /** スローモーション（100 = 通常、50 = 半分、25 = 4 分の 1） */
    @JvmStatic external fun setSlowMotion(percent: Int)
    /** 音の出力先が Bluetooth か（音の遅れに絵を合わせる） */
    @JvmStatic external fun setAudioBluetooth(bt: Boolean)
    /** 遊んでいる途中でセーブの種類を変えて保存し直す（GBA） */
    @JvmStatic external fun changeSaveType(type: Int): Boolean
    /** GB の時計（MBC3）を Android の時刻に合わせる */
    @JvmStatic external fun alignRtc(): Boolean
    // ---- RetroAchievements ----
    @JvmStatic external fun raPollRequest(): Array<String>?
    @JvmStatic external fun raResponse(id: Int, status: Int, body: ByteArray?)
    @JvmStatic external fun raIdle()
    @JvmStatic external fun raPollEvent(): String?
    @JvmStatic external fun raTakeToken(): String?
    @JvmStatic external fun raAchievementList(): String?
    @JvmStatic external fun raUserAgent(): String
    /** 0 = 使っていない、1 = 動いている、2 = ハードコア */
    @JvmStatic external fun raState(): Int
    /** ロールバック通信 [状態, フレーム, 往復(µs), 巻き戻し回数, やり直したフレーム, 最大, 待った, ずれ, 遅れ] */
    @JvmStatic external fun getRollbackStats(): IntArray?

    // 通信ケーブル（2P）
    @JvmStatic external fun isLinked(): Boolean
    /** 2P の画面の大きさ（幅 shl 16 or 高さ） */
    @JvmStatic external fun getVideoSize2(): Int

    // 統計・ログ・その他
    /** 統計を arr に書く：[fps×10, 1 フレームの計算時間(µs), 音の遅延(ms), フレームスキップ, 音の途切れ回数, ランアヘッド]（毎回配列を作らない） */
    @JvmStatic external fun getStatsInto(arr: IntArray)
    /** Bluetooth のコントローラーの遅れ（フレーム）。自動のランアヘッドに足す */
    @JvmStatic external fun setPadExtraLag(frames: Int)
    /** 見つけた待機ループ（GBA）。なければ 0 */
    @JvmStatic external fun getIdleLoop(): Int
    /** ゲームがスリープ中か */
    @JvmStatic external fun isSleeping(): Boolean
    /** セーブの種類がゲームの途中で変わった回数 */
    @JvmStatic external fun getSaveTypeChanges(): Int
    /** 新しい版の mGBA のステートを、版の印を合わせて読んでみる */
    @JvmStatic external fun loadStateForce(path: String): Boolean
    /** チートの形式を見分ける（下位 8 ビット：形式、0x100：1 行目を外すと読める、-1：だめ） */
    @JvmStatic external fun detectCheatType(code: String): Int
    /** バーコードボーイ：読み取ったバーコード（数字 13 けた・8 けた）を送る */
    @JvmStatic external fun barcodeScan(digits: String): Boolean
    /** ゲームがボタンを読む行（フレームの始まりから。-1 = まだ） */
    @JvmStatic external fun getInputReadLine(): Int
    /** 音の出力を開き直す */
    @JvmStatic external fun audioReopen()
    /** 途切れの原因の回数：{ 計算, 出力, 切り替え, そのほか } */
    @JvmStatic external fun getUnderrunCauses(): IntArray
    @JvmStatic external fun getLog(): String
    @JvmStatic external fun extractRom(archivePath: String, outPath: String): Boolean
    @JvmStatic external fun getGbPaletteNames(): Array<String>

    // ---- 追加機能 ----
    /** スーパーゲームボーイの 2〜4P（player 1〜3） */
    @JvmStatic external fun setSgbKeys(player: Int, keys: Int)
    /** 音のチャンネル（GB 音源 0〜3、GBA の Direct Sound A=4・B=5）を鳴らす／止める */
    @JvmStatic external fun setAudioChannelEnabled(channel: Int, enable: Boolean)
    /** 音量（%） */
    @JvmStatic external fun setAudioFilter(gainPercent: Int)
    /** 残像（0 = なし〜100） */
    @JvmStatic external fun setGhosting(level: Int)
    /** v1.11.12：遊んでいる途中で変えた色の式・色の仕上げ・音の加工を反映する（android. つきのキー） */
    @JvmStatic external fun applyLive(keys: Array<String>, values: Array<String>)
    /** 画面効果（0 = なし、1 = 液晶の格子、2 = 走査線、3 = 輪郭をなめらかに） */
    @JvmStatic external fun setScreenEffect(fx: Int)
    /** 画面の明るさ（ガンマ）：100 = そのまま、50〜200（%） */
    @JvmStatic external fun setGamma(percent: Int)
    /** 有機ELの焼き付き対策（ピクセルシフト）：ゲーム画面をゆっくり少しずつずらす */
    @JvmStatic external fun setPixelShift(on: Boolean)
    @JvmStatic external fun setRunAhead(frames: Int)
    // 操作の記録・再生
    @JvmStatic external fun startRecording(statePath: String): Boolean
    @JvmStatic external fun stopRecording(keysPath: String): Boolean
    @JvmStatic external fun startPlayback(statePath: String, keysPath: String): Boolean
    /** 0 = なし、1 = 記録中、2 = 再生中 */
    @JvmStatic external fun getMovieMode(): Int
    /** 入力から表示まで（ms × 10） */
    @JvmStatic external fun getInputLatency(): Int
    // ビューアー
    @JvmStatic external fun readMemory(address: Long, size: Int): ByteArray?
    /** GBA は 512 色（背景 256 + スプライト 256）、GB は 64 色。ARGB */
    @JvmStatic external fun getPalettes(): IntArray?
    @JvmStatic external fun getIoRegisters(): IntArray?
    // 周辺機器
    /** ポケットプリンターで印刷された絵（幅 160、ARGB）。なければ null */
    @JvmStatic external fun takePrintedImage(): IntArray?
    /** e-カードの写真（ARGB）を読み取る */
    @JvmStatic external fun scanEReaderImage(argb: IntArray, w: Int, h: Int, tmpPath: String): Boolean
    /** フレームペーシング（Swappy）用 */
    @JvmStatic external fun setActivity(activity: android.app.Activity?)
    // 録画用の音
    @JvmStatic external fun setAudioCapture(on: Boolean)
    /** ステレオ 48kHz の音を読む。戻り値は読んだフレーム数 */
    @JvmStatic external fun readAudioCapture(out: ShortArray): Int

    // ---- Lua スクリプト・GDB・モバイルアダプタ GB ----
    @JvmStatic external fun loadScript(path: String): Boolean
    @JvmStatic external fun stopScripts()
    @JvmStatic external fun isScriptRunning(): Boolean
    /** buffersOnly = true なら console:createBuffer の表示だけ */
    @JvmStatic external fun getScriptOutput(buffersOnly: Boolean): String
    /** GDB の待ち受けを始める（GBA のみ） */
    @JvmStatic external fun startGdb(port: Int): Boolean
    @JvmStatic external fun stopGdb()
    @JvmStatic external fun isGdbActive(): Boolean
    /** 「自分の番号\n相手の番号」。モバイルアダプタを使っていなければ空 */
    @JvmStatic external fun getMobileNumbers(): String

    // ---- 遅延・軽さ（第11弾） ----
    /** 直近 1 秒で、ゲームがボタンを 1 回も読まなかったフレームの数 */
    @JvmStatic external fun getLagFrames(): Int
    /** 自動で決めたランアヘッド（-1 = 測っている途中、-2 = 自動ではない） */
    @JvmStatic external fun getAutoRunAhead(): Int
    /** 自動で決めたフレームディレイ（ms。-1 = 自動ではない） */
    @JvmStatic external fun getAutoFrameDelay(): Int
    /** GPU で描いているとき、毎フレーム絵を CPU 側に写す（録画用） */
    @JvmStatic external fun setFrameReadback(on: Boolean)

    // ---- 互換性（第12弾） ----
    /** 通信ケーブルの 2P〜4P（player は 1〜3） */
    @JvmStatic external fun setKeysN(player: Int, keys: Int)
    @JvmStatic external fun setSurfaceN(player: Int, surface: android.view.Surface?)
    @JvmStatic external fun getVideoSizeN(player: Int): Int
    /** つないでいる台数（つないでいなければ 1） */
    @JvmStatic external fun getLinkCount(): Int
    @JvmStatic external fun undoLoadState(): Boolean
    @JvmStatic external fun canUndoLoadState(): Boolean
    /** 0 = 読める、1 = 別のゲーム、2 = 新しい版（読めない）、3 = 古い版、4 = ステートではない、5 = 機種が違う、6 = 同じゲームの別の版（パッチの違い） */
    @JvmStatic external fun checkState(path: String): Int
    /** [出してから画面に出るまで（µs、-1 = 測れない）, 測った枚数, 今 Vulkan か（1/0）, 描き始めの自動調整（µs）] */
    @JvmStatic external fun getPresentLatency(): IntArray?
    /** Vulkan を使うか（画面を付け直すと切り替わる） */
    @JvmStatic external fun setRendererVulkan(on: Boolean)

    /** 第31弾：連射のボタン（mask）と速さ（rate フレームで 1 往復）。エミュの中でフレームに合わせて切り替える */
    @JvmStatic external fun setTurbo(mask: Int, rate: Int)

    /** 第29弾：端末が熱い（高画質の拡大・音の補間・重い音の効果を軽くする） */
    @JvmStatic external fun setThermalLight(on: Boolean)


    /** 第28弾：メモリーが足りないとき（onTrimMemory の level） */
    @JvmStatic external fun trimMemory(level: Int)

    /** 第28弾：別のスレッドで書いているセーブ・ステートが書き終わるまで待つ */
    @JvmStatic external fun flushWrites()

    /** 書き終わるまで待ち、書き込み係で失敗があったかどうかまで返す（成功の知らせを出す前に確かめる用） */
    @JvmStatic external fun flushWritesOk(): Boolean

    /** 第28弾：モバイル回線の Network の番号（0 = なし）。通信プレイで両方の回線から送る */
    @JvmStatic external fun setCellNetwork(handle: Long)

    /** ロールバック通信の観戦中：空いた席に入りたいと頼む */
    @JvmStatic external fun rbRequestJoin()
    /** GameShark・アクションリプレイのセーブ（.sps・.xps・.gsv）を、ゲームの ROM と合わせて mGBA の電池セーブにする */
    @JvmStatic external fun convertSharkSave(romPath: String, inPath: String, outPath: String): Boolean
    /** 今のゲームの CRC32（パッチを当てたあと） */
    @JvmStatic external fun getRomCrc(): Int
    /** 電源を入れたままカートリッジを差し替える */
    @JvmStatic external fun swapCartridge(romPath: String, savePath: String): Boolean

    // ---- 下画面コンパニオン（companion.c） ----
    // GBA DS 型: 裏の第2コアでマップを取り込む
    @JvmStatic external fun companionMapStart(romPath: String, wire: String): Boolean
    @JvmStatic external fun companionMapStop()
    /** [幅, 高さ, フレーム数, 暗転中か(0/1), アニメ間隔フレーム, トグル可否(0/1), 別表示中か(0/1), 表示可否(0/1)]。動いていなければ null。表示可否は GBA DS 型で取り込みができていない間に 0 になる */
    @JvmStatic external fun companionMapInfo(): IntArray?
    /** 指定フレームを ARGB で返す */
    @JvmStatic external fun companionMapFrame(index: Int): IntArray?
    /** GEN-14 トグル: ページ送り、または見え方の切り替え */
    @JvmStatic external fun companionMapToggle()
    /** 下画面のコンパニオン（マップ）表示が開いているか。開いていない間は、状態の写しを伴う裏の取り込みを止める */
    @JvmStatic external fun companionMapSetOpen(open: Boolean)

    // PokeDaisy 型: 本体コアのメモリの一括読み（読み取り専用。segment は GB のバンク指定、-1 で通常）
    @JvmStatic external fun companionDaisyRead(addr: Long, len: Int, segment: Int): ByteArray?

    // PokeDaisy 型: 書き込み操作（原本 pk_call の移植）。操作スコープ（ActionBegin/End）の中だけ
    // ゲームの関数呼び出しと書き込みができる。利用者がボタンを押した処理からのみ使う
    @JvmStatic external fun companionDaisyActionBegin(): Boolean
    @JvmStatic external fun companionDaisyActionEnd()
    /** ゲームの Thumb 関数を呼ぶ。戻り値 r0。-1 = 戻らなかった、-2 = 今は呼べない */
    @JvmStatic external fun companionDaisyCall(fn: Long, a0: Long, a1: Long, a2: Long, a3: Long): Long
    @JvmStatic external fun companionDaisyCallSafe(): Boolean
    /** 操作スコープ内専用の読み取り */
    @JvmStatic external fun companionDaisyReadAction(addr: Long, len: Int, segment: Int): ByteArray?
    /** 書き込み（GBA は EWRAM/IWRAM、GBは WRAM のみ。原本 pk_api_write と同じ範囲） */
    @JvmStatic external fun companionDaisyWrite(addr: Long, data: ByteArray): Boolean
    /** バトルのターンボタン用のスクリプト入力（exclusive の間は利用者のキーを遮断する） */
    @JvmStatic external fun companionDaisySetScriptKeys(bits: Int, exclusive: Boolean)

    // GBADuo 型: パックの Lua
    @JvmStatic external fun companionPackLoad(dir: String, script: String, gameScript: String?, code: String, variant: String?): Boolean
    /** game.lua の frame() からの書き込み許可（パックの権限・全体設定・このゲームの許可が揃ったときだけ true） */
    @JvmStatic external fun companionPackSetGameWrite(allowed: Boolean)
    @JvmStatic external fun companionPackUnload()
    @JvmStatic external fun companionPackLastError(): String?
    /** パックがこの ROM に対応しない理由。対応する（か probe が無い）なら null */
    @JvmStatic external fun companionPackProbe(): String?
    @JvmStatic external fun companionPackSetUi(keys: Array<String>, values: Array<Any?>)
    /** update(ui) の結果を JSON で返す。失敗したら null */
    @JvmStatic external fun companionPackUpdate(): String?
    /** actions.<name> を呼ぶ。引数は JSON 配列。書き込み可否は mayWrite で渡す */
    @JvmStatic external fun companionPackCall(name: String, argsJson: String?, mayWrite: Boolean): String?
    /** input.confirm() の予約を取り出す */
    @JvmStatic external fun companionPackTakeConfirm(): Boolean
    /** game.lua が使えなくなったことの知らせを取り出す（読み込み失敗・frame() の連続失敗で停止）。無ければ null */
    @JvmStatic external fun companionGameTakeError(): String?
    /** "gfx:..." キーの絵を [幅, 高さ, ARGB...] で返す */
    @JvmStatic external fun companionPackImage(key: String): IntArray?
}
