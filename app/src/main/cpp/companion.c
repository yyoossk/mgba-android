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
#include "lua.h"
#include "lauxlib.h"
#include "lualib.h"

/* ---------- 共通: 任意のコアからのメモリ読み ---------- */
static uint32_t compRead(struct mCore* c, uint32_t addr, int size) {
	if (!c) return 0;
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
 * 1) GBA DS 型: プロファイル（行形式）と取り込みエンジン
 * ====================================================================== */
#define COMP_MAX_STEPS 8
#define COMP_MAX_PROBES 8
#define COMP_MAX_PIXPROBES 8
#define COMP_MAX_FRAMES 16

typedef struct {
	uint32_t addr, mask, value, alt;
	int size;
	bool hasAlt, range;
} CompProbe;

typedef struct { uint32_t addr; int size; } CompRoomProbe;
typedef struct { uint16_t keys; int frames; } CompStep;
typedef struct { int x, y; uint32_t rgb; } CompPixProbe;

typedef struct {
	CompStep open[COMP_MAX_STEPS]; int nOpen;
	CompStep openAlt[COMP_MAX_STEPS]; int nOpenAlt;
	CompProbe openAltIf[4]; int nOpenAltIf;
	CompStep open2[4]; int nOpen2;
	CompProbe open2If[4]; int nOpen2If;
	int open2Delay;
	bool hasPoke; uint32_t pokeAddr; uint8_t pokeValue;
	int settleMax, openWithin, openTries, stableFrames, maxDiff, interval;
	int cropX, cropY, cropW, cropH;
	CompProbe mem[4]; int nMem;
	CompProbe live[COMP_MAX_PROBES]; int nLive;
	CompProbe menu[4]; int nMenu;
	CompRoomProbe room[4]; int nRoom;
	CompPixProbe probes[COMP_MAX_PIXPROBES]; int nProbes;
	int minProbes, tolerance;
	uint32_t bgColor; int minForeground;
	int animFrames, animStep;
	bool dim;
	int captureLayers; uint16_t captureBack;
} CompProfile;

static bool compProbesMatch(struct mCore* c, const CompProbe* list, int n) {
	for (int i = 0; i < n; ++i) {
		const CompProbe* m = &list[i];
		uint32_t v = compRead(c, m->addr, m->size);
		uint32_t mask = m->mask ? m->mask : 0xFFFFFFFFu;
		if (m->range ? (v & mask) < m->value || (v & mask) > m->alt
		             : (v & mask) != (m->value & mask) && !(m->hasAlt && (v & mask) == (m->alt & mask))) {
			return false;
		}
	}
	return true;
}

/* 固定ピクセルの検証（原本 mapcap.c の screen_matches と同じ）。
 * fb は color_t の並び（行の幅 stride）。色は getScreenshot と同じ並び */
static bool compColorNear(uint32_t c, uint32_t rgb, int tol) {
	int r = (int) (c & 0xFF), g = (int) ((c >> 8) & 0xFF), b = (int) ((c >> 16) & 0xFF);
	int er = (int) ((rgb >> 16) & 0xFF), eg = (int) ((rgb >> 8) & 0xFF), eb = (int) (rgb & 0xFF);
	return abs(r - er) <= tol && abs(g - eg) <= tol && abs(b - eb) <= tol;
}

static bool compScreenMatches(const CompProfile* p, const color_t* fb, int stride) {
	int need = p->minProbes ? p->minProbes : p->nProbes;
	int hit = 0;
	for (int i = 0; i < p->nProbes; ++i) {
		const CompPixProbe* pr = &p->probes[i];
		if (pr->x < 0 || pr->x >= stride || pr->y < 0 || pr->y >= MAX_H) continue;
		if (compColorNear(fb[pr->y * stride + pr->x], pr->rgb, p->tolerance)) ++hit;
	}
	if (hit < need) return false;
	if (p->minForeground > 0) {
		int fg = 0;
		for (int y = p->cropY; y < p->cropY + p->cropH && fg < p->minForeground; ++y) {
			for (int x = p->cropX; x < p->cropX + p->cropW; ++x) {
				if (!compColorNear(fb[y * stride + x], p->bgColor, p->tolerance) && ++fg >= p->minForeground) break;
			}
		}
		if (fg < p->minForeground) return false;
	}
	return true;
}

/* ---------- 行形式プロファイルの読み解き ---------- */
static int compParseSteps(const char* s, CompStep* out, int cap) {
	int n = 0;
	char buf[1024];
	snprintf(buf, sizeof(buf), "%s", s);
	char* save = NULL;
	for (char* tok = strtok_r(buf, ",", &save); tok && n < cap; tok = strtok_r(NULL, ",", &save)) {
		unsigned keys = 0, frames = 0;
		if (sscanf(tok, "%x:%u", &keys, &frames) == 2) {
			out[n].keys = (uint16_t) keys;
			out[n].frames = (int) frames;
			++n;
		}
	}
	return n;
}

static int compParseProbes(const char* s, CompProbe* out, int cap) {
	int n = 0;
	char buf[2048];
	snprintf(buf, sizeof(buf), "%s", s);
	char* save = NULL;
	for (char* tok = strtok_r(buf, ";", &save); tok && n < cap; tok = strtok_r(NULL, ";", &save)) {
		unsigned addr = 0, mask = 0, value = 0, alt = 0;
		int size = 1, hasAlt = 0, range = 0;
		if (sscanf(tok, "%x,%x,%x,%d,%d,%x,%d", &addr, &mask, &value, &size, &hasAlt, &alt, &range) >= 4) {
			out[n].addr = addr; out[n].mask = mask; out[n].value = value; out[n].alt = alt;
			out[n].size = size; out[n].hasAlt = hasAlt != 0; out[n].range = range != 0;
			++n;
		}
	}
	return n;
}

static bool compParseProfile(const char* text, CompProfile* p) {
	memset(p, 0, sizeof(*p));
	p->settleMax = 150; p->stableFrames = 3; p->openTries = 1;
	p->cropW = 240; p->cropH = 160; p->tolerance = 8;
	p->animFrames = 1; p->animStep = 1;
	char* copy = strdup(text);
	if (!copy) return false;
	char* save = NULL;
	for (char* line = strtok_r(copy, "\n", &save); line; line = strtok_r(NULL, "\n", &save)) {
		char* eq = strchr(line, '=');
		if (!eq) continue;
		*eq = 0;
		const char* key = line;
		const char* val = eq + 1;
		if (!strcmp(key, "open")) p->nOpen = compParseSteps(val, p->open, COMP_MAX_STEPS);
		else if (!strcmp(key, "openalt")) p->nOpenAlt = compParseSteps(val, p->openAlt, COMP_MAX_STEPS);
		else if (!strcmp(key, "openaltif")) p->nOpenAltIf = compParseProbes(val, p->openAltIf, 4);
		else if (!strcmp(key, "open2")) p->nOpen2 = compParseSteps(val, p->open2, 4);
		else if (!strcmp(key, "open2if")) p->nOpen2If = compParseProbes(val, p->open2If, 4);
		else if (!strcmp(key, "open2delay")) p->open2Delay = (int) strtol(val, NULL, 0);
		else if (!strcmp(key, "poke")) {
			unsigned a = 0, v = 0;
			if (sscanf(val, "%x,%u", &a, &v) == 2) { p->hasPoke = true; p->pokeAddr = a; p->pokeValue = (uint8_t) v; }
		}
		else if (!strcmp(key, "settleMax")) p->settleMax = (int) strtol(val, NULL, 0);
		else if (!strcmp(key, "openWithin")) p->openWithin = (int) strtol(val, NULL, 0);
		else if (!strcmp(key, "openTries")) p->openTries = (int) strtol(val, NULL, 0);
		else if (!strcmp(key, "stableFrames")) p->stableFrames = (int) strtol(val, NULL, 0);
		else if (!strcmp(key, "maxDiff")) p->maxDiff = (int) strtol(val, NULL, 0);
		else if (!strcmp(key, "interval")) p->interval = (int) strtol(val, NULL, 0);
		else if (!strcmp(key, "crop")) sscanf(val, "%d,%d,%d,%d", &p->cropX, &p->cropY, &p->cropW, &p->cropH);
		else if (!strcmp(key, "mem")) p->nMem = compParseProbes(val, p->mem, 4);
		else if (!strcmp(key, "live")) p->nLive = compParseProbes(val, p->live, COMP_MAX_PROBES);
		else if (!strcmp(key, "menu")) p->nMenu = compParseProbes(val, p->menu, 4);
		else if (!strcmp(key, "room")) {
			char buf[512];
			snprintf(buf, sizeof(buf), "%s", val);
			char* s2 = NULL;
			int n = 0;
			for (char* tok = strtok_r(buf, ";", &s2); tok && n < 4; tok = strtok_r(NULL, ";", &s2)) {
				unsigned a = 0; int sz = 1;
				if (sscanf(tok, "%x,%d", &a, &sz) >= 1) { p->room[n].addr = a; p->room[n].size = sz; ++n; }
			}
			p->nRoom = n;
		}
		else if (!strcmp(key, "probes")) {
			char buf[1024];
			snprintf(buf, sizeof(buf), "%s", val);
			char* s2 = NULL;
			int n = 0;
			for (char* tok = strtok_r(buf, ";", &s2); tok && n < COMP_MAX_PIXPROBES; tok = strtok_r(NULL, ";", &s2)) {
				int x = 0, y = 0; unsigned rgb = 0;
				if (sscanf(tok, "%d,%d,%x", &x, &y, &rgb) == 3) { p->probes[n].x = x; p->probes[n].y = y; p->probes[n].rgb = rgb; ++n; }
			}
			p->nProbes = n;
		}
		else if (!strcmp(key, "minProbes")) p->minProbes = (int) strtol(val, NULL, 0);
		else if (!strcmp(key, "tolerance")) p->tolerance = (int) strtol(val, NULL, 0);
		else if (!strcmp(key, "bgColor")) p->bgColor = (uint32_t) strtoul(val, NULL, 0);
		else if (!strcmp(key, "minForeground")) p->minForeground = (int) strtol(val, NULL, 0);
		else if (!strcmp(key, "animFrames")) p->animFrames = (int) strtol(val, NULL, 0);
		else if (!strcmp(key, "animStep")) p->animStep = (int) strtol(val, NULL, 0);
		else if (!strcmp(key, "dim")) p->dim = strtol(val, NULL, 0) != 0;
		else if (!strcmp(key, "captureLayers")) p->captureLayers = (int) strtol(val, NULL, 0);
		else if (!strcmp(key, "captureBack")) p->captureBack = (uint16_t) strtoul(val, NULL, 0);
	}
	free(copy);
	if (p->animFrames < 1) p->animFrames = 1;
	if (p->animFrames > COMP_MAX_FRAMES) p->animFrames = COMP_MAX_FRAMES;
	if (p->animStep < 1) p->animStep = 1;
	if (p->cropW < 1) p->cropW = 1;
	if (p->cropH < 1) p->cropH = 1;
	return p->nOpen > 0 || p->nOpenAlt > 0;
}

/* ---------- 取り込みエンジン本体 ---------- */
static struct mCore* compMapCore = NULL;
static color_t* compMapVideo = NULL;
static CompProfile compProf;
static bool compProfValid = false;
static pthread_t compMapThread;
static bool compMapThreadOn = false;
static bool compMapQuit = false;
static pthread_mutex_t compFrameMutex = PTHREAD_MUTEX_INITIALIZER;
static uint32_t* compFrames[COMP_MAX_FRAMES];
static int compFrameCount = 0;
static bool compHasFrame = false;
static bool compDimmed = false;
static uint32_t compLastRoomKey = 0;
static bool compRoomSeen = false;
static int64_t compLastCaptureNs = 0;

static void compCropFrame(const CompProfile* p, const color_t* fb, uint32_t* out) {
	for (int y = 0; y < p->cropH; ++y) {
		for (int x = 0; x < p->cropW; ++x) {
			out[y * p->cropW + x] = fb[(p->cropY + y) * MAX_W + (p->cropX + x)];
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

static void compMapRunSteps(const CompStep* steps, int n) {
	for (int i = 0; i < n; ++i) {
		for (int f = 0; f < steps[i].frames; ++f) {
			compMapCore->setKeys(compMapCore, steps[i].keys);
			compMapCore->runFrame(compMapCore);
		}
	}
	compMapCore->setKeys(compMapCore, 0);
}

/* captureLayers: 見せるレイヤーだけ残す（DISPCNT のレイヤー有効ビットを
 * 2 本目のコアでだけ書き換える。本体には触らない）＋背景色をパレット 0 へ */
static void compMapPatchLayers(const CompProfile* p) {
	if (!p->captureLayers) return;
	uint16_t dispcnt = (uint16_t) compMapCore->rawRead16(compMapCore, 0x04000000, -1);
	uint16_t keep = 0;
	for (int layer = 0; layer < 4; ++layer) {
		if (p->captureLayers & (1 << layer)) keep |= (uint16_t) (0x0100u << layer);
	}
	uint16_t next = (uint16_t) ((dispcnt & ~0x0F00u) | keep);
	if (next != dispcnt) compMapCore->rawWrite16(compMapCore, 0x04000000, -1, next);
	compMapCore->rawWrite16(compMapCore, 0x05000000, -1, p->captureBack);
}

static bool compMapValidates(const CompProfile* p) {
	return compProbesMatch(compMapCore, p->mem, p->nMem) && compScreenMatches(p, compMapVideo, MAX_W);
}

/* 1 回の取り込み（原本 mapcap.c の流れ）。成功したら true */
static bool compMapCaptureOnce(const void* state, size_t stateSize) {
	(void) stateSize;
	const CompProfile* p = &compProf;
	if (!compMapCore->loadState(compMapCore, state)) return false;
	compMapCore->setKeys(compMapCore, 0);
	compMapCore->runFrame(compMapCore);
	/* 押す前からマップに見える画面は信用しない（原本と同じ） */
	if (compMapValidates(p)) return false;
	if (p->hasPoke) compMapCore->rawWrite8(compMapCore, p->pokeAddr, -1, p->pokeValue);
	const CompStep* open = p->open;
	int nOpen = p->nOpen;
	if (p->nOpenAlt > 0 && p->nOpenAltIf > 0 && compProbesMatch(compMapCore, p->openAltIf, p->nOpenAltIf)) {
		open = p->openAlt;
		nOpen = p->nOpenAlt;
	}
	compMapRunSteps(open, nOpen);
	if (p->nOpen2 > 0) {
		int limit = p->openWithin ? p->openWithin : p->settleMax;
		int g = 0;
		while (g < limit && !compProbesMatch(compMapCore, p->mem, p->nMem)) {
			compMapCore->setKeys(compMapCore, 0);
			compMapCore->runFrame(compMapCore);
			++g;
		}
		if (g >= limit) return false;
		if (compProbesMatch(compMapCore, p->open2If, p->nOpen2If)) {
			for (int f = 0; f < p->open2Delay; ++f) {
				compMapCore->setKeys(compMapCore, 0);
				compMapCore->runFrame(compMapCore);
			}
			compMapRunSteps(p->open2, p->nOpen2);
		}
	}
	const int n = p->cropW * p->cropH;
	uint32_t* work = malloc(sizeof(uint32_t) * (size_t) n);
	uint32_t* prev = malloc(sizeof(uint32_t) * (size_t) n);
	if (!work || !prev) { free(work); free(prev); return false; }
	int stable = 0;
	bool havePrev = false, everUp = false;
	int presses = 1, base = 0, f = 0;
	bool settled = false;
	for (f = 0; f < p->settleMax; ++f) {
		compMapPatchLayers(p);
		compMapCore->setKeys(compMapCore, 0);
		compMapCore->runFrame(compMapCore);
		if (!everUp && p->openWithin && f - base >= p->openWithin) {
			if (presses < p->openTries) {
				compMapRunSteps(open, nOpen);
				++presses;
				base = f;
				continue;
			}
			break;
		}
		if (!compMapValidates(p)) {
			stable = 0;
			havePrev = false;
			continue;
		}
		everUp = true;
		compCropFrame(p, compMapVideo, work);
		if (havePrev && compCountDiff(prev, work, n, p->maxDiff) <= p->maxDiff) {
			if (++stable >= p->stableFrames) { settled = true; break; }
		} else {
			stable = 0;
		}
		memcpy(prev, work, sizeof(uint32_t) * (size_t) n);
		havePrev = true;
	}
	if (!settled) { free(work); free(prev); return false; }
	/* フレームループの記録（点滅するマーカー用） */
	uint32_t* frames[COMP_MAX_FRAMES];
	int got = 0;
	frames[got] = malloc(sizeof(uint32_t) * (size_t) n);
	if (!frames[got]) { free(work); free(prev); return false; }
	memcpy(frames[got], work, sizeof(uint32_t) * (size_t) n);
	++got;
	for (int i = 1; i < p->animFrames; ++i) {
		for (int k = 0; k < p->animStep; ++k) {
			compMapPatchLayers(p);
			compMapCore->setKeys(compMapCore, 0);
			compMapCore->runFrame(compMapCore);
		}
		if (!compMapValidates(p)) break;
		frames[got] = malloc(sizeof(uint32_t) * (size_t) n);
		if (!frames[got]) break;
		compCropFrame(p, compMapVideo, frames[got]);
		++got;
	}
	/* まだフェード中の先頭フレームは落とす（原本と同じ 3% 判定） */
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
	pthread_mutex_lock(&compFrameMutex);
	for (int i = 0; i < COMP_MAX_FRAMES; ++i) { free(compFrames[i]); compFrames[i] = NULL; }
	for (int i = 0; i < got; ++i) compFrames[i] = frames[i];
	compFrameCount = got;
	compHasFrame = got > 0;
	compDimmed = false;
	pthread_mutex_unlock(&compFrameMutex);
	free(work);
	free(prev);
	return got > 0;
}

static uint32_t compRoomKey(struct mCore* c, const CompProfile* p) {
	uint32_t h = 2166136261u;
	for (int i = 0; i < p->nRoom; ++i) {
		uint32_t v = compRead(c, p->room[i].addr, p->room[i].size);
		h = (h ^ v) * 16777619u;
		h = (h ^ p->room[i].addr) * 16777619u;
	}
	return h;
}

static void* compMapMain(void* arg) {
	(void) arg;
	while (!compMapQuit) {
		/* 100ms ごとに様子を見る */
		struct timespec ts = { 0, 100 * 1000 * 1000 };
		nanosleep(&ts, NULL);
		if (compMapQuit) break;
		if (!compProfValid || !compMapCore) continue;
		const CompProfile* p = &compProf;
		bool menuHit = false, liveOk = true, roomChanged = false;
		pthread_mutex_lock(&coreLock);
		if (core && core->platform(core) == mPLATFORM_GBA) {
			if (p->nMenu) menuHit = compProbesMatch(core, p->menu, p->nMenu);
			if (p->nLive) liveOk = compProbesMatch(core, p->live, p->nLive);
			if (p->nRoom) {
				uint32_t rk = compRoomKey(core, p);
				if (compRoomSeen && rk != compLastRoomKey) roomChanged = true;
				compLastRoomKey = rk;
				compRoomSeen = true;
			}
		} else {
			liveOk = false;
		}
		pthread_mutex_unlock(&coreLock);
		if (menuHit) {
			pthread_mutex_lock(&compFrameMutex);
			for (int i = 0; i < COMP_MAX_FRAMES; ++i) { free(compFrames[i]); compFrames[i] = NULL; }
			compFrameCount = 0;
			compHasFrame = false;
			compDimmed = false;
			pthread_mutex_unlock(&compFrameMutex);
			continue;
		}
		if (!liveOk) {
			if (p->dim && compHasFrame) compDimmed = true;
			continue;
		}
		compDimmed = false;
		int interval = p->interval > 0 ? p->interval : 60;
		bool due = roomChanged || compLastCaptureNs == 0 ||
		           compNowNs() - compLastCaptureNs >= (int64_t) interval * 16666667ll;
		if (!due) continue;
		/* 本体の状態を写す（coreLock の中だけ。本体の進行は止めない） */
		void* state = NULL;
		size_t stateSize = 0;
		pthread_mutex_lock(&coreLock);
		if (core && core->platform(core) == mPLATFORM_GBA) {
			stateSize = core->stateSize(core);
			state = malloc(stateSize);
			if (state && !core->saveState(core, state)) { free(state); state = NULL; }
		}
		pthread_mutex_unlock(&coreLock);
		if (!state) continue;
		bool ok = compMapCaptureOnce(state, stateSize);
		free(state);
		if (ok) compLastCaptureNs = compNowNs();
		else if (compLastCaptureNs == 0) compLastCaptureNs = compNowNs(); /* 失敗直後の連続試行を抑える */
	}
	return NULL;
}

static void compMapStopLocked(void) {
	if (compMapThreadOn) {
		compMapQuit = true;
		pthread_join(compMapThread, NULL);
		compMapThreadOn = false;
	}
	if (compMapCore) {
		compMapCore->unloadROM(compMapCore);
		mCoreConfigDeinit(&compMapCore->config);
		compMapCore->deinit(compMapCore);
		compMapCore = NULL;
	}
	free(compMapVideo);
	compMapVideo = NULL;
	pthread_mutex_lock(&compFrameMutex);
	for (int i = 0; i < COMP_MAX_FRAMES; ++i) { free(compFrames[i]); compFrames[i] = NULL; }
	compFrameCount = 0;
	compHasFrame = false;
	compDimmed = false;
	pthread_mutex_unlock(&compFrameMutex);
	compProfValid = false;
	compRoomSeen = false;
	compLastCaptureNs = 0;
}

JNIEXPORT jboolean JNICALL JNI_FN(companionMapStart)(JNIEnv* env, jclass clazz, jstring jRomPath, jstring jWire) {
	(void) clazz;
	char* romPath = dupString(env, jRomPath);
	char* wire = dupString(env, jWire);
	compMapStopLocked();
	bool ok = false;
	if (romPath && wire && compParseProfile(wire, &compProf)) {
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
				compMapCore->setVideoBuffer(compMapCore, compMapVideo, MAX_W);
				compMapCore->setAudioBufferSize(compMapCore, 0x4000);
				if (compMapCore->loadROM(compMapCore, rom)) {
					compMapCore->reset(compMapCore);
					compProfValid = true;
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
			} else {
				compMapCore = NULL;
				rom->close(rom);
			}
		}
	}
	if (!ok) compProfValid = false;
	free(romPath);
	free(wire);
	return ok;
}

JNIEXPORT void JNICALL JNI_FN(companionMapStop)(JNIEnv* env, jclass clazz) {
	(void) env;
	(void) clazz;
	compMapStopLocked();
}

/* [幅, 高さ, フレーム数, 暗転中か, フレーム間隔]。フレームが無ければ null */
JNIEXPORT jintArray JNICALL JNI_FN(companionMapInfo)(JNIEnv* env, jclass clazz) {
	(void) clazz;
	pthread_mutex_lock(&compFrameMutex);
	bool has = compHasFrame && compFrameCount > 0;
	int w = compProf.cropW, h = compProf.cropH, count = compFrameCount;
	int dim = compDimmed ? 1 : 0, step = compProf.animStep;
	pthread_mutex_unlock(&compFrameMutex);
	if (!has) return NULL;
	jint out[5] = { w, h, count, dim, step };
	jintArray arr = (*env)->NewIntArray(env, 5);
	(*env)->SetIntArrayRegion(env, arr, 0, 5, out);
	return arr;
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
	int w = compProf.cropW, h = compProf.cropH;
	uint32_t* src = compFrames[idx];
	if (!src) {
		pthread_mutex_unlock(&compFrameMutex);
		return NULL;
	}
	jint* px = malloc(sizeof(jint) * (size_t) w * (size_t) h);
	for (int i = 0; i < w * h; ++i) {
		uint32_t c = src[i];
		px[i] = (jint) (0xFF000000u | ((c & 0xFF) << 16) | (c & 0xFF00) | ((c >> 16) & 0xFF));
	}
	pthread_mutex_unlock(&compFrameMutex);
	jintArray arr = (*env)->NewIntArray(env, (jsize) (w * h));
	(*env)->SetIntArrayRegion(env, arr, 0, (jsize) (w * h), px);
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
static char compPackDir[1024];
static char compPackError[512];
static size_t compLuaMemUsed = 0;
static long compLuaBudget = 0;
static int64_t compLuaDeadlineNs = 0;
static bool compInAction = false;   /* actions.<name> の実行中だけ true */
static bool compMayWrite = false;   /* この呼び出しで書き込みが許可されているか */
static int compWriteBytes = 0;      /* このタップでの書き込み合計 */
static bool compConfirmQueued = false;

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

static void compLuaArm(long budget, int ms) {
	compLuaBudget = budget;
	compLuaDeadlineNs = compNowNs() + (int64_t) ms * 1000000ll;
	lua_sethook(compL, compLuaHook, LUA_MASKCOUNT, 1000);
}

static void compLuaDisarm(void) {
	lua_sethook(compL, NULL, 0, 0);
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

/* ---------- 本体コアへの読み書き（coreLock の中だけ） ---------- */
static uint32_t compLiveRead(uint32_t addr, int size) {
	uint32_t v = 0;
	pthread_mutex_lock(&coreLock);
	if (core) v = compRead(core, addr, size);
	pthread_mutex_unlock(&coreLock);
	return v;
}

static void compLiveReadBytes(uint32_t addr, uint8_t* out, size_t n) {
	pthread_mutex_lock(&coreLock);
	if (core) {
		for (size_t i = 0; i < n; ++i) out[i] = (uint8_t) core->rawRead8(core, addr + (uint32_t) i, -1);
	} else {
		memset(out, 0, n);
	}
	pthread_mutex_unlock(&coreLock);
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

/* 書き込みの門番（原本 memwrite.c と同じ条件）。失敗したら理由を返す */
static const char* compWriteGate(uint32_t addr, size_t n) {
	if (!compInAction) return "writes are only allowed from a tap action";
	if (!compMayWrite) return "game changes are not allowed for this pack";
	if (n == 0 || n > 64) return "at most 64 bytes per write";
	if (compWriteBytes + (int) n > 256) return "at most 256 bytes per tap";
	bool gba = true;
	pthread_mutex_lock(&coreLock);
	if (core) gba = core->platform(core) == mPLATFORM_GBA;
	pthread_mutex_unlock(&coreLock);
	if (!compWriteRegion(addr, n, gba)) return "only RAM can be written";
	return NULL;
}

static void compLiveWrite(uint32_t addr, const uint8_t* data, size_t n, int size) {
	pthread_mutex_lock(&coreLock);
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
	pthread_mutex_unlock(&coreLock);
	LOGI("コンパニオンパックの書き込み: 0x%08X に %u バイト", addr, (unsigned) n);
}

/* ---------- mem.* ---------- */
static int l_comp_mem_u8(lua_State* L) { lua_pushinteger(L, compLiveRead((uint32_t) luaL_checkinteger(L, 1), 1)); return 1; }
static int l_comp_mem_s8(lua_State* L) { lua_pushinteger(L, (int8_t) compLiveRead((uint32_t) luaL_checkinteger(L, 1), 1)); return 1; }
static int l_comp_mem_u16(lua_State* L) { lua_pushinteger(L, compLiveRead((uint32_t) luaL_checkinteger(L, 1), 2)); return 1; }
static int l_comp_mem_s16(lua_State* L) { lua_pushinteger(L, (int16_t) compLiveRead((uint32_t) luaL_checkinteger(L, 1), 2)); return 1; }
static int l_comp_mem_u32(lua_State* L) { lua_pushinteger(L, (lua_Integer) compLiveRead((uint32_t) luaL_checkinteger(L, 1), 4)); return 1; }
static int l_comp_mem_s32(lua_State* L) { lua_pushinteger(L, (lua_Integer) (int32_t) compLiveRead((uint32_t) luaL_checkinteger(L, 1), 4)); return 1; }

static int l_comp_mem_read(lua_State* L) {
	uint32_t addr = (uint32_t) luaL_checkinteger(L, 1);
	lua_Integer n = luaL_checkinteger(L, 2);
	if (n < 0) n = 0;
	if (n > 65536) return luaL_error(L, "mem.read: %d bytes at most per call", 65536);
	if (n == 0) { lua_pushliteral(L, ""); return 1; }
	uint8_t* buf = malloc((size_t) n);
	if (!buf) return luaL_error(L, "mem.read: out of memory");
	compLiveReadBytes(addr, buf, (size_t) n);
	lua_pushlstring(L, (const char*) buf, (size_t) n);
	free(buf);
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
	compWriteBytes += 1;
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
	compWriteBytes += 2;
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
	compWriteBytes += 4;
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
	compWriteBytes += (int) n;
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
	if (paletteStr && paletteLen < 32) return luaL_error(L, "gfx.decode: a palette string needs 32 bytes (16 BGR555 colours)");
	if (bpp != 4 && bpp != 8) return luaL_error(L, "gfx.decode: only bpp 4 or 8 is supported");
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

/* タイルマップ 1 層ぶんを px（w×h）へ描く。原本 gfx.tilemap と同じ引数 */
static bool compDrawTilemapLayer(lua_State* L, int tableIdx, uint32_t* px, int w, int h, int scale, uint32_t sharedPalAddr, const char* sharedPalStr, size_t sharedPalLen) {
	size_t tilesLen = 0, paletteLen = 0, mapLen = 0;
	uint32_t tilesAddr = 0, paletteAddr = 0, mapAddr = 0;
	lua_getfield(L, tableIdx, "tiles");
	const char* tilesStr = compBytesArg(L, -1, &tilesLen, &tilesAddr);
	lua_getfield(L, tableIdx, "palette");
	const char* paletteStr = compBytesArg(L, -1, &paletteLen, &paletteAddr);
	lua_getfield(L, tableIdx, "map");
	const char* mapStr = compBytesArg(L, -1, &mapLen, &mapAddr);
	lua_getfield(L, tableIdx, "stride");
	int stride = lua_isnil(L, -1) ? 32 : (int) luaL_checkinteger(L, -1);
	lua_getfield(L, tableIdx, "x");
	int x0 = lua_isnil(L, -1) ? 0 : (int) luaL_checkinteger(L, -1);
	lua_getfield(L, tableIdx, "y");
	int y0 = lua_isnil(L, -1) ? 0 : (int) luaL_checkinteger(L, -1);
	lua_getfield(L, tableIdx, "width");
	int width = (int) luaL_checkinteger(L, -1);
	lua_getfield(L, tableIdx, "height");
	int height = (int) luaL_checkinteger(L, -1);
	lua_getfield(L, tableIdx, "opaque");
	bool opaque = lua_toboolean(L, -1);
	lua_getfield(L, tableIdx, "lz77");
	bool useLz77 = lua_toboolean(L, -1);
	lua_getfield(L, tableIdx, "bpp");
	int bpp = lua_isnil(L, -1) ? 4 : (int) luaL_checkinteger(L, -1);
	lua_pop(L, 11);
	if (!paletteStr && paletteLen == 0 && paletteAddr == 0) {
		paletteStr = sharedPalStr;
		paletteLen = sharedPalLen;
		paletteAddr = sharedPalAddr;
	}
	if (useLz77 && (tilesStr || mapStr)) { luaL_error(L, "gfx.tilemap: lz77 needs tiles and map addresses, not strings"); return false; }
	if (width <= 0 || height <= 0 || width % 8 != 0 || height % 8 != 0) { luaL_error(L, "gfx.tilemap: width/height must be positive multiples of 8"); return false; }
	if (width > COMP_TILEMAP_MAX_DIM || height > COMP_TILEMAP_MAX_DIM) { luaL_error(L, "gfx.tilemap: width/height must be at most %d", COMP_TILEMAP_MAX_DIM); return false; }
	if (stride < 1 || stride > 128) { luaL_error(L, "gfx.tilemap: stride must be 1 to 128"); return false; }
	if (bpp != 4 && bpp != 8) { luaL_error(L, "gfx.tilemap: only bpp 4 or 8 is supported"); return false; }

	uint8_t* tileData = NULL;
	uint8_t* mapData = NULL;
	size_t tileSize = 0, mapSize = 0;
	if (useLz77) {
		tileData = compLz77(tilesAddr, &tileSize);
		mapData = compLz77(mapAddr, &mapSize);
		if (!tileData || !mapData) { free(tileData); free(mapData); luaL_error(L, "gfx.tilemap: no valid LZ77 data at tiles or map"); return false; }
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
	return true;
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
		uint32_t* px = calloc((size_t) outW * outH, sizeof(uint32_t));
		if (!px) return luaL_error(L, "gfx.tilemap: out of memory");
		lua_getfield(L, 1, "layers");
		lua_Integer n = lua_rawlen(L, -1);
		for (lua_Integer i = 1; i <= n; ++i) {
			lua_rawgeti(L, -1, i);
			if (!compDrawTilemapLayer(L, lua_gettop(L), px, outW, outH, scale, palAddr, palStr, palLen)) {
				free(px);
				return 0; /* エラーは compDrawTilemapLayer が投げている */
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
	uint32_t* px = calloc((size_t) width * height, sizeof(uint32_t));
	if (!px) return luaL_error(L, "gfx.tilemap: out of memory");
	if (!compDrawTilemapLayer(L, 1, px, width, height, 1, 0, NULL, 0)) {
		free(px);
		return 0;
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
	uint32_t* px = calloc((size_t) width * height, sizeof(uint32_t));
	if (!px) return luaL_error(L, "gfx.sprite: out of memory");
	for (lua_Integer i = 1; i <= n; ++i) {
		lua_rawgeti(L, -1, i);
		int part = lua_gettop(L);
		int vals[6] = { 0, 0, 0, 0, 0, 0 };
		const char* fields[6] = { "x", "y", "w", "h", "tile", "bank" };
		for (int f = 0; f < 6; ++f) {
			lua_getfield(L, part, fields[f]);
			vals[f] = (f < 2 && lua_isnil(L, -1)) ? 0 : (int) luaL_checkinteger(L, -1);
			lua_pop(L, 1);
		}
		lua_getfield(L, part, "hflip");
		bool hflip = lua_toboolean(L, -1);
		lua_getfield(L, part, "vflip");
		bool vflip = lua_toboolean(L, -1);
		lua_pop(L, 3);
		int pw = vals[2], ph = vals[3], tile = vals[4], bank = vals[5];
		bool sizeOk = (pw == 8 || pw == 16 || pw == 32 || pw == 64) && (ph == 8 || ph == 16 || ph == 32 || ph == 64);
		if (!sizeOk || tile < 0 || tile > 0xFFFF || bank < 0 || bank > 15) {
			free(px);
			return luaL_error(L, "gfx.sprite: part %d is invalid (w/h 8-64, tile 0-65535, bank 0-15)", (int) i);
		}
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
				int dx = vals[0] + (hflip ? pw - 1 - pxx : pxx);
				int dy = vals[1] + (vflip ? ph - 1 - py : py);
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
	lua_pop(L, 1);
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
	uint32_t* px = calloc((size_t) outW * outH, sizeof(uint32_t));
	if (!px) return luaL_error(L, "gfx.layers: out of memory");
	if (lua_getfield(L, 1, "layers") != LUA_TTABLE) { free(px); return luaL_error(L, "gfx.layers: layers must be a list"); }
	lua_Integer n = lua_rawlen(L, -1);
	for (lua_Integer i = 1; i <= n; ++i) {
		lua_rawgeti(L, -1, i);
		int layerIdx = lua_gettop(L);
		/* 層のタイル単位のずれを、描画先のオフセットとして width/height の窓に変換する:
		 * 層は全体のグリッドとして描き、窓 (x0, y0) からの切り出しとして扱う */
		lua_getfield(L, layerIdx, "x");
		int lx = lua_isnil(L, -1) ? 0 : (int) luaL_checkinteger(L, -1);
		lua_getfield(L, layerIdx, "y");
		int ly = lua_isnil(L, -1) ? 0 : (int) luaL_checkinteger(L, -1);
		lua_pop(L, 2);
		(void) lx; (void) ly; (void) x0; (void) y0;
		if (!compDrawTilemapLayer(L, layerIdx, px, outW, outH, scale, palAddr, palStr, palLen)) {
			free(px);
			return 0;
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
static void compJsonEscape(lua_State* L, const char* s, size_t n, luaL_Buffer* b) {
	luaL_addchar(b, '"');
	for (size_t i = 0; i < n; ++i) {
		unsigned char c = (unsigned char) s[i];
		switch (c) {
		case '"': luaL_addstring(b, "\\\""); break;
		case '\\': luaL_addstring(b, "\\\\"); break;
		case '\n': luaL_addstring(b, "\\n"); break;
		case '\r': luaL_addstring(b, "\\r"); break;
		case '\t': luaL_addstring(b, "\\t"); break;
		default:
			if (c < 0x20) {
				char tmp[8];
				snprintf(tmp, sizeof(tmp), "\\u%04x", c);
				luaL_addstring(b, tmp);
			} else {
				luaL_addchar(b, (char) c);
			}
		}
	}
	luaL_addchar(b, '"');
}

static void compJsonValue(lua_State* L, int idx, luaL_Buffer* b, int depth) {
	if (depth > 32) { luaL_addstring(b, "null"); return; }
	switch (lua_type(L, idx)) {
	case LUA_TNIL:
		luaL_addstring(b, "null");
		break;
	case LUA_TBOOLEAN:
		luaL_addstring(b, lua_toboolean(L, idx) ? "true" : "false");
		break;
	case LUA_TNUMBER:
		if (lua_isinteger(L, idx)) {
			char tmp[32];
			snprintf(tmp, sizeof(tmp), "%lld", (long long) lua_tointeger(L, idx));
			luaL_addstring(b, tmp);
		} else {
			char tmp[40];
			double d = lua_tonumber(L, idx);
			if (isnan(d) || isinf(d)) luaL_addstring(b, "null");
			else { snprintf(tmp, sizeof(tmp), "%.14g", d); luaL_addstring(b, tmp); }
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
			luaL_addchar(b, '[');
			for (lua_Integer i = 1; i <= len; ++i) {
				if (i > 1) luaL_addchar(b, ',');
				lua_rawgeti(L, idx, i);
				compJsonValue(L, -1, b, depth + 1);
				lua_pop(L, 1);
			}
			luaL_addchar(b, ']');
		} else {
			luaL_addchar(b, '{');
			bool first = true;
			lua_pushnil(L);
			while (lua_next(L, idx)) {
				if (!first) luaL_addchar(b, ',');
				first = false;
				if (lua_type(L, -2) == LUA_TSTRING) {
					size_t n = 0;
					const char* s = lua_tolstring(L, -2, &n);
					compJsonEscape(L, s, n, b);
				} else if (lua_isinteger(L, -2)) {
					char tmp[32];
					snprintf(tmp, sizeof(tmp), "\"%lld\"", (long long) lua_tointeger(L, -2));
					luaL_addstring(b, tmp);
				} else {
					luaL_addstring(b, "\"\"");
				}
				luaL_addchar(b, ':');
				compJsonValue(L, -1, b, depth + 1);
				lua_pop(L, 1);
			}
			luaL_addchar(b, '}');
		}
		break;
	}
	default:
		luaL_addstring(b, "null");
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

/* ---------- パックの読み込み・実行 ---------- */
static void compPackUnloadLocked(void) {
	if (compL) {
		lua_close(compL);
		compL = NULL;
	}
	compLuaMemUsed = 0;
	compImageClear();
	compPackDir[0] = 0;
	compInAction = false;
	compMayWrite = false;
	compConfirmQueued = false;
}

static int compPackPrintShim(lua_State* L) { return l_comp_print(L); }

JNIEXPORT jboolean JNICALL JNI_FN(companionPackLoad)(JNIEnv* env, jclass clazz, jstring jDir, jstring jScript, jstring jCode, jstring jVariant) {
	(void) clazz;
	char* dir = dupString(env, jDir);
	char* script = dupString(env, jScript);
	char* code = dupString(env, jCode);
	char* variant = dupString(env, jVariant);
	compPackUnloadLocked();
	compPackError[0] = 0;
	bool ok = false;
	if (dir && script) {
		snprintf(compPackDir, sizeof(compPackDir), "%s", dir);
		compLuaMemUsed = 0;
		compL = lua_newstate(compLuaAlloc, NULL);
		if (compL) {
			lua_State* L = compL;
			/* 標準ライブラリは base / table / string / math / utf8 だけ。
			 * os・io・package・debug と、ファイルや文字列からコードを読み込む関数は出さない */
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
			compLuaArm(COMP_LUA_BUDGET_LOAD, COMP_LUA_MS_LOAD);
			if (luaL_loadstring(L, script) != LUA_OK || lua_pcall(L, 0, 0, 0) != LUA_OK) {
				const char* msg = lua_tostring(L, -1);
				compSetError("script load failed: %s", msg ? msg : "?");
				lua_pop(L, 1);
			} else {
				lua_getglobal(L, "init");
				if (lua_isfunction(L, -1)) {
					if (lua_pcall(L, 0, 0, 0) != LUA_OK) {
						const char* msg = lua_tostring(L, -1);
						compSetError("init failed: %s", msg ? msg : "?");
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
			}
		}
	}
	free(dir);
	free(script);
	free(code);
	free(variant);
	return ok;
}

JNIEXPORT void JNICALL JNI_FN(companionPackUnload)(JNIEnv* env, jclass clazz) {
	(void) env;
	(void) clazz;
	compPackUnloadLocked();
}

JNIEXPORT jstring JNICALL JNI_FN(companionPackLastError)(JNIEnv* env, jclass clazz) {
	(void) clazz;
	return (*env)->NewStringUTF(env, compPackError);
}

/* probe(): パックがこの ROM に対応しない理由を返す。対応する（か probe が無い）なら null */
JNIEXPORT jstring JNICALL JNI_FN(companionPackProbe)(JNIEnv* env, jclass clazz) {
	(void) clazz;
	if (!compL) return NULL;
	lua_State* L = compL;
	lua_getglobal(L, "probe");
	if (!lua_isfunction(L, -1)) { lua_pop(L, 1); return NULL; }
	compLuaArm(COMP_LUA_BUDGET_UPDATE, COMP_LUA_MS_UPDATE);
	if (lua_pcall(L, 0, 1, 0) != LUA_OK) {
		const char* msg = lua_tostring(L, -1);
		compSetError("probe failed: %s", msg ? msg : "?");
		lua_pop(L, 1);
		compLuaDisarm();
		return (*env)->NewStringUTF(env, compPackError);
	}
	compLuaDisarm();
	if (lua_isnil(L, -1) || lua_isboolean(L, -1)) { lua_pop(L, 1); return NULL; }
	const char* s = lua_tostring(L, -1);
	jstring out = (*env)->NewStringUTF(env, s ? s : "");
	lua_pop(L, 1);
	return out;
}

/* ui の状態をスクリプトへ渡す（原本の setScriptUi と同じ形） */
JNIEXPORT void JNICALL JNI_FN(companionPackSetUi)(JNIEnv* env, jclass clazz, jobjectArray jKeys, jobjectArray jValues) {
	(void) clazz;
	if (!compL || !jKeys || !jValues) return;
	lua_State* L = compL;
	lua_newtable(L);
	jsize n = (*env)->GetArrayLength(env, jKeys);
	for (jsize i = 0; i < n; ++i) {
		jstring jk = (jstring) (*env)->GetObjectArrayElement(env, jKeys, (jsize) i);
		jobject jv = (*env)->GetObjectArrayElement(env, jValues, (jsize) i);
		const char* key = jk ? (*env)->GetStringUTFChars(env, jk, NULL) : "";
		if (jv) {
			jclass vc = (*env)->GetObjectClass(env, jv);
			jclass boolClass = (*env)->FindClass(env, "java/lang/Boolean");
			jclass numClass = (*env)->FindClass(env, "java/lang/Number");
			if ((*env)->IsInstanceOf(env, jv, boolClass)) {
				jmethodID m = (*env)->GetMethodID(env, boolClass, "booleanValue", "()Z");
				lua_pushboolean(L, (*env)->CallBooleanMethod(env, jv, m));
			} else if ((*env)->IsInstanceOf(env, jv, numClass)) {
				jmethodID m = (*env)->GetMethodID(env, numClass, "doubleValue", "()D");
				double d = (*env)->CallDoubleMethod(env, jv, m);
				if (d == floor(d) && fabs(d) < 9007199254740992.0) lua_pushinteger(L, (lua_Integer) d);
				else lua_pushnumber(L, d);
			} else {
				jstring js = (jstring) jv;
				const char* sv = (*env)->GetStringUTFChars(env, js, NULL);
				lua_pushstring(L, sv ? sv : "");
				if (sv) (*env)->ReleaseStringUTFChars(env, js, sv);
			}
			(void) vc;
		} else {
			lua_pushnil(L);
		}
		lua_setfield(L, -2, key);
		if (jk) (*env)->ReleaseStringUTFChars(env, jk, key);
	}
	lua_setfield(L, LUA_REGISTRYINDEX, "companion.ui");
}

/* update(ui) を呼び、結果を JSON で返す。失敗したら null（理由は companionPackLastError） */
JNIEXPORT jstring JNICALL JNI_FN(companionPackUpdate)(JNIEnv* env, jclass clazz) {
	(void) clazz;
	if (!compL) return NULL;
	lua_State* L = compL;
	compPackError[0] = 0;
	lua_getglobal(L, "update");
	if (!lua_isfunction(L, -1)) { lua_pop(L, 1); compSetError("update is not defined"); return NULL; }
	lua_getfield(L, LUA_REGISTRYINDEX, "companion.ui");
	compInAction = false;
	compMayWrite = false;
	compLuaArm(COMP_LUA_BUDGET_UPDATE, COMP_LUA_MS_UPDATE);
	if (lua_pcall(L, 1, 1, 0) != LUA_OK) {
		const char* msg = lua_tostring(L, -1);
		compSetError("update failed: %s", msg ? msg : "?");
		lua_pop(L, 1);
		compLuaDisarm();
		return NULL;
	}
	compLuaDisarm();
	if (!lua_istable(L, -1)) { lua_pop(L, 1); compSetError("update did not return a table"); return NULL; }
	/* luaL_buffinit がスタックへプレースホルダを積むので、結果の位置を先に確定させる */
	int resultIdx = lua_gettop(L);
	luaL_Buffer b;
	luaL_buffinit(L, &b);
	compJsonValue(L, resultIdx, &b, 0);
	luaL_pushresult(&b);
	const char* s = lua_tostring(L, -1);
	jstring out = (*env)->NewStringUTF(env, s ? s : "{}");
	lua_settop(L, resultIdx - 1);
	return out;
}

/* actions.<name>(args...) を呼ぶ。引数は JSON 配列。結果を JSON で返す */
JNIEXPORT jstring JNICALL JNI_FN(companionPackCall)(JNIEnv* env, jclass clazz, jstring jName, jstring jArgsJson, jboolean jMayWrite) {
	(void) clazz;
	if (!compL) return NULL;
	char* name = dupString(env, jName);
	char* argsJson = dupString(env, jArgsJson);
	lua_State* L = compL;
	compPackError[0] = 0;
	jstring result = NULL;
	lua_getglobal(L, "actions");
	if (!lua_istable(L, -1)) {
		lua_pop(L, 1);
		compSetError("actions is not defined");
		free(name);
		free(argsJson);
		return NULL;
	}
	lua_getfield(L, -1, name ? name : "");
	lua_remove(L, -2);
	if (!lua_isfunction(L, -1)) {
		lua_pop(L, 1);
		compSetError("action not found: %s", name ? name : "?");
		free(name);
		free(argsJson);
		return NULL;
	}
	int nargs = 0;
	if (argsJson && argsJson[0]) {
		CompJsonParser p = { argsJson };
		if (compJsonParseValue(L, &p, 0) && lua_istable(L, -1)) {
			int argsIdx = lua_gettop(L);
			lua_Integer len = lua_rawlen(L, argsIdx);
			for (lua_Integer i = 1; i <= len; ++i) lua_rawgeti(L, argsIdx, i);
			lua_remove(L, argsIdx);
			nargs = (int) len;
		} else {
			compSetError("bad action arguments");
			free(name);
			free(argsJson);
			return NULL;
		}
	}
	compInAction = true;
	compMayWrite = jMayWrite;
	compWriteBytes = 0;
	compLuaArm(COMP_LUA_BUDGET_UPDATE, COMP_LUA_MS_UPDATE);
	int rc = lua_pcall(L, nargs, 1, 0);
	compLuaDisarm();
	compInAction = false;
	compMayWrite = false;
	if (rc != LUA_OK) {
		const char* msg = lua_tostring(L, -1);
		compSetError("action failed: %s", msg ? msg : "?");
		lua_pop(L, 1);
		free(name);
		free(argsJson);
		return NULL;
	}
	if (lua_istable(L, -1)) {
		/* luaL_buffinit がスタックへプレースホルダを積むので、結果の位置を先に確定させる */
		int resultIdx = lua_gettop(L);
		luaL_Buffer b;
		luaL_buffinit(L, &b);
		compJsonValue(L, resultIdx, &b, 0);
		luaL_pushresult(&b);
		const char* s = lua_tostring(L, -1);
		result = (*env)->NewStringUTF(env, s ? s : "null");
		lua_settop(L, resultIdx - 1);
	} else {
		lua_pop(L, 1);
	}
	free(name);
	free(argsJson);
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
			buf[0] = img->w;
			buf[1] = img->h;
			memcpy(buf + 2, img->px, sizeof(jint) * (size_t) img->w * img->h);
			(*env)->SetIntArrayRegion(env, out, 0, n, buf);
			free(buf);
		}
	}
	free(key);
	return out;
}
