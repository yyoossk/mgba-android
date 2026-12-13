// セーブエディタ プラグイン作成ツール
//
// mGBA Android のセーブエディタ用プラグイン（JSON）を、フォームで作るための
// Windows 用ツール。kaiHEN Installer と同じ作りで、exe を起動すると
// ローカル（127.0.0.1）に画面を出して既定のブラウザで開く。
// 標準ライブラリだけで動き、ネット接続は不要。
package main

import (
	_ "embed"
	"encoding/base64"
	"encoding/json"
	"fmt"
	"net"
	"net/http"
	"os"
	"os/exec"
	"runtime"
	"strings"
	"time"
)

//go:embed index.html
var indexHTML string

//go:embed example.json
var exampleJSON string

// testHook は検証用の差し込み（通常のビルドでは空）。
// "filled" = 見本を読み込んだ状態で画面を開く / "broken" = 範囲外の項目＋判定結果まで出す。
var testHook = ""

func main() {
	startupLang()
	mux := http.NewServeMux()
	mux.HandleFunc("/", handleIndex)
	mux.HandleFunc("/api/lang", handleLang)
	mux.HandleFunc("/api/example", handleExample)
	mux.HandleFunc("/api/load", handleLoad)
	mux.HandleFunc("/api/validate", handleValidate)
	mux.HandleFunc("/api/save", handleValidate) // 保存も同じ（検証結果と JSON を返す）
	mux.HandleFunc("/api/checksav", handleCheckSav)
	mux.HandleFunc("/api/quit", handleQuit)

	var ln net.Listener
	var err error
	for _, port := range []int{47901, 47902, 47903, 47904, 47905} {
		ln, err = net.Listen("tcp", fmt.Sprintf("127.0.0.1:%d", port))
		if err == nil {
			break
		}
	}
	if ln == nil {
		fmt.Fprintln(os.Stderr, "ポート 47901-47905 が全て使用中です")
		os.Exit(1)
	}
	url := fmt.Sprintf("http://%s/", ln.Addr().String())
	fmt.Println("セーブエディタ プラグイン作成ツール:", url)
	fmt.Println("終了するときは、画面の「終了」ボタンか、この画面で Ctrl+C を押してください。")
	srv := &http.Server{Handler: mux}
	go srv.Serve(ln)
	if os.Getenv("MAKER_NO_BROWSER") == "" {
		openBrowser(url)
	}
	select {}
}

func openBrowser(url string) {
	var cmd *exec.Cmd
	switch runtime.GOOS {
	case "windows":
		cmd = exec.Command("rundll32", "url.dll,FileProtocolHandler", url)
	case "darwin":
		cmd = exec.Command("open", url)
	default:
		cmd = exec.Command("xdg-open", url)
	}
	_ = cmd.Start()
}

func handleIndex(w http.ResponseWriter, r *http.Request) {
	if r.URL.Path != "/" {
		http.NotFound(w, r)
		return
	}
	// 言語が固定されていなければ、ブラウザの言語（Accept-Language）で決める
	noteAcceptLanguage(r.Header.Get("Accept-Language"))
	html := indexHTML
	payload, _ := json.Marshal(langPayload())
	html = strings.Replace(html, "/*__I18N__*/", "window.__I18N__ = "+string(payload)+";", 1)
	if testHook != "" {
		html = strings.Replace(html, "/*__FIXTURE__*/", fixtureScript(testHook), 1)
	}
	w.Header().Set("Content-Type", "text/html; charset=utf-8")
	_, _ = w.Write([]byte(html))
}

// handleLang は言語情報の取得（GET）と、利用者の選択の保存（POST）。
func handleLang(w http.ResponseWriter, r *http.Request) {
	if r.Method == http.MethodPost {
		body, err := readBodyJSON(r)
		if err == nil {
			if code, ok := strOf(body.get("lang")); ok && validLang(code) {
				setLangChoice(code)
			}
		}
	}
	writeJSON(w, langPayload())
}

// fixtureScript は画面確認用の差し込みスクリプトを返す（テストビルド専用）。
func fixtureScript(mode string) string {
	root, err := parseJSON(exampleJSON)
	if err != nil {
		return ""
	}
	state := loadToState(root)
	switch mode {
	case "filled":
		b, _ := json.Marshal(state)
		return fmt.Sprintf("window.__FIXTURE__ = { state: %s, validate: false };", b)
	case "broken":
		// 1番目の項目の offset をセーブの大きさ（8192）の外にして、判定結果まで表示する
		if entries, ok := state["entries"].([]any); ok && len(entries) > 0 {
			if e0, ok := entries[0].(map[string]any); ok {
				e0["offset"] = "0x9000"
			}
		}
		tree := stateToTree(mustStateTree(state))
		parsed, _ := parseJSON(writeTree(tree))
		_, problems := validatePlugin(parsed, nil, getLang())
		sb, _ := json.Marshal(state)
		pb, _ := json.Marshal(problems)
		return fmt.Sprintf("window.__FIXTURE__ = { state: %s, validate: true, problems: %s };", sb, pb)
	}
	return ""
}

// mustStateTree は map 形の状態を jVal ツリーに戻す（検証用差し込み専用）。
func mustStateTree(state map[string]any) *jVal {
	b, _ := json.Marshal(state)
	root, err := parseJSON(string(b))
	if err != nil {
		return objNode()
	}
	return root
}

func writeJSON(w http.ResponseWriter, v any) {
	w.Header().Set("Content-Type", "application/json; charset=utf-8")
	enc := json.NewEncoder(w)
	_ = enc.Encode(v)
}

func readBodyJSON(r *http.Request) (*jVal, error) {
	defer r.Body.Close()
	buf := make([]byte, 0, 64*1024)
	tmp := make([]byte, 32*1024)
	for {
		n, err := r.Body.Read(tmp)
		buf = append(buf, tmp[:n]...)
		if err != nil {
			break
		}
		if len(buf) > 64*1024*1024 {
			break
		}
	}
	return parseJSON(string(buf))
}

// respondLoaded は読み込んだプラグイン JSON に対する応答（状態＋問題）を返す。
func respondLoaded(w http.ResponseWriter, root *jVal) {
	_, problems := validatePlugin(root, nil, getLang())
	writeJSON(w, map[string]any{"state": loadToState(root), "problems": problems})
}

func handleExample(w http.ResponseWriter, r *http.Request) {
	root, err := parseJSON(exampleJSON)
	if err != nil {
		writeJSON(w, map[string]any{"error": tr(getLang(), "err.exampleLoad")})
		return
	}
	respondLoaded(w, root)
}

func handleLoad(w http.ResponseWriter, r *http.Request) {
	lang := getLang()
	body, err := readBodyJSON(r)
	if err != nil {
		writeJSON(w, map[string]any{"error": tr(lang, "err.bodyUnreadable")})
		return
	}
	text, _ := strOf(body.get("text"))
	root, perr := parseJSON(text)
	if perr != nil {
		writeJSON(w, map[string]any{"error": tr(lang, "err.jsonPrefix", jsonErrText(lang, perr))})
		return
	}
	respondLoaded(w, root)
}

// readStateParsed はリクエスト本文の画面状態をプラグイン JSON へ変換・解析する。
// 戻り値は本文・変換ツリー・解析結果。失敗した場合は、そのまま返せる応答マップを第4の値に返す。
func readStateParsed(r *http.Request) (*jVal, *jVal, *jVal, map[string]any) {
	lang := getLang()
	body, err := readBodyJSON(r)
	if err != nil {
		return nil, nil, nil, map[string]any{"error": tr(lang, "err.bodyUnreadable")}
	}
	state := body.get("state")
	if state == nil {
		return nil, nil, nil, map[string]any{"error": tr(lang, "err.noState")}
	}
	tree := stateToTree(state)
	parsed, perr := parseJSON(writeTree(tree))
	if perr != nil {
		return nil, nil, nil, map[string]any{"problems": []string{tr(lang, "err.jsonPrefix", jsonErrText(lang, perr))}}
	}
	return body, tree, parsed, nil
}

func handleValidate(w http.ResponseWriter, r *http.Request) {
	_, tree, parsed, fail := readStateParsed(r)
	if fail != nil {
		writeJSON(w, fail)
		return
	}
	p, problems := validatePlugin(parsed, nil, getLang())
	out := map[string]any{"problems": problems}
	if p != nil {
		out["json"] = pluginJSON(p)
	} else {
		out["json"] = writeTree(tree)
	}
	writeJSON(w, out)
}

func handleCheckSav(w http.ResponseWriter, r *http.Request) {
	lang := getLang()
	body, _, parsed, fail := readStateParsed(r)
	if fail != nil {
		writeJSON(w, fail)
		return
	}
	savB64, _ := strOf(body.get("sav"))
	if savB64 == "" {
		writeJSON(w, map[string]any{"error": tr(lang, "sav.noFile")})
		return
	}
	data, derr := base64.StdEncoding.DecodeString(savB64)
	if derr != nil {
		writeJSON(w, map[string]any{"error": tr(lang, "err.savUnreadable")})
		return
	}
	actual := int64(len(data))
	p, problems := validatePlugin(parsed, &actual, lang)
	var lines []string
	if p != nil {
		if p.saveSize != nil {
			if p.saveSize.val == actual {
				lines = append(lines, tr(lang, "sav.sizeMatch", actual))
			} else {
				lines = append(lines, tr(lang, "sav.sizeMismatch", p.saveSize.val, actual))
			}
		} else {
			lines = append(lines, tr(lang, "sav.sizeOnly", actual))
		}
		if len(p.checksums) == 0 {
			lines = append(lines, tr(lang, "checksums.empty"))
		}
		for i, c := range p.checksums {
			name := tr(lang, "sav.ckName", i+1)
			if c.offset.val+int64(c.width) > actual || c.to.val > actual {
				lines = append(lines, tr(lang, "sav.ckTooSmall", name))
				continue
			}
			stored := readStoredChecksum(c, data)
			computed := computeChecksum(c, data)
			if stored == computed {
				lines = append(lines, tr(lang, "sav.ckOk", name))
			} else {
				lines = append(lines, tr(lang, "sav.ckBroken", name, stored, computed))
			}
		}
	}
	writeJSON(w, map[string]any{"problems": problems, "lines": lines})
}

func handleQuit(w http.ResponseWriter, r *http.Request) {
	writeJSON(w, map[string]any{"ok": true})
	go func() {
		time.Sleep(300 * time.Millisecond)
		os.Exit(0)
	}()
}
