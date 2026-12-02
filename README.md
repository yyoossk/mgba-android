# mGBA for Android

[mGBA](https://mgba.io/)（0.10.5）のエミュレーション部分をそのまま使った Android アプリです。
ゲームボーイアドバンス / ゲームボーイ / ゲームボーイカラーのソフトが動きます。

## できること

**遊ぶ**
- GBA / GB / GBC。ROM の取り込み（zip・7z・gz の中の ROM も可）、ROM フォルダの自動読み込み（コピーしない）
- 電池セーブ（自動バックアップ 10 世代）、ステートセーブ 6 スロット＋終了時の自動セーブと「続きから」
- パッチ（.ips / .ups / .bps）を複数、順番に自動で当てる（セーブは元の ROM と別）
- チート（プロアクションリプレイ・コードブレイカー・GameShark・ゲームジニー、.cheats / .cht 読み込み）
- 巻き戻し（約 30 秒）、早送り（2〜8 倍）、メモリ検索・書き換え・固定

**互換性**
- セーブの種類（SRAM / Flash 64K・128K / EEPROM）と時計（RTC）の強制、時計のずれ
- GB の機種（GB / ポケット / GBC / SGB / SGB2 / GBA）、SGB の枠、モノクロの色付け・パレット
- GBA / GB / GBC / SGB の BIOS、BIOS の起動画面
- 振動・傾き・回転・太陽センサー（スマホのセンサー）、カードeリーダー、バトルチップゲート、ポケットカメラ（スマホのカメラ）
- GBA の高音質ミキサー、前フレーム合成、液晶の色の再現、ゲームボーイプレーヤー
- 電池セーブの読み込み・書き出し（.sav / .srm / .dsv など）
- mGBA 開発版（master）で動く「mGBA 開発版」アプリも同時に作る

**通信ケーブル**
- 1 台で 2 本つないで遊ぶ（左右に 2 画面。「1P⇄2P」で操作を切り替え。同じゲームなら 2P は別セーブ）
- 通信プレイ（ROM を長押し →「通信プレイ」）：つなぎ方は 5 通り
  - 同じ Wi-Fi（TCP・UDP）／インターネット（中継サーバー `tools/relay_server.py` ＋部屋番号）／Wi-Fi Direct（ルーター不要）／Bluetooth
- GB / GBC：シリアル通信（2 人）。子の準備ができた値を先に送っておく「先回り」で待ち時間を減らす
- GBA：マルチプレイモード（4 人まで）、ノーマルモード（8 / 32 ビット。1 台で 2 本つなぐときも対応）
- 開発版アプリも Wi-Fi の通信プレイに対応（1 台で 2 本つなぐのは安定版のみ）

中継サーバーの動かし方：`python3 tools/relay_server.py 7777`（Python 3.8 以上。ルーターで TCP 7777 番を開ける）

**遅延・速さ**
- ランアヘッド（1〜2 フレーム）、音の低遅延モード（独占モード・バッファ最小）
- 音に合わせてフレームを進める（音の途切れなし）、自動フレームスキップ、省電力モード
- タッチ・ゲームパッドのバッファなし入力、60Hz の倍数への切り替え、可変リフレッシュレートへの対応
- 高性能コアで動かす、Performance Hint、持続パフォーマンス、速さと遅延の表示
- 画質：ドット / くっきり / なめらか（OpenGL ES）、整数倍拡大

**操作**
- タッチパッド（縦横・同時押し・連射ボタン・巻き戻しボタン）
- ゲームパッド・キーボードの割り当て画面、スティックの遊び、アナログトリガー

## 仕組み

| 部分 | 中身 |
|---|---|
| `external/mgba` | mGBA 本体（git サブモジュール、タグ 0.10.5） |
| `external/mgba-dev` | mGBA 開発版（master。開発版アプリ用） |
| `app/src/main/cpp/mgba_jni.c` | mGBA を動かすネイティブ部。映像は ANativeWindow、音は AAudio、専用スレッドで実時間に合わせて進める |
| `app/src/main/java/.../MainActivity.kt` | ROM 一覧・取り込み・パッチ・BIOS |
| `app/src/main/java/.../EmulatorActivity.kt` | プレイ画面・メニュー・ステートセーブ・ゲームパッド入力 |
| `app/src/main/java/.../GamepadView.kt` | タッチ操作パッド |
| `app/src/main/java/.../RomStore.kt` | ROM・セーブ・ステート・パッチの置き場所 |

## ビルド

GitHub Actions の「Build mGBA APK」を手動で実行すると、
共通ビルド環境（yyoossk/android-build-env）で APK を作り、リリースに APK 単体とソース zip を添付します。

手元でビルドする場合:

```
git clone --recursive https://github.com/yyoossk/mgba-android
```

を Android Studio で開いてください（NDK 27.0.12077973、CMake 3.22.1）。

## キー割り当て（ゲームパッド・キーボード）

| GBA | ゲームパッド | キーボード |
|---|---|---|
| A | A / Y | X / Enter |
| B | B / X | Z |
| L / R | L1 / R1 | A / S |
| START / SELECT | START / SELECT | Space / Backspace |
| 早送り | R2 | Tab |
| メニュー | MODE（ホーム） | Menu |

## ライセンス

mGBA は Mozilla Public License 2.0 です（`external/mgba/LICENSE`）。
