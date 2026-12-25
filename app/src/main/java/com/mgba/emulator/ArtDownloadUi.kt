package com.mgba.emulator

import android.app.Activity
import android.app.Application
import android.content.Context
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.widget.ProgressBar
import androidx.appcompat.app.AlertDialog
import java.lang.ref.WeakReference

/**
 * ボックスアート・ラベルのダウンロード中のポップアップ。
 *
 * ユーザーの指示（「ダウンロード中はポップアップを必ず表示させて」、対象は自動・手動の
 * 両方、中身は「ダウンロード中」の表示だけ）を受けたもの。進み具合の件数や
 * 中止ボタンは付けない。
 *
 * 取得の入口（自動取得の仕事、手動の個別・一括）が begin / end で挟み、走っている
 * 件数を数える。1件以上走っている間は前面の画面（ライブラリとゲームの個別メニュー
 * だけ。ゲーム中などには出さない）にポップアップを出し、最後の1件が終わったら消す。
 * 画面の作り直し（回転など）で画面が替わっても、前面の追跡（Updater と同じ形）で
 * 新しい画面へ出し直す。閉じた後のダイアログには触らない（確認と操作は画面の
 * スレッドで行う）。
 *
 * ただし2つの場面では出さない（取得自体は止めない）。アプリの起動直後で、
 * 最初の画面（棚、またはライブラリの画面自身）がまだ表示されていない間と、
 * ゲームを選んで起動する場面（エミュレーターの画面へ移り切るまで）。
 * どちらの場面でも、ライブラリの画面が素の地のまま前面に出るため、その上に
 * 「ダウンロード中」だけが一瞬出て、変なページのように見えていた
 */
object ArtDownloadUi {

    private val main = Handler(Looper.getMainLooper())
    private val lock = Object()

    /** 走っている取得の件数（裏のスレッドから begin / end される） */
    private var active = 0

    /**
     * 起動直後の門番。プロセスが始まったときは掛かっていて、最初の画面
     * （3D の棚、またはライブラリの画面自身）が表示されたら外れる（戻らない）。
     * 掛かっている間は、取得が走っていてもポップアップは出さない
     * （起動直後は、棚が開く前にライブラリの無地の地の上に「ダウンロード中」だけが
     * 一瞬出て、変なページのように見えていた。取得自体は止めない）
     */
    @Volatile private var startupHold = true

    /**
     * ゲームの起動中の門番。ゲームを選んでから、エミュレーターの画面へ移り切る
     * までの間は出さない（MainActivity の launchInFlight と連動する。
     * 移る途中でライブラリが一瞬前面に戻り、そのときに走っている取得の
     * ポップアップが一瞬見えていた）
     */
    @Volatile private var launchHold = false

    /** いま前面（RESUMED）にある画面 */
    @Volatile private var front: WeakReference<Activity>? = null
    /** 前面の追跡を登録した Application（登録はその実体ごとに1回） */
    @Volatile private var trackedApp: WeakReference<Application>? = null

    /** 出しているポップアップと、その画面（画面のスレッドだけで触る） */
    private var dialog: AlertDialog? = null
    private var dialogOwner: WeakReference<Activity>? = null

    /** 取得の開始。裏のスレッドから呼んでよい。
     *  呼び出し側の画面が渡され、その画面が前面に出ている途中（STARTED 以上）なら、前面の画面として
     *  取り込む（前面の追跡は登録した後の再開しか拾えないため、ライブラリ表示の
     *  直後に始まる自動取得では、登録の前に再開が終わっている） */
    fun begin(context: Context) {
        ensureTracking(context)
        (context as? Activity)?.let { a ->
            val state = (a as? androidx.lifecycle.LifecycleOwner)?.lifecycle?.currentState
            if (state != null && state.isAtLeast(androidx.lifecycle.Lifecycle.State.STARTED)) {
                front = WeakReference(a)
            }
        }
        synchronized(lock) { active++ }
        main.post { refresh() }
    }

    /** 取得の終了。裏のスレッドから呼んでよい */
    fun end() {
        synchronized(lock) { if (active > 0) active-- }
        main.post { refresh() }
    }

    /** 走っている取得があるか（確認用） */
    fun isActive(): Boolean = synchronized(lock) { active > 0 }

    /**
     * 最初の画面が表示されたときに、起動直後の門番を外す（外れたら戻らない）。
     * 本体プロセスでは MainActivity から呼ばれ、きっかけは2つ: ライブラリ自身が最初の
     * 画面のときは最初の描画の直前、棚が最初の画面のときは棚を開いて前面が
     * 棚へ移る onPause（棚は別プロセスで動くため、前面の追跡では検知できない）。
     * まだ取得が走っていれば、その時点で従来どおり出す
     */
    fun releaseStartupHold() {
        if (!startupHold) return
        startupHold = false
        main.post { refresh() }
    }

    /** 起動直後の門番が掛かっているか（確認用） */
    fun isStartupHeld(): Boolean = startupHold

    /**
     * ゲームの起動中の門番を掛ける・外す（MainActivity の起動の印から呼ばれる）。
     * 掛けたときは、出ているポップアップも閉じる（移る途中で見えないように）。
     * 外したときに、まだ取得が走っていて前面が出せる画面なら、従来どおり出し直す
     */
    fun setLaunchHold(held: Boolean) {
        if (launchHold == held) return
        launchHold = held
        main.post { refresh() }
    }

    /** ゲームの起動中の門番が掛かっているか（確認用） */
    fun isLaunchHeld(): Boolean = launchHold

    /** 走っている取得の件数（確認用） */
    fun activeCount(): Int = synchronized(lock) { active }

    /** ポップアップが出ているか（確認用） */
    fun isPopupShowing(): Boolean = dialog?.isShowing == true

    /** 前面の画面を追う登録（Application の実体ごとに1回だけ。Updater と同じ形） */
    private fun ensureTracking(context: Context) {
        val app = context.applicationContext as? Application ?: return
        if (trackedApp?.get() === app) return
        synchronized(lock) {
            if (trackedApp?.get() === app) return
            trackedApp = WeakReference(app)
        }
        app.registerActivityLifecycleCallbacks(object : Application.ActivityLifecycleCallbacks {
            override fun onActivityResumed(a: Activity) {
                // 棚（CartMenuActivity）は別プロセス（:cart3d）で動くため、ここには
                // 現れない。棚が最初の画面のときの門番の解除は、棚を開いた
                // MainActivity の onPause 側で行う（そちらのコメント参照）
                front = WeakReference(a)
                refresh()
            }
            override fun onActivityPaused(a: Activity) {
                if (front?.get() === a) front = null
            }
            override fun onActivityDestroyed(a: Activity) {
                if (front?.get() === a) front = null
                // 出した画面が終わるときは、その画面のポップアップを閉じる
                // （閉じた画面の窓に触り続けないため。取得が続いていれば、
                // 次に前面になる画面で出し直す）
                if (dialogOwner?.get() === a) dismiss()
            }
            override fun onActivityCreated(a: Activity, b: Bundle?) = Unit
            override fun onActivityStarted(a: Activity) = Unit
            override fun onActivityStopped(a: Activity) = Unit
            override fun onActivitySaveInstanceState(a: Activity, b: Bundle) = Unit
        })
    }

    /** ポップアップを出してよい画面か（取得が始まる画面だけ。ゲーム中などには出さない）。
     *  棚（CartMenuActivity）も、ラベル一括取得が棚の上で走るようになったため対象にする。
     *  棚は別プロセス（:cart3d）でのみ現れるので、本体プロセス側の判定には影響しない
     *  （棚のプロセスでは、起動直後の門番は CartMenuActivity 自身が外す） */
    private fun isHost(a: Activity) = a is MainActivity || a is GameMenuActivity || a is CartMenuActivity

    /**
     * 状態に合わせてポップアップを出し直す（画面のスレッドで呼ぶこと）。
     * 走っている取得があれば前面の画面へ出し、無ければ閉じる。
     * 別の画面に出ていたら閉じて移す
     */
    private fun refresh() {
        // 起動直後（最初の画面が出るまで）と、ゲームの起動中は出さない。
        // 取得自体は止めず、出ているものも閉じておく（門番が外れたときに、
        // まだ走っていれば出し直す）
        if (startupHold || launchHold) {
            dismiss()
            return
        }
        if (!isActive()) {
            dismiss()
            return
        }
        val a = front?.get()
        if (a == null || !isHost(a) || a.isFinishing || a.isDestroyed) {
            // 出せる画面が前面に無い間は閉じておく（前面に戻ったら出し直す）
            dismiss()
            return
        }
        val cur = dialog
        if (cur != null && cur.isShowing && dialogOwner?.get() === a) return // この画面に既に出ている
        dismiss() // 別の画面に出ていたら閉じて移す
        val bar = ProgressBar(a).apply {
            val pad = (24 * a.resources.displayMetrics.density).toInt()
            setPadding(pad, pad, pad, 0)
        }
        val dlg = PadDialog(a)
            .setTitle(R.string.art_downloading)
            .setView(bar)
            .setCancelable(false)
            .show()
        dialog = dlg
        dialogOwner = WeakReference(a)
        dlg.setOnDismissListener {
            if (dialog === dlg) {
                dialog = null
                dialogOwner = null
            }
        }
    }

    /** 出しているポップアップを閉じる（画面のスレッドで呼ぶこと） */
    private fun dismiss() {
        val cur = dialog ?: return
        dialog = null
        dialogOwner = null
        if (cur.isShowing) runCatching { cur.dismiss() }
    }
}
