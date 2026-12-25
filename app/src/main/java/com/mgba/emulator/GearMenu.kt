package com.mgba.emulator

import android.content.Context

/**
 * 一覧系メニュー（シンプル／ボックスアート／カートリッジ）の歯車メニューの項目を、
 * 1 か所だけで組み立てる。
 *
 * 以前はボックス側（MainActivity.showBoxMenuGear）とカートリッジ側
 * （CartMenuActivity.onSettingsRequested）が、それぞれ手書きの複製を持っていて、
 * 項目の追加が片方にしか入らない漏れが繰り返し起きた（v1.0.9 で追加した
 * プレイ履歴・重複したゲーム・隠したゲームが歯車側に無かった件、カートリッジ側の
 * 漏れの再発 2026-12-14）。今後は共通項目はここだけを直せば全メニューに効く。
 *
 * メニューごとの違いは引数で渡す：
 *   specific … そのメニュー専門の項目 1 つ（ボックス＝ボックスアートをまとめて
 *              取ってくる (10)、カートリッジ＝ラベルをまとめて取ってくる (18)）
 *   includeCollection … 「コレクションで絞り込む」(19) を出すか。出す側は、
 *              選んだ絞り込みがそのメニューの一覧に効くことが前提（棚へ渡す一覧も
 *              MainActivity.openCart3d で絞るので、カートリッジ側でも出す）
 *
 * 戻り値は (表示名, 番号) の並び。番号の意味は MainActivity.cart3dSettingsItem と共通。
 * 「お気に入りだけ表示」(2) の行を灰色にする必要がある場合は、呼び出し側が
 * この並びから番号 2 の位置を探して使う（位置を決め打ちしない）。
 */
object GearMenu {
    fun build(
        context: Context,
        onlyFavorites: Boolean,
        collectionActive: Boolean,
        includeCollection: Boolean,
        specific: Pair<String, Int>,
    ): List<Pair<String, Int>> {
        val items = ArrayList<Pair<String, Int>>()
        items += context.getString(R.string.settings_title) to 0 // 設定（一番上。2026-12-25 の指示）
        items += context.getString(R.string.pg_libraryStyle_title) to 7 // メニューの見た目（どのメニューでも同じ 1 項目）
        items += context.getString(R.string.menu_reorder) to 8 // 並び変え
        items += context.getString(R.string.menu_sort) to 1 // 並び順
        items += (if (onlyFavorites) "✓ " else "") + context.getString(R.string.menu_only_fav) to 2
        if (includeCollection) {
            items += (if (collectionActive) "✓ " else "") + context.getString(R.string.menu_collection_filter) to 19
        }
        items += context.getString(R.string.menu_history) to 20 // プレイ履歴
        items += context.getString(R.string.menu_dupes) to 21 // 重複したゲームを探す
        items += context.getString(R.string.menu_hidden) to 22 // 隠したゲーム
        items += context.getString(R.string.media_manage_title) to 24 // 画面写真と録画の管理
        items += context.getString(R.string.menu_missing_games) to 25 // 見つからないゲームの整理
        items += specific
        items += context.getString(R.string.menu_multiboot) to 11
        items += context.getString(R.string.menu_backup_export) to 12
        items += context.getString(R.string.menu_backup_import) to 13
        items += context.getString(R.string.menu_boot_test) to 14
        items += context.getString(R.string.menu_save_sync) to 15
        items += context.getString(R.string.menu_shell) to 26 // スキン（設定のスキン項目を全て出す。処理は各画面側）
        items += context.getString(R.string.pg_updateCheck_title) to 23 // 今すぐ新しい版を確かめる（設定の中の項目と同じ動き）
        items += context.getString(R.string.menu_log) to 16
        items += context.getString(R.string.menu_about) to 17
        items += context.getString(R.string.add_title) to 4 // ゲームを追加
        items += context.getString(R.string.exit_app) to 9 // 一番下は「mGBAを終了」（全メニュー共通）
        return items
    }
}
