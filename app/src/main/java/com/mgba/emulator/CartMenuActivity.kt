package com.mgba.emulator

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.content.SharedPreferences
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
    /** 同期中の帯（棚の上画面側にも、下画面パネルと同じ同期中の状態を出す。同期中だけ表示） */
    private var shelfSyncBanner: android.widget.TextView? = null
    private var done = false
    /** ライブラリ表示中の 2 つ目の画面のパネル（全ページ）。この画面が生きている間ずっと出す */
    private var libraryPanel: LibrarySecondPanel? = null

    /**
     * 更新の確認が終わったら、パネルの更新ページを合わせ直す聞き手
     * （一覧側の panelCheckListener と同じ）。確認はこのプロセスでも走る
     * （歯車の 23・パネルの「今すぐ確かめる」）が、結果の知らせはプロセス内の
     * 聞き手へだけ届くため、登録が無いと終わっても表示が押す前のままだった
     */
    private val panelCheckListener: () -> Unit = { if (!done) libraryPanel?.refreshContent() }

    /** パネルの接続テストの状態（RelayPicker の計測結果をここへ戻す） */
    private var netTesting = false
    private var netTestResultText: String? = null
    private var netTestResultOk = false
    /** パネルの表示用（この画面は別プロセスなので、読み取り専用に使う） */
    private val panelStore by lazy { RomStore(applicationContext) }

    /** 棚で真ん中に選ばれているゲーム（ROM のファイル名。棚からの通知で更新される） */
    @Volatile private var focusedRomName: String? = null

    /** 真ん中のゲームの実体の場所（loc。名前だけでは同名の別実体を取り違えるため、
     *  パネルの「選ばれているゲーム」の引き直しはこちらを優先する） */
    @Volatile private var focusedRomLoc: String? = null

    /** 棚のタブの構成（開くときに届いた EXTRA_TABS の解釈。パネルの絞り込みボタン用） */
    private var tabsMode = "standard"
    private var tabsList: List<Pair<String, String>> = emptyList()

    override fun onCreate(savedInstanceState: Bundle?) {
        // 入口の番人：このプロセスで既にエンジンを初期化していたら（プロセスが生き残って
        // 次の画面が入ってきたら）、フラグメントを作らずにその場でプロセスを終える。
        // 2 回目の初期化は破棄済みの mutex を掴んで落下する（v1.0.18 の実機クラッシュ）。
        // プロセスが終われば、システムが新しいプロセスでこの画面を起動し直す。
        // super.onCreate() より前に見ること：FragmentManager のフラグメント復元は
        // super の中で走り、復元されたフラグメントの初期化が番人より先に進んでしまうため。
        // 最終防壁は CartMenuFragment.onCreate の番人（setup の通り道そのもの）にある
        if (CartMenuFragment.engineSetupStarted) {
            Process.killProcess(Process.myPid())
            return
        }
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
        // 同期中の帯（上の帯の下に重ねる。同期中だけ出す。タッチは受けないので
        // 下の棚へ通る。位置は refreshTopLayout で帯の実測値に合わせる）
        val syncBanner = android.widget.TextView(this).apply {
            setTextColor(android.graphics.Color.WHITE)
            textSize = 14f
            gravity = android.view.Gravity.CENTER
            val padH = (12 * resources.displayMetrics.density).toInt()
            val padV = (6 * resources.displayMetrics.density).toInt()
            setPadding(padH, padV, padH, padV)
            background = android.graphics.drawable.GradientDrawable().apply {
                setColor(0xCC000000.toInt())
                cornerRadius = 12 * resources.displayMetrics.density
            }
            visibility = android.view.View.GONE
        }
        shelfSyncBanner = syncBanner
        (findViewById<ViewGroup>(android.R.id.content) as? FrameLayout)?.addView(syncBanner,
            FrameLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT,
                android.view.Gravity.TOP or android.view.Gravity.CENTER_HORIZONTAL))
        androidx.core.view.ViewCompat.setOnApplyWindowInsetsListener(window.decorView) { v, insets ->
            refreshTopLayout()
            if (insets.isVisible(androidx.core.view.WindowInsetsCompat.Type.navigationBars())) {
                v.post { SystemBars.hide(this) }
            }
            insets
        }

        // ここから先でフラグメントを生成・接続すると、その onCreate の番人が
        // エンジン初期化の印を立ててから GodotLib の初期化を始める。
        // super.onCreate() の中で復元されたフラグメントが既にいれば、それをそのまま使う
        // （復元時に印は立っているが、それはこのプロセスでの初回初期化なので正しい）
        val f = (supportFragmentManager.findFragmentById(R.id.cart3d_container) as? CartMenuFragment)
            ?: CartMenuFragment().also {
                supportFragmentManager.beginTransaction().replace(R.id.cart3d_container, it).commitNowAllowingStateLoss()
            }
        f.listener = this
        readGames()
        // タブの構成（コレクションがあればコレクション名だけの並び）。一覧より先に届くよう
        // プラグイン側でも一覧より先に送り直す
        intent.getStringExtra(EXTRA_TABS)?.let { tabsJson ->
            f.setTabs(tabsJson)
            // パネルの絞り込みボタン用に、こちらでも解釈しておく
            runCatching {
                val o = org.json.JSONObject(tabsJson)
                tabsMode = o.optString("mode", "standard")
                val arr = o.optJSONArray("tabs")
                tabsList = if (arr == null) emptyList() else List(arr.length()) { i ->
                    val t = arr.getJSONObject(i)
                    t.getString("id") to t.getString("name")
                }
            }
        }
        f.setCartArrangement(cartArrangement())
        // 戻ってきたときの復元（絞り込みと真ん中のゲーム）が渡されていたら、棚へそのまま渡す
        val startFilter = intent.getStringExtra(EXTRA_START_FILTER)
        val startGame = intent.getStringExtra(EXTRA_START_GAME)
        if (startFilter != null || startGame != null) f.setStart(startFilter ?: "all", startGame ?: "")
        // 検索文字列も復元の印の一つ。pushGames() より前に戻さないと、開き直した
        // 棚の一覧が検索で絞られていない全件になってしまう（パネルの検索表示も
        // searchQuery を読むため、ここで戻せばそちらも追随する）
        intent.getStringExtra(EXTRA_START_SEARCH)?.let { searchQuery = it }
        fragment = f
        // 歯車とパネルの「セーブをパソコンと共有」のフォルダ選びの受け口（一覧側と同じキー・同じ処理）
        shelfFolderPicker.restorePending(savedInstanceState) // 選んでいる最中に再生成されても、選択が消えないように（一覧側と同じ）
        // 書き出しの選択も読み戻す（ファイル選択の最中に作り直されると、「セーブだけ」が「ステートも含める」に化ける。一覧側と同じ）
        if (savedInstanceState != null) shelfExportWithStates = savedInstanceState.getBoolean(STATE_SHELF_EXPORT_WITH_STATES, true)
        shelfFolderPicker.on("syncFolder", onPicked = { uri, _ ->
            SaveSync.setFolder(this, uri)
            android.widget.Toast.makeText(this, R.string.save_sync_set, android.widget.Toast.LENGTH_SHORT).show()
        })
        pushGames()
        refreshTopLayout()
        // 棚のプロセスでは、最初の画面はこの画面自身。ラベル一括取得（棚の上で処理する
        // 項目）のダウンロード中ポップアップを棚でも出せるよう、起動直後の門番を外す
        // （本体プロセス側の門番は MainActivity が外すもので、そちらには影響しない）
        ArtDownloadUi.releaseStartupHold()
        SystemBars.hide(this)
        window.decorView.post { SystemBars.hide(this) } // Godot の画面ができたあとにも隠す
        // 本体プロセスの進み具合の見張りは、この画面が生きている間ずっと続ける
        // （パネルは onPause でも閉じず出しっぱなしにするため、設定等が前面に
        // ある間も進み具合が追随するように。止めるのは onDestroy）
        startSharedStateWatch()
        refreshShelfSyncBanner() // 開いた時点の同期の状態を帯に反映する
        // 更新の確認の聞き手も、画面が生きている間ずっと登録しておく（解除は onDestroy）
        Updater.addCheckListener(panelCheckListener)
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
        // 同期中の帯は、上の帯のすぐ下に置く（帯の実測値に合わせる）
        shelfSyncBanner?.let { banner ->
            (banner.layoutParams as? FrameLayout.LayoutParams)?.let { lp ->
                lp.topMargin = t.topOffset + t.bandH + (6 * resources.displayMetrics.density).toInt()
                banner.layoutParams = lp
            }
        }
    }

    /** 同期中の帯を SyncProgress の状態に合わせる（下画面パネルと同じ 1 行表示。
     *  棚のプロセスでは控えファイル経由で本体プロセスの状態を読む） */
    private fun refreshShelfSyncBanner() {
        val banner = shelfSyncBanner ?: return
        // フォルダ同期先の一覧は、このプロセスの SharedPreferences の写しでは
        // 古いままになる（同期先の追加・削除は本体プロセスの設定画面で行われる）。
        // 帯を作る前に、同期ボードと同じく "folder_sync" の写しを保存ファイルから
        // 寄せ直してから読む（寄せ直しは差分があるときだけ書き戻す）
        syncStoreCopyFromFile("folder_sync", getSharedPreferences("folder_sync", Context.MODE_PRIVATE))
        val lines = librarySyncSummaryLines(this)
        if (lines.isEmpty()) {
            // 保険：詳細行が読めなくても、控え経由の実行中判定（SyncGate と
            // 同じ読み方）が真なら「同期しています」の 1 行だけは出す
            if (SyncProgress.anyRunning()) {
                banner.visibility = android.view.View.VISIBLE
                banner.text = getString(R.string.sync_progress_working)
                return
            }
            banner.visibility = android.view.View.GONE; return
        }
        banner.visibility = android.view.View.VISIBLE
        banner.text = lines.joinToString("\n")
    }

    /** 棚へ渡す一覧（検索の絞り込みが効いているときは、その分だけにする） */
    private fun visibleGames(): List<CartMenuGame> {
        if (searchQuery.isBlank()) return games
        // シンプル側の検索（Library.arrange）と全く同じ規則（NameSearch の段分け）：
        // 強い段（そのまま含まれる）が前に来て、段の中は棚の並びのまま。
        // 棚ではヘッダーを読まないので、段2はローマ字とかなの読み替えだけになる
        val q = NameSearch.Query(searchQuery)
        val tiers = Array(3) { ArrayList<CartMenuGame>() }
        for (g in games) {
            val t = NameSearch.tier(q, g.id, g.name) { null } ?: continue
            tiers[t] += g
        }
        return tiers[0] + tiers[1] + tiers[2]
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
     * 変えた値が必ず反映されるよう、ファイルから読み直す。ファイルが読めなければ
     * 通常の読み取りに倒す。ファイルが読めたのにキーが無ければ「未設定」が
     * 正しい答えなので null を返す（古い写しへ倒すと、全てリセット等で消された
     * 値が蘇ってしまう。freshGlobalBoolean / freshGlobalInt と同じ倒し方で、
     * 呼び出し側は null を各キーの既定値として扱う）
     */
    private fun freshGlobalString(key: String): String? {
        val snap = FreshPrefs.snapshot(this, "prefs_v2")
            ?: return runCatching { GameConfig.globalPrefs(this).getString(key, null) }.getOrNull()
        return snap[key] as? String
    }

    /**
     * 共通設定の真偽値・数値を、保存ファイル（prefs_v2）から直接読む
     * （freshGlobalString の真偽値・数値版。理由はそちらを参照）。
     * ファイルが読めなければ通常の読み取りに倒す。ファイルが読めたのに
     * キーが無ければ「未設定」が正しい答えなので、既定値を返す
     * （RomStore.freshMemo と同じ倒し方。古い写しへ倒すと、消された
     * 設定が蘇ってしまう）
     */
    private fun freshGlobalBoolean(key: String, def: Boolean): Boolean {
        val snap = FreshPrefs.snapshot(this, "prefs_v2")
            ?: return runCatching { GameConfig.globalPrefs(this).getBoolean(key, def) }.getOrDefault(def)
        return snap[key] as? Boolean ?: def
    }

    private fun freshGlobalInt(key: String, def: Int): Int {
        val snap = FreshPrefs.snapshot(this, "prefs_v2")
            ?: return runCatching { GameConfig.globalPrefs(this).getInt(key, def) }.getOrDefault(def)
        return snap[key] as? Int ?: def
    }

    /**
     * 隠したゲームの集合を、保存ファイル（"library"）から直接読む。
     * 隠す・戻すは本体プロセスの個別メニュー（GameMenuActivity）が書くため、
     * このプロセスの "library" の写しは追いつかない（freshMemo と同じ理由。
     * ファイルが読めたのにキーが無ければ「隠したゲームは無い」が正しい答え）
     */
    private fun freshHidden(): Set<String> {
        val snap = FreshPrefs.snapshot(this, "library") ?: return Library.hidden(Library.prefs(this))
        return (snap["hidden"] as? Set<*>)?.filterIsInstance<String>()?.toSet() ?: emptySet()
    }

    /**
     * パネルに出す表示名を、保存ファイル（"roms"）から直接読む。
     * 表示名の変更は本体プロセスの個別メニューが書くため、写し経由では
     * 前の名前のままになる（freshMemo と同じ理由・同じ倒し方）
     */
    private fun freshPanelTitle(name: String): String {
        val snap = FreshPrefs.snapshot(this, "roms") ?: return panelStore.displayTitleNoExt(name)
        val t = snap["title:$name"] as? String ?: ""
        return t.ifEmpty { name.substringBeforeLast('.') }
    }

    /**
     * 1つの保存について、保存ファイルの内容をこのプロセスの写しへ寄せる。
     * SharedPreferences の書き出し（commit）は写し全体をファイルへ書き直す
     * ため、読み取りから書き戻しまでの間に相手のプロセスが書いた内容を
     * 古い内容で上書きする窓がある。そこで、差分がある場合だけ、書き戻しの
     * commit の直前にもう一度ファイルを読んで差分を取り直し、窓を commit の
     * 直前まで狭める。差分が無ければ何もしない（同期ページを作るたびに
     * 画面の糸で無駄な書き込みを走らせないため）。
     * ファイルが読めない保存は何もしない
     */
    private fun syncStoreCopyFromFile(name: String, p: SharedPreferences) {
        var snap = FreshPrefs.snapshot(this, name) ?: return
        fun differs(): Boolean {
            val cur = p.all
            if (cur.keys != snap.keys) return true
            return snap.any { (k, v) -> v != cur[k] }
        }
        if (!differs()) return
        snap = FreshPrefs.snapshot(this, name) ?: return
        val cur = p.all
        val e = p.edit()
        var touched = false
        for (k in cur.keys) {
            if (!snap.containsKey(k)) { e.remove(k); touched = true }
        }
        for ((k, v) in snap) {
            if (v == null || v == cur[k]) continue
            when (v) {
                is Boolean -> e.putBoolean(k, v)
                is Int -> e.putInt(k, v)
                is Long -> e.putLong(k, v)
                is Float -> e.putFloat(k, v)
                is String -> e.putString(k, v)
                is Set<*> -> e.putStringSet(k, v.filterIsInstance<String>().toHashSet())
                else -> continue
            }
            touched = true
        }
        if (touched) e.commit()
    }

    /**
     * 同期ボードの材料が入っている保存（同期の設定・前回の実行・競合）を、
     * 保存ファイルからこのプロセスの写しへ読み直す。いずれも書き手は本体
     * プロセス（設定画面と同期エンジン）だけで、このプロセスでは書かない
     * ため、写しをファイルへ寄せても自分の書き込みを巻き戻すことはない
     * （Library.syncCrossKeysFromFile と同じ考え方で、対象は保存ごと）
     */
    private fun refreshSyncStoresFromFile() {
        for (name in listOf("cloud_drive", "nas_smb", "folder_sync", "sync_log", "sync_state")) {
            syncStoreCopyFromFile(name, getSharedPreferences(name, Context.MODE_PRIVATE))
        }
    }

    /**
     * ゲームごとの設定（game_… の保存）を、保存ファイルからこのプロセスの
     * 写しへ読み直す。ゲームごとの設定は設定画面（本体プロセス）も書くため、
     * 棚側パネルのクイック設定が写しのまま読み書きすると、設定画面での変更が
     * 表示に届かないだけでなく、棚側の書き込みでファイル上で巻き戻る。
     * 読む前と書く前にこれを挟む（「library」の syncCrossKeysFromFile と
     * 同じ考え方で、対象は保存ごと）
     */
    private fun refreshGamePrefsFromFile(store: RomStore, romName: String) {
        syncStoreCopyFromFile(
            GameConfig.gamePrefsName(store, romName),
            GameConfig.gamePrefs(this, store, romName)
        )
    }

    /**
     * 「roms」保存（メモ・表示名・チート全体・ピン留め）を、保存ファイルから
     * このプロセスの写しへ読み直す。メモと表示名の編集・チート全体の切り替え・
     * ピン留めの保存は本体プロセスの個別メニューとチート画面でも行われるため、
     * 棚側パネルが写しのまま書き出すと、本体プロセスでの変更がファイル上で
     * 巻き戻る。棚側パネルが「roms」へ書く前にこれを挟む（ゲームごとの保存の
     * refreshGamePrefsFromFile と同じ考え方で、対象は保存ごと）
     */
    private fun refreshRomsStoreFromFile() {
        syncStoreCopyFromFile("roms", getSharedPreferences("roms", Context.MODE_PRIVATE))
    }

    override fun onResume() {
        super.onResume()
        // 本体プロセスが書いた並び順・お気に入り・所属・表紙を、このプロセスの
        // "library" の写しへ読み直す（前面に戻るたび。古い写しのまま読んだり、
        // 棚側の書き込みで本体の変更を巻き戻したりしないため）
        Library.syncCrossKeysFromFile(this, Library.prefs(this))
        SystemBars.hide(this)
        // 個別メニューの変更の控えを読み直す（結果が捨てられた場合の保険。
        // 前面に戻るたびに正本へ寄せる。詳細は applyPendingUpdate）
        if (!done) applyPendingUpdate()
        // ダウンロード済みの更新があれば、更新の画面を記録から出す。本体の
        // 完了の届けは別プロセスのこの画面へ届かないため、前面に戻るたびに
        // 見る（一覧・設定での出し直しと同じ仕組み。二重出しは共有の印で締める）
        if (!done) Updater.presentReadyOnResume(this)
        refreshTopLayout() // 戻ってきたときに帯の配置（バッテリーの幅など）を測り直す
        refreshShelfSyncBanner() // 戻ってきた時点の同期の状態を帯に合わせる
        fragment?.setCartArrangement(cartArrangement()) // 設定で並び方を変えて戻ってきたら、棚へ送り直す
        // 設定で見た目を変えて戻ってきたら、3D の棚を閉じて一覧にする。
        // 返す番号は選ばれた見た目に合わせる（歯車の「見た目」項目と同じ
        // 振り分け：ボックスアートは 5、それ以外は 3）。番号を 3 に固定して
        // いたため、「ボックスアート」に変えても一覧側が "list" を書き戻し、
        // シンプルな一覧になっていた
        val styleNow = freshGlobalString("libraryStyle") ?: "list"
        if (!done && styleNow != "cart") {
            done = true
            setResult(Activity.RESULT_OK, Intent().putExtra(RESULT_ACTION, ACTION_SETTINGS).putExtra(RESULT_ITEM, if (styleNow == "box") 5 else 3))
            finish()
        }
        if (!done) syncLibraryPanel() // 2 つ目の画面のパネル。設定などから戻ったときも出し直し・状態合わせをする（閉じるのは onDestroy だけ）
        // 進み具合の見張りは onCreate で始めて onDestroy まで続ける（ここでは始め直さない）
    }

    override fun onPause() {
        // ライブラリのパネルはここでは閉じない（設定や個別メニューが上に開いても
        // 出しっぱなしにする）。閉じるのは、この画面が終わるとき（onDestroy）だけ。
        // ゲームが始まるときは、一覧側（MainActivity）は自分のパネルを閉じずに
        // 残し、ゲーム側のパネルが出た時点で閉じる（起動時の引き継ぎ）。この画面は
        // 結果で終わるので、引き継ぎはそちらで完結する
        // 進み具合の見張りもここでは止めない（出しっぱなしのパネルが、前面で
        // なくても進み具合へ追随するように。止めるのは onDestroy）
        super.onPause()
    }

    /**
     * 棚表示中の 2 つ目の画面のパネル（再開／同期／更新）を出す・作り直す。
     * 出す条件と出す画面は、一覧側（MainActivity）と共通（共通設定 secondScreenPanel と
     * panelDisplay）。この画面は別プロセスで、設定画面（本体プロセス）で変えた値が
     * 写しに届かないため、出否・出す画面・記録ページ・暗転間隔は保存ファイルから
     * 直接読む（freshGlobalString 等。並び方・見た目と同じ対策）。
     * 起動は棚で選んだときと同じ結果（ACTION_PLAY）で一覧側へ返し、同期は
     * エンジンをプロセスまたぎで走らせないため結果（ACTION_SYNC_NOW）で委譲する。
     */
    private fun syncLibraryPanel() {
        val g = GameConfig.globalPrefs(this)
        if (libraryPanel == null) {
            val store = panelStore
            libraryPanel = LibrarySecondPanel(
                this,
                chosenDisplayId = { freshGlobalString("panelDisplay")?.toIntOrNull() ?: -1 },
                enabled = { freshGlobalBoolean("secondScreenPanel", true) },
                links = LibraryPanelLinks(
                    resumeEntry = {
                        // 隠したゲームは「最近遊んだゲーム」と同じく除く（隠したのに
                        // ここから出て起動できてしまうため）。隠す操作は本体プロセスの
                        // 個別メニューで行われるため、集合は保存ファイルから直接読む
                        val hidden = freshHidden()
                        store.listRoms()
                            .filter { store.resumeStateFile(it.name).exists() && it.name !in hidden }
                            .maxByOrNull { store.resumeStateFile(it.name).lastModified() }
                    },
                    recentEntries = {
                        val hidden = freshHidden()
                        // 「続きから遊ぶ」と同じ対象（隠したゲームを除いた続き）を重複除けに使う
                        val resumeName = store.listRoms()
                            .filter { store.resumeStateFile(it.name).exists() && it.name !in hidden }
                            .maxByOrNull { store.resumeStateFile(it.name).lastModified() }?.name
                        store.listRoms()
                            .filter { store.lastPlayed(it.name) > 0 && it.name !in hidden && it.name != resumeName }
                            .take(10)
                    },
                    artFile = { libraryPanelArtFile(this, store, it.name) },
                    // 表示名の変更は本体プロセスの個別メニューで行われるため、保存ファイルから直接読む
                    title = { freshPanelTitle(it.name) },
                    lastPlayed = { store.lastPlayed(it.name) },
                    resumeModified = { store.resumeStateFile(it.name).lastModified() },
                    onLaunch = { entry -> finishPlayByName(entry.name, RomStore.locatorOf(entry)) },
                    // 同期ボードの材料（設定・前回の実行・競合）は本体プロセスが書く保存に
                    // あるため、ボードを作る前に保存ファイルから写しへ読み直す
                    syncRows = { refreshSyncStoresFromFile(); librarySyncRows(this) },
                    onSyncNow = { backend -> finishSyncNow(backend) },
                    // 同期のエンジンは本体プロセスで走るため、このプロセスの SyncProgress は
                    // 常に止まっている（進み具合ページは本体の一覧側のパネルで出る）
                    syncProgress = { librarySyncProgressRows() },
                    updateState = {
                        // 前回の確認は設定の記録（prefs_v2）を保存ファイルから
                        // 直接読む。確認は設定画面（本体プロセス）でも行われる
                        // ため、このプロセスの写し経由では古いままになる
                        // （Updater.lastCheckFresh）。
                        // 裏ダウンロードの進み具合は本体プロセスの中の状態で、
                        // このプロセスからは見えないため、ここでは常に「動いていない」になる
                        val lc = Updater.lastCheckFresh(this)
                        val bg = Updater.bgState()
                        LibraryUpdateState(lc.at, lc.result, lc.number, lc.error, bg.active, bg.number, bg.pct, Updater.isCheckingNow(), Updater.pendingReadyNumber(this))
                    },
                    onCheckNow = { Updater.checkNow(this) }, // 歯車の 23 と同じく、棚の画面でその場で確かめる（前は一覧側へ委譲していた）
                    onCancelDownload = { Updater.cancelBackgroundDownload() },
                    onInstallReady = { Updater.presentReadyFromPanel(this) },
                    // 棚の真ん中のゲームは、棚からの通知（onCartFocused）で受ける。
                    // セーブ管理・メモなど「選ばれているゲーム」のページは、
                    // 一覧側と同じくこれで動く（ボックス側の真ん中のゲームと同じ役）
                    selectedEntry = {
                        // 実体の場所（loc）があればそちらを優先して引く。名前だけでは、
                        // 別フォルダにある同名の別実体が対象になってしまう
                        // （loc が無い・合わないときだけ名前で引く。他の引き直しと同じ形）
                        val roms = store.listRoms()
                        (focusedRomLoc?.takeIf { it.isNotEmpty() }?.let { l -> roms.firstOrNull { RomStore.locatorOf(it) == l } })
                            ?: focusedRomName?.let { id -> roms.firstOrNull { it.name == id } }
                    },
                    manageModel = { libraryManageModel(store, it.name) },
                    onSaveBackup = { e ->
                        if (!store.backupSave(e.name)) {
                            android.widget.Toast.makeText(this, R.string.backup_failed, android.widget.Toast.LENGTH_SHORT).show()
                        }
                        libraryPanel?.refreshContent()
                    },
                    onSaveRestore = { e -> cartPanelSaveRestore(e) },
                    onStateLock = { e, slot, locked ->
                        store.setStateLocked(e.name, slot, locked)
                        libraryPanel?.refreshContent()
                    },
                    onStateHistory = { e, slot -> cartPanelStateHistory(e, slot) },
                    // 検索：上の「探す」のダイアログが開いている間だけ検索ページになる。
                    // キーの入力は、ダイアログの入力欄と棚の絞り込みへそのまま流す
                    searchActive = { searchDialogOpen },
                    // ダイアログが開いている間は、決定前の下書きを見せる（棚への反映は決定のときだけ）
                    searchQuery = { searchDraft ?: searchQuery },
                    onSearchQuery = { q ->
                        if (searchDialogOpen) {
                            // 決定前は下書きだけを変える。棚の絞り込みへは流さない
                            // （キャンセルで閉じれば、下書きは捨てられ元の文字列のままになる）
                            searchDraft = q
                            searchInput?.let { input ->
                                if (input.text.toString() != q) {
                                    input.setText(q)
                                    input.setSelection(input.text.length)
                                }
                            }
                            libraryPanel?.refreshContent() // パネルの表示文字列を下書きに合わせる
                        } else {
                            searchQuery = q
                            pushGames()
                        }
                    },
                    // 絞り込みのボタンは棚のタブと同じ並び・同じ鍵。切り替えは
                    // 棚への命令（filter:<id>）で送り、棚から filter_changed が
                    // 戻ってきたときに、こちらの選択表示も合う
                    searchFilters = { cartPanelSearchFilters() },
                    onSearchFilter = { id -> fragment?.command("filter:$id") },
                    onMemoSave = { e, text ->
                        // 書く前に保存ファイルから読み直し、本体プロセスの個別
                        // メニューでの変更（メモ・表示名・チート全体・ピン留め）を
                        // 古い写しで巻き戻さない
                        refreshRomsStoreFromFile()
                        store.setMemo(e.name, text)
                        libraryPanel?.refreshContent()
                    },
                    // メモは保存ファイルから読み直す。編集は本体プロセスの
                    // 個別メニューで行われるため、このプロセスの写しでは
                    // 編集前のままになる（RomStore.freshMemo の説明を参照）
                    memoText = { store.freshMemo(it.name) },
                    // 整理・チート・クイック設定・プラグイン・表示名・ステート写真も、
                    // 真ん中のゲーム（selectedEntry）で一覧側と同じに動く
                    organizeModel = { e ->
                        // お気に入り・所属は保存ファイルから読み直す（付け外しは
                        // 本体プロセスの個別メニューで行われるため、このプロセスの
                        // 写しでは古いままになる。歯車の判定・メモと同じ理由）
                        val lib = Library.prefs(this)
                        val snap = FreshPrefs.snapshot(this, "library")
                        val favs: Set<String> = if (snap != null) {
                            (snap["favorites"] as? Set<*>)?.filterIsInstance<String>()?.toHashSet() ?: emptySet()
                        } else Library.favorites(lib)
                        val cols = if (snap != null) Library.collectionsFromRaw(snap["collections"] as? String)
                            else Library.collections(lib)
                        val mine: Set<String> = if (snap != null) {
                            cols.filter { c -> (snap["collectionMembers:${c.id}"] as? Set<*>)?.contains(e.name) == true }
                                .mapTo(HashSet()) { it.id }
                        } else Library.collectionsOf(lib, e.name)
                        LibraryOrganizeModel(
                            isFavorite = e.name in favs,
                            collections = cols.map { LibraryCollectionState(it.id, it.name, it.id in mine) },
                        )
                    },
                    onToggleFavorite = { e ->
                        val lib = Library.prefs(this)
                        Library.syncCrossKeysFromFile(this, lib) // 書く前に相手の変更を読み直す（巻き戻し防止）
                        Library.toggleFavorite(lib, e.name)
                        pushGamesMembership()
                        libraryPanel?.refreshContent()
                    },
                    onToggleCollection = { e, id, on ->
                        val lib = Library.prefs(this)
                        Library.syncCrossKeysFromFile(this, lib)
                        Library.setCollectionMember(lib, id, e.name, on)
                        pushGamesMembership()
                        libraryPanel?.refreshContent()
                    },
                    // 並び替え方式は一覧側と共通の保存（Library の sort）。変えたら
                    // 棚の一覧もその場で並べ直して送り直す
                    sortValue = { runCatching { Library.prefs(this).getInt("sort", Library.SORT_RECENT) }.getOrDefault(Library.SORT_RECENT) },
                    onSortChange = { v ->
                        val lib = Library.prefs(this)
                        Library.syncCrossKeysFromFile(this, lib)
                        lib.edit().putInt("sort", v).commit()
                        resortShelf(lib)
                        libraryPanel?.refreshContent()
                    },
                    collectionReorderTarget = {
                        // 棚でコレクションのタブを選んでいるときだけ、そのコレクションを対象にする
                        val id = currentFilter.takeIf { it.startsWith("col:") }?.substring(4)
                        val lib = Library.prefs(this)
                        val c = id?.let { cid -> Library.collections(lib).firstOrNull { it.id == cid } }
                        c?.let { LibraryNamedTarget(it.id, it.name) }
                    },
                    onOpenCollectionReorder = { id -> finishReorder(id, false) },
                    favoritesExist = {
                        // お気に入りの有無は保存ファイルから読み直す（本体プロセスで
                        // 付け外しされても、このプロセスの写しでは古いままになるため。
                        // ファイルが読めたのにキーが無い場合は「お気に入り無し」が正）
                        val snap = FreshPrefs.snapshot(this, "library")
                        if (snap != null) (snap["favorites"] as? Set<*>)?.isNotEmpty() == true
                        else Library.favorites(Library.prefs(this)).isNotEmpty()
                    },
                    onOpenFavoritesReorder = { finishReorder(null, true) },
                    hiddenGames = {
                        val lib = Library.prefs(this)
                        val valid = store.listRoms().mapTo(HashSet()) { it.name }
                        Library.hidden(lib).filter { it in valid }
                            .mapNotNull { name -> store.listRoms().firstOrNull { it.name == name } }
                            .sortedBy { store.displayTitleNoExt(it.name).lowercase() }
                    },
                    onUnhide = { e -> finishUnhide(e.name) },
                    cheats = { e -> CheatFile.load(store.cheatFile(e.name)) },
                    // チート全体の表示は保存ファイルから読み直す。切り替えは
                    // 本体プロセスのチート画面でも行われるため、このプロセスの
                    // 写しでは切り替え前のままになる（RomStore.freshCheatsMaster
                    // の説明を参照）
                    cheatsMaster = { e -> store.freshCheatsMaster(e.name) },
                    onCheatToggle = { e, name, codes, on ->
                        // パネル表示後にチートの追加・削除・並び替えがあると
                        // 番号は別のチートを指すため、渡された名前とコードで
                        // 読み直した一覧から引き直す。名前が変わっている場合は
                        // コードの組で引く（重複判定と同じく、チートの同一性は
                        // コードで決まる）。どちらでも見つからなければ何もしない
                        val list = CheatFile.load(store.cheatFile(e.name))
                        var index = list.indexOfFirst { it.name == name && it.codes == codes }
                        if (index < 0) {
                            val key = CheatFile.codeKey(codes)
                            if (key.isNotEmpty()) {
                                index = list.indexOfFirst { CheatFile.codeKey(it.codes) == key }
                            }
                        }
                        if (index >= 0) {
                            list[index].enabled = on
                            CheatFile.save(store.cheatFile(e.name), list)
                        }
                        libraryPanel?.refreshContent()
                    },
                    onCheatMaster = { e, on ->
                        // 書く前に保存ファイルから読み直す（メモ保存と同じ理由）
                        refreshRomsStoreFromFile()
                        store.setCheatsMaster(e.name, on)
                        libraryPanel?.refreshContent()
                    },
                    onCheatAdd = { e, name, codes -> cartPanelCheatAdd(e, name, codes) },
                    quickSettings = { e -> cartPanelQuickSettings(e) },
                    onQuickSettingBool = { e, key, value ->
                        // 書く前に保存ファイルから読み直し、設定画面（本体プロセス）の
                        // 変更を古い写しで巻き戻さない。自分の書き込みは commit() で
                        // ファイルまで同期させる（次の読み直しで自分の変更を
                        // 巻き戻さないため。syncCrossKeysFromFile と同じ流儀）
                        refreshGamePrefsFromFile(store, e.name)
                        GameConfig.gamePrefs(this, store, e.name).edit().putBoolean(key, value).commit()
                        libraryPanel?.refreshContent()
                    },
                    onQuickSettingList = { e, key, value ->
                        refreshGamePrefsFromFile(store, e.name)
                        GameConfig.gamePrefs(this, store, e.name).edit().putString(key, value).commit()
                        libraryPanel?.refreshContent()
                    },
                    plugins = { e -> cartPanelPlugins(e) },
                    hasPlugins = { e -> panelStore.saveEditPlugins(e.name).isNotEmpty() },
                    onPluginDelete = { e, fileName -> cartPanelPluginDelete(e, fileName) },
                    patches = { e -> store.patchesFor(e.name).map { LibraryPatchRow(it.name, store.patchDisplayName(it)) } },
                    onPatchRemove = { e, fileName ->
                        val f = store.patchesFor(e.name).firstOrNull { it.name == fileName }
                        if (f != null) store.removePatch(f)
                        libraryPanel?.refreshContent()
                    },
                    // ショートカットは一覧側と同じ並び（設定・更新確認・同期・
                    // 並び替え・コレクション）。実行は棚から委譲できる既存の入口へ渡す
                    shortcuts = {
                        listOf(
                            LibraryShortcut("settings", getString(R.string.settings_title)),
                            LibraryShortcut("checknow", getString(R.string.pg_updateCheck_title)),
                            LibraryShortcut("sync_cloud", getString(R.string.sync_backend_cloud) + "：" + getString(R.string.cloud_now_title)),
                            LibraryShortcut("sync_nas", getString(R.string.sync_backend_nas) + "：" + getString(R.string.cloud_now_title)),
                            LibraryShortcut("sync_folder", getString(R.string.sync_backend_folder) + "：" + getString(R.string.cloud_now_title)),
                            LibraryShortcut("reorder", getString(R.string.menu_reorder)),
                            LibraryShortcut("collections", getString(R.string.collections_title)),
                        )
                    },
                    onShortcut = { id ->
                        when (id) {
                            // 「設定」は歯車の「設定」と同じく、棚を閉じずに直接開く（前は一覧側へ委譲していた）
                            "settings" -> { SettingsActivity.open(this, null, SettingsActivity.ORIGIN_CART); overridePendingTransition(0, 0) }
                            // 「今すぐ確かめる」も歯車の 23 と同じく、棚の画面でその場で確かめる（前は一覧側へ委譲していた）
                            "checknow" -> Updater.checkNow(this)
                            "sync_cloud" -> finishSyncNow(SyncState.BACKEND_CLOUD)
                            "sync_nas" -> finishSyncNow(SyncState.BACKEND_NAS)
                            "sync_folder" -> finishSyncNow(SyncState.BACKEND_FOLDER)
                            "reorder" -> finishSettingsItem(8)
                            "collections" -> finishSettingsItem(19)
                        }
                    },
                    onRename = { e, text ->
                        // 書く前に保存ファイルから読み直す（メモ保存と同じ理由）
                        refreshRomsStoreFromFile()
                        store.setTitle(e.name, text)
                        // 棚の表示名もその場で合わせる（お気に入りの ★ は今の状態で付け直す）
                        games = games.map { g ->
                            if (g.id != e.name) g
                            else g.copy(name = (if (g.fav) "★ " else "") + store.displayTitleNoExt(e.name))
                        }
                        pushGames()
                        libraryPanel?.refreshContent()
                    },
                    // 接続テスト：RelayPicker はソケットの計測だけの部品なので、
                    // 棚のプロセスでも同じものをそのまま使う（部屋は作らない・入らない）
                    netTestState = {
                        val p = getSharedPreferences("net", MODE_PRIVATE)
                        val relay = runCatching { p.getString("relayHost", "") }.getOrNull() ?: ""
                        val method = runCatching { p.getInt("method", NetMethod.AUTO) }.getOrDefault(NetMethod.AUTO)
                        LibraryNetTestState(relay, getString(when (method) {
                            NetMethod.TCP -> R.string.net_method_tcp
                            NetMethod.UDP -> R.string.net_method_udp
                            NetMethod.RELAY -> R.string.net_method_relay
                            NetMethod.WIFI_DIRECT -> R.string.net_method_wifidirect
                            NetMethod.BLUETOOTH -> R.string.net_method_bt
                            NetMethod.PUNCH -> R.string.net_method_punch
                            NetMethod.ROLLBACK -> R.string.net_method_rollback
                            NetMethod.WIFI_AWARE -> R.string.net_method_aware
                            else -> R.string.net_method_auto
                        }), netTesting, netTestResultText, netTestResultOk)
                    },
                    onNetTest = {
                        if (!netTesting) {
                            val p = getSharedPreferences("net", MODE_PRIVATE)
                            val cands = RelayPicker.candidates(runCatching { p.getString("relayHost", "") }.getOrNull() ?: "", runCatching { p.getInt("port", NetPlan.DEFAULT_PORT) }.getOrDefault(NetPlan.DEFAULT_PORT))
                            if (cands.isNotEmpty()) {
                                netTesting = true
                                netTestResultText = null
                                libraryPanel?.refreshContent()
                                RelayPicker.pick(cands) { results ->
                                    runOnUiThread {
                                        netTesting = false
                                        val best = results.firstOrNull { it.ms != null }
                                        if (best != null) {
                                            netTestResultOk = true
                                            netTestResultText = getString(R.string.libpanel_net_ok, best.candidate.host + ":" + best.candidate.port, (best.ms ?: 0L).toInt())
                                        } else {
                                            netTestResultOk = false
                                            netTestResultText = getString(R.string.libpanel_net_ng)
                                        }
                                        libraryPanel?.refreshContent()
                                    }
                                }
                            }
                        }
                    },
                    coverRows = {
                        // 表紙の表示と変更は棚側でも同じ Library の記録を使う
                        val lib = Library.prefs(this)
                        val arranged = Library.arrange(store, lib, store.listRoms(), "")
                        Library.collections(lib).map { c ->
                            val members = Library.collectionMembers(lib, c.id)
                            val ordered = arranged.filter { it.name in members }
                            val cover = Library.collectionCoverGame(lib, c.id, ordered)
                            LibraryCoverRow(c.id, c.name, cover?.let { store.displayTitleNoExt(it.name) }, cover, ordered)
                        }
                    },
                    onSetCover = { id, romName ->
                        val lib = Library.prefs(this)
                        Library.syncCrossKeysFromFile(this, lib)
                        Library.setCollectionCover(lib, id, romName)
                        libraryPanel?.refreshContent()
                    },
                    onStateLaunch = { e, slot -> finishStatePlay(e.name, RomStore.locatorOf(e), slot) },
                ),
                initialPage = { freshGlobalInt("libraryPanelPage", 0) },
                onPageChange = { p ->
                    // ページ記録は prefs_v2 への書き込み。書く前に保存ファイルから
                    // 読み直し、棚を開いたまま設定画面で変えた全体設定を、棚の
                    // 古い写し全体の書き出しで巻き戻さない。自分の書き込みは
                    // commit() でファイルまで同期させる
                    syncStoreCopyFromFile("prefs_v2", g)
                    g.edit().putInt("libraryPanelPage", p).commit()
                },
                dimMinutes = { freshGlobalString("panelDim")?.toIntOrNull() ?: 0 },
            ).also { it.start() }
        } else {
            libraryPanel?.recheck() // 設定で切られた・出す画面が変わっていたら、前面に戻ったここで合わせる
            libraryPanel?.refreshContent()
        }
    }

    /**
     * 歯車の項目番号で一覧側へ返す（棚の歯車メニューの「そのほか」と同じ返し方）。
     * 戻ったときの復元の印（効いている絞り込み・真ん中のゲーム・検索文字列）も付ける
     * （遊ぶ・通信の結果と同じ。一覧側が印を覚えて、開き直した棚を元の場所に戻す）
     */
    private fun finishSettingsItem(code: Int) {
        if (done) return
        done = true
        val data = Intent().putExtra(RESULT_ACTION, ACTION_SETTINGS).putExtra(RESULT_ITEM, code)
            .putExtra(RESULT_FILTER, currentFilter)
            .putExtra(RESULT_SEARCH, searchQuery)
        focusedRomName?.let { data.putExtra(RESULT_ROM, it) }
        setResult(Activity.RESULT_OK, data)
        finish()
    }

    // ---- 歯車の項目のうち、棚の上で処理するもの（棚を閉じない） ----

    /** 歯車の「並び順」（一覧側の chooseSort と同じ選択肢・同じ保存。棚の上では、並べ直してその場で送り直す） */
    private fun shelfChooseSort() {
        val labels = arrayOf(getString(R.string.sort_recent), getString(R.string.sort_name), getString(R.string.sort_platform), getString(R.string.sort_added), getString(R.string.sort_playtime))
        // 選択肢の位置と保存値の対応（一覧側と同じ）
        val values = intArrayOf(Library.SORT_RECENT, Library.SORT_NAME, Library.SORT_PLATFORM, Library.SORT_ADDED, Library.SORT_PLAYTIME)
        val lib = Library.prefs(this)
        Library.syncCrossKeysFromFile(this, lib) // 現在の印も書き込みも、最新の値で行う
        val cur = runCatching { lib.getInt("sort", Library.SORT_RECENT) }.getOrDefault(Library.SORT_RECENT)
        val checked = values.indexOf(cur)
        PadDialog(this).setTitle(R.string.menu_sort)
            .setSingleChoiceItems(labels, checked) { d, which ->
                lib.edit().putInt("sort", values[which]).commit()
                resortShelf(lib)
                libraryPanel?.refreshContent()
                d.dismiss()
            }.show()
    }

    /** 歯車の「このアプリについて」（一覧側の showAbout と同じ中身） */
    private fun shelfShowAbout() {
        PadDialog(this)
            .setTitle(R.string.app_name)
            .setMessage(getString(R.string.about_text, BuildConfigInfo.versionName(this)) + "\n\n" + MenuKeys.deviceInfo() +
                (if (MenuKeys.isAynThor()) "（AYN Thor）" else ""))
            .setPositiveButton(android.R.string.ok, null)
            .show()
    }

    /**
     * 歯車の「ラベルをまとめて取ってくる」（棚専門。一覧側の fetchLabels と同じ取得）。
     * 一覧側の描き直し（アダプター・ボックス）に当たるものは棚には無いが、取れたラベルは
     * labelWatch がその場で拾って板へ貼り替える
     */
    private fun shelfFetchLabels() {
        val list = panelStore.listRoms()
        android.widget.Toast.makeText(this, R.string.label_fetching, android.widget.Toast.LENGTH_SHORT).show()
        shelfIo.execute {
            // ダウンロード中はポップアップを出す（一覧側と同じ ArtDownloadUi で挟む）
            ArtDownloadUi.begin(this)
            try {
                var got = 0
                for (e in list) {
                    // 一括取得は「見つからなかった印」を見る（一覧側と同じ）
                    val label = if (CartLabels.shouldTry(applicationContext, panelStore, e.name) ||
                        runCatching { RepoArt.romhackLabelNameHit(applicationContext, e.nameWithoutExtension) }.getOrDefault(false) ||
                        runCatching { RepoArt.romhackLabelRecordHit(applicationContext, panelStore, e) }.getOrDefault(false)) {
                        runCatching { CartLabels.fetch(this, panelStore, e) }.getOrDefault(false)
                    } else CartLabels.hasLabel(applicationContext, panelStore, e.name)
                    if (label) ++got
                }
                runOnUiThread { android.widget.Toast.makeText(this, getString(R.string.label_done, got, list.size), android.widget.Toast.LENGTH_LONG).show() }
            } finally {
                ArtDownloadUi.end()
            }
        }
    }

    /** 棚の上で処理する項目の裏仕事（ラベルの一括取得・バックアップの書き出しと戻し） */
    private val shelfIo = java.util.concurrent.Executors.newSingleThreadExecutor()

    /** 作り直しのときに書き出しの選択（ステートも含めるか）を戻すための、保存束の鍵 */
    private val STATE_SHELF_EXPORT_WITH_STATES = "cartExportWithStates"
    private var shelfExportWithStates = true
    private val shelfExportBackup = registerForActivityResult(ActivityResultContracts.CreateDocument("application/zip")) { uri ->
        if (uri != null) shelfIo.execute {
            val n = runCatching { SaveBackup.export(this, uri, shelfExportWithStates) }.getOrDefault(-1)
            runOnUiThread { android.widget.Toast.makeText(this, if (n >= 0) getString(R.string.backup_exported, n) else getString(R.string.backup_failed), android.widget.Toast.LENGTH_LONG).show() }
        }
    }
    private val shelfImportBackup = registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) {
            // ファイルを選んでいる間にゲームが始まっていたら戻さない（選ぶ前の確認と同じ歯止め）
            if (EmulatorActivity.anyGameRunning(applicationContext)) {
                android.widget.Toast.makeText(this, R.string.asb_running, android.widget.Toast.LENGTH_LONG).show()
            } else shelfIo.execute {
                val r = SaveBackup.import(this, uri)
                runOnUiThread {
                    // 途中までしか戻らなかったときは、その旨の文にする（成功と取り違えないように）
                    android.widget.Toast.makeText(this, SaveBackup.importMessage(this, r), android.widget.Toast.LENGTH_LONG).show()
                    libraryPanel?.refreshContent() // 一覧側の refresh に当たる反映（棚の顔ぶれは変わらない）
                }
            }
        }
    }

    /** 歯車の「セーブを一括で書き出す」（一覧側の showBackupExport と同じダイアログ・同じ書き出し） */
    private fun shelfBackupExport() {
        PadDialog(this).setTitle(R.string.menu_backup_export)
            .setMessage(R.string.backup_export_help)
            .setPositiveButton(R.string.backup_with_states) { _, _ -> shelfExportWithStates = true; shelfExportBackup.launch("mgba_backup_" + MediaSaver.stamp() + ".zip") }
            .setNeutralButton(R.string.backup_saves_only) { _, _ -> shelfExportWithStates = false; shelfExportBackup.launch("mgba_saves_" + MediaSaver.stamp() + ".zip") }
            .setNegativeButton(android.R.string.cancel, null)
            .show()
    }

    /** 歯車の「バックアップから戻す」（一覧側の showBackupImport と同じダイアログ・同じ戻し） */
    private fun shelfBackupImport() {
        PadDialog(this).setTitle(R.string.menu_backup_import)
            .setMessage(R.string.backup_import_help)
            .setPositiveButton(android.R.string.ok) { _, _ ->
                // ゲームの実行中は戻さない（一覧側と同じ歯止め。棚は別プロセスのため、
                // 実行中の印は EmulatorActivity の控え経由で判定する）
                if (EmulatorActivity.anyGameRunning(applicationContext)) {
                    android.widget.Toast.makeText(this, R.string.asb_running, android.widget.Toast.LENGTH_LONG).show()
                } else {
                    shelfImportBackup.launch(arrayOf("application/zip", "application/octet-stream"))
                }
            }
            .setNegativeButton(android.R.string.cancel, null)
            .show()
    }

    /** 歯車とパネルの「セーブをパソコンと共有」で使うフォルダ選び（受け口は onCreate で登録する） */
    private val shelfFolderPicker = FolderPicker(this) { this }

    /** 歯車の「セーブをパソコンと共有」（一覧側の showSaveSync と同じダイアログ・同じ保存。同期そのものは走らない） */
    private fun shelfSaveSync() {
        PadDialog(this).setTitle(R.string.menu_save_sync).setMessage(R.string.save_sync_help)
            .setPositiveButton(R.string.save_sync_choose) { _, _ -> shelfFolderPicker.pickKey("syncFolder") }
            .setNeutralButton(R.string.save_sync_off) { _, _ -> SaveSync.setFolder(this, null) }
            .setNegativeButton(android.R.string.cancel, null).show()
    }

    /** パネルのステート写真から、そのステートを読んで起動する（一覧側が launch へ loadState を渡す）。
     *  実体の場所（loc）も一緒に返し、一覧側が同名の別実体と取り違えないようにする */
    private fun finishStatePlay(romName: String, loc: String, slot: Int) {
        // 同期中は起動しない（SyncGate。棚は閉じず、同期が終わればそのまま選べる）
        if (SyncGate.blockIfSyncing(this)) return
        if (done) return
        done = true
        val data = Intent().putExtra(RESULT_ACTION, ACTION_PLAY)
            .putExtra(RESULT_ROM, romName)
            .putExtra(RESULT_FILTER, currentFilter)
            .putExtra(RESULT_SEARCH, searchQuery)
            .putExtra(RESULT_STATE, slot)
        if (loc.isNotEmpty()) data.putExtra(RESULT_LOC, loc)
        setResult(Activity.RESULT_OK, data)
        finish()
    }

    /** お気に入り・コレクションの所属を、棚の一覧へその場で反映する（パネルの整理ページ用） */
    private fun pushGamesMembership() {
        val lib = Library.prefs(this)
        val favs = Library.favorites(lib)
        val colMembers = Library.collections(lib).map { it.id to Library.collectionMembers(lib, it.id) }
        var changed = false
        val next = games.map { g ->
            val fav = g.id in favs
            val cols = ArrayList<String>()
            for ((cid, members) in colMembers) if (g.id in members) cols += "col:$cid"
            val name = (if (fav) "★ " else "") + g.name.removePrefix("★ ")
            if (fav == g.fav && cols == g.cols && name == g.name) g
            else { changed = true; g.copy(name = name, fav = fav, cols = cols) }
        }
        if (changed) {
            games = next
            pushGames()
        }
    }

    /** 並び替え方式が変わったら、棚の一覧を新しい並びで送り直す（顔ぶれは今の棚のままにする） */
    private fun resortShelf(lib: android.content.SharedPreferences) {
        val arranged = Library.arrange(panelStore, lib, panelStore.listRoms(), "")
        // 同名の別実体は loc で区別する。id（ファイル名）だけで引くと重複が潰れて
        // 片方の実体が棚から消え、残った方の loc で別の実体が起動し得る。
        // loc が合う実体を優先し、合うものが無いときだけ名前で引く（他の引き直しと同じ形）。
        // 引き当てた実体は残りから外すので、同じ実体が2件並ぶこともない
        val remaining = games.toMutableList()
        val ordered = arranged.mapNotNull { e ->
            val loc = RomStore.locatorOf(e)
            val g = remaining.firstOrNull { it.id == e.name && it.loc == loc }
                ?: remaining.firstOrNull { it.id == e.name }
            if (g != null) remaining.remove(g)
            g
        }
        val next = ordered + remaining
        if (next != games) {
            games = next
            pushGames()
        }
    }

    /** パネルの絞り込みボタン（棚のタブと同じ並び・同じ鍵。選択は棚側の currentFilter が正） */
    private fun cartPanelSearchFilters(): List<LibrarySearchFilter> {
        if (tabsMode == "collections") {
            return tabsList.map { (id, name) -> LibrarySearchFilter(id, name, id == currentFilter) }
        }
        val out = ArrayList<LibrarySearchFilter>()
        out += LibrarySearchFilter("all", getString(R.string.boxmenu_tab_all), currentFilter == "all")
        if (games.any { it.fav }) out += LibrarySearchFilter("fav", getString(R.string.boxmenu_tab_fav), currentFilter == "fav")
        out += LibrarySearchFilter("GB", getString(R.string.boxmenu_tab_gb), currentFilter == "GB")
        out += LibrarySearchFilter("GBC", getString(R.string.boxmenu_tab_gbc), currentFilter == "GBC")
        out += LibrarySearchFilter("GBA", getString(R.string.boxmenu_tab_gba), currentFilter == "GBA")
        return out
    }

    /** パネルのセーブ管理から：電池セーブをバックアップから戻す（一覧側の panelSaveRestore と同じ一覧＋確認） */
    private fun cartPanelSaveRestore(entry: RomStore.RomEntry) {
        val store = panelStore
        val list = store.backups(entry.name)
        if (list.isEmpty()) {
            android.widget.Toast.makeText(this, R.string.backup_none, android.widget.Toast.LENGTH_SHORT).show()
            return
        }
        val names = list.map {
            val n = it.nameWithoutExtension // yyyyMMdd_HHmmss
            if (n.length == 15 && n[8] == '_') "${n.substring(0, 4)}/${n.substring(4, 6)}/${n.substring(6, 8)} ${n.substring(9, 11)}:${n.substring(11, 13)}:${n.substring(13, 15)}"
            else it.name
        }.toTypedArray()
        PadDialog(this)
            .setTitle(R.string.backup_title)
            .setItems(names) { _, which ->
                PadDialog(this)
                    .setMessage(getString(R.string.backup_confirm, names[which]))
                    .setPositiveButton(android.R.string.ok) { _, _ ->
                        val ok = store.restoreBackup(entry.name, list[which])
                        android.widget.Toast.makeText(this, if (ok) R.string.backup_restored else R.string.backup_failed, android.widget.Toast.LENGTH_SHORT).show()
                        libraryPanel?.refreshContent()
                    }
                    .setNegativeButton(android.R.string.cancel, null)
                    .show()
            }
            .show()
    }

    /** パネルのセーブ管理から：ステートを履歴から戻す（一覧側の panelStateHistory と同じ一覧＋確認） */
    private fun cartPanelStateHistory(entry: RomStore.RomEntry, slot: Int) {
        val store = panelStore
        val hist = store.stateHistory(entry.name, slot)
        if (hist.isEmpty()) return
        val fmt = java.text.SimpleDateFormat("M/d HH:mm", java.util.Locale.JAPAN)
        val labels = hist.map { fmt.format(java.util.Date(it.lastModified())) }
        val name = store.stateName(entry.name, slot)
        val title = getString(R.string.slot_history_title, slot) + (name?.let { ": $it" } ?: "")
        PadDialog(this)
            .setTitle(title)
            .setItems(labels.toTypedArray()) { _, which ->
                PadDialog(this)
                    .setTitle(R.string.slot_history)
                    .setMessage(getString(R.string.slot_history_confirm, slot, labels[which]))
                    .setNegativeButton(android.R.string.cancel, null)
                    .setPositiveButton(android.R.string.ok) { _, _ ->
                        if (store.stateLocked(entry.name, slot)) {
                            android.widget.Toast.makeText(this, getString(R.string.slot_restore_locked, slot), android.widget.Toast.LENGTH_SHORT).show()
                        } else {
                            val ok = store.restoreStateHistory(entry.name, slot, hist[which])
                            android.widget.Toast.makeText(this, if (ok) getString(R.string.slot_history_restored, slot) else getString(R.string.state_failed), android.widget.Toast.LENGTH_SHORT).show()
                        }
                        libraryPanel?.refreshContent()
                    }
                    .show()
            }
            .show()
    }

    /** パネルのチートページ：チートの追加（一覧側の panelCheatAdd と同じ検証・同じ保存。戻り値も同じく追加できたかどうか） */
    private fun cartPanelCheatAdd(entry: RomStore.RomEntry, name: String, codes: String): Boolean {
        val store = panelStore
        val code = codes.trim()
        if (code.isEmpty()) {
            android.widget.Toast.makeText(this, R.string.cheat_empty, android.widget.Toast.LENGTH_SHORT).show()
            return false
        }
        val gba = Library.platformOf(store, entry) == 0
        val problem = cheatValidateCodes(code, gba)
        if (problem != null) {
            val reason = when (problem.reason) {
                CHEAT_PROBLEM_CHAR -> R.string.cheat_valid_reason_char
                CHEAT_PROBLEM_FORMAT -> R.string.cheat_valid_reason_format
                else -> R.string.cheat_valid_reason_length
            }
            android.widget.Toast.makeText(this, getString(R.string.cheat_invalid_line, problem.line, getString(reason)), android.widget.Toast.LENGTH_LONG).show()
            return false
        }
        val list = CheatFile.load(store.cheatFile(entry.name))
        if (list.any { it.codes == code }) {
            android.widget.Toast.makeText(this, R.string.cheat_dupe_exists, android.widget.Toast.LENGTH_SHORT).show()
            return false
        }
        list += Cheat(name.trim(), code, true)
        val saved = CheatFile.save(store.cheatFile(entry.name), list)
        if (saved) libraryPanel?.refreshContent()
        else android.widget.Toast.makeText(this, R.string.state_failed, android.widget.Toast.LENGTH_SHORT).show()
        return saved
    }

    /**
     * パネルのクイック設定：ゲームごとの設定の項目（一覧側の panelQuickSettings と
     * 同じ作り。定義は prefs_game.xml、値の読み書きは設定画面と同じ gamePrefs）
     */
    private fun cartPanelQuickSettings(entry: RomStore.RomEntry): List<LibraryQuickSetting> {
        val store = panelStore
        // 読む前に保存ファイルから読み直す（設定画面＝本体プロセスでの変更を
        // 表示へ届けるため。太陽センサーの読み cartPanelHwLightExplicitlySet も
        // この後の呼び出しなので、ここで読み直せばそちらにも届く）
        refreshGamePrefsFromFile(store, entry.name)
        val prefs = GameConfig.gamePrefs(this, store, entry.name)
        val ext = entry.name.substringAfterLast('.', "").lowercase()
        val gba = ext in setOf("gba", "agb", "mb")
        val gb = ext in setOf("gb", "gbc", "sgb", "cgb", "dmg")
        val hide: Set<String> = when {
            gba -> PANEL_GB_ONLY
            gb -> PANEL_GBA_ONLY
            else -> emptySet()
        }
        val hwLightShown = if (!cartPanelHwLightExplicitlySet(entry) && cartPanelIsLightSensorGame(entry)) true else null
        val out = ArrayList<LibraryQuickSetting>()
        val parser = resources.getXml(R.xml.prefs_game)
        try {
            var event = parser.eventType
            while (event != org.xmlpull.v1.XmlPullParser.END_DOCUMENT) {
                if (event == org.xmlpull.v1.XmlPullParser.START_TAG) {
                    val tag = parser.name
                    if (tag == "SwitchPreferenceCompat" || tag == "ListPreference") {
                        val ns = "http://schemas.android.com/apk/res-auto"
                        val key = parser.getAttributeValue(ns, "key")
                        val titleRes = parser.getAttributeResourceValue(ns, "title", 0)
                        if (key != null && titleRes != 0 && key !in hide) {
                            val title = getString(titleRes)
                            val def = parser.getAttributeValue(ns, "defaultValue") ?: ""
                            if (tag == "SwitchPreferenceCompat") {
                                val stored = when (val raw = prefs.all[key]) {
                                    is Boolean -> raw
                                    is String -> raw == "1" || raw.equals("true", ignoreCase = true)
                                    is Number -> raw.toInt() != 0
                                    else -> null
                                }
                                val v = if (key == "hwLight" && hwLightShown != null) hwLightShown
                                else stored ?: (def == "true")
                                out += LibraryQuickSetting(key, title, true, v, "", emptyList(), emptyList())
                            } else {
                                val entriesRes = parser.getAttributeResourceValue(ns, "entries", 0)
                                val valuesRes = parser.getAttributeResourceValue(ns, "entryValues", 0)
                                if (entriesRes != 0 && valuesRes != 0) {
                                    val entries = resources.getStringArray(entriesRes).toList()
                                    val values = resources.getStringArray(valuesRes).toList()
                                    val v = prefs.getString(key, def) ?: def
                                    out += LibraryQuickSetting(key, title, false, false, v, entries, values)
                                }
                            }
                        }
                    }
                }
                event = parser.next()
            }
        } catch (_: Exception) {
            return emptyList()
        } finally {
            runCatching { (parser as? android.content.res.XmlResourceParser)?.close() }
        }
        return out
    }

    /** 太陽センサーの値が明示的に保存されているか（一覧側・設定画面と同じ判定） */
    private fun cartPanelHwLightExplicitlySet(entry: RomStore.RomEntry): Boolean =
        when (val v = GameConfig.gamePrefs(this, panelStore, entry.name).all["hwLight"]) {
            is Boolean -> true
            is String -> v == "1" || v == "0"
            is Number -> v.toString() == "1" || v.toString() == "0"
            else -> false
        }

    /** 太陽センサーの付いたゲームか（一覧側・設定画面と同じ判定） */
    private fun cartPanelIsLightSensorGame(entry: RomStore.RomEntry): Boolean {
        val file = panelStore.prepareForLaunch(entry) ?: return false
        val known = runCatching { CompatTable.lookup(this, file) }.getOrDefault(emptyMap())
        if (known["hwLight"] == "1") return true
        return panelStore.gameCode(file).take(3).uppercase() in setOf("U3I", "U32", "U33")
    }

    /** [cartPanelPlugins] の控え（ゲーム名 → ファイルの印と結果）。パネルの作り直しのたびに呼ばれるため、
     *  ファイルが変わっていなければ読み・解析を使い回す（RomStore.patchesFor と同じ作法） */
    private val cartPanelPluginsCache = java.util.concurrent.ConcurrentHashMap<String, Pair<String, List<LibraryPluginRow>>>()

    /** プラグインファイルの印（名前・長さ・更新時刻の組。追加・削除・中身の変更のどれでも変わる） */
    private fun cartPanelPluginsStamp(files: List<java.io.File>): String =
        files.joinToString("|") { "${it.name}:${it.length()}:${it.lastModified()}" }

    /** パネルのプラグインとパッチ：プラグインの一覧（一覧側の panelPlugins と同じ読み・同じ表示の行） */
    private fun cartPanelPlugins(entry: RomStore.RomEntry): List<LibraryPluginRow> {
        val files = panelStore.saveEditPlugins(entry.name)
        val stamp = cartPanelPluginsStamp(files)
        cartPanelPluginsCache[entry.name]?.let { (s, rows) -> if (s == stamp) return rows }
        val rows = files.map { f ->
            val plugin = runCatching { SaveEditCore.load(f.readText(), null) }.getOrNull()
            val line = if (plugin != null) getString(R.string.saveedit_plugin_line, plugin.name, plugin.entries.size) else f.name
            LibraryPluginRow(f.name, line)
        }
        cartPanelPluginsCache[entry.name] = stamp to rows
        return rows
    }

    /** パネルのプラグインとパッチ：プラグインの削除（一覧側と同じ確認ダイアログ） */
    private fun cartPanelPluginDelete(entry: RomStore.RomEntry, fileName: String) {
        val f = panelStore.saveEditPlugins(entry.name).firstOrNull { it.name == fileName } ?: return
        PadDialog(this)
            .setTitle(R.string.saveedit_delete)
            .setMessage(getString(R.string.saveedit_delete_msg, fileName))
            .setPositiveButton(R.string.rom_delete) { _, _ ->
                f.delete()
                libraryPanel?.refreshContent()
            }
            .setNegativeButton(android.R.string.cancel, null)
            .show()
    }

    /** パネルから選ばれたゲームを遊ぶ（棚で選んだときと同じ結果で一覧側へ返す） */
    private fun finishPlayByName(romName: String, loc: String) {
        // 同期中は起動しない（SyncGate。棚の一覧に無いゲームの経路は finishWith を
        // 通らないため、ここでも止める。棚は閉じない）
        if (SyncGate.blockIfSyncing(this)) return
        // パネルが指した実体の場所（loc）を優先して棚の一覧から引く。名前だけでは、
        // 棚の並びで先にある同名の別実体が起動してしまう
        // （loc が無い・合わないときだけ名前で引く。他の引き直しと同じ形）
        val game = (if (loc.isNotEmpty()) games.firstOrNull { it.loc == loc } else null)
            ?: games.firstOrNull { it.id == romName }
        if (game != null) {
            finishWith(ACTION_PLAY, game)
            return
        }
        // 棚の絞り込みで今は並んでいないゲーム（コレクション外など）は、棚の一覧には
        // 無いので、パネル側の実体の場所（loc）を一緒に返して一覧側で引き直せるようにする
        if (done) return
        done = true
        val data = Intent().putExtra(RESULT_ACTION, ACTION_PLAY)
            .putExtra(RESULT_ROM, romName)
            .putExtra(RESULT_FILTER, currentFilter)
            .putExtra(RESULT_SEARCH, searchQuery)
        if (loc.isNotEmpty()) data.putExtra(RESULT_LOC, loc)
        setResult(Activity.RESULT_OK, data)
        finish()
    }

    /** パネルの「いますぐ同期」を一覧側へ委譲する（同期のエンジンは本体のプロセスでだけ走らせる）。
     *  復元の印（絞り込みと真ん中のゲーム）も付ける */
    private fun finishSyncNow(backend: String) {
        if (done) return
        done = true
        val data = Intent().putExtra(RESULT_ACTION, ACTION_SYNC_NOW)
            .putExtra(RESULT_BACKEND, backend)
            .putExtra(RESULT_FILTER, currentFilter)
            .putExtra(RESULT_SEARCH, searchQuery)
        focusedRomName?.let { data.putExtra(RESULT_ROM, it) }
        setResult(Activity.RESULT_OK, data)
        finish()
    }

    /** パネルの「今すぐ確かめる」を一覧側へ委譲する（結果のダイアログは本体の画面で出すため）。
     *  パネル側の呼び出しは歯車の 23 と同じその場の確認へ移したため、今は呼び出しが無い。
     *  委譲の入口自体は残し、復元の印も他の委譲とそろえて付ける */
    private fun finishUpdateCheck() {
        if (done) return
        done = true
        val data = Intent().putExtra(RESULT_ACTION, ACTION_UPDATE_CHECK)
            .putExtra(RESULT_FILTER, currentFilter)
            .putExtra(RESULT_SEARCH, searchQuery)
        focusedRomName?.let { data.putExtra(RESULT_ROM, it) }
        setResult(Activity.RESULT_OK, data)
        finish()
    }

    /** パネルの「隠したゲームを戻す」を一覧側へ委譲する（隠す記録は本体のライブラリ保存が正のため）。
     *  復元の印（絞り込みと真ん中のゲーム）も付ける */
    private fun finishUnhide(romName: String) {
        if (done) return
        done = true
        val data = Intent().putExtra(RESULT_ACTION, ACTION_UNHIDE)
            .putExtra(RESULT_ROM_NAME, romName)
            .putExtra(RESULT_FILTER, currentFilter)
            .putExtra(RESULT_SEARCH, searchQuery)
        focusedRomName?.let { data.putExtra(RESULT_ROM, it) }
        setResult(Activity.RESULT_OK, data)
        finish()
    }

    /** パネルの「並び替える」を一覧側へ委譲する（並び替え画面は本体の画面のため）。
     *  復元の印（絞り込みと真ん中のゲーム）も付ける */
    private fun finishReorder(collectionId: String?, favorites: Boolean) {
        if (done) return
        done = true
        val data = Intent().putExtra(RESULT_ACTION, ACTION_REORDER)
            .putExtra(RESULT_FAVORITES, favorites)
            .putExtra(RESULT_FILTER, currentFilter)
            .putExtra(RESULT_SEARCH, searchQuery)
        focusedRomName?.let { data.putExtra(RESULT_ROM, it) }
        if (collectionId != null) data.putExtra(RESULT_COLLECTION, collectionId)
        setResult(Activity.RESULT_OK, data)
        finish()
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
                // ラベルが差し替わった板は、ラベルに紐付いたカートリッジの色も合わせて貼り替える
                var entries: Map<Pair<String, String>, RomStore.RomEntry>? = null
                var lib: android.content.SharedPreferences? = null
                val next = snapshot.map { g ->
                    val lf = labelFor(applicationContext, store, g.id)
                    val p = lf?.absolutePath
                    val v = lf?.lastModified() ?: 0L
                    // パスが同じでも、中身が差し替わっていれば（更新時刻が変われば）貼り替える。
                    // 前はパスだけを見ていたので、同じ場所への保存し直しが再起動するまで反映されなかった
                    if (p == g.labelPath && v == g.labelVer) return@map g
                    changed = true
                    var ng = g.copy(labelPath = p, labelVer = v)
                    // 同名の別実体は loc で区別する（名前だけだと別実体の色が付くことがある。
                    // loc が合う実体が無いときだけ名前で引く。他の引き直しと同じ形）
                    val em = entries ?: store.listRoms().associateBy { it.name to RomStore.locatorOf(it) }.also { entries = it }
                    val e = em[g.id to g.loc] ?: em.values.firstOrNull { it.name == g.id }
                    if (e != null) {
                        val lp = lib ?: Library.prefs(applicationContext).also { lib = it }
                        val c = CartColors.colorWithLabel(applicationContext, store, lp, e, p?.let { java.io.File(it) })
                        ng = ng.copy(colorId = c.id, colorArgb = c.front)
                    }
                    ng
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

    // ---- 本体プロセスの進み具合の見張り（同期・裏ダウンロード） ----
    // 同期と裏ダウンロードは本体プロセスで走るため、このプロセスの状態は
    // 変わらない。控えファイル（SyncProgress / Updater が書き出す）の更新を
    // この画面が生きている間ずっと見張り（設定等が前面にあってこの画面が
    // 前面でない間も、出しっぱなしのパネルへ追随させるため）、変わったら
    // パネルを作り直して進み具合を合わせる
    private val sharedStateHandler = Handler(Looper.getMainLooper())
    private var sharedStateWatching = false
    private var lastSyncSnapshotMtime = -1L
    private var lastBgSnapshotMtime = -1L
    private val sharedStateWatcher = object : Runnable {
        override fun run() {
            if (!sharedStateWatching) return
            // 本体全体を例外から守る：例外で再予約されずに見張りが死ぬと、
            // sharedStateWatching が立ったまま戻らず二度と始まらなくなるため、
            // 例外が出ても必ず次を予約する（Updater の startReadyWatch と同じ形）
            try {
                val syncM = runCatching { SyncProgress.snapshotFile(this@CartMenuActivity).lastModified() }.getOrDefault(-1L)
                val bgM = runCatching { Updater.bgSnapshotFile(this@CartMenuActivity).lastModified() }.getOrDefault(-1L)
                // 棚の同期中の帯は、控えの更新時刻が変わらなくても毎回合わせ直す
                // （更新時刻の粒度や 1 回の読み失敗で帯だけ固まり、上画面に何も
                // 出なくなる経路を断つため。パネルの作り直しは従来どおり変化時のみ）
                refreshShelfSyncBanner()
                if (syncM != lastSyncSnapshotMtime || bgM != lastBgSnapshotMtime) {
                    lastSyncSnapshotMtime = syncM
                    lastBgSnapshotMtime = bgM
                    if (!done) libraryPanel?.refreshContent()
                }
            } catch (e: Exception) {
                runCatching { CrashLog.write(applicationContext, "shelf", "sharedStateWatcher error=${e.javaClass.simpleName}") }
            }
            sharedStateHandler.postDelayed(this, SHARED_STATE_POLL_MS)
        }
    }

    private fun startSharedStateWatch() {
        lastSyncSnapshotMtime = runCatching { SyncProgress.snapshotFile(this).lastModified() }.getOrDefault(-1L)
        lastBgSnapshotMtime = runCatching { Updater.bgSnapshotFile(this).lastModified() }.getOrDefault(-1L)
        if (sharedStateWatching) return
        sharedStateWatching = true
        sharedStateHandler.postDelayed(sharedStateWatcher, SHARED_STATE_POLL_MS)
    }

    private fun stopSharedStateWatch() {
        sharedStateWatching = false
        sharedStateHandler.removeCallbacks(sharedStateWatcher)
    }

    /** 検索ダイアログを開いている間の決定前の文字列（下書き）。
     *  パネルのキーボードとダイアログの入力欄はこの下書きを編集し、棚へ
     *  反映するのは「探す」で決めたときだけ。キャンセルで閉じれば捨てられる */
    private var searchDraft: String? = null

    private fun readGames(): List<CartMenuGame> {
        val path = intent.getStringExtra(EXTRA_GAMES) ?: return emptyList()
        games = parseGames(File(path)) ?: run {
            // 読み取りに失敗したら記録を残し、直前の正常な一覧（予備）で開く。
            // 予備も読めないときだけ空の一覧になる（前は失敗が無言で、壊れた
            // 一覧のまま「ゲームが無い棚」が開いていた）
            runCatching { CrashLog.write(applicationContext, "shelf", "games json read failed: path=$path exists=${File(path).exists()} len=${File(path).length()}") }
            parseGames(File(path + ".bak")) ?: emptyList()
        }
        return games
    }

    /**
     * ゲーム一覧 JSON の解釈（ファイル自体が読めない・配列として壊れているときは null）。
     * 1件ごとの解釈は件ごとに倒す：必須キーの欠落などで壊れている1件はその1件だけを
     * 落とし、残りの件はそのまま棚に出す（前は全体を1つの runCatching で包んでいたため、
     * 1件の欠落で全件が null になり、.bak の古い一覧か空棚に落ちていた）。
     * ただし要素が1件以上あるのに全件が壊れているときは、ファイル全体の破損として
     * 従来どおり null を返し、読み手に .bak へ切り替えさせる
     */
    private fun parseGames(f: File): List<CartMenuGame>? = runCatching {
        val arr = JSONArray(f.readText())
        val parsed = List(arr.length()) { i ->
            runCatching {
                val o = arr.getJSONObject(i)
                val colsArr = o.optJSONArray("cols")
                val cols = if (colsArr == null) emptyList() else List(colsArr.length()) { j -> colsArr.getString(j) }
                CartMenuGame(o.getString("name"), o.getString("platform"), o.getString("color_id"),
                    o.optString("label_path").ifEmpty { null }, o.optLong("label_ver", 0), o.getString("id"), o.optBoolean("fav", false),
                    o.optInt("color_argb", 0), cols, loc = o.optString("loc"))
            }.getOrNull()
        }.filterNotNull()
        if (arr.length() > 0 && parsed.isEmpty()) null else parsed
    }.getOrNull()

    private fun finishWith(action: String, game: CartMenuGame? = null, delayMs: Long = 0, extras: Intent.() -> Unit = {}) {
        // 同期中は起動しない（SyncGate。遊ぶ・通信プレイ・通信ケーブルの結果を
        // 返す前に止める。棚は閉じず、同期が終わればそのまま選べる）
        if (action == ACTION_PLAY || action == ACTION_NET || action == ACTION_LINK) {
            if (SyncGate.blockIfSyncing(this)) return
        }
        if (done) return
        done = true
        val data = Intent().putExtra(RESULT_ACTION, action)
        if (game != null) {
            data.putExtra(RESULT_ROM, game.id)
            // 実体の場所も一緒に返す（一覧側が loc で引き直せるように。名前だけでは
            // 同名の別実体でゲームが始まってしまう）
            if (game.loc.isNotEmpty()) data.putExtra(RESULT_LOC, game.loc)
        }
        data.putExtra(RESULT_FILTER, currentFilter) // 選んだときの絞り込み（一覧の画面が、戻るときの復元に使う）
        data.putExtra(RESULT_SEARCH, searchQuery) // 選んだときの検索文字列（同じく復元に使う）
        data.extras()
        setResult(Activity.RESULT_OK, data)
        if (delayMs > 0) Handler(Looper.getMainLooper()).postDelayed({ finish() }, delayMs) else finish()
    }

    /** 歯車メニューの「スキン」から読み込む（設定画面の shellImport・shellImportFolder と同じ） */
    private val pickShellFileMenu = registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) SkinMenu.import(this, { ShellImport.importFile(it, uri) })
    }
    private val pickShellFolderMenu = registerForActivityResult(ActivityResultContracts.OpenDocumentTree()) { uri ->
        if (uri != null) SkinMenu.import(this, { ShellImport.importFolder(it, uri) })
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
        // 発火の記録（結果が届いたか・対象が残っていたかを、実機のログで確かめられるように）
        runCatching { CrashLog.write(applicationContext, "shelf", "result received: code=${r.resultCode} action=${data?.getStringExtra(GameMenuActivity.RESULT_ACTION)} game=${game?.id} new_name=${data?.getStringExtra(GameMenuActivity.RESULT_NEW_NAME)}") }
        if (r.resultCode != Activity.RESULT_OK || data == null || game == null) return@registerForActivityResult
        when (data.getStringExtra(GameMenuActivity.RESULT_ACTION)) {
            GameMenuActivity.ACTION_PLAY -> finishWith(ACTION_PLAY, game)
            GameMenuActivity.ACTION_NET -> NetPlan.from(data)?.let { plan ->
                finishWith(ACTION_NET, game) { plan.putInto(this) }
            }
            GameMenuActivity.ACTION_LINK -> data.getStringArrayListExtra(GameMenuActivity.RESULT_PARTNERS)
                ?.takeIf { it.isNotEmpty() }?.let { partners ->
                    // 相手の実体の場所（loc）も一緒に運ぶ（本体側の引き直しを loc 優先にするため。
                    // 名前だけでは同名の別実体に効いてしまう）
                    val locs = data.getStringArrayListExtra(GameMenuActivity.RESULT_PARTNER_LOCS)
                    finishWith(ACTION_LINK, game) {
                        putStringArrayListExtra(RESULT_PARTNERS, partners)
                        if (locs != null) putStringArrayListExtra(RESULT_PARTNER_LOCS, locs)
                    }
                }
            GameMenuActivity.ACTION_UPDATE -> applyGameUpdate(game, data)
            GameMenuActivity.ACTION_DELETED -> removeFromShelf(game)
            GameMenuActivity.ACTION_HIDDEN -> {
                // 隠すは表示だけ：棚の手持ちの一覧から消すだけで、データには触らない（削除と同じ扱い方）
                removeFromShelf(game)
            }
        }
    }

    /** ゲームを棚の手持ちの一覧から消す（削除・隠すの反映。結果の受け取りと控えの読み直しで共用） */
    private fun removeFromShelf(game: CartMenuGame) {
        // 同名の別実体まで消さないよう、loc が合う実体があるときは id+loc で消す
        // （loc が無い・合わないときは従来どおり id だけ。他の引き直しと同じ形）
        val byLoc = game.loc.isNotEmpty() && games.any { it.id == game.id && it.loc == game.loc }
        games = games.filter { g -> g.id != game.id || (byLoc && g.loc != game.loc) }
        pushGames()
    }

    /**
     * 個別メニューの変更の控え（cart3d_pending.json）を読み直して反映する。
     * 個別メニュー（本体プロセス）は、棚に効く変更を閉じるときに結果（Intent）と
     * 同じ内容をファイルにも残す（GameMenuActivity.writeShelfPending）。結果は
     * 一発勝負で、この画面が作り直された（:cart3d プロセスの再起動など）ときに
     * 受け側の覚え（menuGame）が消えていて捨てられることがあるため、前面に
     * 戻るたびに控えを読み直し、同じ反映（applyGameUpdate / removeFromShelf）を
     * 行う。これで、結果が届いた場合でも捨てられた場合でも、棚の表示は
     * 正本（本体プロセスの記録）へ必ず寄る。
     * 控えは読み終わったら消す（消費は一度だけ）。結果で既に反映済みの変更は、
     * 対象の見分けが既に新しい名前になっている・値が同じ・対象が一覧に無い、
     * のいずれかになり、二度目は何も起きない（冪等）。
     */
    private fun applyPendingUpdate() {
        val f = File(cacheDir, PENDING_FILE)
        if (!f.exists()) return
        val text = runCatching { f.readText() }.getOrNull()
        runCatching { f.delete() }
        if (text.isNullOrEmpty()) return
        runCatching {
            val o = JSONObject(text)
            val target = o.optString("target")
            if (target.isEmpty()) return@runCatching
            // 控えの対象は、書き手が付けた実体の場所（loc）があるときは id+loc で選ぶ。
            // 名前だけでは、同名の別実体（先頭のもの）が選ばれて、削除・隠す・
            // 名前変更が別の実体に効いてしまうため。loc が付いているのに合う実体が
            // 無いときは、名前へは倒さない（結果で既に反映済みで対象が消えている
            // 場合に、残った同名の別実体へ誤って効かせないため。その場合は
            // 反映するものが無いのが正しい）。
            // loc が無いのは、この対応より前に書かれた古い形式の控えだけなので、
            // その場合に限って従来どおり名前で1件を選ぶ
            val pendingLoc = o.optString("loc")
            val game = if (pendingLoc.isNotEmpty()) {
                games.firstOrNull { it.id == target && it.loc == pendingLoc }
            } else {
                games.firstOrNull { it.id == target }
            }
            // 発火の記録（控えが読めたか・対象が今の一覧にいたかを、実機のログで確かめられるように）
            runCatching { CrashLog.write(applicationContext, "shelf", "pending apply: target=$target has_loc=${pendingLoc.isNotEmpty()} matched=${game != null} action=${o.optString("action")} new_name=${o.optString("new_name")}") }
            if (game == null) return@runCatching
            when (o.optString("action")) {
                GameMenuActivity.ACTION_UPDATE -> applyGameUpdate(game, pendingIntent(o))
                GameMenuActivity.ACTION_DELETED, GameMenuActivity.ACTION_HIDDEN -> removeFromShelf(game)
            }
        }
    }

    /** 控え（JSON）から、結果の Intent と同じ形の Intent を組み直す（付いている項目だけ入れる） */
    private fun pendingIntent(o: JSONObject): Intent {
        val data = Intent()
        if (o.has("fav")) data.putExtra(GameMenuActivity.RESULT_FAV, o.optBoolean("fav"))
        if (o.has("color_id")) {
            data.putExtra(GameMenuActivity.RESULT_COLOR_ID, o.optString("color_id"))
            data.putExtra(GameMenuActivity.RESULT_COLOR_ARGB, o.optInt("color_argb"))
        }
        if (o.optBoolean("label")) data.putExtra(GameMenuActivity.RESULT_LABEL, true)
        if (o.has("title")) data.putExtra(GameMenuActivity.RESULT_TITLE, o.optString("title"))
        if (o.has("cols")) {
            val arr = o.optJSONArray("cols")
            val cols = ArrayList<String>()
            if (arr != null) for (i in 0 until arr.length()) cols += arr.optString(i)
            data.putStringArrayListExtra(GameMenuActivity.RESULT_COLS, cols)
        }
        if (o.has("new_name")) data.putExtra(GameMenuActivity.RESULT_NEW_NAME, o.optString("new_name"))
        if (o.has("label_path")) {
            data.putExtra(GameMenuActivity.RESULT_LABEL_PATH, o.optString("label_path"))
            data.putExtra(GameMenuActivity.RESULT_LABEL_VER, o.optLong("label_ver"))
        }
        return data
    }

    /** 個別メニューでの変更（お気に入り・色・ラベル）を、棚の表示へその場で反映する */
    private fun applyGameUpdate(game: CartMenuGame, data: Intent) {
        var changed = false
        var appliedNewName: String? = null // ファイル名の変更が棚の一覧へ実際に届いた場合だけ入る
        // 同名の別実体へ変更が波及しないよう、loc が合う実体があるときは id+loc で照合する
        // （loc が無い・合わないときは従来どおり id だけ。他の引き直しと同じ形）
        val byLoc = game.loc.isNotEmpty() && games.any { it.id == game.id && it.loc == game.loc }
        val next = games.map { g ->
            if (g.id != game.id || (byLoc && g.loc != game.loc)) return@map g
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
                val lf = store?.let { labelFor(applicationContext, it, g.id) }
                // パスだけでなく更新時刻も渡す（同じパスへ保存し直しただけでも、棚が読み直すように）
                ng = ng.copy(labelPath = lf?.absolutePath, labelVer = lf?.lastModified() ?: 0L)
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
            if (data.hasExtra(GameMenuActivity.RESULT_NEW_NAME)) {
                // ファイル名の変更：ゲームの見分け（id）が新しい名前になる。
                // 表示名・色・ラベルは、本体プロセス（GameMenuActivity。記録が新しい側）が
                // 結果に付けてきた値を正とする（表示名は RESULT_TITLE、色は RESULT_COLOR_ID を
                // 上の分岐で反映済み。ラベルは RESULT_LABEL_PATH / RESULT_LABEL_VER をここで使う）。
                // このプロセスの SharedPreferences は開いた時点の古い値のままで、
                // フォルダのゲームの一覧はその記録（folderScan）由来のため、ここで新しい名前で
                // 引き直すと見つからず、名前変更が棚へ届かなかった（棚の id が旧名のままだと、
                // 次に個別メニューを開くときも、本体側で旧名が見つからず開けなくなっていた）。
                // 渡されていない分だけ、従来どおりこちらで求め直す（色は見つからなければ今のまま）
                val newName = data.getStringExtra(GameMenuActivity.RESULT_NEW_NAME)
                if (newName != null) {
                    var ng2 = ng.copy(id = newName)
                    if (!data.hasExtra(GameMenuActivity.RESULT_TITLE)) {
                        val store = runCatching { RomStore(applicationContext) }.getOrNull()
                        ng2 = ng2.copy(name = (if (g.fav) "★ " else "") +
                            (store?.displayTitleNoExt(newName) ?: newName.substringBeforeLast('.')))
                    }
                    if (data.hasExtra(GameMenuActivity.RESULT_LABEL_PATH)) {
                        val p = data.getStringExtra(GameMenuActivity.RESULT_LABEL_PATH)
                        ng2 = ng2.copy(labelPath = p?.ifEmpty { null },
                            labelVer = data.getLongExtra(GameMenuActivity.RESULT_LABEL_VER, 0L))
                    } else {
                        val store = runCatching { RomStore(applicationContext) }.getOrNull()
                        val lf = store?.let { labelFor(applicationContext, it, newName) }
                        ng2 = ng2.copy(labelPath = lf?.absolutePath, labelVer = lf?.lastModified() ?: 0L)
                    }
                    if (!data.hasExtra(GameMenuActivity.RESULT_COLOR_ID)) {
                        val store = runCatching { RomStore(applicationContext) }.getOrNull()
                        val e2 = store?.listRoms()?.firstOrNull { it.name == newName }
                        if (store != null && e2 != null) {
                            val col = CartColors.colorWithLabel(applicationContext, store, Library.prefs(this), e2,
                                ng2.labelPath?.let { java.io.File(it) })
                            ng2 = ng2.copy(colorId = col.id, colorArgb = col.front)
                        }
                    }
                    ng = ng2
                    changed = true
                    appliedNewName = newName
                }
            }
            ng
        }
        // ファイル名が変わったゲームが真ん中にいたら、下画面パネルの見分けも新しい名前へ寄せる
        if (appliedNewName != null && focusedRomName == game.id) {
            focusedRomName = appliedNewName
            // ファイル名が変わると実体の場所も変わり、棚の一覧の loc は旧名のまま。
            // 新しい名前で引き直した実体の場所へ寄せる（見つからなければ名前引きへ落とす）
            focusedRomLoc = runCatching {
                panelStore.listRoms().firstOrNull { it.name == appliedNewName }?.let { RomStore.locatorOf(it) }
            }.getOrNull()
        }
        if (changed) {
            games = next
            pushGames()
        }
        // 発火の記録（反映が実際に起きたか・新しい名前が届いたかを、実機のログで確かめられるように）
        runCatching { CrashLog.write(applicationContext, "shelf", "apply update: game=${game.id} changed=$changed new_name=$appliedNewName") }
    }

    // ---- 棚から ----
    /** 棚の真ん中のゲームが変わった（下画面パネルの「選ばれているゲーム」がこれ） */
    override fun onCartFocused(game: CartMenuGame?) {
        focusedRomName = game?.id
        focusedRomLoc = game?.loc
        runOnUiThread { libraryPanel?.refreshContent() }
    }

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
            // 名前（id）だけでなく実体の場所（loc）も渡す。同名の別実体が
            // あるとき、名前だけでは個別メニューの対象が別の実体になるため
            gameMenu.launch(GameMenuActivity.intent(this, game.id, game.loc))
        }
    }

    private var searchDialogOpen = false
    /** 開いている検索ダイアログの入力欄（下画面パネルのキーボードと内容を合わせるため） */
    private var searchInput: android.widget.EditText? = null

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
            searchDraft = searchQuery // 下書きは、いま効いている文字列から始める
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
            searchInput = input
            // ダイアログ側で打った文字も下書きへ寄せ、パネルの表示と合わせる
            // （棚への反映は決定のときだけ。パネル側からの setText は同じ値なので二重に走らない）
            input.addTextChangedListener(object : android.text.TextWatcher {
                override fun afterTextChanged(e: android.text.Editable?) {
                    val t = e?.toString() ?: return
                    if (searchDraft != t) {
                        searchDraft = t
                        libraryPanel?.refreshContent()
                    }
                }
                override fun beforeTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) = Unit
                override fun onTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) = Unit
            })
            libraryPanel?.refreshContent() // パネルを検索ページにする
            PadDialog(this)
                .setTitle(R.string.menu_search)
                .setView(input)
                .setPositiveButton(R.string.menu_search) { _, _ -> applySearch(input.text.toString()) }
                .setNegativeButton(android.R.string.cancel, null)
                .setOnDismissListener {
                    searchDialogOpen = false
                    searchInput = null
                    searchDraft = null // 決めずに閉じた場合は下書きを捨てる（棚の絞り込みは元のまま）
                    libraryPanel?.refreshContent() // パネルを前のページへ戻す
                }
                .show()
        }
    }

    private fun applySearch(text: String) {
        val q = text.trim()
        searchDraft = null // 決めたので下書きは終わり（この後 dismiss でも捨て直しは起きない）
        if (q == searchQuery) return
        searchQuery = q
        pushGames()
    }

    /** 今効いている絞り込み（棚で切り替わるたびに届く）。選んで閉じるときに結果へ付けて返す */
    @Volatile private var currentFilter = "all"

    override fun onFilterChanged(filterId: String) {
        currentFilter = filterId
        runOnUiThread {
            window.decorView.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
            libraryPanel?.refreshContent() // パネルの絞り込みボタンの選択表示を合わせる
        }
    }

    /**
     * 歯車：この画面の上にメニューを出す（前は一覧の画面に戻ってから出していたので、戻るときに 3D の棚を
     * 開き直すまでの変な表示が入っていた）。「設定」はこの画面から直接開くので、閉じるとすぐ棚に戻る。
     * 棚の上で処理できる項目（設定・並び順・プレイ履歴・スクリーンショットと録画の管理・ログ・
     * このアプリについて・ラベル一括・書き出し・戻す・共有・更新確認・スキン・見た目）はその場で処理し、
     * 棚を閉じない。棚の上では処理できない項目（並び変え・お気に入りだけ・コレクションで絞り込む・
     * 重複を探す・隠したゲーム・見つからないゲームの整理・マルチブート受信・起動テスト・ゲームを追加）は、
     * 復元の印（絞り込みと真ん中のゲーム）を付けて結果で返し、一覧の画面で処理する。
     */
    override fun onSettingsRequested() {
        runOnUiThread {
            if (done || settingsMenuOpen) return@runOnUiThread
            settingsMenuOpen = true
            val prefs = Library.prefs(this)
            // 項目の組み立ては GearMenu（ボックス側と共用。ここに複製を持たない）。
            // 番号は GearMenu／一覧側の cart3dSettingsItem と共通（0 設定・1 並び順・2 お気に入り・
            // 3 シンプル・4 追加・5 ボックスアート・7 見た目・8 並び変え・9 終了・26 スキン等）。
            // 棚の上で処理する番号（0・1・7・12・13・15・16・17・18・20・23・24・26）は
            // ここで完結し、残りは finishSettingsItem で復元の印を付けて一覧の画面へ返す。
            // 9 ＝ 一番下の「mGBAを終了」：確認はこの画面で出し、終了そのものは一覧の画面（本体のプロセス）でする。
            // 専門項目は「ラベルをまとめて取ってくる」(18)（「ボックスアートをまとめて取ってくる」は棚では出さない）。
            // 「コレクションで絞り込む」(19) もボックス側と同じく出す。選ぶ画面は一覧の画面側
            // （cart3dSettingsItem の 19）で、棚へ渡す一覧もコレクションで絞る
            // （MainActivity.openCart3d）ので、選んだ絞り込みが棚にも効く
            // お気に入りとコレクションの判定は、保存ファイル（"library"）から
            // 読み直した値で行う。お気に入りの付け外しは本体プロセスの個別
            // メニュー（GameMenuActivity）で行われるため、このプロセスが
            // 保持した "library" の写しは、棚を開いている間の変更に追いつかず、
            // 灰色化・✓ が古いままになっていた（freshGlobalString と同じ理由。
            // ファイルが読めないときだけ、通常の読み取りに倒す）
            val freshLib = FreshPrefs.snapshot(this, "library")
            val onlyFavoritesNow = if (freshLib != null) freshLib["onlyFavorites"] as? Boolean ?: false
                else runCatching { prefs.getBoolean("onlyFavorites", false) }.getOrDefault(false)
            val favoritesEmptyNow = if (freshLib != null) (freshLib["favorites"] as? Set<*>)?.isEmpty() ?: true
                else Library.favorites(prefs).isEmpty()
            val collectionActiveNow = if (freshLib != null) Library.collectionFilterFromRaw(
                freshLib["collectionFilter"] as? String, freshLib["collections"] as? String) != null
                else Library.collectionFilter(prefs) != null
            val items = GearMenu.build(
                this,
                onlyFavorites = onlyFavoritesNow,
                collectionActive = collectionActiveNow,
                includeCollection = true,
                specific = getString(R.string.menu_label_all) to 18,
            )
            // お気に入りが無いときは「お気に入りだけ表示」の行を灰色にして選べなくする。
            // 既にオンのときは、外せるよう有効のままにする。行の位置は並びから探す（決め打ちしない）
            val favIdx = items.indexOfFirst { it.second == 2 }
            val disabled = if (favIdx >= 0 && favoritesEmptyNow && !onlyFavoritesNow) setOf(favIdx) else emptySet()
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
                    else if (code == 26) { SkinMenu.showGlobal(this, { pickShellFileMenu.launch(arrayOf("*/*")) }, { pickShellFolderMenu.launch(null) }) } // スキン：棚を閉じずにその場で出す（設定・更新確認と同じ）
                    else if (code == 9) {
                        // 「mGBAを終了」：確認はこの画面で出す。確定したら番号 9 で一覧の画面へ返し、向こうで終了する
                        // （この画面は別のプロセスなので、ここでプロセスを終えても本体は終わらないため）
                        ExitApp.dialog(this) {
                            done = true
                            setResult(Activity.RESULT_OK, Intent().putExtra(RESULT_ACTION, ACTION_SETTINGS).putExtra(RESULT_ITEM, 9))
                            finish()
                        }.show()
                    }
                    // ここから下は、棚の上で処理する項目（棚を閉じない）
                    else if (code == 1) shelfChooseSort() // 並び順：棚の上で選んで、その場で並べ直す
                    else if (code == 20) startActivity(Intent(this, HistoryActivity::class.java)) // プレイ履歴：専用画面を棚の上に開く
                    else if (code == 24) startActivity(Intent(this, MediaActivity::class.java)) // スクリーンショットと録画の管理：専用画面を棚の上に開く
                    else if (code == 16) LogDialog.showMenu(this) // ログ：Context を取る形で、歯車のある全画面から同じように動く
                    else if (code == 17) shelfShowAbout() // このアプリについて
                    else if (code == 18) shelfFetchLabels() // ラベルをまとめて取ってくる（棚専門）
                    else if (code == 12) shelfBackupExport() // セーブを一括で書き出す
                    else if (code == 13) shelfBackupImport() // バックアップから戻す
                    else if (code == 15) shelfSaveSync() // セーブをパソコンと共有
                    // 残り（並び変え・お気に入りだけ・コレクション・重複・隠したゲーム・見つからない
                    // ゲーム・マルチブート・起動テスト・ゲームを追加）は棚の上では処理できないので、
                    // 復元の印を付けて一覧の画面へ返す
                    else finishSettingsItem(code)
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

    override fun onSaveInstanceState(outState: android.os.Bundle) {
        super.onSaveInstanceState(outState)
        shelfFolderPicker.savePending(outState) // フォルダを選んでいる最中の再生成で、選択が消えないように（一覧側と同じ）
        outState.putBoolean(STATE_SHELF_EXPORT_WITH_STATES, shelfExportWithStates) // 書き出しの選択（ファイル選択の最中の再生成で、選択が化けないように）
    }

    override fun onDestroy() {
        stopSharedStateWatch() // 進み具合の見張り（onCreate で始めた分）
        Updater.removeCheckListener(panelCheckListener) // 更新の確認の聞き手（onCreate で登録した分）
        libraryPanel?.stop() // 画面が終わるときはパネルも閉じる
        libraryPanel = null
        super.onDestroy()
        labelExec.shutdownNow()
        shelfIo.shutdownNow()
        // Godot は 1 つのプロセスで 1 回しか初期化できないので、この画面が破棄されたら
        // 理由を問わず、その場でプロセスを終える（アプリ本体は別のプロセス）。
        // 条件付き（finish のときだけ）や遅延実行（Handler.post）にすると、生き残った
        // プロセスへ次の画面が入って 2 回目の初期化で落下する（v1.0.18 の実機クラッシュ）。
        // configChanges で回転・画面サイズ・UI モード等では破棄されないため、
        // ここに来るのは棚の終了のときだけ
        Process.killProcess(Process.myPid())
    }

    companion object {
        /** 本体プロセスの控えの見張りの間隔（ミリ秒） */
        private const val SHARED_STATE_POLL_MS = 2000L
        /** 個別メニューの変更の控えのファイル名（cacheDir の中。本体プロセスが書き、棚が前面に戻るたびに読み直す） */
        const val PENDING_FILE = "cart3d_pending.json"
        const val EXTRA_GAMES = "games"
        const val EXTRA_TABS = "tabs" // タブの構成（コレクションモードのときはコレクション名の並び。JSON）
        const val EXTRA_START_FILTER = "start_filter" // 開くときの絞り込み（戻ってきたときの復元用）
        const val EXTRA_START_GAME = "start_game"     // 開くときに真ん中に置くゲーム（ROM のファイル名）
        const val EXTRA_START_SEARCH = "start_search" // 開くときの検索文字列（戻ってきたときの復元用）
        const val RESULT_ACTION = "action"
        const val RESULT_ROM = "rom"
        /** RESULT_ROM の実体の場所（RomStore.locatorOf）。名前だけでは同名の別実体を取り違えるため、一覧側の引き直しはこちらを優先する */
        const val RESULT_LOC = "rom_loc"
        const val RESULT_FILTER = "filter" // 選んだときに効いていた絞り込み（一覧の画面が復元に使う）
        const val RESULT_SEARCH = "search" // 選んだときに効いていた検索文字列（一覧の画面が復元に使う）
        const val RESULT_STATE = "state_slot" // ステート写真から起動するときのスロット番号（無ければ -1）
        /** パネルのクイック設定のプラットフォーム出し分け（一覧側 MainActivity の PANEL_GBA_ONLY と同じ集合の複製） */
        private val PANEL_GBA_ONLY = setOf("saveType", "rtcForce", "saveConvert", "hwRumble", "hwTilt", "hwGyro", "hwLight", "gbPlayer", "lightMode",
            "battlechip", "battlechipFlavor", "dolphinHost", "dolphinSearch", "audioHle", "vbaBugCompat", "mirroring", "idleLoop", "flashId",
            "romPad", "gbaPrefetch", "gbaRamInit", "rtcTzFix", "gbaGpioDevice", "romFlashIntel", "saveTiming", "wirelessAdapter")
        /** パネルのクイック設定のプラットフォーム出し分け（一覧側 MainActivity の PANEL_GB_ONLY と同じ集合の複製） */
        private val PANEL_GB_ONLY = setOf("gbModel", "sgbBorders", "gbColors", "gbPalette", "gbMbc", "gbSramMax", "gbRamInit", "noHaltBug", "rtcAlign",
            "barcodeBoy", "turboFile", "turboFileCard", "turboFileProtect", "dmg07", "fullChanger", "printer", "mobileAdapter")
        const val ACTION_PLAY = "play"
        const val ACTION_NET = "net"
        const val ACTION_LINK = "link"
        const val RESULT_PARTNERS = "partners"
        /** RESULT_PARTNERS と同じ並びで、相手の実体の場所（RomStore.locatorOf）を運ぶ */
        const val RESULT_PARTNER_LOCS = "partner_locs"
        const val ACTION_SETTINGS = "settings"
        const val RESULT_ITEM = "item"
        const val ACTION_BACK = "back"
        /** 下画面パネルの「いますぐ同期」の委譲（一覧側が本体のプロセスで走らせる） */
        const val ACTION_SYNC_NOW = "syncnow"
        const val RESULT_BACKEND = "backend"
        /** 下画面パネルの「今すぐ確かめる」の委譲（一覧側が Updater.checkNow を呼ぶ） */
        const val ACTION_UPDATE_CHECK = "updatecheck"
        /** 下画面パネルの「隠したゲームを戻す」の委譲（一覧側が Library の記録を外す） */
        const val ACTION_UNHIDE = "unhide"
        const val RESULT_ROM_NAME = "romname"
        /** 下画面パネルの「並び替える」の委譲（一覧側が ReorderActivity を開く） */
        const val ACTION_REORDER = "reorder"
        const val RESULT_COLLECTION = "collection"
        const val RESULT_FAVORITES = "favorites"

        /**
         * ラベル：本物のラベルだけ（無ければ null で、名前のラベル）。v1.11.6
         * 前はボックスアート・前回遊んだ画面も貼っていて、一度遊ぶとラベルの代わりに前回の画面が出ていた。
         * ボックスアートはシンプルなメニューで使う
         * 自分で選んだラベルがあれば、自動で取ってきたものより先に使う。
         * 個別設定で選んだ自前置き場のラベル（カスタム等）もここだけが使う（ライブラリの行は読まない）。
         * 自分で選んだラベルと置き場のラベルの両方があるときは、新しいほうを使う
         * 置き場のラベルは、選択の記録も残っているときだけ使う（取得側の
         * RepoArt.hasChoiceLabel と同じ条件）。記録は端末側にあって再インストール等で
         * 消える一方、ファイルは共有の置き場所に残るため、記録の無いファイルだけが
         * 残った状態では、実際には選ばれていないラベルが表示にも残り続けていた
         * 「自分で選んだラベル」のうち、候補が1つだけで確認なしに付いた自動保存分
         * （出所の記録が "auto"）は、選んだラベルとして扱わない（RepoArt.isAutoPickedLabel）
         */
        fun labelFor(context: Context, store: RomStore, name: String): File? {
            val user = BoxArt.labelUserFile(store, name).takeIf { it.exists() && !RepoArt.isAutoPickedLabel(context, store, name) }
            val repo = RepoArt.choiceLabelFile(store, name).takeIf { RepoArt.hasChoiceLabel(context, store, name) }
            val picked = when {
                user != null && repo != null -> if (user.lastModified() >= repo.lastModified()) user else repo
                else -> user ?: repo
            }
            return picked ?: BoxArt.labelFile(store, name).takeIf { it.exists() }
        }

        /** この端末で Godot の画面を使えるか（Godot は arm64-v8a だけ入れている） */
        fun supported(): Boolean = Build.SUPPORTED_ABIS.firstOrNull() == "arm64-v8a"

        /** 一覧を JSON のファイルにして、画面を開く Intent を作る。
         * startFilter / startGame を渡すと、その絞り込みで、そのゲームを真ん中にして開く（戻ってきたときの復元用）。
         * startSearch を渡すと、その検索文字列で絞って開く（同じく復元用） */
        fun intent(context: Context, store: RomStore, lib: android.content.SharedPreferences, roms: List<RomStore.RomEntry>,
                   startFilter: String? = null, startGame: String? = null, startSearch: String? = null): Intent {
            val arr = JSONArray()
            // お気に入りとコレクションの所属は、ゲームごとに読み直さない（前は favorites を
            // 1 件につき 2 回、collectionsOf を 1 回呼んでいて、collectionsOf はそのたびに
            // コレクション一覧の JSON を読み直していたため、件数が多いと棚を開く前に
            // 何千回も同じ読み直しが走っていた）。先に 1 回だけ読んで表にし、1 件ごとの
            // 所属は表から引く。出てくる JSON は従来と全く同じ（所属の集合の作り方も
            // collectionsOf と同じ順で HashSet に入れる）
            val favs = Library.favorites(lib)
            val colList = Library.collections(lib)
            val colMembers = colList.map { it.id to Library.collectionMembers(lib, it.id) }
            for (e in roms) {
                val platform = when (Library.platformOf(store, e)) { 0 -> "GBA"; 1 -> "GBC"; else -> "GB" }
                val label = labelFor(context, store, e.name)
                val color = CartColors.colorWithLabel(context, store, lib, e, label)
                val colIds = HashSet<String>()
                for ((cid, members) in colMembers) if (e.name in members) colIds += cid
                arr.put(JSONObject()
                    .put("name", (if (e.name in favs) "★ " else "") + store.displayTitleNoExt(e.name)) // お気に入りは ★。名前は表示名（無ければファイル名）
                    .put("platform", platform)
                    .put("color_id", color.id)
                    // 専用メッシュの無い色 (ピンク等) を Godot 側が標準の殻に色掛けして出すための色そのもの
                    .put("color_argb", color.front)
                    .put("label_path", label?.absolutePath ?: "")
                    .put("label_ver", label?.lastModified() ?: 0)
                    .put("fav", e.name in favs)
                    // コレクションモードの棚の絞り込み用（入っているコレクションの絞り込み id の並び）
                    .put("cols", JSONArray(colIds.map { "col:$it" }))
                    // 実体を特定する場所（同名の別実体と区別するため。長押しで
                    // 個別メニューへ渡すときの引き直しに使う。棚の表示には使わない）
                    .put("loc", RomStore.locatorOf(e))
                    .put("id", e.name))
            }
            // 原子的な書き込み（前は直接上書きで、書き込みの途中でプロセスが
            // 落ちると壊れた JSON が残った）。一時ファイルへ書き切ってから
            // 置き換え、置き換える前の正常な分は予備（.bak）として残す。
            // 読み取り側は本体が読めないときに予備へ切り替える
            val f = File(context.cacheDir, "cart3d_games.json")
            val tmp = File(context.cacheDir, "cart3d_games.json.tmp")
            tmp.writeText(arr.toString())
            if (f.exists()) f.renameTo(File(context.cacheDir, "cart3d_games.json.bak"))
            if (!tmp.renameTo(f)) { tmp.copyTo(f, overwrite = true); tmp.delete() }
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
            if (startSearch != null) intent.putExtra(EXTRA_START_SEARCH, startSearch)
            return intent
        }
    }
}
