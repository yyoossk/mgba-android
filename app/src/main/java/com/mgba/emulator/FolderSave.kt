package com.mgba.emulator

import android.content.Context
import android.net.Uri
import android.provider.DocumentsContract
import androidx.documentfile.provider.DocumentFile
import java.io.File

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

    /** 通常ファイルへの検証付き書き込み（一時ファイルに書いて読み戻し、そろってから入れ替える） */
    fun writeVerifiedFile(target: File, data: ByteArray): Boolean {
        val tmp = File(target.parentFile, target.name + ".mgbatmp")
        val wrote = runCatching {
            tmp.outputStream().use { it.write(data) }
            tmp.readBytes().contentEquals(data)
        }.getOrDefault(false)
        if (wrote) {
            if (runCatching { tmp.renameTo(target) }.getOrDefault(false)) return true
        }
        tmp.delete()
        // 入れ替えができないときは直接書く（書いたあと読み戻して確かめる）
        return runCatching {
            target.outputStream().use { it.write(data) }
            target.readBytes().contentEquals(data)
        }.getOrDefault(false)
    }

    private fun baseName(romName: String) = romName.substringBeforeLast('.')

    private fun find(dir: DocumentFile, name: String): DocumentFile? =
        dir.listFiles().firstOrNull { it.isFile && it.name.equals(name, ignoreCase = true) }

    /**
     * 起動時に見た、その場所のファイルの指紋（更新時刻：長さ）。終了時の
     * 書き戻しで、遊んでいる間に他のエミュレーターがそのファイルを
     * 変えていないか確かめるために使う（変えられていたら、書き戻す前に
     * 今のその場所の中身をバックアップへ残す）。
     */
    private val launchFingerprints = HashMap<String, String>()

    private fun fingerprint(modified: Long, length: Long) = "$modified:$length"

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
            val remote = listOf(sav, srm).filter { it.isFile && it.length() > 0 }.maxByOrNull { it.lastModified() }
            // その場所のファイルがあるのに読めなかったときは、判断できないので何もしない
            if (remote != null && !remote.canRead()) return false
            val remoteBytes = remote?.let { runCatching { it.readBytes() }.getOrNull() }
            if (remote != null && remoteBytes == null) return false
            if (remote != null) {
                launchFingerprints[entry.name] = fingerprint(remote.lastModified(), remote.length())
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
                    store.backupSave(entry.name) // 読み込む前に、今の写しを自動バックアップへ残す
                    local.parentFile?.mkdirs()
                    remote.copyTo(local, overwrite = true)
                    // 取り込んだ版を「いまの端末の版」として時刻と合意記録へ反映する。
                    // その場所の時刻のままにすると、他の同期が古い版へ差し戻す
                    val now = System.currentTimeMillis()
                    local.setLastModified(now)
                    remote.setLastModified(now)
                    launchFingerprints[entry.name] = fingerprint(now, remote.length())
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
            val remote = listOfNotNull(savDoc, srmDoc).filter { it.length() > 0 }.maxByOrNull { it.lastModified() }
            val remoteBytes = remote?.let { runCatching { context.contentResolver.openInputStream(it.uri)?.use { s -> s.readBytes() } }.getOrNull() }
            if (remote != null && remoteBytes == null) return false
            if (remote != null) {
                launchFingerprints[entry.name] = fingerprint(remote.lastModified(), remote.length())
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
                    local.writeBytes(bytes)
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
     * 終了時：今のセーブを、その場所のセーブファイルへ検証付きで書き戻す。どれかへ書けたら true。
     * 端末側の鍵（SyncLock.localLock）で直列化する（起動時の突き合わせと
     * 同時に走らないように。同期の実行全体を包む鍵は取らない）。
     * 起動時の指紋と今のその場所のファイルが違う（遊んでいる間に他の
     * エミュレーターが変えた）ときは、書き戻す前に今の中身をバックアップへ
     * 残す（どちらの進行も黙って消さない）。
     */
    fun writeBack(context: Context, entry: RomStore.RomEntry, data: ByteArray?): Boolean {
        SyncLock.localLock.lock()
        try {
            return writeBackLocked(context, entry, data)
        } finally {
            SyncLock.localLock.unlock()
        }
    }

    private fun writeBackLocked(context: Context, entry: RomStore.RomEntry, data: ByteArray?): Boolean = runCatching {
        if (data == null || data.isEmpty()) return false
        val uri = entry.uri ?: return false
        val base = baseName(entry.name)
        val store = RomStore(context)
        if (Folders.isFile(uri)) {
            val parent = File(uri.path ?: return false).parentFile ?: return false
            val sav = File(parent, "$base.sav")
            val srm = File(parent, "$base.srm")
            // 起動時からその場所が変わっていたら、今の中身を残してから書き戻す
            val current = listOf(sav, srm).filter { it.isFile && it.length() > 0 }.maxByOrNull { it.lastModified() }
            val expected = launchFingerprints[entry.name]
            if (current != null && expected != null &&
                fingerprint(current.lastModified(), current.length()) != expected
            ) {
                runCatching { current.readBytes() }.getOrNull()?.let { backupRealSave(context, store, entry, it) }
            }
            var any = false
            // 中身が今のデータと同じファイルは書き直さない（書き直すたびに
            // 更新時刻だけが進み、次の起動の突き合わせと同期の判定が
            // 「変わった」に倒れ続けるため。SAF 側の分岐と同じ扱い）
            fun writeIfChanged(f: File): Boolean {
                val same = f.isFile && runCatching { f.readBytes().contentEquals(data) }.getOrDefault(false)
                return if (same) true else writeVerifiedFile(f, data)
            }
            // .sav は基本の置き場所（無ければ作る。ただし .srm だけがあるときはそちらだけに合わせる）
            if (sav.exists() || !srm.exists()) { if (writeIfChanged(sav)) any = true }
            if (srm.exists()) { if (writeIfChanged(srm)) any = true }
            if (any) {
                val written = listOf(sav, srm).filter { it.isFile && it.length() > 0 }.maxByOrNull { it.lastModified() }
                if (written != null) {
                    launchFingerprints[entry.name] = fingerprint(written.lastModified(), written.length())
                }
            }
            any
        } else {
            val dir = parentDir(context, uri) ?: return false
            val savDoc = find(dir, "$base.sav")
            val srmDoc = find(dir, "$base.srm")
            val current = listOfNotNull(savDoc, srmDoc).filter { it.length() > 0 }.maxByOrNull { it.lastModified() }
            val expected = launchFingerprints[entry.name]
            if (current != null && expected != null &&
                fingerprint(current.lastModified(), current.length()) != expected
            ) {
                runCatching {
                    context.contentResolver.openInputStream(current.uri)?.use { s -> s.readBytes() }
                }.getOrNull()?.let { backupRealSave(context, store, entry, it) }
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
                if (SaveSync.writeVerified(context, dir, t, data)) any = true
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
     * .sav / .srm のうち中身のある新しいほう）が実物。その場所にまだファイルが無いときは、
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
            val remote = listOf(sav, srm).filter { it.isFile && it.length() > 0 }.maxByOrNull { it.lastModified() }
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
                val remote = listOfNotNull(savDoc, srmDoc).filter { it.length() > 0 }.maxByOrNull { it.lastModified() }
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
