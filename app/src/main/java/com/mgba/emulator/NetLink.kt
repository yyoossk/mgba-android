package com.mgba.emulator

import android.Manifest
import android.annotation.SuppressLint
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothManager
import android.bluetooth.BluetoothServerSocket
import android.bluetooth.BluetoothSocket
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.net.wifi.p2p.WifiP2pConfig
import android.net.wifi.p2p.WifiP2pDevice
import android.net.wifi.p2p.WifiP2pInfo
import android.net.wifi.p2p.WifiP2pManager
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.text.InputType
import android.view.View
import android.widget.CheckBox
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.RadioButton
import android.widget.RadioGroup
import android.widget.TextView
import androidx.appcompat.app.AlertDialog
import androidx.core.content.ContextCompat
import java.io.Closeable
import java.io.InputStream
import java.io.OutputStream
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.util.UUID
import kotlin.concurrent.thread

/**
 * 通信プレイのつなぎ方。
 *   ネイティブ側（net.c）は TCP・UDP・中継サーバーの 3 通りだけを知っている。
 *   Wi-Fi Direct は TCP そのもの（相手の IP が 192.168.49.1 になる）。
 *   Bluetooth はアプリの中で「Bluetooth ⇔ このスマホの中の TCP」を橋渡しする。
 */
object NetMethod {
    const val TCP = 0
    const val UDP = 1
    const val RELAY = 2
    const val WIFI_DIRECT = 3
    const val BLUETOOTH = 4

    /** ネイティブに渡す方式（0 = TCP、1 = UDP、2 = 中継） */
    fun transport(method: Int) = when (method) {
        UDP -> 1
        RELAY -> 2
        else -> 0
    }
}

/** 通信プレイの設定（起動時に EmulatorActivity へ渡す） */
data class NetPlan(
    val method: Int,
    val role: Int,          // 0 = 部屋を作る、1 = 入る
    val host: String,       // 入る側：相手の IP（中継サーバーのときはサーバーのアドレス）
    val port: Int,
    val room: Long,         // 中継サーバーの部屋番号
    val speculate: Boolean, // GB の先回り
    val btAddress: String?, // Bluetooth で入るときの相手
) {
    fun putInto(i: Intent) {
        i.putExtra(EmulatorActivity.EXTRA_NET_MODE, role)
        i.putExtra(EXTRA_METHOD, method)
        i.putExtra(EmulatorActivity.EXTRA_NET_HOST, host)
        i.putExtra(EXTRA_PORT, port)
        i.putExtra(EXTRA_ROOM, room)
        i.putExtra(EXTRA_SPEC, speculate)
        i.putExtra(EXTRA_BT, btAddress)
    }

    /** ネイティブ（loadGame）に渡す設定 */
    fun nativeKeys(): Pair<Array<String>, Array<String>> {
        val nativeHost = when {
            method == NetMethod.BLUETOOTH -> "127.0.0.1"
            method == NetMethod.WIFI_DIRECT && role == 1 -> host.ifEmpty { WIFI_DIRECT_OWNER }
            else -> host
        }
        val nativePort = if (method == NetMethod.BLUETOOTH && role == 1) BT_LOCAL_PORT else port
        return arrayOf("android.netMode", "android.netHost", "android.netPort", "android.netTransport", "android.netRoom", "android.netSpeculate") to
            arrayOf(role.toString(), nativeHost, nativePort.toString(), NetMethod.transport(method).toString(), room.toString(), if (speculate) "1" else "0")
    }

    companion object {
        const val EXTRA_METHOD = "netMethod"
        const val EXTRA_PORT = "netPort"
        const val EXTRA_ROOM = "netRoom"
        const val EXTRA_SPEC = "netSpec"
        const val EXTRA_BT = "netBt"
        const val DEFAULT_PORT = 7777
        const val BT_LOCAL_PORT = 17777
        const val WIFI_DIRECT_OWNER = "192.168.49.1"

        fun from(i: Intent): NetPlan? {
            val role = i.getIntExtra(EmulatorActivity.EXTRA_NET_MODE, -1)
            if (role < 0) return null
            return NetPlan(
                i.getIntExtra(EXTRA_METHOD, NetMethod.TCP), role,
                i.getStringExtra(EmulatorActivity.EXTRA_NET_HOST) ?: "",
                i.getIntExtra(EXTRA_PORT, DEFAULT_PORT), i.getLongExtra(EXTRA_ROOM, 0),
                i.getBooleanExtra(EXTRA_SPEC, true), i.getStringExtra(EXTRA_BT),
            )
        }
    }
}

/** 2 本のつながりの間でデータを流し続ける（どちらかが切れたら両方閉じる） */
private fun pump(a: InputStream, b: OutputStream, onEnd: () -> Unit) = thread(isDaemon = true, name = "net-pump") {
    val buf = ByteArray(1024)
    try {
        while (true) {
            val n = a.read(buf)
            if (n < 0) break
            b.write(buf, 0, n)
            b.flush()
        }
    } catch (_: Exception) {
    }
    onEnd()
}

/**
 * Bluetooth の橋渡し。
 *   部屋を作る側：Bluetooth で入ってきた人（3 人まで）を、このスマホの中の部屋（127.0.0.1:7777）につなぐ
 *   入る側　　　：このスマホの中（127.0.0.1:17777）でネイティブを待ち、つながったら相手のスマホへ Bluetooth でつなぐ
 */
class BluetoothBridge(private val context: Context, private val plan: NetPlan, private val log: (String) -> Unit) : Closeable {
    @Volatile private var closed = false
    private val closeables = java.util.concurrent.CopyOnWriteArrayList<Closeable>()

    private fun adapter(): BluetoothAdapter? = context.getSystemService(BluetoothManager::class.java)?.adapter

    @SuppressLint("MissingPermission")
    fun start() {
        val bt = adapter() ?: run { log(context.getString(R.string.bt_unavailable)); return }
        if (plan.role == 0) {
            thread(isDaemon = true, name = "bt-host") {
                val server: BluetoothServerSocket = try {
                    bt.listenUsingInsecureRfcommWithServiceRecord("mGBA link", SERVICE)
                } catch (e: Exception) {
                    log(context.getString(R.string.bt_failed, e.message ?: ""))
                    return@thread
                }
                closeables += server
                while (!closed) {
                    val s: BluetoothSocket = try { server.accept() } catch (_: Exception) { break }
                    log(context.getString(R.string.bt_joined, s.remoteDevice?.name ?: "?"))
                    val local = try { Socket(InetAddress.getLoopbackAddress(), plan.port).apply { tcpNoDelay = true } } catch (_: Exception) { s.close(); continue }
                    link(s, local)
                }
            }
        } else {
            thread(isDaemon = true, name = "bt-join") {
                val server = try {
                    ServerSocket(NetPlan.BT_LOCAL_PORT, 1, InetAddress.getLoopbackAddress())
                } catch (e: Exception) {
                    log(context.getString(R.string.bt_failed, e.message ?: ""))
                    return@thread
                }
                closeables += server
                while (!closed) {
                    val local = try { server.accept().apply { tcpNoDelay = true } } catch (_: Exception) { break }
                    val device: BluetoothDevice? = plan.btAddress?.let { runCatching { bt.getRemoteDevice(it) }.getOrNull() }
                    if (device == null) { local.close(); break }
                    val s = try {
                        bt.cancelDiscovery()
                        device.createInsecureRfcommSocketToServiceRecord(SERVICE).apply { connect() }
                    } catch (_: Exception) {
                        local.close()
                        Thread.sleep(1000)
                        continue
                    }
                    log(context.getString(R.string.bt_connected, device.name ?: "?"))
                    link(s, local)
                }
            }
        }
    }

    private fun link(bt: BluetoothSocket, tcp: Socket) {
        closeables += bt
        closeables += tcp
        val end = {
            runCatching { bt.close() }
            runCatching { tcp.close() }
            Unit
        }
        pump(bt.inputStream, tcp.getOutputStream(), end)
        pump(tcp.getInputStream(), bt.outputStream, end)
    }

    override fun close() {
        closed = true
        closeables.forEach { runCatching { it.close() } }
        closeables.clear()
    }

    companion object {
        val SERVICE: UUID = UUID.fromString("6d474241-2d6c-696e-6b2d-616e64726f69")

        fun permissions(): Array<String> =
            if (Build.VERSION.SDK_INT >= 31) arrayOf(Manifest.permission.BLUETOOTH_CONNECT, Manifest.permission.BLUETOOTH_SCAN)
            else arrayOf(Manifest.permission.BLUETOOTH, Manifest.permission.BLUETOOTH_ADMIN)

        /** ペアリング済みの機器（入る側が相手を選ぶ） */
        @SuppressLint("MissingPermission")
        fun bonded(context: Context): List<BluetoothDevice> =
            runCatching { context.getSystemService(BluetoothManager::class.java)?.adapter?.bondedDevices?.toList() }.getOrNull() ?: emptyList()
    }
}

/** Wi-Fi Direct：部屋を作る側がグループを作り（IP は 192.168.49.1）、入る側が探してつなぐ */
class WifiDirect(private val context: Context) {
    private val manager: WifiP2pManager? = context.getSystemService(WifiP2pManager::class.java)
    private val channel: WifiP2pManager.Channel? = manager?.initialize(context, Looper.getMainLooper(), null)
    private var receiver: BroadcastReceiver? = null

    val available get() = manager != null && channel != null

    @SuppressLint("MissingPermission")
    fun createGroup(done: (Boolean) -> Unit) {
        val m = manager ?: return done(false)
        val c = channel ?: return done(false)
        m.removeGroup(c, object : WifiP2pManager.ActionListener {
            override fun onSuccess() = create()
            override fun onFailure(reason: Int) = create()
            fun create() {
                m.createGroup(c, object : WifiP2pManager.ActionListener {
                    override fun onSuccess() = done(true)
                    override fun onFailure(reason: Int) = done(false)
                })
            }
        })
    }

    /** 近くの機器を探す。見つかるたびに onPeers が呼ばれる */
    @SuppressLint("MissingPermission")
    fun discover(onPeers: (List<WifiP2pDevice>) -> Unit, onConnected: (WifiP2pInfo) -> Unit) {
        val m = manager ?: return
        val c = channel ?: return
        receiver = object : BroadcastReceiver() {
            override fun onReceive(ctx: Context, intent: Intent) {
                when (intent.action) {
                    WifiP2pManager.WIFI_P2P_PEERS_CHANGED_ACTION ->
                        m.requestPeers(c) { list -> onPeers(list.deviceList.toList()) }
                    WifiP2pManager.WIFI_P2P_CONNECTION_CHANGED_ACTION ->
                        m.requestConnectionInfo(c) { info -> if (info != null && info.groupFormed) onConnected(info) }
                }
            }
        }
        val filter = IntentFilter().apply {
            addAction(WifiP2pManager.WIFI_P2P_PEERS_CHANGED_ACTION)
            addAction(WifiP2pManager.WIFI_P2P_CONNECTION_CHANGED_ACTION)
        }
        ContextCompat.registerReceiver(context, receiver, filter, ContextCompat.RECEIVER_NOT_EXPORTED)
        m.discoverPeers(c, null)
    }

    @SuppressLint("MissingPermission")
    fun connect(device: WifiP2pDevice) {
        val m = manager ?: return
        val c = channel ?: return
        val cfg = WifiP2pConfig().apply {
            deviceAddress = device.deviceAddress
            groupOwnerIntent = 0 // 相手（部屋を作った側）がグループの親になる
        }
        m.connect(c, cfg, null)
    }

    fun stopDiscovery() {
        receiver?.let { runCatching { context.unregisterReceiver(it) } }
        receiver = null
        val m = manager ?: return
        val c = channel ?: return
        m.stopPeerDiscovery(c, null)
    }

    fun removeGroup() {
        stopDiscovery()
        val m = manager ?: return
        val c = channel ?: return
        m.removeGroup(c, null)
    }

    companion object {
        fun permissions(): Array<String> =
            if (Build.VERSION.SDK_INT >= 33) arrayOf(Manifest.permission.NEARBY_WIFI_DEVICES)
            else arrayOf(Manifest.permission.ACCESS_FINE_LOCATION)
    }
}

/** 通信プレイの画面（つなぎ方・部屋を作る／入る・相手） */
object NetDialog {
    fun hasPermissions(context: Context, perms: Array<String>) =
        perms.all { ContextCompat.checkSelfPermission(context, it) == PackageManager.PERMISSION_GRANTED }

    /**
     * つなぎ方を選ぶ。決まったら onPlan（Wi-Fi Direct で入るときは、つながってから）。
     * requestPermissions：足りない許可を求め、もらえたら続きを実行する
     */
    fun show(activity: androidx.appcompat.app.AppCompatActivity, requestPermissions: (Array<String>, () -> Unit) -> Unit, onPlan: (NetPlan) -> Unit) {
        val prefs = activity.getSharedPreferences("net", Context.MODE_PRIVATE)
        val d = activity.resources.displayMetrics.density
        val pad = (16 * d).toInt()
        val root = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(pad, pad / 2, pad, 0)
        }
        fun label(res: Int) = TextView(activity).apply { setText(res); setPadding(0, pad / 2, 0, 0) }

        val methods = listOf(
            NetMethod.TCP to R.string.net_method_tcp,
            NetMethod.UDP to R.string.net_method_udp,
            NetMethod.RELAY to R.string.net_method_relay,
            NetMethod.WIFI_DIRECT to R.string.net_method_wifidirect,
            NetMethod.BLUETOOTH to R.string.net_method_bt,
        )
        val methodGroup = RadioGroup(activity)
        methods.forEach { (id, res) -> methodGroup.addView(RadioButton(activity).apply { this.id = 1000 + id; setText(res) }) }
        methodGroup.check(1000 + prefs.getInt("method", NetMethod.TCP))

        val roleGroup = RadioGroup(activity).apply { orientation = RadioGroup.HORIZONTAL }
        roleGroup.addView(RadioButton(activity).apply { id = 2000; setText(R.string.net_role_host) })
        roleGroup.addView(RadioButton(activity).apply { id = 2001; setText(R.string.net_role_join) })
        roleGroup.check(2000 + prefs.getInt("role", 0))

        val hostLabel = label(R.string.net_host_label)
        val host = EditText(activity).apply {
            hint = "192.168.0.10"
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_URI
        }
        val portLabel = label(R.string.net_port_label)
        val port = EditText(activity).apply {
            inputType = InputType.TYPE_CLASS_NUMBER
            setText(prefs.getInt("port", NetPlan.DEFAULT_PORT).toString())
        }
        val roomLabel = label(R.string.net_room_label)
        val room = EditText(activity).apply {
            inputType = InputType.TYPE_CLASS_NUMBER
            hint = "1234"
            setText(prefs.getLong("room", 0).takeIf { it > 0 }?.toString() ?: "")
        }
        val spec = CheckBox(activity).apply {
            setText(R.string.net_speculate)
            isChecked = prefs.getBoolean("speculate", true)
        }
        val help = TextView(activity).apply { setPadding(0, pad / 2, 0, 0) }

        root.addView(label(R.string.net_method_label))
        root.addView(methodGroup)
        root.addView(roleGroup)
        listOf(hostLabel, host, portLabel, port, roomLabel, room, spec, help).forEach { root.addView(it) }

        fun method() = methodGroup.checkedRadioButtonId - 1000
        fun role() = roleGroup.checkedRadioButtonId - 2000
        fun update() {
            val m = method()
            val r = role()
            val relay = m == NetMethod.RELAY
            val ip = (m == NetMethod.TCP || m == NetMethod.UDP) && r == 1
            hostLabel.setText(if (relay) R.string.net_relay_label else R.string.net_host_label)
            host.setText(prefs.getString(if (relay) "relayHost" else "lastHost", ""))
            listOf(hostLabel, host).forEach { it.visibility = if (relay || ip) View.VISIBLE else View.GONE }
            listOf(portLabel, port).forEach { it.visibility = if (m == NetMethod.TCP || m == NetMethod.UDP || relay) View.VISIBLE else View.GONE }
            listOf(roomLabel, room).forEach { it.visibility = if (relay) View.VISIBLE else View.GONE }
            help.setText(when (m) {
                NetMethod.TCP -> R.string.net_help_tcp
                NetMethod.UDP -> R.string.net_help_udp
                NetMethod.RELAY -> R.string.net_help_relay
                NetMethod.WIFI_DIRECT -> R.string.net_help_wifidirect
                else -> R.string.net_help_bt
            })
        }
        methodGroup.setOnCheckedChangeListener { _, _ -> update() }
        roleGroup.setOnCheckedChangeListener { _, _ -> update() }
        update()

        AlertDialog.Builder(activity)
            .setTitle(R.string.net_title)
            .setView(android.widget.ScrollView(activity).apply { addView(root) })
            .setPositiveButton(android.R.string.ok) { _, _ ->
                val m = method()
                val r = role()
                val h = host.text.toString().trim()
                val p = port.text.toString().toIntOrNull()?.takeIf { it in 1..65535 } ?: NetPlan.DEFAULT_PORT
                val rm = room.text.toString().toLongOrNull()?.coerceIn(0, 0xFFFFFFFFL) ?: 0
                prefs.edit().apply {
                    putInt("method", m)
                    putInt("role", r)
                    putInt("port", p)
                    putLong("room", rm)
                    putBoolean("speculate", spec.isChecked)
                    if (m == NetMethod.RELAY) putString("relayHost", h) else if (h.isNotEmpty()) putString("lastHost", h)
                }.apply()
                val base = NetPlan(m, r, h, p, rm, spec.isChecked, null)
                when (m) {
                    NetMethod.TCP, NetMethod.UDP -> {
                        if (r == 1 && h.isEmpty()) return@setPositiveButton
                        onPlan(base)
                    }
                    NetMethod.RELAY -> {
                        if (h.isEmpty() || rm == 0L) {
                            android.widget.Toast.makeText(activity, R.string.net_relay_missing, android.widget.Toast.LENGTH_LONG).show()
                            return@setPositiveButton
                        }
                        onPlan(base)
                    }
                    NetMethod.WIFI_DIRECT -> requestPermissions(WifiDirect.permissions()) { wifiDirect(activity, base, onPlan) }
                    NetMethod.BLUETOOTH -> requestPermissions(BluetoothBridge.permissions()) { bluetooth(activity, base, onPlan) }
                }
            }
            .setNegativeButton(android.R.string.cancel, null)
            .show()
    }

    private fun wifiDirect(activity: androidx.appcompat.app.AppCompatActivity, base: NetPlan, onPlan: (NetPlan) -> Unit) {
        val wd = WifiDirect(activity)
        if (!wd.available) {
            android.widget.Toast.makeText(activity, R.string.wd_unavailable, android.widget.Toast.LENGTH_LONG).show()
            return
        }
        if (base.role == 0) {
            wd.createGroup { ok ->
                if (ok) onPlan(base.copy(port = NetPlan.DEFAULT_PORT))
                else android.widget.Toast.makeText(activity, R.string.wd_failed, android.widget.Toast.LENGTH_LONG).show()
            }
            return
        }
        // 入る側：見つかった機器から選ぶ → つながったら起動
        val names = ArrayList<WifiP2pDevice>()
        val adapter = android.widget.ArrayAdapter<String>(activity, android.R.layout.simple_list_item_1)
        var launched = false
        lateinit var dialog: AlertDialog
        dialog = AlertDialog.Builder(activity)
            .setTitle(R.string.wd_searching)
            .setAdapter(adapter) { _, which ->
                names.getOrNull(which)?.let { wd.connect(it) }
                android.widget.Toast.makeText(activity, R.string.wd_connecting, android.widget.Toast.LENGTH_LONG).show()
            }
            .setNegativeButton(android.R.string.cancel) { _, _ -> wd.stopDiscovery() }
            .create()
        wd.discover(onPeers = { peers ->
            names.clear()
            names.addAll(peers)
            adapter.clear()
            adapter.addAll(peers.map { it.deviceName.ifEmpty { it.deviceAddress } })
        }, onConnected = { info ->
            if (!launched) {
                launched = true
                val owner = info.groupOwnerAddress?.hostAddress ?: NetPlan.WIFI_DIRECT_OWNER
                Handler(Looper.getMainLooper()).post {
                    runCatching { dialog.dismiss() }
                    wd.stopDiscovery()
                    onPlan(base.copy(host = owner, port = NetPlan.DEFAULT_PORT))
                }
            }
        })
        dialog.show()
    }

    @SuppressLint("MissingPermission")
    private fun bluetooth(activity: androidx.appcompat.app.AppCompatActivity, base: NetPlan, onPlan: (NetPlan) -> Unit) {
        if (base.role == 0) {
            onPlan(base.copy(port = NetPlan.DEFAULT_PORT))
            return
        }
        val devices = BluetoothBridge.bonded(activity)
        if (devices.isEmpty()) {
            AlertDialog.Builder(activity).setMessage(R.string.bt_no_paired).setPositiveButton(android.R.string.ok, null).show()
            return
        }
        AlertDialog.Builder(activity)
            .setTitle(R.string.bt_choose)
            .setItems(devices.map { (it.name ?: it.address) }.toTypedArray()) { _, which ->
                onPlan(base.copy(port = NetPlan.DEFAULT_PORT, btAddress = devices[which].address))
            }
            .setNegativeButton(android.R.string.cancel, null)
            .show()
    }
}
