/* ======================================================================
 * companion.c — 下画面コンパニオン機能のネイティブ側
 *
 * 1) GBA DS 型（マップ取り込み）:
 *    本体の横でもう 1 つのコアを無音で動かし、約 1 秒ごとと部屋移動の直後に
 *    本体の状態を写して、そちらでマップボタンを押し、マップ画面が落ち着いた
 *    フレームループを取り込む。検証は「マップ表示中だけ成り立つメモリの値」と
 *    「マップ画面の固定ピクセル」の 2 点。本体のコアには一切触らない
 *    （状態の読み出しと、2 本目への読み込みだけ）。
 *    プロファイルは Kotlin 側が JSON から組み立てた行形式の文字列で受け取る。
 *
 * 2) GBADuo 型（コンパニオンパックの Lua）:
 *    パックの main.lua を Lua 5.4（mgba_lua）で動かす。mem / gfx / pack /
 *    input の API は原本 GBADuo の script.c と同じ呼び出し形・同じ制限。
 *    書き込みは「タップのアクション実行中」だけ、RAM の範囲内だけ、
 *    呼び出し側（Kotlin）が許可したときだけ。
 * ====================================================================== */
#include <string.h>
#include <stdlib.h>
#include <math.h>
#include <time.h>
#include <pthread.h>
#include <sys/stat.h>
#include "lua.h"
#include "lauxlib.h"
#include "lualib.h"

/* ---------- 共通: 任意のコアからのメモリ読み ---------- */
/* 仮想アドレス（0xF0000000〜）の解決フック。GBA DS glue 節がプロファイル開始時に設定する */
static uint32_t (*compVirtHook)(struct mCore* c, uint32_t addr) = NULL;

static uint32_t compRead(struct mCore* c, uint32_t addr, int size) {
	if (!c) return 0;
	/* 仮想アドレスは原本 mapcap.c の memprobe_read と同じ: そのアドレスの
	 * 値（32bit 全体）を1回で読み、幅の切り出しは呼び出し側の mask で行う */
	if (addr >= 0xF0000000u && compVirtHook) return compVirtHook(c, addr);
	switch (size) {
	case 2: return (uint16_t) c->rawRead16(c, addr, -1);
	case 4: return c->rawRead32(c, addr, -1);
	default: return (uint8_t) c->rawRead8(c, addr, -1);
	}
}

static int64_t compNowNs(void) {
	struct timespec ts;
	clock_gettime(CLOCK_MONOTONIC, &ts);
	return (int64_t) ts.tv_sec * 1000000000ll + ts.tv_nsec;
}

/* ======================================================================
/* ======================================================================
 * 1) GBA DS 型: プロファイル（JSON）と取り込みエンジン
 *
 * プロファイルは原本 GBA DS の profiles.c から抽出した JSON（書式2）。
 * 仕組みは原本どおり:
 *  - マップ取り込み（mapcap.c）: 状態を写した2本目のコアでマクロを開き、
 *    検証（メモリ＋固定ピクセル）を通った安定フレームを記録する。
 *    captureLayers は原本の emu_layers と同じ意味（(layers & 0xF) | 0x10、
 *    スプライトは常に対象）で、captureBack はパレット0へ書く。
 *    取り込み後の加工（グリフ消し・色替え・タブ・下敷き合成・割合表示・
 *    ページA/B・明滅）も原本の順序で行う。
 *  - ロゴ抽出（logo.c）: 電源投入からタイトル画面まで2本目を走らせ、
 *    レイヤーを選んで描き、縁からのフラッドフィルで背景を抜き、
 *    影の規則・穴・マスクを適用して切り出す。
 *  - HUD 分割（hud_layers.c のデータ駆動部分）: hud.on の間、ゲーム画面の
 *    HUD 層を取り、動く部品（moves）を並べ替えて2画面目に置く。
 *  - スナップ（snap）: 状態を写した2本目の描画から鍵色を抜く。
 * 本体のコアには一切書き込まない（状態の読み出しと2本目への読み込みだけ）。
 * ====================================================================== */
#define COMP_MAX_FRAMES 16
#define COMP_GBA_W 240
#define COMP_GBA_H 160

/* ---------- 小さな JSON DOM ---------- */
enum { CJ_NULL, CJ_BOOL, CJ_NUM, CJ_STR, CJ_ARR, CJ_OBJ };
typedef struct CJ {
	int type;
	double num;
	bool boolean;
	char* str;              /* CJ_STR の値 */
	char* key;              /* CJ_OBJ のメンバー名（要素側が持つ） */
	struct CJ* child;       /* ARR/OBJ の先頭要素 */
	struct CJ* next;        /* 兄弟 */
} CJ;

typedef struct { CJ* pool; int used, cap; const char* s; } CJParser;

static CJ* cjNew(CJParser* p, int type) {
	if (p->used >= p->cap) return NULL;
	CJ* v = &p->pool[p->used++];
	memset(v, 0, sizeof(*v));
	v->type = type;
	return v;
}

static void cjSkip(CJParser* p) {
	while (*p->s == ' ' || *p->s == '\t' || *p->s == '\n' || *p->s == '\r') ++p->s;
}

static bool cjParseStrRaw(CJParser* p, char** out) {
	if (*p->s != '"') return false;
	++p->s;
	const char* start = p->s;
	int len = 0;
	while (p->s[len] && p->s[len] != '"') {
		if (p->s[len] == '\\' && p->s[len + 1]) ++len;
		++len;
	}
	char* buf = malloc((size_t) len + 1);
	if (!buf) return false;
	int w = 0;
	for (int i = 0; i < len; ++i) {
		char c = start[i];
		if (c == '\\' && i + 1 < len) {
			char e = start[++i];
			switch (e) {
			case 'n': buf[w++] = '\n'; break;
			case 't': buf[w++] = '\t'; break;
			case 'r': buf[w++] = '\r'; break;
			case 'u': {
				unsigned cp = 0;
				for (int k = 0; k < 4 && i + 1 < len; ++k) {
					char h = start[++i];
					cp = cp * 16 + (h <= '9' ? h - '0' : h <= 'F' ? h - 'A' + 10 : h - 'a' + 10);
				}
				if (cp < 0x80) buf[w++] = (char) cp;
				else if (cp < 0x800) { buf[w++] = (char) (0xC0 | (cp >> 6)); buf[w++] = (char) (0x80 | (cp & 63)); }
				else { buf[w++] = (char) (0xE0 | (cp >> 12)); buf[w++] = (char) (0x80 | ((cp >> 6) & 63)); buf[w++] = (char) (0x80 | (cp & 63)); }
				break;
			}
			default: buf[w++] = e; break;
			}
		} else {
			buf[w++] = c;
		}
	}
	buf[w] = 0;
	p->s += len + 1;
	*out = buf;
	return true;
}

static CJ* cjParseValue(CJParser* p, int depth) {
	if (depth > 64) return NULL;
	cjSkip(p);
	char c = *p->s;
	if (c == '{') {
		++p->s;
		CJ* obj = cjNew(p, CJ_OBJ);
		if (!obj) return NULL;
		CJ** tail = &obj->child;
		cjSkip(p);
		if (*p->s == '}') { ++p->s; return obj; }
		while (true) {
			cjSkip(p);
			char* key = NULL;
			if (!cjParseStrRaw(p, &key)) return NULL;
			cjSkip(p);
			if (*p->s != ':') { free(key); return NULL; }
			++p->s;
			CJ* val = cjParseValue(p, depth + 1);
			if (!val) { free(key); return NULL; }
			val->key = key;
			*tail = val;
			tail = &val->next;
			cjSkip(p);
			if (*p->s == ',') { ++p->s; continue; }
			if (*p->s == '}') { ++p->s; break; }
			return NULL;
		}
		return obj;
	}
	if (c == '[') {
		++p->s;
		CJ* arr = cjNew(p, CJ_ARR);
		if (!arr) return NULL;
		CJ** tail = &arr->child;
		cjSkip(p);
		if (*p->s == ']') { ++p->s; return arr; }
		while (true) {
			CJ* val = cjParseValue(p, depth + 1);
			if (!val) return NULL;
			*tail = val;
			tail = &val->next;
			cjSkip(p);
			if (*p->s == ',') { ++p->s; continue; }
			if (*p->s == ']') { ++p->s; break; }
			return NULL;
		}
		return arr;
	}
	if (c == '"') {
		char* s = NULL;
		if (!cjParseStrRaw(p, &s)) return NULL;
		CJ* v = cjNew(p, CJ_STR);
		if (!v) { free(s); return NULL; }
		v->str = s;
		return v;
	}
	if (c == 't' && strncmp(p->s, "true", 4) == 0) { p->s += 4; CJ* v = cjNew(p, CJ_BOOL); if (v) v->boolean = true; return v; }
	if (c == 'f' && strncmp(p->s, "false", 5) == 0) { p->s += 5; return cjNew(p, CJ_BOOL); }
	if (c == 'n' && strncmp(p->s, "null", 4) == 0) { p->s += 4; return cjNew(p, CJ_NULL); }
	if (c == '-' || (c >= '0' && c <= '9')) {
		char* end = NULL;
		double d = strtod(p->s, &end);
		if (end == p->s) return NULL;
		p->s = end;
		CJ* v = cjNew(p, CJ_NUM);
		if (v) v->num = d;
		return v;
	}
	return NULL;
}

static CJ* cjParse(const char* text, CJParser* p) {
	memset(p, 0, sizeof(*p));
	p->cap = 1 << 16;
	p->pool = calloc((size_t) p->cap, sizeof(CJ));
	if (!p->pool) return NULL;
	p->s = text;
	return cjParseValue(p, 0);
}

static void cjFree(CJParser* p) {
	if (!p->pool) return;
	for (int i = 0; i < p->used; ++i) {
		free(p->pool[i].str);
		free(p->pool[i].key);
	}
	free(p->pool);
	p->pool = NULL;
}

static CJ* cjGet(const CJ* obj, const char* key) {
	if (!obj || obj->type != CJ_OBJ) return NULL;
	for (CJ* c = obj->child; c; c = c->next) {
		if (c->key && !strcmp(c->key, key)) return c;
	}
	return NULL;
}

static int cjArrLen(const CJ* arr) {
	if (!arr || arr->type != CJ_ARR) return 0;
	int n = 0;
	for (CJ* c = arr->child; c; c = c->next) ++n;
	return n;
}

static CJ* cjArrAt(const CJ* arr, int idx) {
	if (!arr || arr->type != CJ_ARR) return NULL;
	for (CJ* c = arr->child; c; c = c->next) {
		if (idx-- == 0) return c;
	}
	return NULL;
}

/* 数値でも "0x.." 文字列でもよい */
static long cjInt(const CJ* v, long dflt) {
	if (!v) return dflt;
	if (v->type == CJ_NUM) return (long) v->num;
	if (v->type == CJ_STR) return strtol(v->str, NULL, 0);
	if (v->type == CJ_BOOL) return v->boolean ? 1 : 0;
	return dflt;
}

static bool cjBool(const CJ* v, bool dflt) {
	if (!v) return dflt;
	if (v->type == CJ_BOOL) return v->boolean;
	if (v->type == CJ_NUM) return v->num != 0;
	return dflt;
}

static int cjChar(const CJ* v, int dflt) {
	if (!v) return dflt;
	if (v->type == CJ_STR && v->str && v->str[0]) return (unsigned char) v->str[0];
	if (v->type == CJ_NUM) return (int) v->num;
	return dflt;
}

static const char* cjStr(const CJ* v, const char* dflt) {
	return (v && v->type == CJ_STR) ? v->str : dflt;
}

/* ---------- プロファイル ---------- */
typedef struct {
	uint32_t addr, mask, value, alt;
	int size;
	bool hasAlt, range;
} CompProbe;

static struct mCore* compMapCore = NULL;
static color_t* compMapVideo = NULL;
static CJParser compJson;
static CJ* compProf = NULL;         /* プロファイル JSON の根 */
static char* compRomPath = NULL;    /* ゲーム ROM（ロゴ用パッチ ROM との切り替え用） */
static int compCropX = 0, compCropY = 0, compCropW = 240, compCropH = 160;
static pthread_t compMapThread;
static bool compMapThreadOn = false;
static bool compMapQuit = false;
static pthread_mutex_t compFrameMutex = PTHREAD_MUTEX_INITIALIZER;
static uint32_t* compFrames[COMP_MAX_FRAMES];
static int compFrameCount = 0;
static int compFrameW = 240, compFrameH = 160;
static bool compHasFrame = false;
static bool compDimmed = false;
static uint32_t compLastRoomKey = 0;
static bool compRoomSeen = false;
static int64_t compLastCaptureNs = 0;
static int64_t compLastHudNs = 0;
static uint32_t* compLogoPx = NULL; /* ロゴ抽出結果（compLogoW x compLogoH、0 は透明） */
static int compLogoW = 0, compLogoH = 0;
static bool compLogoTried = false;

static CJ* pj(const char* key) { return cjGet(compProf, key); }
static long pjInt(const char* key, long dflt) { return cjInt(pj(key), dflt); }

static void compPublish(uint32_t** frames, int count, int w, int h) {
	pthread_mutex_lock(&compFrameMutex);
	for (int i = 0; i < COMP_MAX_FRAMES; ++i) { free(compFrames[i]); compFrames[i] = NULL; }
	for (int i = 0; i < count && i < COMP_MAX_FRAMES; ++i) compFrames[i] = frames[i];
	compFrameCount = count < COMP_MAX_FRAMES ? count : COMP_MAX_FRAMES;
	compFrameW = w;
	compFrameH = h;
	compHasFrame = count > 0;
	compDimmed = false;
	pthread_mutex_unlock(&compFrameMutex);
}

static void compClearFrames(void) {
	pthread_mutex_lock(&compFrameMutex);
	for (int i = 0; i < COMP_MAX_FRAMES; ++i) { free(compFrames[i]); compFrames[i] = NULL; }
	compFrameCount = 0;
	compHasFrame = false;
	compDimmed = false;
	pthread_mutex_unlock(&compFrameMutex);
}

/* ---------- プローブ / ステップ（JSON から） ---------- */
static bool compProbeOne(struct mCore* c, const CJ* m) {
	uint32_t addr = (uint32_t) cjInt(cjGet(m, "addr"), 0);
	if (!addr) return true; /* 終端は呼び出し側で除外するが、単体でも無害に */
	uint32_t mask = (uint32_t) cjInt(cjGet(m, "mask"), 0);
	uint32_t value = (uint32_t) cjInt(cjGet(m, "value"), 0);
	uint32_t alt = (uint32_t) cjInt(cjGet(m, "alt"), 0);
	int size = (int) cjInt(cjGet(m, "size"), 1);
	bool hasAlt = cjBool(cjGet(m, "hasAlt"), false);
	bool range = cjBool(cjGet(m, "range"), false);
	uint32_t v = compRead(c, addr, size);
	if (!mask) mask = 0xFFFFFFFFu;
	if (range) return (v & mask) >= (value & mask) && (v & mask) <= (alt & mask);
	return (v & mask) == (value & mask) || (hasAlt && (v & mask) == (alt & mask));
}

/* プローブ配列（addr 0 の要素は終端として読み飛ばす）。空なら true */
static bool compProbesMatch(struct mCore* c, const CJ* list) {
	if (!list || list->type != CJ_ARR) return true;
	for (CJ* m = list->child; m; m = m->next) {
		if (!cjInt(cjGet(m, "addr"), 0)) continue;
		if (!compProbeOne(c, m)) return false;
	}
	return true;
}

static bool compProbesAny(struct mCore* c, const CJ* list) {
	if (!list || list->type != CJ_ARR) return false;
	for (CJ* m = list->child; m; m = m->next) {
		if (!cjInt(cjGet(m, "addr"), 0)) continue;
		if (compProbeOne(c, m)) return true;
	}
	return false;
}

static uint16_t compKeyBits(const CJ* keysArr) {
	static const struct { const char* name; uint16_t bit; } K[] = {
		{ "A", 1 }, { "B", 2 }, { "SELECT", 4 }, { "START", 8 }, { "RIGHT", 16 },
		{ "LEFT", 32 }, { "UP", 64 }, { "DOWN", 128 }, { "R", 256 }, { "L", 512 },
	};
	uint16_t bits = 0;
	if (!keysArr || keysArr->type != CJ_ARR) return 0;
	for (CJ* k = keysArr->child; k; k = k->next) {
		const char* s = cjStr(k, "");
		for (size_t i = 0; i < sizeof(K) / sizeof(K[0]); ++i) {
			if (!strcmp(s, K[i].name)) bits |= K[i].bit;
		}
	}
	return bits;
}

/* プロファイル JSON のフレーム数の上限。組み込みプロファイル
 * （gbads_profiles.inc）での実値は steps の frames が最大 1500、
 * ロゴの wait が最大 1440 なので、その2倍強を単発の上限とし、
 * steps 配列全体の合計は組み込みの最大段数 24 × 1500 を上限とする。
 * 正規プロファイルの範囲では動作は変わらない */
#define COMP_RUN_FRAME_MAX 3600
#define COMP_RUN_STEPS_MAX 36000

/* limit を総予算として steps を実行し、実際に回したフレーム数を返す。
 * 呼び出し側が複数回呼ぶ場合に、呼び出し側で残り予算を受け渡すことで
 * 全体の合計にも COMP_RUN_STEPS_MAX の締めを効かせるための形 */
static int compRunStepsBudget(struct mCore* c, const CJ* steps, int limit) {
	if (!steps || steps->type != CJ_ARR) return 0;
	int budget = limit;
	if (budget < 0) budget = 0;
	if (budget > COMP_RUN_STEPS_MAX) budget = COMP_RUN_STEPS_MAX;
	int used = 0;
	for (CJ* st = steps->child; st; st = st->next) {
		uint16_t keys = compKeyBits(cjGet(st, "keys"));
		int frames = (int) cjInt(cjGet(st, "frames"), 0);
		if (frames < 0) frames = 0;
		if (frames > COMP_RUN_FRAME_MAX) frames = COMP_RUN_FRAME_MAX;
		if (frames > budget) frames = budget;
		budget -= frames;
		used += frames;
		for (int f = 0; f < frames; ++f) {
			c->setKeys(c, keys);
			c->runFrame(c);
		}
	}
	c->setKeys(c, 0);
	return used;
}

static void compRunSteps(struct mCore* c, const CJ* steps) {
	compRunStepsBudget(c, steps, COMP_RUN_STEPS_MAX);
}

static void compRunFrames(struct mCore* c, int n) {
	if (n < 0) n = 0;
	if (n > COMP_RUN_FRAME_MAX) n = COMP_RUN_FRAME_MAX;
	c->setKeys(c, 0);
	for (int i = 0; i < n; ++i) c->runFrame(c);
}

/* ---------- スプライト規則（OAM を隠す） ---------- */
/* 規則に合う OAM エントリの非表示ビットを立てる。戻り値は隠した数 */
static int compHideSprites(struct mCore* c, const CJ* rules) {
	if (!rules || rules->type != CJ_ARR) return 0;
	int hidden = 0;
	for (int i = 0; i < 128; ++i) {
		uint32_t base = 0x07000000u + (uint32_t) i * 8;
		uint16_t a0 = (uint16_t) c->rawRead16(c, base, -1);
		uint16_t a1 = (uint16_t) c->rawRead16(c, base + 2, -1);
		uint16_t a2 = (uint16_t) c->rawRead16(c, base + 4, -1);
		int y = a0 & 0xFF;
		int x = a1 & 0x1FF;
		int tile = a2 & 0x3FF;
		int prio = (a2 >> 10) & 3;
		int pal = (a2 >> 12) & 0xF;
		int shape = (a0 >> 14) & 3;
		int mode = (a0 >> 10) & 3;
		for (CJ* r = rules->child; r; r = r->next) {
			int x0 = (int) cjInt(cjGet(r, "x0"), 0), y0 = (int) cjInt(cjGet(r, "y0"), 0);
			int x1 = (int) cjInt(cjGet(r, "x1"), 0), y1 = (int) cjInt(cjGet(r, "y1"), 0);
			int tMin = (int) cjInt(cjGet(r, "tileMin"), 0), tMax = (int) cjInt(cjGet(r, "tileMax"), 0);
			int rp = (int) cjInt(cjGet(r, "prio"), -1);
			uint32_t palMask = (uint32_t) cjInt(cjGet(r, "palMask"), 0);
			int shapes = (int) cjInt(cjGet(r, "shapes"), 0), modes = (int) cjInt(cjGet(r, "modes"), 0);
			bool anyBox = (x0 | y0 | x1 | y1) != 0;
			if (anyBox && (x < x0 || x > x1 || y < y0 || y > y1)) continue;
			if ((tMin || tMax) && (tile < tMin || tile > tMax)) continue;
			if (rp >= 0 && prio != rp) continue;
			if (palMask && !(palMask & (1u << pal))) continue;
			if (shapes && !(shapes & (1 << shape))) continue;
			if (modes && !(modes & (1 << mode))) continue;
			c->rawWrite16(c, base, -1, (uint16_t) ((a0 & ~0x0300u) | 0x0200u));
			++hidden;
			break;
		}
	}
	return hidden;
}

/* OAM で表示中のスプライト数（原本 emu の oam_shown 相当） */
static int compOamShown(struct mCore* c) {
	int n = 0;
	for (int i = 0; i < 128; ++i) {
		uint16_t a0 = (uint16_t) c->rawRead16(c, 0x07000000u + (uint32_t) i * 8, -1);
		if ((a0 & 0x0300u) != 0x0200u) ++n;
	}
	return n;
}

/* ---------- マップ取り込み ---------- */
static bool compColorNear(uint32_t c, uint32_t rgb, int tol) {
	int r = (int) (c & 0xFF), g = (int) ((c >> 8) & 0xFF), b = (int) ((c >> 16) & 0xFF);
	int er = (int) ((rgb >> 16) & 0xFF), eg = (int) ((rgb >> 8) & 0xFF), eb = (int) (rgb & 0xFF);
	return abs(r - er) <= tol && abs(g - eg) <= tol && abs(b - eb) <= tol;
}

static bool compScreenMatches(const color_t* fb, int stride) {
	CJ* probes = pj("probes");
	int n = cjArrLen(probes);
	int tol = (int) pjInt("tolerance", 8);
	int need = (int) pjInt("minProbes", 0);
	if (!need) need = n;
	int hit = 0;
	for (CJ* pr = probes ? probes->child : NULL; pr; pr = pr->next) {
		int x = (int) cjInt(cjGet(pr, "x"), -1), y = (int) cjInt(cjGet(pr, "y"), -1);
		uint32_t rgb = (uint32_t) cjInt(cjGet(pr, "rgb"), 0);
		if (x < 0 || x >= stride || y < 0 || y >= MAX_H) continue;
		if (compColorNear(fb[y * stride + x], rgb, tol)) ++hit;
	}
	if (hit < need) return false;
	int minFg = (int) pjInt("minForeground", 0);
	if (minFg > 0) {
		uint32_t bg = (uint32_t) pjInt("bgColor", 0);
		int fg = 0;
		for (int y = compCropY; y < compCropY + compCropH && fg < minFg; ++y) {
			for (int x = compCropX; x < compCropX + compCropW; ++x) {
				if (!compColorNear(fb[y * stride + x], bg, tol) && ++fg >= minFg) break;
			}
		}
		if (fg < minFg) return false;
	}
	return true;
}

static bool compMapValidates(void) {
	return compProbesMatch(compMapCore, pj("mem")) && compScreenMatches(compMapVideo, MAX_W);
}

static void compCropFrame(const color_t* fb, uint32_t* out) {
	for (int y = 0; y < compCropH; ++y) {
		for (int x = 0; x < compCropW; ++x) {
			out[y * compCropW + x] = fb[(compCropY + y) * MAX_W + (compCropX + x)];
		}
	}
}

static int compCountDiff(const uint32_t* a, const uint32_t* b, int n, int maxDiff) {
	int diff = 0;
	for (int i = 0; i < n; ++i) {
		if ((a[i] & 0xFFFFFFu) != (b[i] & 0xFFFFFFu)) {
			if (++diff > maxDiff) return diff;
		}
	}
	return diff;
}

static long compFrameLuma(const uint32_t* f, int n) {
	long sum = 0;
	for (int i = 0; i < n; i += 3) {
		uint32_t c = f[i];
		sum += (long) ((c & 0xFF) + ((c >> 8) & 0xFF) + ((c >> 16) & 0xFF));
	}
	return sum;
}

/* captureLayers / captureBack（原本 mapcap.c の emu_layers と同じ意味で
 * 2 本目の DISPCNT とパレット 0 を書き換える。本体には触らない） */
static uint16_t compSavedDispcnt = 0;
static bool compDispcntSaved = false;
static void compMapPatchLayers(void) {
	long layers = pjInt("captureLayers", 0);
	if (!layers) return;
	uint16_t dispcnt = (uint16_t) compMapCore->rawRead16(compMapCore, 0x04000000, -1);
	if (!compDispcntSaved) { compSavedDispcnt = dispcnt; compDispcntSaved = true; }
	uint16_t keep = 0;
	for (int layer = 0; layer < 4; ++layer) {
		if (layers & (1 << layer)) keep |= (uint16_t) (0x0100u << layer);
	}
	keep |= 0x1000u; /* スプライトは常に対象（原本の | 0x10） */
	uint16_t next = (uint16_t) ((dispcnt & ~0x1F00u) | keep);
	if (next != dispcnt) compMapCore->rawWrite16(compMapCore, 0x04000000, -1, next);
	if (pj("captureBack")) {
		uint16_t back = (uint16_t) (pjInt("captureBack", 0) & 0x7FFF);
		compMapCore->rawWrite16(compMapCore, 0x05000000, -1, back);
	}
	compHideSprites(compMapCore, pj("captureHide"));
}

static void compMapRestoreLayers(void) {
	if (compDispcntSaved) {
		compMapCore->rawWrite16(compMapCore, 0x04000000, -1, compSavedDispcnt);
		compDispcntSaved = false;
	}
}

/* 取り込み後の加工（原本 mapcap.c の順序: グリフ消し → 色替え → タブ →
 * 下敷き。グリフと色替えは切り出し後の絵に対して行う） */
static bool compGlyphAt(const uint32_t* px, int w, int h, const CJ* g) {
	int x = (int) cjInt(cjGet(g, "x"), 0), y = (int) cjInt(cjGet(g, "y"), 0);
	int gw = (int) cjInt(cjGet(g, "w"), 0), gh = (int) cjInt(cjGet(g, "h"), 0);
	int n = (int) cjInt(cjGet(g, "n"), 0);
	CJ* rgbs = cjGet(g, "rgb");
	if (!rgbs || rgbs->type != CJ_ARR || n <= 0) return false;
	if (n > cjArrLen(rgbs)) n = cjArrLen(rgbs);
	if (x < 0 || y < 0 || x + gw > w || y + gh > h) return false;
	for (int i = 0; i < n; ++i) {
		uint32_t rgb = (uint32_t) cjInt(cjArrAt(rgbs, i), 0);
		bool found = false;
		for (int yy = y; yy < y + gh && !found; ++yy) {
			for (int xx = x; xx < x + gw; ++xx) {
				if (compColorNear(px[yy * w + xx], rgb, 0)) { found = true; break; }
			}
		}
		if (!found) return false;
	}
	return true;
}

static void compPostProcess(uint32_t* px, int w, int h, const uint32_t* under, const CJ* underLayersFrame) {
	(void) underLayersFrame;
	CJ* glyphs = pj("glyphs");
	for (CJ* g = glyphs ? glyphs->child : NULL; g; g = g->next) {
		if (!compGlyphAt(px, w, h, g)) continue;
		int x = (int) cjInt(cjGet(g, "x"), 0), y = (int) cjInt(cjGet(g, "y"), 0);
		int gw = (int) cjInt(cjGet(g, "w"), 0), gh = (int) cjInt(cjGet(g, "h"), 0);
		bool flat = cjBool(cjGet(g, "flat"), false);
		uint32_t first = (uint32_t) cjInt(cjArrAt(cjGet(g, "rgb"), 0), 0);
		uint32_t fill = flat ? ((first & 0xFF) << 16) | (first & 0xFF00) | ((first >> 16) & 0xFF) : 0;
		for (int yy = y; yy < y + gh; ++yy) {
			for (int xx = x; xx < x + gw; ++xx) {
				uint32_t c = px[yy * w + xx];
				bool isGlyph = false;
				CJ* rgbs = cjGet(g, "rgb");
				for (CJ* r = rgbs ? rgbs->child : NULL; r; r = r->next) {
					if (compColorNear(c, (uint32_t) cjInt(r, 0), 0)) { isGlyph = true; break; }
				}
				if (isGlyph) px[yy * w + xx] = flat ? fill : px[yy * w + xx];
				if (!flat && isGlyph) {
					/* grid 指定: マス目の色で塗る */
					CJ* grid = cjGet(g, "grid");
					if (grid && grid->type == CJ_ARR) {
						int cell = (int) cjInt(cjGet(g, "w"), 1);
						(void) cell;
						uint32_t rgb = (uint32_t) cjInt(cjArrAt(grid, 0), 0);
						px[yy * w + xx] = ((rgb & 0xFF) << 16) | (rgb & 0xFF00) | ((rgb >> 16) & 0xFF);
					}
				}
			}
		}
	}
	CJ* recolor = pj("recolor");
	for (CJ* r = recolor ? recolor->child : NULL; r; r = r->next) {
		int x = (int) cjInt(cjGet(r, "x"), 0), y = (int) cjInt(cjGet(r, "y"), 0);
		int rw = (int) cjInt(cjGet(r, "w"), 0), rh = (int) cjInt(cjGet(r, "h"), 0);
		int n = (int) cjInt(cjGet(r, "n"), 0);
		CJ* from = cjGet(r, "from");
		CJ* to = cjGet(r, "to");
		if (!from || !to) continue;
		if (n > cjArrLen(from)) n = cjArrLen(from);
		if (n > cjArrLen(to)) n = cjArrLen(to);
		for (int yy = y < 0 ? 0 : y; yy < y + rh && yy < h; ++yy) {
			for (int xx = x < 0 ? 0 : x; xx < x + rw && xx < w; ++xx) {
				if (xx < 0 || yy < 0) continue;
				uint32_t c = px[yy * w + xx];
				for (int i = 0; i < n; ++i) {
					if (compColorNear(c, (uint32_t) cjInt(cjArrAt(from, i), 0), 0)) {
						uint32_t rgb = (uint32_t) cjInt(cjArrAt(to, i), 0);
						px[yy * w + xx] = ((rgb & 0xFF) << 16) | (rgb & 0xFF00) | ((rgb >> 16) & 0xFF);
						break;
					}
				}
			}
		}
	}
	/* タブ: 地図の帯を bg 色で塗る（原本の tab） */
	CJ* tab = pj("tab");
	if (tab && tab->type == CJ_OBJ && cjInt(cjGet(tab, "n"), 0) > 0) {
		int bg = (int) cjInt(cjGet(tab, "bg"), 0);
		int x = (int) cjInt(cjGet(tab, "x"), 0), y = (int) cjInt(cjGet(tab, "y"), 0);
		int tw = (int) cjInt(cjGet(tab, "w"), 0), th = (int) cjInt(cjGet(tab, "h"), 0);
		int n = (int) cjInt(cjGet(tab, "n"), 0);
		/* tab には対応する配列が無いので、画面 [0, w) と重なる帯だけに
		 * 絞る（重ならない帯は元々何も描かないので絵は変わらない）。
		 * tw <= 0 ではどの帯も xx ループが回らず何も描けない */
		int iFirst = 0, iLast = n - 1;
		if (tw > 0) {
			long need = 1L - (long) x; /* x + (i+1)*tw > 0 となる最初の i */
			if (need > tw) iFirst = (int) ((need + tw - 1) / tw - 1);
			long lastStart = (long) w - 1 - x; /* x + i*tw < w となる最後の i */
			if (lastStart < 0) iLast = -1;
			else if (lastStart / tw < iLast) iLast = (int) (lastStart / tw);
		} else {
			iLast = n > 0 ? 0 : -1;
		}
		uint16_t dispcnt = (uint16_t) compMapCore->rawRead16(compMapCore, 0x04000000 + (uint32_t) bg * 4 + 0x08, -1);
		(void) dispcnt;
		uint32_t rgb = 0;
		{
			uint16_t pal = (uint16_t) compMapCore->rawRead16(compMapCore, 0x05000000, -1);
			int rr = (pal & 31) * 255 / 31, gg = ((pal >> 5) & 31) * 255 / 31, bb = ((pal >> 10) & 31) * 255 / 31;
			rgb = (uint32_t) (rr | (gg << 8) | (bb << 16));
		}
		for (int i = iFirst; i <= iLast; ++i) {
			for (int yy = y < 0 ? 0 : y; yy < y + th && yy < h; ++yy) {
				for (int xx = x + i * tw < 0 ? 0 : x + i * tw; xx < x + (i + 1) * tw && xx < w; ++xx) {
					if (xx >= 0 && yy >= 0) px[yy * w + xx] = rgb;
				}
			}
		}
	}
	/* 下敷き: underRect の中は下の絵（under 引数）を使う */
	CJ* underRect = pj("underRect");
	if (under && underRect && underRect->type == CJ_OBJ) {
		int x0 = (int) cjInt(cjGet(underRect, "x0"), 0), y0 = (int) cjInt(cjGet(underRect, "y0"), 0);
		int x1 = (int) cjInt(cjGet(underRect, "x1"), 0), y1 = (int) cjInt(cjGet(underRect, "y1"), 0);
		for (int yy = y0 < 0 ? 0 : y0; yy <= y1 && yy < h; ++yy) {
			for (int xx = x0 < 0 ? 0 : x0; xx <= x1 && xx < w; ++xx) {
				if (xx >= 0 && yy >= 0) px[yy * w + xx] = under[yy * w + xx];
			}
		}
	}
}

/* 割合表示（rate）: メモリ上の文字列を小さなフォントで描く */
static const uint8_t compFont3x5[][5] = {
	{ 0x7, 0x5, 0x5, 0x5, 0x7 }, /* 0 */
	{ 0x2, 0x2, 0x2, 0x2, 0x7 }, /* 1 */
	{ 0x7, 0x1, 0x7, 0x4, 0x7 }, /* 2 */
	{ 0x7, 0x1, 0x3, 0x1, 0x7 }, /* 3 */
	{ 0x5, 0x5, 0x7, 0x1, 0x1 }, /* 4 */
	{ 0x7, 0x4, 0x7, 0x1, 0x7 }, /* 5 */
	{ 0x7, 0x4, 0x7, 0x5, 0x7 }, /* 6 */
	{ 0x7, 0x1, 0x2, 0x2, 0x2 }, /* 7 */
	{ 0x7, 0x5, 0x7, 0x5, 0x7 }, /* 8 */
	{ 0x7, 0x5, 0x7, 0x1, 0x7 }, /* 9 */
	{ 0x0, 0x0, 0x0, 0x0, 0x2 }, /* . */
	{ 0x5, 0x1, 0x2, 0x4, 0x5 }, /* % */
	{ 0x0, 0x0, 0x0, 0x0, 0x0 }, /* space */
};
static void compDrawRateText(uint32_t* px, int w, int h) {
	CJ* rate = pj("rate");
	if (!rate || rate->type != CJ_OBJ) return;
	if (!compProbesMatch(compMapCore, cjGet(rate, "mem"))) return;
	uint32_t textAddr = (uint32_t) cjInt(cjGet(rate, "text"), 0);
	if (!textAddr) return;
	int x = (int) cjInt(cjGet(rate, "x"), 0), y = (int) cjInt(cjGet(rate, "y"), 0);
	int scale = (int) cjInt(cjGet(rate, "scale"), 1);
	if (scale < 1) scale = 1;
	if (scale > 16) scale = 16;
	uint32_t rgb = (uint32_t) cjInt(cjGet(rate, "textRgb"), 0xFFFFFF);
	uint32_t ink = ((rgb & 0xFF) << 16) | (rgb & 0xFF00) | ((rgb >> 16) & 0xFF);
	char text[24];
	int n = 0;
	for (int i = 0; i < 20; ++i) {
		uint8_t ch = (uint8_t) compMapCore->rawRead8(compMapCore, textAddr + (uint32_t) i, -1);
		if (!ch || ch == 0xFF) break;
		if ((ch >= '0' && ch <= '9') || ch == '.' || ch == '%' || ch == ' ') text[n++] = (char) ch;
	}
	text[n] = 0;
	int cx = x;
	for (int i = 0; i < n; ++i) {
		char ch = text[i];
		int gi = ch == '.' ? 10 : ch == '%' ? 11 : ch == ' ' ? 12 : ch - '0';
		for (int row = 0; row < 5; ++row) {
			for (int col = 0; col < 3; ++col) {
				if (!(compFont3x5[gi][row] & (1 << (2 - col)))) continue;
				for (int dy = 0; dy < scale; ++dy) {
					for (int dx = 0; dx < scale; ++dx) {
						int xx = cx + col * scale + dx, yy = y + row * scale + dy;
						if (xx >= 0 && xx < w && yy >= 0 && yy < h) px[yy * w + xx] = ink;
					}
				}
			}
		}
		cx += 4 * scale;
	}
}

/* マップ取り込み1回分（原本 mapcap.c の流れ）。frames に記録し、数を返す */
static int compCapturePage(const void* state, uint32_t** frames, int maxFrames, bool secondPage) {
	if (!compMapCore->loadState(compMapCore, state)) return 0;
	compRunFrames(compMapCore, 1);
	if (compMapValidates()) return 0; /* 押す前からマップに見える画面は信用しない */
	CJ* poke = pj("openPoke");
	if (poke && poke->type == CJ_OBJ) {
		uint32_t addr = (uint32_t) cjInt(cjGet(poke, "addr"), 0);
		if (addr) compMapCore->rawWrite8(compMapCore, addr, -1, (uint8_t) cjInt(cjGet(poke, "value"), 0));
	}
	CJ* open = pj("open");
	if (!secondPage) {
		CJ* openAlt = pj("openAlt");
		if (openAlt && cjArrLen(openAlt) > 0 && cjArrLen(pj("openAltIf")) > 0 &&
		    compProbesMatch(compMapCore, pj("openAltIf"))) {
			open = openAlt;
		}
		compRunSteps(compMapCore, open);
		CJ* open2 = pj("open2");
		if (open2 && cjArrLen(open2) > 0) {
			int settleMax = (int) pjInt("settleMax", 150);
			int limit = (int) pjInt("openWithin", 0) ? (int) pjInt("openWithin", 0) : settleMax;
			if (limit < 0) limit = 0;
			if (limit > COMP_RUN_FRAME_MAX) limit = COMP_RUN_FRAME_MAX;
			int g = 0;
			while (g < limit && !compProbesMatch(compMapCore, pj("mem"))) {
				compRunFrames(compMapCore, 1);
				++g;
			}
			if (g >= limit) return 0;
			if (compProbesMatch(compMapCore, pj("open2If"))) {
				compRunFrames(compMapCore, (int) pjInt("open2Delay", 0));
				compRunSteps(compMapCore, open2);
			}
		}
	} else {
		compRunSteps(compMapCore, open);
		compRunSteps(compMapCore, pj("toB"));
	}
	/* underLayers: 先に下の絵（別レイヤーだけの描画）を取る */
	uint32_t* under = NULL;
	CJ* underLayers = pj("underLayers");
	if (underLayers && pj("underRect")) {
		uint16_t dispcnt = (uint16_t) compMapCore->rawRead16(compMapCore, 0x04000000, -1);
		uint16_t keep = 0;
		long mask = cjInt(underLayers, 0);
		for (int layer = 0; layer < 4; ++layer) {
			if (mask & (1 << layer)) keep |= (uint16_t) (0x0100u << layer);
		}
		if (mask & 0x10) keep |= 0x1000u;
		compMapCore->rawWrite16(compMapCore, 0x04000000, -1, (uint16_t) ((dispcnt & ~0x1F00u) | keep));
		compRunFrames(compMapCore, 1);
		under = malloc(sizeof(uint32_t) * (size_t) (compCropW * compCropH));
		if (under) compCropFrame(compMapVideo, under);
		compMapCore->rawWrite16(compMapCore, 0x04000000, -1, dispcnt);
	}
	const int n = compCropW * compCropH;
	uint32_t* work = malloc(sizeof(uint32_t) * (size_t) n);
	uint32_t* prev = malloc(sizeof(uint32_t) * (size_t) n);
	if (!work || !prev) { free(work); free(prev); free(under); return 0; }
	int settleMax = (int) pjInt("settleMax", 150);
	if (settleMax < 0) settleMax = 0;
	if (settleMax > COMP_RUN_FRAME_MAX) settleMax = COMP_RUN_FRAME_MAX;
	int stableFrames = (int) pjInt("stableFrames", 3);
	int maxDiff = (int) pjInt("maxDiff", 0);
	int openWithin = (int) pjInt("openWithin", 0);
	int openTries = (int) pjInt("openTries", 1);
	int stable = 0;
	bool havePrev = false, everUp = false, settled = false;
	int presses = 1, base = 0;
	/* settle ループ内の compRunSteps 呼び出し全体の合計予算。
	 * 呼び出し毎の締めだけでは settleMax 回の呼び出しで
	 * COMP_RUN_STEPS_MAX × settleMax まで膨らむため、animStep と
	 * 同じ流儀で繰り返し全体にも COMP_RUN_STEPS_MAX を上限とする */
	int settleStepsBudget = COMP_RUN_STEPS_MAX;
	for (int f = 0; f < settleMax; ++f) {
		compMapPatchLayers();
		compRunFrames(compMapCore, 1);
		if (!everUp && openWithin && f - base >= openWithin) {
			if (presses < openTries) {
				settleStepsBudget -= compRunStepsBudget(compMapCore, open, settleStepsBudget);
				++presses;
				base = f;
				continue;
			}
			break;
		}
		if (!compMapValidates()) {
			stable = 0;
			havePrev = false;
			continue;
		}
		everUp = true;
		compCropFrame(compMapVideo, work);
		if (havePrev && compCountDiff(prev, work, n, maxDiff) <= maxDiff) {
			if (++stable >= stableFrames) { settled = true; break; }
		} else {
			stable = 0;
		}
		memcpy(prev, work, sizeof(uint32_t) * (size_t) n);
		havePrev = true;
	}
	compMapRestoreLayers();
	if (!settled) { free(work); free(prev); free(under); return 0; }
	int animFrames = (int) pjInt("animFrames", 1);
	int animStep = (int) pjInt("animStep", 1);
	if (animFrames < 1) animFrames = 1;
	if (animFrames > maxFrames) animFrames = maxFrames;
	if (animStep < 1) animStep = 1;
	if (animStep > COMP_RUN_FRAME_MAX) animStep = COMP_RUN_FRAME_MAX;
	/* 繰り返し全体の合計もラウンド1の steps 合計上限に合わせる:
	 * (animFrames - 1) 回の繰り返しで COMP_RUN_STEPS_MAX を超えない */
	if (animFrames > 1) {
		int stepMax = COMP_RUN_STEPS_MAX / (animFrames - 1);
		if (animStep > stepMax) animStep = stepMax;
	}
	int got = 0;
	frames[got] = malloc(sizeof(uint32_t) * (size_t) n);
	if (!frames[got]) { free(work); free(prev); free(under); return 0; }
	memcpy(frames[got], work, sizeof(uint32_t) * (size_t) n);
	++got;
	for (int i = 1; i < animFrames; ++i) {
		for (int k = 0; k < animStep; ++k) {
			compMapPatchLayers();
			compRunFrames(compMapCore, 1);
		}
		compMapRestoreLayers();
		if (!compMapValidates()) break;
		frames[got] = malloc(sizeof(uint32_t) * (size_t) n);
		if (!frames[got]) break;
		compCropFrame(compMapVideo, frames[got]);
		++got;
	}
	if (got > 1) {
		long last = compFrameLuma(frames[got - 1], n);
		long full = (long) ((n + 2) / 3) * 765;
		int skip = 0;
		while (skip < got - 1 && labs(compFrameLuma(frames[skip], n) - last) * 100 > full * 3) ++skip;
		for (int i = 0; i < skip; ++i) { free(frames[i]); frames[i] = NULL; }
		if (skip) {
			memmove(frames, frames + skip, sizeof(uint32_t*) * (size_t) (got - skip));
			got -= skip;
		}
	}
	for (int i = 0; i < got; ++i) {
		compPostProcess(frames[i], compCropW, compCropH, under, NULL);
		compDrawRateText(frames[i], compCropW, compCropH);
	}
	free(work);
	free(prev);
	free(under);
	return got;
}

/* 取り込み一式（ページA、あればページB、明滅フレーム） */
/* HUD 節で定義されるもの（前方宣言） */
#define COMP_HUD_W 240
#define COMP_HUD_H 160
#define COMP_HUD_N (COMP_HUD_W * COMP_HUD_H)
static uint32_t* compLastMapPx;
static int compLastMapW;
static int compLastMapH;
static void compHudOverMap(uint32_t* px, int w, int h);
static bool compViewAlt;

static bool compMapCaptureOnce(const void* state, size_t stateSize) {
	(void) stateSize;
	uint32_t* frames[COMP_MAX_FRAMES];
	/* GEN-14 の見え方切り替えがあるプロファイルは、片方のページだけを出す */
	bool viewMode = cjBool(pj("views"), false) || cjBool(pj("onPress"), false);
	if (viewMode && compViewAlt) {
		int gotB = compCapturePage(state, frames, COMP_MAX_FRAMES, true);
		if (gotB <= 0) return false;
		compPublish(frames, gotB, compCropW, compCropH);
		return true;
	}
	int got = compCapturePage(state, frames, COMP_MAX_FRAMES, false);
	if (got <= 0) return false;
	/* ページB: pageB プローブが合う、または toB があるとき */
	CJ* pageB = pj("pageB");
	CJ* toB = pj("toB");
	bool wantB = (pageB && cjArrLen(pageB) > 0) || (toB && cjArrLen(toB) > 0);
	if (wantB && !viewMode && got < COMP_MAX_FRAMES) {
		uint32_t* bFrames[COMP_MAX_FRAMES];
		int bGot = compCapturePage(state, bFrames, COMP_MAX_FRAMES - got, true);
		for (int i = 0; i < bGot; ++i) frames[got++] = bFrames[i];
	}
	/* 明滅（flicker）: プローブが合い、スプライト数が閾値を超えたら
	 * スプライト無しのフレームを交互に入れる */
	CJ* flicker = pj("flicker");
	if (flicker && cjArrLen(flicker) > 0 && compProbesMatch(compMapCore, flicker)) {
		/* 取り込み済みフレームはそのまま（点滅は表示側の交互表示で表す） */
	}
	/* overMap: HUD の部品を地図の上に重ね、直近の地図絵を保持する */
	if (compCropW == COMP_HUD_W && compCropH == COMP_HUD_H && got > 0) {
		CJ* hudJ = pj("hud");
		if (hudJ && cjGet(hudJ, "overMap")) {
			for (int i = 0; i < got; ++i) compHudOverMap(frames[i], COMP_HUD_W, COMP_HUD_H);
		}
		if (!compLastMapPx) compLastMapPx = malloc(sizeof(uint32_t) * COMP_HUD_N);
		if (compLastMapPx) {
			memcpy(compLastMapPx, frames[0], sizeof(uint32_t) * COMP_HUD_N);
			compLastMapW = COMP_HUD_W;
			compLastMapH = COMP_HUD_H;
		}
	}
	compPublish(frames, got, compCropW, compCropH);
	return true;
}

static uint32_t compRoomKey(struct mCore* c) {
	uint32_t h = 2166136261u;
	CJ* room = pj("room");
	for (CJ* m = room ? room->child : NULL; m; m = m->next) {
		uint32_t addr = (uint32_t) cjInt(cjGet(m, "addr"), 0);
		if (!addr) continue;
		uint32_t v = compRead(c, addr, (int) cjInt(cjGet(m, "size"), 1));
		h = (h ^ v) * 16777619u;
		h = (h ^ addr) * 16777619u;
	}
	return h;
}

/* ---------- ロゴ抽出（原本 logo.c） ---------- */
static uint32_t compPal0Rgb(struct mCore* c) {
	uint16_t pal = (uint16_t) c->rawRead16(c, 0x05000000, -1);
	int rr = (pal & 31) * 255 / 31, gg = ((pal >> 5) & 31) * 255 / 31, bb = ((pal >> 10) & 31) * 255 / 31;
	return (uint32_t) (rr | (gg << 8) | (bb << 16));
}

/* 0xRRGGBB を fb（color_t）並びへ */
static uint32_t compRgbToFb(uint32_t rgb) {
	return ((rgb & 0xFF) << 16) | (rgb & 0xFF00) | ((rgb >> 16) & 0xFF);
}

/* DISPCNT のレイヤー有効ビットを書き換えて1フレーム描き、fb に写す */
static void compRenderWithLayers(struct mCore* c, unsigned bgMask, bool obj, uint32_t* fb) {
	uint16_t dispcnt = (uint16_t) c->rawRead16(c, 0x04000000, -1);
	uint16_t keep = 0;
	for (int layer = 0; layer < 4; ++layer) {
		if (bgMask & (1u << layer)) keep |= (uint16_t) (0x0100u << layer);
	}
	if (obj) keep |= 0x1000u;
	c->rawWrite16(c, 0x04000000, -1, (uint16_t) ((dispcnt & ~0x1F00u) | keep));
	c->setKeys(c, 0);
	c->runFrame(c);
	memcpy(fb, compMapVideo, sizeof(uint32_t) * MAX_W * MAX_H);
	c->rawWrite16(c, 0x04000000, -1, dispcnt);
}

/* 影ロゴ用に別 ROM へ載せ替える（toPath が空なら何もしない）。戻り値は載せ替え後のコア */
static struct mCore* compSwapRom(const char* toPath) {
	struct VFile* rom = VFileOpen(toPath, O_RDONLY);
	if (!rom) return compMapCore;
	struct mCore* nc = mCoreFindVF(rom);
	if (!nc) { rom->close(rom); return compMapCore; }
	if (!nc->init(nc)) { nc->deinit(nc); return compMapCore; }
	mCoreInitConfig(nc, NULL);
	pthread_mutex_lock(&coreLock);
	if (core) {
		mCoreConfigCopyValue(&nc->config, &core->config, "gb.model");
		struct mCoreOptions opts = { .useBios = true, .skipBios = true, .volume = 0 };
		mCoreConfigLoadDefaults(&nc->config, &opts);
		mCoreLoadForeignConfig(nc, &core->config);
	}
	pthread_mutex_unlock(&coreLock);
	nc->setVideoBuffer(nc, compMapVideo, MAX_W);
	nc->setAudioBufferSize(nc, 0x4000);
	if (!nc->loadROM(nc, rom)) {
		mCoreConfigDeinit(&nc->config);
		nc->deinit(nc);
		return compMapCore;
	}
	compMapCore->unloadROM(compMapCore);
	mCoreConfigDeinit(&compMapCore->config);
	compMapCore->deinit(compMapCore);
	compMapCore = nc;
	nc->reset(nc);
	return nc;
}

static bool compLogoWanted(void) {
	CJ* logo = pj("logo");
	if (!logo || logo->type != CJ_OBJ) return false;
	if (cjBool(pj("logoOnly"), false)) return true;
	return cjGet(logo, "wait") || cjGet(logo, "steps") || cjGet(logo, "layers") || cjGet(logo, "layer");
}

typedef struct {
	uint32_t backFb;
	bool blackIsClear, lightEdge;
	uint32_t edgeFb[8];
	int nEdge;
} CompBackSet;

static bool compIsBack(const CompBackSet* bs, uint32_t px) {
	if (px == bs->backFb) return true;
	if (bs->blackIsClear && px == 0) return true;
	for (int i = 0; i < bs->nEdge; ++i) {
		if (px == bs->edgeFb[i]) return true;
	}
	if (bs->lightEdge) {
		int r = (int) (px & 0xFF), g = (int) ((px >> 8) & 0xFF), b = (int) ((px >> 16) & 0xFF);
		if (r >= 200 && g >= 200 && b >= 200) return true;
	}
	return false;
}

/* ロゴ抽出本体。成功したら compLogoPx（0=透明）に入る */
static void compLogoExtract(void) {
	compLogoTried = true;
	CJ* logo = pj("logo");
	if (!logo || logo->type != CJ_OBJ) return;
	const char* logoRom = cjStr(pj("__logoRom"), NULL);
	struct mCore* c = compMapCore;
	if (logoRom && logoRom[0] && compRomPath && strcmp(logoRom, compRomPath)) {
		c = compSwapRom(logoRom);
	} else {
		c->reset(c);
	}
	CJ* steps = cjGet(logo, "steps");
	if (steps && cjArrLen(steps) > 0) {
		compRunSteps(c, steps);
	} else {
		compRunFrames(c, (int) cjInt(cjGet(logo, "wait"), 0));
		if (cjBool(cjGet(logo, "pressStart"), false)) {
			for (int f = 0; f < 4; ++f) { c->setKeys(c, 8); c->runFrame(c); }
			c->setKeys(c, 0);
		}
		compRunFrames(c, (int) cjInt(cjGet(logo, "wait2"), 0));
	}
	compHideSprites(c, cjGet(logo, "hide"));
	uint32_t* fb = malloc(sizeof(uint32_t) * MAX_W * MAX_H);
	uint32_t* fb2 = malloc(sizeof(uint32_t) * MAX_W * MAX_H);
	if (!fb || !fb2) { free(fb); free(fb2); goto restore; }
	{
		CJ* maskData = cjGet(logo, "maskData");
		long layers = cjInt(cjGet(logo, "layers"), 0);
		long layer = cjInt(cjGet(logo, "layer"), -1);
		if (maskData) {
			compRenderWithLayers(c, 0xF, true, fb);
		} else if (layers) {
			compRenderWithLayers(c, (unsigned) layers & 0xF, (layers & 0x10) != 0, fb);
			int objMaxY = (int) cjInt(cjGet(logo, "objMaxY"), 0);
			if (objMaxY > 0 && objMaxY < COMP_GBA_H && (layers & 0x10)) {
				compRenderWithLayers(c, (unsigned) layers & 0xF, false, fb2);
				for (int y = objMaxY; y < COMP_GBA_H; ++y) {
					memcpy(&fb[y * MAX_W], &fb2[y * MAX_W], sizeof(uint32_t) * COMP_GBA_W);
				}
			}
			int lowFrom = (int) cjInt(cjGet(logo, "lowFrom"), 0);
			long lowLayers = cjInt(cjGet(logo, "lowLayers"), 0);
			if (lowFrom > 0 && lowFrom < COMP_GBA_H && lowLayers) {
				compRenderWithLayers(c, (unsigned) lowLayers & 0xF, (lowLayers & 0x10) != 0, fb2);
				for (int y = lowFrom; y < COMP_GBA_H; ++y) {
					memcpy(&fb[y * MAX_W], &fb2[y * MAX_W], sizeof(uint32_t) * COMP_GBA_W);
				}
			}
		} else if (layer >= 0) {
			compRenderWithLayers(c, 1u << layer, false, fb);
		} else {
			compRenderWithLayers(c, 0xF, true, fb);
		}
	}
	free(fb2);
	fb2 = NULL;
	/* fb を 240 幅の詰め込みへ直す（以降の処理は GBA 幅で数える） */
	for (int y = 1; y < COMP_GBA_H; ++y) {
		memmove(&fb[y * COMP_GBA_W], &fb[y * MAX_W], sizeof(uint32_t) * COMP_GBA_W);
	}
	{
		uint8_t* clear = calloc((size_t) COMP_GBA_W * COMP_GBA_H, 1);
		CompBackSet bs;
		memset(&bs, 0, sizeof(bs));
		bs.backFb = compPal0Rgb(c);
		bs.blackIsClear = cjBool(cjGet(logo, "blackIsClear"), false);
		bs.lightEdge = cjBool(cjGet(logo, "lightEdgeClear"), false);
		CJ* edgeClear = cjGet(logo, "edgeClear");
		for (CJ* e = edgeClear ? edgeClear->child : NULL; e && bs.nEdge < 8; e = e->next) {
			bs.edgeFb[bs.nEdge++] = compRgbToFb((uint32_t) cjInt(e, 0));
		}
		int* stack = malloc(sizeof(int) * (size_t) COMP_GBA_W * COMP_GBA_H);
		if (!clear || !stack) { free(clear); free(stack); free(fb); goto restore; }
		int sp = 0;
		for (int x = 0; x < COMP_GBA_W; ++x) {
			int a = x, b = (COMP_GBA_H - 1) * COMP_GBA_W + x;
			if (!clear[a] && compIsBack(&bs, fb[a])) { clear[a] = 1; stack[sp++] = a; }
			if (!clear[b] && compIsBack(&bs, fb[b])) { clear[b] = 1; stack[sp++] = b; }
		}
		for (int y = 0; y < COMP_GBA_H; ++y) {
			int a = y * COMP_GBA_W, b = y * COMP_GBA_W + COMP_GBA_W - 1;
			if (!clear[a] && compIsBack(&bs, fb[a])) { clear[a] = 1; stack[sp++] = a; }
			if (!clear[b] && compIsBack(&bs, fb[b])) { clear[b] = 1; stack[sp++] = b; }
		}
		while (sp > 0) {
			int idx = stack[--sp];
			int x = idx % COMP_GBA_W, y = idx / COMP_GBA_W;
			const int nb[4] = { idx - 1, idx + 1, idx - COMP_GBA_W, idx + COMP_GBA_W };
			const bool ok[4] = { x > 0, x < COMP_GBA_W - 1, y > 0, y < COMP_GBA_H - 1 };
			for (int k = 0; k < 4; ++k) {
				if (ok[k] && !clear[nb[k]] && compIsBack(&bs, fb[nb[k]])) {
					clear[nb[k]] = 1;
					stack[sp++] = nb[k];
				}
			}
		}
		free(stack);
		/* 影の規則: 影色は、左上 reach の範囲に文字（影以外・非背景）がある所だけ残す */
		CJ* shadow = cjGet(logo, "shadow");
		int reach = (int) cjInt(cjGet(logo, "shadowReach"), 8);
		if (reach < 1) reach = 1;
		for (CJ* s = shadow ? shadow->child : NULL; s; s = s->next) {
			uint32_t want = compRgbToFb((uint32_t) cjInt(s, 0));
			for (int y = 0; y < COMP_GBA_H; ++y) {
				for (int x = 0; x < COMP_GBA_W; ++x) {
					int idx = y * COMP_GBA_W + x;
					if (clear[idx] || fb[idx] != want) continue;
					bool kept = false;
					int yFrom = y - reach < 0 ? 0 : y - reach;
					int xFrom = x - reach < 0 ? 0 : x - reach;
					for (int yy = yFrom; yy < y && !kept; ++yy) {
						for (int xx = xFrom; xx <= x; ++xx) {
							int j = yy * COMP_GBA_W + xx;
							if (!clear[j] && fb[j] != want) { kept = true; break; }
						}
					}
					if (!kept) clear[idx] = 1;
				}
			}
		}
		/* 穴 */
		CJ* holes = cjGet(logo, "holes");
		for (CJ* r = holes ? holes->child : NULL; r; r = r->next) {
			int x0 = (int) cjInt(cjGet(r, "x0"), 0), y0 = (int) cjInt(cjGet(r, "y0"), 0);
			int x1 = (int) cjInt(cjGet(r, "x1"), 0), y1 = (int) cjInt(cjGet(r, "y1"), 0);
			for (int yy = y0 < 0 ? 0 : y0; yy <= y1 && yy < COMP_GBA_H; ++yy) {
				for (int xx = x0 < 0 ? 0 : x0; xx <= x1 && xx < COMP_GBA_W; ++xx) {
					if (xx >= 0 && yy >= 0) clear[yy * COMP_GBA_W + xx] = 1;
				}
			}
		}
		/* マスク */
		CJ* maskData = cjGet(logo, "maskData");
		if (maskData) {
			uint8_t* inMask = calloc((size_t) COMP_GBA_W * COMP_GBA_H, 1);
			if (!inMask) { free(clear); free(fb); goto restore; }
			int mx = (int) cjInt(cjGet(maskData, "x"), 0), my = (int) cjInt(cjGet(maskData, "y"), 0);
			int mw = (int) cjInt(cjGet(maskData, "w"), 0), mh = (int) cjInt(cjGet(maskData, "h"), 0);
			if (mw < 0) mw = 0;
			if (mw > COMP_GBA_W) mw = COMP_GBA_W;
			if (mh < 0) mh = 0;
			if (mh > COMP_GBA_H) mh = COMP_GBA_H;
			CJ* runs = cjGet(maskData, "runs");
			int pos = 0, ri = 0;
			for (CJ* r = runs ? runs->child : NULL; r; r = r->next, ++ri) {
				int len = (int) cjInt(r, 0);
				for (int k = 0; k < len && pos < mw * mh; ++k, ++pos) {
					int x = mx + pos % (mw ? mw : 1), y = my + pos / (mw ? mw : 1);
					if ((ri & 1) && x >= 0 && y >= 0 && x < COMP_GBA_W && y < COMP_GBA_H) inMask[y * COMP_GBA_W + x] = 1;
				}
			}
			CJ* patchAt = cjGet(maskData, "patchAt");
			CJ* patchRgb = cjGet(maskData, "patchRgb");
			int pi = 0;
			for (CJ* a = patchAt ? patchAt->child : NULL; a; a = a->next, ++pi) {
				int at = (int) cjInt(a, 0);
				if (at < 0 || at >= COMP_GBA_W * COMP_GBA_H) continue;
				inMask[at] = 1;
				fb[at] = compRgbToFb((uint32_t) cjInt(cjArrAt(patchRgb, pi), 0));
			}
			for (int i = 0; i < COMP_GBA_W * COMP_GBA_H; ++i) {
				if (!inMask[i]) clear[i] = 1;
			}
			free(inMask);
		}
		/* 切り出し */
		int maxY = (int) cjInt(cjGet(logo, "maxY"), 0);
		int minY = (int) cjInt(cjGet(logo, "minY"), 0);
		int minX = (int) cjInt(cjGet(logo, "minX"), 0);
		int maxX = (int) cjInt(cjGet(logo, "maxX"), 0);
		int x0 = COMP_GBA_W, y0 = COMP_GBA_H, x1 = -1, y1 = -1;
		for (int y = 0; y < COMP_GBA_H; ++y) {
			for (int x = 0; x < COMP_GBA_W; ++x) {
				if (clear[y * COMP_GBA_W + x]) continue;
				if (maxY && y >= maxY) continue;
				if (y < minY || x < minX) continue;
				if (maxX && x > maxX) continue;
				if (x < x0) x0 = x;
				if (x > x1) x1 = x;
				if (y < y0) y0 = y;
				if (y > y1) y1 = y;
			}
		}
		if (x1 >= x0 && y1 >= y0) {
			int w = x1 - x0 + 1, h = y1 - y0 + 1;
			int zoom = (int) cjInt(cjGet(logo, "zoom"), 0);
			if (zoom < 1) zoom = 1;
			if (zoom > 16) zoom = 16;
			free(compLogoPx);
			compLogoW = w * zoom;
			compLogoH = h * zoom;
			compLogoPx = malloc(sizeof(uint32_t) * (size_t) compLogoW * compLogoH);
			if (compLogoPx) {
				for (int y = 0; y < h; ++y) {
					for (int x = 0; x < w; ++x) {
						uint32_t px = clear[(y0 + y) * COMP_GBA_W + (x0 + x)] ? 0 : fb[(y0 + y) * COMP_GBA_W + (x0 + x)];
						for (int dy = 0; dy < zoom; ++dy) {
							for (int dx = 0; dx < zoom; ++dx) {
								compLogoPx[(y * zoom + dy) * compLogoW + x * zoom + dx] = px;
							}
						}
					}
				}
			}
		}
		free(clear);
	}
	free(fb);
restore:
	if (logoRom && logoRom[0] && compRomPath && strcmp(logoRom, compRomPath)) {
		compSwapRom(compRomPath);
	}
}

/* ロゴを灰色背景のフレームとして出版する */
static bool compPublishLogo(void) {
	if (!compLogoPx || compLogoW <= 0 || compLogoH <= 0) return false;
	int w = COMP_GBA_W, h = COMP_GBA_H;
	uint32_t* frame = malloc(sizeof(uint32_t) * (size_t) w * h);
	if (!frame) return false;
	const uint32_t grey = 0x303030u;
	int ox = (w - compLogoW) / 2, oy = (h - compLogoH) / 2;
	for (int i = 0; i < w * h; ++i) frame[i] = grey;
	for (int y = 0; y < compLogoH; ++y) {
		for (int x = 0; x < compLogoW; ++x) {
			uint32_t px = compLogoPx[y * compLogoW + x];
			int xx = ox + x, yy = oy + y;
			if (px && xx >= 0 && xx < w && yy >= 0 && yy < h) frame[yy * w + xx] = px;
		}
	}
	uint32_t* frames[1] = { frame };
	compPublish(frames, 1, w, h);
	return true;
}

#include "gbads/emu.h"

/* 規則照合の前方宣言（実体はこの節と gbads 節にある） */
static bool compSpriteRuleMatch(const SpriteRule* r, uint16_t a0, uint16_t a1, uint16_t a2);
static void compRuleFromJson(const CJ* j, SpriteRule* out);
static bool compHudRuleEmpty(const SpriteRule* r);
static bool compHudRuleShown(struct mCore* c, const SpriteRule* r);

/* ---------- HUD 分割（hud_layers.c のデータ駆動部分） ---------- */
static bool compHudActive(struct mCore* mainCore) {
	CJ* hud = pj("hud");
	if (!hud || hud->type != CJ_OBJ) return false;
	CJ* on = cjGet(hud, "on");
	if (on && cjArrLen(on) > 0 && compProbesMatch(mainCore, on)) return true;
	/* onWith: 指定スプライトが出ている間も HUD が出る（原本 hud_from_state） */
	CJ* onWith = cjGet(hud, "onWith");
	if (onWith && onWith->type == CJ_OBJ) {
		SpriteRule rule;
		compRuleFromJson(onWith, &rule);
		if (!compHudRuleEmpty(&rule)) {
			return compHudRuleShown(mainCore, &rule);
		}
	}
	return false;
}
#include "gbads/profiles.h"

/* ======================================================================
 * HUD 分割（原本 hud.c の合成本体を、当方の取り込みモデルへ移植）
 *
 * 原本は毎フレーム、ライブコアのレンダラを分けて HUD の絵 (hudPx) を作り、
 * hud_compose が背景（静止画・ロゴ・カード等）の上に部品を並べる。
 * 当方は状態コピー＋影コアで同じ絵を作る。原本との差異:
 *  - 取り込みは約100msごと（プロファイルの interval）なので、latch の
 *    「8フレーム静止」等の数えはフレーム数でなく取り込み回数で数える。
 *  - 背景のフェード（BLDCNT 追随・フェードイン）は行わない。
 *  - toGame の部品と看板は原本ではゲーム画面（上画面）へ戻されるが、
 *    当方は上画面を描かないため戻さない（下画面には出ない点は原本どおり）。
 *  - retile / held.edit / place 等の C 関数フィールドは JSON に無いため対象外。
 * ====================================================================== */

typedef struct {
	bool valid;
	int w, h, sx, sy;
	uint32_t* px;
	uint32_t key;
	int still, cw, ch;
	uint32_t* cand;
	int gone;
	bool atBottom;
} CompPiece;

static CompPiece compPieces[HUD_MOVES];
static uint32_t* compHudLastCanvas = NULL; /* freeze/keep 用の前回キャンバス */
static bool compHudLastOk = false;
static int compHudFreezeLeft = 0;
static uint32_t* compHudHoldPx = NULL;     /* hold 用の保持絵 */
static uint16_t* compHudHoldAge = NULL;
static uint32_t* compHudBack = NULL;       /* 背景の静止画（暗くしたもの） */
static bool compHudBackValid = false;
static uint32_t compHudBackRoom = 0;
static bool compHudBackRoomSeen = false;
static uint32_t* compHeldCanvas = NULL;    /* alt.rows 用の保持キャンバス */
static bool compHeldCanvasOk = false;
static int compHudMapBox[4] = { 0, 0, -1, -1 };
static bool compHudMapFound = false;
static int compHudMapFoundAge = 0;
static uint32_t* compHudMapHeld = NULL;    /* holdTile 用 */
static int compHudMapUndrawn = 0;
static uint32_t* compCardBest = NULL;
static uint32_t* compCardSide = NULL;
static int compCardScore = -1, compCardSideScore = -1;
static bool compCardHave = false;
static uint32_t* compGbPx = NULL;
static uint32_t* compGbCand = NULL;
static int compGbCands = 0;
static bool compGbHave = false;
static uint32_t* compHeldPic = NULL;       /* hud.held の保持絵（行 y0..y1） */
static int compHeldPicN = 0;
static bool compHeldArmed = true;
static bool compHeldTaken = false;         /* この表示で取り済みか */
static int compHudFrames = 0;              /* HUD が出てからの取り込み回数 */
static bool compHudWasOn = false;

static void compHudResetState(void) {
	for (int i = 0; i < HUD_MOVES; ++i) {
		free(compPieces[i].px);
		free(compPieces[i].cand);
	}
	memset(compPieces, 0, sizeof(compPieces));
	free(compHudLastCanvas); compHudLastCanvas = NULL; compHudLastOk = false;
	compHudFreezeLeft = 0;
	free(compHudHoldPx); compHudHoldPx = NULL;
	free(compHudHoldAge); compHudHoldAge = NULL;
	free(compHudBack); compHudBack = NULL; compHudBackValid = false;
	compHudBackRoomSeen = false;
	free(compHeldCanvas); compHeldCanvas = NULL; compHeldCanvasOk = false;
	compHudMapFound = false; compHudMapFoundAge = 0;
	free(compHudMapHeld); compHudMapHeld = NULL; compHudMapUndrawn = 0;
	free(compCardBest); compCardBest = NULL;
	free(compCardSide); compCardSide = NULL;
	compCardScore = compCardSideScore = -1; compCardHave = false;
	free(compGbPx); compGbPx = NULL;
	free(compGbCand); compGbCand = NULL; compGbCands = 0; compGbHave = false;
	free(compHeldPic); compHeldPic = NULL; compHeldPicN = 0;
	compHeldArmed = true; compHeldTaken = false;
	compHudFrames = 0; compHudWasOn = false;
}

/* JSON の規則配列 → SpriteRule 配列。数を返す */
static int compHudRules(const CJ* arr, SpriteRule* out, int max) {
	int n = 0;
	for (CJ* r = arr ? arr->child : NULL; r && n < max; r = r->next) {
		compRuleFromJson(r, &out[n]);
		++n;
	}
	return n;
}

static bool compHudRuleEmpty(const SpriteRule* r) {
	return r->x1 == 0 && r->tileMax == 0;
}

/* OAM に規則へ合う表示中スプライトがあるか（原本 oam_rule_shown） */
static bool compHudRuleShown(struct mCore* c, const SpriteRule* r) {
	for (int i = 0; i < 128; ++i) {
		uint32_t base = 0x07000000u + (uint32_t) i * 8;
		uint16_t a0 = (uint16_t) c->rawRead16(c, base, -1);
		uint16_t a1 = (uint16_t) c->rawRead16(c, base + 2, -1);
		uint16_t a2 = (uint16_t) c->rawRead16(c, base + 4, -1);
		if (compSpriteRuleMatch(r, a0, a1, a2)) return true;
	}
	return false;
}

static bool compHudTileShown(struct mCore* c, int tile) {
	for (int i = 0; i < 128; ++i) {
		uint16_t a0 = (uint16_t) c->rawRead16(c, 0x07000000u + (uint32_t) i * 8, -1);
		if ((a0 & 0x300) == 0x200) continue;
		uint16_t a2 = (uint16_t) c->rawRead16(c, 0x07000000u + (uint32_t) i * 8 + 4, -1);
		if ((a2 & 0x3FF) == tile) return true;
	}
	return false;
}

/* レイヤー＋スプライト条件つきで1フレーム描き、240x160 へ詰めて返す。
 * keepRules が非 NULL のとき、その規則に合うスプライトだけを残す。
 * hideRules が非 NULL のとき、その規則に合うスプライトを消す。 */
static void compHudRender(struct mCore* c, unsigned bgMask, bool obj,
                            const SpriteRule* keepRules, int nKeep,
                            const SpriteRule* hideRules, int nHide,
                            uint32_t* out240) {
	uint16_t dispcnt = (uint16_t) c->rawRead16(c, 0x04000000, -1);
	uint16_t keep = 0;
	for (int layer = 0; layer < 4; ++layer) {
		if (bgMask & (1u << layer)) keep |= (uint16_t) (0x0100u << layer);
	}
	if (obj) keep |= 0x1000u;
	uint16_t oamSnap[512];
	bool patched = false;
	if (obj && (nKeep > 0 || nHide > 0)) {
		for (int i = 0; i < 128; ++i) {
			uint32_t base = 0x07000000u + (uint32_t) i * 8;
			uint16_t a0 = (uint16_t) c->rawRead16(c, base, -1);
			uint16_t a1 = (uint16_t) c->rawRead16(c, base + 2, -1);
			uint16_t a2 = (uint16_t) c->rawRead16(c, base + 4, -1);
			oamSnap[i * 4] = a0;
			if ((a0 & 0x300) == 0x200) continue;
			bool hide = false;
			if (nKeep > 0) {
				hide = true;
				for (int r = 0; r < nKeep; ++r) {
					if (compSpriteRuleMatch(&keepRules[r], a0, a1, a2)) { hide = false; break; }
				}
			}
			if (!hide && nHide > 0) {
				for (int r = 0; r < nHide; ++r) {
					if (compSpriteRuleMatch(&hideRules[r], a0, a1, a2)) { hide = true; break; }
				}
			}
			if (hide) c->rawWrite16(c, base, -1, (uint16_t) ((a0 & ~0x0300u) | 0x0200u));
		}
		patched = true;
	}
	c->rawWrite16(c, 0x04000000, -1, (uint16_t) ((dispcnt & ~0x1F00u) | keep));
	c->setKeys(c, 0);
	c->runFrame(c);
	for (int y = 0; y < COMP_HUD_H; ++y) {
		memcpy(&out240[y * COMP_HUD_W], &compMapVideo[y * MAX_W], sizeof(uint32_t) * COMP_HUD_W);
	}
	c->rawWrite16(c, 0x04000000, -1, dispcnt);
	if (patched) {
		for (int i = 0; i < 128; ++i) {
			c->rawWrite16(c, 0x07000000u + (uint32_t) i * 8, -1, oamSnap[i * 4]);
		}
	}
}

/* HUD の絵（hudPx）を作る。clear は「何も描かれていない」色 */
static void compHudSplit(struct mCore* c, const CJ* hudObj, uint32_t* hudPx, uint32_t* clearOut) {
	long bgMask = cjInt(cjGet(hudObj, "bgMask"), 0);
	int bgPrioBelow = (int) cjInt(cjGet(hudObj, "bgPrioBelow"), 0);
	if (bgPrioBelow > 0) {
		bgMask = 0;
		for (int bg = 0; bg < 4; ++bg) {
			uint16_t cnt = (uint16_t) c->rawRead16(c, 0x04000008u + (uint32_t) bg * 2, -1);
			if ((cnt & 3) < bgPrioBelow) bgMask |= 1 << bg;
		}
	}
	SpriteRule objs[12];
	int nObjs = compHudRules(cjGet(hudObj, "objs"), objs, 12);
	SpriteRule hide[6];
	int nHide = compHudRules(cjGet(hudObj, "hide"), hide, 6);
	compHudRender(c, (unsigned) bgMask & 0xF, (bgMask & 0x10) != 0 || nObjs > 0,
	              nObjs > 0 ? objs : NULL, nObjs, nHide > 0 ? hide : NULL, nHide, hudPx);
	*clearOut = compPal0Rgb(c);
	/* hold: 消えた画素を保持絵で補う（原本 hud_hold） */
	CJ* hold = cjGet(hudObj, "hold");
	if (hold && hold->type == CJ_ARR && compHudFrames > 2) {
		if (!compHudHoldPx) {
			compHudHoldPx = calloc(COMP_HUD_N, sizeof(uint32_t));
			compHudHoldAge = calloc(COMP_HUD_N, sizeof(uint16_t));
		}
		if (compHudHoldPx && compHudHoldAge) {
			for (CJ* hb = hold->child; hb; hb = hb->next) {
				int x0 = (int) cjInt(cjGet(hb, "x0"), 0), y0 = (int) cjInt(cjGet(hb, "y0"), 0);
				int x1 = (int) cjInt(cjGet(hb, "x1"), 0), y1 = (int) cjInt(cjGet(hb, "y1"), 0);
				int frames = (int) cjInt(cjGet(hb, "frames"), 0);
				if (x1 <= x0) break;
				if (x0 < 0) x0 = 0;
				if (y0 < 0) y0 = 0;
				if (x1 > COMP_HUD_W - 1) x1 = COMP_HUD_W - 1;
				if (y1 > COMP_HUD_H - 1) y1 = COMP_HUD_H - 1;
				for (int y = y0; y <= y1; ++y) {
					for (int x = x0; x <= x1; ++x) {
						int i = y * COMP_HUD_W + x;
						if ((hudPx[i] & 0xFFFFFFu) != (*clearOut & 0xFFFFFFu)) {
							compHudHoldPx[i] = hudPx[i];
							compHudHoldAge[i] = 1;
						} else if (compHudHoldAge[i] && compHudHoldAge[i] <= frames) {
							hudPx[i] = compHudHoldPx[i];
							++compHudHoldAge[i];
						} else {
							compHudHoldAge[i] = 0;
						}
					}
				}
			}
		}
	}
}


/* 部品キャッシュの更新（原本 hud_take_pieces）。overMap 用 */
static void compHudTakePieces(struct mCore* c, const CJ* hudObj, const uint32_t* hudPx, uint32_t clear) {
	CJ* moves = cjGet(hudObj, "moves");
	int m = 0;
	for (CJ* mv = moves ? moves->child : NULL; mv && m < HUD_MOVES; mv = mv->next, ++m) {
		CompPiece* pc = &compPieces[m];
		int how = cjChar(cjGet(mv, "how"), 0), vhow = cjChar(cjGet(mv, "vhow"), 0);
		bool asIs = cjBool(cjGet(mv, "asIs"), false);
		if (!how && !vhow && !asIs) continue;
		int x0 = (int) cjInt(cjGet(mv, "x0"), 0), y0 = (int) cjInt(cjGet(mv, "y0"), 0);
		int x1 = (int) cjInt(cjGet(mv, "x1"), 0), y1 = (int) cjInt(cjGet(mv, "y1"), 0);
		int lo = COMP_HUD_W, hi = -1, top = COMP_HUD_H, bot = -1;
		for (int y = y0 < 0 ? 0 : y0; y <= y1 && y < COMP_HUD_H; ++y) {
			for (int x = x0 < 0 ? 0 : x0; x <= x1 && x < COMP_HUD_W; ++x) {
				if ((hudPx[y * COMP_HUD_W + x] & 0xFFFFFFu) == (clear & 0xFFFFFFu)) continue;
				if (x < lo) lo = x;
				if (x > hi) hi = x;
				if (y < top) top = y;
				if (y > bot) bot = y;
			}
		}
		if (hi < 0) {
			int follow = (int) cjInt(cjGet(mv, "follow"), 0);
			int fa = follow - 1;
			if (follow && pc->valid && fa >= 0 && fa < HUD_MOVES && compPieces[fa].valid) pc->valid = false;
			if (cjInt(cjGet(mv, "settle"), 0)) pc->still = 0;
			int dropAfter = (int) cjInt(cjGet(mv, "dropAfter"), 0);
			if (dropAfter && pc->valid && ++pc->gone >= dropAfter) pc->valid = false;
			continue;
		}
		pc->gone = 0;
		if (!cjInt(cjGet(mv, "latch"), 0)) { pc->sx = lo; pc->sy = top; }
		pc->atBottom = bot == COMP_HUD_H - 1;
		int w = hi - lo + 1, h = bot - top + 1;
		uint32_t* cut = malloc(sizeof(uint32_t) * (size_t) w * (size_t) h);
		if (!cut) continue;
		for (int y = 0; y < h; ++y) {
			for (int x = 0; x < w; ++x) {
				uint32_t px = hudPx[(top + y) * COMP_HUD_W + lo + x];
				cut[y * w + x] = (px & 0xFFFFFFu) == (clear & 0xFFFFFFu) ? 0 : (px | 0xFF000000u);
			}
		}
		size_t n = (size_t) w * (size_t) h * sizeof(uint32_t);
		long latch = cjInt(cjGet(mv, "latch"), 0);
		long settle = cjInt(cjGet(mv, "settle"), 0);
		if (latch) {
			uint32_t key = (uint8_t) c->rawRead8(c, (uint32_t) latch, -1);
			if (pc->valid && key == pc->key) { free(cut); continue; }
			bool same = pc->cw == w && pc->ch == h && pc->sx == lo && pc->sy == top;
			pc->still = same ? pc->still + 1 : 0;
			pc->cw = w; pc->ch = h; pc->sx = lo; pc->sy = top;
			if (pc->still < 8) { free(cut); continue; }
			pc->key = key;
		} else if (pc->valid && pc->w == w && pc->h == h && pc->px && !memcmp(pc->px, cut, n)) {
			free(cut);
			continue;
		} else if (settle) {
			bool same = pc->cw == w && pc->ch == h && pc->cand && !memcmp(pc->cand, cut, n);
			pc->still = same ? pc->still + 1 : 0;
			pc->cw = w; pc->ch = h;
			free(pc->cand);
			pc->cand = cut;
			cut = NULL;
			if (pc->still < settle) continue;
		}
		free(pc->px);
		pc->px = cut;
		pc->w = w; pc->h = h;
		pc->valid = true;
		if (cjBool(cjGet(mv, "clears"), false)) {
			for (int o = 0; o < HUD_MOVES; ++o) {
				if (o != m) { compPieces[o].valid = false; compPieces[o].still = 0; }
			}
		}
	}
}

/* マップ絵へ部品を重ねる（原本 hud_over_map）。compMapCaptureOnce から使う */
static void compHudOverMap(uint32_t* px, int w, int h) {
	CJ* hud = pj("hud");
	if (!hud || hud->type != CJ_OBJ) return;
	if (!cjBool(cjGet(hud, "overMap"), false)) return;
	uint32_t mapClr = (uint32_t) cjInt(cjGet(hud, "mapClear"), 0) & 0xFFFFFFu;
	CJ* moves = cjGet(hud, "moves");
	if (!moves) return;
	/* alone: 会話部品だけを出す */
	int alone = -1, mi = 0;
	for (CJ* mv = moves->child; mv && mi < HUD_MOVES; mv = mv->next, ++mi) {
		if (cjBool(cjGet(mv, "alone"), false) && compPieces[mi].valid) alone = mi;
	}
	int px0[HUD_MOVES] = { 0 }, py0[HUD_MOVES] = { 0 };
	for (int k = 0; k < 2 * HUD_MOVES; ++k) {
		int m = k % HUD_MOVES;
		CJ* mv = NULL;
		{
			int i = 0;
			for (CJ* it = moves->child; it && i <= m; it = it->next, ++i) if (i == m) mv = it;
		}
		if (!mv) continue;
		CompPiece* pc = &compPieces[m];
		int follow = (int) cjInt(cjGet(mv, "follow"), 0);
		bool isAlone = cjBool(cjGet(mv, "alone"), false);
		if (!pc->valid || (k < HUD_MOVES) == (follow > 0 || isAlone)) continue;
		if (alone >= 0 && m != alone) continue;
		int how = cjChar(cjGet(mv, "how"), 0), vhow = cjChar(cjGet(mv, "vhow"), 0);
		int tx = (int) cjInt(cjGet(mv, "x"), 0), ty = (int) cjInt(cjGet(mv, "y"), 0);
		int x0 = how == 'C' ? tx - (pc->w - 1) / 2 : how == 'R' ? tx - pc->w + 1 : tx;
		int y0 = vhow == 'M' ? ty - (pc->h - 1) / 2 : vhow == 'B' ? ty - pc->h + 1 : ty;
		if (cjBool(cjGet(mv, "asIs"), false)) {
			x0 = pc->sx + (w - COMP_HUD_W) / 2;
			y0 = pc->sy + (h - COMP_HUD_H) / 2;
			if (cjBool(cjGet(mv, "asIsBottom"), false) && pc->atBottom) y0 = h - pc->h;
		}
		if (cjBool(cjGet(mv, "wide"), false)) {
			int sw = pc->w * w / COMP_HUD_W, sh = pc->h * w / COMP_HUD_W;
			int ox = pc->sx * w / COMP_HUD_W;
			for (int y = 0; y < sh; ++y) {
				for (int x = 0; x < sw; ++x) {
					uint32_t col = pc->px[(y * COMP_HUD_W / w) * pc->w + x * COMP_HUD_W / w];
					int nx = ox + x, ny = y0 + y;
					if (!col || nx < 0 || ny < 0 || nx >= w || ny >= h) continue;
					px[ny * w + nx] = col;
				}
			}
			px0[m] = ox; py0[m] = y0;
			continue;
		}
		if (follow) {
			int a = follow - 1;
			if (a < 0 || a >= HUD_MOVES || !compPieces[a].valid) continue;
			x0 = pc->sx + px0[a] - compPieces[a].sx;
			y0 = pc->sy + py0[a] - compPieces[a].sy;
		}
		px0[m] = x0; py0[m] = y0;
		long box = cjInt(cjGet(mv, "box"), 0);
		int pad = (int) cjInt(cjGet(mv, "pad"), 0);
		if (box) {
			uint32_t bc = compRgbToFb((uint32_t) box);
			/* 走査範囲は画面内へ締める（pad が大きくても画面外は元々 continue で素通り） */
			long yLo = (long) y0 - pad, yHi = (long) y0 + pc->h + pad;
			long xLo = (long) x0 - pad, xHi = (long) x0 + pc->w + pad;
			int ys = yLo < 0 ? 0 : yLo > h ? h : (int) yLo;
			int ye = yHi < 0 ? 0 : yHi > h ? h : (int) yHi;
			int xs = xLo < 0 ? 0 : xLo > w ? w : (int) xLo;
			int xe = xHi < 0 ? 0 : xHi > w ? w : (int) xHi;
			for (int y = ys; y < ye; ++y) {
				for (int x = xs; x < xe; ++x) {
					if ((px[y * w + x] & 0xFFFFFFu) == mapClr) px[y * w + x] = 0xFF000000u | bc;
				}
			}
		}
		for (int y = 0; y < pc->h; ++y) {
			for (int x = 0; x < pc->w; ++x) {
				uint32_t col = pc->px[y * pc->w + x];
				int nx = x0 + x, ny = y0 + y;
				if (!col || nx < 0 || ny < 0 || nx >= w || ny >= h) continue;
				px[ny * w + nx] = col;
			}
		}
	}
}

/* hud.held の取り込み監視（HUD の有無によらず、原本どおりゲーム画面から取る）。
 * compMapMain から定期的に呼ぶ */
static void compHeldWatch(const void* state) {
	CJ* hud = pj("hud");
	if (!hud || hud->type != CJ_OBJ) return;
	CJ* held = cjGet(hud, "held");
	if (!held || held->type != CJ_OBJ) return;
	if (!compHeldArmed) {
		if (!compProbesMatch(compMapCore, cjGet(held, "when"))) compHeldArmed = true;
		return;
	}
	if (!compMapCore->loadState(compMapCore, state)) return;
	compRunFrames(compMapCore, 1);
	if (!compProbesMatch(compMapCore, cjGet(held, "when"))) return;
	/* 画面ピクセルのプローブ */
	CJ* probes = cjGet(held, "probes");
	int n = cjArrLen(probes);
	int min = (int) cjInt(cjGet(held, "min"), 0);
	if (!min) min = n;
	int tol = (int) cjInt(cjGet(held, "tol"), 8);
	int hit = 0;
	for (CJ* pr = probes ? probes->child : NULL; pr; pr = pr->next) {
		int x = (int) cjInt(cjGet(pr, "x"), -1), y = (int) cjInt(cjGet(pr, "y"), -1);
		uint32_t rgb = (uint32_t) cjInt(cjGet(pr, "rgb"), 0);
		if (x < 0 || x >= COMP_HUD_W || y < 0 || y >= COMP_HUD_H) continue;
		if (compColorNear(compMapVideo[y * MAX_W + x], rgb, tol)) ++hit;
	}
	if (hit < min) return;
	int y0 = (int) cjInt(cjGet(held, "y0"), 0), y1 = (int) cjInt(cjGet(held, "y1"), 0);
	if (y0 < 0) y0 = 0;
	if (y1 > COMP_HUD_H - 1) y1 = COMP_HUD_H - 1;
	if (y1 < y0) return;
	/* hide 規則のスプライトを消してから取る */
	SpriteRule hide[2];
	int nHide = compHudRules(cjGet(held, "hide"), hide, 2);
	uint32_t* pic = malloc(sizeof(uint32_t) * (size_t) COMP_HUD_W * (size_t) (y1 - y0 + 1));
	if (!pic) return;
	if (nHide > 0) {
		uint32_t* full = malloc(sizeof(uint32_t) * COMP_HUD_N);
		if (full) {
			compHudRender(compMapCore, 0xF, true, NULL, 0, hide, nHide, full);
			for (int y = y0; y <= y1; ++y) memcpy(&pic[(y - y0) * COMP_HUD_W], &full[y * COMP_HUD_W], sizeof(uint32_t) * COMP_HUD_W);
			free(full);
		}
	} else {
		for (int y = y0; y <= y1; ++y) {
			memcpy(&pic[(y - y0) * COMP_HUD_W], &compMapVideo[y * MAX_W], sizeof(uint32_t) * COMP_HUD_W);
		}
	}
	free(compHeldPic);
	compHeldPic = pic;
	compHeldPicN = y1 - y0 + 1;
	compHeldArmed = false;
	compHeldTaken = true;
}

/* ---------- HUD 合成（原本 hud_compose の 1 倍キャンバス版） ---------- */

static uint32_t compHudDark(uint32_t col, int d) {
	if (!d) return col;
	return (col & 0xFF000000u) | ((((col & 0xFF00FFu) * (unsigned) (64 - d)) >> 6) & 0xFF00FFu) |
	       ((((col & 0x00FF00u) * (unsigned) (64 - d)) >> 6) & 0x00FF00u);
}

/* ロゴをキャンバスへ（原本 logo_draw 相当: compLogoPx は 0 が透明） */
static void compHudDrawLogo(uint32_t* canvas, int cx, int cy) {
	if (!compLogoPx) return;
	for (int y = 0; y < compLogoH; ++y) {
		for (int x = 0; x < compLogoW; ++x) {
			uint32_t px = compLogoPx[y * compLogoW + x];
			int xx = cx + x, yy = cy + y;
			if (px && xx >= 0 && xx < COMP_HUD_W && yy >= 0 && yy < COMP_HUD_H) {
				canvas[yy * COMP_HUD_W + xx] = px;
			}
		}
	}
}

/* bgLive の静止画: スクロールを止めた地形レイヤー（原本 emu_hud_bg の近似。
 * 32x32 マップの範囲では原本と一致する） */
static void compHudBgLive(struct mCore* c, const CJ* hud, uint32_t* canvas) {
	CJ* bgLive = cjGet(hud, "bgLive");
	long layers = cjInt(cjGet(bgLive, "layers"), 0);
	int dimPct = (int) cjInt(cjGet(bgLive, "dim"), 100);
	uint16_t ioSnap[16];
	for (int i = 0; i < 16; ++i) ioSnap[i] = (uint16_t) c->rawRead16(c, 0x04000010u + (uint32_t) i * 2, -1);
	uint16_t mos = (uint16_t) c->rawRead16(c, 0x0400004C, -1);
	uint16_t bld = (uint16_t) c->rawRead16(c, 0x04000050, -1);
	for (int i = 0; i < 16; ++i) c->rawWrite16(c, 0x04000010u + (uint32_t) i * 2, -1, 0);
	c->rawWrite16(c, 0x0400004C, -1, 0);
	c->rawWrite16(c, 0x04000050, -1, 0);
	uint32_t* still = malloc(sizeof(uint32_t) * COMP_HUD_N);
	if (still) {
		compHudRender(c, (unsigned) layers & 0xF, false, NULL, 0, NULL, 0, still);
		for (int i = 0; i < COMP_HUD_N; ++i) {
			uint32_t px = still[i];
			uint32_t out = 0xFF000000u;
			for (int sh = 0; sh < 24; sh += 8) {
				out |= (uint32_t) (((px >> sh) & 0xFF) * dimPct / 100) << sh;
			}
			canvas[i] = out;
		}
		free(still);
	}
	for (int i = 0; i < 16; ++i) c->rawWrite16(c, 0x04000010u + (uint32_t) i * 2, -1, ioSnap[i]);
	c->rawWrite16(c, 0x0400004C, -1, mos);
	c->rawWrite16(c, 0x04000050, -1, bld);
}

/* gameBack の取り込み（原本 game_back_take: 空き箱が空で、同じ絵が続けば保持） */
static void compHudGameBackTake(struct mCore* c, const CJ* hud) {
	CJ* gb = cjGet(hud, "gameBack");
	if (!gb || gb->type != CJ_OBJ) return;
	if (!compProbesMatch(c, cjGet(gb, "take"))) { compGbCands = 0; return; }
	long bgMask = cjInt(cjGet(gb, "bgMask"), 0);
	uint32_t* grab = malloc(sizeof(uint32_t) * COMP_HUD_N);
	if (!grab) return;
	compHudRender(c, (unsigned) bgMask & 0xF, false, NULL, 0, NULL, 0, grab);
	CJ* empty = cjGet(gb, "empty");
	int ex0 = (int) cjInt(cjGet(empty, "x0"), 0), ey0 = (int) cjInt(cjGet(empty, "y0"), 0);
	int ex1 = (int) cjInt(cjGet(empty, "x1"), 0), ey1 = (int) cjInt(cjGet(empty, "y1"), 0);
	if (ex0 < 0) ex0 = 0;
	if (ey0 < 0) ey0 = 0;
	if (ex1 > COMP_HUD_W - 1) ex1 = COMP_HUD_W - 1;
	if (ey1 > COMP_HUD_H - 1) ey1 = COMP_HUD_H - 1;
	uint32_t clear = compPal0Rgb(c);
	int drawn = 0, area = (ex1 - ex0 + 1) * (ey1 - ey0 + 1);
	for (int y = ey0; y <= ey1; ++y) {
		for (int x = ex0; x <= ex1; ++x) {
			if ((grab[y * COMP_HUD_W + x] & 0xFFFFFFu) != (clear & 0xFFFFFFu)) ++drawn;
		}
	}
	if (area > 0 && drawn > area / 50) { free(grab); compGbCands = 0; return; }
	for (int i = 0; i < COMP_HUD_N; ++i) {
		if ((grab[i] & 0xFFFFFFu) == (clear & 0xFFFFFFu)) grab[i] = 0xFF000000u;
	}
	bool same = compGbCand && !memcmp(grab, compGbCand, sizeof(uint32_t) * COMP_HUD_N);
	if (!same) {
		free(compGbCand);
		compGbCand = grab;
		compGbCands = 1;
		return;
	}
	free(grab);
	if (++compGbCands >= 3 && compGbCand) {
		free(compGbPx);
		compGbPx = malloc(sizeof(uint32_t) * COMP_HUD_N);
		if (compGbPx) {
			memcpy(compGbPx, compGbCand, sizeof(uint32_t) * COMP_HUD_N);
			compGbHave = true;
		}
	}
}

/* gameBack の lift スプライトを保持絵へ重ねる（原本 game_back_apply の持ち上げ部分） */
static void compHudGameBackLift(struct mCore* c, const CJ* hud, const uint32_t* hudPx, uint32_t clear, uint32_t* canvas) {
	CJ* gb = cjGet(hud, "gameBack");
	if (!gb || gb->type != CJ_OBJ || !compGbHave) return;
	CJ* liftTo = cjGet(gb, "liftTo");
	int tx0 = (int) cjInt(cjGet(liftTo, "x0"), 0), ty0 = (int) cjInt(cjGet(liftTo, "y0"), 0);
	int tx1 = (int) cjInt(cjGet(liftTo, "x1"), 0), ty1 = (int) cjInt(cjGet(liftTo, "y1"), 0);
	if (tx1 <= tx0 || ty1 <= ty0) return;
	static const uint8_t dimTab[3][4][2] = {
		{ { 8, 8 }, { 16, 16 }, { 32, 32 }, { 64, 64 } },
		{ { 16, 8 }, { 32, 8 }, { 32, 16 }, { 64, 32 } },
		{ { 8, 16 }, { 8, 32 }, { 16, 32 }, { 32, 64 } },
	};
	CJ* lift = cjGet(gb, "lift");
	for (CJ* lf = lift ? lift->child : NULL; lf; lf = lf->next) {
		SpriteRule rule;
		compRuleFromJson(cjGet(lf, "which"), &rule);
		if (compHudRuleEmpty(&rule)) break;
		int scale = (int) cjInt(cjGet(lf, "scale"), 1);
		if (scale < 1) scale = 1;
		if (scale > 16) scale = 16;
		/* 規則に合うスプライトの和集合（原本 oam_rule_box） */
		int bx0 = COMP_HUD_W, by0 = COMP_HUD_H, bx1 = -1, by1 = -1;
		for (int i = 0; i < 128; ++i) {
			uint32_t base = 0x07000000u + (uint32_t) i * 8;
			uint16_t a0 = (uint16_t) c->rawRead16(c, base, -1);
			uint16_t a1 = (uint16_t) c->rawRead16(c, base + 2, -1);
			uint16_t a2 = (uint16_t) c->rawRead16(c, base + 4, -1);
			if (!compSpriteRuleMatch(&rule, a0, a1, a2)) continue;
			int x = (int) ((uint32_t) a1 << 23) >> 23;
			int y = a0 & 0xFF;
			if (y >= 160) y -= 256;
			int w = dimTab[(a0 >> 14) & 3][(a1 >> 14) & 3][0];
			int h = dimTab[(a0 >> 14) & 3][(a1 >> 14) & 3][1];
			if ((a0 & 0x300) == 0x300) { w *= 2; h *= 2; }
			if (x < bx0) bx0 = x;
			if (y < by0) by0 = y;
			if (x + w - 1 > bx1) bx1 = x + w - 1;
			if (y + h - 1 > by1) by1 = y + h - 1;
		}
		if (bx1 < 0) continue;
		/* 8px 広げてから描かれている範囲へ縮める */
		int gx0 = bx0 - 8 < 0 ? 0 : bx0 - 8, gy0 = by0 - 8 < 0 ? 0 : by0 - 8;
		int gx1 = bx1 + 8 > COMP_HUD_W - 1 ? COMP_HUD_W - 1 : bx1 + 8;
		int gy1 = by1 + 8 > COMP_HUD_H - 1 ? COMP_HUD_H - 1 : by1 + 8;
		int dx0 = COMP_HUD_W, dy0 = COMP_HUD_H, dx1 = -1, dy1 = -1;
		for (int y = gy0; y <= gy1; ++y) {
			for (int x = gx0; x <= gx1; ++x) {
				if ((hudPx[y * COMP_HUD_W + x] & 0xFFFFFFu) == (clear & 0xFFFFFFu)) continue;
				if (x < dx0) dx0 = x;
				if (y < dy0) dy0 = y;
				if (x > dx1) dx1 = x;
				if (y > dy1) dy1 = y;
			}
		}
		if (dx1 < 0) continue;
		int sw = dx1 - dx0 + 1, sh = dy1 - dy0 + 1;
		int dw = sw * scale, dh = sh * scale;
		int ox = (tx0 + tx1 + 1 - dw) / 2, oy = (ty0 + ty1 + 1 - dh) / 2;
		for (int y = 0; y < sh; ++y) {
			for (int x = 0; x < sw; ++x) {
				uint32_t px = hudPx[(dy0 + y) * COMP_HUD_W + dx0 + x];
				if ((px & 0xFFFFFFu) == (clear & 0xFFFFFFu)) continue;
				for (int sy = 0; sy < scale; ++sy) {
					for (int sx = 0; sx < scale; ++sx) {
						int nx = ox + x * scale + sx, ny = oy + y * scale + sy;
						if (nx >= 0 && nx < COMP_HUD_W && ny >= 0 && ny < COMP_HUD_H) {
							canvas[ny * COMP_HUD_W + nx] = px;
						}
					}
				}
			}
		}
	}
}

/* カード（タイトルカード）の取り込み（原本 card_take / card_backdrop の要点） */
static void compHudCardTake(struct mCore* c, const CJ* hud, const uint32_t* hudPx, uint32_t clear) {
	CJ* card = cjGet(hud, "card");
	if (!card || card->type != CJ_OBJ) return;
	int tile = (int) cjInt(cjGet(card, "tile"), 0);
	if (tile) {
		int tileMax = (int) cjInt(cjGet(card, "tileMax"), tile);
		int pal = (int) cjInt(cjGet(card, "pal"), -1);
		int prio1 = (int) cjInt(cjGet(card, "prio1"), 0);
		bool shown = false;
		for (int i = 0; i < 128 && !shown; ++i) {
			uint16_t a0 = (uint16_t) c->rawRead16(c, 0x07000000u + (uint32_t) i * 8, -1);
			if ((a0 & 0x300) == 0x200) continue;
			uint16_t a2 = (uint16_t) c->rawRead16(c, 0x07000000u + (uint32_t) i * 8 + 4, -1);
			int t = a2 & 0x3FF;
			if (t >= tile && t <= tileMax && (pal < 0 || (a2 >> 12) == pal) &&
			    (!prio1 || ((a2 >> 10) & 3) == prio1 - 1)) shown = true;
		}
		if (!shown) return;
	}
	bool whole = cjBool(cjGet(card, "whole"), false);
	if (whole) {
		int at = (int) cjInt(cjGet(card, "at"), 2);
		if (compHudFrames < at) return;
		if (!compCardBest) compCardBest = malloc(sizeof(uint32_t) * COMP_HUD_N);
		if (!compCardBest) return;
		memcpy(compCardBest, hudPx, sizeof(uint32_t) * COMP_HUD_N);
		compCardScore = 0;
		compCardHave = true;
		return;
	}
	/* 中央寄せの判定（原本 card_take）: y0..y1 の暗い画素の左右の寄り */
	int y0 = (int) cjInt(cjGet(card, "y0"), 0), y1 = (int) cjInt(cjGet(card, "y1"), 0);
	int lo = COMP_HUD_W, hi = -1;
	for (int y = y0 < 0 ? 0 : y0; y <= y1 && y < COMP_HUD_H; ++y) {
		for (int x = 0; x < COMP_HUD_W; ++x) {
			uint32_t p = hudPx[y * COMP_HUD_W + x];
			if ((p & 0xFFFFFFu) == (clear & 0xFFFFFFu)) continue;
			int luma = (int) (p & 0xFF) + (int) ((p >> 8) & 0xFF) + (int) ((p >> 16) & 0xFF);
			if (luma < 3 * 96) {
				if (x < lo) lo = x;
				if (x > hi) hi = x;
			}
		}
	}
	if (hi < 0 || lo < 2 || hi > COMP_HUD_W - 3) return;
	int off = abs(lo - (COMP_HUD_W - 1 - hi));
	if (compCardScore < 0 || off < compCardScore) {
		if (!compCardBest) compCardBest = malloc(sizeof(uint32_t) * COMP_HUD_N);
		if (!compCardBest) return;
		memcpy(compCardBest, hudPx, sizeof(uint32_t) * COMP_HUD_N);
		compCardScore = off;
	}
	/* 横の部分（原本 side_take） */
	CJ* side = cjGet(card, "side");
	if (side && side->type == CJ_ARR && cjArrLen(side) >= 4) {
		int sx0 = (int) cjInt(cjArrAt(side, 0), 0), sy0 = (int) cjInt(cjArrAt(side, 1), 0);
		int sx1 = (int) cjInt(cjArrAt(side, 2), 0), sy1 = (int) cjInt(cjArrAt(side, 3), 0);
		int top = -1, bot = -1;
		for (int y = sy0 < 0 ? 0 : sy0; y <= sy1 && y < COMP_HUD_H; ++y) {
			for (int x = sx0 < 0 ? 0 : sx0; x <= sx1 && x < COMP_HUD_W; ++x) {
				uint32_t p = hudPx[y * COMP_HUD_W + x];
				if ((p & 0xFFFFFFu) == (clear & 0xFFFFFFu)) continue;
				int luma = (int) (p & 0xFF) + (int) ((p >> 8) & 0xFF) + (int) ((p >> 16) & 0xFF);
				if (luma < 3 * 96) {
					if (top < 0) top = y;
					bot = y;
					break;
				}
			}
		}
		if (top >= sy0 + 2 && bot <= sy1 - 2) {
			int soff = abs((top - sy0) - (sy1 - bot));
			if (compCardSideScore < 0 || soff < compCardSideScore) {
				if (!compCardSide) compCardSide = malloc(sizeof(uint32_t) * COMP_HUD_N);
				if (compCardSide) {
					memcpy(compCardSide, hudPx, sizeof(uint32_t) * COMP_HUD_N);
					compCardSideScore = soff;
				}
			}
		}
	}
	if (off <= 1) {
		/* 横の最良分を重ねて確定 */
		if (compCardSide && compCardSideScore >= 0 && side && side->type == CJ_ARR && cjArrLen(side) >= 4) {
			int sx0 = (int) cjInt(cjArrAt(side, 0), 0), sy0 = (int) cjInt(cjArrAt(side, 1), 0);
			int sx1 = (int) cjInt(cjArrAt(side, 2), 0), sy1 = (int) cjInt(cjArrAt(side, 3), 0);
			for (int y = sy0 < 0 ? 0 : sy0; y <= sy1 && y < COMP_HUD_H; ++y) {
				for (int x = sx0 < 0 ? 0 : sx0; x <= sx1 && x < COMP_HUD_W; ++x) {
					compCardBest[y * COMP_HUD_W + x] = compCardSide[y * COMP_HUD_W + x];
				}
			}
		}
		compCardHave = true;
	}
}

static bool compHudCapture(const void* state) {
	CJ* hud = pj("hud");
	if (!hud || hud->type != CJ_OBJ) return false;
	struct mCore* c = compMapCore;
	if (!c->loadState(c, state)) return false;
	compRunFrames(c, 1);
	if (!compHudWasOn) {
		compHudFrames = 0;
		compHudBackValid = false;
		compCardScore = compCardSideScore = -1;
		compCardHave = false;
	}
	compHudWasOn = true;
	++compHudFrames;
	/* alt（もう一つの層）か */
	bool useAlt = false;
	CJ* alt = cjGet(hud, "alt");
	if (alt && alt->type == CJ_OBJ && cjArrLen(cjGet(alt, "on")) > 0 &&
	    compProbesMatch(c, cjGet(alt, "on"))) {
		useAlt = true;
	}
	const CJ* H = useAlt ? alt : hud;
	/* freeze / keep: 前回のキャンバスを保持する */
	bool frozen = false;
	if (cjArrLen(cjGet(hud, "freeze")) > 0 && compProbesMatch(c, cjGet(hud, "freeze"))) frozen = true;
	if (cjArrLen(cjGet(hud, "freezeOr")) > 0 && compProbesAny(c, cjGet(hud, "freezeOr"))) frozen = true;
	if (frozen) compHudFreezeLeft = (int) cjInt(cjGet(hud, "freezeTail"), 0);
	else if (compHudFreezeLeft > 0) { frozen = true; --compHudFreezeLeft; }
	bool kept = cjArrLen(cjGet(hud, "keep")) > 0 && compProbesMatch(c, cjGet(hud, "keep"));
	if ((frozen || kept) && compHudLastOk) {
		uint32_t* canvas = malloc(sizeof(uint32_t) * COMP_HUD_N);
		if (!canvas) return false;
		memcpy(canvas, compHudLastCanvas, sizeof(uint32_t) * COMP_HUD_N);
		uint32_t* frames[1] = { canvas };
		compPublish(frames, 1, COMP_HUD_W, COMP_HUD_H);
		return true;
	}
	/* scene（表彰台など）か */
	CJ* scene = cjGet(hud, "scene");
	bool isScene = scene && scene->type == CJ_OBJ && cjArrLen(cjGet(scene, "when")) > 0 &&
	               compProbesMatch(c, cjGet(scene, "when"));
	/* racing（layout が合う間）か */
	bool racing = false;
	if (!isScene) {
		CJ* layout = cjGet(hud, "layout");
		if (layout && cjArrLen(layout) > 0) racing = compProbesMatch(c, layout);
		long mapCnt = cjInt(cjGet(hud, "mapCnt"), 0);
		if (racing && mapCnt) {
			bool found = false;
			for (int bg = 0; bg < 4; ++bg) {
				uint16_t cnt = (uint16_t) c->rawRead16(c, 0x04000008u + (uint32_t) bg * 2, -1);
				if (cnt == mapCnt) found = true;
			}
			if (!found) racing = false;
		}
		int offTile = (int) cjInt(cjGet(hud, "offTile"), 0);
		if (racing && offTile && compHudTileShown(c, offTile)) racing = false;
	}
	/* HUD の絵 */
	uint32_t* hudPx = malloc(sizeof(uint32_t) * COMP_HUD_N);
	if (!hudPx) return false;
	uint32_t clear = 0;
	{
		CJ* splitObj = (CJ*) H;
		CJ* sceneObjs = isScene ? cjGet(scene, "objs") : NULL;
		if (sceneObjs) {
			/* scene の objs で分割する（bgMask 等は H のもの） */
			long bgMask = cjInt(cjGet(H, "bgMask"), 0);
			SpriteRule objs[12];
			int nObjs = compHudRules(sceneObjs, objs, 12);
			compHudRender(c, (unsigned) bgMask & 0xF, true, objs, nObjs, NULL, 0, hudPx);
			clear = compPal0Rgb(c);
		} else {
			compHudSplit(c, splitObj, hudPx, &clear);
		}
	}
	/* emptyIsOff: 絵が空なら HUD は出ていない */
	if (cjBool(cjGet(hud, "emptyIsOff"), false)) {
		bool any = false;
		for (int i = 0; i < COMP_HUD_N && !any; ++i) {
			any = (hudPx[i] & 0xFFFFFFu) != (clear & 0xFFFFFFu);
		}
		if (!any) { free(hudPx); compHudWasOn = false; return false; }
	}
	/* 部品キャッシュ（overMap 用）と各種取り込み */
	if (!isScene) compHudTakePieces(c, H, hudPx, clear);
	compHudCardTake(c, hud, hudPx, clear);
	compHudGameBackTake(c, hud);
	/* 背景の静止画 */
	bool wantBack = cjGet(hud, "backdrop") != NULL || cjGet(hud, "gameBack") != NULL;
	if (wantBack) {
		CJ* bw = cjGet(hud, "backdropWhen");
		bool whenSet = bw && cjArrLen(bw) > 0;
		bool whenOk = !whenSet || compProbesMatch(c, bw);
		uint32_t rk = compRoomKey(c);
		bool roomNew = compHudBackRoomSeen && rk != compHudBackRoom;
		if (whenSet && !whenOk) compHudBackValid = false;
		if (whenOk && (!compHudBackValid || (cjBool(cjGet(hud, "backdropFresh"), false) && roomNew))) {
			long grabMask = cjInt(cjGet(hud, "backdrop"), 0);
			if (!grabMask && cjGet(hud, "gameBack")) grabMask = cjInt(cjGet(cjGet(hud, "gameBack"), "bgMask"), 0);
			uint32_t* grab = malloc(sizeof(uint32_t) * COMP_HUD_N);
			if (grab) {
				compHudRender(c, (unsigned) grabMask & 0xF, false, NULL, 0, NULL, 0, grab);
				if (compGbHave && compGbPx) {
					uint32_t gc = compPal0Rgb(c);
					for (int i = 0; i < COMP_HUD_N; ++i) {
						if ((grab[i] & 0xFFFFFFu) == (gc & 0xFFFFFFu)) grab[i] = compGbPx[i];
					}
				}
				/* hud_make_backdrop: rows 行を全体へ伸ばし ×0.32、clear は黒 */
				int rows = (int) cjInt(cjGet(hud, "backdropRows"), 0);
				if (rows < 1) rows = COMP_HUD_H;
				if (rows > COMP_HUD_H) rows = COMP_HUD_H;
				int top = (int) cjInt(cjGet(hud, "backdropTop"), 0);
				if (top < 0) top = 0;
				if (top > rows - 1) top = rows - 1;
				bool grey = cjBool(cjGet(hud, "backdropGrey"), false);
				uint32_t gc = compPal0Rgb(c);
				if (!compHudBack) compHudBack = malloc(sizeof(uint32_t) * COMP_HUD_N);
				if (compHudBack) {
					for (int y = 0; y < COMP_HUD_H; ++y) {
						float fy = top + (y + 0.5f) * (rows - top) / COMP_HUD_H - 0.5f;
						int y0 = (int) fy;
						if (y0 < top) y0 = top;
						if (y0 > rows - 1) y0 = rows - 1;
						int y1 = y0 + 1;
						if (y1 > rows - 1) y1 = rows - 1;
						float wy = fy - y0;
						if (wy < 0) wy = 0;
						if (wy > 1) wy = 1;
						for (int x = 0; x < COMP_HUD_W; ++x) {
							uint32_t a = grab[y0 * COMP_HUD_W + x], b = grab[y1 * COMP_HUD_W + x];
							if ((a & 0xFFFFFFu) == (gc & 0xFFFFFFu)) a = 0xFF000000u;
							if ((b & 0xFFFFFFu) == (gc & 0xFFFFFFu)) b = 0xFF000000u;
							uint32_t out = 0xFF000000u;
							for (int sh = 0; sh < 24; sh += 8) {
								float v = (((a >> sh) & 0xFF) * (1 - wy) + ((b >> sh) & 0xFF) * wy) * 0.32f;
								out |= (uint32_t) v << sh;
							}
							if (grey) {
								unsigned r = out & 0xFF, g = (out >> 8) & 0xFF, bl = (out >> 16) & 0xFF;
								unsigned l = (r * 77 + g * 150 + bl * 29) >> 8;
								out = 0xFF000000u | (l << 16) | (l << 8) | l;
							}
							compHudBack[y * COMP_HUD_W + x] = out;
						}
					}
					compHudBackValid = true;
				}
				free(grab);
			}
		}
		compHudBackRoom = rk;
		compHudBackRoomSeen = true;
	}
	/* backdropHud: 背景が取れるまで部品は黒 */
	int dark = 0;
	if (cjBool(cjGet(hud, "backdropHud"), false) && !compHudBackValid) {
		long mx = cjInt(cjGet(hud, "backdropHudMax"), 0);
		dark = (!mx || compHudFrames < mx) ? 64 : 0;
	}
	/* ---- キャンバスの土台（原本 hud_compose の分岐順） ---- */
	uint32_t* canvas = malloc(sizeof(uint32_t) * COMP_HUD_N);
	if (!canvas) { free(hudPx); return false; }
	uint32_t plain = (cjGet(hud, "mapCnt") || cjBool(cjGet(hud, "black"), false)) ? 0xFF000000u : 0xFF1A1010u;
	bool baseDone = false;
	if (isScene) {
		for (int i = 0; i < COMP_HUD_N; ++i) canvas[i] = 0xFF000000u;
		if (compLogoPx) compHudDrawLogo(canvas, (COMP_HUD_W - compLogoW) / 2, (COMP_HUD_H - compLogoH) / 2);
		baseDone = true;
	} else if (useAlt && cjInt(cjGet(alt, "rows"), 0) > 0 && compHeldCanvasOk) {
		memcpy(canvas, compHeldCanvas, sizeof(uint32_t) * COMP_HUD_N);
		int rows = (int) cjInt(cjGet(alt, "rows"), 0);
		for (int y = 0; y < rows && y < COMP_HUD_H; ++y) {
			for (int x = 0; x < COMP_HUD_W; ++x) canvas[y * COMP_HUD_W + x] = plain;
		}
		baseDone = true;
	} else if ((useAlt ? cjBool(cjGet(alt, "mapBelow"), false) : cjBool(cjGet(hud, "mapBelow"), false)) &&
	           compLastMapPx && compLastMapW == COMP_HUD_W && compLastMapH == COMP_HUD_H) {
		memcpy(canvas, compLastMapPx, sizeof(uint32_t) * COMP_HUD_N);
		baseDone = true;
	} else if (cjBool(cjGet(hud, "logoBelow"), false) && cjGet(hud, "bgLive")) {
		compHudBgLive(c, hud, canvas);
		if (compLogoPx) {
			/* ロゴは地形の上に（原本 kbg_base） */
			int num = 1, den = 1;
			CJ* ls = cjGet(hud, "logoScale");
			if (ls && ls->type == CJ_ARR && cjArrLen(ls) >= 2) {
				num = (int) cjInt(cjArrAt(ls, 0), 1);
				den = (int) cjInt(cjArrAt(ls, 1), 1);
			}
			if (num < 1) num = 1;
			if (num > 16) num = 16;
			if (den < 1) den = 1;
			if (den > 16) den = 16;
			if (num == 1 && den == 1) {
				compHudDrawLogo(canvas, (COMP_HUD_W - compLogoW) / 2, COMP_HUD_H - compLogoH - 4);
			} else {
				int lw = compLogoW * num / (den ? den : 1), lh = compLogoH * num / (den ? den : 1);
				int ox = (COMP_HUD_W - lw) / 2, oy = COMP_HUD_H - lh - 4;
				/* 走査範囲は画面内へ締める（画面外は元々書かないだけで、ループだけが回っていた） */
				int xs = ox < 0 ? -ox : 0;
				int xe = lw < COMP_HUD_W - ox ? lw : COMP_HUD_W - ox;
				int ys = oy < 0 ? -oy : 0;
				int ye = lh < COMP_HUD_H - oy ? lh : COMP_HUD_H - oy;
				for (int y = ys; y < ye; ++y) {
					for (int x = xs; x < xe; ++x) {
						uint32_t px = compLogoPx[(y * den / (num ? num : 1)) * compLogoW + x * den / (num ? num : 1)];
						int xx = ox + x, yy = oy + y;
						if (px && xx >= 0 && xx < COMP_HUD_W && yy >= 0 && yy < COMP_HUD_H) {
							canvas[yy * COMP_HUD_W + xx] = px;
						}
					}
				}
			}
		}
		baseDone = true;
	} else if (cjBool(cjGet(hud, "logoBelow"), false) || cjBool(cjGet(hud, "logoBehind"), false)) {
		for (int i = 0; i < COMP_HUD_N; ++i) canvas[i] = plain;
		if (compHeldPic && compHeldPicN > 0) {
			CJ* held = cjGet(hud, "held");
			int at = (int) cjInt(cjGet(held, "at"), 0);
			int hy0 = (int) cjInt(cjGet(held, "y0"), 0);
			/* 貼り付け範囲は画面内へ事前に締める（下限は保持絵の行数まで、上限は画面下端まで） */
			if (at < -compHeldPicN) at = -compHeldPicN;
			if (at > COMP_HUD_H) at = COMP_HUD_H;
			for (int y = at < 0 ? -at : 0; y < compHeldPicN && at + y < COMP_HUD_H; ++y) {
				for (int x = 0; x < COMP_HUD_W; ++x) {
					canvas[(at + y) * COMP_HUD_W + x] = compHeldPic[y * COMP_HUD_W + x] | 0xFF000000u;
				}
			}
			/* held.over: 取り込み済みマップの数字を重ねる */
			CJ* over = cjGet(held, "over");
			if (over && over->type == CJ_OBJ && compLastMapPx) {
				int ox0 = (int) cjInt(cjGet(over, "x0"), 0), oy0 = (int) cjInt(cjGet(over, "y0"), 0);
				int ox1 = (int) cjInt(cjGet(over, "x1"), 0), oy1 = (int) cjInt(cjGet(over, "y1"), 0);
				if (ox0 < 0) ox0 = 0;
				if (oy0 < 0) oy0 = 0;
				if (ox1 > COMP_HUD_W - 1) ox1 = COMP_HUD_W - 1;
				if (oy1 > COMP_HUD_H - 1) oy1 = COMP_HUD_H - 1;
				uint32_t fill = compRgbToFb((uint32_t) cjInt(cjGet(over, "fill"), 0));
				uint32_t key = compRgbToFb((uint32_t) cjInt(cjGet(over, "key"), 0));
				for (int y = oy0; y <= oy1 && y < COMP_HUD_H; ++y) {
					for (int x = ox0; x <= ox1 && x < COMP_HUD_W; ++x) {
						if (x >= 0 && y >= 0) canvas[y * COMP_HUD_W + x] = fill;
					}
				}
				int mw = ox1 - ox0 + 1, mh = oy1 - oy0 + 1;
				for (int y = 0; y < mh && y < compLastMapH; ++y) {
					for (int x = 0; x < mw && x < compLastMapW; ++x) {
						uint32_t px = compLastMapPx[y * compLastMapW + x];
						int xx = ox1 - mw + 1 + x, yy = oy0 + y;
						if ((px & 0xFFFFFFu) != (key & 0xFFFFFFu) && xx >= 0 && yy >= 0 && xx < COMP_HUD_W && yy < COMP_HUD_H) {
							canvas[yy * COMP_HUD_W + xx] = px;
						}
					}
				}
				(void) hy0;
			}
		} else if (compLogoPx) {
			int rows = (int) cjInt(cjGet(hud, "rows"), 0);
			int logoTop = (int) cjInt(cjGet(hud, "logoTop"), 0);
			int logoAbove = (int) cjInt(cjGet(hud, "logoAbove"), 0);
			int oy = COMP_HUD_H - compLogoH - 4;
			if (logoTop) oy = rows + logoTop;
			else if (rows) oy = rows + (COMP_HUD_H - rows - compLogoH) / 2;
			if (logoAbove) oy = logoAbove - compLogoH;
			if (oy < 0) oy = 0;
			int ox = (COMP_HUD_W - compLogoW) / 2;
			if (cjGet(hud, "logoLeft")) ox = (int) cjInt(cjGet(hud, "logoLeft"), 0);
			compHudDrawLogo(canvas, ox, oy);
		}
		baseDone = true;
	} else if (compHudBackValid) {
		memcpy(canvas, compHudBack, sizeof(uint32_t) * COMP_HUD_N);
		baseDone = true;
	} else if (compCardHave && compCardBest) {
		uint32_t cc = compPal0Rgb(c);
		bool whole = cjBool(cjGet(cjGet(hud, "card"), "whole"), false);
		for (int i = 0; i < COMP_HUD_N; ++i) {
			uint32_t px = compCardBest[i];
			canvas[i] = (!whole && (px & 0xFFFFFFu) == (cc & 0xFFFFFFu)) ? 0xFF000000u : (px | 0xFF000000u);
		}
		baseDone = true;
	}
	if (!baseDone) {
		for (int i = 0; i < COMP_HUD_N; ++i) canvas[i] = plain;
	}
	/* gameBack の lift は土台の上、部品の下 */
	compHudGameBackLift(c, hud, hudPx, clear, canvas);
	/* mapTitleRows: マップ絵の題行を上へ、部品はその分下へ */
	int titleDy = 0;
	int mtRows = (int) cjInt(cjGet(hud, "mapTitleRows"), 0);
	if (mtRows > 0 && compLastMapPx && compLastMapW == COMP_HUD_W) {
		int n = mtRows < compLastMapH ? mtRows : compLastMapH;
		for (int y = 0; y < n; ++y) {
			memcpy(&canvas[y * COMP_HUD_W], &compLastMapPx[y * compLastMapW], sizeof(uint32_t) * COMP_HUD_W);
		}
		titleDy = n + 2;
	}
	/* ---- 部品の配置（原本 hud_moves + 主描画ループ） ---- */
	const CJ* movesIn = NULL;
	if (isScene) movesIn = cjGet(scene, "moves");
	else if (racing) movesIn = cjGet(H, "moves");
	if (!isScene && useAlt && alt && cjGet(alt, "moves")) movesIn = cjGet(alt, "moves");
	if (useAlt && alt && cjInt(cjGet(alt, "rows"), 0) > 0) movesIn = NULL;
	/* モザイク: 部品の箱をブロック境界へ */
	int mosV = ((compRead(c, 0x0400004C, 2) >> 4) & 15) + 1;
	bool moving[HUD_MOVES] = { false };
	int mdx[HUD_MOVES] = { 0 }, mdy[HUD_MOVES] = { 0 };
	int mlo[HUD_MOVES] = { 0 }, mtop[HUD_MOVES] = { 0 };
	const CJ* mvArr[HUD_MOVES] = { NULL };
	int nMoves = 0;
	if (movesIn) {
		for (CJ* mv = movesIn->child; mv && nMoves < HUD_MOVES; mv = mv->next) mvArr[nMoves++] = mv;
	} else if (!isScene) {
		/* moves が効かない場面では always の部品だけ */
		CJ* all = cjGet(H, "moves");
		for (CJ* mv = all ? all->child : NULL; mv && nMoves < HUD_MOVES; mv = mv->next) {
			if (cjBool(cjGet(mv, "always"), false)) mvArr[nMoves++] = mv;
		}
		if (!nMoves) nMoves = 0;
	}
	for (int m = 0; m < nMoves; ++m) {
		const CJ* mv = mvArr[m];
		int how = cjChar(cjGet(mv, "how"), 0), vhow = cjChar(cjGet(mv, "vhow"), 0);
		bool toGame = cjBool(cjGet(mv, "toGame"), false);
		if (!how && !vhow && !toGame) continue;
		int ifTile = (int) cjInt(cjGet(mv, "ifTile"), 0);
		if (ifTile && !compHudTileShown(c, ifTile)) continue;
		int x0 = (int) cjInt(cjGet(mv, "x0"), 0), y0 = (int) cjInt(cjGet(mv, "y0"), 0);
		int x1 = (int) cjInt(cjGet(mv, "x1"), 0), y1 = (int) cjInt(cjGet(mv, "y1"), 0);
		if (mosV > 1) {
			if (y0 > 0) y0 = (y0 + mosV - 1) / mosV * mosV;
			if (y1 < COMP_HUD_H - 1) y1 = (y1 + mosV) / mosV * mosV - 1;
		}
		int lo = COMP_HUD_W, hi = -1, top = COMP_HUD_H, bot = -1;
		for (int y = y0 < 0 ? 0 : y0; y <= y1 && y < COMP_HUD_H; ++y) {
			for (int x = x0 < 0 ? 0 : x0; x <= x1 && x < COMP_HUD_W; ++x) {
				if ((hudPx[y * COMP_HUD_W + x] & 0xFFFFFFu) == (clear & 0xFFFFFFu)) continue;
				if (x < lo) lo = x;
				if (x > hi) hi = x;
				if (y < top) top = y;
				if (y > bot) bot = y;
			}
		}
		if (hi < 0) continue;
		moving[m] = true;
		int tx = (int) cjInt(cjGet(mv, "x"), 0), ty = (int) cjInt(cjGet(mv, "y"), 0);
		mdx[m] = how == 'C' ? tx - (lo + hi) / 2 : how == 'R' ? tx - hi : how == 'L' ? tx - lo : 0;
		mdy[m] = vhow == 'M' ? ty - (top + bot) / 2 : vhow == 'B' ? ty - bot : vhow == 'T' ? ty - top : vhow == 'F' ? ty : 0;
		int scale = (int) cjInt(cjGet(mv, "scale"), 0);
		if (scale > 1 && !toGame) {
			int w = (hi - lo + 1) * scale, hh = (bot - top + 1) * scale;
			mdx[m] = (how == 'C' ? tx - w / 2 : how == 'R' ? tx - w + 1 : how == 'L' ? tx : lo) - lo;
			mdy[m] = (vhow == 'M' ? ty - hh / 2 : vhow == 'B' ? ty - hh + 1 : vhow == 'T' ? ty : vhow == 'F' ? top + ty : top) - top;
		}
		mlo[m] = lo;
		mtop[m] = top;
	}
	/* under: 自分の欄の上にある「動かないもの」の下へ */
	for (int m = 0; m < nMoves; ++m) {
		const CJ* mv = mvArr[m];
		int under = (int) cjInt(cjGet(mv, "under"), 0);
		if (!moving[m] || !under) continue;
		int x0 = (int) cjInt(cjGet(mv, "x0"), 0), y0 = (int) cjInt(cjGet(mv, "y0"), 0);
		int x1 = (int) cjInt(cjGet(mv, "x1"), 0);
		int ulo = COMP_HUD_W, ubot = -1;
		for (int y = 0; y < y0 && y < COMP_HUD_H; ++y) {
			for (int x = x0 < 0 ? 0 : x0; x <= x1 && x < COMP_HUD_W; ++x) {
				if ((hudPx[y * COMP_HUD_W + x] & 0xFFFFFFu) == (clear & 0xFFFFFFu)) continue;
				bool other = false;
				for (int k = 0; k < nMoves && !other; ++k) {
					if (k == m || !moving[k]) continue;
					int ox0 = (int) cjInt(cjGet(mvArr[k], "x0"), 0), oy0 = (int) cjInt(cjGet(mvArr[k], "y0"), 0);
					int ox1 = (int) cjInt(cjGet(mvArr[k], "x1"), 0), oy1 = (int) cjInt(cjGet(mvArr[k], "y1"), 0);
					other = x >= ox0 && x <= ox1 && y >= oy0 && y <= oy1;
				}
				if (!other) {
					if (x < ulo) ulo = x;
					if (y > ubot) ubot = y;
				}
			}
		}
		if (ubot >= 0) {
			mdx[m] = ulo - mlo[m];
			mdy[m] = ubot + 1 + under - mtop[m];
		}
	}
	/* 看板（sign）: 中にだけ描かれていれば看板が出ている */
	bool sign = false;
	CJ* signJ = cjGet(hud, "sign");
	int sgx0 = 0, sgy0 = 0, sgx1 = -1, sgy1 = -1;
	if (racing && signJ && signJ->type == CJ_OBJ) {
		sgx0 = (int) cjInt(cjGet(signJ, "x0"), 0);
		sgy0 = (int) cjInt(cjGet(signJ, "y0"), 0);
		sgx1 = (int) cjInt(cjGet(signJ, "x1"), 0);
		sgy1 = (int) cjInt(cjGet(signJ, "y1"), 0);
		if (sgx1 > sgx0) {
			bool inside = false, beside = false;
			for (int y = sgy0 < 0 ? 0 : sgy0; y <= sgy1 && y < COMP_HUD_H && !beside; ++y) {
				for (int x = sgx0 - 40 < 0 ? 0 : sgx0 - 40; x <= sgx1 + 40 && x < COMP_HUD_W; ++x) {
					if ((hudPx[y * COMP_HUD_W + x] & 0xFFFFFFu) == (clear & 0xFFFFFFu)) continue;
					if (x >= sgx0 && x <= sgx1) inside = true;
					else beside = true;
				}
			}
			sign = inside && !beside;
		}
	}
	/* 大きな地図（racing 時） */
	bool bigMap = false;
	int bx0 = 0, by0 = 0, bx1 = -1, by1 = -1;
	CJ* mapJ = cjGet(hud, "map");
	if (racing && mapJ && mapJ->type == CJ_OBJ) {
		int mx0 = (int) cjInt(cjGet(mapJ, "x0"), 0), my0 = (int) cjInt(cjGet(mapJ, "y0"), 0);
		int mx1 = (int) cjInt(cjGet(mapJ, "x1"), 0), my1 = (int) cjInt(cjGet(mapJ, "y1"), 0);
		if (mx0 < 0) mx0 = 0;
		if (my0 < 0) my0 = 0;
		if (mx1 > COMP_HUD_W - 1) mx1 = COMP_HUD_W - 1;
		if (my1 > COMP_HUD_H - 1) my1 = COMP_HUD_H - 1;
		CJ* mapAt = cjGet(hud, "mapAt");
		bool hasAt = mapAt && mapAt->type == CJ_OBJ && cjInt(cjGet(mapAt, "scale"), 0) != 0;
		/* mapAt.with のスプライトが無い間は地図は出ていない */
		bool away = false;
		if (hasAt) {
			SpriteRule with;
			compRuleFromJson(cjGet(mapAt, "with"), &with);
			if (!compHudRuleEmpty(&with) && !compHudRuleShown(c, &with)) away = true;
		}
		if (!away && mx1 > mx0) {
			if (compHudFrames <= 8 || !compHudMapFound || compHudFrames <= compHudMapFoundAge + 8 || hasAt) {
				for (int y = my0; y <= my1; ++y) {
					for (int x = mx0; x <= mx1; ++x) {
						if ((hudPx[y * COMP_HUD_W + x] & 0xFFFFFFu) == (clear & 0xFFFFFFu)) continue;
						if (!compHudMapFound) {
							compHudMapBox[0] = compHudMapBox[2] = x;
							compHudMapBox[1] = compHudMapBox[3] = y;
							compHudMapFound = true;
							compHudMapFoundAge = compHudFrames > 8 ? compHudFrames : 0;
						}
						if (x < compHudMapBox[0]) compHudMapBox[0] = x;
						if (x > compHudMapBox[2]) compHudMapBox[2] = x;
						if (y < compHudMapBox[1]) compHudMapBox[1] = y;
						if (y > compHudMapBox[3]) compHudMapBox[3] = y;
					}
				}
			}
			bigMap = compHudMapFound;
			if (hasAt && compHudMapFound) {
				bx0 = compHudMapBox[0]; by0 = compHudMapBox[1];
				bx1 = compHudMapBox[2]; by1 = compHudMapBox[3];
			} else if (compHudMapFound) {
				bx0 = compHudMapBox[0] - 2 < mx0 ? mx0 : compHudMapBox[0] - 2;
				by0 = compHudMapBox[1] - 2 < my0 ? my0 : compHudMapBox[1] - 2;
				bx1 = compHudMapBox[2] + 2 > mx1 ? mx1 : compHudMapBox[2] + 2;
				by1 = compHudMapBox[3] + 2 > my1 ? my1 : compHudMapBox[3] + 2;
			}
			/* holdTile: 描かれていない間の地図を保持 */
			CJ* ma = cjGet(hud, "mapAt");
			if (bigMap && ma && cjBool(cjGet(ma, "holdTile"), false)) {
				if (!compHudMapHeld) compHudMapHeld = malloc(sizeof(uint32_t) * COMP_HUD_N);
				if (compHudMapHeld) {
					bool anyLit = false;
					for (int y = by0; y <= by1 && !anyLit; ++y) {
						for (int x = bx0; x <= bx1; ++x) {
							if ((hudPx[y * COMP_HUD_W + x] & 0xFFFFFFu) != (clear & 0xFFFFFFu)) anyLit = true;
						}
					}
					if (anyLit) {
						memcpy(compHudMapHeld, hudPx, sizeof(uint32_t) * COMP_HUD_N);
						compHudMapUndrawn = 0;
					} else {
						++compHudMapUndrawn;
					}
				}
			}
		}
	}
	/* mapAt.under のときは地図を部品の下へ */
	CJ* mapAtJ = cjGet(hud, "mapAt");
	bool mapUnder = bigMap && mapAtJ && cjBool(cjGet(mapAtJ, "under"), false) &&
	                cjInt(cjGet(mapAtJ, "scale"), 0) == 2;
	/* 大きな地図を描くラムダ相当（2倍座標の map_place を 1 倍へ写す） */
	#define COMP_HUD_DRAW_MAP() do { \
		int mw = bx1 - bx0 + 1, mh = by1 - by0 + 1; \
		int fx0 = 49, fy0 = 34, fx1 = 229, fy1 = 154; \
		CJ* fit = cjGet(hud, "mapFit"); \
		if (fit && fit->type == CJ_OBJ && cjInt(cjGet(fit, "x1"), 0) > cjInt(cjGet(fit, "x0"), 0)) { \
			fx0 = (int) cjInt(cjGet(fit, "x0"), 0); fy0 = (int) cjInt(cjGet(fit, "y0"), 0); \
			fx1 = (int) cjInt(cjGet(fit, "x1"), 0); fy1 = (int) cjInt(cjGet(fit, "y1"), 0); \
		} \
		int q = (mw * 2 <= fx1 - fx0 && mh * 2 <= fy1 - fy0) ? 4 : 3; \
		int cx2 = fx0 + fx1, cy2 = fy0 + fy1; \
		CJ* ma = cjGet(hud, "mapAt"); \
		if (ma && ma->type == CJ_OBJ && cjInt(cjGet(ma, "scale"), 0)) { \
			q = (int) cjInt(cjGet(ma, "scale"), 0) * 2; \
			cx2 = (int) cjInt(cjGet(ma, "cx"), 0) * 2; \
			cy2 = (int) cjInt(cjGet(ma, "bottom"), 0) * 2 + 2 - mh * q / 2; \
		} \
		int tx2 = cx2 - mw * q / 2; \
		if (tx2 < 0) tx2 = 0; \
		if (tx2 > 480 - mw * q) tx2 = 480 - mw * q; \
		int ty2 = cy2 - mh * q / 2; \
		if (ty2 < 0) ty2 = 0; \
		if (ty2 > 320 - mh * q) ty2 = 320 - mh * q; \
		for (int Y = 0; Y < COMP_HUD_H; ++Y) { \
			for (int X = 0; X < COMP_HUD_W; ++X) { \
				int hx = X * 2 - tx2, hy = Y * 2 - ty2; \
				if (hx < 0 || hy < 0 || hx >= mw * q || hy >= mh * q) continue; \
				uint32_t col = hudPx[(by0 + hy / q) * COMP_HUD_W + bx0 + hx / q]; \
				if (compHudMapHeld && compHudMapUndrawn <= 3 && \
				    (col & 0xFFFFFFu) == (clear & 0xFFFFFFu)) col = compHudMapHeld[(by0 + hy / q) * COMP_HUD_W + bx0 + hx / q]; \
				if ((col & 0xFFFFFFu) == (clear & 0xFFFFFFu)) continue; \
				canvas[Y * COMP_HUD_W + X] = compHudDark(col, dark); \
			} \
		} \
	} while (0)
	if (mapUnder) COMP_HUD_DRAW_MAP();
	/* 主描画ループ: 行ごとに箱で切り、ずらして描く */
	int rowsNow = useAlt && alt ? (int) cjInt(cjGet(alt, "rows"), 0) : (int) cjInt(cjGet(hud, "rows"), 0);
	for (int y = 0; y < COMP_HUD_H; ++y) {
		if (rowsNow && y >= rowsNow) break;
		bool signRow = sign && y >= sgy0 && y <= sgy1;
		bool mapRow = bigMap && y >= by0 && y <= by1;
		int cuts[2 * HUD_MOVES + 6], nCuts = 0;
		cuts[nCuts++] = 0;
		for (int m = 0; m < nMoves; ++m) {
			if (!moving[m]) continue;
			int x0 = (int) cjInt(cjGet(mvArr[m], "x0"), 0), x1 = (int) cjInt(cjGet(mvArr[m], "x1"), 0);
			int y0 = (int) cjInt(cjGet(mvArr[m], "y0"), 0), y1 = (int) cjInt(cjGet(mvArr[m], "y1"), 0);
			if (y >= y0 && y <= y1) { cuts[nCuts++] = x0; cuts[nCuts++] = x1 + 1; }
		}
		if (signRow) { cuts[nCuts++] = sgx0; cuts[nCuts++] = sgx1 + 1; }
		if (mapRow) { cuts[nCuts++] = bx0; cuts[nCuts++] = bx1 + 1; }
		cuts[nCuts++] = COMP_HUD_W;
		for (int i = 1; i < nCuts; ++i) {
			int v = cuts[i], j = i;
			for (; j > 0 && cuts[j - 1] > v; --j) cuts[j] = cuts[j - 1];
			cuts[j] = v;
		}
		for (int seg = 0; seg + 1 < nCuts; ++seg) {
			int a = cuts[seg] < 0 ? 0 : cuts[seg], b = cuts[seg + 1] > COMP_HUD_W ? COMP_HUD_W : cuts[seg + 1];
			if (a >= b) continue;
			if (signRow && a >= sgx0 && a <= sgx1) continue;
			if (mapRow && a >= bx0 && a <= bx1) continue;
			int dx = 0, dy = 0, sc = 1, slo = 0, stop = 0;
			bool toGame = false;
			for (int m = 0; m < nMoves; ++m) {
				if (!moving[m]) continue;
				int x0 = (int) cjInt(cjGet(mvArr[m], "x0"), 0), x1 = (int) cjInt(cjGet(mvArr[m], "x1"), 0);
				if (a >= x0 && a <= x1) {
					dx = mdx[m]; dy = mdy[m];
					toGame = cjBool(cjGet(mvArr[m], "toGame"), false);
					int s = (int) cjInt(cjGet(mvArr[m], "scale"), 0);
					if (s > 16) s = 16;
					if (s > 1 && !toGame) { sc = s; slo = mlo[m]; stop = mtop[m]; }
					break;
				}
			}
			if (toGame) continue;
			if (sc > 1) {
				for (int x = a; x < b; ++x) {
					uint32_t px = hudPx[y * COMP_HUD_W + x];
					if ((px & 0xFFFFFFu) == (clear & 0xFFFFFFu)) continue;
					int ox = slo + dx + (x - slo) * sc, oy = stop + dy + (y - stop) * sc + titleDy;
					for (int j = 0; j < sc; ++j) {
						int yy = oy + j;
						if (yy < 0 || yy >= COMP_HUD_H) continue;
						for (int xx = ox < 0 ? 0 : ox; xx < ox + sc && xx < COMP_HUD_W; ++xx) {
							canvas[yy * COMP_HUD_W + xx] = compHudDark(px, dark);
						}
					}
				}
				continue;
			}
			int ny = y + dy + titleDy;
			if (ny < 0 || ny >= COMP_HUD_H) continue;
			int lo2 = a < -dx ? -dx : a, hi2 = b > COMP_HUD_W - dx ? COMP_HUD_W - dx : b;
			for (int x = lo2; x < hi2; ++x) {
				uint32_t px = hudPx[y * COMP_HUD_W + x];
				if ((px & 0xFFFFFFu) == (clear & 0xFFFFFFu)) continue;
				canvas[ny * COMP_HUD_W + x + dx] = compHudDark(px, dark);
			}
		}
	}
	if (bigMap && !mapUnder) COMP_HUD_DRAW_MAP();
	#undef COMP_HUD_DRAW_MAP
	free(hudPx);
	/* 保持キャンバスの更新 */
	if (!compHudLastCanvas) compHudLastCanvas = malloc(sizeof(uint32_t) * COMP_HUD_N);
	if (compHudLastCanvas) {
		memcpy(compHudLastCanvas, canvas, sizeof(uint32_t) * COMP_HUD_N);
		compHudLastOk = true;
	}
	if (!useAlt) {
		if (!compHeldCanvas) compHeldCanvas = malloc(sizeof(uint32_t) * COMP_HUD_N);
		if (compHeldCanvas) {
			memcpy(compHeldCanvas, canvas, sizeof(uint32_t) * COMP_HUD_N);
			compHeldCanvasOk = true;
		}
	}
	uint32_t* frames[1] = { canvas };
	compPublish(frames, 1, COMP_HUD_W, COMP_HUD_H);
	return true;
}

/* ---------- スナップ ---------- */
static bool compSnapCapture(const void* state) {
	CJ* snap = pj("snap");
	if (!snap || snap->type != CJ_OBJ) return false;
	if (!compMapCore->loadState(compMapCore, state)) return false;
	/* revert: 行のプローブが全部合えば、その alt を2本目のメモリへ書き戻す */
	CJ* revert = cjGet(snap, "revert");
	for (CJ* row = revert ? revert->child : NULL; row; row = row->next) {
		if (row->type != CJ_ARR) continue;
		bool all = true;
		for (CJ* m = row->child; m; m = m->next) {
			if (cjInt(cjGet(m, "addr"), 0) && !compProbeOne(compMapCore, m)) { all = false; break; }
		}
		if (!all) continue;
		for (CJ* m = row->child; m; m = m->next) {
			uint32_t addr = (uint32_t) cjInt(cjGet(m, "addr"), 0);
			if (!addr) continue;
			uint32_t alt = (uint32_t) cjInt(cjGet(m, "alt"), 0);
			int size = (int) cjInt(cjGet(m, "size"), 1);
			if (size == 2) compMapCore->rawWrite16(compMapCore, addr, -1, (uint16_t) alt);
			else if (size == 4) compMapCore->rawWrite32(compMapCore, addr, -1, alt);
			else compMapCore->rawWrite8(compMapCore, addr, -1, (uint8_t) alt);
		}
	}
	compRunFrames(compMapCore, 1);
	uint32_t key = compRgbToFb((uint32_t) cjInt(cjGet(snap, "keyRgb"), 0));
	uint32_t back = compRgbToFb((uint32_t) cjInt(cjGet(snap, "backdrop"), 0));
	uint32_t* frame = malloc(sizeof(uint32_t) * (size_t) COMP_GBA_W * COMP_GBA_H);
	if (!frame) return false;
	for (int y = 0; y < COMP_GBA_H; ++y) {
		for (int x = 0; x < COMP_GBA_W; ++x) {
			uint32_t px = compMapVideo[y * MAX_W + x];
			frame[y * COMP_GBA_W + x] = (px == key) ? back : px;
		}
	}
	uint32_t* frames[1] = { frame };
	compPublish(frames, 1, COMP_GBA_W, COMP_GBA_H);
	return true;
}

/* ======================================================================
 * GBA DS 原本コード（profiles.c のゲーム固有部）の取り込み
 *
 * 原本 profiles.c の実装部（カスタム合成・仮想アドレス・ライブビュー等、
 * テーブル部を除く）を gbads/gbads_profiles.inc としてそのまま取り込み、
 * 原本 emu.h の API を当方の mCore で受ける shim をここに置く。
 * プロファイル JSON の "@fn" 名は gbads/gbads_dispatch.inc の表で解決する。
 *
 * 原本との違い（仕組みとして残る差異）:
 *  - emu_hide_sprites / emu_keep_sprites は原本ではレンダラの描画線フックで
 *    常時効くが、当方は emu_frame の前後で OAM を書き換えて戻す方式で
 *    同じ絵を作る（アフィンの二倍サイズ等の縁は描画結果が異なる場合がある）。
 *  - emu_hud_place / emu_mark_backdrop は原本 mGBA 版でも上画面側だけの
 *    仕組み（mark_backdrop は mGBA では空）なので、当方でも何もしない。
 *  - emu_sync_work は常に true（当方の取り込みは元々ワーカースレッドで
 *    同期実行されるため、原本の「同期で回す」側が常時選ばれる）。
 * ====================================================================== */
#include "gbads/profiles.h"
#include "gbads/mapcap.h"

typedef const char* (*CompComposeFn)(Emu*, const void*, uint32_t*, int, int);
typedef const char* (*CompPagesFn)(Emu*, const void*, uint32_t* const*, int*, int*, int, int);
typedef const uint32_t* (*CompLiveFn)(Emu*, const char*);
typedef int (*CompHoldFn)(Emu*);
typedef uint32_t (*CompVirtFn)(Emu*, uint32_t);

/* 現在のプロファイルで解決した関数（compGbadsResolve が設定） */
static CompComposeFn compFnCompose = NULL;
static CompPagesFn compFnPages = NULL;
static CompLiveFn compFnLive = NULL;
static CompHoldFn compFnHold = NULL;
static CompVirtFn compFnVirt = NULL;
static bool compViewAlt = false;      /* GEN-14: もう一つの見え方を表示中 */
static bool compShowingView = false;  /* 合成画面が表示中 */
static int compPageOffset = 0;        /* ページの手動送り（トグル） */
static long compPageAge = 0;          /* ページ自動送りの経過（フレーム概算） */
static int compHoldNow = -1;          /* 直近の holdPage 評価結果 */
static int64_t compLastLiveNs = 0;
static int64_t compLastSnapNs = 0;    /* snap 経路の前回取り込み */
/* GBA DS 型（composePages）の表示可否。取り込みができている間だけ、
 * 取り込んだ画面を出してよいことを表す。取り込みができていない間は
 * 最後のフレームもロゴの仮画面も出さないためのもので、判定は表示側が
 * companionMapInfo の [7] で読む。composePages 以外のプロファイルでは
 * 使わない（常に表示可） */
static bool compPkLive = false;
static bool compPkEverOk = false;     /* この開始・表示の間に一度でも取り込みが成功したか */
static int64_t compPkFailSinceNs = 0; /* 今の連続した失敗が始まった時刻。0 = 失敗は続いていない */
/* 取り込みの失敗がこの時間続いたら表示を止める（猶予）。失敗する取り込みは
 * 短時間で終わるため回数では測れず、時間で測る。通常の遊行では、部屋の
 * 移動（ワープ）の最中に当たった写しでだけ短く失敗が続く（ハーネス実測で
 * 1秒強）。それより長く失敗が続くのは、戦闘・イベント等で取り込み自体が
 * できない状態であり、その場合はこの時間が過ぎた時点で最後のフレームも
 * 消える */
#define COMP_PK_HIDE_DELAY_NS 3000000000ll

/* composePages の取り込み1回の成否を表示可否へ写す（監視スレッドから呼ぶ） */
static void compPkNoteResult(bool ok) {
	if (ok) {
		compPkLive = true;
		compPkEverOk = true;
		compPkFailSinceNs = 0;
		return;
	}
	int64_t now = compNowNs();
	if (compPkFailSinceNs == 0) compPkFailSinceNs = now;
	if (now - compPkFailSinceNs >= COMP_PK_HIDE_DELAY_NS) compPkLive = false;
}
/* 下画面のコンパニオン表示が開いているか。判定の正本は画面側の
 * companionMode（SecondScreenPanel）で、ここは companionMapSetOpen で
 * 写される値。開いていない間は、状態の丸ごと写し（compCopyMainState）を
 * 伴う取り込み経路を一切走らせない（本体の生産を止めないため） */
static bool compUiOpen = false;
static uint32_t compRomCrcCache = 0;
static bool compRomCrcDone = false;

static uint32_t compCrc32(const uint8_t* data, size_t n) {
	uint32_t crc = 0xFFFFFFFFu;
	for (size_t i = 0; i < n; ++i) {
		crc ^= data[i];
		for (int k = 0; k < 8; ++k) crc = (crc >> 1) ^ (0xEDB88320u & (uint32_t) -(int) (crc & 1));
	}
	return crc ^ 0xFFFFFFFFu;
}

static uint32_t compRomCrc(void) {
	if (compRomCrcDone) return compRomCrcCache;
	compRomCrcDone = true;
	compRomCrcCache = 0;
	if (!compRomPath) return 0;
	FILE* f = fopen(compRomPath, "rb");
	if (!f) return 0;
	uint8_t buf[65536];
	size_t n;
	uint32_t crc = 0xFFFFFFFFu;
	while ((n = fread(buf, 1, sizeof(buf), f)) > 0) {
		for (size_t i = 0; i < n; ++i) {
			crc ^= buf[i];
			for (int k = 0; k < 8; ++k) crc = (crc >> 1) ^ (0xEDB88320u & (uint32_t) -(int) (crc & 1));
		}
	}
	fclose(f);
	compRomCrcCache = crc ^ 0xFFFFFFFFu;
	return compRomCrcCache;
}

/* ---------- スプライト規則の照合（原本 emu.c hidden() / hud.c oam_rule_match） ---------- */
static bool compSpriteRuleMatch(const SpriteRule* r, uint16_t a0, uint16_t a1, uint16_t a2) {
	if ((a0 & 0x300) == 0x200 || (a0 >> 14) == 3 || ((a0 >> 10) & 3) == 2) return false;
	int x = (int) ((uint32_t) a1 << 23) >> 23;
	int y = a0 & 0xFF;
	if (y >= 160) y -= 256;
	int tile = a2 & 0x3FF, prio = (a2 >> 10) & 3, pal = a2 >> 12;
	if (x < r->x0 || x > r->x1 || y < r->y0 || y > r->y1) return false;
	if (tile < r->tileMin || tile > r->tileMax) return false;
	if (r->prio >= 0 && prio != r->prio) return false;
	if (r->palMask && !(r->palMask & (1u << pal))) return false;
	if (r->tagged && ((a0 & 0x100) || !(a1 & r->tagged))) return false;
	if (r->shapes && !(r->shapes & (1u << (((a0 >> 14) & 3) * 4 + ((a1 >> 14) & 3))))) return false;
	if (r->modes && !(r->modes & (1u << ((a0 >> 10) & 3)))) return false;
	if (r->plain && (a0 & 0x100)) return false;
	return true;
}

static void compRuleFromJson(const CJ* j, SpriteRule* r) {
	memset(r, 0, sizeof(*r));
	if (!j) { r->prio = -1; return; }
	r->x0 = (int) cjInt(cjGet(j, "x0"), 0);
	r->y0 = (int) cjInt(cjGet(j, "y0"), 0);
	r->x1 = (int) cjInt(cjGet(j, "x1"), 0);
	r->y1 = (int) cjInt(cjGet(j, "y1"), 0);
	r->tileMin = (int) cjInt(cjGet(j, "tileMin"), 0);
	r->tileMax = (int) cjInt(cjGet(j, "tileMax"), 0);
	r->prio = (int) cjInt(cjGet(j, "prio"), -1);
	r->palMask = (unsigned) cjInt(cjGet(j, "palMask"), 0);
	r->tagged = (unsigned) cjInt(cjGet(j, "tagged"), 0);
	r->shapes = (unsigned) cjInt(cjGet(j, "shapes"), 0);
	r->modes = (unsigned) cjInt(cjGet(j, "modes"), 0);
	r->plain = cjBool(cjGet(j, "plain"), false) ? 1 : 0;
}

/* ---------- Emu の被せ ---------- */
/* 既存のコアへ Emu を被せる。fb は呼び出し側の 240x160 バッファ。
 * refreshSrc が非 NULL のとき、描画のたびにそこから fb へ写す
 * （影コアは compMapVideo（MAX_W 幅）へ描くため）。NULL のときは
 * コアが fb へ直接描く（emu_open で開いたコア）。 */
static void compEmuWrap(Emu* e, struct mCore* c, uint32_t* fb, uint32_t* refreshSrc, int refreshStride) {
	memset(e, 0, sizeof(*e));
	e->core = c;
	e->fb = fb;
	e->refreshSrc = refreshSrc;
	e->refreshStride = refreshStride;
	if (c) {
		for (int i = 0; i < 4; ++i) e->gameCode[i] = (char) c->rawRead8(c, 0x080000ACu + (uint32_t) i, -1);
		e->gameCode[4] = 0;
	}
	e->romCrc = compRomCrc();
}

static void compEmuRefresh(Emu* e) {
	if (!e->refreshSrc) return;
	for (int y = 0; y < GBA_H; ++y) {
		memcpy(&e->fb[y * GBA_W], &e->refreshSrc[y * e->refreshStride], sizeof(uint32_t) * GBA_W);
	}
}

/* 描画前のレイヤー/OAM 書き換え（原本 emu_layers / emu_hide_sprites の絵の等価） */
static void compEmuPreRender(Emu* e) {
	struct mCore* c = e->core;
	if (e->layersSet) {
		e->dispSnap = (uint16_t) c->rawRead16(c, 0x04000000, -1);
		uint16_t keep = 0;
		for (int layer = 0; layer < 4; ++layer) {
			if (e->layersMask & (1u << layer)) keep |= (uint16_t) (0x0100u << layer);
		}
		if (e->layersMask & 0x10u) keep |= 0x1000u;
		c->rawWrite16(c, 0x04000000, -1, (uint16_t) ((e->dispSnap & ~0x1F00u) | keep));
	}
	if (e->hideSet) {
		for (int i = 0; i < 128; ++i) {
			uint32_t base = 0x07000000u + (uint32_t) i * 8;
			uint16_t a0 = (uint16_t) c->rawRead16(c, base, -1);
			uint16_t a1 = (uint16_t) c->rawRead16(c, base + 2, -1);
			uint16_t a2 = (uint16_t) c->rawRead16(c, base + 4, -1);
			e->oamSnap[i * 4] = a0;
			bool match = false;
			if ((a0 & 0x300) != 0x200) {
				for (int r = 0; r < e->nHideRules; ++r) {
					if (compSpriteRuleMatch(&e->hideRules[r], a0, a1, a2)) { match = true; break; }
				}
			}
			bool hide = e->hideKeepOnly ? !match : match;
			if (hide && (a0 & 0x300) != 0x200) {
				c->rawWrite16(c, base, -1, (uint16_t) ((a0 & ~0x0300u) | 0x0200u));
			}
		}
		e->oamPatched = true;
	}
}

static void compEmuPostRender(Emu* e) {
	struct mCore* c = e->core;
	if (e->oamPatched) {
		for (int i = 0; i < 128; ++i) {
			c->rawWrite16(c, 0x07000000u + (uint32_t) i * 8, -1, e->oamSnap[i * 4]);
		}
		e->oamPatched = false;
	}
	if (e->layersSet) {
		c->rawWrite16(c, 0x04000000, -1, e->dispSnap);
	}
}

/* ---------- emu.h の実装 ---------- */
bool emu_open(Emu* e, const char* romPath, const char* savePath, bool audio) {
	(void) savePath;
	(void) audio;
	memset(e, 0, sizeof(*e));
	if (!romPath) return false;
	struct VFile* rom = VFileOpen(romPath, O_RDONLY);
	if (!rom) return false;
	struct mCore* c = mCoreFindVF(rom);
	if (!c) { rom->close(rom); return false; }
	if (!c->init(c)) { c->deinit(c); return false; }
	mCoreInitConfig(c, NULL);
	pthread_mutex_lock(&coreLock);
	if (core) {
		mCoreConfigCopyValue(&c->config, &core->config, "gb.model");
		struct mCoreOptions opts = { .useBios = true, .skipBios = true, .volume = 0 };
		mCoreConfigLoadDefaults(&c->config, &opts);
		mCoreLoadForeignConfig(c, &core->config);
	}
	pthread_mutex_unlock(&coreLock);
	e->fb = calloc((size_t) GBA_W * GBA_H, sizeof(uint32_t));
	if (!e->fb) { mCoreConfigDeinit(&c->config); c->deinit(c); return false; }
	c->setVideoBuffer(c, e->fb, GBA_W);
	c->setAudioBufferSize(c, 0x4000);
	if (!c->loadROM(c, rom)) {
		free(e->fb);
		e->fb = NULL;
		mCoreConfigDeinit(&c->config);
		c->deinit(c);
		return false;
	}
	c->reset(c);
	e->core = c;
	e->ownCore = true;
	for (int i = 0; i < 4; ++i) e->gameCode[i] = (char) c->rawRead8(c, 0x080000ACu + (uint32_t) i, -1);
	e->gameCode[4] = 0;
	/* ROM ファイルの CRC（原本 emu_open が持つ romCrc と同じ値） */
	{
		FILE* f = fopen(romPath, "rb");
		if (f) {
			uint8_t buf[65536];
			size_t n;
			uint32_t crc = 0xFFFFFFFFu;
			while ((n = fread(buf, 1, sizeof(buf), f)) > 0) {
				for (size_t i = 0; i < n; ++i) {
					crc ^= buf[i];
					for (int k = 0; k < 8; ++k) crc = (crc >> 1) ^ (0xEDB88320u & (uint32_t) -(int) (crc & 1));
				}
			}
			fclose(f);
			e->romCrc = crc ^ 0xFFFFFFFFu;
		}
	}
	return true;
}

void emu_close(Emu* e) {
	if (!e) return;
	if (e->ownCore && e->core) {
		e->core->unloadROM(e->core);
		mCoreConfigDeinit(&e->core->config);
		e->core->deinit(e->core);
	}
	free(e->fb);
	free(e->blindBuf);
	memset(e, 0, sizeof(*e));
}

void emu_frame(Emu* e, uint32_t keys) {
	if (!e || !e->core) return;
	compEmuPreRender(e);
	e->core->setKeys(e->core, keys);
	e->core->runFrame(e->core);
	e->core->setKeys(e->core, 0);
	compEmuPostRender(e);
	compEmuRefresh(e);
	++e->frames;
}

void emu_frame_blind(Emu* e, uint32_t keys) {
	if (!e || !e->core) return;
	struct mCore* c = e->core;
	if (!e->blindBuf) e->blindBuf = calloc((size_t) GBA_W * GBA_H, sizeof(uint32_t));
	if (!e->blindBuf) { emu_frame(e, keys); return; }
	if (e->refreshSrc) {
		/* 共有コア: 描画先を捨てバッファへ付け替える */
		static uint32_t* blindShared = NULL;
		if (!blindShared) blindShared = calloc((size_t) MAX_W * MAX_H, sizeof(uint32_t));
		if (!blindShared) { emu_frame(e, keys); return; }
		compEmuPreRender(e);
		c->setVideoBuffer(c, blindShared, MAX_W);
		c->setKeys(c, keys);
		c->runFrame(c);
		c->setKeys(c, 0);
		c->setVideoBuffer(c, e->refreshSrc, e->refreshStride);
		compEmuPostRender(e);
	} else {
		compEmuPreRender(e);
		c->setVideoBuffer(c, e->blindBuf, GBA_W);
		c->setKeys(c, keys);
		c->runFrame(c);
		c->setKeys(c, 0);
		c->setVideoBuffer(c, e->fb, GBA_W);
		compEmuPostRender(e);
	}
	++e->frames;
}

bool emu_cancelled(const Emu* e) {
	(void) e;
	return compMapQuit;
}

bool emu_sync_work(void) {
	return true;
}

void emu_fb_copy(Emu* e, uint32_t* dst) {
	memcpy(dst, e->fb, sizeof(uint32_t) * GBA_W * GBA_H);
}

bool emu_fb_same(Emu* e, const uint32_t* px) {
	return !memcmp(e->fb, px, sizeof(uint32_t) * GBA_W * GBA_H);
}

size_t emu_state_size(Emu* e) {
	return e && e->core ? e->core->stateSize(e->core) : 0;
}

bool emu_state_save(Emu* e, void* buf) {
	return e && e->core && buf && e->core->saveState(e->core, buf);
}

bool emu_state_load(Emu* e, const void* buf) {
	return e && e->core && buf && e->core->loadState(e->core, buf);
}

/* 仮想アドレスの読み（原本 mapcap.c の memprobe_read と同じく、
 * そのアドレスの値を32bit 全体で1回だけ読む） */
static uint32_t compVirtRead(Emu* e, uint32_t addr) {
	return compFnVirt ? compFnVirt(e, addr) : 0;
}

uint8_t emu_read8(Emu* e, uint32_t addr) {
	if (!e || !e->core) return 0;
	if (addr >= 0xF0000000u && compFnVirt) return (uint8_t) compVirtRead(e, addr);
	return (uint8_t) e->core->rawRead8(e->core, addr, -1);
}

uint16_t emu_read16(Emu* e, uint32_t addr) {
	if (!e || !e->core) return 0;
	if (addr >= 0xF0000000u && compFnVirt) return (uint16_t) compVirtRead(e, addr);
	return (uint16_t) e->core->rawRead16(e->core, addr, -1);
}

uint32_t emu_read32(Emu* e, uint32_t addr) {
	if (!e || !e->core) return 0;
	if (addr >= 0xF0000000u && compFnVirt) return compVirtRead(e, addr);
	return e->core->rawRead32(e->core, addr, -1);
}

void emu_write8(Emu* e, uint32_t addr, uint8_t v) {
	if (e && e->core) e->core->rawWrite8(e->core, addr, -1, v);
}

void emu_write16(Emu* e, uint32_t addr, uint16_t v) {
	if (e && e->core) e->core->rawWrite16(e->core, addr, -1, v);
}

void emu_write32(Emu* e, uint32_t addr, uint32_t v) {
	if (e && e->core) e->core->rawWrite32(e->core, addr, -1, v);
}

uint16_t emu_io16(Emu* e, uint32_t offset) {
	if (!e || !e->core) return 0;
	return (uint16_t) e->core->rawRead16(e->core, 0x04000000u + offset, -1);
}

void emu_oam_read(Emu* e, uint16_t* out) {
	if (!e || !e->core || !out) return;
	for (int i = 0; i < 512; ++i) out[i] = (uint16_t) e->core->rawRead16(e->core, 0x07000000u + (uint32_t) i * 2, -1);
}

uint8_t* emu_memory(Emu* e, int region, size_t* size) {
	if (!e || !e->core) { if (size) *size = 0; return NULL; }
	size_t n = 0;
	void* p = e->core->getMemoryBlock(e->core, (size_t) region, &n);
	if (size) *size = p ? n : 0;
	return (uint8_t*) p;
}

void emu_layers(Emu* e, unsigned mask) {
	if (!e) return;
	e->layersMask = mask;
	e->layersSet = true;
}

void emu_hide_sprites(Emu* e, const SpriteRule* rules, int n) {
	if (!e) return;
	if (!rules || n <= 0) {
		e->hideSet = false;
		e->nHideRules = 0;
		e->hideKeepOnly = false;
		return;
	}
	if (n > 12) n = 12;
	memcpy(e->hideRules, rules, sizeof(SpriteRule) * (size_t) n);
	e->nHideRules = n;
	e->hideKeepOnly = false;
	e->hideSet = true;
}

void emu_keep_sprites(Emu* e, const SpriteRule* rules, int n) {
	emu_hide_sprites(e, rules, n);
	if (e && rules && n > 0) e->hideKeepOnly = true;
}

int mapcap_alt_view(void) {
	return compViewAlt ? 1 : 0;
}

#include "gbads/gbads_profiles.inc"
#include "gbads/gbads_dispatch.inc"

/* ---------- @fn の解決と取り込みの glue ---------- */
static const char* compFnName(const char* key) {
	CJ* o = pj(key);
	if (!o || o->type != CJ_OBJ) return NULL;
	return cjStr(cjGet(o, "@fn"), NULL);
}

static uint32_t compVirtDispatch(struct mCore* c, uint32_t addr) {
	static uint32_t fbScratch[GBA_W * GBA_H];
	Emu e;
	compEmuWrap(&e, c, fbScratch, NULL, 0);
	return compFnVirt ? compFnVirt(&e, addr) : 0;
}

static void compGbadsResolve(void) {
	compFnCompose = NULL;
	compFnPages = NULL;
	compFnLive = NULL;
	compFnHold = NULL;
	compFnVirt = NULL;
	compViewAlt = false;
	compShowingView = false;
	compPageOffset = 0;
	compPageAge = 0;
	compHoldNow = -1;
	compLastLiveNs = 0;
	const char* n;
	if ((n = compFnName("compose"))) {
		for (size_t i = 0; i < sizeof(compComposeFns) / sizeof(*compComposeFns); ++i) {
			if (!strcmp(n, compComposeFns[i].name)) compFnCompose = compComposeFns[i].fn;
		}
	}
	if ((n = compFnName("composePages"))) {
		for (size_t i = 0; i < sizeof(compPagesFns) / sizeof(*compPagesFns); ++i) {
			if (!strcmp(n, compPagesFns[i].name)) compFnPages = compPagesFns[i].fn;
		}
	}
	if ((n = compFnName("liveView"))) {
		for (size_t i = 0; i < sizeof(compLiveFns) / sizeof(*compLiveFns); ++i) {
			if (!strcmp(n, compLiveFns[i].name)) compFnLive = compLiveFns[i].fn;
		}
	}
	if ((n = compFnName("holdPage"))) {
		for (size_t i = 0; i < sizeof(compHoldFns) / sizeof(*compHoldFns); ++i) {
			if (!strcmp(n, compHoldFns[i].name)) compFnHold = compHoldFns[i].fn;
		}
	}
	if ((n = compFnName("virt"))) {
		for (size_t i = 0; i < sizeof(compVirtFns) / sizeof(*compVirtFns); ++i) {
			if (!strcmp(n, compVirtFns[i].name)) compFnVirt = compVirtFns[i].fn;
		}
	}
	compVirtHook = compFnVirt ? compVirtDispatch : NULL;
}

/* holdPage の評価（本体コア側。coreLock の中で呼ぶ） */
static void compEvalHold(struct mCore* liveCore) {
	compHoldNow = -1;
	if (!compFnHold || !liveCore) return;
	static uint32_t fbScratch[GBA_W * GBA_H];
	Emu e;
	compEmuWrap(&e, liveCore, fbScratch, NULL, 0);
	compHoldNow = compFnHold(&e);
}

/* カスタム合成（compose / composePages）の取り込み1回分 */
static bool compComposeCapture(const void* state, size_t stateSize) {
	(void) stateSize;
	if (!compFnCompose && !compFnPages) return false;
	uint32_t* fb = malloc(sizeof(uint32_t) * (size_t) GBA_W * GBA_H);
	if (!fb) return false;
	Emu e;
	compEmuWrap(&e, compMapCore, fb, compMapVideo, MAX_W);
	/* fb の種: 状態を読み、1フレーム進めた今の絵（合成関数は状態を読み直す） */
	if (compMapCore->loadState(compMapCore, state)) {
		compRunFrames(compMapCore, 1);
		compEmuRefresh(&e);
	}
	int w = compCropW, h = compCropH;
	if (w < 1 || h < 1) { free(fb); return false; }
	if (compFnCompose) {
		/* 公開バッファは calloc でゼロ初期化する: 書き手の土台コピーは
		 * GBA 寸法（240×160）で頭打ちになる形があり、crop がそれを超えると
		 * 書き手が書かなかった領域が未初期化のまま公開されるため。
		 * 書き手が全域を書く場合は従来とバイト単位で同一 */
		uint32_t* out = calloc((size_t) w * (size_t) h, sizeof(uint32_t));
		if (!out) { free(fb); return false; }
		const char* err = compFnCompose(&e, state, out, w, h);
		free(fb);
		if (err) { free(out); return false; }
		uint32_t* frames[1] = { out };
		compPublish(frames, 1, w, h);
		return true;
	}
	uint32_t* outs[COMP_MAX_FRAMES];
	int nf = COMP_MAX_FRAMES, step = 1;
	for (int i = 0; i < COMP_MAX_FRAMES; ++i) outs[i] = calloc((size_t) w * (size_t) h, sizeof(uint32_t));
	const char* err = compFnPages(&e, state, outs, &nf, &step, w, h);
	free(fb);
	if (err || nf < 1) {
		for (int i = 0; i < COMP_MAX_FRAMES; ++i) free(outs[i]);
		return false;
	}
	if (nf > COMP_MAX_FRAMES) nf = COMP_MAX_FRAMES;
	bool paged = cjBool(pj("pages"), false) || cjBool(pj("views"), false);
	if (!paged) {
		compPublish(outs, nf, w, h);
		return true;
	}
	/* ページもの: 1枚だけ出す。holdPage があればそのページを固定し、
	 * views は手動のみ、pages は step フレームごとに自動でも進む */
	int page;
	if (compHoldNow >= 0 && compHoldNow < nf) {
		page = compHoldNow;
	} else if (cjBool(pj("views"), false)) {
		page = compPageOffset % nf;
	} else {
		compPageAge += (long) pjInt("interval", 60);
		long turn = step > 0 ? compPageAge / step : 0;
		page = (int) ((compPageOffset + turn) % nf);
	}
	for (int i = 0; i < nf; ++i) {
		if (i != page) free(outs[i]);
	}
	uint32_t* frames[1] = { outs[page] };
	compPublish(frames, 1, w, h);
	return true;
}

/* ライブビュー（liveView）の取り込み1回分 */
static bool compLiveCapture(const void* state) {
	if (!compFnLive) return false;
	if (!compMapCore->loadState(compMapCore, state)) return false;
	compRunFrames(compMapCore, 1);
	uint32_t* fb = malloc(sizeof(uint32_t) * (size_t) GBA_W * GBA_H);
	if (!fb) return false;
	Emu e;
	compEmuWrap(&e, compMapCore, fb, compMapVideo, MAX_W);
	compEmuRefresh(&e);
	const uint32_t* px = compFnLive(&e, compRomPath);
	if (!px) { free(fb); return false; }
	int w = compCropW, h = compCropH;
	uint32_t* out = malloc(sizeof(uint32_t) * (size_t) w * (size_t) h);
	if (!out) { free(fb); return false; }
	/* px（live 関数の戻り）は GBA_W×GBA_H（240×160）固定確保であり、crop は
	 * MAX_W／MAX_H（256／224）まで届くため、コピー量は源の実寸で締める。
	 * 行単位ではなく一括コピーなので、締めるのは総画素数（行き先は w*h 確保済みで
	 * 締め後の量以下にはならない） */
	size_t ncopy = (size_t) w * (size_t) h;
	if (ncopy > (size_t) GBA_W * GBA_H) ncopy = (size_t) GBA_W * GBA_H;
	memcpy(out, px, sizeof(uint32_t) * ncopy);
	/* 締め発火時（w*h > GBA_W*GBA_H）は out の残りが未コピーのまま公開され
	 * 未初期化読みになるため、その領域だけをゼロで埋める。締め不発火時は
	 * ncopy == w*h でこの memset は実行されず、従来とバイト単位で同一 */
	if (ncopy < (size_t) w * (size_t) h) {
		memset(out + ncopy, 0, sizeof(uint32_t) * ((size_t) w * (size_t) h - ncopy));
	}
	free(fb);
	uint32_t* frames[1] = { out };
	compPublish(frames, 1, w, h);
	return true;
}

/* もう一つの見え方（GEN-14）: ライブの絵だけ */
static bool compLivePicture(const void* state) {
	if (!compMapCore->loadState(compMapCore, state)) return false;
	compRunFrames(compMapCore, 1);
	uint32_t* out = malloc(sizeof(uint32_t) * (size_t) COMP_GBA_W * COMP_GBA_H);
	if (!out) return false;
	for (int y = 0; y < COMP_GBA_H; ++y) {
		memcpy(&out[y * COMP_GBA_W], &compMapVideo[y * MAX_W], sizeof(uint32_t) * COMP_GBA_W);
	}
	uint32_t* frames[1] = { out };
	compPublish(frames, 1, COMP_GBA_W, COMP_GBA_H);
	return true;
}

/* ---------- 大きな ROM の門番 ----------
 * 32MiB を超える ROM ではコンパニオンを一切動かさない（利用者の確定指示 2026-12-19）。
 * アプリ側の門番が将来外れても効くよう、ネイティブの入口でも同じ条件で遮断する。
 * 判定は本体コアに読み込まれている ROM の大きさで行う */
#define COMP_BIG_ROM_LIMIT ((size_t) 32 * 1024 * 1024)

/* 本体コアの ROM が 32MiB を超えるか。coreLock を持っているか、
 * 本体コアが差し替わらない文脈（フレーム実行中）で呼ぶこと */
static bool compMainRomBig(void) {
	return core && core->romSize && core->romSize(core) > COMP_BIG_ROM_LIMIT;
}

/* ---------- 監視スレッド ---------- */
static bool compShowingLogo = false;
static bool compLogoLatched = false;

static void* compCopyMainState(size_t* outSize) {
	void* state = NULL;
	size_t stateSize = 0;
	pthread_mutex_lock(&coreLock);
	if (core && core->platform(core) == mPLATFORM_GBA && !compMainRomBig()) {
		stateSize = core->stateSize(core);
		state = malloc(stateSize);
		if (state && !core->saveState(core, state)) { free(state); state = NULL; }
	}
	pthread_mutex_unlock(&coreLock);
	if (outSize) *outSize = stateSize;
	return state;
}

static void* compMapMain(void* arg) {
	(void) arg;
	while (!compMapQuit) {
		struct timespec ts = { 0, 100 * 1000 * 1000 };
		nanosleep(&ts, NULL);
		if (compMapQuit) break;
		if (!compProf || !compMapCore) continue;
		bool uiOpen = compUiOpen;
		bool menuHit = false, liveOk = true, roomChanged = false;
		bool hudOn = false, snapOn = false, logoGate = true;
		pthread_mutex_lock(&coreLock);
		if (core && core->platform(core) == mPLATFORM_GBA) {
			if (cjArrLen(pj("menu")) > 0) menuHit = compProbesMatch(core, pj("menu"));
			if (cjArrLen(pj("live")) > 0) liveOk = compProbesMatch(core, pj("live"));
			if (cjArrLen(pj("room")) > 0) {
				uint32_t rk = compRoomKey(core);
				if (compRoomSeen && rk != compLastRoomKey) roomChanged = true;
				compLastRoomKey = rk;
				compRoomSeen = true;
			}
			hudOn = compHudActive(core);
			compEvalHold(core);
			CJ* snap = pj("snap");
			if (snap && snap->type == CJ_OBJ) snapOn = compProbesMatch(core, cjGet(snap, "mem"));
			CJ* logoIf = pj("logoIf");
			if (logoIf && cjArrLen(logoIf) > 0) logoGate = compProbesMatch(core, logoIf);
			CJ* logoIfOr = pj("logoIfOr");
			if (logoGate && logoIfOr && cjArrLen(logoIfOr) > 0) logoGate = compProbesAny(core, logoIfOr);
			CJ* logoIfLast = pj("logoIfLast");
			if (logoIfLast && cjArrLen(logoIfLast) > 0) {
				if (compProbesMatch(core, logoIfLast)) compLogoLatched = true;
				logoGate = logoGate && compLogoLatched;
			}
		} else {
			liveOk = false;
		}
		pthread_mutex_unlock(&coreLock);
		if (menuHit) {
			compClearFrames();
			compShowingLogo = false;
			compShowingView = false;
			continue;
		}
		if (!liveOk) {
			if (cjBool(pj("dim"), false) && compHasFrame) compDimmed = true;
			continue;
		}
		compDimmed = false;
		if (!compLogoTried && compLogoWanted()) compLogoExtract();
		int interval = (int) pjInt("interval", 60);
		if (interval <= 0) interval = 60;
		bool hasOpen = !cjBool(pj("logoOnly"), false) && cjArrLen(pj("open")) > 0;
		bool mapDue = uiOpen && hasOpen && (roomChanged || compLastCaptureNs == 0 ||
			compNowNs() - compLastCaptureNs >= (int64_t) interval * 16666667ll);
		/* カスタム合成（compose / composePages）: マップ取り込みの代わりに
		 * プロファイル自身が画面を作る（原本 mapcap の do_capture と同じ優先） */
		bool hasCompose = compFnCompose != NULL || compFnPages != NULL;
		bool viewDue = uiOpen && hasCompose && (roomChanged || compLastCaptureNs == 0 ||
			compNowNs() - compLastCaptureNs >= (int64_t) interval * 16666667ll);
		if (hasCompose && compViewAlt) {
			/* もう一つの見え方: ライブの絵だけ */
			if (viewDue) {
				void* state = compCopyMainState(NULL);
				if (compFnPages && !state) compPkNoteResult(false);
				if (state) {
					bool ok = compLivePicture(state);
					free(state);
					if (compFnPages) compPkNoteResult(ok);
					if (ok) {
						compLastCaptureNs = compNowNs();
						compShowingLogo = false;
						compShowingView = true;
						continue;
					}
				}
				if (compLastCaptureNs == 0) compLastCaptureNs = compNowNs();
			}
		} else if (viewDue) {
			size_t stateSize = 0;
			void* state = compCopyMainState(&stateSize);
			if (compFnPages && !state) compPkNoteResult(false);
			if (state) {
				bool ok = compComposeCapture(state, stateSize);
				free(state);
				if (compFnPages) compPkNoteResult(ok);
				if (ok) {
					compLastCaptureNs = compNowNs();
					compShowingLogo = false;
					compShowingView = true;
					continue;
				}
				compShowingView = false;
				if (compLastCaptureNs == 0) compLastCaptureNs = compNowNs();
			}
		}
		/* ライブビュー（liveView）: 合成画面が出ていない間のライブ描画 */
		if (uiOpen && !compShowingView && compFnLive &&
		    compNowNs() - compLastLiveNs >= (int64_t) interval * 16666667ll) {
			void* state = compCopyMainState(NULL);
			if (state) {
				bool ok = compLiveCapture(state);
				free(state);
				compLastLiveNs = compNowNs();
				if (ok) {
					compShowingLogo = false;
					continue;
				}
			}
		}
		if (mapDue && !hasCompose) {
			size_t stateSize = 0;
			void* state = compCopyMainState(&stateSize);
			if (state) {
				bool ok = compMapCaptureOnce(state, stateSize);
				free(state);
				if (ok) {
					compLastCaptureNs = compNowNs();
					compShowingLogo = false;
					continue;
				}
				if (compLastCaptureNs == 0) compLastCaptureNs = compNowNs();
			}
		}
		/* held の取り込み監視（HUD が出ていない間も原本どおり進める。
		 * ただしコンパニオン表示が開いていない間は写しを伴うので止め、
		 * 開いた時点で取り込み直す） */
		{
			CJ* hudJ = pj("hud");
			if (uiOpen && hudJ && cjGet(hudJ, "held") && compNowNs() - compLastHudNs >= (int64_t) interval * 16666667ll) {
				void* hstate = compCopyMainState(NULL);
				if (hstate) {
					compHeldWatch(hstate);
					free(hstate);
				}
			}
		}
		if (uiOpen && hudOn && !compShowingView && compNowNs() - compLastHudNs >= (int64_t) interval * 16666667ll) {
			void* state = compCopyMainState(NULL);
			if (state) {
				if (compHudCapture(state)) {
					compLastHudNs = compNowNs();
					compShowingLogo = false;
					free(state);
					continue;
				}
				free(state);
			}
		}
		/* snap: 他の経路と同じ間隔の門番を入れる（以前は門番が無く、
		 * 探りが合っている間は 100ms の起床のたびに写しが走っていた） */
		if (snapOn && uiOpen && compNowNs() - compLastSnapNs >= (int64_t) interval * 16666667ll) {
			void* state = compCopyMainState(NULL);
			if (state) {
				bool ok = compSnapCapture(state);
				free(state);
				compLastSnapNs = compNowNs();
				if (ok) {
					compShowingLogo = false;
					continue;
				}
			}
		}
		/* composePages 型は、一度でも取り込みが成功した後はロゴの仮画面で
		 * 取り込んだ画面を上書きしない（失敗のたびにロゴへ切り替わって
		 * 見えるのを防ぐ。仮画面としてのロゴは最初の成功までだけ） */
		if (logoGate && compLogoPx && !compShowingLogo && !compShowingView &&
		    !(compFnPages && compPkEverOk)) {
			if (compPublishLogo()) compShowingLogo = true;
		}
	}
	return NULL;
}

static void compMapStopLocked(void) {
	if (compMapThreadOn) {
		compMapQuit = true;
		pthread_join(compMapThread, NULL);
		compMapThreadOn = false;
	}
	/* 原本コード側のワーカーと保持状態を止める（profiles.c の profiles_shutdown） */
	profiles_shutdown();
	compVirtHook = NULL;
	compFnCompose = NULL;
	compFnPages = NULL;
	compFnLive = NULL;
	compFnHold = NULL;
	compFnVirt = NULL;
	compRomCrcDone = false;
	compRomCrcCache = 0;
	compHudResetState();
	if (compMapCore) {
		compMapCore->unloadROM(compMapCore);
		mCoreConfigDeinit(&compMapCore->config);
		compMapCore->deinit(compMapCore);
		compMapCore = NULL;
	}
	free(compMapVideo);
	compMapVideo = NULL;
	compClearFrames();
	free(compLogoPx);
	compLogoPx = NULL;
	compLogoW = compLogoH = 0;
	compLogoTried = false;
	compShowingLogo = false;
	compPkLive = false;
	compPkEverOk = false;
	compPkFailSinceNs = 0;
	compLogoLatched = false;
	if (compProf) {
		cjFree(&compJson);
		compProf = NULL;
	}
	free(compRomPath);
	compRomPath = NULL;
	compRoomSeen = false;
	compLastCaptureNs = 0;
	compLastHudNs = 0;
	compLastSnapNs = 0;
	compUiOpen = false;
}

JNIEXPORT jboolean JNICALL JNI_FN(companionMapStart)(JNIEnv* env, jclass clazz, jstring jRomPath, jstring jWire) {
	(void) clazz;
	char* romPath = dupString(env, jRomPath);
	char* wire = dupString(env, jWire);
	/* 大きな ROM（32MiB 超）では第2コアも監視スレッドも起こさない */
	if (romPath) {
		struct stat compSt;
		if (stat(romPath, &compSt) == 0 && compSt.st_size > (off_t) COMP_BIG_ROM_LIMIT) {
			compMapStopLocked();
			free(romPath);
			free(wire);
			return JNI_FALSE;
		}
	}
	compMapStopLocked();
	bool ok = false;
	if (romPath && wire) {
		CJ* root = cjParse(wire, &compJson);
		if (root && root->type == CJ_OBJ) {
			compProf = root;
			compGbadsResolve();
			compRomPath = strdup(romPath);
			CJ* crop = pj("crop");
			compCropX = (int) cjInt(cjGet(crop, "x"), 0);
			compCropY = (int) cjInt(cjGet(crop, "y"), 0);
			compCropW = (int) cjInt(cjGet(crop, "w"), 240);
			compCropH = (int) cjInt(cjGet(crop, "h"), 160);
			if (compCropX < 0) compCropX = 0;
			if (compCropX > MAX_W - 1) compCropX = MAX_W - 1;
			if (compCropY < 0) compCropY = 0;
			if (compCropY > MAX_H - 1) compCropY = MAX_H - 1;
			if (compCropW < 1) compCropW = 1;
			if (compCropW > MAX_W - compCropX) compCropW = MAX_W - compCropX;
			if (compCropH < 1) compCropH = 1;
			if (compCropH > MAX_H - compCropY) compCropH = MAX_H - compCropY;
			struct VFile* rom = VFileOpen(romPath, O_RDONLY);
			if (rom) {
				compMapCore = mCoreFindVF(rom);
				if (compMapCore && compMapCore->init(compMapCore)) {
					mCoreInitConfig(compMapCore, NULL);
					pthread_mutex_lock(&coreLock);
					if (core) {
						mCoreConfigCopyValue(&compMapCore->config, &core->config, "gb.model");
						struct mCoreOptions opts = { .useBios = true, .skipBios = true, .volume = 0 };
						mCoreConfigLoadDefaults(&compMapCore->config, &opts);
						mCoreLoadForeignConfig(compMapCore, &core->config);
					}
					pthread_mutex_unlock(&coreLock);
					compMapVideo = calloc(MAX_W * MAX_H, sizeof(color_t));
					if (!compMapVideo) {
						mCoreConfigDeinit(&compMapCore->config);
						compMapCore->deinit(compMapCore);
						compMapCore = NULL;
					} else {
					compMapCore->setVideoBuffer(compMapCore, compMapVideo, MAX_W);
					compMapCore->setAudioBufferSize(compMapCore, 0x4000);
					if (compMapCore->loadROM(compMapCore, rom)) {
						compMapCore->reset(compMapCore);
						compMapQuit = false;
						compMapThreadOn = pthread_create(&compMapThread, NULL, compMapMain, NULL) == 0;
						ok = compMapThreadOn;
					} else {
						mCoreConfigDeinit(&compMapCore->config);
						compMapCore->deinit(compMapCore);
						compMapCore = NULL;
						free(compMapVideo);
						compMapVideo = NULL;
					}
					}
				} else {
					compMapCore = NULL;
					rom->close(rom);
				}
			}
		}
		if (!ok) {
			if (compProf) { cjFree(&compJson); compProf = NULL; }
			free(compRomPath);
			compRomPath = NULL;
		}
	}
	free(romPath);
	free(wire);
	return ok;
}

JNIEXPORT void JNICALL JNI_FN(companionMapStop)(JNIEnv* env, jclass clazz) {
	(void) env;
	(void) clazz;
	compMapStopLocked();
}

/* [幅, 高さ, フレーム数, 暗転中か, フレーム間隔, トグル可否, 代替表示中か,
 * 表示可否]。フレームが無ければ null。表示可否は GBA DS 型（composePages）
 * でのみ 0 になり得る（取り込みができていない間は 0。最後のフレームも
 * ロゴの仮画面も出さないための合図で、他のプロファイルでは常に 1） */
JNIEXPORT jintArray JNICALL JNI_FN(companionMapInfo)(JNIEnv* env, jclass clazz) {
	(void) clazz;
	pthread_mutex_lock(&compFrameMutex);
	bool has = compHasFrame && compFrameCount > 0;
	int w = compFrameW, h = compFrameH, count = compFrameCount;
	int dim = compDimmed ? 1 : 0;
	int step = compProf ? (int) pjInt("animStep", 1) : 1;
	pthread_mutex_unlock(&compFrameMutex);
	if (!has) return NULL;
	/* [5] トグルで切り替えるものがあるか、[6] もう一つの見え方を表示中か */
	int toggleable = 0;
	if (compProf) {
		if ((compFnPages && (cjBool(pj("pages"), false) || cjBool(pj("views"), false))) ||
		    compFnCompose || compFnPages ||
		    cjBool(pj("views"), false) || cjBool(pj("onPress"), false)) toggleable = 1;
	}
	int show = (compFnPages && !compPkLive) ? 0 : 1;
	jint out[8] = { w, h, count, dim, step, toggleable, compViewAlt ? 1 : 0, show };
	jintArray arr = (*env)->NewIntArray(env, 8);
	if (arr) (*env)->SetIntArrayRegion(env, arr, 0, 8, out);
	return arr;
}

/* GEN-14 のトグル: ページを進める、または見え方を切り替える */
JNIEXPORT void JNICALL JNI_FN(companionMapToggle)(JNIEnv* env, jclass clazz) {
	(void) env;
	(void) clazz;
	if (!compProf) return;
	if (compFnPages && (cjBool(pj("pages"), false) || cjBool(pj("views"), false))) {
		if (compHoldNow < 0) {
			++compPageOffset;
			compPageAge = 0;
		}
		return;
	}
	if (compFnCompose || compFnPages || cjBool(pj("views"), false) || cjBool(pj("onPress"), false)) {
		compViewAlt = !compViewAlt;
		compLastCaptureNs = 0; /* 切り替え後の取り込みをすぐに行う */
	}
}

/* 下画面のコンパニオン表示が開いた／閉じた（画面側の companionMode の写し）。
 * 開いた瞬間に各経路の間隔の記録を戻し、開いた時点で取り込みが行われるようにする */
JNIEXPORT void JNICALL JNI_FN(companionMapSetOpen)(JNIEnv* env, jclass clazz, jboolean open) {
	(void) env;
	(void) clazz;
	bool was = compUiOpen;
	compUiOpen = open == JNI_TRUE;
	if (compUiOpen && !was) {
		compLastCaptureNs = 0;
		compLastHudNs = 0;
		compLastLiveNs = 0;
		compLastSnapNs = 0;
		/* 開いた直後は、取り込みが成功するまで何も出さない */
		compPkLive = false;
		compPkEverOk = false;
		compPkFailSinceNs = 0;
	}
}

JNIEXPORT jintArray JNICALL JNI_FN(companionMapFrame)(JNIEnv* env, jclass clazz, jint index) {
	(void) clazz;
	pthread_mutex_lock(&compFrameMutex);
	if (!compHasFrame || compFrameCount <= 0) {
		pthread_mutex_unlock(&compFrameMutex);
		return NULL;
	}
	int idx = (int) index % compFrameCount;
	if (idx < 0) idx += compFrameCount;
	int w = compFrameW, h = compFrameH;
	uint32_t* src = compFrames[idx];
	if (!src) {
		pthread_mutex_unlock(&compFrameMutex);
		return NULL;
	}
	jint* px = malloc(sizeof(jint) * (size_t) w * (size_t) h);
	if (!px) {
		pthread_mutex_unlock(&compFrameMutex);
		return NULL;
	}
	for (int i = 0; i < w * h; ++i) {
		uint32_t c = src[i];
		px[i] = (jint) (0xFF000000u | ((c & 0xFF) << 16) | (c & 0xFF00) | ((c >> 16) & 0xFF));
	}
	pthread_mutex_unlock(&compFrameMutex);
	jintArray arr = (*env)->NewIntArray(env, (jsize) (w * h));
	if (arr) (*env)->SetIntArrayRegion(env, arr, 0, (jsize) (w * h), px);
	free(px);
	return arr;
}
/* ======================================================================
 * 2) GBADuo 型: パックの Lua
 * ====================================================================== */
#define COMP_LUA_MEM_LIMIT (16u * 1024 * 1024)
#define COMP_LUA_BUDGET_UPDATE 1000000L
#define COMP_LUA_BUDGET_LOAD 5000000L
#define COMP_LUA_MS_UPDATE 25
#define COMP_LUA_MS_LOAD 250
#define COMP_IMG_CACHE 96
#define COMP_IMG_MAX_DIM 256
#define COMP_TILEMAP_MAX_DIM 512

static lua_State* compL = NULL;
/* 本体スクリプトの Lua 状態（compL）の相互排除。読み込みは裏スレッド、降ろしは
 * メインスレッドから呼ばれ、守りが無いと実行中の状態への lua_close や二重閉じに
 * なり得るため、compL を触る入口は全てこのロックで直列化する（game.lua 側の
 * compGameLock と同じ作法）。compPackUnloadLocked は内側で compGameLock を取る
 * ため、取得順序は「パック用 → game 用」で統一する。逆順の取得は無い
 * （フレーム側は compGameLock の trylock だけを取り、パック用は取らない） */
static pthread_mutex_t compPackLock = PTHREAD_MUTEX_INITIALIZER;
static char compPackDir[1024];
static char compPackError[512];
/* 本体スクリプトの update() の連続失敗の歯止め（game.lua の COMP_GAME_ERR_LIMIT と
 * 同じ作法）。上限まで続いたら次の読み込みまで update を止める。成功したら戻す */
#define COMP_PACK_ERR_LIMIT 5
static int compPackErrStreak = 0;
static bool compPackUpdateDisabled = false;
static size_t compLuaMemUsed = 0;
/* 予算と締め切りは実行スレッドごとに持つ。本体スクリプト（UI／読み込みスレッド）と
 * game.lua（エミュレーションスレッド）が同時に走っても互いの予算を食い合わない */
static __thread long compLuaBudget = 0;
static __thread int64_t compLuaDeadlineNs = 0;
static __thread bool compInAction = false;   /* actions.<name> の実行中だけ true */
static __thread bool compMayWrite = false;   /* この呼び出しで書き込みが許可されているか */
static __thread int compWriteBytes = 0;      /* このタップでの書き込み合計 */
static bool compConfirmQueued = false;

/* ---------- game.lua（ゲーム側スクリプト。原本 GBADuo の gameScript） ----------
 * 本体スクリプトとは別の Lua 状態で、エミュレーションスレッドから毎フレーム
 * frame(view) を呼ぶ。init() とトップレベルは読み取り専用。書き込みは frame()
 * の中だけ、許可が下りているときだけ、1 フレーム 256 バイトまで。
 * エラーか予算超過が 5 回続いたら、次の読み込みまで止める（原本と同じ）。 */
#define COMP_LUA_BUDGET_GAME_FRAME 100000L
#define COMP_LUA_MS_GAME_FRAME 2
#define COMP_GAME_ERR_LIMIT 5
#define COMP_GAME_FRAME_WRITE_MAX 256

static lua_State* compGameL = NULL;
static pthread_mutex_t compGameLock = PTHREAD_MUTEX_INITIALIZER;
static size_t compGameLuaMemUsed = 0;
static atomic_bool compGameMayWrite = false; /* Kotlin 側の許可（権限・全体設定・このゲームの許可） */
static bool compGameHasFrame = false;
static bool compGameDisabled = false;
static int compGameErrStreak = 0;
static char compGameError[512];
/* game.lua が使えなくなったことの、Kotlin 側への知らせ待ち。発生した時点で
 * compGameError を写して立て、Kotlin が companionGameTakeError で受け取る。
 * 記録（logcat）だけでは利用者に届かないための経路 */
static char compGameNotice[512];
static bool compGameNoticePending = false;

static void compGameQueueNotice(void) {
	snprintf(compGameNotice, sizeof(compGameNotice), "%s", compGameError);
	compGameNoticePending = true;
}
static __thread bool compInGameHook = false;  /* game.lua のフック実行中 */
static __thread bool compInFrame = false;     /* そのうち frame() の実行中 */
static __thread int compFrameWriteBytes = 0;  /* このフレームでの書き込み合計 */
static __thread bool compFrameWriteLogged = false;

static void* compLuaAlloc(void* ud, void* ptr, size_t osize, size_t nsize) {
	(void) ud;
	if (nsize == 0) {
		compLuaMemUsed -= osize;
		free(ptr);
		return NULL;
	}
	if (compLuaMemUsed - osize + nsize > COMP_LUA_MEM_LIMIT) return NULL;
	void* np = realloc(ptr, nsize);
	if (np) compLuaMemUsed += nsize - osize;
	return np;
}

static void compLuaHook(lua_State* L, lua_Debug* ar) {
	(void) ar;
	compLuaBudget -= 1000;
	if (compLuaBudget <= 0 || compNowNs() > compLuaDeadlineNs) {
		luaL_error(L, "script ran too long");
	}
}

static void compLuaArmFor(lua_State* L, long budget, int ms) {
	compLuaBudget = budget;
	compLuaDeadlineNs = compNowNs() + (int64_t) ms * 1000000ll;
	lua_sethook(L, compLuaHook, LUA_MASKCOUNT, 1000);
}

static void compLuaDisarmFor(lua_State* L) {
	lua_sethook(L, NULL, 0, 0);
}

static void compLuaArm(long budget, int ms) {
	compLuaArmFor(compL, budget, ms);
}

static void compLuaDisarm(void) {
	compLuaDisarmFor(compL);
}

/* game.lua 専用のアロケータ（本体スクリプトとは別に 16MB まで） */
static void* compGameLuaAlloc(void* ud, void* ptr, size_t osize, size_t nsize) {
	(void) ud;
	if (nsize == 0) {
		compGameLuaMemUsed -= osize;
		free(ptr);
		return NULL;
	}
	if (compGameLuaMemUsed - osize + nsize > COMP_LUA_MEM_LIMIT) return NULL;
	void* np = realloc(ptr, nsize);
	if (np) compGameLuaMemUsed += nsize - osize;
	return np;
}

static void compSetError(const char* fmt, ...) {
	char buf[512];
	va_list ap;
	va_start(ap, fmt);
	vsnprintf(buf, sizeof(buf), fmt, ap);
	va_end(ap);
	snprintf(compPackError, sizeof(compPackError), "%s", buf);
	LOGI("コンパニオンパック: %s", compPackError);
}

/* update() の失敗を数える。上限まで続いたら次の読み込みまで止める
 * （理由は compPackError に残るので、Kotlin 側は companionPackLastError で読める） */
static void compPackNoteUpdateError(void) {
	if (++compPackErrStreak >= COMP_PACK_ERR_LIMIT && !compPackUpdateDisabled) {
		compPackUpdateDisabled = true;
		LOGI("コンパニオンパック: update のエラーが続いたため、次の読み込みまで止めます");
	}
}

/* ---------- coreLock を握っているスレッドの印 ----------
 * エミュレーションスレッドはフレーム実行の間ずっと coreLock を握っている
 * （mgba_jni.c のメインループが、握る直後と離す直前に compCoreHeldEnter/Leave を呼ぶ）。
 * coreLock は再帰不可なので、握っているスレッドが取り直すとその場で止まってしまう。
 * デイジーの操作スコープ（compDaisyActionHeld）と同じ考え方で、握っている間は
 * 取り直さないための印と、読み書き・門番が使う付け外しを用意する。
 * game.lua の frame() はフレーム実行の中（＝握ったまま）で呼ばれるため、
 * その経路の読み書きは全てこちらを通す */
static __thread int compCoreHeld = 0;

static void compCoreHeldEnter(void) { compCoreHeld++; }
static void compCoreHeldLeave(void) { if (compCoreHeld > 0) compCoreHeld--; }

static void compLockCore(void) {
	if (!compCoreHeld) pthread_mutex_lock(&coreLock);
}

static void compUnlockCore(void) {
	if (!compCoreHeld) pthread_mutex_unlock(&coreLock);
}

/* ---------- 本体コアへの読み書き（coreLock の中だけ） ---------- */
static uint32_t compLiveRead(uint32_t addr, int size) {
	uint32_t v = 0;
	compLockCore();
	if (core) v = compRead(core, addr, size);
	compUnlockCore();
	return v;
}

static void compLiveReadBytes(uint32_t addr, uint8_t* out, size_t n) {
	compLockCore();
	if (core) {
		for (size_t i = 0; i < n; ++i) out[i] = (uint8_t) core->rawRead8(core, addr + (uint32_t) i, -1);
	} else {
		memset(out, 0, n);
	}
	compUnlockCore();
}

/* ---------- PokeDaisy 型: 本体コアのメモリの一括読み（読み取り専用） ----------
 * segment >= 0 のときは GB のバンク指定読み（WRAM バンク等、GBView8 の segment）。
 * 本体へは一切書き込まない。 */
JNIEXPORT jbyteArray JNICALL JNI_FN(companionDaisyRead)(JNIEnv* env, jclass clazz, jlong jAddr, jint jLen, jint jSegment) {
	(void) clazz;
	if (jLen <= 0 || jLen > (1 << 20)) return NULL;
	jbyteArray arr = (*env)->NewByteArray(env, jLen);
	if (!arr) return NULL;
	jbyte* buf = (*env)->GetByteArrayElements(env, arr, NULL);
	if (!buf) return NULL;
	pthread_mutex_lock(&coreLock);
	if (core && !compMainRomBig()) {
		uint32_t addr = (uint32_t) jAddr;
		for (jint i = 0; i < jLen; ++i) buf[i] = (jbyte) core->rawRead8(core, addr + (uint32_t) i, (int) jSegment);
	} else {
		memset(buf, 0, (size_t) jLen);
	}
	pthread_mutex_unlock(&coreLock);
	(*env)->ReleaseByteArrayElements(env, arr, buf, 0);
	return arr;
}

/* ---------- PokeDaisy 型: 書き込み操作（原本 pk_call.c / pk_gb_field.c の移植。GPL-3.0） ----------
 * ゲーム自身の関数をフレーム間に呼ぶ仕組み（pk_call）と、GB のバンク指定書き込み。
 * 書き込み口は companionDaisyActionBegin/End の中（＝利用者がボタンを押した処理の中）でしか開かない。
 * Based on PokeDaisy by Lidor Itzhari - https://github.com/lidor30/pokedaisy */
#include <mgba/internal/arm/arm.h>
#include <mgba/internal/arm/isa-inlines.h>

/* ゲームのメインループが VBlank 待ちで止まるスタック深さ（System モード SP）を数える */
#define COMP_PK_REST_SLOTS 8
static uint32_t compPkRestSp[COMP_PK_REST_SLOTS];
static uint32_t compPkRestCount[COMP_PK_REST_SLOTS];

static uint32_t compPkSysSp(struct ARMCore* cpu) {
	return cpu->privilegeMode == MODE_SYSTEM || cpu->privilegeMode == MODE_USER
		? (uint32_t) cpu->gprs[ARM_SP] : (uint32_t) cpu->bankedRegisters[BANK_NONE][0];
}

static void compPkRestReset(void) {
	memset(compPkRestSp, 0, sizeof(compPkRestSp));
	memset(compPkRestCount, 0, sizeof(compPkRestCount));
}

static void compPkRestNote(struct mCore* c) {
	struct ARMCore* cpu = (struct ARMCore*) c->cpu;
	if (cpu->privilegeMode == MODE_IRQ) {
		return;
	}
	uint32_t sp = compPkSysSp(cpu);
	int low = 0;
	for (int i = 0; i < COMP_PK_REST_SLOTS; i++) {
		if (compPkRestSp[i] == sp) {
			if (compPkRestCount[i] < 100000) compPkRestCount[i]++;
			return;
		}
		if (compPkRestCount[i] < compPkRestCount[low]) low = i;
	}
	compPkRestSp[low] = sp;
	compPkRestCount[low] = 1;
}

static uint32_t compPkRestSpGet(void) {
	int best = 0;
	for (int i = 1; i < COMP_PK_REST_SLOTS; i++) if (compPkRestCount[i] > compPkRestCount[best]) best = i;
	return compPkRestCount[best] >= 30 ? compPkRestSp[best] : 0;
}

#define COMP_PK_CALL_SENTINEL 0x080000C0u
#define COMP_PK_CALL_CAP 2000000

/* 今ゲームの関数を呼んでも安全か: `b .` で止まっているか、メインループの深さで VBlank 待ちのときだけ */
static int compPkCallSafe(struct mCore* c) {
	struct ARMCore* cpu = (struct ARMCore*) c->cpu;
	uint32_t pc = (uint32_t) cpu->gprs[ARM_PC];
	if (cpu->executionMode == MODE_THUMB && c->rawRead16(c, pc - WORD_SIZE_THUMB * 2, -1) == 0xE7FE) {
		return 1;
	}
	if (cpu->privilegeMode == MODE_IRQ) {
		return 0;
	}
	uint32_t rest = compPkRestSpGet();
	return !rest || compPkSysSp(cpu) == rest;
}

/* Thumb 関数 fn を r0-r3 = args で呼び、戻ったら CPU を元の状態へ完全に戻す */
static int compPkCall(struct mCore* c, uint32_t fn, const uint32_t args[4], uint32_t* r0) {
	if (c->platform(c) != mPLATFORM_GBA) {
		return 0;
	}
	if (!compPkCallSafe(c)) {
		return 0;
	}
	struct ARMCore* cpu = (struct ARMCore*) c->cpu;
	struct ARMRegisterFile saved = cpu->regs;
	uint32_t prefetch0 = cpu->prefetch[0], prefetch1 = cpu->prefetch[1];
	struct ARMMemory mem = cpu->memory;
	struct GBA* gba = (struct GBA*) c->board;
	int region = gba->memory.activeRegion;
	uint32_t biosPrefetch = gba->memory.biosPrefetch;
	uint32_t idleLoop = gba->idleLoop, lastJump = gba->lastJump;
	bool haltPending = gba->haltPending;
	int idleStep = gba->idleDetectionStep, idleFailures = gba->idleDetectionFailures;
	int32_t cached[16];
	memcpy(cached, gba->cachedRegisters, sizeof(cached));
	enum ExecutionMode exec = cpu->executionMode;
	int halted = cpu->halted;
	enum PrivilegeMode priv = cpu->privilegeMode;
	cpu->halted = 0;
	cpu->cpsr.i = 1;
	if (priv != MODE_SYSTEM && priv != MODE_USER) {
		ARMSetPrivilegeMode(cpu, MODE_SYSTEM);
		cpu->cpsr.priv = MODE_SYSTEM;
	}
	for (int i = 0; i < 4; i++) {
		cpu->gprs[i] = (int32_t) args[i];
	}
	cpu->gprs[ARM_LR] = (int32_t) (COMP_PK_CALL_SENTINEL | 1);
	cpu->gprs[ARM_PC] = (int32_t) (fn & ~1u);
	_ARMSetMode(cpu, MODE_THUMB);
	ThumbWritePC(cpu);
	int ok = 0;
	for (long i = 0; i < COMP_PK_CALL_CAP; i++) {
		if (cpu->executionMode == MODE_THUMB && (uint32_t) cpu->gprs[ARM_PC] - WORD_SIZE_THUMB == COMP_PK_CALL_SENTINEL) {
			ok = 1;
			break;
		}
		c->step(c);
	}
	if (r0) *r0 = (uint32_t) cpu->gprs[0];
	cpu->regs = saved;
	cpu->privilegeMode = priv;
	cpu->executionMode = exec == MODE_ARM ? MODE_THUMB : MODE_ARM;
	_ARMSetMode(cpu, exec);
	cpu->prefetch[0] = prefetch0;
	cpu->prefetch[1] = prefetch1;
	cpu->memory = mem;
	gba->memory.activeRegion = region;
	gba->memory.biosPrefetch = biosPrefetch;
	gba->idleLoop = idleLoop;
	gba->lastJump = lastJump;
	gba->haltPending = haltPending;
	gba->idleDetectionStep = idleStep;
	gba->idleDetectionFailures = idleFailures;
	memcpy(gba->cachedRegisters, cached, sizeof(cached));
	cpu->halted = halted;
	return ok;
}

/* スクリプト入力（バトルのターンボタン用。mgba_jni.c の runOneFrame がキーの合流点で使う） */
static atomic_uint compDaisyScriptKeys = 0;
static atomic_bool compDaisyScriptExclusive = false;

static unsigned compDaisyKeys(unsigned raw) {
	/* 大きな ROM（32MiB 超）では合流も排他もせず、そのまま通す */
	if (compMainRomBig()) return raw;
	unsigned script = atomic_load(&compDaisyScriptKeys);
	if (atomic_load(&compDaisyScriptExclusive)) return script;
	return raw | script;
}

static void compDaisyFrameNote(void) {
	if (core && core->platform(core) == mPLATFORM_GBA) compPkRestNote(core);
}

static void compDaisyReset(void) {
	compPkRestReset();
	atomic_store(&compDaisyScriptKeys, 0);
	atomic_store(&compDaisyScriptExclusive, false);
}

/* 操作スコープ: このスレッドが coreLock を握っている間だけ呼び出し・書き込みを受け付ける */
static __thread int compDaisyActionHeld = 0;

JNIEXPORT jboolean JNICALL JNI_FN(companionDaisyActionBegin)(JNIEnv* env, jclass clazz) {
	(void) env; (void) clazz;
	if (compDaisyActionHeld) return JNI_TRUE;
	pthread_mutex_lock(&coreLock);
	if (!core || compMainRomBig()) {
		pthread_mutex_unlock(&coreLock);
		return JNI_FALSE;
	}
	compDaisyActionHeld = 1;
	return JNI_TRUE;
}

JNIEXPORT void JNICALL JNI_FN(companionDaisyActionEnd)(JNIEnv* env, jclass clazz) {
	(void) env; (void) clazz;
	if (!compDaisyActionHeld) return;
	compDaisyActionHeld = 0;
	pthread_mutex_unlock(&coreLock);
}

/* ゲームの関数呼び出し。戻り値 r0。-1 = 戻らなかった、-2 = 今は呼べない（原本 pk_api_call と同じ） */
JNIEXPORT jlong JNICALL JNI_FN(companionDaisyCall)(JNIEnv* env, jclass clazz, jlong fn, jlong a0, jlong a1, jlong a2, jlong a3) {
	(void) env; (void) clazz;
	if (!compDaisyActionHeld || !core) return -2;
	if (core->platform(core) != mPLATFORM_GBA) return -2;
	if (!compPkCallSafe(core)) return -2;
	uint32_t args[4] = { (uint32_t) a0, (uint32_t) a1, (uint32_t) a2, (uint32_t) a3 };
	uint32_t r0 = 0;
	if (!compPkCall(core, (uint32_t) fn, args, &r0)) return -1;
	return (jlong) (uint64_t) r0;
}

JNIEXPORT jboolean JNICALL JNI_FN(companionDaisyCallSafe)(JNIEnv* env, jclass clazz) {
	(void) env; (void) clazz;
	if (!core) return JNI_FALSE;
	bool held = compDaisyActionHeld != 0;
	if (!held) pthread_mutex_lock(&coreLock);
	jboolean r = (core && core->platform(core) == mPLATFORM_GBA && compPkCallSafe(core)) ? JNI_TRUE : JNI_FALSE;
	if (!held) pthread_mutex_unlock(&coreLock);
	return r;
}

/* 操作スコープ内専用の読み取り（coreLock を握ったまま読む） */
JNIEXPORT jbyteArray JNICALL JNI_FN(companionDaisyReadAction)(JNIEnv* env, jclass clazz, jlong jAddr, jint jLen, jint jSegment) {
	(void) clazz;
	if (!compDaisyActionHeld || !core) return NULL;
	if (jLen <= 0 || jLen > (1 << 20)) return NULL;
	jbyteArray arr = (*env)->NewByteArray(env, jLen);
	if (!arr) return NULL;
	jbyte* buf = (*env)->GetByteArrayElements(env, arr, NULL);
	if (!buf) return NULL;
	uint32_t addr = (uint32_t) jAddr;
	for (jint i = 0; i < jLen; ++i) buf[i] = (jbyte) core->rawRead8(core, addr + (uint32_t) i, (int) jSegment);
	(*env)->ReleaseByteArrayElements(env, arr, buf, 0);
	return arr;
}

/* 書き込み（原本 pk_api_write / pk_gb_write と同じ範囲だけ。操作スコープ内のみ） */
static bool compDaisyWriteBytes(uint32_t addr, const uint8_t* src, int len) {
	if (core->platform(core) == mPLATFORM_GBA) {
		uint64_t end = (uint64_t) addr + (uint32_t) len;
		bool ram = (addr >= 0x02000000u && end <= 0x02040000u) ||
			(addr >= 0x03000000u && end <= 0x03008000u);
		if (!ram) return false;
		for (int i = 0; i < len; ++i) core->busWrite8(core, addr + (uint32_t) i, src[i]);
		return true;
	}
	if (core->platform(core) == mPLATFORM_GB) {
		if (addr >= 0x10000u) {
			struct GB* gb = (struct GB*) core->board;
			uint32_t bank = addr >> 16, off = addr & 0xFFFFu;
			/* GB_SIZE_WORKING_RAM_BANK0 = 0x1000 */
			if (bank > 7 || off < 0xD000u || (uint64_t) off + (uint32_t) len > 0xE000u || !gb->memory.wram) {
				return false;
			}
			memcpy(gb->memory.wram + bank * 0x1000u + (off - 0xD000u), src, (size_t) len);
			return true;
		}
		if (addr < 0xC000u || (uint64_t) addr + (uint32_t) len > 0xE000u) {
			return false;
		}
		for (int i = 0; i < len; ++i) core->busWrite8(core, (uint16_t) (addr + (uint32_t) i), src[i]);
		return true;
	}
	return false;
}

JNIEXPORT jboolean JNICALL JNI_FN(companionDaisyWrite)(JNIEnv* env, jclass clazz, jlong jAddr, jbyteArray jData) {
	(void) clazz;
	if (!compDaisyActionHeld || !core || !jData) return JNI_FALSE;
	jsize len = (*env)->GetArrayLength(env, jData);
	if (len <= 0 || len > 65536) return JNI_FALSE;
	jbyte* buf = (*env)->GetByteArrayElements(env, jData, NULL);
	if (!buf) return JNI_FALSE;
	bool ok = compDaisyWriteBytes((uint32_t) jAddr, (const uint8_t*) buf, (int) len);
	(*env)->ReleaseByteArrayElements(env, jData, buf, JNI_ABORT);
	return ok ? JNI_TRUE : JNI_FALSE;
}

JNIEXPORT void JNICALL JNI_FN(companionDaisySetScriptKeys)(JNIEnv* env, jclass clazz, jint bits, jboolean exclusive) {
	(void) env; (void) clazz;
	/* 大きな ROM（32MiB 超）ではスクリプト入力を持たない */
	if (compMainRomBig()) {
		atomic_store(&compDaisyScriptKeys, 0);
		atomic_store(&compDaisyScriptExclusive, false);
		return;
	}
	atomic_store(&compDaisyScriptKeys, (unsigned) bits);
	atomic_store(&compDaisyScriptExclusive, exclusive == JNI_TRUE);
}

/* 書き込み先が RAM の範囲内か（原本の bus.h と同じ範囲。ミラーは不可） */
static bool compWriteRegion(uint32_t addr, size_t n, bool gba) {
	struct { uint32_t lo, hi; } gbaRanges[2] = { { 0x02000000u, 0x0203FFFFu }, { 0x03000000u, 0x03007FFFu } };
	struct { uint32_t lo, hi; } gbRanges[2] = { { 0xC000u, 0xDFFFu }, { 0xFF80u, 0xFFFEu } };
	const void* ranges = gba ? (const void*) gbaRanges : (const void*) gbRanges;
	for (int i = 0; i < 2; ++i) {
		uint32_t lo = gba ? gbaRanges[i].lo : gbRanges[i].lo;
		uint32_t hi = gba ? gbaRanges[i].hi : gbRanges[i].hi;
		(void) ranges;
		if (addr >= lo && addr + n - 1 <= hi) return true;
	}
	return false;
}

/* 書き込みの門番（原本 memwrite.c と同じ条件）。失敗したら理由を返す。
 * game.lua のフック実行中は原本の gameScript の規則に切り替える:
 * frame() の中だけ、許可が下りているときだけ、1 フレーム合計 256 バイトまで */
static const char* compWriteGate(uint32_t addr, size_t n) {
	if (compInGameHook) {
		if (!compInFrame) return "game script writes are only allowed from frame()";
		if (!atomic_load(&compGameMayWrite)) return "game changes are not allowed for this pack";
		if (n == 0 || n > 64) return "at most 64 bytes per write";
		if (compFrameWriteBytes + (int) n > COMP_GAME_FRAME_WRITE_MAX) return "at most 256 bytes per frame";
		bool gba = true;
		compLockCore();
		if (core) gba = core->platform(core) == mPLATFORM_GBA;
		compUnlockCore();
		if (!compWriteRegion(addr, n, gba)) return "only RAM can be written";
		return NULL;
	}
	if (!compInAction) return "writes are only allowed from a tap action";
	if (!compMayWrite) return "game changes are not allowed for this pack";
	if (n == 0 || n > 64) return "at most 64 bytes per write";
	if (compWriteBytes + (int) n > 256) return "at most 256 bytes per tap";
	bool gba = true;
	compLockCore();
	if (core) gba = core->platform(core) == mPLATFORM_GBA;
	compUnlockCore();
	if (!compWriteRegion(addr, n, gba)) return "only RAM can be written";
	return NULL;
}

static void compLiveWrite(uint32_t addr, const uint8_t* data, size_t n, int size) {
	compLockCore();
	if (core) {
		if (size == 1 && n == 1) {
			core->busWrite8(core, addr, data[0]);
		} else if (size == 2 && n == 2) {
			core->busWrite16(core, addr, (uint16_t) (data[0] | (data[1] << 8)));
		} else if (size == 4 && n == 4) {
			core->busWrite32(core, addr, (uint32_t) data[0] | ((uint32_t) data[1] << 8) | ((uint32_t) data[2] << 16) | ((uint32_t) data[3] << 24));
		} else {
			for (size_t i = 0; i < n; ++i) core->busWrite8(core, addr + (uint32_t) i, data[i]);
		}
	}
	compUnlockCore();
	/* frame() からの書き込みは毎フレーム起こり得るため、記録はフレームの最初だけ（原本と同じ） */
	if (compInFrame) {
		if (compFrameWriteLogged) return;
		compFrameWriteLogged = true;
	}
	LOGI("コンパニオンパックの書き込み: 0x%08X に %u バイト", addr, (unsigned) n);
}

/* ---------- mem.* ---------- */
static int l_comp_mem_u8(lua_State* L) { lua_pushinteger(L, compLiveRead((uint32_t) luaL_checkinteger(L, 1), 1)); return 1; }
static int l_comp_mem_s8(lua_State* L) { lua_pushinteger(L, (int8_t) compLiveRead((uint32_t) luaL_checkinteger(L, 1), 1)); return 1; }
static int l_comp_mem_u16(lua_State* L) { lua_pushinteger(L, compLiveRead((uint32_t) luaL_checkinteger(L, 1), 2)); return 1; }
static int l_comp_mem_s16(lua_State* L) { lua_pushinteger(L, (int16_t) compLiveRead((uint32_t) luaL_checkinteger(L, 1), 2)); return 1; }
static int l_comp_mem_u32(lua_State* L) { lua_pushinteger(L, (lua_Integer) compLiveRead((uint32_t) luaL_checkinteger(L, 1), 4)); return 1; }
static int l_comp_mem_s32(lua_State* L) { lua_pushinteger(L, (lua_Integer) (int32_t) compLiveRead((uint32_t) luaL_checkinteger(L, 1), 4)); return 1; }

/* mem.read の文字列 push 専用サンク。lua_pushlstring は Lua アロケータの上限で
 * メモリエラーを longjmp し得るため、確保済み buf を抱えたまま直接呼ぶと
 * free に届かずリークする。そこで push は lua_pcall の内側でだけ行い、
 * 失敗したら呼び出し側が buf を free してから同じエラーオブジェクトを投げ直す。
 * サンク自体は状態生成時（compLuaNewState）にレジストリへ登録しておくため、
 * 呼び出し時の取得（レジストリはメタテーブル無し＝raw 相当、キーは登録時に
 * インターン済み）も lightuserdata の push も Lua ヒープを確保しない */
typedef struct {
	const uint8_t* buf;
	size_t n;
} CompMemReadPush;

static int compMemReadPushThunk(lua_State* L) {
	CompMemReadPush* ctx = (CompMemReadPush*) lua_touserdata(L, 1);
	lua_pushlstring(L, (const char*) ctx->buf, ctx->n);
	return 1;
}

static int l_comp_mem_read(lua_State* L) {
	uint32_t addr = (uint32_t) luaL_checkinteger(L, 1);
	lua_Integer n = luaL_checkinteger(L, 2);
	if (n < 0) n = 0;
	if (n > 65536) return luaL_error(L, "mem.read: %d bytes at most per call", 65536);
	if (n == 0) { lua_pushliteral(L, ""); return 1; }
	uint8_t* buf = malloc((size_t) n);
	if (!buf) return luaL_error(L, "mem.read: out of memory");
	compLiveReadBytes(addr, buf, (size_t) n);
	lua_getfield(L, LUA_REGISTRYINDEX, "companion.memread.push");
	if (!lua_iscfunction(L, -1)) {
		/* compLuaNewState 経由でない状態向けの予備経路（通常は通らない）:
		 * C ヒープを持たない luaL_Buffer へ移してから push する */
		lua_pop(L, 1);
		luaL_Buffer b;
		luaL_buffinit(L, &b);
		char* p = luaL_prepbuffsize(&b, (size_t) n);
		memcpy(p, buf, (size_t) n);
		luaL_addsize(&b, (size_t) n);
		free(buf);
		luaL_pushresult(&b);
		return 1;
	}
	CompMemReadPush ctx = { buf, (size_t) n };
	lua_pushlightuserdata(L, &ctx);
	int rc = lua_pcall(L, 1, 1, 0);
	free(buf);
	if (rc != LUA_OK) return lua_error(L);
	return 1;
}

static int compWriteRefused(lua_State* L, const char* why) {
	lua_pushboolean(L, 0);
	lua_pushstring(L, why);
	return 2;
}

static int l_comp_mem_write8(lua_State* L) {
	uint32_t addr = (uint32_t) luaL_checkinteger(L, 1);
	uint8_t v = (uint8_t) luaL_checkinteger(L, 2);
	const char* why = compWriteGate(addr, 1);
	if (why) return compWriteRefused(L, why);
	compLiveWrite(addr, &v, 1, 1);
	if (compInFrame) compFrameWriteBytes += 1; else compWriteBytes += 1;
	lua_pushboolean(L, 1);
	return 1;
}

static int l_comp_mem_write16(lua_State* L) {
	uint32_t addr = (uint32_t) luaL_checkinteger(L, 1);
	uint16_t v = (uint16_t) luaL_checkinteger(L, 2);
	const char* why = compWriteGate(addr, 2);
	if (why) return compWriteRefused(L, why);
	uint8_t b[2] = { (uint8_t) v, (uint8_t) (v >> 8) };
	compLiveWrite(addr, b, 2, 2);
	if (compInFrame) compFrameWriteBytes += 2; else compWriteBytes += 2;
	lua_pushboolean(L, 1);
	return 1;
}

static int l_comp_mem_write32(lua_State* L) {
	uint32_t addr = (uint32_t) luaL_checkinteger(L, 1);
	uint32_t v = (uint32_t) luaL_checkinteger(L, 2);
	const char* why = compWriteGate(addr, 4);
	if (why) return compWriteRefused(L, why);
	uint8_t b[4] = { (uint8_t) v, (uint8_t) (v >> 8), (uint8_t) (v >> 16), (uint8_t) (v >> 24) };
	compLiveWrite(addr, b, 4, 4);
	if (compInFrame) compFrameWriteBytes += 4; else compWriteBytes += 4;
	lua_pushboolean(L, 1);
	return 1;
}

static int l_comp_mem_write(lua_State* L) {
	uint32_t addr = (uint32_t) luaL_checkinteger(L, 1);
	size_t n = 0;
	const char* s = luaL_checklstring(L, 2, &n);
	const char* why = compWriteGate(addr, n);
	if (why) return compWriteRefused(L, why);
	compLiveWrite(addr, (const uint8_t*) s, n, 1);
	if (compInFrame) compFrameWriteBytes += (int) n; else compWriteBytes += (int) n;
	lua_pushboolean(L, 1);
	return 1;
}

static int l_comp_input_confirm(lua_State* L) {
	if (!compInAction || !compMayWrite) return compWriteRefused(L, "confirmation requires Game Changes permission and a companion tap");
	if (compConfirmQueued) return compWriteRefused(L, "confirmation is already queued");
	compConfirmQueued = true;
	lua_pushboolean(L, 1);
	return 1;
}

/* ---------- gfx.* : ゲーム自身のタイルとパレットから絵を作る ---------- */
typedef struct {
	uint32_t key;
	int w, h;
	uint32_t* px;
	uint32_t used;
} CompImage;

static CompImage compImages[COMP_IMG_CACHE];
static uint32_t compImageClock = 0;

static uint32_t compFnv(const void* data, size_t n, uint32_t seed) {
	const uint8_t* b = (const uint8_t*) data;
	uint32_t h = seed ? seed : 2166136261u;
	for (size_t i = 0; i < n; ++i) h = (h ^ b[i]) * 16777619u;
	return h;
}

static CompImage* compImageFind(uint32_t key) {
	for (int i = 0; i < COMP_IMG_CACHE; ++i) {
		if (compImages[i].px && compImages[i].key == key) {
			compImages[i].used = ++compImageClock;
			return &compImages[i];
		}
	}
	return NULL;
}

static void compImageStore(uint32_t key, int w, int h, uint32_t* px) {
	CompImage* slot = NULL;
	uint32_t oldest = 0xFFFFFFFFu;
	for (int i = 0; i < COMP_IMG_CACHE; ++i) {
		if (!compImages[i].px) { slot = &compImages[i]; break; }
		if (compImages[i].used < oldest) { oldest = compImages[i].used; slot = &compImages[i]; }
	}
	if (!slot) { free(px); return; }
	free(slot->px);
	slot->key = key;
	slot->w = w;
	slot->h = h;
	slot->px = px;
	slot->used = ++compImageClock;
}

static void compImageClear(void) {
	for (int i = 0; i < COMP_IMG_CACHE; ++i) {
		free(compImages[i].px);
		compImages[i].px = NULL;
		compImages[i].key = 0;
	}
}

/* BGR555 → ARGB。index 0 は透明（opaque のときだけ不透明） */
static uint32_t compArgb(uint16_t c, bool transparent) {
	if (transparent) return 0;
	uint32_t r = (uint32_t) (c & 0x1F), g = (uint32_t) ((c >> 5) & 0x1F), b = (uint32_t) ((c >> 10) & 0x1F);
	r = (r << 3) | (r >> 2);
	g = (g << 3) | (g >> 2);
	b = (b << 3) | (b >> 2);
	return 0xFF000000u | (r << 16) | (g << 8) | b;
}

static void compPushImageKey(lua_State* L, uint32_t key) {
	char buf[32];
	snprintf(buf, sizeof(buf), "gfx:%08x", key);
	lua_pushstring(L, buf);
}

/* タイル・パレット・マップの引数（文字列かアドレスか）を取る */
static const char* compBytesArg(lua_State* L, int idx, size_t* len, uint32_t* addr) {
	*len = 0;
	*addr = 0;
	if (lua_type(L, idx) == LUA_TSTRING) return lua_tolstring(L, idx, len);
	*addr = (uint32_t) luaL_checkinteger(L, idx);
	return NULL;
}

/* luaL_error（longjmp）を投げない整数読み取り。整数として読めれば true。
 * luaL_checkinteger と同じ変換（lua_tointegerx）を使うため、正規の引数の解釈は変わらない */
static bool compValueInt(lua_State* L, int idx, int* out) {
	int ok = 0;
	lua_Integer v = lua_tointegerx(L, idx, &ok);
	if (ok) *out = (int) v;
	return ok != 0;
}

/* compBytesArg の throw しない版。文字列かアドレス（整数）でなければ false を返す */
static bool compBytesArgSafe(lua_State* L, int idx, const char** str, size_t* len, uint32_t* addr) {
	*str = NULL;
	*len = 0;
	*addr = 0;
	if (lua_type(L, idx) == LUA_TSTRING) { *str = lua_tolstring(L, idx, len); return true; }
	int v = 0;
	if (!compValueInt(L, idx, &v)) return false;
	*addr = (uint32_t) v;
	return true;
}

/* compDrawTilemapLayer のエラーメッセージ用静的バッファ（呼び出し側が即座に使うこと） */
static char compDrawErr[160];

/* テーブルのフィールドを raw に読む（値をスタックへ push し、その型を返す）。
 * compField* の呼び出しは全て呼び出し側が px を確保した後に限られるため、
 * ここで lua_getfield を使うと、フィールドが無いときに __index メタメソッド
 * （スクリプト側の関数）が呼ばれ、それがエラーを投げると確保後に longjmp して
 * px がリークする。そのためメタメソッドを一切呼ばず、Lua ヒープも確保しない
 * lua_next 走査で生のキーだけを探す（キー文字列の比較は確保しない）。
 * 代償として、__index 経由で供給されるフィールドは「無い」として扱う
 * （通常のテーブル＝フィールドを直接持つか、メタテーブル無しで欠けている
 * 場合は従来と完全に同じ結果になる）。テーブルでない値も「無い」として扱う
 * （従来は添字エラーを投げる場合があったが、呼び出し側のフィールド別
 * エラーになるだけで、エラーになる点は同じ） */
static int compRawGetField(lua_State* L, int idx, const char* name) {
	int absIdx = lua_absindex(L, idx);
	if (lua_type(L, absIdx) != LUA_TTABLE) { lua_pushnil(L); return LUA_TNIL; }
	size_t nameLen = strlen(name);
	lua_pushnil(L);
	while (lua_next(L, absIdx) != 0) {
		if (lua_type(L, -2) == LUA_TSTRING) {
			size_t keyLen = 0;
			const char* key = lua_tolstring(L, -2, &keyLen);
			if (key && keyLen == nameLen && memcmp(key, name, nameLen) == 0) {
				lua_remove(L, -2);
				return lua_type(L, -1);
			}
		}
		lua_pop(L, 1);
	}
	lua_pushnil(L);
	return LUA_TNIL;
}

/* テーブルのフィールドを throw せずに読む。nil のときは nilDefault なら def、でなければ失敗 */
static bool compFieldBytes(lua_State* L, int idx, const char* name, const char** str, size_t* len, uint32_t* addr) {
	compRawGetField(L, idx, name);
	bool ok = compBytesArgSafe(L, -1, str, len, addr);
	lua_pop(L, 1);
	return ok;
}
static bool compFieldInt(lua_State* L, int idx, const char* name, bool nilDefault, int def, int* out) {
	compRawGetField(L, idx, name);
	bool ok;
	if (lua_isnil(L, -1)) { ok = nilDefault; *out = def; }
	else ok = compValueInt(L, -1, out);
	lua_pop(L, 1);
	return ok;
}

/* GBA の LZ77（BIOS 形式 0x10）をアドレスから展開する。呼び出し側が free する */
static uint8_t* compLz77(uint32_t addr, size_t* outSize) {
	uint8_t head[4];
	compLiveReadBytes(addr, head, 4);
	if (head[0] != 0x10) return NULL;
	size_t size = (size_t) head[1] | ((size_t) head[2] << 8) | ((size_t) head[3] << 16);
	if (size == 0 || size > 4u * 1024 * 1024) return NULL;
	uint8_t* out = malloc(size);
	if (!out) return NULL;
	size_t pos = 0;
	uint32_t src = addr + 4;
	while (pos < size) {
		uint8_t flags = (uint8_t) compLiveRead(src++, 1);
		for (int bit = 0; bit < 8 && pos < size; ++bit) {
			if (flags & (0x80 >> bit)) {
				uint8_t b0 = (uint8_t) compLiveRead(src++, 1);
				uint8_t b1 = (uint8_t) compLiveRead(src++, 1);
				int len = (b0 >> 4) + 3;
				int disp = (((b0 & 0xF) << 8) | b1) + 1;
				if (disp > (int) pos) { free(out); return NULL; }
				for (int i = 0; i < len && pos < size; ++i) { out[pos] = out[pos - disp]; ++pos; }
			} else {
				out[pos++] = (uint8_t) compLiveRead(src++, 1);
			}
		}
	}
	*outSize = size;
	return out;
}

static int l_comp_gfx_decode(lua_State* L) {
	luaL_checktype(L, 1, LUA_TTABLE);
	size_t tilesLen = 0, paletteLen = 0;
	uint32_t tilesAddr = 0, paletteAddr = 0;
	lua_getfield(L, 1, "tiles");
	const char* tilesStr = compBytesArg(L, -1, &tilesLen, &tilesAddr);
	lua_getfield(L, 1, "palette");
	const char* paletteStr = compBytesArg(L, -1, &paletteLen, &paletteAddr);
	lua_getfield(L, 1, "width");
	int width = (int) luaL_checkinteger(L, -1);
	lua_getfield(L, 1, "height");
	int height = (int) luaL_checkinteger(L, -1);
	lua_getfield(L, 1, "bpp");
	int bpp = lua_isnil(L, -1) ? 4 : (int) luaL_checkinteger(L, -1);
	lua_getfield(L, 1, "lz77");
	bool useLz77 = lua_toboolean(L, -1);
	lua_pop(L, 6);
	if (bpp != 4 && bpp != 8) return luaL_error(L, "gfx.decode: only bpp 4 or 8 is supported");
	if (paletteStr && paletteLen < (size_t) (bpp == 4 ? 32 : 512)) return luaL_error(L, "gfx.decode: a palette string needs %d bytes (%d BGR555 colours)", bpp == 4 ? 32 : 512, bpp == 4 ? 16 : 256);
	if (tilesStr && useLz77) return luaL_error(L, "gfx.decode: lz77 needs a tiles address, not a string");
	if (width <= 0 || height <= 0 || width % 8 != 0 || height % 8 != 0) return luaL_error(L, "gfx.decode: width/height must be positive multiples of 8");
	if (width > COMP_IMG_MAX_DIM || height > COMP_IMG_MAX_DIM) return luaL_error(L, "gfx.decode: width/height must be at most %d", COMP_IMG_MAX_DIM);

	struct { uint32_t tilesAddr, paletteAddr; int width, height, bpp; bool lz77; } desc = { tilesAddr, paletteAddr, width, height, bpp, useLz77 };
	uint32_t key = compFnv(&desc, sizeof(desc), 0);
	if (tilesStr) key = (compFnv(tilesStr, tilesLen, key) ) ^ 0x7115u;
	if (paletteStr) key = compFnv(paletteStr, 32, key) ^ 0x9a1eu;
	if (compImageFind(key)) { compPushImageKey(L, key); return 1; }

	int tilesWide = width / 8, tilesHigh = height / 8;
	size_t tileBytes = (size_t) tilesWide * tilesHigh * (bpp == 4 ? 32 : 64);
	uint8_t* tileData = NULL;
	bool tileFromMem = false;
	if (tilesStr) {
		if (tilesLen < tileBytes) return luaL_error(L, "gfx.decode: tiles string is too short");
		tileData = (uint8_t*) tilesStr;
	} else if (useLz77) {
		size_t got = 0;
		tileData = compLz77(tilesAddr, &got);
		if (!tileData || got < tileBytes) { free(tileData); return luaL_error(L, "gfx.decode: LZ77 tile data missing or shorter than expected"); }
	} else {
		tileFromMem = true;
	}
	uint16_t palette[256];
	int palCount = bpp == 4 ? 16 : 256;
	for (int i = 0; i < palCount; ++i) {
		palette[i] = paletteStr
			? (uint16_t) ((uint8_t) paletteStr[i * 2] | ((uint8_t) paletteStr[i * 2 + 1] << 8))
			: (uint16_t) compLiveRead(paletteAddr + (uint32_t) i * 2, 2);
	}
	uint32_t* px = calloc((size_t) width * height, sizeof(uint32_t));
	if (!px) { if (!tilesStr && useLz77) free(tileData); return luaL_error(L, "gfx.decode: out of memory"); }
	for (int ty = 0; ty < tilesHigh; ++ty) {
		for (int tx = 0; tx < tilesWide; ++tx) {
			int tileIndex = ty * tilesWide + tx;
			for (int row = 0; row < 8; ++row) {
				for (int col = 0; col < 8; ++col) {
					int index;
					if (bpp == 4) {
						size_t at = (size_t) tileIndex * 32 + (size_t) row * 4 + (size_t) (col / 2);
						uint8_t byte = tileFromMem ? (uint8_t) compLiveRead(tilesAddr + (uint32_t) at, 1) : tileData[at];
						index = (col & 1) ? byte >> 4 : byte & 0xF;
					} else {
						size_t at = (size_t) tileIndex * 64 + (size_t) row * 8 + (size_t) col;
						index = tileFromMem ? (uint8_t) compLiveRead(tilesAddr + (uint32_t) at, 1) : tileData[at];
					}
					px[(size_t) (ty * 8 + row) * width + tx * 8 + col] = compArgb(palette[index], index == 0);
				}
			}
		}
	}
	if (!tilesStr && useLz77) free(tileData);
	compImageStore(key, width, height, px);
	compPushImageKey(L, key);
	return 1;
}

/* タイルマップ 1 層ぶんを px（w×h）へ描く。原本 gfx.tilemap と同じ引数。
 * 戻り値: 成功なら NULL、失敗ならエラーメッセージ。この関数は luaL_error を一切投げない
 * （引数読み取りは throw しない版のみ）。呼び出し側は px を確保済みのため、ここで longjmp すると
 * px がリークする。エラー時は呼び出し側が px を free してから luaL_error を投げる */
static const char* compDrawTilemapLayer(lua_State* L, int tableIdx, uint32_t* px, int w, int h, int scale, uint32_t sharedPalAddr, const char* sharedPalStr, size_t sharedPalLen) {
	size_t tilesLen = 0, paletteLen = 0, mapLen = 0;
	uint32_t tilesAddr = 0, paletteAddr = 0, mapAddr = 0;
	const char* tilesStr = NULL;
	const char* paletteStr = NULL;
	const char* mapStr = NULL;
	if (!compFieldBytes(L, tableIdx, "tiles", &tilesStr, &tilesLen, &tilesAddr)) return "gfx.tilemap: tiles must be a string or an address";
	if (!compFieldBytes(L, tableIdx, "palette", &paletteStr, &paletteLen, &paletteAddr)) return "gfx.tilemap: palette must be a string or an address";
	if (!compFieldBytes(L, tableIdx, "map", &mapStr, &mapLen, &mapAddr)) return "gfx.tilemap: map must be a string or an address";
	int stride = 32, x0 = 0, y0 = 0, width = 0, height = 0, bpp = 4;
	if (!compFieldInt(L, tableIdx, "stride", true, 32, &stride)) return "gfx.tilemap: stride must be a number";
	if (!compFieldInt(L, tableIdx, "x", true, 0, &x0)) return "gfx.tilemap: x must be a number";
	if (!compFieldInt(L, tableIdx, "y", true, 0, &y0)) return "gfx.tilemap: y must be a number";
	if (!compFieldInt(L, tableIdx, "width", false, 0, &width)) return "gfx.tilemap: width must be a number";
	if (!compFieldInt(L, tableIdx, "height", false, 0, &height)) return "gfx.tilemap: height must be a number";
	compRawGetField(L, tableIdx, "opaque");
	bool opaque = lua_toboolean(L, -1);
	lua_pop(L, 1);
	compRawGetField(L, tableIdx, "lz77");
	bool useLz77 = lua_toboolean(L, -1);
	lua_pop(L, 1);
	if (!compFieldInt(L, tableIdx, "bpp", true, 4, &bpp)) return "gfx.tilemap: bpp must be a number";
	if (!paletteStr && paletteLen == 0 && paletteAddr == 0) {
		paletteStr = sharedPalStr;
		paletteLen = sharedPalLen;
		paletteAddr = sharedPalAddr;
	}
	if (useLz77 && (tilesStr || mapStr)) return "gfx.tilemap: lz77 needs tiles and map addresses, not strings";
	if (width <= 0 || height <= 0 || width % 8 != 0 || height % 8 != 0) return "gfx.tilemap: width/height must be positive multiples of 8";
	if (width > COMP_TILEMAP_MAX_DIM || height > COMP_TILEMAP_MAX_DIM) { snprintf(compDrawErr, sizeof(compDrawErr), "gfx.tilemap: width/height must be at most %d", COMP_TILEMAP_MAX_DIM); return compDrawErr; }
	if (stride < 1 || stride > 128) return "gfx.tilemap: stride must be 1 to 128";
	if (bpp != 4 && bpp != 8) return "gfx.tilemap: only bpp 4 or 8 is supported";

	uint8_t* tileData = NULL;
	uint8_t* mapData = NULL;
	size_t tileSize = 0, mapSize = 0;
	if (useLz77) {
		tileData = compLz77(tilesAddr, &tileSize);
		mapData = compLz77(mapAddr, &mapSize);
		if (!tileData || !mapData) { free(tileData); free(mapData); return "gfx.tilemap: no valid LZ77 data at tiles or map"; }
	}
	if (tilesStr) { tileData = (uint8_t*) tilesStr; tileSize = tilesLen; }
	if (mapStr) { mapData = (uint8_t*) mapStr; mapSize = mapLen; }

	uint16_t palettes[16][16];
	for (int bank = 0; bank < 16; ++bank) {
		for (int i = 0; i < 16; ++i) {
			size_t at = (size_t) (bank * 32 + i * 2);
			palettes[bank][i] = paletteStr
				? (at + 1 < paletteLen ? (uint16_t) ((uint8_t) paletteStr[at] | ((uint8_t) paletteStr[at + 1] << 8)) : 0)
				: (uint16_t) compLiveRead(paletteAddr + (uint32_t) at, 2);
		}
	}
	int step = scale < 1 ? 1 : scale;
	for (int ty = 0; ty < height / 8; ++ty) {
		for (int tx = 0; tx < width / 8; ++tx) {
			uint32_t cell = (uint32_t) ((y0 + ty) * stride + x0 + tx);
			uint16_t entry;
			if (mapData) {
				size_t at = (size_t) cell * 2;
				entry = at + 1 < mapSize ? (uint16_t) (mapData[at] | (mapData[at + 1] << 8)) : 0;
			} else {
				entry = (uint16_t) compLiveRead(mapAddr + cell * 2, 2);
			}
			uint32_t tile = entry & 0x3FF;
			bool hflip = (entry >> 10) & 1;
			bool vflip = (entry >> 11) & 1;
			const uint16_t* palette = palettes[(entry >> 12) & 0xF];
			for (int row = 0; row < 8; ++row) {
				int sy = vflip ? 7 - row : row;
				for (int col = 0; col < 8; ++col) {
					int sx = hflip ? 7 - col : col;
					int index;
					if (bpp == 4) {
						size_t at = (size_t) tile * 32 + (size_t) sy * 4 + (size_t) (sx / 2);
						uint8_t byte = tileData ? (at < tileSize ? tileData[at] : 0) : (uint8_t) compLiveRead(tilesAddr + (uint32_t) at, 1);
						index = (sx & 1) ? byte >> 4 : byte & 0xF;
					} else {
						size_t at = (size_t) tile * 64 + (size_t) sy * 8 + (size_t) sx;
						index = tileData ? (at < tileSize ? tileData[at] : 0) : (uint8_t) compLiveRead(tilesAddr + (uint32_t) at, 1);
					}
					uint32_t color = compArgb(palette[index], index == 0 && !opaque);
					/* scale が 1 より大きいときは、ブロックの中心のピクセルだけを 1 画素として置く（原本 gfx.layers と同じ） */
					int dx = (tx * 8 + col) / step, dy = (ty * 8 + row) / step;
					if ((tx * 8 + col) % step == step / 2 && (ty * 8 + row) % step == step / 2) {
						if (dx >= 0 && dx < w && dy >= 0 && dy < h && color) px[(size_t) dy * w + dx] = color;
					} else if (step == 1) {
						int ddx = tx * 8 + col, ddy = ty * 8 + row;
						if (ddx < w && ddy < h && color) px[(size_t) ddy * w + ddx] = color;
					}
				}
			}
		}
	}
	if (useLz77) { free(tileData); free(mapData); }
	return NULL;
}

static int l_comp_gfx_tilemap(lua_State* L) {
	luaL_checktype(L, 1, LUA_TTABLE);
	if (lua_getfield(L, 1, "layers") == LUA_TTABLE) {
		/* 複数層の形: { width, height, scale, palette, layers = {...} } */
		lua_pop(L, 1);
		lua_getfield(L, 1, "width");
		int width = (int) luaL_checkinteger(L, -1);
		lua_getfield(L, 1, "height");
		int height = (int) luaL_checkinteger(L, -1);
		lua_getfield(L, 1, "scale");
		int scale = lua_isnil(L, -1) ? 1 : (int) luaL_checkinteger(L, -1);
		lua_getfield(L, 1, "palette");
		size_t palLen = 0;
		uint32_t palAddr = 0;
		const char* palStr = compBytesArg(L, -1, &palLen, &palAddr);
		lua_pop(L, 4);
		if (width <= 0 || height <= 0 || width > COMP_TILEMAP_MAX_DIM || height > COMP_TILEMAP_MAX_DIM) {
			return luaL_error(L, "gfx.tilemap: width/height must be at most %d", COMP_TILEMAP_MAX_DIM);
		}
		int outW = width / (scale < 1 ? 1 : scale), outH = height / (scale < 1 ? 1 : scale);
		/* "layers" の2回目の取得は px 確保の前に行う。確保後の lua_getfield は、
		 * 状態を持つ __index（1回目はテーブルを返し2回目だけエラーを投げる形）
		 * で longjmp すると free(px) に届かず px がリークする（gfx.layers の
		 * 「layers」読み切りと同じ手当て）。この時点では C ヒープを何も保持
		 * していない（palStr は Lua 文字列への借りポインタ）ため、longjmp
		 * してもリークは無い。読んだ値はスタックに残したままループで使う */
		lua_getfield(L, 1, "layers");
		uint32_t* px = calloc((size_t) outW * outH, sizeof(uint32_t));
		if (!px) { lua_pop(L, 1); return luaL_error(L, "gfx.tilemap: out of memory"); }
		lua_Integer n = lua_rawlen(L, -1);
		for (lua_Integer i = 1; i <= n; ++i) {
			lua_rawgeti(L, -1, i);
			const char* drawErr = compDrawTilemapLayer(L, lua_gettop(L), px, outW, outH, scale, palAddr, palStr, palLen);
			if (drawErr) {
				free(px);
				return luaL_error(L, "%s", drawErr);
			}
			lua_pop(L, 1);
		}
		lua_pop(L, 1);
		uint32_t key = compFnv(px, (size_t) outW * outH * sizeof(uint32_t), 0) ^ 0x7417u;
		if (compImageFind(key)) { free(px); compPushImageKey(L, key); return 1; }
		compImageStore(key, outW, outH, px);
		compPushImageKey(L, key);
		return 1;
	}
	lua_pop(L, 1);
	/* 1 層の形 */
	lua_getfield(L, 1, "width");
	int width = (int) luaL_checkinteger(L, -1);
	lua_getfield(L, 1, "height");
	int height = (int) luaL_checkinteger(L, -1);
	lua_pop(L, 2);
	if (width <= 0 || height <= 0 || width % 8 != 0 || height % 8 != 0) {
		return luaL_error(L, "gfx.tilemap: width/height must be positive multiples of 8");
	}
	if (width > COMP_TILEMAP_MAX_DIM || height > COMP_TILEMAP_MAX_DIM) {
		return luaL_error(L, "gfx.tilemap: width/height must be at most %d", COMP_TILEMAP_MAX_DIM);
	}
	uint32_t* px = calloc((size_t) width * height, sizeof(uint32_t));
	if (!px) return luaL_error(L, "gfx.tilemap: out of memory");
	const char* drawErr = compDrawTilemapLayer(L, 1, px, width, height, 1, 0, NULL, 0);
	if (drawErr) {
		free(px);
		return luaL_error(L, "%s", drawErr);
	}
	uint32_t key = compFnv(px, (size_t) width * height * sizeof(uint32_t), 0) ^ 0x7417u;
	if (compImageFind(key)) { free(px); compPushImageKey(L, key); return 1; }
	compImageStore(key, width, height, px);
	compPushImageKey(L, key);
	return 1;
}

static int l_comp_gfx_sprite(lua_State* L) {
	luaL_checktype(L, 1, LUA_TTABLE);
	size_t tilesLen = 0, paletteLen = 0;
	uint32_t tilesAddr = 0, paletteAddr = 0;
	lua_getfield(L, 1, "tiles");
	const char* tilesStr = compBytesArg(L, -1, &tilesLen, &tilesAddr);
	lua_getfield(L, 1, "palette");
	const char* paletteStr = compBytesArg(L, -1, &paletteLen, &paletteAddr);
	lua_getfield(L, 1, "width");
	int width = (int) luaL_checkinteger(L, -1);
	lua_getfield(L, 1, "height");
	int height = (int) luaL_checkinteger(L, -1);
	lua_pop(L, 4);
	if (width <= 0 || height <= 0 || width > COMP_IMG_MAX_DIM || height > COMP_IMG_MAX_DIM) {
		return luaL_error(L, "gfx.sprite: width/height must be 1 to %d", COMP_IMG_MAX_DIM);
	}
	if (lua_getfield(L, 1, "parts") != LUA_TTABLE) return luaL_error(L, "gfx.sprite: parts must be a list");
	lua_Integer n = lua_rawlen(L, -1);
	if (n < 1 || n > 64) return luaL_error(L, "gfx.sprite: 1 to 64 parts");
	/* 部品は px の確保前に全て読み取り・検証する。確保後に luaL_checkinteger 等の
	 * longjmp で抜けると px がリークするため、確保後の描画では Lua を一切読まない */
	struct CompSpritePart { int x, y, w, h, tile, bank; bool hflip, vflip; };
	struct CompSpritePart parts[64];
	for (lua_Integer i = 1; i <= n; ++i) {
		lua_rawgeti(L, -1, i);
		int part = lua_gettop(L);
		int vals[6] = { 0, 0, 0, 0, 0, 0 };
		const char* fields[6] = { "x", "y", "w", "h", "tile", "bank" };
		for (int f = 0; f < 6; ++f) {
			lua_getfield(L, part, fields[f]);
			bool ok;
			if (f < 2 && lua_isnil(L, -1)) { vals[f] = 0; ok = true; }
			else ok = compValueInt(L, -1, &vals[f]);
			lua_pop(L, 1);
			if (!ok) return luaL_error(L, "gfx.sprite: part %d field '%s' must be a number", (int) i, fields[f]);
		}
		lua_getfield(L, part, "hflip");
		bool hflip = lua_toboolean(L, -1);
		lua_getfield(L, part, "vflip");
		bool vflip = lua_toboolean(L, -1);
		lua_pop(L, 3);
		int pw = vals[2], ph = vals[3], tile = vals[4], bank = vals[5];
		bool sizeOk = (pw == 8 || pw == 16 || pw == 32 || pw == 64) && (ph == 8 || ph == 16 || ph == 32 || ph == 64);
		if (!sizeOk || tile < 0 || tile > 0xFFFF || bank < 0 || bank > 15) {
			return luaL_error(L, "gfx.sprite: part %d is invalid (w/h 8-64, tile 0-65535, bank 0-15)", (int) i);
		}
		parts[i - 1].x = vals[0];
		parts[i - 1].y = vals[1];
		parts[i - 1].w = pw;
		parts[i - 1].h = ph;
		parts[i - 1].tile = tile;
		parts[i - 1].bank = bank;
		parts[i - 1].hflip = hflip;
		parts[i - 1].vflip = vflip;
	}
	lua_pop(L, 1);
	uint32_t* px = calloc((size_t) width * height, sizeof(uint32_t));
	if (!px) return luaL_error(L, "gfx.sprite: out of memory");
	for (lua_Integer i = 1; i <= n; ++i) {
		const struct CompSpritePart* P = &parts[i - 1];
		int pw = P->w, ph = P->h, tile = P->tile, bank = P->bank;
		bool hflip = P->hflip, vflip = P->vflip;
		uint16_t palette[16];
		for (int k = 0; k < 16; ++k) {
			size_t at = (size_t) bank * 32 + (size_t) k * 2;
			palette[k] = paletteStr
				? (at + 1 < paletteLen ? (uint16_t) ((uint8_t) paletteStr[at] | ((uint8_t) paletteStr[at + 1] << 8)) : 0)
				: (uint16_t) compLiveRead(paletteAddr + (uint32_t) at, 2);
		}
		int tilesWide = pw / 8;
		for (int py = 0; py < ph; ++py) {
			for (int pxx = 0; pxx < pw; ++pxx) {
				int dx = P->x + (hflip ? pw - 1 - pxx : pxx);
				int dy = P->y + (vflip ? ph - 1 - py : py);
				if (dx < 0 || dy < 0 || dx >= width || dy >= height) continue;
				uint32_t* out = &px[(size_t) dy * width + dx];
				if (*out >> 24) continue;
				uint32_t t = (uint32_t) tile + (uint32_t) ((py / 8) * tilesWide + pxx / 8);
				size_t at = (size_t) t * 32 + (size_t) ((py % 8) * 4 + (pxx % 8) / 2);
				uint8_t byte = tilesStr ? (at < tilesLen ? (uint8_t) tilesStr[at] : 0) : (uint8_t) compLiveRead(tilesAddr + (uint32_t) at, 1);
				int index = (pxx & 1) ? byte >> 4 : byte & 0xF;
				if (index) *out = compArgb(palette[index], false);
			}
		}
	}
	uint32_t key = compFnv(px, (size_t) width * height * sizeof(uint32_t), 0) ^ 0x5b17u;
	if (compImageFind(key)) { free(px); compPushImageKey(L, key); return 1; }
	compImageStore(key, width, height, px);
	compPushImageKey(L, key);
	return 1;
}

/* gfx.layers: { x, y, width, height, scale, palette, layers = {...} } の世界図の形。
 * 各層はタイルマップのグリッドで、層の x/y（タイル単位）の位置に重ねる */
static int l_comp_gfx_layers(lua_State* L) {
	luaL_checktype(L, 1, LUA_TTABLE);
	lua_getfield(L, 1, "width");
	int width = (int) luaL_checkinteger(L, -1);
	lua_getfield(L, 1, "height");
	int height = (int) luaL_checkinteger(L, -1);
	lua_getfield(L, 1, "scale");
	int scale = lua_isnil(L, -1) ? 1 : (int) luaL_checkinteger(L, -1);
	lua_getfield(L, 1, "x");
	int x0 = lua_isnil(L, -1) ? 0 : (int) luaL_checkinteger(L, -1);
	lua_getfield(L, 1, "y");
	int y0 = lua_isnil(L, -1) ? 0 : (int) luaL_checkinteger(L, -1);
	lua_getfield(L, 1, "palette");
	size_t palLen = 0;
	uint32_t palAddr = 0;
	const char* palStr = compBytesArg(L, -1, &palLen, &palAddr);
	lua_pop(L, 6);
	if (width <= 0 || height <= 0 || width > COMP_TILEMAP_MAX_DIM || height > COMP_TILEMAP_MAX_DIM) {
		return luaL_error(L, "gfx.layers: width/height must be at most %d", COMP_TILEMAP_MAX_DIM);
	}
	if (scale < 1 || scale > 8) return luaL_error(L, "gfx.layers: scale must be 1 to 8");
	int outW = width / scale, outH = height / scale;
	/* "layers" は px 確保の前に読む。確保後の lua_getfield は、フィールドが
	 * 無いときに __index メタメソッドがエラーを投げると longjmp して px が
	 * リークするため。型の判定は確保の後に回し、エラー文面の優先順位
	 * （メモリ不足が先）は従来どおりに保つ。読んだテーブルはスタックに
	 * 残したままループで使う */
	lua_getfield(L, 1, "layers");
	int layersType = lua_type(L, -1);
	uint32_t* px = calloc((size_t) outW * outH, sizeof(uint32_t));
	if (!px) { lua_pop(L, 1); return luaL_error(L, "gfx.layers: out of memory"); }
	if (layersType != LUA_TTABLE) { lua_pop(L, 1); free(px); return luaL_error(L, "gfx.layers: layers must be a list"); }
	lua_Integer n = lua_rawlen(L, -1);
	for (lua_Integer i = 1; i <= n; ++i) {
		lua_rawgeti(L, -1, i);
		int layerIdx = lua_gettop(L);
		/* 層のタイル単位のずれを、描画先のオフセットとして width/height の窓に変換する:
		 * 層は全体のグリッドとして描き、窓 (x0, y0) からの切り出しとして扱う */
		int lx = 0, ly = 0;
		bool lxOk = compFieldInt(L, layerIdx, "x", true, 0, &lx);
		bool lyOk = compFieldInt(L, layerIdx, "y", true, 0, &ly);
		if (!lxOk || !lyOk) { free(px); return luaL_error(L, "gfx.layers: layer x/y must be a number"); }
		(void) lx; (void) ly; (void) x0; (void) y0;
		const char* drawErr = compDrawTilemapLayer(L, layerIdx, px, outW, outH, scale, palAddr, palStr, palLen);
		if (drawErr) {
			free(px);
			return luaL_error(L, "%s", drawErr);
		}
		lua_pop(L, 1);
	}
	lua_pop(L, 1);
	uint32_t key = compFnv(px, (size_t) outW * outH * sizeof(uint32_t), 0) ^ 0x1a3bu;
	if (compImageFind(key)) { free(px); compPushImageKey(L, key); return 1; }
	compImageStore(key, outW, outH, px);
	compPushImageKey(L, key);
	return 1;
}

/* ---------- pack.require ---------- */
static int l_comp_pack_require(lua_State* L) {
	const char* name = luaL_checkstring(L, 1);
	if (!name[0] || strstr(name, "..") || strchr(name, '/') || strchr(name, '\\')) {
		return luaL_error(L, "pack.require: invalid module name '%s'", name);
	}
	lua_getfield(L, LUA_REGISTRYINDEX, "companion.pack.cache");
	if (lua_isnil(L, -1)) {
		lua_pop(L, 1);
		lua_newtable(L);
		lua_setfield(L, LUA_REGISTRYINDEX, "companion.pack.cache");
		lua_getfield(L, LUA_REGISTRYINDEX, "companion.pack.cache");
	}
	lua_getfield(L, -1, name);
	if (!lua_isnil(L, -1)) return 1;
	lua_pop(L, 1);
	char path[1200];
	snprintf(path, sizeof(path), "%s/%s.lua", compPackDir, name);
	if (luaL_loadfilex(L, path, "t") != LUA_OK) {
		return luaL_error(L, "pack.require: cannot load '%s'", name);
	}
	lua_call(L, 0, 1);
	if (lua_isnil(L, -1)) { lua_pop(L, 1); lua_pushboolean(L, 1); }
	lua_pushvalue(L, -1);
	lua_setfield(L, -3, name);
	return 1;
}

static int l_comp_print(lua_State* L) {
	int n = lua_gettop(L);
	for (int i = 1; i <= n; ++i) {
		const char* s = luaL_tolstring(L, i, NULL);
		LOGI("コンパニオンパック: %s", s ? s : "?");
		lua_pop(L, 1);
	}
	return 0;
}

/* ---------- Lua → JSON ---------- */
/* JSON 化の受け皿は自前の伸長バッファを使う。luaL_Buffer は成長のたびに
 * 「バッファの箱が Lua スタックの一番上にある」前提で動くが、表の走査中は
 * キーと値がスタックに載っているため、その前提が崩れて箱でない値を誤認し
 * 壊れる (出力が LUAL_BUFFERSIZE を超えた時点で実際に segfault した)。
 * Lua スタックに一切触れないバッファなら、走査中でも安全に伸ばせる。 */
typedef struct {
	char* buf;
	size_t len;
	size_t cap;
	bool oom;
} CompJsonBuf;

static void compJsonBufInit(CompJsonBuf* b) {
	b->buf = NULL;
	b->len = 0;
	b->cap = 0;
	b->oom = false;
}

static void compJsonBufFree(CompJsonBuf* b) {
	free(b->buf);
	b->buf = NULL;
	b->len = 0;
	b->cap = 0;
}

static void compJsonBufAdd(CompJsonBuf* b, const char* s, size_t n) {
	if (b->oom) return;
	if (b->len + n + 1 > b->cap) {
		size_t ncap = b->cap ? b->cap : 256;
		while (ncap < b->len + n + 1) ncap *= 2;
		char* nb = (char*) realloc(b->buf, ncap);
		if (!nb) { b->oom = true; return; }
		b->buf = nb;
		b->cap = ncap;
	}
	memcpy(b->buf + b->len, s, n);
	b->len += n;
	b->buf[b->len] = 0;
}

static void compJsonBufAddStr(CompJsonBuf* b, const char* s) {
	compJsonBufAdd(b, s, strlen(s));
}

static void compJsonBufAddChar(CompJsonBuf* b, char c) {
	compJsonBufAdd(b, &c, 1);
}

static void compJsonEscape(lua_State* L, const char* s, size_t n, CompJsonBuf* b) {
	(void) L;
	compJsonBufAddChar(b, '"');
	for (size_t i = 0; i < n; ++i) {
		unsigned char c = (unsigned char) s[i];
		switch (c) {
		case '"': compJsonBufAddStr(b, "\\\""); break;
		case '\\': compJsonBufAddStr(b, "\\\\"); break;
		case '\n': compJsonBufAddStr(b, "\\n"); break;
		case '\r': compJsonBufAddStr(b, "\\r"); break;
		case '\t': compJsonBufAddStr(b, "\\t"); break;
		default:
			if (c < 0x20) {
				char tmp[8];
				snprintf(tmp, sizeof(tmp), "\\u%04x", c);
				compJsonBufAddStr(b, tmp);
			} else {
				compJsonBufAddChar(b, (char) c);
			}
		}
	}
	compJsonBufAddChar(b, '"');
}

static void compJsonValue(lua_State* L, int idx, CompJsonBuf* b, int depth) {
	if (depth > 32) { compJsonBufAddStr(b, "null"); return; }
	switch (lua_type(L, idx)) {
	case LUA_TNIL:
		compJsonBufAddStr(b, "null");
		break;
	case LUA_TBOOLEAN:
		compJsonBufAddStr(b, lua_toboolean(L, idx) ? "true" : "false");
		break;
	case LUA_TNUMBER:
		if (lua_isinteger(L, idx)) {
			char tmp[32];
			snprintf(tmp, sizeof(tmp), "%lld", (long long) lua_tointeger(L, idx));
			compJsonBufAddStr(b, tmp);
		} else {
			char tmp[40];
			double d = lua_tonumber(L, idx);
			if (isnan(d) || isinf(d)) compJsonBufAddStr(b, "null");
			else { snprintf(tmp, sizeof(tmp), "%.14g", d); compJsonBufAddStr(b, tmp); }
		}
		break;
	case LUA_TSTRING: {
		size_t n = 0;
		const char* s = lua_tolstring(L, idx, &n);
		compJsonEscape(L, s, n, b);
		break;
	}
	case LUA_TTABLE: {
		idx = lua_absindex(L, idx);
		/* 配列かどうか（1..n の連番キーだけか） */
		lua_Integer len = lua_rawlen(L, idx);
		bool isArray = len > 0;
		if (isArray) {
			int scanTop = lua_gettop(L);
			lua_pushnil(L);
			while (lua_next(L, idx)) {
				if (!lua_isinteger(L, -2) || lua_tointeger(L, -2) < 1 || lua_tointeger(L, -2) > len) isArray = false;
				lua_pop(L, 1);
				if (!isArray) break;
			}
			lua_settop(L, scanTop);
		}
		if (isArray) {
			compJsonBufAddChar(b, '[');
			for (lua_Integer i = 1; i <= len; ++i) {
				if (i > 1) compJsonBufAddChar(b, ',');
				lua_rawgeti(L, idx, i);
				compJsonValue(L, -1, b, depth + 1);
				lua_pop(L, 1);
			}
			compJsonBufAddChar(b, ']');
		} else {
			compJsonBufAddChar(b, '{');
			bool first = true;
			lua_pushnil(L);
			while (lua_next(L, idx)) {
				if (!first) compJsonBufAddChar(b, ',');
				first = false;
				if (lua_type(L, -2) == LUA_TSTRING) {
					size_t n = 0;
					const char* s = lua_tolstring(L, -2, &n);
					compJsonEscape(L, s, n, b);
				} else if (lua_isinteger(L, -2)) {
					char tmp[32];
					snprintf(tmp, sizeof(tmp), "\"%lld\"", (long long) lua_tointeger(L, -2));
					compJsonBufAddStr(b, tmp);
				} else {
					compJsonBufAddStr(b, "\"\"");
				}
				compJsonBufAddChar(b, ':');
				compJsonValue(L, -1, b, depth + 1);
				lua_pop(L, 1);
			}
			compJsonBufAddChar(b, '}');
		}
		break;
	}
	default:
		compJsonBufAddStr(b, "null");
		break;
	}
}

/* ---------- JSON → Lua（アクションの引数用、最小限） ---------- */
typedef struct { const char* s; } CompJsonParser;

static void compJsonSkip(CompJsonParser* p) {
	while (*p->s == ' ' || *p->s == '\t' || *p->s == '\n' || *p->s == '\r') ++p->s;
}

static bool compJsonParseValue(lua_State* L, CompJsonParser* p, int depth);

static bool compJsonParseString(lua_State* L, CompJsonParser* p) {
	if (*p->s != '"') return false;
	++p->s;
	luaL_Buffer b;
	luaL_buffinit(L, &b);
	while (*p->s && *p->s != '"') {
		char c = *p->s++;
		if (c == '\\' && *p->s) {
			char e = *p->s++;
			switch (e) {
			case 'n': luaL_addchar(&b, '\n'); break;
			case 't': luaL_addchar(&b, '\t'); break;
			case 'r': luaL_addchar(&b, '\r'); break;
			case 'b': luaL_addchar(&b, '\b'); break;
			case 'f': luaL_addchar(&b, '\f'); break;
			case '/': luaL_addchar(&b, '/'); break;
			case '\\': luaL_addchar(&b, '\\'); break;
			case '"': luaL_addchar(&b, '"'); break;
			case 'u': {
				unsigned cp = 0;
				for (int i = 0; i < 4 && p->s[i]; ++i) {
					char h = p->s[i];
					cp = cp * 16 + (unsigned) (h >= '0' && h <= '9' ? h - '0' : h >= 'a' && h <= 'f' ? h - 'a' + 10 : h >= 'A' && h <= 'F' ? h - 'A' + 10 : 0);
				}
				p->s += 4;
				if (cp < 0x80) luaL_addchar(&b, (char) cp);
				else if (cp < 0x800) { luaL_addchar(&b, (char) (0xC0 | (cp >> 6))); luaL_addchar(&b, (char) (0x80 | (cp & 0x3F))); }
				else { luaL_addchar(&b, (char) (0xE0 | (cp >> 12))); luaL_addchar(&b, (char) (0x80 | ((cp >> 6) & 0x3F))); luaL_addchar(&b, (char) (0x80 | (cp & 0x3F))); }
				break;
			}
			default: luaL_addchar(&b, e); break;
			}
		} else {
			luaL_addchar(&b, c);
		}
	}
	if (*p->s != '"') return false;
	++p->s;
	luaL_pushresult(&b);
	return true;
}

static bool compJsonParseValue(lua_State* L, CompJsonParser* p, int depth) {
	if (depth > 32) return false;
	compJsonSkip(p);
	switch (*p->s) {
	case '{': {
		++p->s;
		lua_newtable(L);
		compJsonSkip(p);
		if (*p->s == '}') { ++p->s; return true; }
		for (;;) {
			compJsonSkip(p);
			if (!compJsonParseString(L, p)) return false;
			compJsonSkip(p);
			if (*p->s != ':') return false;
			++p->s;
			if (!compJsonParseValue(L, p, depth + 1)) return false;
			lua_settable(L, -3);
			compJsonSkip(p);
			if (*p->s == ',') { ++p->s; continue; }
			if (*p->s == '}') { ++p->s; return true; }
			return false;
		}
	}
	case '[': {
		++p->s;
		lua_newtable(L);
		compJsonSkip(p);
		if (*p->s == ']') { ++p->s; return true; }
		lua_Integer i = 1;
		for (;;) {
			if (!compJsonParseValue(L, p, depth + 1)) return false;
			lua_rawseti(L, -2, i++);
			compJsonSkip(p);
			if (*p->s == ',') { ++p->s; continue; }
			if (*p->s == ']') { ++p->s; return true; }
			return false;
		}
	}
	case '"':
		return compJsonParseString(L, p);
	case 't':
		if (!strncmp(p->s, "true", 4)) { p->s += 4; lua_pushboolean(L, 1); return true; }
		return false;
	case 'f':
		if (!strncmp(p->s, "false", 5)) { p->s += 5; lua_pushboolean(L, 0); return true; }
		return false;
	case 'n':
		if (!strncmp(p->s, "null", 4)) { p->s += 4; lua_pushnil(L); return true; }
		return false;
	default: {
		char* end = NULL;
		double d = strtod(p->s, &end);
		if (end == p->s) return false;
		p->s = end;
		if (d == floor(d) && fabs(d) < 9007199254740992.0) lua_pushinteger(L, (lua_Integer) d);
		else lua_pushnumber(L, d);
		return true;
	}
	}
}

/* ---------- JNI 入口の保護外 Lua 操作用サンク ----------
 * companionPackCall / companionPackSetUi は JNI 関数であり、その実行中は
 * どの lua_pcall の保護下にも無い。そこで確保系の Lua API（lua_newtable /
 * luaL_Buffer / lua_settable / lua_pushstring 等）がメモリエラーを投げると
 * 受け手が無く、panic 未設定のため abort() になる（lua_getfield が
 * __index のエラーを投げる場合も同じで、その場合はロックを握ったまま
 * 巻き戻る）。そこで両入口の Lua 操作は全て、状態生成時にレジストリへ
 * 登録したサンクを lua_pcall で呼ぶ内側へ移す（mem.read の push サンクと
 * 同じ形。レジストリはメタテーブル無し＝raw 相当で、キーは登録時に
 * インターン済みのため、取得も lightuserdata の push も確保しない）。
 * lua_atpanic による手当ては採らない：panic 関数は戻ると結局 abort() に
 * なる仕様で、JNI 側へエラーとして返すには呼び出し側ごとの setjmp が
 * 別途必要になり、pcall サンクより構造が大きくなるため */

/* companionPackCall の前段：actions の解決・引数 JSON の解析・引数の展開。
 * 戻り値の先頭は結果コード（0=成功、1=actions 未定義、2=アクション未定義、
 * 3=引数 JSON 不正）。成功時は続けて 関数, 引数1..N を返す。
 * Lua エラー（メモリ不足・__index のエラー等）は呼び出し側の pcall が受ける */
typedef struct {
	const char* name;
	const char* argsJson;
} CompPackCallSetup;

static int compPackCallSetupThunk(lua_State* L) {
	CompPackCallSetup* s = (CompPackCallSetup*) lua_touserdata(L, 1);
	lua_pop(L, 1);
	lua_getglobal(L, "actions");
	if (!lua_istable(L, -1)) {
		lua_pop(L, 1);
		lua_pushinteger(L, 1);
		return 1;
	}
	lua_getfield(L, -1, s->name ? s->name : "");
	lua_remove(L, -2);
	if (!lua_isfunction(L, -1)) {
		lua_pop(L, 1);
		lua_pushinteger(L, 2);
		return 1;
	}
	int nargs = 0;
	if (s->argsJson && s->argsJson[0]) {
		CompJsonParser p = { s->argsJson };
		if (!compJsonParseValue(L, &p, 0) || !lua_istable(L, -1)) {
			/* 解析の途中経過がスタックに残っていても全部捨て、コードだけ返す
			 * （従来は途中経過を残したまま入口を抜けていた） */
			lua_settop(L, 0);
			lua_pushinteger(L, 3);
			return 1;
		}
		int argsIdx = lua_gettop(L);
		lua_Integer len = lua_rawlen(L, argsIdx);
		for (lua_Integer i = 1; i <= len; ++i) lua_rawgeti(L, argsIdx, i);
		lua_remove(L, argsIdx);
		nargs = (int) len;
	}
	/* スタックは [関数, 引数...] の形。先頭へ結果コード 0 を差し込む */
	lua_pushinteger(L, 0);
	lua_insert(L, 1);
	return 2 + nargs;
}

/* companionPackSetUi の本体：キー／値を C 側へ写した配列から ui テーブルを
 * 組み、レジストリへ入れる。組み立て途中で Lua エラーが起きても、レジストリ
 * への代入は最後の1回だけなので、前回の ui がそのまま残る */
typedef struct {
	char* key;
	int kind;	/* 0=nil、1=真偽、2=数値、3=文字列 */
	int b;
	double d;
	char* str;
} CompUiEntry;

typedef struct {
	CompUiEntry* entries;
	jsize count;
} CompPackSetUiArgs;

static int compPackSetUiThunk(lua_State* L) {
	CompPackSetUiArgs* a = (CompPackSetUiArgs*) lua_touserdata(L, 1);
	lua_newtable(L);
	for (jsize i = 0; i < a->count; ++i) {
		CompUiEntry* e = &a->entries[i];
		switch (e->kind) {
		case 1:
			lua_pushboolean(L, e->b);
			break;
		case 2:
			if (e->d == floor(e->d) && fabs(e->d) < 9007199254740992.0) lua_pushinteger(L, (lua_Integer) e->d);
			else lua_pushnumber(L, e->d);
			break;
		case 3:
			lua_pushstring(L, e->str ? e->str : "");
			break;
		default:
			lua_pushnil(L);
			break;
		}
		lua_setfield(L, -2, e->key ? e->key : "");
	}
	lua_setfield(L, LUA_REGISTRYINDEX, "companion.ui");
	return 0;
}

/* ---------- ラウンド7（R7-D1/D2/D3）用サンク ----------
 * lua_getglobal は、対象グローバルが未定義のとき名前文字列を新規生成する
 * ため、ヒープ上限近くでは保護外で投げて abort() し得る（未定義は想定内の
 * 通常ケース）。lua_tostring の数値→文字列変換も同じく確保して投げ得る。
 * そこで取得と変換は全て、状態生成時に登録したサンクを lua_pcall で呼ぶ
 * 内側でのみ行い、C 側へはコピーして持ち出す。getglobal は raw 取得では
 * なく pcall 内の通常取得にする：raw 化すると __index を持つグローバル
 * テーブルの意味論が変わるため（判断の記録は fix-Q.md） */
typedef struct {
	const char* name;
} CompGetGlobalArgs;

static int compGetGlobalThunk(lua_State* L) {
	CompGetGlobalArgs* a = (CompGetGlobalArgs*) lua_touserdata(L, 1);
	lua_pop(L, 1);
	lua_getglobal(L, a->name ? a->name : "");
	return 1;
}

/* 値の文字列化を保護の中で行い、C 側バッファ（buf/cap）または malloc した
 * コピー（dyn）へ写すサンク。引数は (値, lightuserdata) */
typedef struct {
	char* buf;
	size_t cap;
	const char* fallback;
	char** dyn;
} CompStrCopyArgs;

static int compStrCopyThunk(lua_State* L) {
	CompStrCopyArgs* a = (CompStrCopyArgs*) lua_touserdata(L, 2);
	/* lua_tolstring は文字列ならそのまま、数値なら変換して長さも返す
	 * （同梱 Lua lapi.c の実装で確認）。lua_tostring との二段呼びは不要 */
	size_t len = 0;
	const char* s = lua_tolstring(L, 1, &len);
	if (a->dyn) {
		const char* srcStr = s ? s : (a->fallback ? a->fallback : "");
		size_t n = s ? len : strlen(srcStr);
		char* d = (char*) malloc(n + 1);
		if (d) {
			memcpy(d, srcStr, n);
			d[n] = 0;
			*a->dyn = d;
		}
	} else if (a->buf && a->cap) {
		if (s) {
			size_t n = len < a->cap - 1 ? len : a->cap - 1;
			memcpy(a->buf, s, n);
			a->buf[n] = 0;
		}
		else if (a->fallback) snprintf(a->buf, a->cap, "%s", a->fallback);
	}
	return 0;
}

/* idx の値を文字列化して固定バッファへ写す（保護外で変換しない）。
 * 変換自体が投げた場合は、エラーオブジェクトが文字列ならそれを写し、
 * それ以外は fallback を残す */
static void compCopyValueString(lua_State* L, int idx, char* buf, size_t cap, const char* fallback) {
	if (!buf || !cap) return;
	snprintf(buf, cap, "%s", fallback ? fallback : "?");
	int absIdx = lua_absindex(L, idx);
	int base = lua_gettop(L);
	lua_getfield(L, LUA_REGISTRYINDEX, "companion.tostring.copy");
	if (!lua_iscfunction(L, -1)) {
		lua_pop(L, 1);
		if (lua_type(L, absIdx) == LUA_TSTRING) {
			const char* s = lua_tostring(L, absIdx);
			if (s) snprintf(buf, cap, "%s", s);
		}
		lua_settop(L, base);
		return;
	}
	CompStrCopyArgs a = { buf, cap, fallback, NULL };
	lua_pushvalue(L, absIdx);
	lua_pushlightuserdata(L, &a);
	if (lua_pcall(L, 2, 0, 0) != LUA_OK) {
		if (lua_type(L, -1) == LUA_TSTRING) {
			const char* s = lua_tostring(L, -1);
			if (s) snprintf(buf, cap, "%s", s);
		}
	}
	lua_settop(L, base);
}

/* idx の値を文字列化して malloc したコピーを返す（呼び出し側が free）。
 * 取得できない場合は fallback のコピーを返す */
static char* compCopyValueAlloc(lua_State* L, int idx, const char* fallback) {
	int absIdx = lua_absindex(L, idx);
	int base = lua_gettop(L);
	char* out = NULL;
	lua_getfield(L, LUA_REGISTRYINDEX, "companion.tostring.copy");
	if (!lua_iscfunction(L, -1)) {
		lua_pop(L, 1);
		const char* s = lua_type(L, absIdx) == LUA_TSTRING ? lua_tostring(L, absIdx) : NULL;
		out = strdup(s ? s : (fallback ? fallback : ""));
		lua_settop(L, base);
		return out;
	}
	CompStrCopyArgs a = { NULL, 0, fallback, &out };
	lua_pushvalue(L, absIdx);
	lua_pushlightuserdata(L, &a);
	if (lua_pcall(L, 2, 0, 0) != LUA_OK) {
		if (!out && lua_type(L, -1) == LUA_TSTRING) {
			const char* s = lua_tostring(L, -1);
			if (s) out = strdup(s);
		}
	}
	lua_settop(L, base);
	if (!out) out = strdup(fallback ? fallback : "");
	return out;
}

/* lua_getglobal を保護の中で行う。成功したら値をスタックに残して 1、
 * 失敗したらスタックを元に戻し、err に文面（文字列化できない場合は
 * "?"）を写して 0 を返す。未登録状態では保護無しに取得せず 0 を返す */
static int compGetGlobalSafe(lua_State* L, const char* name, char* err, size_t errcap) {
	if (err && errcap) snprintf(err, errcap, "%s", "?");
	int base = lua_gettop(L);
	lua_getfield(L, LUA_REGISTRYINDEX, "companion.getglobal");
	if (!lua_iscfunction(L, -1)) {
		lua_pop(L, 1);
		return 0;
	}
	CompGetGlobalArgs a = { name };
	lua_pushlightuserdata(L, &a);
	if (lua_pcall(L, 1, 1, 0) != LUA_OK) {
		if (err && errcap) compCopyValueString(L, -1, err, errcap, "?");
		lua_settop(L, base);
		return 0;
	}
	return 1;
}

/* companionGameFrame の本体：frame の取得・view テーブルの組み立て・
 * frame(view) の実行・エラー文面の C 側への写しを全て保護の中で行う。
 * view 組み立て（lua_newtable / lua_setfield）は確保系であり、pcall の
 * 外で行うと上限近くで受け手の無い throw になる（R7-D3） */
typedef struct {
	uint32_t frame;
	unsigned w;
	unsigned h;
	int hasFunc;
	int rc;
	char err[512];
} CompGameFrameArgs;

static int compGameFrameThunk(lua_State* L) {
	CompGameFrameArgs* a = (CompGameFrameArgs*) lua_touserdata(L, 1);
	lua_pop(L, 1);
	a->hasFunc = 0;
	a->rc = LUA_OK;
	a->err[0] = 0;
	lua_getglobal(L, "frame");
	if (!lua_isfunction(L, -1)) {
		lua_pop(L, 1);
		return 0;
	}
	a->hasFunc = 1;
	lua_newtable(L);
	lua_pushinteger(L, (lua_Integer) a->frame);
	lua_setfield(L, -2, "frame");
	lua_pushinteger(L, (lua_Integer) a->w);
	lua_setfield(L, -2, "width");
	lua_pushinteger(L, (lua_Integer) a->h);
	lua_setfield(L, -2, "height");
	/* Wide view はこのアプリには無いため、余白は常に 0 */
	lua_pushinteger(L, 0);
	lua_setfield(L, -2, "left");
	lua_pushinteger(L, 0);
	lua_setfield(L, -2, "top");
	int rc = lua_pcall(L, 1, 0, 0);
	a->rc = rc;
	if (rc != LUA_OK) {
		const char* s = lua_tostring(L, -1);
		snprintf(a->err, sizeof(a->err), "%s", s ? s : "?");
		lua_pop(L, 1);
	}
	return 0;
}

/* ---------- パックの読み込み・実行 ---------- */
static int compPackPrintShim(lua_State* L) { return l_comp_print(L); }

/* パック用 Lua 状態の生成（本体スクリプトと game.lua で共用するサンドボックス）。
 * 標準ライブラリは base / table / string / math / utf8 だけ。
 * os・io・package・debug と、ファイルや文字列からコードを読み込む関数は出さない */
static lua_State* compLuaNewState(lua_Alloc alloc, const char* code, const char* variant) {
	lua_State* L = lua_newstate(alloc, NULL);
	if (!L) return NULL;
	luaL_requiref(L, "_G", luaopen_base, 1);
	lua_pop(L, 1);
	luaL_requiref(L, "table", luaopen_table, 1);
	lua_pop(L, 1);
	luaL_requiref(L, "string", luaopen_string, 1);
	lua_pop(L, 1);
	luaL_requiref(L, "math", luaopen_math, 1);
	lua_pop(L, 1);
	luaL_requiref(L, "utf8", luaopen_utf8, 1);
	lua_pop(L, 1);
	lua_pushnil(L); lua_setglobal(L, "dofile");
	lua_pushnil(L); lua_setglobal(L, "loadfile");
	lua_pushnil(L); lua_setglobal(L, "load");
	lua_pushnil(L); lua_setglobal(L, "require");
	lua_pushcfunction(L, compPackPrintShim);
	lua_setglobal(L, "print");
	/* mem.read の保護 push 用サンク（l_comp_mem_read のコメント参照）。
	 * ヒープが空の状態生成時に登録するので、ここでの確保は上限に触れない */
	lua_pushcfunction(L, compMemReadPushThunk);
	lua_setfield(L, LUA_REGISTRYINDEX, "companion.memread.push");
	/* JNI 入口（companionPackCall / companionPackSetUi）の保護呼び出し用
	 * サンク。同じく状態生成時に登録する */
	lua_pushcfunction(L, compPackCallSetupThunk);
	lua_setfield(L, LUA_REGISTRYINDEX, "companion.packcall.setup");
	lua_pushcfunction(L, compPackSetUiThunk);
	lua_setfield(L, LUA_REGISTRYINDEX, "companion.pack.setui");
	/* ラウンド7用：getglobal／文字列化コピー／game frame 本体のサンク */
	lua_pushcfunction(L, compGetGlobalThunk);
	lua_setfield(L, LUA_REGISTRYINDEX, "companion.getglobal");
	lua_pushcfunction(L, compStrCopyThunk);
	lua_setfield(L, LUA_REGISTRYINDEX, "companion.tostring.copy");
	lua_pushcfunction(L, compGameFrameThunk);
	lua_setfield(L, LUA_REGISTRYINDEX, "companion.gameframe");
	/* mem */
	static const luaL_Reg memFuncs[] = {
		{ "u8", l_comp_mem_u8 }, { "s8", l_comp_mem_s8 },
		{ "u16", l_comp_mem_u16 }, { "s16", l_comp_mem_s16 },
		{ "u32", l_comp_mem_u32 }, { "s32", l_comp_mem_s32 },
		{ "read", l_comp_mem_read },
		{ "write8", l_comp_mem_write8 }, { "write16", l_comp_mem_write16 },
		{ "write32", l_comp_mem_write32 }, { "write", l_comp_mem_write },
		{ NULL, NULL }
	};
	luaL_newlib(L, memFuncs);
	lua_setglobal(L, "mem");
	/* gfx */
	static const luaL_Reg gfxFuncs[] = {
		{ "decode", l_comp_gfx_decode },
		{ "tilemap", l_comp_gfx_tilemap },
		{ "sprite", l_comp_gfx_sprite },
		{ "layers", l_comp_gfx_layers },
		{ NULL, NULL }
	};
	luaL_newlib(L, gfxFuncs);
	lua_setglobal(L, "gfx");
	/* pack */
	static const luaL_Reg packFuncs[] = {
		{ "require", l_comp_pack_require },
		{ NULL, NULL }
	};
	luaL_newlib(L, packFuncs);
	lua_setglobal(L, "pack");
	/* input */
	static const luaL_Reg inputFuncs[] = {
		{ "confirm", l_comp_input_confirm },
		{ NULL, NULL }
	};
	luaL_newlib(L, inputFuncs);
	lua_setglobal(L, "input");
	/* game */
	lua_newtable(L);
	lua_pushstring(L, code ? code : "");
	lua_setfield(L, -2, "code");
	if (variant && variant[0]) {
		lua_pushstring(L, variant);
		lua_setfield(L, -2, "variant");
	}
	lua_setglobal(L, "game");
	/* ui の受け皿 */
	lua_newtable(L);
	lua_setfield(L, LUA_REGISTRYINDEX, "companion.ui");
	return L;
}

/* game.lua の後始末。フレーム実行中なら、その回が終わるまで待ってから閉じる */
static void compGameUnloadLocked(void) {
	pthread_mutex_lock(&compGameLock);
	if (compGameL) {
		lua_close(compGameL);
		compGameL = NULL;
	}
	compGameLuaMemUsed = 0;
	compGameHasFrame = false;
	compGameDisabled = false;
	compGameErrStreak = 0;
	compGameError[0] = 0;
	compGameNoticePending = false; /* 前の読み込み分の知らせは持ち越さない */
	atomic_store(&compGameMayWrite, false);
	pthread_mutex_unlock(&compGameLock);
}

/* 本体スクリプトの後始末。compPackLock を取った側から呼ばれる前提
 * （game.lua 側の Locked の作法と同じ）。内側で compGameLock を取るため、
 * 取得順序は「パック用 → game 用」になる */
static void compPackUnloadLocked(void) {
	compGameUnloadLocked();
	if (compL) {
		lua_close(compL);
		compL = NULL;
	}
	compLuaMemUsed = 0;
	compPackErrStreak = 0;
	compPackUpdateDisabled = false;
	compImageClear();
	compPackDir[0] = 0;
	compInAction = false;
	compMayWrite = false;
	compConfirmQueued = false;
}

static void compGameSetError(const char* fmt, ...) {
	char buf[512];
	va_list ap;
	va_start(ap, fmt);
	vsnprintf(buf, sizeof(buf), fmt, ap);
	va_end(ap);
	snprintf(compGameError, sizeof(compGameError), "%s", buf);
	/* game.lua の失敗は本体スクリプトへ伝えない（原本どおり、記録だけに出す） */
	LOGI("コンパニオンパックの game.lua: %s", compGameError);
}

/* game.lua を読み込み、トップレベルと init() を実行する（どちらも読み取り専用）。
 * 失敗しても本体スクリプトは落とさず、game.lua だけを無効にする */
static void compGameLoad(const char* gameScript, const char* code, const char* variant) {
	compGameUnloadLocked();
	compGameLuaMemUsed = 0;
	lua_State* L = compLuaNewState(compGameLuaAlloc, code, variant);
	if (!L) {
		compGameSetError("out of memory");
		compGameQueueNotice();
		return;
	}
	compInGameHook = true;
	compLuaArmFor(L, COMP_LUA_BUDGET_LOAD, COMP_LUA_MS_LOAD);
	bool ok = true;
	if (luaL_loadstring(L, gameScript) != LUA_OK || lua_pcall(L, 0, 0, 0) != LUA_OK) {
		char msg[512];
		compCopyValueString(L, -1, msg, sizeof(msg), "?");
		compGameSetError("script load failed: %s", msg);
		lua_pop(L, 1);
		ok = false;
	} else {
		char gerr[512];
		if (!compGetGlobalSafe(L, "init", gerr, sizeof(gerr))) {
			compGameSetError("init failed: %s", gerr);
			ok = false;
		} else if (lua_isfunction(L, -1)) {
			if (lua_pcall(L, 0, 0, 0) != LUA_OK) {
				char msg[512];
				compCopyValueString(L, -1, msg, sizeof(msg), "?");
				compGameSetError("init failed: %s", msg);
				lua_pop(L, 1);
				ok = false;
			}
		} else {
			lua_pop(L, 1);
		}
	}
	compLuaDisarmFor(L);
	compInGameHook = false;
	if (!ok) {
		/* 読み込み・初期実行の失敗は、この時点で利用者への知らせに回す
		 * （従来は記録だけに残り、game.lua が黙って効かなかった） */
		compGameQueueNotice();
		lua_close(L);
		compGameLuaMemUsed = 0;
		return;
	}
	char ferr[512];
	if (compGetGlobalSafe(L, "frame", ferr, sizeof(ferr))) {
		compGameHasFrame = lua_isfunction(L, -1);
		lua_pop(L, 1);
	} else {
		compGameHasFrame = false;
		compGameSetError("frame check failed: %s", ferr);
		/* 読み込み・初期実行の失敗と同じく、利用者への知らせに回す
		 * （frame が黙って効かなくなる形にしない） */
		compGameQueueNotice();
	}
	pthread_mutex_lock(&compGameLock);
	compGameL = L;
	compGameDisabled = false;
	compGameErrStreak = 0;
	pthread_mutex_unlock(&compGameLock);
}

/* エミュレーションスレッドから毎フレーム呼ばれる（mgba_jni.c の runOneFrame）。
 * game.lua の frame(view) を原本の予算（10万命令・2ms）で実行する。
 * エラーか予算超過が 5 回続いたら、次の読み込みまで止める */
static void companionGameFrame(void) {
	if (!compGameL || compGameDisabled || !compGameHasFrame) return;
	if (pthread_mutex_trylock(&compGameLock) != 0) return;
	lua_State* L = compGameL;
	if (!L) {
		pthread_mutex_unlock(&compGameLock);
		return;
	}
	uint32_t frameCount = 0;
	unsigned w = 0, h = 0;
	/* 呼び出し元（runOneFrame）はエミュレーションスレッドが coreLock を握ったままの
	 * 区間なので、ここで取り直すと止まる。握っている間はそのまま読む */
	compLockCore();
	if (core) {
		frameCount = core->frameCounter(core);
		CORE_VIDEO_SIZE(core, &w, &h);
	}
	compUnlockCore();
	/* frame の取得・view の組み立て・実行は compGameFrameThunk を
	 * lua_pcall で呼ぶ内側でのみ行う（R7-D1/D3。サンクのコメント参照）。
	 * 予算フックは組み立てを含む全体に掛かる（従来は実行部のみ） */
	CompGameFrameArgs fa;
	fa.frame = frameCount;
	fa.w = w;
	fa.h = h;
	fa.hasFunc = 0;
	fa.rc = LUA_OK;
	fa.err[0] = 0;
	int stackBase = lua_gettop(L);
	lua_getfield(L, LUA_REGISTRYINDEX, "companion.gameframe");
	if (!lua_iscfunction(L, -1)) {
		/* サンク未登録の状態（通常は存在しない）では保護無しに実行しない */
		lua_pop(L, 1);
		pthread_mutex_unlock(&compGameLock);
		return;
	}
	compInGameHook = true;
	compInFrame = true;
	compFrameWriteBytes = 0;
	compFrameWriteLogged = false;
	compLuaArmFor(L, COMP_LUA_BUDGET_GAME_FRAME, COMP_LUA_MS_GAME_FRAME);
	lua_pushlightuserdata(L, &fa);
	int orc = lua_pcall(L, 1, 0, 0);
	compLuaDisarmFor(L);
	compInFrame = false;
	compInGameHook = false;
	char errbuf[512];
	errbuf[0] = 0;
	int rc = LUA_OK;
	if (orc != LUA_OK) {
		compCopyValueString(L, -1, errbuf, sizeof(errbuf), "?");
		rc = orc;
	} else if (!fa.hasFunc) {
		lua_settop(L, stackBase);
		pthread_mutex_unlock(&compGameLock);
		return;
	} else if (fa.rc != LUA_OK) {
		snprintf(errbuf, sizeof(errbuf), "%s", fa.err[0] ? fa.err : "?");
		rc = fa.rc;
	}
	lua_settop(L, stackBase);
	if (rc != LUA_OK) {
		compGameSetError("frame failed: %s", errbuf);
		if (++compGameErrStreak >= COMP_GAME_ERR_LIMIT) {
			compGameDisabled = true;
			/* 止める時点で利用者への知らせに回す（従来は記録だけで、理由なく
			 * 効かなくなったように見えた） */
			compGameQueueNotice();
			LOGI("コンパニオンパックの game.lua: エラーが続いたため、次の読み込みまで止めます");
		}
	} else {
		compGameErrStreak = 0;
	}
	pthread_mutex_unlock(&compGameLock);
}

JNIEXPORT jboolean JNICALL JNI_FN(companionPackLoad)(JNIEnv* env, jclass clazz, jstring jDir, jstring jScript, jstring jGameScript, jstring jCode, jstring jVariant) {
	(void) clazz;
	char* dir = dupString(env, jDir);
	char* script = dupString(env, jScript);
	char* gameScript = dupString(env, jGameScript);
	char* code = dupString(env, jCode);
	char* variant = dupString(env, jVariant);
	/* 初期実行（最大 250ms）の間もロックを握り、降ろし側はその終了を待ってから
	 * 閉じる。取得順序は「パック用 → coreLock」で、逆順は無い */
	pthread_mutex_lock(&compPackLock);
	compPackUnloadLocked();
	compPackError[0] = 0;
	/* 大きな ROM（32MiB 超）ではパックを読み込まない */
	pthread_mutex_lock(&coreLock);
	bool compBigRom = compMainRomBig();
	pthread_mutex_unlock(&coreLock);
	if (compBigRom) {
		free(dir);
		free(script);
		free(gameScript);
		free(code);
		free(variant);
		pthread_mutex_unlock(&compPackLock);
		return JNI_FALSE;
	}
	bool ok = false;
	if (dir && script) {
		snprintf(compPackDir, sizeof(compPackDir), "%s", dir);
		compLuaMemUsed = 0;
		compL = compLuaNewState(compLuaAlloc, code, variant);
		if (compL) {
			lua_State* L = compL;
			compLuaArm(COMP_LUA_BUDGET_LOAD, COMP_LUA_MS_LOAD);
			if (luaL_loadstring(L, script) != LUA_OK || lua_pcall(L, 0, 0, 0) != LUA_OK) {
				char msg[512];
				compCopyValueString(L, -1, msg, sizeof(msg), "?");
				compSetError("script load failed: %s", msg);
				lua_pop(L, 1);
			} else {
				char gerr[512];
				if (!compGetGlobalSafe(L, "init", gerr, sizeof(gerr))) {
					compSetError("init failed: %s", gerr);
				} else if (lua_isfunction(L, -1)) {
					if (lua_pcall(L, 0, 0, 0) != LUA_OK) {
						char msg[512];
						compCopyValueString(L, -1, msg, sizeof(msg), "?");
						compSetError("init failed: %s", msg);
						lua_pop(L, 1);
					}
				} else {
					lua_pop(L, 1);
				}
				ok = compPackError[0] == 0;
			}
			compLuaDisarm();
			if (!ok) {
				compPackUnloadLocked();
			} else if (gameScript && gameScript[0]) {
				/* game.lua は本体が読み込めたときだけ、並べて読み込む */
				compGameLoad(gameScript, code, variant);
			}
		}
	}
	free(dir);
	free(script);
	free(gameScript);
	free(code);
	free(variant);
	pthread_mutex_unlock(&compPackLock);
	return ok;
}

/* game.lua の frame() からの書き込み許可（Kotlin 側の門番の結果を受け取る） */
JNIEXPORT void JNICALL JNI_FN(companionPackSetGameWrite)(JNIEnv* env, jclass clazz, jboolean jAllowed) {
	(void) env;
	(void) clazz;
	atomic_store(&compGameMayWrite, jAllowed == JNI_TRUE);
}

JNIEXPORT void JNICALL JNI_FN(companionPackUnload)(JNIEnv* env, jclass clazz) {
	(void) env;
	(void) clazz;
	pthread_mutex_lock(&compPackLock);
	compPackUnloadLocked();
	pthread_mutex_unlock(&compPackLock);
}

JNIEXPORT jstring JNICALL JNI_FN(companionPackLastError)(JNIEnv* env, jclass clazz) {
	(void) clazz;
	return (*env)->NewStringUTF(env, compPackError);
}

/* game.lua が使えなくなったことの知らせを受け取る（受け取ったら消える）。
 * 知らせが無ければ null。読み込み失敗と、frame() の連続失敗で止まったときに立つ */
JNIEXPORT jstring JNICALL JNI_FN(companionGameTakeError)(JNIEnv* env, jclass clazz) {
	(void) clazz;
	if (!compGameNoticePending) return NULL;
	compGameNoticePending = false;
	char buf[512];
	snprintf(buf, sizeof(buf), "%s", compGameNotice);
	return (*env)->NewStringUTF(env, buf);
}

/* probe(): パックがこの ROM に対応しない理由を返す。対応する（か probe が無い）なら null */
JNIEXPORT jstring JNICALL JNI_FN(companionPackProbe)(JNIEnv* env, jclass clazz) {
	(void) clazz;
	pthread_mutex_lock(&compPackLock);
	if (!compL) { pthread_mutex_unlock(&compPackLock); return NULL; }
	lua_State* L = compL;
	char gerr[512];
	if (!compGetGlobalSafe(L, "probe", gerr, sizeof(gerr))) {
		compSetError("probe failed: %s", gerr);
		jstring gerrOut = (*env)->NewStringUTF(env, compPackError);
		pthread_mutex_unlock(&compPackLock);
		return gerrOut;
	}
	if (!lua_isfunction(L, -1)) { lua_pop(L, 1); pthread_mutex_unlock(&compPackLock); return NULL; }
	compLuaArm(COMP_LUA_BUDGET_UPDATE, COMP_LUA_MS_UPDATE);
	if (lua_pcall(L, 0, 1, 0) != LUA_OK) {
		char msg[512];
		compCopyValueString(L, -1, msg, sizeof(msg), "?");
		compSetError("probe failed: %s", msg);
		lua_pop(L, 1);
		compLuaDisarm();
		jstring err = (*env)->NewStringUTF(env, compPackError);
		pthread_mutex_unlock(&compPackLock);
		return err;
	}
	compLuaDisarm();
	if (lua_isnil(L, -1) || lua_isboolean(L, -1)) { lua_pop(L, 1); pthread_mutex_unlock(&compPackLock); return NULL; }
	char* s = compCopyValueAlloc(L, -1, "");
	jstring out = (*env)->NewStringUTF(env, s ? s : "");
	free(s);
	lua_pop(L, 1);
	pthread_mutex_unlock(&compPackLock);
	return out;
}

/* ui の状態をスクリプトへ渡す（原本の setScriptUi と同じ形）。
 * tick のたびに呼ばれる。キー／値はまず JNI だけで C 側の配列へ写し、
 * Lua へ触れる組み立ては compPackSetUiThunk を lua_pcall で呼ぶ内側でだけ
 * 行う（保護外で確保系 API がメモリエラーを投げると abort() になるため。
 * サンクのコメント参照）。Lua 側の失敗時は前回の ui が残る。この入口は
 * 戻り値もエラー通知の経路も無いため、失敗は compPackError へは残さず
 * 黙って捨てる（従来はプロセスが異常終了していた） */
JNIEXPORT void JNICALL JNI_FN(companionPackSetUi)(JNIEnv* env, jclass clazz, jobjectArray jKeys, jobjectArray jValues) {
	(void) clazz;
	pthread_mutex_lock(&compPackLock);
	if (!compL || !jKeys || !jValues) { pthread_mutex_unlock(&compPackLock); return; }
	lua_State* L = compL;
	jsize n = (*env)->GetArrayLength(env, jKeys);
	CompUiEntry* entries = NULL;
	if (n > 0) {
		entries = (CompUiEntry*) calloc((size_t) n, sizeof(CompUiEntry));
		if (!entries) { pthread_mutex_unlock(&compPackLock); return; }
	}
	jclass boolClass = (*env)->FindClass(env, "java/lang/Boolean");
	jclass numClass = (*env)->FindClass(env, "java/lang/Number");
	jclass strClass = (*env)->FindClass(env, "java/lang/String");
	bool oom = false;
	for (jsize i = 0; i < n && !oom; ++i) {
		CompUiEntry* e = &entries[i];
		jstring jk = (jstring) (*env)->GetObjectArrayElement(env, jKeys, (jsize) i);
		jobject jv = (*env)->GetObjectArrayElement(env, jValues, (jsize) i);
		const char* keyRaw = jk ? (*env)->GetStringUTFChars(env, jk, NULL) : NULL;
		e->key = strdup(keyRaw ? keyRaw : "");
		if (keyRaw) (*env)->ReleaseStringUTFChars(env, jk, keyRaw);
		if (!e->key) { oom = true; break; }
		if (!jv) continue;	/* kind 0 = nil */
		if ((*env)->IsInstanceOf(env, jv, boolClass)) {
			jmethodID m = (*env)->GetMethodID(env, boolClass, "booleanValue", "()Z");
			e->b = (*env)->CallBooleanMethod(env, jv, m) ? 1 : 0;
			e->kind = 1;
		} else if ((*env)->IsInstanceOf(env, jv, numClass)) {
			jmethodID m = (*env)->GetMethodID(env, numClass, "doubleValue", "()D");
			e->d = (*env)->CallDoubleMethod(env, jv, m);
			e->kind = 2;
		} else if ((*env)->IsInstanceOf(env, jv, strClass)) {
			jstring js = (jstring) jv;
			const char* sv = (*env)->GetStringUTFChars(env, js, NULL);
			e->str = strdup(sv ? sv : "");
			if (sv) (*env)->ReleaseStringUTFChars(env, js, sv);
			if (!e->str) { oom = true; break; }
			e->kind = 3;
		}
		/* 文字列でも真偽値でも数値でもない値（オブジェクト／配列等）は nil に倒す */
	}
	if (!oom) {
		CompPackSetUiArgs args;
		args.entries = entries;
		args.count = n;
		int stackBase = lua_gettop(L);
		lua_getfield(L, LUA_REGISTRYINDEX, "companion.pack.setui");
		if (lua_iscfunction(L, -1)) {
			lua_pushlightuserdata(L, &args);
			if (lua_pcall(L, 1, 0, 0) != LUA_OK) lua_pop(L, 1);
		} else {
			/* サンク未登録の状態（compLuaNewState 経由でない状態。通常は
			 * 存在しない）では、保護無しに組み立てず何もしない */
			lua_pop(L, 1);
		}
		lua_settop(L, stackBase);
	}
	if (entries) {
		for (jsize i = 0; i < n; ++i) { free(entries[i].key); free(entries[i].str); }
		free(entries);
	}
	pthread_mutex_unlock(&compPackLock);
}

/* update(ui) を呼び、結果を JSON で返す。失敗したら null（理由は companionPackLastError）。
 * エラーが COMP_PACK_ERR_LIMIT 回続いたら、次の読み込みまで呼ばずに null を返す
 * （game.lua の frame() の歯止めと同じ作法。理由は compPackError に残したままにする） */
JNIEXPORT jstring JNICALL JNI_FN(companionPackUpdate)(JNIEnv* env, jclass clazz) {
	(void) clazz;
	pthread_mutex_lock(&compPackLock);
	if (!compL) { pthread_mutex_unlock(&compPackLock); return NULL; }
	if (compPackUpdateDisabled) { pthread_mutex_unlock(&compPackLock); return NULL; }
	lua_State* L = compL;
	compPackError[0] = 0;
	char gerr[512];
	if (!compGetGlobalSafe(L, "update", gerr, sizeof(gerr))) { compSetError("update failed: %s", gerr); compPackNoteUpdateError(); pthread_mutex_unlock(&compPackLock); return NULL; }
	if (!lua_isfunction(L, -1)) { lua_pop(L, 1); compSetError("update is not defined"); compPackNoteUpdateError(); pthread_mutex_unlock(&compPackLock); return NULL; }
	lua_getfield(L, LUA_REGISTRYINDEX, "companion.ui");
	compInAction = false;
	compMayWrite = false;
	compLuaArm(COMP_LUA_BUDGET_UPDATE, COMP_LUA_MS_UPDATE);
	if (lua_pcall(L, 1, 1, 0) != LUA_OK) {
		char msg[512];
		compCopyValueString(L, -1, msg, sizeof(msg), "?");
		compSetError("update failed: %s", msg);
		compPackNoteUpdateError();
		lua_pop(L, 1);
		compLuaDisarm();
		pthread_mutex_unlock(&compPackLock);
		return NULL;
	}
	compLuaDisarm();
	if (!lua_istable(L, -1)) { lua_pop(L, 1); compSetError("update did not return a table"); compPackNoteUpdateError(); pthread_mutex_unlock(&compPackLock); return NULL; }
	/* 走査中に相対位置がずれないよう、結果の位置を先に確定させる */
	int resultIdx = lua_gettop(L);
	CompJsonBuf b;
	compJsonBufInit(&b);
	compJsonValue(L, resultIdx, &b, 0);
	jstring out = (*env)->NewStringUTF(env, (!b.oom && b.buf) ? b.buf : "{}");
	compJsonBufFree(&b);
	lua_settop(L, resultIdx - 1);
	/* 成功したら連続失敗の回数を戻す（一過性のエラーでは自動で回復する） */
	compPackErrStreak = 0;
	pthread_mutex_unlock(&compPackLock);
	return out;
}

/* actions.<name>(args...) を呼ぶ。引数は JSON 配列。結果を JSON で返す */
JNIEXPORT jstring JNICALL JNI_FN(companionPackCall)(JNIEnv* env, jclass clazz, jstring jName, jstring jArgsJson, jboolean jMayWrite) {
	(void) clazz;
	pthread_mutex_lock(&compPackLock);
	if (!compL) { pthread_mutex_unlock(&compPackLock); return NULL; }
	char* name = dupString(env, jName);
	char* argsJson = dupString(env, jArgsJson);
	lua_State* L = compL;
	compPackError[0] = 0;
	jstring result = NULL;
	/* 前段（actions の解決・引数 JSON の解析・引数の展開）は
	 * compPackCallSetupThunk を lua_pcall で呼ぶ内側で行う。保護外のまま
	 * 解析すると、メモリエラー（上限近くまで到達可能なオブジェクトを
	 * 保持した状態では最小の入力でも起きる）や actions の __index の
	 * エラーで longjmp の受け手が無く abort() になり、ロックと
	 * name/argsJson も抱えたまま巻き戻る（サンクのコメント参照） */
	int stackBase = lua_gettop(L);
	CompPackCallSetup setup;
	setup.name = name;
	setup.argsJson = argsJson;
	lua_getfield(L, LUA_REGISTRYINDEX, "companion.packcall.setup");
	if (!lua_iscfunction(L, -1)) {
		/* サンク未登録の状態（compLuaNewState 経由でない状態。通常は存在しない） */
		lua_pop(L, 1);
		compSetError("action failed: %s", "?");
		free(name);
		free(argsJson);
		pthread_mutex_unlock(&compPackLock);
		return NULL;
	}
	lua_pushlightuserdata(L, &setup);
	if (lua_pcall(L, 1, LUA_MULTRET, 0) != LUA_OK) {
		/* Lua エラーは文字列のときだけ文面へ写す（数値等のエラー
		 * オブジェクトを lua_tostring で変換すると、その変換の確保が
		 * 保護外で再び投げ得るため） */
		const char* msg = lua_type(L, -1) == LUA_TSTRING ? lua_tostring(L, -1) : NULL;
		compSetError("action failed: %s", msg ? msg : "?");
		lua_settop(L, stackBase);
		free(name);
		free(argsJson);
		pthread_mutex_unlock(&compPackLock);
		return NULL;
	}
	int setupCode = (int) lua_tointeger(L, stackBase + 1);
	if (setupCode != 0) {
		if (setupCode == 1) compSetError("actions is not defined");
		else if (setupCode == 2) compSetError("action not found: %s", name ? name : "?");
		else compSetError("bad action arguments");
		lua_settop(L, stackBase);
		free(name);
		free(argsJson);
		pthread_mutex_unlock(&compPackLock);
		return NULL;
	}
	lua_remove(L, stackBase + 1);
	int nargs = lua_gettop(L) - stackBase - 1;
	compInAction = true;
	compMayWrite = jMayWrite;
	compWriteBytes = 0;
	compLuaArm(COMP_LUA_BUDGET_UPDATE, COMP_LUA_MS_UPDATE);
	int rc = lua_pcall(L, nargs, 1, 0);
	compLuaDisarm();
	compInAction = false;
	compMayWrite = false;
	if (rc != LUA_OK) {
		char msg[512];
		compCopyValueString(L, -1, msg, sizeof(msg), "?");
		compSetError("action failed: %s", msg);
		lua_pop(L, 1);
		free(name);
		free(argsJson);
		pthread_mutex_unlock(&compPackLock);
		return NULL;
	}
	if (lua_istable(L, -1)) {
		/* 走査中に相対位置がずれないよう、結果の位置を先に確定させる */
		int resultIdx = lua_gettop(L);
		CompJsonBuf b;
		compJsonBufInit(&b);
		compJsonValue(L, resultIdx, &b, 0);
		result = (*env)->NewStringUTF(env, (!b.oom && b.buf) ? b.buf : "null");
		compJsonBufFree(&b);
		lua_settop(L, resultIdx - 1);
	} else {
		lua_pop(L, 1);
	}
	free(name);
	free(argsJson);
	pthread_mutex_unlock(&compPackLock);
	return result;
}

/* input.confirm() の予約を取り出す（Kotlin 側が本体へ A を 4 フレーム入れる） */
JNIEXPORT jboolean JNICALL JNI_FN(companionPackTakeConfirm)(JNIEnv* env, jclass clazz) {
	(void) env;
	(void) clazz;
	if (!compConfirmQueued) return false;
	compConfirmQueued = false;
	return true;
}

/* "gfx:..." キーの絵を [幅, 高さ, ARGB...] で返す */
JNIEXPORT jintArray JNICALL JNI_FN(companionPackImage)(JNIEnv* env, jclass clazz, jstring jKey) {
	(void) clazz;
	char* key = dupString(env, jKey);
	jintArray out = NULL;
	if (key && !strncmp(key, "gfx:", 4)) {
		uint32_t want = (uint32_t) strtoul(key + 4, NULL, 16);
		CompImage* img = compImageFind(want);
		if (img) {
			jsize n = 2 + (jsize) img->w * img->h;
			out = (*env)->NewIntArray(env, n);
			jint* buf = malloc(sizeof(jint) * (size_t) n);
			if (!buf) {
				out = NULL;
			} else {
				buf[0] = img->w;
				buf[1] = img->h;
				memcpy(buf + 2, img->px, sizeof(jint) * (size_t) img->w * img->h);
				if (out) (*env)->SetIntArrayRegion(env, out, 0, n, buf);
				free(buf);
			}
		}
	}
	free(key);
	return out;
}
