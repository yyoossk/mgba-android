# Tools used to build the cartridge assets

These are the scripts that produced the meshes and textures inside
`godot/meshes/`. They run on a PC (Python 3 + Pillow + NumPy); they are
not needed at app runtime.

## Files

- `render3d.py` — Builds the front/back/side textures of one cartridge
  from the leveled front photograph in the asset pool
  (`src2/cart_handoff_1796368636/assets/carts/<color_id>.webp` plus its
  `<color_id>_label.png` mask and the `carts.json` entry). It paints the
  label area (blank, or the borrowed label when `CART_REAL_LABELS=1`),
  repaints the rim, and writes the texture set used by the exporter.
- `export_meshes.py` — Extrudes the cartridge silhouette into a 3D prism
  mesh (front / back / side surfaces) and writes, per color id,
  `meshes/<color_id>.json` (vertices, UVs, triangles, vertex colors,
  real height in mm, and the label plate data: `label_quad_mm` — the
  label's four corners in mm — and `label_z` — the shell surface height
  grid over the label area) plus `<color_id>_front.png` and
  `<color_id>_back.png`. With the environment variable
  `CART_REAL_LABELS=1` the borrowed labels are baked into the front
  textures; without it the label areas are blank. **The meshes in this
  package were exported WITHOUT `CART_REAL_LABELS`** (blank label
  areas; the label shown at runtime comes from the separate label
  plate, see 説明.md section 4).
- `promote_meshes.sh` — Copies a staging export into a live Godot
  project. It first snapshots the project's current `meshes/` into
  `fixcheck/meshes_backup_<timestamp>_<project>/` with an MD5 manifest
  and verifies the snapshot before touching the live set, then copies
  the new meshes in and re-imports the project headlessly.

## Typical flow

1. Fix or add the source photo / mask / `carts.json` entry in the asset
   pool.
2. Run `render3d.py` for that color id to rebuild its textures.
3. Run `export_meshes.py` into a staging folder (no
   `CART_REAL_LABELS` — the package uses the blank variant).
4. Run `promote_meshes.sh` to install the staged meshes into the Godot
   project, keeping the automatic backup.
5. Open the project in Godot 4.4 and check the cartridge on screen.

The many one-off `fix_*.py` scripts in the original workspace were
per-cartridge repair scripts used during development; the three files
above are the reusable pipeline.
