package com.mgba.emulator

import android.content.Context
import android.content.Intent
import android.os.Build
import java.io.File
import java.util.zip.ZipFile

/**
 * ゲームごとに mGBA の安定版・開発版を選ぶ（第22弾）。
 *   安定版のアプリには、開発版のコア（libmgbadroid_dev.so）も入れてある。
 *   同じ名前の関数を持つ 2 つのコアを 1 つのプロセスには読み込めないので、開発版は別のプロセス（:devcore）の
 *   EmulatorDevActivity で動かす
 */
object CoreSwitch {
    private var processName: String? = null

    private fun myProcessName(): String {
        processName?.let { return it }
        val n = if (Build.VERSION.SDK_INT >= 28) android.app.Application.getProcessName()
        else runCatching { File("/proc/self/cmdline").readText().trimEnd('\u0000') }.getOrDefault("")
        processName = n
        return n
    }

    fun inDevProcess(): Boolean = myProcessName().endsWith(":devcore")

    /** ゲームを動かすプロセスと設定画面のプロセスが別になることがあるので、設定は毎回読み直す形で開く */
    @Suppress("DEPRECATION")
    fun prefsMode(): Int = Context.MODE_PRIVATE or Context.MODE_MULTI_PROCESS

    private var devAvailable: Boolean? = null

    private fun hasLib(context: Context, name: String): Boolean {
        val info = context.applicationInfo
        if (File(info.nativeLibraryDir ?: "", name).exists()) return true
        val apks = listOf(info.sourceDir) + (info.splitSourceDirs?.toList() ?: emptyList())
        return apks.any { apk ->
            runCatching { ZipFile(apk).use { z -> Build.SUPPORTED_ABIS.any { z.getEntry("lib/$it/$name") != null } } }.getOrDefault(false)
        }
    }

    /** このアプリで安定版・開発版の両方が選べるか（安定版のアプリに開発版のコアも入っているとき） */
    fun devCoreAvailable(context: Context): Boolean {
        devAvailable?.let { return it }
        val ok = hasLib(context, "libmgbadroid_dev.so") && hasLib(context, "libmgbadroid.so")
        devAvailable = ok
        return ok
    }

    /** 開発版で動かす画面への切り替え（同じ中身の Intent で開き直す） */
    fun toDev(context: Context, from: Intent): Intent = Intent(from).setClass(context, EmulatorDevActivity::class.java)
}

/**
 * 開発版のコアで動かす画面（別のプロセス :devcore）。
 *   ネイティブの状態はゲームを読み込むたびに作り直し、設定は毎回読み直す形で開くので、プロセスは閉じずに使い回す
 */
class EmulatorDevActivity : EmulatorActivity() {
    override val runsDevCore: Boolean get() = true
}
