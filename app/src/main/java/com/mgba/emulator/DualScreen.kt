package com.mgba.emulator

import android.content.Context
import android.hardware.display.DisplayManager
import android.view.Display

/** 2画面端末（下画面 Presentation が存在する端末）かどうかの判定。
 * 下画面コンパニオンの表示・設定項目は全てこの判定で出す・出さないを決める */
object DualScreen {
    fun hasSecondScreen(context: Context): Boolean {
        val dm = context.getSystemService(Context.DISPLAY_SERVICE) as? DisplayManager ?: return false
        return runCatching {
            dm.getDisplays(DisplayManager.DISPLAY_CATEGORY_PRESENTATION)
                .any { it.displayId != Display.DEFAULT_DISPLAY }
        }.getOrDefault(false)
    }
}
