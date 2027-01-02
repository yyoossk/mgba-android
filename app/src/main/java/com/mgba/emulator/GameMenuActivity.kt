package com.mgba.emulator

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.content.res.Configuration
import android.os.Bundle
import android.text.InputType
import android.view.Gravity
import android.widget.EditText
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import java.util.concurrent.Executors

/**
 * カートリッジメニュー（3D の棚）の上で出す、ゲームの個別メニュー。
 *
 * 前は棚を閉じてから一覧の画面（MainActivity）で出していたので、メニューを閉じるたびに
 * 棚が開き直されていた。この画面は背景が透けていて棚の画面（別プロセス）の上に重なるだけ
 * なので、閉じればすぐ棚に戻る。
 *   設定・チートのように別の画面を開く項目は、その画面をここから直接開く
 *   （棚の歯車メニューから設定を開くのと同じ流儀）。
 *   遊ぶ・通信プレイのようにゲームを始める項目は、結果で棚の画面へ返し、向こうから
 *   一覧の画面へ渡して今までどおり起動する。
 *   お気に入り・色・ラベルの変更と削除は、結果で棚の画面へ知らせて、その場で棚の表示へ反映する。
 * 項目の顔ぶれと処理は、一覧の画面で出していたカートリッジ専用の個別メニューと同じ。
 * 色とラベルは「カートリッジの設定」の中に入っている。
 */
class GameMenuActivity : AppCompatActivity() {
    private val io = Executors.newSingleThreadExecutor()
    private val store by lazy { RomStore(applicationContext) }
    private val lib by lazy { Library.prefs(this) }
    private var entry: RomStore.RomEntry? = null
    private var menuShown = false
    private var busy = false // 子の画面・ピッカー・許可・裏の処理が出ている間は、焦点が戻っても閉じない
    private var finished = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        // "library" の写しを保存ファイルから読み直してから組み立てる
        // （棚のパネルなど別プロセスで変わったお気に入り・所属・表紙・並び順を、
        // 古い写しのまま読んだり書き戻して巻き戻したりしないため）
        Library.syncCrossKeysFromFile(this, lib)
        // 有機EL の本当の黒：ダイアログの面だけ黒くする。窓の背景は透けたままにして、後ろの棚が見えるようにする
        // （OledBlack.apply は窓の背景も黒く塗るので、ここでは面の色だけ重ねる）
        if (OledBlack.isActive(this) &&
            resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK == Configuration.UI_MODE_NIGHT_YES
        ) {
            runCatching { theme.applyStyle(R.style.ThemeOverlay_MGBA_OledBlack, true) }
        }
        // 対象の引き直しは、実体の場所（loc）が渡っていればそちらで行う。
        // 名前（ファイル名）だけでは、登録フォルダ内に同名の別実体があるとき
        // 別の実体に処理が効いてしまう。loc が無い・合う実体が無いときだけ、
        // 従来どおり名前で引く
        val roms = store.listRoms()
        val loc = intent.getStringExtra(EXTRA_LOC)
        val e = (if (!loc.isNullOrEmpty()) roms.firstOrNull { RomStore.locatorOf(it) == loc } else null)
            ?: intent.getStringExtra(EXTRA_GAME)?.let { n -> roms.firstOrNull { it.name == n } }
        if (e == null) {
            finish()
            return
        }
        entry = e
        // バッテリー残量（棚の右下と同じ場所に重ねる。ダイアログの下に来る）
        BatteryIndicator.overlay(this, android.view.Gravity.BOTTOM or android.view.Gravity.END, 14)
        SystemBars.hide(this) // 棚と同じく、下のメニュー（ナビゲーションバー）は出さない
        showMenu(e)
    }

    @Deprecated("Deprecated in Java")
    override fun onBackPressed() {
        close()
    }

    override fun onDestroy() {
        super.onDestroy()
        io.shutdownNow()
    }

    /**
     * ダイアログが全部閉じて窓に焦点が戻ったら、この画面の役目は終わり
     * （通信の設定を途中でやめた場合など）。ダイアログの切り替わりで一瞬焦点が戻ることが
     * あるので、少し待ってから確かめる（一覧の画面が棚を開き直すときと同じ流儀）。
     * 項目を選んだときは、その項目の処理の側で閉じる。
     */
    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (hasFocus) SystemBars.hide(this)
        if (!hasFocus || !menuShown || busy || finished) return
        window.decorView.postDelayed({
            if (!finished && !busy && !isFinishing && hasWindowFocus()) close()
        }, 600)
    }

    private fun close(result: Intent? = null) {
        if (finished) return
        finished = true
        // ラベルが変わったときは、ラベルに紐付いたカートリッジの色も棚へ一緒に返す
        // （色を自分で変えた結果には色が既に入っているので、そちらには付けない）
        val e = entry
        if (result != null && e != null && result.hasExtra(RESULT_LABEL) && !result.hasExtra(RESULT_COLOR_ID)) {
            runCatching {
                val label = CartMenuActivity.labelFor(applicationContext, store, e.name)
                val now = CartColors.colorWithLabel(applicationContext, store, lib, e, label)
                result.putExtra(RESULT_COLOR_ID, now.id).putExtra(RESULT_COLOR_ARGB, now.front)
            }
        }
        // 棚（別プロセス）への変更の控えをファイルにも残す。結果（Intent）は一発勝負で、
        // 棚の画面が作り直された（プロセス再起動など）ときに届いても、受け側の
        // 覚え（対象のゲーム）が消えていて捨てられることがある。棚の画面は前面に
        // 戻るたびにこの控えを読み直して同じ反映を行うため、結果が捨てられても
        // 棚の表示が正本と食い違ったままにならない（反映の経路は棚側の
        // applyGameUpdate に一本化され、控えはその控え書きにすぎない）
        if (result != null && e != null) writeShelfPending(result, e.name, RomStore.locatorOf(e))
        if (result != null) setResult(Activity.RESULT_OK, result) else setResult(Activity.RESULT_CANCELED)
        finish()
    }

    /**
     * 棚への変更の控え（cart3d_pending.json）を書く。対象は、棚の表示に効く結果
     * （更新・削除・隠す）だけ。遊ぶ・通信などの結果は記録を変えないので書かない。
     * 書き方は結果の Intent の中身そのまま（棚側が同じ形で読み直す）。
     * 書けなくても結果の受け渡しは従来どおり行われる（控えは保険）。
     */
    private fun writeShelfPending(result: Intent, targetName: String, targetLoc: String) {
        val action = result.getStringExtra(RESULT_ACTION) ?: return
        if (action != ACTION_UPDATE && action != ACTION_DELETED && action != ACTION_HIDDEN) return
        runCatching {
            val o = org.json.JSONObject()
            o.put("target", targetName)
            // 対象の実体の場所も一緒に書く。同名の別実体があるとき、読み手が
            // 名前だけで選ぶと削除・隠す・名前変更が別の実体に効いてしまうため、
            // 読み手は target と loc の両方で照合する（loc が無い古い控えの
            // 読み方については棚側の applyPendingUpdate のコメント参照）
            if (targetLoc.isNotEmpty()) o.put("loc", targetLoc)
            o.put("action", action)
            if (result.hasExtra(RESULT_FAV)) o.put("fav", result.getBooleanExtra(RESULT_FAV, false))
            if (result.hasExtra(RESULT_COLOR_ID)) {
                o.put("color_id", result.getStringExtra(RESULT_COLOR_ID) ?: "")
                o.put("color_argb", result.getIntExtra(RESULT_COLOR_ARGB, 0))
            }
            if (result.hasExtra(RESULT_LABEL)) o.put("label", true)
            if (result.hasExtra(RESULT_TITLE)) o.put("title", result.getStringExtra(RESULT_TITLE) ?: "")
            if (result.hasExtra(RESULT_COLS)) {
                val cols = result.getStringArrayListExtra(RESULT_COLS) ?: arrayListOf()
                o.put("cols", org.json.JSONArray(cols))
            }
            if (result.hasExtra(RESULT_NEW_NAME)) o.put("new_name", result.getStringExtra(RESULT_NEW_NAME) ?: "")
            if (result.hasExtra(RESULT_LABEL_PATH)) {
                o.put("label_path", result.getStringExtra(RESULT_LABEL_PATH) ?: "")
                o.put("label_ver", result.getLongExtra(RESULT_LABEL_VER, 0L))
            }
            java.io.File(cacheDir, CartMenuActivity.PENDING_FILE).writeText(o.toString())
            // 発火の記録（控えが実際に書けたことを、実機のログで確かめられるように）
            runCatching { CrashLog.write(applicationContext, "shelf", "pending written: target=$targetName action=$action new_name=${o.optString("new_name")}") }
        }
    }

    private fun result(action: String) = Intent().putExtra(RESULT_ACTION, action)

    private fun showMenu(e: RomStore.RomEntry) {
        // 並びは一覧の画面の個別メニューと同じ（カートリッジ専用の色・ラベルは「カートリッジの設定」の中）
        val items = ArrayList<Pair<String, () -> Unit>>()
        items += getString(R.string.rom_play) to { close(result(ACTION_PLAY)) }
        items += getString(R.string.rom_settings) to {
            SettingsActivity.open(this, e.name, SettingsActivity.ORIGIN_CART)
            close()
        }
        items += getString(R.string.menu_cheats) to {
            CheatsActivity.open(this, e.name)
            close()
        }
        items += getString(R.string.pgm_saveEditor_title) to {
            SaveEditActivity.open(this, e.name)
            close()
        }
        items += getString(R.string.pgm_cat_savedata) to { showSaveDataMenu(e) }
        if (e.extension.lowercase() in setOf("gb", "gbc") && GbCamera.isCameraHeader(store.headerBytes(e))) {
            // ポケットカメラのゲームだけ：セーブの中の写真を見る
            items += getString(R.string.camera_album_title) to {
                CameraAlbumActivity.open(this, e.name)
                close()
            }
        }
        items += getString(if (e.name in Library.favorites(lib)) R.string.rom_unfavorite else R.string.rom_favorite) to {
            val now = Library.toggleFavorite(lib, e.name)
            RecentGamesWidget.refresh(applicationContext) // お気に入りモードのウィジェットへ反映
            close(result(ACTION_UPDATE).putExtra(RESULT_FAV, now))
        }
        items += SyncUi.gameMenuLabel(this, store, e.name) to {
            // 状態の詳細を出す（閉じたらこの画面も終わる。メモの編集と同じ作り）。
            // 手動同期の間は busy で閉じないようにし、結果が出たら閉じる
            SyncUi.showGameState(this, store, e.name,
                setBusy = { busy = it },
                onSyncFinished = { close() })
        }
        items += getString(R.string.sync_game_destinations) to {
            // 同期先を選ぶ（項目7＋リスト11の8。一覧の画面の個別メニューと同じ保存）
            SyncUi.showGameDestinations(this, store, e.name) { close(result(ACTION_UPDATE)) }
        }
        items += getString(if (SyncExtra.isProtectedGame(this, store, e.name)) R.string.sync_unprotect_game else R.string.sync_protect_game) to {
            // セーブの上書き保護（項目22。一覧の画面の個別メニューと同じ保存）
            SyncExtra.setProtectedGame(this, store, e.name, !SyncExtra.isProtectedGame(this, store, e.name))
            close(result(ACTION_UPDATE))
        }
        items += getString(R.string.collections_title) to {
            // 所属の変更は保存（Library）へ直接書く（一覧の画面の個別メニューと共用）。
            // 変更後の所属は結果に付けて返す：コレクションモードの棚では、所属が
            // そのまま表示の絞り込みになるため、棚側がその場で直せるようにする
            // （標準モードの棚・一覧側では、この結果は使われず従来どおり）
            CollectionsUi.showMembership(this, lib, e.name) {
                close(result(ACTION_UPDATE).putStringArrayListExtra(
                    RESULT_COLS, ArrayList(Library.collectionsOf(lib, e.name).map { "col:$it" })))
            }
        }
        items += getString(R.string.rom_hide) to {
            // 隠すのは表示だけ（セーブ・設定・記録はそのまま）。保存（Library）へ直接書き、
            // 棚側には ACTION_HIDDEN で知らせて、その場で棚から消してもらう（データは消さない）
            Library.setHidden(lib, e.name, true)
            RecentGamesWidget.refresh(applicationContext) // ウィジェットからも消す
            Toast.makeText(this, R.string.rom_hidden_toast, Toast.LENGTH_SHORT).show()
            close(result(ACTION_HIDDEN))
        }
        items += memoLabel(e.name) to { editMemo(e) }
        items += titleLabel(e.name) to { editTitle(e) }
        items += getString(R.string.rom_rename) to { renameRom(e) }
        items += getString(R.string.cart_settings_group) to { showCartSettings(e) }
        items += getString(R.string.menu_shell) to { SkinMenu.showForGame(this, store, e) }
        items += getString(R.string.net_title) to { showNetMenu(e) }
        items += getString(R.string.rom_check) to { checkRom(e) }
        items += getString(R.string.rom_shortcut) to {
            if (!GameShortcuts.pin(this, store, e.name)) Toast.makeText(this, R.string.shortcut_unsupported, Toast.LENGTH_LONG).show()
            close()
        }
        items += getString(R.string.rom_delete) to { confirmDelete(e) }
        menuShown = true
        PadDialog(this)
            .setTitle(store.displayTitle(e.name))
            .setItems(items.map { it.first }.toTypedArray()) { _, which -> items[which].second() }
            .show()
    }

    /** メモの項目の表示。メモがあるときは先頭の行を少しだけ見せる（一覧の画面の個別メニューと同じ） */
    private fun memoLabel(name: String): String {
        val first = store.memo(name).lineSequence().firstOrNull { it.isNotBlank() }?.trim().orEmpty()
        if (first.isEmpty()) return getString(R.string.rom_memo)
        val short = if (first.length > 20) first.take(20) + "…" else first
        return getString(R.string.rom_memo_preview, short)
    }

    /** ゲームごとのメモを書く。空で保存すると消える。保存先は RomStore（一覧の画面の個別メニューと共用） */
    private fun editMemo(e: RomStore.RomEntry) {
        val input = EditText(this).apply {
            setText(store.memo(e.name))
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_MULTI_LINE
            gravity = Gravity.TOP
            minLines = 4
            setSelection(text.length)
        }
        PadDialog(this)
            .setTitle(R.string.rom_memo)
            .setView(input)
            .setPositiveButton(android.R.string.ok) { _, _ ->
                store.setMemo(e.name, input.text.toString())
                close()
            }
            .setNegativeButton(android.R.string.cancel, null)
            .show()
    }

    /** 表示名の項目の表示。表示名があるときはそれを少し見せる（一覧の画面の個別メニューと同じ） */
    private fun titleLabel(name: String): String {
        val t = store.title(name)
        if (t.isEmpty()) return getString(R.string.rom_title)
        val short = if (t.length > 20) t.take(20) + "…" else t
        return getString(R.string.rom_title_preview, short)
    }

    /**
     * ゲームごとの表示名を付ける。空で保存すると消えてファイル名の表示に戻る。
     * ファイル名そのものは変えない（データの鍵はファイル名のまま）。保存先は RomStore（一覧の画面の個別メニューと共用）。
     * 棚の名前もその場で変えるため、新しい表示名（拡張子なし）を結果に付けて閉じる
     */
    private fun editTitle(e: RomStore.RomEntry) {
        val input = EditText(this).apply {
            setText(store.title(e.name))
            hint = e.nameWithoutExtension
            inputType = InputType.TYPE_CLASS_TEXT
            setSelection(text.length)
        }
        PadDialog(this)
            .setTitle(R.string.rom_title)
            .setView(input)
            .setPositiveButton(android.R.string.ok) { _, _ ->
                store.setTitle(e.name, input.text.toString())
                RecentGamesWidget.refresh(applicationContext) // ウィジェットの行の名前へ反映
                close(result(ACTION_UPDATE).putExtra(RESULT_TITLE, store.displayTitleNoExt(e.name)))
            }
            .setNegativeButton(android.R.string.cancel, null)
            .show()
    }

    /**
     * ファイル名を変更する（拡張子は変えず、名前の部分だけ）。
     * 変更すると、セーブ・ステート・設定など、そのゲームに関連するものも全て新しい名前へ
     * 付け替わる（RomRename。一覧の画面の個別メニューと共用）。
     * 付け替えは裏の糸で行い、終わったら新しい名前を結果に付けて閉じ、棚へその場で反映させる。
     * 付け替え先が既にあるときは、何も変えずにその旨を出して閉じる
     */
    private fun renameRom(e: RomStore.RomEntry) {
        val input = EditText(this).apply {
            setText(e.nameWithoutExtension)
            inputType = InputType.TYPE_CLASS_TEXT
            setSelection(text.length)
        }
        PadDialog(this)
            .setTitle(R.string.rom_rename)
            .setView(input)
            .setPositiveButton(android.R.string.ok) { _, _ ->
                busy = true
                val newBase = input.text.toString()
                // 付け替えの間は処理中の表示を出す（無いと画面が止まって見える）
                val busyDlg = RomRename.showBusy(this)
                io.execute {
                    val r = RomRename.rename(applicationContext, store, e, newBase)
                    // 棚（別プロセス）へ渡す表示名・色・ラベルは、記録が新しいこちら側で
                    // 新しい名前で求めて、結果に付けて返す。棚の画面は別プロセスで、
                    // そちらの SharedPreferences は開いた時点の古い値のままのため、
                    // 向こうで新しい名前で引き直すと、フォルダのゲームが一覧に
                    // 見つからず、名前変更が棚へ届かなかった（表示名・色の記録も
                    // 同じ理由で古い）。求める処理は裏の糸のうちに済ませる
                    val doneIntent = if (r.outcome == RomRename.Outcome.DONE) {
                        val intent = result(ACTION_UPDATE).putExtra(RESULT_NEW_NAME, r.newName)
                        runCatching {
                            val n = r.newName
                            val e2 = n?.let { name -> store.listRoms().firstOrNull { it.name == name } }
                            if (n != null && e2 != null) {
                                val lf = CartMenuActivity.labelFor(applicationContext, store, n)
                                val col = CartColors.colorWithLabel(applicationContext, store, lib, e2, lf)
                                intent.putExtra(RESULT_TITLE, store.displayTitleNoExt(n))
                                    .putExtra(RESULT_COLOR_ID, col.id)
                                    .putExtra(RESULT_COLOR_ARGB, col.front)
                                    .putExtra(RESULT_LABEL_PATH, lf?.absolutePath ?: "")
                                    .putExtra(RESULT_LABEL_VER, lf?.lastModified() ?: 0L)
                            }
                        }
                        intent
                    } else null
                    runOnUiThread {
                        busy = false
                        if (busyDlg != null && busyDlg.isShowing) runCatching { busyDlg.dismiss() }
                        when (r.outcome) {
                            RomRename.Outcome.DONE -> {
                                RecentGamesWidget.refresh(applicationContext) // ウィジェットの行の名前へ反映
                                Toast.makeText(this, R.string.rom_rename_done, Toast.LENGTH_SHORT).show()
                                close(doneIntent ?: result(ACTION_UPDATE).putExtra(RESULT_NEW_NAME, r.newName))
                            }
                            RomRename.Outcome.SHARED -> {
                                Toast.makeText(this, R.string.rom_rename_shared, Toast.LENGTH_LONG).show()
                                close()
                            }
                            RomRename.Outcome.EXISTS -> {
                                Toast.makeText(this, getString(R.string.rom_rename_exists, r.newName ?: ""), Toast.LENGTH_LONG).show()
                                close()
                            }
                            RomRename.Outcome.INVALID -> {
                                Toast.makeText(this, R.string.rom_rename_invalid, Toast.LENGTH_LONG).show()
                                close()
                            }
                            RomRename.Outcome.FAILED -> {
                                Toast.makeText(this, R.string.rom_rename_failed, Toast.LENGTH_LONG).show()
                                close()
                            }
                        }
                    }
                }
            }
            .setNegativeButton(android.R.string.cancel, null)
            .show()
    }

    /**
     * 個別メニューの「セーブデータ」：「このゲームの設定」を開かず、設定の中の
     * セーブデータの項目（場所を開く／直接取り込む／共有する／選択する）を直接出す。
     * 中身は SaveDataUi（一覧・ボックスの個別メニューと共用）。
     * ファイル選びと共有の間は busy にして、焦点が戻っても閉じない。
     * 使うセーブを切り替えたら ACTION_UPDATE で閉じ、共有が終わったらそのまま閉じる
     */
    private fun showSaveDataMenu(e: RomStore.RomEntry) {
        val ui = SaveDataUi(this, store, e.name, pickSaveDirectMenu,
            setBusy = { busy = it },
            onSelectionChanged = { close(result(ACTION_UPDATE)) },
            onShareFinished = { close() })
        saveDataUi = ui
        ui.showMenu()
    }

    /** 「カートリッジの設定」の中身（色／ラベル）。処理は従来の項目と同じ */
    private fun showCartSettings(e: RomStore.RomEntry) {
        val items = ArrayList<Pair<String, () -> Unit>>()
        items += getString(R.string.cart_color_title) to { chooseCartColor(e) }
        items += getString(R.string.pgm_cat_label) to { chooseCartLabel(e) }
        PadDialog(this)
            .setTitle(R.string.cart_settings_group)
            .setItems(items.map { it.first }.toTypedArray()) { _, which -> items[which].second() }
            .show()
    }

    /** 「通信プレイ」の中身（通信ケーブル／通信プレイ）。決まったら結果で返し、起動は一覧の画面でする */
    private fun showNetMenu(e: RomStore.RomEntry) {
        val items = ArrayList<Pair<String, () -> Unit>>()
        items += getString(R.string.rom_link) to { chooseLinkPartner(e) }
        items += getString(R.string.rom_net) to {
            NetDialog.show(this, ::withPermissions) { plan -> close(result(ACTION_NET).also { plan.putInto(it) }) }
        }
        PadDialog(this)
            .setTitle(R.string.net_title)
            .setItems(items.map { it.first }.toTypedArray()) { _, which -> items[which].second() }
            .show()
    }

    /** ゲームごとのカートリッジの色（実際にあった色から選ぶ） */
    private fun chooseCartColor(e: RomStore.RomEntry) {
        val colors = CartColors.forType(Library.platformOf(store, e) == 0)
        val current = CartColors.userChoice(lib, e.name)
        val names = ArrayList<String>()
        names += (if (current == null) "✓ " else "") + getString(R.string.cart_color_auto, CartColors.name(this, CartColors.autoColor(store, lib, e)))
        for (c in colors) {
            val ex = CartColors.example(c)
            names += (if (current == c.id) "✓ " else "") + CartColors.name(this, c) + if (ex.isNotEmpty()) "（$ex）" else ""
        }
        PadDialog(this)
            .setTitle(R.string.cart_color_title)
            .setItems(names.toTypedArray()) { _, which ->
                CartColors.setUser(lib, e.name, if (which == 0) null else colors[which - 1].id)
                val now = CartColors.colorFor(store, lib, e)
                close(result(ACTION_UPDATE)
                    .putExtra(RESULT_COLOR_ID, now.id)
                    .putExtra(RESULT_COLOR_ARGB, now.front))
            }
            .show()
    }

    /**
     * カートリッジのラベル（取ってくる／画像から選ぶ）。自分で選んだものがあるときは、自動取得に戻すこともできる。
     * 自前置き場（mgba-art-labels）の候補が複数あるときは、「置き場から選ぶ」も出す（候補の確認は裏でしてから窓を出す）
     */
    private fun chooseCartLabel(e: RomStore.RomEntry) {
        // 候補の確認が終わるまでは busy にして、焦点が戻っても閉じない
        // （確認が長引くと、自動で閉じる仕組みが先に走って選択画面が捨てられる）
        busy = true
        io.execute {
            val repoCands = runCatching { RepoArt.labelCandidates(applicationContext, e) }.getOrDefault(emptyList())
            runOnUiThread {
                if (finished || isFinishing) return@runOnUiThread
                busy = false
                showCartLabelMenu(e, repoCands)
            }
        }
    }

    private fun showCartLabelMenu(e: RomStore.RomEntry, repoCands: List<RepoArt.Candidate>) {
        val custom = BoxArt.labelUserFile(store, e.name).exists() || RepoArt.hasChoiceLabel(applicationContext, store, e.name)
        val items = ArrayList<Pair<String, () -> Unit>>()
        items += getString(R.string.label_fetch) to { fetchCartLabel(e) }
        items += getString(R.string.label_pick) to {
            busy = true
            pickLabel.launch(arrayOf("image/*"))
        }
        items += getString(R.string.art_url) to {
            ArtPicker.showUrlInput(this) { url -> applyUrlLabel(e, url) }
        }
        // 候補が複数あるときだけ（1つだけのときは今までと見た目を変えない）
        if (repoCands.size >= 2) items += getString(R.string.repo_art_choose) to { pickRepoLabel(e, repoCands) }
        if (custom) items += getString(R.string.label_revert) to {
            // 自分で選んだものを消して、自動で取ってきたものに戻す（無ければ次に探し直す）。
            // 置き場から選んだラベルと、その選択の保存も一緒に消す
            BoxArt.labelUserFile(store, e.name).delete()
            RepoArt.choiceLabelFile(store, e.name).delete()
            RepoArt.clearChoice(applicationContext, store, e, "label")
            CartLabels.clearMiss(store, e.name)
            Toast.makeText(this, R.string.label_reverted, Toast.LENGTH_SHORT).show()
            close(result(ACTION_UPDATE).putExtra(RESULT_LABEL, true))
        }
        PadDialog(this)
            .setTitle(R.string.pgm_cartLabel_title)
            .setItems(items.map { it.first }.toTypedArray()) { _, which -> items[which].second() }
            .setNegativeButton(android.R.string.cancel, null)
            .show()
    }

    /**
     * 自前置き場の候補（custom / romhack）からラベルを選んでもらう。
     * 小さい画像と作者名で並べ、選んだものを付ける（選択はゲームごとに保存され、以降の自動の取得でも使われる）
     */
    private fun pickRepoLabel(e: RomStore.RomEntry, cands: List<RepoArt.Candidate>) {
        busy = true
        Toast.makeText(this, R.string.label_fetching, Toast.LENGTH_SHORT).show()
        io.execute {
            // ダウンロード中はポップアップを出す（ArtDownloadUi。自動・手動共通）
            ArtDownloadUi.begin(this)
            try {
                val dir = java.io.File(cacheDir, "artpick").apply { mkdirs() }
                val got = ArrayList<Pair<RepoArt.Candidate, java.io.File>>()
                for ((i, c) in cands.withIndex()) {
                    val f = java.io.File(dir, "repolabel_" + i + ".png")
                    if (runCatching { RepoArt.candidateThumb(c, f) }.getOrDefault(false)) got += c to f
                }
                runOnUiThread {
                    if (finished || isFinishing) return@runOnUiThread
                    if (got.size >= 2) {
                        ArtPicker.show(this, getString(R.string.artpick_label_title),
                            got.map { ArtPicker.Item(it.second, it.first.caption) },
                            onCancel = { close() }) { which ->
                            applyRepoLabel(e, got[which].first, got[which].second)
                        }
                    } else {
                        busy = false
                        Toast.makeText(this, getString(R.string.label_done, 0, 1), Toast.LENGTH_LONG).show()
                        close()
                    }
                }
            } finally {
                ArtDownloadUi.end()
            }
        }
    }

    /** 置き場の候補から選んだラベルを付ける（自分で選んだラベルとして保存し、選択も保存する）。
     * 選ぶ画面用に取った中身を使い回し、取り直さない */
    private fun applyRepoLabel(e: RomStore.RomEntry, cand: RepoArt.Candidate, src: java.io.File) {
        io.execute {
            // ダウンロード中はポップアップを出す（ArtDownloadUi。自動・手動共通）
            ArtDownloadUi.begin(this)
            try {
                val ok = runCatching { RepoArt.applyLabelCandidateFile(applicationContext, store, e, cand, src) }.getOrDefault(false)
                runOnUiThread {
                    busy = false
                    if (ok) {
                        Toast.makeText(this, R.string.label_set, Toast.LENGTH_SHORT).show()
                        close(result(ACTION_UPDATE).putExtra(RESULT_LABEL, true))
                    } else {
                        Toast.makeText(this, getString(R.string.label_done, 0, 1), Toast.LENGTH_LONG).show()
                        close()
                    }
                }
            } finally {
                ArtDownloadUi.end()
            }
        }
    }

    /**
     * カートリッジのラベルをネットから取ってくる。
     * geon の候補が複数あれば、小さい画像で並べて選んでもらい、1つだけならそのまま付ける
     * （1つだけの分は確認なしで付けるので、出所は自動保存として記録され、表示では
     * 「自分で選んだラベル」として扱われない）。
     * geon に候補が無ければ、今までどおりの自動の取得（slot. など）に任せる
     */
    private fun fetchCartLabel(e: RomStore.RomEntry) {
        busy = true
        Toast.makeText(this, R.string.label_fetching, Toast.LENGTH_SHORT).show()
        io.execute {
          // 取得中の印（ラベル側。ArtInFlight）。自動取得やほかの取得が同じゲームを
          // 取っている間は、候補のダウンロードからやり直さない（その取得で届く）。
          // 印は選んだ分を付けるまで持ち、付け終わり・やめた場合に外す
          val labelKey = ArtInFlight.key(store, e.name, "label")
          if (!ArtInFlight.begin(labelKey)) {
              runOnUiThread {
                  busy = false
                  Toast.makeText(this, getString(R.string.label_done, 0, 1), Toast.LENGTH_LONG).show()
                  close()
              }
              return@execute
          }
          // ダウンロード中はポップアップを出す（ArtDownloadUi。自動・手動共通）
          ArtDownloadUi.begin(this)
          try {
            val dn = BoxArt.datName(applicationContext, e)
            val cands = runCatching { CartLabels.candidates(applicationContext, e, dn) }.getOrDefault(emptyList())
            // 候補の画像を用意できたものだけを候補にする（用意した画像は選ぶ画面の小さい画像にも使う）
            val dir = java.io.File(cacheDir, "artpick").apply { mkdirs() }
            val got = ArrayList<Pair<CartLabels.Print, java.io.File>>()
            for ((i, p) in cands.withIndex()) {
                val f = java.io.File(dir, "label_" + i + ".png")
                if (runCatching { CartLabels.savePrintThumb(applicationContext, p.url, f) }.getOrDefault(false)) got += p to f
            }
            runOnUiThread {
                if (finished || isFinishing) { ArtInFlight.end(labelKey); return@runOnUiThread }
                when {
                    got.size >= 2 -> ArtPicker.show(this, getString(R.string.artpick_label_title),
                        got.map { ArtPicker.Item(it.second, it.first.caption) },
                        onCancel = { ArtInFlight.end(labelKey); close() }) { which ->
                        applyPickedLabel(e, got[which].second)
                    }
                    got.size == 1 -> applyPickedLabel(e, got[0].second, auto = true)
                    else -> io.execute {
                        // geon に候補が無い：今までどおりの自動の取得に任せる
                        // （取得中の印は fetch 側が取り直すので、ここで外しておく）
                        ArtInFlight.end(labelKey)
                        ArtDownloadUi.begin(this)
                        try {
                            val ok = runCatching { CartLabels.fetch(applicationContext, store, e) }.getOrDefault(false)
                            runOnUiThread {
                                busy = false
                                if (ok) {
                                    Toast.makeText(this, R.string.label_set, Toast.LENGTH_SHORT).show()
                                    close(result(ACTION_UPDATE).putExtra(RESULT_LABEL, true))
                                } else {
                                    Toast.makeText(this, getString(R.string.label_done, 0, 1), Toast.LENGTH_LONG).show()
                                    close()
                                }
                            }
                        } finally {
                            ArtDownloadUi.end()
                        }
                    }
                }
            }
          } finally {
            ArtDownloadUi.end()
          }
        }
    }

    /**
     * 候補から選んだラベルを付ける（自分で選んだラベルとして保存する）。
     * 選ぶ画面用に取った中身（ファイル）を使い回し、取り直さない。
     * auto が true のときは候補が1つだけで確認なしにそのまま付ける分で、出所は
     * 自動保存として記録される（表示では「選んだラベル」として扱われない）
     */
    private fun applyPickedLabel(e: RomStore.RomEntry, src: java.io.File, auto: Boolean = false) {
        io.execute {
            // ダウンロード中はポップアップを出す（ArtDownloadUi。自動・手動共通）
            ArtDownloadUi.begin(this)
            try {
                val ok = runCatching { CartLabels.savePickedFromFile(applicationContext, store, e, src, auto) }.getOrDefault(false)
                runOnUiThread {
                    busy = false
                    if (ok) {
                        Toast.makeText(this, R.string.label_set, Toast.LENGTH_SHORT).show()
                        close(result(ACTION_UPDATE).putExtra(RESULT_LABEL, true))
                    } else {
                        Toast.makeText(this, getString(R.string.label_done, 0, 1), Toast.LENGTH_LONG).show()
                        close()
                    }
                }
            } finally {
                ArtDownloadUi.end()
                ArtInFlight.end(ArtInFlight.key(store, e.name, "label")) // fetchCartLabel で取った取得中の印を外す
            }
        }
    }

    /**
     * 「URLで指定」で入れた URL の画像をラベルに付ける。保存は候補から選んだときと全く同じ
     * （savePicked：自分で選んだラベルとして保存され、「自動取得のラベルに戻す」でも戻せる）。
     * 取れない・画像でないときは何も変えず、その旨を出して閉じる
     */
    private fun applyUrlLabel(e: RomStore.RomEntry, url: String) {
        if (!url.startsWith("http://") && !url.startsWith("https://")) {
            Toast.makeText(this, R.string.art_url_failed, Toast.LENGTH_LONG).show()
            close()
            return
        }
        busy = true
        Toast.makeText(this, R.string.label_fetching, Toast.LENGTH_SHORT).show()
        io.execute {
          // ダウンロード中はポップアップを出す（ArtDownloadUi。自動・手動共通）
          ArtDownloadUi.begin(this)
          try {
            val ok = runCatching { CartLabels.savePicked(applicationContext, store, e, url) }.getOrDefault(false)
            runOnUiThread {
                busy = false
                if (ok) {
                    Toast.makeText(this, R.string.label_set, Toast.LENGTH_SHORT).show()
                    close(result(ACTION_UPDATE).putExtra(RESULT_LABEL, true))
                } else {
                    Toast.makeText(this, R.string.art_url_failed, Toast.LENGTH_LONG).show()
                    close()
                }
            }
          } finally {
            ArtDownloadUi.end()
          }
        }
    }

    /** 個別メニューの「セーブデータ」の直接取り込み（ファイル選びの結果は SaveDataUi へ渡し、終わったら閉じる） */
    private var saveDataUi: SaveDataUi? = null
    private val pickSaveDirectMenu = registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        val ui = saveDataUi
        saveDataUi = null
        busy = false
        if (uri != null) ui?.onDirectPicked(uri)
        close()
    }

    /** カートリッジのラベルを自分で選んだ画像にする */
    private val pickLabel = registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        val e = entry
        if (uri == null || e == null) {
            close()
            return@registerForActivityResult
        }
        io.execute {
            val ok = BoxArt.setLabelFromImage(applicationContext, store, e.name, uri)
            runOnUiThread {
                Toast.makeText(this, if (ok) R.string.label_set else R.string.border_no_image, Toast.LENGTH_SHORT).show()
                if (ok) close(result(ACTION_UPDATE).putExtra(RESULT_LABEL, true)) else close()
            }
        }
    }

    // ---------- 許可（Wi-Fi Direct・Bluetooth）。一覧の画面と同じ流儀 ----------
    private var afterPermission: (() -> Unit)? = null
    private val permissionLauncher = registerForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { result ->
        val next = afterPermission
        afterPermission = null
        busy = false
        if (result.values.all { it }) next?.invoke()
        else Toast.makeText(this, R.string.permission_denied, Toast.LENGTH_LONG).show()
    }

    private fun withPermissions(perms: Array<String>, then: () -> Unit) {
        if (NetDialog.hasPermissions(this, perms)) {
            then()
        } else {
            busy = true
            afterPermission = then
            permissionLauncher.launch(perms)
        }
    }

    /** 通信の結果（相手の名前と、実体の場所 loc の並び。loc は受け側の引き直し用） */
    private fun linkResult(partners: List<RomStore.RomEntry>): Intent =
        result(ACTION_LINK)
            .putStringArrayListExtra(RESULT_PARTNERS, ArrayList(partners.map { it.name }))
            .putStringArrayListExtra(RESULT_PARTNER_LOCS, ArrayList(partners.map { RomStore.locatorOf(it) }))

    /** 通信ケーブルの相手（2P）のゲームを選ぶ。同じ機種（GBA どうし / GB・GBC どうし）だけ。
     *  選んだら結果で返し、起動は一覧の画面でする */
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
                        close(linkResult(partners))
                        return
                    }
                    PadDialog(this)
                        .setTitle(getString(R.string.link_choose_more, partners.size + 2))
                        .setItems(candidates.map { store.displayTitleNoExt(it.name) }.toTypedArray()) { _, w ->
                            partners += candidates[w]
                            next()
                        }
                        .setPositiveButton(getString(R.string.link_start_now, partners.size + 1)) { _, _ ->
                            close(linkResult(partners))
                        }
                        .setNegativeButton(android.R.string.cancel, null)
                        .show()
                }
                next()
            }
            .setNegativeButton(android.R.string.cancel, null)
            .show()
    }

    /** ROM を調べる（No-Intro の一覧・ヘッダー）。一覧の画面と同じ内容 */
    private fun checkRom(e: RomStore.RomEntry) {
        busy = true
        io.execute {
            val f = store.prepareForLaunch(e)
            val r = f?.let { runCatching { RomCheck.check(this, it, e.name) }.getOrNull() }
            // この機種の DAT が無いときは「一覧に無い」ではなく「取り込めば確かめられる」案内にする
            val missing = if (r != null) RomCheck.missingSystems(this, r.platform) else emptyList()
            runOnUiThread {
                busy = false
                if (finished || isFinishing) return@runOnUiThread
                if (r == null) {
                    Toast.makeText(this, R.string.load_failed, Toast.LENGTH_LONG).show()
                    close()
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
                    .setTitle(e.name)
                    .setMessage(sb.toString().trim())
                    .setPositiveButton(android.R.string.ok, null)
                // 必要な DAT が無いときだけ、押すとサーバーから取る項目を出す
                if (missing.isNotEmpty()) {
                    dlg.setNeutralButton(R.string.check_dat_download) { _, _ -> downloadMissingDats(e, missing) }
                }
                dlg.show()
            }
        }
    }

    /** ROM を調べる：足りない No-Intro の一覧をサーバーから取る。終わったら調べ直して結果を出し直す */
    private fun downloadMissingDats(e: RomStore.RomEntry, systems: List<String>) {
        busy = true
        val ctx = applicationContext
        Toast.makeText(ctx, R.string.dat_downloading, Toast.LENGTH_SHORT).show()
        Thread {
            val added = runCatching { RomCheck.downloadDats(ctx, systems) }.getOrDefault(-1)
            runOnUiThread {
                if (finished || isFinishing || isDestroyed) return@runOnUiThread
                if (added < 0) Toast.makeText(ctx, R.string.dat_download_failed, Toast.LENGTH_LONG).show()
                else Toast.makeText(ctx, getString(R.string.dat_imported, added, RomCheck.datCount(ctx)), Toast.LENGTH_LONG).show()
                // 取れたら項目が消えた結果に、取れなかったら項目が残った結果（もう一度押せる）になる
                checkRom(e)
            }
        }.apply { isDaemon = true }.start()
    }

    private fun confirmDelete(e: RomStore.RomEntry) {
        PadDialog(this)
            .setTitle(R.string.rom_delete)
            .setMessage(getString(if (e.uri != null) R.string.rom_hide_confirm else R.string.rom_delete_confirm, e.name))
            .setPositiveButton(R.string.rom_delete) { _, _ ->
                store.deleteRom(e)
                RecentGamesWidget.refresh(applicationContext) // ウィジェットからも消す
                close(result(ACTION_DELETED))
            }
            .setNegativeButton(android.R.string.cancel, null)
            .show()
    }

    companion object {
        private const val EXTRA_GAME = "game"
        private const val EXTRA_LOC = "game_loc"
        const val RESULT_ACTION = "gm_action"
        const val RESULT_FAV = "gm_fav"
        const val RESULT_COLOR_ID = "gm_color_id"
        const val RESULT_COLOR_ARGB = "gm_color_argb"
        const val RESULT_LABEL = "gm_label"
        const val RESULT_TITLE = "gm_title"
        const val RESULT_NEW_NAME = "gm_new_name"
        const val RESULT_LABEL_PATH = "gm_label_path"
        const val RESULT_LABEL_VER = "gm_label_ver"
        const val RESULT_COLS = "gm_cols"
        const val RESULT_PARTNERS = "gm_partners"
        /** RESULT_PARTNERS と同じ並びで、相手の実体の場所（RomStore.locatorOf）を運ぶ */
        const val RESULT_PARTNER_LOCS = "gm_partner_locs"
        const val ACTION_PLAY = "play"
        const val ACTION_NET = "net"
        const val ACTION_LINK = "link"
        const val ACTION_UPDATE = "update"
        const val ACTION_DELETED = "deleted"
        const val ACTION_HIDDEN = "hidden"

        /**
         * gameId は ROM のファイル名、loc は実体を特定する場所
         * （RomStore.locatorOf。アプリ内はファイルの絶対パス、フォルダ側は uri）。
         * 同名の別実体がある場合に名前だけでは対象を取り違えるため、loc も渡す。
         * loc が空のときは名前だけで引く（従来の呼び出しとの互換用）
         */
        fun intent(context: Context, gameId: String, loc: String = ""): Intent =
            Intent(context, GameMenuActivity::class.java).putExtra(EXTRA_GAME, gameId).putExtra(EXTRA_LOC, loc)
    }
}
