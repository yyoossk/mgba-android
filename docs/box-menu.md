# ボックスアートのメニュー（BoxMenuView）の仕様

3D のカートリッジメニュー（`cart3d/godot/shelf.gd`）と同じ見た目で、カートリッジの代わりにボックスアートを横に並べる 2D の画面です（v1.15.0）。
**作り直すときは `app/src/main/java/com/mgba/emulator/BoxMenuView.kt` を差し替えるだけ**でよいように、外とのやり取りを最小にしてあります。

## どこで出るか
- 設定 → 一番上の「メニューの見た目」 → 「ボックスアートのメニュー」（`libraryStyle` = `box`）
- 置き場所：`app/src/main/res/layout/activity_main.xml` の `@+id/box_menu`（画面いっぱい）
- 表示の切り替え：`MainActivity.applyViewMode()`（`boxMode()` のとき、上の帯・一覧・＋ボタンを隠してこの View だけを出す）

## 外とのやり取り（MainActivity が使うもの。名前を変えないこと）
| もの | 内容 |
|---|---|
| `store: RomStore` / `lib: SharedPreferences` | ROM の置き場所・ライブラリの設定（`onCreate` で渡す） |
| `submit(list)` | 表示するゲームの一覧（並べ替え・お気に入りの絞り込みは済み）。選んでいるゲームは保つ |
| `refreshArt(names?)` | ボックスアートが届いたゲームだけ描き直す（`null` なら全部） |
| `onLaunch(entry)` | ゲームを起動する |
| `onMenu(entry)` | ゲームの長押しメニュー（`MainActivity.showRomMenu`） |
| `onSettings()` | 右上の歯車（`MainActivity.showBoxMenuGear`：メニューの見た目・設定・並べ替え・お気に入りだけ・ゲームを追加） |

使ってよい道具：
- ボックスアートの画像：`BoxArt.file(store, entry.name)`（PNG。無いこともある）、縮小して読む `BoxArt.thumb(file, maxPx)`
- 機種：`Library.platformOf(entry)` → 0 = GBA、1 = GBC、2 = GB（GB と GBC は ROM のヘッダーで分けている）
- 表示名：`entry.nameWithoutExtension`
- 文字列：`R.string.cart_tab_all / cart_tab_gb / cart_tab_gbc / cart_tab_gba`
- 歯車の絵：`R.drawable.box_menu_gear`（3D のメニューと同じ画像）

## 見た目（3D のメニューと同じ値）
- 背景：`#F1F1F6` の無地に 91 単位（Godot の 960×600 基準）ごとの小さな点（約 10 単位。`#F1F1F6` と `#9EADD1` を 45% まぜた色）。3D 側の実レンダーで実測した値
- 左上のタブ：すべて・ゲームボーイ・ゲームボーイカラー・ゲームボーイアドバンス。選んでいるもの＝紫 `#7C6BF0` に白い字、ほか＝`#2A2440` の 12% に `#3A3648` の字。角は丸（高さの半分）。狭い画面（幅 700dp 未満）は小さめ
- 右上：歯車（タブと同じ半透明の円）
- 真ん中：ボックスアートを横一列。**いつも正面向き**。真ん中が一番大きく（1.0）、隣は 0.68、2 つ以上離れると 0.52、少しずつうすく。真ん中には紫の細い枠。ボックスアートが無いゲームは白い札にゲーム名
- 下：白い札（92%）にゲーム名（20sp、`#1F1F2B`）

## 操作（3D のメニューと同じ）
- 指：左右にすべらせて選ぶ（はなすと一番近いものに止まる・はじくと勢いで進む）／真ん中をタップ → 起動／ほかをタップ → そこへ動く／長押し → ゲームのメニュー／タブをタップ → 機種の切り替え／歯車 → メニュー
- ボタン（`MainActivity.dispatchKeyEvent` が `MenuKeys.translated` で決定・戻るを直してから届く）：
  左右 → 選ぶ、A（決定） → 起動、X → ゲームのメニュー、Y → 設定を開く（MainActivity が受ける。シンプルなメニューも同じボタン）、B → 何もしない（アプリを閉じない）、L1・R1・L2・R2 → 機種を前後に、START・MENU → 歯車のメニュー
- 覚えておくもの：最後に選んでいたゲーム（`lib` の `boxMenuLast`）、機種のタブ（`boxMenuTab`）

## 作り直すときの注意
- 画像の読み込みは必ず裏のスレッドで（画面がかくつく）。読み終わったら `invalidate()`
- `refreshArt(names)` では、そのゲームの絵だけ捨てて描き直す（全部作り直すと、画像が届くたびにかくつく）
- 画面の切り欠き・ナビゲーションバーの分は `rootWindowInsets` で内側へ
- 見た目を確かめるときは、3D のメニュー（`shelf.gd`）の色・大きさの値に合わせる
