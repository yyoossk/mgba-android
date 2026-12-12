package com.mgba.emulator

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.content.res.Configuration
import android.os.Bundle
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
        // 有機EL の本当の黒：ダイアログの面だけ黒くする。窓の背景は透けたままにして、後ろの棚が見えるようにする
        // （OledBlack.apply は窓の背景も黒く塗るので、ここでは面の色だけ重ねる）
        if (OledBlack.isActive(this) &&
            resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK == Configuration.UI_MODE_NIGHT_YES
        ) {
            runCatching { theme.applyStyle(R.style.ThemeOverlay_MGBA_OledBlack, true) }
        }
        val e = intent.getStringExtra(EXTRA_GAME)?.let { n -> store.listRoms().firstOrNull { it.name == n } }
        if (e == null) {
            finish()
            return
        }
        entry = e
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
        if (result != null) setResult(Activity.RESULT_OK, result) else setResult(Activity.RESULT_CANCELED)
        finish()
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
        items += getString(if (e.name in Library.favorites(lib)) R.string.rom_unfavorite else R.string.rom_favorite) to {
            val now = Library.toggleFavorite(lib, e.name)
            close(result(ACTION_UPDATE).putExtra(RESULT_FAV, now))
        }
        items += getString(R.string.cart_settings_group) to { showCartSettings(e) }
        items += getString(R.string.net_title) to { showNetMenu(e) }
        items += getString(R.string.rom_check) to { checkRom(e) }
        items += getString(R.string.rom_shortcut) to {
            if (!GameShortcuts.pin(this, store, e.name)) Toast.makeText(this, R.string.shortcut_unsupported, Toast.LENGTH_LONG).show()
            close()
        }
        items += getString(R.string.rom_delete) to { confirmDelete(e) }
        menuShown = true
        PadDialog(this)
            .setTitle(e.name)
            .setItems(items.map { it.first }.toTypedArray()) { _, which -> items[which].second() }
            .show()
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

    /** カートリッジのラベルを画像から選ぶ。自分で選んだものがあるときは、自動取得に戻すこともできる */
    private fun chooseCartLabel(e: RomStore.RomEntry) {
        val custom = BoxArt.labelUserFile(store, e.name).exists()
        val items = if (custom) arrayOf(getString(R.string.label_pick), getString(R.string.label_revert))
            else arrayOf(getString(R.string.label_pick))
        PadDialog(this)
            .setTitle(R.string.pgm_cartLabel_title)
            .setItems(items) { _, which ->
                if (!custom || which == 0) {
                    busy = true
                    pickLabel.launch(arrayOf("image/*"))
                } else {
                    // 自分で選んだものを消して、自動で取ってきたものに戻す（無ければ次に探し直す）
                    BoxArt.labelUserFile(store, e.name).delete()
                    CartLabels.clearMiss(store, e.name)
                    Toast.makeText(this, R.string.label_reverted, Toast.LENGTH_SHORT).show()
                    close(result(ACTION_UPDATE).putExtra(RESULT_LABEL, true))
                }
            }
            .setNegativeButton(android.R.string.cancel, null)
            .show()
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

    /** 通信ケーブルの相手（2P）のゲームを選ぶ。同じ機種（GBA どうし / GB・GBC どうし）だけ。
     *  選んだら結果で返し、起動は一覧の画面でする */
    private fun chooseLinkPartner(first: RomStore.RomEntry) {
        fun isGba(e: RomStore.RomEntry) = e.extension in setOf("gba", "agb", "mb")
        val candidates = store.listRoms().filter { isGba(it) == isGba(first) }
        PadDialog(this)
            .setTitle(R.string.link_choose)
            .setItems(candidates.map { if (it.name == first.name) getString(R.string.link_same, it.nameWithoutExtension) else it.nameWithoutExtension }.toTypedArray()) { _, which ->
                val partners = arrayListOf(candidates[which])
                // GBA は 4 人まで：続けて 3P・4P を選べる
                fun next() {
                    if (!isGba(first) || partners.size >= 3) {
                        close(result(ACTION_LINK).putStringArrayListExtra(RESULT_PARTNERS, ArrayList(partners.map { it.name })))
                        return
                    }
                    PadDialog(this)
                        .setTitle(getString(R.string.link_choose_more, partners.size + 2))
                        .setItems(candidates.map { it.nameWithoutExtension }.toTypedArray()) { _, w ->
                            partners += candidates[w]
                            next()
                        }
                        .setPositiveButton(getString(R.string.link_start_now, partners.size + 1)) { _, _ ->
                            close(result(ACTION_LINK).putStringArrayListExtra(RESULT_PARTNERS, ArrayList(partners.map { it.name })))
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
                close(result(ACTION_DELETED))
            }
            .setNegativeButton(android.R.string.cancel, null)
            .show()
    }

    companion object {
        private const val EXTRA_GAME = "game"
        const val RESULT_ACTION = "gm_action"
        const val RESULT_FAV = "gm_fav"
        const val RESULT_COLOR_ID = "gm_color_id"
        const val RESULT_COLOR_ARGB = "gm_color_argb"
        const val RESULT_LABEL = "gm_label"
        const val RESULT_PARTNERS = "gm_partners"
        const val ACTION_PLAY = "play"
        const val ACTION_NET = "net"
        const val ACTION_LINK = "link"
        const val ACTION_UPDATE = "update"
        const val ACTION_DELETED = "deleted"

        fun intent(context: Context, gameId: String): Intent =
            Intent(context, GameMenuActivity::class.java).putExtra(EXTRA_GAME, gameId)
    }
}
