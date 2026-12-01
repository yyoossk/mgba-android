package com.mgba.emulator

import android.view.Surface

/** mGBA 本体（libmgbadroid.so）への入口 */
object NativeLib {
    init {
        System.loadLibrary("mgbadroid")
    }

    // キーのビット（GBA / GB 共通）
    const val KEY_A = 1 shl 0
    const val KEY_B = 1 shl 1
    const val KEY_SELECT = 1 shl 2
    const val KEY_START = 1 shl 3
    const val KEY_RIGHT = 1 shl 4
    const val KEY_LEFT = 1 shl 5
    const val KEY_UP = 1 shl 6
    const val KEY_DOWN = 1 shl 7
    const val KEY_R = 1 shl 8
    const val KEY_L = 1 shl 9

    @JvmStatic external fun loadGame(romPath: String, savePath: String, biosPath: String?, patchPath: String?): Boolean
    @JvmStatic external fun unloadGame()
    @JvmStatic external fun setPaused(paused: Boolean)
    @JvmStatic external fun setKeys(keys: Int)
    @JvmStatic external fun setFastForward(speed: Int)
    @JvmStatic external fun setAudioEnabled(on: Boolean)
    @JvmStatic external fun reset()
    @JvmStatic external fun saveState(path: String): Boolean
    @JvmStatic external fun loadState(path: String): Boolean
    @JvmStatic external fun getPlatform(): Int
    @JvmStatic external fun getVideoWidth(): Int
    @JvmStatic external fun getVideoHeight(): Int
    @JvmStatic external fun getGameTitle(): String
    @JvmStatic external fun getScreenshot(): IntArray?
    @JvmStatic external fun setSurface(surface: Surface?)
    /** 0 = ドット、1 = くっきり、2 = なめらか */
    @JvmStatic external fun setFilterMode(mode: Int)
    @JvmStatic external fun setPowerSave(on: Boolean)
}
