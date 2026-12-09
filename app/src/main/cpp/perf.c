/*
 * mGBA for Android - 遅延を減らす・軽くする仕組み（第11弾）。mgba_jni.c の最後で #include する
 *
 *   ・遅い入力読み取り：ゲームがボタンを読んだ瞬間に、いちばん新しい入力を渡す
 *   ・空振りフレームの数え上げ：ボタンを 1 回も読まなかったフレームを数える
 *   ・ランアヘッドの自動測定：ボタンを押してから画面が変わるまでのフレーム数を裏で測り、ランアヘッドの数を決める
 *   ・フレームディレイの自動調整：1 フレームの計算時間を測り、表示の直前まで待つ時間を決める
 *   ・音の出力に起こしてもらう：音がたまっている量が減った瞬間に、次のフレームを作り始める
 *   ・GPU で GBA を描く（mGBA の GL レンダラー）
 */

#ifndef PERF_C_INCLUDED
#define PERF_C_INCLUDED

#include <linux/futex.h>
#include <sys/syscall.h>

/* ======================================================================
 * 遅い入力読み取り・空振りフレーム
 * ====================================================================== */
static struct mCoreCallbacks latchCallbacks;
static bool latchAdded = false;
static atomic_bool latchEnabled = true;
static bool latchInFrame = false;   /* 本当のフレームを計算している間だけ */
static unsigned latchKeys = 0;
static int latchReadsThisFrame = 0;
static atomic_int lagFrames = 0;     /* 空振りフレーム（直近 1 秒） */
static int lagCount = 0, lagWindow = 0;

static void ilRecord(void);
static void latchKeysRead(void* context) {
	(void) context;
	if (latchInFrame && latchReadsThisFrame == 0) ilRecord(); /* このフレームで最初に読んだ行を数える */
	++latchReadsThisFrame;
	if (!latchInFrame || !atomic_load(&latchEnabled) || atomic_load(&movieMode) != 0) {
		return;
	}
	/* v1.16.9：連射の分も足す（前は、ゲームがボタンを読むたびに連射が消えて、X・Y の連射が効かなかった） */
	unsigned k = atomic_load(&keys) | tapThisFrame | turboNow;
	if (k != latchKeys) {
		latchKeys = k;
		core->setKeys(core, k);
		lastKeysSeen = k;
	}
}

static void latchAttach(void) {
	if (latchAdded || !core) {
		return;
	}
	memset(&latchCallbacks, 0, sizeof(latchCallbacks));
	latchCallbacks.keysRead = latchKeysRead;
	core->addCoreCallbacks(core, &latchCallbacks);
	latchAdded = true;
}

/* 本当のフレームの前後で呼ぶ */
static void latchFrameBegin(unsigned k) {
	latchKeys = k;
	latchReadsThisFrame = 0;
	latchInFrame = true;
}

static void latchFrameEnd(void) {
	latchInFrame = false;
	if (latchReadsThisFrame == 0) {
		++lagCount;
	}
	if (++lagWindow >= 60) {
		atomic_store(&lagFrames, lagCount);
		lagCount = 0;
		lagWindow = 0;
	}
}

/* ======================================================================
 * ランアヘッドの自動測定
 *   今の状態を写して、そこから「何も押さない」「A を押し続ける」…で数フレームずつ進め、
 *   画面が何フレーム目で変わるかを調べる。1 フレームに 1 歩ずつ、裏でこっそり進める
 *   （本当のゲームの状態・画面・音には影響しない）。
 * ====================================================================== */
#define PROBE_FRAMES 6
#define PROBE_RESULTS_NEEDED 4
static const unsigned probeButtons[] = { 0, 1 /* A */, 2 /* B */, 8 /* Start */, 16 /* → */, 32 /* ← */, 64 /* ↑ */, 128 /* ↓ */ };
#define PROBE_BUTTONS ((int) (sizeof(probeButtons) / sizeof(probeButtons[0])))

static int autoAheadMode = 0;        /* 0 = 使わない、1 = ふつうのランアヘッド、2 = 2 つ目の mGBA */
static int autoAheadLimit = 2;
static void* probeBase = NULL;       /* 測り始めた時点の状態 */
static void* probeCur = NULL;        /* 試しに進めている状態 */
static void* probeMain = NULL;       /* 本当の状態の一時置き場 */
static size_t probeSize = 0;
static color_t* probeVideo = NULL;   /* 本当の画面の一時置き場 */
static uint32_t probeHash[PROBE_BUTTONS][PROBE_FRAMES];
static int probeBtn = -1, probeStep = 0;
static int probeWait = 600;          /* 次に測るまでのフレーム数（最初は 10 秒待つ） */
static int probeResults = 0, probeBest = 99;
static atomic_int autoAheadResult = -1; /* -1 = まだ */

static uint32_t hashFrame(const color_t* p, unsigned w, unsigned h) {
	uint32_t x = 2166136261u;
	for (unsigned y = 0; y < h; ++y) {
		const color_t* row = p + (size_t) y * MAX_W;
		for (unsigned i = 0; i < w; ++i) {
			x = (x ^ (uint32_t) row[i]) * 16777619u;
		}
	}
	return x;
}

static void probeReset(void) {
	probeBtn = -1;
	probeStep = 0;
	probeWait = 600;
	probeResults = 0;
	probeBest = 99;
	atomic_store(&autoAheadResult, -1);
}

static void probeFree(void) {
	free(probeBase);
	free(probeCur);
	free(probeMain);
	free(probeVideo);
	probeBase = probeCur = probeMain = NULL;
	probeVideo = NULL;
	probeSize = 0;
}

static atomic_int autoAheadPadLag = 0; /* Bluetooth のコントローラーの遅れ（フレーム）。その分だけ多めに先読みする */
static int autoAheadLastLag = -1;

static void autoAheadApply(int lag) {
	autoAheadLastLag = lag;
	int extra = atomic_load(&autoAheadPadLag);
	int n = lag + (lag > 0 ? extra : 0); /* ゲーム自体に遅れがあるときだけ足す（ないゲームで先読みしすぎると絵が飛ぶ） */
	if (n > autoAheadLimit) n = autoAheadLimit;
	atomic_store(&autoAheadResult, n);
	if (autoAheadMode == 2) {
		aheadFrames = n < 1 ? 1 : n; /* 2 つ目の mGBA の方式は 1 フレーム以上 */
		aheadValid = false;
	} else {
		runAhead = n;
	}
	LOGI("ランアヘッドを自動で %d フレームにしました（測った遅れ %d フレーム%s）", n, lag, extra > 0 && lag > 0 ? "・Bluetooth のコントローラーの分を足した" : "");
}

static void probeEvaluate(void) {
	int best = 99;
	for (int b = 1; b < PROBE_BUTTONS; ++b) {
		for (int i = 0; i < PROBE_FRAMES; ++i) {
			if (probeHash[b][i] != probeHash[0][i]) {
				if (i < best) best = i; /* i + 1 フレーム目で変わった＝遅れ i フレーム */
				break;
			}
		}
	}
	if (best == 99) {
		return; /* どのボタンでも変わらなかった（ムービー中など）：数えない */
	}
	if (best < probeBest) {
		probeBest = best;
	}
	if (++probeResults >= PROBE_RESULTS_NEEDED) {
		autoAheadApply(probeBest);
	} else if (probeResults == 1) {
		autoAheadApply(probeBest); /* まず 1 回目の結果で始め、あとで見直す */
	}
}

/* 本当のフレームのあとに毎回呼ぶ（画面に出す前） */
static void probeStepFrame(void) {
	if (!autoAheadMode || linkActive || netActive || probeResults >= PROBE_RESULTS_NEEDED || hwActive()) {
		return;
	}
	if (probeBtn < 0) {
		if (--probeWait > 0) {
			return;
		}
		size_t size = core->stateSize(core);
		if (size != probeSize) {
			probeFree();
			probeBase = malloc(size);
			probeCur = malloc(size);
			probeMain = malloc(size);
			probeVideo = malloc(sizeof(color_t) * MAX_W * MAX_H);
			if (!probeBase || !probeCur || !probeMain || !probeVideo) {
				probeFree();
				autoAheadMode = 0;
				return;
			}
			probeSize = size;
		}
		if (!core->saveState(core, probeBase)) {
			return;
		}
		memcpy(probeCur, probeBase, probeSize);
		probeBtn = 0;
		probeStep = 0;
	}
	/* 本当の状態と画面をよけておき、試しの状態で 1 フレーム進める */
	unsigned w = vidW, h = vidH;
	if (!core->saveState(core, probeMain)) {
		return;
	}
	memcpy(probeVideo, videoBuffer, sizeof(color_t) * MAX_W * h);
	int savedRumble = rumbleSpecBegin();
	bool wasLatch = latchInFrame;
	latchInFrame = false;
	core->loadState(core, probeCur);
	core->setKeys(core, probeButtons[probeBtn]);
	core->runFrame(core);
	drainAudio(false);
	probeHash[probeBtn][probeStep] = hashFrame(videoBuffer, w, h);
	core->saveState(core, probeCur);
	core->loadState(core, probeMain);
	core->setKeys(core, latchKeys);
	latchInFrame = wasLatch;
	memcpy(videoBuffer, probeVideo, sizeof(color_t) * MAX_W * h);
	rumbleSpecEnd(savedRumble);

	if (++probeStep >= PROBE_FRAMES) {
		probeStep = 0;
		if (++probeBtn >= PROBE_BUTTONS) {
			probeEvaluate();
			probeBtn = -1;
			probeWait = 300; /* 5 秒ごとに測り直す */
		} else {
			memcpy(probeCur, probeBase, probeSize);
		}
	}
}

/* ======================================================================
 * フレームディレイの自動調整（画面同期モードのとき）
 *   ここ 2 秒でいちばん時間のかかったフレームの 1.25 倍＋2ms を残し、残りを待つ
 * ====================================================================== */
static bool frameDelayAuto = false;
static int64_t fdWork[120];
static int fdPos = 0, fdFilled = 0;
static int64_t fdInterval = 16666667;
static int64_t fdLastFrame = 0;
static atomic_int fdAutoMs = 0;

static void frameDelayAutoUpdate(int64_t workNs) {
	if (!frameDelayAuto) {
		return;
	}
	int64_t now = nowNs();
	if (fdLastFrame) {
		int64_t iv = now - fdLastFrame;
		if (iv > 2000000 && iv < 100000000) {
			fdInterval = (fdInterval * 15 + iv) / 16;
		}
	}
	fdLastFrame = now;
	fdWork[fdPos] = workNs;
	fdPos = (fdPos + 1) % 120;
	if (fdFilled < 120) ++fdFilled;
	int64_t worst = 0;
	for (int i = 0; i < fdFilled; ++i) {
		if (fdWork[i] > worst) worst = fdWork[i];
	}
	int64_t room = fdInterval - worst * 5 / 4 - 2000000;
	int ms = room > 0 ? (int) (room / 1000000) : 0;
	if (ms > 12) ms = 12;
	atomic_store(&fdAutoMs, ms);
}

/* ======================================================================
 * 音の出力に起こしてもらう（futex。音のスレッドでは鍵を使わない）
 * ====================================================================== */
static atomic_int audioWakeSeq = 0;
static atomic_bool audioWakeWanted = false;

static void audioWakeFromCallback(void) {
	if (atomic_load(&audioWakeWanted) && ringAvail() <= (unsigned) audioSyncFrames) {
		atomic_store(&audioWakeWanted, false);
		atomic_fetch_add(&audioWakeSeq, 1);
		syscall(SYS_futex, &audioWakeSeq, FUTEX_WAKE_PRIVATE, 1, NULL, NULL, 0);
	}
}

/* 音が減るまで待つ（最大 timeoutNs） */
static void audioWaitForRoom(int64_t timeoutNs) {
	int seq = atomic_load(&audioWakeSeq);
	atomic_store(&audioWakeWanted, true);
	if (ringAvail() <= (unsigned) audioSyncFrames) {
		atomic_store(&audioWakeWanted, false);
		return;
	}
	struct timespec ts = { (time_t) (timeoutNs / 1000000000LL), (long) (timeoutNs % 1000000000LL) };
	syscall(SYS_futex, &audioWakeSeq, FUTEX_WAIT_PRIVATE, seq, &ts, NULL, 0);
	atomic_store(&audioWakeWanted, false);
}

/* ======================================================================
 * NEON：2P の画面を写す（1 行ずつ、不透明にしながら）
 * ====================================================================== */
#if defined(__aarch64__) || defined(__ARM_NEON)
#include <arm_neon.h>
static inline void copyRowOpaque(uint32_t* dst, const uint32_t* src, unsigned n) {
	const uint32x4_t alpha = vdupq_n_u32(0xFF000000u);
	unsigned i = 0;
	for (; i + 8 <= n; i += 8) {
		uint32x4_t a = vld1q_u32(src + i);
		uint32x4_t b = vld1q_u32(src + i + 4);
		vst1q_u32(dst + i, vorrq_u32(a, alpha));
		vst1q_u32(dst + i + 4, vorrq_u32(b, alpha));
	}
	for (; i < n; ++i) {
		dst[i] = src[i] | 0xFF000000u;
	}
}
#else
static inline void copyRowOpaque(uint32_t* dst, const uint32_t* src, unsigned n) {
	for (unsigned i = 0; i < n; ++i) {
		dst[i] = src[i] | 0xFF000000u;
	}
}
#endif

/* ======================================================================
 * GPU で GBA を描く（mGBA の GL レンダラー。OpenGL ES 3.0 以上）
 *   画面を描く部分だけを GPU に任せる。倍率を上げると、回転・拡大する背景やスプライトがなめらかになる。
 *   EGL の文脈（エミュレーションのスレッド）で切り替え、終わるときはソフトウェアに戻してから GL を片づける。
 * ====================================================================== */
#if defined(__ANDROID__) && defined(BUILD_GLES3)
#include <GLES3/gl3.h>
#include <mgba/internal/gba/renderers/gl.h>
static struct GBAVideoGLRenderer hwRen;
static struct GBAVideoRenderer* hwPrev = NULL;
static GLuint hwTex = 0;
static bool hwOn = false;
static int hwScale = 0;            /* 0 = 使わない、1〜4 = 倍率 */
static bool hwContextEs3 = false;
static atomic_bool hwReadbackWanted = false;
static bool hwWanted(void) { return hwScale > 0; }

static void hwEnable(void) {
	if (hwOn || hwScale <= 0 || !hwContextEs3 || !core || core->platform(core) != mPLATFORM_GBA || linkActive) {
		return;
	}
	struct GBA* gba = core->board;
	GBAVideoGLRendererCreate(&hwRen);
	glGenTextures(1, &hwTex);
	hwRen.outputTex = hwTex;
	hwRen.scale = hwScale;
	hwPrev = gba->video.renderer;
	GBAVideoAssociateRenderer(&gba->video, &hwRen.d);
	hwOn = true;
	LOGI("GBA を GPU で描きます（%d 倍）", hwScale);
}

static void hwDisable(void) {
	if (!hwOn) {
		return;
	}
	if (core && hwPrev) {
		struct GBA* gba = core->board;
		GBAVideoAssociateRenderer(&gba->video, hwPrev);
	}
	glDeleteTextures(1, &hwTex);
	hwTex = 0;
	hwOn = false;
	glPixelStorei(GL_UNPACK_ROW_LENGTH, 0);
	glPixelStorei(GL_PACK_ROW_LENGTH, 0);
	LOGI("GPU での描画をやめました");
}

/* GPU の絵を CPU 側（画面写真・録画用）に写す */
static void hwReadback(void) {
	if (!hwOn || !videoBuffer) {
		return;
	}
	size_t stride;
	const void* pixels;
	hwRen.d.getPixels(&hwRen.d, &stride, &pixels);
	const uint32_t* src = pixels;
	int s = hwRen.scale > 0 ? hwRen.scale : 1;
	for (unsigned y = 0; y < 160; ++y) {
		const uint32_t* row = src + (size_t) y * s * stride;
		for (unsigned x = 0; x < 240; ++x) {
			videoBuffer[y * MAX_W + x] = (color_t) (row[x * s] | 0xFF000000u);
		}
	}
	glBindFramebuffer(GL_FRAMEBUFFER, 0);
}

/* GL レンダラーが変えた状態を、画面に出す前に戻す */
static void hwRestoreState(void) {
	glBindFramebuffer(GL_FRAMEBUFFER, 0);
	glBindVertexArray(0);
	glDisable(GL_BLEND);
	glDisable(GL_DEPTH_TEST);
	glDisable(GL_STENCIL_TEST);
	glDisable(GL_SCISSOR_TEST);
	glPixelStorei(GL_UNPACK_ROW_LENGTH, 0);
}

/* GPU で描いた絵が、映っているはずなのに真っ黒のままなら（GL レンダラーと端末の相性）、ソフトウェアで描く。
 *   1 秒ごとに、画面の真ん中あたりの 5 点を読む。ゲームが画面を出している（強制ブランクでない・背景が出ている・
 *   色が入っている・暗転していない）のに 4 回続けて真っ黒なら、このゲームのあいだは GPU で描かない */
static unsigned hwBlackFrames = 0;
static int hwBlackRun = 0;
static atomic_int hwBlackFallbacks = 0;
static void hwBlackCheck(int sw, int sh) {
	if (!hwOn || !core || core->platform(core) != mPLATFORM_GBA || sw < 8 || sh < 8) return;
	if (++hwBlackFrames % 30 != 0) return; /* 0.5 秒ごと */
	struct GBA* gba = core->board;
	uint16_t dispcnt = gba->memory.io[0x000 >> 1];
	uint16_t bldcnt = gba->memory.io[0x050 >> 1];
	uint16_t bldy = gba->memory.io[0x054 >> 1];
	bool expectVisible = !(dispcnt & 0x0080) && (dispcnt & 0x1F00) && !(((bldcnt >> 6) & 3) == 3 && (bldy & 0x1F) >= 16);
	if (expectVisible) {
		bool anyColor = false;
		for (int i = 1; i < 256 && !anyColor; ++i) anyColor = (gba->video.palette[i] & 0x7FFF) != 0;
		expectVisible = anyColor;
	}
	if (!expectVisible) { hwBlackRun = 0; return; }
	static const float pts[5][2] = { { 0.5f, 0.5f }, { 0.35f, 0.4f }, { 0.65f, 0.4f }, { 0.35f, 0.6f }, { 0.65f, 0.6f } };
	bool black = true;
	for (int i = 0; i < 5 && black; ++i) {
		uint8_t px[4] = { 0, 0, 0, 0 };
		glReadPixels((GLint) (sw * pts[i][0]), (GLint) (sh * pts[i][1]), 1, 1, GL_RGBA, GL_UNSIGNED_BYTE, px);
		if (px[0] > 8 || px[1] > 8 || px[2] > 8) black = false;
	}
	if (!black) { hwBlackRun = 0; return; }
	if (++hwBlackRun < 3) return; /* 1.5 秒続けて真っ黒 */
	hwBlackRun = 0;
	atomic_fetch_add(&hwBlackFallbacks, 1);
	LOGI("GPU で描いた絵が真っ黒のままなので、ソフトウェアで描きます（この端末とは相性が悪いようです）");
	hwDisable();
	hwScale = 0; /* このゲームのあいだは戻さない */
}

static bool hwActive(void) { return hwOn; }
static GLuint hwTexture(void) { return hwTex; }
static int hwTexScale(void) { return hwRen.scale > 0 ? hwRen.scale : 1; }
#else
static bool hwWanted(void) { return false; }
static void hwEnable(void) {}
static void hwDisable(void) {}
static void hwReadback(void) {}
static bool hwActive(void) { return false; }
static void hwBlackCheck(int sw, int sh) { (void) sw; (void) sh; }
#endif

/* ======================================================================
 * 設定（android.* のうち、この弾で増えたもの）
 * ====================================================================== */
static bool perfParse(const char* k, const char* v) {
	if (!strcmp(k, "lateLatch")) atomic_store(&latchEnabled, atoi(v) != 0);
	else if (!strcmp(k, "autoRunAhead")) autoAheadMode = atoi(v);
	else if (!strcmp(k, "autoRunAheadLimit")) autoAheadLimit = atoi(v);
	else if (!strcmp(k, "frameDelayAuto")) frameDelayAuto = atoi(v) != 0;
	else if (!strcmp(k, "rewindSeconds")) {
		int sec = atoi(v);
		rewindCapacity = (sec < 5 ? 5 : sec > 300 ? 300 : sec) * 30;
	}
#if defined(__ANDROID__) && defined(BUILD_GLES3)
	else if (!strcmp(k, "hwScale")) hwScale = atoi(v);
#endif
#ifdef __ANDROID__
	else if (!strcmp(k, "frameRateAlways")) frameRateAlways = atoi(v) != 0;
#endif
	else return false;
	return true;
}

static void perfReset(void) {
	autoAheadLastLag = -1;
	rewindCapacity = 900;
	atomic_store(&latchEnabled, true);
	autoAheadMode = 0;
	autoAheadLimit = 2;
	frameDelayAuto = false;
#if defined(__ANDROID__) && defined(BUILD_GLES3)
	hwScale = 0;
#endif
#ifdef __ANDROID__
	frameRateAlways = false;
#endif
	fdPos = fdFilled = 0;
	fdLastFrame = 0;
	atomic_store(&fdAutoMs, 0);
	latchAdded = false;
	probeReset();
}

static void perfUnload(void) {
	probeFree();
	latchAdded = false;
}

JNIEXPORT jint JNICALL JNI_FN(getLagFrames)(JNIEnv* env, jclass clazz) {
	(void) env;
	(void) clazz;
	return atomic_load(&lagFrames);
}

/* 自動で決めたランアヘッド（-1 = 測っている途中） */
JNIEXPORT jint JNICALL JNI_FN(getAutoRunAhead)(JNIEnv* env, jclass clazz) {
	(void) env;
	(void) clazz;
	return autoAheadMode ? atomic_load(&autoAheadResult) : -2;
}

JNIEXPORT jint JNICALL JNI_FN(getAutoFrameDelay)(JNIEnv* env, jclass clazz) {
	(void) env;
	(void) clazz;
	return frameDelayAuto ? atomic_load(&fdAutoMs) : -1;
}

#endif
