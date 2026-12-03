package com.mgba.emulator

import android.content.Context
import android.content.DialogInterface
import android.view.KeyEvent
import androidx.appcompat.app.AlertDialog
import java.util.Locale

/**
 * メニュー（ダイアログ・一覧）をコントローラーで操作するときの「決定」と「キャンセル」のボタン。
 *   国内式：◯（右のボタン）で決定、✕（下のボタン）でキャンセル
 *   国外式：✕（下のボタン）で決定、◯（右のボタン）でキャンセル
 *   設定「メニューの決定ボタン」：自動（日本語なら国内式）・国内式・国外式
 */
object MenuKeys {
    /** ◯（右のボタン）で決定するか */
    fun circleConfirms(context: Context): Boolean =
        when (GameConfig.globalPrefs(context).getString("menuConfirm", "auto")) {
            "circle" -> true
            "cross" -> false
            else -> Locale.getDefault().language == "ja" || isAynThor()
        }

    /** AYN Thor（ボタンの名前が任天堂式：右 = A、下 = B、上 = X、左 = Y） */
    fun isAynThor(): Boolean {
        val m = (android.os.Build.MANUFACTURER + " " + android.os.Build.BRAND + " " + android.os.Build.MODEL + " " + android.os.Build.DEVICE).lowercase(Locale.ROOT)
        return m.contains("thor") && m.contains("ayn")
    }

    /**
     * ゲーム機の本体のボタン（AYN Thor など）を、外付けのコントローラーと同じ番号にする。
     * 外付けは「押した場所」で番号が決まる（右 = B、下 = A）が、本体のボタンには「ボタンの名前」で番号を付けている機種がある。
     * 押した場所（スキャンコード：下 304・右 305・上 307・左 308）から番号を決め直す。
     * 設定「本体のボタンの A・B」：auto = 場所で決める、swap = さらに A⇔B・X⇔Y を入れ替える、off = そのまま
     * AYN Thor（auto のとき）：ボタンの名前どおりに動かす。本体の A ＝ GBA の A、B ＝ GBA の B、X ＝ A の連射、Y ＝ B の連射。
     *   Thor は名前で番号を付けて届けるので、A・B だけ入れ替えて、既定の割り当て（右 = A）に合わせる。
     */
    fun padKey(context: Context, event: KeyEvent): Int {
        val code = event.keyCode
        val face = code == KeyEvent.KEYCODE_BUTTON_A || code == KeyEvent.KEYCODE_BUTTON_B || code == KeyEvent.KEYCODE_BUTTON_X || code == KeyEvent.KEYCODE_BUTTON_Y
        val dev = event.device ?: return code
        if (!face || dev.isVirtual || (android.os.Build.VERSION.SDK_INT >= 29 && dev.isExternal)) return code
        val mode = GameConfig.globalPrefs(context).getString("builtinPadLayout", "auto") ?: "auto"
        if (mode == "off") return code
        if (mode == "auto" && isAynThor()) return when (code) {
            KeyEvent.KEYCODE_BUTTON_A -> KeyEvent.KEYCODE_BUTTON_B
            KeyEvent.KEYCODE_BUTTON_B -> KeyEvent.KEYCODE_BUTTON_A
            else -> code
        }
        val byPlace = when (event.scanCode) {
            304 -> KeyEvent.KEYCODE_BUTTON_A
            305 -> KeyEvent.KEYCODE_BUTTON_B
            307 -> KeyEvent.KEYCODE_BUTTON_X
            308 -> KeyEvent.KEYCODE_BUTTON_Y
            else -> code
        }
        if (mode != "swap") return byPlace
        return when (byPlace) {
            KeyEvent.KEYCODE_BUTTON_A -> KeyEvent.KEYCODE_BUTTON_B
            KeyEvent.KEYCODE_BUTTON_B -> KeyEvent.KEYCODE_BUTTON_A
            KeyEvent.KEYCODE_BUTTON_X -> KeyEvent.KEYCODE_BUTTON_Y
            KeyEvent.KEYCODE_BUTTON_Y -> KeyEvent.KEYCODE_BUTTON_X
            else -> byPlace
        }
    }

    /** コントローラーのボタンを、決定（DPAD_CENTER）・キャンセル（BACK）に置き換える。それ以外は null */
    fun translate(context: Context, keyCode: Int): Int? {
        val circle = circleConfirms(context)
        return when (keyCode) {
            KeyEvent.KEYCODE_BUTTON_B -> if (circle) KeyEvent.KEYCODE_DPAD_CENTER else KeyEvent.KEYCODE_BACK
            KeyEvent.KEYCODE_BUTTON_A -> if (circle) KeyEvent.KEYCODE_BACK else KeyEvent.KEYCODE_DPAD_CENTER
            else -> null
        }
    }

    /** 画面（Activity）でのキー：置き換えたキーを返す（置き換えないなら元のまま） */
    fun translated(context: Context, event: KeyEvent): KeyEvent {
        val to = translate(context, padKey(context, event)) ?: return event
        return KeyEvent(event.downTime, event.eventTime, event.action, to, event.repeatCount, event.metaState,
            event.deviceId, event.scanCode, event.flags, event.source)
    }
}

/** コントローラーの決定・キャンセルの設定に従うダイアログ（アプリのダイアログはすべてこれで作る） */
open class PadDialog(context: Context) : AlertDialog.Builder(context) {
    private var userKeys = false

    override fun setOnKeyListener(onKeyListener: DialogInterface.OnKeyListener?): AlertDialog.Builder {
        userKeys = onKeyListener != null // ボタンの割り当ての画面など、キーをそのまま受け取るダイアログ
        return super.setOnKeyListener(onKeyListener)
    }

    override fun create(): AlertDialog {
        val d = super.create()
        if (!userKeys) {
            d.setOnKeyListener { dialog, keyCode, event ->
                val to = MenuKeys.translate(context, MenuKeys.padKey(context, event)) ?: return@setOnKeyListener false
                // 置き換えたキーとして送り直す（BACK は「閉じられないダイアログ」なら閉じない、ふつうの動きになる）
                (dialog as AlertDialog).dispatchKeyEvent(KeyEvent(event.action, to))
                true
            }
        }
        return d
    }
}
