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
        SignalInfo("cart_arrangement_set", String::class.java),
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
        resendArrangement()
        val json = lastJson ?: return
        // Godot がまだ動き出していないときは送れない（動き出したら onGodotMainLoopStarted でもう一度送る）
        runCatching { runOnRenderThread { runCatching { emitSignal("games_set", json) } } }
    }

    /** カートリッジの並び方（共通設定 cartArrangement。"normal" = 中央も真正面、"angled" = 斜め。既定は "angled"） */
    private var cartArrangement: String = "angled"

    /**
     * 並び方を棚へ渡す。Godot 側（menu_bridge.gd）の受け口に合わせ、2 つの形で送る：
     *   専用シグナル "cart_arrangement_set"（値は "normal" / "angled" の文字列そのまま）
     *   既存の "command" シグナルで "cartArrangement:normal" / "cartArrangement:angled"
     * 一覧と一緒に送り直す（resend）ので、Godot 側の準備ができる前でも、できたときに届く
     */
    fun setCartArrangement(value: String) {
        cartArrangement = if (value == "normal") "normal" else "angled"
        resendArrangement()
    }

    private fun resendArrangement() {
        val v = cartArrangement
        runCatching { runOnRenderThread {
            runCatching { emitSignal("cart_arrangement_set", v) }
            runCatching { emitSignal("command", "cartArrangement:$v") }
        } }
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
            // 棚からの順序は、渡した一覧ぜんぶの並べ替え（過不足なし）が前提。
            // 範囲外や重複の oid が混ざった中途半端な順序をそのまま保存すると、
            // 欠けたゲームの分だけ順序が壊れるので、そろっていない通知は丸ごと捨てる
            if (arr.length() != games.size) return@runCatching
            val seen = BooleanArray(games.size)
            for (i in 0 until arr.length()) {
                val oid = arr.optInt(i, -1)
                val g = games.getOrNull(oid) ?: return@runCatching
                if (seen[oid]) return@runCatching
                seen[oid] = true
                ids += g.id
            }
            val f = obj.optInt("focus", -1)
            if (f >= 0) focus = games.getOrNull(f)?.id
        }
        if (ids.isNotEmpty() && ids.size == games.size) listener?.onOrderChanged(ids, focus)
    }
}
