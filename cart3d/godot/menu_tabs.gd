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
# コレクションモード（アプリにコレクションが 1 つ以上あるとき）。タブは
# コレクション名だけになり、標準のタブ（お気に入り含む）は全部出さない。
# 並びが帯に収まらないときは文字を縮めず、並びを横スクロールにする
# （ScrollContainer で包み、選択中のタブは見える位置へ寄せる。アプリ側の
# タブ（MainActivity の横スクロール）と同じ考え方）。
# 標準モードでは ScrollContainer は作らず、従来の並びのままにする
var _collections_mode := false
# コレクションモードのタブの並び（各要素は {"id": "col:...", "name": 名前}）
var _col_tabs: Array = []
var _scroll: ScrollContainer = null
# スクロールの入れ物の幅（棚が set_scroll_room で知らせる。歯車の分を除いた幅）
var _scroll_room := 0.0
# スクロールの入れ物の左端（棚が set_scroll_rect で知らせる）
var _scroll_left := 0.0
# 上の帯の配置（アプリ側で実物のツールバーを測った値が届いたとき）。
# タブの列は「領域」の中で、ツールバーと同じ軸（_region_center）を中心に置く。
# 領域に収まらないときの扱いはシンプル側と同じ：正方形・コレクションでは
# 横スクロール（_force_scroll は正方形のとき棚が立てる）、それ以外は棚が
# 小さい表示（compact）にしてから渡すので、ここでは領域いっぱいに置く
var _region_on := false
var _region_left := 0.0
var _region_center := 0.0
var _region_right := 0.0
var _force_scroll := false
# 配置と一緒に届いた、タブの文字の大きさと左右の余白（棚の単位）。
# 0 のときは従来の決め方（単位の固定値）。配置が届いたときはツールバーの
# 実測が正本なので、compact の縮小より優先する
var _font_units := 0.0
var _pad_units := 0.0
# 帯の高さ（既定は BAND_H。正方形に近い画面では shelf.gd が set_band_h で大きくする）
var _band_h := BAND_H
# 帯全体の縦の開始位置（棚が set_top_offset で知らせる。シンプル側が
# ステータスバーの分だけ帯を下げるのに合わせ、列ごとこの量だけ下げる）
var _top_off := 0.0
# 正方形に近い画面か（shelf.gd が set_square で知らせる。文字を大きくする）
var _square := false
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
	menu.offset_bottom = _band_h
	menu.alignment = HBoxContainer.ALIGNMENT_CENTER
	menu.add_theme_constant_override("separation", 0)
	menu.mouse_filter = Control.MOUSE_FILTER_IGNORE
	layer.add_child(menu)
	_menu = menu
	_rebuild_buttons()
	return menu

# ボタンを今のタブ構成で作り直す（お気に入りの出し入れ・コレクションモードの
# 切り替えで呼ばれる）。
func _rebuild_buttons() -> void:
	if _menu == null:
		return
	for b in _buttons:
		_menu.remove_child(b)
		b.queue_free()
	_buttons.clear()
	if _collections_mode:
		_names = []
		_ids = []
		for t in _col_tabs:
			var d := t as Dictionary
			_ids.append(str(d.get("id", "")))
			_names.append(str(d.get("name", "")))
	else:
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
		b.custom_minimum_size = Vector2(0, _band_h)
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
# コレクションモードではお気に入りタブ自体が無いので、何もしない
func set_fav_visible(v: bool) -> bool:
	if _collections_mode:
		return false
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

# コレクションモードにする（タブはコレクション名だけ）。tabs は
# {"id": "col:<id>", "name": 名前} の並び。並びを横スクロールできるよう、
# タブの列を ScrollContainer で包む（標準モードでは包まない）
func set_collections(tabs: Array) -> void:
	_col_tabs = tabs.duplicate()
	_collections_mode = true
	_update_scroll_wrap()
	_rebuild_buttons()
	_fit_scroll_deferred()

# 標準モードに戻す（タブは従来の並び。正方形でスクロールが必要なとき以外は
# スクロールの包みも外す）
func set_standard() -> void:
	if not _collections_mode and _scroll == null:
		return
	_collections_mode = false
	_col_tabs = []
	_update_scroll_wrap()
	_rebuild_buttons()
	_relayout_deferred()

func collections_mode() -> bool:
	return _collections_mode

# スクロールの入れ物の幅（画面の幅から歯車の分を引いたもの）を知らせる。
# 棚が画面サイズのたびに呼ぶ
func set_scroll_room(w: float) -> void:
	set_scroll_rect(_scroll_left, w)

# スクロールの入れ物の左端と幅を知らせる（上の帯の配置が届いたときは、
# タブの領域の左端から置く）
func set_scroll_rect(left: float, w: float) -> void:
	if w == _scroll_room and left == _scroll_left:
		return
	_scroll_room = w
	_scroll_left = left
	if _scroll != null:
		_scroll.position = Vector2(maxf(_scroll_left, 0.0), _top_off)
		_scroll.size = Vector2(maxf(_scroll_room, 0.0), _band_h)
		_fit_scroll_deferred()

# 上の帯の配置（タブの領域と中央寄せの軸）を知らせる。値は棚の単位。
# force_scroll のときは、標準モードでもシンプル側（正方形のツールバー）と
# 同じく並びを横スクロールで包む（文字は縮めない）。
# font_units / pad_units はツールバー実測の文字の大きさと余白（0 なら不変）
func set_top_region(left: float, center: float, right: float, force_scroll: bool, font_units := 0.0, pad_units := 0.0) -> void:
	_region_on = true
	_region_left = left
	_region_center = center
	_region_right = right
	_force_scroll = force_scroll
	if font_units > 0.0:
		_font_units = font_units
	if pad_units > 0.0:
		_pad_units = pad_units
	_update_scroll_wrap()
	_apply_styles()

# スクロールで包むかどうかを今の状態に合わせる（コレクションモードか、
# 配置でスクロール指定のときだけ包む）
func _update_scroll_wrap() -> void:
	if _collections_mode or _force_scroll:
		_ensure_scroll()
	elif _scroll != null:
		_detach_scroll()

# タブの列を ScrollContainer で包む（コレクションモードか、正方形で配置が
# スクロール指定のとき）。
# 入れ物は帯の高さいっぱいで、幅は歯車の分を除いた分（set_scroll_room /
# set_scroll_rect）。スクロールバーは出さない（見た目は従来の帯のまま）
func _ensure_scroll() -> void:
	if _scroll != null or _menu == null or _layer == null:
		return
	var sc := ScrollContainer.new()
	sc.horizontal_scroll_mode = ScrollContainer.SCROLL_MODE_SHOW_NEVER
	sc.vertical_scroll_mode = ScrollContainer.SCROLL_MODE_DISABLED
	sc.follow_focus = false
	sc.position = Vector2(maxf(_scroll_left, 0.0), _top_off)
	sc.size = Vector2(maxf(_scroll_room, 0.0), _band_h)
	_layer.remove_child(_menu)
	_menu.anchor_right = 0.0
	_menu.anchor_bottom = 0.0
	_menu.offset_right = 0.0
	_menu.offset_bottom = _band_h
	sc.add_child(_menu)
	_layer.add_child(sc)
	_scroll = sc

# スクロールの包みを外して、タブの列を従来の置き方（帯いっぱい・中央寄せ、
# 配置が届いているときはその領域の中）に戻す
func _detach_scroll() -> void:
	if _scroll == null or _menu == null or _layer == null:
		return
	_scroll.remove_child(_menu)
	_layer.remove_child(_scroll)
	_scroll.queue_free()
	_scroll = null
	_menu.custom_minimum_size = Vector2.ZERO
	_menu.anchor_right = 1.0
	_menu.anchor_bottom = 0.0
	_menu.offset_right = 0.0
	_menu.offset_bottom = _band_h
	_layer.add_child(_menu)
	_relayout_deferred()

# タブの列の置き場所を合わせる（スクロールで包んでいないとき）。
# 配置が届いているときは、ツールバーと同じ軸を中心に、列の実幅で置く
# （選択で太字になり幅が変わったときも、軸は動かさない）。
# 領域より広いときは領域の左端から領域いっぱいに置く（はみ出しは
# 棚側の小さい表示の判断が先に効くので、通常は起きない）
func _relayout_row() -> void:
	if _menu == null or _scroll != null or not _region_on:
		return
	var content := 0.0
	for b in _buttons:
		content += b.get_combined_minimum_size().x
	var region_w := _region_right - _region_left
	_menu.anchor_left = 0.0
	_menu.anchor_right = 0.0
	if content <= region_w:
		# 中心に置くが、列の右端が領域の右端（バッテリーの手前）を
		# 越える置き方にはしない。中心の軸が領域の中央より右にある
		# ため、幅のある列ではそのまま中心に置くと右端が領域を
		# はみ出してバッテリーの場所に字が入り込む（実測：電話の
		# 大きさと 4:3・5:4 の標準タブ）。はみ出すときだけ、右端が
		# 領域の右端に合うところまで左へ寄せる
		var x := _region_center - content / 2.0
		x = clampf(x, _region_left, maxf(_region_left, _region_right - content))
		_menu.position = Vector2(x, _top_off)
		_menu.size = Vector2(content, _band_h)
	else:
		# 領域に収まらないときは、左端から置いてはみ出させるのでは
		# なく、シンプル側と同じく横スクロールで包む（入れ物の範囲は
		# 領域そのもの。字は領域の右端で切れ、バッテリーには届かない。
		# 実測：3:4 の標準タブは列が領域より広く、従来は字が
		# バッテリーと「探す」の場所まで流れていた）
		_scroll_left = _region_left
		_scroll_room = region_w
		_ensure_scroll()
		if _scroll != null:
			_scroll.position = Vector2(maxf(_scroll_left, 0.0), _top_off)
			_scroll.size = Vector2(maxf(_scroll_room, 0.0), _band_h)
			_fit_scroll_deferred()

func _relayout_deferred() -> void:
	call_deferred("_relayout_row")

# スクロールの収まりを合わせる（レイアウトが済んでから呼ぶ）。
# 中身が入れ物より狭いときは、列の最小幅を入れ物の幅にして真ん中に寄せる
# （従来の中央寄せの見た目のまま）。広いときは中身の幅のままにして、
# 横スクロールで全部に届くようにする。文字は縮めない
func _fit_scroll() -> void:
	if _scroll == null or _menu == null:
		return
	var content := 0.0
	for b in _buttons:
		content += b.get_combined_minimum_size().x
	var avail := _scroll.size.x
	_menu.custom_minimum_size = Vector2(maxf(content, avail), _band_h)
	_scroll_selected_into_view()

func _fit_scroll_deferred() -> void:
	if _scroll != null:
		call_deferred("_fit_scroll")

# 選択中のタブがスクロールの見える範囲に全部入るよう寄せる（アプリ側の
# scrollSelectedTabIntoView と同じ考え方）
func _scroll_selected_into_view() -> void:
	if _scroll == null or _selected < 0 or _selected >= _buttons.size():
		return
	var b := _buttons[_selected]
	var view_w := _scroll.size.x
	if view_w <= 0.0:
		return
	var l := b.position.x
	var r := l + b.size.x
	var sx := float(_scroll.scroll_horizontal)
	if r - sx > view_w:
		_scroll.scroll_horizontal = int(r - view_w)
	elif l - sx < 0.0:
		_scroll.scroll_horizontal = int(l)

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
	# コレクションモードでは、選択中のタブが見える位置へ寄せる（太字になって
	# 幅が変わるので、レイアウト後の遅延で合わせる）
	_fit_scroll_deferred()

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

# 帯の高さを変える（正方形に近い画面で大きくする。shelf.gd の帯と必ず同じ値にする）
func set_band_h(h: float) -> void:
	if h == _band_h:
		return
	_band_h = h
	if _menu != null:
		_menu.offset_bottom = _band_h
	if _scroll != null:
		_scroll.size = Vector2(_scroll.size.x, _band_h)
	for b in _buttons:
		b.custom_minimum_size = Vector2(0, _band_h)
	_apply_styles()

# 帯全体の縦の開始位置を知らせる（棚が画面サイズのたびに呼ぶ）。
# 列の置き場所（スクロールの入れ物・素の並びの両方）の y にそのまま使う
func set_top_offset(v: float) -> void:
	if v == _top_off:
		return
	_top_off = v
	if _scroll != null:
		_scroll.position = Vector2(_scroll.position.x, _top_off)
	elif _menu != null:
		_menu.position = Vector2(_menu.position.x, _top_off)

# 正方形に近い画面かどうかを知らせる（文字の大きさだけが変わる）
func set_square(s: bool) -> void:
	if s == _square:
		return
	_square = s
	_apply_styles()

func _apply_styles() -> void:
	# シンプルなメニューと同じ：地色なし、文字 15（狭い画面は 12）、左右の余白 10（6）。
	# 正方形に近い画面では文字 24（狭い画面は 15）、余白 16（8）に大きくする
	# （通常時の 15・10 の 1.6 倍。アプリ側 SquareUi.TOP_SCALE と同じ倍率）
	var font_size := (15 if _compact else 24) if _square else (12 if _compact else 15)
	var margin_x := (8.0 if _compact else 16.0) if _square else (6.0 if _compact else 10.0)
	# 上の帯の配置（ツールバーの実測）が届いているときは、その文字の
	# 大きさと余白が正本（固定値や compact の縮小より優先する）
	if _font_units > 0.0:
		font_size = int(round(_font_units))
	if _pad_units > 0.0:
		margin_x = _pad_units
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
				var uy := _band_h / 2.0 + font_size * 0.62
				ul.anchor_left = 0.5
				ul.anchor_right = 0.5
				ul.anchor_top = 1.0
				ul.anchor_bottom = 1.0
				ul.offset_left = -tw / 2.0
				ul.offset_right = tw / 2.0
				ul.offset_top = uy - _band_h
				ul.offset_bottom = uy + 2.0 - _band_h
	# 文字の大きさが変わると並びの幅も変わる（コレクションモードのスクロールの
	# 収まりを合わせ直す。標準モードでは _fit_scroll_deferred は何もしない）
	_fit_scroll_deferred()
	# 配置が届いているときは、列の置き場所（中央寄せの軸）も合わせ直す
	_relayout_deferred()
