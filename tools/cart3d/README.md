# 3D カートリッジの元データ

- `shelf.gd`：Godot の試作（3D カートリッジメニューの見た目と動きの元）
- `export_meshes.py`：本物の写真からカートリッジの形（JSON）と表の写真（PNG）を書き出す（試作側のスクリプト）
- `convert.py`：書き出した JSON と PNG を、小さい形（`<id>.bin` と `<id>.webp`）にする

```
python3 tools/cart3d/convert.py <meshes のフォルダ> <出力先>
```
