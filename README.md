# mGBA for Android

[mGBA](https://mgba.io/)（0.10.5）のエミュレーション部分をそのまま使った Android アプリです。
ゲームボーイアドバンス / ゲームボーイ / ゲームボーイカラーのソフトが動きます。

## できること

- ROM の取り込み（.gba / .gb / .gbc、zip の中の ROM も可、複数まとめて可）
- ファイルマネージャーから ROM / zip を「開く」で直接起動
- 電池セーブ（自動）とステートセーブ（6 スロット、画面写真つき）
- ROM ごとにパッチ（.ips / .ups / .bps）を設定 → 起動時に自動で当てる（セーブは元の ROM と別）
- 早送り（2〜8 倍）
- タッチ操作パッド（複数の指で同時押し、縦画面・横画面どちらも）と、Bluetooth / USB ゲームパッド・キーボード
- GBA BIOS（gba_bios.bin）の設定（なくても動きます）
- 整数倍拡大、タッチパッドの表示切替・濃さの変更、音のオン・オフ

## 仕組み

| 部分 | 中身 |
|---|---|
| `external/mgba` | mGBA 本体（git サブモジュール、タグ 0.10.5） |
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
