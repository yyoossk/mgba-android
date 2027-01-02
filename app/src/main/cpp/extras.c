/*
 * mGBA for Android - Lua スクリプト・GDB でのデバッグ・モバイルアダプタ GB。
 * mgba_jni.c の最後で #include する（features.c のあと）
 */

#ifndef EXTRAS_C_INCLUDED
#define EXTRAS_C_INCLUDED

/* ======================================================================
 * Lua スクリプト（mGBA のスクリプト機能。console:log や emu:read8 など）
 * ====================================================================== */
#if defined(ENABLE_SCRIPTING) && defined(APP_LUA)
#include <mgba/core/scripting.h>
#include <mgba/script/context.h>
#ifdef MGBA_DEV
/* 開発版：コールバックに引数のリストを渡す形になり、標準ライブラリなどのヘッダーが分かれた */
#include <mgba/script/base.h>
#include <mgba/script/console.h>
#define SCRIPT_TRIGGER(ctx, name) mScriptContextTriggerCallback((ctx), (name), NULL)
#else
#define SCRIPT_TRIGGER(ctx, name) mScriptContextTriggerCallback((ctx), (name))
#endif
/* Lua エンジン（アプリ側でコンパイルしている src/script/engines/lua.c） */
extern struct mScriptEngine2* const mSCRIPT_ENGINE_LUA;

static struct mScriptContext scriptCtx;
static struct mScriptEngineContext* scriptLua = NULL;
static bool scriptActive = false;
static pthread_mutex_t scriptTextLock = PTHREAD_MUTEX_INITIALIZER;

/* console:log などの出力（新しいものを残す） */
#define SCRIPT_CONSOLE_SIZE 16384
static char scriptConsole[SCRIPT_CONSOLE_SIZE];
static size_t scriptConsoleLen = 0;

static void scriptConsoleAppend(const char* text) {
	pthread_mutex_lock(&scriptTextLock);
	size_t n = strlen(text);
	if (n >= SCRIPT_CONSOLE_SIZE / 2) {
		text += n - SCRIPT_CONSOLE_SIZE / 2;
		n = SCRIPT_CONSOLE_SIZE / 2;
	}
	if (scriptConsoleLen + n + 2 > SCRIPT_CONSOLE_SIZE) {
		/* 古い半分を捨てる */
		size_t drop = scriptConsoleLen / 2;
		memmove(scriptConsole, scriptConsole + drop, scriptConsoleLen - drop);
		scriptConsoleLen -= drop;
	}
	memcpy(scriptConsole + scriptConsoleLen, text, n);
	scriptConsoleLen += n;
	scriptConsole[scriptConsoleLen++] = '\n';
	scriptConsole[scriptConsoleLen] = '\0';
	pthread_mutex_unlock(&scriptTextLock);
}

static void scriptLog(struct mLogger* logger, int category, enum mLogLevel level, const char* format, va_list args) {
	(void) logger;
	(void) category;
	char buf[1024];
	const char* prefix = level == mLOG_ERROR ? "[エラー] " : level == mLOG_WARN ? "[注意] " : "";
	size_t p = (size_t) snprintf(buf, sizeof(buf), "%s", prefix);
	vsnprintf(buf + p, sizeof(buf) - p, format, args);
	scriptConsoleAppend(buf);
	LOGI("スクリプト: %s", buf);
}
static struct mLogger scriptLogger = { .log = scriptLog, .filter = NULL };

/* console:createBuffer の文字の表示先（画面に重ねて表示する） */
#define SCRIPT_BUFFERS 8
#define SCRIPT_BUFFER_TEXT 4096
struct AppTextBuffer {
	struct mScriptTextBuffer d;
	bool used;
	char name[64];
	char text[SCRIPT_BUFFER_TEXT];
	size_t len;
};
static struct AppTextBuffer scriptBuffers[SCRIPT_BUFFERS];

static void tbInit(struct mScriptTextBuffer* b, const char* name) {
	struct AppTextBuffer* t = (struct AppTextBuffer*) b;
	snprintf(t->name, sizeof(t->name), "%s", name ? name : "");
	t->len = 0;
	t->text[0] = '\0';
}
static void tbDeinit(struct mScriptTextBuffer* b) {
	struct AppTextBuffer* t = (struct AppTextBuffer*) b;
	pthread_mutex_lock(&scriptTextLock);
	t->used = false;
	t->len = 0;
	t->text[0] = '\0';
	pthread_mutex_unlock(&scriptTextLock);
}
static void tbSetName(struct mScriptTextBuffer* b, const char* name) {
	struct AppTextBuffer* t = (struct AppTextBuffer*) b;
	pthread_mutex_lock(&scriptTextLock);
	snprintf(t->name, sizeof(t->name), "%s", name ? name : "");
	pthread_mutex_unlock(&scriptTextLock);
}
static uint32_t tbGetX(const struct mScriptTextBuffer* b) {
	const struct AppTextBuffer* t = (const struct AppTextBuffer*) b;
	const char* nl = strrchr(t->text, '\n');
	return (uint32_t) (nl ? strlen(nl + 1) : t->len);
}
static uint32_t tbGetY(const struct mScriptTextBuffer* b) {
	const struct AppTextBuffer* t = (const struct AppTextBuffer*) b;
	uint32_t y = 0;
	for (size_t i = 0; i < t->len; ++i) {
		if (t->text[i] == '\n') ++y;
	}
	return y;
}
static uint32_t tbCols(const struct mScriptTextBuffer* b) { (void) b; return 80; }
static uint32_t tbRows(const struct mScriptTextBuffer* b) { (void) b; return 24; }
static void tbPrint(struct mScriptTextBuffer* b, const char* text) {
	struct AppTextBuffer* t = (struct AppTextBuffer*) b;
	pthread_mutex_lock(&scriptTextLock);
	size_t n = strlen(text);
	if (t->len + n >= SCRIPT_BUFFER_TEXT) {
		/* 入りきらない：古いほうを捨てる */
		size_t keep = SCRIPT_BUFFER_TEXT / 2;
		if (n >= keep) {
			text += n - keep + 1;
			n = keep - 1;
		}
		if (t->len > keep - n - 1) {
			memmove(t->text, t->text + t->len - (keep - n - 1), keep - n - 1);
			t->len = keep - n - 1;
		}
	}
	memcpy(t->text + t->len, text, n);
	t->len += n;
	t->text[t->len] = '\0';
	pthread_mutex_unlock(&scriptTextLock);
}
static void tbClear(struct mScriptTextBuffer* b) {
	struct AppTextBuffer* t = (struct AppTextBuffer*) b;
	pthread_mutex_lock(&scriptTextLock);
	t->len = 0;
	t->text[0] = '\0';
	pthread_mutex_unlock(&scriptTextLock);
}
static void tbSetSize(struct mScriptTextBuffer* b, uint32_t cols, uint32_t rows) { (void) b; (void) cols; (void) rows; }
static void tbMoveCursor(struct mScriptTextBuffer* b, uint32_t x, uint32_t y) { (void) b; (void) x; (void) y; }
static void tbAdvance(struct mScriptTextBuffer* b, int32_t n) { (void) b; (void) n; }

static struct mScriptTextBuffer* scriptBufferFactory(void* context) {
	(void) context;
	struct AppTextBuffer* t = NULL;
	pthread_mutex_lock(&scriptTextLock);
	for (int i = 0; i < SCRIPT_BUFFERS; ++i) {
		if (!scriptBuffers[i].used) {
			t = &scriptBuffers[i];
			break;
		}
	}
	if (!t) {
		t = &scriptBuffers[SCRIPT_BUFFERS - 1]; /* いっぱい：最後のものを使い回す */
	}
	memset(t, 0, sizeof(*t));
	t->used = true;
	pthread_mutex_unlock(&scriptTextLock);
	t->d.init = tbInit;
	t->d.deinit = tbDeinit;
	t->d.setName = tbSetName;
	t->d.getX = tbGetX;
	t->d.getY = tbGetY;
	t->d.cols = tbCols;
	t->d.rows = tbRows;
	t->d.print = tbPrint;
	t->d.clear = tbClear;
	t->d.setSize = tbSetSize;
	t->d.moveCursor = tbMoveCursor;
	t->d.advance = tbAdvance;
	return &t->d;
}

/* ボタンが読まれたとき（keysRead）にスクリプトを呼ぶ */
static struct mCoreCallbacks scriptCallbacks;
static void scriptKeysRead(void* context) {
	(void) context;
	if (scriptActive) {
		SCRIPT_TRIGGER(&scriptCtx, "keysRead");
	}
}

static void scriptStopLocked(void) {
	if (!scriptActive) {
		return;
	}
	SCRIPT_TRIGGER(&scriptCtx, "shutdown");
	mScriptContextDeinit(&scriptCtx);
	scriptLua = NULL;
	scriptActive = false;
	pthread_mutex_lock(&scriptTextLock);
	for (int i = 0; i < SCRIPT_BUFFERS; ++i) {
		scriptBuffers[i].used = false;
		scriptBuffers[i].len = 0;
		scriptBuffers[i].text[0] = '\0';
	}
	pthread_mutex_unlock(&scriptTextLock);
}

static bool scriptLoadLocked(const char* path) {
	if (!core) {
		return false;
	}
	if (!scriptActive) {
		mScriptContextInit(&scriptCtx);
		mScriptContextAttachStdlib(&scriptCtx);
		mScriptContextAttachSocket(&scriptCtx);
		mScriptContextAttachLogger(&scriptCtx, &scriptLogger);
		mScriptContextSetTextBufferFactory(&scriptCtx, scriptBufferFactory, NULL);
		scriptLua = mScriptContextRegisterEngine(&scriptCtx, mSCRIPT_ENGINE_LUA);
		mScriptContextAttachCore(&scriptCtx, core);
		static bool callbacksAdded = false;
		if (!callbacksAdded) {
			memset(&scriptCallbacks, 0, sizeof(scriptCallbacks));
			scriptCallbacks.keysRead = scriptKeysRead;
			core->addCoreCallbacks(core, &scriptCallbacks);
			callbacksAdded = true;
		}
		scriptActive = true;
	}
	/* 読み込んで（load）から動かす（run） */
	struct VFile* vf = VFileOpen(path, O_RDONLY);
	bool ok = false;
	if (vf && scriptLua) {
		ok = scriptLua->load(scriptLua, path, vf) && scriptLua->run(scriptLua);
		if (!ok) {
			const char* err = scriptLua->getError ? scriptLua->getError(scriptLua) : NULL;
			char msg[512];
			snprintf(msg, sizeof(msg), "[エラー] %s", err ? err : "スクリプトを読み込めませんでした");
			scriptConsoleAppend(msg);
		}
	} else {
		scriptConsoleAppend("[エラー] スクリプトのファイルを開けませんでした");
	}
	if (vf) {
		vf->close(vf);
	}
	if (ok) {
		SCRIPT_TRIGGER(&scriptCtx, "start");
	}
	return ok;
}

static void scriptFrame(void) {
	if (scriptActive && !rbActive && !netActive && !linkActive) { /* 通信中は毎フレームの実行も止める（読み込み側の歯止めと対。companionGameFrame と同じ作法） */
		SCRIPT_TRIGGER(&scriptCtx, "frame");
	}
}

static void scriptReset(void) {
	if (scriptActive) {
		SCRIPT_TRIGGER(&scriptCtx, "reset");
	}
}
#else
static void scriptStopLocked(void) {}
static bool scriptLoadLocked(const char* path) { (void) path; return false; }
static void scriptFrame(void) {}
static void scriptReset(void) {}
static void scriptConsoleAppend(const char* text) { (void) text; }
#endif

/* スクリプトを読み込んで動かす（何本でも重ねて動かせる） */
JNIEXPORT jboolean JNICALL JNI_FN(loadScript)(JNIEnv* env, jclass clazz, jstring jPath) {
	(void) clazz;
	char* path = dupString(env, jPath);
	pthread_mutex_lock(&coreLock);
	bool ok = path && !rbActive && !netActive && !linkActive && scriptLoadLocked(path); /* 通信中はスクリプトを読み込まない（自分のコアのメモリだけ書き換わり、相手とずれるため） */
	pthread_mutex_unlock(&coreLock);
	free(path);
	return ok;
}

JNIEXPORT void JNICALL JNI_FN(stopScripts)(JNIEnv* env, jclass clazz) {
	(void) env;
	(void) clazz;
	pthread_mutex_lock(&coreLock);
	scriptStopLocked();
	pthread_mutex_unlock(&coreLock);
}

JNIEXPORT jboolean JNICALL JNI_FN(isScriptRunning)(JNIEnv* env, jclass clazz) {
	(void) env;
	(void) clazz;
#if defined(ENABLE_SCRIPTING) && defined(APP_LUA)
	return scriptActive;
#else
	return false;
#endif
}

/* スクリプトの出力（console の記録と、createBuffer で作った表示） */
JNIEXPORT jstring JNICALL JNI_FN(getScriptOutput)(JNIEnv* env, jclass clazz, jboolean buffersOnly) {
	(void) clazz;
#if defined(ENABLE_SCRIPTING) && defined(APP_LUA)
	size_t cap = SCRIPT_CONSOLE_SIZE + SCRIPT_BUFFERS * (SCRIPT_BUFFER_TEXT + 80) + 1;
	char* out = malloc(cap);
	if (!out) {
		return (*env)->NewStringUTF(env, ""); /* 確保失敗：出力なしとして空文字を返す（スクリプト無効時の戻りと同じ形） */
	}
	size_t n = 0;
	pthread_mutex_lock(&scriptTextLock);
	for (int i = 0; i < SCRIPT_BUFFERS; ++i) {
		struct AppTextBuffer* t = &scriptBuffers[i];
		if (!t->used || !t->len) {
			continue;
		}
		if (t->name[0]) {
			n += (size_t) snprintf(out + n, cap - n, "【%s】\n", t->name);
		}
		memcpy(out + n, t->text, t->len);
		n += t->len;
		if (n && out[n - 1] != '\n') {
			out[n++] = '\n';
		}
	}
	if (!buffersOnly) {
		memcpy(out + n, scriptConsole, scriptConsoleLen);
		n += scriptConsoleLen;
	}
	out[n] = '\0';
	pthread_mutex_unlock(&scriptTextLock);
	jstring s = (*env)->NewStringUTF(env, out);
	free(out);
	return s;
#else
	(void) buffersOnly;
	return (*env)->NewStringUTF(env, "");
#endif
}

/* ======================================================================
 * GDB でデバッグ（GBA のみ。arm-none-eabi-gdb などで target remote スマホのIP:2345）
 * ====================================================================== */
#if defined(APP_GDB_STUB) && defined(USE_DEBUGGERS) && !defined(MGBA_DEV)
#include <mgba/internal/debugger/gdb-stub.h>
#include <sys/socket.h>

static struct GDBStub gdbStub;
static bool gdbActive = false;
static atomic_bool gdbStopRequested = false;
static void (*gdbOrigPaused)(struct mDebugger*) = NULL;

/* 止まっている（ブレークポイントなど）あいだは coreLock を離して、画面の操作が固まらないようにする */
static void gdbPausedUnlocked(struct mDebugger* d) {
	pthread_mutex_unlock(&coreLock);
	if (!atomic_load(&gdbStopRequested) && atomic_load(&running)) {
		gdbOrigPaused(d);
	} else {
		d->state = DEBUGGER_RUNNING;
	}
	pthread_mutex_lock(&coreLock);
}

static void gdbShutdownLocked(void) {
	if (!gdbActive) {
		return;
	}
	GDBStubShutdown(&gdbStub);
	core->detachDebugger(core);
	gdbActive = false;
	atomic_store(&gdbStopRequested, false);
	LOGI("GDB を止めました");
}

/* フレームを進める。GDB を使っていれば true */
static bool gdbRunFrame(void) {
	if (!gdbActive) {
		return false;
	}
	if (atomic_load(&gdbStopRequested)) {
		gdbShutdownLocked();
		return false;
	}
	/* つないできた GDB を受け付ける（動いている間はここでしか確かめないため、毎フレーム見る） */
	if (gdbStub.d.state == DEBUGGER_RUNNING && gdbStub.d.update) {
		gdbStub.d.update(&gdbStub.d);
	}
	mDebuggerRunFrame(&gdbStub.d);
	return true;
}

/* 止まって待っているところを起こす（終了するとき） */
static void gdbWake(void) {
	if (gdbActive) {
		atomic_store(&gdbStopRequested, true);
		if (!SOCKET_FAILED(gdbStub.connection)) {
			shutdown(gdbStub.connection, SHUT_RDWR);
		}
		if (!SOCKET_FAILED(gdbStub.socket)) {
			shutdown(gdbStub.socket, SHUT_RDWR);
		}
	}
}

JNIEXPORT jboolean JNICALL JNI_FN(startGdb)(JNIEnv* env, jclass clazz, jint port) {
	(void) env;
	(void) clazz;
	pthread_mutex_lock(&coreLock);
	bool ok = false;
	if (core && core->platform(core) == mPLATFORM_GBA && !gdbActive && !linkActive && !netActive && !rbActive) { /* ロールバック中も止める（デバッガが自分のコアへ接続できてしまうため。他のセッション歯止めと3種そろえる） */
		GDBStubCreate(&gdbStub);
		if (GDBStubListen(&gdbStub, port, NULL, GDB_WATCHPOINT_STANDARD_LOGIC)) {
			gdbOrigPaused = gdbStub.d.paused;
			gdbStub.d.paused = gdbPausedUnlocked;
			mDebuggerAttach(&gdbStub.d, core);
			atomic_store(&gdbStopRequested, false);
			gdbActive = true;
			runAhead = 0; /* ランアヘッドはデバッグの邪魔になるので止める */
			ok = true;
			LOGI("GDB を待っています（ポート %d）", port);
		} else {
			LOGE("GDB のポート %d を開けませんでした", port);
		}
	}
	pthread_mutex_unlock(&coreLock);
	return ok;
}

JNIEXPORT void JNICALL JNI_FN(stopGdb)(JNIEnv* env, jclass clazz) {
	(void) env;
	(void) clazz;
	gdbWake();
	pthread_mutex_lock(&coreLock);
	gdbShutdownLocked();
	pthread_mutex_unlock(&coreLock);
}

JNIEXPORT jboolean JNICALL JNI_FN(isGdbActive)(JNIEnv* env, jclass clazz) {
	(void) env;
	(void) clazz;
	return gdbActive;
}
#else
static bool gdbRunFrame(void) { return false; }
static void gdbWake(void) {}
static void gdbShutdownLocked(void) {}
JNIEXPORT jboolean JNICALL JNI_FN(startGdb)(JNIEnv* env, jclass clazz, jint port) { (void) env; (void) clazz; (void) port; return false; }
JNIEXPORT void JNICALL JNI_FN(stopGdb)(JNIEnv* env, jclass clazz) { (void) env; (void) clazz; }
JNIEXPORT jboolean JNICALL JNI_FN(isGdbActive)(JNIEnv* env, jclass clazz) { (void) env; (void) clazz; return false; }
#endif

/* ======================================================================
 * モバイルアダプタ GB（libmobile。GB / GBC の通信対応ゲーム用）
 *   GB 側が親（内部クロック）で 1 バイト送るたびに、アダプタの返事を返す。
 *   インターネットへのつなぎ方（DNS・中継サーバー）は設定で決める。
 * ====================================================================== */
#include <mobile.h>
#include <fcntl.h>

static struct mobile_adapter* mobileAdapter = NULL;
static bool mobileActive = false;
static char mobileConfigPath[512];
static uint8_t mobileConfig[MOBILE_CONFIG_SIZE];
static bool mobileConfigDirty = false;
static int64_t mobileTimers[MOBILE_MAX_TIMERS];
static int mobileSocks[MOBILE_MAX_CONNECTIONS] = { -1, -1 };
static int mobileSockFamily[MOBILE_MAX_CONNECTIONS];
static char mobileNumberUser[MOBILE_MAX_NUMBER_SIZE + 1];
static char mobileNumberPeer[MOBILE_MAX_NUMBER_SIZE + 1];
static pthread_mutex_t mobileNumberLock = PTHREAD_MUTEX_INITIALIZER;

static void mobDebugLog(void* user, const char* line) {
	(void) user;
	LOGI("モバイルアダプタ: %s", line);
}
static atomic_bool mobileSerialOn = false; /* アダプタが通信を受けてよい状態（これより前に mobile_transfer を呼ばない） */
static atomic_bool mobileMode32 = false;   /* 第29弾：GBA の 32bit モード */
static void mobSerialDisable(void* user) { (void) user; atomic_store(&mobileSerialOn, false); }
static void mobSerialEnable(void* user, bool mode32) { (void) user; atomic_store(&mobileMode32, mode32); atomic_store(&mobileSerialOn, true); }

static bool mobConfigRead(void* user, void* dest, uintptr_t offset, size_t size) {
	(void) user;
	if (offset + size > MOBILE_CONFIG_SIZE) return false;
	memcpy(dest, mobileConfig + offset, size);
	return true;
}
static bool mobConfigWrite(void* user, const void* src, uintptr_t offset, size_t size) {
	(void) user;
	if (offset + size > MOBILE_CONFIG_SIZE) return false;
	memcpy(mobileConfig + offset, src, size);
	mobileConfigDirty = true;
	return true;
}
static void mobileConfigSave(void) {
	if (!mobileConfigDirty || !mobileConfigPath[0]) return;
	FILE* f = fopen(mobileConfigPath, "wb");
	if (f) {
		fwrite(mobileConfig, 1, sizeof(mobileConfig), f);
		fclose(f);
		mobileConfigDirty = false;
	}
}

static void mobTimeLatch(void* user, unsigned timer) {
	(void) user;
	if (timer < MOBILE_MAX_TIMERS) mobileTimers[timer] = nowNs();
}
static bool mobTimeCheck(void* user, unsigned timer, unsigned ms) {
	(void) user;
	if (timer >= MOBILE_MAX_TIMERS) return true;
	return nowNs() - mobileTimers[timer] >= (int64_t) ms * 1000000LL;
}

static socklen_t mobToSockaddr(const struct mobile_addr* a, struct sockaddr_storage* ss) {
	memset(ss, 0, sizeof(*ss));
	if (a->type == MOBILE_ADDRTYPE_IPV4) {
		const struct mobile_addr4* a4 = (const struct mobile_addr4*) a;
		struct sockaddr_in* s = (struct sockaddr_in*) ss;
		s->sin_family = AF_INET;
		s->sin_port = htons((uint16_t) a4->port);
		memcpy(&s->sin_addr, a4->host, 4);
		return sizeof(*s);
	}
	if (a->type == MOBILE_ADDRTYPE_IPV6) {
		const struct mobile_addr6* a6 = (const struct mobile_addr6*) a;
		struct sockaddr_in6* s = (struct sockaddr_in6*) ss;
		s->sin6_family = AF_INET6;
		s->sin6_port = htons((uint16_t) a6->port);
		memcpy(&s->sin6_addr, a6->host, 16);
		return sizeof(*s);
	}
	return 0;
}

static void mobFromSockaddr(const struct sockaddr_storage* ss, struct mobile_addr* a) {
	if (!a) return;
	if (ss->ss_family == AF_INET) {
		const struct sockaddr_in* s = (const struct sockaddr_in*) ss;
		struct mobile_addr4* a4 = (struct mobile_addr4*) a;
		a4->type = MOBILE_ADDRTYPE_IPV4;
		a4->port = ntohs(s->sin_port);
		memcpy(a4->host, &s->sin_addr, 4);
	} else if (ss->ss_family == AF_INET6) {
		const struct sockaddr_in6* s = (const struct sockaddr_in6*) ss;
		struct mobile_addr6* a6 = (struct mobile_addr6*) a;
		a6->type = MOBILE_ADDRTYPE_IPV6;
		a6->port = ntohs(s->sin6_port);
		memcpy(a6->host, &s->sin6_addr, 16);
	} else {
		a->type = MOBILE_ADDRTYPE_NONE;
	}
}

static void mobSetNonBlocking(int fd) {
	int fl = fcntl(fd, F_GETFL, 0);
	fcntl(fd, F_SETFL, fl | O_NONBLOCK);
}

static bool mobSockOpen(void* user, unsigned conn, enum mobile_socktype type, enum mobile_addrtype addrtype, unsigned bindport) {
	(void) user;
	if (conn >= MOBILE_MAX_CONNECTIONS) return false;
	int family = addrtype == MOBILE_ADDRTYPE_IPV6 ? AF_INET6 : AF_INET;
	int fd = socket(family, type == MOBILE_SOCKTYPE_UDP ? SOCK_DGRAM : SOCK_STREAM, 0);
	if (fd < 0) return false;
	int one = 1;
	setsockopt(fd, SOL_SOCKET, SO_REUSEADDR, &one, sizeof(one));
	if (type == MOBILE_SOCKTYPE_TCP) setsockopt(fd, IPPROTO_TCP, TCP_NODELAY, &one, sizeof(one));
	if (bindport) {
		struct sockaddr_storage ss;
		memset(&ss, 0, sizeof(ss));
		socklen_t len;
		if (family == AF_INET6) {
			struct sockaddr_in6* s = (struct sockaddr_in6*) &ss;
			s->sin6_family = AF_INET6;
			s->sin6_port = htons((uint16_t) bindport);
			s->sin6_addr = in6addr_any;
			len = sizeof(*s);
		} else {
			struct sockaddr_in* s = (struct sockaddr_in*) &ss;
			s->sin_family = AF_INET;
			s->sin_port = htons((uint16_t) bindport);
			s->sin_addr.s_addr = htonl(INADDR_ANY);
			len = sizeof(*s);
		}
		if (bind(fd, (struct sockaddr*) &ss, len) != 0) {
			close(fd);
			return false;
		}
	}
	mobSetNonBlocking(fd);
	mobileSocks[conn] = fd;
	mobileSockFamily[conn] = family;
	return true;
}

static void mobSockClose(void* user, unsigned conn) {
	(void) user;
	if (conn < MOBILE_MAX_CONNECTIONS && mobileSocks[conn] >= 0) {
		close(mobileSocks[conn]);
		mobileSocks[conn] = -1;
	}
}

static int mobSockConnect(void* user, unsigned conn, const struct mobile_addr* addr) {
	(void) user;
	if (conn >= MOBILE_MAX_CONNECTIONS || mobileSocks[conn] < 0) return -1;
	struct sockaddr_storage ss;
	socklen_t len = mobToSockaddr(addr, &ss);
	if (!len) return -1;
	if (connect(mobileSocks[conn], (struct sockaddr*) &ss, len) == 0) return 1;
	if (errno == EISCONN) return 1;
	if (errno == EINPROGRESS || errno == EALREADY || errno == EWOULDBLOCK || errno == EINTR) return 0;
	return -1;
}

static bool mobSockListen(void* user, unsigned conn) {
	(void) user;
	if (conn >= MOBILE_MAX_CONNECTIONS || mobileSocks[conn] < 0) return false;
	return listen(mobileSocks[conn], 1) == 0;
}

static bool mobSockAccept(void* user, unsigned conn) {
	(void) user;
	if (conn >= MOBILE_MAX_CONNECTIONS || mobileSocks[conn] < 0) return false;
	int fd = accept(mobileSocks[conn], NULL, NULL);
	if (fd < 0) return false;
	close(mobileSocks[conn]);
	mobSetNonBlocking(fd);
	int one = 1;
	setsockopt(fd, IPPROTO_TCP, TCP_NODELAY, &one, sizeof(one));
	mobileSocks[conn] = fd;
	return true;
}

static int mobSockSend(void* user, unsigned conn, const void* data, unsigned size, const struct mobile_addr* addr) {
	(void) user;
	if (conn >= MOBILE_MAX_CONNECTIONS || mobileSocks[conn] < 0) return -1;
	ssize_t n;
	if (addr) {
		struct sockaddr_storage ss;
		socklen_t len = mobToSockaddr(addr, &ss);
		n = sendto(mobileSocks[conn], data, size, MSG_NOSIGNAL, len ? (struct sockaddr*) &ss : NULL, len);
	} else {
		n = send(mobileSocks[conn], data, size, MSG_NOSIGNAL);
	}
	if (n < 0) {
		return (errno == EAGAIN || errno == EWOULDBLOCK) ? 0 : -1;
	}
	return (int) n;
}

static int mobSockRecv(void* user, unsigned conn, void* data, unsigned size, struct mobile_addr* addr) {
	(void) user;
	if (conn >= MOBILE_MAX_CONNECTIONS || mobileSocks[conn] < 0) return -1;
	int fd = mobileSocks[conn];
	if (!data) {
		/* つながっているか確かめるだけ */
		char c;
		ssize_t n = recv(fd, &c, 1, MSG_PEEK | MSG_DONTWAIT);
		if (n == 0) {
			int type = 0;
			socklen_t tl = sizeof(type);
			getsockopt(fd, SOL_SOCKET, SO_TYPE, &type, &tl);
			return type == SOCK_STREAM ? -2 : 0;
		}
		if (n < 0) {
			if (errno == EAGAIN || errno == EWOULDBLOCK) return 0;
			if (errno == ECONNRESET || errno == ENOTCONN) return -2;
			return -1;
		}
		return 0;
	}
	struct sockaddr_storage ss;
	socklen_t sl = sizeof(ss);
	ssize_t n = recvfrom(fd, data, size, MSG_DONTWAIT, (struct sockaddr*) &ss, &sl);
	if (n < 0) {
		if (errno == EAGAIN || errno == EWOULDBLOCK) return 0;
		if (errno == ECONNRESET) return -2;
		return -1;
	}
	if (n == 0) {
		int type = 0;
		socklen_t tl = sizeof(type);
		getsockopt(fd, SOL_SOCKET, SO_TYPE, &type, &tl);
		return type == SOCK_STREAM ? -2 : 0;
	}
	if (addr) {
		if (sl > 0) mobFromSockaddr(&ss, addr);
		else addr->type = MOBILE_ADDRTYPE_NONE;
	}
	return (int) n;
}

static void mobUpdateNumber(void* user, enum mobile_number type, const char* number) {
	(void) user;
	pthread_mutex_lock(&mobileNumberLock);
	char* dst = type == MOBILE_NUMBER_USER ? mobileNumberUser : mobileNumberPeer;
	snprintf(dst, MOBILE_MAX_NUMBER_SIZE + 1, "%s", number ? number : "");
	pthread_mutex_unlock(&mobileNumberLock);
	if (number) {
		LOGI("モバイルアダプタ：%s の番号 %s", type == MOBILE_NUMBER_USER ? "自分" : "相手", number);
	}
}

/* GB のシリアル：親（内部クロック）で送るたびにアダプタと 1 バイト交換する。
 * 本物と同じく、アダプタは前のバイトを受け取ったときに次に返すバイトを用意しておく（1 バイト遅れ） */
static struct GBSIODriver mobileGbDriver;
static uint8_t mobileNextByte = MOBILE_SERIAL_IDLE_BYTE;
static bool mobGbInit(struct GBSIODriver* d) { (void) d; return true; }
static void mobGbDeinit(struct GBSIODriver* d) { (void) d; }
static void mobGbWriteSB(struct GBSIODriver* d, uint8_t v) { (void) d; (void) v; }
static uint8_t mobGbWriteSC(struct GBSIODriver* d, uint8_t sc) {
	struct GB* gb = d->p->p;
	if (GBRegisterSCIsEnable(sc) && GBRegisterSCIsShiftClock(sc)) {
		d->p->pendingSB = mobileNextByte;
		mobileNextByte = atomic_load(&mobileSerialOn) ? mobile_transfer(mobileAdapter, gb->memory.io[GB_REG_SB]) : MOBILE_SERIAL_IDLE_BYTE;
	}
	return sc;
}

/* 第29弾：GBA の通信対応ソフト用（ノーマルモード 8bit・32bit。GBA が親で送るたびにアダプタと交換する） */
static struct GBASIODriver mobileGbaDriver;
static uint32_t mobileNextWord = MOBILE_SERIAL_IDLE_WORD;
/* 送った値を渡すと、アダプタから受け取る値を返す（1 回ぶん遅れ） */
static uint32_t mobGbaExchange(bool is32, uint32_t mine) {
	if (is32) {
		uint32_t theirs = mobileNextWord;
		if (!atomic_load(&mobileSerialOn)) mobileNextWord = MOBILE_SERIAL_IDLE_WORD;
		else if (atomic_load(&mobileMode32)) mobileNextWord = mobile_transfer_32bit(mobileAdapter, mine);
		else mobileNextWord = 0xFFFFFF00u | mobile_transfer(mobileAdapter, (uint8_t) mine);
		return theirs;
	}
	uint8_t theirs = mobileNextByte;
	mobileNextByte = atomic_load(&mobileSerialOn) ? mobile_transfer(mobileAdapter, (uint8_t) mine) : MOBILE_SERIAL_IDLE_BYTE;
	return theirs;
}
#ifdef MGBA_DEV
/* 開発版の SIO：開始で交換して、終わりで値を渡す */
static uint32_t mobGbaRecv = 0;
static bool mobGbaHandles(struct GBASIODriver* d, enum GBASIOMode mode) {
	(void) d;
	return mode == GBA_SIO_NORMAL_8 || mode == GBA_SIO_NORMAL_32;
}
static int mobGbaConnected(struct GBASIODriver* d) { (void) d; return 1; }
static bool mobGbaStart(struct GBASIODriver* d) {
	struct GBASIO* sio = d->p;
	struct GBA* gba = sio->p;
	if (!GBASIONormalGetSc(sio->siocnt)) return false; /* 親のときだけ */
	bool is32 = sio->mode == GBA_SIO_NORMAL_32;
	uint32_t mine = is32 ? ((uint32_t) gba->memory.io[GBA_REG(SIODATA32_LO)] | ((uint32_t) gba->memory.io[GBA_REG(SIODATA32_HI)] << 16))
	                     : gba->memory.io[GBA_REG(SIODATA8)] & 0xFF;
	mobGbaRecv = mobGbaExchange(is32, mine);
	return true;
}
static uint8_t mobGbaFinish8(struct GBASIODriver* d) { (void) d; return (uint8_t) mobGbaRecv; }
static uint32_t mobGbaFinish32(struct GBASIODriver* d) { (void) d; return mobGbaRecv; }
#else
static bool mobGbaInit(struct GBASIODriver* d) { (void) d; return true; }
static void mobGbaDeinit(struct GBASIODriver* d) { (void) d; }
static bool mobGbaLoad(struct GBASIODriver* d) { (void) d; return true; }
static bool mobGbaUnload(struct GBASIODriver* d) { (void) d; return true; }
static uint16_t mobGbaWriteRegister(struct GBASIODriver* d, uint32_t address, uint16_t value) {
	struct GBASIO* sio = d->p;
	struct GBA* gba = sio->p;
	if (address != REG_SIOCNT || (sio->mode != SIO_NORMAL_8 && sio->mode != SIO_NORMAL_32)) return value;
	value |= 0x0004; /* SI：アダプタがつながっている */
	if ((value & 0x0081) != 0x0081) return value; /* 親（内部クロック）で開始したときだけ */
	bool is32 = sio->mode == SIO_NORMAL_32;
	if (is32) {
		uint32_t mine = (uint32_t) gba->memory.io[REG_SIODATA32_LO >> 1] | ((uint32_t) gba->memory.io[REG_SIODATA32_HI >> 1] << 16);
		uint32_t theirs = mobGbaExchange(true, mine);
		gba->memory.io[REG_SIODATA32_LO >> 1] = (uint16_t) theirs;
		gba->memory.io[REG_SIODATA32_HI >> 1] = (uint16_t) (theirs >> 16);
	} else {
		uint8_t theirs = (uint8_t) mobGbaExchange(false, gba->memory.io[REG_SIODATA8 >> 1] & 0xFF);
		gba->memory.io[REG_SIODATA8 >> 1] = (uint16_t) ((gba->memory.io[REG_SIODATA8 >> 1] & 0xFF00) | theirs);
	}
	value &= ~0x0080; /* すぐ終わる */
	if (value & 0x4000) GBARaiseIRQ(gba, GBA_IRQ_SIO, 0);
	return value;
}
#endif

/* 文字列の IP アドレス（IPv4 / IPv6）を libmobile の形にする */
static bool mobParseAddr(const char* text, unsigned defPort, struct mobile_addr* out) {
	memset(out, 0, sizeof(*out));
	if (!text || !text[0]) return false;
	char host[128];
	snprintf(host, sizeof(host), "%s", text);
	unsigned port = defPort;
	/* 「アドレス:ポート」（IPv4）か「[アドレス]:ポート」（IPv6） */
	char* h = host;
	if (h[0] == '[') {
		char* end = strchr(h, ']');
		if (!end) return false;
		*end = '\0';
		++h;
		if (end[1] == ':') port = (unsigned) atoi(end + 2);
	} else {
		char* colon = strchr(h, ':');
		if (colon && !strchr(colon + 1, ':')) {
			*colon = '\0';
			port = (unsigned) atoi(colon + 1);
		}
	}
	struct mobile_addr4* a4 = (struct mobile_addr4*) out;
	if (inet_pton(AF_INET, h, a4->host) == 1) {
		a4->type = MOBILE_ADDRTYPE_IPV4;
		a4->port = port;
		return true;
	}
	struct mobile_addr6* a6 = (struct mobile_addr6*) out;
	if (inet_pton(AF_INET6, h, a6->host) == 1) {
		a6->type = MOBILE_ADDRTYPE_IPV6;
		a6->port = port;
		return true;
	}
	/* 名前なら引く */
	struct addrinfo hints, *res = NULL;
	memset(&hints, 0, sizeof(hints));
	hints.ai_family = AF_INET;
	if (getaddrinfo(h, NULL, &hints, &res) == 0 && res) {
		a4->type = MOBILE_ADDRTYPE_IPV4;
		a4->port = port;
		memcpy(a4->host, &((struct sockaddr_in*) res->ai_addr)->sin_addr, 4);
		freeaddrinfo(res);
		return true;
	}
	return false;
}

struct MobileSettings {
	bool enabled;
	int device; /* 8 = 青（PDC）、9 = 黄（cdmaOne）、10 = 緑（PHS・未発売）、11 = 赤（DDI） */
	char dns1[128];
	char dns2[128];
	char relay[128];
	char configPath[512];
};
static struct MobileSettings mobileSettings;

static void mobileStart(void) {
	if (!mobileSettings.enabled || (core->platform(core) != mPLATFORM_GB && core->platform(core) != mPLATFORM_GBA) || linkActive || netActive) {
		return;
	}
	snprintf(mobileConfigPath, sizeof(mobileConfigPath), "%s", mobileSettings.configPath);
	memset(mobileConfig, 0, sizeof(mobileConfig));
	FILE* f = mobileConfigPath[0] ? fopen(mobileConfigPath, "rb") : NULL;
	if (f) {
		size_t r = fread(mobileConfig, 1, sizeof(mobileConfig), f);
		(void) r;
		fclose(f);
	}
	mobileAdapter = mobile_new(NULL);
	if (!mobileAdapter) {
		return;
	}
	mobile_def_debug_log(mobileAdapter, mobDebugLog);
	mobile_def_serial_disable(mobileAdapter, mobSerialDisable);
	mobile_def_serial_enable(mobileAdapter, mobSerialEnable);
	mobile_def_config_read(mobileAdapter, mobConfigRead);
	mobile_def_config_write(mobileAdapter, mobConfigWrite);
	mobile_def_time_latch(mobileAdapter, mobTimeLatch);
	mobile_def_time_check_ms(mobileAdapter, mobTimeCheck);
	mobile_def_sock_open(mobileAdapter, mobSockOpen);
	mobile_def_sock_close(mobileAdapter, mobSockClose);
	mobile_def_sock_connect(mobileAdapter, mobSockConnect);
	mobile_def_sock_listen(mobileAdapter, mobSockListen);
	mobile_def_sock_accept(mobileAdapter, mobSockAccept);
	mobile_def_sock_send(mobileAdapter, mobSockSend);
	mobile_def_sock_recv(mobileAdapter, mobSockRecv);
	mobile_def_update_number(mobileAdapter, mobUpdateNumber);

	int dev = mobileSettings.device >= MOBILE_ADAPTER_BLUE && mobileSettings.device <= MOBILE_ADAPTER_RED ? mobileSettings.device : MOBILE_ADAPTER_BLUE;
	mobile_config_set_device(mobileAdapter, (enum mobile_adapter_device) dev, true);
	struct mobile_addr a;
	if (mobParseAddr(mobileSettings.dns1, MOBILE_DNS_PORT, &a)) mobile_config_set_dns(mobileAdapter, &a, MOBILE_DNS1);
	if (mobParseAddr(mobileSettings.dns2, MOBILE_DNS_PORT, &a)) mobile_config_set_dns(mobileAdapter, &a, MOBILE_DNS2);
	if (mobParseAddr(mobileSettings.relay, MOBILE_DEFAULT_RELAY_PORT, &a)) mobile_config_set_relay(mobileAdapter, &a);
	mobile_start(mobileAdapter);

	mobileNextByte = MOBILE_SERIAL_IDLE_BYTE;
	mobileNextWord = MOBILE_SERIAL_IDLE_WORD;
	if (core->platform(core) == mPLATFORM_GBA) {
		struct GBA* gba = core->board;
		memset(&mobileGbaDriver, 0, sizeof(mobileGbaDriver));
#ifdef MGBA_DEV
		mobileGbaDriver.handlesMode = mobGbaHandles;
		mobileGbaDriver.connectedDevices = mobGbaConnected;
		mobileGbaDriver.start = mobGbaStart;
		mobileGbaDriver.finishNormal8 = mobGbaFinish8;
		mobileGbaDriver.finishNormal32 = mobGbaFinish32;
		GBASIOSetDriver(&gba->sio, &mobileGbaDriver);
#else
		mobileGbaDriver.init = mobGbaInit;
		mobileGbaDriver.deinit = mobGbaDeinit;
		mobileGbaDriver.load = mobGbaLoad;
		mobileGbaDriver.unload = mobGbaUnload;
		mobileGbaDriver.writeRegister = mobGbaWriteRegister;
		GBASIOSetDriver(&gba->sio, &mobileGbaDriver, SIO_NORMAL_8);
		GBASIOSetDriver(&gba->sio, &mobileGbaDriver, SIO_NORMAL_32);
#endif
	} else {
		struct GB* gb = core->board;
		memset(&mobileGbDriver, 0, sizeof(mobileGbDriver));
		mobileGbDriver.init = mobGbInit;
		mobileGbDriver.deinit = mobGbDeinit;
		mobileGbDriver.writeSB = mobGbWriteSB;
		mobileGbDriver.writeSC = mobGbWriteSC;
		GBSIOSetDriver(&gb->sio, &mobileGbDriver);
	}
	mobileActive = true;
	runAhead = 0; /* 先読みで同じバイトを 2 回送らないようにする */
	LOGI("モバイルアダプタ GB をつなぎました（%s）", core->platform(core) == mPLATFORM_GBA ? "GBA" : "GB");
}

static void mobileFrame(void) {
	if (mobileActive) {
		mobile_loop(mobileAdapter);
		if (mobileConfigDirty) {
			mobileConfigSave();
		}
	}
}

static void mobileStop(void) {
	if (!mobileActive) {
		return;
	}
	if (core && core->platform(core) == mPLATFORM_GB) {
		struct GB* gb = core->board;
		GBSIOSetDriver(&gb->sio, NULL);
	} else if (core && core->platform(core) == mPLATFORM_GBA) {
		struct GBA* gba = core->board;
#ifdef MGBA_DEV
		GBASIOSetDriver(&gba->sio, NULL);
#else
		GBASIOSetDriver(&gba->sio, NULL, SIO_NORMAL_8);
		GBASIOSetDriver(&gba->sio, NULL, SIO_NORMAL_32);
#endif
	}
	atomic_store(&mobileSerialOn, false);
	mobile_stop(mobileAdapter);
	mobileConfigSave();
	for (int i = 0; i < MOBILE_MAX_CONNECTIONS; ++i) {
		mobSockClose(NULL, (unsigned) i);
	}
	free(mobileAdapter);
	mobileAdapter = NULL;
	mobileActive = false;
}

/* 自分の番号（中継サーバーにつないだときに決まる）・相手の番号 */
JNIEXPORT jstring JNICALL JNI_FN(getMobileNumbers)(JNIEnv* env, jclass clazz) {
	(void) clazz;
	char buf[MOBILE_MAX_NUMBER_SIZE * 2 + 8];
	pthread_mutex_lock(&mobileNumberLock);
	snprintf(buf, sizeof(buf), "%s\n%s", mobileNumberUser, mobileNumberPeer);
	pthread_mutex_unlock(&mobileNumberLock);
	return (*env)->NewStringUTF(env, mobileActive ? buf : "");
}

/* android.mobile* の設定を読む */
static bool extrasParse(const char* k, const char* v) {
	if (!strcmp(k, "mobile")) mobileSettings.enabled = atoi(v) != 0;
	else if (!strcmp(k, "mobileDevice")) mobileSettings.device = atoi(v);
	else if (!strcmp(k, "mobileDns1")) snprintf(mobileSettings.dns1, sizeof(mobileSettings.dns1), "%s", v);
	else if (!strcmp(k, "mobileDns2")) snprintf(mobileSettings.dns2, sizeof(mobileSettings.dns2), "%s", v);
	else if (!strcmp(k, "mobileRelay")) snprintf(mobileSettings.relay, sizeof(mobileSettings.relay), "%s", v);
	else if (!strcmp(k, "mobileConfig")) snprintf(mobileSettings.configPath, sizeof(mobileSettings.configPath), "%s", v);
	else return false;
	return true;
}

static void extrasReset(void) {
	memset(&mobileSettings, 0, sizeof(mobileSettings));
	mobileSettings.device = MOBILE_ADAPTER_BLUE;
}

/* 1 フレームごと（画面に出すフレームのとき） */
static void extrasFrame(bool shown) {
	mobileFrame();
	if (shown) {
		scriptFrame();
	}
}

static void extrasAfterLoad(void) {
	mobileStart();
}

static void extrasUnload(void) {
	scriptStopLocked();
	gdbShutdownLocked();
	mobileStop();
}

#endif
