extends Node3D
# カートリッジ棚（Godot 3D）。メッシュは Python（render3d.py）で
# 表写真の輪郭から押し出したプリズム。表・裏・側面の3面を持つ。
#
# 棚に出るゲームは、menu_bridge.gd の set_games() でアプリから
# 渡された一覧だけ（組み込みの一覧は無い）。set_games() が呼ばれる
# までは棚に何も出ない。各ゲームのラベルは、メッシュとは別の
# 「ラベルの板」に label_path の画像を貼る。label_path が無い・
# 読めないときは、紺地に白字でゲーム名を描いた板になる。
#
# 操作: 指（横へ送る＝ドラッグ+吸着、真ん中を押す＝遊ぶ、真ん中を
# 長押し＝メニュー、左右を押す＝そのカートリッジを選ぶ、タブ＝
# 絞り込み、歯車＝設定）と、コントローラー/キー（左右・L/R＝移動、
# A＝遊ぶ、X＝メニュー、Y＝絞り込み切り替え）。結果はすべて
# menu_bridge.gd 経由でアプリへ返す。
#
# 確認用: --demo（サンプル一覧で棚を作る。--label1/--label2 で
# ラベル画像のパスを渡せる）、--clip（デモを自動で送って録画）、
# --still パス（静止画を保存して終了）、--pos N（静止画の初期位置）、
# --len N（録画の長さの上書き）。

const MenuBridge = preload("res://menu_bridge.gd")
const MenuTabs = preload("res://menu_tabs.gd")
const MenuSettingsButton = preload("res://menu_settings_button.gd")

const TRANSLUCENT := ["gb_clear", "gb_clear_blue", "gb_clear_pink", "gb_clear_purple", "gb_crystal", "gb_camera_clearpurple", "gba_clear", "gba_gyro_smoke", "gb_tilt_pink", "gba_ruby", "gba_sapphire", "gba_emerald", "gba_firered", "gba_leafgreen", "gb_dq3", "gb_cheechai", "gb_tilt_dark"]
const DEPTH := 205.0
const SCALE := 0.1
const FILTER_IDS := ["all", "fav", "GB", "GBC", "GBA"]
const LONG_PRESS_MSEC := 500
const TAP_MAX_MOVE := 14.0
# 長押しの保持半径（棚の座標）。押してからこの範囲を超えて動いたら
# スワイプ（送り）とみなし、範囲内なら指の微振れでも長押しが成立する。
# 前は 14 を超えた時点で送り扱いになり、実機の指では 500ms のあいだに
# ほぼ必ず超えてしまうため、長押しの掴みが成立しなかった。
const HOLD_RADIUS := 44.0

# カートリッジ用シェーダ。テクスチャ面（表・裏・ラベルの板）と
# 頂点色面（側面）で共用。自幅に対するグラデーションフェード
# （内側は濃く、外端で消える）と、可視ゲート（最大3つまで表示）を
# uniform で受ける。
const CART_SHADER := """
shader_type spatial;
render_mode cull_disabled, depth_draw_always;
uniform sampler2D albedo_tex : source_color;
uniform vec4 albedo_color : source_color = vec4(1.0, 1.0, 1.0, 1.0);
uniform float use_tex = 0.0;
uniform float rough = 0.4;
uniform float fade_amount = 0.0;
uniform float fade_dir = 1.0;
uniform float center_x = 0.0;
uniform float half_w = 30.0;
uniform float gate = 1.0;
varying float v_local_x;
void vertex() {
	v_local_x = VERTEX.x;
}
void fragment() {
	vec3 base;
	if (use_tex > 0.5) {
		vec4 tex = texture(albedo_tex, UV);
		if (tex.a < 0.35) {
			discard;
		}
		base = tex.rgb;
	} else {
		base = COLOR.rgb;
	}
	float t = clamp(((v_local_x - center_x) * fade_dir / half_w) * 0.5 + 0.5, 0.0, 1.0);
	float prof = 1.0 - smoothstep(0.05, 0.95, t);
	float grad = mix(1.0, prof, fade_amount);
	ALBEDO = base * albedo_color.rgb;
	ALPHA = albedo_color.a * grad * gate;
	ROUGHNESS = rough;
	SPECULAR = 0.5;
}
"""

# 下の名前の札の高さと、画面の下からの位置。UI とカートリッジのすき間
const CAPTION_H := 60.0
const CAPTION_BOTTOM := 84.0
const UI_GAP := 12.0

var bridge: Node

var _font: Font
var _camera: Camera3D
var _caption: Label
var _tabs: RefCounted
var _gear_btn: Button
var _shelf: Node3D
var _cart_shader: Shader = null

var _games: Array = []
var _filter := "all"
var _view: Array = []          # 絞り込み後の一覧（要素は Dictionary）
var _carts: Array = []         # _view と同じ並びの描画物
var _mesh_cache := {}          # color_id -> メッシュ等のキャッシュ
var _name_tex_cache := {}      # 名前入りラベルテクスチャのキャッシュ
var _rebuild_gen := 0
var _built := false

var _pos := 0.0
var _target := 0
var _anim_active := false
var _anim_from := 0.0
var _anim_to := 0.0
var _anim_t := 0.0
var _anim_dur := 1.2
var _last_vp := Vector2.ZERO
var _filter_gen := 0
var _label_tex_cache := {}
var _last_sa := Rect2i()
var _last_tap_msec := -100000
var _last_tap_index := -1

# 棚全体の縦位置（_fit_shelf_y が画面サイズに合わせて直す）
var _shelf_dy := -6.3
# 横幅に合わせた大きさの係数（縦長画面で中央がはみ出さないため）
var _fit := 1.0

# 入力の状態
var _pressing := false
var _press_pos := Vector2.ZERO
var _press_last_pos := Vector2.ZERO
var _press_msec := 0
var _press_hit := -2           # -2=UI/無効, -1=空き, 0以上=view index
var _press_index := 0          # タッチのときの掴んでいる指番号（別の指のイベントでは状態を変えない）
var _touch_down := false       # タッチ経路が押されているか
var _mouse_down := false       # マウス経路が押されているか
var _dragging := false
var _drag_start_pos := 0.0
var _long_fired := false
var _grabbing := false         # 長押しで掴んで並べ替え中
var _grab_moved := false       # 掴んでから隣と入れ替えたか（入れ替えなければ離したときにメニューを開く）
var _grab_start_index := 0     # 掴んだ時点での view index

# 確認用モード
var _demo := false
var _clip := false
var _still_path := ""
var _test_pos := 0.0
var _len := -1.0
var _t := 0.0
var _frame := 0
var _demo_next_move := -1.0
var _demo_moves_done := 0
var _pending_filter := ""
var _built_frames := 0

func _ready() -> void:
	var args := OS.get_cmdline_user_args()
	_demo = "--demo" in args
	_clip = "--clip" in args
	var ai := args.find("--len")
	if ai >= 0 and ai + 1 < args.size():
		_len = float(args[ai + 1])
	var pi := args.find("--pos")
	if pi >= 0 and pi + 1 < args.size():
		_test_pos = float(args[pi + 1])
	var si := args.find("--still")
	if si >= 0 and si + 1 < args.size():
		_still_path = args[si + 1]
	# テスト用: --filter GB のようにすると、組み上がった後にその
	# 絞り込みを適用した状態で静止画を撮れる
	var fi := args.find("--filter")
	if fi >= 0 and fi + 1 < args.size():
		_pending_filter = args[fi + 1]
	# フォントは OS のシステムフォント（.ttc は同梱しない）
	var sysfont := SystemFont.new()
	_font = sysfont
	# 漢字は、日本語の書体をはっきり探して使う（何も指定しないと漢字の書体が見つからず、「金銀」「完成版」などが
	# 四角い箱（文字化け）になっていた）。見つかった日本語の書体を先に使い、ない文字だけふつうの書体で出す
	var jp := _japanese_font()
	if jp != null:
		jp.fallbacks = [sysfont]
		_font = jp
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
	# 正面からの弱い補助光
	var fill := DirectionalLight3D.new()
	fill.rotation_degrees = Vector3(-18, 0, 0)
	fill.light_energy = 0.12
	fill.shadow_enabled = false
	add_child(fill)
	# 背景（壁紙）：フロントエンドの Stock と同じく無地＋ドットのみ
	var bg_img := Image.create(1280, 640, false, Image.FORMAT_RGB8)
	var base_c := Color(0.945, 0.945, 0.965)
	bg_img.fill(base_c)
	for y in 640:
		for x in 1280:
			if x % 16 >= 7 and x % 16 <= 8 and y % 16 >= 7 and y % 16 <= 8:
				bg_img.set_pixel(x, y, base_c.lerp(Color(0.62, 0.68, 0.82), 0.45))
	var bg_tex := ImageTexture.create_from_image(bg_img)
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
	# 床（壁と同じ無地＋ドットのみ）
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
	floor_mi.position = Vector3(0, -38.05, -20)
	add_child(floor_mi)
	# カメラ（FOV 約26度）
	_camera = Camera3D.new()
	_camera.fov = 26.0
	_camera.position = Vector3(0, 0.4, 1.5)
	add_child(_camera)
	_camera.look_at(Vector3(0, -0.8, -20.5), Vector3.UP)
	# UI レイヤー
	var layer := CanvasLayer.new()
	add_child(layer)
	# 下部の白いピル（ゲーム名表示）
	_caption = Label.new()
	_caption.add_theme_font_override("font", _font)
	_caption.add_theme_font_size_override("font_size", 36)
	_caption.add_theme_color_override("font_color", Color(0.12, 0.12, 0.17))
	_caption.text = ""
	_caption.horizontal_alignment = HORIZONTAL_ALIGNMENT_CENTER
	_caption.vertical_alignment = VERTICAL_ALIGNMENT_CENTER
	var sb := StyleBoxFlat.new()
	sb.bg_color = Color(1, 1, 1, 0.92)
	sb.corner_radius_top_left = 32
	sb.corner_radius_top_right = 32
	sb.corner_radius_bottom_left = 32
	sb.corner_radius_bottom_right = 32
	sb.content_margin_left = 28
	sb.content_margin_right = 28
	_caption.add_theme_stylebox_override("normal", sb)
	layer.add_child(_caption)
	# 左上の絞り込みタブ（押せる。作る処理は menu_tabs.gd）
	_tabs = MenuTabs.new()
	_tabs.build_tabs(_font, layer, _on_tab_pressed)
	# 右上の設定ギアボタン（押せる。作る処理は menu_settings_button.gd）
	_gear_btn = MenuSettingsButton.build_button(layer, _on_gear_pressed)
	# 棚
	_shelf = Node3D.new()
	_shelf.scale = Vector3.ONE * SCALE
	add_child(_shelf)
	# 橋渡しノード（アプリとの窓口）
	bridge = MenuBridge.new()
	bridge.name = "MenuBridge"
	add_child(bridge)
	bridge.bind_shelf(self)
	# 画面サイズ変更への追従
	get_window().size_changed.connect(_on_viewport_resized)
	_on_viewport_resized()
	# 確認用デモ: サンプル一覧で棚を作る
	if _demo:
		bridge.set_games(_demo_games(args))

func _demo_games(args: Array) -> Array:
	var label1 := ""
	var label2 := ""
	var i1 := args.find("--label1")
	if i1 >= 0 and i1 + 1 < args.size():
		label1 = args[i1 + 1]
	var i2 := args.find("--label2")
	if i2 >= 0 and i2 + 1 < args.size():
		label2 = args[i2 + 1]
	return [
		{"name": "ポケットモンスター サファイア", "platform": "GBA", "color_id": "gba_sapphire", "label_path": label1},
		{"name": "スーパーマリオアドバンス", "platform": "GBA", "color_id": "gba_yellow", "label_path": label2},
		{"name": "カードヒーロー", "platform": "GB", "color_id": "gb_black", "label_path": ""},
		{"name": "ポケットモンスター クリスタル", "platform": "GBC", "color_id": "gb_crystal", "label_path": ""},
		{"name": "まわるメイドインワリオ", "platform": "GBA", "color_id": "gba_gyro_white", "label_path": ""},
	]

# --- menu_bridge.gd からの委譲先 ------------------------------------

# 一覧を受け取って棚を組み直す（この一覧だけが並ぶ）。
func apply_games(games: Array) -> void:
	# 渡された一覧の中での位置を _oid として付けておく（ドラッグ並べ替えの結果をアプリへ返すときに使う）
	for i in games.size():
		(games[i] as Dictionary)["_oid"] = i
	# 同じ一覧（名前・機種・色が同じ）なら組み直さない。ラベルの画像だけ変わったものは、その板だけ貼り替える
	# （起動時に同じ一覧が 2 回届く・あとから画像が取れたときに、全部組み直してちらついていた）
	if _games.size() == games.size() and _games.size() > 0:
		var same := true
		for i in games.size():
			var a: Dictionary = _games[i]
			var b: Dictionary = games[i]
			if str(a.get("name", "")) != str(b.get("name", "")) or str(a.get("platform", "")) != str(b.get("platform", "")) or str(a.get("color_id", "")) != str(b.get("color_id", "")) or bool(a.get("fav", false)) != bool(b.get("fav", false)):
				same = false
				break
		if same:
			for i in games.size():
				var a: Dictionary = _games[i]
				var np := str((games[i] as Dictionary).get("label_path", ""))
				if str(a.get("label_path", "")) != np:
					a["label_path"] = np
					_refresh_label(a)
			_update_fav_tab()
			return
	_games = games.duplicate()
	_update_fav_tab()
	_rebuild()
	_on_viewport_resized()

# お気に入りタブの出し入れ（一覧にお気に入りが 1 本でもあれば出す）。
# お気に入りが無くなって、お気に入りの絞り込みのままだったら「すべて」に戻す。
func _update_fav_tab() -> void:
	var has_fav := false
	for g in _games:
		if bool((g as Dictionary).get("fav", false)):
			has_fav = true
			break
	if _tabs != null and _tabs.set_fav_visible(has_fav):
		_on_viewport_resized()
	if not has_fav and _filter == "fav":
		apply_filter("all")

# 1 本のラベルの板だけ貼り替える（できあがっている分だけ）
func _refresh_label(entry: Dictionary) -> void:
	for c in _carts:
		var vi := int(c.get("vi", -1))
		if vi < 0 or vi >= _view.size() or _view[vi] != entry:
			continue
		var tex = await _label_texture(entry, float(c.get("aspect", 1.0)))
		if is_instance_valid(c["mi"]):
			(c["mats"][3] as ShaderMaterial).set_shader_parameter("albedo_tex", tex)

# 絞り込みを変えて棚を組み直す（タブの選択表示も合わせる）。
func apply_filter(filter_id: String) -> void:
	if filter_id not in FILTER_IDS:
		filter_id = "all"
	_filter = filter_id
	var ti: int = _tabs.index_of(filter_id)
	_tabs.select(ti if ti >= 0 else 0)
	# 何度も続けて押されたときに、そのたびに組み直すと重なって落ちていたので、押し終わって少ししてから 1 回だけ組み直す
	_filter_gen += 1
	var g := _filter_gen
	await get_tree().create_timer(0.15).timeout
	if g == _filter_gen:
		_rebuild()

# 選択を前後に動かす。
func move_selection(delta: int) -> void:
	if _view.is_empty():
		return
	var nt := clampi(_target + delta, 0, _view.size() - 1)
	if nt == _target:
		return
	_target = nt
	_start_anim(float(nt))
	_sync_current()

# view の中の index を選ぶ（左右のカートリッジを押したとき）。
func select_view_index(vi: int) -> void:
	if vi < 0 or vi >= _view.size() or vi == _target:
		return
	_target = vi
	_start_anim(float(vi))
	_sync_current()

# 真ん中を押した（遊ぶ）。
func choose_current() -> void:
	if _view.is_empty():
		return
	var entry: Dictionary = _view[_target]
	bridge.notify_chosen(int(entry["_full"]), entry)

# 真ん中を長押しした（メニュー）。
func long_press_current() -> void:
	if _view.is_empty():
		return
	var entry: Dictionary = _view[_target]
	bridge.notify_long_pressed(int(entry["_full"]), entry)

# 長押しで掴む（並べ替え）。掴んだカートリッジを真ん中へ寄せ、ドラッグで隣と入れ替える。
# 動かさずに離したら、今まで通りメニューを開く（_end_press で判断する）
func _start_grab() -> void:
	if _press_hit < 0 or _press_hit >= _view.size():
		return
	_grabbing = true
	_grab_moved = false
	_grab_start_index = _press_hit
	_target = _press_hit
	_start_anim(float(_target))
	_sync_current()

# 掴んでいるカートリッジを、棚の移動（_pos のずれ）に合わせて隣と入れ替える
func _grab_follow() -> void:
	var desired := clampi(_grab_start_index + int(round(_pos - _drag_start_pos)), 0, maxi(0, _view.size() - 1))
	while _target < desired:
		if not _grab_swap(1):
			break
	while _target > desired:
		if not _grab_swap(-1):
			break

func _grab_swap(dir: int) -> bool:
	var j := _target + dir
	if j < 0 or j >= _view.size():
		return false
	var tmp: Dictionary = _view[_target]
	_view[_target] = _view[j]
	_view[j] = tmp
	for c in _carts:
		var vi := int(c.get("vi", -1))
		if vi == _target:
			c["vi"] = j
		elif vi == j:
			c["vi"] = _target
	_target = j
	_grab_moved = true
	_sync_current()
	return true

# 並べ替え終わり：表示中（タブで絞った分）の順序を全体の一覧へ反映し、アプリへ知らせる（保存はアプリ側）
func _finish_grab() -> void:
	# 要素の同一性は _oid（渡された一覧の中での位置）で見る。_full は _view 側の複製にだけ付くので使えない
	var in_view := {}
	for e in _view:
		in_view[int(e.get("_oid", -1))] = true
	var vi := 0
	var merged: Array = []
	for e in _games:
		if vi < _view.size() and in_view.has(int(e.get("_oid", -1))):
			merged.append(_view[vi])
			vi += 1
		else:
			merged.append(e)
	_games = merged
	# _full は _games の中での位置なので振り直す
	for i in _games.size():
		(_games[i] as Dictionary)["_full"] = i
	var order: Array = []
	for e in _games:
		order.append(int(e.get("_oid", -1)))
	var focus_oid := -1
	if _target >= 0 and _target < _view.size():
		focus_oid = int(_view[_target].get("_oid", -1))
	bridge.notify_order_changed(order, focus_oid)

# 歯車が押された（設定）。
var _settings_msec := -100000
func open_settings() -> void:
	# 二重に送らない（ボタンの部品とタップの判定の両方から来ることがある）
	var now := Time.get_ticks_msec()
	if now - _settings_msec < 800:
		return
	_settings_msec = now
	bridge.notify_settings()

# --- UI コールバック --------------------------------------------------

func _on_tab_pressed(ti: int) -> void:
	bridge.set_filter(_tabs.filter_id_at(ti))

func _on_gear_pressed() -> void:
	open_settings()

func _cycle_filter() -> void:
	step_filter(1)

# 絞り込みを前後に変える（コントローラーの L・R）。今出ているタブの範囲で回す
# （お気に入りが無いときは、お気に入りの絞り込みには行かない）。
func step_filter(d: int) -> void:
	var ids: Array = _tabs.filter_ids()
	if ids.is_empty():
		return
	var i: int = ids.find(_filter)
	if i < 0:
		i = 0
	var n: int = ids.size()
	bridge.set_filter(str(ids[((i + d) % n + n) % n]))

# --- 棚の組み直し ------------------------------------------------------

func _filtered_games() -> Array:
	var out: Array = []
	for i in _games.size():
		var g: Dictionary = _games[i]
		var hit := false
		if _filter == "all":
			hit = true
		elif _filter == "fav":
			hit = bool(g.get("fav", false))
		else:
			hit = str(g.get("platform", "")) == _filter
		if hit:
			var e: Dictionary = g.duplicate()
			e["_full"] = i
			out.append(e)
	return out

func _rebuild() -> void:
	_rebuild_gen += 1
	var gen := _rebuild_gen
	var new_view := _filtered_games()
	var new_target := clampi(_target, 0, maxi(0, new_view.size() - 1))
	if _demo and _test_pos > 0.0:
		new_target = clampi(int(_test_pos), 0, maxi(0, new_view.size() - 1))
	# 新しい一覧を作り終えるまで、今出ているカートリッジはそのまま残す。
	# 前は最初に全部消してから 1 本ずつ作り直していたので、並べ替えのたびに棚が一瞬真っ白になっていた
	var order := range(new_view.size())
	order.sort_custom(func(a, b): return absi(a - new_target) < absi(b - new_target))
	var pending: Dictionary = {}   # vi → 作り終えた描画物（まだ画面には出していない）
	var swapped := false
	var made := 0
	for vi in order:
		var built = await _build_entry(new_view[vi])
		made += 1
		if made % 2 == 0 and absi(vi - new_target) > 2:
			await get_tree().process_frame
		if gen != _rebuild_gen:
			# 組み直しが始まった：作りかけは捨てる（残すと、続けて押すたびにたまっていた）
			if built != null:
				(built["mi"] as MeshInstance3D).queue_free()
			for k in pending.keys():
				(pending[k]["mi"] as MeshInstance3D).queue_free()
			return
		if built == null:
			continue
		built["vi"] = vi
		# 並べる前の形（場所・大きさが決まっていない）を出さない
		(built["mi"] as MeshInstance3D).visible = false
		if swapped:
			_shelf.add_child(built["mi"])
			_carts.append(built)
			_layout(_pos)
		else:
			pending[vi] = built
			# 見えている範囲（真ん中と両隣）がそろったら、そこで今の表示と入れ替える
			var ready := true
			for k in range(maxi(0, new_target - 2), mini(new_view.size() - 1, new_target + 2) + 1):
				if not pending.has(k):
					ready = false
					break
			if ready:
				_swap_in(new_view, new_target, pending)
				pending.clear()
				swapped = true
	if not swapped:
		_swap_in(new_view, new_target, pending)
		pending.clear()
	_layout(_pos)
	_sync_current()
	_fit_shelf_y()
	_built = true
	_built_frames = 0
	if _pending_filter != "":
		var pf := _pending_filter
		_pending_filter = ""
		bridge.set_filter(pf)
	if _demo and _clip:
		_demo_next_move = _t + 2.0

# 作り終えた新しいカートリッジと、今出ているものを入れ替える（この瞬間までは今の表示が残る）
func _swap_in(new_view: Array, new_target: int, pending: Dictionary) -> void:
	_grabbing = false
	# 棚が作り直されたら、進行中の押下・ドラッグも終わりにする。前の並びに対する
	# _press_hit や _drag_start_pos が新しい並びに残ると、関係ないカートリッジを
	# 掴んだり、ずれた基点で送ったりする
	_pressing = false
	_dragging = false
	_long_fired = false
	_touch_down = false
	_mouse_down = false
	for c in _carts:
		(c["mi"] as MeshInstance3D).queue_free()
	_carts.clear()
	_view = new_view
	_target = new_target
	_pos = float(_target)
	_anim_active = false
	for k in pending.keys():
		var built: Dictionary = pending[k]
		_shelf.add_child(built["mi"])
		_carts.append(built)
	_layout(_pos)
	_sync_current()

# 1 本分の描画物を作る（メッシュ本体 + ラベルの板）。
func _build_entry(entry: Dictionary):
	var cid := str(entry.get("color_id", ""))
	var data = _mesh_data(cid)
	if data == null:
		push_error("unknown color_id: " + cid)
		return null
	var mi := MeshInstance3D.new()
	mi.mesh = data["mesh"]
	if _cart_shader == null:
		_cart_shader = Shader.new()
		_cart_shader.code = CART_SHADER
	var front_mat := ShaderMaterial.new()
	front_mat.shader = _cart_shader
	front_mat.set_shader_parameter("albedo_tex", data["front_tex"])
	front_mat.set_shader_parameter("use_tex", 1.0)
	front_mat.set_shader_parameter("rough", 0.35)
	front_mat.set_shader_parameter("center_x", data["cx"])
	front_mat.set_shader_parameter("half_w", data["hw"])
	var back_mat := ShaderMaterial.new()
	back_mat.shader = _cart_shader
	back_mat.set_shader_parameter("albedo_tex", data["back_tex"])
	back_mat.set_shader_parameter("use_tex", 1.0)
	back_mat.set_shader_parameter("rough", 0.35)
	back_mat.set_shader_parameter("center_x", data["cx"])
	back_mat.set_shader_parameter("half_w", data["hw"])
	var side_mat := ShaderMaterial.new()
	side_mat.shader = _cart_shader
	side_mat.set_shader_parameter("use_tex", 0.0)
	side_mat.set_shader_parameter("rough", 0.45)
	side_mat.set_shader_parameter("center_x", data["cx"])
	side_mat.set_shader_parameter("half_w", data["hw"])
	mi.set_surface_override_material(0, front_mat)
	mi.set_surface_override_material(1, back_mat)
	mi.set_surface_override_material(2, side_mat)
	# ラベルの板（メッシュとは別。label_path の画像を貼る）
	var plate := MeshInstance3D.new()
	plate.mesh = data["plate_mesh"]
	var plate_mat := ShaderMaterial.new()
	plate_mat.shader = _cart_shader
	plate_mat.set_shader_parameter("use_tex", 1.0)
	plate_mat.set_shader_parameter("rough", 0.35)
	plate_mat.set_shader_parameter("center_x", data["cx"])
	plate_mat.set_shader_parameter("half_w", data["hw"])
	plate_mat.set_shader_parameter("albedo_tex", await _label_texture(entry, float(data["label_aspect"])))
	plate.material_override = plate_mat
	mi.add_child(plate)
	return {"mi": mi, "hmm": float(data["hmm"]), "wmm": float(data["wmm"]),
		"ai": float(data["ai"]),
		"aspect": float(data["label_aspect"]),
		"mats": [front_mat, back_mat, side_mat, plate_mat],
		"side_base": (0.62 if cid in TRANSLUCENT else 1.0)}

# ラベルの板に貼るテクスチャ: label_path の画像。無い・読めない
# ときは紺地に白字でゲーム名を描いたものを作る。
func _label_texture(entry: Dictionary, aspect: float) -> Texture2D:
	var path := str(entry.get("label_path", ""))
	if path != "":
		# 同じ画像は読み直さない（絞り込みを変えるたびに全部読み直していた）
		if _label_tex_cache.has(path):
			return _label_tex_cache[path]
		# v1.13.1：画像の読み込みと縮小は裏のスレッドで（画面の流れの中でしていて、ラベルが届くたびに一瞬かくついていた）
		var holder := {"img": null}
		var tid := WorkerThreadPool.add_task(func():
			var im := Image.load_from_file(path)
			if im != null and not im.is_empty():
				# 大きすぎる画像は小さくしてから使う（メモリを使いすぎて落ちないように）
				if im.get_width() > 1024 or im.get_height() > 1024:
					var k := 1024.0 / float(maxi(im.get_width(), im.get_height()))
					im.resize(maxi(1, int(im.get_width() * k)), maxi(1, int(im.get_height() * k)), Image.INTERPOLATE_BILINEAR)
				holder["img"] = im
		)
		while not WorkerThreadPool.is_task_completed(tid):
			await get_tree().process_frame
		WorkerThreadPool.wait_for_task_completion(tid)
		if _label_tex_cache.has(path):
			return _label_tex_cache[path]
		var img = holder["img"]
		if img != null:
			var tex := ImageTexture.create_from_image(img)
			_label_tex_cache[path] = tex
			return tex
	return await _name_texture(str(entry.get("name", "")), aspect)

# 紺地に白字でゲーム名を描いたテクスチャ（フォントは SystemFont）。
func _name_texture(game_name: String, aspect: float) -> Texture2D:
	var key := game_name + "|" + str(snappedf(aspect, 0.01))
	if _name_tex_cache.has(key):
		return _name_tex_cache[key]
	var w := 512
	var h := clampi(int(round(float(w) * aspect)), 96, 512)
	var vp := SubViewport.new()
	vp.size = Vector2i(w, h)
	vp.transparent_bg = false
	vp.render_target_update_mode = SubViewport.UPDATE_ONCE
	vp.gui_disable_input = true
	var rect := ColorRect.new()
	rect.color = Color(0.07, 0.10, 0.30)
	rect.set_anchors_preset(Control.PRESET_FULL_RECT)
	vp.add_child(rect)
	var lab := Label.new()
	lab.text = game_name
	lab.add_theme_font_override("font", _font)
	lab.add_theme_font_size_override("font_size", clampi(int(float(h) * 0.26), 20, 110))
	lab.add_theme_color_override("font_color", Color(1, 1, 1))
	lab.horizontal_alignment = HORIZONTAL_ALIGNMENT_CENTER
	lab.vertical_alignment = VERTICAL_ALIGNMENT_CENTER
	lab.autowrap_mode = TextServer.AUTOWRAP_WORD_SMART
	lab.set_anchors_preset(Control.PRESET_FULL_RECT)
	vp.add_child(lab)
	add_child(vp)
	await get_tree().process_frame
	await get_tree().process_frame
	var img := vp.get_texture().get_image()
	var tex := ImageTexture.create_from_image(img)
	vp.queue_free()
	_name_tex_cache[key] = tex
	return tex

# color_id のメッシュ一式（本体メッシュ・ラベルの板・表裏テクスチャ・
# 姿勢の膨張率 ai）を読み、キャッシュする。
func _mesh_data(cid: String):
	if _mesh_cache.has(cid):
		return _mesh_cache[cid]
	var path := "res://meshes/%s.json" % cid
	if not FileAccess.file_exists(path):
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
	var min_x := 1.0e9
	var max_x := -1.0e9
	var min_y := 1.0e9
	var max_y := -1.0e9
	var min_z := 1.0e9
	var max_z := -1.0e9
	for i in verts.size():
		var v: Array = verts[i]
		varr.append(Vector3(float(v[0]), float(v[1]), float(v[2])))
		min_x = minf(min_x, float(v[0]))
		max_x = maxf(max_x, float(v[0]))
		min_y = minf(min_y, float(v[1]))
		max_y = maxf(max_y, float(v[1]))
		min_z = minf(min_z, float(v[2]))
		max_z = maxf(max_z, float(v[2]))
		var u: Array = uvs[i]
		uarr.append(Vector2(float(u[0]), float(u[1])))
		var sc: Array = vcol[i]
		carr.append(Color(float(sc[0]), float(sc[1]), float(sc[2]), 1.0))
	var mesh := ArrayMesh.new()
	for kind in 3:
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
	var cx := (min_x + max_x) / 2.0
	var hw := (max_x - min_x) / 2.0
	# 中央姿勢（yaw -18° / pitch -10° / roll -4°）での見かけの高さの
	# 膨張率 ai（見かけの高さを全カートリッジ 0.46H に揃えるため）
	var pose := Basis.from_euler(Vector3(deg_to_rad(-10.0), deg_to_rad(-18.0), deg_to_rad(-4.0)))
	var mn_y := 1.0e9
	var mx_y := -1.0e9
	for cxx in [min_x, max_x]:
		for cyy in [min_y, max_y]:
			for czz in [min_z, max_z]:
				var tp: Vector3 = pose * Vector3(cxx, cyy, czz)
				mn_y = minf(mn_y, tp.y)
				mx_y = maxf(mx_y, tp.y)
	var ai := (mx_y - mn_y) / (max_y - min_y)
	# ラベルの板: carts.json 由来の四隅 (label_quad_mm) と面の高さ
	# グリッド (label_z) から、殻の表面に沿う格子を作り、表面から
	# 0.15mm だけ浮かせる
	var quad: Array = data["label_quad_mm"]
	var lz: Array = data["label_z"]
	var seg := 10
	var q_x0 := 1.0e9
	var q_x1 := -1.0e9
	var q_y0 := 1.0e9
	var q_y1 := -1.0e9
	for c in quad:
		q_x0 = minf(q_x0, float(c[0]))
		q_x1 = maxf(q_x1, float(c[0]))
		q_y0 = minf(q_y0, float(c[1]))
		q_y1 = maxf(q_y1, float(c[1]))
	q_x0 -= 0.4
	q_x1 += 0.4
	q_y0 -= 0.4
	q_y1 += 0.4
	var pverts := PackedVector3Array()
	var puvs := PackedVector2Array()
	var pnorm := PackedVector3Array()
	for gy in seg + 1:
		for gx in seg + 1:
			var u := float(gx) / float(seg)
			var v := float(gy) / float(seg)
			# 四隅は写真から取った値でゆがんでいて、ラベルが殻に対して斜めにずれていた（明るいラベルで目立つ）。
			# 四隅をすべて含む、殻にまっすぐな長方形にする（少しだけ広げて、下の紺色がはみ出さないように）
			var px := lerpf(q_x0, q_x1, u)
			var py := lerpf(q_y1, q_y0, v)
			var pz := float(lz[gy * (seg + 1) + gx]) + 0.15
			pverts.append(Vector3(px, py, pz))
			puvs.append(Vector2(u, v))
			pnorm.append(Vector3(0, 0, 1))
	var pidx := PackedInt32Array()
	for gy in seg:
		for gx in seg:
			var a := gy * (seg + 1) + gx
			var b := a + 1
			var c := a + seg + 1
			var d := c + 1
			pidx.append_array([a, c, b, b, c, d])
	var parrays := []
	parrays.resize(Mesh.ARRAY_MAX)
	parrays[Mesh.ARRAY_VERTEX] = pverts
	parrays[Mesh.ARRAY_TEX_UV] = puvs
	parrays[Mesh.ARRAY_NORMAL] = pnorm
	parrays[Mesh.ARRAY_INDEX] = pidx
	var plate_mesh := ArrayMesh.new()
	plate_mesh.add_surface_from_arrays(Mesh.PRIMITIVE_TRIANGLES, parrays)
	var lmm: Array = data["label_mm"]
	var out := {"mesh": mesh, "plate_mesh": plate_mesh,
		"front_tex": load("res://meshes/%s_front.png" % cid),
		"back_tex": load("res://meshes/%s_back.png" % cid),
		"hmm": float(data["hmm"]), "wmm": float(data["wmm"]), "ai": ai,
		"cx": cx, "hw": hw,
		"label_aspect": float(lmm[3]) / maxf(float(lmm[2]), 0.001)}
	_mesh_cache[cid] = out
	return out

# --- レイアウト ---------------------------------------------------------
# フロントエンド Stock と同じ横並びレイアウト:
#   中央のカートリッジ: 見かけの高さが画面の約 0.46H になるスケール
#   （姿勢の膨張率 ai で割り戻し、全カートリッジで揃える）。
#   平らな正面ではなく 3D の角度付き: yaw -18°（左側が手前）、
#   pitch -10°（上が奥）、roll -4°。停止中は完全に静止。
#   隣は中央から ±65.6 ローカル、大きさは中央の約 0.63 倍、
#   正面向き・平らで、外側へグラデーションで薄くなる。
#   見えるのは常に 3 つまで（|o| >= 1.5 は完全に透明）。
func _layout(pos: float) -> void:
	for c in _carts:
		var mi: MeshInstance3D = c["mi"]
		var o: float = float(c["vi"]) - pos
		var ao := absf(o)
		var gate := 1.0
		if o < -1.0:
			gate = clampf(1.0 - (ao - 1.0) / 0.5, 0.0, 1.0)
		elif o > 1.0:
			gate = clampf((1.5 - o) / 0.5, 0.0, 1.0)
		if gate <= 0.0:
			mi.visible = false
			continue
		mi.visible = true
		var f := clampf(ao, 0.0, 1.0)
		var ai := float(c["ai"])
		var hi := 46.78 / ai * _fit
		var ki := 0.630 * ai
		var scl := 1.0 - (1.0 - ki) * f
		var dz := ao * 10.0 + maxf(0.0, -o) * 6.0
		var comp := (220.0 + dz) / 220.0
		var s := hi * scl * comp / float(c["hmm"])
		# 掴んでいるカートリッジは少し大きく、少し浮かせて描く
		var lift := 0.0
		if _grabbing and int(c.get("vi", -1)) == _target:
			s *= 1.06
			lift = 3.0
		var x := o * 65.6 * comp
		var yaw := -18.0 * (1.0 - f)
		var pitch := -10.0 * (1.0 - f)
		var roll := -4.0 * (1.0 - f)
		mi.position = Vector3(x, _shelf_dy + 0.15 - 1.2 * f + lift, -DEPTH - dz)
		mi.rotation_degrees = Vector3(pitch, yaw, roll)
		mi.scale = Vector3(s, s, s)
		var fade := clampf((ao - 0.15) / 0.85, 0.0, 1.0)
		var bright := 0.62 + 0.38 * absf(cos(deg_to_rad(yaw)))
		for mi2 in c["mats"].size():
			var m := c["mats"][mi2] as ShaderMaterial
			var a := 1.0
			var b := bright
			if mi2 == 2:
				a = float(c["side_base"])
				b = 0.96
			m.set_shader_parameter("albedo_color", Color(b, b, b, a))
			m.set_shader_parameter("fade_amount", fade)
			m.set_shader_parameter("fade_dir", 1.0 if o >= 0.0 else -1.0)
			m.set_shader_parameter("gate", gate)

func _sync_current() -> void:
	if _view.is_empty():
		_caption.text = ""
		bridge.sync_current(0, {})
		return
	var entry: Dictionary = _view[_target]
	_caption.text = str(entry.get("name", ""))
	bridge.sync_current(int(entry["_full"]), entry)

# --- 画面サイズへの追従 --------------------------------------------------

func _on_viewport_resized() -> void:
	var vp := get_viewport().get_visible_rect().size
	if vp.x <= 0.0 or vp.y <= 0.0:
		return
	# 下の名前の札（大きめ）
	_caption.position = Vector2(0, vp.y - CAPTION_BOTTOM)
	_caption.size = Vector2(vp.x, CAPTION_H)
	# 画面の切り欠きや「戻る・ホーム」の帯がかかる分だけ、歯車とタブを内側へ（歯車が帯の下に隠れて押せなかった）
	var ins := _safe_insets(vp)
	if _gear_btn != null:
		_gear_btn.position = Vector2(vp.x - 78.0 - ins.y, 12)
	if _tabs != null:
		_tabs.set_left(18.0 + ins.x)
	# 狭い画面ではタブを小さくして全部のタブを幅に収める（歯車の分をあけて）。
	# お気に入りタブが増えると必要幅も増えるので、固定の境目ではなく実測の幅で決める
	if _tabs != null:
		_tabs.set_compact(false)
		var need: float = 18.0 + ins.x + float(_tabs.required_width()) + 96.0
		_tabs.set_compact(need > vp.x - ins.y)
	if vp.y < 100.0 or vp.x < 100.0:
		return
	# 中央の見かけ幅が画面幅の約 92% を超えないようにする係数
	var fit_w := 0.92 * vp.x / (0.617 * vp.y)
	# 上のタブと下の名前の札にかからないようにする係数（縦に長いカートリッジも、見かけの高さは約 0.46H にそろえてある）
	var free_h := _caption_top() - _menu_bottom() - 2.0 * UI_GAP
	var fit_h := free_h / (0.46 * vp.y * 1.12)
	_fit = clampf(minf(fit_w, fit_h), 0.2, 1.0)
	_fit_shelf_y()

# 左右で、画面の切り欠き・ボタンの帯にかかる幅（x＝左、y＝右。棚の座標で）
func _safe_insets(vp: Vector2) -> Vector2:
	var ws := Vector2(DisplayServer.window_get_size())
	var sa := DisplayServer.get_display_safe_area()
	if ws.x <= 0.0 or sa.size.x <= 0:
		return Vector2.ZERO
	var k := vp.x / ws.x
	var l := clampf(float(sa.position.x) * k, 0.0, vp.x * 0.2)
	var r := clampf((ws.x - float(sa.end.x)) * k, 0.0, vp.x * 0.2)
	return Vector2(l, r)

# 端末に入っている日本語の書体（Android では Noto Sans CJK など）。見つからなければ null
func _japanese_font() -> FontFile:
	var paths := PackedStringArray()
	for fname in ["Noto Sans CJK JP", "Noto Sans JP", "sans-serif"]:
		paths = OS.get_system_font_path_for_text(fname, "金銀完成版漢字表示", "ja", "Hani")
		if paths.size() > 0:
			break
	if paths.size() == 0:
		var p := OS.get_system_font_path("Noto Sans CJK JP")
		if p != "":
			paths = PackedStringArray([p])
	for p in paths:
		var ff := FontFile.new()
		if ff.load_dynamic_font(p) == OK:
			return ff
	return null

# カートリッジの縦中心が、メニュー下端とゲーム名表示の上端の
# 中間に来るよう、棚全体の縦オフセットを実測で合わせる。
func _fit_shelf_y() -> void:
	if _camera == null or _shelf == null:
		return
	var vp := get_viewport().get_visible_rect().size
	if vp.y <= 0.0:
		return
	var target := (_menu_bottom() + _caption_top()) / 2.0
	var y0 := _center_screen_y(_shelf_dy)
	var y1 := _center_screen_y(_shelf_dy + 1.0)
	if absf(y1 - y0) > 0.001:
		_shelf_dy += (target - y0) / (y1 - y0)
	_layout(_pos)

# 上のタブと歯車の下の端
func _menu_bottom() -> float:
	var b := 76.0
	if _tabs != null:
		b = maxf(b, _tabs.rect().end.y)
	if _gear_btn != null:
		b = maxf(b, _gear_btn.get_global_rect().end.y)
	return b

# 下の名前の札の上の端
func _caption_top() -> float:
	return get_viewport().get_visible_rect().size.y - CAPTION_BOTTOM

func _center_screen_y(dy: float) -> float:
	var p := _shelf.to_global(Vector3(0, dy + 0.15, -DEPTH))
	return _camera.unproject_position(p).y

# --- アニメーション -------------------------------------------------------

func _start_anim(to_pos: float) -> void:
	_anim_from = _pos
	_anim_to = to_pos
	# 1 本なら 0.26 秒、何本か飛ぶときも 0.42 秒まで（滑りすぎないように）
	_anim_dur = clampf(0.20 + 0.06 * absf(to_pos - _pos), 0.22, 0.42)
	_anim_t = 0.0
	_anim_active = true

# --- 入力 -----------------------------------------------------------------

func _input(event: InputEvent) -> void:
	# 入力は「タッチ」と「マウス」の 2 経路を別々に数え、両方とも離れたときだけ
	# 押し終わりにする。実機（Android の Godot）ではタッチ 1 回につき
	# InputEventScreenTouch と、そのエミュレーションである InputEventMouseButton /
	# MouseMotion の両方が届くが、届く順序は決まっていない。前は両方を同じ
	# 押下として受けていたので、相方の押下で _press_pos と _press_msec が押し直され
	# （長押しの測り直し）、片方の離上だけで _end_press が走り、長押しのつもりが
	# タップ（真ん中なら起動）になっていた。別の指の押下・離上も同じで、押下の
	# たびに押し始めの場所と時刻が上書きされていた。
	# ここでは、押し始めは最初の 1 回だけにし、別の指は数えず、終わりは
	# 両経路とも離れたときにする
	if event is InputEventScreenTouch:
		if event.pressed:
			if not _pressing:
				_touch_down = true
				_press_index = event.index
				_begin_press(event.position)
			elif not _touch_down:
				_touch_down = true
				_press_index = event.index
		elif _touch_down and event.index == _press_index:
			_touch_down = false
			if _pressing and not _mouse_down:
				_end_press()
	elif event is InputEventMouseButton and event.button_index == MOUSE_BUTTON_LEFT:
		if event.pressed:
			if not _pressing:
				_mouse_down = true
				_begin_press(event.position)
			elif not _mouse_down:
				_mouse_down = true
		elif _mouse_down:
			_mouse_down = false
			if _pressing and not _touch_down:
				_end_press()
	elif event is InputEventScreenDrag:
		if _pressing and _touch_down and event.index == _press_index:
			_drag_to(event.position)
	elif event is InputEventMouseMotion and _pressing and _mouse_down:
		_drag_to(event.position)
	elif event is InputEventKey and event.pressed and not event.echo:
		match event.keycode:
			KEY_LEFT:
				move_selection(-1)
			KEY_RIGHT:
				move_selection(1)
			KEY_ENTER, KEY_KP_ENTER, KEY_SPACE:
				choose_current()
			KEY_X:
				long_press_current()
			KEY_Y:
				_cycle_filter()
	elif event is InputEventJoypadButton and event.pressed:
		match event.button_index:
			JOY_BUTTON_DPAD_LEFT, JOY_BUTTON_LEFT_SHOULDER:
				move_selection(-1)
			JOY_BUTTON_DPAD_RIGHT, JOY_BUTTON_RIGHT_SHOULDER:
				move_selection(1)
			JOY_BUTTON_A:
				choose_current()
			JOY_BUTTON_X:
				long_press_current()
			JOY_BUTTON_Y:
				_cycle_filter()

func _is_ui_area(p: Vector2) -> bool:
	# タブ列と歯車ボタンは Control 側が受けるので、棚のタップ判定から外す
	if _tabs != null and _tabs.rect().grow(6.0).has_point(p):
		return true
	if _gear_btn != null and _gear_btn.get_global_rect().has_point(p):
		return true
	return false

func _begin_press(p: Vector2) -> void:
	_pressing = true
	_press_pos = p
	_press_last_pos = p
	_press_msec = Time.get_ticks_msec()
	_dragging = false
	_long_fired = false
	if _gear_btn != null and _gear_btn.get_global_rect().grow(16.0).has_point(p):
		_press_hit = -3
	elif _is_ui_area(p):
		_press_hit = -2
	else:
		_press_hit = _hit_cart(p)

func _drag_to(p: Vector2) -> void:
	if not _pressing or _press_hit <= -2:
		return
	_press_last_pos = p
	var dx := p.x - _press_pos.x
	if not _dragging:
		if _grabbing:
			# 掴んだあとのドラッグは、掴んだカートリッジの位置を基点に数える
			# （アニメーションの途中でも、基点がずれないように掴んだ位置へ寄せ切る）
			_dragging = true
			_drag_start_pos = float(_grab_start_index)
			_pos = _drag_start_pos
			_anim_active = false
		elif absf(dx) <= HOLD_RADIUS:
			# 保持半径の中では「送り」にしない。実機の指は長押しのあいだに
			# 数十 px ぶれるのが普通で、少しでも動いたら送り扱いにすると
			# 長押し（掴み）が永遠に成立しなかった
			return
		else:
			_dragging = true
			_drag_start_pos = _pos
			_anim_active = false
	var vp := get_viewport().get_visible_rect().size
	var px_per_step := 0.406 * maxf(vp.x, 1.0)
	_pos = clampf(_drag_start_pos - dx / px_per_step, 0.0, float(maxi(0, _view.size() - 1)))
	if _grabbing:
		_grab_follow()
	_layout(_pos)

func _end_press() -> void:
	if not _pressing:
		return
	_pressing = false
	if _grabbing:
		# 掴むのを終える：入れ替えていたら順序をアプリへ知らせ、動かしていなければメニューを開く
		_grabbing = false
		_dragging = false
		if _grab_moved:
			_finish_grab()
			_start_anim(float(_target))
		else:
			long_press_current()
		return
	if _dragging:
		_dragging = false
		var nt := clampi(int(round(_pos)), 0, maxi(0, _view.size() - 1))
		_target = nt
		_start_anim(float(nt))
		_sync_current()
		return
	if _press_hit == -3:
		# 歯車：ボタンの部品が押されたことを受け取れない端末があるので、ここで直接見る
		if Time.get_ticks_msec() - _press_msec <= 1500:
			open_settings()
		return
	if _long_fired or _press_hit < 0:
		return
	if _press_last_pos.distance_to(_press_pos) > HOLD_RADIUS:
		return # 保持半径を超えて動いて離したものはタップではない
	if Time.get_ticks_msec() - _press_msec > 600:
		return
	if _press_hit == _target:
		# 真ん中のカートリッジは 1 回のタップで起動
		choose_current()
	else:
		_last_tap_msec = -100000
		select_view_index(_press_hit)

# 画面座標からカートリッジを拾う（見えているものだけ）。
func _hit_cart(p: Vector2) -> int:
	var best := -1
	var best_ao := 1.0e9
	for c in _carts:
		var o := float(c["vi"]) - _pos
		if absf(o) > 1.5:
			continue
		var mi: MeshInstance3D = c["mi"]
		if not mi.visible:
			continue
		var center_w := mi.global_position
		var sp := _camera.unproject_position(center_w)
		var world_h := float(c["hmm"]) * mi.scale.y * SCALE
		var top_w := center_w + Vector3(0, world_h * 0.5, 0)
		var h_px := absf(sp.y - _camera.unproject_position(top_w).y) * 2.0
		var w_px := h_px * (float(c["wmm"]) / float(c["hmm"])) * (0.82 if absf(o) < 0.5 else 1.0)
		if absf(p.x - sp.x) <= w_px * 0.55 and absf(p.y - sp.y) <= h_px * 0.58:
			if absf(o) < best_ao:
				best_ao = absf(o)
				best = int(c["vi"])
	return best

# --- 毎フレーム -------------------------------------------------------------

func _process(delta: float) -> void:
	_frame += 1
	var vps := get_viewport().get_visible_rect().size
	# 画面の大きさ、または切り欠き・帯の幅（30 フレームごとに確かめる）が変わったら並べ直す
	var sa := _last_sa
	if _frame % 30 == 0:
		sa = DisplayServer.get_display_safe_area()
	if vps != _last_vp or sa != _last_sa:
		_last_vp = vps
		_last_sa = sa
		_on_viewport_resized()
	_t += delta
	# 長押しの判定（カートリッジを押したまま 500ms で掴む。真ん中以外も掴める）
	if _pressing and not _dragging and not _long_fired and _press_hit >= 0:
		if Time.get_ticks_msec() - _press_msec >= LONG_PRESS_MSEC:
			_long_fired = true
			_start_grab()
	# スライド（5 次のイーズアウト：速く寄って、すっと止まる。到着したら完全に静止）
	if _anim_active:
		_anim_t += delta
		var u := clampf(_anim_t / _anim_dur, 0.0, 1.0)
		_pos = lerpf(_anim_from, _anim_to, 1.0 - pow(1.0 - u, 5.0))
		if u >= 1.0:
			_anim_active = false
			_pos = _anim_to
		_layout(_pos)
	# 確認用デモの自動送り（停止 2.0 秒 + スライド 1.2 秒）
	if _demo and _clip and _built:
		var total := 3.2 * float(maxi(0, _view.size() - 1)) + 4.0
		if _len > 0.0:
			total = _len
		if _demo_next_move > 0.0 and _t >= _demo_next_move:
			if _target < _view.size() - 1:
				move_selection(1)
				_demo_moves_done += 1
				_demo_next_move = _t + 3.2
			else:
				_demo_next_move = -1.0
		if _t >= total:
			get_tree().quit()
			return
	# 静止画モード: 組み上がったら保存して終了
	if _built:
		_built_frames += 1
	if _still_path != "" and _built and _built_frames >= 6:
		var img := get_viewport().get_texture().get_image()
		img.save_png(_still_path)
		print("saved ", _still_path)
		get_tree().quit()
