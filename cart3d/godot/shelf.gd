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
const MenuSearchButton = preload("res://menu_search_button.gd")

const TRANSLUCENT := ["gb_clear", "gb_clear_blue", "gb_clear_pink", "gb_clear_purple", "gb_crystal", "gb_camera_clearpurple", "gba_clear", "gba_gyro_smoke", "gb_tilt_pink", "gba_ruby", "gba_sapphire", "gba_emerald", "gba_firered", "gba_leafgreen", "gb_dq3", "gb_cheechai", "gb_tilt_dark"]
# アプリ側 (CartColors) の色 id のうち、専用メッシュは無いが実物が下の既存メッシュ
# そのものの場合の対応表 (色 id → メッシュ id)。ファミコンミニ・まわるメイド
# インワリオ・ヨッシーの万有引力の色がこれに当たる。
const MESH_ALIAS := {
	"gba_clear_white": "gba_gyro_white",
	"gba_clear_gray": "gba_gyro_smoke",
	"gba_green_white": "gba_tilt",
	"gba_darkred_white": "gba_famicom",
}
# 専用メッシュも対応表も無い色 (ピンク・水色・緑・茶・黒・ティール・白) は、
# 標準の殻 (gb_gray / gba_gray) にアプリから届く color_argb の色を掛けて出す。
# そのときの割り算の元になる標準殻の色 (CartColors の gb_gray / gba_gray と同じ値)。
const GB_BASE_RGB := Color(0x8F / 255.0, 0x8D / 255.0, 0x8B / 255.0)
const GBA_BASE_RGB := Color(0x80 / 255.0, 0x7F / 255.0, 0x84 / 255.0)
const DEPTH := 205.0
const SCALE := 0.1
const FILTER_IDS := ["all", "fav", "GB", "GBC", "GBA"]
const LONG_PRESS_MSEC := 500
# 棚の組み直しで、作る順の何本先までラベルの読み込みを開始しておくか。
# 読み込み（裏スレッド）を先行させることで、1 本ずつ待つ直列の待ちを重ねる。
# 先行させすぎると読み終わった画像がメモリに溜まるため、本数は絞る
const LABEL_PREFETCH_AHEAD := 8
# 長押しの保持半径（棚の座標）。押してからこの範囲を超えて動いたら
# スワイプ（送り）とみなし、範囲内なら指の微振れでも長押しが成立する。
# 前は 14 を超えた時点で送り扱いになり、実機の指では 500ms のあいだに
# ほぼ必ず超えてしまうため、長押しが成立しなかった。
const HOLD_RADIUS := 44.0
# キー・ボタンの長押しの繰り返し（ボックス側＝Android のキーリピートと同じ間隔：
# 最初の 400ms のあとは 50ms ごと）。Godot はキーのエコーを棚では受けず、
# パッドボタンの繰り返しも出さないので、こちらの経路では押し続けても
# 1 回押して 1 つしか動かなかった。ボックス側は繰り返しで moveTo が
# 呼ばれ続け、目標が先行してアニメーションが追いかける形で連続して流れる。
# 棚側も同じ間隔で move_selection を繰り返し、同じ動きにする
const HOLD_REPEAT_DELAY_MSEC := 400
const HOLD_REPEAT_MSEC := 50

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

# GB/GBC のカートリッジだけを少し大きくする係数（GBA は変えない）。
# 特殊カートリッジ（背の高い殻）も同じ係数まで大きくし、上下の
# メニューに被らないための上限は全カートリッジ共通のものだけにする
# （_cart_boost を見よ）
const GB_BOOST := 1.20

var bridge: Node

var _font: Font
var _camera: Camera3D
var _caption: Label
var _band: ColorRect
# 帯の上の細い帯（シンプル側でステータスバーが入る場所。棚の画面は端まで
# 描くので、帯を下げた分だけここが空く。地は場面の地の色で無地にし、
# シンプル側で窓の地が見えているのと同じにする）
var _topstrip: ColorRect
var _tabs: RefCounted
var _gear_btn: Button
var _search_btn: Button
var _shelf: Node3D
var _cart_shader: Shader = null
# 上の帯の配置（アプリ側で実物のツールバーを測った値。ピクセル単位。
# menu_bridge.gd 経由で届く。届いていない環境（PC 上の確認の一部）では
# 空で、帯・タブ・歯車は従来の単位の決め方のままにする）
var _top: Dictionary = {}

var _games: Array = []
var _filter := "all"
# タブの構成（アプリから bridge 経由で届く）。コレクションが 1 つ以上あるときは
# "collections" で、タブはコレクション名だけになる（標準のタブは全部出さない）。
# _collections は {"id": "col:<id>", "name": 名前} の並び
var _tabs_mode := "standard"
var _collections: Array = []
# 戻ってきたときの復元（アプリから届く「この絞り込みで、このゲームを選んだ状態で開く」）
var _start_filter := ""
var _start_game := ""
var _start_armed := false
var _start_consumed := false   # 復元を 1 回消費したら、この棚では二度と受け直さない
var _cart_arrangement := "angled"   # カートリッジの並び方（アプリの設定 cartArrangement）: "angled" = 中央は角度付き（今まで通り）、"normal" = 中央も真正面
var _view: Array = []          # 絞り込み後の一覧（要素は Dictionary）
var _view_filter := "all"      # _view がどの絞り込みで組み直されたか（組み直しの終わりに入れ替えたときに記録）
var _rebuild_filter := "all"   # 進行中の組み直しが使う絞り込み（_rebuild の入口で控える）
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
var _label_inflight := {}      # 読み込み中のラベル（キー -> {tid, holder}）。開始と完了を分けるための受け渡し
var _label_io_lock := Mutex.new()  # ラベルのファイル読み取りの直列化（下の _label_read_image のコメント参照）
var _last_sa := Rect2i()

# 棚全体の縦位置（_fit_shelf_y が画面サイズに合わせて直す）
var _shelf_dy := -6.3
# 横幅に合わせた大きさの係数（縦長画面で中央がはみ出さないため）
var _fit := 1.0
# 1:1 の小さい正方形パネル（RG Rotate 級）かどうかと、そのときの
# カートリッジの大きさ・間隔の係数。正方形では中央のカートリッジが幅の
# 62% を占めて隣が端に少ししか出ないため、大きさと間隔を一緒に縮めて
# 3 本が見えるようにする。それ以外の画面では _sqk = 1.0 で従来どおり。
# 判定は Android 側 (SquareUi.kt) と同じ 2 条件：辺の比 ≤ 1.1、かつ
# 窓の短い辺が 300〜500dp（720×720・約 291ppi のパネルが入る範囲）。
# 判定と係数は _on_viewport_resized が画面サイズから決める
var _square := false
var _sqk := 1.0
# 歯車ボタンへ正方形の大きさを適用済みか（画面サイズ変更のたびに作り直さないため）
var _gear_square_applied := false
# 名前の札へ正方形の文字の大きさを適用済みか
var _caption_square_applied := false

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
var _last_hit_v := 0           # 最後に当たったカートリッジの仮想の位置（循環で両側に出る複製の、押した側を選ぶため）
var _drag_step_px := 0.0       # ドラッグ中の一歩の幅（px）。ドラッグ開始時に実測する

# キー・ボタンの長押しの状態（キーとパッドの両経路で共用）
var _held_l := false
var _held_r := false
var _held_dir := 0             # 今の長押しの向き（最後に押した向き。0 = 無し）
var _held_from := 0            # 今の向きの長押しが始まった時刻
var _held_last := 0            # 最後に繰り返しで動かした時刻

# 項目が 2 つのときだけ作る循環表示用の複製（片側にもう片方を出すため）
var _clones: Array = []

# 確認用モード
var _demo := false
var _clip := false
var _still_path := ""
var _test_pos := 0.0
var _len := -1.0
var _t := 0.0
var _frame := 0
var _demo_next_move := -1.0
var _pending_filter := ""
var _pending_arrangement := ""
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
	# テスト用: --arrangement normal のようにすると、その並び方で静止画を撮れる
	var ari := args.find("--arrangement")
	if ari >= 0 and ari + 1 < args.size():
		_pending_arrangement = args[ari + 1]
	# テスト用: --density 1.82 のようにすると、アプリから display_set が
	# 届いたのと同じ画面情報（窓 px は起動時の窓、密度は指定値）で静止画を
	# 撮れる。実機の displayMetrics を PC の確認環境で再現するための受け口で、
	# アプリからは決して渡らない
	var dni := args.find("--density")
	if dni >= 0 and dni + 1 < args.size():
		var dv := float(args[dni + 1])
		if dv > 0.0:
			var wsz := DisplayServer.window_get_size()
			_disp_w = wsz.x
			_disp_h = wsz.y
			_disp_density = dv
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
	# 上の白い帯（シンプルなメニューのツールバーと同じ：白・高さ 56・幅いっぱい。
	# タブと歯車はこの帯の上に乗る。帯自身はタップを受けない）
	_band = ColorRect.new()
	_band.color = Color(1, 1, 1)
	_band.position = Vector2.ZERO
	_band.size = Vector2(get_viewport().get_visible_rect().size.x, 56.0)
	_band.mouse_filter = Control.MOUSE_FILTER_IGNORE
	layer.add_child(_band)
	# 帯の上の細い帯（帯を下げたときに空く場所。地の色は場面の地と同じ）
	_topstrip = ColorRect.new()
	_topstrip.color = Color(0.94, 0.94, 0.96)
	_topstrip.position = Vector2.ZERO
	_topstrip.size = Vector2(get_viewport().get_visible_rect().size.x, 0.0)
	_topstrip.mouse_filter = Control.MOUSE_FILTER_IGNORE
	layer.add_child(_topstrip)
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
	# 「探す」ボタン（押せる。作る処理は menu_search_button.gd。配置が
	# アプリから届くまでは出さない）
	_search_btn = MenuSearchButton.build_button(layer, _font, _on_search_pressed)
	# 棚
	_shelf = Node3D.new()
	_shelf.scale = Vector3.ONE * SCALE
	add_child(_shelf)
	# 橋渡しノード（アプリとの窓口）
	bridge = MenuBridge.new()
	bridge.name = "MenuBridge"
	add_child(bridge)
	bridge.bind_shelf(self)
	if _pending_arrangement != "":
		bridge.set_cart_arrangement(_pending_arrangement)
	# 画面サイズ変更への追従
	get_window().size_changed.connect(_on_viewport_resized)
	_on_viewport_resized()
	# 確認用デモ: サンプル一覧で棚を作る
	# テスト用: --tabs <ファイル> でタブの構成（JSON）、--games <ファイル> で
	# 一覧そのもの（JSON）を差し替えられる。アプリからは決して渡らない
	if _demo:
		var tbi := args.find("--tabs")
		if tbi >= 0 and tbi + 1 < args.size():
			var tp: Variant = JSON.parse_string(FileAccess.get_file_as_string(args[tbi + 1]))
			if typeof(tp) == TYPE_DICTIONARY:
				bridge.set_tabs(str((tp as Dictionary).get("mode", "standard")), (tp as Dictionary).get("tabs", []))
		# テスト用: --top <ファイル> で上の帯の配置（JSON）を差し替えられる。
		# アプリからは top_layout_set シグナルで届くものと同じ形。アプリからは決して渡らない
		var topi := args.find("--top")
		if topi >= 0 and topi + 1 < args.size():
			var topp: Variant = JSON.parse_string(FileAccess.get_file_as_string(args[topi + 1]))
			if typeof(topp) == TYPE_DICTIONARY:
				bridge.set_top_layout(topp as Dictionary)
		var demo_list := _demo_games(args)
		var gi := args.find("--games")
		if gi >= 0 and gi + 1 < args.size():
			var gp: Variant = JSON.parse_string(FileAccess.get_file_as_string(args[gi + 1]))
			if typeof(gp) == TYPE_ARRAY:
				demo_list = gp
		bridge.set_games(demo_list)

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
		{"name": "スーパーマリオアドバンス", "platform": "GBA", "color_id": "gba_famicom_disk", "label_path": label2},
		{"name": "カードヒーロー", "platform": "GB", "color_id": "gb_black", "label_path": ""},
		{"name": "ポケットモンスター クリスタル", "platform": "GBC", "color_id": "gb_crystal", "label_path": ""},
		{"name": "まわるメイドインワリオ", "platform": "GBA", "color_id": "gba_gyro_white", "label_path": ""},
	]

# --- menu_bridge.gd からの委譲先 ------------------------------------

# 一覧を受け取って棚を組み直す（この一覧だけが並ぶ）。
func apply_games(games: Array) -> void:
	# 渡された一覧の中での位置を _oid として付けておく（ラベルの貼り替えで同じゲームを見分けるのに使う）
	for i in games.size():
		(games[i] as Dictionary)["_oid"] = i
	# 同じ一覧（名前・機種・色が同じ）なら組み直さない。ラベルの画像だけ変わったものは、その板だけ貼り替える
	# （起動時に同じ一覧が 2 回届く・あとから画像が取れたときに、全部組み直してちらついていた）
	if _games.size() == games.size() and _games.size() > 0:
		var same := true
		for i in games.size():
			var a: Dictionary = _games[i]
			var b: Dictionary = games[i]
			if str(a.get("name", "")) != str(b.get("name", "")) or str(a.get("platform", "")) != str(b.get("platform", "")) or str(a.get("color_id", "")) != str(b.get("color_id", "")) or bool(a.get("fav", false)) != bool(b.get("fav", false)) or not _same_cols(a, b):
				same = false
				break
		if same:
			for i in games.size():
				var a: Dictionary = _games[i]
				var np := str((games[i] as Dictionary).get("label_path", ""))
				var nv := int((games[i] as Dictionary).get("label_ver", 0))
				# パスが同じでも中身が差し替わったとき（label_ver = ファイルの更新時刻が
				# 変わったとき）も貼り替える。前はパスだけを見ていたので、ラベルの
				# 取り込み・更新（同じ場所への上書き）が再起動するまで反映されなかった
				if str(a.get("label_path", "")) != np or int(a.get("label_ver", 0)) != nv:
					a["label_path"] = np
					a["label_ver"] = nv
					_refresh_label(a)
			_update_fav_tab()
			return
	_games = games.duplicate()
	_update_fav_tab()
	_rebuild()
	_on_viewport_resized()

# タブの構成を受ける（アプリから bridge 経由）。コレクションモードでは
# タブはコレクション名だけになり、絞り込みはコレクションの所属で効く。
# 標準モードに戻るときは、従来のタブと絞り込みに戻す
func apply_tabs(mode: String, tabs: Array) -> void:
	_tabs_mode = "collections" if mode == "collections" and not tabs.is_empty() else "standard"
	_collections = tabs.duplicate() if _tabs_mode == "collections" else []
	if _tabs != null:
		if _tabs_mode == "collections":
			_tabs.set_collections(_collections)
		else:
			_tabs.set_standard()
	if _tabs_mode == "collections":
		# 今の絞り込みがコレクションのどれでもなければ、先頭のコレクションにする
		if _filter not in _collection_filter_ids():
			apply_filter(_fallback_filter())
	else:
		_update_fav_tab()
		if _filter.begins_with("col:"):
			apply_filter("all")
	_on_viewport_resized()

# コレクションモードのタブの絞り込み id の並び
func _collection_filter_ids() -> Array:
	var out: Array = []
	for t in _collections:
		out.append(str((t as Dictionary).get("id", "")))
	return out

# 絞り込み id として使えるか（標準の分＋コレクションモードではコレクションの分）
func _filter_valid(f: String) -> bool:
	if f in FILTER_IDS:
		return true
	return _tabs_mode == "collections" and f in _collection_filter_ids()

# 使えない絞り込みが来たときの戻り先（コレクションモードでは先頭のコレクション）
func _fallback_filter() -> String:
	if _tabs_mode == "collections" and not _collections.is_empty():
		return str((_collections[0] as Dictionary).get("id", "all"))
	return "all"

# お気に入りタブの出し入れ（一覧にお気に入りが 1 本でもあれば出す）。
# お気に入りが無くなって、お気に入りの絞り込みのままだったら「すべて」に戻す。
# コレクションモードではお気に入りタブ自体が無いので何もしない
func _update_fav_tab() -> void:
	if _tabs_mode == "collections":
		return
	var has_fav := false
	for g in _games:
		if bool((g as Dictionary).get("fav", false)):
			has_fav = true
			break
	if _tabs != null and _tabs.set_fav_visible(has_fav):
		_on_viewport_resized()
	if not has_fav and _filter == "fav":
		apply_filter("all")

# コレクションの所属（"cols" の並び）が同じかどうか（順序は見ない）。
# 所属だけ変わった一覧も「同じ一覧」にせず、組み直して絞り込みへ反映する
func _same_cols(a: Dictionary, b: Dictionary) -> bool:
	var ca: Array = a.get("cols", [])
	var cb: Array = b.get("cols", [])
	if ca.size() != cb.size():
		return false
	for x in ca:
		if not cb.has(x):
			return false
	return true

# 1 本のラベルの板だけ貼り替える（できあがっている分だけ）
func _refresh_label(entry: Dictionary) -> void:
	for c in _carts:
		var vi := int(c.get("vi", -1))
		if vi < 0 or vi >= _view.size():
			continue
		# 同じゲームかは _oid（一覧を受け取ったときの位置）で見る。前は辞書どうしを
		# そのまま比べていたが、_view の項目は _filtered_games が作った写しで
		# "_full" が余分に付いているため、同じゲームでも一致せず、後から届いた
		# ラベルの貼り替えが一度も効いていなかった（実測で確認）
		if int(_view[vi].get("_oid", -1)) != int(entry.get("_oid", -2)):
			continue
		var tex = await _label_texture(entry, float(c.get("aspect", 1.0)))
		if is_instance_valid(c["mi"]):
			(c["mats"][3] as ShaderMaterial).set_shader_parameter("albedo_tex", tex)
			# 複製（項目が 2 つのとき）も同じ板に貼り替える
			for cl in _clones:
				if is_same(cl["src"], c):
					(cl["mats"][3] as ShaderMaterial).set_shader_parameter("albedo_tex", tex)

# 絞り込みを変えて棚を組み直す（タブの選択表示も合わせる）。
func apply_filter(filter_id: String) -> void:
	if not _filter_valid(filter_id):
		filter_id = _fallback_filter()
	_filter = filter_id
	var ti: int = _tabs.index_of(filter_id)
	_tabs.select(ti if ti >= 0 else 0)
	# 何度も続けて押されたときに、そのたびに組み直すと重なって落ちていたので、押し終わって少ししてから 1 回だけ組み直す
	_filter_gen += 1
	var g := _filter_gen
	await get_tree().create_timer(0.15).timeout
	if g == _filter_gen:
		_rebuild()

# 画面の実寸と密度（アプリの displayMetrics 由来。menu_bridge 経由）。
# 正方形判定の dp はこちらの値を正本にする（DisplayServer の DPI は
# 環境でぶれるため、届いていないときだけそちらへフォールバックする）。
var _disp_w := 0
var _disp_h := 0
var _disp_density := 0.0

# アプリから画面情報を受け取る。組み上がっていれば判定をやり直す
func apply_display(w: int, h: int, density: float) -> void:
	_disp_w = w
	_disp_h = h
	_disp_density = density
	if _built:
		_on_viewport_resized()

# アプリから「この絞り込みで、このゲームを選んだ状態で開く」を受ける
# （ゲームから一覧に戻ったときの復元）。一覧がまだ届いていない・棚がまだ
# 組み上がっていないときは、組み直しの終わり（_rebuild）で消費する
func apply_start(filter_id: String, game_id: String) -> void:
	# 復元は棚を開いたときに 1 回だけ効かせる。プラグインは一覧の送り直しの
	# たびに start も送り直すため、消費済みの復元を受け直すと、そのたびに
	# 選択と位置が復元先へ吸着して「画面が再起動した」ように見えた
	if _start_consumed:
		return
	_start_filter = filter_id
	_start_game = game_id
	_start_armed = true
	_consume_start()

# お気に入りのゲームが 1 本でもあるか
func _has_fav_game() -> bool:
	for g in _games:
		if bool((g as Dictionary).get("fav", false)):
			return true
	return false

# 復元の消費：先に絞り込みを合わせ（違えば組み直しが走り、その終わりで
# もう一度呼ばれる）、合っていて棚が組み上がっていればゲームを選ぶ
func _consume_start() -> void:
	if not _start_armed:
		return
	if _games.is_empty():
		return # 一覧がまだ無い。apply_games のあとの組み直しで消費する
	if _start_filter != "" and _filter_valid(_start_filter) and _start_filter != _filter:
		var want := _start_filter
		if want == "fav" and not _has_fav_game():
			want = "all" # お気に入りが無ければ、お気に入りの絞り込みは維持できない
		if want != _filter:
			apply_filter(want)
			return
		_start_filter = _filter
	if _view_filter != _filter:
		# 絞り込みの値は合っているが、一覧はまだ前の絞り込みのもの（絞り込み変更の
		# 組み直しが終わっていない）。ここで消費すると、前の絞り込みの一覧から
		# 対象を探すことになり、見つからずに復元を取りこぼす（コレクションモードで
		# 実測）。組み直しの終わりで改めて消費する
		return
	if not _built:
		return # 初回の組み直しの終わりで消費する
	_select_start_game()

# 復元のゲームを真ん中に置く。その絞り込みの中に対象が無ければ、
# 位置は変えない（絞り込み自体も落とさない）
func _select_start_game() -> void:
	_start_armed = false
	_start_consumed = true
	var gid := _start_game
	_start_game = ""
	_start_filter = ""
	if gid == "" or _view.is_empty():
		return
	var vi := -1
	for i in _view.size():
		if str((_view[i] as Dictionary).get("id", "")) == gid:
			vi = i
			break
	if vi < 0:
		# 対象が一覧に無い。前は先頭 (0) へ吸着していたため、照合が外れる
		# たびに位置が先頭へ戻って見えた。今は位置を変えない
		return
	_target = vi
	_pos = float(vi)
	_anim_active = false
	_layout(_pos)
	_sync_current()

# カートリッジの並び方を受ける（アプリの設定 cartArrangement が bridge 経由で届く）。
# "normal" のときは中央のカートリッジも左右と同じ真正面、"angled"（既定）は
# 今まで通り中央に角度が付く。それ以外の値が来たら "angled" として扱う。
func apply_cart_arrangement(value: String) -> void:
	_cart_arrangement = "normal" if value == "normal" else "angled"
	_layout(_pos)

# 循環の位置: index を 0..n-1 に丸める（n が 0 なら 0）
func _wrap_index(i: int, n: int) -> int:
	if n <= 0:
		return 0
	return ((i % n) + n) % n

# 項目 item の「仮想の位置」（循環で端を越えた分も数えた位置）のうち、
# 今の _pos に一番近いもの。アニメーションの行き先に使うと、端を越えるときも
# 表示がそのまま続いて動き、反対へ大きく巻き戻らない
func _virtual_dest(item: int) -> float:
	var n := _view.size()
	if n <= 1:
		return float(item)
	return float(item) + float(n) * roundf((_pos - float(item)) / float(n))

# pos から見た項目 vi のずらし（循環で丸める。-n/2..n/2 の範囲に出る）
func _wrapped_o(vi: int, pos: float) -> float:
	var n := _view.size()
	var o := float(vi) - pos
	if n >= 2:
		o = wrapf(o + float(n) * 0.5, 0.0, float(n)) - float(n) * 0.5
	return o

# 選択を前後に動かす。端で止めずに循環する（一番右で右＝一番左、
# 一番左で左＝一番右）。行き先は今の _pos に一番近い仮想の位置。
func move_selection(delta: int) -> void:
	if _view.is_empty():
		return
	var nt := _wrap_index(_target + delta, _view.size())
	if nt == _target:
		return
	_target = nt
	_start_anim(_virtual_dest(nt))
	_sync_current()

# view の中の index を選ぶ（左右のカートリッジを押したとき）。
func select_view_index(vi: int) -> void:
	_select_virtual(vi, int(round(_virtual_dest(vi))))

# index と行き先の仮想の位置を指定して選ぶ（循環で両側に出る複製を
# 押したとき、押した側へ動かすため）
func _select_virtual(vi: int, v: int) -> void:
	if vi < 0 or vi >= _view.size() or vi == _target:
		return
	_target = vi
	_start_anim(float(v))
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

func _on_search_pressed() -> void:
	open_search()

# 検索ボタンが押された（アプリへ知らせて、検索の入力を出してもらう）。
var _search_msec := -100000
func open_search() -> void:
	# 二重に送らない（歯車と同じ作法）
	var now := Time.get_ticks_msec()
	if now - _search_msec < 800:
		return
	_search_msec = now
	bridge.notify_search()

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
		elif _filter.begins_with("col:"):
			# コレクションモード：そのコレクションに入っているものだけ
			hit = (g.get("cols", []) as Array).has(_filter)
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
	_rebuild_filter = _filter # この組み直しが使う絞り込み（入れ替え時に _view_filter へ記録する）
	var new_view := _filtered_games()
	var new_target := clampi(_target, 0, maxi(0, new_view.size() - 1))
	# 真ん中のゲームは通し番号ではなく id で引き継ぐ。番号のままだと、一覧の
	# 内容が変わる（絞り込み・増減・並び替え）たびに、同じ番号でも別のゲームが
	# 真ん中に来ていた。そのゲームが新しい一覧に無いときだけ、番号の丸めに落とす
	var center_id := ""
	if _target >= 0 and _target < _view.size():
		center_id = str((_view[_target] as Dictionary).get("id", ""))
	if center_id != "":
		for i in new_view.size():
			if str((new_view[i] as Dictionary).get("id", "")) == center_id:
				new_target = i
				break
	if _demo and _test_pos > 0.0:
		new_target = clampi(int(_test_pos), 0, maxi(0, new_view.size() - 1))
	# 新しい一覧を作り終えるまで、今出ているカートリッジはそのまま残す。
	# 前は最初に全部消してから 1 本ずつ作り直していたので、並べ替えのたびに棚が一瞬真っ白になっていた
	var order := range(new_view.size())
	order.sort_custom(func(a, b): return absi(a - new_target) < absi(b - new_target))
	var pending: Dictionary = {}   # vi → 作り終えた描画物（まだ画面には出していない）
	var swapped := false
	var made := 0
	# ラベルの読み込み（裏スレッド）は、作る順の少し先まで先行して開始しておく。
	# 前は 1 本作るたびにそのラベルの読み込みが終わるまで待っていたため、未控えが
	# 多いほど 1 本ずつの待ちが積み重なって最初の表示が遅れていた。先行して開始
	# しておけば、前の分を作っている間に次の分の読み込みが進む。
	# 作る順番・並び・見た目は従来どおりで、変わるのは待ち方だけ
	var load_started := 0   # order のどこまで読み込みを開始したか
	for oi in range(order.size()):
		var vi: int = order[oi]
		while load_started <= mini(oi + LABEL_PREFETCH_AHEAD, order.size() - 1):
			_label_load_start(new_view[order[load_started]])
			load_started += 1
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
	_consume_start() # 戻ってきたときの復元（届いていれば、ここで絞り込みと位置を合わせる）
	if _demo and _clip:
		_demo_next_move = _t + 2.0

# 作り終えた新しいカートリッジと、今出ているものを入れ替える（この瞬間までは今の表示が残る）
func _swap_in(new_view: Array, new_target: int, pending: Dictionary) -> void:
	# 棚が作り直されたら、進行中の押下・ドラッグも終わりにする。前の並びに対する
	# _press_hit や _drag_start_pos が新しい並びに残ると、関係ないカートリッジに
	# 当たったり、ずれた基点で送ったりする
	_pressing = false
	_dragging = false
	_long_fired = false
	_touch_down = false
	_mouse_down = false
	_free_clones()
	for c in _carts:
		(c["mi"] as MeshInstance3D).queue_free()
	_carts.clear()
	_view = new_view
	_view_filter = _rebuild_filter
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
	# 色 id → メッシュ id の解決。専用メッシュが無い色 id をそのまま使うと
	# _mesh_data が null を返し、そのカートリッジが棚から消えてしまっていた
	# (ピンクを選ぶと表示されなかった実機報告の原因)。対応表の色は実物の
	# メッシュへ、それ以外は標準の殻 + 色掛け (tint) で必ず描く。
	var mesh_id := cid
	var tint := Color(1, 1, 1, 1)
	if not FileAccess.file_exists("res://meshes/%s.json" % cid):
		if MESH_ALIAS.has(cid):
			mesh_id = str(MESH_ALIAS[cid])
		else:
			var is_gba := str(entry.get("platform", "")) == "GBA"
			mesh_id = "gba_gray" if is_gba else "gb_gray"
			var argb := int(entry.get("color_argb", 0))
			if argb != 0:
				var base := GBA_BASE_RGB if is_gba else GB_BASE_RGB
				tint = Color(
					clampf(float((argb >> 16) & 0xFF) / 255.0 / base.r, 0.0, 3.0),
					clampf(float((argb >> 8) & 0xFF) / 255.0 / base.g, 0.0, 3.0),
					clampf(float(argb & 0xFF) / 255.0 / base.b, 0.0, 3.0),
					float((argb >> 24) & 0xFF) / 255.0)
	var data = _mesh_data(mesh_id)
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
	# ポケットカメラは名札ラベルが表のテクスチャに最初から入っている。
	# ラベルの板を重ねると、名札の上にラベルの絵や名前の板が貼られてしまう
	# ため、カメラの形では板を見せない。板自体は複製処理（_make_clone が
	# 子 0 番を前提にする）のために残す
	if mesh_id.begins_with("gb_camera"):
		plate.visible = false
	mi.add_child(plate)
	return {"mi": mi, "hmm": float(data["hmm"]), "wmm": float(data["wmm"]),
		"ai": float(data["ai"]),
		"up_frac": float(data["up_frac"]),
		"platform": str(entry.get("platform", "")),
		"aspect": float(data["label_aspect"]),
		"mats": [front_mat, back_mat, side_mat, plate_mat],
		"tint": tint,
		"side_base": (0.62 if mesh_id in TRANSLUCENT or tint.a < 0.99 else 1.0)}

# ラベル画像をファイルから読む。Image.load_from_file は使わない。
# 2026-12-28 の異常終了対策：棚の起動直後、本体がラベルファイルを書き換えて
# いる最中に Image.load_from_file で読むと、Godot の Android ファイル層で
# 実体の無くなったファイルへの大きさ取得が例外になり、棚ごと落ちた。
# ここでは (1) 読み取りを Mutex で直列化し、複数の裏スレッドの開く・閉じるが
# 重ならないようにする、(2) 自分で開いた FileAccess を保持したまま大きさを
# 取って読み切る、(3) 読めない・途中で消えた・差し替わった場合は null を返し
# て「ラベル無し」に落とす（呼び出し側は名前入りの板になる）、の3点で守る。
# 失敗時は少し置いて1回だけ読み直す（書き換えの最中だった場合に備える）。
func _label_read_image(path: String) -> Image:
	for attempt in 2:
		_label_io_lock.lock()
		var im := _label_read_image_once(path)
		_label_io_lock.unlock()
		if im != null:
			return im
		if attempt == 0:
			OS.delay_msec(50)
	return null

# _label_read_image の1回分。呼び出し側で _label_io_lock を取っておくこと。
func _label_read_image_once(path: String) -> Image:
	if not FileAccess.file_exists(path):
		return null
	var f := FileAccess.open(path, FileAccess.READ)
	if f == null:
		return null
	var len := f.get_length()
	if len <= 0:
		f.close()
		return null
	var bytes := f.get_buffer(len)
	f.close()
	# 読み切る前にファイルが縮んだ・差し替わった場合は壊れた絵になるので捨てる
	if bytes.size() != len:
		return null
	var im := Image.new()
	var err := ERR_FILE_UNRECOGNIZED
	# 形式は中身の先頭で見分ける（本体が渡すラベルは全て PNG。念のため
	# JPEG / WebP / BMP も従来の Image.load_from_file と同じ範囲で受ける）
	if bytes.size() >= 3 and bytes[0] == 0xFF and bytes[1] == 0xD8 and bytes[2] == 0xFF:
		err = im.load_jpg_from_buffer(bytes)
	elif bytes.size() >= 12 and bytes[0] == 0x52 and bytes[1] == 0x49 and bytes[2] == 0x46 and bytes[3] == 0x46 and bytes[8] == 0x57 and bytes[9] == 0x45 and bytes[10] == 0x42 and bytes[11] == 0x50:
		err = im.load_webp_from_buffer(bytes)
	elif bytes.size() >= 2 and bytes[0] == 0x42 and bytes[1] == 0x4D:
		err = im.load_bmp_from_buffer(bytes)
	else:
		err = im.load_png_from_buffer(bytes)
	if err != OK or im.is_empty():
		return null
	return im

# ラベルの読み込みを開始だけする（終わるのは待たない）。読み込みと縮小は
# 裏のスレッドで進む。棚の組み直しが作る順の先の分まで先行して呼ぶことで、
# 1 本ずつの待ちを重ねる。既に控えにある・開始済みのものは何もしない
func _label_load_start(entry: Dictionary) -> void:
	var path := str(entry.get("label_path", ""))
	if path == "":
		return
	var key := path + "@" + str(int(entry.get("label_ver", 0)))
	if _label_tex_cache.has(key) or _label_inflight.has(key):
		return
	# v1.13.1：画像の読み込みと縮小は裏のスレッドで（画面の流れの中でしていて、ラベルが届くたびに一瞬かくついていた）
	var holder := {"img": null}
	var tid := WorkerThreadPool.add_task(func():
		var im := _label_read_image(path)
		if im != null and not im.is_empty():
			# 大きすぎる画像は小さくしてから使う（メモリを使いすぎて落ちないように）
			if im.get_width() > 1024 or im.get_height() > 1024:
				var k := 1024.0 / float(maxi(im.get_width(), im.get_height()))
				im.resize(maxi(1, int(im.get_width() * k)), maxi(1, int(im.get_height() * k)), Image.INTERPOLATE_BILINEAR)
			holder["img"] = im
	)
	_label_inflight[key] = {"tid": tid, "holder": holder}

# ラベルの板に貼るテクスチャ: label_path の画像。無い・読めない
# ときは紺地に白字でゲーム名を描いたものを作る。
func _label_texture(entry: Dictionary, aspect: float) -> Texture2D:
	var path := str(entry.get("label_path", ""))
	if path != "":
		# キャッシュのキーはパスだけでなく更新時刻（label_ver）も含める。
		# ラベルの取り込み・更新は同じパスへの上書きなので、パスだけだと
		# 古い絵柄がプロセスを再起動するまで残り続けた
		var key := path + "@" + str(int(entry.get("label_ver", 0)))
		# 同じ画像は読み直さない（絞り込みを変えるたびに全部読み直していた）
		if _label_tex_cache.has(key):
			return _label_tex_cache[key]
		# 読み込みを開始する（既に開始済みならその分を使う）
		_label_load_start(entry)
		if not _label_inflight.has(key):
			# 開始できなかった（通常は起きない）。名前入りの板へ落とす
			return await _name_texture(str(entry.get("name", "")), aspect)
		var h: Dictionary = _label_inflight[key]
		var tid := int(h["tid"])
		while not WorkerThreadPool.is_task_completed(tid):
			await get_tree().process_frame
		WorkerThreadPool.wait_for_task_completion(tid)
		_label_inflight.erase(key)
		if _label_tex_cache.has(key):
			return _label_tex_cache[key]
		var img = h["holder"]["img"]
		if img != null:
			var tex := ImageTexture.create_from_image(img)
			# 同じパスの古い版のテクスチャは捨てる（ラベルを更新するたびに
			# 版ごとのキーが増えて、プロセスを終了するまで溜まり続けていた）
			var prefix := path + "@"
			for k in _label_tex_cache.keys():
				if str(k).begins_with(prefix) and str(k) != key:
					_label_tex_cache.erase(k)
			_label_tex_cache[key] = tex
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
	lab.add_theme_font_size_override("font_size", _fit_name_font_size(game_name, w, h))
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

# 名前入りの板の文字の大きさ: 従来の大きさ（高さの 0.26）から始め、
# 折り返した名前全体が板の内側（上下左右に余白を取った範囲）に収まる
# まで少しずつ小さくする。長い名前でも省略せず、板からはみ出さない
# ようにするためのもの。測り方は、実際に描く Label
# （AUTOWRAP_WORD_SMART）と同じ折り返し方をする TextParagraph で
# 行う。Font.get_multiline_string_size は単語の途中での折り返しを
# 数えないため、長い英数字の名前では実際より小さく見積もってしまう。
func _fit_name_font_size(game_name: String, w: int, h: int) -> int:
	var size := clampi(int(float(h) * 0.26), 20, 110)
	if game_name == "":
		return size
	var avail_w := float(w) * 0.88
	var avail_h := float(h) * 0.88
	var flags := TextServer.BREAK_MANDATORY | TextServer.BREAK_WORD_BOUND | TextServer.BREAK_ADAPTIVE
	while size > 8:
		var para := TextParagraph.new()
		para.break_flags = flags
		para.add_string(game_name, _font, size)
		para.width = avail_w
		var sz := para.get_size()
		if sz.x <= avail_w and sz.y <= avail_h:
			break
		size = maxi(8, int(float(size) * 0.9))
	return size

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
	# 中央姿勢での見かけの高さのうち、原点より上に出る割合（大きさの
	# 上限を決めるのに使う。殻はほぼ上下対称なので 0.5 前後）
	var up_frac := 0.5
	if mx_y - mn_y > 0.0:
		up_frac = mx_y / (mx_y - mn_y)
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
		"up_frac": up_frac,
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
		_place_cart(c, _wrapped_o(int(c["vi"]), pos), c)
	# 項目が 2 つのときだけ、反対側にもう片方を出す（循環で、止まった状態でも
	# 両側に隣が出るように）。複製は _carts とは別の描画物で、元のカートリッジの
	# メッシュと材質を複製したもの。3 つ以上のときは循環の丸めだけで足りる
	if _view.size() == 2 and _carts.size() == 2:
		_ensure_clones()
		for cl in _clones:
			var src: Dictionary = cl["src"]
			var o_src := _wrapped_o(int(src["vi"]), pos)
			var o := o_src + 2.0 if o_src < 0.0 else o_src - 2.0
			_place_cart(cl, o, src)

# 1 本分の大きさの係数。GB/GBC だけ GB_BOOST 倍に大きくする（GBA は
# 1.0 のまま）。特殊カートリッジ（背の高い殻）も同じ係数まで大きく
# する。ただし、見かけの高さが上下のメニュー（上のタブ列と下の名前
# の札）の間の空きを超えることは、どのカートリッジでも無いように、
# そのカートリッジ自身の上下の張り出しから決まる上限を全カートリッジ
# 共通で付ける。
func _cart_boost(src: Dictionary) -> float:
	var plat := str(src.get("platform", ""))
	if plat != "GB" and plat != "GBC":
		return 1.0
	var b := GB_BOOST
	var vp := get_viewport().get_visible_rect().size
	if vp.y <= 0.0 or _fit <= 0.0:
		return b
	# 上のメニュー下端と下の名前の札の上端の間の空き（_fit の fit_h と同じ量）
	var free_h := _caption_top() - _menu_bottom() - 2.0 * UI_GAP
	var denom := 0.46 * vp.y * _fit * _sqk   # 係数 1.0 のときの見かけの高さ (px)
	if free_h <= 0.0 or denom <= 0.0:
		return b
	# 絶対の上限: そのカートリッジ自身の上下の張り出しで、空きに収まる係数
	var up := float(src.get("up_frac", 0.5))
	b = minf(b, free_h / (denom * 2.0 * maxf(up, 1.0 - up)))
	return b

# 1 本分を、真ん中からのずらし o の位置に置く。entry が描画物（mi・mats）、
# src が大きさ・側面の濃さの元（複製のときは元のカートリッジ）
func _place_cart(entry: Dictionary, o: float, src: Dictionary) -> void:
	var mi: MeshInstance3D = entry["mi"]
	var ao := absf(o)
	var gate := 1.0
	if o < -1.0:
		gate = clampf(1.0 - (ao - 1.0) / 0.5, 0.0, 1.0)
	elif o > 1.0:
		gate = clampf((1.5 - o) / 0.5, 0.0, 1.0)
	if gate <= 0.0:
		mi.visible = false
		return
	mi.visible = true
	var f := clampf(ao, 0.0, 1.0)
	var ai := float(src["ai"])
	var hi := 46.78 / ai * _fit * _sqk
	var ki := 0.630 * ai
	var scl := 1.0 - (1.0 - ki) * f
	var dz := ao * 10.0 + maxf(0.0, -o) * 6.0
	var comp := (220.0 + dz) / 220.0
	var s := hi * scl * comp * _cart_boost(src) / float(src["hmm"])
	var x := o * 65.6 * comp * _sqk
	var yaw := -18.0 * (1.0 - f)
	var pitch := -10.0 * (1.0 - f)
	var roll := -4.0 * (1.0 - f)
	if _cart_arrangement == "normal":
		# 並び方が「通常」のときは、中央も左右と同じ真正面（角度を付けない）
		yaw = 0.0
		pitch = 0.0
		roll = 0.0
	mi.position = Vector3(x, _shelf_dy + 0.15 - 1.2 * f, -DEPTH - dz)
	mi.rotation_degrees = Vector3(pitch, yaw, roll)
	mi.scale = Vector3(s, s, s)
	var fade := clampf((ao - 0.15) / 0.85, 0.0, 1.0)
	var bright := 0.62 + 0.38 * absf(cos(deg_to_rad(yaw)))
	var tint: Color = src.get("tint", Color(1, 1, 1, 1))
	for mi2 in entry["mats"].size():
		var m := entry["mats"][mi2] as ShaderMaterial
		var a := 1.0
		var b := bright
		if mi2 == 2:
			a = float(src["side_base"])
			b = 0.96
		# 色掛け (標準の殻で代用している色だけ tint が白以外)。ラベルの板
		# (mi2 == 3) には掛けない (ラベルの絵が色に染まってしまうため)
		var tc := tint if mi2 < 3 else Color(1, 1, 1, 1)
		m.set_shader_parameter("albedo_color", Color(b * tc.r, b * tc.g, b * tc.b, a * tc.a))
		m.set_shader_parameter("fade_amount", fade)
		m.set_shader_parameter("fade_dir", 1.0 if o >= 0.0 else -1.0)
		m.set_shader_parameter("gate", gate)

# 項目が 2 つのときの循環表示用の複製を用意する（無ければ作る）
func _ensure_clones() -> void:
	if not _clones.is_empty():
		return
	for c in _carts:
		_clones.append(_make_clone(c))

func _make_clone(c: Dictionary) -> Dictionary:
	var mi0: MeshInstance3D = c["mi"]
	var mi := mi0.duplicate() as MeshInstance3D
	# 材質は元のものとは別にする（gate や fade が位置ごとに違うため）
	var mats: Array = []
	for i in 3:
		var m := (c["mats"][i] as ShaderMaterial).duplicate() as ShaderMaterial
		mi.set_surface_override_material(i, m)
		mats.append(m)
	var pm := (c["mats"][3] as ShaderMaterial).duplicate() as ShaderMaterial
	(mi.get_child(0) as MeshInstance3D).material_override = pm
	mats.append(pm)
	mi.visible = false
	_shelf.add_child(mi)
	return {"mi": mi, "mats": mats, "src": c}

func _free_clones() -> void:
	for cl in _clones:
		(cl["mi"] as MeshInstance3D).queue_free()
	_clones.clear()

# 今の並びでの「真ん中とその右隣の間隔」（画面の px）。ドラッグの歩幅に使う。
# 前は固定値（画面幅の 0.406 倍）だったが、実レンダーの中心どうしの間隔は
# 約 0.385 倍で、指の動きより棚が約 5% 遅れて付いてきていた。ボックス側は
# 描画から測った歩幅で指と 1:1 にしているので、棚側も実測にする
func _measure_step_px() -> float:
	var vp := get_viewport().get_visible_rect().size
	var fallback := 0.406 * maxf(vp.x, 1.0)
	if _camera == null or _carts.size() < 2:
		return fallback
	var c0: MeshInstance3D = null
	var o0 := 0.0
	var b0 := 1.0e9
	for c in _carts:
		var o := _wrapped_o(int(c["vi"]), _pos)
		if absf(o) < b0:
			b0 = absf(o)
			o0 = o
			c0 = c["mi"]
	var c1: MeshInstance3D = null
	var b1 := 1.0e9
	for c in _carts:
		var o := _wrapped_o(int(c["vi"]), _pos)
		if absf(o - (o0 + 1.0)) < b1:
			b1 = absf(o - (o0 + 1.0))
			c1 = c["mi"]
	if c0 == null or c1 == null or c0 == c1:
		return fallback
	var dx := absf(_camera.unproject_position(c1.global_position).x - _camera.unproject_position(c0.global_position).x)
	return dx if dx > 1.0 else fallback

func _sync_current() -> void:
	if _view.is_empty():
		_caption.text = ""
		bridge.sync_current(0, {})
		return
	var entry: Dictionary = _view[_target]
	_caption.text = str(entry.get("name", ""))
	bridge.sync_current(int(entry["_full"]), entry)

# --- 画面サイズへの追従 --------------------------------------------------

# 上の帯の配置を受ける（アプリから bridge 経由。実物のツールバーを測った
# ピクセル値）。帯・タブ・検索・歯車の置き方をシンプル側と全く同じにする
func apply_top_layout(d: Dictionary) -> void:
	_top = d.duplicate()
	# 帯の地の色もツールバーの実測に合わせる（テーマの surface 色で純白では
	# ない。実機の写真でもシンプル側は (253,248,254)、棚側は純白だった）
	if _band != null and _top.has("band_rgb"):
		var rgb: Array = _top["band_rgb"]
		if rgb.size() == 3:
			_band.color = Color(float(rgb[0]) / 255.0, float(rgb[1]) / 255.0, float(rgb[2]) / 255.0)
	_on_viewport_resized()

# ピクセル→棚の単位の換算率（配置が届いているとき。窓の幅ピクセルと
# 棚の見える幅の比）。届いていないときは 0（呼び出し側で従来の決め方にする）
func _px_k() -> float:
	var win_w := float(_top.get("win_w", 0))
	var vp := get_viewport().get_visible_rect().size
	if win_w <= 0.0 or vp.x <= 0.0:
		return 0.0
	return vp.x / win_w

# 上の帯の開始位置（窓の上の端から帯までの量。配置が届いているときは
# アプリ側の実測ピクセルから。シンプル側はステータスバーの分だけ帯が
# 下から始まるので、棚も帯・タブ・検索・歯車とバッテリーの重ねを
# 同じ量だけ下げる。届いていないときは 0＝従来どおり上の端から）
func _top_off() -> float:
	var k := _px_k()
	if k > 0.0 and _top.has("top_offset"):
		return float(_top["top_offset"]) * k
	return 0.0

# 上の白い帯の高さ（配置が届いているときはツールバーの実測ピクセルから。
# それ以外は、正方形に近い画面では 56 の 1.6 倍 = 89.6、それ以外は従来どおり 56。
# アプリ側 SquareUi.TOP_SCALE と同じ倍率）
func _band_h() -> float:
	var k := _px_k()
	if k > 0.0 and _top.has("band_h"):
		return float(_top["band_h"]) * k
	return 89.6 if _square else 56.0

# 下の名前の札の高さと文字の大きさ（正方形に近い画面では大きくする）
func _caption_h() -> float:
	return 78.0 if _square else CAPTION_H

func _caption_font() -> int:
	return 47 if _square else 36

func _on_viewport_resized() -> void:
	var vp := get_viewport().get_visible_rect().size
	if vp.x <= 0.0 or vp.y <= 0.0:
		return
	# 1:1 の小さい正方形パネル（RG Rotate 級）の判定と、カートリッジの大きさ・
	# 間隔の係数。条件は Android 側 (SquareUi.kt) と同じ：辺の比 ≤ 1.1
	# （5:4 = 1.25・4:3 = 1.333 は入らない）、かつ窓の短い辺が 300〜500dp。
	# dp は実ピクセルと画面の dpi から出す（720px・約 291dpi → 約 396dp）。
	# 間隔（単位）は中央の見かけ幅と同じ 0.617×vp.y なので、正方形では画面幅の
	# 62% になって隣がほぼ見えない。係数は「間隔が画面幅の
	# 約 36% になる」値にし、大きさにも同じ係数を掛けて端と端の関係を保つ
	var aspect := maxf(vp.x, vp.y) / minf(vp.x, vp.y)
	# dp の正本はアプリから届いた displayMetrics（短い辺 px ÷ 密度）。
	# 届いていない環境（PC 上の確認など）では DisplayServer の dpi で出す
	var short_dp := 0.0
	if _disp_density > 0.0 and _disp_w > 0 and _disp_h > 0:
		short_dp = minf(float(_disp_w), float(_disp_h)) / _disp_density
	else:
		var win_px := DisplayServer.window_get_size()
		var dpi := DisplayServer.screen_get_dpi()
		if dpi > 0 and win_px.x > 0 and win_px.y > 0:
			short_dp = minf(float(win_px.x), float(win_px.y)) * 160.0 / float(dpi)
	_square = aspect <= 1.1 and short_dp >= 300.0 and short_dp <= 500.0
	_sqk = clampf(0.5835 * vp.x / vp.y, 0.4, 1.0) if _square else 1.0
	# 下の名前の札（大きめ。正方形では札と文字を大きくする。下端の位置は従来どおり
	# 画面の下から 24 のまま、高さの増えた分だけ上へ広げる）
	_caption.position = Vector2(0, vp.y - CAPTION_BOTTOM - (_caption_h() - CAPTION_H))
	_caption.size = Vector2(vp.x, _caption_h())
	if _square != _caption_square_applied:
		_caption_square_applied = _square
		_caption.add_theme_font_size_override("font_size", _caption_font())
	# 上の白い帯は幅いっぱい（高さは _band_h。正方形では 89.6、それ以外は 56）。
	# 開始位置はシンプル側に合わせて _top_off だけ下げる。空いた場所は
	# 地の色の細い帯で埋める（シンプル側で窓の地が見えているのと同じ）
	if _band != null:
		_band.position = Vector2(0, _top_off())
		_band.size = Vector2(vp.x, _band_h())
	if _topstrip != null:
		_topstrip.size = Vector2(vp.x, _top_off())
	# 歯車は帯の右端（切り欠きや帯の分だけ内側）。ボタンの場所は幅 48×高さ 56 で、
	# 見える円はその中央の直径 28（シンプルなメニューのツールバーと同じ）。
	# 正方形では 1.6 倍の 76.8×89.6・円 44.8 に大きくする
	var ins := _safe_insets(vp)
	# 上の帯の配置（アプリ側の実測）が届いているか。届いているときは、
	# 歯車・タブ・検索の置き場所は全てそのピクセル値から決める（棚の単位の
	# 決め方とは独立に、シンプル側のツールバーと一致させるため）
	var k := _px_k()
	var has_top := k > 0.0 and _top.has("tab_center_x")
	if _gear_btn != null:
		if has_top and _top.has("gear"):
			var gd: Dictionary = _top["gear"]
			MenuSettingsButton.apply_rect(_gear_btn, float(gd.get("w", 48)) * k, _band_h(), float(gd.get("circle", 28)) * k)
			_gear_btn.position = Vector2(float(gd.get("x", 0)) * k, _top_off())
			_gear_square_applied = _square
		else:
			if _square != _gear_square_applied:
				_gear_square_applied = _square
				MenuSettingsButton.apply_size(_gear_btn, _square)
			_gear_btn.position = Vector2(vp.x - (76.8 if _square else 48.0) - ins.y, _top_off())
	# タブは帯の幅の中央に並ぶので、左の余白に合わせる調整は無い
	# 狭い画面ではタブを小さくして全部のタブを幅に収める（歯車の分をあけて）。
	# 判断はボックス側 (BoxMenuView.kt) と全く同じ式・同じ固定値で決める。
	# 前はフォントの実測幅 (required_width) で決めていたが、境界の余裕が数単位しか
	# ない画面では、端末のフォント・字の詰め方・実測の丸めのわずかな違いで 3D 側と
	# ボックス側の判断が食い違い、タブの大きさが全く違って見えた。必要幅は
	# 文字 15・余白 10 のときの幅（お気に入りなし 515 / あり 610）に余裕 30 を
	# 足した固定値 (545 / 640) にして、両側で必ず同じ判断になるようにする。
	# 正方形では文字が 24 になるので、必要幅も文字の比 (24/15) で伸ばして判断する。
	# ただし余裕の 30 は文字の大きさに比例しないので伸ばさず、歯車の分も正方形での
	# 実物の幅 (76.8) で数える。余裕と歯車の分まで比で伸ばすと、幅 960 の正方形で
	# 実測では収まるのに小さい表示へ落ちてしまう（文字 15 は正方形化前の 19 より
	# 小さく、本来の目的と逆になる）。正方形以外の式は従来どおり
	if _tabs != null:
		_tabs.set_band_h(_band_h())
		_tabs.set_top_offset(_top_off())
		_tabs.set_square(_square)
		if has_top:
			# 配置が届いているとき：タブの領域と中央寄せの軸は実測のピクセルから。
			# 正方形ではシンプル側も文字を縮めず横スクロールにするので、
			# 棚側も同じくスクロールで包む（force_scroll = _square）
			var rl := float(_top.get("tab_region_left", 0)) * k
			var rc := float(_top.get("tab_center_x", 0)) * k
			var rr := float(_top.get("tab_region_right", 0)) * k
			# 文字の大きさと余白も実測のピクセルから（棚の単位への換算は
			# 位置と同じ _px_k。単位→ピクセルが同じ倍率で戻るため）
			var tf := float(_top.get("tab_text_px", 0)) * k
			var tp := float(_top.get("tab_pad_px", 0)) * k
			_tabs.set_top_region(rl, rc, rr, _square, tf, tp)
			if _tabs_mode == "collections" or _square:
				_tabs.set_compact(false)
				_tabs.set_scroll_rect(rl, rr - rl)
			else:
				# 領域に収まるかの判断は従来と同じ固定値（必要幅そのもの。
				# 歯車・バッテリー・検索の分は領域の右端が既に除いている）
				var need_base_t := 640.0 if _tabs.fav_visible() else 545.0
				_tabs.set_compact(need_base_t > rr - rl)
		elif _tabs_mode == "collections":
			# コレクションモードでは文字を縮めない（小さい表示にはしない）。
			# 帯に収まらない分は、タブの並びの横スクロールで全部に届くようにする。
			# スクロールの入れ物の幅は、歯車の分を除いた幅にする
			_tabs.set_compact(false)
			_tabs.set_scroll_room(vp.x - (76.8 if _square else 48.0) - ins.y)
		else:
			_tabs.set_compact(false)
			var need_base: float
			var gear_room := 96.0
			if _square:
				need_base = (610.0 if _tabs.fav_visible() else 515.0) * (24.0 / 15.0) + 30.0
				gear_room = 76.8
			else:
				need_base = 640.0 if _tabs.fav_visible() else 545.0
			var need: float = 18.0 + ins.x + need_base + gear_room
			_tabs.set_compact(need > vp.x - ins.y)
	# 「探す」ボタン（配置が届いているときだけ、実測の場所・大きさで出す）
	if _search_btn != null:
		if has_top and _top.has("search"):
			var sd: Dictionary = _top["search"]
			MenuSearchButton.apply_layout(_search_btn, str(sd.get("label", "")), float(sd.get("text_px", 0)) * k,
				Rect2(float(sd.get("x", 0)) * k, _top_off(), float(sd.get("w", 0)) * k, _band_h()))
		else:
			_search_btn.visible = false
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

# 上のタブと歯車の下の端（＝白い帯の下端。タブの四角は帯いっぱいなので同じ値）
func _menu_bottom() -> float:
	var b := _top_off() + _band_h()
	if _tabs != null:
		b = maxf(b, _tabs.rect().end.y)
	if _gear_btn != null:
		b = maxf(b, _gear_btn.get_global_rect().end.y)
	return b

# 下の名前の札の上の端
func _caption_top() -> float:
	return get_viewport().get_visible_rect().size.y - CAPTION_BOTTOM - (_caption_h() - CAPTION_H)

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
	elif event is InputEventKey:
		# 左右は「押した瞬間に 1 つ」＋「押し続けたら _process で繰り返し」。
		# エコーは繰り返しの合図にしない（間隔は時刻で決める。_hold_set を見よ）
		if event.keycode == KEY_LEFT or event.keycode == KEY_RIGHT:
			var dir := -1 if event.keycode == KEY_LEFT else 1
			if event.pressed:
				if not event.echo:
					move_selection(dir)
					_hold_set(dir, true)
			else:
				_hold_set(dir, false)
		elif event.pressed and not event.echo:
			match event.keycode:
				KEY_ENTER, KEY_KP_ENTER, KEY_SPACE:
					choose_current()
				KEY_X:
					long_press_current()
				KEY_Y:
					_cycle_filter()
	elif event is InputEventJoypadButton:
		# パッドのボタンは Godot が繰り返しを出さないので、左右だけ押下と離上を数える
		if event.button_index in [JOY_BUTTON_DPAD_LEFT, JOY_BUTTON_LEFT_SHOULDER, JOY_BUTTON_DPAD_RIGHT, JOY_BUTTON_RIGHT_SHOULDER]:
			var dir := -1 if event.button_index in [JOY_BUTTON_DPAD_LEFT, JOY_BUTTON_LEFT_SHOULDER] else 1
			if event.pressed:
				move_selection(dir)
				_hold_set(dir, true)
			else:
				_hold_set(dir, false)
		elif event.pressed:
			match event.button_index:
				JOY_BUTTON_A:
					choose_current()
				JOY_BUTTON_X:
					long_press_current()
				JOY_BUTTON_Y:
					_cycle_filter()

# 長押しの向きの管理（キーとパッドの両経路から呼ばれる）。最後に押した向きを
# 優先し、向きが変わったら繰り返しの待ち時間を測り直す
func _hold_set(dir: int, down: bool) -> void:
	if dir < 0:
		_held_l = down
	else:
		_held_r = down
	var eff := 0
	if down:
		eff = dir
	elif dir < 0 and _held_r:
		eff = 1
	elif dir > 0 and _held_l:
		eff = -1
	if eff != _held_dir:
		_held_dir = eff
		_held_from = Time.get_ticks_msec()
		_held_last = _held_from

func _is_ui_area(p: Vector2) -> bool:
	# タブ列と歯車ボタンは Control 側が受けるので、棚のタップ判定から外す
	if _tabs != null and _tabs.rect().grow(6.0).has_point(p):
		return true
	if _gear_btn != null and _gear_btn.get_global_rect().has_point(p):
		return true
	if _search_btn != null and _search_btn.visible and _search_btn.get_global_rect().has_point(p):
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
	if not _pressing or _press_hit <= -2 or _view.is_empty():
		return
	_press_last_pos = p
	var dx := p.x - _press_pos.x
	if not _dragging:
		if absf(dx) <= HOLD_RADIUS:
			# 保持半径の中では「送り」にしない。実機の指は長押しのあいだに
			# 数十 px ぶれるのが普通で、少しでも動いたら送り扱いにすると
			# 長押しが永遠に成立しなかった
			return
		else:
			_dragging = true
			_drag_step_px = _measure_step_px()
			_drag_start_pos = _pos
			_anim_active = false
	# 端で止めずにそのまま送る（循環で反対側の項目が続いて現れる）
	_pos = _drag_start_pos - dx / _drag_step_px
	if _view.size() <= 1:
		_pos = 0.0 # 項目が 1 つなら動かさない（循環の丸めが効かず、真ん中から外れてしまうため）
	_layout(_pos)

func _end_press() -> void:
	if not _pressing:
		return
	_pressing = false
	if _dragging:
		_dragging = false
		# 一番近い仮想の位置に吸着する（端を越えていたら循環した先が真ん中になる）
		var rv := int(round(_pos))
		_target = _wrap_index(rv, _view.size())
		_start_anim(float(rv))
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
		# 押した場所に出ていたほう（循環で両側に出る複製）を真ん中へ
		_select_virtual(_press_hit, _last_hit_v)

# 画面座標からカートリッジを拾う（見えているものだけ）。循環で丸めた
# ずらしで見るので、端を越えて反対側に出ているものも拾える。当たったものの
# 仮想の位置（_last_hit_v）も覚える（両側に出る複製の、押した側を選ぶため）
func _hit_cart(p: Vector2) -> int:
	var best := -1
	var best_ao := 1.0e9
	# 本体と（項目が 2 つのときの）複製の両方を候補にする
	var entries: Array = []
	for c in _carts:
		entries.append([c["mi"], int(c["vi"]), float(c["hmm"]), float(c["wmm"]), _wrapped_o(int(c["vi"]), _pos)])
	for cl in _clones:
		var src: Dictionary = cl["src"]
		var o_src := _wrapped_o(int(src["vi"]), _pos)
		var o := o_src + 2.0 if o_src < 0.0 else o_src - 2.0
		entries.append([cl["mi"], int(src["vi"]), float(src["hmm"]), float(src["wmm"]), o])
	for e in entries:
		var o: float = e[4]
		if absf(o) > 1.5:
			continue
		var mi: MeshInstance3D = e[0]
		if not mi.visible:
			continue
		var center_w := mi.global_position
		var sp := _camera.unproject_position(center_w)
		var world_h := float(e[2]) * mi.scale.y * SCALE
		var top_w := center_w + Vector3(0, world_h * 0.5, 0)
		var h_px := absf(sp.y - _camera.unproject_position(top_w).y) * 2.0
		var w_px := h_px * (float(e[3]) / float(e[2])) * (0.82 if absf(o) < 0.5 else 1.0)
		if absf(p.x - sp.x) <= w_px * 0.55 and absf(p.y - sp.y) <= h_px * 0.58:
			if absf(o) < best_ao:
				best_ao = absf(o)
				best = int(e[1])
				_last_hit_v = int(round(_pos + o))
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
	# 長押しの判定（真ん中のカートリッジを押したまま 500ms でメニューを開く）
	if _pressing and not _dragging and not _long_fired and _press_hit == _target and _press_hit >= 0:
		if Time.get_ticks_msec() - _press_msec >= LONG_PRESS_MSEC:
			_long_fired = true
			long_press_current()
	# キー・ボタンの長押しの繰り返し（ボックス側の Android のキーリピートと
	# 同じ間隔）。1 回で 1 つ動かし、アニメーションは今の位置から組み直される
	# ので、押し続けると目標が先行して連続して流れる
	if _held_dir != 0:
		var now := Time.get_ticks_msec()
		if now - _held_from >= HOLD_REPEAT_DELAY_MSEC and now - _held_last >= HOLD_REPEAT_MSEC:
			_held_last = now
			move_selection(_held_dir)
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
