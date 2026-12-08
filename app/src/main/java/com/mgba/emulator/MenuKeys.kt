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
            else -> Locale.getDefault().language == "ja" // 外付けのコントローラーと同じ（端末で変えない）
        }

    /** AYN Thor（ボタンの名前が任天堂式：右 = A、下 = B、上 = X、左 = Y） */
    fun isAynThor(): Boolean = thor

    /**
     * 端末の名前（メーカー・ブランド・型番・機種コード・製品名・基板）のどこかに「thor」があれば AYN Thor とみなす。
     * 前は「ayn」も要るようにしていたが、Thor の中にはメーカー名に「AYN」が入っていないものがあり、見分けられていなかった
     * （LineageOS などの機種コードは odin2thor）。
     */
    private val thor: Boolean by lazy {
        val b = android.os.Build::class.java
        val parts = listOf(android.os.Build.MANUFACTURER, android.os.Build.BRAND, android.os.Build.MODEL, android.os.Build.DEVICE,
            android.os.Build.PRODUCT, android.os.Build.HARDWARE, android.os.Build.BOARD) + runCatching { b.getField("SOC_MODEL").get(null) as? String }.getOrNull()
        parts.filterNotNull().joinToString(" ").lowercase(Locale.ROOT).contains("thor")
    }

    /** 端末の名前（このアプリについて に出す。ボタンの扱いを確かめるため） */
    fun deviceInfo(): String = listOf(android.os.Build.MANUFACTURER, android.os.Build.BRAND, android.os.Build.MODEL, android.os.Build.DEVICE)
        .joinToString(" / ")

    /**
     * ゲーム機の本体のボタン（AYN Thor など）の番号（v1.11.3）。
     * 外付けのコントローラーとまったく同じにする：Android から届いた番号をそのまま使う（ゲーム中もメニューも同じ）。
     *   前は、本体のボタンだけスキャンコード（押した場所）で番号を決め直したり、AYN Thor だけ A・B を入れ替えたりしていたが、
     *   端末やファームウェアの設定（ボタンの並びの切り替え）によって番号の付け方が違い、A・B が逆になる原因になっていた。
     *   本体の設定でボタンの並びを変えた場合も、外付けのコントローラーと同じように、その設定のとおりに動く。
     * 設定「本体のボタン」：auto・off = そのまま、swap = 本体のボタンだけ A⇔B・X⇔Y を入れ替える
     */
    fun padKey(context: Context, event: KeyEvent): Int {
        val code = event.keyCode
        val face = code == KeyEvent.KEYCODE_BUTTON_A || code == KeyEvent.KEYCODE_BUTTON_B || code == KeyEvent.KEYCODE_BUTTON_X || code == KeyEvent.KEYCODE_BUTTON_Y
        val dev = event.device ?: return code
        if (!face || dev.isVirtual || (android.os.Build.VERSION.SDK_INT >= 29 && dev.isExternal)) return code
        val mode = GameConfig.globalPrefs(context).getString("builtinPadLayout", "auto") ?: "auto"
        if (mode != "swap") return code
        return when (code) {
            KeyEvent.KEYCODE_BUTTON_A -> KeyEvent.KEYCODE_BUTTON_B
            KeyEvent.KEYCODE_BUTTON_B -> KeyEvent.KEYCODE_BUTTON_A
            KeyEvent.KEYCODE_BUTTON_X -> KeyEvent.KEYCODE_BUTTON_Y
            KeyEvent.KEYCODE_BUTTON_Y -> KeyEvent.KEYCODE_BUTTON_X
            else -> code
        }
    }

    /** メニュー用のボタンの番号：ゲーム中と同じ（外付けのコントローラーと同じ扱い） */
    fun menuPadKey(context: Context, event: KeyEvent): Int = padKey(context, event)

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
        val to = translate(context, menuPadKey(context, event)) ?: return event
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
        // ダイアログを出しても「戻る・ホーム」の帯を出さない（端からスライドで出る）
        d.setOnShowListener { (it as? AlertDialog)?.window?.let { w -> SystemBars.hideWindow(w) } }
        if (!userKeys) {
            d.setOnKeyListener { dialog, keyCode, event ->
                val to = MenuKeys.translate(context, MenuKeys.menuPadKey(context, event)) ?: return@setOnKeyListener false
                // 置き換えたキーとして送り直す（BACK は「閉じられないダイアログ」なら閉じない、ふつうの動きになる）
                (dialog as AlertDialog).dispatchKeyEvent(KeyEvent(event.action, to))
                true
            }
        }
        return d
    }
}
