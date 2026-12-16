extends Node
# menu_bridge.gd
# Android アプリ (Kotlin) と棚 (shelf.gd) の橋渡しノード。
# シーン上は Shelf (ルート) の子ノード "MenuBridge" として置かれる
# (パス: /root/Shelf/MenuBridge)。shelf.gd が _ready() で生成し、
# 自分自身を bind_shelf() で登録する。
#
# アプリ側との接続 (Godot 4.4 の Android プラグインの仕組み):
# - アプリ → Godot: CartMenuPlugin (Kotlin) がプラグインシグナル
#   "games_set" (JSON 文字列) を emit する。このノードが _ready() で
#   Engine シングルトン "CartMenuPlugin" の games_set に接続し、
#   JSON を解釈して set_games() を呼ぶ。
# - Godot → アプリ: このノードがプラグインの @UsedByGodot メソッド
#   onCartChosen / onCartLongPressed / onFilterChanged /
#   onSettingsRequested を呼ぶ (シングルトンが無い環境 = PC 上の
#   確認では呼ばず、ローカルシグナルだけ出す)。
# ローカルのシグナル (cart_chosen 等) は常に emit する。

signal cart_chosen(index: int, entry: Dictionary)
signal cart_long_pressed(index: int, entry: Dictionary)
signal filter_changed(filter_id: String)
signal settings_requested()
signal search_requested()

const PLUGIN_NAME := "CartMenuPlugin"

var games: Array = []
# カートリッジの並び方（アプリの設定 cartArrangement）:
# "angled" = 中央は角度付き（今まで通り、既定）、"normal" = 中央も真正面
var cart_arrangement: String = "angled"
# 開くときの絞り込みと真ん中のゲーム（アプリから「戻ってきたときの復元」として
# 届く。棚がまだ登録されていなければ、bind_shelf のときに渡す）
var start_filter: String = ""
var start_game: String = ""
# 画面の実寸と密度（アプリの displayMetrics 由来。正方形に近い端末での
# 表示調整の判定に使う。0 のときは未着で、棚は DisplayServer 側で判定する）
var display_w: int = 0
var display_h: int = 0
var display_density: float = 0.0
# タブの構成（アプリから届く）。コレクションが 1 つ以上あるときは
# tabs_mode = "collections" で、tabs_list がコレクション名の並び
# （各要素は {"id": "col:<コレクション id>", "name": 名前}）になり、
# 棚のタブはその並びだけになる。それ以外は "standard"（従来のタブ）
var tabs_mode: String = "standard"
var tabs_list: Array = []
var tabs_received: bool = false
# 上の帯の配置（アプリ側で実物のツールバーを測った値。ピクセル単位）。
# シンプルなメニューと全く同じ並び・大きさにするため、帯の高さ・タブの
# 中央寄せの軸・タブの領域・検索ボタンと歯車の場所をアプリから受ける。
# 形は {"win_w": int, "win_h": int, "band_h": float,
#       "tab_center_x": float, "tab_region_left": float, "tab_region_right": float,
#       "search": {"x": float, "w": float, "text_px": float, "label": String},
#       "gear": {"x": float, "w": float, "circle": float}}
# （search が無い形のときは検索ボタンを出さない）
var top_layout: Dictionary = {}
var top_received: bool = false
# 現在真ん中に選ばれているゲームの一覧内 index (渡された一覧全体の
# 中の位置) と、その要素。shelf.gd が選択のたびに更新する。
var current_index: int = 0
var current_entry: Dictionary = {}

var _shelf: Node = null
var _plugin: Object = null

func _ready() -> void:
	if Engine.has_singleton(PLUGIN_NAME):
		_plugin = Engine.get_singleton(PLUGIN_NAME)
		if _plugin != null and _plugin.has_signal("games_set"):
			_plugin.connect("games_set", _on_plugin_games_set)
		# コントローラーのボタン（アプリが受け取って、ここへ知らせる）
		if _plugin != null and _plugin.has_signal("command"):
			_plugin.connect("command", _on_plugin_command)
		# カートリッジの並び方（アプリの設定 cartArrangement。専用シグナルで
		# 届く形にも受けられるようにしておく。command 経由の形は
		# _on_plugin_command 側で受ける）
		if _plugin != null and _plugin.has_signal("cart_arrangement_set"):
			_plugin.connect("cart_arrangement_set", _on_plugin_cart_arrangement_set)
		# 開くときの絞り込みと真ん中のゲーム（戻ってきたときの復元）
		if _plugin != null and _plugin.has_signal("start_set"):
			_plugin.connect("start_set", _on_plugin_start_set)
		# 画面の実寸と密度（正方形に近い端末での表示調整の判定用）
		if _plugin != null and _plugin.has_signal("display_set"):
			_plugin.connect("display_set", _on_plugin_display_set)
		# タブの構成（コレクションモードのときはコレクション名の並び）
		if _plugin != null and _plugin.has_signal("tabs_set"):
			_plugin.connect("tabs_set", _on_plugin_tabs_set)
		# 上の帯の配置（シンプル側のツールバーを実測した値）
		if _plugin != null and _plugin.has_signal("top_layout_set"):
			_plugin.connect("top_layout_set", _on_plugin_top_layout_set)

# shelf.gd から呼ばれる。棚への委譲先を登録する。
func bind_shelf(shelf_node: Node) -> void:
	_shelf = shelf_node
	# 並び方が先に届いていたら、登録された棚へそのまま渡す
	if _shelf != null and _shelf.has_method("apply_cart_arrangement"):
		_shelf.apply_cart_arrangement(cart_arrangement)
	# 復元の開始位置が先に届いていたら、登録された棚へそのまま渡す
	if _shelf != null and _shelf.has_method("apply_start") and (start_filter != "" or start_game != ""):
		_shelf.apply_start(start_filter, start_game)
	# 画面情報が先に届いていたら、登録された棚へそのまま渡す
	if _shelf != null and _shelf.has_method("apply_display") and display_density > 0.0:
		_shelf.apply_display(display_w, display_h, display_density)
	# タブの構成が先に届いていたら、登録された棚へそのまま渡す
	if _shelf != null and _shelf.has_method("apply_tabs") and tabs_received:
		_shelf.apply_tabs(tabs_mode, tabs_list)
	# 上の帯の配置が先に届いていたら、登録された棚へそのまま渡す
	if _shelf != null and _shelf.has_method("apply_top_layout") and top_received:
		_shelf.apply_top_layout(top_layout)

# --- アプリ → Godot -------------------------------------------------

func _on_plugin_games_set(json_text: String) -> void:
	var parsed: Variant = JSON.parse_string(json_text)
	if typeof(parsed) == TYPE_ARRAY:
		set_games(parsed)

# アプリから届いた画面の実寸と密度（専用シグナルで届いたとき）。
func _on_plugin_display_set(w: int, h: int, density: float) -> void:
	set_display(w, h, density)

# アプリから届いたタブの構成（JSON 文字列で届いたとき）。
# 形は {"mode": "collections" | "standard", "tabs": [{"id": "col:...", "name": "..."}]}
func _on_plugin_tabs_set(json_text: String) -> void:
	var parsed: Variant = JSON.parse_string(json_text)
	if typeof(parsed) != TYPE_DICTIONARY:
		return
	var d := parsed as Dictionary
	var tabs: Array = (d.get("tabs", []) as Array).duplicate()
	set_tabs(str(d.get("mode", "standard")), tabs)

# タブの構成を受け取る。棚があればそのまま渡し、無ければ bind_shelf のときに渡す。
func set_tabs(mode: String, tabs: Array) -> void:
	tabs_mode = "collections" if mode == "collections" else "standard"
	tabs_list = tabs.duplicate()
	tabs_received = true
	if _shelf != null and _shelf.has_method("apply_tabs"):
		_shelf.apply_tabs(tabs_mode, tabs_list)

# アプリから届いた上の帯の配置（JSON 文字列で届いたとき）。
func _on_plugin_top_layout_set(json_text: String) -> void:
	var parsed: Variant = JSON.parse_string(json_text)
	if typeof(parsed) != TYPE_DICTIONARY:
		return
	set_top_layout(parsed as Dictionary)

# 上の帯の配置を受け取る。棚があればそのまま渡し、無ければ bind_shelf のときに渡す。
func set_top_layout(d: Dictionary) -> void:
	top_layout = d.duplicate()
	top_received = true
	if _shelf != null and _shelf.has_method("apply_top_layout"):
		_shelf.apply_top_layout(top_layout)

# 画面情報を受け取る。棚があればそのまま渡し、無ければ bind_shelf のときに渡す。
func set_display(w: int, h: int, density: float) -> void:
	display_w = w
	display_h = h
	display_density = density
	if _shelf != null and _shelf.has_method("apply_display"):
		_shelf.apply_display(w, h, density)

# アプリから届いたカートリッジの並び方（専用シグナルで届いたとき）。
func _on_plugin_cart_arrangement_set(value: String) -> void:
	set_cart_arrangement(value)

# アプリから届いた「開くときの絞り込みと真ん中のゲーム」（戻ってきたときの復元）。
func _on_plugin_start_set(filter_id: String, game_id: String) -> void:
	set_start(filter_id, game_id)

# 復元の開始位置を受ける。棚があればそのまま渡し、無ければ bind_shelf のときに渡す。
func set_start(filter_id: String, game_id: String) -> void:
	start_filter = filter_id
	start_game = game_id
	if _shelf != null and _shelf.has_method("apply_start"):
		_shelf.apply_start(filter_id, game_id)

# カートリッジの並び方を受ける（アプリの設定 cartArrangement）。
# "normal" / "angled" 以外が来たら既定の "angled" として扱い、棚へ渡す。
func set_cart_arrangement(value: String) -> void:
	cart_arrangement = "normal" if value == "normal" else "angled"
	if _shelf != null and _shelf.has_method("apply_cart_arrangement"):
		_shelf.apply_cart_arrangement(cart_arrangement)

# アプリから届いたコントローラーの操作。
#   left / right：送る、choose：遊ぶ、menu：メニュー、tab_prev / tab_next：絞り込み、settings：歯車
#   cartArrangement:normal / cartArrangement:angled：カートリッジの並び方
func _on_plugin_command(cmd: String) -> void:
	if cmd.begins_with("cartArrangement:"):
		set_cart_arrangement(cmd.trim_prefix("cartArrangement:"))
		return
	# 下画面パネルの絞り込みボタン（棚のタブと同じ切り替え。set_filter 経由で
	# filter_changed がアプリへ戻るので、パネル側の選択表示も合う）
	if cmd.begins_with("filter:"):
		set_filter(cmd.trim_prefix("filter:"))
		return
	match cmd:
		"left":
			move(-1)
		"right":
			move(1)
		"choose":
			choose_current()
		"menu":
			long_press_current()
		"tab_prev":
			if _shelf != null and _shelf.has_method("step_filter"):
				_shelf.step_filter(-1)
		"tab_next":
			if _shelf != null and _shelf.has_method("step_filter"):
				_shelf.step_filter(1)
		"settings":
			open_settings()

# アプリからゲーム一覧を渡す。
# games の各要素は Dictionary:
#   {"name": String,          ゲームの名前
#    "platform": String,      "GB" / "GBC" / "GBA"
#    "color_id": String,      カートリッジの色 id (説明.md の 5 の一覧)
#    "label_path": String}    ラベル画像ファイルのパス (端末上の絶対パス。
#                             空文字なら名前入りの無地ラベルになる)
# 戻り値: 受け取った件数。棚はこの一覧だけで組み直される。
func set_games(new_games: Array) -> int:
	games = new_games.duplicate()
	if _shelf != null and _shelf.has_method("apply_games"):
		_shelf.apply_games(games)
	return games.size()

# 選択を前後に動かす (コントローラーの左右・L/R、スワイプの受け口)。
# 戻り値: 移動後の index (一覧全体の中の位置)。
func move(delta: int) -> int:
	if _shelf != null and _shelf.has_method("move_selection"):
		_shelf.move_selection(delta)
	return current_index

# 真ん中のカートリッジを選ぶ (A ボタン / タップの受け口)。
func choose_current() -> void:
	if _shelf != null and _shelf.has_method("choose_current"):
		_shelf.choose_current()

# 真ん中のカートリッジの長押し (X ボタン / 長押しの受け口)。
func long_press_current() -> void:
	if _shelf != null and _shelf.has_method("long_press_current"):
		_shelf.long_press_current()

# 設定を開く (歯車ボタンの受け口)。
func open_settings() -> void:
	if _shelf != null and _shelf.has_method("open_settings"):
		_shelf.open_settings()

# 絞り込みを変える。filter_id: "all" / "GB" / "GBC" / "GBA"。
# 棚の絞り込みを変え、アプリへ filter_changed を返す。
func set_filter(filter_id: String) -> void:
	if _shelf != null and _shelf.has_method("apply_filter"):
		_shelf.apply_filter(filter_id)
	_emit_filter_changed(filter_id)

# --- shelf.gd → このノード (状態の同期と通知) ------------------------

# 棚の選択が変わったときに shelf.gd が呼ぶ。
# アプリへも知らせる（下画面のライブラリパネルが、真ん中のゲームに
# 合わせて表示するため。entry が空 = 真ん中のゲームが無いときは -1）。
func sync_current(full_index: int, entry: Dictionary) -> void:
	current_index = full_index
	current_entry = entry
	if _plugin != null:  # Java のプラグインの関数は has_method では見えない（いつも false）ので確かめずに呼ぶ
		_plugin.call("onCartFocused", -1 if entry.is_empty() else full_index)

# 棚で「遊ぶ」が確定したときに shelf.gd が呼ぶ。
func notify_chosen(full_index: int, entry: Dictionary) -> void:
	sync_current(full_index, entry)
	cart_chosen.emit(full_index, entry)
	if _plugin != null:  # Java のプラグインの関数は has_method では見えない（いつも false）ので確かめずに呼ぶ
		_plugin.call("onCartChosen", full_index)

# 棚で「長押し (メニュー)」が確定したときに shelf.gd が呼ぶ。
func notify_long_pressed(full_index: int, entry: Dictionary) -> void:
	sync_current(full_index, entry)
	cart_long_pressed.emit(full_index, entry)
	if _plugin != null:  # Java のプラグインの関数は has_method では見えない（いつも false）ので確かめずに呼ぶ
		_plugin.call("onCartLongPressed", full_index)

# 棚で歯車が押されたときに shelf.gd が呼ぶ。
func notify_settings() -> void:
	settings_requested.emit()
	if _plugin != null:  # Java のプラグインの関数は has_method では見えない（いつも false）ので確かめずに呼ぶ
		_plugin.call("onSettingsRequested")

# 棚で検索ボタンが押されたときに shelf.gd が呼ぶ。
func notify_search() -> void:
	search_requested.emit()
	if _plugin != null:  # Java のプラグインの関数は has_method では見えない（いつも false）ので確かめずに呼ぶ
		_plugin.call("onSearchRequested")

func _emit_filter_changed(filter_id: String) -> void:
	filter_changed.emit(filter_id)
	if _plugin != null:  # Java のプラグインの関数は has_method では見えない（いつも false）ので確かめずに呼ぶ
		_plugin.call("onFilterChanged", filter_id)
