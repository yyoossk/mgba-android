package main

import (
	"regexp"
	"strings"
	"testing"
)

// 英語と同文でよいキー（技術用語が主体で、各言語でもそのまま使うもの）。
var identicalOK = map[string]bool{
	"c.title": true, "e.bit": true, "e.name": true, "kind.flag": true,
	"p.checksumNth": true, "p.entryProb": true, "sav.ckName": true,
	"sec.plugin": true, "width.u8": true, "width.u16": true, "width.u32": true,
}

var placeholderRe = regexp.MustCompile(`\{\d+\}`)

func placeholders(s string) []string {
	return placeholderRe.FindAllString(s, -1)
}

// 全言語が英語と同じキーを持ち、空がなく、プレースホルダが一致し、
// 未翻訳（英語のまま）が技術用語キー以外に無いこと。
func TestAllDictsComplete(t *testing.T) {
	if len(langCodes) != 19 {
		t.Fatalf("expected 19 languages, got %d", len(langCodes))
	}
	for _, code := range langCodes {
		d, ok := allDicts[code]
		if !ok {
			t.Fatalf("%s: no dict", code)
		}
		if len(d) != len(dictEn) {
			t.Errorf("%s: key count %d, want %d", code, len(d), len(dictEn))
		}
		for k, enVal := range dictEn {
			v, ok := d[k]
			if !ok {
				t.Errorf("%s: missing key %s", code, k)
				continue
			}
			if strings.TrimSpace(v) == "" {
				t.Errorf("%s: empty value for %s", code, k)
			}
			ep, vp := placeholders(enVal), placeholders(v)
			if len(ep) != len(vp) {
				t.Errorf("%s: %s placeholders %v, want %v", code, k, vp, ep)
			} else {
				for i := range ep {
					if ep[i] != vp[i] {
						t.Errorf("%s: %s placeholder %d is %s, want %s", code, k, i, vp[i], ep[i])
					}
				}
			}
			if code != "en" && v == enVal && !identicalOK[k] {
				t.Errorf("%s: %s is identical to English (untranslated?)", code, k)
			}
		}
		for k := range d {
			if _, ok := dictEn[k]; !ok {
				t.Errorf("%s: extra key %s not in English", code, k)
			}
		}
	}
}

func TestResolveAcceptLanguage(t *testing.T) {
	cases := map[string]string{
		"":                        "en",
		"de-DE,de;q=0.9,en;q=0.8": "de",
		"en-US":                   "en",
		"ja-JP":                   "ja",
		"pt-PT":                   "pt-BR",
		"pt-BR":                   "pt-BR",
		"zh":                      "zh-CN",
		"zh-CN":                   "zh-CN",
		"zh-TW":                   "zh-TW",
		"zh-HK":                   "zh-TW",
		"in-ID":                   "id",
		"id-ID":                   "id",
		"xx-YY":                   "en",
		"fr-CA;q=0.8,en;q=0.9":    "en",
		"ko-KR,ko;q=0.9":          "ko",
		"*":                       "en",
		"uk-UA;q=0.5,ru;q=0.4":    "uk",
		"es-419":                  "es",
		"th-TH,th;q=0.9,en;q=0.8": "th",
		"vi-VN":                   "vi",
		"tr-TR":                   "tr",
		"ar-EG":                   "ar",
		"hi-IN":                   "hi",
		"pl-PL":                   "pl",
		"it-IT":                   "it",
		"de;q=0,en;q=0.5":         "en",
	}
	for header, want := range cases {
		if got := resolveAcceptLanguage(header); got != want {
			t.Errorf("resolveAcceptLanguage(%q) = %s, want %s", header, got, want)
		}
	}
}

// 壊れたプラグインの問題件数が全言語で一致し、日本語以外に日本語文が混ざらないこと。
func TestValidateAllLangs(t *testing.T) {
	root := mustParse(t, `{"name":"","saveSize":100,"entries":[{"label":"x","offset":"0x9000","type":"u8","min":9,"max":2}],"checksum":[{"offset":0,"type":"u8","algorithm":"sum","from":1,"to":200}]}`)
	_, jaProblems := validatePlugin(root, nil, "ja")
	if len(jaProblems) == 0 {
		t.Fatal("expected problems in ja")
	}
	for _, code := range langCodes {
		_, probs := validatePlugin(root, nil, code)
		if len(probs) != len(jaProblems) {
			t.Errorf("%s: %d problems, want %d (%v)", code, len(probs), len(jaProblems), probs)
		}
		if code != "ja" {
			for _, p := range probs {
				if strings.ContainsAny(p, "あいうえおかきくけこさしすせそたちつてとなにぬねのはひふへほ") {
					t.Errorf("%s: problem contains Japanese kana: %q", code, p)
				}
			}
		}
	}
	// 項目必須ルールが英語でも出ること
	ckOnly := mustParse(t, `{"name":"t","saveSize":8192,"checksum":[{"offset":0,"type":"u16","algorithm":"sum","from":2,"to":16}]}`)
	_, probs := validatePlugin(ckOnly, nil, "en")
	found := false
	for _, p := range probs {
		if strings.Contains(p, "checksum-only") {
			found = true
		}
	}
	if !found {
		t.Errorf("en: entries-required problem not found: %v", probs)
	}
}

// 設定ファイルへの言語保存と読み戻し。
func TestSettingsRoundTrip(t *testing.T) {
	t.Setenv("XDG_CONFIG_HOME", t.TempDir())
	saveSettings(makerSettings{Lang: "de"})
	if got := loadSettings().Lang; got != "de" {
		t.Fatalf("settings round trip: got %q, want de", got)
	}
	setLangChoice("ko")
	if got := getLang(); got != "ko" {
		t.Fatalf("active lang: got %q, want ko", got)
	}
	if got := loadSettings().Lang; got != "ko" {
		t.Fatalf("saved lang: got %q, want ko", got)
	}
}
