package com.mgba.emulator

/**
 * 第 1 世代（GB ポケモン）RAM レイアウト表。純粋 Kotlin・Android 非依存。
 *
 * 出典は調査文書 ~/workspace/.mgba-poke/research/gen1-ram-layouts.md（以下「レイアウト文書」）。
 * 各エントリのコメントに出典節を記す。文書に無いアドレスは入れない（null = 出典なし）。
 * (構造) と明記された値は、文書が「構造計算」と明示した派生値であり、直接記載の値と区別する。
 */

/** ウォッチ値の表示形式 */
enum class Gen1WatchFormat {
    /** 個数などの 1 バイト値 */
    COUNT_U8,
    /** その他の 1 バイト値 */
    U8,
    /** 3 バイト packed BCD（所持金。レイアウト文書 §0） */
    MONEY_BCD3,
    /** 1 バイトのビットフィールド（バッヂ。レイアウト文書 §0） */
    BADGES_BITFIELD8
}

/** ウォッチプリセット 1 件（F1）。nameKey は UI 側の表示名キー。 */
data class Gen1WatchPreset(
    val nameKey: String,
    val address: Int,
    val sizeBytes: Int,
    val format: Gen1WatchFormat,
    /** true = 文書が (構造) と明示した派生アドレス */
    val structural: Boolean
)

/** 版ごとのレイアウト識別子 */
enum class Gen1LayoutId {
    JP_RGB, JP_YELLOW,
    EN_RB, EN_YELLOW,
    PAL_RB, PAL_YELLOW
}

/**
 * 版ごとの RAM レイアウト。アドレスは WRAM（GB アドレス空間）。
 * null の項目は「出典なし」で、その部分はビューア等で使ってはならない。
 */
data class Gen1Layout(
    val id: Gen1LayoutId,
    // かばん（レイアウト文書 §0：count, (id, qty)×n, 終端 0xFF。容量 20）
    val bagCountAddr: Int,
    val bagItemsAddr: Int,
    val bagCapacity: Int = 20,
    // 手持ち（レイアウト文書 §0：count, 種族リスト 7 バイト（6+終端 0xFF）, 44 バイト構造体×6）
    val partyCountAddr: Int,
    val partySpeciesAddr: Int,
    val partyStructsAddr: Int,
    val partyStructSize: Int = 44,
    val partyCapacity: Int = 6,
    /** 構造体内の わざ1 のオフセット（+0x08..+0x0B が わざ1-4。レイアウト文書 §0） */
    val movesOffset: Int = 0x08,
    // 現在のボックス（レイアウト文書 §0：count, 種族リスト 21 バイト（20+終端）, 33 バイト構造体×20）
    val boxCountAddr: Int?,
    val boxSpeciesAddr: Int?,
    /** ボックス構造体の開始。EN RB のみ (構造) で存在し、JP は出典なし（null） */
    val boxStructsAddr: Int?,
    val boxStructSize: Int = 33,
    val boxCapacity: Int = 20,
    /** ボックスデータ基点だけが文書化されている版用（EN Yellow の DA7F） */
    val boxBaseAddr: Int?,
    // その他
    val moneyAddr: Int?,
    val badgesAddr: Int?,
    val optionsAddr: Int?,
    val watchPresets: List<Gen1WatchPreset>
)

object PokeGen1Data {

    // ---------- EN Red/Blue（レイアウト文書 §1） ----------
    val EN_RB = Gen1Layout(
        id = Gen1LayoutId.EN_RB,
        bagCountAddr = 0xD31D, // §1 Data Crystal
        bagItemsAddr = 0xD31E, // §1 Data Crystal（item 3 id = D322、終端 D346）
        partyCountAddr = 0xD163, // §1 Data Crystal
        partySpeciesAddr = 0xD164, // §1 Data Crystal（D164-D169、終端 D16A）
        partyStructsAddr = 0xD16B, // §1 Data Crystal / yPokeStats
        boxCountAddr = 0xDA80, // §1 Bulbapedia セーブ構造 / pret
        boxSpeciesAddr = 0xDA81, // §1 (構造：base + 1)
        boxStructsAddr = 0xDA96, // §1 (構造：DA81 + 21)。直接記載した出典は無いと文書が明記
        boxBaseAddr = 0xDA80,
        moneyAddr = 0xD347, // §1 Data Crystal（D347-D349 BCD）
        badgesAddr = 0xD356, // §1 Data Crystal
        optionsAddr = 0xD355, // §1 Data Crystal
        watchPresets = listOf(
            Gen1WatchPreset("party_count", 0xD163, 1, Gen1WatchFormat.COUNT_U8, false),
            Gen1WatchPreset("bag_count", 0xD31D, 1, Gen1WatchFormat.COUNT_U8, false),
            Gen1WatchPreset("money", 0xD347, 3, Gen1WatchFormat.MONEY_BCD3, false),
            Gen1WatchPreset("badges", 0xD356, 1, Gen1WatchFormat.BADGES_BITFIELD8, false),
            Gen1WatchPreset("options", 0xD355, 1, Gen1WatchFormat.U8, false),
            Gen1WatchPreset("current_map", 0xD35E, 1, Gen1WatchFormat.U8, false)
        )
    )

    // ---------- EN Yellow（レイアウト文書 §2） ----------
    // 注意：文書 §2 は「Yellow EN の bag/money/badges は −1 規則＋単一アンカーからの
    // (構造) であり、Yellow 専用の完全な RAM マップではない」と明記する。
    val EN_YELLOW = Gen1Layout(
        id = Gen1LayoutId.EN_YELLOW,
        bagCountAddr = 0xD31C, // §2 (単一点からの構造計算：3 番目アイテム D321 = count + 5)
        bagItemsAddr = 0xD31D, // §2 (構造)
        partyCountAddr = 0xD162, // §2 (構造：構造体基点 D16A − 8)
        partySpeciesAddr = 0xD163, // §2 (構造)
        partyStructsAddr = 0xD16A, // §2 yPokeStats（44 バイトストライド）
        boxCountAddr = 0xDA7F, // 実測（2026-12-14 verify-gen1/RESULTS.md §2：空状態で DA7F = 0 を実測。
        // §2 は基点 DA7F のみ文書化で count/種族の分割は出典なしだったが、実測で確定）
        boxSpeciesAddr = 0xDA80, // 実測（同上：空状態で DA80 = FF 終端を実測。base + 1）
        boxStructsAddr = null, // §2 出典なし
        boxBaseAddr = 0xDA7F, // §2 Glitch City ItemDex/Y:099（現在のボックスデータ先頭）
        moneyAddr = 0xD346, // §2 (構造：−1 規則)
        badgesAddr = 0xD355, // §2 (構造：−1 規則)
        optionsAddr = 0xD354, // §2 Data Crystal Yellow（直接記載）
        watchPresets = listOf(
            Gen1WatchPreset("party_count", 0xD162, 1, Gen1WatchFormat.COUNT_U8, true),
            Gen1WatchPreset("bag_count", 0xD31C, 1, Gen1WatchFormat.COUNT_U8, true),
            Gen1WatchPreset("money", 0xD346, 3, Gen1WatchFormat.MONEY_BCD3, true),
            Gen1WatchPreset("badges", 0xD355, 1, Gen1WatchFormat.BADGES_BITFIELD8, true),
            Gen1WatchPreset("options", 0xD354, 1, Gen1WatchFormat.U8, false),
            Gen1WatchPreset("pikachu_happiness", 0xD46F, 1, Gen1WatchFormat.U8, false)
        )
    )

    // ---------- 欧州（PAL）Red/Blue（レイアウト文書 §3 + 2026-12-14 拡張） ----------
    // 全 PAL 言語で 1 つのレイアウト（言語別の分離は出典なし。§3）。
    // 【2026-12-14 拡張】所持金／バッヂ／オプションとボックス基点を追加した。根拠：
    //  - 仏・独・伊版の逆アセンブリ（einstein95/pokered-fr・pokered-de、
    //    alechieffi/pokered-it。roms.sha1 が No-Intro DAT と一致）の ram/wram.asm は
    //    「Party Data」「Main Data」先頭部のフィールド順・サイズが 3 言語とも完全一致：
    //    図鑑所持 flag_array(151)=19、図鑑目撃 19、かばん個数、かばん ds 41、
    //    所持金 ds 3、ライバル名 ds 11（NAME_LENGTH は仏版 constants で確認）、
    //    オプション、バッヂ flag_array(8)=1（NUM_BADGES=8 は仏版 ram_constants で確認、
    //    flag_array の定義は仏版 macros/ram.asm）。
    //  - 絶対アドレスは 2 つの独立アンカー（手持ち構造体 D170 = yPokeStats、
    //    かばん 3 番目 D327 = Glitch City）から上の並びで一意に決まり、EN では
    //    同じ計算が Data Crystal の記載値（D31D/D347/D355/D356）を完全再現する。
    //  - ボックス基点 DA85 は Safari Escape ガイド（Glitch City Wiki）の言語別
    //    後始末コードが、EN で文書化済みの基点 DA80 と同じ位置で示す値
    //    （仏・独・伊・西の 4 言語とも同一）。種族リストは (構造：base + 1)。
    //  - 西版は逆アセンブリが無いが、同ガイドの西版コードが仏・独・伊と同一の
    //    アドレス（D5B3/D322/D334/DA85/D732 系）を使うことが言語別表で直接読める。
    val PAL_RB = Gen1Layout(
        id = Gen1LayoutId.PAL_RB,
        bagCountAddr = 0xD322, // §3 (単一点からの構造計算：3 番目アイテム D327 − 5)
        bagItemsAddr = 0xD323, // §3 (構造)
        partyCountAddr = 0xD168, // §3 (構造：D170 − 8)
        partySpeciesAddr = 0xD169, // §3 (構造：count + 1)
        partyStructsAddr = 0xD170, // §3 yPokeStats ["F"]
        boxCountAddr = 0xDA85, // 2026-12-14 Safari ガイド言語別コード（EN DA80 と同位置）
        boxSpeciesAddr = 0xDA86, // (構造：base + 1)
        boxStructsAddr = null, // 出典なし
        boxBaseAddr = 0xDA85,
        moneyAddr = 0xD34C, // (構造：かばん個数 D322 + 1 + 41。逆アセンブリの並びと 2 アンカーで確定)
        badgesAddr = 0xD35B, // (構造：所持金 + 3 + ライバル名 11 + オプション 1)
        optionsAddr = 0xD35A, // (構造：バッヂ − 1)
        watchPresets = listOf(
            Gen1WatchPreset("party_count", 0xD168, 1, Gen1WatchFormat.COUNT_U8, true),
            Gen1WatchPreset("bag_count", 0xD322, 1, Gen1WatchFormat.COUNT_U8, true),
            Gen1WatchPreset("money", 0xD34C, 3, Gen1WatchFormat.MONEY_BCD3, true),
            Gen1WatchPreset("badges", 0xD35B, 1, Gen1WatchFormat.BADGES_BITFIELD8, true),
            Gen1WatchPreset("options", 0xD35A, 1, Gen1WatchFormat.U8, true),
            Gen1WatchPreset("box_count", 0xDA85, 1, Gen1WatchFormat.COUNT_U8, true)
        )
    )

    // ---------- 欧州（PAL）Yellow（レイアウト文書 §3 + 2026-12-14 拡張） ----------
    // 拡張の根拠は PAL_RB と同型：仏・独版ピカチュウの逆アセンブリ
    // （Narishma-gb/pokeyellow-fr、Brianum/pokeyellow-de。roms.sha1 が DAT と一致し、
    // 仏版 README は独版が「最終 WRAM レイアウトを提供した」と明記）の wram.asm が
    // 同一のフィールド順・サイズを示し、アンカーは手持ち構造体 D16F（yPokeStats）と
    // かばん 3 番目 D326（Glitch City）。ボックス基点 DA84 は Safari ガイドの
    // Yellow 用言語別コード（EN DA7F と同位置、仏・独・伊・西とも同一）。
    val PAL_YELLOW = Gen1Layout(
        id = Gen1LayoutId.PAL_YELLOW,
        bagCountAddr = 0xD321, // §3 (単一点からの構造計算：3 番目アイテム D326 − 5)
        bagItemsAddr = 0xD322, // §3 (構造)
        partyCountAddr = 0xD167, // §3 (構造)
        partySpeciesAddr = 0xD168, // §3 (構造：count + 1)
        partyStructsAddr = 0xD16F, // §3 yPokeStats ["F"]
        boxCountAddr = 0xDA84, // 2026-12-14 Safari ガイド言語別コード（EN DA7F と同位置）
        boxSpeciesAddr = 0xDA85, // (構造：base + 1)
        boxStructsAddr = null, // 出典なし
        boxBaseAddr = 0xDA84,
        moneyAddr = 0xD34B, // (構造：かばん個数 D321 + 1 + 41)
        badgesAddr = 0xD35A, // (構造：所持金 + 3 + 11 + 1)
        optionsAddr = 0xD359, // (構造：バッヂ − 1)
        watchPresets = listOf(
            Gen1WatchPreset("party_count", 0xD167, 1, Gen1WatchFormat.COUNT_U8, true),
            Gen1WatchPreset("bag_count", 0xD321, 1, Gen1WatchFormat.COUNT_U8, true),
            Gen1WatchPreset("money", 0xD34B, 3, Gen1WatchFormat.MONEY_BCD3, true),
            Gen1WatchPreset("badges", 0xD35A, 1, Gen1WatchFormat.BADGES_BITFIELD8, true),
            Gen1WatchPreset("options", 0xD359, 1, Gen1WatchFormat.U8, true),
            Gen1WatchPreset("box_count", 0xDA84, 1, Gen1WatchFormat.COUNT_U8, true)
        )
    )

    // ---------- JP 赤・緑・青（レイアウト文書 §4） ----------
    // JP↔INT のずれは一様ではない（文書 §4 注記）。ブロックごとにこの表を使うこと。
    val JP_RGB = Gen1Layout(
        id = Gen1LayoutId.JP_RGB,
        bagCountAddr = 0xD2A1, // §4 flag3（D2A1 から かばん情報）
        bagItemsAddr = 0xD2A2, // §4 flag3
        partyCountAddr = 0xD123, // §4 flag3 / Glitch City（５かい effect pointer）
        partySpeciesAddr = 0xD124, // §4 flag3（D124-D129、終端 D12A）
        partyStructsAddr = 0xD12B, // §4 yPokeStats JP / flag3（44 バイト。1 匹目わざ D133-D136）
        boxCountAddr = 0xD9B2, // §4 flag3
        boxSpeciesAddr = 0xD9B3, // §4 flag3（count=0 のとき D9B3 = FF 終端）
        boxStructsAddr = null, // §4 出典なし（EN から計算してはならないと文書が明記）
        boxBaseAddr = 0xD9B2,
        moneyAddr = 0xD2CB, // §4 flag3（D2CB-D2CD BCD）
        badgesAddr = 0xD2D5, // §4 flag3（単一出典と文書が明記）
        optionsAddr = 0xD2D4, // §4 flag3（下位 4 ビット = 文字表示速度）
        watchPresets = listOf(
            Gen1WatchPreset("party_count", 0xD123, 1, Gen1WatchFormat.COUNT_U8, false),
            Gen1WatchPreset("bag_count", 0xD2A1, 1, Gen1WatchFormat.COUNT_U8, false),
            Gen1WatchPreset("money", 0xD2CB, 3, Gen1WatchFormat.MONEY_BCD3, false),
            Gen1WatchPreset("badges", 0xD2D5, 1, Gen1WatchFormat.BADGES_BITFIELD8, false),
            Gen1WatchPreset("options", 0xD2D4, 1, Gen1WatchFormat.U8, false),
            Gen1WatchPreset("box_count", 0xD9B2, 1, Gen1WatchFormat.COUNT_U8, false)
        )
    )

    // ---------- JP ピカチュウ版（レイアウト文書 §5） ----------
    val JP_YELLOW = Gen1Layout(
        id = Gen1LayoutId.JP_YELLOW,
        bagCountAddr = 0xD2A1, // §5 flag3 Yellow (JP)（wNumBagItems）
        bagItemsAddr = 0xD2A2, // §5 flag3 Yellow (JP)（アイテム 1-20 = 本来のかばん、D2A2-D2C9）
        partyCountAddr = 0xD123, // §5 (構造：JP RGB と同族。JP Yellow の出典が直接は示さない)
        partySpeciesAddr = 0xD124, // §5 (構造)
        partyStructsAddr = 0xD12B, // §5 yPokeStats JP Yellow（44 バイト、JP RGB と同じ）
        boxCountAddr = 0xD9B2, // §5 flag3 Yellow NSC (JP)（00 にし D9B3 = FF で空）
        boxSpeciesAddr = 0xD9B3, // 実測（2026-12-14 verify-gen1/RESULTS.md §2：空状態で D9B3 = FF 終端を
        // 実測し、種族リスト基点 = count + 1 と確定。rev1/2/3 で同一。§5 は内部分割を出典なしとしていた）
        boxStructsAddr = null, // §5 出典なし
        boxBaseAddr = 0xD9B2, // §5 かいがらバッヂ実行開始 = 格納ポケモンデータ先頭
        moneyAddr = 0xD2CB, // 実測（2026-12-14 verify-gen1/RESULTS.md §2：D2CB–D2CD に BCD 3000
        // （開始所持金）を実測し、JP_RGB と同一と確定。rev1/2/3 で同一。
        // §5 は個別の所持金基点を出典なしとしていた）
        badgesAddr = 0xD2D5, // §5 flag3 Yellow (JP)（直接記載）
        optionsAddr = 0xD2D4, // §5 flag3 Yellow (JP)
        watchPresets = listOf(
            Gen1WatchPreset("party_count", 0xD123, 1, Gen1WatchFormat.COUNT_U8, true),
            Gen1WatchPreset("bag_count", 0xD2A1, 1, Gen1WatchFormat.COUNT_U8, false),
            // money は 2026-12-14 実測で確定した値（上の moneyAddr のコメント参照）
            Gen1WatchPreset("money", 0xD2CB, 3, Gen1WatchFormat.MONEY_BCD3, false),
            Gen1WatchPreset("badges", 0xD2D5, 1, Gen1WatchFormat.BADGES_BITFIELD8, false),
            Gen1WatchPreset("options", 0xD2D4, 1, Gen1WatchFormat.U8, false),
            Gen1WatchPreset("box_count", 0xD9B2, 1, Gen1WatchFormat.COUNT_U8, false)
        )
    )

    // 【実測の付随観測（2026-12-14、verify-gen1/RESULTS.md §4）— コメントのみ、動作変更なし】
    // - JP 版のセーブデータチェックサムはセーブファイル内オフセット 0x3594 に格納される
    //   （EN の 0x3523 とは異なる。JP セーブ配置の差異）。本表は WRAM レイアウトであり
    //   セーブファイル配置は扱わないため、アドレスとしては取り込まない。
    // - JP 版の現在マップ ID の候補として 0xD2DD が観測された（自宅 2F で 0x26。
    //   EN の 0xD35E に対応する位置として RESULTS.md §4 が候補としている）。
    //   単一状態での観測のみのため watchPresets には取り込まず、候補の記録に留める。

    fun layout(id: Gen1LayoutId): Gen1Layout = when (id) {
        Gen1LayoutId.JP_RGB -> JP_RGB
        Gen1LayoutId.JP_YELLOW -> JP_YELLOW
        Gen1LayoutId.EN_RB -> EN_RB
        Gen1LayoutId.EN_YELLOW -> EN_YELLOW
        Gen1LayoutId.PAL_RB -> PAL_RB
        Gen1LayoutId.PAL_YELLOW -> PAL_YELLOW
    }
}
