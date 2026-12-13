package main

// 画面の状態（フォーム）とプラグイン JSON の変換。
// 画面からは全ての数が文字列（"8192" か "0x2000"）で届く。
// 変換で作った JSON をそのまま検証に通すので、「チェック」の結果は
// 実際に保存されるファイルに対する判定と一致する。

import (
	"strings"
)

// numNode は入力表現を JSON のノードにする。10進の整数なら数、それ以外は文字列。
func numNode(raw string) *jVal {
	raw = strings.TrimSpace(raw)
	if decimalRaw.MatchString(raw) {
		return &jVal{kind: jNum, raw: raw}
	}
	return &jVal{kind: jStr, str: raw}
}

func strNode(s string) *jVal { return &jVal{kind: jStr, str: s} }

func objNode(pairs ...jPair) *jVal { return &jVal{kind: jObj, pairs: pairs} }

func stateStr(state *jVal, key string) string {
	s, _ := strOf(state.get(key))
	return s
}

// stateToTree は画面の状態をプラグイン JSON のツリーに変換する。
func stateToTree(state *jVal) *jVal {
	var pairs []jPair
	pairs = append(pairs, jPair{"name", strNode(stateStr(state, "name"))})
	if g := strings.TrimSpace(stateStr(state, "game")); g != "" {
		pairs = append(pairs, jPair{"game", strNode(g)})
	}
	if ss := strings.TrimSpace(stateStr(state, "saveSize")); ss != "" {
		pairs = append(pairs, jPair{"saveSize", numNode(ss)})
	}
	if arr := state.get("entries"); arr != nil && arr.kind == jArr && len(arr.list) > 0 {
		entries := &jVal{kind: jArr}
		for _, item := range arr.list {
			entries.list = append(entries.list, stateEntryToTree(item))
		}
		pairs = append(pairs, jPair{"entries", entries})
	}
	if arr := state.get("checksums"); arr != nil && arr.kind == jArr && len(arr.list) > 0 {
		cs := &jVal{kind: jArr}
		for _, item := range arr.list {
			cs.list = append(cs.list, stateChecksumToTree(item))
		}
		pairs = append(pairs, jPair{"checksum", cs})
	}
	return objNode(pairs...)
}

func stateEntryToTree(item *jVal) *jVal {
	kind := stateStr(item, "kind")
	var pairs []jPair
	pairs = append(pairs, jPair{"label", strNode(stateStr(item, "label"))})
	pairs = append(pairs, jPair{"offset", numNode(stateStr(item, "offset"))})
	switch kind {
	case "flag":
		pairs = append(pairs, jPair{"bit", numNode(stateStr(item, "bit"))})
	case "choice":
		typ := stateStr(item, "type")
		if typ == "" {
			typ = "u8"
		}
		pairs = append(pairs, jPair{"type", strNode(typ)})
		if stateStr(item, "endian") == "big" {
			pairs = append(pairs, jPair{"endian", strNode("big")})
		}
		opts := &jVal{kind: jObj}
		for _, line := range strings.Split(stateStr(item, "options"), "\n") {
			line = strings.TrimSuffix(line, "\r")
			if strings.TrimSpace(line) == "" {
				continue
			}
			key, label := line, ""
			if idx := strings.Index(line, "="); idx >= 0 {
				key, label = strings.TrimSpace(line[:idx]), line[idx+1:]
			}
			opts.pairs = append(opts.pairs, jPair{key, strNode(label)})
		}
		pairs = append(pairs, jPair{"options", opts})
	default: // number
		typ := stateStr(item, "type")
		if typ == "" {
			typ = "u8"
		}
		pairs = append(pairs, jPair{"type", strNode(typ)})
		if stateStr(item, "endian") == "big" {
			pairs = append(pairs, jPair{"endian", strNode("big")})
		}
		if mn := strings.TrimSpace(stateStr(item, "min")); mn != "" {
			pairs = append(pairs, jPair{"min", numNode(mn)})
		}
		if mx := strings.TrimSpace(stateStr(item, "max")); mx != "" {
			pairs = append(pairs, jPair{"max", numNode(mx)})
		}
	}
	return objNode(pairs...)
}

func boolOrStrNode(s string) *jVal {
	switch s {
	case "true":
		return &jVal{kind: jBool, b: true}
	case "false":
		return &jVal{kind: jBool, b: false}
	}
	return strNode(s)
}

// rangesNode は "0x0-0x100, 0x200-0x300" のような範囲の並びの文字列を JSON の配列にする。
// 形が崩れた断片は、そのまま検証で落とされる形で出す。
func rangesNode(text string) *jVal {
	arr := &jVal{kind: jArr}
	for _, part := range strings.Split(text, ",") {
		part = strings.TrimSpace(part)
		if part == "" {
			continue
		}
		idx := strings.Index(part, "-")
		if idx < 0 {
			arr.list = append(arr.list, objNode(jPair{"from", numNode(part)}))
			continue
		}
		arr.list = append(arr.list, objNode(
			jPair{"from", numNode(strings.TrimSpace(part[:idx]))},
			jPair{"to", numNode(strings.TrimSpace(part[idx+1:]))},
		))
	}
	return arr
}

func stateChecksumToTree(item *jVal) *jVal {
	var pairs []jPair
	pairs = append(pairs, jPair{"offset", numNode(stateStr(item, "offset"))})
	typ := stateStr(item, "type")
	if typ == "" {
		typ = "u16"
	}
	pairs = append(pairs, jPair{"type", strNode(typ)})
	if stateStr(item, "endian") == "big" {
		pairs = append(pairs, jPair{"endian", strNode("big")})
	}
	algo := stateStr(item, "algorithm")
	if algo == "" {
		algo = "sum"
	}
	pairs = append(pairs, jPair{"algorithm", strNode(algo)})
	if unit := stateStr(item, "unit"); unit != "" && unit != "byte" {
		pairs = append(pairs, jPair{"unit", strNode(unit)})
	}
	if ranges := strings.TrimSpace(stateStr(item, "ranges")); ranges != "" {
		pairs = append(pairs, jPair{"ranges", rangesNode(ranges)})
	} else {
		pairs = append(pairs, jPair{"from", numNode(stateStr(item, "from"))})
		pairs = append(pairs, jPair{"to", numNode(stateStr(item, "to"))})
	}
	if add := strings.TrimSpace(stateStr(item, "add")); add != "" {
		pairs = append(pairs, jPair{"add", numNode(add)})
	}
	if inv := strings.TrimSpace(stateStr(item, "invert")); inv != "" {
		pairs = append(pairs, jPair{"invert", boolOrStrNode(inv)})
	}
	for _, key := range []string{"poly", "init", "xorout"} {
		if s := strings.TrimSpace(stateStr(item, key)); s != "" {
			pairs = append(pairs, jPair{key, numNode(s)})
		}
	}
	if ref := strings.TrimSpace(stateStr(item, "reflect")); ref != "" {
		pairs = append(pairs, jPair{"reflect", boolOrStrNode(ref)})
	}
	return objNode(pairs...)
}

// loadToState は読み込んだプラグイン JSON を画面の状態（map）に変換する。
// 形が崩れている部分は空にし、問題は validatePlugin の結果で別に知らせる。
func loadToState(root *jVal) map[string]any {
	state := map[string]any{
		"name":      "",
		"game":      "",
		"saveSize":  "",
		"entries":   []any{},
		"checksums": []any{},
	}
	if root == nil || root.kind != jObj {
		return state
	}
	if s, ok := strOf(root.get("name")); ok {
		state["name"] = s
	}
	if s, ok := strOf(root.get("game")); ok {
		state["game"] = s
	}
	if raw, ok := rawOf(root.get("saveSize")); ok {
		state["saveSize"] = raw
	}
	var entries []any
	if arr := root.get("entries"); arr != nil && arr.kind == jArr {
		for _, item := range arr.list {
			entries = append(entries, loadEntryToState(item))
		}
	}
	if entries != nil {
		state["entries"] = entries
	}
	var checksums []any
	if arr := root.get("checksum"); arr != nil && arr.kind == jArr {
		for _, item := range arr.list {
			checksums = append(checksums, loadChecksumToState(item))
		}
	}
	if checksums != nil {
		state["checksums"] = checksums
	}
	return state
}

func loadEntryToState(item *jVal) map[string]any {
	e := map[string]any{
		"kind": "number", "label": "", "offset": "", "type": "u8",
		"endian": "little", "min": "", "max": "", "bit": "", "options": "",
	}
	if item == nil || item.kind != jObj {
		return e
	}
	if s, ok := strOf(item.get("label")); ok {
		e["label"] = s
	}
	if raw, ok := rawOf(item.get("offset")); ok {
		e["offset"] = raw
	}
	if s, ok := strOf(item.get("type")); ok {
		e["type"] = s
	}
	if s, ok := strOf(item.get("endian")); ok && s == "big" {
		e["endian"] = "big"
	}
	switch {
	case item.has("bit"):
		e["kind"] = "flag"
		if raw, ok := rawOf(item.get("bit")); ok {
			e["bit"] = raw
		}
	case item.has("options"):
		e["kind"] = "choice"
		var lines []string
		if opts := item.get("options"); opts != nil && opts.kind == jObj {
			for _, pr := range opts.pairs {
				label, _ := strOf(pr.val)
				lines = append(lines, pr.key+"="+label)
			}
		}
		e["options"] = strings.Join(lines, "\n")
	default:
		if raw, ok := rawOf(item.get("min")); ok {
			e["min"] = raw
		}
		if raw, ok := rawOf(item.get("max")); ok {
			e["max"] = raw
		}
	}
	return e
}

func loadChecksumToState(item *jVal) map[string]any {
	c := map[string]any{
		"offset": "", "type": "u16", "endian": "little",
		"algorithm": "sum", "from": "", "to": "", "add": "",
		"unit": "byte", "ranges": "", "invert": "",
		"poly": "", "init": "", "xorout": "", "reflect": "",
	}
	if item == nil || item.kind != jObj {
		return c
	}
	if raw, ok := rawOf(item.get("offset")); ok {
		c["offset"] = raw
	}
	if s, ok := strOf(item.get("type")); ok {
		c["type"] = s
	}
	if s, ok := strOf(item.get("endian")); ok && s == "big" {
		c["endian"] = "big"
	}
	if s, ok := strOf(item.get("algorithm")); ok {
		c["algorithm"] = s
	}
	if s, ok := strOf(item.get("unit")); ok {
		c["unit"] = s
	}
	if raw, ok := rawOf(item.get("from")); ok {
		c["from"] = raw
	}
	if raw, ok := rawOf(item.get("to")); ok {
		c["to"] = raw
	}
	if arr := item.get("ranges"); arr != nil && arr.kind == jArr {
		var parts []string
		for _, r := range arr.list {
			if r == nil || r.kind != jObj {
				continue
			}
			rf, _ := rawOf(r.get("from"))
			rt, _ := rawOf(r.get("to"))
			parts = append(parts, rf+"-"+rt)
		}
		c["ranges"] = strings.Join(parts, ", ")
	}
	if raw, ok := rawOf(item.get("add")); ok {
		c["add"] = raw
	}
	if b := item.get("invert"); b != nil && b.kind == jBool && b.b {
		c["invert"] = "true"
	}
	for _, key := range []string{"poly", "init", "xorout"} {
		if raw, ok := rawOf(item.get(key)); ok {
			c[key] = raw
		}
	}
	if b := item.get("reflect"); b != nil && b.kind == jBool && b.b {
		c["reflect"] = "true"
	}
	return c
}

// writeTree はツリーを JSON テキストにする（数の生表現はそのまま出す）。
// 検証のための中間形式と、問題があるときの保存・プレビュー表示に使う。
func writeTree(v *jVal) string {
	var sb strings.Builder
	writeTreeInto(&sb, v, 0)
	return sb.String()
}

func writeTreeInto(sb *strings.Builder, v *jVal, depth int) {
	indent := strings.Repeat("  ", depth)
	inner := strings.Repeat("  ", depth+1)
	switch v.kind {
	case jObj:
		if len(v.pairs) == 0 {
			sb.WriteString("{}")
			return
		}
		sb.WriteString("{\n")
		for i, p := range v.pairs {
			if i > 0 {
				sb.WriteString(",\n")
			}
			sb.WriteString(inner)
			sb.WriteString(jsonString(p.key))
			sb.WriteString(": ")
			writeTreeInto(sb, p.val, depth+1)
		}
		sb.WriteString("\n" + indent + "}")
	case jArr:
		if len(v.list) == 0 {
			sb.WriteString("[]")
			return
		}
		sb.WriteString("[\n")
		for i, item := range v.list {
			if i > 0 {
				sb.WriteString(",\n")
			}
			sb.WriteString(inner)
			writeTreeInto(sb, item, depth+1)
		}
		sb.WriteString("\n" + indent + "]")
	case jStr:
		sb.WriteString(jsonString(v.str))
	case jNum:
		sb.WriteString(v.raw)
	case jBool:
		if v.b {
			sb.WriteString("true")
		} else {
			sb.WriteString("false")
		}
	default:
		sb.WriteString("null")
	}
}
