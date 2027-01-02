package com.mgba.emulator

import android.app.Activity
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageInstaller
import android.content.pm.PackageManager
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.net.Uri
import android.os.Build
import android.provider.Settings
import android.widget.ProgressBar
import android.widget.Toast
import org.json.JSONObject
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.security.MessageDigest

/**
 * アプリの自動更新（GitHub のリリースから）
 * - 起動したときと一覧へ戻ったとき（6 時間に 1 回まで）に最新のリリース apk-番号 を確かめる
 * - 自動確認は設定で Wi-Fi のときだけにできる（初期は Wi-Fi のみ。モバイル回線では先送りし、
 *   門番も失敗記録も残さない。手動の「今すぐ確かめる」はどの回線でも確かめる）
 * - 新しければ裏でダウンロード（設定で Wi-Fi のときだけにできる）→「更新する」で入れる
 * - 裏ダウンロードの進み具合は一覧の細い帯に出し、帯から止められる（項目3）
 * - ダウンロードの実行は画面から切り離して Updater 側で 1 本だけ走らせる
 *   （自動・手動で共用）。画面が回転で作り直されても最後まで続き、進捗の表示は
 *   新しい画面が状態から描き直し、完了の知らせはそのとき前面にある画面へ届ける
 * - チェックの結論（日時・最新／あり／失敗）は記録し、設定の「前回の確認」に出す（項目4）
 * - 確かめるのに失敗したときは「確かめた時刻」を進めない（次に起動・再開したときにやり直す。
 *   前は失敗しても 6 時間あける決まりだったので、失敗が続くと何も出ないままになっていた）
 * - 入れるのは PackageInstaller（Android 12 以降、このアプリで入れた後はたいてい確認なしで更新できる）
 */
object Updater {
    private const val REPO = "yyoossk/mgba-android"
    private const val API = "https://api.github.com/repos/$REPO/releases/latest"
    private const val PAGE = "https://github.com/$REPO/releases/latest"
    /** 予備経路（API を使わない）：リリースの Atom フィード。先頭の項目が最新のリリース */
    private const val ATOM = "https://github.com/$REPO/releases.atom"
    private const val INTERVAL_MS = 6L * 3600 * 1000
    private const val ACTION_STATUS = "com.mgba.emulator.UPDATE_STATUS"

    /** [sha256] は GitHub が返すアセットの照合値（16進）。取れない経路では空で、
     *  その場合は中身の照合はせず長さの照合までになる */
    class Release(val number: Int, val apkUrl: String, val size: Long, val notes: String, val version: String, val sha256: String = "")

    val buildNumber: Int get() = BuildConfig.BUILD_NUMBER
    /** 表示用の版の名前（例：v1.0.0） */
    val versionLabel: String get() = "v" + BuildConfig.VERSION_NAME
    private val assetName get() = if (BuildConfig.FLAVOR == "dev") "mgba-emulator-dev.apk" else "mgba-emulator.apk"

    @Volatile private var busy = false
    /** 設定の「今すぐ確かめる」専用の実行中フラグ（裏の自動ダウンロードと取り合わない） */
    @Volatile private var checkingNow = false
    /** ダウンロード済みの版をこのプロセスで既に知らせた番号（再開のたびに出し直さない） */
    @Volatile private var offeredReady = 0
    /** 記録からの出し直しを、このプロセスでまだ評価していない印。
     *  本体プロセスでは、プロセスが新しくなって最初の評価のときに、共有の
     *  記録にある「出した印」を取り消す（offeredReady がプロセスごとに
     *  0 から始まるのと同じ意味）。このプロセスで既に出した場合は
     *  stampReadyOffered が先に立てるため、取り消しが効くのは
     *  「このプロセスではまだ何も出していない」場合だけになる */
    @Volatile private var readyStampInit = false
    /** 前面の追跡を登録したときのアプリ本体の Context（届け先の画面が無い
     *  ときの診断ログ用） */
    @Volatile private var appCtx: Context? = null
    /** いま落としている版の番号（0 = 落としていない）。古いファイルの掃除で、
     *  落としている最中の .part を消さないための印（項目4：自動掃除） */
    @Volatile private var downloading = 0

    private val mainHandler = android.os.Handler(android.os.Looper.getMainLooper())

    // ---- ダウンロードの実行と状態（自動・手動で共用し、画面から切り離す） ----
    /** ダウンロードの状態。active の間だけ帯を出す。pct は 0〜100。
     *  manual は手動のダウンロード（進捗ダイアログを出す方）の印で、
     *  画面が作り直されたときにダイアログを出し直すために使う */
    class BgState(val active: Boolean, val number: Int, val pct: Int, val manual: Boolean = false)
    @Volatile private var bg = BgState(false, 0, -1)
    private val bgListeners = ArrayList<() -> Unit>()

    // ---- プロセスをまたぐ控え（棚側パネルから進み具合とキャンセルを扱うため） ----
    // 裏ダウンロードは本体プロセスで走るため、棚（:cart3d プロセス）からは
    // プロセス内変数の bg が常に「動いていない」に見えた。状態が変わるたびに
    // 控えファイルへ書き出し、自分のプロセスで動いていない読み手は、控えが
    // 生きているプロセスのものであればそちらを読む（SyncProgress の控えと同じ作法）。
    // キャンセルも、ダウンロードしているプロセス以外から押されたときは
    // 取り消しの頼みファイルで渡し、ダウンロード側が塊の合間に拾って止まる。

    /** 裏ダウンロードの状態の控えのファイル名（cacheDir の中） */
    const val BG_SNAPSHOT_NAME = "update_bg.json"
    /** 別プロセスからのキャンセルの頼みのファイル名（cacheDir の中。中身は版の番号） */
    const val BG_CANCEL_NAME = "update_bg_cancel.txt"
    /** 入れ替えの状態と結果の控えのファイル名（cacheDir の中）。
     *  結果の受け取り（UpdateReceiver）は本体プロセスで動くため、棚プロセス
     *  から入れた場合は、結果が棚側の印と表示へ届かない。結果を控えへ
     *  書いておき、入れた側のプロセスが控えを見て自分の印と表示を戻す
     *  （裏ダウンロードの控えと同じ作法） */
    const val INSTALL_SNAPSHOT_NAME = "update_install.json"
    /** システムの更新確認の Intent を起動できなかったときに控えるファイル名
     *  （cacheDir の中。中身は確認 Intent の URI・セッション番号・時刻）。
     *  受け取り（UpdateReceiver）は本体プロセスで動き、棚が前面にある間は
     *  起動が端末側に抑えられることがあるため、控えに残して再試行する */
    const val PENDING_ACTION_NAME = "update_pending_action.txt"

    /** アプリ起動時に控えの置き場所を覚える（App.onCreate から、どのプロセスでも呼ばれる） */
    fun bindApp(c: Context) {
        appCtx = c.applicationContext
    }

    /** 控えファイル（変化の見張りに使う） */
    fun bgSnapshotFile(c: Context): File = File(c.cacheDir, BG_SNAPSHOT_NAME)

    /** 「今すぐ確かめる」がこのプロセスで実行中か（パネルの更新ボードが
     *  処理中表示を出すために読む。裏の自動確認は含まない） */
    fun isCheckingNow(): Boolean = checkingNow

    /**
     * 裏ダウンロードの状態。自分のプロセスで動いていればそれが正。動いていない
     * 場合は控えを読む：書いたプロセスが生きていて、ダウンロード中と書かれて
     * いればそちらを返す（棚側パネルで進み具合とキャンセルが出るようにするため）
     */
    fun bgState(): BgState {
        if (bg.active) return bg
        return sharedBgState() ?: bg
    }

    /** 控えから裏ダウンロードの状態を読む（書いたプロセスが終わっていれば null） */
    private fun sharedBgState(): BgState? {
        val ctx = appCtx ?: return null
        val f = File(ctx.cacheDir, BG_SNAPSHOT_NAME)
        if (!f.exists()) return null
        return runCatching {
            val o = JSONObject(f.readText())
            val pid = o.optInt("pid", -1)
            if (pid <= 0 || pid == android.os.Process.myPid()) return@runCatching null
            if (!File("/proc", pid.toString()).exists()) return@runCatching null
            if (!o.optBoolean("active")) return@runCatching null
            BgState(true, o.optInt("number"), o.optInt("pct", -1), o.optBoolean("manual"))
        }.getOrNull()
    }

    private var lastBgSnapshotAt = 0L
    private var lastBgSnapshotActive: Boolean? = null

    /** いまの裏ダウンロードの状態を控えへ書き出す（仮ファイル＋rename）。
     *  進み具合の通知は塊ごとに来るため、書き出しは間引く。ただし
     *  動いているかどうかの切り替わりは常に即書く（読み手が古い状態を
     *  出し続けないため） */
    private fun writeBgSnapshot() {
        val ctx = appCtx ?: return
        val s = bg
        val now = System.currentTimeMillis()
        if (lastBgSnapshotActive == s.active && now - lastBgSnapshotAt < 500) return
        lastBgSnapshotAt = now
        lastBgSnapshotActive = s.active
        val text = JSONObject()
            .put("pid", android.os.Process.myPid())
            .put("at", System.currentTimeMillis())
            .put("active", s.active).put("number", s.number)
            .put("pct", s.pct).put("manual", s.manual)
            .toString()
        runCatching {
            val tmp = File(ctx.cacheDir, BG_SNAPSHOT_NAME + ".tmp")
            tmp.writeText(text)
            tmp.renameTo(File(ctx.cacheDir, BG_SNAPSHOT_NAME))
        }
    }

    /** 別プロセスからのキャンセルの頼みが、この版に対して来ていれば消費して true。
     *  ダウンロード側の止まる判定から、塊の合間に間引いて呼ばれる */
    private var lastSharedCancelCheckAt = 0L
    private fun consumeSharedCancel(number: Int): Boolean {
        val ctx = appCtx ?: return false
        val now = System.currentTimeMillis()
        if (now - lastSharedCancelCheckAt < 500) return false
        lastSharedCancelCheckAt = now
        val f = File(ctx.cacheDir, BG_CANCEL_NAME)
        if (!f.exists()) return false
        val target = runCatching { f.readText().trim().toIntOrNull() }.getOrNull()
        if (target != number) return false
        runCatching { f.delete() }
        return true
    }

    fun addBgListener(l: () -> Unit) { synchronized(bgListeners) { if (l !in bgListeners) bgListeners += l } }
    fun removeBgListener(l: () -> Unit) { synchronized(bgListeners) { bgListeners -= l } }

    /** 入れ替えの状態・結果を控えへ書き出す（仮ファイル＋rename）。
     *  status は "installing"（入れた側がコミットの直後に書く）か、
     *  結果の受け取りが書く "success" / "failed" / "aborted"。
     *  セッションの番号で、どの入れ替えへの結果かを取り違えない */
    private fun writeInstallSnapshot(c: Context, sessionId: Int, status: String, message: String = "") {
        val text = JSONObject()
            .put("pid", android.os.Process.myPid())
            .put("session", sessionId)
            .put("at", System.currentTimeMillis())
            .put("status", status)
            .put("message", message)
            .toString()
        runCatching {
            val tmp = File(c.cacheDir, INSTALL_SNAPSHOT_NAME + ".tmp")
            tmp.writeText(text)
            tmp.renameTo(File(c.cacheDir, INSTALL_SNAPSHOT_NAME))
        }
    }

    /** 入れ替えの控えを読む（無ければ null） */
    private fun readInstallSnapshot(): JSONObject? {
        val ctx = appCtx ?: return null
        val f = File(ctx.cacheDir, INSTALL_SNAPSHOT_NAME)
        if (!f.exists()) return null
        return runCatching { JSONObject(f.readText()) }.getOrNull()
    }

    /** 控えに、このプロセスが始めた入れ替えの失敗・中止の結果が届いて
     *  いれば、印と表示を戻して true。結果の受け取り（UpdateReceiver）は
     *  本体プロセスで動くため、棚プロセスから入れた場合は受け取りが
     *  棚側の印を戻せず、「入れ替え中」の表示が残り続けた。入れた側の
     *  プロセスは控え経由で結果を知り、自分で戻す。
     *  成功のときは表示を戻す必要はない（アプリごと入れ替わって
     *  プロセスが閉じるため）が、確認の記録の書き直し
     *  （noteInstalled）だけは受け取りと同じ扱いにする */
    private fun settleInstallFromSnapshot(): Boolean {
        if (!installing) return false
        val o = readInstallSnapshot() ?: return false
        if (o.optInt("session", -2) != installSession) return false
        val st = o.optString("status")
        if (st != "failed" && st != "aborted" && st != "success") return false
        installing = false
        dismissInstallDialog()
        // 成功のときは、受け取り（本体プロセス）と同じく、確認の記録を
        // 「入れた版が最新」の状態に書き直す。受け取り側の書き直しが
        // 既に届いていれば同じ内容の上書きになり、実害はない
        if (st == "success") appCtx?.let { noteInstalled(it) }
        return true
    }

    /** 入れ替えの結果の見張り（入れたプロセス側で、コミットの直後から）。
     *  控えに失敗・中止の結果が届くか、受け取りがこのプロセスで印を
     *  戻すかするまで、間を置いて確かめ続ける。画面の再開時の出し直し
     *  （reshowInstallDialogIfNeeded）でも同じ後始末をするので、見張りが
     *  届く前に画面が再開されても表示は戻る */
    private fun watchInstallResult() {
        mainHandler.postDelayed(object : Runnable {
            override fun run() {
                if (!installing) return // このプロセスで受け取りが戻した（または成功で閉じる途中）
                if (settleInstallFromSnapshot()) return
                mainHandler.postDelayed(this, 1000)
            }
        }, 1000)
    }

    // ---- システムの更新確認（STATUS_PENDING_USER_ACTION）の起動の再試行 ----
    /** 起動できなかった確認 Intent（このプロセスでの保持。控えファイルと併用） */
    @Volatile private var pendingConfirm: Intent? = null
    /** 保持した確認のセッション番号と時刻（古い確認を出し直さないため） */
    @Volatile private var pendingConfirmSession = -1
    @Volatile private var pendingConfirmAt = 0L
    /** 確認の保持の有効期限（これを過ぎた確認は出し直さない） */
    private const val PENDING_CONFIRM_TTL_MS = 15L * 60 * 1000

    /** 確認 Intent を開く。開けたら true（例外は握り潰さず成否で返す） */
    private fun launchConfirm(c: Context, confirm: Intent): Boolean =
        runCatching { c.startActivity(confirm.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }.isSuccess

    /** 起動できなかった確認を保持する（メモリと控えファイルの両方）。
     *  控えには Intent を URI 文字列にして残す：受け取りのプロセスが
     *  閉じられても、次の画面の再開時に読み直して出し直せるように */
    private fun holdPendingConfirm(c: Context, sessionId: Int, confirm: Intent) {
        pendingConfirm = confirm
        pendingConfirmSession = sessionId
        pendingConfirmAt = System.currentTimeMillis()
        runCatching {
            val uri = confirm.toUri(Intent.URI_INTENT_SCHEME)
            val tmp = File(c.cacheDir, PENDING_ACTION_NAME + ".tmp")
            tmp.writeText("$sessionId\n${pendingConfirmAt}\n$uri")
            tmp.renameTo(File(c.cacheDir, PENDING_ACTION_NAME))
        }
    }

    /** 保持した確認を取り消す（開けた・結果が届いた・期限切れのとき） */
    private fun clearPendingConfirm(c: Context) {
        pendingConfirm = null
        pendingConfirmSession = -1
        pendingConfirmAt = 0L
        runCatching { File(c.cacheDir, PENDING_ACTION_NAME).delete() }
    }

    /** 保持中の確認 Intent を返す。メモリに無ければ控えファイルから
     *  読み直す。期限を過ぎていたら破棄して null */
    private fun heldPendingConfirm(c: Context): Intent? {
        pendingConfirm?.let {
            if (System.currentTimeMillis() - pendingConfirmAt <= PENDING_CONFIRM_TTL_MS) return it
            clearPendingConfirm(c)
            return null
        }
        val f = File(c.cacheDir, PENDING_ACTION_NAME)
        if (!f.exists()) return null
        val lines = runCatching { f.readLines() }.getOrNull() ?: return null
        if (lines.size < 3) { runCatching { f.delete() }; return null }
        val at = lines[1].toLongOrNull() ?: 0L
        if (System.currentTimeMillis() - at > PENDING_CONFIRM_TTL_MS) { runCatching { f.delete() }; return null }
        val intent = runCatching { Intent.parseUri(lines[2], Intent.URI_INTENT_SCHEME) }.getOrNull()
        if (intent == null) { runCatching { f.delete() }; return null }
        pendingConfirm = intent
        pendingConfirmSession = lines[0].toIntOrNull() ?: -1
        pendingConfirmAt = at
        return intent
    }

    /** 受け取りから呼ばれる入口：確認を開く。開けなければ保持して
     *  間を置いて出し直し、それでも開けなければ次の画面の再開時の
     *  届け（deliverPendingConfirmIfAny）に任せる。
     *  前は runCatching で 1 回試すだけで、失敗しても記録も再試行も
     *  無かったため、棚が前面にある間（本体プロセス側に前面の画面が
     *  無い状態）で起動が抑えられると、システムの更新確認がそのまま
     *  消えていた */
    private fun presentPendingConfirm(c: Context, sessionId: Int, confirm: Intent) {
        if (launchConfirm(c, confirm)) { clearPendingConfirm(c); return }
        holdPendingConfirm(c, sessionId, confirm)
        updLog(c, "confirm session=$sessionId held=start-failed")
        for (delayMs in longArrayOf(1000L, 4000L)) {
            mainHandler.postDelayed({
                val held = heldPendingConfirm(c) ?: return@postDelayed
                if (launchConfirm(c, held)) {
                    updLog(c, "confirm session=$sessionId result=presented-retry")
                    clearPendingConfirm(c)
                }
            }, delayMs)
        }
    }

    /** 画面の再開時：保持中の確認があれば、その画面（前面にある画面）
     *  から出し直す。前面の画面からの起動は端末側に抑えられにくい。
     *  前面の追跡（ensureTracking）から呼ばれる */
    private fun deliverPendingConfirmIfAny(a: Activity) {
        if (!isUpdateHost(a)) return
        val held = heldPendingConfirm(a) ?: return
        if (launchConfirm(a, held)) {
            updLog(a, "confirm session=$pendingConfirmSession result=presented-on-resume")
            clearPendingConfirm(a)
        }
    }

    private fun setBg(active: Boolean, number: Int, pct: Int, manual: Boolean = false) {
        bg = BgState(active, number, pct, manual)
        writeBgSnapshot()
        val ls = synchronized(bgListeners) { bgListeners.toList() }
        if (ls.isNotEmpty()) mainHandler.post { for (l in ls) runCatching { l() } }
    }

    // ダウンロードの実行は Updater 側の直列の糸に寄せ、画面（Activity）には持たせない。
    // 同時に走るのは 1 本だけ：自動の裏ダウンロードと手動ダウンロードが同じ .part に
    // 同時に書くとファイルが壊れ、終わったはずの大きさでも中身が別物になって、
    // 入れる段階で「更新できませんでした」になっていた（完了の判定も、自分の
    // 数えた量だけで実ファイルを見ていなかった）。
    // 画面が回転で作り直されても、糸と状態はこのオブジェクト側に残るので、
    // ダウンロードは最後まで続き、表示は新しい画面が状態から描き直す。
    private val dlExecutor = java.util.concurrent.Executors.newSingleThreadExecutor { r ->
        Thread(r, "mgba-update-dl").apply { isDaemon = true }
    }
    private val dlLock = Any()
    /** 実行中の世代。新しいダウンロードを始める・差し替えるときに進める。
     *  古い世代の糸は、次の塊の確認で差し替えられたと知って止まり、
     *  状態・結果・完成処理には触らない。dlLock で守る */
    private var dlGen = 0
    /** いま落としている版（0 = 落としていない）。dlLock で守る */
    private var dlNumber = 0
    /** いまのダウンロードの終わり方：true = 手動（終わったらそのまま入れる）、
     *  false = 自動（終わったら入れるか聞く）。dlLock で守る */
    private var dlInstallDirectly = false
    /** 利用者がキャンセルした印（いまの世代に対して）。dlLock で守る */
    private var dlUserCancel = false
    /** キャンセルで止まりかけたところへ、同じ版の新しい希望（合流）が来た印。
     *  既に止まってしまった場合は、完了側で立て直して合流した側の要求を落とさない。
     *  dlLock で守る */
    private var dlAttachAfterCancel = false
    /** いま開いている接続（キャンセルで読み取りを止めるために持つ） */
    @Volatile private var dlConn: DlCore.Conn? = null
    /** 終わったダウンロードの結果（出す画面が無い間だけ保持し、次の画面の再開で出す） */
    private class DlDone(val rel: Release, val installDirectly: Boolean, val error: String?)
    @Volatile private var dlDone: DlDone? = null

    /** ダウンロードのキャンセル（帯・ダイアログ共通）：いまの世代を止める。
     *  .part は続き用に残り、「確かめた時刻」は進めない
     *  （取り消しはチェックの結論ではないため） */
    fun cancelBackgroundDownload() {
        synchronized(dlLock) { dlUserCancel = true }
        dlConn?.close() // 読み取り待ちをほどく（次の塊まで待たない）
        // このプロセスでダウンロードしていない場合は、ダウンロードしている
        // プロセスへ頼みのファイルで渡す（棚側パネルのキャンセルが本体プロセスの
        // ダウンロードに届くように。ダウンロード側は consumeSharedCancel で拾う）
        val mine = synchronized(dlLock) { dlNumber }
        if (mine == 0) {
            val remote = bgState()
            val ctx = appCtx
            if (remote.active && ctx != null) {
                runCatching { File(ctx.cacheDir, BG_CANCEL_NAME).writeText(remote.number.toString()) }
            }
        }
    }

    // ---- 前面の画面の追跡と、終わったダウンロードの届け ----
    /** いま前面（RESUMED）にある画面。ダウンロードの完了は、始めた画面ではなく
     *  そのとき前面にある画面へ届ける（始めた画面は回転で消えていることがある） */
    @Volatile private var frontActivity: java.lang.ref.WeakReference<Activity>? = null
    @Volatile private var tracking = false

    /** 前面の画面を追う登録（プロセスに 1 回だけ） */
    private fun ensureTracking(c: Context) {
        appCtx = c.applicationContext
        if (tracking) return
        val app = c.applicationContext as? android.app.Application ?: return
        synchronized(dlLock) {
            if (tracking) return
            tracking = true
        }
        app.registerActivityLifecycleCallbacks(object : android.app.Application.ActivityLifecycleCallbacks {
            override fun onActivityResumed(a: Activity) {
                frontActivity = java.lang.ref.WeakReference(a)
                // MainActivity の起動ゲート（承諾・権限）完了前は提示しない
                // （N4-1）：通常モードの生成では、初回のこのコールバックの時点で
                // ゲートはまだ始まっておらず（入口は onCreate 末尾の post）、
                // MainActivity 自身の提示群は startupPending の門番で抑えられて
                // startupDone で出し直されるのに対し、ここの提示だけが門番の
                // 外にあった。ここで抑えても、保持（dlDone）・「用意できた」
                // 記録・確認の控えファイルはいずれも消費されずに残り、ゲート
                // 完了時に startupDone から presentAfterStartupGate で出される
                // （条件により startupDone で出なかった分は、ゲート完了後の
                // 次の再開でここから従来どおり出る）
                if (startupGatePending(a)) return
                presentOnFront(a)
            }
            override fun onActivityPaused(a: Activity) {
                if (frontActivity?.get() === a) frontActivity = null
            }
            override fun onActivityCreated(a: Activity, b: android.os.Bundle?) = Unit
            override fun onActivityStarted(a: Activity) = Unit
            override fun onActivityStopped(a: Activity) = Unit
            override fun onActivitySaveInstanceState(a: Activity, b: android.os.Bundle) = Unit
            override fun onActivityDestroyed(a: Activity) = Unit
        })
    }

    /** MainActivity の起動ゲート（承諾・権限）がまだ完了していないか。
     *  門番の対象は MainActivity だけ：SettingsActivity・CartMenuActivity は
     *  ゲートを持つ画面ではなく（棚はゲート完了後にしか開かない）、
     *  それらの再開時の提示は従来どおり出す */
    private fun startupGatePending(a: Activity): Boolean =
        (a as? MainActivity)?.isStartupPending() == true

    /** 前面の画面へ出す提示一式（前面追跡の onActivityResumed と、
     *  MainActivity の起動ゲート完了時の出し直しで共用する） */
    private fun presentOnFront(a: Activity) {
        // 保持していた結果があれば、この画面へ出す。届けられなかった・
        // 保持自体がプロセスの作り直しで消えていた場合は、記録に残っている
        // 「用意できた」分をここで出し直す（完了の表示の保険）
        if (!deliverDoneIfAny()) presentReadyIfAny(a)
        deliverPendingConfirmIfAny(a) // 起動できなかったシステムの更新確認があれば、この画面から出し直す
        reshowDlDialogIfNeeded(a) // 手動ダウンロード中ならダイアログを出し直す
        reshowInstallDialogIfNeeded(a) // 入れ替え中ならダイアログを出し直す
    }

    /** MainActivity の起動ゲート完了（startupDone）からの出し直し入口（N4-1）。
     *  前面追跡でゲート完了前に抑えた提示は、ゲート完了後に改めて onResume が
     *  来るとは限らない（承諾済み・全権限済みの冷起動ではゲートが同期的に
     *  終わる）ため、MainActivity 自身の提示群の出し直し（startupDone）と同じ
     *  場所からここが呼ばれ、抑えた分をその時点で出す。ゲートがまだ完了して
     *  いない呼び出しでは何もしない（安全側の二重の門番） */
    fun presentAfterStartupGate(a: Activity) {
        if (startupGatePending(a)) return
        if (a.isFinishing || a.isDestroyed) return
        // 完了の届け（deliverDoneIfAny）は前面の画面を届け先に判定するため、
        // 届け先をこの画面に合わせてから提示一式を出す
        frontActivity = java.lang.ref.WeakReference(a)
        presentOnFront(a)
    }

    /** 更新の画面を出してよい画面か（ゲーム中などには出さない） */
    private fun isUpdateHost(a: Activity) =
        a is MainActivity || a is SettingsActivity || a is CartMenuActivity

    /** 保持していたダウンロードの結果を、いま前面の画面へ届ける。
     *  届け先が無い・ふさわしくない画面のときは保持に戻し、次の再開で出す。
     *  戻り値は「この呼び出しで画面を出したか」（出し直しの保険との二重出しを防ぐ） */
    private fun deliverDoneIfAny(): Boolean {
        val done = synchronized(dlLock) { val d = dlDone; if (d != null) dlDone = null; d } ?: return false
        val a = frontActivity?.get()
        val state = (a as? androidx.lifecycle.LifecycleOwner)?.lifecycle?.currentState
        val presentable = a != null && !a.isFinishing && !a.isDestroyed && isUpdateHost(a) &&
            (state == null || state.isAtLeast(androidx.lifecycle.Lifecycle.State.RESUMED))
        if (!presentable) {
            // 届け先が無い・ふさわしくない画面・まだ前面でないときは保持に戻し、
            // 次の再開で出す（ここで落とすと、終わった知らせ自体が消えてしまう）
            synchronized(dlLock) { if (dlDone == null) dlDone = done }
            // 保持した理由を診断ログへ残す（完了したのに出なかったとき、
            // その時点で前面だった画面が端末の記録から分かるように）
            val ctx = a ?: appCtx
            if (ctx != null) updLog(ctx, "done n=${done.rel.number} held front=${a?.javaClass?.simpleName ?: "none"} state=${state?.name ?: "-"}")
            return false
        }
        presentDone(a!!, done)
        return true
    }

    /** 本体プロセスの完了の見張りを始めた印（プロセスで 1 回だけ） */
    @Volatile private var doneWatchStarted = false

    /**
     * 本体プロセスにも完了の見張りを持つ（棚プロセスの startReadyWatch と対）。
     * 完了の届け（deliverDoneIfAny）は、完了の瞬間にホスト画面が前面で
     * なければ保持に戻すだけで、再試行は次のホスト画面の再開まで無かった。
     * そのため、下画面でダウンロードの完了を見ている間（本体プロセスに
     * 前面のホスト画面が無い間）は、更新の確認が何も出なかった。
     * 保持（dlDone）がある間は 2 秒間隔で届けを再試行し、ホスト画面が
     * 前面になった時点で出す。提示できたら止め、保持が消えたら止める
     */
    private fun startDoneWatch() {
        if (inShelfProcess()) return // 棚プロセスには記録からの見張り（startReadyWatch）がある
        synchronized(dlLock) {
            if (doneWatchStarted) return
            doneWatchStarted = true
        }
        mainHandler.postDelayed(object : Runnable {
            override fun run() {
                // 本体全体を例外から守る（startReadyWatch と同じ形）：例外で
                // 再予約されずに見張りが死ぬと、doneWatchStarted が立ったまま
                // 戻らず、このプロセスでは二度と始まらなくなるため、例外が
                // 出ても必ず次を予約する。保持が消えたら止まる・提示できたら
                // 止まる条件は従来どおり
                try {
                    val held = synchronized(dlLock) { dlDone != null }
                    if (!held) {
                        synchronized(dlLock) { doneWatchStarted = false }
                        return
                    }
                    // 届け先になり得る画面が前面のときだけ届けを試す（届けられない
                    // 間隔ごとの再試行で診断ログが埋まらないようにするため。
                    // 判定は deliverDoneIfAny 側でも同じ条件で行われる）
                    val a = frontActivity?.get()
                    val state = (a as? androidx.lifecycle.LifecycleOwner)?.lifecycle?.currentState
                    val presentable = a != null && !a.isFinishing && !a.isDestroyed && isUpdateHost(a) &&
                        (state == null || state.isAtLeast(androidx.lifecycle.Lifecycle.State.RESUMED))
                    if (presentable && deliverDoneIfAny()) {
                        synchronized(dlLock) { doneWatchStarted = false }
                        return
                    }
                } catch (e: Exception) {
                    val ctx = appCtx
                    if (ctx != null) updLog(ctx, "donewatch error=${e.javaClass.simpleName}")
                }
                mainHandler.postDelayed(this, 2000)
            }
        }, 2000)
    }

    /** 「用意できた」記録からの出し直し（完了の表示の保険）。
     *  完了の届け（deliverDoneIfAny）はプロセス内の保持（dlDone）で動くため、
     *  裏でダウンロードが終わったあと、前面のホスト画面に戻る前にプロセスが
     *  作り直されると保持が消え、ダウンロードが完了しても更新の画面が開かなかった。
     *  あわせて、記録から出す既存の経路は checkIfDue の中（間隔の門番・
     *  Wi-Fi の門番・取得の成否に左右される）だけだったため、条件次第では
     *  完了済みの版があっても画面が出ないままになっていた。
     *  記録（updateReady）とファイルはプロセスをまたいで残るので、ホスト画面の
     *  再開のたびに、門番を通さず記録から出し直す。
     *  出す画面には棚（CartMenuActivity）も含める：棚は別プロセス（:cart3d）で、
     *  本体プロセスの前面追跡からは見えず、完了の届けもここの出し直しも
     *  届かなかったため、棚を主に使う使い方では、ダウンロードが終わっても
     *  一覧や設定を開くまで更新の画面が出なかった。
     *  二重に出ないよう、プロセスごとの offeredReady に加えて、共有の記録の
     *  「出した印」（updateReadyOffered）でプロセスをまたいで締める。
     *  印は本体プロセスの最初の評価で取り消すので、アプリのプロセスが
     *  作り直されれば従来どおり出し直される（棚のプロセスは開くたびに
     *  作り直されるため、取り消しは本体プロセスだけが行う）。
     *  ダウンロードの実行中は、完了側の届けに任せてここでは出さない */
    private fun presentReadyIfAny(a: Activity) {
        if (a !is MainActivity && a !is SettingsActivity && a !is CartMenuActivity) return
        if (a.isFinishing || a.isDestroyed) return
        if (bgState().active) return
        val p = prefs(a)
        // 本体プロセスの最初の評価かどうかを先に確定させる（取り消しの対象）
        val firstMainEval = a !is CartMenuActivity && !readyStampInit
        // 判定に使う共有の記録は、保存ファイルから寄せ直して読む：棚プロセスが
        // commit() で書き出した「出した印」・「飛ばす」記録・「用意できた」
        // 記録は、このプロセスの写しには届かないため、写しだけで判定すると、
        // 棚で提示済みの版を本体でも出してしまう（棚側の読み手が全て
        // 寄せ直しを持つのと対称にする）。写し自体は書き換えない：
        // syncGlobalPrefsFromFile の commit は、本体側の apply() の
        // 未書き出し分を巻き戻す窓があるため本体では使えず、項目だけを
        // ファイルから直接読む（pendingReadyNumber の棚側・lastCheckFresh と
        // 同じ扱い）。ファイルが読めなければ写しへ倒し、読めたのにキーが
        // 無ければ「記録なし」が正しい（FreshPrefs の決まり）
        val snap = FreshPrefs.snapshot(a, "prefs_v2")
        fun sharedInt(key: String): Int =
            if (snap != null) (snap[key] as? Number)?.toInt() ?: 0 else runCatching { p.getInt(key, 0) }.getOrDefault(0)
        val n = sharedInt("updateReady")
        if (n <= buildNumber) return
        // 最初の評価での取り消しが対象にするのは、このプロセスが読み込んだ
        // 時点で既に写しにあった印（copyOffered）だけ：写しに無いのに
        // ファイルにある印は、このプロセスが動き始めた後に別プロセスが
        // commit() で書き出した新しい印であり、取り消しの対象ではない
        val copyOffered = runCatching { p.getInt("updateReadyOffered", 0) }.getOrDefault(0)
        var clearedPreexisting = false
        if (firstMainEval) {
            // 本体プロセスの最初の評価：前回までの「出した印」を取り消す
            readyStampInit = true
            if (copyOffered != 0) { p.edit().remove("updateReadyOffered").apply(); clearedPreexisting = true }
        }
        val host = a.javaClass.simpleName
        // 「飛ばす」は写し・ファイルのどちらにあっても効かせる（本体自身の
        // apply() の未書き出し分と、棚の commit() の新しい分の両方を見る）
        if (n == sharedInt("updateSkip") || n == runCatching { p.getInt("updateSkip", 0) }.getOrDefault(0)) { updLog(a, "ready n=$n host=$host skip=skipped-version"); return }
        if (n == offeredReady) { updLog(a, "ready n=$n host=$host skip=offered-this-process"); return }
        // 取り消した直後は、ファイル側にまだ残る古い印で出し直しを止めない
        if (!clearedPreexisting && (n == sharedInt("updateReadyOffered") || n == copyOffered)) { updLog(a, "ready n=$n host=$host skip=offered-other-process"); return }
        val f = apkFile(a, n)
        if (!f.exists()) { updLog(a, "ready n=$n host=$host skip=file-missing"); return }
        if (!hasCertificateMaterial(f)) {
            // 残っていたファイルの中身が壊れている（証明書の材料が無い）：
            // 知らせずに消し、「用意できた」記録も戻す（checkIfDue 側と同じ扱い）。
            // 棚プロセスから書くときは stampChecked と同じ手当て：書く前に
            // ファイルから読み直し、棚の古い写し全体の書き出しで本体側の
            // 全体設定を巻き戻さない。本体プロセスでは従来どおり
            runCatching { f.delete() }
            val e = p.edit().remove("updateReady").remove("updateNotes").remove("updateVersion")
            if (inShelfProcess()) {
                syncGlobalPrefsFromFile(a)
                e.commit()
            } else {
                e.apply()
            }
            updLog(a, "ready n=$n host=$host skip=cert-missing-cleared")
            return
        }
        // 「出した印」はダイアログの表示が成功してから立てる：先に立てると、
        // 表示が失敗したのに印だけ残り、以後ここで出し直せなくなる
        if (offerInstall(a, n)) {
            stampReadyOffered(a, n)
            updLog(a, "ready n=$n host=$host result=presented")
        } else {
            updLog(a, "ready n=$n host=$host result=show-failed")
        }
    }

    /** 更新の表示の判断をアプリの診断ログへ残す（表示が発火したか、
     *  しなかったときはその理由が、端末の記録から追えるようにするため。
     *  出す対象の版があるときだけ書く） */
    private fun updLog(c: Context, msg: String) {
        runCatching { CrashLog.write(c, "updatepresent", msg) }
    }

    /** 共有の記録の1項目を、保存ファイルから直接読んで返す（判定専用）。
     *  別のプロセスが commit() で書き出した値は、このプロセスの写しには
     *  届かないため、出す直前の判定はファイルから寄せ直して読む。
     *  写しは書き換えないので、本体プロセスでも apply() の未書き出し分を
     *  巻き戻す窓は生まれない（syncGlobalPrefsFromFile を本体で使えない
     *  理由）。ファイルが読めなければ写しの値へ倒し、読めたのにキーが
     *  無ければ「今は保存されていない」（0）が正しい（FreshPrefs の決まり） */
    private fun freshSharedInt(c: Context, key: String, copyValue: Int): Int {
        val snap = FreshPrefs.snapshot(c, "prefs_v2") ?: return copyValue
        return (snap[key] as? Number)?.toInt() ?: 0
    }

    /** [freshSharedInt] の Long 版（間隔の門番 updateCheckedAt 用）。
     *  決まりは同じ：ファイルが読めなければ写しの値へ倒し、読めたのに
     *  キーが無ければ「今は保存されていない」（0）が正しい */
    private fun freshSharedLong(c: Context, key: String, copyValue: Long): Long {
        val snap = FreshPrefs.snapshot(c, "prefs_v2") ?: return copyValue
        return (snap[key] as? Number)?.toLong() ?: 0L
    }

    /** 記録から更新の画面を出したことを、プロセスをまたいで残す印
     *  （共有の記録の updateReadyOffered）。棚（:cart3d）と本体で同じ版を
     *  二重に出さないために使う。このプロセスの offeredReady も同時に立てる */
    private fun stampReadyOffered(c: Context, n: Int) {
        offeredReady = n
        readyStampInit = true
        // 棚プロセスから書くときは stampChecked と同じ手当て：書く前に
        // ファイルから読み直し、棚の古い写し全体の書き出しで本体側の
        // 全体設定を巻き戻さない。
        // 書き出しはどちらのプロセスでも commit() で同期させる：本体側が
        // apply() のままだとファイルへ出る時刻が保証されず、提示直後に
        // 未回答のまま棚へ移ったとき、棚側がファイルから読み直しても
        // 印がまだ無く、同じ版を棚でも出してしまう窓が残るため
        val e = prefs(c).edit().putInt("updateReadyOffered", n)
        if (inShelfProcess()) {
            syncGlobalPrefsFromFile(c)
            e.commit()
        } else {
            e.commit()
        }
    }

    /** 棚（CartMenuActivity、別プロセス）が前面に戻ったときの出し直し入口。
     *  本体の前面追跡は別プロセスの画面の再開を見られないため、棚側の
     *  onResume から直接呼ばれる（個別メニューの控えの読み直しと同じ並び） */
    fun presentReadyOnResume(a: Activity) {
        // 棚側の判定前に保存ファイルから写しを寄せ直す（棚の見張り・
        // パネル経路と同じ寄せ直し）。写しのままだと、本体プロセスが
        // commit() で書き出した「出した印」が棚側の判定に届かず、
        // 本体で提示済みの版を棚でも出してしまう。寄せ直しは棚
        // プロセスだけ（presentReadyFromPanel と同じ守り：本体では
        // ファイル控えが未書き出し分だけ古くなり得るため）
        if (inShelfProcess()) syncGlobalPrefsFromFile(a)
        presentReadyIfAny(a)
        startReadyWatch(a)
    }

    /**
     * 下画面パネルの更新ボード用：ダウンロード済みで、まだ提示していない
     * 版の番号（無ければ 0）。判定は presentReadyIfAny の門番のうち表示の
     * 可否に関わるもの（今の版より新しい・飛ばしていない・出した印が無い・
     * 実ファイルがある）だけを使い、二重に出る版は数えない。
     * どちらのプロセスでも写しが古いままになり得るため、保存ファイルから
     * 直接読む（lastCheckFresh と同じ扱い）。本体プロセスでも同じにする：
     * 棚が先に提示して commit() で書き出した「出した印」が本体の写しには
     * 届かず、棚で提示済みの版を本体のパネルが「まだ提示していない」と
     * 数えてしまう窓が残っていたため。読むだけであり写しは書き換えない
     * ので、本体側の apply() の未書き出し分を巻き戻す窓は生まれない
     */
    fun pendingReadyNumber(c: Context): Int {
        val n: Int
        val skip: Int
        val offeredShared: Int
        val snap = FreshPrefs.snapshot(c, "prefs_v2")
        if (snap != null) {
            n = (snap["updateReady"] as? Number)?.toInt() ?: 0
            skip = (snap["updateSkip"] as? Number)?.toInt() ?: 0
            offeredShared = (snap["updateReadyOffered"] as? Number)?.toInt() ?: 0
        } else {
            val p = prefs(c)
            n = runCatching { p.getInt("updateReady", 0) }.getOrDefault(0)
            skip = runCatching { p.getInt("updateSkip", 0) }.getOrDefault(0)
            offeredShared = runCatching { p.getInt("updateReadyOffered", 0) }.getOrDefault(0)
        }
        if (n <= buildNumber) return 0
        if (n == skip) return 0
        if (n == offeredShared) return 0
        if (n == offeredReady) return 0
        if (!apkFile(c, n).exists()) return 0
        return n
    }

    /** 下画面パネルの「入れる」導線から呼ばれる入口。
     *  ホスト画面の再開時と同じ、記録からの出し直し（presentReadyIfAny）を行う。
     *  棚プロセスでは写しが古いままだと何も出ない窓があるため、提示経路に
     *  入る前に保存ファイルから写しを寄せ直す（棚の readyWatch と同じ寄せ直し） */
    fun presentReadyFromPanel(a: Activity) {
        // 写しの寄せ直しは棚プロセスだけ（他の全呼び出し箇所と同じ守り）。
        // 本体プロセスでは、ファイル控えは apply() の未書き出し分だけ古くなり
        // 得るため、寄せ直しの commit が未書き出し分を巻き戻す窓がある。
        // 本体プロセスでは代わりに、判定そのもの（presentReadyIfAny）が
        // 共有の記録を保存ファイルから直接読むため、棚で提示済みの版が
        // パネル経由で本体でも二重に出ることはない
        if (inShelfProcess()) syncGlobalPrefsFromFile(a)
        presentReadyIfAny(a)
    }

    /** 棚を開いたままの間の見張りを始めた印（棚プロセスで 1 回だけ） */
    @Volatile private var readyWatchStarted = false

    /**
     * 棚（:cart3d プロセス）を開いたままの間も、ダウンロードの完了に
     * 気づけるようにする見張り。
     * 本体プロセスで走った裏ダウンロードの完了の届け（deliverDoneIfAny）は
     * 本体プロセスの前面追跡でしか動かず、別プロセスの棚には届かない。
     * 棚側の受け口は onResume の出し直し（presentReadyIfAny）だけだったため、
     * 棚を開いたまま画面の再開が起きなければ、ダウンロードが終わっても
     * 更新の画面が何も出なかった。
     * そこで棚プロセスでは、棚が前面にある間だけ間を置いて記録を見直す：
     * 書かれた側のプロセスが「用意できた」記録（updateReady）を残して
     * いれば、棚側の写しを保存ファイルから寄せ直してから出し直しの
     * 評価を行う。出る画面は従来の出し直しと同じ offerInstall で、
     * 二重出しは共有の印（updateReadyOffered）で従来どおり締める。
     * ダウンロードの実行中は完了側の届けに任せて出さない
     * （presentReadyIfAny の門番と同じ）
     */
    private fun startReadyWatch(a: Activity) {
        if (!inShelfProcess()) return
        ensureTracking(a)
        synchronized(dlLock) {
            if (readyWatchStarted) return
            readyWatchStarted = true
        }
        mainHandler.postDelayed(object : Runnable {
            override fun run() {
                // ループ本体全体を例外から守る：例外で再予約されずに見張りが
                // 死ぬと、readyWatchStarted が立ったまま戻らず、このプロセス
                // では二度と始まらなくなるため、例外が出ても必ず次を予約する
                try {
                    val front = frontActivity?.get()
                    if (front is CartMenuActivity && !front.isFinishing && !front.isDestroyed &&
                        !bgState().active
                    ) {
                        val state = front.lifecycle.currentState
                        if (state.isAtLeast(androidx.lifecycle.Lifecycle.State.RESUMED)) {
                            // 本体プロセスが書いた記録を棚側の写しへ寄せてから評価する
                            // （写しのままでは、本体側で終わったダウンロードに気づけない）
                            syncGlobalPrefsFromFile(front)
                            presentReadyIfAny(front)
                        }
                    }
                } catch (e: Exception) {
                    val ctx = appCtx
                    if (ctx != null) updLog(ctx, "readywatch error=${e.javaClass.simpleName}")
                }
                mainHandler.postDelayed(this, 2000)
            }
        }, 2000)
    }

    private fun presentDone(a: Activity, done: DlDone) {
        val rel = done.rel
        // 自動の届けだけ、出す直前に「飛ばす」記録を確認する：自動確認の
        // 取得時点では飛ばされていなくても、ダウンロードの実行中に棚で
        // 「この版は飛ばす」が commit() される窓があり、その場合は完了の
        // 届けでも出さない。判定は presentReadyIfAny と同じく、ファイルから
        // 直接読んだ値と写しの値のどちらにあっても効かせる（棚の commit() は
        // 本体の写しに届かず、本体自身の apply() の未書き出し分はファイルに
        // まだ無いため）。手動の届け（installDirectly）は明示操作なので対象外
        if (!done.installDirectly) {
            val copySkip = runCatching { prefs(a).getInt("updateSkip", 0) }.getOrDefault(0)
            if (rel.number == freshSharedInt(a, "updateSkip", copySkip) || rel.number == copySkip) {
                updLog(a, "done n=${rel.number} host=${a.javaClass.simpleName} skip=skipped-version")
                return
            }
        }
        when {
            // 手動の失敗は理由つきで知らせる。自動の失敗は、従来どおり
            // 手動で落とす案内（offer）に切り替える
            done.error != null ->
                if (done.installDirectly) toast(a, a.getString(R.string.update_download_failed, done.error))
                else offer(a, rel, showNotes = false)
            // 手動はそのまま入れる。自動は入れるか聞く。
            // 手動の経路でも「出した印」を立ててから入れる：印が無いと、
            // 入れる処理が進んでいる最中・直後に記録からの出し直し
            // （presentReadyIfAny）が同じ版の確認をもう一度出してしまい、
            // そちらで「あとで」を押しても、ここで既に呼んだ install() は
            // 取り消せず、システムの更新確認が後から出る形になっていた
            done.installDirectly -> {
                stampReadyOffered(a, rel.number)
                install(a, apkFile(a, rel.number))
            }
            else -> {
                // 「出した印」はダイアログの表示が成功してから立てる
                // （presentReadyIfAny と同じ。表示が失敗したら印を残さず、
                // 記録からの出し直しで後から出し直せるようにする）
                if (offerInstall(a, rel.number)) {
                    stampReadyOffered(a, rel.number)
                    updLog(a, "done n=${rel.number} host=${a.javaClass.simpleName} result=presented")
                } else {
                    updLog(a, "done n=${rel.number} host=${a.javaClass.simpleName} result=show-failed")
                }
            }
        }
    }

    /** ダウンロードが終わったとき（ダウンロードの糸から呼ばれる）。
     *  成功したら「用意できた」記録と「確かめた時刻」をここで確定させる：
     *  出す画面が無くても結論は残り、保持した結果は次の画面の再開で届くし、
     *  プロセスが作り直されても一覧へ戻ったときの既存の案内で出せる。
     *  キャンセルは結論ではないので、記録も時刻も触らない */
    private fun onDownloadDone(c: Context, rel: Release, installDirectly: Boolean, result: DlCore.Result) {
        when (result) {
            is DlCore.Result.Success -> {
                // 時刻の記録を先に済ませる：棚プロセスでは stampChecked が
                // ファイルから寄せ直して commit するため、「用意できた」記録を
                // 先に apply しておくと、ファイルへ届く前の写し分として
                // 寄せ直しで消され得る。順序を入れ替えれば、寄せ直し済みの
                // 写しへ記録が乗り、そのまま書き出される
                stampChecked(c)
                // 完了の記録は commit で確実に書き出す：apply のままだと、完了の
                // 直後に本体プロセスが OS に終了されたとき、保持（dlDone）と
                // 記録の両方が消え、出し直しの保険が効かなくなる
                prefs(c).edit().putInt("updateReady", rel.number)
                    .putString("updateNotes", rel.notes).putString("updateVersion", rel.version).commit()
                synchronized(dlLock) { dlDone = DlDone(rel, installDirectly, null) }
                mainHandler.post { deliverDoneIfAny() }
                startDoneWatch()
            }
            is DlCore.Result.Failed -> {
                stampChecked(c)
                synchronized(dlLock) { dlDone = DlDone(rel, installDirectly, result.message) }
                mainHandler.post { deliverDoneIfAny() }
                startDoneWatch()
            }
            DlCore.Result.Cancelled -> Unit // .part は残る。何も出さない
        }
    }

    /** startDownload の結果：新しいダウンロードを始めた */
    const val DL_STARTED = 0
    /** startDownload の結果：このプロセスで実行中のダウンロードへ合流した */
    const val DL_JOINED = 1
    /** startDownload の結果：別のプロセスでダウンロードが実行中のため始めなかった */
    const val DL_BLOCKED_OTHER_PROCESS = 2

    /** ダウンロードを始める（自動・手動の共通入口）。同時に走るのは 1 本だけ。
     *  同じ版が走っていれば合流する（手動の希望があれば、終わり方を
     *  「そのまま入れる」に格上げする）。違う版が走っていれば古い方を差し替える
     *  （古い世代は止まり、状態も結果も触らない）。
     *  別のプロセス（本体／棚）でダウンロードが実行中のときも始めない
     *  （DL_BLOCKED_OTHER_PROCESS を返す）：実行管理（dlLock・dlGen）は
     *  プロセス内だけのものなので、ここで締めないと、棚の歯車から手動で
     *  始めた分が本体の裏ダウンロードと同じ .part へ同時に書き、両方壊れる。
     *  ブロックの判定は状態（世代・番号・結果の保持）を変える前に行い、
     *  ブロックされた呼び出しは状態を一切変えずに戻る。
     *  実行は applicationContext で行うので、始めた画面が回転で消えても最後まで続く */
    fun startDownload(c: Context, rel: Release, installDirectly: Boolean): Int {
        val appCtx = c.applicationContext
        ensureTracking(appCtx)
        var myGen = 0
        var joined = false
        var joinedManual = false
        var blocked = false
        synchronized(dlLock) {
            if (dlNumber == rel.number) {
                joined = true
                if (installDirectly && !dlInstallDirectly) { dlInstallDirectly = true; joinedManual = true } // 合流：目的だけ格上げ
                if (dlUserCancel) {
                    // 止めかけたところへの新しい希望：止める印を戻す。
                    // 既に止まってしまった場合は、完了側で立て直す
                    dlUserCancel = false
                    dlAttachAfterCancel = true
                }
            } else if (sharedBgState() != null) {
                // プロセスをまたぐ相互排除（下の説明参照）：別のプロセスで
                // ダウンロードが実行中なら 2 本目は始めない。判定は状態を
                // 変える前に行い、ブロックされた呼び出しでは世代・番号・
                // 保持していた結果を一切触らない。状態を変えてから戻すと、
                // 実行中でないダウンロードの番号だけが残り、その版をこの
                // プロセスでは二度と始められなくなる（合流に入り続ける）ほか、
                // キャンセルの転送の誤判定や、保持していた完了結果の喪失も起きる
                blocked = true
            } else {
                myGen = ++dlGen
                dlNumber = rel.number
                dlInstallDirectly = installDirectly
                dlUserCancel = false
                dlAttachAfterCancel = false
                dlDone = null // 前の結果の保持は、新しいダウンロードで無効になる
            }
        }
        if (blocked) return DL_BLOCKED_OTHER_PROCESS
        if (joined) {
            // 合流で「そのまま入れる」へ格上げされた場合は、状態の手動の印も
            // その場で立てる。次の進捗の通知まで待つと、その間に呼ばれる
            // 進捗ダイアログの表示（showDlDialog）が「手動ではない」と判断して
            // 何も出さず、押したのに何も表示されない間が残るため
            if (joinedManual) {
                val cur = bg
                if (cur.active && cur.number == rel.number && !cur.manual) setBg(true, rel.number, cur.pct, true)
            }
            return DL_JOINED
        }
        // 相手の実行中状態の判定（sharedBgState）について：書いたプロセスが
        // 生きていて、ダウンロード中と書かれている場合だけ相手が走っている
        // とみなす（相手が終わっていれば控えは読めないので、従来どおり
        // 始められる）。版の番号が違う場合も始めない：ダウンロードは全体で
        // 1 本だけという形を保ち、相手の .part がこちらの掃除（sweepStale）の
        // 対象にもならない。判定自体は上の dlLock の中で、状態変更より前に済ませた
        downloading = rel.number // 掃除でこの版の .part を消さないための印（項目4）
        // 前のダウンロードへのキャンセルの頼みが残っていれば消す（新しい
        // ダウンロードは、その頼みの対象ではない）
        appCtx?.let { runCatching { File(it.cacheDir, BG_CANCEL_NAME).delete() } }
        setBg(true, rel.number, 0, installDirectly)
        dlExecutor.execute {
            var result: DlCore.Result
            while (true) {
                result = try {
                    DlCore.transfer(
                        part = File(apkFile(appCtx, rel.number).path + ".part"),
                        dest = apkFile(appCtx, rel.number),
                        expectedSize = rel.size,
                        expectedSha256 = rel.sha256.ifEmpty { null },
                        verifyContent = { f -> downloadedApkOk(f, rel) },
                        open = { from ->
                            val cn = httpConn(rel.apkUrl, from)
                            synchronized(dlLock) { if (dlGen == myGen) dlConn = cn }
                            cn
                        },
                        shouldStop = { synchronized(dlLock) { dlGen != myGen || dlUserCancel } || consumeSharedCancel(rel.number) },
                        progress = { pct ->
                            // 差し替えられた世代の進捗は状態に出さない
                            val manual = synchronized(dlLock) { if (dlGen == myGen) dlInstallDirectly else null }
                            if (manual != null) setBg(true, rel.number, pct, manual)
                        }
                    )
                } catch (e: Exception) {
                    DlCore.Result.Failed(e.message ?: e.javaClass.simpleName)
                }
                // 終わりの判断は1回のロックでまとめて行う。キャンセルで止まった直後に
                // 合流の希望が来ていたら、終わらせずにそのまま続ける（合流した側の
                // 要求を落とさないため）。判断と後始末を分けると、その間に来た合流が
                // 「実行中でも完了済みでもない」状態に落ちて消えてしまうため
                val decision = synchronized(dlLock) {
                    when {
                        dlGen != myGen -> 0 // 差し替えられた側：何も触らない
                        result is DlCore.Result.Cancelled && dlAttachAfterCancel -> {
                            dlAttachAfterCancel = false
                            1 // 合流の希望がある：終わらせずにもう一度回す
                        }
                        else -> { dlNumber = 0; dlConn = null; downloading = 0; 2 } // 自分が最後まで持った
                    }
                }
                if (decision == 0) return@execute // 差し替えられた側は何も触らない
                if (decision == 1) {
                    setBg(true, rel.number, 0, synchronized(dlLock) { dlInstallDirectly })
                    continue
                }
                break
            }
            val direct = synchronized(dlLock) { dlInstallDirectly }
            setBg(false, 0, -1)
            onDownloadDone(appCtx, rel, direct, result)
        }
        return DL_STARTED
    }

    /** HttpURLConnection を DlCore の接続として開く（続きの Range 指定つき） */
    private fun httpConn(url: String, from: Long): DlCore.Conn {
        val conn = URL(url).openConnection() as HttpURLConnection
        conn.connectTimeout = 15000
        conn.readTimeout = 30000
        if (from > 0) conn.setRequestProperty("Range", "bytes=$from-")
        return object : DlCore.Conn {
            override val code: Int get() = conn.responseCode
            override val length: Long get() = conn.contentLengthLong
            override val input: java.io.InputStream get() = conn.inputStream
            override fun close() { runCatching { conn.disconnect() } }
        }
    }

    // ---- 前回のチェックの記録（項目4：設定の「前回の確認」に出す） ----
    const val CHECK_NONE = 0
    const val CHECK_LATEST = 1
    const val CHECK_AVAILABLE = 2
    const val CHECK_FAILED = 3

    class LastCheck(val at: Long, val result: Int, val number: Int, val error: String)

    fun lastCheck(c: Context): LastCheck {
        val p = prefs(c)
        val result = runCatching { p.getInt("updateLastResult", CHECK_NONE) }.getOrDefault(CHECK_NONE)
        val number = runCatching { p.getInt("updateLastNumber", 0) }.getOrDefault(0)
        return LastCheck(
            runCatching { p.getLong("updateLastAt", 0L) }.getOrDefault(0L),
            displayResult(result, number),
            number,
            runCatching { p.getString("updateLastError", "") }.getOrNull() ?: ""
        )
    }

    /**
     * 前回のチェックの記録を、保存ファイル（prefs_v2）から直接読んで返す。
     * lastCheck はこのプロセスの写しを読むため、棚（:cart3d プロセス）の
     * パネルでは、本体プロセスで確認した結果が写しに届かず古いままになる。
     * 棚側の表示はこちらを使う。ファイルが読めなければ通常の読み取りに倒す
     * （FreshPrefs の決まり：読めたのにキーが無ければ「記録なし」が正しい）
     */
    fun lastCheckFresh(c: Context): LastCheck {
        val snap = FreshPrefs.snapshot(c, "prefs_v2") ?: return lastCheck(c)
        val result = (snap["updateLastResult"] as? Number)?.toInt() ?: CHECK_NONE
        val number = (snap["updateLastNumber"] as? Number)?.toInt() ?: 0
        return LastCheck(
            (snap["updateLastAt"] as? Number)?.toLong() ?: 0L,
            displayResult(result, number),
            number,
            snap["updateLastError"] as? String ?: ""
        )
    }

    /** 表示に出すときの結果：記録された「新しい版あり」の番号が、今動いて
     *  いる版以下なら、その版は既に入っている（または追い越した）ため
     *  「最新です」として出す。記録そのものは書き換えず、読む側で比べる。
     *  更新が終わっても確認の記録が残る場合に、入っている版について
     *  「新しい版があります」と出続けないため（記録側の書き直しは
     *  noteInstalled が担う） */
    private fun displayResult(result: Int, number: Int): Int =
        if (result == CHECK_AVAILABLE && number <= buildNumber) CHECK_LATEST else result

    /** このプロセスが棚（:cart3d）かどうか */
    private fun inShelfProcess(): Boolean {
        val n = if (Build.VERSION.SDK_INT >= 28) android.app.Application.getProcessName()
            else runCatching { File("/proc/self/cmdline").readText().trim('\u0000') }.getOrDefault("")
        return n.endsWith(":cart3d")
    }

    /**
     * 棚プロセスで prefs_v2 へ書く前に、保存ファイルの内容をこのプロセスの
     * 写しへ寄せる。SharedPreferences の書き出しは写し全体をファイルへ
     * 書き直すため、棚を開いたまま設定画面（本体プロセス）で変えた全体設定が、
     * 棚側の古い写しで巻き戻らないようにする（refreshSyncStoresFromFile と
     * 同じ考え方。書き戻しの commit の直前にもう一度ファイルを読んで
     * 差分を取り直し、挟まりの窓を狭める）
     */
    private fun syncGlobalPrefsFromFile(c: Context) {
        val p = prefs(c)
        var snap = FreshPrefs.snapshot(c, "prefs_v2") ?: return
        fun differs(): Boolean {
            val cur = p.all
            if (cur.keys != snap.keys) return true
            return snap.any { (k, v) -> v != cur[k] }
        }
        if (!differs()) return
        snap = FreshPrefs.snapshot(c, "prefs_v2") ?: return
        val cur = p.all
        val e = p.edit()
        var touched = false
        for (k in cur.keys) {
            if (!snap.containsKey(k)) { e.remove(k); touched = true }
        }
        for ((k, v) in snap) {
            if (v == null || v == cur[k]) continue
            when (v) {
                is Boolean -> e.putBoolean(k, v)
                is Int -> e.putInt(k, v)
                is Long -> e.putLong(k, v)
                is Float -> e.putFloat(k, v)
                is String -> e.putString(k, v)
                is Set<*> -> e.putStringSet(k, v.filterIsInstance<String>().toHashSet())
                else -> continue
            }
            touched = true
        }
        if (touched) e.commit()
    }

    private val checkListeners = ArrayList<() -> Unit>()
    fun addCheckListener(l: () -> Unit) { synchronized(checkListeners) { if (l !in checkListeners) checkListeners += l } }
    fun removeCheckListener(l: () -> Unit) { synchronized(checkListeners) { checkListeners -= l } }

    /** チェックの結論を記録する（自動・手動の両方の結論点から呼ぶ）。
     *  updateCheckedAt（間隔の門番）とは別の置き場で、門番の意味は変えない。
     *  設定画面が開いていれば、その場で副題を直してもらうために知らせる */
    private fun recordCheck(c: Context, result: Int, number: Int, error: String) {
        val e = prefs(c).edit()
            .putLong("updateLastAt", System.currentTimeMillis())
            .putInt("updateLastResult", result)
            .putInt("updateLastNumber", number)
            .putString("updateLastError", error)
        if (inShelfProcess()) {
            // 棚の中で始めた確認の記録：書く前にファイルから読み直して、
            // 棚の古い写し全体の書き出しで本体側の全体設定を巻き戻さない。
            // commit() で同期させ、読み直しから書き出しまでの窓を閉じる
            syncGlobalPrefsFromFile(c)
            e.commit()
        } else {
            e.apply()
        }
        notifyCheckListeners()
    }

    /** インストールが成功したことを「前回の確認」の記録へ反映する。
     *  入れた版が最新の状態（CHECK_LATEST、番号は入れた版）として
     *  記録し直す。前は成功の後始末がダウンロードファイルと
     *  updateReady だけを消し、確認の記録には触らなかったため、
     *  更新が終わっても「新しい版があります（入れた版の番号）」が
     *  ボードに出続けていた。入れた版の番号は updateReady（掃除で
     *  消える前に読む）から取り、無ければ確認の記録の番号で代用する。
     *  入れ替えでこのプロセスはすぐ閉じられるため、反映は apply()
     *  ではなく commit() でその場で書き出す（棚プロセスでは
     *  recordCheck と同じく、書く前にファイルから読み直す） */
    private fun noteInstalled(c: Context) {
        val p = prefs(c)
        var n = runCatching { p.getInt("updateReady", 0) }.getOrDefault(0)
        if (n <= 0 && runCatching { p.getInt("updateLastResult", CHECK_NONE) }.getOrDefault(CHECK_NONE) == CHECK_AVAILABLE) {
            n = runCatching { p.getInt("updateLastNumber", 0) }.getOrDefault(0)
        }
        val e = p.edit()
            .putLong("updateLastAt", System.currentTimeMillis())
            .putInt("updateLastResult", CHECK_LATEST)
            .putInt("updateLastNumber", n)
            .putString("updateLastError", "")
        if (inShelfProcess()) syncGlobalPrefsFromFile(c)
        e.commit()
        notifyCheckListeners()
    }

    /** 確認の状態が変わったことを聞き手へ知らせる（メインスレッドで呼ぶ） */
    private fun notifyCheckListeners() {
        val ls = synchronized(checkListeners) { checkListeners.toList() }
        if (ls.isNotEmpty()) mainHandler.post { for (l in ls) runCatching { l() } }
    }

    private fun prefs(c: Context) = GameConfig.globalPrefs(c)
    private fun apkFile(c: Context, n: Int) = File(File(c.cacheDir, "update").apply { mkdirs() }, "apk-$n.apk")

    /**
     * 古い版のダウンロードファイルの掃除（項目4）。
     * 残すのは：いま落としている版（downloading と、控え経由で見える別プロセスの
     * 実行中＝bgState）、入れる確認待ちの版（updateReady で今の版より新しいもの）、
     * 呼び出し側が指定した最新の版（keepLatest）。
     * それ以外の apk-N.apk / apk-N.apk.part は消す。入れた済みの版（今の版以下）の
     * 「用意できた」記録も消す（入れた後は知らせる対象ではないため）。
     * 落としている最中の版と、確認待ちの版のファイルには触らない。
     */
    private fun sweepStale(c: Context, keepLatest: Int, keepReady: Boolean = true) {
        val p = prefs(c)
        // 「用意できた」記録は写しと保存ファイルの両方を見る：別プロセス
        // （棚）でダウンロードが終わって commit() された記録は、この
        // プロセスの写しには届かないため、写しだけで保持判定をすると、
        // ダウンロード済みの完成品まで掃除で消してしまう。逆に、この
        // プロセス自身の apply() の未書き出し分はファイルにまだ無いため、
        // ファイルだけでも足りない（freshSharedInt を使う他の判定と同じ
        // 両方見）。版番号は単調なので、両方にあれば新しい方が現在の記録
        val readyCopy = runCatching { p.getInt("updateReady", 0) }.getOrDefault(0)
        val readyFresh = freshSharedInt(c, "updateReady", readyCopy)
        val ready = maxOf(readyCopy, readyFresh)
        // 入れた済み・追い越された版の記録の消去は、どちらの読みでも
        // 今の版より新しい「用意できた」が無いときだけ：ファイル側に
        // 新しい記録があるのに写しの古さで消すと、記録ごと更新が失われる
        if ((ready in 1..buildNumber && readyCopy <= buildNumber && readyFresh <= buildNumber) || !keepReady) {
            // 棚プロセスから書くときは stampChecked と同じ手当て：書く前に
            // ファイルから読み直し、棚の古い写し全体の書き出しで本体側の
            // 全体設定を巻き戻さない。本体プロセスでは従来どおり
            val e = p.edit().remove("updateReady").remove("updateNotes").remove("updateVersion")
            if (inShelfProcess()) {
                syncGlobalPrefsFromFile(c)
                e.commit()
            } else {
                e.apply()
            }
        }
        val keep = HashSet<Int>()
        if (keepLatest > buildNumber) keep += keepLatest
        if (keepReady && ready > buildNumber) keep += ready
        if (downloading > 0) keep += downloading
        // 別プロセスで落としている最中の版も残す：downloading の印はダウンロードを
        // 始めたプロセスでしか立たないため、控え経由で他プロセスの実行中も見える
        // bgState() の番号も加える（棚プロセスからの掃除で、本体プロセスが
        // 書き込み中の .part を消さないため）。自分のプロセスで動いていれば
        // bgState() は同じ版を返すので、本体プロセスでの動きは変わらない
        val shared = bgState()
        if (shared.active && shared.number > 0) keep += shared.number
        val dir = File(c.cacheDir, "update")
        val re = Regex("""apk-(\d+)\.apk(\.part)?""")
        dir.listFiles()?.forEach { f ->
            val n = re.matchEntire(f.name)?.groupValues?.get(1)?.toIntOrNull() ?: return@forEach
            if (n !in keep) runCatching { f.delete() }
        }
    }

    /** GitHub から最新のリリースを読む（裏のスレッドで呼ぶ）。
     *  本経路は REST API。API は IP ごとの回数制限（無認証は 1 時間に 60 回）があり、
     *  制限にかかったり応答が読めなかったりするとチェック自体が失敗していた。
     *  API が失敗したときだけ、API を使わない予備経路（Atom フィード）で同じ結論を取りに行く。
     *  予備経路の成功もチェックの結論として扱う（呼び出し側の記録・門番は成功として進む）。
     *  両方とも失敗したら、本経路の失敗をそのまま投げる（失敗の理由の表示は今までどおり） */
    fun fetchLatest(): Release? {
        try {
            return fetchLatestViaApi()
        } catch (e: Exception) {
            try {
                return fetchLatestViaAtom()
            } catch (e2: Exception) {
                throw e
            }
        }
    }

    /** 本経路：REST API から最新のリリースを読む */
    private fun fetchLatestViaApi(): Release {
        val c = URL(API).openConnection() as HttpURLConnection
        c.connectTimeout = 10000
        c.readTimeout = 10000
        c.setRequestProperty("Accept", "application/vnd.github+json")
        try {
            if (c.responseCode != 200) throw java.io.IOException("HTTP ${c.responseCode}")
            val j = JSONObject(c.inputStream.bufferedReader().use { it.readText() })
            // ビルドの番号：説明の「Build: 番号」（v1.0.0 のような版の名前のタグ）。前のリリースはタグの「apk-番号」
            // 読めなかったときは null で返さず失敗として投げる（前は null が「最新です」と誤って出ていた）
            val body = j.optString("body")
            val n = Regex("""(?m)^Build: (\d+)""").find(body)?.groupValues?.get(1)?.toIntOrNull()
                ?: j.optString("tag_name").removePrefix("apk-").toIntOrNull()
                ?: throw java.io.IOException("no build number in the latest release")
            val version = j.optString("tag_name").removePrefix("v")
            val assets = j.optJSONArray("assets") ?: throw java.io.IOException("no assets in the latest release")
            for (i in 0 until assets.length()) {
                val a = assets.getJSONObject(i)
                if (a.optString("name") == assetName) {
                    val notes = notesFromBodyLines(body.lines())
                    // digest は "sha256:<16進>" の形で返る。付いていない版では空のまま（照合なし）。
                    // 形（64桁の16進）でない値は照合に使わない：そのまま渡すと照合が必ず
                    // 失敗し、落とし直しても直らなくなってしまうため（長さの照合までになる）
                    val digest = a.optString("digest").removePrefix("sha256:")
                        .takeIf { it.matches(Regex("[0-9a-fA-F]{64}")) } ?: ""
                    return Release(n, a.optString("browser_download_url"), a.optLong("size"), notes, version, digest)
                }
            }
            throw java.io.IOException("asset $assetName not found in the latest release")
        } finally {
            c.disconnect()
        }
    }

    /** XML の実体参照を戻す（Atom フィードの本文は整形済み HTML が実体参照で入っている） */
    private fun unescapeXml(s: String): String = s
        .replace("&lt;", "<")
        .replace("&gt;", ">")
        .replace("&quot;", "\"")
        .replace("&apos;", "'")
        .replace("&#39;", "'")
        .replace("&amp;", "&")

    /** HTML のタグを取り除いて文字だけにする（予備経路のメモ用） */
    private fun stripTags(s: String): String = unescapeXml(s.replace(Regex("""<[^>]+>"""), "")).trim()

    /** リリース本文の行から、更新内容として出す文章を取り出す。
     *  このプロジェクトの本文は1文ごとの行の並びで、末尾に Build と
     *  Commit の行が付く。空行と末尾の2種の行を取り除き、残りの行を
     *  そのまま内容とする（「- 」で始まる行は印を取り除いて取り込む） */
    private fun notesFromBodyLines(lines: List<String>): String = lines
        .map { it.trim().removePrefix("- ").trim() }
        .filter { it.isNotEmpty() && !it.startsWith("Build:") && !it.startsWith("Commit:") }
        .take(15)
        .joinToString("\n")

    /** ダウンロード先の大きさだけを HEAD で確かめる（予備経路用）。
     *  404 のときは素材そのものが無いので失敗として投げる。大きさが取れないときは 0（不明）で、
     *  呼び出し側とダウンロード側は大きさ不明でも動く作りになっている */
    private fun headSize(url: String): Long {
        val c = URL(url).openConnection() as HttpURLConnection
        c.connectTimeout = 10000
        c.readTimeout = 10000
        c.requestMethod = "HEAD"
        try {
            if (c.responseCode == 404) throw java.io.IOException("asset $assetName not found in the latest release")
            return if (c.responseCode == 200) c.contentLengthLong else 0L
        } catch (e: java.io.IOException) {
            if (e.message?.contains("not found") == true) throw e
            return 0L
        } finally {
            c.disconnect()
        }
    }

    /** 予備経路：REST API を使わず、リリースの Atom フィードから最新のリリースを読む。
     *  フィードの先頭の項目が最新のリリース。タグは項目のリンク（…/releases/tag/タグ）、
     *  番号は本文の「Build: 番号」から取る（API 経路と同じ決まり）。
     *  本文は整形済み HTML で、段落（p）の中に文が br 区切りで並び、
     *  末尾の段落に Build と Commit の行が入る。区切りを行に戻してから、
     *  API 経路と同じ取り出し方（notesFromBodyLines）でメモを拾う。
     *  apk の URL は API が返す browser_download_url と同じ形を組み立てる */
    private fun fetchLatestViaAtom(): Release {
        val c = URL(ATOM).openConnection() as HttpURLConnection
        c.connectTimeout = 10000
        c.readTimeout = 10000
        val xml: String
        try {
            if (c.responseCode != 200) throw java.io.IOException("HTTP ${c.responseCode} (feed)")
            xml = c.inputStream.bufferedReader().use { it.readText() }
        } finally {
            c.disconnect()
        }
        val entry = Regex("""<entry>(.*?)</entry>""", RegexOption.DOT_MATCHES_ALL)
            .find(xml)?.groupValues?.get(1)
            ?: throw java.io.IOException("no entry in the releases feed")
        val tag = Regex("""href="https://github\.com/""" + Regex.escape(REPO) + """/releases/tag/([^"]+)"""")
            .find(entry)?.groupValues?.get(1)
            ?: throw java.io.IOException("no release tag in the releases feed")
        val content = Regex("""<content[^>]*>(.*?)</content>""", RegexOption.DOT_MATCHES_ALL)
            .find(entry)?.groupValues?.get(1)
            ?: throw java.io.IOException("no content in the releases feed")
        val bodyHtml = unescapeXml(content)
        val n = Regex("""Build: (\d+)""").find(bodyHtml)?.groupValues?.get(1)?.toIntOrNull()
            ?: tag.removePrefix("apk-").toIntOrNull()
            ?: throw java.io.IOException("no build number in the releases feed")
        val notes = notesFromBodyLines(
            bodyHtml
                .replace(Regex("""(?i)<br\s*/?>"""), "\n")
                .replace(Regex("""(?i)</p>"""), "\n")
                .replace(Regex("""(?i)</li>"""), "\n")
                .lines()
                .map { stripTags(it) }
        )
        val apkUrl = "https://github.com/$REPO/releases/download/$tag/$assetName"
        return Release(n, apkUrl, headSize(apkUrl), notes, tag.removePrefix("v"))
    }

    /** 「確かめた時刻」を進める。棚プロセスから書くときは recordCheck と
     *  同じ手当て：書く前にファイルから読み直し、棚の古い写し全体の
     *  書き出しで本体側の全体設定を巻き戻さない。本体プロセスでは従来どおり */
    private fun stampChecked(c: Context) {
        val e = prefs(c).edit().putLong("updateCheckedAt", System.currentTimeMillis())
        if (inShelfProcess()) {
            syncGlobalPrefsFromFile(c)
            e.commit()
        } else {
            e.apply()
        }
    }

    /** 「この版は飛ばす」の記録（updateSkip）。棚の更新ダイアログから
     *  書くときは stampChecked と同じ手当て：書く前にファイルから
     *  読み直し、棚の古い写し全体の書き出しで本体側の全体設定を
     *  巻き戻さない。本体プロセスでは従来どおり */
    private fun stampSkipped(c: Context, n: Int) {
        val e = prefs(c).edit().putInt("updateSkip", n)
        if (inShelfProcess()) {
            syncGlobalPrefsFromFile(c)
            e.commit()
        } else {
            e.apply()
        }
    }

    /** 画面が前面にあるときだけ [block] を画面のスレッドで実行する。前面でなければ実行しない
     *  （呼び出し側は「確かめた時刻」を進めていないので、次の起動・再開で知らせ直せる）。
     *  あわせて、MainActivity の起動ゲート（承諾・権限）完了前も実行しない（D6-1／R6-1）：
     *  fix-U の門番は前面追跡コールバックにだけ付いており、checkIfDue 自身の提示
     *  （間隔内の offerInstall、間隔外の取得後の offerInstall／offer は全てここを通る）は
     *  門番の外に残っていたため、初回 onResume でゲート完了前に「入れる」確認が出た。
     *  ここで抑えても [block] 内の記録（出した印・確かめた時刻）は一切消費されず、
     *  「用意できた」記録と APK も残るため、ゲート完了時は startupDone からの
     *  presentAfterStartupGate（記録からの出し直し presentReadyIfAny）で出て、
     *  記録に無い分（取得後の提示）は確かめた時刻が進んでいないので次の再開の
     *  checkIfDue で出し直せる。門番の対象は MainActivity だけ（startupGatePending と
     *  同じ）：棚（CartMenuActivity）・設定画面では従来どおり出す */
    private fun present(activity: Activity, block: () -> Unit) {
        activity.runOnUiThread {
            if (activity.isFinishing) return@runOnUiThread
            val state = (activity as? androidx.lifecycle.LifecycleOwner)?.lifecycle?.currentState
            if (state != null && !state.isAtLeast(androidx.lifecycle.Lifecycle.State.RESUMED)) return@runOnUiThread
            if (startupGatePending(activity)) return@runOnUiThread
            block()
        }
    }

    /** 起動したとき・一覧へ戻ったとき：設定が入っていて、前に確かめてから 6 時間たっていれば確かめる */
    fun checkIfDue(activity: Activity) {
        ensureTracking(activity)
        val p = prefs(activity)
        if (buildNumber <= 0 || busy || !(runCatching { p.getBoolean("updateAuto", true) }.getOrDefault(true))) return
        val now = System.currentTimeMillis()
        // 間隔の門番は写しと保存ファイルの両方を見る：棚プロセスが手動確認・
        // ダウンロード完了で stampChecked を commit() しても、本体の写しには
        // 届かないため、写しだけで判定すると、棚側で進んだ時刻・記録を
        // 知らないまま間隔内経路の掃除が走り、棚で用意した完成品を消す窓が
        // あった。時刻は両方のうち新しい方（＝最後に確かめた時刻）が正しい
        val checkedAt = maxOf(
            runCatching { p.getLong("updateCheckedAt", 0L) }.getOrDefault(0L),
            freshSharedLong(activity, "updateCheckedAt", runCatching { p.getLong("updateCheckedAt", 0L) }.getOrDefault(0L))
        )
        if (now - checkedAt < INTERVAL_MS) {
            // 古い版のファイルの掃除（項目4。入れた済み・追い越された版の残り）。
            // 保持指定の番号は、前回の確認の記録をファイルから直接読む
            // （lastCheckFresh）ものと写しのものの両方から取る：写しだけだと
            // 棚で記録された新しい版が保持指定に入らず、掃除で消える。
            // 掃除側（sweepStale）も「用意できた」を両方見て保持する
            val lc = lastCheckFresh(activity)
            val lcCopy = lastCheck(activity)
            val keepFromCheck = maxOf(
                if (lc.result == CHECK_AVAILABLE) lc.number else 0,
                if (lcCopy.result == CHECK_AVAILABLE) lcCopy.number else 0
            )
            sweepStale(activity, keepFromCheck)
            // ダウンロード済みで、まだ入れていない版があれば知らせる（このプロセスで 1 回だけ）。
            // 「用意できた」も両方を見る（版番号は単調なので新しい方が現在の記録）
            val n = maxOf(
                runCatching { p.getInt("updateReady", 0) }.getOrDefault(0),
                freshSharedInt(activity, "updateReady", runCatching { p.getInt("updateReady", 0) }.getOrDefault(0))
            )
            if (n > buildNumber && apkFile(activity, n).exists() && !hasCertificateMaterial(apkFile(activity, n))) {
                // 残っていたファイルの中身が壊れている（証明書の材料が無い）：
                // 知らせずに消し、「用意できた」記録も戻す（次回の確認で落とし直す）
                runCatching { apkFile(activity, n).delete() }
                p.edit().remove("updateReady").remove("updateNotes").remove("updateVersion").apply()
            }
            if (n > buildNumber && n != runCatching { p.getInt("updateSkip", 0) }.getOrDefault(0) && n != offeredReady && n != freshSharedInt(activity, "updateReadyOffered", runCatching { p.getInt("updateReadyOffered", 0) }.getOrDefault(0)) && apkFile(activity, n).exists()) {
                // ほかの自動の知らせと同じく、画面が前面（RESUMED）のときだけ出す。
                // 前面でなければ offeredReady も立てないので、次の再開で出し直せる
                // 完了の届け（deliverDoneIfAny）と同時に出さないよう、出す直前にも確かめる。
                // 棚（別プロセス）で既に出した場合も、共有の印で締めて二重に出さない。
                // 印の判定は写しではなく保存ファイルから直接読む：棚が提示して
                // commit() で書き出した印は本体の写しに届かないため、写しの
                // ままだと棚で提示済みの版をここでも出してしまう。出す直前の
                // 確認（present の中）でも同じくファイルから読み直す
                present(activity) { if (offeredReady != n && freshSharedInt(activity, "updateReadyOffered", runCatching { p.getInt("updateReadyOffered", 0) }.getOrDefault(0)) != n) { if (offerInstall(activity, n)) { stampReadyOffered(activity, n); updLog(activity, "ready n=$n host=MainActivity via=checkIfDue result=presented") } else { updLog(activity, "ready n=$n host=MainActivity via=checkIfDue result=show-failed") } } }
            }
            return
        }
        // 自動確認は Wi-Fi のときだけ（設定。初期は有効）。モバイル回線や未接続のときは
        // 確かめずに先送りする：門番（updateCheckedAt）も失敗の記録も残さないので、
        // 次に Wi-Fi で起動・再開したときにそのまま確かめ直せる。
        // 手動の「今すぐ確かめる」（checkNow）は対象外で、どの回線でも今までどおり確かめる
        if (runCatching { p.getBoolean("updateCheckWifiOnly", true) }.getOrDefault(true) && !onWifi(activity)) return
        busy = true
        Thread {
            try {
                val r = runCatching { fetchLatest() }
                val rel = r.getOrNull()
                // 失敗したときは何も出さず、時刻も進めない（次の起動・再開でやり直す）。
                // 記録（項目4）だけは残す：設定で「前回は失敗だった」と分かるように
                if (rel == null) { recordCheck(activity, CHECK_FAILED, 0, r.exceptionOrNull()?.message ?: ""); return@Thread }
                // 最新の番号が分かったので、それ以外の版のファイルは追い越された残りとして掃除する（項目4）
                sweepStale(activity, rel.number)
                // チェックの結論はここで確定するので記録する（項目4）。
                // 飛ばすことにした版も「見つけた」こと自体は記録する
                if (rel.number > buildNumber) recordCheck(activity, CHECK_AVAILABLE, rel.number, "")
                else recordCheck(activity, CHECK_LATEST, 0, "")
                // 「飛ばす」記録の判定は写しだけでは不十分：棚で未ダウンロード版を
                // 飛ばして commit() しても本体の写しには届かず、同じ版を取得して
                // 自動ダウンロードまで進んでしまう。presentReadyIfAny と同じく、
                // ファイルから直接読んだ値と写しの値のどちらにあっても効かせる
                // （出す直前の「出した印」判定で使う freshSharedInt と同じ流儀）
                if (rel.number <= buildNumber || rel.number == freshSharedInt(activity, "updateSkip", runCatching { p.getInt("updateSkip", 0) }.getOrDefault(0)) || rel.number == runCatching { p.getInt("updateSkip", 0) }.getOrDefault(0)) { stampChecked(activity); return@Thread }
                val f = apkFile(activity, rel.number)
                if (f.exists() && (rel.size <= 0 || f.length() == rel.size)) {
                    // ダウンロード済み：入れるか聞く
                    present(activity) { stampChecked(activity); if (offeredReady != rel.number && freshSharedInt(activity, "updateReadyOffered", runCatching { p.getInt("updateReadyOffered", 0) }.getOrDefault(0)) != rel.number) { if (offerInstall(activity, rel.number)) { stampReadyOffered(activity, rel.number); updLog(activity, "ready n=${rel.number} host=MainActivity via=checkIfDue-fresh result=presented") } else { updLog(activity, "ready n=${rel.number} host=MainActivity via=checkIfDue-fresh result=show-failed") } } }
                    return@Thread
                }
                val wifiOnly = runCatching { p.getBoolean("updateWifiOnly", true) }.getOrDefault(true)
                if (wifiOnly && !onUnmeteredNetwork(activity)) {
                    present(activity) { stampChecked(activity); offer(activity, rel, showNotes = false) }
                    return@Thread
                }
                // Wi-Fi のときは裏でダウンロードしてから知らせる。進み具合は一覧の帯に出し、
                // 帯の「キャンセル」で止められる（項目3）。ダウンロードの実行と完了の届けは
                // 共通の管理（startDownload）に寄せたので、この画面が回転で作り直されても
                // ダウンロードは最後まで続き、結果（入れる確認）はそのとき前面にある画面へ届く。
                // 失敗したら、手動で落とす案内に切り替える（完了側で offer へ倒す。
                // 前は失敗しても黙って終わり、しかも時刻だけ進んでいたので、その後ずっと何も出なかった）
                startDownload(activity, rel, installDirectly = false)
            } finally {
                busy = false
            }
        }.apply { isDaemon = true }.start()
    }

    /** 設定の「今すぐ確かめる」。裏の自動ダウンロード中でも確かめられ、必ず結果を出す
     *  （前は自動チェックの実行中フラグと共用だったため、その間は押しても何も起きなかった） */
    fun checkNow(activity: Activity) {
        ensureTracking(activity)
        if (buildNumber <= 0) { toast(activity, activity.getString(R.string.update_local_build)); return }
        if (checkingNow) { toast(activity, activity.getString(R.string.update_checking)); return }
        checkingNow = true
        toast(activity, activity.getString(R.string.update_checking))
        // 開始も聞き手へ知らせる（パネルの更新ボードが処理中表示へ切り替わるように）
        notifyCheckListeners()
        Thread {
            val r = runCatching { fetchLatest() }
            // 確かめられたときだけ時刻を進める（失敗で自動チェックまで止めない）
            if (r.isSuccess) {
                stampChecked(activity)
                r.getOrNull()?.let { sweepStale(activity, it.number) } // 追い越された版のファイルの掃除（項目4）
            }
            // 記録（項目4）は成否どちらでも残す
            val rel0 = r.getOrNull()
            // 印は記録（＝聞き手への知らせ）より先に落とす。知らせで作り直される
            // 表示が「確認中」のままにならないようにするため
            checkingNow = false
            when {
                r.isFailure || rel0 == null -> recordCheck(activity, CHECK_FAILED, 0, r.exceptionOrNull()?.message ?: "no release data")
                rel0.number > buildNumber -> recordCheck(activity, CHECK_AVAILABLE, rel0.number, "")
                else -> recordCheck(activity, CHECK_LATEST, 0, "")
            }
            activity.runOnUiThread {
                val rel = r.getOrNull()
                when {
                    r.isFailure -> toast(activity, activity.getString(R.string.update_failed, r.exceptionOrNull()?.message ?: ""))
                    rel == null -> toast(activity, activity.getString(R.string.update_failed, "no release data"))
                    rel.number <= buildNumber -> toast(activity, activity.getString(R.string.update_latest, versionLabel))
                    else -> if (!activity.isFinishing && !activity.isDestroyed) {
                        // 棚側の「更新を確認」は、ダウンロード済みの版があれば
                        // 聞き直し（offer）ではなくインストール確認へ進む。
                        // 本体画面からの確認は従来どおり offer のまま
                        if (activity is CartMenuActivity) offerOrReady(activity, rel) else offer(activity, rel)
                    }
                }
            }
        }.apply { isDaemon = true }.start()
    }

    /**
     * 棚側の手動確認で新しい版が見つかったときの出し分け。
     * その版の完成品ファイルが既にあり、中身の確かめ（照合値と証明書の
     * 材料。downloadWithProgress と同じ downloadedApkOk）を通れば、
     * ダウンロードし直す前提の聞き直し（offer）ではなく、ダウンロード
     * 済みの確認（offerInstall）へ進む。offerInstall が読む「用意できた」
     * 記録（updateReady / updateVersion / updateNotes）が無い場合は、
     * 確かめたこの版のもので揃えてから出す。提示の印もここで立てる
     * （出し直しとの二重出し防止）。
     * 確かめを通らない・ファイルが無い場合は従来どおり offer へ倒す。
     * 確かめには数秒かかり得るため、処理中の表示を出して裏で行う
     * （downloadWithProgress の確かめと同じ作り）
     */
    private fun offerOrReady(activity: Activity, rel: Release) {
        val f = apkFile(activity.applicationContext, rel.number)
        if (!f.exists() || (rel.size > 0 && f.length() != rel.size)) { offer(activity, rel); return }
        showPrepDialog(activity)
        Thread {
            val ok = runCatching { downloadedApkOk(f, rel) }.getOrDefault(false)
            activity.runOnUiThread {
                dismissPrepDialog(activity)
                if (activity.isFinishing || activity.isDestroyed) return@runOnUiThread
                if (!ok) { offer(activity, rel); return@runOnUiThread }
                val p = prefs(activity)
                if (runCatching { p.getInt("updateReady", 0) }.getOrDefault(0) != rel.number) {
                    p.edit().putInt("updateReady", rel.number)
                        .putString("updateNotes", rel.notes).putString("updateVersion", rel.version).apply()
                }
                if (offerInstall(activity, rel.number)) {
                    stampReadyOffered(activity, rel.number)
                    updLog(activity, "ready n=${rel.number} host=${activity.javaClass.simpleName} via=checkNow-shelf result=presented")
                } else {
                    updLog(activity, "ready n=${rel.number} host=${activity.javaClass.simpleName} via=checkNow-shelf result=show-failed")
                }
            }
        }.apply { isDaemon = true }.start()
    }

    private fun onUnmeteredNetwork(c: Context): Boolean {
        val cm = c.getSystemService(ConnectivityManager::class.java) ?: return false
        val caps = cm.getNetworkCapabilities(cm.activeNetwork) ?: return false
        return caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_METERED)
    }

    /** いま Wi-Fi につながっているか（自動確認の Wi-Fi 限定用）。
     *  「従量でない回線」とは別：テザリング等の従量 Wi-Fi でも Wi-Fi として扱う */
    private fun onWifi(c: Context): Boolean {
        val cm = c.getSystemService(ConnectivityManager::class.java) ?: return false
        val caps = cm.getNetworkCapabilities(cm.activeNetwork) ?: return false
        return caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI)
    }

    private fun message(c: Context, version: String, sizeBytes: Long, notes: String): String {
        val mb = if (sizeBytes > 0) String.format(java.util.Locale.ROOT, "%.1f", sizeBytes / 1048576.0) else "?"
        return c.getString(R.string.update_message, versionLabel, "v" + version.removePrefix("v"), mb, notes).trimEnd()
    }

    /** まだダウンロードしていない新しい版：ダウンロードして入れるか聞く。
     *  更新内容の文章を出すのは手動の確認（checkNow）から来たときだけ。
     *  自動の経路（従量回線で落とさない案内、自動ダウンロードの失敗の切り替え）は
     *  案内だけを出し、文章は出さない（利用者の決定） */
    private fun offer(activity: Activity, rel: Release, showNotes: Boolean = true) {
        // 初期の選択は「更新する」に入れる。中立ボタン（この版は飛ばす）が
        // 一番左に置かれるため、既定の一番左への初期選択だと、押していない
        // 「飛ばす」が選ばれたように青く見えていた（実機動画の報告）
        PadDialog(activity).apply { initialFocusButton = androidx.appcompat.app.AlertDialog.BUTTON_POSITIVE }
            .setTitle(R.string.update_title)
            .setMessage(message(activity, rel.version, rel.size, if (showNotes) rel.notes else ""))
            .setPositiveButton(R.string.update_install) { _, _ -> downloadWithProgress(activity, rel) }
            .setNeutralButton(R.string.update_skip) { _, _ -> stampSkipped(activity, rel.number) }
            .setNegativeButton(R.string.update_later, null)
            .show()
    }

    /** ダウンロード済みの新しい版：入れるか聞く。
     *  呼び出しは全て自動ダウンロード由来の経路（完了の届け・記録からの
     *  出し直し・自動確認）だけなので、更新内容の文章は出さない（利用者の決定）。
     *  文章を出すのは手動の確認の案内（offer）だけ */
    /** 戻り値：ダイアログを表示できたか。表示が例外で失敗した場合は false を
     *  返し、呼び出し側は「出した印」を立てない（後で出し直せるようにするため） */
    private fun offerInstall(activity: Activity, n: Int): Boolean {
        val f = apkFile(activity, n)
        val version = runCatching { prefs(activity).getString("updateVersion", "") }.getOrNull() ?: ""
        // 初期の選択は「更新する」に入れる（offer と同じ理由）
        return try {
            PadDialog(activity).apply { initialFocusButton = androidx.appcompat.app.AlertDialog.BUTTON_POSITIVE }
                .setTitle(R.string.update_ready_title)
                .setMessage(message(activity, version, f.length(), ""))
                .setPositiveButton(R.string.update_install) { _, _ ->
                    // 入れる操作そのものも「提示済み」として印を立てる
                    // （出す側が立てている場合が大半だが、経路によらず二重に出さない）
                    stampReadyOffered(activity, n)
                    install(activity, f)
                }
                .setNeutralButton(R.string.update_skip) { _, _ -> stampSkipped(activity, n) }
                .setNegativeButton(R.string.update_later, null)
                .show()
            true
        } catch (e: Exception) {
            false
        }
    }

    /** 手動のダウンロード：進捗ダイアログを出し、終わったらそのまま入れる。
     *  実行は共通の管理（startDownload）に寄せ、ダイアログは表示だけを担う。
     *  画面が回転で作り直されても、ダウンロードは管理側で最後まで続き、
     *  ダイアログは画面の再開時に出し直される（reshowDlDialogIfNeeded）。
     *  終わった後の「入れる・失敗の知らせ」は、完了の届け（presentDone）が担う */
    private fun downloadWithProgress(activity: Activity, rel: Release) {
        // 既にある完成品が中身の確かめ（照合値と証明書の材料）を通る場合は、
        // 実行中のダウンロードに触れず、そのまま入れる。長さだけで入れる段階へ
        // 進めると、壊れたファイルが残っていたときに落とし直し自体が起きず、
        // 毎回同じ失敗になっていたため、確かめは中身まで行う。
        // 確かめは裏で行い、通らなければ通常の経路（ダウンロード側の管理）へ進む
        val f = apkFile(activity.applicationContext, rel.number)
        if (f.exists() && (rel.size <= 0 || f.length() == rel.size)) {
            // 確かめには数秒かかり得る（約 200MB の照合値の計算など）。その間、
            // 案内のダイアログは押した時点で閉じており、進捗ダイアログもまだ
            // 出ないので、画面には何も出ていない状態だった。確かめが終わるまで
            // 処理中の表示を出し、終わったら次の表示（入れる・進捗）へ渡す
            showPrepDialog(activity)
            Thread {
                val ok = runCatching { downloadedApkOk(f, rel) }.getOrDefault(false)
                activity.runOnUiThread {
                    dismissPrepDialog(activity)
                    if (activity.isFinishing || activity.isDestroyed) return@runOnUiThread
                    if (ok) {
                        // 直接入れる経路でも、install() の前に「用意できた」
                        // 記録を書く：記録が無いと、インストール許可の設定
                        // 画面や署名不一致のダイアログで止まって戻ってきた
                        // ときに、記録からの出し直し（presentReadyIfAny）が
                        // 効かず、更新の案内が消えたままになっていた
                        // （記録の揃え方は offerOrReady と同じ）
                        val p = prefs(activity)
                        if (runCatching { p.getInt("updateReady", 0) }.getOrDefault(0) != rel.number) {
                            p.edit().putInt("updateReady", rel.number)
                                .putString("updateNotes", rel.notes).putString("updateVersion", rel.version).apply()
                        }
                        // そのまま入れる経路でも「出した印」を立てる
                        // （presentDone の手動の経路と同じ理由：出し直しとの二重出し防止）
                        stampReadyOffered(activity, rel.number)
                        install(activity, f)
                    } else {
                        if (startDownload(activity, rel, installDirectly = true) == DL_BLOCKED_OTHER_PROCESS) {
                            // 別のプロセスでダウンロードが実行中：2 本目は始めず、
                            // 落としている最中であることだけ知らせる。進み具合と
                            // キャンセルは、控え経由で相手の状態を出す既存の表示
                            // （棚側パネルの更新ページ等）が担い、終われば
                            // 「用意できた」記録からの出し直しで入れる案内が出る
                            toast(activity, activity.getString(R.string.update_already_downloading))
                        } else showDlDialog(activity)
                    }
                }
            }.start()
            return
        }
        if (startDownload(activity, rel, installDirectly = true) == DL_BLOCKED_OTHER_PROCESS) {
            // 別のプロセスでダウンロードが実行中（上の経路と同じ扱い）
            toast(activity, activity.getString(R.string.update_already_downloading))
        } else showDlDialog(activity)
    }

    /** 出している進捗ダイアログと、その画面（別の画面へ移ったら閉じて移す） */
    private var dlDialog: androidx.appcompat.app.AlertDialog? = null
    private var dlDialogOwner: java.lang.ref.WeakReference<Activity>? = null

    /** 出している処理中ダイアログ（「更新する」を押してから進捗が出るまでの間）と、その画面 */
    private var prepDialog: androidx.appcompat.app.AlertDialog? = null
    private var prepDialogOwner: java.lang.ref.WeakReference<Activity>? = null

    /** 入れ替え中（PackageInstaller へ渡した後、結果が届くまで）の印。
     *  入れ替えは端末側が裏で行い、終わるとこのアプリは入れ替えで
     *  閉じられるため、その間は画面に何も出ていなかった。印を戻すのは
     *  結果の届け（UpdateReceiver）が失敗・中止を受けたときだけ
     *  （成功したらこのプロセスごと閉じるので、戻す必要がない）。
     *  受け取りは本体プロセスで動くため、棚プロセスから入れた場合は
     *  控え経由の後始末（settleInstallFromSnapshot）も印を戻す */
    @Volatile private var installing = false

    /** いま入れ替え中のセッションの番号（-1 = 入れ替えていない）。
     *  結果の控えと照らし合わせ、どの入れ替えへの結果かを取り違えないために使う */
    @Volatile private var installSession = -1

    /** 出している入れ替え中のダイアログと、その画面 */
    private var installDialog: androidx.appcompat.app.AlertDialog? = null
    private var installDialogOwner: java.lang.ref.WeakReference<Activity>? = null

    /** 処理中の表示：押した直後から出す。進み具合はまだ無いので割合は出さず、
     *  文言は既存の「新しい版を確かめています…」を使う。進捗ダイアログと同じく、
     *  閉じた後のダイアログには触らない（確認は isShowing と同じ画面のスレッドで行う） */
    private fun showPrepDialog(activity: Activity) {
        if (activity.isFinishing || activity.isDestroyed) return
        val current = prepDialog
        if (current != null && current.isShowing) {
            if (prepDialogOwner?.get() === activity) return // この画面に既に出ている
            runCatching { current.dismiss() } // 別の画面に出ていたら閉じて移す
        }
        val bar = ProgressBar(activity).apply {
            val pad = (24 * resources.displayMetrics.density).toInt()
            setPadding(pad, pad, pad, 0)
        }
        val dlg = PadDialog(activity)
            .setTitle(R.string.update_checking)
            .setView(bar)
            .setCancelable(false)
            .show()
        prepDialog = dlg
        prepDialogOwner = java.lang.ref.WeakReference(activity)
        dlg.setOnDismissListener {
            if (prepDialog === dlg) { prepDialog = null; prepDialogOwner = null }
        }
    }

    /** 処理中の表示を閉じる（出した画面からのみ。ほかの画面に出ている物は触らない） */
    private fun dismissPrepDialog(activity: Activity) {
        val current = prepDialog ?: return
        if (prepDialogOwner?.get() !== activity) return
        if (current.isShowing) runCatching { current.dismiss() }
    }

    /** 入れ替え中の表示：入れ替えを端末側へ渡した（コミットが済んだ）直後から
     *  出す。進み具合は端末側の仕事でこちらでは分からないため割合は出さず、
     *  文言は「更新を入れています…」。処理中の表示と同じく、閉じた後の
     *  ダイアログには触らない */
    private fun showInstallDialog(activity: Activity) {
        if (activity.isFinishing || activity.isDestroyed) return
        val current = installDialog
        if (current != null && current.isShowing) {
            if (installDialogOwner?.get() === activity) return // この画面に既に出ている
            runCatching { current.dismiss() } // 別の画面に出ていたら閉じて移す
        }
        val bar = ProgressBar(activity).apply {
            val pad = (24 * resources.displayMetrics.density).toInt()
            setPadding(pad, pad, pad, 0)
        }
        val dlg = PadDialog(activity)
            .setTitle(R.string.update_installing)
            .setView(bar)
            .setCancelable(false)
            .show()
        installDialog = dlg
        installDialogOwner = java.lang.ref.WeakReference(activity)
        dlg.setOnDismissListener {
            if (installDialog === dlg) { installDialog = null; installDialogOwner = null }
        }
    }

    /** 入れ替え中の表示を閉じる（結果の届けから呼ぶ。出した画面が回転で
     *  既に消えていることもあるため、画面ではなくダイアログそのものを閉じる） */
    private fun dismissInstallDialog() {
        val current = installDialog ?: return
        if (current.isShowing) runCatching { current.dismiss() }
    }

    /** 画面の再開時：入れ替え中なら、ダイアログを出し直す（回転で画面が
     *  作り直されても、入れ替え中であることが見え続けるように。
     *  前面の追跡から呼ばれる） */
    private fun reshowInstallDialogIfNeeded(a: Activity) {
        if (!isUpdateHost(a)) return
        // 失敗・中止の結果が控えに届いていれば、出し直さずに印と表示を戻す
        // （棚プロセスから入れた場合、結果の受け取りは本体プロセスで動くため）
        if (installing && !settleInstallFromSnapshot()) showInstallDialog(a)
    }

    /** 手動ダウンロードの進捗ダイアログ（表示だけ）。
     *  状態の通知で進み具合を合わせ、終わったら閉じる。閉じた後のダイアログには
     *  触らない（v1.0.22 の実機クラッシュの教訓：確認は isShowing と同じ
     *  画面のスレッドで行う）。画面が破棄されていたら聞き手は自分で外れる */
    private fun showDlDialog(activity: Activity) {
        if (activity.isFinishing || activity.isDestroyed) return
        val s = bgState()
        if (!s.active || !s.manual) return
        val current = dlDialog
        if (current != null && current.isShowing) {
            if (dlDialogOwner?.get() === activity) return // この画面に既に出ている
            runCatching { current.dismiss() } // 別の画面に出ていたら閉じて移す
        }
        val bar = ProgressBar(activity, null, android.R.attr.progressBarStyleHorizontal).apply {
            max = 100
            val pad = (20 * resources.displayMetrics.density).toInt()
            setPadding(pad, pad, pad, 0)
        }
        val pct0 = s.pct.coerceIn(0, 100)
        bar.progress = pct0
        val dlg = PadDialog(activity)
            .setTitle(activity.getString(R.string.update_downloading, pct0))
            .setView(bar)
            .setNegativeButton(android.R.string.cancel) { _, _ -> cancelBackgroundDownload() }
            .setCancelable(false)
            .show()
        dlDialog = dlg
        dlDialogOwner = java.lang.ref.WeakReference(activity)
        val listener = object : () -> Unit {
            override fun invoke() {
                if (activity.isDestroyed) { removeBgListener(this); return }
                val st = bgState()
                if (!st.active) {
                    removeBgListener(this)
                    if (dlg.isShowing) runCatching { dlg.dismiss() }
                    return
                }
                if (!dlg.isShowing || activity.isFinishing) return
                val pct = st.pct.coerceIn(0, 100)
                bar.progress = pct
                dlg.setTitle(activity.getString(R.string.update_downloading, pct))
            }
        }
        addBgListener(listener)
        dlg.setOnDismissListener {
            removeBgListener(listener)
            if (dlDialog === dlg) { dlDialog = null; dlDialogOwner = null }
        }
    }

    /** 画面の再開時：手動ダウンロードの最中なら、進捗ダイアログを出し直す
     *  （回転で画面が作り直されても、ダウンロード中であることが見え続けるように。
     *  前面の追跡から呼ばれる） */
    private fun reshowDlDialogIfNeeded(a: Activity) {
        if (!isUpdateHost(a)) return
        val s = bgState()
        if (s.active && s.manual) showDlDialog(a)
    }

    /** 署名の鍵のかたまり（SHA-256）。読めなければ null */
    @Suppress("DEPRECATION")
    private fun signerDigests(info: android.content.pm.PackageInfo?): Set<String>? {
        info ?: return null
        val sigs = if (Build.VERSION.SDK_INT >= 28) {
            val si = info.signingInfo ?: return null
            if (si.hasMultipleSigners()) si.apkContentsSigners else si.signingCertificateHistory
        } else info.signatures
        sigs ?: return null
        val md = MessageDigest.getInstance("SHA-256")
        return sigs.map { s -> md.digest(s.toByteArray()).joinToString("") { "%02x".format(it) } }.toSet()
    }

    @Suppress("DEPRECATION")
    private fun signaturesMatch(c: Context, apk: File): Boolean {
        val flag = if (Build.VERSION.SDK_INT >= 28) PackageManager.GET_SIGNING_CERTIFICATES else PackageManager.GET_SIGNATURES
        val mine = signerDigests(runCatching { c.packageManager.getPackageInfo(c.packageName, flag) }.getOrNull()) ?: return true
        val pi = c.packageManager.getPackageArchiveInfo(apk.path, flag) ?: return true
        pi.applicationInfo?.let { it.sourceDir = apk.path; it.publicSourceDir = apk.path }
        val theirs = signerDigests(pi) ?: return true // 読めないときは入れてみる（だめなら Android が断る）
        return mine.any { it in theirs }
    }

    /** 落とした（落としてあった）APK の中身の確かめ：照合値が分かる版では
     *  SHA-256 まで、どの版でも「証明書の材料があること」まで確かめる。
     *  ダウンロード側（DlCore）の verifyContent として渡す */
    private fun downloadedApkOk(f: File, rel: Release): Boolean {
        if (rel.sha256.isNotEmpty() && !sha256Hex(f).equals(rel.sha256, ignoreCase = true)) return false
        return hasCertificateMaterial(f)
    }

    /** ファイルの SHA-256（16進・小文字）を流れ読みで計算する */
    private fun sha256Hex(f: File): String {
        val md = MessageDigest.getInstance("SHA-256")
        f.inputStream().use { input ->
            val buf = ByteArray(256 * 1024)
            while (true) {
                val n = input.read(buf)
                if (n < 0) break
                md.update(buf, 0, n)
            }
        }
        return md.digest().joinToString("") { "%02x".format(it) }
    }

    /** APK の中に証明書の材料（署名）があるか。v1（META-INF の中の署名ファイル）
     *  でも v2 以降（中央目録の直前の署名ブロック）でも、どちらかあればよい。
     *  どちらも無い物は、入れる段階で必ず「証明書がありません
     *  （INSTALL_PARSE_FAILED_NO_CERTIFICATES）」と弾かれる。
     *  読むのは中央目録と末尾だけなので、大きなファイルでも軽い */
    private fun hasCertificateMaterial(f: File): Boolean {
        if (!f.isFile || f.length() < 22) return false
        // v1 署名：META-INF の中の署名ファイル（*.SF 等）
        val v1 = runCatching {
            java.util.zip.ZipFile(f).use { z ->
                z.entries().asSequence().any { e ->
                    val n = e.name
                    n.startsWith("META-INF/") &&
                        (n.endsWith(".SF") || n.endsWith(".RSA") || n.endsWith(".DSA") || n.endsWith(".EC"))
                }
            }
        }.getOrDefault(false)
        if (v1) return true
        // v2 以降：中央目録の直前にある署名ブロックの印（APK Sig Block 42）
        return runCatching {
            val len = f.length()
            val tailSize = minOf(len, 22L + 65536L).toInt()
            val tail = ByteArray(tailSize)
            java.io.RandomAccessFile(f, "r").use { r ->
                r.seek(len - tailSize)
                r.readFully(tail)
            }
            // EOCD（PK\x05\x06）を末尾から探す
            var eocd = -1
            var i = tailSize - 22
            while (i >= 0) {
                if (tail[i] == 0x50.toByte() && tail[i + 1] == 0x4B.toByte() &&
                    tail[i + 2] == 0x05.toByte() && tail[i + 3] == 0x06.toByte()
                ) { eocd = i; break }
                i--
            }
            if (eocd < 0) return@runCatching false
            val cdOff = (tail[eocd + 16].toLong() and 0xFF) or
                ((tail[eocd + 17].toLong() and 0xFF) shl 8) or
                ((tail[eocd + 18].toLong() and 0xFF) shl 16) or
                ((tail[eocd + 19].toLong() and 0xFF) shl 24)
            if (cdOff < 16 || cdOff > len) return@runCatching false
            val magic = ByteArray(16)
            java.io.RandomAccessFile(f, "r").use { r ->
                r.seek(cdOff - 16)
                r.readFully(magic)
            }
            String(magic, Charsets.US_ASCII) == "APK Sig Block 42"
        }.getOrDefault(false)
    }

    /** 入れる（不明なアプリのインストールの許可がなければ、許可の画面へ） */
    fun install(activity: Activity, apk: File) {
        // 証明書の材料が無いファイルは、インストーラへ渡しても必ず
        // 「証明書がありません」で弾かれる。渡さずに消し、落とし直しになることを
        // 知らせる（残しておくと、次も同じファイルで同じ失敗になる）
        if (!hasCertificateMaterial(apk)) {
            runCatching { apk.delete() }
            toast(activity, activity.getString(R.string.update_download_failed, "no certificates in the downloaded file"))
            return
        }
        val pm = activity.packageManager
        if (!signaturesMatch(activity, apk)) {
            PadDialog(activity)
                .setTitle(R.string.update_title)
                .setMessage(activity.getString(R.string.update_sign_mismatch, activity.getString(R.string.menu_backup_export)))
                .setPositiveButton(R.string.update_open_page) { _, _ ->
                    runCatching { activity.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(PAGE))) }
                }
                .setNegativeButton(android.R.string.cancel, null)
                .show()
            return
        }
        if (!pm.canRequestPackageInstalls()) {
            PadDialog(activity)
                .setTitle(R.string.update_title)
                .setMessage(R.string.update_allow_install)
                .setPositiveButton(R.string.update_open_settings) { _, _ ->
                    runCatching {
                        activity.startActivity(Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, Uri.parse("package:" + activity.packageName)))
                    }
                }
                .setNegativeButton(android.R.string.cancel, null)
                .show()
            return
        }
        var sessionId = -1
        var committed = false
        runCatching {
            val installer = pm.packageInstaller
            val params = PackageInstaller.SessionParams(PackageInstaller.SessionParams.MODE_FULL_INSTALL)
            params.setAppPackageName(activity.packageName)
            params.setSize(apk.length())
            if (Build.VERSION.SDK_INT >= 31) params.setRequireUserAction(PackageInstaller.SessionParams.USER_ACTION_NOT_REQUIRED)
            val id = installer.createSession(params)
            sessionId = id
            installer.openSession(id).use { s ->
                apk.inputStream().use { input ->
                    s.openWrite("update.apk", 0, apk.length()).use { out ->
                        input.copyTo(out)
                        s.fsync(out)
                    }
                }
                val flags = PendingIntent.FLAG_UPDATE_CURRENT or (if (Build.VERSION.SDK_INT >= 31) PendingIntent.FLAG_MUTABLE else 0)
                val pi = PendingIntent.getBroadcast(activity, id,
                    Intent(activity, UpdateReceiver::class.java).setAction(ACTION_STATUS), flags)
                s.commit(pi.intentSender)
                committed = true
            }
        }.onFailure {
            // 途中で失敗したらセッションを破棄する（前は閉じただけで残り、使われないセッションがたまっていた）
            if (!committed && sessionId >= 0) runCatching { pm.packageInstaller.abandonSession(sessionId) }
            toast(activity, activity.getString(R.string.update_install_failed, it.message ?: ""))
        }
        if (committed) {
            // ここから先の入れ替えは端末側が裏で行う。終わるまで画面には
            // 何も出ず、終わるとこのアプリは入れ替えで閉じられるため、
            // 入れ替え中であることの表示をここから出し続ける。
            // 失敗・中止の届けが来たら UpdateReceiver が閉じ、成功したら
            // このプロセスごと閉じるので表示も一緒に消える。
            // ただし結果の受け取りは本体プロセスで動くため、棚プロセスから
            // 入れた場合は受け取りが棚側の印を戻せない。入れ替え中であることを
            // 控えへ書いておき、結果は控え経由で受け取る（watchInstallResult）
            installing = true
            installSession = sessionId
            writeInstallSnapshot(activity, sessionId, "installing")
            showInstallDialog(activity)
            watchInstallResult()
        }
    }

    private fun toast(c: Context, s: String) = Toast.makeText(c, s, Toast.LENGTH_LONG).show()

    /** PackageInstaller の結果：確認が要るときは確認の画面を出す */
    class UpdateReceiver : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            when (val st = intent.getIntExtra(PackageInstaller.EXTRA_STATUS, PackageInstaller.STATUS_FAILURE)) {
                PackageInstaller.STATUS_PENDING_USER_ACTION -> {
                    @Suppress("DEPRECATION")
                    val confirm = if (Build.VERSION.SDK_INT >= 33) intent.getParcelableExtra(Intent.EXTRA_INTENT, Intent::class.java)
                                  else intent.getParcelableExtra(Intent.EXTRA_INTENT)
                    // 開けなかった場合は保持して再試行する（presentPendingConfirm）。
                    // 前は 1 回の試行で失敗を握り潰していたため、確認が消えることがあった
                    confirm?.let { presentPendingConfirm(context, intent.getIntExtra(PackageInstaller.EXTRA_SESSION_ID, -1), it) }
                }
                PackageInstaller.STATUS_SUCCESS -> {
                    clearPendingConfirm(context) // 入れ替えが済んだので、保持中の確認はもう要らない
                    // 確認の記録を「入れた版が最新」の状態に書き直す
                    // （sweepStale で updateReady が消える前に呼ぶこと）
                    noteInstalled(context)
                    // 結果は控えにも書く：棚プロセスから入れた場合は、
                    // 棚側が控えを見て同じ書き直しをする
                    // （settleInstallFromSnapshot）
                    writeInstallSnapshot(context, intent.getIntExtra(PackageInstaller.EXTRA_SESSION_ID, -1), "success")
                    sweepStale(context, 0, keepReady = false) // 入れた版のファイルはもう要らない（項目4）
                }
                PackageInstaller.STATUS_FAILURE_ABORTED -> {
                    // 「キャンセル」を押した：入れ替えは終わったので表示を閉じる。
                    // 結果は控えにも書く：この受け取りは本体プロセスで動くため、
                    // 棚プロセスから入れた場合は、棚側が控えを見て自分の印と
                    // 表示を戻す（settleInstallFromSnapshot）
                    clearPendingConfirm(context) // 終わった入れ替えへの確認は出し直さない
                    installing = false
                    dismissInstallDialog()
                    writeInstallSnapshot(context, intent.getIntExtra(PackageInstaller.EXTRA_SESSION_ID, -1), "aborted")
                }
                else -> {
                    // 失敗：入れ替えは終わったので表示を閉じ、従来どおり理由を知らせる。
                    // 結果は控えにも書く（中止のときと同じ理由）
                    clearPendingConfirm(context) // 終わった入れ替えへの確認は出し直さない
                    installing = false
                    dismissInstallDialog()
                    val msg = intent.getStringExtra(PackageInstaller.EXTRA_STATUS_MESSAGE) ?: "status $st"
                    writeInstallSnapshot(context, intent.getIntExtra(PackageInstaller.EXTRA_SESSION_ID, -1), "failed", msg)
                    toast(context, context.getString(R.string.update_install_failed, msg))
                }
            }
        }
    }
}
