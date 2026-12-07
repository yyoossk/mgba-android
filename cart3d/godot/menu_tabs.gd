extends RefCounted
# menu_tabs.gd
# 左上の絞り込みタブ（すべて / ゲームボーイ / ゲームボーイカラー /
# ゲームボーイアドバンス）を作る。shelf.gd の _ready() から呼ぶ。
# タブは実際に押せる Button で、押すと shelf.gd が渡した
# コールバック (タブ番号) が呼ばれる。選択中のタブは紫地に白文字、
# それ以外は半透明の濃色地に濃い文字。
# 画面が狭いときは set_compact(true) で文字と余白を小さくし、
# 4 つのタブが幅に収まるようにする。
# 見た目は mGBA アプリ側のタブ（CartShelfView.kt の drawTabs）を
# そのまま写したもの。

const TAB_NAMES := ["すべて", "ゲームボーイ", "ゲームボーイカラー", "ゲームボーイアドバンス"]
# 各タブに対応する絞り込み id（menu_bridge.gd の set_filter と同じ
# "all" / "GB" / "GBC" / "GBA"）。
const TAB_FILTER_IDS := ["all", "GB", "GBC", "GBA"]

var _buttons: Array[Button] = []
var _selected := 0
var _compact := false
var _menu: HBoxContainer = null

# タブ列を作って layer に置く。on_pressed はタブ番号 (0..3) を
# 引数に呼ばれる Callable。戻り値は配置した HBoxContainer。
func build_tabs(font: Font, layer: CanvasLayer, on_pressed: Callable) -> HBoxContainer:
	var menu := HBoxContainer.new()
	menu.position = Vector2(18, 14)
	menu.add_theme_constant_override("separation", 10)
	layer.add_child(menu)
	_menu = menu
	for ti in TAB_NAMES.size():
		var b := Button.new()
		b.text = TAB_NAMES[ti]
		b.add_theme_font_override("font", font)
		b.focus_mode = Control.FOCUS_NONE
		var idx := ti
		b.pressed.connect(func() -> void: on_pressed.call(idx))
		menu.add_child(b)
		_buttons.append(b)
	_apply_styles()
	return menu

# 選択中のタブを切り替えて見た目を更新する。
func select(ti: int) -> void:
	_selected = clampi(ti, 0, TAB_NAMES.size() - 1)
	_apply_styles()

func selected() -> int:
	return _selected

# タブの列の画面上の四角（棚のタップ判定と、カートリッジを置く高さに使う）
func rect() -> Rect2:
	if _menu == null:
		return Rect2()
	return _menu.get_global_rect()

# 左端の位置（画面の切り欠きやボタンの帯の分だけ内側へ）
func set_left(x: float) -> void:
	if _menu != null:
		_menu.position.x = x

# 狭い画面向けの小さい表示にする/戻す。
func set_compact(c: bool) -> void:
	if c == _compact:
		return
	_compact = c
	_apply_styles()

func _apply_styles() -> void:
	# 大きめ（指で押しやすく、遠くからでも読める）
	var font_size := 18 if _compact else 26
	var margin_x := 12.0 if _compact else 22.0
	var margin_y := 9.0 if _compact else 11.0
	var radius := 22 if _compact else 28
	if _menu != null:
		_menu.add_theme_constant_override("separation", 6 if _compact else 10)
	for ti in _buttons.size():
		var b := _buttons[ti]
		b.add_theme_font_size_override("font_size", font_size)
		var s := StyleBoxFlat.new()
		if ti == _selected:
			s.bg_color = Color(0.486, 0.420, 0.941, 1.0)
			b.add_theme_color_override("font_color", Color(1, 1, 1))
		else:
			s.bg_color = Color(0.165, 0.141, 0.251, 0.122)
			b.add_theme_color_override("font_color", Color(0.227, 0.212, 0.282))
		s.corner_radius_top_left = radius
		s.corner_radius_top_right = radius
		s.corner_radius_bottom_left = radius
		s.corner_radius_bottom_right = radius
		s.content_margin_left = margin_x
		s.content_margin_right = margin_x
		s.content_margin_top = margin_y
		s.content_margin_bottom = margin_y
		b.add_theme_stylebox_override("normal", s)
		b.add_theme_stylebox_override("hover", s)
		b.add_theme_stylebox_override("pressed", s)
