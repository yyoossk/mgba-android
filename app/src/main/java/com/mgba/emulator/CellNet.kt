package com.mgba.emulator

import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest

/**
 * 第28弾：通信プレイで Wi-Fi とモバイル回線の両方から送るため、モバイル回線の Network を用意して
 * その番号をネイティブに渡す（ネイティブはそれに結んだ 2 本目のソケットから同じものを送る）。
 */
object CellNet {
    private var callback: ConnectivityManager.NetworkCallback? = null

    fun start(context: Context) {
        if (callback != null) return
        val cm = context.getSystemService(ConnectivityManager::class.java) ?: return
        val cb = object : ConnectivityManager.NetworkCallback() {
            override fun onAvailable(network: Network) {
                runCatching { NativeLib.setCellNetwork(network.networkHandle) }
            }
            override fun onLost(network: Network) {
                runCatching { NativeLib.setCellNetwork(0L) }
            }
        }
        val req = NetworkRequest.Builder()
            .addTransportType(NetworkCapabilities.TRANSPORT_CELLULAR)
            .addCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
            .build()
        if (runCatching { cm.requestNetwork(req, cb) }.isSuccess) callback = cb
    }

    fun stop(context: Context) {
        val cb = callback ?: return
        callback = null
        runCatching { context.getSystemService(ConnectivityManager::class.java)?.unregisterNetworkCallback(cb) }
        runCatching { NativeLib.setCellNetwork(0L) }
    }
}
