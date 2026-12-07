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
     * ゲーム機の本体のボタン（AYN Thor など）を、外付けのコントローラーと同じ番号にする。
     * 外付けは「押した場所」で番号が決まる（右 = B、下 = A）が、本体のボタンには「ボタンの名前」で番号を付けている機種がある。
     * 押した場所（スキャンコード：下 304・右 305・上 307・左 308）から番号を決め直す。
     * 設定「本体のボタンの A・B」：auto = 場所で決める、swap = さらに A⇔B・X⇔Y を入れ替える、off = そのまま
     * AYN Thor（auto のとき）：本体の A・B を入れ替えて動かす（本体の A ＝ GBA の B、本体の B ＝ GBA の A）。X ＝ A の連射、Y ＝ B の連射。
     *   Thor は名前で番号を付けて届けるので、そのまま使うと既定の割り当て（右 = A）に対して A・B が入れ替わる。
     */
    fun padKey(context: Context, event: KeyEvent): Int {
        val code = event.keyCode
        val face = code == KeyEvent.KEYCODE_BUTTON_A || code == KeyEvent.KEYCODE_BUTTON_B || code == KeyEvent.KEYCODE_BUTTON_X || code == KeyEvent.KEYCODE_BUTTON_Y
        val dev = event.device ?: return code
        if (!face || dev.isVirtual || (android.os.Build.VERSION.SDK_INT >= 29 && dev.isExternal)) return code
        val mode = GameConfig.globalPrefs(context).getString("builtinPadLayout", "auto") ?: "auto"
        if (mode == "off") return code
        // AYN Thor：本体の A・B を入れ替える（本体の A ＝ GBA の B、本体の B ＝ GBA の A）。届いた番号をそのまま使うと入れ替わる
        if (mode == "auto" && isAynThor()) return code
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

    /**
     * メニュー用のボタンの番号（押した場所で決める：右 = B、下 = A）。
     * AYN Thor（自動のとき）：本体はボタンの名前で番号を付けて届ける（右の A ＝ BUTTON_A）ので、A・B を入れ替えて
     *   「Thor の A ＝ 右 ＝ 決定、Thor の B ＝ 下 ＝ 戻る」（国内式のとき）にする。
     * ほかの本体のボタンは、ゲーム中と同じ番号（押した場所で決める）。
     */
    fun menuPadKey(context: Context, event: KeyEvent): Int {
        val code = event.keyCode
        val mode = GameConfig.globalPrefs(context).getString("builtinPadLayout", "auto") ?: "auto"
        val dev = event.device
        val builtin = dev != null && !dev.isVirtual && !(android.os.Build.VERSION.SDK_INT >= 29 && dev.isExternal)
        if (builtin && mode == "auto" && isAynThor()) return when (code) {
            KeyEvent.KEYCODE_BUTTON_A -> KeyEvent.KEYCODE_BUTTON_B
            KeyEvent.KEYCODE_BUTTON_B -> KeyEvent.KEYCODE_BUTTON_A
            else -> code
        }
        return padKey(context, event)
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
