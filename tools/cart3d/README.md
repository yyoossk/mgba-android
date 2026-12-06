# 3D カートリッジの元データ

- `shelf.gd`：Godot の試作（見た目と動きの元。アプリの Cart3DView.kt はこれと同じ配置・画角・動きで描く）
- `export_meshes.py`：本物の写真からカートリッジの形（JSON）と表の写真（PNG）を書き出す（試作側のスクリプト）
- `convert.py`：書き出した JSON と PNG を、アプリ用の小さい形（`app/src/main/assets/carts3d/<id>.bin` と `<id>.webp`）にする

```
python3 tools/cart3d/convert.py <meshes のフォルダ> app/src/main/assets/carts3d
```
