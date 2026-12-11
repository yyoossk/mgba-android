package com.mgba.emulator

import android.app.Dialog
import android.content.Context
import android.content.DialogInterface
import android.content.Intent
import android.os.Bundle
import android.text.InputType
import android.view.KeyEvent
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.fragment.app.DialogFragment
import androidx.preference.EditTextPreference
import androidx.preference.ListPreference
import androidx.preference.Preference
import androidx.preference.PreferenceFragmentCompat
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
        // 分類の画面から戻ったら、題名を戻す
        supportFragmentManager.addOnBackStackChangedListener {
            if (supportFragmentManager.backStackEntryCount == 0) title = baseTitle
        }

        val rom = intent.getStringExtra(EXTRA_ROM)
        // ゲームの設定は、ゲームの名前を副題に（長い名前・長い言語でも題名が切れないように）
        title = getString(R.string.settings_title)
        if (rom != null) supportActionBar?.subtitle = rom.substringBeforeLast('.')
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

    /** 分類（映像・音声・入力など）を押したら、その分類の画面を開く（RetroArch の設定と同じ） */
    override fun onPreferenceStartScreen(caller: androidx.preference.PreferenceFragmentCompat, pref: androidx.preference.PreferenceScreen): Boolean {
        val f = GlobalSettingsFragment().apply {
            arguments = Bundle().apply { putString(androidx.preference.PreferenceFragmentCompat.ARG_PREFERENCE_ROOT, pref.key) }
        }
        supportFragmentManager.beginTransaction().replace(R.id.container, f).addToBackStack(pref.key).commit()
        title = pref.title
        return true
    }

    companion object {
        const val EXTRA_ROM = "rom"

        fun open(context: Context, romName: String?) {
            context.startActivity(Intent(context, SettingsActivity::class.java).apply {
                if (romName != null) putExtra(EXTRA_ROM, romName)
            })
        }
    }
}

/**
 * ゲームごとの設定を、メニュー画面の上に重ねて出す（v1.16.10）。
 *
 * 前は SettingsActivity（別の画面）を開いていたので、カートリッジメニュー・ボックスアートメニューから
 * 開くと画面が切り替わり（その切り替わりでも一瞬乱れた）、閉じるときの B（戻る）が下の画面にも届いて
 * アプリごと終わることがあった。重ねて出せば、切り替わり自体が無く、B ではこの設定だけが閉じて
 * メニューに戻る。
 * 中身は GameSettingsFragment そのまま（設定の保存先・項目は変えていない）。
 * 見た目は PadDialog（歯車のメニューなど）と同じ面の色・角の丸さにし、キーの置き換え
 * （コントローラーの決定・キャンセル）と上下の帯を出さない処理も PadDialog の create() と同じにする。
 */
class GameSettingsDialogFragment : DialogFragment() {
    private var onClosed: (() -> Unit)? = null

    override fun onCreateDialog(savedInstanceState: Bundle?): Dialog {
        val d = androidx.appcompat.app.AppCompatDialog(requireContext(), androidx.appcompat.R.style.Theme_AppCompat_DayNight_Dialog)
        // 有機EL の本当の黒: このダイアログは Activity のテーマを引き継がないので、ダイアログ側のテーマにも当てる
        OledBlack.applyToTheme(requireContext(), d.context.theme)
        return d
    }

    override fun onCreateView(inflater: android.view.LayoutInflater, container: ViewGroup?, savedInstanceState: Bundle?): View {
        val act = requireActivity()
        val dp = resources.displayMetrics.density
        val rom = requireArguments().getString(SettingsActivity.EXTRA_ROM)!!
        // ダイアログと同じ面（テーマの colorSurface・角 28dp）
        val surface = android.util.TypedValue().also { act.theme.resolveAttribute(com.google.android.material.R.attr.colorSurface, it, true) }.data
        val root = android.widget.LinearLayout(act).apply {
            orientation = android.widget.LinearLayout.VERTICAL
            background = android.graphics.drawable.GradientDrawable().apply {
                setColor(surface)
                cornerRadius = 28f * dp
            }
        }
        root.addView(android.widget.TextView(act).apply {
            text = rom.substringBeforeLast('.')
            textSize = 20f
            setPadding((24 * dp).toInt(), (20 * dp).toInt(), (24 * dp).toInt(), (4 * dp).toInt())
        })
        root.addView(FrameLayout(act).apply { id = R.id.game_settings_container },
            android.widget.LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))
        return root
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)
        if (childFragmentManager.findFragmentByTag(TAG_CONTENT) == null) {
            val f = GameSettingsFragment().apply {
                arguments = Bundle().apply { putString(SettingsActivity.EXTRA_ROM, requireArguments().getString(SettingsActivity.EXTRA_ROM)) }
            }
            childFragmentManager.beginTransaction().add(R.id.game_settings_container, f, TAG_CONTENT).commitNow()
        }
    }

    override fun onStart() {
        super.onStart()
        val d = dialog ?: return
        // 設定の項目が一覧で見える大きさにする（画面いっぱいにしない＝メニューの上に重なっている形）
        val dm = resources.displayMetrics
        d.window?.setLayout((dm.widthPixels * 0.94f).toInt(), (dm.heightPixels * 0.84f).toInt())
        d.window?.setBackgroundDrawable(android.graphics.drawable.ColorDrawable(android.graphics.Color.TRANSPARENT))
        // PadDialog と同じ：上下の帯を出さない／コントローラーのボタンを決定・キャンセルに置き換える（B・戻るでは、この設定だけが閉じる）
        d.window?.let { SystemBars.hideWindow(it) }
        d.setOnKeyListener { dialog, _, event ->
            // 既に「戻る・決定」のキーそのものは置き換えない（既定の動きにそのまま渡す）。
            // 置き換えたキーをもう一度この窓に送り直すと、送り直した分にも同じ置き換えがかかり、
            // 二重に処理される（閉じる処理が重なる）ため。あわせて、閉じる片付けの最中に届いた
            // キーは受けない（外れたあとのフラグメントに触ると落ちる）
            if (event.keyCode == KeyEvent.KEYCODE_BACK || event.keyCode == KeyEvent.KEYCODE_DPAD_CENTER ||
                event.keyCode == KeyEvent.KEYCODE_ENTER) return@setOnKeyListener false
            if (!isAdded) return@setOnKeyListener false
            val dlg = dialog as Dialog
            val to = MenuKeys.menuTranslate(dlg.context, event) ?: return@setOnKeyListener false
            dlg.dispatchKeyEvent(KeyEvent(event.action, to))
            true
        }
    }

    override fun onDismiss(dialog: DialogInterface) {
        super.onDismiss(dialog)
        onClosed?.invoke()
    }

    /** パッチを変えたときなど、設定の保存先（キー）が変わるので開き直す。画面ごと開き直すことはしない */
    fun reopen() {
        val act = activity as? AppCompatActivity ?: return
        val rom = arguments?.getString(SettingsActivity.EXTRA_ROM) ?: return
        show(act, rom, onClosed) // show のほうで今のものを閉じてから出し直す
    }

    companion object {
        private const val TAG = "gameSettingsDialog"
        private const val TAG_CONTENT = "gameSettingsContent"

        /** 重ねて出した個別設定がまだ出ている（閉じる片付けの途中も含む）か */
        fun isShowing(activity: AppCompatActivity): Boolean =
            activity.supportFragmentManager.findFragmentByTag(TAG) != null

        /** メニュー画面の上に、ゲームごとの設定を重ねて出す。閉じたら onClosed（下の画面の「戻る」よけの印に使う） */
        fun show(activity: AppCompatActivity, romName: String, onClosed: (() -> Unit)? = null) {
            val fm = activity.supportFragmentManager
            // 既に出ていたら閉じてから出し直す（開き直しのときに、前のものが残っていて出せない、とならないように）
            fm.findFragmentByTag(TAG)?.let { fm.beginTransaction().remove(it).commitNow() }
            GameSettingsDialogFragment().apply {
                arguments = Bundle().apply { putString(SettingsActivity.EXTRA_ROM, romName) }
                this.onClosed = onClosed
            }.show(fm, TAG)
        }
    }
}

/** 共通の設定 */
class GlobalSettingsFragment : PreferenceFragmentCompat() {
    private lateinit var store: RomStore
    private var biosTarget: RomStore.Bios? = null
    private val io = Executors.newSingleThreadExecutor()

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
        folderPicker.on("crashLogFolder", onPicked = { uri, _ ->
            val ctx = requireContext().applicationContext
            Folders.keep(ctx, uri, true)
            io.execute {
                CrashLog.setFolder(ctx, uri)
                activity?.runOnUiThread { if (isAdded) updateSummaries() }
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
                if (g.getString("gbDefaultModel", "CGB") != "SGB") PadDialog(requireContext())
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

    private val pickDat = registerForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { uris ->
        if (uris.isNotEmpty()) {
            val ctx = requireContext()
            var added = 0
            for (u in uris) {
                val text = runCatching { ctx.contentResolver.openInputStream(u)?.use { it.readBytes().toString(Charsets.UTF_8) } }.getOrNull() ?: continue
                added += RomCheck.importDat(ctx, text)
            }
            Toast.makeText(ctx, getString(R.string.dat_imported, added, RomCheck.datCount(ctx)), Toast.LENGTH_LONG).show()
            updateSummaries()
        }
    }

    private val pickOverrides = registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) {
            val ctx = requireContext()
            val text = runCatching { ctx.contentResolver.openInputStream(uri)?.use { it.readBytes().toString(Charsets.UTF_8) } }.getOrNull()
            val n = text?.let { Overrides.count(it) } ?: 0
            if (text != null && n > 0) {
                store.overridesFile().writeText(text)
                Toast.makeText(ctx, getString(R.string.overrides_imported, n), Toast.LENGTH_LONG).show()
            } else {
                Toast.makeText(ctx, R.string.overrides_failed, Toast.LENGTH_LONG).show()
            }
            updateSummaries()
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

    /** 落ちたときのログの保存先（選んだら、今あるログもそこへ写す。受け口は onCreate のキー方式） */
    private fun pickCrashLogFolder() = folderPicker.pickKey("crashLogFolder")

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
        // RetroAchievements：パスワードは伏せ字。入れ直したら古いトークンは捨てる
        findPreference<androidx.preference.EditTextPreference>("raPassword")?.apply {
            setOnBindEditTextListener { it.inputType = android.text.InputType.TYPE_CLASS_TEXT or android.text.InputType.TYPE_TEXT_VARIATION_PASSWORD }
            summaryProvider = androidx.preference.Preference.SummaryProvider<androidx.preference.EditTextPreference> { p ->
                val prefs = p.sharedPreferences
                when {
                    !prefs?.getString("raToken", "").isNullOrEmpty() -> getString(R.string.ra_logged_in)
                    !p.text.isNullOrEmpty() -> "••••••"
                    else -> getString(R.string.ra_password_summary)
                }
            }
            setOnPreferenceChangeListener { p, _ -> p.sharedPreferences?.edit()?.remove("raToken")?.apply(); true }
        }
        findPreference<androidx.preference.EditTextPreference>("raUser")?.setOnPreferenceChangeListener { p, _ ->
            p.sharedPreferences?.edit()?.remove("raToken")?.apply(); true
        }
        // アプリの更新：いまの版を出し、押したらすぐ確かめる
        findPreference<Preference>("updateCheck")?.apply {
            summary = if (Updater.buildNumber > 0) getString(R.string.update_current, Updater.versionLabel) else getString(R.string.update_local_build)
            setOnPreferenceClickListener { activity?.let { Updater.checkNow(it) }; true }
        }
        findPreference<Preference>("raLogout")?.setOnPreferenceClickListener { p ->
            p.sharedPreferences?.edit()?.remove("raToken")?.remove("raPassword")?.apply()
            Toast.makeText(requireContext(), R.string.ra_logged_out, Toast.LENGTH_SHORT).show()
            true
        }
    }

    private fun updateSummaries() {
        for (b in RomStore.Bios.values()) {
            findPreference<Preference>("bios_" + b.name)?.summary =
                getString(if (store.biosFile(b).exists()) R.string.bios_state_set else R.string.bios_state_none)
        }
        findPreference<Preference>("crashLogFolder")?.summary = requireContext().let { c ->
            (CrashLog.folder(c)?.let { getString(R.string.crashlog_summary, Folders.label(it)) } ?: getString(R.string.crashlog_summary_none)) +
                "\n" + getString(R.string.crashlog_count, CrashLog.dir(c).listFiles()?.count { it.name.startsWith("mgba_") } ?: 0)
        }
        findPreference<Preference>("otherSaveFolder")?.summary = OtherSaves.summary(requireContext()) ?: getString(R.string.other_save_folder_none)
        findPreference<Preference>("romFolder")?.summary = store.romFolder()?.let { getString(R.string.folder_set, Folders.label(it)) } ?: getString(R.string.folder_none)
        if (store.overridesFile().exists()) {
            findPreference<Preference>("overrides")?.summary = getString(R.string.overrides_set)
        }
        for (gba in listOf(false, true)) findPreference<Preference>(Shell.prefKey(gba))?.let { pref ->
            val id = pref.sharedPreferences?.getString(Shell.prefKey(gba), "") ?: ""
            pref.summary = Shell.choices(requireContext(), gba).firstOrNull { it.first == id }?.second ?: getString(R.string.shell_none)
        }
        RomCheck.datCount(requireContext()).takeIf { it > 0 }?.let { n ->
            findPreference<Preference>("dat")?.summary = getString(R.string.dat_summary_count, n)
        }
    }

    override fun onResume() {
        super.onResume()
        updateSummaries() // スキンを探す画面から戻ったときなど
        updatePadChecker()
        context?.getSystemService(android.hardware.input.InputManager::class.java)?.registerInputDeviceListener(padListener, null)
    }

    override fun onPause() {
        super.onPause()
        context?.getSystemService(android.hardware.input.InputManager::class.java)?.unregisterInputDeviceListener(padListener)
    }

    /** ボタンチェッカーは、外付けのコントローラーがつながっているときだけ出す（つないだ・外したらすぐ合わせる） */
    private fun updatePadChecker() {
        findPreference<Preference>("padChecker")?.isVisible = PadChecker.hasExternalPad()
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
                        for (gba in listOf(false, true)) if (GameConfig.globalPrefs(requireContext()).getString(Shell.prefKey(gba), "") == id) e.putString(Shell.prefKey(gba), "")
                        e.apply()
                        updateSummaries()
                    }.show()
            }
            key == "log" -> LogDialog.show(requireContext())
            key == "padCalibrate" -> activity?.let { a -> PadCalibrate.show(a) { updateSummaries() } }
            key == "padChecker" -> activity?.let { a -> PadChecker.show(a) }
            key == "exitApp" -> {
                // 設定の一番下：「mGBAを終了」。押したら、本当に終了するか聞いてからアプリを終わる
                val ctx = requireContext()
                PadDialog(ctx)
                    .setTitle(R.string.exit_app_confirm_title)
                    .setMessage(R.string.exit_app_confirm_msg)
                    .setNegativeButton(android.R.string.cancel, null)
                    .setPositiveButton(R.string.exit_app_do) { _, _ ->
                        val act = activity ?: return@setPositiveButton
                        act.finishAffinity()
                        // 本体のプロセスも終える（棚の画面はタスクごと終わり、向こうの onDestroy で自プロセスも終わる）
                        android.os.Handler(android.os.Looper.getMainLooper()).postDelayed({
                            android.os.Process.killProcess(android.os.Process.myPid())
                        }, 300)
                    }
                    .show()
            }
            key == "resetAll" -> {
                val ctx = requireContext()
                PadDialog(ctx)
                    .setTitle(R.string.reset_confirm_title)
                    .setMessage(R.string.reset_confirm_msg)
                    .setNegativeButton(android.R.string.cancel, null)
                    .setPositiveButton(R.string.reset_do) { _, _ ->
                        SettingsReset.resetAll(ctx)
                        Toast.makeText(ctx, R.string.reset_done, Toast.LENGTH_LONG).show()
                        activity?.recreate()
                    }
                    .show()
            }
            key == "crashLogFolder" -> {
                val ctx = requireContext()
                val has = CrashLog.folder(ctx) != null
                val items = arrayListOf(getString(R.string.crashlog_pick), getString(R.string.crashlog_zip))
                if (has) { items += getString(R.string.crashlog_open); items += getString(R.string.crashlog_clear) }
                PadDialog(ctx)
                    .setTitle(preference.title)
                    .setItems(items.toTypedArray()) { _, which ->
                        when (which) {
                            0 -> pickCrashLogFolder()
                            1 -> exportLogZip.launch(CrashLog.zipName())
                            2 -> if (!CrashLog.openFolder(ctx)) Toast.makeText(ctx, R.string.crashlog_open_failed, Toast.LENGTH_LONG).show()
                            else -> { CrashLog.setFolder(ctx, null); updateSummaries() }
                        }
                    }
                    .show()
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
            "romPad", "gbaPrefetch", "gbaRamInit", "rtcTzFix", "gbaGpioDevice", "romFlashIntel", "saveTiming")
        /** GB・GBC のゲームだけで使う設定 */
        private val GB_ONLY = setOf("gbModel", "sgbBorders", "gbColors", "gbPalette", "gbMbc", "gbSramMax", "gbRamInit", "noHaltBug", "rtcAlign",
            "barcodeBoy", "turboFile", "turboFileCard", "turboFileProtect", "dmg07", "fullChanger", "printer", "mobileAdapter")
    }

    private lateinit var store: RomStore
    private lateinit var romName: String

    private val pickPatch = registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) {
            val ok = store.addPatch(romName, uri)
            Toast.makeText(requireContext(), if (ok) R.string.patch_set else R.string.patch_failed, Toast.LENGTH_SHORT).show()
            if (ok) {
                // 元の ROM の版が合っているか・ほかのパッチと同じ場所を書き換えていないかを確かめる（裏で）
                val act = requireActivity()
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
            val ok = store.importSave(romName, uri)
            Toast.makeText(requireContext(), if (ok) R.string.save_imported else R.string.save_import_failed, Toast.LENGTH_SHORT).show()
            if (ok) importKindLabel(store.lastImportKind)?.let { Toast.makeText(requireContext(), getString(R.string.save_import_kind, it), Toast.LENGTH_LONG).show() }
            // 電池セーブの大きさから GBA のセーブの種類が分かれば、合わせるか聞く
            val size = store.saveFile(romName).length()
            val guess = Diagnose.saveTypeBySize(size)
            val current = preferenceManager.sharedPreferences?.getString("saveType", "-1") ?: "-1"
            if (ok && guess != null && guess.first != current && romName.substringAfterLast('.').lowercase() in setOf("gba", "agb")) {
                PadDialog(requireContext())
                    .setMessage(getString(R.string.save_size_hint, size / 1024.0, getString(guess.second)))
                    .setPositiveButton(R.string.save_size_apply) { _, _ ->
                        preferenceManager.sharedPreferences?.edit()?.putString("saveType", guess.first)?.apply()
                        findPreference<ListPreference>("saveType")?.value = guess.first
                    }
                    .setNegativeButton(R.string.save_size_keep, null)
                    .show()
            }
        }
    }
    private val exportSave = registerForActivityResult(ActivityResultContracts.CreateDocument("application/octet-stream")) { uri ->
        if (uri != null) {
            val ok = store.exportSave(romName, uri)
            Toast.makeText(requireContext(), if (ok) R.string.save_exported else R.string.save_export_failed, Toast.LENGTH_SHORT).show()
        }
    }

    override fun onCreatePreferences(savedInstanceState: Bundle?, rootKey: String?) {
        store = RomStore(requireContext())
        romName = requireArguments().getString(SettingsActivity.EXTRA_ROM)!!
        preferenceManager.sharedPreferencesName = GameConfig.gamePrefsName(store, romName)
        preferenceManager.sharedPreferencesMode = CoreSwitch.prefsMode() // 開発版のコアは別のプロセスで動くので、毎回読み直す
        setPreferencesFromResource(R.xml.prefs_game, rootKey)
        preferenceScreen.allowMultiLineTitles()
        hideOtherPlatform()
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
        updateSummaries()
    }

    /** GBA のゲームでは GB だけの設定を、GB・GBC のゲームでは GBA だけの設定を出さない（拡張子で分からないとき＝zip などは全部出す） */
    private fun hideOtherPlatform() {
        val ext = romName.substringAfterLast('.', "").lowercase()
        val gba = ext in setOf("gba", "agb", "mb")
        val gb = ext in setOf("gb", "gbc", "sgb", "cgb", "dmg")
        if (!gba && !gb) return
        val hide = if (gba) GB_ONLY else GBA_ONLY
        hide.forEach { findPreference<Preference>(it)?.isVisible = false }
        // 中身が全部隠れた分類は、見出しごと隠す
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
        val current = preferenceManager.sharedPreferences?.getString("customBorder", "").orEmpty()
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
                if (preferenceManager.sharedPreferences?.getString("customBorder", "") == n) setBorder("")
                Toast.makeText(ctx, getString(R.string.border_deleted, n), Toast.LENGTH_SHORT).show()
            }
            .setNegativeButton(android.R.string.cancel, null)
            .show()
    }

    private fun updateSummaries() {
        findPreference<Preference>("customBorder")?.summary =
            preferenceManager.sharedPreferences?.getString("customBorder", "").orEmpty().ifEmpty { getString(R.string.border_none) }
        val patches = store.patchesFor(romName)
        findPreference<Preference>("patches")?.summary =
            if (patches.isEmpty()) getString(R.string.patch_none) else patches.joinToString(" → ") { store.patchDisplayName(it) }
        val cheats = CheatFile.load(store.cheatFile(romName))
        findPreference<Preference>("cheats")?.summary = getString(R.string.cheat_count, cheats.size, cheats.count { it.enabled })
    }

    /** パッチを変えるとセーブ名（＝設定の保存先）が変わるので開き直す */
    private fun reopenForNewKey() {
        // メニューの上に重ねて開いているときは、重ねた設定だけ開き直す
        // （画面のほうを開き直すと、メニュー画面ごと終わってしまう。v1.16.10）
        (parentFragment as? GameSettingsDialogFragment)?.let { it.reopen(); return }
        activity?.let {
            it.finish()
            SettingsActivity.open(it, romName)
        }
    }

    override fun onResume() {
        super.onResume()
        updateSummaries()
    }

    /** GBC 専用のソフト（ヘッダーの 0x143 が 0xC0） */
    private fun cgbOnly(): Boolean = runCatching {
        val f = store.listRoms().firstOrNull { it.name == romName }?.file ?: return@runCatching false
        java.io.RandomAccessFile(f, "r").use { r -> if (r.length() < 0x150) false else { r.seek(0x143); r.read() == 0xC0 } }
    }.getOrDefault(false)

    /**
     * スーパーゲームボーイ対応のソフト（ヘッダーの 0x146 が 0x03 で、旧ライセンシ 0x14B が 0x33）。
     * コアの GBValidModels と mgba_jni の sgbRun 判定と同じ。ヘッダーが読めないときは「対応」とみなし、項目を隠さない。
     */
    private fun sgbCapable(): Boolean = runCatching {
        val f = store.listRoms().firstOrNull { it.name == romName }?.file ?: return@runCatching true
        java.io.RandomAccessFile(f, "r").use { r ->
            if (r.length() < 0x150) true else { r.seek(0x146); val s = r.read(); r.seek(0x14B); s == 0x03 && r.read() == 0x33 }
        }
    }.getOrDefault(true)

    /*
     * v1.16.6：GBC 専用のソフトの「機種」では、動かない機種（ゲームボーイ・ポケット・スーパーゲームボーイ・2）をグレーにして選べなくする
     * （本物でも GBC・GBA でしか動かない）
     */
    override fun onDisplayPreferenceDialog(preference: Preference) {
        val cgb = preference.key == "gbModel" && cgbOnly()
        val noSgb = preference.key == "gbModel" && !sgbCapable()
        if (preference.key == "gbModel" && preference is ListPreference && (cgb || noSgb)) {
            val values = preference.entryValues.map { it.toString() }
            // GBC 専用ソフトでは GBC・GBA・おまかせだけ、SGB 対応でないソフトでは SGB・SGB2 を選べなくする
            val ok = values.filter { v ->
                (!cgb || v in setOf("", "CGB", "AGB")) && (!noSgb || v !in setOf("SGB", "SGB2"))
            }.toSet()
            val labels = preference.entries.map { it.toString() }
            val cur = values.indexOf(preference.value ?: "")
            val adapter = object : android.widget.ArrayAdapter<String>(requireContext(), android.R.layout.simple_list_item_single_choice, labels) {
                override fun isEnabled(position: Int) = values[position] in ok
                override fun areAllItemsEnabled() = false
                override fun getView(position: Int, convertView: android.view.View?, parent: android.view.ViewGroup): android.view.View {
                    val v = super.getView(position, convertView, parent)
                    v.isEnabled = isEnabled(position)
                    v.alpha = if (isEnabled(position)) 1f else 0.38f
                    return v
                }
            }
            PadDialog(requireContext())
                .setTitle(getString(R.string.pgm_gbModel_title) + if (cgb) "（" + getString(R.string.gbmodel_cgb_only) + "）" else "")
                .setSingleChoiceItems(adapter, cur) { d, which ->
                    if (values[which] in ok && preference.callChangeListener(values[which])) preference.value = values[which]
                    d.dismiss()
                }
                .setNegativeButton(android.R.string.cancel, null)
                .show()
            return
        }
        super.onDisplayPreferenceDialog(preference)
    }

    override fun onPreferenceTreeClick(preference: Preference): Boolean {
        when (preference.key) {
            "patches" -> showPatches()
            "customBorder" -> showBorders()
            "cheats" -> CheatsActivity.open(requireContext(), romName)
            "saveImport" -> pickSave.launch(arrayOf("*/*"))
            "saveExport" -> exportSave.launch(store.saveKey(romName) + ".sav")
            "saveBackup" -> showBackups()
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
                        store.restoreBackup(romName, list[which])
                        Toast.makeText(requireContext(), R.string.backup_restored, Toast.LENGTH_SHORT).show()
                    }
                    .setNegativeButton(android.R.string.cancel, null)
                    .show()
            }
            .show()
    }
}

/** ボタン割り当ての画面（押してもらったキーを記録する） */
object KeyMapDialog {
    /** まず、どのコントローラーの割り当てを変えるか選ぶ（共通・つないでいるコントローラー・前に作ったもの） */
    fun show(context: Context) {
        val prefs = GameConfig.globalPrefs(context)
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
                KeyMap.setProfileName(prefs, p, dev.name)
                choices += p to context.getString(R.string.keymap_device, dev.name)
            }
        }
        for (p in prefs.getStringSet("padProfiles", emptySet()) ?: emptySet()) {
            if (choices.none { it.first == p }) choices += p to context.getString(R.string.keymap_device_saved, KeyMap.profileName(prefs, p))
        }
        if (choices.size == 1) {
            showFor(context, null)
            return
        }
        PadDialog(context)
            .setTitle(R.string.keymap_choose)
            .setItems(choices.map { it.second }.toTypedArray()) { _, which -> showFor(context, choices[which].first) }
            .setNegativeButton(android.R.string.cancel, null)
            .show()
    }

    private fun showFor(context: Context, profile: String?) {
        val prefs = GameConfig.globalPrefs(context)
        val actions = KeyMap.Action.values()
        fun items() = actions.map { "${it.label(context)}：${KeyMap.describe(context, KeyMap.codesFor(prefs, it, profile))}" }.toTypedArray()
        lateinit var dialog: AlertDialog
        dialog = PadDialog(context)
            .setTitle(if (profile == null) context.getString(R.string.keymap_title) else KeyMap.profileName(prefs, profile))
            .setItems(items()) { _, which -> capture(context, actions[which], profile) { showFor(context, profile) } }
            .setNeutralButton(if (profile == null) R.string.keymap_reset else R.string.keymap_profile_delete) { _, _ ->
                KeyMap.resetAll(prefs, profile)
                if (profile == null) showFor(context, null)
            }
            .setNegativeButton(android.R.string.cancel, null)
            .create()
        dialog.show()
    }

    /** 次に押されたキーを、この操作に割り当てる（すでにほかの操作にあれば外す） */
    private fun capture(context: Context, action: KeyMap.Action, profile: String?, done: () -> Unit) {
        val prefs = GameConfig.globalPrefs(context)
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
    fun show(context: Context) {
        // エミュの記録に、端末の記録（このアプリの分だけ。開発版のプロセス・Kotlin の例外も入る）を足す
        val native = runCatching { NativeLib.getLog() }.getOrDefault("")
        val sys = runCatching {
            val p = Runtime.getRuntime().exec(arrayOf("logcat", "-d", "-v", "time", "-t", "600"))
            p.inputStream.bufferedReader().use { it.readText() }.also { p.waitFor() }
        }.getOrDefault("")
        val logText = (native + if (sys.isNotBlank()) "\n\n----- logcat -----\n$sys" else "").ifBlank { context.getString(R.string.log_empty) }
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
