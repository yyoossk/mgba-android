package com.mgba.emulator

import android.annotation.SuppressLint
import android.content.Context
import android.content.pm.PackageManager
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import android.net.wifi.aware.AttachCallback
import android.net.wifi.aware.DiscoverySessionCallback
import android.net.wifi.aware.PeerHandle
import android.net.wifi.aware.PublishConfig
import android.net.wifi.aware.PublishDiscoverySession
import android.net.wifi.aware.SubscribeConfig
import android.net.wifi.aware.SubscribeDiscoverySession
import android.net.wifi.aware.WifiAwareManager
import android.net.wifi.aware.WifiAwareNetworkInfo
import android.net.wifi.aware.WifiAwareNetworkSpecifier
import android.net.wifi.aware.WifiAwareSession
import android.os.Build
import android.os.Handler
import android.os.Looper

/**
 * 第28弾：Wi-Fi Aware（NAN）で近くの端末と直接つなぐ。
 *   Wi-Fi のアクセスポイントも Wi-Fi Direct のグループも要らず、2 台のあいだに直接の通り道ができる（遅れが少ない）。
 *   部屋を作る側：「mgba-netplay」を知らせる → 入る側からあいさつが来たら通り道を作る → いつもどおり部屋を開く。
 *   入る側：「mgba-netplay」を探す → 見つけたらあいさつ → 通り道ができたら相手の IPv6 の住所へつなぐ。
 *   Android 10 以上・Wi-Fi Aware のある端末だけ。
 */
object WifiAwareLink {
    private const val SERVICE = "mgba-netplay"
    private const val PASS = "mgba-aware-netplay"
    private var session: WifiAwareSession? = null
    private var callback: ConnectivityManager.NetworkCallback? = null
    private var appContext: Context? = null
    private val main = Handler(Looper.getMainLooper())

    fun available(context: Context): Boolean =
        Build.VERSION.SDK_INT >= 29 && context.packageManager.hasSystemFeature(PackageManager.FEATURE_WIFI_AWARE) &&
            context.getSystemService(WifiAwareManager::class.java)?.isAvailable == true

    /** 部屋を作る側。通り道ができたら onReady（自分の待ち受けの番号） */
    @SuppressLint("MissingPermission")
    fun host(context: Context, port: Int, onReady: () -> Unit, onFail: () -> Unit) {
        if (Build.VERSION.SDK_INT < 29) { onFail(); return }
        close()
        appContext = context.applicationContext
        val wam = context.getSystemService(WifiAwareManager::class.java) ?: run { onFail(); return }
        wam.attach(object : AttachCallback() {
            override fun onAttached(s: WifiAwareSession) {
                session = s
                var readied = false
                s.publish(PublishConfig.Builder().setServiceName(SERVICE).build(), object : DiscoverySessionCallback() {
                    var pub: PublishDiscoverySession? = null
                    override fun onPublishStarted(p: PublishDiscoverySession) { pub = p }
                    override fun onMessageReceived(peer: PeerHandle, message: ByteArray) {
                        val p = pub ?: return
                        if (callback != null) return
                        val spec = WifiAwareNetworkSpecifier.Builder(p, peer).setPskPassphrase(PASS).setPort(port).build()
                        request(spec, onAvailable = { _, _ ->
                            if (!readied) { readied = true; main.post(onReady) }
                        }, onFail = { main.post(onFail) })
                    }
                }, main)
            }
            override fun onAttachFailed() = onFail()
        }, main)
    }

    /** 入る側。通り道ができたら onReady（相手の住所・番号） */
    @SuppressLint("MissingPermission")
    fun join(context: Context, onReady: (String, Int) -> Unit, onFail: () -> Unit) {
        if (Build.VERSION.SDK_INT < 29) { onFail(); return }
        close()
        appContext = context.applicationContext
        val wam = context.getSystemService(WifiAwareManager::class.java) ?: run { onFail(); return }
        wam.attach(object : AttachCallback() {
            override fun onAttached(s: WifiAwareSession) {
                session = s
                var done = false
                s.subscribe(SubscribeConfig.Builder().setServiceName(SERVICE).build(), object : DiscoverySessionCallback() {
                    var sub: SubscribeDiscoverySession? = null
                    override fun onSubscribeStarted(p: SubscribeDiscoverySession) { sub = p }
                    override fun onServiceDiscovered(peer: PeerHandle, info: ByteArray?, filter: MutableList<ByteArray>?) {
                        val p = sub ?: return
                        if (callback != null) return
                        p.sendMessage(peer, 1, "hello".toByteArray())
                        val spec = WifiAwareNetworkSpecifier.Builder(p, peer).setPskPassphrase(PASS).build()
                        request(spec, onAvailable = { _, caps ->
                            val ni = caps.transportInfo as? WifiAwareNetworkInfo
                            val addr = ni?.peerIpv6Addr
                            if (!done && ni != null && addr != null && ni.port > 0) {
                                done = true
                                // リンクローカルの住所には、通り道の名前（%aware_data0 など）が要る
                                val host = addr.hostAddress ?: return@request
                                main.post { onReady(host, ni.port) }
                            }
                        }, onFail = { main.post(onFail) })
                    }
                }, main)
            }
            override fun onAttachFailed() = onFail()
        }, main)
    }

    private fun request(spec: WifiAwareNetworkSpecifier, onAvailable: (Network, NetworkCapabilities) -> Unit, onFail: () -> Unit) {
        val ctx = appContext ?: return
        val cm = ctx.getSystemService(ConnectivityManager::class.java) ?: return
        val req = NetworkRequest.Builder()
            .addTransportType(NetworkCapabilities.TRANSPORT_WIFI_AWARE)
            .setNetworkSpecifier(spec)
            .build()
        val cb = object : ConnectivityManager.NetworkCallback() {
            override fun onCapabilitiesChanged(network: Network, caps: NetworkCapabilities) = onAvailable(network, caps)
            override fun onUnavailable() = onFail()
        }
        callback = cb
        runCatching { cm.requestNetwork(req, cb, 30000) }.onFailure { callback = null; onFail() }
    }

    /** 遊び終わったら通り道を閉じる */
    fun close() {
        val ctx = appContext
        callback?.let { cb -> runCatching { ctx?.getSystemService(ConnectivityManager::class.java)?.unregisterNetworkCallback(cb) } }
        callback = null
        runCatching { session?.close() }
        session = null
    }

    fun permissions(): Array<String> = WifiDirect.permissions()
}
