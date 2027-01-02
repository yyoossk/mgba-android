package com.mgba.emulator

import android.view.KeyEvent
import android.view.MotionEvent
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
import kotlin.math.min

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
                val cols = Library.collections(lib)
                if (collectionsMode()) {
                    // コレクションモードでは、コレクションの並びを前後に回す
                    normalizeListColTab()
                    val ids = cols.map { it.id }
                    val k = ids.indexOf(listColTab).coerceAtLeast(0)
                    listColTab = ids[(k + if (next) 1 else ids.size - 1) % ids.size]
                } else {
                    val k = LIST_TABS.indexOf(listTab).coerceAtLeast(0)
                    listTab = LIST_TABS[(k + if (next) 1 else LIST_TABS.size - 1) % LIST_TABS.size]
                }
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

    /** 前回 setupPlatformTabs で作ったタブの並び（鍵の並び。同じなら作り直さない） */
    private var builtTabKeys: List<String>? = null

    /**
     * タブの並びを包む横スクロールの入れ物（それ以外は null）。
     * 並びは onCreate で常に包む。タブが帯に収まらない画面（狭い窓・コレクション
     * モードなど）では、文字を縮めたり折り返したりせず、並びをスクロールさせる。
     * 収まっているときは入れ物の幅＝並びの幅になり、見た目は変わらない
     */
    private var tabScroll: android.widget.HorizontalScrollView? = null

    /**
     * 正方形に近い画面での一覧の行の倍率を決める。
     * 見える範囲は「窓の高さ − 帯の高さ」で、標準の行の高さは item_rom を
     * 実際に測って決める（文字の大きさ設定などで変わっても追従する）。
     * [SquareUi.LIST_FIT_ROWS] 本が収まる倍率を上限とし、標準より大きくは
     * しない（倍率は 1.0 以下）。測れない場合は 1.0（標準）。
     */
    private fun computeSquareRowScale(): Float {
        val dm = resources.displayMetrics
        val bandPx = (SquareUi.BAND_UNITS * SquareUi.unitPx(dm.widthPixels, dm.heightPixels)).toInt()
        val viewportPx = dm.heightPixels - bandPx
        val probe = LayoutInflater.from(this).inflate(R.layout.item_rom, null)
        probe.measure(
            View.MeasureSpec.makeMeasureSpec(dm.widthPixels, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED))
        val standardPx = probe.measuredHeight
        if (viewportPx <= 0 || standardPx <= 0) return 1f
        return min(1f, (viewportPx / SquareUi.LIST_FIT_ROWS.toFloat()) / standardPx)
    }

    /**
     * タブの並びを横スクロールできる入れ物で包む（onCreate で最初の
     * setupPlatformTabs より前に 1 回だけ呼ぶ。コレクションモードでは
     * setupPlatformTabs からも呼ばれるが、包み済みなら何もしない）。
     * 入れ物の置き方（幅なり・高さいっぱい・真ん中寄せ）は、包む前の並びの
     * レイアウト指定をそのまま引き継ぐので、収まっているときの見た目は変わらない。
     */
    private fun wrapPlatformTabs() {
        if (tabScroll != null) return
        val row = findViewById<android.widget.LinearLayout>(R.id.platformTabs) ?: return
        val parent = row.parent as? ViewGroup ?: return
        val idx = parent.indexOfChild(row)
        val oldLp = row.layoutParams as? androidx.appcompat.widget.Toolbar.LayoutParams
        parent.removeView(row)
        val hsv = android.widget.HorizontalScrollView(this).apply {
            isHorizontalScrollBarEnabled = false
            overScrollMode = View.OVER_SCROLL_NEVER
        }
        hsv.layoutParams = androidx.appcompat.widget.Toolbar.LayoutParams(
            ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.MATCH_PARENT
        ).apply { gravity = oldLp?.gravity ?: android.view.Gravity.CENTER }
        row.layoutParams = android.widget.FrameLayout.LayoutParams(
            ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.MATCH_PARENT)
        hsv.addView(row)
        parent.addView(hsv, idx)
        tabScroll = hsv
        // 並びや入れ物の大きさが決まるたびに、選択中のタブが見える位置へ寄せる。
        // 選択で太字になるとタブの幅が変わるため、post の遅延だけでは古い幅で
        // 計算してしまう。レイアウトの直後に必ず効くよう、こちらも用意する
        val listener = View.OnLayoutChangeListener { _, _, _, _, _, _, _, _, _ ->
            updateTabScrollEndGap()
            scrollSelectedTabIntoView()
        }
        row.addOnLayoutChangeListener(listener)
        hsv.addOnLayoutChangeListener(listener)
    }

    /**
     * タブの並びが帯に収まらず横スクロールになるときだけ、スクロールの
     * 見える範囲の右端をバッテリーの手前で止める。入れ物の右に、タブの
     * 左右の余白と同じ幅の詰め物を入れると、文字はバッテリーに届く前に
     * 切れる（カートリッジ側で棚のタブ領域がバッテリーの手前で終わる形と
     * 同じ）。並びが収まっているときは詰め物を入れないので、そのときの
     * 見た目は一切変わらない。詰め物の幅は buildTabs のタブの余白と同じ式。
     */
    private fun updateTabScrollEndGap() {
        val hsv = tabScroll ?: return
        val row = findViewById<android.widget.LinearLayout>(R.id.platformTabs) ?: return
        val dm = resources.displayMetrics
        val gap = if (squareUi) {
            (SquareUi.TAB_PAD_UNITS * SquareUi.unitPx(dm.widthPixels, dm.heightPixels)).toInt()
        } else {
            (10f * dm.density).toInt()
        }
        val target = if (row.width > hsv.width - hsv.paddingRight) gap else 0
        if (hsv.paddingRight != target) {
            hsv.setPadding(hsv.paddingLeft, hsv.paddingTop, target, hsv.paddingBottom)
        }
    }

    /** 選択中のタブがスクロールの見える範囲に全部入るよう寄せる（即時実行） */
    private fun scrollSelectedTabIntoView() {
        val hsv = tabScroll ?: return
        val row = findViewById<android.widget.LinearLayout>(R.id.platformTabs) ?: return
        val current = if (boxMode() && ::boxMenu.isInitialized) boxMenu.currentTabKey() else currentListTabKey()
        // 見える幅は、右の詰め物（updateTabScrollEndGap）を除いた分
        val w = hsv.width - hsv.paddingRight
        if (w <= 0) return
        for (i in 0 until row.childCount) {
            val v = row.getChildAt(i)
            if (v.tag != current) continue
            val l = v.left
            val r = v.right
            val sx = hsv.scrollX
            if (r - sx > w) hsv.scrollTo(r - w, 0)
            else if (l - sx < 0) hsv.scrollTo(l, 0)
            break
        }
    }

    /**
     * 選択中のタブが見える位置へ寄せる予約（スクロールの入れ物で包んであるときだけ）。
     * 入口と選択のたびに updatePlatformTabs から呼ばれる。レイアウトが変わる
     * 場合は wrapPlatformTabs のレイアウト監視でも寄せる。
     */
    private fun ensureSelectedTabVisible() {
        val hsv = tabScroll ?: return
        hsv.post { scrollSelectedTabIntoView() }
    }

    /** 上の帯の真ん中の絞り込み（タップで選ぶ。選んでいるものは太字・下線）。
     * 表記は略称ではなく正式名称（すべて／お気に入り／ゲームボーイ／ゲームボーイカラー／ゲームボーイアドバンス）。
     * 「お気に入り」は、お気に入りが 1 件以上あるときだけ「すべて」の次に出る。
     * コレクションモード（Library.collectionsTabMode が真）のときは：標準のタブは全部出さず、
     * コレクション名だけを並べ、選んだコレクションの所属だけで絞り込む（全メニュー共通）。
     * 歯車が「絞り込まない」のときは、コレクションがあっても標準のタブを出す */
    private fun setupPlatformTabs() {
        val row = findViewById<android.widget.LinearLayout>(R.id.platformTabs) ?: return
        val cols = Library.collections(lib)
        val keys: List<String>
        val labels: List<String>
        if (collectionsMode()) {
            // コレクションモードでは、並びが帯に収まらないときのためにスクロールの
            // 入れ物で包む（どの端末でも。文字は縮めない）
            if (tabScroll == null) wrapPlatformTabs()
            keys = cols.map { colTabKey(it.id) }
            labels = cols.map { it.name }
        } else {
            val tabs = LIST_TABS
            keys = tabs.map { stdTabKey(it) }
            labels = tabs.map { t -> getString(when (t) { FAV_TAB -> R.string.boxmenu_tab_fav; 2 -> R.string.boxmenu_tab_gb; 1 -> R.string.boxmenu_tab_gbc; 0 -> R.string.boxmenu_tab_gba; else -> R.string.boxmenu_tab_all }) }
        }
        // 並びが前回と同じなら部品はそのまま（検索のたびに refresh 経由で呼ばれ、
        // そのたびに全部作り直していた）。選択の見た目だけ合わせ直す
        if (builtTabKeys == keys && row.childCount == keys.size) { updatePlatformTabs(); return }
        builtTabKeys = keys
        row.removeAllViews()
        // 正方形に近い画面では、タブの文字と余白をカートリッジ側（棚）とピクセルで
        // 同じ大きさにする（単位→ピクセルの換算は SquareUi.unitPx で棚と同じ式。
        // 720×720 の窓では文字 18px・余白 12px）。文字は縮めない。
        // 並びが帯に収まらないときは、並びごと横スクロールにする
        // （onCreate で wrapPlatformTabs がスクロールの入れ物で包む。
        // 選択中のタブは updatePlatformTabs 経由で必ず見える位置へ寄せる）
        var tabTextPx = 0f // 0 のときは従来の sp 指定（15sp）
        var tabPadPx = -1 // -1 のときは従来の dp 指定（10dp）
        if (squareUi) {
            val dm = resources.displayMetrics
            val u = SquareUi.unitPx(dm.widthPixels, dm.heightPixels)
            tabTextPx = SquareUi.TAB_FONT_UNITS * u
            tabPadPx = (SquareUi.TAB_PAD_UNITS * u).toInt()
        }
        val pad = if (tabPadPx >= 0) tabPadPx else (10f * resources.displayMetrics.density).toInt()
        for (i in keys.indices) {
            val key = keys[i]
            row.addView(TextView(this).apply {
                text = labels[i]
                tag = key
                if (tabTextPx > 0f) setTextSize(android.util.TypedValue.COMPLEX_UNIT_PX, tabTextPx) else textSize = 15f
                gravity = android.view.Gravity.CENTER
                setPadding(pad, 0, pad, 0)
                isClickable = true
                isFocusable = false // コントローラーの上下左右は一覧のほうに使う（切り替えは L・R ボタン）
                setOnClickListener {
                    if (boxMode()) {
                        // ボックス表示のときは、タブはボックス側の絞り込みを切り替える
                        // （帯は共通でも、絞り込みの持ち主は表示中のメニュー側）
                        if (::boxMenu.isInitialized) boxMenu.selectTabKey(key)
                        updatePlatformTabs()
                    } else if (key.startsWith("col:")) {
                        val id = key.substring(4)
                        if (listColTab != id) {
                            listColTab = id
                            refresh()
                            updatePlatformTabs()
                        }
                    } else {
                        val t = key.substring(4).toInt()
                        if (listTab != t) {
                            listTab = t
                            refresh()
                            updatePlatformTabs()
                        }
                    }
                }
            }, android.widget.LinearLayout.LayoutParams(android.view.ViewGroup.LayoutParams.WRAP_CONTENT, android.view.ViewGroup.LayoutParams.MATCH_PARENT))
        }
        updatePlatformTabs()
    }

    private fun updatePlatformTabs() {
        val row = findViewById<android.widget.LinearLayout>(R.id.platformTabs) ?: return
        // 選択中の印は、表示中のメニューの絞り込みに合わせる（ボックス表示ではボックス側のタブ）
        val current = if (boxMode() && ::boxMenu.isInitialized) boxMenu.currentTabKey() else currentListTabKey()
        for (i in 0 until row.childCount) {
            val v = row.getChildAt(i) as? TextView ?: continue
            val on = v.tag == current
            v.setTypeface(null, if (on) android.graphics.Typeface.BOLD else android.graphics.Typeface.NORMAL)
            v.paintFlags = if (on) v.paintFlags or android.graphics.Paint.UNDERLINE_TEXT_FLAG else v.paintFlags and android.graphics.Paint.UNDERLINE_TEXT_FLAG.inv()
            v.alpha = if (on) 1f else 0.6f
        }
        // スクロールに包んであるときは、選択中のタブを見える位置へ
        ensureSelectedTabVisible()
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
    /** コレクションモードで選んでいるコレクションの id（コレクションが 1 つ以上あるときだけ意味がある） */
    private var listColTab: String? = null
    /** コレクションの絞り込みの保存キー（KEY_LIST_TAB と同じ扱い） */
    private val KEY_LIST_COL_TAB = "listColTab"
    /** 作り直されて戻ってきたとき、最初の refresh で起動したゲームの行まで戻す印 */
    private var pendingListScrollRestore = false
    /** お気に入りの絞り込み（Library.platformOf では使わない値） */
    private val FAV_TAB = 3
    /** 絞り込みの並び。お気に入りが 1 件以上あるときだけ「お気に入り」が「すべて」の次に入る */
    private val LIST_TABS: List<Int>
        get() = if (Library.favorites(lib).isEmpty()) listOf(-1, 2, 1, 0) else listOf(-1, FAV_TAB, 2, 1, 0)

    /**
     * コレクションモード（タブがコレクション名だけになる）が効いているか。
     * 正は Library.collectionsTabMode：コレクションがあり、かつ歯車の
     * 「コレクションで絞り込む」で特定のコレクションが選ばれているときだけ。
     * 「絞り込まない」のときは、コレクションがあっても標準のタブを出す
     */
    private fun collectionsMode(): Boolean = Library.collectionsTabMode(lib)

    /** タブの鍵（タブの並びと選択の識別子。標準は "std:<番号>"、コレクションは "col:<id>") */
    private fun stdTabKey(t: Int) = "std:$t"
    private fun colTabKey(id: String) = "col:$id"

    /**
     * シンプルな一覧で今選んでいるタブの鍵。コレクションモードでは選んでいる
     * コレクション（消えていたら先頭のコレクション）の鍵、それ以外は listTab の鍵
     */
    private fun currentListTabKey(): String {
        val cols = Library.collections(lib)
        if (collectionsMode()) {
            val id = listColTab?.takeIf { cid -> cols.any { it.id == cid } } ?: cols.first().id
            return colTabKey(id)
        }
        return stdTabKey(listTab)
    }

    /** 選んでいるコレクションを有効な値にそろえる（消えていたら先頭のコレクションにする） */
    private fun normalizeListColTab() {
        val cols = Library.collections(lib)
        if (cols.isEmpty()) return
        if (listColTab == null || cols.none { it.id == listColTab }) listColTab = cols.first().id
    }


    private lateinit var store: RomStore

    /** 起動時に beginSession 用に作った一覧（最初の refresh がそのまま使う。前は beginSession と refresh で一覧を 2 回作っていた） */
    private var startupRoms: List<RomStore.RomEntry>? = null
    /** ライブラリ表示中の 2 つ目の画面のパネル（再開／同期／更新）。前面に出ている間だけ出す */
    private var libraryPanel: LibrarySecondPanel? = null

    /** パネルの同期の進み具合の聞き手（SyncProgress の変化でパネルと一覧の同期中の帯を作り直す） */
    private val panelSyncListener: () -> Unit = { libraryPanel?.refreshContent(); refreshSyncBar() }

    /** パネルの接続テストの状態（テストは RelayPicker が裏で測り、結果はここへ戻す） */
    private var netTesting = false
    private var netTestResultText: String? = null
    private var netTestResultOk = false

    companion object {
        /** パネルのクイック設定のプラットフォーム出し分け（設定画面 GameSettingsFragment の GBA_ONLY と同じ集合） */
        private val PANEL_GBA_ONLY = setOf("saveType", "rtcForce", "saveConvert", "hwRumble", "hwTilt", "hwGyro", "hwLight", "gbPlayer", "lightMode",
            "battlechip", "battlechipFlavor", "dolphinHost", "dolphinSearch", "audioHle", "vbaBugCompat", "mirroring", "idleLoop", "flashId",
            "romPad", "gbaPrefetch", "gbaRamInit", "rtcTzFix", "gbaGpioDevice", "romFlashIntel", "saveTiming", "wirelessAdapter")
        /** パネルのクイック設定のプラットフォーム出し分け（設定画面 GameSettingsFragment の GB_ONLY と同じ集合） */
        private val PANEL_GB_ONLY = setOf("gbModel", "sgbBorders", "gbColors", "gbPalette", "gbMbc", "gbSramMax", "gbRamInit", "noHaltBug", "rtcAlign",
            "barcodeBoy", "turboFile", "turboFileCard", "turboFileProtect", "dmg07", "fullChanger", "printer", "mobileAdapter")

        /**
         * ゲーム起動時の下画面の引き継ぎの持ち主（このプロセス内だけ）。
         * 起動の入口（startEmulator）が登録し、ゲーム画面（EmulatorActivity）が
         * 自分のパネルを出したら completePanelHandover で閉じてもらう。
         * 先に閉じると、読み込みが終わるまで下画面が空白になるための作り替え
         * （作ってから壊す順序）。一覧が前面に戻れば引き継ぎは取り消される
         */
        @Volatile var panelHandoverOwner: MainActivity? = null

        /** ゲーム側のパネルが出た：引き継ぎ中のライブラリパネルを閉じる（登録が無ければ何もしない） */
        fun completePanelHandover() {
            val owner = panelHandoverOwner ?: return
            panelHandoverOwner = null
            owner.dismissLibraryPanel()
        }
    }
    /** バッテリー残量の表示（全てのメニューで共用。一覧ではツールバー、ボックス表示では右下に置く） */
    private var batteryView: BatteryView? = null
    // 項目3：新しい版の裏ダウンロードの帯（進み具合とキャンセル）
    private var updateBar: View? = null
    private var updateBarText: TextView? = null
    private var updateBarProgress: android.widget.ProgressBar? = null
    // 同期中の帯（上画面の一覧側にも、下画面パネルと同じ同期中の状態を出す）
    private var syncBar: View? = null
    private var syncBarText: TextView? = null
    private val updateBgListener: () -> Unit = { refreshUpdateBar(); libraryPanel?.refreshContent() }
    // ライブラリのパネル：アップデートボードの「前回の確認」を、チェックのたびにその場で直す（設定の行と同じ聞き手）
    private val panelCheckListener: () -> Unit = { libraryPanel?.refreshContent() }
    private lateinit var adapter: RomAdapter
    private lateinit var empty: TextView

    /**
     * シンプルな一覧の長押し判定（指）。
     * 行の標準の長押し（setOnLongClickListener）は使わない。理由は2つ:
     * (1) 旧接続先は「このゲームの設定」画面で、個別メニュー（showRomMenu）ではなかった。
     *     ボックスとカートリッジの長押しは個別メニューを開くのに、一覧だけ違っていたため、
     *     長押ししても個別メニューは決して開かなかった。
     * (2) 標準の判定は、指の微振れで一覧が送られ始めると ACTION_CANCEL で取り消される。
     *     BoxMenuView が自前の判定に替えたのと同じ失敗（実機で長押しが成立しない）。
     * ここでは BoxMenuView と同じ考え方にする: 押した場所から保持半径（32dp）の中で
     * システムの長押し時間だけ止まったら長押し成立とし、成立後は残りの指の動きを
     * こちらで受けて、離したときのタップ（起動）にしない。
     * 複数選択の間は、従来の長押しと同じく選択の切り替えにする。
     */
    private val listLongPress = object : RecyclerView.OnItemTouchListener {
        private val handler = android.os.Handler(android.os.Looper.getMainLooper())
        private var downRv: RecyclerView? = null
        private var downView: View? = null
        private var downX = 0f
        private var downY = 0f
        private var fired = false
        private val holdRadiusPx: Float get() = 32f * resources.displayMetrics.density
        private val fire = Runnable {
            val v = downView ?: return@Runnable
            val r = downRv ?: return@Runnable
            val pos = r.getChildAdapterPosition(v)
            if (pos == RecyclerView.NO_POSITION) return@Runnable
            val rom = adapter.itemAt(pos) ?: return@Runnable
            fired = true
            if (selecting) toggleRowSelection(rom) else showRomMenu(rom, SettingsActivity.ORIGIN_LIST)
        }

        private fun cancelTimer() { handler.removeCallbacks(fire) }

        private fun reset() {
            cancelTimer()
            fired = false
            downView = null
            downRv = null
        }

        private fun movedFar(e: MotionEvent): Boolean =
            kotlin.math.hypot(e.x - downX, e.y - downY) > holdRadiusPx

        override fun onInterceptTouchEvent(rv: RecyclerView, e: MotionEvent): Boolean {
            when (e.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    reset()
                    downRv = rv
                    downX = e.x
                    downY = e.y
                    downView = rv.findChildViewUnder(e.x, e.y)
                    if (downView != null) {
                        handler.postDelayed(fire, android.view.ViewConfiguration.getLongPressTimeout().toLong())
                    }
                }
                MotionEvent.ACTION_POINTER_DOWN -> cancelTimer()
                MotionEvent.ACTION_MOVE -> if (!fired && downView != null && movedFar(e)) cancelTimer()
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    val was = fired
                    reset()
                    if (was) return true // 長押し成立後の離しは、タップ（起動）にしない
                }
            }
            return fired
        }

        override fun onTouchEvent(rv: RecyclerView, e: MotionEvent) {
            // 一覧が送りを受け持った後（スクロール中）も、同じ指の残りを追う
            when (e.actionMasked) {
                MotionEvent.ACTION_MOVE -> if (!fired && downView != null && movedFar(e)) cancelTimer()
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> reset()
            }
        }

        override fun onRequestDisallowInterceptTouchEvent(disallow: Boolean) {}
    }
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
                if (ok) { adapter.notifyDataSetChanged(); boxMenu.refreshArt(); RecentGamesWidget.refresh(applicationContext) }
            }
        }
    }

    /** 歯車メニューの「スキン」から読み込む（設定画面の shellImport・shellImportFolder と同じ） */
    private val pickShellFileMenu = registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) SkinMenu.import(this, { ShellImport.importFile(it, uri) })
    }
    private val pickShellFolderMenu = registerForActivityResult(ActivityResultContracts.OpenDocumentTree()) { uri ->
        if (uri != null) SkinMenu.import(this, { ShellImport.importFolder(it, uri) })
    }

    /** 個別メニューの「セーブデータ」の直接取り込み（ファイル選びの結果は SaveDataUi へ渡す） */
    private var pendingSaveData: SaveDataUi? = null
    private val pickSaveDirectMenu = registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        val ui = pendingSaveData
        pendingSaveData = null
        if (uri != null) ui?.onDirectPicked(uri)
    }

    private val pickRoms = registerForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { uris ->
        if (uris.isNotEmpty()) importRoms(uris)
    }
    private var query = ""
    /** 作り直しのときに探す言葉を戻すための、保存束の鍵 */
    private val STATE_QUERY = "mainQuery"
    /** 作り直しのときに複数選択を戻すための、保存束の鍵 */
    private val STATE_SELECTING = "mainSelecting"
    private val STATE_SELECTION = "mainSelection"
    /** 作り直しのときに書き出しの選択（ステートも含めるか）を戻すための、保存束の鍵 */
    private val STATE_EXPORT_WITH_STATES = "mainExportWithStates"
    /** 作り直しで戻ってきた複数選択（最初の onResume で 1 回だけ使い、選択モードへ入り直す） */
    private var restoreSelection: ArrayList<String>? = null
    /** ツールバーの検索欄（下画面パネルの検索ページと状態を共用するため） */
    private var searchViewRef: androidx.appcompat.widget.SearchView? = null
    /** 一覧のフォーカスの変化をパネルへ伝える聞き手（セーブ管理・メモの対象を合わせる） */
    private val listFocusListener = android.view.ViewTreeObserver.OnGlobalFocusChangeListener { _, _ -> libraryPanel?.refreshContent() }
    private val lib by lazy { Library.prefs(this) }

    /**
     * 複数選択モード（シンプルな一覧だけ）。選択はゲームの実体の鍵（selKey。場所を含む）
     * の集合で持つ。名前だけで持つと、別フォルダにある同名のゲームを取り違える
     * （片方を選んだつもりで両方に印が付く、削除が最初の 1 件だけに効く、等）。
     * 選択は refresh では終わらない（再開や作り直しで黙って消えないように）。
     * 鍵が実体に結びついているので、並びや絞り込みが変わっても別のゲームに効くことはなく、
     * 消えたゲームの分は refresh の掃除で落とす
     */
    private var selecting = false
    private val selection = LinkedHashSet<String>()

    /** 複数選択でゲームを区別する鍵（場所を含む。同名でも置き場所が違えば別の鍵になる） */
    private fun selKey(e: RomStore.RomEntry): String =
        e.file?.let { "f:" + it.absolutePath } ?: e.uri?.let { "u:" + it.toString() } ?: ("n:" + e.name)

    /** 今選んでいるゲームの実体（帯・コントローラー用一覧の写し。消えたゲームは含まない） */
    private fun selectedEntries(): List<RomStore.RomEntry> {
        if (selection.isEmpty()) return emptyList()
        val byKey = HashMap<String, RomStore.RomEntry>()
        for (e in store.listRoms()) byKey[selKey(e)] = e
        return selection.mapNotNull { byKey[it] }
    }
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
        if (uri != null) {
            // ファイルを選んでいる間にゲームが始まっていたら戻さない（選ぶ前の確認と同じ歯止め。
            // 実行中のゲームは電池セーブをメモリに持ち、終わるときに書き戻すため、
            // その間に戻すと戻した分が黙って上書きされる）
            if (EmulatorActivity.anyGameRunning(applicationContext)) {
                Toast.makeText(this, R.string.asb_running, Toast.LENGTH_LONG).show()
            } else io.execute {
                val r = SaveBackup.import(this, uri)
                runOnUiThread {
                    // 途中までしか戻らなかったときは、その旨の文にする（成功と取り違えないように）
                    Toast.makeText(this, SaveBackup.importMessage(this, r), Toast.LENGTH_LONG).show()
                    refresh()
                }
            }
        }
    }

    private var searchMenuHooked = false

    /**
     * 「探す」の文字をタブの文字と同じ大きさにする（正方形に近い画面だけ。それ以外では何もしない）。
     * 検索の項目（menu/main.xml）はアイコンが無く、ツールバーでは題字の文字ボタン
     * （ActionMenuItemView）として出る。その文字は既定で 14sp になり、正方形向けに
     * 棚と揃えたタブの文字（24 単位。720×720 の窓では 18px）より大きくなってしまうため、
     * タブと同じピクセル大きさに合わせる。広がった検索欄の文字は onCreateOptionsMenu 側で合わせる。
     * メニューの部品は表示や作り直しのたびに作られるため、配置のたびに呼ばれる前提で、
     * 既に合っているときは何もしない（無限に配置し直さないため）。
     */
    private fun alignSearchItemTextSize() {
        if (!squareUi) return
        val toolbar = findViewById<com.google.android.material.appbar.MaterialToolbar>(R.id.toolbar) ?: return
        val dm = resources.displayMetrics
        val px = SquareUi.TAB_FONT_UNITS * SquareUi.unitPx(dm.widthPixels, dm.heightPixels)
        fun walk(v: android.view.View) {
            if (v is androidx.appcompat.view.menu.ActionMenuItemView && v.itemData?.itemId == R.id.action_search) {
                if (v.textSize != px) v.setTextSize(android.util.TypedValue.COMPLEX_UNIT_PX, px)
            }
            if (v is androidx.appcompat.widget.ActionMenuView && !searchMenuHooked) {
                searchMenuHooked = true
                v.addOnLayoutChangeListener { _, _, _, _, _, _, _, _, _ -> alignSearchItemTextSize() }
            }
            if (v is android.view.ViewGroup) for (i in 0 until v.childCount) walk(v.getChildAt(i))
        }
        walk(toolbar)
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
    private fun gearOverflowIcon(): Drawable = gearOverflowDrawable(this, squareUi)

    /** 正方形に近い画面か（SquareUi）。帯・タブ・歯車・バッテリー・一覧の行の
     * 大きさを決める判定で、onCreate で 1 回だけ決める（この画面は向き・大きさの
     * 変化で作り直されるため） */
    private var squareUi = false

    /**
     * 正方形に近い画面での一覧の行の倍率（1.0 = 標準の大きさ）。
     * 帯の下の見える範囲に [SquareUi.LIST_FIT_ROWS] 本が必ず収まるよう、
     * 標準の行では入り切らない場合だけ 1.0 未満になる（onCreate で決める）。
     * 正方形でない画面では常に 1.0。
     */
    private var squareRowScale = 1f

    /**
     * 利用者データの保存場所を移動した場合だけ、その知らせを出す（移動していない
     * ときは何も出さない）。移動そのものは起動時（App）に裏で行われ、移動先の
     * パスが控えられているときだけここで 1 回出す。
     */
    private fun showUserDataMovedNotice() {
        // ダイアログ4件（競合・名前変更候補・失敗・成功）と同じ門番：棚が開いて
        // いる間と起動ゲート完了前は出さない。ここで門番を掛けるのは、控えを
        // 取り出す前に止めるため（takeMovedNotice は取り出すと消える1回きりの
        // 控えなので、門番で止めたときは消費せず、棚から戻った後の onResume 等
        // で改めて出す）
        if (cart3dOpen || startupPending) return
        val path = UserData.takeMovedNotice(this) ?: return
        PadDialog(this)
            .setTitle(R.string.userdata_moved_title)
            .setMessage(getString(R.string.userdata_moved_body, path))
            .setPositiveButton(android.R.string.ok, null)
            .show()
    }

    /**
     * 上の帯の地を画面幅いっぱいに広げ、中身の位置は従来と全く同じに保つ。
     * 以前は土台（CoordinatorLayout）の fitsSystemWindows が、システムの余白
     * （上＝ステータスバー、横向きでは左＝画面の切り欠き・右＝ナビゲーション
     * バー、下＝ナビゲーションバー）を内容全体の余白として効かせていたため、
     * 横向きでは帯の地（AppBarLayout の背景）が左右の余白の分だけ短くなって
     * いた。窓を端まで使う形に変え、余白は部品ごとに振り分ける：上は土台の
     * 余白で受ける（帯の開始位置は従来どおりバーの下で、その上の地の色も
     * 従来どおり）、帯は左右の余白を内側の余白として受けて地だけ幅いっぱいに
     * 広げ、一覧・ボックス表示・追加ボタン・空表示は左右と下の余白を自前の
     * 余白／縁として受け、中身の位置を従来と一致させる。
     */
    private fun setupBandInsets() {
        val root = findViewById<View>(R.id.list).parent as ViewGroup
        val appBar = findViewById<View>(R.id.toolbar).parent as View
        val list = findViewById<RecyclerView>(R.id.list)
        val box = findViewById<View>(R.id.box_menu)
        val fab = findViewById<View>(R.id.add)
        val empty = findViewById<View>(R.id.empty)
        val baseListBottom = list.paddingBottom
        val fabLp = fab.layoutParams as ViewGroup.MarginLayoutParams
        val baseFabEnd = fabLp.marginEnd
        val baseFabBottom = fabLp.bottomMargin
        androidx.core.view.ViewCompat.setOnApplyWindowInsetsListener(root) { _, insets ->
            val ins = insets.getInsets(
                androidx.core.view.WindowInsetsCompat.Type.systemBars() or
                    androidx.core.view.WindowInsetsCompat.Type.displayCutout())
            root.setPadding(0, ins.top, 0, 0)
            appBar.setPadding(ins.left, 0, ins.right, 0)
            list.setPadding(ins.left, list.paddingTop, ins.right, baseListBottom + ins.bottom)
            // 左右の縁は物理方向で合わせる（余白は画面の端からの量なので、
            // 右から読む言語でも端と余白の対応が入れ替わらないように）
            (box.layoutParams as ViewGroup.MarginLayoutParams).let { lp ->
                lp.leftMargin = ins.left
                lp.rightMargin = ins.right
                lp.bottomMargin = ins.bottom
                box.layoutParams = lp
            }
            (empty.layoutParams as ViewGroup.MarginLayoutParams).let { lp ->
                lp.leftMargin = ins.left
                lp.rightMargin = ins.right
                empty.layoutParams = lp
            }
            // 追加ボタンは末端（end）寄せ：末端が物理のどちら側かは文字の
            // 方向で決まるため、その側の余白を足す
            val fabInset = if (fab.layoutDirection == View.LAYOUT_DIRECTION_RTL) ins.left else ins.right
            fabLp.marginEnd = baseFabEnd + fabInset
            fabLp.bottomMargin = baseFabBottom + ins.bottom
            fab.layoutParams = fabLp
            insets
        }
        androidx.core.view.ViewCompat.requestApplyInsets(root)
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        OledBlack.apply(this) // 有機EL の本当の黒（夜の面だけ・setContentView より前）
        // カートモードでは、棚（黒い画面）が開くまでの窓の背景も棚と同じ黒にする
        // （テーマの開始窓だけでなく、初回フレーム後の無地窓も色をそろえる）
        if (cartMode()) window.setBackgroundDrawable(android.graphics.drawable.ColorDrawable(Color.BLACK))
        // 窓は端まで使う（帯の地を幅いっぱいに広げるため）。システムの余白の
        // 振り分けは setupBandInsets が引き取る
        androidx.core.view.WindowCompat.setDecorFitsSystemWindows(window, false)
        setContentView(R.layout.activity_main)
        setupBandInsets()
        showUserDataMovedNotice()
        squareUi = SquareUi.isNearSquare(this)
        setSupportActionBar(findViewById(R.id.toolbar))
        if (squareUi) {
            // 正方形に近い画面では上の帯の高さをカートリッジ側（棚）とピクセルで
            // 同じにする（89.6 単位 × u。720×720 の窓では 67px。換算は棚の
            // 配置と同じ式 SquareUi.unitPx）
            val toolbar = findViewById<com.google.android.material.appbar.MaterialToolbar>(R.id.toolbar)
            val lp = toolbar.layoutParams
            val dm = resources.displayMetrics
            lp.height = (SquareUi.BAND_UNITS * SquareUi.unitPx(dm.widthPixels, dm.heightPixels)).toInt()
            toolbar.layoutParams = lp
            // 一覧の行の倍率を決める（帯の高さが決まった後でないと見える範囲が分からない）
            squareRowScale = computeSquareRowScale()
        }
        // タブの並びは全ての画面で横スクロールの入れ物で包む（最初の
        // setupPlatformTabs より前）。帯に収まらないとき、並びが残り幅を
        // 全部取ってバッテリーが幅 0 になったり、末尾のタブが折り返したり
        // しないようにするため（placeBattery のバッテリー先行測定と対）。
        // 収まっている画面では見た目は変わらない
        wrapPlatformTabs()
        // 右上のメニューボタンは、ボックス／カートリッジの歯車と同じ見た目にする（システム既定の ︙ は使わない）
        findViewById<com.google.android.material.appbar.MaterialToolbar>(R.id.toolbar).overflowIcon = gearOverflowIcon()
        if (squareUi) {
            // 「探す」の文字をタブの文字と同じ大きさに保つ（メニューの部品は表示や
            // 作り直しのたびに作られるため、ツールバーの配置のたびに合わせ直す）
            findViewById<com.google.android.material.appbar.MaterialToolbar>(R.id.toolbar)
                .addOnLayoutChangeListener { _, _, _, _, _, _, _, _, _ -> alignSearchItemTextSize() }
        }
        // 項目3：裏ダウンロードの帯。普段は gone で、Updater の状態に合わせて出す
        updateBar = findViewById(R.id.updateBar)
        updateBarText = findViewById(R.id.updateBarText)
        updateBarProgress = findViewById(R.id.updateBarProgress)
        // 同期中の帯：普段は gone で、SyncProgress の状態に合わせて出す
        syncBar = findViewById(R.id.syncBar)
        syncBarText = findViewById(R.id.syncBarText)
        refreshSyncBar()
        findViewById<View>(R.id.updateBarCancel).setOnClickListener { Updater.cancelBackgroundDownload() }
        Updater.addBgListener(updateBgListener)
        refreshUpdateBar()
        batteryView = BatteryIndicator.create(this, gated = false,
            // 正方形に近い画面では、バッテリーをタブの文字との比率で決める
            // （SquareUi.batteryUiScale。TOP_SCALE をそのまま掛けると文字に対して大きすぎた）
            uiScale = if (squareUi) {
                val dm = resources.displayMetrics
                SquareUi.batteryUiScale(dm.widthPixels, dm.heightPixels, dm.density)
            } else 1f) // バッテリー残量（置き場所は applyViewMode の placeBattery）
        supportActionBar?.setDisplayShowTitleEnabled(false) // 真ん中に機種の絞り込みを出す（v1.14.0）
        setupPlatformTabs()
        // 画面が作り直されたときだけ、保存してある絞り込みと位置を戻す（遊んでいる間に
        // 向きの変化などで MainActivity が作り直されると、listTab はメモリだけの値なので
        // 「すべて」に戻っていた）。普通に起動したとき（savedInstanceState == null）は
        // 従来どおり「すべて」から始める
        if (savedInstanceState != null) {
            val savedTab = runCatching { lib.getInt(KEY_LIST_TAB, -1) }.getOrDefault(-1)
            listTab = if (savedTab in LIST_TABS) savedTab else -1
            // コレクションモードの選択も同じく読み戻す（残っているコレクションのときだけ）
            listColTab = runCatching { lib.getString(KEY_LIST_COL_TAB, null) }.getOrNull()
                ?.takeIf { cid -> Library.collections(lib).any { it.id == cid } }
            // 探すの言葉も読み戻す（タブだけ戻して言葉が消えると、絞り込みが無言で外れる）
            query = savedInstanceState.getString(STATE_QUERY) ?: ""
            // 書き出しの選択も読み戻す（ファイル選択の最中に作り直されると、「セーブだけ」が「ステートも含める」に化ける）
            exportWithStates = savedInstanceState.getBoolean(STATE_EXPORT_WITH_STATES, true)
            // 複数選択の途中だったら、選んだ内容も読み戻す（入り直しは onResume で行う）
            if (savedInstanceState.getBoolean(STATE_SELECTING, false)) {
                restoreSelection = savedInstanceState.getStringArrayList(STATE_SELECTION)
            }
            pendingListScrollRestore = true
        }
        io.execute { CrashLog.collectExitReasons(applicationContext) } // 前回 mGBA などの中で落ちていたら、その記録を書く
        // 3D カートリッジメニューを使えない端末：最初に起動したときだけ、理由を知らせる
        if (!CartMenuActivity.supported() && !runCatching { lib.getBoolean("cart3dUnsupportedShown", false) }.getOrDefault(false)) {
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
        // 起動時の走査は 1 回だけにして、最初の refresh と分け合う（前はここ と refresh で
        // 一覧を 2 回作っていた）。「開く」で来たときは、取り込みの結果を最初の refresh が
        // 拾えるよう、分ける対象にしない（従来どおり refresh が作り直す）
        val startupList = store.listRoms()
        if (intent?.action != Intent.ACTION_VIEW) startupRoms = startupList
        Library.beginSession(lib, startupList.mapTo(HashSet()) { it.name })
        // 同期の進み具合の聞き手は、この画面が生きている間ずっと登録しておく
        // （パネルは onPause でも閉じず出しっぱなしにするため、設定等が前面に
        // ある間も進み具合が追随するように。登録は生成時に 1 回だけ：
        // onResume のたびに足すと重なってしまう）。
        // 登録は起動時の requestSync 群より前に置く：requestSync は
        // noteQueued（順番待ち）を同期的に発火させるため、登録が後だと
        // 最初の遷移が聞き手に届かず、帯もパネルも出遅れる。カートモードで
        // 保留した分は flushDeferredStartupTasks が後から発火させるので、
        // そちらもこの登録より後になる
        SyncProgress.addListener(panelSyncListener)
        // カートモードでは、棚が表示されるまで起動時の処理を開始しない。
        // ここでは保留の印だけ付け、棚の起動印（cart3d_started）を検出した
        // flushDeferredStartupTasks がまとめて実行する（棚の起動失敗・棚から
        // 戻ってきたときも同じ経路で実行し、処理が失われないようにする）
        if (cartMode()) {
            startupTasksDeferred = true
        } else {
            // Google ドライブ同期（自動）：起動時に、新しいほうへそろえる（裏で。サインインしていない・自動が切なら何もしない）
            CloudSync.requestSync(applicationContext, SyncMeta.Source.LAUNCH)
            // NAS 同期（自動）：起動時に、新しいほうへそろえる（裏で。未設定・自動が切なら何もしない。クラウドと同じきっかけ）
            NasSync.requestSync(applicationContext, SyncMeta.Source.LAUNCH)
            // フォルダ同期（自動。項目25）：起動時に、新しいほうへそろえる（裏で。他の 2 つと同じきっかけ）
            FolderSync.requestSync(applicationContext, SyncMeta.Source.LAUNCH)
        }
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
        // カートモードで保留したときはここでも開始しない（flushDeferredStartupTasks 側で実行する）
        if (!startupTasksDeferred) {
            runCatching { CompatTable.updateIfOld(this, GameConfig.globalPrefs(this)) } // 互換性の表を週に 1 回新しくする
            runCatching { Updater.checkIfDue(this) } // アプリの新しい版（6 時間に 1 回まで）
        }

        empty = findViewById(R.id.empty)
        val list = findViewById<RecyclerView>(R.id.list)
        list.layoutManager = LinearLayoutManager(this)
        adapter = RomAdapter()
        list.adapter = adapter
        // 並べ替えは設定の「並び変え」画面だけにし、一覧の長押しは個別メニューを開く（listLongPress）
        list.addOnItemTouchListener(listLongPress)
        // カートリッジ表示（3D のカートリッジから選ぶ）
        boxMenu = findViewById(R.id.box_menu)
        boxMenu.store = store
        boxMenu.lib = lib
        boxMenu.onCenteredChanged = { libraryPanel?.refreshContent() } // 下画面パネルの対象（真ん中のゲーム）を合わせる
        boxMenu.onLaunch = { launch(it) }
        boxMenu.onMenu = { showRomMenu(it, SettingsActivity.ORIGIN_BOX) }
        boxMenu.onSettings = { showBoxMenuGear() }
        // ボックス側でタブが切り替わったら（L・R）、ツールバーのタブの印も合わせる
        boxMenu.onTabChanged = { updatePlatformTabs() }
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
        window.decorView.post { consentGate() }
    }

    /*
     * v1.14.1：アプリを起動した直後に、要る権限をまとめて聞く（前はゲームを始めてから出ていた）。
     * 終わってから 3D のメニューを開く。
     * v1.0.43：聞く範囲を、このアプリに要る権限の全部に広げた。通常の許可はまとめて
     * ダイアログで聞き、特別な許可（すべてのファイルへのアクセス・アプリのインストール）は
     * 説明を出してから設定画面へ案内する。許可されていないものは起動のたびに出す
     * （許可しなくてもアプリは使える。案内が終わってから 3D のメニューを開く）。
     */
    private var startupPending = true
    /** 起動ゲート（承諾・権限）がまだ完了していないか（Updater の前面追跡が
     *  MainActivity 自身の提示群と同じ門番を掛けるために読む。N4-1） */
    fun isStartupPending(): Boolean = startupPending
    private val startupPerms = registerForActivityResult(androidx.activity.result.contract.ActivityResultContracts.RequestMultiplePermissions()) { startupSpecial() }

    /*
     * v1.0.52：初回起動の承諾ページの門番。承諾の記録が無い間は、権限を
     * 求める流れ（startupChecks）の前に承諾ページ（ConsentActivity）を出し、
     * 同意されたときだけ続きへ進む。同意されなければアプリを閉じる
     * （記録は残らないので、次の起動でもページが出る）。記録がある場合は
     * 今までどおり startupChecks へ直行する。
     */
    private val consentLauncher = registerForActivityResult(androidx.activity.result.contract.ActivityResultContracts.StartActivityForResult()) { result ->
        if (result.resultCode == android.app.Activity.RESULT_OK) onConsentPassed() else finish()
    }
    /** 承諾待ちの間に届いた「開く」インテント（承諾後に処理する） */
    private var pendingViewIntent: Intent? = null

    private fun consentGate() {
        if (isFinishing) return
        if (ConsentStore.isAccepted(this)) { startupChecks(); return }
        runCatching { consentLauncher.launch(ConsentActivity.intent(this)) }
    }

    /** 承諾された：留めていたインテントを処理してから、権限を求める流れに入る */
    private fun onConsentPassed() {
        val pending = pendingViewIntent
        pendingViewIntent = null
        if (pending != null) handleViewIntent(pending)
        startupChecks()
    }
    /** 特別な許可の設定画面から戻ってきたとき（どちら用でも、進み具合の続きから再開する） */
    private val startupSpecialResult = registerForActivityResult(androidx.activity.result.contract.ActivityResultContracts.StartActivityForResult()) { startupSpecial() }

    // 特別な許可の案内の進み具合：0=すべてのファイルへのアクセス、1=アプリのインストール、2=終わり
    private var startupSpecialStep = 0

    private fun startupChecks() {
        if (isFinishing) return
        DisplayHz.measure(applicationContext) // 画面の本当の速さを裏で測る（v1.14.4）
        val denied = android.content.pm.PackageManager.PERMISSION_DENIED
        val need = mutableListOf<String>()
        // 通知（画面を消しても動かし続ける・同期などの知らせ）
        if (Build.VERSION.SDK_INT >= 33 &&
            checkSelfPermission(android.Manifest.permission.POST_NOTIFICATIONS) == denied) {
            need += android.Manifest.permission.POST_NOTIFICATIONS
        }
        // Bluetooth（コントローラーの名前・探す・つなぐ）
        if (Build.VERSION.SDK_INT >= 31) {
            if (checkSelfPermission(android.Manifest.permission.BLUETOOTH_CONNECT) == denied) {
                need += android.Manifest.permission.BLUETOOTH_CONNECT
            }
            if (checkSelfPermission(android.Manifest.permission.BLUETOOTH_SCAN) == denied) {
                need += android.Manifest.permission.BLUETOOTH_SCAN
            }
        }
        // 近くの Wi-Fi・位置（Wi-Fi Direct のリンク。Android 13 からは近くの機器の許可）
        if (Build.VERSION.SDK_INT >= 33) {
            if (checkSelfPermission(android.Manifest.permission.NEARBY_WIFI_DEVICES) == denied) {
                need += android.Manifest.permission.NEARBY_WIFI_DEVICES
            }
        } else if (checkSelfPermission(android.Manifest.permission.ACCESS_FINE_LOCATION) == denied) {
            need += android.Manifest.permission.ACCESS_FINE_LOCATION
        }
        // カメラ（太陽センサー・QR の読み取り）
        if (checkSelfPermission(android.Manifest.permission.CAMERA) == denied) {
            need += android.Manifest.permission.CAMERA
        }
        // ストレージ（Android 10 以下。11 以上は「すべてのファイルへのアクセス」側で聞く）
        if (Build.VERSION.SDK_INT <= 29) {
            if (checkSelfPermission(android.Manifest.permission.READ_EXTERNAL_STORAGE) == denied) {
                need += android.Manifest.permission.READ_EXTERNAL_STORAGE
            }
            if (checkSelfPermission(android.Manifest.permission.WRITE_EXTERNAL_STORAGE) == denied) {
                need += android.Manifest.permission.WRITE_EXTERNAL_STORAGE
            }
        }
        if (need.isNotEmpty()) runCatching { startupPerms.launch(need.toTypedArray()) }.onFailure { startupSpecial() }
        else startupSpecial()
    }

    /**
     * 特別な許可（設定画面で有効にするもの）を、未許可のものから順に 1 つずつ案内する。
     * 「許可の画面を開く」で設定画面へ行き、戻ってきたら次へ進む。「キャンセル」でも次へ進み、
     * 起動そのものは妨げない（案内は次の起動でも出る）。
     */
    private fun startupSpecial() {
        if (isFinishing) { startupDone(); return }
        while (true) {
            when (startupSpecialStep) {
                0 -> {
                    startupSpecialStep = 1
                    if (Build.VERSION.SDK_INT < 30 || Folders.hasAllFiles(this)) continue
                    PadDialog(this)
                        .setTitle(R.string.perm_startup_title)
                        .setMessage(R.string.perm_startup_allfiles)
                        .setPositiveButton(R.string.folder_perm_open) { _, _ ->
                            val intent = Intent(android.provider.Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION, Uri.parse("package:" + packageName))
                            runCatching { startupSpecialResult.launch(intent) }.onFailure {
                                runCatching { startupSpecialResult.launch(Intent(android.provider.Settings.ACTION_MANAGE_ALL_FILES_ACCESS_PERMISSION)) }
                                    .onFailure { startupSpecial() }
                            }
                        }
                        .setNegativeButton(android.R.string.cancel) { _, _ -> startupSpecial() }
                        .setOnCancelListener { startupSpecial() }
                        .show()
                    return
                }
                1 -> {
                    startupSpecialStep = 2
                    if (packageManager.canRequestPackageInstalls()) continue
                    PadDialog(this)
                        .setTitle(R.string.perm_startup_title)
                        .setMessage(R.string.perm_startup_install)
                        .setPositiveButton(R.string.folder_perm_open) { _, _ ->
                            runCatching {
                                startupSpecialResult.launch(Intent(android.provider.Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, Uri.parse("package:" + packageName)))
                            }.onFailure { startupSpecial() }
                        }
                        .setNegativeButton(android.R.string.cancel) { _, _ -> startupSpecial() }
                        .setOnCancelListener { startupSpecial() }
                        .show()
                    return
                }
                else -> { startupDone(); return }
            }
        }
    }

    private fun startupDone() {
        if (!startupPending) return
        startupPending = false
        if (cart3dMode()) applyViewMode()
        // 通常モードでは、起動ゲート完了後に onResume が改めて来るとは限らない
        // （承諾済み・全権限済みの冷起動ではゲートが同期的に終わり、その滞在中は
        // onResume が来ない）。ダイアログ4件とデータ移動のお知らせは onResume では
        // startupPending の門番で抑止されているため、ゲートを下ろしたこの時点で
        // 通常モードだけ onResume と同じ並びで1回提示する。カートモードでは追加しない
        // （棚表示前に出さず、棚から戻った後の onResume で出す形を維持する）
        if (!cart3dMode()) {
            val firstSetupShown = !launchInFlight && SyncUi.presentFirstSetupIfAny(this)
            if (!launchInFlight && !firstSetupShown && !cart3dOpen) showUserDataMovedNotice()
            if (!launchInFlight && !firstSetupShown && !cart3dOpen) SyncUi.presentPendingMobileWarnings(this)
            if (!launchInFlight && !firstSetupShown && !cart3dOpen) SyncUi.presentConflictsIfAny(this)
            if (!launchInFlight && !firstSetupShown && !cart3dOpen) SyncUi.presentRenameChoicesIfAny(this)
            if (!launchInFlight && !firstSetupShown && !cart3dOpen) SyncUi.presentFailureIfAny(this)
            if (!launchInFlight && !firstSetupShown && !cart3dOpen) SyncUi.presentSuccessIfAny(this)
            // Updater の前面追跡からの提示（用意できた版・システムの更新確認等）も
            // 同じ門番でゲート完了前は抑えられている（N4-1）ため、ダイアログ4件と
            // 同じ並び・同じ条件でここから出し直す。抑えた分は保持・記録・控えが
            // 消費されずに残っているので、ここで初めて提示される。条件に合わず
            // 出さなかった分は、次の onResume（前面追跡）で従来どおり出る
            if (!launchInFlight && !firstSetupShown && !cart3dOpen) Updater.presentAfterStartupGate(this)
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        handleViewIntent(intent)
    }

    private fun handleViewIntent(intent: Intent?) {
        // 承諾の記録が無い間は処理せず留める（承諾されたら onConsentPassed が処理する）
        if (intent != null && !ConsentStore.isAccepted(this)) { pendingViewIntent = intent; return }
        if (intent?.action == GameShortcuts.ACTION_PLAY) {
            // ホーム画面のショートカットから
            val name = intent.getStringExtra(GameShortcuts.EXTRA_ROM_NAME) ?: return
            setIntent(Intent())
            // 起動は裏の糸から非同期に呼ばれる。この前面化の onResume で同期の
            // お知らせを出すと、起動の直前に重なってしまうため、先に印を付ける
            launchInFlight = true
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
            // 処理したらインテントを消費する（ACTION_PLAY と同じ作法）。消費しないと
            // 画面の作り直し（言語変更・プロセス終了後の復帰等）のたびに、保持された
            // インテントで取り込みと自動起動が再実行されてしまう
            val data = intent.data
            setIntent(Intent())
            data?.let { importRoms(listOf(it), launchAfter = true) }
        }
    }

    /**
     * ゲームの起動が進行中（起動の入口を通って、エミュレーターの画面へ移る途中）か。
     * 棚からの結果（onActivityResult）やショートカットの受け口は、起動を呼んだ直後に
     * onResume が続く作りで、その onResume で同期のお知らせ（競合・失敗・成功）を
     * 出すと、窓が移り変わる途中にダイアログが出て、中央に置かれる前の左上の位置で
     * 一瞬見えてしまう。起動中はお知らせを出さず、記録は未表示のまま残すので、
     * 次にライブラリが普通に前面へ出た onResume で出す（落とさない）。
     * 画面を離れる onPause で印を落とす（起動が移り切った・別画面へ移った、のどちらでも）。
     */
    private var launchInFlight = false
        set(value) {
            field = value
            // ダウンロード中の表示（ArtDownloadUi）も、起動の途中は出さない
            // （移る途中でライブラリが一瞬前面に戻り、走っている取得の表示が
            // 一瞬見えていた。この印と同じ範囲で門番を掛ける）
            ArtDownloadUi.setLaunchHold(value)
        }

    override fun onResume() {
        super.onResume()
        // 保留した起動時の処理の保険：棚を起動したあと、起動印が付く前に
        // この画面へ戻ってきていたら（棚が開いていない状態の前面化なら）
        // ここで実行する。棚を開く前の最初の onResume では起動時刻が
        // まだ無いので何もしない
        if (startupTasksDeferred && !startupTasksFlushed && cart3dOpenedWall > 0L && !cart3dOpen) {
            flushDeferredStartupTasks()
        }
        // 起動直後のダウンロード表示の門番（ArtDownloadUi）は、最初の画面が
        // 表示されたら外す。棚のときは、棚を開いて前面が移る onPause で外す
        // （棚は別プロセスで動くため、そちら側からは検知できない）。
        // ライブラリ自身が最初の画面のときは、この画面の最初の描画の直前に外す
        // （描画より前に外すと、無地の地の上に表示だけが一瞬出てしまう）
        if (!cart3dMode() && ArtDownloadUi.isStartupHeld()) {
            window.decorView.viewTreeObserver.addOnPreDrawListener(object : android.view.ViewTreeObserver.OnPreDrawListener {
                override fun onPreDraw(): Boolean {
                    window.decorView.viewTreeObserver.removeOnPreDrawListener(this)
                    ArtDownloadUi.releaseStartupHold()
                    return true
                }
            })
        }
        showUserDataMovedNotice() // 起動時の移動が終わった直後にも拾えるように（控えが無ければ何もしない）
        // 共通の設定（別の画面）から戻ってきたら印を付ける（閉じるときの B の残りを、この画面の「戻る」にしないため）
        if (globalSettingsOpen) { globalSettingsOpen = false; noteChildClosed() }
        if (gameSettingsOpen) { gameSettingsOpen = false; noteChildClosed() }
        // 設定で一覧の表示（シンプル・3D）を変えたら合わせる
        val style = runCatching { GameConfig.globalPrefs(this).getString("libraryStyle", "list") }.getOrNull()
        if (lastStyle != null && style != lastStyle) applyViewMode()
        lastStyle = style
        refresh()
        // 作り直しで戻ってきた複数選択があれば、選択モードへ入り直す（1 回だけ。
        // その間に消えたゲームの分は落とす）
        restoreSelection?.let { saved ->
            restoreSelection = null
            if (!selecting && !boxMode() && !cartMode() && saved.isNotEmpty()) {
                val alive = store.listRoms().mapTo(HashSet()) { selKey(it) }
                selection.clear()
                selection.addAll(saved.filter { it in alive })
                if (selection.isNotEmpty()) {
                    selecting = true
                    adapter.notifyDataSetChanged()
                    multiActionMode = startSupportActionMode(multiCallback)
                    if (multiActionMode == null) { // 帯が出せなかったときは、選択モード自体をやめる
                        selecting = false
                        selection.clear()
                        adapter.notifyDataSetChanged()
                    }
                }
            }
        }
        Updater.addCheckListener(panelCheckListener) // アップデートボードの表示をチェックの結果で直すため
        findViewById<RecyclerView>(R.id.list)?.viewTreeObserver?.addOnGlobalFocusChangeListener(listFocusListener)
        // 起動の引き継ぎが残っていたら取り消す（ゲーム側のパネルが出ないまま
        // 戻ってきた：読み込み失敗・起動の中止）。パネルは出しっぱなしのまま、
        // 止めていた操作の受け付けだけ戻す。ただし起動の途中は取り消さない：
        // 棚からの結果やショートカットの受け口は、起動を呼んだ直後に onResume が
        // 続く作りで、その onResume で取り消すと、登録したての引き継ぎが起動の
        // 始まる前に消えてしまう。起動の印（launchInFlight）は画面を離れる
        // onPause で落ちるので、パネルが出ないまま戻ってきたときの onResume では
        // 印は落ちており、取り消しは従来どおり効く
        if (!launchInFlight) {
            if (panelHandoverOwner === this) panelHandoverOwner = null
            libraryPanel?.setInputBlocked(false)
        }
        syncLibraryPanel() // 2 つ目の画面のパネル（再開／同期／更新／セーブ管理／メモ）を、ライブラリに出ている間だけ出す
        // 初回同期の設定（同期するものを選ぶ画面）が残っていたら、他のお知らせより
        // 先に出す（出したときは他のお知らせは次の機会に回す。起動の途中では出さない）
        val firstSetupShown = !launchInFlight && SyncUi.presentFirstSetupIfAny(this)
        // 同期の競合が残っていたら、ライブラリが出たこのタイミングで選んでもらう（項目1）
        // 起動の途中では出さない（launchInFlight の説明参照。次の前面化で出す）
        // 棚が開いている間も結果ダイアログ群（競合・失敗・成功・名前変更候補）は出さない。
        // あわせて起動ゲート完了前（startupPending 中）も出さない：門番は4件とも
        // 「!cart3dOpen && !startupPending」に統一する
        // （棚の前に一瞬出るのを防ぐ。記録は未表示のまま残るので次の機会に出る。
        // 初回設定 presentFirstSetupIfAny は起動ゲートの一部なので対象外）
        if (!launchInFlight && !firstSetupShown && !cart3dOpen && !startupPending) SyncUi.presentPendingMobileWarnings(this)
        if (!launchInFlight && !firstSetupShown && !cart3dOpen && !startupPending) SyncUi.presentConflictsIfAny(this)
        // 名前変更の候補（以前の名前が複数あって自動で決められなかった分）が
        // 残っていたら、ライブラリが出たこのタイミングで選んでもらう（項目3）
        if (!launchInFlight && !firstSetupShown && !cart3dOpen && !startupPending) SyncUi.presentRenameChoicesIfAny(this)
        // アプリの新しい版：一覧へ戻ったときも確かめる（singleTask なので、起動し直しでは
        // onCreate が回らず、従来は冷たい起動でしか確かめていなかった。間隔と実行中の門番は Updater 側）
        // カートモードで起動時の処理を保留している間はここでも開始しない
        // （棚表示前の開始を防ぐ。保留分は flush 側が担い、棚から戻った後の
        // onResume では保留が解けているので通常どおり走る）
        if (!startupTasksDeferred || startupTasksFlushed) runCatching { Updater.checkIfDue(this) }
        refreshUpdateBar() // 項目3：戻ってきた時点の裏ダウンロードの状態に合わせる
        refreshSyncBar() // 戻ってきた時点の同期の状態に合わせる
        // 同期の失敗が残っていたら、同期先・日時・理由つきのダイアログで知らせる
        // （トーストはすぐ消えて理由も載らないため。出すのは 1 回だけ。起動の途中では出さない）
        if (!launchInFlight && !firstSetupShown && !cart3dOpen && !startupPending) SyncUi.presentFailureIfAny(this)
        // 同期の成功（クラウド・NAS）が残っていたら、結果のダイアログで知らせる
        // （失敗のお知らせが残っているときは、そちらが先。出すのは 1 回だけ。起動の途中では出さない）
        if (!launchInFlight && !firstSetupShown && !cart3dOpen && !startupPending) SyncUi.presentSuccessIfAny(this)
        // ほかのエミュレーターのセーブのフォルダも、裏で調べ直す
        // （起動時の処理の保留中は開始しない。更新チェックと同じ扱い）
        if ((!startupTasksDeferred || startupTasksFlushed) && OtherSaves.folder(this) != null) io.execute { OtherSaves.scan(applicationContext) }
        // ROM フォルダを選んでいれば、裏で調べ直す（保留中は開始しない）
        if ((!startupTasksDeferred || startupTasksFlushed) && store.romFolder() != null) {
            io.execute {
                store.scanRomFolder()
                runOnUiThread { refresh() }
            }
        }
    }

    /** 同期中だけ帯を出し、下画面パネルと同じ同期中の状態（SyncProgress の 1 行）を出す
     *  （SyncProgress からの通知と、画面に戻ったときに呼ぶ。通知はメインの糸で届く） */
    private fun refreshSyncBar() {
        val bar = syncBar ?: return
        val lines = librarySyncSummaryLines(this)
        if (lines.isEmpty()) { bar.visibility = View.GONE; return }
        bar.visibility = View.VISIBLE
        syncBarText?.text = lines.joinToString("\n")
    }

    /** 項目3：裏ダウンロード中だけ帯を出し、進み具合を合わせる
     *  （Updater からの通知と、画面に戻ったときに呼ぶ。通知はメインの糸で届く） */
    private fun refreshUpdateBar() {
        val bar = updateBar ?: return
        val s = Updater.bgState()
        if (!s.active) { bar.visibility = View.GONE; return }
        bar.visibility = View.VISIBLE
        val pct = s.pct.coerceIn(0, 100)
        updateBarText?.text = getString(R.string.update_downloading, pct)
        updateBarProgress?.progress = pct
    }

    override fun onPause() {
        launchInFlight = false // 起動は移り切った（または別画面へ移った）。次の前面化ではお知らせを出してよい
        // 棚が前面に移るための離脱（棚を開いた直後の onPause）なら、それが最初の
        // 画面の表示なので、起動直後のダウンロード表示の門番を外す。棚は別プロセス
        // （:cart3d）で動くため、ArtDownloadUi の前面の追跡（このプロセスの画面しか
        // 拾えない）では棚の表示を検知できない。ここで外す
        if (cart3dOpen) ArtDownloadUi.releaseStartupHold()
        Updater.removeCheckListener(panelCheckListener)
        // 同期の進み具合の聞き手はここでは外さない（パネルが出しっぱなしの間は、
        // 前面でなくても追随させる。外すのは onDestroy）
        findViewById<RecyclerView>(R.id.list)?.viewTreeObserver?.removeOnGlobalFocusChangeListener(listFocusListener)
        // ライブラリのパネルはここでは閉じない（設定やほかの画面・別のメニューへ
        // 移っても出しっぱなしにする）。閉じるのは、ゲームが始まるとき
        // （startEmulator）と、この画面が終わるとき（onDestroy）だけ
        super.onPause()
    }

    /**
     * ライブラリ表示中の 2 つ目の画面のパネル（再開／同期／更新）を出す・作り直す。
     * 出す条件と出す画面はゲーム中のパネルと共通（共通設定 secondScreenPanel と
     * panelDisplay）。2 つ目の画面が無い端末では、パネル側が何も出さないので
     * 挙動は変わらない。起動はこの画面の通常の launch に、同期は SyncUi.syncNow に
     * そのまま渡す（パネル用に別の経路は作らない）。
     */
    private fun syncLibraryPanel() {
        val g = GameConfig.globalPrefs(this)
        if (libraryPanel == null) {
            libraryPanel = LibrarySecondPanel(
                this,
                chosenDisplayId = { runCatching { g.getString("panelDisplay", "auto") }.getOrNull()?.toIntOrNull() ?: -1 },
                enabled = { runCatching { g.getBoolean("secondScreenPanel", true) }.getOrDefault(true) },
                links = LibraryPanelLinks(
                    resumeEntry = {
                        val hidden = Library.hidden(lib)
                        store.listRoms()
                            .filter { store.resumeStateFile(it.name).exists() && it.name !in hidden }
                            .maxByOrNull { store.resumeStateFile(it.name).lastModified() }
                    },
                    recentEntries = {
                        val hidden = Library.hidden(lib)
                        val resumeName = store.listRoms()
                            .filter { store.resumeStateFile(it.name).exists() && it.name !in hidden }
                            .maxByOrNull { store.resumeStateFile(it.name).lastModified() }?.name
                        store.listRoms()
                            .filter { store.lastPlayed(it.name) > 0 && it.name !in hidden && it.name != resumeName }
                            .take(10)
                    },
                    artFile = { libraryPanelArtFile(this, store, it.name) },
                    title = { store.displayTitleNoExt(it.name) },
                    lastPlayed = { store.lastPlayed(it.name) },
                    resumeModified = { store.resumeStateFile(it.name).lastModified() },
                    onLaunch = { launch(it) },
                    syncRows = { librarySyncRows(this) },
                    onSyncNow = { backend -> SyncUi.syncNow(this, backend, mayPresent = { !launchInFlight }) { libraryPanel?.refreshContent() } },
                    syncProgress = { librarySyncProgressRows() },
                    updateState = {
                        val lc = Updater.lastCheck(this)
                        val bg = Updater.bgState()
                        LibraryUpdateState(lc.at, lc.result, lc.number, lc.error, bg.active, bg.number, bg.pct, Updater.isCheckingNow(), Updater.pendingReadyNumber(this))
                    },
                    onCheckNow = { Updater.checkNow(this) },
                    onCancelDownload = { Updater.cancelBackgroundDownload() },
                    onInstallReady = { Updater.presentReadyFromPanel(this) },
                    selectedEntry = {
                        if (boxMode() && ::boxMenu.isInitialized) boxMenu.centeredEntry() else focusedRom()
                    },
                    manageModel = { libraryManageModel(store, it.name) },
                    onSaveBackup = { e ->
                        if (!store.backupSave(e.name)) {
                            Toast.makeText(this, R.string.backup_failed, Toast.LENGTH_SHORT).show()
                        }
                        libraryPanel?.refreshContent()
                    },
                    onSaveRestore = { e -> panelSaveRestore(e) },
                    onStateLock = { e, slot, locked ->
                        store.setStateLocked(e.name, slot, locked)
                        libraryPanel?.refreshContent()
                    },
                    onStateHistory = { e, slot -> panelStateHistory(e, slot) },
                    searchActive = { searchViewRef?.isIconified == false },
                    searchQuery = { query },
                    onSearchQuery = { q ->
                        val sv = searchViewRef
                        if (sv != null && !sv.isIconified) sv.setQuery(q, false)
                        else { query = q; refresh() }
                    },
                    searchFilters = { panelSearchFilters() },
                    onSearchFilter = { key -> panelApplySearchFilter(key) },
                    onMemoSave = { e, text ->
                        store.setMemo(e.name, text)
                        libraryPanel?.refreshContent()
                    },
                    memoText = { store.memo(it.name) },
                    organizeModel = { e ->
                        val favs = Library.favorites(lib)
                        val mine = Library.collectionsOf(lib, e.name)
                        LibraryOrganizeModel(
                            isFavorite = e.name in favs,
                            collections = Library.collections(lib).map { LibraryCollectionState(it.id, it.name, it.id in mine) },
                        )
                    },
                    onToggleFavorite = { e ->
                        Library.syncCrossKeysFromFile(this, lib) // 書く前に棚の変更を読み直す（巻き戻し防止）
                        Library.toggleFavorite(lib, e.name)
                        RecentGamesWidget.refresh(applicationContext)
                        refresh()
                        libraryPanel?.refreshContent()
                    },
                    onToggleCollection = { e, id, on ->
                        Library.syncCrossKeysFromFile(this, lib)
                        Library.setCollectionMember(lib, id, e.name, on)
                        refresh()
                        libraryPanel?.refreshContent()
                    },
                    sortValue = { runCatching { lib.getInt("sort", Library.SORT_RECENT) }.getOrDefault(Library.SORT_RECENT) },
                    onSortChange = { v ->
                        Library.syncCrossKeysFromFile(this, lib)
                        lib.edit().putInt("sort", v).commit()
                        refresh()
                        libraryPanel?.refreshContent()
                    },
                    collectionReorderTarget = { panelCollectionReorderTarget() },
                    onOpenCollectionReorder = { id -> openCollectionReorder(id) },
                    favoritesExist = { Library.favorites(lib).isNotEmpty() },
                    onOpenFavoritesReorder = {
                        startActivity(Intent(this, ReorderActivity::class.java).putExtra(ReorderActivity.EXTRA_FAVORITES, true))
                        overridePendingTransition(0, 0) // 切り替えのアニメーションで前の画面と混ざって一瞬乱れるのを防ぐ
                    },
                    hiddenGames = {
                        val valid = store.listRoms().mapTo(HashSet()) { it.name }
                        Library.hidden(lib).filter { it in valid }
                            .mapNotNull { name -> store.listRoms().firstOrNull { it.name == name } }
                            .sortedBy { store.displayTitleNoExt(it.name).lowercase() }
                    },
                    onUnhide = { e ->
                        Library.setHidden(lib, e.name, false)
                        RecentGamesWidget.refresh(applicationContext)
                        refresh()
                        libraryPanel?.refreshContent()
                    },
                    cheats = { e -> CheatFile.load(store.cheatFile(e.name)) },
                    cheatsMaster = { e -> store.cheatsMaster(e.name) },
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
                        store.setCheatsMaster(e.name, on)
                        libraryPanel?.refreshContent()
                    },
                    onCheatAdd = { e, name, codes -> panelCheatAdd(e, name, codes) },
                    quickSettings = { e -> panelQuickSettings(e) },
                    onQuickSettingBool = { e, key, value ->
                        GameConfig.gamePrefs(this, store, e.name).edit().putBoolean(key, value).apply()
                        libraryPanel?.refreshContent()
                    },
                    onQuickSettingList = { e, key, value ->
                        GameConfig.gamePrefs(this, store, e.name).edit().putString(key, value).apply()
                        libraryPanel?.refreshContent()
                    },
                    plugins = { e -> panelPlugins(e) },
                    hasPlugins = { e -> store.saveEditPlugins(e.name).isNotEmpty() },
                    onPluginDelete = { e, fileName -> panelPluginDelete(e, fileName) },
                    patches = { e -> store.patchesFor(e.name).map { LibraryPatchRow(it.name, store.patchDisplayName(it)) } },
                    onPatchRemove = { e, fileName ->
                        val f = store.patchesFor(e.name).firstOrNull { it.name == fileName }
                        if (f != null) store.removePatch(f)
                        libraryPanel?.refreshContent()
                    },
                    shortcuts = { panelShortcuts() },
                    onShortcut = { id -> panelShortcut(id) },
                    onRename = { e, text ->
                        store.setTitle(e.name, text)
                        refresh()
                        libraryPanel?.refreshContent()
                    },
                    netTestState = { panelNetTestState() },
                    onNetTest = { panelRunNetTest() },
                    coverRows = { panelCoverRows() },
                    onSetCover = { id, romName ->
                        Library.setCollectionCover(lib, id, romName)
                        libraryPanel?.refreshContent()
                    },
                    onStateLaunch = { e, slot -> launch(e, store.stateFile(e.name, slot)) },
                ),
                initialPage = { runCatching { g.getInt("libraryPanelPage", 0) }.getOrDefault(0) },
                onPageChange = { p -> g.edit().putInt("libraryPanelPage", p).apply() },
                dimMinutes = { runCatching { g.getString("panelDim", "0") }.getOrNull()?.toIntOrNull() ?: 0 },
            ).also { it.start() }
        } else {
            libraryPanel?.recheck() // 設定で切られた・出す画面が変わっていたら、前面に戻ったここで合わせる
            libraryPanel?.refreshContent()
        }
    }

    /**
     * ライブラリのパネルを閉じる。閉じてよいのは、ゲームが始まるときと
     * この画面が終わるときだけ（設定やほかの画面へ移るだけでは閉じない）
     */
    private fun dismissLibraryPanel() {
        libraryPanel?.stop()
        libraryPanel = null
    }

    /** ゲームの画面（EmulatorActivity）を開く入口。ライブラリのパネルはここでは閉じず、ゲーム中のパネルへ引き継ぐ */
    private fun startEmulator(intent: Intent) {
        // 同期中は起動しない（SyncGate。同期の実行と起動が重なると起動側が
        // 同期の鍵待ちで止まるため。棚からの結果・ショートカット等、一覧側の
        // 起動は全てここを通る）。止めた場合は起動の途中ではないので印も戻す
        if (SyncGate.blockIfSyncing(this)) {
            launchInFlight = false
            return
        }
        launchInFlight = true // 起動の入口：ここを通る間は、同期のお知らせもダウンロード中の表示も出さない（onPause で落ちる）
        // 下画面の引き継ぎ：パネルは閉じずに残し、ゲーム側のパネルが出た時点で閉じる
        // （completePanelHandover）。先に閉じると、読み込みが終わるまで下画面が
        // 空白になる。読み込みの間はパネルの操作を受け付けない（ゲーム画面側も
        // 読み込み中は操作を受け付けないので、状態を合わせる）
        if (libraryPanel != null) {
            panelHandoverOwner = this
            libraryPanel?.setInputBlocked(true)
        }
        startActivity(intent)
    }

    /** パネルの検索ページの絞り込み（上の帯のタブと同じ並び・同じ鍵・同じ言葉） */
    private fun panelSearchFilters(): List<LibrarySearchFilter> {
        val current = if (boxMode() && ::boxMenu.isInitialized) boxMenu.currentTabKey() else currentListTabKey()
        return if (collectionsMode()) {
            Library.collections(lib).map { LibrarySearchFilter(colTabKey(it.id), it.name, colTabKey(it.id) == current) }
        } else {
            LIST_TABS.map { t ->
                val label = getString(when (t) { FAV_TAB -> R.string.boxmenu_tab_fav; 2 -> R.string.boxmenu_tab_gb; 1 -> R.string.boxmenu_tab_gbc; 0 -> R.string.boxmenu_tab_gba; else -> R.string.boxmenu_tab_all })
                LibrarySearchFilter(stdTabKey(t), label, stdTabKey(t) == current)
            }
        }
    }

    /** パネルの検索ページから絞り込みを切り替える（上の帯のタブを押したときと全く同じ処理） */
    private fun panelApplySearchFilter(key: String) {
        if (boxMode()) {
            if (::boxMenu.isInitialized) boxMenu.selectTabKey(key)
            updatePlatformTabs()
        } else if (key.startsWith("col:")) {
            val id = key.substring(4)
            if (listColTab != id) {
                listColTab = id
                refresh()
                updatePlatformTabs()
            }
        } else {
            val t = key.substring(4).toInt()
            if (listTab != t) {
                listTab = t
                refresh()
                updatePlatformTabs()
            }
        }
        libraryPanel?.refreshContent()
    }

    /**
     * パネルのセーブ管理から：電池セーブをバックアップから戻す。
     * 個々のゲーム設定の「電池セーブのバックアップから戻す」（SettingsActivity.showBackups）と
     * 同じ一覧＋確認のダイアログ・同じ RomStore の操作を、こちらの画面で出す
     */
    /**
     * パネルの並び替えページ：コレクションの中の並び替えの対象。
     * コレクションが 1 つ以上あり、コレクション表示中（タブのコレクションか、
     * 歯車の絞り込みのコレクション）のときだけ、そのコレクションを返す
     */
    private fun panelCollectionReorderTarget(): LibraryNamedTarget? {
        val cols = Library.collections(lib)
        if (cols.isEmpty()) return null
        val id = when {
            // ボックス表示でコレクションのタブを選んでいるときは、そのコレクションが対象
            // （ボックスのタブは listColTab とは別に boxMenuColTab へ残される）
            boxMode() && Library.collectionsTabMode(lib) ->
                runCatching { lib.getString(BoxMenuView.KEY_COL_TAB, null) }.getOrNull()?.takeIf { cid -> cols.any { it.id == cid } }
                    ?: listColTab?.takeIf { cid -> cols.any { it.id == cid } }
            collectionsMode() -> listColTab?.takeIf { cid -> cols.any { it.id == cid } }
            else -> Library.collectionFilter(lib)
        } ?: return null
        val c = cols.firstOrNull { it.id == id } ?: return null
        return LibraryNamedTarget(c.id, c.name)
    }

    /** コレクションの中の並び替え画面を開く（ReorderActivity のコレクションのタブで開く） */
    private fun openCollectionReorder(id: String) {
        startActivity(Intent(this, ReorderActivity::class.java).putExtra(ReorderActivity.EXTRA_COLLECTION, id))
        overridePendingTransition(0, 0) // 切り替えのアニメーションで前の画面と混ざって一瞬乱れるのを防ぐ
    }

    /**
     * パネルのチートページ：チートの追加。検証は CheatsActivity と同じ
     * cheatValidateCodes（機種の判定も同じ）で、通らなければ理由を出して保存しない。
     * 戻り値は追加できたかどうか（パネル側が、成功したときだけ入力を消すため）
     */
    private fun panelCheatAdd(entry: RomStore.RomEntry, name: String, codes: String): Boolean {
        val code = codes.trim()
        if (code.isEmpty()) {
            Toast.makeText(this, R.string.cheat_empty, Toast.LENGTH_SHORT).show()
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
            Toast.makeText(this, getString(R.string.cheat_invalid_line, problem.line, getString(reason)), Toast.LENGTH_LONG).show()
            return false
        }
        val list = CheatFile.load(store.cheatFile(entry.name))
        if (list.any { it.codes == code }) {
            Toast.makeText(this, R.string.cheat_dupe_exists, Toast.LENGTH_SHORT).show()
            return false
        }
        list += Cheat(name.trim(), code, true)
        val saved = CheatFile.save(store.cheatFile(entry.name), list)
        if (saved) libraryPanel?.refreshContent()
        else Toast.makeText(this, R.string.state_failed, Toast.LENGTH_SHORT).show()
        return saved
    }

    /**
     * パネルのクイック設定：ゲームごとの設定の項目を、設定画面（GameSettingsFragment）と
     * 同じ定義（prefs_game.xml）から作る。出すのはスイッチ項目と、選択肢が XML にある
     * 一覧項目だけ（数値・文字の入力項目と、画面側で選択肢を作る項目は設定画面に残す）。
     * 値の読み書きは設定画面と同じ gamePrefs で、プラットフォームの出し分けも
     * 設定画面と同じ（拡張子で分ける。GBA_ONLY／GB_ONLY の集合は設定画面の companion に
     * 閉じているため、同じ内容を PANEL_GBA_ONLY／PANEL_GB_ONLY としてここにも置く）
     */
    private fun panelQuickSettings(entry: RomStore.RomEntry): List<LibraryQuickSetting> {
        val prefs = GameConfig.gamePrefs(this, store, entry.name)
        val ext = entry.name.substringAfterLast('.', "").lowercase()
        val gba = ext in setOf("gba", "agb", "mb")
        val gb = ext in setOf("gb", "gbc", "sgb", "cgb", "dmg")
        val hide: Set<String> = when {
            gba -> PANEL_GB_ONLY
            gb -> PANEL_GBA_ONLY
            else -> emptySet()
        }
        val hwLightShown = if (!panelHwLightExplicitlySet(entry) && panelIsLightSensorGame(entry)) true else null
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
                                // 値の読みは GameConfig と同じ（真偽値でも "1"/"0" の文字列でも数値でも読む）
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
            // 定義が読めなければ、項目なし（設定画面は従来どおり使える）
            return emptyList()
        } finally {
            runCatching { (parser as? android.content.res.XmlResourceParser)?.close() }
        }
        return out
    }

    /** 太陽センサーの値が明示的に保存されているか（SettingsActivity の hwLightExplicitlySet と全く同じ判定） */
    private fun panelHwLightExplicitlySet(entry: RomStore.RomEntry): Boolean =
        when (val v = GameConfig.gamePrefs(this, store, entry.name).all["hwLight"]) {
            is Boolean -> true
            is String -> v == "1" || v == "0"
            is Number -> v.toString() == "1" || v.toString() == "0"
            else -> false
        }

    /** 太陽センサーの付いたゲームか（SettingsActivity の isLightSensorGame と全く同じ判定） */
    private fun panelIsLightSensorGame(entry: RomStore.RomEntry): Boolean {
        val file = store.prepareForLaunch(entry) ?: return false
        val known = runCatching { CompatTable.lookup(this, file) }.getOrDefault(emptyMap())
        if (known["hwLight"] == "1") return true
        return store.gameCode(file).take(3).uppercase() in setOf("U3I", "U32", "U33")
    }

    /** [panelPlugins] の控え（ゲーム名 → ファイルの印と結果）。パネルの作り直しのたびに呼ばれるため、
     *  ファイルが変わっていなければ読み・解析を使い回す（RomStore.patchesFor と同じ作法） */
    private val panelPluginsCache = java.util.concurrent.ConcurrentHashMap<String, Pair<String, List<LibraryPluginRow>>>()

    /** プラグインファイルの印（名前・長さ・更新時刻の組。追加・削除・中身の変更のどれでも変わる） */
    private fun panelPluginsStamp(files: List<java.io.File>): String =
        files.joinToString("|") { "${it.name}:${it.length()}:${it.lastModified()}" }

    /** パネルのプラグインとパッチ：プラグインの一覧（SaveEditActivity と同じ読み・同じ表示の行） */
    private fun panelPlugins(entry: RomStore.RomEntry): List<LibraryPluginRow> {
        val files = store.saveEditPlugins(entry.name)
        val stamp = panelPluginsStamp(files)
        panelPluginsCache[entry.name]?.let { (s, rows) -> if (s == stamp) return rows }
        val rows = files.map { f ->
            val plugin = runCatching { SaveEditCore.load(f.readText(), null) }.getOrNull()
            val line = if (plugin != null) getString(R.string.saveedit_plugin_line, plugin.name, plugin.entries.size) else f.name
            LibraryPluginRow(f.name, line)
        }
        panelPluginsCache[entry.name] = stamp to rows
        return rows
    }

    /** パネルのプラグインとパッチ：プラグインの削除（SaveEditActivity.confirmDelete と同じ確認ダイアログ） */
    private fun panelPluginDelete(entry: RomStore.RomEntry, fileName: String) {
        val f = store.saveEditPlugins(entry.name).firstOrNull { it.name == fileName } ?: return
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

    /** パネルのショートカット：既存の入口（歯車の項目・同期・設定）へのボタン */
    private fun panelShortcuts(): List<LibraryShortcut> = listOf(
        LibraryShortcut("settings", getString(R.string.settings_title)),
        LibraryShortcut("checknow", getString(R.string.pg_updateCheck_title)),
        LibraryShortcut("sync_cloud", getString(R.string.sync_backend_cloud) + "：" + getString(R.string.cloud_now_title)),
        LibraryShortcut("sync_nas", getString(R.string.sync_backend_nas) + "：" + getString(R.string.cloud_now_title)),
        LibraryShortcut("sync_folder", getString(R.string.sync_backend_folder) + "：" + getString(R.string.cloud_now_title)),
        LibraryShortcut("reorder", getString(R.string.menu_reorder)),
        LibraryShortcut("collections", getString(R.string.collections_title)),
    )

    /** パネルのショートカット：押されたボタンの既存の入口を呼ぶ（再実装はしない） */
    private fun panelShortcut(id: String) {
        when (id) {
            "settings" -> cart3dSettingsItem(0)
            "checknow" -> cart3dSettingsItem(23)
            "sync_cloud" -> SyncUi.syncNow(this, SyncState.BACKEND_CLOUD, mayPresent = { !launchInFlight }) { libraryPanel?.refreshContent() }
            "sync_nas" -> SyncUi.syncNow(this, SyncState.BACKEND_NAS, mayPresent = { !launchInFlight }) { libraryPanel?.refreshContent() }
            "sync_folder" -> SyncUi.syncNow(this, SyncState.BACKEND_FOLDER, mayPresent = { !launchInFlight }) { libraryPanel?.refreshContent() }
            "reorder" -> cart3dSettingsItem(8)
            "collections" -> cart3dSettingsItem(19)
        }
    }

    /** パネルの接続テスト：中継サーバーの設定とテスト結果（通信の設定「net」の記録を読む） */
    private fun panelNetTestState(): LibraryNetTestState {
        val p = getSharedPreferences("net", MODE_PRIVATE)
        val relay = runCatching { p.getString("relayHost", "") }.getOrNull() ?: ""
        val method = runCatching { p.getInt("method", NetMethod.AUTO) }.getOrDefault(NetMethod.AUTO)
        val label = getString(
            when (method) {
                NetMethod.TCP -> R.string.net_method_tcp
                NetMethod.UDP -> R.string.net_method_udp
                NetMethod.RELAY -> R.string.net_method_relay
                NetMethod.WIFI_DIRECT -> R.string.net_method_wifidirect
                NetMethod.BLUETOOTH -> R.string.net_method_bt
                NetMethod.PUNCH -> R.string.net_method_punch
                NetMethod.ROLLBACK -> R.string.net_method_rollback
                NetMethod.WIFI_AWARE -> R.string.net_method_aware
                else -> R.string.net_method_auto
            }
        )
        return LibraryNetTestState(relay, label, netTesting, netTestResultText, netTestResultOk)
    }

    /**
     * パネルの接続テスト：設定済みの中継サーバーへ、既存の RelayPicker（中継サーバーの
     * 自動選択と同じ計測）でつながるかだけを確かめる。部屋は作らない・入らない
     */
    private fun panelRunNetTest() {
        if (netTesting) return
        val p = getSharedPreferences("net", MODE_PRIVATE)
        val cands = RelayPicker.candidates(runCatching { p.getString("relayHost", "") }.getOrNull() ?: "", runCatching { p.getInt("port", NetPlan.DEFAULT_PORT) }.getOrDefault(NetPlan.DEFAULT_PORT))
        if (cands.isEmpty()) return
        netTesting = true
        netTestResultText = null
        libraryPanel?.refreshContent()
        RelayPicker.pick(cands) { results ->
            runOnUiThread {
                netTesting = false
                val best = results.firstOrNull { it.ms != null }
                if (best != null) {
                    netTestResultOk = true
                    netTestResultText = getString(
                        R.string.libpanel_net_ok,
                        best.candidate.host + ":" + best.candidate.port,
                        (best.ms ?: 0L).toInt(),
                    )
                } else {
                    netTestResultOk = false
                    netTestResultText = getString(R.string.libpanel_net_ng)
                }
                libraryPanel?.refreshContent()
            }
        }
    }

    /** パネルの表紙：コレクションごとの表紙（Library.collectionCoverGame が唯一の決め方）と所属 */
    private fun panelCoverRows(): List<LibraryCoverRow> {
        val arranged = Library.arrange(store, lib, store.listRoms(), "")
        return Library.collections(lib).map { c ->
            val members = Library.collectionMembers(lib, c.id)
            val ordered = arranged.filter { it.name in members }
            val cover = Library.collectionCoverGame(lib, c.id, ordered)
            LibraryCoverRow(
                collectionId = c.id,
                name = c.name,
                coverTitle = cover?.let { store.displayTitleNoExt(it.name) },
                coverEntry = cover,
                members = ordered,
            )
        }
    }

    private fun panelSaveRestore(entry: RomStore.RomEntry) {
        val list = store.backups(entry.name)
        if (list.isEmpty()) {
            Toast.makeText(this, R.string.backup_none, Toast.LENGTH_SHORT).show()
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
                        Toast.makeText(this, if (ok) R.string.backup_restored else R.string.backup_failed, Toast.LENGTH_SHORT).show()
                        libraryPanel?.refreshContent()
                    }
                    .setNegativeButton(android.R.string.cancel, null)
                    .show()
            }
            .show()
    }

    /**
     * パネルのセーブ管理から：ステートを履歴（上書き前の世代）から戻す。
     * ゲーム中のスロット履歴（EmulatorActivity.showStateHistory）と同じ一覧＋確認の
     * ダイアログ・同じ RomStore の操作を、こちらの画面で出す
     */
    private fun panelStateHistory(entry: RomStore.RomEntry, slot: Int) {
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
                            Toast.makeText(this, getString(R.string.slot_restore_locked, slot), Toast.LENGTH_SHORT).show()
                        } else {
                            val ok = store.restoreStateHistory(entry.name, slot, hist[which])
                            Toast.makeText(this, if (ok) getString(R.string.slot_history_restored, slot) else getString(R.string.state_failed), Toast.LENGTH_SHORT).show()
                        }
                        libraryPanel?.refreshContent()
                    }
                    .show()
            }
            .show()
    }

    override fun onSaveInstanceState(outState: android.os.Bundle) {
        super.onSaveInstanceState(outState)
        folderPicker.savePending(outState) // フォルダを選んでいる最中の再生成で、選択が消えないように
        outState.putString(STATE_QUERY, query) // 探すの言葉（作り直しで絞り込みが黙って外れないように）
        outState.putBoolean(STATE_EXPORT_WITH_STATES, exportWithStates) // 書き出しの選択（ファイル選択の最中の再生成で、選択が化けないように）
        if (selecting) { // 複数選択の途中なら、選んだ内容も残す（作り直しで黙って消えないように）
            outState.putBoolean(STATE_SELECTING, true)
            outState.putStringArrayList(STATE_SELECTION, ArrayList(selection))
        }
    }

    /** 端末の「戻る」：複数選択の間は、アプリを終わらずに選択を終わる（選択中でないときは従来どおり） */
    override fun onBackPressed() {
        if (selecting) { exitSelectionMode(); return }
        super.onBackPressed()
    }

    override fun onCreateOptionsMenu(menu: Menu): Boolean {
        menuInflater.inflate(R.menu.main, menu)
        // 検索の開閉を下画面パネルへ伝える（開いたら検索ページ、閉じたら前のページ）。
        // 開閉の状態が確定した後に読むため、1 つ後にずらして作り直す
        menu.findItem(R.id.action_search)?.setOnActionExpandListener(object : MenuItem.OnActionExpandListener {
            override fun onMenuItemActionExpand(item: MenuItem): Boolean { window.decorView.post { libraryPanel?.refreshContent() }; return true }
            override fun onMenuItemActionCollapse(item: MenuItem): Boolean { window.decorView.post { libraryPanel?.refreshContent() }; return true }
        })
        (menu.findItem(R.id.action_search)?.actionView as? androidx.appcompat.widget.SearchView)?.apply {
            searchViewRef = this
            queryHint = getString(R.string.search_hint)
            if (squareUi) {
                // 正方形に近い画面では、広がった検索欄の文字（入力とヒント）も
                // タブの文字と同じ大きさにする（既定は 18sp で、タブの 24 単位より大きい）
                val dm = this@MainActivity.resources.displayMetrics
                findViewById<android.widget.EditText>(androidx.appcompat.R.id.search_src_text)
                    ?.setTextSize(android.util.TypedValue.COMPLEX_UNIT_PX,
                        SquareUi.TAB_FONT_UNITS * SquareUi.unitPx(dm.widthPixels, dm.heightPixels))
            }
            setOnQueryTextListener(object : androidx.appcompat.widget.SearchView.OnQueryTextListener {
                override fun onQueryTextSubmit(q: String) = true
                override fun onQueryTextChange(q: String): Boolean {
                    this@MainActivity.query = q
                    refresh()
                    libraryPanel?.refreshContent() // パネルの検索ページの表示も合わせる
                    return true
                }
            })
            // 作り直しで戻ってきたときは、保存してあった探す言葉を欄にも戻す
            // （欄に見えている言葉と、実際の絞り込みが食い違わないように）
            val savedQuery = this@MainActivity.query
            if (savedQuery.isNotEmpty() && query.toString() != savedQuery) setQuery(savedQuery, false)
        }
        // 正方形に近い画面では「探す」の文字もタブと同じ大きさにする
        // （ボタンの部品は表示のときに作られるため、表示直後にも合わせ直す）
        if (squareUi) findViewById<com.google.android.material.appbar.MaterialToolbar>(R.id.toolbar)?.post { alignSearchItemTextSize() }
        updateToolbarMenuItems(menu)
        // 「メニューの見た目」（シンプル・3D・ボックスアート）はいつも出す（v1.16.7）
        return true
    }

    /** メニューが出るたびに、状態で変わる項目を今の実態へ合わせ直す
     *  （作り直しのときだけ決めると、お気に入りの付け外し等がメニューへ届くまで古いままになる） */
    override fun onPrepareOptionsMenu(menu: Menu): Boolean {
        updateToolbarMenuItems(menu)
        return super.onPrepareOptionsMenu(menu)
    }

    /** ツールバーのメニューのうち、状態で変わる項目（お気に入りだけ表示の有効・無効と印、
     *  コレクション項目の名前、複数選択の出し入れ）を今の実態へ合わせる。
     *  作るとき（onCreateOptionsMenu）と、出るたび（onPrepareOptionsMenu）の両方から呼ぶ */
    private fun updateToolbarMenuItems(menu: Menu) {
        menu.findItem(R.id.action_only_fav)?.let {
            it.isChecked = runCatching { lib.getBoolean("onlyFavorites", false) }.getOrDefault(false)
            // お気に入りが 1 件も無いときは選べない（灰色）。既にオンのときは外せるよう有効のまま
            it.isEnabled = favToggleEnabled()
        }
        menu.findItem(R.id.action_collection_filter)?.let {
            // 絞り込んでいる間は、項目名にコレクションの名前を出す（今の状態がメニューから分かるように）
            val active = Library.collectionFilter(lib)?.let { id -> Library.collection(lib, id) }
            it.title = if (active != null) getString(R.string.menu_collection_current, active.name) else getString(R.string.menu_collection_filter)
        }
        // 複数選択はシンプルな一覧だけ。ボックス表示では項目自体を出さない
        // （出すと、押しても何も起きない項目が残ってしまう）
        menu.findItem(R.id.action_multi_select)?.isVisible = !boxMode() && !cartMode()
    }

    private fun pickSyncFolder() = folderPicker.pickKey("syncFolder")

    /** 第28弾：ROM 一覧の全部を見えないところで数秒ずつ起動して、止まるものを一覧にする */
    private fun runBootTest() {
        // 対象はライブラリに入り得る拡張子（RomStore.ROM_EXTS）の全ゲーム。
        // listRoms() はその集合のファイルしか返さないので、ここで更に絞らない
        // （以前の絞りでは .dmg／.mb が黙って対象から外れていた）
        val roms = store.listRoms()
        if (roms.isEmpty()) {
            // 対象が無いときも無言で戻らず、隠したゲームの空状態と同じ形で知らせる
            PadDialog(this).setTitle(R.string.menu_boot_test).setMessage(R.string.boot_test_empty)
                .setPositiveButton(android.R.string.ok, null).show()
            return
        }
        val label = android.widget.TextView(this).apply { setPadding(48, 32, 48, 32); text = getString(R.string.boot_test_progress, 0, roms.size, "") }
        var cancelled = false
        val dlg = PadDialog(this).setTitle(R.string.menu_boot_test).setView(label)
            .setNegativeButton(android.R.string.cancel) { _, _ -> cancelled = true }
            // 戻るキーで閉じたときもボタンのキャンセルと同じ印を立てる
            // （付けないと、ダイアログが閉じても裏で最後まで調べ続けてしまう）
            .setOnCancelListener { cancelled = true }
            // 画面が作り直されてダイアログが消えたときも印を立て、裏のスレッドを止める
            .setOnDismissListener { cancelled = true }
            .show()
        Thread {
            val bad = ArrayList<Pair<String, Int>>()
            var checked = 0 // 実際に起動して確かめた本数（途中でやめたときの結果表示に使う）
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
                checked++
                if (code != 0) bad += r.name to code
            }
            val stopped = cancelled
            runOnUiThread {
                // 画面が破棄されていたら結果は捨てる（破棄済みの画面へダイアログを出すと落ちる。他の裏仕事と同じ確認）
                if (isFinishing || isDestroyed) return@runOnUiThread
                runCatching { dlg.dismiss() }
                val names = resources.getStringArray(R.array.boot_test_results)
                val badList = bad.joinToString("\n") { (n, c) -> "・" + n + "：" + (names.getOrNull(c) ?: c.toString()) }
                val msg = when {
                    // 全部調べ終えた場合は従来どおり
                    !stopped && bad.isEmpty() -> getString(R.string.boot_test_all_ok, roms.size)
                    !stopped -> badList
                    // 途中でやめた場合は、調べた本数とその範囲での結果だけを出す
                    // （調べていない分まで「全部正常」とは言わない）
                    bad.isEmpty() -> getString(R.string.boot_test_partial_ok, checked, roms.size, roms.size - checked)
                    else -> getString(R.string.boot_test_partial_bad, checked, roms.size) + "\n" + badList
                }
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
            R.id.action_collection_filter -> CollectionsUi.showFilterPicker(this, lib) { onCollectionFilterPicked() }
            R.id.action_multi_select -> if (!boxMode() && !cartMode()) startSelectionMode() // 複数選択はシンプルな一覧だけ
            R.id.action_history -> startActivity(Intent(this, HistoryActivity::class.java))
            R.id.action_dupes -> dupes.launch(Intent(this, DupesActivity::class.java))
            R.id.action_hidden -> showHiddenGames()
            R.id.action_media_manage -> startActivity(Intent(this, MediaActivity::class.java))
            R.id.action_missing_games -> startActivity(Intent(this, MissingGamesActivity::class.java))
            R.id.action_boxart -> fetchBoxArt(store.listRoms())
            R.id.action_multiboot -> startMultibootReceive()
            R.id.action_backup_export -> showBackupExport()
            R.id.action_backup_import -> showBackupImport()
            R.id.action_boot_test -> runBootTest()
            R.id.action_save_sync -> showSaveSync()
            R.id.action_skin -> SkinMenu.showGlobal(this, { pickShellFileMenu.launch(arrayOf("*/*")) }, { pickShellFolderMenu.launch(null) })
            R.id.action_settings -> openGlobalSettings()
            R.id.action_update_check -> Updater.checkNow(this) // 今すぐ新しい版を確かめる（歯車メニュー。設定の中の項目と同じ）
            R.id.action_log -> LogDialog.showMenu(this)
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
                startEmulator(EmulatorActivity.intent(this, bios).apply {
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
            .setPositiveButton(android.R.string.ok) { _, _ ->
                // ゲームの実行中は戻さない（セーブデータ全体の復元と同じ歯止め）
                if (EmulatorActivity.anyGameRunning(applicationContext)) {
                    Toast.makeText(this, R.string.asb_running, Toast.LENGTH_LONG).show()
                } else {
                    importBackup.launch(arrayOf("application/zip", "application/octet-stream"))
                }
            }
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
        // 棚（別プロセス）が書いた並び順・お気に入り・所属・表紙を、このプロセスの
        // "library" の写しへ読み直してから組み立てる（古い写しで並べたり、この後の
        // 書き込みで棚の変更を巻き戻したりしないため）
        Library.syncCrossKeysFromFile(this, lib)
        // 自動判定の直しを古い結果へ届けるための 1 回だけの消去は、ここで必ず先に済ませる。
        // 前は autoBoxArt の中にあり、「ボックスアートを自動で取る」を切っていると消去自体が
        // 走らず、古い判定（例：ポケットモンスター緑＝グレー）が残り続けていた。さらに、
        // 消去より前に下の「まだ調べていないゲーム」の一覧を作っていたため、消した回の
        // refresh では判定し直しが始まらなかった。棚の構築（openCart3d）より前に済ませ、
        // この回の判定し直しの対象にも入るよう、先頭で呼ぶ
        CartColors.resetAutoOnce(lib)
        // slot. の箱（CRC で引くだけの取得元）を自動取得から外したので、slot. で保存された
        // 可能性のある自動分の箱を 1 回だけ消して取り直させる（出所の記録がある分は消さない）。
        // autoBoxArt の設定に左右されず、この回の取り直しの対象に入るよう、ここで済ませる
        BoxArt.resetSlotBoxOnce(this, store)
        // アプリの版が変わっていたら、コンパニオンの索引キャッシュを取り直す対象にする
        // （索引は週 1 でしか取り直さないため、版を上げても端末の写しが古いままでは
        // サーバー側の修正を実機で即座に確認できない）。下で解決が走るより前に済ませる
        CompanionFiles.resetCachesOnVersionChange(this)
        // 起動直後の最初の refresh は、beginSession と分け合った一覧を使う（1 回だけ）
        val all = startupRoms?.also { startupRoms = null } ?: store.listRoms()
        // 複数選択は、再読み込みでは終わらない（画面へ戻っただけで、選んだ内容が
        // 黙って消えないように）。選択は実体の鍵で持つので、並びや絞り込みが
        // 変わっても別のゲームに効くことはない。消えたゲームの分だけ落とし、
        // 帯の件数を合わせる
        if (selecting) {
            val alive = all.mapTo(HashSet()) { selKey(it) }
            if (selection.retainAll(alive)) {
                multiActionMode?.title = getString(R.string.multi_selected, selection.size)
                multiActionMode?.invalidate()
            }
        }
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
        // 3D の棚へ渡す一覧も openCart3d 側で同じ絞り込みを掛ける）
        val colFilter = Library.collectionFilter(lib)
        val inCollection = if (colFilter != null) {
            val members = Library.collectionMembers(lib, colFilter)
            // 手動の順序のときは、そのコレクションの中の順序を重ねる（コレクションがあるときだけ効く）
            Library.applyCollectionOrder(lib, colFilter, roms.filter { it.name in members })
        } else roms
        // お気に入りが無くなっていたら、お気に入りの絞り込みは「すべて」に戻す。
        // 絞り込みの並びも今のお気に入りに合わせて作り直す（お気に入りタブの出し入れ）
        if (listTab == FAV_TAB && Library.favorites(lib).isEmpty()) listTab = -1
        // コレクションモードでは、選んでいるコレクションを有効な値にそろえる
        // （選んでいたコレクションが消えていたら先頭にする。最後の 1 つが消えたら
        // コレクションモード自体が終わり、標準のタブに戻る）
        normalizeListColTab()
        setupPlatformTabs()
        lib.edit().putInt(KEY_LIST_TAB, listTab)
            .putString(KEY_LIST_COL_TAB, listColTab).apply() // 今の絞り込みを覚えておく（作り直されたときに戻すため）
        // コレクションモードのタブの絞り込み（選んでいるコレクションの所属だけ。
        // 歯車のコレクション絞り込みとは従来どおり重ねて効く）
        val colTabId = if (collectionsMode()) listColTab else null
        val shown = when {
            cartMode() -> inCollection
            colTabId != null -> { val m = Library.collectionMembers(lib, colTabId); Library.applyCollectionOrder(lib, colTabId, inCollection.filter { it.name in m }) }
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
            val last = runCatching { lib.getString("boxMenuLast", null) }.getOrNull() // 起動したゲーム（BoxMenuView の KEY_LAST と同じ記録）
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
        autoBoxArt(roms, shown)
    }

    /** ボックスアートを裏で自動で取ってくる（まだ無いものだけ。見つからなかったものは7日間は探し直さない） */
    // 4 本ずつ同時に取る（前は 1 本ずつで、見つからない名前を順に試す間ずっと待たされて遅かった）
    private val net = Executors.newFixedThreadPool(4)
    private val thumbLoader = Executors.newFixedThreadPool(2)

    override fun onDestroy() {
        if (panelHandoverOwner === this) panelHandoverOwner = null // 起動の引き継ぎの登録も消す（持ち主が終わるため）
        libraryPanel?.stop() // 画面が終わるときはパネルも閉じる（出しっぱなしはライブラリの画面が生きている間だけ）
        libraryPanel = null
        SyncProgress.removeListener(panelSyncListener) // 同期の進み具合の聞き手（onCreate で登録した分）
        Updater.removeBgListener(updateBgListener) // 項目3：帯の聞き手の登録を外す
        // 遅延ポーリングの片付け（破棄済み画面で flush が走らないように）
        deferredStartupHandler.removeCallbacks(deferredPollRunnable)
        deferredPolling = false
        // 裏の処理を片付ける（画面を作り直すたびにスレッドが残っていた）。書きかけの仕事は終わるまで待つ
        // （io は、閉じたあとに届く結果からも使うので止めない）
        net.shutdown()
        thumbLoader.shutdownNow()
        super.onDestroy()
    }
    private val boxQueued = HashSet<String>()

    /** boxQueued を積んだ時点の索引の世代（RepoArt.indexEpoch）。索引が取り直されて
     * 世代が変わっていたら、積んだ分を戻して振り分けから判定し直す */
    private var boxQueuedEpoch = -1L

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
    private fun autoBoxArt(roms: List<RomStore.RomEntry>, shown: List<RomStore.RomEntry>) {
        queueAutoArt(roms, shown)
        // コンパニオンはアートの仕事を積み終えてから積む（前は先に全件を積んでいたため、
        // 最初のアートがコンパニオン全件の後ろに並んでいた）
        autoCompanion(roms, shown)
    }

    private fun queueAutoArt(roms: List<RomStore.RomEntry>, shown: List<RomStore.RomEntry>) {
        if (!runCatching { GameConfig.globalPrefs(this).getBoolean("autoBoxArt", true) }.getOrDefault(true)) return
        CartLabels.resetMissOnce(this, store)
        CartLabels.resetLabelsOnce(this, store)
        CartLabels.resetLabelsOnce2(this, store)
        CartLabels.resetBoxLabelsOnce(this, store, roms)
        RomIdent.resetMissOnce(this, store)
        RepoArt.resetRomhackArtOnce(this, store, roms)
        // CartColors.resetAutoOnce は refresh の先頭へ移した（ここの設定に左右されず、
        // 判定し直しの一覧を作る前に済ませるため）
        // ボックスアートと、カートリッジのラベル（CartLabels）。
        // 既にアートがあるゲームも 1 回だけ仕事に出す：ロムハック項目に名前が当たるゲームは、
        // 元のゲームの画像が付いたまま残っていることがあり（取り直し移行が索引の控えの
        // 有無で片側だけ消し損ねるため）、取得側の先頭の分岐で「今の画像がその項目か」を
        // 判定させないと直らない。仕事側で振り分けるので、対象でないゲームは
        // 索引の照合だけで終わり、取得の順番・保存先・選ばれる画像は従来と全く同じ
        // 名前変更で登録名に当たらなくなったゲームは、名前の代わりに記録（名前変更で
        // 残した同一性・自動取得の出所）でも当たるようにして対象に戻す
        // （RepoArt.romhackLabelRecordHit / romhackBoxRecordHit）
        // 索引が取り直されて中身が変わっていたら、前に仕事に出した分も戻して
        // 振り分けから判定し直す（古い索引では当たらなかったロムハック項目が、
        // 新しい索引では当たることがある。この実例の中では 1 回だけという一回性のままでは、
        // 索引の写しが古い間に仕事に出たゲームは二度と判定されなかった）
        // プレイ中は自動取得の新しい仕事を始めない（走っている仕事は止めない）。
        // 積んだ印（boxQueued）も付けないので、ゲームが終わってライブラリに戻った
        // ときの refresh で改めて積まれる。判定は、同じプロセスで動いている
        // ゲームの印（EmulatorActivity.runningRomName）を使う（開発コアは別
        // プロセスのため、プロセス内の取り合いは起きず対象外）
        if (EmulatorActivity.runningRomName != null) return
        val epoch = RepoArt.indexEpoch()
        // boxQueued は、プレイ中の門番で仕事側の糸からも外すため、触るときは鍵を取る
        val todo = synchronized(boxQueued) {
            if (epoch != boxQueuedEpoch) {
                boxQueuedEpoch = epoch
                boxQueued.clear()
            }
            val t = roms.filter { it.name !in boxQueued }
            boxQueued += t.map { it.name }
            t
        }
        if (todo.isEmpty()) return
        if (net.isShutdown) return
        // 表示中のタブのゲームを先に取る（行列は先入れ先出しのため、積む順がそのまま
        // 始まる順になる。タブに出ていないゲームは従来どおりライブラリの並び順）
        val shownOrder = shown.withIndex().associate { it.value.name to it.index }
        val ordered = todo.sortedBy { shownOrder[it.name] ?: Int.MAX_VALUE }
        for (e in ordered) {
            // ボックスアートとラベルは、別の仕事として分けて出す（前は 1 件の中で直列だったため、
            // ボックスアートの候補を順に試し終わるまで、そのゲームのラベルが始まらなかった。
            // 分ければ、同じ 4 本の糸の中でラベルが並行して進む。取る順番・保存先・
            // 選ばれる画像は従来と全く同じで、終わった分から artArrived で知らせる）
            net.execute {
                if (isFinishing || isDestroyed) return@execute
                // 積んだ後にゲームが始まっていたら、この仕事は始めずに積んだ印を
                // 戻す（プレイ中は新しい取得を始めない。戻した分は、ゲームが
                // 終わってライブラリに戻ったときの refresh で積み直される）
                if (EmulatorActivity.runningRomName != null) { synchronized(boxQueued) { boxQueued.remove(e.name) }; return@execute }
                if (!(BoxArt.shouldTry(store, e.name) || runCatching { RepoArt.romhackBoxNameHit(applicationContext, e.nameWithoutExtension) }.getOrDefault(false) || runCatching { RepoArt.romhackBoxRecordHit(applicationContext, store, e) }.getOrDefault(false))) return@execute
                // ダウンロード中はポップアップを出す（ArtDownloadUi。自動・手動共通）
                ArtDownloadUi.begin(this)
                try {
                    if (runCatching { BoxArt.fetch(applicationContext, store, e) }.getOrDefault(false)) artArrived(e.name)
                } finally {
                    ArtDownloadUi.end()
                }
            }
            net.execute {
                if (isFinishing || isDestroyed) return@execute
                if (EmulatorActivity.runningRomName != null) { synchronized(boxQueued) { boxQueued.remove(e.name) }; return@execute }
                if (!(CartLabels.shouldTry(applicationContext, store, e.name) || runCatching { RepoArt.romhackLabelNameHit(applicationContext, e.nameWithoutExtension) }.getOrDefault(false) || runCatching { RepoArt.romhackLabelRecordHit(applicationContext, store, e) }.getOrDefault(false))) return@execute
                ArtDownloadUi.begin(this)
                try {
                    if (runCatching { CartLabels.fetch(applicationContext, store, e) }.getOrDefault(false)) artArrived(e.name)
                } finally {
                    ArtDownloadUi.end()
                }
            }
        }
    }

    /** コンパニオンの仕事を最後に出した時刻（ゲーム名→時刻）。解決の印（24時間）が
     * 効いている間は、同じゲームの仕事を積み直さない */
    private val companionQueuedAt = HashMap<String, Long>()

    /** 下画面コンパニオンの自動ダウンロード（2画面端末で、全体設定がオンのときだけ） */
    private fun autoCompanion(roms: List<RomStore.RomEntry>, shown: List<RomStore.RomEntry>) {
        if (!DualScreen.hasSecondScreen(this)) return
        if (!runCatching { GameConfig.globalPrefs(this).getBoolean("autoCompanion", true) }.getOrDefault(true)) return
        // プレイ中はコンパニオンの新しい仕事も始めない（アートと同じ門番。
        // 同じプール・同じプロセスで、プレイ中の取り合いになるため）
        if (EmulatorActivity.runningRomName != null) return
        if (net.isShutdown) return
        // 投入済みの控え（前は refresh のたびに全件を積み直し、アートの前に割り込み続けていた）。
        // 解決側の印も24時間のため、その間に出し直しても解決はやり直されない
        val now = System.currentTimeMillis()
        // companionQueuedAt は、プレイ中の門番で仕事側の糸からも外すため、触るときは鍵を取る
        val todo = synchronized(companionQueuedAt) {
            val t = roms.filter { now - (companionQueuedAt[it.name] ?: 0L) >= 24L * 3600 * 1000 }
            for (e in t) companionQueuedAt[e.name] = now
            t
        }
        if (todo.isEmpty()) return
        // アートと同じく、表示中のタブのゲームを先に出す
        val shownOrder = shown.withIndex().associate { it.value.name to it.index }
        for (e in todo.sortedBy { shownOrder[it.name] ?: Int.MAX_VALUE }) {
            net.execute {
                if (isFinishing || isDestroyed) return@execute
                if (EmulatorActivity.runningRomName != null) { synchronized(companionQueuedAt) { companionQueuedAt.remove(e.name) }; return@execute }
                runCatching { CompanionFiles.resolve(applicationContext, e) }
            }
        }
    }

    private lateinit var boxMenu: BoxMenuView

    /** ボックスアートのメニューか（設定 → メニューの見た目） */
    private fun boxMode() = runCatching { GameConfig.globalPrefs(this).getString("libraryStyle", "list") }.getOrNull() == "box"

    /** 「お気に入りだけ表示」を切り替えられるか（お気に入りが無いときはオンにできない。既にオンなら外すことはできる） */
    private fun favToggleEnabled() = Library.favorites(lib).isNotEmpty() || runCatching { lib.getBoolean("onlyFavorites", false) }.getOrDefault(false)

    /** ボックスアートのメニューの歯車と、3D の画面から番号なしで戻ってきたときの共通メニュー：項目の組み立ては GearMenu（カートリッジ側と共用。複製を持たない） */
    private fun showBoxMenuGear() {
        val items = GearMenu.build(
            this,
            onlyFavorites = runCatching { lib.getBoolean("onlyFavorites", false) }.getOrDefault(false),
            collectionActive = Library.collectionFilter(lib) != null,
            includeCollection = true,
            specific = getString(R.string.menu_boxart_all) to 10, // このメニュー専門（シンプルでは画面の＋ボタン）
        )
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

    // 起動時の処理（同期3種・互換表・更新チェック）の棚表示後への保留。
    // カートモードの onCreate では開始せず、棚の起動印が出た時点で
    // flushDeferredStartupTasks が 1 回だけ実行する
    private var startupTasksDeferred = false
    private var startupTasksFlushed = false
    private val deferredStartupHandler = android.os.Handler(android.os.Looper.getMainLooper())
    private var deferredPolling = false
    /** 棚表示成立の印を検出した時刻（uptimeMillis）。0 は未検出。
     *  印は Godot 主ループ開始時点で書かれ棚の初回フレームより早いため、
     *  ポーリング経由の flush だけは検出から短い猶予を置いてから行う */
    private var deferredGraceStartedAt = 0L
    private val deferredPollRunnable = object : Runnable {
        override fun run() {
            if (!startupTasksDeferred || startupTasksFlushed) { deferredPolling = false; return }
            // 棚側の Godot 起動印（filesDir/cart3d_started）が、棚を起動した
            // 時刻以降のものになっていたら棚の表示が成立したものとする
            // （失敗判定で読んでいるのと同じ印・同じ比べ方）
            val started = runCatching { java.io.File(filesDir, "cart3d_started").readText().trim().toLong() }.getOrDefault(0L)
            if (cart3dOpenedWall > 0L && started >= cart3dOpenedWall) {
                // 印の検出直後には flush せず、500ms の猶予を置く
                // （保険経路＝失敗時・復帰時の flush は従来どおり即時）
                val now = android.os.SystemClock.uptimeMillis()
                if (deferredGraceStartedAt == 0L) deferredGraceStartedAt = now
                val elapsed = now - deferredGraceStartedAt
                if (elapsed >= 500L) {
                    deferredPolling = false
                    flushDeferredStartupTasks()
                    return
                }
                deferredStartupHandler.postDelayed(this, 500L - elapsed)
                return
            }
            deferredStartupHandler.postDelayed(this, 250)
        }
    }

    /** 棚を起動したあと、起動印が出るまでポーリングする（二重に回さない） */
    private fun startDeferredPolling() {
        if (!startupTasksDeferred || startupTasksFlushed || deferredPolling) return
        deferredPolling = true
        deferredStartupHandler.postDelayed(deferredPollRunnable, 250)
    }

    /**
     * 保留した起動時の処理を 1 回だけ実行する。実行の契機は、棚の起動印の
     * 検出（ポーリング）のほか、棚の起動失敗・印が付く前にこの画面へ戻って
     * きた場合の保険（棚の結果受け取り・onResume・表示モードが棚でなくなった
     * とき）からも呼ばれる。印で二重実行は防ぐ
     */
    private fun flushDeferredStartupTasks() {
        if (!startupTasksDeferred || startupTasksFlushed) return
        startupTasksFlushed = true
        deferredPolling = false
        deferredStartupHandler.removeCallbacks(deferredPollRunnable)
        CloudSync.requestSync(applicationContext, SyncMeta.Source.LAUNCH)
        NasSync.requestSync(applicationContext, SyncMeta.Source.LAUNCH)
        FolderSync.requestSync(applicationContext, SyncMeta.Source.LAUNCH)
        runCatching { CompatTable.updateIfOld(this, GameConfig.globalPrefs(this)) }
        runCatching { Updater.checkIfDue(this) }
    }

    private var normalBg: android.graphics.drawable.Drawable? = null
    private var lastStyle: String? = null
    private var cart3dFails = 0

    /** カートリッジ表示を 3D（Godot）で出すか：カートリッジ表示で、arm64 の端末で、前に開けなかったことがない */
    private fun cart3dMode() = cartMode()

    // 棚に戻るときの復元用（選んだときの絞り込み・ゲーム・検索文字列。結果を受け取ったときに書き、棚を開くときに 1 回だけ使う）
    private val KEY_CART_RETURN_FILTER = "cartReturnFilter"
    private val KEY_CART_RETURN_GAME = "cartReturnGame"
    private val KEY_CART_RETURN_SEARCH = "cartReturnSearch"
    private val KEY_CART_RETURN_PENDING = "cartReturnPending"

    private val cart3d = registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { r ->
        cart3dOpen = false
        // 棚から戻ってきた時点で保留が残っていたら実行する（起動印が付く前に
        // 戻ってきた・棚の起動が失敗したときの保険。通常はポーリング側で
        // 実行済みで、印により二重にはならない）
        flushDeferredStartupTasks()
        noteChildClosed() // 棚を閉じたときの B の残りが、この画面の「戻る」にならないように
        // 棚が書いた "library" の変更（並び順・お気に入り・所属・表紙）を写しへ
        // 読み直してから処理する（この後で書く復元の印などで巻き戻さないため）
        Library.syncCrossKeysFromFile(this, lib)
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
        // 本人の引き直しも相手側（下の ACTION_LINK）と同じく、実体の場所（loc）が
        // 付いてきたらそちらを優先する。名前だけでは、別フォルダにある同名の実体を
        // 取り違えて、選んだのとは別の実体でゲームが始まってしまう
        // （loc が無い・合わないときだけ名前で引く）
        val entry = data.getStringExtra(CartMenuActivity.RESULT_ROM)?.let { n ->
            val loc = data.getStringExtra(CartMenuActivity.RESULT_LOC)
            val roms = store.listRoms()
            (if (!loc.isNullOrEmpty()) roms.firstOrNull { RomStore.locatorOf(it) == loc } else null)
                ?: roms.firstOrNull { it.name == n }
        }
        // 棚は開くたびに作り直されるので、そのままでは絞り込みも位置も「すべて・先頭」に
        // 戻ってしまう。選んだときに効いていた絞り込みと検索文字列（結果に付いてくる）を覚えておき、
        // 次に棚を開くとき（遊び終わって戻ったとき等）に渡して、元の場所に戻す。
        // 歯車の項目と下画面パネルの委譲でも、結果に真ん中のゲームが付いてきたら同じく覚える
        // （棚を閉じて処理する項目でも、開き直した棚が元の場所に戻るように。スタイル変更と
        // 終了の結果には真ん中のゲームが付かないので、そちらでは覚えない）
        if ((action == CartMenuActivity.ACTION_PLAY || action == CartMenuActivity.ACTION_NET || action == CartMenuActivity.ACTION_LINK ||
                action == CartMenuActivity.ACTION_SETTINGS || action == CartMenuActivity.ACTION_SYNC_NOW ||
                action == CartMenuActivity.ACTION_UPDATE_CHECK || action == CartMenuActivity.ACTION_UNHIDE ||
                action == CartMenuActivity.ACTION_REORDER) && entry != null) {
            lib.edit()
                .putString(KEY_CART_RETURN_FILTER, data.getStringExtra(CartMenuActivity.RESULT_FILTER) ?: "all")
                .putString(KEY_CART_RETURN_GAME, entry.name)
                // 検索文字列も一緒に覚える（結果に付いていないときは null で、前の印を消す）
                .putString(KEY_CART_RETURN_SEARCH, data.getStringExtra(CartMenuActivity.RESULT_SEARCH))
                .putBoolean(KEY_CART_RETURN_PENDING, true)
                .apply()
        }
        when (action) {
            CartMenuActivity.ACTION_PLAY -> entry?.let { e ->
                // 棚側の下画面パネルのステート写真からなら、そのステートを読んで起動する
                val slot = data.getIntExtra(CartMenuActivity.RESULT_STATE, -1)
                if (slot > 0) launch(e, store.stateFile(e.name, slot)) else launch(e)
            }
            CartMenuActivity.ACTION_NET -> entry?.let { e -> NetPlan.from(data)?.let { launchNet(e, it) } }
            CartMenuActivity.ACTION_LINK -> entry?.let { first ->
                // 相手の引き直しは、実体の場所（loc）が付いてきたらそちらを優先する。
                // 名前だけでは、登録フォルダ内に同名の別実体があるとき別の実体で
                // 通信が始まってしまう（loc が無い・合わないときだけ名前で引く）
                val names = data.getStringArrayListExtra(CartMenuActivity.RESULT_PARTNERS).orEmpty()
                val locs = data.getStringArrayListExtra(CartMenuActivity.RESULT_PARTNER_LOCS)
                val roms = store.listRoms()
                val partners = names.mapIndexedNotNull { i, n ->
                    val loc = locs?.getOrNull(i)
                    (if (!loc.isNullOrEmpty()) roms.firstOrNull { RomStore.locatorOf(it) == loc } else null)
                        ?: roms.firstOrNull { it.name == n }
                }
                if (partners.isNotEmpty()) startLinked(first, partners)
            }
            CartMenuActivity.ACTION_SETTINGS -> data.getIntExtra(CartMenuActivity.RESULT_ITEM, -1).let { if (it >= 0) cart3dSettingsItem(it) else showBoxMenuGear() }
            // 棚側の下画面パネルの「いますぐ同期」：同期のエンジンはプロセスをまたいで
            // 同時に走らせないため、棚（別プロセス）からは委譲だけを受けて、こちらで走らせる
            CartMenuActivity.ACTION_SYNC_NOW -> data.getStringExtra(CartMenuActivity.RESULT_BACKEND)
                ?.let { backend -> SyncUi.syncNow(this, backend, mayPresent = { !launchInFlight }) {} }
            // 棚側の下画面パネルの「今すぐ確かめる」：結果のダイアログと前面の規則は
            // 本体の画面で出すものなので、委譲を受けてこちらで Updater.checkNow を呼ぶ
            CartMenuActivity.ACTION_UPDATE_CHECK -> Updater.checkNow(this)
            // 棚側の下画面パネルの「隠したゲームを戻す」：隠す記録は本体のライブラリ保存が
            // 正なので、委譲を受けてこちらで外す
            CartMenuActivity.ACTION_UNHIDE -> data.getStringExtra(CartMenuActivity.RESULT_ROM_NAME)?.let { name ->
                Library.setHidden(lib, name, false)
                RecentGamesWidget.refresh(applicationContext)
                refresh()
            }
            // 棚側の下画面パネルの「コレクションの中を並び替える」：並び替え画面は本体の
            // 画面なので、委譲を受けてこちらで開く
            CartMenuActivity.ACTION_REORDER -> {
                if (data.getBooleanExtra(CartMenuActivity.RESULT_FAVORITES, false)) {
                    startActivity(Intent(this, ReorderActivity::class.java).putExtra(ReorderActivity.EXTRA_FAVORITES, true))
                    overridePendingTransition(0, 0) // 切り替えのアニメーションで前の画面と混ざって一瞬乱れるのを防ぐ
                } else {
                    data.getStringExtra(CartMenuActivity.RESULT_COLLECTION)?.let { id -> openCollectionReorder(id) }
                }
            }
            CartMenuActivity.ACTION_BACK -> finish()
        }
    }

    /** 重複を探す画面。ファイルが選ばれて戻ってきたら、今の一覧から探し直して個別メニューを開く
     *  （探した時点の結果ではなく、今あるファイルに対して操作するため） */
    private val dupes = registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { r ->
        val name = r.data?.getStringExtra(DupesActivity.RESULT_ROM) ?: return@registerForActivityResult
        // 実体の引き直しは、場所（loc）が付いてきたらそちらを優先する。名前だけでは、
        // 別フォルダにある同名の実体を取り違えて、選んだのとは別の実体に操作が効いてしまう
        // （loc が無い・合わないときだけ名前で引く。通信の相手側の引き直しと同じ形）
        val loc = r.data?.getStringExtra(DupesActivity.RESULT_LOC)
        val roms = store.listRoms()
        val entry = (if (!loc.isNullOrEmpty()) roms.firstOrNull { RomStore.locatorOf(it) == loc } else null)
            ?: roms.firstOrNull { it.name == name }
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
        // 棚へ渡す一覧も、最新の並び順・お気に入り・所属で作る（棚が書いた変更を読み直す）
        Library.syncCrossKeysFromFile(this, lib)
        val colTabAtOpen = listColTab
        // 一覧の構築（並び替え・全件分のヘッダー読み・ラベル引き）は件数に比例する
        // 重さがあるため裏の糸で行い、主スレッドは開く操作だけにする（前は構築が
        // 終わるまで主スレッドが止まり、件数が多いほど棚が出るのが遅くなっていた）
        io.execute {
            // 構築の全体を受け皿で包む：一覧の並び替え・色やラベルの読み・intent 内の
            // 一覧 JSON 書き出しのどこで例外が出ても（保存値の型不一致や IOException 等）、
            // そのまま漏らすと runOnUiThread に届かず cart3dOpen が戻らないため、
            // 失敗時は主スレッドで印を戻して、次に開く操作で再試行できる形にする
            runCatching {
            // 棚へ渡す一覧には、一覧側の探す言葉を混ぜない（棚の検索は棚側の状態で、
            // 混ぜると理由も解除手段も見えないままゲームが棚から消える）。並び・お気に入り等の
            // 絞り込みは従来どおり arrange とコレクション絞り込みで効かせる
            val arranged = Library.arrange(store, lib, store.listRoms(), "")
            // コレクションの絞り込みは棚にも効かせる（一覧・ボックスと同じ。歯車の
            // 「コレクションで絞り込む」で選んだ絞り込みが、棚の一覧にも反映される）
            val colFilter = Library.collectionFilter(lib)
            val roms = if (colFilter != null) {
                val members = Library.collectionMembers(lib, colFilter)
                Library.applyCollectionOrder(lib, colFilter, arranged.filter { it.name in members })
            } else arranged
            // ゲームから戻るときは、起動したときの絞り込みとゲームの位置で棚を開く（印は 1 回だけ使う）
            var startFilter: String? = null
            var startGame: String? = null
            var startSearch: String? = null
            if (runCatching { lib.getBoolean(KEY_CART_RETURN_PENDING, false) }.getOrDefault(false)) {
                startFilter = runCatching { lib.getString(KEY_CART_RETURN_FILTER, null) }.getOrNull()
                // 復元先がコレクションのタブでも、今はコレクションモードでない（歯車が
                // 「コレクションで絞り込まない」）ときは、そのタブは棚に出ないので落とす
                // （棚は標準の先頭タブで開く。一覧・ボックスと同じ正 Library.collectionsTabMode）
                if (startFilter?.startsWith("col:") == true && !Library.collectionsTabMode(lib)) startFilter = null
                startGame = runCatching { lib.getString(KEY_CART_RETURN_GAME, null) }.getOrNull()
                // 検索文字列も印から戻す（棚を開くときに検索の絞り込みも元の状態に戻るように）
                startSearch = runCatching { lib.getString(KEY_CART_RETURN_SEARCH, null) }.getOrNull()
                lib.edit().putBoolean(KEY_CART_RETURN_PENDING, false).apply()
            } else if (collectionsMode()) {
                // 印が無い開き方でも、コレクションのタブ表示で先頭でないコレクションを
                // 見ているときは、そのコレクションを棚の絞り込みとして渡す
                // （渡さないと棚のタブが先頭のコレクションになり、届いた一覧と噛み合わない）
                val cols = Library.collections(lib)
                colTabAtOpen?.takeIf { cid -> cols.any { it.id == cid } }?.let { startFilter = "col:$it" }
            }
            val intent = CartMenuActivity.intent(this, store, lib, roms, startFilter, startGame, startSearch)
            runOnUiThread {
                // 構築中にこの画面が閉じていたら開かない（結果の受け取りが来ない
                // ため、開いている印はここで戻す）
                if (isFinishing || isDestroyed) {
                    cart3dOpen = false
                    flushDeferredStartupTasks() // 棚を開けなかったときの保険：保留した処理を失わない
                } else {
                    cart3d.launch(intent)
                    overridePendingTransition(0, 0)
                    startDeferredPolling() // 棚の表示成立（起動印）を待って保留した処理を開始する
                }
            }
            }.onFailure {
                // 棚を開けなかったときは、構築中に閉じたときと同じく開いている印を
                // 戻し、保留した起動時の処理も失わないように実行する
                runOnUiThread {
                    cart3dOpen = false
                    flushDeferredStartupTasks()
                }
            }
        }
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        // 3D の棚から戻ってメニューや設定のダイアログを出したときは、そちらが前に来るまで少し待つ。
        // 待ったあとも一覧の画面が前にいる（ダイアログを閉じた・遊び終わった）ときだけ、3D の棚をまた開く
        if (hasFocus) SystemBars.hide(this)
        if (!hasFocus) hideBarsInOverflowMenu()
        if (hasFocus) window.decorView.postDelayed({ if (hasWindowFocus()) openCart3d() }, 450)
    }

    /**
     * 右上の歯車（ツールバーのオーバーフローメニュー）は AppCompat のポップアップ窓で、
     * この画面の窓とは別の窓なので、画面側の帯隠し（SystemBars.hide）は届かず、
     * 開いている間だけ端末の下のメニューが出て画面の大きさが変わっていた。
     * メニューが開いてこちらが焦点を失ったときに、ポップアップ窓の中の一覧へ
     * 同じ帯隠しをかける（ダイアログが自窓へかける PadDialog と同じ作法）。
     * ポップアップ窓は開くたびに作り直されるので、焦点を失うたびにかけ直す。
     * 実物へは AppCompat の内部部品（ActionMenuView の presenter と、その
     * オーバーフロー用ポップアップ）から辿る。辿れないときは何もしない
     * （メニュー自体の動きには触らない）。
     */
    private fun hideBarsInOverflowMenu() {
        runCatching {
            val toolbar = findViewById<com.google.android.material.appbar.MaterialToolbar>(R.id.toolbar) ?: return
            if (!toolbar.isOverflowMenuShowing()) return
            val menuView = (0 until toolbar.childCount).map { toolbar.getChildAt(it) }
                .firstOrNull { it is androidx.appcompat.widget.ActionMenuView }
                as? androidx.appcompat.widget.ActionMenuView ?: return
            val presenter = menuView.javaClass.getDeclaredField("mPresenter")
                .apply { isAccessible = true }.get(menuView) ?: return
            val helper = presenter.javaClass.getDeclaredField("mOverflowPopup")
                .apply { isAccessible = true }.get(presenter)
                as? androidx.appcompat.view.menu.MenuPopupHelper ?: return
            val list = helper.listView ?: return
            // 付いているときはその場で、まだのときは付いた直後にかける
            // （窓が前面に出る前に帯ありで描かれる隙を作らないため、両方から掛ける）
            if (list.isAttachedToWindow) SystemBars.hideInWindowOf(list)
            list.addOnAttachStateChangeListener(object : View.OnAttachStateChangeListener {
                override fun onViewAttachedToWindow(v: View) {
                    SystemBars.hideInWindowOf(v)
                    v.removeOnAttachStateChangeListener(this)
                }
                override fun onViewDetachedFromWindow(v: View) {}
            })
        }
    }

    /** 並べ替え（シンプルな一覧と 3D の棚で共通）。選択肢は自動の並びだけ（v1.16.31 で「手動」を外した）。
     *  手動の順は「手動で並び変え」の画面で保存したときに使われるもので、ここでは選ばない */
    private fun chooseSort() {
        val labels = arrayOf(getString(R.string.sort_recent), getString(R.string.sort_name), getString(R.string.sort_platform), getString(R.string.sort_added), getString(R.string.sort_playtime))
        // 選択肢の位置と保存値の対応（プレイ時間順の値 5 は手動の 4 とずれるので、位置＝値とは限らない）
        val values = intArrayOf(Library.SORT_RECENT, Library.SORT_NAME, Library.SORT_PLATFORM, Library.SORT_ADDED, Library.SORT_PLAYTIME)
        // 現在の方式が「手動」(SORT_MANUAL) のときは選択肢に無いので、印は付けない（-1）
        Library.syncCrossKeysFromFile(this, lib) // 棚で変えた並び順を、印と書き込みに反映する
        val cur = runCatching { lib.getInt("sort", Library.SORT_RECENT) }.getOrDefault(Library.SORT_RECENT)
        val checked = values.indexOf(cur)
        PadDialog(this).setTitle(R.string.menu_sort)
            .setSingleChoiceItems(labels, checked) { d, which ->
                lib.edit().putInt("sort", values[which]).commit()
                refresh()
                d.dismiss()
            }.show()
    }

    /** 並び変え専用の画面を開く（3 つのメニュー共通。戻ってきたら onResume の refresh で新しい順序が反映される） */
    private fun openReorder() {
        startActivity(Intent(this, ReorderActivity::class.java))
        overridePendingTransition(0, 0) // 切り替えのアニメーションで前の画面と混ざって一瞬乱れるのを防ぐ
    }

    /** コレクション絞り込みを選び直したあとの後処理（ツールバー経由と歯車19番で共通）。
     *  棚から委譲されたときに付いてきた復元の印は、選ぶ前の絞り込みのもの。
     *  選び直した結果と食い違う印のまま棚を開くと、古い絞り込みへ戻って
     *  しまうので、食い違うときは印を消す（選び直した結果が正）。
     *  同じコレクションを選び直したときは印を残し、元の場所に戻す */
    private fun onCollectionFilterPicked() {
        val recorded = runCatching { lib.getString(KEY_CART_RETURN_FILTER, null) }.getOrNull()
        val newCol = Library.collectionFilter(lib)
        val consistent = if (newCol != null) recorded == "col:$newCol"
            else recorded == null || !recorded.startsWith("col:")
        if (!consistent) lib.edit().putBoolean(KEY_CART_RETURN_PENDING, false).apply()
        invalidateOptionsMenu(); refresh()
    }

    /** 歯車のメニューの項目（3D の棚から番号で受け取ることもある） */
    private fun cart3dSettingsItem(which: Int) {
        when (which) {
            // 切り替えのアニメーションでメニューの画面と混ざって一瞬乱れるのを防ぐ（v1.16.10）
            0 -> { openGlobalSettings(); overridePendingTransition(0, 0) }
            1 -> chooseSort()
            2 -> {
                val now = runCatching { lib.getBoolean("onlyFavorites", false) }.getOrDefault(false)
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
            19 -> CollectionsUi.showFilterPicker(this, lib) { onCollectionFilterPicked() } // コレクションで絞り込む（シンプル・ボックスの一覧に効く。棚へ渡す一覧も openCart3d で絞る）
            20 -> startActivity(Intent(this, HistoryActivity::class.java)) // プレイ履歴（シンプルメニューと共通。v1.0.9 で追加された項目が歯車側に無かった）
            21 -> dupes.launch(Intent(this, DupesActivity::class.java)) // 重複したゲームを探す（同上）
            22 -> showHiddenGames() // 隠したゲーム（同上）
            24 -> startActivity(Intent(this, MediaActivity::class.java)) // 画面写真と録画の管理（歯車共通）
            25 -> startActivity(Intent(this, MissingGamesActivity::class.java)) // 見つからないゲームの整理（歯車共通）
            11 -> startMultibootReceive() // マルチブート受信
            12 -> showBackupExport() // セーブを一括で書き出す
            13 -> showBackupImport() // バックアップから戻す
            14 -> runBootTest() // 全部のゲームを起動して確かめる
            15 -> showSaveSync() // セーブをパソコンと共有
            26 -> SkinMenu.showGlobal(this, { pickShellFileMenu.launch(arrayOf("*/*")) }, { pickShellFolderMenu.launch(null) }) // スキン（設定のスキン項目を全て出す）
            16 -> LogDialog.showMenu(this) // ログ（ログを見る／落ちたときのログの2項目）
            17 -> showAbout() // このアプリについて
            23 -> Updater.checkNow(this) // 今すぐ新しい版を確かめる（歯車メニュー。設定の中の項目と同じ）
            4 -> findViewById<View>(R.id.add)?.performClick() // ゲームを追加（+ ボタンのダイアログそのもの）
            // 未知の番号は何もしない（受け皿で別の項目の動作になる事故を防ぐ。
            // 番号 4 も以前はこの受け皿で偶然正しく動いていたが、明示分岐へ移した）
            else -> Unit
        }
    }

    /** ゲーム一覧の表示：一覧（いつもの）かカートリッジか */
    private fun cartMode() = runCatching { GameConfig.globalPrefs(this).getString("libraryStyle", "list") }.getOrNull() == "cart" && cartAvailable()

    /** カートリッジ表示（3D の棚）を使える端末か：Godot を入れている arm64 の端末で、この版で開けなかったことがない */
    private fun cartAvailable() = CartMenuActivity.supported() && runCatching { lib.getLong("cart3dBrokenVer", -1L) }.getOrDefault(-1L) != appVersion()

    /** アプリの版（開けなかった印は、アプリを更新したら消えて、もう一度試す） */
    private fun appVersion(): Long = runCatching {
        androidx.core.content.pm.PackageInfoCompat.getLongVersionCode(packageManager.getPackageInfo(packageName, 0))
    }.getOrDefault(0L)

    /**
     * バッテリー表示の置き場所：ツールバーの右端（メニューボタンの左）。
     * ボックス表示でもツールバーはそのまま出るので、置き場所は一覧と同じ。
     * 3D の棚のときは棚の画面（CartMenuActivity）側に出るので、こちらはツールバー側に置いたままにする。
     */
    private fun placeBattery() {
        val v = batteryView ?: return
        val toolbar = findViewById<com.google.android.material.appbar.MaterialToolbar>(R.id.toolbar) ?: return
        if (v.parent === toolbar) return
        (v.parent as? ViewGroup)?.removeView(v)
        val lp = androidx.appcompat.widget.Toolbar.LayoutParams(
            ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT,
            android.view.Gravity.END or android.view.Gravity.CENTER_VERTICAL
        )
        // バッテリーは常に子の先頭に入れ、先に実幅を測らせる。ツールバーは
        // 子の順に測るため、末尾に追加すると、タブの並び（横スクロールの
        // 入れ物）が残り幅を全部取ってしまい、バッテリーの幅が 0 になって
        // 表示されなかった（720×720・4:3・3:4・5:4 で実測。帯に全てが
        // 収まる 16:9 では、末尾でも先頭でも測られる幅と gravity（END）に
        // よる並び「タブ｜バッテリー｜探す｜歯車」は同じで、表示は変わらない）。
        // 先に測らせれば、縮むのはスクロール域のほうになる。充電で幅が
        // 変わっても、測り直しのたびに同じ順で配分される
        toolbar.addView(v, 0, lp)
    }

    /**
     * スマホ（AYN Thor 以外）では、ボックスアートメニューを開いている間は常に横向き表示にする
     * （端末を縦に持っても横向きのまま）。ボックスでなくなったら元の向きの扱い
     * （未指定＝manifest に指定が無い従来の状態）に戻す。
     * AYN Thor では向きに一切触らない（2画面表示など現状維持）。
     * 横向きの左右はセンサーで切り替わる（ゲーム中の「横向き」設定と同じ
     * SCREEN_ORIENTATION_SENSOR_LANDSCAPE）。設定画面などの別画面やゲーム中の向きには波及しない
     * （requestedOrientation はこの画面だけの指定）。
     * 呼び出しは表示切替の唯一の経路 applyViewMode からだけ。起動・作り直し（onCreate）、
     * 設定で表示を変えて戻ったとき（onResume）、歯車・表示モードの切替、棚からの切替の
     * 全てがここを通る。ゲームや設定から戻ったときは指定がこの画面に残っているので固定は続き、
     * 作り直された場合は onCreate の applyViewMode で掛け直される。
     */
    private fun applyBoxOrientation(boxShown: Boolean) {
        if (MenuKeys.isAynThor()) return
        val want = if (boxShown) android.content.pm.ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE
            else android.content.pm.ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED
        if (requestedOrientation != want) requestedOrientation = want
    }

    private fun applyViewMode() {
        // 複数選択はシンプルな一覧だけのものなので、ほかの見た目へ切り替わるときは終わる
        if (selecting && (boxMode() || cartMode())) exitSelectionMode()
        // カートリッジ表示は 3D の棚（別の画面）だけ。後ろはいつもシンプルな一覧
        val in3d = cart3dMode()
        val box = boxMode()
        applyBoxOrientation(box && !in3d)
        if (in3d && !startupPending) openCart3d() // 起動直後の権限・ボタン合わせが終わってから開く
        // 3D の棚のときは、後ろのシンプルな一覧を見せない（設定やゲームの追加のダイアログ、遊び終わったあとも、
        // シンプルな一覧に戻ったように見えていた）。棚と同じ色の無地にする。
        // ボックス表示ではツールバーをそのまま出す（上の帯はシンプルな一覧と共通の部品。
        // 以前はボックス側が帯を自前で描いていたが、実機で位置・大きさが食い違った）
        findViewById<View>(R.id.toolbar)?.let { (it.parent as? View)?.visibility = if (in3d) View.GONE else View.VISIBLE }
        placeBattery()
        findViewById<View>(R.id.add)?.visibility = if (in3d || box) View.INVISIBLE else View.VISIBLE
        // ふだんの背景（テーマの色）は残しておいて戻す（前は透明にしてしまい、シンプルな一覧の背景が真っ黒になっていた）
        if (normalBg == null) normalBg = window.decorView.background ?: android.graphics.drawable.ColorDrawable(
            android.util.TypedValue().also { theme.resolveAttribute(android.R.attr.colorBackground, it, true) }.data)
        if (in3d) window.decorView.setBackgroundColor(0xFF000000.toInt()) else window.decorView.background = normalBg
        // 棚モードの間は同期帯・更新帯も出さない（棚表示中の同期表示は棚側の
        // 帯が担う。帯そのものの仕組みは通常モード側で従来どおり使う）
        if (in3d) {
            syncBar?.visibility = View.GONE
            updateBar?.visibility = View.GONE
        }
        // 表示が棚でなくなったら（棚が開けない端末と判定された・表示切替）、
        // 保留した起動時の処理を実行する（処理が失われないための保険）
        if (!in3d) flushDeferredStartupTasks()
        findViewById<View>(R.id.list).visibility = if (in3d || box) View.INVISIBLE else View.VISIBLE
        boxMenu.visibility = if (box && !in3d) View.VISIBLE else View.GONE
        // 上下の帯はシンプルな一覧と同じく隠したままにする（この画面の帯は
        // SystemBars.hide で隠すのが決まりで、窓の収まりも onCreate で端まで
        // 使う形に統一済み）。前はここで show を呼んでいたため、表示モードを
        // 適用するたびに帯が出て、焦点が戻って隠し直されるまで残ることがあった
        SystemBars.hide(this)
        if (box && !in3d) boxMenu.requestFocus()
        // ツールバーのタブの印を表示中のメニュー（ボックスならボックス側）の絞り込みに合わせる
        setupPlatformTabs()
        invalidateOptionsMenu()
    }

    /** ボックスアートとカートリッジのラベルを裏で取ってくる（取れたものから一覧に出る） */
    private fun fetchBoxArt(list: List<RomStore.RomEntry>) {
        Toast.makeText(this, R.string.boxart_fetching, Toast.LENGTH_SHORT).show()
        io.execute {
            // ダウンロード中はポップアップを出す（ArtDownloadUi。自動・手動共通）
            ArtDownloadUi.begin(this)
            try {
                var got = 0
                var gotLabel = 0
                for (e in list) {
                    // 一括取得は「見つからなかった印」を見る：印が新しいゲームは探し直さない
                    // （従来は印を見ず、無いゲームの全探索を一括のたびに繰り返していた。
                    // 個別の取得は従来どおり印を迂回する）。自動の振り分けと同じく、
                    // ロムハック項目に当たるゲームは印があっても取得側に判定させる
                    val box = if (BoxArt.shouldTry(store, e.name) ||
                        runCatching { RepoArt.romhackBoxNameHit(applicationContext, e.nameWithoutExtension) }.getOrDefault(false) ||
                        runCatching { RepoArt.romhackBoxRecordHit(applicationContext, store, e) }.getOrDefault(false)) {
                        runCatching { BoxArt.fetch(this, store, e) }.getOrDefault(false)
                    } else BoxArt.file(store, e.name).exists()
                    val label = if (CartLabels.shouldTry(applicationContext, store, e.name) ||
                        runCatching { RepoArt.romhackLabelNameHit(applicationContext, e.nameWithoutExtension) }.getOrDefault(false) ||
                        runCatching { RepoArt.romhackLabelRecordHit(applicationContext, store, e) }.getOrDefault(false)) {
                        runCatching { CartLabels.fetch(this, store, e) }.getOrDefault(false)
                    } else CartLabels.hasLabel(applicationContext, store, e.name)
                    if (box) ++got
                    if (label) ++gotLabel
                    if (box || label) runOnUiThread { adapter.notifyDataSetChanged(); boxMenu.refreshArt() }
                }
                runOnUiThread {
                    Toast.makeText(this, getString(R.string.boxart_label_done, got, list.size, gotLabel), Toast.LENGTH_LONG).show()
                    if (got > 0) RecentGamesWidget.refresh(applicationContext)
                }
            } finally {
                ArtDownloadUi.end()
            }
        }
    }

    /**
     * 個別メニューの「ボックスアートを取ってくる」（1本だけ）。
     * libretro の候補と自前置き場の候補（custom / romhack）が合わせて複数あれば、
     * 小さい画像で並べて選んでもらい、1つだけなら今までどおり自動で付ける。
     * 候補が無ければ、今までどおりの取得（slot. の立体の箱など）に任せる。
     * カートリッジのラベルは今までどおり自動で取る（この項目は前から一緒に取っていた）
     */
    private fun fetchBoxArtInteractive(entry: RomStore.RomEntry) {
        Toast.makeText(this, R.string.boxart_fetching, Toast.LENGTH_SHORT).show()
        io.execute {
          // 取得中の印（ボックス側。ArtInFlight）。自動取得やほかの取得が同じゲームを
          // 取っている間は、候補のダウンロードからやり直さない（その取得で届く）。
          // 印は選ぶ画面の結果まで持ち、done・やめた場合・画面が終わった場合に外す
          val boxKey = ArtInFlight.key(store, entry.name, "box")
          if (!ArtInFlight.begin(boxKey)) {
              runOnUiThread { Toast.makeText(this, getString(R.string.boxart_done, 0, 1), Toast.LENGTH_LONG).show() }
              return@execute
          }
          // ダウンロード中はポップアップを出す（ArtDownloadUi。自動・手動共通）
          ArtDownloadUi.begin(this)
          try {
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
            // 自前置き場（mgba-art-labels）の候補（custom / romhack）も用意する。
            // 合わせて複数あるときだけ選ぶ画面に混ぜる（候補が全部で1つだけなら今までと挙動を変えない）
            val repoGot = ArrayList<Pair<RepoArt.Candidate, java.io.File>>()
            for ((i, c) in runCatching { RepoArt.boxCandidates(applicationContext, entry) }.getOrDefault(emptyList()).withIndex()) {
                val f = java.io.File(dir, "repobox_" + i + ".png")
                if (runCatching { RepoArt.candidateThumb(c, f) }.getOrDefault(false)) repoGot += c to f
            }
            fun done(ok: Boolean) {
                ArtInFlight.end(boxKey) // 取得中の印を外す（この先の経路は全てここを通る）
                runOnUiThread {
                    if (ok) { adapter.notifyDataSetChanged(); boxMenu.refreshArt(); RecentGamesWidget.refresh(applicationContext) }
                    Toast.makeText(this, getString(R.string.boxart_done, if (ok) 1 else 0, 1), Toast.LENGTH_LONG).show()
                }
            }
            when {
                got.size + repoGot.size >= 2 -> runOnUiThread {
                    if (isFinishing || isDestroyed) { ArtInFlight.end(boxKey); return@runOnUiThread }
                    val items = got.map { ArtPicker.Item(it.second, it.first.caption) } +
                        repoGot.map { ArtPicker.Item(it.second, it.first.caption) }
                    ArtPicker.show(this, getString(R.string.artpick_title), items,
                        onCancel = { ArtInFlight.end(boxKey) }) { which ->
                        io.execute {
                            // 選んだ候補の画像の取得・保存の間もポップアップを出す
                            ArtDownloadUi.begin(this)
                            try {
                                if (which < got.size) {
                                    val bytes = runCatching { got[which].second.readBytes() }.getOrNull()
                                    done(bytes != null && BoxArt.saveFetched(applicationContext, store, entry, bytes))
                                } else {
                                    // 置き場の候補：選択を保存して付ける（以降の自動の取得でもその選択を使う）。
                                    // 選ぶ画面用に取った中身を使い回し、取り直さない
                                    val picked = repoGot[which - got.size]
                                    done(runCatching { RepoArt.applyBoxCandidateFile(applicationContext, store, entry, picked.first, picked.second) }.getOrDefault(false))
                                }
                            } finally {
                                ArtDownloadUi.end()
                            }
                        }
                    }
                }
                got.size == 1 -> {
                    val bytes = runCatching { got[0].second.readBytes() }.getOrNull()
                    done(bytes != null && BoxArt.saveFetched(applicationContext, store, entry, bytes))
                }
                else -> {
                    // libretro に候補が無い：今までどおりの取得に任せる（slot. など）。
                    // 取得中の印は fetch 側が取り直すので、ここで外しておく
                    ArtInFlight.end(boxKey)
                    done(runCatching { BoxArt.fetch(applicationContext, store, entry) }.getOrDefault(false))
                }
            }
          } finally {
            ArtDownloadUi.end()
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
            // ダウンロード中はポップアップを出す（ArtDownloadUi。自動・手動共通）
            ArtDownloadUi.begin(this)
            try {
                val bytes = runCatching { BoxArt.downloadUrl(url) }.getOrNull()
                val ok = bytes != null && BoxArt.saveFetched(applicationContext, store, entry, bytes)
                runOnUiThread {
                    if (ok) {
                        adapter.notifyDataSetChanged(); boxMenu.refreshArt(); RecentGamesWidget.refresh(applicationContext)
                        Toast.makeText(this, getString(R.string.boxart_done, 1, 1), Toast.LENGTH_LONG).show()
                    } else {
                        Toast.makeText(this, R.string.art_url_failed, Toast.LENGTH_LONG).show()
                    }
                }
            } finally {
                ArtDownloadUi.end()
            }
        }
    }

    /** ラベルをまとめて取ってくる（カートリッジメニューの歯車だけに出す。進み具合の出し方はボックスアートの一括取得と同じ） */
    private fun fetchLabels(list: List<RomStore.RomEntry>) {
        Toast.makeText(this, R.string.label_fetching, Toast.LENGTH_SHORT).show()
        io.execute {
            // ダウンロード中はポップアップを出す（ArtDownloadUi。自動・手動共通）
            ArtDownloadUi.begin(this)
            try {
                var got = 0
                for (e in list) {
                    // 一括取得は「見つからなかった印」を見る（fetchBoxArt と同じ）
                    val label = if (CartLabels.shouldTry(applicationContext, store, e.name) ||
                        runCatching { RepoArt.romhackLabelNameHit(applicationContext, e.nameWithoutExtension) }.getOrDefault(false) ||
                        runCatching { RepoArt.romhackLabelRecordHit(applicationContext, store, e) }.getOrDefault(false)) {
                        runCatching { CartLabels.fetch(this, store, e) }.getOrDefault(false)
                    } else CartLabels.hasLabel(applicationContext, store, e.name)
                    if (label) { ++got; runOnUiThread { adapter.notifyDataSetChanged(); boxMenu.refreshArt() } }
                }
                runOnUiThread { Toast.makeText(this, getString(R.string.label_done, got, list.size), Toast.LENGTH_LONG).show() }
            } finally {
                ArtDownloadUi.end()
            }
        }
    }

    private fun importRoms(uris: List<Uri>, launchAfter: Boolean = false) {
        // 「開く」で渡されて取り込み後にそのまま起動する経路も、起動の途中として扱う
        // （この前面化の onResume の同期のお知らせが、起動の直前に重ならないように）
        if (launchAfter) launchInFlight = true
        Toast.makeText(this, R.string.importing, Toast.LENGTH_SHORT).show()
        io.execute {
            val done = uris.mapNotNull { runCatching { store.importRom(it) }.getOrNull() }
            runOnUiThread {
                val failed = uris.size - done.size
                if (failed > 0) Toast.makeText(this, getString(R.string.import_failed, failed), Toast.LENGTH_LONG).show()
                refresh()
                // 取り込み後そのまま起動する経路も、通常の起動と同じ同期の警告判定を通す
                if (launchAfter && done.size == 1) {
                    val f = done[0]
                    withSyncLaunchWarning(f.name) { startEmulator(EmulatorActivity.intent(this, f)) }
                }
            }
        }
    }

    /** 第一回：セーブのないゲームを始めるとき、RetroArch などのセーブのフォルダを選ぶか聞く（1 回だけ） */
    /** ほかのエミュレーターのセーブのフォルダを選び、取り込むか・そのまま使うかを決めてから始める */
    private fun pickOtherSavesThenLaunch(entry: RomStore.RomEntry) {
        // 選んでいる間に画面が作り直されても始められるよう、キー方式でゲームの名前を引数に渡す
        folderPicker.pickKey("otherSavesLaunch", OtherSaves.retroArchUri, entry.name)
    }

    /**
     * ゲームの起動。loadState を渡すと、そのステートを読んで起動する
     * （EmulatorActivity の EXTRA_LOAD_STATE の既存の経路。パネルのステート写真ページ用）
     */
    private fun launch(entry: RomStore.RomEntry, loadState: java.io.File? = null) {
        launchInFlight = true // ここから先は起動の途中。同期のお知らせは次の前面化まで出さない
        withSyncLaunchWarning(entry.name) { launchChecked(entry, loadState) }
    }

    /**
     * 同期が終わっていないゲームは、始める前に知らせる（項目24）。
     * 「遊ぶ」は常に出すので、起動が永久に止まることはない。
     * 通常の起動以外の経路（通信プレイ・リンク・取り込み後そのまま起動）も
     * 同じ判定を通すための共用部品：知らせが要るときはダイアログを出し、
     * 「遊ぶ」で [proceed] を呼ぶ。要らないときはそのまま呼ぶ。
     */
    private fun withSyncLaunchWarning(romName: String, proceed: () -> Unit) {
        val kind = SyncExtra.launchWarningKind(this, store, romName)
        if (kind != null) {
            val messageRes = if (kind == SyncState.GameSync.CONFLICT)
                R.string.sync_launch_warn_conflict_message
            else R.string.sync_launch_warn_message
            PadDialog(this)
                .setTitle(R.string.sync_launch_warn_title)
                .setMessage(getString(messageRes, store.displayTitle(romName)))
                .setPositiveButton(R.string.sync_launch_warn_play) { _, _ -> proceed() }
                .setNegativeButton(android.R.string.cancel, null)
                .show()
        } else proceed()
    }

    private fun launchChecked(entry: RomStore.RomEntry, loadState: java.io.File? = null) {
        if (OtherSaves.shouldAsk(this) && !store.saveFile(entry.name).exists()) {
            OtherSaves.markAsked(this)
            PadDialog(this)
                .setTitle(R.string.other_save_ask_title)
                .setMessage(R.string.other_save_ask_message)
                .setPositiveButton(R.string.other_save_ask_choose) { _, _ -> pickOtherSavesThenLaunch(entry) }
                .setNegativeButton(R.string.other_save_ask_later) { _, _ -> launchNow(entry, loadState) }
                .setOnCancelListener { launchNow(entry, loadState) }
                .show()
            return
        }
        launchNow(entry, loadState)
    }

    /** 起動の Intent へ、読むステートを付ける（付けないときは何もしない） */
    private fun withLoadState(intent: Intent, loadState: java.io.File?): Intent =
        if (loadState != null) intent.putExtra(EmulatorActivity.EXTRA_LOAD_STATE, loadState.absolutePath) else intent

    private fun launchNow(entry: RomStore.RomEntry, loadState: java.io.File? = null) {
        // 一覧に戻ったとき、ボックスアートメニューの位置を起動したゲームへ戻すため覚えておく
        // （遊んでいる間にこの画面が作り直されても、SharedPreferences の記録から復元できる）
        boxMenu.noteLaunched(entry)
        GameShortcuts.pushRecent(this, store, entry.name)
        val file = entry.file
        if (file != null) {
            // GB メモリカートリッジのまとめ ROM なら、中のゲームを選ぶ
            // （ステートを読んで起動するときは、ステートが属する ROM そのものを直接起動する）
            if (loadState == null && entry.extension in setOf("gb", "gbc") && file.length() in 0x80000L..0x800000L) {
                io.execute {
                    val data = runCatching { file.readBytes() }.getOrNull()
                    val games = data?.let { GbMemory.find(it) } ?: emptyList()
                    runOnUiThread {
                        if (games.isEmpty() || data == null) startEmulator(EmulatorActivity.intent(this, file))
                        else chooseGbMemoryGame(entry, file, data, games)
                    }
                }
                return
            }
            startEmulator(withLoadState(EmulatorActivity.intent(this, file), loadState))
            return
        }
        // フォルダの ROM：コピーせずに開けるならそのまま（設定で切り替え）
        if (runCatching { GameConfig.globalPrefs(this).getBoolean("safDirect", false) }.getOrDefault(false)) {
            store.openDirect(entry)?.let { direct ->
                startEmulator(withLoadState(EmulatorActivity.intent(this, direct).putExtra(EmulatorActivity.EXTRA_ROM_NAME, entry.name), loadState))
                return
            }
        }
        // 開けなければ一時コピーを作ってから起動（起動用は中身全体を確かめる厳密な用意）
        io.execute {
            val f = store.prepareForLaunchVerified(entry)
            runOnUiThread {
                if (f == null) Toast.makeText(this, R.string.load_failed, Toast.LENGTH_LONG).show()
                else startEmulator(withLoadState(EmulatorActivity.intent(this, f), loadState))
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
                    startEmulator(EmulatorActivity.intent(this, file))
                    return@setItems
                }
                val g = games[which - 1]
                val safe = g.title.replace(Regex("[^A-Za-z0-9 _-]"), "_")
                // 同じ題名のゲームが複数あるときは、まとめ ROM 内の位置も名前に含める
                // （題名だけでは取り出し先が同じファイルになって上書きされ、セーブも共有されてしまう。
                //  題名が重ならないときは従来どおりの名前のまま＝今までのセーブの対応もそのまま）
                val dup = games.count { it.title.replace(Regex("[^A-Za-z0-9 _-]"), "_") == safe } > 1
                val tag = if (dup) safe + "_" + Integer.toHexString(g.offset) else safe
                val dir = java.io.File(cacheDir, "gbmemory").apply { mkdirs() }
                val out = java.io.File(dir, entry.nameWithoutExtension + "_" + tag + ".gbc")
                // 取り出しの書き込みが失敗したら、起動せずに知らせる
                // （失敗を捨てて進むと、無い・書きかけのファイルで起動処理に進んでしまう）
                val written = runCatching { out.writeBytes(GbMemory.extract(data, g)) }.isSuccess
                if (!written) {
                    Toast.makeText(this, R.string.load_failed, Toast.LENGTH_LONG).show()
                    return@setItems
                }
                // セーブはゲームごとに分ける
                startEmulator(EmulatorActivity.intent(this, out).putExtra(EmulatorActivity.EXTRA_ROM_NAME, entry.nameWithoutExtension + " - " + tag + ".gbc"))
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
        // ボックスアート／スキン／通信プレイ／ROM を調べる／ホーム画面に追加／削除。
        // ボックスアートと通信プレイは、中の項目を第2のダイアログにまとめたグループ項目。
        val items = ArrayList<Pair<String, () -> Unit>>()
        items += getString(R.string.rom_play) to { launch(entry) }
        items += getString(R.string.rom_settings) to { openGameSettings(entry, origin) }
        items += getString(R.string.menu_cheats) to { CheatsActivity.open(this, entry.name) }
        items += getString(R.string.pgm_saveEditor_title) to { SaveEditActivity.open(this, entry.name) }
        items += getString(R.string.pgm_cat_savedata) to { showSaveDataMenu(entry) }
        if (entry.extension.lowercase() in setOf("gb", "gbc") && GbCamera.isCameraHeader(store.headerBytes(entry))) {
            // ポケットカメラのゲームだけ：セーブの中の写真を見る
            items += getString(R.string.camera_album_title) to { CameraAlbumActivity.open(this, entry.name) }
        }
        items += getString(if (entry.name in Library.favorites(lib)) R.string.rom_unfavorite else R.string.rom_favorite) to {
            Library.toggleFavorite(lib, entry.name)
            RecentGamesWidget.refresh(applicationContext) // お気に入りモードのウィジェットへ反映
            refresh()
        }
        items += SyncUi.gameMenuLabel(this, store, entry.name) to {
            SyncUi.showGameState(this, store, entry.name)
        }
        items += getString(R.string.sync_game_destinations) to {
            // 同期先を選ぶ（項目7＋リスト11の8）。データ自体は消さない（お気に入りと同じ作り）
            SyncUi.showGameDestinations(this, store, entry.name) { refresh() }
        }
        items += getString(if (SyncExtra.isProtectedGame(this, store, entry.name)) R.string.sync_unprotect_game else R.string.sync_protect_game) to {
            // セーブの上書き保護（項目22）：同期で端末側のセーブが上書きされなくなる（送信は従来どおり）
            SyncExtra.setProtectedGame(this, store, entry.name, !SyncExtra.isProtectedGame(this, store, entry.name))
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
        items += getString(R.string.rom_rename) to { renameRom(entry) }
        items += getString(R.string.rom_boxart_group) to { showBoxArtMenu(entry) }
        items += getString(R.string.menu_shell) to { SkinMenu.showForGame(this, store, entry) }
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

    /**
     * 個別メニューの「セーブデータ」：「このゲームの設定」を開かず、設定の中の
     * セーブデータの項目（場所を開く／直接取り込む／共有する／選択する）を直接出す。
     * 中身は SaveDataUi（棚の個別メニューと共用）
     */
    private fun showSaveDataMenu(entry: RomStore.RomEntry) {
        val ui = SaveDataUi(this, store, entry.name, pickSaveDirectMenu)
        pendingSaveData = ui
        ui.showMenu()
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
            .setPositiveButton(android.R.string.ok) { _, _ ->
                store.setMemo(entry.name, input.text.toString())
                refresh() // 一覧の行のメモ表示へ反映（表示名の編集と同じ流儀）
                libraryPanel?.refreshContent() // パネルのメモ表示も合わせる（フォーカス変化が起きない並び順でも追随させる）
            }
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
                libraryPanel?.refreshContent() // パネルのタイトル表示も合わせる（フォーカス変化が起きない並び順でも追随させる）
            }
            .setNegativeButton(android.R.string.cancel, null)
            .show()
        d.setOnDismissListener { noteChildClosed() }
    }

    /**
     * ファイル名を変更する（拡張子は変えず、名前の部分だけ）。
     * 変更すると、セーブ・ステート・設定など、そのゲームに関連するものも全て新しい名前へ
     * 付け替わる（RomRename）。付け替え先が既にあるときは、何も変えずにその旨を出す。
     * フォルダのゲームの付け替えは裏で時間がかかることがあるので、処理は裏の糸で行う
     */
    private fun renameRom(entry: RomStore.RomEntry) {
        val input = EditText(this).apply {
            setText(entry.nameWithoutExtension)
            inputType = InputType.TYPE_CLASS_TEXT
            setSelection(text.length)
        }
        val d = PadDialog(this)
            .setTitle(R.string.rom_rename)
            .setView(input)
            .setPositiveButton(android.R.string.ok) { _, _ ->
                val newBase = input.text.toString()
                // 付け替えの間は処理中の表示を出す（無いと画面が止まって見える）
                val busyDlg = RomRename.showBusy(this)
                busyDlg?.setOnDismissListener { noteChildClosed() }
                io.execute {
                    val r = RomRename.rename(applicationContext, store, entry, newBase)
                    runOnUiThread {
                        if (busyDlg != null && busyDlg.isShowing) runCatching { busyDlg.dismiss() }
                        if (isFinishing || isDestroyed) return@runOnUiThread
                        when (r.outcome) {
                            RomRename.Outcome.DONE -> {
                                RecentGamesWidget.refresh(applicationContext) // ウィジェットの行の名前へ反映
                                Toast.makeText(this, R.string.rom_rename_done, Toast.LENGTH_SHORT).show()
                                refresh()
                                libraryPanel?.refreshContent() // パネルは旧名の項目を捕まえたままなので、新名のゲームへ作り直す
                            }
                            RomRename.Outcome.SHARED ->
                                Toast.makeText(this, R.string.rom_rename_shared, Toast.LENGTH_LONG).show()
                            RomRename.Outcome.EXISTS ->
                                Toast.makeText(this, getString(R.string.rom_rename_exists, r.newName ?: ""), Toast.LENGTH_LONG).show()
                            RomRename.Outcome.INVALID ->
                                Toast.makeText(this, R.string.rom_rename_invalid, Toast.LENGTH_LONG).show()
                            RomRename.Outcome.FAILED ->
                                Toast.makeText(this, R.string.rom_rename_failed, Toast.LENGTH_LONG).show()
                        }
                    }
                }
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
        launchInFlight = true // 起動の途中（同期のお知らせは次の前面化まで出さない）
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
                        val partner = store.prepareForLaunchVerified(candidates[which])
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
            val f = store.prepareForLaunchVerified(entry)
            runOnUiThread {
                if (f == null) {
                    Toast.makeText(this, R.string.load_failed, Toast.LENGTH_LONG).show()
                    return@runOnUiThread
                }
                // 通信プレイの起動も、通常の起動と同じ同期の警告判定を通す
                withSyncLaunchWarning(entry.name) {
                    startEmulator(EmulatorActivity.intent(this, f).apply { plan.putInto(this) })
                }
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
        launchInFlight = true // 起動の途中（同期のお知らせは次の前面化まで出さない）
        io.execute {
            val f1 = store.prepareForLaunchVerified(first)
            val others = partners.map { store.prepareForLaunchVerified(it) }
            runOnUiThread {
                if (f1 == null || others.any { it == null }) Toast.makeText(this, R.string.load_failed, Toast.LENGTH_LONG).show()
                // リンク起動も、通常の起動と同じ同期の警告判定を通す
                else withSyncLaunchWarning(first.name) {
                    startEmulator(EmulatorActivity.intentLinked(this, f1, others.filterNotNull()))
                }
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
        if (!selection.remove(selKey(rom))) selection += selKey(rom)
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
            val entries = selectedEntries()
            when (item.itemId) {
                R.id.multi_add_collection -> bulkPickCollection(entries)
                R.id.multi_add_favorite -> bulkSetFavorite(entries, true)
                R.id.multi_remove_favorite -> bulkSetFavorite(entries, false)
                R.id.multi_delete -> bulkDelete(entries)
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
        val entries = selectedEntries()
        val items = arrayOf(
            getString(R.string.multi_add_collection),
            getString(R.string.multi_add_favorite),
            getString(R.string.multi_remove_favorite),
            getString(R.string.rom_delete),
            getString(R.string.multi_finish),
        )
        val d = PadDialog(this)
            .setTitle(getString(R.string.multi_selected, entries.size))
            .setItems(items) { _, which ->
                when (which) {
                    0 -> bulkPickCollection(entries)
                    1 -> bulkSetFavorite(entries, true)
                    2 -> bulkSetFavorite(entries, false)
                    3 -> bulkDelete(entries)
                    else -> exitSelectionMode()
                }
            }
            .setNegativeButton(android.R.string.cancel, null)
            .show()
        d.setOnDismissListener { noteChildClosed() }
    }

    /** まとめてコレクションへ入れる。入れる先の選び方と保存は、個別メニューのコレクションと同じ（Library.setCollectionMember）。
     *  対象は選んだ実体そのもの（件数も実体の数）。保存自体は名前が鍵（アプリ全体の作り）なので、
     *  ここでは選んだ実体ごとに、その名前で記録する */
    private fun bulkPickCollection(entries: List<RomStore.RomEntry>) {
        if (entries.isEmpty()) { Toast.makeText(this, R.string.multi_none_selected, Toast.LENGTH_SHORT).show(); return }
        val cols = Library.collections(lib)
        val labels = ArrayList<String>()
        for (c in cols) labels += c.name
        labels += getString(R.string.collection_new)
        PadDialog(this)
            .setTitle(R.string.multi_add_collection)
            .setItems(labels.toTypedArray()) { _, which ->
                if (which < cols.size) {
                    for (e in entries) Library.setCollectionMember(lib, cols[which].id, e.name, true)
                    Toast.makeText(this, getString(R.string.multi_added_collection, entries.size, cols[which].name), Toast.LENGTH_SHORT).show()
                    exitSelectionMode()
                    refresh()
                } else {
                    // 新しいコレクションを作って、そのまま選んだ全部を入れる（作る画面は CollectionsUi と共用）
                    CollectionsUi.create(this, lib) { c ->
                        for (e in entries) Library.setCollectionMember(lib, c.id, e.name, true)
                        Toast.makeText(this, getString(R.string.multi_added_collection, entries.size, c.name), Toast.LENGTH_SHORT).show()
                        exitSelectionMode()
                        refresh()
                    }
                }
            }
            .setNegativeButton(android.R.string.cancel, null)
            .show()
    }

    /** まとめてお気に入りへ入れる／外す（個別メニューのお気に入りと同じ保存に書く）。
     *  対象は選んだ実体そのもの（保存自体は名前が鍵。アプリ全体の作り） */
    private fun bulkSetFavorite(entries: List<RomStore.RomEntry>, on: Boolean) {
        if (entries.isEmpty()) { Toast.makeText(this, R.string.multi_none_selected, Toast.LENGTH_SHORT).show(); return }
        for (e in entries) Library.setFavorite(lib, e.name, on)
        RecentGamesWidget.refresh(applicationContext) // お気に入りモードのウィジェットへ反映
        exitSelectionMode()
        refresh()
    }

    /**
     * まとめて消す。確認は 1 回だけ（件数は選んだ実体の数。扱いは 1 件の削除と全く同じで、
     * 消す処理も 1 件と同じ store.deleteRom を、選んだ実体そのものに使う。
     * 名前で引き直すと、同名の別フォルダのゲームを取り違える・最初の 1 件しか消えないため、引き直さない）
     */
    private fun bulkDelete(entries: List<RomStore.RomEntry>) {
        if (entries.isEmpty()) { Toast.makeText(this, R.string.multi_none_selected, Toast.LENGTH_SHORT).show(); return }
        PadDialog(this)
            .setTitle(R.string.rom_delete)
            .setMessage(getString(R.string.multi_delete_confirm, entries.size))
            .setPositiveButton(R.string.rom_delete) { _, _ ->
                for (e in entries) store.deleteRom(e)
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

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): RomHolder {
            // 行の大きさは原則として item_rom.xml の従来寸法のまま。
            // 正方形に近い画面だけ、帯の下に [SquareUi.LIST_FIT_ROWS] 本が
            // 収まるよう比率そのままに縮める（squareRowScale。2026-12-15
            // ユーザー指示「シンプルなメニューのゲームの表示大きすぎ」。
            // 以前の 1.3 倍の拡大は廃止した）
            val v = LayoutInflater.from(parent.context).inflate(R.layout.item_rom, parent, false)
            if (squareUi && squareRowScale < 1f) scaleRowToFit(v, squareRowScale)
            return RomHolder(v)
        }

        /**
         * 一覧の行を倍率 f で比率そのままに縮める（item_rom.xml の値は従来どおりで、
         * ここでだけ掛ける）。行の高さ・上下の余白・画像の枠・題字・補足・新しい印・
         * 機種の印を同じ倍率にするので、文字が枠に切られることはない。
         */
        private fun scaleRowToFit(v: View, f: Float) {
            val dm = resources.displayMetrics
            fun dp(x: Float) = (x * f * dm.density).toInt()
            (v as? android.widget.LinearLayout)?.let {
                it.minimumHeight = dp(72f)
                it.setPadding(it.paddingStart, dp(8f), it.paddingEnd, dp(8f))
            }
            val thumb = v.findViewById<android.widget.ImageView>(R.id.thumb)
            (thumb?.parent as? View)?.let { frame ->
                val lp = frame.layoutParams
                lp.width = dp(88f)
                lp.height = dp(72f)
                frame.layoutParams = lp
            }
            thumb?.let {
                it.maxWidth = dp(88f)
                it.maxHeight = dp(72f)
            }
            v.findViewById<TextView>(R.id.title)?.setTextSize(android.util.TypedValue.COMPLEX_UNIT_SP, 20f * f)
            v.findViewById<TextView>(R.id.sub)?.setTextSize(android.util.TypedValue.COMPLEX_UNIT_SP, 12f * f)
            v.findViewById<TextView>(R.id.new_badge)?.setTextSize(android.util.TypedValue.COMPLEX_UNIT_SP, 11f * f)
            v.findViewById<TextView>(R.id.badge)?.let { badge ->
                badge.setTextSize(android.util.TypedValue.COMPLEX_UNIT_SP, 13f * f)
                val lp = badge.layoutParams
                lp.width = dp(52f)
                lp.height = dp(32f)
                badge.layoutParams = lp
            }
        }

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
            val preferShot = runCatching { GameConfig.globalPrefs(this@MainActivity).getString("listImage", "box") }.getOrNull() == "shot"
            val shot = store.thumbFile(rom.name)
            // シンプルなメニューはボックスアート（無ければ「無い」アイコン）。前回の画面は、設定で「画面写真」を選んだときだけ（v1.11.6）
            val thumb = if (preferShot && shot.exists()) shot else box
            // 読み込む画像の大きさは行の枠（88dp × 行の倍率）に合わせる
            val px = (88f * (if (squareUi) squareRowScale else 1f) * resources.displayMetrics.density).toInt()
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
            h.check.isChecked = selKey(rom) in selection
            // 複数選択の間は、タップ（コントローラーの決定）で選択の切り替え。普段は従来どおり起動
            h.itemView.setOnClickListener { if (selecting) toggleRowSelection(rom) else launch(rom) }
            // 長押し（個別メニュー）は listLongPress が判定する。行の標準の長押しは使わない
            // （接続先の違いと微振れでの取り消し。理由は listLongPress のコメント側）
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
