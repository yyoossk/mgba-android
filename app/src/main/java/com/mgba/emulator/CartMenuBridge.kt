package com.mgba.emulator

/**
 * Data and callback types for the Godot 3D cartridge menu.
 * New file for the cart3d-menu handoff package; nothing existing is modified.
 * See 説明.md sections 2 and 3.
 */

/** One game handed from the app to the menu. */
data class CartMenuGame(
    /** Game name shown under the shelf and on the fallback label plate. */
    val name: String,
    /** "GB", "GBC" or "GBA". */
    val platform: String,
    /** Cartridge color id. See 説明.md section 5 for the full list. */
    val colorId: String,
    /**
     * Absolute path of the label image file on the device, or null.
     * Applied at runtime: the image is pasted onto the cartridge's
     * separate label plate (see 説明.md section 4). When null, empty
     * or unreadable, the plate shows the game name in white on navy.
     */
    val labelPath: String? = null,
    /**
     * ラベルのファイルの更新時刻（labelPath が無いときは 0）。
     * パスが同じでも中身が差し替わったことを棚へ伝えるための版数。
     * パスだけでは、同じ場所へ新しい画像を保存し直したときに
     * 「変わっていない」と見なされて、再起動するまで反映されなかった
     */
    val labelVer: Long = 0,
    /** アプリの中でのゲームの名前（ROM のファイル名）。選ばれたゲームをアプリが見分けるのに使う */
    val id: String = name,
    /** お気に入りかどうか。棚のお気に入りタブの表示判定に使う */
    val fav: Boolean = false,
    /** カートリッジの色そのもの (ARGB)。専用メッシュの無い色を Godot 側が標準の殻に色掛けして出すのに使う */
    val colorArgb: Int = 0,
    /**
     * 入っているコレクションの絞り込み id（"col:<コレクション id>" の形）の並び。
     * コレクションが 1 つ以上あるとき、棚のタブはコレクション名だけになり、
     * 棚はこの所属で絞り込む（コレクションモード。標準モードでは使われない）
     */
    val cols: List<String> = emptyList(),
    /**
     * ゲームの実体を特定する場所（アプリ内の ROM はファイルの絶対パス、
     * フォルダの ROM は uri。RomStore.locatorOf で作る）。
     * id（ROM のファイル名）は同名の別実体と重なり得るため、棚から
     * 個別メニューへ渡すときに、対象の引き直しはこちらで行う。
     * 棚の表示（Godot 側）には渡さない。古い一覧ファイルには無いので、
     * 無いときは空（その場合の引き直しは従来どおり名前で行う）
     */
    val loc: String = "",
)

/** Events returned from the menu to the app. */
interface CartMenuListener {
    /** The centered cartridge was tapped (or A pressed): play this game. */
    fun onCartChosen(game: CartMenuGame)

    /** The centered cartridge was long-pressed (or X pressed): open the game menu. */
    fun onCartLongPressed(game: CartMenuGame)

    /** The filter tab changed. filterId: "all", "GB", "GBC" or "GBA". */
    fun onFilterChanged(filterId: String)

    /** The gear button was tapped: open the app settings. */
    fun onSettingsRequested()

    /** The search button in the top band was tapped: open the search input. */
    fun onCartSearchRequested()

    /**
     * The centered cartridge changed (swiping, filter change, list rebuild).
     * game is null when the shelf has no centered cartridge (empty list/filter).
     * The second-screen library panel follows this game, like the box menu's
     * centered game.
     */
    fun onCartFocused(game: CartMenuGame?)
}
