# Godot 用メッシュ（JSON + 表の PNG）を、アプリ用の小さい形（.bin + .webp）にする
import json, os, struct, sys
from PIL import Image
SRC, OUT = sys.argv[1], sys.argv[2]
os.makedirs(OUT, exist_ok=True)
ids = sorted(f[:-5] for f in os.listdir(SRC) if f.endswith('.json'))
for cid in ids:
    d = json.load(open(os.path.join(SRC, cid + '.json')))
    nv = len(d['verts'])
    assert nv < 65536 and len(d['label_z']) == 121
    b = bytearray(b'C3D2')
    b += struct.pack('<3f', d['wmm'], d['hmm'], d['t'])
    for p in d['label_quad_mm']: b += struct.pack('<2f', *p)
    b += struct.pack('<121f', *d['label_z'])
    b += struct.pack('<i', nv)
    for v in d['verts']: b += struct.pack('<3f', *v)
    for u in d['uvs']: b += struct.pack('<2f', *u)
    for c in d['vcol']: b += bytes(max(0, min(255, round(x * 255))) for x in c[:3])
    for kind in (0, 2):
        tr = [t[1:] for t in d['tris'] if t[0] == kind]
        b += struct.pack('<i', len(tr))
        for t in tr: b += struct.pack('<3H', *t)
    open(os.path.join(OUT, cid + '.bin'), 'wb').write(b)
    Image.open(os.path.join(SRC, cid + '_front.png')).convert('RGBA').save(os.path.join(OUT, cid + '.webp'), 'WEBP', quality=92, alpha_quality=100, method=6)
json.dump(ids, open(os.path.join(OUT, 'index.json'), 'w'))
print(len(ids))
