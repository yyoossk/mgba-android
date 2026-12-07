#!/usr/bin/env python3
"""本物の3Dでカートリッジ棚を描く。
各カートリッジは、表の写真の輪郭から押し出した立体プリズム
（表の面・裏の面・側面が最初から存在する）。2Dの貼り合わせはしない。
透視投影＋テクスチャマッピング＋Zバッファのソフトウェアレンダラ。
"""
import json, math, os
import numpy as np
from PIL import Image, ImageDraw, ImageFont
from scipy import ndimage as ndi

A = "/home/hatch/workspace/cart3d/src2/cart_handoff_1796368636/assets/carts"
meta = json.load(open(f"{A}/carts.json"))
FONT = "/usr/share/fonts/opentype/noto/NotoSansCJK-Bold.ttc"
if not os.path.exists(FONT):
    FONT = "/usr/share/fonts/opentype/noto/NotoSerifCJK-Bold.ttc"

TITLES = {
 "gb_gray": "テトリス", "gb_black": "ポケモンカードGB", "gb_clear": "夢をみる島DX",
 "gb_red": "ポケットモンスター 赤", "gb_blue": "ポケットモンスター 青", "gb_yellow": "ピカチュウ",
 "gb_gold": "ポケットモンスター 金", "gb_silver": "ポケットモンスター 銀", "gb_white": "たまごっち",
 "gb_crystal": "ポケットモンスター クリスタル", "gb_dq3": "ドラゴンクエストIII", "gb_clear_pink": "ピンク", "gb_clear_blue": "クリアブルー", "gb_clear_purple": "クリアパープル",
 "gb_rumble": "ポケモンピンボール", "gb_rumble_yellow": "ポケモンピンボール", "gb_gray_blue": "ポケットモンスター 金", "gb_blue_gray": "ポケットモンスター 銀", "gb_tilt_pink": "コロコロカービィ", "gb_tilt_dark": "コマンドマスター",
 "gb_huc3": "ロボットポンコッツ", "gb_tama5": "たまごっち オスっちとメスっち", "gb_cheechai": "ちっちゃいエイリアン",
 "gb_camera_red": "ポケットカメラ", "gb_camera_yellow": "ポケットカメラ", "gb_camera_green": "ポケットカメラ",
 "gb_camera_blue": "ポケットカメラ", "gb_camera_clearpurple": "ポケットカメラ", "gb_camera_purple": "ポケットカメラ", "gb_camera_gold": "ポケットカメラ",
 "gba_gray": "マリオカートアドバンス", "gba_blue": "ブルームーン", "gba_brown": "ブラウン", "gba_clear": "クリア",
 "gba_emerald": "エメラルド", "gba_firered": "ファイアレッド", "gba_leafgreen": "リーフグリーン",
 "gba_lgray": "GBAビデオ", "gba_mgray": "クラシックNES", "gba_red": "レッドサン", "gba_ruby": "ルビー",
 "gba_sapphire": "サファイア", "gba_yellow": "イエロー",
 "gba_famicom": "ファミコンミニ", "gba_famicom_disk": "ファミコンミニ ディスクシステム",
 "gba_gyro_smoke": "まわるメイドインワリオ",
 "gba_gyro_white": "まわるメイドインワリオ", "gba_tilt": "ヨッシーの万有引力",
 "gba_drill": "スクリューブレイカー",
}
ORDER = ["gb_gray", "gb_black", "gb_clear", "gb_red", "gb_blue", "gb_yellow", "gb_gold", "gb_silver", "gb_white",
 "gb_crystal", "gb_clear_pink", "gb_clear_blue", "gb_clear_purple", "gb_rumble", "gb_rumble_yellow", "gb_gray_blue", "gb_blue_gray", "gb_tilt_pink", "gb_tilt_dark",
 "gb_huc3", "gb_tama5", "gb_cheechai", "gb_camera_red", "gb_camera_yellow", "gb_camera_green", "gb_camera_blue",
 "gb_camera_clearpurple", "gb_camera_purple", "gb_camera_gold",
 "gba_gray", "gba_mgray", "gba_lgray", "gba_clear", "gba_ruby", "gba_sapphire", "gba_emerald", "gba_firered",
 "gba_leafgreen", "gba_blue", "gba_red", "gba_yellow", "gba_brown",
 "gba_gyro_smoke", "gba_gyro_white", "gba_tilt"]

# 実物の厚み (mm)。出典：Wikipedia "Game Boy Game Pak"（GB 7.5 / GBC 9 / GBA 6–9）、
# ConsoleMods のノギス実測（GB 7.5 / GBC 9 / GBA 9）、ASCII の GBA 公式仕様（厚さ 9.5）。
# 特殊カートリッジは最大厚。電池カバーやレンズ等の膨らみは thick_at で部位ごとに変える
# 厚みの根拠（2026-12-05 再調査）：Wikipedia「Game Boy Game Pak」現行版の寸法は
# 初代・カラー・アドバンスとも 7.5mm。これがシェル本体の厚み。
# ノギス実測の 9mm（ConsoleMods 等）は縁の出っ張りやドーム部での最大値で、
# 本体全体の厚みではない。前回はその最大値を本体全体に使ったため太くなった。
# 本体は全て 7.5mm とし、膨らみのある部位だけ thick_at で厚くする。
def thick_mm(cid):
    """最大厚 mm（書き出し確認用）。本体は全て 7.5mm、膨らみのある特殊カートリッジだけ大きい"""
    if cid in ("gb_rumble", "gb_rumble_yellow"):
        return 13.5
    if cid.startswith("gb_camera"):
        return 15.0
    if cid in ("gba_gyro_smoke", "gba_gyro_white"):
        return 15.0
    if cid == "gba_clear":
        return 10.0
    if cid == "gba_drill":
        return 11.0
    if cid == "gb_cheechai":
        return 13.0
    if cid == "gb_tama5":
        return 11.0
    return 7.5

def thick_at(cid, yf, xf):
    """輪郭点（高さ比 yf：0=上端、横比 xf）の厚み mm。膨らみのある部位だけ厚くする"""
    if cid in ("gb_rumble", "gb_rumble_yellow"):
        # 上部ハウジングは前面が1枚の平面（ラベル面と電池カバーはほぼ面一）で、
        # ハウジング全体が約 13.5mm 厚。本体下部は標準シェル 7.5mm。
        # ラベルの途中に段差があると近距離パースでラベルが台形に伸びる（tour61却下）
        return 13.5 if yf < 0.50 else 7.5
    if cid.startswith("gb_camera"):
        # レンズ球は球面ドーム。中心 (xf 0.491, yf 0.152)・半径 16.9mm は
        # 素材シルエットの実測 (球の幅 33.7mm、中心は本体上端に埋まる)。
        # 旧仕様 (yf<0.17 かつ 0.33<xf<0.67 の矩形で 15mm) は平坦な台地になり、
        # 段差の角が球の左右下に耳状に出て、上面が平らで凹んで見えた
        # (2026-12-06 ユーザー指摘)。球面に沿う連続な厚みに変える。
        # 中心で 15.0mm (thick_mm と一致)、縁で本体 7.5mm に滑らかに接続する
        dx = (xf - 0.491) * 57.0
        dy = (yf - 0.152) * 112.0
        r2 = (dx * dx + dy * dy) / (16.9 * 16.9)
        if r2 >= 1.0:
            return 7.5
        return 7.5 + 7.5 * float(np.sqrt(1.0 - r2))
    if cid in ("gba_gyro_smoke", "gba_gyro_white"):
        # ジャイロ収納部の上半分が厚い。本体は GBA 標準シェル 7.5mm
        return 15.0 if yf < 0.50 else 7.5
    if cid == "gba_clear":
        # ドーム帯の下端 = スカートの継ぎ目。真上写真 (gbhwdb HDR、
        # fix_boktai9) の実測で継ぎ目は輪郭比 0.370 (左殻の線 0.372)。
        # 段差は継ぎ目に合わせる (tour86 で 0.30 から変更: 0.30 では段差が
        # ドーム面の内側に出ていた)。ラベル上端 0.412 には掛けないこと
        # (tour61 の教訓)。本体は GBA 標準シェル 7.5mm
        return 10.0 if yf < 0.37 else 7.5
    if cid == "gba_drill":
        # スクリューブレイカー（AGB-021 振動カートリッジ）：上部のモーター収納部だけ
        # 厚い（11.0mm は推定、公表スペックなし）。本体は GBA 標準シェル 7.5mm
        return 11.0 if yf < 0.39 else 7.5
    if cid == "gb_cheechai":
        # 黒いヒンジ帯（輪郭比 y 0.298–0.514）は蓋の回転軸を収めるバレルで、
        # 頭部・下部本体より前に張り出す。実物写真（メルカリ写真＝やや上から、
        # realref/special/cheechai.jpg＝やや左上から）で、帯の左端の丸みと
        # 帯が下部本体に落とす影から、本体 7.5mm に対して帯は 13.0mm と見積もる
        # （公表スペックなし。ランブルの 13.5mm と同級でやや控えめにした推定）
        return 13.0 if 0.298 <= yf < 0.514 else 7.5
    if cid == "gb_tama5":
        # たまごっち（TAMA5）：上部ハウジングに CR2016 電池と圧電スピーカーを
        # 収めるため、肩の段差（輪郭比 y≈0.35、幅が広がる位置）より上は厚い。
        # 実物内部写真（gbhwdb 3615Retro の追加写真）で電池室とスピーカーが
        # 上部ハウジング内に収まることを確認。公表スペックは無いため 11.0mm は
        # 推定（ドリルのモーター部 11.0 と同級に置く）。前面はランブルと同じく
        # 1枚の平面。ラベル上端（yf 0.377）には掛けないこと
        return 11.0 if yf < 0.35 else 7.5
    return 7.5

def wrap(d, title, f, maxw):
    lines, cur = [], ""
    for ch in title:
        if cur and d.textlength(cur + ch, font=f) > maxw:
            lines.append(cur); cur = ch
        else: cur += ch
    if cur: lines.append(cur)
    return lines

def label_art(title, ratio):
    w = 600; h = max(1, int(w / ratio))
    grad = np.zeros((h, w, 3), np.uint8)
    top = np.array([0x3A, 0x35, 0x70]); bot = np.array([0x17, 0x15, 0x2E])
    for y in range(h):
        grad[y, :, :] = (top + (bot - top) * (y / max(1, h - 1))).astype(np.uint8)
    im = Image.fromarray(grad, "RGB").convert("RGBA")
    d = ImageDraw.Draw(im)
    size = 56
    while size > 16:
        f = ImageFont.truetype(FONT, size)
        lines = wrap(d, title, f, w - 60)
        if len(lines) <= 2: break
        size -= 4
    y = (h - len(lines) * (size + 10)) / 2
    for l in lines:
        d.text(((w - d.textlength(l, font=f)) / 2, y), l, font=f, fill=(255, 255, 255, 255))
        y += size + 10
    return im

PANEL_FIX_IDS = {"gb_tilt_pink", "gb_tilt_dark", "gb_tama5", "gb_cheechai",
                 "gb_huc3", "gba_tilt", "gba_drill",
                 "gb_rumble", "gb_rumble_yellow", "gba_gyro_smoke",
                 "gb_camera_red", "gb_camera_yellow", "gb_camera_green",
                 "gb_camera_blue", "gb_camera_clearpurple", "gb_camera_purple",
                 "gb_camera_gold"}

def render_front(cid):
    body = Image.open(f"{A}/{cid}.webp").convert("RGBA")
    mask = Image.open(f"{A}/{cid}_label.png").convert("L")
    if cid in PANEL_FIX_IDS:
        # 無地アセット側の白パネル（実物のラベル位置と違う場所にある分）を
        # 周囲の殻の色で埋める。アセットファイル自体は変更しない。
        # パネル = 明るく無彩色で「平ら」な領域（クリア殻の本体は質感があるので除外できる）
        from scipy.ndimage import distance_transform_edt, uniform_filter, binary_dilation
        arr = np.array(body)
        rgb = arr[:, :, :3].astype(np.float32)
        mn = rgb.min(axis=2); mx = rgb.max(axis=2)
        cand = (mn >= 225) & ((mx - mn) <= 14) & (arr[:, :, 3] > 40)
        # パネル = マスク近傍に触れる cand の連結成分。平らさ（分散）で判定すると
        # パネルの縁の帯が境界をまたいで落ち、白い線として残る（tour62:
        # gba_tilt の下縁・tama5 のアーチ上で発生）。成分なら縁まで拾える
        _lab, _nc = ndi.label(cand)
        _near = binary_dilation(np.array(mask) >= 128, iterations=3)
        _keep = np.unique(_lab[_near & (_lab > 0)])
        panel = np.isin(_lab, _keep) if len(_keep) else np.zeros_like(cand)
        region = panel & (np.array(mask) < 128) & (arr[:, :, 3] > 40)
        if region.any() and not region.all():
            # パネル周囲の殻の代表色で埋める。パネル自体の縁の陰影（淡灰色）を
            # 拾うと白い枠として残るため、領域から16〜30px離れた輪から取る
            # （tour62: tilt_dark/huc3/tama5 で枠が淡灰色に残った）
            ring = binary_dilation(region, iterations=30) & ~binary_dilation(region, iterations=16) & (np.array(mask) < 128) & (arr[:, :, 3] > 40) & ~cand
            if not ring.any():
                ring = binary_dilation(region, iterations=14) & ~region & (np.array(mask) < 128) & (arr[:, :, 3] > 40) & ~cand
            if ring.any():
                col = np.median(arr[:, :, :3][ring], axis=0)
            else:
                shell = (arr[:, :, 3] > 40) & ~cand
                col = np.median(arr[:, :, :3][shell], axis=0)
            arr[region] = (int(col[0]), int(col[1]), int(col[2]), 255)
            # パネルの縁には色味のある明るい帯（シアン寄りの陰影など）が残り、
            # cand（無彩色）条件では拾えない。埋めた領域の近傍で殻色より
            # 際立って明るい画素は殻色にそろえる（tour62: tama5 のアーチ上）
            _lum2 = arr[:, :, :3].astype(np.float32).mean(axis=2)
            fringe = (_lum2 > float(np.mean(col)) + 60.0) & binary_dilation(region, iterations=6) & ~region & (np.array(mask) < 128) & (arr[:, :, 3] > 40)
            arr[fringe] = (int(col[0]), int(col[1]), int(col[2]), 255)
            if cid == "gb_cheechai":
                # ちっちゃいエイリアン: パネルが黒帯のゾーンとオレンジ本体の両方に
                # またがるため、ゾーンごとに殻の色で埋め直す（帯=黒、本体=オレンジ）
                ys, _xs = np.where(arr[:, :, 3] > 40)
                y0b, y1b = ys.min(), ys.max()
                yf = (np.arange(arr.shape[0])[:, None] - y0b) / max(1, (y1b - y0b))
                msk = np.array(mask) < 128
                for (lo_y, hi_y, col_y) in ((0.26, 0.43, None), (0.43, 1.0, None)):
                    zone = region & (yf >= lo_y) & (yf < hi_y)
                    if not zone.any():
                        continue
                    shellz = (arr[:, :, 3] > 40) & ~cand & msk & (yf >= lo_y) & (yf < hi_y)
                    c = np.median(arr[:, :, :3][shellz], axis=0) if shellz.any() else col
                    arr[zone] = (int(c[0]), int(c[1]), int(c[2]), 255)
            body = Image.fromarray(arr)
    q = meta[cid]["label"]
    x0 = min(q[0], q[6]); y0 = min(q[1], q[3])
    x1 = max(q[2], q[4]); y1 = max(q[5], q[7])
    import os
    # マスクの bbox は両端含みの座標。貼り付け幅を (x1-x0) にすると右端と
    # 下端の1列が貼られず、パネルの白が1pxの枠として残る（tour62で発覚）。
    # アートのサイズは bbox の画素数 (x1-x0+1) にそろえる
    _pw, _ph = int(x1) - int(x0) + 1, int(y1) - int(y0) + 1
    real_art = f"labels/real/{cid}.png"
    cam_art = f"labels/camera/{cid}.png"
    if os.environ.get("CART_REAL_LABELS") == "1" and os.path.exists(real_art):
        # 確認動画用: サーバー（geon）や実物スキャン/写真から取得した
        # 本物のラベル画像をそのまま貼る（画像自体は編集しない）
        art = Image.open(real_art).convert("RGB").resize((_pw, _ph))
    elif os.path.exists(cam_art):
        # ポケットカメラ: 色ごとに実物の名札ラベルを最初から入れる
        art = Image.open(cam_art).convert("RGB").resize((_pw, _ph))
    else:
        art = label_art(TITLES.get(cid, cid), (x1 - x0) / (y1 - y0)).resize((_pw, _ph))
    m = mask.crop((int(x0), int(y0), int(x1) + 1, int(y1) + 1)).resize(art.size)
    body.paste(art, (int(x0), int(y0)), m)
    return body

CLEAR_GB = {"gb_clear", "gb_clear_blue", "gb_clear_pink", "gb_clear_purple", "gb_crystal", "gb_camera_clearpurple", "gb_dq3", "gb_cheechai"}
CLEAR_GBA = {"gba_clear", "gba_gyro_smoke", "gba_gyro_white", "gba_ruby", "gba_sapphire", "gba_emerald", "gba_firered", "gba_leafgreen"}
CLEAR_IDS = CLEAR_GB | CLEAR_GBA

def tint_back(bp, front, clear):
    """裏写真（実物）をその色の裏に塗り替える。ネジ・くぼみ・文字は写真のまま残る"""
    a = np.array(bp).astype(np.float32)
    fa = np.array(front)
    m = fa[:, :, 3] > 40
    tc = np.median(fa[:, :, :3][m], axis=0) / 255.0
    rgb = a[:, :, :3] / 255.0
    lum = rgb.mean(axis=2)
    if clear:
        out = rgb * (0.3 + 0.7 * tc) + tc * 0.06
    else:
        opaque = a[:, :, 3] > 0
        blb = float(np.median(lum[opaque])) if opaque.any() else 0.5
        k_lo = np.clip(lum / max(blb, 1e-6), 0, 1)
        k_hi = np.clip((lum - blb) / max(1e-6, 1 - blb), 0, 1) * 0.8
        lo_rgb = tc[None, None, :] * k_lo[:, :, None]
        hi_rgb = tc[None, None, :] + (1 - tc[None, None, :]) * k_hi[:, :, None]
        out = np.where((lum <= blb)[:, :, None], lo_rgb, hi_rgb)
    a[:, :, :3] = np.clip(out, 0, 1) * 255
    return Image.fromarray(a.astype(np.uint8), "RGBA")

def render_back(cid, gba):
    """裏は実物の裏写真だけを使う（生成・捏造はしない）。
    自分の裏写真が無い色は、同じ形の実物裏写真を表の色に塗り替える"""
    bp = f"{A}/{cid}_back.webp"
    front = Image.open(f"{A}/{cid}.webp").convert("RGBA")
    if os.path.exists(bp):
        return Image.open(bp).convert("RGBA").resize(front.size, Image.LANCZOS)
    if cid == "gba_gyro_white":
        base = Image.open(f"{A}/gba_gyro_smoke_back.webp").convert("RGBA").resize(front.size, Image.LANCZOS)
        return tint_back(base, front, True)
    if cid == "gb_tilt_dark":
        base = Image.open(f"{A}/gb_tilt_pink_back.webp").convert("RGBA").resize(front.size, Image.LANCZOS)
        return tint_back(base, front, True)
    if cid in CLEAR_GB:
        bk = "gb_clear"
    elif cid in CLEAR_GBA:
        bk = "gba_clear"
    elif cid.startswith("gb_"):
        bk = "gb_gray"
    else:
        bk = "gba_gray"
    base = Image.open(f"{A}/{bk}_back.webp").convert("RGBA").resize(front.size, Image.LANCZOS)
    return base if bk == cid else tint_back(base, front, cid in CLEAR_IDS)

# ---------------- 輪郭 ----------------
# Moore近傍トレーシング（時計回り、y下向き）。方向 0=E 1=SE 2=S 3=SW 4=W 5=NW 6=N 7=NE
DIRS = [(1, 0), (1, 1), (0, 1), (-1, 1), (-1, 0), (-1, -1), (0, -1), (1, -1)]

def trace_contour(mask):
    bnd = mask & ~ndi.binary_erosion(mask)
    ys, xs = np.where(bnd)
    # 開始点：いちばん上、同じ行ならいちばん左
    i0 = int(np.lexsort((xs, ys))[0])
    sx, sy = int(xs[i0]), int(ys[i0])
    pts = [(sx, sy)]
    cx, cy = sx, sy
    back = 4  # 西から入ったものとする
    for _ in range(100000):
        # backtrackの次の方向から時計回りに探す
        found = None
        for k in range(8):
            d = (back + 1 + k) % 8
            nx, ny = cx + DIRS[d][0], cy + DIRS[d][1]
            if 0 <= ny < mask.shape[0] and 0 <= nx < mask.shape[1] and bnd[ny, nx]:
                found = (nx, ny, d)
                break
        if found is None:
            break
        nx, ny, d = found
        if (nx, ny) == (sx, sy):
            break
        pts.append((nx, ny))
        cx, cy = nx, ny
        back = (d + 4) % 8
    return pts

def dp_simplify(pts, tol):
    """Douglas-Peucker（反復版）"""
    pts = np.asarray(pts, dtype=np.float64)
    n = len(pts)
    keep = np.zeros(n, bool)
    keep[0] = keep[-1] = True
    stack = [(0, n - 1)]
    while stack:
        a, b = stack.pop()
        if b <= a + 1:
            continue
        p0, p1 = pts[a], pts[b]
        seg = p1 - p0
        L2 = float(seg @ seg)
        if L2 == 0:
            d = np.linalg.norm(pts[a + 1:b] - p0, axis=1)
        else:
            t = np.clip(((pts[a + 1:b] - p0) @ seg) / L2, 0, 1)
            proj = p0 + np.outer(t, seg)
            d = np.linalg.norm(pts[a + 1:b] - proj, axis=1)
        m = int(np.argmax(d)) + a + 1
        if d.max() > tol:
            keep[m] = True
            stack.append((a, m))
            stack.append((m, b))
    return pts[keep]

def ear_clip(poly):
    """単純多角形の耳切り三角形分割。poly: (n,2) x,y（y上向き）。三角形の頂点インデックスを返す。"""
    n = len(poly)
    area = 0.0
    for i in range(n):
        x1, y1 = poly[i]; x2, y2 = poly[(i + 1) % n]
        area += x1 * y2 - x2 * y1
    idx = list(range(n))
    if area < 0:
        idx = idx[::-1]
    def cross(o, a, b):
        return (a[0] - o[0]) * (b[1] - o[1]) - (a[1] - o[1]) * (b[0] - o[0])
    # 内包判定は全点一括（numpy）で行う。判定式・許容誤差は従来の inside と同一
    _P = np.asarray(poly, dtype=np.float64)
    def _any_inside(a, b, c, cand):
        if len(cand) == 0:
            return False
        P = _P[np.asarray(cand)]
        def sgn(P, p2, p3):
            return (P[:, 0] - p3[0]) * (p2[1] - p3[1]) - (p2[0] - p3[0]) * (P[:, 1] - p3[1])
        d1 = sgn(P, a, b); d2 = sgn(P, b, c); d3 = sgn(P, c, a)
        neg = (d1 < -1e-9) | (d2 < -1e-9) | (d3 < -1e-9)
        pos = (d1 > 1e-9) | (d2 > 1e-9) | (d3 > 1e-9)
        return bool(np.any(~(neg & pos)))
    tris = []
    guard = 0
    while len(idx) > 3 and guard < 10000:
        guard += 1
        m = len(idx)
        done = False
        for k in range(m):
            i0, i1, i2 = idx[(k - 1) % m], idx[k], idx[(k + 1) % m]
            a, b, c = poly[i0], poly[i1], poly[i2]
            if cross(a, b, c) <= 1e-9:
                continue
            cand = [j for j in idx if j not in (i0, i1, i2)]
            ear = not _any_inside(a, b, c, cand)
            if ear:
                tris.append((i0, i1, i2))
                idx.pop(k)
                done = True
                break
        if not done:
            break
    if len(idx) == 3:
        tris.append(tuple(idx))
    return tris


def _silhouette_corners(alpha):
    ys, xs = np.where(alpha)
    pts = np.stack([xs, ys], axis=1).astype(np.float64)
    tl = pts[np.argmin(pts[:, 0] + pts[:, 1])]
    br = pts[np.argmax(pts[:, 0] + pts[:, 1])]
    tr = pts[np.argmax(pts[:, 0] - pts[:, 1])]
    bl = pts[np.argmin(pts[:, 0] - pts[:, 1])]
    return np.array([tl, tr, br, bl])

def _homography(src, dst):
    A = []
    for (x, y), (u, v) in zip(src, dst):
        A.append([x, y, 1, 0, 0, 0, -u * x, -u * y])
        A.append([0, 0, 0, x, y, 1, -v * x, -v * y])
    A = np.array(A, dtype=np.float64)
    b = dst.reshape(-1).astype(np.float64)
    h = np.linalg.solve(A, b)
    return np.append(h, 1.0)

def align_back(front, back):
    """裏写真を表の輪郭に合わせる。斜めに撮られた裏写真は台形のまま表の枠に
    リサイズされていたため、裏面が斜めに見えた。四隅を表の四隅へ射影変換し、
    アルファは表と完全一致させる"""
    fa = np.asarray(front)[:, :, 3] > 40
    ba = np.asarray(back)[:, :, 3] > 40
    if not ba.any():
        return back
    fc = _silhouette_corners(fa)
    bc = _silhouette_corners(ba)
    arr = np.asarray(back).astype(np.float32)
    if np.abs(fc - bc).max() > 2.0:
        h = _homography(bc, fc)  # 裏の座標→表の座標（PILは逆向きの係数を使う）
        h_inv = _homography(fc, bc)
        warped = back.transform(front.size, Image.PERSPECTIVE, h_inv, Image.BICUBIC)
        arr = np.asarray(warped).astype(np.float32)
        hole = fa & (arr[:, :, 3] <= 40)
        if hole.any():
            ok = arr[:, :, 3] > 40
            idx = ndi.distance_transform_edt(~ok, return_indices=True)[1]
            rows, cols = idx[0].astype(np.int64), idx[1].astype(np.int64)
            filled = arr[:, :, :3][rows, cols]
            arr[:, :, :3] = np.where(hole[:, :, None], filled, arr[:, :, :3])
    arr[:, :, 3] = np.asarray(front)[:, :, 3]
    return Image.fromarray(np.clip(arr, 0, 255).astype(np.uint8), "RGBA")

# ---------------- メッシュ ----------------
TEX_MAX = 1024
# 縁の横縞除去の対象：斜め写真から作った標準GBAシェル一式（ファミコンミニ2種も同系）
GBA_STD_RIMFIX = {
    "gba_blue", "gba_brown", "gba_clear", "gba_emerald", "gba_firered",
    "gba_gray", "gba_leafgreen", "gba_lgray", "gba_mgray", "gba_red",
    "gba_ruby", "gba_sapphire", "gba_yellow",
    "gba_famicom", "gba_famicom_disk",
}

class CartMesh:
    def __init__(self, cid):
        self.cid = cid
        gba = cid.startswith("gba")
        front = render_front(cid)
        back = render_back(cid, gba)
        # テクスチャは 1024px までに縮小（旧 448 ではアルファ縁と輪郭が荒く、
        # ドーム弧・角丸が階段状に見えた。tour81 でのユーザー指摘）
        sc = min(1.0, TEX_MAX / max(front.width, front.height))
        fw, fh = max(2, int(front.width * sc)), max(2, int(front.height * sc))
        # 解像度変更に合わせ、テクスチャ画素単位の帯幅・侵食回数を旧448基準の
        # mm 換算のまま保つための倍率
        _sc_old = min(1.0, 448 / max(front.width, front.height))
        ks = sc / _sc_old if _sc_old > 0 else 1.0
        def _k(v):
            return max(1, int(round(v * ks)))
        front = front.resize((fw, fh), Image.LANCZOS)
        back = back.resize((fw, fh), Image.LANCZOS)
        # 表テクスチャの縁も塗り直す：色替えしたカートリッジ（青・赤・茶）では縁に
        # 元写真の明るい灰色が残り、斜めから見ると白い縦線になるため、縁の帯は内側の色で塗る。
        # あわせて縁のアルファを不透明にそろえ、背景との混ざりによる白線も防ぐ
        _ffa = np.asarray(front)[:, :, 3] > 40
        _farr = np.asarray(front).astype(np.float32)
        # gba_brown は旧写真素材時代に側面の帯が広く残ったため帯16/深部22に
        # 広げていたが、素材が gba_gray 由来に作り直された後は不要となり、
        # 上部の弧の溝の暗色を上帯全体へ広げて黒く潰す副作用だけが残った
        # （tour81 #15 上のくぼみが真っ黒）。標準の (8, 10) に統一する
        _rim_e, _deep_e = (_k(8), _k(10))
        _fdeep = ndi.binary_erosion(_ffa, iterations=_deep_e)
        # 塗り直しの色の採取先からラベル範囲を除外する。ラベルが輪郭に近い
        # カートリッジ（ピンボールの帯など）では、採取先がラベル色になり、
        # 縁の帯がラベル色に染まってラベルが輪郭まで広がって見える
        # （tour61/tour62 #27 #47 の「浮いた帯」の原因）
        try:
            _lmk = np.asarray(Image.open(f"{A}/{cid}_label.png").convert("L").resize((fw, fh))) > 128
            _lmk = ndi.binary_dilation(_lmk, iterations=_k(3))
            _fsrc = _fdeep & ~_lmk
            if _fsrc.sum() > 200:
                _fdeep = _fsrc
        except Exception:
            pass
        _fidx = ndi.distance_transform_edt(~_fdeep, return_indices=True)[1]
        _fr, _fc = _fidx[0].astype(np.int64), _fidx[1].astype(np.int64)
        _fband = _ffa & ~ndi.binary_erosion(_ffa, iterations=_rim_e)
        # 帯の色を最寄りの深部「1画素」から取ると、その画素の粒・陰影が柱状に
        # 引き写され、帯に縦肋が出る（gb_tama5 のアーチ上で顕著: 肋の残差
        # std 4.9→10.5、最大41 輝度段）。採取元を平滑化した色場に変え、
        # 縁の色合わせ（背景フリンジ防止）の目的は保ったまま肋を消す
        _fsmooth = np.stack([ndi.gaussian_filter(_farr[:, :, c], 2.0) for c in range(3)], axis=2)
        _farr[:, :, :3] = np.where(_fband[:, :, None], _fsmooth[:, :, :3][_fr, _fc], _farr[:, :, :3])
        # 標準GBAカートリッジ（斜め写真由来）は縁の帯に写真の側面・底面の横縞が残り、
        # 側面表示で白い部分に見える。縁30px以内の帯だけ、縦方向メディアンから
        # 大きく外れる画素（横縞の外れ値）をメディアン色に置き換える。
        # GBA前面の肋は縦方向なので縦メディアンでは消えない（2026-12-05 #14/#15指摘）。
        if cid in GBA_STD_RIMFIX:
            # gba_brown の横縞対策 (41行/閾値10/帯40) も旧写真素材時代のもの。
            # 現素材では上帯の陰影まで外れ値として潰すため標準値に統一する
            _mw, _th, _bd = (_k(13) | 1, 16, _k(30))
            _dist = ndi.distance_transform_edt(_ffa)
            _band2 = _ffa & (_dist < _bd)
            if _band2.any():
                _med = np.stack([ndi.median_filter(_farr[:, :, c], size=(_mw, 1), mode="nearest") for c in range(3)], axis=2)
                _lum = _farr[:, :, :3].mean(axis=2)
                _mlum = _med.mean(axis=2)
                _outl = _band2 & (np.abs(_lum - _mlum) > _th)
                _farr[:, :, :3] = np.where(_outl[:, :, None], _med, _farr[:, :, :3])
        # #14 gba_blue / #15 gba_brown の下端の帯は素材スキャン・写真由来の別物
        # （青＝紺色の縦筋帯、茶＝黒い端子帯）で、前面の殻色と違う帯が下側に
        # 斜めに入って見える（半透明ポケモン4点には無い型。ユーザー指摘）。
        # ▽の下端より下・帯より上の実測の境目（青 0.912h / 茶 0.920h）から
        # 下は、境目の直上の殻色（列ごとの中央値）を緩い陰影付きで延長し、
        # 下側を前面の殻色で水平にそろえる
        if cid in ("gba_blue", "gba_brown"):
            _y0 = int(fh * (0.912 if cid == "gba_blue" else 0.920))
            _al4 = _farr[:, :, 3] > 40
            _strip = _al4[_y0 - _k(9):_y0]
            _sarr = _farr[_y0 - _k(9):_y0]
            _fill = np.zeros((fw, 3), dtype=np.float32)
            _glob = np.median(_sarr[_strip], axis=0)[:3]
            # 採取帯には▽の先端の陰影が入る列があり、その列だけ暗い色を拾うと
            # ▽の下に縦の染みとして延長されてしまう。帯全体の明るさに対して
            # はっきり暗い画素（▽の陰影）は採取から除く
            _slum = _sarr[:, :, :3].mean(axis=2)
            _glum = float(np.median(_slum[_strip]))
            for _x in range(fw):
                _ok = _strip[:, _x] & (_slum[:, _x] >= _glum * 0.95)
                _sp = _sarr[:, _x][_ok]
                _fill[_x] = np.median(_sp, axis=0)[:3] if len(_sp) else _glob
            _nb = fh - _y0
            _grad = 1.0 - 0.14 * (np.arange(_nb, dtype=np.float32) / max(1, _nb - 1))
            _farr[_y0:, :, :3] = (_fill[None, :, :] * _grad[:, None, None]).astype(np.float32)
            if cid == "gba_blue":
                # 青は右下角が斜めに切れている（下端プロファイルが右側だけ
                # 浅く長く上がる）。輪郭は左右対称の金型なので、右側の下端を
                # 左側の鏡像まで殻色で埋めて水平にそろえる
                _al5 = _farr[:, :, 3] > 40
                _xs5 = np.nonzero(_al5.any(axis=0))[0]
                _xa, _xb = int(_xs5.min()), int(_xs5.max())
                _bot5 = np.full(fw, -1)
                for _x in range(fw):
                    _col5 = np.nonzero(_al5[:, _x])[0]
                    if len(_col5):
                        _bot5[_x] = int(_col5.max())
                for _x in range(int(fw * 0.60), fw):
                    _xm = _xa + _xb - _x
                    if 0 <= _xm < fw and _bot5[_x] >= 0 and _bot5[_xm] > _bot5[_x] + 3:
                        _tgt = int(_bot5[_xm])
                        _farr[_bot5[_x] + 1:_tgt + 1, _x, :3] = _farr[_bot5[_x] + 1:_tgt + 1, _xm, :3]
                        _farr[_bot5[_x] + 1:_tgt + 1, _x, 3] = 255.0
        # アルファは二値化しない。素材側で作ったアンチエイリアス付きの縁
        # (±1.2px のフォールオフ) をそのまま残す。二値化すると輪郭が
        # 階段状に戻る (tour83 でのユーザー指摘: 形ではなく輪郭のギザギザ)
        front = Image.fromarray(np.clip(_farr, 0, 255).astype(np.uint8), "RGBA")
        # 裏の輪郭は表と完全一致させる。裏写真の輪郭は表より内側にあり、
        # その間の帯は写真の背景（白）や角の影（黒）を拾って染みになるため、
        # 裏写真の輪郭を10px内側に縮めた範囲の外側は、内側の色で塗り直す
        _fa = np.asarray(front)[:, :, 3] > 40
        _ba0 = np.asarray(back)[:, :, 3] > 40
        _arr = np.asarray(back).astype(np.float32)
        _deep = ndi.binary_erosion(_ba0, iterations=_k(12))
        _idx = ndi.distance_transform_edt(~_deep, return_indices=True)[1]
        _r, _c = _idx[0].astype(np.int64), _idx[1].astype(np.int64)
        _band = _fa & ~ndi.binary_erosion(_ba0, iterations=_k(10))
        _arr[:, :, :3] = np.where(_band[:, :, None], _arr[:, :, :3][_r, _c], _arr[:, :, :3])
        _arr[:, :, 3] = np.asarray(front)[:, :, 3]
        # 裏テクスチャは全面不透明にする。角でアルファが捨てられると
        # 裏側の暗い面が透けて黒い染みになるため、透明部分は近い色で埋める
        _opaque = _arr[:, :, 3] > 40
        if not _opaque.all():
            _idx2 = ndi.distance_transform_edt(~_opaque, return_indices=True)[1]
            _r2, _c2 = _idx2[0].astype(np.int64), _idx2[1].astype(np.int64)
            _arr[:, :, :3] = np.where(_opaque[:, :, None], _arr[:, :, :3], _arr[:, :, :3][_r2, _c2])
            _arr[:, :, 3] = 255.0
        back = Image.fromarray(np.clip(_arr, 0, 255).astype(np.uint8), "RGBA")
        self.tex_f = np.asarray(front).astype(np.float32)
        self.tex_b = np.asarray(back).astype(np.float32)
        self.tw, self.th = fw, fh
        wmm, hmm = meta[cid]["mm"]
        self.wmm, self.hmm = float(wmm), float(hmm)
        t = thick_mm(cid)
        self.t = t
        # 輪郭（表のアルファから）。素材の縁はアンチエイリアス付きなので、
        # 閾値を低く取って輪郭をフォールオフの外側 (50%点から約1px外) に置き、
        # 実際に見える縁がテクスチャの滑らかなフォールオフ側になるようにする
        alpha = np.asarray(front)[:, :, 3] > 10
        lab, ncomp = ndi.label(alpha)
        if ncomp > 1:
            sizes = ndi.sum(alpha, lab, range(1, ncomp + 1))
            alpha = lab == (int(np.argmax(sizes)) + 1)
        pts = trace_contour(alpha)
        if len(pts) < 8:
            raise RuntimeError(f"{cid}: contour failed ({len(pts)})")
        # トレースは画素境界の階段なので、そのまま DP で間引くと頂点が画素格子に
        # 残り、弧や角丸が階段状になる。閉ループのガウス平滑（σ=1px、形状の
        # 収縮は R=20px の角でも 0.03px 以下）で階段を消してから、細かい
        # 許容誤差で間引いて弧に十分な頂点数を残す
        _parr = np.asarray(pts, dtype=np.float64)
        _sm = np.stack([ndi.gaussian_filter1d(_parr[:, 0], 1.0, mode="wrap"),
                        ndi.gaussian_filter1d(_parr[:, 1], 1.0, mode="wrap")], axis=1)
        simp = dp_simplify(_sm, 0.5)
        # ローカル座標（mm、y上向き、中心原点）
        px = simp[:, 0] / fw
        py = simp[:, 1] / fh
        lx = (px - 0.5) * self.wmm
        ly = (0.5 - py) * self.hmm
        self.poly = np.stack([lx, ly], axis=1)  # (n,2)
        self.uv = np.stack([px, py], axis=1)
        self.n = len(self.poly)
        tris = ear_clip(self.poly)
        # 側面の色：輪郭から内側へ12px寄った表の色（縁のフリンジや背景色を拾わない）。
        # 透明に近い/極端に暗いサンプルは内側の中央色に置き換える。
        cxm, cym = float(np.mean(simp[:, 0])), float(np.mean(simp[:, 1]))

        # 側面色の採取からラベル範囲を除外する。ラベルが前面の大半を占める
        # カートリッジでは全面の中央値がラベル色（紺）になり、「明るすぎる
        # サンプルは中央値に置換」ガードが殻のサンプルを紺に変えてしまう
        # （tour63 #21 #22 の側面が紺色になった原因）
        _smask = None
        try:
            _smask = np.asarray(Image.open(f"{A}/{cid}_label.png").convert("L").resize((fw, fh))) > 128
            _smask = ndi.binary_dilation(_smask, iterations=_k(3))
        except Exception:
            _smask = None

        def sample_side(img_arr):
            alpha_i = img_arr[:, :, 3] > 40
            if _smask is not None and (alpha_i & ~_smask).sum() > 200:
                med = np.median(img_arr[alpha_i & ~_smask][:, :3], axis=0)
            else:
                med = np.median(img_arr[alpha_i][:, :3], axis=0)
            cols = []
            for (x, y) in simp:
                dx, dy = cxm - x, cym - y
                L = math.hypot(dx, dy) or 1.0
                sx = int(np.clip(round(x + dx / L * 12 * ks), 0, fw - 1))
                sy = int(np.clip(round(y + dy / L * 12 * ks), 0, fh - 1))
                c = img_arr[sy, sx, :3]
                if (_smask is not None and _smask[sy, sx]) or img_arr[sy, sx, 3] < 100 or (c.mean() < 30 and med.mean() > 60):
                    c = med
                # 白い筋・白い帯対策：際立って明るいサンプルは中央色そのものに置き換える
                # （比率で縮めると白が灰色になり、濃い色の側面に白っぽい帯として残るため）
                if c.mean() > med.mean() * 1.18:
                    c = med
                cols.append(c * 0.82)
            return np.array(cols, dtype=np.float32)

        # 側面は実物どおり単色。点ごとのサンプルは写真の陰影を拾って帯になるため、
        # サンプル群の中央値を全周に使う
        samp_f = sample_side(np.asarray(front).astype(np.float32))
        if cid in ("gb_rumble_yellow", "gb_rumble"):
            # ピンボールは側面の途中で色が変わる実物構造（上部の枠→黒い電池カバー→下部の本体色）。
            # 単色化すると色が混ざって茶色になるため、前面の縦の色の並びから側面色を作る。
            # ラベルの白・黄は本体色に置き換える
            fa = np.asarray(front).astype(np.float32)
            low = fa[int(fh * 0.72):int(fh * 0.92), int(fw * 0.3):int(fw * 0.7)]
            lowa = low.reshape(-1, 4)
            body = np.median(lowa[lowa[:, 3] > 200][:, :3], axis=0)
            band = fa[int(fh * 0.32):int(fh * 0.44), int(fw * 0.3):int(fw * 0.7)]
            banda = band.reshape(-1, 4)
            band_col = np.median(banda[banda[:, 3] > 200][:, :3], axis=0)
            # 側面色は高さの区間で決める：上部（ラベル部）＝本体色、電池カバー部＝カバーの色、下部＝本体色。
            # ラベルの印刷（黒い帯・文字）をサンプルすると側面に紺色が混ざるため、色は区間の代表色だけを使う
            prof = []
            for (x, y) in simp:
                yf = y / fh
                c = band_col if 0.28 <= yf < 0.50 else body
                prof.append(c * 0.82)
            self.side_col = np.array(prof, dtype=np.float32)
        else:
            flat_f = np.median(samp_f, axis=0)
            self.side_col = np.tile(flat_f, (len(samp_f), 1)).astype(np.float32)
        if cid in ("gba_clear",
                   "gba_firered", "gba_leafgreen", "gba_ruby", "gba_sapphire",
                   "gba_blue", "gba_brown"):
            # クリア殻GBAは縁サンプルがラベル（紺の無地）や基板の色を拾い、側面が
            # 紺・暗色になる。側面色は上部の殻だけの帯（ドーム部）の中央値で固定する
            # 半透明ポケモン4点も同じ型：全周サンプルは下部の基板透け部や暗部を拾い、
            # 側面が前面の殻色より暗く・別色になる（tour86後のユーザー指摘）ため、
            # 側面色は前面の殻色（ドーム帯の中央値）に揃える
            # #14 青・#15 茶も同じ型：全周サンプルが下端の暗い帯（スキャンの影・
            # 端子部）を拾い、側面が前面より暗く別色になる（ユーザー指摘）ため、
            # 同じく前面の殻色（ドーム帯の中央値）に揃える
            fa = np.asarray(front).astype(np.float32)
            band = fa[int(fh * 0.02):int(fh * 0.13), int(fw * 0.06):int(fw * 0.94)]
            ba = band.reshape(-1, 4)
            shell = np.median(ba[ba[:, 3] > 200][:, :3], axis=0) * 0.82
            self.side_col = np.tile(shell, (len(samp_f), 1)).astype(np.float32)
            self.side_col_b = self.side_col.copy()
        if cid == "gb_gray_blue":
            # 金（日本版）の後シェルは冷たいライトグレー（実物）。裏写真は暖色光で
            # ベージュに写るため、サンプリングせず実物の色で固定する（×0.82済みの値）
            self.side_col_b = np.tile(np.array([138, 142, 152], dtype=np.float32), (len(samp_f), 1))
        elif cid == "gb_blue_gray":
            # 銀（日本版）だけは実物が表裏2色構成なので、裏半分は裏面の色にする
            samp_b = sample_side(np.asarray(back).astype(np.float32))
            flat_b = np.median(samp_b, axis=0)
            self.side_col_b = np.tile(flat_b, (len(samp_b), 1)).astype(np.float32)
        elif cid == "gba_famicom":
            # ファミコンミニ（第1弾/第2弾）は前シェル赤・後シェル白の2色構成（実物写真で確認）。
            # 裏半分の側面色はクリーム白で固定する。他の側面色と同じく ×0.82 の陰影を付ける
            # （付け忘れると側面だけ白い板のように光って見える）
            self.side_col_b = np.tile(np.array([238, 236, 228], dtype=np.float32) * 0.82, (len(samp_f), 1))
        else:
            self.side_col_b = self.side_col.copy()
        # 頂点は4リング：表(z=+hz)・中間表(z=0)・中間裏(z=0)・裏(z=-hz)。
        # 中間の2リングは同じ位置で色だけが違うため、2色構成の境目が側面の中央で切り替わる。
        # hz は輪郭点ごとに決める（電池カバー・レンズ・ジャイロ部だけ厚い）
        yf_arr = 0.5 - self.poly[:, 1] / self.hmm
        xf_arr = self.poly[:, 0] / self.wmm + 0.5
        hz_arr = np.array([thick_at(cid, float(a), float(b)) / 2.0
                           for a, b in zip(yf_arr, xf_arr)], dtype=np.float32)
        self.t = float(hz_arr.max() * 2.0)
        n = self.n
        def ring(zs):
            return np.stack([self.poly[:, 0], self.poly[:, 1], zs], axis=1)
        self.verts = np.concatenate([ring(hz_arr), ring(np.zeros(n)), ring(np.zeros(n)), ring(-hz_arr)], axis=0)  # (4n,3)
        uvb = np.stack([1.0 - self.uv[:, 0], self.uv[:, 1]], axis=1)
        self.uvs = np.concatenate([self.uv, self.uv, uvb, uvb], axis=0)  # (4n,2)
        # 三角形リスト：(kind, i0,i1,i2) kind 0=表 1=裏 2=側面
        self.tris = []
        for (a, b, c) in tris:
            self.tris.append((0, a, b, c))
            self.tris.append((1, 3 * n + a, 3 * n + c, 3 * n + b))
        for i in range(n):
            j = (i + 1) % n
            self.tris.append((2, i, j, n + j))
            self.tris.append((2, i, n + j, n + i))
            self.tris.append((2, 2 * n + i, 2 * n + j, 3 * n + j))
            self.tris.append((2, 2 * n + i, 3 * n + j, 3 * n + i))
        # 膨らみのあるカートリッジは、前面を輪郭だけの大きな三角形で張ると
        # 膨らみの段差でテクスチャが引き伸ばされる（ピンボールのラベル帯が
        # 上に伸びてはみ出す実害があった）。内側にも格子状の頂点を置き、
        # 高さ場（thick_at）どおりの面に貼り直す。平らな部分は平らなまま
        # になるため、ラベルの位置・大きさがテクスチャどおりに保たれる
        _bulged = (cid in ("gb_rumble", "gb_rumble_yellow", "gba_gyro_smoke",
                           "gba_gyro_white", "gba_clear",
                           "gba_drill", "gb_cheechai", "gb_tama5") or cid.startswith("gb_camera"))
        if _bulged:
            from scipy.spatial import Delaunay
            poly = self.poly
            def _inside(px_, py_):
                # 偶奇法による多角形内判定
                ins = False
                m = len(poly)
                for i in range(m):
                    x1, y1 = poly[i]; x2, y2 = poly[(i + 1) % m]
                    if (y1 > py_) != (y2 > py_):
                        if px_ < (x2 - x1) * (py_ - y1) / (y2 - y1) + x1:
                            ins = not ins
                return ins
            def _ok_pt(px_, py_):
                # 内側、または輪郭線から 0.5mm 以内なら可。輪郭に沿う三角形の
                # 辺上の点は偶奇判定が不安定で、正当な三角形まで落ちて縁が
                # ギザギザになるため、境界近傍は許容する
                if _inside(px_, py_):
                    return True
                m = len(poly)
                for i in range(m):
                    x1, y1 = poly[i]; x2, y2 = poly[(i + 1) % m]
                    dx, dy = x2 - x1, y2 - y1
                    L2 = dx * dx + dy * dy
                    t = 0.0 if L2 == 0 else max(0.0, min(1.0, ((px_ - x1) * dx + (py_ - y1) * dy) / L2))
                    qx, qy = x1 + t * dx, y1 + t * dy
                    if (px_ - qx) ** 2 + (py_ - qy) ** 2 < 0.25:
                        return True
                return False
            # カメラの球面ドームは格子を細かくしないと面の段差が見える
            step = 1.25 if cid.startswith("gb_camera") else 2.5
            gx = np.arange(poly[:, 0].min() + step, poly[:, 0].max(), step)
            gy = np.arange(poly[:, 1].min() + step, poly[:, 1].max(), step)
            inner = []
            for yy in gy:
                for xx in gx:
                    if _inside(float(xx), float(yy)):
                        yf = 0.5 - yy / self.hmm; xf = xx / self.wmm + 0.5
                        inner.append((xx, yy, thick_at(cid, float(yf), float(xf)) / 2.0,
                                      xf, yf))
            if inner:
                base = len(self.verts)
                pts2d = np.concatenate([poly, np.array([[p[0], p[1]] for p in inner])], axis=0)
                zvals = np.concatenate([hz_arr, np.array([p[2] for p in inner])], axis=0)
                tri = Delaunay(pts2d)
                new_front = []
                for s in tri.simplices:
                    cx = pts2d[s, 0].mean(); cy = pts2d[s, 1].mean()
                    if not _ok_pt(float(cx), float(cy)):
                        continue
                    # 凹んだ輪郭（ドリルの段差など）をまたぐ三角形は、重心が内側でも
                    # 辺が輪郭の外にはみ出す。辺の分割点も検査して除く
                    _ok = True
                    for _e in range(3):
                        _p = pts2d[s[_e]]; _q = pts2d[s[(_e + 1) % 3]]
                        for _t in (0.25, 0.5, 0.75):
                            _mx = _p[0] + (_q[0] - _p[0]) * _t
                            _my = _p[1] + (_q[1] - _p[1]) * _t
                            if not _ok_pt(float(_mx), float(_my)):
                                _ok = False; break
                        if not _ok:
                            break
                    if not _ok:
                        continue
                    a_, b_, c_ = (int(s[0]), int(s[1]), int(s[2]))
                    # +z から見て反時計回り（表面）にそろえる
                    area = ((pts2d[b_, 0] - pts2d[a_, 0]) * (pts2d[c_, 1] - pts2d[a_, 1])
                            - (pts2d[b_, 1] - pts2d[a_, 1]) * (pts2d[c_, 0] - pts2d[a_, 0]))
                    if area < 0:
                        b_, c_ = c_, b_
                    def _idx(k):
                        return k if k < n else base + (k - n)
                    new_front.append((0, _idx(a_), _idx(b_), _idx(c_)))
                if new_front:
                    add_v = np.array([[p[0], p[1], p[2]] for p in inner], dtype=np.float32)
                    add_u = np.array([[p[3], p[4]] for p in inner], dtype=np.float32)
                    self.verts = np.concatenate([self.verts, add_v], axis=0)
                    self.uvs = np.concatenate([self.uvs, add_u], axis=0)
                    self.tris = [t for t in self.tris if t[0] != 0] + new_front
                    self.extra_verts = len(inner)
                    # 最大厚は輪郭点の hz ではなく頂点全体から取り直す。
                    # カメラの球面ドームは最大点が内側の格子点にしか現れず、
                    # 輪郭 hz の最大 (縁は本体厚) では t が過小になるため
                    self.t = float(max(self.verts[:, 2].max(),
                                       -self.verts[:, 2].min()) * 2.0)
        if not hasattr(self, "extra_verts"):
            self.extra_verts = 0

MESHES = {}

def mesh(cid):
    if cid not in MESHES:
        MESHES[cid] = CartMesh(cid)
    return MESHES[cid]

# ---------------- ラスタライザ ----------------
W, H = 960, 600
CX, CY = 480, 300
FOCAL = 1500.0
DEPTH = 205.0
BG_TOP = np.array([246., 246, 249.]); BG_BOT = np.array([222., 222, 230.])
BG_RGB = np.array([240., 240, 243.])
LIGHT = np.array([-0.45, 0.35, 0.82]); LIGHT /= np.linalg.norm(LIGHT)

def background():
    bg = np.zeros((H, W, 3), np.float32)
    for y in range(H):
        bg[y, :, :] = BG_TOP + (BG_BOT - BG_TOP) * (y / H)
    # ドット
    for yy in range(12, H, 18):
        for xx in range(12, W, 18):
            bg[yy-1:yy+1, xx-1:xx+1, :] *= 0.92
    return bg

def shadow_blob():
    s = 160
    a = np.zeros((s, s), np.float32)
    yy, xx = np.mgrid[0:s, 0:s]
    d = ((xx - s/2) / (s/2))**2 + ((yy - s/2) / (s/2 * 0.32))**2
    a = np.clip(1 - d, 0, 1) ** 1.6 * 0.30
    return a  # (s,s) alpha

BLOB = shadow_blob()

def rot_y(a):
    c, s = math.cos(a), math.sin(a)
    return np.array([[c, 0, s], [0, 1, 0], [-s, 0, c]])
def rot_x(a):
    c, s = math.cos(a), math.sin(a)
    return np.array([[1, 0, 0], [0, c, -s], [0, s, c]])

def render_frame(carts, floor_y=470, caption=None, slot=False):
    """carts: list of dict(mesh, pos(3,), yaw_deg, pitch_deg, fade, lift_y=0, sink=0)"""
    img = background()
    zbuf = np.full((H, W), np.inf, np.float32)
    # 影（先に描く）
    pil = Image.fromarray(np.clip(img, 0, 255).astype(np.uint8), "RGB").convert("RGBA")
    for c in carts:
        m = c["mesh"]
        sc = DEPTH / max(1.0, -c["pos"][2])
        bw = int(m.wmm * sc * (FOCAL / DEPTH) * 0.95)
        bh = max(6, int(bw * 0.16))
        cx = int(CX + FOCAL * c["pos"][0] / (-c["pos"][2]))
        # 影の縦位置は各カートリッジの底面の投影位置（奥の棚ほど上に付く）
        by = int(CY - FOCAL * (c["pos"][1] - m.hmm / 2.0) / (-c["pos"][2])) if c["pos"][2] < -20 else floor_y
        blob = Image.fromarray((BLOB * 255).astype(np.uint8), "L").resize((bw, bh))
        sh = Image.new("RGBA", (bw, bh), (52, 50, 74, 255))
        sh.putalpha(blob)
        pil.alpha_composite(sh, (cx - bw // 2, by - bh // 2))
    img = np.asarray(pil.convert("RGB")).astype(np.float32)
    # 三角形を集める（遠い順にソートして描く＋Zバッファ）
    alltris = []
    for c in carts:
        m = c["mesh"]
        R = rot_y(math.radians(c["yaw"])) @ rot_x(math.radians(c["pitch"]))
        T = np.array(c["pos"], np.float64)
        V = (R @ m.verts.T).T + T  # (2n,3) world
        fn = R @ np.array([0., 0., 1.])
        facing = abs(fn[2])
        bright_fb = 0.55 + 0.45 * facing
        fade = c.get("fade", 1.0)
        for (kind, a, b, d) in m.tris:
            alltris.append((V[a, 2] + V[b, 2] + V[d, 2], c, m, V, (kind, a, b, d), bright_fb, fade))
    alltris.sort(key=lambda t: t[0], reverse=True)  # zが小さい＝遠い…world zは負。合計が小さいほど遠い
    for (_, c, m, V, (kind, a, b, d), bright_fb, fade) in alltris:
        p = V[[a, b, d]]  # (3,3) world, カメラは原点で -z を見る
        zc = -p[:, 2]
        if np.any(zc < 20):
            continue
        sx = CX + FOCAL * p[:, 0] / zc
        sy = CY - FOCAL * p[:, 1] / zc
        # 画面外は捨てる
        if sx.max() < 0 or sx.min() >= W or sy.max() < 0 or sy.min() >= H:
            continue
        # 巻き方向を正規化（面積が正になるよう）
        area2 = (sx[1] - sx[0]) * (sy[2] - sy[0]) - (sx[2] - sx[0]) * (sy[1] - sy[0])
        if abs(area2) < 1e-6:
            continue
        if area2 < 0:
            sx = sx[[0, 2, 1]]; sy = sy[[0, 2, 1]]; p = p[[0, 2, 1]]; zc = zc[[0, 2, 1]]
            a, b, d = a, d, b
            area2 = -area2
        iz = 1.0 / zc
        x0 = max(0, int(math.floor(sx.min()))); x1 = min(W - 1, int(math.ceil(sx.max())))
        y0 = max(0, int(math.floor(sy.min()))); y1 = min(H - 1, int(math.ceil(sy.max())))
        if x1 < x0 or y1 < y0:
            continue
        gx, gy = np.meshgrid(np.arange(x0, x1 + 1), np.arange(y0, y1 + 1))
        gx = gx.astype(np.float32); gy = gy.astype(np.float32)
        w0 = (sx[1] - sx[2]) * (gy - sy[2]) - (sy[1] - sy[2]) * (gx - sx[2])
        w1 = (sx[2] - sx[0]) * (gy - sy[0]) - (sy[2] - sy[0]) * (gx - sx[0])
        w2 = (sx[0] - sx[1]) * (gy - sy[1]) - (sy[0] - sy[1]) * (gx - sx[1])
        w0, w1, w2 = -w0, -w1, -w2  # 辺関数の符号を反転（内側が正）
        inside = (w0 >= 0) & (w1 >= 0) & (w2 >= 0)
        if not inside.any():
            continue
        denom = (w0 * iz[0] + w1 * iz[1] + w2 * iz[2])
        valid = inside & (denom > 1e-9)
        if not valid.any():
            continue
        zint = area2 / np.where(valid, denom, 1.0)
        ys, xs = np.where(valid)
        sub = zbuf[y0:y1 + 1, x0:x1 + 1]
        zv = zint[ys, xs]
        near = zv < sub[ys, xs]
        if not near.any():
            continue
        ys2, xs2 = ys[near], xs[near]
        zvn = zv[near]
        w0v, w1v, w2v = w0[ys2, xs2], w1[ys2, xs2], w2[ys2, xs2]
        denv = denom[ys2, xs2]
        if kind in (0, 1):
            uv = m.uvs[[a, b, d]]
            tex = m.tex_f if kind == 0 else m.tex_b
            th, tw = tex.shape[0], tex.shape[1]
            u = (w0v * uv[0, 0] * iz[0] + w1v * uv[1, 0] * iz[1] + w2v * uv[2, 0] * iz[2]) / denv
            v = (w0v * uv[0, 1] * iz[0] + w1v * uv[1, 1] * iz[1] + w2v * uv[2, 1] * iz[2]) / denv
            fx = np.clip(u * (tw - 1), 0, tw - 1.001)
            fy = np.clip(v * (th - 1), 0, th - 1.001)
            xlo = np.floor(fx).astype(int); ylo = np.floor(fy).astype(int)
            tx = fx - xlo; ty = fy - ylo
            c00 = tex[ylo, xlo]; c10 = tex[ylo, np.minimum(xlo + 1, tw - 1)]
            c01 = tex[np.minimum(ylo + 1, th - 1), xlo]; c11 = tex[np.minimum(ylo + 1, th - 1), np.minimum(xlo + 1, tw - 1)]
            col = (c00 * (1 - tx)[:, None] * (1 - ty)[:, None] + c10 * tx[:, None] * (1 - ty)[:, None]
                   + c01 * (1 - tx)[:, None] * ty[:, None] + c11 * tx[:, None] * ty[:, None])
            al = col[:, 3]
            ok = al > 128
            if not ok.any():
                continue
            rgb = col[:, :3] * bright_fb
            # 遠いカートは背景色へ寄せる
            rgb = rgb * (0.55 + 0.45 * fade) + BG_RGB * (0.45 * (1 - fade))
            gy2, gx2 = y0 + ys2, x0 + xs2
            sel = np.where(ok)[0]
            img[gy2[sel], gx2[sel]] = rgb[sel]
            sub[ys2[sel], xs2[sel]] = zvn[sel]
        else:
            colv = m.side_col[[a % m.n, b % m.n, d % m.n]]
            # 側面法線（world）
            e1 = p[1] - p[0]; e2 = p[2] - p[0]
            nrm = np.cross(e1, e2)
            nl = np.linalg.norm(nrm)
            if nl < 1e-9:
                continue
            nrm = nrm / nl
            lb = 0.55 + 0.45 * max(0.0, float(nrm @ LIGHT))  # 側面は陰でも真っ黒にしない
            rgb = (w0v[:, None] * colv[0] * iz[0] + w1v[:, None] * colv[1] * iz[1] + w2v[:, None] * colv[2] * iz[2]) / denv[:, None]
            rgb = rgb * lb * (0.55 + 0.45 * fade) + BG_RGB * (0.45 * (1 - fade))
            gy2, gx2 = y0 + ys2, x0 + xs2
            img[gy2, gx2] = rgb
            sub[ys2, xs2] = zvn
    out = Image.fromarray(np.clip(img, 0, 255).astype(np.uint8), "RGB")
    if slot:
        d = ImageDraw.Draw(out)
        d.rectangle([360, floor_y - 2, 600, floor_y + 2], fill=(70, 68, 90))
    if caption:
        d = ImageDraw.Draw(out)
        f = ImageFont.truetype(FONT, 30)
        tw = d.textlength(caption, font=f)
        x0 = int((W - tw) / 2) - 22; y0 = H - 62
        d.rounded_rectangle([x0, y0, x0 + tw + 44, y0 + 46], radius=23, fill=(255, 255, 255, 235))
        d.text((x0 + 22, y0 + 6), caption, font=f, fill=(30, 30, 40))
    return out

# ---------------- 棚 ----------------
SPACING = 62.0
DROP = 110.0
BASE_YAW = 14.0
BASE_PITCH = -8.0

def arc_pos(rel, hmm):
    x = SPACING * rel * (1 + 0.12 * abs(rel))
    z = -DEPTH - DROP * (abs(rel) ** 1.6)
    y = -34.0 + hmm / 2.0
    return np.array([x, y, z])

def fade_of(rel):
    z = DEPTH + DROP * (abs(rel) ** 1.6)
    return float(np.clip((DEPTH / z) ** 1.5, 0.42, 1.0))

def shelf_carts(pos, center_extra_yaw=0.0, center_lift=0.0, center_sink=0.0, skip_center=False, center_cid=None):
    carts = []
    k = int(round(pos))
    for i in range(k - 3, k + 4):
        if i < 0 or i >= len(ORDER):
            continue
        rel = i - pos
        if abs(rel) > 2.6:
            continue
        cid = ORDER[i]
        m = mesh(cid)
        p = arc_pos(rel, m.hmm)
        yaw = BASE_YAW + rel * 40.0  # リング状に、離れるほど横を向く（Socketと同じ）
        lift = 0.0; sink = 0.0
        if i == k:
            if skip_center:
                continue
            yaw = yaw + center_extra_yaw
            lift = center_lift; sink = center_sink
        carts.append({"mesh": m, "pos": p + np.array([0.0, lift - sink, 0.0]),
                      "yaw": yaw, "pitch": BASE_PITCH, "fade": fade_of(rel)})
    return carts

# ---------------- 1本分のクリップ ----------------
def smooth(u):
    u = min(1.0, max(0.0, u))
    return u * u * (3 - 2 * u)

def make_clip(outdir="/tmp/clip3d", fps=20):
    import os
    os.makedirs(outdir, exist_ok=True)
    n = int(2.6 * fps)
    for fi in range(n):
        t = fi / fps
        if t < 0.50:
            u = t / 0.50
            pos = 1.55 + 0.45 * (1 - (1 - u) ** 3)
            ex, lift, sink, skip, slot = 0.0, 0.0, 0.0, False, False
        elif t < 0.90:
            pos = 2.0
            ex, lift, sink, skip, slot = 0.0, 0.0, 0.0, False, False
        elif t < 1.60:
            u = (t - 0.90) / 0.70
            pos = 2.0
            ex = 180.0 * smooth(u); lift = 12.0 * math.sin(math.pi * u)
            sink, skip, slot = 0.0, False, False
        elif t < 2.10:
            u = (t - 1.60) / 0.50
            pos = 2.0
            ex = 180.0; lift = 0.0; sink = 70.0 * smooth(u)
            skip, slot = False, True
        else:
            u = (t - 2.10) / 0.50
            pos = 2.0 + 0.5 * smooth(u)
            ex, lift, sink, slot = 180.0, 0.0, 0.0, False
            skip = True
        im = render_frame(shelf_carts(pos, ex, lift, sink, skip), caption="3 / 47　GBC クリア", slot=slot)
        im.save(f"{outdir}/f{fi:03d}.png")
        print("frame", fi, flush=True)
    print("clip frames ok", n)

if __name__ == "__main__":
    import sys
    # 1) 棚の静止画（GBCクリアが中央）
    im = render_frame(shelf_carts(2.0), caption="3 / 47　GBC クリア")
    im.save("/home/hatch/workspace/cart3d/still_shelf_3d.png")
    print("still_shelf ok")
    # 2) スライド途中（姿勢が変わらないことの証明）
    im = render_frame(shelf_carts(2.5), caption="スライド途中")
    im.save("/home/hatch/workspace/cart3d/still_mid_3d.png")
    print("still_mid ok")
    # 3) GBの裏（文字が鏡になっていないか）
    m = mesh("gb_gray")
    p = arc_pos(0.0, m.hmm)
    im = render_frame([{"mesh": m, "pos": p, "yaw": BASE_YAW + 180.0, "pitch": BASE_PITCH, "fade": 1.0}],
                      caption="GB 裏（180度回転）")
    im.save("/home/hatch/workspace/cart3d/still_back_3d.png")
    print("still_back ok")
    make_clip()

