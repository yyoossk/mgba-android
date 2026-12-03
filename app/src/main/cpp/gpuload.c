/*
 * mGBA for Android - GPU の重さを先に知って、高画質の拡大を軽くする（第28弾）
 *   1) Android 16 以上：GPU の余裕（ASystemHealth_getGpuHeadroom）を 1 秒ごとに見る。余裕がなければ高画質の拡大を外す
 *   2) GPU の時間を測る（GL_EXT_disjoint_timer_query）：高画質の拡大 1 回にかかった時間が、
 *      画面の切り替わり間隔の半分を超えることが続いたら、音が途切れる前に外す
 *   どちらも「重い場面では画面効果を軽くする」設定（fxAutoLight）が入っているときだけ。
 *   mgba_jni.c から #include される（GL の部分）。
 */
#ifndef GPULOAD_C_INCLUDED
#define GPULOAD_C_INCLUDED

#define GQ_TIME_ELAPSED 0x88BF
#define GQ_GPU_DISJOINT 0x8FBB
#define GQ_RESULT 0x8866
#define GQ_RESULT_AVAILABLE 0x8867
#define GQ_RING 4

static atomic_int gpuHeadroomPct = -1;   /* 最後に測った GPU の余裕（0〜100。-1 = 測れない） */
static atomic_int gpuFxTimeUs = 0;       /* 高画質の拡大 1 回の GPU 時間（µs、ならした値） */
static atomic_int gpuLightCount = 0;     /* 先に軽くした回数 */

static void gpuGoLight(const char* why) {
	int f = atomic_load(&screenEffect);
	if (!atomic_load(&fxAutoLight) || f < 7 || f > 9 || atomic_load(&fastForward)) return;
	if (atomic_load(&fxLightLeft) <= 0) {
		LOGI("%s：しばらく高画質の拡大を外します（音が途切れる前に）", why);
		atomic_fetch_add(&gpuLightCount, 1);
	}
	atomic_store(&fxLightLeft, 1800);
}

/* ---- 1) Android 16 の GPU の余裕 ---- */
static int (*ghGet)(const void* params, float* out) = NULL;
static int64_t (*ghMinInterval)(void) = NULL;
static bool ghLoaded = false;
static int64_t ghLast = 0;
static int ghLowRun = 0;

static void gpuHeadroomPoll(void) {
	if (!ghLoaded) {
		ghLoaded = true;
		void* lib = dlopen("libandroid.so", RTLD_NOW);
		if (lib) {
			ghGet = (int (*)(const void*, float*)) dlsym(lib, "ASystemHealth_getGpuHeadroom");
			ghMinInterval = (int64_t (*)(void)) dlsym(lib, "ASystemHealth_getGpuHeadroomMinIntervalMillis");
		}
	}
	if (!ghGet) return;
	int f = atomic_load(&screenEffect);
	if (f < 7 || f > 9) return; /* 軽い画面効果のときは測らなくてよい */
	int64_t now = nowNs();
	int64_t minMs = ghMinInterval ? ghMinInterval() : 1000;
	if (minMs < 1000) minMs = 1000;
	if (now - ghLast < minMs * 1000000LL) return;
	ghLast = now;
	float h = -1.f;
	if (ghGet(NULL, &h) != 0 || h != h || h < 0.f) return;
	atomic_store(&gpuHeadroomPct, (int) h);
	/* 余裕が 10% を切ることが 2 回続いたら軽くする */
	if (h < 10.f) {
		if (++ghLowRun >= 2) gpuGoLight("GPU の余裕がほとんどない");
	} else {
		ghLowRun = 0;
	}
}

/* ---- 2) GPU の時間を測る ---- */
static bool gqTried = false, gqOk = false;
static GLuint gqIds[GQ_RING];
static bool gqUsed[GQ_RING];
static bool gqFx[GQ_RING];      /* 高画質の拡大を測ったもの（ほかは 1 フレーム全体の絵を描いた時間） */
static int gqCur = 0;
static int gqHighRun = 0;
static void (*gqGetU64)(GLuint, GLenum, uint64_t*) = NULL;
static void (*gqGen)(GLsizei, GLuint*) = NULL;
static void (*gqBeginQ)(GLenum, GLuint) = NULL;
static void (*gqEndQ)(GLenum) = NULL;
static void (*gqGetU)(GLuint, GLenum, GLuint*) = NULL;

static void gqInit(void) {
	if (gqTried) return;
	gqTried = true;
	const char* ext = (const char*) glGetString(GL_EXTENSIONS);
	if (!ext || !strstr(ext, "GL_EXT_disjoint_timer_query")) return;
	gqGetU64 = (void (*)(GLuint, GLenum, uint64_t*)) eglGetProcAddress("glGetQueryObjectui64vEXT");
	gqGen = (void (*)(GLsizei, GLuint*)) eglGetProcAddress("glGenQueriesEXT");
	gqBeginQ = (void (*)(GLenum, GLuint)) eglGetProcAddress("glBeginQueryEXT");
	gqEndQ = (void (*)(GLenum)) eglGetProcAddress("glEndQueryEXT");
	gqGetU = (void (*)(GLuint, GLenum, GLuint*)) eglGetProcAddress("glGetQueryObjectuivEXT");
	if (!gqGetU64 || !gqGen || !gqBeginQ || !gqEndQ || !gqGetU) return;
	gqGen(GQ_RING, gqIds);
	memset(gqUsed, 0, sizeof(gqUsed));
	while (glGetError() != GL_NO_ERROR) {}
	gqOk = true;
}

/* 終わった測りの結果を読む（待たない） */
static void gqCollect(void) {
	GLint disjoint = 0;
	glGetIntegerv(GQ_GPU_DISJOINT, &disjoint); /* 読むと戻る。true なら今たまっている結果は使えない */
	for (int i = 0; i < GQ_RING; ++i) {
		if (!gqUsed[i] || i == gqCur) continue;
		GLuint avail = 0;
		gqGetU(gqIds[i], GQ_RESULT_AVAILABLE, &avail);
		if (!avail) continue;
		uint64_t ns = 0;
		gqGetU64(gqIds[i], GQ_RESULT, &ns);
		gqUsed[i] = false;
		if (disjoint) continue;
		atomic_store(&gpuFrameNs, (long long) ns); /* 第29弾：Performance Hint に GPU の時間も伝える */
		if (!gqFx[i]) continue;
		int us = (int) (ns / 1000);
		int old = atomic_load(&gpuFxTimeUs);
		atomic_store(&gpuFxTimeUs, old ? (old * 7 + us) / 8 : us);
		int64_t period = atomic_load(&vsyncPeriod);
		if (period <= 0) period = 16666667;
		/* 切り替わりの間隔の半分を超えることが 30 回続いたら軽くする */
		if ((int64_t) ns * 2 > period) {
			if (++gqHighRun >= 30) {
				gqHighRun = 0;
				gpuGoLight("GPU の時間がかかりすぎ");
			}
		} else {
			gqHighRun = 0;
		}
	}
}

static bool gqBeginEx(bool fx) {
	gqInit();
	if (!gqOk || (fx && !atomic_load(&fxAutoLight)) || (!fx && !atomic_load(&hintGpuWanted))) return false;
	gqCollect();
	gqCur = (gqCur + 1) % GQ_RING;
	if (gqUsed[gqCur]) return false; /* まだ結果が出ていない：今回は測らない */
	gqFx[gqCur] = fx;
	gqBeginQ(GQ_TIME_ELAPSED, gqIds[gqCur]);
	return true;
}

static bool gqBegin(void) { return gqBeginEx(true); }

static void gqEnd(bool began) {
	if (!began) return;
	gqEndQ(GQ_TIME_ELAPSED);
	gqUsed[gqCur] = true;
}

static void gqReset(void) {
	/* GL の画面を作り直したら、測りも作り直す */
	gqTried = false;
	gqOk = false;
	gqHighRun = 0;
}

#endif
