package com.mgba.emulator

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.Process
import android.view.HapticFeedbackConstants
import android.view.KeyEvent
import android.view.ViewGroup
import android.widget.FrameLayout
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import org.godotengine.godot.Godot
import org.godotengine.godot.GodotHost
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

/**
 * 3D カートリッジメニュー（Godot で作った棚）を出す画面。
 *
 *   Godot は 1 つのプロセスに 1 つしか動かせず、終わるときにプロセスごと終わることがあるので、
 *   この画面だけ別のプロセス（:cart3d）で動かす。一覧のアプリ本体とは結果（Intent）でやり取りする。
 *     渡すもの：ゲームの一覧（JSON のファイル。名前・機種・色・ラベルの画像・ROM のファイル名）
 *     返すもの：遊ぶ（play）・通信プレイ（net）・通信ケーブル（link）・歯車（settings）・戻る（back）
 *   長押しの個別メニューは、この画面を閉じずに GameMenuActivity を上に重ねて出す
 *   （閉じるたびに棚が開き直されるのをやめるため）。変更（お気に入り・色・ラベル・削除）は
 *   結果で受けて、その場で棚の表示へ反映する。
 *   Godot の画面を使えるのは arm64-v8a の端末だけ（ほかの端末はアプリが大きくならないように Godot を入れていない）。
 */
class CartMenuActivity : AppCompatActivity(), CartMenuListener, GodotHost {
    private var fragment: CartMenuFragment? = null
    private var batteryView: BatteryView? = null
    private var done = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        OledBlack.apply(this) // 有機EL の本当の黒（夜の面だけ・画面を作る前）
        // 没入表示：画面の端まで棚を描き、スマホ標準の下のメニュー（ナビゲーションバー）を出さない。
        // Godot の画面ができると帯が出直すことがあるので、帯が見えたらすぐ隠し直す見張りも付ける
        androidx.core.view.WindowCompat.setDecorFitsSystemWindows(window, false)
        val box = FrameLayout(this).apply { id = R.id.cart3d_container }
        setContentView(box)
        // バッテリー残量（棚の上の帯の中で、検索の左隣に重ねる。配置は TopBarGeometry で
        // シンプル側のツールバーを実測した値から決める（refreshTopLayout）。
        // 最初の配置だけは実測前の仮置きとして従来の gearSideLayout を使う。
        // タッチは受けないので下の棚へ通る。棚の寸法・帯の状態で位置が動くので、そのたびに合わせ直す）
        val bv = BatteryIndicator.create(this, gated = false,
            uiScale = if (SquareUi.isNearSquare(this)) SquareUi.batteryUiScale(resources.displayMetrics.widthPixels, resources.displayMetrics.heightPixels, resources.displayMetrics.density) else 1f)
        batteryView = bv
        (findViewById<ViewGroup>(android.R.id.content) as? FrameLayout)?.addView(bv, BatteryIndicator.gearSideLayout(box))
        // バッテリーの幅が変わったら（充電の雷の有無など）、帯の配置を測り直す
        bv.addOnLayoutChangeListener { _, left, _, right, _, oldLeft, _, oldRight, _ ->
            if (right - left != oldRight - oldLeft) refreshTopLayout()
        }
        box.addOnLayoutChangeListener { _, _, _, _, _, _, _, _, _ -> refreshTopLayout() }
        androidx.core.view.ViewCompat.setOnApplyWindowInsetsListener(window.decorView) { v, insets ->
            refreshTopLayout()
            if (insets.isVisible(androidx.core.view.WindowInsetsCompat.Type.navigationBars())) {
                v.post { SystemBars.hide(this) }
            }
            insets
        }

        val f = (supportFragmentManager.findFragmentById(R.id.cart3d_container) as? CartMenuFragment)
            ?: CartMenuFragment().also {
                supportFragmentManager.beginTransaction().replace(R.id.cart3d_container, it).commitNowAllowingStateLoss()
            }
        f.listener = this
        readGames()
        // タブの構成（コレクションがあればコレクション名だけの並び）。一覧より先に届くよう
        // プラグイン側でも一覧より先に送り直す
        intent.getStringExtra(EXTRA_TABS)?.let { f.setTabs(it) }
        f.setCartArrangement(cartArrangement())
        // 戻ってきたときの復元（絞り込みと真ん中のゲーム）が渡されていたら、棚へそのまま渡す
        val startFilter = intent.getStringExtra(EXTRA_START_FILTER)
        val startGame = intent.getStringExtra(EXTRA_START_GAME)
        if (startFilter != null || startGame != null) f.setStart(startFilter ?: "all", startGame ?: "")
        fragment = f
        pushGames()
        refreshTopLayout()
        SystemBars.hide(this)
        window.decorView.post { SystemBars.hide(this) } // Godot の画面ができたあとにも隠す
    }

    /** 上の帯の配置（TopBarGeometry の実測値）。バッテリーの重ね位置と棚への通知の両方に使う */
    private var topLayout: TopBarGeometry.TopLayout? = null

    /**
     * 上の帯の配置を測り直す（シンプル側のツールバーと全く同じ部品での実測）。
     * バッテリーは「帯の高さいっぱい・右端は実測のバッテリー右端」に置き、
     * 同じ値を棚へ送る（棚はタブ・検索・歯車をその値で描く）。
     * 測れなかったときは何もしない（仮置きの従来配置のまま）
     */
    private fun refreshTopLayout() {
        val (level, charging) = BatteryIndicator.readBattery(this)
        val t = TopBarGeometry.measure(this, level, charging) ?: return
        topLayout = t
        batteryView?.let { bv ->
            bv.layoutParams = FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, t.bandH, android.view.Gravity.TOP or android.view.Gravity.END
            ).apply {
                rightMargin = (t.winW - t.batteryRight).coerceAtLeast(0)
                // 帯の開始位置（シンプル側がステータスバーの分だけ下げる量）に合わせる。
                // この画面は端まで描くので、そのままだと帯が窓の上の端に付いてしまう
                topMargin = t.topOffset
            }
        }
        fragment?.setTopLayout(TopBarGeometry.toJson(t))
    }

    /** 棚へ渡す一覧（検索の絞り込みが効いているときは、その分だけにする） */
    private fun visibleGames(): List<CartMenuGame> {
        val q = searchQuery.trim().lowercase()
        if (q.isEmpty()) return games
        // シンプル側の検索（Library.arrange）と同じ規則：ROM のファイル名（id）に
        // 探す文字列を含むものだけ（前後の空白は除き、大文字小文字は区別しない）
        return games.filter { it.id.lowercase().contains(q) }
    }

    private fun pushGames() {
        fragment?.setGames(visibleGames())
    }

    /** カートリッジの並び方（共通設定 cartArrangement："normal" = 中央も真正面、"angled" = 斜め。既定は "angled"） */
    private fun cartArrangement(): String =
        freshGlobalString("cartArrangement")?.takeIf { it == "normal" } ?: "angled"

    /**
     * 共通設定を、保存ファイルから直接読む。この画面は別プロセス (:cart3d) で動き、
     * SharedPreferences はプロセスごとに読み込んで保持するため、設定画面 (本体の
     * プロセス) で変えた値が、こちらの保持した古い値のままになることがある
     * (MODE_MULTI_PROCESS は今の Android では確実には効かない)。棚に戻ったときに
     * 変えた値が必ず反映されるよう、ファイルから読み直す。読めなければ通常の読み取りに倒す。
     */
    private fun freshGlobalString(key: String): String? {
        val fromFile = runCatching {
            val f = File(applicationInfo.dataDir, "shared_prefs/prefs_v2.xml")
            if (!f.exists()) return@runCatching null
            val parser = android.util.Xml.newPullParser()
            f.inputStream().use { input ->
                parser.setInput(input, "utf-8")
                var event = parser.eventType
                while (event != org.xmlpull.v1.XmlPullParser.END_DOCUMENT) {
                    if (event == org.xmlpull.v1.XmlPullParser.START_TAG && parser.name == "string" &&
                        parser.getAttributeValue(null, "name") == key
                    ) return@runCatching parser.nextText()
                    event = parser.next()
                }
            }
            null
        }.getOrNull()
        return fromFile ?: GameConfig.globalPrefs(this).getString(key, null)
    }

    override fun onResume() {
        super.onResume()
        SystemBars.hide(this)
        refreshTopLayout() // 戻ってきたときに帯の配置（バッテリーの幅など）を測り直す
        fragment?.setCartArrangement(cartArrangement()) // 設定で並び方を変えて戻ってきたら、棚へ送り直す
        // 設定で「シンプルなメニュー」に変えて戻ってきたら、3D の棚を閉じて一覧にする
        if (!done && (freshGlobalString("libraryStyle") ?: "list") != "cart") {
            done = true
            setResult(Activity.RESULT_OK, Intent().putExtra(RESULT_ACTION, ACTION_SETTINGS).putExtra(RESULT_ITEM, 3))
            finish()
        }
    }

    /**
     * 開いている間に、裏でラベル・ボックスアートが取れたら、その板だけ貼り替える（v1.9.2）。
     * 前は 3D の棚を開き直すまで名前のラベルのままだった
     */
    private val labelExec = java.util.concurrent.Executors.newSingleThreadExecutor()
    private val labelWatch = object : Runnable {
        override fun run() {
            if (done || isFinishing) return
            // v1.13.1：ラベルがあるかの確認（ファイルを全部見る）は裏で。画面の流れの中でしていて、一瞬かくついていた
            val snapshot = games
            if (snapshot.isNotEmpty() && !labelExec.isShutdown) labelExec.execute {
                val store = runCatching { RomStore(applicationContext) }.getOrNull() ?: return@execute
                var changed = false
                val next = snapshot.map { g ->
                    val p = labelFor(store, g.id)?.absolutePath
                    if (p != g.labelPath) { changed = true; g.copy(labelPath = p) } else g
                }
                if (changed) runOnUiThread {
                    if (done || isFinishing || games !== snapshot) return@runOnUiThread
                    games = next
                    pushGames()
                }
            }
            window.decorView.postDelayed(this, 2500)
        }
    }

    override fun onStart() {
        super.onStart()
        window.decorView.postDelayed(labelWatch, 2500)
    }

    override fun onStop() {
        super.onStop()
        window.decorView.removeCallbacks(labelWatch)
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (hasFocus) SystemBars.hide(this)
    }

    private var games: List<CartMenuGame> = emptyList()

    /** 検索の絞り込み（棚の「探す」で決めた文字列。空なら絞らない） */
    private var searchQuery = ""

    private fun readGames(): List<CartMenuGame> {
        val path = intent.getStringExtra(EXTRA_GAMES) ?: return emptyList()
        games = runCatching {
            val arr = JSONArray(File(path).readText())
            List(arr.length()) { i ->
                val o = arr.getJSONObject(i)
                val colsArr = o.optJSONArray("cols")
                val cols = if (colsArr == null) emptyList() else List(colsArr.length()) { j -> colsArr.getString(j) }
                CartMenuGame(o.getString("name"), o.getString("platform"), o.getString("color_id"),
                    o.optString("label_path").ifEmpty { null }, o.getString("id"), o.optBoolean("fav", false),
                    o.optInt("color_argb", 0), cols)
            }
        }.getOrDefault(emptyList())
        return games
    }

    private fun finishWith(action: String, game: CartMenuGame? = null, delayMs: Long = 0, extras: Intent.() -> Unit = {}) {
        if (done) return
        done = true
        val data = Intent().putExtra(RESULT_ACTION, action)
        if (game != null) data.putExtra(RESULT_ROM, game.id)
        data.putExtra(RESULT_FILTER, currentFilter) // 選んだときの絞り込み（一覧の画面が、戻るときの復元に使う）
        data.extras()
        setResult(Activity.RESULT_OK, data)
        if (delayMs > 0) Handler(Looper.getMainLooper()).postDelayed({ finish() }, delayMs) else finish()
    }

    // ---- 個別メニュー（この画面の上に重ねて出す） ----
    private var menuGame: CartMenuGame? = null
    private var gameMenuOpen = false
    private var gameMenuClosedAt = 0L
    private val gameMenu = registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { r ->
        gameMenuOpen = false
        gameMenuClosedAt = android.os.SystemClock.uptimeMillis()
        val game = menuGame
        menuGame = null
        val data = r.data
        if (r.resultCode != Activity.RESULT_OK || data == null || game == null) return@registerForActivityResult
        when (data.getStringExtra(GameMenuActivity.RESULT_ACTION)) {
            GameMenuActivity.ACTION_PLAY -> finishWith(ACTION_PLAY, game)
            GameMenuActivity.ACTION_NET -> NetPlan.from(data)?.let { plan ->
                finishWith(ACTION_NET, game) { plan.putInto(this) }
            }
            GameMenuActivity.ACTION_LINK -> data.getStringArrayListExtra(GameMenuActivity.RESULT_PARTNERS)
                ?.takeIf { it.isNotEmpty() }?.let { partners ->
                    finishWith(ACTION_LINK, game) { putStringArrayListExtra(RESULT_PARTNERS, partners) }
                }
            GameMenuActivity.ACTION_UPDATE -> applyGameUpdate(game, data)
            GameMenuActivity.ACTION_DELETED -> {
                games = games.filter { it.id != game.id }
                pushGames()
            }
            GameMenuActivity.ACTION_HIDDEN -> {
                // 隠すは表示だけ：棚の手持ちの一覧から消すだけで、データには触らない（削除と同じ扱い方）
                games = games.filter { it.id != game.id }
                pushGames()
            }
        }
    }

    /** 個別メニューでの変更（お気に入り・色・ラベル）を、棚の表示へその場で反映する */
    private fun applyGameUpdate(game: CartMenuGame, data: Intent) {
        var changed = false
        val next = games.map { g ->
            if (g.id != game.id) return@map g
            var ng = g
            if (data.hasExtra(GameMenuActivity.RESULT_FAV)) {
                val fav = data.getBooleanExtra(GameMenuActivity.RESULT_FAV, g.fav)
                ng = ng.copy(name = (if (fav) "★ " else "") + g.name.removePrefix("★ "), fav = fav)
                changed = true
            }
            if (data.hasExtra(GameMenuActivity.RESULT_COLOR_ID)) {
                ng = ng.copy(
                    colorId = data.getStringExtra(GameMenuActivity.RESULT_COLOR_ID) ?: g.colorId,
                    colorArgb = data.getIntExtra(GameMenuActivity.RESULT_COLOR_ARGB, g.colorArgb)
                )
                changed = true
            }
            if (data.hasExtra(GameMenuActivity.RESULT_LABEL)) {
                val store = runCatching { RomStore(applicationContext) }.getOrNull()
                ng = ng.copy(labelPath = store?.let { labelFor(it, g.id) }?.absolutePath)
                changed = true
            }
            if (data.hasExtra(GameMenuActivity.RESULT_TITLE)) {
                // 表示名の変更：★ は今のお気に入りの状態で付け直す
                val t = data.getStringExtra(GameMenuActivity.RESULT_TITLE) ?: g.name.removePrefix("★ ")
                ng = ng.copy(name = (if (g.fav) "★ " else "") + t)
                changed = true
            }
            if (data.hasExtra(GameMenuActivity.RESULT_COLS)) {
                // コレクションの所属の変更：コレクションモードでは所属がそのまま
                // 棚の絞り込みになるので、棚の一覧へも反映する（標準モードでは見た目は変わらない）
                ng = ng.copy(cols = data.getStringArrayListExtra(GameMenuActivity.RESULT_COLS) ?: g.cols)
                changed = true
            }
            ng
        }
        if (changed) {
            games = next
            pushGames()
        }
    }

    // ---- 棚から ----
    override fun onCartChosen(game: CartMenuGame) {
        runOnUiThread {
            // 振動（効果音は無し）
            window.decorView.performHapticFeedback(if (Build.VERSION.SDK_INT >= 30) HapticFeedbackConstants.CONFIRM else HapticFeedbackConstants.VIRTUAL_KEY)
            finishWith(ACTION_PLAY, game, 300)
        }
    }

    override fun onCartLongPressed(game: CartMenuGame) {
        runOnUiThread {
            window.decorView.performHapticFeedback(HapticFeedbackConstants.LONG_PRESS)
            // 棚は閉じない：個別メニューは別の画面（GameMenuActivity）を上に重ねて出す
            if (done || gameMenuOpen) return@runOnUiThread
            gameMenuOpen = true
            menuGame = game
            gameMenu.launch(GameMenuActivity.intent(this, game.id))
        }
    }

    private var searchDialogOpen = false

    /**
     * 棚の「探す」が押された：検索の入力を出す（シンプル側の検索欄と同じ
     * 探し方：ゲームの名前＝ROM のファイル名に含むものだけを棚に残す）。
     * 「探す」で決めたら、その文字列で一覧を絞って棚へ送り直す。
     * 空にして決めれば絞り込みは解ける
     */
    override fun onCartSearchRequested() {
        runOnUiThread {
            if (done || searchDialogOpen) return@runOnUiThread
            searchDialogOpen = true
            val input = android.widget.EditText(this).apply {
                setText(searchQuery)
                setSelection(text.length)
                setHint(R.string.search_hint)
                isSingleLine = true
                inputType = android.text.InputType.TYPE_CLASS_TEXT
                imeOptions = android.view.inputmethod.EditorInfo.IME_ACTION_SEARCH
                val p = (12 * resources.displayMetrics.density).toInt()
                setPadding(p, p / 2, p, p / 2)
            }
            PadDialog(this)
                .setTitle(R.string.menu_search)
                .setView(input)
                .setPositiveButton(R.string.menu_search) { _, _ -> applySearch(input.text.toString()) }
                .setNegativeButton(android.R.string.cancel, null)
                .setOnDismissListener { searchDialogOpen = false }
                .show()
        }
    }

    private fun applySearch(text: String) {
        val q = text.trim()
        if (q == searchQuery) return
        searchQuery = q
        pushGames()
    }

    /** 今効いている絞り込み（棚で切り替わるたびに届く）。選んで閉じるときに結果へ付けて返す */
    @Volatile private var currentFilter = "all"

    override fun onFilterChanged(filterId: String) {
        currentFilter = filterId
        runOnUiThread { window.decorView.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK) }
    }

    /**
     * 歯車：この画面の上にメニューを出す（前は一覧の画面に戻ってから出していたので、戻るときに 3D の棚を
     * 開き直すまでの変な表示が入っていた）。「設定」はこの画面から直接開くので、閉じるとすぐ棚に戻る。
     * 並べ替え・お気に入りだけ・一覧で表示・ゲームを追加は、一覧の画面でするので結果で返す。
     */
    override fun onSettingsRequested() {
        runOnUiThread {
            if (done || settingsMenuOpen) return@runOnUiThread
            settingsMenuOpen = true
            val prefs = Library.prefs(this)
            // 項目の組み立ては GearMenu（ボックス側と共用。ここに複製を持たない）。
            // 番号 → 一覧の画面に渡す番号（0 設定・1 並び順・2 お気に入り・3 シンプル・4 追加・5 ボックスアート。
            // 7 ＝ 見た目を選ぶ画面をここで出す。8 ＝ 並び変えの画面。
            // 9 ＝ 一番下の「mGBAを終了」：確認はこの画面で出し、終了そのものは一覧の画面（本体のプロセス）でする。
            // 専門項目は「ラベルをまとめて取ってくる」(18)（「ボックスアートをまとめて取ってくる」は棚では出さない）。
            // 「コレクションで絞り込む」(19) もボックス側と同じく出す。選ぶ画面は一覧の画面側
            // （cart3dSettingsItem の 19）で、棚へ渡す一覧もコレクションで絞る
            // （MainActivity.openCart3d）ので、選んだ絞り込みが棚にも効く
            val items = GearMenu.build(
                this,
                onlyFavorites = prefs.getBoolean("onlyFavorites", false),
                collectionActive = Library.collectionFilter(prefs) != null,
                includeCollection = true,
                specific = getString(R.string.menu_label_all) to 18,
            )
            // お気に入りが無いときは「お気に入りだけ表示」の行を灰色にして選べなくする。
            // 既にオンのときは、外せるよう有効のままにする。行の位置は並びから探す（決め打ちしない）
            val favIdx = items.indexOfFirst { it.second == 2 }
            val disabled = if (favIdx >= 0 && Library.favorites(prefs).isEmpty() && !prefs.getBoolean("onlyFavorites", false)) setOf(favIdx) else emptySet()
            PadDialog(this)
                .setItemsGreyed(items.map { it.first }.toTypedArray(), disabled) { which ->
                    val code = items[which].second
                    if (code == 7) MenuStyle.choose(this) { v ->
                        if (v == "cart") return@choose
                        done = true
                        setResult(Activity.RESULT_OK, Intent().putExtra(RESULT_ACTION, ACTION_SETTINGS).putExtra(RESULT_ITEM, if (v == "box") 5 else 3))
                        finish()
                    }
                    else if (code == 0) { SettingsActivity.open(this, null, SettingsActivity.ORIGIN_CART); overridePendingTransition(0, 0) } // 切り替えのアニメーションで棚の画面と混ざって一瞬乱れるのを防ぐ（v1.16.10）
                    else if (code == 23) { Updater.checkNow(this) } // 今すぐ新しい版を確かめる：棚を閉じずにその場で確かめる（設定と同じく必ず結果を出す）
                    else if (code == 9) {
                        // 「mGBAを終了」：確認はこの画面で出す。確定したら番号 9 で一覧の画面へ返し、向こうで終了する
                        // （この画面は別のプロセスなので、ここでプロセスを終えても本体は終わらないため）
                        ExitApp.dialog(this) {
                            done = true
                            setResult(Activity.RESULT_OK, Intent().putExtra(RESULT_ACTION, ACTION_SETTINGS).putExtra(RESULT_ITEM, 9))
                            finish()
                        }.show()
                    }
                    else {
                        done = true
                        setResult(Activity.RESULT_OK, Intent().putExtra(RESULT_ACTION, ACTION_SETTINGS).putExtra(RESULT_ITEM, code))
                        finish()
                    }
                }
                .setOnDismissListener { settingsMenuOpen = false }
                .show()
        }
    }
    private var settingsMenuOpen = false

    // ---- コントローラー（Godot の画面は自分でボタンを受け取れないことがあるので、ここで受けて棚へ知らせる） ----
    override fun dispatchKeyEvent(event: KeyEvent): Boolean {
        val code0 = event.keyCode
        val pad = code0 in KeyEvent.KEYCODE_BUTTON_A..KeyEvent.KEYCODE_BUTTON_MODE || code0 in KeyEvent.KEYCODE_DPAD_UP..KeyEvent.KEYCODE_DPAD_CENTER ||
            code0 == KeyEvent.KEYCODE_ENTER || code0 == KeyEvent.KEYCODE_BACK || code0 == KeyEvent.KEYCODE_ESCAPE
        if (!pad) return super.dispatchKeyEvent(event)
        if (MenuKeys.fromPad(event)) lastPadKeyAt = android.os.SystemClock.uptimeMillis()
        if (event.action != KeyEvent.ACTION_DOWN) return true
        // 本体のボタン（AYN Thor など）を外付けと同じ番号にしてから、決定・キャンセルに置き換える
        val code = padKeyFor(event)
        val cal = PadCalibrate.which(this, event) // 「本体のボタンを合わせる」で覚えた A ＝ 決定、B ＝ 戻る（X・Y はメニュー）
        val cmd = when (if (cal == 1) KeyEvent.KEYCODE_DPAD_CENTER else if (cal == 2) KeyEvent.KEYCODE_BACK else if (cal >= 3) code else (MenuKeys.translate(this, code) ?: code)) {
            KeyEvent.KEYCODE_DPAD_LEFT -> "left"
            KeyEvent.KEYCODE_DPAD_RIGHT -> "right"
            KeyEvent.KEYCODE_DPAD_CENTER, KeyEvent.KEYCODE_ENTER, KeyEvent.KEYCODE_BUTTON_START -> "choose"
            KeyEvent.KEYCODE_BUTTON_X -> "menu"
            // v1.16.2：Y は設定を開く
            KeyEvent.KEYCODE_BUTTON_Y -> { if (event.repeatCount == 0 && !settingsMenuOpen) { SettingsActivity.open(this, null, SettingsActivity.ORIGIN_CART); overridePendingTransition(0, 0) }; return true }
            KeyEvent.KEYCODE_BUTTON_L1, KeyEvent.KEYCODE_BUTTON_L2 -> "tab_prev" // L2・R2 でも「すべて・GB・GBC・GBA」を切り替える（v1.11.12）
            KeyEvent.KEYCODE_BUTTON_R1, KeyEvent.KEYCODE_BUTTON_R2 -> "tab_next"
            KeyEvent.KEYCODE_BUTTON_SELECT -> "settings"
            // v1.16.2：コントローラーの B（戻る）ではアプリを閉じない（画面の「戻る」操作のときだけ閉じる）
            // v1.16.10：ここの分岐にも padBackGuard を入れる。前は onBackPressed と Godot の終了だけに
            // ガードがあり、設定やゲームのメニューを B で閉じた直後に棚が開き直すと、その B の残り
            // （離す・繰り返し）がここに届いて ACTION_BACK → アプリ終了、になっていた
            // v1.16.11：padBackGuard は「最後のパッドキーから 1.5 秒」を見るが、B が「戻る」のキー
            // そのもので届くコントローラーでは fromPad にならず印が付かないので、時間がたつと
            // 素通りしていた。端末自身の「戻る」(仮想デバイス) のときだけ閉じるようにする
            KeyEvent.KEYCODE_BACK, KeyEvent.KEYCODE_ESCAPE -> { if (!padBackGuard() && MenuKeys.isSystemBack(event)) finishWith(ACTION_BACK); return true }
            else -> return true
        }
        if (event.repeatCount > 0 && cmd != "left" && cmd != "right") return true
        fragment?.command(cmd)
        return true
    }

    private fun padKeyFor(event: KeyEvent): Int = runCatching { MenuKeys.menuPadKey(this, event) }.getOrDefault(event.keyCode)

    // ---- Godot から（GodotFragment がこの画面に知らせる） ----
    override fun getActivity(): Activity = this
    override fun getGodot(): Godot? = fragment?.godot

    /** Godot が終わろうとした（戻るボタンなど）：一覧に戻る */
    override fun onGodotForceQuit(instance: Godot) {
        runOnUiThread { if (!padBackGuard()) finishWith(ACTION_BACK) }
    }

    @Deprecated("Deprecated in Java")
    override fun onBackPressed() {
        if (!padBackGuard()) finishWith(ACTION_BACK)
    }

    /*
     * v1.16.8：コントローラーの B（戻る）ではアプリを閉じない。
     * ゲームのメニュー（X）を B で閉じたあと、その B がこの画面に「戻る」として届き、アプリごと閉じることがあった。
     * コントローラーのボタンを押した直後（1.5 秒）と、この画面を開いた直後（1 秒）の「戻る」は使わない
     */
    private var lastPadKeyAt = 0L
    private val openedAt = android.os.SystemClock.uptimeMillis()
    private fun padBackGuard(): Boolean {
        val now = android.os.SystemClock.uptimeMillis()
        // 個別メニューを B で閉じた直後も、その B の残りを「戻る」にしない（メニューを閉じた時刻を見る）
        return now - lastPadKeyAt < 1500 || now - openedAt < 1000 || now - gameMenuClosedAt < 1500
    }

    override fun onDestroy() {
        super.onDestroy()
        labelExec.shutdownNow()
        // Godot は 1 つのプロセスで 1 回しか動かせないので、閉じたらこのプロセスを終える（アプリ本体は別のプロセス）
        if (isFinishing) Handler(Looper.getMainLooper()).post { Process.killProcess(Process.myPid()) }
    }

    companion object {
        const val EXTRA_GAMES = "games"
        const val EXTRA_TABS = "tabs" // タブの構成（コレクションモードのときはコレクション名の並び。JSON）
        const val EXTRA_START_FILTER = "start_filter" // 開くときの絞り込み（戻ってきたときの復元用）
        const val EXTRA_START_GAME = "start_game"     // 開くときに真ん中に置くゲーム（ROM のファイル名）
        const val RESULT_ACTION = "action"
        const val RESULT_ROM = "rom"
        const val RESULT_FILTER = "filter" // 選んだときに効いていた絞り込み（一覧の画面が復元に使う）
        const val ACTION_PLAY = "play"
        const val ACTION_NET = "net"
        const val ACTION_LINK = "link"
        const val RESULT_PARTNERS = "partners"
        const val ACTION_SETTINGS = "settings"
        const val RESULT_ITEM = "item"
        const val ACTION_BACK = "back"

        /**
         * ラベル：本物のラベルだけ（無ければ null で、名前のラベル）。v1.11.6
         * 前はボックスアート・前回遊んだ画面も貼っていて、一度遊ぶとラベルの代わりに前回の画面が出ていた。
         * ボックスアートはシンプルなメニューで使う
         * 自分で選んだラベルがあれば、自動で取ってきたものより先に使う
         */
        fun labelFor(store: RomStore, name: String): File? =
            BoxArt.labelUserFile(store, name).takeIf { it.exists() } ?: BoxArt.labelFile(store, name).takeIf { it.exists() }

        /** この端末で Godot の画面を使えるか（Godot は arm64-v8a だけ入れている） */
        fun supported(): Boolean = Build.SUPPORTED_ABIS.firstOrNull() == "arm64-v8a"

        /** 一覧を JSON のファイルにして、画面を開く Intent を作る。
         * startFilter / startGame を渡すと、その絞り込みで、そのゲームを真ん中にして開く（戻ってきたときの復元用） */
        fun intent(context: Context, store: RomStore, lib: android.content.SharedPreferences, roms: List<RomStore.RomEntry>,
                   startFilter: String? = null, startGame: String? = null): Intent {
            val arr = JSONArray()
            for (e in roms) {
                val platform = when (Library.platformOf(store, e)) { 0 -> "GBA"; 1 -> "GBC"; else -> "GB" }
                val label = labelFor(store, e.name)
                val color = CartColors.colorFor(store, lib, e)
                arr.put(JSONObject()
                    .put("name", (if (e.name in Library.favorites(lib)) "★ " else "") + store.displayTitleNoExt(e.name)) // お気に入りは ★。名前は表示名（無ければファイル名）
                    .put("platform", platform)
                    .put("color_id", color.id)
                    // 専用メッシュの無い色 (ピンク等) を Godot 側が標準の殻に色掛けして出すための色そのもの
                    .put("color_argb", color.front)
                    .put("label_path", label?.absolutePath ?: "")
                    .put("fav", e.name in Library.favorites(lib))
                    // コレクションモードの棚の絞り込み用（入っているコレクションの絞り込み id の並び）
                    .put("cols", JSONArray(Library.collectionsOf(lib, e.name).map { "col:$it" }))
                    .put("id", e.name))
            }
            val f = File(context.cacheDir, "cart3d_games.json")
            f.writeText(arr.toString())
            val intent = Intent(context, CartMenuActivity::class.java).putExtra(EXTRA_GAMES, f.absolutePath)
            // タブの構成：コレクションモード（Library.collectionsTabMode：コレクションがあり、
            // かつ歯車の絞り込みが特定のコレクションを指している）のときだけ、棚のタブは
            // コレクション名だけにする（標準のタブは全部隠す）。歯車が「コレクションで
            // 絞り込まない」のときは、コレクションがあっても標準モードにする（一覧・ボックスと
            // 同じ正）。標準モードでは棚は今までどおり自分でタブを作る
            val cols = if (Library.collectionsTabMode(lib)) Library.collections(lib) else emptyList()
            val tabsJson = JSONObject()
                .put("mode", if (cols.isNotEmpty()) "collections" else "standard")
                .put("tabs", JSONArray().apply {
                    for (c in cols) put(JSONObject().put("id", "col:" + c.id).put("name", c.name))
                })
            intent.putExtra(EXTRA_TABS, tabsJson.toString())
            if (startFilter != null) intent.putExtra(EXTRA_START_FILTER, startFilter)
            if (startGame != null) intent.putExtra(EXTRA_START_GAME, startGame)
            return intent
        }
    }
}
