package com.mgba.emulator

import android.content.Context
import android.net.Uri
import android.provider.DocumentsContract
import androidx.documentfile.provider.DocumentFile
import java.io.File
import java.util.concurrent.locks.ReentrantLock

/**
 * フォルダのゲームのセーブは、その場所にあるセーブファイル（ROM の隣の .sav / .srm）自体を使う。
 * RetroArch など他のエミュレーターがそのファイルを読むのと同じく、このアプリも
 * 起動時にそのファイルの中身で始め、終了時にそのファイルへ書き戻す。
 * アプリ内のセーブ（files/saves）は、コアに渡すための作業用の写しと、
 * クラウド等の同期が扱う中身の置き場所として残るが、「どのセーブで遊ぶか」は常にその場所のファイルで決まる。
 *
 *   ・起動時（syncAtLaunch）：本体の写しとその場所のファイルを突き合わせ、引き継ぐほうを決めてから始める
 *   ・終了時（writeBack）：今のセーブを、その場所の .sav / .srm の両方（あるもの全て）へ検証付きで書き戻す。
 *     無ければ .sav を作る。書き方は SaveSync.writeVerified と同じ流儀（別ファイルに書いて読み戻してから入れ替える）
 * 突き合わせの決め方（launchAction）：
 *   ・その場所のセーブは .sav / .srm の両方を見て、実データのあるほうを優先する
 *     （新しいほう1件だけを見ると、後から置かれた初期化形が実データを押しつぶす）
 *   ・片方が空・初期化形（全部同じ値）でもう片方に実データがあるときは、時刻に関係なく実データのあるほうを引き継ぐ。
 *     初期化形が実データを押しつぶすことは、どちらの向きでも起きない
 *   ・両方に実データがあるとき（または両方初期化形のとき）は、新しいほうを引き継ぐ。引き継ぎ先は常にその場所のファイル
 *   ・その場所にセーブが無く、本体に実データがあるときは、その場所へ書き出してから始める（移行の引き継ぎ）
 * この突き合わせは起動のたびに行うので、現行の欠陥版が残した状態（本体だけ・その場所だけ・
 * 片方が初期化形）から新しい版で初めて起動したときも、その場で実データのあるほうへそろう。
 * 書き戻しには、そのフォルダへの書き込み許可が要る（RomStore.setRomFolder / scanRomFolder で残す）。
 * 許可が無い・提供者が書けないときは書き戻しが失敗するだけで、本体の写しは残る（次回起動時に書き出しを試み直す）。
 */
object FolderSave {

    enum class LaunchAction { ADOPT, FLUSH, NONE }

    /**
     * 起動時の突き合わせ（純粋関数）。[local] は本体の写しの中身、[remote] はその場所のファイルの中身。
     * 無い・読めなかったときは null。戻り値：ADOPT＝その場所の中身を本体へ読み込む、
     * FLUSH＝本体の中身をその場所へ（検証付きで）書き出す、NONE＝何もしない。
     * 時刻の誤差 2 秒は、従来の syncIn と同じ物差し（書き戻し直後の時刻のずれを「新しい」と誤らないため）
     */
    fun launchAction(local: ByteArray?, remote: ByteArray?, localModified: Long, remoteModified: Long): LaunchAction {
        val localReal = local != null && local.isNotEmpty() && !SaveConvert.looksEmpty(local)
        val remoteReal = remote != null && remote.isNotEmpty() && !SaveConvert.looksEmpty(remote)
        if (remote == null || remote.isEmpty()) {
            // その場所にセーブが無い：本体に実データがあれば、その場所へ書き出して引き継ぐ
            return if (localReal) LaunchAction.FLUSH else LaunchAction.NONE
        }
        if (local == null || local.isEmpty()) return LaunchAction.ADOPT
        if (localReal && !remoteReal) return LaunchAction.FLUSH // その場所が初期化形 → 実データのある本体を優先
        if (!localReal && remoteReal) return LaunchAction.ADOPT // 本体が初期化形 → 実データのあるその場所を優先
        if (!localReal && !remoteReal) return LaunchAction.ADOPT // 両方とも実データなし → その場所が正
        // 両方実データ：新しいほう。同程度ならその場所（ADOPT）
        return if (localModified > remoteModified + 2000L) LaunchAction.FLUSH else LaunchAction.ADOPT
    }

    /**
     * 通常ファイルへの検証付き書き込み（一時ファイルに書いて読み戻し、そろってから入れ替える）。
     * 入れ替えができないときは、対象を消さず控えの名前（対象名＋接尾辞＋".bak"）へ
     * 退けてから入れ直す。直接書きは対象の名前が空いたところへだけ行い、
     * 失敗したら中途半端な対象は消して控えを元の名前へ戻すので、失敗・強制終了で
     * 中途半端なファイルが本物のセーブとして残らない。
     */
    fun writeVerifiedFile(target: File, data: ByteArray, tmpSuffix: String = ".mgbatmp"): Boolean {
        val tmp = File(target.parentFile, target.name + tmpSuffix)
        val bak = File(target.parentFile, target.name + tmpSuffix + ".bak")
        // 前回の入れ替えが途中で止まっていたときの後始末
        if (bak.exists()) {
            when {
                !target.exists() -> {
                    // 対象が無い：そろった一時があればそれを入れ、無ければ控え（元の実物）を戻す
                    if (runCatching { tmp.renameTo(target) }.getOrDefault(false)) bak.delete()
                    else runCatching { bak.renameTo(target) }
                }
                tmp.exists() -> {
                    // 対象・一時・控えが揃っている＝直接書きの途中で止まった疑い。
                    // 対象は中途半端かもしれないので消し、そろった一時を入れる。
                    // 入れられなければ控え（元の実物）を戻す
                    target.delete()
                    if (runCatching { tmp.renameTo(target) }.getOrDefault(false)) bak.delete()
                    else runCatching { bak.renameTo(target) }
                }
                else -> bak.delete() // 入れ替え完了後の消し残し
            }
        }
        val wrote = runCatching {
            tmp.outputStream().use { it.write(data) }
            tmp.readBytes().contentEquals(data)
        }.getOrDefault(false)
        if (!wrote) {
            // 一時ファイルへそろえて書けないときは、対象へは触らない
            tmp.delete()
            return false
        }
        if (runCatching { tmp.renameTo(target) }.getOrDefault(false)) return true
        // 入れ替えができない：対象を消さず、控えの名前へ退けてから入れ直す
        if (target.exists()) {
            bak.delete()
            if (!runCatching { target.renameTo(bak) }.getOrDefault(false)) {
                // 退避もできない：対象はそのまま残し、予備（tmp）は回復用に残す
                return false
            }
        }
        if (runCatching { tmp.renameTo(target) }.getOrDefault(false)) {
            bak.delete()
            return true
        }
        // それでも入れ替えできない：対象の名前が空いているところへ直接書き、
        // 書いたあと読み戻して確かめる（対象の実物は控えの名前で残っている）
        val direct = runCatching {
            target.outputStream().use { it.write(data) }
            target.readBytes().contentEquals(data)
        }.getOrDefault(false)
        if (direct) {
            tmp.delete()
            bak.delete()
            return true
        }
        // 直接書きも失敗：中途半端な対象は消し、控え（元の実物）を元の名前へ戻す
        target.delete()
        if (bak.exists()) runCatching { bak.renameTo(target) }
        return false
    }

    private fun baseName(romName: String) = romName.substringBeforeLast('.')

    private fun find(dir: DocumentFile, name: String): DocumentFile? =
        dir.listFiles().firstOrNull { it.isFile && it.name.equals(name, ignoreCase = true) }

    /**
     * 起動時に見た、その場所のファイル（.sav / .srm の両方）の指紋
     * （名前：更新時刻：中身の MD5 の並び）。終了時の書き戻しで、遊んでいる
     * 間に他のエミュレーターがそのファイルを変えていないか確かめるために
     * 使う（変えられていたら、書き戻す前に今のその場所の中身をバックアップ
     * へ残す）。時刻と長さだけでは、外部の書き換えが時刻の分解能内で同じ
     * 時刻に丸められると中身の変化を見逃すため、中身のハッシュも含める。
     */
    private val launchFingerprints = HashMap<String, String>()

    private fun md5Hex(bytes: ByteArray): String =
        java.security.MessageDigest.getInstance("MD5").digest(bytes)
            .joinToString("") { "%02x".format(it) }

    /** 指紋の材料（名前、更新時刻、中身）から指紋文字列を作る */
    private fun fingerprintOf(parts: List<Triple<String, Long, ByteArray>>): String =
        parts.sortedBy { it.first }.joinToString("|") { (name, modified, bytes) ->
            "$name:$modified:${bytes.size}:${md5Hex(bytes)}"
        }

    /** 実ファイルの一覧から指紋を作る（読めないファイルがあれば null） */
    private fun fileFingerprint(files: List<File>): String? {
        val parts = ArrayList<Triple<String, Long, ByteArray>>()
        for (f in files) {
            if (!f.isFile || f.length() <= 0) continue
            val b = runCatching { f.readBytes() }.getOrNull() ?: return null
            parts += Triple(f.name, f.lastModified(), b)
        }
        return if (parts.isEmpty()) null else fingerprintOf(parts)
    }

    /**
     * その場所の候補（ファイルと中身）から、突き合わせの相手を選ぶ。
     * 実データ（空・初期化形でない中身）があるほうを優先し、同種の中では
     * 新しいほう。新しいほう1件だけを見ると、実データの .srm より後に
     * 置かれた初期化形の .sav だけが相手になり、実データが初期化形に
     * 押しつぶされる（2026-12-29 の監査）。
     */
    private fun <T> pickRealFirst(
        cands: List<Pair<T, ByteArray>>,
        modified: (T) -> Long
    ): Pair<T, ByteArray>? {
        if (cands.isEmpty()) return null
        val real = cands.filter { !SaveConvert.looksEmpty(it.second) }
        val pool = if (real.isNotEmpty()) real else cands
        return pool.maxByOrNull { modified(it.first) }
    }

    /** その場所のファイルの中身を、アプリのバックアップ置き場へ残す（上書きで失わないため） */
    private fun backupRealSave(context: Context, store: RomStore, entry: RomStore.RomEntry, bytes: ByteArray) {
        if (bytes.isEmpty()) return
        runCatching {
            val dir = File(UserData.dir(context, "backups"), store.saveKey(entry.name)).apply { mkdirs() }
            val stamp = java.text.SimpleDateFormat("yyyyMMdd_HHmmss", java.util.Locale.JAPAN)
                .format(java.util.Date())
            File(dir, "${stamp}_folder.sav").writeBytes(bytes)
        }
    }

    /** ROM の入っているフォルダ（file:// は実フォルダ、SAF は文書 ID の親） */
    private fun parentDir(context: Context, entryUri: Uri): DocumentFile? {
        if (Folders.isFile(entryUri)) return entryUri.path?.let { File(it).parentFile }?.let { DocumentFile.fromFile(it) }
        return runCatching {
            val docId = DocumentsContract.getDocumentId(entryUri)
            val parentId = docId.substringBeforeLast('/', "")
            if (parentId.isEmpty() || parentId == docId) return null
            val treeUri = DocumentsContract.buildTreeDocumentUri(entryUri.authority, DocumentsContract.getTreeDocumentId(entryUri))
            DocumentFile.fromTreeUri(context, DocumentsContract.buildDocumentUriUsingTree(treeUri, parentId))
        }.getOrNull()
    }

    /**
     * 起動時：本体の写しとその場所のファイルを突き合わせ、引き継ぐほうへそろえる。読み込んだら true。
     * 端末側の鍵（SyncLock.localLock）で直列化する（起動時の突き合わせと
     * 同期の端末側ファイル操作が同時に走ると、互いの書き換えを取り違えるため）。
     * 同期の実行全体を包む鍵（SyncLock.lock）は取らない：その鍵はネットワーク
     * 待ちを含む実行が握るため、主スレッドが待つと応答なしになる（2026-12-28）。
     */
    fun syncAtLaunch(context: Context, store: RomStore, entry: RomStore.RomEntry): Boolean {
        SyncLock.localLock.lock()
        try {
            return syncAtLaunchLocked(context, store, entry)
        } finally {
            SyncLock.localLock.unlock()
        }
    }

    private fun syncAtLaunchLocked(context: Context, store: RomStore, entry: RomStore.RomEntry): Boolean = runCatching {
        val uri = entry.uri ?: return false
        val local = store.saveFile(entry.name)
        val localBytes = if (local.exists()) runCatching { local.readBytes() }.getOrNull() else null
        val base = baseName(entry.name)
        if (Folders.isFile(uri)) {
            val parent = File(uri.path ?: return false).parentFile ?: return false
            val sav = File(parent, "$base.sav")
            val srm = File(parent, "$base.srm")
            // .sav / .srm の両方を読み、実データのあるほうを相手にする
            val existing = listOf(sav, srm).filter { it.isFile && it.length() > 0 }
            val cands = ArrayList<Pair<File, ByteArray>>()
            var unreadable = false
            for (f in existing) {
                val b = runCatching { f.readBytes() }.getOrNull()
                if (b == null) unreadable = true else cands += f to b
            }
            // その場所のファイルがあるのに読めなかったときは、判断できないので何もしない
            if (unreadable) return false
            val picked = pickRealFirst(cands) { it.lastModified() }
            val remote = picked?.first
            val remoteBytes = picked?.second
            if (picked != null) {
                fileFingerprint(existing)?.let { launchFingerprints[entry.name] = it }
            }
            // 中身が同じなら、時刻だけの違いで写し直さない（写し直すたびに
            // 更新時刻が進み、同期の判定が「変わった」に倒れ続けて、同じ中身を
            // 上げ直し続けるため）。時刻はその場所のファイルへそろえ、合意記録も
            // その時刻へ寄せる（取り込んだ版が正本であることは従来どおり記録する）
            if (remote != null && localBytes != null && remoteBytes != null && localBytes.contentEquals(remoteBytes)) {
                val t = remote.lastModified()
                if (local.lastModified() != t) local.setLastModified(t)
                SyncState.noteLocalReplaced(context, SyncState.FOLDER_SAVES, local.name, t)
                return false
            }
            when (launchAction(localBytes, remoteBytes, local.lastModified(), remote?.lastModified() ?: 0L)) {
                LaunchAction.ADOPT -> {
                    remote ?: return false
                    val bytes = remoteBytes ?: return false
                    store.backupSave(entry.name) // 読み込む前に、今の写しを自動バックアップへ残す
                    local.parentFile?.mkdirs()
                    // 直接の上書き（切り捨ててから書く）はしない：検証付き書き込みで
                    // 入れ替える。失敗したら本体の写しは元のまま残るので、取り込んだ
                    // 扱い（時刻・合意記録の更新）には進まない
                    if (!writeVerifiedFile(local, bytes)) return false
                    // 取り込んだ版を「いまの端末の版」として時刻と合意記録へ反映する。
                    // その場所の時刻のままにすると、他の同期が古い版へ差し戻す
                    val now = System.currentTimeMillis()
                    local.setLastModified(now)
                    remote.setLastModified(now)
                    fileFingerprint(listOf(sav, srm))?.let { launchFingerprints[entry.name] = it }
                    SyncState.noteLocalReplaced(context, SyncState.FOLDER_SAVES, local.name, now)
                    true
                }
                LaunchAction.FLUSH -> {
                    val data = localBytes ?: return false
                    // その場所の今の中身は、書き出す前にバックアップへ残す
                    if (remoteBytes != null && !remoteBytes.contentEquals(data)) {
                        backupRealSave(context, store, entry, remoteBytes)
                    }
                    val targets = listOf(sav, srm).filter { it.isFile }
                    if (targets.isEmpty()) writeVerifiedFile(sav, data)
                    else targets.forEach { writeVerifiedFile(it, data) }
                    false
                }
                LaunchAction.NONE -> false
            }
        } else {
            val dir = parentDir(context, uri) ?: return false
            val savDoc = find(dir, "$base.sav")
            val srmDoc = find(dir, "$base.srm")
            // .sav / .srm の両方を読み、実データのあるほうを相手にする
            val docs = listOfNotNull(savDoc, srmDoc).filter { it.length() > 0 }
            val cands = ArrayList<Pair<DocumentFile, ByteArray>>()
            var unreadable = false
            for (d in docs) {
                val b = runCatching {
                    context.contentResolver.openInputStream(d.uri)?.use { s -> s.readBytes() }
                }.getOrNull()
                if (b == null) unreadable = true else cands += d to b
            }
            // その場所のファイルがあるのに読めなかったときは、判断できないので何もしない
            if (unreadable) return false
            val picked = pickRealFirst(cands) { it.lastModified() }
            val remote = picked?.first
            val remoteBytes = picked?.second
            if (picked != null) {
                launchFingerprints[entry.name] =
                    fingerprintOf(cands.map { (d, b) -> Triple(d.name ?: "", d.lastModified(), b) })
            }
            // 中身が同じなら写し直さない（file:// 側と同じ。時刻だけの違いで
            // 書き換えると、同期の判定が「変わった」に倒れ続けるため）
            if (remote != null && localBytes != null && remoteBytes != null && localBytes.contentEquals(remoteBytes)) {
                val t = remote.lastModified()
                if (local.lastModified() != t) local.setLastModified(t)
                SyncState.noteLocalReplaced(context, SyncState.FOLDER_SAVES, local.name, t)
                return false
            }
            when (launchAction(localBytes, remoteBytes, local.lastModified(), remote?.lastModified() ?: 0L)) {
                LaunchAction.ADOPT -> {
                    remote ?: return false
                    val bytes = remoteBytes ?: return false
                    store.backupSave(entry.name)
                    local.parentFile?.mkdirs()
                    // 直接の上書き（切り捨ててから書く）はしない：検証付き書き込みで
                    // 入れ替える。失敗したら本体の写しは元のまま残るので、取り込んだ
                    // 扱い（時刻・合意記録の更新）には進まない（file:// 側と同じ）
                    if (!writeVerifiedFile(local, bytes)) return false
                    // 取り込んだ版を「いまの端末の版」として時刻と合意記録へ反映する
                    val now = System.currentTimeMillis()
                    local.setLastModified(now)
                    SyncState.noteLocalReplaced(context, SyncState.FOLDER_SAVES, local.name, now)
                    true
                }
                LaunchAction.FLUSH -> {
                    val data = localBytes ?: return false
                    // その場所の今の中身は、書き出す前にバックアップへ残す
                    if (remoteBytes != null && !remoteBytes.contentEquals(data)) {
                        backupRealSave(context, store, entry, remoteBytes)
                    }
                    val targets = listOfNotNull(savDoc, srmDoc)
                    if (targets.isEmpty()) {
                        dir.createFile("application/octet-stream", "$base.sav")?.let { SaveSync.writeVerified(context, dir, it, data) }
                    } else {
                        targets.forEach { SaveSync.writeVerified(context, dir, it, data) }
                    }
                    false
                }
                LaunchAction.NONE -> false
            }
        }
    }.getOrDefault(false)

    /**
     * writeBack どうしを直列化する専用の鍵。書き戻しは終了時・定期・
     * 差し替え時など複数の裏の糸から呼ばれ得て、同じ場所への検証付き
     * 書き込みが重なると互いの一時ファイルを消し合うため。端末側の鍵
     * （SyncLock.localLock）とは別物で、起動経路（主スレッド）はこの鍵を
     * 取らないため、遅い相手の応答待ちが起動を待たせることはない
     * （SaveSync の syncOutLock と同じ作法）。
     */
    private val writeBackLock = ReentrantLock()

    /**
     * writeBack 専用の一時ファイルの接尾辞。共有フォルダ（SaveSync の
     * 書き出し先）とフォルダゲームの置き場所が同じフォルダの場合、
     * syncOut の検証付き書き込み（接尾辞 ".mgbatmp"）と一時ファイル名が
     * 重なり、互いの一時ファイルを消し合うため、書き戻し側は名前を分ける。
     * ".mgbatmp" を含む形にしてあるので、一時ファイルとしての扱い
     * （同期の対象外、残った場合の掃除）は従来どおり効く。
     */
    private const val WRITEBACK_TMP_SUFFIX = ".mgbatmpwb"

    /**
     * 終了時：今のセーブを、その場所のセーブファイルへ検証付きで書き戻す。どれかへ書けたら true。
     * その場所（ROM の隣、SAF の相手側）の読み書きは端末側の鍵
     * （SyncLock.localLock）の外で行う（SyncLock の前提：端末側の鍵は
     * 同期先の読み書きの間は取らない。遅い SAF 提供者の応答待ちで、次の
     * 起動の主スレッドが localLock で無期限に待つことがないように）。
     * 鍵の中で行うのは、端末側の記録である起動時の指紋の照合・更新と、
     * 変わっていたときのバックアップ（端末側への書き込み）だけ。
     * 起動時の指紋と今のその場所のファイルが違う（遊んでいる間に他の
     * エミュレーターが変えた）ときは、書き戻す前に今の中身をバックアップへ
     * 残す（どちらの進行も黙って消さない）。
     */
    fun writeBack(context: Context, entry: RomStore.RomEntry, data: ByteArray?): Boolean {
        writeBackLock.lock()
        try {
            return writeBackInternal(context, entry, data)
        } finally {
            writeBackLock.unlock()
        }
    }

    private fun writeBackInternal(context: Context, entry: RomStore.RomEntry, data: ByteArray?): Boolean = runCatching {
        if (data == null || data.isEmpty()) return false
        val uri = entry.uri ?: return false
        val base = baseName(entry.name)
        val store = RomStore(context)
        if (Folders.isFile(uri)) {
            val parent = File(uri.path ?: return false).parentFile ?: return false
            val sav = File(parent, "$base.sav")
            val srm = File(parent, "$base.srm")
            // 起動時からその場所が変わっていたら、今の中身を残してから書き戻す
            // （指紋は .sav / .srm の両方・中身のハッシュまで見る）。
            // その場所の読み取りは相手側の読み取りなので、端末側の鍵の外で行う
            val existing = listOf(sav, srm).filter { it.isFile && it.length() > 0 }
            val currentFp = fileFingerprint(existing)
            val backupBytes = if (existing.isNotEmpty()) {
                val cands = existing.mapNotNull { f ->
                    runCatching { f.readBytes() }.getOrNull()?.let { f to it }
                }
                pickRealFirst(cands) { it.lastModified() }?.second
            } else null
            // 指紋の控え（端末側の記録）との照合と、バックアップ（端末側への
            // 書き込み）だけを端末側の鍵の中で行う
            SyncLock.withLocalLock {
                val expected = launchFingerprints[entry.name]
                if (backupBytes != null && expected != null && currentFp != expected) {
                    backupRealSave(context, store, entry, backupBytes)
                }
            }
            var any = false
            // 中身が今のデータと同じファイルは書き直さない（書き直すたびに
            // 更新時刻だけが進み、次の起動の突き合わせと同期の判定が
            // 「変わった」に倒れ続けるため。SAF 側の分岐と同じ扱い）
            fun writeIfChanged(f: File): Boolean {
                val same = f.isFile && runCatching { f.readBytes().contentEquals(data) }.getOrDefault(false)
                return if (same) true else writeVerifiedFile(f, data, WRITEBACK_TMP_SUFFIX)
            }
            // .sav は基本の置き場所（無ければ作る。ただし .srm だけがあるときはそちらだけに合わせる）
            if (sav.exists() || !srm.exists()) { if (writeIfChanged(sav)) any = true }
            if (srm.exists()) { if (writeIfChanged(srm)) any = true }
            if (any) {
                // 書き戻した後の指紋の材料は相手側の読み取りなので鍵の外で
                // 読み、端末側の記録への反映だけを鍵の中で行う
                val newFp = fileFingerprint(listOf(sav, srm))
                if (newFp != null) SyncLock.withLocalLock { launchFingerprints[entry.name] = newFp }
            }
            any
        } else {
            val dir = parentDir(context, uri) ?: return false
            val savDoc = find(dir, "$base.sav")
            val srmDoc = find(dir, "$base.srm")
            // 起動時からその場所が変わっていたら、今の中身を残してから書き戻す
            // （指紋は .sav / .srm の両方・中身のハッシュまで見る）。
            // 相手側の読み取りは端末側の鍵の外で行う
            val cands = ArrayList<Pair<DocumentFile, ByteArray>>()
            for (d in listOfNotNull(savDoc, srmDoc)) {
                if (d.length() <= 0) continue
                runCatching {
                    context.contentResolver.openInputStream(d.uri)?.use { s -> s.readBytes() }
                }.getOrNull()?.let { cands += d to it }
            }
            val currentFp = if (cands.isEmpty()) null
                else fingerprintOf(cands.map { (d, b) -> Triple(d.name ?: "", d.lastModified(), b) })
            val backupBytes = pickRealFirst(cands) { it.lastModified() }?.second
            // 指紋の控え（端末側の記録）との照合と、バックアップ（端末側への
            // 書き込み）だけを端末側の鍵の中で行う
            SyncLock.withLocalLock {
                val expected = launchFingerprints[entry.name]
                if (backupBytes != null && expected != null && currentFp != expected) {
                    backupRealSave(context, store, entry, backupBytes)
                }
            }
            val targets = ArrayList<DocumentFile>()
            // .srm だけがあるときは .sav を作らない（file:// 側の分岐と同じ。
            // 両方ある形になると、次回の読みで時刻勝負になってしまうため）
            if (savDoc != null || srmDoc == null) {
                (savDoc ?: dir.createFile("application/octet-stream", "$base.sav"))?.let { targets += it }
            }
            srmDoc?.let { targets += it }
            var any = false
            for (t in targets) {
                val same = runCatching { context.contentResolver.openInputStream(t.uri)?.use { it.readBytes() }?.contentEquals(data) }.getOrNull() == true
                if (same) { any = true; continue }
                if (SaveSync.writeVerified(context, dir, t, data, WRITEBACK_TMP_SUFFIX)) any = true
            }
            any
        }
    }.getOrDefault(false)

    /** ROM の入っているフォルダ（[parentDir] の公開版。名前変更の付け替えで使う） */
    fun parentOf(context: Context, entryUri: Uri): DocumentFile? = parentDir(context, entryUri)

    /**
     * 名前変更（RomRename）の事前確認：フォルダ側のセーブの付け替え先（新しい基名の .sav / .srm）が
     * 既にあれば true。そのセーブ自体が無い拡張子は数えない
     */
    fun sideSaveConflict(context: Context, entry: RomStore.RomEntry, newBase: String): Boolean = runCatching {
        val uri = entry.uri ?: return false
        val base = baseName(entry.name)
        if (newBase == base) return false
        // 大文字小文字だけの変更では、付け替え先に見えるのはそのゲーム自身のセーブなので衝突にしない
        if (newBase.equals(base, ignoreCase = true)) return false
        if (Folders.isFile(uri)) {
            val parent = File(uri.path ?: return false).parentFile ?: return false
            (File(parent, "$base.sav").isFile && File(parent, "$newBase.sav").exists()) ||
                (File(parent, "$base.srm").isFile && File(parent, "$newBase.srm").exists())
        } else {
            val dir = parentDir(context, uri) ?: return false
            (find(dir, "$base.sav") != null && find(dir, "$newBase.sav") != null) ||
                (find(dir, "$base.srm") != null && find(dir, "$newBase.srm") != null)
        }
    }.getOrDefault(false)

    /**
     * 名前変更（RomRename）に合わせて、フォルダ側のセーブ（ROM の隣の .sav / .srm）を
     * 新しい基名へ付け替える。戻り値は旧ファイル名 →（新ファイル名、新しい URI）。
     * 付け替え先が既にあるファイルは付け替えない（上書きしない）
     */
    fun renameSideSaves(context: Context, entry: RomStore.RomEntry, newBase: String): Map<String, Pair<String, Uri>> = runCatching {
        val out = LinkedHashMap<String, Pair<String, Uri>>()
        val uri = entry.uri ?: return out
        val base = baseName(entry.name)
        if (newBase == base) return out
        if (Folders.isFile(uri)) {
            val parent = File(uri.path ?: return out).parentFile ?: return out
            for (ext in listOf("sav", "srm")) {
                val src = File(parent, "$base.$ext")
                val dst = File(parent, "$newBase.$ext")
                if (src.isFile && !dst.exists() && runCatching { src.renameTo(dst) }.getOrDefault(false)) {
                    out[src.name] = dst.name to Uri.fromFile(dst)
                }
            }
        } else {
            val dir = parentDir(context, uri) ?: return out
            for (ext in listOf("sav", "srm")) {
                val doc = find(dir, "$base.$ext") ?: continue
                val newDocName = "$newBase.$ext"
                if (find(dir, newDocName) != null) continue
                val newUri = runCatching {
                    DocumentsContract.renameDocument(context.contentResolver, doc.uri, newDocName)
                }.getOrNull() ?: continue
                out[doc.name ?: "$base.$ext"] = newDocName to newUri
            }
        }
        out
    }.getOrDefault(emptyMap())

    /**
     * 名前変更（RomRename）の付け替え漏れの確認用：今あるフォルダ側のセーブの
     * ファイル名（.sav / .srm のうち実在するもの。SAF では実際の文書名）
     */
    fun existingSideSaveNames(context: Context, entry: RomStore.RomEntry): Set<String> = runCatching {
        val uri = entry.uri ?: return emptySet()
        val base = baseName(entry.name)
        if (Folders.isFile(uri)) {
            val parent = File(uri.path ?: return emptySet()).parentFile ?: return emptySet()
            listOf("$base.sav", "$base.srm").filter { File(parent, it).isFile }.toSet()
        } else {
            val dir = parentDir(context, uri) ?: return emptySet()
            listOfNotNull(find(dir, "$base.sav")?.name, find(dir, "$base.srm")?.name).toSet()
        }
    }.getOrDefault(emptySet())

    /** 「セーブデータの場所を開く」「セーブデータを共有する」で使う、そのゲームの実際のセーブの在りか */
    class SaveSpot(
        /** 表示と共有に使うファイル名 */
        val fileName: String,
        /** アプリ内のセーブファイル（実物が本体の写しのとき）。フォルダ側が実物のときは null */
        val internalFile: File?,
        /** フォルダ運用で、フォルダーを開くための文書 URI（開ける形にできなければ null） */
        val folderUri: Uri?,
        /** フォルダ運用のフォルダーの場所（表示用。開けなかったときに示す） */
        val folderLabel: String?,
        /** 実物を読む（SAF の読み取りを含むので、裏のスレッドで呼ぶこと） */
        val read: () -> ByteArray?,
    )

    /**
     * そのゲームの実際のセーブの在りかを返す。セーブがどこにも無ければ null。
     * フォルダ運用のゲームでは、その場所のセーブファイル（起動時の突き合わせと同じ選び方＝
     * .sav / .srm のうち実データのあるほうを優先し、同種の中では新しいほう）が実物。その場所にまだファイルが無いときは、
     * 本体の写し（files/saves）が今の実物なのでそちらを返す。
     */
    fun saveSpot(context: Context, store: RomStore, entry: RomStore.RomEntry): SaveSpot? {
        val internal = store.saveFile(entry.name)
        fun internalSpot(): SaveSpot? =
            if (internal.exists()) SaveSpot(internal.name, internal, null, null) { runCatching { internal.readBytes() }.getOrNull() } else null
        val uri = entry.uri ?: return internalSpot()
        val base = baseName(entry.name)
        if (Folders.isFile(uri)) {
            val parent = File(uri.path ?: return internalSpot()).parentFile ?: return internalSpot()
            val sav = File(parent, "$base.sav")
            val srm = File(parent, "$base.srm")
            // 起動時の突き合わせと同じ選び方（実データ優先、同種の中では新しいほう）
            val cands = ArrayList<Pair<File, ByteArray>>()
            for (f in listOf(sav, srm).filter { it.isFile && it.length() > 0 }) {
                runCatching { f.readBytes() }.getOrNull()?.let { cands += f to it }
            }
            val remote = pickRealFirst(cands) { it.lastModified() }?.first
            if (remote != null) {
                return SaveSpot(remote.name, null, folderDocUri(parent), parent.absolutePath) {
                    runCatching { remote.readBytes() }.getOrNull()
                }
            }
        } else {
            val dir = parentDir(context, uri)
            if (dir != null) {
                val savDoc = find(dir, "$base.sav")
                val srmDoc = find(dir, "$base.srm")
                // 起動時の突き合わせと同じ選び方（実データ優先、同種の中では新しいほう）
                val cands = ArrayList<Pair<DocumentFile, ByteArray>>()
                for (d in listOfNotNull(savDoc, srmDoc).filter { it.length() > 0 }) {
                    runCatching {
                        context.contentResolver.openInputStream(d.uri)?.use { s -> s.readBytes() }
                    }.getOrNull()?.let { cands += d to it }
                }
                val remote = pickRealFirst(cands) { it.lastModified() }?.first
                if (remote != null) {
                    val docUri = remote.uri
                    return SaveSpot(remote.name ?: "$base.sav", null, dir.uri, dir.uri.path) {
                        runCatching { context.contentResolver.openInputStream(docUri)?.use { s -> s.readBytes() } }.getOrNull()
                    }
                }
            }
        }
        // その場所にファイルがまだ無い：本体の写しが今の実物
        return internalSpot()
    }

    /** 実フォルダーを、端末のファイルの画面で開ける文書 URI にする（CrashLog.openFolder と同じ変換。対象外なら null） */
    fun folderDocUri(dir: File): Uri? = runCatching {
        val root = android.os.Environment.getExternalStorageDirectory().absolutePath
        val path = dir.absolutePath
        val rel = if (path.startsWith(root)) path.removePrefix(root).trimStart('/') else ""
        if (rel.isEmpty()) null
        else DocumentsContract.buildDocumentUri("com.android.externalstorage.documents", "primary:$rel")
    }.getOrNull()
}
