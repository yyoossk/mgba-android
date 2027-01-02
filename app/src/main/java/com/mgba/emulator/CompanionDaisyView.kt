package com.mgba.emulator

import android.content.Context
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Handler
import android.os.Looper
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.Button
import android.widget.HorizontalScrollView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import org.json.JSONObject
import java.util.Locale
import java.util.concurrent.Executors

/**
 * PokeDaisy 型コンパニオンの表示。
 * タブ（PARTY / BATTLE / MAP / GUIDE / DEX / BAG / BOXES / CARD）をゲーム風の
 * 明るい画面で出す。バトルが始まると BATTLE タブへ自動で切り替わる（原本と同じ）。
 * 読み取りは定期スナップショット（読み取り専用 JNI）。
 * 書き込み操作（BATTLE のターンボタン、BOXES の出し入れ、BAG の使う/持たせる、
 * そらをとぶ）は、利用者がボタンを押したときだけ、専用スレッドで
 * ネイティブのアクション範囲（companionDaisyActionBegin/End）に入って行う。
 *
 * Based on PokeDaisy by Lidor Itzhari - https://github.com/lidor30/pokedaisy
 */
class CompanionDaisyView(context: Context) : LinearLayout(context) {

    private var daisy: CompanionDaisy? = null
    private var tab: String = "party"
    private var manualTab = false
    private var wasInBattle = false
    private var boxIndex = 0

    // ---- 書き込み操作（利用者のタップ時のみ） ----
    private val actionExecutor = Executors.newSingleThreadExecutor { r ->
        Thread(r, "daisy-actions").apply { isDaemon = true }
    }
    @Volatile private var actionBusy = false
    /** shutdown() 済みか（閉じた executor へ渡さないための門番） */
    @Volatile private var stopped = false
    /** そらをとぶの2段目の予約（停止時に取り消すため控えを持つ） */
    private var pendingFlyFinish: Runnable? = null
    private var pendingGbFlyFinish: Runnable? = null
    private var statusText: String? = null
    private val uiHandler = Handler(Looper.getMainLooper())
    private val calls = DaisyCalls()

    /** アクション候補（原本の候補順）。ゲームごとに1回だけ導出する。 */
    private var actionFns: List<DaisyFieldFns> = emptyList()
    private var actionFnsFor: JSONObject? = null
    /** フィールド操作の対応（コード照合済み）。null は未計算、計算済みで非対応なら空。 */
    private var fieldSupport: DaisyFieldSupport? = null
    private var fieldSupportDone = false
    private var supportComputing = false

    /** バッグの対象選択の途中状態 */
    private data class PendingUse(val itemId: Int, val give: Boolean, val monSlot: Int = -1)
    private var pendingUse: PendingUse? = null
    private var pendingTargets: List<DaisyPartyTarget> = emptyList()

    /** ボックス：預ける手持ちの選択（-1 = 未選択） */
    private var pendingPartySlot = -1

    /** そらをとぶの行き先（計算済みキャッシュ）と、その計算時点の材料の指紋 */
    private var flyCache: DaisyFlyTargets? = null
    private var gbFlyCache: DaisyFlyTargets? = null
    private var flyCacheKey: String? = null
    private var gbFlyCacheKey: String? = null
    private var flyComputing = false

    /** バトル入力コントローラとそのティッカー */
    private var battleController: DaisyBattleController? = null
    @Volatile private var battleTickerOn = false
    private var lastBattleSnap: DaisySnapshot? = null
    /** snapshot() の連続失敗回数と、失敗し続けて再試行を止めた印。
     * 従来は例外を握り潰すだけで、約1秒ごとの再試行が無期限に続き、
     * 画面が古い表示のまま固まっても何も示されなかった */
    private var snapshotFailStreak = 0
    private var snapshotBroken = false

    /** GUIDE で開いた項目（タイトル） */
    private val revealed = mutableSetOf<String>()

    /** 実際に画面へ付いている器（タブ行と中身） */
    private val contentBox = LinearLayout(context).apply { orientation = VERTICAL }
    private val tabRowBox = LinearLayout(context).apply { orientation = HORIZONTAL }
    /**
     * 組み立ての書き込み先。通常は実物の器そのものだが、refresh の組み立て中だけ
     * 別の器へ差し替える。組み立て途中で例外が出ても、表示済みの中身とタブは
     * そのまま残り、次の refresh で組み立て直せる（差し替えは成功時にだけ行う）
     */
    private var content: LinearLayout = contentBox
    private var tabRow: LinearLayout = tabRowBox

    private val ja: Boolean get() = Locale.getDefault().language == "ja"

    init {
        orientation = VERTICAL
        setBackgroundColor(0xFFF6F1E7.toInt())
        val tabScroll = HorizontalScrollView(context).apply {
            isHorizontalScrollBarEnabled = false
            addView(tabRowBox)
        }
        addView(tabScroll, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))
        val scroll = ScrollView(context).apply { addView(contentBox) }
        addView(scroll, LayoutParams(LayoutParams.MATCH_PARENT, 0, 1f))
    }

    fun setDaisy(d: CompanionDaisy?) {
        stopBattleTicker()
        daisy = d
        snapshotFailStreak = 0
        snapshotBroken = false
        tab = firstAvailableTab()
        manualTab = false
        boxIndex = 0
        actionFns = emptyList()
        actionFnsFor = null
        fieldSupport = null
        fieldSupportDone = false
        pendingUse = null
        pendingTargets = emptyList()
        pendingPartySlot = -1
        flyCache = null
        gbFlyCache = null
        flyCacheKey = null
        gbFlyCacheKey = null
        revealed.clear()
        statusText = null
        refresh()
    }

    override fun onDetachedFromWindow() {
        stopBattleTicker()
        super.onDetachedFromWindow()
    }

    /** この View を破棄するときに呼ぶ（画面側が使い終わったとき）。裏の実行スレッドも止める */
    fun shutdown() {
        stopped = true
        // 対象も手放す（残っていると、予約済みの完了通知から refresh が
        // 切り離された旧い View を1回動かしてしまう）
        daisy = null
        // そらをとぶの2段目の予約は取り消す（閉じた executor へ execute すると
        // RejectedExecutionException がメインスレッドへ投げられて落ちるため）
        pendingFlyFinish?.let { uiHandler.removeCallbacks(it) }
        pendingFlyFinish = null
        pendingGbFlyFinish?.let { uiHandler.removeCallbacks(it) }
        pendingGbFlyFinish = null
        stopBattleTicker()
        runCatching { actionExecutor.shutdownNow() }
    }

    /** 専用スレッドへ渡す。停止済み・受け付け終了のときは false を返し、例外は投げない */
    private fun submitAction(task: () -> Unit): Boolean {
        if (stopped) return false
        return runCatching { actionExecutor.execute { task() } }.isSuccess
    }

    // ---- アクション実行の土台 ----

    /**
     * 書き込み操作の実行口。ボタンのタップハンドラからのみ呼ぶ。
     * 専用スレッドでネイティブのアクション範囲に入り、[block] を実行して、
     * 終わったら範囲を抜けて表示を更新する。範囲の外では書き込み口は塞がっている。
     */
    private fun runAction(block: (DaisyCalls) -> String?) {
        if (actionBusy) return
        actionBusy = true
        val accepted = submitAction {
            var msg: String? = null
            NativeLib.companionDaisyActionBegin()
            try {
                msg = runCatching { block(calls) }.getOrElse { null }
            } finally {
                NativeLib.companionDaisyActionEnd()
            }
            uiHandler.post {
                actionBusy = false
                if (msg != null) statusText = msg
                refresh()
            }
        }
        // 停止済みなどで渡せなかったときは、実行中扱いのまま残さない
        if (!accepted) actionBusy = false
    }

    /** アクション候補（原本の候補順そのまま）。 */
    private fun fnsList(): List<DaisyFieldFns> {
        val actions = daisy?.actionsForView()
        if (actions !== actionFnsFor) {
            actionFnsFor = actions
            actionFns = daisyActionCandidates(actions)
        }
        return actionFns
    }

    private fun inBattleNow(): Boolean = lastBattleSnap?.inBattle == true

    /**
     * フィールド操作の対応を（未計算なら）アクション範囲で計算してキャッシュする。
     * 計算は読み取りとコード照合のみで、書き込みはしない。
     */
    private fun ensureFieldSupport() {
        if (fieldSupportDone || supportComputing || actionBusy) return
        val fns = fnsList()
        if (fns.isEmpty()) {
            fieldSupportDone = true
            return
        }
        supportComputing = true
        actionBusy = true
        val accepted = submitAction {
            var support: DaisyFieldSupport? = null
            NativeLib.companionDaisyActionBegin()
            try {
                // 対応計算中の想定外の例外でも印戻しの投稿が必ず走るよう、runAction と
                // 同じ作法で本体を受ける（例外時は support は null のまま＝未対応扱い）
                runCatching {
                    for (cand in fns) {
                        support = daisyFieldItemSupport(cand, calls::read)
                        if (support != null) break
                    }
                }
            } finally {
                NativeLib.companionDaisyActionEnd()
            }
            uiHandler.post {
                actionBusy = false
                supportComputing = false
                fieldSupport = support
                fieldSupportDone = true
                refresh()
            }
        }
        if (!accepted) {
            actionBusy = false
            supportComputing = false
        }
    }

    private fun actionButton(label: String, onClick: () -> Unit): Button =
        Button(context).apply {
            text = label
            isAllCaps = false
            textSize = 13f
            setPadding(px(10), px(4), px(10), px(4))
            background = GradientDrawable().apply {
                cornerRadius = px(10).toFloat()
                setColor(0xFFDCE8F5.toInt())
                setStroke(px(1), 0xFF3B6EA5.toInt())
            }
            setOnClickListener { onClick() }
        }

    private fun resultText(r: DaisyItemUseResult): String = when (r) {
        DaisyItemUseResult.USED -> if (ja) "使いました" else "Used it."
        DaisyItemUseResult.STILL_ACTIVE -> if (ja) "まだ効果が続いています" else "Still in effect."
        DaisyItemUseResult.NOT_NOW -> if (ja) "今は使えません" else "Can't use that now."
        DaisyItemUseResult.NONE_LEFT -> if (ja) "持っていません" else "None left."
        DaisyItemUseResult.IN_BATTLE -> if (ja) "戦闘中は使えません" else "Can't use that in battle."
        DaisyItemUseResult.NO_EFFECT -> if (ja) "効果がありません" else "It had no effect."
        DaisyItemUseResult.GIVEN -> if (ja) "持たせました" else "Gave it."
        DaisyItemUseResult.BAG_FULL -> if (ja) "バッグがいっぱいです" else "The bag is full."
        DaisyItemUseResult.PARTY_CHANGED -> if (ja) "手持ちが変わっていました" else "The party changed."
        DaisyItemUseResult.FAILED -> if (ja) "使えませんでした" else "It didn't work."
    }

    private fun boxResultText(r: DaisyBoxSwapResult): String = when (r) {
        DaisyBoxSwapResult.SWAPPED -> if (ja) "移動しました" else "Done."
        DaisyBoxSwapResult.NOT_NOW -> if (ja) "今は操作できません" else "Can't do that now."
        DaisyBoxSwapResult.IN_BATTLE -> if (ja) "戦闘中は操作できません" else "Can't do that in battle."
        DaisyBoxSwapResult.CHANGED -> if (ja) "内容が変わっていました" else "It changed."
        DaisyBoxSwapResult.HOLDS_MAIL -> if (ja) "メールを持っています" else "It holds mail."
        DaisyBoxSwapResult.LAST_MON -> if (ja) "最後の1匹は預けられません" else "It's your last Pokémon."
        DaisyBoxSwapResult.PARTY_FULL -> if (ja) "手持ちがいっぱいです" else "Your party is full."
        DaisyBoxSwapResult.BOX_FULL -> if (ja) "ボックスがいっぱいです" else "The box is full."
        DaisyBoxSwapResult.FAILED -> if (ja) "操作できませんでした" else "It didn't work."
    }

    private fun flyResultText(r: DaisyFlyResult): String = when (r) {
        DaisyFlyResult.OK -> if (ja) "そらをとぶ！" else "Fly!"
        DaisyFlyResult.NOT_NOW -> if (ja) "今は飛べません" else "Can't fly now."
        DaisyFlyResult.NO_BADGE -> if (ja) "バッジがありません" else "No badge for Fly."
        DaisyFlyResult.IN_BATTLE -> if (ja) "戦闘中は飛べません" else "Can't fly in battle."
        DaisyFlyResult.CANT_FLY_HERE -> if (ja) "ここでは飛べません" else "Can't fly here."
        DaisyFlyResult.PARTNER -> if (ja) "相棒が一緒では飛べません" else "Can't fly with a partner."
        DaisyFlyResult.NO_FLYER -> if (ja) "そらをとぶを覚えたポケモンがいません" else "No Pokémon knows Fly."
        DaisyFlyResult.NO_ROUTE -> if (ja) "行き先がありません" else "Nowhere to fly to."
        DaisyFlyResult.FAILED -> if (ja) "飛べませんでした" else "It didn't work."
    }

    private fun availableTabs(): List<String> {
        val d = daisy ?: return emptyList()
        val out = mutableListOf<String>()
        if (d.hasScreen("party")) out += "party"
        if (d.hasScreen("battle")) out += "battle"
        if (d.hasScreen("map")) out += "map"
        if (d.hasScreen("guide")) out += "guide"
        if (d.hasScreen("dex")) out += "dex"
        if (d.hasScreen("bag")) out += "bag"
        if (d.hasScreen("boxes")) out += "boxes"
        if (d.hasScreen("card")) out += "card"
        return out
    }

    private fun firstAvailableTab(): String = availableTabs().firstOrNull() ?: "party"

    private fun tabLabel(t: String): String = when (t) {
        "party" -> context.getString(R.string.daisy_tab_party)
        "battle" -> context.getString(R.string.daisy_tab_battle)
        "map" -> context.getString(R.string.daisy_tab_map)
        "guide" -> context.getString(R.string.daisy_tab_guide)
        "dex" -> context.getString(R.string.daisy_tab_dex)
        "bag" -> context.getString(R.string.daisy_tab_bag)
        "boxes" -> context.getString(R.string.daisy_tab_boxes)
        "card" -> context.getString(R.string.daisy_tab_card)
        else -> t
    }

    /** 定期処理から呼ばれる。再読み取りして表示を作り直す */
    fun refresh() {
        // 破棄済み（shutdown 後）は何もしない：予約済みの完了通知が、切り離された
        // 旧い View の refresh を裏で走らせることがあったため
        if (stopped) return
        val d = daisy ?: return
        // snapshot() が失敗し続けて止めた後は、View が作り直されるまで再試行しない
        // （無期限の再試行で、失敗自体も見えないまま固まるのを防ぐ）
        if (snapshotBroken) return
        // 読み取り自体が失敗した回は、表示済みの中身をそのまま残す
        // （例外を呼び出し側へ投げず、次の refresh で再試行する）。
        // ただし失敗が続く場合は数え、本体側の作法と同じ上限（5回）で
        // 記録と知らせを出して、それ以上は再試行しない
        val snap = runCatching { d.snapshot() }.getOrElse { e ->
            if (++snapshotFailStreak >= 5) {
                snapshotBroken = true
                val why = e.message?.takeIf { it.isNotEmpty() } ?: e.javaClass.simpleName
                runCatching { CrashLog.write(context, "companion", "daisy snapshot stopped: reason=$why") }
                Toast.makeText(context, R.string.panel_companion_unavailable, Toast.LENGTH_LONG).show()
            }
            return
        }
        snapshotFailStreak = 0
        lastBattleSnap = snap
        val ready = runCatching {
            // バトル開始で BATTLE へ自動切り替え（手動で選んだタブは戦闘中は維持する）
            if (snap.inBattle && !wasInBattle && !manualTab && availableTabs().contains("battle")) {
                tab = "battle"
            }
            if (!snap.inBattle && wasInBattle) manualTab = false
            wasInBattle = snap.inBattle
            if (!availableTabs().contains(tab)) tab = firstAvailableTab()
            // バトルのティッカーは BATTLE タブ表示中かつ戦闘中だけ回す
            if (tab == "battle" && snap.inBattle) startBattleTicker() else stopBattleTicker()
        }.isSuccess
        // 判定の途中で例外が出た回も、表示済みの中身には触らず次の refresh に任せる
        if (!ready) return
        buildTabs()
        buildContent(snap)
    }

    /**
     * 中身の組み立て。別の器で組み立て切ってから実物の器へ差し替えるため、
     * 途中で例外が出ても表示済みの中身は空にならず、そのまま残る。
     * 失敗した回は次の refresh（約1秒間隔）で組み立て直される
     */
    private fun buildContent(snap: DaisySnapshot) {
        val staging = LinearLayout(context).apply { orientation = VERTICAL }
        content = staging
        val built = runCatching {
            statusText?.let { content.addView(text(it, 13f, bold = true, color = 0xFF3060A0.toInt())) }
            when (tab) {
                "party" -> buildParty(snap)
                "battle" -> buildBattle(snap)
                "map" -> buildMap(snap)
                "guide" -> buildGuide(snap)
                "dex" -> buildDex(snap)
                "bag" -> buildBag(snap)
                "boxes" -> buildBoxes(snap)
                "card" -> buildCard(snap)
            }
        }.isSuccess
        content = contentBox
        if (!built) return
        moveChildren(staging, contentBox)
    }

    /** 組み立て済みの器の中身を、実物の器へ移し替える（移した側は空になる） */
    private fun moveChildren(from: LinearLayout, to: LinearLayout) {
        to.removeAllViews()
        while (from.childCount > 0) {
            val child = from.getChildAt(0)
            from.removeViewAt(0)
            to.addView(child)
        }
    }

    private fun buildTabs() {
        // タブも中身と同じく、別の器で組み立ててから差し替える
        // （途中で例外が出ても表示済みのタブは残る）
        val staging = LinearLayout(context).apply { orientation = HORIZONTAL }
        tabRow = staging
        val built = runCatching {
            buildTabsInto()
        }.isSuccess
        tabRow = tabRowBox
        if (!built) return
        moveChildren(staging, tabRowBox)
    }

    private fun buildTabsInto() {
        for (t in availableTabs()) {
            val b = Button(context).apply {
                text = tabLabel(t)
                isAllCaps = false
                textSize = 13f
                setPadding(px(10), px(4), px(10), px(4))
                val selected = t == tab
                setTextColor(if (selected) Color.WHITE else 0xFF333333.toInt())
                background = GradientDrawable().apply {
                    cornerRadius = px(10).toFloat()
                    setColor(if (selected) 0xFF3B6EA5.toInt() else 0xFFE8E0CC.toInt())
                    setStroke(px(1), 0xFF8A7D5A.toInt())
                }
                setOnClickListener {
                    tab = t
                    manualTab = true
                    refresh()
                }
            }
            tabRow.addView(b, LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT).apply {
                marginStart = px(4); marginEnd = px(4); topMargin = px(6); bottomMargin = px(6)
            })
        }
    }

    private fun px(dp: Int): Int = (dp * resources.displayMetrics.density).toInt()

    private fun text(s: String, size: Float = 14f, bold: Boolean = false, color: Int = 0xFF222222.toInt()): TextView =
        TextView(context).apply {
            text = s
            textSize = size
            setTextColor(color)
            if (bold) typeface = Typeface.DEFAULT_BOLD
            setPadding(px(8), px(2), px(8), px(2))
        }

    private fun card(): LinearLayout = LinearLayout(context).apply {
        orientation = VERTICAL
        background = GradientDrawable().apply {
            cornerRadius = px(8).toFloat()
            setColor(Color.WHITE)
            setStroke(px(1), 0xFFB8AC8C.toInt())
        }
        setPadding(px(6), px(6), px(6), px(6))
        layoutParams = LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT).apply {
            marginStart = px(8); marginEnd = px(8); topMargin = px(5); bottomMargin = px(5)
        }
    }

    private fun hpBar(hp: Int, maxHp: Int): View {
        val frac = if (maxHp > 0) (hp.toFloat() / maxHp).coerceIn(0f, 1f) else 0f
        val color = when {
            frac > 0.5f -> 0xFF58C850.toInt()
            frac > 0.2f -> 0xFFF8C838.toInt()
            else -> 0xFFF85838.toInt()
        }
        val row = LinearLayout(context).apply { orientation = HORIZONTAL }
        val track = LinearLayout(context).apply {
            orientation = HORIZONTAL
            background = GradientDrawable().apply {
                cornerRadius = px(4).toFloat()
                setColor(0xFFDDDDDD.toInt())
            }
        }
        val fill = View(context).apply { setBackgroundColor(color) }
        val spacer = View(context)
        track.addView(fill, LayoutParams(0, px(8), frac * 1000f + 1f))
        track.addView(spacer, LayoutParams(0, px(8), (1f - frac) * 1000f + 1f))
        row.addView(track, LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f).apply {
            marginStart = px(8); marginEnd = px(8); topMargin = px(2); bottomMargin = px(2)
        })
        return row
    }

    private fun names(): DaisyNames = DaisyNames(daisy?.let {
        // snapshot 経由ではなく daisyJson の名前表を使う
        it.namesForView()
    })

    private fun monTitle(mon: DaisyMon): String {
        val n = names()
        val base = mon.nickname?.takeIf { it.isNotEmpty() } ?: n.speciesName(mon.species, mon.isEgg)
        val marks = buildString {
            if (mon.shiny) append(" ★")
            if (mon.gender.isNotEmpty()) append(" ").append(mon.gender)
        }
        return base + marks
    }

    // ---- バトル入力（コントローラのティッカー） ----

    private fun ensureBattleController(): DaisyBattleController? {
        battleController?.let { return it }
        val d = daisy ?: return null
        val cfg = d.configForView() ?: return null
        val gen = d.gen
        val gbMenu: (() -> Pair<Int, Int>?)? = if (gen == 3) null else {
            {
                val r = if (gen == 1) daisyReadBattleGen1(cfg, calls::readSeg)
                else daisyReadBattleGen2(cfg, calls::readSeg)
                r
            }
        }
        val c = DaisyBattleController(calls::read, calls::write, { bits, exclusive ->
            NativeLib.companionDaisySetScriptKeys(bits, exclusive)
        }, gbMenu)
        if (gen == 3) {
            val action = cfg.optLong("actionCursor", 0)
            val move = cfg.optLong("moveCursor", 0)
            if (action != 0L && move != 0L) {
                val menus = if (d.gameId.startsWith("elite_redux")) {
                    DaisyBattleController.MenuCells.ELITE_REDUX
                } else {
                    DaisyBattleController.MenuCells.GEN3
                }
                c.cursorAddrs = DaisyBattleController.CursorAddrs(action, move, menus)
            }
            c.stateNow = { daisyReadBattleStateGen3(cfg, calls::read)?.second }
        } else {
            c.gen1 = gen == 1
            c.stateNow = { gbMenu?.invoke()?.first }
        }
        battleController = c
        return c
    }

    /**
     * ティッカー：約16msごとにアクション範囲へ短く入り、状態を読んで
     * コントローラへ渡し、1ティック分だけ進める。範囲はティックごとに抜ける
     * （ゲームを止め続けないため）。キー入力はスクリプトキーの原子変数経由。
     */
    private fun startBattleTicker() {
        if (battleTickerOn) return
        val d = daisy ?: return
        val cfg = d.configForView() ?: return
        if (d.gen == 3 && cfg.optLong("actionCursor", 0) == 0L &&
            cfg.optJSONArray("battlerControllerFuncs") == null
        ) return
        if (d.gen != 3 && cfg.optLong("topMenuItemY", 0) == 0L && cfg.optLong("menu2D", 0) == 0L) return
        battleTickerOn = true
        val accepted = submitAction {
            while (battleTickerOn) {
                val controller = ensureBattleController() ?: break
                NativeLib.companionDaisyActionBegin()
                try {
                    if (d.gen == 3) {
                        val st = daisyReadBattleStateGen3(cfg, calls::read)
                        if (st != null) controller.onState(st.first, st.second)
                    } else {
                        val menu = if (d.gen == 1) daisyReadBattleGen1(cfg, calls::readSeg)
                        else daisyReadBattleGen2(cfg, calls::readSeg)
                        controller.onState(0, menu.first, menu.second)
                    }
                    controller.tick()
                } finally {
                    NativeLib.companionDaisyActionEnd()
                }
                try {
                    Thread.sleep(16)
                } catch (e: InterruptedException) {
                    break
                }
            }
        }
        if (!accepted) battleTickerOn = false
    }

    private fun stopBattleTicker() {
        if (!battleTickerOn && battleController == null) return
        battleTickerOn = false
        battleController?.cancel()
        battleController = null
        NativeLib.companionDaisySetScriptKeys(0, false)
    }

    private fun buildParty(snap: DaisySnapshot) {
        val n = names()
        if (snap.party.isEmpty()) {
            content.addView(text(context.getString(R.string.daisy_no_data), 14f))
            return
        }
        for (mon in snap.party) {
            val c = card()
            val head = LinearLayout(context).apply { orientation = HORIZONTAL }
            head.addView(text(monTitle(mon), 16f, bold = true), LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f))
            head.addView(text("Lv${mon.level}", 15f, bold = true))
            c.addView(head)
            c.addView(hpBar(mon.hp, mon.maxHp))
            val status = daisyStatusName(mon.status, ja)
            val sub = buildString {
                append("HP ${mon.hp}/${mon.maxHp}")
                if (status.isNotEmpty()) append("  [$status]")
                if (mon.heldItem != 0) append("  @${n.item(mon.heldItem)}")
            }
            c.addView(text(sub, 13f, color = 0xFF555555.toInt()))
            for (i in 0 until 4) {
                val mv = mon.moves.getOrElse(i) { 0 }
                if (mv == 0) continue
                val pp = mon.pp.getOrElse(i) { 0 }
                val maxPpNote = ""
                c.addView(text("・${n.moveName(mv)}  PP $pp$maxPpNote", 13f))
            }
            if (mon.ivs != null && mon.evs != null && mon.stats != null) {
                val statNames = if (ja) listOf("HP", "攻撃", "防御", "素早", "特攻", "特防")
                    else listOf("HP", "Atk", "Def", "Spe", "SpA", "SpD")
                val sb = StringBuilder()
                for (i in 0 until 6) {
                    if (i > 0) sb.append(" / ")
                    sb.append("${statNames[i]} ${mon.stats[i]} (IV ${mon.ivs[i]} EV ${mon.evs[i]})")
                }
                c.addView(text(sb.toString(), 11f, color = 0xFF666666.toInt()))
            }
            if (mon.nature >= 0) {
                val nat = if (mon.nature >= 25) "" else DaisyNatures.name(mon.nature, ja)
                if (nat.isNotEmpty()) {
                    val up = DaisyNatures.raises(mon.nature)
                    val down = DaisyNatures.lowers(mon.nature)
                    val statNames = if (ja) listOf("攻撃", "防御", "素早さ", "特攻", "特防")
                        else listOf("Atk", "Def", "Spe", "SpA", "SpD")
                    val note = if (up >= 0 && down >= 0 && up != down) " (+${statNames[up]} -${statNames[down]})" else ""
                    c.addView(text((if (ja) "性格: " else "Nature: ") + nat + note, 12f, color = 0xFF666666.toInt()))
                }
            }
            if (mon.exp > 0) c.addView(text("EXP ${mon.exp}", 11f, color = 0xFF888888.toInt()))
            content.addView(c)
        }
    }

    private fun battleMonBlock(mon: DaisyBattleMon, foe: DaisyBattleMon?): LinearLayout {
        val n = names()
        val c = card()
        val head = LinearLayout(context).apply { orientation = HORIZONTAL }
        head.addView(text(n.speciesName(mon.species) + if (mon.shiny) " ★" else "", 16f, bold = true),
            LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f))
        head.addView(text("Lv${mon.level}", 15f, bold = true))
        c.addView(head)
        c.addView(hpBar(mon.hp, mon.maxHp))
        val status = daisyStatusName(mon.status1, ja)
        val types = listOf(mon.type1, mon.type2).distinct().joinToString("/") { DaisyTypes.name(it, ja) }
        c.addView(text("HP ${mon.hp}/${mon.maxHp}" + (if (status.isNotEmpty()) "  [$status]" else "") + "  $types",
            13f, color = 0xFF555555.toInt()))
        if (mon.item != 0) c.addView(text("@${n.item(mon.item)}", 12f, color = 0xFF666666.toInt()))
        for (i in 0 until 4) {
            val mv = mon.moves.getOrElse(i) { 0 }
            if (mv == 0) continue
            val pp = mon.pp.getOrElse(i) { 0 }
            val mt = n.moveType(mv)
            val pow = n.movePower(mv)
            val eff = if (foe != null && mt >= 0) DaisyTypes.effectiveness(mt, foe.type1, foe.type2) else 1.0
            val effText = when {
                foe == null || mt < 0 -> ""
                eff == 0.0 -> if (ja) " 効果なし" else "  No effect"
                eff > 1.0 -> "  ×$eff"
                eff < 1.0 -> "  ×$eff"
                else -> ""
            }
            val typeText = if (mt >= 0) " [${DaisyTypes.name(mt, ja)}${if (pow > 0) " $pow" else ""}]" else ""
            c.addView(text("・${n.moveName(mv)}$typeText  PP $pp$effText", 13f))
        }
        mon.statStages?.let { stages ->
            val labels = if (ja) listOf("攻撃", "防御", "素早", "特攻", "特防", "命中", "回避")
                else listOf("Atk", "Def", "Spe", "SpA", "SpD", "Acc", "Eva")
            val parts = mutableListOf<String>()
            for (i in stages.indices) {
                val d = stages[i] - 6
                if (d != 0) parts.add("${labels[i]} ${if (d > 0) "+$d" else "$d"}")
            }
            if (parts.isNotEmpty()) c.addView(text(parts.joinToString("  "), 11f, color = 0xFF666666.toInt()))
        }
        return c
    }

    private fun buildBattle(snap: DaisySnapshot) {
        if (!snap.inBattle) {
            content.addView(text(context.getString(R.string.daisy_not_in_battle), 14f))
            return
        }
        val mine = snap.battleMons[0]
        val foe = snap.battleMons[1]
        if (foe != null) {
            content.addView(text(if (ja) "相手" else "Foe", 13f, bold = true, color = 0xFFA03030.toInt()))
            content.addView(battleMonBlock(foe, mine))
        }
        if (snap.isDouble) {
            snap.battleMons[3]?.let {
                content.addView(battleMonBlock(it, mine))
            }
        }
        if (mine != null) {
            content.addView(text(if (ja) "自分" else "Yours", 13f, bold = true, color = 0xFF3060A0.toInt()))
            content.addView(battleMonBlock(mine, foe))
        }
        if (snap.isDouble) {
            snap.battleMons[2]?.let { content.addView(battleMonBlock(it, foe)) }
        }
        if (snap.enemyParty.isNotEmpty()) {
            val n = names()
            val c = card()
            c.addView(text(if (ja) "相手の手持ち" else "Foe's team", 14f, bold = true))
            snap.enemyParty.forEachIndexed { i, mon ->
                val mark = when (i) {
                    snap.enemyActive -> "▶ "
                    snap.enemyNext -> "▷ "
                    else -> "・"
                }
                val fainted = if (mon.hp <= 0) if (ja) " （ひんし）" else " (fainted)" else ""
                c.addView(text("$mark${n.speciesName(mon.species, mon.isEgg)} Lv${mon.level} HP ${mon.hp}/${mon.maxHp}$fainted", 13f))
            }
            content.addView(c)
        }
        buildBattleControls(snap)
    }

    /** 原本のターンボタン。押したときだけコントローラへ意図を渡し、実行はティッカーの範囲内で行う。 */
    private fun buildBattleControls(snap: DaisySnapshot) {
        val controller = battleController ?: return
        controller.runAsksFirst = snap.gen != 1 && snap.gen != 2 &&
            listOfNotNull(snap.battleMons[1], snap.battleMons[3]).any { it.shiny }
        val state = controller.gameState
        val c = card()
        when (state) {
            DAISY_BATTLE_ACTION_SELECT -> {
                val labels = if (ja) listOf("たたかう", "バッグ", "ポケモン", "にげる")
                else listOf("FIGHT", "BAG", "POKéMON", "RUN")
                val row1 = LinearLayout(context).apply { orientation = HORIZONTAL }
                val row2 = LinearLayout(context).apply { orientation = HORIZONTAL }
                labels.forEachIndexed { i, label ->
                    val b = actionButton(label) { controller.selectAction(i) }
                    (if (i < 2) row1 else row2).addView(b, LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f).apply {
                        marginStart = px(3); marginEnd = px(3)
                    })
                }
                c.addView(row1)
                c.addView(row2)
            }
            DAISY_BATTLE_MOVE_SELECT -> {
                val n = names()
                val mine = snap.battleMons[0]
                if (mine != null) {
                    for (i in 0 until 4) {
                        val mv = mine.moves.getOrElse(i) { 0 }
                        if (mv == 0) continue
                        val pp = mine.pp.getOrElse(i) { 0 }
                        c.addView(actionButton("${n.moveName(mv)}  PP $pp") { controller.selectMove(i) })
                    }
                }
                c.addView(actionButton(if (ja) "もどる" else "Back") { controller.back() })
            }
            DAISY_BATTLE_BAG_OPEN, DAISY_BATTLE_PARTY_OPEN -> {
                c.addView(text(
                    if (ja) "ゲーム側の画面で選んでください" else "Choose on the game's screen.", 13f,
                ))
                c.addView(actionButton(if (ja) "もどる" else "Back") { controller.back() })
            }
            DAISY_BATTLE_TARGET_SELECT -> {
                c.addView(text(
                    if (ja) "相手を選ぶと自動で決定します" else "The target is confirmed automatically.", 13f,
                ))
            }
            else -> return
        }
        content.addView(c)
    }

    private fun buildMap(snap: DaisySnapshot) {
        val c = card()
        c.addView(text(snap.mapName.ifEmpty { "---" }, 20f, bold = true))
        c.addView(text("(${snap.x}, ${snap.y})", 14f, color = 0xFF555555.toInt()))
        content.addView(c)
        if (snap.trainerName.isNotEmpty()) {
            val c2 = card()
            c2.addView(text("${snap.trainerName}  ID ${snap.trainerId}", 14f))
            content.addView(c2)
        }
        buildFly(snap)
    }

    /**
     * そらをとぶの行き先計算の材料の指紋。行き先はバッジ・そらをとぶを覚えた
     * 手持ち・到達済みの街で決まる動的な計算なので、結果を View の寿命の間
     * 使い回すと古くなる。スナップショットで追える材料（現在地＝到達した街の
     * 変化、手持ちの顔ぶれと技、バッジ数、バッグの中身）を指紋にし、変わって
     * いたら計算し直す。到達済みフラグそのものはスナップショットに無いが、
     * 新しい街への到達は現在地の変化として現れる。
     */
    private fun flyMaterialKey(snap: DaisySnapshot): String = buildString {
        append(snap.gen).append('|')
        append(snap.badges).append('|')
        append(snap.mapGroup).append(',').append(snap.mapNum).append(',')
        append(snap.x).append(',').append(snap.y).append('|')
        append(snap.mapName).append('|')
        for (mon in snap.party) {
            append(mon.species).append(':').append(mon.isEgg).append(':')
            append(mon.moves.joinToString(",")).append(':')
            append(mon.heldItem).append(':').append(mon.exp).append(';')
        }
        append('|')
        for (item in snap.items) {
            append(item.id).append('x').append(item.qty).append(';')
        }
    }

    /** そらをとぶ（原本 Fly / GbField の移植）。行き先は原本の門番を通ったものだけ出す。 */
    private fun buildFly(snap: DaisySnapshot) {
        val d = daisy ?: return
        if (snap.inBattle) return
        val key = flyMaterialKey(snap)
        if (d.gen == 3) {
            ensureFieldSupport()
            val support = fieldSupport ?: return
            if (!support.canFly) return
            if (flyCache != null && flyCacheKey != key) flyCache = null
            val targets = flyCache
            if (targets == null) {
                computeFlyTargets(key)
                return
            }
            if (targets.result != DaisyFlyResult.OK || targets.destinations.isEmpty()) return
            val n = names()
            val c = card()
            c.addView(text(if (ja) "そらをとぶ" else "Fly", 14f, bold = true))
            for (mapsec in targets.destinations) {
                val label = n.mapName(mapsec).ifEmpty { "No.$mapsec" }
                c.addView(actionButton(label) { startFly(mapsec, targets) })
            }
            content.addView(c)
        } else {
            val gb = daisyGbFieldFor(d.gameId, d.configForView() ?: JSONObject()) ?: return
            if (gbFlyCache != null && gbFlyCacheKey != key) gbFlyCache = null
            val targets = gbFlyCache
            if (targets == null) {
                computeGbFlyTargets(gb, key)
                return
            }
            if (targets.result != DaisyFlyResult.OK || targets.destinations.isEmpty()) return
            val n = names()
            val c = card()
            c.addView(text(if (ja) "そらをとぶ" else "Fly", 14f, bold = true))
            for (mapsec in targets.destinations) {
                val label = n.mapName(mapsec).ifEmpty { "No.$mapsec" }
                c.addView(actionButton(label) { startGbFly(gb, mapsec, targets) })
            }
            content.addView(c)
        }
    }

    private fun computeFlyTargets(key: String) {
        if (flyComputing || actionBusy) return
        val support = fieldSupport ?: return
        flyComputing = true
        actionBusy = true
        val accepted = submitAction {
            var result: DaisyFlyTargets? = null
            // 開始に失敗した（スコープ未保持・コア無し）ときは対象計算へ進まない。
            // 読み取りが空配列を返して [0] 等で例外になる経路をここで断つ。
            // 計算中の例外も受け止め、失敗として印戻しの投稿を必ず実行させる
            // （例外が漏れると投稿自体が走らず actionBusy／flyComputing が戻らない）。
            // 失敗は FAILED としてキャッシュし、refresh からの再計算の繰り返しも防ぐ
            if (NativeLib.companionDaisyActionBegin()) {
                try {
                    result = runCatching { daisyFlyTargets(support.fns, inBattleNow(), calls) }
                        .getOrElse { DaisyFlyTargets(DaisyFlyResult.FAILED) }
                } finally {
                    NativeLib.companionDaisyActionEnd()
                }
            } else {
                result = DaisyFlyTargets(DaisyFlyResult.FAILED)
            }
            uiHandler.post {
                actionBusy = false
                flyComputing = false
                flyCache = result
                flyCacheKey = key
                refresh()
            }
        }
        if (!accepted) {
            actionBusy = false
            flyComputing = false
        }
    }

    private fun startFly(mapsec: Int, targets: DaisyFlyTargets) {
        val support = fieldSupport ?: return
        val fns = support.fns
        runAction { g ->
            val r = daisyFlyStart(fns, mapsec, targets, inBattleNow(), g)
            if (r != DaisyFlyResult.OK) return@runAction flyResultText(r)
            // フェードが進んでから着地側の仕上げを別の範囲で行う（原本の2段構え）。
            // 予約は控えを持ち、停止時に取り消す（発火が停止後になると閉じた
            // executor への execute で落ちるため。runAction 側でも門番が効く）
            val finish = Runnable {
                pendingFlyFinish = null
                runAction { g2 ->
                    val cfg = daisy?.configForView()
                    val leftField = cfg != null &&
                        cfg.optString("sceneKind", "") == "wide" &&
                        cfg.optLong("wideSceneOff", 0) != 0L &&
                        cfg.optLong("gMainCallback", 0) != 0L &&
                        g2.u32(cfg.optLong("wideSceneOff", 0)) != g2.u32(cfg.optLong("gMainCallback", 0))
                    daisyFlyFinish(fns, mapsec, targets, g2, leftField)
                    flyCache = null
                    flyCacheKey = null
                    null
                }
            }
            pendingFlyFinish = finish
            uiHandler.postDelayed(finish, 650)
            if (ja) "そらをとぶ！" else "Fly!"
        }
    }

    private fun computeGbFlyTargets(gb: DaisyGbField, key: String) {
        if (flyComputing || actionBusy) return
        flyComputing = true
        actionBusy = true
        val accepted = submitAction {
            var result: DaisyFlyTargets? = null
            // 第3世代側（computeFlyTargets）と同じ作法: 開始の失敗では対象計算へ
            // 進まず、計算中の例外（空読み [0] 等）も受け止めて、失敗として
            // 印戻しの投稿を必ず実行させる。失敗は FAILED としてキャッシュし、
            // refresh からの再計算の繰り返しも防ぐ
            if (NativeLib.companionDaisyActionBegin()) {
                try {
                    result = runCatching { gb.flyTargets(calls) }
                        .getOrElse { DaisyFlyTargets(DaisyFlyResult.FAILED) }
                } finally {
                    NativeLib.companionDaisyActionEnd()
                }
            } else {
                result = DaisyFlyTargets(DaisyFlyResult.FAILED)
            }
            uiHandler.post {
                actionBusy = false
                flyComputing = false
                gbFlyCache = result
                gbFlyCacheKey = key
                refresh()
            }
        }
        if (!accepted) {
            actionBusy = false
            flyComputing = false
        }
    }

    private fun startGbFly(gb: DaisyGbField, mapsec: Int, targets: DaisyFlyTargets) {
        runAction { g ->
            val r = gb.fly(mapsec, targets, g)
            if (r != DaisyFlyResult.OK) return@runAction flyResultText(r)
            // 書き込みがゲームに届いたかを少し置いてから確認する（原本の2段構え）。
            // 予約は控えを持ち、停止時に取り消す（第3世代側と同じ）
            val finish = Runnable {
                pendingGbFlyFinish = null
                runAction { g2 ->
                    val ok = gb.taken(g2)
                    gbFlyCache = null
                    gbFlyCacheKey = null
                    if (ok) null else flyResultText(DaisyFlyResult.FAILED)
                }
            }
            pendingGbFlyFinish = finish
            uiHandler.postDelayed(finish, 450)
            if (ja) "そらをとぶ！" else "Fly!"
        }
    }

    private fun buildGuide(snap: DaisySnapshot) {
        val d = daisy ?: return
        val guide = d.guideForView()
        val progress = if (guide != null) d.guideProgress() else null
        if (snap.gen != 3 && guide == null) {
            val c = card()
            if (snap.badges >= 0) c.addView(text((if (ja) "バッジ: " else "Badges: ") + snap.badges, 14f))
            c.addView(text((if (ja) "所持金: " else "Money: ") + "¥${snap.money}", 14f))
            c.addView(text((if (ja) "図鑑: " else "Dex: ") +
                "${snap.dexCaught.size} / ${snap.dexTotal}" +
                (if (ja) "（発見 ${snap.dexSeen.size}）" else " (seen ${snap.dexSeen.size})"), 14f))
            content.addView(c)
            return
        }
        // 次のボス（原本の bossPage）
        if (guide != null && progress != null && daisyGuideBosses(guide).isNotEmpty()) {
            if (snap.gen == 2) {
                daisyPolishedBadgesForParty = (0 until 16).count { progress.flag(0x10000 + it) }
            }
            val best = snap.party.filter { !it.isEgg }.maxOfOrNull { it.level }
            val sections = daisyBossSections(guide, progress, best) { key -> d.guideParty(key) }
            val n = names()
            val c = card()
            for ((heading, note, team) in sections) {
                // 第1世代の編成ラベルには種族名の差し込み印（SP#番号）が入っている
                val shownHeading = heading.replace(Regex("SP#(\\d+)")) { m ->
                    n.species(m.groupValues[1].toIntOrNull() ?: 0)
                }
                c.addView(text(shownHeading, 14f, bold = true, color = 0xFFA03030.toInt()))
                if (note != null) c.addView(text(note, 12f, color = 0xFF555555.toInt()))
                for (mon in team) {
                    c.addView(text(bossMonLine(mon, d, snap.gen), 12f))
                }
            }
            content.addView(c)
        }
        // ここでやること（原本の HERE）
        if (guide != null) {
            val todo = daisyGuideTodo(guide, progress, snap.mapName)
            if (todo.isNotEmpty()) {
                val c = card()
                c.addView(text(if (ja) "ここでやること" else "TO DO HERE", 14f, bold = true))
                for (e in todo) {
                    c.addView(guideEntryView(e, snap))
                }
                content.addView(c)
            }
        }
        // 手書きページ
        if (guide != null) {
            for (page in daisyHandwrittenPages(guide, progress)) {
                val c = card()
                c.addView(text(page.title, 15f, bold = true))
                for (section in page.sections) {
                    if (section.heading.isNotEmpty()) {
                        c.addView(text(section.heading, 13f, bold = true, color = 0xFF3060A0.toInt()))
                    }
                    if (section.note != null) c.addView(text(section.note, 12f, color = 0xFF555555.toInt()))
                    for (e in section.entries) {
                        c.addView(guideEntryView(e, snap))
                    }
                }
                content.addView(c)
            }
        }
        // 野生エンカウント（第3世代、従来どおり）
        if (snap.gen == 3 && snap.encounters.isNotEmpty()) {
            val n = names()
            val byMethod = snap.encounters.groupBy { it.method }
            val methodNames = mapOf(
                "land" to if (ja) "草むら" else "Grass",
                "water" to if (ja) "水上" else "Surf",
                "rock" to if (ja) "岩砕き" else "Rock Smash",
                "fish" to if (ja) "釣り" else "Fishing",
            )
            for ((method, list) in byMethod) {
                val c = card()
                c.addView(text(methodNames[method] ?: method, 14f, bold = true))
                for (e in list) {
                    c.addView(text("・${n.speciesName(e.species)} Lv${e.minLv}-${e.maxLv}  ${e.percent}%", 13f))
                }
                content.addView(c)
            }
        }
        if (content.childCount == 0) {
            content.addView(text(context.getString(R.string.daisy_no_data), 14f))
        }
    }

    /** ボスの手持ち1匹の行（原本の項目の組み立てどおり：種族名・技・持ち物、詳細にレベル、ヒントにタイプ） */
    private fun bossMonLine(mon: DaisyGuideMon, d: CompanionDaisy, gen: Int): String {
        val n = names()
        val cfg = d.configForView()
        val types = cfg?.let { daisySpeciesTypes(NativeDaisyMem, gen, it, mon.species) }
        val typeText = types?.let { (t1, t2) ->
            listOf(t1, t2).distinct().joinToString(" / ") { DaisyTypes.name(it, ja) } + " TYPE"
        } ?: ""
        return buildString {
            append(n.speciesName(mon.species))
            append("  LV ${mon.level}")
            if (typeText.isNotEmpty()) append("  [$typeText]")
            if (mon.moves.isNotEmpty()) append("\n").append(mon.moves.joinToString(" · ") { n.moveName(it) })
            if (mon.heldItem != 0) append("\nHOLDS ").append(n.item(mon.heldItem))
        }
    }

    /** 手書き項目：タイトルをタップで答えを開く（原本のタップで表示と同じ） */
    private fun guideEntryView(e: DaisyGuideEntry, snap: DaisySnapshot): View {
        val owned = when (e.haveKind) {
            "item" -> snap.items.any { it.id == e.haveId }
            "caught" -> e.haveIds.any { snap.dexCaught.contains(it) }
            else -> e.owned
        }
        val col = LinearLayout(context).apply { orientation = VERTICAL }
        val shown = revealed.contains(e.title)
        val head = text(
            (if (owned) "✓ " else "・") + e.title + (if (shown) "" else " …"),
            13f, color = if (owned) 0xFF888888.toInt() else 0xFF222222.toInt(),
        )
        head.setOnClickListener {
            if (revealed.contains(e.title)) revealed.remove(e.title) else revealed.add(e.title)
            refresh()
        }
        col.addView(head)
        if (shown) {
            if (e.hint != null) col.addView(text(e.hint, 12f, color = 0xFF555555.toInt()))
            col.addView(text(e.answer, 13f))
            if (e.detail != null) col.addView(text(e.detail, 12f, color = 0xFF555555.toInt()))
        }
        return col
    }

    private fun buildDex(snap: DaisySnapshot) {
        val n = names()
        val c = card()
        c.addView(text((if (ja) "捕まえた: " else "Caught: ") + snap.dexCaught.size +
            " / " + snap.dexTotal + "    " + (if (ja) "見た: " else "Seen: ") + snap.dexSeen.size, 14f, bold = true))
        content.addView(c)
        if (snap.dexTotal <= 0) return
        val listCard = card()
        // 表示側でも件数を上限に寄せる（読み取り側の寄せと二重の歯止め）
        for (id in 1..snap.dexTotal.coerceAtMost(DAISY_MAX_DEX_COUNT)) {
            val mark = when {
                snap.dexCaught.contains(id) -> "●"
                snap.dexSeen.contains(id) -> "○"
                else -> "・"
            }
            val name = n.species(id)
            listCard.addView(text("$mark No.${id.toString().padStart(3, '0')} $name", 12f,
                color = if (snap.dexCaught.contains(id)) 0xFF222222.toInt() else 0xFF888888.toInt()))
        }
        content.addView(listCard)
    }

    private fun buildBag(snap: DaisySnapshot) {
        val n = names()
        if (snap.gen == 3 && !snap.inBattle) ensureFieldSupport()
        val support = fieldSupport
        pendingUse?.let { pending ->
            buildBagPicker(snap, pending)
            return
        }
        if (snap.items.isEmpty()) {
            content.addView(text(context.getString(R.string.daisy_no_data), 14f))
            return
        }
        val byPocket = snap.items.groupBy { it.pocket }
        for ((pocket, list) in byPocket) {
            val c = card()
            c.addView(text(DaisyPockets.name(pocket, ja), 14f, bold = true))
            for (item in list) {
                val nm = n.item(item.id)
                c.addView(text("・${nm.ifEmpty { "No.${item.id}" }} ×${item.qty}", 13f))
                if (support != null && !snap.inBattle && support.marked(item.id)) {
                    val row = LinearLayout(context).apply { orientation = HORIZONTAL }
                    if (support.canUse(item.id)) {
                        row.addView(actionButton(if (ja) "使う" else "Use") { useBagItem(item.id, support) },
                            LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f).apply { marginStart = px(3); marginEnd = px(3) })
                    }
                    if (support.canGive(item.id)) {
                        row.addView(actionButton(if (ja) "持たせる" else "Give") { giveBagItem(item.id, support) },
                            LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f).apply { marginStart = px(3); marginEnd = px(3) })
                    }
                    c.addView(row)
                }
            }
            content.addView(c)
        }
        val mc = card()
        mc.addView(text("¥${snap.money}", 14f, bold = true))
        content.addView(mc)
    }

    /** 道具を使う（対象が要らないものはその場で、要るものは対象選択へ）。 */
    private fun useBagItem(itemId: Int, support: DaisyFieldSupport) {
        if (!support.picksMon(itemId)) {
            runAction { g ->
                resultText(daisyUseFieldItem(support.fns, itemId, inBattleNow(), g).result)
            }
            return
        }
        runAction { g ->
            val t = daisyPartyTargets(support, itemId, give = false, busy = inBattleNow(), g = g)
            if (t.result != DaisyItemUseResult.USED && t.targets.isEmpty()) {
                return@runAction resultText(t.result)
            }
            pendingTargets = t.targets
            pendingUse = PendingUse(itemId, give = false)
            null
        }
    }

    private fun giveBagItem(itemId: Int, support: DaisyFieldSupport) {
        runAction { g ->
            val t = daisyPartyTargets(support, itemId, give = true, busy = inBattleNow(), g = g)
            if (t.targets.isEmpty()) return@runAction resultText(t.result)
            pendingTargets = t.targets
            pendingUse = PendingUse(itemId, give = true)
            null
        }
    }

    /** 対象（ポケモン／技）の選択画面 */
    private fun buildBagPicker(snap: DaisySnapshot, pending: PendingUse) {
        val n = names()
        val support = fieldSupport
        val c = card()
        c.addView(text(
            (if (pending.give) (if (ja) "持たせる相手" else "Give to")
            else (if (ja) "使う相手" else "Use on")) + ": " + n.item(pending.itemId),
            14f, bold = true,
        ))
        if (pending.monSlot < 0) {
            for (target in pendingTargets) {
                val mon = snap.party.getOrNull(target.slot)
                val label = buildString {
                    append(mon?.let { monTitle(it) } ?: "Slot ${target.slot + 1}")
                    if (target.heldItem != 0) append(" @${n.item(target.heldItem)}")
                    when (target.verdict) {
                        DaisySlotVerdict.NO_EFFECT -> append(if (ja) "（効果なし）" else " (no effect)")
                        DaisySlotVerdict.EGG -> append(if (ja) "（タマゴ）" else " (egg)")
                        DaisySlotVerdict.HOLDS_MAIL -> append(if (ja) "（メール）" else " (mail)")
                        DaisySlotVerdict.HOLDS_IT -> append(if (ja) "（持ち物あり）" else " (holding)")
                        DaisySlotVerdict.BAG_FULL -> append(if (ja) "（バッグ満杯）" else " (bag full)")
                        DaisySlotVerdict.OK -> {}
                    }
                }
                val usable = target.verdict == DaisySlotVerdict.OK || target.verdict == DaisySlotVerdict.HOLDS_IT
                val b = actionButton(label) {
                    if (support == null) return@actionButton
                    if (!pending.give && support.picksMove(pending.itemId)) {
                        pendingUse = PendingUse(pending.itemId, give = false, monSlot = target.slot)
                        refresh()
                    } else {
                        applyToMon(pending, target, -1)
                    }
                }
                b.isEnabled = usable
                c.addView(b)
            }
        } else {
            val target = pendingTargets.firstOrNull { it.slot == pending.monSlot }
            val mon = snap.party.getOrNull(pending.monSlot)
            if (target != null && mon != null) {
                target.moves.forEachIndexed { i, helps ->
                    val mv = mon.moves.getOrElse(i) { 0 }
                    if (mv == 0) return@forEachIndexed
                    val b = actionButton("${n.moveName(mv)}  PP ${mon.pp.getOrElse(i) { 0 }}") {
                        applyToMon(pending, target, i)
                    }
                    b.isEnabled = helps
                    c.addView(b)
                }
            }
        }
        c.addView(actionButton(if (ja) "やめる" else "Cancel") {
            pendingUse = null
            pendingTargets = emptyList()
            refresh()
        })
        content.addView(c)
    }

    private fun applyToMon(pending: PendingUse, target: DaisyPartyTarget, move: Int) {
        val support = fieldSupport ?: return
        runAction { g ->
            val outcome = if (pending.give) {
                daisyGiveToMon(support, pending.itemId, target, inBattleNow(), g)
            } else {
                daisyUseOnMon(support, pending.itemId, target, move, inBattleNow(), g)
            }
            pendingUse = null
            pendingTargets = emptyList()
            resultText(outcome.result)
        }
    }

    private fun buildBoxes(snap: DaisySnapshot) {
        val boxes = snap.boxes
        if (boxes == null || boxes.isEmpty()) {
            content.addView(text(context.getString(R.string.daisy_no_data), 14f))
            return
        }
        if (boxIndex !in boxes.indices) boxIndex = snap.currentBox.coerceIn(0, boxes.size - 1)
        val n = names()
        val nav = LinearLayout(context).apply {
            orientation = HORIZONTAL
            gravity = Gravity.CENTER
        }
        val prev = Button(context).apply {
            text = "◀"
            setOnClickListener { boxIndex = (boxIndex + boxes.size - 1) % boxes.size; refresh() }
        }
        val next = Button(context).apply {
            text = "▶"
            setOnClickListener { boxIndex = (boxIndex + 1) % boxes.size; refresh() }
        }
        nav.addView(prev)
        nav.addView(text(boxes[boxIndex].name.ifEmpty { "BOX ${boxIndex + 1}" }, 16f, bold = true))
        nav.addView(next)
        content.addView(nav)
        // 出し入れ（原本 BoxSwap）。対応する候補があるときだけボタンを出す
        val support = if (snap.gen == 3 && !snap.inBattle) {
            ensureFieldSupport()
            fieldSupport?.takeIf { it.fns.boxSwap != null }
        } else null
        if (support != null) {
            val pc = card()
            pc.addView(text(if (ja) "手持ち（タップで預ける相手に選ぶ）" else "Party (tap to pick one to deposit)", 13f, bold = true))
            snap.party.forEachIndexed { i, mon ->
                val label = (if (i == pendingPartySlot) "▶ " else "・") +
                    (mon.nickname?.takeIf { it.isNotEmpty() } ?: n.speciesName(mon.species, mon.isEgg)) +
                    " Lv${mon.level}"
                pc.addView(actionButton(label) {
                    pendingPartySlot = if (pendingPartySlot == i) -1 else i
                    refresh()
                })
            }
            pc.addView(actionButton(if (ja) "ボックスを図鑑順に並べ替え" else "Sort boxes by Dex number") {
                sortBoxes(support)
            })
            content.addView(pc)
        }
        val c = card()
        boxes[boxIndex].mons.forEachIndexed { i, mon ->
            if (mon == null) {
                c.addView(text("${i + 1}. —", 12f, color = 0xFFAAAAAA.toInt()))
            } else {
                val nm = mon.nickname?.takeIf { it.isNotEmpty() } ?: n.speciesName(mon.species, mon.isEgg)
                c.addView(text("${i + 1}. $nm Lv${mon.level}" + if (mon.shiny) " ★" else "", 13f))
            }
            if (support != null) {
                val slot = i
                val row = LinearLayout(context).apply { orientation = HORIZONTAL }
                if (mon != null) {
                    row.addView(actionButton(if (ja) "連れてくる" else "Withdraw") {
                        withdrawMon(support, boxIndex, slot)
                    }, LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f).apply { marginStart = px(3); marginEnd = px(3) })
                }
                if (pendingPartySlot >= 0) {
                    row.addView(actionButton(
                        if (mon == null) (if (ja) "ここへ預ける" else "Deposit here")
                        else (if (ja) "交換する" else "Swap"),
                    ) {
                        depositOrSwap(support, boxIndex, slot, mon != null)
                    }, LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f).apply { marginStart = px(3); marginEnd = px(3) })
                }
                if (row.childCount > 0) c.addView(row)
            }
        }
        content.addView(c)
    }

    /** 手持ち・ボックスの性格値をアクション範囲で読む（出し入れの照合用） */
    private fun partyPersonality(g: DaisyCalls, support: DaisyFieldSupport, slot: Int): Long {
        val p = support.fns.party ?: return -1
        return g.u32(p.party + slot.toLong() * p.monStride).toLong() and 0xFFFFFFFFL
    }

    private fun boxPersonality(g: DaisyCalls, support: DaisyFieldSupport, box: Int, slot: Int): Long {
        val fns = support.fns.boxSwap ?: return -1
        val storage = if (fns.staticStorage) fns.storagePtr else g.u32(fns.storagePtr).toLong()
        if (storage !in 0x02000000L until 0x02040000L) return -1
        return g.u32(storage + 4 + (box * 30 + slot) * 80L).toLong() and 0xFFFFFFFFL
    }

    private fun depositOrSwap(support: DaisyFieldSupport, box: Int, slot: Int, occupied: Boolean) {
        val partySlot = pendingPartySlot
        if (partySlot < 0) return
        val fns = support.fns.boxSwap ?: return
        runAction { g ->
            val pp = partyPersonality(g, support, partySlot)
            if (pp < 0) return@runAction boxResultText(DaisyBoxSwapResult.FAILED)
            val r = if (occupied) {
                val bp = boxPersonality(g, support, box, slot)
                if (bp < 0) return@runAction boxResultText(DaisyBoxSwapResult.FAILED)
                daisySwapWithBox(support.fns, fns, box, slot, bp, partySlot, pp, inBattleNow(), g)
            } else {
                daisyDepositToBox(support.fns, fns, partySlot, pp, box, inBattleNow(), g)
            }
            pendingPartySlot = -1
            boxResultText(r)
        }
    }

    private fun withdrawMon(support: DaisyFieldSupport, box: Int, slot: Int) {
        val fns = support.fns.boxSwap ?: return
        runAction { g ->
            val bp = boxPersonality(g, support, box, slot)
            if (bp < 0) return@runAction boxResultText(DaisyBoxSwapResult.FAILED)
            boxResultText(daisyWithdrawFromBox(support.fns, fns, box, slot, bp, inBattleNow(), g))
        }
    }

    private fun sortBoxes(support: DaisyFieldSupport) {
        val fns = support.fns.boxSwap ?: return
        val d = daisy ?: return
        runAction { g ->
            val r = daisySortBoxes(support.fns, fns, inBattleNow(), g,
                decode = { raw, off -> d.boxDecodePair(raw, off) },
                dexOf = { sp -> sp })
            when (r) {
                DaisyBoxSortResult.SORTED -> if (ja) "並べ替えました" else "Sorted."
                DaisyBoxSortResult.NOT_NOW -> boxResultText(DaisyBoxSwapResult.NOT_NOW)
                DaisyBoxSortResult.IN_BATTLE -> boxResultText(DaisyBoxSwapResult.IN_BATTLE)
                DaisyBoxSortResult.EMPTY -> if (ja) "ボックスは空です" else "The boxes are empty."
                DaisyBoxSortResult.FAILED -> boxResultText(DaisyBoxSwapResult.FAILED)
            }
        }
    }

    private fun buildCard(snap: DaisySnapshot) {
        val c = card()
        c.addView(text(snap.trainerName.ifEmpty { "---" }, 18f, bold = true))
        c.addView(text("ID ${snap.trainerId.toString().padStart(5, '0')}", 14f))
        c.addView(text("¥${snap.money}", 14f))
        val h = snap.playSeconds / 3600
        val m = (snap.playSeconds % 3600) / 60
        val s = snap.playSeconds % 60
        c.addView(text((if (ja) "プレイ時間 " else "Time ") + "%d:%02d:%02d".format(h, m, s), 14f))
        if (snap.badges >= 0) c.addView(text((if (ja) "バッジ " else "Badges ") + snap.badges, 14f))
        val cf = snap.cardFull
        if (cf?.dexCaughtShown != null) {
            c.addView(text((if (ja) "図鑑 " else "Dex ") + cf.dexCaughtShown +
                (if (cf.national) (if (ja) "（全国）" else " (National)") else (if (ja) "（地域）" else " (Regional)")), 14f))
        } else {
            c.addView(text((if (ja) "図鑑 " else "Dex ") + snap.dexCaught.size + " / " + snap.dexTotal, 14f))
        }
        content.addView(c)
        if (cf == null) return
        // 全項目（原本のトレーナーカードの計算どおり）
        val c2 = card()
        val starText = if (cf.drawnStars > 0) "★".repeat(cf.drawnStars) else "—"
        c2.addView(text((if (ja) "星 " else "Stars ") + starText +
            (if (cf.drawnStars != cf.stars) " (${cf.stars})" else ""), 15f, bold = true))
        if (cf.hofDebut != 0) {
            val hh = cf.hofDebut ushr 16
            val mm = (cf.hofDebut ushr 8) and 0xFF
            val ss = cf.hofDebut and 0xFF
            c2.addView(text((if (ja) "初回殿堂入り " else "First Hall of Fame ") + "%d:%02d:%02d".format(hh, mm, ss), 13f))
        }
        if (cf.enteredHof > 0) c2.addView(text((if (ja) "殿堂入り " else "Hall of Fame entries ") + cf.enteredHof +
            (if (ja) "回" else ""), 13f))
        c2.addView(text((if (ja) "交換 " else "Trades ") + cf.trades + (if (ja) "回" else ""), 13f))
        if (cf.linkWins > 0 || cf.linkLosses > 0) {
            c2.addView(text((if (ja) "通信対戦 " else "Link battles ") + cf.linkWins +
                (if (ja) "勝 " else " W / ") + cf.linkLosses + (if (ja) "敗" else " L"), 13f))
        }
        if (cf.unionRoom > 0) c2.addView(text((if (ja) "ユニオンルーム " else "Union Room ") + cf.unionRoom, 13f))
        if (cf.berryCrush > 0) c2.addView(text((if (ja) "きのみクラッシュ " else "Berry Crush ") + cf.berryCrush, 13f))
        if (cf.pokeblocks > 0) c2.addView(text((if (ja) "ポロック（友達と） " else "Pokéblocks with friends ") + cf.pokeblocks, 13f))
        if (cf.linkContests > 0) c2.addView(text((if (ja) "通信コンテスト優勝 " else "Link contests won ") + cf.linkContests, 13f))
        if (cf.battlePoints >= 0) c2.addView(text((if (ja) "バトルポイント " else "Battle Points ") + cf.battlePoints + " BP", 13f))
        if (cf.museumPaintings >= 0) {
            c2.addView(text((if (ja) "美術館の絵画 " else "Museum paintings ") + cf.museumPaintings + " / 5", 13f))
        }
        if (cf.frontierSymbols.isNotEmpty()) {
            val marks = cf.frontierSymbols.mapIndexed { i, (silver, gold) ->
                "${i + 1}:" + (if (gold) "金" else if (silver) "銀" else "—")
            }
            c2.addView(text((if (ja) "フロンティアシンボル " else "Frontier symbols ") + marks.joinToString("  "), 12f))
        }
        if (cf.frontierRecord != null) {
            c2.addView(text((if (ja) "フロンティア記録（50超） " else "Frontier record (over 49) ") +
                (if (cf.frontierRecord) "★" else "—"), 13f))
        }
        if (cf.achievements != null) {
            c2.addView(text((if (ja) "実績 " else "Achievements ") + cf.achievements.first + " / " + cf.achievements.second, 13f))
        }
        if (cf.stickers.any { it > 0 }) {
            c2.addView(text((if (ja) "ステッカー " else "Stickers ") + cf.stickers.joinToString(" / "), 13f))
        }
        if (cf.allRegional) {
            c2.addView(text(if (ja) "地域図鑑コンプリート" else "Regional Dex complete", 13f, bold = true))
        }
        content.addView(c2)
    }
}
