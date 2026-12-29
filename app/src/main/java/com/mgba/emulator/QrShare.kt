package com.mgba.emulator

import android.content.Context
import java.io.ByteArrayOutputStream
import java.io.File
import java.security.MessageDigest
import java.util.Base64
import java.util.zip.Deflater
import java.util.zip.Inflater

/**
 * QR コードで他の端末の mGBA アプリへデータを渡すための変換と受け渡し。
 *   対象は同期の分類のうちセーブ（saves）・チート（cheats）・設定（settings＝
 *   shared_prefs の game_*.xml）の 3 分類で、置き場所も同期の受け取りと同じ。
 *   形：対象ファイルを 1 つのアーカイブにまとめ、圧縮し、全体の SHA-256 を
 *   付けて Base64 化したものを複数枚の QR に分ける。各 QR は
 *   「mgbaqr:<版>:<セッション>:<通し番号>/<総数>:<全体ハッシュ>:<断片>」。
 *   セッションは全体ハッシュの先頭 8 文字で、別々の送信の断片が混ざらない。
 *   受け側は全枚そろったあと、結合 → ハッシュ照合 → 展開 → 中身の検証を
 *   全て通ったときだけ取り込む（壊れた・関係ない QR では何も取り込まない）。
 */
object QrShare {
    /** データ形式の版（ヘッダーとアーカイブの両方に持つ） */
    const val FORMAT_VERSION = 1
    const val PREFIX = "mgbaqr:"

    private const val MAGIC = "MGQ1"

    /** 1 枚の QR に入れる断片の文字数（カメラで読みやすい大きさに抑える） */
    const val CHUNK_CHARS = 900

    /** 展開後の上限（壊れた・細工されたデータで膨らまないための歯止め） */
    private const val MAX_ARCHIVE_BYTES = 256 * 1024 * 1024
    private const val MAX_ENTRIES = 10000

    /** 対象の分類（同期の分類と同じ 3 つ。並びはアーカイブ内の分類番号の順） */
    val FOLDERS = listOf(SyncState.FOLDER_SAVES, SyncExtra.FOLDER_CHEATS, SyncState.FOLDER_SETTINGS)

    data class Entry(val folder: String, val name: String, val data: ByteArray) {
        override fun equals(other: Any?): Boolean =
            other is Entry && folder == other.folder && name == other.name && data.contentEquals(other.data)

        override fun hashCode(): Int = 31 * (31 * folder.hashCode() + name.hashCode()) + data.contentHashCode()
    }

    private fun folderCode(folder: String): Int = FOLDERS.indexOf(folder)

    private fun codeFolder(code: Int): String? = FOLDERS.getOrNull(code)

    // ---- アーカイブ（形式：MGQ1、版、件数、[分類番号、名前長、名前、データ長、データ]…） ----

    fun buildArchive(entries: List<Entry>): ByteArray {
        val out = ByteArrayOutputStream()
        out.write(MAGIC.toByteArray(Charsets.US_ASCII))
        out.write(FORMAT_VERSION)
        writeU16(out, entries.size)
        for (e in entries) {
            val code = folderCode(e.folder)
            require(code >= 0) { "unknown folder: ${e.folder}" }
            out.write(code)
            val nameBytes = e.name.toByteArray(Charsets.UTF_8)
            writeU16(out, nameBytes.size)
            out.write(nameBytes)
            writeU32(out, e.data.size)
            out.write(e.data)
        }
        return out.toByteArray()
    }

    /** アーカイブの解析。形が違う・名前が分類の形に合わない・途中で切れている場合は null */
    fun parseArchive(bytes: ByteArray): List<Entry>? {
        if (bytes.size < 7) return null
        if (String(bytes, 0, 4, Charsets.US_ASCII) != MAGIC) return null
        if (bytes[4].toInt() != FORMAT_VERSION) return null
        var pos = 5
        val count = readU16(bytes, pos) ?: return null
        pos += 2
        if (count > MAX_ENTRIES) return null
        val out = ArrayList<Entry>(count)
        val seen = HashSet<String>()
        repeat(count) {
            if (pos + 3 > bytes.size) return null
            val folder = codeFolder(bytes[pos].toInt()) ?: return null
            pos += 1
            val nameLen = readU16(bytes, pos) ?: return null
            pos += 2
            if (nameLen <= 0 || pos + nameLen > bytes.size) return null
            val name = try {
                Charsets.UTF_8.newDecoder()
                    .onMalformedInput(java.nio.charset.CodingErrorAction.REPORT)
                    .decode(java.nio.ByteBuffer.wrap(bytes, pos, nameLen)).toString()
            } catch (e: Exception) {
                return null
            }
            pos += nameLen
            if (!nameFits(folder, name)) return null
            if (!seen.add("$folder/$name")) return null
            if (pos + 4 > bytes.size) return null
            val dataLen = readU32(bytes, pos) ?: return null
            pos += 4
            if (dataLen < 0 || dataLen > MAX_ARCHIVE_BYTES || pos + dataLen > bytes.size) return null
            out += Entry(folder, name, bytes.copyOfRange(pos, pos + dataLen))
            pos += dataLen
        }
        if (pos != bytes.size) return null
        return out
    }

    /**
     * 受け取るファイル名が、その分類のファイルの形をしているか。
     * 区切り文字を含む名前（入れ子のパスとして解釈される）や一時ファイルは受けない。
     * 同期の受け取り側の絞り込み（SyncState.remoteNameFits と同じ考え方）にそろえる。
     */
    fun nameFits(folder: String, name: String): Boolean {
        if (name.isEmpty() || name.startsWith(".") || '/' in name || '\\' in name) return false
        if (SyncState.isTempName(name) || SyncMeta.isSidecar(name) || SyncMeta.isBlockMap(name)) return false
        return when (folder) {
            SyncState.FOLDER_SAVES -> SyncState.remoteNameFits(SyncState.FOLDER_SAVES, name)
            SyncExtra.FOLDER_CHEATS -> name.endsWith(".cheats")
            SyncState.FOLDER_SETTINGS -> name.startsWith("game_") && name.endsWith(".xml")
            else -> false
        }
    }

    // ---- 圧縮とハッシュ ----

    fun compress(data: ByteArray): ByteArray {
        val def = Deflater(Deflater.BEST_COMPRESSION)
        def.setInput(data)
        def.finish()
        val out = ByteArrayOutputStream(data.size / 2 + 64)
        val buf = ByteArray(64 * 1024)
        while (!def.finished()) {
            val n = def.deflate(buf)
            if (n <= 0) break
            out.write(buf, 0, n)
        }
        def.end()
        return out.toByteArray()
    }

    /** 展開。大きさが上限を超える・途中で壊れている場合は null */
    fun decompress(data: ByteArray, maxSize: Int = MAX_ARCHIVE_BYTES): ByteArray? {
        val inf = Inflater()
        inf.setInput(data)
        val out = ByteArrayOutputStream()
        val buf = ByteArray(64 * 1024)
        try {
            while (!inf.finished()) {
                val n = inf.inflate(buf)
                if (n == 0) {
                    if (inf.needsInput() || inf.needsDictionary()) return null
                } else {
                    out.write(buf, 0, n)
                    if (out.size() > maxSize) return null
                }
            }
        } catch (e: Exception) {
            return null
        } finally {
            inf.end()
        }
        return out.toByteArray()
    }

    fun sha256Hex(data: ByteArray): String =
        MessageDigest.getInstance("SHA-256").digest(data).joinToString("") { "%02x".format(it) }

    // ---- 分割（送信側） ----

    /** エントリ一覧 → QR に入れる文字列の一覧（1 件も無い場合は空） */
    fun encode(entries: List<Entry>): List<String> {
        if (entries.isEmpty()) return emptyList()
        val archive = buildArchive(entries)
        val hash = sha256Hex(archive)
        val session = hash.substring(0, 8)
        val b64 = Base64.getUrlEncoder().withoutPadding().encodeToString(compress(archive))
        val chunks = b64.chunked(CHUNK_CHARS)
        val total = chunks.size
        return chunks.mapIndexed { i, part ->
            "$PREFIX$FORMAT_VERSION:$session:${i + 1}/$total:$hash:$part"
        }
    }

    /** QR 共有のコードかどうか（接頭辞だけの判定。取り込みの可否は Assembler が決める） */
    fun isShareCode(text: String): Boolean = text.startsWith(PREFIX)

    // ---- 再結合（受信側） ----

    /**
     * 断片の収集。同じセッション・総数・ハッシュの断片だけをそろえる。
     * 別の送信の断片が来たら、それまでの分は捨てて新しい送信として集め直す。
     */
    class Assembler {
        private var session: String? = null
        private var total: Int = 0
        private var hash: String? = null
        private val parts = HashMap<Int, String>()

        val received: Int get() = parts.size
        val expected: Int get() = total
        val active: Boolean get() = total > 0

        fun reset() {
            session = null
            total = 0
            hash = null
            parts.clear()
        }

        /**
         * 1 枚分を受け入れる。受け入れたら true（既に持っている断片の再読みも true）。
         * 形が違う・版が違う・値の範囲がおかしい場合は false で、何も変えない。
         */
        fun add(text: String): Boolean {
            if (!text.startsWith(PREFIX)) return false
            val fields = text.substring(PREFIX.length).split(":")
            if (fields.size != 5) return false
            if (fields[0] != FORMAT_VERSION.toString()) return false
            val ses = fields[1]
            if (ses.length != 8 || !ses.all { it in '0'..'9' || it in 'a'..'f' }) return false
            val posFields = fields[2].split("/")
            if (posFields.size != 2) return false
            val index = posFields[0].toIntOrNull() ?: return false
            val count = posFields[1].toIntOrNull() ?: return false
            // 総数の上限は送信側が出し得る枚数（大きなセーブでは数万枚になる）
            // より大きく取る。形の検証はセッション・ハッシュの一致が担うため、
            // 上限で弾くと正規の送信まで受けられなくなる
            if (count < 1 || count > 999999 || index < 1 || index > count) return false
            val h = fields[3]
            if (h.length != 64 || !h.all { it in '0'..'9' || it in 'a'..'f' }) return false
            if (!h.startsWith(ses)) return false
            val part = fields[4]
            if (part.isEmpty() || part.length > CHUNK_CHARS) return false
            if (!part.all { it in 'A'..'Z' || it in 'a'..'z' || it in '0'..'9' || it == '-' || it == '_' }) return false
            if (session != ses || total != count || hash != h) {
                reset()
                session = ses
                total = count
                hash = h
            }
            parts[index] = part
            return true
        }

        fun isComplete(): Boolean = total > 0 && parts.size == total

        /**
         * 全枚そろった分の検証と取り出し。
         * 結合 → Base64 復号 → ハッシュ照合（アーカイブに対して）→ 展開 → 解析。
         * どれか 1 つでも通らなければ null（呼び出し側は何も取り込まない）。
         */
        fun assemble(): List<Entry>? {
            if (!isComplete()) return null
            val joined = StringBuilder()
            for (i in 1..total) joined.append(parts[i] ?: return null)
            val packed = try {
                Base64.getUrlDecoder().decode(joined.toString())
            } catch (e: IllegalArgumentException) {
                return null
            }
            val archive = decompress(packed) ?: return null
            if (sha256Hex(archive) != hash) return null
            return parseArchive(archive)
        }
    }

    // ---- 端末側の収集と取り込み（同期の分類・置き場所にそろえる） ----

    /** 分類の端末側フォルダ（同期の localDir と同じ置き場所） */
    fun localDir(context: Context, folder: String): File = when (folder) {
        SyncState.FOLDER_SETTINGS -> File(context.applicationInfo.dataDir, "shared_prefs")
        else -> UserData.dir(context, folder)
    }

    /** 同期が対象にする名前か（隠し・一時・サイドカー・ブロックマップ・再開用は除く） */
    private fun syncableName(name: String): Boolean =
        !name.startsWith(".") && !SyncState.isTempName(name) && !SyncMeta.isSidecar(name) &&
            !SyncMeta.isBlockMap(name) && !name.endsWith(".ssresume")

    /**
     * 共有する中身を集める。
     * romName が null でないときはそのゲーム分だけ（分類ごとの属し方は
     * SyncState.belongsToGame と同じ）、null のときは全ゲーム分
     * （設定は game_*.xml だけ、という同期の絞り込みにそろえる）。
     * 設定 XML は、同期の送信側と同じく未反映の書き込みを出し切ってから読む。
     */
    fun collect(context: Context, romName: String?, categories: Set<String>): List<Entry> {
        val store = if (romName != null) RomStore(context) else null
        val ex = if (store != null && romName != null) {
            SyncState.Exclusion(store.saveKey(romName), GameConfig.gamePrefsName(store, romName))
        } else null
        if (SyncState.FOLDER_SETTINGS in categories) SyncState.flushSettingsWrites(context)
        val out = ArrayList<Entry>()
        for (folder in FOLDERS) {
            if (folder !in categories) continue
            val dir = localDir(context, folder)
            val files = (dir.listFiles() ?: emptyArray()).filter { it.isFile }
            for (f in files) {
                val take = if (ex != null) {
                    SyncState.belongsToGame(folder, f.name, ex)
                } else {
                    syncableName(f.name) &&
                        (folder != SyncState.FOLDER_SETTINGS || (f.name.startsWith("game_") && f.name.endsWith(".xml")))
                }
                // 受け側の門番（nameFits）を通らない名前は、送っても取り込まれない
                // ため、集める時点で落として「送った分は届く」形にそろえる
                if (!take || !nameFits(folder, f.name)) continue
                val data = runCatching { f.readBytes() }.getOrNull() ?: continue
                out += Entry(folder, f.name, data)
            }
        }
        return out
    }

    /**
     * 取り込み：分類ごとの置き場所へ、検証付き書き込み（FolderSave.writeVerifiedFile）
     * で置く。書けた件数を返す。
     */
    fun importEntries(context: Context, entries: List<Entry>): Int {
        var done = 0
        for (e in entries) {
            if (!nameFits(e.folder, e.name)) continue
            val dir = localDir(context, e.folder)
            val target = File(dir, e.name)
            if (FolderSave.writeVerifiedFile(target, e.data)) done++
        }
        return done
    }

    private fun writeU16(out: ByteArrayOutputStream, v: Int) {
        out.write((v ushr 8) and 0xFF)
        out.write(v and 0xFF)
    }

    private fun writeU32(out: ByteArrayOutputStream, v: Int) {
        out.write((v ushr 24) and 0xFF)
        out.write((v ushr 16) and 0xFF)
        out.write((v ushr 8) and 0xFF)
        out.write(v and 0xFF)
    }

    private fun readU16(bytes: ByteArray, pos: Int): Int? {
        if (pos + 2 > bytes.size) return null
        return ((bytes[pos].toInt() and 0xFF) shl 8) or (bytes[pos + 1].toInt() and 0xFF)
    }

    private fun readU32(bytes: ByteArray, pos: Int): Int? {
        if (pos + 4 > bytes.size) return null
        return ((bytes[pos].toInt() and 0xFF) shl 24) or ((bytes[pos + 1].toInt() and 0xFF) shl 16) or
            ((bytes[pos + 2].toInt() and 0xFF) shl 8) or (bytes[pos + 3].toInt() and 0xFF)
    }
}
