# ゲーム画像集（ScreenScraper から）

mGBA for Android（https://github.com/yyoossk/mgba-android ）がゲーム一覧の画像に使う画像集です。
GitHub Actions（mgba-android の `.github/workflows/ss-media.yml`）が毎日自動で増やします。

## 中身

| 場所 | 内容 |
|---|---|
| `index.json` | アプリが使う索引。`crc`（ROM の CRC32 → ゲーム番号）、`names`（No-Intro の名前 → ゲーム番号）、`games`（ゲーム番号 → 名前と画像の一覧） |
| `media/<ゲーム番号>/<種類>_<地域>.webp` | 画像。例：`media/3045/box-2D_jp.webp` |
| `db/state.json` | 集める仕組みの記録（どこまで調べたか） |

種類の例：`box-2D`（箱・表）、`box-2D-back`（箱・裏）、`box-2D-side`（箱・横）、`box-3D`（箱・立体）、`support-2D`（カートリッジ）、`sstitle`（タイトル画面）、`ss`（ゲーム画面）、`wheel`（ロゴ）、`mixrbv1` / `mixrbv2`（組み合わせ画像）、`fanart` など。
地域の例：`jp` `us` `eu` `wor`（全世界）`ss`（ScreenScraper の標準）`kr` `fr` `de` など。

アプリからは次の形で読みます：

```
https://raw.githubusercontent.com/<持ち主>/<このリポジトリ>/main/media/<ゲーム番号>/<ファイル名>
```

## 出典とライセンス

画像と情報は [ScreenScraper](https://www.screenscraper.fr/) のものです（CC BY-NC-SA 4.0）。
詳しくは [LICENSE.md](LICENSE.md) を見てください。営利目的には使えません。
