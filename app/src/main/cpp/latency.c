/*
 * 遅延を減らす（第19弾）
 *
 *   ・重い場面を覚える：場面（画面の設定・ROM のバンク）ごとに 1 フレームの計算時間を覚えておき、
 *     重かった場面に入ったら、遅れる前に CPU を上げてもらう（ゲームごとにファイルに残す）
 *   ・半フレーム入力（120Hz 以上の画面）：フレームの途中で画面の切り替わりまで待ち、
 *     ボタンを読み直してから後半を計算する（画面を描いている途中でボタンを読むゲームで反応が早くなる）
 *
 * mgba_jni.c から #include される（perf.c のあと）。
 */
#ifndef LATENCY_C_INCLUDED
#define LATENCY_C_INCLUDED

/* ---------- 重い場面を覚える ---------- */
#define HS_SLOTS 256
#define HS_HEAVY_MAX 64
struct HsSlot { uint32_t key; int64_t ema; unsigned count; };
static struct HsSlot hsSlots[HS_SLOTS];
static uint32_t hsHeavy[HS_HEAVY_MAX];
static int hsHeavyCount = 0;
static bool hsHeavyDirty = false;
static bool hsEnabled = true;
static char hsPath[600];
static int64_t hsGlobal = 0;        /* 全体の 1 フレームの計算時間（ゆっくり追う） */
static uint32_t hsLastKey = 0;
static int hsBoostLeft = 0;
static atomic_int hsBoosts = 0;
#ifdef __ANDROID__
static int (*hintIncrease)(APerformanceHintSession*, bool, bool, const char*) = NULL;
static bool hintIncreaseLooked = false;
#endif

static uint32_t hsSceneKey(void) {
	uint32_t h = 2166136261u;
#define HS_MIX(v) do { h ^= (uint32_t) (v); h *= 16777619u; } while (0)
	if (core->platform(core) == mPLATFORM_GBA) {
		struct GBA* gba = core->board;
		/* 画面の方式・4 枚の背景の設定（場面が変わると、たいてい変わる） */
		for (int i = 0; i < 8; ++i) HS_MIX(gba->memory.io[i]);
	} else {
		struct GB* gb = core->board;
		HS_MIX(gb->memory.io[GB_REG_LCDC]);
		HS_MIX(gb->memory.currentBank);
		HS_MIX(gb->memory.wramCurrentBank);
	}
#undef HS_MIX
	return h ? h : 1;
}

static bool hsIsHeavy(uint32_t key) {
	for (int i = 0; i < hsHeavyCount; ++i) if (hsHeavy[i] == key) return true;
	return false;
}

static void hsBoost(void) {
#ifdef __ANDROID__
	if (!hintIncreaseLooked) {
		hintIncreaseLooked = true;
		void* lib = dlopen("libandroid.so", RTLD_NOW);
		if (lib) hintIncrease = (int (*)(APerformanceHintSession*, bool, bool, const char*)) dlsym(lib, "APerformanceHint_notifyWorkloadIncrease");
	}
	if (hintSession && hintIncrease) {
		hintIncrease(hintSession, true, false, "mgba-heavy-scene");
		hsBoostLeft = 0;
		atomic_fetch_add(&hsBoosts, 1);
		return;
	}
#endif
	hsBoostLeft = 30; /* 使えない端末では、しばらく重めに報告して CPU を上げてもらう */
	atomic_fetch_add(&hsBoosts, 1);
}

/* 1 フレームごと（計算にかかった時間）。CPU の性能のヒントに渡す時間を返す */
static int64_t hsFrame(int64_t workNs) {
	if (!hsEnabled || !core || rbActive || netActive || linkActive) {
		afxFrameTick(false);
		return workNs;
	}
	hsGlobal = hsGlobal ? (hsGlobal * 63 + workNs) / 64 : workNs;
	uint32_t key = hsSceneKey();
	struct HsSlot* s = &hsSlots[key % HS_SLOTS];
	if (s->key != key) {
		s->key = key;
		s->ema = workNs;
		s->count = 0;
	}
	s->ema = (s->ema * 15 + workNs) / 16;
	++s->count;
	/* 全体よりはっきり重い場面は覚える */
	if (s->count > 30 && s->ema > hsGlobal * 13 / 10 && s->ema > 1500000 && !hsIsHeavy(key)) {
		if (hsHeavyCount < HS_HEAVY_MAX) {
			hsHeavy[hsHeavyCount++] = key;
		} else {
			memmove(hsHeavy, hsHeavy + 1, (HS_HEAVY_MAX - 1) * sizeof(uint32_t));
			hsHeavy[HS_HEAVY_MAX - 1] = key;
		}
		hsHeavyDirty = true;
	}
	/* 重かった場面に入った：遅れる前に CPU を上げてもらう（音の補間も軽くする） */
	bool enterHeavy = key != hsLastKey && hsIsHeavy(key);
	if (enterHeavy) hsBoost();
	afxFrameTick(enterHeavy);
	hsLastKey = key;
	if (hsBoostLeft > 0) {
		--hsBoostLeft;
		return workNs * 3 / 2;
	}
	return workNs;
}

static void hsLoad(const char* savePath) {
	memset(hsSlots, 0, sizeof(hsSlots));
	hsHeavyCount = 0;
	hsHeavyDirty = false;
	hsGlobal = 0;
	hsLastKey = 0;
	hsBoostLeft = 0;
	atomic_store(&hsBoosts, 0);
	hsPath[0] = 0;
	if (!savePath || !savePath[0]) return;
	snprintf(hsPath, sizeof(hsPath), "%s.heavy", savePath);
	FILE* f = fopen(hsPath, "r");
	if (!f) return;
	unsigned v;
	while (hsHeavyCount < HS_HEAVY_MAX && fscanf(f, "%x", &v) == 1) hsHeavy[hsHeavyCount++] = v;
	fclose(f);
}

static void hsSave(void) {
	if (!hsHeavyDirty || !hsPath[0]) return;
	char tmp[620];
	snprintf(tmp, sizeof(tmp), "%s.tmp", hsPath);
	FILE* f = fopen(tmp, "w");
	if (!f) return;
	for (int i = 0; i < hsHeavyCount; ++i) fprintf(f, "%08x\n", hsHeavy[i]);
	fclose(f);
	rename(tmp, hsPath);
	hsHeavyDirty = false;
}

/* ---------- 半フレーム入力 ---------- */
static bool halfFrameInput = false; /* 設定 */
static atomic_int halfFrameWaits = 0;

static int hfLine(void) {
	if (core->platform(core) == mPLATFORM_GBA) return ((struct GBA*) core->board)->video.vcount;
	return ((struct GB*) core->board)->video.ly;
}

/* ---------- ゲームがボタンを読む行を覚える（第26弾） ----------
 *   フレームの中のどの行でボタンを読むかを数え、いちばん多い行を「読む行」とする。
 *   半フレーム入力は、その少し前で区切って読み直す（ゲームごとにファイルに残して次から使う）。 */
static unsigned ilHist[320];
static unsigned ilFrames = 0;
static atomic_int inputReadLine = -1;  /* フレームの始まり（V ブランク）から数えた行。-1 = まだ */
static int ilLearnedInit = -1;         /* 前に覚えた値（設定から） */

static int ilTotalLines(void) { return core->platform(core) == mPLATFORM_GBA ? 228 : 154; }
static int ilFirstLine(void) { return core->platform(core) == mPLATFORM_GBA ? 160 : 144; }

static void ilRecord(void) {
	if (!core) return;
	int total = ilTotalLines();
	int line = hfLine();
	int pos = (line - ilFirstLine() + total) % total; /* フレームの始まりから何行目か */
	if (pos >= 0 && pos < 320) ++ilHist[pos];
	if (++ilFrames >= 300) {
		int best = -1;
		unsigned bestN = 0, sum = 0;
		for (int i = 0; i < total && i < 320; ++i) {
			sum += ilHist[i];
			if (ilHist[i] > bestN) { bestN = ilHist[i]; best = i; }
		}
		if (best >= 0 && bestN * 2 >= sum) atomic_store(&inputReadLine, best); /* 半分以上が同じ行なら決める */
		memset(ilHist, 0, sizeof(ilHist));
		ilFrames = 0;
	}
}

/* 1 フレームを、途中で切り替わりを待ってボタンを読み直しながら動かす。使わないときは false */
static bool halfFrameRun(void) {
	if (!halfFrameInput || !core || rbActive || linkActive || netActive) return false;
	int learned = atomic_load(&inputReadLine);
	if (learned < 0) learned = ilLearnedInit;
	if (learned >= 0 && learned < 12) return false; /* フレームのすぐ初めに読むゲーム：区切っても早くならない */
	int64_t p = atomic_load(&vsyncPeriod);
	if (p <= 0 || p > 10000000) return false; /* 100Hz 未満の画面では使わない */
	int64_t gamePeriod = (int64_t) ((double) core->frameCycles(core) * 1e9 / (double) core->frequency(core));
	/* フレームは見えない部分（V ブランク）から始まる。見えている所の半分あたりで区切る */
	int mid = core->platform(core) == mPLATFORM_GBA ? 80 : 72;
	if (learned >= 12) {
		/* 覚えた「読む行」の少し前で区切る（行は、フレームの始まりからの数を画面の行に直す） */
		mid = (learned - 6 + ilFirstLine()) % ilTotalLines();
	}
	uint32_t fc = core->frameCounter(core);
	bool sawTop = false;
	int guard = 0;
	while (core->frameCounter(core) == fc && guard++ < 200000) {
		int line = hfLine();
		if (line < mid) sawTop = true;
		if (sawTop && line >= mid) break;
		core->runLoop(core);
	}
	if (core->frameCounter(core) != fc) return true;
	int64_t now = nowNs();
	int64_t next = vsyncNextAfter(now);
	if (next && next - now < gamePeriod / 2) {
		sleepUntil(next);
		atomic_fetch_add(&halfFrameWaits, 1);
	}
	core->setKeys(core, gbxKeys(atomic_load(&keys) | turboNow));
	guard = 0;
	while (core->frameCounter(core) == fc && guard++ < 400000) core->runLoop(core);
	return true;
}

/* ---------- 設定 ---------- */
static bool latParse(const char* k, const char* v) {
	if (!strcmp(k, "heavyScenes")) hsEnabled = atoi(v) != 0;
	else if (!strcmp(k, "halfFrameInput")) halfFrameInput = atoi(v) != 0;
	else if (!strcmp(k, "inputReadLine")) ilLearnedInit = atoi(v);
	else if (!strcmp(k, "aheadParallel")) aheadParallel = atoi(v) != 0;
	else if (!strcmp(k, "aheadSkipDraw")) aheadSkipDraw = atoi(v) != 0;
	else return false;
	return true;
}

static void latReset(void) {
	hsEnabled = true;
	halfFrameInput = false;
	aheadParallel = true;
	aheadSkipDraw = true;
	atomic_store(&halfFrameWaits, 0);
	ilLearnedInit = -1;
	atomic_store(&inputReadLine, -1);
	memset(ilHist, 0, sizeof(ilHist));
	ilFrames = 0;
}

#endif
