package com.mgba.emulator

import android.Manifest
import android.annotation.SuppressLint
import android.app.PendingIntent
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothGatt
import android.bluetooth.BluetoothGattCallback
import android.bluetooth.BluetoothManager
import android.bluetooth.BluetoothProfile
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.hardware.usb.UsbConstants
import android.hardware.usb.UsbDevice
import android.hardware.usb.UsbDeviceConnection
import android.hardware.usb.UsbEndpoint
import android.hardware.usb.UsbInterface
import android.hardware.usb.UsbManager
import android.os.Build
import android.view.InputDevice
import androidx.core.content.ContextCompat
import kotlin.concurrent.thread

/**
 * Bluetooth LE のゲームパッド（Xbox ワイヤレスコントローラーの新しいものなど）：
 * つながりの間隔を短くしてもらう（入力が早く届く）。
 * Android にはゲームパッドの受け取り間隔を直接変える方法がないので、同じ機器にアプリからも BLE でつなぎ、
 * 「速い間隔にしてほしい」と頼む（つながりの間隔は機器ごとに 1 つなので、入力にも効く）。
 * 昔ながらの Bluetooth（DUALSHOCK 4・Switch の Pro コントローラーなど）には、この方法は効かない。
 */
class BtLatency(private val context: Context) {
    private val gatts = ArrayList<BluetoothGatt>()

    fun hasPermission() = Build.VERSION.SDK_INT < 31 ||
        ContextCompat.checkSelfPermission(context, Manifest.permission.BLUETOOTH_CONNECT) == PackageManager.PERMISSION_GRANTED

    @SuppressLint("MissingPermission")
    fun start(log: (String) -> Unit) {
        if (!hasPermission()) return
        val adapter = context.getSystemService(BluetoothManager::class.java)?.adapter ?: return
        val padNames = ArrayList<String>()
        for (id in InputDevice.getDeviceIds()) {
            val dev: InputDevice = InputDevice.getDevice(id) ?: continue
            if (!dev.isVirtual && (dev.sources and InputDevice.SOURCE_GAMEPAD) == InputDevice.SOURCE_GAMEPAD) padNames += dev.name
        }
        if (padNames.isEmpty()) return
        val devices = runCatching { adapter.bondedDevices }.getOrNull() ?: return
        for (d in devices) {
            val type = runCatching { d.type }.getOrDefault(BluetoothDevice.DEVICE_TYPE_UNKNOWN)
            if (type != BluetoothDevice.DEVICE_TYPE_LE && type != BluetoothDevice.DEVICE_TYPE_DUAL) continue
            val name = runCatching { d.name }.getOrNull() ?: continue
            if (padNames.none { p: String -> p.contains(name, ignoreCase = true) || name.contains(p, ignoreCase = true) }) continue
            val g = runCatching {
                d.connectGatt(context, false, object : BluetoothGattCallback() {
                    override fun onConnectionStateChange(gatt: BluetoothGatt, status: Int, newState: Int) {
                        if (newState == BluetoothProfile.STATE_CONNECTED) {
                            val ok = gatt.requestConnectionPriority(BluetoothGatt.CONNECTION_PRIORITY_HIGH)
                            if (ok) log(name)
                        }
                    }
                }, BluetoothDevice.TRANSPORT_LE)
            }.getOrNull()
            if (g != null) gatts += g
        }
    }

    @SuppressLint("MissingPermission")
    fun stop() {
        for (g in gatts) runCatching { g.disconnect(); g.close() }
        gatts.clear()
    }
}

/**
 * USB のゲームパッドを直接読む（Android の入力の仕組みを通さない。設定でオンのとき）。
 * Xbox 360 形式（XInput）と、一般的な USB HID のゲームパッド（ボタン・ハットスイッチ・X/Y 軸）に対応。
 */
/** onKeys には（ゲームのボタン, 連射のボタン＝X・Y で押している A・B）を渡す */
class UsbPad(private val context: Context, private val onKeys: (Int, Int) -> Unit, private val log: (String) -> Unit) {
    private val usb = context.getSystemService(UsbManager::class.java)
    @Volatile private var running = false
    /** 開始のたびに増える番号。止めてすぐ始め直したとき、前の読み取りスレッドが新しいつもりで回り続けないように */
    @Volatile private var session = 0
    private var conn: UsbDeviceConnection? = null
    private var claimed: UsbInterface? = null
    private var receiver: BroadcastReceiver? = null

    companion object {
        private const val ACTION_PERMISSION = "com.mgba.emulator.USB_PAD_PERMISSION"
    }

    private fun padInterface(d: UsbDevice): UsbInterface? {
        for (i in 0 until d.interfaceCount) {
            val itf = d.getInterface(i)
            val xinput = itf.interfaceClass == 0xFF && itf.interfaceSubclass == 0x5D && itf.interfaceProtocol == 0x01
            val hid = itf.interfaceClass == UsbConstants.USB_CLASS_HID
            if ((xinput || hid) && inEndpoint(itf) != null) return itf
        }
        return null
    }

    private fun inEndpoint(itf: UsbInterface): UsbEndpoint? =
        (0 until itf.endpointCount).map { itf.getEndpoint(it) }
            .firstOrNull { it.type == UsbConstants.USB_ENDPOINT_XFER_INT && it.direction == UsbConstants.USB_DIR_IN }

    fun start() {
        val m = usb ?: return
        val dev = m.deviceList.values.firstOrNull { padInterface(it) != null } ?: return
        if (m.hasPermission(dev)) {
            open(dev)
            return
        }
        // 前の受け口が残っていたら先に外す（残ったままだと、許可の通知のたびに開き直してしまう）
        receiver?.let { runCatching { context.unregisterReceiver(it) } }
        receiver = null
        val r = object : BroadcastReceiver() {
            override fun onReceive(c: Context, i: Intent) {
                // 一度きり：受けたら自分を外す（許可のあとも登録されたままだと、後の通知で二重に開く）
                runCatching { context.unregisterReceiver(this) }
                if (receiver === this) receiver = null
                if (i.getBooleanExtra(UsbManager.EXTRA_PERMISSION_GRANTED, false)) open(dev)
            }
        }
        receiver = r
        ContextCompat.registerReceiver(context, r, IntentFilter(ACTION_PERMISSION), ContextCompat.RECEIVER_NOT_EXPORTED)
        val pi = PendingIntent.getBroadcast(context, 0, Intent(ACTION_PERMISSION).setPackage(context.packageName),
            PendingIntent.FLAG_MUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        m.requestPermission(dev, pi)
    }

    private fun open(dev: UsbDevice) {
        val m = usb ?: return
        val itf = padInterface(dev) ?: return
        val ep = inEndpoint(itf) ?: return
        // 止めるのを挟まずに開き直したとき、前のつながりが残らないように先に終わらせる
        // （番号を先に進めて、前の読み取りスレッドが確実に終わるようにする）
        session++
        runCatching { claimed?.let { conn?.releaseInterface(it) } }
        runCatching { conn?.close() }
        conn = null
        claimed = null
        val c = m.openDevice(dev) ?: return
        // カーネルのドライバーから外して、このアプリが直接読む（使い終わったら Android に返る）
        if (!c.claimInterface(itf, true)) {
            c.close()
            return
        }
        conn = c
        claimed = itf
        val xinput = itf.interfaceClass == 0xFF
        val parser = if (xinput) null else HidParser.fromDescriptor(readHidDescriptor(c, itf))
        log(dev.productName ?: dev.deviceName)
        running = true
        val mySession = ++session
        thread(name = "usb-pad", isDaemon = true, priority = Thread.MAX_PRIORITY) {
            val buf = ByteArray(maxOf(64, ep.maxPacketSize))
            var last = -1
            while (running && mySession == session) {
                val n = c.bulkTransfer(ep, buf, buf.size, 100)
                if (n <= 0) continue
                val (k, t) = if (xinput) parseXInput(buf, n) else parser?.keys(buf, n) ?: (0 to 0)
                val packed = k or (t shl 16)
                if (packed != last) {
                    last = packed
                    onKeys(k, t)
                }
            }
        }
    }

    private fun readHidDescriptor(c: UsbDeviceConnection, itf: UsbInterface): ByteArray {
        val buf = ByteArray(1024)
        // GET_DESCRIPTOR（レポート記述子）
        val n = c.controlTransfer(0x81, 0x06, 0x2200, itf.id, buf, buf.size, 500)
        return if (n > 0) buf.copyOf(n) else ByteArray(0)
    }

    /** Xbox 360 形式のレポート。（ゲームのボタン, 連射のボタン） */
    private fun parseXInput(b: ByteArray, n: Int): Pair<Int, Int> {
        if (n < 14 || b[0].toInt() != 0x00) return 0 to 0
        val b2 = b[2].toInt() and 0xFF
        val b3 = b[3].toInt() and 0xFF
        var k = 0
        var t = 0
        if (b2 and 0x01 != 0) k = k or NativeLib.KEY_UP
        if (b2 and 0x02 != 0) k = k or NativeLib.KEY_DOWN
        if (b2 and 0x04 != 0) k = k or NativeLib.KEY_LEFT
        if (b2 and 0x08 != 0) k = k or NativeLib.KEY_RIGHT
        if (b2 and 0x10 != 0) k = k or NativeLib.KEY_START
        if (b2 and 0x20 != 0) k = k or NativeLib.KEY_SELECT
        if (b3 and 0x01 != 0) k = k or NativeLib.KEY_L
        if (b3 and 0x02 != 0) k = k or NativeLib.KEY_R
        if (b3 and 0x10 != 0) k = k or NativeLib.KEY_A
        if (b3 and 0x20 != 0) k = k or NativeLib.KEY_B
        if (b3 and 0x40 != 0) t = t or NativeLib.KEY_A // X ボタン ＝ A の連射（前は読んでいなかった。v1.16.10）
        if (b3 and 0x80 != 0) t = t or NativeLib.KEY_B // Y ボタン ＝ B の連射
        val lx = ((b[6].toInt() and 0xFF) or (b[7].toInt() shl 8)).toShort().toInt()
        val ly = ((b[8].toInt() and 0xFF) or (b[9].toInt() shl 8)).toShort().toInt()
        val dz = 12000
        if (lx < -dz) k = k or NativeLib.KEY_LEFT
        if (lx > dz) k = k or NativeLib.KEY_RIGHT
        if (ly > dz) k = k or NativeLib.KEY_UP
        if (ly < -dz) k = k or NativeLib.KEY_DOWN
        return k to t
    }

    fun stop() {
        running = false
        session++
        runCatching { claimed?.let { conn?.releaseInterface(it) } }
        runCatching { conn?.close() }
        conn = null
        claimed = null
        receiver?.let { runCatching { context.unregisterReceiver(it) } }
        receiver = null
    }
}

/**
 * USB HID のレポート記述子を読んで、ボタン・ハットスイッチ・X/Y 軸の場所を覚える（ゲームパッドで使う分だけ）。
 */
class HidParser private constructor(private val fields: List<Field>) {
    class Field(val reportId: Int, val bitPos: Int, val bits: Int, val usagePage: Int, val usage: Int, val logMin: Int, val logMax: Int)

    companion object {
        fun fromDescriptor(d: ByteArray): HidParser {
            val out = ArrayList<Field>()
            var usagePage = 0
            var logMin = 0
            var logMax = 0
            var reportSize = 0
            var reportCount = 0
            var reportId = 0
            val usages = ArrayList<Int>()
            var usageMin = -1
            var usageMax = -1
            val bitPos = HashMap<Int, Int>()
            var i = 0
            while (i < d.size) {
                val prefix = d[i].toInt() and 0xFF
                if (prefix == 0xFE) { // 長い項目は飛ばす
                    if (i + 1 >= d.size) break
                    i += 3 + (d[i + 1].toInt() and 0xFF)
                    continue
                }
                val size = when (prefix and 3) { 3 -> 4; else -> prefix and 3 }
                var v = 0
                for (j in 0 until size) if (i + 1 + j < d.size) v = v or ((d[i + 1 + j].toInt() and 0xFF) shl (8 * j))
                val signed = when (size) { 1 -> v.toByte().toInt(); 2 -> v.toShort().toInt(); else -> v }
                val tag = prefix and 0xFC
                when (tag) {
                    0x04 -> usagePage = v
                    0x14 -> logMin = signed
                    0x24 -> logMax = if (logMin < 0) signed else v
                    0x74 -> reportSize = v
                    0x94 -> reportCount = v
                    0x84 -> reportId = v
                    0x08 -> usages += if (size == 4) v and 0xFFFF else v
                    0x18 -> usageMin = v
                    0x28 -> usageMax = v
                    0x80 -> { // Input
                        val pos = bitPos[reportId] ?: 0
                        val constant = v and 1 != 0
                        // 壊れた機器の記述子で、数だけ大きい宣言に付き合わない（本物のパッドはせいぜい数十個）
                        if (reportCount < 0 || reportCount > 256 || reportSize < 0 || reportSize > 64 || out.size > 1024) {
                            bitPos[reportId] = pos + maxOf(0, reportCount) * maxOf(0, reportSize)
                            usages.clear(); usageMin = -1; usageMax = -1
                            i += 1 + size
                            continue
                        }
                        for (n in 0 until reportCount) {
                            val usage = when {
                                usages.isNotEmpty() -> usages[minOf(n, usages.size - 1)]
                                usageMin >= 0 -> usageMin + n
                                else -> 0
                            }
                            if (!constant && (usageMax < 0 || usage <= usageMax || usages.isNotEmpty())) {
                                out += Field(reportId, pos + n * reportSize, reportSize, usagePage, usage, logMin, logMax)
                            }
                        }
                        bitPos[reportId] = pos + reportCount * reportSize
                        usages.clear(); usageMin = -1; usageMax = -1
                    }
                    0xA0, 0xC0, 0x90, 0xB0 -> { usages.clear(); usageMin = -1; usageMax = -1 }
                }
                i += 1 + size
            }
            return HidParser(out)
        }
    }

    private fun read(b: ByteArray, n: Int, offsetBytes: Int, f: Field): Int {
        var v = 0
        for (k in 0 until f.bits) {
            val bit = f.bitPos + k
            val idx = offsetBytes + bit / 8
            if (idx >= n) return 0
            if ((b[idx].toInt() shr (bit % 8)) and 1 != 0) v = v or (1 shl k)
        }
        return v
    }

    /** （ゲームのボタン, 連射のボタン） */
    fun keys(b: ByteArray, n: Int): Pair<Int, Int> {
        val hasIds = fields.any { it.reportId != 0 }
        val id = if (hasIds) b[0].toInt() and 0xFF else 0
        val off = if (hasIds) 1 else 0
        var k = 0
        var t = 0
        for (f in fields) {
            if (f.reportId != id) continue
            val v = read(b, n, off, f)
            when {
                f.usagePage == 0x09 && v != 0 -> when (f.usage) { // ボタン（よくある並び：1＝B・2＝A・3＝Y・4＝X の場所）
                    1 -> k = k or NativeLib.KEY_B
                    2 -> k = k or NativeLib.KEY_A
                    3 -> t = t or NativeLib.KEY_B // Y の場所 ＝ B の連射（前はふつうの B にしていた。v1.16.10）
                    4 -> t = t or NativeLib.KEY_A // X の場所 ＝ A の連射（前はふつうの A にしていた）
                    5 -> k = k or NativeLib.KEY_L
                    6 -> k = k or NativeLib.KEY_R
                    7 -> k = k or NativeLib.KEY_L
                    8 -> k = k or NativeLib.KEY_R
                    9 -> k = k or NativeLib.KEY_SELECT
                    10 -> k = k or NativeLib.KEY_START
                    else -> Unit
                }
                f.usagePage == 0x01 && f.usage == 0x39 -> { // ハットスイッチ（0〜7、それ以外は離している）
                    val h = v - f.logMin
                    if (h in 0..7) {
                        if (h == 7 || h == 0 || h == 1) k = k or NativeLib.KEY_UP
                        if (h in 1..3) k = k or NativeLib.KEY_RIGHT
                        if (h in 3..5) k = k or NativeLib.KEY_DOWN
                        if (h in 5..7) k = k or NativeLib.KEY_LEFT
                    }
                }
                f.usagePage == 0x01 && (f.usage == 0x30 || f.usage == 0x31) -> { // X・Y 軸
                    val sv = if (f.logMin < 0 && v >= (1 shl (f.bits - 1))) v - (1 shl f.bits) else v
                    val mid = (f.logMin + f.logMax) / 2.0
                    val half = (f.logMax - f.logMin) / 2.0
                    if (half > 0) {
                        val x = (sv - mid) / half
                        if (f.usage == 0x30) { if (x < -0.5) k = k or NativeLib.KEY_LEFT; if (x > 0.5) k = k or NativeLib.KEY_RIGHT }
                        else { if (x < -0.5) k = k or NativeLib.KEY_UP; if (x > 0.5) k = k or NativeLib.KEY_DOWN }
                    }
                }
            }
        }
        return k to t
    }
}
