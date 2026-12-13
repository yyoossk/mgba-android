package main

// プラグインの検証・変換・書き出し。
// 検証規則はアプリ側 SaveEditCore.kt の load() + checkBounds() と同じにしてある。
// 違いは「最初の問題で止めず、問題を全部並べて返す」ことだけ。

import (
	"fmt"
	"regexp"
	"strings"
)

// numField は数の入力表現（10進の数か "0x…" の文字列）をそのまま保持する。
type numField struct {
	raw string // 書かれたまま（前後の空白は除く）
	val int64
}

type option struct {
	keyRaw string
	val    int64
	label  string
}

type entry struct {
	kind    string // "number" | "flag" | "choice"
	label   string
	offset  numField
	typ     string // number/choice のみ
	endian  string // number/choice のみ。"" = 書かれていない（little と同じ）
	min     *numField
	max     *numField
	bit     *numField // flag のみ
	options []option  // choice のみ
	width   int
}

// ckRange はチェックサムの対象範囲1つ（from から to の手前まで）。
type ckRange struct {
	from numField
	to   numField
}

type checksum struct {
	offset    numField
	typ       string // "u8" | "u16" | "u32"
	width     int
	endian    string // "" = 書かれていない（little と同じ）
	algorithm string // "sum" | "fold" | "xor" | "crc16" | "crc32"
	ranges    []ckRange
	useRanges bool     // "ranges" で書かれていたか（書き出しで形を保つため）
	from      numField // 最初の範囲の始まり（ranges[0].from と同じ）
	to        numField // 最初の範囲の終わり（ranges[0].to と同じ）
	unit      string   // "" = byte
	add       *numField
	invert    bool
	poly      *numField // crc16 のみ
	init      *numField // crc16 のみ
	xorout    *numField // crc16 のみ
	reflect   bool      // crc16 のみ
}

type plugin struct {
	name      string
	game      string // "" = 無し
	saveSize  *numField
	entries   []entry
	checksums []checksum
}

const (
	maxEntries   = 500
	maxChecksums = 128
	intMax       = int64(2147483647)
)

func widthOf(typ string) int {
	switch typ {
	case "u8":
		return 1
	case "u16":
		return 2
	case "u32":
		return 4
	}
	return 0
}

func typeMax(width int) int64 {
	switch width {
	case 1:
		return 0xFF
	case 2:
		return 0xFFFF
	}
	return 0xFFFFFFFF
}

func strOf(v *jVal) (string, bool) {
	if v != nil && v.kind == jStr {
		return v.str, true
	}
	return "", false
}

// rawOf は JSON の値を「数の入力表現」に直す（数なら生文字列、文字列なら中身）。
func rawOf(v *jVal) (string, bool) {
	if v == nil {
		return "", false
	}
	switch v.kind {
	case jNum:
		return v.raw, true
	case jStr:
		return strings.TrimSpace(v.str), true
	}
	return "", false
}

func numFieldOf(v *jVal) (numField, bool) {
	n, ok := longOf(v)
	if !ok {
		return numField{}, false
	}
	raw, _ := rawOf(v)
	return numField{raw: raw, val: n}, true
}

// validatePlugin は JSON ツリーを検証し、プラグインと問題の一覧を返す。
// actualSaveSize は実際の .sav の大きさ（無ければ nil）。
// 問題が1つでもあれば plugin は nil。
func validatePlugin(root *jVal, actualSaveSize *int64, lang string) (*plugin, []string) {
	var problems []string
	if root == nil || root.kind != jObj {
		return nil, []string{tr(lang, "p.root")}
	}
	p := &plugin{}

	name, _ := strOf(root.get("name"))
	p.name = strings.TrimSpace(name)
	if p.name == "" {
		problems = append(problems, tr(lang, "p.nameMissing"))
	}
	if g, ok := strOf(root.get("game")); ok {
		p.game = strings.TrimSpace(g)
	}
	if root.has("saveSize") {
		if nf, ok := numFieldOf(root.get("saveSize")); ok {
			if nf.val <= 0 {
				problems = append(problems, tr(lang, "p.sizePositive"))
			} else {
				p.saveSize = &nf
			}
		} else {
			problems = append(problems, tr(lang, "p.sizeNotNumber"))
		}
	}
	if p.game == "" && !root.has("saveSize") {
		problems = append(problems, tr(lang, "p.gameOrSize"))
	}

	// チェックサム（アプリと同じく項目より先に読む）
	if node := root.get("checksum"); node != nil {
		if node.kind != jArr {
			problems = append(problems, tr(lang, "p.checksumNotArray"))
		} else if len(node.list) == 0 {
			problems = append(problems, tr(lang, "p.checksumEmpty"))
		} else if len(node.list) > maxChecksums {
			problems = append(problems, tr(lang, "p.checksumsTooMany", maxChecksums))
		} else {
			for i, item := range node.list {
				c, prob := parseChecksum(item, lang)
				if prob != "" {
					problems = append(problems, tr(lang, "p.checksumNth", i+1, prob))
				} else {
					p.checksums = append(p.checksums, c)
				}
			}
			for i := range p.checksums {
				for j := i + 1; j < len(p.checksums); j++ {
					a, b := p.checksums[i], p.checksums[j]
					if a.offset.val < b.offset.val+int64(b.width) && b.offset.val < a.offset.val+int64(a.width) {
						problems = append(problems, tr(lang, "p.checksumOverlap", i+1, j+1))
					}
				}
			}
		}
	}

	// 項目
	if node := root.get("entries"); node != nil {
		if node.kind != jArr {
			problems = append(problems, tr(lang, "p.entriesNotArray"))
		} else if len(node.list) > maxEntries {
			problems = append(problems, tr(lang, "p.entriesTooMany", maxEntries))
		} else {
			for i, item := range node.list {
				e, prob := parseEntry(item, lang)
				if prob != "" {
					where := tr(lang, "p.entryNth", i+1)
					if lbl, ok := labelOf(item); ok && lbl != "" {
						where = tr(lang, "p.entryNamed", lbl)
					}
					problems = append(problems, tr(lang, "p.entryProb", where, prob))
				} else {
					p.entries = append(p.entries, e)
				}
			}
		}
	}

	// 項目は必須。チェックサムは項目のあるプラグインへの付け足しで、それだけのプラグインは不可（アプリと同じ）
	rawEntries := 0
	if en := root.get("entries"); en != nil && en.kind == jArr {
		rawEntries = len(en.list)
	}
	if rawEntries == 0 {
		problems = append(problems, tr(lang, "p.entriesRequired"))
	}

	// 範囲の確認（物差しは saveSize、無ければ実際のセーブの大きさ）
	var limit *int64
	if p.saveSize != nil {
		limit = &p.saveSize.val
	} else if actualSaveSize != nil {
		limit = actualSaveSize
	}
	if limit != nil {
		for _, e := range p.entries {
			if e.offset.val+int64(e.width) > *limit {
				problems = append(problems, tr(lang, "p.entryOutOfSave", e.label, *limit))
			}
		}
		for i, c := range p.checksums {
			if c.offset.val+int64(c.width) > *limit {
				problems = append(problems, tr(lang, "p.ckStorageOut", i+1, *limit))
			}
			for _, r := range c.ranges {
				if r.to.val > *limit {
					problems = append(problems, tr(lang, "p.ckRangeOut", i+1, *limit))
				}
			}
		}
	}

	if len(problems) > 0 {
		return nil, problems
	}
	return p, nil
}

func labelOf(v *jVal) (string, bool) {
	if v == nil || v.kind != jObj {
		return "", false
	}
	s, ok := strOf(v.get("label"))
	return strings.TrimSpace(s), ok
}

func parseEntry(v *jVal, lang string) (entry, string) {
	var e entry
	if v == nil || v.kind != jObj {
		return e, tr(lang, "pe.notObject")
	}
	lbl, _ := strOf(v.get("label"))
	e.label = strings.TrimSpace(lbl)
	if e.label == "" {
		return e, tr(lang, "pe.labelMissing")
	}
	off, ok := numFieldOf(v.get("offset"))
	if !ok {
		return e, tr(lang, "pe.offsetNotNumber")
	}
	if off.val < 0 || off.val > intMax {
		return e, tr(lang, "pe.offsetRange")
	}
	e.offset = off
	hasBit := v.has("bit")
	hasOptions := v.has("options")
	if hasBit && hasOptions {
		return e, tr(lang, "pe.bitAndOptions")
	}
	if hasBit {
		bit, ok := numFieldOf(v.get("bit"))
		if !ok {
			return e, tr(lang, "pe.bitNotNumber")
		}
		if bit.val < 0 || bit.val > 7 {
			return e, tr(lang, "pe.bitRange")
		}
		e.kind = "flag"
		e.bit = &bit
		e.width = 1
		return e, ""
	}
	typ, _ := strOf(v.get("type"))
	e.typ = typ
	if hasOptions {
		w := widthOf(typ)
		if w == 0 || w > 2 {
			return e, tr(lang, "pe.choiceType")
		}
		e.width = w
		end, prob := parseEntryEndian(v, w, lang)
		if prob != "" {
			return e, prob
		}
		e.endian = end
		opts := v.get("options")
		if opts == nil || opts.kind != jObj {
			return e, tr(lang, "pe.optionsNotObject")
		}
		if len(opts.pairs) == 0 {
			return e, tr(lang, "pe.optionsEmpty")
		}
		for _, pr := range opts.pairs {
			val, ok := parseNumText(pr.key)
			if !ok {
				return e, tr(lang, "pe.optionKeyNotNumber", pr.key)
			}
			if val < 0 || val > typeMax(w) {
				return e, tr(lang, "pe.optionKeyRange", pr.key)
			}
			disp, ok := strOf(pr.val)
			if !ok {
				return e, tr(lang, "pe.optionLabelNotString")
			}
			if disp == "" {
				return e, tr(lang, "pe.optionLabelEmpty")
			}
			opt := option{keyRaw: strings.TrimSpace(pr.key), val: val, label: disp}
			dup := -1
			for i, o := range e.options {
				if o.val == val {
					dup = i
					break
				}
			}
			if dup >= 0 {
				e.options[dup] = opt
			} else {
				e.options = append(e.options, opt)
			}
		}
		e.kind = "choice"
		return e, ""
	}
	w := widthOf(typ)
	if w == 0 {
		return e, tr(lang, "pe.typeInvalid")
	}
	e.width = w
	end, prob := parseEntryEndian(v, w, lang)
	if prob != "" {
		return e, prob
	}
	e.endian = end
	e.kind = "number"
	if v.has("min") {
		mn, ok := numFieldOf(v.get("min"))
		if !ok {
			return e, tr(lang, "pe.minNotNumber")
		}
		e.min = &mn
	}
	if v.has("max") {
		mx, ok := numFieldOf(v.get("max"))
		if !ok {
			return e, tr(lang, "pe.maxNotNumber")
		}
		e.max = &mx
	}
	minVal, maxVal := int64(0), typeMax(w)
	if e.min != nil {
		minVal = e.min.val
	}
	if e.max != nil {
		maxVal = e.max.val
	}
	if minVal < 0 || maxVal < 0 || minVal > typeMax(w) || maxVal > typeMax(w) {
		return e, tr(lang, "pe.minMaxRange")
	}
	if minVal > maxVal {
		return e, tr(lang, "pe.minGtMax")
	}
	return e, ""
}

// parseEntryEndian は項目の "endian" を検証する（チェックサム側と同じ決まり：
// 書かなければ little、"little"/"big" 以外は不可、u8 には書けない）。
func parseEntryEndian(v *jVal, width int, lang string) (string, string) {
	ev, isStr := strOf(v.get("endian"))
	if !isStr {
		return "", ""
	}
	if ev != "little" && ev != "big" {
		return "", tr(lang, "pe.endianInvalid")
	}
	if width == 1 {
		return "", tr(lang, "pe.endianU8")
	}
	return ev, ""
}

func parseChecksum(v *jVal, lang string) (checksum, string) {
	var c checksum
	if v == nil || v.kind != jObj {
		return c, tr(lang, "pc.notObject")
	}
	off, ok := numFieldOf(v.get("offset"))
	if !ok {
		return c, tr(lang, "pc.offsetNotNumber")
	}
	if off.val < 0 || off.val > intMax {
		return c, tr(lang, "pc.offsetRange")
	}
	c.offset = off
	typ, isStr := strOf(v.get("type"))
	if !isStr {
		return c, tr(lang, "pc.typeMissing")
	}
	c.width = widthOf(typ)
	if c.width == 0 {
		return c, tr(lang, "pc.typeInvalid")
	}
	c.typ = typ
	if ev, isStr := strOf(v.get("endian")); isStr {
		if ev != "little" && ev != "big" {
			return c, tr(lang, "pc.endianInvalid")
		}
		if c.width == 1 {
			return c, tr(lang, "pc.endianU8")
		}
		c.endian = ev
	}
	algo, isStr := strOf(v.get("algorithm"))
	if !isStr {
		return c, tr(lang, "pc.algoMissing")
	}
	switch algo {
	case "sum", "fold", "xor", "crc16", "crc32":
		c.algorithm = algo
	default:
		return c, tr(lang, "pc.algoInvalid")
	}
	if algo == "fold" && c.width != 2 {
		return c, tr(lang, "pc.foldU16")
	}
	if algo == "crc16" && c.width != 2 {
		return c, tr(lang, "pc.crc16Type")
	}
	if algo == "crc32" && c.width != 4 {
		return c, tr(lang, "pc.crc32Type")
	}
	// 単位（sum / xor のみ）
	if un, isStr := strOf(v.get("unit")); isStr {
		if un != "byte" && un != "u16" && un != "u32" {
			return c, tr(lang, "pc.unitInvalid")
		}
		if un != "byte" {
			c.unit = un
		}
	}
	if c.unit != "" && algo != "sum" && algo != "xor" {
		return c, tr(lang, "pc.unitAlgo")
	}
	// 対象範囲（from/to か ranges のどちらか）
	hasFromTo := v.has("from") || v.has("to")
	hasRanges := v.has("ranges")
	if hasFromTo && hasRanges {
		return c, tr(lang, "pc.rangesBoth")
	}
	unitSize := int64(1)
	if c.unit != "" {
		unitSize = int64(widthOf(c.unit))
	}
	checkRange := func(from, to numField) string {
		if from.val < 0 || to.val < 0 || from.val > intMax || to.val > intMax {
			return tr(lang, "pc.rangeOut")
		}
		if from.val >= to.val {
			return tr(lang, "pc.rangeEmpty")
		}
		if algo == "fold" && (to.val-from.val)%4 != 0 {
			return tr(lang, "pc.foldMultiple")
		}
		if unitSize > 1 && (to.val-from.val)%unitSize != 0 {
			return tr(lang, "pc.unitMultiple")
		}
		return ""
	}
	if hasRanges {
		node := v.get("ranges")
		if node == nil || node.kind != jArr {
			return c, tr(lang, "pc.rangesNotArray")
		}
		if len(node.list) == 0 {
			return c, tr(lang, "pc.rangesEmpty")
		}
		if len(node.list) > 16 {
			return c, tr(lang, "pc.rangesTooMany", 16)
		}
		c.useRanges = true
		for _, item := range node.list {
			if item == nil || item.kind != jObj {
				return c, tr(lang, "pc.rangeNotObject")
			}
			rf, ok := numFieldOf(item.get("from"))
			if !ok {
				return c, tr(lang, "pc.rangeFromNotNumber")
			}
			rt, ok := numFieldOf(item.get("to"))
			if !ok {
				return c, tr(lang, "pc.rangeToNotNumber")
			}
			if prob := checkRange(rf, rt); prob != "" {
				return c, prob
			}
			c.ranges = append(c.ranges, ckRange{from: rf, to: rt})
		}
		// 範囲どうしの重なりは二重に数えるので不可（並び替えて隣同士を比べる）
		sorted := make([]ckRange, len(c.ranges))
		copy(sorted, c.ranges)
		for i := 1; i < len(sorted); i++ {
			for j := i; j > 0 && sorted[j].from.val < sorted[j-1].from.val; j-- {
				sorted[j], sorted[j-1] = sorted[j-1], sorted[j]
			}
		}
		for i := 1; i < len(sorted); i++ {
			if sorted[i].from.val < sorted[i-1].to.val {
				return c, tr(lang, "pc.rangesOverlap")
			}
		}
	} else {
		from, ok := numFieldOf(v.get("from"))
		if !ok {
			return c, tr(lang, "pc.fromNotNumber")
		}
		to, ok := numFieldOf(v.get("to"))
		if !ok {
			return c, tr(lang, "pc.toNotNumber")
		}
		if prob := checkRange(from, to); prob != "" {
			return c, prob
		}
		c.ranges = []ckRange{{from: from, to: to}}
	}
	c.from, c.to = c.ranges[0].from, c.ranges[0].to
	// 定数（sum / fold のみ）
	if v.has("add") {
		if algo != "sum" && algo != "fold" {
			return c, tr(lang, "pc.addAlgo")
		}
		add, ok := numFieldOf(v.get("add"))
		if !ok {
			return c, tr(lang, "pc.addNotNumber")
		}
		c.add = &add
	}
	// ビット反転（sum / xor / fold のみ）
	if v.has("invert") {
		if algo != "sum" && algo != "xor" && algo != "fold" {
			return c, tr(lang, "pc.invertAlgo")
		}
		node := v.get("invert")
		if node == nil || node.kind != jBool {
			return c, tr(lang, "pc.invertInvalid")
		}
		c.invert = node.b
	}
	// CRC-16 のパラメータ（crc16 のみ）
	hasCrcParams := v.has("poly") || v.has("init") || v.has("xorout") || v.has("reflect")
	if hasCrcParams && algo != "crc16" {
		return c, tr(lang, "pc.crcParamsAlgo")
	}
	for _, key := range []string{"poly", "init", "xorout"} {
		if !v.has(key) {
			continue
		}
		nf, ok := numFieldOf(v.get(key))
		if !ok {
			return c, tr(lang, "pc.crcParamNotNumber")
		}
		if nf.val < 0 || nf.val > 0xFFFF {
			return c, tr(lang, "pc.crcParamRange")
		}
		switch key {
		case "poly":
			c.poly = &nf
		case "init":
			c.init = &nf
		case "xorout":
			c.xorout = &nf
		}
	}
	if v.has("reflect") {
		node := v.get("reflect")
		if node == nil || node.kind != jBool {
			return c, tr(lang, "pc.reflectInvalid")
		}
		c.reflect = node.b
	}
	// 格納場所が自分の対象範囲（どれか1つでも）に入っていたら不可
	for _, r := range c.ranges {
		if c.offset.val < r.to.val && r.from.val < c.offset.val+int64(c.width) {
			return c, tr(lang, "pc.storageInRange")
		}
	}
	return c, ""
}

// ---------- チェックサムの計算（アプリの computeChecksum / readStoredChecksum と同じ） ----------

func (c checksum) unitSize() int64 {
	if c.unit == "" {
		return 1
	}
	return int64(widthOf(c.unit))
}

func (c checksum) addVal() int64 {
	if c.add != nil {
		return c.add.val
	}
	return 0
}

// readUnit は [unit] バイトを符号なしで読む（並びは endian に従う）。
func readUnit(data []byte, at int64, unit int64, bigEndian bool) int64 {
	var v int64
	if bigEndian {
		for k := int64(0); k < unit; k++ {
			v = (v << 8) | int64(data[at+k]&0xFF)
		}
	} else {
		for k := unit - 1; k >= 0; k-- {
			v = (v << 8) | int64(data[at+k]&0xFF)
		}
	}
	return v
}

func computeChecksum(c checksum, data []byte) int64 {
	mask := typeMax(c.width)
	var raw int64
	switch c.algorithm {
	case "fold":
		s := c.addVal()
		for _, r := range c.ranges {
			for i := r.from.val; i < r.to.val; i += 4 {
				var w int64
				for k := 0; k < 4; k++ {
					w |= int64(data[i+int64(k)]&0xFF) << (8 * k)
				}
				s += w
			}
		}
		raw = (s + int64(uint64(s)>>16)) & 0xFFFF
	case "xor":
		var s int64
		unit := c.unitSize()
		for _, r := range c.ranges {
			for i := r.from.val; i < r.to.val; i += unit {
				s ^= readUnit(data, i, unit, c.endian == "big")
			}
		}
		raw = s & mask
	case "crc16":
		raw = crc16Of(c, data)
	case "crc32":
		raw = crc32Of(c, data)
	default: // sum
		s := c.addVal()
		unit := c.unitSize()
		for _, r := range c.ranges {
			for i := r.from.val; i < r.to.val; i += unit {
				s += readUnit(data, i, unit, c.endian == "big")
			}
		}
		raw = s & mask
	}
	if c.invert {
		raw ^= mask
	}
	return raw
}

// crc16Of は CRC-16（パラメータはブロックの指定どおり。既定は多項式 0x1021・初期値 0xFFFF）。
func crc16Of(c checksum, data []byte) int64 {
	poly, init, xorout := int64(0x1021), int64(0xFFFF), int64(0)
	if c.poly != nil {
		poly = c.poly.val
	}
	if c.init != nil {
		init = c.init.val
	}
	if c.xorout != nil {
		xorout = c.xorout.val
	}
	crc := init
	if c.reflect {
		polyR := reflectBits(poly, 16)
		for _, r := range c.ranges {
			for i := r.from.val; i < r.to.val; i++ {
				crc ^= int64(data[i] & 0xFF)
				for b := 0; b < 8; b++ {
					if crc&1 != 0 {
						crc = (crc >> 1) ^ polyR
					} else {
						crc >>= 1
					}
				}
			}
		}
	} else {
		for _, r := range c.ranges {
			for i := r.from.val; i < r.to.val; i++ {
				crc ^= int64(data[i]&0xFF) << 8
				for b := 0; b < 8; b++ {
					if crc&0x8000 != 0 {
						crc = ((crc << 1) ^ poly) & 0xFFFF
					} else {
						crc = (crc << 1) & 0xFFFF
					}
				}
			}
		}
	}
	return (crc ^ xorout) & 0xFFFF
}

// crc32Of は標準の CRC-32（IEEE。反射形で処理する）。
func crc32Of(c checksum, data []byte) int64 {
	crc := int64(0xFFFFFFFF)
	for _, r := range c.ranges {
		for i := r.from.val; i < r.to.val; i++ {
			crc ^= int64(data[i] & 0xFF)
			for b := 0; b < 8; b++ {
				if crc&1 != 0 {
					crc = (crc >> 1) ^ 0xEDB88320
				} else {
					crc >>= 1
				}
			}
		}
	}
	return (crc ^ 0xFFFFFFFF) & 0xFFFFFFFF
}

func reflectBits(v int64, bits int) int64 {
	var r int64
	for i := 0; i < bits; i++ {
		if v&(1<<i) != 0 {
			r |= 1 << (bits - 1 - i)
		}
	}
	return r
}

func readStoredChecksum(c checksum, data []byte) int64 {
	var v int64
	if c.endian == "big" {
		for i := 0; i < c.width; i++ {
			v = (v << 8) | int64(data[c.offset.val+int64(i)]&0xFF)
		}
	} else {
		for i := c.width - 1; i >= 0; i-- {
			v = (v << 8) | int64(data[c.offset.val+int64(i)]&0xFF)
		}
	}
	return v
}

// ---------- 書き出し（キーの並びは形式ドキュメントの例と同じ） ----------

var decimalRaw = regexp.MustCompile(`^-?[0-9]+$`)

// emitNum は入力表現を JSON として書き出す。10進の整数なら数として、
// それ以外（"0x…" など）は文字列として出す。
func emitNum(raw string) string {
	raw = strings.TrimSpace(raw)
	if decimalRaw.MatchString(raw) {
		return raw
	}
	return jsonString(raw)
}

func pluginJSON(p *plugin) string {
	var sb strings.Builder
	sb.WriteString("{\n")
	var parts []string
	parts = append(parts, fmt.Sprintf("  \"name\": %s", jsonString(p.name)))
	if p.game != "" {
		parts = append(parts, fmt.Sprintf("  \"game\": %s", jsonString(p.game)))
	}
	if p.saveSize != nil {
		parts = append(parts, fmt.Sprintf("  \"saveSize\": %s", emitNum(p.saveSize.raw)))
	}
	if len(p.entries) > 0 {
		var eb strings.Builder
		eb.WriteString("  \"entries\": [\n")
		lines := make([]string, 0, len(p.entries))
		for _, e := range p.entries {
			lines = append(lines, "    "+entryJSON(e))
		}
		eb.WriteString(strings.Join(lines, ",\n"))
		eb.WriteString("\n  ]")
		parts = append(parts, eb.String())
	}
	if len(p.checksums) > 0 {
		var cb strings.Builder
		cb.WriteString("  \"checksum\": [\n")
		lines := make([]string, 0, len(p.checksums))
		for _, c := range p.checksums {
			lines = append(lines, "    "+checksumJSON(c))
		}
		cb.WriteString(strings.Join(lines, ",\n"))
		cb.WriteString("\n  ]")
		parts = append(parts, cb.String())
	}
	sb.WriteString(strings.Join(parts, ",\n"))
	sb.WriteString("\n}\n")
	return sb.String()
}

func entryJSON(e entry) string {
	var kv []string
	kv = append(kv, fmt.Sprintf("\"label\": %s", jsonString(e.label)))
	kv = append(kv, fmt.Sprintf("\"offset\": %s", emitNum(e.offset.raw)))
	switch e.kind {
	case "flag":
		kv = append(kv, fmt.Sprintf("\"bit\": %s", emitNum(e.bit.raw)))
	case "choice":
		kv = append(kv, fmt.Sprintf("\"type\": %s", jsonString(e.typ)))
		if e.endian == "big" {
			kv = append(kv, "\"endian\": \"big\"")
		}
		var opts []string
		for _, o := range e.options {
			opts = append(opts, fmt.Sprintf("%s: %s", jsonString(o.keyRaw), jsonString(o.label)))
		}
		kv = append(kv, fmt.Sprintf("\"options\": { %s }", strings.Join(opts, ", ")))
	default: // number
		kv = append(kv, fmt.Sprintf("\"type\": %s", jsonString(e.typ)))
		if e.endian == "big" {
			kv = append(kv, "\"endian\": \"big\"")
		}
		if e.min != nil {
			kv = append(kv, fmt.Sprintf("\"min\": %s", emitNum(e.min.raw)))
		}
		if e.max != nil {
			kv = append(kv, fmt.Sprintf("\"max\": %s", emitNum(e.max.raw)))
		}
	}
	return "{ " + strings.Join(kv, ", ") + " }"
}

func checksumJSON(c checksum) string {
	var kv []string
	kv = append(kv, fmt.Sprintf("\"offset\": %s", emitNum(c.offset.raw)))
	kv = append(kv, fmt.Sprintf("\"type\": %s", jsonString(c.typ)))
	if c.endian == "big" {
		kv = append(kv, "\"endian\": \"big\"")
	}
	kv = append(kv, fmt.Sprintf("\"algorithm\": %s", jsonString(c.algorithm)))
	if c.unit != "" {
		kv = append(kv, fmt.Sprintf("\"unit\": %s", jsonString(c.unit)))
	}
	if c.useRanges {
		parts := make([]string, 0, len(c.ranges))
		for _, r := range c.ranges {
			parts = append(parts, fmt.Sprintf("{ \"from\": %s, \"to\": %s }", emitNum(r.from.raw), emitNum(r.to.raw)))
		}
		kv = append(kv, fmt.Sprintf("\"ranges\": [%s]", strings.Join(parts, ", ")))
	} else {
		kv = append(kv, fmt.Sprintf("\"from\": %s", emitNum(c.from.raw)))
		kv = append(kv, fmt.Sprintf("\"to\": %s", emitNum(c.to.raw)))
	}
	if c.add != nil {
		kv = append(kv, fmt.Sprintf("\"add\": %s", emitNum(c.add.raw)))
	}
	if c.invert {
		kv = append(kv, "\"invert\": true")
	}
	if c.poly != nil {
		kv = append(kv, fmt.Sprintf("\"poly\": %s", emitNum(c.poly.raw)))
	}
	if c.init != nil {
		kv = append(kv, fmt.Sprintf("\"init\": %s", emitNum(c.init.raw)))
	}
	if c.xorout != nil {
		kv = append(kv, fmt.Sprintf("\"xorout\": %s", emitNum(c.xorout.raw)))
	}
	if c.reflect {
		kv = append(kv, "\"reflect\": true")
	}
	return "{ " + strings.Join(kv, ", ") + " }"
}
