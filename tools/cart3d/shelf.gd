extends Node3D
# カートリッジ棚（Godot 3D）。メッシュは Python（render3d.py）で
# 表写真の輪郭から押し出したプリズム。表・裏・側面の3面を持つ。
# 使い方：静止画 = そのまま実行。動画 = -- --clip を付けて実行し、
# --write-movie と --fixed-fps 20 を併用すると決定論的に録画できる。

const ORDER := ["gb_gray", "gb_black", "gb_clear", "gb_red", "gb_blue", "gb_yellow", "gb_gold", "gb_silver", "gb_white",
	"gb_crystal", "gb_clear_pink", "gb_clear_blue", "gb_clear_purple", "gb_rumble", "gb_rumble_yellow", "gb_gray_blue", "gb_blue_gray", "gb_tilt_pink", "gb_tilt_dark",
	"gb_huc3", "gb_tama5", "gb_cheechai", "gb_camera_red", "gb_camera_yellow", "gb_camera_green", "gb_camera_blue",
	"gb_camera_clearpurple", "gb_camera_purple", "gb_camera_gold",
	"gba_gray", "gba_mgray", "gba_lgray", "gba_clear", "gba_ruby", "gba_sapphire", "gba_emerald", "gba_firered",
	"gba_leafgreen", "gba_blue", "gba_red", "gba_yellow", "gba_brown",
	"gba_solar", "gba_solar_dark", "gba_gyro_smoke", "gba_gyro_white", "gba_tilt", "gba_drill", "gba_famicom", "gba_famicom_disk"]
const NAMES := ["テトリス", "ポケモンカードGB", "夢をみる島DX", "ポケットモンスター 赤", "ポケットモンスター 青", "ピカチュウ", "ポケットモンスター 金", "ポケットモンスター 銀", "たまごっち",
	"ポケットモンスター クリスタル", "ピンク", "クリアブルー", "クリアパープル", "ポケモンピンボール", "ポケモンピンボール", "ポケットモンスター 金", "ポケットモンスター 銀", "コロコロカービィ", "コマンドマスター",
	"ロボットポンコッツ", "たまごっち オスっちとメスっち", "ちっちゃいエイリアン", "ポケットカメラ", "ポケットカメラ", "ポケットカメラ", "ポケットカメラ",
	"ポケットカメラ", "ポケットカメラ", "ポケットカメラ",
	"マリオカートアドバンス", "クラシックNES", "GBAビデオ", "クリア", "ルビー", "サファイア", "エメラルド", "ファイアレッド",
	"リーフグリーン", "ブルームーン", "レッドサン", "イエロー", "ブラウン",
	"ぼくらの太陽", "新・ぼくらの太陽", "まわるメイドインワリオ", "まわるメイドインワリオ", "ヨッシーの万有引力", "スクリューブレイカー", "ファミコンミニ", "ファミコンミニ ディスクシステム"]
const TRANSLUCENT := ["gb_clear", "gb_clear_blue", "gb_clear_pink", "gb_clear_purple", "gb_crystal", "gb_camera_clearpurple", "gba_clear", "gba_solar", "gba_solar_dark", "gba_gyro_smoke", "gb_tilt_pink", "gba_ruby", "gba_sapphire", "gba_emerald", "gba_firered", "gba_leafgreen", "gb_dq3", "gb_cheechai", "gb_tilt_dark"]
const DEPTH := 205.0
const SPACING := 76.0
const DROP := 185.0
const BASE_YAW := 14.0
const BASE_PITCH := -8.0
const SCALE := 0.1

var _frame := 0
var _clip := false
var _t := 0.0
var _from_idx := 0
var _to_idx := -1
var _end_t := 40.4
var _carts: Array = []
var _shelf: Node3D
var _caption: Label
# メニューの絞り込み（0=すべて / 1=ゲームボーイ / 2=ゲームボーイアドバンス）
var _filter := 0
var _count := 0
var _slot_idx: Array = []
var _menu_btns: Array = []
var _menu_demo := false
var _seg_start := 0.0
var _seg_filter := -1

func _ready() -> void:
	var args := OS.get_cmdline_user_args()
	_clip = "--clip" in args
	# 分割録画用：--from N --to M（カートリッジ番号）。from の待機開始時刻から、
	# to の差し込み終了時刻までを録画する
	var ai := args.find("--from")
	if ai >= 0 and ai + 1 < args.size():
		_from_idx = clampi(int(args[ai + 1]), 0, ORDER.size() - 1)
	ai = args.find("--to")
	if ai >= 0 and ai + 1 < args.size():
		_to_idx = clampi(int(args[ai + 1]), _from_idx, ORDER.size() - 1)
	if _to_idx < 0:
		_to_idx = ORDER.size() - 1
	ai = args.find("--filter")
	if ai >= 0 and ai + 1 < args.size():
		_filter = {"all": 0, "gb": 1, "gba": 2}.get(args[ai + 1], 0)
	_menu_demo = "--menu-demo" in args
	_t = maxf(0.0, 0.45 + 0.85 * float(_from_idx - 1))
	# 終わりは「次のカートの切り替えが終わる瞬間」（次の区間の始点と一致）。
	# 最後の区間だけは差し込みの終わり
	if _to_idx < ORDER.size() - 1:
		_end_t = 0.45 + 0.85 * float(_to_idx)
	else:
		_end_t = 0.90 + 0.85 * float(_to_idx - 1)
	if _menu_demo:
		_end_t = 6.6
	# 環境光
	var env := WorldEnvironment.new()
	var e := Environment.new()
	e.background_mode = Environment.BG_COLOR
	e.background_color = Color(0.94, 0.94, 0.96)
	e.ambient_light_source = Environment.AMBIENT_SOURCE_COLOR
	e.ambient_light_color = Color(0.92, 0.92, 0.95)
	e.ambient_light_energy = 1.0
	env.environment = e
	add_child(env)
	# 太陽光（影付き）
	var sun := DirectionalLight3D.new()
	sun.rotation_degrees = Vector3(-40, -14, 0)
	sun.light_energy = 0.32
	sun.shadow_enabled = true
	sun.shadow_blur = 7.0
	sun.shadow_opacity = 0.55
	add_child(sun)
	# 正面からの弱い補助光（裏返し中の裏面が白飛びしないように）
	var fill := DirectionalLight3D.new()
	fill.rotation_degrees = Vector3(-18, 0, 0)
	fill.light_energy = 0.12
	fill.shadow_enabled = false
	add_child(fill)
	# 背景（壁紙）：フロントエンドの Stock と同じく無地＋ドットのみ。
	# グラデーションや光は入れない
	var bg_img := Image.create(1280, 640, false, Image.FORMAT_RGB8)
	var base_c := Color(0.945, 0.945, 0.965)
	bg_img.fill(base_c)
	for y in 640:
		for x in 1280:
			# 細かいドット（20px 間隔）
			if x % 16 >= 7 and x % 16 <= 8 and y % 16 >= 7 and y % 16 <= 8:
				bg_img.set_pixel(x, y, base_c.lerp(Color(0.62, 0.68, 0.82), 0.45))
	var bg_tex := ImageTexture.create_from_image(bg_img)
	# 後ろの壁（陰影なし＝背景として全面に広げる）
	var wall_mesh := PlaneMesh.new()
	wall_mesh.size = Vector2(400, 200)
	wall_mesh.orientation = PlaneMesh.FACE_Z
	var wall_mi := MeshInstance3D.new()
	wall_mi.mesh = wall_mesh
	var wall_mat := StandardMaterial3D.new()
	wall_mat.shading_mode = BaseMaterial3D.SHADING_MODE_UNSHADED
	wall_mat.albedo_texture = bg_tex
	wall_mi.material_override = wall_mat
	wall_mi.position = Vector3(0, 20, -70)
	add_child(wall_mi)
	# 床（壁と同じ無地＋ドットのみ。色を付けない・陰影なしで壁と一枚に見せる）
	var dot_img := Image.create(16, 16, false, Image.FORMAT_RGB8)
	dot_img.fill(base_c)
	for yy in range(7, 9):
		for xx in range(7, 9):
			dot_img.set_pixel(xx, yy, base_c.lerp(Color(0.62, 0.68, 0.82), 0.45))
	var dot_tex := ImageTexture.create_from_image(dot_img)
	var floor_mesh := PlaneMesh.new()
	floor_mesh.size = Vector2(400, 400)
	var floor_mi := MeshInstance3D.new()
	floor_mi.mesh = floor_mesh
	var floor_mat := StandardMaterial3D.new()
	floor_mat.shading_mode = BaseMaterial3D.SHADING_MODE_UNSHADED
	floor_mat.albedo_texture = dot_tex
	floor_mat.uv1_scale = Vector3(80, 80, 1)
	floor_mat.texture_filter = BaseMaterial3D.TEXTURE_FILTER_NEAREST
	floor_mat.roughness = 1.0
	floor_mi.material_override = floor_mat
	floor_mi.position = Vector3(0, -3.4, -20)
	add_child(floor_mi)
	# カメラ（render3d.py と同じ焦点距離感：FOV 約26度）
	var cam := Camera3D.new()
	cam.fov = 26.0
	cam.position = Vector3(0, 0.4, 1.5)
	add_child(cam)
	cam.look_at(Vector3(0, -0.8, -20.5), Vector3.UP)
	# 字幕（下部の白いピル）
	var layer := CanvasLayer.new()
	add_child(layer)
	var font: Font = load("res://NotoSansCJK-Bold.ttc")
	_caption = Label.new()
	_caption.add_theme_font_override("font", font)
	_caption.add_theme_font_size_override("font_size", 30)
	_caption.add_theme_color_override("font_color", Color(0.12, 0.12, 0.17))
	_caption.text = "3 / 47　GBC クリア"
	_caption.horizontal_alignment = HORIZONTAL_ALIGNMENT_CENTER
	_caption.vertical_alignment = VERTICAL_ALIGNMENT_CENTER
	_caption.position = Vector2(0, 508)
	_caption.size = Vector2(960, 48)
	# ピルの背景（StyleBoxFlat）
	var sb := StyleBoxFlat.new()
	sb.bg_color = Color(1, 1, 1, 0.92)
	sb.corner_radius_top_left = 23
	sb.corner_radius_top_right = 23
	sb.corner_radius_bottom_left = 23
	sb.corner_radius_bottom_right = 23
	sb.content_margin_left = 22
	sb.content_margin_right = 22
	_caption.add_theme_stylebox_override("normal", sb)
	layer.add_child(_caption)
	# メニュー（上部中央のピル3つ：すべて / ゲームボーイ / ゲームボーイアドバンス）
	var menu := HBoxContainer.new()
	menu.set_anchors_preset(Control.PRESET_CENTER_TOP)
	menu.position = Vector2(-270, 14)
	menu.size = Vector2(540, 44)
	menu.alignment = BoxContainer.ALIGNMENT_CENTER
	menu.add_theme_constant_override("separation", 10)
	layer.add_child(menu)
	var menu_names := ["すべて", "ゲームボーイ", "ゲームボーイアドバンス"]
	for mi3 in menu_names.size():
		var b := Button.new()
		b.text = menu_names[mi3]
		b.add_theme_font_override("font", font)
		b.add_theme_font_size_override("font_size", 22)
		b.focus_mode = Control.FOCUS_NONE
		var fi: int = mi3
		b.pressed.connect(func() -> void: _apply_filter(fi))
		menu.add_child(b)
		_menu_btns.append(b)
	# 棚
	_shelf = Node3D.new()
	_shelf.scale = Vector3.ONE * SCALE
	add_child(_shelf)
	for i in ORDER.size():
		var m = build_cart(ORDER[i])
		if m == null:
			continue
		var mi := MeshInstance3D.new()
		mi.mesh = m["mesh"]
		mi.set_surface_override_material(0, m["front_mat"])
		mi.set_surface_override_material(1, m["side_mat"])
		_shelf.add_child(mi)
		_carts.append({"mi": mi, "idx": i, "slot": i, "hmm": float(m["hmm"]),
			"mats": [m["front_mat"], m["side_mat"]],
			"side_base": (0.62 if ORDER[i] in TRANSLUCENT else 1.0)})
	_apply_filter(_filter)
	_layout(2.0, -1, 0.0, 0.0, 0.0)

func _menu_style(selected: bool) -> StyleBoxFlat:
	var s := StyleBoxFlat.new()
	if selected:
		s.bg_color = Color(0.16, 0.22, 0.42, 0.95)
	else:
		s.bg_color = Color(1, 1, 1, 0.92)
	s.corner_radius_top_left = 22
	s.corner_radius_top_right = 22
	s.corner_radius_bottom_left = 22
	s.corner_radius_bottom_right = 22
	s.content_margin_left = 20
	s.content_margin_right = 20
	s.content_margin_top = 8
	s.content_margin_bottom = 8
	return s

func _apply_filter(f: int) -> void:
	_filter = f
	_slot_idx.clear()
	for c in _carts:
		var cid: String = ORDER[int(c["idx"])]
		var ok := f == 0 or (f == 1 and cid.begins_with("gb_")) or (f == 2 and cid.begins_with("gba_"))
		if ok:
			c["slot"] = _slot_idx.size()
			_slot_idx.append(int(c["idx"]))
		else:
			c["slot"] = -1
	_count = _slot_idx.size()
	for bi in _menu_btns.size():
		var b := _menu_btns[bi] as Button
		b.add_theme_stylebox_override("normal", _menu_style(bi == f))
		b.add_theme_stylebox_override("hover", _menu_style(bi == f))
		b.add_theme_stylebox_override("pressed", _menu_style(bi == f))
		b.add_theme_color_override("font_color", Color(1, 1, 1) if bi == f else Color(0.12, 0.12, 0.17))
		b.add_theme_color_override("font_hover_color", Color(1, 1, 1) if bi == f else Color(0.12, 0.12, 0.17))
	if _count > 0 and _caption != null:
		var ci := clampi(2, 0, _count - 1)
		_caption.text = "%d / %d　%s" % [ci + 1, _count, NAMES[int(_slot_idx[ci])]]

func build_cart(cid: String):
	var path := "res://meshes/%s.json" % cid
	if not FileAccess.file_exists(path):
		push_error("no mesh json: " + path)
		return null
	var data: Dictionary = JSON.parse_string(FileAccess.get_file_as_string(path))
	var n: int = int(data["n"])
	var verts: Array = data["verts"]
	var uvs: Array = data["uvs"]
	var tris: Array = data["tris"]
	var vcol: Array = data["vcol"]
	var varr := PackedVector3Array()
	var uarr := PackedVector2Array()
	var carr := PackedColorArray()
	for i in verts.size():
		var v: Array = verts[i]
		varr.append(Vector3(float(v[0]), float(v[1]), float(v[2])))
		var u: Array = uvs[i]
		uarr.append(Vector2(float(u[0]), float(u[1])))
		var sc: Array = vcol[i]
		carr.append(Color(float(sc[0]), float(sc[1]), float(sc[2]), 1.0))
	var mesh := ArrayMesh.new()
	for kind in [0, 2]:
		var idx := PackedInt32Array()
		for t in tris:
			if int(t[0]) == kind:
				idx.append(int(t[1]))
				idx.append(int(t[2]))
				idx.append(int(t[3]))
		if idx.is_empty():
			continue
		var arrays := []
		arrays.resize(Mesh.ARRAY_MAX)
		arrays[Mesh.ARRAY_VERTEX] = varr
		arrays[Mesh.ARRAY_TEX_UV] = uarr
		arrays[Mesh.ARRAY_COLOR] = carr
		arrays[Mesh.ARRAY_INDEX] = idx
		mesh.add_surface_from_arrays(Mesh.PRIMITIVE_TRIANGLES, arrays)
	var front_tex: Texture2D = load("res://meshes/%s_front.png" % cid)
	var front_mat := StandardMaterial3D.new()
	front_mat.albedo_texture = front_tex
	front_mat.roughness = 0.35
	front_mat.alpha_scissor_threshold = 0.35
	front_mat.depth_draw_mode = BaseMaterial3D.DEPTH_DRAW_ALWAYS
	front_mat.cull_mode = BaseMaterial3D.CULL_DISABLED
	var side_mat := StandardMaterial3D.new()
	side_mat.vertex_color_use_as_albedo = true
	side_mat.roughness = 0.45
	side_mat.alpha_scissor_threshold = 0.35
	side_mat.depth_draw_mode = BaseMaterial3D.DEPTH_DRAW_ALWAYS
	side_mat.cull_mode = BaseMaterial3D.CULL_DISABLED
	return {"mesh": mesh, "front_mat": front_mat,
		"side_mat": side_mat, "hmm": float(data["hmm"])}

func _ease_out(u: float) -> float:
	return 1.0 - pow(1.0 - u, 3.0)

func _smooth(u: float) -> float:
	u = clampf(u, 0.0, 1.0)
	return u * u * (3.0 - 2.0 * u)

func _layout(pos: float, skip_idx: int, extra_yaw: float, lift: float, sink: float, sway: float = 0.0) -> void:
	var target: int = clampi(int(round(pos)), 0, maxi(0, _count - 1))
	for c in _carts:
		var mi: MeshInstance3D = c["mi"]
		var i: int = c["slot"]
		if i < 0:
			mi.visible = false
			continue
		var rel: float = float(i) - pos
		if abs(rel) > 1.5:
			mi.visible = false
			continue
		mi.visible = true
		if i == skip_idx:
			mi.visible = false
			continue
		var x: float = SPACING * rel * (1.0 + 0.12 * abs(rel))
		var z: float = -DEPTH - DROP * pow(abs(rel), 1.6)
		var fit: float = minf(1.0, 65.5 / float(c["hmm"]))
		var y: float = -38.5 + float(c["hmm"]) * fit / 2.0
		var yaw: float = BASE_YAW + rel * 40.0
		var dy: float = 0.0
		if abs(rel) < 0.5:
			# 中央のカートリッジは常に小さく揺れている（Socket の待機モーション）
			yaw += sway * (0.5 - abs(rel)) * 2.0
			dy += sin(sway * 2.6) * 0.7 * (0.5 - abs(rel)) * 2.0
		if i == target:
			yaw += extra_yaw
			dy += lift - sink
		mi.position = Vector3(x, y + dy, z)
		mi.rotation_degrees = Vector3(BASE_PITCH, yaw, 0)
		mi.scale = Vector3.ONE * fit
		# 隣は薄くする（Socket は左右が背景に溶けるように薄い）。3本表示が基本
		var fade: float
		if abs(rel) <= 1.0:
			fade = 1.0 - 0.22 * abs(rel)
		else:
			fade = maxf(0.0, 0.78 - (abs(rel) - 1.0) * 1.56)
		if i == target and (extra_yaw != 0.0 or lift != 0.0 or sink != 0.0):
			fade = 1.0
		for mi2 in c["mats"].size():
			var m := c["mats"][mi2] as StandardMaterial3D
			# 側面は薄くしにくい（透けた板に見えるため）。特にクリア系の側面は
			# 殻の断面なので、ほぼ不透明のままにする
			var f2 := fade
			if mi2 == 1:
				f2 = (1.0 - (1.0 - fade) * 0.30) * float(c["side_base"])
			if f2 < 0.999:
				m.transparency = BaseMaterial3D.TRANSPARENCY_ALPHA
				m.albedo_color.a = f2
			else:
				m.transparency = BaseMaterial3D.TRANSPARENCY_DISABLED
				m.albedo_color.a = 1.0

func _ease_out_back(u: float) -> float:
	# Socket の切り替え：速く寄って、わずかに行き過ぎてから収まる
	var s := 1.35
	u = clampf(u, 0.0, 1.0)
	return 1.0 + (s + 1.0) * pow(u - 1.0, 3.0) + s * pow(u - 1.0, 2.0)

func _process(delta: float) -> void:
	_frame += 1
	_t += delta
	var sway := sin(_t * 1.5) * 2.2
	if not _clip:
		_layout(2.0, -1, 0.0, 0.0, 0.0, sway)
		if _frame == 5:
			var img := get_viewport().get_texture().get_image()
			img.save_png("/tmp/godot_test.png")
			print("saved /tmp/godot_test.png")
			get_tree().quit()
		return
	# クリップ（48本通し）。各カートリッジ：切り替え 0.40 → 待機 0.45。
	# 差し込み（下に下がる）アニメーションは無し（ユーザー指示 2026-12-05）。
	# 合計 0.45 + 47×0.85 = 40.4 秒
	var t: float = _t
	if t >= _end_t:
		get_tree().quit()
		return
	var pos := 0.0
	var ex := 0.0
	var lift := 0.0
	var sink := 0.0
	var skip := -1
	var k := 0
	var tt := t
	if _menu_demo:
		# メニューの動作確認用：すべて → ゲームボーイ → アドバンス と自動で切り替える
		var desired := clampi(int(t / 2.2), 0, 2)
		if desired != _seg_filter:
			_apply_filter(desired)
			_seg_filter = desired
			_seg_start = t
		tt = t - _seg_start
	var done := false
	while true:
		if k > 0:
			# 切り替え（Socket と同じ速さ・収まり方）
			if tt < 0.40:
				pos = float(k - 1) + _ease_out_back(tt / 0.40)
				break
			tt -= 0.40
		if tt < 0.45:
			pos = float(k)
			break
		tt -= 0.45
		skip = k
		k += 1
		if k >= _count:
			done = true
			break
	if done:
		get_tree().quit()
		return
	_layout(pos, skip, ex, lift, sink, sway)
	var ci := clampi(int(round(pos)), 0, maxi(0, _count - 1))
	if _count > 0:
		_caption.text = "%d / %d　%s" % [ci + 1, _count, NAMES[int(_slot_idx[ci])]]
