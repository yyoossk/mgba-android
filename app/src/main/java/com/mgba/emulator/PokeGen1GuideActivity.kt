package com.mgba.emulator

import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.view.KeyEvent
import android.view.ViewGroup
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import androidx.appcompat.app.AppCompatActivity

/**
 * 第 1 世代セットアップガイド（FEATURE 5）。読み取り専用の表示のみ。
 *
 * 動いているゲームを [PokeGen1Detect] で同定し、その版のガイドレベル
 * （[Gen1Detection.Identified.guide]）に応じた内容だけを出す：
 * - FULL（JP 赤緑青／JP ピカチュウ／EN Red-Blue／EN Yellow／PAL）: 完全な手順。
 *   JP ピカチュウは文書化された 2 ルート（NSC／SRAM）を両方出す。
 *   PAL は Safari Escape ルート（2026-12-14 にガイド全文を確認し FULL 化）。
 *   言語別の表に従う旨の注記を先頭に置く。
 * - NONE: ガイド無しの表示のみ（ハブからはリンクされない前提）。
 *
 * 手順の内容は調査文書 gen1-routes.md で検証された記述の転記のみで、
 * 調査が「文書化されていない」と明記した部分（拡張パックから 8F/ws m 自体を
 * 取り出す手順など）は、その旨をそのまま書く。
 *
 * 入口は [start] のみ。ゲーム中メニューへの組み込みは「ポケモン」ハブ側が行う。
 */
class PokeGen1GuideActivity : AppCompatActivity() {

    override fun dispatchKeyEvent(event: KeyEvent): Boolean = super.dispatchKeyEvent(MenuKeys.translated(this, event))

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        OledBlack.apply(this)
        setContentView(R.layout.activity_settings)
        val toolbar = findViewById<com.google.android.material.appbar.MaterialToolbar>(R.id.toolbar)
        setSupportActionBar(toolbar)
        supportActionBar?.setDisplayHomeAsUpEnabled(true)
        toolbar.setNavigationOnClickListener { finish() }
        title = getString(R.string.poke_gen1guide_title)

        val ctx = this
        val d = resources.displayMetrics.density
        val pad = (16 * d).toInt()
        fun dp(v: Int) = (v * d).toInt()
        val root = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(pad, pad / 2, pad, pad)
        }
        val container = findViewById<ViewGroup>(R.id.container)
        container.addView(
            ScrollView(ctx).apply { addView(root) },
            ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)
        )

        val det = Gen1Live.detectRunning()
        val routes = PokeGen1GuideLogic.routesFor(det)
        if (routes.isEmpty()) {
            root.addView(TextView(ctx).apply { setText(R.string.poke_gen1guide_none) })
            return
        }
        if (Gen1GuideRoute.PAL_BOOTSTRAP in routes) {
            root.addView(TextView(ctx).apply {
                setText(R.string.poke_gen1guide_pal_note)
                setPadding(0, 0, 0, dp(8))
            })
        }
        for (route in routes) {
            root.addView(TextView(ctx).apply {
                setText(routeTitleRes(route))
                textSize = 17f
                setPadding(0, dp(12), 0, dp(4))
            })
            val steps = resources.getStringArray(routeStepsRes(route))
            steps.forEachIndexed { i, step ->
                root.addView(TextView(ctx).apply {
                    text = getString(R.string.poke_gen1guide_step, i + 1, step)
                    setPadding(dp(8), dp(2), 0, dp(2))
                })
            }
        }
    }

    private fun routeTitleRes(route: Gen1GuideRoute): Int = when (route) {
        Gen1GuideRoute.JP_RGB -> R.string.poke_gen1guide_jp_rgb_title
        Gen1GuideRoute.JP_YELLOW_NSC -> R.string.poke_gen1guide_jp_yellow_nsc_title
        Gen1GuideRoute.JP_YELLOW_SRAM -> R.string.poke_gen1guide_jp_yellow_sram_title
        Gen1GuideRoute.EN_RB -> R.string.poke_gen1guide_en_rb_title
        Gen1GuideRoute.EN_YELLOW -> R.string.poke_gen1guide_en_yellow_title
        Gen1GuideRoute.PAL_BOOTSTRAP -> R.string.poke_gen1guide_pal_title
    }

    private fun routeStepsRes(route: Gen1GuideRoute): Int = when (route) {
        Gen1GuideRoute.JP_RGB -> R.array.poke_gen1guide_jp_rgb_steps
        Gen1GuideRoute.JP_YELLOW_NSC -> R.array.poke_gen1guide_jp_yellow_nsc_steps
        Gen1GuideRoute.JP_YELLOW_SRAM -> R.array.poke_gen1guide_jp_yellow_sram_steps
        Gen1GuideRoute.EN_RB -> R.array.poke_gen1guide_en_rb_steps
        Gen1GuideRoute.EN_YELLOW -> R.array.poke_gen1guide_en_yellow_steps
        Gen1GuideRoute.PAL_BOOTSTRAP -> R.array.poke_gen1guide_pal_steps
    }

    companion object {
        /** ガイド画面を開く（「ポケモン」ハブからの入口） */
        fun start(context: Context) {
            context.startActivity(Intent(context, PokeGen1GuideActivity::class.java))
        }
    }
}
