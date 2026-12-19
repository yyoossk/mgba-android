package com.mgba.emulator

import android.app.Activity
import android.content.Intent
import android.net.Uri
import android.view.View
import android.view.ViewGroup
import android.widget.Toast
import androidx.activity.result.ActivityResultLauncher
import java.io.File

/**
 * ゲーム個別メニューの「セーブデータ」の中身（場所を開く／直接取り込む／共有する／選択する）。
 *
 * 中身は「このゲームの設定」のセーブデータの分類にある同じ4項目で、処理も設定側
 * （SettingsActivity の GameSettingsFragment）と全く同じ RomStore / FolderSave の呼び方をする。
 * 個別メニュー（MainActivity の一覧・ボックス用と、棚の上の GameMenuActivity）から
 * 設定を開かずに直接出すために、Activity を受け取る形で切り出した。
 * 設定側の項目は今までどおり残してある（入口が2つあるだけで、保存先は同じ）。
 *
 * [pickDirect] は呼び出し側の Activity が登録したファイル選びの受け口
 * （直接取り込む用）。[setBusy] は、裏の処理や共有の間だけ呼び出し側へ知らせる
 * （棚の上のメニューは、窓に焦点が戻ると自動で閉じるため、その間は閉じない印が要る）。
 * [onSelectionChanged] は使うセーブを切り替えたあと、[onShareFinished] は共有の
 * 受け渡しが終わったあと（成功・失敗とも）に呼ばれる。
 */
class SaveDataUi(
    private val activity: Activity,
    private val store: RomStore,
    private val romName: String,
    private val pickDirect: ActivityResultLauncher<Array<String>>,
    private val setBusy: (Boolean) -> Unit = {},
    private val onSelectionChanged: () -> Unit = {},
    private val onShareFinished: () -> Unit = {},
) {
    /** 「セーブデータ」の中身を出す（設定の分類と同じ並びの4項目） */
    fun showMenu() {
        val items = ArrayList<Pair<String, () -> Unit>>()
        items += activity.getString(R.string.pgm_saveOpenLocation_title) to { showSaveLocation() }
        items += activity.getString(R.string.pgm_saveImportDirect_title) to {
            setBusy(true)
            pickDirect.launch(arrayOf("*/*"))
        }
        items += activity.getString(R.string.pgm_saveShare_title) to { shareSaveData() }
        items += activity.getString(R.string.pgm_saveSelect_title) to { showSaveSelect() }
        PadDialog(activity)
            .setTitle(R.string.pgm_cat_savedata)
            .setItems(items.map { it.first }.toTypedArray()) { _, which -> items[which].second() }
            .show()
    }

    /** 直接取り込む：ファイル選びの結果（設定側の pickSaveDirect と同じ処理） */
    fun onDirectPicked(uri: Uri) {
        val created = store.importSaveAsProfile(romName, uri)
        val failText = if (store.lastImportSizeRejected) R.string.save_import_wrong_size else R.string.save_import_failed
        Toast.makeText(activity, if (created != null) R.string.save_imported_direct else failText, Toast.LENGTH_SHORT).show()
        if (created != null) {
            importKindLabel(store.lastImportKind)?.let {
                Toast.makeText(activity, activity.getString(R.string.save_import_kind, it), Toast.LENGTH_LONG).show()
            }
        }
    }

    private fun importKindLabel(k: SaveConvert.Kind): String? = when (k) {
        SaveConvert.Kind.DESMUME -> "DeSmuME"
        SaveConvert.Kind.NOCASH -> "NO\$GBA"
        SaveConvert.Kind.GB_RTC_GAMBATTE -> activity.getString(R.string.kind_gambatte)
        SaveConvert.Kind.TRIMMED -> activity.getString(R.string.kind_trimmed)
        SaveConvert.Kind.SHARKPORT -> "GameShark（SharkPort）"
        SaveConvert.Kind.GSV -> "Action Replay（GSV）"
        else -> null
    }

    /** セーブデータの場所を開く（設定側の showSaveLocation と同じ） */
    private fun showSaveLocation() {
        val ctx = activity
        val entry = store.listRoms().firstOrNull { it.name == romName }
        val spot = entry?.let { FolderSave.saveSpot(ctx, store, it) }
        if (spot == null) {
            Toast.makeText(ctx, R.string.save_none, Toast.LENGTH_SHORT).show()
            return
        }
        if (spot.internalFile != null) {
            // 利用者データの場所（内蔵ストレージ直下の mGBA フォルダー）に移ったあとは、
            // そのフォルダーを端末のファイル画面で実際に開く。開けなければ場所を示す
            val f = spot.internalFile
            val docUri = f.parentFile?.let { FolderSave.folderDocUri(it) }
            if (docUri != null && openSaveFolder(docUri)) return
            // アプリ内の保存領域はファイルマネージャーからは開けないので、場所をそのまま示す
            PadDialog(ctx)
                .setTitle(R.string.save_location_title)
                .setMessage(ctx.getString(R.string.save_location_internal, f.absolutePath))
                .setPositiveButton(android.R.string.ok, null)
                .show()
            return
        }
        // フォルダ運用：ROM の隣のフォルダーを端末のファイル画面で開く。開けなければ場所を示す
        val folderUri = spot.folderUri
        if (folderUri == null || !openSaveFolder(folderUri)) {
            PadDialog(ctx)
                .setTitle(R.string.save_location_title)
                .setMessage(ctx.getString(R.string.save_location_folder, spot.folderLabel ?: spot.fileName))
                .setPositiveButton(android.R.string.ok, null)
                .show()
        }
    }

    /** フォルダーを端末のファイルの画面で開く（設定側の openSaveFolder と同じ試し方）。開けたら true */
    private fun openSaveFolder(docUri: Uri): Boolean {
        val tries = listOf(
            Intent(Intent.ACTION_VIEW).setDataAndType(docUri, "vnd.android.document/directory"),
            Intent(Intent.ACTION_VIEW).setDataAndType(docUri, android.provider.DocumentsContract.Document.MIME_TYPE_DIR),
            Intent(Intent.ACTION_VIEW, docUri),
        )
        for (i in tries) {
            i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_GRANT_READ_URI_PERMISSION)
            if (runCatching { activity.startActivity(i) }.isSuccess) return true
        }
        return false
    }

    /**
     * セーブデータを共有する（設定側の shareSaveData と同じ。共有するのは「今選択中のセーブ」）。
     * 裏で写しを作る間は setBusy で知らせ、受け渡しが終わったら onShareFinished を呼ぶ
     */
    private fun shareSaveData() {
        val ctx = activity
        val fileName: String
        val read: () -> ByteArray?
        if (store.selectedSaveProfile(romName) != null) {
            val live = store.saveFile(romName)
            if (!live.exists() || live.length() == 0L) {
                Toast.makeText(ctx, R.string.save_none, Toast.LENGTH_SHORT).show()
                return
            }
            fileName = live.name
            read = { runCatching { live.readBytes() }.getOrNull() }
        } else {
            val entry = store.listRoms().firstOrNull { it.name == romName }
            val spot = entry?.let { FolderSave.saveSpot(ctx, store, it) }
            if (spot == null) {
                Toast.makeText(ctx, R.string.save_none, Toast.LENGTH_SHORT).show()
                return
            }
            fileName = spot.fileName
            read = spot.read
        }
        val appCtx = ctx.applicationContext
        setBusy(true)
        Thread {
            val uri = runCatching {
                val data = read() ?: return@runCatching null
                val dir = File(appCtx.cacheDir, "share").apply { mkdirs() }
                val out = File(dir, fileName)
                out.writeBytes(data)
                androidx.core.content.FileProvider.getUriForFile(appCtx, "${appCtx.packageName}.files", out)
            }.getOrNull()
            activity.runOnUiThread {
                setBusy(false)
                if (activity.isFinishing || activity.isDestroyed) return@runOnUiThread
                if (uri == null) {
                    Toast.makeText(ctx, R.string.save_share_failed, Toast.LENGTH_SHORT).show()
                } else {
                    val send = Intent(Intent.ACTION_SEND).apply {
                        type = "application/octet-stream"
                        putExtra(Intent.EXTRA_STREAM, uri)
                        addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                    }
                    runCatching { activity.startActivity(Intent.createChooser(send, ctx.getString(R.string.pgm_saveShare_title))) }
                        .onFailure { Toast.makeText(ctx, R.string.save_share_failed, Toast.LENGTH_SHORT).show() }
                }
                onShareFinished()
            }
        }.start()
    }

    /**
     * ゲームの実行中か（設定側の saveGameRunning と同じ考え方。個別メニュー側では
     * EmulatorActivity の印だけが頼りになる）
     */
    private fun saveGameRunning(): Boolean = EmulatorActivity.runningRomName == romName

    private fun profileSizeText(len: Long): String = when {
        len < 1024 -> "$len B"
        len < 1024 * 1024 -> "${len / 1024} KB"
        else -> String.format(java.util.Locale.US, "%.1f MB", len / 1048576.0)
    }

    /**
     * セーブデータを選択する（設定側の showSaveSelect と同じ。
     * 最初に遊んでいたセーブデータ＋取り込んだセーブ・プロファイル）
     */
    private fun showSaveSelect() {
        val ctx = activity
        val originalSelected = store.isOriginalSaveSelected(romName)
        val selected = store.selectedSaveProfile(romName)
        val profiles = store.saveProfiles(romName).filter { it.id != RomStore.ORIGINAL_SAVE_ID }
        val dateFmt = java.text.SimpleDateFormat("yyyy/M/d HH:mm", java.util.Locale.getDefault())
        // 行: null = 最初に遊んでいたセーブデータ、それ以外は選択できるセーブ
        val rows = ArrayList<RomStore.SaveProfile?>()
        rows += null
        rows += profiles
        fun subText(row: RomStore.SaveProfile?): String {
            val f = when {
                row != null -> row.file
                // 最初のセーブ: 控えがあればその控え、無ければ本体のセーブファイル
                else -> store.originalSaveProfile(romName)?.file?.takeIf { it.exists() && it.length() > 0 }
                    ?: store.saveFile(romName)
            }
            return if (f.exists() && f.length() > 0) {
                dateFmt.format(java.util.Date(f.lastModified())) + " ・ " + profileSizeText(f.length())
            } else ctx.getString(R.string.profile_empty)
        }
        val listView = android.widget.ListView(ctx)
        listView.adapter = object : android.widget.BaseAdapter() {
            override fun getCount() = rows.size
            override fun getItem(p: Int) = rows[p]
            override fun getItemId(p: Int) = p.toLong()
            override fun getView(p: Int, convert: View?, parent: ViewGroup?): View {
                val d = ctx.resources.displayMetrics.density
                val row = (convert as? android.widget.LinearLayout) ?: android.widget.LinearLayout(ctx).apply {
                    orientation = android.widget.LinearLayout.VERTICAL
                    setPadding((16 * d).toInt(), (8 * d).toInt(), (16 * d).toInt(), (8 * d).toInt())
                    addView(android.widget.TextView(ctx).apply { textSize = 16f })
                    addView(android.widget.TextView(ctx).apply { textSize = 13f })
                }
                val item = rows[p]
                val current = if (item == null) originalSelected else item.id == selected?.id
                val name = item?.name ?: ctx.getString(R.string.save_original_name)
                (row.getChildAt(0) as android.widget.TextView).text =
                    if (current) ctx.getString(R.string.profile_active_row, name) else name
                (row.getChildAt(1) as android.widget.TextView).text = subText(item)
                return row
            }
        }
        val currentName = selected?.name ?: ctx.getString(R.string.save_original_name)
        val d = ctx.resources.displayMetrics.density
        val container = android.widget.LinearLayout(ctx).apply {
            orientation = android.widget.LinearLayout.VERTICAL
            addView(android.widget.TextView(ctx).apply {
                text = ctx.getString(R.string.profile_current, currentName)
                textSize = 15f
                setPadding((20 * d).toInt(), (10 * d).toInt(), (20 * d).toInt(), (2 * d).toInt())
            })
            addView(listView)
        }
        val dialog = PadDialog(ctx)
            .setTitle(R.string.pgm_saveSelect_title)
            .setView(container)
            .setNegativeButton(android.R.string.cancel, null)
            .create()
        listView.setOnItemClickListener { _, _, pos, _ ->
            val item = rows[pos]
            dialog.dismiss()
            if (item == null) {
                if (!originalSelected) confirmSelectOriginalSave()
            } else if (item.id != selected?.id) {
                confirmSelectSaveProfile(item)
            }
        }
        dialog.show()
    }

    /** 選択肢のセーブへ切り替える確認（設定側の confirmSelectSaveProfile と同じ） */
    private fun confirmSelectSaveProfile(profile: RomStore.SaveProfile) {
        val ctx = activity
        if (saveGameRunning()) {
            Toast.makeText(ctx, R.string.profile_running, Toast.LENGTH_LONG).show()
            return
        }
        val currentName = store.selectedSaveProfile(romName)?.name ?: ctx.getString(R.string.save_original_name)
        PadDialog(ctx)
            .setMessage(ctx.getString(R.string.profile_switch_confirm, profile.name, currentName))
            .setPositiveButton(android.R.string.ok) { _, _ ->
                val ok = store.switchSaveProfile(romName, profile.id, ctx.getString(R.string.save_original_name))
                Toast.makeText(ctx, if (ok) R.string.profile_switched else R.string.profile_switch_failed, Toast.LENGTH_SHORT).show()
                if (ok) onSelectionChanged()
            }
            .setNegativeButton(android.R.string.cancel, null)
            .show()
    }

    /** 「最初に遊んでいたセーブデータ」に戻す確認（設定側の confirmSelectOriginalSave と同じ） */
    private fun confirmSelectOriginalSave() {
        val ctx = activity
        if (saveGameRunning()) {
            Toast.makeText(ctx, R.string.profile_running, Toast.LENGTH_LONG).show()
            return
        }
        val currentName = store.selectedSaveProfile(romName)?.name ?: ctx.getString(R.string.save_original_name)
        PadDialog(ctx)
            .setMessage(ctx.getString(R.string.profile_switch_confirm, ctx.getString(R.string.save_original_name), currentName))
            .setPositiveButton(android.R.string.ok) { _, _ ->
                val ok = store.selectOriginalSave(romName, ctx.getString(R.string.save_original_name))
                Toast.makeText(ctx, if (ok) R.string.profile_switched else R.string.profile_switch_failed, Toast.LENGTH_SHORT).show()
                if (ok) onSelectionChanged()
            }
            .setNegativeButton(android.R.string.cancel, null)
            .show()
    }
}
