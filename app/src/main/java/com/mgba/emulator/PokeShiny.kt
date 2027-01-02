package com.mgba.emulator

import android.app.Activity
import android.view.View
import java.util.WeakHashMap

/**
 * ポケモン第3世代の「次の色違いまで」の重ね表示。
 *
 *   ゲームごとの設定に置いた1項目（キー `pokeShinyOverlay`、既定オフ）を開き、
 *   その中で表示のオン・オフと「狙う対象」（キー `pokeShinyTarget`）を切り替える。
 *   オンで、動いている ROM が対応する第3世代ポケモン（ルビー／サファイア／
 *   エメラルド／ファイアレッド／リーフグリーンの日・米版だけ）のときだけ、
 *   EmulatorActivity が [PokeSeedView] をゲーム画面の右上（シード表示の下）に重ね、
 *   約 150ms ごとにメモリから今のシードと表ID・裏IDを読み直し、
 *   「次の色違いまで あと○フレーム（約○秒）」を出す。
 *   対応表に無い版（欧州言語版など）では View 自体を作らない。
 *   ゲーム中のメニューやダイアログが開いている間は隠す
 *   （シード表示と対の呼び出し：[PokeShinyOverlay.menuShown] 等）。
 *
 *   計算の考え方：
 *     乱数は第3世代共通の LCRNG（[LcRng]）。色違いかどうかは性格値（PID）と
 *     表ID・裏IDだけで決まる（[Gen3Formulas.shinyValue] が 8 未満）。
 *     固定シンボル・もらうポケモン（メソッド1）とタマゴは、PID が通常の
 *     2回の呼び出しで決まるため、色違いになる進数の集合は同じ PID ペア列で決まる。
 *     野生はメソッド H の手順（スロット・レベル・性格の抽選と PID の再抽選）を
 *     [Gen3WildGenerator] でそのまま再現して走査する（H-1 で代表させる。
 *     最終 PID は H-1／H-2／H-4 で同一のため）。
 *     表示はアンカー方式：読み取った時点のシードをアンカーにして色違いまでの
 *     進数を1回だけ裏で走査し、以後は [LcRng.countAdvances] で経過ぶんを差し引く。
 *     アンカーを過ぎた・ID が変わった・対象が変わったときは張り直す。
 *     走査の上限までに見つからないときは数を出さない（誤った数は出さない）。
 *
 *   セーブブロック2の置き場所の出典：
 *     表ID・裏IDはセーブブロック2の +0xA（playerTrainerId[4]。下位16ビットが表ID、
 *     上位16ビットが裏ID。pret の逆コンパイル成果物の構造定義による）。
 *     各版のアドレスは、このアプリのコンパニオンデータ（mgba-companions の
 *     daisy/gen3）の saveBlock2Ptr と公開資料（Ironmon トラッカーのメモリ表）から
 *     数値だけを取り、エメラルド日本版は実機相当のメモリ実物で照合した
 *     （手持ち先頭の OT ID と一致。詳細は PokeShinyTable の注記）。
 */

/** 狙う対象（設定値の文字列と対応） */
enum class PokeShinyTarget(val prefValue: String) {
    STATIONARY("stationary"),
    WILD("wild"),
    EGG("egg");

    companion object {
        fun fromPref(value: String?): PokeShinyTarget =
            values().firstOrNull { it.prefValue == value } ?: STATIONARY
    }
}

/** 対応表（Android 非依存の純粋データ） */
object PokeShinyTable {
    /**
     * 対応する 1 版ぶん。
     * @param gameCode ヘッダー 0xAC のゲームコード（4 文字目が言語：J=日本、E=米国）
     * @param saveBlock2Address セーブブロック2の置き場所。
     *   [saveBlock2IsPointer] が true の版では「セーブブロック2へのポインタ変数」の
     *   アドレス（読み取った値をたどる）、false の版ではセーブブロック2そのものの
     *   アドレス（静的に置かれる）。
     */
    data class Entry(
        val gameCode: String,
        val title: String,
        val region: String,
        val saveBlock2Address: Long,
        val saveBlock2IsPointer: Boolean
    )

    val ENTRIES: List<Entry> = listOf(
        // ルビー／サファイア：セーブブロック2は静的に置かれる（ポインタをたどらない）。
        // 米国版はコンパニオンデータの saveBlock2Ptr と公開資料（Ironmon のメモリ表）が
        // 一致する値。日本版は米国版と配置が異なり、実物 ROM（ルビー／サファイア ×
        // リビジョン 0・1 の全4本）で実測した値 0x02024C04（タイトル・リビジョン不問で
        // 同一。+0xA の ID がセーブデータ側のトレーナー情報と一致することを確認済み。
        // 旧値 0x02024EA4 は日本版では全て 0 の領域だった）。
        Entry("AXVJ", "Ruby", "JP", 0x02024C04L, false),
        Entry("AXVE", "Ruby", "US", 0x02024EA4L, false),
        Entry("AXPJ", "Sapphire", "JP", 0x02024C04L, false),
        Entry("AXPE", "Sapphire", "US", 0x02024EA4L, false),
        // エメラルド：ポインタ変数をたどる。日本版は実物で照合済み
        // （ポインタ変数 0x03005AF0 → セーブブロック2 +0xA の ID が、
        //   手持ち先頭の OT ID と一致した）。
        Entry("BPEJ", "Emerald", "JP", 0x03005AF0L, true),
        Entry("BPEE", "Emerald", "US", 0x03005D90L, true),
        // ファイアレッド／リーフグリーン：ポインタ変数をたどる。
        // 日本版のアドレスはリビジョン 0 の値で、実際に使うアドレスは必ず
        // [entryFor]（リビジョン対応）で決めること（下記の導出注記を参照）。
        Entry("BPRJ", "FireRed", "JP", 0x0300504CL, true),
        Entry("BPRE", "FireRed", "US", 0x0300500CL, true),
        Entry("BPGJ", "LeafGreen", "JP", 0x0300504CL, true),
        Entry("BPGE", "LeafGreen", "US", 0x0300500CL, true)
    )

    private val byCode: Map<String, Entry> = ENTRIES.associateBy { it.gameCode }

    /**
     * ファイアレッド／リーフグリーン日本版（BPRJ／BPGJ）のセーブブロック2
     * ポインタ変数のアドレス：
     *   リビジョン 0 → 0x0300504C、リビジョン 1 → 0x03004FAC。
     * 当初は、実測済みのシードアドレス（リビジョン 0 → 0x03005040、
     * リビジョン 1 → 0x03004FA0。PokeSeedTable の実測注記）との配置関係
     * （セーブブロック2ポインタ = シード + 0xC）からの導出値だったが、
     * 実物 ROM 全4本（ファイアレッド／リーフグリーン × リビジョン 0・1）で
     * 実測し、導出値どおりであることを確認済み：各ポインタ変数をたどった先の
     * セーブブロック2 +0xA の表ID・裏IDが、そのセーブデータ側のトレーナー
     * 情報（セクション ID 0）と全4本で一致した。タイトル間でアドレスは共通。
     */
    val FRLG_JP_CODES: Set<String> = PokeSeedTable.FRLG_JP_CODES
    const val FRLG_JP_SB2_REV0: Long = 0x0300504CL
    const val FRLG_JP_SB2_REV1: Long = 0x03004FACL

    /**
     * ゲームコードから対応表を引く。表に無いコード（欧州言語版・ほかのソフト）は null。
     * ほかの版のアドレスへフォールバックすることは絶対にしない。
     * 注意：BPRJ／BPGJ の Entry.saveBlock2Address はリビジョン 0 の値であり、
     * アドレスとして使うときは必ず [entryFor]（リビジョン対応）を通すこと。
     */
    fun forGameCode(gameCode: String): Entry? = byCode[gameCode.trim().uppercase()]

    /**
     * ゲームコード＋ROM リビジョン → 対応表（リビジョン対応の正規 API）。
     * BPRJ／BPGJ はリビジョンでアドレスを差し替え、それ以外（null を含む）は
     * 積極同定できないので null（表示を出さない）。それ以外のコードでは
     * リビジョンは無視され、従来の対応表がそのまま適用される。
     * 対応しないコードは null（フォールバックなし）。
     */
    fun entryFor(gameCode: String, revision: Int?): Entry? {
        val code = gameCode.trim().uppercase()
        if (code in FRLG_JP_CODES) {
            val base = forGameCode(code) ?: return null
            return when (revision) {
                0 -> base.copy(saveBlock2Address = FRLG_JP_SB2_REV0)
                1 -> base.copy(saveBlock2Address = FRLG_JP_SB2_REV1)
                else -> null
            }
        }
        return forGameCode(code)
    }
}

/** 次の色違いまでの計算（Android 非依存の純粋計算） */
object PokeShinyCalc {
    /** 固定シンボル・タマゴの走査上限（PokeFrameSearch の上限に倣う） */
    const val MAX_ADVANCE_PLAIN: Long = 10_000_000L

    /** 野生の走査上限（1進数あたりの再抽選ぶん重いため、固定系より小さく取る） */
    const val MAX_ADVANCE_WILD: Long = 2_000_000L

    /** GBA のフレームレート（約59.7275Hz）。秒数の目安の換算に使う */
    const val FRAMES_PER_SECOND: Double = 59.7275

    fun maxAdvanceFor(target: PokeShinyTarget): Long = when (target) {
        PokeShinyTarget.WILD -> MAX_ADVANCE_WILD
        else -> MAX_ADVANCE_PLAIN
    }

    /**
     * [seed] の状態から数えて、進数 [advance] の生成が色違いになるか。
     * 固定シンボル・もらうポケモンとタマゴはメソッド1の PID で判定する
     * （タマゴの PID も通常の2回呼び出しで決まるため、色違いの集合は同一）。
     * 野生はメソッド H-1 の最終 PID で判定する。
     */
    fun isShinyAt(seed: Int, advance: Long, tid: Int, sid: Int, target: PokeShinyTarget): Boolean =
        when (target) {
            PokeShinyTarget.WILD ->
                Gen3WildGenerator.generateWild(seed, advance.toInt(), Gen3Method.H_1).spread.isShiny(tid, sid)
            else ->
                Gen3Generator.generate(seed, advance.toInt(), Gen3Method.METHOD_1).isShiny(tid, sid)
        }

    /**
     * [seed] の状態から、この先に色違いが出るまでの進数を返す。
     * 進数 0 は「今の状態から生成すると色違い」の意味。
     * [maxAdvance] まで探して見つからなければ null（誤った数は出さない）。
     * 1進数ずつ生成器で確かめる素直な走査で、重いので裏のスレッドで呼ぶこと。
     * [shouldStop] が true を返したら直ちに走査を打ち切って null を返す
     * （アンカー張り直し等で古くなった走査を残留・多重化させないため。
     *   打ち切り時の null は「見つからなかった」と区別できないが、呼び出し側は
     *   世代不一致で結果を取り込まないため、誤った数は表示されない）。
     */
    fun nextShinyAdvance(seed: Int, tid: Int, sid: Int, target: PokeShinyTarget,
                         maxAdvance: Long = maxAdvanceFor(target),
                         shouldStop: () -> Boolean = { false }): Long? {
        var a = 0L
        while (a <= maxAdvance) {
            if (shouldStop()) return null
            if (isShinyAt(seed, a, tid, sid, target)) return a
            a++
        }
        return null
    }

    /** フレーム数の目安を秒数にする（約表示用） */
    fun secondsFor(frames: Long): Long = (frames / FRAMES_PER_SECOND).toLong()
}

/**
 * 色違いまでの表示の出し入れの管理（シード表示と同じ形）。
 * メニューが開いている間と、メニューの外で開くダイアログの表示中は隠す。
 * 登録されていない画面では全て何も起きない。
 */
object PokeShinyOverlay {
    private class Holder(val view: PokeSeedView) {
        var menuOpen = false
        var external = 0

        fun refreshVisibility() {
            view.visibility = if (!menuOpen && external == 0) View.VISIBLE else View.GONE
        }
    }

    private val holders = WeakHashMap<Activity, Holder>()

    fun register(activity: Activity, view: PokeSeedView) {
        holders[activity] = Holder(view)
        (activity as? androidx.lifecycle.LifecycleOwner)?.lifecycle?.addObserver(
            androidx.lifecycle.LifecycleEventObserver { _, event ->
                if (event == androidx.lifecycle.Lifecycle.Event.ON_DESTROY) holders.remove(activity)
            }
        )
    }

    fun unregister(activity: Activity) {
        holders.remove(activity)
    }

    /** ゲーム中のメニューが開いたときに呼ぶ（隠す） */
    fun menuShown(activity: Activity) {
        holders[activity]?.let { it.menuOpen = true; it.refreshVisibility() }
    }

    /** ゲーム中のメニューが閉じたときに呼ぶ（出す） */
    fun menuHidden(activity: Activity) {
        holders[activity]?.let { it.menuOpen = false; it.refreshVisibility() }
    }

    /** メニューの外で開くダイアログの表示開始（隠す） */
    fun externalShown(activity: Activity) {
        holders[activity]?.let { it.external++; it.refreshVisibility() }
    }

    /** [externalShown] と対の終了 */
    fun externalHidden(activity: Activity) {
        holders[activity]?.let { if (it.external > 0) it.external--; it.refreshVisibility() }
    }
}
