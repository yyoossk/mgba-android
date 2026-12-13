package main

import (
	"encoding/base64"
	"encoding/json"
	"net/http/httptest"
	"strings"
	"testing"
)

// ---- 端のケース: 上限 ----

func TestLimits(t *testing.T) {
	// 項目 501 個 → 問題（最大500）
	var sb strings.Builder
	sb.WriteString(`{"name":"t","saveSize":8192,"entries":[`)
	for i := 0; i < 501; i++ {
		if i > 0 {
			sb.WriteString(",")
		}
		sb.WriteString(`{"label":"x","offset":0,"type":"u8"}`)
	}
	sb.WriteString(`]}`)
	expectProblem(t, sb.String(), "最大500個")

	// チェックサム 129 個 → 問題（最大128）
	sb.Reset()
	sb.WriteString(`{"name":"t","saveSize":8192,"entries":[{"label":"x","offset":0,"type":"u8"}],"checksum":[`)
	for i := 0; i < 129; i++ {
		if i > 0 {
			sb.WriteString(",")
		}
		sb.WriteString(`{"offset":0,"type":"u8","algorithm":"sum","from":1,"to":16}`)
	}
	sb.WriteString(`]}`)
	expectProblem(t, sb.String(), "最大128個")

	// 空白だけの名前・空白まじりの数
	expectProblem(t, `{"name":"   ","saveSize":8192,"entries":[{"label":"x","offset":0,"type":"u8"}]}`, "プラグイン名")
	p := mustValid(t, `{"name":"t","saveSize":" 8192 ","entries":[{"label":"x","offset":" 0x10 ","type":"u8"}]}`)
	if p.entries[0].offset.val != 16 {
		t.Fatalf("whitespace hex offset: got %d, want 16", p.entries[0].offset.val)
	}
	// 変な文字の数
	expectProblem(t, `{"name":"t","saveSize":8192,"entries":[{"label":"x","offset":"12a","type":"u8"}]}`, "数字で書いてください")
	expectProblem(t, `{"name":"t","saveSize":8192,"entries":[{"label":"x","offset":"-0x10","type":"u8"}]}`, "数字で書いてください")
	expectProblem(t, `{"name":"t","saveSize":8192,"entries":[{"label":"x","offset":"","type":"u8"}]}`, "数字で書いてください")
	// 境界ちょうど: offset+幅 == 大きさ はOK、1つ外は問題
	mustValid(t, `{"name":"t","saveSize":8192,"entries":[{"label":"x","offset":8191,"type":"u8"}]}`)
	expectProblem(t, `{"name":"t","saveSize":8192,"entries":[{"label":"x","offset":8192,"type":"u8"}]}`, "はみ出しています")
	mustValid(t, `{"name":"t","saveSize":8192,"entries":[{"label":"x","offset":8188,"type":"u32"}]}`)
	expectProblem(t, `{"name":"t","saveSize":8192,"entries":[{"label":"x","offset":8189,"type":"u32"}]}`, "はみ出しています")
}

// 選択肢の値の重複はアプリと同じく後勝ち（名前は後のもの、キーは1つ）。
func TestDuplicateOptionValues(t *testing.T) {
	p := mustValid(t, `{"name":"t","saveSize":8192,"entries":[{"label":"x","offset":0,"type":"u8","options":{"0":"a","1":"b","0":"c"}}]}`)
	opts := p.entries[0].options
	if len(opts) != 2 {
		t.Fatalf("options after dedupe: got %d, want 2 (%v)", len(opts), opts)
	}
	for _, o := range opts {
		if o.val == 0 && o.label != "c" {
			t.Fatalf("duplicate option value: label = %q, want c (later wins)", o.label)
		}
	}
	out := pluginJSON(p)
	if strings.Count(out, `"0":`) != 1 {
		t.Fatalf("emitted JSON must contain key \"0\" once:\n%s", out)
	}
}

// ---- チェックサム計算の境界 ----

func TestChecksumEdges(t *testing.T) {
	// sum u8 の桁あふれ: 255×4 = 1020 → 1020 & 0xFF = 252
	p := mustValid(t, `{"name":"t","saveSize":16,"entries":[{"label":"x","offset":8,"type":"u8"}],"checksum":[{"offset":4,"type":"u8","algorithm":"sum","from":0,"to":4}]}`)
	data := []byte{255, 255, 255, 255, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0}
	if got := computeChecksum(p.checksums[0], data); got != 252 {
		t.Fatalf("sum u8 wrap: got %d, want 252", got)
	}
	// fold に大きな add: add=0x10000、データ0 → 合計 0x10000 → 折り畳み (0x10000 + 1) & 0xFFFF = 1
	p2 := mustValid(t, `{"name":"t","saveSize":16,"entries":[{"label":"x","offset":8,"type":"u8"}],"checksum":[{"offset":4,"type":"u16","algorithm":"fold","from":0,"to":4,"add":"0x10000"}]}`)
	if got := computeChecksum(p2.checksums[0], make([]byte, 16)); got != 1 {
		t.Fatalf("fold add overflow: got %d, want 1", got)
	}
	// 格納が末尾バイト・範囲はその手前まで
	p4 := mustValid(t, `{"name":"t","saveSize":16,"entries":[{"label":"x","offset":0,"type":"u8"}],"checksum":[{"offset":15,"type":"u8","algorithm":"sum","from":12,"to":15}]}`)
	d4 := make([]byte, 16)
	d4[12], d4[13], d4[14] = 10, 20, 30
	if got := computeChecksum(p4.checksums[0], d4); got != 60 {
		t.Fatalf("sum at tail: got %d, want 60", got)
	}
	d4[15] = 60
	if got := readStoredChecksum(p4.checksums[0], d4); got != 60 {
		t.Fatalf("stored at tail: got %d, want 60", got)
	}
	// ビッグエンディアンの読み戻し（末尾2バイト）
	p5 := mustValid(t, `{"name":"t","saveSize":16,"entries":[{"label":"x","offset":0,"type":"u8"}],"checksum":[{"offset":14,"type":"u16","endian":"big","algorithm":"sum","from":0,"to":14}]}`)
	d5 := make([]byte, 16)
	d5[14], d5[15] = 0x12, 0x34
	if got := readStoredChecksum(p5.checksums[0], d5); got != 0x1234 {
		t.Fatalf("big endian stored: got %#x, want 0x1234", got)
	}
}

// ---- 往復: 画面状態 → JSON → 読み戻し ----

func TestStateRoundTripFull(t *testing.T) {
	stateText := `{
		"name": "往復テスト", "game": "ABCD", "saveSize": "8192",
		"entries": [
			{"kind":"number","label":"お金","offset":"0x100","type":"u16","min":"0","max":"9999","bit":"0","options":""},
			{"kind":"flag","label":"鍵","offset":"512","type":"u8","min":"","max":"","bit":"3","options":""},
			{"kind":"choice","label":"難易度","offset":"0x300","type":"u8","min":"","max":"","bit":"0","options":"0=かんたん\n2=むずかしい"}
		],
		"checksums": [
			{"offset":"0","type":"u16","endian":"little","algorithm":"sum","from":"2","to":"8192","add":"0x4638"},
			{"offset":"0x1FF0","type":"u16","endian":"big","algorithm":"fold","from":"0x1000","to":"0x1F80","add":""}
		]
	}`
	stateRoot := mustParse(t, stateText)
	tree := stateToTree(stateRoot)
	parsed, err := parseJSON(writeTree(tree))
	if err != nil {
		t.Fatalf("state tree does not reparse: %v", err)
	}
	p, problems := validatePlugin(parsed, nil, "ja")
	if len(problems) > 0 {
		t.Fatalf("round trip problems: %v", problems)
	}
	if len(p.entries) != 3 || len(p.checksums) != 2 {
		t.Fatalf("entries/checksums: got %d/%d, want 3/2", len(p.entries), len(p.checksums))
	}
	// 保存 JSON → 読み戻し状態が元の画面状態と一致する
	out := pluginJSON(p)
	reparsed, err := parseJSON(out)
	if err != nil {
		t.Fatalf("plugin JSON does not reparse: %v", err)
	}
	st := loadToState(reparsed)
	if st["name"] != "往復テスト" || st["game"] != "ABCD" || st["saveSize"] != "8192" {
		t.Fatalf("state head mismatch: %v", st)
	}
	ents := st["entries"].([]any)
	if len(ents) != 3 {
		t.Fatalf("state entries: got %d", len(ents))
	}
	e0 := ents[0].(map[string]any)
	if e0["kind"] != "number" || e0["label"] != "お金" || e0["offset"] != "0x100" || e0["type"] != "u16" || e0["min"] != "0" || e0["max"] != "9999" {
		t.Fatalf("entry0 mismatch: %v", e0)
	}
	e1 := ents[1].(map[string]any)
	if e1["kind"] != "flag" || e1["bit"] != "3" {
		t.Fatalf("entry1 mismatch: %v", e1)
	}
	e2 := ents[2].(map[string]any)
	if e2["kind"] != "choice" || e2["options"] != "0=かんたん\n2=むずかしい" {
		t.Fatalf("entry2 mismatch: %v", e2)
	}
	cks := st["checksums"].([]any)
	if len(cks) != 2 {
		t.Fatalf("state checksums: got %d", len(cks))
	}
	c1 := cks[1].(map[string]any)
	if c1["endian"] != "big" || c1["algorithm"] != "fold" || c1["from"] != "0x1000" {
		t.Fatalf("checksum1 mismatch: %v", c1)
	}
}

// ---- .sav 確認ハンドラ ----

func TestCheckSavHandler(t *testing.T) {
	langMu.Lock()
	activeLang = "ja"
	langLocked = true
	langMu.Unlock()

	state := map[string]any{
		"name": "t", "game": "", "saveSize": "8192",
		"entries":   []any{map[string]any{"kind": "number", "label": "x", "offset": "0x100", "type": "u8", "min": "", "max": "", "bit": "0", "options": ""}},
		"checksums": []any{map[string]any{"offset": "0", "type": "u16", "endian": "little", "algorithm": "sum", "from": "2", "to": "8192", "add": "0x4638"}},
	}
	call := func(sav []byte) map[string]any {
		body, _ := json.Marshal(map[string]any{"state": state, "sav": base64.StdEncoding.EncodeToString(sav)})
		req := httptest.NewRequest("POST", "/api/checksav", strings.NewReader(string(body)))
		rec := httptest.NewRecorder()
		handleCheckSav(rec, req)
		var out map[string]any
		if err := json.Unmarshal(rec.Body.Bytes(), &out); err != nil {
			t.Fatalf("checksav response is not JSON: %v", err)
		}
		return out
	}
	linesOf := func(out map[string]any) []string {
		var lines []string
		if arr, ok := out["lines"].([]any); ok {
			for _, l := range arr {
				lines = append(lines, l.(string))
			}
		}
		return lines
	}

	// 正しいセーブ（チェックサム = 0x4638 + 全0 = 0x4638 → [0]=0x38, [1]=0x46）
	sav := make([]byte, 8192)
	sav[0], sav[1] = 0x38, 0x46
	out := call(sav)
	lines := linesOf(out)
	if len(lines) != 2 || !strings.Contains(lines[0], "合っています") || !strings.Contains(lines[1], "正しい") {
		t.Fatalf("valid sav lines: %v", lines)
	}
	// 1バイト壊す → 壊れています（計算値つき）
	sav[100] = 7
	out = call(sav)
	lines = linesOf(out)
	if len(lines) != 2 || !strings.Contains(lines[1], "壊れています") || !strings.Contains(lines[1], "計算した値 17983") {
		t.Fatalf("broken sav lines: %v", lines)
	}
	// 小さいセーブ → 大きさが合いません
	out = call(make([]byte, 2048))
	lines = linesOf(out)
	if len(lines) == 0 || !strings.Contains(lines[0], "合いません") {
		t.Fatalf("small sav lines: %v", lines)
	}
}
