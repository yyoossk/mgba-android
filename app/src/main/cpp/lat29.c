/*
 * mGBA for Android - 第29弾：遅延・音
 *   ・ROM を読み込んだら、全部を先にメモリーへ読み込んでおく（遊んでいる途中のストレージ待ちをなくす）
 *   ・ステートの読み込み・巻き戻し・早送りの切り替えなど、急に重くなる直前に CPU を上げてもらう
 *   ・音の出力を、ROM を読み込んでいるあいだに先に開いて温めておく
 *   mgba_jni.c から #include される（最後のほう）。
 */
#ifndef LAT29_C_INCLUDED
#define LAT29_C_INCLUDED

#include <sys/mman.h>

/* ---------- ROM を先に読み込む ---------- */
static pthread_t pfThread;
static bool pfStarted = false;
static atomic_bool pfStop = false;
static const uint8_t* pfRom = NULL;
static size_t pfSize = 0;
static bool pfLocked = false;
static atomic_int pfDoneMs = -1;     /* 読み終わるまでの時間（ミリ秒。-1 = まだ） */
static atomic_bool pfLockOk = false;

static void* pfMain(void* arg) {
	(void) arg;
	int64_t t0 = nowNs();
	size_t page = 4096;
	uintptr_t start = (uintptr_t) pfRom & ~(uintptr_t) (page - 1);
	size_t len = (size_t) ((uintptr_t) pfRom + pfSize - start);
	madvise((void*) start, len, MADV_WILLNEED);
	volatile uint8_t sink = 0;
	for (size_t off = 0; off < pfSize && !atomic_load(&pfStop); off += page) sink ^= pfRom[off];
	(void) sink;
	if (atomic_load(&pfStop)) return NULL;
	/* できれば追い出されないように固定する（許されない端末では何もしない） */
	if (mlock((void*) start, len) == 0) {
		pfLocked = true;
		atomic_store(&pfLockOk, true);
	}
	atomic_store(&pfDoneMs, (int) ((nowNs() - t0) / 1000000));
	LOGI("ROM（%zu KB）を先に読み込みました（%d ms%s）", pfSize / 1024, atomic_load(&pfDoneMs), pfLocked ? "・固定" : "");
	return NULL;
}

static void romPrefaultStart(void) {
	if (!atomic_load(&romPrefaultWanted) || !core || pfStarted) return;
	const uint8_t* rom = NULL;
	size_t size = 0;
	if (core->platform(core) == mPLATFORM_GBA) {
		struct GBA* gba = core->board;
		rom = (const uint8_t*) gba->memory.rom;
		size = gba->memory.romSize;
	} else if (core->platform(core) == mPLATFORM_GB) {
		struct GB* gb = core->board;
		rom = (const uint8_t*) gb->memory.rom;
		size = gb->memory.romSize;
	}
	if (!rom || !size) return;
	pfRom = rom;
	pfSize = size;
	pfLocked = false;
	atomic_store(&pfStop, false);
	atomic_store(&pfDoneMs, -1);
	atomic_store(&pfLockOk, false);
	if (pthread_create(&pfThread, NULL, pfMain, NULL) == 0) pfStarted = true;
}

/* ROM を閉じる前に呼ぶ */
static void romPrefaultStop(void) {
	if (!pfStarted) return;
	atomic_store(&pfStop, true);
	pthread_join(pfThread, NULL);
	pfStarted = false;
	if (pfLocked) {
		uintptr_t start = (uintptr_t) pfRom & ~(uintptr_t) 4095;
		munlock((void*) start, (size_t) ((uintptr_t) pfRom + pfSize - start));
		pfLocked = false;
	}
	pfRom = NULL;
	pfSize = 0;
}

/* ---------- 急に重くなる直前に CPU を上げてもらう（Android 16：notifyWorkloadSpike） ---------- */
static atomic_int hintSpikes = 0;
static void hintSpike(const char* why) {
	if (!atomic_load(&hintSpikeWanted)) return;
#ifdef __ANDROID__
	static int (*spike)(APerformanceHintSession*, bool, bool, const char*) = NULL;
	static bool looked = false;
	if (!looked) {
		looked = true;
		void* lib = dlopen("libandroid.so", RTLD_NOW);
		if (lib) spike = (int (*)(APerformanceHintSession*, bool, bool, const char*)) dlsym(lib, "APerformanceHint_notifyWorkloadSpike");
	}
	if (spike && hintSession && spike(hintSession, true, false, why) == 0) {
		atomic_fetch_add(&hintSpikes, 1);
		return;
	}
#endif
	(void) why;
	hsBoost(); /* 使えない端末：重い場面と同じやり方で上げてもらう */
}

/* ---------- 音の出力を先に開く ---------- */
static pthread_t aeThread;
static bool aeStarted = false;

static void* aeMain(void* arg) {
	(void) arg;
	audioOpen();
	return NULL;
}

/* ROM を読み込む前に呼ぶ（設定を読んだあと） */
static void audioEarlyStart(void) {
	aeStarted = false;
	if (!atomic_load(&audioEarlyWanted)) return;
	atomic_store(&paused, true); /* 開いても、遊び始めるまでは鳴らさない */
	if (pthread_create(&aeThread, NULL, aeMain, NULL) == 0) aeStarted = true;
}

/* ふだん音を開く所で呼ぶ：先に開いていれば待つだけ */
static void audioEarlyFinish(void) {
	if (aeStarted) {
		pthread_join(aeThread, NULL);
		aeStarted = false;
		return;
	}
	audioOpen();
}

/* 読み込みに失敗したとき */
static void audioEarlyAbort(void) {
	if (!aeStarted) return;
	pthread_join(aeThread, NULL);
	aeStarted = false;
	audioClose();
}

/* ---------- 画面の準備を先に始める ----------
 *   ROM を読み込んでいるあいだに、GPU のドライバー（EGL・Vulkan）を読み込んでおく。
 *   画面がつながったときの準備（最初の絵が出るまで）が短くなる。 */
static pthread_t gwThread;
static bool gwStarted = false;
static atomic_int gfxWarmMs = -1;

static void* gwMain(void* arg) {
	(void) arg;
	int64_t t0 = nowNs();
#ifdef __ANDROID__
	EGLDisplay d = eglGetDisplay(EGL_DEFAULT_DISPLAY);
	if (d != EGL_NO_DISPLAY) eglInitialize(d, NULL, NULL); /* 閉じない（あとで同じものを使う） */
#endif
#if (defined(__ANDROID__) && defined(USE_VULKAN)) || defined(VK_HOSTTEST)
	if (vkWanted) {
		uint32_t n = 0;
		vkEnumerateInstanceExtensionProperties(NULL, &n, NULL); /* Vulkan の読み込み */
	}
#endif
	atomic_store(&gfxWarmMs, (int) ((nowNs() - t0) / 1000000));
	return NULL;
}

static void gfxWarmStart(void) {
	if (!atomic_load(&gfxWarmWanted) || gwStarted) return;
	if (pthread_create(&gwThread, NULL, gwMain, NULL) == 0) gwStarted = true;
}

static void gfxWarmJoin(void) {
	if (!gwStarted) return;
	pthread_join(gwThread, NULL);
	gwStarted = false;
}

/* ---------- 音のバッファをメモリーに固定する ----------
 *   音を出すスレッドは急ぎの仕事。使うメモリーが追い出されていると、読み戻すあいだ止まって音が途切れる。 */
static bool audioBuffersLocked = false;
static void audioLockBuffers(void) {
	if (audioBuffersLocked || !atomic_load(&audioMlockWanted)) return;
	bool ok = mlock(ring, sizeof(ring)) == 0;
	ok = (mlock(audioScratch, sizeof(audioScratch)) == 0) && ok;
	ok = (mlock(awBuf, sizeof(awBuf)) == 0) && ok;
	audioBuffersLocked = true;
	LOGI("音のバッファをメモリーに固定しました%s", ok ? "" : "（一部できませんでした）");
}

#endif
