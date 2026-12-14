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
	# 字形（16.8）がボタンの中央に来るよう、余白で字形の置き場所を決める
	var gs := StyleBoxEmpty.new()
	gs.content_margin_left = 15.6
	gs.content_margin_right = 15.6
	gs.content_margin_top = 19.6
	gs.content_margin_bottom = 19.6
	gear_btn.add_theme_stylebox_override("normal", gs)
	gear_btn.add_theme_stylebox_override("hover", gs)
	gear_btn.add_theme_stylebox_override("pressed", gs)
	gear_btn.add_theme_stylebox_override("focus", gs)
	# 円は子 Panel で描く（ボタン全体に広げず、中央の 28 だけを丸く塗る）
	var circle := Panel.new()
	circle.mouse_filter = Control.MOUSE_FILTER_IGNORE
	var cs := StyleBoxFlat.new()
	cs.bg_color = Color(0.165, 0.141, 0.251, 0.122)
	cs.corner_radius_top_left = 14
	cs.corner_radius_top_right = 14
	cs.corner_radius_bottom_left = 14
	cs.corner_radius_bottom_right = 14
	circle.add_theme_stylebox_override("panel", cs)
	circle.anchor_left = 0.5
	circle.anchor_right = 0.5
	circle.anchor_top = 0.5
	circle.anchor_bottom = 0.5
	circle.offset_left = -14
	circle.offset_right = 14
	circle.offset_top = -14
	circle.offset_bottom = 14
	gear_btn.add_child(circle)
	gear_btn.pressed.connect(on_pressed)
	layer.add_child(gear_btn)
	return gear_btn
