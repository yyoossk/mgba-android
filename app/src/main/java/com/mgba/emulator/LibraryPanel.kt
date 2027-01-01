package com.mgba.emulator

import android.app.Presentation
import android.content.Context
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.StateListDrawable
import android.hardware.display.DisplayManager
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.Display
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.Button
import android.widget.FrameLayout
import android.widget.HorizontalScrollView
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import androidx.appcompat.app.AppCompatActivity
import java.io.File
import java.text.DateFormat
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** セーブ管理ページのスロット 1 つぶん（RomStore の読みをまとめた形） */
class LibrarySlotState(
    val slot: Int,
    val exists: Boolean,
    val modified: Long,
    /** スロットの名前（付けていなければ null） */
    val name: String?,
    val locked: Boolean,
    /** 上書き前の履歴があるか */
    val hasHistory: Boolean,
    /** サムネイル画像のファイル（無ければ null） */
    val thumbFile: File?,
)

/** セーブ管理ページの 1 ゲームぶん（RomStore の読みをまとめた形） */
class LibraryManageModel(
    val saveExists: Boolean,
    val saveModified: Long,
    val saveSize: Long,
    val backupCount: Int,
    val slots: List<LibrarySlotState>,
)

/** セーブ管理ページの表示用モデルを、今の記録から作る（MainActivity 用。スロットはゲーム中と同じ 1〜SLOTS） */
fun libraryManageModel(store: RomStore, romName: String): LibraryManageModel {
    val save = store.saveFile(romName)
    return LibraryManageModel(
        saveExists = save.exists(),
        saveModified = if (save.exists()) save.lastModified() else 0L,
        saveSize = if (save.exists()) save.length() else 0L,
        backupCount = store.backups(romName).size,
        slots = (1..EmulatorActivity.SLOTS).map { slot ->
            val f = store.stateFile(romName, slot)
            val thumb = store.stateThumb(romName, slot)
            LibrarySlotState(
                slot = slot,
                exists = f.exists(),
                modified = if (f.exists()) f.lastModified() else 0L,
                name = store.stateName(romName, slot),
                locked = store.stateLocked(romName, slot),
                hasHistory = store.stateHistory(romName, slot).isNotEmpty(),
                thumbFile = if (thumb.exists()) thumb else null,
            )
        },
    )
}

/** アップデートボードの状態（Updater の記録と裏ダウンロードの状態をまとめた形） */
class LibraryUpdateState(
    /** 前回の確認の時刻（ms。まだ無ければ 0） */
    val lastAt: Long,
    /** 前回の確認の結果（Updater.CHECK_*） */
    val lastResult: Int,
    /** 新しい版があるときの、その版のビルド番号 */
    val lastNumber: Int,
    /** 失敗のときの理由（生の詳細） */
    val lastError: String,
    /** 裏ダウンロードが動いているか */
    val bgActive: Boolean,
    /** 裏ダウンロード中の版のビルド番号 */
    val bgNumber: Int,
    /** 裏ダウンロードの進み具合（%） */
    val bgPct: Int,
    /** 「今すぐ確かめる」が実行中か（Updater.checkingNow） */
    val checking: Boolean,
    /** ダウンロード済みで、まだ入れていない版のビルド番号（無ければ 0。
     *  Updater.pendingReadyNumber） */
    val readyNumber: Int = 0,
)

/** 同期ボードの 1 同期先ぶん（表示用にまとめた形。記録の読みは画面側が SyncLog から作る） */
class LibrarySyncRow(
    val backend: String,
    val labelRes: Int,
    val configured: Boolean,
    /** その同期先の最新の実行の記録（まだ実行が無ければ null） */
    val lastRun: SyncLog.Entry?,
    /** 未解決の競合の件数 */
    val conflicts: Int,
    /** 同期中なら、その進み具合の 1 行（SyncProgress.summaryLine。走っていないときは null） */
    val progressLine: String? = null,
)

/** 同期の進み具合ページの 1 同期先ぶん（SyncProgress の状態そのまま。パネル側に別の数え方は持たない） */
class LibrarySyncProgressRow(
    val backend: String,
    val labelRes: Int,
    /** いま処理している分類（フォルダ名） */
    val folder: String,
    /** 移し終えた件数 */
    val done: Int,
    /** 対象の件数（分類ごとに begin で足される） */
    val total: Int,
    /** いま移しているファイル名 */
    val current: String,
)

/**
 * 同期中の 1 行表示の集まり（MainActivity の一覧の帯と CartMenuActivity の棚の帯で共用）。
 * 出どころはパネルと同じ SyncProgress.summaryLine で、読み方は設定画面の各節と
 * そろえる（クラウド・NAS はそのまま、フォルダは同期先ごとに読み、同期先が
 * 無ければ従来の BACKEND_FOLDER を読む）。走っている同期先が無ければ空。
 */
fun librarySyncSummaryLines(context: android.content.Context): List<String> {
    val lines = ArrayList<String>()
    SyncProgress.summaryLine(context, SyncState.BACKEND_CLOUD)?.let { lines += it }
    SyncProgress.summaryLine(context, SyncState.BACKEND_NAS)?.let { lines += it }
    val folderLines = FolderSync.destinationBackends(context)
        .mapNotNull { SyncProgress.summaryLine(context, it) }
    if (folderLines.isNotEmpty()) lines += folderLines
    else SyncProgress.summaryLine(context, SyncState.BACKEND_FOLDER)?.let { lines += it }
    return lines
}

/** 同期の進み具合を SyncProgress から作る（MainActivity / CartMenuActivity 共用。走っている同期先だけ） */
fun librarySyncProgressRows(): List<LibrarySyncProgressRow> {
    val rows = ArrayList<LibrarySyncProgressRow>()
    for ((backend, labelRes) in listOf(
        SyncState.BACKEND_CLOUD to R.string.sync_backend_cloud,
        SyncState.BACKEND_NAS to R.string.sync_backend_nas,
    )) {
        val s = SyncProgress.state(backend)
        if (s.running) rows += LibrarySyncProgressRow(backend, labelRes, s.folder, s.done, s.total, s.current)
    }
    // フォルダ同期の件数・現在ファイルは同期先ごとの状態にある（代表の
    // BACKEND_FOLDER は実行の開始だけを受けて件数を数えないため、代表だけを
    // 読むとフォルダ行の件数・現在ファイルが空のままになる）。帯と同じく
    // 同期先ごとに読み、同期先の状態が 1 件も無ければ従来の代表に倒す
    val folderRows = SyncProgress.runningBackends()
        .filter { FolderSync.isFolderBackend(it) }
        .mapNotNull { backend ->
            val s = SyncProgress.state(backend)
            if (s.running) LibrarySyncProgressRow(backend, R.string.sync_backend_folder, s.folder, s.done, s.total, s.current) else null
        }
    if (folderRows.isNotEmpty()) rows += folderRows
    else {
        val s = SyncProgress.state(SyncState.BACKEND_FOLDER)
        if (s.running) rows += LibrarySyncProgressRow(SyncState.BACKEND_FOLDER, R.string.sync_backend_folder, s.folder, s.done, s.total, s.current)
    }
    return rows
}

/**
 * ライブラリ用パネルが画面側（MainActivity / CartMenuActivity）から受け取る窓口。
 * 起動・同期の実行は全て画面側の既存の経路にそのまま渡す（パネル側に別の実装は持たない）
 */
class LibraryPanelLinks(
    /** 再開ページ：続きのセーブがあるゲーム（無ければ null） */
    val resumeEntry: () -> RomStore.RomEntry?,
    /** 再開ページ：最近遊んだゲーム（新しい順。再開のゲームは除く） */
    val recentEntries: () -> List<RomStore.RomEntry>,
    /** 行の画像（ボックスアート→ラベル→画面写真。ライブラリ・ウィジェットと同じ順） */
    val artFile: (RomStore.RomEntry) -> File?,
    /** 表示名 */
    val title: (RomStore.RomEntry) -> String,
    /** 最後に遊んだ時刻（ms。0 = 遊んだことがない） */
    val lastPlayed: (RomStore.RomEntry) -> Long,
    /** 続きのセーブの保存時刻（ms） */
    val resumeModified: (RomStore.RomEntry) -> Long,
    /** ゲームの起動（画面側の通常の起動経路へ） */
    val onLaunch: (RomStore.RomEntry) -> Unit,
    /** 同期ボード：同期先ごとの行 */
    val syncRows: () -> List<LibrarySyncRow>,
    /** 同期ボード：「いますぐ同期」（画面側が SyncUi.syncNow へ渡す） */
    val onSyncNow: (String) -> Unit,
    /** 同期の進み具合：走っている同期先の進み具合（SyncProgress から。パネル側に別の数え方は持たない） */
    val syncProgress: () -> List<LibrarySyncProgressRow>,
    /** アップデートボード：Updater の記録と裏ダウンロードの状態 */
    val updateState: () -> LibraryUpdateState,
    /** アップデートボード：「今すぐ確かめる」（画面側が Updater.checkNow へ渡す） */
    val onCheckNow: () -> Unit,
    /** アップデートボード：裏ダウンロードのキャンセル（Updater.cancelBackgroundDownload へ） */
    val onCancelDownload: () -> Unit,
    /** アップデートボード：ダウンロード済みの版の「入れる」導線
     *  （画面側が Updater.presentReadyFromPanel へ渡し、入れる確認を出す） */
    val onInstallReady: () -> Unit = {},
    /** セーブ管理：上のライブラリで選ばれているゲーム（選ばれていなければ null） */
    val selectedEntry: () -> RomStore.RomEntry?,
    /** セーブ管理：選ばれているゲームのセーブ・ステートの状態 */
    val manageModel: (RomStore.RomEntry) -> LibraryManageModel,
    /** セーブ管理：電池セーブのバックアップを取る（RomStore.backupSave へ） */
    val onSaveBackup: (RomStore.RomEntry) -> Unit,
    /** セーブ管理：電池セーブをバックアップから戻す（画面側が既存の一覧＋確認ダイアログで） */
    val onSaveRestore: (RomStore.RomEntry) -> Unit,
    /** セーブ管理：スロットのロックの付け外し（RomStore.setStateLocked へ） */
    val onStateLock: (RomStore.RomEntry, Int, Boolean) -> Unit,
    /** セーブ管理：スロットを履歴から戻す（画面側が既存の一覧＋確認ダイアログで） */
    val onStateHistory: (RomStore.RomEntry, Int) -> Unit,
    /** 検索ページ：上のライブラリで検索が開いているか */
    val searchActive: () -> Boolean,
    /** 検索ページ：いまの検索文字列（上のライブラリと共用） */
    val searchQuery: () -> String,
    /** 検索ページ：検索文字列の変更（画面側が既存の検索欄へ流し込む） */
    val onSearchQuery: (String) -> Unit,
    /** 検索ページ：絞り込みのボタン（上のライブラリのタブと同じ並び・同じ鍵） */
    val searchFilters: () -> List<LibrarySearchFilter>,
    /** 検索ページ：絞り込みの切り替え（画面側が既存のタブ切り替えへ） */
    val onSearchFilter: (String) -> Unit,
    /** メモページ：メモの保存（RomStore.setMemo へ。空なら消えるのも既存どおり） */
    val onMemoSave: (RomStore.RomEntry, String) -> Unit,
    /** メモページ：いま保存されているメモ（RomStore.memo） */
    val memoText: (RomStore.RomEntry) -> String,
    /** 整理ページ：選ばれているゲームのお気に入りとコレクションの所属 */
    val organizeModel: (RomStore.RomEntry) -> LibraryOrganizeModel,
    /** 整理ページ：お気に入りの付け外し（Library.toggleFavorite へ） */
    val onToggleFavorite: (RomStore.RomEntry) -> Unit,
    /** 整理ページ：コレクションの所属の付け外し（Library.setCollectionMember へ） */
    val onToggleCollection: (RomStore.RomEntry, String, Boolean) -> Unit,
    /** 並び替えページ：いまの並べ替え方式（Library の SORT_*。変えられない面では -1） */
    val sortValue: () -> Int,
    /** 並び替えページ：並べ替え方式の変更（上のライブラリの「並び順」と同じ保存へ） */
    val onSortChange: (Int) -> Unit,
    /** 並び替えページ：コレクションの中の並び替えの対象（コレクション表示中でコレクションがあるときだけ） */
    val collectionReorderTarget: () -> LibraryNamedTarget?,
    /** 並び替えページ：コレクションの中の並び替え画面を開く（ReorderActivity へ） */
    val onOpenCollectionReorder: (String) -> Unit,
    /** 並び替えページ：お気に入りが 1 つ以上あるか（お気に入りの並び替えボタンの出し分け） */
    val favoritesExist: () -> Boolean,
    /** 並び替えページ：お気に入りの並び替え画面を開く（ReorderActivity のお気に入りのタブへ） */
    val onOpenFavoritesReorder: () -> Unit,
    /** 隠したゲームページ：隠したゲームの一覧（表示名の順） */
    val hiddenGames: () -> List<RomStore.RomEntry>,
    /** 隠したゲームページ：隠すのをやめる（Library.setHidden へ） */
    val onUnhide: (RomStore.RomEntry) -> Unit,
    /** チートページ：そのゲームのチート（CheatFile の読みそのまま） */
    val cheats: (RomStore.RomEntry) -> List<Cheat>,
    /** チートページ：チート全体の有効／無効（RomStore.cheatsMaster） */
    val cheatsMaster: (RomStore.RomEntry) -> Boolean,
    /** チートページ：チート 1 件の有効／無効の切り替え（CheatFile へ保存）。
     * 渡すのは表示したチートの名前とコードで、番号ではない。パネルを出したまま
     * 上の画面でチートの追加・削除・並び替えがあると番号は別のチートを指すため、
     * 画面側は名前とコードで引き直してから切り替える */
    val onCheatToggle: (RomStore.RomEntry, String, String, Boolean) -> Unit,
    /** チートページ：チート全体の有効／無効の切り替え（RomStore.setCheatsMaster へ） */
    val onCheatMaster: (RomStore.RomEntry, Boolean) -> Unit,
    /** チートページ：チートの追加（画面側が検証して CheatFile へ保存。追加できたら true） */
    val onCheatAdd: (RomStore.RomEntry, String, String) -> Boolean,
    /** クイック設定ページ：ゲームごとの設定の項目（設定画面と同じ項目・同じ値の読み方） */
    val quickSettings: (RomStore.RomEntry) -> List<LibraryQuickSetting>,
    /** クイック設定ページ：スイッチ項目の変更（設定画面と同じ保存へ） */
    val onQuickSettingBool: (RomStore.RomEntry, String, Boolean) -> Unit,
    /** クイック設定ページ：一覧項目の変更（設定画面と同じ保存へ） */
    val onQuickSettingList: (RomStore.RomEntry, String, String) -> Unit,
    /** プラグインとパッチページ：セーブエディタプラグインの一覧 */
    val plugins: (RomStore.RomEntry) -> List<LibraryPluginRow>,
    /** プラグインとパッチページ：プラグインファイルがあるか（ファイル一覧だけの軽い判定。タブの出し分け用で、中身の解析はしない） */
    val hasPlugins: (RomStore.RomEntry) -> Boolean,
    /** プラグインとパッチページ：プラグインの削除（画面側が既存の確認ダイアログで） */
    val onPluginDelete: (RomStore.RomEntry, String) -> Unit,
    /** プラグインとパッチページ：当たっているパッチの一覧 */
    val patches: (RomStore.RomEntry) -> List<LibraryPatchRow>,
    /** プラグインとパッチページ：パッチを外す（ファイル名で指定。RomStore.removePatch へ） */
    val onPatchRemove: (RomStore.RomEntry, String) -> Unit,
    /** ショートカットページ：ボタンの一覧（画面側が既存の入口から組み立てる） */
    val shortcuts: () -> List<LibraryShortcut>,
    /** ショートカットページ：ボタンを押した（画面側が既存の入口を呼ぶ） */
    val onShortcut: (String) -> Unit,
    /** 表示名ページ：表示名の保存（RomStore.setTitle へ。空は既定に戻す） */
    val onRename: (RomStore.RomEntry, String) -> Unit,
    /** 接続テストページ：中継サーバーの設定とテスト結果の状態 */
    val netTestState: () -> LibraryNetTestState,
    /** 接続テストページ：テストの実行（RelayPicker へ。結果は状態経由で戻る） */
    val onNetTest: () -> Unit,
    /** 表紙ページ：コレクションごとの表紙と所属の一覧 */
    val coverRows: () -> List<LibraryCoverRow>,
    /** 表紙ページ：表紙の変更（Library.setCollectionCover へ。null は既定に戻す） */
    val onSetCover: (String, String?) -> Unit,
    /** ステート写真ページ：そのステートを読んで起動する（通常の起動＋EXTRA_LOAD_STATE） */
    val onStateLaunch: (RomStore.RomEntry, Int) -> Unit,
)

/** 整理ページの 1 ゲームぶん（お気に入りとコレクションの所属） */
class LibraryOrganizeModel(
    val isFavorite: Boolean,
    val collections: List<LibraryCollectionState>,
)

/** 整理ページのコレクション 1 つぶん */
class LibraryCollectionState(
    val id: String,
    val name: String,
    val member: Boolean,
)

/** 名前付きの対象（コレクションの中の並び替えの対象など） */
class LibraryNamedTarget(
    val id: String,
    val name: String,
)

/** クイック設定ページの項目 1 つ（設定画面の項目と同じ鍵・同じ値） */
class LibraryQuickSetting(
    val key: String,
    val title: String,
    /** true = スイッチ項目、false = 一覧項目 */
    val isSwitch: Boolean,
    val boolValue: Boolean,
    val listValue: String,
    val entries: List<String>,
    val entryValues: List<String>,
) {
    /** 一覧項目のいまの値の表示名（値が選択肢に無ければ値そのまま） */
    val listLabel: String get() = entries.getOrNull(entryValues.indexOf(listValue)) ?: listValue
}

/** プラグインとパッチページのプラグイン 1 つぶん */
class LibraryPluginRow(
    /** ファイル名（削除の指定に使う） */
    val fileName: String,
    /** 表示の 1 行（SaveEditCore の名前と項目数。既存の文字列で組み立てる） */
    val line: String,
)

/** パッチページのパッチ 1 件（表示名は一意でないため、外す指定はファイル名で行う） */
class LibraryPatchRow(
    /** ファイル名（外す指定に使う） */
    val fileName: String,
    /** 表示名（番号を取り除いた名前。表示専用） */
    val displayName: String,
)

/** ショートカットページのボタン 1 つ */
class LibraryShortcut(
    val id: String,
    val label: String,
)

/** 接続テストページの状態（設定の表示と、テストの結果） */
class LibraryNetTestState(
    /** 中継サーバーの欄の文字（未設定なら空） */
    val relayText: String,
    /** つなぎ方の表示名 */
    val methodLabel: String,
    /** テスト中か */
    val testing: Boolean,
    /** テスト結果の文（まだなら null） */
    val resultText: String?,
    /** テスト結果が「つながった」か */
    val resultOk: Boolean,
)

/** 表紙ページのコレクション 1 つぶん */
class LibraryCoverRow(
    val collectionId: String,
    val name: String,
    /** いま表紙として出るゲームの表示名（所属が無ければ null） */
    val coverTitle: String?,
    /** いま表紙として出るゲーム（表紙の絵に使う。所属が無ければ null） */
    val coverEntry: RomStore.RomEntry?,
    /** 所属しているゲーム（ライブラリの並びの順） */
    val members: List<RomStore.RomEntry>,
)

/** 検索ページの絞り込みボタン 1 つ（上のライブラリのタブと同じ鍵） */
class LibrarySearchFilter(
    val id: String,
    val label: String,
    val selected: Boolean,
)

/** 行の画像の解決（ライブラリ・ウィジェットと同じ順：ボックスアート → 自分で選んだラベル → ラベル → 画面写真）。
 * 候補1つの自動保存で付いた「自分で選んだラベル」は、選んだラベルとして扱わない（カートリッジ表示と同じ） */
fun libraryPanelArtFile(context: Context, store: RomStore, name: String): File? {
    val box = BoxArt.file(store, name)
    if (box.exists()) return box
    val userLabel = BoxArt.labelUserFile(store, name)
    if (userLabel.exists() && !RepoArt.isAutoPickedLabel(context, store, name)) return userLabel
    val label = BoxArt.labelFile(store, name)
    if (label.exists()) return label
    val shot = store.thumbFile(name)
    if (shot.exists()) return shot
    return null
}

/** 同期ボードの行を、今の記録から作る（MainActivity / CartMenuActivity 共用） */
fun librarySyncRows(context: Context): List<LibrarySyncRow> {
    fun row(backend: String, labelRes: Int, configured: Boolean) = LibrarySyncRow(
        backend = backend,
        labelRes = labelRes,
        configured = configured,
        lastRun = SyncLog.entries(context, backend).firstOrNull { it.kind == SyncLog.KIND_RUN },
        conflicts = SyncState.conflicts(context, backend).size,
    )
    return listOf(
        row(SyncState.BACKEND_CLOUD, R.string.sync_backend_cloud, CloudSync.isSignedIn(context)),
        row(SyncState.BACKEND_NAS, R.string.sync_backend_nas, NasSync.isConfigured(context)),
        row(SyncState.BACKEND_FOLDER, R.string.sync_backend_folder, FolderSync.isConfigured(context)),
    ).map { r ->
        // 同期中なら、ボードのカードにも同じ進み具合（SyncProgress の 1 行）を出す
        LibrarySyncRow(r.backend, r.labelRes, r.configured, r.lastRun, r.conflicts, SyncProgress.summaryLine(context, r.backend))
    }
}

/**
 * ライブラリ表示中の 2 つ目の画面に出すパネル（再開／同期／更新／セーブ管理／メモの
 * 5 ページ＋検索中だけ差し込む検索ページ）。
 *
 * 仕組みはゲーム中のクイック操作パネル（SecondScreenPanel）と同じ：
 * プレゼンテーション用の画面があるかどうかだけで決め、自分の画面は避け、
 * 設定で指定した画面があればそれを優先し、画面が無くなったら自動で閉じる。
 * 出すかどうかはゲーム中のパネルと同じ共通設定（secondScreenPanel）に従う。
 * 画面側は、ライブラリの画面が生きている間 start したままにする（設定や
 * ほかの画面・別のメニューへ移っても閉じない）。stop するのは、ゲームが
 * 始まるとき（ゲーム中のパネルが同じ画面を引き継ぐ）と、ライブラリの
 * 画面自体が終わるときだけ。前面に戻ってきたら recheck で設定の変化を拾う。
 */
class LibrarySecondPanel(
    private val activity: AppCompatActivity,
    /** 設定で選んだ画面の ID。-1 は自動（共通設定 panelDisplay） */
    private val chosenDisplayId: () -> Int,
    /** 共通設定 secondScreenPanel がオンか */
    private val enabled: () -> Boolean,
    private val links: LibraryPanelLinks,
    /** 最後に開いていたページ（記録の読み）。初めては 0（再開） */
    private val initialPage: () -> Int,
    /** ページが変わったときの記録 */
    private val onPageChange: (Int) -> Unit,
    /** 省電力の間隔（分。共通設定 panelDim。ゲーム中のパネルと同じ） */
    private val dimMinutes: () -> Int,
) : DisplayManager.DisplayListener {
    private val dm = activity.getSystemService(DisplayManager::class.java)
    private var presentation: LibraryPanelPresentation? = null
    private var shownDisplayId = -1
    private var page = -1 // -1 = まだ記録を読んでいない
    /** 操作を受け付けない（ゲーム起動の引き継ぎ中。表示はそのまま残す） */
    private var inputBlocked = false
    /** 入力途中の状態（ロック・下書き類）はここで持つ（パネルを作り直しても引き継がれる） */
    private val panelState = LibraryPanelState()

    fun start() {
        dm?.registerDisplayListener(this, Handler(Looper.getMainLooper()))
        update()
    }

    fun stop() {
        dm?.unregisterDisplayListener(this)
        dismiss()
    }

    /** 操作の受け付けを止める・戻す（表示はそのまま。ゲーム起動の引き継ぎの間だけ止める） */
    fun setInputBlocked(blocked: Boolean) {
        inputBlocked = blocked
        presentation?.inputBlocked = blocked
    }

    /** 表示中のページを作り直す（記録が変わったとき：同期が終わった・画面へ戻ってきた等） */
    fun refreshContent() {
        presentation?.rebuild()
    }

    /**
     * 出すかどうかの判定だけやり直す（設定で切られた・出す画面が変わった等）。
     * 画面が同じで表示中なら何もしない（出しっぱなしのまま）。画面側が前面に
     * 戻ってきたときに呼ぶ（パネルは画面を離れても閉じない作りになったため、
     * 設定の変化はここで拾う）
     */
    fun recheck() {
        update()
    }

    private fun currentPage(): Int {
        if (page < 0) page = initialPage().coerceIn(0, LibraryPanelContent.PAGE_COUNT - 1)
        return page
    }

    private fun ownDisplayId(): Int =
        (if (Build.VERSION.SDK_INT >= 30) activity.display else activity.windowManager.defaultDisplay)?.displayId
            ?: Display.DEFAULT_DISPLAY

    private fun pickDisplay(): Display? {
        val all = dm?.getDisplays(DisplayManager.DISPLAY_CATEGORY_PRESENTATION) ?: return null
        val mine = ownDisplayId()
        val candidates = all.filter { it.displayId != mine }
        val chosen = chosenDisplayId()
        if (chosen >= 0) candidates.firstOrNull { it.displayId == chosen }?.let { return it }
        // 今出している画面が候補に残っている間はそちらを優先する。候補の先頭は
        // システムの優先順で決まるため、新しい画面を挿すと並びが変わり、表示先が
        // 移る余地がある（設定で選んだ画面がある場合は上の分岐で既に決まって
        // いるので、そちらが優先。ゲーム中のパネルの pickDisplay と同じ形）
        if (shownDisplayId >= 0) candidates.firstOrNull { it.displayId == shownDisplayId }?.let { return it }
        return candidates.firstOrNull()
    }

    private fun update() {
        val d = if (enabled()) pickDisplay() else null
        if (d == null) {
            dismiss()
            return
        }
        if (shownDisplayId == d.displayId && presentation != null) return
        dismiss()
        shownDisplayId = d.displayId
        val created = runCatching {
            LibraryPanelPresentation(
                activity, d, links,
                getPage = { currentPage() },
                setPage = { p -> page = p; onPageChange(p) },
                dimMinutes = dimMinutes,
                state = panelState,
            )
        }.getOrElse {
            shownDisplayId = -1
            return
        }
        presentation = created
        created.inputBlocked = inputBlocked // 作り直しのときも、受け付けない状態を引き継ぐ
        runCatching { created.show() }.onFailure {
            runCatching { created.dismiss() }
            if (presentation === created) presentation = null
            shownDisplayId = -1
        }
    }

    private fun dismiss() {
        presentation?.let { runCatching { it.dismiss() } }
        presentation = null
        shownDisplayId = -1
    }

    override fun onDisplayAdded(displayId: Int) = update()
    override fun onDisplayRemoved(displayId: Int) = update()
    override fun onDisplayChanged(displayId: Int) = update()
}

/**
 * パネル本体。中身の組み立ては LibraryPanelContent（表示先が無くても組み立てられる形）。
 *
 * 省電力：しばらく触られないと、ゲーム中のパネルと同じ流儀（黒い覆い＋タイマー＋
 * 触れたら戻す）で、まず覆い（alpha 0.92）で暗くし、それでも触られなければ
 * 覆いを真っ黒にして、この画面の窓の明るさも最小にする（上の画面の窓には触らない）。
 * 間隔はゲーム中のパネルと同じ共通設定（panelDim 分）。0（未設定）のときは
 * ライブラリ側の既定 3 分にする（ゲーム中のパネルの既定は変えない）。
 * 触る以外に、画面側の動き（選択の変化・同期やチェックの完了など、作り直しの契機）
 * でも戻る。閉じるときはタイマーを止め、明るさを元に戻すので、ゲーム中の
 * パネルと取り合うことはない。
 */
private class LibraryPanelPresentation(
    context: Context, display: Display,
    links: LibraryPanelLinks,
    getPage: () -> Int,
    setPage: (Int) -> Unit,
    private val dimMinutes: () -> Int,
    private val state: LibraryPanelState,
) : Presentation(context, display) {
    private val content = LibraryPanelContent(context, links, getPage, setPage, state)
    private val handler = Handler(Looper.getMainLooper())
    private var dimOverlay: View? = null

    init {
        // キー入力の受け取り先にはならない（ボタン操作は上の画面へ。タッチはそのまま効く）。
        // 唯一の例外はメモページ：文字入力のために、そのページを開いている間だけ受け取りに戻す
        content.onPageShown = { p -> window?.setPanelKeyFocusable(p == LibraryPanelContent.PAGE_MEMO) }
        // 閉じられるとき（表示先の変更による作り直し等）は、表示中のメモ入力を
        // 下書きへ控えてから閉じる（ページ切替のときと同じ控え。控え先は外側の
        // 保持なので、作り直された先でも下書きが残る）
        setOnDismissListener { content.snapshotMemoDraft() }
    }
    /** 0 = 通常、1 = 減光（覆い）、2 = 消灯（覆い真っ黒＋窓の明るさ最小） */
    private var dimStage = 0

    /** 操作を受け付けない（ゲーム起動の引き継ぎ中）。見た目はそのまま、タッチとキーは全て飲み込む */
    var inputBlocked = false

    private val stage1Runnable = Runnable {
        setDimStage(1)
        handler.postDelayed(stage2Runnable, idleMs())
    }
    private val stage2Runnable = Runnable { setDimStage(2) }

    private fun idleMs(): Long {
        val m = dimMinutes()
        return (if (m > 0) m else DEFAULT_DIM_MINUTES) * 60_000L
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window?.keepKeysOnMainScreen()
        val root = FrameLayout(context)
        root.addView(content.build(), FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
        val overlay = View(context).apply {
            setBackgroundColor(Color.BLACK)
            alpha = DIM_ALPHA
            visibility = View.GONE
        }
        dimOverlay = overlay
        root.addView(overlay, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
        setContentView(root)
        resetIdle()
    }

    override fun onStop() {
        handler.removeCallbacks(stage1Runnable)
        handler.removeCallbacks(stage2Runnable)
        setDimStage(0)
        super.onStop()
    }

    private fun setDimStage(stage: Int) {
        dimStage = stage
        val overlay = dimOverlay
        when (stage) {
            1 -> {
                overlay?.alpha = DIM_ALPHA
                overlay?.visibility = View.VISIBLE
            }
            2 -> {
                overlay?.alpha = 1f
                overlay?.visibility = View.VISIBLE
                setWindowBrightness(0.01f)
            }
            else -> {
                overlay?.visibility = View.GONE
                setWindowBrightness(-1f) // -1 = 端末の設定どおり（BRIGHTNESS_OVERRIDE_NONE）
            }
        }
    }

    private fun setWindowBrightness(v: Float) {
        val w = window ?: return
        val lp = w.attributes
        if (lp.screenBrightness != v) {
            lp.screenBrightness = v
            w.attributes = lp
        }
    }

    /** 触られた・画面側の動きがあった：消灯／減光を戻し、タイマーを仕切り直す */
    private fun resetIdle() {
        handler.removeCallbacks(stage1Runnable)
        handler.removeCallbacks(stage2Runnable)
        if (dimStage != 0) setDimStage(0)
        handler.postDelayed(stage1Runnable, idleMs())
    }

    /** 画面側の動き（作り直しの契機）を省電力のタイマーにも伝える */
    fun noteActivity() = resetIdle()

    override fun dispatchTouchEvent(ev: android.view.MotionEvent): Boolean {
        if (inputBlocked) return true // 引き継ぎ中は操作を受け付けない（下のボタンへは渡さない。暗転の戻しもしない）
        if (dimStage != 0) {
            // 暗くなっている間は、触れても戻すだけ（下のボタンには渡さない。ゲーム中のパネルと同じ）
            if (ev.actionMasked == android.view.MotionEvent.ACTION_DOWN) resetIdle()
            return true
        }
        resetIdle()
        return super.dispatchTouchEvent(ev)
    }

    /**
     * 戻る／ESC キーでは閉じない。メモページの間だけ窓がキー受け取りに戻るため、
     * 入力欄でも IME でも消費されなかった戻る／ESC が Dialog の既定動作
     * （onBackPressed → 自分を閉じる）に届く経路がある。閉じられると外側
     * （LibrarySecondPanel）は閉じられた実体を指したままになり、出し直す経路が
     * 無くパネルが二度と出なくなる。このパネルを閉じるのは外側の判断だけとし、
     * ここでは何もしない（プログラムからの dismiss には影響しない。入力欄が
     * 消費したキーはここへ届かないため、メモ入力の動きも変わらない）
     */
    @Deprecated("Deprecated in Java")
    override fun onBackPressed() {
        // 何もしない（上のコメント参照）
    }

    override fun dispatchKeyEvent(ev: android.view.KeyEvent): Boolean {
        if (inputBlocked) return true // 引き継ぎ中はキーも受け付けない（メモ入力の受け取りに戻っていても渡さない）
        if (state.locked) return true // ロック中もキーを受け付けない（タッチは覆いが塞ぐが、キーはフォーカスを持つメモ入力欄へ届いてしまうため。塞ぎ方は引き継ぎ中と同じ）
        if (dimStage != 0) {
            // 暗転中はキーもタッチと同じ扱い：暗転を戻すだけで、入力欄へは届けない
            // （この確認が無いと、見えないままメモ入力欄へ文字が入り続けていた）
            if (ev.action == android.view.KeyEvent.ACTION_DOWN) resetIdle()
            return true
        }
        return super.dispatchKeyEvent(ev)
    }

    fun rebuild() {
        content.rebuild()
        noteActivity()
    }

    companion object {
        private const val DIM_ALPHA = 0.92f
        private const val DEFAULT_DIM_MINUTES = 3
    }
}

/**
 * パネルの中身（タブの段＋ページ）。見た目はゲーム中のパネルと全く同じ部品・色・
 * 大きさ（面 #141218、ボタン面 #2B2930、ブランド色 #6A4BC4、角の丸み 16dp、
 * 間隔 8dp、タブは高さ 56dp・文字 15sp）。ページは再開／同期／更新／
 * セーブ管理／メモ／チート／クイック設定／接続テスト＋条件つきの
 * プラグインとパッチ＋差し込みの検索・同期の進み具合で、
 * 切り替えの作りはゲーム中のパネルと同じ（選んだタブがブランド色になる、
 * 同じページの作り直しでは表示位置を引き継ぐ）。
 */
/**
 * パネルの入力途中の状態（タッチロック、メモの下書き、チート追加の入力、
 * 表示名の入力）。ゲーム中のパネルがページとロックを外側（SecondScreenPanel）
 * で持つのと同じ流儀で、ここに持ち、パネルを作り直しても引き継がれるように
 * する（中身のインスタンス変数のままでは、作り直しのたびに消えていた）。
 * 記録には残さない（この起動の間だけ）。
 */
class LibraryPanelState {
    var locked = false
    /** メモの下書き（ゲーム名を鍵に、ゲームごとに持つ。1 件分だけだと、別のゲームの
     * メモページを開いた後の控えで、前のゲームの未保存の下書きが黙って上書きされて
     * 消えるため）。カーソル位置（選択範囲）も文字と一緒に持つ（作り直しで末尾へ
     * 戻らないように） */
    class MemoDraft(val text: String, val selStart: Int, val selEnd: Int)
    val memoDrafts = mutableMapOf<String, MemoDraft>()
    /** いまメモ入力を出しているゲーム（下書きの帰属を決める） */
    var memoShownFor: String? = null
    /** チート追加の入力（対象のゲームが変わったら作り直す） */
    var cheatShownFor: String? = null
    var cheatField = 1
    var cheatNameDraft = ""
    var cheatCodesDraft = ""
    /** クイック設定で選択肢を開いているゲーム（対象が変わったら開いた状態を戻す） */
    var quickShownFor: String? = null
    /** クイック設定で開いている選択肢の鍵（パネルを作り直しても開いたままにする） */
    var quickExpandedKey: String? = null
}

class LibraryPanelContent(
    private val context: Context,
    private val links: LibraryPanelLinks,
    private val getPage: () -> Int,
    private val setPage: (Int) -> Unit,
    private val state: LibraryPanelState = LibraryPanelState(),
) {
    private var tabBtns: List<Button> = emptyList()
    private var tabScroll: HorizontalScrollView? = null
    private var tabRowLayout: LinearLayout? = null
    /** いまタブに出ているページ番号（番号は従来のまま。タブの並びと対応する） */
    private var currentTabIds: List<Int> = emptyList()

    /** ページ番号 → タブの表示名（残すページだけ） */
    private val tabLabels = mapOf(
        0 to R.string.libpanel_tab_resume,
        1 to R.string.libpanel_tab_sync,
        2 to R.string.libpanel_tab_update,
        3 to R.string.libpanel_tab_saves,
        4 to R.string.rom_memo,
        8 to R.string.cheat_title,
        9 to R.string.menu_game_settings,
        10 to R.string.libpanel_tab_plugins,
        13 to R.string.libpanel_tab_nettest,
    )

    /**
     * タブに出すページ（番号は従来のまま。整理・並び替えと絞り込み・隠した
     * ゲーム・ショートカット・表示名・表紙・ステート写真はパネルに出さない）。
     * プラグインとパッチ（10）は、選ばれているゲームに対象のファイルが
     * あるときだけ出す（ファイルの有無は画面側の窓口＝実際の置き場所の
     * 読み取りで判定する。プラグインはファイル一覧の有無だけで判定し、
     * 中身の解析はページ構築のときだけにする）
     */
    private fun tabPageIds(): List<Int> {
        val ids = arrayListOf(0, 1, 2, 3, 4, 8, 9)
        val entry = links.selectedEntry()
        if (entry != null && (links.hasPlugins(entry) || links.patches(entry).isNotEmpty())) {
            ids += 10
        }
        ids += 13
        return ids
    }

    /** タブ行を作り直す（顔ぶれが変わったとき。ロックボタンは末尾に付け直す） */
    private fun refreshTabs() {
        val row = tabRowLayout ?: return
        row.removeAllViews()
        currentTabIds = tabPageIds()
        tabBtns = currentTabIds.map { page ->
            Button(context).apply {
                text = context.getString(tabLabels.getValue(page))
                styleTab(this, page == shownPage)
                setOnClickListener { if (!locked) showPage(page) }
            }
        }
        for ((i, b) in tabBtns.withIndex()) {
            row.addView(b, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, px(56)).apply {
                if (i > 0) marginStart = px(8)
            })
        }
        lockBtn?.let { lb ->
            row.addView(lb, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, px(56)).apply {
                marginStart = px(8)
            })
        }
        // ロック中に作り直した場合は、タブの薄さも付け直す
        if (locked) for (b in tabBtns) { b.alpha = 0.45f; b.isEnabled = false }
    }
    private var pageHolder: FrameLayout? = null
    private var shownPage = -1
    /** 更新ボードの進み具合表示の参照（%だけの変化ではページ全体を作り直さず、その場で書き換えるために保持する） */
    private var updatePctText: TextView? = null
    private var updatePctBar: android.widget.ProgressBar? = null
    /** 更新ボードを作ったときの状態の種類（%を除く全項目の写し。%だけ変わったかの照合に使う） */
    private var updateBuiltKind: String? = null
    /** ページが切り替わったときの知らせ（窓のキー受け取りの切り替えに使う。表示側が入れる） */
    var onPageShown: ((Int) -> Unit)? = null
    /** 画像の控え（パス → 更新時刻と読み込み済み画像）。作り直すたびの読み直しを避ける */
    private val thumbCache = HashMap<String, Pair<Long, android.graphics.Bitmap>>()

    private fun px(v: Int): Int = (v * context.resources.displayMetrics.density).toInt()

    // 見た目（ゲーム中のパネル SecondScreenPanel と同じ値）
    private val colorBg = Color.rgb(20, 18, 24) // #141218
    private val colorBtn = Color.rgb(43, 41, 48) // #2B2930
    private val colorBtnPressed = Color.rgb(62, 58, 74)
    private val colorBrand = Color.rgb(106, 75, 196) // #6A4BC4
    private val colorBrandPressed = Color.rgb(125, 99, 210)
    private val colorText = Color.rgb(230, 225, 229) // #E6E1E5
    private val colorSub = Color.rgb(202, 196, 208) // #CAC4D0
    private val colorAccent = Color.rgb(205, 191, 245) // #CDBFF5
    private val colorRow = Color.rgb(33, 31, 38) // #211F26
    private val colorRowPressed = Color.rgb(50, 47, 58)
    private val colorFail = Color.rgb(242, 184, 181) // 失敗の文字（暗い面で読める薄い赤）

    private fun rounded(color: Int, radiusDp: Int): GradientDrawable =
        GradientDrawable().apply { setColor(color); cornerRadius = px(radiusDp).toFloat() }

    private fun stateBg(normal: Int, pressed: Int, radiusDp: Int): StateListDrawable =
        StateListDrawable().apply {
            addState(intArrayOf(android.R.attr.state_pressed), rounded(pressed, radiusDp))
            addState(intArrayOf(), rounded(normal, radiusDp))
        }

    /** 小さいボタン共通の見た目（ゲーム中のパネルと同じ） */
    private fun styleSmallButton(b: Button) {
        b.background = stateBg(colorBtn, colorBtnPressed, 16)
        b.setTextColor(colorText)
        b.textSize = 15f
        b.isAllCaps = false
        b.maxLines = 1
        b.setPadding(px(16), 0, px(16), 0)
        b.minimumWidth = 0
        b.setMinWidth(0)
    }

    /**
     * ラベルがボタンの幅に1行で収まるよう、文字サイズを自動で縮小する（最小10spまで）。
     * maxLines=1 だけでは折り返しを防げないため、長い言語のラベルが2行になって切れるのを防ぐ。
     * 収まる場合は現在の大きさ（styleSmallButton の 15sp）のまま変わらない。
     */
    private fun fitButtonLabel(b: Button) {
        b.setAutoSizeTextTypeUniformWithConfiguration(
            10, 15, 1, android.util.TypedValue.COMPLEX_UNIT_SP
        )
    }

    /** タブの見た目（選んでいるタブはブランド色の面＋白文字） */
    private fun styleTab(b: Button, selected: Boolean) {
        if (selected) {
            b.background = stateBg(colorBrand, colorBrandPressed, 16)
            b.setTextColor(Color.WHITE)
        } else {
            b.background = stateBg(colorBtn, colorBtnPressed, 16)
            b.setTextColor(colorText)
        }
        b.textSize = 15f
        b.isAllCaps = false
        b.maxLines = 1
        b.setPadding(px(16), 0, px(16), 0)
        b.minimumWidth = 0
        b.setMinWidth(0)
    }

    /** タッチロック中か（外側の保持 [state] に置く。ゲーム中へは持ち込まない） */
    private var locked: Boolean
        get() = state.locked
        set(v) { state.locked = v }
    private var lockBtn: Button? = null
    private var lockOverlay: View? = null

    fun build(): View {
        val col = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(px(12), px(12), px(12), px(12))
            setBackgroundColor(colorBg)
        }
        val tabRow = LinearLayout(context).apply { orientation = LinearLayout.HORIZONTAL }
        tabRowLayout = tabRow
        // タッチロック（タブ行の末尾。タップでも長押しでも付け外しできる。
        // 長押しは true を返して消費されるので、1 回の操作で 2 回切り替わることはない。
        // ロック中はボタンが赤くなり、ページの上に覆いが出る）
        val lb = Button(context)
        lb.text = context.getString(R.string.panel_lock_btn)
        styleTab(lb, false)
        lb.setOnClickListener { applyLock(!locked) }
        lb.setOnLongClickListener { applyLock(!locked); true }
        lockBtn = lb
        refreshTabs() // タブの顔ぶれは refreshTabs が組み立てる（ロックボタンも末尾に付く）
        val scroll = HorizontalScrollView(context).apply {
            isHorizontalScrollBarEnabled = false
            isHorizontalFadingEdgeEnabled = true
            setFadingEdgeLength(px(28))
        }
        scroll.addView(tabRow)
        tabScroll = scroll
        col.addView(scroll, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
            bottomMargin = px(8)
        })
        val holder = FrameLayout(context)
        pageHolder = holder
        // ページの上にロックの覆いを重ねるための入れ物（覆いはページだけを覆い、
        // タブ行のロックボタンは覆いの外に残るので、いつでも外せる）
        val wrap = FrameLayout(context)
        wrap.addView(holder, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
        val overlay = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
            setBackgroundColor(0xB3000000.toInt())
            isClickable = true
            visibility = View.GONE
        }
        overlay.addView(TextView(context).apply {
            text = context.getString(R.string.panel_locked)
            setTextColor(Color.WHITE)
            textSize = 20f
            gravity = Gravity.CENTER
        })
        overlay.addView(TextView(context).apply {
            text = context.getString(R.string.panel_locked_hint)
            setTextColor(colorSub)
            textSize = 13f
            gravity = Gravity.CENTER
        }, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = px(6) })
        lockOverlay = overlay
        wrap.addView(overlay, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
        col.addView(wrap, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))
        showPage(fallbackPage())
        // 開いた時点で既に検索中・同期中なら、そのまま差し込みページにする
        if (links.syncProgress().isNotEmpty()) {
            insertKind = 2
            returnPage = getPage()
            showPage(PAGE_SYNC_PROGRESS)
        } else if (links.searchActive()) {
            insertKind = 1
            returnPage = getPage()
            showPage(PAGE_SEARCH)
        }
        // 作り直しの時点でロック中なら、覆いとボタンの見た目も付け直す
        if (locked) applyLock(true)
        return col
    }

    /**
     * 差し込みページの状態（0 = 無し、1 = 検索、2 = 同期の進み具合）。
     * 同期中は進み具合ページを最優先で差し込み、終わったら前のページへ戻す。
     * 検索も同じ作り（開いたら差し込み、閉じたら戻す）
     */
    private var insertKind = 0
    private var returnPage = 0

    /** タブに出すページのうち、記録のページが出ていればそれを、出ていなければ先頭のタブを出す */
    private fun fallbackPage(): Int {
        val rec = getPage()
        return if (rec in currentTabIds) rec else currentTabIds.firstOrNull() ?: 0
    }

    /** いまのページを作り直す（記録の変化を反映する） */
    fun rebuild() {
        if (pageHolder == null) return
        // タブの顔ぶれ（プラグインとパッチの有無）が変わっていれば、タブを作り直す。
        // 表示中のページが消えた場合は、記録のページ（出なければ先頭）へ移る
        val ids = tabPageIds()
        if (ids != currentTabIds) {
            refreshTabs()
            if (shownPage >= 0 && shownPage != PAGE_SEARCH && shownPage != PAGE_SYNC_PROGRESS && shownPage !in currentTabIds) {
                // 表示ページが消えたので移る。ここで処理を終えると、この回は
                // 差し込み判定（同期の進み具合・検索）が飛んでしまい、大きな
                // ファイルの転送中のように次の契機が来ない間は、進み具合
                // ページがその同期の間ずっと出ないことがあった。そのまま
                // 下の差し込み判定へ進む
                showPage(fallbackPage())
            }
        }
        val want = when {
            links.syncProgress().isNotEmpty() -> 2
            links.searchActive() -> 1
            else -> 0
        }
        if (want != insertKind) {
            if (want == 0) {
                insertKind = 0
                if (shownPage == PAGE_SEARCH || shownPage == PAGE_SYNC_PROGRESS) {
                    showPage(returnPage)
                    return
                }
            } else {
                if (insertKind == 0 && shownPage >= 0 && shownPage != PAGE_SEARCH && shownPage != PAGE_SYNC_PROGRESS) {
                    returnPage = shownPage
                }
                insertKind = want
                showPage(if (want == 2) PAGE_SYNC_PROGRESS else PAGE_SEARCH)
                return
            }
        }
        showPage(if (shownPage >= 0) shownPage else fallbackPage())
    }

    private fun showPage(requested: Int) {
        snapshotMemoDraft() // 前のページのメモ入力があれば、消える前に控える
        // タブに出ていない通常ページ（記録に残っていた削除済みページ等）は、先頭のタブへ倒す
        var p = if (requested != PAGE_SEARCH && requested != PAGE_SYNC_PROGRESS && requested !in currentTabIds) {
            fallbackPage()
        } else requested
        // 差し込み中（検索・同期の進み具合）にタブで通常ページが選ばれたら、
        // 差し込みの最優先はそのままにして、選ばれたページは「差し込みが
        // 終わったら戻るページ」として記録だけ更新する。こうしないと、同期中に
        // タブを一度変えただけで、表示ページが通常ページに移ったままになり、
        // 進み具合ページがその同期の間は二度と差し込まれなくなる
        if (insertKind != 0 && p != PAGE_SEARCH && p != PAGE_SYNC_PROGRESS) {
            returnPage = p
            setPage(p)
            p = if (insertKind == 2) PAGE_SYNC_PROGRESS else PAGE_SEARCH
        }
        if (p != PAGE_SEARCH && p != PAGE_SYNC_PROGRESS) setPage(p)
        tabBtns.forEachIndexed { i, b -> styleTab(b, currentTabIds.getOrNull(i) == p) }
        val tabIdx = currentTabIds.indexOf(p)
        tabBtns.getOrNull(tabIdx)?.let { btn ->
            tabScroll?.post {
                btn.requestRectangleOnScreen(android.graphics.Rect(0, 0, btn.width, btn.height), false)
            }
        }
        val holder = pageHolder ?: return
        onPageShown?.invoke(p)
        // 更新ボード表示中に進み具合（%）だけが変わった場合は、ページ全体を
        // 作り直さず、%の文言とバーだけをその場で書き換えて終える。全体を
        // 作り直すと、ボタンを押している間にビューが差し替わってタップが
        // 落ちる（上の画面の帯 refreshUpdateBar と同じ作法）
        if (p == 2 && shownPage == 2 && refreshUpdatePctInPlace()) return
        // 同じページの作り直しでは、いま見ている位置を引き継ぐ（ゲーム中のパネルと同じ）
        val keepY = if (p == shownPage) (holder.getChildAt(0) as? ScrollView)?.scrollY ?: 0 else 0
        holder.removeAllViews()
        val view = when (p) {
            1 -> syncView()
            2 -> updateView()
            3 -> manageView()
            PAGE_MEMO -> memoView()
            8 -> cheatsView()
            9 -> quickSettingsView()
            10 -> pluginsView()
            13 -> netTestView()
            PAGE_SEARCH -> searchView()
            PAGE_SYNC_PROGRESS -> syncProgressView()
            else -> resumeView()
        }
        val lp = FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)
        holder.addView(view, lp)
        shownPage = p
        if (keepY > 0 && view is ScrollView) {
            view.viewTreeObserver.addOnGlobalLayoutListener(object : android.view.ViewTreeObserver.OnGlobalLayoutListener {
                override fun onGlobalLayout() {
                    view.viewTreeObserver.removeOnGlobalLayoutListener(this)
                    view.scrollTo(0, keepY)
                }
            })
        }
    }

    /** 画像を読む（表示枠に合わせて間引いて読み、同じファイルは控えを使い回す。ゲーム中のパネルと同じ） */
    private fun thumbFor(file: File): android.graphics.Bitmap? {
        val path = file.absolutePath
        val mtime = runCatching { file.lastModified() }.getOrDefault(0L)
        thumbCache[path]?.let { (t, bmp) -> if (t == mtime) return bmp }
        val bmp = runCatching { BoxArt.thumb(file, px(84)) }.getOrNull()
        if (bmp != null) thumbCache[path] = mtime to bmp else thumbCache.remove(path)
        return bmp
    }

    private fun artView(entry: RomStore.RomEntry): View {
        val bmp = links.artFile(entry)?.let { thumbFor(it) }
        if (bmp != null) {
            return ImageView(context).apply {
                setImageBitmap(bmp)
                scaleType = ImageView.ScaleType.FIT_CENTER
                setBackgroundColor(colorBtn)
            }
        }
        return TextView(context).apply {
            text = links.title(entry)
            setTextColor(colorSub)
            textSize = 11f
            maxLines = 3
            gravity = Gravity.CENTER
            setBackgroundColor(colorBtn)
            setPadding(px(4), px(4), px(4), px(4))
        }
    }

    // ---------- 再開ページ ----------

    private fun resumeView(): View {
        val resume = links.resumeEntry()
        val recents = links.recentEntries()
        if (resume == null && recents.isEmpty()) return messageView(R.string.libpanel_no_history)
        val scroll = ScrollView(context)
        val col = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(px(4), px(2), px(4), px(4))
        }
        val fmt = SimpleDateFormat("M/d HH:mm", Locale.JAPAN)
        if (resume != null) {
            // 続きのセーブがあるゲーム：大きな「続きから遊ぶ」の面。
            // 押したときの動きはライブラリからの通常の起動そのまま（起動した画面が
            // 専用ステートを見つけて、読み込むか聞く。どちらを選んでも消費される）
            val card = LinearLayout(context).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                setPadding(px(12), px(12), px(12), px(12))
                background = stateBg(colorBrand, colorBrandPressed, 16)
            }
            card.addView(artView(resume), LinearLayout.LayoutParams(px(112), px(84)))
            val texts = LinearLayout(context).apply {
                orientation = LinearLayout.VERTICAL
                setPadding(px(12), 0, 0, 0)
            }
            texts.addView(TextView(context).apply {
                text = links.title(resume)
                setTextColor(Color.WHITE)
                textSize = 17f
                typeface = android.graphics.Typeface.DEFAULT_BOLD
                maxLines = 2
                ellipsize = android.text.TextUtils.TruncateAt.END
            })
            texts.addView(TextView(context).apply {
                text = context.getString(R.string.libpanel_resume)
                setTextColor(Color.WHITE)
                textSize = 15f
            }, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = px(4) })
            val savedAt = links.resumeModified(resume)
            if (savedAt > 0) {
                texts.addView(TextView(context).apply {
                    text = fmt.format(Date(savedAt))
                    setTextColor(0xCCFFFFFF.toInt())
                    textSize = 12f
                }, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = px(2) })
            }
            card.addView(texts, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
            card.setOnClickListener { links.onLaunch(resume) }
            col.addView(card, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                topMargin = px(4); bottomMargin = px(4)
            })
        }
        if (recents.isNotEmpty()) {
            col.addView(TextView(context).apply {
                text = context.getString(R.string.libpanel_recent)
                setTextColor(colorSub)
                textSize = 13f
                setPadding(px(6), px(6), px(6), px(4))
            })
            for (e in recents) {
                val row = LinearLayout(context).apply {
                    orientation = LinearLayout.HORIZONTAL
                    gravity = Gravity.CENTER_VERTICAL
                    setPadding(px(10), px(8), px(10), px(8))
                    background = stateBg(colorRow, colorRowPressed, 16)
                }
                row.addView(artView(e), LinearLayout.LayoutParams(px(84), px(63)))
                val texts = LinearLayout(context).apply {
                    orientation = LinearLayout.VERTICAL
                    setPadding(px(10), 0, 0, 0)
                }
                texts.addView(TextView(context).apply {
                    text = links.title(e)
                    setTextColor(Color.WHITE)
                    textSize = 15f
                    maxLines = 1
                    ellipsize = android.text.TextUtils.TruncateAt.END
                })
                val played = links.lastPlayed(e)
                if (played > 0) {
                    texts.addView(TextView(context).apply {
                        text = fmt.format(Date(played))
                        setTextColor(colorSub)
                        textSize = 12f
                    })
                }
                row.addView(texts, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
                row.setOnClickListener { links.onLaunch(e) }
                col.addView(row, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                    topMargin = px(4); bottomMargin = px(4)
                })
            }
        }
        scroll.addView(col)
        return scroll
    }

    // ---------- 同期ボード ----------

    private fun syncView(): View {
        val scroll = ScrollView(context)
        val col = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(px(4), px(2), px(4), px(4))
        }
        for (r in links.syncRows()) {
            val card = LinearLayout(context).apply {
                orientation = LinearLayout.VERTICAL
                setPadding(px(12), px(10), px(12), px(10))
                background = stateBg(colorRow, colorRowPressed, 16)
            }
            card.addView(TextView(context).apply {
                text = context.getString(r.labelRes)
                setTextColor(Color.WHITE)
                textSize = 15f
            })
            for ((lineText, lineColor) in syncStatusLines(r)) {
                card.addView(TextView(context).apply {
                    text = lineText
                    setTextColor(lineColor)
                    textSize = 13f
                }, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = px(2) })
            }
            // 同期中は、進み具合ページと同じ SyncProgress の 1 行をカードにも出す（状態は 1 つだけ）
            if (r.progressLine != null) {
                card.addView(TextView(context).apply {
                    text = r.progressLine
                    setTextColor(colorAccent)
                    textSize = 13f
                }, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = px(2) })
            }
            val btn = Button(context)
            btn.text = context.getString(R.string.cloud_now_title)
            styleSmallButton(btn)
            btn.setOnClickListener { links.onSyncNow(r.backend) }
            card.addView(btn, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, px(48)).apply { topMargin = px(8) })
            col.addView(card, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                topMargin = px(4); bottomMargin = px(4)
            })
        }
        scroll.addView(col)
        return scroll
    }

    /** 同期先 1 つの状態の行（文と色）。記録の言葉への直し方は SyncUi と同じ既存文字列を使う */
    private fun syncStatusLines(r: LibrarySyncRow): List<Pair<String, Int>> {
        if (!r.configured) {
            val res = when (r.backend) {
                SyncState.BACKEND_CLOUD -> R.string.cloud_need_signin
                SyncState.BACKEND_NAS -> R.string.nas_need_config
                else -> R.string.folder_not_set
            }
            return listOf(context.getString(res) to colorSub)
        }
        val run = r.lastRun ?: return listOf(context.getString(R.string.libpanel_sync_never) to colorSub)
        val fmt = DateFormat.getDateTimeInstance(DateFormat.MEDIUM, DateFormat.SHORT)
        val out = ArrayList<Pair<String, Int>>()
        if (run.ok) {
            out += context.getString(R.string.cloud_last, fmt.format(Date(run.time))) to colorText
            if (run.up >= 0) {
                val counts = if (run.up == 0 && run.down == 0) context.getString(R.string.sync_success_no_changes)
                else context.getString(R.string.sync_success_counts, run.up, run.down)
                out += counts to colorAccent
            }
        } else {
            out += (context.getString(R.string.sync_status_failed) + " · " + fmt.format(Date(run.time))) to colorFail
            if (run.reason.isNotEmpty()) {
                out += SyncUi.failureReasonText(context, run.reason) to colorSub
                // 直し方が分かっている失敗には案内も添える（お知らせのダイアログと同じ対応表）
                SyncUi.failureGuidanceText(context, r.backend, run.reason)?.let { out += it to colorSub }
            }
        }
        if (r.conflicts > 0) out += context.getString(R.string.libpanel_conflicts, r.conflicts) to colorFail
        return out
    }

    // ---------- 同期の進み具合ページ（差し込み） ----------

    /**
     * 同期が走っている間だけ差し込むページ。出すのは SyncProgress の状態そのまま
     * （同期先・いまの分類・移しているファイル・件数と割合）。終われば rebuild の
     * 差し込みの作りで前のページへ戻る
     */
    private fun syncProgressView(): View {
        val rows = links.syncProgress()
        return pageScroll { col ->
            col.addView(TextView(context).apply {
                text = context.getString(R.string.libpanel_sync_running_title)
                setTextColor(Color.WHITE)
                textSize = 18f
                typeface = android.graphics.Typeface.DEFAULT_BOLD
                setPadding(px(6), px(6), px(6), px(6))
            })
            for (r in rows) {
                val card = LinearLayout(context).apply {
                    orientation = LinearLayout.VERTICAL
                    setPadding(px(12), px(12), px(12), px(12))
                    background = stateBg(colorRow, colorRowPressed, 16)
                }
                card.addView(TextView(context).apply {
                    text = context.getString(r.labelRes)
                    setTextColor(Color.WHITE)
                    textSize = 17f
                    typeface = android.graphics.Typeface.DEFAULT_BOLD
                })
                if (r.folder.isNotEmpty()) {
                    card.addView(TextView(context).apply {
                        text = r.folder
                        setTextColor(colorSub)
                        textSize = 13f
                    }, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = px(2) })
                }
                if (r.current.isNotEmpty()) {
                    card.addView(TextView(context).apply {
                        text = r.current
                        setTextColor(colorText)
                        textSize = 16f
                        maxLines = 2
                        ellipsize = android.text.TextUtils.TruncateAt.END
                    }, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = px(8) })
                }
                val bar = android.widget.ProgressBar(context, null, android.R.attr.progressBarStyleHorizontal).apply {
                    if (r.total > 0) {
                        max = r.total
                        progress = r.done
                    } else {
                        isIndeterminate = true
                    }
                }
                card.addView(bar, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = px(10) })
                // 件数がまだ数えられていない段 (total == 0) では件数行を出さない
                // (SyncProgress.summaryLine の作法。バーが不確定に倒れる条件と揃える)
                if (r.total > 0) {
                    card.addView(TextView(context).apply {
                        text = context.getString(R.string.libpanel_sync_counts, r.done, r.total)
                        setTextColor(colorAccent)
                        textSize = 14f
                    }, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = px(4) })
                }
                col.addView(card, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                    topMargin = px(4); bottomMargin = px(4)
                })
            }
        }
    }

    // ---------- アップデートボード ----------

    /** 更新の状態の種類（%を除く全項目）。%だけが変わったかの照合に使う */
    private fun updateStateKind(st: LibraryUpdateState): String =
        "${st.lastAt}|${st.lastResult}|${st.lastNumber}|${st.lastError}|${st.bgActive}|${st.checking}|${st.readyNumber}"

    /**
     * 表示中の更新ボードの進み具合（%）だけをその場で書き換える。状態の種類
     * （ダウンロード中かどうか・前回の確認の結果など）が作ったときと同じで、
     * 変わったのが%だけのときに限り true を返す。それ以外は false を返し、
     * 呼び出し側（showPage）が従来どおりページ全体を作り直す
     */
    private fun refreshUpdatePctInPlace(): Boolean {
        val text = updatePctText ?: return false
        val bar = updatePctBar ?: return false
        val st = links.updateState()
        if (!st.bgActive) return false
        if (updateStateKind(st) != updateBuiltKind) return false
        val pct = st.bgPct.coerceIn(0, 100)
        text.text = context.getString(R.string.update_downloading, pct)
        bar.progress = pct
        return true
    }

    private fun updateView(): View {
        val st = links.updateState()
        // %だけの変化でその場書き換えができるよう、作ったときの状態の種類を控える
        updatePctText = null
        updatePctBar = null
        updateBuiltKind = updateStateKind(st)
        val scroll = ScrollView(context)
        val col = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(px(4), px(2), px(4), px(4))
        }
        val card = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(px(12), px(10), px(12), px(10))
            background = stateBg(colorRow, colorRowPressed, 16)
        }
        card.addView(TextView(context).apply {
            text = context.getString(R.string.update_last_title)
            setTextColor(Color.WHITE)
            textSize = 15f
        })
        // 前回の確認の日時と結果（設定の「前回の確認」の行と全く同じ組み立て）
        if (st.lastAt <= 0L) {
            card.addView(TextView(context).apply {
                text = context.getString(R.string.update_last_none)
                setTextColor(colorSub)
                textSize = 13f
            }, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = px(2) })
        } else {
            val fmt = DateFormat.getDateTimeInstance(DateFormat.MEDIUM, DateFormat.SHORT)
            card.addView(TextView(context).apply {
                text = fmt.format(Date(st.lastAt))
                setTextColor(colorText)
                textSize = 13f
            }, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = px(2) })
            val (resultText, resultColor) = when (st.lastResult) {
                Updater.CHECK_AVAILABLE -> context.getString(R.string.update_last_available, st.lastNumber) to colorAccent
                Updater.CHECK_FAILED -> context.getString(R.string.update_failed, st.lastError) to colorFail
                else -> context.getString(R.string.update_latest, Updater.versionLabel) to colorText
            }
            card.addView(TextView(context).apply {
                text = resultText
                setTextColor(resultColor)
                textSize = 13f
            }, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = px(2) })
        }
        // 裏ダウンロード中は、ツールバーの帯と同じ状態（進み具合＋キャンセル）を出す
        if (st.bgActive) {
            val pct = st.bgPct.coerceIn(0, 100)
            val pctText = TextView(context).apply {
                text = context.getString(R.string.update_downloading, pct)
                setTextColor(colorText)
                textSize = 13f
            }
            updatePctText = pctText // %だけの変化では、この表示だけをその場で書き換える
            card.addView(pctText, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = px(8) })
            val bar = android.widget.ProgressBar(context, null, android.R.attr.progressBarStyleHorizontal).apply {
                max = 100
                progress = pct
            }
            updatePctBar = bar
            card.addView(bar, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = px(4) })
            val cancel = Button(context)
            cancel.text = context.getString(android.R.string.cancel)
            styleSmallButton(cancel)
            cancel.setOnClickListener { links.onCancelDownload() }
            card.addView(cancel, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, px(48)).apply { topMargin = px(8) })
        }
        // 確認中は、上の画面に出るトーストと同じ文言をパネルにも出す
        // （前はパネル側に手がかりが無く、押せたかどうかが下画面では分からなかった）
        if (st.checking) {
            card.addView(TextView(context).apply {
                text = context.getString(R.string.update_checking)
                setTextColor(colorText)
                textSize = 13f
            }, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = px(8) })
        }
        // ダウンロード済みで未提示の版があれば「入れる」導線を出す：押すと
        // 画面側経由でホスト画面の提示経路（Updater.presentReadyFromPanel）が
        // 入れる確認を出す。前は完了で進捗が消えるだけで、下画面からは
        // 確認を出す手段が無かった
        if (!st.bgActive && st.readyNumber > 0) {
            val installBtn = Button(context)
            installBtn.text = context.getString(R.string.update_install)
            styleSmallButton(installBtn)
            installBtn.setOnClickListener { links.onInstallReady() }
            card.addView(installBtn, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, px(48)).apply { topMargin = px(8) })
        }
        // 「今すぐ確かめる」：設定・歯車メニューと同じ Updater.checkNow を画面側が呼ぶ
        val btn = Button(context)
        btn.text = context.getString(R.string.pg_updateCheck_title)
        styleSmallButton(btn)
        btn.isEnabled = !st.checking
        btn.alpha = if (btn.isEnabled) 1f else 0.5f
        btn.setOnClickListener { links.onCheckNow() }
        card.addView(btn, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, px(48)).apply { topMargin = px(8) })
        col.addView(card, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
            topMargin = px(4); bottomMargin = px(4)
        })
        scroll.addView(col)
        return scroll
    }

    // ---------- セーブ管理ページ ----------

    /** 容量の表示（設定側の profileSizeText と同じ作法：1024 バイト未満はバイト単位で出す。
     * 割り算だけで「 KB」を付けると、EEPROM セーブ（512 バイト）等が「0 KB」になり
     * 空のセーブと見分けが付かなくなる） */
    private fun sizeText(len: Long): String = when {
        len < 1024 -> "$len B"
        len < 1024 * 1024 -> "${len / 1024} KB"
        else -> String.format(Locale.US, "%.1f MB", len / 1048576.0)
    }

    private fun manageView(): View {
        val entry = links.selectedEntry() ?: return messageView(R.string.libpanel_no_selection)
        val m = links.manageModel(entry)
        val scroll = ScrollView(context)
        val col = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(px(4), px(2), px(4), px(4))
        }
        val fmt = SimpleDateFormat("M/d HH:mm", Locale.JAPAN)
        col.addView(TextView(context).apply {
            text = links.title(entry)
            setTextColor(Color.WHITE)
            textSize = 16f
            typeface = android.graphics.Typeface.DEFAULT_BOLD
            maxLines = 1
            ellipsize = android.text.TextUtils.TruncateAt.END
            setPadding(px(6), px(4), px(6), px(6))
        })
        // 電池セーブ
        val saveCard = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(px(12), px(10), px(12), px(10))
            background = stateBg(colorRow, colorRowPressed, 16)
        }
        saveCard.addView(TextView(context).apply {
            text = context.getString(R.string.libpanel_save_title)
            setTextColor(Color.WHITE)
            textSize = 15f
        })
        saveCard.addView(TextView(context).apply {
            text = if (m.saveExists) fmt.format(Date(m.saveModified)) + " · " + sizeText(m.saveSize)
            else context.getString(R.string.save_none)
            setTextColor(colorSub)
            textSize = 13f
        }, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = px(2) })
        if (m.backupCount > 0) {
            saveCard.addView(TextView(context).apply {
                text = context.getString(R.string.libpanel_backups_count, m.backupCount)
                setTextColor(colorSub)
                textSize = 13f
            }, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = px(2) })
        }
        val saveBtns = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            // ベースライン整列を切る。有効なままだと、文字のレイアウトが固まる前のベースラインで行が子を置き、
            // ラベルの長いボタンだけ下にずれて行とカードからはみ出すため（実機報告 2026-12-17）
            isBaselineAligned = false
        }
        val backupBtn = Button(context)
        backupBtn.text = context.getString(R.string.libpanel_backup_now)
        styleSmallButton(backupBtn)
        fitButtonLabel(backupBtn)
        backupBtn.isEnabled = m.saveExists
        backupBtn.alpha = if (m.saveExists) 1f else 0.5f
        backupBtn.setOnClickListener { links.onSaveBackup(entry) }
        saveBtns.addView(backupBtn, LinearLayout.LayoutParams(0, px(48), 1f))
        val restoreBtn = Button(context)
        restoreBtn.text = context.getString(R.string.pgm_saveBackup_title)
        styleSmallButton(restoreBtn)
        fitButtonLabel(restoreBtn)
        restoreBtn.isEnabled = m.backupCount > 0
        restoreBtn.alpha = if (m.backupCount > 0) 1f else 0.5f
        restoreBtn.setOnClickListener { links.onSaveRestore(entry) }
        saveBtns.addView(restoreBtn, LinearLayout.LayoutParams(0, px(48), 1f).apply { marginStart = px(8) })
        saveCard.addView(saveBtns, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = px(8) })
        col.addView(saveCard, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
            topMargin = px(4); bottomMargin = px(4)
        })
        // ステートのスロット（ゲーム中のスロット一覧と同じ並び・同じ言葉）
        col.addView(TextView(context).apply {
            text = context.getString(R.string.menu_slot_title)
            setTextColor(colorSub)
            textSize = 13f
            setPadding(px(6), px(6), px(6), px(4))
        })
        for (s in m.slots) {
            val row = LinearLayout(context).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                setPadding(px(10), px(8), px(10), px(8))
                background = stateBg(colorRow, colorRowPressed, 16)
            }
            if (s.thumbFile != null) {
                val bmp = thumbFor(s.thumbFile)
                if (bmp != null) {
                    row.addView(ImageView(context).apply {
                        setImageBitmap(bmp)
                        scaleType = ImageView.ScaleType.FIT_CENTER
                        setBackgroundColor(colorBtn)
                    }, LinearLayout.LayoutParams(px(84), px(63)))
                }
            }
            val texts = LinearLayout(context).apply {
                orientation = LinearLayout.VERTICAL
                setPadding(px(10), 0, 0, 0)
            }
            val label = StringBuilder(context.getString(R.string.slot_label, s.slot))
            if (s.exists) {
                s.name?.let { label.append("　").append(it) }
                label.append("　").append(fmt.format(Date(s.modified)))
            } else {
                label.append("　").append(context.getString(R.string.slot_empty))
            }
            if (s.locked) label.append(context.getString(R.string.slot_locked_suffix))
            texts.addView(TextView(context).apply {
                text = label.toString()
                setTextColor(Color.WHITE)
                textSize = 14f
                maxLines = 2
                ellipsize = android.text.TextUtils.TruncateAt.END
            })
            row.addView(texts, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
            if (s.exists) {
                if (s.hasHistory) {
                    val histBtn = Button(context)
                    histBtn.text = context.getString(R.string.slot_history)
                    styleSmallButton(histBtn)
                    histBtn.setOnClickListener { links.onStateHistory(entry, s.slot) }
                    row.addView(histBtn, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, px(44)))
                }
                val lockBtn = Button(context)
                lockBtn.text = context.getString(if (s.locked) R.string.slot_unlock else R.string.slot_lock)
                styleSmallButton(lockBtn)
                lockBtn.setOnClickListener { links.onStateLock(entry, s.slot, !s.locked) }
                row.addView(lockBtn, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, px(44)).apply { marginStart = px(8) })
            }
            col.addView(row, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                topMargin = px(4); bottomMargin = px(4)
            })
        }
        scroll.addView(col)
        return scroll
    }

    // ---------- メモページ ----------

    // メモの下書きは外側の保持（state）に、ゲームごとに置く（作り直されても消えないように）
    /** いまメモ入力を出しているゲーム（下書きの帰属を決める。選択が変わった後でも前のゲームのものと分かるように） */
    private var memoShownFor: String?
        get() = state.memoShownFor
        set(v) { state.memoShownFor = v }

    private fun memoView(): View {
        val entry = links.selectedEntry() ?: return messageView(R.string.libpanel_no_selection)
        memoShownFor = entry.name
        val scroll = ScrollView(context)
        val col = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(px(4), px(2), px(4), px(4))
        }
        col.addView(TextView(context).apply {
            text = links.title(entry)
            setTextColor(Color.WHITE)
            textSize = 16f
            typeface = android.graphics.Typeface.DEFAULT_BOLD
            maxLines = 1
            ellipsize = android.text.TextUtils.TruncateAt.END
            setPadding(px(6), px(4), px(6), px(6))
        })
        val saved = links.memoText(entry)
        val draft = state.memoDrafts[entry.name]
        val fromDraft = draft != null
        val initial = if (fromDraft) draft!!.text else saved
        val input = android.widget.EditText(context).apply {
            tag = "libpanel_memo_edit"
            setText(initial)
            // 下書きからの作り直しでは、控えておいたカーソル位置（選択範囲）へ戻す。
            // 控えが無い（保存済みのメモを初めて開いた）ときは従来どおり末尾
            val selStart = if (fromDraft) draft!!.selStart else -1
            if (selStart >= 0) {
                val len = text.length
                val s = selStart.coerceIn(0, len)
                setSelection(s, draft!!.selEnd.coerceIn(s, len))
            } else {
                setSelection(text.length)
            }
            inputType = android.text.InputType.TYPE_CLASS_TEXT or android.text.InputType.TYPE_TEXT_FLAG_MULTI_LINE
            gravity = Gravity.TOP
            minLines = 6
            textSize = 15f
            setTextColor(colorText)
            setHintTextColor(colorSub)
            background = stateBg(colorRow, colorRowPressed, 16)
            setPadding(px(12), px(10), px(12), px(10))
        }
        col.addView(input, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
            topMargin = px(4); bottomMargin = px(4)
        })
        val saveBtn = Button(context)
        saveBtn.text = context.getString(android.R.string.ok)
        styleSmallButton(saveBtn)
        saveBtn.setOnClickListener {
            // 下書きの消去は、今開いているゲームの分だけ（下書きはゲームごとに
            // 持っているので、別のゲームの下書きは触らない）
            state.memoDrafts.remove(entry.name)
            links.onMemoSave(entry, input.text.toString())
            // 保存の窓口は両画面とも、その場でパネルを作り直す。その作り直しの
            // 冒頭（showPage）が、まだ破棄されていない保存前の入力欄を下書きと
            // して控え直すため、先の消去だけでは消したはずの下書きが同じ内容で
            // 残ってしまう（下書きは保存済みメモより優先されるので、その後に
            // 別の経路でメモが変わってもパネルに反映されず、古い本文で上書き
            // し得る）。窓口から戻った後にもう一度消し、「保存したら下書きは
            // 無い」状態を実際に成立させる（チート追加が、窓口から戻った後に
            // 入力を消して作り直すのと同じ作法）。作り直されたページの本文は
            // 保存した本文と同じなので、見た目は変わらない
            state.memoDrafts.remove(entry.name)
        }
        col.addView(saveBtn, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, px(48)).apply { topMargin = px(4) })
        scroll.addView(col)
        return scroll
    }

    /** 表示中のメモ入力があれば、その内容を下書きとして控える
     *  （ページ切替のときと、パネルが閉じられるときに呼ばれる） */
    fun snapshotMemoDraft() {
        val holder = pageHolder ?: return
        val edit = findMemoEdit(holder) ?: return
        val owner = memoShownFor ?: return
        val text = edit.text.toString()
        // 本文が帰属ゲームの保存済みメモと一致する間は、下書きとして控えない
        // （1 文字も編集していない控えには守るべき未保存の入力が無い。それでも
        // 下書きが残ると、下書きを優先する memoView が、その後に別の経路で
        // 変わったメモを覆い隠し続け、OK を押すと古い本文で上書きし得る）。
        // 既存の下書きがあれば消す（本文が保存済みと一致する以上、その下書き
        // にも守るべき内容は無い）。保存済みメモの取得口（links.memoText）は
        // 両画面とも名前しか見ないので、選択中のゲームが帰属と違うときは
        // 名前だけの項目で引く（SyncRename が名前だけの項目を作るのと同じ形）
        val savedEntry = links.selectedEntry()?.takeIf { it.name == owner }
            ?: RomStore.RomEntry(owner, null, null)
        if (text == links.memoText(savedEntry)) {
            state.memoDrafts.remove(owner)
            return
        }
        // 帰属するゲームの分として、そのゲームの枠へだけ控える（ゲームごとに持つので、
        // 別のゲームの入力欄の内容で前のゲームの下書きが上書きされることはない）。
        // カーソル位置（選択範囲）も一緒に控える（作り直しで末尾へ戻らないように）。
        // 変換途中の状態そのものは入力接続に結びつくため控えられないが、変換途中の
        // 文字は text に含まれているので、文字としては残る
        state.memoDrafts[owner] = LibraryPanelState.MemoDraft(
            text, edit.selectionStart, edit.selectionEnd)
    }

    private fun findMemoEdit(v: View): android.widget.EditText? {
        if (v is android.widget.EditText && v.tag == "libpanel_memo_edit") return v
        if (v is ViewGroup) for (i in 0 until v.childCount) findMemoEdit(v.getChildAt(i))?.let { return it }
        return null
    }

    // ---------- 検索ページ ----------

    private fun searchView(): View {
        val col = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(px(4), px(2), px(4), px(4))
        }
        // いまの検索文字列（上のライブラリと共用の状態をそのまま見せる）
        val q = links.searchQuery()
        col.addView(TextView(context).apply {
            text = if (q.isEmpty()) context.getString(R.string.search_hint) else q
            setTextColor(if (q.isEmpty()) colorSub else Color.WHITE)
            textSize = 20f
            maxLines = 1
            ellipsize = android.text.TextUtils.TruncateAt.END
            background = stateBg(colorRow, colorRowPressed, 16)
            setPadding(px(12), px(10), px(12), px(10))
        }, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
            topMargin = px(4); bottomMargin = px(4)
        })
        // 絞り込み（上のライブラリのタブと同じ並び・同じ鍵）
        val filters = links.searchFilters()
        if (filters.isNotEmpty()) {
            val row = LinearLayout(context).apply { orientation = LinearLayout.HORIZONTAL }
            for (f in filters) {
                val b = Button(context)
                b.text = f.label
                styleTab(b, f.selected)
                b.setOnClickListener { links.onSearchFilter(f.id) }
                row.addView(b, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, px(48)).apply {
                    if (row.childCount > 0) marginStart = px(8)
                })
            }
            val fscroll = HorizontalScrollView(context).apply {
                isHorizontalScrollBarEnabled = false
            }
            fscroll.addView(row)
            col.addView(fscroll, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                topMargin = px(2); bottomMargin = px(6)
            })
        }
        // キーボード（下の画面で指で押せる大きさ：1 キー 56dp 以上）
        fun keyRow(keys: List<String>): LinearLayout {
            val row = LinearLayout(context).apply { orientation = LinearLayout.HORIZONTAL }
            for (k in keys) {
                val b = Button(context)
                b.text = k
                styleSmallButton(b)
                b.textSize = 18f
                b.setOnClickListener { links.onSearchQuery(links.searchQuery() + k) }
                row.addView(b, LinearLayout.LayoutParams(0, px(56), 1f).apply {
                    if (row.childCount > 0) marginStart = px(6)
                })
            }
            return row
        }
        val rows = listOf(
            listOf("1", "2", "3", "4", "5", "6", "7", "8", "9", "0"),
            listOf("q", "w", "e", "r", "t", "y", "u", "i", "o", "p"),
            listOf("a", "s", "d", "f", "g", "h", "j", "k", "l"),
            listOf("z", "x", "c", "v", "b", "n", "m"),
        )
        for (r in rows) {
            col.addView(keyRow(r), LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                topMargin = px(3); bottomMargin = px(3)
            })
        }
        val bottom = LinearLayout(context).apply { orientation = LinearLayout.HORIZONTAL }
        val clearBtn = Button(context)
        clearBtn.text = context.getString(R.string.libpanel_search_clear)
        styleSmallButton(clearBtn)
        clearBtn.setOnClickListener { links.onSearchQuery("") }
        bottom.addView(clearBtn, LinearLayout.LayoutParams(0, px(56), 2f))
        val spaceBtn = Button(context)
        spaceBtn.text = " "
        styleSmallButton(spaceBtn)
        spaceBtn.setOnClickListener { links.onSearchQuery(links.searchQuery() + " ") }
        bottom.addView(spaceBtn, LinearLayout.LayoutParams(0, px(56), 4f).apply { marginStart = px(6) })
        val bsBtn = Button(context)
        bsBtn.text = "⌫"
        styleSmallButton(bsBtn)
        bsBtn.textSize = 18f
        bsBtn.setOnClickListener {
            val cur = links.searchQuery()
            if (cur.isNotEmpty()) links.onSearchQuery(cur.substring(0, cur.offsetByCodePoints(cur.length, -1)))
        }
        bottom.addView(bsBtn, LinearLayout.LayoutParams(0, px(56), 2f).apply { marginStart = px(6) })
        col.addView(bottom, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
            topMargin = px(3); bottomMargin = px(3)
        })
        val outer = ScrollView(context)
        outer.addView(col)
        return outer
    }

    private fun messageView(res: Int): View = TextView(context).apply {
        text = context.getString(res)
        setTextColor(colorText)
        textSize = 15f
        gravity = Gravity.CENTER
        setPadding(px(20), px(20), px(20), px(20))
    }

    /** タッチロックの付け外し（ゲーム中のパネルと同じ見せ方：ロック中はボタンが赤く、タブは薄く、ページに覆い） */
    private fun applyLock(on: Boolean) {
        locked = on
        if (on) {
            // メモ入力欄のフォーカスも外す。覆いはタッチしか塞がず、フォーカスが
            // 残ると IME からの文字の届け（入力接続）が生き続けて、ロック中でも
            // 下書きが変わってしまう。フォーカスを外せば入力接続は終わる。
            // キー経路そのものは Presentation の dispatchKeyEvent が塞ぐ
            pageHolder?.let { findMemoEdit(it)?.clearFocus() }
        }
        val lb = lockBtn
        if (lb != null) {
            if (on) {
                lb.background = stateBg(0xFFB3261E.toInt(), 0xFFB3261E.toInt(), 16)
                lb.setTextColor(Color.WHITE)
                lb.text = context.getString(R.string.panel_locked)
            } else {
                styleTab(lb, false)
                lb.text = context.getString(R.string.panel_lock_btn)
            }
        }
        for (b in tabBtns) {
            b.alpha = if (on) 0.45f else 1f
            b.isEnabled = !on
        }
        lockOverlay?.visibility = if (on) View.VISIBLE else View.GONE
    }

    /** ページの題（ゲームの表示名。セーブ管理・メモと同じ形） */
    private fun titleView(entry: RomStore.RomEntry): View = TextView(context).apply {
        text = links.title(entry)
        setTextColor(Color.WHITE)
        textSize = 16f
        typeface = android.graphics.Typeface.DEFAULT_BOLD
        maxLines = 1
        ellipsize = android.text.TextUtils.TruncateAt.END
        setPadding(px(6), px(4), px(6), px(6))
    }

    /** 節の見出し */
    private fun sectionView(res: Int): View = TextView(context).apply {
        text = context.getString(res)
        setTextColor(colorSub)
        textSize = 13f
        setPadding(px(6), px(6), px(6), px(4))
    }

    /** ページの土台（スクロール＋縦の並び） */
    private fun pageScroll(build: (LinearLayout) -> Unit): View {
        val scroll = ScrollView(context)
        val col = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(px(4), px(2), px(4), px(4))
        }
        build(col)
        scroll.addView(col)
        return scroll
    }

    /** 大きなボタン 1 つ（ページ内の主ボタン。選んでいる状態はブランド色） */
    private fun bigButton(text: String, selected: Boolean, onClick: () -> Unit): Button {
        val b = Button(context)
        b.text = text
        if (selected) {
            b.background = stateBg(colorBrand, colorBrandPressed, 16)
            b.setTextColor(Color.WHITE)
        } else {
            styleSmallButton(b)
        }
        b.textSize = 15f
        b.setOnClickListener { onClick() }
        return b
    }

    private fun addFull(col: LinearLayout, v: View, h: Int = 48) {
        col.addView(v, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, px(h)).apply {
            topMargin = px(4); bottomMargin = px(4)
        })
    }

    /**
     * 大きなキーボード（検索ページと共用。いまの文字列を受け取り、変わった文字列を返す）。
     * 下の画面で指で押せる大きさ（1 キー 56dp・文字 18sp）
     */
    private fun keyboardView(current: () -> String, apply: (String) -> Unit, extraKeys: List<String> = emptyList()): View {
        val col = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL }
        fun keyRow(keys: List<String>): LinearLayout {
            val row = LinearLayout(context).apply { orientation = LinearLayout.HORIZONTAL }
            for (k in keys) {
                val b = Button(context)
                b.text = k
                styleSmallButton(b)
                b.textSize = 18f
                b.setOnClickListener { apply(current() + k) }
                row.addView(b, LinearLayout.LayoutParams(0, px(56), 1f).apply {
                    if (row.childCount > 0) marginStart = px(6)
                })
            }
            return row
        }
        val rows = listOf(
            listOf("1", "2", "3", "4", "5", "6", "7", "8", "9", "0"),
            listOf("q", "w", "e", "r", "t", "y", "u", "i", "o", "p"),
            listOf("a", "s", "d", "f", "g", "h", "j", "k", "l"),
            listOf("z", "x", "c", "v", "b", "n", "m"),
        )
        for (r in rows) {
            col.addView(keyRow(r), LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                topMargin = px(3); bottomMargin = px(3)
            })
        }
        if (extraKeys.isNotEmpty()) {
            col.addView(keyRow(extraKeys), LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                topMargin = px(3); bottomMargin = px(3)
            })
        }
        val bottom = LinearLayout(context).apply { orientation = LinearLayout.HORIZONTAL }
        val clearBtn = Button(context)
        clearBtn.text = context.getString(R.string.libpanel_search_clear)
        styleSmallButton(clearBtn)
        clearBtn.setOnClickListener { apply("") }
        bottom.addView(clearBtn, LinearLayout.LayoutParams(0, px(56), 2f))
        val spaceBtn = Button(context)
        spaceBtn.text = " "
        styleSmallButton(spaceBtn)
        spaceBtn.setOnClickListener { apply(current() + " ") }
        bottom.addView(spaceBtn, LinearLayout.LayoutParams(0, px(56), 4f).apply { marginStart = px(6) })
        val bsBtn = Button(context)
        bsBtn.text = "⌫"
        styleSmallButton(bsBtn)
        bsBtn.textSize = 18f
        bsBtn.setOnClickListener {
            val cur = current()
            if (cur.isNotEmpty()) apply(cur.dropLast(1))
        }
        bottom.addView(bsBtn, LinearLayout.LayoutParams(0, px(56), 2f).apply { marginStart = px(6) })
        col.addView(bottom, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
            topMargin = px(3); bottomMargin = px(3)
        })
        return col
    }

    /** 入力中の文字列を見せる面（検索ページと同じ形） */
    // ---------- チートページ ----------

    /** チート追加の入力先（0 = 名前、1 = コード）と入力中の文字（選択が変わったら作り直す。
     *  外側の保持（state）に置く） */
    private var cheatShownFor: String?
        get() = state.cheatShownFor
        set(v) { state.cheatShownFor = v }
    private var cheatField: Int
        get() = state.cheatField
        set(v) { state.cheatField = v }
    private var cheatNameDraft: String
        get() = state.cheatNameDraft
        set(v) { state.cheatNameDraft = v }
    private var cheatCodesDraft: String
        get() = state.cheatCodesDraft
        set(v) { state.cheatCodesDraft = v }

    private fun cheatsView(): View {
        val entry = links.selectedEntry() ?: return messageView(R.string.libpanel_no_selection)
        if (cheatShownFor != entry.name) {
            cheatShownFor = entry.name
            cheatNameDraft = ""
            cheatCodesDraft = ""
            cheatField = 1
        }
        val list = links.cheats(entry)
        val master = links.cheatsMaster(entry)
        return pageScroll { col ->
            col.addView(titleView(entry))
            addFull(col, bigButton(context.getString(R.string.cheat_master), master) {
                links.onCheatMaster(entry, !master)
            }, 52)
            for (c in list) {
                val row = LinearLayout(context).apply {
                    orientation = LinearLayout.HORIZONTAL
                    gravity = Gravity.CENTER_VERTICAL
                    setPadding(px(10), px(8), px(10), px(8))
                    background = stateBg(colorRow, colorRowPressed, 16)
                }
                val texts = LinearLayout(context).apply {
                    orientation = LinearLayout.VERTICAL
                    setPadding(px(2), 0, 0, 0)
                }
                texts.addView(TextView(context).apply {
                    text = c.name.ifEmpty { c.codes.lineSequence().firstOrNull().orEmpty() }
                    setTextColor(if (c.enabled) Color.WHITE else colorSub)
                    textSize = 15f
                    maxLines = 1
                    ellipsize = android.text.TextUtils.TruncateAt.END
                })
                texts.addView(TextView(context).apply {
                    text = c.codes.replace('\n', ' ')
                    setTextColor(colorSub)
                    textSize = 12f
                    maxLines = 1
                    ellipsize = android.text.TextUtils.TruncateAt.END
                })
                row.addView(texts, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
                val toggle = Button(context)
                toggle.text = if (c.enabled) "✓" else ""
                if (c.enabled) {
                    toggle.background = stateBg(colorBrand, colorBrandPressed, 16)
                    toggle.setTextColor(Color.WHITE)
                } else {
                    styleSmallButton(toggle)
                }
                toggle.setOnClickListener { links.onCheatToggle(entry, c.name, c.codes, !c.enabled) }
                row.addView(toggle, LinearLayout.LayoutParams(px(64), px(44)))
                col.addView(row, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                    topMargin = px(4); bottomMargin = px(4)
                })
            }
            // 追加（名前とコードを大きなキーボードで入れる。検証と保存は画面側が既存の流儀で）
            col.addView(sectionView(R.string.cheat_add))
            addFull(col, bigButton(context.getString(R.string.libpanel_cheat_name) + "：" + cheatNameDraft, cheatField == 0) { cheatField = 0; rebuild() }, 48)
            addFull(col, bigButton(context.getString(R.string.libpanel_cheat_codes) + "：" + cheatCodesDraft.replace('\n', ' '), cheatField == 1) { cheatField = 1; rebuild() }, 48)
            col.addView(keyboardView(
                current = { if (cheatField == 0) cheatNameDraft else cheatCodesDraft },
                apply = { v ->
                    if (cheatField == 0) cheatNameDraft = v else cheatCodesDraft = v
                    rebuild()
                },
                extraKeys = if (cheatField == 1) listOf("-", "⏎") else emptyList(),
            ), LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                topMargin = px(4); bottomMargin = px(4)
            })
            // ⏎ は改行として入れる（キーボード部品は文字を足すだけなので、ここで置き換える）
            addFull(col, bigButton(context.getString(R.string.cheat_add), false) {
                // 追加できたときだけ入力を消し、作り直して欄を空にする。失敗した
                // とき（空・検証エラー・重複）は入力を残す。成否によらず消して
                // しまうと、成功時は画面側の作り直しが先に走って欄に文字が
                // 残って見えるのに実の下書きは空（もう一度押すと「コードが空」）、
                // 失敗時は表示が残って見えるのに入力が実質失われる、と表示と
                // 実態が食い違っていた
                if (links.onCheatAdd(entry, cheatNameDraft, cheatCodesDraft.replace("⏎", "\n"))) {
                    cheatNameDraft = ""
                    cheatCodesDraft = ""
                    rebuild()
                }
            }, 52)
        }
    }

    // ---------- クイック設定ページ ----------

    /** 一覧項目の選択肢を開いている鍵（quickShownFor と同じく保持側に置く。
     * 中身のインスタンス変数のままでは、表示先の作り直しのたびに閉じていた） */
    private var expandedSettingKey: String?
        get() = state.quickExpandedKey
        set(v) { state.quickExpandedKey = v }

    /** クイック設定を出しているゲーム（チートページの cheatShownFor と同じ扱い） */
    private var quickShownFor: String?
        get() = state.quickShownFor
        set(v) { state.quickShownFor = v }

    private fun quickSettingsView(): View {
        val entry = links.selectedEntry() ?: return messageView(R.string.libpanel_no_selection)
        // 対象のゲームが変わったら、開いていた選択肢は戻す（前のゲームの項目が
        // 開いたまま新しいゲームに出てしまうため）
        if (quickShownFor != entry.name) {
            quickShownFor = entry.name
            expandedSettingKey = null
        }
        val items = links.quickSettings(entry)
        return pageScroll { col ->
            col.addView(titleView(entry))
            for (item in items) {
                if (item.isSwitch) {
                    addFull(col, bigButton(item.title, item.boolValue) {
                        links.onQuickSettingBool(entry, item.key, !item.boolValue)
                    }, 52)
                } else {
                    addFull(col, bigButton(item.title + "：" + item.listLabel, expandedSettingKey == item.key) {
                        expandedSettingKey = if (expandedSettingKey == item.key) null else item.key
                        rebuild()
                    }, 52)
                    if (expandedSettingKey == item.key) {
                        for ((ei, ev) in item.entryValues.withIndex()) {
                            val label = item.entries.getOrNull(ei) ?: ev
                            addFull(col, bigButton("　" + label, ev == item.listValue) {
                                expandedSettingKey = null
                                links.onQuickSettingList(entry, item.key, ev)
                            }, 48)
                        }
                    }
                }
            }
        }
    }

    // ---------- プラグインとパッチページ ----------

    private fun pluginsView(): View {
        val entry = links.selectedEntry() ?: return messageView(R.string.libpanel_no_selection)
        val plugins = links.plugins(entry)
        val patches = links.patches(entry)
        return pageScroll { col ->
            col.addView(titleView(entry))
            // プラグイン・パッチとも、ファイルがあるときだけ節ごと出す
            if (plugins.isNotEmpty()) {
                col.addView(sectionView(R.string.pgm_saveEditor_title))
            }
            for (pl in plugins) {
                val row = LinearLayout(context).apply {
                    orientation = LinearLayout.HORIZONTAL
                    gravity = Gravity.CENTER_VERTICAL
                    setPadding(px(10), px(8), px(10), px(8))
                    background = stateBg(colorRow, colorRowPressed, 16)
                }
                row.addView(TextView(context).apply {
                    text = pl.line
                    setTextColor(Color.WHITE)
                    textSize = 14f
                    maxLines = 2
                    ellipsize = android.text.TextUtils.TruncateAt.END
                }, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
                val btn = Button(context)
                btn.text = context.getString(R.string.saveedit_delete)
                styleSmallButton(btn)
                btn.setOnClickListener { links.onPluginDelete(entry, pl.fileName) }
                row.addView(btn, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, px(44)))
                col.addView(row, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                    topMargin = px(4); bottomMargin = px(4)
                })
            }
            if (patches.isNotEmpty()) {
                col.addView(sectionView(R.string.patch_title))
            }
            for (patch in patches) {
                val row = LinearLayout(context).apply {
                    orientation = LinearLayout.HORIZONTAL
                    gravity = Gravity.CENTER_VERTICAL
                    setPadding(px(10), px(8), px(10), px(8))
                    background = stateBg(colorRow, colorRowPressed, 16)
                }
                row.addView(TextView(context).apply {
                    text = patch.displayName
                    setTextColor(Color.WHITE)
                    textSize = 14f
                    maxLines = 1
                    ellipsize = android.text.TextUtils.TruncateAt.END
                }, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
                val btn = Button(context)
                btn.text = context.getString(R.string.libpanel_remove)
                styleSmallButton(btn)
                btn.setOnClickListener { links.onPatchRemove(entry, patch.fileName) }
                row.addView(btn, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, px(44)))
                col.addView(row, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                    topMargin = px(4); bottomMargin = px(4)
                })
            }
        }
    }

    // ---------- 接続テストページ ----------

    private fun netTestView(): View {
        val st = links.netTestState()
        return pageScroll { col ->
            val card = LinearLayout(context).apply {
                orientation = LinearLayout.VERTICAL
                setPadding(px(12), px(10), px(12), px(10))
                background = stateBg(colorRow, colorRowPressed, 16)
            }
            card.addView(TextView(context).apply {
                text = context.getString(R.string.libpanel_net_relay)
                setTextColor(Color.WHITE)
                textSize = 15f
            })
            card.addView(TextView(context).apply {
                text = if (st.relayText.isEmpty()) context.getString(R.string.libpanel_net_unset) else st.relayText
                setTextColor(colorSub)
                textSize = 13f
            }, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = px(2) })
            card.addView(TextView(context).apply {
                text = context.getString(R.string.libpanel_net_method) + "：" + st.methodLabel
                setTextColor(colorSub)
                textSize = 13f
            }, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = px(2) })
            if (st.testing) {
                card.addView(TextView(context).apply {
                    text = context.getString(R.string.libpanel_net_testing)
                    setTextColor(colorText)
                    textSize = 13f
                }, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = px(8) })
            } else if (st.resultText != null) {
                card.addView(TextView(context).apply {
                    text = st.resultText
                    setTextColor(if (st.resultOk) colorAccent else colorFail)
                    textSize = 13f
                }, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = px(8) })
            }
            val btn = Button(context)
            btn.text = context.getString(R.string.libpanel_net_test)
            styleSmallButton(btn)
            btn.isEnabled = !st.testing && st.relayText.isNotEmpty()
            btn.alpha = if (btn.isEnabled) 1f else 0.5f
            btn.setOnClickListener { links.onNetTest() }
            card.addView(btn, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, px(48)).apply { topMargin = px(8) })
            col.addView(card, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                topMargin = px(4); bottomMargin = px(4)
            })
        }
    }

    companion object {
        /** メモページ（このパネルで唯一、文字入力のためにキー受け取りが要るページ） */
        const val PAGE_MEMO = 4
        /** ページ番号の範囲（0〜15。番号は従来のまま使われ、タブに出ない番号もある。
         *  記録のページ番号の意味を変えないための上限。検索ページは含まない） */
        const val PAGE_COUNT = 16
        /** 検索ページ（タブには出さない。検索が開いている間だけ差し込み、閉じたら前のページへ戻す） */
        const val PAGE_SEARCH = 16
        /** 同期の進み具合ページ（タブには出さない。同期が走っている間だけ差し込み、終わったら前のページへ戻す） */
        const val PAGE_SYNC_PROGRESS = 17
    }
}
