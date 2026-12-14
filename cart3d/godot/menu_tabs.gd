extends RefCounted
# menu_tabs.gd
# 左上の絞り込みタブ（すべて / お気に入り / ゲームボーイ / ゲームボーイカラー /
# ゲームボーイアドバンス）を作る。shelf.gd の _ready() から呼ぶ。
# 「お気に入り」タブは、お気に入りのゲームが 1 本以上あるときだけ出す
# （set_fav_visible で出し入れする。shelf.gd が一覧を受け取るたびに決める）。
# タブは実際に押せる Button で、押すと shelf.gd が渡した
# コールバック (タブ番号) が呼ばれる。
# 見た目はシンプルなメニュー（アプリ側ツールバーの絞り込み）とそろえたもの：
# 白い帯（高さ 56）の上に地色なしの文字だけを幅の中央に並べ、選択中は
# 太字＋下線で不透明、それ以外は同じ濃い字で 60% の薄さ。文字 15、
# 左右の余白 10。画面が狭いときは set_compact(true) で文字 12・余白 6 にし、
# タブが幅に収まるようにする。
# アプリ側のタブ（BoxMenuView.kt の drawTabs）も同じ値で描く。

# タブの並び（お気に入りを除く固定分）。お気に入りは「すべて」の次に入る。
const BASE_NAMES := ["すべて", "ゲームボーイ", "ゲームボーイカラー", "ゲームボーイアドバンス"]
const BASE_FILTER_IDS := ["all", "GB", "GBC", "GBA"]
const FAV_NAME := "お気に入り"
const FAV_FILTER_ID := "fav"
# 上の帯の高さ（シンプルなメニューのツールバーと同じ 56）
const BAND_H := 56.0
# タブの字の色（シンプル側のツールバーの字と同じ濃い色。アプリ側 captionText と同じ）
const TEXT_COLOR := Color(0.122, 0.122, 0.169)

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
	# 白い帯（shelf.gd が layer の最初に置く）の上に、帯いっぱいの高さで
	# 幅いっぱいに広げ、タブの並びを幅の中央に置く（シンプル側と同じ）
	menu.position = Vector2.ZERO
	menu.anchor_right = 1.0
	menu.offset_bottom = BAND_H
	menu.alignment = HBoxContainer.ALIGNMENT_CENTER
	menu.add_theme_constant_override("separation", 0)
	menu.mouse_filter = Control.MOUSE_FILTER_IGNORE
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
		b.custom_minimum_size = Vector2(0, BAND_H)
		# 選択中の下線（Button には下線の仕組みが無いので、字の下に細い帯を置く）
		var ul := ColorRect.new()
		ul.name = "underline"
		ul.color = TEXT_COLOR
		ul.mouse_filter = Control.MOUSE_FILTER_IGNORE
		ul.visible = false
		b.add_child(ul)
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

# タブの列の画面上の四角（棚のタップ判定と、カートリッジを置く高さに使う）。
# 列のコンテナは帯いっぱいに広がっているので、四角はボタン全部の合わさった
# 範囲にする（帯のうちタブが無い所は、今までどおり棚のタップ判定に残す）
func rect() -> Rect2:
	if _buttons.is_empty():
		return Rect2()
	var r := _buttons[0].get_global_rect()
	for i in range(1, _buttons.size()):
		r = r.merge(_buttons[i].get_global_rect())
	return r

# タブ列が今の見た目で必要とする幅。小さい表示にするかの判断には使わない
# （判断は shelf.gd 側で、ボックス側と共通の固定値で行う）。実測の確認用に残す
func required_width() -> float:
	if _menu == null:
		return 0.0
	return _menu.get_combined_minimum_size().x

# 狭い画面向けの小さい表示にする/戻す。
func set_compact(c: bool) -> void:
	if c == _compact:
		return
	_compact = c
	_apply_styles()

func _apply_styles() -> void:
	# シンプルなメニューと同じ：地色なし、文字 15（狭い画面は 12）、左右の余白 10（6）
	var font_size := 12 if _compact else 15
	var margin_x := 6.0 if _compact else 10.0
	# 選択中の太字は、同じフォントの太字版（FontVariation の embolden）で出す
	var bold_font: Font = _font
	if _font != null:
		var fv := FontVariation.new()
		fv.base_font = _font
		fv.variation_embolden = 0.7
		bold_font = fv
	for ti in _buttons.size():
		var b := _buttons[ti]
		var on := ti == _selected
		var f: Font = bold_font if on else _font
		b.add_theme_font_override("font", f)
		b.add_theme_font_size_override("font_size", font_size)
		var col := TEXT_COLOR
		if not on:
			col.a = 0.6
		b.add_theme_color_override("font_color", col)
		b.add_theme_color_override("font_hover_color", col)
		b.add_theme_color_override("font_pressed_color", col)
		b.add_theme_color_override("font_focus_color", col)
		var s := StyleBoxEmpty.new()
		s.content_margin_left = margin_x
		s.content_margin_right = margin_x
		s.content_margin_top = 0
		s.content_margin_bottom = 0
		b.add_theme_stylebox_override("normal", s)
		b.add_theme_stylebox_override("hover", s)
		b.add_theme_stylebox_override("pressed", s)
		b.add_theme_stylebox_override("focus", s)
		# 下線：字の幅で、字の行の下端のすぐ下に置く（フォントの実測から出す。
		# アプリ側の Paint の下線と同じ考え方）。選んでいないタブでは隠す
		var ul := b.get_node("underline") as ColorRect
		if ul != null:
			ul.visible = on
			if on and f != null:
				var tw := f.get_string_size(b.text, HORIZONTAL_ALIGNMENT_LEFT, -1.0, font_size).x
				# 下線の縦位置はフォントの ascent/descent から出さない。土台の
				# フォント・太字版・代替フォントで値がばらつき、実測と合わない
				# ことがあるため（この環境では土台 16.5/25.5、ボタンが実際に
				# 使う字の位置と一致しなかった）。字は帯の中央に置かれ、字の
				# 下端はほぼ「中央＋文字の大きさ×0.5」なので、その少し下に置く
				var uy := BAND_H / 2.0 + font_size * 0.62
				ul.anchor_left = 0.5
				ul.anchor_right = 0.5
				ul.anchor_top = 1.0
				ul.anchor_bottom = 1.0
				ul.offset_left = -tw / 2.0
				ul.offset_right = tw / 2.0
				ul.offset_top = uy - BAND_H
				ul.offset_bottom = uy + 2.0 - BAND_H
