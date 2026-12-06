# Godot用メッシュ書き出し（render3d.CartMesh → JSON + 前後PNG、全カートリッジ分）
import json, os, sys
import numpy as np
from PIL import Image
import render3d

OUT = sys.argv[1] if len(sys.argv) > 1 else 'godot_tour/meshes'
os.makedirs(OUT, exist_ok=True)
cj = json.load(open('src2/cart_handoff_1796368636/assets/carts/carts.json'))
ids = list(cj.keys())
for cid in ids:
    m = render3d.CartMesh(cid)
    q = cj[cid]['label']
    webp = Image.open(f'src2/cart_handoff_1796368636/assets/carts/{cid}.webp')
    lx0 = (min(q[0], q[6]) / webp.width - 0.5) * float(m.wmm)
    lx1 = (max(q[2], q[4]) / webp.width - 0.5) * float(m.wmm)
    ly0 = (0.5 - max(q[3], q[5]) / webp.height) * float(m.hmm)
    ly1 = (0.5 - min(q[1], q[7]) / webp.height) * float(m.hmm)
    # ラベル面の z グリッド（10x10 分割）。前面メッシュの実三角形から
    # 重心補間で取る＝描画される殻の表面そのものに沿わせる
    SEG = 10
    front_tris = [(a, b, c) for (k, a, b, c) in m.tris if k == 0]
    V = m.verts
    def face_z(px, py):
        best = None
        best_viol = 1e18
        for (a, b, c) in front_tris:
            ax, ay, az = V[a]; bx, by, bz = V[b]; cx, cy, cz = V[c]
            den = (by - cy) * (ax - cx) + (cx - bx) * (ay - cy)
            if abs(den) < 1e-12:
                continue
            w0 = ((by - cy) * (px - cx) + (cx - bx) * (py - cy)) / den
            w1 = ((cy - ay) * (px - cx) + (ax - cx) * (py - cy)) / den
            w2 = 1.0 - w0 - w1
            viol = -min(w0, w1, w2)
            if viol < best_viol:
                best_viol = viol
                best = w0 * az + w1 * bz + w2 * cz
            if viol <= 1e-9:
                break
        return float(best)
    # ラベルの四隅そのもの（mm）。軸平行な bbox ではなく四隅で面を作ることで、
    # 写真側の四角形（斜め・台形）と表示が一致する
    def qmm(qx, qy):
        return [(qx / webp.width - 0.5) * float(m.wmm),
                (0.5 - qy / webp.height) * float(m.hmm)]
    TL = qmm(q[0], q[1]); TR = qmm(q[2], q[3]); BR = qmm(q[4], q[5]); BL = qmm(q[6], q[7])
    lz_grid = []
    for gy in range(SEG + 1):
        for gx in range(SEG + 1):
            u = gx / SEG; v = gy / SEG
            px = (TL[0] * (1 - u) + TR[0] * u) * (1 - v) + (BL[0] * (1 - u) + BR[0] * u) * v
            py = (TL[1] * (1 - u) + TR[1] * u) * (1 - v) + (BL[1] * (1 - u) + BR[1] * u) * v
            lz_grid.append(face_z(px, py))
    data = {
        'wmm': float(m.wmm), 'hmm': float(m.hmm), 't': float(m.t), 'n': int(m.n),
        'label_mm': [(lx0 + lx1) / 2, (ly0 + ly1) / 2, lx1 - lx0, ly1 - ly0],
        'label_quad_mm': [TL, TR, BR, BL],
        'label_z': lz_grid,
        'verts': [[float(x) for x in v] for v in m.verts],
        'uvs': [[float(x) for x in u] for u in m.uvs],
        'tris': [[int(k), int(a), int(b), int(c)] for (k, a, b, c) in m.tris],
        'vcol': [[float(c / 255.0) for c in col] for col in
                 list(m.side_col) + list(m.side_col) + list(m.side_col_b) + list(m.side_col_b)
                 + [m.side_col[0]] * int(getattr(m, 'extra_verts', 0))],
    }
    with open(os.path.join(OUT, cid + '.json'), 'w') as f:
        json.dump(data, f)
    for suffix, tex in (('front', m.tex_f), ('back', m.tex_b)):
        img = Image.fromarray(np.clip(tex, 0, 255).astype(np.uint8), 'RGBA')
        img.save(os.path.join(OUT, f'{cid}_{suffix}.png'))
    print('exported', cid)
print('TOTAL', len(ids))
