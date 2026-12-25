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
        SignalInfo("start_set", String::class.java, String::class.java),
        // 第3引数は javaObjectType（ラッパー型）で宣言する。Float::class.java は原始型クラス
        // （float）を返し、Godot 側の検証（Class.isInstance）が常時失敗して
        // 「Invalid type for argument #2. Should be of type float」で通知が届かなかった
        SignalInfo("display_set", Integer::class.java, Integer::class.java, Float::class.javaObjectType),
        SignalInfo("tabs_set", String::class.java),
        SignalInfo("top_layout_set", String::class.java),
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
        resendDisplay()
        resendTabs()
        resendTopLayout()
        resendArrangement()
        val json = lastJson
        // Godot がまだ動き出していないときは送れない（動き出したら onGodotMainLoopStarted でもう一度送る）
        if (json != null) runCatching { runOnRenderThread { runCatching { emitSignal("games_set", json) } } }
        resendStart()
    }

    /**
     * 画面の実寸と密度を棚へ渡す（正方形に近い端末での表示調整の判定用）。
     * 値は activity の displayMetrics（アプリの窓そのもの）から毎回読み直す。
     * Godot 側の DisplayServer の DPI は環境でぶれるため、判定の正本はこちらにする。
     */
    private fun resendDisplay() {
        val m = runCatching { activity?.resources?.displayMetrics }.getOrNull() ?: return
        val w = m.widthPixels
        val h = m.heightPixels
        val d = m.density
        if (w <= 0 || h <= 0 || d <= 0f) return
        runCatching { runOnRenderThread { runCatching { emitSignal("display_set", w, h, d) } } }
    }

    /**
     * タブの構成（コレクションが 1 つ以上あるときはコレクションモードになり、棚のタブは
     * コレクション名だけになる）。JSON の形は CartMenuActivity.intent が作る：
     * {"mode":"collections","tabs":[{"id":"col:<id>","name":"..."}]} または
     * {"mode":"standard","tabs":[]}。一覧より先に送る（棚が一覧を受けた時点で、
     * どのタブで絞るかが決まっているようにするため）
     */
    private var lastTabsJson: String? = null

    fun setTabs(json: String) {
        lastTabsJson = json
        resendTabs()
    }

    private fun resendTabs() {
        val json = lastTabsJson ?: return
        runCatching { runOnRenderThread { runCatching { emitSignal("tabs_set", json) } } }
    }

    /**
     * 上の帯の配置（シンプル側のツールバーを実測したピクセル値。JSON）。
     * CartMenuActivity が TopBarGeometry で測って渡す。一覧より先に送る
     * （棚が組み上がる時点で帯の置き方が決まっているようにするため）
     */
    private var lastTopJson: String? = null

    fun setTopLayout(json: String) {
        lastTopJson = json
        resendTopLayout()
    }

    private fun resendTopLayout() {
        val json = lastTopJson ?: return
        runCatching { runOnRenderThread { runCatching { emitSignal("top_layout_set", json) } } }
    }

    /** 開くときの絞り込みと真ん中のゲーム（戻ってきたときの復元用。"all" / "" のときは送らない） */
    private var startFilter: String? = null
    private var startGame: String = ""

    fun setStart(filter: String, gameId: String) {
        startFilter = filter
        startGame = gameId
        resendStart()
    }

    private fun resendStart() {
        val f = startFilter ?: return
        val g = startGame
        runCatching { runOnRenderThread { runCatching { emitSignal("start_set", f, g) } } }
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
                // "id"（ROM のファイル名）も送る。棚側の復元（_select_start_game）が
                // 一覧の各要素の "id" と照合するのに使うが、ここで落としていたため
                // 照合が必ず外れ、復元のたびに先頭へ吸着していた
                put("id", g.id)
                put("name", g.name)
                put("platform", g.platform)
                put("color_id", g.colorId)
                put("color_argb", g.colorArgb)
                put("label_path", g.labelPath ?: "")
                put("label_ver", g.labelVer)
                put("fav", g.fav)
                put("cols", JSONArray(g.cols))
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

    /**
     * Called from GDScript (menu_bridge.gd) whenever the centered cartridge
     * changes (menu_bridge.sync_current). index is a position in the full
     * list passed to setGames(); -1 means the shelf has no centered
     * cartridge (empty list or filter), which clears the focus.
     */
    @UsedByGodot
    fun onCartFocused(index: Int) {
        if (index < 0) {
            listener?.onCartFocused(null)
            return
        }
        games.getOrNull(index)?.let { listener?.onCartFocused(it) }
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

    /** Called from GDScript (menu_bridge.gd) when the search button is tapped. */
    @UsedByGodot
    fun onSearchRequested() {
        listener?.onCartSearchRequested()
    }
}
