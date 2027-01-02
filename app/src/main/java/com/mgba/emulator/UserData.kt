package com.mgba.emulator

import android.content.Context
import android.os.Environment
import java.io.File

/**
 * 利用者のデータ（セーブ・ステート・ラベル・ボックスアート・チートなど、アプリ本体の
 * 既定データ以外のもの）の置き場所。
 *
 * 置き場所は内蔵ストレージ直下の専用フォルダー「mGBA」（ダウンロードの中ではない）で、
 * 種類ごとの下位フォルダーに分ける。ファイルマネージャーからそのまま開ける。
 *   mGBA/saves      電池セーブ
 *   mGBA/states     ステートセーブと画面写真
 *   mGBA/backups    セーブの自動バックアップ
 *   mGBA/profiles   セーブのプロファイル（使い分け）
 *   mGBA/roms       アプリ内に取り込んだ ROM
 *   mGBA/thumbs     一覧の画面写真・ボックスアート・ラベル
 *   mGBA/patches    ROM ごとのパッチ
 *   mGBA/cheats     チート
 *   mGBA/scripts    スクリプト
 *   mGBA/movies     録画
 *   mGBA/bios       利用者が用意した BIOS
 *   mGBA/companion  コンパニオンのデータ
 *   mGBA/saveedit   セーブエディタのプラグイン
 *   mGBA/skins      スキン
 *   mGBA/borders    枠（ボーダー）
 *   mGBA/souldoll   そうるどーる（周辺機器）のデータ
 *   mGBA/log        ログ（種類別の下位フォルダー。置き場所の詳細は [CrashLog]）
 *   直下のファイル: ラベル・ボックスアートの索引の写し（repo_index_*.json、cart_labels.json）、
 *                   ターボファイルのデータ（turbofile）
 *
 * この場所への読み書きは「すべてのファイルへのアクセス」の許可が要る。許可が無い間は
 * 従来どおりアプリ内の保存領域（files/）を使い、許可が得られた後の起動時に
 * [migrate] が古い場所のものを新しい場所へ移す（移動したときだけ知らせる）。
 *
 * アプリ本体のもの（openbios、互換データベース、ROM 名の索引、設定の控え、
 * 起動印など）は files/ に残す。設定値そのもの（SharedPreferences）も対象外。
 * ログはこの基点の下の log フォルダーに置く（旧来 files/logs にあったものは
 * [CrashLog.migrate] が移す）。
 */
object UserData {

    /** 内蔵ストレージ直下の専用フォルダー名（ダウンロード配下にはしない） */
    const val FOLDER_NAME = "mGBA"

    private const val PREFS = "userdata"
    private const val KEY_MOVED_NOTICE = "movedNoticePath"

    /** 移す下位フォルダー（files/ での名前と新しい場所での名前は同じ） */
    val DIRS = listOf(
        "roms", "saves", "backups", "profiles", "states", "thumbs",
        "patches", "cheats", "scripts", "movies", "bios",
        "companion", "saveedit", "skins", "borders", "souldoll", "log",
    )

    /** 移す直下のファイル */
    val FILES = listOf(
        "repo_index_labels.json", "repo_index_boxart.json", "cart_labels.json", "turbofile",
    )

    /** 新しい場所の最上位（許可の有無にかかわらず、この場所そのものを指す） */
    fun externalRoot(): File = File(Environment.getExternalStorageDirectory(), FOLDER_NAME)

    /** 新しい場所を使える状態か（すべてのファイルへのアクセスがあるか） */
    fun isExternal(context: Context): Boolean = Folders.hasAllFiles(context)

    /**
     * 利用者データの最上位。新しい場所を使えるときはそちら、使えない間は従来の files/。
     * 許可が後から取り消されても、データ自体は新しい場所に残る（読み書きは許可が戻るまでできない）。
     */
    fun root(context: Context): File =
        if (isExternal(context)) externalRoot().apply { mkdirs() } else context.filesDir

    /** 種類ごとの下位フォルダー */
    fun dir(context: Context, name: String): File = File(root(context), name).apply { mkdirs() }

    /** 最上位の直下のファイル */
    fun file(context: Context, name: String): File = File(root(context), name)

    // ── 移動 ────────────────────────────────────────────────────────────────

    private val lock = Any()
    @Volatile private var running = false

    /** 起動時に裏で移動を試す（App から呼ぶ。二重には走らせない） */
    fun migrateAsync(context: Context) {
        synchronized(lock) { if (running) return; running = true }
        val app = context.applicationContext
        Thread {
            // プロセスをまたいで直列化する（F-502）：この移行は全プロセスの
            // 起動で走るため、プロセス内の印だけでは別プロセスの移行や同期と
            // 同時に走り、同じファイルを奪い合うことがあった
            try {
                SyncLock.withCrossProcessLock(app) { migrate(app) }
            } catch (t: Throwable) { /* 移動の失敗で起動を止めない */ }
            synchronized(lock) { running = false }
        }.start()
    }

    /**
     * 古い場所（files/）に対象データがあれば新しい場所へ移し、古い場所からは消す。
     * 両方にあるファイルは、中身のある方・新しい方を残す（空・初期化形より実データを優先する
     * 既存の考え方に合わせ、空でない方を優先し、同等なら新しい方を取る）。
     * 1 件でも移したら移動先のパスを返し、知らせるために控えておく。移すものが
     * 無い・新しい場所を使えない場合は null。
     */
    fun migrate(context: Context): String? {
        if (!isExternal(context)) return null
        val oldRoot = context.filesDir
        val newRoot = externalRoot()
        if (oldRoot.absolutePath == newRoot.absolutePath) return null
        var moved = false
        // 移行で負けた側の中身の控え置き場（F-497）
        val preserveRoot = File(newRoot, "backups/migration")
        for (name in DIRS) {
            val src = File(oldRoot, name)
            if (!src.isDirectory) continue
            val dst = File(newRoot, name)
            if (moveTree(src, dst, preserveRoot, name)) moved = true
            // 空になった古いフォルダーは消す（中身が残る場合はそのまま残す）
            if (src.exists() && (src.listFiles()?.isEmpty() != false)) src.delete()
        }
        for (name in FILES) {
            val src = File(oldRoot, name)
            if (!src.isFile) continue
            val dst = File(newRoot, name)
            if (moveOne(src, dst, preserveRoot, name)) moved = true
        }
        if (!moved) return null
        val path = newRoot.absolutePath
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .edit().putString(KEY_MOVED_NOTICE, path).apply()
        return path
    }

    /** 移動したことを知らせる控えを取り出す（取り出したら消す。出ていなければ null） */
    fun takeMovedNotice(context: Context): String? {
        val p = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val path = runCatching { p.getString(KEY_MOVED_NOTICE, null) }.getOrNull() ?: return null
        p.edit().remove(KEY_MOVED_NOTICE).apply()
        return path
    }

    /** フォルダーの中身を再帰的に移す。1 件でも移したら true */
    private fun moveTree(src: File, dst: File, preserveRoot: File, relBase: String): Boolean {
        var moved = false
        for (f in src.listFiles().orEmpty()) {
            val target = File(dst, f.name)
            if (f.isDirectory) {
                if (moveTree(f, target, preserveRoot, "$relBase/${f.name}")) moved = true
                if (f.exists() && (f.listFiles()?.isEmpty() != false)) f.delete()
            } else if (f.isFile) {
                if (moveOne(f, target, preserveRoot, "$relBase/${f.name}")) moved = true
            }
        }
        return moved
    }

    /**
     * ファイルの中身が初期化形（全部同じ値）か。判定は
     * [SaveConvert.looksEmpty] と同じ（空も初期化形側に数える）だが、
     * 大きなファイルでも丸ごと読み込まないよう、違う値が出た時点で打ち切る。
     * 読めなかったときは初期化形とはみなさない（実データ側として扱う）。
     */
    private fun isInitializedForm(f: File): Boolean {
        if (f.length() == 0L) return true
        return runCatching {
            f.inputStream().use { input ->
                val first = input.read()
                if (first < 0) {
                    true
                } else {
                    var allSame = true
                    val buf = ByteArray(64 * 1024)
                    while (allSame) {
                        val n = input.read(buf)
                        if (n < 0) break
                        for (i in 0 until n) {
                            if (buf[i] != first.toByte()) { allSame = false; break }
                        }
                    }
                    allSame
                }
            }
        }.getOrDefault(false)
    }

    /**
     * ファイル 1 件を移す。移動先が無ければそのまま移す。両方ある場合は
     * 勝った方を移動先に残し、元の場所のものは必ず消す（移せたら true）。
     * 勝敗は「空でない方・新しい方」だが、片方だけが実データ（空でも
     * 初期化形でもない中身）の場合は、時刻によらず実データが勝つ
     * （FolderSave・SaveSync と同じ「実データは初期化形に負けない」仕様）。
     * 負けた側の中身が勝った側と違う場合は、消す前に控え
     * （backups/migration/ 配下）へ残す（F-497：時刻比べだけで別の
     * 中身を黙って消さないため）。
     */
    private fun moveOne(src: File, dst: File, preserveRoot: File, relPath: String): Boolean {
        if (!src.isFile) return false
        dst.parentFile?.mkdirs()
        if (dst.isFile) {
            val srcReal = src.length() > 0L && !isInitializedForm(src)
            val dstReal = dst.length() > 0L && !isInitializedForm(dst)
            val srcWins = if (srcReal != dstReal) srcReal
                else src.length() > 0L && (dst.length() == 0L || src.lastModified() >= dst.lastModified())
            if (!srcWins) {
                // 移動先の方が実物：中身が違う場合だけ控えへ残してから、
                // 元の場所のものを消す（移動はしていないので false）
                if (src.length() > 0L && !sameContent(src, dst)) preserveCopy(src, preserveRoot, relPath)
                src.delete()
                return false
            }
            if (dst.length() > 0L && !sameContent(src, dst)) preserveCopy(dst, preserveRoot, relPath)
            dst.delete()
        }
        if (src.renameTo(dst)) return true
        // 別の保存領域をまたぐ移動などで rename できないときは、写してから消す。
        // 写しは同じフォルダーの一時ファイルへ書き、長さがそろってから
        // 名前を付け替える（F-499：移動先へ直接書くと、途中で止まったときに
        // 欠けたファイルが新しい時刻で残り、次回の移行で勝ってしまう）
        val tmp = File(dst.path + ".mgbatmp")
        val copied = runCatching {
            tmp.delete()
            src.inputStream().use { input -> tmp.outputStream().use { input.copyTo(it) } }
            tmp.setLastModified(src.lastModified())
            tmp.isFile && tmp.length() == src.length()
        }.getOrDefault(false)
        if (copied) {
            val placed = if (tmp.renameTo(dst)) true else runCatching {
                tmp.copyTo(dst, overwrite = true)
                tmp.delete()
                dst.isFile && dst.length() == src.length()
            }.getOrDefault(false)
            if (placed) {
                src.delete()
                return true
            }
        }
        tmp.delete()
        return false
    }

    /** 2 つのファイルの中身が同じか（長さが違えば即不同。同じなら MD5 で比べる） */
    private fun sameContent(a: File, b: File): Boolean {
        if (a.length() != b.length()) return false
        val ha = md5Hex(a) ?: return false
        val hb = md5Hex(b) ?: return false
        return ha.equals(hb, ignoreCase = true)
    }

    private fun md5Hex(file: File): String? = runCatching {
        val digest = java.security.MessageDigest.getInstance("MD5")
        file.inputStream().use { input ->
            val buf = ByteArray(64 * 1024)
            while (true) {
                val n = input.read(buf)
                if (n < 0) break
                digest.update(buf, 0, n)
            }
        }
        digest.digest().joinToString("") { "%02x".format(it) }
    }.getOrNull()

    /**
     * 移行で負けた側の中身を控えへ写す（[preserveRoot] の下に、元の相対
     * パスで置く）。同じ相対パスに違う中身の控えが既にある場合は、
     * 上書きせず ".2"、".3" と続ける（先の控えも残す）。
     */
    private fun preserveCopy(loser: File, preserveRoot: File, relPath: String) {
        runCatching {
            var keep = File(preserveRoot, relPath)
            var n = 2
            while (keep.isFile && !sameContent(keep, loser)) {
                keep = File(preserveRoot, "$relPath.$n")
                n++
            }
            if (keep.isFile) return // 同じ中身の控えが既にある
            keep.parentFile?.mkdirs()
            loser.copyTo(keep, overwrite = false)
            keep.setLastModified(loser.lastModified())
        }
    }
}
