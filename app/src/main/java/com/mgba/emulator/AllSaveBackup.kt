package com.mgba.emulator

import java.io.File
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.zip.ZipEntry
import java.util.zip.ZipFile
import java.util.zip.ZipOutputStream

/**
 * セーブデータ全体のバックアップと復元（1 つの ZIP ファイル）。
 *
 * 対象はゲームのデータだけ（設定は SettingsBackup が別に担当するので、ここには入れない）：
 *   files/saves/    電池セーブ（_2P.sav などの通信用も含む）
 *   files/states/   セーブステート（.ssnames・.sslocks・.hist の世代・.ssresume も含む）
 *   files/backups/  電池セーブの自動バックアップ
 *   files/profiles/ 電池セーブのプロファイル（使い分け。本体は saves とは別の場所にある）
 * ROM・設定・ボックスアート／ラベルは入れない。
 *
 * 形式：ZIP の中に上記 4 つの置き場所のファイルを「saves/…」のような相対パスのまま入れ、
 * 一番最後に manifest.json（形式の印・版・作ったアプリ・作成時刻・ファイル数）を入れる。
 * 復元は、manifest と全エントリーのパスを検証してからでないと何も書かない。
 * パスは必ず 4 つの置き場所の中だけ（.. や絶対パスは弾く）。
 * 書き換える前に、今の 4 つの置き場所の中身は files/pre-restore-<日時>/ へ退避する
 * （退避できなければ復元自体をやめる。退避したものはこの機能では消さない）。
 *
 * Context には触らない純粋なファイル操作だけにし、ホスト側のテストで往復を確かめられるようにする。
 * manifest の JSON は決まった形の平らなものだけなので、小さい読み書きを自前で持つ
 * （org.json に寄せるとホストで動かせないため）。
 */
object AllSaveBackup {
    const val FORMAT = "mgba-saves-backup"
    const val FORMAT_VERSION = 1
    const val MANIFEST_NAME = "manifest.json"

    /** 対象の置き場所（files/ の直下の名前） */
    val PREFIXES = listOf("saves", "states", "backups", "profiles")

    /** 受け付けるエントリー数と合計容量の上限（壊れた・細工されたファイルの歯止め） */
    const val MAX_ENTRIES = 100_000
    const val MAX_TOTAL_BYTES = 4L * 1024 * 1024 * 1024

    /** 読み込む ZIP 自体の上限（画面側が SAF の中身を一時ファイルへ写すときの歯止め） */
    const val MAX_ZIP_BYTES = 2L * 1024 * 1024 * 1024

    /** 一覧に載ったファイル 1 件（path は「saves/…」の形、file は実体） */
    class Entry(val path: String, val file: File)

    /** 書き出しの結果（消えていた等で飛ばした数も返す） */
    class WriteResult(val written: Int, val skipped: Int)

    /** 検証済みのバックアップの中身の要約 */
    class Parsed(val app: String, val created: Long, val count: Int, val totalBytes: Long, val paths: List<String>)

    sealed class Result {
        class Ok(val parsed: Parsed) : Result()
        object NotBackup : Result()
        object NewerVersion : Result()
        object Unsafe : Result()
    }

    /** 復元の書き込みで、危ないパスが混ざっていたときに投げる */
    class UnsafeException : IOException("unsafe entry path")

    /** 書き出しの既定のファイル名 */
    fun defaultFileName(created: Long): String =
        "mgba-saves-backup-" + SimpleDateFormat("yyyyMMdd", Locale.US).format(Date(created)) + ".zip"

    // ---------- 書き出し ----------

    /** 今ある対象ファイルの一覧（この時点の写し。後はこの一覧だけを見る） */
    fun snapshot(filesDir: File): List<Entry> {
        val out = ArrayList<Entry>()
        for (prefix in PREFIXES) {
            val root = File(filesDir, prefix)
            if (!root.isDirectory) continue
            root.walkTopDown().forEach { f ->
                if (f.isFile) {
                    val rel = f.relativeTo(root).path.replace(File.separatorChar, '/')
                    out += Entry("$prefix/$rel", f)
                }
            }
        }
        return out.sortedBy { it.path }
    }

    /** manifest の中身（平らな JSON） */
    fun manifestText(app: String, created: Long, count: Int): String {
        val sb = StringBuilder()
        sb.append("{\"format\":\"").append(FORMAT).append("\",")
        sb.append("\"version\":").append(FORMAT_VERSION).append(',')
        sb.append("\"app\":\"").append(escapeJson(app)).append("\",")
        sb.append("\"created\":").append(created).append(',')
        sb.append("\"files\":").append(count).append('}')
        return sb.toString()
    }

    private fun escapeJson(s: String): String {
        val sb = StringBuilder()
        for (c in s) {
            when (c) {
                '"' -> sb.append("\\\"")
                '\\' -> sb.append("\\\\")
                else -> if (c < ' ') sb.append(String.format(Locale.US, "\\u%04x", c.code)) else sb.append(c)
            }
        }
        return sb.toString()
    }

    /**
     * 一覧のファイルを ZIP へ書く。書き出す直前に消えていた・読めなかったファイルは
     * 飛ばして続ける（全体を失敗にはしない）。中身を先に全部読んでからエントリーを
     * 作るので、飛ばしたファイルが ZIP に半端に入ることはない。
     * manifest は、実際に書けた数を数えてから最後に入れる。
     * 書き込み先（出力）自体の失敗は IOException として呼び出し側へ投げる。
     */
    fun writeZip(snapshot: List<Entry>, out: OutputStream, app: String, created: Long): WriteResult {
        var written = 0
        var skipped = 0
        ZipOutputStream(out.buffered()).use { zip ->
            for (e in snapshot) {
                val bytes = runCatching { e.file.readBytes() }.getOrNull()
                if (bytes == null) { skipped++; continue }
                val entry = ZipEntry(e.path)
                entry.time = e.file.lastModified().coerceAtLeast(0L)
                zip.putNextEntry(entry)
                zip.write(bytes)
                zip.closeEntry()
                written++
            }
            val man = ZipEntry(MANIFEST_NAME)
            man.time = created
            zip.putNextEntry(man)
            zip.write(manifestText(app, created, written).toByteArray(Charsets.UTF_8))
            zip.closeEntry()
        }
        return WriteResult(written, skipped)
    }

    // ---------- パスの検証 ----------

    /**
     * ファイルのエントリー名として受け付けるか。受け付ければそのまま、駄目なら null。
     * 4 つの置き場所の直下より深い相対パスだけを認め、..・.・空の区切り・バックスラッシュ・
     * 絶対パスは弾く（ZIP の細工で置き場所の外へ書かせないため）。
     */
    fun validatePath(name: String): String? {
        if (name.isEmpty() || name.length > 512) return null
        if (name.contains('\\')) return null
        if (name.startsWith("/")) return null
        val parts = name.split('/')
        if (parts.size < 2) return null
        if (parts[0] !in PREFIXES) return null
        for (p in parts) if (p.isEmpty() || p == "." || p == "..") return null
        return name
    }

    /** フォルダのエントリー名（末尾が / ）として受け付けるか（中身は作らず、検査だけに使う） */
    private fun validateDirPath(name: String): Boolean {
        val stripped = name.removeSuffix("/")
        if (stripped.isEmpty() || stripped.contains('\\') || stripped.startsWith("/")) return false
        val parts = stripped.split('/')
        if (parts[0] !in PREFIXES) return false
        for (p in parts) if (p.isEmpty() || p == "." || p == "..") return false
        return true
    }

    // ---------- 読み込み・検証 ----------

    private fun jsonString(text: String, key: String): String? =
        Regex("\"" + Regex.escape(key) + "\"\\s*:\\s*\"([^\"]*)\"").find(text)?.groupValues?.get(1)

    private fun jsonLong(text: String, key: String): Long? =
        Regex("\"" + Regex.escape(key) + "\"\\s*:\\s*(-?\\d+)").find(text)?.groupValues?.get(1)?.toLongOrNull()

    /**
     * ZIP を開いて全体を検証する。manifest が無い・形式が違う・件数が合わないものは NotBackup、
     * 形式の版が新しいものは NewerVersion、危ないパスが 1 つでもあれば Unsafe。
     * どれでも、ここでは何も書かない。
     */
    fun inspect(zipFile: File): Result {
        val zf = try { ZipFile(zipFile) } catch (e: Exception) { return Result.NotBackup }
        zf.use {
            val manEntry = zf.getEntry(MANIFEST_NAME) ?: return Result.NotBackup
            if (manEntry.size > 64 * 1024) return Result.NotBackup
            val text = try {
                zf.getInputStream(manEntry).use { it.readBytes().toString(Charsets.UTF_8) }
            } catch (e: Exception) { return Result.NotBackup }
            if (jsonString(text, "format") != FORMAT) return Result.NotBackup
            val version = jsonLong(text, "version") ?: return Result.NotBackup
            if (version > FORMAT_VERSION) return Result.NewerVersion
            if (version < 1) return Result.NotBackup
            val declared = jsonLong(text, "files") ?: return Result.NotBackup
            var count = 0
            var total = 0L
            val paths = ArrayList<String>()
            val entries = zf.entries()
            while (entries.hasMoreElements()) {
                val e = entries.nextElement()
                if (e.name == MANIFEST_NAME) continue
                if (e.isDirectory) {
                    if (!validateDirPath(e.name)) return Result.Unsafe
                    continue
                }
                val v = validatePath(e.name) ?: return Result.Unsafe
                count++
                if (count > MAX_ENTRIES) return Result.NotBackup
                total += e.size
                if (total > MAX_TOTAL_BYTES) return Result.NotBackup
                // 申告された大きさ（中央ディレクトリの値）は細工で小さく偽れるため、信じない。
                // 中身を最後まで実際に読み、実バイト数で上限を数え直す。ついでに CRC32 も
                // 自前で数えて申告値と比べる（ZipFile の読み取りは CRC を照合しないため、
                // 壊れたエントリーを書き込み前にここで弾く＝書き込みは検証が全部通ってからだけ）
                var actual = 0L
                try {
                    val crc = java.util.zip.CRC32()
                    zf.getInputStream(e).use { input ->
                        val buf = ByteArray(64 * 1024)
                        while (true) {
                            val r = input.read(buf)
                            if (r < 0) break
                            crc.update(buf, 0, r)
                            actual += r
                            if (actual > MAX_TOTAL_BYTES) return Result.NotBackup
                        }
                    }
                    if (e.crc != -1L && crc.value != e.crc) return Result.NotBackup
                } catch (ex: Exception) {
                    return Result.NotBackup
                }
                total = total - e.size + actual
                if (total > MAX_TOTAL_BYTES) return Result.NotBackup
                paths += v
            }
            if (declared != count.toLong()) return Result.NotBackup // 件数の合わないものは壊れているとして断る
            val created = jsonLong(text, "created") ?: 0L
            val app = jsonString(text, "app") ?: ""
            return Result.Ok(Parsed(app, created, count, total, paths))
        }
    }

    // ---------- 復元（退避と書き込み） ----------

    /** 退避先のフォルダ名 */
    fun safetyDirName(stamp: String) = "pre-restore-$stamp"

    private fun copyRecursively(src: File, dst: File) {
        if (src.isDirectory) {
            if (!dst.mkdirs() && !dst.isDirectory) throw IOException("cannot create $dst")
            for (child in src.listFiles() ?: emptyArray()) copyRecursively(child, File(dst, child.name))
        } else {
            dst.parentFile?.mkdirs()
            src.inputStream().use { input -> dst.outputStream().use { input.copyTo(it) } }
        }
    }

    /**
     * 今の 4 つの置き場所の中身を files/pre-restore-<stamp>/ へ退避し、元の場所は空に戻す。
     * 退避先を返せたら成功。失敗したら、退避できた分は元へ戻してから null を返す
     * （呼び出し側は null なら復元自体をやめるので、何も変わっていない状態になる）。
     * 同じ stamp の退避先が既にあれば、名前の後ろに番号を付けて避ける。
     */
    fun preserve(filesDir: File, stamp: String): File? {
        var safety = File(filesDir, safetyDirName(stamp))
        var n = 2
        while (safety.exists()) { safety = File(filesDir, safetyDirName(stamp) + "-" + n); n++ }
        if (!safety.mkdirs() && !safety.isDirectory) return null
        val done = ArrayList<String>() // 完全に退避できた置き場所
        var copying: String? = null // コピー途中の置き場所（この間は原本が正）
        try {
            for (prefix in PREFIXES) {
                val src = File(filesDir, prefix)
                if (!src.exists()) continue
                val dst = File(safety, prefix)
                if (src.renameTo(dst)) {
                    done += prefix
                } else {
                    copying = prefix
                    copyRecursively(src, dst)
                    done += prefix
                    copying = null
                    if (!src.deleteRecursively()) throw IOException("cannot clear $src")
                }
                File(filesDir, prefix).mkdirs() // 元の場所は空で作り直す（RomStore の前提に合わせる）
            }
            return safety
        } catch (e: Exception) {
            // 失敗したら元へ戻す。コピー途中だった置き場所は原本が正なので、写しの方を消す
            copying?.let { runCatching { File(safety, it).deleteRecursively() } }
            for (prefix in done) {
                val dst = File(safety, prefix)
                val src = File(filesDir, prefix)
                runCatching { src.deleteRecursively() }
                runCatching {
                    if (!dst.renameTo(src)) { copyRecursively(dst, src); dst.deleteRecursively() }
                }
            }
            if (done.isEmpty() && copying == null) runCatching { safety.deleteRecursively() }
            return null
        }
    }

    /**
     * 検証済みの ZIP を files/ へ書き出す。書く前に全エントリーのパスをもう一度検証し、
     * 1 つでも危ないものがあれば UnsafeException で何も書かない。
     * 各ファイルは一時ファイルへ書いてから名前を付け替える（途中で止まっても半端な
     * ファイルが残らないように）。置き場所の中身は preserve で空になっている前提で、
     * アーカイブに無いファイルはここには残らない（置き換えになる）。
     */
    fun extract(zipFile: File, filesDir: File): Int {
        val zf = ZipFile(zipFile)
        var written = 0
        zf.use {
            val files = ArrayList<ZipEntry>()
            val entries = zf.entries()
            while (entries.hasMoreElements()) {
                val e = entries.nextElement()
                if (e.name == MANIFEST_NAME || e.isDirectory) continue
                validatePath(e.name) ?: throw UnsafeException()
                files += e
            }
            if (files.size > MAX_ENTRIES) throw IOException("too many entries")
            var totalBytes = 0L
            for (e in files) {
                val target = File(filesDir, e.name)
                // 検証を通った名前でも、正規化した置き場所が接頭辞の中であることを確かめる
                val prefixRoot = File(filesDir, e.name.substringBefore('/')).canonicalFile
                if (!target.canonicalFile.path.startsWith(prefixRoot.path + File.separator)) throw UnsafeException()
                target.parentFile?.mkdirs()
                val tmp = File(target.path + ".mgbatmp")
                // 実際に解けた量で上限を数える（inspect の申告サイズだけに頼らない：
                // 細工された ZIP では申告と実量が食い違うことがあるため）。超えたら
                // 一時ファイルを消して中止する（対象へはまだ何も書いていない）
                val copied = try {
                    zf.getInputStream(e).use { input ->
                        tmp.outputStream().use { out ->
                            val buf = ByteArray(64 * 1024)
                            var n = 0L
                            while (true) {
                                val r = input.read(buf)
                                if (r < 0) break
                                n += r
                                if (totalBytes + n > MAX_TOTAL_BYTES) throw IOException("backup too large")
                                out.write(buf, 0, r)
                            }
                            n
                        }
                    }
                } catch (t: Throwable) {
                    tmp.delete()
                    throw t
                }
                totalBytes += copied
                if (!tmp.renameTo(target)) { tmp.copyTo(target, overwrite = true); tmp.delete() }
                // 復元したファイルの更新時刻は、バックアップ時点の時刻へ戻す。
                // 「いま」の時刻のままにすると、古い中身が同期で「端末側が新しい」
                // と判定され、同期先の新しい進行を黙って上書きしてしまう
                if (e.time > 0) runCatching { target.setLastModified(e.time) }
                written++
            }
        }
        return written
    }

    /** SAF の中身を一時ファイルへ写す（画面側の共用。上限を超えたら false） */
    fun stageTo(input: InputStream, dest: File, maxBytes: Long): Boolean {
        var total = 0L
        val buf = ByteArray(64 * 1024)
        dest.outputStream().buffered().use { out ->
            while (true) {
                val r = input.read(buf)
                if (r < 0) break
                total += r
                if (total > maxBytes) return false
                out.write(buf, 0, r)
            }
        }
        return true
    }
}
