# mGBA for Android

**English**

This is the Android version of mGBA, with some features added.

## License and use

This app is a free, open-source emulator.

It contains no advertisements.

The mGBA core is licensed under the Mozilla Public License 2.0 (MPL-2.0).

The license text is in `external/mgba/LICENSE`.

The other components are under their own licenses, listed in the Credits section below.

Using this app for commercial purposes is prohibited.

Adding advertisements to this app and distributing it without permission is prohibited.

Distributing this app anywhere other than this repository is prohibited.

## Blog

[Details](https://yyoossk.blogspot.com/2026/12/mgba-for-android-unofficial.html)

## Credits

This app is built with the work of many projects and people.

- **mGBA** — the emulation core.
  By Jeffrey Pfau.
  Mozilla Public License 2.0.
  The stable version uses mGBA 0.10.5, and the development version uses the mGBA master branch.
  See `external/mgba` and `external/mgba-dev`.
- **pm-start — [mGBA_celio_edition](https://github.com/pm-start/mGBA_celio_edition)** — the basis for the 64 MB / 128 MB ROM support (bank switching, the expanded save area, and the extra RAM) and the celio-style CPU overclock.
  A fork of Exormeter's celio edition.
  Mozilla Public License 2.0.
- **Godot Engine** 4.4 — the 3D cartridge menu.
  MIT License.
- **geon — [Game Boy cartridge labels](https://github.com/geon/gameboy-cartridge-labels)** — the real cartridge label images, fetched from geon's site when a cartridge is shown.
  Geon's Gb Cart Serial Db is also used for the cartridge product codes that identify Generation 2 games.
- **libretro-thumbnails** — the box art images.
- **libretro-database** — the No-Intro DAT files, the serial (product code) metadata, and the cheat database.
- **No-Intro** — the DAT data used to identify ROMs, provided through libretro-database.
- **Bulbapedia, Glitch City Wiki, and yPokeStats** — reference data for the Pokémon support features (character encodings, data structures, and address and checksum tables).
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
- **Google Play services (play-services-auth)** — Google Sign-In and authentication for the Google Drive cloud sync.
- **Android Frame Pacing (Swappy)** — frame pacing, from Android's games SDK.

---

# mGBA for Android

**日本語**

mGBA の Android 版に、いくつか機能を追加したものです。

## ライセンスと利用について

このアプリは、広告表示のない、オープンソースの無料のエミュレータです。

mGBA のコアは Mozilla Public License 2.0 (MPL-2.0) です。

ライセンスの本文は `external/mgba/LICENSE` にあります。

そのほかの部品は、それぞれのライセンスで配られています（下のクレジットの節をご覧ください）。

このアプリを商用目的で利用することは禁止です。

無断で広告を入れて配布することは禁止です。

このリポジトリ以外の場所で配布することは禁止です。

## ブログ記事

[詳細](https://yyoossk.blogspot.com/2026/12/mgba.html)

## クレジット

このアプリは、多くのプロジェクトと方々の成果を使わせてもらっています。

- **mGBA** — エミュレーションのコアです。
  作者は Jeffrey Pfau です。
  Mozilla Public License 2.0 です。
  安定版は mGBA 0.10.5、開発版は mGBA の master を使います。
  `external/mgba` と `external/mgba-dev` にあります。
- **pm-start さん — [mGBA_celio_edition](https://github.com/pm-start/mGBA_celio_edition)** — 64MB・128MB の ROM 対応（バンク切り替え・セーブ領域の拡張・追加 RAM）と、celio 方式の CPU オーバークロックの土台です。
  Exormeter さんの celio edition のフォークです。
  Mozilla Public License 2.0 です。
- **Godot Engine** 4.4 — 3D カートリッジメニューに使っています。
  MIT License です。
- **geon さん — [Game Boy cartridge labels](https://github.com/geon/gameboy-cartridge-labels)** — 実物のカートリッジのラベルの画像です。
  カートリッジを表示するときに geon さんのサイトから取ってきます。
  geon さんの Gb Cart Serial Db も、第2世代のゲームを見分けるためのカートリッジの製品コードに使っています。
- **libretro-thumbnails** — ボックスアートの画像集です。
- **libretro-database** — No-Intro の DAT・型番の表・チート集です。
- **No-Intro** — ROM を見分けるための DAT のデータです。
  libretro-database を通して使わせてもらっています。
- **Bulbapedia・Glitch City Wiki・yPokeStats** — ポケモン対応機能の参照データ（文字コード・データ構造・アドレスとチェックサムの表）です。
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
- **Google Play services（play-services-auth）** — Google ドライブのクラウド同期のための Google サインインと認証に使っています。
- **Android Frame Pacing（Swappy）** — 画面の切り替わりに合わせるために使っています。
  Android のゲーム用 SDK の一部です。
