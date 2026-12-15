package com.mgba.emulator

import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetAddress
import java.net.InetSocketAddress
import java.nio.charset.StandardCharsets
import java.security.SecureRandom

/**
 * Small, dependency-free NetBIOS node-status helper used after TCP/445 or TCP/139 discovery succeeds.
 * It asks the target host directly on UDP/137 for its registered machine/file-server name.
 * Failure is intentionally non-fatal: discovery simply falls back to the IP address.
 */
internal object LanHostNameSupport {
    private const val NBNS_PORT = 137
    private const val NBSTAT = 0x0021
    private const val INTERNET_CLASS = 0x0001
    private const val SERVER_SERVICE = 0x20
    private const val WORKSTATION_SERVICE = 0x00
    private const val GROUP_FLAG = 0x8000
    private val random = SecureRandom()

    fun resolveDisplayName(host: String, timeoutMillis: Int = 550): String? {
        val cleanHost = host.trim()
        if (cleanHost.isBlank()) return null
        return queryNodeStatus(cleanHost, timeoutMillis, ::parseNodeStatusResponse)
            ?.takeIf { it.isNotBlank() && !it.equals(cleanHost, ignoreCase = true) }
    }

    /**
     * サーバー発見用：そのホストがファイルサーバー名（0x20）を登録しているときだけ、その名前を返す。
     * ワークステーション名（0x00）だけのホスト（共有を出していない PC など）はサーバーとみなさない。
     * 応答が無ければ null（発見側は「いない」として扱う。失敗は致命的ではない）。
     */
    fun queryFileServerName(host: String, timeoutMillis: Int = 450): String? {
        val cleanHost = host.trim()
        if (cleanHost.isBlank()) return null
        return queryNodeStatus(cleanHost, timeoutMillis, ::parseFileServerName)
            ?.takeIf { it.isNotBlank() && !it.equals(cleanHost, ignoreCase = true) }
    }

    private fun queryNodeStatus(
        cleanHost: String,
        timeoutMillis: Int,
        parse: (ByteArray, Int, Int) -> String?
    ): String? {
        val transactionId = random.nextInt(0x10000)
        val query = buildNodeStatusQuery(transactionId)
        return runCatching {
            val target = InetAddress.getByName(cleanHost)
            DatagramSocket().use { socket ->
                socket.soTimeout = timeoutMillis.coerceIn(120, 1500)
                socket.send(DatagramPacket(query, query.size, InetSocketAddress(target, NBNS_PORT)))
                val response = ByteArray(1024)
                val packet = DatagramPacket(response, response.size)
                socket.receive(packet)
                parse(packet.data, packet.length, transactionId)
            }
        }.getOrNull()
    }

    internal fun buildNodeStatusQuery(transactionId: Int): ByteArray {
        val packet = ByteArray(50)
        writeU16(packet, 0, transactionId and 0xffff)
        writeU16(packet, 2, 0x0000) // query flags
        writeU16(packet, 4, 1)      // one question
        writeU16(packet, 6, 0)
        writeU16(packet, 8, 0)
        writeU16(packet, 10, 0)

        // Wildcard NetBIOS name: '*' followed by fifteen NUL bytes. First-level encoding turns
        // every nibble into A..P. The encoded label is always 32 bytes long.
        packet[12] = 32
        val rawName = ByteArray(16)
        rawName[0] = '*'.code.toByte()
        var out = 13
        rawName.forEach { raw ->
            val value = raw.toInt() and 0xff
            packet[out++] = ('A'.code + ((value ushr 4) and 0x0f)).toByte()
            packet[out++] = ('A'.code + (value and 0x0f)).toByte()
        }
        packet[out++] = 0 // root scope terminator
        writeU16(packet, out, NBSTAT); out += 2
        writeU16(packet, out, INTERNET_CLASS)
        return packet
    }

    internal fun parseNodeStatusResponse(data: ByteArray, length: Int, transactionId: Int): String? {
        val candidates = parseRegisteredNames(data, length, transactionId) ?: return null
        return candidates.firstOrNull { !it.group && it.suffix == SERVER_SERVICE }?.name
            ?: candidates.firstOrNull { !it.group && it.suffix == WORKSTATION_SERVICE }?.name
            ?: candidates.firstOrNull { !it.group }?.name
    }

    /** 発見用：ファイルサーバー名（0x20、グループでないもの）だけを拾う。それ以外は null */
    internal fun parseFileServerName(data: ByteArray, length: Int, transactionId: Int): String? {
        val candidates = parseRegisteredNames(data, length, transactionId) ?: return null
        return candidates.firstOrNull { !it.group && it.suffix == SERVER_SERVICE }?.name
    }

    private fun parseRegisteredNames(data: ByteArray, length: Int, transactionId: Int): List<RegisteredName>? {
        if (length < 12 || length > data.size) return null
        if (readU16(data, 0, length) != (transactionId and 0xffff)) return null
        val flags = readU16(data, 2, length)
        if ((flags and 0x8000) == 0) return null // response bit
        val questionCount = readU16(data, 4, length)
        val answerCount = readU16(data, 6, length)
        if (answerCount <= 0) return null

        var offset = 12
        repeat(questionCount) {
            offset = skipDnsName(data, offset, length) ?: return null
            if (offset + 4 > length) return null
            offset += 4
        }

        val candidates = mutableListOf<RegisteredName>()
        repeat(answerCount) answerLoop@ {
            offset = skipDnsName(data, offset, length) ?: return@answerLoop
            if (offset + 10 > length) return@answerLoop
            val type = readU16(data, offset, length)
            val rdLength = readU16(data, offset + 8, length)
            val rdataStart = offset + 10
            val rdataEnd = rdataStart + rdLength
            if (rdataEnd > length || rdLength < 1) return@answerLoop
            if (type == NBSTAT) {
                val count = data[rdataStart].toInt() and 0xff
                var entry = rdataStart + 1
                repeat(count) nameLoop@ {
                    if (entry + 18 > rdataEnd) return@nameLoop
                    val nameBytes = data.copyOfRange(entry, entry + 15)
                    val suffix = data[entry + 15].toInt() and 0xff
                    val nameFlags = ((data[entry + 16].toInt() and 0xff) shl 8) or (data[entry + 17].toInt() and 0xff)
                    val name = String(nameBytes, StandardCharsets.US_ASCII).trim().trimEnd('\u0000')
                    val isGroup = (nameFlags and GROUP_FLAG) != 0
                    if (name.isNotBlank() && name != "*") candidates += RegisteredName(name, suffix, isGroup)
                    entry += 18
                }
            }
            offset = rdataEnd
        }

        return candidates
    }

    private data class RegisteredName(val name: String, val suffix: Int, val group: Boolean)

    private fun skipDnsName(data: ByteArray, start: Int, length: Int): Int? {
        var offset = start
        var labels = 0
        while (offset < length && labels++ < 64) {
            val size = data[offset].toInt() and 0xff
            if (size == 0) return offset + 1
            if ((size and 0xC0) == 0xC0) {
                return if (offset + 2 <= length) offset + 2 else null
            }
            if ((size and 0xC0) != 0 || size > 63) return null
            offset += 1 + size
            if (offset > length) return null
        }
        return null
    }

    private fun readU16(data: ByteArray, offset: Int, length: Int): Int {
        if (offset < 0 || offset + 2 > length) return -1
        return ((data[offset].toInt() and 0xff) shl 8) or (data[offset + 1].toInt() and 0xff)
    }

    private fun writeU16(data: ByteArray, offset: Int, value: Int) {
        data[offset] = ((value ushr 8) and 0xff).toByte()
        data[offset + 1] = (value and 0xff).toByte()
    }
}
