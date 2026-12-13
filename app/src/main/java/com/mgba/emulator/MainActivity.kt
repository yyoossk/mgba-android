package com.mgba.emulator

import android.view.KeyEvent
import android.content.Intent
import android.text.InputType
import android.view.Gravity
import android.widget.EditText
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.PixelFormat
import android.graphics.RectF
import android.graphics.drawable.Drawable
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.view.LayoutInflater
import android.view.Menu
import android.view.MenuItem
import android.view.View
import android.view.ViewGroup
import android.view.ViewTreeObserver
import android.widget.ImageView
import android.widget.TextView
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.google.android.material.floatingactionbutton.ExtendedFloatingActionButton
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.Executors

/** ROM の一覧画面 */
class MainActivity : AppCompatActivity() {
    /** コントローラーの ◯・✕ を、設定に合わせて決定・キャンセルにする */
    override fun dispatchKeyEvent(event: KeyEvent): Boolean {
        // v1.11.12：シンプルなメニューでも L1・R1・L2・R2 で「すべて・ゲームボーイ・ゲームボーイカラー・ゲームボーイアドバンス」を切り替える
        val c = event.keyCode
        // 循環の配達の世代：十字キーを押すたびに進める。配達待ちは、世代が変わって
        // いたら（利用者が新たに十字キーを押したら）何もしない（それ以外の理由では捨てない）
        if (event.action == KeyEvent.ACTION_DOWN &&
            (c == KeyEvent.KEYCODE_DPAD_UP || c == KeyEvent.KEYCODE_DPAD_DOWN ||
             c == KeyEvent.KEYCODE_DPAD_LEFT || c == KeyEvent.KEYCODE_DPAD_RIGHT)) wrapKeyGen++
        val prev = c == KeyEvent.KEYCODE_BUTTON_L1 || c == KeyEvent.KEYCODE_BUTTON_L2
        val next = c == KeyEvent.KEYCODE_BUTTON_R1 || c == KeyEvent.KEYCODE_BUTTON_R2
        if ((prev || next) && !cartMode() && !boxMode()) {
            if (event.action == KeyEvent.ACTION_DOWN && event.repeatCount == 0) {
                val k = LIST_TABS.indexOf(listTab).coerceAtLeast(0)
                listTab = LIST_TABS[(k + if (next) 1 else LIST_TABS.size - 1) % LIST_TABS.size]
                refresh() // 切り替えるたびの表示（ポップアップ）は出さない（v1.13.1）
                updatePlatformTabs()
            }
            return true
        }
        // シンプルなメニューの上下は端で止めずに循環する（一番上で上 ＝ 一番下、一番下で下 ＝ 一番上）。
        // 端でないとき・一覧にフォーカスが無いときは、今まで通り通常のフォーカス移動に任せる
        if (!cartMode() && !boxMode() && event.action == KeyEvent.ACTION_DOWN &&
            (c == KeyEvent.KEYCODE_DPAD_UP || c == KeyEvent.KEYCODE_DPAD_DOWN)) {
            if (wrapListFocus(c == KeyEvent.KEYCODE_DPAD_UP)) return true
        }
        // v1.16.2：コントローラーの Y → 設定を開く。B（戻る）ではアプリを閉じない（ダイアログが出ていないとき）
        if (MenuKeys.fromPad(event) && !isFinishing) {
            val padCode = runCatching { MenuKeys.menuPadKey(this, event) }.getOrDefault(c)
            if (padCode == KeyEvent.KEYCODE_BUTTON_Y && PadCalibrate.which(this, event) == 0 || PadCalibrate.which(this, event) == 4) {
                if (event.action == KeyEvent.ACTION_DOWN && event.repeatCount == 0) openGlobalSettings()
                return true
            }
            // v1.16.8：ボックスアート・3D のメニューと同じボタン：X → ゲームのメニュー、START → メニュー（右上の「︙」）
            if (!boxMode() && !cartMode()) {
                // 複数選択の間は、X → その行の選択の切り替え、START → まとめて行う操作の一覧
                // （上の帯の操作はコントローラーでは届きにくいので、同じ操作をダイアログでも出す）
                if (selecting) {
                    val sx = padCode == KeyEvent.KEYCODE_BUTTON_X && PadCalibrate.which(this, event) == 0 || PadCalibrate.which(this, event) == 3
                    if (sx || padCode == KeyEvent.KEYCODE_BUTTON_START) {
                        if (event.action == KeyEvent.ACTION_DOWN && event.repeatCount == 0) {
                            if (sx) focusedRom()?.let { toggleRowSelection(it) } else showMultiActions()
                        }
                        return true
                    }
                }
                val x = padCode == KeyEvent.KEYCODE_BUTTON_X && PadCalibrate.which(this, event) == 0 || PadCalibrate.which(this, event) == 3
                if (x || padCode == KeyEvent.KEYCODE_BUTTON_START) {
                    if (event.action == KeyEvent.ACTION_DOWN && event.repeatCount == 0) {
                        if (x) focusedRom()?.let { showRomMenu(it, SettingsActivity.ORIGIN_LIST) } else openOptionsMenu()
                    }
                    return true
                }
            }
            val t = MenuKeys.translated(this, event)
            if (t.keyCode == KeyEvent.KEYCODE_BACK) return true
            return super.dispatchKeyEvent(t)
        }
        val t = MenuKeys.translated(this, event)
        // v1.16.11：コントローラーから来た「戻る」は、いつ届いてもこの画面の「戻る」にしない。
        // v1.16.10 の印（閉じた直後 1.5 秒）だけでは、ゲームのメニューを B で閉じてから
        // 少し置いて B を押し直したとき（や、長押しの繰り返しが印より長く続いたとき）に
        // 素通りしてアプリごと終わっていた。閉じてよいのは端末自身の「戻る」だけにする
        if ((t.keyCode == KeyEvent.KEYCODE_BACK || event.keyCode == KeyEvent.KEYCODE_ESCAPE) &&
            !MenuKeys.isSystemBack(event)) return true
        // v1.16.10：設定（別の画面）や、重ねて出した設定・ゲームのメニューを B で閉じた直後は、
        // その B の残り（離す・繰り返し）をこの画面の「戻る」にしない（下の noteChildClosed の印で見分ける）
        if ((t.keyCode == KeyEvent.KEYCODE_BACK || event.keyCode == KeyEvent.KEYCODE_ESCAPE) &&
            android.os.SystemClock.uptimeMillis() - lastChildClosedAt < 1500) return true
        return super.dispatchKeyEvent(t)
    }

    /** 前回 setupPlatformTabs で作ったタブの並び（同じなら作り直さない） */
    private var builtPlatformTabs: List<Int>? = null

    /** 上の帯の真ん中の絞り込み（タップで選ぶ。選んでいるものは太字・下線）。
     * 表記は略称ではなく正式名称（すべて／お気に入り／ゲームボーイ／ゲームボーイカラー／ゲームボーイアドバンス）。
     * 「お気に入り」は、お気に入りが 1 件以上あるときだけ「すべて」の次に出る */
    private fun setupPlatformTabs() {
        val row = findViewById<android.widget.LinearLayout>(R.id.platformTabs) ?: return
        val tabs = LIST_TABS
        // 並びが前回と同じなら部品はそのまま（検索のたびに refresh 経由で呼ばれ、
        // そのたびに全部作り直していた）。選択の見た目だけ合わせ直す
        if (builtPlatformTabs == tabs && row.childCount == tabs.size) { updatePlatformTabs(); return }
        builtPlatformTabs = tabs
        row.removeAllViews()
        val pad = (10 * resources.displayMetrics.density).toInt()
        for (t in tabs) {
            val label = when (t) { FAV_TAB -> R.string.boxmenu_tab_fav; 2 -> R.string.boxmenu_tab_gb; 1 -> R.string.boxmenu_tab_gbc; 0 -> R.string.boxmenu_tab_gba; else -> R.string.boxmenu_tab_all }
            row.addView(TextView(this).apply {
                setText(label)
                tag = t
                textSize = 15f
                gravity = android.view.Gravity.CENTER
                setPadding(pad, 0, pad, 0)
                isClickable = true
                isFocusable = false // コントローラーの上下左右は一覧のほうに使う（切り替えは L・R ボタン）
                setOnClickListener {
                    if (listTab != t) {
                        listTab = t
                        refresh()
                        updatePlatformTabs()
                    }
                }
            }, android.widget.LinearLayout.LayoutParams(android.view.ViewGroup.LayoutParams.WRAP_CONTENT, android.view.ViewGroup.LayoutParams.MATCH_PARENT))
        }
        updatePlatformTabs()
    }

    private fun updatePlatformTabs() {
        val row = findViewById<android.widget.LinearLayout>(R.id.platformTabs) ?: return
        for (i in 0 until row.childCount) {
            val v = row.getChildAt(i) as? TextView ?: continue
            val on = v.tag == listTab
            v.setTypeface(null, if (on) android.graphics.Typeface.BOLD else android.graphics.Typeface.NORMAL)
            v.paintFlags = if (on) v.paintFlags or android.graphics.Paint.UNDERLINE_TEXT_FLAG else v.paintFlags and android.graphics.Paint.UNDERLINE_TEXT_FLAG.inv()
            v.alpha = if (on) 1f else 0.6f
        }
    }

    /** シンプルなメニューで今選んでいる（フォーカスのある）ゲーム */
    private fun focusedRom(): RomStore.RomEntry? {
        val list = findViewById<RecyclerView>(R.id.list) ?: return null
        val v = list.focusedChild ?: return null
        val pos = list.getChildAdapterPosition(v)
        return if (pos >= 0) adapter.itemAt(pos) else null
    }

    /**
     * シンプルなメニューの上下の循環：フォーカスが先頭の行で「上」なら末尾の行へ、
     * 末尾の行で「下」なら先頭の行へフォーカスを移す。循環が起きたら true
     * （キーを消費する）。それ以外（端でない・一覧にフォーカスが無い・項目が 1 つ以下）は
     * false で、通常のフォーカス移動に任せる。押し続け（繰り返し）でも、先頭・末尾に
     * 着くたびに循環するので、そのまま回り続ける
     */
    private fun wrapListFocus(up: Boolean): Boolean {
        if (!::adapter.isInitialized) return false
        val list = findViewById<RecyclerView>(R.id.list) ?: return false
        val count = adapter.itemCount
        if (count <= 1) return false
        val focused = list.focusedChild ?: return false
        val pos = list.getChildAdapterPosition(focused)
        if (pos < 0) return false
        val dest = when {
            up && pos == 0 -> count - 1
            !up && pos == count - 1 -> 0
            else -> return false
        }
        list.scrollToPosition(dest)
        focusWrappedRow(list, dest)
        return true
    }

    /** 十字キーの入力があるたびに進む世代（循環の配達は、この値が変わっていたら捨てる） */
    private var wrapKeyGen = 0
    /** 循環の配達を見張る時間（ミリ秒）。画像の差し替え（artFlush は約 0.8 秒後）で
     * フォーカスを奪われても移し直せるよう、余裕を持たせる */
    private val WRAP_FOCUS_WATCH_MS = 1500L

    /**
     * 循環先の行へフォーカスを移す。配達は「レイアウトの完了」で駆動する：
     * scrollToPosition のあと、一覧のレイアウトが終わるたびに確かめ、循環先の
     * 行にフォーカスが無ければ移す。移動先が画面の外（長い一覧の反対側）でも、
     * 行が作られるレイアウトの完了で初めて行が現れるので、その時点で移せる。
     *
     * 前の形（1 フレームごとに今のフォーカス位置を読み、移動元でも循環先でも
     * ない位置が読めたら「利用者が別の行へ動かした」とみなして配達を捨てる）は、
     * 件数が少ないときに壊れた。全行が画面内に収まると、スクロールのレイアウトの
     * 途中で行の付け外し・作り直しが起き、過渡的な位置（移動元でも循環先でもない
     * 行番号）が読めてしまい、配達が始まる前に捨てられていた（件数が多いときは
     * 移動元の行が画面外へ外れて「なし」が読めるため、捨てられずに済んでいた）。
     * 位置を読んで捨てる判定は全てやめ、捨てるのは「利用者が新たに十字キーを
     * 押したとき」（世代が進んだとき）だけにした。過渡的な位置が読めても、
     * 循環先でなければ移し直すだけなので害はない。
     *
     * 移した後も、期限（WRAP_FOCUS_WATCH_MS）まではレイアウトのたびに見張り、
     * 画像の差し替え（artFlush は約 0.8 秒後に行を作り直す）などで循環先から
     * 奪われていたら移し直す。前の「3 フレーム見張る」形では、その後の
     * レイアウトで奪われると直らなかった
     */
    private fun focusWrappedRow(list: RecyclerView, dest: Int) {
        val gen = wrapKeyGen
        val deadline = android.os.SystemClock.uptimeMillis() + WRAP_FOCUS_WATCH_MS
        val listener = object : ViewTreeObserver.OnGlobalLayoutListener {
            override fun onGlobalLayout() {
                if (gen != wrapKeyGen || android.os.SystemClock.uptimeMillis() > deadline) {
                    list.viewTreeObserver.removeOnGlobalLayoutListener(this)
                    return
                }
                val nowPos = list.focusedChild?.let { list.getChildAdapterPosition(it) } ?: -1
                if (nowPos == dest) return // 届いている（期限までは見張りを続ける）
                val v = list.findViewHolderForAdapterPosition(dest)?.itemView
                    ?: list.layoutManager?.findViewByPosition(dest)
                v?.requestFocus()
            }
        }
        list.viewTreeObserver.addOnGlobalLayoutListener(listener)
        // レイアウトがもう起きなくても、期限が来たら見張りを外す
        list.postDelayed({ list.viewTreeObserver.removeOnGlobalLayoutListener(listener) }, WRAP_FOCUS_WATCH_MS)
    }

    /** シンプルなメニューの絞り込み（-1 = すべて、3 = お気に入り、2 = GB、1 = GBC、0 = GBA） */
    private var listTab = -1
    /** 絞り込みの保存キー（refresh のたびに今の値を書き、画面が作り直されたときに読み戻す） */
    private val KEY_LIST_TAB = "listTab"
    /** 作り直されて戻ってきたとき、最初の refresh で起動したゲームの行まで戻す印 */
    private var pendingListScrollRestore = false
    /** お気に入りの絞り込み（Library.platformOf では使わない値） */
    private val FAV_TAB = 3
    /** 絞り込みの並び。お気に入りが 1 件以上あるときだけ「お気に入り」が「すべて」の次に入る */
    private val LIST_TABS: List<Int>
        get() = if (Library.favorites(lib).isEmpty()) listOf(-1, 2, 1, 0) else listOf(-1, FAV_TAB, 2, 1, 0)


    private lateinit var store: RomStore
    /** バッテリー残量の表示（全てのメニューで共用。一覧ではツールバー、ボックス表示では右下に置く） */
    private var batteryView: BatteryView? = null
    private lateinit var adapter: RomAdapter
    private lateinit var empty: TextView
    private val io = Executors.newSingleThreadExecutor()

    /** ボックスアートを自分で選んだ画像にする */
    private var pendingBoxArt: RomStore.RomEntry? = null
    private val pickBoxArt = registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        val entry = pendingBoxArt
        pendingBoxArt = null
        if (uri == null || entry == null) return@registerForActivityResult
        io.execute {
            val ok = BoxArt.setFromImage(applicationContext, store, entry.name, uri)
            runOnUiThread {
                Toast.makeText(this, if (ok) R.string.boxart_set else R.string.border_no_image, Toast.LENGTH_SHORT).show()
                if (ok) { adapter.notifyDataSetChanged(); boxMenu.refreshArt() }
            }
        }
    }

    private val pickRoms = registerForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { uris ->
        if (uris.isNotEmpty()) importRoms(uris)
    }
    private var query = ""
    private val lib by lazy { Library.prefs(this) }

    /**
     * 複数選択モード（シンプルな一覧だけ）。選択は ROM 名の集合で持つ
     * （お気に入り・コレクションと同じ鍵の付け方）。
     * 一覧の中身が変わる操作（refresh）では必ず終わるので、別の並びの一覧に対して
     * 残った選択が効くことはない
     */
    private var selecting = false
    private val selection = LinkedHashSet<String>()
    private var multiActionMode: androidx.appcompat.view.ActionMode? = null
    private var exportWithStates = true
    private val exportBackup = registerForActivityResult(ActivityResultContracts.CreateDocument("application/zip")) { uri ->
        if (uri != null) io.execute {
            val n = runCatching { SaveBackup.export(this, uri, exportWithStates) }.getOrDefault(-1)
            runOnUiThread { Toast.makeText(this, if (n >= 0) getString(R.string.backup_exported, n) else getString(R.string.backup_failed), Toast.LENGTH_LONG).show() }
        }
    }
    /** フォルダを選ぶ（Android の画面か、許可をもらってどのフォルダでも） */
    private val folderPicker = FolderPicker(this) { this }

    /** ゲームのフォルダをそのまま使う（中のゲームをコピーせずに読み込む。中身が変わったら開くたびに読み直す） */
    private fun useRomFolder(uri: Uri) {
        store.setRomFolder(uri)
        io.execute {
            val n = store.scanRomFolder()
            runOnUiThread {
                Toast.makeText(this, getString(R.string.folder_scanned, n), Toast.LENGTH_LONG).show()
                refresh()
            }
        }
    }

    /** フォルダの中のゲームを全部このアプリに取り込む（コピーする） */
    private fun importRomFolder(uri: Uri) {
        Toast.makeText(this, R.string.importing, Toast.LENGTH_SHORT).show()
        io.execute {
            val list = ArrayList<Uri>()
            Folders.walk(applicationContext, uri, 4) { e ->
                val ext = e.name.substringAfterLast('.', "").lowercase()
                if (RomStore.isRomName(e.name) || ext in setOf("zip", "7z", "gz")) list += e.uri
            }
            runOnUiThread {
                if (list.isEmpty()) Toast.makeText(this, getString(R.string.folder_scanned, 0), Toast.LENGTH_LONG).show()
                else importRoms(list)
            }
        }
    }

    private val importBackup = registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) io.execute {
            val n = runCatching { SaveBackup.import(this, uri) }.getOrDefault(-1)
            runOnUiThread {
                Toast.makeText(this, if (n >= 0) getString(R.string.backup_imported, n) else getString(R.string.backup_failed), Toast.LENGTH_LONG).show()
                refresh()
            }
        }
    }

    /**
     * 右上のメニューボタンの印（ボックス／カートリッジの歯車と同じ見た目）。
     * BoxMenuView.drawGear と同じ描き方：半透明の暗い紫（argb 31,42,36,64）の円の中に、
     * 歯車（R.drawable.box_menu_gear）を内側 12/60 あけて描く。
     * 大きさは円が 28dp、歯車の字形はその 36/60 で約 16.8dp。左の「探す」や真ん中の
     * 絞り込みの文字（15〜16sp）と同じくらいの大きさにしてある。
     * 歯車は円と別の paint で不透明に描く（円と同じ paint だと alpha 31 が歯車にも効いて、
     * 約 12% の濃さになり、ボックス／カートリッジの歯車と色が違って見えた）
     */
    private fun gearOverflowIcon(): Drawable {
        val size = (28 * resources.displayMetrics.density + 0.5f).toInt()
        val gearBmp = BitmapFactory.decodeResource(resources, R.drawable.box_menu_gear)
        return object : Drawable() {
            private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply { isFilterBitmap = true }
            private val gearPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { isFilterBitmap = true; color = Color.WHITE; alpha = 255 }
            override fun getIntrinsicWidth() = size
            override fun getIntrinsicHeight() = size
            override fun draw(canvas: Canvas) {
                paint.color = Color.argb(31, 42, 36, 64)
                canvas.drawOval(bounds.left.toFloat(), bounds.top.toFloat(), bounds.right.toFloat(), bounds.bottom.toFloat(), paint)
                if (gearBmp != null) {
                    val padX = bounds.width() * 12f / 60f
                    val padY = bounds.height() * 12f / 60f
                    canvas.drawBitmap(gearBmp, null, RectF(bounds.left + padX, bounds.top + padY, bounds.right - padX, bounds.bottom - padY), gearPaint)
                }
            }
            override fun setAlpha(alpha: Int) { paint.alpha = alpha }
            override fun setColorFilter(filter: android.graphics.ColorFilter?) { paint.colorFilter = filter }
            override fun getOpacity() = PixelFormat.TRANSLUCENT
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        OledBlack.apply(this) // 有機EL の本当の黒（夜の面だけ・setContentView より前）
        setContentView(R.layout.activity_main)
        setSupportActionBar(findViewById(R.id.toolbar))
        // 右上のメニューボタンは、ボックス／カートリッジの歯車と同じ見た目にする（システム既定の ︙ は使わない）
        findViewById<com.google.android.material.appbar.MaterialToolbar>(R.id.toolbar).overflowIcon = gearOverflowIcon()
        batteryView = BatteryIndicator.create(this, gated = false) // バッテリー残量（置き場所は applyViewMode の placeBattery）
        supportActionBar?.setDisplayShowTitleEnabled(false) // 真ん中に機種の絞り込みを出す（v1.14.0）
        setupPlatformTabs()
        // 画面が作り直されたときだけ、保存してある絞り込みと位置を戻す（遊んでいる間に
        // 向きの変化などで MainActivity が作り直されると、listTab はメモリだけの値なので
        // 「すべて」に戻っていた）。普通に起動したとき（savedInstanceState == null）は
        // 従来どおり「すべて」から始める
        if (savedInstanceState != null) {
            val savedTab = lib.getInt(KEY_LIST_TAB, -1)
            listTab = if (savedTab in LIST_TABS) savedTab else -1
            pendingListScrollRestore = true
        }
        io.execute { CrashLog.collectExitReasons(applicationContext) } // 前回 mGBA などの中で落ちていたら、その記録を書く
        // 3D カートリッジメニューを使えない端末：最初に起動したときだけ、理由を知らせる
        if (!CartMenuActivity.supported() && !lib.getBoolean("cart3dUnsupportedShown", false)) {
            lib.edit().putBoolean("cart3dUnsupportedShown", true).apply()
            PadDialog(this)
                .setTitle(R.string.cart3d_unsupported_title)
                .setMessage(getString(R.string.cart3d_unsupported_msg, android.os.Build.SUPPORTED_ABIS.firstOrNull() ?: "?"))
                .setPositiveButton(android.R.string.ok, null)
                .show()
        }
        SystemBars.hide(this)
        store = RomStore(this)
        // 新しく入ったゲームの印：このプロセスで最初のライブラリ開始として、前回の開始と比べて新しいゲームを取り置く
        // （プロセスが生きている間は1回だけ。MainActivity の作り直しでは回らない）
        Library.beginSession(lib, store.listRoms().mapTo(HashSet()) { it.name })
        // Google ドライブ同期（自動）：起動時に、新しいほうへそろえる（裏で。サインインしていない・自動が切なら何もしない）
        CloudSync.requestSync(applicationContext)
        // フォルダ選択の受け口（キー方式）：選んでいる間に画面が作り直されても、選んだフォルダが届くように
        folderPicker.restorePending(savedInstanceState)
        folderPicker.on("importFolder", onPicked = { uri, _ -> importRomFolder(uri) })
        folderPicker.on("useFolder", onPicked = { uri, _ -> useRomFolder(uri) })
        folderPicker.on("syncFolder", onPicked = { uri, _ ->
            SaveSync.setFolder(this, uri)
            Toast.makeText(this, R.string.save_sync_set, Toast.LENGTH_SHORT).show()
        })
        folderPicker.on("otherSavesLaunch",
            onPicked = { uri, arg ->
                val entry = arg?.let { n -> store.listRoms().firstOrNull { it.name == n } }
                if (entry != null) OtherSaves.chooseMode(this, uri) {
                    io.execute {
                        if (OtherSaves.folder(applicationContext) != null) OtherSaves.scan(applicationContext)
                        runOnUiThread { launchNow(entry) }
                    }
                }
            },
            onCancel = { arg ->
                arg?.let { n -> store.listRoms().firstOrNull { it.name == n } }?.let { launchNow(it) }
            })
        runCatching { CompatTable.updateIfOld(this, GameConfig.globalPrefs(this)) } // 互換性の表を週に 1 回新しくする
        runCatching { Updater.checkIfDue(this) } // アプリの新しい版（6 時間に 1 回まで）

        empty = findViewById(R.id.empty)
        val list = findViewById<RecyclerView>(R.id.list)
        list.layoutManager = LinearLayoutManager(this)
        adapter = RomAdapter()
        list.adapter = adapter
        // 並べ替えは設定の「並び変え」画面だけにし、一覧の長押しは個別設定を開く（RomAdapter 側）
        // カートリッジ表示（3D のカートリッジから選ぶ）
        boxMenu = findViewById(R.id.box_menu)
        boxMenu.store = store
        boxMenu.lib = lib
        boxMenu.onLaunch = { launch(it) }
        boxMenu.onMenu = { showRomMenu(it, SettingsActivity.ORIGIN_BOX) }
        boxMenu.onSettings = { showBoxMenuGear() }
        // ボックス表示のバッテリーは歯車の左隣（棚の大きさ・帯の状態で位置が動くので、棚の寸法と窓の余白が変わるたびに合わせ直す）
        boxMenu.addOnLayoutChangeListener { _, _, _, _, _, _, _, _, _ -> if (boxMode()) placeBattery(true) }
        androidx.core.view.ViewCompat.setOnApplyWindowInsetsListener(boxMenu) { _, insets ->
            if (boxMode()) placeBattery(true)
            insets
        }
        applyViewMode()

        // 「追加」：ファイルを選ぶか、フォルダを指定する（フォルダの中のゲームを全部、自動で読み込む）
        findViewById<ExtendedFloatingActionButton>(R.id.add).setOnClickListener {
            PadDialog(this)
                .setTitle(R.string.add_title)
                .setItems(arrayOf(getString(R.string.add_files), getString(R.string.add_folder_import), getString(R.string.add_folder))) { _, which ->
                    when (which) {
                        0 -> pickRoms.launch(arrayOf("*/*"))
                        1 -> folderPicker.pickKey("importFolder")
                        else -> folderPicker.pickKey("useFolder")
                    }
                }
                .show()
        }

        // ファイルマネージャーなどから「開く」で渡されたとき
        handleViewIntent(intent)
        window.decorView.post { startupChecks() }
    }

    /*
     * v1.14.1：アプリを起動した直後に、要る権限をまとめて聞く（前はゲームを始めてから出ていた）。
     * 終わってから 3D のメニューを開く。
     */
    private var startupPending = true
    private val startupPerms = registerForActivityResult(androidx.activity.result.contract.ActivityResultContracts.RequestMultiplePermissions()) { startupDone() }

    private fun startupChecks() {
        if (isFinishing) return
        DisplayHz.measure(applicationContext) // 画面の本当の速さを裏で測る（v1.14.4）
        val g = GameConfig.globalPrefs(this)
        val need = mutableListOf<String>()
        // Bluetooth のコントローラー・イヤホンの遅れを減らす（つないだ機器の名前を見るのに要る）
        if (Build.VERSION.SDK_INT >= 31 && g.getBoolean("btLowLatency", true) && !g.getBoolean("btLatencyAsked", false) &&
            checkSelfPermission(android.Manifest.permission.BLUETOOTH_CONNECT) != android.content.pm.PackageManager.PERMISSION_GRANTED &&
            (PadChecker.hasExternalPad() || PadCalibrate.hasAynPad())) {
            g.edit().putBoolean("btLatencyAsked", true).apply()
            need += android.Manifest.permission.BLUETOOTH_CONNECT
        }
        // 画面を消しても動かし続ける設定のときの通知
        if (Build.VERSION.SDK_INT >= 33 && g.getBoolean("bgPlay", false) && !g.getBoolean("notifAsked", false) &&
            checkSelfPermission(android.Manifest.permission.POST_NOTIFICATIONS) != android.content.pm.PackageManager.PERMISSION_GRANTED) {
            g.edit().putBoolean("notifAsked", true).apply()
            need += android.Manifest.permission.POST_NOTIFICATIONS
        }
        if (need.isNotEmpty()) runCatching { startupPerms.launch(need.toTypedArray()) }.onFailure { startupDone() }
        else startupDone()
    }

    private fun startupDone() {
        if (!startupPending) return
        startupPending = false
        if (cart3dMode()) applyViewMode()
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        handleViewIntent(intent)
    }

    private fun handleViewIntent(intent: Intent?) {
        if (intent?.action == GameShortcuts.ACTION_PLAY) {
            // ホーム画面のショートカットから
            val name = intent.getStringExtra(GameShortcuts.EXTRA_ROM_NAME) ?: return
            setIntent(Intent())
            io.execute {
                if (store.romFolder() != null) store.scanRomFolder()
                val entry = store.listRoms().firstOrNull { it.name == name }
                runOnUiThread {
                    if (entry == null) Toast.makeText(this, getString(R.string.shortcut_missing, store.displayTitle(name)), Toast.LENGTH_LONG).show() else launch(entry)
                }
            }
            return
        }
        if (intent?.action == Intent.ACTION_VIEW) {
            intent.data?.let { importRoms(listOf(it), launchAfter = true) }
        }
    }

    override fun onResume() {
        super.onResume()
        // 共通の設定（別の画面）から戻ってきたら印を付ける（閉じるときの B の残りを、この画面の「戻る」にしないため）
        if (globalSettingsOpen) { globalSettingsOpen = false; noteChildClosed() }
        if (gameSettingsOpen) { gameSettingsOpen = false; noteChildClosed() }
        // 設定で一覧の表示（シンプル・3D）を変えたら合わせる
        val style = GameConfig.globalPrefs(this).getString("libraryStyle", "list")
        if (lastStyle != null && style != lastStyle) applyViewMode()
        lastStyle = style
        refresh()
        // ほかのエミュレーターのセーブのフォルダも、裏で調べ直す
        if (OtherSaves.folder(this) != null) io.execute { OtherSaves.scan(applicationContext) }
        // ROM フォルダを選んでいれば、裏で調べ直す
        if (store.romFolder() != null) {
            io.execute {
                store.scanRomFolder()
                runOnUiThread { refresh() }
            }
        }
    }

    override fun onSaveInstanceState(outState: android.os.Bundle) {
        super.onSaveInstanceState(outState)
        folderPicker.savePending(outState) // フォルダを選んでいる最中の再生成で、選択が消えないように
    }

    /** 端末の「戻る」：複数選択の間は、アプリを終わらずに選択を終わる（選択中でないときは従来どおり） */
    override fun onBackPressed() {
        if (selecting) { exitSelectionMode(); return }
        super.onBackPressed()
    }

    override fun onCreateOptionsMenu(menu: Menu): Boolean {
        menuInflater.inflate(R.menu.main, menu)
        (menu.findItem(R.id.action_search)?.actionView as? androidx.appcompat.widget.SearchView)?.apply {
            queryHint = getString(R.string.search_hint)
            setOnQueryTextListener(object : androidx.appcompat.widget.SearchView.OnQueryTextListener {
                override fun onQueryTextSubmit(q: String) = true
                override fun onQueryTextChange(q: String): Boolean { this@MainActivity.query = q; refresh(); return true }
            })
        }
        menu.findItem(R.id.action_only_fav)?.let {
            it.isChecked = lib.getBoolean("onlyFavorites", false)
            // お気に入りが 1 件も無いときは選べない（灰色）。既にオンのときは外せるよう有効のまま
            it.isEnabled = favToggleEnabled()
        }
        menu.findItem(R.id.action_collection_filter)?.let {
            // 絞り込んでいる間は、項目名にコレクションの名前を出す（今の状態がメニューから分かるように）
            val active = Library.collectionFilter(lib)?.let { id -> Library.collection(lib, id) }
            it.title = if (active != null) getString(R.string.menu_collection_current, active.name) else getString(R.string.menu_collection_filter)
        }
        // 「メニューの見た目」（シンプル・3D・ボックスアート）はいつも出す（v1.16.7）
        return true
    }

    private fun pickSyncFolder() = folderPicker.pickKey("syncFolder")

    /** 第28弾：ROM 一覧の全部を見えないところで数秒ずつ起動して、止まるものを一覧にする */
    private fun runBootTest() {
        val roms = store.listRoms().filter { it.extension in setOf("gba", "gb", "gbc", "sgb", "agb", "cgb", "bin") }
        if (roms.isEmpty()) return
        val label = android.widget.TextView(this).apply { setPadding(48, 32, 48, 32); text = getString(R.string.boot_test_progress, 0, roms.size, "") }
        var cancelled = false
        val dlg = PadDialog(this).setTitle(R.string.menu_boot_test).setView(label)
            .setNegativeButton(android.R.string.cancel) { _, _ -> cancelled = true }.show()
        Thread {
            val bad = ArrayList<Pair<String, Int>>()
            for ((i, r) in roms.withIndex()) {
                if (cancelled) break
                runOnUiThread { label.text = getString(R.string.boot_test_progress, i + 1, roms.size, r.name) }
                var tmp: java.io.File? = null
                val path = r.file?.absolutePath ?: runCatching {
                    val t = java.io.File(cacheDir, "boottest." + r.extension)
                    contentResolver.openInputStream(r.uri!!)?.use { input -> t.outputStream().use { input.copyTo(it) } }
                    tmp = t
                    t.absolutePath
                }.getOrNull() ?: continue
                val code = runCatching { NativeLib.bootTest(path, 600) }.getOrDefault(2)
                tmp?.delete()
                if (code != 0) bad += r.name to code
            }
            runOnUiThread {
                runCatching { dlg.dismiss() }
                val names = resources.getStringArray(R.array.boot_test_results)
                val msg = if (bad.isEmpty()) getString(R.string.boot_test_all_ok, roms.size)
                    else bad.joinToString("\n") { (n, c) -> "・" + n + "：" + (names.getOrNull(c) ?: c.toString()) }
                PadDialog(this).setTitle(R.string.menu_boot_test).setMessage(msg).setPositiveButton(android.R.string.ok, null).show()
            }
        }.apply { isDaemon = true }.start()
    }

    override fun onOptionsItemSelected(item: MenuItem): Boolean {
        when (item.itemId) {
            R.id.action_sort -> chooseSort()
            R.id.action_reorder -> openReorder()
            R.id.action_view_mode -> MenuStyle.choose(this) { applyViewMode() }
            R.id.action_only_fav -> {
                val on = !item.isChecked
                if (on && Library.favorites(lib).isEmpty()) return true // お気に入りが無いときはオンにしない
                item.isChecked = on
                lib.edit().putBoolean("onlyFavorites", on).apply()
                refresh()
            }
            R.id.action_collection_filter -> CollectionsUi.showFilterPicker(this, lib) { invalidateOptionsMenu(); refresh() }
            R.id.action_multi_select -> if (!boxMode() && !cartMode()) startSelectionMode() // 複数選択はシンプルな一覧だけ
            R.id.action_history -> startActivity(Intent(this, HistoryActivity::class.java))
            R.id.action_dupes -> dupes.launch(Intent(this, DupesActivity::class.java))
            R.id.action_hidden -> showHiddenGames()
            R.id.action_boxart -> fetchBoxArt(store.listRoms())
            R.id.action_multiboot -> startMultibootReceive()
            R.id.action_backup_export -> showBackupExport()
            R.id.action_backup_import -> showBackupImport()
            R.id.action_boot_test -> runBootTest()
            R.id.action_save_sync -> showSaveSync()
            R.id.action_settings -> openGlobalSettings()
            R.id.action_log -> LogDialog.show(this)
            R.id.action_about -> showAbout()
            R.id.action_exit -> ExitApp.confirm(this) // メニューの一番下：「mGBAを終了」
            else -> return super.onOptionsItemSelected(item)
        }
        return true
    }

    /**
     * 隠したゲームの一覧（︙メニューから）。行を選ぶとそのゲームを戻し、残りがあれば一覧を出し直す。
     * 2 件以上あるときは「全部戻す」も出す。ファイルが消えたゲームの記録は、出す前に掃除する
     * （refresh の pruneHidden と同じ。ここから直接開かれた場合の保険）
     */
    private fun showHiddenGames() {
        val valid = store.listRoms().mapTo(HashSet()) { it.name }
        Library.pruneHidden(lib, valid)
        val names = Library.hidden(lib).filter { it in valid }
            .sortedBy { store.displayTitleNoExt(it).lowercase() }
        if (names.isEmpty()) {
            val d = PadDialog(this)
                .setTitle(R.string.menu_hidden)
                .setMessage(R.string.hidden_empty)
                .setPositiveButton(android.R.string.ok, null)
                .show()
            d.setOnDismissListener { noteChildClosed() }
            return
        }
        val b = PadDialog(this)
            .setTitle(R.string.menu_hidden)
            .setItems(names.map { store.displayTitleNoExt(it) }.toTypedArray()) { _, which ->
                Library.setHidden(lib, names[which], false)
                RecentGamesWidget.refresh(applicationContext)
                refresh()
                showHiddenGames() // 戻した行が消えた状態で出し直す（無くなれば「ありません」の表示になる）
            }
            .setNegativeButton(android.R.string.cancel, null)
        if (names.size > 1) b.setNeutralButton(R.string.hidden_unhide_all) { _, _ ->
            for (n in names) Library.setHidden(lib, n, false)
            RecentGamesWidget.refresh(applicationContext)
            refresh()
        }
        val d = b.show()
        d.setOnDismissListener { noteChildClosed() }
    }

    /** マルチブート受信（シンプル／ボックス／カートリッジ共通。ソフトを持っていない側が、通信ケーブルでゲームを受け取る。GBA の BIOS が要る） */
    private fun startMultibootReceive() {
        val bios = store.biosFile(RomStore.Bios.GBA)
        if (!bios.exists()) {
            Toast.makeText(this, R.string.multiboot_need_bios, Toast.LENGTH_LONG).show()
        } else {
            NetDialog.show(this, ::withPermissions) { plan ->
                startActivity(EmulatorActivity.intent(this, bios).apply {
                    plan.putInto(this)
                    putExtra(EmulatorActivity.EXTRA_BOOT_BIOS, true)
                    putExtra(EmulatorActivity.EXTRA_ROM_NAME, getString(R.string.multiboot_name))
                })
            }
        }
    }

    /** セーブを一括で書き出す（3 つのメニュー共通） */
    private fun showBackupExport() {
        PadDialog(this).setTitle(R.string.menu_backup_export)
            .setMessage(R.string.backup_export_help)
            .setPositiveButton(R.string.backup_with_states) { _, _ -> exportWithStates = true; exportBackup.launch("mgba_backup_" + MediaSaver.stamp() + ".zip") }
            .setNeutralButton(R.string.backup_saves_only) { _, _ -> exportWithStates = false; exportBackup.launch("mgba_saves_" + MediaSaver.stamp() + ".zip") }
            .setNegativeButton(android.R.string.cancel, null)
            .show()
    }

    /** バックアップから戻す（3 つのメニュー共通） */
    private fun showBackupImport() {
        PadDialog(this).setTitle(R.string.menu_backup_import)
            .setMessage(R.string.backup_import_help)
            .setPositiveButton(android.R.string.ok) { _, _ -> importBackup.launch(arrayOf("application/zip", "application/octet-stream")) }
            .setNegativeButton(android.R.string.cancel, null)
            .show()
    }

    /** セーブをパソコンと共有（3 つのメニュー共通） */
    private fun showSaveSync() {
        PadDialog(this).setTitle(R.string.menu_save_sync).setMessage(R.string.save_sync_help)
            .setPositiveButton(R.string.save_sync_choose) { _, _ -> pickSyncFolder() }
            .setNeutralButton(R.string.save_sync_off) { _, _ -> SaveSync.setFolder(this, null) }
            .setNegativeButton(android.R.string.cancel, null).show()
    }

    private fun refresh() {
        // 一覧の中身が変わるので、複数選択はここで必ず終わる（残った選択が別の並びに効かないように）
        if (selecting) exitSelectionMode()
        val all = store.listRoms()
        // 消えたゲームのお気に入りを掃除する（残っていると、お気に入り 0 件でも
        // 一覧とボックスにお気に入りタブが出続け、3D 側と食い違う）
        val validNames = all.mapTo(HashSet()) { it.name }
        Library.pruneFavorites(lib, validNames)
        Library.pruneCollections(lib, validNames) // 消えたゲームはコレクションの所属からも落とす
        Library.pruneHidden(lib, validNames) // 消えたゲームは隠した記録からも落とす
        Library.pruneFirstSeen(lib, validNames) // 消えたゲームの「初めて見た時刻」も落とす（戻ってきたら新しく記録し直す）
        Library.pruneManualOrder(lib, validNames) // 消えたゲームは手動の並び順からも落とす
        Library.noteSeen(lib, validNames) // セッション開始後に現れたゲームの記録と印（開始時点の一覧に無かったもの）
        val roms = Library.arrange(store, lib, all, query)
        // コレクションの絞り込み（選んでいるコレクションがあるときだけ、その所属に絞る。
        // タブの絞り込みとは重ねて効く。ボックスメニューにも同じく絞った一覧を渡す。
        // 3D の棚へ渡す一覧（openCart3d の arrange）は絞らない＝棚は今までどおり）
        val colFilter = Library.collectionFilter(lib)
        val inCollection = if (colFilter != null) {
            val members = Library.collectionMembers(lib, colFilter)
            roms.filter { it.name in members }
        } else roms
        // お気に入りが無くなっていたら、お気に入りの絞り込みは「すべて」に戻す。
        // 絞り込みの並びも今のお気に入りに合わせて作り直す（お気に入りタブの出し入れ）
        if (listTab == FAV_TAB && Library.favorites(lib).isEmpty()) listTab = -1
        setupPlatformTabs()
        lib.edit().putInt(KEY_LIST_TAB, listTab).apply() // 今の絞り込みを覚えておく（作り直されたときに戻すため）
        val shown = when {
            cartMode() -> inCollection
            listTab == FAV_TAB -> inCollection.filter { it.name in Library.favorites(lib) }
            listTab < 0 -> inCollection
            else -> inCollection.filter { Library.platformOf(store, it) == listTab }
        }
        adapter.submit(shown)
        // 作り直されて戻ってきたときは、起動したゲームの行が見える位置まで戻す
        // （今のカテゴリにそのゲームが無ければ先頭にする。カテゴリ自体は落とさない）。
        // 一覧がまだ空（裏でフォルダを調べ直している途中）なら、次の refresh でやり直す
        if (pendingListScrollRestore && !boxMode() && !cartMode() && shown.isNotEmpty()) {
            pendingListScrollRestore = false
            val last = lib.getString("boxMenuLast", null) // 起動したゲーム（BoxMenuView の KEY_LAST と同じ記録）
            val idx = last?.let { n -> shown.indexOfFirst { it.name == n } } ?: -1
            findViewById<RecyclerView>(R.id.list).scrollToPosition(if (idx >= 0) idx else 0)
        }
        boxMenu.submit(inCollection)
        empty.visibility = if (all.isEmpty()) View.VISIBLE else View.GONE
        // まだ調べていないゲームのカートリッジの色を、裏で ROM の中から決める
        val todo = roms.filter { CartColors.needsAuto(lib, it) }
        if (todo.isNotEmpty()) io.execute {
            for (e in todo) runCatching { CartColors.detect(applicationContext, store, lib, e) }
            runOnUiThread { boxMenu.refreshArt() }
        }
        autoBoxArt(roms)
    }

    /** ボックスアートを裏で自動で取ってくる（まだ無いものだけ。見つからなかったものは7日間は探し直さない） */
    // 4 本ずつ同時に取る（前は 1 本ずつで、見つからない名前を順に試す間ずっと待たされて遅かった）
    private val net = Executors.newFixedThreadPool(4)
    private val thumbLoader = Executors.newFixedThreadPool(2)

    override fun onDestroy() {
        // 裏の処理を片付ける（画面を作り直すたびにスレッドが残っていた）。書きかけの仕事は終わるまで待つ
        // （io は、閉じたあとに届く結果からも使うので止めない）
        net.shutdown()
        thumbLoader.shutdownNow()
        super.onDestroy()
    }
    private val boxQueued = HashSet<String>()

    /*
     * v1.13.1：画像が届くたびに一覧全部を描き直していて、画面がちかちかし、一瞬かくついていた。
     * 届いたものを少しためて（0.8 秒）、その行・その棚の絵だけ描き直す
     */
    private val artPending = HashSet<String>()
    private val artFlush = Runnable {
        val names = synchronized(artPending) { artPending.toList().also { artPending.clear() } }
        if (isDestroyed || names.isEmpty()) return@Runnable
        adapter.itemsChanged(names)
        boxMenu.refreshArt(names)
    }
    private fun artArrived(name: String) {
        synchronized(artPending) { artPending += name }
        runOnUiThread {
            if (isDestroyed) return@runOnUiThread
            window.decorView.removeCallbacks(artFlush)
            window.decorView.postDelayed(artFlush, 800)
        }
    }
    private fun autoBoxArt(roms: List<RomStore.RomEntry>) {
        if (!GameConfig.globalPrefs(this).getBoolean("autoBoxArt", true)) return
        CartLabels.resetMissOnce(this, store)
        CartLabels.resetLabelsOnce(this, store)
        RomIdent.resetMissOnce(this, store)
        CartColors.resetAutoOnce(lib)
        // ボックスアートと、カートリッジのラベル（CartLabels）
        val todo = roms.filter { it.name !in boxQueued && (BoxArt.shouldTry(store, it.name) || CartLabels.shouldTry(store, it.name)) }
        if (todo.isEmpty()) return
        boxQueued += todo.map { it.name }
        if (net.isShutdown) return
        for (e in todo) {
            net.execute {
                if (isFinishing || isDestroyed) return@execute
                var changed = false
                if (BoxArt.shouldTry(store, e.name) && runCatching { BoxArt.fetch(applicationContext, store, e) }.getOrDefault(false)) changed = true
                if (CartLabels.shouldTry(store, e.name) && runCatching { CartLabels.fetch(applicationContext, store, e) }.getOrDefault(false)) changed = true
                if (changed) artArrived(e.name)
            }
        }
    }

    private lateinit var boxMenu: BoxMenuView

    /** ボックスアートのメニューか（設定 → メニューの見た目） */
    private fun boxMode() = GameConfig.globalPrefs(this).getString("libraryStyle", "list") == "box"

    /** 「お気に入りだけ表示」を切り替えられるか（お気に入りが無いときはオンにできない。既にオンなら外すことはできる） */
    private fun favToggleEnabled() = Library.favorites(lib).isNotEmpty() || lib.getBoolean("onlyFavorites", false)

    /** ボックスアートのメニューの歯車と、3D の画面から番号なしで戻ってきたときの共通メニュー：3D のメニューと同じ項目・同じ並び（共通項目の並びは全メニューでシンプルメニューと統一。番号は cart3dSettingsItem と共通） */
    private fun showBoxMenuGear() {
        // 一番上は「メニューの見た目」（どのメニューでも同じ 1 つの項目。v1.16.7）
        val items = ArrayList<Pair<String, Int>>()
        items += getString(R.string.pg_libraryStyle_title) to 7
        items += getString(R.string.menu_reorder) to 8
        items += getString(R.string.menu_sort) to 1
        items += (if (lib.getBoolean("onlyFavorites", false)) "✓ " else "") + getString(R.string.menu_only_fav) to 2
        items += (if (Library.collectionFilter(lib) != null) "✓ " else "") + getString(R.string.menu_collection_filter) to 19
        items += getString(R.string.menu_history) to 20
        items += getString(R.string.menu_dupes) to 21
        items += getString(R.string.menu_hidden) to 22
        items += getString(R.string.menu_boxart_all) to 10
        items += getString(R.string.menu_multiboot) to 11
        items += getString(R.string.menu_backup_export) to 12
        items += getString(R.string.menu_backup_import) to 13
        items += getString(R.string.menu_boot_test) to 14
        items += getString(R.string.menu_save_sync) to 15
        items += getString(R.string.settings_title) to 0
        items += getString(R.string.menu_log) to 16
        items += getString(R.string.menu_about) to 17
        items += getString(R.string.add_title) to 4 // このメニュー専門（シンプルでは画面の＋ボタン）
        items += getString(R.string.exit_app) to 9 // 一番下は「mGBAを終了」（全メニュー共通）
        // お気に入りが無いときは「お気に入りだけ表示」の行を灰色にして選べなくする
        val favIdx = items.indexOfFirst { it.second == 2 }
        val disabled = if (favIdx >= 0 && !favToggleEnabled()) setOf(favIdx) else emptySet()
        PadDialog(this)
            .setItemsGreyed(items.map { it.first }.toTypedArray(), disabled) { which ->
                val code = items[which].second
                // 終了は確認を出してから（3D の画面から番号 9 で戻ってきたときは、向こうで確認済みなので cart3dSettingsItem 側でそのまま終わる）
                if (code == 9) ExitApp.confirm(this) else cart3dSettingsItem(code)
            }
            .show()
    }

    // ---- 3D カートリッジメニュー（Godot。別の画面・別のプロセス） ----
    /**
     * 設定やゲームのメニューを閉じた時刻（v1.16.10）。
     * 閉じるときに押した B の残り（離す・繰り返し）がこの画面に「戻る」として届いて、アプリごと
     * 終わらないようにするための印。CartMenuActivity の padBackGuard と同じ考え方
     */
    private var lastChildClosedAt = 0L
    private var globalSettingsOpen = false
    private var gameSettingsOpen = false
    private fun noteChildClosed() { lastChildClosedAt = android.os.SystemClock.uptimeMillis() }

    /** 今表示しているメニュー（設定に「どのメニューから開いたか」を伝えるため） */
    private fun menuOrigin() = when {
        cartMode() -> SettingsActivity.ORIGIN_CART
        boxMode() -> SettingsActivity.ORIGIN_BOX
        else -> SettingsActivity.ORIGIN_LIST
    }

    /** 共通の設定（別の画面）を開く。戻ってきたら onResume で印を付ける */
    private fun openGlobalSettings() {
        globalSettingsOpen = true
        SettingsActivity.open(this, null, menuOrigin())
    }

    /**
     * ゲームごとの設定（別の画面）を開く。戻ってきたら onResume で印を付ける。
     * v1.16.30：メニューに重ねて出す方式（GameSettingsDialogFragment）は、メニューから直接開くと
     * アプリが落ちる不具合が直らなかったため廃止し、ゲーム中に開くときと同じ SettingsActivity に統一した。
     * 重ね表示は過去にも「B で閉じると落ちる」「片付け中に棚を開くと落ちる」と相性が悪かった。
     */
    private fun openGameSettings(entry: RomStore.RomEntry, origin: String) {
        gameSettingsOpen = true
        SettingsActivity.open(this, entry.name, origin)
    }

    /** 3D の画面を開いている途中・開いている（もう一度開かない） */
    private var cart3dOpen = false
    private var cart3dOpenedAt = 0L
    private var cart3dOpenedWall = 0L
    private var normalBg: android.graphics.drawable.Drawable? = null
    private var lastStyle: String? = null
    private var cart3dFails = 0

    /** カートリッジ表示を 3D（Godot）で出すか：カートリッジ表示で、arm64 の端末で、前に開けなかったことがない */
    private fun cart3dMode() = cartMode()

    // 棚に戻るときの復元用（選んだときの絞り込みとゲーム。結果を受け取ったときに書き、棚を開くときに 1 回だけ使う）
    private val KEY_CART_RETURN_FILTER = "cartReturnFilter"
    private val KEY_CART_RETURN_GAME = "cartReturnGame"
    private val KEY_CART_RETURN_PENDING = "cartReturnPending"

    private val cart3d = registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { r ->
        cart3dOpen = false
        noteChildClosed() // 棚を閉じたときの B の残りが、この画面の「戻る」にならないように
        val data = r.data
        val action = data?.getStringExtra(CartMenuActivity.RESULT_ACTION)
        if (action == null) {
            // Godot が一度も動き出さないまま閉じたのが 2 回続いたときだけ、シンプルな一覧にする
            // （前は、すぐ閉じただけで「開けない端末」とみなし、この版ではずっとシンプルな一覧に戻っていた）
            val started = runCatching { java.io.File(filesDir, "cart3d_started").readText().trim().toLong() }.getOrDefault(0L) >= cart3dOpenedWall
            if (!started && android.os.SystemClock.uptimeMillis() - cart3dOpenedAt < 4000) {
                cart3dFails++
                if (cart3dFails >= 2) {
                    lib.edit().putLong("cart3dBrokenVer", appVersion()).apply()
                    Toast.makeText(this, R.string.cart3d_failed, Toast.LENGTH_LONG).show()
                    applyViewMode()
                    return@registerForActivityResult
                }
            } else cart3dFails = 0
            // もう一度開く（前のプロセスが終わるのを少し待つ）
            window.decorView.postDelayed({ if (hasWindowFocus()) openCart3d() }, 700)
            return@registerForActivityResult
        }
        cart3dFails = 0
        val entry = data.getStringExtra(CartMenuActivity.RESULT_ROM)?.let { n -> store.listRoms().firstOrNull { it.name == n } }
        // 棚は開くたびに作り直されるので、そのままでは絞り込みも位置も「すべて・先頭」に
        // 戻ってしまう。選んだときに効いていた絞り込み（結果に付いてくる）を覚えておき、
        // 次に棚を開くとき（遊び終わって戻ったとき等）に渡して、元の場所に戻す
        if ((action == CartMenuActivity.ACTION_PLAY || action == CartMenuActivity.ACTION_NET || action == CartMenuActivity.ACTION_LINK) && entry != null) {
            lib.edit()
                .putString(KEY_CART_RETURN_FILTER, data.getStringExtra(CartMenuActivity.RESULT_FILTER) ?: "all")
                .putString(KEY_CART_RETURN_GAME, entry.name)
                .putBoolean(KEY_CART_RETURN_PENDING, true)
                .apply()
        }
        when (action) {
            CartMenuActivity.ACTION_PLAY -> entry?.let { launch(it) }
            CartMenuActivity.ACTION_NET -> entry?.let { e -> NetPlan.from(data)?.let { launchNet(e, it) } }
            CartMenuActivity.ACTION_LINK -> entry?.let { first ->
                val partners = data.getStringArrayListExtra(CartMenuActivity.RESULT_PARTNERS)
                    ?.mapNotNull { n -> store.listRoms().firstOrNull { it.name == n } }.orEmpty()
                if (partners.isNotEmpty()) startLinked(first, partners)
            }
            CartMenuActivity.ACTION_SETTINGS -> data.getIntExtra(CartMenuActivity.RESULT_ITEM, -1).let { if (it >= 0) cart3dSettingsItem(it) else showBoxMenuGear() }
            CartMenuActivity.ACTION_BACK -> finish()
        }
    }

    /** 重複を探す画面。ファイルが選ばれて戻ってきたら、今の一覧から探し直して個別メニューを開く
     *  （探した時点の結果ではなく、今あるファイルに対して操作するため） */
    private val dupes = registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { r ->
        val name = r.data?.getStringExtra(DupesActivity.RESULT_ROM) ?: return@registerForActivityResult
        val entry = store.listRoms().firstOrNull { it.name == name }
        if (entry == null) {
            Toast.makeText(this, getString(R.string.shortcut_missing, name), Toast.LENGTH_LONG).show()
        } else showRomMenu(entry, SettingsActivity.ORIGIN_LIST)
    }

    /** 3D の画面を開く（ダイアログを閉じたときや、遊び終わって戻ったときにも、自動でまた開く） */
    private fun openCart3d() {
        if (cart3dOpen || !cart3dMode() || isFinishing || startupPending) return
        cart3dOpen = true
        cart3dOpenedAt = android.os.SystemClock.uptimeMillis()
        cart3dOpenedWall = System.currentTimeMillis()
        val roms = Library.arrange(store, lib, store.listRoms(), query)
        // ゲームから戻るときは、起動したときの絞り込みとゲームの位置で棚を開く（印は 1 回だけ使う）
        var startFilter: String? = null
        var startGame: String? = null
        if (lib.getBoolean(KEY_CART_RETURN_PENDING, false)) {
            startFilter = lib.getString(KEY_CART_RETURN_FILTER, null)
            startGame = lib.getString(KEY_CART_RETURN_GAME, null)
            lib.edit().putBoolean(KEY_CART_RETURN_PENDING, false).apply()
        }
        cart3d.launch(CartMenuActivity.intent(this, store, lib, roms, startFilter, startGame))
        overridePendingTransition(0, 0)
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        // 3D の棚から戻ってメニューや設定のダイアログを出したときは、そちらが前に来るまで少し待つ。
        // 待ったあとも一覧の画面が前にいる（ダイアログを閉じた・遊び終わった）ときだけ、3D の棚をまた開く
        if (hasFocus) SystemBars.hide(this)
        if (hasFocus) window.decorView.postDelayed({ if (hasWindowFocus()) openCart3d() }, 450)
    }

    /** 並べ替え（シンプルな一覧と 3D の棚で共通）。選択肢は自動の並びだけ（v1.16.31 で「手動」を外した）。
     *  手動の順は「手動で並び変え」の画面で保存したときに使われるもので、ここでは選ばない */
    private fun chooseSort() {
        val labels = arrayOf(getString(R.string.sort_recent), getString(R.string.sort_name), getString(R.string.sort_platform), getString(R.string.sort_added), getString(R.string.sort_playtime))
        // 選択肢の位置と保存値の対応（プレイ時間順の値 5 は手動の 4 とずれるので、位置＝値とは限らない）
        val values = intArrayOf(Library.SORT_RECENT, Library.SORT_NAME, Library.SORT_PLATFORM, Library.SORT_ADDED, Library.SORT_PLAYTIME)
        // 現在の方式が「手動」(SORT_MANUAL) のときは選択肢に無いので、印は付けない（-1）
        val cur = lib.getInt("sort", Library.SORT_RECENT)
        val checked = values.indexOf(cur)
        PadDialog(this).setTitle(R.string.menu_sort)
            // 押せない情報として、全ゲームのプレイ時間の合計と今日のプレイ時間を上に出す
            .setMessage(getString(R.string.play_total, PlayTimeFormat.format(this, store.totalPlayTimeMs())) + "\n" + getString(R.string.play_today, PlayTimeFormat.format(this, store.todayPlayTimeMs())))
            .setSingleChoiceItems(labels, checked) { d, which ->
                lib.edit().putInt("sort", values[which]).apply()
                refresh()
                d.dismiss()
            }.show()
    }

    /** 並び変え専用の画面を開く（3 つのメニュー共通。戻ってきたら onResume の refresh で新しい順序が反映される） */
    private fun openReorder() {
        startActivity(Intent(this, ReorderActivity::class.java))
    }

    /** 歯車のメニューの項目（3D の棚から番号で受け取ることもある） */
    private fun cart3dSettingsItem(which: Int) {
        when (which) {
            // 切り替えのアニメーションでメニューの画面と混ざって一瞬乱れるのを防ぐ（v1.16.10）
            0 -> { openGlobalSettings(); overridePendingTransition(0, 0) }
            1 -> chooseSort()
            2 -> {
                val now = lib.getBoolean("onlyFavorites", false)
                // お気に入りが無いときはオンにしない（入口も灰色にしているが、設定値が残っている場合の保険）
                if (!now && Library.favorites(lib).isEmpty()) return
                lib.edit().putBoolean("onlyFavorites", !now).apply()
                invalidateOptionsMenu()
                refresh()
            }
            3 -> {
                GameConfig.globalPrefs(this).edit().putString("libraryStyle", "list").apply()
                applyViewMode()
            }
            5 -> { // 3D のメニューで「ボックスアートのメニュー」を選んだ
                GameConfig.globalPrefs(this).edit().putString("libraryStyle", "box").apply()
                applyViewMode()
            }
            7 -> MenuStyle.choose(this) { applyViewMode() } // メニューの見た目
            8 -> openReorder() // 並び変え（専用の画面で、保存を押したときだけ記録する）
            9 -> ExitApp.now(this) // 3D の画面で確認済みの「mGBAを終了」：そのまま終わる
            // 以下はシンプルメニューと共通の項目（並びを全メニューで統一したときにボックス／カートリッジへ追加）
            10 -> fetchBoxArt(store.listRoms()) // ボックスアートをまとめて取ってくる（カートリッジのラベルも一緒に取る）
            18 -> fetchLabels(store.listRoms()) // ラベルをまとめて取ってくる（カートリッジメニュー専門。ボックスアート一括は棚では出さない）
            19 -> CollectionsUi.showFilterPicker(this, lib) { invalidateOptionsMenu(); refresh() } // コレクションで絞り込む（シンプル・ボックスの一覧に効く。3D の棚の一覧には効かない）
            20 -> startActivity(Intent(this, HistoryActivity::class.java)) // プレイ履歴（シンプルメニューと共通。v1.0.9 で追加された項目が歯車側に無かった）
            21 -> dupes.launch(Intent(this, DupesActivity::class.java)) // 重複したゲームを探す（同上）
            22 -> showHiddenGames() // 隠したゲーム（同上）
            11 -> startMultibootReceive() // マルチブート受信
            12 -> showBackupExport() // セーブを一括で書き出す
            13 -> showBackupImport() // バックアップから戻す
            14 -> runBootTest() // 全部のゲームを起動して確かめる
            15 -> showSaveSync() // セーブをパソコンと共有
            16 -> LogDialog.show(this) // ログを見る
            17 -> showAbout() // このアプリについて
            else -> findViewById<View>(R.id.add)?.performClick()
        }
    }

    /** ゲーム一覧の表示：一覧（いつもの）かカートリッジか */
    private fun cartMode() = GameConfig.globalPrefs(this).getString("libraryStyle", "list") == "cart" && cartAvailable()

    /** カートリッジ表示（3D の棚）を使える端末か：Godot を入れている arm64 の端末で、この版で開けなかったことがない */
    private fun cartAvailable() = CartMenuActivity.supported() && lib.getLong("cart3dBrokenVer", -1L) != appVersion()

    /** アプリの版（開けなかった印は、アプリを更新したら消えて、もう一度試す） */
    private fun appVersion(): Long = runCatching {
        androidx.core.content.pm.PackageInfoCompat.getLongVersionCode(packageManager.getPackageInfo(packageName, 0))
    }.getOrDefault(0L)

    /**
     * バッテリー表示の置き場所：一覧ではツールバーの右端（メニューボタンの左）。
     * ボックス表示ではツールバー自体が無いので、棚の歯車の左隣に、歯車と同じ大きさで重ねる
     * （配置の式は BatteryIndicator.gearSideLayout。棚自身と同じ拡大率・安全余白で出す）。
     * 3D の棚のときは棚の画面（CartMenuActivity）側に出るので、こちらはツールバー側に置いたままにする。
     */
    private fun placeBattery(box: Boolean) {
        val v = batteryView ?: return
        if (box) {
            val parent = findViewById<ViewGroup>(android.R.id.content) as? android.widget.FrameLayout ?: return
            if (v.parent !== parent) {
                (v.parent as? ViewGroup)?.removeView(v)
                parent.addView(v, BatteryIndicator.gearSideLayout(boxMenu))
            } else {
                // 大きさ・帯の状態で歯車の位置が動くので、置き場所は毎回合わせ直す
                v.layoutParams = BatteryIndicator.gearSideLayout(boxMenu)
            }
        } else {
            val toolbar = findViewById<com.google.android.material.appbar.MaterialToolbar>(R.id.toolbar) ?: return
            if (v.parent === toolbar) return
            (v.parent as? ViewGroup)?.removeView(v)
            toolbar.addView(v, androidx.appcompat.widget.Toolbar.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT,
                android.view.Gravity.END or android.view.Gravity.CENTER_VERTICAL
            ))
        }
    }

    private fun applyViewMode() {
        // 複数選択はシンプルな一覧だけのものなので、ほかの見た目へ切り替わるときは終わる
        if (selecting && (boxMode() || cartMode())) exitSelectionMode()
        // カートリッジ表示は 3D の棚（別の画面）だけ。後ろはいつもシンプルな一覧
        val in3d = cart3dMode()
        val box = boxMode()
        if (in3d && !startupPending) openCart3d() // 起動直後の権限・ボタン合わせが終わってから開く
        // 3D の棚のときは、後ろのシンプルな一覧を見せない（設定やゲームの追加のダイアログ、遊び終わったあとも、
        // シンプルな一覧に戻ったように見えていた）。棚と同じ色の無地にする
        findViewById<View>(R.id.toolbar)?.let { (it.parent as? View)?.visibility = if (in3d || box) View.GONE else View.VISIBLE }
        placeBattery(box)
        findViewById<View>(R.id.add)?.visibility = if (in3d || box) View.INVISIBLE else View.VISIBLE
        // ふだんの背景（テーマの色）は残しておいて戻す（前は透明にしてしまい、シンプルな一覧の背景が真っ黒になっていた）
        if (normalBg == null) normalBg = window.decorView.background ?: android.graphics.drawable.ColorDrawable(
            android.util.TypedValue().also { theme.resolveAttribute(android.R.attr.colorBackground, it, true) }.data)
        if (in3d) window.decorView.setBackgroundColor(0xFFF1F1F6.toInt()) else window.decorView.background = normalBg
        findViewById<View>(R.id.list).visibility = if (in3d || box) View.INVISIBLE else View.VISIBLE
        boxMenu.visibility = if (box && !in3d) View.VISIBLE else View.GONE
        // ボックスアートのメニューは、3D のメニューと同じく画面いっぱい（上下の帯を隠す。端からすべらせると出る）。位置・大きさを 3D と同じにするため
        androidx.core.view.WindowCompat.getInsetsController(window, window.decorView).let { c ->
            if (box && !in3d) {
                c.systemBarsBehavior = androidx.core.view.WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
                c.hide(androidx.core.view.WindowInsetsCompat.Type.systemBars())
            } else c.show(androidx.core.view.WindowInsetsCompat.Type.systemBars())
        }
        // v1.16.12：ボックスのときは窓そのものも画面の端まで使う（3D の棚は Godot が画面全体に描く）。
        // 前は窓が帯の分だけ内側に収まる前提で、ボックスのビューの大きさ・原点が端末や帯の状態で
        // 変わり、名前の札と歯車の位置・大きさが 3D 側とずれていた。ほかの表示では元に戻す
        androidx.core.view.WindowCompat.setDecorFitsSystemWindows(window, !(box && !in3d))
        // 実機写真（1920×1080）で実測：ボックス表示でも画面の上に 58・下に 112 の詰め物が残り、
        // ボックスのビューが 910 の高さしかなく、タブ・名前の札・歯車・真ん中の項目が
        // 3D 側（画面いっぱい）と全部ずれていた。原因は土台（CoordinatorLayout）の
        // fitsSystemWindows で、帯を隠しても帯の分の詰め物を土台が付け続けるため。
        // ボックスのときは土台の詰め物を外してビューを画面端まで広げ、ほかの表示では戻す
        (boxMenu.parent as? View)?.let { root ->
            if (box && !in3d) {
                root.fitsSystemWindows = false
                root.setPadding(0, 0, 0, 0)
            } else if (!root.fitsSystemWindows) {
                root.fitsSystemWindows = true
                root.requestApplyInsets()
            }
        }
        if (box && !in3d) boxMenu.requestFocus()
        invalidateOptionsMenu()
    }

    /** ボックスアートを裏で取ってくる（取れたものから一覧に出る） */
    private fun fetchBoxArt(list: List<RomStore.RomEntry>) {
        Toast.makeText(this, R.string.boxart_fetching, Toast.LENGTH_SHORT).show()
        io.execute {
            var got = 0
            for (e in list) {
                val box = runCatching { BoxArt.fetch(this, store, e) }.getOrDefault(false)
                val label = runCatching { CartLabels.fetch(this, store, e) }.getOrDefault(false)
                if (box) ++got
                if (box || label) runOnUiThread { adapter.notifyDataSetChanged(); boxMenu.refreshArt() }
            }
            runOnUiThread { Toast.makeText(this, getString(R.string.boxart_done, got, list.size), Toast.LENGTH_LONG).show() }
        }
    }

    /**
     * 個別メニューの「ボックスアートを取ってくる」（1本だけ）。
     * libretro の候補が複数あれば、小さい画像で並べて選んでもらい、1つだけなら今までどおり自動で付ける。
     * libretro に候補が無ければ、今までどおりの取得（slot. の立体の箱など）に任せる。
     * カートリッジのラベルは今までどおり自動で取る（この項目は前から一緒に取っていた）
     */
    private fun fetchBoxArtInteractive(entry: RomStore.RomEntry) {
        Toast.makeText(this, R.string.boxart_fetching, Toast.LENGTH_SHORT).show()
        io.execute {
            val labelChanged = runCatching { CartLabels.fetch(applicationContext, store, entry) }.getOrDefault(false)
            if (labelChanged) runOnUiThread { adapter.notifyDataSetChanged(); boxMenu.refreshArt() }
            val cands = runCatching { BoxArt.candidates(applicationContext, store, entry) }.getOrDefault(emptyList())
            // 候補の画像を実際に取って、取れたものだけを候補にする（取れた画像は選ぶ画面の小さい画像にも使う）
            val dir = java.io.File(cacheDir, "artpick").apply { mkdirs() }
            val got = ArrayList<Pair<BoxArt.Candidate, java.io.File>>()
            for (c in cands) {
                val bytes = runCatching { BoxArt.candidateBytes(c) }.getOrNull() ?: continue
                val f = java.io.File(dir, "box_" + Math.abs(c.key.hashCode()) + ".img")
                if (runCatching { f.writeBytes(bytes); true }.getOrDefault(false)) got += c to f
            }
            fun done(ok: Boolean) = runOnUiThread {
                if (ok) { adapter.notifyDataSetChanged(); boxMenu.refreshArt() }
                Toast.makeText(this, getString(R.string.boxart_done, if (ok) 1 else 0, 1), Toast.LENGTH_LONG).show()
            }
            when {
                got.size >= 2 -> runOnUiThread {
                    if (isFinishing || isDestroyed) return@runOnUiThread
                    ArtPicker.show(this, getString(R.string.artpick_title),
                        got.map { ArtPicker.Item(it.second, it.first.caption) }) { which ->
                        io.execute {
                            val bytes = runCatching { got[which].second.readBytes() }.getOrNull()
                            done(bytes != null && BoxArt.saveFetched(applicationContext, store, entry, bytes))
                        }
                    }
                }
                got.size == 1 -> {
                    val bytes = runCatching { got[0].second.readBytes() }.getOrNull()
                    done(bytes != null && BoxArt.saveFetched(applicationContext, store, entry, bytes))
                }
                else -> {
                    // libretro に候補が無い：今までどおりの取得に任せる（slot. など）
                    done(runCatching { BoxArt.fetch(applicationContext, store, entry) }.getOrDefault(false))
                }
            }
        }
    }

    /**
     * 個別メニューの「URLで指定」（ボックスアート）。入れた URL の画像を取ってきて、
     * 候補から選んだときと同じ保存（saveFetched）で付ける。取れない・画像でないときは何も変えず、その旨を出す
     */
    private fun fetchBoxArtFromUrl(entry: RomStore.RomEntry, url: String) {
        if (!url.startsWith("http://") && !url.startsWith("https://")) {
            Toast.makeText(this, R.string.art_url_failed, Toast.LENGTH_LONG).show()
            return
        }
        Toast.makeText(this, R.string.boxart_fetching, Toast.LENGTH_SHORT).show()
        io.execute {
            val bytes = runCatching { BoxArt.downloadUrl(url) }.getOrNull()
            val ok = bytes != null && BoxArt.saveFetched(applicationContext, store, entry, bytes)
            runOnUiThread {
                if (ok) {
                    adapter.notifyDataSetChanged(); boxMenu.refreshArt()
                    Toast.makeText(this, getString(R.string.boxart_done, 1, 1), Toast.LENGTH_LONG).show()
                } else {
                    Toast.makeText(this, R.string.art_url_failed, Toast.LENGTH_LONG).show()
                }
            }
        }
    }

    /** ラベルをまとめて取ってくる（カートリッジメニューの歯車だけに出す。進み具合の出し方はボックスアートの一括取得と同じ） */
    private fun fetchLabels(list: List<RomStore.RomEntry>) {
        Toast.makeText(this, R.string.label_fetching, Toast.LENGTH_SHORT).show()
        io.execute {
            var got = 0
            for (e in list) {
                val label = runCatching { CartLabels.fetch(this, store, e) }.getOrDefault(false)
                if (label) { ++got; runOnUiThread { adapter.notifyDataSetChanged(); boxMenu.refreshArt() } }
            }
            runOnUiThread { Toast.makeText(this, getString(R.string.label_done, got, list.size), Toast.LENGTH_LONG).show() }
        }
    }

    private fun importRoms(uris: List<Uri>, launchAfter: Boolean = false) {
        Toast.makeText(this, R.string.importing, Toast.LENGTH_SHORT).show()
        io.execute {
            val done = uris.mapNotNull { runCatching { store.importRom(it) }.getOrNull() }
            runOnUiThread {
                val failed = uris.size - done.size
                if (failed > 0) Toast.makeText(this, getString(R.string.import_failed, failed), Toast.LENGTH_LONG).show()
                refresh()
                if (launchAfter && done.size == 1) startActivity(EmulatorActivity.intent(this, done[0]))
            }
        }
    }

    /** 第一回：セーブのないゲームを始めるとき、RetroArch などのセーブのフォルダを選ぶか聞く（1 回だけ） */
    /** ほかのエミュレーターのセーブのフォルダを選び、取り込むか・そのまま使うかを決めてから始める */
    private fun pickOtherSavesThenLaunch(entry: RomStore.RomEntry) {
        // 選んでいる間に画面が作り直されても始められるよう、キー方式でゲームの名前を引数に渡す
        folderPicker.pickKey("otherSavesLaunch", OtherSaves.retroArchUri, entry.name)
    }

    private fun launch(entry: RomStore.RomEntry) {
        if (OtherSaves.shouldAsk(this) && !store.saveFile(entry.name).exists()) {
            OtherSaves.markAsked(this)
            PadDialog(this)
                .setTitle(R.string.other_save_ask_title)
                .setMessage(R.string.other_save_ask_message)
                .setPositiveButton(R.string.other_save_ask_choose) { _, _ -> pickOtherSavesThenLaunch(entry) }
                .setNegativeButton(R.string.other_save_ask_later) { _, _ -> launchNow(entry) }
                .setOnCancelListener { launchNow(entry) }
                .show()
            return
        }
        launchNow(entry)
    }

    private fun launchNow(entry: RomStore.RomEntry) {
        // 一覧に戻ったとき、ボックスアートメニューの位置を起動したゲームへ戻すため覚えておく
        // （遊んでいる間にこの画面が作り直されても、SharedPreferences の記録から復元できる）
        boxMenu.noteLaunched(entry)
        GameShortcuts.pushRecent(this, store, entry.name)
        val file = entry.file
        if (file != null) {
            // GB メモリカートリッジのまとめ ROM なら、中のゲームを選ぶ
            if (entry.extension in setOf("gb", "gbc") && file.length() in 0x80000L..0x800000L) {
                io.execute {
                    val data = runCatching { file.readBytes() }.getOrNull()
                    val games = data?.let { GbMemory.find(it) } ?: emptyList()
                    runOnUiThread {
                        if (games.isEmpty() || data == null) startActivity(EmulatorActivity.intent(this, file))
                        else chooseGbMemoryGame(entry, file, data, games)
                    }
                }
                return
            }
            startActivity(EmulatorActivity.intent(this, file))
            return
        }
        // フォルダの ROM：コピーせずに開けるならそのまま（設定で切り替え）
        if (GameConfig.globalPrefs(this).getBoolean("safDirect", false)) {
            store.openDirect(entry)?.let { direct ->
                startActivity(EmulatorActivity.intent(this, direct).putExtra(EmulatorActivity.EXTRA_ROM_NAME, entry.name))
                return
            }
        }
        // 開けなければ一時コピーを作ってから起動
        io.execute {
            val f = store.prepareForLaunch(entry)
            runOnUiThread {
                if (f == null) Toast.makeText(this, R.string.load_failed, Toast.LENGTH_LONG).show()
                else startActivity(EmulatorActivity.intent(this, f))
            }
        }
    }

    /** GB メモリカートリッジ：メニューのまま動かすか、中のゲームを取り出して動かすか */
    private fun chooseGbMemoryGame(entry: RomStore.RomEntry, file: java.io.File, data: ByteArray, games: List<GbMemory.Game>) {
        val names = listOf(getString(R.string.gbmem_menu)) + games.map { it.title }
        PadDialog(this)
            .setTitle(R.string.gbmem_choose)
            .setItems(names.toTypedArray()) { _, which ->
                if (which == 0) {
                    startActivity(EmulatorActivity.intent(this, file))
                    return@setItems
                }
                val g = games[which - 1]
                val safe = g.title.replace(Regex("[^A-Za-z0-9 _-]"), "_")
                val dir = java.io.File(cacheDir, "gbmemory").apply { mkdirs() }
                val out = java.io.File(dir, entry.nameWithoutExtension + "_" + safe + ".gbc")
                runCatching { out.writeBytes(GbMemory.extract(data, g)) }
                // セーブはゲームごとに分ける
                startActivity(EmulatorActivity.intent(this, out).putExtra(EmulatorActivity.EXTRA_ROM_NAME, entry.nameWithoutExtension + " - " + safe + ".gbc"))
            }
            .setNegativeButton(android.R.string.cancel, null)
            .show()
    }

    /**
     * ゲームのメニュー（一覧とボックスアート用）。
     * 「このゲームの設定」は、どのメニューからでも SettingsActivity（別の画面）で開く。
     * メニューに重ねて出す方式は v1.16.10 で入れたが、メニューから直接開くと落ちる不具合のため廃止した。
     * カートリッジメニューの個別メニューは GameMenuActivity（棚の上に重ねて出す）にある。
     * ボックスアートの2項目は一覧とボックスアートメニューだけ
     * （ボックスアートはシンプルな一覧の画像にも使われる。棚では出ない）。
     */
    private fun showRomMenu(entry: RomStore.RomEntry, origin: String) {
        // 並び（利用者の指定）: 遊ぶ／このゲームの設定／チート／お気に入り／コレクション／メモ／表示名／
        // ボックスアート／通信プレイ／ROM を調べる／ホーム画面に追加／削除。
        // ボックスアートと通信プレイは、中の項目を第2のダイアログにまとめたグループ項目。
        val items = ArrayList<Pair<String, () -> Unit>>()
        items += getString(R.string.rom_play) to { launch(entry) }
        items += getString(R.string.rom_settings) to { openGameSettings(entry, origin) }
        items += getString(R.string.menu_cheats) to { CheatsActivity.open(this, entry.name) }
        items += getString(R.string.pgm_saveEditor_title) to { SaveEditActivity.open(this, entry.name) }
        items += getString(if (entry.name in Library.favorites(lib)) R.string.rom_unfavorite else R.string.rom_favorite) to {
            Library.toggleFavorite(lib, entry.name)
            RecentGamesWidget.refresh(applicationContext) // お気に入りモードのウィジェットへ反映
            refresh()
        }
        items += getString(R.string.collections_title) to {
            CollectionsUi.showMembership(this, lib, entry.name) { refresh() }
        }
        items += getString(R.string.rom_hide) to {
            // 隠すのは表示だけ（セーブ・設定・記録はそのまま）。戻すのは︙メニューの「隠したゲーム」から
            Library.setHidden(lib, entry.name, true)
            RecentGamesWidget.refresh(applicationContext) // ウィジェットからも消す
            Toast.makeText(this, R.string.rom_hidden_toast, Toast.LENGTH_SHORT).show()
            refresh()
        }
        items += memoLabel(entry.name) to { editMemo(entry) }
        items += titleLabel(entry.name) to { editTitle(entry) }
        items += getString(R.string.rom_boxart_group) to { showBoxArtMenu(entry) }
        items += getString(R.string.net_title) to { showNetMenu(entry) }
        items += getString(R.string.rom_check) to { checkRom(entry) }
        items += getString(R.string.rom_shortcut) to {
            if (!GameShortcuts.pin(this, store, entry.name)) Toast.makeText(this, R.string.shortcut_unsupported, Toast.LENGTH_LONG).show()
        }
        items += getString(R.string.rom_delete) to { confirmDelete(entry) }
        val d = PadDialog(this)
            .setTitle(store.displayTitle(entry.name))
            .setItems(items.map { it.first }.toTypedArray()) { _, which -> items[which].second() }
            .show()
        // このメニューを B で閉じた直後は、その B の残りをこの画面の「戻る」にしない
        d.setOnDismissListener { noteChildClosed() }
    }

    /** メモの項目の表示。メモがあるときは先頭の行を少しだけ見せる */
    private fun memoLabel(name: String): String {
        val first = store.memo(name).lineSequence().firstOrNull { it.isNotBlank() }?.trim().orEmpty()
        if (first.isEmpty()) return getString(R.string.rom_memo)
        val short = if (first.length > 20) first.take(20) + "…" else first
        return getString(R.string.rom_memo_preview, short)
    }

    /** ゲームごとのメモを書く。空で保存すると消える。保存先は RomStore（棚の個別メニューと共用） */
    private fun editMemo(entry: RomStore.RomEntry) {
        val input = EditText(this).apply {
            setText(store.memo(entry.name))
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_MULTI_LINE
            gravity = Gravity.TOP
            minLines = 4
            setSelection(text.length)
        }
        val d = PadDialog(this)
            .setTitle(R.string.rom_memo)
            .setView(input)
            .setPositiveButton(android.R.string.ok) { _, _ -> store.setMemo(entry.name, input.text.toString()) }
            .setNegativeButton(android.R.string.cancel, null)
            .show()
        d.setOnDismissListener { noteChildClosed() }
    }

    /** 表示名の項目の表示。表示名があるときはそれを少し見せる */
    private fun titleLabel(name: String): String {
        val t = store.title(name)
        if (t.isEmpty()) return getString(R.string.rom_title)
        val short = if (t.length > 20) t.take(20) + "…" else t
        return getString(R.string.rom_title_preview, short)
    }

    /**
     * ゲームごとの表示名を付ける。空で保存すると消えてファイル名の表示に戻る。
     * ファイル名そのものは変えない（データの鍵はファイル名のまま）。保存先は RomStore（棚の個別メニューと共用）
     */
    private fun editTitle(entry: RomStore.RomEntry) {
        val input = EditText(this).apply {
            setText(store.title(entry.name))
            hint = entry.nameWithoutExtension
            inputType = InputType.TYPE_CLASS_TEXT
            setSelection(text.length)
        }
        val d = PadDialog(this)
            .setTitle(R.string.rom_title)
            .setView(input)
            .setPositiveButton(android.R.string.ok) { _, _ ->
                store.setTitle(entry.name, input.text.toString())
                RecentGamesWidget.refresh(applicationContext) // ウィジェットの行の名前へ反映
                refresh()
            }
            .setNegativeButton(android.R.string.cancel, null)
            .show()
        d.setOnDismissListener { noteChildClosed() }
    }

    /** 「ボックスアート」の中身（取ってくる／画像から選ぶ）。処理は従来の項目と同じ */
    private fun showBoxArtMenu(entry: RomStore.RomEntry) {
        val items = ArrayList<Pair<String, () -> Unit>>()
        items += getString(R.string.rom_boxart) to { fetchBoxArtInteractive(entry) }
        items += getString(R.string.rom_boxart_pick) to { pendingBoxArt = entry; pickBoxArt.launch(arrayOf("image/*")) }
        items += getString(R.string.art_url) to { ArtPicker.showUrlInput(this) { url -> fetchBoxArtFromUrl(entry, url) } }
        val d = PadDialog(this)
            .setTitle(R.string.rom_boxart_group)
            .setItems(items.map { it.first }.toTypedArray()) { _, which -> items[which].second() }
            .show()
        d.setOnDismissListener { noteChildClosed() }
    }

    /** 「通信プレイ」の中身（通信ケーブル／通信プレイ）。処理は従来の項目と同じ */
    private fun showNetMenu(entry: RomStore.RomEntry) {
        val items = ArrayList<Pair<String, () -> Unit>>()
        items += getString(R.string.rom_link) to { chooseLinkPartner(entry) }
        items += getString(R.string.rom_net) to { NetDialog.show(this, ::withPermissions) { plan -> launchNet(entry, plan) } }
        val d = PadDialog(this)
            .setTitle(R.string.net_title)
            .setItems(items.map { it.first }.toTypedArray()) { _, which -> items[which].second() }
            .show()
        d.setOnDismissListener { noteChildClosed() }
    }

    /** 通信プレイで起動 */
    private fun launchNet(entry: RomStore.RomEntry, plan: NetPlan) {
        // 通信ケーブルのロールバック：相手のゲーム（GB・GBC）を選んでから起動
        if (plan.method == NetMethod.ROLLBACK && plan.rbLink && plan.rbLinkRom.isEmpty()) {
            fun isGb(e: RomStore.RomEntry) = e.extension in setOf("gb", "gbc", "sgb", "cgb", "dmg")
            if (!isGb(entry)) {
                Toast.makeText(this, R.string.rb_link_gb_only, Toast.LENGTH_LONG).show()
                return
            }
            val candidates = store.listRoms().filter { isGb(it) }
            PadDialog(this)
                .setTitle(if (plan.role == 0) R.string.rb_link_choose_host else R.string.rb_link_choose_join)
                .setItems(candidates.map { store.displayTitleNoExt(it.name) }.toTypedArray()) { _, which ->
                    io.execute {
                        val partner = store.prepareForLaunch(candidates[which])
                        runOnUiThread {
                            if (partner == null) Toast.makeText(this, R.string.load_failed, Toast.LENGTH_LONG).show()
                            else launchNet(entry, plan.copy(rbLinkRom = partner.absolutePath))
                        }
                    }
                }
                .setNegativeButton(android.R.string.cancel, null)
                .show()
            return
        }
        io.execute {
            val f = store.prepareForLaunch(entry)
            runOnUiThread {
                if (f == null) {
                    Toast.makeText(this, R.string.load_failed, Toast.LENGTH_LONG).show()
                    return@runOnUiThread
                }
                startActivity(EmulatorActivity.intent(this, f).apply { plan.putInto(this) })
            }
        }
    }

    // ---------- 許可（Wi-Fi Direct・Bluetooth） ----------
    private var afterPermission: (() -> Unit)? = null
    private val permissionLauncher = registerForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { result ->
        val next = afterPermission
        afterPermission = null
        if (result.values.all { it }) next?.invoke()
        else Toast.makeText(this, R.string.permission_denied, Toast.LENGTH_LONG).show()
    }

    private fun withPermissions(perms: Array<String>, then: () -> Unit) {
        if (NetDialog.hasPermissions(this, perms)) {
            then()
        } else {
            afterPermission = then
            permissionLauncher.launch(perms)
        }
    }

    /** 通信ケーブルの相手（2P）のゲームを選ぶ。同じ機種（GBA どうし / GB・GBC どうし）だけ */
    private fun chooseLinkPartner(first: RomStore.RomEntry) {
        fun isGba(e: RomStore.RomEntry) = e.extension in setOf("gba", "agb", "mb")
        val candidates = store.listRoms().filter { isGba(it) == isGba(first) }
        PadDialog(this)
            .setTitle(R.string.link_choose)
            .setItems(candidates.map { if (it.name == first.name) getString(R.string.link_same, store.displayTitleNoExt(it.name)) else store.displayTitleNoExt(it.name) }.toTypedArray()) { _, which ->
                val partners = arrayListOf(candidates[which])
                // GBA は 4 人まで：続けて 3P・4P を選べる
                fun next() {
                    if (!isGba(first) || partners.size >= 3) {
                        startLinked(first, partners)
                        return
                    }
                    PadDialog(this)
                        .setTitle(getString(R.string.link_choose_more, partners.size + 2))
                        .setItems(candidates.map { store.displayTitleNoExt(it.name) }.toTypedArray()) { _, w ->
                            partners += candidates[w]
                            next()
                        }
                        .setPositiveButton(getString(R.string.link_start_now, partners.size + 1)) { _, _ -> startLinked(first, partners) }
                        .setNegativeButton(android.R.string.cancel, null)
                        .show()
                }
                next()
            }
            .setNegativeButton(android.R.string.cancel, null)
            .show()
    }

    private fun startLinked(first: RomStore.RomEntry, partners: List<RomStore.RomEntry>) {
        io.execute {
            val f1 = store.prepareForLaunch(first)
            val others = partners.map { store.prepareForLaunch(it) }
            runOnUiThread {
                if (f1 == null || others.any { it == null }) Toast.makeText(this, R.string.load_failed, Toast.LENGTH_LONG).show()
                else startActivity(EmulatorActivity.intentLinked(this, f1, others.filterNotNull()))
            }
        }
    }

    /** ROM を調べる（No-Intro の一覧・ヘッダー） */
    private fun checkRom(entry: RomStore.RomEntry) {
        io.execute {
            val f = store.prepareForLaunch(entry)
            val r = f?.let { runCatching { RomCheck.check(this, it, entry.name) }.getOrNull() }
            // この機種の DAT が無いときは「一覧に無い」ではなく「取り込めば確かめられる」案内にする
            val missing = if (r != null) RomCheck.missingSystems(this, r.platform) else emptyList()
            runOnUiThread {
                if (r == null) {
                    Toast.makeText(this, R.string.load_failed, Toast.LENGTH_LONG).show()
                    return@runOnUiThread
                }
                val sb = StringBuilder()
                sb.append(getString(R.string.check_basic, r.platform, r.size / 1024, String.format(java.util.Locale.US, "%08X", r.crc))).append("\n\n")
                sb.append(when {
                    r.datName != null -> getString(R.string.check_dat_ok, r.datName)
                    missing.isNotEmpty() -> getString(R.string.check_dat_none)
                    r.datLoaded -> getString(R.string.check_dat_missing)
                    else -> getString(R.string.check_dat_none)
                }).append("\n\n")
                if (r.problems.isEmpty()) sb.append(getString(R.string.check_header_ok)) else r.problems.forEach { sb.append("・").append(it).append("\n") }
                val dlg = PadDialog(this)
                    .setTitle(entry.name)
                    .setMessage(sb.toString().trim())
                    .setPositiveButton(android.R.string.ok, null)
                // 必要な DAT が無いときだけ、押すとサーバーから取る項目を出す
                if (missing.isNotEmpty()) {
                    dlg.setNeutralButton(R.string.check_dat_download) { _, _ -> downloadMissingDats(entry, missing) }
                }
                dlg.show()
            }
        }
    }

    /** ROM を調べる：足りない No-Intro の一覧をサーバーから取る（設定の取り込みと同じ流儀）。終わったら調べ直して結果を出し直す */
    private fun downloadMissingDats(entry: RomStore.RomEntry, systems: List<String>) {
        val ctx = applicationContext
        Toast.makeText(ctx, R.string.dat_downloading, Toast.LENGTH_SHORT).show()
        Thread {
            val added = runCatching { RomCheck.downloadDats(ctx, systems) }.getOrDefault(-1)
            runOnUiThread {
                if (isFinishing || isDestroyed) return@runOnUiThread
                if (added < 0) Toast.makeText(ctx, R.string.dat_download_failed, Toast.LENGTH_LONG).show()
                else Toast.makeText(ctx, getString(R.string.dat_imported, added, RomCheck.datCount(ctx)), Toast.LENGTH_LONG).show()
                // 取れたら項目が消えた結果に、取れなかったら項目が残った結果（もう一度押せる）になる
                checkRom(entry)
            }
        }.apply { isDaemon = true }.start()
    }

    private fun confirmDelete(entry: RomStore.RomEntry) {
        PadDialog(this)
            .setTitle(R.string.rom_delete)
            .setMessage(getString(if (entry.uri != null) R.string.rom_hide_confirm else R.string.rom_delete_confirm, entry.name))
            .setPositiveButton(R.string.rom_delete) { _, _ ->
                store.deleteRom(entry)
                RecentGamesWidget.refresh(applicationContext) // ウィジェットからも消す
                refresh()
            }
            .setNegativeButton(android.R.string.cancel, null)
            .show()
    }

    // ---------- 複数選択（シンプルな一覧だけ） ----------

    /** 複数選択を始める（右上のメニューの「複数選択」から）。上の帯に選んだ件数と操作を出す */
    private fun startSelectionMode() {
        if (selecting || boxMode() || cartMode()) return
        selecting = true
        selection.clear()
        adapter.notifyDataSetChanged()
        multiActionMode = startSupportActionMode(multiCallback)
        if (multiActionMode == null) { // 帯が出せなかったときは、選択モード自体をやめる
            selecting = false
            selection.clear()
            adapter.notifyDataSetChanged()
        }
    }

    /** 複数選択を終わる。帯の片付け（onDestroyActionMode）と二重になっても同じ結果になるよう、両方から呼べる形にしてある */
    private fun exitSelectionMode() {
        val mode = multiActionMode
        multiActionMode = null
        if (selecting) {
            selecting = false
            selection.clear()
            if (::adapter.isInitialized) adapter.notifyDataSetChanged()
        }
        mode?.finish()
    }

    /** 1 行の選択を切り替える（タップ・コントローラーの決定・X の共通処理）。帯の件数も合わせる */
    private fun toggleRowSelection(rom: RomStore.RomEntry) {
        if (!selection.remove(rom.name)) selection += rom.name
        adapter.notifyDataSetChanged()
        multiActionMode?.title = getString(R.string.multi_selected, selection.size)
        multiActionMode?.invalidate()
    }

    private val multiCallback = object : androidx.appcompat.view.ActionMode.Callback {
        override fun onCreateActionMode(mode: androidx.appcompat.view.ActionMode, menu: Menu): Boolean {
            mode.menuInflater.inflate(R.menu.multi_select, menu)
            mode.title = getString(R.string.multi_selected, selection.size)
            return true
        }

        override fun onPrepareActionMode(mode: androidx.appcompat.view.ActionMode, menu: Menu): Boolean {
            // 1 件も選んでいないときは、操作を選べなくする（件数の表示と中身が食い違わないように）
            val has = selection.isNotEmpty()
            for (i in 0 until menu.size()) menu.getItem(i).isEnabled = has
            return true
        }

        override fun onActionItemClicked(mode: androidx.appcompat.view.ActionMode, item: MenuItem): Boolean {
            val names = selection.toList()
            when (item.itemId) {
                R.id.multi_add_collection -> bulkPickCollection(names)
                R.id.multi_add_favorite -> bulkSetFavorite(names, true)
                R.id.multi_remove_favorite -> bulkSetFavorite(names, false)
                R.id.multi_delete -> bulkDelete(names)
                else -> return false
            }
            return true
        }

        override fun onDestroyActionMode(mode: androidx.appcompat.view.ActionMode) {
            if (multiActionMode === mode) multiActionMode = null
            if (selecting) {
                selecting = false
                selection.clear()
                if (::adapter.isInitialized) adapter.notifyDataSetChanged()
            }
        }
    }

    /** コントローラー用：START で出す、帯と同じ操作の一覧（帯へ十字キーで届かなくても操作できるように） */
    private fun showMultiActions() {
        val names = selection.toList()
        val items = arrayOf(
            getString(R.string.multi_add_collection),
            getString(R.string.multi_add_favorite),
            getString(R.string.multi_remove_favorite),
            getString(R.string.rom_delete),
            getString(R.string.multi_finish),
        )
        val d = PadDialog(this)
            .setTitle(getString(R.string.multi_selected, names.size))
            .setItems(items) { _, which ->
                when (which) {
                    0 -> bulkPickCollection(names)
                    1 -> bulkSetFavorite(names, true)
                    2 -> bulkSetFavorite(names, false)
                    3 -> bulkDelete(names)
                    else -> exitSelectionMode()
                }
            }
            .setNegativeButton(android.R.string.cancel, null)
            .show()
        d.setOnDismissListener { noteChildClosed() }
    }

    /** まとめてコレクションへ入れる。入れる先の選び方と保存は、個別メニューのコレクションと同じ（Library.setCollectionMember） */
    private fun bulkPickCollection(names: List<String>) {
        if (names.isEmpty()) { Toast.makeText(this, R.string.multi_none_selected, Toast.LENGTH_SHORT).show(); return }
        val cols = Library.collections(lib)
        val labels = ArrayList<String>()
        for (c in cols) labels += c.name
        labels += getString(R.string.collection_new)
        PadDialog(this)
            .setTitle(R.string.multi_add_collection)
            .setItems(labels.toTypedArray()) { _, which ->
                if (which < cols.size) {
                    for (n in names) Library.setCollectionMember(lib, cols[which].id, n, true)
                    Toast.makeText(this, getString(R.string.multi_added_collection, names.size, cols[which].name), Toast.LENGTH_SHORT).show()
                    exitSelectionMode()
                    refresh()
                } else {
                    // 新しいコレクションを作って、そのまま選んだ全部を入れる（作る画面は CollectionsUi と共用）
                    CollectionsUi.create(this, lib) { c ->
                        for (n in names) Library.setCollectionMember(lib, c.id, n, true)
                        Toast.makeText(this, getString(R.string.multi_added_collection, names.size, c.name), Toast.LENGTH_SHORT).show()
                        exitSelectionMode()
                        refresh()
                    }
                }
            }
            .setNegativeButton(android.R.string.cancel, null)
            .show()
    }

    /** まとめてお気に入りへ入れる／外す（個別メニューのお気に入りと同じ保存に書く） */
    private fun bulkSetFavorite(names: List<String>, on: Boolean) {
        if (names.isEmpty()) { Toast.makeText(this, R.string.multi_none_selected, Toast.LENGTH_SHORT).show(); return }
        for (n in names) Library.setFavorite(lib, n, on)
        RecentGamesWidget.refresh(applicationContext) // お気に入りモードのウィジェットへ反映
        exitSelectionMode()
        refresh()
    }

    /**
     * まとめて消す。確認は 1 回だけ（件数を出す。扱いは 1 件の削除と全く同じで、
     * 消す処理も 1 件と同じ store.deleteRom を選んだ全部に使う）
     */
    private fun bulkDelete(names: List<String>) {
        if (names.isEmpty()) { Toast.makeText(this, R.string.multi_none_selected, Toast.LENGTH_SHORT).show(); return }
        PadDialog(this)
            .setTitle(R.string.rom_delete)
            .setMessage(getString(R.string.multi_delete_confirm, names.size))
            .setPositiveButton(R.string.rom_delete) { _, _ ->
                val all = store.listRoms()
                for (n in names) all.firstOrNull { it.name == n }?.let { store.deleteRom(it) }
                RecentGamesWidget.refresh(applicationContext) // ウィジェットからも消す
                exitSelectionMode()
                refresh()
            }
            .setNegativeButton(android.R.string.cancel, null)
            .show()
    }

    private fun showAbout() {
        PadDialog(this)
            .setTitle(R.string.app_name)
            .setMessage(getString(R.string.about_text, BuildConfigInfo.versionName(this)) + "\n\n" + MenuKeys.deviceInfo() +
                (if (MenuKeys.isAynThor()) "（AYN Thor）" else ""))
            .setPositiveButton(android.R.string.ok, null)
            .show()
    }

    // ---------- 一覧 ----------

    private inner class RomAdapter : RecyclerView.Adapter<RomHolder>() {
        private val items = ArrayList<RomStore.RomEntry>()
        private val fmt = SimpleDateFormat("yyyy/M/d HH:mm", Locale.JAPAN)

        fun submit(list: List<RomStore.RomEntry>) {
            items.clear()
            items.addAll(list)
            notifyDataSetChanged()
        }

        fun itemAt(i: Int): RomStore.RomEntry? = items.getOrNull(i)

        /** 画像が届いた行だけ描き直す */
        fun itemsChanged(names: Collection<String>) {
            items.forEachIndexed { i, e -> if (e.name in names) notifyItemChanged(i, "art") }
        }

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int) =
            RomHolder(LayoutInflater.from(parent.context).inflate(R.layout.item_rom, parent, false))

        override fun getItemCount() = items.size

        override fun onBindViewHolder(h: RomHolder, position: Int) {
            val rom = items[position]
            h.title.text = (if (rom.name in Library.favorites(lib)) "★ " else "") + store.displayTitleNoExt(rom.name)
            // 新しく入ったゲームの印（このセッションだけ。Library.beginSession / noteSeen が対象を決める）
            val isNew = Library.isNew(rom.name)
            h.newBadge.visibility = if (isNew) View.VISIBLE else View.GONE
            if (isNew) h.newBadge.text = getString(R.string.badge_new)
            // 機種の印もタブの振り分けと同じくヘッダーで決める（拡張子と中身が食い違うと印とタブが食い違っていた）
            h.badge.text = when (Library.platformOf(store, rom)) {
                0 -> "GBA"
                1 -> "GBC"
                else -> "GB"
            }
            // 一覧の画像：ボックスアートがあればそれ（設定で画面写真を優先にもできる）
            val box = BoxArt.file(store, rom.name)
            val preferShot = GameConfig.globalPrefs(this@MainActivity).getString("listImage", "box") == "shot"
            val shot = store.thumbFile(rom.name)
            // シンプルなメニューはボックスアート（無ければ「無い」アイコン）。前回の画面は、設定で「画面写真」を選んだときだけ（v1.11.6）
            val thumb = if (preferShot && shot.exists()) shot else box
            val px = (88 * resources.displayMetrics.density).toInt()
            // 画像の読み込みは裏で（前は一覧を出すたびに画面の流れの中で読んでいて、表示が遅かった）
            h.thumb.tag = thumb.absolutePath
            val cached = BoxArt.thumbCached(thumb, px)
            val sameRow = h.thumb.getTag(R.id.title) == rom.name
            if (cached != null) { h.thumb.setImageBitmap(cached); h.thumb.setTag(R.id.thumb, thumb.absolutePath) }
            else if (!thumb.exists()) { if (!sameRow || h.thumb.drawable == null) h.thumb.setImageResource(R.drawable.ic_no_boxart) } // データベースに無いときは「無い」アイコン
            else {
                // 新しい画像が読めるまで今の絵を出したままにする（前は先に消していたので、
                // 並べ替えで行が入れ替わるたびに画像が一瞬空白になっていた）。
                // 読み終わったときに tag が合っていなければ、その絵は出さない（下の post で確認している）
                if (!thumbLoader.isShutdown) thumbLoader.execute {
                    val bmp = runCatching { BoxArt.thumb(thumb, px) }.getOrNull()
                    h.thumb.post {
                        if (h.thumb.tag != thumb.absolutePath) return@post
                        if (bmp != null) h.thumb.setImageBitmap(bmp) else h.thumb.setImageResource(R.drawable.ic_no_boxart)
                        h.thumb.setTag(R.id.thumb, thumb.absolutePath)
                    }
                }
            }
            h.thumb.setTag(R.id.title, rom.name)
            val played = store.lastPlayed(rom.name)
            val parts = mutableListOf<String>()
            parts += if (played > 0) getString(R.string.last_played, fmt.format(Date(played))) else getString(R.string.never_played)
            parts += getString(R.string.play_time, PlayTimeFormat.format(this@MainActivity, store.playTimeMs(rom.name)))
            parts += getString(R.string.play_count, store.playCount(rom.name))
            val patches = store.patchesFor(rom.name)
            if (patches.isNotEmpty()) parts += getString(R.string.patch_label, patches.joinToString("・") { store.patchDisplayName(it) })
            if (rom.uri != null) parts += getString(R.string.from_folder)
            h.sub.text = parts.joinToString("　")
            // 複数選択の間だけ、行の頭に印の欄を出す（普段は gone で、行の並びは今までと同じ）
            h.check.visibility = if (selecting) View.VISIBLE else View.GONE
            h.check.isChecked = rom.name in selection
            // 複数選択の間は、タップ（コントローラーの決定）で選択の切り替え。普段は従来どおり起動
            h.itemView.setOnClickListener { if (selecting) toggleRowSelection(rom) else launch(rom) }
            // 長押しは、そのゲームの個別設定を開く（どのメニューでも同じ SettingsActivity。
            // 並べ替えは設定の「並び変え」画面だけにした）。複数選択の間は選択の切り替えにする
            h.itemView.setOnLongClickListener {
                if (selecting) toggleRowSelection(rom) else openGameSettings(rom, SettingsActivity.ORIGIN_LIST)
                true
            }
        }
    }
}

class RomHolder(v: View) : RecyclerView.ViewHolder(v) {
    val check: android.widget.CheckBox = v.findViewById(R.id.select_check)
    val title: TextView = v.findViewById(R.id.title)
    val newBadge: TextView = v.findViewById(R.id.new_badge)
    val sub: TextView = v.findViewById(R.id.sub)
    val badge: TextView = v.findViewById(R.id.badge)
    val thumb: ImageView = v.findViewById(R.id.thumb)
}

/** バージョン名の取得（BuildConfig を使わずに済ませる） */
object BuildConfigInfo {
    fun versionName(activity: AppCompatActivity): String =
        runCatching { activity.packageManager.getPackageInfo(activity.packageName, 0).versionName }.getOrNull() ?: ""
}
