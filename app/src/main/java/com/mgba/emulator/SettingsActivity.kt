package com.mgba.emulator

import android.content.Context
import android.content.Intent
import android.content.SharedPreferences
import android.os.Bundle
import android.text.InputType
import android.view.KeyEvent
import android.view.Menu
import android.view.MenuItem
import android.view.View
import android.view.ViewGroup
import android.widget.Toast
import androidx.activity.result.IntentSenderRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.fragment.app.Fragment
import androidx.fragment.app.FragmentManager
import androidx.preference.EditTextPreference
import androidx.preference.ListPreference
import androidx.preference.Preference
import androidx.preference.PreferenceFragmentCompat
import androidx.preference.SwitchPreferenceCompat
import java.util.concurrent.Executors

/**
 * 設定画面。
 *   EXTRA_ROM なし : 共通の設定
 *   EXTRA_ROM あり : そのゲームだけの設定
 */
class SettingsActivity : AppCompatActivity(), androidx.preference.PreferenceFragmentCompat.OnPreferenceStartScreenCallback {
    /** コントローラーの ◯・✕ を、設定に合わせて決定・キャンセルにする */
    override fun dispatchKeyEvent(event: KeyEvent): Boolean = super.dispatchKeyEvent(MenuKeys.translated(this, event))


    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        OledBlack.apply(this) // 有機EL の本当の黒（夜の面だけ・setContentView より前）
        setContentView(R.layout.activity_settings)
        // v1.16.10：ほかの画面（メニュー・3D の棚・ゲーム画面）と同じく、上下の帯は隠したままにする。
        // 前はこの画面だけ帯が出ていたので、メニューから開く／閉じるたびに帯が出入りして画面が一瞬乱れていた
        SystemBars.hide(this)
        val toolbar = findViewById<com.google.android.material.appbar.MaterialToolbar>(R.id.toolbar)
        setSupportActionBar(toolbar)
        supportActionBar?.setDisplayHomeAsUpEnabled(true)
        toolbar.setNavigationOnClickListener { onBackPressedDispatcher.onBackPressed() }
        BatteryIndicator.inToolbar(this, toolbar) // バッテリー残量（全てのメニューで共用）
        // 分類の画面から戻ったら、題名を戻す
        supportFragmentManager.addOnBackStackChangedListener {
            if (supportFragmentManager.backStackEntryCount == 0) title = baseTitle
            syncPreviewPanel()
        }
        // 表示設定の画面に入・出に合わせて、2 つ目の画面のプレビューを出し分ける
        supportFragmentManager.registerFragmentLifecycleCallbacks(object : FragmentManager.FragmentLifecycleCallbacks() {
            override fun onFragmentResumed(fm: FragmentManager, f: Fragment) {
                if (f.id == R.id.container) syncPreviewPanel()
            }
        }, false)

        val rom = intent.getStringExtra(EXTRA_ROM)
        // 分類の指定つきで開かれたときは、ルート画面の onViewCreated が pendingScreenKey を
        // 消費してその分類を開く（設定内検索の移動と同じ仕掛け）
        if (savedInstanceState == null && rom == null) {
            intent.getStringExtra(EXTRA_SCREEN)?.let { pendingScreenKey = it }
        }
        // ゲームの設定は、ゲームの名前を副題に（長い名前・長い言語でも題名が切れないように）
        title = getString(R.string.settings_title)
        if (rom != null) supportActionBar?.subtitle = RomStore(this).displayTitleNoExt(rom)
        baseTitle = title
        if (savedInstanceState == null) {
            val f = if (rom == null) GlobalSettingsFragment() else GameSettingsFragment().apply {
                arguments = Bundle().apply { putString(EXTRA_ROM, rom) }
            }
            supportFragmentManager.beginTransaction().replace(R.id.container, f).commit()
        }
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (hasFocus) SystemBars.hide(this)
    }

    private var baseTitle: CharSequence? = null

    /** 直前に入っていた分類のキー。分類から戻ったとき、その分類の行に選択を戻すために使う */
    var lastEnteredScreenKey: String? = null

    /** 設定内検索で選ばれた項目のキー。開いた先のフラグメントが、その行まで寄せるために使う */
    var pendingFocusKey: String? = null

    /** 設定内検索で開く分類のキー（ルート画面がまだ戻っていないときに使う予備） */
    var pendingScreenKey: String? = null

    /** ツールバーのメニュー（設定内検索） */
    override fun onCreateOptionsMenu(menu: Menu): Boolean {
        menuInflater.inflate(R.menu.settings, menu)
        return true
    }

    override fun onOptionsItemSelected(item: MenuItem): Boolean {
        if (item.itemId == R.id.action_settings_search) {
            SettingsSearch.show(this)
            return true
        }
        return super.onOptionsItemSelected(item)
    }

    /**
     * 設定内検索の結果へ移動する。
     *   ゲームごとの設定は1画面だけなので、今のフラグメントへ寄せるだけ。
     *   共通の設定は、項目のある分類を開き直してから、その分類のフラグメントに寄せさせる
     *   （寄せる処理はフラグメント側の consumePendingFocus が pendingFocusKey を見て行う）。
     */
    fun navigateToSetting(entry: SettingsSearch.Entry) {
        val destScreen = if (entry.isScreen) entry.key else entry.screenKey
        pendingFocusKey = if (entry.isScreen) null else entry.key
        if (intent.getStringExtra(EXTRA_ROM) != null) {
            (supportFragmentManager.findFragmentById(R.id.container) as? GameSettingsFragment)?.consumePendingFocus()
            return
        }
        val current = supportFragmentManager.findFragmentById(R.id.container) as? GlobalSettingsFragment
        val currentRoot = current?.arguments?.getString(androidx.preference.PreferenceFragmentCompat.ARG_PREFERENCE_ROOT)
        if (destScreen == currentRoot) {
            current?.consumePendingFocus()
            return
        }
        // いったん分類の一覧へ戻す（戻った先のルート画面は作り直され、onViewCreated が呼ばれる）
        if (supportFragmentManager.backStackEntryCount > 0) {
            supportFragmentManager.popBackStack(null, FragmentManager.POP_BACK_STACK_INCLUSIVE)
        }
        if (destScreen == null) return // ルート画面の項目：戻った先が pendingFocusKey を消費する
        val root = supportFragmentManager.findFragmentById(R.id.container) as? GlobalSettingsFragment
        val screen = root?.findPreference<Preference>(destScreen) as? androidx.preference.PreferenceScreen
        if (root != null && screen != null) {
            // 分類の行を押したときと同じ入口（onPreferenceStartScreen）で開く
            onPreferenceStartScreen(root, screen)
        } else {
            // ルート画面がまだ戻っていない場合は、戻った先の onViewCreated に任せる
            pendingScreenKey = destScreen
        }
    }

    /** 分類（映像・音声・入力など）を押したら、その分類の画面を開く（RetroArch の設定と同じ） */
    override fun onPreferenceStartScreen(caller: androidx.preference.PreferenceFragmentCompat, pref: androidx.preference.PreferenceScreen): Boolean {
        lastEnteredScreenKey = pref.key
        val f = GlobalSettingsFragment().apply {
            arguments = Bundle().apply { putString(androidx.preference.PreferenceFragmentCompat.ARG_PREFERENCE_ROOT, pref.key) }
        }
        supportFragmentManager.beginTransaction().replace(R.id.container, f).addToBackStack(pref.key).commit()
        title = pref.title
        return true
    }

    /**
     * 設定を開いた元のメニュー（list = シンプル、box = ボックスアート、cart = カートリッジ、game = ゲーム中）。
     * メニュー専門の項目は、そのメニューから開いたときだけ出すために使う。
     * 指定が無いときは、今のメニューの見た目から決める
     */
    val settingsOrigin: String by lazy {
        intent.getStringExtra(EXTRA_ORIGIN) ?: when (runCatching { GameConfig.globalPrefs(this).getString("libraryStyle", "list") }.getOrNull()) {
            "cart" -> ORIGIN_CART
            "box" -> ORIGIN_BOX
            else -> ORIGIN_LIST
        }
    }

    // ---------- 2 つ目の画面の設定プレビュー（表示設定の画面を開いている間だけ） ----------

    private var previewPanel: SettingsPreviewPanel? = null
    private var previewResumed = false
    private val previewPrefsListener = SharedPreferences.OnSharedPreferenceChangeListener { _, _ ->
        previewPanel?.refresh()
    }

    override fun onResume() {
        super.onResume()
        previewResumed = true
        val g = GameConfig.globalPrefs(this)
        g.registerOnSharedPreferenceChangeListener(previewPrefsListener)
        intent.getStringExtra(EXTRA_ROM)?.let { rom ->
            runCatching {
                GameConfig.gamePrefs(this, RomStore(this), rom)
                    .registerOnSharedPreferenceChangeListener(previewPrefsListener)
            }
        }
        syncPreviewPanel()
    }

    override fun onPause() {
        previewResumed = false
        val g = GameConfig.globalPrefs(this)
        g.unregisterOnSharedPreferenceChangeListener(previewPrefsListener)
        intent.getStringExtra(EXTRA_ROM)?.let { rom ->
            runCatching {
                GameConfig.gamePrefs(this, RomStore(this), rom)
                    .unregisterOnSharedPreferenceChangeListener(previewPrefsListener)
            }
        }
        previewPanel?.stop()
        previewPanel = null
        super.onPause()
    }

    /** プレビューを出す・作り直す（前面に出ている間だけ。出す条件はパネル側が決める） */
    private fun syncPreviewPanel() {
        if (!previewResumed) return
        if (previewPanel == null) {
            val g = GameConfig.globalPrefs(this)
            previewPanel = SettingsPreviewPanel(
                this,
                chosenDisplayId = { runCatching { g.getString("panelDisplay", "auto") }.getOrNull()?.toIntOrNull() ?: -1 },
                enabled = { runCatching { g.getBoolean("secondScreenPanel", true) }.getOrDefault(true) },
                spec = { currentPreviewSpec() },
            ).also { it.start() }
        } else {
            previewPanel?.refresh()
        }
    }

    /**
     * 今開いているのが表示設定の画面なら、そのプレビューの控えを返す。
     * 対象は、共通設定では「映像」「画面の枠とパッド」「ドライバー」の 3 画面、
     * ゲームごとの設定ではその画面全体（表示の項目が混ざっているため）。
     * それ以外（分類の一覧・ほかの分類・設定ダイアログ等）では null（出さない）。
     */
    private fun currentPreviewSpec(): SettingsPreviewSpec? {
        val f = supportFragmentManager.findFragmentById(R.id.container) ?: return null
        return when (f) {
            is GameSettingsFragment ->
                SettingsPreviewSpecBuilder.build(this, true, intent.getStringExtra(EXTRA_ROM))
            is GlobalSettingsFragment -> {
                val root = f.arguments?.getString(PreferenceFragmentCompat.ARG_PREFERENCE_ROOT)
                if (root == "scr_video" || root == "scr_overlay" || root == "scr_drivers") {
                    SettingsPreviewSpecBuilder.build(this, false, null)
                } else null
            }
            else -> null
        }
    }

    companion object {
        const val EXTRA_ROM = "rom"
        const val EXTRA_ORIGIN = "origin"
        /** 開きたい分類の画面キー（prefs_global.xml のキー）。同期の失敗の案内から直行するために使う */
        const val EXTRA_SCREEN = "screen"
        const val ORIGIN_LIST = "list"
        const val ORIGIN_BOX = "box"
        const val ORIGIN_CART = "cart"
        const val ORIGIN_GAME = "game"

        fun open(context: Context, romName: String?, origin: String? = null) {
            context.startActivity(Intent(context, SettingsActivity::class.java).apply {
                if (romName != null) putExtra(EXTRA_ROM, romName)
                if (origin != null) putExtra(EXTRA_ORIGIN, origin)
            })
        }

        /** 共通の設定を、指定した分類の画面で開く */
        fun openScreen(context: Context, screenKey: String) {
            context.startActivity(Intent(context, SettingsActivity::class.java)
                .putExtra(EXTRA_SCREEN, screenKey))
        }
    }
}

/**
 * コントローラー接続時だけ、設定の一覧で最初の表示後に 1 行へ選択を入れる共通処理。
 * 開いた直後も、分類から戻った直後も、どこにも選択が無く（ボタンや十字キーを
 * 1 回押して初めて選択が出る）状態を直すためのもの。
 * preferredKey があればその行（分類から戻ったときは、その分類の行）、無ければ先頭の行を選ぶ。
 * 既に目的の行が選択を持っているときは何もしない。タッチのみのときも何もしない。
 */
private fun androidx.preference.PreferenceFragmentCompat.armSettingsInitialFocus(preferredKey: String?) {
    val rv = listView ?: return
    rv.viewTreeObserver.addOnGlobalLayoutListener(object : android.view.ViewTreeObserver.OnGlobalLayoutListener {
        override fun onGlobalLayout() {
            val act = activity ?: return
            if (!MenuKeys.controllerConnected(act)) {
                rv.viewTreeObserver.removeOnGlobalLayoutListener(this)
                return
            }
            val adapter = rv.adapter as? androidx.preference.PreferenceGroupAdapter ?: return
            if (adapter.itemCount == 0) return // 行がまだ並んでいない間は外さずに待つ
            var pos = 0
            if (preferredKey != null) {
                for (i in 0 until adapter.itemCount) {
                    if (adapter.getItem(i)?.key == preferredKey) { pos = i; break }
                }
            }
            // 既に目的の行が選択を持っているときだけ何もしない。
            // 一覧そのもの（RecyclerView 自身）が選択を持っている状態や、先頭の行に
            // 勝手に入った状態は「選択がある」扱いにしない（目的の行へ寄せる）
            val focusedChild = rv.focusedChild
            if (focusedChild != null && rv.getChildAdapterPosition(focusedChild) == pos) {
                rv.viewTreeObserver.removeOnGlobalLayoutListener(this)
                return
            }
            rv.viewTreeObserver.removeOnGlobalLayoutListener(this)
            rv.scrollToPosition(pos)
            // スクロール先の行はレイアウトが終わるまで存在しないので、行が出るまで数フレーム待つ
            rv.postOnAnimation(object : Runnable {
                private var tries = 0
                override fun run() {
                    val holder = rv.findViewHolderForAdapterPosition(pos)
                    if (holder != null) {
                        holder.itemView.requestFocusFromTouch()
                        holder.itemView.requestFocus()
                    } else if (++tries < 10) {
                        rv.postOnAnimation(this)
                    }
                }
            })
        }
    })
}

/**
 * 指定したキーの行まで寄せる（設定内検索の移動と、項目ごとのリセット後の復帰で共用）。
 * 行が今の画面に無ければ false（呼び出し側は印を消さない）。
 * 選択を入れるのはコントローラー接続時だけ（armSettingsInitialFocus と同じ。タッチでは寄せるだけ）
 */
fun androidx.preference.PreferenceFragmentCompat.scrollToSettingsKey(key: String): Boolean {
    val rv = listView ?: return false
    val adapter = rv.adapter as? androidx.preference.PreferenceGroupAdapter ?: return false
    var pos = -1
    for (i in 0 until adapter.itemCount) {
        if (adapter.getItem(i)?.key == key) { pos = i; break }
    }
    if (pos < 0) return false
    rv.scrollToPosition(pos)
    // スクロール先の行はレイアウトが終わるまで存在しないので、行が出るまで数フレーム待つ
    rv.postOnAnimation(object : Runnable {
        private var tries = 0
        override fun run() {
            val holder = rv.findViewHolderForAdapterPosition(pos)
            if (holder != null) {
                val act = activity
                if (act != null && MenuKeys.controllerConnected(act)) {
                    holder.itemView.requestFocusFromTouch()
                    holder.itemView.requestFocus()
                }
            } else if (++tries < 10) {
                rv.postOnAnimation(this)
            }
        }
    })
    return true
}

/** 設定内検索で選ばれた項目（SettingsActivity.pendingFocusKey）があれば、その行へ寄せて印を消す */
fun androidx.preference.PreferenceFragmentCompat.consumePendingFocus() {
    val act = activity as? SettingsActivity ?: return
    val key = act.pendingFocusKey ?: return
    if (scrollToSettingsKey(key)) act.pendingFocusKey = null
}

/**
 * 設定の行の長押しで、その項目だけを初期値へ戻せるようにする（項目16）。
 * 対象の判定は SettingsItemReset.isResettable（値を持ち、戻しても残すものでない項目だけ）。
 * 行の使い回しに合わせて、子ビューが付くたびに長押しを受け付ける
 */
fun androidx.preference.PreferenceFragmentCompat.armSettingsItemReset(onReset: (androidx.preference.Preference) -> Unit) {
    val rv = listView ?: return
    rv.addOnChildAttachStateChangeListener(object : androidx.recyclerview.widget.RecyclerView.OnChildAttachStateChangeListener {
        override fun onChildViewAttachedToWindow(view: View) {
            view.setOnLongClickListener {
                val pos = rv.getChildAdapterPosition(view)
                val adapter = rv.adapter as? androidx.preference.PreferenceGroupAdapter ?: return@setOnLongClickListener false
                if (pos < 0) return@setOnLongClickListener false
                val pref = adapter.getItem(pos) ?: return@setOnLongClickListener false
                if (!SettingsItemReset.isResettable(pref)) return@setOnLongClickListener false
                onReset(pref)
                true
            }
        }

        override fun onChildViewDetachedFromWindow(view: View) {}
    })
}

/**
 * 項目ごとのリセットの確認と実行（全てリセットと同じダイアログの形）。
 * 実行は保存値を消すだけ（SettingsItemReset.reset）。そのあと reload が画面を作り直し、
 * 表示も読み側の値も初回起動と同じ初期値になる
 */
fun androidx.preference.PreferenceFragmentCompat.confirmSettingsItemReset(
    pref: androidx.preference.Preference,
    reload: (String) -> Unit,
) {
    val ctx = requireContext()
    PadDialog(ctx)
        .setTitle(pref.title ?: pref.key ?: "")
        .setMessage(R.string.settings_reset_item_msg)
        .setNegativeButton(android.R.string.cancel, null)
        .setPositiveButton(R.string.reset_do) { _, _ ->
            val key = pref.key ?: return@setPositiveButton
            preferenceManager.sharedPreferences?.let { SettingsItemReset.reset(it, key) }
            Toast.makeText(ctx, R.string.reset_done, Toast.LENGTH_SHORT).show()
            reload(key)
        }
        .show()
}

/** 共通の設定 */
class GlobalSettingsFragment : PreferenceFragmentCompat() {
    private lateinit var store: RomStore
    private var biosTarget: RomStore.Bios? = null
    private val io = Executors.newSingleThreadExecutor()

    override fun onViewCreated(view: android.view.View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)
        // コントローラー接続時：開いた直後から 1 行に選択がある状態にする。
        // 一番上の画面では、直前に入っていた分類の行へ戻す（無ければ先頭の行）
        val rootKey = arguments?.getString(androidx.preference.PreferenceFragmentCompat.ARG_PREFERENCE_ROOT)
        val preferred = if (rootKey == null) (activity as? SettingsActivity)?.lastEnteredScreenKey else null
        armSettingsInitialFocus(preferred)
        // 設定内検索で開く分類が残っていれば開く（ルート画面だけ。開いた先が項目の行まで寄せる）
        val act = activity as? SettingsActivity
        val sk = act?.pendingScreenKey
        if (rootKey == null && sk != null) {
            act?.pendingScreenKey = null
            (findPreference<Preference>(sk) as? androidx.preference.PreferenceScreen)?.let { act?.onPreferenceStartScreen(this, it) }
        }
        consumePendingFocus()
        // 項目ごとの初期値戻し（長押し）
        armSettingsItemReset { p -> confirmSettingsItemReset(p) { k -> reloadAfterItemReset(k) } }
    }

    /** 項目ごとのリセットのあと：同じ分類の画面を作り直し、戻した項目の行へ寄せる */
    private fun reloadAfterItemReset(key: String) {
        onCreatePreferences(null, arguments?.getString(androidx.preference.PreferenceFragmentCompat.ARG_PREFERENCE_ROOT))
        // 作り直しで全ての副題が XML の既定へ戻るため、同期行の副題（同期中を含む）
        // ごと、現在の状態へ合わせ直す（これが無いと、次の通知か onResume まで
        // 副題が消えたままになる）
        updateSummaries()
        scrollToSettingsKey(key)
        // ウィジェットの表示モードを戻したときは、普通に変えたときと同じく置いてある
        // ウィジェットへ反映する（リセットは保存値を消すだけで、反映は行われないため。
        // 保存値は消し終わっているので、反映は次の描画タイミングにずらす）
        if (key == "widgetMode") view?.post { RecentGamesWidget.refresh(requireContext()) }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        // ファイルを選んでいる間に画面が作り直されても（回転など）、どの BIOS の欄から開いたか忘れないように
        savedInstanceState?.getString("biosTarget")?.let { name ->
            biosTarget = runCatching { RomStore.Bios.valueOf(name) }.getOrNull()
        }
        // フォルダ選択の受け口（キー方式）：選んでいる間に画面が作り直されても、選んだフォルダが届くように
        folderPicker.restorePending(savedInstanceState)
        folderPicker.on("otherSaves", onPicked = { uri, _ ->
            val ctx = requireContext().applicationContext
            OtherSaves.chooseMode(requireContext(), uri) {
                if (isAdded) updateSummaries()
                if (OtherSaves.folder(ctx) != null) io.execute {
                    val n = OtherSaves.scan(ctx)
                    activity?.runOnUiThread {
                        Toast.makeText(ctx, ctx.getString(R.string.other_save_scanned, n), Toast.LENGTH_LONG).show()
                        if (isAdded) updateSummaries()
                    }
                }
            }
        })
        folderPicker.on("romFolder", onPicked = { uri, _ ->
            store.setRomFolder(uri)
            val ctx = requireContext().applicationContext
            io.execute {
                val n = store.scanRomFolder()
                activity?.runOnUiThread {
                    Toast.makeText(ctx, ctx.getString(R.string.folder_scanned, n), Toast.LENGTH_LONG).show()
                    if (isAdded) updateSummaries()
                }
            }
        })
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        biosTarget?.let { outState.putString("biosTarget", it.name) }
        folderPicker.savePending(outState) // フォルダを選んでいる最中の再生成で、選択が消えないように
    }

    override fun onDestroy() {
        io.shutdown() // 画面（分類ごとにも作られる）を開くたびに糸が残らないように
        super.onDestroy()
    }

    private val pickBios = registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        val b = biosTarget ?: return@registerForActivityResult
        if (uri != null) {
            val ok = store.importBios(b, uri)
            // v1.16.4：大きさが違うときは、何を入れればよいかを機種ごとに出す（SGB はスーパーファミコンのカートリッジの ROM ではなく、ゲームボーイ側の起動 ROM）
            if (!ok) {
                PadDialog(requireContext()).setTitle(R.string.bios_failed_title)
                    .setMessage(getString(if (b == RomStore.Bios.SGB) R.string.bios_failed_sgb else R.string.bios_failed_size, b.sizes.joinToString("・") { "$it" }))
                    .setPositiveButton(android.R.string.ok, null).show()
            } else Toast.makeText(requireContext(), R.string.bios_set, Toast.LENGTH_LONG).show()
            updateSummaries()
            // SGB の起動 ROM を入れたら、ゲームボーイのソフトをスーパーゲームボーイで動かすかを聞く（設定 → ゲーム → 「ゲームボーイのソフトを動かす機種」と同じ）
            if (ok && b == RomStore.Bios.SGB) {
                val g = GameConfig.globalPrefs(requireContext())
                if (runCatching { g.getString("gbDefaultModel", "CGB") }.getOrNull() != "SGB") PadDialog(requireContext())
                    .setTitle(R.string.sgb_use_title)
                    .setMessage(getString(R.string.sgb_use_msg, getString(R.string.pg_scr_core_title) + " → " + getString(R.string.pg_gbDefaultModel_title),
                        getString(R.string.pgm_gbModel_title)))
                    .setPositiveButton(R.string.sgb_use_yes) { _, _ ->
                        g.edit().putString("gbDefaultModel", "SGB").apply()
                        findPreference<androidx.preference.ListPreference>("gbDefaultModel")?.value = "SGB"
                    }
                    .setNegativeButton(R.string.sgb_use_no, null).show()
            }
        }
    }

    /** 再許可の出し直しは 1 回まで（失敗を繰り返して画面がループしないように） */
    private var cloudAuthRetryUsed = false

    // 同期先の使用量（項目14）の取得済み印（二重取得の防止。節を開くたびに取り直す）
    private var cloudUsageLoaded = false
    private var nasUsageLoaded = false

    /** 同期する分類の全フォルダ（まとめ行の数え上げ用。配線の対応表と同じ並び） */
    private val syncCategoryFolders = listOf(
        SyncState.FOLDER_SAVES, SyncState.FOLDER_STATES, SyncState.FOLDER_SETTINGS,
        SyncExtra.FOLDER_CHEATS, SyncExtra.FOLDER_PLUGINS
    )

    /** サインインの結果の受け止め方（段1・段2・再許可で共用）。終わったら最初の同期を始める */
    private fun onCloudSignInResult(r: CloudSync.SignInResult) {
        val ctx = requireContext()
        when (r) {
            CloudSync.SignInResult.OK -> {
                Toast.makeText(ctx, R.string.cloud_signed_in, Toast.LENGTH_SHORT).show()
                cloudAuthRetryUsed = false
                updateSummaries()
                startCloudSync()
            }
            CloudSync.SignInResult.NOT_REGISTERED -> {
                setCloudStatusSummary()
                PadDialog(ctx)
                    .setTitle(R.string.cloud_account_title)
                    .setMessage(R.string.cloud_not_registered)
                    .setPositiveButton(android.R.string.ok, null)
                    .show()
            }
            is CloudSync.SignInResult.FAILED -> {
                if (r.code > 0) Toast.makeText(ctx, getString(R.string.cloud_signin_failed, r.code), Toast.LENGTH_LONG).show()
                else Toast.makeText(ctx, R.string.cloud_signin_failed_plain, Toast.LENGTH_LONG).show()
                updateSummaries()
            }
            CloudSync.SignInResult.CANCELLED -> Unit
        }
    }

    /** 許可の画面（段2）を出すための口。開けなかったら専用の文で知らせる */
    private val launchCloudResolution: (android.app.PendingIntent) -> Unit = { pi ->
        runCatching { cloudResolution.launch(IntentSenderRequest.Builder(pi.intentSender).build()) }
            .onFailure {
                android.util.Log.e("mGBA", "許可の画面を開けませんでした", it)
                if (isAdded) Toast.makeText(requireContext(), R.string.cloud_signin_failed_plain, Toast.LENGTH_LONG).show()
            }
    }

    /** 段2（許可の画面）から戻ったとき */
    private val cloudResolution = registerForActivityResult(ActivityResultContracts.StartIntentSenderForResult()) { res ->
        if (!isAdded) return@registerForActivityResult
        CloudSync.onResolutionResult(requireContext(), res.resultCode, res.data, launchCloudResolution) { r ->
            if (isAdded) onCloudSignInResult(r)
        }
    }

    /** 段1（アカウント選択）から戻ったとき。選ばれたら段2へ進む */
    private val cloudAccountChooser = registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { res ->
        if (!isAdded) return@registerForActivityResult
        if (res.resultCode != android.app.Activity.RESULT_OK) return@registerForActivityResult // 選ばなかった＝何もしない
        val name = res.data?.getStringExtra(android.accounts.AccountManager.KEY_ACCOUNT_NAME)?.trim().orEmpty()
        val type = res.data?.getStringExtra(android.accounts.AccountManager.KEY_ACCOUNT_TYPE)
            ?.takeIf { it.isNotBlank() } ?: "com.google"
        val account = if (name.isEmpty()) null else android.accounts.Account(name, type)
        CloudSync.authorize(requireContext(), account, launchCloudResolution) { r ->
            if (isAdded) onCloudSignInResult(r)
        }
    }

    /** サインインの開始（段1のアカウント選択から。選択画面が無い端末では段2から始める） */
    private fun startCloudSignIn() {
        val ctx = requireContext()
        val chooser = CloudSync.accountChooserIntent()
        if (chooser == null || runCatching { cloudAccountChooser.launch(chooser) }.isFailure) {
            CloudSync.authorize(ctx, null, launchCloudResolution) { r ->
                if (isAdded) onCloudSignInResult(r)
            }
        }
    }

    /** 設定のバックアップをファイルへ書き出す（SAF で保存先を決める） */
    private val exportSettingsBackup = registerForActivityResult(ActivityResultContracts.CreateDocument("application/json")) { uri ->
        if (uri != null) {
            val ctx = requireContext().applicationContext
            io.execute {
                val ok = runCatching {
                    val text = SettingsBackup.buildText(ctx)
                    ctx.contentResolver.openOutputStream(uri)?.use { it.write(text.toByteArray(Charsets.UTF_8)) }
                        ?: throw java.io.IOException("no stream")
                }.isSuccess
                activity?.runOnUiThread {
                    Toast.makeText(ctx, if (ok) R.string.sb_exported else R.string.sb_export_failed, Toast.LENGTH_LONG).show()
                }
            }
        }
    }

    /** 設定のバックアップをファイルから読み込む。全体を検証してから、確認を出して適用する */
    private val importSettingsBackup = registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) {
            val ctx = requireContext().applicationContext
            io.execute {
                val result = runCatching {
                    val bytes = ctx.contentResolver.openInputStream(uri)?.use { input ->
                        val out = java.io.ByteArrayOutputStream()
                        val buf = ByteArray(64 * 1024)
                        var total = 0
                        while (true) {
                            val n = input.read(buf)
                            if (n < 0) break
                            total += n
                            if (total > SettingsBackup.MAX_BYTES) throw java.io.IOException("too large")
                            out.write(buf, 0, n)
                        }
                        out.toByteArray()
                    } ?: throw java.io.IOException("no stream")
                    SettingsBackup.decode(bytes.toString(Charsets.UTF_8))
                }.getOrElse { SettingsBackup.Result.NotBackup }
                activity?.runOnUiThread {
                    if (!isAdded) return@runOnUiThread
                    when (result) {
                        is SettingsBackup.Result.Ok -> confirmRestoreSettings(result.parsed)
                        SettingsBackup.Result.NewerVersion -> Toast.makeText(ctx, R.string.sb_newer, Toast.LENGTH_LONG).show()
                        SettingsBackup.Result.NotBackup -> Toast.makeText(ctx, R.string.sb_failed, Toast.LENGTH_LONG).show()
                    }
                }
            }
        }
    }

    /** 復元の確認（対象範囲と、再起動で全部反映されることを明記する）。適用は裏で */
    private fun confirmRestoreSettings(parsed: SettingsBackup.Parsed) {
        val ctx = requireContext()
        val date = parsed.created.takeIf { it > 0 }?.let {
            java.text.DateFormat.getDateTimeInstance(java.text.DateFormat.MEDIUM, java.text.DateFormat.SHORT).format(java.util.Date(it))
        } ?: "?"
        PadDialog(ctx)
            .setTitle(R.string.sb_confirm_title)
            .setMessage(getString(R.string.sb_confirm_msg, date, parsed.appVersion.ifEmpty { "?" }))
            .setNegativeButton(android.R.string.cancel, null)
            .setPositiveButton(R.string.sb_restore) { _, _ ->
                val appCtx = ctx.applicationContext
                io.execute {
                    val ok = runCatching { SettingsBackup.apply(appCtx, parsed) }.getOrDefault(false)
                    activity?.runOnUiThread {
                        Toast.makeText(appCtx, if (ok) R.string.sb_done else R.string.sb_failed, Toast.LENGTH_LONG).show()
                        if (ok) {
                            // 復元は保存先へ直接書き込むため、項目を普通に変えたときの
                            // 変更リスナーは走らない。画面を作り直す前に、ウィジェットの
                            // 表示モードと同期の時刻予約を復元後の値へ合わせ直す
                            RecentGamesWidget.refresh(appCtx)
                            runCatching { SyncSchedule.apply(appCtx) }
                            activity?.recreate()
                        }
                    }
                }
            }
            .show()
    }

    /** 手動の同期を始めて、終わったら結果を知らせる（許可の画面が要れば、許可を取り直してから同期をやり直す） */
    private fun startCloudSync() {
        // モバイル通信（携帯回線）のときは、警告で確認してから始める。
        // 画面が無いときは、モバイル通信でないと判定できた場合だけ進める（安全側）
        val act = activity
        if (act == null) {
            val ctx0 = context ?: return
            if (SyncMeta.cellularState(ctx0) != false) return
            startCloudSyncAfterMobileCheck()
            return
        }
        SyncUi.confirmMobileIfNeeded(act) { if (isAdded) startCloudSyncAfterMobileCheck() }
    }

    private fun startCloudSyncAfterMobileCheck() {
        // 初回の同期先は、先に同期するものを選んでもらう（OK されたら同期を始める）
        val act = activity
        if (act != null && SyncUi.presentFirstSetupIfNeeded(act, SyncState.BACKEND_CLOUD) { if (isAdded) startCloudSyncAfterMobileCheck() }) return
        val ctx = requireContext().applicationContext
        Toast.makeText(ctx, R.string.cloud_syncing, Toast.LENGTH_SHORT).show()
        CloudSync.syncNow(ctx) { ok ->
            if (!isAdded) return@syncNow
            if (ok) Toast.makeText(ctx, R.string.cloud_done, Toast.LENGTH_SHORT).show()
            else {
                Toast.makeText(ctx, R.string.cloud_failed, Toast.LENGTH_LONG).show()
                // 同期の裏で「許可の画面が要る」状態になっていたら、許可を取り直す（成功したら同期をやり直す）
                if (CloudSync.authResolutionPending && !cloudAuthRetryUsed) {
                    cloudAuthRetryUsed = true
                    CloudSync.authResolutionPending = false
                    val account = CloudSync.accountEmail(requireContext())?.takeIf { '@' in it }
                        ?.let { android.accounts.Account(it, "com.google") }
                    CloudSync.authorize(requireContext(), account, launchCloudResolution) { r ->
                        if (isAdded) onCloudSignInResult(r)
                    }
                }
            }
            updateSummaries()
            // 手動同期の後は、成否によらず競合と失敗を知らせる（成功のときだけ
            // 競合を出すと、一部失敗の実行で残った競合に気付けない）
            activity?.let {
                SyncUi.presentConflictsIfAny(it)
                SyncUi.presentFailureIfAny(it)
            }
        }
    }

    /**
     * 同期の記録の初期化（この端末側の記録だけを落とす）。
     * 合意時刻・競合の控え・分かれた合意・名前変更の待ち行列・消したゲームの
     * 猶予・端末名の控え・同期の記録を、そのバックエンド分だけ消す。
     * 初回判定の印（承認・完了）も消すので、その同期先は初回扱いに戻り、
     * 次の同期の前に初回設定の画面が出る。
     * 同期先のファイルと端末側の実ファイル、接続設定（アカウント・サーバー・
     * フォルダの登録）は消さない。次回の同期は「合意記録が無い」状態から
     * 始まるため、時刻がほぼ同じで中身が違うファイルは競合として残る。
     */
    private fun confirmSyncReset(backends: List<String>, providers: List<String>) {
        val ctx = requireContext()
        PadDialog(ctx)
            .setTitle(R.string.sync_reset_title)
            .setMessage(R.string.sync_reset_confirm)
            .setNegativeButton(android.R.string.cancel, null)
            .setPositiveButton(R.string.sync_reset_title) { _, _ ->
                val app = ctx.applicationContext
                for (b in backends) {
                    SyncState.clearBackendState(app, b)
                    SyncRename.clearQueue(app, b)
                    SyncGrace.clearDeparted(app, b)
                    SyncExtra.clearSyncedShots(app, b)
                    SyncLog.clearBackend(app, b)
                    // 初回判定の印も消し、その同期先を初回扱いに戻す
                    SyncFirstSetup.clearDestination(app, b)
                }
                for (p in providers) SyncMeta.clearProvider(app, p)
                Toast.makeText(app, R.string.sync_reset_done, Toast.LENGTH_SHORT).show()
                if (isAdded) updateSummaries()
            }
            .show()
    }

    /** 初回の復元の案内（項目11。クラウド）：確認してから、進み具合を出しつつ受け切る */
    private fun startCloudRestore() {
        val ctx = requireContext()
        PadDialog(ctx)
            .setTitle(R.string.sync_restore_cloud_title)
            .setMessage(R.string.sync_restore_confirm)
            .setNegativeButton(android.R.string.cancel, null)
            .setPositiveButton(R.string.sync_restore_cloud_title) { _, _ ->
                if (!isAdded) return@setPositiveButton
                showRestoreProgress(R.string.sync_restore_running_title) { done, finish ->
                    CloudSync.restoreAll(requireContext().applicationContext, { p ->
                        done(p.done, p.total)
                    }) { result ->
                        finish()
                        if (isAdded) {
                            updateSummaries()
                            showRestoreDone(result)
                        }
                    }
                }
            }
            .show()
    }

    /** 初回の復元の案内（項目11。NAS。クラウドと同じ流れ） */
    private fun startNasRestore() {
        val ctx = requireContext()
        PadDialog(ctx)
            .setTitle(R.string.sync_restore_nas_title)
            .setMessage(R.string.sync_restore_confirm)
            .setNegativeButton(android.R.string.cancel, null)
            .setPositiveButton(R.string.sync_restore_nas_title) { _, _ ->
                if (!isAdded) return@setPositiveButton
                showRestoreProgress(R.string.sync_restore_running_title) { done, finish ->
                    NasSync.restoreAll(requireContext().applicationContext, { p ->
                        done(p.done, p.total)
                    }) { result ->
                        finish()
                        if (isAdded) {
                            updateSummaries()
                            showRestoreDone(result)
                        }
                    }
                }
            }
            .show()
    }

    /** 復元の進み具合の窓（取り消し不可。呼び出し側が finish で閉じて結果の窓へ） */
    private fun showRestoreProgress(titleRes: Int, start: ((Int, Int) -> Unit, () -> Unit) -> Unit) {
        val ctx = requireContext()
        val bar = android.widget.ProgressBar(ctx, null, android.R.attr.progressBarStyleHorizontal)
        bar.isIndeterminate = true
        val count = android.widget.TextView(ctx)
        val pad = (20 * ctx.resources.displayMetrics.density).toInt()
        val box = android.widget.LinearLayout(ctx).apply {
            orientation = android.widget.LinearLayout.VERTICAL
            setPadding(pad, pad / 2, pad, 0)
            addView(bar)
            addView(count)
        }
        val dialog = PadDialog(ctx)
            .setTitle(titleRes)
            .setView(box)
            .create()
        dialog.setCancelable(false)
        dialog.setCanceledOnTouchOutside(false)
        dialog.show()
        start({ doneCount, totalCount ->
            if (!isAdded) return@start
            if (totalCount > 0) {
                bar.isIndeterminate = false
                bar.max = totalCount
                bar.progress = doneCount
            }
            count.text = getString(R.string.sync_restore_progress, doneCount, totalCount)
        }, {
            if (dialog.isShowing) dialog.dismiss()
        })
    }

    /** 復元の結果（受けた件数と大きさ。失敗・0件も明示する） */
    private fun showRestoreDone(result: SyncMeta.RestoreResult) {
        val ctx = requireContext()
        val message = when {
            !result.ok -> getString(R.string.sync_restore_failed)
            result.files == 0 -> getString(R.string.sync_restore_none)
            else -> getString(R.string.sync_restore_done, result.files, android.text.format.Formatter.formatFileSize(ctx, result.bytes))
        }
        PadDialog(ctx)
            .setTitle(R.string.sync_restore_cloud_title)
            .setMessage(message)
            .setPositiveButton(android.R.string.ok, null)
            .show()
    }

    /** アカウント欄の副題（サインイン中はアドレス、未登録のときはその旨） */
    private fun setCloudStatusSummary() {
        val ctx = requireContext()
        // 自動同期は起動直後だけ（タイミングの選択は効かないため、副題も実際の動きに合わせる）
        findPreference<androidx.preference.SwitchPreferenceCompat>("cloudAuto")?.summary =
            getString(R.string.sync_auto_summary_launch)
        findPreference<Preference>("cloudAccount")?.summary =
            if (CloudSync.status(ctx) == CloudSync.STATUS_NOT_REGISTERED) getString(R.string.cloud_not_registered_short)
            else CloudSync.accountEmail(ctx) ?: getString(R.string.cloud_signed_out)
        // 「同期するもの」のまとめ行：入っている分類の数を出す
        findPreference<Preference>("cloudSyncItems")?.summary = getString(R.string.sync_items_count,
            syncCategoryFolders.count { CloudSync.syncCategory(ctx, it) }, syncCategoryFolders.size)
        // アカウント欄の直下の接続表示：サインイン（認可）できているかどうかを出す（表示だけの行）
        findPreference<Preference>("cloudStatus")?.summary =
            if (CloudSync.isSignedIn(ctx)) getString(R.string.sync_connected)
            else getString(R.string.nas_not_connected)
        findPreference<Preference>("cloudSyncNow")?.summary =
            // 同期が走っている間は、進み具合（あと何件・いまのファイル）を出す（項目19）
            SyncProgress.summaryLine(ctx, SyncState.BACKEND_CLOUD) ?:
            ((CloudSync.lastSync(ctx).takeIf { it > 0 }?.let {
                getString(R.string.cloud_last, java.text.DateFormat.getDateTimeInstance(java.text.DateFormat.MEDIUM, java.text.DateFormat.SHORT).format(java.util.Date(it)))
            } ?: getString(R.string.cloud_never)) +
                // 前回が失敗なら、その旨も出す（項目2：状態は時刻だけでは分からないため）
                (if (CloudSync.status(ctx) == CloudSync.STATUS_FAILED) "\n" + getString(R.string.sync_status_failed) else "") +
                // 最後に更新した端末が分かれば、その端末名も出す（項目8）
                (SyncMeta.lastDevice(ctx, SyncMeta.PROVIDER_CLOUD)?.let { "\n" + getString(R.string.sync_last_device, it) } ?: "") +
                // この端末だけ一時停止中なら、その旨も出す（項目21）
                (if (CloudSync.paused(ctx)) "\n" + getString(R.string.sync_paused_note) else "") +
                // 時刻の大きなずれがあれば注意を出す（項目34。比べ方の規則自体は変えない）
                (CloudSync.skewMs(ctx).takeIf { it != 0L }?.let {
                    "\n" + getString(R.string.sync_skew_notice, kotlin.math.abs(it) / 60000L)
                } ?: "") +
                // 容量不足で止めた記録が前回の成功より新しければ、その旨も出す（項目38）
                (SyncState.spaceBlock(ctx, SyncState.BACKEND_CLOUD)?.takeIf { it.time > CloudSync.lastSync(ctx) }?.let { b ->
                    "\n" + getString(R.string.sync_space_blocked,
                        android.text.format.Formatter.formatShortFileSize(ctx, b.needed),
                        android.text.format.Formatter.formatShortFileSize(ctx, b.free))
                } ?: ""))
        // 復元の入口は、サインイン済みなら常に出す（端末側にファイルがある
        // 状態でも、同期先から受け直す操作として使えるように。復元自体は
        // 端末側が新しいファイルを押しつぶさない）
        findPreference<Preference>("cloudRestore")?.isVisible =
            CloudSync.isSignedIn(ctx)
        // アカウントの切り替え待ちの知らせは、待ちがあるときだけ出す（項目47）
        // アカウント未確定の保留だけのときは、切り替え先が表示できないため出さない
        findPreference<Preference>("cloudAccountSwitch")?.isVisible =
            CloudAccounts.pendingFrom(ctx) != null
        // 同期先の使用量（項目14）：裏で取って副題へ。取れなければその旨を出す
        // （クラウドの節が開かれているときだけ取りに行く）
        if (!cloudUsageLoaded && findPreference<Preference>("cloudUsage") != null) {
            cloudUsageLoaded = true
            findPreference<Preference>("cloudUsage")?.summary = getString(R.string.sync_usage_loading)
            CloudSync.usage(ctx) { u ->
                if (!isAdded) return@usage
                findPreference<Preference>("cloudUsage")?.summary =
                    u?.let {
                        getString(R.string.sync_usage_value,
                            android.text.format.Formatter.formatShortFileSize(requireContext(), it.second), it.first)
                    } ?: getString(R.string.sync_usage_unknown)
            }
        }
    }

    // ---- NAS サーバー一覧ダイアログの状態（開いている間だけ使う） ----

    private var nasListDialog: androidx.appcompat.app.AlertDialog? = null
    private var nasDiscovery: NasDiscovery.Session? = null
    private var nasDiscovered = LinkedHashMap<String, NasDiscovery.Found>()
    private var nasListAdapter: NasServerAdapter? = null
    private var nasListStatus: android.widget.TextView? = null
    private var nasScanDone = false
    private var nasConnecting = false

    // ---- NAS フォルダ選びダイアログの状態（開いている間だけ使う） ----
    private var nasFolderDialog: androidx.appcompat.app.AlertDialog? = null
    private var nasFolderAdapter: NasFolderAdapter? = null
    private var nasFolderStatus: android.widget.TextView? = null
    private var nasFolderPath = ""
    private var nasFolderLoading = false

    /** 認証ポップアップで接続できたら、フォルダ選びを開き直す先のパス（無ければ null） */
    private var nasFolderReopenPath: String? = null

    /** フォルダ選びの 1 行の動き（このフォルダにする／上へ／中へ） */
    private enum class NasFolderAction { USE, UP, INTO }

    /** フォルダ選びの 1 行分（[path] はその行が指す先のパス） */
    private data class NasFolderRow(val label: String, val sub: String?, val action: NasFolderAction, val path: String)

    private inner class NasFolderAdapter : android.widget.BaseAdapter() {
        var rows: List<NasFolderRow> = emptyList()

        override fun getCount(): Int = rows.size
        override fun getItem(position: Int): Any? = rows.getOrNull(position)
        override fun getItemId(position: Int): Long = position.toLong()

        override fun getView(position: Int, convertView: View?, parent: ViewGroup?): View {
            val ctx = parent?.context ?: requireContext()
            val density = ctx.resources.displayMetrics.density
            fun dp(v: Int) = (v * density).toInt()
            val line = android.widget.LinearLayout(ctx).apply {
                orientation = android.widget.LinearLayout.HORIZONTAL
                gravity = android.view.Gravity.CENTER_VERTICAL
                setPadding(dp(20), dp(12), dp(16), dp(12))
                layoutParams = android.widget.AbsListView.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
                )
            }
            val row = rows[position]
            val texts = android.widget.LinearLayout(ctx).apply {
                orientation = android.widget.LinearLayout.VERTICAL
                layoutParams = android.widget.LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
                addView(android.widget.TextView(ctx).apply {
                    text = row.label
                    textSize = 16f
                })
                if (row.sub != null) addView(android.widget.TextView(ctx).apply {
                    text = row.sub
                    textSize = 12f
                    alpha = 0.6f
                })
            }
            line.addView(texts)
            return line
        }
    }

    /** 一覧の 1 行分（接続先には名前の右にチェックが付く） */
    private data class NasServerRow(val host: String, val label: String, val sub: String?, val checked: Boolean)

    private inner class NasServerAdapter : android.widget.BaseAdapter() {
        var rows: List<NasServerRow> = emptyList()

        /** 末尾の 1 行は「サーバーを追加」 */
        override fun getCount(): Int = rows.size + 1
        override fun getItem(position: Int): Any? = rows.getOrNull(position)
        override fun getItemId(position: Int): Long = position.toLong()

        override fun getView(position: Int, convertView: View?, parent: ViewGroup?): View {
            val ctx = parent?.context ?: requireContext()
            val density = ctx.resources.displayMetrics.density
            fun dp(v: Int) = (v * density).toInt()
            val line = android.widget.LinearLayout(ctx).apply {
                orientation = android.widget.LinearLayout.HORIZONTAL
                gravity = android.view.Gravity.CENTER_VERTICAL
                setPadding(dp(20), dp(12), dp(16), dp(12))
                layoutParams = android.widget.AbsListView.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
                )
            }
            if (position >= rows.size) {
                line.addView(android.widget.TextView(ctx).apply {
                    text = getString(R.string.nas_add_server_title)
                    textSize = 16f
                })
                return line
            }
            val row = rows[position]
            val texts = android.widget.LinearLayout(ctx).apply {
                orientation = android.widget.LinearLayout.VERTICAL
                layoutParams = android.widget.LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
                addView(android.widget.TextView(ctx).apply {
                    text = row.label
                    textSize = 16f
                })
                if (row.sub != null) addView(android.widget.TextView(ctx).apply {
                    text = row.sub
                    textSize = 12f
                    alpha = 0.6f
                })
            }
            line.addView(texts)
            if (row.checked) line.addView(android.widget.TextView(ctx).apply {
                text = "✓"
                textSize = 20f
            })
            return line
        }
    }

    /** 一覧の行を作る：覚えたサーバーと、発見したサーバーを重ならないように並べる */
    private fun buildNasServerRows(): List<NasServerRow> {
        val ctx = requireContext()
        val connected = NasSync.connectedServer(ctx)
        val saved = NasSync.savedServers(ctx)
        val savedKeys = saved.map { it.lowercase() }.toSet()
        val discoveredByName = nasDiscovered.values.associateBy { it.name.lowercase() }
        val rows = ArrayList<NasServerRow>()
        for (host in saved) {
            // 発見で名前とアドレスの両方が分かったサーバーは、名前で覚えた行に寄せる
            val found = nasDiscovered[host.lowercase()] ?: discoveredByName[host.lowercase()]
            val label = found?.name ?: NasSync.displayLabel(ctx, host)
            rows += NasServerRow(host, label, host.takeIf { it != label }, connected?.equals(host, ignoreCase = true) == true)
        }
        for ((key, found) in nasDiscovered) {
            if (key in savedKeys) continue
            if (found.name.lowercase() in savedKeys) continue
            rows += NasServerRow(found.host, found.name, found.host, connected?.equals(found.host, ignoreCase = true) == true)
        }
        return rows
    }

    private fun refreshNasServerList() {
        val adapter = nasListAdapter ?: return
        adapter.rows = buildNasServerRows()
        adapter.notifyDataSetChanged()
        updateNasListStatus()
    }

    /** 一覧の上の状態表示（接続中／検索中／見つからない／それ以外は出さない） */
    private fun updateNasListStatus() {
        val status = nasListStatus ?: return
        val adapter = nasListAdapter ?: return
        when {
            nasConnecting -> {
                status.text = getString(R.string.nas_testing)
                status.visibility = View.VISIBLE
            }
            !nasScanDone -> {
                status.text = getString(R.string.nas_searching_servers)
                status.visibility = View.VISIBLE
            }
            adapter.rows.isEmpty() -> {
                status.text = getString(R.string.nas_no_servers_found)
                status.visibility = View.VISIBLE
            }
            else -> status.visibility = View.GONE
        }
    }

    /**
     * 一覧でタップされたサーバーへの接続（Duo の LAN と同じ作法）：資格情報を先に
     * 入れさせず、自動の順序でそのまま入れるか試す。成功したらそのサーバーが接続先に
     * なり、チェックが移る。認証を求められたときだけ、一覧を閉じてその場で入力
     * ポップアップを開く。失敗してもチェックは動かない。
     */
    private fun startNasServerConnect(host: String) {
        val ctx = requireContext().applicationContext
        nasConnecting = true
        updateNasListStatus()
        if (nasListDialog == null) Toast.makeText(ctx, R.string.nas_testing, Toast.LENGTH_SHORT).show()
        io.execute {
            val r = NasSync.connectAndSelect(ctx, host)
            activity?.runOnUiThread {
                if (!isAdded) return@runOnUiThread
                nasConnecting = false
                when {
                    r.ok -> {
                        Toast.makeText(ctx, R.string.nas_test_ok, Toast.LENGTH_LONG).show()
                        refreshNasServerList()
                        updateSummaries()
                    }
                    r.kind == NasSync.FailureKind.AUTH -> {
                        nasListDialog?.dismiss()
                        showNasAuthDialog(host)
                    }
                    else -> {
                        Toast.makeText(ctx, nasFailureText(r), Toast.LENGTH_LONG).show()
                        updateNasListStatus()
                    }
                }
            }
        }
    }

    /**
     * 認証を求められたときだけ開く、ユーザー名とパスワードの入力ポップアップ（Duo の認証
     * ダイアログと同じ）。「接続」で入力した資格情報で試し、成功したら暗号化ストアへ残り、
     * そのサーバーが接続先になる。また認証で弾かれたら、入力したユーザー名を残して
     * ポップアップを開き直す（Duo と同じ）。キャンセルでは何も保存しない。
     */
    private fun showNasAuthDialog(host: String, prefillUser: String? = null) {
        val ctx = requireContext()
        val density = ctx.resources.displayMetrics.density
        fun dp(v: Int) = (v * density).toInt()
        val userInput = android.widget.EditText(ctx).apply {
            inputType = InputType.TYPE_CLASS_TEXT
            hint = getString(R.string.nas_user_title)
            setText(prefillUser ?: NasSync.savedUsernameFor(ctx, host))
            setSelection(text.length)
        }
        val passInput = android.widget.EditText(ctx).apply {
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD
            hint = getString(R.string.nas_password_title)
        }
        val container = android.widget.LinearLayout(ctx).apply {
            orientation = android.widget.LinearLayout.VERTICAL
            setPadding(dp(20), dp(8), dp(20), 0)
            addView(userInput)
            addView(passInput)
            addView(android.widget.TextView(ctx).apply {
                text = getString(R.string.nas_auth_saved_note)
                setPadding(0, dp(8), 0, 0)
            })
        }
        PadDialog(ctx)
            .setTitle(R.string.nas_auth_title)
            .setMessage(R.string.nas_auth_required)
            .setView(container)
            .setPositiveButton(R.string.nas_connect_title) { _, _ ->
                val user = userInput.text.toString()
                val pass = passInput.text.toString()
                if (user.isNotBlank()) startNasConnectWithCredentials(host, user, pass)
            }
            .setNegativeButton(android.R.string.cancel, null)
            .show()
    }

    /** ポップアップで入力された資格情報での接続（裏で。成功・失敗とも種類別に知らせる） */
    private fun startNasConnectWithCredentials(host: String, userRaw: String, password: String) {
        val ctx = requireContext().applicationContext
        Toast.makeText(ctx, R.string.nas_testing, Toast.LENGTH_SHORT).show()
        io.execute {
            val r = NasSync.connectWithCredentialsTo(ctx, host, userRaw, password)
            activity?.runOnUiThread {
                if (!isAdded) return@runOnUiThread
                when {
                    r.ok -> {
                        Toast.makeText(ctx, R.string.nas_test_ok, Toast.LENGTH_LONG).show()
                        updateSummaries()
                        // フォルダ選びの途中で認証を挟んだ場合は、選びの続きを開き直す
                        nasFolderReopenPath?.let { p ->
                            nasFolderReopenPath = null
                            showNasFolderPickerAt(p)
                        }
                    }
                    r.kind == NasSync.FailureKind.AUTH -> {
                        Toast.makeText(ctx, R.string.nas_err_auth, Toast.LENGTH_LONG).show()
                        showNasAuthDialog(host, prefillUser = userRaw)
                    }
                    else -> Toast.makeText(ctx, nasFailureText(r), Toast.LENGTH_LONG).show()
                }
            }
        }
    }

    /**
     * サーバーの一覧（Duo の LAN サーバー一覧と同じ役目）。開くと LAN 上のサーバーを
     * 自動で探して表示し、覚えたサーバーも同じ一覧に出る。タップすると接続を試し、
     * 成功したらそのサーバーが接続先になって名前の右にチェックが付く。
     * 末尾の「サーバーを追加」からは、探せなかったサーバーを名前・アドレスで足せる。
     */
    private fun showNasServerPicker() {
        val ctx = requireContext()
        val density = ctx.resources.displayMetrics.density
        fun dp(v: Int) = (v * density).toInt()
        nasDiscovered = LinkedHashMap()
        nasScanDone = false
        nasConnecting = false
        val status = android.widget.TextView(ctx).apply {
            setPadding(dp(20), dp(12), dp(20), dp(4))
            textSize = 14f
        }
        val list = android.widget.ListView(ctx)
        val container = android.widget.LinearLayout(ctx).apply {
            orientation = android.widget.LinearLayout.VERTICAL
            addView(status)
            addView(list)
        }
        val adapter = NasServerAdapter()
        list.adapter = adapter
        nasListStatus = status
        nasListAdapter = adapter
        list.setOnItemClickListener { _, _, position, _ ->
            if (nasConnecting) return@setOnItemClickListener
            if (position >= adapter.rows.size) {
                nasListDialog?.dismiss()
                showNasAddServer()
            } else {
                startNasServerConnect(adapter.rows[position].host)
            }
        }
        val dialog = PadDialog(ctx)
            .setTitle(R.string.nas_servers_title)
            .setView(container)
            .setNegativeButton(android.R.string.cancel, null)
            .show()
        nasListDialog = dialog
        refreshNasServerList()
        nasDiscovery = NasDiscovery.start(ctx,
            onFound = { found ->
                activity?.runOnUiThread {
                    if (!isAdded || nasListDialog !== dialog) return@runOnUiThread
                    nasDiscovered[found.host.lowercase()] = found
                    // 発見で分かった名前は覚えておく（設定画面の状態表示でも名前で出すため）
                    NasSync.setDisplayName(ctx, found.host, found.name)
                    refreshNasServerList()
                }
            },
            onScanFinished = {
                activity?.runOnUiThread {
                    if (!isAdded || nasListDialog !== dialog) return@runOnUiThread
                    nasScanDone = true
                    updateNasListStatus()
                }
            })
        dialog.setOnDismissListener {
            nasDiscovery?.stop()
            nasDiscovery = null
            if (nasListDialog === dialog) {
                nasListDialog = null
                nasListAdapter = null
                nasListStatus = null
            }
        }
    }

    /** サーバーを名前・アドレスで追加する（追加できたら、そのままタップと同じ接続の流れに入る） */
    private fun showNasAddServer() {
        val ctx = requireContext()
        val input = android.widget.EditText(ctx).apply {
            inputType = InputType.TYPE_CLASS_TEXT
            hint = getString(R.string.nas_server_title)
        }
        PadDialog(ctx)
            .setTitle(R.string.nas_add_server_title)
            .setView(input)
            .setPositiveButton(android.R.string.ok) { _, _ ->
                val host = NasSync.addServer(ctx, input.text.toString())
                if (host == null) {
                    Toast.makeText(ctx, R.string.nas_server_invalid, Toast.LENGTH_LONG).show()
                } else {
                    startNasServerConnect(host)
                }
            }
            .setNegativeButton(android.R.string.cancel, null)
            .show()
    }

    /** 覚えたサーバーを消す（Duo と同じく、選んだあと確認を挟む。資格情報も一緒に消える） */
    private fun showNasRemoveServer() {
        val ctx = requireContext()
        val servers = NasSync.savedServers(ctx)
        if (servers.isEmpty()) return
        PadDialog(ctx)
            .setTitle(R.string.nas_remove_server_title)
            .setItems(servers.toTypedArray()) { _, which ->
                val host = servers[which]
                PadDialog(ctx)
                    .setTitle(R.string.nas_remove_server_title)
                    .setMessage(getString(R.string.nas_remove_server_confirm, host))
                    .setPositiveButton(R.string.nas_remove_title) { _, _ ->
                        NasSync.removeServer(ctx, host)
                        updateSummaries()
                    }
                    .setNegativeButton(android.R.string.cancel, null)
                    .show()
            }
            .setNegativeButton(android.R.string.cancel, null)
            .show()
    }

    /**
     * 同期先フォルダ選び。接続先のサーバーの共有を一覧し、タップで中へ進み、
     * 「このフォルダにする」でその直下に mgba フォルダを用意して同期先に決める。
     * 決めた先は手入力のパス（nasPath）と同じ置き場所に書くので、手入力で
     * 動いている構成はそのまま壊れない。開けなければ理由をダイアログで出す
     * （無言で失敗しない）。認証が要るときは、接続のときと
     * 同じ入力ポップアップへ渡し、成功したら選びの続きを開き直す
     */
    private fun showNasFolderPicker() {
        val ctx = requireContext()
        if (NasSync.server(ctx).isBlank()) {
            PadDialog(ctx)
                .setTitle(R.string.nas_folder_title)
                .setMessage(R.string.nas_need_server)
                .setPositiveButton(android.R.string.ok, null)
                .show()
            return
        }
        showNasFolderPickerAt("")
    }

    /** フォルダ選びを [path] の階層から開く（認証のあとの開き直しにも使う） */
    private fun showNasFolderPickerAt(path: String) {
        val ctx = requireContext()
        val density = ctx.resources.displayMetrics.density
        fun dp(v: Int) = (v * density).toInt()
        nasFolderPath = path
        val status = android.widget.TextView(ctx).apply {
            setPadding(dp(20), dp(12), dp(20), dp(4))
            textSize = 14f
        }
        val list = android.widget.ListView(ctx)
        val container = android.widget.LinearLayout(ctx).apply {
            orientation = android.widget.LinearLayout.VERTICAL
            addView(status)
            addView(list)
        }
        val adapter = NasFolderAdapter()
        list.adapter = adapter
        nasFolderStatus = status
        nasFolderAdapter = adapter
        list.setOnItemClickListener { _, _, position, _ ->
            if (nasFolderLoading) return@setOnItemClickListener
            val row = adapter.rows.getOrNull(position) ?: return@setOnItemClickListener
            when (row.action) {
                NasFolderAction.USE -> chooseNasFolder(row.path)
                NasFolderAction.UP, NasFolderAction.INTO -> {
                    nasFolderPath = row.path
                    loadNasFolderLevel()
                }
            }
        }
        val dialog = PadDialog(ctx)
            .setTitle(R.string.nas_folder_choose)
            .setView(container)
            .setNegativeButton(android.R.string.cancel, null)
            .show()
        nasFolderDialog = dialog
        dialog.setOnDismissListener {
            if (nasFolderDialog === dialog) {
                nasFolderDialog = null
                nasFolderAdapter = null
                nasFolderStatus = null
            }
        }
        loadNasFolderLevel()
    }

    /** フォルダ選びの行を作る：フォルダの中では先頭に「このフォルダにする」と「上のフォルダ」 */
    private fun buildNasFolderRows(folders: List<String>): List<NasFolderRow> {
        val rows = ArrayList<NasFolderRow>()
        val here = nasFolderPath
        if (here.isNotBlank()) {
            rows += NasFolderRow(getString(R.string.nas_folder_use_here), here, NasFolderAction.USE, here)
            rows += NasFolderRow(getString(R.string.nas_folder_parent), null, NasFolderAction.UP,
                here.substringBeforeLast('/', ""))
        }
        for (name in folders) {
            val child = if (here.isBlank()) name else "$here/$name"
            rows += NasFolderRow(name, null, NasFolderAction.INTO, child)
        }
        return rows
    }

    /** フォルダ選びの上の状態表示（読み込み中／フォルダが無いときだけ出す） */
    private fun updateNasFolderStatus(empty: Boolean) {
        val status = nasFolderStatus ?: return
        when {
            nasFolderLoading -> {
                status.text = getString(R.string.nas_folder_loading)
                status.visibility = View.VISIBLE
            }
            empty -> {
                status.text = getString(R.string.nas_folder_empty)
                status.visibility = View.VISIBLE
            }
            else -> status.visibility = View.GONE
        }
    }

    /** いまの階層のフォルダを裏で取りに行き、一覧へ反映する */
    private fun loadNasFolderLevel() {
        val dialog = nasFolderDialog ?: return
        val ctx = requireContext().applicationContext
        val path = nasFolderPath
        nasFolderLoading = true
        nasFolderAdapter?.rows = emptyList()
        nasFolderAdapter?.notifyDataSetChanged()
        updateNasFolderStatus(empty = false)
        dialog.setTitle(if (path.isBlank()) getString(R.string.nas_folder_choose) else path)
        io.execute {
            val r = NasSync.listFolders(ctx, path)
            activity?.runOnUiThread {
                if (!isAdded || nasFolderDialog !== dialog) return@runOnUiThread
                nasFolderLoading = false
                if (r.ok) {
                    nasFolderAdapter?.rows = buildNasFolderRows(r.folders)
                    nasFolderAdapter?.notifyDataSetChanged()
                    updateNasFolderStatus(empty = r.folders.isEmpty())
                } else {
                    dialog.dismiss()
                    if (r.kind == NasSync.FailureKind.AUTH) {
                        // どの階層で求められても、資格情報の入力へ渡して続きを開き直す
                        nasFolderReopenPath = path
                        showNasAuthDialog(NasSync.server(ctx))
                    } else {
                        showNasFolderFailure(r.kind, r.ntStatus)
                    }
                }
            }
        }
    }

    /** 「このフォルダにする」：直下に mgba フォルダを用意し、同期先に決める */
    private fun chooseNasFolder(basePath: String) {
        val dialog = nasFolderDialog ?: return
        val ctx = requireContext().applicationContext
        nasFolderLoading = true
        updateNasFolderStatus(empty = false)
        io.execute {
            val r = NasSync.useFolder(ctx, basePath)
            activity?.runOnUiThread {
                if (!isAdded) return@runOnUiThread
                nasFolderLoading = false
                if (nasFolderDialog === dialog) dialog.dismiss()
                if (r.ok) {
                    // 手入力欄の表示も新しいパスに合わせる（同じ prefs_v2 の nasPath）
                    findPreference<EditTextPreference>("nasPath")?.text = r.path
                    Toast.makeText(ctx, getString(R.string.nas_folder_done, r.path ?: ""), Toast.LENGTH_LONG).show()
                    updateSummaries()
                } else if (r.kind == NasSync.FailureKind.AUTH) {
                    // mgba フォルダを用意する段階で認証が要るときも、閲覧のときと
                    // 同じく資格情報の入力へ渡し、成功したら選びを開き直す
                    nasFolderReopenPath = basePath
                    showNasAuthDialog(NasSync.server(requireContext()))
                } else {
                    showNasFolderFailure(r.kind, r.ntStatus)
                }
            }
        }
    }

    /** フォルダが開けなかった・作れなかった理由を出す（無言で失敗しない） */
    private fun showNasFolderFailure(kind: NasSync.FailureKind?, ntStatus: Int?) {
        val ctx = requireContext()
        PadDialog(ctx)
            .setTitle(R.string.nas_folder_title)
            .setMessage(nasFailureText(NasSync.TestResult(false, kind, ntStatus)))
            .setPositiveButton(android.R.string.ok, null)
            .show()
    }

    /** NAS の手動同期（クラウドと同じ知らせ方。失敗は種類別に出す） */
    private fun startNasSync() {
        // モバイル通信（携帯回線）のときは、警告で確認してから始める。
        // 画面が無いときは、モバイル通信でないと判定できた場合だけ進める（安全側）
        val act = activity
        if (act == null) {
            val ctx0 = context ?: return
            if (SyncMeta.cellularState(ctx0) != false) return
            startNasSyncAfterMobileCheck()
            return
        }
        SyncUi.confirmMobileIfNeeded(act) { if (isAdded) startNasSyncAfterMobileCheck() }
    }

    private fun startNasSyncAfterMobileCheck() {
        // 初回の同期先は、先に同期するものを選んでもらう（OK されたら同期を始める）
        val act = activity
        if (act != null && SyncUi.presentFirstSetupIfNeeded(act, SyncState.BACKEND_NAS) { if (isAdded) startNasSyncAfterMobileCheck() }) return
        val ctx = requireContext().applicationContext
        Toast.makeText(ctx, R.string.cloud_syncing, Toast.LENGTH_SHORT).show()
        NasSync.syncNow(ctx) { r ->
            if (!isAdded) return@syncNow
            if (r.ok) Toast.makeText(ctx, R.string.cloud_done, Toast.LENGTH_SHORT).show()
            else Toast.makeText(ctx, nasFailureText(r), Toast.LENGTH_LONG).show()
            updateSummaries()
            // 手動同期の後は、成否によらず競合と失敗を知らせる（クラウドと同じ）
            activity?.let {
                SyncUi.presentConflictsIfAny(it)
                SyncUi.presentFailureIfAny(it)
            }
        }
    }

    /** アプリの更新：前回のチェックの日時と結果（項目4。Updater の記録を読むだけ。
     *  チェックが結論を出すたびに Updater から知らされるので、その場でも直る） */
    private fun setUpdateStatusSummary() {
        val pref = findPreference<Preference>("updateLastCheck") ?: return
        val ctx = context ?: return
        val last = Updater.lastCheck(ctx)
        pref.summary = if (last.at <= 0L) getString(R.string.update_last_none)
        else {
            val date = java.text.DateFormat.getDateTimeInstance(java.text.DateFormat.MEDIUM, java.text.DateFormat.SHORT).format(java.util.Date(last.at))
            val result = when (last.result) {
                Updater.CHECK_AVAILABLE -> getString(R.string.update_last_available, last.number)
                Updater.CHECK_FAILED -> getString(R.string.update_failed, last.error)
                else -> getString(R.string.update_latest, Updater.versionLabel)
            }
            date + "\n" + result
        }
    }
    private val updateCheckListener: () -> Unit = { setUpdateStatusSummary() }

    /** NAS の失敗を表示用の文にする（到達できない／認証／見つからない／その他＋ステータス） */
    private fun nasFailureText(r: NasSync.TestResult): String = when (r.kind) {
        NasSync.FailureKind.UNREACHABLE -> getString(R.string.nas_err_unreachable)
        NasSync.FailureKind.AUTH -> getString(R.string.nas_err_auth)
        NasSync.FailureKind.NOT_FOUND -> getString(R.string.nas_err_notfound)
        else -> if (r.ntStatus != null) getString(R.string.nas_err_failed_code, r.ntStatus)
        else getString(R.string.nas_err_failed)
    }

    /** NAS のサーバー欄・状態欄と「いますぐ同期」の副題（クラウドの setCloudStatusSummary と同じ作り） */
    private fun setNasStatusSummary() {
        val ctx = requireContext()
        findPreference<Preference>("nasServers")?.summary =
            NasSync.server(ctx).takeIf { it.isNotBlank() }?.let { NasSync.displayLabel(ctx, it) }
                ?: getString(R.string.nas_not_set)
        findPreference<Preference>("nasRemoveServer")?.isVisible = NasSync.savedServers(ctx).isNotEmpty()
        // 「同期するフォルダ」の副題：いまの同期先パス（フォルダ選び・手入力のどちらで決めても同じ置き場所）
        findPreference<Preference>("nasFolder")?.summary =
            NasSync.remotePath(ctx).takeIf { it.isNotBlank() } ?: getString(R.string.nas_not_set)
        // 自動同期の副題は実際の動き（起動直後だけ）に合わせる（クラウドと同じ）
        findPreference<androidx.preference.SwitchPreferenceCompat>("nasAuto")?.summary =
            getString(R.string.sync_auto_summary_launch)
        // 「同期するもの」のまとめ行：入っている分類の数を出す
        findPreference<Preference>("nasSyncItems")?.summary = getString(R.string.sync_items_count,
            syncCategoryFolders.count { NasSync.syncCategory(ctx, it) }, syncCategoryFolders.size)
        // 状態欄は接続の状態を出す：接続先があればその名前、無ければ「接続していません」
        findPreference<Preference>("nasStatus")?.summary =
            NasSync.connectedServer(ctx)?.let { NasSync.displayLabel(ctx, it) }
                ?: getString(R.string.nas_not_connected)
        findPreference<Preference>("nasSyncNow")?.summary =
            // 同期が走っている間は、進み具合を出す（項目19。クラウドと同じ）
            SyncProgress.summaryLine(ctx, SyncState.BACKEND_NAS) ?:
            ((NasSync.lastSync(ctx).takeIf { it > 0 }?.let {
                getString(R.string.cloud_last, java.text.DateFormat.getDateTimeInstance(java.text.DateFormat.MEDIUM, java.text.DateFormat.SHORT).format(java.util.Date(it)))
            } ?: getString(R.string.cloud_never)) +
                (if (NasSync.status(ctx) == NasSync.STATUS_FAILED) "\n" + getString(R.string.sync_status_failed) else "") +
                // 最後に更新した端末が分かれば、その端末名も出す（項目8。クラウドと同じ）
                (SyncMeta.lastDevice(ctx, SyncMeta.PROVIDER_NAS)?.let { "\n" + getString(R.string.sync_last_device, it) } ?: "") +
                // この端末だけ一時停止中なら、その旨も出す（項目21）
                (if (NasSync.paused(ctx)) "\n" + getString(R.string.sync_paused_note) else "") +
                // 時刻の大きなずれがあれば注意を出す（項目34。クラウドと同じ）
                (NasSync.skewMs(ctx).takeIf { it != 0L }?.let {
                    "\n" + getString(R.string.sync_skew_notice, kotlin.math.abs(it) / 60000L)
                } ?: "") +
                // 容量不足で止めた記録が前回の成功より新しければ、その旨も出す（項目38。クラウドと同じ）
                (SyncState.spaceBlock(ctx, SyncState.BACKEND_NAS)?.takeIf { it.time > NasSync.lastSync(ctx) }?.let { b ->
                    "\n" + getString(R.string.sync_space_blocked,
                        android.text.format.Formatter.formatShortFileSize(ctx, b.needed),
                        android.text.format.Formatter.formatShortFileSize(ctx, b.free))
                } ?: ""))
        // 復元の入口は、設定済みなら常に出す（クラウドと同じ）
        findPreference<Preference>("nasRestore")?.isVisible =
            NasSync.isConfigured(ctx)
        // 同期先の使用量（項目14）：裏で取って副題へ。取れなければその旨を出す
        // （NAS の節が開かれているときだけ取りに行く）
        if (!nasUsageLoaded && findPreference<Preference>("nasUsage") != null) {
            nasUsageLoaded = true
            findPreference<Preference>("nasUsage")?.summary = getString(R.string.sync_usage_loading)
            NasSync.usage(ctx) { u ->
                if (!isAdded) return@usage
                findPreference<Preference>("nasUsage")?.summary =
                    u?.let {
                        getString(R.string.sync_usage_value,
                            android.text.format.Formatter.formatShortFileSize(requireContext(), it.second), it.first)
                    } ?: getString(R.string.sync_usage_unknown)
            }
        }
    }

    /** フォルダ選びの行き先：従来の同期先／追加／登録済みの変更 */
    private sealed interface FolderPickMode {
        object Primary : FolderPickMode
        object Add : FolderPickMode
        data class Change(val id: String) : FolderPickMode
    }

    private var folderPickMode: FolderPickMode = FolderPickMode.Primary

    /** フォルダ同期（項目25＋複数登録）の同期先フォルダを選ぶ */
    private val pickFolderSyncTree = registerForActivityResult(ActivityResultContracts.OpenDocumentTree()) { uri ->
        if (uri != null) {
            val ctx = requireContext()
            when (val mode = folderPickMode) {
                FolderPickMode.Primary -> FolderSync.setTree(ctx, uri)
                FolderPickMode.Add -> FolderSync.addDestination(ctx, uri)
                is FolderPickMode.Change -> FolderSync.updateDestination(ctx, mode.id, uri)
            }
            folderPickMode = FolderPickMode.Primary
            if (isAdded) updateSummaries()
        }
    }

    /** 同期先の一覧（タップで個別の管理、末尾は追加） */
    private fun showFolderDestinations() {
        val ctx = requireContext()
        val dests = FolderSync.destinations(ctx)
        val labels = dests.map { d ->
            d.label + if (d.enabled) "" else getString(R.string.folder_dest_off)
        } + getString(R.string.folder_add_dest)
        PadDialog(ctx)
            .setTitle(R.string.folder_destinations_title)
            .setItems(labels.toTypedArray()) { _, which ->
                if (which == dests.size) {
                    folderPickMode = FolderPickMode.Add
                    pickFolderSyncTree.launch(null)
                } else showFolderDestination(dests[which])
            }
            .setNegativeButton(android.R.string.cancel, null)
            .show()
    }

    /** 同期先 1 件の管理（フォルダの変更・有効／無効・削除） */
    private fun showFolderDestination(dest: FolderSync.Destination) {
        val ctx = requireContext()
        val items = arrayOf(
            getString(R.string.folder_dest_change),
            getString(if (dest.enabled) R.string.folder_dest_disable else R.string.folder_dest_enable),
            getString(R.string.folder_dest_remove)
        )
        PadDialog(ctx)
            .setTitle(dest.label)
            .setItems(items) { _, which ->
                when (which) {
                    0 -> {
                        folderPickMode = FolderPickMode.Change(dest.id)
                        pickFolderSyncTree.launch(null)
                    }
                    1 -> {
                        FolderSync.setDestinationEnabled(ctx, dest.id, !dest.enabled)
                        updateSummaries()
                    }
                    2 -> PadDialog(ctx)
                        .setTitle(R.string.folder_dest_remove_title)
                        .setMessage(getString(R.string.folder_dest_remove_msg, dest.label))
                        .setPositiveButton(R.string.folder_dest_remove) { _, _ ->
                            FolderSync.removeDestination(ctx, dest.id)
                            updateSummaries()
                        }
                        .setNegativeButton(android.R.string.cancel, null)
                        .show()
                }
            }
            .setNegativeButton(android.R.string.cancel, null)
            .show()
    }

    /** 手動のフォルダ同期を始めて、終わったら結果を知らせる */
    private fun startFolderSync() {
        // モバイル通信（携帯回線）のときは、警告で確認してから始める。
        // 画面が無いときは、モバイル通信でないと判定できた場合だけ進める（安全側）
        val act = activity
        if (act == null) {
            val ctx0 = context ?: return
            if (SyncMeta.cellularState(ctx0) != false) return
            startFolderSyncAfterMobileCheck()
            return
        }
        SyncUi.confirmMobileIfNeeded(act) { if (isAdded) startFolderSyncAfterMobileCheck() }
    }

    private fun startFolderSyncAfterMobileCheck() {
        // 初回の同期先は、先に同期するものを選んでもらう（OK されたら同期を始める）
        val act = activity
        if (act != null && SyncUi.presentFirstSetupIfNeeded(act, SyncState.BACKEND_FOLDER) { if (isAdded) startFolderSyncAfterMobileCheck() }) return
        val ctx = requireContext().applicationContext
        Toast.makeText(ctx, R.string.cloud_syncing, Toast.LENGTH_SHORT).show()
        FolderSync.syncNow(ctx) { ok ->
            if (!isAdded) return@syncNow
            Toast.makeText(ctx, if (ok) R.string.cloud_done else R.string.cloud_failed, Toast.LENGTH_LONG).show()
            updateSummaries()
            // 手動同期の後は、成否によらず競合と失敗を知らせる（他の 2 つと同じ）
            activity?.let { a ->
                SyncUi.presentConflictsIfAny(a)
                SyncUi.presentFailureIfAny(a)
            }
        }
    }

    /** 初回の復元の案内（項目11。フォルダ。クラウド・NAS と同じ流れ） */
    private fun startFolderRestore() {
        val ctx = requireContext()
        PadDialog(ctx)
            .setTitle(R.string.sync_restore_folder_title)
            .setMessage(R.string.sync_restore_confirm)
            .setNegativeButton(android.R.string.cancel, null)
            .setPositiveButton(R.string.sync_restore_folder_title) { _, _ ->
                if (!isAdded) return@setPositiveButton
                showRestoreProgress(R.string.sync_restore_running_title) { done, finish ->
                    FolderSync.restoreAll(requireContext().applicationContext, { p ->
                        done(p.done, p.total)
                    }) { result ->
                        finish()
                        if (isAdded) {
                            updateSummaries()
                            showRestoreDone(result)
                        }
                    }
                }
            }
            .show()
    }

    // ---- 接続テスト（項目27） ----

    private fun startCloudTest() {
        val ctx = requireContext()
        Toast.makeText(ctx, R.string.sync_test_running, Toast.LENGTH_SHORT).show()
        CloudSync.testConnection(ctx) { outcome ->
            if (!isAdded) return@testConnection
            showSyncTestResult(SyncState.BACKEND_CLOUD, outcome)
        }
    }

    private fun startNasTest() {
        val ctx = requireContext()
        Toast.makeText(ctx, R.string.sync_test_running, Toast.LENGTH_SHORT).show()
        NasSync.testSyncTarget(ctx) { outcome ->
            if (!isAdded) return@testSyncTarget
            showSyncTestResult(SyncState.BACKEND_NAS, outcome)
        }
    }

    private fun startFolderTest() {
        val ctx = requireContext()
        Toast.makeText(ctx, R.string.sync_test_running, Toast.LENGTH_SHORT).show()
        FolderSync.testSyncTarget(ctx) { outcome ->
            if (!isAdded) return@testSyncTarget
            showSyncTestResult(SyncState.BACKEND_FOLDER, outcome)
        }
    }

    /**
     * テストの結果：段階ごとに、成功／失敗（実際のエラー付き）／未到達を並べる。
     * 成功したときは計測できた速度も出し、失敗したときは理由の符号へ直せるものだけ
     * 直し方の案内（SyncUi.failureGuidance と同じ対応表）も添える。
     */
    private fun showSyncTestResult(backend: String, outcome: SyncMeta.TestOutcome) {
        val ctx = requireContext()
        val steps = listOf(
            R.string.sync_test_step_connect, R.string.sync_test_step_write,
            R.string.sync_test_step_read, R.string.sync_test_step_delete
        )
        val lines = ArrayList<String>()
        lines += steps.mapIndexed { i, res ->
            val step = i + 1
            val state = when {
                outcome.failedStep == 0 || step < outcome.failedStep -> getString(R.string.sync_test_ok)
                step == outcome.failedStep -> getString(R.string.sync_test_failed, outcome.error ?: "")
                else -> "—"
            }
            getString(res) + ": " + state
        }
        if (outcome.failedStep == 0) {
            if (outcome.speedBps >= 0) {
                lines += getString(R.string.sync_test_speed,
                    android.text.format.Formatter.formatShortFileSize(ctx, outcome.speedBps))
            } else if (outcome.speedFailed) {
                lines += getString(R.string.sync_test_speed_failed)
            }
        } else {
            testReasonCode(backend, outcome)?.let { code ->
                SyncUi.failureGuidanceText(ctx, backend, code)?.let { lines += it }
            }
        }
        PadDialog(ctx)
            .setTitle(R.string.sync_test_title)
            .setMessage(lines.joinToString("\n"))
            .setPositiveButton(android.R.string.ok, null)
            .show()
    }

    /**
     * 接続テストの失敗を、同期の失敗理由の符号へ直せるものだけ直す
     * （エラー文は各同期の実装が自分で作った形だけを対象にする。それ以外は null）。
     * NAS のエラーは「失敗の種類 / NT の符号 / 中身」の形で種類が先頭に来る。
     */
    private fun testReasonCode(backend: String, outcome: SyncMeta.TestOutcome): String? {
        val error = outcome.error ?: return null
        return when (backend) {
            SyncState.BACKEND_CLOUD -> when {
                outcome.failedStep == 1 && error.contains("not signed in") -> SyncLog.REASON_NOT_SIGNED_IN
                // トークンが取れなかった失敗は、届かないとは分けて出す（直し方が違うため）
                outcome.failedStep == 1 && error.contains("access token") -> SyncLog.REASON_TOKEN
                outcome.failedStep == 1 -> SyncLog.REASON_UNREACHABLE
                else -> null
            }
            SyncState.BACKEND_NAS -> when {
                error == "not configured" -> SyncLog.REASON_NOT_CONFIGURED
                error == "invalid server" -> SyncLog.REASON_UNREACHABLE
                else -> when (error.substringBefore(" / ")) {
                    "AUTH" -> SyncLog.REASON_AUTH
                    "UNREACHABLE" -> SyncLog.REASON_UNREACHABLE
                    "NOT_FOUND" -> SyncLog.REASON_NOT_FOUND
                    else -> null
                }
            }
            else -> when {
                error == "no folder selected" -> SyncLog.REASON_NOT_CONFIGURED
                outcome.failedStep == 2 -> SyncLog.REASON_AUTH // 書けない＝許可が失われた可能性
                else -> null
            }
        }
    }

    /** フォルダ同期の「前の版に戻す」（項目5。SyncUi の流れと同じ形を FolderSync で） */
    private fun showFolderHistory() {
        val act = activity ?: return
        val folders = SyncState.FOLDERS
        PadDialog(act)
            .setTitle(R.string.sync_history_title)
            .setItems(folders.map { SyncUi.categoryLabel(act, it) }.toTypedArray()) { _, which ->
                pickFolderHistoryFile(folders[which])
            }
            .setNegativeButton(android.R.string.cancel, null)
            .show()
    }

    private fun pickFolderHistoryFile(folder: String) {
        val act = activity ?: return
        Toast.makeText(act, R.string.sync_history_loading, Toast.LENGTH_SHORT).show()
        FolderSync.historyFiles(act, folder) { files ->
            if (!isAdded || act.isFinishing) return@historyFiles
            when {
                files == null -> Toast.makeText(act, R.string.sync_history_failed, Toast.LENGTH_LONG).show()
                files.isEmpty() -> PadDialog(act)
                    .setTitle(R.string.sync_history_title)
                    .setMessage(R.string.sync_history_empty)
                    .setPositiveButton(android.R.string.ok, null)
                    .show()
                else -> PadDialog(act)
                    .setTitle(R.string.sync_history_files_title)
                    .setItems(files.map { it.name }.toTypedArray()) { _, which ->
                        pickFolderHistoryVersion(folder, files[which].name)
                    }
                    .setNegativeButton(android.R.string.cancel, null)
                    .show()
            }
        }
    }

    private fun pickFolderHistoryVersion(folder: String, name: String) {
        val act = activity ?: return
        FolderSync.historyVersions(act, folder, name) { versions ->
            if (!isAdded || act.isFinishing) return@historyVersions
            when {
                versions == null -> Toast.makeText(act, R.string.sync_history_failed, Toast.LENGTH_LONG).show()
                versions.isEmpty() -> PadDialog(act)
                    .setTitle(R.string.sync_history_title)
                    .setMessage(R.string.sync_history_empty)
                    .setPositiveButton(android.R.string.ok, null)
                    .show()
                else -> {
                    val fmt = java.text.DateFormat.getDateTimeInstance(java.text.DateFormat.MEDIUM, java.text.DateFormat.SHORT)
                    val labels = versions.map { v ->
                        val whenText = if (v.modified > 0) fmt.format(java.util.Date(v.modified)) else "—"
                        if (v.size >= 0) whenText + " (" + android.text.format.Formatter.formatShortFileSize(act, v.size) + ")"
                        else whenText
                    }
                    PadDialog(act)
                        .setTitle(R.string.sync_history_versions_title)
                        .setItems(labels.toTypedArray()) { _, which ->
                            val v = versions[which]
                            val whenText = if (v.modified > 0) fmt.format(java.util.Date(v.modified)) else "—"
                            PadDialog(act)
                                .setTitle(R.string.sync_history_title)
                                .setMessage(getString(R.string.sync_history_confirm, name, whenText))
                                .setPositiveButton(android.R.string.ok) { _, _ ->
                                    FolderSync.restoreHistory(act, folder, name, v.id) { ok ->
                                        if (!act.isFinishing) {
                                            Toast.makeText(act,
                                                if (ok) R.string.sync_history_done else R.string.sync_history_failed,
                                                Toast.LENGTH_LONG).show()
                                        }
                                    }
                                }
                                .setNegativeButton(android.R.string.cancel, null)
                                .show()
                        }
                        .setNegativeButton(android.R.string.cancel, null)
                        .show()
                }
            }
        }
    }

    /** フォルダ同期の節の副題（選んだフォルダ・最終同期・進み具合・一時停止） */
    private fun setFolderStatusSummary() {
        val ctx = requireContext()
        // 自動同期の副題は実際の動き（起動直後だけ）に合わせる（他の 2 つと同じ）
        findPreference<androidx.preference.SwitchPreferenceCompat>("folderAuto")?.summary =
            getString(R.string.sync_auto_summary_launch)
        findPreference<Preference>("folderSelect")?.summary =
            FolderSync.treeLabel(ctx) ?: getString(R.string.folder_not_set)
        val dests = FolderSync.destinations(ctx)
        findPreference<Preference>("folderDestinations")?.summary =
            if (dests.isEmpty()) getString(R.string.folder_not_set)
            else dests.joinToString("\n") { d -> d.label + if (d.enabled) "" else getString(R.string.folder_dest_off) }
        findPreference<Preference>("folderSyncNow")?.summary =
            // 進み具合は同期先ごとに読む（代表の 1 件だけでは、追加の同期先の
            // 実行中・待ちが見えない）。走っている同期先があればその行を並べる
            FolderSync.destinationBackends(ctx)
                .mapNotNull { b -> SyncProgress.summaryLine(ctx, b) }
                .takeIf { it.isNotEmpty() }?.joinToString("\n")
            ?: SyncProgress.summaryLine(ctx, SyncState.BACKEND_FOLDER) ?:
            ((FolderSync.lastSync(ctx).takeIf { it > 0 }?.let {
                getString(R.string.cloud_last, java.text.DateFormat.getDateTimeInstance(java.text.DateFormat.MEDIUM, java.text.DateFormat.SHORT).format(java.util.Date(it)))
            } ?: getString(R.string.cloud_never)) +
                (if (FolderSync.status(ctx) == FolderSync.STATUS_FAILED) "\n" + getString(R.string.sync_status_failed) else "") +
                (SyncMeta.lastDevice(ctx, SyncState.BACKEND_FOLDER)?.let { "\n" + getString(R.string.sync_last_device, it) } ?: "") +
                (FolderSync.skewNoticeMs(ctx).takeIf { it != 0L }?.let {
                    "\n" + getString(R.string.sync_skew_notice, kotlin.math.abs(it) / 60000L)
                } ?: "") +
                (if (FolderSync.paused(ctx)) "\n" + getString(R.string.sync_paused_note) else ""))
        // 復元の入口は、同期先が設定済みなら常に出す（他の 2 つと同じ）
        findPreference<Preference>("folderRestore")?.isVisible =
            FolderSync.isConfigured(ctx)
    }

    /** 選ばれたテキストファイルを上限つきで読む（バックアップ取り込みと同じ16MB。読めない・大きすぎる場合は null） */
    private fun readPickedTextCapped(ctx: Context, uri: android.net.Uri): String? = runCatching {
        ctx.contentResolver.openInputStream(uri)?.use { input ->
            val out = java.io.ByteArrayOutputStream()
            val buf = ByteArray(64 * 1024)
            var total = 0
            while (true) {
                val n = input.read(buf)
                if (n < 0) break
                total += n
                if (total > SettingsBackup.MAX_BYTES) throw java.io.IOException("too large")
                out.write(buf, 0, n)
            }
            out.toByteArray().toString(Charsets.UTF_8)
        }
    }.getOrNull()

    private val pickDat = registerForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { uris ->
        if (uris.isNotEmpty()) {
            val ctx = requireContext().applicationContext
            // 読みと取り込みは裏で行い（バックアップ取り込みと同じ作法）、結果だけ画面へ返す
            io.execute {
                var added = 0
                for (u in uris) {
                    val text = readPickedTextCapped(ctx, u) ?: continue
                    added += RomCheck.importDat(ctx, text)
                }
                val count = RomCheck.datCount(ctx)
                activity?.runOnUiThread {
                    if (!isAdded) return@runOnUiThread
                    Toast.makeText(ctx, ctx.getString(R.string.dat_imported, added, count), Toast.LENGTH_LONG).show()
                    updateSummaries()
                }
            }
        }
    }

    private val pickOverrides = registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) {
            val ctx = requireContext().applicationContext
            // 読みと書き込みは裏で行い（バックアップ取り込みと同じ作法）、結果だけ画面へ返す
            io.execute {
                val text = readPickedTextCapped(ctx, uri)
                val n = text?.let { Overrides.count(it) } ?: 0
                val ok = if (text != null && n > 0) {
                    store.overridesFile().writeText(text)
                    true
                } else false
                activity?.runOnUiThread {
                    if (!isAdded) return@runOnUiThread
                    if (ok) {
                        Toast.makeText(ctx, ctx.getString(R.string.overrides_imported, n), Toast.LENGTH_LONG).show()
                    } else {
                        Toast.makeText(ctx, R.string.overrides_failed, Toast.LENGTH_LONG).show()
                    }
                    updateSummaries()
                }
            }
        }
    }

    /** 本体の枠：スキンのファイル（.deltaskin・zip・画像）・フォルダ（RetroArch のオーバーレイ）を読み込む */
    private val pickShellFile = registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri -> if (uri != null) importShell { ShellImport.importFile(it, uri) } }
    /** ログを zip にまとめて、選んだ場所に書き出す */
    private val exportLogZip = registerForActivityResult(ActivityResultContracts.CreateDocument("application/zip")) { uri ->
        if (uri == null) return@registerForActivityResult
        val ctx = requireContext().applicationContext
        io.execute {
            val n = runCatching { CrashLog.writeZip(ctx, uri) }.getOrDefault(-1)
            activity?.runOnUiThread {
                Toast.makeText(ctx, if (n >= 0) ctx.getString(R.string.crashlog_zip_done, n) else ctx.getString(R.string.crashlog_zip_failed), Toast.LENGTH_LONG).show()
            }
        }
    }

    private val pickShellFolder = registerForActivityResult(ActivityResultContracts.OpenDocumentTree()) { uri -> if (uri != null) importShell { ShellImport.importFolder(it, uri) } }

    private fun importShell(work: (android.content.Context) -> ShellImport.Result) {
        val ctx = requireContext().applicationContext
        Toast.makeText(ctx, R.string.shell_importing, Toast.LENGTH_SHORT).show()
        io.execute {
            val r = runCatching { work(ctx) }.getOrDefault(ShellImport.Result(null, null, R.string.shell_import_failed))
            activity?.runOnUiThread {
                if (r.id == null) {
                    Toast.makeText(ctx, r.error ?: R.string.shell_import_failed, Toast.LENGTH_LONG).show()
                    return@runOnUiThread
                }
                ShellImport.useImported(ctx, r.id)
                Toast.makeText(ctx, ctx.getString(R.string.shell_imported, r.name ?: ""), Toast.LENGTH_LONG).show()
                if (isAdded) updateSummaries()
            }
        }
    }

    /** フォルダを選ぶ（Android の画面か、許可をもらってどのフォルダでも） */
    private val folderPicker = FolderPicker(this) { requireContext() }

    /** ほかのエミュレーター（RetroArch など）のセーブのフォルダ：選んでから、取り込むか・そのまま使うかを決める（受け口は onCreate のキー方式） */
    private fun pickOtherSaves() = folderPicker.pickKey("otherSaves", OtherSaves.retroArchUri)

    /** ゲームのフォルダ（コピーせずにそのまま使う。受け口は onCreate のキー方式） */
    private fun pickFolder() = folderPicker.pickKey("romFolder")

    override fun onCreatePreferences(savedInstanceState: Bundle?, rootKey: String?) {
        preferenceManager.sharedPreferencesName = "prefs_v2"
        preferenceManager.sharedPreferencesMode = CoreSwitch.prefsMode()
        setPreferencesFromResource(R.xml.prefs_global, rootKey)
        preferenceScreen.allowMultiLineTitles()
        store = RomStore(requireContext())
        // メニューの見た目（一番上。どのメニューから開いても同じ）。3D を使えない端末では「3D カートリッジメニュー」だけ選べないようにする（v1.16.1）
        findPreference<androidx.preference.ListPreference>("libraryStyle")?.let { lp ->
            if (!CartMenuActivity.supported()) {
                val keep = lp.entryValues.indices.filter { lp.entryValues[it] != "cart" }
                lp.entries = keep.map { lp.entries[it] }.toTypedArray()
                lp.entryValues = keep.map { lp.entryValues[it] }.toTypedArray()
                if (lp.value == "cart") lp.value = "list"
            }
            lp.isVisible = true
        }
        // メニュー専門の項目は、そのメニューから開いたときだけ出す:
        // カートリッジの並び方は 3D カートリッジメニューの棚だけ、ROM 一覧の画像はシンプルな一覧だけ、
        // ボックスアートの自動取得は一覧とボックスアートメニューだけに効く（棚とゲーム中では出さない）
        val origin = (activity as? SettingsActivity)?.settingsOrigin
        if (origin != SettingsActivity.ORIGIN_CART) findPreference<Preference>("cartArrangement")?.isVisible = false
        if (origin != SettingsActivity.ORIGIN_LIST) findPreference<Preference>("listImage")?.isVisible = false
        if (origin == SettingsActivity.ORIGIN_CART || origin == SettingsActivity.ORIGIN_GAME) findPreference<Preference>("autoBoxArt")?.isVisible = false
        // 下画面コンパニオンの自動取得・書き込み許可も同じ出し分けに、2画面端末の条件を足す
        if (origin == SettingsActivity.ORIGIN_CART || origin == SettingsActivity.ORIGIN_GAME ||
            !DualScreen.hasSecondScreen(requireContext())
        ) {
            findPreference<Preference>("autoCompanion")?.isVisible = false
            findPreference<Preference>("companionWrite")?.isVisible = false
        }
        // 設定の一番下の「全てリセット」は、どのメニューから開いても必ず出す。
        // XML の既定表示に頼らずここで明示的に表示する（libraryStyle と同じやり方）。
        // 分類の画面（rootKey あり）では対象が無いので何も起きない。
        // 「mGBAを終了」は設定の中ではなく、各メニューの右上のボタンのメニューの一番下に置く（ExitApp。v1.16.31 で移した）
        findPreference<Preference>("resetAll")?.isVisible = true
        updateSummaries()
        // アプリの言語（端末の言語に合わせる・日本語・English・中文・한국어 ほか 14 言語）
        findPreference<androidx.preference.ListPreference>("language")?.apply {
            value = androidx.appcompat.app.AppCompatDelegate.getApplicationLocales().toLanguageTags().let { tag ->
                listOf("ja", "en", "zh-CN", "zh-TW", "ko", "es", "pt-BR", "fr", "de", "it", "ru", "uk", "pl", "tr", "ar", "id", "vi", "th", "hi").firstOrNull { tag.startsWith(it) || (it == "id" && tag.startsWith("in")) } ?: (if (tag.startsWith("zh")) "zh-CN" else "")
            }
            setOnPreferenceChangeListener { _, v ->
                androidx.appcompat.app.AppCompatDelegate.setApplicationLocales(androidx.core.os.LocaleListCompat.forLanguageTags(v as String))
                true
            }
        }
        // RetroAchievements：パスワードは伏せ字。入れ直したら古いトークンは捨てる。
        // パスワードとトークンは全体設定（prefs_v2）ではなく専用の保存場所
        // （GameConfig.raPrefs。自動バックアップから外すため）に持つので、
        // この項目は永続化を切り（prefs_global.xml で persistent="false"）、
        // 読み書きはこちらで行う。
        findPreference<androidx.preference.EditTextPreference>("raPassword")?.apply {
            val ra = GameConfig.raPrefs(requireContext())
            text = ra.getString("raPassword", "")
            setOnBindEditTextListener { it.inputType = android.text.InputType.TYPE_CLASS_TEXT or android.text.InputType.TYPE_TEXT_VARIATION_PASSWORD }
            summaryProvider = androidx.preference.Preference.SummaryProvider<androidx.preference.EditTextPreference> { p ->
                when {
                    !ra.getString("raToken", "").isNullOrEmpty() -> getString(R.string.ra_logged_in)
                    !p.text.isNullOrEmpty() -> "••••••"
                    else -> getString(R.string.ra_password_summary)
                }
            }
            setOnPreferenceChangeListener { _, v ->
                ra.edit().putString("raPassword", v as? String ?: "").remove("raToken").apply(); true
            }
        }
        findPreference<androidx.preference.EditTextPreference>("raUser")?.setOnPreferenceChangeListener { _, _ ->
            GameConfig.raPrefs(requireContext()).edit().remove("raToken").apply(); true
        }
        // アプリの更新：いまの版を出し、押したらすぐ確かめる
        findPreference<Preference>("updateCheck")?.apply {
            summary = if (Updater.buildNumber > 0) getString(R.string.update_current, Updater.versionLabel) else getString(R.string.update_local_build)
            setOnPreferenceClickListener { activity?.let { Updater.checkNow(it) }; true }
        }
        setUpdateStatusSummary() // 項目4：前回のチェックの日時と結果
        findPreference<Preference>("raLogout")?.setOnPreferenceClickListener {
            GameConfig.raPrefs(requireContext()).edit().remove("raToken").remove("raPassword").apply()
            findPreference<androidx.preference.EditTextPreference>("raPassword")?.text = ""
            Toast.makeText(requireContext(), R.string.ra_logged_out, Toast.LENGTH_SHORT).show()
            true
        }
        // GBA の音の高解像度・なめらか・GB の電池セーブ最大：読み側（GameConfig）の
        // 未保存のときの既定値は条件つき（音質・画質の自動が入で余裕のある端末では入、
        // 電池セーブ最大は改造 ROM では入）で、XML の defaultValue（false）と食い違う。
        // 画面に任せると、開いただけで false が保存されて実効値が変わってしまうため、
        // この3項目は永続化を切り（prefs_global.xml で persistent="false"）、
        // 読み書きはこちらで行う（同期の設定や raPassword と同じやり方）：
        //   表示は実効値（保存値があればそれ、無ければ条件つきの既定値）に合わせ、
        //   保存は利用者が切り替えたときだけ全体設定（prefs_v2）へ書く。
        // 電池セーブ最大の条件つき既定値はゲーム（ROM）ごとに決まるため、この画面では
        // 一意に決められない。未保存の間は切で表示し（保存はされないので実効値は
        // 変わらない）、実際の効きは従来どおりゲームごとに自動で決まる。
        val globalPrefs = GameConfig.globalPrefs(requireContext())
        val autoHi = runCatching { globalPrefs.getBoolean("autoQuality", true) }.getOrDefault(true) &&
            AutoQuality.tier(requireContext(), globalPrefs) >= 2
        for ((key, unsetValue) in listOf("gbaHiRes" to autoHi, "dsSmooth" to autoHi, "gbSramMax" to false)) {
            findPreference<androidx.preference.SwitchPreferenceCompat>(key)?.apply {
                isChecked = if (globalPrefs.contains(key)) {
                    runCatching { globalPrefs.getBoolean(key, unsetValue) }.getOrDefault(unsetValue)
                } else {
                    unsetValue
                }
                setOnPreferenceChangeListener { _, v ->
                    globalPrefs.edit().putBoolean(key, v as Boolean).apply()
                    true
                }
            }
        }
        // ホーム画面ウィジェットの表示モード：保存されたあとで、置いてあるウィジェットへ反映する
        // （変更リスナーの時点ではまだ保存されていないため、反映は次の描画タイミングにずらす）
        findPreference<androidx.preference.ListPreference>("widgetMode")?.setOnPreferenceChangeListener { _, _ ->
            view?.post { RecentGamesWidget.refresh(requireContext()) }
            true
        }
        // Google ドライブ同期：自動の入・切は CloudSync 側の設定に持つ（prefs_v2 には書かない）
        findPreference<androidx.preference.SwitchPreferenceCompat>("cloudAuto")?.apply {
            isChecked = CloudSync.auto(requireContext())
            setOnPreferenceChangeListener { _, v ->
                CloudSync.setAuto(requireContext(), v as Boolean)
                true
            }
        }
        // 同期する分類（項目4＋項目26）：分類の入・切も CloudSync 側の設定に持つ
        for ((key, folder) in listOf(
            "cloudSyncSaves" to SyncState.FOLDER_SAVES,
            "cloudSyncStates" to SyncState.FOLDER_STATES,
            "cloudSyncSettings" to SyncState.FOLDER_SETTINGS,
            "cloudSyncCheats" to SyncExtra.FOLDER_CHEATS,
            "cloudSyncPlugins" to SyncExtra.FOLDER_PLUGINS
        )) {
            findPreference<androidx.preference.SwitchPreferenceCompat>(key)?.apply {
                isChecked = CloudSync.syncCategory(requireContext(), folder)
                setOnPreferenceChangeListener { _, v ->
                    CloudSync.setSyncCategory(requireContext(), folder, v as Boolean)
                    true
                }
            }
        }
        // 版の保持数（項目33）。既定は従来の固定値と同じ 10
        findPreference<androidx.preference.ListPreference>("cloudHistoryKeep")?.apply {
            value = CloudSync.historyKeep(requireContext()).toString()
            setOnPreferenceChangeListener { _, v ->
                CloudSync.setHistoryKeep(requireContext(), (v as? String)?.toIntOrNull() ?: 10)
                true
            }
        }
        // Wi-Fi のときだけ自動同期（項目10）。手動同期は対象外
        findPreference<androidx.preference.SwitchPreferenceCompat>("cloudWifiOnly")?.apply {
            isChecked = CloudSync.wifiOnly(requireContext())
            setOnPreferenceChangeListener { _, v ->
                CloudSync.setWifiOnly(requireContext(), v as Boolean)
                true
            }
        }
        // 消したファイルの伝播（項目12）。既定は切＝従来どおり伝えない
        findPreference<androidx.preference.SwitchPreferenceCompat>("cloudDeleteSync")?.apply {
            isChecked = CloudSync.propagateDeletes(requireContext())
            setOnPreferenceChangeListener { _, v ->
                CloudSync.setPropagateDeletes(requireContext(), v as Boolean)
                true
            }
        }
        // 消したゲームの猶予（項目45）。-1＝ずっと残す（既定）。規則は SyncGrace
        findPreference<androidx.preference.ListPreference>("cloudGrace")?.apply {
            value = CloudSync.graceDays(requireContext()).toString()
            setOnPreferenceChangeListener { _, v ->
                CloudSync.setGraceDays(requireContext(), (v as? String)?.toIntOrNull() ?: SyncGrace.FOREVER)
                true
            }
        }
        // この端末だけの一時停止（項目21）
        findPreference<androidx.preference.SwitchPreferenceCompat>("cloudPause")?.apply {
            isChecked = CloudSync.paused(requireContext())
            setOnPreferenceChangeListener { _, v ->
                CloudSync.setPaused(requireContext(), v as Boolean)
                true
            }
        }
        // 競合の扱い（項目35）：そのつど選ぶ／新しい方を残す／両方残す
        findPreference<androidx.preference.ListPreference>("cloudConflictPolicy")?.apply {
            value = CloudSync.conflictPolicy(requireContext()).prefValue
            setOnPreferenceChangeListener { _, v ->
                CloudSync.setConflictPolicy(requireContext(), SyncMeta.ConflictPolicy.fromPref(v as? String))
                // 既に残っている競合は、変えた扱いでは決着しない（次回の同期の
                // 新しい競合から効く）。黙って効いたように見せないため知らせる
                val pending = SyncState.conflicts(requireContext(), SyncState.BACKEND_CLOUD).size
                if (pending > 0) {
                    Toast.makeText(requireContext(), getString(R.string.sync_policy_pending_conflicts, pending), Toast.LENGTH_LONG).show()
                }
                true
            }
        }
        // バッテリーが少ないとき・充電中でないときの自動同期の見送り（項目36）
        findPreference<androidx.preference.SwitchPreferenceCompat>("cloudBatteryGuard")?.apply {
            isChecked = CloudSync.batteryGuard(requireContext())
            setOnPreferenceChangeListener { _, v ->
                CloudSync.setBatteryGuard(requireContext(), v as Boolean)
                true
            }
        }
        findPreference<androidx.preference.ListPreference>("cloudBatteryThreshold")?.apply {
            value = CloudSync.batteryThreshold(requireContext()).toString()
            setOnPreferenceChangeListener { _, v ->
                CloudSync.setBatteryThreshold(requireContext(), (v as? String)?.toIntOrNull() ?: 20)
                true
            }
        }
        findPreference<androidx.preference.SwitchPreferenceCompat>("cloudChargingOnly")?.apply {
            isChecked = CloudSync.chargingOnly(requireContext())
            setOnPreferenceChangeListener { _, v ->
                CloudSync.setChargingOnly(requireContext(), v as Boolean)
                true
            }
        }
        // NAS（SMB）同期：サーバーは一覧（自動で探した分＋覚えた分）からタップして接続する Duo 方式。
        // 資格情報の入力欄は置かず、認証を求められたときだけポップアップで聞く。
        // ここに残るのは同期先フォルダパスだけ（prefs_v2 に通常の設定として残る）
        findPreference<EditTextPreference>("nasPath")?.apply {
            summaryProvider = Preference.SummaryProvider<EditTextPreference> { p ->
                p.text?.takeIf { it.isNotBlank() } ?: getString(R.string.nas_not_set)
            }
        }
        // NAS 同期：自動の入・切は NasSync 側の設定に持つ（クラウドと同じ作り分け）
        findPreference<androidx.preference.SwitchPreferenceCompat>("nasAuto")?.apply {
            isChecked = NasSync.auto(requireContext())
            setOnPreferenceChangeListener { _, v ->
                NasSync.setAuto(requireContext(), v as Boolean)
                true
            }
        }
        // 同期する分類（項目4＋項目26）：NAS 側も分類ごとの入・切を NasSync 側の設定に持つ
        for ((key, folder) in listOf(
            "nasSyncSaves" to SyncState.FOLDER_SAVES,
            "nasSyncStates" to SyncState.FOLDER_STATES,
            "nasSyncSettings" to SyncState.FOLDER_SETTINGS,
            "nasSyncCheats" to SyncExtra.FOLDER_CHEATS,
            "nasSyncPlugins" to SyncExtra.FOLDER_PLUGINS
        )) {
            findPreference<androidx.preference.SwitchPreferenceCompat>(key)?.apply {
                isChecked = NasSync.syncCategory(requireContext(), folder)
                setOnPreferenceChangeListener { _, v ->
                    NasSync.setSyncCategory(requireContext(), folder, v as Boolean)
                    true
                }
            }
        }
        // 版の保持数（項目33）。既定は従来の固定値と同じ 10
        findPreference<androidx.preference.ListPreference>("nasHistoryKeep")?.apply {
            value = NasSync.historyKeep(requireContext()).toString()
            setOnPreferenceChangeListener { _, v ->
                NasSync.setHistoryKeep(requireContext(), (v as? String)?.toIntOrNull() ?: 10)
                true
            }
        }
        // Wi-Fi のときだけ自動同期（項目10）：NAS 側も同じ
        findPreference<androidx.preference.SwitchPreferenceCompat>("nasWifiOnly")?.apply {
            isChecked = NasSync.wifiOnly(requireContext())
            setOnPreferenceChangeListener { _, v ->
                NasSync.setWifiOnly(requireContext(), v as Boolean)
                true
            }
        }
        // 消したファイルの伝播（項目12）：NAS 側も同じ
        findPreference<androidx.preference.SwitchPreferenceCompat>("nasDeleteSync")?.apply {
            isChecked = NasSync.propagateDeletes(requireContext())
            setOnPreferenceChangeListener { _, v ->
                NasSync.setPropagateDeletes(requireContext(), v as Boolean)
                true
            }
        }
        // 消したゲームの猶予（項目45）：NAS 側も同じ
        findPreference<androidx.preference.ListPreference>("nasGrace")?.apply {
            value = NasSync.graceDays(requireContext()).toString()
            setOnPreferenceChangeListener { _, v ->
                NasSync.setGraceDays(requireContext(), (v as? String)?.toIntOrNull() ?: SyncGrace.FOREVER)
                true
            }
        }
        // この端末だけの一時停止（項目21）：NAS 側も同じ
        findPreference<androidx.preference.SwitchPreferenceCompat>("nasPause")?.apply {
            isChecked = NasSync.paused(requireContext())
            setOnPreferenceChangeListener { _, v ->
                NasSync.setPaused(requireContext(), v as Boolean)
                true
            }
        }
        // 競合の扱い（項目35）：NAS 側も同じ選択肢を NasSync 側の設定に持つ
        findPreference<androidx.preference.ListPreference>("nasConflictPolicy")?.apply {
            value = NasSync.conflictPolicy(requireContext()).prefValue
            setOnPreferenceChangeListener { _, v ->
                NasSync.setConflictPolicy(requireContext(), SyncMeta.ConflictPolicy.fromPref(v as? String))
                // 既に残っている競合は変えた扱いでは決着しない（クラウドと同じ知らせ）
                val pending = SyncState.conflicts(requireContext(), SyncState.BACKEND_NAS).size
                if (pending > 0) {
                    Toast.makeText(requireContext(), getString(R.string.sync_policy_pending_conflicts, pending), Toast.LENGTH_LONG).show()
                }
                true
            }
        }
        // 端末の状態での見送り（項目36）：NAS 側も同じ
        findPreference<androidx.preference.SwitchPreferenceCompat>("nasBatteryGuard")?.apply {
            isChecked = NasSync.batteryGuard(requireContext())
            setOnPreferenceChangeListener { _, v ->
                NasSync.setBatteryGuard(requireContext(), v as Boolean)
                true
            }
        }
        findPreference<androidx.preference.ListPreference>("nasBatteryThreshold")?.apply {
            value = NasSync.batteryThreshold(requireContext()).toString()
            setOnPreferenceChangeListener { _, v ->
                NasSync.setBatteryThreshold(requireContext(), (v as? String)?.toIntOrNull() ?: 20)
                true
            }
        }
        findPreference<androidx.preference.SwitchPreferenceCompat>("nasChargingOnly")?.apply {
            isChecked = NasSync.chargingOnly(requireContext())
            setOnPreferenceChangeListener { _, v ->
                NasSync.setChargingOnly(requireContext(), v as Boolean)
                true
            }
        }
        // フォルダ同期（項目25）：設定は FolderSync 側に持つ（他の 2 つと同じ作り分け）
        findPreference<androidx.preference.SwitchPreferenceCompat>("folderAuto")?.apply {
            isChecked = FolderSync.auto(requireContext())
            setOnPreferenceChangeListener { _, v ->
                FolderSync.setAuto(requireContext(), v as Boolean)
                true
            }
        }
        for ((key, folder) in listOf(
            "folderSyncSaves" to SyncState.FOLDER_SAVES,
            "folderSyncStates" to SyncState.FOLDER_STATES,
            "folderSyncSettings" to SyncState.FOLDER_SETTINGS,
            "folderSyncCheats" to SyncExtra.FOLDER_CHEATS,
            "folderSyncPlugins" to SyncExtra.FOLDER_PLUGINS
        )) {
            findPreference<androidx.preference.SwitchPreferenceCompat>(key)?.apply {
                isChecked = FolderSync.syncCategory(requireContext(), folder)
                setOnPreferenceChangeListener { _, v ->
                    FolderSync.setSyncCategory(requireContext(), folder, v as Boolean)
                    true
                }
            }
        }
        // 版の保持数（項目33）。既定は従来の固定値と同じ 10
        findPreference<androidx.preference.ListPreference>("folderHistoryKeep")?.apply {
            value = FolderSync.historyKeep(requireContext()).toString()
            setOnPreferenceChangeListener { _, v ->
                FolderSync.setHistoryKeep(requireContext(), (v as? String)?.toIntOrNull() ?: 10)
                true
            }
        }
        findPreference<androidx.preference.SwitchPreferenceCompat>("folderWifiOnly")?.apply {
            isChecked = FolderSync.wifiOnly(requireContext())
            setOnPreferenceChangeListener { _, v ->
                FolderSync.setWifiOnly(requireContext(), v as Boolean)
                true
            }
        }
        findPreference<androidx.preference.SwitchPreferenceCompat>("folderDeleteSync")?.apply {
            isChecked = FolderSync.propagateDeletes(requireContext())
            setOnPreferenceChangeListener { _, v ->
                FolderSync.setPropagateDeletes(requireContext(), v as Boolean)
                true
            }
        }
        // 消したゲームの猶予（項目45）：フォルダ側も同じ
        findPreference<androidx.preference.ListPreference>("folderGrace")?.apply {
            value = FolderSync.graceDays(requireContext()).toString()
            setOnPreferenceChangeListener { _, v ->
                FolderSync.setGraceDays(requireContext(), (v as? String)?.toIntOrNull() ?: SyncGrace.FOREVER)
                true
            }
        }
        findPreference<androidx.preference.SwitchPreferenceCompat>("folderPause")?.apply {
            isChecked = FolderSync.paused(requireContext())
            setOnPreferenceChangeListener { _, v ->
                FolderSync.setPaused(requireContext(), v as Boolean)
                true
            }
        }
        // 競合の扱い（項目35）：フォルダ側も同じ
        findPreference<androidx.preference.ListPreference>("folderConflictPolicy")?.apply {
            value = FolderSync.conflictPolicy(requireContext()).prefValue
            setOnPreferenceChangeListener { _, v ->
                FolderSync.setConflictPolicy(requireContext(), SyncMeta.ConflictPolicy.fromPref(v as? String))
                // 既に残っている競合は変えた扱いでは決着しない（他の 2 つと同じ知らせ）
                val pending = FolderSync.destinationBackends(requireContext())
                    .sumOf { SyncState.conflicts(requireContext(), it).size }
                if (pending > 0) {
                    Toast.makeText(requireContext(), getString(R.string.sync_policy_pending_conflicts, pending), Toast.LENGTH_LONG).show()
                }
                true
            }
        }
        // 端末の状態での見送り（項目36）：フォルダ側も同じ
        findPreference<androidx.preference.SwitchPreferenceCompat>("folderBatteryGuard")?.apply {
            isChecked = FolderSync.batteryGuard(requireContext())
            setOnPreferenceChangeListener { _, v ->
                FolderSync.setBatteryGuard(requireContext(), v as Boolean)
                true
            }
        }
        findPreference<androidx.preference.ListPreference>("folderBatteryThreshold")?.apply {
            value = FolderSync.batteryThreshold(requireContext()).toString()
            setOnPreferenceChangeListener { _, v ->
                FolderSync.setBatteryThreshold(requireContext(), (v as? String)?.toIntOrNull() ?: 20)
                true
            }
        }
        findPreference<androidx.preference.SwitchPreferenceCompat>("folderChargingOnly")?.apply {
            isChecked = FolderSync.chargingOnly(requireContext())
            setOnPreferenceChangeListener { _, v ->
                FolderSync.setChargingOnly(requireContext(), v as Boolean)
                true
            }
        }
    }

    private fun updateSummaries() {
        for (b in RomStore.Bios.values()) {
            findPreference<Preference>("bios_" + b.name)?.summary =
                getString(if (store.biosFile(b).exists()) R.string.bios_state_set else R.string.bios_state_none)
        }
        findPreference<Preference>("crashLogFolder")?.summary = requireContext().let { c ->
            getString(R.string.crashlog_summary_fixed, CrashLog.rootDir(c).absolutePath) +
                "\n" + getString(R.string.crashlog_count, CrashLog.allFiles(c).size)
        }
        findPreference<Preference>("otherSaveFolder")?.summary = OtherSaves.summary(requireContext()) ?: getString(R.string.other_save_folder_none)
        findPreference<Preference>("romFolder")?.summary = store.romFolder()?.let { getString(R.string.folder_set, Folders.label(it)) } ?: getString(R.string.folder_none)
        if (store.overridesFile().exists()) {
            findPreference<Preference>("overrides")?.summary = getString(R.string.overrides_set)
        }
        for (gba in listOf(false, true)) findPreference<Preference>(Shell.prefKey(gba))?.let { pref ->
            val id = runCatching { pref.sharedPreferences?.getString(Shell.prefKey(gba), "") }.getOrNull() ?: ""
            pref.summary = Shell.choices(requireContext(), gba).firstOrNull { it.first == id }?.second ?: getString(R.string.shell_none)
        }
        RomCheck.datCount(requireContext()).takeIf { it > 0 }?.let { n ->
            findPreference<Preference>("dat")?.summary = getString(R.string.dat_summary_count, n)
        }
        findPreference<Preference>("panelDisplay")?.summary = panelDisplaySummary()
        setCloudStatusSummary()
        setNasStatusSummary()
        setFolderStatusSummary()
        setGraceSummaries()
    }

    /** 消したゲームの猶予（項目45）：消えたゲームと残り日数を各節の要約へ出す */
    private fun setGraceSummaries() {
        val ctx = requireContext()
        for ((key, backend) in listOf(
            "cloudGrace" to SyncState.BACKEND_CLOUD,
            "nasGrace" to SyncState.BACKEND_NAS,
            "folderGrace" to SyncState.BACKEND_FOLDER
        )) {
            val pref = findPreference<androidx.preference.ListPreference>(key) ?: continue
            val base = getString(R.string.sync_grace_summary)
            val gone = if (SyncGrace.graceDays(ctx, backend) == SyncGrace.FOREVER) emptyList()
                else SyncGrace.departed(ctx, backend)
            pref.summary = if (gone.isEmpty()) base
                else base + "\n" + gone.joinToString("\n") {
                    getString(R.string.sync_grace_left, it.ex.saveKey, maxOf(it.daysLeft, 0))
                }
        }
    }

    /** パネルを出す画面の要約（自動／選んだ画面の名前。選んだ画面が無くなっていたら自動として出す） */
    private fun panelDisplaySummary(): String {
        val saved = runCatching { GameConfig.globalPrefs(requireContext()).getString("panelDisplay", "auto") }.getOrNull() ?: "auto"
        val id = saved.toIntOrNull() ?: return getString(R.string.panel_display_auto)
        val dm = requireContext().getSystemService(android.hardware.display.DisplayManager::class.java)
        val d = dm?.getDisplays(android.hardware.display.DisplayManager.DISPLAY_CATEGORY_PRESENTATION)?.firstOrNull { it.displayId == id }
        return d?.name ?: getString(R.string.panel_display_auto)
    }

    /** パネルを出す画面を選ぶ（自動／いまある 2 つ目の画面から） */
    private fun showPanelDisplayPicker() {
        val ctx = requireContext()
        val dm = ctx.getSystemService(android.hardware.display.DisplayManager::class.java)
        val displays = dm?.getDisplays(android.hardware.display.DisplayManager.DISPLAY_CATEGORY_PRESENTATION)?.toList() ?: emptyList()
        if (displays.isEmpty()) {
            android.widget.Toast.makeText(ctx, R.string.panel_display_none, android.widget.Toast.LENGTH_SHORT).show()
            return
        }
        val prefs = GameConfig.globalPrefs(ctx)
        val saved = runCatching { prefs.getString("panelDisplay", "auto") }.getOrNull() ?: "auto"
        val labels = mutableListOf(getString(R.string.panel_display_auto))
        val values = mutableListOf("auto")
        for (d in displays) {
            labels += d.name
            values += d.displayId.toString()
        }
        val checked = values.indexOf(saved).coerceAtLeast(0)
        PadDialog(ctx)
            .setTitle(R.string.pg_panelDisplay_title)
            .setSingleChoiceItems(labels.toTypedArray(), checked) { dialog, which ->
                prefs.edit().putString("panelDisplay", values[which]).apply()
                dialog.dismiss()
                if (isAdded) updateSummaries()
            }
            .setNegativeButton(android.R.string.cancel, null)
            .show()
    }

    /** 同期の進み具合（項目19）：走っている間は副題をその都度合わせる */
    private val syncProgressListener: () -> Unit = { if (isAdded) updateSummaries() }

    override fun onResume() {
        super.onResume()
        updateSummaries() // スキンを探す画面から戻ったときなど
        updatePadChecker()
        setUpdateStatusSummary() // 項目4：閉じている間のチェック結果も合わせる
        SyncProgress.addListener(syncProgressListener)
        Updater.addCheckListener(updateCheckListener)
        context?.getSystemService(android.hardware.input.InputManager::class.java)?.registerInputDeviceListener(padListener, null)
    }

    override fun onPause() {
        super.onPause()
        SyncProgress.removeListener(syncProgressListener)
        Updater.removeCheckListener(updateCheckListener)
        context?.getSystemService(android.hardware.input.InputManager::class.java)?.unregisterInputDeviceListener(padListener)
    }

    /** ボタンチェッカーは、外付けのコントローラーがつながっているときだけ出す（つないだ・外したらすぐ合わせる） */
    private fun updatePadChecker() {
        findPreference<Preference>("padChecker")?.isVisible = PadChecker.hasExternalPad()
        updatePadBattery()
    }

    /** コントローラーの電池残量は、残量が取れる機器があるときだけ出す（取れない機器については何も出さない）。
     * 読むのは画面に戻ったときと機器の抜き差しのときだけ（ポーリングはしない） */
    private fun updatePadBattery() {
        val pref = findPreference<Preference>("padBattery") ?: return
        val list = PadBattery.readings()
        pref.isVisible = list.isNotEmpty()
        if (list.isNotEmpty()) {
            pref.summary = list.joinToString("\n") { r ->
                getString(R.string.padbat_line, r.name, r.level) +
                    if (r.charging) getString(R.string.padbat_charging) else ""
            }
        }
    }
    private val padListener = object : android.hardware.input.InputManager.InputDeviceListener {
        override fun onInputDeviceAdded(deviceId: Int) = updatePadChecker()
        override fun onInputDeviceRemoved(deviceId: Int) = updatePadChecker()
        override fun onInputDeviceChanged(deviceId: Int) = updatePadChecker()
    }

    /** 第31弾：No-Intro の照合表をネットから取る（裏で） */
    private fun downloadDats() {
        val ctx = requireContext().applicationContext
        Toast.makeText(ctx, R.string.dat_downloading, Toast.LENGTH_SHORT).show()
        Thread {
            val added = runCatching { RomCheck.downloadDats(ctx) }.getOrDefault(-1)
            activity?.runOnUiThread {
                if (added < 0) Toast.makeText(ctx, R.string.dat_download_failed, Toast.LENGTH_LONG).show()
                else Toast.makeText(ctx, ctx.getString(R.string.dat_imported, added, RomCheck.datCount(ctx)), Toast.LENGTH_LONG).show()
                if (isAdded) updateSummaries()
            }
        }.apply { isDaemon = true }.start()
    }

    override fun onPreferenceTreeClick(preference: Preference): Boolean {
        val key = preference.key ?: return super.onPreferenceTreeClick(preference)
        when {
            key == "keymap" -> KeyMapDialog.show(requireContext())
            key == "keymap_func" -> KeyMapDialog.showFunctions(requireContext())
            key == "panelEdit" -> startActivity(android.content.Intent(requireContext(), PanelEditActivity::class.java))
            key == "qrShare" -> startActivity(android.content.Intent(requireContext(), QrShareActivity::class.java))
            key == "panelDisplay" -> showPanelDisplayPicker()
            key == "shellGb" || key == "shellGba" -> ShellPicker.show(requireContext(), key == "shellGba", { updateSummaries() })
            key == "shellBrowse" -> SkinBrowserActivity.open(requireContext())
            key == "shellImport" -> pickShellFile.launch(arrayOf("*/*"))
            key == "shellImportFolder" -> pickShellFolder.launch(null)
            key == "shellDelete" -> {
                val list = Shell.imported(requireContext())
                if (list.isEmpty()) Toast.makeText(requireContext(), R.string.shell_none_imported, Toast.LENGTH_SHORT).show()
                else PadDialog(requireContext())
                    .setTitle(preference.title)
                    .setItems(list.map { it.second }.toTypedArray()) { _, which ->
                        val id = list[which].first
                        Shell.delete(requireContext(), id)
                        val e = GameConfig.globalPrefs(requireContext()).edit()
                        for (gba in listOf(false, true)) if (runCatching { GameConfig.globalPrefs(requireContext()).getString(Shell.prefKey(gba), "") }.getOrNull() == id) e.putString(Shell.prefKey(gba), "")
                        e.apply()
                        updateSummaries()
                    }.show()
            }
            key == "cloudAccount" -> {
                val ctx = requireContext()
                if (CloudSync.isSignedIn(ctx)) {
                    PadDialog(ctx)
                        .setTitle(CloudSync.accountEmail(ctx) ?: getString(R.string.cloud_account_title))
                        .setItems(arrayOf(getString(R.string.cloud_sign_out))) { _, _ ->
                            CloudSync.signOut(ctx) { if (isAdded) updateSummaries() }
                        }
                        .setNegativeButton(android.R.string.cancel, null)
                        .show()
                } else {
                    startCloudSignIn()
                }
            }
            key == "cloudAccountSwitch" -> {
                val ctx = requireContext()
                val from = CloudAccounts.pendingFrom(ctx)
                val to = CloudSync.accountEmail(ctx)
                if (from != null && to != null) {
                    AlertDialog.Builder(ctx)
                        .setTitle(R.string.sync_account_switch_title)
                        .setMessage(getString(R.string.sync_account_switch_message, from, to))
                        .setPositiveButton(R.string.sync_account_switch_action) { _, _ ->
                            CloudAccounts.acknowledge(ctx) { if (isAdded) updateSummaries() }
                        }
                        .setNegativeButton(android.R.string.cancel, null)
                        .show()
                }
            }
            key == "cloudSyncNow" -> {
                val ctx = requireContext()
                if (!CloudSync.isSignedIn(ctx)) Toast.makeText(ctx, R.string.cloud_need_signin, Toast.LENGTH_SHORT).show()
                else {
                    cloudAuthRetryUsed = false
                    startCloudSync()
                }
            }
            key == "cloudHistory" -> {
                val ctx = requireContext()
                if (!CloudSync.isSignedIn(ctx)) Toast.makeText(ctx, R.string.cloud_need_signin, Toast.LENGTH_SHORT).show()
                else activity?.let { SyncUi.showCloudHistory(it) }
            }
            key == "cloudTest" -> {
                val ctx = requireContext()
                if (!CloudSync.isSignedIn(ctx)) Toast.makeText(ctx, R.string.cloud_need_signin, Toast.LENGTH_SHORT).show()
                else startCloudTest()
            }
            key == "cloudBrowse" -> {
                val ctx = requireContext()
                if (!CloudSync.isSignedIn(ctx)) Toast.makeText(ctx, R.string.cloud_need_signin, Toast.LENGTH_SHORT).show()
                else activity?.let { SyncUi.showCloudBrowse(it, RomStore(ctx)) }
            }
            key == "cloudDevices" -> {
                val ctx = requireContext()
                if (!CloudSync.isSignedIn(ctx)) Toast.makeText(ctx, R.string.cloud_need_signin, Toast.LENGTH_SHORT).show()
                else activity?.let { SyncUi.showCloudDevices(it) }
            }
            key == "cloudShare" -> {
                val ctx = requireContext()
                if (!CloudSync.isSignedIn(ctx)) Toast.makeText(ctx, R.string.cloud_need_signin, Toast.LENGTH_SHORT).show()
                else activity?.let { SyncUi.showCloudSharePicker(it, RomStore(ctx)) }
            }
            key == "cloudSyncLog" -> {
                startActivity(SyncLogActivity.intent(requireContext(), SyncState.BACKEND_CLOUD))
            }
            key == "cloudOrphans" -> {
                val ctx = requireContext()
                if (!CloudSync.isSignedIn(ctx)) Toast.makeText(ctx, R.string.cloud_need_signin, Toast.LENGTH_SHORT).show()
                else startActivity(SyncOrphansActivity.intent(ctx, SyncState.BACKEND_CLOUD))
            }
            key == "cloudUsage" -> {
                cloudUsageLoaded = false
                setCloudStatusSummary()
            }
            key == "cloudRestore" -> {
                val ctx = requireContext()
                if (!CloudSync.isSignedIn(ctx)) Toast.makeText(ctx, R.string.cloud_need_signin, Toast.LENGTH_SHORT).show()
                else startCloudRestore()
            }
            key == "cloudReset" -> {
                confirmSyncReset(listOf(SyncState.BACKEND_CLOUD), listOf(SyncMeta.PROVIDER_CLOUD))
            }
            key == "nasServers" -> showNasServerPicker()
            key == "nasRemoveServer" -> showNasRemoveServer()
            key == "nasFolder" -> showNasFolderPicker()
            key == "nasHistory" -> {
                val ctx = requireContext()
                if (!NasSync.isConfigured(ctx)) Toast.makeText(ctx, R.string.nas_need_config, Toast.LENGTH_SHORT).show()
                else activity?.let { SyncUi.showNasHistory(it) }
            }
            key == "nasTest" -> {
                val ctx = requireContext()
                if (!NasSync.isConfigured(ctx)) Toast.makeText(ctx, R.string.nas_need_config, Toast.LENGTH_SHORT).show()
                else startNasTest()
            }
            key == "nasBrowse" -> {
                val ctx = requireContext()
                if (!NasSync.isConfigured(ctx)) Toast.makeText(ctx, R.string.nas_need_config, Toast.LENGTH_SHORT).show()
                else activity?.let { SyncUi.showNasBrowse(it, RomStore(ctx)) }
            }
            key == "nasDevices" -> {
                val ctx = requireContext()
                if (!NasSync.isConfigured(ctx)) Toast.makeText(ctx, R.string.nas_need_config, Toast.LENGTH_SHORT).show()
                else activity?.let { SyncUi.showNasDevices(it) }
            }
            key == "nasSyncLog" -> {
                startActivity(SyncLogActivity.intent(requireContext(), SyncState.BACKEND_NAS))
            }
            key == "nasOrphans" -> {
                val ctx = requireContext()
                if (!NasSync.isConfigured(ctx)) Toast.makeText(ctx, R.string.nas_need_config, Toast.LENGTH_SHORT).show()
                else startActivity(SyncOrphansActivity.intent(ctx, SyncState.BACKEND_NAS))
            }
            key == "nasUsage" -> {
                nasUsageLoaded = false
                setNasStatusSummary()
            }
            key == "nasRestore" -> {
                val ctx = requireContext()
                if (!NasSync.isConfigured(ctx)) Toast.makeText(ctx, R.string.nas_need_config, Toast.LENGTH_SHORT).show()
                else startNasRestore()
            }
            key == "nasReset" -> {
                confirmSyncReset(listOf(SyncState.BACKEND_NAS), listOf(SyncMeta.PROVIDER_NAS))
            }
            key == "nasSyncNow" -> {
                val ctx = requireContext()
                if (!NasSync.isConfigured(ctx)) Toast.makeText(ctx, R.string.nas_need_config, Toast.LENGTH_SHORT).show()
                else startNasSync()
            }
            key == "cloudPreview" -> {
                val ctx = requireContext()
                if (!CloudSync.isSignedIn(ctx)) Toast.makeText(ctx, R.string.cloud_need_signin, Toast.LENGTH_SHORT).show()
                else activity?.let { SyncPreview.show(it, SyncPreview.cloudSource(it)) }
            }
            key == "nasPreview" -> {
                val ctx = requireContext()
                if (!NasSync.isConfigured(ctx)) Toast.makeText(ctx, R.string.nas_need_config, Toast.LENGTH_SHORT).show()
                else activity?.let { SyncPreview.show(it, SyncPreview.nasSource(it)) }
            }
            key == "folderSelect" -> {
                folderPickMode = FolderPickMode.Primary
                pickFolderSyncTree.launch(null)
            }
            key == "folderDestinations" -> {
                showFolderDestinations()
            }
            key == "folderSyncNow" -> {
                val ctx = requireContext()
                if (!FolderSync.isConfigured(ctx)) Toast.makeText(ctx, R.string.folder_not_set, Toast.LENGTH_SHORT).show()
                else startFolderSync()
            }
            key == "folderPreview" -> {
                val ctx = requireContext()
                if (!FolderSync.isConfigured(ctx)) Toast.makeText(ctx, R.string.folder_not_set, Toast.LENGTH_SHORT).show()
                else activity?.let { SyncPreview.show(it, SyncPreview.folderSource(it)) }
            }
            key == "folderSyncLog" -> {
                startActivity(SyncLogActivity.intent(requireContext(), SyncState.BACKEND_FOLDER))
            }
            key == "folderOrphans" -> {
                val ctx = requireContext()
                if (!FolderSync.isConfigured(ctx)) Toast.makeText(ctx, R.string.folder_not_set, Toast.LENGTH_SHORT).show()
                else startActivity(SyncOrphansActivity.intent(ctx, SyncState.BACKEND_FOLDER))
            }
            key == "folderRestore" -> {
                val ctx = requireContext()
                if (!FolderSync.isConfigured(ctx)) Toast.makeText(ctx, R.string.folder_not_set, Toast.LENGTH_SHORT).show()
                else startFolderRestore()
            }
            key == "folderHistory" -> {
                val ctx = requireContext()
                if (!FolderSync.isConfigured(ctx)) Toast.makeText(ctx, R.string.folder_not_set, Toast.LENGTH_SHORT).show()
                else showFolderHistory()
            }
            key == "folderTest" -> {
                val ctx = requireContext()
                if (!FolderSync.isConfigured(ctx)) Toast.makeText(ctx, R.string.folder_not_set, Toast.LENGTH_SHORT).show()
                else startFolderTest()
            }
            key == "folderBrowse" -> {
                val ctx = requireContext()
                if (!FolderSync.isConfigured(ctx)) Toast.makeText(ctx, R.string.folder_not_set, Toast.LENGTH_SHORT).show()
                else activity?.let { SyncUi.showFolderBrowse(it, RomStore(ctx)) }
            }
            key == "folderDevices" -> {
                val ctx = requireContext()
                if (!FolderSync.isConfigured(ctx)) Toast.makeText(ctx, R.string.folder_not_set, Toast.LENGTH_SHORT).show()
                else activity?.let { SyncUi.showFolderDevices(it) }
            }
            key == "folderReset" -> {
                val ctx = requireContext()
                // フォルダ同期は同期先ごとの記録を全部落とす（追加の同期先を含む）
                val backends = FolderSync.destinationBackends(ctx).ifEmpty { listOf(SyncState.BACKEND_FOLDER) }
                confirmSyncReset(backends, backends)
            }
            key == "settingsBackupExport" -> exportSettingsBackup.launch(SettingsBackup.FILE_NAME)
            key == "settingsBackupImport" -> importSettingsBackup.launch(arrayOf("application/json", "text/plain", "*/*"))
            key == "log" -> LogDialog.show(requireContext())
            key == "padCalibrate" -> activity?.let { a -> PadCalibrate.show(a) { updateSummaries() } }
            key == "padChecker" -> activity?.let { a -> PadChecker.show(a) }
            key == "resetAll" -> {
                val ctx = requireContext()
                PadDialog(ctx)
                    .setTitle(R.string.reset_confirm_title)
                    .setMessage(R.string.reset_confirm_msg)
                    .setNegativeButton(android.R.string.cancel, null)
                    .setPositiveButton(R.string.reset_do) { _, _ ->
                        SettingsReset.resetAll(ctx)
                        // ウィジェットの表示モードも初期値へ戻るので、普通に変えたときと
                        // 同じく置いてあるウィジェットへ反映する（リセットは保存値を消す
                        // だけで、反映は行われないため。消し終わったあとなので、反映は
                        // 次の描画タイミングにずらす）
                        view?.post { RecentGamesWidget.refresh(ctx) }
                        Toast.makeText(ctx, R.string.reset_done, Toast.LENGTH_LONG).show()
                        activity?.recreate()
                    }
                    .show()
            }
            key == "crashLogFolder" -> {
                val ctx = requireContext()
                val items = arrayListOf(getString(R.string.crashlog_zip), getString(R.string.crashlog_open))
                PadDialog(ctx)
                    .setTitle(preference.title)
                    .setItems(items.toTypedArray()) { _, which ->
                        when (which) {
                            0 -> exportLogZip.launch(CrashLog.zipName())
                            else -> if (!CrashLog.openFolder(ctx)) Toast.makeText(ctx, R.string.crashlog_open_failed, Toast.LENGTH_LONG).show()
                        }
                    }
                    .show()
            }
            key == "storageUsage" -> {
                startActivity(Intent(requireContext(), StorageActivity::class.java))
            }
            key == "sw2pads" -> {
                startActivity(Intent(requireContext(), Sw2PadActivity::class.java))
            }
            key == "allSaveBackup" -> {
                startActivity(Intent(requireContext(), AllBackupActivity::class.java))
            }
            key == "dat" -> {
                // 第31弾：ネットから取る（libretro-database）・ファイルから足す・消す
                val items = arrayListOf(getString(R.string.dat_download), getString(R.string.dat_add))
                if (RomCheck.datCount(requireContext()) > 0) items += getString(R.string.dat_clear)
                PadDialog(requireContext())
                    .setTitle(preference.title)
                    .setItems(items.toTypedArray()) { _, which ->
                        when (which) {
                            0 -> downloadDats()
                            1 -> pickDat.launch(arrayOf("*/*"))
                            else -> {
                                RomCheck.clearDats(requireContext())
                                findPreference<Preference>("dat")?.setSummary(R.string.dat_summary)
                            }
                        }
                    }.show()
            }
            key == "overrides" -> {
                if (store.overridesFile().exists()) {
                    PadDialog(requireContext())
                        .setTitle(preference.title)
                        .setItems(arrayOf(getString(R.string.overrides_pick), getString(R.string.overrides_remove))) { _, which ->
                            if (which == 0) pickOverrides.launch(arrayOf("*/*")) else { store.overridesFile().delete(); updateSummaries(); findPreference<Preference>("overrides")?.setSummary(R.string.overrides_summary) }
                        }.show()
                } else {
                    pickOverrides.launch(arrayOf("*/*"))
                }
            }
            key == "otherSaveFolder" -> {
                if (OtherSaves.summary(requireContext()) == null) pickOtherSaves()
                else PadDialog(requireContext())
                    .setTitle(R.string.pg_otherSaveFolder_title)
                    .setItems(arrayOf(getString(R.string.folder_change), getString(R.string.folder_clear))) { _, which ->
                        if (which == 0) pickOtherSaves()
                        else { OtherSaves.setFolder(requireContext(), null); SaveSync.setFolder(requireContext(), null); updateSummaries() }
                    }
                    .show()
            }
            key == "romFolder" -> {
                if (store.romFolder() == null) {
                    pickFolder()
                } else {
                    PadDialog(requireContext())
                        .setTitle(R.string.folder_title)
                        .setItems(arrayOf(getString(R.string.folder_change), getString(R.string.folder_rescan), getString(R.string.folder_clear))) { _, which ->
                            when (which) {
                                0 -> pickFolder()
                                1 -> {
                                    val ctx = requireContext().applicationContext
                                    io.execute {
                                        val n = store.scanRomFolder()
                                        activity?.runOnUiThread { Toast.makeText(ctx, ctx.getString(R.string.folder_scanned, n), Toast.LENGTH_LONG).show() }
                                    }
                                }
                                2 -> { store.setRomFolder(null); updateSummaries() }
                            }
                        }.show()
                }
            }
            key.startsWith("bios_") -> {
                val b = RomStore.Bios.valueOf(key.removePrefix("bios_"))
                if (store.biosFile(b).exists()) {
                    PadDialog(requireContext())
                        .setTitle(preference.title)
                        .setItems(arrayOf(getString(R.string.bios_pick), getString(R.string.bios_remove))) { _, which ->
                            if (which == 0) { biosTarget = b; pickBios.launch(arrayOf("*/*")) } else { store.biosFile(b).delete(); updateSummaries() }
                        }.show()
                } else {
                    biosTarget = b
                    pickBios.launch(arrayOf("*/*"))
                }
            }
            else -> return super.onPreferenceTreeClick(preference)
        }
        return true
    }
}

/** ゲームごとの設定 */
class GameSettingsFragment : PreferenceFragmentCompat() {
    companion object {
        /** GBA のゲームだけで使う設定 */
        private val GBA_ONLY = setOf("saveType", "rtcForce", "saveConvert", "hwRumble", "hwTilt", "hwGyro", "hwLight", "gbPlayer", "lightMode",
            "battlechip", "battlechipFlavor", "dolphinHost", "dolphinSearch", "audioHle", "vbaBugCompat", "mirroring", "idleLoop", "flashId",
            "romPad", "gbaPrefetch", "gbaRamInit", "rtcTzFix", "gbaGpioDevice", "romFlashIntel", "saveTiming", "wirelessAdapter")
        /** GB・GBC のゲームだけで使う設定 */
        private val GB_ONLY = setOf("gbModel", "sgbBorders", "gbColors", "gbPalette", "gbMbc", "gbSramMax", "gbRamInit", "noHaltBug", "rtcAlign",
            "barcodeBoy", "turboFile", "turboFileCard", "turboFileProtect", "dmg07", "fullChanger", "printer", "mobileAdapter")
    }

    private lateinit var store: RomStore
    private lateinit var romName: String

    override fun onViewCreated(view: android.view.View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)
        // コントローラー接続時：開いた直後から先頭の行に選択がある状態にする（共通の設定と同じ）
        armSettingsInitialFocus(null)
        consumePendingFocus()
        // 項目ごとの初期値戻し（長押し）
        armSettingsItemReset { p -> confirmSettingsItemReset(p) { k -> reloadAfterItemReset(k) } }
    }

    /** 項目ごとのリセットのあと：画面を作り直し、戻した項目の行へ寄せる */
    private fun reloadAfterItemReset(key: String) {
        onCreatePreferences(null, null)
        // 作り直しで副題が XML の既定へ戻るため、現在の状態へ合わせ直す（共通側と同じ）
        updateSummaries()
        scrollToSettingsKey(key)
    }

    private val pickPatch = registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) {
            val ctx = requireContext().applicationContext
            val act = requireActivity()
            // 写しは最大128MBまでありうるので裏で行い（枠・コンパニオンの取り込みと同じ作法）、結果だけ画面へ返す
            Thread {
                val ok = store.addPatch(romName, uri)
                act.runOnUiThread {
                    if (!isAdded) return@runOnUiThread
                    Toast.makeText(ctx, if (ok) R.string.patch_set else R.string.patch_failed, Toast.LENGTH_SHORT).show()
                    if (ok) {
                        // 元の ROM の版が合っているか・ほかのパッチと同じ場所を書き換えていないかを確かめる（裏で）
                        Thread {
                            val notes = runCatching {
                                val entry = store.listRoms().firstOrNull { it.name == romName }
                                val rom = entry?.let { store.prepareForLaunch(it) }
                                if (rom != null) store.checkPatches(rom, romName) else emptyList()
                            }.getOrDefault(emptyList())
                            if (notes.isNotEmpty()) act.runOnUiThread {
                                if (!act.isFinishing) PadDialog(act)
                                    .setTitle(R.string.patch_check_title)
                                    .setMessage(notes.joinToString("\n\n"))
                                    .setPositiveButton(android.R.string.ok, null)
                                    .show()
                            }
                        }.start()
                    }
                    reopenForNewKey()
                }
            }.start()
        }
    }
    private fun importKindLabel(k: SaveConvert.Kind): String? = when (k) {
        SaveConvert.Kind.DESMUME -> "DeSmuME"
        SaveConvert.Kind.NOCASH -> "NO\$GBA"
        SaveConvert.Kind.GB_RTC_GAMBATTE -> getString(R.string.kind_gambatte)
        SaveConvert.Kind.TRIMMED -> getString(R.string.kind_trimmed)
        SaveConvert.Kind.SHARKPORT -> "GameShark（SharkPort）"
        SaveConvert.Kind.GSV -> "Action Replay（GSV）"
        else -> null
    }
    private val pickSave = registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) {
            val ctx = requireContext().applicationContext
            val act = requireActivity()
            // 取り込みは最大32MBの読みと変換があるので裏で行い（パッチ取り込みと同じ作法）、結果だけ画面へ返す
            Thread {
                val ok = store.importSave(romName, uri)
                val sizeRejected = store.lastImportSizeRejected
                val kind = store.lastImportKind
                // 電池セーブの大きさから GBA のセーブの種類が分かれば、合わせるか聞く
                val size = store.saveFile(romName).length()
                act.runOnUiThread {
                    if (!isAdded) return@runOnUiThread
                    val failText = if (sizeRejected) R.string.save_import_wrong_size else R.string.save_import_failed
                    Toast.makeText(ctx, if (ok) R.string.save_imported else failText, Toast.LENGTH_SHORT).show()
                    if (ok) importKindLabel(kind)?.let { Toast.makeText(ctx, getString(R.string.save_import_kind, it), Toast.LENGTH_LONG).show() }
                    val guess = Diagnose.saveTypeBySize(size)
                    val current = runCatching { preferenceManager.sharedPreferences?.getString("saveType", "-1") }.getOrNull() ?: "-1"
                    if (ok && guess != null && guess.first != current && romName.substringAfterLast('.').lowercase() in setOf("gba", "agb")) {
                        PadDialog(act)
                            .setMessage(getString(R.string.save_size_hint, size / 1024.0, getString(guess.second)))
                            .setPositiveButton(R.string.save_size_apply) { _, _ ->
                                preferenceManager.sharedPreferences?.edit()?.putString("saveType", guess.first)?.apply()
                                findPreference<ListPreference>("saveType")?.value = guess.first
                            }
                            .setNegativeButton(R.string.save_size_keep, null)
                            .show()
                    }
                }
            }.start()
        }
    }
    private val exportSave = registerForActivityResult(ActivityResultContracts.CreateDocument("application/octet-stream")) { uri ->
        if (uri != null) {
            val ctx = requireContext().applicationContext
            val act = requireActivity()
            // 書き出しはセーブ全体の写しなので裏で行い、結果だけ画面へ返す
            Thread {
                val ok = store.exportSave(romName, uri)
                act.runOnUiThread {
                    if (!isAdded) return@runOnUiThread
                    Toast.makeText(ctx, if (ok) R.string.save_exported else R.string.save_export_failed, Toast.LENGTH_SHORT).show()
                }
            }.start()
        }
    }
    /** セーブデータを直接取り込む（選択できるセーブとして取り込む。本体のセーブには触らない） */
    private val pickSaveDirect = registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) {
            val ctx = requireContext().applicationContext
            val act = requireActivity()
            // 取り込みは最大32MBの読みと変換があるので裏で行い、結果だけ画面へ返す
            Thread {
                val created = store.importSaveAsProfile(romName, uri)
                val sizeRejected = store.lastImportSizeRejected
                val kind = store.lastImportKind
                act.runOnUiThread {
                    if (!isAdded) return@runOnUiThread
                    val failText = if (sizeRejected) R.string.save_import_wrong_size else R.string.save_import_failed
                    Toast.makeText(ctx, if (created != null) R.string.save_imported_direct else failText, Toast.LENGTH_SHORT).show()
                    if (created != null) {
                        importKindLabel(kind)?.let { Toast.makeText(ctx, getString(R.string.save_import_kind, it), Toast.LENGTH_LONG).show() }
                        updateSummaries()
                    }
                }
            }.start()
        }
    }
    /** コンパニオンをファイルから直接取り込む（zip のパック / プロファイルやデイジーの JSON） */
    private val pickCompanionFile = registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) importCompanion { CompanionChoice.importFromFile(it, companionKey(), uri) }
    }
    /** コンパニオンをフォルダから直接取り込む（パックのフォルダ） */
    private val pickCompanionFolder = registerForActivityResult(ActivityResultContracts.OpenDocumentTree()) { uri ->
        if (uri != null) importCompanion { CompanionChoice.importFromTree(it, companionKey(), uri) }
    }

    private fun companionKey(): String = GameConfig.gamePrefsName(store, romName)

    /** コンパニオンの取り込み（読み込みと展開があるので裏で行い、終わったら項目の表示を直す） */
    private fun importCompanion(block: (android.content.Context) -> CompanionChoice.Imported?) {
        val ctx = requireContext()
        val appCtx = ctx.applicationContext
        Toast.makeText(ctx, R.string.companion_importing, Toast.LENGTH_SHORT).show()
        Thread {
            val imported = runCatching { block(appCtx) }.getOrNull()
            activity?.runOnUiThread {
                if (!isAdded) return@runOnUiThread
                Toast.makeText(ctx, if (imported != null) R.string.companion_imported else R.string.companion_import_failed, Toast.LENGTH_SHORT).show()
                if (imported != null) setupCompanionItems()
            }
        }.start()
    }

    override fun onCreatePreferences(savedInstanceState: Bundle?, rootKey: String?) {
        store = RomStore(requireContext())
        romName = requireArguments().getString(SettingsActivity.EXTRA_ROM)!!
        preferenceManager.sharedPreferencesName = GameConfig.gamePrefsName(store, romName)
        preferenceManager.sharedPreferencesMode = CoreSwitch.prefsMode() // 開発版のコアは別のプロセスで動くので、毎回読み直す
        // 太陽センサーのスイッチ用：明示的に保存された値があるかを、画面を作る前に見ておく
        // （スイッチは表示されるだけで既定値が保存されるため、作った後では未設定と区別できない）
        val hwLightSet = hwLightExplicitlySet()
        setPreferencesFromResource(R.xml.prefs_game, rootKey)
        preferenceScreen.allowMultiLineTitles()
        hideOtherPlatform()
        // 太陽センサー：未設定だったときは、画面を作っただけで保存された既定値（オフ）を
        // 取り消して未設定に戻す（未設定と明示的な値の区別を、開いただけで消さない）
        if (!hwLightSet) {
            val gamePrefs = GameConfig.gamePrefs(requireContext(), store, romName)
            if (gamePrefs.contains("hwLight")) gamePrefs.edit().remove("hwLight").apply()
            // 未設定のとき GameConfig が自動で有効にするゲーム（ボクらの太陽など）では、
            // スイッチの表示も実際の動作に合わせてオンにする。ただし表示合わせでは
            // 保存しない（保存は利用者がスイッチを切り替えたときだけ）
            if (isLightSensorGame()) {
                findPreference<SwitchPreferenceCompat>("hwLight")?.let { sw ->
                    sw.isPersistent = false
                    sw.isChecked = true
                    sw.isPersistent = true
                }
            }
        }
        // スーパーゲームボーイに対応していないソフトには専用の枠が無いので、枠の設定は出さない（紛らわしいため）
        if (!sgbCapable()) findPreference<Preference>("sgbBorders")?.isVisible = false
        // mGBA の版を選べるのは、安定版のアプリ（開発版のコアも入っている）だけ
        findPreference<ListPreference>("core")?.isVisible = CoreSwitch.devCoreAvailable(requireContext())
        // モノクロ GB の色の一覧は mGBA から取る
        findPreference<ListPreference>("gbPalette")?.let { p ->
            val names = runCatching { NativeLib.getGbPaletteNames() }.getOrDefault(emptyArray())
            p.entries = arrayOf<CharSequence>(getString(R.string.palette_default)) + names
            p.entryValues = arrayOf<CharSequence>("") + names.indices.map { it.toString() }
        }
        // タイムゾーンの一覧
        findPreference<ListPreference>("rtcZone")?.let { p ->
            val ids = java.util.TimeZone.getAvailableIDs().filter { it.contains('/') && !it.startsWith("Etc/") && !it.startsWith("SystemV/") }.sorted()
            p.entries = arrayOf<CharSequence>(getString(R.string.rtc_zone_none)) + ids.map { id ->
                val off = java.util.TimeZone.getTimeZone(id).rawOffset / 60000
                String.format(java.util.Locale.US, "%s（UTC%+d:%02d）", id, off / 60, kotlin.math.abs(off % 60))
            }
            p.entryValues = arrayOf<CharSequence>("") + ids
        }
        findPreference<EditTextPreference>("idleLoop")?.setOnBindEditTextListener { it.inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS }
        findPreference<EditTextPreference>("dolphinHost")?.setOnBindEditTextListener { it.inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_URI }
        findPreference<Preference>("dolphinSearch")?.setOnPreferenceClickListener {
            val ctx = requireContext().applicationContext
            Toast.makeText(ctx, R.string.dolphin_searching, Toast.LENGTH_SHORT).show()
            Thread {
                val found = DolphinFinder.find()
                activity?.runOnUiThread {
                    if (found != null) {
                        findPreference<EditTextPreference>("dolphinHost")?.text = found
                        Toast.makeText(ctx, getString(R.string.dolphin_found, found), Toast.LENGTH_LONG).show()
                    } else {
                        Toast.makeText(ctx, R.string.dolphin_not_found, Toast.LENGTH_LONG).show()
                    }
                }
            }.start()
            true
        }
        for (k in listOf("rtcOffsetHours", "battlechip")) {
            findPreference<EditTextPreference>(k)?.setOnBindEditTextListener {
                it.inputType = InputType.TYPE_CLASS_NUMBER or InputType.TYPE_NUMBER_FLAG_SIGNED or InputType.TYPE_NUMBER_FLAG_DECIMAL
            }
        }
        // 上の出し分けで中身が全部隠れた分類（ラベルの分類など）は、見出しごと隠す
        setupCompanionItems()
        setupShinyItem()
        hideEmptyCategories()
        updateSummaries()
    }

    /** 下画面コンパニオンの専用項目（2画面端末でのみ出す。ラベルの取得項目と同じ形） */
    private fun setupCompanionItems() {
        val ctx = requireContext()
        if (!DualScreen.hasSecondScreen(ctx)) {
            findPreference<androidx.preference.PreferenceCategory>("companionCat")?.isVisible = false
            return
        }
        // 大きな ROM（32MB 超）ではコンパニオンを一切関わらせないので、専用項目ごと出さない
        val romEntry = store.listRoms().firstOrNull { it.name == romName }
        if (romEntry != null && CompanionFiles.isBigRom(ctx, romEntry)) {
            findPreference<androidx.preference.PreferenceCategory>("companionCat")?.isVisible = false
            return
        }
        val key = GameConfig.gamePrefsName(store, romName)
        val mapPref = findPreference<Preference>("companionMapInfo")
        val packPref = findPreference<Preference>("companionPackInfo")
        val daisyPref = findPreference<Preference>("companionDaisyInfo")
        val deletePref = findPreference<Preference>("companionDelete")
        fun refresh() {
            // 削除済みのゲームは、未取得ではなく「削除済み（自動でダウンロードしない）」と出す
            val deleted = CompanionFiles.isDeleted(ctx, key)
            mapPref?.summary = getString(
                when {
                    CompanionFiles.hasMap(ctx, key) -> R.string.companion_state_have
                    deleted -> R.string.companion_state_deleted
                    else -> R.string.companion_state_none
                }
            )
            packPref?.summary = getString(
                when {
                    CompanionFiles.hasPack(ctx, key) -> R.string.companion_state_have
                    deleted -> R.string.companion_state_deleted
                    else -> R.string.companion_state_none
                }
            )
            // PokeDaisy 型：データがあるときは状態と帰属表示（GPLv3 §7(b)）を出す
            if (CompanionFiles.hasDaisy(ctx, key)) {
                daisyPref?.summary = getString(R.string.companion_state_have) + "\n" +
                    (CompanionFiles.daisyJson(ctx, key)?.optString("attribution") ?: "")
            } else {
                daisyPref?.summary = getString(
                    if (deleted) R.string.companion_state_deleted else R.string.companion_state_none
                )
            }
            // 削除は、ダウンロード済みの分があるときだけ出す
            deletePref?.isVisible = CompanionFiles.hasMap(ctx, key) ||
                CompanionFiles.hasPack(ctx, key) || CompanionFiles.hasDaisy(ctx, key)
            // このゲームでの書き込み許可は、今使うパックに書き込み権限があるときだけ出す
            val pack = CompanionChoice.chosenPack(ctx, key)?.let { CompanionPack.parse(it.dir) }
            findPreference<SwitchPreferenceCompat>("companionWriteOk")?.isVisible = pack?.canWrite == true
            findPreference<Preference>("companionChoose")?.summary = companionChoiceSummary(ctx, key)
        }
        refresh()
        val fetch = { _: Preference ->
            Toast.makeText(ctx, R.string.companion_fetching, Toast.LENGTH_SHORT).show()
            Thread {
                val entry = store.listRoms().firstOrNull { it.name == romName }
                if (entry != null) CompanionFiles.resolve(ctx.applicationContext, entry, force = true)
                activity?.runOnUiThread {
                    refresh()
                    Toast.makeText(ctx, R.string.companion_fetched, Toast.LENGTH_SHORT).show()
                }
            }.start()
            true
        }
        mapPref?.setOnPreferenceClickListener(fetch)
        packPref?.setOnPreferenceClickListener(fetch)
        daisyPref?.setOnPreferenceClickListener(fetch)
        findPreference<Preference>("companionImport")?.setOnPreferenceClickListener {
            PadDialog(ctx)
                .setTitle(R.string.companion_import_title)
                .setItems(arrayOf(getString(R.string.companion_import_file), getString(R.string.companion_import_folder))) { _, which ->
                    if (which == 0) pickCompanionFile.launch(arrayOf("*/*")) else pickCompanionFolder.launch(null)
                }
                .setNegativeButton(android.R.string.cancel, null)
                .show()
            true
        }
        findPreference<Preference>("companionChoose")?.setOnPreferenceClickListener {
            showCompanionChoose()
            true
        }
        deletePref?.setOnPreferenceClickListener {
            PadDialog(ctx)
                .setTitle(R.string.companion_delete_title)
                .setMessage(R.string.companion_delete_confirm)
                .setPositiveButton(R.string.companion_delete_do) { _, _ ->
                    Thread {
                        CompanionFiles.deleteDownloaded(ctx.applicationContext, key)
                        activity?.runOnUiThread {
                            refresh()
                            Toast.makeText(ctx, R.string.companion_deleted, Toast.LENGTH_SHORT).show()
                        }
                    }.start()
                }
                .setNegativeButton(android.R.string.cancel, null)
                .show()
            true
        }
    }

    /**
     * 「次の色違いまで」表示の項目（対応する第3世代ポケモンのときだけ出す）。
     * 項目は1つだけ置き、開いた先で表示のオン・オフと狙う対象の両方を切り替える。
     * 開いた先の形は、この画面の既存の作法（companionImport や companionChoose と同じ
     * プレーンな Preference ＋ PadDialog）にそろえた：ページ遷移ではなく、
     * その場のダイアログで切り替えて閉じる形。
     */
    private fun setupShinyItem() {
        val pref = findPreference<Preference>("pokeShinyOverlay") ?: return
        if (!shinySupported()) {
            pref.isVisible = false
            return
        }
        pref.setOnPreferenceClickListener {
            showShinyOverlayDialog()
            true
        }
    }

    /** 色違い表示に対応するゲームか（シード表示の対応表にある日・米版の第3世代ポケモンだけ） */
    private fun shinySupported(): Boolean {
        val file = store.listRoms().firstOrNull { it.name == romName }?.let { store.prepareForLaunch(it) } ?: return false
        return PokeSeedTable.forGameCode(store.gameCode(file)) != null
    }

    /** 狙う対象の表示名 */
    private fun shinyTargetLabel(target: PokeShinyTarget): String = getString(
        when (target) {
            PokeShinyTarget.STATIONARY -> R.string.pg_shiny_target_stationary
            PokeShinyTarget.WILD -> R.string.pg_shiny_target_wild
            PokeShinyTarget.EGG -> R.string.pg_shiny_target_egg
        }
    )

    /** 色違い表示の設定ダイアログ（表示のオン・オフ＋狙う対象＋ハックロムの注意書き） */
    private fun showShinyOverlayDialog() {
        val ctx = requireContext()
        val prefs = preferenceManager.sharedPreferences ?: return
        val d = ctx.resources.displayMetrics.density
        val pad = (20 * d).toInt()
        val on = runCatching { prefs.getString("pokeShinyOverlay", "0") }.getOrNull() == "1"
        val current = PokeShinyTarget.fromPref(runCatching { prefs.getString("pokeShinyTarget", null) }.getOrNull())
        val targets = PokeShinyTarget.values()
        val sw = androidx.appcompat.widget.SwitchCompat(ctx).apply {
            text = getString(R.string.pg_shiny_show_label)
            textSize = 16f
            isChecked = on
        }
        val group = android.widget.RadioGroup(ctx).apply { orientation = android.widget.RadioGroup.VERTICAL }
        targets.forEachIndexed { i, t ->
            group.addView(android.widget.RadioButton(ctx).apply {
                id = i + 1
                text = shinyTargetLabel(t)
                textSize = 16f
            })
        }
        group.check(targets.indexOf(current) + 1)
        val box = android.widget.LinearLayout(ctx).apply {
            orientation = android.widget.LinearLayout.VERTICAL
            setPadding(pad, pad / 2, pad, 0)
            addView(sw)
            addView(android.widget.TextView(ctx).apply {
                text = getString(R.string.pg_shiny_target_label)
                textSize = 14f
                setPadding(0, pad / 2, 0, 0)
            })
            addView(group)
            addView(android.widget.TextView(ctx).apply {
                text = getString(R.string.hack_rom_note)
                textSize = 13f
                setPadding(0, pad / 2, 0, 0)
            })
        }
        PadDialog(ctx)
            .setTitle(R.string.pgm_pokeShinyOverlay_title)
            .setView(box)
            .setPositiveButton(android.R.string.ok) { _, _ ->
                val chosen = targets.getOrNull(group.checkedRadioButtonId - 1) ?: current
                prefs.edit()
                    .putString("pokeShinyOverlay", if (sw.isChecked) "1" else "0")
                    .putString("pokeShinyTarget", chosen.prefValue)
                    .apply()
                updateSummaries()
            }
            .setNegativeButton(android.R.string.cancel, null)
            .show()
    }

    /** コンパニオンの選択肢1件の表示名（名前＋方式＋出どころ） */
    private fun companionChoiceLabel(item: CompanionChoice.ChoiceItem): String {
        val kind = when (item.kind) {
            CompanionChoice.KIND_MAP -> getString(R.string.companion_map_title)
            CompanionChoice.KIND_PACK -> getString(R.string.companion_pack_title)
            else -> getString(R.string.companion_daisy_title)
        }
        val src = getString(if (item.imported) R.string.companion_source_imported else R.string.companion_source_auto)
        return getString(R.string.companion_choice_label, item.name.ifEmpty { kind }, kind, src)
    }

    /** 今のコンパニオンの選択の要約（未選択なら「自動」） */
    private fun companionChoiceSummary(ctx: android.content.Context, key: String): String {
        val c = CompanionChoice.choice(ctx, key)
        if (c.isEmpty()) return getString(R.string.companion_choice_auto)
        val item = CompanionChoice.choices(ctx, key).firstOrNull { it.choice == c }
            ?: return getString(R.string.companion_choice_auto)
        return companionChoiceLabel(item)
    }

    /** 使うコンパニオンを選ぶ（未選択＝自動で従来どおり。選ぶと、その1つだけが使われる） */
    private fun showCompanionChoose() {
        val ctx = requireContext()
        val key = companionKey()
        val items = CompanionChoice.choices(ctx, key)
        val current = CompanionChoice.choice(ctx, key)
        val values = ArrayList<String>()
        values += ""
        for (item in items) values += item.choice
        val labels = values.mapIndexed { i, v ->
            val base = if (i == 0) getString(R.string.companion_choice_auto) else companionChoiceLabel(items[i - 1])
            if (v == current) getString(R.string.profile_active_row, base) else base
        }
        PadDialog(ctx)
            .setTitle(R.string.companion_choose_title)
            .setItems(labels.toTypedArray()) { _, which ->
                CompanionChoice.setChoice(ctx, key, values[which])
                Toast.makeText(ctx, R.string.companion_choice_done, Toast.LENGTH_SHORT).show()
                setupCompanionItems()
            }
            .setNegativeButton(android.R.string.cancel, null)
            .show()
    }

    /**
     * 太陽センサーの値が明示的に保存されているか（GameConfig の gameValue が "1" / "0" と読む形だけを「保存あり」とする）。
     * スイッチ（真偽値）でもおすすめ設定の適用（真偽値）でも "1" / "0" の文字列でも、同じ判定になる
     */
    private fun hwLightExplicitlySet(): Boolean = when (val v = GameConfig.gamePrefs(requireContext(), store, romName).all["hwLight"]) {
        is Boolean -> true
        is String -> v == "1" || v == "0"
        is Number -> v.toString() == "1" || v.toString() == "0"
        else -> false
    }

    /**
     * カートリッジに太陽センサーが付いているゲームか（GameConfig.nativeConfig の自動有効の判定と全く同じ。
     * LIGHT_SENSOR_CODES は GameConfig 側が公開していないため、同じ集合をここにも置く）
     */
    private fun isLightSensorGame(): Boolean {
        val file = store.listRoms().firstOrNull { it.name == romName }?.let { store.prepareForLaunch(it) } ?: return false
        val known = runCatching { CompatTable.lookup(requireContext(), file) }.getOrDefault(emptyMap())
        if (known["hwLight"] == "1") return true
        return store.gameCode(file).take(3).uppercase() in setOf("U3I", "U32", "U33")
    }

    /** GBA のゲームでは GB だけの設定を、GB・GBC のゲームでは GBA だけの設定を出さない（拡張子で分からないとき＝zip などは全部出す） */
    private fun hideOtherPlatform() {
        val ext = romName.substringAfterLast('.', "").lowercase()
        val gba = ext in setOf("gba", "agb", "mb")
        val gb = ext in setOf("gb", "gbc", "sgb", "cgb", "dmg")
        if (!gba && !gb) return
        val hide = if (gba) GB_ONLY else GBA_ONLY
        hide.forEach { findPreference<Preference>(it)?.isVisible = false }
        hideEmptyCategories()
    }

    /** 中身が全部隠れた分類は、見出しごと隠す */
    private fun hideEmptyCategories() {
        val root = preferenceScreen
        for (i in 0 until root.preferenceCount) {
            val g = root.getPreference(i) as? androidx.preference.PreferenceGroup ?: continue
            g.isVisible = (0 until g.preferenceCount).any { g.getPreference(it).isVisible }
        }
    }

    // ---- 自分で選んだ枠（ゲームごと） ----
    private val pickBorder = registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri == null) return@registerForActivityResult
        val ctx = requireContext().applicationContext
        Thread {
            val r = CustomBorder.import(ctx, uri)
            activity?.runOnUiThread {
                when (r) {
                    is CustomBorder.Result.Ok -> {
                        setBorder(r.name)
                        Toast.makeText(ctx, getString(R.string.border_imported, r.name), Toast.LENGTH_SHORT).show()
                    }
                    CustomBorder.Result.NoHole -> Toast.makeText(ctx, R.string.border_no_hole, Toast.LENGTH_LONG).show()
                    CustomBorder.Result.NoImage -> Toast.makeText(ctx, R.string.border_no_image, Toast.LENGTH_LONG).show()
                }
            }
        }.start()
    }

    private fun setBorder(name: String) {
        preferenceManager.sharedPreferences?.edit()?.putString("customBorder", name)?.apply()
        updateSummaries()
    }

    /** 枠を、見本の絵を見ながら選ぶ（枠なし・取り込んだ枠・画像から取り込む・消す） */
    private fun showBorders() {
        val ctx = requireContext()
        val names = CustomBorder.list(ctx)
        val current = runCatching { preferenceManager.sharedPreferences?.getString("customBorder", "") }.getOrNull().orEmpty()
        val d = resources.displayMetrics.density
        // 先頭：枠なし、続けて取り込んだ枠、最後：画像から取り込む
        val items = listOf("") + names + listOf("\u0000import")
        val adapter = object : android.widget.BaseAdapter() {
            override fun getCount() = items.size
            override fun getItem(p: Int) = items[p]
            override fun getItemId(p: Int) = p.toLong()
            override fun getView(p: Int, convert: android.view.View?, parent: android.view.ViewGroup?): android.view.View {
                val row = (convert as? android.widget.LinearLayout) ?: android.widget.LinearLayout(ctx).apply {
                    orientation = android.widget.LinearLayout.HORIZONTAL
                    gravity = android.view.Gravity.CENTER_VERTICAL
                    setPadding((16 * d).toInt(), (6 * d).toInt(), (16 * d).toInt(), (6 * d).toInt())
                    addView(android.widget.ImageView(ctx).apply { scaleType = android.widget.ImageView.ScaleType.FIT_CENTER }, android.widget.LinearLayout.LayoutParams((80 * d).toInt(), (64 * d).toInt()))
                    addView(android.widget.TextView(ctx).apply { textSize = 16f; setPadding((14 * d).toInt(), 0, 0, 0) }, android.widget.LinearLayout.LayoutParams(0, android.view.ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
                }
                val id = items[p]
                val img = row.getChildAt(0) as android.widget.ImageView
                val tv = row.getChildAt(1) as android.widget.TextView
                when {
                    id.isEmpty() -> { img.setImageDrawable(null); tv.text = (if (current.isEmpty()) "✓ " else "") + getString(R.string.border_none) }
                    id == "\u0000import" -> { img.setImageResource(R.drawable.ic_add); tv.text = getString(R.string.border_import) }
                    else -> { img.setImageBitmap(CustomBorder.preview(ctx, id, (80 * d).toInt() * 2)); tv.text = (if (id == current) "✓ " else "") + id }
                }
                return row
            }
        }
        val b = PadDialog(ctx)
            .setTitle(R.string.pgm_customBorder_title)
            .setAdapter(adapter) { _, which ->
                val id = items[which]
                if (id == "\u0000import") pickBorder.launch(arrayOf("image/*")) else setBorder(id)
            }
            .setNegativeButton(android.R.string.cancel, null)
        if (names.isNotEmpty()) b.setNeutralButton(R.string.border_delete) { _, _ -> deleteBorders() }
        b.show()
    }

    private fun deleteBorders() {
        val ctx = requireContext()
        val names = CustomBorder.list(ctx)
        if (names.isEmpty()) return
        PadDialog(ctx)
            .setTitle(R.string.border_delete)
            .setItems(names.toTypedArray()) { _, which ->
                val n = names[which]
                CustomBorder.delete(ctx, n)
                if (runCatching { preferenceManager.sharedPreferences?.getString("customBorder", "") }.getOrNull() == n) setBorder("")
                Toast.makeText(ctx, getString(R.string.border_deleted, n), Toast.LENGTH_SHORT).show()
            }
            .setNegativeButton(android.R.string.cancel, null)
            .show()
    }

    private fun updateSummaries() {
        // 色違い表示：オフか、オンなら狙う対象も出す
        findPreference<Preference>("pokeShinyOverlay")?.let { p ->
            val prefs = preferenceManager.sharedPreferences
            val on = runCatching { prefs?.getString("pokeShinyOverlay", "0") }.getOrNull() == "1"
            p.summary = if (!on) {
                getString(R.string.pg_shiny_state_off)
            } else {
                val t = PokeShinyTarget.fromPref(runCatching { prefs?.getString("pokeShinyTarget", null) }.getOrNull())
                getString(R.string.pg_shiny_state_on, shinyTargetLabel(t))
            }
        }
        // コントローラーの割り当て：このゲーム専用があるか、共通を使っているかを出す。「共通へ戻す」は専用があるときだけ出す
        val gamePrefs = preferenceManager.sharedPreferences
        val ownMap = gamePrefs != null && KeyMap.hasGameOverride(gamePrefs)
        val mapStatus = getString(if (ownMap) R.string.keymap_game_own else R.string.keymap_game_global)
        findPreference<Preference>("keymapGame")?.summary = mapStatus
        findPreference<Preference>("keymapGameFunc")?.summary = mapStatus
        findPreference<Preference>("keymapGameReset")?.isVisible = ownMap
        findPreference<Preference>("customBorder")?.summary =
            preferenceManager.sharedPreferences?.getString("customBorder", "").orEmpty().ifEmpty { getString(R.string.border_none) }
        val patches = store.patchesFor(romName)
        findPreference<Preference>("patches")?.summary =
            if (patches.isEmpty()) getString(R.string.patch_none) else patches.joinToString(" → ") { store.patchDisplayName(it) }
        val cheats = CheatFile.load(store.cheatFile(romName))
        findPreference<Preference>("cheats")?.summary = getString(R.string.cheat_count, cheats.size, cheats.count { it.enabled })
        findPreference<Preference>("saveProfiles")?.summary =
            store.activeSaveProfile(romName)?.let { getString(R.string.profile_current, it.name) } ?: getString(R.string.profile_default)
        findPreference<Preference>("saveSelect")?.summary =
            getString(R.string.profile_current, store.selectedSaveProfile(romName)?.name ?: getString(R.string.save_original_name))
        findPreference<Preference>("saveEditor")?.summary =
            getString(R.string.saveedit_count, store.saveEditPlugins(romName).size)
    }

    /** パッチを変えるとセーブ名（＝設定の保存先）が変わるので開き直す（開いた元のメニューも引き継ぐ） */
    private fun reopenForNewKey() {
        activity?.let {
            val origin = (it as? SettingsActivity)?.settingsOrigin
            it.finish()
            SettingsActivity.open(it, romName, origin)
        }
    }

    override fun onResume() {
        super.onResume()
        updateSummaries()
    }

    /** GBC 専用のソフト（ヘッダーの 0x143 が 0xC0）。フォルダの ROM は uri からヘッダーを読む */
    private fun cgbOnly(): Boolean = runCatching {
        val e = store.listRoms().firstOrNull { it.name == romName } ?: return@runCatching false
        val h = store.headerBytes(e) ?: return@runCatching false
        h.size >= 0x150 && h[0x143] == 0xC0.toByte()
    }.getOrDefault(false)

    /**
     * スーパーゲームボーイ対応のソフト（ヘッダーの 0x146 が 0x03 で、旧ライセンシ 0x14B が 0x33）。
     * コアの GBValidModels と同じ判定（RomStore.sgbCapable）。ヘッダーが読めないときは「対応」とみなし、項目を隠さない。
     * フォルダの ROM はファイルを持たないため、前は常に「対応」になって項目が隠れなかった。
     */
    private fun sgbCapable(): Boolean =
        store.sgbCapable(store.listRoms().firstOrNull { it.name == romName })

    /*
     * 「機種」の選択肢は、そのソフトで意味のあるものだけを出す（選べないものをグレーで見せる方式はやめた）。
     *   GBC 専用のソフト：GBC・GBA・おまかせだけ（本物でも GBC・GBA でしか動かない）
     *   スーパーゲームボーイに対応していないソフト：SGB・SGB2 を出さない
     * すでに選べない機種が保存されているときは、その値を書き換えず、ダイアログではどれも選ばれていない状態で出す。
     * 設定の行の要約は保存されている値のまま表示される。表示されている選択肢を選んだときだけ値が変わる。
     */
    override fun onDisplayPreferenceDialog(preference: Preference) {
        val cgb = preference.key == "gbModel" && cgbOnly()
        val noSgb = preference.key == "gbModel" && !sgbCapable()
        if (preference.key == "gbModel" && preference is ListPreference && (cgb || noSgb)) {
            val allValues = preference.entryValues.map { it.toString() }
            val allLabels = preference.entries.map { it.toString() }
            val shown = allValues.indices.filter { i ->
                val v = allValues[i]
                (!cgb || v in setOf("", "CGB", "AGB")) && (!noSgb || v !in setOf("SGB", "SGB2"))
            }
            val values = shown.map { allValues[it] }
            val labels = shown.map { allLabels[it] }
            // 保存されている値が選択肢に無いときは -1（未選択）。キャンセルすれば保存値はそのまま残る
            val cur = values.indexOf(preference.value ?: "")
            val adapter = android.widget.ArrayAdapter(requireContext(), android.R.layout.simple_list_item_single_choice, labels)
            PadDialog(requireContext())
                .setTitle(getString(R.string.pgm_gbModel_title) + if (cgb) "（" + getString(R.string.gbmodel_cgb_only) + "）" else "")
                .setSingleChoiceItems(adapter, cur) { d, which ->
                    if (preference.callChangeListener(values[which])) preference.value = values[which]
                    d.dismiss()
                }
                .setNegativeButton(android.R.string.cancel, null)
                .show()
            return
        }
        super.onDisplayPreferenceDialog(preference)
    }

    /** ゲーム専用の割り当てを開く（無ければ、今の共通の割り当てを写してから開く）。functions = 機能の割り当て */
    private fun showGameKeyMap(functions: Boolean) {
        val gamePrefs = preferenceManager.sharedPreferences ?: return
        KeyMap.ensureGameCopy(GameConfig.globalPrefs(requireContext()), gamePrefs)
        updateSummaries()
        KeyMapDialog.showGame(requireContext(), gamePrefs, functions) { if (isAdded) updateSummaries() }
    }

    /** ゲーム専用の割り当てを消して、共通に戻す */
    private fun resetGameKeyMap() {
        val gamePrefs = preferenceManager.sharedPreferences ?: return
        PadDialog(requireContext())
            .setTitle(R.string.keymap_game_use_global)
            .setMessage(R.string.keymap_game_reset_msg)
            .setPositiveButton(R.string.keymap_game_use_global) { _, _ ->
                KeyMap.resetGameOverride(gamePrefs)
                updateSummaries()
                Toast.makeText(requireContext(), R.string.keymap_game_global, Toast.LENGTH_SHORT).show()
            }
            .setNegativeButton(android.R.string.cancel, null)
            .show()
    }

    override fun onPreferenceTreeClick(preference: Preference): Boolean {
        when (preference.key) {
            "patches" -> showPatches()
            "keymapGame" -> showGameKeyMap(false)
            "keymapGameFunc" -> showGameKeyMap(true)
            "keymapGameReset" -> resetGameKeyMap()
            "customBorder" -> showBorders()
            "panelEditGame" -> PanelEditActivity.openGame(requireContext(), romName)
            "cheats" -> CheatsActivity.open(requireContext(), romName)
            // 取り込みは本体のセーブファイルへ書き込むので、実行中はファイル選び自体を開かない（知らせはプロファイル切り替えと同じ）
            "saveImport" -> {
                if (saveGameRunning()) {
                    Toast.makeText(requireContext(), R.string.profile_running, Toast.LENGTH_LONG).show()
                } else {
                    pickSave.launch(arrayOf("*/*"))
                }
            }
            "saveImportDirect" -> pickSaveDirect.launch(arrayOf("*/*"))
            "saveSelect" -> showSaveSelect()
            "saveExport" -> exportSave.launch(store.saveKey(romName) + ".sav")
            "saveOpenLocation" -> showSaveLocation()
            "saveShare" -> shareSaveData()
            "saveBackup" -> showBackups()
            "saveProfiles" -> showSaveProfiles()
            "saveEditor" -> SaveEditActivity.open(requireContext(), romName)
            "saveConvert" -> showSaveConvert()
            else -> return super.onPreferenceTreeClick(preference)
        }
        return true
    }

    private fun showPatches() {
        val patches = store.patchesFor(romName)
        val items = patches.mapIndexed { i, f -> getString(R.string.patch_item_remove, i + 1, store.patchDisplayName(f)) }.toTypedArray()
        PadDialog(requireContext())
            .setTitle(R.string.patch_title)
            .setItems(items) { _, which ->
                store.removePatch(patches[which])
                reopenForNewKey()
            }
            .setPositiveButton(R.string.patch_add) { _, _ -> pickPatch.launch(arrayOf("*/*")) }
            .setNeutralButton(R.string.patch_remove_all) { _, _ ->
                store.removeAllPatches(romName)
                reopenForNewKey()
            }
            .setNegativeButton(android.R.string.cancel, null)
            .show()
    }

    /** Flash 64KB ⇔ 128KB（ほかのエミュレーターのセーブを合わせる） */
    private fun showSaveConvert() {
        // 本体のセーブファイルを書き換えるので、実行中は止める（知らせはプロファイル切り替えと同じ）
        if (saveGameRunning()) {
            Toast.makeText(requireContext(), R.string.profile_running, Toast.LENGTH_LONG).show()
            return
        }
        val f = store.saveFile(romName)
        if (!f.exists()) {
            Toast.makeText(requireContext(), R.string.save_none, Toast.LENGTH_SHORT).show()
            return
        }
        PadDialog(requireContext())
            .setTitle(getString(R.string.save_convert_title, f.length() / 1024))
            .setItems(arrayOf(getString(R.string.save_convert_64), getString(R.string.save_convert_128))) { _, which ->
                store.backupSave(romName)
                val data = f.readBytes()
                val out = if (which == 0) {
                    data.copyOf(0x10000)
                } else {
                    // 足りない分は 0xFF（消去済み）で埋める
                    ByteArray(0x20000) { i -> if (i < data.size) data[i] else 0xFF.toByte() }
                }
                f.writeBytes(out)
                preferenceManager.sharedPreferences?.edit()?.putString("saveType", if (which == 0) "2" else "3")?.apply()
                findPreference<ListPreference>("saveType")?.value = if (which == 0) "2" else "3"
                Toast.makeText(requireContext(), R.string.save_converted, Toast.LENGTH_SHORT).show()
            }
            .setNegativeButton(android.R.string.cancel, null)
            .show()
    }

    private fun showBackups() {
        // 戻すと本体のセーブファイルへ上書きするので、実行中は止める（知らせはプロファイル切り替えと同じ）
        if (saveGameRunning()) {
            Toast.makeText(requireContext(), R.string.profile_running, Toast.LENGTH_LONG).show()
            return
        }
        val list = store.backups(romName)
        if (list.isEmpty()) {
            Toast.makeText(requireContext(), R.string.backup_none, Toast.LENGTH_SHORT).show()
            return
        }
        val names = list.map {
            val n = it.nameWithoutExtension // yyyyMMdd_HHmmss
            // 想定外の名前のファイルが混ざっていても落ちないように（そのままの名前を出す）
            if (n.length == 15 && n[8] == '_') "${n.substring(0, 4)}/${n.substring(4, 6)}/${n.substring(6, 8)} ${n.substring(9, 11)}:${n.substring(11, 13)}:${n.substring(13, 15)}"
            else it.name
        }.toTypedArray()
        PadDialog(requireContext())
            .setTitle(R.string.backup_title)
            .setItems(names) { _, which ->
                PadDialog(requireContext())
                    .setMessage(getString(R.string.backup_confirm, names[which]))
                    .setPositiveButton(android.R.string.ok) { _, _ ->
                        val ok = store.restoreBackup(romName, list[which])
                        Toast.makeText(requireContext(), if (ok) R.string.backup_restored else R.string.backup_failed, Toast.LENGTH_SHORT).show()
                    }
                    .setNegativeButton(android.R.string.cancel, null)
                    .show()
            }
            .show()
    }

    /** セーブデータの場所を開く（フォルダ運用は端末のファイル画面で開き、アプリ内は場所をダイアログで示す） */
    private fun showSaveLocation() {
        val ctx = requireContext()
        val entry = store.listRoms().firstOrNull { it.name == romName }
        val spot = entry?.let { FolderSave.saveSpot(ctx, store, it) }
        if (spot == null) {
            Toast.makeText(ctx, R.string.save_none, Toast.LENGTH_SHORT).show()
            return
        }
        if (spot.internalFile != null) {
            // 利用者データの場所（内蔵ストレージ直下の mGBA フォルダー）に移ったあとは、
            // そのフォルダーを端末のファイル画面で実際に開く。開けなければ場所を示す
            val f = spot.internalFile
            val docUri = f.parentFile?.let { FolderSave.folderDocUri(it) }
            if (docUri != null && openSaveFolder(docUri)) return
            // アプリ内の保存領域はファイルマネージャーからは開けないので、場所をそのまま示す
            PadDialog(ctx)
                .setTitle(R.string.save_location_title)
                .setMessage(getString(R.string.save_location_internal, f.absolutePath))
                .setPositiveButton(android.R.string.ok, null)
                .show()
            return
        }
        // フォルダ運用：ROM の隣のフォルダーを端末のファイル画面で開く。開けなければ場所を示す
        val folderUri = spot.folderUri
        if (folderUri == null || !openSaveFolder(folderUri)) {
            PadDialog(ctx)
                .setTitle(R.string.save_location_title)
                .setMessage(getString(R.string.save_location_folder, spot.folderLabel ?: spot.fileName))
                .setPositiveButton(android.R.string.ok, null)
                .show()
        }
    }

    /** フォルダーを端末のファイルの画面で開く（CrashLog.openDocumentDir と同じ試し方）。開けたら true */
    private fun openSaveFolder(docUri: android.net.Uri): Boolean = CrashLog.openDocumentDir(requireContext(), docUri)

    /**
     * セーブデータを共有する（実物を共有用の一時置き場へ写して FileProvider で渡す。フレンド QR と同じ作法）。
     * 共有するのは「今選択中のセーブ」: 別のセーブを選択中は、そのセーブの中身（本体のセーブファイルが
     * その中身を持っている）を出し、最初のセーブのときは従来どおり実際の在りか（フォルダ側または本体）を出す
     */
    private fun shareSaveData() {
        val ctx = requireContext()
        val fileName: String
        val read: () -> ByteArray?
        if (store.selectedSaveProfile(romName) != null) {
            val live = store.saveFile(romName)
            if (!live.exists() || live.length() == 0L) {
                Toast.makeText(ctx, R.string.save_none, Toast.LENGTH_SHORT).show()
                return
            }
            fileName = live.name
            read = { runCatching { live.readBytes() }.getOrNull() }
        } else {
            val entry = store.listRoms().firstOrNull { it.name == romName }
            val spot = entry?.let { FolderSave.saveSpot(ctx, store, it) }
            if (spot == null) {
                Toast.makeText(ctx, R.string.save_none, Toast.LENGTH_SHORT).show()
                return
            }
            fileName = spot.fileName
            read = spot.read
        }
        val appCtx = ctx.applicationContext
        Thread {
            val uri = runCatching {
                val data = read() ?: return@runCatching null
                val dir = java.io.File(appCtx.cacheDir, "share").apply { mkdirs() }
                val out = java.io.File(dir, fileName)
                out.writeBytes(data)
                androidx.core.content.FileProvider.getUriForFile(appCtx, "${appCtx.packageName}.files", out)
            }.getOrNull()
            activity?.runOnUiThread {
                if (!isAdded) return@runOnUiThread
                if (uri == null) {
                    Toast.makeText(ctx, R.string.save_share_failed, Toast.LENGTH_SHORT).show()
                } else {
                    val send = Intent(Intent.ACTION_SEND).apply {
                        type = "application/octet-stream"
                        putExtra(Intent.EXTRA_STREAM, uri)
                        addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                    }
                    runCatching { startActivity(Intent.createChooser(send, getString(R.string.pgm_saveShare_title))) }
                        .onFailure { Toast.makeText(ctx, R.string.save_share_failed, Toast.LENGTH_SHORT).show() }
                }
            }
        }.start()
    }

    /**
     * ゲームの実行中か（実行中のゲームは電池セーブをメモリに持ち、終わるときに本体へ書き戻すので、
     * その間は本体のセーブファイルを触らない）。
     * ゲーム中のメニューから開いた場合は元の印（ORIGIN_GAME）で分かる。それ以外は EmulatorActivity の印
     * （同じプロセスで動いているときだけ効く。開発版コアは別プロセスで、その場合は元の印が頼りになる）
     */
    private fun saveGameRunning(): Boolean {
        if ((activity as? SettingsActivity)?.settingsOrigin == SettingsActivity.ORIGIN_GAME) return true
        return EmulatorActivity.runningRomName == romName
    }

    private fun profileSizeText(len: Long): String = when {
        len < 1024 -> "$len B"
        len < 1024 * 1024 -> "${len / 1024} KB"
        else -> String.format(java.util.Locale.US, "%.1f MB", len / 1048576.0)
    }

    /**
     * セーブデータを選択する（最初に遊んでいたセーブデータ＋取り込んだセーブ・プロファイル）。
     * 選んだセーブだけが、そのセーブで遊ぶ間の読み書きの対象になる（切り替えの仕組みはプロファイルと同じ）
     */
    private fun showSaveSelect() {
        val ctx = requireContext()
        val originalSelected = store.isOriginalSaveSelected(romName)
        val selected = store.selectedSaveProfile(romName)
        val profiles = store.saveProfiles(romName).filter { it.id != RomStore.ORIGINAL_SAVE_ID }
        val dateFmt = java.text.SimpleDateFormat("yyyy/M/d HH:mm", java.util.Locale.getDefault())
        // 行: null = 最初に遊んでいたセーブデータ、それ以外は選択できるセーブ
        val rows = ArrayList<RomStore.SaveProfile?>()
        rows += null
        rows += profiles
        fun subText(row: RomStore.SaveProfile?): String {
            val f = when {
                row != null -> row.file
                // 最初のセーブ: 控えがあればその控え、無ければ本体のセーブファイル
                else -> store.originalSaveProfile(romName)?.file?.takeIf { it.exists() && it.length() > 0 }
                    ?: store.saveFile(romName)
            }
            return if (f.exists() && f.length() > 0) {
                dateFmt.format(java.util.Date(f.lastModified())) + " ・ " + profileSizeText(f.length())
            } else getString(R.string.profile_empty)
        }
        val listView = android.widget.ListView(ctx)
        listView.adapter = object : android.widget.BaseAdapter() {
            override fun getCount() = rows.size
            override fun getItem(p: Int) = rows[p]
            override fun getItemId(p: Int) = p.toLong()
            override fun getView(p: Int, convert: View?, parent: ViewGroup?): View {
                val d = ctx.resources.displayMetrics.density
                val row = (convert as? android.widget.LinearLayout) ?: android.widget.LinearLayout(ctx).apply {
                    orientation = android.widget.LinearLayout.VERTICAL
                    setPadding((16 * d).toInt(), (8 * d).toInt(), (16 * d).toInt(), (8 * d).toInt())
                    addView(android.widget.TextView(ctx).apply { textSize = 16f })
                    addView(android.widget.TextView(ctx).apply { textSize = 13f })
                }
                val item = rows[p]
                val current = if (item == null) originalSelected else item.id == selected?.id
                val name = item?.name ?: getString(R.string.save_original_name)
                (row.getChildAt(0) as android.widget.TextView).text =
                    if (current) getString(R.string.profile_active_row, name) else name
                (row.getChildAt(1) as android.widget.TextView).text = subText(item)
                return row
            }
        }
        val currentName = selected?.name ?: getString(R.string.save_original_name)
        val d = ctx.resources.displayMetrics.density
        val container = android.widget.LinearLayout(ctx).apply {
            orientation = android.widget.LinearLayout.VERTICAL
            addView(android.widget.TextView(ctx).apply {
                text = getString(R.string.profile_current, currentName)
                textSize = 15f
                setPadding((20 * d).toInt(), (10 * d).toInt(), (20 * d).toInt(), (2 * d).toInt())
            })
            addView(listView)
        }
        val dialog = PadDialog(ctx)
            .setTitle(R.string.pgm_saveSelect_title)
            .setView(container)
            .setNegativeButton(android.R.string.cancel, null)
            .create()
        listView.setOnItemClickListener { _, _, pos, _ ->
            val item = rows[pos]
            dialog.dismiss()
            if (item == null) {
                if (!originalSelected) confirmSelectOriginalSave()
            } else if (item.id != selected?.id) {
                confirmSelectSaveProfile(item)
            }
        }
        dialog.show()
    }

    /** 選択肢のセーブへ切り替える確認（切り替えると、そのセーブだけが読み書きの対象になる） */
    private fun confirmSelectSaveProfile(profile: RomStore.SaveProfile) {
        val ctx = requireContext()
        if (saveGameRunning()) {
            Toast.makeText(ctx, R.string.profile_running, Toast.LENGTH_LONG).show()
            return
        }
        val currentName = store.selectedSaveProfile(romName)?.name ?: getString(R.string.save_original_name)
        PadDialog(ctx)
            .setMessage(getString(R.string.profile_switch_confirm, profile.name, currentName))
            .setPositiveButton(android.R.string.ok) { _, _ ->
                val ok = store.switchSaveProfile(romName, profile.id, getString(R.string.save_original_name))
                Toast.makeText(ctx, if (ok) R.string.profile_switched else R.string.profile_switch_failed, Toast.LENGTH_SHORT).show()
                if (ok) updateSummaries()
            }
            .setNegativeButton(android.R.string.cancel, null)
            .show()
    }

    /** 「最初に遊んでいたセーブデータ」に戻す確認 */
    private fun confirmSelectOriginalSave() {
        val ctx = requireContext()
        if (saveGameRunning()) {
            Toast.makeText(ctx, R.string.profile_running, Toast.LENGTH_LONG).show()
            return
        }
        val currentName = store.selectedSaveProfile(romName)?.name ?: getString(R.string.save_original_name)
        PadDialog(ctx)
            .setMessage(getString(R.string.profile_switch_confirm, getString(R.string.save_original_name), currentName))
            .setPositiveButton(android.R.string.ok) { _, _ ->
                val ok = store.selectOriginalSave(romName, getString(R.string.save_original_name))
                Toast.makeText(ctx, if (ok) R.string.profile_switched else R.string.profile_switch_failed, Toast.LENGTH_SHORT).show()
                if (ok) updateSummaries()
            }
            .setNegativeButton(android.R.string.cancel, null)
            .show()
    }

    /** セーブのプロファイルの一覧（名前・更新日時・容量。使用中には印を付け、今のものを題名の下に出す） */
    private fun showSaveProfiles() {
        val ctx = requireContext()
        val profiles = store.saveProfiles(romName)
        val active = store.activeSaveProfile(romName)
        val dateFmt = java.text.SimpleDateFormat("yyyy/M/d HH:mm", java.util.Locale.getDefault())
        val listView = android.widget.ListView(ctx)
        listView.adapter = object : android.widget.BaseAdapter() {
            override fun getCount() = profiles.size
            override fun getItem(p: Int) = profiles[p]
            override fun getItemId(p: Int) = p.toLong()
            override fun getView(p: Int, convert: View?, parent: ViewGroup?): View {
                val d = ctx.resources.displayMetrics.density
                val row = (convert as? android.widget.LinearLayout) ?: android.widget.LinearLayout(ctx).apply {
                    orientation = android.widget.LinearLayout.VERTICAL
                    setPadding((16 * d).toInt(), (8 * d).toInt(), (16 * d).toInt(), (8 * d).toInt())
                    addView(android.widget.TextView(ctx).apply { textSize = 16f })
                    addView(android.widget.TextView(ctx).apply { textSize = 13f })
                }
                val prof = profiles[p]
                (row.getChildAt(0) as android.widget.TextView).text =
                    if (prof.id == active?.id) getString(R.string.profile_active_row, prof.name) else prof.name
                (row.getChildAt(1) as android.widget.TextView).text =
                    if (prof.hasSave) dateFmt.format(java.util.Date(prof.file.lastModified())) + " ・ " + profileSizeText(prof.file.length())
                    else getString(R.string.profile_empty)
                return row
            }
        }
        // 今使っているものの表示は、本文の先頭に必ず出す（setMessage と自前の View は併用できないため、View の側に入れる）
        val d = ctx.resources.displayMetrics.density
        val container = android.widget.LinearLayout(ctx).apply {
            orientation = android.widget.LinearLayout.VERTICAL
            addView(android.widget.TextView(ctx).apply {
                text = getString(R.string.profile_current, active?.name ?: getString(R.string.profile_default))
                textSize = 15f
                setPadding((20 * d).toInt(), (10 * d).toInt(), (20 * d).toInt(), (2 * d).toInt())
            })
            addView(listView)
        }
        val dialog = PadDialog(ctx)
            .setTitle(R.string.profile_title)
            .setView(container)
            .setPositiveButton(R.string.profile_new) { _, _ -> showNewSaveProfile() }
            .setNegativeButton(android.R.string.cancel, null)
            .create()
        listView.setOnItemClickListener { _, _, pos, _ ->
            dialog.dismiss()
            showSaveProfileActions(profiles[pos])
        }
        dialog.show()
    }

    /** プロファイル1件への操作（切り替え・名前変更・削除） */
    private fun showSaveProfileActions(profile: RomStore.SaveProfile) {
        val ctx = requireContext()
        val active = store.activeSaveProfile(romName)
        val labels = ArrayList<String>()
        val kinds = ArrayList<Int>() // 0=切り替え 1=名前変更 2=削除
        if (profile.id != active?.id) { labels += getString(R.string.profile_switch); kinds += 0 }
        labels += getString(R.string.profile_rename); kinds += 1
        labels += getString(R.string.rom_delete); kinds += 2
        PadDialog(ctx)
            .setTitle(profile.name)
            .setItems(labels.toTypedArray()) { _, which ->
                when (kinds[which]) {
                    0 -> confirmSwitchSaveProfile(profile, active)
                    1 -> showRenameSaveProfile(profile)
                    else -> PadDialog(ctx)
                        .setMessage(getString(R.string.profile_delete_confirm, profile.name))
                        .setPositiveButton(android.R.string.ok) { _, _ ->
                            store.deleteSaveProfile(romName, profile.id)
                            Toast.makeText(ctx, R.string.profile_deleted, Toast.LENGTH_SHORT).show()
                            updateSummaries()
                            showSaveProfiles()
                        }
                        .setNegativeButton(android.R.string.cancel, null)
                        .show()
                }
            }
            .setNegativeButton(android.R.string.cancel, null)
            .show()
    }

    private fun confirmSwitchSaveProfile(profile: RomStore.SaveProfile, active: RomStore.SaveProfile?) {
        val ctx = requireContext()
        if (saveGameRunning()) {
            Toast.makeText(ctx, R.string.profile_running, Toast.LENGTH_LONG).show()
            return
        }
        PadDialog(ctx)
            .setMessage(getString(R.string.profile_switch_confirm, profile.name, active?.name ?: getString(R.string.profile_default)))
            .setPositiveButton(android.R.string.ok) { _, _ ->
                val ok = store.switchSaveProfile(romName, profile.id, getString(R.string.profile_auto_name))
                Toast.makeText(ctx, if (ok) R.string.profile_switched else R.string.profile_switch_failed, Toast.LENGTH_SHORT).show()
                if (ok) updateSummaries()
                showSaveProfiles()
            }
            .setNegativeButton(android.R.string.cancel, null)
            .show()
    }

    private fun showRenameSaveProfile(profile: RomStore.SaveProfile) {
        val ctx = requireContext()
        val input = android.widget.EditText(ctx).apply {
            inputType = InputType.TYPE_CLASS_TEXT
            setText(profile.name)
            setSelection(text.length)
        }
        PadDialog(ctx)
            .setTitle(R.string.profile_rename)
            .setView(input)
            .setPositiveButton(android.R.string.ok) { _, _ ->
                if (store.renameSaveProfile(romName, profile.id, input.text.toString())) {
                    updateSummaries()
                    showSaveProfiles()
                } else {
                    Toast.makeText(ctx, R.string.profile_name_empty, Toast.LENGTH_SHORT).show()
                }
            }
            .setNegativeButton(android.R.string.cancel, null)
            .show()
    }

    /** 新しいプロファイルの作り方を選ぶ（今のセーブを写す／空で作る） */
    private fun showNewSaveProfile() {
        val ctx = requireContext()
        PadDialog(ctx)
            .setTitle(R.string.profile_new)
            .setItems(arrayOf(getString(R.string.profile_new_copy), getString(R.string.profile_new_empty))) { _, which ->
                val fromCurrent = which == 0
                when {
                    // 今のセーブを写す場合は、本体のファイルを読むので実行中は止める
                    fromCurrent && saveGameRunning() ->
                        Toast.makeText(ctx, R.string.profile_running, Toast.LENGTH_LONG).show()
                    fromCurrent && !store.saveFile(romName).let { it.exists() && it.length() > 0 } ->
                        Toast.makeText(ctx, R.string.save_none, Toast.LENGTH_SHORT).show()
                    else -> showCreateSaveProfile(fromCurrent)
                }
            }
            .setNegativeButton(android.R.string.cancel, null)
            .show()
    }

    private fun showCreateSaveProfile(fromCurrent: Boolean) {
        val ctx = requireContext()
        val input = android.widget.EditText(ctx).apply {
            inputType = InputType.TYPE_CLASS_TEXT
            // 既定の名前は日時（そのまま OK でも作れるように）
            setText(java.text.SimpleDateFormat("yyyy/M/d HH:mm", java.util.Locale.getDefault()).format(java.util.Date()))
            setSelection(text.length)
        }
        PadDialog(ctx)
            .setTitle(if (fromCurrent) R.string.profile_new_copy else R.string.profile_new_empty)
            .setView(input)
            .setPositiveButton(android.R.string.ok) { _, _ ->
                val created = store.createSaveProfile(romName, input.text.toString(), fromCurrent)
                if (created != null) {
                    Toast.makeText(ctx, getString(R.string.profile_created, created.name), Toast.LENGTH_SHORT).show()
                    updateSummaries()
                    showSaveProfiles()
                } else {
                    Toast.makeText(ctx, R.string.profile_name_empty, Toast.LENGTH_SHORT).show()
                }
            }
            .setNegativeButton(android.R.string.cancel, null)
            .show()
    }
}

/** ボタン割り当ての画面（押してもらったキーを記録する）。保存先（prefs）を差し替えて、共通とゲームごとで同じ画面を使う */
object KeyMapDialog {
    /** ゲームのボタンの割り当て（共通） */
    fun show(context: Context) = show(context, false, GameConfig.globalPrefs(context), null) {}

    /** 機能（スクリーンショット・クイックセーブなど）の割り当て。保存先・記録の仕方はゲームのボタンと同じ */
    fun showFunctions(context: Context) = show(context, true, GameConfig.globalPrefs(context), null) {}

    /**
     * ゲームごとの設定から開く割り当て（保存先はそのゲームの設定）。
     * 呼び出し側で KeyMap.ensureGameCopy 済みの前提。変えたら onChanged で知らせる（状態表示の更新用）。
     * refill はゲーム側で「最初に戻す」をしたときに消えた操作を埋め直すための共通の保存先（共通側では null）
     */
    fun showGame(context: Context, gamePrefs: SharedPreferences, functions: Boolean, onChanged: () -> Unit) =
        show(context, functions, gamePrefs, GameConfig.globalPrefs(context), onChanged)

    /** まず、どのコントローラーの割り当てを変えるか選ぶ（共通・つないでいるコントローラー・前に作ったもの） */
    private fun show(context: Context, functions: Boolean, prefs: SharedPreferences, refill: SharedPreferences?, onChanged: () -> Unit) {
        val choices = ArrayList<Pair<String?, String>>()
        choices += null to context.getString(R.string.keymap_common)
        for (id in android.view.InputDevice.getDeviceIds()) {
            val dev = android.view.InputDevice.getDevice(id) ?: continue
            if (dev.isVirtual) continue
            val src = dev.sources
            if ((src and android.view.InputDevice.SOURCE_GAMEPAD) != android.view.InputDevice.SOURCE_GAMEPAD &&
                (src and android.view.InputDevice.SOURCE_KEYBOARD) != android.view.InputDevice.SOURCE_KEYBOARD) continue
            val p = KeyMap.profileOf(dev) ?: continue
            if (choices.none { it.first == p }) {
                // 初めて見る機器なら、機種に合わせた初期割り当てを入れてから出す（変える前の形が見えるように）
                PadSeed.seedIfNeeded(prefs, dev)
                KeyMap.setProfileName(prefs, p, dev.name)
                choices += p to context.getString(R.string.keymap_device, dev.name)
            }
        }
        for (p in runCatching { prefs.getStringSet("padProfiles", emptySet()) }.getOrNull()?.filterIsInstance<String>() ?: emptySet()) {
            if (choices.none { it.first == p }) choices += p to context.getString(R.string.keymap_device_saved, KeyMap.profileName(prefs, p))
        }
        if (choices.size == 1) {
            showFor(context, null, functions, prefs, refill, onChanged)
            return
        }
        PadDialog(context)
            .setTitle(R.string.keymap_choose)
            .setItems(choices.map { it.second }.toTypedArray()) { _, which -> showFor(context, choices[which].first, functions, prefs, refill, onChanged) }
            .setNegativeButton(android.R.string.cancel, null)
            .show()
    }

    private fun showFor(context: Context, profile: String?, functions: Boolean, prefs: SharedPreferences, refill: SharedPreferences?, onChanged: () -> Unit) {
        val actions = if (functions) KeyMap.functionActions else KeyMap.gameActions
        fun items() = actions.map { "${it.label(context)}：${KeyMap.describe(context, KeyMap.codesFor(prefs, it, profile))}" }.toTypedArray()
        lateinit var dialog: AlertDialog
        dialog = PadDialog(context)
            .setTitle(if (profile == null) context.getString(if (functions) R.string.keymap_func_title else R.string.keymap_title) else KeyMap.profileName(prefs, profile))
            .setItems(items()) { _, which -> capture(context, actions[which], profile, prefs) { onChanged(); showFor(context, profile, functions, prefs, refill, onChanged) } }
            .setNeutralButton(if (functions) R.string.keymap_func_reset else if (profile == null) R.string.keymap_reset else R.string.keymap_profile_delete) { _, _ ->
                if (functions) {
                    // 機能だけ戻す（ゲームのボタンの割り当ては消さない）
                    KeyMap.resetActions(prefs, KeyMap.functionActions, profile)
                    // ゲーム側では、消えた操作は初期値ではなく共通の割り当てに戻す（専用が中途半端な状態にならないように）
                    if (profile == null) refill?.let { KeyMap.refillGameFromGlobal(it, prefs) }
                    onChanged()
                    if (profile == null) showFor(context, null, true, prefs, refill, onChanged)
                } else {
                    KeyMap.resetAll(prefs, profile)
                    if (profile == null) refill?.let { KeyMap.refillGameFromGlobal(it, prefs) }
                    onChanged()
                    if (profile == null) showFor(context, null, false, prefs, refill, onChanged)
                }
            }
            .setNegativeButton(android.R.string.cancel, null)
            .create()
        dialog.show()
    }

    /** 次に押されたキーを、この操作に割り当てる（すでにほかの操作にあれば外す） */
    private fun capture(context: Context, action: KeyMap.Action, profile: String?, prefs: SharedPreferences, done: () -> Unit) {
        PadDialog(context)
            .setTitle(action.label(context))
            .setMessage(R.string.keymap_press)
            .setNeutralButton(R.string.keymap_clear) { _, _ ->
                KeyMap.setCodes(prefs, action, emptyList(), profile)
                done()
            }
            .setNegativeButton(android.R.string.cancel) { _, _ -> done() }
            .setOnKeyListener { d, rawCode, event ->
                if (event.action != KeyEvent.ACTION_UP || rawCode == KeyEvent.KEYCODE_BACK) return@setOnKeyListener false
                val keyCode = MenuKeys.padKey(context, event) // 本体のボタンも外付けと同じ番号で覚える
                for (other in KeyMap.Action.values()) {
                    val codes = KeyMap.codesFor(prefs, other, profile)
                    if (keyCode in codes || profile != null) KeyMap.setCodes(prefs, other, codes - keyCode, profile)
                }
                KeyMap.setCodes(prefs, action, (KeyMap.codesFor(prefs, action, profile) + keyCode).distinct(), profile)
                d.dismiss()
                done()
                true
            }
            .show()
    }
}

/** ログを見る・共有する */
object LogDialog {
    /**
     * 歯車の「ログ」をタップしたときの入口：2つの項目（ログを見る／落ちたときのログ）を選べる形にする。
     * 「ログを見る」は従来のログ画面、「落ちたときのログ」は設定の「落ちたときのログ」と同じ2択
     * （zip にまとめて書き出す／保存先のフォルダを開く）を出す。
     */
    fun showMenu(context: Context) {
        val items = arrayOf(
            context.getString(R.string.menu_log_view),
            context.getString(R.string.pg_crashLogFolder_title),
        )
        PadDialog(context)
            .setTitle(R.string.menu_log)
            .setItems(items) { _, which ->
                when (which) {
                    0 -> show(context)
                    else -> showCrashActions(context)
                }
            }
            .show()
    }

    /** 「落ちたときのログ」の2択（設定の「落ちたときのログ」と同じ項目・同じ動き）。 */
    private fun showCrashActions(context: Context) {
        val items = arrayOf(
            context.getString(R.string.crashlog_zip),
            context.getString(R.string.crashlog_open),
        )
        PadDialog(context)
            .setTitle(R.string.pg_crashLogFolder_title)
            .setItems(items) { _, which ->
                when (which) {
                    0 -> exportZip(context)
                    else -> if (!CrashLog.openFolder(context)) {
                        Toast.makeText(context, R.string.crashlog_open_failed, Toast.LENGTH_LONG).show()
                    }
                }
            }
            .show()
    }

    /**
     * ログの zip 書き出し（保存先は端末のファイル画面で選ぶ）。
     * 保存先を選ぶ受け口は画面が作られるときにしか登録できないため、設定画面の
     * フラグメント専用の受け口には頼らず、書き出し専用の画面（LogExportActivity）を開く。
     * これで歯車のある全ての画面から同じように動く。
     */
    private fun exportZip(context: Context) {
        val intent = Intent(context, LogExportActivity::class.java)
        if (context !is android.app.Activity) intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        if (runCatching { context.startActivity(intent) }.isFailure) {
            Toast.makeText(context, R.string.crashlog_zip_failed, Toast.LENGTH_LONG).show()
        }
    }

    /** ログを見る。onDismiss は、閉じたときの連絡（ゲーム中メニューから開いたとき、
     * 閉じたらメニューを閉じて再開するために使う。ほかの画面では渡さない） */
    fun show(context: Context, onDismiss: (() -> Unit)? = null) {
        // エミュの記録に、端末の記録（このアプリの分だけ。開発版のプロセス・Kotlin の例外も入る）を足す
        val native = runCatching { NativeLib.getLog() }.getOrDefault("")
        val sys = runCatching {
            val p = Runtime.getRuntime().exec(arrayOf("logcat", "-d", "-v", "time", "-t", "600"))
            p.inputStream.bufferedReader().use { it.readText() }.also { p.waitFor() }
        }.getOrDefault("")
        val body = (native + if (sys.isNotBlank()) "\n\n----- logcat -----\n$sys" else "").ifBlank { context.getString(R.string.log_empty) }
        // 保存先（mGBA フォルダーの log フォルダー）を先頭に出す
        val logText = context.getString(R.string.log_save_dir, CrashLog.rootDir(context).absolutePath) + "\n\n" + body
        val tv = android.widget.TextView(context).apply {
            setTextIsSelectable(true)
            textSize = 11f
            typeface = android.graphics.Typeface.MONOSPACE
            val p = (12 * resources.displayMetrics.density).toInt()
            setPadding(p, p, p, p)
            setText(logText)
        }
        PadDialog(context)
            .setTitle(R.string.log_title)
            .setView(android.widget.ScrollView(context).apply { addView(tv) })
            .setPositiveButton(R.string.log_share) { _, _ ->
                val info = "mGBA for Android ${runCatching { context.packageManager.getPackageInfo(context.packageName, 0).versionName }.getOrNull()} (build ${BuildConfig.BUILD_NUMBER}, ${BuildConfig.FLAVOR})\n" +
                    "${android.os.Build.MANUFACTURER} ${android.os.Build.MODEL} / Android ${android.os.Build.VERSION.RELEASE}\n\n"
                context.startActivity(Intent.createChooser(Intent(Intent.ACTION_SEND).apply {
                    type = "text/plain"
                    putExtra(Intent.EXTRA_TEXT, info + logText)
                }, null))
            }
            .setNegativeButton(android.R.string.cancel, null)
            .create()
            .also { d ->
                // ゲーム画面のメニューから開いたときは、バッテリー表示を出し続ける（ほかの画面では何も起きない）
                (context as? android.app.Activity)?.let { a ->
                    BatteryIndicator.externalShown(a)
                    InputDisplay.externalShown(a) // 入力表示はダイアログの間は隠す（登録が無い画面では何も起きない）
                    PokeSeedOverlay.externalShown(a) // シード表示もダイアログの間は隠す
                    d.setOnDismissListener {
                        BatteryIndicator.externalHidden(a)
                        InputDisplay.externalHidden(a)
                        PokeSeedOverlay.externalHidden(a)
                        onDismiss?.invoke()
                    }
                }
            }
            .show()
    }
}


/** 同じネットワークで、Dolphin の GBA ケーブル（ジョイバス）の待ち受けを探す */
object DolphinFinder {
    const val PORT = 54970

    fun find(): String? {
        val ip = NetUtil.localIp() ?: return null
        val base = ip.substringBeforeLast('.')
        val pool = java.util.concurrent.Executors.newFixedThreadPool(32)
        val result = java.util.concurrent.atomic.AtomicReference<String?>(null)
        for (i in 1..254) {
            val host = "$base.$i"
            if (host == ip) continue
            pool.execute {
                if (result.get() != null) return@execute
                runCatching {
                    java.net.Socket().use { s -> s.connect(java.net.InetSocketAddress(host, PORT), 300); result.compareAndSet(null, host) }
                }
            }
        }
        pool.shutdown()
        pool.awaitTermination(15, java.util.concurrent.TimeUnit.SECONDS)
        return result.get()
    }
}

/** 設定の項目名を 1 行に限らない（長い言語でも切れないように、折り返して全部出す） */
fun androidx.preference.PreferenceGroup.allowMultiLineTitles() {
    isSingleLineTitle = false
    for (i in 0 until preferenceCount) {
        val p = getPreference(i)
        p.isSingleLineTitle = false
        if (p is androidx.preference.PreferenceGroup) p.allowMultiLineTitles()
    }
}
