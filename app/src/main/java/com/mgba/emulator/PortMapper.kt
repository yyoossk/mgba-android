package com.mgba.emulator

import android.content.Context
import android.net.ConnectivityManager
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.HttpURLConnection
import java.net.Inet4Address
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.URL

/**
 * 第31弾：通信プレイで部屋を作るとき、家のルーターのポートを自動で開ける（中継・穴あけなしで外から直接入れる）。
 *   1) NAT-PMP（PCP の古い形。Apple の AirPort・多くのルーター）：ゲートウェイの 5351 番に UDP で頼む
 *   2) UPnP IGD：SSDP で見つけて、AddPortMapping を頼む
 *   TCP と UDP の両方を開ける。遊び終わったら閉じる（閉じ忘れても 1 時間で消える）。
 */
object PortMapper {
    data class Mapping(val port: Int, val external: String?, val how: String)

    private var upnpControl: String? = null
    private var upnpService: String? = null
    private var gateway: InetAddress? = null
    private var mapped: Mapping? = null

    /** 開けられたら Mapping（外から見た住所が分かれば入る）。だめなら null */
    fun map(context: Context, port: Int): Mapping? {
        unmap()
        val gw = gateway(context) ?: return null
        gateway = gw
        natPmp(gw, port, 3600)?.let { ext -> return Mapping(port, ext, "NAT-PMP").also { mapped = it } }
        upnp(context, port)?.let { ext -> return Mapping(port, ext, "UPnP").also { mapped = it } }
        return null
    }

    /** 開けたものを閉じる */
    fun unmap() {
        val m = mapped ?: return
        mapped = null
        runCatching {
            if (m.how == "NAT-PMP") gateway?.let { natPmp(it, m.port, 0) }
            else upnpDelete(m.port)
        }
    }

    private fun gateway(context: Context): InetAddress? = runCatching {
        val cm = context.getSystemService(ConnectivityManager::class.java)
        val lp = cm.getLinkProperties(cm.activeNetwork) ?: return null
        lp.routes.firstOrNull { it.isDefaultRoute && it.gateway is Inet4Address }?.gateway
    }.getOrNull()

    // ---------- NAT-PMP ----------
    private fun natPmp(gw: InetAddress, port: Int, lifetime: Int): String? {
        DatagramSocket().use { s ->
            s.soTimeout = 750
            for (op in intArrayOf(1, 2)) { // 1 = UDP、2 = TCP
                val req = byteArrayOf(0, op.toByte(), 0, 0,
                    (port shr 8).toByte(), port.toByte(), (port shr 8).toByte(), port.toByte(),
                    (lifetime shr 24).toByte(), (lifetime shr 16).toByte(), (lifetime shr 8).toByte(), lifetime.toByte())
                val resp = ByteArray(16)
                var ok = false
                for (tryNo in 0 until 2) {
                    runCatching {
                        s.send(DatagramPacket(req, req.size, gw, 5351))
                        val p = DatagramPacket(resp, resp.size)
                        s.receive(p)
                        ok = p.length >= 16 && (resp[1].toInt() and 0xFF) == 128 + op && resp[2].toInt() == 0 && resp[3].toInt() == 0
                    }
                    if (ok) break
                }
                if (!ok) return null
            }
            if (lifetime == 0) return ""
            // 外から見た住所
            val resp = ByteArray(12)
            return runCatching {
                s.send(DatagramPacket(byteArrayOf(0, 0), 2, gw, 5351))
                val p = DatagramPacket(resp, resp.size)
                s.receive(p)
                if (p.length >= 12 && resp[3].toInt() == 0) "%d.%d.%d.%d".format(resp[8].toInt() and 0xFF, resp[9].toInt() and 0xFF, resp[10].toInt() and 0xFF, resp[11].toInt() and 0xFF) else ""
            }.getOrDefault("")
        }
    }

    // ---------- UPnP IGD ----------
    private fun upnp(context: Context, port: Int): String? {
        val location = ssdp() ?: return null
        val desc = runCatching { http(location, null, null) }.getOrNull() ?: return null
        val base = URL(location)
        for (svc in listOf("urn:schemas-upnp-org:service:WANIPConnection:2", "urn:schemas-upnp-org:service:WANIPConnection:1", "urn:schemas-upnp-org:service:WANPPPConnection:1")) {
            val at = desc.indexOf(svc)
            if (at < 0) continue
            val ctl = Regex("<controlURL>([^<]+)</controlURL>").find(desc, at)?.groupValues?.get(1) ?: continue
            upnpControl = URL(base, ctl).toString()
            upnpService = svc
            break
        }
        val control = upnpControl ?: return null
        val service = upnpService ?: return null
        val me = NetUtil.localIp(false) ?: return null
        for (proto in listOf("UDP", "TCP")) {
            val body = "<NewRemoteHost></NewRemoteHost><NewExternalPort>$port</NewExternalPort><NewProtocol>$proto</NewProtocol>" +
                "<NewInternalPort>$port</NewInternalPort><NewInternalClient>$me</NewInternalClient><NewEnabled>1</NewEnabled>" +
                "<NewPortMappingDescription>mGBA netplay</NewPortMappingDescription><NewLeaseDuration>3600</NewLeaseDuration>"
            runCatching { soap(control, service, "AddPortMapping", body) }.getOrNull() ?: return null
        }
        val ip = runCatching { soap(control, service, "GetExternalIPAddress", "") }.getOrNull()
        return ip?.let { Regex("<NewExternalIPAddress>([^<]*)</NewExternalIPAddress>").find(it)?.groupValues?.get(1) } ?: ""
    }

    private fun upnpDelete(port: Int) {
        val control = upnpControl ?: return
        val service = upnpService ?: return
        for (proto in listOf("UDP", "TCP")) {
            runCatching { soap(control, service, "DeletePortMapping", "<NewRemoteHost></NewRemoteHost><NewExternalPort>$port</NewExternalPort><NewProtocol>$proto</NewProtocol>") }
        }
    }

    private fun ssdp(): String? {
        val msg = ("M-SEARCH * HTTP/1.1\r\nHOST: 239.255.255.250:1900\r\nMAN: \"ssdp:discover\"\r\nMX: 2\r\n" +
            "ST: urn:schemas-upnp-org:device:InternetGatewayDevice:1\r\n\r\n").toByteArray()
        DatagramSocket().use { s ->
            s.soTimeout = 1500
            val dst = InetSocketAddress("239.255.255.250", 1900)
            repeat(2) { runCatching { s.send(DatagramPacket(msg, msg.size, dst)) } }
            val buf = ByteArray(2048)
            val end = System.currentTimeMillis() + 3000
            while (System.currentTimeMillis() < end) {
                val p = DatagramPacket(buf, buf.size)
                if (runCatching { s.receive(p) }.isFailure) break
                val text = String(buf, 0, p.length)
                Regex("(?im)^location:\\s*(\\S+)").find(text)?.let { return it.groupValues[1] }
            }
        }
        return null
    }

    private fun soap(control: String, service: String, action: String, args: String): String {
        val body = "<?xml version=\"1.0\"?><s:Envelope xmlns:s=\"http://schemas.xmlsoap.org/soap/envelope/\" s:encodingStyle=\"http://schemas.xmlsoap.org/soap/encoding/\">" +
            "<s:Body><u:$action xmlns:u=\"$service\">$args</u:$action></s:Body></s:Envelope>"
        return http(control, body, "\"$service#$action\"")
    }

    private fun http(url: String, body: String?, soapAction: String?): String {
        val c = URL(url).openConnection() as HttpURLConnection
        c.connectTimeout = 2000
        c.readTimeout = 3000
        try {
            if (body != null) {
                c.requestMethod = "POST"
                c.doOutput = true
                c.setRequestProperty("Content-Type", "text/xml; charset=\"utf-8\"")
                soapAction?.let { c.setRequestProperty("SOAPAction", it) }
                c.outputStream.use { it.write(body.toByteArray()) }
            }
            if (c.responseCode !in 200..299) throw java.io.IOException("HTTP " + c.responseCode)
            return c.inputStream.use { it.readBytes().toString(Charsets.UTF_8) }
        } finally {
            c.disconnect()
        }
    }
}
