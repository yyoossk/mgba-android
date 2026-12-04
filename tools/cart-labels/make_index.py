#!/usr/bin/env python3
"""
geon さんの Game Boy labels（https://github.com/geon/gameboy-cartridge-labels ）の index.json（約 11MB）から、
アプリで使う小さい索引（型番 → ラベル画像・ゲーム名）を作る。
  使い方：python3 make_index.py <index.json> <出力 cart_labels.json>
"""
import json
import sys


def main(src, dst):
    with open(src, encoding="utf-8") as f:
        prints = json.load(f)["prints"]
    best = {}
    for key, v in prints.items():
        img = v.get("image")
        serial = v.get("serial") or ""
        if not img or serial.count("-") < 1:
            continue
        parts = serial.split("-")
        release = v.get("release") or "-".join(parts[:2])
        region = parts[2] if len(parts) >= 3 and parts[2].isalpha() else ""
        size = v.get("size") or [0, 0]
        # 同じ型番・地域に何枚もあるときは、印（tag）の無いもの・大きいものを選ぶ
        score = (0 if v.get("tag") else 1, size[0] * size[1])
        k = (release, region)
        if k not in best or score > best[k][0]:
            best[k] = (score, {"r": release, "g": region, "t": v.get("title") or "", "i": img})
    labels = [b[1] for b in sorted(best.values(), key=lambda b: (b[1]["r"], b[1]["g"]))]
    out = {
        "v": 1,
        "source": "Game Boy labels by geon - https://github.com/geon/gameboy-cartridge-labels",
        "base": "https://geon.github.io/gameboy-cartridge-labels/",
        "labels": labels,
    }
    with open(dst, "w", encoding="utf-8") as f:
        json.dump(out, f, ensure_ascii=False, separators=(",", ":"))
    print("labels:", len(labels))


if __name__ == "__main__":
    main(sys.argv[1], sys.argv[2])
