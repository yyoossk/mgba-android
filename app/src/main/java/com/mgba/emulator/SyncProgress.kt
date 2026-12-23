package com.mgba.emulator

import android.content.Context
import android.os.Handler
import android.os.Looper

/**
 * 同期の進み具合（項目19）：同期が走っている間、「あと何件か」と「いま移している
 * ファイル」を、設定の各節（クラウド・NAS・フォルダ）の同期ボタンの副題に出すための
 * 共有の置き場。システム通知は出さない。
 *
 * エンジン側の差し込み口：
 *   ・1 分類の処理を始める前に [begin]（対象の件数と分類名）
 *   ・1 ファイル移すたびに [tick]（そのファイル名）
 *   ・同期全体が終わったら [finish]
 * 報告は裏の糸から来るので、状態は @Volatile に持ち、聞き手への通知は
 * メインの糸へ寄せてから行う。
 */
object SyncProgress {

    data class State(
        val running: Boolean,
        val folder: String,
        val done: Int,
        val total: Int,
        val current: String,
        /** 列に入って開始を待っている状態（件数はまだ数えられない） */
        val queued: Boolean = false
    )

    private val states = HashMap<String, State>()
    private val listeners = ArrayList<() -> Unit>()
    private val main = Handler(Looper.getMainLooper())

    private fun idle() = State(false, "", 0, 0, "")

    @Synchronized
    fun state(backend: String): State = states[backend] ?: idle()

    /** 列に入った印（実行が始まる前から「待っている」ことを出すため） */
    @Synchronized
    fun noteQueued(backend: String) {
        val cur = states[backend]
        if (cur != null && cur.running) return
        states[backend] = State(true, "", 0, 0, "", queued = true)
        notifyListeners()
    }

    /**
     * 実行そのものの開始（分類の処理が始まる前：名前の付け替えなどの段でも
     * 「同期しています」と出せるように、件数なしの実行中にする）。
     */
    @Synchronized
    fun beginRun(backend: String) {
        val cur = states[backend]
        if (cur != null && cur.running && !cur.queued) return
        states[backend] = State(true, "", 0, 0, "")
        notifyListeners()
    }

    /** 試し直しの開始：前の試行の件数を引き継がず、数え直す */
    @Synchronized
    fun restart(backend: String) {
        val cur = states[backend]
        if (cur == null || !cur.running) return
        states[backend] = State(true, "", 0, 0, "")
        notifyListeners()
    }

    /** 分類の処理の開始（対象 [total] 件）。既に走っている分類があれば件数を足す */
    @Synchronized
    fun begin(backend: String, folder: String, total: Int) {
        val cur = states[backend]
        states[backend] = if (cur != null && cur.running) {
            State(true, folder, cur.done, cur.total + total, cur.current)
        } else {
            State(true, folder, 0, total, "")
        }
        notifyListeners()
    }

    /** 1 件処理した（[name] はいま処理したファイル名。移した・飛ばしたを問わず、
     * そのファイルの判断が終わった時点で数える：総数は「判断の対象の件数」） */
    @Synchronized
    fun tick(backend: String, name: String) {
        val cur = states[backend] ?: return
        if (!cur.running) return
        states[backend] = State(true, cur.folder, cur.done + 1, cur.total, name)
        notifyListeners()
    }

    /** 同期全体の終了 */
    @Synchronized
    fun finish(backend: String) {
        states[backend] = idle()
        notifyListeners()
    }

    /** 設定画面の副題に出す 1 行（走っていないときは null） */
    fun summaryLine(context: Context, backend: String): String? {
        val s = state(backend)
        if (!s.running) return null
        if (s.queued) return context.getString(R.string.sync_progress_waiting)
        // 件数がまだ数えられていない段（名前の付け替えなど）では件数を出さない
        if (s.total == 0) return context.getString(R.string.sync_progress_working)
        val remain = (s.total - s.done).coerceAtLeast(0)
        return if (s.current.isNotEmpty()) {
            context.getString(R.string.sync_progress_running, remain, s.current)
        } else {
            context.getString(R.string.sync_progress_running_noname, remain)
        }
    }

    // ---- 聞き手（設定画面が開いている間だけ登録する） ----

    fun addListener(l: () -> Unit) {
        synchronized(listeners) { listeners += l }
    }

    fun removeListener(l: () -> Unit) {
        synchronized(listeners) { listeners -= l }
    }

    private fun notifyListeners() {
        val snapshot = synchronized(listeners) { listeners.toList() }
        if (snapshot.isEmpty()) return
        main.post { for (l in snapshot) runCatching { l() } }
    }
}
