package com.mgba.emulator

import android.content.SharedPreferences
import android.view.InputDevice
import android.view.KeyEvent

/**
 * 機種に合わせた初期割り当て（コントローラーごとの割り当てへの「種入れ」）。
 *
 * Android が Bluetooth で届ける番号は、主要な無線コントローラーではどれも「場所の並び」でそろっている
 * （下＝BUTTON_A、右＝BUTTON_B、左＝BUTTON_X、上＝BUTTON_Y。AOSP の機器別キーレイアウトと
 * カーネルのドライバ（hid-sony / hid-playstation / hid-nintendo / xbox 系）がそう届ける）。
 * このアプリの最初の割り当て（KeyMap の defaults）も場所の並びなので、
 * DUALSHOCK 4・DualSense・Switch の Pro コントローラー・Xbox（Bluetooth 搭載モデル）は、
 * 何も入れなくても最初から合っている。自動設定（PadAutoconfig）にも、この機種ぶんの置き換えは無い。
 *
 * 合わないのは Joy-Con の片方だけ。片方持ちは「横持ち」が前提の形だが、Android は縦持ちの向きのまま届ける：
 *   ・ボタンは横持ちに合わせて 90° 回した割り当てにできる（キーとして届くので、割り当ての表で直せる）
 *   ・スティックは MotionEvent の軸で届き、ゲーム中の軸の処理（EmulatorActivity.dispatchGenericMotionEvent）は
 *     割り当ての表を見ないので、この仕組みでは回せない（スティックは縦持ちの向きのまま。十字ボタン側で遊ぶ想定）
 *
 * 入れた初期割り当ては、ふつうのコントローラーごとの割り当て（kp_…）として保存先に入るだけ。
 * そのあと設定画面で変えたり消したりすれば、二度と自動では入らない（KeyMap.seedHandled の記録で守る）。
 *
 * 機種の見分けは「製造元の番号＋製品の番号」の完全一致だけ。名前だけでの一致はしない
 * （PadAutoconfig の名前だけの予備と違い、名前が同じ別物・無名の互換品を拾わないため。
 * 番号まで本物と同じ互換品は見分けようがないが、その場合は本物と同じ割り当てになるだけで害は無い）。
 */
object PadSeed {
    enum class Family { DUALSHOCK4, DUALSENSE, SWITCH_PRO, JOYCON_L, JOYCON_R, XBOX_BT }

    /**
     * 機種の見分け（製造元＋製品の番号の完全一致のみ。name は見分けに使わない＝記録・テスト用の引数）。
     * 番号は AOSP のキーレイアウトの対象になっているもの：
     *   SONY 0x054C：DUALSHOCK 4（0x05C4 初期型・0x09CC 後期型）、DualSense（0x0CE6・0x0DF2 Edge）
     *   任天堂 0x057E：Pro コントローラー（0x2009）、Joy-Con (L)（0x2006）・(R)（0x2007）
     *   Microsoft 0x045E：Xbox One S 以降の Bluetooth 搭載（0x02FD）、Series X|S（0x0B13）、Elite Series 2（0x0B0B）
     */
    fun familyOf(vendorId: Int, productId: Int, name: String): Family? = when (vendorId to productId) {
        0x054C to 0x05C4, 0x054C to 0x09CC -> Family.DUALSHOCK4
        0x054C to 0x0CE6, 0x054C to 0x0DF2 -> Family.DUALSENSE
        0x057E to 0x2009 -> Family.SWITCH_PRO
        0x057E to 0x2006 -> Family.JOYCON_L
        0x057E to 0x2007 -> Family.JOYCON_R
        0x045E to 0x02FD, 0x045E to 0x0B13, 0x045E to 0x0B0B -> Family.XBOX_BT
        else -> null
    }

    /**
     * その機種に入れる初期割り当て（書いた操作だけが対象で、ほかは共通→最初の割り当てへ落ちる）。
     * 入れる必要が無い機種は null。
     *
     * Joy-Con (R) を横持ち（レールが上、ボタンが右手側）にすると、縦持ちの上が右・右が下・下が左・左が上になる。
     * 届く番号は縦持ちの場所の並び（上＝BUTTON_Y、右＝BUTTON_B、下＝BUTTON_A、左＝BUTTON_X）なので、
     * 横持ちの場所（右＝ゲームの A、下＝ゲームの B、左＝A の連射、上＝B の連射）に直すと：
     *   A ← BUTTON_Y（横持ちで右）、B ← BUTTON_B（横持ちで下）、A の連射 ← BUTTON_A（横持ちで左）、B の連射 ← BUTTON_X（横持ちで上）
     * Joy-Con (L) を横持ち（レールが上、十字ボタンが右手側）にすると、縦持ちの上が左・左が下・下が右・右が上になるので、
     *   上 ← DPAD_RIGHT、下 ← DPAD_LEFT、右 ← DPAD_DOWN、左 ← DPAD_UP
     * （(L) には A・B ボタンが無い。Plus は (R) だけ、Minus は SELECT として最初の割り当てのままで届く）
     */
    fun seedCodes(family: Family): Map<KeyMap.Action, List<Int>>? = when (family) {
        Family.JOYCON_R -> mapOf(
            KeyMap.Action.A to listOf(KeyEvent.KEYCODE_BUTTON_Y),
            KeyMap.Action.B to listOf(KeyEvent.KEYCODE_BUTTON_B),
            KeyMap.Action.TURBO_A to listOf(KeyEvent.KEYCODE_BUTTON_A),
            KeyMap.Action.TURBO_B to listOf(KeyEvent.KEYCODE_BUTTON_X),
        )
        Family.JOYCON_L -> mapOf(
            KeyMap.Action.UP to listOf(KeyEvent.KEYCODE_DPAD_RIGHT),
            KeyMap.Action.RIGHT to listOf(KeyEvent.KEYCODE_DPAD_DOWN),
            KeyMap.Action.DOWN to listOf(KeyEvent.KEYCODE_DPAD_LEFT),
            KeyMap.Action.LEFT to listOf(KeyEvent.KEYCODE_DPAD_UP),
        )
        else -> null
    }

    /** 初めて見る機器なら初期割り当てを入れる。入れたら true（割り当ての保存先は呼び出し側の prefs） */
    fun seedIfNeeded(prefs: SharedPreferences, dev: InputDevice): Boolean {
        if (dev.isVirtual) return false
        val family = familyOf(dev.vendorId, dev.productId, dev.name ?: "") ?: return false
        val seed = seedCodes(family) ?: return false
        val profile = KeyMap.profileOf(dev) ?: return false
        return KeyMap.seedProfile(prefs, profile, seed, dev.name)
    }
}
