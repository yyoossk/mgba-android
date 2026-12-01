/*
 * mGBA for Android - ネイティブ部
 * mGBA 本体（external/mgba）を使って GBA / GB / GBC を動かす。
 *   映像 : ANativeWindow に直接書き込み（拡大は Android の合成に任せる）
 *   音声 : AAudio（48kHz ステレオ）
 *   進行 : 専用スレッドで 1 フレームずつ実行し、実時間に合わせて待つ
 */
#include <jni.h>
#include <pthread.h>
#include <stdatomic.h>
#include <stdbool.h>
#include <stdint.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>
#include <time.h>
#include <unistd.h>
#include <fcntl.h>
#include <sys/resource.h>
#include <sys/syscall.h>

#ifdef __ANDROID__
#include <android/log.h>
#include <android/native_window.h>
#include <android/native_window_jni.h>
#include <aaudio/AAudio.h>
#include <EGL/egl.h>
#include <GLES2/gl2.h>
#define LOGI(...) __android_log_print(ANDROID_LOG_INFO, "mGBA", __VA_ARGS__)
#define LOGE(...) __android_log_print(ANDROID_LOG_ERROR, "mGBA", __VA_ARGS__)
#else
#define LOGI(...) (fprintf(stderr, __VA_ARGS__), fputc('\n', stderr))
#define LOGE(...) (fprintf(stderr, __VA_ARGS__), fputc('\n', stderr))
#endif

#include <mgba/core/core.h>
#include <mgba/core/config.h>
#include <mgba/core/blip_buf.h>
#include <mgba/core/log.h>
#include <mgba/core/serialize.h>
#include <mgba-util/vfs.h>

#define SAMPLE_RATE 48000
#define MAX_W 256
#define MAX_H 224
#define RING_FRAMES 8192 /* ステレオ 1 組 = 1 フレーム */
#define AUDIO_SYNC_FRAMES 2400 /* 音がこれだけたまっていたら次のフレームを待つ（約 50ms） */
#define AUDIO_PREFILL_FRAMES 1600 /* 音が途切れたら、これだけたまるまで無音で待ってから鳴らす */
#define AUDIO_MAX_FRAMES 6000 /* これ以上たまったら古い分を捨てる（遅延防止） */

/* ---------- 状態 ---------- */
static struct mCore* core = NULL;
static color_t* videoBuffer = NULL;
static unsigned vidW = 240, vidH = 160;

static pthread_t emuThread;
static bool threadStarted = false;
static pthread_mutex_t coreLock = PTHREAD_MUTEX_INITIALIZER;
static pthread_mutex_t stateLock = PTHREAD_MUTEX_INITIALIZER;
static pthread_cond_t stateCond = PTHREAD_COND_INITIALIZER;
static atomic_bool running = false;
static atomic_bool paused = true;
static atomic_uint keys = 0;
static atomic_int fastForward = 0; /* 0 = 通常、2〜8 = 倍速 */
static atomic_bool audioOn = true;

#ifdef __ANDROID__
/* 画面（Surface）の受け渡し。GL を使うのはエミュレーションのスレッドだけ */
static pthread_mutex_t winLock = PTHREAD_MUTEX_INITIALIZER;
static pthread_cond_t winCond = PTHREAD_COND_INITIALIZER;
static ANativeWindow* window = NULL;        /* 今使っている画面 */
static ANativeWindow* pendingWindow = NULL; /* 差し替え待ちの画面 */
#endif
static atomic_bool windowPending = false;
static atomic_int filterMode = 1;  /* 0 = ドット、1 = くっきり、2 = なめらか */
static atomic_bool powerSave = false; /* 省電力：画面の更新を半分にする */

/* ---------- 音声リングバッファ（1 生産者 / 1 消費者） ---------- */
static int16_t ring[RING_FRAMES * 2];
static atomic_uint ringRead = 0, ringWrite = 0;
static atomic_bool audioBuffering = true; /* 途切れたあと、たまるのを待っている */
static atomic_bool audioReady = false; /* 音声出力が動いている */
static atomic_uint clearCount = 0; /* 一時停止の解除・ステートロードなどで音を捨てた回数 */

static unsigned ringAvail(void) {
	return atomic_load(&ringWrite) - atomic_load(&ringRead);
}

static void ringPush(const int16_t* samples, unsigned frames) {
	unsigned w = atomic_load(&ringWrite);
	unsigned r = atomic_load(&ringRead);
	unsigned space = RING_FRAMES - (w - r);
	if (frames > space) {
		frames = space; /* あふれた分は捨てる */
	}
	for (unsigned i = 0; i < frames; ++i) {
		unsigned idx = (w + i) % RING_FRAMES;
		ring[idx * 2] = samples[i * 2];
		ring[idx * 2 + 1] = samples[i * 2 + 1];
	}
	atomic_store(&ringWrite, w + frames);
}

static unsigned ringPop(int16_t* out, unsigned frames) {
	unsigned r = atomic_load(&ringRead);
	unsigned w = atomic_load(&ringWrite);
	unsigned avail = w - r;
	if (frames > avail) {
		frames = avail;
	}
	for (unsigned i = 0; i < frames; ++i) {
		unsigned idx = (r + i) % RING_FRAMES;
		out[i * 2] = ring[idx * 2];
		out[i * 2 + 1] = ring[idx * 2 + 1];
	}
	atomic_store(&ringRead, r + frames);
	return frames;
}

static void ringClear(void) {
	atomic_store(&ringRead, atomic_load(&ringWrite));
	atomic_store(&audioBuffering, true);
	atomic_fetch_add(&clearCount, 1);
}

/* ---------- AAudio ---------- */
#ifdef __ANDROID__
static AAudioStream* audioStream = NULL;

static aaudio_data_callback_result_t audioCallback(AAudioStream* stream, void* user, void* data, int32_t numFrames) {
	(void) stream;
	(void) user;
	int16_t* out = data;
	unsigned got = 0;
	if (atomic_load(&audioOn) && !atomic_load(&paused) && !atomic_load(&fastForward)) {
		if (atomic_load(&audioBuffering)) {
			/* 途切れた直後は少したまるまで待つ（ブツ切れの連続を防ぐ） */
			if (ringAvail() >= AUDIO_PREFILL_FRAMES) {
				atomic_store(&audioBuffering, false);
			}
		}
		if (!atomic_load(&audioBuffering)) {
			got = ringPop(out, (unsigned) numFrames);
			if (got < (unsigned) numFrames) {
				atomic_store(&audioBuffering, true);
			}
		}
	}
	if (got < (unsigned) numFrames) {
		memset(out + got * 2, 0, (numFrames - got) * 2 * sizeof(int16_t));
	}
	return AAUDIO_CALLBACK_RESULT_CONTINUE;
}

static void audioErrorCallback(AAudioStream* stream, void* user, aaudio_result_t error);

static void audioOpen(void) {
	AAudioStreamBuilder* builder;
	if (AAudio_createStreamBuilder(&builder) != AAUDIO_OK) {
		LOGE("AAudio builder failed");
		return;
	}
	AAudioStreamBuilder_setFormat(builder, AAUDIO_FORMAT_PCM_I16);
	AAudioStreamBuilder_setChannelCount(builder, 2);
	AAudioStreamBuilder_setSampleRate(builder, SAMPLE_RATE);
	AAudioStreamBuilder_setPerformanceMode(builder, AAUDIO_PERFORMANCE_MODE_LOW_LATENCY);
	AAudioStreamBuilder_setSharingMode(builder, AAUDIO_SHARING_MODE_SHARED);
	AAudioStreamBuilder_setDataCallback(builder, audioCallback, NULL);
	AAudioStreamBuilder_setErrorCallback(builder, audioErrorCallback, NULL);
	if (AAudioStreamBuilder_openStream(builder, &audioStream) != AAUDIO_OK) {
		LOGE("AAudio open failed");
		audioStream = NULL;
	} else {
		AAudioStream_requestStart(audioStream);
		atomic_store(&audioReady, true);
	}
	AAudioStreamBuilder_delete(builder);
}

static void audioClose(void) {
	atomic_store(&audioReady, false);
	if (audioStream) {
		AAudioStream_requestStop(audioStream);
		AAudioStream_close(audioStream);
		audioStream = NULL;
	}
}

/* 一時停止中・音を消しているときは音声出力自体を止める（電池の節約） */
static void audioUpdateRunning(void) {
	if (!audioStream) {
		return;
	}
	bool want = !atomic_load(&paused) && atomic_load(&audioOn);
	aaudio_stream_state_t st = AAudioStream_getState(audioStream);
	bool isRunning = st == AAUDIO_STREAM_STATE_STARTED || st == AAUDIO_STREAM_STATE_STARTING;
	if (want && !isRunning) {
		AAudioStream_requestStart(audioStream);
	} else if (!want && isRunning) {
		AAudioStream_requestPause(audioStream);
	}
}

static void* audioRestart(void* arg) {
	(void) arg;
	audioClose();
	audioOpen();
	return NULL;
}

/* イヤホンを抜いた等で切断されたら開き直す（コールバック内では閉じられないので別スレッドで） */
static void audioErrorCallback(AAudioStream* stream, void* user, aaudio_result_t error) {
	(void) stream;
	(void) user;
	if (error == AAUDIO_ERROR_DISCONNECTED) {
		pthread_t t;
		if (pthread_create(&t, NULL, audioRestart, NULL) == 0) {
			pthread_detach(t);
		}
	}
}
#else
static void audioOpen(void) {}
static void audioClose(void) {}
static void audioUpdateRunning(void) {}
#endif

/* ---------- ログ ---------- */
static void logCallback(struct mLogger* logger, int category, enum mLogLevel level, const char* format, va_list args) {
	(void) logger;
	if (!(level & (mLOG_FATAL | mLOG_ERROR | mLOG_WARN))) {
		return;
	}
	char buf[512];
	vsnprintf(buf, sizeof(buf), format, args);
	LOGI("[%s] %s", mLogCategoryName(category), buf);
}
static struct mLogger logger = { .log = logCallback, .filter = NULL };

/* ---------- 映像（OpenGL ES 2） ---------- */
#ifdef __ANDROID__
#define TEX_W 256
#define TEX_H 256
static EGLDisplay eglDpy = EGL_NO_DISPLAY;
static EGLConfig eglCfg;
static EGLContext eglCtx = EGL_NO_CONTEXT;
static EGLSurface eglSurf = EGL_NO_SURFACE;
static GLuint glProg = 0, glTex = 0, glVbo = 0;
static GLint locPos, locUv, locTex, locTexSize, locScale, locSharp, locMaxUv;
static int glFilter = -1;

static const char* VERT_SRC =
	"attribute vec2 aPos;\n"
	"attribute vec2 aUv;\n"
	"varying vec2 vUv;\n"
	"void main() { vUv = aUv; gl_Position = vec4(aPos, 0.0, 1.0); }\n";

/* くっきり（sharp bilinear）：整数倍まではドットのまま拡大し、端数の部分だけなめらかにつなぐ */
static const char* FRAG_SRC =
	"#ifdef GL_FRAGMENT_PRECISION_HIGH\n"
	"precision highp float;\n"
	"#else\n"
	"precision mediump float;\n"
	"#endif\n"
	"uniform sampler2D uTex;\n"
	"uniform vec2 uTexSize;\n"
	"uniform vec2 uScale;\n"
	"uniform float uSharp;\n"
	"uniform vec2 uMaxUv;\n"
	"varying vec2 vUv;\n"
	"void main() {\n"
	"  vec2 uv = vUv;\n"
	"  if (uSharp > 0.5) {\n"
	"    vec2 texel = vUv * uTexSize;\n"
	"    vec2 base = floor(texel);\n"
	"    vec2 cd = fract(texel) - 0.5;\n"
	"    vec2 rr = 0.5 - 0.5 / uScale;\n"
	"    vec2 f = (cd - clamp(cd, -rr, rr)) * uScale + 0.5;\n"
	"    uv = (base + f) / uTexSize;\n"
	"  }\n"
	"  uv = clamp(uv, 0.5 / uTexSize, uMaxUv);\n"
	"  gl_FragColor = vec4(texture2D(uTex, uv).rgb, 1.0);\n"
	"}\n";

static GLuint compileShader(GLenum type, const char* src) {
	GLuint sh = glCreateShader(type);
	glShaderSource(sh, 1, &src, NULL);
	glCompileShader(sh);
	GLint ok = 0;
	glGetShaderiv(sh, GL_COMPILE_STATUS, &ok);
	if (!ok) {
		char log[512];
		glGetShaderInfoLog(sh, sizeof(log), NULL, log);
		LOGE("shader: %s", log);
	}
	return sh;
}

static bool glCreateObjects(void) {
	GLuint vs = compileShader(GL_VERTEX_SHADER, VERT_SRC);
	GLuint fs = compileShader(GL_FRAGMENT_SHADER, FRAG_SRC);
	glProg = glCreateProgram();
	glAttachShader(glProg, vs);
	glAttachShader(glProg, fs);
	glLinkProgram(glProg);
	glDeleteShader(vs);
	glDeleteShader(fs);
	GLint ok = 0;
	glGetProgramiv(glProg, GL_LINK_STATUS, &ok);
	if (!ok) {
		LOGE("GL program link failed");
		return false;
	}
	locPos = glGetAttribLocation(glProg, "aPos");
	locUv = glGetAttribLocation(glProg, "aUv");
	locTex = glGetUniformLocation(glProg, "uTex");
	locTexSize = glGetUniformLocation(glProg, "uTexSize");
	locScale = glGetUniformLocation(glProg, "uScale");
	locSharp = glGetUniformLocation(glProg, "uSharp");
	locMaxUv = glGetUniformLocation(glProg, "uMaxUv");

	glGenTextures(1, &glTex);
	glBindTexture(GL_TEXTURE_2D, glTex);
	void* black = calloc(TEX_W * TEX_H, 4);
	glTexImage2D(GL_TEXTURE_2D, 0, GL_RGBA, TEX_W, TEX_H, 0, GL_RGBA, GL_UNSIGNED_BYTE, black);
	free(black);
	glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_WRAP_S, GL_CLAMP_TO_EDGE);
	glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_WRAP_T, GL_CLAMP_TO_EDGE);
	glFilter = -1;

	glGenBuffers(1, &glVbo);
	return true;
}

static void glReleaseSurface(void) {
	if (eglDpy == EGL_NO_DISPLAY) {
		return;
	}
	eglMakeCurrent(eglDpy, EGL_NO_SURFACE, EGL_NO_SURFACE, EGL_NO_CONTEXT);
	if (eglSurf != EGL_NO_SURFACE) {
		eglDestroySurface(eglDpy, eglSurf);
		eglSurf = EGL_NO_SURFACE;
	}
}

static void glShutdown(void) {
	glReleaseSurface();
	if (eglDpy == EGL_NO_DISPLAY) {
		return;
	}
	if (eglCtx != EGL_NO_CONTEXT) {
		eglDestroyContext(eglDpy, eglCtx); /* テクスチャなども一緒に消える */
		eglCtx = EGL_NO_CONTEXT;
	}
	glProg = glTex = glVbo = 0;
	eglTerminate(eglDpy);
	eglDpy = EGL_NO_DISPLAY;
}

static bool glAttach(ANativeWindow* win) {
	if (eglDpy == EGL_NO_DISPLAY) {
		eglDpy = eglGetDisplay(EGL_DEFAULT_DISPLAY);
		if (eglDpy == EGL_NO_DISPLAY || !eglInitialize(eglDpy, NULL, NULL)) {
			LOGE("eglInitialize failed");
			eglDpy = EGL_NO_DISPLAY;
			return false;
		}
		const EGLint cfgAttr[] = {
			EGL_RENDERABLE_TYPE, EGL_OPENGL_ES2_BIT,
			EGL_SURFACE_TYPE, EGL_WINDOW_BIT,
			EGL_RED_SIZE, 8, EGL_GREEN_SIZE, 8, EGL_BLUE_SIZE, 8,
			EGL_NONE
		};
		EGLint n = 0;
		if (!eglChooseConfig(eglDpy, cfgAttr, &eglCfg, 1, &n) || n < 1) {
			LOGE("eglChooseConfig failed");
			glShutdown();
			return false;
		}
	}
	if (eglCtx == EGL_NO_CONTEXT) {
		const EGLint ctxAttr[] = { EGL_CONTEXT_CLIENT_VERSION, 2, EGL_NONE };
		eglCtx = eglCreateContext(eglDpy, eglCfg, EGL_NO_CONTEXT, ctxAttr);
		if (eglCtx == EGL_NO_CONTEXT) {
			LOGE("eglCreateContext failed");
			return false;
		}
	}
	eglSurf = eglCreateWindowSurface(eglDpy, eglCfg, win, NULL);
	if (eglSurf == EGL_NO_SURFACE) {
		LOGE("eglCreateWindowSurface failed");
		return false;
	}
	if (!eglMakeCurrent(eglDpy, eglSurf, eglSurf, eglCtx)) {
		LOGE("eglMakeCurrent failed");
		glReleaseSurface();
		return false;
	}
	eglSwapInterval(eglDpy, 0); /* 画面の更新待ちで止まらない（速さは音に合わせて決める） */
	if (!glProg && !glCreateObjects()) {
		return false;
	}
	return true;
}

static void presentFrame(void) {
	if (eglSurf == EGL_NO_SURFACE || !videoBuffer) {
		return;
	}
	EGLint sw = 0, sh = 0;
	eglQuerySurface(eglDpy, eglSurf, EGL_WIDTH, &sw);
	eglQuerySurface(eglDpy, eglSurf, EGL_HEIGHT, &sh);
	if (sw <= 0 || sh <= 0) {
		return;
	}
	glViewport(0, 0, sw, sh);
	glUseProgram(glProg);
	glActiveTexture(GL_TEXTURE0);
	glBindTexture(GL_TEXTURE_2D, glTex);

	int mode = atomic_load(&filterMode);
	if (mode != glFilter) {
		GLint f = mode == 0 ? GL_NEAREST : GL_LINEAR;
		glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_MIN_FILTER, f);
		glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_MAG_FILTER, f);
		glFilter = mode;
	}
	glPixelStorei(GL_UNPACK_ALIGNMENT, 4);
	glTexSubImage2D(GL_TEXTURE_2D, 0, 0, 0, MAX_W, (GLsizei) vidH, GL_RGBA, GL_UNSIGNED_BYTE, videoBuffer);

	float u = (float) vidW / TEX_W;
	float v = (float) vidH / TEX_H;
	const float quad[] = {
		-1.f, 1.f, 0.f, 0.f,
		1.f, 1.f, u, 0.f,
		-1.f, -1.f, 0.f, v,
		1.f, -1.f, u, v,
	};
	glBindBuffer(GL_ARRAY_BUFFER, glVbo);
	glBufferData(GL_ARRAY_BUFFER, sizeof(quad), quad, GL_STREAM_DRAW);
	glEnableVertexAttribArray((GLuint) locPos);
	glVertexAttribPointer((GLuint) locPos, 2, GL_FLOAT, GL_FALSE, 4 * sizeof(float), (const void*) 0);
	glEnableVertexAttribArray((GLuint) locUv);
	glVertexAttribPointer((GLuint) locUv, 2, GL_FLOAT, GL_FALSE, 4 * sizeof(float), (const void*) (2 * sizeof(float)));

	float sx = (float) (sw / (int) vidW);
	float sy = (float) (sh / (int) vidH);
	glUniform1i(locTex, 0);
	glUniform2f(locTexSize, (float) TEX_W, (float) TEX_H);
	glUniform2f(locScale, sx < 1.f ? 1.f : sx, sy < 1.f ? 1.f : sy);
	glUniform1f(locSharp, mode == 1 ? 1.f : 0.f);
	glUniform2f(locMaxUv, ((float) vidW - 0.5f) / TEX_W, ((float) vidH - 0.5f) / TEX_H);

	glDrawArrays(GL_TRIANGLE_STRIP, 0, 4);
	eglSwapBuffers(eglDpy, eglSurf);
}

/* 画面の差し替えを受け取る（エミュレーションのスレッドで呼ぶ） */
static void applyPendingWindow(void) {
	if (!atomic_load(&windowPending)) {
		return;
	}
	pthread_mutex_lock(&winLock);
	glReleaseSurface();
	if (window) {
		ANativeWindow_release(window);
	}
	window = pendingWindow;
	pendingWindow = NULL;
	if (window && glAttach(window)) {
		presentFrame(); /* 一時停止中でも最後の画面を出す */
	}
	atomic_store(&windowPending, false);
	pthread_cond_broadcast(&winCond);
	pthread_mutex_unlock(&winLock);
}

static void glThreadStart(void) {
	pthread_mutex_lock(&winLock);
	if (window && !atomic_load(&windowPending)) {
		glAttach(window);
	}
	pthread_mutex_unlock(&winLock);
	applyPendingWindow();
}
#else
static void presentFrame(void) {}
static void applyPendingWindow(void) {}
static void glThreadStart(void) {}
static void glShutdown(void) {}
#endif

/* ---------- 1 フレーム実行 ---------- */
static int16_t audioScratch[0x4000 * 2];

static void runOneFrame(bool keepAudio) {
	core->setKeys(core, atomic_load(&keys));
	core->runFrame(core);

	blip_t* left = core->getAudioChannel(core, 0);
	blip_t* right = core->getAudioChannel(core, 1);
	int avail = blip_samples_avail(left);
	while (avail > 0) {
		int n = avail > 0x4000 ? 0x4000 : avail;
		int got = blip_read_samples(left, audioScratch, n, true);
		blip_read_samples(right, audioScratch + 1, n, true);
		if (keepAudio && got > 0) {
			ringPush(audioScratch, (unsigned) got);
		}
		avail -= n;
		if (got <= 0) {
			break;
		}
	}
	/* たまりすぎたら古い音を捨てて遅延を抑える（ふだんは起きない） */
	unsigned queued = ringAvail();
	if (queued > AUDIO_MAX_FRAMES) {
		atomic_fetch_add(&ringRead, queued - AUDIO_SYNC_FRAMES);
	}

	unsigned w, h;
	core->desiredVideoDimensions(core, &w, &h);
	if (w && h && w <= MAX_W && h <= MAX_H) {
		vidW = w;
		vidH = h;
	}
}

static int64_t nowNs(void) {
	struct timespec ts;
	clock_gettime(CLOCK_MONOTONIC, &ts);
	return (int64_t) ts.tv_sec * 1000000000LL + ts.tv_nsec;
}

static void sleepUntil(int64_t target) {
	struct timespec ts = { .tv_sec = target / 1000000000LL, .tv_nsec = target % 1000000000LL };
	while (clock_nanosleep(CLOCK_MONOTONIC, TIMER_ABSTIME, &ts, NULL) != 0) {
	}
}

/*
 * 自動フレームスキップ：端末の処理が追いつかず音のたまりが減ってきたら、
 * 絵を描く回数を減らして（ゲームの進み方はそのまま）音と速度を保つ。
 * 速い端末では一度も働かない。
 */
static int autoSkip = 0;
static int autoSkipHold = 0;
static int framesSinceClear = 0;
static unsigned lastClearCount = 0;

static void setFrameskip(int skip) {
	if (skip == autoSkip) {
		return;
	}
	autoSkip = skip;
	mCoreConfigSetIntValue(&core->config, "frameskip", skip);
	core->reloadConfigOption(core, "frameskip", NULL);
}

static void updateAutoFrameskip(void) {
	unsigned cc = atomic_load(&clearCount);
	if (cc != lastClearCount) {
		lastClearCount = cc;
		framesSinceClear = 0;
	}
	if (framesSinceClear < 120) { /* 再開直後は音がたまっていないので判断しない */
		++framesSinceClear;
		return;
	}
	if (autoSkipHold > 0) {
		--autoSkipHold;
		return;
	}
	unsigned queued = ringAvail();
	int floorSkip = atomic_load(&powerSave) ? 1 : 0;
	int want = autoSkip < floorSkip ? floorSkip : autoSkip;
	bool behind = queued < 1200 || atomic_load(&audioBuffering); /* 音が途切れた＝追いついていない */
	if (behind && autoSkip < 2) {
		want = autoSkip + 1;
	} else if (!behind && queued > 2000 && autoSkip > floorSkip) {
		want = autoSkip - 1;
	}
	if (want != autoSkip) {
		setFrameskip(want);
		autoSkipHold = 60;
	} else if (autoSkip < floorSkip) {
		setFrameskip(floorSkip);
	}
}

static void* emuMain(void* arg) {
	(void) arg;
	/* エミュレーションのスレッドを優先させる（画面のカクつき・音の途切れを減らす）。失敗しても続行 */
	setpriority(PRIO_PROCESS, (id_t) syscall(SYS_gettid), -8);
	glThreadStart();
	int64_t next = nowNs();
	unsigned shown = 0;
	while (atomic_load(&running)) {
		pthread_mutex_lock(&stateLock);
		while (atomic_load(&paused) && atomic_load(&running)) {
			if (atomic_load(&windowPending)) {
				pthread_mutex_unlock(&stateLock);
				applyPendingWindow();
				pthread_mutex_lock(&stateLock);
				continue;
			}
			pthread_cond_wait(&stateCond, &stateLock);
			next = nowNs();
		}
		pthread_mutex_unlock(&stateLock);
		applyPendingWindow();
		if (!atomic_load(&running)) {
			break;
		}

		pthread_mutex_lock(&coreLock);
		int64_t period = (int64_t) ((double) core->frameCycles(core) * 1e9 / (double) core->frequency(core));
		int ff = atomic_load(&fastForward);
		if (ff > 1) {
			/* 倍速：ff フレーム進めて最後の 1 枚だけ描く */
			for (int i = 0; i < ff; ++i) {
				runOneFrame(false);
			}
		} else {
			runOneFrame(atomic_load(&audioOn));
		}
		pthread_mutex_unlock(&coreLock);

		/* フレームスキップ中は描いていないフレームを画面に送らない（電池の節約） */
		if (autoSkip == 0 || ff > 1 || (shown++ % (unsigned) (autoSkip + 1)) == 0) {
			presentFrame();
		}

		if (ff <= 1 && atomic_load(&audioOn) && atomic_load(&audioReady)) {
			pthread_mutex_lock(&coreLock);
			updateAutoFrameskip();
			pthread_mutex_unlock(&coreLock);
			/*
			 * 音に合わせて進める：音の出力が実際に再生した分だけ次のフレームを作る。
			 * 時計で進めると、音の出力とわずかにずれて途切れ（プチプチ）が出るため。
			 * 音の出力が止まっていても固まらないよう、待つのは 3 フレーム分まで。
			 */
			int64_t limit = nowNs() + period * 3;
			while (ringAvail() > AUDIO_SYNC_FRAMES && atomic_load(&running) && !atomic_load(&paused) && nowNs() < limit) {
				struct timespec ts = { 0, 1000000 };
				nanosleep(&ts, NULL);
			}
			next = nowNs();
		} else {
			if (ff <= 1) {
				pthread_mutex_lock(&coreLock);
				setFrameskip(atomic_load(&powerSave) ? 1 : 0); /* 音なしのときは省電力の分だけ */
				pthread_mutex_unlock(&coreLock);
			}
			next += period;
			int64_t now = nowNs();
			if (next < now - period * 4) {
				next = now; /* 大きく遅れたら追いつこうとせず仕切り直す */
			} else if (next > now) {
				sleepUntil(next);
			}
		}
	}
	glShutdown();
	return NULL;
}

/* ---------- 内部ヘルパー ---------- */
static void stopThread(void) {
	if (!threadStarted) {
		return;
	}
	pthread_mutex_lock(&stateLock);
	atomic_store(&running, false);
	pthread_cond_broadcast(&stateCond);
	pthread_mutex_unlock(&stateLock);
	pthread_join(emuThread, NULL);
	threadStarted = false;
}

static void unloadCore(void) {
	stopThread();
	audioClose();
	if (core) {
		core->unloadROM(core); /* セーブデータはここで書き出される */
		mCoreConfigDeinit(&core->config);
		core->deinit(core);
		core = NULL;
	}
	free(videoBuffer);
	videoBuffer = NULL;
	ringClear();
}

static char* dupString(JNIEnv* env, jstring s) {
	if (!s) {
		return NULL;
	}
	const char* c = (*env)->GetStringUTFChars(env, s, NULL);
	char* r = strdup(c);
	(*env)->ReleaseStringUTFChars(env, s, c);
	return r;
}

/* ---------- JNI ---------- */
#define JNI_FN(name) Java_com_mgba_emulator_NativeLib_##name

JNIEXPORT jboolean JNICALL JNI_FN(loadGame)(JNIEnv* env, jclass clazz, jstring jRom, jstring jSave, jstring jBios, jstring jPatch) {
	(void) clazz;
	unloadCore();
	mLogSetDefaultLogger(&logger);

	char* romPath = dupString(env, jRom);
	char* savePath = dupString(env, jSave);
	char* biosPath = dupString(env, jBios);
	char* patchPath = dupString(env, jPatch);
	bool ok = false;

	core = mCoreFind(romPath);
	if (!core) {
		LOGE("対応していない ROM: %s", romPath);
		goto done;
	}
	if (!core->init(core)) {
		LOGE("core init failed");
		core = NULL;
		goto done;
	}
	mCoreInitConfig(core, NULL);
	struct mCoreOptions opts = {
		.useBios = true,
		.skipBios = true,
		.volume = 0x100,
		.sampleRate = SAMPLE_RATE,
		.audioBuffers = 0x4000,
	};
	mCoreConfigLoadDefaults(&core->config, &opts);
	mCoreConfigSetDefaultValue(&core->config, "idleOptimization", "detect");
	mCoreLoadForeignConfig(core, &core->config);

	videoBuffer = calloc(MAX_W * MAX_H, sizeof(color_t));
	core->setVideoBuffer(core, videoBuffer, MAX_W);
	core->setAudioBufferSize(core, 0x4000);
	blip_set_rates(core->getAudioChannel(core, 0), core->frequency(core), SAMPLE_RATE);
	blip_set_rates(core->getAudioChannel(core, 1), core->frequency(core), SAMPLE_RATE);

	struct VFile* rom = VFileOpen(romPath, O_RDONLY);
	if (!rom || !core->loadROM(core, rom)) {
		LOGE("ROM 読み込み失敗: %s", romPath);
		if (rom) {
			rom->close(rom);
		}
		mCoreConfigDeinit(&core->config);
		core->deinit(core);
		core = NULL;
		goto done;
	}
	if (patchPath && patchPath[0]) {
		struct VFile* patch = VFileOpen(patchPath, O_RDONLY);
		if (patch) {
			if (!core->loadPatch(core, patch)) {
				LOGE("パッチを当てられませんでした: %s", patchPath);
			}
			patch->close(patch);
		}
	}
	if (savePath && savePath[0]) {
		struct VFile* save = VFileOpen(savePath, O_CREAT | O_RDWR);
		if (save) {
			core->loadSave(core, save);
		}
	}
	if (biosPath && biosPath[0] && access(biosPath, R_OK) == 0) {
		struct VFile* bios = VFileOpen(biosPath, O_RDONLY);
		if (bios) {
			core->loadBIOS(core, bios, 0);
		}
	}
	core->reset(core);
	core->desiredVideoDimensions(core, &vidW, &vidH);
	autoSkip = 0;
	autoSkipHold = 0;
	framesSinceClear = 0;

	ringClear();
	audioOpen();
	atomic_store(&paused, true);
	atomic_store(&running, true);
	if (pthread_create(&emuThread, NULL, emuMain, NULL) == 0) {
		threadStarted = true;
		ok = true;
	} else {
		atomic_store(&running, false);
	}

done:
	free(romPath);
	free(savePath);
	free(biosPath);
	free(patchPath);
	return ok;
}

JNIEXPORT void JNICALL JNI_FN(unloadGame)(JNIEnv* env, jclass clazz) {
	(void) env;
	(void) clazz;
	unloadCore();
}

JNIEXPORT void JNICALL JNI_FN(setPaused)(JNIEnv* env, jclass clazz, jboolean p) {
	(void) env;
	(void) clazz;
	pthread_mutex_lock(&stateLock);
	atomic_store(&paused, p ? true : false);
	if (!p) {
		ringClear();
	}
	pthread_cond_broadcast(&stateCond);
	pthread_mutex_unlock(&stateLock);
	audioUpdateRunning();
}

JNIEXPORT void JNICALL JNI_FN(setKeys)(JNIEnv* env, jclass clazz, jint k) {
	(void) env;
	(void) clazz;
	atomic_store(&keys, (unsigned) k);
}

JNIEXPORT void JNICALL JNI_FN(setFastForward)(JNIEnv* env, jclass clazz, jint speed) {
	(void) env;
	(void) clazz;
	if (speed < 2) {
		speed = 0;
	}
	if (speed > 8) {
		speed = 8;
	}
	atomic_store(&fastForward, speed);
	if (!speed) {
		ringClear();
	}
}

JNIEXPORT void JNICALL JNI_FN(setAudioEnabled)(JNIEnv* env, jclass clazz, jboolean on) {
	(void) env;
	(void) clazz;
	atomic_store(&audioOn, on ? true : false);
	ringClear();
	audioUpdateRunning();
}

JNIEXPORT void JNICALL JNI_FN(setFilterMode)(JNIEnv* env, jclass clazz, jint mode) {
	(void) env;
	(void) clazz;
	atomic_store(&filterMode, mode < 0 || mode > 2 ? 1 : mode);
}

JNIEXPORT void JNICALL JNI_FN(setPowerSave)(JNIEnv* env, jclass clazz, jboolean on) {
	(void) env;
	(void) clazz;
	atomic_store(&powerSave, on ? true : false);
}

JNIEXPORT void JNICALL JNI_FN(reset)(JNIEnv* env, jclass clazz) {
	(void) env;
	(void) clazz;
	pthread_mutex_lock(&coreLock);
	if (core) {
		core->reset(core);
	}
	pthread_mutex_unlock(&coreLock);
}

JNIEXPORT jboolean JNICALL JNI_FN(saveState)(JNIEnv* env, jclass clazz, jstring jPath) {
	(void) clazz;
	char* path = dupString(env, jPath);
	bool ok = false;
	pthread_mutex_lock(&coreLock);
	if (core && path) {
		struct VFile* vf = VFileOpen(path, O_CREAT | O_TRUNC | O_RDWR);
		if (vf) {
			ok = mCoreSaveStateNamed(core, vf, SAVESTATE_RTC | SAVESTATE_METADATA);
			vf->close(vf);
		}
	}
	pthread_mutex_unlock(&coreLock);
	free(path);
	return ok;
}

JNIEXPORT jboolean JNICALL JNI_FN(loadState)(JNIEnv* env, jclass clazz, jstring jPath) {
	(void) clazz;
	char* path = dupString(env, jPath);
	bool ok = false;
	pthread_mutex_lock(&coreLock);
	if (core && path) {
		struct VFile* vf = VFileOpen(path, O_RDONLY);
		if (vf) {
			ok = mCoreLoadStateNamed(core, vf, SAVESTATE_RTC);
			vf->close(vf);
		}
	}
	pthread_mutex_unlock(&coreLock);
	ringClear();
	free(path);
	return ok;
}

/* 0 = GBA, 1 = GB/GBC, -1 = 未読み込み */
JNIEXPORT jint JNICALL JNI_FN(getPlatform)(JNIEnv* env, jclass clazz) {
	(void) env;
	(void) clazz;
	if (!core) {
		return -1;
	}
	return core->platform(core) == mPLATFORM_GBA ? 0 : 1;
}

JNIEXPORT jint JNICALL JNI_FN(getVideoWidth)(JNIEnv* env, jclass clazz) {
	(void) env;
	(void) clazz;
	return (jint) vidW;
}

JNIEXPORT jint JNICALL JNI_FN(getVideoHeight)(JNIEnv* env, jclass clazz) {
	(void) env;
	(void) clazz;
	return (jint) vidH;
}

JNIEXPORT jstring JNICALL JNI_FN(getGameTitle)(JNIEnv* env, jclass clazz) {
	(void) clazz;
	char title[32] = { 0 };
	pthread_mutex_lock(&coreLock);
	if (core) {
		core->getGameTitle(core, title);
	}
	pthread_mutex_unlock(&coreLock);
	title[sizeof(title) - 1] = 0;
	/* ROM 内の名前は ASCII 以外が入ることがあるので落とす */
	for (char* c = title; *c; ++c) {
		if ((unsigned char) *c < 0x20 || (unsigned char) *c > 0x7E) {
			*c = ' ';
		}
	}
	return (*env)->NewStringUTF(env, title);
}

/* 今の画面を ARGB 配列で返す（ステートセーブのサムネイル用） */
JNIEXPORT jintArray JNICALL JNI_FN(getScreenshot)(JNIEnv* env, jclass clazz) {
	(void) clazz;
	if (!videoBuffer) {
		return NULL;
	}
	pthread_mutex_lock(&coreLock);
	unsigned w = vidW, h = vidH;
	jint* px = malloc(sizeof(jint) * w * h);
	for (unsigned y = 0; y < h; ++y) {
		for (unsigned x = 0; x < w; ++x) {
			uint32_t c = videoBuffer[y * MAX_W + x];
			uint32_t r = c & 0xFF, g = (c >> 8) & 0xFF, b = (c >> 16) & 0xFF;
			px[y * w + x] = (jint) (0xFF000000u | (r << 16) | (g << 8) | b);
		}
	}
	pthread_mutex_unlock(&coreLock);
	jintArray arr = (*env)->NewIntArray(env, (jsize) (w * h));
	(*env)->SetIntArrayRegion(env, arr, 0, (jsize) (w * h), px);
	free(px);
	return arr;
}

#ifdef __ANDROID__
JNIEXPORT void JNICALL JNI_FN(setSurface)(JNIEnv* env, jclass clazz, jobject surface) {
	(void) clazz;
	ANativeWindow* w = surface ? ANativeWindow_fromSurface(env, surface) : NULL;
	pthread_mutex_lock(&winLock);
	if (pendingWindow) {
		ANativeWindow_release(pendingWindow);
	}
	pendingWindow = w;
	atomic_store(&windowPending, true);
	pthread_mutex_unlock(&winLock);

	if (threadStarted) {
		/* エミュレーションのスレッドに差し替えてもらい、終わるまで待つ（消える画面を使い続けないため） */
		pthread_mutex_lock(&stateLock);
		pthread_cond_broadcast(&stateCond);
		pthread_mutex_unlock(&stateLock);
		pthread_mutex_lock(&winLock);
		while (atomic_load(&windowPending)) {
			pthread_cond_wait(&winCond, &winLock);
		}
		pthread_mutex_unlock(&winLock);
	} else {
		/* ゲームを動かしていないときは受け取るだけ（GL は使っていない） */
		pthread_mutex_lock(&winLock);
		if (window) {
			ANativeWindow_release(window);
		}
		window = pendingWindow;
		pendingWindow = NULL;
		atomic_store(&windowPending, false);
		pthread_mutex_unlock(&winLock);
	}
}
#endif
