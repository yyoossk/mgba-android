package com.mgba.emulator

import android.Manifest
import android.annotation.SuppressLint
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothGatt
import android.bluetooth.BluetoothGattCallback
import android.bluetooth.BluetoothGattCharacteristic
import android.bluetooth.BluetoothGattDescriptor
import android.bluetooth.BluetoothManager
import android.bluetooth.BluetoothProfile
import android.bluetooth.le.ScanCallback
import android.bluetooth.le.ScanFilter
import android.bluetooth.le.ScanResult
import android.bluetooth.le.ScanSettings
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.Handler
import android.os.HandlerThread
import android.os.IBinder
import android.os.SystemClock
import androidx.core.content.ContextCompat
import java.util.UUID

/** つながり方の状態 */
enum class Sw2ConnState { CONNECTING, READY, LOST }

/** 設定画面に出すための、1 台分の情報 */
class Sw2ConnInfo(
    val address: String,
    val model: Sw2Model,
    val state: Sw2ConnState,
    val player: Int,
    val pair: Boolean,
    val grip: Sw2Grip,
    val batteryPercent: Int?,
)

/** 見つけた（まだつないでいない）コントローラー */
class Sw2Found(val address: String, val model: Sw2Model, val rssi: Int)

/**
 * Switch 2 コントローラーの Bluetooth LE 接続を管理する（プロセス内に 1 つ）。
 * 流れは仕様の Connection sequence：つなぐ → MTU 247 → サービス発見 → 入力の CCCD →
 * 初期化コマンド 2 つ（500ms あける）。GATT の操作は 1 つずつ順番に行う（同時に投げると黙って落ちるため）。
 * SYNC を押さないと広告が出ない・再接続できないのはコントローラー側の仕様で、UI の文面で知らせる。
 */
object Sw2Pads {
    private const val PREFS = "sw2pads"
    private const val RECONNECT_WINDOW_MS = 120_000L

    private var appContext: Context? = null
    private val worker = HandlerThread("sw2-gatt").apply { start() }
    private val handler = Handler(worker.looper)
    private val mainHandler = Handler(android.os.Looper.getMainLooper())

    private val conns = LinkedHashMap<String, Conn>()
    private val foundMap = LinkedHashMap<String, Sw2Found>()
    @Volatile private var scanning = false
    private var scannerCallback: ScanCallback? = null

    /** 設定画面用：状態が変わったら呼ばれる（メインスレッド） */
    @Volatile var uiListener: (() -> Unit)? = null
    /** ゲーム画面用：ボタン・軸の姿が変わったら呼ばれる（メインスレッド） */
    @Volatile var frameListener: (() -> Unit)? = null
    /** 1P のモーション（加速度 x・y [g]、ジャイロ z [°/s]）。レポートのたびに呼ばれる（BLE のスレッド） */
    @Volatile var motionSink: ((Float, Float, Float) -> Unit)? = null

    private val frames = arrayOfNulls<Sw2Frame>(4)
    private val frameLock = Object()
    /** 前回ゲーム画面へ知らせたときの署名（プレイヤーごとのボタン集合と軸ビット）。文字列化せず構造のまま比べる */
    private var lastSigCodes: Array<Set<Int>?> = arrayOfNulls(4)
    private var lastSigAxis = IntArray(4) { -1 } // -1 = まだ知らせていない（最初の1回は必ず知らせる）

    fun init(context: Context) {
        if (appContext == null) appContext = context.applicationContext
    }

    private fun adapter(): BluetoothAdapter? =
        appContext?.getSystemService(BluetoothManager::class.java)?.adapter

    fun bluetoothOn(): Boolean = adapter()?.isEnabled == true

    fun neededPermissions(): Array<String> =
        if (Build.VERSION.SDK_INT >= 31) arrayOf(Manifest.permission.BLUETOOTH_SCAN, Manifest.permission.BLUETOOTH_CONNECT)
        else arrayOf(Manifest.permission.ACCESS_FINE_LOCATION)

    fun hasPermissions(context: Context): Boolean =
        neededPermissions().all { ContextCompat.checkSelfPermission(context, it) == PackageManager.PERMISSION_GRANTED }

    // ---------- 割り当て（保存） ----------

    private fun prefs() = appContext?.getSharedPreferences(PREFS, CoreSwitch.prefsMode())

    private fun storedPlayer(address: String): Int? =
        prefs()?.let { if (it.contains("player_$address")) runCatching { it.getInt("player_$address", 0) }.getOrNull() else null }

    private fun storedPair(address: String): Boolean? =
        prefs()?.let { if (it.contains("pair_$address")) runCatching { it.getBoolean("pair_$address", false) }.getOrNull() else null }

    private fun storedGrip(address: String): Sw2Grip =
        if (runCatching { prefs()?.getString("grip_$address", null) }.getOrNull() == "vertical") Sw2Grip.VERTICAL else Sw2Grip.SIDEWAYS

    private fun store(address: String, player: Int, pair: Boolean, grip: Sw2Grip) {
        prefs()?.edit()
            ?.putInt("player_$address", player)
            ?.putBoolean("pair_$address", pair)
            ?.putString("grip_$address", if (grip == Sw2Grip.VERTICAL) "vertical" else "sideways")
            ?.apply()
    }

    /** 使われていない一番小さいプレイヤー番号 */
    private fun lowestFreePlayer(except: String?): Int {
        val used = HashSet<Int>()
        for ((addr, c) in conns) if (addr != except) used += c.player
        for (p in 0..3) if (p !in used) return p
        return 0
    }

    // ---------- 探す ----------

    fun isScanning(): Boolean = scanning

    @SuppressLint("MissingPermission")
    fun startScan() {
        val ctx = appContext ?: return
        if (!hasPermissions(ctx) || scanning) return
        val scanner = adapter()?.bluetoothLeScanner ?: return
        foundMap.clear()
        val filter = ScanFilter.Builder()
            .setManufacturerData(0x0553, ByteArray(0), ByteArray(0))
            .build()
        val settings = ScanSettings.Builder().setScanMode(ScanSettings.SCAN_MODE_LOW_LATENCY).build()
        val cb = object : ScanCallback() {
            override fun onScanResult(callbackType: Int, result: ScanResult) {
                val data = result.scanRecord?.getManufacturerSpecificData(0x0553) ?: return
                val advert = Sw2Advert.parse(data) ?: return
                // SYNC を長押しした（相手の MAC が 0 の）広告だけを拾う。近くで遊んでいる他人のものは出さない
                if (!advert.hostZeroed) return
                val address = result.device.address
                synchronized(conns) {
                    val lost = conns[address]
                    if (lost != null && lost.state == Sw2ConnState.LOST) {
                        // 切れていたものが広告を出し直した → つなぎ直す
                        handler.post { lost.connect(auto = false) }
                        return
                    }
                    if (conns.containsKey(address)) return
                }
                val isNew = !foundMap.containsKey(address)
                foundMap[address] = Sw2Found(address, advert.model, result.rssi)
                if (isNew) notifyUi()
            }
        }
        scannerCallback = cb
        runCatching { scanner.startScan(listOf(filter), settings, cb) }
            .onSuccess { scanning = true; notifyUi() }
    }

    @SuppressLint("MissingPermission")
    fun stopScan() {
        val cb = scannerCallback ?: run { scanning = false; return }
        runCatching { adapter()?.bluetoothLeScanner?.stopScan(cb) }
        scannerCallback = null
        scanning = false
        notifyUi()
    }

    fun found(): List<Sw2Found> = synchronized(conns) { foundMap.values.toList() }

    // ---------- つなぐ・切る ----------

    fun connect(address: String, model: Sw2Model) {
        val ctx = appContext ?: return
        if (!hasPermissions(ctx)) return
        synchronized(conns) {
            conns[address]?.let { existing ->
                if (existing.state == Sw2ConnState.LOST) handler.post { existing.connect(auto = false) }
                return
            }
        }
        val conn = Conn(address, model)
        // 初回の割り当て：Pro・GC は空いているプレイヤーへ。Joy-Con は相方がいればペア、無ければ単体（横持ち）
        val sp = storedPlayer(address)
        if (sp == null) {
            if (model.isJoycon) {
                val other = synchronized(conns) { conns.values.firstOrNull { it.model.isJoycon && it.model != model } }
                if (other != null) {
                    conn.player = other.player; conn.pair = true
                    store(address, conn.player, true, Sw2Grip.SIDEWAYS)
                    if (storedPair(other.address) == null) {
                        other.pair = true
                        store(other.address, other.player, true, other.grip)
                    }
                } else {
                    conn.player = lowestFreePlayer(address); conn.pair = false
                    store(address, conn.player, false, Sw2Grip.SIDEWAYS)
                }
            } else {
                conn.player = lowestFreePlayer(address); conn.pair = false
                store(address, conn.player, false, Sw2Grip.VERTICAL)
            }
        } else {
            conn.player = sp
            conn.pair = storedPair(address) == true
        }
        conn.grip = storedGrip(address)
        synchronized(conns) { conns[address] = conn }
        foundMap.remove(address)
        handler.post { conn.connect(auto = false) }
        notifyUi()
    }

    /** ユーザーが明示的に切る（割り当てごと消える） */
    fun disconnect(address: String) {
        val conn = synchronized(conns) { conns.remove(address) } ?: return
        handler.post { conn.closeByUser() }
        prefs()?.edit()?.remove("player_$address")?.remove("pair_$address")?.remove("grip_$address")?.apply()
        recomputeFrames()
        updateService()
        notifyUi()
    }

    fun connections(): List<Sw2ConnInfo> = synchronized(conns) {
        conns.values.map {
            Sw2ConnInfo(it.address, it.model, it.state, it.player, it.pair, it.grip, it.batteryPercent)
        }
    }

    fun setPlayer(address: String, player: Int) {
        val conn = synchronized(conns) { conns[address] } ?: return
        conn.player = player.coerceIn(0, 3)
        store(address, conn.player, conn.pair, conn.grip)
        handler.post { conn.applyLed() }
        recomputeFrames()
        notifyUi()
    }

    fun setPair(address: String, pair: Boolean) {
        val conn = synchronized(conns) { conns[address] } ?: return
        conn.pair = pair
        store(address, conn.player, pair, conn.grip)
        recomputeFrames()
        notifyUi()
    }

    fun setGrip(address: String, grip: Sw2Grip) {
        val conn = synchronized(conns) { conns[address] } ?: return
        conn.grip = grip
        store(address, conn.player, conn.pair, grip)
        recomputeFrames()
        notifyUi()
    }

    // ---------- ゲーム側への受け渡し ----------

    fun frame(player: Int): Sw2Frame? = synchronized(frameLock) { frames[player] }

    fun anyReady(): Boolean = synchronized(conns) { conns.values.any { it.state == Sw2ConnState.READY } }

    @Volatile private var gameRumbleOn = false
    @Volatile private var gameRumbleDuty = 255
    private var rumbleThread: Thread? = null

    /** ゲームの振動（updateRumble から）。duty は 0〜255 */
    fun setGameRumble(on: Boolean, duty: Int) {
        gameRumbleOn = on
        gameRumbleDuty = duty
        // 鳴らせるパッドが無いときはスレッド自体を作らない（作っても対象ゼロで即終了し、
        // ティックごとに生成・破棄を繰り返すだけになる。パッドが来れば次の呼び出しで作られる）
        if (on && anyReady()) {
            synchronized(this) {
                if (rumbleThread == null) {
                    rumbleThread = Thread({ rumbleLoop() }, "sw2-rumble").apply { isDaemon = true; start() }
                }
            }
        }
    }

    private fun rumbleLoop() {
        var wasOn = false
        while (true) {
            val on = gameRumbleOn
            val targets = synchronized(conns) { conns.values.filter { it.state == Sw2ConnState.READY } }
            if (targets.isEmpty()) break
            if (on || wasOn) {
                val amp = Sw2Rumble.ampFromLevel((gameRumbleDuty.coerceIn(0, 255) / 255f) * RUMBLE_STRENGTH)
                for (c in targets) c.sendRumble(if (on) amp else 0, finalStop = !on)
                wasOn = on
                try { Thread.sleep(12) } catch (e: InterruptedException) { break }
            } else {
                // 鳴らしていない間は間隔を空けて待つ（つながっている間はスレッドを生かしておく）
                try { Thread.sleep(60) } catch (e: InterruptedException) { break }
            }
        }
        synchronized(this) { rumbleThread = null }
    }

    private const val RUMBLE_STRENGTH = 0.4f

    // ---------- フレームの合成 ----------

    private fun recomputeFrames() {
        val ready = synchronized(conns) { conns.values.filter { it.state == Sw2ConnState.READY } }
        val next = arrayOfNulls<Sw2Frame>(4)
        val done = HashSet<String>()
        for (c in ready) {
            if (c.address in done) continue
            val contribution: Sw2Frame?
            if (c.model.isJoycon && c.pair) {
                val other = ready.firstOrNull {
                    it.model.isJoycon && it.model != c.model && it.pair
                }
                if (other != null) {
                    val l = if (c.model == Sw2Model.JOYCON_L) c else other
                    val r = if (c.model == Sw2Model.JOYCON_R) c else other
                    val lr = l.lastReport; val rr = r.lastReport
                    contribution = if (lr != null && rr != null) {
                        Sw2Mapping.pairFrame(
                            Sw2Report(lr.packetId, l.heldButtons, lr.paddles, lr.leftStickRawX, lr.leftStickRawY, lr.rightStickRawX, lr.rightStickRawY, lr.batteryMv, lr.accelX, lr.accelY, lr.accelZ, lr.gyroX, lr.gyroY, lr.gyroZ, lr.triggerL, lr.triggerR),
                            Sw2Report(rr.packetId, r.heldButtons, rr.paddles, rr.leftStickRawX, rr.leftStickRawY, rr.rightStickRawX, rr.rightStickRawY, rr.batteryMv, rr.accelX, rr.accelY, rr.accelZ, rr.gyroX, rr.gyroY, rr.gyroZ, rr.triggerL, rr.triggerR),
                            l.calMain, r.calMain,
                        )
                    } else null
                    done += l.address; done += r.address
                    if (contribution != null) mergeInto(next, l.player, contribution)
                    continue
                }
                // 相方がいないペア設定は、単体として出す
                contribution = c.singleFrame()
            } else {
                contribution = c.singleFrame()
            }
            if (contribution != null) mergeInto(next, c.player, contribution)
            done += c.address
        }
        synchronized(frameLock) { for (p in 0..3) frames[p] = next[p] }
        // 署名（ボタンと軸の大まかな向き）が変わったときだけゲーム画面へ知らせる。
        // 署名は文字列にせず、ボタン集合と軸ビットの構造のまま前回と比べる（レポートごとの文字列化を避ける）
        var sigChanged = false
        for (p in 0..3) {
            val f = next[p]
            val axis = if (f == null) 0 else axisBits(f, 0.35f)
            if (f?.codes != lastSigCodes[p] || axis != lastSigAxis[p]) sigChanged = true
            lastSigCodes[p] = f?.codes
            lastSigAxis[p] = axis
        }
        if (sigChanged) {
            mainHandler.post { frameListener?.invoke() }
        }
        // 1P のモーションは毎レポート送る
        next[0]?.let { f ->
            if (f.hasMotion) motionSink?.invoke(f.accelX, f.accelY, f.gyroZ)
        }
    }

    /** スティック→十字のビット（NativeLib のキー並び）。EmulatorActivity と同じ判断を署名用に使う */
    private fun axisBits(f: Sw2Frame, deadzone: Float): Int {
        var k = 0
        val x = f.lx + f.rx; val y = f.ly + f.ry
        if (x < -deadzone) k = k or NativeLib.KEY_LEFT
        if (x > deadzone) k = k or NativeLib.KEY_RIGHT
        if (y > deadzone) k = k or NativeLib.KEY_UP
        if (y < -deadzone) k = k or NativeLib.KEY_DOWN
        if (f.trigL > 0.5f) k = k or 0x10000
        if (f.trigR > 0.5f) k = k or 0x20000
        return k
    }

    private fun mergeInto(next: Array<Sw2Frame?>, player: Int, f: Sw2Frame) {
        val cur = next[player]
        if (cur == null) { next[player] = f; return }
        fun bigger(a: Float, b: Float, c: Float, d: Float): Pair<Float, Float> {
            val ra = a * a + b * b; val rb = c * c + d * d
            return if (ra >= rb) a to b else c to d
        }
        val (lx, ly) = bigger(cur.lx, cur.ly, f.lx, f.ly)
        val (rx, ry) = bigger(cur.rx, cur.ry, f.rx, f.ry)
        next[player] = Sw2Frame(
            cur.codes + f.codes, lx, ly, rx, ry,
            maxOf(cur.trigL, f.trigL), maxOf(cur.trigR, f.trigR),
            if (cur.hasMotion) cur.accelX else f.accelX,
            if (cur.hasMotion) cur.accelY else f.accelY,
            if (cur.hasMotion) cur.accelZ else f.accelZ,
            if (cur.hasMotion) cur.gyroX else f.gyroX,
            if (cur.hasMotion) cur.gyroY else f.gyroY,
            if (cur.hasMotion) cur.gyroZ else f.gyroZ,
            cur.hasMotion || f.hasMotion,
        )
    }

    private fun notifyUi() {
        mainHandler.post { uiListener?.invoke() }
    }

    private fun updateService() {
        val ctx = appContext ?: return
        if (anyReady()) Sw2PadService.start(ctx) else Sw2PadService.stop(ctx)
    }

    // ---------- 1 台分の接続 ----------

    private class Conn(val address: String, val model: Sw2Model) {
        @Volatile var state: Sw2ConnState = Sw2ConnState.CONNECTING
        @Volatile var player: Int = 0
        @Volatile var pair: Boolean = false
        @Volatile var grip: Sw2Grip = Sw2Grip.SIDEWAYS
        @Volatile var batteryPercent: Int? = null

        val calMain = StickCalibrator()
        val calSub = StickCalibrator(if (model == Sw2Model.GAMECUBE) 1000f else 1180f)
        private val trigCalL = GcTriggerCalibrator()
        private val trigCalR = GcTriggerCalibrator()
        private val pressHold = Sw2PressHold()
        private val steadyBattery = Sw2SteadyBattery()

        @Volatile var lastReport: Sw2Report? = null
        @Volatile var heldButtons: Long = 0

        private var gatt: BluetoothGatt? = null
        private var writeChar: BluetoothGattCharacteristic? = null
        private var notifyChar: BluetoothGattCharacteristic? = null
        private var responseChar: BluetoothGattCharacteristic? = null
        private var rumbleChar: BluetoothGattCharacteristic? = null
        @Volatile private var closed = false
        private var lostAt = 0L
        private var rumbleCounter = 0

        // GATT 操作の順番待ち（1 つずつ）
        private sealed class Op {
            class WriteCccd(val char: BluetoothGattCharacteristic) : Op()
            class WriteCmd(val bytes: ByteArray) : Op()
            class Delay(val ms: Long) : Op()
        }
        private val opQueue = ArrayDeque<Op>()
        @Volatile private var opInFlight: String? = null // 実行中の操作のキャラクタリスティック UUID
        private var opWatchdog: Runnable? = null

        fun singleFrame(): Sw2Frame? {
            val r = lastReport ?: return null
            val rep = Sw2Report(r.packetId, heldButtons, r.paddles, r.leftStickRawX, r.leftStickRawY, r.rightStickRawX, r.rightStickRawY, r.batteryMv, r.accelX, r.accelY, r.accelZ, r.gyroX, r.gyroY, r.gyroZ, r.triggerL, r.triggerR)
            return Sw2Mapping.singleFrame(rep, model, grip, calMain, calSub, trigCalL, trigCalR)
        }

        @SuppressLint("MissingPermission")
        fun connect(auto: Boolean) {
            val ctx = appContext ?: return
            runCatching { gatt?.close() }
            gatt = null
            closed = false
            state = Sw2ConnState.CONNECTING
            val device = runCatching { adapter()?.getRemoteDevice(address) }.getOrNull() ?: return
            gatt = runCatching {
                device.connectGatt(ctx, auto, callback, BluetoothDevice.TRANSPORT_LE)
            }.getOrNull()
            notifyUi()
        }

        fun closeByUser() {
            closed = true
            runCatching { gatt?.disconnect() }
            runCatching { gatt?.close() }
            gatt = null
        }

        private val callback = object : BluetoothGattCallback() {
            override fun onConnectionStateChange(g: BluetoothGatt, status: Int, newState: Int) {
                if (g !== gatt) return
                if (newState == BluetoothProfile.STATE_CONNECTED) {
                    runCatching { g.requestMtu(247) }
                } else if (newState == BluetoothProfile.STATE_DISCONNECTED) {
                    onDisconnected()
                }
            }

            override fun onMtuChanged(g: BluetoothGatt, mtu: Int, status: Int) {
                if (g !== gatt) return
                runCatching { g.discoverServices() }
            }

            override fun onServicesDiscovered(g: BluetoothGatt, status: Int) {
                if (g !== gatt) return
                if (status != BluetoothGatt.GATT_SUCCESS) { onDisconnected(); return }
                val inputService = g.services.firstOrNull { it.uuid.toString() == Sw2Uuid.INPUT_SERVICE }
                notifyChar = inputService?.characteristics?.firstOrNull { it.uuid.toString() == Sw2Uuid.INPUT_NOTIFY }
                writeChar = inputService?.characteristics?.firstOrNull { it.uuid.toString() == Sw2Uuid.COMMAND_WRITE }
                // 返事・振動のキャラクタリスティックは別のサービスにあることがあるため全体から探す
                responseChar = g.services.flatMap { it.characteristics }
                    .firstOrNull { it.uuid.toString() == Sw2Uuid.RESPONSE }
                rumbleChar = g.services.flatMap { it.characteristics }
                    .firstOrNull { it.uuid.toString() == Sw2Uuid.rumbleFor(model) }
                val nc = notifyChar
                if (nc == null || writeChar == null) { onDisconnected(); return }
                runCatching { g.setCharacteristicNotification(nc, true) }
                responseChar?.let { runCatching { g.setCharacteristicNotification(it, true) } }
                synchronized(opQueue) {
                    opQueue.addLast(Op.WriteCccd(nc))
                    responseChar?.let { opQueue.addLast(Op.WriteCccd(it)) }
                    opQueue.addLast(Op.Delay(500))
                    opQueue.addLast(Op.WriteCmd(Sw2Commands.initStandard()))
                    opQueue.addLast(Op.Delay(500))
                    opQueue.addLast(Op.WriteCmd(Sw2Commands.initExtended()))
                }
                nextOp()
            }

            override fun onDescriptorWrite(g: BluetoothGatt, descriptor: BluetoothGattDescriptor, status: Int) {
                if (descriptor.uuid.toString() == Sw2Uuid.CCCD) advanceOp(descriptor.characteristic.uuid.toString())
            }

            override fun onCharacteristicWrite(g: BluetoothGatt, characteristic: BluetoothGattCharacteristic, status: Int) {
                advanceOp(characteristic.uuid.toString())
            }

            override fun onCharacteristicChanged(g: BluetoothGatt, characteristic: BluetoothGattCharacteristic) {
                @Suppress("DEPRECATION")
                val value = characteristic.value ?: return
                when (characteristic.uuid.toString()) {
                    Sw2Uuid.INPUT_NOTIFY -> onInputReport(value)
                    Sw2Uuid.RESPONSE -> onResponse(value)
                }
            }

            override fun onCharacteristicChanged(g: BluetoothGatt, characteristic: BluetoothGattCharacteristic, value: ByteArray) {
                when (characteristic.uuid.toString()) {
                    Sw2Uuid.INPUT_NOTIFY -> onInputReport(value)
                    Sw2Uuid.RESPONSE -> onResponse(value)
                }
            }
        }

        private fun onDisconnected() {
            val wasReady = state == Sw2ConnState.READY
            runCatching { gatt?.close() }
            gatt = null
            writeChar = null; notifyChar = null; responseChar = null; rumbleChar = null
            synchronized(opQueue) { opQueue.clear() }
            opInFlight = null
            lastReport = null
            heldButtons = 0
            pressHold.clear()
            steadyBattery.reset()
            batteryPercent = null
            if (closed) return
            state = Sw2ConnState.LOST
            lostAt = SystemClock.uptimeMillis()
            recomputeFrames()
            updateService()
            notifyUi()
            // 2 分間は、広告が出直したら自動でつなぎ直せるよう待ち受ける（仕様の Coming back after a drop）
            if (wasReady) {
                handler.postDelayed({
                    if (!closed && state == Sw2ConnState.LOST &&
                        SystemClock.uptimeMillis() - lostAt < RECONNECT_WINDOW_MS + 5000
                    ) connect(auto = true)
                }, 1000)
            }
        }

        private fun onInputReport(value: ByteArray) {
            val report = Sw2Report.parse(value) ?: return
            lastReport = report
            heldButtons = pressHold.filter(report.buttons, SystemClock.uptimeMillis())
            steadyBattery.add(report.batteryMv)?.let { batteryPercent = it }
            if (state == Sw2ConnState.CONNECTING) {
                state = Sw2ConnState.READY
                runCatching { gatt?.requestConnectionPriority(BluetoothGatt.CONNECTION_PRIORITY_HIGH) }
                applyLed()
                queueSpiReads()
                updateService()
                notifyUi()
            }
            recomputeFrames()
        }

        private fun onResponse(value: ByteArray) {
            if (Sw2Commands.isLedEcho(value)) {
                ledEchoed = true
                return
            }
            // SPI 読みの返事：欲しいフィールドが入っていれば取り出す
            Sw2Spi.extract(value, Sw2Spi.ADDR_GC_MAIN_STICK_CAL, 9)?.let { bytes ->
                Sw2Spi.parseStickCal(bytes)?.let { calMain.applyFactory(it) }
            }
            Sw2Spi.extract(value, Sw2Spi.ADDR_GC_RIGHT_STICK_CAL, 9)?.let { bytes ->
                Sw2Spi.parseStickCal(bytes)?.let { calSub.applyFactory(it) }
            }
            Sw2Spi.extract(value, Sw2Spi.ADDR_GC_TRIGGER_ZERO, 2)?.let { bytes ->
                trigCalL.setFactoryZero(bytes[0].toInt() and 0xFF)
                trigCalR.setFactoryZero(bytes[1].toInt() and 0xFF)
            }
        }

        private fun queueSpiReads() {
            synchronized(opQueue) {
                if (model == Sw2Model.GAMECUBE) {
                    // 工場調整値（スティック 2 本分とトリガーのゼロ）。DeviceInfo のブロックとは別に読む
                    opQueue.addLast(Op.WriteCmd(Sw2Commands.spiRead(Sw2Spi.ADDR_GC_MAIN_STICK_CAL - 8, 0x40)))
                    opQueue.addLast(Op.WriteCmd(Sw2Commands.spiRead(Sw2Spi.ADDR_GC_RIGHT_STICK_CAL - 8, 0x40)))
                    opQueue.addLast(Op.WriteCmd(Sw2Commands.spiRead(Sw2Spi.ADDR_GC_TRIGGER_ZERO - 0x20, 0x40)))
                }
            }
            nextOp()
        }

        // ----- プレイヤー LED（エコーが来るまで最大 5 回、300ms あけて送り直す） -----

        @Volatile private var ledEchoed = false
        private var ledAttempts = 0

        fun applyLed() {
            if (state != Sw2ConnState.READY) return
            ledEchoed = responseChar == null // 返事のチャンネルが無ければ 1 回で終える
            ledAttempts = 0
            sendLed()
        }

        private fun sendLed() {
            if (state != Sw2ConnState.READY || closed) return
            ledAttempts++
            synchronized(opQueue) { opQueue.addLast(Op.WriteCmd(Sw2Commands.playerLed(player))) }
            nextOp()
            // つながった印の振動サンプル（初回だけ）
            if (ledAttempts == 1) {
                synchronized(opQueue) { opQueue.addLast(Op.WriteCmd(Sw2Commands.vibrationSample(0x03))) }
                nextOp()
            }
            if (!ledEchoed && ledAttempts < 5) {
                handler.postDelayed({
                    if (!ledEchoed) sendLed()
                }, 300)
            }
        }

        // ----- 振動 -----

        /** amp は 0〜0x1C4。finalStop のときは止めるための 0 を 1 回送る */
        fun sendRumble(amp: Int, finalStop: Boolean) {
            val rc = rumbleChar ?: return
            val g = gatt ?: return
            val packet = when (model) {
                Sw2Model.GAMECUBE -> {
                    if (amp > 0) Sw2Rumble.gamecubePacket(rumbleCounter, 1)
                    else if (finalStop) Sw2Rumble.gamecubePacket(rumbleCounter, 2)
                    else return
                }
                Sw2Model.PRO -> Sw2Rumble.proPacket(rumbleCounter, amp, amp)
                else -> Sw2Rumble.joyconPacket(rumbleCounter, amp)
            }
            rumbleCounter = (rumbleCounter + 1) and 0xF
            writeRaw(g, rc, packet)
        }

        // ----- GATT 操作キュー -----

        private fun nextOp() {
            val op: Op
            synchronized(opQueue) {
                if (opInFlight != null) return
                if (opQueue.isEmpty()) return
                op = opQueue.removeFirst()
            }
            when (op) {
                is Op.Delay -> {
                    opInFlight = "delay"
                    handler.postDelayed({ opInFlight = null; nextOp() }, op.ms)
                }
                is Op.WriteCccd -> {
                    val g = gatt ?: return
                    val desc = op.char.getDescriptor(UUID.fromString(Sw2Uuid.CCCD))
                    if (desc == null) { nextOp(); return }
                    opInFlight = op.char.uuid.toString()
                    armWatchdog(opInFlight!!)
                    writeDescriptorRaw(g, desc)
                }
                is Op.WriteCmd -> {
                    val g = gatt ?: return
                    val wc = writeChar ?: return
                    opInFlight = wc.uuid.toString()
                    armWatchdog(opInFlight!!)
                    writeRaw(g, wc, op.bytes)
                }
            }
        }

        private fun armWatchdog(uuid: String) {
            opWatchdog?.let { handler.removeCallbacks(it) }
            val r = Runnable {
                if (opInFlight == uuid) { opInFlight = null; nextOp() }
            }
            opWatchdog = r
            handler.postDelayed(r, 900)
        }

        private fun advanceOp(uuid: String) {
            if (opInFlight != uuid) return
            opWatchdog?.let { handler.removeCallbacks(it) }
            opInFlight = null
            // 初期化コマンドが全て流れたら、残りのキュー（SPI 読みなど）も進める
            nextOp()
        }

        @SuppressLint("MissingPermission")
        @Suppress("DEPRECATION")
        private fun writeRaw(g: BluetoothGatt, char: BluetoothGattCharacteristic, bytes: ByteArray) {
            runCatching {
                if (Build.VERSION.SDK_INT >= 33) {
                    g.writeCharacteristic(char, bytes, BluetoothGattCharacteristic.WRITE_TYPE_NO_RESPONSE)
                } else {
                    char.writeType = BluetoothGattCharacteristic.WRITE_TYPE_NO_RESPONSE
                    char.value = bytes
                    g.writeCharacteristic(char)
                }
            }
        }

        @SuppressLint("MissingPermission")
        @Suppress("DEPRECATION")
        private fun writeDescriptorRaw(g: BluetoothGatt, desc: BluetoothGattDescriptor) {
            runCatching {
                if (Build.VERSION.SDK_INT >= 33) {
                    g.writeDescriptor(desc, BluetoothGattDescriptor.ENABLE_NOTIFICATION_VALUE)
                } else {
                    desc.value = BluetoothGattDescriptor.ENABLE_NOTIFICATION_VALUE
                    g.writeDescriptor(desc)
                }
            }
        }
    }
}

/** つながっている間、プロセスが止められないようにするフォアグラウンドサービス（BgPlayService と同じ形） */
open class Sw2PadService : Service() {
    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val nm = getSystemService(NotificationManager::class.java)
        if (nm?.getNotificationChannel(CHANNEL) == null) {
            nm?.createNotificationChannel(NotificationChannel(CHANNEL, getString(R.string.sw2_title), NotificationManager.IMPORTANCE_LOW))
        }
        val back = Intent(this, Sw2PadActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_REORDER_TO_FRONT or Intent.FLAG_ACTIVITY_SINGLE_TOP)
        val pi = PendingIntent.getActivity(this, 0, back, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        val n: Notification = Notification.Builder(this, CHANNEL)
            .setSmallIcon(R.drawable.ic_notification)
            .setContentTitle(getString(R.string.sw2_title))
            .setContentText(getString(R.string.sw2_service_text))
            .setContentIntent(pi)
            .setOngoing(true)
            .build()
        runCatching {
            if (Build.VERSION.SDK_INT >= 29) startForeground(ID, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK)
            else startForeground(ID, n)
        }.onFailure { stopSelf(); return START_NOT_STICKY }
        return START_NOT_STICKY
    }

    companion object {
        const val CHANNEL = "sw2pad"
        const val ID = 2908

        private fun cls(): Class<out Service> =
            if (CoreSwitch.inDevProcess()) Sw2PadDevService::class.java else Sw2PadService::class.java

        fun start(context: Context) {
            runCatching { context.startForegroundService(Intent(context, cls())) }
        }

        fun stop(context: Context) {
            runCatching { context.stopService(Intent(context, Sw2PadService::class.java)) }
            runCatching { context.stopService(Intent(context, Sw2PadDevService::class.java)) }
        }
    }
}

/** 開発版のコア（:devcore のプロセス）用 */
class Sw2PadDevService : Sw2PadService()
