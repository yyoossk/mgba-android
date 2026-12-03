/*
 * 画面の切り替わり（vsync）に合わせる
 *
 *   ・切り替わりの時刻を Choreographer で測り、次の切り替わりの直前に描き終わるよう、
 *     描き始める時刻を逆算する（画面同期モード）。入力から表示までが短くなる。
 *   ・120Hz・144Hz の画面では、ゲームの 1 フレームが毎回同じ回数ずつ表示されるよう、
 *     出す時刻を切り替わりにそろえる（カクつき防止）。
 *   ・前と変わっていない行は GPU に送らない（変わった行の範囲だけ送る）。
 *
 * mgba_jni.c から #include される。
 */
#ifndef DISPLAY_C_INCLUDED
#define DISPLAY_C_INCLUDED

/* ---------- 切り替わりの時刻 ---------- */
static atomic_llong vsyncLast = 0;    /* 最後の切り替わり（CLOCK_MONOTONIC の ns） */
static atomic_llong vsyncPeriod = 0;  /* 切り替わりの間隔（ns） */
static bool vsyncTimed = false;       /* 設定：切り替わりの直前に描き終わるよう、描き始めを遅らせる */
static bool vsyncPacing = true;       /* 設定：高いリフレッシュレートで出す時刻をそろえる */
static bool presentTimeWanted = false; /* 設定：出したい時刻（次の切り替わり）を伝える（GL・Vulkan） */
static bool vsyncTimeline = true;      /* 設定：Android 13 の「画面に出る予定の時刻」を使う（第27弾） */

#ifdef __ANDROID__
#include <android/looper.h>
typedef struct AChoreographer AChoreographer;
typedef void (*ChoreoCb64)(int64_t frameTimeNanos, void* data);
typedef void (*ChoreoCb)(long frameTimeNanos, void* data);
static AChoreographer* (*choreoGet)(void);
static void (*choreoPost64)(AChoreographer*, ChoreoCb64, void*);
static void (*choreoPost)(AChoreographer*, ChoreoCb, void*);
static pthread_t vsyncThread;
static atomic_bool vsyncRunning = false;
static AChoreographer* vsyncChoreo = NULL;

static void vsyncTick(int64_t t);
static void vsyncCb64(int64_t t, void* d) { (void) d; vsyncTick(t); }
static void vsyncCb(long t, void* d) { (void) d; vsyncTick((int64_t) t); }

/* Android 13 以上：Choreographer が「画面に出る予定の時刻」と「それに間に合う締め切り」を教えてくれる（第27弾） */
typedef struct AChoreographerFrameCallbackData AChoreographerFrameCallbackData;
typedef void (*ChoreoVsyncCb)(const AChoreographerFrameCallbackData* data, void* user);
static int (*choreoPostVsync)(AChoreographer*, ChoreoVsyncCb, void*);
static int64_t (*fcdFrameTime)(const AChoreographerFrameCallbackData*);
static size_t (*fcdLength)(const AChoreographerFrameCallbackData*);
static int64_t (*fcdPresent)(const AChoreographerFrameCallbackData*, size_t);
static int64_t (*fcdDeadline)(const AChoreographerFrameCallbackData*, size_t);
#define VT_LINES 8
static pthread_mutex_t vtlLock = PTHREAD_MUTEX_INITIALIZER;
static int64_t vtlPresent[VT_LINES], vtlDeadline[VT_LINES];
static int vtlCount = 0;
static int64_t vtlAt = 0;
static atomic_int vtlUsed = 0; /* 予定の時刻を使った回数（テスト・表示用） */

static void vsyncCbData(const AChoreographerFrameCallbackData* data, void* user) {
	(void) user;
	size_t n = fcdLength(data);
	if (n > VT_LINES) n = VT_LINES;
	pthread_mutex_lock(&vtlLock);
	for (size_t i = 0; i < n; ++i) {
		vtlPresent[i] = fcdPresent(data, i);
		vtlDeadline[i] = fcdDeadline(data, i);
	}
	vtlCount = (int) n;
	vtlAt = fcdFrameTime(data);
	pthread_mutex_unlock(&vtlLock);
	vsyncTick(fcdFrameTime(data));
}

/* 締め切りが now より後で、いちばん早く画面に出る予定の時刻（分からなければ 0） */
static int64_t vsyncTimelineAfter(int64_t now) {
	int64_t best = 0;
	pthread_mutex_lock(&vtlLock);
	if (vtlCount > 0 && now - vtlAt < 100000000LL) {
		for (int i = 0; i < vtlCount; ++i) {
			if (vtlDeadline[i] > now && (!best || vtlPresent[i] < best)) best = vtlPresent[i];
		}
	}
	pthread_mutex_unlock(&vtlLock);
	if (best) atomic_fetch_add(&vtlUsed, 1);
	return best;
}

static void vsyncTick(int64_t t) {
	int64_t last = atomic_load(&vsyncLast);
	if (last) {
		int64_t iv = t - last;
		if (iv > 3000000 && iv < 40000000) {
			int64_t p = atomic_load(&vsyncPeriod);
			atomic_store(&vsyncPeriod, p ? (p * 7 + iv) / 8 : iv);
		}
	}
	atomic_store(&vsyncLast, t);
	if (atomic_load(&vsyncRunning)) {
		if (choreoPostVsync) choreoPostVsync(vsyncChoreo, vsyncCbData, NULL);
		else if (choreoPost64) choreoPost64(vsyncChoreo, vsyncCb64, NULL);
		else if (choreoPost) choreoPost(vsyncChoreo, vsyncCb, NULL);
	}
}

static void* vsyncMain(void* arg) {
	(void) arg;
	ALooper_prepare(0);
	vsyncChoreo = choreoGet ? choreoGet() : NULL;
	if (!vsyncChoreo) return NULL;
	if (choreoPostVsync) choreoPostVsync(vsyncChoreo, vsyncCbData, NULL);
	else if (choreoPost64) choreoPost64(vsyncChoreo, vsyncCb64, NULL);
	else choreoPost(vsyncChoreo, vsyncCb, NULL);
	while (atomic_load(&vsyncRunning)) {
		ALooper_pollOnce(100, NULL, NULL, NULL);
	}
	return NULL;
}

static void vsyncStart(void) {
	if (atomic_load(&vsyncRunning)) return;
	void* lib = dlopen("libandroid.so", RTLD_NOW);
	if (!lib) return;
	choreoGet = (AChoreographer * (*)(void)) dlsym(lib, "AChoreographer_getInstance");
	choreoPost64 = (void (*)(AChoreographer*, ChoreoCb64, void*)) dlsym(lib, "AChoreographer_postFrameCallback64");
	choreoPost = (void (*)(AChoreographer*, ChoreoCb, void*)) dlsym(lib, "AChoreographer_postFrameCallback");
	choreoPostVsync = (int (*)(AChoreographer*, ChoreoVsyncCb, void*)) dlsym(lib, "AChoreographer_postVsyncCallback");
	fcdFrameTime = (int64_t (*)(const AChoreographerFrameCallbackData*)) dlsym(lib, "AChoreographerFrameCallbackData_getFrameTimeNanos");
	fcdLength = (size_t (*)(const AChoreographerFrameCallbackData*)) dlsym(lib, "AChoreographerFrameCallbackData_getFrameTimelinesLength");
	fcdPresent = (int64_t (*)(const AChoreographerFrameCallbackData*, size_t)) dlsym(lib, "AChoreographerFrameCallbackData_getFrameTimelineExpectedPresentationTimeNanos");
	fcdDeadline = (int64_t (*)(const AChoreographerFrameCallbackData*, size_t)) dlsym(lib, "AChoreographerFrameCallbackData_getFrameTimelineDeadlineNanos");
	if (!vsyncTimeline || !fcdFrameTime || !fcdLength || !fcdPresent || !fcdDeadline) choreoPostVsync = NULL;
	if (!choreoGet || (!choreoPost64 && !choreoPost && !choreoPostVsync)) return;
	atomic_store(&vsyncRunning, true);
	if (pthread_create(&vsyncThread, NULL, vsyncMain, NULL) != 0) {
		atomic_store(&vsyncRunning, false);
	}
}

static void vsyncStop(void) {
	if (!atomic_load(&vsyncRunning)) return;
	atomic_store(&vsyncRunning, false);
	pthread_join(vsyncThread, NULL);
}
#else
static void vsyncStart(void) {}
static void vsyncStop(void) {}
static int64_t vsyncTimelineAfter(int64_t now) { (void) now; return 0; }
#endif

/* now より後の、いちばん近い切り替わりの時刻（分からなければ 0） */
static int64_t vsyncNextAfter(int64_t now) {
	int64_t last = atomic_load(&vsyncLast);
	int64_t p = atomic_load(&vsyncPeriod);
	if (!last || p <= 0 || now - last > 1000000000LL) return 0;
	int64_t n = (now - last) / p + 1;
	return last + n * p;
}

/* 出す時刻として伝える値：Android 13 以上なら、締め切りに間に合う「画面に出る予定の時刻」。なければ次の切り替わり */
static int64_t vsyncPresentTarget(int64_t now) {
	if (vsyncTimeline) {
		int64_t t = vsyncTimelineAfter(now);
		if (t) return t;
	}
	return vsyncNextAfter(now);
}

/* ---------- 描き始めを、切り替わりの直前に描き終わる時刻まで遅らせる（画面同期モード） ---------- */
static int64_t vtWork[60];
static int vtPos = 0, vtFilled = 0;

/* ---------- 実際に画面に出た時刻から、描き始めを自動で合わせる ---------- */
/* 出してから画面に出るまで（ns・ゆっくり追う）。-1 = 測れていない */
static atomic_llong presentLatencyNs = -1;
static atomic_int presentSamples = 0;
static atomic_llong vtAdjustNs = 0;     /* 描き始めをどれだけ遅らせてよいか（自動。間に合わなくなったら戻す） */
static int vtLateMin = 1 << 30;         /* 最近いちばん早く出たときの「何回目の切り替わりか」 */
static int vtLateAge = 0;
static int vtOnTime = 0;
static int vtHold = 0;

static void displayFeedbackReset(void) {
	atomic_store(&presentLatencyNs, -1);
	atomic_store(&presentSamples, 0);
	atomic_store(&vtAdjustNs, 0);
	vtLateMin = 1 << 30;
	vtLateAge = vtOnTime = vtHold = 0;
}

/* 1 枚ぶんの結果：出した時刻、画面に出た時刻 */
static void displayFeedback(int64_t submitNs, int64_t presentNs) {
	if (submitNs <= 0 || presentNs <= submitNs || presentNs - submitNs > 500000000LL) return;
	int64_t lat = presentNs - submitNs;
	int64_t old = atomic_load(&presentLatencyNs);
	atomic_store(&presentLatencyNs, old < 0 ? lat : (old * 15 + lat) / 16);
	atomic_fetch_add(&presentSamples, 1);
	int64_t p = atomic_load(&vsyncPeriod);
	if (!vsyncTimed || p <= 0) return;
	/* 何回目の切り替わりで出たか。いつもより遅ければ「間に合わなかった」 */
	int late = (int) ((lat + p / 2) / p);
	if (late < vtLateMin || ++vtLateAge > 600) {
		vtLateMin = late;
		vtLateAge = 0;
	}
	int64_t adj = atomic_load(&vtAdjustNs);
	if (late > vtLateMin) {
		/* 間に合わなかった：早めに描き始めるよう戻し、しばらく増やさない */
		adj -= 1000000;
		vtOnTime = 0;
		vtHold = 240;
	} else if (vtHold > 0) {
		--vtHold;
	} else if (++vtOnTime >= 30) {
		/* ずっと間に合っている：少しずつ遅らせる（ボタンから画面までが短くなる） */
		adj += 250000;
		vtOnTime = 0;
	}
	if (adj < -4000000) adj = -4000000;
	if (adj > p / 2) adj = p / 2;
	atomic_store(&vtAdjustNs, adj);
}

static void vsyncTimedSleep(int64_t workNs) {
	if (!vsyncTimed) return;
	vtWork[vtPos] = workNs;
	vtPos = (vtPos + 1) % 60;
	if (vtFilled < 60) ++vtFilled;
	int64_t worst = 0;
	for (int i = 0; i < vtFilled; ++i) if (vtWork[i] > worst) worst = vtWork[i];
	int64_t now = nowNs();
	int64_t next = vsyncNextAfter(now);
	if (!next) return;
	/* 次の切り替わりに間に合うぎりぎり（いちばん遅かったフレームの 1.25 倍＋2ms の余裕）まで待つ */
	int64_t start = next - worst * 5 / 4 - 2000000 + atomic_load(&vtAdjustNs);
	if (start - now > 0 && start - now < 20000000) sleepUntil(start);
}

/* ---------- 120Hz・144Hz：出す時刻を切り替わりにそろえる ---------- */
static int64_t pacedLastVsync = 0;

static void vsyncPaceBeforePresent(int64_t gamePeriod) {
	if (!vsyncPacing) return;
	int64_t p = atomic_load(&vsyncPeriod);
	if (p <= 0 || p > 12000000) return; /* 80Hz 未満の画面では要らない */
	int64_t now = nowNs();
	int64_t next = vsyncNextAfter(now);
	if (!next) return;
	/* ゲームの 1 フレームが何回の切り替わりに当たるか（120Hz なら 2 回） */
	int64_t per = (gamePeriod + p / 2) / p;
	if (per < 1) per = 1;
	if (pacedLastVsync) {
		int64_t target = pacedLastVsync + per * p;
		/* 早すぎるときだけ待つ（遅れたら、そのまま次の切り替わりへ） */
		if (target > next && target - next <= p) {
			sleepUntil(target - p + p / 8);
			next = target;
		}
	}
	pacedLastVsync = next;
}

/* ---------- 変わった行だけ送る ---------- */
static color_t* dirtyShadow[2];       /* GPU の 2 枚の絵に、今入っている中身 */
static bool dirtyValid[2];
static bool dirtyEnabled = true;

/* tex 番の絵に src を入れるとき、変わった行の範囲を返す（全部同じなら false） */
static bool dirtyRange(int tex, const color_t* src, unsigned w, unsigned h, unsigned* y0, unsigned* y1) {
	if (!dirtyEnabled) {
		*y0 = 0;
		*y1 = h;
		return true;
	}
	if (!dirtyShadow[tex]) {
		dirtyShadow[tex] = calloc((size_t) MAX_W * MAX_H, sizeof(color_t));
		dirtyValid[tex] = false;
		if (!dirtyShadow[tex]) {
			*y0 = 0;
			*y1 = h;
			return true;
		}
	}
	color_t* sh = dirtyShadow[tex];
	unsigned first = h, last = 0;
	for (unsigned y = 0; y < h; ++y) {
		const color_t* a = src + (size_t) y * MAX_W;
		color_t* b = sh + (size_t) y * MAX_W;
		if (!dirtyValid[tex] || memcmp(a, b, w * sizeof(color_t))) {
			memcpy(b, a, w * sizeof(color_t));
			if (y < first) first = y;
			last = y + 1;
		}
	}
	dirtyValid[tex] = true;
	if (first >= last) return false;
	*y0 = first;
	*y1 = last;
	return true;
}

static void dirtyReset(void) {
	dirtyValid[0] = dirtyValid[1] = false;
}

#endif
