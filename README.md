# mGBA for Android

[mGBA](https://mgba.io/)（0.10.5）のエミュレーション部分をそのまま使った Android アプリです。
ゲームボーイアドバンス / ゲームボーイ / ゲームボーイカラーのソフトが動きます。

## できること

**遊ぶ**
- GBA / GB / GBC。ROM の取り込み（zip・7z・gz の中の ROM も可）、ROM フォルダの自動読み込み（コピーしない）
- 電池セーブ（自動バックアップ 10 世代）、ステートセーブ 6 スロット＋終了時の自動セーブと「続きから」
- パッチ（.ips / .ups / .bps / .xdelta / .aps / .ppf / .rup）を複数、順番に自動で当てる（セーブは元の ROM と別）。ROM と同じ名前のパッチも自動で当てる。ヘッダーのチェックサム直し
- ステートのファイル書き出し・読み込み、画面写真・録画（MP4・音つき）の保存、操作の記録・再生
- タイル・スプライト・パレット・IO レジスタのビューアー、メモリ検索の結果からチートを作る、チートのデータベース（libretro の .cht）から探す
- チート（プロアクションリプレイ・コードブレイカー・GameShark・ゲームジニー、.cheats / .cht 読み込み）
- 巻き戻し（約 30 秒）、早送り（2〜8 倍）、メモリ検索・書き換え・固定

**互換性**
- セーブの種類（SRAM / Flash 64K・128K / EEPROM）と時計（RTC）の強制、時計のずれ
- GB の機種（GB / ポケット / GBC / SGB / SGB2 / GBA）、SGB の枠、モノクロの色付け・パレット
- GBA / GB / GBC / SGB の BIOS、BIOS の起動画面
- 振動・傾き・回転・太陽センサー（スマホのセンサー）、カードeリーダー、バトルチップゲート、ポケットカメラ（スマホのカメラ）
- GBA の高音質ミキサー、前フレーム合成、液晶の色の再現、ゲームボーイプレーヤー
- 電池セーブの読み込み・書き出し（.sav / .srm / .dsv など）、Flash 64KB ⇔ 128KB の変換
- 時計を決めた日時・別のタイムゾーンに合わせる、mGBA の overrides.ini の取り込み
- VBA の不具合に合わせる・ROM の折り返し・待機ループの指定、ポケットプリンター（写真に保存）、Dolphin との GBA ケーブル、e-カードを写真から読み取る、ポケットカメラに画像を使う
- 音のチャンネルごとのオン・オフ、音量・高音をやわらげるフィルター、残像・液晶の格子・走査線・Scale2x
- スーパーゲームボーイの 2〜4P（ゲームパッドごとに分ける）
- mGBA 開発版（master）で動く「mGBA 開発版」アプリも同時に作る

**通信ケーブル**
- 1 台で 2 本つないで遊ぶ（左右に 2 画面。「1P⇄2P」で操作を切り替え。同じゲームなら 2P は別セーブ）
- 通信プレイ（ROM を長押し →「通信プレイ」）：つなぎ方は 5 通り
  - 同じ Wi-Fi（TCP・UDP）／インターネット（中継サーバー `tools/relay_server.py` ＋部屋番号）／Wi-Fi Direct（ルーター不要）／Bluetooth
- GB / GBC：シリアル通信（2 人）。子の準備ができた値を先に送っておく「先回り」で待ち時間を減らす
- GBA：マルチプレイモード（4 人まで）、ノーマルモード（8 / 32 ビット。1 台で 2 本つなぐときも対応）
- 開発版アプリも Wi-Fi の通信プレイに対応（1 台で 2 本つなぐのは安定版のみ）

中継サーバーの動かし方：`python3 tools/relay_server.py 7777`（Python 3.8 以上。ルーターで TCP 7777 番を開ける）

**開発・上級者向け**
- Lua スクリプト（mGBA のスクリプト機能。console・emu・callbacks など。画面に表示を重ねる）
- GDB でデバッグ（GBA。`target remote スマホのIP:2345`）
- モバイルアダプタ GB（libmobile。DNS・中継サーバーを設定して、通信対応ゲームをインターネットにつなぐ）

**遅延・速さ**
- ランアヘッド（1〜2 フレーム、2 つ目の mGBA で先読みする方式なら 1〜4 フレーム）、音の低遅延モード（独占モード・バッファ最小）
- 画面の切り替わりに合わせてフレームを進める、フレームディレイ、黒フレーム挿入、フロントバッファ描画、Swappy、音の速さの微調整（DRC）・遅延の自動調整
- 熱くなったらランアヘッドを減らす、Android のゲームモード対応、入力の遅延の表示
- フォルダの ROM をコピーせずに直接読む
- 音に合わせてフレームを進める（音の途切れなし）、自動フレームスキップ、省電力モード
- タッチ・ゲームパッドのバッファなし入力、60Hz の倍数への切り替え、可変リフレッシュレートへの対応
- 高性能コアで動かす、Performance Hint、持続パフォーマンス、速さと遅延の表示
- 画質：ドット / くっきり / なめらか（OpenGL ES）、整数倍拡大

**操作**
- タッチパッド（縦横・同時押し・連射ボタン・巻き戻しボタン）
- ゲームパッド・キーボードの割り当て画面、スティックの遊び、アナログトリガー
- くっきりした振動（Android 11 以降）、振動カートリッジの強さ

※ GBA のワイヤレスアダプタ・GBC の赤外線通信は、mGBA 本体に仕組みがなく、通信の中身も一部しか分かっていないため対応していません。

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
Lua は MIT License（`external/lua`）、libmobile は LGPL-3.0（`external/libmobile`。ソースはこのリポジトリに含まれ、差し替えて組み直せます）です。
