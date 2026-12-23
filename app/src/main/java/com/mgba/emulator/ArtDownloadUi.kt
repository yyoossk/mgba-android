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
 */
object ArtDownloadUi {

    private val main = Handler(Looper.getMainLooper())
    private val lock = Object()

    /** 走っている取得の件数（裏のスレッドから begin / end される） */
    private var active = 0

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

    /** ポップアップを出してよい画面か（取得が始まる画面だけ。ゲーム中などには出さない） */
    private fun isHost(a: Activity) = a is MainActivity || a is GameMenuActivity

    /**
     * 状態に合わせてポップアップを出し直す（画面のスレッドで呼ぶこと）。
     * 走っている取得があれば前面の画面へ出し、無ければ閉じる。
     * 別の画面に出ていたら閉じて移す
     */
    private fun refresh() {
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
