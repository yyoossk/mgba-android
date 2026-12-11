package com.mgba.emulator

import org.godotengine.godot.Godot
import org.godotengine.godot.plugin.GodotPlugin
import org.godotengine.godot.plugin.SignalInfo
import org.godotengine.godot.plugin.UsedByGodot
import org.json.JSONArray
import org.json.JSONObject

/**
 * Godot Android plugin that connects the Kotlin side with the
 * menu_bridge.gd node inside the Godot project.
 *
 * Direction app -> Godot: setGames() emits this plugin's "games_set"
 * signal with a JSON string; menu_bridge.gd connects to that signal,
 * parses the JSON and rebuilds the shelf from the list alone.
 *
 * Direction Godot -> app: menu_bridge.gd calls the @UsedByGodot
 * methods below on the plugin singleton (Engine.get_singleton).
 * Indices are positions in the full list passed to setGames(), so
 * they are resolved against the stored copy here.
 *
 * The plugin instance is created by CartMenuFragment (it overrides
 * GodotHost.getHostPlugins). No existing app file is edited by this
 * package; see 説明.md section 1.
 */
class CartMenuPlugin(godot: Godot) : GodotPlugin(godot) {

    override fun getPluginName(): String = "CartMenuPlugin"

    override fun getPluginSignals(): Set<SignalInfo> = setOf(
        SignalInfo("games_set", String::class.java),
        SignalInfo("command", String::class.java),
    )

    /** コントローラーの操作を棚へ知らせる（left / right / choose / menu / tab_prev / tab_next / settings） */
    fun command(cmd: String) {
        runCatching { runOnRenderThread { runCatching { emitSignal("command", cmd) } } }
    }

    /** Set by CartMenuFragment to receive menu events. */
    var listener: CartMenuListener? = null

    /** The last game list passed with setGames(), kept so signal indices can be resolved. */
    private var games: List<CartMenuGame> = emptyList()

    /**
     * Hand the game list to the Godot side. Emits the "games_set"
     * plugin signal with a JSON array; each element is an object with
     * the keys "name", "platform", "color_id", "label_path"
     * (label_path is "" when null). Safe to call before the Godot
     * scene is up only via CartMenuFragment, which queues the list
     * until this plugin exists.
     */
    /** 最後に渡した一覧（JSON）。Godot の準備ができてから、もう一度送るのに使う */
    private var lastJson: String? = null

    /**
     * Godot の画面ができあがったら、一覧をもう一度送る
     * （プラグインを作った直後に送った分は、GDScript がまだつながっていないので届かない）
     */
    override fun onGodotMainLoopStarted() {
        super.onGodotMainLoopStarted()
        // 一覧の画面に「3D の棚は動いた」と知らせる（別のプロセスなのでファイルで）
        runCatching { activity?.let { java.io.File(it.filesDir, "cart3d_started").writeText(System.currentTimeMillis().toString()) } }
        resend()
        // 念のため、少しあとにもう一度（シーンの _ready がまだのときのため）
        android.os.Handler(android.os.Looper.getMainLooper()).postDelayed({ resend() }, 600)
    }

    private fun resend() {
        val json = lastJson ?: return
        // Godot がまだ動き出していないときは送れない（動き出したら onGodotMainLoopStarted でもう一度送る）
        runCatching { runOnRenderThread { runCatching { emitSignal("games_set", json) } } }
    }

    fun setGames(games: List<CartMenuGame>) {
        this.games = games
        val arr = JSONArray()
        for (g in games) {
            arr.put(JSONObject().apply {
                put("name", g.name)
                put("platform", g.platform)
                put("color_id", g.colorId)
                put("label_path", g.labelPath ?: "")
                put("fav", g.fav)
            })
        }
        lastJson = arr.toString()
        resend()
    }

    /** Called from GDScript (menu_bridge.gd) when the centered cartridge is chosen. */
    @UsedByGodot
    fun onCartChosen(index: Int) {
        games.getOrNull(index)?.let { listener?.onCartChosen(it) }
    }

    /** Called from GDScript (menu_bridge.gd) on long-press of the centered cartridge. */
    @UsedByGodot
    fun onCartLongPressed(index: Int) {
        games.getOrNull(index)?.let { listener?.onCartLongPressed(it) }
    }

    /** Called from GDScript (menu_bridge.gd) when the filter tab changes. */
    @UsedByGodot
    fun onFilterChanged(filterId: String) {
        listener?.onFilterChanged(filterId)
    }

    /** Called from GDScript (menu_bridge.gd) when the gear button is tapped. */
    @UsedByGodot
    fun onSettingsRequested() {
        listener?.onSettingsRequested()
    }

    /**
     * Called from GDScript (menu_bridge.gd) after a drag reorder on the shelf.
     * payload is a JSON object {"order": [oid, ...], "focus": oid} where oid is a
     * position in the list passed to setGames(); resolved to ROM ids here.
     */
    @UsedByGodot
    fun onOrderChanged(payload: String) {
        val ids = ArrayList<String>()
        var focus: String? = null
        runCatching {
            val obj = JSONObject(payload)
            val arr = obj.optJSONArray("order") ?: return@runCatching
            for (i in 0 until arr.length()) {
                games.getOrNull(arr.optInt(i, -1))?.let { ids += it.id }
            }
            val f = obj.optInt("focus", -1)
            if (f >= 0) focus = games.getOrNull(f)?.id
        }
        if (ids.isNotEmpty()) listener?.onOrderChanged(ids, focus)
    }
}
