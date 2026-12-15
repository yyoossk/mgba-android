package com.mgba.emulator

import android.app.Activity
import android.util.DisplayMetrics
import kotlin.math.max
import kotlin.math.min

/**
 * 1:1 の小さい正方形パネル（ANBERNIC RG Rotate 級）向けの表示調整の判定と倍率。
 *
 * 対象は実機の仕様から決めた次の 2 条件を両方満たす画面だけ。
 * 1. 辺の比が 1:1 のすぐ近く（長い辺／短い辺 ≤ 1.1）。パネル自体が正方形なので
 *    向きは問わない。次の定番の比は 5:4（1.25）と 4:3（1.333）で、どちらも外。
 * 2. 窓の短い辺が 300dp 以上 500dp 以下。RG Rotate は 720×720・約 291ppi で、
 *    密度は約 1.8（端末の申告では 1.75 や 2.0 の段になる）→ 窓は約 360〜411dp。
 *    中央は 720px ÷ (291/160) ≒ 396dp。500dp を超える窓（大きな 1:1 の窓や
 *    低密度の大きなパネル）と、300dp 未満の窓（小さな別画面など）はこの級ではない。
 * 同じ級の端末（RG Cube / RG CubeXX、Powkiddy RGB30。いずれも 720×720）は、
 * 申告密度が 1.5〜2.0 の範囲なら窓が 360〜480dp になり、この条件に入る。
 * 4:3 の KONKR Pocket Advance（960×720）も、スマホも入らない。
 *
 * この判定を通らない画面では、呼び出し側は全て従来どおりの値を使う
 * （倍率 1.0・従来の寸法）。他の端末の表示を変えないための門番で、
 * 正方形向けの値は全てこの門を通った側にだけ置く。
 *
 * 正方形の画面では、横長前提の並び（カートリッジ・ボックスが幅の 6 割超）だと
 * 1 つしか見えず、札も画面に対して小さくなる。調整は帯・タブ・歯車・
 * バッテリーといった「メニュー」の部品にだけ掛ける（ゲーム画面や
 * 2 画面パネルには掛けない）。一覧の行は拡大しない（以前は 1.3 倍していたが、
 * 大きすぎるとの指摘で 2026-12-15 に廃止）。代わりに、正方形では一覧の
 * 見える範囲に [LIST_FIT_ROWS] 本の行が必ず収まるよう、標準より大きい場合は
 * 行を比率そのままに縮める（MainActivity の squareRowScale）。
 *
 * 上の帯（帯の高さ・タブ・歯車）は、シンプル／ボックス側もカートリッジ側と
 * 全く同じ見た目にするため、倍率ではなく棚（Godot）と同じ「単位」で大きさを
 * 決める。単位からピクセルへの換算は棚の配置（BatteryIndicator.gearSideLayout）
 * と同じ式（u = min(幅/960, 高さ/600)）で、720×720 の窓では u = 0.75 になり、
 * 帯 89.6 単位 = 67px・タブ文字 24 単位 = 18px・歯車の円 44.8 単位 = 34px と、
 * 棚側の実レンダーとピクセルで一致する。タブが帯に収まらないときは文字を
 * 縮めず、並びを横スクロールにする（MainActivity 側）。
 * バッテリーだけは、タブの文字との比率で大きさを決める（[batteryUiScale]）。
 * 従来は部品自体の倍率（TOP_SCALE = 1.6）をそのまま掛けていたため、正方形の
 * 窓では文字（18px）に対して大きすぎた（2026-12-15 のユーザー指摘）。
 * 棚側（CartMenuActivity）は別の作業で扱うため、ここでは触らない。
 */
object SquareUi {
    /** 正方形とみなす辺の比の上限（長い辺／短い辺）。1:1 = 1.00 が入り、5:4 = 1.25 は入らない */
    const val MAX_ASPECT = 1.1f

    /** 対象とする窓の短い辺の下限（dp）。720px を密度 2.4 で割った値 */
    const val MIN_SHORT_DP = 300f

    /** 対象とする窓の短い辺の上限（dp）。720px を密度 1.44 で割った値 */
    const val MAX_SHORT_DP = 500f

    /** 正方形に近い画面の一覧で、帯の下に必ず全て見えるようにする行数 */
    const val LIST_FIT_ROWS = 5

    /** 棚側の帯・歯車などを単位へ換算するときの倍率（56 単位 × 1.6 = 89.6 単位） */
    const val TOP_SCALE = 1.6f

    /**
     * 正方形に近い画面での、シンプル／ボックスのツールバーのバッテリー部品の倍率。
     *
     * 基準は通常の画面（16:9・倍率 1）で実測した比率：タブの文字 15sp に対して
     * BatteryView の実測の高さは 24.5dp（密度 2.0 で文字 30px・バッテリー 49px。
     * 中身は % の字の高さ約 14.5dp が電池の胴 13dp より大きく、上下の余白 10dp を
     * 足した値）。比率は 24.5 / 15。
     * 正方形ではタブの文字が 24 単位 × u ピクセルになるので、バッテリーの目標の
     * 高さは (24.5 / 15) × 24 × u = 39.2 × u ピクセル（密度によらない）。
     * BatteryView の高さは 24.5 × 密度 × 倍率 なので、倍率 = 39.2 × u /
     * (24.5 × 密度) = TOP_SCALE × u / 密度。
     * 720×720・密度 2.0 では u = 0.75 で倍率 0.6、高さは約 29px になり、
     * 文字 18px との比率が通常の画面と一致する。
     */
    fun batteryUiScale(wPx: Int, hPx: Int, density: Float): Float =
        if (density <= 0f) 1f else TOP_SCALE * unitPx(wPx, hPx) / density

    /** 上の帯の高さ（単位。棚側 shelf.gd の正方形時の帯と同じ 89.6） */
    const val BAND_UNITS = 89.6f

    /** タブの文字の大きさ（単位。棚側 menu_tabs.gd の正方形時の 24 と同じ） */
    const val TAB_FONT_UNITS = 24f

    /** タブの左右の余白（単位。棚側の正方形時の 16 と同じ） */
    const val TAB_PAD_UNITS = 16f

    /** 歯車の円の直径（単位。棚側 menu_settings_button.gd の正方形時の 44.8 と同じ） */
    const val GEAR_CIRCLE_UNITS = 44.8f

    /**
     * 単位→ピクセルの換算率（棚の配置 BatteryIndicator.gearSideLayout と同じ式）。
     * 画面のピクセル数から決まるので、密度が違っても同じ窓ピクセル数なら
     * 棚側と同じピクセル大きさになる。
     */
    fun unitPx(wPx: Int, hPx: Int): Float = max(min(wPx / 960f, hPx / 600f), 0.1f)

    /** ピクセル数と密度から判定する（辺の比はピクセルでも dp でも同じ） */
    fun matches(wPx: Int, hPx: Int, density: Float): Boolean {
        if (wPx <= 0 || hPx <= 0 || density <= 0f) return false
        if (max(wPx, hPx).toFloat() / min(wPx, hPx).toFloat() > MAX_ASPECT) return false
        val shortDp = min(wPx, hPx) / density
        return shortDp in MIN_SHORT_DP..MAX_SHORT_DP
    }

    fun isNearSquare(dm: DisplayMetrics): Boolean =
        matches(dm.widthPixels, dm.heightPixels, dm.density)

    /** 画面の大きさから判定する（このアプリは全画面表示なので、窓の大きさ＝画面の大きさ） */
    fun isNearSquare(activity: Activity): Boolean = isNearSquare(activity.resources.displayMetrics)
}
