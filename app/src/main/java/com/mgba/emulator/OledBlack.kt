package com.mgba.emulator

import android.app.Activity
import android.content.Context
import android.content.res.Configuration
import android.graphics.Color
import android.graphics.drawable.ColorDrawable
import android.hardware.display.DisplayManager
import android.os.Build
import android.view.Display

/**
 * 有機EL（OLED）画面で、ゲームの映像・SGB の枠・スキン以外の「黒い部分」を本当の黒 (#000000) にする。
 *
 * 対象はテーマが作る夜の面（設定画面・ダイアログ等の背景）と、ゲーム画面まわりの手で色を付けた暗い面だけ。
 * ゲームの映像そのもののピクセルや色補正には一切触らない（暗い階調を潰さないため）。
 *
 * 設定は共通設定 "oledBlack"（auto / on / off、初期値は auto）。
 * off にすれば従来の色に完全に戻る。
 *
 * 有機ELの判定:
 *   1. Android 16 (API 36) 以上では公開 API の android.media.quality.MediaQualityManager
 *      .usesDisplayTechnology(PANEL_TECHNOLOGY_OLED) を使う。「OLED である」という答えは確実。
 *      ただし答えが返らない（HAL が技術種別を申告しない）端末では false になり、液晶と区別できない。
 *      この呼び出しはブロックするので裏のスレッドで1回だけ行い、結果が true のときだけ保存して使う。
 *   2. それ以外・上記で確定しない場合は画面情報からの推定:
 *      既知の有機EL機種（メーカー・型番）か、HDR 対応＋最大輝度 1000 以上という表示情報の組み合わせ。
 *      推定なので外れることがある。その場合は設定の「オン／オフ」で手動で決められる。
 */
object OledBlack {
    private const val KEY_MODE = "oledBlack"
    private const val KEY_MQM = "oledPanelMqm" // MediaQualityManager が「OLED」と答えた記録（内部用）

    @Volatile private var mqmOled = false
    @Volatile private var mqmStarted = false

    fun mode(context: Context): String =
        runCatching { GameConfig.globalPrefs(context).getString(KEY_MODE, "auto") }.getOrNull() ?: "auto"

    /** 今この端末・設定で本当の黒を効かせるか */
    fun isActive(context: Context): Boolean = when (mode(context)) {
        "on" -> true
        "off" -> false
        else -> isOled(context)
    }

    fun isOled(context: Context): Boolean {
        if (mqmOled) return true
        if (runCatching { GameConfig.globalPrefs(context).getBoolean(KEY_MQM, false) }.getOrDefault(false)) {
            mqmOled = true
            return true
        }
        if (Build.VERSION.SDK_INT >= 36 && !mqmStarted) {
            mqmStarted = true
            val app = context.applicationContext
            Thread { queryMediaQuality(app) }.start()
        }
        return knownOledModel() || hdrEstimate(context)
    }

    /** Android 16 以上の公開 API で問い合わせる（裏スレッド専用。true のときだけ記録する） */
    private fun queryMediaQuality(context: Context) {
        runCatching {
            val contract = Class.forName("android.media.quality.MediaQualityContract")
            val oledType = contract.getField("PANEL_TECHNOLOGY_OLED").getInt(null)
            val mgrClass = Class.forName("android.media.quality.MediaQualityManager")
            val mgr = context.getSystemService(mgrClass) ?: return
            val method = mgrClass.getMethod("usesDisplayTechnology", Int::class.javaPrimitiveType)
            if (method.invoke(mgr, oledType) as? Boolean == true) {
                mqmOled = true
                GameConfig.globalPrefs(context).edit().putBoolean(KEY_MQM, true).apply()
            }
        }
    }

    /** 既知の有機EL機種（メーカー・型番からの推定） */
    private fun knownOledModel(): Boolean {
        val maker = (Build.MANUFACTURER ?: "").lowercase()
        val model = Build.MODEL ?: ""
        // AYN Thor（上下とも有機EL）
        if (maker.contains("ayn") || model.contains("Thor", ignoreCase = true)) return true
        // Samsung Galaxy S / Note / Z シリーズ（A シリーズ等は液晶の機種もあるため含めない）
        if (maker.contains("samsung") &&
            (model.startsWith("SM-S") || model.startsWith("SM-N") || model.startsWith("SM-F") ||
                model.startsWith("SM-G9") || model.startsWith("SM-G8"))
        ) return true
        // Google Pixel シリーズ
        if (maker.contains("google") && model.startsWith("Pixel")) return true
        // OnePlus の旗艦系
        if (maker.contains("oneplus")) return true
        return false
    }

    /** 表示情報からの推定: HDR 対応で最大輝度が高いものは有機ELであることが多い（液晶でも当てはまる機種はある） */
    private fun hdrEstimate(context: Context): Boolean {
        val dm = context.getSystemService(Context.DISPLAY_SERVICE) as? DisplayManager ?: return false
        val disp = runCatching { dm.getDisplay(Display.DEFAULT_DISPLAY) }.getOrNull() ?: return false
        val hdr = runCatching { disp.hdrCapabilities }.getOrNull() ?: return false
        val hasHdr = hdr.supportedHdrTypes.any {
            it == Display.HdrCapabilities.HDR_TYPE_HDR10 ||
                it == Display.HdrCapabilities.HDR_TYPE_HDR10_PLUS ||
                it == Display.HdrCapabilities.HDR_TYPE_DOLBY_VISION
        }
        return hasHdr && hdr.desiredMaxLuminance >= 1000f
    }

    /**
     * テーマの夜の面を本当の黒にする重ね着せを当てる。
     * setContentView より前に呼ぶこと（各 Activity の onCreate の先頭）。
     * 夜モードのときだけ当てる: 昼の面は白・明色で「黒い部分」が無いため、従来の見た目を変えない。
     * off のとき・有機ELでないときは何もしない（従来の色のまま）。
     */
    fun apply(activity: Activity) {
        if (!isActive(activity)) return
        val night = activity.resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK
        if (night != Configuration.UI_MODE_NIGHT_YES) return
        runCatching {
            activity.theme.applyStyle(R.style.ThemeOverlay_MGBA_OledBlack, true)
            activity.window.setBackgroundDrawable(ColorDrawable(Color.BLACK))
        }
    }

    /** Activity のテーマを引き継がないダイアログ（独自のテーマで作るもの）用: そのテーマに同じ重ね着せを当てる */
    fun applyToTheme(context: Context, theme: android.content.res.Resources.Theme) {
        if (!isActive(context)) return
        val night = context.resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK
        if (night != Configuration.UI_MODE_NIGHT_YES) return
        runCatching { theme.applyStyle(R.style.ThemeOverlay_MGBA_OledBlack, true) }
    }
}
