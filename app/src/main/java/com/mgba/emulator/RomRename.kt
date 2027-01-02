package com.mgba.emulator

import android.app.Activity
import android.content.Context
import android.net.Uri
import android.provider.DocumentsContract
import android.widget.ProgressBar
import androidx.appcompat.app.AlertDialog
import java.io.File

/**
 * ゲーム個別メニューの「ファイル名を変更」。
 *
 * ROM のファイル名（拡張子は変えず、名前の部分だけ）を変え、そのゲームに関連するものを
 * 全て新しい名前へ付け替える。付け替えるものは次のとおり。
 *   ・ROM 本体（アプリ内に取り込んだものは roms/ の中、フォルダのものはその場所の実ファイル）
 *   ・電池セーブ・ステート・チート・サムネイルとボックスアートとラベル・操作の記録
 *     （保存キーで引くファイル。saves / states / cheats / thumbs / movies の中）
 *   ・セーブの自動バックアップ・セーブのプロファイル・セーブエディタのプラグイン
 *     （保存キーで引くフォルダ。backups / profiles / saveedit）
 *   ・コンパニオンのデータ（companion/rom の中。鍵は保存キーではなく
 *     ゲームごとの設定ファイル名（GameConfig.gamePrefsName）で、利用側の全てがそれで引いている）
 *   ・パッチ（ROM ごとのフォルダと、置き場の緩いパッチ、ROM の隣の同名パッチ）
 *   ・ゲームごとの設定（設定ファイルそのもの。SyncRename の付け替えに任せる）
 *   ・記録類（遊んだ記録と履歴、メモ、表示名、お気に入り、コレクション、隠した記録、
 *     カートリッジの色、置き場の選択、CRC の控え、同期の指定と保護と同期先の付け替え待ち行列、
 *     置き場のロムハック項目の同一性）
 *   ・フォルダのゲームでは、その場所のセーブ（.sav / .srm）と、一時写し（cache/folder_roms）
 *
 * 進め方：付け替え先が既にあるものが 1 つでもあれば、何も変えずに EXISTS を返す
 * （上書きはしない）。ただし、キャッシュやアプリ内部の置き場所にある付け替え先が、
 * 今の一覧のどのゲームのものでもない残骸のときは、取り除いて進める（実在する
 * ゲームのデータは消さない）。途中で失敗したら、済んだ付け替えを元に戻して FAILED を返す。
 * ファイルの付け替えは名前の変更だけで、中身は読み書きしない（64MB・128MB でも同じ）。
 * 画面写真は、同期側の付け替え（SyncRename）が担う（表示名の無いゲームでは
 * 名前が ROM の基名で始まるため、その接頭辞を付け替える。MediaStore 側の
 * 表示名の変更で付け替えるので、この中では扱わない）。録画は端末の
 * 写真・動画の置き場所（MediaStore）に出したもので対象にしない。
 *
 * 重い処理（フォルダ側の読み書きを含む）なので、画面のスレッドからは呼ばないこと。
 */
object RomRename {

    enum class Outcome { DONE, EXISTS, INVALID, FAILED, SHARED }

    data class Result(val outcome: Outcome, val newName: String? = null)

    /**
     * 名前変更の処理中に出す表示（更新の確かめの処理中ダイアログと同じ形：
     * PadDialog に割合の無い ProgressBar を付け、キャンセル不可）。
     * 付け替えは裏の糸で走るが、その間この表示が無いと画面が止まって見えるため、
     * 呼び出し側（個別メニューを持つ画面）が処理の間だけ出す。
     * 呼び出しは画面のスレッドで。処理が終わったら戻り値を dismiss すること
     * （閉じた後のダイアログには触らない。閉じる側も画面のスレッドで isShowing を見る）。
     * 画面が終わりかけ・破棄済みなら null（何も出さない）。
     */
    fun showBusy(activity: Activity): AlertDialog? {
        if (activity.isFinishing || activity.isDestroyed) return null
        val bar = ProgressBar(activity).apply {
            val pad = (24 * activity.resources.displayMetrics.density).toInt()
            setPadding(pad, pad, pad, 0)
        }
        return PadDialog(activity)
            .setTitle(R.string.rom_rename_working)
            .setView(bar)
            .setCancelable(false)
            .show()
    }

    /** ファイル名に使えない文字（区切りと、RomStore の sanitize が置き換える文字、制御文字） */
    private fun isValidBase(base: String): Boolean {
        val b = base.trim()
        if (b.isEmpty() || b == "." || b == "..") return false
        // 末尾のドットは、同期先（Windows 側）で名前が落ちて対応がずれるため使わない
        if (b.endsWith('.')) return false
        return b.none { it in "/\\:*?\"<>|" || it.code < 0x20 }
    }

    /** 同じファイルか（経路の大文字小文字だけの違いは同じものとして見る）。
     *  大文字小文字だけの付け替えで、自分自身を「付け替え先が既にある」と拾わないため */
    private fun sameFile(a: File, b: File): Boolean =
        a.absolutePath.equals(b.absolutePath, ignoreCase = true)

    /** 新しい ROM 名（拡張子は元のまま） */
    fun renamedName(oldName: String, newBase: String): String {
        val ext = oldName.substringAfterLast('.', "")
        val b = newBase.trim()
        return if (ext.isEmpty()) b else "$b.$ext"
    }

    /**
     * 保存キーでそのゲームのファイルを拾う（SyncRename の付け替えと同じ見分け方：
     * 保存キーで始まり、次が '.' か '_' のもの。次が別の文字のものは別のゲームのファイル）
     */
    private fun keyFiles(dir: File, key: String): List<File> =
        (dir.listFiles() ?: emptyArray()).filter { f ->
            f.isFile && f.name.length > key.length && f.name.startsWith(key) &&
                (f.name[key.length] == '.' || f.name[key.length] == '_')
        }

    /** 「既にある」で止めたときに、どの判定で止めたかを診断ログへ残す（画面の表示は
     * 11 件とも同じ文になるため、実機ではログが無いと、どの判定で止まったか切り分けられない） */
    private fun exists(context: Context, newName: String, where: String, detail: String = ""): Result {
        runCatching { CrashLog.write(context, "rename", "exists: at=$where new=$newName $detail") }
        return Result(Outcome.EXISTS, newName)
    }

    /**
     * 付け替え先に残っている残骸（キャッシュやアプリ内部の置き場所にある、以前の名前の
     * 付け替え先）を取り除く。呼び出し側で「新しい保存キーが今の一覧のどのゲームの
     * ものでもない」ことを確認済みの場合にだけ使うこと。実在するゲームのデータは
     * 消さない。取り除けたら true。取り除いたことは診断ログへ残す
     */
    private fun removeRemnant(context: Context, where: String, target: File): Boolean {
        val removed = runCatching {
            if (target.isDirectory) target.deleteRecursively() else target.delete()
        }.getOrDefault(false) && !target.exists()
        if (removed) {
            runCatching { CrashLog.write(context, "rename", "remnant-removed: at=$where path=${target.path}") }
        }
        return removed
    }

    fun rename(context: Context, store: RomStore, entry: RomStore.RomEntry, newBaseRaw: String): Result {
        val oldName = entry.name
        if (!isValidBase(newBaseRaw)) return Result(Outcome.INVALID)
        val newBase = newBaseRaw.trim()
        val oldBase = oldName.substringBeforeLast('.')
        if (newBase == oldBase) return Result(Outcome.INVALID)
        val newName = renamedName(oldName, newBase)
        // 一覧に同じ名前のゲームが既にあれば止める（大文字小文字だけ違う名前も、
        // 置き場所のファイルの仕組みによっては同じファイルになってしまう）
        val allRoms = store.listRoms()
        if (allRoms.any { it.name != oldName && it.name.equals(newName, ignoreCase = true) }) {
            return exists(context, newName, "list-name")
        }

        // パッチ関係の記録のうち、実在しないものを指している行を先に落とす
        // （フォルダ側で消えたパッチの控えが残っていると、事前確認は素通りするのに
        // 実行段がその文書の付け替えで必ず失敗していた。落としたことは診断ログへ残す）
        for (d in store.pruneStalePatchRecords()) {
            runCatching { CrashLog.write(context, "rename", "stale-patch-record dropped: $d new=$newName") }
        }

        val oldKey = store.saveKey(oldName)
        val newKey = store.saveKeyForName(oldName, newName)
        // 新しい保存キーが、今の一覧の他のどのゲームのものでもないか（付け替え先に残る
        // 残骸を取り除いてよいかの判定。ゲームごとの設定ファイルの残骸と同じ条件）
        val newKeyOwnedByOther = allRoms.any { it.name != oldName && store.saveKey(it.name) == newKey }
        // 拡張子だけが違う同名のゲーム（例 Game.gba と Game.gb）は保存キーを共有している。
        // 片方だけ付け替えると、共有しているセーブ類が全部新しい名前へ移り、残った片方が
        // データの無い状態になる（削除はセーブ類を残すので、それとは性質が違う）。
        // 共有している間は、どちらの名前変更も行わない
        if (allRoms.any { it.name != oldName && store.saveKey(it.name) == oldKey }) {
            return Result(Outcome.SHARED, newName)
        }
        val isFolder = entry.uri != null
        val isFileUri = entry.uri?.let { Folders.isFile(it) } == true

        // ---- フォルダのゲーム：入っているフォルダの顔ぶれを先に取る（事前確認と付け替えに使う） ----
        val parentFile: File? = if (isFolder && isFileUri) entry.uri?.path?.let { File(it).parentFile } else null
        val parentDoc = if (isFolder && !isFileUri) FolderSave.parentOf(context, entry.uri!!) else null
        val parentNames: Set<String> = when {
            parentFile != null -> (parentFile.list() ?: emptyArray()).toSet()
            parentDoc != null -> (parentDoc.listFiles().mapNotNull { it.name }).toSet()
            else -> emptySet()
        }

        // ---- 事前確認（付け替え先が既にあれば、何も変えずに止める） ----
        // ROM 本体（大文字小文字だけの変更では、自分自身は衝突に数えない）
        if (entry.file != null) {
            val t = File(store.romDir, newName)
            if (t.exists() && !sameFile(t, entry.file)) return exists(context, newName, "rom-file", t.path)
        }
        if (isFolder && newName in parentNames) return exists(context, newName, "folder-parent")
        // パッチの置き場所
        val patchRoot = store.patchRoot()
        val oldPatchFolder = store.patchFolderOf(oldName)
        val newPatchFolder = store.patchFolderOf(newName)
        if (oldPatchFolder.isDirectory && newPatchFolder.exists() && !sameFile(oldPatchFolder, newPatchFolder)) {
            // 付け替え先のフォルダが、今の一覧のどのゲームのものでもない残骸のときは
            // 取り除いて進める（アプリ内部の置き場所でユーザーは見えず、自動バックアップで
            // 復元され得るため、旧名へ戻す変更だけが止まり続けていた。ゲームごとの
            // 設定ファイルの残骸と同じ条件・同じ扱い）
            if (newKeyOwnedByOther || !removeRemnant(context, "patch-folder", newPatchFolder)) {
                return exists(context, newName, "patch-folder", newPatchFolder.path)
            }
        }
        val loosePatches = RomStore.PATCH_EXTS.map { File(patchRoot, "$oldName.$it") }.filter { it.isFile }
        for (lp in loosePatches) {
            val t = File(patchRoot, "$newName." + lp.extension)
            // 付け替え先が残骸のときは取り除いて進める（パッチフォルダと同じ）
            if (t.exists() && !sameFile(t, lp) &&
                (newKeyOwnedByOther || !removeRemnant(context, "loose-patch", t))
            ) {
                return exists(context, newName, "loose-patch", t.path)
            }
        }
        // 保存キーで引くファイルとフォルダ
        val keyFileTargets = ArrayList<Pair<File, File>>() // 自分で付け替える分（thumbs / movies）
        // 自分で付け替えるフォルダ（backups / profiles / コンパニオン）。
        // コンパニオンの鍵は保存キーではなく設定ファイル名（gamePrefsName）なので分けて組み立てる
        val keyFolderMoves = ArrayList<Pair<File, File>>()
        if (oldKey != newKey) {
            for (dirName in listOf("saves", "states", "cheats", "thumbs", "movies")) {
                val dir = UserData.dir(context, dirName)
                for (f in keyFiles(dir, oldKey)) {
                    val t = File(dir, newKey + f.name.substring(oldKey.length))
                    // 付け替え先が、今の一覧のどのゲームのものでもない残骸のときは
                    // 取り除いて進める（内部保存の間はユーザーに見えず、旧名へ戻す変更
                    // だけが止まり続けていた。新しい保存キーを他のゲームが使っている
                    // ときは、そのゲームの実データなので従来どおり止める）
                    if (t.exists() && !sameFile(t, f) &&
                        (newKeyOwnedByOther || !removeRemnant(context, "key-file", t))
                    ) {
                        return exists(context, newName, "key-file", t.path)
                    }
                    if (dirName == "thumbs" || dirName == "movies") keyFileTargets += f to t
                }
            }
            for (dir in listOf(
                UserData.dir(context, "backups"),
                UserData.dir(context, "profiles"),
            )) {
                keyFolderMoves += File(dir, oldKey) to File(dir, newKey)
            }
            val compDir = File(UserData.dir(context, "companion"), "rom")
            keyFolderMoves += File(compDir, GameConfig.gamePrefsNameForKey(oldKey)) to
                File(compDir, GameConfig.gamePrefsNameForKey(newKey))
            // 付け替え先の確認は、SyncRename に任せる分（saveedit）も含めて全て行う
            for ((from, to) in keyFolderMoves + (File(UserData.dir(context, "saveedit"), oldKey) to
                File(UserData.dir(context, "saveedit"), newKey))) {
                // 付け替え先が残骸のときは取り除いて進める（保存キーで引くファイルと同じ）
                if (from.exists() && to.exists() && !sameFile(from, to) &&
                    (newKeyOwnedByOther || !removeRemnant(context, "key-folder", to))
                ) {
                    return exists(context, newName, "key-folder", to.path)
                }
            }
            // ゲームごとの設定ファイル（付け替えは SyncRename が行う。先があれば止める）
            val prefsDir = File(context.applicationInfo.dataDir, "shared_prefs")
            val oldPrefsFile = File(prefsDir, GameConfig.gamePrefsNameForKey(oldKey) + ".xml")
            val newPrefsFile = File(prefsDir, GameConfig.gamePrefsNameForKey(newKey) + ".xml")
            if (oldPrefsFile.isFile && newPrefsFile.exists() && !sameFile(oldPrefsFile, newPrefsFile)) {
                // 付け替え先の設定ファイルが、今の一覧のどのゲームのものでもない残骸の
                // ときは、取り除いて進める。旧名の設定ファイルは、名前変更で付け替えた
                // はずが端末に残ることがあり（読み込み済みの設定が後から書き戻す等）、
                // しかも SharedPreferences は Android の自動バックアップの復元対象なので、
                // アプリを入れ直しても戻ってきて、旧名へ戻す変更だけが永久に止まっていた。
                // その鍵のゲームが今の一覧にあれば、従来どおり他人のものとして止める
                val removed = !newKeyOwnedByOther &&
                    runCatching { newPrefsFile.delete() }.getOrDefault(false) && !newPrefsFile.exists()
                if (!removed) return exists(context, newName, "game-prefs", newPrefsFile.path)
            }
        }
        // ROM の隣の同名パッチ（取り込んだ ROM は roms/ の中、フォルダの ROM はそのフォルダの中）
        // 旧ファイル名 → 新ファイル名 → 事前確認で確定した実体の URI
        // （フォルダのゲームのパッチだけ。取り込んだ ROM の隣のパッチは URI を
        // 持たず null で、実行段は roms/ 内の実ファイルを名前で付け替える）
        val romSidePatches = ArrayList<Triple<String, String, Uri?>>()
        if (entry.file != null) {
            for (ext in RomStore.PATCH_EXTS) {
                val src = File(store.romDir, "$oldBase.$ext")
                if (src.isFile) {
                    val t = File(store.romDir, "$newBase.$ext")
                    if (t.exists() && !sameFile(t, src)) return exists(context, newName, "rom-side-patch", t.path)
                    romSidePatches += Triple(src.name, "$newBase.$ext", null)
                }
            }
        }
        // フォルダのゲーム：その場所のセーブと同名パッチの付け替え先
        if (isFolder) {
            if (FolderSave.sideSaveConflict(context, entry, newBase)) return exists(context, newName, "side-save")
            val romFolder = entry.uri?.let { store.uriFolder(it.toString()) }
            for ((name, uri) in store.folderPatchRecords()) {
                if (name.substringBeforeLast('.') != oldBase) continue
                if (isFileUri) {
                    // file:// では uriFolder が常に null で振り分けが効かないため、
                    // 実フォルダで比べる（別のサブフォルダにあるパッチは対象にしない）
                    val patchParent = uri.path?.let { File(it).parent }
                    if (patchParent != parentFile?.path) continue
                } else {
                    val pf = store.uriFolder(uri.toString())
                    if (romFolder != null && pf != null && pf != romFolder) continue
                }
                val target = "$newBase." + name.substringAfterLast('.', "")
                if (target in parentNames) return exists(context, newName, "folder-patch", target)
                // 対象フォルダ分と振り分けたこの行の URI を実行段へそのまま渡す
                // （実行段で名前だけで引き直すと、別サブフォルダの同名パッチの
                // 行が後にあるときに別実体を付け替えてしまうため）
                romSidePatches += Triple(name, target, uri)
            }
        }

        // 変更前の名前がロムハックの登録項目に当たっていたかを、付け替えが始まる前に
        // 引いておく（付け替え後はファイル名もファイルの場所も変わり、同じ引き方が
        // できない）。成功したときに、新しい保存キー側へ同一性として記録する
        // （RepoArt.recordRomhackIdentity。取得側の対象判定が、現在のファイル名に
        // 加えてこの記録でも当たるようにするため）
        val rhLabelImage = runCatching { RepoArt.romhackLabelImage(context, entry) }.getOrNull()
        val rhBoxImage = runCatching { RepoArt.romhackBoxImage(context, entry) }.getOrNull()

        // ---- 実行（失敗したら済んだ分を元に戻す） ----
        val undo = ArrayList<() -> Unit>()
        fun moveFile(from: File, to: File): Boolean {
            if (!from.exists()) return true
            if (runCatching { from.renameTo(to) }.getOrDefault(false)) {
                undo += { runCatching { to.renameTo(from) } }
                return true
            }
            // 大文字小文字だけが違う付け替えは、置き場所の仕組みによっては
            // 直接の名前変更が通らないことがあるため、一時名を挟んで付け替える
            if (from.absolutePath != to.absolutePath &&
                from.absolutePath.equals(to.absolutePath, ignoreCase = true)
            ) {
                val tmp = File(from.parentFile, from.name + ".renamecase")
                if (!tmp.exists() &&
                    runCatching { from.renameTo(tmp) }.getOrDefault(false)
                ) {
                    if (runCatching { tmp.renameTo(to) }.getOrDefault(false)) {
                        undo += { runCatching { to.renameTo(from) } }
                        return true
                    }
                    runCatching { tmp.renameTo(from) }
                }
            }
            return false
        }
        fun fail(stage: String): Result {
            // どの段階で失敗したかを診断ログへ残す（以前は FAILED が無記録で、
            // 実機では段階の切り分け自体ができなかった）
            runCatching { CrashLog.write(context, "rename", "failed: at=$stage new=$newName") }
            for (u in undo.asReversed()) runCatching { u() }
            return Result(Outcome.FAILED, newName)
        }

        // パッチの置き場所（保存キーはパッチの顔ぶれで決まるので、先に付け替える）
        if (oldPatchFolder.isDirectory && !moveFile(oldPatchFolder, newPatchFolder)) return fail("patch-folder")
        for (lp in loosePatches) {
            if (!moveFile(lp, File(patchRoot, "$newName." + lp.extension))) return fail("loose-patch")
        }
        // 緩いパッチの表示名の記録（patchName:）は保存キーの材料なので、検証の前に
        // 付け替える（記録が旧名のままだと、表示名が新しいファイル名で組み立てられて
        // 予測と一致せず、記録のあるゲームが必ず失敗になっていた）
        if (store.renamePatchNameRecord(oldName, newName)) {
            undo += { store.renamePatchNameRecord(newName, oldName) }
        }
        // 付け替え後の保存キーが予測と合うことを確かめる（合わなければ戻す）
        if (store.saveKey(newName) != newKey) return fail("key-verify")

        // 保存キーで引くファイル（thumbs / movies）とフォルダ（backups / profiles / コンパニオン）
        for ((from, to) in keyFileTargets) if (!moveFile(from, to)) return fail("key-file")
        if (oldKey != newKey) {
            for ((from, to) in keyFolderMoves) if (from.exists() && !moveFile(from, to)) return fail("key-folder")
        }

        // ROM の隣の同名パッチ（取り込んだ ROM の分。フォルダの分は後で文書として付け替える）
        if (entry.file != null) {
            for ((oldFileName, newFileName, _) in romSidePatches) {
                if (!moveFile(File(store.romDir, oldFileName), File(store.romDir, newFileName))) return fail("rom-side-patch")
            }
        }

        // フォルダのゲーム：その場所のセーブ・同名パッチ・一時写し
        val folderFileRenames = LinkedHashMap<String, Pair<String, Uri>>()
        var newRomUri: Uri? = null
        // 一時写しの退避先（成功が確定するまで消さない。失敗時は undo で元の場所へ戻る）
        val copyTrash = ArrayList<File>()
        if (isFolder) {
            val entryUri = entry.uri!!
            // その場所のセーブ（.sav / .srm）
            val sideNamesBefore = FolderSave.existingSideSaveNames(context, entry)
            val sideSaves = FolderSave.renameSideSaves(context, entry, newBase)
            folderFileRenames.putAll(sideSaves)
            if (sideSaves.isNotEmpty()) {
                undo += {
                    // 付け替えたセーブを旧名へ戻す
                    for ((oldFileName, renamed) in sideSaves) {
                        val (newFileName, newUri) = renamed
                        if (isFileUri) {
                            parentFile?.let { p -> runCatching { File(p, newFileName).renameTo(File(p, oldFileName)) } }
                        } else {
                            runCatching { DocumentsContract.renameDocument(context.contentResolver, newUri, oldFileName) }
                        }
                    }
                }
            }
            // 実在したセーブが付け替わっていなければ、部分的な付け替えのまま進めずに戻す
            // （大文字小文字だけの変更で、実質そのまま新しい名前で届く場合は届いたものとする）
            for (n in sideNamesBefore) {
                if (n in sideSaves) continue
                val newN = newBase + n.substring(oldBase.length)
                val reached = if (isFileUri) {
                    parentFile?.let { File(it, newN).exists() } == true
                } else {
                    parentDoc?.listFiles()?.any { it.name.equals(newN, ignoreCase = true) } == true
                }
                if (!reached) return fail("side-save")
            }
            // その場所の同名パッチ
            if (isFileUri) {
                val p = parentFile
                if (p != null) {
                    for ((oldFileName, newFileName, patchUri) in romSidePatches) {
                        // 記録はあるのに実ファイルが無いときは記録の残骸なので、
                        // その行を捨てて続ける（moveFile は無いものを成功として
                        // いたため、従来は記録だけが新しい名前へ残り続けていた。
                        // 事前の照合で落とし切れなかった分）。捨てる行は事前確認で
                        // 確定した URI の行だけにする（名前だけで引くと、別サブ
                        // フォルダの同名パッチの行を落とし得るため）
                        if (!File(p, oldFileName).exists()) {
                            patchUri?.let { store.dropFolderPatchRecord(oldFileName, it) }
                            runCatching {
                                CrashLog.write(context, "rename", "stale-patch-record dropped at exec: at=folder-patch name=$oldFileName new=$newName")
                            }
                            continue
                        }
                        if (!moveFile(File(p, oldFileName), File(p, newFileName))) return fail("folder-patch")
                        folderFileRenames[oldFileName] = newFileName to Uri.fromFile(File(p, newFileName))
                    }
                }
            } else {
                // 事前確認で対象フォルダ分と確定した URI をそのまま使う。名前だけで
                // 引き直すと（toMap は同名の行を最後の行で潰す）、別サブフォルダの
                // 同名パッチの実ファイルを付け替えてしまう。同名の組が複数残って
                // 対象を 1 つに特定できない場合（フォルダが導けず振り分けられ
                // なかった場合）は、付け替えずに調べ直しへ委ねる
                val patchNameCounts = romSidePatches.groupingBy { it.first }.eachCount()
                val patchHandled = HashSet<String>()
                for ((oldFileName, newFileName, patchUri) in romSidePatches) {
                    if (!patchHandled.add(oldFileName)) continue
                    if ((patchNameCounts[oldFileName] ?: 0) > 1) continue
                    val docUri = patchUri ?: continue
                    val renamed = runCatching {
                        DocumentsContract.renameDocument(context.contentResolver, docUri, newFileName)
                    }.getOrNull()
                    if (renamed == null) {
                        // 記録はあるのに文書が実在しないときは、付け替えの失敗では
                        // なく記録の残骸なので、その行を捨てて続ける（事前の照合で
                        // 落とし切れなかった分）。文書が実在するのに付け替えだけ
                        // 失敗したときは、従来どおり失敗にする
                        if (!store.patchRecordTargetExists(docUri)) {
                            store.dropFolderPatchRecord(oldFileName, docUri)
                            runCatching {
                                CrashLog.write(context, "rename", "stale-patch-record dropped at exec: at=folder-patch name=$oldFileName new=$newName")
                            }
                            continue
                        }
                        return fail("folder-patch")
                    }
                    folderFileRenames[oldFileName] = newFileName to renamed
                    undo += { runCatching { DocumentsContract.renameDocument(context.contentResolver, renamed, oldFileName) } }
                }
            }
            // 一時写し（無ければ次回に作り直される）。付け替え先に古い写しが残っていたら、
            // 消さずに退避してから付け替える（失敗したときに元へ戻せるように。
            // 以前はこのゲームの写しを消していたため、失敗すると大きな ROM で
            // 次回起動時に写し直しが発生していた）。退避分は成功後に消す
            val cacheDir = store.folderCacheDir()
            val oldCopy = File(cacheDir, oldName)
            val oldFp = File(cacheDir, oldName + ".fp")
            val newCopy = File(cacheDir, newName)
            val newFp = File(cacheDir, newName + ".fp")
            if (oldCopy.exists()) {
                if (newCopy.exists()) {
                    val trash = File(cacheDir, newName + ".rename-trash")
                    if (!moveFile(newCopy, trash)) return fail("folder-copy")
                    copyTrash += trash
                }
                if (newFp.exists()) {
                    val trashFp = File(cacheDir, newName + ".fp.rename-trash")
                    if (!moveFile(newFp, trashFp)) return fail("folder-copy")
                    copyTrash += trashFp
                }
                if (!moveFile(oldCopy, newCopy)) return fail("folder-copy")
                if (oldFp.exists() && !moveFile(oldFp, newFp)) return fail("folder-copy")
            }
            // ROM 本体（文書の名前変更は中身に触らない）
            if (isFileUri) {
                val from = File(entryUri.path ?: return fail("folder-rom"))
                val to = File(from.parentFile, newName)
                if (!moveFile(from, to)) return fail("folder-rom")
                newRomUri = Uri.fromFile(to)
            } else {
                val renamed = runCatching {
                    DocumentsContract.renameDocument(context.contentResolver, entryUri, newName)
                }.getOrNull() ?: return fail("folder-rom")
                newRomUri = renamed
                undo += { runCatching { DocumentsContract.renameDocument(context.contentResolver, renamed, oldName) } }
            }
        } else if (entry.file != null) {
            // 取り込んだ ROM 本体
            if (!moveFile(entry.file, File(store.romDir, newName))) return fail("rom-file")
        }

        // セーブ・ステート・チート・設定ファイル・プラグイン・同期の指定と保護と待ち行列
        // （同期側の付け替えと同じ作り。SyncRename が行う）。
        // 鍵は付け替え前の状態から求めたものを渡す（パッチは付け替え済みなので、
        // ここで名前から求め直すと旧名の鍵がパッチ無しの形になり、パッチ付きの
        // ゲームではセーブ類が付いてこなくなる）
        SyncRename.followAppRename(context, store, oldName, newName, oldKey, newKey)
        // 付け替えが部分的にしか効いていない場合は、成功にせず元へ戻す
        // （applyLocal は付け替え先があるファイルを黙って飛ばす作りのため、
        // 事前確認の後に先が現れた場合に、残ったまま成功になることがあった）
        if (oldKey != newKey) {
            val prefsDir = File(context.applicationInfo.dataDir, "shared_prefs")
            val remnant = listOf("saves", "states", "cheats").any {
                keyFiles(UserData.dir(context, it), oldKey).isNotEmpty()
            } || File(prefsDir, GameConfig.gamePrefsNameForKey(oldKey) + ".xml").isFile ||
                File(UserData.dir(context, "saveedit"), oldKey).exists()
            if (remnant) {
                SyncRename.reverseAppRename(context, store, oldName, newName, oldKey, newKey)
                return fail("remnant")
            }
        }

        // 記録類の付け替え
        store.renameGameRecords(oldName, newName)
        if (isFolder && newRomUri != null) {
            store.renameFolderRecords(oldName, newName, newRomUri, folderFileRenames)
            // 他のエミュレータのセーブの全体走査の控えは、旧名の行を捨てる（作り直される）
            OtherSaves.forgetScanCache(context, oldBase)
        }
        Library.renameGame(Library.prefs(context), oldName, newName)
        RepoArt.renameChoices(context, oldKey, newKey)
        // 変更前の名前が当たっていたロムハック項目の同一性を、新しい保存キー側へ残す
        RepoArt.recordRomhackIdentity(context, newKey, rhLabelImage, rhBoxImage)
        RomIdent.renameCache(context, oldName, newName)
        GameShortcuts.removeDynamic(context, oldName)

        // 一時写しの退避分は、成功が確定してから消す
        for (t in copyTrash) runCatching { t.delete() }

        return Result(Outcome.DONE, newName)
    }
}
