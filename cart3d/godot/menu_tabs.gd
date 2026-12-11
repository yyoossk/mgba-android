extends RefCounted
# menu_tabs.gd
# 左上の絞り込みタブ（すべて / お気に入り / ゲームボーイ / ゲームボーイカラー /
# ゲームボーイアドバンス）を作る。shelf.gd の _ready() から呼ぶ。
# 「お気に入り」タブは、お気に入りのゲームが 1 本以上あるときだけ出す
# （set_fav_visible で出し入れする。shelf.gd が一覧を受け取るたびに決める）。
# タブは実際に押せる Button で、押すと shelf.gd が渡した
# コールバック (タブ番号) が呼ばれる。選択中のタブは紫地に白文字、
# それ以外は半透明の濃色地に濃い文字。
# 画面が狭いときは set_compact(true) で文字と余白を小さくし、
# タブが幅に収まるようにする。
# 見た目は mGBA アプリ側のタブ（BoxMenuView.kt の drawTabs）と
# そろえたもの。

# タブの並び（お気に入りを除く固定分）。お気に入りは「すべて」の次に入る。
const BASE_NAMES := ["すべて", "ゲームボーイ", "ゲームボーイカラー", "ゲームボーイアドバンス"]
const BASE_FILTER_IDS := ["all", "GB", "GBC", "GBA"]
const FAV_NAME := "お気に入り"
const FAV_FILTER_ID := "fav"

var _buttons: Array[Button] = []
var _names: Array = []
var _ids: Array = []
var _selected := 0
var _compact := false
var _menu: HBoxContainer = null
var _font: Font = null
var _layer: CanvasLayer = null
var _on_pressed: Callable
var _fav_visible := false

# タブ列を作って layer に置く。on_pressed はタブ番号 (0..) を
# 引数に呼ばれる Callable。戻り値は配置した HBoxContainer。
func build_tabs(font: Font, layer: CanvasLayer, on_pressed: Callable) -> HBoxContainer:
	_font = font
	_layer = layer
	_on_pressed = on_pressed
	var menu := HBoxContainer.new()
	menu.position = Vector2(18, 14)
	menu.add_theme_constant_override("separation", 10)
	layer.add_child(menu)
	_menu = menu
	_rebuild_buttons()
	return menu

# ボタンを今のタブ構成で作り直す（お気に入りの出し入れで呼ばれる）。
func _rebuild_buttons() -> void:
	if _menu == null:
		return
	for b in _buttons:
		_menu.remove_child(b)
		b.queue_free()
	_buttons.clear()
	_names = [BASE_NAMES[0]]
	_ids = [BASE_FILTER_IDS[0]]
	if _fav_visible:
		_names.append(FAV_NAME)
		_ids.append(FAV_FILTER_ID)
	for i in range(1, BASE_NAMES.size()):
		_names.append(BASE_NAMES[i])
		_ids.append(BASE_FILTER_IDS[i])
	_selected = clampi(_selected, 0, _ids.size() - 1)
	for ti in _ids.size():
		var b := Button.new()
		b.text = str(_names[ti])
		b.add_theme_font_override("font", _font)
		b.focus_mode = Control.FOCUS_NONE
		var idx := ti
		b.pressed.connect(func() -> void: _on_pressed.call(idx))
		_menu.add_child(b)
		_buttons.append(b)
	_apply_styles()

# お気に入りタブを出す/消す。選択中だったタブが消えたら「すべて」に戻す。
# 戻り値: 構成が変わったら true。
func set_fav_visible(v: bool) -> bool:
	if v == _fav_visible or _menu == null:
		return false
	var selected_id := str(_ids[_selected]) if _ids.size() > 0 else "all"
	_fav_visible = v
	_rebuild_buttons()
	var ni := _ids.find(selected_id)
	_selected = ni if ni >= 0 else 0
	_apply_styles()
	return true

func fav_visible() -> bool:
	return _fav_visible

# 今出ているタブの絞り込み id（並び順）。
func filter_ids() -> Array:
	return _ids.duplicate()

# タブ番号から絞り込み id を引く。
func filter_id_at(ti: int) -> String:
	if ti < 0 or ti >= _ids.size():
		return "all"
	return str(_ids[ti])

# 絞り込み id からタブ番号を引く（無ければ -1）。
func index_of(filter_id: String) -> int:
	return _ids.find(filter_id)

# 選択中のタブを切り替えて見た目を更新する。
func select(ti: int) -> void:
	_selected = clampi(ti, 0, maxi(0, _ids.size() - 1))
	_apply_styles()

func selected() -> int:
	return _selected

# タブの列の画面上の四角（棚のタップ判定と、カートリッジを置く高さに使う）
func rect() -> Rect2:
	if _menu == null:
		return Rect2()
	return _menu.get_global_rect()

# タブ列が今の見た目で必要とする幅。小さい表示にするかの判断には使わない
# （判断は shelf.gd 側で、ボックス側と共通の固定値で行う）。実測の確認用に残す
func required_width() -> float:
	if _menu == null:
		return 0.0
	return _menu.get_combined_minimum_size().x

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
