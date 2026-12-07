extends RefCounted
# menu_settings_button.gd
# 右上の設定ギアボタン（assets/gear.png の歯車）を作る。
# shelf.gd の _ready() から呼ぶ。実際に押せる Button で、押すと
# shelf.gd が渡したコールバックが呼ばれる（設定を開く要求は
# menu_bridge.gd 経由でアプリへ返る）。

# 歯車ボタンを作って layer に置く。on_pressed は引数なしの Callable。
# 戻り値は作った Button（画面サイズ変更時の位置直し用）。
static func build_button(layer: CanvasLayer, on_pressed: Callable) -> Button:
	var gear_btn := Button.new()
	gear_btn.size = Vector2(60, 60)
	gear_btn.focus_mode = Control.FOCUS_NONE
	gear_btn.icon = load("res://assets/gear.png")
	gear_btn.expand_icon = true
	var gs := StyleBoxFlat.new()
	gs.bg_color = Color(0.165, 0.141, 0.251, 0.122)
	gs.corner_radius_top_left = 30
	gs.corner_radius_top_right = 30
	gs.corner_radius_bottom_left = 30
	gs.corner_radius_bottom_right = 30
	gs.content_margin_left = 12
	gs.content_margin_right = 12
	gs.content_margin_top = 12
	gs.content_margin_bottom = 12
	gear_btn.add_theme_stylebox_override("normal", gs)
	gear_btn.add_theme_stylebox_override("hover", gs)
	gear_btn.add_theme_stylebox_override("pressed", gs)
	gear_btn.pressed.connect(on_pressed)
	layer.add_child(gear_btn)
	return gear_btn
