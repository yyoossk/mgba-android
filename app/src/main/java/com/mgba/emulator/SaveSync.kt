package com.mgba.emulator

import android.content.Context
import android.net.Uri
import androidx.documentfile.provider.DocumentFile
import java.io.File
import java.util.concurrent.locks.ReentrantLock

/**
 * 第28弾：電池セーブを、パソコンの mGBA・RetroArch と同じフォルダで共有する。
 *   ・起動するとき：フォルダの「ROM の名前.sav」（RetroArch は .srm）のほうが新しければ、それを使う
 *   ・止めたとき：今のセーブをフォルダに書く（.srm があれば .srm も）
 *   フォルダは Android のフォルダ選び（OpenDocumentTree）で選び、許可を残しておく。
 *
 * 同期エンジン（CloudSync 等）や FolderSave と、端末側のファイル操作を
 * 直列化する（SyncLock.localLock）。取り込みが同期の端末側操作と
 * 同時に走ると、どちらが新しいか決められないまま両方が書き換わり、進行が
 * 失われるため。同期の実行全体を包む鍵（SyncLock.lock）は取らない
 * （主スレッドの起動経路からも呼ばれるため、ネットワーク待ちを含む鍵を
 * 待つと応答なしになる。2026-12-28）。
 *
 * 書き出し（syncOut）は、渡されたセーブの写しを共有フォルダへ書くだけで
 * 端末側ファイルを読まないため、SAF の読み書きは鍵の外で行い、鍵の中で
 * 行うのは「.srm を見た控え」の記録更新だけにする（SyncLock の前提：
 * 端末側の鍵は同期先の読み書きの間は取らない。遅い SAF 提供者の応答待ちで
 * 次の起動の主スレッドを待たせないため。2026-12-29）。
 */
object SaveSync {
    private const val KEY = "saveSyncTree"

    /**
     * syncOut どうしを直列化する専用の鍵。writeVerified の一時ファイル名
     * （.mgbatmp）が対象ごとに共通のため、書き出しが重なると互いの一時
     * ファイルを消し合う。端末側の鍵（localLock）とは別物で、起動経路
     * （主スレッド）はこの鍵を取らないため、遅い SAF の応答待ちが起動を
     * 待たせることはない。
     */
    private val syncOutLock = ReentrantLock()

    fun folder(context: Context): Uri? = runCatching { GameConfig.globalPrefs(context).getString(KEY, null) }.getOrNull()?.let(Uri::parse)

    fun setFolder(context: Context, uri: Uri?) {
        GameConfig.globalPrefs(context).edit().apply { if (uri == null) remove(KEY) else putString(KEY, uri.toString()) }.apply()
        if (uri != null) Folders.keep(context, uri, write = true)
    }

    private fun baseName(romName: String) = romName.substringBeforeLast('.')

    private fun find(dir: DocumentFile, name: String): DocumentFile? =
        dir.listFiles().firstOrNull { it.isFile && it.name.equals(name, ignoreCase = true) }

    /**
     * 長さが電池セーブとしてあり得る大きさか（予備の採用前の妥当性確認）。
     * writeVerified が予備へ書くのは完成したセーブだけなので、その大きさは
     * GB・GBA のセーブの大きさの候補（GB の時計付きの形を含む）のどれか、
     * または既存のセーブ（端末側・本体側）と同じ大きさになる。書き込み
     * 途中で切れた予備はそのどちらにも合わないため、採用しない。
     * anchors：既存セーブの長さ（0 は無し。改造 ROM など候補外の大きさで
     * 動く場合の証拠として受ける、SaveSizeCheck と同じ考え方）
     */
    private fun plausibleSaveLength(len: Long, vararg anchors: Long): Boolean {
        if (len <= 0 || len > Int.MAX_VALUE) return false
        if (anchors.any { it == len }) return true
        val s = len.toInt()
        return s in SaveSizeCheck.GBA_SIZES || s in SaveSizeCheck.GB_FALLBACK_SIZES
    }

    /** 起動する前：フォルダのほうが新しければ取り込む。取り込んだら true */
    fun syncIn(context: Context, romName: String, local: File): Boolean {
        SyncLock.localLock.lock()
        try {
            return syncInLocked(context, romName, local)
        } finally {
            SyncLock.localLock.unlock()
        }
    }

    private fun syncInLocked(context: Context, romName: String, local: File): Boolean = runCatching {
        val tree = folder(context) ?: return false
        val dir = Folders.docFile(context, tree) ?: return false
        val base = baseName(romName)
        val savDoc = find(dir, "$base.sav")
        val srmDoc = find(dir, "$base.srm")
        var remote = listOfNotNull(savDoc, srmDoc).maxByOrNull { it.lastModified() }
        var adoptedTmp = false
        if (remote == null) {
            // 本体（.sav / .srm）が消えた状態で予備・控えだけが残っているときは、
            // 起点になる本体が無くても回復経路に入る（writeVerified の入れ替えが
            // 途中で止まった場合。予備＝新しい版を優先し、無ければ控え＝元の版）
            // 予備は書き込み途中で落ちると欠けたまま残るため、長さが電池セーブ
            // としてあり得る大きさ（または端末側の既存セーブと同じ大きさ）の
            // ときだけ候補にする。控えは元の本体を改名したもので欠けては
            // いないため、従来どおり長さだけで候補にする
            val tmpNames = listOf("$base.sav.mgbatmp", "$base.srm.mgbatmp", "$base.sav.mgbatmpwb", "$base.srm.mgbatmpwb")
            val tmpPick = tmpNames.mapNotNull { find(dir, it) }
                .filter { plausibleSaveLength(it.length(), local.length()) }
                .maxByOrNull { it.lastModified() }
            adoptedTmp = tmpPick != null
            remote = tmpPick
                ?: tmpNames.mapNotNull { find(dir, "$it.bak") }.filter { it.length() > 0 }.maxByOrNull { it.lastModified() }
                ?: return false
        }
        // 書き出しの予備（.mgbatmp）が残っていて、本体が途中で切れた形のときは
        // 予備のほうを読む（writeVerified が直接書きに失敗したときの回復）。
        // 予備は .sav / .srm どちらの名前のものも探す（片方の入れ替えが途中で
        // 止まって本体が消え、もう片方だけが残っている場合にも拾うため）。
        // 「本体より長い」だけでは、大きいサイズへ変わる途中の欠けた予備を
        // 拾ってしまうため、あり得る大きさの予備だけを採用する
        val tmpDoc = listOf("$base.sav", "$base.srm")
            .flatMap { listOf("$it.mgbatmp", "$it.mgbatmpwb") }
            .mapNotNull { find(dir, it) }
            .filter { it.length() > remote.length() && plausibleSaveLength(it.length(), local.length(), savDoc?.length() ?: 0L, srmDoc?.length() ?: 0L) }
            .maxByOrNull { it.length() }
        if (tmpDoc != null) {
            remote = tmpDoc
            adoptedTmp = true
        }
        if (remote.length() <= 0) return false
        val bytes = context.contentResolver.openInputStream(remote.uri)?.use { it.readBytes() } ?: return false
        if (bytes.isEmpty()) return false
        if (adoptedTmp) {
            // 予備の読み戻し確認（writeVerified が書き込み後に読み戻して照合
            // するのと同じ流儀）：表示された長さと実際に読めた長さが一致し、
            // もう一度読んでも同じ中身のときだけ採用する。書き込みがまだ
            // 続いている予備や、途中で切れた予備はここで落ちる
            if (bytes.size.toLong() != remote.length()) return false
            val back = runCatching { context.contentResolver.openInputStream(remote.uri)?.use { it.readBytes() } }.getOrNull() ?: return false
            if (!back.contentEquals(bytes)) return false
        }
        val localBytes = if (local.exists() && local.length() > 0) runCatching { local.readBytes() }.getOrNull() else null
        // 中身が端末側と同一なら取り込まない（取り込むと端末側の更新時刻だけが
        // 「いま」に進み、同期の判定が「変わった」に倒れ続けるため）
        if (localBytes != null && localBytes.contentEquals(bytes)) return false
        val localReal = localBytes != null && !SaveConvert.looksEmpty(localBytes)
        val remoteReal = !SaveConvert.looksEmpty(bytes)
        // .sav と .srm の両方があって中身が違うときは、時刻勝負にせず
        // 実データのあるほうを取り込む（片方だけが実データの場合）
        if (savDoc != null && srmDoc != null && remote != tmpDoc) {
            val other = if (remote == savDoc) srmDoc else savDoc
            val otherBytes = runCatching {
                context.contentResolver.openInputStream(other.uri)?.use { it.readBytes() }
            }.getOrNull()
            if (otherBytes != null && otherBytes.isNotEmpty() && !otherBytes.contentEquals(bytes)) {
                val otherReal = !SaveConvert.looksEmpty(otherBytes)
                if (otherReal && !remoteReal) {
                    // 時刻で勝ったほうが初期化形で、もう片方に実データがある
                    return@runCatching importBytes(context, romName, local, convertIfDefinite(other.name ?: "", otherBytes, romName))
                }
            }
        }
        // 初期化形は実データを押しつぶさない（端末側に実データがあるなら取り込まない）
        if (!remoteReal && localReal) return false
        // 端末側に実データがあるとき（と、両方とも初期化形のとき）は、相手が
        // 新しいときだけ取り込む。ただし大きさが違うときは、時刻がほぼ同じ
        // 範囲（ゆるみ2秒）なら中身が変わっているとみなして取り込む（時刻を
        // 保ったまま中身だけ変える共有相手に対応）。大きさが違うだけでは
        // 「新しい中身」と「古い別版の残り」を見分けられないため、相手が
        // 端末側より明らかに古い（下限より前）ときは大きさが違っても
        // 取り込まない。端末側が初期化形・無しで相手に実データがあるときは、
        // 時刻に関わらず取り込む
        if (localReal || !remoteReal) {
            if (local.exists() && remote.lastModified() <= local.lastModified() + 2000) {
                if (remote.length() == local.length()) return false
                if (remote.lastModified() + 2000 < local.lastModified()) return false
            }
        }
        importBytes(context, romName, local, convertIfDefinite(remote.name ?: "", bytes, romName))
    }.getOrDefault(false)

    /**
     * 形式が見出し等で確実に見分けられるものだけ、mGBA の形へ直してから
     * 取り込む（DeSmuME のフッタ・NO$GBA の見出し・Gambatte の時計）。
     * 大きさからの推測で切りそろえる変換は使わない（相手がそのままの形で
     * 書いたセーブを、推測で壊さないため）。
     */
    private fun convertIfDefinite(sourceName: String, bytes: ByteArray, romName: String): ByteArray {
        val isGb = romName.substringAfterLast('.', "").lowercase() in setOf("gb", "gbc")
        val r = runCatching { SaveConvert.convert(sourceName, bytes, isGb) }.getOrNull() ?: return bytes
        return when (r.kind) {
            SaveConvert.Kind.DESMUME, SaveConvert.Kind.NOCASH, SaveConvert.Kind.GB_RTC_GAMBATTE -> r.data
            else -> bytes
        }
    }

    /** 取り込みの実体（予備を残して書き、時刻と合意記録を「いまの端末の版」へ寄せる） */
    private fun importBytes(context: Context, romName: String, local: File, bytes: ByteArray): Boolean = runCatching {
        local.parentFile?.mkdirs()
        // 予備の写しは保険であり、その失敗で取り込み自体を諦めない
        if (local.exists()) runCatching { local.copyTo(File(local.path + ".beforesync"), overwrite = true) }
        // その場書きではなく、一時ファイルへ書いてから入れ替える
        // （途中で切れた取り込みが「新しいセーブ」として残らないように）
        val tmp = File(local.path + ".mgbatmp")
        tmp.writeBytes(bytes)
        if (!tmp.renameTo(local)) {
            local.writeBytes(bytes)
            tmp.delete()
        }
        val now = System.currentTimeMillis()
        local.setLastModified(now)
        SyncState.noteLocalReplaced(context, SyncState.FOLDER_SAVES, local.name, now)
        true
    }.getOrDefault(false)

    /**
     * 止めたとき：今のセーブをフォルダに書く。
     * SAF の読み書きは端末側の鍵（localLock）の外で行う（鍵の前提は
     * SyncLock のコメント参照）。鍵の中で行うのは「.srm を見た控え」の
     * 記録更新だけ。書く中身は呼び出し側が渡した写しで、端末側ファイルは
     * 読まないため、鍵の外に出ても取り込み（syncIn）との競合は生じない。
     * 書き出しどうしの重なりだけは専用の鍵（syncOutLock）で直列化する。
     */
    fun syncOut(context: Context, romName: String, data: ByteArray?): Boolean {
        syncOutLock.lock()
        try {
            return syncOutInternal(context, romName, data)
        } finally {
            syncOutLock.unlock()
        }
    }

    private fun syncOutInternal(context: Context, romName: String, data: ByteArray?): Boolean = runCatching {
        if (data == null || data.isEmpty()) return false
        val tree = folder(context) ?: return false
        val dir = Folders.docFile(context, tree) ?: return false
        val base = baseName(romName)
        val targets = ArrayList<DocumentFile>()
        (find(dir, "$base.sav") ?: dir.createFile("application/octet-stream", "$base.sav"))?.let { targets += it }
        // .srm は、共有フォルダに在る間だけ書くのが従来の形。ただし一度
        // 見た基名では、相手が消しても書き出しのたびに作り直す
        // （RetroArch 側が読み直す先が消えたままにならないように）
        val srmDoc = find(dir, "$base.srm")
        // 控えの読み書き（記録の更新）だけを端末側の鍵の中で行う
        val recreateSrm = SyncLock.withLocalLock {
            val seen = GameConfig.globalPrefs(context).getStringSet(KEY_SRM_SEEN, emptySet()) ?: emptySet()
            when {
                srmDoc != null -> {
                    if (base !in seen) {
                        GameConfig.globalPrefs(context).edit().putStringSet(KEY_SRM_SEEN, seen + base).apply()
                    }
                    false
                }
                else -> base in seen
            }
        }
        when {
            srmDoc != null -> targets += srmDoc
            recreateSrm -> dir.createFile("application/octet-stream", "$base.srm")?.let { targets += it }
        }
        var any = false
        for (t in targets) {
            val same = runCatching { context.contentResolver.openInputStream(t.uri)?.use { it.readBytes() }?.contentEquals(data) }.getOrNull() == true
            if (same) { any = true; continue }
            if (writeVerified(context, dir, t, data)) any = true
        }
        any
    }.getOrDefault(false)

    /** 共有フォルダで .srm を見たことのある基名の控え（消えた .srm の作り直し用） */
    private const val KEY_SRM_SEEN = "saveSyncSrmSeen"

    /*
     * 相手のファイルへ直接書くと、途中で失敗したときに相手のセーブが途中で切れた状態で残り、
     * 次の起動で syncIn がそれを「新しい」と判断して取り込んでしまう。
     * まず別のファイルに書いて読み戻して確かめ、そろってから入れ替える。
     * 入れ替えは「対象を残したまま名前を戻す → 駄目なら対象を控えの名前へ
     * 退けてから戻す → それも駄目なら、名前が空いたところへ直接書く」の順で、
     * 対象の実物は、新しい版が所定の名前でそろうまで消さない。直接書きが
     * 失敗したら中途半端な作り直しは消して控えを元の名前へ戻す。
     * 一時ファイルの接尾辞は呼び出し側で分けられる（FolderSave.writeBack は、書き出し先が
     * 同じフォルダになる場合に syncOut と一時ファイル名が重ならないよう、別の接尾辞を使う）。
     */
    internal fun writeVerified(context: Context, dir: DocumentFile, target: DocumentFile, data: ByteArray, tmpSuffix: String = ".mgbatmp"): Boolean {
        val name = target.name ?: return false
        val tmpName = name + tmpSuffix
        val bakName = name + tmpSuffix + ".bak"
        // 前回の入れ替え完了後に消し残した控えは片づける（対象があるときの
        // 控えは完了後の残り。対象が無いときの控えは入れ替え途中の実物なので
        // 残し、syncIn の回復と、この後の退避の対象にする）
        if (find(dir, name) != null) find(dir, bakName)?.delete()
        find(dir, tmpName)?.delete()
        val tmp = dir.createFile("application/octet-stream", tmpName) ?: return false
        val wrote = runCatching {
            val os = context.contentResolver.openOutputStream(tmp.uri, "wt")
            if (os == null) false else { os.use { it.write(data) }; true }
        }.getOrDefault(false)
        val back = if (wrote) runCatching { context.contentResolver.openInputStream(tmp.uri)?.use { it.readBytes() } }.getOrNull() else null
        if (back == null || !back.contentEquals(data)) {
            tmp.delete()
            return false
        }
        // 対象を残したまま名前を戻す（提供者によっては上書きで戻せる）
        if (tmp.renameTo(name)) {
            find(dir, bakName)?.delete()
            return true
        }
        // 戻せなかった：対象は消さず、控えの名前へ退けてから戻す
        val cur = find(dir, name)
        if (cur != null) {
            find(dir, bakName)?.delete()
            if (!cur.renameTo(bakName)) {
                // 退避もできない：対象はそのまま残し、そろった予備も回復用に残す
                return false
            }
        }
        val tmpNow = find(dir, tmpName) ?: tmp
        if (tmpNow.renameTo(name)) {
            find(dir, bakName)?.delete()
            return true
        }
        // それでも戻せない：対象の名前が空いているところへ作り直して直接書き、
        // 読み戻して確かめる（対象の実物は控えの名前で残っている）
        val recreated = find(dir, name) ?: dir.createFile("application/octet-stream", name)
        val direct = recreated != null && runCatching {
            val os = context.contentResolver.openOutputStream(recreated.uri, "wt")
            if (os == null) false else { os.use { it.write(data) }; true }
        }.getOrDefault(false) && runCatching {
            context.contentResolver.openInputStream(recreated!!.uri)?.use { it.readBytes() }?.contentEquals(data) == true
        }.getOrDefault(false)
        if (direct) {
            tmp.delete()
            find(dir, bakName)?.delete()
            return true
        }
        // 直接書きも失敗：中途半端な作り直しは残さず消し、控え（元の実物）を
        // 元の名前へ戻す。戻せなければ控えの名前のまま残し、syncIn が拾う
        recreated?.delete()
        val bakDoc = find(dir, bakName)
        if (bakDoc != null) bakDoc.renameTo(name)
        return false
    }
}
