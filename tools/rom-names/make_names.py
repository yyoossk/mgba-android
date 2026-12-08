#!/usr/bin/env python3
"""
ROM を見分けるための索引（app/src/main/assets/rom_names.json）を作る。
  使い方：python3 make_names.py <出力> <GB の DAT> <GBC の DAT> <GBA の DAT> [GBA の serial DAT]
  DAT は libretro-database の metadat/no-intro（ROM の CRC32 → No-Intro の正しい名前）。
  アプリはこれで、ファイル名が何でも（日本語・短い名前でも）どのソフトか分かり、
  ボックスアート（libretro の画像）とラベルを正しい名前で探せる。
  GBA は serial の DAT から「ヘッダーのゲームコード（例 BPEJ）→ 名前」も作る（改造した ROM でもコードは残るため）。
"""
import json
import re
import sys


def games(path):
    with open(path, encoding="utf-8", errors="replace") as f:
        text = f.read()
    for m in re.finditer(r'game\s*\((.*?)\n\)', text, re.S):
        body = m.group(1)
        name = re.search(r'\bname\s+"([^"]*)"', body)
        crc = re.search(r'\bcrc\s+([0-9A-Fa-f]{8})', body)
        ser = re.search(r'\bserial\s+"([^"]*)"', body)
        yield (name.group(1) if name else ""), (crc.group(1).upper() if crc else ""), (ser.group(1) if ser else "")


def main(dst, gb, gbc, gba, gba_serial=None):
    names = []
    name_idx = {}
    crc = {}

    def idx(n):
        if n not in name_idx:
            name_idx[n] = len(names)
            names.append(n)
        return name_idx[n]

    for plat, path in ((2, gb), (1, gbc), (0, gba)):
        for n, c, _ in games(path):
            if n and c:
                crc[c] = [plat, idx(n)]
    code = {}
    if gba_serial:
        for n, c, s in games(gba_serial):
            # serial は AGB-BPEJ-JPN のような形。4 文字のゲームコードを取り出す
            m = re.search(r'\b([A-Z0-9]{4})\b', s.replace("AGB-", "").split("-")[0] if s else "")
            k = m.group(1) if m else None
            if not k:
                continue
            nm = None
            if c and c in crc:
                nm = names[crc[c][1]]
            elif n:
                nm = n
            if nm:
                code.setdefault(k, idx(nm))
    out = {"v": 1, "source": "libretro-database (No-Intro)", "names": names,
           "crc": dict(sorted(crc.items())), "code": dict(sorted(code.items()))}
    with open(dst, "w", encoding="utf-8") as f:
        json.dump(out, f, ensure_ascii=False, separators=(",", ":"))
    print("names:", len(names), "crc:", len(crc), "code:", len(code))


if __name__ == "__main__":
    main(*sys.argv[1:])
