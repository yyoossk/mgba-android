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
            else -> Locale.getDefault().language == "ja"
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
        val to = translate(context, event.keyCode) ?: return event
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
                val to = MenuKeys.translate(context, keyCode) ?: return@setOnKeyListener false
                // 置き換えたキーとして送り直す（BACK は「閉じられないダイアログ」なら閉じない、ふつうの動きになる）
                (dialog as AlertDialog).dispatchKeyEvent(KeyEvent(event.action, to))
                true
            }
        }
        return d
    }
}
