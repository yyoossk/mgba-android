package com.mgba.emulator

/**
 * 種族名・性格名のデータ。
 *
 * 出典:
 * - 第3世代内部インデックス順: Bulbapedia "List of Pokémon by index number
 *   in Generation III"（実際に全行を読んで転記）。
 *   内部順は全国図鑑順と大きく異なる: 0=なし、1..251 は全国順どおり、
 *   252..276 は空白スロット（"?"）、277..411 がホウエン種族の内部順
 *   （277 キモリ … 410 デオキシス、411 チリーンが最後尾）、412=タマゴ、
 *   413..439 はアンノーンの姿用スプライト枠（実体は 201 アンノーン）。
 * - 英語名: 同ページおよび Bulbapedia 全国図鑑一覧の順序で確認。
 * - 日本語名: 全国図鑑順の公式日本語名（Bulbapedia 全国図鑑一覧・各種族ページで
 *   確認した範囲）。性格名は Bulbapedia "Nature" の一覧表（番号順・日本語名列）から転記。
 *
 * 注意: 日本語種族名は全件を1つの表で機械的に照合できたわけではないため、
 * 呼び出し側で厳密な照合が必要な場合は英語名を正とすること（レポートにも明記）。
 */
object PokeData {

    /** 性格名（インデックス = PID % 25）。出典: Bulbapedia "Nature"。 */
    val NATURES_EN: List<String> = listOf(
        "Hardy", "Lonely", "Brave", "Adamant", "Naughty",
        "Bold", "Docile", "Relaxed", "Impish", "Lax",
        "Timid", "Hasty", "Serious", "Jolly", "Naive",
        "Modest", "Mild", "Quiet", "Bashful", "Rash",
        "Calm", "Gentle", "Sassy", "Careful", "Quirky",
    )
    val NATURES_JP: List<String> = listOf(
        "がんばりや", "さみしがり", "ゆうかん", "いじっぱり", "やんちゃ",
        "ずぶとい", "すなお", "のんき", "わんぱく", "のうてんき",
        "おくびょう", "せっかち", "まじめ", "ようき", "むじゃき",
        "ひかえめ", "おっとり", "れいせい", "てれや", "うっかりや",
        "おだやか", "おとなしい", "なまいき", "しんちょう", "きまぐれ",
    )

    fun natureName(index: Int, japanese: Boolean): String =
        (if (japanese) NATURES_JP else NATURES_EN)[index.coerceIn(0, 24)]

    /** 全国図鑑番号（1..386）→ 英語名。添字0は空。 */
    val SPECIES_EN_BY_NATIONAL: List<String> = listOf(
        "",
        // 1..151 (Kanto)
        "Bulbasaur", "Ivysaur", "Venusaur", "Charmander", "Charmeleon", "Charizard",
        "Squirtle", "Wartortle", "Blastoise", "Caterpie", "Metapod", "Butterfree",
        "Weedle", "Kakuna", "Beedrill", "Pidgey", "Pidgeotto", "Pidgeot",
        "Rattata", "Raticate", "Spearow", "Fearow", "Ekans", "Arbok",
        "Pikachu", "Raichu", "Sandshrew", "Sandslash", "Nidoran♀", "Nidorina",
        "Nidoqueen", "Nidoran♂", "Nidorino", "Nidoking", "Clefairy", "Clefable",
        "Vulpix", "Ninetales", "Jigglypuff", "Wigglytuff", "Zubat", "Golbat",
        "Oddish", "Gloom", "Vileplume", "Paras", "Parasect", "Venonat",
        "Venomoth", "Diglett", "Dugtrio", "Meowth", "Persian", "Psyduck",
        "Golduck", "Mankey", "Primeape", "Growlithe", "Arcanine", "Poliwag",
        "Poliwhirl", "Poliwrath", "Abra", "Kadabra", "Alakazam", "Machop",
        "Machoke", "Machamp", "Bellsprout", "Weepinbell", "Victreebel", "Tentacool",
        "Tentacruel", "Geodude", "Graveler", "Golem", "Ponyta", "Rapidash",
        "Slowpoke", "Slowbro", "Magnemite", "Magneton", "Farfetch'd", "Doduo",
        "Dodrio", "Seel", "Dewgong", "Grimer", "Muk", "Shellder",
        "Cloyster", "Gastly", "Haunter", "Gengar", "Onix", "Drowzee",
        "Hypno", "Krabby", "Kingler", "Voltorb", "Electrode", "Exeggcute",
        "Exeggutor", "Cubone", "Marowak", "Hitmonlee", "Hitmonchan", "Lickitung",
        "Koffing", "Weezing", "Rhyhorn", "Rhydon", "Chansey", "Tangela",
        "Kangaskhan", "Horsea", "Seadra", "Goldeen", "Seaking", "Staryu",
        "Starmie", "Mr. Mime", "Scyther", "Jynx", "Electabuzz", "Magmar",
        "Pinsir", "Tauros", "Magikarp", "Gyarados", "Lapras", "Ditto",
        "Eevee", "Vaporeon", "Jolteon", "Flareon", "Porygon", "Omanyte",
        "Omastar", "Kabuto", "Kabutops", "Aerodactyl", "Snorlax", "Articuno",
        "Zapdos", "Moltres", "Dratini", "Dragonair", "Dragonite", "Mewtwo", "Mew",
        // 152..251 (Johto)
        "Chikorita", "Bayleef", "Meganium", "Cyndaquil", "Quilava", "Typhlosion",
        "Totodile", "Croconaw", "Feraligatr", "Sentret", "Furret", "Hoothoot",
        "Noctowl", "Ledyba", "Ledian", "Spinarak", "Ariados", "Crobat",
        "Chinchou", "Lanturn", "Pichu", "Cleffa", "Igglybuff", "Togepi",
        "Togetic", "Natu", "Xatu", "Mareep", "Flaaffy", "Ampharos",
        "Bellossom", "Marill", "Azumarill", "Sudowoodo", "Politoed", "Hoppip",
        "Skiploom", "Jumpluff", "Aipom", "Sunkern", "Sunflora", "Yanma",
        "Wooper", "Quagsire", "Espeon", "Umbreon", "Murkrow", "Slowking",
        "Misdreavus", "Unown", "Wobbuffet", "Girafarig", "Pineco", "Forretress",
        "Dunsparce", "Gligar", "Steelix", "Snubbull", "Granbull", "Qwilfish",
        "Scizor", "Shuckle", "Heracross", "Sneasel", "Teddiursa", "Ursaring",
        "Slugma", "Magcargo", "Swinub", "Piloswine", "Corsola", "Remoraid",
        "Octillery", "Delibird", "Mantine", "Skarmory", "Houndour", "Houndoom",
        "Kingdra", "Phanpy", "Donphan", "Porygon2", "Stantler", "Smeargle",
        "Tyrogue", "Hitmontop", "Smoochum", "Elekid", "Magby", "Miltank",
        "Blissey", "Raikou", "Entei", "Suicune", "Larvitar", "Pupitar",
        "Tyranitar", "Lugia", "Ho-Oh", "Celebi",
        // 252..386 (Hoenn, National order)
        "Treecko", "Grovyle", "Sceptile", "Torchic", "Combusken", "Blaziken",
        "Mudkip", "Marshtomp", "Swampert", "Poochyena", "Mightyena", "Zigzagoon",
        "Linoone", "Wurmple", "Silcoon", "Beautifly", "Cascoon", "Dustox",
        "Lotad", "Lombre", "Ludicolo", "Seedot", "Nuzleaf", "Shiftry",
        "Taillow", "Swellow", "Wingull", "Pelipper", "Ralts", "Kirlia",
        "Gardevoir", "Surskit", "Masquerain", "Shroomish", "Breloom", "Slakoth",
        "Vigoroth", "Slaking", "Nincada", "Ninjask", "Shedinja", "Whismur",
        "Loudred", "Exploud", "Makuhita", "Hariyama", "Azurill", "Nosepass",
        "Skitty", "Delcatty", "Sableye", "Mawile", "Aron", "Lairon",
        "Aggron", "Meditite", "Medicham", "Electrike", "Manectric", "Plusle",
        "Minun", "Volbeat", "Illumise", "Roselia", "Gulpin", "Swalot",
        "Carvanha", "Sharpedo", "Wailmer", "Wailord", "Numel", "Camerupt",
        "Torkoal", "Spoink", "Grumpig", "Spinda", "Trapinch", "Vibrava",
        "Flygon", "Cacnea", "Cacturne", "Swablu", "Altaria", "Zangoose",
        "Seviper", "Lunatone", "Solrock", "Barboach", "Whiscash", "Corphish",
        "Crawdaunt", "Baltoy", "Claydol", "Lileep", "Cradily", "Anorith",
        "Armaldo", "Feebas", "Milotic", "Castform", "Kecleon", "Shuppet",
        "Banette", "Duskull", "Dusclops", "Tropius", "Chimecho", "Absol",
        "Wynaut", "Snorunt", "Glalie", "Spheal", "Sealeo", "Walrein",
        "Clamperl", "Huntail", "Gorebyss", "Relicanth", "Luvdisc", "Bagon",
        "Shelgon", "Salamence", "Beldum", "Metang", "Metagross", "Regirock",
        "Regice", "Registeel", "Latias", "Latios", "Kyogre", "Groudon",
        "Rayquaza", "Jirachi", "Deoxys",
    )

    /** 全国図鑑番号（1..386）→ 日本語名。添字0は空。 */
    val SPECIES_JP_BY_NATIONAL: List<String> = listOf(
        "",
        // 1..151
        "フシギダネ", "フシギソウ", "フシギバナ", "ヒトカゲ", "リザード", "リザードン",
        "ゼニガメ", "カメール", "カメックス", "キャタピー", "トランセル", "バタフリー",
        "ビードル", "コクーン", "スピアー", "ポッポ", "ピジョン", "ピジョット",
        "コラッタ", "ラッタ", "オニスズメ", "オニドリル", "アーボ", "アーボック",
        "ピカチュウ", "ライチュウ", "サンド", "サンドパン", "ニドラン♀", "ニドリーナ",
        "ニドクイン", "ニドラン♂", "ニドリーノ", "ニドキング", "ピッピ", "ピクシー",
        "ロコン", "キュウコン", "プリン", "プクリン", "ズバット", "ゴルバット",
        "ナゾノクサ", "クサイハナ", "ラフレシア", "パラス", "パラセクト", "コンパン",
        "モルフォン", "ディグダ", "ダグトリオ", "ニャース", "ペルシアン", "コダック",
        "ゴルダック", "マンキー", "オコリザル", "ガーディ", "ウインディ", "ニョロモ",
        "ニョロゾ", "ニョロボン", "ケーシィ", "ユンゲラー", "フーディン", "ワンリキー",
        "ゴーリキー", "カイリキー", "マダツボミ", "ウツドン", "ウツボット", "メノクラゲ",
        "ドククラゲ", "イシツブテ", "ゴローン", "ゴローニャ", "ポニータ", "ギャロップ",
        "ヤドン", "ヤドラン", "コイル", "レアコイル", "カモネギ", "ドードー",
        "ドードリオ", "パウワウ", "ジュゴン", "ベトベター", "ベトベトン", "シェルダー",
        "パルシェン", "ゴース", "ゴースト", "ゲンガー", "イワーク", "スリープ",
        "スリーパー", "クラブ", "キングラー", "ビリリダマ", "マルマイン", "タマタマ",
        "ナッシー", "カラカラ", "ガラガラ", "サワムラー", "エビワラー", "ベロリンガ",
        "ドガース", "マタドガス", "サイホーン", "サイドン", "ラッキー", "モンジャラ",
        "ガルーラ", "タッツー", "シードラ", "トサキント", "アズマオウ", "ヒトデマン",
        "スターミー", "バリヤード", "ストライク", "ルージュラ", "エレブー", "ブーバー",
        "カイロス", "ケンタロス", "コイキング", "ギャラドス", "ラプラス", "メタモン",
        "イーブイ", "シャワーズ", "サンダース", "ブースター", "ポリゴン", "オムナイト",
        "オムスター", "カブト", "カブトプス", "プテラ", "カビゴン", "フリーザー",
        "サンダー", "ファイヤー", "ミニリュウ", "ハクリュー", "カイリュー", "ミュウツー", "ミュウ",
        // 152..251
        "チコリータ", "ベイリーフ", "メガニウム", "ヒノアラシ", "マグマラシ", "バクフーン",
        "ワニノコ", "アリゲイツ", "オーダイル", "オタチ", "オオタチ", "ホーホー",
        "ヨルノズク", "レディバ", "レディアン", "イトマル", "アリアドス", "クロバット",
        "チョンチー", "ランターン", "ピチュー", "ピィ", "ププリン", "トゲピー",
        "トゲチック", "ネイティ", "ネイティオ", "メリープ", "モココ", "デンリュウ",
        "キレイハナ", "マリル", "マリルリ", "ウソッキー", "ニョロトノ", "ハネッコ",
        "ポポッコ", "ワタッコ", "エイパム", "ヒマナッツ", "キマワリ", "ヤンヤンマ",
        "ウパー", "ヌオー", "エーフィ", "ブラッキー", "ヤミカラス", "ヤドキング",
        "ムウマ", "アンノーン", "ソーナンス", "キリンリキ", "クヌギダマ", "フォレトス",
        "ノコッチ", "グライガー", "ハガネール", "ブルー", "グランブル", "ハリーセン",
        "ハッサム", "ツボツボ", "ヘラクロス", "ニューラ", "ヒメグマ", "リングマ",
        "マグマッグ", "マグカルゴ", "ウリムー", "イノムー", "サニーゴ", "テッポウオ",
        "オクタン", "デリバード", "マンタイン", "エアームド", "デルビル", "ヘルガー",
        "キングドラ", "ゴマゾウ", "ドンファン", "ポリゴン２", "オドシシ", "ドーブル",
        "バルキー", "カポエラー", "ムチュール", "エレキッド", "ブビィ", "ミルタンク",
        "ハピナス", "ライコウ", "エンテイ", "スイクン", "ヨーギラス", "サナギラス",
        "バンギラス", "ルギア", "ホウオウ", "セレビィ",
        // 252..386（全国順）
        "キモリ", "ジュプトル", "ジュカイン", "アチャモ", "ワカシャモ", "バシャーモ",
        "ミズゴロウ", "ヌマクロー", "ラグラージ", "ポチエナ", "グラエナ", "ジグザグマ",
        "マッスグマ", "ケムッソ", "カラサリス", "アゲハント", "マユルド", "ドクケイル",
        "ハスボー", "ハスブレロ", "ルンパッパ", "タネボー", "コノハナ", "ダーテング",
        "スバメ", "オオスバメ", "キャモメ", "ペリッパー", "ラルトス", "キルリア",
        "サーナイト", "アメタマ", "アメモース", "キノココ", "キノガッサ", "ナマケロ",
        "ヤルキモノ", "ケッキング", "ツチニン", "テッカニン", "ヌケニン", "ゴニョニョ",
        "ドゴーム", "バクオング", "マクノシタ", "ハリテヤマ", "ルリリ", "ノズパス",
        "エネコ", "エネコロロ", "ヤミラミ", "クチート", "ココドラ", "コドラ",
        "ボスゴドラ", "アサナン", "チャーレム", "ラクライ", "ライボルト", "プラスル",
        "マイナン", "バルビート", "イルミーゼ", "ロゼリア", "ゴクリン", "マルノーム",
        "キバニア", "サメハダー", "ホエルコ", "ホエルオー", "ドンメル", "バクーダ",
        "コータス", "バネブー", "ブーピッグ", "パッチール", "ナックラー", "ビブラーバ",
        "フライゴン", "サボネア", "ノクタス", "チルット", "チルタリス", "ザングース",
        "ハブネーク", "ルナトーン", "ソルロック", "ドジョッチ", "ナマズン", "ヘイガニ",
        "シザリガー", "ヤジロン", "ネンドール", "リリーラ", "ユレイドル", "アノプス",
        "アーマルド", "ヒンバス", "ミロカロス", "ポワルン", "カクレオン", "カゲボウズ",
        "ジュペッタ", "ヨマワル", "サマヨール", "トロピウス", "チリーン", "アブソル",
        "ソーナノ", "ユキワラシ", "オニゴーリ", "タマザラシ", "トドグラー", "トドゼルガ",
        "パールル", "ハンテール", "サクラビス", "ジーランス", "ラブカス", "タツベイ",
        "コモルー", "ボーマンダ", "ダンバル", "メタング", "メタグロス", "レジロック",
        "レジアイス", "レジスチル", "ラティアス", "ラティオス", "カイオーガ", "グラードン",
        "レックウザ", "ジラーチ", "デオキシス",
    )

    /**
     * 第3世代内部インデックス（277..411）→ 全国図鑑番号。
     * 並びは Bulbapedia の内部インデックス一覧を全行読んで転記したもの
     * （277 キモリから始まり 411 チリーンで終わる内部順）。
     */
    private val INTERNAL_277_TO_411_NATIONAL: List<Int> = listOf(
        252, 253, 254, 255, 256, 257, 258, 259, 260, // 277 Treecko .. 285 Swampert
        261, 262, 263, 264, 265, 266, 267, 268, 269, // 286 Poochyena .. 294 Dustox
        270, 271, 272, 273, 274, 275, // 295 Lotad .. 300 Shiftry
        290, 291, 292, // 301 Nincada, Ninjask, Shedinja
        276, 277, // 304 Taillow, Swellow
        285, 286, // 306 Shroomish, Breloom
        327, // 308 Spinda
        278, 279, // 309 Wingull, Pelipper
        283, 284, // 311 Surskit, Masquerain
        320, 321, // 313 Wailmer, Wailord
        300, 301, // 315 Skitty, Delcatty
        352, // 317 Kecleon
        343, 344, // 318 Baltoy, Claydol
        299, // 320 Nosepass
        324, // 321 Torkoal
        302, // 322 Sableye
        339, 340, // 323 Barboach, Whiscash
        370, // 325 Luvdisc
        341, 342, // 326 Corphish, Crawdaunt
        349, 350, // 328 Feebas, Milotic
        318, 319, // 330 Carvanha, Sharpedo
        328, 329, 330, // 332 Trapinch, Vibrava, Flygon
        296, 297, // 335 Makuhita, Hariyama
        309, 310, // 337 Electrike, Manectric
        322, 323, // 339 Numel, Camerupt
        363, 364, 365, // 341 Spheal, Sealeo, Walrein
        331, 332, // 344 Cacnea, Cacturne
        361, 362, // 346 Snorunt, Glalie
        337, 338, // 348 Lunatone, Solrock
        298, // 350 Azurill
        325, 326, // 351 Spoink, Grumpig
        311, 312, // 353 Plusle, Minun
        303, // 355 Mawile
        307, 308, // 356 Meditite, Medicham
        333, 334, // 358 Swablu, Altaria
        360, // 360 Wynaut
        355, 356, // 361 Duskull, Dusclops
        315, // 363 Roselia
        287, 288, 289, // 364 Slakoth, Vigoroth, Slaking
        316, 317, // 367 Gulpin, Swalot
        357, // 369 Tropius
        293, 294, 295, // 370 Whismur, Loudred, Exploud
        366, 367, 368, // 373 Clamperl, Huntail, Gorebyss
        359, // 376 Absol
        353, 354, // 377 Shuppet, Banette
        336, 335, // 379 Seviper, Zangoose
        369, // 381 Relicanth
        304, 305, 306, // 382 Aron, Lairon, Aggron
        351, // 385 Castform
        313, 314, // 386 Volbeat, Illumise
        345, 346, 347, 348, // 388 Lileep, Cradily, Anorith, Armaldo
        280, 281, 282, // 392 Ralts, Kirlia, Gardevoir
        371, 372, 373, // 395 Bagon, Shelgon, Salamence
        374, 375, 376, // 398 Beldum, Metang, Metagross
        377, 378, 379, // 401 Regirock, Regice, Registeel
        382, 383, 384, // 404 Kyogre, Groudon, Rayquaza
        380, 381, // 407 Latias, Latios
        385, 386, // 409 Jirachi, Deoxys
        358, // 411 Chimecho
    )

    /** 第3世代内部インデックス → 全国図鑑番号。該当なし（空白スロット等）は -1、タマゴは 0。 */
    fun gen3InternalToNational(internal: Int): Int = when {
        internal == 0 -> 0
        internal in 1..251 -> internal
        internal in 252..276 -> -1
        internal in 277..411 -> INTERNAL_277_TO_411_NATIONAL[internal - 277]
        internal == 412 -> 0 // タマゴ
        internal in 413..439 -> 201 // アンノーン姿用スプライト枠
        else -> -1
    }

    /** 全国図鑑番号 → 第3世代内部インデックス（[gen3InternalToNational] の逆）。該当なしは -1。 */
    fun nationalToGen3Internal(national: Int): Int = when {
        national == 0 -> 0
        national in 1..251 -> national
        national in 252..386 -> {
            val idx = INTERNAL_277_TO_411_NATIONAL.indexOf(national)
            if (idx >= 0) 277 + idx else -1
        }
        else -> -1
    }

    /** 記録中の種族値（第3世代内部インデックス）から名前を引く。 */
    fun speciesNameByGen3Internal(internal: Int, japanese: Boolean): String {
        val nat = gen3InternalToNational(internal)
        if (internal == 412) return if (japanese) "タマゴ" else "Egg"
        if (nat <= 0) return if (japanese) "？？？？？" else "??????????"
        return (if (japanese) SPECIES_JP_BY_NATIONAL else SPECIES_EN_BY_NATIONAL)[nat]
    }

    fun speciesNameByNational(national: Int, japanese: Boolean): String {
        if (national !in 1..386) return if (japanese) "？？？？？" else "??????????"
        return (if (japanese) SPECIES_JP_BY_NATIONAL else SPECIES_EN_BY_NATIONAL)[national]
    }
}
