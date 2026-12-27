package com.mgba.emulator

import android.content.Context
import android.text.Editable
import android.text.TextWatcher
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.widget.ArrayAdapter
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ListView
import android.widget.TextView
import androidx.preference.ListPreference
import androidx.preference.Preference
import androidx.preference.PreferenceGroup
import androidx.preference.PreferenceManager
import androidx.preference.PreferenceScreen

/**
 * 設定内の検索（項目11）。
 *   索引は設定の XML（prefs_global / prefs_game）を、実データとは別の仮の保存先へ読み込んで作る。
 *   そうすると、見出し・説明・選択肢の文言が「今の言語で実際に表示される文字列」として取れ、
 *   実の設定値には一切触らない（読み込みで仮の保存先に初期値が書かれても、作り終わったら消す）。
 *   一致は見出し・説明・分類の名前・選択肢の文言に対して、言葉を空白で分けた全部を含むものとする。
 *   結果を選ぶと SettingsActivity.navigateToSetting が、その項目のある分類を開いて行まで寄せる。
 *   今の設定画面で表示されていない項目（コントローラー接続時だけの項目、開き元で
 *   出し分ける項目、機種で出し分ける項目など）は、索引の時点で落とす（hiddenKeys）。
 *   逆に、XML 既定では非表示だが画面側の条件で表示に戻る項目（padChecker /
 *   padBattery）は、表示条件が成立しているときは索引でも表示として扱う（shownKeys）。
 */
object SettingsSearch {

    /** 検索結果の1件。isScreen のときは分類そのもの（key = 分類のキー、screenKey = その親） */
    data class Entry(
        val key: String,
        val title: String,
        val summary: String?,
        val screenKey: String?,
        val screenTitle: String?,
        val isScreen: Boolean,
        val haystack: String,
    )

    private const val PROBE_PREFS = "mgba_search_probe"

    // ゲームごとの設定で、片方の機種でだけ使う項目（GameSettingsFragment の
    // GBA_ONLY / GB_ONLY と同じ組。あちらは private で参照できないため写しを持つ。
    // 項目を増減するときは両方を直すこと）
    private val GBA_ONLY = setOf("saveType", "rtcForce", "saveConvert", "hwRumble", "hwTilt", "hwGyro", "hwLight", "gbPlayer", "lightMode",
        "battlechip", "battlechipFlavor", "dolphinHost", "dolphinSearch", "audioHle", "vbaBugCompat", "mirroring", "idleLoop", "flashId",
        "romPad", "gbaPrefetch", "gbaRamInit", "rtcTzFix", "gbaGpioDevice", "romFlashIntel", "saveTiming", "wirelessAdapter")
    private val GB_ONLY = setOf("gbModel", "sgbBorders", "gbColors", "gbPalette", "gbMbc", "gbSramMax", "gbRamInit", "noHaltBug", "rtcAlign",
        "barcodeBoy", "turboFile", "turboFileCard", "turboFileProtect", "dmg07", "fullChanger", "printer", "mobileAdapter")

    /**
     * 今の設定画面では表示されていない項目のキー。
     * 設定画面側の出し分け（SettingsFragment / GameSettingsFragment が画面の木に
     * isVisible で付けている条件）と同じ条件を、索引を作る時点で判定する。
     * ここに入った項目は結果に出さない（出しても移動先の行が無く、無言で失敗する）。
     */
    private fun hiddenKeys(activity: SettingsActivity): Set<String> {
        val ctx = activity
        val hidden = HashSet<String>()
        val romName = activity.intent.getStringExtra(SettingsActivity.EXTRA_ROM)
        if (romName == null) {
            // 共通の設定
            // コントローラー接続時だけ・電池残量が取れる機器があるときだけ出す項目
            if (!PadChecker.hasExternalPad()) hidden += "padChecker"
            if (PadBattery.readings().isEmpty()) hidden += "padBattery"
            // 開き元で出し分ける項目（開き元に応じた索引にする）
            val origin = activity.settingsOrigin
            if (origin != SettingsActivity.ORIGIN_CART) hidden += "cartArrangement"
            if (origin != SettingsActivity.ORIGIN_LIST) hidden += "listImage"
            if (origin == SettingsActivity.ORIGIN_CART || origin == SettingsActivity.ORIGIN_GAME) hidden += "autoBoxArt"
            if (origin == SettingsActivity.ORIGIN_CART || origin == SettingsActivity.ORIGIN_GAME ||
                !DualScreen.hasSecondScreen(ctx)
            ) {
                hidden += "autoCompanion"
                hidden += "companionWrite"
            }
            // 同期の状態で出し分ける項目
            if (!CloudSync.isSignedIn(ctx)) hidden += "cloudRestore"
            if (CloudAccounts.pendingFrom(ctx) == null) hidden += "cloudAccountSwitch"
            if (NasSync.savedServers(ctx).isEmpty()) hidden += "nasRemoveServer"
            if (!NasSync.isConfigured(ctx)) hidden += "nasRestore"
            if (!FolderSync.isConfigured(ctx)) hidden += "folderRestore"
        } else {
            // ゲームごとの設定
            val store = RomStore(ctx)
            val entry = store.listRoms().firstOrNull { it.name == romName }
            // 機種で出し分ける項目（画面側は拡張子で判定している）
            val ext = romName.substringAfterLast('.', "").lowercase()
            if (ext in setOf("gba", "agb", "mb")) hidden += GB_ONLY
            else if (ext in setOf("gb", "gbc", "sgb", "cgb", "dmg")) hidden += GBA_ONLY
            // スーパーゲームボーイ非対応ソフトでは専用の枠の設定を出さない
            if (!store.sgbCapable(entry)) hidden += "sgbBorders"
            // 開発版コアが無いときはコアの選択を出さない
            if (!CoreSwitch.devCoreAvailable(ctx)) hidden += "core"
            // 下画面コンパニオンの分類（2画面でない・大きな ROM では分類ごと出さない）
            if (!DualScreen.hasSecondScreen(ctx) || (entry != null && CompanionFiles.isBigRom(ctx, entry))) {
                hidden += "companionCat"
            } else {
                // 書き込み許可は、今使うパックに書き込み権限があるときだけ出す
                val saveKey = GameConfig.gamePrefsName(store, romName)
                val pack = CompanionChoice.chosenPack(ctx, saveKey)?.let { CompanionPack.parse(it.dir) }
                if (pack?.canWrite != true) hidden += "companionWriteOk"
            }
            // 「共通へ戻す」は、このゲーム専用の割り当てがあるときだけ出す
            val gamePrefs = ctx.getSharedPreferences(GameConfig.gamePrefsName(store, romName), Context.MODE_PRIVATE)
            if (!KeyMap.hasGameOverride(gamePrefs)) hidden += "keymapGameReset"
        }
        return hidden
    }

    /**
     * XML 既定では非表示だが、画面側の条件で表示に戻る項目のうち、今表示されているもののキー。
     * hiddenKeys と対になる集合で、条件は画面側（GlobalSettingsFragment.updatePadChecker /
     * updatePadBattery）と同じ。ここに入った項目は、索引の仮の木でも表示に戻してから辿る。
     * （XML 既定が非表示の項目は prefs_global の padChecker / padBattery の2件だけ。
     * 条件が成立していないときは hiddenKeys 側に入るため、両方に入ることは無い）
     */
    private fun shownKeys(activity: SettingsActivity): Set<String> {
        val shown = HashSet<String>()
        if (activity.intent.getStringExtra(SettingsActivity.EXTRA_ROM) == null) {
            // 共通の設定：コントローラー接続時だけ・電池残量が取れる機器があるときだけ出す項目
            if (PadChecker.hasExternalPad()) shown += "padChecker"
            if (PadBattery.readings().isNotEmpty()) shown += "padBattery"
        }
        return shown
    }

    /** 設定 XML から索引を作る（仮の保存先を使うので、実の設定は変わらない）。
     * [hidden] の項目は、仮の木の側でも非表示にしてから辿る（結果に出さない）。
     * [shown] の項目は、XML 既定が非表示でも仮の木の側で表示に戻してから辿る */
    fun buildIndex(context: Context, xmlRes: Int, hidden: Set<String> = emptySet(), shown: Set<String> = emptySet()): List<Entry> {
        val pm = PreferenceManager(context)
        pm.setSharedPreferencesName(PROBE_PREFS)
        pm.setSharedPreferencesMode(Context.MODE_PRIVATE)
        val root = pm.inflateFromResource(context, xmlRes, null) ?: return emptyList()
        for (key in shown) root.findPreference<Preference>(key)?.isVisible = true
        for (key in hidden) root.findPreference<Preference>(key)?.isVisible = false
        val out = ArrayList<Entry>()
        walk(root, null, null, out)
        // 仮の保存先に書かれた初期値を消す（次回も空の状態から作るため）
        runCatching { context.getSharedPreferences(PROBE_PREFS, Context.MODE_PRIVATE).edit().clear().commit() }
        return out
    }

    private fun walk(group: PreferenceGroup, screenKey: String?, screenTitle: String?, out: ArrayList<Entry>) {
        for (i in 0 until group.preferenceCount) {
            val p = group.getPreference(i)
            // 表示されていない項目は結果に出さない（分類・見出しごと隠れている場合は中身も辿らない）
            if (!p.isVisible) continue
            if (p is PreferenceScreen) {
                // 分類そのものも結果に出す（分類の名前で探せるように）。中身はその分類に属するものとして辿る
                val t = p.title?.toString().orEmpty()
                if (p.key != null && t.isNotEmpty()) {
                    val hay = listOfNotNull(t, p.summary?.toString(), screenTitle).joinToString(" ").lowercase()
                    out += Entry(p.key!!, t, p.summary?.toString(), screenKey, screenTitle, true, hay)
                }
                walk(p, p.key ?: screenKey, p.title?.toString() ?: screenTitle, out)
                continue
            }
            if (p is PreferenceGroup) { // PreferenceCategory など：所属は変えずに中へ
                walk(p, screenKey, screenTitle, out)
                continue
            }
            val key = p.key ?: continue
            val title = p.title?.toString().orEmpty()
            if (title.isEmpty()) continue
            val summary = p.summary?.toString()
            val choices = (p as? ListPreference)?.entries?.joinToString(" ") { it.toString() }
            val hay = listOfNotNull(title, summary, screenTitle, choices).joinToString(" ").lowercase()
            out += Entry(key, title, summary, screenKey, screenTitle, false, hay)
        }
    }

    /** 言葉（空白区切り・全部含む）で探す。見出しに含むものを先に並べる */
    fun search(index: List<Entry>, query: String): List<Entry> {
        val words = query.trim().lowercase().split(Regex("\\s+")).filter { it.isNotEmpty() }
        if (words.isEmpty()) return emptyList()
        return index.filter { e -> words.all { w -> e.haystack.contains(w) } }
            .sortedBy { e -> if (words.all { w -> e.title.lowercase().contains(w) }) 0 else 1 }
    }

    /** 検索ダイアログを出す（設定画面のツールバーから呼ばれる） */
    fun show(activity: SettingsActivity) {
        val ctx = activity
        val isGame = activity.intent.getStringExtra(SettingsActivity.EXTRA_ROM) != null
        val index = buildIndex(ctx, if (isGame) R.xml.prefs_game else R.xml.prefs_global, hiddenKeys(activity), shownKeys(activity))
        val density = ctx.resources.displayMetrics.density
        fun dp(v: Int) = (v * density).toInt()
        val box = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(20), dp(8), dp(20), dp(4))
        }
        val input = EditText(ctx).apply {
            hint = ctx.getString(R.string.settings_search_hint)
            isSingleLine = true
            setTextSize(android.util.TypedValue.COMPLEX_UNIT_SP, 17f)
        }
        val list = ListView(ctx).apply {
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(340))
            dividerHeight = 0
        }
        val empty = TextView(ctx).apply {
            text = ctx.getString(R.string.settings_search_empty)
            setPadding(0, dp(14), 0, dp(10))
            visibility = View.GONE
        }
        box.addView(input)
        box.addView(list)
        box.addView(empty)
        val adapter = object : ArrayAdapter<Entry>(ctx, android.R.layout.simple_list_item_2, ArrayList<Entry>()) {
            override fun getView(position: Int, convertView: View?, parent: ViewGroup): View {
                val v = super.getView(position, convertView, parent)
                val e = getItem(position)!!
                (v.findViewById<TextView>(android.R.id.text1)).text = e.title
                (v.findViewById<TextView>(android.R.id.text2)).text = e.screenTitle ?: e.summary ?: ""
                return v
            }
        }
        list.adapter = adapter
        val dialog = PadDialog(ctx)
            .setTitle(R.string.settings_search_title)
            .setView(box)
            .setNegativeButton(android.R.string.cancel, null)
            .create()
        fun refresh() {
            val r = search(index, input.text?.toString().orEmpty())
            adapter.clear()
            adapter.addAll(r)
            adapter.notifyDataSetChanged()
            empty.visibility = if (r.isEmpty() && !input.text.isNullOrBlank()) View.VISIBLE else View.GONE
        }
        input.addTextChangedListener(object : TextWatcher {
            override fun afterTextChanged(s: Editable?) { refresh() }
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {}
        })
        list.setOnItemClickListener { _, _, pos, _ ->
            val e = adapter.getItem(pos) ?: return@setOnItemClickListener
            dialog.dismiss()
            activity.navigateToSetting(e)
        }
        dialog.show()
        dialog.window?.setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_STATE_VISIBLE)
        input.requestFocus()
    }
}
