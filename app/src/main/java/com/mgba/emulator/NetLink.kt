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
import org.json.JSONArray
import org.json.JSONObject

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
    const val AUTO = 5      // 同じ Wi-Fi（自動：UDP が届けば UDP、だめなら TCP）
    const val PUNCH = 6     // インターネット（穴あけ：中継サーバーで相手を見つけて直接つなぐ）
    const val ROLLBACK = 7  // 1 本のゲームを 2 人で（ロールバック）
    const val WIFI_AWARE = 8 // 第28弾：Wi-Fi Aware（近くの端末と直接。Android 10 以上）

    /** ネイティブに渡す方式（0 = TCP、1 = UDP、2 = 中継、3 = 自動、4 = 穴あけ） */
    fun transport(method: Int) = when (method) {
        UDP -> 1
        WIFI_AWARE -> 1
        RELAY -> 2
        AUTO -> 3
        PUNCH -> 4
        else -> 0
    }

    /** IP アドレスを入れて入る方式 */
    fun needsIp(method: Int) = method == TCP || method == UDP || method == AUTO || method == ROLLBACK
    /** 中継サーバーのアドレスと部屋番号を使う方式 */
    fun needsRelay(method: Int) = method == RELAY || method == PUNCH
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
    val multiSpec: Boolean = false, // GBA マルチの先回り（実験的）
    val rbDelay: Int = 1,           // ロールバック：入力の遅れ（フレーム）
    val rbShare: Int = RB_SHARE_ALL,           // ロールバック：ボタンの分け方（RB_SHARE_*）
    val rbPlayers: Int = 2,         // ロールバック：何人で遊ぶか（部屋を作る側）
    val rbSpectate: Boolean = false, // ロールバック：入る側が観戦だけする
    val ipv6: Boolean = false,      // IPv6 でもつなぐ
    val rbLink: Boolean = false,    // ロールバック：通信ケーブルでつなぐ（GB・GBC。2 人）
    val rbLinkRom: String = "",     // ロールバック：相手のゲームの ROM（起動の直前に選ぶ）
    val rbDelayAuto: Boolean = true, // ロールバック：入力の遅れを自動で決める
    val friendCode: Long = 0,       // フレンド経由で入る場合の相手のフレンドコード（0 = フレンド経由ではない）
) {
    fun putInto(i: Intent) {
        i.putExtra(EmulatorActivity.EXTRA_NET_MODE, role)
        i.putExtra(EXTRA_METHOD, method)
        i.putExtra(EmulatorActivity.EXTRA_NET_HOST, host)
        i.putExtra(EXTRA_PORT, port)
        i.putExtra(EXTRA_ROOM, room)
        i.putExtra(EXTRA_SPEC, speculate)
        i.putExtra(EXTRA_BT, btAddress)
        i.putExtra(EXTRA_MSPEC, multiSpec)
        i.putExtra(EXTRA_RB_DELAY, rbDelay)
        i.putExtra(EXTRA_RB_SHARE, rbShare)
        i.putExtra(EXTRA_RB_PLAYERS, rbPlayers)
        i.putExtra(EXTRA_RB_SPECTATE, rbSpectate)
        i.putExtra(EXTRA_IPV6, ipv6)
        i.putExtra(EXTRA_RB_LINK, rbLink)
        i.putExtra(EXTRA_RB_LINK_ROM, rbLinkRom)
        i.putExtra(EXTRA_RB_DELAY_AUTO, rbDelayAuto)
        i.putExtra(EXTRA_FRIEND, friendCode)
    }

    /** QR コードに入れる文字（入る側が読み取ると、つなぎ方・アドレスなどがそのまま入る） */
    fun qrText(myIp: String?): String {
        val h = if (NetMethod.needsRelay(method)) host else (myIp ?: host)
        return "mgbanet://join?m=$method&h=${java.net.URLEncoder.encode(h, "UTF-8")}&p=$port&r=$room&d=$rbDelay&s=$rbShare&n=$rbPlayers&v=${if (ipv6) 1 else 0}"
    }

    /** ネイティブ（loadGame）に渡す設定 */
    fun nativeKeys(): Pair<Array<String>, Array<String>> {
        val nativeHost = when {
            method == NetMethod.BLUETOOTH -> "127.0.0.1"
            method == NetMethod.WIFI_DIRECT && role == 1 -> host.ifEmpty { WIFI_DIRECT_OWNER }
            else -> host
        }
        val nativePort = if (method == NetMethod.BLUETOOTH && role == 1) BT_LOCAL_PORT else port
        val v6 = if (ipv6) "1" else "0"
        if (method == NetMethod.ROLLBACK) {
            val m = rbMasks(rbShare, rbPlayers)
            val mode = if (role == 1 && rbSpectate) 2 else role
            return arrayOf("android.rbMode", "android.rbHost", "android.rbPort", "android.rbDelay", "android.rbPlayers",
                "android.rbHostMask", "android.rbGuestMask", "android.rbMask3", "android.rbMask4", "android.netIpv6",
                "android.rbLinkRom", "android.rbDelayAuto") to
                arrayOf(mode.toString(), host, port.toString(), rbDelay.toString(), if (rbLink) "2" else rbPlayers.toString(),
                    m[0].toString(), m[1].toString(), m[2].toString(), m[3].toString(), v6,
                    if (rbLink) rbLinkRom else "", if (rbDelayAuto) "1" else "0")
        }
        return arrayOf("android.netMode", "android.netHost", "android.netPort", "android.netTransport", "android.netRoom", "android.netSpeculate", "android.netMultiSpec", "android.netIpv6") to
            arrayOf(role.toString(), nativeHost, nativePort.toString(), NetMethod.transport(method).toString(), room.toString(), if (speculate) "1" else "0", if (multiSpec) "1" else "0", v6)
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
        const val EXTRA_MSPEC = "netMultiSpec"
        const val EXTRA_RB_DELAY = "rbDelay"
        const val EXTRA_RB_SHARE = "rbShare"
        const val EXTRA_RB_PLAYERS = "rbPlayers"
        const val EXTRA_RB_SPECTATE = "rbSpectate"
        const val EXTRA_IPV6 = "netIpv6"
        const val EXTRA_RB_LINK = "rbLink"
        const val EXTRA_RB_LINK_ROM = "rbLinkRom"
        const val EXTRA_RB_DELAY_AUTO = "rbDelayAuto"
        const val EXTRA_FRIEND = "netFriend"
        const val RB_SHARE_ALL = 0     // 全員が全部のボタン（1 つのコントローラーをみんなで）
        const val RB_SHARE_SPLIT = 1   // ボタンを分ける（2 人・3 人・4 人で分け方が変わる）
        const val RB_SHARE_WATCH = 2   // 1P だけが操作、ほかの人は見るだけ

        private const val DPAD = NativeLib.KEY_UP or NativeLib.KEY_DOWN or NativeLib.KEY_LEFT or NativeLib.KEY_RIGHT

        /** ボタンの分け方 → 1P〜4P が受け持つボタン */
        fun rbMasks(share: Int, players: Int = 2): IntArray = when (share) {
            RB_SHARE_SPLIT -> when (players.coerceIn(2, 4)) {
                // 1P：十字キー・L・R／2P：A・B・START・SELECT
                2 -> intArrayOf(DPAD or NativeLib.KEY_L or NativeLib.KEY_R, NativeLib.KEY_A or NativeLib.KEY_B or NativeLib.KEY_START or NativeLib.KEY_SELECT, 0, 0)
                // 1P：十字キー／2P：A・B／3P：L・R・START・SELECT
                3 -> intArrayOf(DPAD, NativeLib.KEY_A or NativeLib.KEY_B, NativeLib.KEY_L or NativeLib.KEY_R or NativeLib.KEY_START or NativeLib.KEY_SELECT, 0)
                // 1P：十字キー／2P：A・B／3P：L・R／4P：START・SELECT
                else -> intArrayOf(DPAD, NativeLib.KEY_A or NativeLib.KEY_B, NativeLib.KEY_L or NativeLib.KEY_R, NativeLib.KEY_START or NativeLib.KEY_SELECT)
            }
            RB_SHARE_WATCH -> intArrayOf(0x3FF, 0, 0, 0)
            else -> intArrayOf(0x3FF, 0x3FF, 0x3FF, 0x3FF)
        }

        /** QR コードの中身を読む（method, host, port, room, delay, share）。違う形なら null */
        fun parseQr(text: String): RoomInfo? = runCatching {
            val u = android.net.Uri.parse(text)
            if (u.scheme != "mgbanet") return null
            RoomInfo(
                u.getQueryParameter("m")!!.toInt(), u.getQueryParameter("h") ?: "",
                u.getQueryParameter("p")?.toIntOrNull() ?: DEFAULT_PORT, u.getQueryParameter("r")?.toLongOrNull() ?: 0,
                u.getQueryParameter("d")?.toIntOrNull() ?: 1, u.getQueryParameter("s")?.toIntOrNull() ?: 0,
                u.getQueryParameter("n")?.toIntOrNull() ?: 2, u.getQueryParameter("v") == "1",
            )
        }.getOrNull()

        fun from(i: Intent): NetPlan? {
            val role = i.getIntExtra(EmulatorActivity.EXTRA_NET_MODE, -1)
            if (role < 0) return null
            return NetPlan(
                i.getIntExtra(EXTRA_METHOD, NetMethod.TCP), role,
                i.getStringExtra(EmulatorActivity.EXTRA_NET_HOST) ?: "",
                i.getIntExtra(EXTRA_PORT, DEFAULT_PORT), i.getLongExtra(EXTRA_ROOM, 0),
                i.getBooleanExtra(EXTRA_SPEC, true), i.getStringExtra(EXTRA_BT),
                i.getBooleanExtra(EXTRA_MSPEC, false), i.getIntExtra(EXTRA_RB_DELAY, 1), i.getIntExtra(EXTRA_RB_SHARE, 0),
                i.getIntExtra(EXTRA_RB_PLAYERS, 2), i.getBooleanExtra(EXTRA_RB_SPECTATE, false), i.getBooleanExtra(EXTRA_IPV6, false),
                i.getBooleanExtra(EXTRA_RB_LINK, false), i.getStringExtra(EXTRA_RB_LINK_ROM) ?: "", i.getBooleanExtra(EXTRA_RB_DELAY_AUTO, true),
                i.getLongExtra(EXTRA_FRIEND, 0),
            )
        }
    }
}

/** QR コードから読んだ部屋の情報 */
data class RoomInfo(val method: Int, val host: String, val port: Int, val room: Long, val delay: Int, val share: Int, val players: Int = 2, val ipv6: Boolean = false)

/**
 * 最近の中継の部屋（通信プレイの画面で選び直して、そのまま入り直すための履歴）。
 *   対象は「中継サーバーのアドレス＋部屋番号」で部屋を表す方式（RELAY・PUNCH）だけ。
 *   IP 直入れ・Bluetooth・Wi-Fi Direct は相手の選び方が別にあるため対象にしない。
 *   保存は通信プレイの設定と同じ SharedPreferences「net」のキー recentRooms。
 *   フレンドの保存（friends）とは別物（あちらは相手の登録、こちらは入った部屋の履歴）。
 *   ただしフレンド経由で始めた中継の部屋も、始まるときにここへ記録される。
 */
object RecentRooms {
    private const val KEY = "recentRooms"
    const val MAX = 10

    private fun prefs(context: Context) = context.getSharedPreferences("net", Context.MODE_PRIVATE)

    /** 履歴（新しい順）。壊れた保存は空として読む */
    fun list(context: Context): List<NetPlan> = entries(context).map { it.first }

    /** 履歴と記録時刻（ミリ秒）の組（新しい順）。一覧で「いつ」を出すために時刻も一緒に返す */
    fun entries(context: Context): List<Pair<NetPlan, Long>> {
        val raw = runCatching { prefs(context).getString(KEY, null) }.getOrNull() ?: return emptyList()
        return runCatching {
            val arr = JSONArray(raw)
            (0 until arr.length()).map { i ->
                val o = arr.getJSONObject(i)
                NetPlan(
                    o.optInt("m", NetMethod.RELAY), o.optInt("role", 1), o.optString("h"), o.optInt("p", NetPlan.DEFAULT_PORT),
                    o.optLong("room"), o.optBoolean("spec", true), null, o.optBoolean("mspec", false),
                    o.optInt("delay", 1), o.optInt("share", 0), o.optInt("players", 2), o.optBoolean("spectate", false),
                    o.optBoolean("ipv6", false), o.optBoolean("rbLink", false), "", o.optBoolean("delayAuto", true),
                ) to o.optLong("t")
            }.filter { NetMethod.needsRelay(it.first.method) && it.first.room > 0 }
        }.getOrNull() ?: emptyList()
    }

    /**
     * 接続が始まるときに1回だけ呼ぶ。同じサーバー・同じポート・同じ部屋番号の古い記録は
     * 消して先頭に入れ直す（重複させない）。上限を超えた分は古いものから落とす。
     */
    fun record(context: Context, plan: NetPlan) {
        if (!NetMethod.needsRelay(plan.method) || plan.room <= 0) return
        val rest = entries(context).filterNot { it.first.host == plan.host && it.first.port == plan.port && it.first.room == plan.room }
        save(context, (listOf(plan to System.currentTimeMillis()) + rest).take(MAX))
    }

    /** 履歴を1件だけ消す。触るのは履歴のキーだけ */
    fun remove(context: Context, index: Int) {
        val rooms = entries(context).toMutableList()
        if (index !in rooms.indices) return
        rooms.removeAt(index)
        save(context, rooms)
    }

    /** 履歴を消す。触るのは履歴のキーだけ */
    fun clear(context: Context) {
        prefs(context).edit().remove(KEY).apply()
    }

    private fun save(context: Context, rooms: List<Pair<NetPlan, Long>>) {
        val arr = JSONArray()
        rooms.forEach { (p, t) ->
            arr.put(JSONObject().apply {
                put("m", p.method); put("role", p.role); put("h", p.host); put("p", p.port); put("room", p.room)
                put("spec", p.speculate); put("mspec", p.multiSpec); put("delay", p.rbDelay); put("share", p.rbShare)
                put("players", p.rbPlayers); put("spectate", p.rbSpectate); put("ipv6", p.ipv6)
                put("rbLink", p.rbLink); put("delayAuto", p.rbDelayAuto); put("t", t)
            })
        }
        prefs(context).edit().putString(KEY, arr.toString()).apply()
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
        // 接続が始まるときの共通の出口。画面を開いただけでは記録せず、実際に始まる
        // NetPlan が通るときに1回だけ、中継の部屋を履歴へ残す（RecentRooms 側で方式を見る）
        val startPlan: (NetPlan) -> Unit = { plan ->
            RecentRooms.record(activity, plan)
            onPlan(plan)
        }
        val d = activity.resources.displayMetrics.density
        val pad = (16 * d).toInt()
        val root = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(pad, pad / 2, pad, 0)
        }
        fun label(res: Int) = TextView(activity).apply { setText(res); setPadding(0, pad / 2, 0, 0) }

        val methods = listOf(
            NetMethod.AUTO to R.string.net_method_auto,
            NetMethod.TCP to R.string.net_method_tcp,
            NetMethod.UDP to R.string.net_method_udp,
            NetMethod.RELAY to R.string.net_method_relay,
            NetMethod.PUNCH to R.string.net_method_punch,
            NetMethod.WIFI_DIRECT to R.string.net_method_wifidirect,
            NetMethod.WIFI_AWARE to R.string.net_method_aware,
            NetMethod.BLUETOOTH to R.string.net_method_bt,
            NetMethod.ROLLBACK to R.string.net_method_rollback,
        )
        val methodGroup = RadioGroup(activity)
        methods.forEach { (id, res) -> methodGroup.addView(RadioButton(activity).apply { this.id = 1000 + id; setText(res) }) }
        methodGroup.check(1000 + runCatching { prefs.getInt("method", NetMethod.AUTO) }.getOrDefault(NetMethod.AUTO))

        val roleGroup = RadioGroup(activity).apply { orientation = RadioGroup.HORIZONTAL }
        roleGroup.addView(RadioButton(activity).apply { id = 2000; setText(R.string.net_role_host) }, RadioGroup.LayoutParams(0, RadioGroup.LayoutParams.WRAP_CONTENT, 1f)) // 幅を等分（長い言語は折り返す）
        roleGroup.addView(RadioButton(activity).apply { id = 2001; setText(R.string.net_role_join) }, RadioGroup.LayoutParams(0, RadioGroup.LayoutParams.WRAP_CONTENT, 1f))
        roleGroup.check(2000 + runCatching { prefs.getInt("role", 0) }.getOrDefault(0))

        val hostLabel = label(R.string.net_host_label)
        val host = EditText(activity).apply {
            hint = "192.168.0.10"
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_URI
        }
        val portLabel = label(R.string.net_port_label)
        val port = EditText(activity).apply {
            inputType = InputType.TYPE_CLASS_NUMBER
            setText(runCatching { prefs.getInt("port", NetPlan.DEFAULT_PORT) }.getOrDefault(NetPlan.DEFAULT_PORT).toString())
        }
        val roomLabel = label(R.string.net_room_label)
        val room = EditText(activity).apply {
            inputType = InputType.TYPE_CLASS_NUMBER
            hint = "1234"
            setText(runCatching { prefs.getLong("room", 0) }.getOrDefault(0).takeIf { it > 0 }?.toString() ?: "")
        }
        val spec = CheckBox(activity).apply {
            setText(R.string.net_speculate)
            isChecked = runCatching { prefs.getBoolean("speculate", true) }.getOrDefault(true)
        }
        val mspec = CheckBox(activity).apply {
            setText(R.string.net_multi_speculate)
            isChecked = runCatching { prefs.getBoolean("multiSpec", false) }.getOrDefault(false)
        }
        // ロールバック：入力の遅れ・ボタンの分け方
        val delayLabel = label(R.string.rb_delay_label)
        val delay = android.widget.SeekBar(activity).apply { max = 4; progress = runCatching { prefs.getInt("rbDelay", 1) }.getOrDefault(1) }
        delayLabel.text = activity.getString(R.string.rb_delay_value, delay.progress)
        delay.setOnSeekBarChangeListener(object : android.widget.SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(sb: android.widget.SeekBar, p: Int, fromUser: Boolean) { delayLabel.text = activity.getString(R.string.rb_delay_value, p) }
            override fun onStartTrackingTouch(sb: android.widget.SeekBar) {}
            override fun onStopTrackingTouch(sb: android.widget.SeekBar) {}
        })
        val shareLabel = label(R.string.rb_share_label)
        val shareGroup = RadioGroup(activity)
        listOf(R.string.rb_share_all, R.string.rb_share_split, R.string.rb_share_watch).forEachIndexed { i, res ->
            shareGroup.addView(RadioButton(activity).apply { id = 3000 + i; setText(res) })
        }
        shareGroup.check(3000 + runCatching { prefs.getInt("rbShare", 0) }.getOrDefault(0))
        val playersLabel = label(R.string.rb_players_label)
        val playersGroup = RadioGroup(activity).apply { orientation = RadioGroup.HORIZONTAL }
        (2..4).forEach { n -> playersGroup.addView(RadioButton(activity).apply { id = 4000 + n; text = activity.getString(R.string.rb_players_n, n) }, RadioGroup.LayoutParams(0, RadioGroup.LayoutParams.WRAP_CONTENT, 1f)) }
        playersGroup.check(4000 + runCatching { prefs.getInt("rbPlayers", 2) }.getOrDefault(2).coerceIn(2, 4))
        val spectate = CheckBox(activity).apply {
            setText(R.string.rb_spectate)
            isChecked = runCatching { prefs.getBoolean("rbSpectate", false) }.getOrDefault(false)
        }
        val rbLink = CheckBox(activity).apply {
            setText(R.string.rb_link)
            isChecked = runCatching { prefs.getBoolean("rbLink", false) }.getOrDefault(false)
        }
        val rbDelayAuto = CheckBox(activity).apply {
            setText(R.string.rb_delay_auto)
            isChecked = runCatching { prefs.getBoolean("rbDelayAuto", true) }.getOrDefault(true)
        }
        val ipv6 = CheckBox(activity).apply {
            setText(R.string.net_ipv6)
            isChecked = runCatching { prefs.getBoolean("ipv6", false) }.getOrDefault(false)
        }
        val help = TextView(activity).apply { setPadding(0, pad / 2, 0, 0) }
        // QR コード：部屋を作る側は出す、入る側は読み取る
        val qr = android.widget.Button(activity)
        // フレンド（登録した相手の部屋へ入る／自分の部屋を開く）
        val friendsBtn = android.widget.Button(activity).apply { setText(R.string.friend_title) }
        // 最近の部屋（中継で入った・作った部屋の履歴から選び直す）
        val recentBtn = android.widget.Button(activity).apply { setText(R.string.net_recent_title) }

        root.addView(label(R.string.net_method_label))
        root.addView(methodGroup)
        root.addView(roleGroup)
        listOf(hostLabel, host, portLabel, port, roomLabel, room, spec, mspec, delayLabel, delay, rbDelayAuto, rbLink, playersLabel, playersGroup, shareLabel, shareGroup, spectate, ipv6, friendsBtn, recentBtn, qr, help).forEach { root.addView(it) }

        fun method() = methodGroup.checkedRadioButtonId - 1000
        fun role() = roleGroup.checkedRadioButtonId - 2000
        var lastRelay: Boolean? = null
        fun update() {
            val m = method()
            val r = role()
            val relay = NetMethod.needsRelay(m)
            val ip = NetMethod.needsIp(m) && r == 1
            hostLabel.setText(if (relay) R.string.net_relay_label else R.string.net_host_label)
            if (lastRelay != relay) host.setText(runCatching { prefs.getString(if (relay) "relayHost" else "lastHost", "") }.getOrNull() ?: "")
            lastRelay = relay
            listOf(hostLabel, host).forEach { it.visibility = if (relay || ip) View.VISIBLE else View.GONE }
            listOf(portLabel, port).forEach { it.visibility = if (NetMethod.needsIp(m) || relay) View.VISIBLE else View.GONE }
            listOf(roomLabel, room).forEach { it.visibility = if (relay) View.VISIBLE else View.GONE }
            val rb = m == NetMethod.ROLLBACK
            spec.visibility = if (rb) View.GONE else View.VISIBLE
            mspec.visibility = if (rb) View.GONE else View.VISIBLE
            listOf(delayLabel, delay, shareLabel, shareGroup, playersLabel, playersGroup).forEach { it.visibility = if (rb && (it === delayLabel || it === delay || r == 0)) View.VISIBLE else View.GONE }
            spectate.visibility = if (rb && r == 1 && !rbLink.isChecked) View.VISIBLE else View.GONE
            rbLink.visibility = if (rb) View.VISIBLE else View.GONE
            rbDelayAuto.visibility = if (rb) View.VISIBLE else View.GONE
            if (rb && rbLink.isChecked) listOf(playersLabel, playersGroup, shareLabel, shareGroup).forEach { it.visibility = View.GONE }
            ipv6.visibility = if (NetMethod.needsIp(m) || relay) View.VISIBLE else View.GONE
            host.hint = if (relay) activity.getString(R.string.net_relay_hint) else "192.168.0.10"
            qr.visibility = if (NetMethod.needsIp(m) || relay) View.VISIBLE else View.GONE
            qr.setText(if (r == 0) R.string.net_qr_show else R.string.net_qr_scan)
            val helpText = activity.getString(when (m) {
                NetMethod.AUTO -> R.string.net_help_auto
                NetMethod.TCP -> R.string.net_help_tcp
                NetMethod.UDP -> R.string.net_help_udp
                NetMethod.RELAY -> R.string.net_help_relay
                NetMethod.PUNCH -> R.string.net_help_punch
                NetMethod.WIFI_DIRECT -> R.string.net_help_wifidirect
                NetMethod.WIFI_AWARE -> R.string.net_help_aware
                NetMethod.ROLLBACK -> R.string.net_help_rollback
                else -> R.string.net_help_bt
            })
            // 離れた相手向けの方式（中継・穴あけ）の説明には、仮想LANで直接つなぐ方法も続けて出す
            help.text = if (m == NetMethod.RELAY || m == NetMethod.PUNCH)
                helpText + "\n\n" + activity.getString(R.string.net_help_vpn)
            else helpText
        }
        fun currentPlan(): NetPlan {
            val p = port.text.toString().toIntOrNull()?.takeIf { it in 1..65535 } ?: NetPlan.DEFAULT_PORT
            val rm = room.text.toString().toLongOrNull()?.coerceIn(0, 0xFFFFFFFFL) ?: 0
            return NetPlan(method(), role(), host.text.toString().trim(), p, rm, spec.isChecked, null,
                mspec.isChecked, delay.progress, shareGroup.checkedRadioButtonId - 3000,
                (playersGroup.checkedRadioButtonId - 4000).coerceIn(2, 4), spectate.isChecked && !rbLink.isChecked, ipv6.isChecked,
                rbLink.isChecked, "", rbDelayAuto.isChecked)
        }
        qr.setOnClickListener {
            if (role() == 0) {
                val plan = currentPlan()
                QrCode.show(activity, plan.qrText(NetUtil.localIp(plan.ipv6)))
            } else {
                QrCode.scan(activity) { text ->
                    val info = NetPlan.parseQr(text)
                    if (info == null) {
                        android.widget.Toast.makeText(activity, R.string.net_qr_bad, android.widget.Toast.LENGTH_LONG).show()
                        return@scan
                    }
                    methodGroup.check(1000 + info.method)
                    update()
                    host.setText(info.host)
                    port.setText(info.port.toString())
                    if (info.room > 0) room.setText(info.room.toString())
                    delay.progress = info.delay
                    shareGroup.check(3000 + info.share)
                    playersGroup.check(4000 + info.players.coerceIn(2, 4))
                    if (info.ipv6) ipv6.isChecked = true
                }
            }
        }
        methodGroup.setOnCheckedChangeListener { _, _ -> update() }
        rbLink.setOnCheckedChangeListener { _, _ -> update() }
        roleGroup.setOnCheckedChangeListener { _, _ -> update() }
        update()

        val netDialog = PadDialog(activity)
            .setTitle(R.string.net_title)
            .setView(android.widget.ScrollView(activity).apply { addView(root) })
            .setPositiveButton(android.R.string.ok) { _, _ ->
                val base = currentPlan()
                val m = base.method
                val r = base.role
                val h = base.host
                val rm = base.room
                prefs.edit().apply {
                    putInt("method", m)
                    putInt("role", r)
                    putInt("port", base.port)
                    putLong("room", rm)
                    putBoolean("speculate", spec.isChecked)
                    putBoolean("multiSpec", mspec.isChecked)
                    putInt("rbDelay", base.rbDelay)
                    putInt("rbShare", base.rbShare)
                    putInt("rbPlayers", base.rbPlayers)
                    putBoolean("rbSpectate", base.rbSpectate)
                    putBoolean("ipv6", base.ipv6)
                    putBoolean("rbLink", base.rbLink)
                    putBoolean("rbDelayAuto", base.rbDelayAuto)
                    if (NetMethod.needsRelay(m)) putString("relayHost", h) else if (h.isNotEmpty()) putString("lastHost", h)
                }.apply()
                when (m) {
                    NetMethod.TCP, NetMethod.UDP, NetMethod.AUTO, NetMethod.ROLLBACK -> {
                        if (r == 1 && h.isEmpty()) return@setPositiveButton
                        startPlan(base)
                    }
                    NetMethod.RELAY, NetMethod.PUNCH -> {
                        // 候補は、アドレス欄に書かれたもの＋前に使った部屋の履歴にある中継サーバー。
                        // この端末が知っている中継サーバーはこの 2 つだけ（公開の一覧は無い）
                        val history = RecentRooms.list(activity).map { RelayPicker.Candidate(it.host, it.port) }
                        val list = RelayPicker.withHistory(RelayPicker.candidates(h, base.port), history)
                        if (list.isEmpty() || rm == 0L) {
                            android.widget.Toast.makeText(activity, R.string.net_relay_missing, android.widget.Toast.LENGTH_LONG).show()
                            return@setPositiveButton
                        }
                        if (list.size == 1) {
                            // 1 つだけ：速さを測って知らせてから始める（測れなくても、そのまま始める）
                            val only = list[0]
                            RelayPicker.pick(list) { ranked ->
                                Handler(Looper.getMainLooper()).post {
                                    val ms = ranked.firstOrNull()?.ms
                                    if (ms != null) {
                                        android.widget.Toast.makeText(activity, activity.getString(R.string.net_relay_picked, only.host, ms), android.widget.Toast.LENGTH_LONG).show()
                                    } else {
                                        android.widget.Toast.makeText(activity, activity.getString(R.string.relay_unmeasured, only.host), android.widget.Toast.LENGTH_LONG).show()
                                    }
                                    startPlan(base.copy(host = only.host, port = only.port))
                                }
                            }
                            return@setPositiveButton
                        }
                        // いくつも書いてある：いちばん早くつながる中継サーバーを選ぶ
                        android.widget.Toast.makeText(activity, activity.getString(R.string.net_relay_picking, list.size), android.widget.Toast.LENGTH_SHORT).show()
                        RelayPicker.pick(list) { ranked ->
                            Handler(Looper.getMainLooper()).post {
                                val best = ranked.firstOrNull { it.ms != null }
                                if (best == null) {
                                    android.widget.Toast.makeText(activity, R.string.net_relay_none, android.widget.Toast.LENGTH_LONG).show()
                                    return@post
                                }
                                val c = best.candidate
                                android.widget.Toast.makeText(activity, activity.getString(R.string.net_relay_picked, c.host, best.ms), android.widget.Toast.LENGTH_LONG).show()
                                startPlan(base.copy(host = c.host, port = c.port))
                            }
                        }
                    }
                    NetMethod.WIFI_DIRECT -> requestPermissions(WifiDirect.permissions()) { wifiDirect(activity, base, startPlan) }
                    NetMethod.WIFI_AWARE -> requestPermissions(WifiAwareLink.permissions()) { wifiAware(activity, base, startPlan) }
                    NetMethod.BLUETOOTH -> requestPermissions(BluetoothBridge.permissions()) { bluetooth(activity, base, startPlan) }
                }
            }
            .setNegativeButton(android.R.string.cancel, null)
            .create()
        friendsBtn.setOnClickListener { FriendsDialog.show(activity) { plan -> netDialog.dismiss(); startPlan(plan) } }
        recentBtn.setOnClickListener {
            val entries = RecentRooms.entries(activity)
            if (entries.isEmpty()) {
                android.widget.Toast.makeText(activity, R.string.net_recent_empty, android.widget.Toast.LENGTH_SHORT).show()
                return@setOnClickListener
            }
            val fmt = java.text.DateFormat.getDateTimeInstance(java.text.DateFormat.SHORT, java.text.DateFormat.SHORT)
            val labels = entries.map { (plan, time) ->
                val methodName = activity.getString(if (plan.method == NetMethod.PUNCH) R.string.net_short_punch else R.string.net_short_relay)
                val roleName = activity.getString(if (plan.role == 0) R.string.net_role_host else R.string.net_role_join)
                val whenText = if (time > 0) "・" + fmt.format(java.util.Date(time)) else ""
                activity.getString(R.string.net_recent_room, plan.host, plan.port, plan.room) + "（$methodName・$roleName$whenText）"
            }
            lateinit var listDialog: AlertDialog
            listDialog = PadDialog(activity)
                .setTitle(R.string.net_recent_title)
                .setItems(labels.toTypedArray()) { _, which ->
                    // 部屋を選んだら「始める／消す」の選択（フレンド画面と同じ形）。
                    // 始める場合は、保存してある NetPlan をそのまま開始の出口へ渡す
                    // （手で入れて始めたときと全く同じ値になる）
                    val actions = arrayOf(activity.getString(R.string.net_recent_start), activity.getString(R.string.rom_delete))
                    PadDialog(activity)
                        .setTitle(labels[which])
                        .setItems(actions) { _, action ->
                            when (action) {
                                0 -> {
                                    listDialog.dismiss()
                                    netDialog.dismiss()
                                    startPlan(entries[which].first)
                                }
                                1 -> PadDialog(activity)
                                    .setTitle(activity.getString(R.string.net_recent_delete_confirm, labels[which]))
                                    .setPositiveButton(R.string.rom_delete) { _, _ ->
                                        RecentRooms.remove(activity, which)
                                        listDialog.dismiss()
                                        recentBtn.performClick() // 消したあとの一覧を出し直す（空なら空の知らせ）
                                    }
                                    .setNegativeButton(android.R.string.cancel, null)
                                    .show()
                            }
                        }
                        .setNegativeButton(android.R.string.cancel, null)
                        .show()
                }
                .setNeutralButton(R.string.net_recent_clear) { _, _ ->
                    PadDialog(activity)
                        .setMessage(R.string.net_recent_clear_confirm)
                        .setPositiveButton(android.R.string.ok) { _, _ -> RecentRooms.clear(activity) }
                        .setNegativeButton(android.R.string.cancel, null)
                        .show()
                }
                .setNegativeButton(android.R.string.cancel, null)
                .create()
            listDialog.show()
        }
        netDialog.show()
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
        dialog = PadDialog(activity)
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

    /** 第28弾：Wi-Fi Aware でつなぐ（通り道ができてから起動する） */
    private fun wifiAware(activity: androidx.appcompat.app.AppCompatActivity, base: NetPlan, onPlan: (NetPlan) -> Unit) {
        if (!WifiAwareLink.available(activity)) {
            android.widget.Toast.makeText(activity, R.string.aware_unavailable, android.widget.Toast.LENGTH_LONG).show()
            return
        }
        var launched = false
        val wait = PadDialog(activity)
            .setMessage(if (base.role == 0) R.string.aware_waiting else R.string.aware_searching)
            .setNegativeButton(android.R.string.cancel) { _, _ -> if (!launched) WifiAwareLink.close() }
            .create()
        val fail = {
            runCatching { wait.dismiss() }
            if (!launched) android.widget.Toast.makeText(activity, R.string.aware_failed, android.widget.Toast.LENGTH_LONG).show()
        }
        if (base.role == 0) {
            WifiAwareLink.host(activity, NetPlan.DEFAULT_PORT, onReady = {
                if (!launched) {
                    launched = true
                    runCatching { wait.dismiss() }
                    onPlan(base.copy(port = NetPlan.DEFAULT_PORT, ipv6 = true))
                }
            }, onFail = fail)
        } else {
            WifiAwareLink.join(activity, onReady = { host, port ->
                if (!launched) {
                    launched = true
                    runCatching { wait.dismiss() }
                    onPlan(base.copy(host = host, port = port, ipv6 = true))
                }
            }, onFail = fail)
        }
        wait.show()
    }

    @SuppressLint("MissingPermission")
    private fun bluetooth(activity: androidx.appcompat.app.AppCompatActivity, base: NetPlan, onPlan: (NetPlan) -> Unit) {
        if (base.role == 0) {
            onPlan(base.copy(port = NetPlan.DEFAULT_PORT))
            return
        }
        val devices = BluetoothBridge.bonded(activity)
        if (devices.isEmpty()) {
            PadDialog(activity).setMessage(R.string.bt_no_paired).setPositiveButton(android.R.string.ok, null).show()
            return
        }
        PadDialog(activity)
            .setTitle(R.string.bt_choose)
            .setItems(devices.map { (it.name ?: it.address) }.toTypedArray()) { _, which ->
                onPlan(base.copy(port = NetPlan.DEFAULT_PORT, btAddress = devices[which].address))
            }
            .setNegativeButton(android.R.string.cancel, null)
            .show()
    }
}
