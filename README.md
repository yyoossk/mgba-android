# mGBA for Android (Unofficial)

**English**

An **unofficial** Android app that runs Game Boy Advance, Game Boy and Game Boy Color games.

It is built on the emulation core of [mGBA](https://mgba.io/).

It is not affiliated with Nintendo or the mGBA developers.

> **Note:** The app has a very large number of features, and **not all of them have been fully tested yet**.
> If something does not work, please report it (see "Reporting bugs" below).

## Download

Get the app from the [Releases page](https://github.com/yyoossk/mgba-android/releases/latest).

Open the page and download a file from **Assets** at the bottom:

| File | Contents |
|---|---|
| `mgba-emulator.apk` | Stable version (recommended) |
| `mgba-emulator-dev.apk` | Development version (mGBA master core) |
| `mgba-android-source.zip` | Source code (opens in Android Studio) |

The app requires Android 8.0 or later.

The app checks for updates and can install new versions itself (Settings → App updates).

## v1.0.0

This is the first release.

It plays Game Boy Advance, Game Boy and Game Boy Color games with save states, rewind, patches, cheats and link play.

The game library can be shown as a simple list with box art, as boxes, or as a shelf of real 3D cartridges.

Skins, Super Game Boy borders and RetroAchievements are also supported.

## Features

### Playing

- Game Boy Advance, Game Boy and Game Boy Color games.
- ROMs can be copied into the app, or used in place from any folder you choose, including the Download folder and the top of the storage.
- ROMs inside zip, 7z, gz and RAR archives work too.
- Save states with 6 slots, plus a quick save and load in the in-game menu.
- The bottom item of the in-game menu, "Save state and quit to game list", saves to a dedicated state, and the next time you start that game you are asked whether to resume from it.
- Rewind (about 30 seconds), fast forward (2x to 8x) and slow motion.
- Patches (.ips, .ups, .bps, .xdelta, .aps, .ppf and .rup) are applied automatically, several of them in order.
- Cheats for Action Replay, CodeBreaker, GameShark and Game Genie, with cheat files (.cheats and .cht) and a cheat database taken from libretro-database.
- Screenshots and video recording (MP4, with sound), and input recording and playback.
- Sensors and peripherals: tilt, rotation and light (solar sensor) using the phone's sensors, rumble, the Pocket Camera through the phone's camera, the Card e-Reader, and more.
- The model each Game Boy game runs on (Game Boy, Game Boy Pocket, Game Boy Color, Super Game Boy, Super Game Boy 2 or Game Boy Advance) can be chosen for all games or per game, and monochrome games can use the color palettes of the real machines.
- Free replacement BIOS and boot ROMs are included (Cult-of-GBA BIOS and SameBoy boot ROMs), and can be used when no real BIOS file is provided.
- RetroAchievements: sign in to unlock achievements while you play, with support for hardcore mode.

### Game library

- Three views: a simple list, a box menu, and a 3D cartridge menu.
- Box art is fetched automatically from the libretro thumbnails and shown in its real aspect ratio.
- A game with no image shows its name instead, automatically sized so the whole name fits.
- Tabs for All, Favorites, Game Boy, Game Boy Color and Game Boy Advance.
- Game Boy and Game Boy Color games are sorted by the color support recorded in each ROM.
- Dual-compatible games and Game Boy Color-only games go to the Game Boy Color tab, and everything else goes to the Game Boy tab.
- When you come back from a game, the library returns to that game's position in the category you launched it from.
- Search, sorting (recently played, name, system, order added, or manual order), and favorites.
- The gear menu of each library view holds the settings, and "Exit mGBA" is at the bottom of the library menus.

### 3D cartridge menu

- On arm64 devices, the library can be shown as a shelf of real 3D cartridges, built with the Godot Engine.
- The cartridges have the real shapes of Game Boy and Game Boy Advance cartridges, and the center one is shown large at an angle while its neighbors face forward.
- Each cartridge's color is detected automatically from its ROM: gray for plain Game Boy games, black for dual-compatible games, clear for Game Boy Color-only games, and the real special colors, such as the Pokémon editions, for the games that had them.
- The color can also be changed per game.
- Labels use the real label images from geon's Game Boy labels collection first, then box art and the last gameplay screenshot.
- When no image is found, the game's name is shown on the label, automatically sized to fit.
- Swipe to browse, and tap the center cartridge to play.

### Link play

- Two games on one device, shown side by side.
- Link play over the same Wi-Fi, over the internet (through a relay server, or directly by hole punching), over Wi-Fi Direct, or over Bluetooth.
- Room details can be handed over with a QR code.
- Rollback netplay lets 2 to 4 people play one game together even when the game does not use the link cable, and other people can watch a game in progress.
- Game Boy and Game Boy Color games link with the serial cable (2 players), and Game Boy Advance games support multiplayer for up to 4 players.

### Skins and borders

- In portrait orientation, the game can be shown inside a skin (a picture of a handheld), and the buttons drawn on the skin can be pressed.
- Delta skins (.deltaskin), RetroArch overlays, and picture skins are supported.
- Skins can be found and downloaded from inside the app (Skins4Delta, DeltaStyles, Delta Skins, LitRitt, Pizza Boy skins on itch.io, and RetroArch overlays).
- No skins are included in the app.
- Super Game Boy borders are shown for games that support the Super Game Boy.
- A per-game setting can also show the border when the game runs on another model, and games that do not support the Super Game Boy never show a border.
- You can also import your own border image for a game.
- On OLED displays, an option turns the app's black backgrounds to true black (#000000).

### Saves

- Battery saves are backed up automatically (10 generations).
- Saves from other emulators can be imported, or their folder can be used directly, so saves are written back to that folder.
- Common save formats (.sav, .srm, .dsv and others) are supported.

### More

- Per-game settings for the model, the save type, patches, cheats, the cartridge color, the border, and which core (stable or development) runs the game.
- The stable app also contains the development core, and a separate "mGBA Development" app using the mGBA master core can be installed alongside it.
- 19 interface languages, defaulting to the system language.

## Reporting bugs

Please open an issue on [GitHub Issues](https://github.com/yyoossk/mgba-android/issues) (press **New issue** at the top right; a GitHub account is required) and include:

1. Your **device name** (e.g. Pixel, Galaxy, AYN Thor) and **Android version**
2. The **app version** (shown in ⋮ → Settings → App updates) and whether you use the stable or development version
3. The **game name**, and **where / what you did** when the problem happened
4. If possible, the **log**: in the game list, ⋮ → View log → Share (best taken right after the problem happens)
5. If possible, **screenshots**
6. For save-related problems, the **save file**: long-press the game → Game settings → Patches / cheats / saves → Export battery save

Before reporting: problems caused by old devices, specific models or the device itself may not be fixable.

**If you can also send your save data, we may be able to fix it.**

Upload the save file to a file-sharing service such as [GigaFile](https://gigafile.nu/) and send the link.

## Credits

This app is built with the work of many projects and people.

- **mGBA** — the emulation core.
  By Jeffrey Pfau.
  Mozilla Public License 2.0.
  The stable version uses mGBA 0.10.5, and the development version uses the mGBA master branch.
  See `external/mgba` and `external/mgba-dev`.
- **Godot Engine** 4.4 — the 3D cartridge menu.
  MIT License.
- **geon — [Game Boy cartridge labels](https://github.com/geon/gameboy-cartridge-labels)** — the real cartridge label images, fetched from geon's site when a cartridge is shown.
- **libretro-thumbnails** — the box art images.
- **libretro-database** — the No-Intro DAT files, the serial (product code) metadata, and the cheat database.
- **No-Intro** — the DAT data used to identify ROMs, provided through libretro-database.
- **rcheevos** — the RetroAchievements library.
  MIT License, © 2018 RetroAchievements.org.
  See `external/rcheevos`.
- **libmobile** — the Mobile Adapter GB.
  LGPL-3.0.
  See `external/libmobile`.
- **Lua** — the scripting engine.
  MIT License, © 1994–2023 Lua.org, PUC-Rio.
  See `external/lua`.
- **Cult-of-GBA BIOS** — the free GBA BIOS replacement included in the app.
  MIT License, © 2020–2021 DenSinH and fleroviux.
  See `app/src/main/assets/openbios/LICENSES.txt`.
- **SameBoy boot ROMs** — the free Game Boy boot ROMs included in the app.
  Expat License, © 2015–2026 Lior Halphon.
  See `app/src/main/assets/openbios/LICENSES.txt`.
- **libretro/common-overlays** (neo-retropad) — the on-screen button images and layout.
  CC BY 4.0.
- **junrar** — RAR archive extraction.
- **ZXing** — QR code generation.
  Apache License 2.0.
- **avif-coder** — AVIF image decoding on devices that cannot read AVIF (such as Android 11 and earlier).
- **Android Frame Pacing (Swappy)** — frame pacing, from Android's games SDK.

## License

mGBA is distributed under the Mozilla Public License 2.0 (`external/mgba/LICENSE`).

The other components are distributed under their own licenses, listed in the Credits section above.

## How it is built

| Part | Contents |
|---|---|
| `external/mgba` | The mGBA core (git submodule, version 0.10.5) |
| `external/mgba-dev` | The mGBA development core (git submodule, master) |
| `app/src/main/cpp/` | The native bridge that runs mGBA |
| `cart3d/` | The Godot project for the 3D cartridge menu |

Running the "Build mGBA APK" workflow in GitHub Actions builds the APK and attaches it to a release.

To build it yourself, clone the repository with its submodules and open it in Android Studio:

```
git clone --recursive https://github.com/yyoossk/mgba-android
```

NDK 27.0.12077973 and CMake 3.22.1 are used.

---

# mGBA for Android（非公式）

**日本語**

[mGBA](https://mgba.io/) のエミュレーション部分を使った、**非公式**の Android アプリです。

任天堂株式会社・mGBA の開発者とは関係ありません。

ゲームボーイアドバンス / ゲームボーイ / ゲームボーイカラーのソフトが動きます。

> **注意：** 機能がとても多いため、**すべての機能をまだ試しきれていません**。
> うまく動かない機能があれば、下の「不具合の報告」のとおり教えてください。

## ダウンロード

[リリースページ](https://github.com/yyoossk/mgba-android/releases/latest)を開き、いちばん下の **「Assets」** から入れたいファイルを押してダウンロードします。

| ファイル名 | 中身 |
|---|---|
| `mgba-emulator.apk` | 安定版のアプリ（ふつうはこれ） |
| `mgba-emulator-dev.apk` | 開発版のアプリ（mGBA の開発中のもの） |
| `mgba-android-source.zip` | ソースコード（Android Studio で開けます） |

Android 8.0 以上で動きます。

新しい版はアプリが自動で確かめて入れられます（⋮ →「設定」→「アプリの更新」）。

## v1.0.0

初回リリースです。

ゲームボーイアドバンス / ゲームボーイ / ゲームボーイカラーのソフトが、ステートセーブ・巻き戻し・パッチ・チート・通信プレイつきで動きます。

ゲームの一覧は、ボックスアートつきのシンプルな一覧・ボックス・本物の 3D カートリッジの棚の 3 通りで出せます。

スキン・スーパーゲームボーイの枠・RetroAchievements にも対応します。

## できること

### 遊ぶ

- ゲームボーイアドバンス / ゲームボーイ / ゲームボーイカラーのソフトが動きます。
- ROM はアプリにコピーして取り込むほか、Download やストレージのいちばん上など、選んだフォルダのものをそのまま使えます。
- zip・7z・gz・RAR の中の ROM も使えます。
- ステートセーブは 6 スロットあり、ゲーム中のメニューから素早く保存・読み込みできます。
- ゲーム中のメニューの一番下の「状態を保存して一覧に戻る」は専用の場所に保存し、次にそのゲームを始めるとき、保存した状態から再開するか聞きます。
- 巻き戻し（約 30 秒）、早送り（2〜8 倍）、スローモーションが使えます。
- パッチ（.ips / .ups / .bps / .xdelta / .aps / .ppf / .rup）は、複数を順番に自動で当てます。
- チートはプロアクションリプレイ・コードブレイカー・GameShark・ゲームジニーに対応し、チートのファイル（.cheats / .cht）と libretro-database のチート集も使えます。
- 画面写真と録画（MP4・音つき）、操作の記録・再生ができます。
- 周辺機器・センサー：スマホのセンサーを使う傾き・回転・太陽センサー、振動、スマホのカメラを使うポケットカメラ、カードeリーダーなどに対応します。
- ゲームボーイのソフトを動かす機種（ゲームボーイ / ポケット / カラー / スーパーゲームボーイ / スーパーゲームボーイ2 / アドバンス）は全体でもゲームごとでも選べ、白黒のソフトには実機のパレットで色を付けられます。
- 自由に使える代わりの BIOS・起動 ROM（Cult-of-GBA BIOS と SameBoy の起動 ROM）をアプリに入れてあり、本物の BIOS が無いときに設定で使えます。
- RetroAchievements：ログインして遊ぶと実績が集まり、ハードコア（ステート・チート・巻き戻し・スローなし）にも対応します。

### ゲームの一覧

- 一覧は 3 通りあります（シンプルな一覧・ボックス・3D カートリッジメニュー）。
- ボックスアートは libretro の画像集から自動で取ってきて、本当の縦横の比のまま出します。
- 画像が無いゲームは、名前全体が入るよう大きさを自動で調整して名前を出します。
- タブは「すべて・お気に入り・ゲームボーイ・ゲームボーイカラー・ゲームボーイアドバンス」です。
- ゲームボーイとゲームボーイカラーの振り分けは、各 ROM のカラー対応の情報で判定します。
- 両対応のソフトとカラー専用のソフトは「ゲームボーイカラー」に入り、それ以外は「ゲームボーイ」に入ります。
- ゲームから一覧に戻ると、起動したときのカテゴリのまま、起動したゲームの位置に戻ります。
- 検索・並べ替え（最近遊んだ順・名前の順・機種ごと・追加した順・手動で並び変えた順）・お気に入りが使えます。
- 各一覧の歯車メニューに設定があり、一覧のメニューの一番下には「mGBAを終了」があります。

### 3D カートリッジメニュー

- arm64 の端末では、一覧を Godot Engine で作った本物の 3D カートリッジの棚で出せます。
- カートリッジはゲームボーイとゲームボーイアドバンスの実物の形で、真ん中の 1 本が大きく斜めに、両隣は正面を向いて並びます。
- カートリッジの色は ROM から自動で選びます（ふつうのゲームボーイはグレー、両対応はブラック、カラー専用はクリア、ポケモンなどの特別な色も実物のとおり）。
- 色はゲームごとに変えることもできます。
- ラベルは、まず geon さんの Game Boy labels の実物のラベルの画像を使い、次にボックスアートと最後に遊んだときの画面写真を使います。
- 画像が無いときは、ラベルの面の中に収まるよう大きさを自動で調整してゲームの名前を出します。
- 左右にスワイプして選び、真ん中のカートリッジを押すと遊べます。

### 通信プレイ

- 1 台で 2 本のゲームを左右に並べてつないで遊べます。
- 通信プレイのつなぎ方は、同じ Wi-Fi・インターネット（中継サーバー経由／穴あけで直接）・Wi-Fi Direct・Bluetooth です。
- 部屋の情報は QR コードで渡せます。
- ロールバック通信では、通信ケーブルを使わないゲームも離れた 2〜4 人で 1 本のゲームとして遊べ、遊んでいる途中を観戦もできます。
- ゲームボーイ・カラーはシリアル通信（2 人）、アドバンスはマルチプレイ（4 人まで）に対応します。

### スキンと枠

- 縦画面のとき、ゲームの画面をスキン（本体の絵）の画面の中に出し、スキンに描かれたボタンをそのまま押して遊べます。
- Delta のスキン（.deltaskin）・RetroArch のオーバーレイ・画像のスキンに対応します。
- スキンはアプリの中で探してダウンロードできます（Skins4Delta・DeltaStyles・Delta Skins・LitRitt・itch.io の Pizza Boy 用スキン・RetroArch のオーバーレイ）。
- スキンはアプリには入っていません。
- スーパーゲームボーイ対応のソフトでは、スーパーゲームボーイの枠が出ます。
- ゲームごとの設定で、ほかの機種で動かすときにも枠を出すことができ、スーパーゲームボーイに対応していないソフトでは枠は出ません。
- 自分で選んだ画像を、ゲームごとの枠として取り込むこともできます。
- 有機ELの画面では、アプリの黒い部分を本当の黒（#000000）にする設定があります。

### セーブ

- 電池セーブは自動でバックアップします（10 世代）。
- ほかのエミュレーターのセーブは取り込めるほか、そのフォルダをそのまま使う（止めたときに書き戻す）こともできます。
- .sav / .srm / .dsv など、よくあるセーブの形式に対応します。

### そのほか

- ゲームごとの設定（機種・セーブの種類・パッチ・チート・カートリッジの色・枠・動かすコア（安定版／開発版））が使えます。
- 安定版のアプリには開発版のコアも入っていて、mGBA の master で動く「mGBA 開発版」アプリを別に同時に入れることもできます。
- 画面の言語は 19 言語で、初期値は端末の言語です。

## 不具合の報告

[GitHub の Issues](https://github.com/yyoossk/mgba-android/issues) を開き、右上の **「New issue」** を押して書いてください（GitHub のアカウントが必要です）。

次のことを書いていただけると、直しやすくなります。

1. **端末の名前**（例：Pixel ○、Galaxy S○○、AYN Thor など）と **Android の版**
2. **アプリの版**（⋮ →「設定」→「アプリの更新」に出ます）と、安定版・開発版のどちらか
3. **ゲームの名前**と、**どこで・何をしたら**起きたか
4. できれば **ログ**：ゲーム一覧の右上 ⋮ →「ログを見る」→「共有」で、内容を貼り付けてください（起きた直後に取ると原因が分かりやすくなります）
5. できれば **スクリーンショット**
6. セーブで起きる不具合なら **セーブデータ**：ゲームを長押し →「このゲームの設定」→「パッチ・チート・セーブ」→「電池セーブを書き出す」で保存したファイル

報告前の注意：古い端末や一部の機種、端末そのものの不具合が原因のものは、直せない可能性があります。

**セーブデータも送っていただければ対応できるかもしれません。**

セーブデータは [ギガファイル便（https://gigafile.nu/）](https://gigafile.nu/) にアップロードして、リンクを送ってください。

## クレジット

このアプリは、多くのプロジェクトと方々の成果を使わせてもらっています。

- **mGBA** — エミュレーションのコアです。
  作者は Jeffrey Pfau です。
  Mozilla Public License 2.0 です。
  安定版は mGBA 0.10.5、開発版は mGBA の master を使います。
  `external/mgba` と `external/mgba-dev` にあります。
- **Godot Engine** 4.4 — 3D カートリッジメニューに使っています。
  MIT License です。
- **geon さん — [Game Boy cartridge labels](https://github.com/geon/gameboy-cartridge-labels)** — 実物のカートリッジのラベルの画像です。
  カートリッジを表示するときに geon さんのサイトから取ってきます。
- **libretro-thumbnails** — ボックスアートの画像集です。
- **libretro-database** — No-Intro の DAT・型番の表・チート集です。
- **No-Intro** — ROM を見分けるための DAT のデータです。
  libretro-database を通して使わせてもらっています。
- **rcheevos** — RetroAchievements のライブラリです。
  MIT License、© 2018 RetroAchievements.org です。
  `external/rcheevos` にあります。
- **libmobile** — モバイルアダプタ GB の実装です。
  LGPL-3.0 です。
  `external/libmobile` にあります。
- **Lua** — スクリプトのエンジンです。
  MIT License、© 1994–2023 Lua.org, PUC-Rio です。
  `external/lua` にあります。
- **Cult-of-GBA BIOS** — アプリに入れている、自由に使える GBA 用 BIOS の代わりです。
  MIT License、© 2020–2021 DenSinH and fleroviux です。
  `app/src/main/assets/openbios/LICENSES.txt` にあります。
- **SameBoy の起動 ROM** — アプリに入れている、自由に使えるゲームボーイ用起動 ROM です。
  Expat License、© 2015–2026 Lior Halphon です。
  `app/src/main/assets/openbios/LICENSES.txt` にあります。
- **libretro/common-overlays**（neo-retropad） — 画面のボタンの画像と配置です。
  CC BY 4.0 です。
- **junrar** — RAR の中の ROM を取り出すために使っています。
- **ZXing** — QR コードを作るために使っています。
  Apache License 2.0 です。
- **avif-coder** — AVIF を読めない端末（Android 11 以前など）で AVIF の画像を読むために使っています。
- **Android Frame Pacing（Swappy）** — 画面の切り替わりに合わせるために使っています。
  Android のゲーム用 SDK の一部です。

## ライセンス

mGBA は Mozilla Public License 2.0 です（`external/mgba/LICENSE`）。

そのほかの部品は、それぞれのライセンスで配られています（上の「クレジット」を見てください）。

## 仕組み

| 部分 | 中身 |
|---|---|
| `external/mgba` | mGBA 本体（git サブモジュール、版 0.10.5） |
| `external/mgba-dev` | mGBA 開発版（git サブモジュール、master） |
| `app/src/main/cpp/` | mGBA を動かすネイティブ部 |
| `cart3d/` | 3D カートリッジメニューの Godot プロジェクト |

GitHub Actions の「Build mGBA APK」を手動で実行すると、APK を作ってリリースに添付します。

手元でビルドする場合：

```
git clone --recursive https://github.com/yyoossk/mgba-android
```

を Android Studio で開いてください（NDK 27.0.12077973、CMake 3.22.1）。
