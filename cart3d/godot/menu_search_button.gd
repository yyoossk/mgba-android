extends RefCounted
# menu_search_button.gd
# 上の帯の「探す」ボタン（シンプルなメニューのツールバーの検索項目と同じ）。
# shelf.gd の _ready() から呼ぶ。実際に押せる Button で、押すと shelf.gd が
# 渡したコールバックが呼ばれ、menu_bridge.gd 経由でアプリへ返る
# （アプリ側が検索の入力を出し、棚の一覧を絞る）。
#
# 見た目と場所は、アプリ側で実物のツールバーを測った値（top_layout）で決まる：
# 場所・幅・文字の大きさはピクセルで届き、棚が単位へ換算して渡す。
# 地色なしの文字だけ（ツールバーの題字ボタンと同じ）。字の色はタブと同じ濃い色。
# 配置が届くまでは出さない（大きさの分からないボタンを適当に出さないため）。

# 字の色（タブと同じ。menu_tabs.gd の TEXT_COLOR と同じ値）
const TEXT_COLOR := Color(0.122, 0.122, 0.169)

# 検索ボタンを作って layer に置く。on_pressed は引数なしの Callable。
# 戻り値は作った Button（配置の適用は apply_layout）。
static func build_button(layer: CanvasLayer, font: Font, on_pressed: Callable) -> Button:
	var b := Button.new()
	b.focus_mode = Control.FOCUS_NONE
	b.visible = false
	b.add_theme_font_override("font", font)
	b.add_theme_color_override("font_color", TEXT_COLOR)
	b.add_theme_color_override("font_hover_color", TEXT_COLOR)
	b.add_theme_color_override("font_pressed_color", TEXT_COLOR)
	b.add_theme_color_override("font_focus_color", TEXT_COLOR)
	var s := StyleBoxEmpty.new()
	b.add_theme_stylebox_override("normal", s)
	b.add_theme_stylebox_override("hover", s)
	b.add_theme_stylebox_override("pressed", s)
	b.add_theme_stylebox_override("focus", s)
	b.pressed.connect(on_pressed)
	layer.add_child(b)
	return b

# 配置を適用する（棚の単位）。label はアプリの言語の「探す」、text_size は
# ツールバー側の文字の大きさ（ピクセルから換算した単位）。
# rect はボタンの場所と大きさ（高さは帯の高さ）。
static func apply_layout(b: Button, label: String, text_size: float, rect: Rect2) -> void:
	b.text = label
	b.add_theme_font_size_override("font_size", maxi(1, int(round(text_size))))
	b.position = rect.position
	b.size = rect.size
	b.visible = true
