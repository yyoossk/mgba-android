package com.mgba.emulator

import android.content.Context
import android.content.Intent
import android.content.SharedPreferences
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Color
import android.graphics.RectF
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.PowerManager
import android.os.VibrationEffect
import android.os.Vibrator
import android.os.VibratorManager
import android.text.InputType
import android.view.Gravity
import android.view.ViewGroup
import android.view.InputDevice
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.SurfaceHolder
import android.view.SurfaceView
import android.view.View
import android.view.ViewTreeObserver
import android.view.WindowManager
import android.widget.AdapterView
import android.widget.ArrayAdapter
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ListView
import android.widget.TextView
import android.widget.Toast
import androidx.activity.OnBackPressedCallback
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.math.abs
import kotlin.math.log10
import kotlin.math.min

/** ゲームを遊ぶ画面 */
open class EmulatorActivity : AppCompatActivity(), SurfaceHolder.Callback, SensorEventListener {

    private lateinit var store: RomStore
    private lateinit var rom: File
    private var romName = ""
    /** フォルダのゲームのとき、その項目（セーブはその場所のファイル自体を使う。FolderSave） */
    private var folderGameEntry: RomStore.RomEntry? = null
    private lateinit var config: GameConfig
    private lateinit var surface: SurfaceView
    private lateinit var pad: GamepadView
    /** ゲームごとに選んだ自分の枠（ゲームの画面の上に重ね、穴からゲームが見える） */
    private lateinit var borderView: android.widget.ImageView
    private var customBorder: CustomBorder.Border? = null
    private lateinit var stats: TextView
    // 通信ケーブル（2 本目のゲーム）
    private var rom2: File? = null
    private var surface2: SurfaceView? = null
    /** 通信ケーブルの 2P〜4P の画面（[0] が 2P） */
    private val linkSurfaces = ArrayList<SurfaceView>()
    private var linkRoms = listOf<File>()
    private var linkCount = 1
    private var linked = false
    private var activePlayer = 0
    private var netMode = -1   // -1 = 使わない、0 = 部屋を作る、1 = 入る
    private var netPlan: NetPlan? = null
    private var friendStampDone = false // フレンドの対戦日をこのセッションで記録済みか
    private val rematchTracker = RematchTracker() // 通信がつながったあと切れたら「もう一度」を出す判定
    private var rematchPending = false // 「もう一度」を出すべきだが、メニューが開いているなど今は出せない
    private var rematchOfferPending = false // 「もう一度」の提案を出すべきだが、ほかのダイアログが出ていて今は出せない（見張りの次の観測で出し直す）
    private var reconnectMachine: ReconnectMachine? = null // 自動再接続の進行（切れた画面・試行中の画面の両方が持つ）
    private var reconnectBackoffPending = false // 再接続のカウントダウンを出すべきだが、メニューが開いているなど今は出せない
    private var reconnectDialog: AlertDialog? = null // 自動再接続のカウントダウン表示
    private val reconnectHandler = Handler(Looper.getMainLooper())
    private var reconnectTick: Runnable? = null
    private var btBridge: BluetoothBridge? = null
    private lateinit var playerLabel: TextView
    private lateinit var scriptOverlay: TextView
    private val global by lazy { GameConfig.globalPrefs(this) }

    private var loaded = false
    /** 大きな ROM の裏読み込み中に画面が閉じられた印。読み込み側が、終わった後に
     * 自分でコアを片付けるかどうかを判断する（onDestroy は loaded=false のため通らない） */
    @Volatile private var loadAborted = false
    /** コアの後始末（unloadGame）を、読み込みスレッドと onDestroy の両方から二重に
     * 行わないための取り合い。取れた側だけが片付ける */
    private val coreUnloadLock = Any()
    private var coreUnloadClaimed = false
    private fun claimCoreUnload(): Boolean = synchronized(coreUnloadLock) {
        if (coreUnloadClaimed) false else { coreUnloadClaimed = true; true }
    }
    /** 開発版のコアで動いている画面か（EmulatorDevActivity） */
    open val runsDevCore: Boolean get() = false
    // 止まったときの自動の試し直し（第22弾）
    private var retryStep = -1                       // この起動で試している設定の番号（-1 = ふだんの設定）
    private var retryOverrides: Map<String, String> = emptyMap()
    private var hangReported = false                  // 今の止まり方はもう知らせた
    private var hangDialogPending = false             // ハングの知らせを保留中（出せる条件が整うまで出さない）
    private var hangPendingCause = 0                  // 保留中の知らせの材料（止まったときの値のまま出す）
    private var hangPendingPc = 0
    private var hangPendingAtBoot = false
    // v1.11.12：起動したときの「起動し直さないと変わらない設定」（機種・色づけ・枠など）と、その場で変えられる設定
    private var bootSig: String? = null
    private var promptedSig: String? = null
    private var liveCfg: Map<String, String> = emptyMap()
    private var bootGameCode = ""
    /** 起動した GBA ROM のリビジョン（ヘッダー 0xBC。GB／読めないときは null）。FRLG 日本版のシードアドレス判定に使う */
    private var bootRomRevision: Int? = null
    /** 起動した ROM が色違い対応ハックロムの登録ビルドなら、その対応（computeBootInfo で名前＋CRC32 で決める） */
    private var bootShinyHack: PokeShinyHackTable.Entry? = null
    /** 名前は登録ハックロムに当たるが CRC が登録外のビルド（対応しない。素の版のアドレスへの代替もしない） */
    private var bootShinyHackBlocked = false
    /** 起動した ROM のポケモン判定（ハブの出し分け用。起動時にヘッダーから 1 回だけ決める） */
    private var bootPokeDetection: PokeDetection = PokeDetection.Unknown
    /** 起動した ROM の第 1 世代ポケモン同定（バグ技支援ハブの出し分け用。起動時にヘッダーから 1 回だけ決める） */
    private var bootGen1Detection: Gen1Detection = Gen1Detection.NotGen1
    private var bootRefresh = 60f
    private var hungNow = false                       // 止まっている（このまま閉じても続きのステートを残さない）
    private var retryOkTicks = 0
    private var retryAsked = false
    private var retryKeepDialog: AlertDialog? = null  // 「設定を残すか」の確認（直接表示なので、表示中かどうかをここで持つ）
    private var hangDialog: AlertDialog? = null       // ハングの知らせ（直接表示なので、表示中かどうかをここで持つ。パネルの門番が見る）
    private var pressLayer: PadPressLayer? = null
    /** 入力表示の重ね表示（設定 inputDisplay がオンのときだけ作る。オフでは null のまま） */
    private var inputDisplayView: InputDisplayView? = null
    /** ポケモン第3世代シード表示の重ね表示（設定 pokeSeedOverlay がオンで、対応 ROM のときだけ作る。それ以外では null のまま） */
    private var pokeSeedView: PokeSeedView? = null
    private var pokeSeedEntry: PokeSeedTable.Entry? = null
    private var pokeSeedLastSeed: Long? = null
    /** 前回表示したときの消費数（分かっているときだけ）。次回の消費数は前回からの前進ぶんだけ数えて出す */
    private var pokeSeedLastAdv: Long? = null
    /** シード表示の定期読み直し（約 150ms ごと。View が無い・画面が閉じたら止まる） */
    private val pokeSeedPoll = object : Runnable {
        override fun run() {
            val view = pokeSeedView ?: return
            if (isFinishing || isDestroyed) return
            pollPokeSeed(view)
            handler.postDelayed(this, 150L)
        }
    }
    /** 「次の色違いまで」表示の重ね表示（設定 pokeShinyOverlay がオンで、対応 ROM のときだけ作る。それ以外では null のまま） */
    private var pokeShinyView: PokeSeedView? = null
    private var pokeShinySeedAddr: Long? = null
    private var pokeShinySb2: PokeShinyTable.Entry? = null
    /** 表示中のハックロム対応（ハックロムのときだけ。素の版のときは null） */
    private var pokeShinyHack: PokeShinyHackTable.Entry? = null
    /** ハックロム用アンカー（走査の起点にした時点の sfc32 状態と表ID・裏ID） */
    private var pokeShinyHackAnchor: IntArray? = null
    private var pokeShinyHackAnchorIds: Int = 0
    private var pokeShinyTarget: PokeShinyTarget = PokeShinyTarget.STATIONARY
    /** アンカー（走査の起点にした時点のシードと表ID・裏ID、狙う対象）。張り直すたびに世代を進める */
    private var pokeShinyAnchorSeed: Int? = null
    private var pokeShinyAnchorIds: Int = 0
    private var pokeShinyAnchorTarget: PokeShinyTarget = PokeShinyTarget.STATIONARY
    /** アンカーから色違いまでの進数。走査が終わるまでは null のまま */
    private var pokeShinyFound: Long? = null
    /** 走査が終わったか（見つからなかったときも true。見つからなかった間は数を出さない） */
    private var pokeShinyScanDone: Boolean = false
    private var pokeShinyScanGen: Int = 0
    /** 色違い表示の定期読み直し（約 150ms ごと。シード表示と同じ間隔） */
    private val pokeShinyPoll = object : Runnable {
        override fun run() {
            val view = pokeShinyView ?: return
            if (isFinishing || isDestroyed) return
            pollPokeShiny(view)
            handler.postDelayed(this, 150L)
        }
    }
    /** 第 1 世代ウォッチ表示の重ね表示（設定 pokeGen1WatchOverlay がオンで、同定済みの第 1 世代ポケモンのときだけ作る。それ以外では null のまま） */
    private var gen1WatchView: PokeGen1WatchView? = null
    private var gen1WatchPins: List<Gen1WatchPin> = emptyList()
    private var gen1WatchLastText: String? = null
    /** 前回表示したときの読み取りバイト列。値が変わっていないときは文字列化しない */
    private var gen1WatchLastBytes: List<ByteArray?>? = null
    /** ウォッチ表示の定期読み直し（約 180ms ごと。View が無い・画面が閉じたら止まる） */
    private val gen1WatchPoll = object : Runnable {
        override fun run() {
            val view = gen1WatchView ?: return
            if (isFinishing || isDestroyed) return
            pollGen1Watch(view)
            handler.postDelayed(this, 180L)
        }
    }
    /** onCreate で作る画面の土台（applySettings から入力表示を足す・外すために保持） */
    private var emuRoot: FrameLayout? = null
    private var patchNames: List<String> = emptyList() // 当てたパッチ（ステートに版を書き添える）
    private var menuOpen = false
    /** この画面が前面か（下画面パネルの操作の門番用。onResume で立て、onPause で落とす） */
    private var panelForeground = false
    private var fastForward = false

    // ---- プレイ時間の記録 ----
    // 数えるのは「ゲームが読み込まれていて、画面が表に出ていて（PiP・裏で再生のときも含む）、
    // ユーザーの一時停止でもゲーム中のメニューでもパッド配置の編集中でもない」ときだけ。
    // アプリ自身の一時停止の判定（userPaused || menuOpen || pad.editMode）とライフサイクルに
    // 合わせている。表示専用の記録なので、
    // エミュレーションの状態には一切触らない（通信プレイでも相手と食い違うことはない）。
    private var ptSegStart = 0L // 今の「動いている区間」の始まり（elapsedRealtime）。0 = 動いていない
    // 区間の始まりに対応する壁時計（currentTimeMillis）。日別集計で日をまたぐ区間を割るために使う。
    // 区間の終わりの壁時計は「始まり + elapsedRealtime の差分」で求めるので、区間の長さは
    // 従来の delta と必ず一致し、途中で時計が変わっても長さがずれることはない
    private var ptSegStartWall = 0L
    private var ptForeground = false // 画面が表に出ているか（onPause の PiP・裏再生の早期 return では落とさない）
    private var ptSessionMs = 0L // このセッションで確定したプレイ時間の合計（ミリ秒）。sessionPlayMs が読む

    private fun ptRunning(): Boolean =
        loaded && !userPaused && !menuOpen && !pad.editMode && (ptForeground || bgPlaying)

    /** 状態が変わったところで呼ぶ。今の状態に合わせて区間を始めたり、確定させて保存したりする */
    private fun ptSync() {
        val now = android.os.SystemClock.elapsedRealtime()
        if (ptRunning()) {
            if (ptSegStart == 0L) {
                ptSegStart = now
                ptSegStartWall = System.currentTimeMillis()
            }
        } else if (ptSegStart != 0L) {
            val delta = now - ptSegStart
            val startWall = ptSegStartWall
            ptSegStart = 0L
            ptSegStartWall = 0L
            if (delta > 0) {
                runCatching { store.addPlayTimeInterval(romName, startWall, startWall + delta) }
                ptSessionMs += delta
            }
        }
    }

    /** 動いている区間をいったん確定させる（落ちても失うのは少しで済むよう、定期的に呼ぶ） */
    private fun ptFlush() {
        if (ptSegStart == 0L) return
        val now = android.os.SystemClock.elapsedRealtime()
        val delta = now - ptSegStart
        val startWall = ptSegStartWall
        ptSegStart = now
        ptSegStartWall = startWall + delta
        if (delta > 0) {
            runCatching { store.addPlayTimeInterval(romName, startWall, startWall + delta) }
            ptSessionMs += delta
        }
    }

    private val ptFlusher = object : Runnable {
        override fun run() {
            ptFlush()
            handler.postDelayed(this, 30_000)
        }
    }

    // ---- 定期オートステート ----
    // 遊んでいる間、設定した間隔（分）で「続き」専用ステート（.ssresume）を新しい状態に保つ。
    // アプリが落ちたり端末に落とされたりしても、次回そのゲームを起動したときに続きから
    // 再開するか聞ける（askLoadResumeState と同じファイル・同じ流れ）。スロット 1〜6 と
    // その履歴には触らない。終了時の自動ステート（スロット 0）とは別の仕組みで、
    // どちらか一方を切っても、もう一方には影響しない。
    // 数えるのは「動いている時間」だけ（ptRunning と同じ判定）。通信・リンク中は相手と
    // ずれるため、保存する場所そのもので判定して保存しない。
    private var asIntervalMin = 0 // 設定（分）。0 = オフ。cacheTickSettings で読み直す
    private var asAccumMs = 0L    // 前回の保存から数えた「動いている時間」
    private var asLastMs = 0L     // 前回 ticker で測った時刻（elapsedRealtime）。0 = まだ測っていない

    /** ticker から毎回呼ばれる。間隔が来たら、続き用ステートを静かに保存する */
    private fun autoStateTick() {
        val now = android.os.SystemClock.elapsedRealtime()
        val last = asLastMs
        asLastMs = now
        if (asIntervalMin <= 0 || last == 0L) return
        if (!ptRunning() || linked || hungNow || rewindHeld) return // 動いているときだけ数える
        val d = now - last
        if (d in 1..5_000) asAccumMs += d // ticker が止まっていた間の時間は数えない
        if (asAccumMs < asIntervalMin * 60_000L) return
        asAccumMs = 0
        // 失敗しても遊びは止めない（知らせもしない）。次の間隔でまた試す
        val file = store.resumeStateFile(romName)
        if (runCatching { NativeLib.saveState(file.absolutePath) }.getOrDefault(false)) markStateVersion(file)
    }
    private var wbAccumMs = 0L    // 前回の書き戻しから数えた「動いている時間」
    private var wbLastMs = 0L     // 前回 ticker で測った時刻（elapsedRealtime）。0 = まだ測っていない

    /**
     * ticker から毎回呼ばれる。間隔が来たら、フォルダ／共有フォルダへ書き戻す。
     * 書き戻しは従来 onPause（と裏再生の終了時）だけで、アプリが落ちたり
     * 強制終了されたりすると一切走らなかった。遊んでいる間に定期的に
     * 書き戻しておくことで、異常終了でも失われる進行を間隔分までに抑える。
     * 数えるのは「動いている時間」だけ（続き用ステートと同じ判定）。
     * 書き戻し先の条件は onPause の書き戻しと同じ（最初のセーブのときだけ、
     * 共有フォルダ設定かフォルダのゲームのどちらかがあるとき）。
     */
    private fun writeBackTick() {
        val now = android.os.SystemClock.elapsedRealtime()
        val last = wbLastMs
        wbLastMs = now
        if (last == 0L) return
        if (!ptRunning() || linked || netMode >= 0 || hungNow) return
        if (!store.isOriginalSaveSelected(romName)) return
        if (SaveSync.folder(this) == null && folderGameEntry == null) return
        val d = now - last
        if (d in 1..5_000) wbAccumMs += d // ticker が止まっていた間の時間は数えない
        if (wbAccumMs < WRITEBACK_INTERVAL_MS) return
        wbAccumMs = 0
        val app = applicationContext
        val name = romName
        val fe = folderGameEntry
        // 書き戻し自体は裏の糸で行う（相手の応答待ちで画面を止めないため）
        Thread {
            val data = runCatching { NativeLib.getSaveData() }.getOrNull()
            if (data != null) {
                if (SaveSync.folder(app) != null) SaveSync.syncOut(app, name, data)
                if (fe != null) FolderSave.writeBack(app, fe, data)
            }
        }.start()
    }
    private var touchKeys = 0
    /** 2 つ目の画面のタッチコントローラーが今押している鍵。メイン画面のタッチと同じ合流点（pushKeys）で混ぜる */
    private var panelKeys = 0
    /** 2 つ目の画面のタッチコントローラーの連射ボタンで押している鍵（touchTurbo と同じ作りのビット） */
    private var panelTurbo = 0
    /** 2 つ目の画面のタッチコントローラーで押されている間の巻き戻し（メイン画面側は mainPadRewind） */
    private var panelRewind = false
    /** メイン画面のタッチコントローラーで押されている間の巻き戻し */
    private var mainPadRewind = false
    /** 2 つ目の画面に表示中のタッチコントローラー（無いときは null）。表示の有無はパネル側が持つ */
    private var panelPad: GamepadView? = null
    private var hwKeys = 0
    private var axisKeys = 0
    private var touchTurbo = 0     // タッチの連射ボタンで押している GBA のキー
    private var hwTurbo = 0        // ゲームパッドの連射ボタンで押している GBA のキー
    private var turboPhase = 0
    private var turboRate = 4
    private var rewindHeld = false
    private var keyTable: Map<Int, KeyMap.Action> = emptyMap()
    /** RetroAchievements の通信（使っているときだけ） */
    private var cheevos: Cheevos? = null
    /** コントローラーごとの割り当て（専用のものがあれば自動で使う）。端末の ID → 表 */
    private val deviceTables = HashMap<Int, Map<Int, KeyMap.Action>>()
    /** 今のゲームで使う割り当ての保存先（ゲーム専用があればゲームの設定、無ければ共通）。applySettings で決める */
    private var keyPrefs: SharedPreferences? = null

    private fun tableFor(event: KeyEvent): Map<Int, KeyMap.Action> {
        if (event.deviceId <= 0) return keyTable
        return deviceTables.getOrPut(event.deviceId) {
            val prefs = keyPrefs ?: global
            val profile = KeyMap.profileOf(event.device)
            // 初めて見る機器で、その機種用の割り当てがまだ無ければ、機種に合わせた初期割り当てを入れる
            // （対象は Joy-Con の片方だけ。それ以外は PadSeed.seedIfNeeded が何もしない）
            if (!KeyMap.hasProfile(prefs, profile)) event.device?.let { PadSeed.seedIfNeeded(prefs, it) }
            if (KeyMap.hasProfile(prefs, profile)) {
                Toast.makeText(this, getString(R.string.keymap_profile_used, KeyMap.profileName(prefs, profile!!)), Toast.LENGTH_SHORT).show()
                KeyMap.table(prefs, profile)
            } else keyTable
        }
    }
    private var deadzone = 0.35f
    private var videoW = 240
    private var videoH = 160
    private var hardware = 0
    /** センサーゲーム中に固定した画面の向き（ActivityInfo の値。-1＝固定していない） */
    private var sensorLockOrientation = -1
    private val handler = Handler(Looper.getMainLooper())

    // 録画・多人数・画像
    private var recorder: ScreenRecorder? = null
    private var recordFile: File? = null
    // 停止の後始末（保存写しと削除）を裏のスレッドで行っている間の一時ファイル。
    // 次の録画を始めるときの古い一時ファイル掃除で、後始末中のものだけは消さないために覚えておく
    @Volatile private var recordFinalizingFile: File? = null
    private val multiPad = MultiPad()
    private var cameraPicture: android.graphics.Bitmap? = null
    private var thermalReduced = false
    private var thermalLightOn = false
    private var rumbleAmp = 255

    private val pickEReaderImage = registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) scanEReaderUri(uri)
    }

    /** e-カードの写真（画像）からドットコードを読む。読みと走査は裏のスレッド
     * （ファイル選択・撮影のコールバック＝メインスレッドで大きな画像を処理すると画面が固まるため）。
     * 知らせと続き（onDone）は UI スレッドで、従来どおりの順序で出す */
    private fun scanEReaderUri(uri: android.net.Uri, onDone: (() -> Unit)? = null) {
        Thread {
            // 大きすぎる写真は、長い辺が 4000 くらいまで縮めて読む（メモリーが足りなくならないように）
            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            runCatching { contentResolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, bounds) } }
            var sample = 1
            while (maxOf(bounds.outWidth, bounds.outHeight) / sample > 4000) sample *= 2
            val bmp = runCatching { contentResolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, BitmapFactory.Options().apply { inSampleSize = sample }) } }.getOrNull()
            val ok = bmp != null && run {
                val px = IntArray(bmp.width * bmp.height)
                bmp.getPixels(px, 0, bmp.width, 0, 0, bmp.width, bmp.height)
                NativeLib.scanEReaderImage(px, bmp.width, bmp.height, File(cacheDir, "ereader.raw").absolutePath)
            }
            runOnUiThread {
                Toast.makeText(this, if (ok) R.string.ereader_ok else R.string.ereader_failed, Toast.LENGTH_SHORT).show()
                onDone?.invoke()
            }
        }.apply { isDaemon = true }.start()
    }

    /** 第29弾：カメラで e-カードを写して読む（端末のカメラのアプリで撮る） */
    private var eReaderPhotoUri: android.net.Uri? = null
    private val takeEReaderPhoto = registerForActivityResult(ActivityResultContracts.TakePicture()) { ok ->
        val uri = eReaderPhotoUri
        if (ok && uri != null) {
            // 読み終わってから続けて読むか聞く（読みは裏のスレッドになったため、続きは完了時に出す）
            scanEReaderUri(uri) {
                // 第29弾：続けて読む：次の 1 枚（裏面・次のカード）を撮るか聞く
                if (eReaderBurst) {
                    eReaderBurstCount++
                    // 写真の受け取りで戻った時点でゲームは再開している。聞いている間は止めておく
                    // （importState の確認ダイアログと同じ流儀）
                    menuOpen = true
                    NativeLib.setPaused(true)
                    ptSync()
                    showDialog(PadDialog(this)
                        .setMessage(getString(R.string.ereader_burst_next, eReaderBurstCount))
                        .setPositiveButton(R.string.ereader_burst_shoot) { _, _ -> shootEReader() }
                        .setNegativeButton(R.string.ereader_burst_done) { _, _ -> eReaderBurst = false })
                }
            }
        } else {
            eReaderBurst = false
            Toast.makeText(this, R.string.ereader_photo_cancel, Toast.LENGTH_SHORT).show()
        }
    }
    private var eReaderBurst = false
    private var eReaderBurstCount = 0

    /** 第29弾：ポケットカメラの電池セーブから撮った写真（最大 30 枚）を取り出して、ギャラリーに PNG で保存する */
    private fun exportCameraAlbum() {
        val sram = runCatching { NativeLib.getSaveData() }.getOrNull()
        if (sram == null || sram.size < 0x20000) {
            Toast.makeText(this, R.string.camera_album_none, Toast.LENGTH_SHORT).show()
            return
        }
        val shades = intArrayOf(0xFFFFFF, 0xAAAAAA, 0x555555, 0x000000)
        val stamp = MediaSaver.stamp()
        var saved = 0
        for (slot in 0 until 30) {
            // 0x11B2 から 30 バイト：使っている枠（0xFF は空き・消したもの）
            if ((sram[0x11B2 + slot].toInt() and 0xFF) == 0xFF) continue
            val base = 0x2000 + slot * 0x1000
            val px = IntArray(128 * 112)
            var any = false
            for (ty in 0 until 14) for (tx in 0 until 16) {
                val t = base + (ty * 16 + tx) * 16
                for (row in 0 until 8) {
                    val lo = sram[t + row * 2].toInt() and 0xFF
                    val hi = sram[t + row * 2 + 1].toInt() and 0xFF
                    for (bit in 0 until 8) {
                        val c = ((lo shr (7 - bit)) and 1) or (((hi shr (7 - bit)) and 1) shl 1)
                        if (c != 0) any = true
                        px[(ty * 8 + row) * 128 + tx * 8 + bit] = shades[c]
                    }
                }
            }
            if (!any) continue
            if (MediaSaver.savePng(this, "pocketcamera_${stamp}_%02d".format(slot + 1), px, 128, 112, 4) != null) saved++
        }
        Toast.makeText(this, if (saved > 0) getString(R.string.camera_album_saved, saved) else getString(R.string.camera_album_none), Toast.LENGTH_LONG).show()
    }
    private fun shootEReader() {
        runCatching {
            val dir = File(cacheDir, "camera").apply { mkdirs() }
            val f = File(dir, "ereader.jpg")
            val uri = androidx.core.content.FileProvider.getUriForFile(this, "$packageName.files", f)
            eReaderPhotoUri = uri
            Toast.makeText(this, R.string.ereader_photo_hint, Toast.LENGTH_LONG).show()
            takeEReaderPhoto.launch(uri)
        }.onFailure { Toast.makeText(this, R.string.ereader_failed, Toast.LENGTH_SHORT).show() }
    }
    private val pickCameraImage = registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) {
            // 読みとデコードは裏のスレッド（ファイル選択のコールバック＝メインスレッドで大きな画像を処理すると画面が固まるため。
            // e リーダーの scanEReaderUri と同じ流儀）。知らせとカメラの解除・後始末だけ UI スレッドで行う
            Thread {
                // 大きすぎる写真は、長い辺が 4000 くらいまで縮めて読む（e リーダーと同じ流儀。メモリーが足りなくならないように）
                val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
                runCatching { contentResolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, bounds) } }
                var sample = 1
                while (maxOf(bounds.outWidth, bounds.outHeight) / sample > 4000) sample *= 2
                val bmp = runCatching { contentResolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, BitmapFactory.Options().apply { inSampleSize = sample }) } }.getOrNull()
                runOnUiThread {
                    cameraPicture = bmp
                    if (cameraPicture != null) {
                        runCatching { androidx.camera.lifecycle.ProcessCameraProvider.getInstance(this).get().unbindAll() }
                        cameraBound = false
                        Toast.makeText(this, R.string.camera_picture_set, Toast.LENGTH_SHORT).show()
                    } else {
                        Toast.makeText(this, R.string.camera_picture_failed, Toast.LENGTH_SHORT).show()
                    }
                }
            }.apply { isDaemon = true }.start()
        }
    }
    private val pickScript = registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) {
            val name = store.displayName(uri) ?: "script.lua"
            val f = File(store.scriptDir, name.replace(Regex("[\\\\/:*?\"<>|]"), "_"))
            // 写しは上限つきで裏のスレッド（コールバック＝メインスレッドで大きなファイルを写すと画面が固まるため）
            Thread {
                val copied = copyPickedCapped(uri, f, MAX_SCRIPT_IMPORT_BYTES)
                runOnUiThread {
                    val ok = copied && NativeLib.loadScript(f.absolutePath)
                    Toast.makeText(this, if (ok) getString(R.string.script_loaded, name) else getString(R.string.script_failed), Toast.LENGTH_LONG).show()
                    if (ok) {
                        config.game.edit().putString("lastScript", f.absolutePath).apply()
                        scriptOverlay.visibility = View.VISIBLE
                    }
                }
            }.apply { isDaemon = true }.start()
        }
    }
    private val exportState = registerForActivityResult(ActivityResultContracts.CreateDocument("application/octet-stream")) { uri ->
        if (uri != null) {
            val tmp = File(cacheDir, "export.ss")
            // 保存と写しは裏のスレッド（コールバック＝メインスレッドで遅い書き出し先へ写すと画面が固まるため）
            Thread {
                // 前に落ちたとき等で古い一時ファイルが残っていると、今回の書き込みに失敗しても古いステートを書き出してしまうため、先に消す
                tmp.delete()
                // 非同期保存では saveState は書き込み係へ渡せた時点で成功を返すため、実際の書き込みの成否を待ち合わせてから写す
                val ok = NativeLib.saveState(tmp.absolutePath) && NativeLib.flushWritesOk() && runCatching {
                    contentResolver.openOutputStream(uri)?.use { os -> tmp.inputStream().use { it.copyTo(os) } } != null
                }.getOrDefault(false)
                tmp.delete()
                runOnUiThread { Toast.makeText(this, if (ok) R.string.state_exported else R.string.state_failed, Toast.LENGTH_SHORT).show() }
            }.apply { isDaemon = true }.start()
        }
    }

    // メモリビューアの範囲書き出し（ビューアが範囲を決め、SAF と書き込みはここが担う。生のバイナリ）
    private var pendingMemExport: Pair<Long, Long>? = null // (開始アドレス, 長さ)
    private val exportMemory = registerForActivityResult(ActivityResultContracts.CreateDocument("application/octet-stream")) { uri ->
        val range = pendingMemExport
        pendingMemExport = null
        if (uri != null && range != null) {
            val (start, length) = range
            Thread {
                val ok = runCatching {
                    contentResolver.openOutputStream(uri)?.use { os ->
                        for ((addr, want) in memExportChunks(start, length)) {
                            val data = NativeLib.readMemory(addr, want) ?: ByteArray(0)
                            // 読めた分だけ書き、足りない分は 0 で埋めて長さを保つ（範囲の形を崩さない）
                            if (data.isNotEmpty()) os.write(data)
                            if (data.size < want) os.write(ByteArray(want - data.size))
                        }
                    } ?: throw java.io.IOException("no stream")
                }.isSuccess
                runOnUiThread { Toast.makeText(this, if (ok) R.string.mv_export_done else R.string.mv_export_failed, Toast.LENGTH_SHORT).show() }
            }.apply { isDaemon = true }.start()
        }
    }

    /** メモリビューアからの書き出し入口（範囲はビューアが決める） */
    fun launchMemoryExport(start: Long, length: Long) {
        pendingMemExport = start to length
        exportMemory.launch("memory_" + start.toString(16).uppercase() + ".bin")
    }
    // 第28弾：ソウルドール（1KB の EEPROM の中身）を取り込む・書き出す
    private fun soulDollFile() = File(UserData.dir(this, "souldoll"), romName.replace(Regex("[^A-Za-z0-9._-]"), "_") + ".bin")
    /** 選ばれたファイルを上限つきで読む（* / * で選べるため、巨大なファイルや読めないファイルで落ちないように） */
    private fun readPickedCapped(uri: android.net.Uri, maxBytes: Int): ByteArray? = runCatching {
        contentResolver.openInputStream(uri)?.use { input ->
            val out = java.io.ByteArrayOutputStream()
            val buf = ByteArray(64 * 1024)
            var total = 0
            var bytes: ByteArray? = null
            while (true) {
                val n = input.read(buf)
                if (n < 0) { bytes = out.toByteArray(); break }
                total += n
                if (total > maxBytes) break
                out.write(buf, 0, n)
            }
            bytes
        }
    }.getOrNull()

    /** 選ばれたファイルを上限つきでファイルへ写す（数えながら写し、上限を超えたら中断して書きかけを消し false。
     * 巨大なファイルで保存容量を圧迫しないため。RomStore の copyCapped と同じ作法） */
    private fun copyPickedCapped(uri: android.net.Uri, dest: File, limit: Long): Boolean {
        val ok = runCatching {
            contentResolver.openInputStream(uri)?.use { input ->
                dest.outputStream().use { out ->
                    val buf = ByteArray(64 * 1024)
                    var total = 0L
                    var done = false
                    while (true) {
                        val n = input.read(buf)
                        if (n <= 0) { done = true; break }
                        total += n
                        if (total > limit) break
                        out.write(buf, 0, n)
                    }
                    done
                }
            } ?: false
        }.getOrDefault(false)
        if (!ok) dest.delete()
        return ok
    }

    /** 設定メニューの「スキン」から読み込む（設定画面の shellImport・shellImportFolder と同じ。読み込めたら当て直す） */
    private val pickShellFileMenu = registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) SkinMenu.import(this, { ShellImport.importFile(it, uri) }, { runCatching { applyShell() } })
    }
    private val pickShellFolderMenu = registerForActivityResult(ActivityResultContracts.OpenDocumentTree()) { uri ->
        if (uri != null) SkinMenu.import(this, { ShellImport.importFolder(it, uri) }, { runCatching { applyShell() } })
    }

    private val importSoulDoll = registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) {
            // 中身は 1KB ちょうどでなければならないので、判定に必要な分だけ読む
            val bytes = readPickedCapped(uri, 1025)
            if (bytes == null || bytes.size != 1024) {
                Toast.makeText(this, R.string.soul_doll_bad, Toast.LENGTH_LONG).show()
            } else {
                // 書き込みに失敗したとき例外が漏れて落ちないよう包む（書き出し側と同じ流儀）
                val ok = runCatching { soulDollFile().writeBytes(bytes) }.isSuccess
                if (ok) {
                    NativeLib.soulDollReload()
                    Toast.makeText(this, R.string.soul_doll_loaded, Toast.LENGTH_SHORT).show()
                } else {
                    Toast.makeText(this, R.string.state_failed, Toast.LENGTH_SHORT).show()
                }
            }
        }
    }
    private val exportSoulDoll = registerForActivityResult(ActivityResultContracts.CreateDocument("application/octet-stream")) { uri ->
        if (uri != null) {
            NativeLib.soulDollFlush()
            val ok = runCatching { contentResolver.openOutputStream(uri)?.use { os -> soulDollFile().inputStream().use { it.copyTo(os) } } != null }.getOrDefault(false)
            Toast.makeText(this, if (ok) R.string.state_exported else R.string.state_failed, Toast.LENGTH_SHORT).show()
        }
    }
    private val importState = registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) {
            val tmp = File(cacheDir, "import.ss")
            // 写しと展開は上限つきで裏のスレッド（コールバック＝メインスレッドで大きなファイルを
            // 写したり全量読みすると画面が固まるため）。入口の写しが上限で絞られるため、
            // StateImport.unwrap の全量読みも同じ 64MB の範囲に収まる
            Thread {
                val copied = copyPickedCapped(uri, tmp, MAX_STATE_IMPORT_BYTES)
                if (!copied) {
                    runOnUiThread { Toast.makeText(this, R.string.state_failed, Toast.LENGTH_SHORT).show() }
                    return@Thread
                }
                // VBA-M のステート（.sgm。gzip で縮めてある）かどうかを先頭の2バイトで見る
                val head = runCatching { tmp.inputStream().use { val b = ByteArray(2); it.read(b); b } }.getOrNull()
                val isGzip = head != null && head[0] == 0x1F.toByte() && head[1] == 0x8B.toByte()
                // RetroArch の圧縮したステート（RZIP）なら戻す
                if (!isGzip) runCatching { StateImport.unwrap(tmp) }
                runOnUiThread {
                    // VBA-M のステートなら、中身を mGBA に入れる（第28弾）
                    if (isGzip) {
                        val ok = NativeLib.importVbaState(tmp.absolutePath)
                        tmp.delete()
                        Toast.makeText(this, if (ok) R.string.vba_state_imported else R.string.state_failed, Toast.LENGTH_LONG).show()
                        return@runOnUiThread
                    }
                    // 読み込む前に調べる（別のゲーム・新しい版の mGBA のステートなど）
                    fun load() {
                        val ok = NativeLib.loadState(tmp.absolutePath)
                        tmp.delete()
                        Toast.makeText(this, if (ok) R.string.state_imported else R.string.state_failed, Toast.LENGTH_SHORT).show()
                    }
                    // ファイル選択から戻った時点でゲームは再開している。確認ダイアログを出している間は
                    // 止めておく（askLoadResumeState と同じ流儀。ダイアログが閉じれば、showDialog の
                    // 閉じ処理が closeMenu で再開する）
                    menuOpen = true
                    NativeLib.setPaused(true)
                    ptSync()
                    when (NativeLib.checkState(tmp.absolutePath)) {
                        // 結果 0 はダイアログを出さないため、showDialog の閉じ処理（closeMenu）が
                        // 走らない。ここで同じ後始末をしないと、menuOpen が立ったままになり、
                        // ゲームが止まったまま操作を受け付けなくなる
                        0 -> { load(); closeMenu() }
                        1 -> showDialog(PadDialog(this).setMessage(R.string.state_other_game)
                            .setPositiveButton(R.string.state_load_anyway) { _, _ -> load() }.setNegativeButton(android.R.string.cancel, null))
                        6 -> showDialog(PadDialog(this).setMessage(R.string.state_other_version)
                            .setPositiveButton(R.string.state_load_anyway) { _, _ -> load() }.setNegativeButton(android.R.string.cancel, null))
                        3 -> showDialog(PadDialog(this).setMessage(R.string.state_older)
                            .setPositiveButton(R.string.state_load_anyway) { _, _ -> load() }.setNegativeButton(android.R.string.cancel, null))
                        2 -> showDialog(PadDialog(this).setMessage(R.string.state_newer_try)
                            .setPositiveButton(R.string.state_try_load) { _, _ ->
                                // 新しい版のステート：版の印だけ合わせて読んでみる（だめなら「ロードの取り消し」で戻せる）
                                val ok = NativeLib.loadStateForce(tmp.absolutePath)
                                tmp.delete()
                                Toast.makeText(this, if (ok) R.string.state_imported else R.string.state_failed, Toast.LENGTH_SHORT).show()
                            }.setNegativeButton(android.R.string.cancel, null))
                        5 -> showDialog(PadDialog(this).setMessage(R.string.state_other_platform).setPositiveButton(android.R.string.ok, null))
                        else -> showDialog(PadDialog(this).setMessage(R.string.state_not_state).setPositiveButton(android.R.string.ok, null))
                    }
                }
            }.apply { isDaemon = true }.start()
        }
    }

    // センサー・振動
    private var sensorManager: SensorManager? = null
    /** センサーを登録中かどうか（方式が変わったときに登録し直すために持つ） */
    private var sensorsOn = false
    private var vibrator: Vibrator? = null
    private var useRumble = false
    private var lightAuto = true

    // ポケットカメラ
    private var cameraBound = false
    private var cameraAsked = false
    private var cameraStarting = false // 起動の試行中（checkCamera の連打で多重に始めない）
    private var cameraSession = 0 // 差し替えでカメラを止めたとき、開始途中だった完了を捨てるための世代
    private var cameraFailed = false // 起動に失敗済み（知らせは1回だけ。自動の再試行はしない）
    private var useFrontCamera = false
    private val cameraExecutorLazy = lazy { java.util.concurrent.Executors.newSingleThreadExecutor() }
    private val cameraExecutor by cameraExecutorLazy
    private val btPermission = registerForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        if (granted) startBtLatency()
    }
    private val cameraPermission = registerForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        if (granted) { cameraFailed = false; startCamera() } else Toast.makeText(this, R.string.camera_denied, Toast.LENGTH_LONG).show()
    }

    private val pickEReader = registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) {
            // 読みと走査は裏のスレッド（コールバック＝メインスレッドで上限近いファイルを処理すると画面が固まるため）
            Thread {
                val data = readPickedCapped(uri, 16 * 1024 * 1024)
                val ok = data != null && NativeLib.scanEReaderCard(data)
                runOnUiThread { Toast.makeText(this, if (ok) R.string.ereader_ok else R.string.ereader_failed, Toast.LENGTH_SHORT).show() }
            }.apply { isDaemon = true }.start()
        }
    }

    /**
     * 起動時判定（ゲームコード・リビジョン・ポケモン同定・第 1 世代同定）を ROM から計算する。
     * 起動時とカートリッジの差し替え後で同じ計算を使う（差し替え先のゲームの判定に揃えるため）
     */
    private fun computeBootInfo(romFile: File) {
        bootGameCode = store.gameCode(romFile)
        // GBA のリビジョン（ヘッダー 0xBC）を起動時に 1 回だけ取る。
        // FRLG 日本版はリビジョンでシードアドレスが分かれるため、判定とシード表示の両方に渡す
        bootRomRevision = if (bootGameCode.isNotEmpty()) {
            runCatching {
                java.io.RandomAccessFile(romFile, "r").use { f ->
                    if (f.length() <= 0xBC) null else {
                        f.seek(0xBCL)
                        f.read().takeIf { it >= 0 }
                    }
                }
            }.getOrNull()
        } else null
        // ポケモン判定：GBA はゲームコード、GB/GBC はヘッダー（0x13F のゲームコード＋題名）で決める。
        // 同定できない ROM ではハブ自体を出さない（PokeGameDetect が機能ゼロを返す）
        bootPokeDetection = if (bootGameCode.isNotEmpty()) {
            PokeGameDetect.detectGba(bootGameCode, bootRomRevision)
        } else {
            PokeGameDetect.detectGbHeader(runCatching {
                java.io.RandomAccessFile(romFile, "r").use { f ->
                    if (f.length() < 0x144) null else {
                        val b = ByteArray(0x150)
                        f.readFully(b)
                        b
                    }
                }
            }.getOrNull())
        }
        // 第 1 世代ポケモンの同定（バグ技支援ハブ用）：ROM 先頭 0x150 バイトで決める。
        // 同定できない ROM ではハブ自体を出さない（PokeGen1Detect が NotGen1 を返す）。
        // GBA（bootGameCode あり）の経路では第 1 世代検出を一切行わない
        // （GBA ヘッダーの 0x134 以降は別データで、同定対象ではない。G4 監査で検出）
        // 言語の確定用に、ファイルを 1 回だけ通読して CRC32 も併せて計算する
        // （GB ROM は最大でも数 MB で、起動時の読みは 1 回だけ）。
        // パッチ適用済みの一時ファイル等は目録に一致せず、ヘッダー判定に落ちる。
        bootGen1Detection = if (bootGameCode.isNotEmpty()) {
            Gen1Detection.NotGen1
        } else {
            runCatching {
                var crc: Long? = null
                val head = romFile.inputStream().buffered().use { ins ->
                    val c = java.util.zip.CRC32()
                    val buf = ByteArray(8192)
                    val h = ByteArray(PokeGen1Detect.MIN_HEADER_SIZE)
                    var filled = 0
                    while (true) {
                        val n = ins.read(buf)
                        if (n < 0) break
                        c.update(buf, 0, n)
                        if (filled < h.size) {
                            val take = minOf(n, h.size - filled)
                            System.arraycopy(buf, 0, h, filled, take)
                            filled += take
                        }
                    }
                    crc = c.value
                    if (filled == h.size) h else null
                }
                PokeGen1Detect.detect(head, crc)
            }.getOrElse { Gen1Detection.NotGen1 }
        }
        // 実行時判定（ヘッダーのみ）との食い違い防止に、起動時判定を控えておく
        Gen1Live.rememberBootDetection(bootGen1Detection)
        // 色違い表示のハックロム判定：ヘッダーは基盤（BPEE）のままなので、
        // ファイル名が登録ハックに当たる ROM だけ CRC32 を計算してビルドまで特定する
        // （名前が当たらない ROM では通読しない）。名前が当たって CRC が登録外なら
        // 「対応しないビルド」として、素の版のアドレスへの代替もしない
        // （ビルドごとに配置が違うため）。CRC は当てたパッチではなく元の ROM で計算する
        bootShinyHack = null
        bootShinyHackBlocked = false
        if (PokeShinyHackTable.nameMatches(romName)) {
            bootShinyHackBlocked = true
            bootShinyHack = runCatching {
                RomIdent.crc(this, RomStore.RomEntry(romName, rom, null))?.toLongOrNull(16)
            }.getOrNull()?.let { PokeShinyHackTable.match(romName, it) }
            if (bootShinyHack != null) bootShinyHackBlocked = false
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        OledBlack.apply(this) // 有機EL の本当の黒（夜の面だけ・画面を作る前）
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        WindowCompat.setDecorFitsSystemWindows(window, false)
        hideSystemBars()

        store = RomStore(this)
        rom = File(intent.getStringExtra(EXTRA_ROM) ?: run { finish(); return })
        romName = intent.getStringExtra(EXTRA_ROM_NAME) ?: rom.name
        rom2 = intent.getStringExtra(EXTRA_ROM2)?.let(::File)
        linkRoms = listOfNotNull(rom2, intent.getStringExtra(EXTRA_ROM3)?.let(::File), intent.getStringExtra(EXTRA_ROM4)?.let(::File))
        netMode = intent.getIntExtra(EXTRA_NET_MODE, -1)
        netPlan = NetPlan.from(intent)
        // 自動再接続の試行として起動し直された画面なら、その試行を引き継いで見張る
        // （つながるか制限時間まで。進み方は ReconnectMachine が決め、updateNetLabel から観測する）
        val rcAttempt = intent.getIntExtra(EXTRA_RECONNECT_ATTEMPT, 0)
        if (rcAttempt > 0 && netPlan != null) {
            reconnectMachine = ReconnectMachine().also { it.resumeAttempt(rcAttempt, android.os.SystemClock.uptimeMillis()) }
        }
        retryStep = intent.getIntExtra(EXTRA_RETRY_STEP, -1)
        retryOverrides = intent.getStringArrayExtra(EXTRA_RETRY_KEYS)?.zip(intent.getStringArrayExtra(EXTRA_RETRY_VALS) ?: emptyArray())?.toMap() ?: emptyMap()
        knownCompat = runCatching { CompatTable.lookup(this, rom) }.getOrDefault(emptyMap())
        config = GameConfig(this, store, romName).also { it.overrides = retryOverrides; it.known = knownCompat }
        // 第28弾：通信プレイで Wi-Fi とモバイル回線の両方から送る（設定が入っているとき）
        if (config.bool("netDualPath", false)) CellNet.start(applicationContext) else CellNet.stop(applicationContext)
        // ゲームごとに選んだ mGBA の版（安定版・開発版）で動かす画面に切り替える
        val forced = intent.getStringExtra(EXTRA_FORCE_CORE) // 第29弾：別の版で作ったステートを読むために、その版で起動し直したとき
        val wantDev = CoreSwitch.devCoreAvailable(this) && (forced ?: config.str("core", "")) == "dev"
        if (wantDev != runsDevCore && CoreSwitch.devCoreAvailable(this)) {
            startActivity(Intent(intent).setClass(this, if (wantDev) EmulatorDevActivity::class.java else EmulatorActivity::class.java))
            finish()
            return
        }

        val root = FrameLayout(this)
        emuRoot = root
        root.setBackgroundColor(Color.BLACK)
        showCompatWhy()
        surface = SurfaceView(this)
        surface.holder.addCallback(this)
        // Android 15：ゲーム中は画面のリフレッシュレートを下げさせない
        if (Build.VERSION.SDK_INT >= 35 && config.bool("frameRateHigh", true)) runCatching {
            root.setRequestedFrameRate(View.REQUESTED_FRAME_RATE_CATEGORY_HIGH)
            surface.setRequestedFrameRate(View.REQUESTED_FRAME_RATE_CATEGORY_HIGH)
        }
        pad = GamepadView(this)
        stats = TextView(this).apply {
            setTextColor(Color.WHITE)
            setShadowLayer(3f, 1f, 1f, Color.BLACK)
            textSize = 11f
            typeface = android.graphics.Typeface.MONOSPACE
            visibility = View.GONE
        }
        root.addView(surface, FrameLayout.LayoutParams(1, 1))
        borderView = android.widget.ImageView(this).apply {
            scaleType = android.widget.ImageView.ScaleType.FIT_XY
            visibility = View.GONE
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
        }
        root.addView(borderView, FrameLayout.LayoutParams(1, 1))
        linkRoms.forEachIndexed { i, _ ->
            val player = i + 1
            val sv = SurfaceView(this)
            sv.holder.addCallback(object : SurfaceHolder.Callback {
                override fun surfaceCreated(holder: SurfaceHolder) = NativeLib.setSurfaceN(player, holder.surface)
                override fun surfaceChanged(holder: SurfaceHolder, format: Int, width: Int, height: Int) = NativeLib.setSurfaceN(player, holder.surface)
                override fun surfaceDestroyed(holder: SurfaceHolder) = NativeLib.setSurfaceN(player, null)
            })
            root.addView(sv, FrameLayout.LayoutParams(1, 1))
            linkSurfaces += sv
        }
        surface2 = linkSurfaces.firstOrNull()
        root.addView(pad, FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT))
        // 押した光り方をすぐ出す層（フロントバッファ。Android 10 以降）
        if (Build.VERSION.SDK_INT >= 29 && config.bool("padFrontBuffer", true)) {
            val layer = PadPressLayer(this)
            root.addView(layer, FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT))
            pressLayer = layer
            pad.onPressVisual = { layer.show(it) }
        }
        root.addView(stats, FrameLayout.LayoutParams(FrameLayout.LayoutParams.WRAP_CONTENT, FrameLayout.LayoutParams.WRAP_CONTENT, Gravity.TOP or Gravity.START).apply {
            val m = (8 * resources.displayMetrics.density).toInt()
            setMargins(m, m, m, m)
        })
        playerLabel = TextView(this).apply {
            setTextColor(Color.WHITE)
            setShadowLayer(3f, 1f, 1f, Color.BLACK)
            textSize = 13f
            visibility = View.GONE
        }
        root.addView(playerLabel, FrameLayout.LayoutParams(FrameLayout.LayoutParams.WRAP_CONTENT, FrameLayout.LayoutParams.WRAP_CONTENT, Gravity.TOP or Gravity.CENTER_HORIZONTAL))
        // Lua スクリプトの表示（console:createBuffer の中身）
        scriptOverlay = TextView(this).apply {
            setTextColor(Color.WHITE)
            setShadowLayer(3f, 1f, 1f, Color.BLACK)
            textSize = 11f
            typeface = android.graphics.Typeface.MONOSPACE
            setBackgroundColor(0x66000000)
            visibility = View.GONE
        }
        root.addView(scriptOverlay, FrameLayout.LayoutParams(FrameLayout.LayoutParams.WRAP_CONTENT, FrameLayout.LayoutParams.WRAP_CONTENT, Gravity.TOP or Gravity.END))
        makeEyeButton(root)
        setContentView(root)
        // バッテリー残量（右上。メニューが開いている間だけ出す＝gated。ゲーム中は出さない）
        root.addView(BatteryIndicator.create(this, gated = true), FrameLayout.LayoutParams(
            FrameLayout.LayoutParams.WRAP_CONTENT, FrameLayout.LayoutParams.WRAP_CONTENT,
            Gravity.TOP or Gravity.END
        ).apply {
            val m = (10 * resources.displayMetrics.density).toInt()
            setMargins(m, m, m, m)
        })
        // コントローラーのバッテリー残量（本体の電池表示の下。メニューが開いている間だけ、
        // 残量が取れる機器があるときだけ出す。取れない機器については何も出さない）
        root.addView(PadBatteryIndicator.create(this), FrameLayout.LayoutParams(
            FrameLayout.LayoutParams.WRAP_CONTENT, FrameLayout.LayoutParams.WRAP_CONTENT,
            Gravity.TOP or Gravity.END
        ).apply {
            val d = resources.displayMetrics.density
            setMargins((10 * d).toInt(), (48 * d).toInt(), (10 * d).toInt(), 0)
        })
        root.addOnLayoutChangeListener { _, _, _, _, _, _, _, _, _ -> relayout() }
        foldWatcher = FoldWatcher(this) { y -> if (y != foldY) { foldY = y; relayout() } }.also { it.start() }
        if (Build.VERSION.SDK_INT >= 30) {
            // ゲームパッドの入力をまとめずにすぐ受け取る
            root.requestUnbufferedDispatch(InputDevice.SOURCE_CLASS_JOYSTICK or InputDevice.SOURCE_CLASS_BUTTON)
        }

        pad.onKeysChanged = { touchKeys = it; pushKeys() }
        pad.onFastForward = { down -> if (down && !linked) toggleFastForward() }
        pad.onSpecialChanged = { k ->
            mainPadRewind = k and GamepadView.KEY_REWIND != 0
            setRewind(mainPadRewind || panelRewind)
            touchTurbo = (if (k and GamepadView.KEY_TURBO_A != 0) NativeLib.KEY_A else 0) or
                (if (k and GamepadView.KEY_TURBO_B != 0) NativeLib.KEY_B else 0)
            pushKeys()
        }
        pad.onMenu = { showMenu(false) } // 画面のパッドのボタン＝タッチで開いた
        pad.onShellAction = { bits ->
            if (bits and Shell.KEY_FAST_TOGGLE != 0 && !linked) toggleFastForward()
            if (bits and Shell.KEY_QUICK_SAVE != 0) quickState(save = true)
            if (bits and Shell.KEY_QUICK_LOAD != 0) quickState(save = false)
        }
        pad.onLayoutChanged = { PadLayout.save(global, it) }
        pad.onHideToggle = {
            // 手で隠す・出す（コントローラーをつないだり外したりするまで、この選び方を使う）
            padManual = !pad.collapsed
            updatePadCollapsed()
        }
        getSystemService(android.hardware.input.InputManager::class.java)?.registerInputDeviceListener(padDeviceListener, handler)
        controllerAttached = hasExternalController()
        pad.onSwap = { swapPlayer() }

        // フレームペーシング（Swappy）は起動前に画面を教えておく
        if (config.bool("swappy", false)) NativeLib.setActivity(this)

        // 大きな ROM（32MB を超える）は読み込みに時間がかかるので、進み具合を出しながら裏で読み込む。
        // 通常の ROM は今までどおり、この場で読み込む（手順も出すものも変えない）
        if (rom.length() > 32L * 1024 * 1024) {
            startLoadProgressUi()
            Thread { loadGameAndFinish(true) }.start()
        } else {
            loadGameAndFinish(false)
        }
    }

    /**
     * 読み込みの本体（セーブの用意→パッチ→コアの読み込み）。
     * 通常の ROM は onCreate からそのまま呼ばれる。大きな ROM（largeLoad）は裏のスレッドから呼ばれ、
     * 進み具合を出しながら進む。終わったら、残りの用意は画面のスレッドの finishCreateAfterLoad で行う
     */
    private fun loadGameAndFinish(largeLoad: Boolean) {
        // 大きな ROM のときは裏のスレッドで動いているので、知らせは画面のスレッドへ渡す
        val showToast: (CharSequence, Int) -> Unit = { msg, len ->
            if (largeLoad) runOnUiThread { Toast.makeText(this, msg, len).show() }
            else Toast.makeText(this, msg, len).show()
        }
        // 電池セーブが空・壊れているように見えたら、あとでバックアップから戻すか聞く
        val brokenBackup = store.brokenSaveBackup(romName)
        // 電池セーブのバックアップを取ってから起動
        store.backupSave(romName)
        val (romToLoad, patchFiles) = store.preparePatched(rom, romName, config.bool("autoPatch", true), config.bool("fixChecksum", false),
                if (largeLoad) { s, f -> updateLoadProgressUi(s, f) } else null)
        @Suppress("DEPRECATION")
        val refresh = (if (Build.VERSION.SDK_INT >= 30) display else windowManager.defaultDisplay)?.refreshRate ?: 60f
        computeBootInfo(romToLoad)
        bootRefresh = refresh
        var (keys, vals) = config.nativeConfig(bootGameCode, refresh)
        // 通信ケーブル：2P〜4P。同じゲームが前の人と重なったら、別のセーブ（_2P など）を使う
        val usedNames = mutableListOf(romName)
        // 1P のパッチの知らせはリンク側の用意で消えないよう控えておき、リンク側の分は集めて足し戻す
        val mainPatchError = store.lastPatchError
        val mainPatchWarning = store.lastPatchWarning
        val linkPatchErrors = ArrayList<String>()
        val linkPatchWarnings = ArrayList<String>()
        linkRoms.forEachIndexed { i, r ->
            val player = i + 2
            store.backupSave(r.name)
            val save = store.linkSaveFile(r.name, player, r.name in usedNames)
            usedNames += r.name
            // 通信ケーブル側はパスの受け渡ししかできないため、パッチがあるときは当てたコピーを作って渡す
            store.lastPatchError = null
            store.lastPatchWarning = null
            val (linkRomToLoad, _) = store.preparePatched(r, r.name, config.bool("autoPatch", true), config.bool("fixChecksum", false),
                    null, forceAppSide = true)
            store.lastPatchError?.let { linkPatchErrors += it }
            store.lastPatchWarning?.let { linkPatchWarnings += it }
            keys += arrayOf("android.link${player}Rom", "android.link${player}Save")
            vals += arrayOf(linkRomToLoad.absolutePath, save.absolutePath)
        }
        store.lastPatchError = (listOfNotNull(mainPatchError) + linkPatchErrors).joinToString("\n").ifEmpty { null }
        store.lastPatchWarning = (listOfNotNull(mainPatchWarning) + linkPatchWarnings).joinToString("\n").ifEmpty { null }
        if (intent.getBooleanExtra(EXTRA_BOOT_BIOS, false)) {
            // マルチブートで受け取る：ソフトなしで GBA の BIOS から起動
            keys += arrayOf("android.bootBios")
            vals += arrayOf("1")
        }
        netPlan?.let { plan ->
            val (nk, nv) = plan.nativeKeys()
            keys += nk
            vals += nv
            // 第31弾：部屋を作る側は、家のルーターのポートを自動で開ける（UPnP・NAT-PMP。裏で）
            if (plan.role == 0 && plan.method in setOf(NetMethod.TCP, NetMethod.UDP, NetMethod.AUTO, NetMethod.ROLLBACK) && config.bool("upnp", true)) {
                val app = applicationContext
                Thread {
                    val m = runCatching { PortMapper.map(app, plan.port) }.getOrNull()
                    runOnUiThread {
                        if (isFinishing) return@runOnUiThread
                        if (m != null) Toast.makeText(this, getString(R.string.upnp_ok, m.how, if (m.external.isNullOrEmpty()) "?" else m.external, m.port), Toast.LENGTH_LONG).show()
                    }
                }.apply { isDaemon = true }.start()
            }
            if (plan.method == NetMethod.BLUETOOTH) {
                btBridge = BluetoothBridge(this, plan) { msg -> runOnUiThread { Toast.makeText(this, msg, Toast.LENGTH_SHORT).show() } }.also { it.start() }
            }
        }
        store.lastPatchError?.let { showToast(getString(R.string.patch_apply_failed, it), Toast.LENGTH_LONG) }
        store.lastPatchWarning?.let { showToast(it, Toast.LENGTH_LONG) }
        val patches = patchFiles.map { it.absolutePath }.toTypedArray()
        patchNames = patchFiles.ifEmpty { if (romToLoad != rom) store.patchesFor(romName) else emptyList() }.map { it.name }
        // フォルダのゲームは、その場所のセーブファイル自体を使う（起動時に読み込み、終了時に書き戻す）
        val fEntry = store.listRoms().firstOrNull { it.name == romName && it.uri != null }
        folderGameEntry = fEntry
        // 別のセーブ（取り込んだセーブ等）を選択中は、そのセーブだけを読む。
        // フォルダ側・共有フォルダ・ほかのエミュレーターのセーブは最初のセーブのものなので触らない
        val originalSave = store.isOriginalSaveSelected(romName)
        if (originalSave && fEntry != null && FolderSave.syncAtLaunch(this, store, fEntry)) showToast(getString(R.string.save_sync_in), Toast.LENGTH_SHORT)
        // 第28弾：パソコンの mGBA・RetroArch と共有するフォルダのセーブのほうが新しければ使う
        if (originalSave && SaveSync.syncIn(this, romName, store.saveFile(romName))) showToast(getString(R.string.save_sync_in), Toast.LENGTH_SHORT)
        // セーブがなければ、ほかのエミュレーター（RetroArch・My Boy! など）のセーブを自動で取り込む
        if (originalSave) store.autoImportSave(romName)?.let { showToast(getString(R.string.other_save_imported, it), Toast.LENGTH_LONG) }
        // セーブのプロファイル切り替えが途中で止まっていたら、セーブを読む前に帳簿を実態へ合わせておく
        store.recoverSaveProfileSwitch(romName)
        if (largeLoad) NativeLib.setLoadProgressEnabled(true)
        setGameState(loading = true, playing = false)
        // ネイティブ側の固定一覧は読み込みのたびに消えるため、メモリ検索の固定印の写しも空にする
        MemorySearchDialog.clearFrozen()
        // この読み込みのコアの後始末は、まだ誰も取り合っていない状態から始める
        synchronized(coreUnloadLock) { coreUnloadClaimed = false }
        // 裏で読み込んでいる間に画面が閉じられていたら、コアは読み込まずに終わる
        // （閉じた後に読み込んでも、降ろす者がいなくなるため）
        if (largeLoad && loadAborted) return
        loaded = NativeLib.loadGame(romToLoad.absolutePath, store.saveFile(romName).absolutePath, patches, keys, vals)
        setGameState(loading = false, playing = loaded)
        if (largeLoad) {
            if (loadAborted) {
                // 読み込みの途中で画面が閉じられた：onDestroy は loaded=false のうちに
                // 通り過ぎているため後始末を通らない。読み込み側で片付けてから終わる
                if (claimCoreUnload()) NativeLib.unloadGame()
                loaded = false
                setGameState(loading = false, playing = false)
                return
            }
            runOnUiThread {
                if (!isFinishing && !isDestroyed) finishCreateAfterLoad(romToLoad, brokenBackup, true)
                else if (loaded && claimCoreUnload()) {
                    // 終了処理が先に通り過ぎていた場合の取りこぼし防止（片付けは取れた側だけ）
                    NativeLib.unloadGame()
                    loaded = false
                }
            }
        } else {
            finishCreateAfterLoad(romToLoad, brokenBackup, false)
        }
    }

    /** 読み込みのあとの用意（画面・コントローラー・続きの確認など）。必ず画面のスレッドで動く */
    private fun finishCreateAfterLoad(romToLoad: File, brokenBackup: File?, largeLoad: Boolean) {
        hideLoadProgressUi()
        if (!loaded) {
            // コアの読み込みより後で失敗した場合は、ネイティブ側にコアが残ることがある。
            // loaded=false のため onDestroy の後始末は通らないので、閉じる前にここで片付ける
            // （コアが残っていない失敗では、片付け側は何もしない作りになっている）
            if (claimCoreUnload()) runCatching { NativeLib.unloadGame() }
            Toast.makeText(this, R.string.load_failed, Toast.LENGTH_LONG).show()
            finish()
            return
        }
        store.markPlayed(romName)
        runningRomName = romName // セーブをメモリに持った印（プロファイル切り替えの歯止め）
        syncRunningRecord(applicationContext) // 棚（別プロセス）の歯止め用に、控えへも反映する
        RecentGamesWidget.refresh(applicationContext) // ホーム画面ウィジェットの「最近遊んだ」を並び直す
        LastGameTileService.requestRefresh(applicationContext) // クイック設定タイルの「最後に遊んだ」も読み直させる
        handler.post(ptFlusher) // プレイ時間の定期保存（30 秒ごと。止めは onDestroy）
        updatePadLag()
        startRendererProbe()
        brokenBackup?.let { b -> offerStartupPrompt { offerSaveRepair(b) } }
        hardware = NativeLib.getHardware()
        pad.isGba = NativeLib.getPlatform() == 0
        tiltForGba = pad.isGba
        // カービィのセッション中心は、ゲームを読み込むたびに取り直す
        // （前セッションの中心は残さない。kirbyCentre の宣言の注記）
        kirbyCentre.reset()
        kirbyPhone.reset() // スマホ用経路の中立も同じく取り直す
        lastPhoneCounts = 0 to 0
        applyShell()
        linked = NativeLib.isLinked()
        linkCount = NativeLib.getLinkCount()
        // GB は 2 人まで：使わない画面を隠す
        linkSurfaces.forEachIndexed { i, sv -> if (i + 1 >= linkCount && linked) sv.visibility = View.GONE }
        if (rom2 != null && !linked) {
            Toast.makeText(this, R.string.link_failed, Toast.LENGTH_LONG).show()
        }
        if (linked) {
            pad.showSwap = true
            updatePlayerLabel()
        }
        if (netMode >= 0) {
            linked = true // 自動ステートなどを止める
            updateNetLabel()
        }

        if (netMode < 0 && !linked) offerStartupPrompt { offerRecommendations(romToLoad) }
        if (NativeLib.raState() > 0) cheevos = Cheevos(this)
        startControllers()
        // 外部ディスプレイにゲームの画面だけを映す（設定に合わせて出す・消す）
        syncExternalScreen()
        // 2 つ目の画面のクイック操作パネル（設定に合わせて出す・消す）
        syncPanelScreen()
        // 下画面の引き継ぎを終える：ゲーム側の表示（パネル／外部ディスプレイ）が
        // 出たので、読み込みの間残していたライブラリパネルをここで閉じる
        // （作ってから壊す順序。登録の無い起動では何もしない）
        MainActivity.completePanelHandover()

        // 前回の続きから（通信ケーブルのときは相手とずれるので使わない）
        val auto = store.stateFile(romName, 0)
        bootSig = restartSig(config)
        promptedSig = bootSig
        liveCfg = liveValues(config)
        val autoSig = runCatching { sigFile(auto).takeIf { it.exists() }?.readText() }.getOrNull()
        if (intent.getBooleanExtra(EXTRA_FRESH_SETTINGS, false)) {
            // 設定を変えて起動し直した：前の設定のままの続きは読まず、ゲーム内のセーブから新しい設定で始める
            intent.removeExtra(EXTRA_FRESH_SETTINGS)
            Toast.makeText(this, R.string.settings_restarted, Toast.LENGTH_LONG).show()
        } else if (retryStep >= 0) {
            // 設定を変えて起動し直したとき：最初から動かす（続きのステートが止まる原因のこともあるため）
            Toast.makeText(this, getString(R.string.hang_retrying, retryLabel(retryStep)), Toast.LENGTH_LONG).show()
        } else if (intent.getStringExtra(EXTRA_LOAD_STATE) != null) {
            // 第29弾：別の版（安定版・開発版）で作ったステートを読むために起動し直した
            val path = intent.getStringExtra(EXTRA_LOAD_STATE)!!
            intent.removeExtra(EXTRA_LOAD_STATE)
            val ok = NativeLib.loadState(path)
            Toast.makeText(this, if (ok) R.string.state_core_switched else R.string.state_failed, Toast.LENGTH_LONG).show()
        } else if (!linked && store.resumeStateFile(romName).exists()) {
            // 「状態を保存して一覧に戻る」で保存した専用ステートがある：読み込むか聞く（自動ステートより優先）
            offerStartupPrompt { askLoadResumeState(store.resumeStateFile(romName)) }
        } else if (!linked && config.bool("autoState", false) && auto.exists()) {
            if (StateVersion.differs(auto, NativeLib.getRomCrc()) != null) {
                // パッチの版が変わった：続きからのステートは読み込まない（おかしくなることがあるため）
                Toast.makeText(this, R.string.state_resume_other_version, Toast.LENGTH_LONG).show()
            } else if (autoSig != null && autoSig != bootSig) {
                // 前回の続きは、変える前の設定（機種・色づけ・枠など）で作ったもの。読むと前の設定に戻ってしまうので、どちらにするか聞く
                offerStartupPrompt { askResumeOldSettings(auto) }
            } else if (NativeLib.loadState(auto.absolutePath)) {
                Toast.makeText(this, R.string.resumed, Toast.LENGTH_SHORT).show()
            }
        }
        setupDisplay()
        updateVideoSize()

        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() = showMenu(true) // 戻るキー＝キーで開いた
        })

        // 大きな ROM では、読み込み完了前に通り過ぎた onResume の loaded ブロックが丸ごと
        // 飛ばされたため、設定の反映（applySettings）も実行されていない。特にキー割り当て表
        // （keyTable）は applySettings でしか作られないため空のままになり、コントローラーの
        // ボタンが dispatchKeyEvent で割り当てを引けず全て落ちて、ゲームに届かなかった
        // （スティックとハットは表を通らず、タッチパッドとメニューも別経路のため効いていた）。
        // 通常の ROM で onResume が読み込みの後に行うのと同じく、ここで反映する
        if (largeLoad) applySettings()
        // チートの読み込みも onResume の loaded ブロックの中にしかなく、大きな ROM では
        // 同じく飛ばされて、画面を離れるまでこのゲームのチートが一切効かなかった。
        // 通常の ROM で onResume が行うのと同じく、ここで読み込む（監査で発見）。
        // ファイルは変わっていないが、読み直しでコア側はファイルの状態へ戻るので、
        // 実際に読み直されたときは「押している間だけ効く」の写しも合わせ直させる
        if (largeLoad && NativeLib.loadCheats(store.cheatLoadPath(romName))) HeldCheats.resyncToFileState()

        // 大きな ROM は読み込みが別スレッドで、画面の onResume は読み込み完了より先に終わる。
        // コアは読み込み直後は止まった状態（ネイティブの paused=true）で始まり、通常の ROM は
        // onCreate の中で読み込みが終わるため onResume の「読み込めていたら再開する」で動き出すが、
        // 大きな ROM ではその onResume が loaded=false のうちに通り過ぎてしまい、再開する場所が
        // 無く、コアが止まったままになっていた（画面が出ず、キーもゲームに届かない）。
        // ここで onResume と同じ条件で再開する。通常の ROM では largeLoad=false で何もしない
        if (largeLoad && !menuOpen && !userPaused &&
            lifecycle.currentState.isAtLeast(androidx.lifecycle.Lifecycle.State.RESUMED)) {
            NativeLib.setPaused(false)
            setGameState(loading = false, playing = true)
            ptSync() // 再開した他の経路（closeMenu 等）と同じく、プレイ時間の記録も合わせる
        }
        // 音の優先権・USB のビットパーフェクト・電池低下の見張りも、onResume の loaded
        // ブロックの中にしか開始場所がなく、大きな ROM では飛ばされて、画面を離れるまで
        // 設定した働きが始まらなかった。いずれも onResume が毎回行うのと同じ呼び出しで、
        // 関数側で前提（設定・登録済みか）を確かめるため、ここで呼んでも二重にはならない
        // （監査で発見）
        if (largeLoad) {
            requestAudioFocus()
            setupBitPerfect()
            startLowBatteryWatch()
        }
    }

    // 大きな ROM の読み込み中の進み具合（通常の ROM では何も用意しない・何も出さない）
    private var loadProgressPanel: LinearLayout? = null
    private var loadStageLabel: TextView? = null
    private var loadProgressBar: android.widget.ProgressBar? = null
    private var loadPercentLabel: TextView? = null
    @Volatile private var loadProgressStage = -1
    @Volatile private var loadProgressPercent = -1

    /** 進み具合のパネルを出す（大きな ROM のときだけ、onCreate の画面のスレッドで呼ぶ） */
    private fun startLoadProgressUi() {
        NativeLib.loadProgressListener = { stage, done, total ->
            updateLoadProgressUi(stage, if (total > 0) (done.toFloat() / total).coerceIn(0f, 1f) else -1f)
        }
        val d = resources.displayMetrics.density
        fun dp(v: Int) = (v * d).toInt()
        val panel = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(0xCC000000.toInt())
            setPadding(dp(24), dp(18), dp(24), dp(18))
        }
        panel.addView(TextView(this).apply {
            text = romName
            setTextColor(Color.WHITE)
            textSize = 15f
        })
        loadStageLabel = TextView(this).apply {
            setTextColor(Color.WHITE)
            textSize = 13f
            text = getString(R.string.load_stage_core)
        }
        panel.addView(loadStageLabel, LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply { topMargin = dp(10) })
        loadProgressBar = android.widget.ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal).apply {
            max = 1000
            isIndeterminate = true
        }
        panel.addView(loadProgressBar, LinearLayout.LayoutParams(dp(260), LinearLayout.LayoutParams.WRAP_CONTENT).apply { topMargin = dp(8) })
        loadPercentLabel = TextView(this).apply {
            setTextColor(Color.WHITE)
            textSize = 13f
        }
        panel.addView(loadPercentLabel, LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply { topMargin = dp(6) })
        loadProgressPanel = panel
        loadProgressStage = -1
        loadProgressPercent = -1
        emuRoot?.addView(panel, FrameLayout.LayoutParams(FrameLayout.LayoutParams.WRAP_CONTENT, FrameLayout.LayoutParams.WRAP_CONTENT, Gravity.CENTER))
    }

    /** 進み具合の更新（どのスレッドからでも呼べる。同じ内容は流さない。実際の書き換えは画面のスレッドで） */
    private fun updateLoadProgressUi(stage: Int, fraction: Float) {
        val percent = if (fraction >= 0f) (fraction * 100).toInt() else -1
        if (stage == loadProgressStage && percent == loadProgressPercent) return
        loadProgressStage = stage
        loadProgressPercent = percent
        handler.post {
            val bar = loadProgressBar ?: return@post
            loadStageLabel?.text = getString(when (stage) {
                NativeLib.STAGE_CHECK -> R.string.load_stage_check
                NativeLib.STAGE_APPLY, NativeLib.STAGE_NATIVE_APPLY -> R.string.load_stage_apply
                NativeLib.STAGE_READ -> R.string.load_stage_read
                else -> R.string.load_stage_core
            })
            if (percent < 0) {
                bar.isIndeterminate = true
                loadPercentLabel?.text = ""
            } else {
                bar.isIndeterminate = false
                bar.progress = percent * 10
                loadPercentLabel?.text = "$percent%"
            }
        }
    }

    /** 進み具合のパネルを消す（画面のスレッドで呼ぶ。通常の ROM では何もしない） */
    private fun hideLoadProgressUi() {
        loadProgressPanel?.let { emuRoot?.removeView(it) }
        loadProgressPanel = null
        loadStageLabel = null
        loadProgressBar = null
        loadPercentLabel = null
        NativeLib.loadProgressListener = null
    }


    /** 設定どおりの画面の向き（既定は自動回転：端末の回転ロックがかかっていても、本体の向きに合わせて回す） */
    private fun configuredOrientation(): Int = when (config.str("orientation", "sensor")) {
        "user" -> android.content.pm.ActivityInfo.SCREEN_ORIENTATION_FULL_USER
        "landscape" -> android.content.pm.ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE
        "portrait" -> android.content.pm.ActivityInfo.SCREEN_ORIENTATION_SENSOR_PORTRAIT
        else -> android.content.pm.ActivityInfo.SCREEN_ORIENTATION_FULL_SENSOR
    }

    /**
     * 画面の向きを決める。傾き・回転センサーで遊ぶゲームの間は、端末を傾けると画面まで
     * 回って遊べなくなるので、遊び始めたときの向き（startSensors で記録）に固定する。
     * 固定中は設定を変えても画面はそのまま（次のゲームから効く）。センサーゲームで
     * なければ固定を外して設定どおりに戻す。
     */
    private fun updateOrientation() {
        val sensorGame = hardware and (NativeLib.HW_GYRO or NativeLib.HW_TILT) != 0
        if (sensorGame && sensorLockOrientation >= 0) {
            requestedOrientation = sensorLockOrientation
        } else {
            if (!sensorGame) sensorLockOrientation = -1
            requestedOrientation = configuredOrientation()
        }
    }

    /** 今の画面の向きを、そのまま固定するための ActivityInfo の値にする */
    private fun currentFixedOrientation(): Int {
        @Suppress("DEPRECATION")
        val rotation = if (Build.VERSION.SDK_INT >= 30) display?.rotation ?: 0 else windowManager.defaultDisplay.rotation
        val landscapeNow = resources.configuration.orientation == android.content.res.Configuration.ORIENTATION_LANDSCAPE
        // 端末の自然な向き（回転 0 のときの向き）：今の回転と縦横から逆算する
        val naturalLandscape = SensorMapping.isNaturalLandscape(rotation, landscapeNow)
        return if (naturalLandscape) when (rotation) {
            android.view.Surface.ROTATION_90 -> android.content.pm.ActivityInfo.SCREEN_ORIENTATION_PORTRAIT
            android.view.Surface.ROTATION_180 -> android.content.pm.ActivityInfo.SCREEN_ORIENTATION_REVERSE_LANDSCAPE
            android.view.Surface.ROTATION_270 -> android.content.pm.ActivityInfo.SCREEN_ORIENTATION_REVERSE_PORTRAIT
            else -> android.content.pm.ActivityInfo.SCREEN_ORIENTATION_LANDSCAPE
        } else when (rotation) {
            android.view.Surface.ROTATION_90 -> android.content.pm.ActivityInfo.SCREEN_ORIENTATION_LANDSCAPE
            android.view.Surface.ROTATION_180 -> android.content.pm.ActivityInfo.SCREEN_ORIENTATION_REVERSE_PORTRAIT
            android.view.Surface.ROTATION_270 -> android.content.pm.ActivityInfo.SCREEN_ORIENTATION_REVERSE_LANDSCAPE
            else -> android.content.pm.ActivityInfo.SCREEN_ORIENTATION_PORTRAIT
        }
    }

    /** 遊んでいる途中でも変えられる設定を反映する */
    private fun applySettings() {
        cacheTickSettings()
        // 画面の向き：センサーゲーム中は開始時の向きに固定、それ以外は設定どおり
        updateOrientation()
        applyAudioEnabled()
        NativeLib.setAudioDiag(config.bool("audioDiagLog", false))
        NativeLib.setFilterMode(config.int("filter", 1))
        NativeLib.setColorCorrection(config.bool("colorCorrection", true))
        NativeLib.setFrameBlend(config.bool("frameBlend", false))
        // ゲームモードが「バッテリー節約」なら省電力モードにする（Android 12 以降）
        val batteryMode = Build.VERSION.SDK_INT >= 31 &&
            getSystemService(android.app.GameManager::class.java)?.gameMode == android.app.GameManager.GAME_MODE_BATTERY
        NativeLib.setPowerSave(config.bool("powerSave", false) || batteryMode)
        // 残像：なし・少し・ふつう・強い（前のフレームと混ぜる）・GB の液晶の再現
        NativeLib.setGhosting(when (config.str("ghosting", "0")) { "30" -> 1; "50" -> 2; "70" -> 3; "lcd" -> 4; else -> 0 })
        NativeLib.setScreenEffect(config.screenEffect())
        NativeLib.setGamma(config.int("gamma", 100))
        NativeLib.setPixelShift(config.bool("pixelShift", false))
        NativeLib.setAudioFilter(config.int("audioGain", 100))
        val muted = config.game.getStringSet("muteChannels", emptySet()) ?: emptySet()
        for (ch in 0..5) NativeLib.setAudioChannelEnabled(ch, ch.toString() !in muted)
        rumbleAmp = config.int("rumbleStrength", 255).coerceIn(1, 255)
        pad.hapticHook = if (config.bool("hapticPrimitive", true)) ::clickHaptic else null
        updatePadCollapsed()
        pad.opacity = config.int("padOpacity", 140)
        pad.skin = config.int("padStyle", 5) // 既定は RetroArch と同じ見た目・配置
        applyShell()
        pad.dpadMode = config.int("dpadMode", 0)
        pad.touchPredict = config.bool("touchPredict", false)
        pad.padScale = config.int("padSize", 100) / 100f
        pad.layoutOverrides = PadLayout.load(global)
        pad.showRewind = NativeLib.isRewindEnabled()
        pad.haptics = config.bool("vibrate", true)
        // 2 つ目の画面のタッチコントローラーにも同じ見た目・効き目を入れる（あれば）
        panelPad?.let { applyPanelPadSettings(it) }
        turboRate = config.int("turboRate", 4).coerceAtLeast(2)
        deadzone = config.str("deadzone", "0.35").toFloatOrNull() ?: 0.35f
        // ジャイロの感度（共通設定）: 相対倍率 0.25〜4.00、既定 1.0（GBARecomp の launcher 設計）。
        // 範囲外の値は端へ寄せる
        gyroSensitivity = (global.getString("gyroSensitivity", "1") ?: "1").toFloatOrNull()?.coerceIn(0.25f, 4f) ?: 1f
        // センサー稼働中なら登録し直す（再開のたびの再登録。報告書 §6.1）
        if (sensorsOn) {
            sensorManager?.unregisterListener(this)
            registerSensors()
        }
        socdMode = config.str("socd", if (config.bool("allowOpposingDirections", false)) "allow" else "last")
        // ゲーム専用の割り当てがあればそれを使い、無ければ共通を使う（ゲームを切り替えると onResume→ここで読み直される）
        keyPrefs = KeyMap.effectivePrefs(global, config.game)
        keyTable = KeyMap.table(keyPrefs!!)
        deviceTables.clear()
        val multi = config.bool("sgbMultiPad", false)
        if (sgbMultiPad && !multi) multiPad.reset()
        sgbMultiPad = multi
        stats.visibility = if (config.bool("showStats", false)) View.VISIBLE else View.GONE
        val lightMode = config.game.getString("lightMode", "auto") ?: "auto"
        lightAuto = lightMode == "auto"
        if (!lightAuto) NativeLib.setLight(lightMode.toIntOrNull() ?: 180)
        if (Build.VERSION.SDK_INT >= 24) {
            val pm = getSystemService(PowerManager::class.java)
            if (pm?.isSustainedPerformanceModeSupported == true) window.setSustainedPerformanceMode(config.bool("sustained", false))
        }
        relayout()
        syncInputDisplay()
        syncPokeSeed()
        syncPokeShiny()
        syncGen1Watch()
    }

    /**
     * 入力表示（押しているボタンの重ね表示）の付け外しを設定に合わせる。
     * オン：View が無ければ作って右上に重ねる（左上は診断表示、右下・左下はタッチボタンと
     * 重なるため、ゲーム中は空いている右上。バッテリー表示も右上だが、あちらはメニューを
     * 開いている間だけ出て、こちらはその間隠れるので重ならない）。
     * オフ：View を外して捨てる（オフの間は描画も参照も一切無い）。
     */
    private fun syncInputDisplay() {
        val root = emuRoot ?: return
        if (config.bool("inputDisplay", false)) {
            val v = inputDisplayView ?: InputDisplayView(this).also {
                root.addView(it, FrameLayout.LayoutParams(
                    FrameLayout.LayoutParams.WRAP_CONTENT, FrameLayout.LayoutParams.WRAP_CONTENT,
                    Gravity.TOP or Gravity.END
                ).apply {
                    val m = (8 * resources.displayMetrics.density).toInt()
                    setMargins(m, m, m, m)
                })
                InputDisplay.register(this, it)
                inputDisplayView = it
            }
            v.isGba = pad.isGba
        } else if (inputDisplayView != null) {
            root.removeView(inputDisplayView)
            InputDisplay.unregister(this)
            inputDisplayView = null
        }
    }

    /**
     * ポケモン第3世代シード表示の付け外しを設定と ROM に合わせる（入力表示と同じ形）。
     * オンでも、ゲームコードが対応表（PokeSeedTable）に無い ROM では View を作らない
     * （欧州言語版・ほかのソフトでは絶対に出ない。ほかの版のアドレスへの代替もしない）。
     * 位置は右上の入力表示の下（入力表示がオフでも同じ位置）。
     */
    private fun syncPokeSeed() {
        val root = emuRoot ?: return
        // アドレスはリビジョン対応で決める（FRLG 日本版はリビジョン不明では出さない）。
        // Entry は初期シード等の素性に使い、seedAddress は解決済みアドレスで差し替える
        val base = if (config.bool("pokeSeedOverlay", false)) PokeSeedTable.forGameCode(bootGameCode) else null
        val addr = base?.let { PokeSeedTable.addressFor(bootGameCode, bootRomRevision) }
        val entry = if (base != null && addr != null) base.copy(seedAddress = addr) else null
        if (entry != null) {
            pokeSeedEntry = entry
            if (pokeSeedView == null) {
                val v = PokeSeedView(this)
                root.addView(v, FrameLayout.LayoutParams(
                    FrameLayout.LayoutParams.WRAP_CONTENT, FrameLayout.LayoutParams.WRAP_CONTENT,
                    Gravity.TOP or Gravity.END
                ).apply {
                    val d = resources.displayMetrics.density
                    setMargins((8 * d).toInt(), (36 * d).toInt(), (8 * d).toInt(), 0)
                })
                PokeSeedOverlay.register(this, v)
                pokeSeedView = v
                pokeSeedLastSeed = null
                pokeSeedLastAdv = null
                handler.post(pokeSeedPoll)
            } else {
                // onPause で止めた定期読み直しを戻す（二重に積まないよう、外してから入れる）
                handler.removeCallbacks(pokeSeedPoll)
                handler.post(pokeSeedPoll)
            }
        } else if (pokeSeedView != null) {
            handler.removeCallbacks(pokeSeedPoll)
            root.removeView(pokeSeedView)
            PokeSeedOverlay.unregister(this)
            pokeSeedView = null
            pokeSeedEntry = null
            pokeSeedLastSeed = null
            pokeSeedLastAdv = null
        }
    }

    /** シードを 1 回読み直して表示へ渡す（読み取れないとき・前回と同じときは何もしない） */
    private fun pollPokeSeed(view: PokeSeedView) {
        val entry = pokeSeedEntry ?: return
        val seed = Lcrng.seedFromBytes(NativeLib.readMemory(entry.seedAddress, 4)) ?: return
        val prevSeed = pokeSeedLastSeed
        if (seed == prevSeed) return
        val init = entry.initialSeed
        val lastAdv = pokeSeedLastAdv
        val adv: Long? = when {
            init == null -> null
            prevSeed != null && lastAdv != null -> {
                // 前回のシードから前進したぶんだけ数える（150ms 間隔では通常はわずか）。
                // 乱数は周期 2^32 の一本道なので、前進ぶんが分かれば全体の消費数も一意に決まる。
                // 上限まで数えても届かないとき（リセット等）は、従来どおり全体から求める
                var s: Long = prevSeed
                var steps = 0L
                var found = false
                while (steps < 1_000_000L) {
                    s = Lcrng.next(s)
                    steps++
                    if (s == seed) { found = true; break }
                }
                if (found && lastAdv + steps <= Lcrng.MAX_ADVANCES) lastAdv + steps
                else Lcrng.advancesBetween(init, seed)
            }
            else -> Lcrng.advancesBetween(init, seed)
        }
        pokeSeedLastSeed = seed
        pokeSeedLastAdv = adv
        view.setDisplay(Lcrng.displayText(seed, adv))
    }

    /**
     * 「次の色違いまで」表示の付け外しを設定と ROM に合わせる（シード表示と同じ形）。
     * オンでも、シードのアドレス（リビジョン対応）とセーブブロック2の対応表の
     * 両方が引けない ROM では View を作らない（欧州言語版・ほかのソフトでは絶対に出ない。
     * ほかの版のアドレスへの代替もしない）。ハックロムは登録ビルドのときだけ
     * 専用の読み方（sfc32）で出し、名前が当たってビルドが登録外なら出さない。
     * 位置は右上のシード表示の下（シード表示がオフでも同じ位置）。
     */
    private fun syncPokeShiny() {
        val root = emuRoot ?: return
        val on = config.bool("pokeShinyOverlay", false)
        // ハックロム（登録ビルド）は専用の読み方（sfc32）で出す。名前が当たって
        // ビルドが登録外の ROM（bootShinyHackBlocked）は、素の版のアドレスでは
        // 読めないので何も出さない
        val hack = if (on) bootShinyHack else null
        val seedAddr = if (on && hack == null && !bootShinyHackBlocked) PokeSeedTable.addressFor(bootGameCode, bootRomRevision) else null
        val sb2 = if (on && hack == null && !bootShinyHackBlocked) PokeShinyTable.entryFor(bootGameCode, bootRomRevision) else null
        // 対応するハックロムが差し替わったら、アンカーは捨てて張り直す
        if (pokeShinyHack != hack) {
            pokeShinyHack = hack
            pokeShinyAnchorSeed = null
            pokeShinyHackAnchor = null
            pokeShinyScanGen++
        }
        if (hack != null || (seedAddr != null && sb2 != null)) {
            pokeShinySeedAddr = seedAddr
            pokeShinySb2 = sb2
            pokeShinyTarget = PokeShinyTarget.fromPref(config.str("pokeShinyTarget", PokeShinyTarget.STATIONARY.prefValue))
            if (pokeShinyView == null) {
                val v = PokeSeedView(this)
                root.addView(v, FrameLayout.LayoutParams(
                    FrameLayout.LayoutParams.WRAP_CONTENT, FrameLayout.LayoutParams.WRAP_CONTENT,
                    Gravity.TOP or Gravity.END
                ).apply {
                    val d = resources.displayMetrics.density
                    setMargins((8 * d).toInt(), (64 * d).toInt(), (8 * d).toInt(), 0)
                })
                PokeShinyOverlay.register(this, v)
                pokeShinyView = v
                pokeShinyAnchorSeed = null
                pokeShinyHackAnchor = null
                pokeShinyScanGen++
                handler.post(pokeShinyPoll)
            } else {
                // onPause で止めた定期読み直しを戻す（二重に積まないよう、外してから入れる）
                handler.removeCallbacks(pokeShinyPoll)
                handler.post(pokeShinyPoll)
            }
        } else if (pokeShinyView != null) {
            handler.removeCallbacks(pokeShinyPoll)
            root.removeView(pokeShinyView)
            PokeShinyOverlay.unregister(this)
            pokeShinyView = null
            pokeShinySeedAddr = null
            pokeShinySb2 = null
            pokeShinyAnchorSeed = null
            pokeShinyHackAnchor = null
            pokeShinyScanGen++
        }
    }

    /** 表ID・裏IDを読む（セーブブロック2の +0xA。読めない・ポインタが正しくないときは null） */
    private fun readShinyTrainerIds(sb2: PokeShinyTable.Entry): Int? {
        val base: Long = if (sb2.saveBlock2IsPointer) {
            readShinySb2Base(sb2.saveBlock2Address) ?: return null
        } else {
            sb2.saveBlock2Address
        }
        return Lcrng.seedFromBytes(NativeLib.readMemory(base + 0xAL, 4))?.toInt()
    }

    /**
     * セーブブロック2へのポインタ変数をたどって、その実アドレスを返す。
     * セーブが読み込まれる前はポインタがまだ無い（0 のまま）ので、その間は null
     */
    private fun readShinySb2Base(pointerAddress: Long): Long? {
        val p = Lcrng.seedFromBytes(NativeLib.readMemory(pointerAddress, 4)) ?: return null
        if (p < 0x02000000L || p >= 0x02040000L || p % 4L != 0L) return null
        return p
    }

    /** ポインタ変数からセーブブロック2をたどり、+0xA の表ID・裏IDを読む（ハックロム用） */
    private fun readShinyIdsFromPointer(pointerAddress: Long): Int? {
        val base = readShinySb2Base(pointerAddress) ?: return null
        return Lcrng.seedFromBytes(NativeLib.readMemory(base + 0xAL, 4))?.toInt()
    }

    /**
     * sfc32 の状態（a, b, c, counter の4ワード）を読む。読めないときは null。
     * 全て 0 の状態は「まだ種が作られていない」状態なので、その間は出さない
     * （観測した全セッションで、使われていない対の状態はオール 0 のままだった）
     */
    private fun readSfc32State(address: Long): IntArray? {
        val bytes = NativeLib.readMemory(address, 16) ?: return null
        if (bytes.size < 16) return null
        val out = IntArray(Sfc32Rng.STATE_WORDS)
        for (i in out.indices) {
            out[i] = (Lcrng.seedFromBytes(bytes.copyOfRange(i * 4, i * 4 + 4)) ?: return null).toInt()
        }
        if (out.all { it == 0 }) return null
        return out
    }

    /** アンカーを張り直して、色違いまでの進数を裏で走査する（結果は世代が合うときだけ取り込む） */
    private fun startShinyScan(seed: Int, ids: Int, target: PokeShinyTarget) {
        pokeShinyAnchorSeed = seed
        pokeShinyAnchorIds = ids
        pokeShinyAnchorTarget = target
        pokeShinyFound = null
        pokeShinyScanDone = false
        val gen = ++pokeShinyScanGen
        val tid = ids and 0xFFFF
        val sid = (ids ushr 16) and 0xFFFF
        Thread {
            val found = runCatching { PokeShinyCalc.nextShinyAdvance(seed, tid, sid, target) }.getOrNull()
            handler.post {
                if (gen != pokeShinyScanGen) return@post
                if (pokeShinyAnchorSeed != seed || pokeShinyAnchorIds != ids || pokeShinyAnchorTarget != target) return@post
                pokeShinyFound = found
                pokeShinyScanDone = true
            }
        }.start()
    }

    /** ハックロム用のアンカーを張り直して、色違いまでのステップ数を裏で走査する */
    private fun startShinyHackScan(state: IntArray, ids: Int, target: PokeShinyTarget) {
        pokeShinyHackAnchor = state.copyOf()
        pokeShinyHackAnchorIds = ids
        pokeShinyAnchorTarget = target
        pokeShinyFound = null
        pokeShinyScanDone = false
        val gen = ++pokeShinyScanGen
        val tid = ids and 0xFFFF
        val sid = (ids ushr 16) and 0xFFFF
        val anchor = state.copyOf()
        Thread {
            val found = runCatching {
                Sfc32Rng.nextShinyAdvance(anchor, tid, sid, PokeShinyCalc.MAX_ADVANCE_PLAIN)
            }.getOrNull()
            handler.post {
                if (gen != pokeShinyScanGen) return@post
                val a = pokeShinyHackAnchor ?: return@post
                if (!a.contentEquals(anchor) || pokeShinyHackAnchorIds != ids || pokeShinyAnchorTarget != target) return@post
                pokeShinyFound = found
                pokeShinyScanDone = true
            }
        }.start()
    }

    /**
     * ハックロム用の読み直し（sfc32 の状態と表ID・裏IDを読む）。
     * アンカー方式と表示の作法は素の版（[pollPokeShiny]）と同じで、
     * 経過ぶんの差し引きは [Sfc32Rng.stepsBetween] で数える。
     * 狙う対象で性格値の列は変わらないため、対象はアンカーの張り直し条件にだけ使う
     */
    private fun pollPokeShinyHack(view: PokeSeedView, hack: PokeShinyHackTable.Entry) {
        val state = readSfc32State(hack.stateAddress)
        val ids = if (state != null) readShinyIdsFromPointer(hack.saveBlock2PointerAddress) else null
        if (state == null || ids == null) {
            view.setDisplay("")
            return
        }
        val target = pokeShinyTarget
        val anchor = pokeShinyHackAnchor
        if (anchor == null || pokeShinyHackAnchorIds != ids || pokeShinyAnchorTarget != target) {
            startShinyHackScan(state, ids, target)
            view.setDisplay("")
            return
        }
        if (!pokeShinyScanDone) {
            view.setDisplay("")
            return
        }
        val found = pokeShinyFound
        if (found == null) {
            // 走査の上限まで探して見つからなかった。上限ぶん進んだら張り直す
            val cap = PokeShinyCalc.MAX_ADVANCE_PLAIN
            val elapsed = Sfc32Rng.stepsBetween(anchor, state, cap)
            if (elapsed == null || elapsed >= cap) startShinyHackScan(state, ids, target)
            view.setDisplay("")
            return
        }
        val elapsed = Sfc32Rng.stepsBetween(anchor, state, found + 1_000_000L)
        if (elapsed == null || elapsed > found) {
            // アンカーを過ぎた（色違いのステップを通過した・種が作り直された等）ので張り直す
            startShinyHackScan(state, ids, target)
            view.setDisplay("")
            return
        }
        val remaining = found - elapsed
        view.setDisplay(getString(R.string.pg_shiny_overlay_format, remaining, PokeShinyCalc.secondsFor(remaining)))
    }

    /** 色違いまでの残りを 1 回読み直して表示へ渡す（読めない・走査中・見つからないときは出さない） */
    private fun pollPokeShiny(view: PokeSeedView) {
        pokeShinyHack?.let { pollPokeShinyHack(view, it); return }
        val seedAddr = pokeShinySeedAddr ?: return
        val sb2 = pokeShinySb2 ?: return
        val seed = Lcrng.seedFromBytes(NativeLib.readMemory(seedAddr, 4))?.toInt() ?: return
        val ids = readShinyTrainerIds(sb2)
        if (ids == null) {
            view.setDisplay("")
            return
        }
        val target = pokeShinyTarget
        val anchorSeed = pokeShinyAnchorSeed
        if (anchorSeed == null || pokeShinyAnchorIds != ids || pokeShinyAnchorTarget != target) {
            startShinyScan(seed, ids, target)
            view.setDisplay("")
            return
        }
        if (!pokeShinyScanDone) {
            view.setDisplay("")
            return
        }
        val found = pokeShinyFound
        if (found == null) {
            // 走査の上限まで探して見つからなかった。上限ぶん進んだら張り直す
            val cap = PokeShinyCalc.maxAdvanceFor(target)
            val elapsed = LcRng.countAdvances(anchorSeed, seed, cap)
            if (elapsed == null || elapsed >= cap) startShinyScan(seed, ids, target)
            view.setDisplay("")
            return
        }
        val elapsed = LcRng.countAdvances(anchorSeed, seed, found + 1_000_000L)
        if (elapsed == null || elapsed > found) {
            // アンカーを過ぎた（色違いの進数を通過した・リセットされた等）ので張り直す
            startShinyScan(seed, ids, target)
            view.setDisplay("")
            return
        }
        val remaining = found - elapsed
        view.setDisplay(getString(R.string.pg_shiny_overlay_format, remaining, PokeShinyCalc.secondsFor(remaining)))
    }

    /**
     * 第 1 世代ウォッチ表示の付け外しを設定と ROM に合わせる（シード表示と同じ形）。
     * オンでも、[PokeGen1Detect] で同定できない ROM・F1 が使えない版では View を作らない
     * （メモリ読み出しも一切しない）。位置は右上のシード表示の下。
     */
    private fun syncGen1Watch() {
        val root = emuRoot ?: return
        val det = bootGen1Detection as? Gen1Detection.Identified
        val available = config.bool("pokeGen1WatchOverlay", false) && det != null &&
            Gen1Feature.F1_WATCH in det.features
        if (available) {
            gen1WatchPins = PokeGen1WatchPins.load(config.game)
            gen1WatchLastBytes = null // ピンの並びが変わっているかもしれないので、控えは捨てる
            if (gen1WatchView == null) {
                val v = PokeGen1WatchView(this)
                root.addView(v, FrameLayout.LayoutParams(
                    FrameLayout.LayoutParams.WRAP_CONTENT, FrameLayout.LayoutParams.WRAP_CONTENT,
                    Gravity.TOP or Gravity.END
                ).apply {
                    val d = resources.displayMetrics.density
                    setMargins((8 * d).toInt(), (64 * d).toInt(), (8 * d).toInt(), 0)
                })
                PokeGen1WatchOverlay.register(this, v)
                gen1WatchView = v
                gen1WatchLastText = null
                handler.post(gen1WatchPoll)
            } else {
                // onPause で止めた定期読み直しを戻す（二重に積まないよう、外してから入れる）
                handler.removeCallbacks(gen1WatchPoll)
                handler.post(gen1WatchPoll)
            }
        } else if (gen1WatchView != null) {
            handler.removeCallbacks(gen1WatchPoll)
            root.removeView(gen1WatchView)
            PokeGen1WatchOverlay.unregister(this)
            gen1WatchView = null
            gen1WatchPins = emptyList()
            gen1WatchLastText = null
            gen1WatchLastBytes = null
        }
    }

    /** ウォッチを 1 回読み直して表示へ渡す（前回と同じときは何もしない） */
    private fun pollGen1Watch(view: PokeGen1WatchView) {
        val bytes = gen1WatchPins.map { pin -> NativeLib.readMemory(pin.address.toLong(), pin.sizeBytes) }
        // 前回と同じバイト列なら、文字列化も表示の作り直しもしない
        val last = gen1WatchLastBytes
        if (last != null && last.size == bytes.size &&
            bytes.indices.all { i -> bytes[i].contentEquals(last[i]) }
        ) return
        gen1WatchLastBytes = bytes
        val lines = gen1WatchPins.mapIndexed { i, pin -> PokeGen1WatchPins.displayLine(pin, bytes[i]) }
        val joined = lines.joinToString("\n")
        if (joined == gen1WatchLastText) return
        gen1WatchLastText = joined
        view.setLines(lines)
    }

    /** 画面のリフレッシュレートと低遅延モード */
    private fun setupDisplay() {
        val lp = window.attributes
        if (Build.VERSION.SDK_INT >= 30 && config.bool("minimalPostProcessing", true)) {
            lp.preferMinimalPostProcessing = true
        }
        @Suppress("DEPRECATION")
        val dispNow = if (Build.VERSION.SDK_INT >= 30) display else windowManager.defaultDisplay
        // 可変リフレッシュレート（VRR）の画面：速さを固定せず、ゲームの 59.73Hz を伝えて合わせてもらう
        val adaptive = Build.VERSION.SDK_INT >= 31 && config.bool("vrrMatch", true) &&
            (dispNow?.mode?.alternativeRefreshRates?.isNotEmpty() == true)
        if (adaptive) {
            lp.preferredDisplayModeId = 0
            lp.preferredRefreshRate = 59.7275f
        } else if (config.bool("refresh60", true)) {
            @Suppress("DEPRECATION")
            val disp = if (Build.VERSION.SDK_INT >= 30) display else windowManager.defaultDisplay
            val current = disp?.mode
            if (disp != null && current != null) {
                // 解像度が同じで、60Hz の倍数のモードのうちいちばん高いもの（120Hz があればそれ、なければ 60Hz）
                val best = disp.supportedModes
                    .filter { it.physicalWidth == current.physicalWidth && it.physicalHeight == current.physicalHeight }
                    .filter { val r = it.refreshRate / 60f; abs(r - Math.round(r)) < 0.02f && Math.round(r) >= 1 }
                    .maxByOrNull { it.refreshRate }
                if (best != null) lp.preferredDisplayModeId = best.modeId
            }
        }
        window.attributes = lp
    }

    override fun onResume() {
        super.onResume()
        hideSystemBars()
        if (loaded) {
            // 設定画面・チート画面から戻ってきたときのために、毎回読み直す
            config = GameConfig(this, store, romName).also { it.overrides = retryOverrides; it.known = knownCompat }
            applySettings()
            syncExternalScreen() // 外部ディスプレイ設定の変更も、その場で合わせる（起動時と同じく外部が先：開始・停止が先に決まれば、パネル側の合わせ直しがその結果を見て画面を選べる）
            syncPanelScreen() // 2 つ目の画面のパネルも、設定の変更（入・切・出す画面・項目）に合わせる
            companionStartFor(rom, romName) // 下画面コンパニオンの準備（ファイルがあるゲームだけ）
            // 設定から戻ったときは、読み込み済みのパックの書き込み許可もその場で合わせ直す
            // （コンパニオン表示を開いていないと定期処理が回らず、許可の取り消しが frame() へ届かないため）
            companionPack?.let { refreshPackGameWrite(it) }
            checkSettingsChanged()
            // ファイルは変わっていない読み直しでも、コア側はファイルの状態へ戻る。
            // 実際に読み直されたとき（セッション中で読み直されなかったときは除く）は、
            // 「押している間だけ効く」の写しもファイルの状態へ合わせ直させる
            if (NativeLib.loadCheats(store.cheatLoadPath(romName))) HeldCheats.resyncToFileState()
            if (bgPlaying) {
                BgPlayService.stop(applicationContext); bgPlaying = false
                // 前面に戻ったので、以降の書き戻しは通常の onPause の経路が担う
                BgPlayService.clearWriteBackPending(romName)
            }
            // ユーザーが一時停止している間・パッド配置の編集中は再開しない（大きな ROM の
            // 再開箇所と同じく !menuOpen && !userPaused の両方を見る作法に、編集中も加える）
            if (!menuOpen && !userPaused && !pad.editMode) NativeLib.setPaused(false)
            setGameState(loading = false, playing = true)
            // 第29弾：画面を消しても動かし続ける設定なら、通知を出してよいか聞く（Android 13 以上・1 回だけ）
            if (Build.VERSION.SDK_INT >= 33 && config.bool("bgPlay", false) && !notifAsked && !global.getBoolean("notifAsked", false) &&
                checkSelfPermission(android.Manifest.permission.POST_NOTIFICATIONS) != android.content.pm.PackageManager.PERMISSION_GRANTED) {
                notifAsked = true
                runCatching { requestPermissions(arrayOf(android.Manifest.permission.POST_NOTIFICATIONS), 2901) }
            }
            applyMinimalPostProcessing()
            checkLeAudio()
            startSensors()
            requestAudioFocus()
            setupBitPerfect()
            // AYN の本体のボタン合わせは、アプリを起動した直後に出す（ゲームの途中では出さない。v1.14.1）
            if (netMode >= 0) holdWifiLowLatency(true)
            // 第27弾：ゲーム中は画面の（UI の）スレッドを「画面表示に急ぐ」優先度にして、入力を早く受け取る
            // （旧設定 uiPriority は v1.11.0 で画面から外し、保存値も cleanup で消去済み。常にオンとして読んでいた残りを外した）
            runCatching { android.os.Process.setThreadPriority(android.os.Process.THREAD_PRIORITY_URGENT_DISPLAY) }
            checkPowerSave()
            startLowBatteryWatch()
            checkBtWifiInterference()
        }
        ptForeground = true
        panelForeground = true // 前面に戻ったので、下画面パネルの操作を再び受け付ける
        ptSync()
        handler.post(ticker)
    }

    override fun onPause() {
        super.onPause()
        // 小さい画面（ピクチャー・イン・ピクチャー）では止めずに動かし続ける。
        // ただし前面ではないので、下画面パネルの門番は裏再生の経路と同じくここで閉じる
        // （押下中のパネル操作も全部離す）
        if (isInPictureInPictureMode) {
            panelForeground = false
            panelScreen?.releaseHeldInputs()
            return
        }
        // 前面を離れたら、下画面パネルの操作は受け付けない（表示は残す。裏再生の設計は変えない）。
        // 押下中のパネル操作はこの時点で全部離す
        panelForeground = false
        panelScreen?.releaseHeldInputs()
        // 重ね表示の定期読み直しは、画面が見えていない間は止める（戻すのは onResume → applySettings の sync）
        handler.removeCallbacks(pokeSeedPoll)
        handler.removeCallbacks(pokeShinyPoll)
        handler.removeCallbacks(gen1WatchPoll)
        // 第29弾：画面を消しても・ほかのアプリに移っても動かし続ける（設定）
        if (bgPlayWanted()) {
            pad.releaseAll()
            BgPlayService.start(applicationContext, romName)
            bgPlaying = true
            BgPlayService.noteWriteBackPending(romName)
            setGameState(loading = false, playing = false)
            return
        }
        ptForeground = false
        ptSync()
        handler.removeCallbacks(ticker)
        publishAudioDiag()
        pad.releaseAll()
        stopSensors()
        vibrator?.cancel()
        abandonAudioFocus()
        clearBitPerfect()
        holdWifiLowLatency(false)
        runCatching { android.os.Process.setThreadPriority(android.os.Process.THREAD_PRIORITY_DEFAULT) }
        if (loaded) {
            NativeLib.setPaused(true)
            runCatching { rememberIdleLoop() }
            runCatching { NativeLib.getInputReadLine().takeIf { it >= 0 }?.let { config.game.edit().putString("inputReadLine", it.toString()).apply() } }
            // 書き戻し：別のセーブを選択中は、そのセーブへだけ書く（フォルダ側・共有フォルダには触らない）。
            // 最初のセーブのときは従来どおり（第28弾：共有するフォルダに書き、フォルダのゲームは
            // その場所のセーブファイル自体へも書き戻す（FolderSave））
            val saveData = runCatching { NativeLib.getSaveData() }.getOrNull()
            val app = applicationContext
            val name = romName
            if (!store.isOriginalSaveSelected(name)) {
                if (saveData != null) {
                    Thread { store.writeSelectedSaveData(name, saveData) }.apply { isDaemon = true }.start()
                }
            } else if (SaveSync.folder(this) != null || folderGameEntry != null) {
                if (SaveSync.folder(this) != null) {
                    Thread { SaveSync.syncOut(app, name, saveData) }.apply { isDaemon = true }.start()
                }
                folderGameEntry?.let { fe ->
                    Thread { FolderSave.writeBack(app, fe, saveData) }.apply { isDaemon = true }.start()
                }
            }
            // 一覧に出す画面写真
            NativeLib.getScreenshot()?.let { runCatching { store.writePng(store.thumbFile(romName), it, NativeLib.getVideoWidth(), NativeLib.getVideoHeight()) } }
        }
    }

    override fun onStop() {
        super.onStop()
        // 小さい画面を閉じたとき（onPause を飛ばしているので、ここで止める）
        if (loaded && !isChangingConfigurations && !bgPlaying) NativeLib.setPaused(true)
        ptForeground = false
        panelForeground = false
        panelScreen?.releaseHeldInputs()
        ptSync()
    }

    /** 第28弾：メモリーが足りないとき、作り直せるもの（先読み・巻き戻しの一部）を捨てる（設定） */
    @Suppress("DEPRECATION")
    override fun onTrimMemory(level: Int) {
        super.onTrimMemory(level)
        if (loaded && config.bool("trimMemory", true)) runCatching { NativeLib.trimMemory(level) }
    }

    override fun onDestroy() {
        // 裏で読み込み中の場合は印を立てる（読み込み側が終わった後に自分で片付ける）
        loadAborted = true
        handler.removeCallbacks(ptFlusher)
        stopReconnectTick() // 自動再接続のカウントダウンが残っていたら止める（画面と一緒に終わる）
        reconnectDialog = null
        ptForeground = false
        ptSync() // プレイ時間の最後の区間を確定させる（電池セーブが書き出される unloadGame より前）
        CellNet.stop(applicationContext)
        if (bgPlaying) { BgPlayService.stop(applicationContext); bgPlaying = false }
        setGameState(loading = false, playing = false)
        if (isFinishing) WifiAwareLink.close()
        powerSaveReceiver?.let { runCatching { unregisterReceiver(it) } }
        powerSaveReceiver = null
        lowBatteryReceiver?.let { runCatching { unregisterReceiver(it) } }
        lowBatteryReceiver = null
        super.onDestroy()
        // コンパニオンの停止は後始末の最初に行う（監視スレッドの合流を先に済ませ、
        // 残りの後始末＝自動ステート保存・unloadGame と重ならないようにする）
        companionStop()
        if (companionExecutorLazy.isInitialized()) runCatching { companionExecutorLazy.value.shutdown() }
        pressLayer?.release()
        getSystemService(android.hardware.input.InputManager::class.java)?.unregisterInputDeviceListener(padDeviceListener)
        externalScreen?.stop()
        panelScreen?.stop()
        panelScreen = null
        foldWatcher?.stop()
        cheevos?.close()
        // カメラの解析用スレッド：作られていたら閉じる（前は画面を閉じても残っていた。作られていないのに閉じようとして作らないよう、初期化済みか見てから）
        if (cameraExecutorLazy.isInitialized()) runCatching { cameraExecutorLazy.value.shutdown() }
        stopControllers()
        if (isFinishing) stopRecording()
        if (loaded && isFinishing && claimCoreUnload()) {
            if (!linked && !hungNow && config.bool("autoState", false)) {
                if (NativeLib.saveState(store.stateFile(romName, 0).absolutePath)) markStateVersion(store.stateFile(romName, 0))
                runCatching { saveThumb(0) }
            }
            NativeLib.setSurface(null)
            // ネイティブ側の固定一覧はコアを降ろすと消えるため、メモリ検索の固定印の写しも空にする
            MemorySearchDialog.clearFrozen()
            NativeLib.unloadGame() // ここで電池セーブが書き出される
            // 終了時の書き戻し：電池セーブが写しへ出たここで、フォルダ側・
            // 共有フォルダ側へも書き戻す。従来は裏再生の回（印がある場合）
            // だけで、通常終了では onPause のデーモンスレッド任せだった
            // （プロセスが先に終わると、その回の進行が反映されない）。
            // 裏再生の回は onPause の書き戻しを通っていないので、印
            // （BgPlayService）があれば書き戻し先の設定が無くても対象にする。
            // 遅い相手で onDestroy が止まり続けないよう、別の糸で走らせて
            // 上限まで待つ。終わらなければ印を残し、次の画面の onDestroy が
            // 引き継ぐ（印はプロセス側で持つ：裏再生の間に画面が作り直され
            // ても、終わる画面の実例が引き継げる）
            run {
                val app = applicationContext
                val name = romName
                val fe = folderGameEntry
                val pending = BgPlayService.writeBackPendingFor(name)
                if (pending) BgPlayService.clearWriteBackPending(name)
                if (store.isOriginalSaveSelected(name) && (pending || SaveSync.folder(app) != null || fe != null)) {
                    val data = runCatching { store.saveFile(name).readBytes() }.getOrNull()
                    if (data != null) {
                        val t = Thread {
                            if (SaveSync.folder(app) != null) SaveSync.syncOut(app, name, data)
                            if (fe != null) FolderSave.writeBack(app, fe, data)
                        }
                        t.start()
                        runCatching { t.join(WRITEBACK_JOIN_MS) }
                        if (t.isAlive) BgPlayService.noteWriteBackPending(name)
                    }
                }
            }
            // 自動同期はアプリ起動直後だけになったため、ゲーム終了時には走らせない
            // （手動の同期は今までどおり使える）
            NativeLib.setActivity(null)
            loaded = false
            if (runningRomName == romName) runningRomName = null
            syncRunningRecord(applicationContext) // 棚（別プロセス）の歯止め用に、控えへも反映する
        }
        relaunchIntent?.let { next ->
            relaunchIntent = null
            // 閉じ終わってから、同じゲームを開き直す
            Handler(Looper.getMainLooper()).postDelayed({
                runCatching { applicationContext.startActivity(next.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }
            }, 150)
        }
        if (isFinishing) {
            DirectRom.release()
            btBridge?.close()
            btBridge = null
            if (netPlan?.method == NetMethod.WIFI_DIRECT) runCatching { WifiDirect(this).removeGroup() }
            Thread { runCatching { PortMapper.unmap() } }.apply { isDaemon = true }.start() // 第31弾：開けたポートを閉じる
        }
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (hasFocus) hideSystemBars()
        if (hasFocus) capturePointerIfMouse()
        // ゲームの画面に戻ったら、音の優先権を取り直す（ほかのアプリに取られたままにしない）
        if (hasFocus && loaded && !isFinishing) {
            if (focusMuted) { focusMuted = false; applyAudioEnabled() }
            requestAudioFocus()
            checkVolumeZero()
        }
    }

    // ---- マウスを直接受け取る（ポインターキャプチャー） ----
    private var mouseKeys = 0
    private var mouseDx = 0f
    private var mouseDy = 0f

    private fun hasMouse() = InputDevice.getDeviceIds().any { id ->
        InputDevice.getDevice(id)?.let { !it.isVirtual && it.supportsSource(InputDevice.SOURCE_MOUSE) } == true
    }

    /** マウスがつながっていれば、画面のカーソルを消して動きとボタンを直接受け取る（左＝A・右＝B・中＝START、動き＝十字キー） */
    private fun capturePointerIfMouse() {
        if (!loaded || menuOpen || !config.bool("mouseCapture", true) || !hasMouse()) return
        val v = window.decorView
        v.isFocusable = true
        v.isFocusableInTouchMode = true
        v.setOnCapturedPointerListener { _, e -> onMouse(e); true }
        v.requestPointerCapture()
    }

    /** マウスを止めたら十字キーを離す（定期的に呼ぶ） */
    private fun mouseDecay() {
        val dirs = NativeLib.KEY_LEFT or NativeLib.KEY_RIGHT or NativeLib.KEY_UP or NativeLib.KEY_DOWN
        if (mouseKeys and dirs == 0) return
        mouseDx *= 0.5f
        mouseDy *= 0.5f
        var k = mouseKeys and dirs.inv()
        if (mouseDx < -4f) k = k or NativeLib.KEY_LEFT
        if (mouseDx > 4f) k = k or NativeLib.KEY_RIGHT
        if (mouseDy < -4f) k = k or NativeLib.KEY_UP
        if (mouseDy > 4f) k = k or NativeLib.KEY_DOWN
        if (k != mouseKeys) { mouseKeys = k; pushKeys() }
    }

    private fun onMouse(e: MotionEvent): Boolean {
        var k = 0
        if (e.isButtonPressed(MotionEvent.BUTTON_PRIMARY)) k = k or NativeLib.KEY_A
        if (e.isButtonPressed(MotionEvent.BUTTON_SECONDARY)) k = k or NativeLib.KEY_B
        if (e.isButtonPressed(MotionEvent.BUTTON_TERTIARY)) k = k or NativeLib.KEY_START
        if (e.isButtonPressed(MotionEvent.BUTTON_BACK)) k = k or NativeLib.KEY_L
        if (e.isButtonPressed(MotionEvent.BUTTON_FORWARD)) k = k or NativeLib.KEY_R
        // 動き：少し動かしたら、その向きを押したことにする（止めると離す）
        mouseDx = mouseDx * 0.6f + e.getAxisValue(MotionEvent.AXIS_RELATIVE_X)
        mouseDy = mouseDy * 0.6f + e.getAxisValue(MotionEvent.AXIS_RELATIVE_Y)
        val t = 4f
        if (mouseDx < -t) k = k or NativeLib.KEY_LEFT
        if (mouseDx > t) k = k or NativeLib.KEY_RIGHT
        if (mouseDy < -t) k = k or NativeLib.KEY_UP
        if (mouseDy > t) k = k or NativeLib.KEY_DOWN
        if (k != mouseKeys) {
            mouseKeys = k
            pushKeys()
        }
        return true
    }

    private fun hideSystemBars() {
        WindowInsetsControllerCompat(window, window.decorView).apply {
            hide(WindowInsetsCompat.Type.systemBars())
            systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
        }
    }

    // ---------- 画面 ----------

    override fun surfaceCreated(holder: SurfaceHolder) { if (externalSurface == null) NativeLib.setSurface(holder.surface) }
    override fun surfaceChanged(holder: SurfaceHolder, format: Int, width: Int, height: Int) { if (externalSurface == null) NativeLib.setSurface(holder.surface) }
    override fun surfaceDestroyed(holder: SurfaceHolder) { if (externalSurface == null) NativeLib.setSurface(null) }

    // ---- 外部ディスプレイ・折りたたみ・小さい画面 ----
    private var externalScreen: ExternalScreen? = null
    private var panelScreen: SecondScreenPanel? = null

    /**
     * 外部ディスプレイへの表示を、設定に合わせて出す・消す（起動時と、設定から戻ったとき）。
     * 1 台で 2 本つないでいるとき（linkRoms あり）は使わない。設定を変えても
     * ゲームを起動し直さなくてよいよう、onResume でも毎回合わせ直す。
     */
    private fun syncExternalScreen() {
        val want = linkRoms.isEmpty() && config.bool("externalDisplay", true)
        if (want && externalScreen == null) {
            // avoidDisplayId にはパネルの使用中画面を生読みで渡す（外部画面がパネルと
            // 同じ画面へ重ならないように。パネル側の busyDisplayId と対の仕組み）。
            // avoidDisplayId が末尾の引数になったため、onSurface は括弧の中へ置く
            // （末尾ラムダのままだと avoidDisplayId へ結び付いてしまう）
            externalScreen = ExternalScreen(
                this,
                { videoW.toFloat() / videoH.coerceAtLeast(1) },
                { s -> onExternalSurface(s) },
                avoidDisplayId = { panelScreen?.activeDisplayId() ?: -1 },
            ).also { it.start() }
        } else if (!want && externalScreen != null) {
            externalScreen?.stop()
            externalScreen = null
        } else if (want) {
            // 生成済みでも合わせ直す：相手（パネル）が画面を離して空いたとき等、
            // 表示イベントが無くても映し直せるように（パネル側の refresh と対の仕組み）
            externalScreen?.refresh()
        }
    }

    /*
     * 表示用の題名・コードの控え。主スレッドからの取得は待ちなし版だけを使い、
     * 取れたときに控えを更新する。コアのロックが長い処理に取られていても、
     * パネルの状態更新やメニューの題名で主スレッドが止まらないため。
     * ロックが空いている通常時は毎回その場で取り直すので、表示は従来どおり。
     */
    @Volatile private var cachedGameTitle = ""
    @Volatile private var cachedGameCode = ""

    private fun displayGameTitle(): String {
        NativeLib.tryGetGameTitle()?.trim()?.let { if (it.isNotEmpty()) cachedGameTitle = it }
        return cachedGameTitle
    }

    private fun displayGameCode(): String {
        NativeLib.tryGetGameCode()?.trim()?.let { if (it.isNotEmpty()) cachedGameCode = it }
        return cachedGameCode
    }

    /**
     * 2 つ目の画面のクイック操作パネルを、設定に合わせて出す・消す（起動時と、設定から戻ったとき）。
     * 既定はオン。2 つ目の画面が無い端末では、パネル側が何も出さないので挙動は変わらない。
     * ボタンの実行は「機能の割り当て」と同じ runAction にそのまま渡す。
     */
    private fun syncPanelScreen() {
        val want = linkRoms.isEmpty() && config.bool("secondScreenPanel", true)
        if (want && panelScreen == null) {
            panelScreen = SecondScreenPanel(
                this,
                chosenDisplayId = { config.global.getString("panelDisplay", "auto")?.toIntOrNull() ?: -1 },
                panelConfig = { panelConfigNow() },
                busyDisplayId = { externalScreen?.activeDisplayId() ?: -1 },
                links = PanelLinks(
                    gameTitle = {
                        val t = displayGameTitle()
                        if (t.isNotEmpty()) t else store.displayTitleNoExt(romName)
                    },
                    sessionPlayMs = { sessionPlayMs() },
                    memo = { store.memo(romName) },
                    slots = { panelSlots() },
                    onSlotLoad = { slot -> if (!panelInputBlocked()) loadSlot(slot) },
                    onSlotSave = { slot -> if (!panelInputBlocked()) saveSlot(slot) },
                    cheats = { panelCheats() },
                    cheatsMaster = { store.cheatsMaster(romName) },
                    onCheatsMaster = { on ->
                        if (!panelInputBlocked()) {
                            store.setCheatsMaster(romName, on)
                            // すぐ効くよう読み込み直す（全体オフなら cheatLoadPath が空になり全部外れる）
                            NativeLib.loadCheats(store.cheatLoadPath(romName))
                        }
                    },
                    onCheatToggle = { index, on -> if (!panelInputBlocked()) panelToggleCheat(index, on) },
                    quickSettings = { panelQuickSettings() },
                    onQuickSetting = { id -> if (!panelInputBlocked()) panelQuickSettingTap(id) },
                    brightness = { window.attributes.screenBrightness },
                    onBrightness = { v ->
                        if (!panelInputBlocked()) {
                            val lp = window.attributes
                            lp.screenBrightness = v.coerceIn(0.01f, 1f)
                            window.attributes = lp
                        }
                    },
                    volume = { audioManager().getStreamVolume(android.media.AudioManager.STREAM_MUSIC) },
                    volumeMax = { audioManager().getStreamMaxVolume(android.media.AudioManager.STREAM_MUSIC) },
                    onVolume = { v -> if (!panelInputBlocked()) audioManager().setStreamVolume(android.media.AudioManager.STREAM_MUSIC, v, 0) },
                    onModeChange = { pad ->
                        if (!panelInputBlocked()) {
                            config.global.edit().putString("panelMode", if (pad) "pad" else "panel").apply()
                            panelScreen?.refresh()
                        }
                    },
                    onAction = { a, down, first -> panelAction(a, down, first) },
                    wirePad = { v -> wirePanelPad(v) },
                    padGone = {
                        panelPad?.let { it.releaseAll() }
                        panelPad = null
                        panelKeys = 0
                        panelTurbo = 0
                        if (panelRewind) { panelRewind = false; setRewind(mainPadRewind) }
                        pushKeys()
                    },
                    padHeld = { panelKeys != 0 || panelTurbo != 0 || panelRewind },
                    companionMode = { panelScreen?.companionMode },
                    onCompanionMode = { mode ->
                        panelScreen?.companionMode = mode
                        // コンパニオン表示が開いているかをネイティブへ写す
                        // （マップ表示が開いていない間は、状態の写しを伴う裏の取り込みが止まる）
                        runCatching { NativeLib.companionMapSetOpen(mode == "map") }
                        // 閉じたときはネイティブのコンパニオン機構もその時点で止める
                        // （閉じても第2コア・監視スレッド・Lua が残り続け、戻り経路の
                        // 終了処理と重なるのを断つ。再度開くときは選択→準備し直しで復帰する）
                        if (mode == null) companionStop()
                    },
                    onCompanionSelect = { item -> if (!panelInputBlocked()) companionSelect(item) },
                    companionTick = { companionTick() },
                    mapBitmap = { companionMapBitmap() },
                    mapToggle = { if (!panelInputBlocked()) runCatching { NativeLib.companionMapToggle() } },
                    packView = { companionPackViewInstance },
                    daisyView = { companionDaisyViewInstance },
                    // パネルを出す画面が無くなったら、コンパニオン機構（第2コア・Lua・
                    // デイジーの裏スレッド・裏の取り込み）を止める（表示先が無いまま
                    // 動き続ける経路を断つ）
                    onDisplayGone = { companionStop() },
                    // 画面が戻ったら準備し直す。companionStartFor は準備の前に
                    // closeCompanion() を呼ぶため、そのままでは保持中のコンパニオン表示が
                    // 閉じられて出し直されない。モードを控えておき、準備し直しで閉じられて
                    // いたら同じ種類で開き直す（View の付け直しまで行う）
                    onDisplayBack = {
                        val mode = panelScreen?.companionMode
                        companionStartFor(rom, romName)
                        if (mode != null && panelScreen?.companionMode == null) {
                            // 準備し直しの結果、その種類が実際に用意できたときだけ開き直す。
                            // 消失中にファイルが消えた・選択が別の種類へ変わった場合は
                            // 用意できていないので、開き直さず通常のパネルに戻す
                            // （用意できていない種類を開くと、「使えません」の表示や
                            // 黒画面のまま固まってしまう）
                            val ready = when (mode) {
                                // パックは裏で読み込むため、読み込みが始まっていれば
                                // 用意の途中（出来上がった時点で表示側が開き直す）
                                "pack" -> companionPackViewInstance != null || companionPackFuture != null
                                "daisy" -> companionDaisyViewInstance != null
                                // マップは companionStartFor が開始した条件（選択があり
                                // 送信用の形にできた）と同じ物差しで確かめる
                                "map" -> {
                                    val json = CompanionChoice.chosenMapJson(this, GameConfig.gamePrefsName(store, romName))
                                    json != null && CompanionMap.buildWire(json) != null
                                }
                                else -> false
                            }
                            if (ready) panelScreen?.openCompanion(mode)
                        }
                    },
                ),
                initialPage = { config.global.getInt("panelPage", 0) },
                onPageChange = { p -> config.global.edit().putInt("panelPage", p).apply() },
                panelBlocked = { panelInputBlocked() },
            ).also { it.start() }
        } else if (!want && panelScreen != null) {
            panelScreen?.stop()
            panelScreen = null
            // パネルを止めたらコンパニオンも止める（パネルが無いと、上画面メニューの
            // 「コンパニオンを閉じる」項目も出なくなり、止める経路が無くなるため）
            companionStop()
            // パネルが使っていた画面が空いたので、外部画面をもう一度合わせ直す。
            // onResume の合わせ直しは外部→パネルの順で、先に走った外部側ではパネルが
            // まだ画面を掴んでいて外部画面が選ばれない（avoidDisplayId）。この回で
            // パネルを止めたのなら、止めた直後に合わせ直さないと、外部画面は次の
            // onResume や表示イベントまで出ない
            syncExternalScreen()
        } else {
            panelScreen?.refresh()
        }
    }

    /** 巻き戻しオフの案内を出す押下の途中か（離したときに1回だけ出し、その押下の巻き戻しは渡さない） */
    private var panelRewindNotice = false

    // ---- 下画面コンパニオン（GBA DS 型マップ / GBADuo 型パック） ----
    /** コンパニオンの準備をしたゲームの saveKey（同じゲームでは準備し直さない） */
    private var companionStartedFor: String? = null
    /** 出せる画面が無くて準備を見送ったときに、画面の変化で準備し直す受け口（張っている間だけ非 null） */
    private var companionDisplayRetry: android.hardware.display.DisplayManager.DisplayListener? = null
    private var companionPack: CompanionPack? = null
    private var companionPackViewInstance: CompanionPackView? = null
    private var companionDaisy: CompanionDaisy? = null
    private var companionDaisyViewInstance: CompanionDaisyView? = null
    private var companionDaisyLastRefresh = 0L
    /** 準備した時点のコンパニオン入力（選択・取得・取り込み）の指紋。変わっていたら準備し直す */
    private var companionFingerprint: String? = null
    /** パック読み込みの世代。停止・差し替えのたびに進め、古い読み込みの残りを断つ */
    @Volatile private var companionLoadGen = 0
    private var companionPackFuture: java.util.concurrent.Future<*>? = null
    /** パックの tick を最後に呼んだ時刻（tickHz の間隔調整用） */
    private var companionPackLastTickMs = 0L
    /** game.lua の frame() への書き込み許可として、最後にネイティブへ渡した値 */
    private var companionGameWriteSent: Boolean? = null
    private var companionMapBitmapCache: android.graphics.Bitmap? = null
    private var companionMapFrameIdx = 0
    /** パックの input.confirm() で入れるキー（pushKeys の合流に混ぜる） */
    private var companionKeys = 0
    private val companionHandler = android.os.Handler(android.os.Looper.getMainLooper())
    /** input.confirm() で入れたキーを90ms後に離す予約。控えを持ち、新しい確認が来たときと
     *  止めるとき（companionStop）に取り消す（古い予約が新しい押下を途中で切らないように） */
    private val companionConfirmRelease = Runnable {
        companionKeys = 0
        pushKeys()
    }
    /** パックの tickHz がパネルの定期処理（約150ms）より細かいときに、間隔を補う繰り返し */
    private val companionPackTicker = object : Runnable {
        override fun run() {
            val pack = companionPack ?: return
            if (panelScreen?.companionMode != "pack") return
            // パッドモードへの切り替え等で View が窓から外れたら止める（表示先が無いのに
            // tick() を呼び続けない）。パネルへ戻れば companionTick が張り直す
            if (companionPackViewInstance?.isAttachedToWindow != true) return
            runCatching { companionPackViewInstance?.tick() }
            companionPackLastTickMs = android.os.SystemClock.uptimeMillis()
            companionHandler.postDelayed(this, (1000L / pack.tickHz).coerceIn(16L, 1000L))
        }
    }
    private val companionExecutorLazy = lazy { java.util.concurrent.Executors.newSingleThreadExecutor() }
    private val companionExecutor by companionExecutorLazy

    /**
     * パネルでコンパニオンの選択肢を選んだとき：選択をこのゲーム用に保存し
     * （既存のコンパニオンの選択と同じ choice.txt）、選んだものが準備されるよう
     * 準備し直してから、そのコンパニオンを開く
     */
    private fun companionSelect(item: CompanionChoice.ChoiceItem) {
        // 大きな ROM（32MB 超）ではコンパニオンを一切動かさない（利用者の確定指示 2026-12-19）
        if (rom.length() > CompanionFiles.BIG_ROM_SIZE) return
        val key = GameConfig.gamePrefsName(store, romName)
        CompanionChoice.setChoice(this, key, item.choice)
        companionStartedFor = null
        companionStartFor(rom, romName)
        panelScreen?.refresh()
        panelScreen?.openCompanion(item.kind)
    }

    /**
     * コンパニオンの入力（選択と、このゲーム用フォルダーの中身）と、ROM 本体の指紋。
     * 設定画面での選択は choice.txt を、取得（再ダウンロード）はフォルダーの中身を、
     * 取り込みは imported の中身と帳簿を変えるので、いずれも指紋に表れる。
     * ROM 本体も含める：同名の ROM がアプリ外で差し替わった場合に、前の ROM の
     * コンパニオンが新しい ROM へ残らないようにするため（フォルダーの中身だけでは
     * ROM の差し替えが表れない）
     */
    private fun companionFingerprintFor(key: String, romFile: java.io.File): String {
        val dir = CompanionFiles.romDir(this, key)
        val sb = StringBuilder(CompanionChoice.choice(this, key))
        dir.walkTopDown().filter { it.isFile }.sortedBy { it.absolutePath }.forEach { f ->
            sb.append('|').append(f.name).append(':').append(f.length()).append(':').append(f.lastModified())
        }
        sb.append("|rom:").append(romFile.absolutePath).append(':').append(romFile.length()).append(':').append(romFile.lastModified())
        return sb.toString()
    }

    /**
     * パネルが出せる画面があるか（パネル側の pickDisplay と同じ物差し：
     * プレゼンテーション用の画面のうち、自分の画面と、外部画面がゲームを
     * 映している画面を除いたものが 1 つでも残るか）。
     * 外部画面しか無い構成では残らないため、コンパニオンの表示先が無いことが分かる
     */
    private fun panelDisplayAvailable(): Boolean {
        val dm = getSystemService(android.hardware.display.DisplayManager::class.java) ?: return false
        val mine = (if (Build.VERSION.SDK_INT >= 30) display else @Suppress("DEPRECATION") windowManager.defaultDisplay)?.displayId
            ?: android.view.Display.DEFAULT_DISPLAY
        val busy = externalScreen?.activeDisplayId() ?: -1
        val all = runCatching {
            dm.getDisplays(android.hardware.display.DisplayManager.DISPLAY_CATEGORY_PRESENTATION)
        }.getOrNull() ?: return false
        return all.any { it.displayId != mine && it.displayId != busy }
    }

    /**
     * このゲーム用のコンパニオンファイルがあれば、2 つ目のコア（マップ）と
     * パックの Lua を準備する。2画面端末でだけ行う。ファイルの読み込みと
     * Lua の初期実行は重いので裏で行い、View の作成だけメインへ戻す
     */
    private fun companionStartFor(romFile: java.io.File, name: String) {
        if (!DualScreen.hasSecondScreen(this)) return
        if (linkRoms.isNotEmpty()) return
        // 対戦セッション（ロールバック／ネット対戦）でもコンパニオンは準備しない
        // （複数ROMリンクと同じ作法）。パックの game.lua の frame() からの書き込みが
        // 対戦中のメモリへ届くと、相手との同期ずれの原因になるため
        if (netPlan != null) return
        // 下画面パネルがオフのときは表示先が無いので、準備自体を走らせない
        // （準備だけ走ると、閉じる項目も出ないまま第2コアと Lua が動き続ける）
        if (!config.bool("secondScreenPanel", true)) return
        // パネルを出す設定でも、出せる画面が無い構成（外部画面にゲームを映していて、
        // 本体に 2 つ目の画面が無い等）では表示先が無いので、同じく準備しない
        // （一度も出ていないパネルは onDisplayGone も発火しないため、止める経路が無い）
        if (!panelDisplayAvailable()) {
            // 準備しない判断は変えないが、画面の変化で準備し直す受け口だけは残す。
            // 一度も出ていないパネルは、後から出せるようになっても onDisplayBack が
            // 発火しない（画面が消えた状態を経ていないため）ので、この受け口が無いと
            // 準備が二度と始まらないままになる
            armCompanionDisplayRetry()
            return
        }
        disarmCompanionDisplayRetry()
        val key = GameConfig.gamePrefsName(store, name)
        // 大きな ROM（32MB 超）ではコンパニオンを一切動かさない。門番は指紋の近道より
        // 前に置く：近道が先だと、同名 ROM が大きな ROM へ差し替わった場合に、止める
        // 処理も照合も走らず、前のゲームのコンパニオンが残ってしまう。止める処理を
        // 通すのは、カートリッジ差し替えで大きな ROM へ移ったときも同じ
        if (romFile.length() > CompanionFiles.BIG_ROM_SIZE) {
            companionStop()
            // フィールドを直接 null にするだけでは表示側へ伝わらないので、
            // 閉じる経路（表示の付け替えまで行う）を通す
            panelScreen?.closeCompanion()
            return
        }
        // 設定画面で選択・取得・取り込みが変わっていたら、同じゲームでも準備し直す
        val fingerprint = companionFingerprintFor(key, romFile)
        if (companionStartedFor == key && companionFingerprint == fingerprint) return
        companionStop()
        // 前のゲームのコンパニオン表示が下画面に残らないよう、表示側へも付け替えを伝える。
        // closeCompanion は受け口経由で companionStop も呼ぶため、準備済みの印はこの後に立てる
        panelScreen?.closeCompanion()
        companionStartedFor = key
        companionFingerprint = fingerprint
        // GBA DS 型：プロファイルをエンジンへ渡して第2コアを起こす（使う分はコンパニオンの選択に従う）
        val mapJson = CompanionChoice.chosenMapJson(this, key)
        if (mapJson != null) {
            val wire = CompanionMap.buildWire(mapJson)
            if (wire != null) runCatching { NativeLib.companionMapStart(romFile.absolutePath, wire) }
        }
        // GBADuo 型：パックを照合して Lua を読み込む（使う分はコンパニオンの選択に従う）
        val chosenPack = CompanionChoice.chosenPack(this, key)
        if (chosenPack != null) {
            val dir = chosenPack.dir
            val gen = companionLoadGen
            companionPackFuture = companionExecutor.submit {
                // 停止・差し替えの後に残っていたら、ネイティブへ読み込まずに終わる
                if (gen != companionLoadGen) return@submit
                val pack = CompanionPack.parse(dir)
                if (pack == null) { closePackDisplayOnFailure(gen, key); return@submit }
                val entry = RomStore.RomEntry(name, romFile, null)
                val code = CompanionFiles.gameCode(this, entry)
                val crc = CompanionFiles.crcOf(this, entry)
                // 直接取り込んだパックは、このゲーム用にユーザーが入れたものなので、照合はしない
                if (!chosenPack.imported && !pack.matches(code, crc)) { closePackDisplayOnFailure(gen, key); return@submit }
                if (!pack.load(code, pack.variantFor(code, crc)?.id)) {
                    // 停止・差し替えの後に失敗した分は、記録も表示もしない
                    // （probe 失敗の側と同じ世代照合）
                    if (gen != companionLoadGen) return@submit
                    notePackFailure(pack, key, pack.lastError())
                    closePackDisplayOnFailure(gen, key)
                    return@submit
                }
                // 読み込みの最中に停止・差し替えされていたら、読み込んだ分を降ろして終わる
                // （降ろす経路が無いと、止めた後に Lua が読み込まれたまま残る）
                if (gen != companionLoadGen) {
                    pack.unload()
                    return@submit
                }
                val probeErr = pack.probe()
                if (probeErr != null) {
                    val reason = pack.lastError()?.takeIf { it.isNotEmpty() } ?: probeErr
                    pack.unload()
                    notePackFailure(pack, key, reason)
                    closePackDisplayOnFailure(gen, key)
                    return@submit
                }
                // game.lua の frame() への書き込み許可を、読み込めた時点で渡しておく
                refreshPackGameWrite(pack)
                runOnUiThread {
                    // 反映の時点で世代が進んでいたら（停止・同じゲームの準備し直しが
                    // 割り込んでいたら）、古い読み込み結果は差し込まずに捨てる。
                    // companionStartedFor は準備し直しで同じ key に立て直されるため、
                    // key の照合だけでは古い反映を止められない（裏スレッド側と同じ世代照合）
                    if (gen != companionLoadGen) return@runOnUiThread
                    if (companionStartedFor != key) return@runOnUiThread
                    companionPack = pack
                    val view = CompanionPackView(this)
                    view.bind(pack)
                    view.onCallAction = { actionName, argsJson -> companionCallAction(pack, actionName, argsJson) }
                    companionPackViewInstance = view
                    // パック表示を開いたまま読み込みが終わったときは、出来た View で出し直す
                    if (panelScreen?.companionMode == "pack") panelScreen?.openCompanion("pack")
                }
            }
        }
        // PokeDaisy 型：使うデータ（選択に従う）があればリーダーと View を用意する（読み取り専用）
        val daisyJson = CompanionChoice.chosenDaisyJson(this, key)
        if (daisyJson != null) {
            val daisy = CompanionDaisy(daisyJson)
            companionDaisy = daisy
            val view = CompanionDaisyView(this)
            view.setDaisy(daisy)
            companionDaisyViewInstance = view
        }
    }

    /**
     * パックの読み込みが失敗したとき、その表示を開いたままにしていたら閉じて通常の
     * パネルへ戻す。読み込み失敗の経路（parse・照合・load・probe）は表示を閉じないため、
     * 表示復帰の開き直しや選択で開いたまま失敗すると、「使えません」の全画面表示が
     * 残り続けてしまう（保持モードの実在確認と同じ考え方：用意できていない種類は
     * 開いたままにしない）。成功時の画面反映と同じ世代・key 照合を通すので、
     * 停止・差し替えの後に届いた古い失敗では、新しい表示は閉じない。
     * 閉じる経路（closeCompanion）は companionStop まで通るため、準備済みの印も下り、
     * 次の onResume の準備し直しで（ファイルが直っていれば）回復できる
     */
    private fun closePackDisplayOnFailure(gen: Int, key: String) {
        runOnUiThread {
            if (gen != companionLoadGen) return@runOnUiThread
            if (companionStartedFor != key) return@runOnUiThread
            if (panelScreen?.companionMode == "pack") panelScreen?.closeCompanion()
        }
    }

    /** パックが使えなかった理由を、記録（ログ）と画面（トースト）の両方へ出す */
    private fun notePackFailure(pack: CompanionPack, key: String, reason: String?) {
        val why = reason?.takeIf { it.isNotEmpty() } ?: "unknown"
        runCatching {
            CrashLog.write(this, "companion", "pack unusable: game=$key pack=${pack.id} reason=$why")
        }
        runOnUiThread {
            // 別のゲームへ移っていたら、その画面には出さない
            if (companionStartedFor != key) return@runOnUiThread
            Toast.makeText(
                this,
                getString(R.string.panel_companion_unavailable) + ": " + why,
                Toast.LENGTH_LONG,
            ).show()
        }
    }

    /**
     * 出せる画面が無くて準備を見送ったときに、画面が変わったら準備し直す受け口を張る。
     * 既に張ってあれば張り直さない。登録できなかったときは従来どおり
     * 次の onResume の準備し直しに任せる
     */
    private fun armCompanionDisplayRetry() {
        if (companionDisplayRetry != null) return
        val dm = getSystemService(android.hardware.display.DisplayManager::class.java) ?: return
        val listener = object : android.hardware.display.DisplayManager.DisplayListener {
            override fun onDisplayAdded(displayId: Int) = retryCompanionStart()
            override fun onDisplayRemoved(displayId: Int) = retryCompanionStart()
            override fun onDisplayChanged(displayId: Int) = retryCompanionStart()
        }
        if (runCatching { dm.registerDisplayListener(listener, companionHandler) }.isSuccess) {
            companionDisplayRetry = listener
        }
    }

    /** 画面の変化を受けて準備し直す。受け口は1回で外し、結果は準備し直し側の判定に任せる */
    private fun retryCompanionStart() {
        disarmCompanionDisplayRetry()
        // ゲームが終わっていたら準備し直さない（companionStartFor の呼び出し元と
        // 同じく、読み込み済みのときだけ進める）
        if (!loaded) return
        companionStartFor(rom, romName)
    }

    /** 準備し直しの受け口を外す（準備が進んだときと、止めるときに呼ぶ） */
    private fun disarmCompanionDisplayRetry() {
        val listener = companionDisplayRetry ?: return
        // DisplayManager が取れないときは、フィールドを残したまま戻る。
        // 登録済みの受け口が残っているのにフィールドだけ消すと、次に張るとき
        // 二重登録になり、外したはずの旧い受け口が止めた後も準備し直しを
        // 呼び続ける。フィールドが残っていれば、次に外す機会に外し直せる
        val dm = getSystemService(android.hardware.display.DisplayManager::class.java) ?: return
        companionDisplayRetry = null
        runCatching { dm.unregisterDisplayListener(listener) }
    }

    private fun companionStop() {
        // 準備し直しの受け口も外す（止めた後に画面の変化で準備が始まらないように）
        disarmCompanionDisplayRetry()
        companionStartedFor = null
        companionFingerprint = null
        // 読み込みの後始末：世代を進めて読み込み中・待ち行列の分を無効にし、待ち行列からも外す
        companionLoadGen++
        companionPackFuture?.cancel(false)
        companionPackFuture = null
        companionHandler.removeCallbacks(companionPackTicker)
        // 「離す」予約も取り消す（止めた後の古い予約が、準備し直した側の新しい押下を切らないように）
        companionHandler.removeCallbacks(companionConfirmRelease)
        companionPackLastTickMs = 0L
        runCatching { NativeLib.companionMapStop() }
        runCatching { NativeLib.companionPackUnload() }
        companionGameWriteSent = null
        companionPack = null
        companionPackViewInstance = null
        // デイジーの View は破棄時に裏の実行スレッドも止める（作り直しのたびに残らないように）
        companionDaisyViewInstance?.let { runCatching { it.shutdown() } }
        companionDaisy = null
        companionDaisyViewInstance = null
        companionDaisyLastRefresh = 0L
        companionMapBitmapCache = null
        companionMapFrameIdx = 0
        if (companionKeys != 0) {
            companionKeys = 0
            pushKeys()
        }
    }

    /** パネル側のコンパニオン定期処理（約150msごと、コンパニオン表示中だけ呼ばれる） */
    private fun companionTick() {
        // game.lua が使えなくなった知らせがあれば、記録と画面の両方へ出す
        // （本体 update() 側の失敗と同じ作法。従来はネイティブ側の記録だけで、
        // 利用者には理由なく効かなくなったように見えた）
        runCatching { NativeLib.companionGameTakeError() }.getOrNull()?.let { why ->
            runCatching { CrashLog.write(this, "companion", "game.lua stopped: reason=$why") }
            Toast.makeText(this, getString(R.string.panel_companion_unavailable) + ": " + why, Toast.LENGTH_LONG).show()
        }
        // input.confirm() の予約があれば、本体へ A を短く入れる（原本と同じ「確認」の仕組み）
        if (runCatching { NativeLib.companionPackTakeConfirm() }.getOrDefault(false)) {
            companionKeys = NativeLib.KEY_A
            pushKeys()
            // 前の「離す」予約は取り消してから予約し直す（押下は最後の確認から90msに揃う）
            companionHandler.removeCallbacks(companionConfirmRelease)
            companionHandler.postDelayed(companionConfirmRelease, 90)
        }
        if (panelScreen?.companionMode == "pack") {
            val pack = companionPack
            if (pack != null) {
                // 設定やこのゲームの許可が開いたまま変わっても、frame() の許可へ追随させる
                refreshPackGameWrite(pack)
                // パックが宣言した tickHz の間隔でだけ update() を呼ぶ
                val interval = (1000L / pack.tickHz).coerceIn(16L, 1000L)
                val now = android.os.SystemClock.uptimeMillis()
                if (now - companionPackLastTickMs >= interval) {
                    companionPackLastTickMs = now
                    runCatching { companionPackViewInstance?.tick() }
                }
                // パネルの定期処理（約150ms）より細かい間隔は、専用の繰り返しで補う
                if (interval < 150L) {
                    companionHandler.removeCallbacks(companionPackTicker)
                    companionHandler.postDelayed(companionPackTicker, interval)
                }
            }
        }
        if (panelScreen?.companionMode == "daisy") {
            // デイジーの再読み取りは原本のサンプラと同じ約 1 秒間隔
            val now = android.os.SystemClock.uptimeMillis()
            if (now - companionDaisyLastRefresh >= 1000) {
                companionDaisyLastRefresh = now
                runCatching { companionDaisyViewInstance?.refresh() }
            }
        }
    }

    /** マップ表示の今のフレーム（アニメは呼び出しごとに 1 コマ進める） */
    private fun companionMapBitmap(): android.graphics.Bitmap? {
        val info = runCatching { NativeLib.companionMapInfo() }.getOrNull() ?: return companionMapBitmapCache
        if (info.size < 5) return companionMapBitmapCache
        // GBA DS 型は、取り込みができていない間は最後のフレームもロゴの
        // 仮画面も出さない（ネイティブが [7]=0 で知らせる）。控えも捨て、
        // 何も表示しない
        if (info.size >= 8 && info[7] == 0) {
            companionMapBitmapCache = null
            return null
        }
        val w = info[0]
        val h = info[1]
        val frames = info[2]
        val dimmed = info[3] == 1
        if (w <= 0 || h <= 0 || frames <= 0) return companionMapBitmapCache
        companionMapFrameIdx = (companionMapFrameIdx + 1) % frames
        val px = runCatching { NativeLib.companionMapFrame(companionMapFrameIdx) }.getOrNull()
            ?: return companionMapBitmapCache
        if (px.size < w * h) return companionMapBitmapCache
        var bmp = android.graphics.Bitmap.createBitmap(px, w, h, android.graphics.Bitmap.Config.ARGB_8888)
        if (dimmed) {
            // マップが古い（今は出せない）間は暗くして出す（原本の dimWhenUnavailable）
            val dark = bmp.copy(android.graphics.Bitmap.Config.ARGB_8888, true)
            val canvas = android.graphics.Canvas(dark)
            canvas.drawColor(0x8C000000.toInt())
            bmp = dark
        }
        companionMapBitmapCache = bmp
        return bmp
    }

    /**
     * パックの call アクション。ゲームへの書き込みは、パックの権限・全体設定・
     * このゲームの許可が全て揃ったときだけ許可し、最初の書き込みの前に
     * 今の状態をセーブしておく（原本 GBADuo と同じ門番）
     */
    private fun companionCallAction(pack: CompanionPack, name: String, argsJson: String): String? {
        return pack.call(name, argsJson, packWriteAllowed(pack))
    }

    /**
     * パックがゲームへ書き込めるか（call のアクションと game.lua の frame() で共用する門番）。
     * パックの権限・全体設定・このゲームの許可が全て揃ったときだけ true。
     * 最初の書き込みの前に今の状態をセーブしておく（原本 GBADuo と同じ）
     */
    private fun packWriteAllowed(pack: CompanionPack): Boolean {
        if (!pack.canWrite) return false
        val globalOk = config.global.getBoolean("companionWrite", false)
        val gameOk = config.bool("companionWriteOk", false)
        if (!globalOk || !gameOk) return false
        val key = GameConfig.gamePrefsName(store, romName)
        val flag = "companionBackup_$key"
        if (!config.global.getBoolean(flag, false)) {
            val dir = java.io.File(UserData.dir(this@EmulatorActivity, "companion"), "beforewrite").apply { mkdirs() }
            if (runCatching { NativeLib.saveState(java.io.File(dir, "$key.ss").absolutePath) }.getOrDefault(false)) {
                config.global.edit().putBoolean(flag, true).apply()
            } else {
                return false
            }
        }
        return true
    }

    /** game.lua の frame() への書き込み許可を、変わったときだけネイティブへ渡す */
    private fun refreshPackGameWrite(pack: CompanionPack) {
        val allowed = packWriteAllowed(pack)
        if (companionGameWriteSent != allowed) {
            companionGameWriteSent = allowed
            pack.setGameWriteAllowed(allowed)
        }
    }

    /**
     * パネルのボタンの受け先。原則は runAction にそのまま渡すが、巻き戻しだけは
     * 設定の実効値がオフのときに案内を出す（パネル専用の門番。コントローラーの割り当てや
     * 上の画面のパッドは従来どおり無言なので、共通の setRewind には入れない）。
     * 判定はゲーム側と同じ解決順（GameConfig.bool: ゲームごと→共通、既定オフ）で、
     * コアへ渡す "rewind" と同じ読み方をする
     */
    /**
     * 下画面パネルの操作を受け付けない状態か。ゲーム中のメニューが開いている間と、
     * この画面が前面に無い間（設定画面などが前面の間）は受け付けない。
     * あわせて、ハングの知らせが出ている間も受け付けない：知らせは直接表示で menuOpen も
     * 立てず activeDialog にも入らないため、門番が知らせを見ないと、知らせの前提
     * （止まったゲームへの対処）がパネルの操作（スロット読み込み・リセット等）で
     * 崩れたまま知らせだけが残ったり、パネルの確認が知らせの上に重なったりする。
     * 「設定を残すか」の確認も同じ直接表示で、同じ理由で門番に含める（確認の前提である
     * 止まっていたゲームへの対処が、裏のパネル操作で崩れないように）。
     * 物理コントローラーの dispatchKeyEvent が menuOpen で門番するのと同じ考え方で、
     * パネル側の受け口（panelAction・wirePanelPad・PanelLinks の実行口）は全部ここを通す。
     * 表示自体は残し、裏再生（bgPlay）の設計も変えない。変えるのはパネル操作の受け付けだけ
     */
    private fun panelInputBlocked(): Boolean =
        menuOpen || !panelForeground || hangDialog?.isShowing == true || retryKeepDialog?.isShowing == true

    private fun panelAction(a: KeyMap.Action, down: Boolean, first: Boolean) {
        if (panelInputBlocked()) {
            // 門番が閉じている間は新しい操作を受け付けない。離す操作だけは、
            // 離したときに発火する特殊分岐（終了系・設定・リセット・撮影・録画）を通さず
            // runAction の解放処理へそのまま渡す（押したままメニューが開いた・
            // 前面を離れたボタンの後始末が詰まらないように）
            if (down) return
            when (a) {
                KeyMap.Action.MENU, KeyMap.Action.QUIT_TO_LIST, KeyMap.Action.SAVE_QUIT_TO_LIST,
                KeyMap.Action.GAME_SETTINGS, KeyMap.Action.RESET,
                KeyMap.Action.SCREENSHOT, KeyMap.Action.RECORD -> return
                KeyMap.Action.REWIND -> {
                    panelRewindNotice = false // 巻き戻しオフの案内は出さない（印だけ消す）
                    if (!config.bool("rewind", false)) return
                }
                else -> {}
            }
            runAction(a, false, first)
            return
        }
        if (a == KeyMap.Action.QUIT_TO_LIST || a == KeyMap.Action.SAVE_QUIT_TO_LIST) {
            // 終了系の 2 つは、パネルからは指を離したときにだけ確認を出す（MENU が runAction へ
            // 届く形と同じにする）。押した瞬間（first）に出すと、確認ダイアログが開いた時点で
            // そのタッチの残り（離す・キャンセル）がパネルのボタンへ届かなくなり、DOWN で立てた
            // 押下表示（isPressed）を落とす経路が無くなって、青いまま残るため。
            // 確認の中身・保存先は runAction 側の共用関数（confirmQuitToList / confirmSaveQuit）が
            // 従来どおり行う。ここで変えるのはパネルからの発火のタイミングだけ
            if (!down) runAction(a, true, true)
            return
        }
        if (a == KeyMap.Action.GAME_SETTINGS) {
            // このゲームの設定も、終了系と同じく離したときにだけ開く。押した瞬間に別画面
            // （設定画面）を開くと、そのタッチの残りがボタンへ届かなくなり、DOWN で立てた
            // 押下表示（isPressed）が残るため。設定から戻っても、パネルの構成が同じなら
            // パネルは作り直されないので、残った表示は自然には消えない。開き先は runAction
            // 側の分岐（SettingsActivity.open）が従来どおり行う。ここで変えるのは発火の
            // タイミングだけ
            if (!down) runAction(a, true, true)
            return
        }
        if (a == KeyMap.Action.RESET) {
            // リセットも確認ダイアログを出すため、終了系と同じく離したときにだけ発火させる。
            // 押した瞬間にダイアログが開くと、そのタッチの残り（離す・キャンセル）がボタンへ
            // 届かなくなり、DOWN で立てた押下表示（isPressed）が残ってしまうため。
            // 確認の中身は runAction 側の分岐（confirmReset）が従来どおり行う。ここで変えるのは
            // パネルからの発火のタイミングだけ
            if (!down) runAction(a, true, true)
            return
        }
        if (a == KeyMap.Action.SCREENSHOT) {
            // スクリーンショットも確認ダイアログを出すため（2026-12-18 のユーザー指示）、
            // リセットと同じく離したときにだけ確認を出す。押した瞬間にダイアログが開くと
            // 押下表示（isPressed）が残ってしまうため。撮る処理そのものは takeScreenshot が従来どおり
            if (!down) confirmPanelScreenshot()
            return
        }
        if (a == KeyMap.Action.RECORD) {
            // 録画も確認ダイアログを出すため（同日指示）、離したときにだけ確認を出す。
            // 開始・停止のどちらの確認かは confirmPanelRecord が今の録画状態で決める
            if (!down) confirmPanelRecord()
            return
        }
        if (a == KeyMap.Action.REWIND && !config.bool("rewind", false)) {
            // 案内は、押した瞬間ではなく離したときに1回だけ出す。押した瞬間にダイアログを
            // 出すと、終了系と同じ仕組みで押下表示（isPressed）が残ってしまうため。
            // 印（panelRewindNotice）は「この押下で案内を出す」予約として DOWN で立て、
            // 離したときに消費する。オンのときはこの分岐自体に入らず、押し続けの巻き戻しは
            // 従来どおり runAction へそのまま渡る
            if (down && first) panelRewindNotice = true
            if (!down && panelRewindNotice) {
                panelRewindNotice = false
                showRewindOffNotice()
            }
            return // オフの間は巻き戻しをコアへ渡さない（オンのときは何も変えず runAction へ）
        }
        runAction(a, down, first)
    }

    /**
     * 巻き戻しがオンになっていないことと、オンにする場所の案内。
     * 出し方はこのラウンドの確認ポップアップと同じ（上の画面に PadDialog＋showDialog、
     * メニューと同じ止め方）。分類名・項目名は実物の文字列を差し込むので、
     * 設定画面の実際の名称と常に一致する
     */
    private fun showRewindOffNotice() {
        if (activeDialog?.isShowing == true) return // 別のダイアログが出ている間は重ねない
        menuOpen = true
        NativeLib.setPaused(true)
        ptSync()
        showDialog(PadDialog(this)
            .setTitle(R.string.pgm_rewind_title)
            .setMessage(getString(
                R.string.rewind_off_msg,
                getString(R.string.menu_game_settings),
                getString(R.string.pgm_cat_6302),
                getString(R.string.pgm_rewind_title),
            ))
            .setPositiveButton(android.R.string.ok, null))
    }

    /** このセッション（起動してから）のプレイ時間（ミリ秒）。確定分＋今走っている区間の分 */
    private fun sessionPlayMs(): Long {
        var ms = ptSessionMs
        if (ptSegStart != 0L) ms += android.os.SystemClock.elapsedRealtime() - ptSegStart
        return ms
    }

    private fun audioManager(): android.media.AudioManager =
        getSystemService(android.media.AudioManager::class.java)

    /** 今のパネルの構成（このゲーム専用の並びがあればそれ、無ければ共通）＋表示の設定一式 */
    private fun panelConfigNow(): PanelConfig {
        val g = config.global
        val ownItems = PanelItems.parse(store.panelItemsRaw(romName))
        val ownLong = store.panelLongRaw(romName)
        // 下画面コンパニオン：2画面端末で、このゲームで使えるコンパニオンがあるときだけ
        // 「コンパニオン」項目を出す。選択肢は、解決済みデータがある種類（GBA DS 型の
        // プロファイル／GBADuo 型のパック／PokeDaisy 型のデータ）と取り込んだ分だけ
        val saveKey = GameConfig.gamePrefsName(store, romName)
        val dual = DualScreen.hasSecondScreen(this)
        // 大きな ROM（32MB 超）では「コンパニオン」項目自体を出さない
        val bigRom = rom.length() > CompanionFiles.BIG_ROM_SIZE
        val companionChoices = if (dual && !bigRom) CompanionChoice.choices(this, saveKey) else emptyList()
        val companionChoice = if (dual && !bigRom) CompanionChoice.choice(this, saveKey) else ""
        return PanelConfig(
            items = ownItems ?: PanelItems.load(g),
            longPress = if (ownLong != null) PanelItems.parseLong(ownLong) else PanelItems.loadLong(g),
            cols = (g.getString("panelCols", "3")?.toIntOrNull() ?: 3).coerceIn(2, 4),
            btnScale = (g.getString("panelBtnSize", "100")?.toIntOrNull() ?: 100) / 100f,
            padMode = g.getString("panelMode", "panel") == "pad",
            dimMinutes = (g.getString("panelDim", "0")?.toIntOrNull() ?: 0).coerceAtLeast(0),
            pos = g.getString("panelPos", "top") ?: "top",
            companionChoices = companionChoices,
            companionChoice = companionChoice,
        )
    }

    /** パネルのステートページに出すスロット（名前・ロック・サムネイルは既存の記録からそのまま）。
     * 名前とロックは全スロット分を先に 1 回だけ読む（スロットごとに読み直すと、
     * 書き添えファイル 2 つをスロット数 × 2 回読み直すことになるため） */
    private fun panelSlots(): List<PanelSlot> {
        val names = store.stateNames(romName)
        val locks = store.stateLocks(romName)
        return (1..SLOTS).map { slot ->
            val stateFile = store.stateFile(romName, slot)
            val thumbFile = store.stateThumb(romName, slot)
            PanelSlot(
                slot = slot,
                exists = stateFile.exists(),
                name = names[slot],
                locked = slot in locks,
                modified = if (stateFile.exists()) stateFile.lastModified() else 0L,
                thumbPath = if (thumbFile.exists()) thumbFile.absolutePath else null,
            )
        }
    }

    /** パネルのチートページに出すチート（チート画面と同じファイルの並びのまま） */
    private fun panelCheats(): List<PanelCheat> =
        CheatFile.load(store.cheatFile(romName)).map { PanelCheat(it.name, it.enabled) }

    /**
     * パネルからのチートの切り替え。チート画面の個別切り替えと同じ保存の道
     * （CheatFile のフラグだけを変えて保存）を通り、すぐ効くよう読み込み直す。
     * ファイルを読み直してから番号で選ぶので、画面側の古い一覧で別の項目を変えることはない。
     */
    private fun panelToggleCheat(index: Int, on: Boolean) {
        if (!store.cheatsMaster(romName)) {
            // 全体がオフの間は切り替えない。パネル側は古い写しのページから呼ばれることが
            // あるため、そのまま黙って戻るとスイッチの見た目だけ切り替わって残る。
            // パネルに表示を実状態（全体オフの案内だけの形）へ合わせ直させる
            panelScreen?.refresh()
            return
        }
        val file = store.cheatFile(romName)
        val list = CheatFile.load(file)
        if (index !in list.indices) return
        if (list[index].enabled == on) return
        list[index].enabled = on
        CheatFile.save(file, list)
        NativeLib.loadCheats(store.cheatLoadPath(romName))
    }

    /** クイック設定の 1 行分（id・名前・今の値の表示） */
    private fun panelQuickSettings(): List<PanelQuickSetting> {
        val out = mutableListOf<PanelQuickSetting>()
        fun cycleText(resArray: Int, values: List<String>, cur: String): String {
            val entries = resources.getStringArray(resArray)
            val i = values.indexOf(cur)
            return if (i in entries.indices) entries[i] else cur
        }
        fun flipText(on: Boolean) = getString(if (on) R.string.panel_qs_on else R.string.panel_qs_off)
        out += PanelQuickSetting("fx", getString(R.string.pgm_screenEffect_title),
            cycleText(R.array.fx_entries, resources.getStringArray(R.array.fx_values).toList(), config.str("screenEffect", "0")))
        out += PanelQuickSetting("gamma", getString(R.string.pgm_gamma_title),
            cycleText(R.array.gamma_entries, resources.getStringArray(R.array.gamma_values).toList(), config.str("gamma", "100")))
        out += PanelQuickSetting("filter", getString(R.string.pgm_filter_title),
            cycleText(R.array.filter_entries, resources.getStringArray(R.array.filter_values).toList(), config.str("filter", "1")))
        out += PanelQuickSetting("ghost", getString(R.string.pg_ghosting_title),
            cycleText(R.array.ghost_entries, resources.getStringArray(R.array.ghost_values).toList(), config.str("ghosting", "0")))
        out += PanelQuickSetting("ff", getString(R.string.pg_turboSpeed_title),
            cycleText(R.array.ff_entries, resources.getStringArray(R.array.ff_values).toList(), config.int("turboSpeed", 99).toString()))
        out += PanelQuickSetting("cc", getString(R.string.pgm_colorCorrection_title), flipText(config.bool("colorCorrection", true)))
        out += PanelQuickSetting("blend", getString(R.string.pgm_frameBlend_title), flipText(config.bool("frameBlend", false)))
        out += PanelQuickSetting("shift", getString(R.string.pgm_pixelShift_title), flipText(config.bool("pixelShift", false)))
        out += PanelQuickSetting("indisp", getString(R.string.pgm_inputDisplay_title), flipText(config.bool("inputDisplay", false)))
        out += PanelQuickSetting("audio", getString(R.string.pg_audio_title), flipText(config.global.getBoolean("audio", true)))
        return out
    }

    /** クイック設定の行が押された：設定画面と同じ置き場所へ書き、設定の反映（applySettings）でその場で効かせる */
    private fun panelQuickSettingTap(id: String) {
        when (id) {
            "fx" -> qsCycleGame("screenEffect", R.array.fx_values)
            "gamma" -> qsCycleGame("gamma", R.array.gamma_values)
            "filter" -> qsCycleGame("filter", R.array.filter_values)
            "ghost" -> qsCycleGlobal("ghosting", R.array.ghost_values)
            "ff" -> {
                val values = resources.getStringArray(R.array.ff_values).toList()
                val cur = config.int("turboSpeed", 99).toString()
                val next = values[(values.indexOf(cur) + 1) % values.size]
                config.global.edit().putString("turboSpeed", next).apply()
            }
            "cc" -> qsFlipGame("colorCorrection", true)
            "blend" -> qsFlipGame("frameBlend", false)
            "shift" -> qsFlipGame("pixelShift", false)
            "indisp" -> qsFlipGame("inputDisplay", false)
            "audio" -> config.global.edit().putBoolean("audio", !config.global.getBoolean("audio", true)).apply()
        }
        applySettings()
    }

    /** ゲームごとの文字列の設定を、次の候補へ回す（設定画面の ListPreference と同じ置き場所） */
    private fun qsCycleGame(key: String, valuesRes: Int) {
        val values = resources.getStringArray(valuesRes).toList()
        val cur = config.str(key, values.firstOrNull() ?: "")
        val next = values[(values.indexOf(cur) + 1) % values.size]
        config.game.edit().putString(key, next).apply()
    }

    /** 共通の文字列の設定を、次の候補へ回す */
    private fun qsCycleGlobal(key: String, valuesRes: Int) {
        val values = resources.getStringArray(valuesRes).toList()
        val cur = config.str(key, values.firstOrNull() ?: "")
        val next = values[(values.indexOf(cur) + 1) % values.size]
        config.global.edit().putString(key, next).apply()
    }

    /** ゲームごとの入・切（"1"/"0" の文字列）を反転させる（設定画面の g_bool と同じ置き場所） */
    private fun qsFlipGame(key: String, def: Boolean) {
        val cur = config.bool(key, def)
        config.game.edit().putString(key, if (cur) "0" else "1").apply()
    }

    /**
     * 2 つ目の画面のタッチコントローラーを、メイン画面のタッチコントローラーと
     * まったく同じ受け口（同じ変数への合流・同じ特殊ボタンの扱い）につなぐ。
     * 入力の道は 1 本で、パネル側は「もう 1 つの GamepadView」なだけ。
     */
    private fun wirePanelPad(v: GamepadView) {
        panelPad = v
        // 門番（panelInputBlocked）が閉じている間は、パッドからの入力も受け付けない。
        // キー・連射・巻き戻しは「押していない」扱いにして pushKeys へ渡す
        v.onKeysChanged = { panelKeys = if (panelInputBlocked()) 0 else it; pushKeys() }
        v.onFastForward = { down -> if (down && !linked && !panelInputBlocked()) toggleFastForward() }
        v.onSpecialChanged = { k ->
            if (panelInputBlocked()) {
                panelRewind = false
                setRewind(mainPadRewind)
                panelTurbo = 0
            } else {
                panelRewind = k and GamepadView.KEY_REWIND != 0
                setRewind(mainPadRewind || panelRewind)
                panelTurbo = (if (k and GamepadView.KEY_TURBO_A != 0) NativeLib.KEY_A else 0) or
                    (if (k and GamepadView.KEY_TURBO_B != 0) NativeLib.KEY_B else 0)
            }
            pushKeys()
        }
        v.onMenu = { if (!panelInputBlocked()) showMenu(false) }
        v.onShellAction = { bits ->
            if (!panelInputBlocked()) {
                if (bits and Shell.KEY_FAST_TOGGLE != 0 && !linked) toggleFastForward()
                if (bits and Shell.KEY_QUICK_SAVE != 0) quickState(save = true)
                if (bits and Shell.KEY_QUICK_LOAD != 0) quickState(save = false)
            }
        }
        v.onLayoutChanged = { PadLayout.save(global, it) }
        v.onHideToggle = {
            if (!panelInputBlocked()) {
                // 下画面パッド自身の隠す・出す（メイン画面のパッドとは別の状態で持つ。
                // メイン画面側の受け口の写しだったため、押すと上の画面のパッドが切り替わっていた）
                panelPadManual = !v.collapsed
                updatePanelPadCollapsed()
            }
        }
        v.onSwap = { if (!panelInputBlocked()) swapPlayer() }
        applyPanelPadSettings(v)
        // 作り直されたパッドにも、手で選んだ隠す・出すを引き継ぐ
        updatePanelPadCollapsed()
    }

    /** 下画面パッドを手で隠したか（null = まだ触っていない＝出す）。メイン画面の padManual と同じ役割で、下画面側は別に持つ */
    private var panelPadManual: Boolean? = null

    /** 下画面パッドの隠す・出すを panelPad.collapsed へ書く（メイン画面の updatePadCollapsed の下画面版） */
    private fun updatePanelPadCollapsed() {
        val p = panelPad ?: return
        p.collapsed = panelPadManual ?: false
    }

    /** タッチコントローラーの見た目・効き目を、メイン画面側と同じ設定から入れる */
    private fun applyPanelPadSettings(v: GamepadView) {
        v.isGba = pad.isGba
        v.opacity = config.int("padOpacity", 140)
        v.skin = config.int("padStyle", 5)
        v.dpadMode = config.int("dpadMode", 0)
        v.touchPredict = config.bool("touchPredict", false)
        v.padScale = config.int("padSize", 100) / 100f
        v.layoutOverrides = PadLayout.load(global)
        v.showRewind = NativeLib.isRewindEnabled()
        v.showSwap = pad.showSwap
        v.haptics = config.bool("vibrate", true)
        v.hapticHook = pad.hapticHook
        // 機体の形をしたスキン（shellSkin）はメイン画面専用なので、パネル側には入れない
    }
    private var externalSurface: android.view.Surface? = null
    private var foldWatcher: FoldWatcher? = null
    private var foldY = 0

    /** 外部ディスプレイの画面ができた・なくなった */
    private fun onExternalSurface(s: android.view.Surface?) {
        val was = externalSurface
        externalSurface = s
        if (s != null) {
            NativeLib.setSurface(s)
            if (was == null) Toast.makeText(this, R.string.external_display_on, Toast.LENGTH_SHORT).show()
        } else {
            val main = surface.holder.surface
            NativeLib.setSurface(if (main != null && main.isValid) main else null)
        }
        relayout()
    }

    private fun enterPip() {
        val w = videoW.coerceAtLeast(1)
        val h = videoH.coerceAtLeast(1)
        val params = android.app.PictureInPictureParams.Builder()
            .setAspectRatio(android.util.Rational(w, h))
            .build()
        runCatching { enterPictureInPictureMode(params) }
    }

    override fun onUserLeaveHint() {
        super.onUserLeaveHint()
        // ホームに戻ったら自動で小さい画面に（設定でオンのとき）
        if (loaded && !menuOpen && config.bool("pipAuto", false) &&
            packageManager.hasSystemFeature(android.content.pm.PackageManager.FEATURE_PICTURE_IN_PICTURE)) enterPip()
    }

    override fun onPictureInPictureModeChanged(isInPictureInPictureMode: Boolean, newConfig: android.content.res.Configuration) {
        super.onPictureInPictureModeChanged(isInPictureInPictureMode, newConfig)
        if (isInPictureInPictureMode) {
            pad.releaseAll()
            pad.visibility = View.GONE
            eyeButton?.visibility = View.GONE
            stats.visibility = View.GONE
            playerLabel.visibility = View.GONE
        } else {
            updatePadCollapsed()
            stats.visibility = if (config.bool("showStats", false)) View.VISIBLE else View.GONE
            hideSystemBars()
        }
        relayout()
    }

    /** 定期的な処理：画面サイズの変化・連射・振動・統計 */
    private var tick = 0
    private var prevTick = 0
    private var tickStep = 1
    /** この回の間（前の回の次〜今回）に、n で割って k 余る回が入っていたか（間隔を変えても同じ頻度で動く） */
    private fun every(n: Int, k: Int): Boolean {
        for (t in prevTick + 1..tick) if (t % n == k) return true
        return false
    }
    // 第29弾：ゲーム中に毎回読む設定は、設定を反映するときに 1 回だけ読んでおく（毎回の読み出し・ゴミを減らす）
    private var tickAdaptive = true
    private var tickPrinter = false
    private var tickZoid = false
    private var turboNative = true
    private var sentTurbo = -1
    private fun cacheTickSettings() {
        turboNative = config.bool("turboNative", true)
        sentTurbo = -1
        tickAdaptive = true // 旧設定 tickerAdaptive は v1.11.0 で画面から外し、保存値も消去済み（常にオンだった）
        tickPrinter = config.game.getBoolean("printer", false)
        tickZoid = config.str("gbaGpioDevice", "0") == "3"
        asIntervalMin = config.int("autoStateInterval", 0)
    }

    private val ticker = object : Runnable {
        override fun run() {
            prevTick = tick
            // 速く動かす必要があるとき（連射・振動・マウス・カメラ・スクリプトの表示）だけ 16ms ごと。ほかは 48ms ごと（UI の仕事と GC を減らす）
            val fast = !tickAdaptive || (!turboNative && (touchTurbo or hwTurbo) != 0) || useRumble || mouseKeys != 0 ||
                cameraPicture != null || scriptOverlay.visibility == View.VISIBLE || !loaded
            tickStep = if (fast) 1 else 3
            tick += tickStep
            if (loaded) {
                // 連射（turboRate フレームで 1 往復）
                if (!turboNative && (touchTurbo or hwTurbo) != 0) {
                    turboPhase = (turboPhase + tickStep) % turboRate
                    pushKeys()
                }
                if (useRumble) updateRumble()
                if (every(30, 0) && hardware and NativeLib.HW_POCKETCAM != 0) checkCamera()
                if (every(60, 30) && netMode < 0) checkHang()
                if (every(60, 45)) checkQualityLoad()
                if (every(30, 0)) updateVideoSize()
                if (every(30, 0) && linked && netMode < 0) relayout()
                if (every(30, 0) && netMode >= 0) updateNetLabel()
                mouseDecay()
                cheevos?.pump(menuOpen || !lifecycle.currentState.isAtLeast(androidx.lifecycle.Lifecycle.State.RESUMED))
                if (every(30, 0) && stats.visibility == View.VISIBLE) updateStats()
                if (every(30, 15) && tickPrinter) checkPrinter()
                if (every(300, 100)) checkThermal()
                if (every(300, 210)) publishAudioDiag()
                if (every(300, 150)) checkThermalForecast()
                if (every(120, 60)) checkCpuHeadroom()
                if (every(30, 10)) checkSleeping()
                autoStateTick()
                writeBackTick()
                if (every(60, 40)) checkVolumeZero()
                if (every(60, 15)) retryPendingBtNotices()
                // パックの書き込み許可の合わせ直しはコンパニオン表示の定期処理だけに頼らない
                // （表示を閉じたまま許可を取り消しても、frame() の書き込みが止まるように）
                if (every(60, 55)) companionPack?.let { refreshPackGameWrite(it) }
                if (every(30, 25)) reportGcCount()
                if (every(10, 3) && tickZoid) showZoidAction()
                if (every(60, 20)) checkSaveTypeChange()
                if (every(1800, 200)) checkBattery()
                if (every(10, 5) && cameraPicture != null) feedCameraPicture()
                if (every(15, 7) && scriptOverlay.visibility == View.VISIBLE) {
                    val text = NativeLib.getScriptOutput(true).trimEnd()
                    if (scriptOverlay.text.toString() != text) scriptOverlay.text = text
                }
            }
            handler.postDelayed(this, 16L * tickStep)
        }
    }

    // 統計を受け取る配列（毎回作らない：ガベージコレクションで音や絵が止まらないように）
    private val statsBuf = IntArray(6)

    @Volatile private var diagPublishing = false

    /**
     * 音の診断（共通設定「音の診断を記録する」がオンの間）：ネイティブが記録フォルダに書いている
     *   下書き (ログフォルダーの diag/audio_diag.txt) を、ファイルアプリで見られる Download/mGBA/audio_diag.txt へ写す。
     *   Android/data はファイルアプリから触れない端末があるため。下書きは行ごとに保存済みなので、
     *   ここでは数秒ごとに全体を写すだけでよい（止めるときも最後の状態が残る）
     */
    private fun publishAudioDiag() {
        if (diagPublishing || !global.getBoolean("audioDiagLog", false)) return
        diagPublishing = true
        val app = applicationContext
        Thread {
            try {
                val src = File(CrashLog.reportDir(app), "audio_diag.txt")
                if (src.exists()) src.readText().takeIf { it.isNotEmpty() }?.let { MediaSaver.publishText(app, "audio_diag.txt", it) }
            } catch (e: Exception) {
                // 写せなくても遊びは止めない（次の周期にまた試す）
            } finally {
                diagPublishing = false
            }
        }.apply { isDaemon = true }.start()
    }

    private fun updateStats() {
        val s = statsBuf.also { NativeLib.getStatsInto(it) }
        stats.text = getString(R.string.stats_format, s[0] / 10f, s[1] / 1000f, s[2], s[3], s[4], s[5]) +
            getString(R.string.stats_input, NativeLib.getInputLatency() / 10f) +
            getString(R.string.stats_lag, NativeLib.getLagFrames()) +
            NativeLib.getAutoRunAhead().let { if (it == -1) getString(R.string.stats_auto_ra_measuring) else if (it >= 0) getString(R.string.stats_auto_ra, it) else "" } +
            NativeLib.getAutoFrameDelay().let { if (it >= 0) getString(R.string.stats_auto_fd, it) else "" } +
            underrunCauseText() + audioStateText() +
            (if (recorder != null) getString(R.string.stats_recording) else "")
    }

    /** スーパーゲームボーイの枠などで画面サイズが変わったら並べ直す */
    private fun updateVideoSize() {
        val w = NativeLib.getVideoWidth()
        val h = NativeLib.getVideoHeight()
        if (w > 0 && h > 0 && (w != videoW || h != videoH)) {
            videoW = w
            videoH = h
            relayout()
        } else if (surface.layoutParams.width <= 1) {
            relayout()
        }
    }

    private fun relayout() {
        val root = surface.parent as? View ?: return
        val aw = root.width
        val ah = root.height
        if (aw == 0 || ah == 0) return
        if (surface2 != null) {
            relayoutLinked(aw, ah)
            return
        }
        if (externalSurface != null && !isInPictureInPictureMode) {
            // 外部ディスプレイに映しているときは、スマホの画面はボタンだけ
            pad.foldY = 0f
            pad.screenRect = RectF()
            return
        }
        val folded = foldY > 0 && !isInPictureInPictureMode
        val portrait = ah > aw || folded
        // 本体の枠：枠の画面の中に、ゲームの縦横比を保って入れる
        if (!folded && !isInPictureInPictureMode) pad.shellScreen(aw.toFloat(), ah.toFloat(), ah > aw)?.let { box ->
            val sc = min(box.width() / videoW, box.height() / videoH)
            val sw = (videoW * sc).toInt().coerceAtLeast(1)
            val sh = (videoH * sc).toInt().coerceAtLeast(1)
            val left = (box.centerX() - sw / 2f).toInt()
            val top = (box.centerY() - sh / 2f).toInt()
            pad.foldY = 0f
            val lp = surface.layoutParams as FrameLayout.LayoutParams
            if (lp.width != sw || lp.height != sh || lp.leftMargin != left || lp.topMargin != top) {
                lp.width = sw; lp.height = sh; lp.leftMargin = left; lp.topMargin = top
                surface.layoutParams = lp
            }
            pad.screenRect = RectF(left.toFloat(), top.toFloat(), (left + sw).toFloat(), (top + sh).toFloat())
            return
        }
        // 自分で選んだ枠：枠を画面の大きさとして並べ、枠の穴にゲームの画面を縦横比を保って入れる
        val cb = if (pad.shellActive || isInPictureInPictureMode) null else customBorder
        if (cb != null) {
            val bw = cb.bitmap.width.toFloat()
            val bh = cb.bitmap.height.toFloat()
            val areaB = if (folded) foldY.toFloat() else ah.toFloat()
            var bs = if (portrait) aw / bw else min(aw / bw, ah / bh)
            if (folded) bs = min(bs, areaB / bh) else if (portrait) bs = min(bs, ah * 0.55f / bh)
            val fw = (bw * bs).toInt().coerceAtLeast(1)
            val fh = (bh * bs).toInt().coerceAtLeast(1)
            val fl = (aw - fw) / 2
            val ft = if (folded) ((areaB - fh) / 2).toInt() else if (portrait) 0 else (ah - fh) / 2
            val blp = borderView.layoutParams as FrameLayout.LayoutParams
            if (blp.width != fw || blp.height != fh || blp.leftMargin != fl || blp.topMargin != ft) {
                blp.width = fw; blp.height = fh; blp.leftMargin = fl; blp.topMargin = ft
                borderView.layoutParams = blp
            }
            borderView.visibility = View.VISIBLE
            val hl = fl + cb.hole.left * fw
            val ht = ft + cb.hole.top * fh
            val hw = cb.hole.width() * fw
            val hh = cb.hole.height() * fh
            val sc = min(hw / videoW, hh / videoH)
            val sw = (videoW * sc).toInt().coerceAtLeast(1)
            val sh = (videoH * sc).toInt().coerceAtLeast(1)
            val left = (hl + (hw - sw) / 2f).toInt()
            val top = (ht + (hh - sh) / 2f).toInt()
            pad.foldY = if (folded) foldY.toFloat() else 0f
            val lp = surface.layoutParams as FrameLayout.LayoutParams
            if (lp.width != sw || lp.height != sh || lp.leftMargin != left || lp.topMargin != top) {
                lp.width = sw; lp.height = sh; lp.leftMargin = left; lp.topMargin = top
                surface.layoutParams = lp
            }
            pad.screenRect = RectF(fl.toFloat(), ft.toFloat(), (fl + fw).toFloat(), (ft + fh).toFloat())
            return
        }
        borderView.visibility = View.GONE
        val integer = config.bool("integerScale", false)
        val areaH = if (folded) foldY else ah
        var scale = if (portrait) aw.toFloat() / videoW else min(aw.toFloat() / videoW, ah.toFloat() / videoH)
        if (folded) scale = min(scale, areaH.toFloat() / videoH)
        else if (portrait && !isInPictureInPictureMode) scale = min(scale, ah * 0.55f / videoH)
        else if (isInPictureInPictureMode) scale = min(aw.toFloat() / videoW, ah.toFloat() / videoH)
        if (integer && scale >= 1f) scale = kotlin.math.floor(scale)
        val sw = (videoW * scale).toInt()
        val sh = (videoH * scale).toInt()
        val left = (aw - sw) / 2
        val top = if (folded) (areaH - sh) / 2 else if (portrait && !isInPictureInPictureMode) 0 else (ah - sh) / 2
        pad.foldY = if (folded) foldY.toFloat() else 0f
        val lp = surface.layoutParams as FrameLayout.LayoutParams
        if (lp.width != sw || lp.height != sh || lp.leftMargin != left || lp.topMargin != top) {
            lp.width = sw
            lp.height = sh
            lp.leftMargin = left
            lp.topMargin = top
            surface.layoutParams = lp
        }
        pad.screenRect = RectF(left.toFloat(), top.toFloat(), (left + sw).toFloat(), (top + sh).toFloat())
    }

    /** 通信ケーブル：2 人は左右に、3〜4 人は 2×2 に並べる */
    private fun relayoutLinked(aw: Int, ah: Int) {
        if (linkCount > 2) {
            relayoutGrid(aw, ah)
            return
        }
        val portrait = ah > aw
        val size2 = NativeLib.getVideoSize2()
        val w2 = (size2 ushr 16).takeIf { it > 0 } ?: videoW
        val h2 = (size2 and 0xFFFF).takeIf { it > 0 } ?: videoH
        val halfW = aw / 2
        val maxH = if (portrait) (ah * 0.5f).toInt() else ah
        fun fit(w: Int, h: Int): Float {
            var sc = min(halfW.toFloat() / w, maxH.toFloat() / h)
            if (config.bool("integerScale", false) && sc >= 1f) sc = kotlin.math.floor(sc)
            return sc
        }
        val s1 = fit(videoW, videoH)
        val s2 = fit(w2, h2)
        val sw1 = (videoW * s1).toInt()
        val sh1 = (videoH * s1).toInt()
        val sw2 = (w2 * s2).toInt()
        val sh2 = (h2 * s2).toInt()
        val top1 = if (portrait) 0 else (ah - sh1) / 2
        val top2 = if (portrait) 0 else (ah - sh2) / 2
        place(surface, (halfW - sw1) / 2, top1, sw1, sh1)
        surface2?.let { place(it, halfW + (halfW - sw2) / 2, top2, sw2, sh2) }
        pad.screenRect = RectF(0f, minOf(top1, top2).toFloat(), aw.toFloat(), maxOf(top1 + sh1, top2 + sh2).toFloat())
    }

    private fun relayoutGrid(aw: Int, ah: Int) {
        val portrait = ah > aw
        val cellW = aw / 2
        val cellH = if (portrait) (ah * 0.6f / 2).toInt() else ah / 2
        val views = listOf(surface) + linkSurfaces.take(linkCount - 1)
        var bottom = 0
        views.forEachIndexed { i, v ->
            val size = if (i == 0) (videoW shl 16) or videoH else NativeLib.getVideoSizeN(i)
            val w = (size ushr 16).takeIf { it > 0 } ?: videoW
            val h = (size and 0xFFFF).takeIf { it > 0 } ?: videoH
            var sc = min(cellW.toFloat() / w, cellH.toFloat() / h)
            if (config.bool("integerScale", false) && sc >= 1f) sc = kotlin.math.floor(sc)
            val sw = (w * sc).toInt()
            val sh = (h * sc).toInt()
            val left = (i % 2) * cellW + (cellW - sw) / 2
            val top = (i / 2) * cellH + (cellH - sh) / 2
            place(v, left, top, sw, sh)
            bottom = maxOf(bottom, top + sh)
        }
        pad.screenRect = RectF(0f, 0f, aw.toFloat(), bottom.toFloat())
    }

    private fun place(v: View, left: Int, top: Int, w: Int, h: Int) {
        val lp = v.layoutParams as FrameLayout.LayoutParams
        if (lp.width != w || lp.height != h || lp.leftMargin != left || lp.topMargin != top) {
            lp.width = w
            lp.height = h
            lp.leftMargin = left
            lp.topMargin = top
            v.layoutParams = lp
        }
    }

    private fun swapPlayer() {
        activePlayer = (activePlayer + 1) % linkCount.coerceAtLeast(2)
        // 切り替えた瞬間に押しっぱなしにならないよう、全員のキーを離す
        NativeLib.setKeys(0)
        for (p in 1 until linkCount.coerceAtLeast(2)) NativeLib.setKeysN(p, 0)
        hwKeys = 0
        axisKeys = 0
        updatePlayerLabel()
        pushKeys()
    }

    private fun updateNetLabel() {
        val plan = netPlan
        playerLabel.visibility = View.VISIBLE
        if (plan?.method == NetMethod.ROLLBACK) {
            val r = NativeLib.getRollbackStats() ?: return
            trackRematch(r[0] == 2)
            superviseReconnect(r[0] == 2)
            playerLabel.text = when (r[0]) {
                2 -> when {
                    r.size > 9 && r[9] == 0 -> getString(R.string.rb_watching)
                    r.size > 10 && r[10] > 2 -> getString(R.string.rb_playing_n, r[10], r[9], r[2] / 1000.0, r[8], r[3], r[5])
                    else -> getString(R.string.rb_playing, r[2] / 1000.0, r[8], r[3], r[5])
                }
                1 -> if (netMode == 0) getString(R.string.rb_waiting_host_n, NetUtil.localIp(plan.ipv6) ?: "?", plan.port, r.getOrElse(11) { 0 }, plan.rbPlayers - 1)
                     else getString(R.string.rb_waiting_join, plan.host)
                else -> getString(R.string.net_unsupported)
            }
            reconnectLabelOverride()
            return
        }
        val st = NativeLib.getNetStatus()
        trackRematch((st and 0xFF) == 2)
        superviseReconnect((st and 0xFF) == 2)
        // フレンド経由で入った部屋で実際につながったら、そのフレンドに「今日対戦した」と記録する（セッションで 1 回だけ）。
        // 部屋を作った側（role = 0）は来た相手を特定できないため記録しない。手動で同じ部屋番号に入った場合は
        // friendCode が付いていない（0）ため記録されない。
        if (!friendStampDone && plan != null && plan.friendCode > 0 && plan.role == 1 && (st and 0xFF) == 2) {
            friendStampDone = true
            Friends.markPlayed(this, plan.friendCode)
        }
        val detail = NativeLib.getNetDetail()
        // 今のつなぎ方（自動のときは、決まったほう）
        val actual = when (detail?.getOrNull(1)) { 1 -> NetMethod.UDP; 2 -> NetMethod.RELAY; 4 -> NetMethod.PUNCH; 0 -> NetMethod.TCP; else -> plan?.method }
        val method = getString(when (if (plan?.method == NetMethod.WIFI_DIRECT || plan?.method == NetMethod.BLUETOOTH) plan.method else actual) {
            NetMethod.UDP -> R.string.net_short_udp
            NetMethod.RELAY -> R.string.net_short_relay
            NetMethod.PUNCH -> R.string.net_short_punch
            NetMethod.AUTO -> R.string.net_short_auto
            NetMethod.WIFI_DIRECT -> R.string.net_short_wifidirect
            NetMethod.BLUETOOTH -> R.string.net_short_bt
            else -> R.string.net_short_tcp
        })
        val port = plan?.port ?: NET_PORT
        val ping = detail?.getOrNull(0)?.takeIf { it > 0 }?.let { getString(R.string.net_ping, it / 1000.0) } ?: ""
        playerLabel.text = when (st and 0xFF) {
            2 -> getString(R.string.net_connected2, method, NativeLib.getNetPlayerId() + 1, (st ushr 8) and 0xFF, st ushr 16) + ping
            1 -> when {
                plan != null && NetMethod.needsRelay(plan.method) -> getString(R.string.net_waiting_relay, method, plan.room)
                netMode == 0 && (plan == null || NetMethod.needsIp(plan.method)) ->
                    getString(R.string.net_waiting_host, NetUtil.localIp(plan?.ipv6 == true) ?: "?", port)
                netMode == 0 -> getString(R.string.net_waiting_host2, method)
                else -> getString(R.string.net_waiting_join, plan?.host?.ifEmpty { method } ?: method)
            }
            else -> getString(R.string.net_unsupported)
        }
        reconnectLabelOverride()
    }

    /** 自動再接続の試行中は、相手待ちの表示の代わりに試行の進み方を出す */
    private fun reconnectLabelOverride() {
        val m = reconnectMachine ?: return
        if (m.state == ReconnectMachine.State.ATTEMPTING) {
            playerLabel.text = getString(R.string.reconnect_trying, m.attempt, m.maxAttempts)
        }
    }

    /**
     * 通信プレイの「もう一度」の判定と提案（updateNetLabel のたびに呼ばれる）。
     * 出すのは「一度つながったセッションが終わった」ときだけ（RematchTracker が判定）。
     * 実際の動きは、まず自動再接続（startReconnect）を試し、失敗・中止のときに
     * 今までの提案（offerRematch）へ戻る形になっている。
     * つぎのときは出さない：
     *   - 一度もつながらなかった（入るのに失敗した・ずっと相手待ちだった）
     *   - Wi-Fi Direct・Wi-Fi Aware：接続の準備は通信プレイの画面側で行い、閉じるときに
     *     グループも解くため、この画面から同じ設定で起動し直してもつながらない
     *   - 終了の途中（別の起動し直しが控えているときを含む）
     * メニューやほかのダイアログが開いている間と、画面が表に出ていない間は保留にし、
     * 条件が整った次の読み取りで出す。提案は 1 セッションに 1 回だけ。
     */
    private fun trackRematch(connected: Boolean) {
        if (rematchTracker.feed(connected)) rematchPending = true
        if (!rematchPending) return
        val plan = netPlan
        if (plan == null || plan.method == NetMethod.WIFI_DIRECT || plan.method == NetMethod.WIFI_AWARE) {
            rematchPending = false
            return
        }
        if (isFinishing || relaunchIntent != null || menuOpen || activeDialog != null) return // 整うまで保留
        if (!lifecycle.currentState.isAtLeast(androidx.lifecycle.Lifecycle.State.RESUMED)) return
        rematchPending = false
        startReconnect()
    }

    /**
     * 自動再接続を始める（切れたことが分かった最初の画面）。
     * まず自動でつなぎ直しを試し（最大 ReconnectMachine.MAX_ATTEMPTS 回・短い待ち時間つき）、
     * 全部失敗するかユーザーがやめたら、今までの「もう一度」の提案（offerRematch）へ戻る。
     * すでに試行中の画面（起動し直されて見張っている最中）は、ここでは何もしない
     * （その画面の切断は、その画面自身の RematchTracker が新しい一続きとして拾う）。
     */
    private fun startReconnect() {
        if (netPlan == null) return
        if (reconnectMachine != null) return
        val m = ReconnectMachine()
        if (!m.onDrop()) return
        reconnectMachine = m
        reconnectBackoffPending = true
        showReconnectCountdownIfReady()
    }

    /**
     * 自動再接続の見張り（updateNetLabel のたびに、つながっているかの観測と一緒に呼ばれる）。
     * 試行中の画面：つながれば知らせて終わり。制限時間を過ぎたら次の試行のカウントダウンへ。
     * 最後の試行まで失敗したら、今までの「もう一度」の提案へ戻る。
     */
    private fun superviseReconnect(connected: Boolean) {
        // ほかのダイアログに割り込まないよう保留した「もう一度」の提案は、その
        // ダイアログが閉じたあとの観測で出し直す（trackRematch の保留と同じ考え方）。
        // 画面が表に出ていない間（裏再生中・PiP 中）も出さずに保留のままにし、
        // 前面に戻ったあとの観測で出す（裏で出すと見えないダイアログでゲームが止まる）
        if (rematchOfferPending && !isFinishing && relaunchIntent == null && !menuOpen && activeDialog == null &&
            lifecycle.currentState.isAtLeast(androidx.lifecycle.Lifecycle.State.RESUMED)) {
            rematchOfferPending = false
            offerRematch()
        }
        val m = reconnectMachine ?: return
        when (m.state) {
            ReconnectMachine.State.ATTEMPTING -> {
                when (m.onPoll(connected, android.os.SystemClock.uptimeMillis())) {
                    ReconnectMachine.Action.SUCCEEDED -> {
                        reconnectMachine = null
                        Toast.makeText(this, R.string.reconnect_done, Toast.LENGTH_SHORT).show()
                    }
                    ReconnectMachine.Action.GIVE_UP -> {
                        reconnectMachine = null
                        // 割り込み型のお知らせの作法（カウントダウンと同じ）：別の
                        // ダイアログ（メニュー等）が出ている間と、画面が表に出ていない
                        // 間（裏再生中・PiP 中）は出さない。offerRematch が
                        // activeDialog を差し替えてしまうと、そのダイアログを閉じたときに
                        // closeMenu が呼ばれず、メニューが残ったままゲームが再開してしまう。
                        // 裏で出すと、見えないダイアログのためにゲームが止まってしまう。
                        // 保留にし、上の出し直しで出す（「やめる」経由の cancelReconnect は
                        // カウントダウンの閉じ処理との並びで安全なため、歯止めはここだけに置く）
                        if (isFinishing || relaunchIntent != null || menuOpen || activeDialog != null ||
                            !lifecycle.currentState.isAtLeast(androidx.lifecycle.Lifecycle.State.RESUMED)) {
                            rematchOfferPending = true
                        } else {
                            offerRematch()
                        }
                    }
                    else -> if (m.state == ReconnectMachine.State.BACKOFF) {
                        reconnectBackoffPending = true
                        showReconnectCountdownIfReady()
                    }
                }
            }
            ReconnectMachine.State.BACKOFF -> showReconnectCountdownIfReady()
            else -> Unit
        }
    }

    /**
     * 次の試行までのカウントダウンを出す。出せない条件（メニューが開いている・ほかの
     * ダイアログが出ている・画面が表に出ていない）の間は保留にし、次の観測で出し直す
     * （trackRematch の保留と同じ考え方）。「やめる」で止めると、今までの提案へ戻る。
     */
    private fun showReconnectCountdownIfReady() {
        if (!reconnectBackoffPending) return
        val m = reconnectMachine ?: return
        if (m.state != ReconnectMachine.State.BACKOFF) {
            reconnectBackoffPending = false
            return
        }
        if (reconnectDialog != null) return
        if (isFinishing || relaunchIntent != null || menuOpen || activeDialog != null) return
        if (!lifecycle.currentState.isAtLeast(androidx.lifecycle.Lifecycle.State.RESUMED)) return
        reconnectBackoffPending = false
        menuOpen = true
        NativeLib.setPaused(true)
        ptSync()
        val d = resources.displayMetrics.density
        val msg = TextView(this).apply { setPadding((20 * d).toInt(), (8 * d).toInt(), (20 * d).toInt(), 0) }
        val dialog = showDialog(PadDialog(this)
            .setTitle(R.string.reconnect_title)
            .setView(msg)
            .setNegativeButton(R.string.reconnect_stop) { _, _ -> cancelReconnect() }
            .setCancelable(false))
        reconnectDialog = dialog
        val totalMs = m.backoffMs()
        val startAt = android.os.SystemClock.uptimeMillis()
        fun render() {
            val remain = totalMs - (android.os.SystemClock.uptimeMillis() - startAt)
            msg.text = getString(R.string.reconnect_msg, m.attempt, m.maxAttempts, ((remain + 999) / 1000).coerceAtLeast(0))
        }
        render()
        val tick = object : Runnable {
            override fun run() {
                if (reconnectDialog !== dialog) return // 片付け済み（やめた・画面が閉じた）
                val remain = totalMs - (android.os.SystemClock.uptimeMillis() - startAt)
                if (remain <= 0) {
                    fireReconnectAttempt()
                    return
                }
                render()
                reconnectHandler.postDelayed(this, 200)
            }
        }
        reconnectTick = tick
        reconnectHandler.postDelayed(tick, 200)
    }

    /** カウントダウンの時計を止める（ダイアログ自体の片付けは呼び出し側） */
    private fun stopReconnectTick() {
        reconnectTick?.let { reconnectHandler.removeCallbacks(it) }
        reconnectTick = null
    }

    /** 「やめる」：自動再接続を止めて、今までの「もう一度」の提案へ戻る */
    private fun cancelReconnect() {
        val m = reconnectMachine ?: return
        m.onCancel()
        reconnectMachine = null
        reconnectBackoffPending = false
        stopReconnectTick()
        reconnectDialog = null
        // このダイアログはボタンのあと自動で閉じる。閉じる処理（showDialog の
        // OnDismissListener）は、新しく出す提案のダイアログが activeDialog に
        // なっているため、そちらを閉じたとは扱わない（offerRematch と同じ並び）
        offerRematch()
    }

    /** カウントダウンが終わった：同じ設定で起動し直し、この試行を引き継がせる */
    private fun fireReconnectAttempt() {
        val m = reconnectMachine ?: return
        stopReconnectTick()
        val dialog = reconnectDialog
        reconnectDialog = null
        if (m.onBackoffElapsed(android.os.SystemClock.uptimeMillis()) != ReconnectMachine.Action.START_ATTEMPT) return
        dialog?.dismiss()
        rematchNetplay(m.attempt)
    }

    /** 「もう一度対戦しますか」を聞く（askLoadResumeState と同じ出し方：閉じたら closeMenu が再開する） */
    private fun offerRematch() {
        if (netPlan == null) return
        menuOpen = true
        NativeLib.setPaused(true)
        ptSync()
        showDialog(PadDialog(this)
            .setTitle(R.string.rematch_title)
            .setMessage(R.string.rematch_msg)
            .setPositiveButton(R.string.rematch_again) { _, _ -> rematchNetplay() }
            .setNegativeButton(R.string.rematch_end, null))
    }

    /**
     * 「もう一度」：今のセッションと全く同じ設定で起動し直す。
     * 起動時の Intent をそのまま使うので、NetPlan.from が読む中身（ゲーム・方式・部屋・
     * 作る側／入る側・そのほかの細かい設定）は今のセッションと一致する。
     * 一度きりの起動用の引き継ぎ（設定を変えた印・別コアで作ったステートの読み込み・
     * ハング時の再試行）だけは外し、まっさらな起動として始める。
     * つながり直せなければ通常の「相手を待っています」の表示になり、提案が繰り返し出ることはない。
     */
    private fun rematchNetplay(autoAttempt: Int = 0) {
        val next = Intent(intent).setClass(this, EmulatorActivity::class.java)
        next.removeExtra(EXTRA_FRESH_SETTINGS)
        next.removeExtra(EXTRA_LOAD_STATE)
        next.removeExtra(EXTRA_RETRY_STEP)
        next.removeExtra(EXTRA_RETRY_KEYS)
        next.removeExtra(EXTRA_RETRY_VALS)
        // 自動再接続の試行として起動し直すときだけ、試行の回数を引き継ぐ。
        // 手動の「もう一度」では外す（引き継いだ回数で見張りが始まらないように）
        if (autoAttempt > 0) next.putExtra(EXTRA_RECONNECT_ATTEMPT, autoAttempt) else next.removeExtra(EXTRA_RECONNECT_ATTEMPT)
        relaunchAfterClose(next, null)
    }

    private fun updatePlayerLabel() {
        playerLabel.visibility = View.VISIBLE
        playerLabel.text = getString(R.string.link_active_player, activePlayer + 1)
    }

    // ---------- センサー・振動 ----------

    /**
     * センサーの登録周期（µs）。傾き・ジャイロとも 20000 を明示する
     * （Imagine の Sensor.cc が全種別で ASensorEventQueue_setEventRate へ渡す値。報告書 §6.1）
     */
    private fun sensorPeriodUs(): Int = 20000

    /** センサーの登録だけを行う（startSensors と、設定の読み直し時の登録し直しで共用） */
    private fun registerSensors() {
        val sm = sensorManager ?: return
        if (hardware and NativeLib.HW_TILT != 0) {
            sm.getDefaultSensor(Sensor.TYPE_ACCELEROMETER)?.let { sm.registerListener(this, it, sensorPeriodUs()) }
        } else if (hardware and NativeLib.HW_GYRO != 0) {
            // 回転だけのゲームでも、センサー診断の記録（生の加速度の控え）に加速度を使う
            sm.getDefaultSensor(Sensor.TYPE_ACCELEROMETER)?.let { sm.registerListener(this, it, sensorPeriodUs()) }
        }
        if (hardware and NativeLib.HW_GYRO != 0) {
            sm.getDefaultSensor(Sensor.TYPE_GYROSCOPE)?.let { sm.registerListener(this, it, sensorPeriodUs()) }
        }
        if (hardware and NativeLib.HW_LIGHT_SENSOR != 0 && lightAuto) {
            val light = sm.getDefaultSensor(Sensor.TYPE_LIGHT)
            if (light != null) sm.registerListener(this, light, SensorManager.SENSOR_DELAY_NORMAL)
            else if (config.bool("solarCamera", true)) startSolarCamera() // 第29弾：光センサーがない端末はカメラの明るさで
        }
    }

    private fun startSensors() {
        val sm = getSystemService(SensorManager::class.java) ?: return
        sensorManager = sm
        // センサー診断の控えは、前セッションの値が混ざらないよう空から始める
        diagLastAccel = null
        diagLastGyro = null
        diagLastTickMs = 0L
        // 傾きのモデルは、読み込むたびに参照実装の初期値へ戻し、初期値をコアへも渡す
        // （GBA 傾き 0x392 / 0x3A0、ジャイロ offset 0 = 中心 0x6C0。
        //  カービィの入力は初期値 0 のままで、素の消費では中心 0x81D0 になる）
        gbaTilt.reset()
        // カービィのセッション中心はここでは捨てない。startSensors は onResume の
        // たびに呼ばれるため、捨てるとセッションの途中で中心が取り直しになり、
        // 遊び姿勢でない瞬間に固定され得る。取り直しは読み込みと差し替えの
        // ときだけ（kirbyCentre の宣言の注記）
        NativeLib.setGbaTiltSensor(gbaTilt.sensorX, gbaTilt.sensorY)
        NativeLib.setGyroOffset(0)
        // 傾き・回転で遊ぶゲームは、遊び始めたときの向きに画面を固定する（セッション中は最初の一回だけ記録）
        if (hardware and (NativeLib.HW_GYRO or NativeLib.HW_TILT) != 0 && sensorLockOrientation < 0) {
            sensorLockOrientation = currentFixedOrientation()
            requestedOrientation = sensorLockOrientation
        }
        registerSensors()
        sensorsOn = true
        useRumble = hardware and NativeLib.HW_RUMBLE != 0 || config.game.getBoolean("gbPlayer", false)
        if (useRumble && vibrator == null) {
            vibrator = if (Build.VERSION.SDK_INT >= 31) getSystemService(VibratorManager::class.java)?.defaultVibrator
            else @Suppress("DEPRECATION") getSystemService(Vibrator::class.java)
        }
        // センサー診断：センサーで遊ぶゲームでは、開始時点の向きの関係を1行だけ記録する
        if (hardware and (NativeLib.HW_TILT or NativeLib.HW_GYRO) != 0) logSensorDiag("start")
    }

    private fun stopSensors() {
        sensorsOn = false
        sensorManager?.unregisterListener(this)
        stopSolarCamera()
    }

    // ---------- 第29弾：光センサーがない端末では、カメラの明るさを太陽センサーの代わりに ----------
    private var solarCameraOn = false
    private var solarAsked = false
    private var solarSession = 0 // 止めたあとに開始途中の完了が来ても、つながないための世代
    private val solarPermission = registerForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        if (granted) startSolarCamera()
    }
    private fun startSolarCamera() {
        if (solarCameraOn || cameraBound) return
        if (androidx.core.content.ContextCompat.checkSelfPermission(this, android.Manifest.permission.CAMERA) != android.content.pm.PackageManager.PERMISSION_GRANTED) {
            if (!solarAsked) {
                solarAsked = true
                Toast.makeText(this, R.string.solar_camera_ask, Toast.LENGTH_LONG).show()
                solarPermission.launch(android.Manifest.permission.CAMERA)
            }
            return
        }
        val session = solarSession
        val future = androidx.camera.lifecycle.ProcessCameraProvider.getInstance(this)
        future.addListener({
            if (session != solarSession) return@addListener // 開始途中で止められた（差し替え・離脱）→ 完了を捨てる
            val provider = runCatching { future.get() }.getOrNull() ?: return@addListener
            @Suppress("DEPRECATION")
            val analysis = androidx.camera.core.ImageAnalysis.Builder()
                .setTargetResolution(android.util.Size(160, 120))
                .setBackpressureStrategy(androidx.camera.core.ImageAnalysis.STRATEGY_KEEP_ONLY_LATEST)
                .build()
            var lastAt = 0L
            analysis.setAnalyzer(cameraExecutor) { image ->
                try {
                    val now = android.os.SystemClock.uptimeMillis()
                    if (now - lastAt >= 250) {
                        lastAt = now
                        // 明るさ（Y）の平均を 8 画素おきに測る
                        val plane = image.planes[0]
                        val buf = plane.buffer
                        var sum = 0L
                        var n = 0
                        var y = 0
                        while (y < image.height) {
                            var x = 0
                            while (x < image.width) {
                                val i = y * plane.rowStride + x * plane.pixelStride
                                if (i < buf.limit()) { sum += (buf.get(i).toInt() and 0xFF); n++ }
                                x += 8
                            }
                            y += 8
                        }
                        if (n > 0) {
                            // カメラは明るさを自動で合わせるので、明るいほど強めに伸ばす（屋外の日なた ≒ 240）
                            val avg = sum.toFloat() / n / 255f
                            NativeLib.setLight((Math.pow(avg.toDouble(), 0.6) * 255).toInt().coerceIn(0, 255))
                        }
                    }
                } finally {
                    image.close()
                }
            }
            // 背面カメラが無い端末では前面で代用する（使えるカメラが無ければ静かに諦める）
            val selector = usableCameraSelector(provider, false) ?: return@addListener
            runCatching {
                provider.bindToLifecycle(this, selector, analysis)
                solarCameraOn = true
                solarAnalysis = analysis
            }
        }, androidx.core.content.ContextCompat.getMainExecutor(this))
    }
    private var solarAnalysis: androidx.camera.core.ImageAnalysis? = null
    private fun stopSolarCamera() {
        solarSession++ // 開始途中だった完了は捨てる
        val a = solarAnalysis ?: return
        runCatching { androidx.camera.lifecycle.ProcessCameraProvider.getInstance(this).get().unbind(a) }
        solarAnalysis = null
        solarCameraOn = false
    }

    // ジャイロの感度（共通設定 gyroSensitivity の相対倍率。applySettings で読み直す）
    private var gyroSensitivity = 1f

    // GBA 傾きのモデル（GBE+ の移植。SensorMapping の GbaTilt）。
    // 状態はここに保持し、センサーイベントのたびに進めて、作った値をコアへ渡す。
    // カービィは状態を持たない前端の尺度（kirbyCounts）で足りる（消費はコア素の mbc.c）。
    // 中心の取得・学習・保存は、どの参照実装にも無いため置かない
    // （カービィの端末センサー経路のセッション中心だけ例外。次行）
    private val gbaTilt = SensorMapping.GbaTilt()

    // カービィのセッション中心（遊び始めの姿勢の平均。端末センサー経路だけに使い、
    // 保存はしない。理由と証拠は SensorMapping.CentreAverage の注記）。
    // サンプルは feedTilt が常時リングへ入れ、中心は遊び始めの合図（最初のゲーム
    // 入力＝pushKeys、または続き確認への回答）で、その直前までの平均に固定する。
    // 取り直しは読み込み（finishCreateAfterLoad）と差し替え
    // （reSetupForSwappedGame）のときだけ。startSensors は onResume のたびに
    // 呼ばれるため、ここでは捨てない（捨てると、途中で画面を離れて戻るたびに
    // 中心が取り直しになり、遊び姿勢でない瞬間に固定され得る）
    private val kirbyCentre = SensorMapping.CentreAverage()

    // カービィのスマホ用経路（一から作り直し。SensorMapping.KirbyPhoneTilt）。
    // 端末センサーでカービィを遊ぶとき、AYN Thor 以外はこちらを使う（分岐は
    // onSensorChanged の1か所。判定は既存の MenuKeys.isAynThor）。
    // Thor は従来経路（kirbyCentre）のまま一切変えない。中立の取り直しと固定の
    // 合図は kirbyCentre と同じ場所で行う（両方に呼ぶが、サンプルが入っているのは
    // 実際に使っている側だけで、もう一方は空のまま固定されない）
    private val kirbyPhone = SensorMapping.KirbyPhoneTilt()

    // スマホ用経路が最後にコアへ渡したカウント（診断の定期記録で供給値と生値を並べるため）
    private var lastPhoneCounts: Pair<Int, Int> = 0 to 0

    // ---------- センサー診断（端末ごとの軸の枠の切り分け用。値を読むだけで、挙動には一切触れない） ----------
    // 届いたままの生の加速度・ジャイロの控え（イベントのたびに上書きされる。処理には使わない）
    private var diagLastAccel: FloatArray? = null
    private var diagLastGyro: FloatArray? = null
    // 定期記録の間引き用（最大で毎秒1行）
    private var diagLastTickMs = 0L

    /** 今の表示回転（Surface の値） */
    private fun currentDisplayRotation(): Int {
        @Suppress("DEPRECATION")
        return if (Build.VERSION.SDK_INT >= 30) display?.rotation ?: 0 else windowManager.defaultDisplay.rotation
    }

    /**
     * センサー診断を1行だけ出す。その時点の表示回転と、届いたままの生のセンサー値を
     * 1行に並べる。出すのは、開始時と、遊んでいる間の定期記録（毎秒最大1回）だけ。
     */
    private fun logSensorDiag(reason: String) {
        val rotation = currentDisplayRotation()
        val confOri = resources.configuration.orientation
        val a = diagLastAccel
        val g = diagLastGyro
        android.util.Log.i("mGBA", String.format(Locale.US,
            "sensordiag %s rot=%d confOri=%d naturalLandscape=%b lockOri=%d accel=%s gyro=%s centre=%.3f,%.3f fixed=%b",
            reason, rotation, confOri,
            SensorMapping.isNaturalLandscape(rotation, confOri == android.content.res.Configuration.ORIENTATION_LANDSCAPE),
            sensorLockOrientation,
            if (a != null) String.format(Locale.US, "%.3f,%.3f,%.3f", a[0], a[1], a[2]) else "n/a",
            if (g != null) String.format(Locale.US, "%.3f,%.3f,%.3f", g[0], g[1], g[2]) else "n/a",
            kirbyCentre.centreX, kirbyCentre.centreY, kirbyCentre.fixed))
        // スマホ用経路の端末では、供給値（カウント）と生値を突き合わせられるよう、
        // 中立ベクトルと最後の供給カウントも並べる（Thor では出さない）。
        // slew は、前回の行以降に変化の速さの上限が効いた回数、maxstep は
        // その間の供給の1サンプルの変化の最大（上限が端末で発火したかの確認用）
        if (!tiltForGba && !MenuKeys.isAynThor()) {
            val slew = kirbyPhone.drainSlewDiag()
            android.util.Log.i("mGBA", String.format(Locale.US,
                "sensordiag phone neutral=%.3f,%.3f,%.3f fixed=%b counts=%d,%d slew=%d maxstep=%d",
                kirbyPhone.neutralX, kirbyPhone.neutralY, kirbyPhone.neutralZ,
                kirbyPhone.fixed, lastPhoneCounts.first, lastPhoneCounts.second,
                slew.first, slew.second))
        }
    }

    /**
     * センサー診断：スマホ用経路の中立が固定された瞬間を1行だけ記録する。
     * 中立ベクトル（開始姿勢の平均）を記録し、後で生値・供給値と突き合わせられる
     * ようにするための記録で、挙動には触れない。how の意味は logKirbyCentreFixed と同じ。
     */
    private fun logKirbyPhoneCentreFixed(how: String) {
        android.util.Log.i("mGBA", String.format(Locale.US,
            "sensordiag phone centre fixed how=%s nx=%.3f ny=%.3f nz=%.3f n=%d",
            how, kirbyPhone.neutralX, kirbyPhone.neutralY, kirbyPhone.neutralZ, kirbyPhone.sampleCount))
    }

    /**
     * センサー診断：カービィのセッション中心が固定された瞬間を1行だけ記録する。
     * 中心合わせが実際の流れで発火したか（しなかったか）を、端末の記録から
     * 後で確かめられるようにするための記録で、挙動には触れない。
     * how は固定の合図（key＝最初のゲーム入力、resume＝続き確認への回答、
     * window＝保留中の固定が窓の満ちで完了）。
     */
    private fun logKirbyCentreFixed(how: String) {
        android.util.Log.i("mGBA", String.format(Locale.US,
            "sensordiag centre fixed how=%s x=%.3f y=%.3f n=%d",
            how, kirbyCentre.centreX, kirbyCentre.centreY, kirbyCentre.sampleCount))
    }

    /** センサー診断の定期記録。センサーで遊ぶゲームの間だけ、最大で毎秒1行 */
    private fun maybeLogSensorTick() {
        if (hardware and (NativeLib.HW_TILT or NativeLib.HW_GYRO) == 0) return
        val now = android.os.SystemClock.uptimeMillis()
        if (now - diagLastTickMs < 1000L) return
        diagLastTickMs = now
        logSensorDiag("tick")
    }

    // 傾きセンサーのゲームが GBA 側かどうか（GBA 傾きと MBC7 で前端の変換を切り替える。
    // hardware の読み直しと同じ場所で更新）
    private var tiltForGba = false

    /**
     * 傾きをゲームへ渡す（端末のセンサーと Switch 2 コントローラーで共用）。
     * 入力は加速度（m/s²）の面内2成分（c1, c2。GBA 傾きの軸対応は作業指示の D1）。
     * - GBA 傾き: GBE+ の process_gyroscope の移植で状態を進め、作った値をコアへ渡す
     *   （消費はコア側のパッチがラッチの時点で最新値を取る）
     * - カービィ: 端末のセンサー（rotate=true）のときだけ、その時点の表示回転で
     *   Imagine の付け替えをし、付け替え後の値からセッション中心（遊び始めの合図の
     *   直前までの短い区間の平均、保存なし。SensorMapping.CentreAverage の注記）を
     *   引いて、確立済み尺度（112カウント/g、±224）で入力を作る。
     *   消費はコア素の mbc.c（中心 0x81D0、ラッチプロトコル込み）
     * ジャイロと GBA 傾きは中心の取得を置かない。
     */
    private fun feedTilt(c1: Float, c2: Float, rotate: Boolean) {
        if (tiltForGba) {
            gbaTilt.processGyroscope(c1, c2)
            NativeLib.setGbaTiltSensor(gbaTilt.sensorX, gbaTilt.sensorY)
        } else {
            var x = c1
            var y = c2
            if (rotate) { val r = SensorMapping.remapGbaEmu(x, y, currentDisplayRotation()); x = r.first; y = r.second }
            // 端末センサー経路（rotate=true）だけ、セッション中心を引く。
            // サンプルは常時リングへ入れる（中心の固定は pushKeys と続き確認の
            // 回答の側で行う）。保留中の固定がここで満ちた場合は、その発火を記録する。
            // Sw2 コントローラー経路（rotate=false）は中心を引かず現状維持
            val counts = if (rotate) {
                if (kirbyCentre.offerRing(x, y)) logKirbyCentreFixed("window")
                SensorMapping.kirbyCountsCentred(x, y, kirbyCentre.centreX, kirbyCentre.centreY)
            } else {
                SensorMapping.kirbyCounts(x, y)
            }
            val input = SensorMapping.kirbyInputFromCounts(counts)
            NativeLib.setTilt(input.first, input.second)
        }
    }

    /**
     * カービィのスマホ用経路（端末センサー・AYN Thor 以外・GBA 傾きでないとき）。
     * 重力ベクトルの3成分全体を使い、開始姿勢（中立ベクトル）からの傾きを
     * 前後・左右として供給する（SensorMapping.KirbyPhoneTilt の注記）。
     * 付け替えは Android 標準の3軸付け替え（remapStandard3）で表示枠
     * （画面右・画面上・画面の外向き）へ直してから計算する。セッションの固定は
     * 開始時の姿勢のままで、縦固定・横固定のどちらもあり得るため
     * （currentFixedOrientation の実コード）、従来の Imagine 表は使わない
     * （回転180・270 が反射で、3成分の幾何学では前後が反転するため）。
     * サンプルは常時リングへ入れ、中立の固定は kirbyCentre と同じ合図
     * （pushKeys・続き確認の回答）で行う。
     */
    private fun feedKirbyPhone(ax: Float, ay: Float, az: Float) {
        val r = SensorMapping.remapStandard3(ax, ay, az, currentDisplayRotation())
        if (kirbyPhone.offerRing(r.first, r.second, r.third)) logKirbyPhoneCentreFixed("window")
        val counts = kirbyPhone.counts(r.first, r.second, r.third)
        lastPhoneCounts = counts
        val input = SensorMapping.kirbyInputFromCounts(counts)
        NativeLib.setTilt(input.first, input.second)
    }

    /**
     * 回転（z 軸、ラジアン/秒）をゲームへ渡す。GBARecomp の製品経路そのまま:
     * デッドゾーン（端末 0.025 / コントローラ 0.035、host_window.cpp）を通してから
     * offset（runtime.cpp: −rate × 128 × 感度 × 較正 0.75、±0x600）を作ってコアへ渡す。
     * 中心はコア側のデバイスモデル（GbaGyro の 0x700）が加える。中心の取得は置かない。
     */
    private fun feedGyroZ(radPerSec: Float, controller: Boolean = false) {
        val rate = if (controller) SensorMapping.gyroControllerRateZ(radPerSec)
            else SensorMapping.gyroDeviceRateZ(radPerSec)
        NativeLib.setGyroOffset(SensorMapping.gyroSampleOffset(rate, gyroSensitivity))
    }

    override fun onSensorChanged(event: SensorEvent) {
        // Switch 2 コントローラーの傾きが来ている間は、端末のセンサーよりそちらを優先する
        val padMotion = android.os.SystemClock.uptimeMillis() - sw2MotionAt < 500
        when (event.sensor.type) {
            Sensor.TYPE_ACCELEROMETER -> {
                // センサー診断用に、届いたままの生値を控える（この後の処理には使わない）
                diagLastAccel = floatArrayOf(event.values[0], event.values[1], event.values[2])
                if (!padMotion && hardware and NativeLib.HW_TILT != 0) {
                    // カービィの端末センサー経路は端末で分ける: AYN Thor は従来経路
                    // （feedTilt）のまま、それ以外（スマホ）は作り直した経路。
                    // GBA 傾きは従来どおり feedTilt が処理する
                    if (!tiltForGba && !MenuKeys.isAynThor()) feedKirbyPhone(event.values[0], event.values[1], event.values[2])
                    else feedTilt(event.values[0], event.values[1], rotate = true)
                }
                // センサー診断の定期記録（最大で毎秒1行）
                maybeLogSensorTick()
            }
            Sensor.TYPE_GYROSCOPE -> {
                // センサー診断用に、届いたままの生値を控える（この後の処理には使わない）
                diagLastGyro = floatArrayOf(event.values[0], event.values[1], event.values[2])
                if (!padMotion) feedGyroZ(event.values[2])
            }
            Sensor.TYPE_LIGHT -> {
                // 明るさ（ルクス）を 0〜255 に：室内 300 lx ≒ 130、晴れの屋外 30000 lx ≒ 240
                val level = (log10(event.values[0] + 1f) / 4.8f * 255f).toInt().coerceIn(0, 255)
                NativeLib.setLight(level)
            }
        }
    }

    override fun onAccuracyChanged(sensor: Sensor?, accuracy: Int) = Unit

    private var rumbleWasOn = false
    private var lastRumbleCount = 0

    // 振動の形は 1 回だけ作って使い回す（震え始めるまでを短く・GC を減らす）
    private var rumbleEffectCache: VibrationEffect? = null
    private var rumbleEffectAmp = -1
    private var hasAmpCache: Boolean? = null

    @androidx.annotation.RequiresApi(26)
    private fun rumbleEffect(v: android.os.Vibrator, duty: Int = 255): VibrationEffect {
        val hasAmp = hasAmpCache ?: v.hasAmplitudeControl().also { hasAmpCache = it }
        // 1 フレームの間に振動していた割合で強さを変える（4 段階にまとめて、形を使い回す）
        val q = ((duty + 32) / 64).coerceIn(1, 4)
        val amp = if (hasAmp) (rumbleAmp * q / 4).coerceIn(1, 255) else VibrationEffect.DEFAULT_AMPLITUDE
        rumbleEffectCache?.let { if (amp == rumbleEffectAmp) return it }
        return VibrationEffect.createOneShot(40, amp).also { rumbleEffectCache = it; rumbleEffectAmp = amp }
    }

    private fun updateRumble() {
        val r = NativeLib.getRumble()
        val duty = NativeLib.getRumbleDuty()
        val on = r and 1 != 0 || duty > 0
        val count = r ushr 1
        // Switch 2 コントローラーへも同じ振動を送る（パッドの振動の設定に従う）
        Sw2Pads.setGameRumble(on && config.bool("padRumble", true), if (duty > 0) duty else 255)
        // 第29弾：つないだゲームパッドも振動させる（本体と一緒に）
        val pads = padVibrators()
        val v = vibrator
        if (v == null && pads.isEmpty()) return
        if (on || count != lastRumbleCount) {
            // 振動中は短い振動をつなげる
            if (v != null) {
                if (Build.VERSION.SDK_INT >= 26) v.vibrate(rumbleEffect(v, if (duty > 0) duty else 255))
                else @Suppress("DEPRECATION") v.vibrate(40)
            }
            for (p in pads) runCatching {
                if (Build.VERSION.SDK_INT >= 26) p.vibrate(VibrationEffect.createOneShot(40, if (p.hasAmplitudeControl()) (rumbleAmp * ((duty.takeIf { it > 0 } ?: 255) + 32) / 256).coerceIn(1, 255) else VibrationEffect.DEFAULT_AMPLITUDE))
                else @Suppress("DEPRECATION") p.vibrate(40)
            }
        } else if (rumbleWasOn) {
            v?.cancel()
            for (p in pads) runCatching { p.cancel() }
        }
        rumbleWasOn = on
        lastRumbleCount = count
    }

    /** 第29弾：振動できるゲームパッド（2 秒ごとに見直す） */
    private var padVibCache: List<android.os.Vibrator> = emptyList()
    private var padVibAt = 0L
    private fun padVibrators(): List<android.os.Vibrator> {
        if (!config.bool("padRumble", true)) return emptyList()
        val now = android.os.SystemClock.uptimeMillis()
        if (now - padVibAt < 2000) return padVibCache
        padVibAt = now
        padVibCache = runCatching<List<android.os.Vibrator>> {
            android.view.InputDevice.getDeviceIds().toList().mapNotNull { id: Int ->
                val d = android.view.InputDevice.getDevice(id) ?: return@mapNotNull null
                val pad = d.sources and android.view.InputDevice.SOURCE_GAMEPAD == android.view.InputDevice.SOURCE_GAMEPAD ||
                    d.sources and android.view.InputDevice.SOURCE_JOYSTICK == android.view.InputDevice.SOURCE_JOYSTICK
                if (!pad) return@mapNotNull null
                val vib = if (Build.VERSION.SDK_INT >= 31) d.vibratorManager.defaultVibrator else @Suppress("DEPRECATION") d.vibrator
                val v: android.os.Vibrator? = vib
                v?.takeIf { it.hasVibrator() }
            }
        }.getOrDefault(emptyList())
        return padVibCache
    }

    // ---------- ポケットカメラ ----------

    /** ゲームがカメラを使い始めたら、スマホのカメラをつなぐ */
    private fun checkCamera() {
        if (cameraBound || cameraStarting || cameraFailed || cameraPicture != null || NativeLib.getCameraRequest() == 0) return
        if (androidx.core.content.ContextCompat.checkSelfPermission(this, android.Manifest.permission.CAMERA) == android.content.pm.PackageManager.PERMISSION_GRANTED) {
            startCamera()
        } else if (!cameraAsked) {
            cameraAsked = true
            cameraPermission.launch(android.Manifest.permission.CAMERA)
        }
    }

    /** 使えるカメラのセレクタを、希望する向き→もう一方の順で探す（どちらも無ければ null） */
    private fun usableCameraSelector(provider: androidx.camera.lifecycle.ProcessCameraProvider, frontFirst: Boolean): androidx.camera.core.CameraSelector? {
        val back = androidx.camera.core.CameraSelector.DEFAULT_BACK_CAMERA
        val front = androidx.camera.core.CameraSelector.DEFAULT_FRONT_CAMERA
        val ordered = if (frontFirst) listOf(front, back) else listOf(back, front)
        return ordered.firstOrNull { runCatching { provider.hasCamera(it) }.getOrDefault(false) }
    }

    /** カメラの起動に失敗したときの知らせ（理由つき・このゲームでは1回だけ） */
    private fun onCameraStartFailed(noCamera: Boolean) {
        if (cameraFailed) return
        cameraFailed = true
        Toast.makeText(this, if (noCamera) R.string.camera_none else R.string.camera_failed, Toast.LENGTH_LONG).show()
    }

    private fun startCamera() {
        if (cameraBound || cameraStarting) return
        cameraStarting = true
        val session = cameraSession
        val future = androidx.camera.lifecycle.ProcessCameraProvider.getInstance(this)
        future.addListener({
            try {
                if (session != cameraSession) return@addListener // 開始途中で止められた（差し替え）→ 完了を捨てる
                val provider = runCatching { future.get() }.getOrNull()
                if (provider == null) { onCameraStartFailed(false); return@addListener }
                @Suppress("DEPRECATION")
                val analysis = androidx.camera.core.ImageAnalysis.Builder()
                    .setTargetResolution(android.util.Size(320, 240))
                    .setBackpressureStrategy(androidx.camera.core.ImageAnalysis.STRATEGY_KEEP_ONLY_LATEST)
                    .build()
                analysis.setAnalyzer(cameraExecutor) { image -> feedCamera(image) }
                // 希望する向きのカメラが無い端末（前面だけ等）でも、使える方で始める
                val selector = usableCameraSelector(provider, useFrontCamera)
                if (selector == null) { onCameraStartFailed(true); return@addListener }
                runCatching {
                    provider.unbindAll()
                    provider.bindToLifecycle(this, selector, analysis)
                    cameraBound = true
                    useFrontCamera = selector == androidx.camera.core.CameraSelector.DEFAULT_FRONT_CAMERA
                }.onFailure { onCameraStartFailed(false) }
            } finally {
                if (session == cameraSession) cameraStarting = false
            }
        }, androidx.core.content.ContextCompat.getMainExecutor(this))
    }

    /** カメラを止めて、つないでいない状態に戻す（差し替えで前のゲームのカメラを引きずらない） */
    private fun stopCamera() {
        cameraSession++ // 開始途中だった完了は捨てる
        if (cameraBound) runCatching { androidx.camera.lifecycle.ProcessCameraProvider.getInstance(this).get().unbindAll() }
        cameraBound = false
        cameraStarting = false
        cameraFailed = false
    }

    /** カメラの明るさ（Y）を、向きを直して真ん中を切り抜き、ゲームが求める大きさにして渡す */
    private fun feedCamera(image: androidx.camera.core.ImageProxy) {
        try {
            val req = NativeLib.getCameraRequest()
            val tw = req ushr 16
            val th = req and 0xFFFF
            if (tw == 0 || th == 0) return
            val plane = image.planes[0]
            val buf = plane.buffer
            val rowStride = plane.rowStride
            val pixStride = plane.pixelStride
            val rot = image.imageInfo.rotationDegrees
            val srcW = if (rot == 90 || rot == 270) image.height else image.width
            val srcH = if (rot == 90 || rot == 270) image.width else image.height
            // 縦横比を合わせて真ん中を切り抜く
            val scale = minOf(srcW.toFloat() / tw, srcH.toFloat() / th)
            val offX = (srcW - tw * scale) / 2
            val offY = (srcH - th * scale) / 2
            val out = ByteArray(tw * th)
            for (y in 0 until th) {
                for (x in 0 until tw) {
                    var sx = (offX + x * scale).toInt()
                    val sy = (offY + y * scale).toInt()
                    if (useFrontCamera) sx = srcW - 1 - sx // 自分撮りは鏡写し
                    val (px, py) = when (rot) {
                        90 -> sy to (image.height - 1 - sx)
                        180 -> (image.width - 1 - sx) to (image.height - 1 - sy)
                        270 -> (image.width - 1 - sy) to sx
                        else -> sx to sy
                    }
                    val i = py.coerceIn(0, image.height - 1) * rowStride + px.coerceIn(0, image.width - 1) * pixStride
                    out[y * tw + x] = buf.get(i)
                }
            }
            NativeLib.setCameraImage(out, tw, th)
        } catch (_: Exception) {
        } finally {
            image.close()
        }
    }

    // ---------- 入力 ----------

    // ---- 反対向きの同時押し（左右・上下） ----
    private var socdMode = "last"
    private var prevDirs = 0
    private var lastH = 0 // 後から押した左右
    private var lastV = 0 // 後から押した上下

    /** 左右・上下を両方押しているときの扱い：allow＝そのまま／cancel＝両方とも離す／last＝後から押したほう */
    private fun resolveOpposing(k: Int): Int {
        val lr = NativeLib.KEY_LEFT or NativeLib.KEY_RIGHT
        val ud = NativeLib.KEY_UP or NativeLib.KEY_DOWN
        val newly = k and prevDirs.inv()
        prevDirs = k and (lr or ud)
        if (newly and lr != 0) lastH = newly and lr
        if (newly and ud != 0) lastV = newly and ud
        if (socdMode == "allow") return k
        var out = k
        if (k and lr == lr) out = if (socdMode == "cancel") out and lr.inv() else (out and lr.inv()) or (lastH.takeIf { it != lr } ?: NativeLib.KEY_RIGHT)
        if (k and ud == ud) out = if (socdMode == "cancel") out and ud.inv() else (out and ud.inv()) or (lastV.takeIf { it != ud } ?: NativeLib.KEY_UP)
        return out
    }

    /** 第27弾：バッテリーセーバーを見つけたら知らせる（切り替えたときも） */
    private var powerSaveWarned = false
    private var powerSaveReceiver: android.content.BroadcastReceiver? = null
    /** 電池が少なくなったら続きのステートを自動保存する（設定「電池が少なくなったら状態を自動保存」） */
    private var lowBatteryReceiver: android.content.BroadcastReceiver? = null
    private var lowBatterySaved = false
    private fun checkPowerSave() {
        val pm = getSystemService(android.content.Context.POWER_SERVICE) as? android.os.PowerManager ?: return
        val on = pm.isPowerSaveMode
        if (on && !powerSaveWarned && config.bool("powerSaveWarn", true)) {
            powerSaveWarned = true
            Toast.makeText(this, R.string.power_save_warn, Toast.LENGTH_LONG).show()
        }
        if (!on) powerSaveWarned = false
        if (powerSaveReceiver == null) {
            val r = object : android.content.BroadcastReceiver() {
                override fun onReceive(c: android.content.Context?, i: Intent?) { if (loaded) checkPowerSave() }
            }
            runCatching { registerReceiver(r, android.content.IntentFilter(android.os.PowerManager.ACTION_POWER_SAVE_MODE_CHANGED)) }
            powerSaveReceiver = r
        }
    }

    /**
     * 電池の減りを ACTION_BATTERY_CHANGED で見張る。設定「電池が少なくなったら状態を自動保存」が
     * オフのときはレシーバー自体を登録しない。登録は checkPowerSave と同じ流儀（1 回だけ・解除は onDestroy）。
     * 判定は電池の放送が来たときだけ行う（定期チェックはしない）
     */
    private fun startLowBatteryWatch() {
        if (lowBatteryReceiver != null) return
        if (config.int("batteryStateLevel", 0) <= 0) return
        val r = object : android.content.BroadcastReceiver() {
            override fun onReceive(c: android.content.Context?, i: Intent?) { if (i != null) onBatteryChanged(i) }
        }
        // 登録すると現在の状態（スティッキー）が直後に 1 回届くので、すでに電池が少ない状態で遊び始めてもその場で効く
        runCatching { registerReceiver(r, android.content.IntentFilter(Intent.ACTION_BATTERY_CHANGED)) }
            .onSuccess { lowBatteryReceiver = r }
    }

    /** 電池の放送が来たときの判定。しきい値以下になったら、続きのステートを 1 回だけ保存して知らせる */
    private fun onBatteryChanged(i: Intent) {
        val limit = config.int("batteryStateLevel", 0)
        if (limit <= 0) return
        val level = i.getIntExtra(android.os.BatteryManager.EXTRA_LEVEL, -1)
        val scale = i.getIntExtra(android.os.BatteryManager.EXTRA_SCALE, -1)
        if (level < 0 || scale <= 0) return
        val pct = level * 100 / scale // システムの残量表示と同じ計算（レベル ÷ 最大値）
        if (pct > limit) { lowBatterySaved = false; return } // しきい値より上に戻ったら、次に下がったとき用に構え直す
        val status = i.getIntExtra(android.os.BatteryManager.EXTRA_STATUS, android.os.BatteryManager.BATTERY_STATUS_UNKNOWN)
        if (status == android.os.BatteryManager.BATTERY_STATUS_CHARGING || status == android.os.BatteryManager.BATTERY_STATUS_FULL) return // 充電中は電池切れにならないので保存しない
        if (lowBatterySaved) return // この低下ではもう保存した（充電などで上に戻るまで再び保存しない）
        // 通信プレイ中・同一端末リンク中はステートを保存しない（ほかの途中保存と同じ）。止まっているゲームの状態も残さない。
        // 巻き戻し中も保存しない（定期オートステートと同じ判定。巻き戻した時点の状態を続きとして残さないため）
        // メニュー表示中も保存しない。その場合は保存済みにせず、メニューを閉じた後の次の電池の放送で改めて判定する
        if (!loaded || linked || netMode >= 0 || hungNow || rewindHeld || isFinishing || menuOpen) return
        // 保存先は「状態を保存して一覧に戻る」と同じ専用ファイル（.ssresume）。次回そのゲームを起動したときに読み込むか聞く
        val file = store.resumeStateFile(romName)
        val ok = NativeLib.saveState(file.absolutePath)
        if (ok) {
            lowBatterySaved = true
            markStateVersion(file)
            Toast.makeText(this, getString(R.string.battery_state_saved, pct), Toast.LENGTH_LONG).show()
        }
    }

    /** Bluetooth の音と 2.4GHz の Wi-Fi で通信プレイ：電波がぶつかって音も通信も途切れやすいので知らせる（1 回） */
    private var btWifiWarned = false
    // ---------- 第29弾 ----------
    private var bgPlaying = false
    private var notifAsked = false

    /** 画面を消しても動かし続けるか（設定。通信プレイ・終わるときは使わない） */
    private fun bgPlayWanted(): Boolean = loaded && !isFinishing && !isChangingConfigurations && config.bool("bgPlay", false)

    /** Android 13：遊んでいる最中・読み込み中を端末に知らせる（ゲームとして性能を出してもらう） */
    private fun setGameState(loading: Boolean, playing: Boolean) {
        if (Build.VERSION.SDK_INT < 33 || !::config.isInitialized) return // 旧設定 gameState は v1.11.0 で画面から外し、保存値も消去済み（常にオンだった）
        runCatching {
            val gm = getSystemService(android.app.GameManager::class.java) ?: return
            val mode = if (playing) android.app.GameState.MODE_GAMEPLAY_UNINTERRUPTIBLE else android.app.GameState.MODE_CONTENT
            gm.setGameState(android.app.GameState(loading, mode))
        }
    }

    /** テレビ・外部ディスプレイ：画質の処理を減らす「ゲームモード（ALLM）」を頼む */
    private fun applyMinimalPostProcessing() {
        if (Build.VERSION.SDK_INT < 30) return
        runCatching { window.setPreferMinimalPostProcessing(config.bool("minimalPostProcessing", true)) }
    }

    /** Bluetooth LE Audio（LC3）・従来の Bluetooth の、どちらで鳴っているかを知らせる（出力先が変わったときだけ） */
    private var lastRouteKind = -1
    private fun checkLeAudio() {
        val am = getSystemService(android.media.AudioManager::class.java) ?: return
        val outs = runCatching { am.getDevices(android.media.AudioManager.GET_DEVICES_OUTPUTS).map { it.type } }.getOrDefault(emptyList())
        // 26 = BLE ヘッドセット、27 = BLE スピーカー、30 = BLE ブロードキャスト（Android 12 以上の値）
        val kind = when {
            outs.any { it == 26 || it == 27 || it == 30 } -> 2
            outs.any { it == android.media.AudioDeviceInfo.TYPE_BLUETOOTH_A2DP } -> 1
            else -> 0
        }
        if (kind == lastRouteKind) return
        lastRouteKind = kind
        when (kind) {
            2 -> Toast.makeText(this, R.string.le_audio_on, Toast.LENGTH_LONG).show()
            1 -> Toast.makeText(this, R.string.le_audio_classic, Toast.LENGTH_LONG).show()
        }
    }

    /** Bluetooth のお知らせ（音のコツ・Wi-Fi 干渉の警告）を出したいが、今は出せない（条件が整った観測で出し直す） */
    private var btTipPending = false
    private var btWifiPending = false

    /**
     * Bluetooth のお知らせを今出せないかどうか。割り込み型のお知らせの作法
     * （hangDialogBlocked と同じ）：メニューや別のダイアログ・「設定を残すか」の確認が
     * 出ている間は割り込まない。集約外ダイアログ（メモリ検索・ビューア類、ShellPicker、
     * スキン削除、ログ）は activeDialog = null の流儀だが menuOpen は立ったままなので、
     * menuOpen も見る（activeDialog だけでは集約外ダイアログの表示中を塞げない）。
     * ハングの知らせも同じ：直接表示で menuOpen も activeDialog も立てないため、
     * hangDialog を明示的に見る。知らせの上に重ねて出すと、こちらを閉じたときの
     * 閉じ処理（closeMenu）が、知らせが残ったままゲームを再開してしまう
     * （ハング側が「設定を残すか」の確認を見るのと対の作法。retry-keep 側も
     * hangDialog を見て重ねない形になっている）。
     * あわせて、画面が表に出ていない間（裏再生中・PiP 中も音の出力先のコールバックは
     * 届き続ける）は、見えないところで出してゲームを止めない（作法E）。
     * どちらも、出せる条件が整うまで保留し、ticker の観測で改めて出す
     */
    private fun btNoticeBlocked(): Boolean =
        menuOpen || activeDialog?.isShowing == true || retryKeepDialog?.isShowing == true ||
            hangDialog?.isShowing == true ||
            !lifecycle.currentState.isAtLeast(androidx.lifecycle.Lifecycle.State.RESUMED)

    /** 保留中の Bluetooth のお知らせの出し直し（ticker から定期的に呼ばれる） */
    private fun retryPendingBtNotices() {
        if (btTipPending) { btTipPending = false; btAudioTip() }
        if (btWifiPending) { btWifiPending = false; checkBtWifiInterference() }
    }

    private fun checkBtWifiInterference() {
        if (btWifiWarned || netMode < 0 || !config.bool("btWifiWarn", true) || !AudioRoute.isBluetooth(this)) return
        val freq = runCatching {
            @Suppress("DEPRECATION")
            (applicationContext.getSystemService(android.content.Context.WIFI_SERVICE) as? android.net.wifi.WifiManager)?.connectionInfo?.frequency ?: 0
        }.getOrDefault(0)
        if (freq in 2400..2500) {
            // 割り込み型のお知らせの作法（btAudioTip と同じ）：メニューや別のダイアログ・
            // 確認が出ている間と、画面が表に出ていない間は出さずに保留する
            // （btNoticeBlocked）。activeDialog を差し替えてしまうと、閉じた時点で
            // 集約外ダイアログが残ったままゲームが再開してしまうし、裏で出すと
            // 見えないダイアログのためにゲームが止まってしまう。
            // 出さなかったときは警告済みの印も付けず、保留の出し直しで改めて出す
            if (btNoticeBlocked()) { btWifiPending = true; return }
            btWifiWarned = true
            menuOpen = true
            NativeLib.setPaused(true)
            ptSync()
            showDialog(PadDialog(this).setTitle(R.string.bt_wifi_warn_title).setMessage(R.string.bt_wifi_warn).setPositiveButton(android.R.string.ok, null))
        }
    }

    /** Java の GC の回数を伝える（音が途切れた原因に「GC」を出す） */
    private fun reportGcCount() {
        val n = runCatching { android.os.Debug.getRuntimeStat("art.gc.gc-count")?.toInt() }.getOrNull() ?: return
        NativeLib.setGcCount(n)
    }

    /** 最後に届いた入力の時刻（SystemClock.uptimeMillis。先読みの軽い方式で、何フレーム前に戻るかを決める） */
    private var lastInputEventMs = 0L
    private var sentInputEventMs = 0L

    override fun dispatchTouchEvent(ev: MotionEvent): Boolean {
        lastInputEventMs = ev.eventTime
        return super.dispatchTouchEvent(ev)
    }

    private fun pushKeys() {
        if (lastInputEventMs != sentInputEventMs) {
            sentInputEventMs = lastInputEventMs
            NativeLib.noteInputTime(lastInputEventMs)
        }
        val held = touchTurbo or panelTurbo or hwTurbo
        // 第31弾：連射はエミュの中でフレームに合わせて切り替える（画面側のタイマーより正確で遅れない）
        if (turboNative) {
            if (held != sentTurbo) { sentTurbo = held; NativeLib.setTurbo(held, turboRate) }
        }
        val turbo = if (!turboNative && held != 0 && turboPhase < turboRate / 2) held else 0
        val base = resolveOpposing(touchKeys or panelKeys or companionKeys or hwKeys or axisKeys or mouseKeys or turbo)
        lastUiKeys = base
        val k = base or usbKeys
        if (linked && netMode < 0 && activePlayer > 0) NativeLib.setKeysN(activePlayer, k) else NativeLib.setKeys(k)
        // カービィのセッション中心は、遊び始めの合図である最初のゲーム入力の時点で、
        // その直前までのサンプルの平均に固定する（SensorMapping.CentreAverage の注記）
        if (k != 0 && kirbyCentre.freeze()) logKirbyCentreFixed("key")
        if (k != 0 && kirbyPhone.freeze()) logKirbyPhoneCentreFixed("key")
        // 「押している間だけ効く」チート：setKeys に渡したローカルのキーで、コア側の組の有効・無効を合わせる
        if (!(linked && netMode < 0 && activePlayer > 0) && romName.isNotEmpty()) HeldCheats.onKeys(store.cheatFile(romName), k)
        // 入力表示：コアへ渡したのと同じ合流済みマスクを出す（オフでは View が無く何もしない）
        inputDisplayView?.setKeys(k)
    }

    private fun setRewind(on: Boolean) {
        // 巻き戻しが有効かどうかはネイティブ側が判定する（setRewinding はロールバック通信・
        // ハードコア実績のときだけ無効化し、エミュレーション側は rewindInited を見る）。
        // ここで isRewindEnabled() を門番にすると、読み込み直後やカートリッジ差し替えの
        // 作り直しの最中など、一時的に false が返る瞬間に押した操作が記録もされずに
        // 落ちてしまい、指を離すまで巻き戻しが始まらない（全ての入力面がここを通る）。
        if (on == rewindHeld) return
        rewindHeld = on
        NativeLib.setRewinding(on)
    }

    // ---- 画面のボタン：隠す・出す ----
    /** 手で選んだ表示（null = 自動）。true = 隠す */
    private var padManual: Boolean? = null
    /** スマホに付けるコントローラー（Backbone・Kishi など）やゲームパッドがつながっている */
    private var controllerAttached = false

    /** コントローラーが外れたときの自動一時停止（または通信プレイ中のお知らせ）を、
     * 今回の切断でもう行ったか。外れたまま何度も知らせたり止めたりしないためで、
     * コントローラーがまたつながったら戻す */
    private var padDisconnectHandled = false

    private val padDeviceListener = object : android.hardware.input.InputManager.InputDeviceListener {
        override fun onInputDeviceAdded(deviceId: Int) = controllerChanged()
        override fun onInputDeviceRemoved(deviceId: Int) = controllerChanged()
        override fun onInputDeviceChanged(deviceId: Int) = controllerChanged()
    }

    private fun isController(dev: InputDevice?): Boolean {
        if (dev == null || dev.isVirtual) return false
        val s = dev.sources
        val pad = (s and InputDevice.SOURCE_GAMEPAD) == InputDevice.SOURCE_GAMEPAD ||
            (s and InputDevice.SOURCE_JOYSTICK) == InputDevice.SOURCE_JOYSTICK
        if (!pad) return false
        // 外付けのコントローラーと、AYN Thor・Odin・Retroid などゲーム機の本体のボタンを同じに扱う。
        // 本体の音量キーなど（ゲームパッドのボタンを持たない）は除く
        if (Build.VERSION.SDK_INT >= 29 && dev.isExternal) return true
        return dev.hasKeys(KeyEvent.KEYCODE_BUTTON_A, KeyEvent.KEYCODE_BUTTON_B).all { it }
    }

    private fun hasExternalController() = InputDevice.getDeviceIds().any { isController(InputDevice.getDevice(it)) }

    /** Bluetooth のコントローラーか（USB の機器一覧にないゲームパッド） */
    private fun hasBluetoothController(): Boolean {
        val usb = runCatching { getSystemService(android.hardware.usb.UsbManager::class.java)?.deviceList?.values?.map { it.vendorId to it.productId } }.getOrNull() ?: emptyList()
        return InputDevice.getDeviceIds().any { id ->
            val d = InputDevice.getDevice(id)
            d != null && isController(d) && (Build.VERSION.SDK_INT < 29 || d.isExternal) && (d.vendorId to d.productId) !in usb // 本体のボタンは Bluetooth ではない
        }
    }

    /** Bluetooth のコントローラーの遅れの分、自動のランアヘッドを 1 フレーム多くする（設定「Bluetooth のコントローラーは先読みを増やす」） */
    private fun updatePadLag() {
        if (!loaded) return
        NativeLib.setPadExtraLag(if (config.int("runAhead", 0) < 0 && config.bool("btPadRunAhead", true) && hasBluetoothController()) 1 else 0)
    }

    private fun controllerChanged() {
        deviceTables.clear()
        PadBatteryIndicator.refreshIfShown(this) // メニューを開いている間の抜き差しに合わせる（開いていなければ何もしない）
        if (loaded) startBtLatency()
        updatePadLag()
        val now = hasExternalController()
        if (now == controllerAttached) return
        controllerAttached = now
        if (now) padDisconnectHandled = false else onControllerDisconnected()
        padManual = null // つないだ・外したら自動に戻す
        val wasCollapsed = pad.collapsed
        updatePadCollapsed()
        if (config.bool("autoHidePad", true) && wasCollapsed != pad.collapsed) {
            Toast.makeText(this, if (pad.collapsed) R.string.pad_auto_hidden else R.string.pad_auto_shown, Toast.LENGTH_SHORT).show()
        }
    }

    /** コントローラーが外れて、つながっているものが無くなったとき（[controllerChanged] の
     * 「あり→なし」の切り替わりでだけ呼ばれる）。
     * 設定「コントローラーが外れたら一時停止する」が入っていて、ゲームが読み込まれて
     * いて、止まっておらず、メニューも開いていないときだけ、ユーザーの一時停止
     * （P キーと同じ [userPaused] の状態）にする。再開は従来の操作のまま（つなぎ直しても
     * 自動では再開しない。ユーザーが構えていないうちに動き出すのを防ぐため）。
     * 通信プレイ・リンク中は、こちらだけ止めると相手とずれるため、止めずに知らせるだけ。
     * 外れたままの間は [padDisconnectHandled] で一度だけにし、知らせや停止が重ならない */
    private fun onControllerDisconnected() {
        if (padDisconnectHandled) return
        if (!global.getBoolean("padDisconnectPause", true)) return
        if (!loaded || userPaused || menuOpen) return
        padDisconnectHandled = true
        if (linked || netMode >= 0 || btBridge != null) {
            Toast.makeText(this, R.string.pad_disconnected_notice, Toast.LENGTH_SHORT).show()
            return
        }
        userPaused = true
        NativeLib.setPaused(userPaused || menuOpen)
        ptSync()
        Toast.makeText(this, R.string.pad_disconnected_paused, Toast.LENGTH_SHORT).show()
    }

    private fun updatePadCollapsed() {
        val collapsed = padManual ?: (!config.bool("showPad", true) || (config.bool("autoHidePad", true) && controllerAttached))
        pad.collapsed = collapsed
        // 隠しているときは、画面いっぱいの透明な層を外して小さな目のアイコンだけにする（画面の合成が軽くなる）
        // RetroArch と同じ見た目のときは、隠しても「出す」ボタンを同じ場所（右下）に残す（上の目のアイコンは使わない）
        val light = collapsed && config.bool("lightOverlay", true) && !pad.editMode && config.int("padStyle", 5) != 5
        pad.visibility = if (light) View.GONE else View.VISIBLE
        eyeButton?.visibility = if (light) View.VISIBLE else View.GONE
        menuMiniButton?.visibility = if (light) View.VISIBLE else View.GONE
    }

    /** 画面のボタンを隠しているときの、出すためのアイコン */
    private var eyeButton: TextView? = null
    private var menuMiniButton: TextView? = null

    private fun makeEyeButton(root: FrameLayout) {
        val d = resources.displayMetrics.density
        eyeButton = TextView(this).apply {
            text = "◉"
            textSize = 18f
            gravity = Gravity.CENTER
            setTextColor(Color.argb(200, 255, 255, 255))
            background = android.graphics.drawable.GradientDrawable().apply {
                shape = android.graphics.drawable.GradientDrawable.OVAL
                setColor(Color.argb(70, 255, 255, 255))
            }
            contentDescription = getString(R.string.pad_show)
            visibility = View.GONE
            setOnClickListener { padManual = false; updatePadCollapsed() }
        }
        root.addView(eyeButton, FrameLayout.LayoutParams((40 * d).toInt(), (40 * d).toInt(), Gravity.TOP or Gravity.CENTER_HORIZONTAL).apply {
            topMargin = (8 * d).toInt()
        })
        // 軽い表示でボタンを隠しているときも、メニュー（設定）を開くボタンを目のアイコンの右に出す（v1.11.0）
        menuMiniButton = TextView(this).apply {
            text = "≡"
            textSize = 18f
            gravity = Gravity.CENTER
            setTextColor(Color.argb(200, 255, 255, 255))
            background = android.graphics.drawable.GradientDrawable().apply {
                shape = android.graphics.drawable.GradientDrawable.OVAL
                setColor(Color.argb(70, 255, 255, 255))
            }
            contentDescription = getString(R.string.menu_title_game)
            visibility = View.GONE
            setOnClickListener { showMenu(false) } // 「≡」ボタン＝タッチで開いた
        }
        root.addView(menuMiniButton, FrameLayout.LayoutParams((40 * d).toInt(), (40 * d).toInt(), Gravity.TOP or Gravity.CENTER_HORIZONTAL).apply {
            topMargin = (8 * d).toInt()
            leftMargin = (96 * d).toInt()
        })
    }

    override fun dispatchKeyEvent(event: KeyEvent): Boolean {
        lastInputEventMs = event.eventTime
        if (menuOpen) return super.dispatchKeyEvent(event)
        // つないだことが分からない機器でも、ボタンが押されたらコントローラーがあるとみなす
        if (!controllerAttached && event.deviceId > 0 && isController(event.device) && event.action == KeyEvent.ACTION_DOWN) {
            controllerAttached = true
            if (padManual == null && config.bool("autoHidePad", true) && !pad.collapsed) {
                updatePadCollapsed()
                Toast.makeText(this, R.string.pad_auto_hidden, Toast.LENGTH_SHORT).show()
            }
        }
        // 「本体のボタンを合わせる」で覚えた A・B：割り当ての表を通さず、そのままゲームの A・B にする（v1.11.12）。
        // X・Y は MenuKeys.padKey が外付けの X・Y の番号に直し、割り当ての表（最初は A・B の連射）に従う（v1.14.1）
        when (PadCalibrate.which(this, event)) {
            1 -> return runAction(KeyMap.Action.A, event.action == KeyEvent.ACTION_DOWN, event.action == KeyEvent.ACTION_DOWN && event.repeatCount == 0)
            2 -> return runAction(KeyMap.Action.B, event.action == KeyEvent.ACTION_DOWN, event.action == KeyEvent.ACTION_DOWN && event.repeatCount == 0)
        }
        val padCode = MenuKeys.padKey(this, event)
        // L2・R2 をボタンとしても届ける機器では、アナログのトリガーの側は使わない（両方で入・切して元に戻るのを防ぐ）
        if (padCode == KeyEvent.KEYCODE_BUTTON_L2) triggerKeyDevsL += event.deviceId
        if (padCode == KeyEvent.KEYCODE_BUTTON_R2) triggerKeyDevsR += event.deviceId
        val action = tableFor(event)[padCode] ?: return super.dispatchKeyEvent(event)
        val down = event.action == KeyEvent.ACTION_DOWN
        // ゲームパッドごとに 1P〜4P（スーパーゲームボーイ）
        val localLink = linked && netMode < 0 && linkCount > 1
        if ((sgbMultiPad || localLink) && action.bit != 0 && event.deviceId > 0 && event.isFromSource(InputDevice.SOURCE_GAMEPAD)) {
            // ゲームパッドごとに 1P〜4P（通信ケーブルのときは、その人のゲームを動かす）
            val player = multiPad.playerOf(event.deviceId)
            if (player > 0 && (!localLink || player < linkCount)) {
                val k = multiPad.set(player, action.bit, down)
                if (localLink) NativeLib.setKeysN(player, k) else NativeLib.setSgbKeys(player, k)
                return true
            }
        }
        val first = down && event.repeatCount == 0
        return runAction(action, down, first)
    }

    /** 割り当てた操作を行う（ボタン・キー・アナログのトリガーから） */
    private fun runAction(action: KeyMap.Action, down: Boolean, first: Boolean): Boolean {
        when (action) {
            KeyMap.Action.MENU -> if (!down) showMenu(true) // コントローラーの割り当てキー＝キーで開いた
            // 一覧へ戻る 2 つは、ゲーム中のメニューの項目と全く同じ確認関数へ渡す（保存先・再開の聞き方もそちらと共通）。
            // パネルからだとゲームが動いたままなので、メニューから出すときと同じ止め方（askLoadResumeState と同じ3行）
            // をしてから聞く。閉じれば showDialog の後始末（closeMenu）が再開する
            // 押下中の入力の消去（releaseAllInputs）も、showMenu() を通らない分ここでダイアログ前に行う（RESET も同じ）
            // このゲームの設定は、ゲーム中のメニューの設定カテゴリの先頭項目と全く同じ開き方
            KeyMap.Action.GAME_SETTINGS -> if (first) SettingsActivity.open(this, romName, SettingsActivity.ORIGIN_GAME)
            KeyMap.Action.QUIT_TO_LIST -> if (first) { menuOpen = true; releaseAllInputs(); NativeLib.setPaused(true); ptSync(); confirmQuitToList() }
            KeyMap.Action.SAVE_QUIT_TO_LIST -> if (first) { menuOpen = true; releaseAllInputs(); NativeLib.setPaused(true); ptSync(); confirmSaveQuit() }
            KeyMap.Action.FAST -> if (first && !linked) toggleFastForward()
            KeyMap.Action.FAST_HOLD -> setFastHold(down)
            KeyMap.Action.PAUSE -> if (first) toggleUserPause()
            KeyMap.Action.RESET -> if (first) { menuOpen = true; releaseAllInputs(); NativeLib.setPaused(true); ptSync(); confirmReset(guard = true) }
            KeyMap.Action.SCREENSHOT -> if (first) takeScreenshot()
            KeyMap.Action.MUTE -> if (first) { muted = !muted; applyAudioEnabled() }
            KeyMap.Action.REWIND -> setRewind(down)
            KeyMap.Action.QUICK_SAVE -> if (first) quickState(save = true)
            KeyMap.Action.QUICK_LOAD -> if (first) quickState(save = false)
            KeyMap.Action.SLOW -> if (first && !linked) toggleSlowMotion()
            KeyMap.Action.RECORD -> if (first) { if (recorder != null) stopRecording() else startRecording() }
            KeyMap.Action.TURBO_A, KeyMap.Action.TURBO_B -> {
                val bit = if (action == KeyMap.Action.TURBO_A) NativeLib.KEY_A else NativeLib.KEY_B
                hwTurbo = if (down) hwTurbo or bit else hwTurbo and bit.inv()
                pushKeys()
            }
            else -> {
                hwKeys = if (down) hwKeys or action.bit else hwKeys and action.bit.inv()
                pushKeys()
            }
        }
        return true
    }

    private var triggerFastHeld = false
    private var triggerLHeld = false
    private val triggerKeyDevsL = HashSet<Int>()
    private val triggerKeyDevsR = HashSet<Int>()
    private var muted = false
    private var userPaused = false
    private var sgbMultiPad = false

    /** ゲームパッドのスティック・ハットスイッチ・アナログのトリガー */
    override fun dispatchGenericMotionEvent(event: MotionEvent): Boolean {
        lastInputEventMs = event.eventTime
        // キー経路（dispatchKeyEvent）と同じ門番：メニュー表示中は割り当ての処理へ進まない。
        // ここが無いと、アナログトリガーで届く L2（既定は早送りの入・切）・R2（押している間
        // 早送り）がメニューの裏で効き、スティック方向もゲーム側へ届いてしまう
        if (menuOpen) return super.dispatchGenericMotionEvent(event)
        if (event.isFromSource(InputDevice.SOURCE_JOYSTICK) && event.action == MotionEvent.ACTION_MOVE) {
            val x = event.getAxisValue(MotionEvent.AXIS_X) + event.getAxisValue(MotionEvent.AXIS_HAT_X)
            val y = event.getAxisValue(MotionEvent.AXIS_Y) + event.getAxisValue(MotionEvent.AXIS_HAT_Y)
            var k = 0
            if (x < -deadzone) k = k or NativeLib.KEY_LEFT
            if (x > deadzone) k = k or NativeLib.KEY_RIGHT
            if (y < -deadzone) k = k or NativeLib.KEY_UP
            if (y > deadzone) k = k or NativeLib.KEY_DOWN
            val lt = maxOf(event.getAxisValue(MotionEvent.AXIS_LTRIGGER), event.getAxisValue(MotionEvent.AXIS_BRAKE))
            val rt = maxOf(event.getAxisValue(MotionEvent.AXIS_RTRIGGER), event.getAxisValue(MotionEvent.AXIS_GAS))
            // アナログのトリガー（L2・R2 がボタンとして届かないコントローラー）：押した・離したときに割り当ての操作を行う
            val ltOn = lt > 0.5f
            val rtOn = rt > 0.5f
            if (ltOn != triggerLHeld && event.deviceId !in triggerKeyDevsL) { triggerLHeld = ltOn; keyTable[KeyEvent.KEYCODE_BUTTON_L2]?.let { runAction(it, ltOn, ltOn) } }
            if (rtOn != triggerFastHeld && event.deviceId !in triggerKeyDevsR) { triggerFastHeld = rtOn; keyTable[KeyEvent.KEYCODE_BUTTON_R2]?.let { runAction(it, rtOn, rtOn) } }
            val localLink = linked && netMode < 0 && linkCount > 1
            if ((sgbMultiPad || localLink) && event.deviceId > 0) {
                val player = multiPad.playerOf(event.deviceId)
                if (player > 0 && (!localLink || player < linkCount)) {
                    val keys = multiPad.setAxis(player, k)
                    if (localLink) NativeLib.setKeysN(player, keys) else NativeLib.setSgbKeys(player, keys)
                    return true
                }
            }
            if (k != axisKeys) {
                axisKeys = k
                pushKeys()
            }
            return true
        }
        return super.dispatchGenericMotionEvent(event)
    }

    // ---- RetroAchievements ----
    private fun showCheevos(fromKey: Boolean) {
        val text = NativeLib.raAchievementList() ?: getString(R.string.ra_not_loaded)
        val tv = TextView(this).apply {
            setText(text)
            setTextIsSelectable(true)
            val p = (16 * resources.displayMetrics.density).toInt()
            setPadding(p, p / 2, p, 0)
        }
        // 表示だけのダイアログ：閉じる（OK・戻るどちらでも）ツールメニューへ戻る
        val d = showDialog(PadDialog(this)
            .setTitle(if (NativeLib.raState() == 2) R.string.menu_cheevos_hardcore else R.string.menu_cheevos)
            .setView(android.widget.ScrollView(this).apply { addView(tv) })
            .setPositiveButton(android.R.string.ok) { _, _ -> showToolsMenu(fromKey) })
        d.setOnCancelListener { showToolsMenu(fromKey) }
    }

    /** 遊んでいる途中でセーブの種類を変え、今のセーブの中身のまま保存し直す（GBA） */
    private fun chooseSaveTypeNow(fromKey: Boolean) {
        val names = resources.getStringArray(R.array.savetype_entries)
        val values = resources.getStringArray(R.array.savetype_values)
        // 「自動」は選べない（今の種類を変えるので）
        val items = names.indices.filter { values[it] != "-1" }
        val d = showDialog(PadDialog(this)
            .setTitle(R.string.menu_change_save_type)
            .setItems(items.map { names[it] }.toTypedArray()) { _, which ->
                val v = values[items[which]]
                store.backupSave(romName)
                if (NativeLib.changeSaveType(v.toInt())) {
                    config.game.edit().putString("saveType", v).apply() // 次からもこの種類
                    Toast.makeText(this, R.string.save_type_changed, Toast.LENGTH_LONG).show()
                }
            })
        // キャンセル・戻るでは機器メニューへ戻る（選んだときは従来どおりゲームへ戻る）
        d.setOnCancelListener { showDeviceMenu(fromKey) }
    }

    // ---- スローモーション ----
    private var slowPercent = 100

    private fun setSlow(percent: Int) {
        // 実績ハードコア中はネイティブ側が速度を通常へ戻すため、効かないのに
        // 印と知らせだけが切り替わらないよう、印を変えず失敗の知らせへ倒す
        // （loadState 系の「止められたら失敗の知らせ」と同じ作法）
        if (percent < 100 && NativeLib.raState() == 2) {
            Toast.makeText(this, R.string.state_failed, Toast.LENGTH_SHORT).show()
            return
        }
        slowPercent = percent
        NativeLib.setSlowMotion(percent)
        Toast.makeText(this, if (percent >= 100) getString(R.string.slow_off) else getString(R.string.slow_on, percent), Toast.LENGTH_SHORT).show()
    }

    private fun toggleSlowMotion() = setSlow(if (slowPercent < 100) 100 else config.int("slowSpeed", 50))

    private fun chooseSlowMotion(fromKey: Boolean) {
        val values = intArrayOf(100, 75, 50, 25)
        val d = showDialog(PadDialog(this)
            .setTitle(R.string.menu_slow)
            .setItems(values.map { if (it == 100) getString(R.string.slow_off) else "$it%" }.toTypedArray()) { _, which -> setSlow(values[which]) })
        // showItems の階層の作法に合わせ、キャンセル・戻るでは本体メニューへ戻る
        // （選んだときは従来どおり、そのままゲームへ戻る）
        d.setOnCancelListener { showMainMenu(fromKey) }
    }

    // ---- ボタンの配置を変える ----
    private var padEditBar: View? = null

    /** 本体の枠（スキン）を当てはめる。通信ケーブルで 2 画面のときは使わない */
    private fun applyShell() {
        customBorder = CustomBorder.load(this, config.game.getString("customBorder", ""))
        borderView.setImageBitmap(customBorder?.bitmap)
        val gba = NativeLib.getPlatform() == 0
        // ゲームごとの選択があればそれを、無ければ全体の選択を使う（Shell.effectiveId）
        val id = Shell.effectiveId(this, config.store, romName, gba)
        pad.shellSkin = if (surface2 != null) null else Shell.load(this, id, gba)
        relayout()
    }

    private fun startPadEdit() {
        // 編集中に再び選ばれても始め直さない（始め直すと編集バーが二重に付き、
        // 控えを上書きされた先のバーは「完了」でも外せなくなる）
        if (pad.editMode) return
        if (pad.shellActive) {
            Toast.makeText(this, R.string.shell_no_edit, Toast.LENGTH_LONG).show()
            return
        }
        if (pad.collapsed) { padManual = false; updatePadCollapsed() }
        pad.editMode = true
        handler.post { NativeLib.setPaused(true) } // 配置を変えている間は止めておく
        ptSync() // 編集中はプレイ時間も数えない（ptRunning が編集中を見るようになったため、ここで区間を閉じる）
        val d = resources.displayMetrics.density
        // 縦向きは 2 段（大きさの段・ボタンの段）。長い言語でもボタンが切れないように
        val portrait = resources.configuration.orientation == android.content.res.Configuration.ORIENTATION_PORTRAIT
        val bar = LinearLayout(this).apply {
            orientation = if (portrait) LinearLayout.VERTICAL else LinearLayout.HORIZONTAL
            // 有機EL の本当の黒が効いているときは、この帯も RGB は 0 にする（薄さ CC は従来どおり）
            setBackgroundColor(if (OledBlack.isActive(this@EmulatorActivity)) 0xCC000000.toInt() else 0xCC202020.toInt())
            val p = (8 * d).toInt()
            setPadding(p, p / 2, p, p / 2)
            gravity = Gravity.CENTER_VERTICAL
        }
        val sizeRow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
        val buttonRow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.END or Gravity.CENTER_VERTICAL }
        sizeRow.addView(TextView(this).apply { setText(R.string.pad_edit_size); setTextColor(Color.WHITE) })
        sizeRow.addView(android.widget.SeekBar(this).apply {
            max = 100 // 50%〜150%
            progress = (config.int("padSize", 100) - 50).coerceIn(0, 100)
            setOnSeekBarChangeListener(object : android.widget.SeekBar.OnSeekBarChangeListener {
                override fun onProgressChanged(sb: android.widget.SeekBar, p: Int, fromUser: Boolean) {
                    pad.padScale = (p + 50) / 100f
                    global.edit().putString("padSize", (p + 50).toString()).apply()
                }
                override fun onStartTrackingTouch(sb: android.widget.SeekBar) {}
                override fun onStopTrackingTouch(sb: android.widget.SeekBar) {}
            })
        }, if (portrait) LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f) else LinearLayout.LayoutParams((160 * d).toInt(), LinearLayout.LayoutParams.WRAP_CONTENT))
        buttonRow.addView(android.widget.Button(this).apply { setText(R.string.pad_edit_reset); setOnClickListener { pad.resetLayout() } })
        buttonRow.addView(android.widget.Button(this).apply { setText(R.string.pad_edit_done); setOnClickListener { finishPadEdit() } })
        bar.addView(sizeRow, LinearLayout.LayoutParams(if (portrait) LinearLayout.LayoutParams.MATCH_PARENT else LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT))
        bar.addView(buttonRow, LinearLayout.LayoutParams(if (portrait) LinearLayout.LayoutParams.MATCH_PARENT else LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT))
        (pad.parent as ViewGroup).addView(bar, FrameLayout.LayoutParams(if (portrait) FrameLayout.LayoutParams.MATCH_PARENT else FrameLayout.LayoutParams.WRAP_CONTENT, FrameLayout.LayoutParams.WRAP_CONTENT, Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL))
        padEditBar = bar
    }

    // ---------- 音質・画質の自動：重すぎたら次から 1 段下げる ----------
    private var qualitySamples = 0
    private var qualityHeavy = 0
    private fun checkQualityLoad() {
        if (!config.bool("autoQuality", true) || fastForward || menuOpen || qualitySamples < 0) return
        NativeLib.getStatsInto(statsBuf)
        val emuUs = statsBuf[1]
        if (++qualitySamples < 10) return // 起動直後は数えない
        if (emuUs > 10000) qualityHeavy++ // 1 フレーム（16.7ms）の 6 割を超える
        if (qualitySamples >= 40) {
            // 30 秒のうち半分以上が重かったら、次から 1 段下げる（今は切り替えない。音や絵が途中で変わらないように）
            if (qualityHeavy >= 15) AutoQuality.lower(global, AutoQuality.tier(this, global))
            qualitySamples = -1
        }
    }

    // ---------- 止まったことを見つけて、理由と直し方を知らせる・自動で起動し直す（第22弾） ----------

    /** 試す設定の一覧（順番に 1 つずつ試す）。いつも同じ順になるよう、ふだんの設定から作る */
    private fun retrySteps(): List<Pair<Map<String, String>, String>> {
        val base = GameConfig(this, store, romName)
        val out = ArrayList<Pair<Map<String, String>, String>>()
        val gba = NativeLib.getPlatform() == 0
        val biosKinds = if (gba) listOf(RomStore.Bios.GBA) else RomStore.Bios.values().filter { it != RomStore.Bios.GBA }
        val haveBios = biosKinds.any { store.biosFile(it).exists() }
        val usingBios = base.bool("useBiosFile", true)
        if (haveBios) out += if (usingBios) mapOf("useBiosFile" to "0") to getString(R.string.retry_no_bios)
            else mapOf("useBiosFile" to "1") to getString(R.string.retry_bios)
        // 本物の BIOS がないとき：自由に使える BIOS・起動 ROM（Cult-of-GBA・SameBoy）で試す
        if (!haveBios && !base.bool("openBios", false)) out += mapOf("openBios" to "1") to getString(R.string.retry_open_bios)
        if (base.str("idleOptimization", "detect") != "ignore") out += mapOf("idleOptimization" to "ignore") to getString(R.string.retry_idle)
        if (gba) {
            val cur = base.game.getString("saveType", "-1") ?: "-1"
            for ((v, label) in listOf("3" to R.string.retry_save_flash, "4" to R.string.retry_save_eeprom, "1" to R.string.retry_save_sram)) {
                if (cur != v) out += mapOf("saveType" to v) to getString(label)
            }
        } else {
            val cur = base.str("gbModel", "")
            for ((v, label) in listOf("CGB" to R.string.retry_model_cgb, "DMG" to R.string.retry_model_dmg, "AGB" to R.string.retry_model_agb)) {
                if (cur != v) out += mapOf("gbModel" to v) to getString(label)
            }
        }
        if (base.str("overclock", "100").let { it.isNotEmpty() && it != "100" }) out += mapOf("overclock" to "100") to getString(R.string.retry_no_overclock)
        if (CoreSwitch.devCoreAvailable(this)) {
            // ふだんの設定から決める（安定版・開発版のどちらのプロセスで数えても同じ順になるように）
            out += if (base.str("core", "") == "dev") mapOf("core" to "stable") to getString(R.string.retry_core_stable)
                else mapOf("core" to "dev") to getString(R.string.retry_core_dev)
        }
        return out
    }

    private fun retryLabel(step: Int): String = retrySteps().getOrNull(step)?.second ?: ""

    /** 設定を 1 つ変えて、最初から起動し直す */
    private fun restartWithStep(step: Int) {
        val steps = retrySteps()
        val st = steps.getOrNull(step) ?: return
        hungNow = true // 止まったままのステートを残さない
        val next = Intent(intent).setClass(this, EmulatorActivity::class.java)
            .putExtra(EXTRA_RETRY_STEP, step)
            .putExtra(EXTRA_RETRY_KEYS, st.first.keys.toTypedArray())
            .putExtra(EXTRA_RETRY_VALS, st.first.values.toTypedArray())
        relaunchAfterClose(next)
    }

    private fun hasEnabledCheats(): Boolean {
        // 全体（マスター）がオフなら、ファイルでオンになっていても効いているチートは無い
        if (!store.cheatsMaster(romName)) return false
        val f = store.cheatFile(romName)
        return f.exists() && runCatching { CheatFile.load(f).any { it.enabled } }.getOrDefault(false)
    }

    /** チートをすべて切る（ファイルにも書く。チートの画面でまた入れられる） */
    private fun disableCheats() {
        val f = store.cheatFile(romName)
        runCatching {
            val list = CheatFile.load(f)
            list.forEach { it.enabled = false }
            CheatFile.save(f, list)
        }
        NativeLib.loadCheats("")
    }

    /** ハングの知らせを今出せないかどうか。割り込み型のお知らせの作法（btAudioTip 等と同じ）：
     * 別のダイアログ・「設定を残すか」の確認が出ている間は重ねて出さない。この確認は直接表示で
     * activeDialog に入らず menuOpen も立てないため、そちら側の歯止めだけでは重なりを塞げない。
     * あわせて、画面が表に出ていない間（裏再生中・PiP 中は ticker が回り続ける）は、見えない
     * ところで出さない（作法E：rematchOfferPending の保留と同じ）。どちらも、出せる条件が
     * 整うまで保留し、checkHang の見張りで改めて出す */
    private fun hangDialogBlocked(): Boolean =
        menuOpen || activeDialog?.isShowing == true || retryKeepDialog?.isShowing == true ||
            !lifecycle.currentState.isAtLeast(androidx.lifecycle.Lifecycle.State.RESUMED)

    private fun checkHang() {
        if (!config.bool("guardHang", true) || linked) return
        val g = NativeLib.guardPoll()
        if (g[0] == 0) {
            if (hangReported) { hangReported = false; hungNow = false; hangDialogPending = false }
            // コアが再び動き出したのにハングの知らせが出たままなら閉じる：知らせの
            // ボタン（リセット・設定を変えて再試行）は「止まっている」ことが前提で、
            // 残すと前提の崩れた操作ができてしまう。あわせて、この後に続く
            // 「設定を残すか」の確認が、まだ出ている知らせの上に重なることも防ぐ
            if (hangDialog?.isShowing == true) hangDialog?.dismiss()
            // 設定を変えて起動し直し、しばらく止まらずに動いた：この設定を残すか聞く
            // 割り込み型のお知らせの作法（btAudioTip 等と同じ）：別のダイアログが出ている
            // 間は重ねて出さない。この確認は showDialog の集約を通らない直接表示なので、
            // 重ねると相手側の管理（activeDialog と閉じ処理）からも外れてしまう。
            // ハングの知らせが出ている間も同じ：知らせ側の hangDialogBlocked がこの確認を
            // 見て重ねないのと対にし、こちらも知らせの上に重ねて出さない。
            // 画面が表に出ていない間（裏再生中・PiP 中は ticker が回り続ける）も、
            // ハング側の hangDialogBlocked と同じく見えないところでは出さない（作法E）。
            // 出せなかったときは「聞いた」印（retryAsked）も付けず、数え直しも進めずに
            // 次の見張りで改めて聞く（前面に戻ったあとの見張りで数え直しが進み、出る）
            if (retryStep >= 0 && !retryAsked && !menuOpen && activeDialog?.isShowing != true &&
                hangDialog?.isShowing != true &&
                lifecycle.currentState.isAtLeast(androidx.lifecycle.Lifecycle.State.RESUMED) &&
                g[3] != 0 && ++retryOkTicks >= 45) {
                retryAsked = true
                val label = retryLabel(retryStep)
                val d = PadDialog(this)
                    .setMessage(getString(R.string.retry_keep, label))
                    .setPositiveButton(R.string.retry_keep_yes) { _, _ ->
                        val e = config.game.edit()
                        retryOverrides.forEach { (k, v) -> e.putString(k, v) }
                        e.apply()
                        Toast.makeText(this, R.string.retry_kept, Toast.LENGTH_SHORT).show()
                    }
                    .setNegativeButton(R.string.retry_keep_no, null)
                    .show()
                // 直接表示で activeDialog には入らないため、表示中かどうかはここで持つ
                // （ハングの知らせ側が、この確認に重ねて出さないための歯止めに使う）
                retryKeepDialog = d
                d.setOnDismissListener { if (retryKeepDialog === d) retryKeepDialog = null }
            }
            return
        }
        // 保留中の知らせの出し直し（ハングは続いている）：出せる条件が整ったら、
        // 止まったときに控えた材料のまま出す。まだ出せなければ保留のまま次の見張りへ
        if (hangDialogPending) {
            if (!hangDialogBlocked()) {
                hangDialogPending = false
                showHangDialog(hangPendingCause, hangPendingPc, hangPendingAtBoot)
            }
            return
        }
        if (hangReported || menuOpen) return
        hangReported = true
        hungNow = true
        val cause = g[0]
        val sec = g[2]
        val atBoot = sec <= 60
        if (atBoot) saveHangReport(cause, g[1])
        // チートが入っていたら、まずチートを疑う（切って知らせる）
        if (hasEnabledCheats()) {
            disableCheats()
            Toast.makeText(this, R.string.hang_cheats_off, Toast.LENGTH_LONG).show()
            if (atBoot && config.bool("autoRetry", true)) {
                // 起動してすぐ：チートなしで最初からやり直す
                NativeLib.reset()
                NativeLib.guardSetEnabled(true) // 見張りを最初からやり直す
                hangReported = false
                hungNow = false
                return
            }
        } else if (atBoot && config.bool("autoRetry", true) && retrySteps().size > retryStep + 1) {
            restartWithStep(retryStep + 1)
            return
        }
        // 割り込み型のお知らせの作法：別のダイアログ・確認が出ている間と、画面が表に
        // 出ていない間は出さずに保留する（知らせた印 hangReported は付けたままなので、
        // 出し直しは上の保留の分岐が担う）。条件が整った見張りで改めて出す
        if (hangDialogBlocked()) {
            hangPendingCause = cause
            hangPendingPc = g[1]
            hangPendingAtBoot = atBoot
            hangDialogPending = true
        } else {
            showHangDialog(cause, g[1], atBoot)
        }
    }

    private fun hangCauseText(cause: Int): String = getString(when (cause) {
        NativeLib.GUARD_HALT_NO_IRQ -> R.string.hang_cause_halt
        NativeLib.GUARD_LOOP_NO_IRQ -> R.string.hang_cause_loop
        NativeLib.GUARD_BAD_JUMP -> R.string.hang_cause_jump
        NativeLib.GUARD_ILLEGAL -> R.string.hang_cause_illegal
        NativeLib.GUARD_BIOS_STUB -> R.string.hang_cause_bios
        else -> R.string.hang_cause_picture
    })

    private fun hangTips(cause: Int): String {
        val gba = NativeLib.getPlatform() == 0
        val tips = ArrayList<String>()
        store.lastPatchWarning?.let { tips += it } // パッチが別の版の ROM 用らしい（いちばん疑わしい）
        when (cause) {
            NativeLib.GUARD_BIOS_STUB -> tips += getString(R.string.hang_tip_bios)
            NativeLib.GUARD_BAD_JUMP, NativeLib.GUARD_ILLEGAL -> { tips += getString(R.string.hang_tip_rom); tips += getString(R.string.hang_tip_patch) }
            NativeLib.GUARD_LOOP_NO_IRQ -> { if (gba) tips += getString(R.string.hang_tip_save); tips += getString(R.string.hang_tip_bios) }
            NativeLib.GUARD_NO_PICTURE -> { tips += getString(R.string.hang_tip_bios); if (!gba) tips += getString(R.string.hang_tip_mbc); tips += getString(R.string.hang_tip_rom) }
            else -> { tips += getString(R.string.hang_tip_bios); if (gba) tips += getString(R.string.hang_tip_save) }
        }
        if (config.str("overclock", "100").let { it.isNotEmpty() && it != "100" }) tips += getString(R.string.hang_tip_overclock)
        if (CoreSwitch.devCoreAvailable(this)) tips += getString(R.string.hang_tip_core)
        tips += getString(R.string.hang_tip_state)
        return tips.joinToString("\n") { "・$it" }
    }

    private fun showHangDialog(cause: Int, pc: Int, atBoot: Boolean) {
        val tried = if (retryStep >= 0) "\n\n" + getString(R.string.hang_tried, retryStep + 1) else ""
        val msg = hangCauseText(cause) + "\n" + getString(R.string.hang_pc, pc) + "\n\n" + getString(R.string.hang_tips_title) + "\n" + hangTips(cause) + tried
        val b = PadDialog(this)
            .setTitle(R.string.hang_title)
            .setMessage(msg)
            .setPositiveButton(R.string.hang_reset) { _, _ -> NativeLib.reset(); NativeLib.guardSetEnabled(true) }
            .setNegativeButton(R.string.hang_ignore, null)
        val steps = retrySteps()
        if (steps.isNotEmpty() && retryStep + 1 < steps.size) {
            b.setNeutralButton(getString(R.string.hang_retry, steps[retryStep + 1].second)) { _, _ -> restartWithStep(retryStep + 1) }
        }
        val d = b.show()
        // 直接表示で activeDialog には入らないため、表示中かどうかはここで持つ
        // （retryKeepDialog と同じ作り。パネルの門番 panelInputBlocked が、
        // 知らせが出ている間はパネル入力を止めるために使う）
        hangDialog = d
        d.setOnDismissListener { if (hangDialog === d) hangDialog = null }
    }

    private fun finishPadEdit() {
        pad.editMode = false
        padEditBar?.let { (it.parent as? ViewGroup)?.removeView(it) }
        padEditBar = null
        PadLayout.save(global, pad.layoutOverrides)
        config = GameConfig(this, store, romName).also { it.overrides = retryOverrides; it.known = knownCompat }
        // ユーザーが一時停止している間は再開しない（大きな ROM の再開箇所と同じく
        // !menuOpen && !userPaused の両方を見る作法。編集中は上で戻した後なので見ない）
        if (!menuOpen && !userPaused) NativeLib.setPaused(false)
        ptSync() // 編集が終わったので、状態に合わせてプレイ時間の区間を合わせ直す
    }

    private var fastHold = false

    /** ターボ（早送り）の入・切（L2・Space・画面の ≫ ボタン） */
    private fun toggleFastForward() {
        fastForward = !fastForward
        applyFastForward()
    }

    /** 押している間だけターボ（R2・L キー） */
    private fun setFastHold(on: Boolean) {
        if (fastHold == on) return
        fastHold = on
        applyFastForward()
    }

    private fun applyFastForward() {
        val speed = config.int("turboSpeed", 99) // 99 = できるだけ速く
        NativeLib.setFastForward(if (fastForward || fastHold) speed else 0)
        // 早送りの入り・切りは画面に出さない（RetroArch と同じ）
    }

    /** 一時停止の切り替え（P キーなど。メニューは出さない） */
    private fun toggleUserPause() {
        userPaused = !userPaused
        // 共有の一時停止判定（userPaused || menuOpen）にパッド配置の編集中も加える
        // （編集中に切り替えても、編集が終わるまでは止めたままにする）
        NativeLib.setPaused(userPaused || menuOpen || pad.editMode)
        ptSync()
    }

    /** ステートのセーブ・ロードのボタン（キー）：今のスロットへ（メニューの「ステートのスロット」で選ぶ） */
    private fun quickState(save: Boolean) = if (save) saveSlot(stateSlot) else loadSlot(stateSlot)

    /** 電池セーブが空・壊れているように見える：中身のあるバックアップから戻すか聞く */
    private fun offerSaveRepair(backup: File) {
        val when_ = backup.nameWithoutExtension.let { n ->
            runCatching { java.text.SimpleDateFormat("yyyy/MM/dd HH:mm", java.util.Locale.JAPAN).format(java.text.SimpleDateFormat("yyyyMMdd_HHmmss", java.util.Locale.JAPAN).parse(n)!!) }.getOrDefault(n)
        }
        // 起動時のほかの確認（askLoadResumeState 等）と同じ作法：menuOpen を立ててから
        // 出す。立てないと、直後の onResume や大きな ROM の再開ブロックが
        // 「メニューは開いていない」と判断して、ダイアログが出たまま裏で再開してしまう。
        // 閉じれば showDialog の閉じ処理が closeMenu で再開する
        menuOpen = true
        NativeLib.setPaused(true)
        ptSync()
        showDialog(PadDialog(this)
            .setTitle(R.string.save_repair_title)
            .setMessage(getString(R.string.save_repair_message, when_))
            .setPositiveButton(R.string.save_repair_yes) { _, _ ->
                val ok = runCatching { NativeLib.restoreSaveData(backup.readBytes()) }.getOrDefault(false)
                val restored = ok && store.restoreBackup(romName, backup)
                Toast.makeText(this, if (restored) R.string.save_repair_done else R.string.save_import_failed, Toast.LENGTH_LONG).show()
                if (!menuOpen) NativeLib.setPaused(false)
            }
            .setNegativeButton(R.string.save_repair_no) { _, _ -> if (!menuOpen) NativeLib.setPaused(false) })
    }

    /** ステートに、今のゲームの版（CRC とパッチ）を書き添える */
    private fun markStateVersion(file: File) {
        StateVersion.write(file, NativeLib.getRomCrc(), patchNames, if (runsDevCore) "dev" else "stable")
        // どの設定（機種・色づけ・枠など）で作ったステートか書き添える。今の設定は起動したときのもの（途中で変えても、起動し直すまでは前のまま）
        bootSig?.let { sig -> runCatching { sigFile(file).writeText(sig) } }
    }

    private fun sigFile(state: File) = File(state.path + ".cfgsig")

    /*
     * v1.11.12：設定がゲームに届いているかの確かめ。
     *   起動し直さないと変わらない設定：ゲームの動き方そのもの（機種・GBC の色づけ・白黒の色・スーパーゲームボーイの枠・BIOS・セーブの種類など）。
     *     mGBA はゲームを始めるときにしか読まないうえ、ステートには機種や色まで入っているので、続きから始めると前の設定に戻る。
     *   その場で変えられる設定：色の式・色の仕上げ・音の加工（ここで送り直す）。
     */
    private val restartKeys = setOf(
        "gb.model", "sgb.model", "cgb.model", "cgb.hybridModel", "cgb.sgbModel", "sgb.borders", "gb.colors", "useBios", "skipBios",
        "gba.audioHle", "gba.forceGbp", "idleOptimization",
        "android.gbPalette", "android.sgbBorderAny", "android.cgbColorize", "android.savetype", "android.gbMbc", "android.flashId",
        "android.hardware", "android.rtcMode", "android.overclock", "android.idleLoop", "android.gbSramMax", "android.gbRamInit",
        "android.gbaRamInit", "android.mirroring", "android.vbaBugCompat", "android.gbaPrefetch", "android.noHaltBug",
        "android.romPad", "android.repairHeader")
    private val liveKeys = setOf(
        "android.colorTarget", "android.colorFormula", "android.colorTone")

    private fun cfgPairs(c: GameConfig): List<Pair<String, String>> = runCatching {
        val (k, v) = c.nativeConfig(bootGameCode, bootRefresh)
        k.indices.map { k[it] to v[it] }
    }.getOrDefault(emptyList())

    private fun restartSig(c: GameConfig): String =
        cfgPairs(c).filter { it.first in restartKeys }.toMap().toSortedMap().entries.joinToString("\n") { "${it.key}=${it.value}" }

    private fun liveValues(c: GameConfig): Map<String, String> = cfgPairs(c).filter { it.first in liveKeys }.toMap()

    /** 設定画面から戻ったとき：その場で変えられるものは反映し、起動し直しが要るものは知らせる */
    private fun checkSettingsChanged() {
        if (!loaded || bootSig == null) return
        val live = liveValues(config)
        val changed = live.filter { liveCfg[it.key] != it.value }
        if (changed.isNotEmpty()) {
            NativeLib.applyLive(changed.keys.toTypedArray(), changed.values.toTypedArray())
            liveCfg = live
        }
        val sig = restartSig(config)
        if (sig == promptedSig) return
        promptedSig = sig
        if (sig == bootSig) return // 元に戻した
        if (linked || netMode >= 0) {
            Toast.makeText(this, R.string.settings_need_restart_link, Toast.LENGTH_LONG).show()
            return
        }
        // v1.14.1：聞かずに、ゲームを一度終了して同じゲームを起動し直す（リセットだけでは機種を変えたときに止まることがある）
        NativeLib.setPaused(true)
        restartForSettings()
    }

    /** 新しい設定で起動し直す（続きのステートは読まず、ゲーム内のセーブ＝電池セーブから） */
    private fun restartForSettings() {
        hungNow = true // 前の設定のままのステートを、続きとして書き直さない
        relaunchAfterClose(Intent(intent).setClass(this, EmulatorActivity::class.java).putExtra(EXTRA_FRESH_SETTINGS, true))
    }

    /*
     * v1.14.1：ゲームを一度きちんと終了してから、同じゲームを起動し直す。
     * 前は新しい画面を先に開いていて、前のゲームを閉じ終わる前に次のゲームを読み込み始め、
     * 機種（SGB・GBA など）を変えたときに止まることがあった。閉じ終わって（onDestroy のあと）から開く
     */
    private var relaunchIntent: Intent? = null
    private fun relaunchAfterClose(next: Intent, toastRes: Int? = R.string.settings_relaunching) {
        relaunchIntent = next
        if (toastRes != null) Toast.makeText(this, toastRes, Toast.LENGTH_SHORT).show()
        finish()
    }

    /** 起動したとき：前回の続きが、変える前の設定で作られていた */
    private fun askResumeOldSettings(auto: File) {
        menuOpen = true
        NativeLib.setPaused(true)
        ptSync()
        showDialog(PadDialog(this)
            .setTitle(R.string.settings_old_state_title)
            .setMessage(R.string.settings_old_state_msg)
            .setPositiveButton(R.string.settings_old_state_new) { _, _ ->
                Toast.makeText(this, R.string.settings_restarted, Toast.LENGTH_LONG).show()
            }
            .setNegativeButton(R.string.settings_old_state_resume) { _, _ ->
                if (NativeLib.loadState(auto.absolutePath)) Toast.makeText(this, R.string.resumed, Toast.LENGTH_SHORT).show()
                // 続きのほうを選んだ：このあいだは前の設定のまま。次に起動し直すまで聞かない
                promptedSig = restartSig(config)
                // ここから遊びが始まる：セッション中心を回答の直前までの平均に固定する
                if (kirbyCentre.freeze()) logKirbyCentreFixed("resume")
                if (kirbyPhone.freeze()) logKirbyPhoneCentreFixed("resume")
            }
            .setCancelable(false))
    }

    /** 第29弾：ステートを読む。読めず、別の版（安定版・開発版）で作られたものなら、その版で起動し直して読むか聞く */
    private fun loadStateOrSwitch(file: File, slotLabel: String) {
        val ok = NativeLib.loadState(file.absolutePath)
        if (ok) {
            Toast.makeText(this, slotLabel, Toast.LENGTH_SHORT).show()
            return
        }
        val made = StateVersion.read(file)?.core
        val mine = if (runsDevCore) "dev" else "stable"
        if (made == null || made == mine || !CoreSwitch.devCoreAvailable(this) || linked || netMode >= 0) {
            Toast.makeText(this, R.string.state_failed, Toast.LENGTH_SHORT).show()
            return
        }
        // クイックロード（割り当てキー・パネル）から来たときはメニューが開いておらず、
        // ゲームが進み続けている。確認ダイアログを出している間は止めておく
        // （importState と同じ作法。ダイアログが閉じれば、showDialog の閉じ処理が
        // closeMenu で再開する。メニュー経由では menuOpen が立っているため何もしない）
        if (!menuOpen) {
            menuOpen = true
            NativeLib.setPaused(true)
            ptSync()
        }
        showDialog(PadDialog(this)
            .setTitle(R.string.state_core_title)
            .setMessage(getString(R.string.state_core_message, getString(if (made == "dev") R.string.core_dev_name else R.string.core_stable_name)))
            .setPositiveButton(R.string.state_core_restart) { _, _ ->
                startActivity(Intent(intent).setClass(this, if (made == "dev") EmulatorDevActivity::class.java else EmulatorActivity::class.java)
                    .putExtra(EXTRA_FORCE_CORE, made).putExtra(EXTRA_LOAD_STATE, file.absolutePath))
                finish()
            }
            .setNegativeButton(android.R.string.cancel, null))
    }

    /** 別の版（パッチ）で作られたステートなら、読み込む前に確かめる */
    private fun confirmStateVersion(file: File, load: () -> Unit) {
        val crc = NativeLib.getRomCrc()
        val old = StateVersion.differs(file, crc)
        if (old == null) {
            load()
            return
        }
        val none = getString(R.string.state_version_no_patch)
        // クイックロード（割り当てキー・パネル）から来たときはメニューが開いておらず、
        // ゲームが進み続けている。確認ダイアログを出している間は止めておく
        // （importState と同じ作法。ダイアログが閉じれば、showDialog の閉じ処理が
        // closeMenu で再開する。メニュー経由では menuOpen が立っているため何もしない）
        if (!menuOpen) {
            menuOpen = true
            NativeLib.setPaused(true)
            ptSync()
        }
        showDialog(PadDialog(this)
            .setTitle(R.string.state_version_title)
            .setMessage(getString(R.string.state_version_mismatch, StateVersion.describe(old.patches, old.crc, none), StateVersion.describe(patchNames, crc, none)))
            .setPositiveButton(R.string.state_load_anyway) { _, _ -> load() }
            .setNegativeButton(android.R.string.cancel, null))
    }

    private fun saveThumb(slot: Int) {
        NativeLib.getScreenshot()?.let { store.writePng(store.stateThumb(romName, slot), it, NativeLib.getVideoWidth(), NativeLib.getVideoHeight()) }
    }

    // ---------- Lua スクリプト・GDB・モバイルアダプタ ----------

    private fun showScriptMenu(fromKey: Boolean) {
        val items = ArrayList<Pair<String, () -> Unit>>()
        items += getString(R.string.script_load) to { pickScript.launch(arrayOf("*/*")) }
        val last = config.game.getString("lastScript", null)?.let(::File)
        if (last != null && last.exists()) items += getString(R.string.script_reload, last.name) to {
            val ok = NativeLib.loadScript(last.absolutePath)
            Toast.makeText(this, if (ok) getString(R.string.script_loaded, last.name) else getString(R.string.script_failed), Toast.LENGTH_LONG).show()
            if (ok) scriptOverlay.visibility = View.VISIBLE
        }
        items += getString(R.string.script_console) to { showScriptConsole(fromKey) }
        items += getString(if (scriptOverlay.visibility == View.VISIBLE) R.string.script_overlay_hide else R.string.script_overlay_show) to {
            scriptOverlay.visibility = if (scriptOverlay.visibility == View.VISIBLE) View.GONE else View.VISIBLE
        }
        if (NativeLib.isScriptRunning()) items += getString(R.string.script_stop) to {
            NativeLib.stopScripts()
            scriptOverlay.text = ""
            scriptOverlay.visibility = View.GONE
        }
        val d = showDialog(PadDialog(this)
            .setTitle(R.string.menu_script)
            .setItems(items.map { it.first }.toTypedArray()) { _, which -> items[which].second() })
        // キャンセル・戻るではツールメニューへ戻る（選んだときは従来どおりゲームへ戻る）
        d.setOnCancelListener { showToolsMenu(fromKey) }
    }

    private fun showScriptConsole(fromKey: Boolean) {
        val text = TextView(this).apply {
            typeface = android.graphics.Typeface.MONOSPACE
            textSize = 12f
            setTextIsSelectable(true)
            val p = (12 * resources.displayMetrics.density).toInt()
            setPadding(p, p, p, p)
            text = NativeLib.getScriptOutput(false).ifEmpty { getString(R.string.script_no_output) }
        }
        // 表示だけのダイアログ：閉じる（ボタン・戻るどちらでも）スクリプトメニューへ戻る
        val d = showDialog(PadDialog(this)
            .setTitle(R.string.script_console)
            .setView(android.widget.ScrollView(this).apply { addView(text) })
            .setPositiveButton(R.string.mem_close) { _, _ -> showScriptMenu(fromKey) })
        d.setOnCancelListener { showScriptMenu(fromKey) }
    }

    private fun toggleGdb(fromKey: Boolean) {
        if (NativeLib.isGdbActive()) {
            NativeLib.stopGdb()
            Toast.makeText(this, R.string.gdb_stopped, Toast.LENGTH_SHORT).show()
            return
        }
        val port = 2345
        if (NativeLib.startGdb(port)) {
            // 完了の表示だけのダイアログ：閉じる（OK・戻るどちらでも）ツールメニューへ戻る
            val d = showDialog(PadDialog(this)
                .setTitle(R.string.menu_gdb_start)
                .setMessage(getString(R.string.gdb_started, NetUtil.localIp() ?: "?", port))
                .setPositiveButton(android.R.string.ok) { _, _ -> showToolsMenu(fromKey) })
            d.setOnCancelListener { showToolsMenu(fromKey) }
        } else {
            Toast.makeText(this, R.string.gdb_failed, Toast.LENGTH_LONG).show()
        }
    }

    private fun showMobileNumbers(numbers: String, fromKey: Boolean) {
        val parts = numbers.split('\n')
        val mine = parts.getOrNull(0).orEmpty().ifEmpty { getString(R.string.mobile_none) }
        val peer = parts.getOrNull(1).orEmpty().ifEmpty { getString(R.string.mobile_none) }
        // 表示だけのダイアログ：閉じる（OK・戻るどちらでも）機器メニューへ戻る
        val d = showDialog(PadDialog(this)
            .setTitle(R.string.menu_mobile)
            .setMessage(getString(R.string.mobile_numbers, mine, peer))
            .setPositiveButton(android.R.string.ok) { _, _ -> showDeviceMenu(fromKey) })
        d.setOnCancelListener { showDeviceMenu(fromKey) }
    }

    // ---------- 互換性 ----------

    /**
     * 差し替えのあと：新しいゲームに合わせて、起動時と同じ準備をやり直す。
     * コアの実行状態（メモリ・実行位置。バグ技が要するもの）には触れない。
     * 直すのはアプリ側の周辺機器まわり（センサー・画面の向き・カメラ・設定）だけ。
     * コア側の設定（機種・セーブの種類など）は起動時にしか読まれないため対象外
     * （差し替えではネイティブ側が、新しいゲームの内蔵表の既定を合わせている）
     */
    private fun reSetupForSwappedGame(romFile: File) {
        // 前のゲームのセンサー・カメラを止める（太陽カメラは stopSensors の中で止まる）
        stopSensors()
        stopCamera()
        cameraAsked = false
        cameraPicture = null
        useFrontCamera = false
        solarAsked = false
        // 新しいゲームの互換性情報と設定を読み直す（起動時・再開時と同じ作り方）
        knownCompat = runCatching { CompatTable.lookup(this, romFile) }.getOrDefault(emptyMap())
        config = GameConfig(this, store, romName).also { it.overrides = retryOverrides; it.known = knownCompat }
        // 差し替え後のコアが持っている周辺機器（新しいカートリッジのもの）を読み直す
        hardware = NativeLib.getHardware()
        tiltForGba = NativeLib.getPlatform() == 0
        computeBootInfo(romFile)
        // 設定の署名も新しいゲームに合わせる（合わせないと、設定画面から戻ったときに
        // 「設定が変わった」と誤判定して、変えていないのに起動し直してしまう）
        bootSig = restartSig(config)
        promptedSig = bootSig
        liveCfg = liveValues(config)
        sensorLockOrientation = -1 // 固定する向きは、新しいゲームで記録し直す
        kirbyCentre.reset() // 差し替え＝新しいゲーム：セッション中心は取り直す
        kirbyPhone.reset()
        lastPhoneCounts = 0 to 0
        // 止まった印も戻す：前のゲームで立ったままだと、差し替え先の正常なゲームでも
        // 終了時・定期の自動ステート保存が止まったままになる
        hungNow = false
        // 実績も新しいゲームで作り直す：起動時は raState を見て作るが、差し替えでは
        // 作り直しが無く、対象外から対象への差し替えで通知もメニュー項目も出なかった。
        // ネイティブ側は差し替えで実績を読み直しているので、それに合わせる
        cheevos?.close()
        cheevos = if (NativeLib.raState() > 0) Cheevos(this) else null
        // メニューの選択位置の記録も消す：記録のキーにゲームの区別が無く、
        // 差し替え後のゲームでは項目の顔ぶれが違うため、残すと前のゲームで
        // 覚えた位置からメニューが始まってしまう
        menuPositions.clear()
        menuViewTops.clear()
        menuPositionLabels.clear()
        // パッチ関係の情報も新しいゲームに合わせる：差し替えはパッチを当てていない
        // 素のファイルで起動する（prepareForLaunchVerified）ため、当てたパッチは無し、
        // 警告も無しに戻す。残すと、ステートの書き添え（markStateVersion）・版確認
        // ダイアログの「今のゲーム」側の表示・ハング時の助言に、前のゲームの
        // パッチの名前や警告が混ざる
        patchNames = emptyList()
        store.lastPatchWarning = null
        applySettings()
        startSensors()
        showCompatWhy()
    }

    /**
     * ファイルの見出しが、その機種の ROM として最低限の形をしているか。
     * ネイティブの差し替えが読み込みを試みるかどうかを Kotlin 側で見分けるために
     * 使う（GBA は 0xB2 の固定値、GBは見出し範囲の検証値）。これを通らない
     * ファイルでは、ネイティブ側は読み込みを始めず、前の ROM も残る
     */
    private fun romHeaderMatchesPlatform(file: java.io.File, gba: Boolean): Boolean = runCatching {
        java.io.RandomAccessFile(file, "r").use { raf ->
            if (gba) {
                raf.length() > 0xB2 && run { raf.seek(0xB2L); raf.read() == 0x96 }
            } else {
                if (raf.length() < 0x150) return@use false
                raf.seek(0x134L)
                var chk = 0
                for (i in 0x134..0x14C) chk = chk - raf.read() - 1
                (chk and 0xFF) == raf.read()
            }
        }
    }.getOrDefault(false)

    /**
     * 同期が終わっていないゲームへの差し替えは、ほかの起動経路
     * （MainActivity の withSyncLaunchWarning）と同じ判定・同じ文言で、
     * 差し替える前に知らせる。「遊ぶ」で [proceed] を呼び、止めた場合は
     * 差し替えを行わない。知らせが要らないときはそのまま呼ぶ。
     */
    private fun withSyncLaunchWarning(romName: String, proceed: () -> Unit) {
        val kind = SyncExtra.launchWarningKind(this, store, romName)
        if (kind != null) {
            val messageRes = if (kind == SyncState.GameSync.CONFLICT)
                R.string.sync_launch_warn_conflict_message
            else R.string.sync_launch_warn_message
            showDialog(PadDialog(this)
                .setTitle(R.string.sync_launch_warn_title)
                .setMessage(getString(messageRes, store.displayTitle(romName)))
                .setPositiveButton(R.string.sync_launch_warn_play) { _, _ -> proceed() }
                .setNegativeButton(android.R.string.cancel, null))
        } else proceed()
    }

    /** 電源を入れたままカートリッジを差し替える（同じ機種のゲームから選ぶ） */
    private fun chooseCartridge(fromKey: Boolean) {
        val gba = NativeLib.getPlatform() == 0
        val candidates = store.listRoms().filter { (it.extension in setOf("gba", "agb", "mb")) == gba && it.name != romName }
        // 候補が無いときは、題名とキャンセルだけの空のダイアログを出さず、知らせて終わる
        // （知らせ方はこの画面の作法に合わせ、差し替えの成否と同じ Toast）
        if (candidates.isEmpty()) {
            Toast.makeText(this, R.string.swap_failed, Toast.LENGTH_LONG).show()
            return
        }
        // 差し替えの本体（候補が決まった後の用意と差し替え）。クリック処理からは、
        // ほかの起動経路と同じ同期の起動警告を通してから呼ばれる
        fun startSwap(entry: RomStore.RomEntry) {
            Thread {
                val f = store.prepareForLaunchVerified(entry)
                // 差し替え先のセーブの取り込みは、起動時（loadGameAndFinish）と
                // 同じ順序・同じ条件で通す：フォルダのゲームはその場所のセーブを
                // 先に読み込み、PC 共有フォルダのほうが新しければ取り込み、
                // ほかのエミュレーターのセーブの自動取り込みと、プロファイル
                // 切り替えの帳簿合わせも、セーブを読む前に済ませる。
                // これが無いと、共有側の新しいセーブを取り込まずに遊び始め、
                // 後の書き出しが共有側の進行を上書きしてしまう。
                // （別のセーブを選択中のゲームでは、そのセーブだけを使うので触らない）
                val origSel = f != null && store.isOriginalSaveSelected(entry.name)
                var swappedSyncIn = false
                var swappedImport: String? = null
                if (f != null && origSel) {
                    if (entry.uri != null) FolderSave.syncAtLaunch(applicationContext, store, entry)
                    swappedSyncIn = SaveSync.syncIn(applicationContext, entry.name, store.saveFile(entry.name))
                    swappedImport = store.autoImportSave(entry.name)
                    store.recoverSaveProfileSwitch(entry.name)
                }
                runOnUiThread {
                    // 用意している間に画面が閉じていたら、差し替えも知らせもしない（閉じた後のネイティブ呼び出しを防ぐ）
                    if (isFinishing || isDestroyed) return@runOnUiThread
                    if (f == null) {
                        Toast.makeText(this, R.string.load_failed, Toast.LENGTH_LONG).show()
                        return@runOnUiThread
                    }
                    store.backupSave(entry.name)
                    // 取り込みが起きたことは、起動時と同じ知らせで出す
                    if (swappedSyncIn) Toast.makeText(this, R.string.save_sync_in, Toast.LENGTH_SHORT).show()
                    swappedImport?.let { Toast.makeText(this, getString(R.string.other_save_imported, it), Toast.LENGTH_LONG).show() }
                    // 差し替え前のゲーム（フォルダのゲーム）のセーブは、その場所へ書き戻す
                    val oldEntry = folderGameEntry
                    val oldData = if (oldEntry != null) runCatching { NativeLib.getSaveData() }.getOrNull() else null
                    val ok = NativeLib.swapCartridge(f.absolutePath, store.saveFile(entry.name).absolutePath)
                    if (ok) {
                        folderGameEntry = if (entry.uri != null) entry else null
                        if (oldEntry != null && oldData != null) {
                            val app = applicationContext
                            // 差し替え前のゲームで別のセーブを選択中なら、そのセーブへだけ書き戻す。
                            // 最初のセーブのときは、終了時（onPause）と同じく
                            // PC 共有フォルダへの書き出しも行う（従来はフォルダ側の
                            // 書き戻しだけで、共有フォルダへ出ていなかった）
                            if (store.isOriginalSaveSelected(oldEntry.name)) {
                                if (SaveSync.folder(app) != null) {
                                    Thread { SaveSync.syncOut(app, oldEntry.name, oldData) }.apply { isDaemon = true }.start()
                                }
                                Thread { FolderSave.writeBack(app, oldEntry, oldData) }.apply { isDaemon = true }.start()
                            } else {
                                Thread { store.writeSelectedSaveData(oldEntry.name, oldData) }.apply { isDaemon = true }.start()
                            }
                        }
                        // これからのセーブ・ステート・チートは差し替えたゲームのものにする
                        romName = entry.name
                        // rom フィールドも差し替え先のファイルへ合わせる（合わせないと、
                        // 大きなROM判定・コンパニオンの判定と開始が、前のゲームのファイルで動く）
                        rom = f
                        runningRomName = romName // コアがメモリに持っているセーブも、新しいゲームのものになった
                        syncRunningRecord(applicationContext) // 棚（別プロセス）の歯止め用に、控えへも反映する
                        NativeLib.loadCheats(store.cheatLoadPath(romName))
                        // センサー・画面の向き・カメラ・設定を、新しいゲームに合わせて準備し直す
                        reSetupForSwappedGame(f)
                        // 下画面コンパニオンも差し替えたゲーム用に準備し直す
                        companionStartedFor = null
                        companionStartFor(f, entry.name)
                        // 下画面パネルの構成（項目・長押し・コンパニオン選択肢）も
                        // 差し替えたゲームに合わせ直す（差し替えは同じ画面の中で
                        // 完結し onResume が走らないため、ここで同期しないと
                        // パネルが前のゲームの構成のままになる）
                        syncPanelScreen()
                        Toast.makeText(this, getString(R.string.swap_done, store.displayTitleNoExt(entry.name)), Toast.LENGTH_LONG).show()
                    } else {
                        // 差し替えの読み込みは、失敗でもネイティブ側で前の ROM が
                        // 降ろされてしまう（loadROM が成否判定の前に前の ROM を
                        // 降ろす作りのため）。見出しの照合を通るファイルだった
                        // 場合は読み込みが試みられたはずなので、前のゲームを
                        // 読み直して戻す（実行途中の状態は戻らないが、前の
                        // ゲームのセーブから遊べる状態には戻る）。見出しの
                        // 照合を通らないファイルでは読み込み自体が始まらず
                        // 前の ROM が残っているため、その場合は触らない
                        if (romHeaderMatchesPlatform(f, gba)) {
                            runCatching { NativeLib.swapCartridge(rom.absolutePath, store.saveFile(romName).absolutePath) }
                        }
                        Toast.makeText(this, R.string.swap_failed, Toast.LENGTH_LONG).show()
                    }
                }
            }.start()
        }
        val d = showDialog(PadDialog(this)
            .setTitle(R.string.menu_swap_cart)
            .setItems(candidates.map { store.displayTitleNoExt(it.name) }.toTypedArray()) { _, which ->
                val entry = candidates[which]
                // 差し替えも、ほかの起動経路と同じく同期の起動警告を通す
                // （警告で止めた場合は差し替えを行わない）
                withSyncLaunchWarning(entry.name) { startSwap(entry) }
            }
            // キャンセル・戻るでは機器メニューへ戻る（ほかの機器メニューの子ダイアログと同じ作法。
            // ボタンのタップでは OnCancelListener が呼ばれないので、ボタンにも同じ戻り先を持たせる）
            .setNegativeButton(android.R.string.cancel) { _, _ -> showDeviceMenu(fromKey) })
        d.setOnCancelListener { showDeviceMenu(fromKey) }
    }

    /** 動作の記録を見て、うまく動かない理由と直し方を挙げる */
    private fun showDiagnosis(fromKey: Boolean) {
        val lines = Diagnose.run(this, NativeLib.getLog(), NativeLib.getPlatform() == 0).toMutableList()
        // 電池セーブの大きさと、今のセーブの種類の設定が合っているか
        if (NativeLib.getPlatform() == 0) {
            val save = store.saveFile(romName)
            val guess = if (save.exists()) Diagnose.saveTypeBySize(save.length()) else null
            val set = config.game.getString("saveType", "-1") ?: "-1"
            if (guess != null && set != "-1" && set != guess.first) {
                lines.add(0, getString(R.string.diag_save_mismatch, getString(guess.second)))
            }
        }
        val lag = NativeLib.getLagFrames()
        if (lag >= 30) lines += getString(R.string.diag_lag, lag)
        // 表示だけのダイアログ：閉じる（OK・戻るどちらでも）ヘルプメニューへ戻る（実績と同じ作法）
        val d = showDialog(PadDialog(this)
            .setTitle(R.string.menu_diagnose)
            .setMessage(lines.joinToString("\n\n") { "・$it" })
            .setPositiveButton(android.R.string.ok) { _, _ -> showHelpMenu(fromKey) }
            // ログは別ダイアログ（ヘルプの「ログ」と同じ流儀）：診断のダイアログの閉じ処理で
            // ゲームが再開しないよう、メニュー側は閉じた扱いにせず、閉じたときに closeMenu する
            .setNeutralButton(R.string.diag_open_log) { _, _ -> activeDialog = null; LogDialog.show(this) { closeMenu() } })
        d.setOnCancelListener { showHelpMenu(fromKey) }
    }

    /** はじめて起動したゲームに、おすすめ設定があれば聞く */
    private fun offerRecommendations(romFile: File) {
        if (config.game.getBoolean("recommendAsked", false)) return
        val items = Recommend.find(romFile).filter { item ->
            when (val v = item.value) {
                is Boolean -> config.game.getBoolean(item.key, false) != v
                else -> config.game.getString(item.key, null) != v.toString()
            }
        }
        config.game.edit().putBoolean("recommendAsked", true).apply()
        if (items.isEmpty()) return
        val game = romName.substringBeforeLast(".")
        // 起動時のほかの確認（askLoadResumeState 等）と同じ作法：menuOpen を立てて止め、
        // showDialog の集約を通して出す。直接 .show() すると一時停止も activeDialog への
        // 登録もなく、直後の onResume が裏で再開してしまう
        menuOpen = true
        NativeLib.setPaused(true)
        ptSync()
        showDialog(PadDialog(this)
            .setTitle(getString(R.string.rec_title, game))
            .setMessage(getString(R.string.rec_message, game, items.joinToString("\n\n") { "・" + getString(it.label) }))
            .setPositiveButton(R.string.rec_apply) { _, _ ->
                val e = config.game.edit()
                items.forEach { item ->
                    when (val v = item.value) {
                        is Boolean -> e.putBoolean(item.key, v)
                        else -> e.putString(item.key, v.toString())
                    }
                }
                e.apply()
                Toast.makeText(this, R.string.rec_applied, Toast.LENGTH_LONG).show()
            }
            .setNegativeButton(R.string.rec_skip, null))
    }

    // ---------- 写真・録画・操作の記録 ----------

    private fun takeScreenshot() {
        val px = NativeLib.getScreenshot() ?: return
        val w = NativeLib.getVideoWidth()
        val h = NativeLib.getVideoHeight()
        // 整数倍で拡大して保存（ドットがくずれない）。「画面に合わせる」は画面の短い辺に収まるいちばん大きい倍率
        val scale = when (val s = config.str("screenshotScale", "2")) {
            "auto" -> {
                val dm = resources.displayMetrics
                (minOf(dm.widthPixels, dm.heightPixels) / minOf(w, h).coerceAtLeast(1)).coerceIn(1, 10)
            }
            else -> s.toIntOrNull()?.coerceIn(1, 10) ?: 2
        }
        // ファイル名は「ゲーム名（表示名）＋日時」。表示名が無いときは従来どおりファイル名になる
        val name = MediaSaver.fileNamePart(store.displayTitleNoExt(romName)) + "_" + MediaSaver.stamp()
        // 画面写真は上の画面（ゲーム画面）だけを撮る（2026-12-17 ユーザー指示。2画面端末でも下画面は入れない。
        // 上下2画面を1枚にする機能は同日のユーザー指示で完全に廃止し、合成とパネル撮影のヘルパーも削除済み）。
        // 設定がオンならゲーム名と日時を隅に焼き込む。オフのときは、今までどおりの撮り方
        // （savePng に画素をそのまま渡す）を変えない
        val stampOn = config.bool("screenshotStamp", false)
        val where = if (!stampOn) {
            MediaSaver.savePng(this, name, px, w, h, scale)
        } else {
            var bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
            bmp.setPixels(px.map { it or (0xFF shl 24) }.toIntArray(), 0, w, 0, 0, w, h)
            if (scale > 1) bmp = Bitmap.createScaledBitmap(bmp, w * scale, h * scale, false)
            MediaSaver.drawStamp(bmp, store.displayTitleNoExt(romName), java.util.Date())
            MediaSaver.saveBitmap(this, name, bmp)
        }
        Toast.makeText(this, if (where != null) getString(R.string.screenshot_saved, where) else getString(R.string.screenshot_failed), Toast.LENGTH_LONG).show()
    }

    private fun startRecording() {
        // 一時ファイル名は録画ごとに変える。前の録画の停止の後始末（保存写し）が裏で残っている間に
        // 次の録画を始めても、同じファイルを掴み合わないようにするため
        val f = File(cacheDir, "record_" + System.currentTimeMillis() + ".mp4")
        // 落ちたときなどに残った古い一時ファイルはここで掃除する（後始末中のものは除く）
        val finalizing = recordFinalizingFile
        cacheDir.listFiles()?.forEach { old ->
            if (old.name.startsWith("record") && old.name.endsWith(".mp4") && old != f && old != finalizing) old.delete()
        }
        val r = ScreenRecorder(f, NativeLib.getVideoWidth(), NativeLib.getVideoHeight())
        NativeLib.setFrameReadback(true)
        if (r.start()) {
            recorder = r
            recordFile = f
            // 用意（エンコーダーと muxer の構成）は裏のスレッドで非同期に行われるため、開始の知らせは用意の成否が
            // 確定してから出す。用意に失敗した場合は録画中にはせず、既存の失敗の知らせを出す
            // （前は用意の前に「録画開始」と出て、失敗に気付くのは停止操作の時点だった）
            Thread {
                val ok = r.awaitPrepared(5000)
                runOnUiThread {
                    if (recorder !== r) return@runOnUiThread // その間に停止されていたら、停止側の処理に任せる
                    if (ok) {
                        Toast.makeText(this, R.string.record_started, Toast.LENGTH_SHORT).show()
                    } else {
                        recorder = null
                        recordFile = null
                        r.stop()
                        NativeLib.setFrameReadback(false)
                        f.delete()
                        Toast.makeText(this, getString(R.string.record_failed, r.error ?: ""), Toast.LENGTH_LONG).show()
                    }
                }
            }.start()
        }
    }

    private fun stopRecording() {
        val r = recorder ?: return
        recorder = null
        NativeLib.setFrameReadback(false)
        val f = recordFile
        recordFile = null
        if (f == null) {
            // 一時ファイルが無い場合は保存するものが無いため、ワーカーを止めるだけ裏で行う
            Thread { r.stop() }.start()
            return
        }
        // 後始末（ワーカー合流は最大3秒、保存写しは動画ファイル全体）は裏のスレッドへ移す。
        // UI スレッドで同期実行すると、録画を止めるたびに画面が塞がっていた。
        // 保存先の名前は従来どおり停止時点のもので組み立てる
        val name = MediaSaver.fileNamePart(store.displayTitleNoExt(romName)) + "_" + MediaSaver.stamp() + ".mp4"
        val ctx = applicationContext
        recordFinalizingFile = f
        Thread {
            r.stop()
            val err = r.error
            val where = if (err == null && f.length() > 0) MediaSaver.saveFile(ctx, f, name, "video/mp4", android.os.Environment.DIRECTORY_MOVIES) else null
            f.delete()
            if (recordFinalizingFile == f) recordFinalizingFile = null
            // 結果の知らせだけを画面へ戻す。画面が終わりかけているとき（onDestroy 経由など）は出さないが、
            // 保存自体は applicationContext で行うため画面の寿命に依存せず完了する
            runOnUiThread {
                if (isFinishing || isDestroyed) return@runOnUiThread
                Toast.makeText(this, if (where != null) getString(R.string.record_saved, where) else getString(R.string.record_failed, err ?: ""), Toast.LENGTH_LONG).show()
            }
        }.start()
    }

    /** 操作の記録・再生（ステートと押したボタンを保存する） */
    private fun showMovieMenu(fromKey: Boolean) {
        val base = File(store.movieDir, store.saveKey(romName))
        val mode = NativeLib.getMovieMode()
        val items = ArrayList<Pair<String, () -> Unit>>()
        if (mode == 1) {
            items += getString(R.string.movie_stop_record) to {
                val stamp = MediaSaver.stamp()
                // 先に記録を止めて .keys を刻印名で書き、成功したときだけ開始ステート (.rec.state) を
                // 同じ刻印名へ名前替えする。逆の順序だと、止めるのに失敗したときに刻印名の .state
                // だけが残り、止め直すと刻印のずれた組になる
                val ok = NativeLib.stopRecording(base.path + "_" + stamp + ".keys")
                var saved = ok
                if (ok && !File(base.path + ".rec.state").renameTo(File(base.path + "_" + stamp + ".state"))) {
                    // 開始ステートを刻印名へ移せなければ再生できない記録になるため、一覧に出ないよう
                    // .keys を消して失敗として知らせる (.rec.state は次の記録開始で上書きされる)
                    File(base.path + "_" + stamp + ".keys").delete()
                    saved = false
                }
                Toast.makeText(this, if (saved) R.string.movie_saved else R.string.movie_failed, Toast.LENGTH_SHORT).show()
            }
        } else {
            items += getString(R.string.movie_start_record) to {
                val ok = NativeLib.startRecording(base.path + ".rec.state")
                Toast.makeText(this, if (ok) R.string.movie_recording else R.string.movie_failed, Toast.LENGTH_SHORT).show()
            }
        }
        val movies = (store.movieDir.listFiles() ?: emptyArray())
            .filter { it.name.startsWith(base.name + "_") && it.name.endsWith(".keys") }
            .sortedByDescending { it.lastModified() }
        for (m in movies.take(10)) {
            val stamp = m.name.removePrefix(base.name + "_").removeSuffix(".keys")
            items += getString(R.string.movie_play, stamp) to {
                val ok = NativeLib.startPlayback(File(store.movieDir, base.name + "_" + stamp + ".state").absolutePath, m.absolutePath)
                Toast.makeText(this, if (ok) R.string.movie_playing else R.string.movie_failed, Toast.LENGTH_SHORT).show()
            }
        }
        val d = showDialog(PadDialog(this)
            .setTitle(R.string.menu_movie)
            .setItems(items.map { it.first }.toTypedArray()) { _, which -> items[which].second() })
        // キャンセル・戻るでは記録メニューへ戻る（選んだときは従来どおりゲームへ戻る）
        d.setOnCancelListener { showRecordMenu(fromKey) }
    }

    /** ポケットプリンターで印刷されたら写真に保存する */
    private fun checkPrinter() {
        val px = NativeLib.takePrintedImage() ?: return
        val h = px.size / 160
        if (h <= 0) return
        val where = MediaSaver.savePng(this, "print_" + MediaSaver.stamp(), px, 160, h, 2)
        val uri = MediaSaver.lastUri
        if (where != null && uri != null && !menuOpen) {
            // 印刷した写真をそのまま共有できるようにする
            com.google.android.material.snackbar.Snackbar.make(pad, getString(R.string.printer_saved, where), com.google.android.material.snackbar.Snackbar.LENGTH_LONG)
                .setAction(R.string.printer_share) {
                    startActivity(Intent.createChooser(Intent(Intent.ACTION_SEND).apply {
                        type = "image/png"
                        putExtra(Intent.EXTRA_STREAM, uri)
                        addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                    }, null))
                }.show()
        } else {
            Toast.makeText(this, if (where != null) getString(R.string.printer_saved, where) else getString(R.string.screenshot_failed), Toast.LENGTH_LONG).show()
        }
    }

    // ---- USB のゲームパッドを直接読む・Bluetooth の間隔・音の出力先 ----
    @Volatile private var usbKeys = 0
    @Volatile private var lastUiKeys = 0
    private var usbPad: UsbPad? = null
    private var btLatency: BtLatency? = null
    private var audioRouteCb: android.media.AudioDeviceCallback? = null

    // ---- Switch 2 コントローラー（Bluetooth LE で直接つなぐ。入力の合流点は通常のパッドと同じ） ----
    private val sw2PrevCodes = Array(4) { emptySet<Int>() }
    private val sw2Keys = IntArray(4) // 多人数のときのプレイヤーごとの蓄積（MultiPad と同じ持ち方）
    private var sw2AxisSource = -1
    private var sw2TrigL = false
    private var sw2TrigR = false
    @Volatile private var sw2MotionAt = 0L

    private fun startSw2Pads() {
        Sw2Pads.init(this)
        Sw2Pads.frameListener = { processSw2Frames() }
        Sw2Pads.motionSink = { ax, ay, gz ->
            // コントローラーの加速度（g）とジャイロ（°/s）を、端末のセンサーと同じ単位・同じ経路へ
            sw2MotionAt = android.os.SystemClock.uptimeMillis()
            feedTilt(ax * 9.80665f, ay * 9.80665f, rotate = false)
            feedGyroZ(gz * (Math.PI / 180.0).toFloat(), controller = true)
        }
        processSw2Frames()
    }

    /**
     * Switch 2 コントローラーの操作を受け付けない状態か。BLE の入力は Android の入力配送を
     * 通らないため、物理コントローラーの dispatchKeyEvent（menuOpen で門番）と下画面パネルの
     * panelInputBlocked のどちらの門番にも掛からずに届く。条件は panelInputBlocked と同一
     * （メニュー表示中・この画面が前面に無い間・ハングの知らせ表示中）で、Sw2 側の受け口
     * （sw2Key・sw2RunAction・スティック・アナログトリガー・接続の自動判定）は全部ここを通す。
     * 接続の維持と姿の追跡（sw2PrevCodes の付け替え）は変えず、変えるのは操作の受け付けだけ
     */
    private fun sw2InputBlocked(): Boolean =
        menuOpen || !panelForeground || hangDialog?.isShowing == true

    /**
     * Sw2 の割り当て操作の受け口。門番が閉じている間は新しい操作を受け付けない。離す操作だけは、
     * 離したときに発火する特殊分岐（終了系・設定・リセット・撮影・録画。panelAction の門番と
     * 同じ顔ぶれ）を通さず runAction の解放処理へそのまま渡す（押したままメニューが開いた・
     * 前面を離れたボタンの後始末が詰まらないように）
     */
    private fun sw2RunAction(action: KeyMap.Action, down: Boolean, first: Boolean) {
        if (sw2InputBlocked()) {
            if (down) return
            when (action) {
                KeyMap.Action.MENU, KeyMap.Action.QUIT_TO_LIST, KeyMap.Action.SAVE_QUIT_TO_LIST,
                KeyMap.Action.GAME_SETTINGS, KeyMap.Action.RESET,
                KeyMap.Action.SCREENSHOT, KeyMap.Action.RECORD -> return
                else -> {}
            }
            runAction(action, false, first)
            return
        }
        runAction(action, down, first)
    }

    /**
     * Switch 2 コントローラーの姿の変化を、通常のパッドと同じ経路へ流す。
     * ボタンは割り当て表（keyTable）→ runAction（ゲームのボタン・機能ボタン・連射は全てここを通る）。
     * 多人数（SGB・通信ケーブル）のときはプレイヤーごとの蓄積 → setKeysN / setSgbKeys（MultiPad と同じ）。
     * スティックは通常のパッドの軸と同じ判断（deadzone）で十字にし、アナログトリガー（GC）は
     * 通常のパッドのアナログトリガーと同じく 0.5 を越えたら L2・R2 の割り当てを行う。
     * BLE のパッドには InputDevice が無いため、機器ごとの割り当て表は使わず全体の表を使う。
     */
    private fun processSw2Frames() {
        val blocked = sw2InputBlocked()
        val localLink = linked && netMode < 0 && linkCount > 1
        val multi = sgbMultiPad || localLink
        var anyDown = false
        var trigL = false
        var trigR = false
        for (player in 0..3) {
            val frame = Sw2Pads.frame(player) ?: continue
            if (frame.codes.isNotEmpty()) anyDown = true
            if (frame.trigL > 0.5f) trigL = true
            if (frame.trigR > 0.5f) trigR = true
            val prev = sw2PrevCodes[player]
            if (frame.codes != prev) {
                sw2PrevCodes[player] = frame.codes
                for (code in frame.codes - prev) sw2Key(player, code, true, multi, localLink)
                for (code in prev - frame.codes) sw2Key(player, code, false, multi, localLink)
            }
            var k = 0
            val x = frame.lx + frame.rx
            val y = frame.ly + frame.ry
            if (x < -deadzone) k = k or NativeLib.KEY_LEFT
            if (x > deadzone) k = k or NativeLib.KEY_RIGHT
            if (y < -deadzone) k = k or NativeLib.KEY_UP
            if (y > deadzone) k = k or NativeLib.KEY_DOWN
            // 門番が閉じている間はスティックも中立として扱う（パネルパッドが門番中は
            // panelKeys = 0 にするのと同じ。倒したまま前面を離れた方向が残らないように）
            if (blocked) k = 0
            if (multi && player > 0 && (!localLink || player < linkCount)) {
                val dir = NativeLib.KEY_UP or NativeLib.KEY_DOWN or NativeLib.KEY_LEFT or NativeLib.KEY_RIGHT
                val all = (sw2Keys[player] and dir.inv()) or k
                if (all != sw2Keys[player]) {
                    sw2Keys[player] = all
                    if (localLink) NativeLib.setKeysN(player, all) else NativeLib.setSgbKeys(player, all)
                }
            } else if (k != 0 || sw2AxisSource == player) {
                sw2AxisSource = if (k != 0) player else -1
                if (k != axisKeys) { axisKeys = k; pushKeys() }
            }
        }
        // 切れたプレイヤーの姿を消す（押しっぱなし防止）
        for (player in 0..3) {
            if (Sw2Pads.frame(player) == null && sw2PrevCodes[player].isNotEmpty()) {
                val prev = sw2PrevCodes[player]
                sw2PrevCodes[player] = emptySet()
                for (code in prev) sw2Key(player, code, false, multi, localLink)
                if (multi && player > 0) {
                    sw2Keys[player] = 0
                    if (localLink) NativeLib.setKeysN(player, 0) else NativeLib.setSgbKeys(player, 0)
                }
                if (sw2AxisSource == player) {
                    sw2AxisSource = -1
                    if (axisKeys != 0) { axisKeys = 0; pushKeys() }
                }
            }
        }
        if (trigL != sw2TrigL) { sw2TrigL = trigL; keyTable[KeyEvent.KEYCODE_BUTTON_L2]?.let { sw2RunAction(it, trigL, trigL) } }
        if (trigR != sw2TrigR) { sw2TrigR = trigR; keyTable[KeyEvent.KEYCODE_BUTTON_R2]?.let { sw2RunAction(it, trigR, trigR) } }
        if (anyDown && !blocked && !controllerAttached) {
            controllerAttached = true
            if (padManual == null && config.bool("autoHidePad", true) && !pad.collapsed) updatePadCollapsed()
        }
    }

    private fun sw2Key(player: Int, code: Int, down: Boolean, multi: Boolean, localLink: Boolean) {
        val action = keyTable[code] ?: return
        if (multi && action.bit != 0 && player > 0 && (!localLink || player < linkCount)) {
            // 門番が閉じている間は新しい押下を受け付けない（離す操作は下の解放処理へ通す）
            if (down && sw2InputBlocked()) return
            sw2Keys[player] = if (down) sw2Keys[player] or action.bit else sw2Keys[player] and action.bit.inv()
            if (localLink) NativeLib.setKeysN(player, sw2Keys[player]) else NativeLib.setSgbKeys(player, sw2Keys[player])
            return
        }
        sw2RunAction(action, down, down)
    }

    private fun startControllers() {
        startSw2Pads()
        if (config.bool("usbDirect", false)) {
            usbPad = UsbPad(this, { k, turbo ->
                // 入力の仕組みを通さず、すぐエミュレーターへ（画面のスレッドを待たない）
                // X・Y の連射もほかの入力と同じ経路（pushKeys）で渡す。前はここだけ直接 setKeys していたので連射が届かなかった（v1.16.10）
                usbKeys = k
                hwTurbo = turbo
                pushKeys()
            }) { name -> runOnUiThread { Toast.makeText(this, getString(R.string.usb_direct_on, name), Toast.LENGTH_SHORT).show() } }
                .also { it.start() }
        }
        startBtLatency()
        // 音の出力先が Bluetooth に変わったら、絵を音に合わせる
        val am = getSystemService(android.media.AudioManager::class.java)
        audioRouteCb = object : android.media.AudioDeviceCallback() {
            override fun onAudioDevicesAdded(added: Array<out android.media.AudioDeviceInfo>?) {
                NativeLib.setAudioBluetooth(AudioRoute.isBluetooth(this@EmulatorActivity))
                btAudioTip()
                reopenAudioSoon()
                checkBtWifiInterference()
            }
            override fun onAudioDevicesRemoved(removed: Array<out android.media.AudioDeviceInfo>?) {
                NativeLib.setAudioBluetooth(AudioRoute.isBluetooth(this@EmulatorActivity))
                reopenAudioSoon()
            }
        }.also { audioRouteStarted = android.os.SystemClock.uptimeMillis(); am?.registerAudioDeviceCallback(it, handler) }
    }

    private fun startBtLatency() {
        if (!config.bool("btLowLatency", true)) return
        val bl = btLatency ?: BtLatency(this).also { btLatency = it }
        if (!bl.hasPermission()) {
            // 1 回だけ許可を求める（断られたら、もう聞かない）
            if (Build.VERSION.SDK_INT >= 31 && !global.getBoolean("btLatencyAsked", false) && controllerAttached) {
                global.edit().putBoolean("btLatencyAsked", true).apply()
                btPermission.launch(android.Manifest.permission.BLUETOOTH_CONNECT)
            }
            return
        }
        bl.stop()
        bl.start { name -> runOnUiThread { Toast.makeText(this, getString(R.string.bt_latency_on, name), Toast.LENGTH_SHORT).show() } }
    }

    // ---- 通信プレイ中は Wi-Fi を低遅延に（省電力で電波を休ませない） ----
    private var wifiLock: android.net.wifi.WifiManager.WifiLock? = null

    @Suppress("DEPRECATION")
    private fun holdWifiLowLatency(on: Boolean) {
        if (!on) {
            runCatching { wifiLock?.takeIf { it.isHeld }?.release() }
            wifiLock = null
            return
        }
        if (wifiLock != null || !config.bool("wifiLowLatency", true)) return
        val wm = applicationContext.getSystemService(android.net.wifi.WifiManager::class.java) ?: return
        val mode = if (Build.VERSION.SDK_INT >= 29) android.net.wifi.WifiManager.WIFI_MODE_FULL_LOW_LATENCY else android.net.wifi.WifiManager.WIFI_MODE_FULL_HIGH_PERF
        wifiLock = runCatching { wm.createWifiLock(mode, "mgba:netplay").apply { setReferenceCounted(false); acquire() } }.getOrNull()
    }

    private var sleepShown = false

    /** バーコードボーイ：カメラで JAN を読むか、数字を入れて、ゲームに送る */
    /** AGB-006：ゾイドのおもちゃが受け取った動きを出す */
    private fun showZoidAction() {
        val a = NativeLib.getZoidAction()
        if (a < 0) return
        val names = resources.getStringArray(R.array.zoid_actions)
        val name = names.getOrNull((a and 0xFF).coerceIn(0, 6)) ?: return
        Toast.makeText(this, getString(R.string.zoid_action, if (a and 0x100 != 0) 2 else 1, name), Toast.LENGTH_SHORT).show()
    }

    /** 第28弾：このゲームで動いた設定を、互換性の表（compat.json）の形にして GitHub の Issue に送る */
    private fun shareCompatEntry(fromKey: Boolean) {
        // ゲームの設定画面にある項目だけ（ボタンの配置・覚えた値などは入れない）
        val keys = HashSet<String>()
        runCatching {
            val xp = resources.getXml(R.xml.prefs_game)
            while (xp.next() != org.xmlpull.v1.XmlPullParser.END_DOCUMENT) {
                if (xp.eventType == org.xmlpull.v1.XmlPullParser.START_TAG) {
                    for (i in 0 until xp.attributeCount) if (xp.getAttributeName(i) == "key") keys += xp.getAttributeValue(i)
                }
            }
        }
        val set = org.json.JSONObject()
        for ((k, v) in config.game.all) {
            if (k !in keys) continue
            val str = v?.toString() ?: continue
            if (str.isEmpty() || str == "-1") continue
            set.put(k, str)
        }
        if (set.length() == 0) {
            Toast.makeText(this, R.string.compat_share_none, Toast.LENGTH_LONG).show()
            return
        }
        val code = displayGameCode().removePrefix("AGB-").removePrefix("CGB-").removePrefix("DMG-")
        val title = displayGameTitle()
        val entry = org.json.JSONObject()
        if (NativeLib.getPlatform() == 0 && code.length == 4) entry.put("gba", code) else entry.put(if (NativeLib.getPlatform() == 0) "gbaTitle" else "gb", title.uppercase())
        entry.put("set", set)
        entry.put("why", title + ": " + getString(R.string.compat_share_why))
        val json = entry.toString(2)
        val device = android.os.Build.MANUFACTURER + " " + android.os.Build.MODEL + " / Android " + android.os.Build.VERSION.RELEASE
        val body = getString(R.string.compat_share_body, title, code, device) + "\n\n```json\n" + json + "\n```\n"
        (getSystemService(android.content.Context.CLIPBOARD_SERVICE) as? android.content.ClipboardManager)?.setPrimaryClip(android.content.ClipData.newPlainText("compat.json", json))
        val url = "https://github.com/yyoossk/mgba-android/issues/new?title=" + java.net.URLEncoder.encode("[compat] $title ($code)", "UTF-8") + "&body=" + java.net.URLEncoder.encode(body, "UTF-8")
        // 肯定ボタンはブラウザーを開く（画面を離れる）ので戻り先は不要。
        // キャンセル・戻るではヘルプメニューへ戻る（診断と同じ作法。ボタンのタップでは
        // OnCancelListener が呼ばれないので、ボタンにも同じ戻り先を持たせる）
        val d = showDialog(PadDialog(this).setTitle(R.string.menu_compat_share).setMessage(getString(R.string.compat_share_msg) + "\n\n" + json)
            .setPositiveButton(R.string.compat_share_open) { _, _ -> runCatching { startActivity(Intent(Intent.ACTION_VIEW, android.net.Uri.parse(url))) } }
            .setNegativeButton(android.R.string.cancel) { _, _ -> showHelpMenu(fromKey) })
        d.setOnCancelListener { showHelpMenu(fromKey) }
    }

    /** マルチプラストオンシステム：プラスターの番号（16 ビット。0x のあとに 16 進でも）を入れる */
    private fun chooseMpos(fromKey: Boolean) {
        val input = EditText(this).apply { setText(config.game.getString("mposId", "0")); setHint(R.string.mpos_hint) }
        // キャンセル・戻るでは機器メニューへ戻る（名前入力と同じ作法。ボタンのタップでは
        // OnCancelListener が呼ばれないので、ボタンにも同じ戻り先を持たせる）
        val d = showDialog(PadDialog(this).setTitle(R.string.menu_mpos).setView(input)
            .setPositiveButton(android.R.string.ok, null)
            .setNegativeButton(android.R.string.cancel) { _, _ -> showDeviceMenu(fromKey) },
            onShow = { dlg ->
                // バトルチップと同じ流儀：無効な入力では閉じず、欄に知らせる
                dlg.getButton(android.content.DialogInterface.BUTTON_POSITIVE)?.setOnClickListener {
                    val t = input.text.toString().trim()
                    val v = if (t.startsWith("0x", true)) t.drop(2).toIntOrNull(16) else t.toIntOrNull()
                    // 16 ビットの番号なので、範囲外（65536 以上・負数）も無効として知らせる
                    // （黙って下位 16 ビットに丸めると、入れた数と違う数が保存されてしまう）
                    if (v == null || v !in 0..0xFFFF) {
                        input.error = getString(R.string.mem_need_value)
                        return@setOnClickListener
                    }
                    config.game.edit().putString("mposId", v.toString()).apply()
                    NativeLib.setMposId(v)
                    closeMenu()
                    dlg.dismiss()
                }
            })
        d.setOnCancelListener { showDeviceMenu(fromKey) }
    }

    /** フルチェンジャー（ズックズックヒーローズ）：コズミックキャラクターの番号を選んで、光を送る（第28弾） */
    private fun sendFullChanger(fromKey: Boolean) {
        val names = Array(70) { getString(R.string.full_changer_item, it + 1) }
        val d = showDialog(PadDialog(this).setTitle(R.string.menu_full_changer)
            .setItems(names) { _, which ->
                NativeLib.fullChangerSend(which + 1)
                Toast.makeText(this, getString(R.string.full_changer_sent, which + 1), Toast.LENGTH_SHORT).show()
                closeMenu()
            })
        // キャンセル・戻るでは機器メニューへ戻る（ほかの機器メニューの子ダイアログと同じ作法）
        d.setOnCancelListener { showDeviceMenu(fromKey) }
    }

    private fun readBarcode(fromKey: Boolean) {
        fun send(text: String) {
            val ok = NativeLib.barcodeScan(text)
            Toast.makeText(this, if (ok) getString(R.string.barcode_sent, text) else getString(R.string.barcode_bad), Toast.LENGTH_SHORT).show()
            closeMenu()
        }
        val d = showDialog(PadDialog(this).setTitle(R.string.menu_barcode)
            .setItems(arrayOf(getString(R.string.barcode_camera), getString(R.string.barcode_type))) { _, which ->
                if (which == 0) {
                    val options = com.google.mlkit.vision.codescanner.GmsBarcodeScannerOptions.Builder()
                        .setBarcodeFormats(com.google.mlkit.vision.barcode.common.Barcode.FORMAT_EAN_13, com.google.mlkit.vision.barcode.common.Barcode.FORMAT_EAN_8).build()
                    runCatching {
                        com.google.mlkit.vision.codescanner.GmsBarcodeScanning.getClient(this, options).startScan()
                            .addOnSuccessListener { code -> code.rawValue?.let { send(it) } }
                            .addOnFailureListener { Toast.makeText(this, R.string.net_qr_unavailable, Toast.LENGTH_LONG).show() }
                    }.onFailure { Toast.makeText(this, R.string.net_qr_unavailable, Toast.LENGTH_LONG).show() }
                } else {
                    val input = EditText(this).apply { inputType = InputType.TYPE_CLASS_NUMBER; setHint(R.string.barcode_hint) }
                    // 手入力のキャンセル（ボタン・戻るどちらでも）は、読み取り方法の選択へ戻る
                    val d2 = showDialog(PadDialog(this).setTitle(R.string.barcode_type).setView(input)
                        .setPositiveButton(android.R.string.ok, null)
                        .setNegativeButton(android.R.string.cancel) { _, _ -> readBarcode(fromKey) },
                        onShow = { dlg ->
                            // バトルチップ・マルチプラストオンと同じ流儀：送れなかったときは
                            // 閉じず、欄に理由を出して入れ直せるようにする（ビルダー側の処理では
                            // 成否に関わらず必ず閉じてしまい、入れた数字も残らない）
                            dlg.getButton(android.content.DialogInterface.BUTTON_POSITIVE)?.setOnClickListener {
                                val text = input.text.toString()
                                if (!NativeLib.barcodeScan(text)) {
                                    input.error = getString(R.string.barcode_bad)
                                    return@setOnClickListener
                                }
                                Toast.makeText(this, getString(R.string.barcode_sent, text), Toast.LENGTH_SHORT).show()
                                closeMenu()
                                dlg.dismiss()
                            }
                        })
                    d2.setOnCancelListener { readBarcode(fromKey) }
                }
            })
        // キャンセル・戻るでは機器メニューへ戻る
        d.setOnCancelListener { showDeviceMenu(fromKey) }
    }
    private var saveTypeChanges = 0

    /** セーブの種類がゲームの途中で変わったら、その場で電池セーブのバックアップを取る（壊れたときに戻せるように） */
    private fun checkSaveTypeChange() {
        if (NativeLib.getPlatform() != 0) return
        val n = NativeLib.getSaveTypeChanges()
        if (n == saveTypeChanges) return
        saveTypeChanges = n
        runCatching {
            store.backupSave(romName)
            Toast.makeText(this, R.string.save_type_changed_backup, Toast.LENGTH_LONG).show()
        }
    }

    /** ゲームがスリープしたら、起こし方を出す（1 回のスリープに 1 回） */
    private fun checkSleeping() {
        val s = NativeLib.isSleeping()
        if (s && !sleepShown) Toast.makeText(this, R.string.sleeping_label, Toast.LENGTH_LONG).show()
        sleepShown = s
    }

    /** 互換性の表で見つかった、このゲームの既定 */
    private var knownCompat: Map<String, String> = emptyMap()

    /** 互換性の表から設定を当てたとき、その理由を知らせる（ゲームごと・理由が変わったときだけ） */
    private fun showCompatWhy() {
        val why = knownCompat[CompatTable.WHY] ?: return
        // 旧設定 compatWhyToast は v1.11.0 で画面から外し、保存値も消去済み（常にオンだった）
        val key = "compatWhy_$romName"
        if (global.getString(key, null) == why) return
        global.edit().putString(key, why).apply()
        handler.postDelayed({ Toast.makeText(this, getString(R.string.compat_why_toast, why), Toast.LENGTH_LONG).show() }, 1200)
    }

    /** 見つけた待機ループを覚える（次の起動から最初から軽く動かす） */
    private fun rememberIdleLoop() {
        if (!config.bool("rememberIdle", true)) return
        val a = NativeLib.getIdleLoop()
        if (a == 0) return
        val hex = Integer.toHexString(a)
        if (config.game.getString("idleLoopAuto", "") != hex) config.game.edit().putString("idleLoopAuto", hex).apply()
    }

    /** 起動してすぐ止まったとき：その場のステートとログを残す（不具合の報告に使える） */
    private fun saveHangReport(cause: Int, pc: Int) {
        if (!config.bool("hangReport", true)) return
        runCatching {
            val dir = CrashLog.reportDir(this)
            val base = store.saveKey(romName) + "_" + MediaSaver.stamp()
            NativeLib.saveState(File(dir, "$base.ss").absolutePath)
            File(dir, "$base.txt").writeText("cause=$cause pc=0x${Integer.toHexString(pc)} core=${if (runsDevCore) "dev" else "stable"}\n" + NativeLib.getLog())
            // 古いものは 20 組まで
            dir.listFiles()?.sortedByDescending { it.lastModified() }?.drop(40)?.forEach { it.delete() }
            Toast.makeText(this, getString(R.string.hang_report_saved, dir.absolutePath), Toast.LENGTH_LONG).show()
        }
    }

    /** 互換性モード（ゲームのメニューから）。入れる・切ると、ゲームを起動し直す */
    private fun toggleCompatMode() {
        // 切り替えは画面を作り直すため、セッション中は checkSettingsChanged と同じく知らせを出して受け付けない
        // （このまま起動し直すと自分の側だけが最初からになり、対戦・リンクがその時点で成立しなくなる）
        if (linked || netMode >= 0) {
            Toast.makeText(this, R.string.settings_need_restart_link, Toast.LENGTH_LONG).show()
            return
        }
        val on = config.game.getString("compatMode", "") != "1"
        config.game.edit().putString("compatMode", if (on) "1" else "").apply()
        Toast.makeText(this, if (on) R.string.compat_mode_on else R.string.compat_mode_off, Toast.LENGTH_LONG).show()
        if (loaded && !hungNow && config.bool("autoState", false) && NativeLib.saveState(store.stateFile(romName, 0).absolutePath)) markStateVersion(store.stateFile(romName, 0))
        relaunchAfterClose(Intent(intent).setClass(this, EmulatorActivity::class.java))
    }

    // ---- 音の出力の取り合い（電話・ほかのアプリの音） ----
    private var focusRequest: android.media.AudioFocusRequest? = null
    private var focusMuted = false
    private var focusDucked = false
    private var volumeMuted = false

    /** 音を出すか（設定・ミュート・ほかのアプリ・端末の音量 0 をまとめて決める） */
    private fun applyAudioEnabled() {
        NativeLib.setAudioEnabled(config.bool("audio", true) && !muted && !focusMuted && !volumeMuted)
    }

    /** 端末の音量が 0 なら、音の計算と出力を休む（CPU の余裕を増やす。設定「音量 0 のときは音を作らない」） */
    private fun checkVolumeZero() {
        val am = getSystemService(android.media.AudioManager::class.java) ?: return
        val zero = config.bool("skipWhenSilent", true) && am.getStreamVolume(android.media.AudioManager.STREAM_MUSIC) == 0
        if (zero == volumeMuted) return
        volumeMuted = zero
        applyAudioEnabled()
        if (zero) Toast.makeText(this, R.string.audio_off_volume_toast, Toast.LENGTH_LONG).show()
    }

    /** 途切れの原因（統計の表示用） */
    /** 音が止まっているときの理由（統計の表示用。v1.11.7：音が出ないときに原因が分かるように） */
    private fun audioStateText(): String {
        val why = when {
            !config.bool("audio", true) -> getString(R.string.audio_off_setting)
            muted -> getString(R.string.audio_off_muted)
            focusMuted -> getString(R.string.audio_off_focus)
            volumeMuted -> getString(R.string.audio_off_volume)
            else -> return ""
        }
        return "\n" + getString(R.string.audio_off_fmt, why)
    }

    private fun underrunCauseText(): String = runCatching {
        val c = NativeLib.getUnderrunCauses()
        if (c.sum() == 0) "" else getString(R.string.stats_underrun_causes, c[0], c[1], c[2], c[3]) +
            (if (c.size > 4 && c[4] > 0) getString(R.string.stats_underrun_gc, c[4]) else "")
    }.getOrDefault("")

    // ---- USB DAC で、Android の中で手を加えずにそのまま出す（Android 14 以降） ----
    private var bitPerfectDevice: android.media.AudioDeviceInfo? = null

    private fun setupBitPerfect() {
        if (Build.VERSION.SDK_INT < 34 || !config.bool("usbBitPerfect", false)) return
        runCatching {
            val am = getSystemService(android.media.AudioManager::class.java) ?: return
            val dev = am.getDevices(android.media.AudioManager.GET_DEVICES_OUTPUTS).firstOrNull {
                it.type == android.media.AudioDeviceInfo.TYPE_USB_HEADSET || it.type == android.media.AudioDeviceInfo.TYPE_USB_DEVICE
            } ?: return
            val mix = am.getSupportedMixerAttributes(dev).firstOrNull { it.mixerBehavior == android.media.AudioMixerAttributes.MIXER_BEHAVIOR_BIT_PERFECT } ?: return
            val attrs = android.media.AudioAttributes.Builder().setUsage(android.media.AudioAttributes.USAGE_MEDIA).build()
            if (am.setPreferredMixerAttributes(attrs, dev, mix)) {
                bitPerfectDevice = dev
                NativeLib.audioReopen() // 新しい出し方で開き直す
                Toast.makeText(this, R.string.usb_bit_perfect_on, Toast.LENGTH_SHORT).show()
            }
        }
    }

    private fun clearBitPerfect() {
        val dev = bitPerfectDevice ?: return
        bitPerfectDevice = null
        if (Build.VERSION.SDK_INT < 34) return
        runCatching {
            val attrs = android.media.AudioAttributes.Builder().setUsage(android.media.AudioAttributes.USAGE_MEDIA).build()
            getSystemService(android.media.AudioManager::class.java)?.clearPreferredMixerAttributes(attrs, dev)
        }
    }

    /** ほかのアプリが音を出したら消し、戻ったら鳴らす（設定「ほかのアプリの音に合わせる」） */
    private fun requestAudioFocus() {
        if (!config.bool("audioFocus", true) || focusRequest != null) return
        val am = getSystemService(android.media.AudioManager::class.java) ?: return
        val attrs = android.media.AudioAttributes.Builder().setUsage(android.media.AudioAttributes.USAGE_GAME)
            .setContentType(android.media.AudioAttributes.CONTENT_TYPE_MUSIC).build()
        val req = android.media.AudioFocusRequest.Builder(android.media.AudioManager.AUDIOFOCUS_GAIN)
            .setAudioAttributes(attrs)
            .setWillPauseWhenDucked(false)
            .setOnAudioFocusChangeListener({ change ->
                when (change) {
                    android.media.AudioManager.AUDIOFOCUS_LOSS -> {
                        // v1.11.5：ずっと奪われた（ほかのアプリが音を出し始めた。AYN Thor の下の画面のアプリなど）。
                        // 前はここで消音にしたまま、二度と戻らなかった（ずっと奪われたときは「戻った」知らせが来ないため。
                        // 画面を開き直すまで音が出なかった）。消音にはせず鳴らし続け、次に画面へ戻ったとき取り直す
                        focusRequest = null
                        if (focusMuted) { focusMuted = false; applyAudioEnabled() }
                        if (focusDucked) { focusDucked = false; NativeLib.setAudioFilter(config.int("audioGain", 100)) }
                    }
                    android.media.AudioManager.AUDIOFOCUS_LOSS_TRANSIENT -> {
                        if (config.bool("focusDuck", false)) {
                            // 設定：消さずに小さく混ぜて鳴らす
                            focusDucked = true
                            NativeLib.setAudioFilter(config.int("audioGain", 100) / 4)
                        } else {
                            focusMuted = true
                            applyAudioEnabled() // 電話・ほかのアプリの音のあいだは消す（ゲームは止めない）
                            Toast.makeText(this, R.string.audio_off_focus_toast, Toast.LENGTH_SHORT).show()
                        }
                    }
                    android.media.AudioManager.AUDIOFOCUS_LOSS_TRANSIENT_CAN_DUCK -> NativeLib.setAudioFilter(config.int("audioGain", 100) / 3)
                    android.media.AudioManager.AUDIOFOCUS_GAIN -> {
                        NativeLib.setAudioFilter(config.int("audioGain", 100))
                        focusDucked = false
                        if (focusMuted) {
                            focusMuted = false
                            applyAudioEnabled()
                        }
                    }
                }
            }, handler).build()
        if (am.requestAudioFocus(req) != android.media.AudioManager.AUDIOFOCUS_REQUEST_FAILED) focusRequest = req
    }

    private fun abandonAudioFocus() {
        val req = focusRequest ?: return
        getSystemService(android.media.AudioManager::class.java)?.abandonAudioFocusRequest(req)
        focusRequest = null
        if (focusDucked) {
            focusDucked = false
            NativeLib.setAudioFilter(config.int("audioGain", 100))
        }
        if (focusMuted) {
            focusMuted = false
            applyAudioEnabled()
        }
    }

    /** Bluetooth の音に変わったら、遅れを減らすコツを 1 回だけ出す（機器ごと） */
    private fun btAudioTip() {
        if (!AudioRoute.isBluetooth(this)) return
        val key = "btTip_" + AudioRoute.routeKey(this)
        if (global.getBoolean(key, false)) return
        // 割り込み型のお知らせの作法（hangDialogBlocked と同じ）：メニューや別の
        // ダイアログ・確認・ハングの知らせが出ている間は割り込まない（btNoticeBlocked が
        // hangDialog も見る）。activeDialog を差し替えてしまうと、
        // お知らせを閉じた時点でメニューが残ったままゲームが再開してしまう。集約外
        // ダイアログ（メモリ検索・ビューア類など）の表示中は activeDialog が null でも
        // menuOpen が立っているので、そちらも見る。画面が表に出ていない間（裏再生中・
        // PiP 中）も、見えないダイアログでゲームを止めないよう出さない（作法E）。
        // どちらも保留にし、条件が整った観測で改めて出す。
        // 出さなかったときは「出した」印も付けない
        if (btNoticeBlocked()) { btTipPending = true; return }
        global.edit().putBoolean(key, true).apply()
        menuOpen = true
        NativeLib.setPaused(true)
        ptSync()
        showDialog(PadDialog(this).setTitle(R.string.bt_audio_tip_title).setMessage(R.string.bt_audio_tip)
            .setPositiveButton(android.R.string.ok, null))
    }

    /** 音の出力先が変わったら（Bluetooth がつながり直した等）、すぐ開き直す（エラーを待たない）。続けて来ても 1 回だけ */
    private val reopenAudio = Runnable { if (loaded) NativeLib.audioReopen() }
    private var audioRouteStarted = 0L
    private fun reopenAudioSoon() {
        if (!config.bool("audioReopenOnRoute", true)) return
        if (android.os.SystemClock.uptimeMillis() - audioRouteStarted < 1500) return // 登録した直後に今の機器が通知されるので無視
        handler.removeCallbacks(reopenAudio)
        handler.postDelayed(reopenAudio, 300)
    }

    private fun stopControllers() {
        Sw2Pads.frameListener = null
        Sw2Pads.motionSink = null
        Sw2Pads.setGameRumble(false, 0)
        usbPad?.stop()
        usbPad = null
        btLatency?.stop()
        audioRouteCb?.let { getSystemService(android.media.AudioManager::class.java)?.unregisterAudioDeviceCallback(it) }
        audioRouteCb = null
    }

    // ---- 画面に出す方式を自動で選ぶ ----
    // 最初の 1 回だけ、Vulkan と OpenGL で「出してから画面に出るまで」を測り、短いほうを覚える
    private var rendererProbeStep = 0
    private var rendererProbeTries = 0
    private var rendererProbeVk = -1

    private fun startRendererProbe() {
        if (config.str("renderer", "auto") != "auto" || config.global.contains("rendererPicked") || linkRoms.isNotEmpty()) return
        rendererProbeStep = 1
        handler.postDelayed({ rendererProbeTick() }, 6000)
    }

    private fun rendererProbeTick() {
        if (isFinishing || !loaded || rendererProbeStep == 0) return
        val r = NativeLib.getPresentLatency() ?: return
        if (r[1] < 60) {
            // まだ測れていない（止めている・メニューを開いている）：少し待って、もう一度
            if (++rendererProbeTries < 20) handler.postDelayed({ rendererProbeTick() }, 3000)
            else rendererPick(if (rendererProbeStep == 2) "vulkan" else null)
            return
        }
        rendererProbeTries = 0
        if (rendererProbeStep == 1) {
            if (r[2] != 1) { rendererPick("gl"); return } // Vulkan が使えない端末
            rendererProbeVk = r[0]
            NativeLib.setRendererVulkan(false)
            reattachSurface()
            rendererProbeStep = 2
            handler.postDelayed({ rendererProbeTick() }, 6000)
        } else {
            val gl = if (r[2] == 0) r[0] else -1
            // OpenGL が 0.5ms 以上はっきり速いときだけ OpenGL（それ以外は Vulkan）
            rendererPick(if (gl in 1 until rendererProbeVk - 500) "gl" else "vulkan", rendererProbeVk, gl)
        }
    }

    private fun rendererPick(pick: String?, vkUs: Int = -1, glUs: Int = -1) {
        rendererProbeStep = 0
        if (pick == null) return // 測れなかった：次に遊ぶときにもう一度
        config.global.edit().putString("rendererPicked", pick).apply()
        val vk = pick == "vulkan"
        NativeLib.setRendererVulkan(vk)
        reattachSurface()
        if (vkUs > 0 && glUs > 0) Toast.makeText(this, getString(R.string.renderer_picked, if (vk) "Vulkan" else "OpenGL", vkUs / 1000f, glUs / 1000f), Toast.LENGTH_LONG).show()
    }

    /** 画面を付け直す（描き方を切り替えたとき） */
    private fun reattachSurface() {
        val s = externalSurface ?: surface.holder.surface
        if (s == null || !s.isValid) return
        NativeLib.setSurface(null)
        NativeLib.setSurface(s)
    }

    // ---- 温度・電池 ----
    private var thermalLevel = 0 // 0 = ふつう、1 = 重い設定を少し下げた、2 = もっと下げた
    private var batterySaving = false

    /** 温度が上がる前に（30 秒先の予想で）重い設定を下げる。設定「温度が上がる前に軽くする」 */
    private fun checkThermalForecast() {
        if (Build.VERSION.SDK_INT < 30 || !config.bool("thermalPredict", true)) return
        val pm = getSystemService(PowerManager::class.java) ?: return
        val h = pm.getThermalHeadroom(30)
        if (h.isNaN()) return
        val level = when {
            h > 0.9f -> 2
            h > 0.8f -> 1
            h < 0.6f -> 0
            else -> thermalLevel
        }
        if (level == thermalLevel) return
        thermalLevel = level
        applyLightLevel(maxOf(thermalLevel, cpuLevel))
        if (level > 0) Toast.makeText(this, R.string.thermal_predict_on, Toast.LENGTH_SHORT).show()
    }

    private var cpuLevel = 0
    private var cpuLowCount = 0

    /** CPU の余裕が少なくなりそうなら、遅くなる前に重い設定を下げる（Android 16 以降。設定「CPU の余裕を見て軽くする」） */
    private fun checkCpuHeadroom() {
        if (Build.VERSION.SDK_INT < 36 || !config.bool("cpuHeadroom", true)) return
        val h = cpuHeadroom() ?: return
        val level = when {
            h < 8f -> { cpuLowCount++; if (cpuLowCount >= 2) 2 else cpuLevel }
            h < 18f -> { cpuLowCount++; if (cpuLowCount >= 2) maxOf(1, cpuLevel) else cpuLevel }
            h > 35f -> { cpuLowCount = 0; 0 }
            else -> cpuLevel
        }
        if (level == cpuLevel) return
        cpuLevel = level
        applyLightLevel(maxOf(thermalLevel, cpuLevel))
        if (level > 0) Toast.makeText(this, R.string.cpu_headroom_on, Toast.LENGTH_SHORT).show()
    }

    /** CPU の余裕（0〜100）。使えない端末では null（Android 16 の SystemHealthManager.getCpuHeadroom） */
    private fun cpuHeadroom(): Float? = runCatching {
        val shm = getSystemService(Class.forName("android.os.health.SystemHealthManager")) ?: return null
        val m = shm.javaClass.methods.firstOrNull { it.name == "getCpuHeadroom" && it.parameterTypes.size == 1 } ?: return null
        val params = runCatching {
            val b = Class.forName("android.os.CpuHeadroomParams\$Builder").getConstructor().newInstance()
            b.javaClass.getMethod("build").invoke(b)
        }.getOrNull()
        (m.invoke(shm, params) as? Float)?.takeIf { !it.isNaN() }
    }.getOrNull()

    /** 0 = ふつう、1 = 少し軽く、2 = もっと軽く */
    private fun applyLightLevel(level: Int) {
        when (level) {
            0 -> {
                NativeLib.setScreenEffect(config.screenEffect())
                NativeLib.setRunAhead(config.int("runAhead", 0))
                NativeLib.setPowerSave(config.bool("powerSave", false) || batterySaving)
            }
            1 -> {
                NativeLib.setScreenEffect(0) // 画面効果（GPU の負担）を外す
                NativeLib.setRunAhead(minOf(config.int("runAhead", 0), 1))
            }
            else -> {
                NativeLib.setScreenEffect(0)
                NativeLib.setRunAhead(0)
                NativeLib.setPowerSave(true) // 絵を描く回数を減らす
            }
        }
    }

    /** 電池が少なくなったら省電力にする（充電中は使わない）。設定「電池が少ないときは省電力」 */
    private fun checkBattery() {
        val limit = config.int("batterySaveLevel", 0)
        if (limit <= 0) return
        val bm = getSystemService(android.os.BatteryManager::class.java) ?: return
        val level = bm.getIntProperty(android.os.BatteryManager.BATTERY_PROPERTY_CAPACITY)
        val charging = bm.isCharging
        val want = !charging && level in 1..limit
        if (want == batterySaving) return
        batterySaving = want
        NativeLib.setPowerSave(want || config.bool("powerSave", false))
        if (want) Toast.makeText(this, getString(R.string.battery_save_on, level), Toast.LENGTH_SHORT).show()
    }

    /** 端末が熱くなってきたらランアヘッドを減らす（Android 11 以降） */
    private fun checkThermal() {
        if (Build.VERSION.SDK_INT < 30 || !config.bool("thermalGuard", true)) return
        val pm = getSystemService(PowerManager::class.java) ?: return
        val headroom = pm.getThermalHeadroom(10)
        if (headroom.isNaN()) return
        // 第29弾：熱くなってきたら、高画質の拡大も軽くする（ランアヘッドがなくても）
        if (config.bool("thermalLight", true)) {
            if (!thermalLightOn && headroom > 0.9f) {
                thermalLightOn = true
                NativeLib.setThermalLight(true)
                Toast.makeText(this, R.string.thermal_light_on, Toast.LENGTH_SHORT).show()
            } else if (thermalLightOn && headroom < 0.7f) {
                thermalLightOn = false
                NativeLib.setThermalLight(false)
            }
        }
        val runAhead = config.int("runAhead", 0)
        if (runAhead <= 0) return
        if (!thermalReduced && headroom > 0.95f) {
            thermalReduced = true
            NativeLib.setRunAhead(if (config.bool("runAheadInstance", false)) 1 else 0)
            Toast.makeText(this, R.string.thermal_reduced, Toast.LENGTH_SHORT).show()
        } else if (thermalReduced && headroom < 0.75f) {
            thermalReduced = false
            NativeLib.setRunAhead(runAhead)
        }
    }

    /** カメラの代わりの画像を渡し続ける */
    private fun feedCameraPicture() {
        val bmp = cameraPicture ?: return
        val req = NativeLib.getCameraRequest()
        val tw = req ushr 16
        val th = req and 0xFFFF
        if (tw > 0 && th > 0) NativeLib.setCameraImage(CameraImage.gray(bmp, tw, th), tw, th)
    }

    /** くっきりした振動（Android 11 以降で対応している端末） */
    private var clickVibrator: Vibrator? = null
    private fun clickHaptic(): Boolean {
        if (Build.VERSION.SDK_INT < 30) return false
        val v = clickVibrator ?: (if (Build.VERSION.SDK_INT >= 31) getSystemService(VibratorManager::class.java)?.defaultVibrator
            else @Suppress("DEPRECATION") getSystemService(Vibrator::class.java))?.also { clickVibrator = it } ?: return false
        if (clickSupported == null) clickSupported = v.areAllPrimitivesSupported(VibrationEffect.Composition.PRIMITIVE_CLICK)
        if (clickSupported != true) return false
        val e = clickEffect ?: VibrationEffect.startComposition().addPrimitive(VibrationEffect.Composition.PRIMITIVE_CLICK, 0.7f).compose().also { clickEffect = it }
        v.vibrate(e)
        return true
    }
    private var clickSupported: Boolean? = null
    private var clickEffect: VibrationEffect? = null

    // ---------- メニュー ----------

    private var activeDialog: AlertDialog? = null

    /** 起動時の確認の保留（修復・おすすめ・続きの確認が同じ起動で重ならないようにする列）。
     * 前の確認が出ている間は後からの確認を出さずにここへ積み、前の確認が閉じたときに
     * showDialog の閉じ処理から順番に出し直す（rematchOfferPending と同じ考え方）。
     * 重ねて出してしまうと、上の確認を閉じた時点で closeMenu が走り、下の確認が
     * 表示されたままゲームが再開してしまう */
    private val pendingStartupPrompts = java.util.ArrayDeque<() -> Unit>()

    /** 起動時の確認を出す。前の確認が出ている間（または保留が残っている間）は出さずに保留する */
    private fun offerStartupPrompt(show: () -> Unit) {
        if (activeDialog?.isShowing == true || pendingStartupPrompts.isNotEmpty()) {
            pendingStartupPrompts.addLast(show)
        } else {
            show()
        }
    }

    /** 保留中の起動時の確認を出し直す。ダイアログが出たら true。
     * 確認側がダイアログを出さずに終わる場合（おすすめの項目が無い等）は、続けて次を試す */
    private fun showNextStartupPrompt(): Boolean {
        if (isFinishing || isDestroyed) {
            pendingStartupPrompts.clear()
            return false
        }
        while (pendingStartupPrompts.isNotEmpty()) {
            pendingStartupPrompts.removeFirst().invoke()
            if (activeDialog != null) return true
        }
        return false
    }

    /** ダイアログを出す。最後に出したダイアログが閉じたらゲームを再開する。
     * onShow は、表示される直前（show の前）に呼ばれる側へ渡すための任意の引き渡し */
    private fun showDialog(builder: AlertDialog.Builder, onShow: ((AlertDialog) -> Unit)? = null): AlertDialog {
        // menuOpen が立っている（＝止めて聞く）ダイアログでは、出す前に押下中の入力を
        // 全て離す。表示中は dispatchKeyEvent の menuOpen の門番で離す操作が runAction へ
        // 届かないため、ここで消さないと、表示中に離したボタンが閉じた後も押しっぱなしで
        // 残る。showMenu() と runAction の3分岐は自前でも消しているが、再接続の
        // カウントダウン・再戦の提案・Bluetooth のお知らせ・クイックロードの確認・
        // パネルの確認・ファイル選択や撮影から戻った後の確認など、menuOpen を立てて
        // 直接ここへ来る経路が残っていたため、集約側で一律に行う。既に消えている場合は
        // 各消去が空振りになるだけで無害（releaseAllInputs の頭書きも参照）
        if (menuOpen) releaseAllInputs()
        val d = builder.create()
        activeDialog = d
        d.setOnDismissListener {
            if (activeDialog === d) {
                activeDialog = null
                // 起動時の確認が保留されていたら、再開する前にそちらを出す
                // （出す側が menuOpen と一時停止を立て直すので、ゲームは止まったまま）
                if (!showNextStartupPrompt()) closeMenu()
            }
        }
        if (onShow != null) d.setOnShowListener { onShow(d) }
        d.show()
        BatteryIndicator.menuShown(this) // メニューが開いたのでバッテリー表示を出す
        PadBatteryIndicator.menuShown(this) // コントローラーの電池も読み直して出す
        InputDisplay.menuShown(this) // メニューが開いたので入力表示を隠す
        PokeSeedOverlay.menuShown(this) // メニューが開いたのでシード表示も隠す
        PokeShinyOverlay.menuShown(this) // メニューが開いたので色違い表示も隠す
        PokeGen1WatchOverlay.menuShown(this) // メニューが開いたのでウォッチ表示も隠す
        return d
    }

    /** 画面を塞ぐ表示（メニュー・確認ダイアログ）を出す前に、押下中の入力を全て離す。
     * 表示中は dispatchKeyEvent が menuOpen の門番で離す操作を runAction へ届けないため、
     * ここで消さないと、表示中に離したボタンが閉じた後も押し続けている扱いになる
     * （swapPlayer の「切り替えた瞬間に押しっぱなしにならないよう離す」と同じ作法）。
     * showMenu() と、割り当てキーから showMenu() を通らずに確認ダイアログを出す
     * runAction の QUIT_TO_LIST / SAVE_QUIT_TO_LIST / RESET が自前で呼ぶほか、
     * showDialog の集約が menuOpen の立っているダイアログ全てで呼ぶ */
    private fun releaseAllInputs() {
        pad.releaseAll()
        panelPad?.releaseAll() // 2 つ目の画面のタッチコントローラーの押しっぱなしも離す（メイン画面と同じ）
        setRewind(false)
        // 物理キー・スティック・連射・多人数の蓄積も出す時点で離す
        hwKeys = 0
        axisKeys = 0
        hwTurbo = 0
        triggerLHeld = false
        triggerFastHeld = false
        setFastHold(false) // 押している間だけの早送りも、巻き戻しと同じく落とす
        multiPad.reset()
        pushKeys()
    }

    /** メニューを開く。fromKey はキー（コントローラー）で開いたかどうか
     * （子メニューへ引き継ぐが、選択位置の復元には使わない。復元は
     * コントローラーが接続されているかどうかで決まる。showItems を参照） */
    private fun showMenu(fromKey: Boolean) {
        if (menuOpen) return
        menuOpen = true
        releaseAllInputs()
        NativeLib.setPaused(true)
        ptSync()
        showMainMenu(fromKey)
    }

    /** 今のステートのスロット（RetroArch のように、メニューの上から選んだスロットへすぐセーブ・ロード） */
    private var stateSlot: Int
        get() = config.game.getInt("stateSlot", 1).coerceIn(1, SLOTS)
        set(v) { config.game.edit().putInt("stateSlot", v).apply() }

    /** メニューのスロット行の文字（スロットに名前が付いていれば後ろに足し、ロック中ならその印も足して出す） */
    private fun slotText(res: Int, slot: Int): String =
        slotText(res, slot, store.stateName(romName, slot), store.stateLocked(romName, slot))

    /** slotText の、名前とロックを読み込み済みの値で組み立てる形。
     * 名前（.ssnames）とロック（.sslocks）は呼ぶたびにファイルを読み直すので、
     * 同じスロットの行を複数作るときは、先に 1 回だけ読んでこちらへ渡す
     * （メインメニューは同じスロットで 3 行作るため、そのままでは 6 回読み直していた） */
    private fun slotText(res: Int, slot: Int, name: String?, locked: Boolean): String {
        val base = getString(res, slot)
        var s = if (name.isNullOrEmpty()) base else "$base: $name"
        if (locked) s += getString(R.string.slot_locked_suffix)
        return s
    }

    private fun saveSlot(slot: Int) {
        // ロック中のスロットは上書きしない。ここが手動セーブ・クイックセーブ共通の唯一の経路なので、
        // 履歴への取り込み（captureStateHistory）もこの先には進まない
        if (store.stateLocked(romName, slot)) {
            Toast.makeText(this, getString(R.string.slot_save_locked, slot), Toast.LENGTH_SHORT).show()
            return
        }
        val file = store.stateFile(romName, slot)
        // 上書きする前に、今あるステートを履歴へ残す（失敗しても保存は止めない）
        store.captureStateHistory(romName, slot)
        // 非同期保存では saveState は書き込み係へ渡せた時点で成功を返すため、実際の書き込みの成否を待ち合わせてから知らせる
        val ok = NativeLib.saveState(file.absolutePath) && NativeLib.flushWritesOk()
        if (ok) { saveThumb(slot); markStateVersion(file) }
        Toast.makeText(this, if (ok) getString(R.string.state_saved, slot) else getString(R.string.state_failed), Toast.LENGTH_SHORT).show()
    }

    private fun loadSlot(slot: Int) {
        val file = store.stateFile(romName, slot)
        if (!file.exists()) {
            Toast.makeText(this, R.string.slot_empty, Toast.LENGTH_SHORT).show()
            return
        }
        confirmStateVersion(file) { loadStateOrSwitch(file, getString(R.string.state_loaded, slot)) }
    }

    /**
     * 「対戦後の再戦」をこの場で提案できるか（正常な終わりのときだけ）。
     * つながっている最中にユーザー自身が終了を選んだ場合だけ true。
     * 切れた場合は自動再接続と「もう一度」の提案が受け持つ（RematchOffer が境界を決める）。
     */
    private fun cleanEndRematchOffer(): Boolean {
        val plan = netPlan ?: return false
        return if (plan.method == NetMethod.ROLLBACK) {
            val r = NativeLib.getRollbackStats() ?: return false
            RematchOffer.onCleanExit(plan.method, r[0] == 2, r.size > 9 && r[9] == 0)
        } else {
            RematchOffer.onCleanExit(plan.method, (NativeLib.getNetStatus() and 0xFF) == 2, false)
        }
    }

    /**
     * リセットの確認（全ての入口で共通）。OK で従来どおりリセットし、キャンセルでは何もしない。
     * guard は入口ごとの従来動作に合わせる（割り当てキー・パネル経由は見張りの再有効化つき、
     * ゲーム中のメニュー経由は従来どおり再有効化なし）
     */
    private fun confirmReset(guard: Boolean) {
        showDialog(PadDialog(this)
            .setTitle(R.string.game_reset_confirm_title)
            .setMessage(R.string.game_reset_confirm_msg)
            .setNegativeButton(android.R.string.cancel, null)
            .setPositiveButton(R.string.menu_reset) { _, _ ->
                NativeLib.reset()
                if (guard) NativeLib.guardSetEnabled(true)
            })
    }

    /**
     * パネルのスクリーンショットの確認（2026-12-18 のユーザー指示：パネルからの
     * スクリーンショットと録画は、するかどうかのポップアップを出す）。
     * 出し方はリセットの確認と同じ（止めてから聞き、閉じれば showDialog の後始末が再開する）。
     * 肯定で従来どおり撮る。パネル専用の門番で、キー割り当て・上の画面のメニューからは従来どおり即時
     */
    private fun confirmPanelScreenshot() {
        if (activeDialog?.isShowing == true) return // 別のダイアログが出ている間は重ねない
        menuOpen = true
        NativeLib.setPaused(true)
        ptSync()
        showDialog(PadDialog(this)
            .setTitle(R.string.panel_shot_confirm_title)
            .setNegativeButton(android.R.string.cancel, null)
            .setPositiveButton(R.string.act_screenshot) { _, _ -> takeScreenshot() })
    }

    /** パネルの録画の確認。録画中でないときは開始の確認、録画中は停止の確認を出す */
    private fun confirmPanelRecord() {
        if (activeDialog?.isShowing == true) return // 別のダイアログが出ている間は重ねない
        menuOpen = true
        NativeLib.setPaused(true)
        ptSync()
        if (recorder != null) {
            showDialog(PadDialog(this)
                .setTitle(R.string.panel_record_stop_confirm_title)
                .setNegativeButton(android.R.string.cancel, null)
                .setPositiveButton(R.string.act_record) { _, _ -> stopRecording() })
        } else {
            showDialog(PadDialog(this)
                .setTitle(R.string.panel_record_start_confirm_title)
                .setNegativeButton(android.R.string.cancel, null)
                .setPositiveButton(R.string.act_record) { _, _ -> startRecording() })
        }
    }

    /** 「終了して一覧に戻る」の確認（本当に戻るか聞く）。対戦中なら「再戦する」も選べる */
    private fun confirmQuitToList() {
        val b = PadDialog(this)
            .setTitle(R.string.quit_confirm_title)
            .setMessage(R.string.quit_confirm_msg)
            .setNegativeButton(android.R.string.cancel, null)
            .setPositiveButton(R.string.menu_quit) { _, _ -> finish() }
        if (cleanEndRematchOffer()) b.setNeutralButton(R.string.rematch_again) { _, _ -> rematchNetplay() }
        showDialog(b)
    }

    /**
     * 「状態を保存して一覧に戻る」の確認。保存先はスロットとは別の専用ファイルで、
     * 次回そのゲームを起動したときに読み込むか聞く（askLoadResumeState）
     */
    private fun confirmSaveQuit() {
        val b = PadDialog(this)
            .setTitle(R.string.save_quit_confirm_title)
            .setMessage(R.string.save_quit_confirm_msg)
            .setNegativeButton(android.R.string.cancel, null)
            .setPositiveButton(R.string.save_quit_do) { _, _ ->
                val file = store.resumeStateFile(romName)
                // 非同期保存では saveState は書き込み係へ渡せた時点で成功を返すため、実際の書き込みの成否を待ち合わせてから知らせ・終了する
                val ok = NativeLib.saveState(file.absolutePath) && NativeLib.flushWritesOk()
                if (ok) markStateVersion(file)
                Toast.makeText(this, if (ok) R.string.state_saved_resume else R.string.state_failed, Toast.LENGTH_SHORT).show()
                if (ok) finish() // 保存できなかったときは、続きを失わないようゲームに残る
            }
        // 対戦中なら「再戦する」も選べる（再戦は同じ設定で起動し直すので、続きステートは保存しない）
        if (cleanEndRematchOffer()) b.setNeutralButton(R.string.rematch_again) { _, _ -> rematchNetplay() }
        showDialog(b)
    }

    /** 専用の続きステートと、その書き添え（版・設定）を消す */
    private fun deleteResumeState(file: File) {
        runCatching { file.delete() }
        runCatching { StateVersion.file(file).delete() }
        runCatching { sigFile(file).delete() }
    }

    /**
     * 起動したとき：「状態を保存して一覧に戻る」で保存した専用ステートがあれば、読み込むか聞く。
     * 初期位置は「読み込む」（肯定ボタン）。どちらを選んでも、使い終わった専用ステートは消す（毎回聞かれないように）
     */
    private fun askLoadResumeState(file: File) {
        if (StateVersion.differs(file, NativeLib.getRomCrc()) != null) {
            // パッチの版が変わった：続きからのステートは読み込まない（おかしくなることがあるため）。聞かずに消す
            deleteResumeState(file)
            Toast.makeText(this, R.string.state_resume_other_version, Toast.LENGTH_LONG).show()
            return
        }
        menuOpen = true
        NativeLib.setPaused(true)
        ptSync()
        showDialog(PadDialog(this)
            .setTitle(R.string.resume_state_title)
            .setMessage(R.string.resume_state_msg)
            .setPositiveButton(R.string.resume_state_load) { _, _ ->
                val ok = NativeLib.loadState(file.absolutePath)
                // 読み込みに失敗したときは消さない（成功したときだけ消す。
                // 失敗でも消すと、直せる状態でも続きそのものが失われる）
                if (ok) deleteResumeState(file)
                Toast.makeText(this, if (ok) R.string.resumed else R.string.state_failed, Toast.LENGTH_SHORT).show()
                // ここから遊びが始まる：カービィのセッション中心を、回答の直前までの
                // サンプルの平均に固定する（タッチで閉じる流れではキー入力が来ないため）
                if (kirbyCentre.freeze()) logKirbyCentreFixed("resume")
                if (kirbyPhone.freeze()) logKirbyPhoneCentreFixed("resume")
            }
            .setNegativeButton(R.string.resume_state_skip) { _, _ ->
                deleteResumeState(file)
                if (kirbyCentre.freeze()) logKirbyCentreFixed("resume")
                if (kirbyPhone.freeze()) logKirbyPhoneCentreFixed("resume")
            }
            .setCancelable(false))
    }

    /** メニューごとに覚えた選択位置（次に開いたとき、同じ項目から始めるため）。
     * キーは表示名ではなく、呼び出し側が渡す固定の ID（表示名はゲームの題名や
     * 言語で変わり、同じメニューでもキーがぶれて位置が引き継げなかった） */
    private val menuPositions = HashMap<String, Int>()

    /** メニューごとに覚えた、選択行の表示位置（リストの先頭からのずれ、px）。
     * 位置だけ戻すと ListView.setSelection の仕様で選択行が一番上に置かれてしまい、
     * 上にあった行が見えなくなる。行の位置と対で覚えて、表示窓ごと元に戻す */
    private val menuViewTops = HashMap<String, Int>()

    /** メニューごとに覚えた、選択行の項目の文言（位置と対で覚える）。
     * 復元は番号ではなくこの文言で引き直す：メインメニューの「ロードの取り消し」や
     * スロット操作一覧の「名前を消す」のように、途中に条件で出入りする項目があると
     * 番号がずれて、記録した番号のままでは別の項目から始まってしまうため。
     * 文言が今の一覧に見つからないとき（その項目自体が消えた、文言が変わった等）は、
     * 従来どおり番号で戻す */
    private val menuPositionLabels = HashMap<String, String>()

    /** コントローラーが接続されているか（メニューを出すたびに、その時点の入力機器を調べる）。
     * 接続されているときだけ、メニューの選択位置を前回から始める */
    private fun controllerConnected(): Boolean =
        InputDevice.getDeviceIds().any { id ->
            val dev = InputDevice.getDevice(id) ?: return@any false
            dev.sources and (InputDevice.SOURCE_GAMEPAD or InputDevice.SOURCE_JOYSTICK or InputDevice.SOURCE_DPAD) != 0
        }

    /**
     * 項目の一覧を出す。戻るで閉じたら、parent があればそこへ戻る（RetroArch のメニューと同じ）。
     * onSide があるときは、選んでいる行でコントローラーの十字キー左右が効く（上下移動・決定・戻るは従来どおり）。
     * onSide は（行, 向き -1=左/+1=右）を受けて、書き換える行と新しい文言の対応を返す（その行で左右が効かなければ null）。
     * 選択位置はメニューごとに覚える。コントローラーが接続されているときは、開き方
     * （画面の「≡」ボタン、コントローラーのキー、戻るキー）によらず前回の位置から始める
     * （セーブステートなど、同じ項目を繰り返し使うときに毎回移動しなくて済むように）。
     * コントローラーが接続されていないときは、今までどおり先頭から始める。
     * （前の版はキーで開いたとき（fromKey）だけ復元していたが、コントローラー接続時は
     * 画面のパッドが隠れて「≡」ボタン（タッチ）でしか開けず、復元が一度も働かなかった）
     * 位置の記録は、開いている間に選んでいる行が変わるたびに行う。前は閉じるときに
     * selectedItemPosition を読んでいたが、タッチで開いた流れではタッチモードで
     * 選択位置が無く（-1）、何も記録されないままだった
     * 復元は、位置と表示位置（選択行の先頭からのずれ）を対で戻す。setSelection は
     * 選択行を一番上に置くため、位置だけ戻すと表示窓がずれて上の行が見えなくなる
     * （v1.0.6 の実機報告）。また、タッチで開いたときはタッチモードのままだと
     * 選択できていても灰色（セレクタ）が描かれないため、復元時は
     * requestFocusFromTouch でタッチモードを抜けてから行を選ぶ
     */
    private fun showItems(id: String, title: String, items: List<Pair<String, () -> Unit>>, parent: (() -> Unit)?,
                          fromKey: Boolean,
                          onSide: ((Int, Int) -> Map<Int, String>?)? = null) {
        val labels = items.map { it.first }.toTypedArray()
        // 復元する位置（コントローラーが接続されているときだけ、開き方によらない。
        // 表示のたびに controllerConnected() で調べる。前回無ければ先頭のまま）。
        // 番号はそのまま使わず、記録したときの項目の文言で引き直す：条件で出入りする
        // 項目が途中に挟まって番号がずれていても、同じ項目から始めるため。
        // 記録した番号の行が今も同じ文言ならそのまま（顔ぶれが変わっていない場合の
        // 従来の動き）、文言が見つからなければ番号のまま使う
        val saved = if (controllerConnected() && items.isNotEmpty()) menuPositions[id]?.let { pos ->
            val lbl = menuPositionLabels[id]
            val resolved = if (lbl != null) {
                val matches = labels.indices.filter { labels[it] == lbl }
                if (pos in matches) pos else matches.firstOrNull() ?: pos
            } else pos
            resolved.coerceIn(0, items.size - 1)
        } else null
        // 復元する表示位置（選択行がリストの先頭からどれだけ下にあったか）。
        // setSelection は選択行を一番上に置く動きをするため、位置だけ戻すと表示窓がずれる
        val savedTop = if (saved != null) menuViewTops[id] ?: 0 else 0
        var listRef: ListView? = null // 選んだ行の表示位置を測るための ListView（ダイアログ生成の後に差す）
        val d = showDialog(PadDialog(this)
            .setTitle(title)
            .setItems(labels) { _, which ->
                menuPositions[id] = which // 選んだ位置を覚える
                if (which in labels.indices) menuPositionLabels[id] = labels[which] // 項目の文言も対で覚える（復元時の引き直し用）
                // 表示位置も対で覚える（タップで選んだときは選択の変化が来ないため、ここで測る）
                listRef?.let { lv ->
                    val ci = which - lv.firstVisiblePosition
                    if (ci in 0 until lv.childCount) menuViewTops[id] = lv.getChildAt(ci).top - lv.paddingTop
                }
                items[which].second()
            }, onShow = { dlg ->
                // 復元は、ダイアログが出て最初のレイアウトが終わってから 1 回だけ行う。
                // ・setSelectionFromTop(位置, 表示位置) で、選択行と表示窓を一緒に元へ戻す
                //   （setSelection は選択行を一番上に置いてしまう。前は出す直後に
                //   setSelection して、さらに post でもう一度書いていたため、
                //   表示側の処理と競合して外れることがあった）
                // ・requestFocusFromTouch でタッチモードを抜けてからフォーカスを取る。
                //   タッチモードのままだと、選択できていても灰色（セレクタ）が描かれない
                //   （「≡」ボタンなど、タッチで開いたときに起きる）
                val lv = dlg.listView
                if (saved != null && lv != null) {
                    lv.viewTreeObserver.addOnGlobalLayoutListener(object : ViewTreeObserver.OnGlobalLayoutListener {
                        override fun onGlobalLayout() {
                            lv.viewTreeObserver.removeOnGlobalLayoutListener(this)
                            val p = saved ?: return
                            if (dlg.isShowing) {
                                lv.requestFocusFromTouch()
                                // 記録が古くて範囲外の場合に備え、選択行が画面内に入る範囲へ丸める
                                val rowH = lv.getChildAt(0)?.height ?: 0
                                val maxTop = (lv.height - lv.paddingTop - lv.paddingBottom - rowH).coerceAtLeast(0)
                                lv.setSelectionFromTop(p, savedTop.coerceIn(0, maxTop))
                            }
                        }
                    })
                }
            })
        listRef = d.listView
        d.setOnCancelListener {
            // 位置は開いている間に記録し続けるので、閉じるときに読む必要はない。
            // 親のメニューへ戻る（従来どおり）
            parent?.invoke()
        }
        // 開いている間、選んでいる行が変わるたびに覚える（十字キーでの移動も拾う）。
        // 表示位置（選択行の先頭からのずれ）も対で覚える
        d.listView?.setOnItemSelectedListener(object : AdapterView.OnItemSelectedListener {
            override fun onItemSelected(parentView: AdapterView<*>?, view: View?, position: Int, rowId: Long) {
                menuPositions[id] = position
                if (position in labels.indices) menuPositionLabels[id] = labels[position] // 項目の文言も対で覚える（復元時の引き直し用）
                val lv = parentView as? ListView ?: return
                val ci = position - lv.firstVisiblePosition
                val row = if (ci in 0 until lv.childCount) lv.getChildAt(ci) else view
                if (row != null) menuViewTops[id] = row.top - lv.paddingTop
            }
            override fun onNothingSelected(parentView: AdapterView<*>?) {}
        })
        if (onSide != null) {
            val lv = d.listView
            lv?.setOnKeyListener { _, keyCode, event ->
                if (event.action != KeyEvent.ACTION_DOWN) return@setOnKeyListener false
                val dir = when (keyCode) {
                    KeyEvent.KEYCODE_DPAD_LEFT -> -1
                    KeyEvent.KEYCODE_DPAD_RIGHT -> 1
                    else -> return@setOnKeyListener false
                }
                val pos = lv.selectedItemPosition
                if (pos < 0) return@setOnKeyListener false
                val updates = onSide(pos, dir) ?: return@setOnKeyListener false
                for ((p, text) in updates) if (p in labels.indices) labels[p] = text
                (lv.adapter as? ArrayAdapter<*>)?.notifyDataSetChanged()
                for ((p, text) in updates) {
                    val row = lv.getChildAt(p - lv.firstVisiblePosition) ?: continue
                    val tv = row as? TextView ?: row.findViewById<TextView>(android.R.id.text1)
                    tv?.text = text
                }
                true
            }
        }
    }

    private fun sub(label: Int) = getString(label) + "  ›"

    /** ゲーム中のメニュー（よく使うものを上に、ほかは分類ごとの中へ）。
     * fromKey はキーで開いたかどうかで、そのまま子メニューへ引き継ぐ
     * （選択位置の復元は fromKey ではなく、コントローラーの接続で決まる） */
    private fun showMainMenu(fromKey: Boolean) {
        val items = ArrayList<Pair<String, () -> Unit>>()
        val slot = stateSlot
        // スロットの名前とロックは 3 行で共用するので、先に 1 回だけ読む（slotText の注記を参照）
        val slotNames = store.stateNames(romName)
        val slotLocks = store.stateLocks(romName)
        items += getString(R.string.menu_resume) to { } // 閉じればゲームに戻る
        items += slotText(R.string.menu_save_slot, slot, slotNames[slot], slot in slotLocks) to { saveSlot(stateSlot) } // スロットは左右で変わるので、その時点の番号で動く
        items += slotText(R.string.menu_load_slot, slot, slotNames[slot], slot in slotLocks) to { loadSlot(stateSlot) }
        val slotRow = items.size
        items += slotText(R.string.menu_slot_choose, slot, slotNames[slot], slot in slotLocks) to { chooseStateSlot(fromKey) }
        if (NativeLib.canUndoLoadState()) items += getString(R.string.menu_undo_load) to {
            val ok = NativeLib.undoLoadState()
            Toast.makeText(this, if (ok) R.string.undo_load_done else R.string.state_failed, Toast.LENGTH_SHORT).show()
        }
        // 下画面にコンパニオンを表示している間だけ出す：全画面のコンパニオンを閉じて、通常のパネル表示へ戻す
        if (panelScreen?.companionMode != null) items += getString(R.string.menu_companion_close) to {
            panelScreen?.closeCompanion()
        }
        if (!linked) items += getString(if (fastForward) R.string.menu_ff_stop else R.string.menu_ff_start) to { toggleFastForward() }
        if (!linked) items += getString(R.string.menu_slow) to { chooseSlowMotion(fromKey) }
        // ロールバック通信の観戦中：空いた席に入る
        if (netPlan?.method == NetMethod.ROLLBACK && (NativeLib.getRollbackStats()?.let { it.size > 9 && it[0] == 2 && it[9] == 0 } == true)) {
            items += getString(R.string.rb_join_seat) to {
                NativeLib.rbRequestJoin()
                Toast.makeText(this, R.string.rb_join_asked, Toast.LENGTH_SHORT).show()
                handler.postDelayed({
                    val r = NativeLib.getRollbackStats()
                    if (r != null && r.size > 14 && r[14] == 1) Toast.makeText(this, R.string.rb_join_none, Toast.LENGTH_LONG).show()
                }, 2000)
                Unit
            }
        }
        items += sub(R.string.menu_cat_state) to { showStateMenu(fromKey) }
        items += sub(R.string.menu_cat_record) to { showRecordMenu(fromKey) }
        items += sub(R.string.menu_cat_tools) to { showToolsMenu(fromKey) }
        // 「ポケモン」は 1 項目だけ。対応するポケモンだと同定できたとき（機能が 1 つ以上あるとき）だけ出す
        val pokeFeatures = PokeGameDetect.featuresFor(bootPokeDetection)
        if (pokeFeatures.isNotEmpty()) items += getString(R.string.poke_hub_title) to { showPokeHub(fromKey, pokeFeatures) }
        // 「バグ技支援」は「ポケモン」の直下に 1 項目だけ。第 1 世代ポケモンと積極同定できて
        // 機能が 1 つ以上あるときだけ出す（第 2・3 世代／非ポケモン／不明では絶対に出さない）
        val gen1Features = PokeGen1Hub.featuresOf(bootGen1Detection)
        if (gen1Features.isNotEmpty()) items += getString(R.string.gen1_hub_title) to { showGen1Hub(fromKey, gen1Features) }
        if (deviceMenuAvailable()) items += sub(R.string.menu_cat_devices) to { showDeviceMenu(fromKey) }
        items += sub(R.string.menu_cat_settings) to { showSettingsMenu(fromKey) }
        items += sub(R.string.menu_cat_help) to { showHelpMenu(fromKey) }
        items += getString(R.string.menu_reset) to { confirmReset(guard = false) }
        items += getString(R.string.menu_quit) to { confirmQuitToList() } // 確認を出してから一覧に戻る
        items += getString(R.string.menu_save_quit) to { confirmSaveQuit() } // 一番下：「状態を保存して一覧に戻る」（「mGBAを終了」はゲーム中のメニューには出さない）
        showItems("main", displayGameTitle().ifEmpty { romName.substringBeforeLast('.') }, items, null, fromKey) { pos, dir ->
            // 「ステートのスロット」の行にいるときだけ、十字キー左右で番号をその場で変える（端では反対側へ回る）
            if (pos != slotRow) null else {
                val next = (stateSlot - 1 + dir + SLOTS) % SLOTS + 1
                stateSlot = next
                // 3 行分とも、名前とロックは 1 回だけ読んで使い回す
                val names = store.stateNames(romName)
                val locks = store.stateLocks(romName)
                mapOf(
                    slotRow - 2 to slotText(R.string.menu_save_slot, next, names[next], next in locks),
                    slotRow - 1 to slotText(R.string.menu_load_slot, next, names[next], next in locks),
                    slotRow to slotText(R.string.menu_slot_choose, next, names[next], next in locks))
            }
        }
    }

    /** スロットを選ぶ（スロットごとの絵と日時つき。名前が付いていれば、日時の前に出す。ロック中なら印も出す） */
    private fun chooseStateSlot(fromKey: Boolean) {
        val fmt = SimpleDateFormat("M/d HH:mm", Locale.JAPAN)
        val names = store.stateNames(romName)
        val locks = store.stateLocks(romName)
        val labels = (1..SLOTS).map { n ->
            val f = store.stateFile(romName, n)
            getString(R.string.slot_label, n) + "　" + (if (f.exists()) (names[n]?.let { "$it　" } ?: "") + fmt.format(Date(f.lastModified())) else getString(R.string.slot_empty)) + (if (n in locks) getString(R.string.slot_locked_suffix) else "") + (if (n == stateSlot) "  ◀" else "")
        }
        showItems("slot", getString(R.string.menu_slot_title), labels.mapIndexed { i, l -> l to {
            val n = i + 1
            // ステートがあるスロットは「使う／名前」の操作を挟む（空のスロットは今までどおり、その場で選ぶ）
            if (store.stateFile(romName, n).exists()) showSlotActions(n, fromKey) else { stateSlot = n; showMainMenu(fromKey) }
        } }, { showMainMenu(fromKey) }, fromKey)
    }

    /** ステートがあるスロットの操作（使う／名前を付ける・変える／名前を消す／ロックの付け外し）。戻るとスロット一覧へ */
    private fun showSlotActions(slot: Int, fromKey: Boolean) {
        val name = store.stateName(romName, slot)
        val items = ArrayList<Pair<String, () -> Unit>>()
        items += getString(R.string.slot_use) to { stateSlot = slot; showMainMenu(fromKey) }
        // サムネイルが読めるスロットだけ「画像を大きく見る」を出す（無い・壊れている画像は無いものとして扱い、項目自体を出さない）
        val thumb = runCatching { BitmapFactory.decodeFile(store.stateThumb(romName, slot).absolutePath) }.getOrNull()
        if (thumb != null) items += getString(R.string.slot_view_image) to { showSlotThumb(slot, thumb, fromKey) }
        if (store.stateHistory(romName, slot).isNotEmpty()) items += getString(R.string.slot_history) to { showStateHistory(slot, fromKey) }
        items += getString(R.string.slot_copy_to) to { chooseCopyDest(slot, fromKey) }
        items += getString(if (name == null) R.string.slot_name_set else R.string.friend_rename) to { editStateName(slot, fromKey) }
        if (name != null) items += getString(R.string.slot_name_clear) to {
            store.setStateName(romName, slot, null)
            chooseStateSlot(fromKey)
        }
        val locked = store.stateLocked(romName, slot)
        items += getString(if (locked) R.string.slot_unlock else R.string.slot_lock) to {
            store.setStateLocked(romName, slot, !locked)
            chooseStateSlot(fromKey)
        }
        // 位置記録の ID はスロットごとに分ける（共通 ID だと、項目の顔ぶれが違う別の
        // スロットの位置が復元されてしまう）
        showItems("slotact$slot", getString(R.string.slot_label, slot), items, { chooseStateSlot(fromKey) }, fromKey)
    }

    /**
     * スロットのサムネイルを大きく見る（表示だけ。ステート本体の読み書きは一切しない）。
     * 拡大はニアレストネイバー（BitmapDrawable の補間を切る）で、ドット絵の輪郭を保つ。
     * 閉じる（ボタン・戻るのどちらでも）スロットの操作一覧へ戻り、選んでいた位置は
     * showItems の位置記録（スロットごとの "slotact<番号>"）でそのまま復元される
     */
    private fun showSlotThumb(slot: Int, bmp: Bitmap, fromKey: Boolean) {
        val d = resources.displayMetrics.density
        // 表示の大きさ：幅は画面幅からダイアログの余白を引いた分いっぱい、高さは画面の6割まで。比率は画像のまま
        val maxW = (resources.displayMetrics.widthPixels - (56 * d).toInt()).coerceAtLeast(1)
        val maxH = (resources.displayMetrics.heightPixels * 0.6f).toInt().coerceAtLeast(1)
        var w = maxW
        var h = w * bmp.height / bmp.width
        if (h > maxH) { h = maxH; w = h * bmp.width / bmp.height }
        val img = ImageView(this).apply {
            // drawable 側のフィルタ（補間）を切ると、拡大表示がニアレストネイバーになる
            val dr = android.graphics.drawable.BitmapDrawable(resources, bmp)
            dr.paint.isFilterBitmap = false
            setImageDrawable(dr)
            scaleType = ImageView.ScaleType.FIT_CENTER
            contentDescription = getString(R.string.slot_view_image)
        }
        val box = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding((20 * d).toInt(), (12 * d).toInt(), (20 * d).toInt(), 0)
            addView(img, LinearLayout.LayoutParams(w, h))
        }
        // 題はスロット一覧と同じ並び（スロット番号・名前・日時）
        val fmt = SimpleDateFormat("M/d HH:mm", Locale.JAPAN)
        val f = store.stateFile(romName, slot)
        val title = getString(R.string.slot_label, slot) + "　" + (store.stateName(romName, slot)?.let { "$it　" } ?: "") + fmt.format(Date(f.lastModified()))
        val dlg = showDialog(PadDialog(this)
            .setTitle(title)
            .setView(box)
            .setPositiveButton(R.string.mem_close) { _, _ -> showSlotActions(slot, fromKey) },
            onShow = { it.getButton(android.content.DialogInterface.BUTTON_POSITIVE)?.requestFocus() })
        dlg.setOnCancelListener { showSlotActions(slot, fromKey) }
    }

    /** コピー先のスロットを選ぶ（コピー元自身は出さない。一覧の作りはスロット選択と同じ）。戻るとスロットの操作へ */
    private fun chooseCopyDest(slot: Int, fromKey: Boolean) {
        val fmt = SimpleDateFormat("M/d HH:mm", Locale.JAPAN)
        val names = store.stateNames(romName)
        val locks = store.stateLocks(romName)
        val dests = (1..SLOTS).filter { it != slot }
        val labels = dests.map { n ->
            val f = store.stateFile(romName, n)
            getString(R.string.slot_label, n) + "　" + (if (f.exists()) (names[n]?.let { "$it　" } ?: "") + fmt.format(Date(f.lastModified())) else getString(R.string.slot_empty)) + (if (n in locks) getString(R.string.slot_locked_suffix) else "")
        }
        showItems("slotcopy$slot", getString(R.string.slot_copy_title, slot), labels.mapIndexed { i, l -> l to {
            doCopyState(slot, dests[i], fromKey)
        } }, { showSlotActions(slot, fromKey) }, fromKey)
    }

    /**
     * ステートを別のスロットへコピーする。ロック中のコピー先は断る。
     * コピー先に今のステートがある場合は確認を出す（今のものはコピー時に履歴へ残るので取り消せる）。
     * 空のコピー先へはそのままコピーする
     */
    private fun doCopyState(from: Int, to: Int, fromKey: Boolean) {
        // ロック中のスロットへは写さない（写す＝スロットへの上書き。RomStore 側でも同じ確認をしている）
        if (store.stateLocked(romName, to)) {
            Toast.makeText(this, getString(R.string.slot_save_locked, to), Toast.LENGTH_SHORT).show()
            chooseCopyDest(from, fromKey)
            return
        }
        if (store.stateFile(romName, to).exists()) {
            val d = showDialog(PadDialog(this)
                .setTitle(R.string.slot_copy_to)
                .setMessage(getString(R.string.slot_copy_confirm, to))
                // ボタンのタップでは OnCancelListener が呼ばれないので、戻るキーと動きを揃えるため
                // キャンセルボタンにも同じ戻り先を持たせる（ほかのスロット系ダイアログも同じ）
                .setNegativeButton(android.R.string.cancel) { _, _ -> chooseCopyDest(from, fromKey) }
                .setPositiveButton(android.R.string.ok) { _, _ ->
                    val ok = store.copyStateToSlot(romName, from, to)
                    Toast.makeText(this, if (ok) getString(R.string.slot_copied, to) else getString(R.string.state_failed), Toast.LENGTH_SHORT).show()
                    chooseStateSlot(fromKey)
                })
            d.setOnCancelListener { chooseCopyDest(from, fromKey) }
        } else {
            val ok = store.copyStateToSlot(romName, from, to)
            Toast.makeText(this, if (ok) getString(R.string.slot_copied, to) else getString(R.string.state_failed), Toast.LENGTH_SHORT).show()
            chooseStateSlot(fromKey)
        }
    }

    /**
     * スロットの履歴（上書き前のステート）の一覧。選ぶと確認を出してからスロットへ戻す。
     * 戻すと、そのスロットのステートが選んだ世代のものになる（読み込みは従来どおりスロットから行う）。
     * 今スロットにあるものは戻す前に履歴へ写されるので、戻す操作自体も取り消せる
     */
    private fun showStateHistory(slot: Int, fromKey: Boolean) {
        val hist = store.stateHistory(romName, slot)
        if (hist.isEmpty()) { chooseStateSlot(fromKey); return }
        val fmt = SimpleDateFormat("M/d HH:mm", Locale.JAPAN)
        val labels = hist.map { fmt.format(Date(it.lastModified())) }
        val name = store.stateName(romName, slot)
        val title = getString(R.string.slot_history_title, slot) + (name?.let { ": $it" } ?: "")
        // 位置記録の ID はスロットごとに分ける（履歴の件数がスロットごとに違うため、
        // 共通 ID だと別のスロットの位置が復元されてしまう）
        showItems("slothist$slot", title, labels.mapIndexed { i, l -> l to {
            val d = showDialog(PadDialog(this)
                .setTitle(R.string.slot_history)
                .setMessage(getString(R.string.slot_history_confirm, slot, labels[i]))
                .setNegativeButton(android.R.string.cancel) { _, _ -> showStateHistory(slot, fromKey) }
                .setPositiveButton(android.R.string.ok) { _, _ ->
                    // ロック中のスロットへは戻さない（戻す＝スロットへの上書き。RomStore 側でも同じ確認をしている）
                    if (store.stateLocked(romName, slot)) {
                        Toast.makeText(this, getString(R.string.slot_restore_locked, slot), Toast.LENGTH_SHORT).show()
                    } else {
                        val ok = store.restoreStateHistory(romName, slot, hist[i])
                        Toast.makeText(this, if (ok) getString(R.string.slot_history_restored, slot) else getString(R.string.state_failed), Toast.LENGTH_SHORT).show()
                    }
                    chooseStateSlot(fromKey)
                })
            d.setOnCancelListener { showStateHistory(slot, fromKey) }
        } }, { showSlotActions(slot, fromKey) }, fromKey)
    }

    /** スロットの名前を入力する（空で OK なら名前を消す）。OK でもキャンセルでもスロット一覧へ戻る */
    private fun editStateName(slot: Int, fromKey: Boolean) {
        val name = store.stateName(romName, slot)
        val input = EditText(this).apply {
            setHint(R.string.friend_name)
            setText(name ?: "")
            inputType = InputType.TYPE_CLASS_TEXT
            setSelection(text.length)
        }
        val d = showDialog(PadDialog(this)
            .setTitle(if (name == null) R.string.slot_name_set else R.string.friend_rename)
            .setView(input)
            .setPositiveButton(android.R.string.ok) { _, _ ->
                store.setStateName(romName, slot, input.text.toString())
                chooseStateSlot(fromKey)
            }
            .setNegativeButton(android.R.string.cancel) { _, _ -> chooseStateSlot(fromKey) })
        d.setOnCancelListener { chooseStateSlot(fromKey) }
    }

    private fun showStateMenu(fromKey: Boolean) {
        val items = ArrayList<Pair<String, () -> Unit>>()
        items += getString(R.string.menu_state_export) to { exportState.launch(store.saveKey(romName) + "_" + MediaSaver.stamp() + ".ss") }
        items += getString(R.string.menu_state_import) to { importState.launch(arrayOf("*/*")) }
        items += getString(R.string.menu_state_export_ra) to { exportState.launch(store.saveKey(romName) + ".state") } // RetroArch（mGBA コア）はこの形をそのまま読める
        items += getString(R.string.menu_restart_fresh) to { confirmFresh() }
        showItems("state", getString(R.string.menu_cat_state), items, { showMainMenu(fromKey) }, fromKey)
    }

    private fun showRecordMenu(fromKey: Boolean) {
        val items = ArrayList<Pair<String, () -> Unit>>()
        items += getString(R.string.menu_screenshot) to { takeScreenshot() }
        items += getString(if (recorder != null) R.string.menu_record_stop else R.string.menu_record_start) to { if (recorder != null) stopRecording() else startRecording() }
        items += getString(R.string.menu_movie) to { showMovieMenu(fromKey) }
        showItems("record", getString(R.string.menu_cat_record), items, { showMainMenu(fromKey) }, fromKey)
    }

    private fun showToolsMenu(fromKey: Boolean) {
        val items = ArrayList<Pair<String, () -> Unit>>()
        items += getString(R.string.menu_cheats) to { CheatsActivity.open(this, romName, inGame = true) }
        if (cheevos != null) items += getString(R.string.menu_cheevos) to { showCheevos(fromKey) }
        items += getString(R.string.menu_memory) to { activeDialog = null; MemorySearchDialog(this, store.cheatFile(romName), cheatLoadPath = { store.cheatLoadPath(romName) }) { closeMenu() }.show() }
        items += getString(R.string.menu_viewer) to { activeDialog = null; ViewerDialog(this) { closeMenu() }.show() }
        items += getString(R.string.menu_memview) to { activeDialog = null; MemoryViewerDialog(this, store.cheatFile(romName), cheatLoadPath = { store.cheatLoadPath(romName) }, onExport = { s, l -> launchMemoryExport(s, l) }) { closeMenu() }.show() }
        items += getString(R.string.menu_script) to { showScriptMenu(fromKey) }
        if (NativeLib.getPlatform() == 0) items += getString(if (NativeLib.isGdbActive()) R.string.menu_gdb_stop else R.string.menu_gdb_start) to { toggleGdb(fromKey) }
        showItems("tools", getString(R.string.menu_cat_tools), items, { showMainMenu(fromKey) }, fromKey)
    }

    /**
     * 「ポケモン」ハブ：このゲームで使える機能だけを並べる（判定は [PokeGameDetect.featuresFor]）。
     * F2（今のシード）は画面へ行かず、ハブを開いている間だけ約 200ms ごとに
     * [PokeSeedTable] のアドレスから読み直して行に表示する（読めないときは「—」）。
     * 戻るで閉じたら本体メニューへ戻る（showItems と同じ作法）。
     */
    private fun showPokeHub(fromKey: Boolean, features: Set<PokeFeature>) {
        val det = bootPokeDetection as? PokeDetection.Identified ?: return
        val d = resources.displayMetrics.density
        fun dp(v: Int) = (v * d).toInt()
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(8), dp(4), dp(8), dp(4))
        }
        var seedView: TextView? = null
        var dlgRef: androidx.appcompat.app.AlertDialog? = null
        fun row(label: String, onClick: (() -> Unit)?): TextView {
            val tv = TextView(this).apply {
                text = label
                textSize = 18f
                setPadding(dp(16), dp(12), dp(16), dp(12))
                if (onClick != null) {
                    isFocusable = true
                    isClickable = true
                    val tv2 = android.util.TypedValue()
                    if (theme.resolveAttribute(android.R.attr.selectableItemBackground, tv2, true)) {
                        setBackgroundResource(tv2.resourceId)
                    }
                    setOnClickListener { dlgRef?.dismiss(); onClick() }
                }
            }
            root.addView(tv, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT))
            return tv
        }
        // 機能は番号順（F1→F8）に並べる。ある機能だけ出す
        if (PokeFeature.F1_SAVE_VIEWER in features) row(getString(R.string.poke_hub_f1_save_viewer)) { PokeSaveViewerActivity.start(this) }
        if (PokeFeature.F2_SEED in features) {
            seedView = row(getString(R.string.poke_hub_seed_label) + " —", null).apply { typeface = android.graphics.Typeface.MONOSPACE }
        }
        if (PokeFeature.F3_FRAME_SEARCH in features) row(getString(R.string.poke_hub_f3_frame_search)) { PokeFrameSearchActivity.start(this, "search") }
        if (PokeFeature.F4_TIMER in features) row(getString(R.string.poke_hub_f4_timer)) { PokeTimerActivity.start(this) }
        if (PokeFeature.F5_REVERSE in features) row(getString(R.string.poke_hub_f5_reverse)) { PokeFrameSearchActivity.start(this, "reverse") }
        if (PokeFeature.F6_CALC_GEN3 in features) row(getString(R.string.poke_hub_f6_calc_gen3)) { PokeCalcActivity.start(this, gen3 = true) }
        if (PokeFeature.F6_CALC_GEN2 in features) row(getString(R.string.poke_hub_f6_calc_gen2)) { PokeCalcActivity.start(this, gen3 = false) }
        if (PokeFeature.F7_GEN2_VIEWER in features) row(getString(R.string.poke_hub_f7_gen2_viewer)) { PokeGen2ViewerActivity.start(this) }
        if (PokeFeature.F8_LIVE_VIEWER in features) row(getString(R.string.poke_hub_f8_live_viewer)) { PokeLiveViewerActivity.start(this) }

        val dlg = showDialog(PadDialog(this)
            .setTitle(R.string.poke_hub_title)
            .setView(android.widget.ScrollView(this).apply { addView(root) })
            .setNegativeButton(android.R.string.cancel) { _, _ -> showMainMenu(fromKey) })
        dlgRef = dlg
        dlg.setOnCancelListener { showMainMenu(fromKey) }
        // シードの定期読み直し（ハブが開いている間だけ。閉じたら止める）
        val sv = seedView
        if (sv != null) {
            val addr = PokeSeedTable.addressFor(det.gameCode, det.revision)
            lateinit var poll: Runnable
            poll = Runnable {
                if (!dlg.isShowing) return@Runnable
                val seed = addr?.let { Lcrng.seedFromBytes(NativeLib.readMemory(it, 4)) }
                sv.text = if (seed == null) {
                    getString(R.string.poke_hub_seed_label) + " —"
                } else {
                    // Lcrng.displayText は「SEED xxxxxxxx（＋ADV）」の形（W4 の表示と同一）
                    Lcrng.displayText(seed, PokeSeedTable.advancesFor(det.gameCode, seed))
                }
                handler.postDelayed(poll, 200L)
            }
            handler.post(poll)
            // 閉じたら次の回で isShowing を見て止まる（showDialog の dismiss 処理は上書きしない）
        }
    }

    /**
     * 「バグ技支援」ハブ：第 1 世代ポケモンと同定できたときだけ、使える機能だけを並べる
     * （判定は [PokeGen1Hub.featuresOf]）。並びは機能番号順（F1 → F5）。
     * 戻るで閉じたら本体メニューへ戻る（「ポケモン」ハブと同じ作法）。
     */
    private fun showGen1Hub(fromKey: Boolean, features: List<Gen1Feature>) {
        val det = bootGen1Detection as? Gen1Detection.Identified ?: return
        val d = resources.displayMetrics.density
        fun dp(v: Int) = (v * d).toInt()
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(8), dp(4), dp(8), dp(4))
        }
        var dlgRef: androidx.appcompat.app.AlertDialog? = null
        fun row(label: String, onClick: () -> Unit) {
            val tv = TextView(this).apply {
                text = label
                textSize = 18f
                setPadding(dp(16), dp(12), dp(16), dp(12))
                isFocusable = true
                isClickable = true
                val tv2 = android.util.TypedValue()
                if (theme.resolveAttribute(android.R.attr.selectableItemBackground, tv2, true)) {
                    setBackgroundResource(tv2.resourceId)
                }
                setOnClickListener { dlgRef?.dismiss(); onClick() }
            }
            root.addView(tv, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT))
        }
        // 機能は番号順（F1→F5）に並べる。ある機能だけ出す
        if (Gen1Feature.F1_WATCH in features) row(getString(R.string.gen1_hub_watch)) { PokeGen1WatchEditActivity.start(this, romName, det.layoutId) }
        if (Gen1Feature.F2_VIEWER in features) row(getString(R.string.gen1_hub_viewer)) { PokeGen1ViewerActivity.start(this) }
        if (Gen1Feature.F3_CONVERTER in features) row(getString(R.string.gen1_hub_convert)) { PokeGen1ConvertActivity.start(this) }
        if (Gen1Feature.F4_BULK_WRITE in features) row(getString(R.string.gen1_hub_write)) { PokeGen1WriteActivity.start(this) }
        if (Gen1Feature.F5_GUIDES in features) row(getString(R.string.gen1_hub_guide)) { PokeGen1GuideActivity.start(this) }

        val dlg = showDialog(PadDialog(this)
            .setTitle(R.string.gen1_hub_title)
            .setView(android.widget.ScrollView(this).apply { addView(root) })
            .setNegativeButton(android.R.string.cancel) { _, _ -> showMainMenu(fromKey) })
        dlgRef = dlg
        dlg.setOnCancelListener { showMainMenu(fromKey) }
    }

    /** 周辺機器・カートリッジ（このゲームで使うものだけ） */
    /**
     * 機器メニューに項目が 1 つでもあるか（メインメニューに機器の行を出すかの判定専用）。
     * deviceMenuItems() の条件と対で保つこと（あちらに項目を足したら、こちらにも条件を足す）。
     * 以前は判定のためだけに deviceMenuItems() 全体を組み立てて捨てていた
     * （getPlatform の JNI 7 回・getMobileNumbers・文字列とラムダの生成が毎回無駄になっていた）。
     * ここでは最初に当たった条件で返し、getPlatform は 1 回だけ呼ぶ。
     * 機器メニューを実際に開くときは、従来どおり deviceMenuItems() がその場で組み立てる
     */
    private fun deviceMenuAvailable(): Boolean {
        if (hardware and NativeLib.HW_EREADER != 0) return true
        if ((config.game.getString("battlechip", "0")?.toIntOrNull() ?: 0) > 0) return true
        if (cameraBound) return true
        if (hardware and NativeLib.HW_POCKETCAM != 0) return true
        if (!linked) return true // カートリッジの差し替え
        val platform = NativeLib.getPlatform()
        if (platform == 1 && config.bool("barcodeBoy", false)) return true
        if (platform == 1 && config.bool("fullChanger", false)) return true
        if (platform == 0 && config.str("gbaGpioDevice", "0") == "1") return true
        if (platform == 0 && config.str("gbaGpioDevice", "0") == "2") return true
        if (platform == 0) return true // セーブタイプの変更
        if (platform == 1) return true // RTC を合わせる
        if (NativeLib.getMobileNumbers().isNotEmpty()) return true
        return false
    }

    private fun deviceMenuItems(fromKey: Boolean): List<Pair<String, () -> Unit>> {
        val items = ArrayList<Pair<String, () -> Unit>>()
        // 機種は組み立ての間は変わらないので、条件のたびに JNI で聞き直さず 1 回だけ読む
        val platform = NativeLib.getPlatform()
        if (hardware and NativeLib.HW_EREADER != 0) {
            items += getString(R.string.menu_ereader) to { pickEReader.launch(arrayOf("*/*")) }
            items += getString(R.string.menu_ereader_image) to { pickEReaderImage.launch(arrayOf("image/*")) }
            items += getString(R.string.menu_ereader_camera) to { eReaderBurst = false; shootEReader() }
            items += getString(R.string.menu_ereader_camera_burst) to { eReaderBurst = true; eReaderBurstCount = 0; shootEReader() }
        }
        if ((config.game.getString("battlechip", "0")?.toIntOrNull() ?: 0) > 0) items += getString(R.string.menu_battlechip) to { showBattlechip(fromKey) }
        if (cameraBound) items += getString(R.string.menu_camera_switch) to {
            useFrontCamera = !useFrontCamera
            cameraBound = false
            cameraFailed = false
            startCamera()
        }
        if (hardware and NativeLib.HW_POCKETCAM != 0) {
            items += getString(R.string.menu_camera_album) to { exportCameraAlbum() }
            items += getString(if (cameraPicture == null) R.string.menu_camera_picture else R.string.menu_camera_live) to {
                if (cameraPicture == null) pickCameraImage.launch(arrayOf("image/*")) else { cameraPicture = null; cameraFailed = false; checkCamera() }
            }
        }
        if (platform == 1 && config.bool("barcodeBoy", false)) items += getString(R.string.menu_barcode) to { readBarcode(fromKey) }
        if (platform == 1 && config.bool("fullChanger", false)) items += getString(R.string.menu_full_changer) to { sendFullChanger(fromKey) }
        if (platform == 0 && config.str("gbaGpioDevice", "0") == "1") {
            items += getString(R.string.menu_soul_doll_import) to { importSoulDoll.launch(arrayOf("*/*")) }
            items += getString(R.string.menu_soul_doll_export) to { exportSoulDoll.launch("souldoll.bin") }
        }
        if (platform == 0 && config.str("gbaGpioDevice", "0") == "2") items += getString(R.string.menu_mpos) to { chooseMpos(fromKey) }
        val numbers = NativeLib.getMobileNumbers()
        if (numbers.isNotEmpty()) items += getString(R.string.menu_mobile) to { showMobileNumbers(numbers, fromKey) }
        if (!linked) items += getString(R.string.menu_swap_cart) to { chooseCartridge(fromKey) }
        if (platform == 0) items += getString(R.string.menu_change_save_type) to { chooseSaveTypeNow(fromKey) }
        if (platform == 1 && !linked && netMode < 0) items += getString(R.string.menu_align_rtc) to {
            Toast.makeText(this, if (NativeLib.alignRtc()) R.string.rtc_aligned else R.string.rtc_not_mbc3, Toast.LENGTH_SHORT).show()
        }
        return items
    }

    private fun showDeviceMenu(fromKey: Boolean) = showItems("devices", getString(R.string.menu_cat_devices), deviceMenuItems(fromKey), { showMainMenu(fromKey) }, fromKey)

    private fun showSettingsMenu(fromKey: Boolean) {
        val items = ArrayList<Pair<String, () -> Unit>>()
        items += getString(R.string.menu_game_settings) to { SettingsActivity.open(this, romName, SettingsActivity.ORIGIN_GAME) }
        items += getString(R.string.menu_settings) to { SettingsActivity.open(this, null, SettingsActivity.ORIGIN_GAME) }
        items += getString(R.string.menu_pad_edit) to { startPadEdit() }
        items += getString(R.string.menu_shell) to { showShellMenu(fromKey) }
        showItems("settings", getString(R.string.menu_cat_settings), items, { showMainMenu(fromKey) }, fromKey)
    }

    /** 設定メニューの「本体の枠（スキン）」：設定画面にあるスキンの項目を全て出す（選ぶ／探す／読み込む／消す） */
    private fun showShellMenu(fromKey: Boolean) {
        val items = ArrayList<Pair<String, () -> Unit>>()
        items += getString(R.string.pg_shellGb_title) to { pickShellFromMenu(false, fromKey) }
        items += getString(R.string.pg_shellGba_title) to { pickShellFromMenu(true, fromKey) }
        items += getString(R.string.pg_shellBrowse_title) to { SkinBrowserActivity.open(this); closeMenu() }
        items += getString(R.string.pg_shellImport_title) to { pickShellFileMenu.launch(arrayOf("*/*")) }
        items += getString(R.string.pg_shellImportFolder_title) to { pickShellFolderMenu.launch(null) }
        items += getString(R.string.pg_shellDelete_title) to {
            // 消す画面も showDialog の集約を通らない別ダイアログ（ShellPicker と同じ流儀で扱う）
            activeDialog = null
            var picked = false
            SkinMenu.showDelete(this, { picked = true; runCatching { applyShell() } }, { if (picked) closeMenu() else showShellMenu(fromKey) })
        }
        showItems("shell", getString(R.string.menu_shell), items, { showSettingsMenu(fromKey) }, fromKey)
    }

    private fun pickShellFromMenu(gba: Boolean, fromKey: Boolean) {
        // ShellPicker は showDialog の集約を通らない別ダイアログなので、このまま出すと
        // メニュー側のダイアログの閉じ処理（closeMenu）でゲームが再開してしまい、
        // 選び直し中も、キャンセルで戻ったスキンメニューの裏でもゲームが動き続ける。
        // Tools のダイアログと同じ流儀で、メニュー側は閉じた扱いにせず、
        // 選択＝メニューを閉じて再開、キャンセル＝スキンメニューへ戻る、を呼び出し側で行う
        activeDialog = null
        var handled = false
        ShellPicker.show(this, gba,
            { handled = true; runCatching { applyShell() }; closeMenu() },
            { handled = true; showShellMenu(fromKey) },
            { if (!handled) closeMenu() }) // 「探す」で別画面へ移ったときなど、どちらでもない閉じ方
    }

    private fun showHelpMenu(fromKey: Boolean) {
        val items = ArrayList<Pair<String, () -> Unit>>()
        items += getString(R.string.menu_diagnose) to { showDiagnosis(fromKey) }
        items += getString(if (config.game.getString("compatMode", "") == "1") R.string.menu_compat_off else R.string.menu_compat_on) to { toggleCompatMode() }
        items += getString(R.string.menu_compat_share) to { shareCompatEntry(fromKey) }
        // ログは showDialog の集約を通らない別ダイアログなので、Tools のダイアログと同じ流儀で、
        // メニュー側は閉じた扱いにせず、ログが閉じたときに呼び出し側で closeMenu する
        // （このまま出すと、ヘルプのダイアログの閉じ処理でゲームが再開してしまう）
        items += getString(R.string.menu_log) to { activeDialog = null; LogDialog.show(this) { closeMenu() } }
        showItems("help", getString(R.string.menu_cat_help), items, { showMainMenu(fromKey) }, fromKey)
    }

    private fun closeMenu() {
        menuOpen = false
        BatteryIndicator.menuHidden(this) // メニューが閉じたのでバッテリー表示を消す
        PadBatteryIndicator.menuHidden(this) // コントローラーの電池表示も消す
        InputDisplay.menuHidden(this) // メニューが閉じたので入力表示を戻す
        PokeSeedOverlay.menuHidden(this) // メニューが閉じたのでシード表示も戻す
        PokeShinyOverlay.menuHidden(this) // メニューが閉じたので色違い表示も戻す
        PokeGen1WatchOverlay.menuHidden(this) // メニューが閉じたのでウォッチ表示も戻す
        if (isFinishing) return
        hideSystemBars()
        // 別の画面（設定・チート）に移ったときは、戻ってきた onResume で再開する
        // ユーザーが一時停止している間・パッド配置の編集中は再開しない（大きな ROM の再開
        // 箇所と同じく userPaused も見る作法に、編集中も加える。menuOpen は上で戻した後
        // なので、ここでは userPaused と編集中だけを見る）
        if (loaded && !userPaused && !pad.editMode && lifecycle.currentState.isAtLeast(androidx.lifecycle.Lifecycle.State.RESUMED)) NativeLib.setPaused(false)
        ptSync()
    }

    /** 自動ステートセーブを使わず、電池セーブから始め直す */
    private fun confirmFresh() {
        showDialog(PadDialog(this)
            .setMessage(R.string.restart_fresh_confirm)
            .setPositiveButton(android.R.string.ok) { _, _ ->
                // 通信中はリセット自体がネイティブ側で止まる。そのとき
                // 続きのステートまで消すと、リセットされていないのに
                // 続きだけ失うため、セッション中は消さない
                if (!linked && netMode < 0) store.stateFile(romName, 0).delete()
                NativeLib.reset()
            }
            .setNegativeButton(android.R.string.cancel, null))
    }

    private fun showBattlechip(fromKey: Boolean) {
        val input = EditText(this).apply {
            inputType = InputType.TYPE_CLASS_NUMBER
            setText(config.game.getString("battlechip", "0"))
        }
        // キャンセル・戻るでは機器メニューへ戻る（名前入力と同じ作法。ボタンのタップでは
        // OnCancelListener が呼ばれないので、ボタンにも同じ戻り先を持たせる）
        val d = showDialog(PadDialog(this)
            .setTitle(R.string.menu_battlechip)
            .setMessage(R.string.battlechip_help)
            .setView(input)
            .setPositiveButton(android.R.string.ok, null)
            .setNegativeButton(android.R.string.cancel) { _, _ -> showDeviceMenu(fromKey) },
            onShow = { dlg ->
                // 無効な入力では閉じない（メモリ検索などの入力と同じ流儀：肯定ボタンの処理を
                // 付け替えて、通ったときだけ自分で閉じる。ビルダー側の処理では、戻り値に
                // 関わらず必ず閉じてしまう）
                dlg.getButton(android.content.DialogInterface.BUTTON_POSITIVE)?.setOnClickListener {
                    val chip = input.text.toString().toIntOrNull()
                    // 0 以下は受け付けない：0 を保存すると機器メニューの表示条件（battlechip > 0）
                    // から外れて、ゲーム中メニューからは二度と開けなくなる
                    if (chip == null || chip <= 0) {
                        input.error = getString(R.string.mem_need_value)
                        return@setOnClickListener
                    }
                    NativeLib.setBattlechip(chip)
                    config.game.edit().putString("battlechip", chip.toString()).apply()
                    dlg.dismiss()
                }
            })
        d.setOnCancelListener { showDeviceMenu(fromKey) }
    }

    companion object {
        /** プレイ中の定期書き戻しの間隔（動いている時間の累計、ミリ秒） */
        const val WRITEBACK_INTERVAL_MS = 5 * 60_000L
        /** 終了時の書き戻しを onDestroy で待つ上限（ミリ秒） */
        const val WRITEBACK_JOIN_MS = 10_000L
        const val EXTRA_ROM = "rom"
        const val EXTRA_ROM2 = "rom2"
        const val EXTRA_ROM3 = "rom3"
        const val EXTRA_ROM4 = "rom4"
        const val EXTRA_ROM_NAME = "romName"
        const val EXTRA_NET_MODE = "netMode"
        const val EXTRA_NET_HOST = "netHost"
        const val NET_PORT = 7777
        /** ユーザーが使うステートスロットの数（1〜SLOTS）。保存先は .ss1〜.ssSLOTS のファイルで、
         * 番号の付け方に桁の制約は無い。0 は終了時の自動セーブ専用で、この範囲には含めない。
         * スロットを列挙する場所は全てこの定数を使うこと（画面ごとに別々の数を持つと、
         * ある画面で保存したステートが別の画面で見えなくなる） */
        const val SLOTS = 10

        /** ステート取り込みの写しの上限（StateImport の RZIP 展開先の上限と同じ 64MB。
         * 正規のステートは大きくても数 MB 程度で、この上限を超えるファイルは正規のステートにはならない） */
        const val MAX_STATE_IMPORT_BYTES = 64L * 1024 * 1024

        /** スクリプト取り込みの写しの上限（設定の DAT・overrides の文章取り込みと同じ 16MB。
         * スクリプトは文章ファイルで、正規のものはその範囲に収まる） */
        const val MAX_SCRIPT_IMPORT_BYTES = 16L * 1024 * 1024

        /** 今このプロセスで動いているゲーム（電池セーブをメモリに持っている間）。
         *  セーブのプロファイル切り替えなど、本体のセーブファイルを触る操作を止めるための印 */
        @Volatile var runningRomName: String? = null

        /** 実行中の印の、プロセスをまたぐ控えのファイル名（cacheDir の中）。
         *  棚（:cart3d プロセス）からはプロセス内変数の runningRomName が見えないため、
         *  印が変わるたびに控えへ書き出し、読み手は書いたプロセスの生存で判定する
         *  （Updater の裏ダウンロード控えと同じ作法） */
        const val RUNNING_RECORD_NAME = "game_running.json"

        /** 実行中の印の現在値を控えへ反映する（ゲームの開始・差し替え・終了の各箇所から呼ぶ）。
         *  実行中でなくなったら、自分の書いた控えだけを消す（他プロセスの分は残す） */
        fun syncRunningRecord(c: Context) {
            val name = runningRomName
            runCatching {
                val f = File(c.cacheDir, RUNNING_RECORD_NAME)
                if (name != null) {
                    val text = org.json.JSONObject()
                        .put("pid", android.os.Process.myPid())
                        .put("name", name)
                        .put("at", System.currentTimeMillis())
                        .toString()
                    val tmp = File(c.cacheDir, RUNNING_RECORD_NAME + ".tmp")
                    tmp.writeText(text)
                    tmp.renameTo(f)
                } else if (f.exists()) {
                    val pid = runCatching { org.json.JSONObject(f.readText()).optInt("pid", -1) }.getOrDefault(-1)
                    if (pid == android.os.Process.myPid()) f.delete()
                }
            }
        }

        /** どのプロセスで動いているかに関わらず、ゲームが実行中か。
         *  自分のプロセスの印が正で、無ければ控えを読む（書いたプロセスが生きていれば実行中） */
        fun anyGameRunning(c: Context): Boolean {
            if (runningRomName != null) return true
            val f = File(c.cacheDir, RUNNING_RECORD_NAME)
            if (!f.exists()) return false
            return runCatching {
                val pid = org.json.JSONObject(f.readText()).optInt("pid", -1)
                pid > 0 && pid != android.os.Process.myPid() && File("/proc", pid.toString()).exists()
            }.getOrDefault(false)
        }

        const val EXTRA_BOOT_BIOS = "bootBios"
        const val EXTRA_FORCE_CORE = "forceCore"   // 第29弾：この版（dev・stable）で起動する
        const val EXTRA_LOAD_STATE = "loadState"   // 第29弾：起動したらこのステートを読む
        const val EXTRA_RETRY_STEP = "retryStep"
        const val EXTRA_RECONNECT_ATTEMPT = "reconnectAttempt" // 自動再接続：この起動が何回目の試行か（0・無し = 試行ではない）
        const val EXTRA_FRESH_SETTINGS = "freshSettings"
        const val EXTRA_RETRY_KEYS = "retryKeys"
        const val EXTRA_RETRY_VALS = "retryVals"

        fun intent(context: Context, rom: File, rom2: File? = null) = Intent(context, EmulatorActivity::class.java).apply {
            putExtra(EXTRA_ROM, rom.absolutePath)
            if (rom2 != null) putExtra(EXTRA_ROM2, rom2.absolutePath)
        }

        /** 通信ケーブルで 2〜4 人（partners は 2P〜4P） */
        fun intentLinked(context: Context, rom: File, partners: List<File>) = Intent(context, EmulatorActivity::class.java).apply {
            putExtra(EXTRA_ROM, rom.absolutePath)
            listOf(EXTRA_ROM2, EXTRA_ROM3, EXTRA_ROM4).zip(partners).forEach { (k, f) -> putExtra(k, f.absolutePath) }
        }
    }
}

/** このスマホの IP アドレス（Wi-Fi の通信ケーブルで相手に伝える） */
object NetUtil {
    /** このスマホの IP アドレス（ipv6 = true なら、インターネットから届く IPv6 があればそれ） */
    fun localIp(ipv6: Boolean = false): String? = runCatching {
        val addrs = java.net.NetworkInterface.getNetworkInterfaces().toList()
            .filter { it.isUp && !it.isLoopback }
            .sortedBy { if (it.name.startsWith("wlan")) 0 else 1 }
            .flatMap { it.inetAddresses.toList() }
        val v6 = if (ipv6) addrs.firstOrNull {
            it is java.net.Inet6Address && !it.isLoopbackAddress && !it.isLinkLocalAddress && !it.isSiteLocalAddress &&
                (it.address[0].toInt() and 0xFE) != 0xFC // fc00::/7（家の中だけの住所）は使わない
        }?.hostAddress?.substringBefore('%') else null
        v6 ?: addrs.firstOrNull { it is java.net.Inet4Address && !it.isLoopbackAddress }?.hostAddress
    }.getOrNull()
}

/** メモリ検索（値を探す・書き換える・固定する） */
class MemorySearchDialog(private val activity: AppCompatActivity, private val cheatFile: File? = null, private val cheatLoadPath: () -> String = { cheatFile?.absolutePath ?: "" }, private val onClose: () -> Unit) {
    private var size = 1
    private var searched = false

    fun show() {
        val ctx = activity
        val d = ctx.resources.displayMetrics.density
        val pad = (12 * d).toInt()
        val root = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(pad, pad / 2, pad, 0)
        }
        val value = EditText(ctx).apply {
            setHint(R.string.mem_value_hint)
            inputType = InputType.TYPE_CLASS_NUMBER
        }
        val sizeGroup = android.widget.RadioGroup(ctx).apply { orientation = LinearLayout.HORIZONTAL }
        listOf(1 to ctx.getString(R.string.bytes_n, 1), 2 to ctx.getString(R.string.bytes_n, 2), 4 to ctx.getString(R.string.bytes_n, 4)).forEach { (s, label) ->
            sizeGroup.addView(android.widget.RadioButton(ctx).apply {
                text = label
                id = s
                isChecked = s == size
            }, android.widget.RadioGroup.LayoutParams(0, android.widget.RadioGroup.LayoutParams.WRAP_CONTENT, 1f))
        }
        val status = TextView(ctx).apply { setText(R.string.mem_help) }
        val results = LinearLayout(ctx).apply { orientation = LinearLayout.VERTICAL }
        sizeGroup.setOnCheckedChangeListener { _, id ->
            if (id != size) {
                // 大きさを変えたら、前回の検索の写し（ネイティブ側）はその大きさ専用なのでやり直し
                // （メモリビューアと同じ作法）
                size = id
                searched = false
                results.removeAllViews()
                status.setText(R.string.mem_help)
            }
        }

        lateinit var refresh: (Int) -> Unit
        refresh = { count ->
            status.text = ctx.getString(R.string.mem_found, count)
            results.removeAllViews()
            if (count in 1..200) {
                val r = NativeLib.memResults(size, 200)
                for (i in 0 until r.size / 2) {
                    val addr = r[i * 2]
                    val cur = r[i * 2 + 1]
                    results.addView(TextView(ctx).apply {
                        textSize = 15f
                        typeface = android.graphics.Typeface.MONOSPACE
                        setPadding(0, pad / 2, 0, pad / 2)
                        text = String.format(Locale.US, "%08X = %d%s", addr, cur, if (addr in frozen) activity.getString(R.string.mem_frozen) else "")
                        setOnClickListener { editValue(addr, cur) { refresh(count) } }
                    })
                }
            }
        }

        fun search(mode: Int) {
            val v = value.text.toString().toLongOrNull()
            if ((mode == 0 || mode == 1) && v == null) {
                value.error = ctx.getString(R.string.mem_need_value)
                return
            }
            if (mode != 0 && !searched) {
                // 絞り込みは、この画面で新規検索をしてから（メモリビューアと同じ門番。
                // ネイティブ側の検索状態は画面共通で、材料が無いまま・別画面の検索の写しのまま
                // 相対検索をすると、比較の材料が揃っていない結果が返るため）
                status.setText(R.string.mem_help)
                return
            }
            val count = NativeLib.memSearch(mode, size, v ?: 0)
            searched = true
            refresh(count)
        }

        val buttons = listOf(
            R.string.mem_new to 0, R.string.mem_equal to 1, R.string.mem_increased to 2,
            R.string.mem_decreased to 3, R.string.mem_changed to 4, R.string.mem_unchanged to 5,
        )
        // 2 列で幅を等分（長い言語でも右の列が切れないように。文字は 2 行まで）
        val grid = android.widget.GridLayout(ctx).apply { columnCount = 2 }
        for ((label, mode) in buttons) {
            grid.addView(com.google.android.material.button.MaterialButton(ctx).apply {
                setText(label)
                textSize = 12f
                maxLines = 2
                setOnClickListener { search(mode) }
            }, android.widget.GridLayout.LayoutParams(
                android.widget.GridLayout.spec(android.widget.GridLayout.UNDEFINED),
                android.widget.GridLayout.spec(android.widget.GridLayout.UNDEFINED, 1f)).apply {
                width = 0
                setMargins((2 * d).toInt(), 0, (2 * d).toInt(), 0)
            })
        }
        root.addView(value)
        root.addView(sizeGroup)
        root.addView(grid)
        root.addView(status)
        root.addView(results)
        PadDialog(ctx)
            .setTitle(R.string.menu_memory)
            .setView(android.widget.ScrollView(ctx).apply { addView(root) })
            .setPositiveButton(R.string.mem_close, null)
            .setOnDismissListener { onClose() }
            .show()
    }

    private fun editValue(addr: Long, cur: Long, done: () -> Unit) {
        val ctx = activity
        val input = EditText(ctx).apply {
            inputType = InputType.TYPE_CLASS_NUMBER
            setText(cur.toString())
        }
        PadDialog(ctx)
            .setTitle(String.format(Locale.US, "%08X", addr))
            .setView(input)
            .setPositiveButton(R.string.mem_write) { _, _ ->
                input.text.toString().toLongOrNull()?.let { NativeLib.memWrite(addr, size, it) }
                done()
            }
            .setNeutralButton(if (addr in frozen) R.string.mem_unfreeze else R.string.mem_freeze) { _, _ ->
                val v = input.text.toString().toLongOrNull() ?: cur
                // 受け口が止めたとき（セッション中など）は画面側の集合も変えない
                // （固定されていないのに固定の印が付いたままにしないため）
                if (addr in frozen) {
                    if (NativeLib.memFreeze(addr, size, v, false)) frozen -= addr
                } else {
                    if (NativeLib.memFreeze(addr, size, v, true)) frozen += addr
                }
                done()
            }
            .setNegativeButton(R.string.mem_make_cheat) { _, _ ->
                val v = input.text.toString().toLongOrNull() ?: cur
                makeCheat(addr, v)
            }
            .show()
    }

    /** 見つけた値をずっとその値にするチートを作る（GBA は CodeBreaker、GB は GameShark 形式） */
    private fun makeCheat(addr: Long, value: Long) {
        val file = cheatFile ?: return
        val gba = NativeLib.getPlatform() == 0
        val codes = ArrayList<String>()
        if (gba) {
            when (size) {
                1 -> codes += String.format(Locale.US, "3%07X %04X", addr and 0x0FFFFFFF, value and 0xFF)
                2 -> codes += String.format(Locale.US, "8%07X %04X", addr and 0x0FFFFFFF, value and 0xFFFF)
                else -> {
                    codes += String.format(Locale.US, "8%07X %04X", addr and 0x0FFFFFFF, value and 0xFFFF)
                    codes += String.format(Locale.US, "8%07X %04X", (addr + 2) and 0x0FFFFFFF, (value shr 16) and 0xFFFF)
                }
            }
        } else {
            for (i in 0 until size) {
                val a = addr + i
                codes += String.format(Locale.US, "01%02X%02X%02X", (value shr (8 * i)) and 0xFF, a and 0xFF, (a shr 8) and 0xFF)
            }
        }
        val codesText = codes.joinToString("\n")
        val list = CheatFile.load(file)
        // 同じコードのチートがすでにある場合は、二重に作らない
        if (CheatFile.hasSameCodes(list, codesText)) {
            Toast.makeText(activity, R.string.cheat_dupe_exists, Toast.LENGTH_LONG).show()
            return
        }
        list += Cheat(activity.getString(R.string.mem_cheat_name, String.format(Locale.US, "%08X", addr), value), codesText, true)
        if (CheatFile.save(file, list)) {
            NativeLib.loadCheats(cheatLoadPath())
            Toast.makeText(activity, R.string.mem_cheat_made, Toast.LENGTH_SHORT).show()
        } else {
            Toast.makeText(activity, R.string.state_failed, Toast.LENGTH_SHORT).show()
        }
    }

    companion object {
        /** 固定中のアドレス（ネイティブ側の固定一覧の画面側の写し）。
         *  固定は画面を閉じてもネイティブ側に残るため、写しも画面インスタンスの外に置く
         *  （インスタンス内に置くと、開き直した画面では固定中でも印が出ず、外すこともできない）。
         *  ただしネイティブ側の一覧はコアを降ろす・読み込むたびに消える（unloadCore）ため、
         *  写しの寿命もそれに揃え、loadGame / unloadGame の呼び出しに並べて clearFrozen を呼ぶ */
        val frozen = HashSet<Long>()

        /** コアを降ろす・別のゲームを読み込むときに写しを空にする（ネイティブ側の一覧が消えるのと同時） */
        fun clearFrozen() { frozen.clear() }
    }
}
