package main

import (
	"encoding/json"
	"os"
	"strings"
	"testing"
)

func mustParse(t *testing.T, text string) *jVal {
	t.Helper()
	root, err := parseJSON(text)
	if err != nil {
		t.Fatalf("parseJSON: %v", err)
	}
	return root
}

func mustValid(t *testing.T, text string) *plugin {
	t.Helper()
	p, problems := validatePlugin(mustParse(t, text), nil, "ja")
	if len(problems) > 0 {
		t.Fatalf("expected valid, got problems: %v", problems)
	}
	return p
}

func expectProblem(t *testing.T, text string, substr string) {
	t.Helper()
	_, problems := validatePlugin(mustParse(t, text), nil, "ja")
	for _, p := range problems {
		if strings.Contains(p, substr) {
			return
		}
	}
	t.Fatalf("expected a problem containing %q, got: %v", substr, problems)
}

// 見本ファイル（DQM1: 項目＋チェックサム）がそのまま通ること
func TestExampleFileValid(t *testing.T) {
	b, err := os.ReadFile("example.json")
	if err != nil {
		t.Fatal(err)
	}
	p := mustValid(t, string(b))
	if len(p.entries) != 10 {
		t.Fatalf("entries = %d, want 10", len(p.entries))
	}
	if len(p.checksums) != 1 {
		t.Fatalf("checksums = %d, want 1", len(p.checksums))
	}
	c := p.checksums[0]
	if c.offset.val != 0 || c.width != 2 || c.endian != "" && c.endian != "little" ||
		c.algorithm != "sum" || c.from.val != 2 || c.to.val != 0x2000 {
		t.Fatalf("unexpected checksum: %+v", c)
	}
	if c.add == nil || c.add.val != 0x4638 {
		t.Fatalf("add = %v, want 0x4638", c.add)
	}
	if p.saveSize == nil || p.saveSize.val != 8192 {
		t.Fatalf("saveSize = %v, want 8192", p.saveSize)
	}
}

// 見本 → 画面の状態 → JSON → 再検証で、意味が変わらないこと
func TestExampleRoundTripThroughState(t *testing.T) {
	b, err := os.ReadFile("example.json")
	if err != nil {
		t.Fatal(err)
	}
	direct := mustValid(t, string(b))

	state := loadToState(mustParse(t, string(b)))
	sb, _ := json.Marshal(state)
	stateTree, err := parseJSON(string(sb))
	if err != nil {
		t.Fatal(err)
	}
	tree := stateToTree(stateTree)
	reparsed, err := parseJSON(writeTree(tree))
	if err != nil {
		t.Fatal(err)
	}
	again, problems := validatePlugin(reparsed, nil, "ja")
	if len(problems) > 0 {
		t.Fatalf("round trip problems: %v", problems)
	}
	if pluginJSON(direct) != pluginJSON(again) {
		t.Fatalf("round trip changed the plugin:\n--- direct ---\n%s\n--- again ---\n%s", pluginJSON(direct), pluginJSON(again))
	}
}

// DQM1 のチェックサム（手計算）: 合計 = 0x4638 + 範囲のバイト合計、下位16ビット
func TestDQM1ChecksumByHand(t *testing.T) {
	p := mustValid(t, `{"name":"t","saveSize":8192,"entries":[{"label":"x","offset":"0x300","type":"u8"}],"checksum":[
		{"offset":"0x0","type":"u16","algorithm":"sum","from":"0x2","to":"0x2000","add":"0x4638"}]}`)
	c := p.checksums[0]
	data := make([]byte, 8192)
	// 全部0なら合計は 0x4638 そのもの
	if got := computeChecksum(c, data); got != 0x4638 {
		t.Fatalf("zero save: got %#x, want 0x4638", got)
	}
	data[2] = 1
	data[8191] = 2
	// 0x4638 + 1 + 2 = 0x463B
	if got := computeChecksum(c, data); got != 0x463B {
		t.Fatalf("got %#x, want 0x463B", got)
	}
	// 格納（リトルエンディアン）して読み戻す
	data[0] = 0x3B
	data[1] = 0x46
	if got := readStoredChecksum(c, data); got != 0x463B {
		t.Fatalf("stored: got %#x, want 0x463B", got)
	}
	// 範囲の外（先頭2バイト）は合計に影響しない
	data[0] = 0xFF
	if got := computeChecksum(c, data); got != 0x463B {
		t.Fatalf("storage bytes must not affect the sum: got %#x", got)
	}
}

// fold の手計算: ワード 0x00000001 と 0x00010000 の合計 0x00010001 を折り畳むと
// (0x10001 + (0x10001 >> 16)) & 0xFFFF = 0x10002 & 0xFFFF = 2
func TestFoldChecksumByHand(t *testing.T) {
	p := mustValid(t, `{"name":"t","saveSize":8192,"entries":[{"label":"x","offset":"0x300","type":"u8"}],"checksum":[
		{"offset":"0x100","type":"u16","algorithm":"fold","from":"0x0","to":"0x8"}]}`)
	c := p.checksums[0]
	data := make([]byte, 8192)
	data[0] = 0x01
	data[6] = 0x01
	if got := computeChecksum(c, data); got != 2 {
		t.Fatalf("fold: got %d, want 2", got)
	}
}

// 壊れたプラグインの判定（アプリの取り込みで落ちる形）
func TestBrokenPlugins(t *testing.T) {
	// offset がセーブの大きさをはみ出す
	expectProblem(t, `{"name":"t","saveSize":8192,"entries":[{"label":"x","offset":"0x9000","type":"u8"}]}`, "はみ出しています")
	// bit の範囲
	expectProblem(t, `{"name":"t","saveSize":8192,"entries":[{"label":"x","offset":0,"bit":8}]}`, "bit は0〜7")
	// min > max
	expectProblem(t, `{"name":"t","saveSize":8192,"entries":[{"label":"x","offset":0,"type":"u8","min":10,"max":5}]}`, "min が max")
	// 選択肢に u32
	expectProblem(t, `{"name":"t","saveSize":8192,"entries":[{"label":"x","offset":0,"type":"u32","options":{"0":"a"}}]}`, "u8 か u16")
	// チェックサムの格納場所が自分の範囲の中
	expectProblem(t, `{"name":"t","saveSize":8192,"checksum":[{"offset":"0x10","type":"u16","algorithm":"sum","from":"0x0","to":"0x100"}]}`, "対象範囲の中")
	// 2つのブロックの格納場所が重なる
	expectProblem(t, `{"name":"t","saveSize":8192,"checksum":[
		{"offset":"0x0","type":"u16","algorithm":"sum","from":"0x10","to":"0x100"},
		{"offset":"0x1","type":"u8","algorithm":"sum","from":"0x10","to":"0x100"}]}`, "重なっています")
	// fold の範囲が4の倍数でない
	expectProblem(t, `{"name":"t","saveSize":8192,"checksum":[{"offset":"0x100","type":"u16","algorithm":"fold","from":"0x0","to":"0x6"}]}`, "4の倍数")
	// fold を u8 で格納
	expectProblem(t, `{"name":"t","saveSize":8192,"checksum":[{"offset":"0x100","type":"u8","algorithm":"fold","from":"0x0","to":"0x8"}]}`, "u16 だけ")
	// u8 に endian
	expectProblem(t, `{"name":"t","saveSize":8192,"checksum":[{"offset":"0x100","type":"u8","endian":"big","algorithm":"sum","from":"0x0","to":"0x8"}]}`, "u16 か u32 のときだけ")
	// 名前が無い
	expectProblem(t, `{"saveSize":8192,"entries":[{"label":"x","offset":0,"type":"u8"}]}`, "プラグイン名")
	// game も saveSize も無い
	expectProblem(t, `{"name":"t","entries":[{"label":"x","offset":0,"type":"u8"}]}`, "どちらかが必要です")
	// 項目が無い（チェックサムだけのプラグインは不可）
	expectProblem(t, `{"name":"t","saveSize":8192}`, "項目が1つもありません")
	expectProblem(t, `{"name":"t","saveSize":8192,"entries":[],"checksum":[{"offset":"0x0","type":"u16","algorithm":"sum","from":"0x2","to":"0x100"}]}`, "項目が1つもありません")
	expectProblem(t, `{"name":"t","saveSize":8192,"checksum":[{"offset":"0x0","type":"u16","algorithm":"sum","from":"0x2","to":"0x100"}]}`, "項目が1つもありません")
	// チェックサムの範囲がセーブをはみ出す
	expectProblem(t, `{"name":"t","saveSize":8192,"checksum":[{"offset":"0x0","type":"u16","algorithm":"sum","from":"0x2","to":"0x9000"}]}`, "はみ出しています")
}

// 数の書き方: 10進の数と "0x…" の文字列が同じ値になること
func TestNumberForms(t *testing.T) {
	a := mustValid(t, `{"name":"t","saveSize":8192,"entries":[{"label":"x","offset":256,"type":"u8"}]}`)
	b := mustValid(t, `{"name":"t","saveSize":"0x2000","entries":[{"label":"x","offset":"0x100","type":"u8"}]}`)
	if a.entries[0].offset.val != b.entries[0].offset.val {
		t.Fatalf("offset mismatch: %d vs %d", a.entries[0].offset.val, b.entries[0].offset.val)
	}
	// 小数は数として読めない
	expectProblem(t, `{"name":"t","saveSize":8192,"entries":[{"label":"x","offset":1.5,"type":"u8"}]}`, "数字で書いてください")
}

// 項目の endian: 数値・選択肢で big が通り、書き出しと画面状態の往復で保たれること
func TestEntryEndian(t *testing.T) {
	p := mustValid(t, `{"name":"t","saveSize":8192,"entries":[
		{"label":"a","offset":"0x10","type":"u16","endian":"big"},
		{"label":"b","offset":"0x14","type":"u32","endian":"little"},
		{"label":"c","offset":"0x20","type":"u16","options":{"0":"x","1":"y"},"endian":"big"},
		{"label":"d","offset":"0x24","type":"u8"}]}`)
	if p.entries[0].endian != "big" {
		t.Fatalf("entries[0].endian = %q, want big", p.entries[0].endian)
	}
	if p.entries[1].endian != "little" {
		t.Fatalf("entries[1].endian = %q, want little", p.entries[1].endian)
	}
	if p.entries[2].endian != "big" {
		t.Fatalf("entries[2].endian = %q, want big", p.entries[2].endian)
	}
	if p.entries[3].endian != "" {
		t.Fatalf("entries[3].endian = %q, want empty", p.entries[3].endian)
	}
	// 書き出しでは big のときだけ "endian" が出る（little・無指定は従来の形のまま）
	out := pluginJSON(p)
	if n := strings.Count(out, `"endian": "big"`); n != 2 {
		t.Fatalf("pluginJSON has %d big-endian entries, want 2:\n%s", n, out)
	}
	// 画面の状態を往復しても意味が変わらない
	state := loadToState(mustParse(t, out))
	sb, _ := json.Marshal(state)
	stateTree, err := parseJSON(string(sb))
	if err != nil {
		t.Fatal(err)
	}
	reparsed, err := parseJSON(writeTree(stateToTree(stateTree)))
	if err != nil {
		t.Fatal(err)
	}
	again, problems := validatePlugin(reparsed, nil, "ja")
	if len(problems) > 0 {
		t.Fatalf("round trip problems: %v", problems)
	}
	if pluginJSON(again) != out {
		t.Fatalf("round trip changed the plugin:\n--- before ---\n%s\n--- after ---\n%s", out, pluginJSON(again))
	}
	// 壊れた形: 知らない値、u8 の数値・u8 の選択肢への endian
	expectProblem(t, `{"name":"t","saveSize":8192,"entries":[{"label":"x","offset":0,"type":"u16","endian":"middle"}]}`, "little か big")
	expectProblem(t, `{"name":"t","saveSize":8192,"entries":[{"label":"x","offset":0,"type":"u8","endian":"big"}]}`, "u16 か u32 のときだけ")
	expectProblem(t, `{"name":"t","saveSize":8192,"entries":[{"label":"x","offset":0,"type":"u8","options":{"0":"a"},"endian":"big"}]}`, "u16 か u32 のときだけ")
}

// 入れ子の深さ上限（アプリと同じ32）
func TestJSONDepthLimit(t *testing.T) {
	deep := strings.Repeat("[", 40) + strings.Repeat("]", 40)
	if _, err := parseJSON(deep); err == nil {
		t.Fatal("expected a depth error")
	}
}
