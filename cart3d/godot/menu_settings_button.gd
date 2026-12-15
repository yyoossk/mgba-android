extends RefCounted
# menu_settings_button.gd
# 右上の設定ギアボタン（assets/gear.png の歯車）を作る。
# shelf.gd の _ready() から呼ぶ。実際に押せる Button で、押すと
# shelf.gd が渡したコールバックが呼ばれる（設定を開く要求は
# menu_bridge.gd 経由でアプリへ返る）。

# 歯車ボタンを作って layer に置く。on_pressed は引数なしの Callable。
# 戻り値は作った Button（画面サイズ変更時の位置直し用）。
# 見た目はシンプルなメニューの歯車（アプリ側 MainActivity.gearOverflowIcon）と同じ：
# ボタンの場所は帯の右端の 48×56（ツールバーのボタンと同じ場所）で、
# 見える円は直径 28 の半透明の暗い紫、その中に内側 12/60 あけて白い歯車（字形 16.8）。
# 置き場所（帯の右端・上下中央）は shelf.gd の _on_viewport_resized が決める。
static func build_button(layer: CanvasLayer, on_pressed: Callable) -> Button:
	var gear_btn := Button.new()
	gear_btn.size = Vector2(48, 56)
	gear_btn.focus_mode = Control.FOCUS_NONE
	gear_btn.icon = load("res://assets/gear.png")
	gear_btn.expand_icon = true
	# 円は子 Panel で描く（ボタン全体に広げず、中央の 28 だけを丸く塗る）
	var circle := Panel.new()
	circle.name = "circle"
	circle.mouse_filter = Control.MOUSE_FILTER_IGNORE
	var cs := StyleBoxFlat.new()
	cs.bg_color = Color(0.165, 0.141, 0.251, 0.122)
	circle.add_theme_stylebox_override("panel", cs)
	gear_btn.add_child(circle)
	apply_size(gear_btn, false)
	gear_btn.pressed.connect(on_pressed)
	layer.add_child(gear_btn)
	return gear_btn

# ボタンの大きさを適用する。正方形に近い画面 (square=true) では帯の高さに合わせて
# 1.6 倍の 76.8×89.6・円 44.8・字形 26.88 に大きくし、それ以外は従来どおり
# 48×56・円 28・字形 16.8（アプリ側 SquareUi.TOP_SCALE と同じ倍率）。
# 字形はボタンの中央に来るよう、余白で置き場所を決める
static func apply_size(gear_btn: Button, square: bool) -> void:
	var w := 76.8 if square else 48.0
	var h := 89.6 if square else 56.0
	var circle_d := 44.8 if square else 28.0
	apply_rect(gear_btn, w, h, circle_d)

# ボタンの大きさを直接指定して適用する（アプリ側で実物のツールバーを測った
# 配置が届いたとき用。値は棚の単位）。円の直径から字形は 0.6 倍で出す
# （シンプル側の歯車の字形＝円の 36/60 と同じ比率）
static func apply_rect(gear_btn: Button, w: float, h: float, circle_d: float) -> void:
	var glyph := circle_d * 0.6
	gear_btn.size = Vector2(w, h)
	var gs := StyleBoxEmpty.new()
	gs.content_margin_left = (w - glyph) / 2.0
	gs.content_margin_right = (w - glyph) / 2.0
	gs.content_margin_top = (h - glyph) / 2.0
	gs.content_margin_bottom = (h - glyph) / 2.0
	gear_btn.add_theme_stylebox_override("normal", gs)
	gear_btn.add_theme_stylebox_override("hover", gs)
	gear_btn.add_theme_stylebox_override("pressed", gs)
	gear_btn.add_theme_stylebox_override("focus", gs)
	var circle := gear_btn.get_node_or_null("circle") as Panel
	if circle != null:
		var cs := circle.get_theme_stylebox("panel") as StyleBoxFlat
		if cs != null:
			var r := int(circle_d / 2.0)
			cs.corner_radius_top_left = r
			cs.corner_radius_top_right = r
			cs.corner_radius_bottom_left = r
			cs.corner_radius_bottom_right = r
		circle.anchor_left = 0.5
		circle.anchor_right = 0.5
		circle.anchor_top = 0.5
		circle.anchor_bottom = 0.5
		circle.offset_left = -circle_d / 2.0
		circle.offset_right = circle_d / 2.0
		circle.offset_top = -circle_d / 2.0
		circle.offset_bottom = circle_d / 2.0
