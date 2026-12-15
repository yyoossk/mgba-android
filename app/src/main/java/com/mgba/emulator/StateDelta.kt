package com.mgba.emulator

import java.io.File
import java.io.RandomAccessFile
import java.security.MessageDigest

/**
 * 大きいステートの差分転送（項目46）の計算部品。Android に依存しない純粋な
 * 計算だけをここに置く（検証を JVM でそのまま回せるように）。
 *
 * 対象は「同期先に置かれる形」のバイト列（ステートは項目17で圧縮された形が
 * 置かれるので、その形に対して差分を取る）。ブロック（[BLOCK_SIZE] バイト）
 * ごとに SHA-256 を取り、同期先の版のブロック対応表（[BlockMap]）と比べて
 * 変わったブロックだけを送る。対応表は同期先に
 * 「ファイル名＋[MAP_SUFFIX]」の名前で置く。
 *
 * 差分にしない条件（呼び出し側が全体送信へ切り替える）：
 *   ・ファイルが [MIN_SIZE] 未満（対応表や照合の手間のほうが大きい）
 *   ・変わったブロックの合計が全体の [MAX_CHANGED_RATIO] 以上
 *   ・同期先に対応表が無い、または対応表の長さが同期先の現物と合わない
 *
 * 実測（実寸 0x61000 バイトのステート、実 ROM のバイトを土台にした検証）：
 * 保存形は gzip のため、変化した位置より後ろのブロックは圧縮の性質で
 * まとめて変わる。途中の RAM 領域が変わる典型的な変化では、保存形の
 * ほぼ全ブロックが変わり、割合の条件で全体送信に落ちる（無圧縮の形なら
 * 同じ変化で約 3 分の 1 のブロックで済んだ）。末尾寄りの変化だけのときは
 * 前方のブロックが残り、差分が効く。つまりこの差分は「効くときだけ効く」
 * 最適化で、正しさは割合の条件と読み戻し照合で担保する。
 *
 * 輸送側の制約：差分の書き込みには同期先でのランダムアクセスが要る。
 * SMB（NAS）は jcifs の SmbRandomAccessFile で書けるので NasSync が使う。
 * Google ドライブの REST には既存ファイルの一部だけを差し替える手段が
 * 無く（更新は中身全体の置き換え）、SAF のフォルダも提供者によっては
 * 位置指定の書き込みができないため、クラウドとフォルダは従来どおり
 * 全体を送る（この部品は使わない）。
 */
object StateDelta {
    /** 差分の単位（バイト） */
    const val BLOCK_SIZE = 32 * 1024

    /** これ未満のファイルは差分にしない */
    const val MIN_SIZE = 64 * 1024L

    /** 変わったブロックの割合がこれ以上なら、差分にせず全体を送る */
    const val MAX_CHANGED_RATIO = 0.6

    private const val MAP_SUFFIX = ".mgba-blocks.json"

    /** ブロック対応表のファイルかどうか（同期の対象から外す判定に使う） */
    fun isBlockMap(name: String): Boolean = name.endsWith(MAP_SUFFIX)

    /** [name] に対応するブロック対応表の名前 */
    fun blockMapName(name: String): String = name + MAP_SUFFIX

    /** ブロック対応表 1 件分 */
    data class BlockMap(val size: Long, val blockSize: Int, val sha256: String, val blocks: List<String>)

    private fun digest(): MessageDigest = MessageDigest.getInstance("SHA-256")

    private fun hex(bytes: ByteArray): String = bytes.joinToString("") { "%02x".format(it) }

    /** ファイル全体の SHA-256（16 進小文字） */
    fun sha256Hex(file: File): String {
        val d = digest()
        file.inputStream().use { input ->
            val buf = ByteArray(64 * 1024)
            while (true) {
                val n = input.read(buf)
                if (n < 0) break
                d.update(buf, 0, n)
            }
        }
        return hex(d.digest())
    }

    /** [file] のブロック対応表を作る（全体のハッシュも含む） */
    fun mapFor(file: File): BlockMap {
        val whole = digest()
        val blocks = ArrayList<String>()
        file.inputStream().use { input ->
            val buf = ByteArray(BLOCK_SIZE)
            while (true) {
                var filled = 0
                while (filled < buf.size) {
                    val n = input.read(buf, filled, buf.size - filled)
                    if (n < 0) break
                    filled += n
                }
                if (filled == 0) break
                whole.update(buf, 0, filled)
                blocks += hex(digest().digest(buf.copyOf(filled)))
                if (filled < buf.size) break
            }
        }
        return BlockMap(file.length(), BLOCK_SIZE, hex(whole.digest()), blocks)
    }

    /**
     * [base] と比べて、[file] で変わった（または増えた）ブロックの番号の一覧。
     * ブロックの大きさが違う対応表は比べられないので、全ブロックを対象として返す
     * （呼び出し側は割合の条件で全体送信へ切り替える）。
     */
    fun changedBlocks(base: BlockMap, file: File): List<Int> {
        val now = mapFor(file)
        if (base.blockSize != now.blockSize) return now.blocks.indices.toList()
        val out = ArrayList<Int>()
        for (i in now.blocks.indices) {
            if (i >= base.blocks.size || base.blocks[i] != now.blocks[i]) out += i
        }
        return out
    }

    /** ブロック [index] のバイト数（末尾のブロックは短いことがある） */
    fun blockLength(fileLength: Long, index: Int): Int {
        val rest = fileLength - index.toLong() * BLOCK_SIZE
        return if (rest <= 0) 0 else minOf(rest, BLOCK_SIZE.toLong()).toInt()
    }

    /** [file] のブロック [index] の中身を読む */
    fun readBlock(file: File, index: Int): ByteArray {
        val len = blockLength(file.length(), index)
        val out = ByteArray(len)
        if (len == 0) return out
        RandomAccessFile(file, "r").use { raf ->
            raf.seek(index.toLong() * BLOCK_SIZE)
            raf.readFully(out)
        }
        return out
    }

    // ---- 対応表の JSON（形が固定なので、手書きで読み書きする） ----

    /** 対応表を JSON のバイト列にする */
    fun encode(map: BlockMap): ByteArray {
        val sb = StringBuilder()
        sb.append("{\"version\":1,\"blockSize\":").append(map.blockSize)
        sb.append(",\"size\":").append(map.size)
        sb.append(",\"sha256\":\"").append(map.sha256).append("\"")
        sb.append(",\"blocks\":[")
        map.blocks.forEachIndexed { i, h ->
            if (i > 0) sb.append(',')
            sb.append('"').append(h).append('"')
        }
        sb.append("]}")
        return sb.toString().toByteArray(Charsets.UTF_8)
    }

    private val NUMBER = Regex("\"(blockSize|size)\"\\s*:\\s*(\\d+)")
    private val HASH = Regex("\"sha256\"\\s*:\\s*\"([0-9a-f]+)\"")
    private val BLOCK_HASH = Regex("\"([0-9a-f]{64})\"")

    /** 対応表のバイト列を読む。壊れている・形が違うものは null */
    fun decode(bytes: ByteArray): BlockMap? = runCatching {
        val text = bytes.toString(Charsets.UTF_8)
        val nums = NUMBER.findAll(text).associate { it.groupValues[1] to it.groupValues[2].toLong() }
        val blockSize = (nums["blockSize"] ?: return null).toInt()
        val size = nums["size"] ?: return null
        val sha = HASH.find(text)?.groupValues?.get(1) ?: return null
        val blocksPart = text.substringAfter("\"blocks\"", "")
        val blocks = BLOCK_HASH.findAll(blocksPart).map { it.groupValues[1] }.toList()
        if (blocks.isEmpty() && size > 0) return null
        BlockMap(size, blockSize, sha, blocks)
    }.getOrNull()
}
