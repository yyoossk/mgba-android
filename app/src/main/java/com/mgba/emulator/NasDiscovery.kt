package com.mgba.emulator

import android.content.Context
import android.net.nsd.NsdManager
import android.net.nsd.NsdServiceInfo
import android.net.wifi.WifiManager
import java.net.Inet4Address
import java.net.InetAddress
import java.net.NetworkInterface
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean

/**
 * LAN 上の SMB サーバーの自動発見（DuoFileManager の LAN 一覧と同じ役目）。
 *
 * 仕組みは 2 本立てで、どちらもこのアプリが既に持っている土台だけを使う（新しいライブラリは足さない）：
 *  1. NetBIOS ノードステータス（NBSTAT、UDP/137）のサブネット走査。
 *     [LanHostNameSupport.queryFileServerName] で各アドレスへ直接問い合わせ、ファイルサーバー名
 *     （0x20）を登録しているホストだけをサーバーとして拾う。Buffalo（LS210D など NetBIOS 名で
 *     出てくる NAS）はこちらで見つかる。名前も一緒に取れる。
 *  2. mDNS（NSD）の _smb._tcp 購読。Synology / QNAP など Bonjour で知らせる機器はこちらで見つかる。
 *     名前（サービス名）とアドレスの両方が取れる。
 *
 * 見つけたサーバーは (接続先ホスト＝IP アドレス, 表示名) で知らせる。接続先を名前でなく
 * アドレスにするのは、NetBIOS 名は通常の名前解決では引けないことがあるため（接続時の
 * NetBIOS 名の解決は [NasSmb] 側の既存の作法が面倒を見る）。
 *
 * 限界（正直なところ）：NetBIOS も mDNS も出さないサーバー（どちらも切ってある機器）は
 * 自動では見つからない。その場合は従来どおり「サーバーを追加」で名前・アドレスを入れる。
 * 走査は端末と同じサブネットだけ（サイトローカルな IPv4、最大 1024 アドレスまで）。
 *
 * 発見は [start] から [Session.stop] まで。見つけるたびに onFound を（裏の糸から）呼び、
 * NBSTAT 走査が一巡したら onScanFinished を 1 回呼ぶ（mDNS はその後も聞き続ける）。
 */
object NasDiscovery {

    data class Found(val host: String, val name: String)

    interface Session {
        fun stop()
    }

    private const val SMB_SERVICE_TYPE = "_smb._tcp"
    private const val SCAN_THREADS = 48
    private const val MAX_SCAN_ADDRESSES = 1024
    /** NBSTAT のまとめて問い合わせ：窓の長さと、送り直しの間隔（ミリ秒）。NBNS のポートは 137 */
    private const val BLAST_WINDOW_MS = 1500L
    private const val BLAST_RESEND_MS = 500L
    private const val NBNS_PORT = 137

    fun start(context: Context, onFound: (Found) -> Unit, onScanFinished: () -> Unit = {}): Session {
        val session = SessionImpl(context.applicationContext, onFound, onScanFinished)
        session.begin()
        return session
    }

    private class SessionImpl(
        private val app: Context,
        private val onFound: (Found) -> Unit,
        private val onScanFinished: () -> Unit
    ) : Session {
        private val stopped = AtomicBoolean(false)
        private val reported = ConcurrentHashMap.newKeySet<String>()
        private val scanExecutor = Executors.newFixedThreadPool(SCAN_THREADS) { r ->
            Thread(r, "nas-discovery-scan").apply { isDaemon = true }
        }
        private val resolveExecutor = Executors.newSingleThreadExecutor { r ->
            Thread(r, "nas-discovery-nsd").apply { isDaemon = true }
        }
        private var nsdManager: NsdManager? = null
        private var multicastLock: WifiManager.MulticastLock? = null
        /** まとめて問い合わせで使っている受け口（止めるときに閉じて、受け待ちをほどく） */
        @Volatile private var blastSocket: java.net.DatagramSocket? = null

        private val discoveryListener = object : NsdManager.DiscoveryListener {
            override fun onDiscoveryStarted(serviceType: String?) {}
            override fun onDiscoveryStopped(serviceType: String?) {}
            override fun onStartDiscoveryFailed(serviceType: String?, errorCode: Int) {}
            override fun onStopDiscoveryFailed(serviceType: String?, errorCode: Int) {}
            override fun onServiceLost(serviceInfo: NsdServiceInfo?) {}
            override fun onServiceFound(serviceInfo: NsdServiceInfo?) {
                val info = serviceInfo ?: return
                // NSD の解決は同時に 1 件ずつしかできないので、専用の糸で順に回す
                resolveExecutor.execute {
                    if (stopped.get()) return@execute
                    runCatching {
                        nsdManager?.resolveService(info, object : NsdManager.ResolveListener {
                            override fun onResolveFailed(serviceInfo: NsdServiceInfo?, errorCode: Int) {}
                            override fun onServiceResolved(serviceInfo: NsdServiceInfo?) {
                                val resolved = serviceInfo ?: return
                                val address = resolved.host?.hostAddress ?: return
                                val name = resolved.serviceName?.trim()?.takeIf { it.isNotBlank() } ?: return
                                report(Found(address, name))
                            }
                        })
                    }
                }
            }
        }

        fun begin() {
            startNsd()
            scanExecutor.execute { scanSubnets() }
        }

        override fun stop() {
            if (!stopped.compareAndSet(false, true)) return
            runCatching { blastSocket?.close() }
            runCatching { nsdManager?.stopServiceDiscovery(discoveryListener) }
            runCatching { if (multicastLock?.isHeld == true) multicastLock?.release() }
            scanExecutor.shutdownNow()
            resolveExecutor.shutdownNow()
        }

        private fun report(found: Found) {
            if (stopped.get()) return
            val key = found.host.trim().lowercase()
            if (key.isBlank() || !reported.add(key)) return
            onFound(found)
        }

        // ---- mDNS（NSD） ----

        private fun startNsd() {
            runCatching {
                // mDNS の応答はマルチキャストなので、端末によってはロックが要る（権限があるときだけ）
                val wifi = app.getSystemService(Context.WIFI_SERVICE) as? WifiManager
                multicastLock = wifi?.createMulticastLock("mgba-nas-discovery")?.apply {
                    setReferenceCounted(false)
                    runCatching { acquire() }
                }
                nsdManager = app.getSystemService(Context.NSD_SERVICE) as? NsdManager
                nsdManager?.discoverServices(SMB_SERVICE_TYPE, NsdManager.PROTOCOL_DNS_SD, discoveryListener)
            }
        }

        // ---- NetBIOS 走査 ----

        /** 端末と同じサブネットのアドレス一覧（自分のアドレスは除く） */
        private fun scanTargets(): List<String> {
            val out = ArrayList<String>()
            val interfaces = runCatching { NetworkInterface.getNetworkInterfaces()?.toList() }.getOrNull() ?: return out
            for (iface in interfaces) {
                if (!runCatching { iface.isUp && !iface.isLoopback }.getOrDefault(false)) continue
                for (addr in iface.interfaceAddresses) {
                    val ip = addr.address as? Inet4Address ?: continue
                    if (!ip.isSiteLocalAddress || ip.isLoopbackAddress) continue
                    val prefix = addr.networkPrefixLength.toInt()
                    if (prefix < 16 || prefix > 30) continue
                    val ipInt = ip.address.fold(0) { acc, b -> (acc shl 8) or (b.toInt() and 0xff) }
                    val mask = if (prefix == 0) 0 else (-1 shl (32 - prefix))
                    val network = ipInt and mask
                    val count = (1 shl (32 - prefix)) - 2 // ネットワークとブロードキャストを除く
                    if (count <= 0 || count > MAX_SCAN_ADDRESSES) continue
                    for (i in 1..count) {
                        val target = network + i
                        if (target == ipInt) continue
                        out += InetAddress.getByAddress(
                            byteArrayOf(
                                (target ushr 24).toByte(), (target ushr 16).toByte(),
                                (target ushr 8).toByte(), target.toByte()
                            )
                        ).hostAddress ?: continue
                    }
                }
            }
            return out.distinct()
        }

        private fun scanSubnets() {
            val targets = runCatching { scanTargets() }.getOrDefault(emptyList())
            if (targets.isEmpty()) {
                if (!stopped.get()) onScanFinished()
                return
            }
            runCatching { blastScan(targets) }
            if (!stopped.get()) onScanFinished()
        }

        /**
         * NBSTAT の問い合わせを、全アドレスへまとめて送って、返事をまとめて受ける。
         * 前は 1 件ずつ（48 本の糸で順に）問い合わせていたため、返事の無いアドレスの
         * 待ち時間（450ms）が何巡も積み重なり、/24（253 件）では終わるまで最大で
         * 約 2.7 秒かかっていた。まとめて送れば全アドレスが最初から数えられるので、
         * 窓の長さ（[BLAST_WINDOW_MS]）で終わる。取りこぼしを減らすため、窓の中で
         * [BLAST_RESEND_MS] ごとに送り直す（LAN の NBSTAT の返事は通常は数十 ms で
         * 返るので、最後の送信から 500ms 以内に返るものは全部拾える）。
         * 拾う名前の門番は、1 件ずつの問い合わせ（queryFileServerName）と同じ
         * （ファイルサーバー名 0x20 があり、空でなく、アドレスそのままではないもの）
         */
        private fun blastScan(targets: List<String>) {
            val tid = (System.nanoTime() and 0x7fff).toInt()
            val query = LanHostNameSupport.buildNodeStatusQuery(tid)
            val addresses = targets.mapNotNull { runCatching { InetAddress.getByName(it) }.getOrNull() }
            if (addresses.isEmpty()) return
            java.net.DatagramSocket().use { socket ->
                blastSocket = socket
                runCatching { socket.receiveBufferSize = 256 * 1024 }
                val deadline = System.nanoTime() + BLAST_WINDOW_MS * 1_000_000L
                var nextSend = 0L
                while (!stopped.get()) {
                    val now = System.nanoTime()
                    if (now >= deadline) break
                    if (now >= nextSend) {
                        for (addr in addresses) {
                            if (stopped.get()) break
                            runCatching { socket.send(java.net.DatagramPacket(query, query.size, addr, NBNS_PORT)) }
                        }
                        nextSend = now + BLAST_RESEND_MS * 1_000_000L
                    }
                    val waitNs = minOf(nextSend, deadline) - System.nanoTime()
                    if (waitNs <= 0) continue
                    socket.soTimeout = (waitNs / 1_000_000L).toInt().coerceAtLeast(1)
                    val buf = ByteArray(4096)
                    val packet = java.net.DatagramPacket(buf, buf.size)
                    try {
                        socket.receive(packet)
                    } catch (e: java.net.SocketTimeoutException) {
                        continue
                    }
                    val host = packet.address?.hostAddress ?: continue
                    val name = LanHostNameSupport.parseFileServerName(packet.data, packet.length, tid) ?: continue
                    if (name.isNotBlank() && !name.equals(host, ignoreCase = true)) report(Found(host, name))
                }
            }
            blastSocket = null
        }
    }
}
