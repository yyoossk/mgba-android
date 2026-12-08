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
     * ゲーム機の本体のボタン（AYN Thor など）の番号（v1.11.5）。
     * これまでの報告（どの版でも同じ説明で筋が通るもの）：
     *   Thor は本体のボタンを、書いてある文字の位置（右が A、下が B）ではなく、Xbox の並び（下が A、右が B）の番号で届けない。
     *   書いてある文字どおり（右の A ＝ BUTTON_A、下の B ＝ BUTTON_B）で届くため、そのまま使うと
     *   ゲームでは A と B が逆、メニューでは A で戻る、になっていた（v1.4.1・v1.5.0・v1.5.2・v1.11.3 で報告）。
     *   外付けのコントローラー（右のボタン ＝ BUTTON_B ＝ ゲームの A・決定）と同じ動きにするには、A・B と X・Y を入れ替える。
     * 設定「本体のボタン」：auto ＝ AYN Thor だけ入れ替え、ほかはそのまま／swap ＝ 入れ替え／off ＝ そのまま
     */
    fun padKey(context: Context, event: KeyEvent): Int {
        val code = event.keyCode
        val face = code == KeyEvent.KEYCODE_BUTTON_A || code == KeyEvent.KEYCODE_BUTTON_B || code == KeyEvent.KEYCODE_BUTTON_X || code == KeyEvent.KEYCODE_BUTTON_Y
        val dev = event.device ?: return code
        if (!face || dev.isVirtual) return code
        val prefs = GameConfig.globalPrefs(context)
        // 「本体のボタンを合わせる」で覚えたコントローラー：その結果だけを使う（本体のボタンが外付けとして届く機種もあるため、
        // 外付けかどうかでは分けない。v1.11.8）
        val saved = prefs.getString("padSwapDevice2_unused", null)
        if (!saved.isNullOrEmpty() && saved == dev.descriptor) {
            return if (prefs.getBoolean("padSwapOn", false)) swapFace(code) else code
        }
        // AYN の本体のコントローラー（Thor も Android には「Ayn Odin」という名前の外付けのコントローラーとして届く）。
        // RetroArch の自動設定（Ayn Odin）でも、右の A ＝ BUTTON_A、下の B ＝ BUTTON_B、上の X ＝ BUTTON_X、左の Y ＝ BUTTON_Y と
        // 書いてある文字どおりの番号で届くので、外付けのコントローラー（右 ＝ B、下 ＝ A）と同じ動きにするには入れ替える（v1.11.9）
        val aynPad = (dev.name ?: "").lowercase(Locale.ROOT).contains("ayn")
        if (!aynPad && android.os.Build.VERSION.SDK_INT >= 29 && dev.isExternal) return code
        val mode = prefs.getString("builtinPadLayout", "auto") ?: "auto"
        // v1.11.10：Thor で実際に遊んでもらった結果、入れ替えると逆だったので、AYN は入れ替えない（届いた番号のまま）
        val swap = mode == "swap"
        if (!swap) return code
        return swapFace(code)
    }

    private fun swapFace(code: Int): Int {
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
    /** メニューでの決定・戻る（覚えた本体の A・B を先に見る。A ＝ 決定、B ＝ 戻る） */
    fun menuTranslate(context: Context, event: KeyEvent): Int? = when (PadCalibrate.which(context, event)) {
        1 -> KeyEvent.KEYCODE_DPAD_CENTER
        2 -> KeyEvent.KEYCODE_BACK
        else -> translate(context, menuPadKey(context, event))
    }

    fun translated(context: Context, event: KeyEvent): KeyEvent {
        val to = menuTranslate(context, event) ?: return event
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
                val to = MenuKeys.menuTranslate(context, event) ?: return@setOnKeyListener false
                // 置き換えたキーとして送り直す（BACK は「閉じられないダイアログ」なら閉じない、ふつうの動きになる）
                (dialog as AlertDialog).dispatchKeyEvent(KeyEvent(event.action, to))
                true
            }
        }
        return d
    }
}
