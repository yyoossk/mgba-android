package com.mgba.emulator

import android.os.Build
import android.os.Bundle
import android.provider.MediaStore
import android.text.format.Formatter
import android.view.Gravity
import android.view.KeyEvent
import android.view.View
import android.view.ViewGroup
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import java.io.File
import java.util.concurrent.Executors

/**
 * 使用容量の画面（設定 → ファイル・フォルダ → 使用容量）。
 * アプリが抱えるデータの種類ごとに容量を出し、作り直せるものだけ消せるようにする。
 * 電池セーブ・今のステート・ROM・設定はここからは消さない（消す場所はそれぞれ別にある）。
 */
class StorageActivity : AppCompatActivity() {
    /** コントローラーの ◯・✕ を、設定に合わせて決定・キャンセルにする */
    override fun dispatchKeyEvent(event: KeyEvent): Boolean = super.dispatchKeyEvent(MenuKeys.translated(this, event))

    private val io = Executors.newSingleThreadExecutor()
    private val sizeLabels = HashMap<StorageInfo.Cat, TextView>()
    private lateinit var totalLabel: TextView
    private var sizes: Map<StorageInfo.Cat, Long> = emptyMap()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        OledBlack.apply(this) // 有機EL の本当の黒（夜の面だけ・setContentView より前）
        setContentView(R.layout.activity_settings)
        val toolbar = findViewById<com.google.android.material.appbar.MaterialToolbar>(R.id.toolbar)
        setSupportActionBar(toolbar)
        supportActionBar?.setDisplayHomeAsUpEnabled(true)
        toolbar.setNavigationOnClickListener { finish() }
        title = getString(R.string.storage_title)

        val d = resources.displayMetrics.density
        val pad = (12 * d).toInt()
        val root = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        totalLabel = TextView(this).apply {
            textSize = 16f
            setPadding(pad, pad, pad, pad / 2)
            text = getString(R.string.storage_total, getString(R.string.storage_counting))
        }
        root.addView(totalLabel)
        for (cat in StorageInfo.Cat.values()) {
            if (cat == StorageInfo.Cat.GALLERY) continue // ギャラリーは端末の共有領域なので、合計とは分けて最後に出す
            root.addView(row(cat))
        }
        root.addView(row(StorageInfo.Cat.GALLERY))
        findViewById<ViewGroup>(R.id.container).addView(
            ScrollView(this).apply { addView(root) },
            ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT),
        )
        reload()
    }

    override fun onDestroy() {
        io.shutdown()
        super.onDestroy()
    }

    /** 1 行分（名前・容量・消せる種類だけ「消す」ボタン） */
    private fun row(cat: StorageInfo.Cat): View {
        val d = resources.displayMetrics.density
        val p = (12 * d).toInt()
        val line = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(p, p / 2, p, p / 2)
        }
        line.addView(TextView(this).apply {
            text = getString(StorageInfo.titleRes(cat))
            textSize = 15f
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        })
        val size = TextView(this).apply {
            text = getString(R.string.storage_counting)
            textSize = 15f
        }
        sizeLabels[cat] = size
        line.addView(size)
        if (StorageInfo.clearable(cat)) {
            val b = com.google.android.material.button.MaterialButton(this).apply {
                setText(R.string.storage_clear)
                setOnClickListener { confirmClear(cat) }
            }
            line.addView(b)
        }
        return line
    }

    /** 容量を裏で数え直して、画面に出す */
    private fun reload() {
        val filesDir = filesDir
        val cacheDir = cacheDir
        val prefsDir = File(filesDir.parentFile, "shared_prefs")
        io.execute {
            val counted = StorageInfo.sizes(filesDir, UserData.root(this@StorageActivity), cacheDir, prefsDir)
            val gallery = gallerySize()
            runOnUiThread {
                if (isFinishing || isDestroyed) return@runOnUiThread
                sizes = counted
                var total = 0L
                for ((cat, label) in sizeLabels) {
                    if (cat == StorageInfo.Cat.GALLERY) {
                        label.text = gallery?.let { Formatter.formatFileSize(this, it) } ?: getString(R.string.storage_gallery_unknown)
                    } else {
                        val v = counted[cat] ?: 0L
                        total += v
                        label.text = Formatter.formatFileSize(this, v)
                    }
                }
                totalLabel.text = getString(R.string.storage_total, Formatter.formatFileSize(this, total))
            }
        }
    }

    /** 消す前の確認（何が消えて、何が残り、戻せるかを明記する） */
    private fun confirmClear(cat: StorageInfo.Cat) {
        val (titleRes, msgRes) = when (cat) {
            StorageInfo.Cat.ART -> R.string.storage_clear_art_title to R.string.storage_clear_art_msg
            StorageInfo.Cat.STATE_HISTORY -> R.string.storage_clear_history_title to R.string.storage_clear_history_msg
            StorageInfo.Cat.SAVE_BACKUPS -> R.string.storage_clear_backups_title to R.string.storage_clear_backups_msg
            else -> return
        }
        PadDialog(this)
            .setTitle(titleRes)
            .setMessage(msgRes)
            .setNegativeButton(android.R.string.cancel, null)
            .setPositiveButton(R.string.storage_clear) { _, _ ->
                val userRoot = UserData.root(this@StorageActivity)
                io.execute {
                    runCatching { StorageInfo.clear(userRoot, cat) }
                    runOnUiThread {
                        if (isFinishing || isDestroyed) return@runOnUiThread
                        Toast.makeText(this, R.string.storage_cleared, Toast.LENGTH_SHORT).show()
                        reload()
                    }
                }
            }
            .show()
    }

    /**
     * ギャラリー（Pictures/mGBA・Movies/mGBA）にある写真・動画の合計。
     * 端末の共有領域なので、自分の作った分だけを数える（消すことはしない）。
     * 数えられない機種・状態では null。
     */
    private fun gallerySize(): Long? {
        if (Build.VERSION.SDK_INT < 29) return null
        return runCatching {
            var total = 0L
            var found = false
            val uris = listOf(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, MediaStore.Video.Media.EXTERNAL_CONTENT_URI)
            for (uri in uris) {
                contentResolver.query(
                    uri,
                    arrayOf(MediaStore.MediaColumns.SIZE, MediaStore.MediaColumns.RELATIVE_PATH),
                    MediaStore.MediaColumns.RELATIVE_PATH + " LIKE ?",
                    arrayOf("%mGBA%"),
                    null,
                )?.use { c ->
                    val si = c.getColumnIndex(MediaStore.MediaColumns.SIZE)
                    while (c.moveToNext()) {
                        total += c.getLong(si)
                        found = true
                    }
                }
            }
            if (found) total else null
        }.getOrNull()
    }
}

/**
 * 容量の数え方と、消せる種類の掃除（ファイルの置き場所だけに依存する純粋な部分。
 * ホスト側のテストで確かめられるように、Context には触らない）。
 *
 * 分類の元（アプリがゲーム関係のデータを書く場所。利用者データは [UserData] の場所
 * ＝内蔵ストレージ直下の mGBA フォルダー、許可が無い間は files/）:
 *   <場所>/roms        取り込んだ ROM（RomStore.romDir）
 *   <場所>/saves       電池セーブ（RomStore.saveDir）
 *   <場所>/backups     電池セーブの自動バックアップと、まとめて読み込みの退避（RomStore.backupDir、Library.SaveBackup）
 *   <場所>/states      ステート本体・画面写真・名前の書き添え・続きステート（RomStore.stateDir）
 *   <場所>/thumbs      一覧の画面写真とボックスアート・ラベル（RomStore.thumbDir、BoxArt / CartLabels）
 *   <場所>/movies      操作の録画（RomStore.movieDir）
 *   <場所>/patches     パッチ（RomStore.patchDir）
 *   <場所>/cheats      チート（RomStore.cheatDir）
 *   <場所>/scripts     スクリプト（RomStore.scriptDir）
 *   <場所>/bios        BIOS（RomStore.biosDir）
 *   <場所>/skins・<場所>/borders  スキン（Shell.dir）と自作の枠（CustomBorder.dir）
 *   shared_prefs/     共通設定・ゲームごとの設定・記録類（GameConfig ほか）
 *   cache/            フォルダ ROM の一時コピー・取り込みの一時ファイルなど（OS が消すこともある）
 *   上記以外の files/ 直下（rom_names.json・dat の索引・logs など、アプリ本体のもの）は「その他のデータ」。
 * 写真・動画（スクリーンショット・録画）は端末のギャラリー（Pictures/mGBA・Movies/mGBA）に出るので、
 * アプリの保存領域には入っていない（Tools.saveToGallery）。ここでは数だけ出して、合計には含めない。
 */
object StorageInfo {
    enum class Cat {
        ROMS, SAVES, SAVE_BACKUPS, STATES, STATE_HISTORY, ART, THUMBS, MOVIES,
        PATCHES, CHEATS, SCRIPTS, BIOS, SKINS, SETTINGS, OTHER, CACHE, GALLERY,
    }

    fun titleRes(cat: Cat): Int = when (cat) {
        Cat.ROMS -> R.string.storage_cat_roms
        Cat.SAVES -> R.string.storage_cat_saves
        Cat.SAVE_BACKUPS -> R.string.storage_cat_save_backups
        Cat.STATES -> R.string.storage_cat_states
        Cat.STATE_HISTORY -> R.string.storage_cat_state_history
        Cat.ART -> R.string.storage_cat_art
        Cat.THUMBS -> R.string.storage_cat_thumbs
        Cat.MOVIES -> R.string.storage_cat_movies
        Cat.PATCHES -> R.string.storage_cat_patches
        Cat.CHEATS -> R.string.storage_cat_cheats
        Cat.SCRIPTS -> R.string.storage_cat_scripts
        Cat.BIOS -> R.string.storage_cat_bios
        Cat.SKINS -> R.string.storage_cat_skins
        Cat.SETTINGS -> R.string.storage_cat_settings
        Cat.OTHER -> R.string.storage_cat_other
        Cat.CACHE -> R.string.storage_cat_cache
        Cat.GALLERY -> R.string.storage_cat_gallery
    }

    /** 消してよい種類（作り直せる・予備のものだけ。今のデータそのものは消さない） */
    fun clearable(cat: Cat): Boolean = cat == Cat.ART || cat == Cat.STATE_HISTORY || cat == Cat.SAVE_BACKUPS

    /** 取り込んだボックスアート・ラベルのファイルか（自分で選んだラベル .labeluser.png は含まない） */
    fun isArtFile(name: String): Boolean =
        name.endsWith(".box.png") || name.endsWith(".label.png") || name.endsWith(".box.none") || name.endsWith(".label.none")

    /** ステートの履歴（世代）のファイルか（本体と、その書き添え .ver・.cfgsig・.png は全て名前に .hist- を含む） */
    fun isHistoryFile(name: String): Boolean = name.contains(".hist-")

    /** フォルダの中身の合計（条件に合うファイルだけ数えることもできる） */
    fun dirSize(root: File, filter: (File) -> Boolean = { true }): Long {
        if (!root.exists()) return 0L
        if (root.isFile) return if (filter(root)) root.length() else 0L
        var total = 0L
        root.walkTopDown().forEach { f -> if (f.isFile && filter(f)) total += f.length() }
        return total
    }

    /**
     * 種類ごとの容量。GALLERY はここでは数えない（端末の共有領域のため、画面側で別に数える）。
     * 利用者データの種類は [userRoot]（[UserData] の場所）の下で数え、それ以外（OTHER）は
     * アプリ内の残り（ログや openbios など）を files/ から数える。許可が無く userRoot が
     * files/ そのもののときは、従来どおり files/ の合計から既知分を引いて OTHER を出す。
     */
    fun sizes(filesDir: File, userRoot: File, cacheDir: File, sharedPrefsDir: File): Map<Cat, Long> {
        fun sub(name: String) = File(userRoot, name)
        val statesDir = sub("states")
        val thumbsDir = sub("thumbs")
        val history = dirSize(statesDir) { isHistoryFile(it.name) }
        val art = dirSize(thumbsDir) { isArtFile(it.name) }
        val map = LinkedHashMap<Cat, Long>()
        map[Cat.ROMS] = dirSize(sub("roms"))
        map[Cat.SAVES] = dirSize(sub("saves"))
        map[Cat.SAVE_BACKUPS] = dirSize(sub("backups"))
        map[Cat.STATES] = dirSize(statesDir) - history
        map[Cat.STATE_HISTORY] = history
        map[Cat.ART] = art
        map[Cat.THUMBS] = dirSize(thumbsDir) - art
        map[Cat.MOVIES] = dirSize(sub("movies"))
        map[Cat.PATCHES] = dirSize(sub("patches"))
        map[Cat.CHEATS] = dirSize(sub("cheats"))
        map[Cat.SCRIPTS] = dirSize(sub("scripts"))
        map[Cat.BIOS] = dirSize(sub("bios"))
        map[Cat.SKINS] = dirSize(sub("skins")) + dirSize(sub("borders"))
        map[Cat.SETTINGS] = dirSize(sharedPrefsDir)
        map[Cat.OTHER] = if (userRoot.absolutePath == filesDir.absolutePath) {
            val known = map.values.sum() - map.getValue(Cat.SETTINGS) // files/ の中だけで比べる（設定は files/ の外）
            maxOf(0L, dirSize(filesDir) - known)
        } else {
            dirSize(filesDir) // 利用者データは files/ の外にあるので、files/ の残りがそのまま「その他」
        }
        map[Cat.CACHE] = dirSize(cacheDir)
        return map
    }

    /**
     * 種類ごとの掃除。消すのは、その種類のファイルだけ。
     *   ART          : thumbs の中の取り込んだボックスアート・ラベルと「見つからなかった印」だけ
     *   STATE_HISTORY: states の中の履歴（.hist- を含むもの）だけ。今のステートには触らない
     *   SAVE_BACKUPS : backups の中身だけ。今のセーブ（saves）には触らない
     */
    fun clear(userRoot: File, cat: Cat) {
        when (cat) {
            Cat.ART -> File(userRoot, "thumbs").listFiles()?.forEach { f -> if (f.isFile && isArtFile(f.name)) f.delete() }
            Cat.STATE_HISTORY -> File(userRoot, "states").listFiles()?.forEach { f -> if (f.isFile && isHistoryFile(f.name)) f.delete() }
            Cat.SAVE_BACKUPS -> File(userRoot, "backups").listFiles()?.forEach { f -> f.deleteRecursively() }
            else -> Unit
        }
    }
}
