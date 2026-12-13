package main

// 最小の JSON 読み取り。アプリ側（SaveEditCore.kt の JsonParser）と
// 受け付ける形がずれないよう、同じ作りにしてある。
//   - 数は生の文字列のまま保持する（整数かどうかは使う側で判定する）
//   - 入れ子の深さは32まで（アプリと同じ）
//   - オブジェクトのキーの並びを保持する

import (
	"fmt"
	"strconv"
	"strings"
)

type jKind int

const (
	jObj jKind = iota
	jArr
	jStr
	jNum
	jBool
	jNull
)

type jPair struct {
	key string
	val *jVal
}

type jVal struct {
	kind  jKind
	pairs []jPair // jObj
	list  []*jVal // jArr
	str   string  // jStr
	raw   string  // jNum（書かれたままの文字列）
	b     bool    // jBool
}

func (o *jVal) get(key string) *jVal {
	if o == nil || o.kind != jObj {
		return nil
	}
	var found *jVal
	for _, p := range o.pairs {
		if p.key == key {
			found = p.val // 同じキーが2つあれば後のもの（アプリと同じ）
		}
	}
	return found
}

func (o *jVal) has(key string) bool { return o.get(key) != nil }

const jsonMaxDepth = 32

type jsonParser struct {
	text string
	i    int
}

// jsonError は言葉のキーを持つ。表示文は tr() で言語に合わせて作る。
type jsonError struct{ key string }

func (e *jsonError) Error() string { return e.key }

func jfail(key string) {
	panic(&jsonError{key: key})
}

func parseJSON(text string) (root *jVal, err error) {
	defer func() {
		if r := recover(); r != nil {
			if je, ok := r.(*jsonError); ok {
				err = je
				root = nil
				return
			}
			panic(r)
		}
	}()
	p := &jsonParser{text: strings.TrimPrefix(text, "\uFEFF")}
	root = p.value(0)
	p.ws()
	if p.i != len(p.text) {
		jfail("j.trailing")
	}
	return root, nil
}

func (p *jsonParser) ws() {
	for p.i < len(p.text) {
		switch p.text[p.i] {
		case ' ', '\t', '\n', '\r':
			p.i++
		default:
			return
		}
	}
}

func (p *jsonParser) value(depth int) *jVal {
	if depth > jsonMaxDepth {
		jfail("j.tooDeep")
	}
	p.ws()
	if p.i >= len(p.text) {
		jfail("j.eof")
	}
	switch p.text[p.i] {
	case '{':
		return p.obj(depth)
	case '[':
		return p.arr(depth)
	case '"':
		return &jVal{kind: jStr, str: p.str()}
	case 't':
		p.literal("true")
		return &jVal{kind: jBool, b: true}
	case 'f':
		p.literal("false")
		return &jVal{kind: jBool, b: false}
	case 'n':
		p.literal("null")
		return &jVal{kind: jNull}
	default:
		return p.number()
	}
}

func (p *jsonParser) literal(word string) {
	if !strings.HasPrefix(p.text[p.i:], word) {
		jfail("j.badLiteral")
	}
	p.i += len(word)
}

func (p *jsonParser) obj(depth int) *jVal {
	p.i++ // '{'
	out := &jVal{kind: jObj}
	p.ws()
	if p.i < len(p.text) && p.text[p.i] == '}' {
		p.i++
		return out
	}
	for {
		p.ws()
		if p.i >= len(p.text) || p.text[p.i] != '"' {
			jfail("j.keyQuote")
		}
		key := p.str()
		p.ws()
		if p.i >= len(p.text) || p.text[p.i] != ':' {
			jfail("j.colon")
		}
		p.i++
		val := p.value(depth + 1)
		out.pairs = append(out.pairs, jPair{key, val})
		p.ws()
		if p.i >= len(p.text) {
			jfail("j.objClose")
		}
		switch p.text[p.i] {
		case ',':
			p.i++
		case '}':
			p.i++
			return out
		default:
			jfail("j.commaOrCloseObj")
		}
	}
}

func (p *jsonParser) arr(depth int) *jVal {
	p.i++ // '['
	out := &jVal{kind: jArr}
	p.ws()
	if p.i < len(p.text) && p.text[p.i] == ']' {
		p.i++
		return out
	}
	for {
		out.list = append(out.list, p.value(depth+1))
		p.ws()
		if p.i >= len(p.text) {
			jfail("j.arrClose")
		}
		switch p.text[p.i] {
		case ',':
			p.i++
		case ']':
			p.i++
			return out
		default:
			jfail("j.commaOrCloseArr")
		}
	}
}

func (p *jsonParser) str() string {
	p.i++ // '"'
	var sb strings.Builder
	for {
		if p.i >= len(p.text) {
			jfail("j.strClose")
		}
		c := p.text[p.i]
		switch {
		case c == '"':
			p.i++
			return sb.String()
		case c == '\\':
			p.i++
			if p.i >= len(p.text) {
				jfail("j.escEof")
			}
			switch p.text[p.i] {
			case '"':
				sb.WriteByte('"')
			case '\\':
				sb.WriteByte('\\')
			case '/':
				sb.WriteByte('/')
			case 'b':
				sb.WriteByte('\b')
			case 'f':
				sb.WriteByte('\f')
			case 'n':
				sb.WriteByte('\n')
			case 'r':
				sb.WriteByte('\r')
			case 't':
				sb.WriteByte('\t')
			case 'u':
				if p.i+4 >= len(p.text) {
					jfail("j.escUnicode")
				}
				hex := p.text[p.i+1 : p.i+5]
				code, err := strconv.ParseUint(hex, 16, 32)
				if err != nil {
					jfail("j.escUnicode")
				}
				p.i += 4
				// サロゲート対は1文字に結合する（表示上はアプリと同じ文字になる）
				if code >= 0xD800 && code <= 0xDBFF && p.i+2 < len(p.text) && p.text[p.i+1] == '\\' && p.text[p.i+2] == 'u' {
					if p.i+6 < len(p.text) {
						if lo, err2 := strconv.ParseUint(p.text[p.i+3:p.i+7], 16, 32); err2 == nil && lo >= 0xDC00 && lo <= 0xDFFF {
							code = 0x10000 + ((code - 0xD800) << 10) + (lo - 0xDC00)
							p.i += 6
						}
					}
				}
				sb.WriteRune(rune(code))
			default:
				jfail("j.escBad")
			}
			p.i++
		case c < ' ':
			jfail("j.ctrlChar")
		default:
			sb.WriteByte(c)
			p.i++
		}
	}
}

func (p *jsonParser) number() *jVal {
	start := p.i
	if p.i < len(p.text) && p.text[p.i] == '-' {
		p.i++
	}
	for p.i < len(p.text) && p.text[p.i] >= '0' && p.text[p.i] <= '9' {
		p.i++
	}
	if p.i < len(p.text) && p.text[p.i] == '.' {
		p.i++
		for p.i < len(p.text) && p.text[p.i] >= '0' && p.text[p.i] <= '9' {
			p.i++
		}
	}
	if p.i < len(p.text) && (p.text[p.i] == 'e' || p.text[p.i] == 'E') {
		p.i++
		if p.i < len(p.text) && (p.text[p.i] == '+' || p.text[p.i] == '-') {
			p.i++
		}
		for p.i < len(p.text) && p.text[p.i] >= '0' && p.text[p.i] <= '9' {
			p.i++
		}
	}
	if p.i == start {
		jfail("j.badValue")
	}
	return &jVal{kind: jNum, raw: p.text[start:p.i]}
}

// jsonErrText は parseJSON のエラーを、言語に合わせた表示文にする。
func jsonErrText(lang string, err error) string {
	if je, ok := err.(*jsonError); ok {
		return tr(lang, je.key)
	}
	return err.Error()
}

// longOf はアプリの longOf と同じ: 10進の整数か、"0x…" の16進文字列だけを数として読む。
// 読めなければ ok=false。
func longOf(v *jVal) (n int64, ok bool) {
	if v == nil {
		return 0, false
	}
	switch v.kind {
	case jNum:
		if strings.ContainsAny(v.raw, ".eE") {
			return 0, false
		}
		n, err := strconv.ParseInt(v.raw, 10, 64)
		if err != nil {
			return 0, false
		}
		return n, true
	case jStr:
		return parseNumText(v.str)
	}
	return 0, false
}

// parseNumText は文字列の数をアプリと同じ規則で読む（前後の空白は無視、
// "0x"/"0X" で始まれば16進、それ以外は10進）。
func parseNumText(s string) (int64, bool) {
	s = strings.TrimSpace(s)
	if strings.HasPrefix(s, "0x") || strings.HasPrefix(s, "0X") {
		n, err := strconv.ParseInt(s[2:], 16, 64)
		if err != nil {
			return 0, false
		}
		return n, true
	}
	n, err := strconv.ParseInt(s, 10, 64)
	if err != nil {
		return 0, false
	}
	return n, true
}

// jsonString は文字列を JSON の文字列リテラルとして書き出す。
func jsonString(s string) string {
	var sb strings.Builder
	sb.WriteByte('"')
	for _, r := range s {
		switch r {
		case '"':
			sb.WriteString("\\\"")
		case '\\':
			sb.WriteString("\\\\")
		case '\n':
			sb.WriteString("\\n")
		case '\r':
			sb.WriteString("\\r")
		case '\t':
			sb.WriteString("\\t")
		default:
			if r < ' ' {
				fmt.Fprintf(&sb, "\\u%04x", r)
			} else {
				sb.WriteRune(r)
			}
		}
	}
	sb.WriteByte('"')
	return sb.String()
}
