package com.mgba.emulator

import android.os.Bundle
import android.os.Process
import org.godotengine.godot.Godot
import org.godotengine.godot.GodotFragment
import org.godotengine.godot.plugin.GodotPlugin

/**
 * Hosts the Godot 3D cartridge menu inside the app.
 *
 * New file for the cart3d-menu handoff package. It is a GodotFragment
 * subclass that supplies CartMenuPlugin through GodotHost's
 * getHostPlugins(); the integrator adds this fragment to an activity
 * or a container view in the app. No existing app file is modified by
 * this package (the hosting change is described in 説明.md section 1).
 *
 * The Godot project (godot/ in this package) must be exported to
 * cart3d_menu.pck and placed where the Godot library can find it;
 * see 説明.md sections 1 and 7.
 */
class CartMenuFragment : GodotFragment() {

    /**
     * エンジン初期化の番人（GodotLib.setup の唯一の通り道）。
     *
     * GodotFragment.onCreate の中で performEngineInitialization → GodotLib.setup が走る。
     * Godot は 1 プロセスで 1 回しか初期化できず、終了したエンジンへ 2 回目の setup を
     * かけると、破棄済みの mutex を掴んでプロセスごと落下する（v1.0.18 の実機クラッシュ：
     * FORTIFY: pthread_mutex_lock called on a destroyed mutex）。
     * そのため super.onCreate() を呼ぶ前にプロセス内の印を見て、既に初期化が始まっていたら
     * super を呼ばずにプロセスを終える。Activity 側の番人や FragmentManager の復元など、
     * どの順序でこのフラグメントが作られても、setup の直前で必ず止まる。
     * プロセスが終われば、システムが新しいプロセスで画面を起動し直す。
     */
    override fun onCreate(savedInstanceState: Bundle?) {
        if (engineSetupStarted) {
            Process.killProcess(Process.myPid())
            return
        }
        engineSetupStarted = true
        super.onCreate(savedInstanceState)
    }

    /** Receives menu events (play / long-press / filter / settings). */
    var listener: CartMenuListener? = null
        set(value) {
            field = value
            plugin?.listener = value
        }

    private var plugin: CartMenuPlugin? = null
    private var pendingGames: List<CartMenuGame>? = null
    private var pendingArrangement: String? = null
    private var pendingStart: Pair<String, String>? = null
    private var pendingTabs: String? = null
    private var pendingTop: String? = null

    /** Godot の画面ができると下の帯が出直すことがあるので、画面が前に来るたび・できた直後に隠し直す */
    override fun onResume() {
        super.onResume()
        activity?.let { SystemBars.hide(it) }
    }

    override fun onViewCreated(view: android.view.View, savedInstanceState: android.os.Bundle?) {
        super.onViewCreated(view, savedInstanceState)
        view.post { activity?.let { SystemBars.hide(it) } }
    }

    override fun getHostPlugins(godot: Godot): MutableSet<GodotPlugin> {
        val p = CartMenuPlugin(godot)
        p.listener = listener
        plugin = p
        pendingGames?.let {
            p.setGames(it)
            pendingGames = null
        }
        pendingArrangement?.let {
            p.setCartArrangement(it)
            pendingArrangement = null
        }
        pendingStart?.let {
            p.setStart(it.first, it.second)
            pendingStart = null
        }
        pendingTabs?.let {
            p.setTabs(it)
            pendingTabs = null
        }
        pendingTop?.let {
            p.setTopLayout(it)
            pendingTop = null
        }
        return mutableSetOf(p)
    }

    /** 書き出した Godot の画面（app/src/main/assets/cart3d_menu.pck）を読む */
    override fun getCommandLine(): MutableList<String> = mutableListOf("--main-pack", "res://cart3d_menu.pck")

    /** コントローラーの操作を棚へ知らせる */
    fun command(cmd: String) {
        plugin?.command(cmd)
    }

    /** Pass the game list to the menu. Safe to call before the Godot side is ready. */
    fun setGames(games: List<CartMenuGame>) {
        val p = plugin
        if (p != null) {
            p.setGames(games)
        } else {
            pendingGames = games
        }
    }

    /** カートリッジの並び方（"normal" / "angled"）を棚へ渡す。プラグインができる前なら覚えておく */
    fun setCartArrangement(value: String) {
        val p = plugin
        if (p != null) {
            p.setCartArrangement(value)
        } else {
            pendingArrangement = value
        }
    }

    /** タブの構成（コレクションモードのときはコレクション名の並び）を棚へ渡す。プラグインができる前なら覚えておく */
    fun setTabs(json: String) {
        val p = plugin
        if (p != null) {
            p.setTabs(json)
        } else {
            pendingTabs = json
        }
    }

    /** 上の帯の配置（JSON）を棚へ渡す。プラグインができる前なら覚えておく */
    fun setTopLayout(json: String) {
        val p = plugin
        if (p != null) {
            p.setTopLayout(json)
        } else {
            pendingTop = json
        }
    }

    /** 開くときの絞り込みと真ん中のゲーム（戻ってきたときの復元用）を棚へ渡す。プラグインができる前なら覚えておく */
    fun setStart(filter: String, gameId: String) {
        val p = plugin
        if (p != null) {
            p.setStart(filter, gameId)
        } else {
            pendingStart = filter to gameId
        }
    }

    companion object {
        /**
         * このプロセスで Godot エンジンの初期化を始めた印（プロセスの中だけの状態で、
         * プロセスが終われば消える）。立てるのは CartMenuFragment.onCreate の番人だけ。
         * CartMenuActivity の入口の番人もこの印を読む（読むだけ）。
         */
        @Volatile var engineSetupStarted = false
            private set
    }
}
