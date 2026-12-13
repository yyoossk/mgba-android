package com.mgba.emulator

import kotlin.math.sqrt

/**
 * Nintendo Switch 2 のコントローラー（Joy-Con 2・Switch 2 Pro コントローラー・NSO ゲームキューブ
 * コントローラー）が話す独自 Bluetooth LE プロトコルの、仕様だけを写した純粋なロジック。
 * 仕様はコミュニティが解析して公開したドキュメント（Joycon2Android の docs/protocol.md）に基づく。
 * このファイルは Android に依存しない（ホストでテストできる）。
 *
 * 対象は「共通チャンネル」（入力サービス ab7de9be-…）で話す純正コントローラー。
 * 側チャンネルだけを話す互換コントローラー（いわゆる console protocol）は対象外。
 */

/** コントローラーの種類。広告のプロダクト ID で見分ける */
enum class Sw2Model(val productId: Int) {
    JOYCON_L(0x2067),
    JOYCON_R(0x2066),
    PRO(0x2069),
    GAMECUBE(0x2073);

    val isJoycon: Boolean get() = this == JOYCON_L || this == JOYCON_R

    companion object {
        fun fromProductId(id: Int): Sw2Model? = values().firstOrNull { it.productId == id }
    }
}

/** 広告（アドバタイズ）の解析結果 */
class Sw2Advert(val model: Sw2Model, val hostZeroed: Boolean) {
    companion object {
        /**
         * 製造者データ（Nintendo = 0x0553）を読む。
         * バイト [5..6] がプロダクト ID（リトルエンディアン）、[10..15] が結ばれた相手の MAC で、
         * SYNC を長押ししたときだけ 0 になる（＝探しているときに拾ってよい広告）。
         */
        fun parse(manufacturerData: ByteArray?): Sw2Advert? {
            val d = manufacturerData ?: return null
            if (d.size < 16) return null
            val pid = (d[5].toInt() and 0xFF) or ((d[6].toInt() and 0xFF) shl 8)
            val model = Sw2Model.fromProductId(pid) ?: return null
            var zero = true
            for (i in 10..15) if (d[i].toInt() != 0) { zero = false; break }
            return Sw2Advert(model, zero)
        }
    }
}

/** ボタンのビット（パケットのオフセット 0x03 の uint32） */
object Sw2Buttons {
    const val A = 0x00000800L
    const val B = 0x00000400L
    const val X = 0x00000200L
    const val Y = 0x00000100L
    const val SR_R = 0x00001000L
    const val SL_R = 0x00002000L
    const val R = 0x00004000L
    const val ZR = 0x00008000L
    const val MINUS = 0x00010000L
    const val PLUS = 0x00020000L
    const val RS = 0x00040000L
    const val LS = 0x00080000L
    const val HOME = 0x00100000L
    const val CAPTURE = 0x00200000L
    const val CHAT = 0x00400000L
    const val DPAD_DOWN = 0x01000000L
    const val DPAD_UP = 0x02000000L
    const val DPAD_RIGHT = 0x04000000L
    const val DPAD_LEFT = 0x08000000L
    const val SR_L = 0x10000000L
    const val SL_L = 0x20000000L
    const val L = 0x40000000L
    const val ZL = 0x80000000L

    /** ペアにしたとき左の Joy-Con が受け持つビット */
    const val LEFT_HALF: Long = ZL or L or SL_L or SR_L or
        DPAD_DOWN or DPAD_UP or DPAD_RIGHT or DPAD_LEFT or LS or MINUS or CAPTURE

    /** ペアにしたとき右の Joy-Con が受け持つビット */
    const val RIGHT_HALF: Long = A or B or X or Y or R or ZR or SL_R or SR_R or
        RS or PLUS or HOME or CHAT
}

/** GATT の UUID（仕様の Identifiers） */
object Sw2Uuid {
    const val INPUT_SERVICE = "ab7de9be-89fe-49ad-828f-118f09df7fd0"
    const val INPUT_NOTIFY = "ab7de9be-89fe-49ad-828f-118f09df7fd2"
    const val COMMAND_WRITE = "649d4ac9-8eb7-4e6c-af44-1ea54fe5f005"
    /** コマンドへの返事（SPI 読み・LED のエコー）。共通チャンネルに無い機種もあるため、無ければ使わない */
    const val RESPONSE = "c765a961-d9d8-4d36-a20a-5315b111836a"
    const val CCCD = "00002902-0000-1000-8000-00805f9b34fb"
    const val RUMBLE_JOYCON_L = "289326cb-a471-485d-a8f4-240c14f18241"
    const val RUMBLE_JOYCON_R = "fa19b0fb-cd1f-46a7-84a1-bbb09e00c149"
    const val RUMBLE_PRO = "cc483f51-9258-427d-a939-630c31f72b05"
    const val RUMBLE_GAMECUBE = "3f8fb670-ab25-45bf-b540-38c72834d064"

    fun rumbleFor(model: Sw2Model): String = when (model) {
        Sw2Model.JOYCON_L -> RUMBLE_JOYCON_L
        Sw2Model.JOYCON_R -> RUMBLE_JOYCON_R
        Sw2Model.PRO -> RUMBLE_PRO
        Sw2Model.GAMECUBE -> RUMBLE_GAMECUBE
    }
}

/** コマンド列（書き込みキャラクタリスティックへ、応答なしで書く） */
object Sw2Commands {
    /** 初期化 1（ボタン・標準） */
    fun initStandard(): ByteArray =
        byteArrayOf(0x0C, 0x91.toByte(), 0x01, 0x02, 0x00, 0x04, 0x00, 0x00, 0xFF.toByte(), 0x00, 0x00, 0x00)

    /** 初期化 2（IMU・拡張） */
    fun initExtended(): ByteArray =
        byteArrayOf(0x0C, 0x91.toByte(), 0x01, 0x04, 0x00, 0x04, 0x00, 0x00, 0xFF.toByte(), 0x00, 0x00, 0x00)

    /** プレイヤー LED。下位ニブルが P1〜P4 の点灯（0x01・0x02・0x04・0x08） */
    fun playerLed(player: Int): ByteArray {
        val mask = if (player in 0..3) 1 shl player else 0
        return byteArrayOf(
            0x09, 0x91.toByte(), 0x01, 0x07, 0x00, 0x08, 0x00, 0x00,
            mask.toByte(), 0x00, 0x00, 0x00, 0x00, 0x00, 0x00, 0x00,
        )
    }

    /** 蓄えられた振動サンプルを鳴らす（0x00 = 止める、0x03 = つながったときのクリック、0x04 = 電池が少ない） */
    fun vibrationSample(sample: Int): ByteArray =
        byteArrayOf(0x0A, 0x91.toByte(), 0x01, 0x02, 0x00, 0x04, 0x00, 0x00, sample.toByte(), 0x00, 0x00, 0x00)

    /**
     * SPI フラッシュの読み取り要求。バイト 2 は 0x00 でないと返事が来ない（初期化コマンドとは違う）。
     * [8] = 長さ、[9..11] = 0x7E 00 00（仕様の例のまま）、[12..15] = アドレス（リトルエンディアン）。
     */
    fun spiRead(address: Int, length: Int): ByteArray {
        val b = ByteArray(16)
        b[0] = 0x02; b[1] = 0x91.toByte(); b[2] = 0x00; b[3] = 0x04
        b[4] = 0x00; b[5] = 0x08; b[6] = 0x00; b[7] = 0x00
        b[8] = length.toByte(); b[9] = 0x7E; b[10] = 0x00; b[11] = 0x00
        b[12] = address.toByte(); b[13] = (address shr 8).toByte()
        b[14] = (address shr 16).toByte(); b[15] = (address shr 24).toByte()
        return b
    }

    /** LED のエコー（09 01 01 07 …）かどうか */
    fun isLedEcho(data: ByteArray): Boolean =
        data.size >= 4 && data[0].toInt() == 0x09 && data[1].toInt() == 0x01 &&
            data[2].toInt() == 0x01 && data[3].toInt() == 0x07
}

/** SPI 読みの返事を読む */
object Sw2Spi {
    const val ADDR_GC_MAIN_STICK_CAL = 0x0130A8
    const val ADDR_GC_RIGHT_STICK_CAL = 0x0130E8
    const val ADDR_GC_TRIGGER_ZERO = 0x013140

    /**
     * 返事：[0] = 0x02、[3] = 0x04、[8] = データ長、[12..15] = 送り返されたアドレス、[16..] = データ。
     * wantedAddress のデータが返事の範囲にあれば、その部分を切り取って返す。無ければ null。
     */
    fun extract(data: ByteArray, wantedAddress: Int, wantedLength: Int): ByteArray? {
        if (data.size < 16) return null
        if (data[0].toInt() != 0x02 || data[3].toInt() != 0x04) return null
        val len = data[8].toInt() and 0xFF
        val echoed = (data[12].toInt() and 0xFF) or ((data[13].toInt() and 0xFF) shl 8) or
            ((data[14].toInt() and 0xFF) shl 16) or ((data[15].toInt() and 0xFF) shl 24)
        val off = wantedAddress - echoed
        if (off < 0 || off + wantedLength > len) return null
        if (16 + off + wantedLength > data.size) return null
        return data.copyOfRange(16 + off, 16 + off + wantedLength)
    }

    /** スティック調整値（9 バイト）：中心・上方向の幅・下方向の幅の X/Y ペアが 3 つ並ぶ。全て 0xFF なら未設定で null */
    class StickCal(val cx: Int, val cy: Int, val aboveX: Int, val aboveY: Int, val belowX: Int, val belowY: Int)

    fun parseStickCal(b: ByteArray, offset: Int = 0): StickCal? {
        if (b.size < offset + 9) return null
        var allFf = true
        for (i in 0 until 9) if (b[offset + i].toInt() != -1) { allFf = false; break }
        if (allFf) return null
        fun pair(i: Int): Pair<Int, Int> {
            val b0 = b[offset + i].toInt() and 0xFF
            val b1 = b[offset + i + 1].toInt() and 0xFF
            val b2 = b[offset + i + 2].toInt() and 0xFF
            return (b0 or ((b1 and 0x0F) shl 8)) to ((b1 shr 4) or (b2 shl 4))
        }
        val (cx, cy) = pair(0)
        val (ax, ay) = pair(3)
        val (bx, by) = pair(6)
        return StickCal(cx, cy, ax, ay, bx, by)
    }
}

/** 入力パケット（63 バイト）の解析結果。スティックは生の 12 ビット、加速度は g、ジャイロは °/s */
class Sw2Report(
    val packetId: Int,
    val buttons: Long,
    val paddles: Int,
    val leftStickRawX: Int,
    val leftStickRawY: Int,
    val rightStickRawX: Int,
    val rightStickRawY: Int,
    val batteryMv: Int,
    val accelX: Float,
    val accelY: Float,
    val accelZ: Float,
    val gyroX: Float,
    val gyroY: Float,
    val gyroZ: Float,
    val triggerL: Int,
    val triggerR: Int,
) {
    companion object {
        const val SIZE = 63

        fun parse(d: ByteArray): Sw2Report? {
            if (d.size < SIZE) return null
            fun u8(o: Int) = d[o].toInt() and 0xFF
            fun u16(o: Int) = u8(o) or (u8(o + 1) shl 8)
            fun i16(o: Int) = u16(o).toShort().toInt()
            fun u24(o: Int) = u8(o) or (u8(o + 1) shl 8) or (u8(o + 2) shl 16)
            fun u32(o: Int) = (u8(o) or (u8(o + 1) shl 8) or (u8(o + 2) shl 16)).toLong() or
                ((u8(o + 3).toLong()) shl 24)
            fun stick(o: Int): Pair<Int, Int> {
                val v = u24(o)
                return (v and 0xFFF) to ((v shr 12) and 0xFFF)
            }
            val (lx, ly) = stick(0x0A)
            val (rx, ry) = stick(0x0D)
            return Sw2Report(
                packetId = u24(0x00),
                buttons = u32(0x03),
                paddles = u8(0x07),
                leftStickRawX = lx, leftStickRawY = ly,
                rightStickRawX = rx, rightStickRawY = ry,
                batteryMv = u16(0x1F),
                accelX = i16(0x30) / 4096f, accelY = i16(0x32) / 4096f, accelZ = i16(0x34) / 4096f,
                gyroX = i16(0x36) * (360f / 48000f), gyroY = i16(0x38) * (360f / 48000f),
                gyroZ = i16(0x3A) * (360f / 48000f),
                triggerL = u8(0x3C), triggerR = u8(0x3D),
            )
        }
    }
}

/**
 * スティックの調整（仕様の Stick range and centre）。
 * 中心は「止まっている 30 サンプル」で覚え、各方向の幅は実測の最小旅行量（約 1180）から始めて広がるだけ。
 * 外側 1 割は目一杯に倒したものとして扱い、円に収める。
 * ゲームキューブのコントローラーは工場調整値が来たらそちらを優先する。
 */
class StickCalibrator(seedSpan: Float = 1180f) {
    private var cx = 2048f
    private var cy = 2048f
    private var centreKnown = false
    private var spanPosX = seedSpan
    private var spanNegX = seedSpan
    private var spanPosY = seedSpan
    private var spanNegY = seedSpan
    private val windowX = ArrayDeque<Int>()
    private val windowY = ArrayDeque<Int>()

    fun reset(seedSpan: Float = 1180f) {
        cx = 2048f; cy = 2048f; centreKnown = false
        spanPosX = seedSpan; spanNegX = seedSpan; spanPosY = seedSpan; spanNegY = seedSpan
        windowX.clear(); windowY.clear()
    }

    /** 工場調整値を使う（中心と各方向の幅）。幅はこの後も広がりうる */
    fun applyFactory(cal: Sw2Spi.StickCal) {
        cx = cal.cx.toFloat(); cy = cal.cy.toFloat(); centreKnown = true
        spanPosX = maxOf(cal.aboveX.toFloat(), 100f)
        spanNegX = maxOf(cal.belowX.toFloat(), 100f)
        spanPosY = maxOf(cal.aboveY.toFloat(), 100f)
        spanNegY = maxOf(cal.belowY.toFloat(), 100f)
    }

    /** 生の値を 1 つ与えて、−1〜1 に直した（x, y）を返す。y は上が + */
    fun normalize(rawX: Int, rawY: Int): Pair<Float, Float> {
        if (!centreKnown) {
            windowX.addLast(rawX); windowY.addLast(rawY)
            if (windowX.size > 30) { windowX.removeFirst(); windowY.removeFirst() }
            if (windowX.size == 30 &&
                (windowX.max() - windowX.min() <= 16) && (windowY.max() - windowY.min() <= 16)
            ) {
                cx = windowX.average().toFloat(); cy = windowY.average().toFloat()
                centreKnown = true
            }
        } else {
            val dx = rawX - cx; val dy = rawY - cy
            if (dx > spanPosX) spanPosX = dx
            if (-dx > spanNegX) spanNegX = -dx
            if (dy > spanPosY) spanPosY = dy
            if (-dy > spanNegY) spanNegY = -dy
        }
        val dx = rawX - cx; val dy = rawY - cy
        var nx = if (dx >= 0) dx / spanPosX else dx / spanNegX
        var ny = if (dy >= 0) dy / spanPosY else dy / spanNegY
        nx = nx.coerceIn(-1f, 1f); ny = ny.coerceIn(-1f, 1f)
        val r = sqrt(nx * nx + ny * ny)
        if (r > 0.9f && r > 0f) { nx /= r; ny /= r }
        return nx to ny
    }
}

/**
 * ゲームキューブコントローラーのアナログトリガーの調整（仕様の Analog triggers）。
 * 工場のゼロ（+ 5 の遊び）を 0、最初の止まり（170 から始めて、クリックせず保たれた値まで広がる）を 255 とする。
 * クリックそのものはボタン側のビットで判断し、アナログの値では判断しない。
 */
class GcTriggerCalibrator {
    private var factoryZero: Int? = null
    private var lowestSeen = Int.MAX_VALUE
    private var full = 170
    private val recent = ArrayDeque<Int>()

    fun setFactoryZero(z: Int) {
        if (z != 0xFF) factoryZero = z
    }

    /** 生の値（0〜255）を与えて、調整済みの 0〜255 を返す */
    fun map(raw: Int, click: Boolean): Int {
        if (raw < lowestSeen) lowestSeen = raw
        if (!click) {
            recent.addLast(raw)
            if (recent.size > 5) recent.removeFirst()
            if (recent.size == 5 && (recent.max() - recent.min() <= 2)) {
                val m = recent.max()
                if (m > full && m <= 205) full = m
            }
        }
        val zero = (factoryZero ?: if (lowestSeen == Int.MAX_VALUE) 0 else lowestSeen) + 5
        if (raw <= zero) return 0
        if (full <= zero) return 255
        if (raw >= full) return 255
        return ((raw - zero) * 255) / (full - zero)
    }
}

/** 電池の電圧（mV）→ 残りの目安 %（仕様の Battery の実測表を直線でつなぐ） */
object Sw2Battery {
    private val table = arrayOf(
        2390 to 0, 2804 to 1, 2997 to 3, 3090 to 5, 3127 to 8, 3135 to 12,
        3178 to 20, 3212 to 30, 3242 to 40, 3279 to 50, 3345 to 60, 3423 to 70,
        3503 to 80, 3592 to 90, 3685 to 100,
    )

    fun percent(mv: Int): Int {
        if (mv <= table.first().first) return 0
        if (mv >= table.last().first) return 100
        for (i in 1 until table.size) {
            val (x1, y1) = table[i]
            if (mv <= x1) {
                val (x0, y0) = table[i - 1]
                return y0 + ((mv - x0) * (y1 - y0) + (x1 - x0) / 2) / (x1 - x0)
            }
        }
        return 100
    }
}

/**
 * 電池表示の安定化（仕様の SteadyBattery）：直近 64 レポートの中央値を取り、
 * 一度出した値は、中央値が 5% 以上動くまで保つ。5% 以下では毎回出す。
 */
class Sw2SteadyBattery {
    private val samples = ArrayDeque<Int>()
    /** [samples] を並べ替えた姿を常に保つ（レポートごとの全ソートと新規リスト確保を避ける） */
    private val sortedSamples = ArrayList<Int>()
    private var shown: Int? = null

    fun add(mv: Int): Int? {
        samples.addLast(mv)
        val ins = sortedSamples.binarySearch(mv)
        sortedSamples.add(if (ins < 0) -ins - 1 else ins, mv)
        if (samples.size > 64) {
            val old = samples.removeFirst()
            val idx = sortedSamples.binarySearch(old)
            if (idx >= 0) sortedSamples.removeAt(idx)
        }
        if (samples.size < 64) return shown
        val pct = Sw2Battery.percent(sortedSamples[32])
        val s = shown
        shown = when {
            s == null -> pct
            s <= 5 -> pct
            kotlin.math.abs(pct - s) >= 5 -> pct
            else -> s
        }
        return shown
    }

    fun reset() {
        samples.clear(); sortedSamples.clear(); shown = null
    }
}

/**
 * 押したことを最低 34ms は出し続ける（仕様の PressHold）。
 * レポートが固まって届くと、押して離すが同じ束に入ってゲームから見えなくなるため。
 */
class Sw2PressHold(private val minMs: Long = 34) {
    private val pressStart = HashMap<Int, Long>()

    /** 今のビット集合（Long のビット番号は Sw2Buttons の位置）を通し、保たれた集合を返す */
    fun filter(mask: Long, nowMs: Long): Long {
        var out = mask
        for (bit in 0..31) {
            val m = 1L shl bit
            if (mask and m != 0L) {
                if (bit !in pressStart) pressStart[bit] = nowMs
            } else {
                val start = pressStart[bit]
                if (start != null) {
                    if (nowMs - start >= minMs) pressStart.remove(bit) else out = out or m
                }
            }
        }
        return out
    }

    fun clear() = pressStart.clear()
}

/**
 * HD ランブル（仕様の HD rumble）。
 * グループ 16 バイト = 0x50|カウンタ のあと 5 バイトのサブフレーム 3 つ。
 * サブフレームは 40 ビット：高域の周波数（0〜9）・高域の強さ（10〜19）・低域の周波数（20〜29）・低域の強さ（30〜39）。
 * 周波数は SDL と同じ 0x187 / 0x112、強さの上限は SDL の上限 0x1C4 を 1.0 とする。
 */
object Sw2Rumble {
    const val HF_FREQ = 0x187
    const val LF_FREQ = 0x112
    const val AMP_MAX = 0x1C4

    fun ampFromLevel(level: Float): Int = (level.coerceIn(0f, 1f) * AMP_MAX).toInt()

    fun group(counter: Int, hfAmp: Int, lfAmp: Int): ByteArray {
        val sub = (HF_FREQ and 0x3FF).toLong() or
            ((hfAmp and 0x3FF).toLong() shl 10) or
            ((LF_FREQ and 0x3FF).toLong() shl 20) or
            ((lfAmp and 0x3FF).toLong() shl 30)
        val out = ByteArray(16)
        out[0] = (0x50 or (counter and 0xF)).toByte()
        for (g in 0 until 3) {
            for (i in 0 until 5) out[1 + g * 5 + i] = (sub shr (8 * i)).toByte()
        }
        return out
    }

    /** Joy-Con 2 用：00 + グループ 1 つ */
    fun joyconPacket(counter: Int, amp: Int): ByteArray =
        byteArrayOf(0) + group(counter, amp, amp)

    /** Pro コントローラー用：00 + 左グループ + 右グループ */
    fun proPacket(counter: Int, ampL: Int, ampR: Int): ByteArray =
        byteArrayOf(0) + group(counter, ampL, ampL) + group(counter, ampR, ampR)

    /** ゲームキューブ用：00, 0x50|カウンタ, 状態（0 = 惰性、1 = 回す、2 = ブレーキ）, 00, 00 */
    fun gamecubePacket(counter: Int, state: Int): ByteArray =
        byteArrayOf(0, (0x50 or (counter and 0xF)).toByte(), state.toByte(), 0, 0)
}
