package main

// チェックサム拡張（xor / crc16 / crc32 / unit / ranges / invert / u32 格納）のテスト。
// CRC の期待値は各方式の標準チェック値（"123456789" に対する catalogue 値）。
// それ以外は手計算。

import (
	"os"
	"path/filepath"
	"strings"
	"testing"
)

func validPlugin(t *testing.T, text string) *plugin {
	t.Helper()
	p, probs := validatePlugin(mustParse(t, text), nil, "en")
	if len(probs) > 0 {
		t.Fatalf("プラグインが通りません: %v", probs)
	}
	return p
}

func ckPlugin(t *testing.T, block string) checksum {
	t.Helper()
	text := `{"name":"t","saveSize":8192,"entries":[{"label":"x","offset":0,"type":"u8"}],"checksum":[` + block + `]}`
	p, probs := validatePlugin(mustParse(t, text), nil, "en")
	if len(probs) > 0 {
		t.Fatalf("unexpected problems: %v", probs)
	}
	if len(p.checksums) != 1 {
		t.Fatalf("checksums = %d, want 1", len(p.checksums))
	}
	return p.checksums[0]
}

func TestCRCStandardVectors(t *testing.T) {
	data := []byte("123456789")
	cases := []struct {
		name  string
		block string
		want  int64
	}{
		// CRC-16/CCITT-FALSE: poly 0x1021, init 0xFFFF, no reflect, xorout 0 → 0x29B1
		{"ccitt-false", `{"offset":16,"type":"u16","algorithm":"crc16","from":0,"to":9}`, 0x29B1},
		// CRC-16/GENIBUS: xorout 0xFFFF → 0xD64E（FF7 のセーブで使われる形）
		{"genibus", `{"offset":16,"type":"u16","algorithm":"crc16","from":0,"to":9,"xorout":"0xFFFF"}`, 0xD64E},
		// CRC-16/XMODEM: init 0 → 0x31C3
		{"xmodem", `{"offset":16,"type":"u16","algorithm":"crc16","from":0,"to":9,"init":0}`, 0x31C3},
		// CRC-16/KERMIT: reflect, init 0 → 0x2189
		{"kermit", `{"offset":16,"type":"u16","algorithm":"crc16","from":0,"to":9,"init":0,"reflect":true}`, 0x2189},
		// CRC-16/MODBUS: poly 0x8005, reflect, init 0xFFFF → 0x4B37
		{"modbus", `{"offset":16,"type":"u16","algorithm":"crc16","from":0,"to":9,"poly":"0x8005","reflect":true}`, 0x4B37},
		// CRC-16/ARC: poly 0x8005, reflect, init 0 → 0xBB3D
		{"arc", `{"offset":16,"type":"u16","algorithm":"crc16","from":0,"to":9,"poly":"0x8005","init":0,"reflect":true}`, 0xBB3D},
		// CRC-16/X-25: reflect, init 0xFFFF, xorout 0xFFFF → 0x906E
		{"x25", `{"offset":16,"type":"u16","algorithm":"crc16","from":0,"to":9,"reflect":true,"xorout":"0xFFFF"}`, 0x906E},
		// CRC-32/ISO-HDLC → 0xCBF43926
		{"crc32", `{"offset":16,"type":"u32","algorithm":"crc32","from":0,"to":9}`, 0xCBF43926},
	}
	for _, tc := range cases {
		c := ckPlugin(t, tc.block)
		if got := computeChecksum(c, data); got != tc.want {
			t.Errorf("%s: computeChecksum = %#x, want %#x", tc.name, got, tc.want)
		}
	}
}

func TestXorAndUnits(t *testing.T) {
	// xor（バイト）: 1^2^3^4 = 4
	c := ckPlugin(t, `{"offset":8,"type":"u8","algorithm":"xor","from":0,"to":4}`)
	if got := computeChecksum(c, []byte{1, 2, 3, 4, 0, 0, 0, 0}); got != 4 {
		t.Errorf("xor bytes = %d, want 4", got)
	}
	// xor（u16 単位・LE）: 0x0201 ^ 0x0403 = 0x0602
	c = ckPlugin(t, `{"offset":8,"type":"u16","algorithm":"xor","unit":"u16","from":0,"to":4}`)
	if got := computeChecksum(c, []byte{1, 2, 3, 4, 0, 0, 0, 0}); got != 0x0602 {
		t.Errorf("xor u16 = %#x, want 0x602", got)
	}
	// sum（u16 単位・LE）: 0x0201 + 0x0403 = 0x0604
	c = ckPlugin(t, `{"offset":8,"type":"u16","algorithm":"sum","unit":"u16","from":0,"to":4}`)
	if got := computeChecksum(c, []byte{1, 2, 3, 4, 0, 0, 0, 0}); got != 0x0604 {
		t.Errorf("sum u16 = %#x, want 0x604", got)
	}
	// sum（u16 単位・BE）: 0x0102 + 0x0304 = 0x0406
	c = ckPlugin(t, `{"offset":8,"type":"u16","endian":"big","algorithm":"sum","unit":"u16","from":0,"to":4}`)
	if got := computeChecksum(c, []byte{1, 2, 3, 4, 0, 0, 0, 0}); got != 0x0406 {
		t.Errorf("sum u16 BE = %#x, want 0x406", got)
	}
	// sum（u32 格納・u32 単位）: 0x04030201 + 0x08070605 = 0x0C0A0806
	c = ckPlugin(t, `{"offset":16,"type":"u32","algorithm":"sum","unit":"u32","from":0,"to":8}`)
	if got := computeChecksum(c, []byte{1, 2, 3, 4, 5, 6, 7, 8}); got != 0x0C0A0806 {
		t.Errorf("sum u32 = %#x, want 0xc0a0806", got)
	}
}

func TestInvertAndRanges(t *testing.T) {
	// invert（第1世代ポケモンの形）: 合計 0x10+0x20+0x30+0x40 = 0xA0 → 反転 0x5F
	c := ckPlugin(t, `{"offset":4,"type":"u8","algorithm":"sum","from":0,"to":4,"invert":true}`)
	if got := computeChecksum(c, []byte{0x10, 0x20, 0x30, 0x40}); got != 0x5F {
		t.Errorf("invert sum = %#x, want 0x5f", got)
	}
	// MOTHER3 の形（u16 単位の合計を反転）: ワード 0x0002 + 0x334D = 0x334F → 反転 0xCCB0
	c = ckPlugin(t, `{"offset":8,"type":"u16","algorithm":"sum","unit":"u16","from":0,"to":4,"invert":true}`)
	if got := computeChecksum(c, []byte{0x02, 0x00, 0x4D, 0x33}); got != 0xCCB0 {
		t.Errorf("mother3 shape = %#x, want 0xccb0", got)
	}
	// ranges（金・銀 英語版の副チェックサムの形）: [0,2) と [4,6) の合計 = 1+2+5+6 = 14
	c = ckPlugin(t, `{"offset":8,"type":"u16","algorithm":"sum","ranges":[{"from":0,"to":2},{"from":4,"to":6}]}`)
	if got := computeChecksum(c, []byte{1, 2, 3, 4, 5, 6, 0, 0}); got != 14 {
		t.Errorf("ranges sum = %d, want 14", got)
	}
	// 減算型の書き方（add -1 + invert）: 合計 10 → ~(10-1) = -10 → u8 で 0xF6（データ合計 + 格納値 = 0）
	c = ckPlugin(t, `{"offset":4,"type":"u8","algorithm":"sum","from":0,"to":4,"add":-1,"invert":true}`)
	if got := computeChecksum(c, []byte{1, 2, 3, 4}); got != 0xF6 {
		t.Errorf("subtraction shape = %#x, want 0xf6", got)
	}
}

// 実セーブ検証（このマシンで実際にゲームに書かせたセーブがある場合だけ実行）。
// アプリ側 TestRealSaves.kt と同じプラグイン・同じ期待値。
func TestRealSaves(t *testing.T) {
	read := func(name string) []byte {
		b, err := os.ReadFile(filepath.Join("/home/hatch/workspace/.mgba-csum2/saves", name))
		if err != nil {
			t.Skip("実セーブが無いのでスキップ:", name)
		}
		return b
	}
	// 第1世代（日本語版・赤）: 格納 0x3594 = 0x2598..0x3593 の合計を反転
	red := read("gen1-jp-red.sav")
	rp := validPlugin(t, `{"name":"red-jp","saveSize":32768,"entries":[{"label":"n","offset":"0x2599","type":"u8"}],"checksum":[{"offset":"0x3594","type":"u8","algorithm":"sum","from":"0x2598","to":"0x3594","invert":true}]}`)
	if got := computeChecksum(rp.checksums[0], red); got != readStoredChecksum(rp.checksums[0], red) {
		t.Errorf("赤 実セーブ: computed=%#x stored=%#x", got, readStoredChecksum(rp.checksums[0], red))
	}
	edited := append([]byte(nil), red...)
	edited[0x2599] = 0x81
	if got := computeChecksum(rp.checksums[0], edited); got != 0xC7 {
		t.Errorf("赤 編集後の格納値はゲーム受理実績 0xC7 のはず: got=%#x", got)
	}
	// 第2世代（日本語版・金）: 主+副
	gold := read("gen2-jp-gold.sav")
	gp := validPlugin(t, `{"name":"gold-jp","saveSize":32768,"entries":[{"label":"x","offset":0,"type":"u8"}],"checksum":[{"offset":"0x2D0D","type":"u16","algorithm":"sum","from":"0x2009","to":"0x2C8C"},{"offset":"0x7F0D","type":"u16","algorithm":"sum","from":"0x7209","to":"0x7E8C"}]}`)
	for i, c := range gp.checksums {
		if got := computeChecksum(c, gold); got != readStoredChecksum(c, gold) {
			t.Errorf("金 実セーブ block%d: computed=%#x stored=%#x", i, got, readStoredChecksum(c, gold))
		}
	}
	// 第2世代（日本語版・クリスタル）: 主+副（64KiB）
	cry := read("gen2-jp-crystal.sav")
	cp := validPlugin(t, `{"name":"crystal-jp","saveSize":65536,"entries":[{"label":"x","offset":0,"type":"u8"}],"checksum":[{"offset":"0x2D0D","type":"u16","algorithm":"sum","from":"0x2009","to":"0x2AE3"},{"offset":"0x7F0D","type":"u16","algorithm":"sum","from":"0x7209","to":"0x7CE3"}]}`)
	for i, c := range cp.checksums {
		if got := computeChecksum(c, cry); got != readStoredChecksum(c, cry) {
			t.Errorf("クリスタル 実セーブ block%d: computed=%#x stored=%#x", i, got, readStoredChecksum(c, cry))
		}
	}
}

func TestNewKindsRejected(t *testing.T) {
	bad := []string{
		`{"offset":0,"type":"u8","algorithm":"crc16","from":2,"to":16}`,                               // crc16 を u8 格納
		`{"offset":0,"type":"u16","algorithm":"crc32","from":2,"to":16}`,                              // crc32 を u16 格納
		`{"offset":0,"type":"u8","algorithm":"xor","from":2,"to":16,"add":1}`,                         // xor に add
		`{"offset":0,"type":"u16","algorithm":"sum","from":2,"to":16,"poly":"0x1021"}`,                // sum に poly
		`{"offset":0,"type":"u16","algorithm":"crc32","from":2,"to":16,"type2":0}`,                    // （これは通る側なので含めない）
		`{"offset":0,"type":"u16","algorithm":"sum","from":2,"to":16,"ranges":[{"from":0,"to":4}]}`,   // from/to と ranges の両方
		`{"offset":0,"type":"u16","algorithm":"sum","ranges":[{"from":0,"to":8},{"from":4,"to":12}]}`, // 範囲の重なり
		`{"offset":0,"type":"u16","algorithm":"fold","from":2,"to":18,"unit":"u16"}`,                  // fold に unit
		`{"offset":0,"type":"u32","algorithm":"crc32","from":2,"to":16,"invert":true}`,                // crc32 に invert
		`{"offset":0,"type":"u16","algorithm":"sum","unit":"u24","from":2,"to":16}`,                   // 知らない unit
		`{"offset":0,"type":"u16","algorithm":"sum","unit":"u16","from":2,"to":15}`,                   // 範囲長が単位で割り切れない
		`{"offset":0,"type":"u16","algorithm":"crc16","from":2,"to":16,"reflect":"yes"}`,              // reflect が真偽でない
		`{"offset":0,"type":"u16","algorithm":"crc16","from":2,"to":16,"poly":"0x10000"}`,             // poly が u16 を超える
		`{"offset":0,"type":"u16","algorithm":"sum","ranges":[]}`,                                     // ranges が空
	}
	for _, b := range bad {
		if strings.Contains(b, "type2") {
			continue
		}
		text := `{"name":"t","saveSize":8192,"entries":[{"label":"x","offset":0,"type":"u8"}],"checksum":[` + b + `]}`
		if _, probs := validatePlugin(mustParse(t, text), nil, "en"); len(probs) == 0 {
			t.Errorf("expected a problem for %s", b)
		}
	}
}

func TestNewKindsRoundTrip(t *testing.T) {
	// 画面の状態 → ツリー → 検証 → 書き出し → 読み戻しで、新しい欄が保たれること。
	stateText := `{"name":"t","saveSize":"8192","entries":[{"kind":"number","label":"x","offset":"0","type":"u8","min":"","max":"","bit":"","options":""}],"checksums":[{"offset":"0x10","type":"u16","endian":"little","algorithm":"crc16","from":"","to":"","add":"","unit":"byte","ranges":"0x20-0x100, 0x200-0x300","invert":"","poly":"0x8005","init":"","xorout":"","reflect":"true"}]}`
	stateRoot := mustParse(t, stateText)
	tree := stateToTree(stateRoot)
	p, probs := validatePlugin(tree, nil, "en")
	if len(probs) > 0 {
		t.Fatalf("state tree problems: %v", probs)
	}
	out := pluginJSON(p)
	for _, want := range []string{`"algorithm": "crc16"`, `"ranges": [{ "from": "0x20", "to": "0x100" }, { "from": "0x200", "to": "0x300" }]`, `"poly": "0x8005"`, `"reflect": true`} {
		if !strings.Contains(out, want) {
			t.Errorf("pluginJSON missing %s in:\n%s", want, out)
		}
	}
	st := loadToState(mustParse(t, out))
	cks := st["checksums"].([]any)
	if len(cks) != 1 {
		t.Fatalf("checksums = %d", len(cks))
	}
	c0 := cks[0].(map[string]any)
	if c0["ranges"] != "0x20-0x100, 0x200-0x300" {
		t.Errorf("ranges round trip = %q", c0["ranges"])
	}
	if c0["poly"] != "0x8005" || c0["reflect"] != "true" || c0["algorithm"] != "crc16" {
		t.Errorf("crc fields round trip: %v", c0)
	}
}
