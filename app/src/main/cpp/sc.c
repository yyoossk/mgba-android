/*
 * mGBA for Android - SurfaceControl で絵を直接出す（第28弾。Android 10 以上）
 *   GPU（OpenGL・Vulkan）を通さず、CPU で AHardwareBuffer に絵を書き、ASurfaceTransaction で画面の合成に直接渡す。
 *   BufferQueue（描いた絵の順番待ち）を通らないので、1 枚分早く画面に出ることが多い。
 *   画面効果は使えないので、画面効果が「なし」のときだけ使う。ドットがぼやけないよう、整数倍に広げてから渡す。
 *   mgba_jni.c から #include される（GL の部分の中）。
 */
#ifndef SC_C_INCLUDED
#define SC_C_INCLUDED

#include <poll.h>

typedef struct ASurfaceControl ASurfaceControl;
typedef struct ASurfaceTransaction ASurfaceTransaction;
typedef struct ASurfaceTransactionStats ASurfaceTransactionStats;
typedef void (*ScOnComplete)(void* context, ASurfaceTransactionStats* stats);
typedef struct { int32_t left, top, right, bottom; } ScRect;

static ASurfaceControl* (*scCreateFromWindow)(ANativeWindow*, const char*);
static void (*scRelease)(ASurfaceControl*);
static ASurfaceTransaction* (*stCreate)(void);
static void (*stDelete)(ASurfaceTransaction*);
static void (*stApply)(ASurfaceTransaction*);
static void (*stSetBuffer)(ASurfaceTransaction*, ASurfaceControl*, AHardwareBuffer*, int);
static void (*stSetGeometry)(ASurfaceTransaction*, ASurfaceControl*, const ScRect*, const ScRect*, int32_t);
static void (*stSetVisibility)(ASurfaceTransaction*, ASurfaceControl*, int8_t);
static void (*stSetZOrder)(ASurfaceTransaction*, ASurfaceControl*, int32_t);
static void (*stSetDesiredPresentTime)(ASurfaceTransaction*, int64_t);
static void (*stSetOnComplete)(ASurfaceTransaction*, void*, ScOnComplete);
static void (*stReparent)(ASurfaceTransaction*, ASurfaceControl*, ASurfaceControl*);
static int (*stsPrevReleaseFence)(ASurfaceTransactionStats*, ASurfaceControl*);

static bool scWanted = false;       /* 設定：SurfaceControl で直接出す */
static bool scActive = false;
static bool scLoaded = false;
static ASurfaceControl* scSurf = NULL;
static ANativeWindow* scWin = NULL;
#define SC_BUFS 3
static AHardwareBuffer* scBuf[SC_BUFS];
static atomic_int scFence[SC_BUFS];  /* その絵を画面側が使い終わったら知らせる印（-1 = もう使っていない） */
static int scCur = 0, scPrev = -1;
static unsigned scW = 0, scH = 0, scScale = 1;
static atomic_int scFrames = 0;

static bool scLoad(void) {
	if (scLoaded) return scCreateFromWindow != NULL;
	scLoaded = true;
	void* lib = dlopen("libandroid.so", RTLD_NOW);
	if (!lib) return false;
	scCreateFromWindow = (ASurfaceControl* (*)(ANativeWindow*, const char*)) dlsym(lib, "ASurfaceControl_createFromWindow");
	scRelease = (void (*)(ASurfaceControl*)) dlsym(lib, "ASurfaceControl_release");
	stCreate = (ASurfaceTransaction* (*)(void)) dlsym(lib, "ASurfaceTransaction_create");
	stDelete = (void (*)(ASurfaceTransaction*)) dlsym(lib, "ASurfaceTransaction_delete");
	stApply = (void (*)(ASurfaceTransaction*)) dlsym(lib, "ASurfaceTransaction_apply");
	stSetBuffer = (void (*)(ASurfaceTransaction*, ASurfaceControl*, AHardwareBuffer*, int)) dlsym(lib, "ASurfaceTransaction_setBuffer");
	stSetGeometry = (void (*)(ASurfaceTransaction*, ASurfaceControl*, const ScRect*, const ScRect*, int32_t)) dlsym(lib, "ASurfaceTransaction_setGeometry");
	stSetVisibility = (void (*)(ASurfaceTransaction*, ASurfaceControl*, int8_t)) dlsym(lib, "ASurfaceTransaction_setVisibility");
	stSetZOrder = (void (*)(ASurfaceTransaction*, ASurfaceControl*, int32_t)) dlsym(lib, "ASurfaceTransaction_setZOrder");
	stSetDesiredPresentTime = (void (*)(ASurfaceTransaction*, int64_t)) dlsym(lib, "ASurfaceTransaction_setDesiredPresentTime");
	stSetOnComplete = (void (*)(ASurfaceTransaction*, void*, ScOnComplete)) dlsym(lib, "ASurfaceTransaction_setOnComplete");
	stReparent = (void (*)(ASurfaceTransaction*, ASurfaceControl*, ASurfaceControl*)) dlsym(lib, "ASurfaceTransaction_reparent");
	stsPrevReleaseFence = (int (*)(ASurfaceTransactionStats*, ASurfaceControl*)) dlsym(lib, "ASurfaceTransactionStats_getPreviousReleaseFenceFd");
	if (!scCreateFromWindow || !scRelease || !stCreate || !stDelete || !stApply || !stSetBuffer || !stSetGeometry || !stSetVisibility) {
		scCreateFromWindow = NULL;
		return false;
	}
	return true;
}

static void scFreeBuffers(void) {
	for (int i = 0; i < SC_BUFS; ++i) {
		int fd = atomic_exchange(&scFence[i], -1);
		if (fd >= 0) close(fd);
		if (scBuf[i]) AHardwareBuffer_release(scBuf[i]);
		scBuf[i] = NULL;
	}
	scW = scH = 0;
}

/* 出した絵が画面に出たら：その前の絵を画面側が使い終わる印を、その絵に付ける */
static void scOnComplete(void* ctx, ASurfaceTransactionStats* stats) {
	int prev = (int) (intptr_t) ctx;
	if (prev < 0 || prev >= SC_BUFS || !stsPrevReleaseFence || !scSurf) return;
	int fd = stsPrevReleaseFence(stats, scSurf);
	int old = atomic_exchange(&scFence[prev], fd);
	if (old >= 0) close(old);
}

static bool scEnsureBuffers(unsigned w, unsigned h) {
	int32_t ww = ANativeWindow_getWidth(scWin), wh = ANativeWindow_getHeight(scWin);
	unsigned scale = 1;
	if (ww > 0 && wh > 0 && w && h) {
		unsigned sx = (unsigned) ww / w, sy = (unsigned) wh / h;
		scale = sx < sy ? sx : sy;
		if (scale < 1) scale = 1;
		if (scale > 5) scale = 5;
	}
	if (scW == w && scH == h && scScale == scale && scBuf[0]) return true;
	scFreeBuffers();
	AHardwareBuffer_Desc d = { .width = w * scale, .height = h * scale, .layers = 1, .format = 2 /* R8G8B8X8_UNORM */,
		.usage = AHARDWAREBUFFER_USAGE_CPU_WRITE_OFTEN | (1ULL << 11) /* COMPOSER_OVERLAY */ | AHARDWAREBUFFER_USAGE_GPU_SAMPLED_IMAGE };
	for (int i = 0; i < SC_BUFS; ++i) {
		if (AHardwareBuffer_allocate(&d, &scBuf[i]) != 0) {
			scFreeBuffers();
			return false;
		}
		atomic_store(&scFence[i], -1);
	}
	scW = w;
	scH = h;
	scScale = scale;
	return true;
}

static bool scAttach(ANativeWindow* win) {
	if (!scWanted || !scLoad()) return false;
	scWin = win;
	scSurf = scCreateFromWindow(win, "mGBA");
	if (!scSurf) return false;
	ASurfaceTransaction* t = stCreate();
	stSetVisibility(t, scSurf, 1);
	if (stSetZOrder) stSetZOrder(t, scSurf, 1);
	stApply(t);
	stDelete(t);
	scActive = true;
	scPrev = -1;
	LOGI("SurfaceControl で絵を直接出します（GPU を通さない）");
	return true;
}

static void scDetach(void) {
	if (!scSurf) return;
	ASurfaceTransaction* t = stCreate();
	stSetVisibility(t, scSurf, 0);
	if (stReparent) stReparent(t, scSurf, NULL);
	stApply(t);
	stDelete(t);
	scRelease(scSurf);
	scSurf = NULL;
	scFreeBuffers();
	scActive = false;
}

static void scPresent(bool newFrame) {
	if (!scActive || !videoBuffer) return;
	unsigned w = vidW, h = vidH;
	if (!w || !h || !scEnsureBuffers(w, h)) return;
	if (!newFrame && scPrev >= 0) return; /* 同じ絵：出し直さない（前の絵がそのまま出ている） */
	int i = scCur;
	/* この絵を画面側がまだ使っていれば、使い終わるまで待つ（最大 1 回の切り替わり） */
	int fd = atomic_exchange(&scFence[i], -1);
	if (fd >= 0) {
		struct pollfd p = { .fd = fd, .events = POLLIN };
		poll(&p, 1, 17);
		close(fd);
	}
	void* dst = NULL;
	if (AHardwareBuffer_lock(scBuf[i], AHARDWAREBUFFER_USAGE_CPU_WRITE_OFTEN, -1, NULL, &dst) != 0 || !dst) return;
	AHardwareBuffer_Desc d;
	AHardwareBuffer_describe(scBuf[i], &d);
	uint32_t* out = dst;
	unsigned s = scScale;
	for (unsigned y = 0; y < h; ++y) {
		const color_t* src = videoBuffer + y * MAX_W;
		uint32_t* row = out + (size_t) y * s * d.stride;
		if (s == 1) {
			for (unsigned x = 0; x < w; ++x) row[x] = (uint32_t) src[x] | 0xFF000000u;
		} else {
			for (unsigned x = 0; x < w; ++x) {
				uint32_t c = (uint32_t) src[x] | 0xFF000000u;
				for (unsigned k = 0; k < s; ++k) row[x * s + k] = c;
			}
			for (unsigned k = 1; k < s; ++k) memcpy(row + (size_t) k * d.stride, row, (size_t) w * s * 4);
		}
	}
	AHardwareBuffer_unlock(scBuf[i], NULL);
	ASurfaceTransaction* t = stCreate();
	stSetBuffer(t, scSurf, scBuf[i], -1);
	ScRect src = { 0, 0, (int32_t) (w * s), (int32_t) (h * s) };
	ScRect dstR = { 0, 0, ANativeWindow_getWidth(scWin), ANativeWindow_getHeight(scWin) };
	stSetGeometry(t, scSurf, &src, &dstR, 0);
	if (stSetDesiredPresentTime && presentTimeWanted) {
		int64_t pt = vsyncPresentTarget(nowNs() + 1000000);
		if (pt > 0) stSetDesiredPresentTime(t, pt);
	}
	if (stSetOnComplete) stSetOnComplete(t, (void*) (intptr_t) scPrev, scOnComplete);
	stApply(t);
	stDelete(t);
	scPrev = i;
	scCur = (i + 1) % SC_BUFS;
	atomic_fetch_add(&scFrames, 1);
}

#endif
