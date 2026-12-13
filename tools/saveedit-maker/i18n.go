package main

// 多言語対応。対応言語はアプリ本体（res/values-*）と同じ19言語。
// 言葉の正本はこのファイル群のカタログ（dictEn を基準に、全言語が同じキーを持つ）。
// 既定の言語はブラウザが送る Accept-Language（Windows の表示言語を反映）から決め、
// 対応外なら英語。画面で切り替えた言語は設定ファイルに保存して次回も使う。

import (
	"encoding/json"
	"fmt"
	"os"
	"path/filepath"
	"sort"
	"strconv"
	"strings"
	"sync"
)

// langCodes は言語セレクタの並び順。
var langCodes = []string{
	"en", "ja", "ar", "de", "es", "fr", "hi", "id", "it", "ko",
	"pl", "pt-BR", "ru", "th", "tr", "uk", "vi", "zh-CN", "zh-TW",
}

// langNames は各言語の自称（翻訳しない）。
var langNames = map[string]string{
	"en": "English", "ja": "日本語", "ar": "العربية", "de": "Deutsch",
	"es": "Español", "fr": "Français", "hi": "हिन्दी", "id": "Bahasa Indonesia",
	"it": "Italiano", "ko": "한국어", "pl": "Polski", "pt-BR": "Português (Brasil)",
	"ru": "Русский", "th": "ไทย", "tr": "Türkçe", "uk": "Українська",
	"vi": "Tiếng Việt", "zh-CN": "简体中文", "zh-TW": "繁體中文",
}

func validLang(code string) bool {
	_, ok := langNames[code]
	return ok
}

// allDicts は言語コード → キー → 文。全言語が dictEn と同じキーを持つ（テストで担保）。
var allDicts = map[string]map[string]string{
	"en": dictEn, "ja": dictJa, "ar": dictAr, "de": dictDe, "es": dictEs,
	"fr": dictFr, "hi": dictHi, "id": dictId, "it": dictIt, "ko": dictKo,
	"pl": dictPl, "pt-BR": dictPtBR, "ru": dictRu, "th": dictTh, "tr": dictTr,
	"uk": dictUk, "vi": dictVi, "zh-CN": dictZhCN, "zh-TW": dictZhTW,
}

// tr は lang の言葉で key の文を返し、{0} {1} … に引数を差し込む。
// 欠けているキーは英語に落とし、それも無ければキー自体を返す。
func tr(lang, key string, args ...any) string {
	s, ok := allDicts[lang][key]
	if !ok {
		s, ok = dictEn[key]
	}
	if !ok {
		return key
	}
	for i, a := range args {
		s = strings.ReplaceAll(s, "{"+strconv.Itoa(i)+"}", fmt.Sprint(a))
	}
	return s
}

// resolveAcceptLanguage は Accept-Language ヘッダから対応言語を決める。
// q値の高い順に見て、完全一致→主言語の順に照合する。対応外なら英語。
func resolveAcceptLanguage(header string) string {
	type cand struct {
		tag string
		q   float64
	}
	var cands []cand
	for _, part := range strings.Split(header, ",") {
		part = strings.TrimSpace(part)
		if part == "" {
			continue
		}
		tag, q := part, 1.0
		if i := strings.Index(part, ";"); i >= 0 {
			tag = strings.TrimSpace(part[:i])
			for _, prm := range strings.Split(part[i+1:], ";") {
				prm = strings.TrimSpace(prm)
				if strings.HasPrefix(prm, "q=") {
					if v, err := strconv.ParseFloat(prm[2:], 64); err == nil {
						q = v
					}
				}
			}
		}
		if tag != "" && tag != "*" && q > 0 {
			cands = append(cands, cand{tag, q})
		}
	}
	sort.SliceStable(cands, func(i, j int) bool { return cands[i].q > cands[j].q })
	for _, c := range cands {
		if l := matchLangTag(c.tag); l != "" {
			return l
		}
	}
	return "en"
}

func matchLangTag(tag string) string {
	low := strings.ToLower(strings.ReplaceAll(tag, "_", "-"))
	// 完全一致（地域つき）
	switch low {
	case "zh-cn", "zh-sg", "zh-hans":
		return "zh-CN"
	case "zh-tw", "zh-hk", "zh-mo", "zh-hant":
		return "zh-TW"
	case "pt-br":
		return "pt-BR"
	}
	primary := low
	if i := strings.Index(low, "-"); i >= 0 {
		primary = low[:i]
	}
	switch primary {
	case "en", "ja", "ar", "de", "es", "fr", "hi", "it", "ko", "pl", "ru", "th", "tr", "uk", "vi":
		return primary
	case "id", "in": // インドネシア語（旧コード in も受ける）
		return "id"
	case "pt":
		return "pt-BR"
	case "zh":
		return "zh-CN"
	}
	return ""
}

// ---------- 言語の現在値と保存 ----------

var (
	langMu     sync.RWMutex
	activeLang = "en"
	langLocked bool // 利用者が画面で選んだ（＝保存済み）かどうか
)

// testLang は検証用の差し込み（通常のビルドでは空）。起動時の言語を固定する。
var testLang = ""

func getLang() string {
	langMu.RLock()
	defer langMu.RUnlock()
	return activeLang
}

// startupLang は保存済みの言語があればそれを現在値にする。
func startupLang() {
	if testLang != "" && validLang(testLang) {
		langMu.Lock()
		activeLang = testLang
		langLocked = true
		langMu.Unlock()
		return
	}
	if saved := loadSettings().Lang; validLang(saved) {
		langMu.Lock()
		activeLang = saved
		langLocked = true
		langMu.Unlock()
	}
}

// noteAcceptLanguage は、まだ言語が固定されていないときに
// ブラウザの言語で現在値を決める（保存はしない）。
func noteAcceptLanguage(header string) {
	langMu.Lock()
	defer langMu.Unlock()
	if !langLocked {
		activeLang = resolveAcceptLanguage(header)
	}
}

// setLangChoice は利用者の選択を現在値にし、設定ファイルへ保存する。
func setLangChoice(code string) {
	langMu.Lock()
	activeLang = code
	langLocked = true
	langMu.Unlock()
	st := loadSettings()
	st.Lang = code
	saveSettings(st)
}

type makerSettings struct {
	Lang string `json:"lang"`
}

func settingsPath() string {
	dir, err := os.UserConfigDir()
	if err != nil {
		return ""
	}
	return filepath.Join(dir, "SaveEditPluginMaker", "settings.json")
}

func loadSettings() makerSettings {
	var st makerSettings
	path := settingsPath()
	if path == "" {
		return st
	}
	b, err := os.ReadFile(path)
	if err != nil {
		return st
	}
	_ = json.Unmarshal(b, &st)
	return st
}

func saveSettings(st makerSettings) {
	path := settingsPath()
	if path == "" {
		return
	}
	if err := os.MkdirAll(filepath.Dir(path), 0o755); err != nil {
		return
	}
	b, err := json.Marshal(st)
	if err != nil {
		return
	}
	_ = os.WriteFile(path, b, 0o644)
}

// langPayload は画面へ渡す言語情報（現在値・一覧・辞書）。
func langPayload() map[string]any {
	lang := getLang()
	langs := make([]any, 0, len(langCodes))
	for _, code := range langCodes {
		langs = append(langs, map[string]any{"code": code, "name": langNames[code]})
	}
	return map[string]any{"lang": lang, "langs": langs, "dict": allDicts[lang]}
}
