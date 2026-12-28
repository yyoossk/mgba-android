package com.mgba.emulator

import android.content.Context
import android.os.Handler
import android.os.Looper
import android.os.Process
import org.json.JSONObject
import java.io.File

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
 *
 * プロセスをまたぐ共有：同期のエンジンは本体プロセスでだけ走るため、棚
 * （:cart3d プロセス）のパネルからはこのプロセス内状態が常に止まって見えた。
 * 状態が変わるたびに控えファイル（cacheDir の sync_progress.json）へ書き出し、
 * 自分のプロセスで止まっている読み手は、控えが新しく・書いたプロセスが生きて
 * いればそちらを読む（個別メニューの控え cart3d_pending.json と同じ作法。
 * SharedPreferences の写しはプロセスごとに古くなるため使わない）。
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

    // ---- プロセスをまたぐ控え（棚側パネルから進み具合を読むため） ----

    /** 控えのファイル名（cacheDir の中。本体プロセスが書き、棚プロセスが読む） */
    const val SNAPSHOT_NAME = "sync_progress.json"
    /** 控えの書き出しの間引き（tick はファイルごとに来るため。終わりの書き出しは常に即） */
    private const val SNAPSHOT_MIN_INTERVAL_MS = 500L

    @Volatile private var appCtx: Context? = null
    private var lastSnapshotAt = 0L
    /** 読み側の控えの控え（ファイルの更新時刻と大きさが同じなら読み直さない） */
    private var readCache: Pair<String, State>? = null

    /** アプリ起動時に控えの置き場所を覚える（App.onCreate から、どのプロセスでも呼ばれる） */
    fun bind(c: Context) {
        appCtx = c.applicationContext
    }

    /** 控えファイル（変化の見張りに使う） */
    fun snapshotFile(c: Context): File = File(c.cacheDir, SNAPSHOT_NAME)

    private fun idle() = State(false, "", 0, 0, "")

    /**
     * その同期先の状態。自分のプロセスで走っていればそれが正。止まっている場合は
     * 控えを読む：書いたプロセスが生きていて、その同期先が走っていると書かれて
     * いれば、そちらを返す（棚側パネルで進み具合が見えるようにするため）。
     */
    @Synchronized
    fun state(backend: String): State {
        val local = states[backend]
        if (local != null && local.running) return local
        return sharedState(backend) ?: local ?: idle()
    }

    /** 列に入った印（実行が始まる前から「待っている」ことを出すため） */
    @Synchronized
    fun noteQueued(backend: String) {
        val cur = states[backend]
        if (cur != null && cur.running) return
        states[backend] = State(true, "", 0, 0, "", queued = true)
        changed(false)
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
        changed(false)
    }

    /** 試し直しの開始：前の試行の件数を引き継がず、数え直す */
    @Synchronized
    fun restart(backend: String) {
        val cur = states[backend]
        if (cur == null || !cur.running) return
        states[backend] = State(true, "", 0, 0, "")
        changed(false)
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
        changed(false)
    }

    /** 1 件処理した（[name] はいま処理したファイル名。移した・飛ばしたを問わず、
     * そのファイルの判断が終わった時点で数える：総数は「判断の対象の件数」） */
    @Synchronized
    fun tick(backend: String, name: String) {
        val cur = states[backend] ?: return
        if (!cur.running) return
        states[backend] = State(true, cur.folder, cur.done + 1, cur.total, name)
        changed(false)
    }

    /** 同期全体の終了 */
    @Synchronized
    fun finish(backend: String) {
        states[backend] = idle()
        changed(true)
    }

    /**
     * いずれかの同期先が実行中か（列に入って開始を待っている状態を含む）。
     * 起動の門番（SyncGate）が主スレッドから呼ぶため、判定はこのプロセスの
     * 状態と控えファイルだけで行い、鍵（SyncLock 等）は一切待たない。
     * 自分のプロセスで走っていればそれが正。止まっている場合は [state] と
     * 同じ作法で控えを読む（棚プロセスから本体プロセスの実行中が見える）。
     */
    fun anyRunning(): Boolean {
        synchronized(this) { if (states.values.any { it.running }) return true }
        return sharedAnyRunning()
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

    // ---- 控えの読み書き ----

    /** 状態が変わったときの後始末（聞き手への通知＋控えの書き出し）。状態の変更側から呼ばれる */
    private fun changed(forceSnapshot: Boolean) {
        writeSnapshot(forceSnapshot)
        notifyListeners()
    }

    /**
     * いまの全状態を控えへ書き出す（仮ファイル＋rename で、読み手が書きかけを
     * 読まないようにする）。tick のたびに書くと書き込みが増えるため間引くが、
     * 終わり（force）の書き出しは常に行う（止まった状態が控えに残らないと、
     * 読み手が古い「実行中」を出し続けるため）。
     */
    private fun writeSnapshot(force: Boolean) {
        val ctx = appCtx ?: return
        val now = System.currentTimeMillis()
        if (!force && now - lastSnapshotAt < SNAPSHOT_MIN_INTERVAL_MS) return
        lastSnapshotAt = now
        val snapshot = synchronized(this) {
            val backends = JSONObject()
            for ((k, v) in states) {
                backends.put(k, JSONObject()
                    .put("r", v.running).put("f", v.folder)
                    .put("d", v.done).put("t", v.total)
                    .put("c", v.current).put("q", v.queued))
            }
            JSONObject().put("pid", Process.myPid()).put("at", now).put("states", backends).toString()
        }
        runCatching {
            val dir = ctx.cacheDir
            val tmp = File(dir, SNAPSHOT_NAME + ".tmp")
            tmp.writeText(snapshot)
            tmp.renameTo(File(dir, SNAPSHOT_NAME))
        }
    }

    /**
     * 控えから、その同期先の「実行中」の状態を読む。控えが無い・書いたプロセスが
     * 既に終わっている・その同期先が止まっている、のいずれかなら null。
     * 書いたプロセスの生存は /proc/<pid> で確かめる（プロセスが落ちたまま
     * 「実行中」の控えだけが残る場合に、実行中と出し続けないため）。
     */
    private fun sharedState(backend: String): State? {
        val ctx = appCtx ?: return null
        val f = File(ctx.cacheDir, SNAPSHOT_NAME)
        if (!f.exists()) return null
        val key = f.lastModified().toString() + ":" + f.length() + ":" + backend
        readCache?.let { (k, v) -> if (k == key) return v.takeIf { it.running } }
        val parsed = runCatching {
            val o = JSONObject(f.readText())
            val pid = o.optInt("pid", -1)
            if (pid <= 0 || pid == Process.myPid()) return@runCatching null
            if (!File("/proc", pid.toString()).exists()) return@runCatching null
            val s = o.optJSONObject("states")?.optJSONObject(backend) ?: return@runCatching null
            if (!s.optBoolean("r")) return@runCatching null
            State(true, s.optString("f"), s.optInt("d"), s.optInt("t"), s.optString("c"), s.optBoolean("q"))
        }.getOrNull()
        readCache = if (parsed != null) key to parsed else null
        return parsed
    }

    /** [anyRunning] 用の控えの控え（ファイルの印が同じなら読み直さない） */
    private var anyReadCache: Pair<String, Boolean>? = null

    /**
     * 控えから「いずれかの同期先が実行中か」を読む。控えが無い・書いたプロセスが
     * 既に終わっている・全ての同期先が止まっている、のいずれかなら false。
     * 判定の作法は [sharedState] と同じ（書いたプロセスの生存を /proc で確かめる）。
     */
    private fun sharedAnyRunning(): Boolean {
        val ctx = appCtx ?: return false
        val f = File(ctx.cacheDir, SNAPSHOT_NAME)
        if (!f.exists()) return false
        val key = f.lastModified().toString() + ":" + f.length()
        anyReadCache?.let { (k, v) -> if (k == key) return v }
        val result = runCatching {
            val o = JSONObject(f.readText())
            val pid = o.optInt("pid", -1)
            if (pid <= 0 || pid == Process.myPid()) return@runCatching false
            if (!File("/proc", pid.toString()).exists()) return@runCatching false
            val statesObj = o.optJSONObject("states") ?: return@runCatching false
            val keys = statesObj.keys()
            var any = false
            while (keys.hasNext()) {
                if (statesObj.optJSONObject(keys.next())?.optBoolean("r") == true) { any = true; break }
            }
            any
        }.getOrDefault(false)
        anyReadCache = key to result
        return result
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
