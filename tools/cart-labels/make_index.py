#!/usr/bin/env python3
"""
geon さんの Game Boy labels（https://github.com/geon/gameboy-cartridge-labels ）の index.json（約 11MB）から、
アプリで使う小さい索引（型番 → ラベル画像・ゲーム名）を作る。
  使い方：python3 make_index.py <index.json> <出力 cart_labels.json> [libretro-database の metadat/serial の DAT ...]

  serial の DAT（ROM の CRC32 → 型番）を渡すと、CRC32 → ラベルの表も作る。
  アプリは ROM の CRC32 から、どのソフトか（＝どのラベルか）をすぐ引ける。
"""
import json
import re
import sys


REGION_TAGS = {"japan": "JPN", "usa": "USA", "europe": "EUR", "germany": "NOE", "france": "FAH", "spain": "ESP",
               "italy": "ITA", "uk": "UKV", "australia": "AUS", "korea": "KOR", "china": "CHN"}


def read_serials(paths):
    """libretro-database の metadat/serial の DAT：(CRC32, 型番, No-Intro の名前)"""
    out = []
    for p in paths:
        with open(p, encoding="utf-8", errors="replace") as f:
            text = f.read()
        for m in re.finditer(r'game\s*\((.*?)\n\)', text, re.S):
            body = m.group(1)
            crc = re.search(r'\bcrc\s+([0-9A-Fa-f]{8})', body)
            ser = re.search(r'\bserial\s+"([^"]*)"', body)
            name = re.search(r'\bcomment\s+"([^"]*)"', body)
            if crc and ser:
                out.append((crc.group(1).upper(), ser.group(1), name.group(1) if name else ""))
    return out


def regions_for(serial, name):
    """その ROM に合うラベルの地域の順番"""
    order = []
    parts = serial.replace(" ", "-").split("-")
    if len(parts) >= 3 and parts[2].isalpha():
        order.append(parts[2].upper())
    for tag in re.findall(r"\(([^)]*)\)", name):
        for t in tag.split(","):
            r = REGION_TAGS.get(t.strip().lower())
            if r and r not in order:
                order.append(r)
    for r in ("JPN", "USA", "EUR", ""):
        if r not in order:
            order.append(r)
    return order


def main(src, dst, serial_paths=()):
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
    # CRC32 → ラベル（何番目か）
    by_release = {}
    for i, l in enumerate(labels):
        by_release.setdefault(l["r"], []).append(i)
    crc_map = {}
    for crc, serial, name in read_serials(serial_paths):
        parts = serial.replace(" ", "-").split("-")
        if len(parts) < 2:
            continue
        cands = ["-".join(parts[:2])] + [p + "-" + parts[1] for p in ("DMG", "CGB", "AGB") if p != parts[0]]
        idxs = next((by_release[c] for c in cands if c in by_release), None)
        if not idxs:
            continue
        order = regions_for(serial, name)
        idxs = sorted(idxs, key=lambda i: order.index(labels[i]["g"]) if labels[i]["g"] in order else 99)
        crc_map[crc] = idxs[0]
    out = {
        "v": 1,
        "source": "Game Boy labels by geon - https://github.com/geon/gameboy-cartridge-labels",
        "base": "https://geon.github.io/gameboy-cartridge-labels/",
        "labels": labels,
        "crc": dict(sorted(crc_map.items())),
    }
    with open(dst, "w", encoding="utf-8") as f:
        json.dump(out, f, ensure_ascii=False, separators=(",", ":"))
    print("labels:", len(labels), "crc:", len(crc_map))


if __name__ == "__main__":
    main(sys.argv[1], sys.argv[2], sys.argv[3:])
