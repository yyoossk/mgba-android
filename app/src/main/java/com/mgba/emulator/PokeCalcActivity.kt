package com.mgba.emulator

import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.text.InputType
import android.view.KeyEvent
import android.view.View
import android.view.ViewGroup
import android.widget.ArrayAdapter
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.RadioButton
import android.widget.RadioGroup
import android.widget.ScrollView
import android.widget.Spinner
import android.widget.TextView
import androidx.appcompat.app.AppCompatActivity
import java.util.Locale

/**
 * ポケモン手計算機（FEATURE 6）。手入力だけの独立した道具画面で、ゲームのデータは使わない。
 *
 * - 第3世代: (a) PID + TID + SID → 色違い（スター/スクエア区別）・性格・性別・特性スロット
 *            (b) IV → めざめるパワーのタイプ・威力
 * - 第2世代: (b) DV → めざめるパワー、(c) DV → 色違い・性別・アンノーンの文字
 * 世代はハブから渡された初期値で開き、画面上の切替でも変えられる。
 * 計算式は基盤（Gen3Formulas / Gen2Formulas）と [PokeCalcLogic] に集約し、ここには置かない。
 * 不正な入力はその欄にインラインでエラーを出し、落ちない。
 *
 * 入口は [start] のみ。ゲーム中メニューへの組み込みは「ポケモン」ハブ側が行う。
 */
class PokeCalcActivity : AppCompatActivity() {

    override fun dispatchKeyEvent(event: KeyEvent): Boolean = super.dispatchKeyEvent(MenuKeys.translated(this, event))

    private var gen3 = true

    private fun japanese(): Boolean = Locale.getDefault().language == "ja"

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        OledBlack.apply(this)
        gen3 = intent.getBooleanExtra(EXTRA_GEN3, true)
        setContentView(R.layout.activity_settings)
        val toolbar = findViewById<com.google.android.material.appbar.MaterialToolbar>(R.id.toolbar)
        setSupportActionBar(toolbar)
        supportActionBar?.setDisplayHomeAsUpEnabled(true)
        toolbar.setNavigationOnClickListener { finish() }
        title = getString(R.string.poke_calc_title)

        val ctx = this
        val d = resources.displayMetrics.density
        val pad = (16 * d).toInt()
        fun dp(v: Int) = (v * d).toInt()

        val root = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(pad, pad / 2, pad, pad)
        }
        fun label(res: Int) = TextView(ctx).apply {
            setText(res)
            setPadding(0, dp(10), 0, 0)
        }
        fun numberInput(hintRes: Int, hex: Boolean = false) = EditText(ctx).apply {
            inputType = if (hex) InputType.TYPE_CLASS_TEXT else InputType.TYPE_CLASS_NUMBER
            setHint(hintRes)
        }
        fun ratioSpinner() = Spinner(ctx).apply {
            adapter = ArrayAdapter(
                ctx, android.R.layout.simple_spinner_dropdown_item,
                listOf(
                    getString(R.string.poke_calc_ratio_1_1),
                    getString(R.string.poke_calc_ratio_1_3),
                    getString(R.string.poke_calc_ratio_3_1),
                    getString(R.string.poke_calc_ratio_1_7),
                    getString(R.string.poke_calc_ratio_7_1),
                    getString(R.string.poke_calc_ratio_all_male),
                    getString(R.string.poke_calc_ratio_all_female),
                    getString(R.string.poke_calc_ratio_genderless),
                ),
            )
        }
        fun selectedRatio(sp: Spinner): GenderRatio =
            GenderRatio.values()[sp.selectedItemPosition.coerceIn(0, GenderRatio.values().size - 1)]

        fun genderText(g: PokeGender): String = getString(
            when (g) {
                PokeGender.MALE -> R.string.poke_calc_male
                PokeGender.FEMALE -> R.string.poke_calc_female
                PokeGender.GENDERLESS -> R.string.poke_calc_genderless
            },
        )

        // ---- 世代切替 ----
        val genGroup = RadioGroup(ctx).apply { orientation = RadioGroup.HORIZONTAL }
        val gen3Button = RadioButton(ctx).apply { setText(R.string.poke_calc_gen3) }
        val gen2Button = RadioButton(ctx).apply { setText(R.string.poke_calc_gen2) }
        genGroup.addView(gen3Button)
        genGroup.addView(gen2Button)

        // ---- (a) PID 計算（第3世代） ----
        val pidSection = LinearLayout(ctx).apply { orientation = LinearLayout.VERTICAL }
        val pidInput = numberInput(R.string.poke_calc_pid_hint, hex = true)
        val tidInput = numberInput(R.string.poke_calc_tid_hint)
        val sidInput = numberInput(R.string.poke_calc_sid_hint)
        val pidRatio = ratioSpinner()
        val pidResult = TextView(ctx).apply { setPadding(0, dp(4), 0, dp(8)) }
        val pidButton = Button(ctx).apply {
            setText(R.string.poke_calc_calculate)
            setOnClickListener {
                val pid = PokeCalcLogic.parsePid(pidInput.text.toString())
                if (pid == null) { pidInput.error = getString(R.string.poke_calc_invalid_pid); return@setOnClickListener }
                val tid = PokeCalcLogic.parseBounded(tidInput.text.toString(), 0, 65535)
                if (tid == null) { tidInput.error = getString(R.string.poke_calc_invalid_id); return@setOnClickListener }
                val sid = PokeCalcLogic.parseBounded(sidInput.text.toString(), 0, 65535)
                if (sid == null) { sidInput.error = getString(R.string.poke_calc_invalid_id); return@setOnClickListener }
                val r = PokeCalcLogic.calcPid(pid, tid, sid, selectedRatio(pidRatio))
                val shiny = when (r.shinyKind) {
                    Gen3Formulas.ShinyKind.SQUARE -> getString(R.string.poke_calc_shiny_square)
                    Gen3Formulas.ShinyKind.STAR -> getString(R.string.poke_calc_shiny_star)
                    Gen3Formulas.ShinyKind.NONE -> getString(R.string.poke_calc_not_shiny)
                }
                pidResult.text = listOf(
                    getString(R.string.poke_calc_result_shiny, shiny, r.shinyValue),
                    getString(R.string.poke_calc_result_nature, PokeData.natureName(r.nature, japanese())),
                    getString(R.string.poke_calc_result_gender, genderText(r.gender)),
                    getString(R.string.poke_calc_result_ability, r.abilitySlot + 1),
                ).joinToString("\n")
            }
        }
        pidSection.addView(label(R.string.poke_calc_section_pid))
        pidSection.addView(label(R.string.poke_calc_pid))
        pidSection.addView(pidInput)
        pidSection.addView(label(R.string.poke_calc_tid))
        pidSection.addView(tidInput)
        pidSection.addView(label(R.string.poke_calc_sid))
        pidSection.addView(sidInput)
        pidSection.addView(label(R.string.poke_calc_ratio))
        pidSection.addView(pidRatio)
        pidSection.addView(pidButton)
        pidSection.addView(pidResult)

        // ---- (b) めざめるパワー（第3世代 IV） ----
        val hp3Section = LinearLayout(ctx).apply { orientation = LinearLayout.VERTICAL }
        val ivInputs = (0 until 6).map { numberInput(R.string.poke_calc_iv_hint) }
        val ivLabels = listOf(
            R.string.poke_calc_stat_hp, R.string.poke_calc_stat_atk, R.string.poke_calc_stat_def,
            R.string.poke_calc_stat_spe, R.string.poke_calc_stat_spa, R.string.poke_calc_stat_spd,
        )
        val hp3Result = TextView(ctx).apply { setPadding(0, dp(4), 0, dp(8)) }
        val hp3Button = Button(ctx).apply {
            setText(R.string.poke_calc_calculate)
            setOnClickListener {
                val values = ArrayList<Int>()
                for (input in ivInputs) {
                    val v = PokeCalcLogic.parseBounded(input.text.toString(), 0, 31)
                    if (v == null) { input.error = getString(R.string.poke_calc_invalid_iv); return@setOnClickListener }
                    values.add(v)
                }
                val hp = PokeCalcLogic.hiddenPowerGen3(IvSet.ofList(values))
                hp3Result.text = getString(
                    R.string.poke_calc_result_hp,
                    if (japanese()) hp.typeNameJp else hp.typeNameEn, hp.power,
                )
            }
        }
        hp3Section.addView(label(R.string.poke_calc_section_hp3))
        for (i in 0 until 6) {
            hp3Section.addView(label(ivLabels[i]))
            hp3Section.addView(ivInputs[i])
        }
        hp3Section.addView(hp3Button)
        hp3Section.addView(hp3Result)

        // ---- (b)+(c) 第2世代 DV ----
        val gen2Section = LinearLayout(ctx).apply { orientation = LinearLayout.VERTICAL }
        val dvInputs = (0 until 4).map { numberInput(R.string.poke_calc_dv_hint) }
        val dvLabels = listOf(
            R.string.poke_calc_stat_atk, R.string.poke_calc_stat_def,
            R.string.poke_calc_stat_spe, R.string.poke_calc_stat_spc,
        )
        val dvRatio = ratioSpinner()
        val dvResult = TextView(ctx).apply { setPadding(0, dp(4), 0, dp(8)) }
        val dvButton = Button(ctx).apply {
            setText(R.string.poke_calc_calculate)
            setOnClickListener {
                val values = ArrayList<Int>()
                for (input in dvInputs) {
                    val v = PokeCalcLogic.parseBounded(input.text.toString(), 0, 15)
                    if (v == null) { input.error = getString(R.string.poke_calc_invalid_dv); return@setOnClickListener }
                    values.add(v)
                }
                val r = PokeCalcLogic.calcGen2(
                    DvSet(atk = values[0], def = values[1], spe = values[2], spc = values[3]),
                    selectedRatio(dvRatio),
                )
                dvResult.text = listOf(
                    getString(
                        R.string.poke_calc_result_hp,
                        if (japanese()) r.hiddenPower.typeNameJp else r.hiddenPower.typeNameEn,
                        r.hiddenPower.power,
                    ),
                    getString(R.string.poke_calc_result_hp_dv, r.hpDv),
                    getString(
                        R.string.poke_calc_result_shiny_simple,
                        getString(if (r.shiny) R.string.poke_calc_yes else R.string.poke_calc_no),
                    ),
                    getString(R.string.poke_calc_result_gender, genderText(r.gender)),
                    getString(R.string.poke_calc_result_unown, r.unownLetter.toString()),
                ).joinToString("\n")
            }
        }
        gen2Section.addView(label(R.string.poke_calc_section_gen2))
        for (i in 0 until 4) {
            gen2Section.addView(label(dvLabels[i]))
            gen2Section.addView(dvInputs[i])
        }
        gen2Section.addView(label(R.string.poke_calc_ratio))
        gen2Section.addView(dvRatio)
        gen2Section.addView(dvButton)
        gen2Section.addView(dvResult)

        fun refreshSections() {
            pidSection.visibility = if (gen3) View.VISIBLE else View.GONE
            hp3Section.visibility = if (gen3) View.VISIBLE else View.GONE
            gen2Section.visibility = if (gen3) View.GONE else View.VISIBLE
        }
        if (gen3) gen3Button.isChecked = true else gen2Button.isChecked = true
        genGroup.setOnCheckedChangeListener { _, checkedId ->
            gen3 = checkedId == gen3Button.id
            refreshSections()
        }
        refreshSections()

        root.addView(genGroup)
        root.addView(pidSection)
        root.addView(hp3Section)
        root.addView(gen2Section)

        val container = findViewById<ViewGroup>(R.id.container)
        container.addView(
            ScrollView(ctx).apply { addView(root) },
            ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT),
        )
    }

    companion object {
        private const val EXTRA_GEN3 = "gen3"

        /** 手計算機を開く。[gen3] が true なら第3世代、false なら第2世代の計算を最初に表示する。 */
        fun start(context: Context, gen3: Boolean) {
            context.startActivity(
                Intent(context, PokeCalcActivity::class.java).putExtra(EXTRA_GEN3, gen3),
            )
        }
    }
}
