package com.mgba.emulator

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

    /** Receives menu events (play / long-press / filter / settings). */
    var listener: CartMenuListener? = null
        set(value) {
            field = value
            plugin?.listener = value
        }

    private var plugin: CartMenuPlugin? = null
    private var pendingGames: List<CartMenuGame>? = null

    override fun getHostPlugins(godot: Godot): MutableSet<GodotPlugin> {
        val p = CartMenuPlugin(godot)
        p.listener = listener
        plugin = p
        pendingGames?.let {
            p.setGames(it)
            pendingGames = null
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

    companion object {
        fun newInstance(listener: CartMenuListener): CartMenuFragment =
            CartMenuFragment().also { it.listener = listener }
    }
}
