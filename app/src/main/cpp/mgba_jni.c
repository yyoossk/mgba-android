/*
 * mGBA for Android - ネイティブ部
 * mGBA 本体（external/mgba）を使って GBA / GB / GBC を動かす。
 *   映像 : OpenGL ES 2（ドット・くっきり・なめらか、前フレーム合成、液晶の色の再現）
 *   音声 : AAudio（48kHz ステレオ、低遅延）
 *   進行 : 専用スレッドで 1 フレームずつ実行し、音の再生量に合わせて進める
 *   その他: セーブ種類・時計の指定、チート、巻き戻し、ランアヘッド、センサー類、メモリ検索
 */
#ifndef _GNU_SOURCE
#define _GNU_SOURCE
#endif
#include <jni.h>
#include <pthread.h>
#include <sched.h>
#include <stdatomic.h>
#include <stdarg.h>
#include <strings.h>
#include <stdbool.h>
#include <stdint.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>
#include <time.h>
#include <unistd.h>
#include <fcntl.h>
#include <dlfcn.h>
#include <sys/prctl.h>
#include <sys/resource.h>
#include <sys/stat.h>
#include <sys/syscall.h>
#ifdef __ANDROID__
#include <sys/system_properties.h>
#endif

#ifdef __ANDROID__
#include <android/log.h>
#include <android/native_window.h>
#include <android/native_window_jni.h>
#include <aaudio/AAudio.h>
#include <EGL/egl.h>
#include <GLES2/gl2.h>
#ifdef USE_SWAPPY
#include <swappy/swappyGL.h>
#endif
#define LOGI_RAW(...) __android_log_print(ANDROID_LOG_INFO, "mGBA", __VA_ARGS__)
#else
#define LOGI_RAW(...) (fprintf(stderr, __VA_ARGS__), fputc('\n', stderr))
#endif

#include <mgba/core/core.h>
#include <mgba/core/config.h>
#ifdef MGBA_DEV
/* mGBA 開発版（0.11 系）：音声は mAudioBuffer で受け取り、48kHz に変換する */
#include <mgba-util/audio-buffer.h>
#include <mgba-util/audio-resampler.h>
#else
#include <mgba/core/blip_buf.h>
#endif
#include <mgba/core/cheats.h>
#include <mgba/core/log.h>
#include <mgba/core/rewind.h>
#include <mgba/core/serialize.h>
#include <mgba/gba/interface.h>
#include <mgba/internal/gba/gba.h>
#include <mgba/internal/gba/overrides.h>
#include <mgba/internal/gba/savedata.h>
#include <mgba/internal/gba/cart/gpio.h>
#include <mgba/internal/gb/gb.h>
#include <mgba/internal/gb/overrides.h>
#include <mgba/core/lockstep.h>
#ifndef MGBA_DEV
#include <mgba/internal/gba/sio/lockstep.h>
#include <mgba/internal/gb/sio/lockstep.h>
#endif
#include <mgba/internal/gba/sio.h>
#include <mgba/internal/gb/sio.h>
#include <mgba/internal/gb/io.h>
#include <mgba/internal/gba/io.h>
#include <sys/socket.h>
#include <netinet/in.h>
#include <netinet/tcp.h>
#include <arpa/inet.h>
#include <netdb.h>
#include <poll.h>
#include <errno.h>
#include <mgba-util/patch.h>
#include <mgba-util/vfs.h>


/* ---------- mGBA 安定版（0.10）と開発版（0.11 系）の違いを吸収する ---------- */
#ifdef MGBA_DEV
typedef mColor color_t;
#define SAVEDATA_AUTODETECT GBA_SAVEDATA_AUTODETECT
#define SAVEDATA_FORCE_NONE GBA_SAVEDATA_FORCE_NONE
#define SAVEDATA_SRAM GBA_SAVEDATA_SRAM
#define SAVEDATA_FLASH512 GBA_SAVEDATA_FLASH512
#define SAVEDATA_FLASH1M GBA_SAVEDATA_FLASH1M
#define SAVEDATA_EEPROM GBA_SAVEDATA_EEPROM
#define SAVEDATA_EEPROM512 GBA_SAVEDATA_EEPROM512
#define SavedataType GBASavedataType
#define IDLE_LOOP_NONE GBA_IDLE_LOOP_NONE
#define mPERIPH_GBA_BATTLECHIP_GATE mPERIPH_GBA_LINK_PORT
#define CORE_VIDEO_SIZE(c, w, h) (c)->currentVideoSize((c), (w), (h))
#define REWIND_RESTORE(ctx, c) mCoreRewindRestore((ctx), (c), 1)
static void coreGetTitle(struct mCore* c, char* out) {
	struct mGameInfo info;
	memset(&info, 0, sizeof(info));
	c->getGameInfo(c, &info);
	memcpy(out, info.title, sizeof(info.title));
}
static void coreGetCode(struct mCore* c, char* out) {
	struct mGameInfo info;
	memset(&info, 0, sizeof(info));
	c->getGameInfo(c, &info);
	memcpy(out, info.code, sizeof(info.code));
}
#else
#define CORE_VIDEO_SIZE(c, w, h) (c)->desiredVideoDimensions((c), (w), (h))
#define REWIND_RESTORE(ctx, c) mCoreRewindRestore((ctx), (c))
static void coreGetTitle(struct mCore* c, char* out) {
	c->getGameTitle(c, out);
}
static void coreGetCode(struct mCore* c, char* out) {
	c->getGameCode(c, out);
}
#endif

static bool audioSpatial = true; /* 立体音響（スペーシャライザー）を使ってよい */
static bool audioFloatOut = false; /* 32bit の浮動小数点で出す（ハイレゾ対応の端末・USB DAC 向け） */
static int outRate = 48000; /* 音の出力の周波数（端末のそのままの周波数に合わせる。違うと Android の中で変換されて遅れる） */
#define SAMPLE_RATE outRate
static int audioBursts = 2; /* 出力側のバッファ（バースト何回分か） */
static int audioLearnedBursts = 0; /* この出力先で前に覚えた、出力側のバッファ（バースト何回分か） */
static int audioLearnedFloor = 0;  /* この出力先で前に覚えた、音のたまりの下限 */
static int audioLearnedFloorGame = 0; /* このゲームで前に覚えた、音のたまりの下限（第27弾） */
static int audioCbBursts = 0;      /* 1 回の呼び出しで作る量（バースト何回分。0 = 端末まかせ。第27弾） */
static int audioCbFrames = 0;      /* 実際に頼んだ量（フレーム） */
static bool audioSplitCore = true; /* 音の出力のスレッドを、エミュレーションと別の CPU に（第27弾） */
static atomic_int emuCpuNow = -1;
static atomic_int audioCoreMoves = 0;
static atomic_bool drcOutputWanted = true;   /* 設定：出力側に残っている音も見て速さを合わせる（第29弾） */
static atomic_bool audioReopenFadeWanted = true; /* 設定：出力を開き直したら、なめらかにつなぐ（第29弾） */
static atomic_bool audioReopenFade = false;
static atomic_bool audioShared = false;          /* 今の出力が共有（独占で開けなかった） */
static atomic_bool audioExclusiveRetry = true;  /* 設定：共有なら 30 秒ごとに独占を試し直す（第32弾） */
static atomic_bool audioProbeRunning = false;
static atomic_int audioExclusiveRetries = 0;
static atomic_bool audioBackendFallback = true; /* 設定：止まり続けるなら AAudio ⇔ Oboe を切り替える（第29弾） */
static atomic_int audioBackendSwitches = 0;
static atomic_bool audioMlockWanted = true;     /* 設定：音のバッファをメモリーに固定する（第29弾） */
static atomic_bool volumeRamp = true;       /* 設定：音量・チャンネルの入切をなめらかに（第31弾） */
static atomic_bool huc3BeepWanted = true;   /* 設定：HuC3 のブザーを鳴らす（第31弾） */
static atomic_int huc3BeepLeft = 0, huc3BeepTone = 0, huc3Beeps = 0;
static unsigned turboNow = 0; /* v1.16.9：このフレームで連射が「押している」側のボタン（ボタンを入れ直す所すべてで足す） */
static atomic_uint turboHeld = 0;          /* 第31弾：連射のボタン（エミュの中でフレームに合わせて切り替える） */
static atomic_int turboRateFrames = 4;
static unsigned turboFrame = 0;
static atomic_llong gpuFrameNs = 0;          /* 第29弾：最後に測った GPU の時間（ns） */
static atomic_bool hintGpuWanted = true;     /* 設定：GPU の時間も Performance Hint に伝える */
static atomic_bool thermalLight = false;    /* 第29弾：端末が熱い（画面効果・音の補間・音の効果を軽く） */
static atomic_bool gfxWarmWanted = true;     /* 設定：ROM を読むあいだに GPU のドライバーを読み込む（第29弾） */
static atomic_bool romPrefaultWanted = true; /* 設定：ROM を先にメモリーへ読む（第29弾） */
static atomic_bool hintSpikeWanted = true;   /* 設定：急に重くなる前に CPU を上げてもらう（第29弾） */
static atomic_bool audioEarlyWanted = true;  /* 設定：音の出力を先に開く（第29弾） */
static bool audioSameCluster = true; /* 設定：音のスレッドはエミュと同じクラスターの別のコアへ（第29弾） */
static bool audioExtrasOn = true;    /* 設定：途切れやすいときだけ音を多めにためる（第27弾） */
static bool audioHeavyLearn = true;  /* 設定：重い場面を覚える（第27弾） */
#define MAX_W 256
#define MAX_H 224
#define RING_FRAMES 16384 /* ステレオ 1 組 = 1 フレーム（外部ディスプレイの遅れ合わせで多めにためることがある） */
#define AUDIO_MAX_FRAMES 6000 /* これ以上たまったら古い分を捨てる（遅延防止） */

/* ---------- ログ（アプリ内で見られるよう最近の分を残す） ---------- */
#define LOG_LINES 300
static char logLines[LOG_LINES][200];
static unsigned logHead = 0, logCount = 0;
static pthread_mutex_t logLock = PTHREAD_MUTEX_INITIALIZER;

static void addLog(const char* fmt, ...) __attribute__((format(printf, 1, 2)));
static void addLog(const char* fmt, ...) {
	char buf[200];
	va_list ap;
	va_start(ap, fmt);
	vsnprintf(buf, sizeof(buf), fmt, ap);
	va_end(ap);
	LOGI_RAW("%s", buf);
	time_t t = time(NULL);
	struct tm tmv;
	localtime_r(&t, &tmv);
	pthread_mutex_lock(&logLock);
	snprintf(logLines[logHead], sizeof(logLines[0]), "%02d:%02d:%02d %s", tmv.tm_hour, tmv.tm_min, tmv.tm_sec, buf);
	logHead = (logHead + 1) % LOG_LINES;
	if (logCount < LOG_LINES) {
		++logCount;
	}
	pthread_mutex_unlock(&logLock);
}
#define LOGI(...) addLog(__VA_ARGS__)
#define LOGE(...) addLog(__VA_ARGS__)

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
static atomic_int fastForward = 0; /* 0 = 通常、2〜8 = 倍速、FF_MAX = できるだけ速く（RetroArch のターボと同じ） */
#define FF_MAX 99
static atomic_bool ffSoundOn = true; /* 早送り（ターボ）中も音を出す（高さを変えずに速めて鳴らす） */
static atomic_int slowPercent = 100; /* スローモーション：100 = 通常、50 = 半分の速さ、25 = 4 分の 1 */
static atomic_bool slowSoundOn = true; /* 設定：スロー中も音を鳴らす（高さを変えずにゆっくり） */
static atomic_bool rewindSound = false; /* 設定：巻き戻し中に逆再生の音を鳴らす */
static atomic_bool dcCutOn = true;      /* 設定：直流を切る */
static atomic_bool audioStartBoost = true; /* 設定：起動直後は音を多めにためる */
static atomic_bool drcAlways = true;    /* 設定：いつも音の速さを少しだけ合わせる */
static atomic_bool audioShrinkWanted = true; /* 設定：しばらく途切れなければ出力のバッファを小さく戻す（第28弾） */
static atomic_bool udWanted = false;      /* 設定：音が途切れたときの前後を記録する（第28弾） */
static char udDir[512] = "";              /* 記録を書き出す場所 */
static int16_t* udAudio = NULL;           /* 出した音（ステレオ） */
static char glCacheDir[512] = "";          /* GL のプログラムを覚えておく場所（第28弾） */
static atomic_bool glBinCache = true;      /* 設定 */
static atomic_int glBinHits = 0;
static atomic_bool rewindThreaded = true;  /* 設定：巻き戻しの差分を別のスレッドで作る（第28弾） */
static atomic_bool stateAsync = true;     /* 設定：ステートのファイルへの書き込みを別のスレッドで（第28弾） */
static atomic_bool drcClockWanted = true; /* 設定：音の出口の本当の速さに合わせる（第28弾） */
static atomic_bool audioDiag = false;     /* v1.16.11：音の診断ログ（android.audioDiag。既定オフ） */
static int64_t diagCbLastNs = 0;          /* 診断：前のコールバックの時刻 */
static int diagCbMaxGapMs = 0;            /* 診断：この区間のコールバック間隔の最大（ms） */
static FILE* diagFile = NULL;             /* v1.16.13：診断の書き出し先（記録フォルダの audio_diag.txt。設定オンのときだけ開く） */
static int64_t diagFileStartNs = 0;       /* 診断：ファイルを書き始めた時刻（経過秒の表示用） */
static bool diagOpenLogged = false;       /* 診断：今開いている出力について「開いたときの記録」を書いたか */
static unsigned diagMinFill = 0xFFFFFFFFu; /* 診断：この 5 秒で、リングのたまりがいちばん少なかったとき */
static atomic_bool audioWatchdog = true; /* 設定：音の出力が止まったら開き直す */
static atomic_bool audioPowerSaving = false; /* 電池が少ないとき：省電力の出し方 */
static atomic_int audioDeviceId = 0;    /* 出力先を固定（0 = 固定しない） */
static atomic_bool audioUsageMedia = false; /* USB DAC でそのまま出すとき（Android が手を加えないのはメディアの音だけ） */
static atomic_int audioXrunTotal = 0;
static atomic_llong audioCbLastNs = 0;  /* 音の出力のコールバックが最後に呼ばれた時刻 */
static atomic_bool saveBoostOn = true;  /* 設定：ステートセーブの前に音を多めにためる */
static atomic_bool audioOn = true;

#ifdef __ANDROID__
/* 画面（Surface）の受け渡し。GL を使うのはエミュレーションのスレッドだけ */
static pthread_mutex_t winLock = PTHREAD_MUTEX_INITIALIZER;
static pthread_cond_t winCond = PTHREAD_COND_INITIALIZER;
static ANativeWindow* window = NULL;        /* 今使っている画面 */
static ANativeWindow* pendingWindow = NULL; /* 差し替え待ちの画面 */
#endif
static atomic_bool windowPending = false;
static atomic_int filterMode = 1;     /* 0 = ドット、1 = くっきり、2 = なめらか */
static atomic_int colorFormula = 0;   /* 液晶の色の式（LCD_FUNCS を見る） */
static atomic_int colorTone = 0;      /* 色の仕上げ：0 = そのまま、1 = 有機EL向け、2 = 鮮やか、3 = 明るく */
static atomic_int colorMode = 0;      /* 0 = そのまま、1 = 液晶の色を再現 */
static atomic_bool frameBlend = false; /* 前のフレームと混ぜる（点滅表現のチラつき防止） */
static atomic_bool powerSave = false; /* 省電力：画面の更新を半分にする */

/* ゲームごとの設定（loadGame で受け取る） */
static int userSaveType = SAVEDATA_AUTODETECT;
static int userHardware = 0;          /* 追加する周辺機器（HW_*） */
static int userRtcMode = 0;           /* 0 = 自動、1 = 時計を強制的に有効 */
static int64_t userRtcOffsetMs = 0;
static int runAhead = 0;              /* 0〜2 フレーム */
static int minSyncFrames = 0;         /* v1.14.4：音の余裕の下限（ミリ秒。ゲームボーイは 128ms） */
static int minSyncAbsFrames = 0;      /* 上をフレーム数にしたもの */
static bool rewindEnabled = false;
static atomic_bool rewinding = false;
static int audioSyncFrames = 2400;    /* 音がこれだけたまっていたら次のフレームを待つ */
static int audioPrefillFrames = 1600; /* 途切れたら、これだけたまるまで無音で待つ */
static bool preferBigCores = true;

/* features.c（最後で読み込む）の前方宣言 */
static struct mCore* aheadCore;
static color_t* aheadVideo;
static bool aheadValid;
static atomic_int ghostLevel;    /* 前のフレームと混ぜる強さ 0〜3 */
static atomic_int screenEffect;  /* 0 = なし、1 = 液晶の格子、2 = 走査線、3 = 輪郭なめらか、4 = ブラウン管、5 = xBR 風、6 = HQ2x 風、
                                   7 = xBR（本格）、8 = 2 段の高精細拡大（xBR を 2 回）、9 = FSR 方式（拡大＋輪郭強調）、10 = 液晶（サブピクセル） */
static atomic_int lcdOverdrive = 0; /* 設定：液晶のオーバードライブ（0 = なし、1 = 弱、2 = 強） */
static atomic_int fxLightLeft = 0;         /* 重い場面：この数のフレームのあいだ、高画質の拡大（7〜9）を外す */
static atomic_bool fxAutoLight = true;      /* 設定：重い場面では画面効果を軽くする */
static unsigned fxLightUnderruns = 0;
/* 今使う画面効果（重い場面では 7〜9 を外す） */
static int fxEffective(void) {
	int f = atomic_load(&screenEffect);
	if (f >= 7 && f <= 9 && (atomic_load(&fxLightLeft) > 0 || atomic_load(&thermalLight))) {
		return 0;
	}
	return f;
}
static bool frameInterp = false;  /* 120Hz の画面で、前の絵と今の絵の間の絵をはさむ */
static void audioPostProcess(int16_t* s, unsigned frames);
/* lat29.c（第29弾） */
static void romPrefaultStart(void);
static void romPrefaultStop(void);
static void hintSpike(const char* why);
static void audioEarlyStart(void);
static void audioEarlyFinish(void);
static void audioEarlyAbort(void);
static void gfxWarmStart(void);
static void gfxWarmJoin(void);
static void audioSink(int16_t* s, unsigned frames, bool keep);
static void audioReportMmap(void* s);
static const color_t* avDelay(const color_t* src);
static const color_t* avCurrent(const color_t* src);
static unsigned inputHookKeys(unsigned k);
static void inputHookPresented(void);
static void drcUpdate(void);
static void audioAutoTuneUpdate(void);
static void fxLoadCheck(void);
static void audioWatchdogCheck(void);
static int audioAutoFloorNow(void);
static void audioTempBoost(int amount, int frames);
static void audioExtrasReset(void);
static void heavyKeysFromString(const char* s);
static void printerUpdate(void);
static void aheadUpdate(void);
static void aheadBegin(void);
static void skipNextFrameDraw(struct mCore* c);
/* compat3.c（スリープ・プリフェッチ・HALT バグ・時計の進み方など） */
static bool c3Parse(const char* k, const char* v);
static void c3Reset(void);
static void rfSave(void);
static void c3AfterLoad(void);
static void c3BeforeFrame(void);
static bool c3SleepWait(void);
static void c3RtcApply(void);
static void c3AfterReset(void);
/* latency.c（重い場面を覚える・半フレーム入力） */
static int64_t hsFrame(int64_t workNs);
static bool halfFrameRun(void);
static bool latParse(const char* k, const char* v);
static void latReset(void);
static void hsLoad(const char* savePath);
static void hsSave(void);
static void extraParse(const char* k, const char* v);
/* extras.c（Lua スクリプト・GDB・モバイルアダプタ GB） */
static bool extrasParse(const char* k, const char* v);
static void extrasReset(void);
static void extrasFrame(bool shown);
static void extrasAfterLoad(void);
static void extrasUnload(void);
static bool gdbRunFrame(void);
static void gdbWake(void);
static void scriptReset(void);
static void raFrame(void);
static bool raHardcoreBlocks(void);
/* gbextra.c（起動時のボタンで色・SGB の色を覚える・液晶の残像・色の種類） */
static void gbxFrame(unsigned rawKeys);
static unsigned gbxKeys(unsigned k);
static const color_t* lcdGhost(const color_t* src, bool newFrame);
static float colorKindNow(void);
static void gbxUnload(void);
static bool hwWanted(void);
static int64_t nowNs(void);
static void sleepUntil(int64_t target);
static void dirtyReset(void);
/* perf.c（遅延を減らす・軽くする） */
static void latchAttach(void);
static void latchFrameBegin(unsigned k);
static void latchFrameEnd(void);
static void probeStepFrame(void);
static void frameDelayAutoUpdate(int64_t workNs);
static void audioWakeFromCallback(void);
static void audioWaitForRoom(int64_t timeoutNs);
static inline void copyRowOpaque(uint32_t* dst, const uint32_t* src, unsigned n);
static bool perfParse(const char* k, const char* v);
static void perfReset(void);
static void perfUnload(void);
static void undoRemember(void);
static void undoForget(void);
static void hwEnable(void);
static void hwDisable(void);
static void hwReadback(void);
static bool hwActive(void);
static void hwBlackCheck(int sw, int sh);
#if defined(__ANDROID__) && defined(BUILD_GLES3)
static GLuint hwTexture(void);
static int hwTexScale(void);
static void hwRestoreState(void);
static bool hwContextEs3;
static atomic_bool hwReadbackWanted;
#endif
static void extraReset(void);
static void extraApplyOverrides(void);
static void extraAfterLoad(const char* romPath, char** patches, int patchCount);
static void extraUnload(void);
static void sgbbCompose(unsigned* w, unsigned* h); /* sgbborder.c：ほかの機種でもスーパーゲームボーイの枠 */
static void sgbbStop(void);
struct ExtraConfig;
static int extraVideoSync(void);
static int extraFrameDelay(void);
static bool extraBfi(void);
static bool extraFrontBuffer(void);
static atomic_llong inputChangedAt;
static atomic_bool inputPending;

/* ---------- 音声リングバッファ（1 生産者 / 1 消費者） ---------- */
static int16_t ring[RING_FRAMES * 2];
static atomic_uint ringRead = 0, ringWrite = 0;
static atomic_bool audioBuffering = true; /* 途切れたあと、たまるのを待っている */
static atomic_bool audioReady = false;    /* 音声出力が動いている */
static atomic_uint clearCount = 0;        /* 一時停止の解除・ステートロードなどで音を捨てた回数 */
static atomic_uint underruns = 0;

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

static void gpuHeadroomPoll(void);
/* 高画質の拡大（7〜9）を使っていて音が途切れたら、30 秒だけ外して軽くする（音を優先） */
static void fxLoadCheck(void) {
	gpuHeadroomPoll(); /* Android 16：GPU の余裕が少なければ先に軽くする */
	int left = atomic_load(&fxLightLeft);
	if (left > 0) {
		atomic_store(&fxLightLeft, left - 1);
	}
	unsigned u = atomic_load(&underruns);
	if (u != fxLightUnderruns) {
		fxLightUnderruns = u;
		int f = atomic_load(&screenEffect);
		if (atomic_load(&fxAutoLight) && f >= 7 && f <= 9 && !atomic_load(&fastForward)) {
			if (left <= 0) {
				LOGI("重い場面なので、しばらく高画質の拡大を外します");
			}
			atomic_store(&fxLightLeft, 1800);
		}
	}
}

#define AUDIO_FADE 240 /* 途切れたあと、音を上げていくフレーム数（5ms） */
#define PLC_HIST 1024  /* 途切れたときに続けて鳴らすための、直前の音（約 21ms） */
#define PLC_LEN 480    /* 途切れたとき、直前の波をくり返しながら 0 まで下げる長さ（10ms） */
static int16_t lastOutL = 0, lastOutR = 0;
static int fadeInLeft = 0;
static int16_t plcHist[PLC_HIST * 2]; /* 出した音の最後の部分（輪になっている） */
static unsigned plcHistPos = 0;       /* 次に書く位置 */
static unsigned plcPeriod = 0;        /* くり返す長さ（波の周期に合わせる。0 = まだ決めていない） */
static unsigned plcPhase = 0;
static int plcLeft = 0;               /* 下げ終わるまでの残り */
static atomic_int plcCount = 0;       /* 途切れを埋めた回数（統計） */
static atomic_int stretchCount = 0;   /* たまりが少なくて、少しゆっくり鳴らした回数（統計） */
static double stretchFrac = 0;        /* ゆっくり鳴らすときの、次に読む位置の端数 */
static bool stretchOn = false;
static bool shrinkOn = false;
static atomic_bool audioStretchEnabled = true; /* 設定：たまりが少ないとき、少しゆっくり鳴らして途切れを防ぐ */
static atomic_bool audioPlcEnabled = true;     /* 設定：途切れたとき、直前の音でなめらかに埋める */

static void plcRemember(const int16_t* s, unsigned n) {
	for (unsigned i = 0; i < n; ++i) {
		plcHist[plcHistPos * 2] = s[i * 2];
		plcHist[plcHistPos * 2 + 1] = s[i * 2 + 1];
		plcHistPos = (plcHistPos + 1) % PLC_HIST;
	}
}

/* 直前の音で、波の形がいちばん合うくり返しの長さ（2.5ms〜10ms）を探す */
static unsigned plcFindPeriod(void) {
	const unsigned win = 256;
	unsigned best = 480;
	int64_t bestScore = INT64_MIN;
	for (unsigned p = 120; p <= 480; p += 4) {
		int64_t sc = 0;
		for (unsigned i = 0; i < win; i += 2) {
			unsigned a = (plcHistPos + PLC_HIST - 1 - i) % PLC_HIST;
			unsigned b = (plcHistPos + PLC_HIST - 1 - i - p) % PLC_HIST;
			sc += (int64_t) plcHist[a * 2] * plcHist[b * 2] + (int64_t) plcHist[a * 2 + 1] * plcHist[b * 2 + 1];
		}
		if (sc > bestScore) {
			bestScore = sc;
			best = p;
		}
	}
	return best;
}

/* 途切れた分を埋める 1 フレーム（直前の 1 周期をくり返しながら下げる。使えないときは 0 へなめらかに） */
static void plcNext(int16_t* l, int16_t* r) {
	if (plcLeft > 0 && plcPeriod) {
		unsigned idx = (plcHistPos + PLC_HIST - plcPeriod + plcPhase) % PLC_HIST;
		int g = plcLeft; /* PLC_LEN → 0 */
		int sl = plcHist[idx * 2], sr = plcHist[idx * 2 + 1];
		/* つなぎ目の最初の 32 フレームは、最後に出した音から少しずつ移る */
		int k = PLC_LEN - plcLeft;
		if (k < 32) {
			sl = (lastOutL * (32 - k) + sl * k) / 32;
			sr = (lastOutR * (32 - k) + sr * k) / 32;
		}
		*l = (int16_t) (sl * g / PLC_LEN);
		*r = (int16_t) (sr * g / PLC_LEN);
		plcPhase = (plcPhase + 1) % plcPeriod;
		--plcLeft;
		return;
	}
	lastOutL = (int16_t) (lastOutL * 15 / 16);
	lastOutR = (int16_t) (lastOutR * 15 / 16);
	*l = lastOutL;
	*r = lastOutR;
}

static void plcStart(void) {
	if (plcLeft > 0 || fadeInLeft > 0) {
		return; /* もう埋めている／上げている途中：続ける */
	}
	if (atomic_load(&audioPlcEnabled)) {
		plcPeriod = plcFindPeriod();
		plcPhase = 0;
		plcLeft = PLC_LEN;
		atomic_fetch_add(&plcCount, 1);
	} else {
		plcLeft = 0;
	}
}

/* たまりが少ないとき：2% ゆっくり読んで（耳では分からない）、途切れる前に追いつく時間をかせぐ */
static unsigned ringPopStretch(int16_t* out, unsigned frames, double step) {
	unsigned r = atomic_load(&ringRead);
	unsigned w = atomic_load(&ringWrite);
	unsigned avail = w - r;
	unsigned made = 0;
	double pos = stretchFrac;
	while (made < frames) {
		unsigned i0 = (unsigned) pos;
		if (i0 + 1 >= avail) {
			break;
		}
		double f = pos - i0;
		unsigned a = (r + i0) % RING_FRAMES, b = (r + i0 + 1) % RING_FRAMES;
		out[made * 2] = (int16_t) (ring[a * 2] * (1 - f) + ring[b * 2] * f);
		out[made * 2 + 1] = (int16_t) (ring[a * 2 + 1] * (1 - f) + ring[b * 2 + 1] * f);
		++made;
		pos += step;
	}
	unsigned used = (unsigned) pos;
	if (used > avail) {
		used = avail;
	}
	stretchFrac = pos - used;
	atomic_store(&ringRead, r + used);
	return made;
}

/* 音声出力のコールバックの中身（テストからも使う） */
static void udCapture(const int16_t* out, unsigned n);
static void udFrame(int64_t workNs);
static bool udDumpNow(const char* path);
static atomic_bool audioShrinkForce = false; /* v1.11.12：たまりすぎ：捨てずに少し速く鳴らして減らす */

/*
 * v1.16.9：RetroArch と同じ素直な読み出し（ゲームボーイで使う）。
 *   これまでは、出力が 1ms でも足りないと「途切れた」として、たまりが 2/3（約 85ms）に戻るまで音を止めていた。
 *   ほんの少しの不足が 85ms の無音になり、ブツッと聞こえていた。
 *   RetroArch は足りない分だけを埋めて、すぐ次の音を続ける。ここでも同じにする（足りない分は直前の値を保つ＝波が止まるだけで、段差の音が出ない）
 */
static atomic_bool audioRaMode = false;
static bool raPrevGap = false; /* 直前の呼び出しで音が足りなかった（つなぎ目をなめらかにするため） */
static void audioFillRa(int16_t* out, unsigned numFrames) {
	unsigned got = 0;
	if (atomic_load(&audioOn) && !atomic_load(&paused) && (!atomic_load(&fastForward) || atomic_load(&ffSoundOn)) && (!atomic_load(&rewinding) || atomic_load(&rewindSound))) {
		/* v1.16.10：audioBuffering（止めた・読み直したあと、少し たまるまで待つ印）を RA 方式でも正しく使う。
		 *   v1.16.9 では RA 方式の読み出しがこの印を一切触らなかったのに、印は ringClear と初期値で立つため、
		 *   ゲームボーイでは永遠に立ったままになり、updateAutoFrameskip が「追いついていない」と誤解し続けて
		 *   フレームスキップが 2 に張り付いていた。あわせて、再開直後は たまるまで待つ本来の働きもしていなかった。
		 *   遊んでいる最中の少しの不足では印を立てない（v1.16.9 の直し＝85ms の無音にしない、はそのまま守る） */
		if (atomic_load(&audioBuffering)) {
			if (ringAvail() >= (unsigned) audioPrefillFrames) {
				atomic_store(&audioBuffering, false);
			}
		}
		if (!atomic_load(&audioBuffering)) {
			got = ringPop(out, numFrames);
			if (got < numFrames && atomic_load(&audioReady)) {
				atomic_fetch_add(&underruns, 1);
			}
		}
	}
	if (got > 0) {
		if (raPrevGap) {
			/* 足りない所を埋めた直後のつなぎ目：直前に出した値から短くなめらかに本物の音へ移る。
			 *   いきなり戻ると段差になり「ブツッ」と鳴る（埋める側だけでなく、戻る側にも段差があった） */
			int16_t fromL = lastOutL, fromR = lastOutR;
			unsigned n = got < 64 ? got : 64; /* 約 1.3ms */
			for (unsigned i = 0; i < n; ++i) {
				int t = (int) i + 1;
				out[i * 2] = (int16_t) (fromL + (out[i * 2] - fromL) * t / (int) n);
				out[i * 2 + 1] = (int16_t) (fromR + (out[i * 2 + 1] - fromR) * t / (int) n);
			}
		}
		lastOutL = out[(got - 1) * 2];
		lastOutR = out[(got - 1) * 2 + 1];
	}
	raPrevGap = got < numFrames;
	for (unsigned i = got; i < numFrames; ++i) {
		/* 足りない分：直前の値からゆっくり 0 へ（いきなり 0 にしない） */
		lastOutL = (int16_t) (lastOutL - lastOutL / 64);
		lastOutR = (int16_t) (lastOutR - lastOutR / 64);
		out[i * 2] = lastOutL;
		out[i * 2 + 1] = lastOutR;
	}
	udCapture(out, numFrames);
	audioWakeFromCallback();
}

static void audioFill(int16_t* out, unsigned numFrames) {
	if (atomic_load(&audioRaMode)) {
		audioFillRa(out, numFrames);
		return;
	}
	unsigned got = 0;
	if (atomic_exchange(&audioReopenFade, false)) {
		/* 第29弾：出力を開き直した直後：前の出力の最後の波をくり返しながら、新しい音へ短く入れ替える */
		plcStart();
		fadeInLeft = AUDIO_FADE;
	}
	if (atomic_load(&audioOn) && !atomic_load(&paused) && (!atomic_load(&fastForward) || atomic_load(&ffSoundOn)) && (!atomic_load(&rewinding) || atomic_load(&rewindSound))) {
		if (atomic_load(&audioBuffering)) {
			/* 途切れた直後は少したまるまで待つ（ブツ切れの連続を防ぐ） */
			if (ringAvail() >= (unsigned) audioPrefillFrames) {
				atomic_store(&audioBuffering, false);
			}
		}
		if (!atomic_load(&audioBuffering)) {
			unsigned avail = ringAvail();
			/* たまりが 1 回分の 2 倍より少ない：少しゆっくり鳴らす（足りるようになったら戻す） */
			bool low = atomic_load(&audioStretchEnabled) && !atomic_load(&fastForward) && avail < numFrames * 2 + 96;
			if (low && !stretchOn) {
				stretchOn = true;
				stretchFrac = 0;
				atomic_fetch_add(&stretchCount, 1);
			} else if (stretchOn && avail > numFrames * 3) {
				stretchOn = false;
			}
			/* たまりすぎ（遅れが増えた）：2% 速く鳴らして、聞こえないように少しずつ減らす */
			bool force = atomic_load(&audioShrinkForce);
			bool high = (atomic_load(&audioStretchEnabled) || force) && !atomic_load(&fastForward) && !stretchOn &&
				avail > (unsigned) (audioSyncFrames * 3 / 2) + numFrames * 2;
			if (high && !shrinkOn) {
				shrinkOn = true;
				stretchFrac = 0;
			} else if (shrinkOn && avail < (unsigned) audioSyncFrames + numFrames) {
				shrinkOn = false;
				atomic_store(&audioShrinkForce, false);
			} else if (force && !high && !shrinkOn) {
				atomic_store(&audioShrinkForce, false);
			}
			got = stretchOn ? ringPopStretch(out, numFrames, 0.98) : shrinkOn ? ringPopStretch(out, numFrames, 1.02) : ringPop(out, numFrames);
			if (fadeInLeft > 0) {
				/* 途切れたあとの再開：いきなり大きな音にせず、短く上げる。埋めていた音とは重ねて入れ替える */
				for (unsigned i = 0; i < got && fadeInLeft > 0; ++i, --fadeInLeft) {
					int g = AUDIO_FADE - fadeInLeft;
					int16_t pl = 0, pr = 0;
					if (plcLeft > 0) {
						plcNext(&pl, &pr);
					}
					out[i * 2] = (int16_t) ((out[i * 2] * g + pl * (AUDIO_FADE - g)) / AUDIO_FADE);
					out[i * 2 + 1] = (int16_t) ((out[i * 2 + 1] * g + pr * (AUDIO_FADE - g)) / AUDIO_FADE);
				}
				if (fadeInLeft == 0) {
					plcLeft = 0;
				}
			}
			if (got < numFrames) {
				atomic_store(&audioBuffering, true);
				atomic_fetch_add(&underruns, 1);
			}
		}
	}
	if (got > 0) {
		if (fadeInLeft == 0) {
			plcRemember(out, got);
		}
		lastOutL = out[(got - 1) * 2];
		lastOutR = out[(got - 1) * 2 + 1];
	}
	if (got < numFrames) {
		/* 足りない分：直前の波をくり返しながら 0 へ下げる（いきなり 0 にすると「プツ」と鳴る） */
		if (fadeInLeft > 0 && got > 0) {
			fadeInLeft = 0; /* 上げている途中で、また足りなくなった */
		}
		plcStart();
		for (unsigned i = got; i < numFrames; ++i) {
			plcNext(&out[i * 2], &out[i * 2 + 1]);
		}
		lastOutL = out[(numFrames - 1) * 2];
		lastOutR = out[(numFrames - 1) * 2 + 1];
		fadeInLeft = AUDIO_FADE;
	}
	udCapture(out, numFrames); /* 第28弾：途切れたときの前後を記録する（設定） */
	audioWakeFromCallback(); /* 音が減ったら、次のフレームを作るスレッドを起こす */
}

/* ---------- AAudio ---------- */
#ifdef __ANDROID__
static AAudioStream* audioStream = NULL;
static pthread_mutex_t audioLock = PTHREAD_MUTEX_INITIALIZER;
static int audioBurst = 0;
static atomic_int audioCbTid = 0; /* 音声出力のスレッド（CPU の性能のヒントに入れる） */
static int32_t audioLastXruns = 0; /* 出力が間に合わなかった回数（前に見たとき） */

static bool audioFloatNow = false;   /* 今の出力が浮動小数点か */

/* Oboe（oboe_out.cpp）の関数 */
int oboeOutOpen(int rate, int useFloat);
void oboeOutOptions(int powerSave, int deviceId, int usageMedia);
void oboeOutClose(void);
int oboeOutIsOpen(void);
int oboeOutIsFloat(void);
int oboeOutExclusive(void);
int oboeOutRate(void);
int oboeOutBurst(void);
int oboeOutIsOpenSL(void);
void oboeOutStart(void);
void oboeOutPause(void);
int oboeOutRunning(void);
int oboeOutBufferSize(void);
int oboeOutSetBufferSize(int frames);
int oboeOutXruns(void);
#ifndef USE_OBOE
/* Oboe をつないでいないとき（ビルドで見つからなかった）：開けない扱い → AAudio を直接使う */
int oboeOutOpen(int rate, int useFloat) { (void) rate; (void) useFloat; return 0; }
void oboeOutOptions(int powerSave, int deviceId, int usageMedia) { (void) powerSave; (void) deviceId; (void) usageMedia; }
void oboeOutClose(void) {}
int oboeOutIsOpen(void) { return 0; }
int oboeOutIsFloat(void) { return 0; }
int oboeOutExclusive(void) { return 0; }
int oboeOutRate(void) { return 0; }
int oboeOutBurst(void) { return 0; }
int oboeOutIsOpenSL(void) { return 0; }
void oboeOutStart(void) {}
void oboeOutPause(void) {}
int oboeOutRunning(void) { return 0; }
int oboeOutBufferSize(void) { return 0; }
int oboeOutSetBufferSize(int frames) { (void) frames; return 0; }
int oboeOutXruns(void) { return -1; }
#endif
static int audioBackend = 0;   /* 設定：0 = 自動（Android 8.1 以前は Oboe）、1 = AAudio、2 = Oboe */
static bool oboeNow = false;   /* 今 Oboe で出している */
static int sdkLevel(void) {
	char v[PROP_VALUE_MAX] = { 0 };
	__system_property_get("ro.build.version.sdk", v);
	return atoi(v);
}

static void audioRender(void* data, int32_t numFrames);
static aaudio_data_callback_result_t audioCallback(AAudioStream* stream, void* user, void* data, int32_t numFrames) {
	(void) stream;
	(void) user;
	audioRender(data, numFrames);
	return AAUDIO_CALLBACK_RESULT_CONTINUE;
}

static void* audioRestart(void* arg);
void mgbaOboeData(void* data, int frames, int isFloat);
void mgbaOboeData(void* data, int frames, int isFloat) {
	audioFloatNow = isFloat != 0;
	audioRender(data, frames);
}

void mgbaOboeDisconnected(void);
void mgbaOboeDisconnected(void) {
	pthread_t t;
	if (pthread_create(&t, NULL, audioRestart, NULL) == 0) {
		pthread_detach(t);
	}
}

/* 第27弾：音の出力のスレッドが、エミュレーションと同じ CPU で動いていたら、別の CPU に移す（取り合って遅れないように） */
static void audioCbAffinity(void) {
#if defined(__linux__) && defined(CPU_SET)
	static int64_t last = 0;
	/* v1.16.11：RA 方式（ゲームボーイ）でも別の CPU に移す。ゲーム側の設定では audioSplitCore=0 にしてあるが、
	 *   それは「RetroArch はしていない」という理由だった。実際は RetroArch も音の処理をエミュレーションと
	 *   別のスレッドで行い（audio_threaded_pipeline 既定オン）、音のスレッドの優先度も上げる（既定オン）。
	 *   同じ CPU で取り合うと、重い場面でコールバックが遅れて端末側が枯れる（XRUN）ので、RA 方式では移す */
	if (!audioSplitCore && !atomic_load(&audioRaMode)) return;
	int64_t now = nowNs();
	if (now - last < 500000000LL) return;
	last = now;
	int ec = atomic_load(&emuCpuNow);
	if (ec < 0 || sched_getcpu() != ec) return;
	long n = sysconf(_SC_NPROCESSORS_CONF);
	if (n < 2) return;
	/* 第29弾：同じ集まり（クラスター：最大周波数が同じコア）の別のコアを選ぶ（キャッシュを共有して速い。小さいコアに落ちない） */
	static long freq[64];
	static bool freqRead = false;
	if (!freqRead) {
		freqRead = true;
		for (int i = 0; i < 64 && i < n; ++i) {
			char path[96];
			snprintf(path, sizeof(path), "/sys/devices/system/cpu/cpu%d/cpufreq/cpuinfo_max_freq", i);
			FILE* f = fopen(path, "r");
			freq[i] = 0;
			if (f) {
				if (fscanf(f, "%ld", &freq[i]) != 1) freq[i] = 0;
				fclose(f);
			}
		}
	}
	cpu_set_t set;
	CPU_ZERO(&set);
	int same = 0;
	if (audioSameCluster && ec < 64 && freq[ec] > 0) {
		for (long i = 0; i < n && i < 64; ++i) {
			if (i != ec && freq[i] == freq[ec]) {
				CPU_SET((int) i, &set);
				++same;
			}
		}
	}
	if (!same) {
		CPU_ZERO(&set);
		for (long i = 0; i < n && i < CPU_SETSIZE; ++i) if (i != ec) CPU_SET((int) i, &set);
	}
	if (sched_setaffinity(0, sizeof(set), &set) == 0) atomic_fetch_add(&audioCoreMoves, 1);
#endif
}

static void timerSlackThisThread(void);
static void audioRender(void* data, int32_t numFrames) {
	int64_t cbNow = nowNs();
	atomic_store(&audioCbLastNs, cbNow);
	if (atomic_load(&audioDiag)) {
		/* 診断（既定オフ）：コールバックがどれだけ遅れたか（端末側の枯れの直接の証拠） */
		if (diagCbLastNs) {
			int gapMs = (int) ((cbNow - diagCbLastNs) / 1000000);
			if (gapMs > diagCbMaxGapMs) diagCbMaxGapMs = gapMs;
		}
		diagCbLastNs = cbNow;
	}
	if (!atomic_load(&audioCbTid)) {
		atomic_store(&audioCbTid, (int) syscall(SYS_gettid));
		timerSlackThisThread(); /* 第29弾 */
	}
	audioCbAffinity();
	if (audioFloatNow) {
		/* 浮動小数点：いったん 16bit で作ってから変える（細かい所はディザで丸めの雑音をならす） */
		static int16_t tmp[8192 * 2];
		static uint32_t seed = 22222;
		float* out = data;
		unsigned left = (unsigned) numFrames;
		while (left) {
			unsigned n = left > 8192 ? 8192 : left;
			audioFill(tmp, n);
			for (unsigned i = 0; i < n * 2; ++i) {
				seed = seed * 1664525u + 1013904223u;
				float d = ((float) (seed >> 9) / 8388608.f - 0.5f) * (1.f / 32768.f); /* 1/2 LSB のディザ */
				*out++ = tmp[i] * (1.f / 32768.f) + d;
			}
			left -= n;
		}
		return;
	}
	audioFill(data, (unsigned) numFrames);
}

/* ---- 出し方（AAudio を直接・Oboe）の違いをまとめる（audioLock の中で呼ぶ） ---- */
static bool outOpen(void) { return oboeNow ? oboeOutIsOpen() != 0 : audioStream != NULL; }
static void outStart(void) { if (oboeNow) oboeOutStart(); else if (audioStream) AAudioStream_requestStart(audioStream); }
static void outPause(void) { if (oboeNow) oboeOutPause(); else if (audioStream) AAudioStream_requestPause(audioStream); }
static bool outRunning(void) {
	if (oboeNow) return oboeOutRunning() != 0;
	if (!audioStream) return false;
	aaudio_stream_state_t st = AAudioStream_getState(audioStream);
	return st == AAUDIO_STREAM_STATE_STARTED || st == AAUDIO_STREAM_STATE_STARTING;
}
static int32_t outBufferSize(void) { return oboeNow ? oboeOutBufferSize() : audioStream ? AAudioStream_getBufferSizeInFrames(audioStream) : 0; }
static int32_t outSetBufferSize(int32_t f) { return oboeNow ? oboeOutSetBufferSize(f) : audioStream ? AAudioStream_setBufferSizeInFrames(audioStream, f) : 0; }
static int32_t outXruns(void) { return oboeNow ? oboeOutXruns() : audioStream ? AAudioStream_getXRunCount(audioStream) : -1; }

/* v1.16.10：RA 方式（ゲームボーイ）では、出力側のバッファにも下限を付ける。
 *   RetroArch は Android のドライバの遅れを 128ms にしている（config.def.h「ほとんどの Android 端末では 64ms では少なすぎる」）。
 *   このアプリの 128ms はアプリ側のリング（コールバックより後ろ）にあり、コールバック自体が少し遅れたときの
 *   端末側の枯れ（XRUN）は吸収できない。出力側はバースト 2〜3 回分（約 8〜12ms）しかなかったので、
 *   コールバックの遅れがそのまま「ブツッ」になっていた。出力側は約 40ms を下限にする
 * v1.16.11：下限を 64ms に上げる。40ms でも実機でまだ途切れたため。
 *   共有モードでは端末が上限（容量）で切り詰めることがあり、その場合は端末の上限までしか大きくならない。
 *   あわせて、開いたあとに小さく戻されていないか audioXrunTune からも見直す（開いたときだけでは足りなかった） */
static void audioRaDeviceBuffer(void) {
	if (!atomic_load(&audioRaMode) || !outOpen()) {
		return;
	}
	int32_t want = SAMPLE_RATE * 64 / 1000;
	int32_t size = outBufferSize();
	if (size > 0 && size < want) {
		int32_t got = outSetBufferSize(want);
		LOGI("RA 方式：出力のバッファを %d フレームにしました", got);
	}
}

/* v1.16.12：RA 方式（ゲームボーイ）では、出力を「省電力（deep buffer）」で開く。
 *   v1.16.9〜v1.16.11 で、アプリ側のリング（128ms）、出力バッファの下限（40→64ms）、時計ずれの補正、
 *   コールバックの CPU 分離を直したが、実機ではまだブツブツがした。残っていた RetroArch との根本差は
 *   端末側の段の作り：RetroArch の Android 既定は OpenSL ES で、24576 フレーム（512ms）のブロックの列に
 *   同期書き込みする（書き込み待ちがそのまま速さの調整になる）。このアプリの AAudio 低遅延＋共有は
 *   MMAP／FAST 経路で、端末側に実際に並ぶ音は数ms〜十数msしかなく、setBufferSizeInFrames でも
 *   端末側の容量以上にはならない。コールバックが少し遅れるだけで端末側が枯れて「ブツッ」になり、
 *   アプリ側のリングに音が残っていても助けにならない（不足カウンタが増えないのに枯れる、と整合する）。
 *   省電力にすると AUDIO_OUTPUT_FLAG_DEEP_BUFFER になり、端末側の段が大きくなる。遅延は増えるが、
 *   RetroArch の Android 既定と同じ方向である。電池節約の設定のときは従来どおり省電力で開く */
static bool audioDeepBuffer(void) {
	return atomic_load(&audioPowerSaving) || atomic_load(&audioRaMode);
}

/* v1.16.13：診断（audioDiag が有効な間）は、logcat に加えて記録フォルダの audio_diag.txt にも書く。
 *   v1.16.11 の診断は logcat に出すだけで、読むには PC（adb）が要った。実機だけでも切り分けが
 *   できるよう、ファイルにも残す。ファイルはプロセスで 1 回だけ開き（アプリ起動ごとに新規）、
 *   行ごとに fflush するので、途中でアプリを閉じても書いた分は読める。
 *   この下書きは Kotlin 側が Download/mGBA/audio_diag.txt へ写して公開する（Android/data は
 *   ファイルアプリから触れない端末があるため。v1.16.13 のフラグファイル方式は廃止し、
 *   有効化は共通設定「音の診断を記録する」（android.audioDiag / setAudioDiag）だけになった）。
 *   設定がオフの通常時は、以下の関数はどれも原子変数の読み 1 回で戻り、ファイルには一切触らない */
static FILE* diagFileEnsure(void) {
	if (diagFile) return diagFile;
	if (!udDir[0]) return NULL;
	mkdir(udDir, 0755); /* 記録フォルダがまだ無い端末でも書けるように（無ければ fopen が失敗して記録できない） */
	char path[600];
	snprintf(path, sizeof(path), "%s/audio_diag.txt", udDir);
	diagFile = fopen(path, "w");
	if (diagFile) {
		diagFileStartNs = nowNs();
		fprintf(diagFile, "音の診断ファイル（このアプリの起動ごとに作り直します）\n");
		fflush(diagFile);
	}
	return diagFile;
}

static long long diagElapsedSec(void) {
	return diagFileStartNs ? (long long) ((nowNs() - diagFileStartNs) / 1000000000LL) : 0;
}

static void diagFileWrite(const char* fmt, ...) {
	if (!atomic_load(&audioDiag)) return;
	FILE* f = diagFileEnsure();
	if (!f) return;
	va_list ap;
	va_start(ap, fmt);
	vfprintf(f, fmt, ap);
	va_end(ap);
	fflush(f);
}

/* 音声を開いたときの記録：使った経路、要求した性能モードと実際に開けた性能モード、容量・バースト・レート。
 *   開き直し（出力先の変更・止まったときの立て直し）のたびに書く。開いた直後に間に合わなかった分は、
 *   5 秒ごとの集計（features.c）から現在の状態として補う */
static void diagLogOpen(void) {
	if (!atomic_load(&audioDiag) || !outOpen()) return;
	diagFileEnsure();
	const char* route = oboeNow ? (oboeOutIsOpenSL() ? "Oboe（OpenSL ES）" : "Oboe（AAudio）") : "AAudio 直接";
	const char* wantMode = audioDeepBuffer() ? "省電力（POWER_SAVING）" : "低遅延（LOW_LATENCY）";
	char gotMode[64];
	char share[32];
	char cap[32];
	int rate;
	if (oboeNow) {
		/* Oboe 経由では、実際の性能モードと容量を取る口が無い（取得できる範囲で、という扱い） */
		snprintf(gotMode, sizeof(gotMode), "取得不可");
		snprintf(share, sizeof(share), "%s", oboeOutExclusive() ? "独占" : "共有");
		snprintf(cap, sizeof(cap), "取得不可");
		rate = oboeOutRate();
	} else {
		aaudio_performance_mode_t pm = AAudioStream_getPerformanceMode(audioStream);
		snprintf(gotMode, sizeof(gotMode), "%s", pm == AAUDIO_PERFORMANCE_MODE_POWER_SAVING ? "省電力（POWER_SAVING）" : pm == AAUDIO_PERFORMANCE_MODE_LOW_LATENCY ? "低遅延（LOW_LATENCY）" : "なし（NONE）");
		snprintf(share, sizeof(share), "%s", AAudioStream_getSharingMode(audioStream) == AAUDIO_SHARING_MODE_EXCLUSIVE ? "独占" : "共有");
		snprintf(cap, sizeof(cap), "%d", (int) AAudioStream_getBufferCapacityInFrames(audioStream));
		rate = AAudioStream_getSampleRate(audioStream);
	}
	diagFileWrite("音声を開きました［%lld秒］：経路 %s・%s・要求した性能モード %s・実際の性能モード %s・バッファ容量 %s フレーム・バースト %d フレーム・今のバッファ %d フレーム・deep buffer %s・出力 %d Hz\n",
	              diagElapsedSec(), route, share, wantMode, gotMode, cap, audioBurst, (int) outBufferSize(),
	              audioDeepBuffer() ? "はい" : "いいえ", rate);
	diagOpenLogged = true;
}

/* Android 9 以降の「ゲームの音」「音楽」の印、Android 12L 以降の立体音響（スペーシャライザー）を使ってよいという印 */
static void audioBuilderExtras(AAudioStreamBuilder* builder) {
	static void (*setUsage)(AAudioStreamBuilder*, int32_t) = NULL;
	static void (*setContentType)(AAudioStreamBuilder*, int32_t) = NULL;
	static void (*setSpatial)(AAudioStreamBuilder*, int32_t) = NULL;
	static void (*setIsSpatialized)(AAudioStreamBuilder*, bool) = NULL;
	static bool looked = false;
	if (!looked) {
		looked = true;
		void* lib = dlopen("libaaudio.so", RTLD_NOW);
		if (lib) {
			setUsage = dlsym(lib, "AAudioStreamBuilder_setUsage");
			setContentType = dlsym(lib, "AAudioStreamBuilder_setContentType");
			setSpatial = dlsym(lib, "AAudioStreamBuilder_setSpatializationBehavior");
			setIsSpatialized = dlsym(lib, "AAudioStreamBuilder_setIsContentSpatialized");
		}
	}
	if (setUsage) setUsage(builder, atomic_load(&audioUsageMedia) ? 1 /* AAUDIO_USAGE_MEDIA */ : 14 /* AAUDIO_USAGE_GAME */);
	if (setContentType) setContentType(builder, 2 /* AAUDIO_CONTENT_TYPE_MUSIC */);
	if (setSpatial) setSpatial(builder, audioSpatial ? 1 /* AUTO */ : 2 /* NEVER */);
	if (setIsSpatialized) setIsSpatialized(builder, false);
}

static void audioErrorCallback(AAudioStream* stream, void* user, aaudio_result_t error);

static AAudioStream* audioTryOpen(aaudio_sharing_mode_t sharing) {
	AAudioStreamBuilder* builder;
	if (AAudio_createStreamBuilder(&builder) != AAUDIO_OK) {
		return NULL;
	}
	AAudioStreamBuilder_setFormat(builder, audioFloatOut ? AAUDIO_FORMAT_PCM_FLOAT : AAUDIO_FORMAT_PCM_I16);
	audioBuilderExtras(builder);
	AAudioStreamBuilder_setChannelCount(builder, 2);
	AAudioStreamBuilder_setSampleRate(builder, SAMPLE_RATE);
	AAudioStreamBuilder_setPerformanceMode(builder, audioDeepBuffer() ? AAUDIO_PERFORMANCE_MODE_POWER_SAVING : AAUDIO_PERFORMANCE_MODE_LOW_LATENCY);
	if (atomic_load(&audioDeviceId) > 0) AAudioStreamBuilder_setDeviceId(builder, atomic_load(&audioDeviceId)); /* 出力先を固定 */
	AAudioStreamBuilder_setSharingMode(builder, sharing);
	AAudioStreamBuilder_setDataCallback(builder, audioCallback, NULL);
	if (audioCbFrames > 0) AAudioStreamBuilder_setFramesPerDataCallback(builder, audioCbFrames); /* 1 回に作る量をバーストの倍数にそろえる（第27弾） */
	AAudioStreamBuilder_setErrorCallback(builder, audioErrorCallback, NULL);
	AAudioStream* s = NULL;
	if (AAudioStreamBuilder_openStream(builder, &s) != AAUDIO_OK) {
		s = NULL;
	}
	AAudioStreamBuilder_delete(builder);
	return s;
}

static void audioLockBuffers(void);
static void audioOpen(void) {
	audioLockBuffers(); /* 第29弾 */
	pthread_mutex_lock(&audioLock);
	oboeNow = audioBackend == 2 || (audioBackend == 0 && sdkLevel() <= 27);
	atomic_store(&audioShared, false); /* Oboe のときは試し直さない */
	if (oboeNow) {
		/* Oboe：古い端末の AAudio の不具合をよけてくれる（8.0 では OpenSL ES を使う） */
		atomic_store(&audioCbTid, 0);
		audioFloatNow = audioFloatOut;
		oboeOutOptions(audioDeepBuffer() ? 1 : 0, atomic_load(&audioDeviceId), atomic_load(&audioUsageMedia));
		if (oboeOutOpen(SAMPLE_RATE, audioFloatOut ? 1 : 0)) {
			audioFloatNow = oboeOutIsFloat() != 0;
			audioBurst = oboeOutBurst();
			audioLastXruns = oboeOutXruns();
			if (audioBurst > 0) {
				int nb = audioBursts < 1 ? 1 : audioBursts;
				if (audioLearnedBursts > nb && audioLearnedBursts <= 8) nb = audioLearnedBursts;
				oboeOutSetBufferSize(audioBurst * nb);
			}
			audioRaDeviceBuffer();
			LOGI("音声出力（Oboe・%s）: %s, %d Hz, バースト %d", oboeOutIsOpenSL() ? "OpenSL ES" : "AAudio",
			     oboeOutExclusive() ? "独占" : "共有", oboeOutRate(), audioBurst);
			if (!atomic_load(&paused) && atomic_load(&audioOn)) oboeOutStart();
			atomic_store(&audioReady, true);
			diagLogOpen(); /* v1.16.13：診断（フラグ有効時のみ） */
			pthread_mutex_unlock(&audioLock);
			return;
		}
		LOGI("Oboe で開けなかったので、AAudio を直接使います");
		oboeNow = false;
	}
	/* v1.15.1：RetroArch と同じく「共有モード」で開く（独占モードは端末によって音が途切れることがある）。
	 * 共有で開けないときだけ独占モード */
	audioStream = audioTryOpen(AAUDIO_SHARING_MODE_SHARED);
	bool exclusive = false;
	if (!audioStream) {
		audioStream = audioTryOpen(AAUDIO_SHARING_MODE_EXCLUSIVE);
		exclusive = audioStream != NULL;
	}
	if (!audioStream) {
		LOGE("音声出力を開けませんでした");
		pthread_mutex_unlock(&audioLock);
		return;
	}
	if (audioCbBursts > 0 && audioCbFrames == 0) {
		/* バーストの大きさが分かったので、1 回に作る量をその倍数にして開き直す */
		int32_t b = AAudioStream_getFramesPerBurst(audioStream);
		if (b > 0) {
			audioCbFrames = b * (audioCbBursts > 4 ? 4 : audioCbBursts);
			AAudioStream_close(audioStream);
			audioStream = audioTryOpen(exclusive ? AAUDIO_SHARING_MODE_EXCLUSIVE : AAUDIO_SHARING_MODE_SHARED);
			if (!audioStream) {
				audioCbFrames = 0;
				audioStream = audioTryOpen(AAUDIO_SHARING_MODE_SHARED);
				if (!audioStream) {
					LOGE("音声出力を開けませんでした");
					pthread_mutex_unlock(&audioLock);
					return;
				}
			}
			LOGI("1 回に作る音の量を %d フレームにしました", audioCbFrames);
		}
	}
	audioFloatNow = AAudioStream_getFormat(audioStream) == AAUDIO_FORMAT_PCM_FLOAT;
	/* 出力側の内部バッファはバースト 2 回分まで小さくする */
	atomic_store(&audioCbTid, 0);
	audioBurst = AAudioStream_getFramesPerBurst(audioStream);
	audioLastXruns = AAudioStream_getXRunCount(audioStream);
	if (audioBurst > 0) {
		int nb = audioBursts < 1 ? 1 : audioBursts;
		if (audioLearnedBursts > nb && audioLearnedBursts <= 8) {
			nb = audioLearnedBursts; /* この端末・この出力先で、前に途切れなくなった大きさから始める */
		}
		AAudioStream_setBufferSizeInFrames(audioStream, audioBurst * nb);
	}
	audioRaDeviceBuffer();
	audioReportMmap(audioStream);
	/* 独占を頼んでも、端末が共有にすることがある（開けた・開けないでは分からない）ので、実際の方式を見る */
	exclusive = AAudioStream_getSharingMode(audioStream) == AAUDIO_SHARING_MODE_EXCLUSIVE;
	atomic_store(&audioShared, !exclusive);
	LOGI("音声出力: %s, %d Hz, バースト %d%s", exclusive ? "独占" : "共有", AAudioStream_getSampleRate(audioStream), audioBurst,
	     audioDeepBuffer() ? "、deep buffer（省電力）" : "");
	if (!atomic_load(&paused) && atomic_load(&audioOn)) {
		AAudioStream_requestStart(audioStream);
	}
	atomic_store(&audioReady, true);
	diagLogOpen(); /* v1.16.13：診断（フラグ有効時のみ） */
	pthread_mutex_unlock(&audioLock);
}

static void audioClose(void) {
	pthread_mutex_lock(&audioLock);
	atomic_store(&audioReady, false);
	diagOpenLogged = false; /* v1.16.13：次に開いたとき、開いたときの記録をまた書く */
	if (oboeNow) {
		oboeOutClose();
		oboeNow = false;
	}
	if (audioStream) {
		AAudioStream_requestStop(audioStream);
		AAudioStream_close(audioStream);
		audioStream = NULL;
	}
	pthread_mutex_unlock(&audioLock);
}

/* 一時停止中・音を消しているときは音声出力自体を止める（電池の節約） */
static void audioUpdateRunning(void) {
	pthread_mutex_lock(&audioLock);
	if (outOpen()) {
		bool want = !atomic_load(&paused) && atomic_load(&audioOn);
		bool isRunning = outRunning();
		if (want && !isRunning) {
			outStart();
		} else if (!want && isRunning) {
			/* すぐ止めると「プツ」と鳴る：止める前に、音を 0 まで下げる時間（約 12ms）だけ待つ */
			pthread_mutex_unlock(&audioLock);
			usleep(12000);
			pthread_mutex_lock(&audioLock);
			if (outOpen() && !(!atomic_load(&paused) && atomic_load(&audioOn))) {
				outPause();
			}
		}
	}
	pthread_mutex_unlock(&audioLock);
}

static void* audioRestart(void* arg) {
	(void) arg;
	audioClose();
	if (atomic_load(&audioReopenFadeWanted)) atomic_store(&audioReopenFade, true); /* 第29弾：前の出力の最後の音からなめらかにつなぐ */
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

/* 第28弾：しばらく途切れなければ、出力のバッファを 1 バーストずつ小さく戻す（Oboe の LatencyTuner は大きくするだけ）。
 *   読み込み・画面の回転などで一時的に大きくなったままにならないようにする。
 *   小さくしてすぐ（10 秒以内）に途切れたら、その大きさを下限にして、それ以上は小さくしない。 */
static int64_t audioXrunLastNs = 0, audioShrinkAt = 0;
static int32_t audioShrinkFloor = 0;
static atomic_int audioShrinks = 0;

/* 音が途切れたら（端末の出力が間に合わなかったら）、出力側のバッファを 1 バーストずつ大きくする（8 バーストまで） */
static void audioXrunTune(void) {
	pthread_mutex_lock(&audioLock);
	if (outOpen() && audioBurst > 0) {
		audioRaDeviceBuffer(); /* v1.16.11：RA 方式の下限（64ms）が保たれているか、開いたあとも見直す */
		int32_t x = outXruns();
		int64_t now = nowNs();
		if (!audioXrunLastNs) audioXrunLastNs = now;
		if (x > audioLastXruns) {
			atomic_fetch_add(&audioXrunTotal, x - audioLastXruns);
			int32_t size = outBufferSize();
			if (audioShrinkAt && now - audioShrinkAt < 10000000000LL) {
				audioShrinkFloor = size + audioBurst; /* 小さくしすぎた：ここより下げない */
			}
			audioShrinkAt = 0;
			audioXrunLastNs = now;
			int32_t cap = audioBurst * 8;
			if (atomic_load(&audioRaMode) && cap < SAMPLE_RATE * 64 / 1000) {
				cap = SAMPLE_RATE * 64 / 1000; /* v1.16.11：バーストが小さい端末では 8 回分でも下限に届かない */
			}
			if (size < cap) {
				int32_t got = outSetBufferSize(size + audioBurst);
				LOGI("音が途切れたので、出力のバッファを %d フレームにしました", got);
			}
		} else if (atomic_load(&audioShrinkWanted) && !atomic_load(&audioRaMode) && now - audioXrunLastNs > 60000000000LL) {
			/* v1.16.12：RA 方式では小さく戻さない（deep buffer で開いた端末側の段を、ここで少しずつ
			 *   削ると元の低遅延の小ささに戻ってしまうため） */
			int32_t size = outBufferSize();
			int32_t minSize = audioBurst * (audioBursts < 1 ? 1 : audioBursts);
			if (atomic_load(&audioRaMode)) {
				/* v1.16.10：RA 方式の下限より小さく戻さない（v1.16.11：40ms → 64ms） */
				int32_t raMin = SAMPLE_RATE * 64 / 1000;
				if (minSize < raMin) minSize = raMin;
			}
			if (audioShrinkFloor > minSize) minSize = audioShrinkFloor;
			if (size - audioBurst >= minSize) {
				int32_t got = outSetBufferSize(size - audioBurst);
				audioShrinkAt = now;
				atomic_fetch_add(&audioShrinks, 1);
				LOGI("1 分間途切れなかったので、出力のバッファを %d フレームに戻しました", got);
			}
			audioXrunLastNs = now; /* 次に小さくするのは、また 1 分たってから */
		}
		audioLastXruns = x;
	}
	pthread_mutex_unlock(&audioLock);
}

/* 音の出力が止まったまま戻らないとき（一部の端末の不具合）、開き直す */
/* 第32弾：共有で開いていたら、ときどき独占で開けるか試す（ほかのアプリが手放したら、遅れの少ない出し方に戻す） */
static void* audioExclusiveProbe(void* arg) {
	(void) arg;
	AAudioStream* s = audioTryOpen(AAUDIO_SHARING_MODE_EXCLUSIVE);
	bool ok = s && AAudioStream_getSharingMode(s) == AAUDIO_SHARING_MODE_EXCLUSIVE;
	if (s) AAudioStream_close(s);
	if (ok && atomic_load(&audioShared) && atomic_load(&audioReady)) {
		LOGI("独占で開けるようになったので、音の出力を開き直します");
		atomic_fetch_add(&audioExclusiveRetries, 1);
		audioRestart(NULL);
	}
	atomic_store(&audioProbeRunning, false);
	return NULL;
}

static void audioWatchdogCheck(void) {
	static int tick = 0;
	if (++tick < 30) return;
	tick = 0;
	static int64_t lastProbe = 0;
	int64_t nowP = nowNs();
	if (atomic_load(&audioExclusiveRetry) && atomic_load(&audioShared) && atomic_load(&audioReady) && !atomic_load(&paused) &&
	    nowP - lastProbe > 30000000000LL && !atomic_exchange(&audioProbeRunning, true)) {
		lastProbe = nowP;
		pthread_t t;
		if (pthread_create(&t, NULL, audioExclusiveProbe, NULL) == 0) pthread_detach(t);
		else atomic_store(&audioProbeRunning, false);
	}
	if (!atomic_load(&audioWatchdog) || !atomic_load(&audioReady) || atomic_load(&paused) || !atomic_load(&audioOn)) return;
	int64_t last = atomic_load(&audioCbLastNs);
	if (last && nowNs() - last > 500000000LL) {
		/* 第29弾：開き直しても 10 秒のうちに 3 回止まるなら、出し方（AAudio ⇔ Oboe）を切り替える */
		static int64_t firstRestart = 0;
		static int restarts = 0;
		int64_t now = nowNs();
		if (!firstRestart || now - firstRestart > 10000000000LL) {
			firstRestart = now;
			restarts = 0;
		}
		if (++restarts >= 3 && atomic_load(&audioBackendFallback)) {
			audioBackend = oboeNow ? 1 : 2;
			restarts = 0;
			firstRestart = 0;
			atomic_fetch_add(&audioBackendSwitches, 1);
			LOGI("開き直しても音が止まるので、出し方を %s に切り替えます", audioBackend == 2 ? "Oboe" : "AAudio");
		}
		LOGI("音の出力が 0.5 秒止まっていたので、開き直します");
		atomic_store(&audioCbLastNs, nowNs());
		pthread_t t;
		if (pthread_create(&t, NULL, audioRestart, NULL) == 0) pthread_detach(t);
	}
}

static int audioLatencyMs(void) {
	int frames = (int) ringAvail();
	pthread_mutex_lock(&audioLock);
	frames += outBufferSize();
	pthread_mutex_unlock(&audioLock);
	return frames * 1000 / SAMPLE_RATE;
}
#else
static void audioWatchdogCheck(void) {}
static void audioXrunTune(void) {}
static void audioOpen(void) {}
static void audioClose(void) {}
static void audioUpdateRunning(void) {}
static int audioLatencyMs(void) {
	return (int) ringAvail() * 1000 / SAMPLE_RATE;
}
#endif

/* ---------- mGBA のログ ---------- */
static void guardLog(const char* format);
static void guardFrameDone(void);
static void guardReset(void);
static atomic_bool gameDebugLog = true; /* 設定：ゲームのデバッグ出力をログに残す */
static int64_t nowNs(void);
static void logCallback(struct mLogger* l, int category, enum mLogLevel level, const char* format, va_list args) {
	(void) l;
	if (level & (mLOG_GAME_ERROR | mLOG_STUB | mLOG_WARN)) guardLog(format); /* 止まる原因になりそうなもの */
	if (atomic_load(&gameDebugLog) && !strcmp(mLogCategoryName(category), "GBA Debug")) {
		/* ゲーム（自作・改造ソフト）が mGBA のデバッグ出力に書いた文字：どの重さでも残す（1 秒に 100 行まで） */
		static int64_t winStart = 0;
		static int winCount = 0;
		int64_t t = nowNs();
		if (t - winStart > 1000000000LL) {
			winStart = t;
			winCount = 0;
		}
		if (++winCount <= 100) {
			char gbuf[200];
			vsnprintf(gbuf, sizeof(gbuf), format, args);
			addLog("[ゲームの出力] %s", gbuf);
		} else if (winCount == 101) {
			addLog("[ゲームの出力]（多すぎるので、この 1 秒の残りは省きます）");
		}
		return;
	}
	if (!(level & (mLOG_FATAL | mLOG_ERROR | mLOG_WARN | mLOG_INFO))) {
		return;
	}
	/* 同じログが続けて出るとき（知らない命令を毎回など）は、50 回目から先を書かない（重くなるため） */
	/*   2〜4 種類が交互に出るとき（おかしな番地に飛ぶ → 知らない命令、の繰り返しなど）も同じように扱う */
	static const char* recent[4];
	static unsigned recentPos = 0, repeat = 0;
	bool seen = false;
	for (int i = 0; i < 4; ++i) if (recent[i] == format) seen = true;
	if (seen) {
		if (++repeat == 50) addLog("（同じログが続くので、しばらく省きます）");
		if (repeat >= 50) return;
	} else {
		recent[recentPos++ & 3] = format;
		repeat = 0;
	}
	char buf[180];
	vsnprintf(buf, sizeof(buf), format, args);
	addLog("[%s] %s", mLogCategoryName(category), buf);
}
static struct mLogger logger = { .log = logCallback, .filter = NULL };

/* ---------- 周辺機器（スマホのセンサーで代わりをする） ---------- */
static atomic_int sensorTiltX = 0, sensorTiltY = 0, sensorGyroZ = 0;
static atomic_int sensorLight = 0xE8; /* 0（明るい）〜 255（暗い） ※mGBA の太陽センサーは値が小さいほど明るい */
static atomic_int rumbleOn = 0;
static atomic_uint rumbleCount = 0;
static atomic_int rumbleSpec = 0;
static pthread_mutex_t rumbleLock = PTHREAD_MUTEX_INITIALIZER;
static uint64_t rumbleLastT = 0, rumbleReadT = 0, rumbleOnCycles = 0;
static int rumbleLastOn = 0;

#ifdef MGBA_DEV
static void rumbleSet(struct mRumble* r, bool enable, uint32_t sinceLast) {
	(void) sinceLast;
#else
static void rumbleSet(struct mRumble* r, int enable) {
#endif
	(void) r;
	/* 開発版の「1 フレームの間の振動の割合で強さを決める」(#3232) を、こちらで計る */
	if (!atomic_load(&rumbleSpec) && core && core->timing) {
		uint64_t now = mTimingGlobalTime(core->timing);
		pthread_mutex_lock(&rumbleLock);
		if (rumbleLastOn && now > rumbleLastT) rumbleOnCycles += now - rumbleLastT;
		rumbleLastT = now;
		rumbleLastOn = enable ? 1 : 0;
		pthread_mutex_unlock(&rumbleLock);
	}
	atomic_store(&rumbleOn, enable ? 1 : 0);
	if (enable) {
		atomic_fetch_add(&rumbleCount, 1);
	}
}
static struct mRumble rumble = { .setRumble = rumbleSet };

/* 先読み・やり直しで余分に動かすフレームの間は、振動の割合を数えない */
static int rumbleSpecBegin(void) {
	atomic_fetch_add(&rumbleSpec, 1);
	return atomic_load(&rumbleOn);
}
static void rumbleSpecEnd(int saved) {
	atomic_store(&rumbleOn, saved);
	if (core && core->timing) {
		pthread_mutex_lock(&rumbleLock);
		rumbleLastT = mTimingGlobalTime(core->timing);
		rumbleLastOn = saved;
		rumbleReadT = rumbleReadT > rumbleLastT ? rumbleLastT : rumbleReadT;
		pthread_mutex_unlock(&rumbleLock);
	}
	atomic_fetch_sub(&rumbleSpec, 1);
}

/* 前に読んだときから今までに、振動していた割合（0〜255） */
static int rumbleDutyRead(void) {
	if (!core || !core->timing) return atomic_load(&rumbleOn) ? 255 : 0;
	uint64_t now = mTimingGlobalTime(core->timing);
	pthread_mutex_lock(&rumbleLock);
	if (now < rumbleLastT) rumbleLastT = now;
	if (now < rumbleReadT) rumbleReadT = now;
	uint64_t on = rumbleOnCycles;
	if (rumbleLastOn) on += now - rumbleLastT;
	uint64_t span = now - rumbleReadT;
	rumbleOnCycles = 0;
	rumbleLastT = now;
	rumbleReadT = now;
	pthread_mutex_unlock(&rumbleLock);
	if (span == 0) return atomic_load(&rumbleOn) ? 255 : 0;
	if (on > span) on = span;
	return (int) (on * 255 / span);
}

static void rotSample(struct mRotationSource* s) { (void) s; }
static int32_t rotTiltX(struct mRotationSource* s) { (void) s; return atomic_load(&sensorTiltX); }
static int32_t rotTiltY(struct mRotationSource* s) { (void) s; return atomic_load(&sensorTiltY); }
static int32_t rotGyroZ(struct mRotationSource* s) { (void) s; return atomic_load(&sensorGyroZ); }
static struct mRotationSource rotation = { .sample = rotSample, .readTiltX = rotTiltX, .readTiltY = rotTiltY, .readGyroZ = rotGyroZ };

static void lumSample(struct GBALuminanceSource* s) { (void) s; }
static uint8_t lumRead(struct GBALuminanceSource* s) { (void) s; return (uint8_t) atomic_load(&sensorLight); }
static struct GBALuminanceSource luminance = { .sample = lumSample, .readLuminance = lumRead };

static struct GBASIOBattlechipGate battlechip;
static bool battlechipAttached = false;

/* ポケットカメラ：スマホのカメラの映像（白黒）を渡す */
#define CAM_MAX_W 256
#define CAM_MAX_H 256
static uint32_t camImage[CAM_MAX_W * CAM_MAX_H];
static atomic_int camW = 0, camH = 0; /* 0 なら要求されていない */
static pthread_mutex_t camLock = PTHREAD_MUTEX_INITIALIZER;

static void camStart(struct mImageSource* s, unsigned w, unsigned h, int formats) {
	(void) s;
	(void) formats;
	if (w > CAM_MAX_W) w = CAM_MAX_W;
	if (h > CAM_MAX_H) h = CAM_MAX_H;
	atomic_store(&camW, (int) w);
	atomic_store(&camH, (int) h);
	LOGI("カメラの映像を要求されました（%u×%u）", w, h);
}
static void camStop(struct mImageSource* s) {
	(void) s;
	atomic_store(&camW, 0);
	atomic_store(&camH, 0);
}
static void camRequest(struct mImageSource* s, const void** buffer, size_t* stride, enum mColorFormat* format) {
	(void) s;
	*buffer = camImage;
	*stride = (size_t) (atomic_load(&camW) ? atomic_load(&camW) : CAM_MAX_W);
	*format = mCOLOR_XRGB8;
}
static struct mImageSource camSource = { .startRequestImage = camStart, .stopRequestImage = camStop, .requestImage = camRequest };

/* ---------- 映像（OpenGL ES 2） ---------- */
#include "display.c" /* 画面の切り替わりの時刻・変わった行だけ送る */
#include "damage.c" /* 変わった所だけを画面の合成に知らせる */
#ifdef __ANDROID__
/* Android Frame Pacing（Swappy）：画面の切り替わりにぴったり合わせて出す */
static JavaVM* javaVm = NULL;
static jobject activityRef = NULL;
static bool swappyOn = false;
static bool extraSwappy(void);

JNIEXPORT jint JNI_OnLoad(JavaVM* vm, void* reserved) {
	(void) reserved;
	javaVm = vm;
	return JNI_VERSION_1_6;
}

static void swappyStart(void) {
#ifdef USE_SWAPPY
	if (!extraSwappy() || !javaVm || !activityRef || swappyOn) {
		return;
	}
	JNIEnv* env = NULL;
	if ((*javaVm)->AttachCurrentThread(javaVm, (void*) &env, NULL) != JNI_OK) {
		return;
	}
	if (SwappyGL_init(env, activityRef)) {
		SwappyGL_setSwapIntervalNS(SWAPPY_SWAP_60FPS);
		swappyOn = true;
		LOGI("Android Frame Pacing（Swappy）を使います");
	} else {
		LOGE("Swappy を使えませんでした");
	}
#endif
}

static void swappyStop(void) {
#ifdef USE_SWAPPY
	if (swappyOn) {
		SwappyGL_destroy();
		swappyOn = false;
	}
	if (javaVm) {
		(*javaVm)->DetachCurrentThread(javaVm);
	}
#endif
}

static void swapBuffers(void);
static EGLint glDamageNext[4];
static const color_t* glDamageSrc = NULL; /* 今回テクスチャに送った絵 */ /* 次の swapBuffers で知らせる変わった所（x・y・幅・高さ。高さ 0 = 全体） */
static struct DamageState glDamage;

#define TEX_W 256
#define TEX_H 256
static EGLDisplay eglDpy = EGL_NO_DISPLAY;
static EGLConfig eglCfg;
static EGLContext eglCtx = EGL_NO_CONTEXT;
static EGLSurface eglSurf = EGL_NO_SURFACE;
static GLuint glProg = 0, glTex[2] = { 0, 0 }, glVbo = 0;
static int glCur = 0; /* 今のフレームのテクスチャ（もう一方は前のフレーム） */
static GLint locPos, locUv, locTex, locPrev, locTexSize, locScale, locSharp, locMaxUv, locBlend, locColor, locFx, locOver, locTone, locFormula;
/* 高画質の拡大のプログラムと、途中の絵を入れておく所（2 倍・4 倍） */
struct HqProg { GLuint prog; GLint pos, uv, tex, texSize, maxUv, outSize, color, tail, tone, formula; };
static struct HqProg hqXbr, hqFsr;
static GLuint hqFbo[2] = { 0, 0 }, hqTex[2] = { 0, 0 };
#define HQ_TEX_W0 512
#define HQ_TEX_H0 512
#define HQ_TEX_W1 1024
#define HQ_TEX_H1 1024
static int glFilter = -1;

static const char* VERT_SRC =
	"attribute vec2 aPos;\n"
	"attribute vec2 aUv;\n"
	"varying vec2 vUv;\n"
	"void main() { vUv = aUv; gl_Position = vec4(aPos, 0.0, 1.0); }\n";

/*
 * くっきり（sharp bilinear）：整数倍まではドットのまま拡大し、端数の部分だけなめらかにつなぐ
 * 前フレーム合成：点滅で半透明を表すゲームのチラつきを抑える
 * 液晶の色：GBA / GBC の画面の色味（暗め・淡め）を再現する
 */
/*
 * 液晶の色の式（v1.9.4）。ほかのエミュレーターの式を取り込み、設定「液晶の色の式」で選べる
 *   uColor：0 = 補正なし、1 = GBA の液晶、2 = GBC の液晶
 *   uFormula：0 = 自動（GBC は SameBoy、GBA は pokefan531）、1 = SameBoy（Modern - Balanced。GBC と、GBA 本体で動かす GB）、
 *             2 = Gambatte（RetroArch の GBC の標準。GBA では pokefan531）、3 = ares（higan の式）、4 = pokefan531（libretro の gbc-color・gba-color）、
 *             5 = SameBoy（Modern - Boost Contrast。色を合わせたあと、いちばん明るい・暗い所を元の明るさに戻して、くっきり鮮やかに）
 *   SameBoy の明るさの曲線（32 段の表）は 5 次式で近づけた（ずれは 255 段で 1.3 以内）
 */
#define LCD_FUNCS \
	"vec3 lcdCurveC(vec3 x) { return clamp(((((1.66391 * x - 3.41913) * x + 0.62482) * x + 1.51163) * x + 0.6188) * x + 0.00153, 0.0, 1.0); }\n" \
	"vec3 lcdCurveA(vec3 x) { return clamp(((((-0.69291 * x + 1.93911) * x - 2.14529) * x + 1.43784) * x + 0.46313) * x - 0.00216, 0.0, 1.0); }\n" \
	"vec3 lcdColor(vec3 c) {\n" \
	"  if (uColor < 0.5) return c;\n" \
	"  bool gba = uColor < 1.5;\n" \
	"  float f = uFormula;\n" \
	"  if (f < 0.5) f = gba ? 4.0 : 1.0;\n" \
	"  if (f > 1.5 && f < 2.5 && gba) f = 4.0;\n" \
	"  if (f < 1.5 || f > 4.5) {\n" \
	"    vec3 v = gba ? lcdCurveA(c) : lcdCurveC(c);\n" \
	"    float k = gba ? 5.0 : 3.0;\n" \
	"    float g = pow((pow(v.g, 1.6) * k + pow(v.b, 1.6)) / (k + 1.0), 1.0 / 1.6);\n" \
	"    vec3 n = vec3(v.r, g, v.b);\n" \
	"    if (f > 4.5) {\n" \
	"      float om = max(v.r, max(v.g, v.b)); float nm = max(n.r, max(n.g, n.b));\n" \
	"      if (nm > 0.0) n = n * om / nm;\n" \
	"      float oi = min(v.r, min(v.g, v.b)); float ni = min(n.r, min(n.g, n.b));\n" \
	"      if (ni < 1.0) n = 1.0 - (1.0 - n) * (1.0 - oi) / (1.0 - ni);\n" \
	"    }\n" \
	"    return clamp(n, 0.0, 1.0);\n" \
	"  }\n" \
	"  if (f < 2.5) {\n" \
	"    return vec3(dot(c, vec3(13.0, 2.0, 1.0)) / 16.0, dot(c, vec3(0.0, 3.0, 1.0)) / 4.0, dot(c, vec3(3.0, 2.0, 11.0)) / 16.0);\n" \
	"  }\n" \
	"  if (f < 3.5) {\n" \
	"    if (gba) {\n" \
	"      vec3 l = pow(c, vec3(4.0));\n" \
	"      vec3 o = vec3(dot(l, vec3(240.0, 50.0, 0.0)), dot(l, vec3(10.0, 230.0, 30.0)), dot(l, vec3(50.0, 10.0, 220.0))) / 255.0;\n" \
	"      return clamp(pow(o, vec3(1.0 / 2.2)) * (255.0 / 280.0), 0.0, 1.0);\n" \
	"    }\n" \
	"    vec3 o = vec3(dot(c, vec3(26.0, 4.0, 2.0)), dot(c, vec3(0.0, 24.0, 8.0)), dot(c, vec3(6.0, 4.0, 22.0))) * 31.0;\n" \
	"    return min(o, vec3(960.0)) / 1023.0;\n" \
	"  }\n" \
	"  if (gba) {\n" \
	"    vec3 l = pow(c, vec3(2.7));\n" \
	"    l = mat3(0.82, 0.125, 0.195, 0.24, 0.665, 0.075, -0.06, 0.21, 0.73) * clamp(l * 0.94, 0.0, 1.0);\n" \
	"    return pow(clamp(l, 0.0, 1.0), vec3(1.0 / 2.2));\n" \
	"  }\n" \
	"  vec3 l = pow(c, vec3(2.2));\n" \
	"  l = mat3(0.80, 0.135, 0.195, 0.275, 0.64, 0.155, -0.075, 0.225, 0.65) * l;\n" \
	"  return pow(clamp(l * 0.95, 0.0, 1.0), vec3(1.0 / 2.2));\n" \
	"}\n"

static const char* FRAG_SRC =
	"#ifdef GL_FRAGMENT_PRECISION_HIGH\n"
	"precision highp float;\n"
	"#else\n"
	"precision mediump float;\n"
	"#endif\n"
	"uniform sampler2D uTex;\n"
	"uniform sampler2D uPrev;\n"
	"uniform vec2 uTexSize;\n"
	"uniform vec2 uScale;\n"
	"uniform float uSharp;\n"
	"uniform float uBlend;\n"
	"uniform float uOver;\n"
	"uniform float uFx;\n"
	"uniform float uColor;\n"
	"uniform float uTone;\n"
	"uniform float uFormula;\n"
	"uniform vec2 uMaxUv;\n"
	"varying vec2 vUv;\n"
	"vec3 toneFix(vec3 c) {\n"
	"  if (uTone < 0.5) return c;\n"
	"  float y = dot(c, vec3(0.299, 0.587, 0.114));\n"
	"  if (uTone < 1.5) {\n"
	"    c = mix(vec3(y), c, 1.08);\n"
	"    c = pow(clamp(c, 0.0, 1.0), vec3(1.1));\n"
	"    c = clamp((c - 0.015) / 0.985, 0.0, 1.0);\n"
	"  } else if (uTone < 2.5) {\n"
	"    c = mix(vec3(y), c, 1.3);\n"
	"    c = (c - 0.5) * 1.06 + 0.5;\n"
	"  } else {\n"
	"    c = pow(clamp(c, 0.0, 1.0), vec3(0.85));\n"
	"    c = mix(vec3(y), c, 1.05);\n"
	"  }\n"
	"  return clamp(c, 0.0, 1.0);\n"
	"}\n"
	LCD_FUNCS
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
	"  bool crt = uFx > 3.5 && uFx < 4.5;\n"
	"  if (crt) {\n"
	"    /* ブラウン管：画面のふちを少し丸く曲げる */\n"
	"    vec2 full = uMaxUv + 0.5 / uTexSize;\n"
	"    vec2 n = vUv / full * 2.0 - 1.0;\n"
	"    n *= 1.0 + n.yx * n.yx * vec2(0.035, 0.045);\n"
	"    if (abs(n.x) > 1.0 || abs(n.y) > 1.0) { gl_FragColor = vec4(0.0, 0.0, 0.0, 1.0); return; }\n"
	"    uv = (n * 0.5 + 0.5) * full;\n"
	"  }\n"
	"  uv = clamp(uv, 0.5 / uTexSize, uMaxUv);\n"
	"  vec3 c = texture2D(uTex, uv).rgb;\n"
	"  vec2 texel = crt ? uv * uTexSize : vUv * uTexSize;\n"
	"  if (uFx > 4.5) {\n"
	"    /* xBR 風（5）・HQ2x 風（6）：まわり 8 画素を見て、斜めの線をなめらかにする */\n"
	"    vec2 d = 1.0 / uTexSize;\n"
	"    vec2 f = fract(texel);\n"
	"    vec2 sg = sign(f - 0.5 + 0.0001);\n"
	"    vec2 q = sg.x > 0.0 ? vec2(f.x, 0.0) : vec2(1.0 - f.x, 0.0);\n"
	"    q.y = sg.y > 0.0 ? f.y : 1.0 - f.y;\n"
	"    vec2 b = clamp((floor(texel) + 0.5) * d, 0.5 * d, uMaxUv);\n"
	"    vec2 dx = vec2(sg.x * d.x, 0.0);\n"
	"    vec2 dy = vec2(0.0, sg.y * d.y);\n"
	"    vec3 E = texture2D(uTex, b).rgb;\n"
	"    vec3 P1 = texture2D(uTex, b + dx).rgb;\n"
	"    vec3 P2 = texture2D(uTex, b + dy).rgb;\n"
	"    vec3 PC = texture2D(uTex, b + dx + dy).rgb;\n"
	"    vec3 A1 = texture2D(uTex, b + dx - dy).rgb;\n"
	"    vec3 A2 = texture2D(uTex, b - dx + dy).rgb;\n"
	"    vec3 O1 = texture2D(uTex, b - dx).rgb;\n"
	"    vec3 O2 = texture2D(uTex, b - dy).rgb;\n"
	"    c = E;\n"
	"    if (uFx < 5.5) {\n"
	"      float wd1 = distance(E, A1) + distance(E, A2) + 4.0 * distance(P2, P1);\n"
	"      float wd2 = distance(P2, O1) + distance(P1, O2) + 4.0 * distance(E, PC);\n"
	"      if (wd1 < wd2 && distance(E, P1) > 0.02 && distance(E, P2) > 0.02) {\n"
	"        vec3 px = distance(E, P1) <= distance(E, P2) ? P1 : P2;\n"
	"        c = mix(E, px, smoothstep(1.25, 1.55, q.x + q.y));\n"
	"      }\n"
	"    } else {\n"
	"      vec3 yuv = vec3(0.299, 0.587, 0.114);\n"
	"      float s12 = step(abs(dot(P1 - P2, yuv)), 0.19) * step(distance(P1, P2), 0.12);\n"
	"      float se1 = step(abs(dot(E - P1, yuv)), 0.19) * step(distance(E, P1), 0.12);\n"
	"      float se2 = step(abs(dot(E - P2, yuv)), 0.19) * step(distance(E, P2), 0.12);\n"
	"      if (s12 > 0.5 && se1 < 0.5 && se2 < 0.5) {\n"
	"        c = mix(E, (P1 + P2) * 0.5, 0.75 * smoothstep(0.9, 1.6, q.x + q.y));\n"
	"      } else {\n"
	"        vec3 n1 = mix(E, P1, 0.25 * se1 * smoothstep(0.5, 1.0, q.x));\n"
	"        c = mix(n1, P2, 0.25 * se2 * smoothstep(0.5, 1.0, q.y));\n"
	"      }\n"
	"    }\n"
	"  }\n"
	"  if (uFx > 2.5 && uFx < 3.5) {\n"
	"    /* 輪郭なめらか（Scale2x / EPX 方式）：となりの画素と比べて角を丸める */\n"
	"    vec2 d = 1.0 / uTexSize;\n"
	"    vec2 f = fract(texel);\n"
	"    vec2 b = clamp((floor(texel) + 0.5) * d, 0.5 * d, uMaxUv);\n"
	"    vec3 E = texture2D(uTex, b).rgb;\n"
	"    vec3 B = texture2D(uTex, b - vec2(0.0, d.y)).rgb;\n"
	"    vec3 D = texture2D(uTex, b - vec2(d.x, 0.0)).rgb;\n"
	"    vec3 F = texture2D(uTex, b + vec2(d.x, 0.0)).rgb;\n"
	"    vec3 H = texture2D(uTex, b + vec2(0.0, d.y)).rgb;\n"
	"    float eDB = step(distance(D, B), 0.02);\n"
	"    float eBF = step(distance(B, F), 0.02);\n"
	"    float eDH = step(distance(D, H), 0.02);\n"
	"    float eHF = step(distance(H, F), 0.02);\n"
	"    c = E;\n"
	"    if (f.x < 0.5 && f.y < 0.5) { if (eDB > 0.5 && eBF < 0.5 && eDH < 0.5) c = D; }\n"
	"    else if (f.y < 0.5) { if (eBF > 0.5 && eDB < 0.5 && eHF < 0.5) c = F; }\n"
	"    else if (f.x < 0.5) { if (eDH > 0.5 && eDB < 0.5 && eHF < 0.5) c = D; }\n"
	"    else { if (eHF > 0.5 && eDH < 0.5 && eBF < 0.5) c = F; }\n"
	"  }\n"
	"  if (uOver > 0.0) c = clamp(c + uOver * (c - texture2D(uPrev, uv).rgb), 0.0, 1.0);\n" /* 液晶のオーバードライブ：変わった分を強めて、にじみ（見た目の遅れ）を減らす */
	"  if (uBlend > 0.0) c = mix(c, texture2D(uPrev, uv).rgb, uBlend);\n"
	"  if (uFx > 0.5 && uFx < 1.5) {\n"
	"    /* 液晶の格子：画素のふちを少し暗く */\n"
	"    vec2 g = abs(fract(texel) - 0.5) * 2.0;\n"
	"    c *= 1.0 - 0.35 * smoothstep(0.6, 1.0, max(g.x, g.y));\n"
	"  } else if (uFx > 1.5 && uFx < 2.5) {\n"
	"    /* 走査線：横の線を暗く */\n"
	"    c *= 1.0 - 0.3 * smoothstep(0.5, 1.0, abs(fract(texel.y) - 0.5) * 2.0);\n"
	"  } else if (uFx > 9.5 && uFx < 10.5) {\n"
	"    /* 液晶（サブピクセル）：1 つの画素を赤・緑・青の縦じまに分け、すき間を少し暗く */\n"
	"    vec2 fp = fract(texel);\n"
	"    float sub = floor(fp.x * 3.0);\n"
	"    vec3 mask = sub < 0.5 ? vec3(1.0, 0.35, 0.35) : (sub < 1.5 ? vec3(0.35, 1.0, 0.35) : vec3(0.35, 0.35, 1.0));\n"
	"    float edge = smoothstep(0.82, 1.0, abs(fp.y - 0.5) * 2.0);\n"
	"    c = min(c * mask * 1.7, vec3(1.0)) * (1.0 - 0.45 * edge);\n"
	"  } else if (crt) {\n"
	"    /* ブラウン管：走査線（明るい所ほど太く）と、赤・緑・青の縦じま */\n"
	"    float lum = dot(c, vec3(0.3, 0.6, 0.1));\n"
	"    float dy2 = (fract(texel.y) - 0.5) * 2.0;\n"
	"    c *= exp(-dy2 * dy2 * mix(2.6, 1.2, lum));\n"
	"    float m = mod(floor(gl_FragCoord.x), 3.0);\n"
	"    c *= m < 0.5 ? vec3(1.0, 0.78, 0.78) : (m < 1.5 ? vec3(0.78, 1.0, 0.78) : vec3(0.78, 0.78, 1.0));\n"
	"    c = min(c * 1.45, vec3(1.0));\n"
	"  }\n"
	"  c = lcdColor(c);\n"
	"  c = toneFix(c);\n"
	"  gl_FragColor = vec4(c, 1.0);\n"
	"}\n";

/*
 * 高画質の拡大（第24弾）
 *   XBR_SRC：xBR（レベル 2）。まわり 21 画素から斜めの線の向きを調べ、45 度・浅い・急な線をなめらかにする。
 *            2 段の高精細拡大（8）では、これを 2 回（2 倍 → 4 倍）かけてから、くっきり拡大で画面に出す。
 *   FSR_SRC：FSR 方式。なめらかに拡大（Catmull-Rom の 3 次）したうえで、まわりとの差に合わせて輪郭を強める（RCAS と同じ考え方）。
 *   どちらも、最後に液晶の色を合わせる（uTail が 1 のとき）。
 */
#define HQ_COMMON \
	"#ifdef GL_FRAGMENT_PRECISION_HIGH\n" \
	"precision highp float;\n" \
	"#else\n" \
	"precision mediump float;\n" \
	"#endif\n" \
	"uniform sampler2D uTex;\n" \
	"uniform vec2 uTexSize;\n" \
	"uniform vec2 uMaxUv;\n" \
	"uniform vec2 uOutSize;\n" \
	"uniform float uColor;\n" \
	"uniform float uTail;\n" \
	"uniform float uTone;\n" \
	"uniform float uFormula;\n" \
	"varying vec2 vUv;\n" \
	"vec3 toneFix(vec3 c) {\n" \
	"  if (uTone < 0.5) return c;\n" \
	"  float y = dot(c, vec3(0.299, 0.587, 0.114));\n" \
	"  if (uTone < 1.5) {\n" \
	"    c = mix(vec3(y), c, 1.08);\n" \
	"    c = pow(clamp(c, 0.0, 1.0), vec3(1.1));\n" \
	"    c = clamp((c - 0.015) / 0.985, 0.0, 1.0);\n" \
	"  } else if (uTone < 2.5) {\n" \
	"    c = mix(vec3(y), c, 1.3);\n" \
	"    c = (c - 0.5) * 1.06 + 0.5;\n" \
	"  } else {\n" \
	"    c = pow(clamp(c, 0.0, 1.0), vec3(0.85));\n" \
	"    c = mix(vec3(y), c, 1.05);\n" \
	"  }\n" \
	"  return clamp(c, 0.0, 1.0);\n" \
	"}\n" \
	"vec3 tx(vec2 p) { return texture2D(uTex, clamp(p, 0.5 / uTexSize, uMaxUv)).rgb; }\n" \
	LCD_FUNCS \
	"vec3 tail(vec3 c) {\n" \
	"  if (uTail < 0.5) return c;\n" \
	"  c = lcdColor(c);\n" \
	"  return toneFix(c);\n" \
	"}\n"

static const char* XBR_SRC = HQ_COMMON
	"float df(vec3 a, vec3 b) { vec3 d = abs(a - b); return dot(d, vec3(0.299, 0.587, 0.114)) * 3.0; }\n"
	"bool ne(vec3 a, vec3 b) { return df(a, b) > 0.04; }\n"
	"void main() {\n"
	"  vec2 d = 1.0 / uTexSize;\n"
	"  vec2 texel = vUv * uTexSize;\n"
	"  vec2 fp = fract(texel);\n"
	"  vec2 b0 = (floor(texel) + 0.5) * d;\n"
	"  /* 画素の中のどの角に近いかで、見る向きを回す（右下の角として計算する） */\n"
	"  vec2 sg = vec2(fp.x < 0.5 ? -1.0 : 1.0, fp.y < 0.5 ? -1.0 : 1.0);\n"
	"  vec2 q = vec2(fp.x < 0.5 ? 1.0 - fp.x : fp.x, fp.y < 0.5 ? 1.0 - fp.y : fp.y);\n"
	"  vec2 dx = vec2(sg.x * d.x, 0.0), dy = vec2(0.0, sg.y * d.y);\n"
	"  vec3 E = tx(b0), F = tx(b0 + dx), H = tx(b0 + dy), I = tx(b0 + dx + dy);\n"
	"  vec3 D = tx(b0 - dx), B = tx(b0 - dy), C = tx(b0 + dx - dy), G = tx(b0 - dx + dy);\n"
	"  vec3 F4 = tx(b0 + 2.0 * dx), H5 = tx(b0 + 2.0 * dy), I4 = tx(b0 + 2.0 * dx + dy), I5 = tx(b0 + dx + 2.0 * dy);\n"
	"  vec3 C4 = tx(b0 + 2.0 * dx - dy), G5 = tx(b0 - dx + 2.0 * dy);\n"
	"  float wd1 = df(E, C) + df(E, G) + df(I, F4) + df(I, H5) + 4.0 * df(H, F);\n"
	"  float wd2 = df(H, G5) + df(H, I5) + df(F, C4) + df(F, I4) + 4.0 * df(E, I);\n"
	"  bool edr = wd1 < wd2 && ne(E, F) && ne(E, H);\n"
	"  bool edrL = edr && (df(F, G) * 2.0 <= df(H, C)) && ne(E, G) && ne(D, G);\n"
	"  bool edrU = edr && (df(H, C) * 2.0 <= df(F, G)) && ne(E, C) && ne(B, C);\n"
	"  float a = 0.0;\n"
	"  if (edr) a = smoothstep(1.25, 1.55, q.x + q.y);\n"
	"  if (edrL) a = max(a, smoothstep(1.95, 2.35, q.x + 2.0 * q.y));\n"
	"  if (edrU) a = max(a, smoothstep(1.95, 2.35, 2.0 * q.x + q.y));\n"
	"  vec3 px = df(E, F) <= df(E, H) ? F : H;\n"
	"  gl_FragColor = vec4(tail(mix(E, px, a)), 1.0);\n"
	"}\n";

static const char* FSR_SRC = HQ_COMMON
	"vec4 cw(float x) { float x2 = x * x, x3 = x2 * x; return vec4(-0.5 * x3 + x2 - 0.5 * x, 1.5 * x3 - 2.5 * x2 + 1.0, -1.5 * x3 + 2.0 * x2 + 0.5 * x, 0.5 * x3 - 0.5 * x2); }\n"
	"vec3 bic(vec2 uv) {\n"
	"  vec2 p = uv * uTexSize - 0.5;\n"
	"  vec2 f = fract(p);\n"
	"  vec2 b = (floor(p) + 0.5) / uTexSize;\n"
	"  vec2 d = 1.0 / uTexSize;\n"
	"  vec4 wx = cw(f.x), wy = cw(f.y);\n"
	"  vec3 r = vec3(0.0);\n"
	"  for (int j = 0; j < 4; ++j) {\n"
	"    vec3 row = tx(b + vec2(-d.x, float(j - 1) * d.y)) * wx.x + tx(b + vec2(0.0, float(j - 1) * d.y)) * wx.y\n"
	"             + tx(b + vec2(d.x, float(j - 1) * d.y)) * wx.z + tx(b + vec2(2.0 * d.x, float(j - 1) * d.y)) * wx.w;\n"
	"    r += row * (j == 0 ? wy.x : (j == 1 ? wy.y : (j == 2 ? wy.z : wy.w)));\n"
	"  }\n"
	"  return clamp(r, 0.0, 1.0);\n"
	"}\n"
	"void main() {\n"
	"  vec2 o = 1.0 / uOutSize * (uMaxUv + 0.5 / uTexSize);\n"
	"  vec3 e = bic(vUv);\n"
	"  vec3 n = bic(vUv - vec2(0.0, o.y)), s = bic(vUv + vec2(0.0, o.y));\n"
	"  vec3 w = bic(vUv - vec2(o.x, 0.0)), r = bic(vUv + vec2(o.x, 0.0));\n"
	"  /* RCAS の考え方：まわりの明るさの幅に合わせて強さを決め、輪郭を強める（白飛び・黒つぶれしない範囲で） */\n"
	"  vec3 mn = min(min(n, s), min(w, r)), mx = max(max(n, s), max(w, r));\n"
	"  vec3 amp = clamp(min(mn, 1.0 - mx) / max(mx, 0.0001), 0.0, 1.0);\n"
	"  float wgt = -0.2 * sqrt(dot(amp, vec3(0.299, 0.587, 0.114)));\n"
	"  vec3 c = (e + (n + s + w + r) * wgt) / (1.0 + 4.0 * wgt);\n"
	"  gl_FragColor = vec4(tail(clamp(c, 0.0, 1.0)), 1.0);\n"
	"}\n";

/* ---------- 画面に出た時刻（EGL_ANDROID_get_frame_timestamps） ---------- */
#if defined(__ANDROID__)
typedef EGLBoolean (*EglNextFrameIdFn)(EGLDisplay, EGLSurface, uint64_t*);
typedef EGLBoolean (*EglFrameTimestampsFn)(EGLDisplay, EGLSurface, uint64_t, EGLint, const EGLint*, int64_t*);
static EglNextFrameIdFn eglNextFrameId = NULL;
static EglFrameTimestampsFn eglFrameTimestamps = NULL;
static bool glTimingOn = false;
#define GL_TIMING_RING 64
static uint64_t glTimingIds[GL_TIMING_RING];
static int64_t glTimingAt[GL_TIMING_RING];
static unsigned glTimingPos = 0;

static void glTimingSetup(void) {
	glTimingOn = false;
	const char* exts = eglQueryString(eglDpy, EGL_EXTENSIONS);
	if (!exts || !strstr(exts, "EGL_ANDROID_get_frame_timestamps")) return;
	eglNextFrameId = (EglNextFrameIdFn) eglGetProcAddress("eglGetNextFrameIdANDROID");
	eglFrameTimestamps = (EglFrameTimestampsFn) eglGetProcAddress("eglGetFrameTimestampsANDROID");
	if (!eglNextFrameId || !eglFrameTimestamps) return;
	if (!eglSurfaceAttrib(eglDpy, eglSurf, 0x3430 /* EGL_TIMESTAMPS_ANDROID */, EGL_TRUE)) return;
	memset(glTimingIds, 0, sizeof(glTimingIds));
	glTimingOn = true;
}

/* 出す直前：この絵の番号と時刻を覚える */
static void glTimingBeforeSwap(void) {
	if (!glTimingOn) return;
	uint64_t id = 0;
	if (!eglNextFrameId(eglDpy, eglSurf, &id)) return;
	glTimingIds[glTimingPos % GL_TIMING_RING] = id;
	glTimingAt[glTimingPos % GL_TIMING_RING] = nowNs();
	++glTimingPos;
}

/* 出したあと：数枚前の絵が実際に画面に出た時刻を聞く */
static void glTimingAfterSwap(void) {
	if (!glTimingOn || glTimingPos < 6) return;
	unsigned i = (glTimingPos - 6) % GL_TIMING_RING;
	if (!glTimingIds[i]) return;
	const EGLint names[1] = { 0x343A /* EGL_DISPLAY_PRESENT_TIME_ANDROID */ };
	int64_t v[1] = { -1 };
	if (eglFrameTimestamps(eglDpy, eglSurf, glTimingIds[i], 1, names, v) && v[0] > 0) {
		displayFeedback(glTimingAt[i], v[0]);
	}
	glTimingIds[i] = 0;
}
#else
static void glTimingSetup(void) {}
static void glTimingBeforeSwap(void) {}
static void glTimingAfterSwap(void) {}
#endif

static void swapBuffers(void) {
#ifdef USE_SWAPPY
	if (swappyOn) {
		SwappyGL_swap(eglDpy, eglSurf);
		return;
	}
#endif
	glTimingBeforeSwap();
	if (presentTimeWanted) {
		/* 出したい時刻：次の切り替わり（EGL_ANDROID_presentation_time） */
		static EGLBoolean (*presTime)(EGLDisplay, EGLSurface, int64_t) = NULL;
		static bool presLooked = false;
		if (!presLooked) {
			presLooked = true;
			presTime = (EGLBoolean (*)(EGLDisplay, EGLSurface, int64_t)) eglGetProcAddress("eglPresentationTimeANDROID");
		}
		int64_t t = vsyncPresentTarget(nowNs() + 2000000);
		if (presTime && t > 0) presTime(eglDpy, eglSurf, t);
	}
	if (glDamageNext[3] > 0) {
		/* 変わった所だけを知らせる（EGL_KHR_swap_buffers_with_damage） */
		static EGLBoolean (*swapDamage)(EGLDisplay, EGLSurface, const EGLint*, EGLint) = NULL;
		static bool swapDamageLooked = false;
		if (!swapDamageLooked) {
			swapDamageLooked = true;
			const char* ext = eglQueryString(eglDpy, EGL_EXTENSIONS);
			if (ext && strstr(ext, "EGL_KHR_swap_buffers_with_damage")) {
				swapDamage = (EGLBoolean (*)(EGLDisplay, EGLSurface, const EGLint*, EGLint)) eglGetProcAddress("eglSwapBuffersWithDamageKHR");
			}
		}
		EGLint rect[4] = { glDamageNext[0], glDamageNext[1], glDamageNext[2], glDamageNext[3] };
		glDamageNext[3] = 0;
		if (swapDamage && swapDamage(eglDpy, eglSurf, rect, 1)) {
			glTimingAfterSwap();
			return;
		}
	}
	eglSwapBuffers(eglDpy, eglSurf);
	glTimingAfterSwap();
}

static GLuint compileShader(GLenum type, const char* src) {
	GLuint sh = glCreateShader(type);
	glShaderSource(sh, 1, &src, NULL);
	glCompileShader(sh);
	GLint ok = 0;
	glGetShaderiv(sh, GL_COMPILE_STATUS, &ok);
	if (!ok) {
		char log[512];
		glGetShaderInfoLog(sh, sizeof(log), NULL, log);
		LOGE("シェーダーのエラー: %s", log);
	}
	return sh;
}

/* 第28弾：作ったプログラム（シェーダー）をファイルに覚えておき、次からは作り直さない（glProgramBinary）。
 *   シェーダーを作るのは端末によって数十〜数百ミリ秒かかり、画面を付け直したとき（向きを変えた・戻ってきた）に
 *   止まって音がブツッとなることがある。GPU・ドライバーが変わったら名前が変わるので、古いものは使わない。 */
static uint64_t glHashStr(uint64_t h, const char* s) {
	while (s && *s) {
		h ^= (uint8_t) *s++;
		h *= 1099511628211ULL;
	}
	return h;
}

static GLuint glBuildProgram(const char* vsSrc, const char* fsSrc) {
	static void (*getBin)(GLuint, GLsizei, GLsizei*, GLenum*, void*) = NULL;
	static void (*putBin)(GLuint, GLenum, const void*, GLint) = NULL;
	static void (*progParam)(GLuint, GLenum, GLint) = NULL;
	static bool looked = false;
	if (!looked) {
		looked = true;
		getBin = (void (*)(GLuint, GLsizei, GLsizei*, GLenum*, void*)) eglGetProcAddress("glGetProgramBinary");
		putBin = (void (*)(GLuint, GLenum, const void*, GLint)) eglGetProcAddress("glProgramBinary");
		progParam = (void (*)(GLuint, GLenum, GLint)) eglGetProcAddress("glProgramParameteri");
		if (!getBin || !putBin) {
			getBin = (void (*)(GLuint, GLsizei, GLsizei*, GLenum*, void*)) eglGetProcAddress("glGetProgramBinaryOES");
			putBin = (void (*)(GLuint, GLenum, const void*, GLint)) eglGetProcAddress("glProgramBinaryOES");
		}
	}
	char path[640] = "";
	bool useCache = atomic_load(&glBinCache) && glCacheDir[0] && getBin && putBin;
	if (useCache) {
		uint64_t h = 1469598103934665603ULL;
		h = glHashStr(h, (const char*) glGetString(GL_RENDERER));
		h = glHashStr(h, (const char*) glGetString(GL_VERSION));
		h = glHashStr(h, vsSrc);
		h = glHashStr(h, "|");
		h = glHashStr(h, fsSrc);
		snprintf(path, sizeof(path), "%s/glprog_%016llx.bin", glCacheDir, (unsigned long long) h);
		FILE* f = fopen(path, "rb");
		if (f) {
			uint32_t fmt = 0;
			long len = 0;
			if (fread(&fmt, 4, 1, f) == 1 && fseek(f, 0, SEEK_END) == 0 && (len = ftell(f) - 4) > 0 && len < 4 * 1024 * 1024 && fseek(f, 4, SEEK_SET) == 0) {
				void* buf = malloc((size_t) len);
				if (buf && fread(buf, 1, (size_t) len, f) == (size_t) len) {
					GLuint prog = glCreateProgram();
					putBin(prog, (GLenum) fmt, buf, (GLint) len);
					GLint ok = 0;
					glGetProgramiv(prog, GL_LINK_STATUS, &ok);
					while (glGetError() != GL_NO_ERROR) {}
					if (ok) {
						free(buf);
						fclose(f);
						atomic_fetch_add(&glBinHits, 1);
						return prog;
					}
					glDeleteProgram(prog); /* ドライバーが変わった：作り直す */
				}
				free(buf);
			}
			fclose(f);
		}
	}
	GLuint vs = compileShader(GL_VERTEX_SHADER, vsSrc);
	GLuint fs = compileShader(GL_FRAGMENT_SHADER, fsSrc);
	GLuint prog = glCreateProgram();
	glAttachShader(prog, vs);
	glAttachShader(prog, fs);
	if (useCache && progParam) progParam(prog, 0x8257 /* GL_PROGRAM_BINARY_RETRIEVABLE_HINT */, GL_TRUE);
	glLinkProgram(prog);
	glDeleteShader(vs);
	glDeleteShader(fs);
	GLint ok = 0;
	glGetProgramiv(prog, GL_LINK_STATUS, &ok);
	if (ok && useCache) {
		GLint len = 0;
		glGetProgramiv(prog, 0x8741 /* GL_PROGRAM_BINARY_LENGTH */, &len);
		if (len > 0 && len < 4 * 1024 * 1024) {
			void* buf = malloc((size_t) len);
			GLenum fmt = 0;
			GLsizei got = 0;
			if (buf) {
				getBin(prog, len, &got, &fmt, buf);
				if (got > 0) {
					char tmp[660];
					snprintf(tmp, sizeof(tmp), "%s.tmp", path);
					FILE* f = fopen(tmp, "wb");
					if (f) {
						uint32_t f32 = (uint32_t) fmt;
						bool w = fwrite(&f32, 4, 1, f) == 1 && fwrite(buf, 1, (size_t) got, f) == (size_t) got;
						if (fclose(f) == 0 && w) rename(tmp, path);
						else unlink(tmp);
					}
				}
				free(buf);
			}
		}
		while (glGetError() != GL_NO_ERROR) {}
	}
	return prog;
}

static void hqCreate(struct HqProg* h, const char* src) {
	memset(h, 0, sizeof(*h));
	h->prog = glBuildProgram(VERT_SRC, src);
	GLint ok = 0;
	glGetProgramiv(h->prog, GL_LINK_STATUS, &ok);
	if (!ok) {
		LOGE("高画質の拡大のシェーダーを作れませんでした（ふつうの描き方にします）");
		glDeleteProgram(h->prog);
		h->prog = 0;
		return;
	}
	h->pos = glGetAttribLocation(h->prog, "aPos");
	h->uv = glGetAttribLocation(h->prog, "aUv");
	h->tex = glGetUniformLocation(h->prog, "uTex");
	h->texSize = glGetUniformLocation(h->prog, "uTexSize");
	h->maxUv = glGetUniformLocation(h->prog, "uMaxUv");
	h->outSize = glGetUniformLocation(h->prog, "uOutSize");
	h->color = glGetUniformLocation(h->prog, "uColor");
	h->tail = glGetUniformLocation(h->prog, "uTail");
	h->tone = glGetUniformLocation(h->prog, "uTone");
	h->formula = glGetUniformLocation(h->prog, "uFormula");
}

/* 途中の絵を入れる所（はじめて使うときに作る） */
static bool hqFboReady(void) {
	if (hqFbo[0]) return true;
	glGenFramebuffers(2, hqFbo);
	glGenTextures(2, hqTex);
	for (int i = 0; i < 2; ++i) {
		glBindTexture(GL_TEXTURE_2D, hqTex[i]);
		glTexImage2D(GL_TEXTURE_2D, 0, GL_RGBA, i ? HQ_TEX_W1 : HQ_TEX_W0, i ? HQ_TEX_H1 : HQ_TEX_H0, 0, GL_RGBA, GL_UNSIGNED_BYTE, NULL);
		glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_WRAP_S, GL_CLAMP_TO_EDGE);
		glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_WRAP_T, GL_CLAMP_TO_EDGE);
		glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_MIN_FILTER, GL_NEAREST);
		glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_MAG_FILTER, GL_NEAREST);
		glBindFramebuffer(GL_FRAMEBUFFER, hqFbo[i]);
		glFramebufferTexture2D(GL_FRAMEBUFFER, GL_COLOR_ATTACHMENT0, GL_TEXTURE_2D, hqTex[i], 0);
		if (glCheckFramebufferStatus(GL_FRAMEBUFFER) != GL_FRAMEBUFFER_COMPLETE) {
			LOGE("途中の絵を入れる所を作れませんでした");
			glBindFramebuffer(GL_FRAMEBUFFER, 0);
			glDeleteFramebuffers(2, hqFbo);
			glDeleteTextures(2, hqTex);
			hqFbo[0] = hqFbo[1] = hqTex[0] = hqTex[1] = 0;
			return false;
		}
	}
	glBindFramebuffer(GL_FRAMEBUFFER, 0);
	return true;
}

/* 高画質の拡大のプログラムで 1 回描く。flip = true は途中の絵（上下をそろえる）へ描くとき */
static void hqDraw(struct HqProg* h, GLuint tex, float texW, float texH, float u, float v, float outW, float outH, bool flip, bool tail) {
	glUseProgram(h->prog);
	glActiveTexture(GL_TEXTURE0);
	glBindTexture(GL_TEXTURE_2D, tex);
	glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_MIN_FILTER, GL_NEAREST);
	glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_MAG_FILTER, GL_NEAREST);
	const float quadScreen[] = { -1.f, 1.f, 0.f, 0.f, 1.f, 1.f, u, 0.f, -1.f, -1.f, 0.f, v, 1.f, -1.f, u, v };
	const float quadFbo[] = { -1.f, -1.f, 0.f, 0.f, 1.f, -1.f, u, 0.f, -1.f, 1.f, 0.f, v, 1.f, 1.f, u, v };
	glBindBuffer(GL_ARRAY_BUFFER, glVbo);
	glBufferData(GL_ARRAY_BUFFER, sizeof(quadScreen), flip ? quadFbo : quadScreen, GL_STREAM_DRAW);
	glEnableVertexAttribArray((GLuint) h->pos);
	glVertexAttribPointer((GLuint) h->pos, 2, GL_FLOAT, GL_FALSE, 4 * sizeof(float), (const void*) 0);
	glEnableVertexAttribArray((GLuint) h->uv);
	glVertexAttribPointer((GLuint) h->uv, 2, GL_FLOAT, GL_FALSE, 4 * sizeof(float), (const void*) (2 * sizeof(float)));
	glUniform1i(h->tex, 0);
	glUniform2f(h->texSize, texW, texH);
	glUniform2f(h->maxUv, u - 0.5f / texW, v - 0.5f / texH);
	glUniform2f(h->outSize, outW, outH);
	glUniform1f(h->color, colorKindNow());
	glUniform1f(h->tail, tail ? 1.f : 0.f);
	glUniform1f(h->tone, (float) atomic_load(&colorTone));
	glUniform1f(h->formula, (float) atomic_load(&colorFormula));
	glDrawArrays(GL_TRIANGLE_STRIP, 0, 4);
}

static bool glCreateObjects(void) {
	glProg = glBuildProgram(VERT_SRC, FRAG_SRC);
	GLint ok = 0;
	glGetProgramiv(glProg, GL_LINK_STATUS, &ok);
	if (!ok) {
		LOGE("GL program link failed");
		return false;
	}
	locPos = glGetAttribLocation(glProg, "aPos");
	locUv = glGetAttribLocation(glProg, "aUv");
	locTex = glGetUniformLocation(glProg, "uTex");
	locPrev = glGetUniformLocation(glProg, "uPrev");
	locTexSize = glGetUniformLocation(glProg, "uTexSize");
	locScale = glGetUniformLocation(glProg, "uScale");
	locSharp = glGetUniformLocation(glProg, "uSharp");
	locMaxUv = glGetUniformLocation(glProg, "uMaxUv");
	locBlend = glGetUniformLocation(glProg, "uBlend");
	locOver = glGetUniformLocation(glProg, "uOver");
	locFx = glGetUniformLocation(glProg, "uFx");
	locColor = glGetUniformLocation(glProg, "uColor");
	locTone = glGetUniformLocation(glProg, "uTone");
	locFormula = glGetUniformLocation(glProg, "uFormula");
	hqCreate(&hqXbr, XBR_SRC);
	hqCreate(&hqFsr, FSR_SRC);

	glGenTextures(2, glTex);
	void* black = calloc(TEX_W * TEX_H, 4);
	for (int i = 0; i < 2; ++i) {
		glBindTexture(GL_TEXTURE_2D, glTex[i]);
		glTexImage2D(GL_TEXTURE_2D, 0, GL_RGBA, TEX_W, TEX_H, 0, GL_RGBA, GL_UNSIGNED_BYTE, black);
		glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_WRAP_S, GL_CLAMP_TO_EDGE);
		glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_WRAP_T, GL_CLAMP_TO_EDGE);
	}
	free(black);
	glFilter = -1;

	glGenBuffers(1, &glVbo);
	return true;
}

#include "ahb.c"
#include "sc.c"
#include "gpuload.c" /* GPU の重さを先に知って高画質の拡大を軽くする */
static void vkDetach(void);
static void vkShutdownAll(void);
static bool vkAttach(ANativeWindow* win);
static bool vkActive;
static bool vkWanted;
static void glReleaseSurface(void) {
	vkDetach();
	scDetach();
	if (eglDpy == EGL_NO_DISPLAY) {
		return;
	}
	/* GPU で描いているときは、画面がなくても GL を使えるようにしておく（できない端末では外す） */
	if (!(hwActive() && eglMakeCurrent(eglDpy, EGL_NO_SURFACE, EGL_NO_SURFACE, eglCtx))) {
		eglMakeCurrent(eglDpy, EGL_NO_SURFACE, EGL_NO_SURFACE, EGL_NO_CONTEXT);
	}
	if (eglSurf != EGL_NO_SURFACE) {
		eglDestroySurface(eglDpy, eglSurf);
		eglSurf = EGL_NO_SURFACE;
	}
}

static void glShutdown(void) {
	vkShutdownAll();
	if (hwActive() && eglDpy != EGL_NO_DISPLAY && eglCtx != EGL_NO_CONTEXT) {
		/* ソフトウェアの描画に戻してから GL を片づける（GL の後片付けには文脈が要る） */
		if (eglGetCurrentContext() != eglCtx) {
			eglMakeCurrent(eglDpy, eglSurf, eglSurf, eglCtx);
		}
		hwDisable();
	}
	glReleaseSurface();
	if (eglDpy == EGL_NO_DISPLAY) {
		return;
	}
	if (eglCtx != EGL_NO_CONTEXT) {
		ahbRelease();
		eglDestroyContext(eglDpy, eglCtx); /* テクスチャなども一緒に消える */
		gqReset();
		eglCtx = EGL_NO_CONTEXT;
	}
	glProg = glVbo = 0;
	glTex[0] = glTex[1] = 0;
	hqXbr.prog = hqFsr.prog = 0;
	hqFbo[0] = hqFbo[1] = hqTex[0] = hqTex[1] = 0;
	eglTerminate(eglDpy);
	eglDpy = EGL_NO_DISPLAY;
}

/* 画面に「約 59.73fps のゲーム」と伝える（可変リフレッシュレートの端末で滑らかになる。Android 11 以降） */
static bool frameRateAlways = false; /* 画面のリフレッシュレートを必ず切り替えてもらう */
static void setWindowFrameRate(ANativeWindow* win) {
	typedef int32_t (*SetFrameRateFn)(ANativeWindow*, float, int8_t);
	typedef int32_t (*SetFrameRateStrategyFn)(ANativeWindow*, float, int8_t, int8_t);
	static SetFrameRateFn fn = NULL;
	static SetFrameRateStrategyFn fn2 = NULL;
	static bool looked = false;
	if (!looked) {
		looked = true;
		void* lib = dlopen("libandroid.so", RTLD_NOW);
		if (lib) {
			fn = (SetFrameRateFn) dlsym(lib, "ANativeWindow_setFrameRate");
			fn2 = (SetFrameRateStrategyFn) dlsym(lib, "ANativeWindow_setFrameRateWithChangeStrategy");
		}
	}
	if (!core) {
		return;
	}
	float fps = (float) core->frequency(core) / (float) core->frameCycles(core);
	if (fn2 && frameRateAlways) {
		/* Android 12 以降：途切れなく切り替えられなくても、ゲームに合ったリフレッシュレートにしてもらう */
		fn2(win, fps, 1 /* FIXED_SOURCE */, 1 /* CHANGE_FRAME_RATE_ALWAYS */);
	} else if (fn) {
		fn(win, fps, 1 /* FIXED_SOURCE */);
	}
}

static bool glAttach(ANativeWindow* win) {
	displayFeedbackReset(); /* 画面に出るまでの時間は、画面ごとに測り直す */
	damageReset(&glDamage); /* 新しい画面では、最初は全体を知らせる */
	/* Vulkan を使う（GPU で GBA を描く・Swappy・フロントバッファ描画は OpenGL だけなので、そのときは OpenGL） */
	/* 高画質の拡大（7〜10）・間の絵は OpenGL で描く */
	bool needGl = atomic_load(&screenEffect) >= 7 || frameInterp || atomic_load(&lcdOverdrive) > 0;
	/* SurfaceControl で直接出す（画面効果なし・間の絵なしのときだけ） */
	if (scWanted && !hwWanted() && !swappyOn && !extraFrontBuffer() && !needGl && atomic_load(&screenEffect) == 0 && !extraBfi() && scAttach(win)) {
		return true;
	}
	if (!hwWanted() && !swappyOn && !extraFrontBuffer() && !needGl && vkAttach(win)) {
		return true;
	}
	if (eglDpy == EGL_NO_DISPLAY) {
		eglDpy = eglGetDisplay(EGL_DEFAULT_DISPLAY);
		if (eglDpy == EGL_NO_DISPLAY || !eglInitialize(eglDpy, NULL, NULL)) {
			LOGE("eglInitialize failed");
			eglDpy = EGL_NO_DISPLAY;
			return false;
		}
		EGLint cfgAttr[] = {
			EGL_RENDERABLE_TYPE, EGL_OPENGL_ES2_BIT | 0x40 /* EGL_OPENGL_ES3_BIT */,
			EGL_SURFACE_TYPE, EGL_WINDOW_BIT | (extraFrontBuffer() ? 0x1000 /* EGL_MUTABLE_RENDER_BUFFER_BIT_KHR */ : 0),
			EGL_RED_SIZE, 8, EGL_GREEN_SIZE, 8, EGL_BLUE_SIZE, 8,
			EGL_NONE
		};
		EGLint n = 0;
		if (!eglChooseConfig(eglDpy, cfgAttr, &eglCfg, 1, &n) || n < 1) {
			cfgAttr[1] = EGL_OPENGL_ES2_BIT; /* OpenGL ES 3 がない古い端末 */
			n = 0;
		}
		if (n < 1 && (!eglChooseConfig(eglDpy, cfgAttr, &eglCfg, 1, &n) || n < 1)) {
			LOGE("eglChooseConfig failed");
			glShutdown();
			return false;
		}
	}
	if (eglCtx == EGL_NO_CONTEXT) {
		/* OpenGL ES 3 があれば使う（GPU で GBA を描くのに必要）。なければ 2 */
		const EGLint ctxAttr3[] = { EGL_CONTEXT_CLIENT_VERSION, 3, EGL_NONE };
		const EGLint ctxAttr[] = { EGL_CONTEXT_CLIENT_VERSION, 2, EGL_NONE };
		eglCtx = eglCreateContext(eglDpy, eglCfg, EGL_NO_CONTEXT, ctxAttr3);
#ifdef BUILD_GLES3
		hwContextEs3 = eglCtx != EGL_NO_CONTEXT;
#endif
		if (eglCtx == EGL_NO_CONTEXT) {
			eglCtx = eglCreateContext(eglDpy, eglCfg, EGL_NO_CONTEXT, ctxAttr);
		}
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
	glTimingSetup(); /* 実際に画面に出た時刻を測る（描き始めの自動調整・方式の比べ方に使う） */
	/* 普段は画面の更新待ちで止まらない（速さは音に合わせて決める）。画面同期モードでは切り替わりを待つ */
	eglSwapInterval(eglDpy, extraVideoSync() > 0 ? extraVideoSync() : (frameInterp ? 1 : 0)); /* 間の絵をはさむときは、切り替わりごとに 1 枚 */
	if (extraFrontBuffer()) {
		/* フロントバッファ描画：描いたものをすぐ画面に出す（対応端末のみ） */
		const char* exts = eglQueryString(eglDpy, EGL_EXTENSIONS);
		if (exts && strstr(exts, "EGL_ANDROID_front_buffer_auto_refresh") && strstr(exts, "EGL_KHR_mutable_render_buffer")) {
			eglSurfaceAttrib(eglDpy, eglSurf, EGL_RENDER_BUFFER, EGL_SINGLE_BUFFER);
			eglSurfaceAttrib(eglDpy, eglSurf, 0x314C /* EGL_FRONT_BUFFER_AUTO_REFRESH_ANDROID */, EGL_TRUE);
			LOGI("フロントバッファ描画を使います");
		} else {
			LOGI("この端末はフロントバッファ描画に対応していません");
		}
	}
	setWindowFrameRate(win);
#ifdef USE_SWAPPY
	if (swappyOn) {
		SwappyGL_setWindow(win);
	}
#endif
	dirtyReset(); /* 新しい画面：絵は全部送り直す */
	if (!glProg) {
		if (!glCreateObjects()) {
			return false;
		}
		ahbSetup(); /* 使えれば、絵をコピーせず GPU に渡す */
	}
	hwEnable();
	return true;
}

#include "vulkan.c"

/* newFrame = true なら新しいフレームを送る（false は同じ絵の描き直し） */
static void presentFrameEx(bool newFrame) {
	if (scActive) {
		scPresent(newFrame);
		return;
	}
	if (vkActive) {
		vkPresent(newFrame, false);
		if (newFrame && extraBfi()) {
			vkPresent(false, true); /* 黒挿入 */
		}
		return;
	}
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

	int mode = atomic_load(&filterMode);
#ifdef BUILD_GLES3
	bool hw = hwActive();
	if (hw) {
		hwRestoreState();
		glUseProgram(glProg);
	}
#else
	bool hw = false;
#endif
	if (newFrame && !hw) {
		glCur ^= 1;
	}
	for (int i = 0; i < 2; ++i) {
		glActiveTexture(GL_TEXTURE0 + i);
		glBindTexture(GL_TEXTURE_2D, glTex[i == 0 ? glCur : glCur ^ 1]);
		if (mode != glFilter) {
			GLint f = mode == 0 ? GL_NEAREST : GL_LINEAR;
			glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_MIN_FILTER, f);
			glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_MAG_FILTER, f);
		}
	}
	glFilter = mode;
	glActiveTexture(GL_TEXTURE0);
	float texW = TEX_W, texH = TEX_H, u = (float) vidW / TEX_W, v = (float) vidH / TEX_H;
#ifdef BUILD_GLES3
	if (hw) {
		/* GPU で描いた絵（前のフレームの代わりにも同じものを使う） */
		int sc = hwTexScale();
		GLint f = mode == 0 ? GL_NEAREST : GL_LINEAR;
		for (int i = 1; i >= 0; --i) {
			glActiveTexture(GL_TEXTURE0 + i);
			glBindTexture(GL_TEXTURE_2D, hwTexture());
			glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_MIN_FILTER, f);
			glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_MAG_FILTER, f);
		}
		glFilter = -1;
		texW = 240.f * sc;
		texH = 160.f * sc;
		u = 1.f;
		v = 1.f;
	} else
#endif
	{
	glBindTexture(GL_TEXTURE_2D, glTex[glCur]);
	glPixelStorei(GL_UNPACK_ALIGNMENT, 4);
	{
		/* 2 本目のエミュレーターで先読みしているときは、その絵を見せる */
		const color_t* src = (aheadCore && aheadValid && aheadVideo) ? aheadVideo : videoBuffer;
		src = lcdGhost(src, newFrame); /* GB の液晶の残像 */
		src = newFrame ? avDelay(src) : avCurrent(src); /* 音が遅れて届くときは、絵も遅らせる */
		glDamageSrc = src;
		/* 前に入れた絵と違う行の範囲だけ送る */
		unsigned y0, y1;
		if (dirtyRange(glCur, src, vidW, vidH, &y0, &y1) && !ahbUpload(glCur, src, vidW, y0, y1)) {
			glTexSubImage2D(GL_TEXTURE_2D, 0, 0, (GLint) y0, MAX_W, (GLsizei) (y1 - y0), GL_RGBA, GL_UNSIGNED_BYTE, src + (size_t) y0 * MAX_W);
		}
	}
	}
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
	glUniform1i(locPrev, 1);
	glUniform2f(locTexSize, texW, texH);
	glUniform2f(locScale, sx < 1.f ? 1.f : sx, sy < 1.f ? 1.f : sy);
	glUniform1f(locSharp, mode == 1 ? 1.f : 0.f);
	{
		static const float ghost[4] = { 0.f, 0.25f, 0.5f, 0.65f };
		int gl = atomic_load(&ghostLevel);
		if (gl <= 0 && atomic_load(&frameBlend)) {
			gl = 2;
		}
		glUniform1f(locBlend, hw || gl >= 4 ? 0.f : ghost[gl < 0 ? 0 : gl]); /* 4 = 液晶の残像（CPU でやる） */
		/* オーバードライブは新しい絵のときだけ（残像と一緒には使わない） */
		int od = atomic_load(&lcdOverdrive);
		glUniform1f(locOver, newFrame && gl <= 0 && !hw && od > 0 ? (od == 1 ? 0.25f : 0.5f) : 0.f);
	}
	{
		int f = fxEffective();
		glUniform1f(locFx, f >= 7 && f <= 9 ? 0.f : (float) f); /* 7〜9 は別のプログラムで描く（GPU で描いているときは使わない） */
	}
	glUniform1f(locColor, colorKindNow());
	glUniform1f(locTone, (float) atomic_load(&colorTone));
	glUniform1f(locFormula, (float) atomic_load(&colorFormula));
	glUniform2f(locMaxUv, hw ? 1.f - 0.5f / texW : ((float) vidW - 0.5f) / TEX_W, hw ? 1.f - 0.5f / texH : ((float) vidH - 0.5f) / TEX_H);

	int fxNow = fxEffective();
	if (!hw && fxNow >= 7 && fxNow <= 9 && hqXbr.prog && hqFsr.prog && (fxNow != 8 || hqFboReady())) {
		/* 高画質の拡大（7・8・9） */
		bool gqOn = gqBegin(); /* GPU の時間を測る */
		float uSrc = (float) vidW / TEX_W, vSrc = (float) vidH / TEX_H;
		if (fxNow == 7) {
			glViewport(0, 0, sw, sh);
			hqDraw(&hqXbr, glTex[glCur], TEX_W, TEX_H, uSrc, vSrc, (float) sw, (float) sh, false, true);
		} else if (fxNow == 9) {
			glViewport(0, 0, sw, sh);
			hqDraw(&hqFsr, glTex[glCur], TEX_W, TEX_H, uSrc, vSrc, (float) sw, (float) sh, false, true);
		} else {
			/* 2 段：xBR で 2 倍 → もう一度 xBR で 4 倍 → くっきり拡大で画面へ */
			glBindFramebuffer(GL_FRAMEBUFFER, hqFbo[0]);
			glViewport(0, 0, (GLsizei) vidW * 2, (GLsizei) vidH * 2);
			hqDraw(&hqXbr, glTex[glCur], TEX_W, TEX_H, uSrc, vSrc, vidW * 2.f, vidH * 2.f, true, false);
			glBindFramebuffer(GL_FRAMEBUFFER, hqFbo[1]);
			glViewport(0, 0, (GLsizei) vidW * 4, (GLsizei) vidH * 4);
			hqDraw(&hqXbr, hqTex[0], HQ_TEX_W0, HQ_TEX_H0, vidW * 2.f / HQ_TEX_W0, vidH * 2.f / HQ_TEX_H0, vidW * 4.f, vidH * 4.f, true, false);
			glBindFramebuffer(GL_FRAMEBUFFER, 0);
			glViewport(0, 0, sw, sh);
			glUseProgram(glProg);
			glActiveTexture(GL_TEXTURE0);
			glBindTexture(GL_TEXTURE_2D, hqTex[1]);
			glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_MIN_FILTER, GL_LINEAR);
			glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_MAG_FILTER, GL_LINEAR);
			glActiveTexture(GL_TEXTURE1);
			glBindTexture(GL_TEXTURE_2D, hqTex[1]);
			glActiveTexture(GL_TEXTURE0);
			const float q2[] = { -1.f, 1.f, 0.f, 0.f, 1.f, 1.f, vidW * 4.f / HQ_TEX_W1, 0.f, -1.f, -1.f, 0.f, vidH * 4.f / HQ_TEX_H1, 1.f, -1.f, vidW * 4.f / HQ_TEX_W1, vidH * 4.f / HQ_TEX_H1 };
			glBindBuffer(GL_ARRAY_BUFFER, glVbo);
			glBufferData(GL_ARRAY_BUFFER, sizeof(q2), q2, GL_STREAM_DRAW);
			glEnableVertexAttribArray((GLuint) locPos);
			glVertexAttribPointer((GLuint) locPos, 2, GL_FLOAT, GL_FALSE, 4 * sizeof(float), (const void*) 0);
			glEnableVertexAttribArray((GLuint) locUv);
			glVertexAttribPointer((GLuint) locUv, 2, GL_FLOAT, GL_FALSE, 4 * sizeof(float), (const void*) (2 * sizeof(float)));
			glUniform2f(locTexSize, HQ_TEX_W1, HQ_TEX_H1);
			float s4x = (float) sw / (vidW * 4.f), s4y = (float) sh / (vidH * 4.f);
			glUniform2f(locScale, s4x < 1.f ? 1.f : s4x, s4y < 1.f ? 1.f : s4y);
			glUniform1f(locSharp, 1.f);
			glUniform1f(locBlend, 0.f);
			glUniform1f(locOver, 0.f);
			glUniform1f(locFx, 0.f);
			glUniform2f(locMaxUv, (vidW * 4.f - 0.5f) / HQ_TEX_W1, (vidH * 4.f - 0.5f) / HQ_TEX_H1);
			glDrawArrays(GL_TRIANGLE_STRIP, 0, 4);
			glFilter = -1;
		}
		gqEnd(gqOn);
		glUseProgram(glProg);
		glFilter = -1; /* テクスチャの拡大方法を書き換えたので、次は設定し直す */
		ahbAfterDraw();
		swapBuffers();
		return;
	}
	if (newFrame && frameInterp && !hw && extraVideoSync() <= 0) {
		/* 120Hz の画面：まず前の絵と今の絵の間（半分ずつ混ぜた絵）を出し、次の切り替わりで今の絵を出す */
		glUniform1f(locBlend, 0.5f);
		glUniform1f(locOver, 0.f);
		glDrawArrays(GL_TRIANGLE_STRIP, 0, 4);
		swapBuffers();
		{
			static const float ghost[4] = { 0.f, 0.25f, 0.5f, 0.65f };
			int gl = atomic_load(&ghostLevel);
			if (gl <= 0 && atomic_load(&frameBlend)) gl = 2;
			glUniform1f(locBlend, gl >= 4 ? 0.f : ghost[gl < 0 ? 0 : gl]);
		}
	}
	/* 第29弾の「絵を描いた GPU の時間を測る」は、GBA を GPU で描くとき画面が真っ黒になる端末があったのでやめた。
	 *   GPU の時間は、高画質の拡大を測ったときだけ伝える */
	glDrawArrays(GL_TRIANGLE_STRIP, 0, 4);
#ifdef BUILD_GLES3
	if (hw && newFrame) hwBlackCheck(sw, sh); /* GPU で描いた絵が真っ黒のままなら、ソフトウェアで描く */
#endif
	if (!hw) ahbAfterDraw();
	/* 変わった所だけを知らせる（GPU で GBA を描くとき・間の絵・黒挿入・高画質の拡大のときは全体） */
	glDamageNext[3] = 0;
	if (damageWanted && !hw && glDamageSrc && !frameInterp && !extraBfi() && extraVideoSync() <= 0) {
		uint64_t key = (uint64_t) sw * 7919u + (uint64_t) sh * 104729u + (uint64_t) fxEffective() * 31u + (uint64_t) mode * 131u +
			(uint64_t) atomic_load(&ghostLevel) * 17u + (uint64_t) atomic_load(&frameBlend) * 19u + (uint64_t) (colorKindNow() * 1000.f) * 23u +
			(uint64_t) atomic_load(&lcdOverdrive) * 41u + (uint64_t) vidW * 43u + (uint64_t) vidH * 47u;
		unsigned y0, y1;
		if (!damageCompute(&glDamage, glDamageSrc, vidW, vidH, key, &y0, &y1)) {
			y0 = 0;
			y1 = 1; /* 何も変わっていない：いちばん小さい所だけ */
		}
		int top, bottom;
		damageToScreen(y0, y1, vidH, sh, &top, &bottom);
		if (!(y0 == 0 && y1 == vidH)) {
			glDamageNext[0] = 0;
			glDamageNext[1] = sh - bottom; /* EGL は下から数える */
			glDamageNext[2] = sw;
			glDamageNext[3] = bottom - top > 0 ? bottom - top : 1;
		}
	} else {
		damageReset(&glDamage);
	}
	glDamageSrc = NULL;
	swapBuffers();
	if (newFrame && extraBfi()) {
		/* 黒挿入：次の画面の切り替わりを黒にして、動きをくっきりさせる（120Hz の画面用） */
		glClearColor(0.f, 0.f, 0.f, 1.f);
		glClear(GL_COLOR_BUFFER_BIT);
		swapBuffers();
	}
}

static void presentFrame(void) {
	presentFrameEx(true);
}

static bool eglSurfaceReady(void) {
	return eglSurf != EGL_NO_SURFACE || vkActive || scActive;
}

static bool swappyActive(void) {
	return swappyOn;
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
		presentFrameEx(false); /* 一時停止中でも最後の画面を出す */
	}
	atomic_store(&windowPending, false);
	pthread_cond_broadcast(&winCond);
	pthread_mutex_unlock(&winLock);
}

static void glThreadStart(void) {
	swappyStart();
	pthread_mutex_lock(&winLock);
	if (window && !atomic_load(&windowPending)) {
		glAttach(window);
	}
	pthread_mutex_unlock(&winLock);
	applyPendingWindow();
}
#else
static bool scWanted = false;
static void gpuHeadroomPoll(void) {}
#include "ahb.c"
#include "vulkan.c"
static void presentFrame(void) {}
static void presentFrameEx(bool newFrame) { (void) newFrame; }
static bool eglSurfaceReady(void) { return false; }
static bool swappyActive(void) { return false; }
static void applyPendingWindow(void) {}
static void glThreadStart(void) {}
static void glShutdown(void) {}
#endif

/* ---------- CPU の性能を保つ ---------- */
static bool hintNoPowerEff = true; /* 設定：Android 15 で「省電力を優先しない」と伝える（第27弾） */
#ifdef __ANDROID__
typedef struct APerformanceHintManager APerformanceHintManager;
typedef struct APerformanceHintSession APerformanceHintSession;
static APerformanceHintSession* hintSession = NULL;
static int (*hintReport)(APerformanceHintSession*, int64_t) = NULL;
static void (*hintClose)(APerformanceHintSession*) = NULL;
static int (*hintSetThreads)(APerformanceHintSession*, const int32_t*, size_t) = NULL;
static int32_t hintEmuTid = 0;
static int hintAudioTid = 0; /* ヒントに入れた音声出力のスレッド（開き直すと変わる） */

/* Android 13 以降：1 フレームの目標時間を伝えて、CPU の速さを落とされにくくする */
static void perfHintStart(int64_t targetNs) {
	void* lib = dlopen("libandroid.so", RTLD_NOW);
	if (!lib) {
		return;
	}
	APerformanceHintManager* (*getManager)(void) = (APerformanceHintManager* (*)(void)) dlsym(lib, "APerformanceHint_getManager");
	APerformanceHintSession* (*create)(APerformanceHintManager*, const int32_t*, size_t, int64_t) =
		(APerformanceHintSession* (*)(APerformanceHintManager*, const int32_t*, size_t, int64_t)) dlsym(lib, "APerformanceHint_createSession");
	hintReport = (int (*)(APerformanceHintSession*, int64_t)) dlsym(lib, "APerformanceHint_reportActualWorkDuration");
	hintClose = (void (*)(APerformanceHintSession*)) dlsym(lib, "APerformanceHint_closeSession");
	if (!getManager || !create || !hintReport) {
		return;
	}
	APerformanceHintManager* mgr = getManager();
	if (!mgr) {
		return;
	}
	int32_t tid = (int32_t) syscall(SYS_gettid);
	hintEmuTid = tid;
	hintAudioTid = 0;
	hintSetThreads = (int (*)(APerformanceHintSession*, const int32_t*, size_t)) dlsym(lib, "APerformanceHint_setThreads");
	hintSession = create(mgr, &tid, 1, targetNs);
	if (hintSession) {
		LOGI("Performance Hint を使います");
		/* Android 15：省電力よりも速さを優先してもらう（第27弾） */
		int (*preferEff)(APerformanceHintSession*, bool) = (int (*)(APerformanceHintSession*, bool)) dlsym(lib, "APerformanceHint_setPreferPowerEfficiency");
		if (preferEff && hintNoPowerEff && preferEff(hintSession, false) == 0) {
			LOGI("Performance Hint：省電力を優先しないように伝えました");
		}
	}
}

/* 音声出力のスレッドも同じヒントに入れる（Android 14 以降。音を作る側と出す側の両方の CPU を落とされにくくする） */
static void perfHintAddAudio(void) {
	if (!hintSession || !hintSetThreads) {
		return;
	}
	int at = atomic_load(&audioCbTid);
	if (!at || at == hintAudioTid) {
		return;
	}
	int32_t tids[2] = { hintEmuTid, at };
	hintAudioTid = at;
	if (hintSetThreads(hintSession, tids, 2) == 0) {
		LOGI("音声出力のスレッドも Performance Hint に入れました");
	}
}

static void perfHintReport(int64_t ns) {
	perfHintAddAudio();
	/* 第29弾：Android 15 以上では、GPU にかかった時間も一緒に伝える（GPU の速さも上げてもらう） */
	static bool looked2 = false;
	static void* (*wdCreate)(void) = NULL;
	static void (*wdStart)(void*, int64_t) = NULL;
	static void (*wdTotal)(void*, int64_t) = NULL;
	static void (*wdCpu)(void*, int64_t) = NULL;
	static void (*wdGpu)(void*, int64_t) = NULL;
	static int (*report2)(APerformanceHintSession*, void*) = NULL;
	static void* wd = NULL;
	if (!looked2) {
		looked2 = true;
		void* lib = dlopen("libandroid.so", RTLD_NOW);
		if (lib) {
			wdCreate = (void* (*)(void)) dlsym(lib, "AWorkDuration_create");
			wdStart = (void (*)(void*, int64_t)) dlsym(lib, "AWorkDuration_setWorkPeriodStartTimestampNanos");
			wdTotal = (void (*)(void*, int64_t)) dlsym(lib, "AWorkDuration_setActualTotalDurationNanos");
			wdCpu = (void (*)(void*, int64_t)) dlsym(lib, "AWorkDuration_setActualCpuDurationNanos");
			wdGpu = (void (*)(void*, int64_t)) dlsym(lib, "AWorkDuration_setActualGpuDurationNanos");
			report2 = (int (*)(APerformanceHintSession*, void*)) dlsym(lib, "APerformanceHint_reportActualWorkDuration2");
			if (wdCreate && wdStart && wdTotal && wdCpu && wdGpu && report2) wd = wdCreate();
		}
	}
	int64_t gpu = atomic_load(&gpuFrameNs);
	if (hintSession && wd && gpu > 0 && ns > 0 && atomic_load(&hintGpuWanted)) {
		int64_t now = nowNs();
		wdStart(wd, now - ns);
		wdTotal(wd, ns + gpu);
		wdCpu(wd, ns);
		wdGpu(wd, gpu);
		if (report2(hintSession, wd) == 0) return;
	}
	if (hintSession && hintReport) {
		hintReport(hintSession, ns);
	}
}

static void perfHintStop(void) {
	if (hintSession && hintClose) {
		hintClose(hintSession);
	}
	hintSession = NULL;
}
#else
static void perfHintStart(int64_t targetNs) { (void) targetNs; }
static void perfHintReport(int64_t ns) { (void) ns; }
static void perfHintStop(void) {}
#endif

/* 高性能な CPU コアだけで動かす（最大周波数がいちばん高いグループ） */
/* エミュレーションのスレッドを、端末が許すかぎり優先させる（リアルタイム → いちばん高い nice → 少し高い） */
static bool threadBoost = true;
/* 第28弾：このスレッドの「最低これだけの速さで動かす」目安（uclamp の util_min）を上げる。
 *   CPU の周波数が下がりすぎて 1 フレームの計算が間に合わない（音のブツブツ・遅れ）のを防ぐ。0〜1024 */
static atomic_int uclampMin = 512;
struct mgbaSchedAttr {
	uint32_t size, policy;
	uint64_t flags;
	int32_t nice;
	uint32_t priority;
	uint64_t runtime, deadline, period;
	uint32_t utilMin, utilMax;
};
static bool uclampThisThread(int utilMin) {
#ifdef __NR_sched_setattr
	struct mgbaSchedAttr a;
	memset(&a, 0, sizeof(a));
	a.size = sizeof(a);
	a.flags = 0x08 | 0x10 | 0x20; /* KEEP_POLICY・KEEP_PARAMS・UTIL_CLAMP_MIN */
	a.utilMin = (uint32_t) (utilMin < 0 ? 0 : utilMin > 1024 ? 1024 : utilMin);
	a.utilMax = 1024;
	if (syscall(__NR_sched_setattr, 0, &a, 0) == 0) {
		return true;
	}
#else
	(void) utilMin;
#endif
	return false;
}
/* 第29弾：タイマーの遅れの許し幅（timer slack）を最小にする。眠ったあと、決めた時刻ちょうどに起きる
 *   （Android はふつう 50µs、裏に回ると 50ms までずらしてまとめて起こすことがある） */
static atomic_bool timerSlackMin = true; /* 設定 */
static void timerSlackThisThread(void) {
#ifdef PR_SET_TIMERSLACK
	if (atomic_load(&timerSlackMin)) prctl(PR_SET_TIMERSLACK, 1UL, 0, 0, 0);
#endif
}

static void boostThisThread(void) {
	pid_t tid = (pid_t) syscall(SYS_gettid);
	timerSlackThisThread();
	if (threadBoost && atomic_load(&uclampMin) > 0 && uclampThisThread(atomic_load(&uclampMin))) {
		LOGI("エミュレーションのスレッドの最低の速さの目安：%d / 1024", atomic_load(&uclampMin));
	}
	if (threadBoost) {
		struct sched_param sp = { .sched_priority = 2 };
		if (sched_setscheduler(tid, SCHED_FIFO, &sp) == 0) {
			LOGI("エミュレーションのスレッドをリアルタイムの優先度で動かします");
			return;
		}
		for (int nice = -19; nice <= -10; ++nice) {
			if (setpriority(PRIO_PROCESS, (id_t) tid, nice) == 0) {
				LOGI("エミュレーションのスレッドの優先度：%d", nice);
				return;
			}
		}
	}
	setpriority(PRIO_PROCESS, (id_t) tid, -8);
}

static void pinToBigCores(void) {
	long maxFreq[32];
	long best = 0;
	int n = 0;
	for (int i = 0; i < 32; ++i) {
		char path[96];
		snprintf(path, sizeof(path), "/sys/devices/system/cpu/cpu%d/cpufreq/cpuinfo_max_freq", i);
		FILE* f = fopen(path, "r");
		maxFreq[i] = 0;
		if (!f) {
			continue;
		}
		if (fscanf(f, "%ld", &maxFreq[i]) != 1) {
			maxFreq[i] = 0;
		}
		fclose(f);
		if (maxFreq[i] > best) {
			best = maxFreq[i];
		}
		n = i + 1;
	}
	if (best <= 0) {
		return;
	}
	cpu_set_t set;
	CPU_ZERO(&set);
	int count = 0;
	for (int i = 0; i < n; ++i) {
		/* 最大の 7 割以上のコア（大コア＋プライムコア）を使う */
		if (maxFreq[i] >= best * 7 / 10) {
			CPU_SET(i, &set);
			++count;
		}
	}
	if (count > 0 && sched_setaffinity(0, sizeof(set), &set) == 0) {
		LOGI("高性能コア %d 個で動かします", count);
	}
}

/* ---------- 1 フレーム実行 ---------- */
static int16_t audioScratch[0x4000 * 2];

#include "audiofx.c" /* 補間の方式・ステレオ・音量そろえ・低音・広がり */

/* v1.16.17：GB の変換をコア本来の形に寄せる。
 *   GB の APU はコアの中で 131072Hz で音を作っている（GBAUDIO の SAMPLE_INTERVAL=32。
 *   開発版コアの audioSampleRate が返す値も 131072）。libretro (RetroArch) は、その
 *   コア本来の速さの音を受け取り、フロントエンド側のリサンプラで端末の速さに変える。
 *   安定版コア (0.10.5) には本来の速さで受け渡す口が無いので、blip の出口を 131072Hz
 *   にして（クロックとの比がちょうど 32 で割り切れる）、端末の速さへの変換は afx の
 *   補間（既定は sinc）に任せる。今までの「blip が端末の速さへ一段で変換」は GB だけやめる。
 *   開発版は最初からコア側のリサンプラで受けているので対象外。GBA も従来どおり */
static bool gbNativeConv = false;
#define GB_NATIVE_RATE 131072u
/* blip が出す速さ。DRC はこの値に比を掛けて出し直す（DRC の仕組み自体は変えない） */
static unsigned blipOutRate(void) {
	return gbNativeConv ? GB_NATIVE_RATE : afxSourceRate();
}

/* 作った音を出す（補間の方式を選んでいるときは、ここで端末の周波数に変える。
 * GB は gbNativeConv のときもここで変える） */
static void audioEmit(int16_t* s, unsigned frames, bool keep) {
	if (!afxUsesOwnResampler() && !gbNativeConv) {
		audioSink(s, frames, keep);
		return;
	}
	unsigned srcRate = gbNativeConv ? GB_NATIVE_RATE : (unsigned) AFX_SRC_RATE;
	static int16_t out[2048 * 7 * 2];
	for (unsigned off = 0; off < frames; off += 2048) {
		unsigned n = frames - off > 2048 ? 2048 : frames - off;
		unsigned got = afxResample(s + off * 2, n, out, 2048 * 7, srcRate);
		if (got) audioSink(out, got, keep);
	}
}

#ifdef MGBA_DEV
static struct mAudioResampler resampler;
static struct mAudioBuffer resampled;
static bool resamplerReady = false;
static unsigned resamplerRate = 0;

static void audioSetup(void) {
	gbNativeConv = false; /* 開発版はコア側のリサンプラで受けるので使わない */
	if (!resamplerReady) {
		mAudioBufferInit(&resampled, 0x4000, 2);
		mAudioResamplerInit(&resampler, mINTERPOLATOR_SINC);
		resamplerReady = true;
	}
	mAudioBufferClear(&resampled);
	resamplerRate = core->audioSampleRate(core);
	mAudioResamplerSetSource(&resampler, core->getAudioBuffer(core), resamplerRate, true);
	mAudioResamplerSetDestination(&resampler, &resampled, afxSourceRate());
	afxResampleReset();
}

static void drainAudio(bool keep) {
	unsigned rate = core->audioSampleRate(core);
	if (rate != resamplerRate) {
		/* ゲームが音の周波数を変えたとき */
		resamplerRate = rate;
		mAudioResamplerSetSource(&resampler, core->getAudioBuffer(core), rate, true);
	}
	mAudioResamplerProcess(&resampler);
	size_t n;
	while ((n = mAudioBufferRead(&resampled, audioScratch, 0x2000)) > 0) {
		audioEmit(audioScratch, (unsigned) n, keep);
	}
}
#else
static void audioSetup(void) {
	gbNativeConv = core->platform(core) == mPLATFORM_GB;
	blip_set_rates(core->getAudioChannel(core, 0), core->frequency(core), blipOutRate());
	blip_set_rates(core->getAudioChannel(core, 1), core->frequency(core), blipOutRate());
	afxResampleReset();
}

static void drainAudio(bool keep) {
	blip_t* left = core->getAudioChannel(core, 0);
	blip_t* right = core->getAudioChannel(core, 1);
	int avail = blip_samples_avail(left);
	while (avail > 0) {
		int n = avail > 0x4000 ? 0x4000 : avail;
		int got = blip_read_samples(left, audioScratch, n, true);
		blip_read_samples(right, audioScratch + 1, n, true);
		if (got > 0) {
			audioEmit(audioScratch, (unsigned) got, keep);
		}
		avail -= n;
		if (got <= 0) {
			break;
		}
	}
}
#endif

#include "audiox.c"
#include "safesave.c" /* 電池セーブを一時ファイル → 入れ替えで安全に書く */
#include "compat29.c" /* 第29弾：ヘッダーが壊れた ROM */

/* メモリの値を固定する（メモリ検索の「固定」） */
#define MAX_FREEZE 64
struct Freeze {
	uint32_t address;
	uint32_t value;
	int size;
};
static struct Freeze freezes[MAX_FREEZE];
static int freezeCount = 0;

static void applyFreezes(void) {
	if (raHardcoreBlocks()) {
		return; /* 実績のハードコアでは値の固定を使わない */
	}
	for (int i = 0; i < freezeCount; ++i) {
		struct Freeze* f = &freezes[i];
		switch (f->size) {
		case 1:
			core->busWrite8(core, f->address, (uint8_t) f->value);
			break;
		case 2:
			core->busWrite16(core, f->address, (uint16_t) f->value);
			break;
		default:
			core->busWrite32(core, f->address, f->value);
			break;
		}
	}
}

/* 通信ケーブル（下の「通信ケーブル」の節） */
static bool linkActive = false;
static void linkRunFrame(void);
static bool netActive = false;
static atomic_uint keysTapped = 0;  /* 前のフレームのあとで押されたボタン */
static unsigned tapThisFrame = 0;   /* このフレームで「押した」ことにするボタン */
static atomic_bool keepTaps = true; /* 設定：短い押しを取りこぼさない */
static void netRunFrame(void);
static bool rbActive;
static bool rbRunFrame(unsigned localKeys);

static void runOneFrame(bool keepAudio) {
	c3BeforeFrame();
	tapThisFrame = atomic_exchange(&keysTapped, 0);
	unsigned raw = atomic_load(&keys) | tapThisFrame; /* フレームのあいだに押して離した短い押しも取りこぼさない */
	/* 第31弾：連射をフレームに合わせて（rate フレームで 1 往復。前半は押す） */
	{
		unsigned tm = atomic_load(&turboHeld);
		if (tm) {
			int r = atomic_load(&turboRateFrames);
			if (r < 2) r = 2;
			turboNow = (turboFrame++ % (unsigned) r) < (unsigned) (r / 2) ? tm : 0;
			raw |= turboNow;
		} else {
			turboFrame = 0;
			turboNow = 0;
		}
	}
	unsigned k = gbxKeys(inputHookKeys(raw)); /* 起動時に色を選んだボタンは、離すまでゲームに渡さない */
	if (!rbActive) {
		core->setKeys(core, k); /* ロールバック通信では、2 人のボタンを合わせてから入れる */
	}
	applyFreezes();
	if (rbActive) {
		rbRunFrame(k); /* ロールバック通信：相手を待つあいだは動かさない */
	} else if (linkActive) {
		linkRunFrame();
	} else if (netActive) {
		netRunFrame();
	} else {
		latchFrameBegin(k); /* ゲームがボタンを読んだ瞬間に最新の入力を渡す */
		if (!gdbRunFrame() && !halfFrameRun()) {
			core->runFrame(core);
		}
		latchFrameEnd();
	}
	extrasFrame(true);
	gbxFrame(raw);
	drainAudio(keepAudio);
	/* たまりすぎたら古い音を捨てて遅延を抑える（ふだんは起きない） */
	unsigned queued = ringAvail();
	unsigned tooMuch = (unsigned) (audioSyncFrames + 2400 > AUDIO_MAX_FRAMES ? audioSyncFrames + 2400 : AUDIO_MAX_FRAMES);
	if (queued > tooMuch * 2) {
		atomic_fetch_add(&ringRead, queued - (unsigned) audioSyncFrames);
	} else if (queued > tooMuch && !atomic_load(&audioRaMode)) {
		/* v1.11.12：前は古い音をいきなり捨てていて、波が途中で切れて「ブチッ」と鳴っていた。
		 * 少しだけ（2%）速く鳴らして、聞こえないように減らす */
		atomic_store(&audioShrinkForce, true);
	}

	unsigned w, h;
	CORE_VIDEO_SIZE(core, &w, &h);
	sgbbCompose(&w, &h);
	if (w && h && w <= MAX_W && h <= MAX_H) {
		vidW = w;
		vidH = h;
	}
}

/*
 * ランアヘッド：本当のフレームを進めたあと、状態を保存して数フレーム先まで計算し、
 * その先の絵を見せてから元に戻す。ボタンを押してから画面が変わるまでが数フレーム短くなる。
 */
static void* runAheadState = NULL;
static size_t runAheadSize = 0;

/*
 * 先読みの軽い方式（Preemptive frames。RetroArch と同じ考え方）：
 *   ふだんは普通に 1 フレームずつ進め、直前 N フレームの始まりの状態を覚えておく。
 *   ボタンが変わったときだけ N フレーム前に戻り、新しいボタンで今まで計算し直す。
 *   見え方は先読み N フレームと同じで、ボタンが変わらないあいだは 1 フレーム分の計算で済む。
 */
static atomic_bool preemptive = false; /* 設定 */
#define PRE_MAX 4
static void* preState[PRE_MAX];
static size_t preSize = 0;
static int preCount = 0;   /* 覚えている状態の数 */
static int prePos = 0;     /* 次に書く場所 */
static unsigned preKeys = 0;
static atomic_int preRollbacks = 0;
/* 第27弾：入力が起きた時刻で、何フレーム前に戻るかを決める（届くのが遅れた分だけ戻す） */
static int64_t preStartNs[PRE_MAX];
static atomic_llong inputEventNs = 0;
static bool preUseTimestamp = true; /* 設定 */
static atomic_int preLastDepth = 0;  /* 最後に戻ったフレーム数（テスト・表示用） */

static void preemptiveReset(void) {
	for (int i = 0; i < PRE_MAX; ++i) {
		free(preState[i]);
		preState[i] = NULL;
	}
	preSize = 0;
	preCount = 0;
	prePos = 0;
}

static bool preemptiveFrame(bool keepAudio) {
	int n = runAhead > PRE_MAX ? PRE_MAX : runAhead;
	size_t size = core->stateSize(core);
	if (size != preSize) {
		preemptiveReset();
		for (int i = 0; i < PRE_MAX; ++i) {
			preState[i] = malloc(size);
			if (!preState[i]) {
				preemptiveReset();
				return false;
			}
		}
		preSize = size;
	}
	unsigned k = atomic_load(&keys) | turboNow;
	if (k != preKeys && preCount >= n) {
		/* ボタンが変わった：N フレーム前に戻り、新しいボタンで今まで計算し直す（絵と音は使わない） */
		int64_t ev = atomic_load(&inputEventNs);
		if (preUseTimestamp && ev > 0) {
			/* 入力が届くのが遅れた分（入力のあとに始まったフレームの数）だけ、さらに前に戻す（覚えている数まで） */
			int late = 0;
			for (int i = 1; i <= preCount; ++i) {
				int slot = (prePos - i + PRE_MAX * 2) % PRE_MAX;
				if (preStartNs[slot] >= ev) late = i;
				else break;
			}
			if (nowNs() - ev > 200000000LL) late = 0; /* 時刻が古すぎる：いつもどおり */
			n += late;
			if (n > preCount) n = preCount;
		}
		atomic_store(&preLastDepth, n);
		int oldest = (prePos - n + PRE_MAX * 2) % PRE_MAX;
		int savedRumble = rumbleSpecBegin();
		if (core->loadState(core, preState[oldest])) {
			unsigned gk = gbxKeys(inputHookKeys(k));
			for (int i = 0; i < n; ++i) {
				int slot = (oldest + i) % PRE_MAX;
				core->saveState(core, preState[slot]); /* 始まりの時刻（preStartNs）は前のまま */
				core->setKeys(core, gk);
				skipNextFrameDraw(core);
				core->runFrame(core);
				drainAudio(false);
			}
			atomic_fetch_add(&preRollbacks, 1);
		}
		rumbleSpecEnd(savedRumble);
	}
	preKeys = k;
	/* このフレームの始まりを覚えてから、ふつうに進める */
	if (core->saveState(core, preState[prePos])) {
		preStartNs[prePos] = nowNs();
		prePos = (prePos + 1) % PRE_MAX;
		if (preCount < PRE_MAX) ++preCount;
	}
	runOneFrame(keepAudio);
	return true;
}

static void runFrameWithRunAhead(bool keepAudio) {
	if (atomic_load(&preemptive) && runAhead > 0 && !rbActive && !netActive && !linkActive && preemptiveFrame(keepAudio)) {
		return;
	}
	bool ahead = runAhead > 0 && !rbActive;
	if (ahead) skipNextFrameDraw(core); /* 本体のこのフレームの絵は見せない（先読みの最後の絵を見せる） */
	runOneFrame(keepAudio);
	if (!ahead) {
		return;
	}
	size_t size = core->stateSize(core);
	if (size != runAheadSize) {
		free(runAheadState);
		runAheadState = malloc(size);
		runAheadSize = runAheadState ? size : 0;
	}
	if (!runAheadState || !core->saveState(core, runAheadState)) {
		return;
	}
	int savedRumble = rumbleSpecBegin();
	for (int i = 0; i < runAhead; ++i) {
		if (i < runAhead - 1) skipNextFrameDraw(core); /* 見せるのは最後の 1 枚だけ */
		core->setKeys(core, atomic_load(&keys) | turboNow);
		core->runFrame(core);
		drainAudio(false); /* 先読みの分の音は使わない */
	}
	core->loadState(core, runAheadState);
	rumbleSpecEnd(savedRumble);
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
	bool behind = queued < (unsigned) (audioSyncFrames / 2) || atomic_load(&audioBuffering); /* 音が途切れた＝追いついていない */
	if (behind && autoSkip < 2) {
		want = autoSkip + 1;
	} else if (!behind && queued > (unsigned) (audioSyncFrames * 5 / 6) && autoSkip > floorSkip) {
		want = autoSkip - 1;
	}
	if (want != autoSkip) {
		setFrameskip(want);
		autoSkipHold = 60;
	} else if (autoSkip < floorSkip) {
		setFrameskip(floorSkip);
	}
}

/* ---------- 巻き戻し ---------- */
static struct mCoreRewindContext rewindCtx;
static bool rewindInited = false;
static unsigned rewindTick = 0;
static unsigned rewindEntries = 0; /* 戻れる回数（最初の 1 つには戻らない：壊れた状態を読まないため） */
static int rewindCapacity = 900; /* 2 フレームごとに 1 回。900 回 ≒ 30 秒 */
#define REWIND_CAPACITY rewindCapacity

/* ---------- 統計（画面の隅に出す） ---------- */
static atomic_int statFps10 = 0;     /* fps × 10 */
static atomic_int statEmuUs = 0;     /* 1 フレームの計算時間（マイクロ秒） */

/* ---------- メインループ ---------- */
static void* emuMain(void* arg) {
	(void) arg;
	/* エミュレーションのスレッドを優先させる（画面のカクつき・音の途切れを減らす）。失敗しても続行 */
	boostThisThread();
	if (preferBigCores) {
		pinToBigCores();
	}
	glThreadStart();
	if (vsyncTimed || vsyncPacing || presentTimeWanted) vsyncStart(); /* 画面の切り替わりの時刻を測る */
	int64_t next = nowNs();
	unsigned shown = 0;
	int64_t fpsStart = nowNs();
	int fpsFrames = 0;
	int64_t periodInit = (int64_t) ((double) core->frameCycles(core) * 1e9 / (double) core->frequency(core));
	perfHintStart(periodInit);

	while (atomic_load(&running)) {
		if (atomic_load(&paused) && hwActive()) {
			/* 一時停止するとき：GPU の絵を CPU 側に写しておく（画面写真・メニューの縮小画像用） */
			pthread_mutex_lock(&coreLock);
			hwReadback();
			pthread_mutex_unlock(&coreLock);
		}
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
		if (c3SleepWait()) {
			/* ゲームがスリープ中：起こすボタンが押されるまで進めない */
			usleep(16000);
			next = nowNs();
			continue;
		}

		int64_t workStart = nowNs();
		pthread_mutex_lock(&coreLock);
		int64_t period = (int64_t) ((double) core->frameCycles(core) * 1e9 / (double) core->frequency(core));
		int ff = atomic_load(&fastForward);
		bool rw = atomic_load(&rewinding) && rewindInited;
		if (rw) {
			/* 巻き戻し：保存しておいた状態に 1 つ戻して 1 フレーム描く（等速で逆再生になる） */
			if (rewindEntries > 1 && REWIND_RESTORE(&rewindCtx, core)) {
				--rewindEntries;
				core->setKeys(core, 0);
				/* 巻き戻しの音：このフレームの音を逆向きに鳴らす（設定） */
				bool rwSound = atomic_load(&rewindSound) && atomic_load(&audioOn);
				if (rwSound) {
					tsReset();
					tsCapturing = true;
				}
				core->runFrame(core);
				drainAudio(false);
				if (rwSound) {
					tsCapturing = false;
					tsFlushReversed();
				}
			}
		} else if (ff > 1) {
			/* 倍速：ff フレーム進めて最後の 1 枚だけ描く */
			/* 早送りの音：全部のフレームの音を集めて、高さを変えずに縮めて鳴らす */
			tsCapturing = ffAudio && atomic_load(&audioOn);
			/* できるだけ速く：1 フレームの時間の 9 割を使い切るまで進める（最低 2 フレーム、最大 60 フレーム） */
			int n = 0;
			int64_t budget = workStart + period * 9 / 10;
			for (;;) {
				runOneFrame(false);
				raFrame();
				guardFrameDone();
				++n;
				if (ff != FF_MAX) {
					if (n >= ff) break;
				} else if (n >= 60 || (n >= 2 && nowNs() >= budget)) {
					break;
				}
			}
			if (tsCapturing) {
				tsFlush((double) n);
				tsCapturing = false;
			}
		} else {
			int slowNow = atomic_load(&slowPercent);
			bool slowSound = slowNow < 100 && atomic_load(&slowSoundOn) && atomic_load(&audioOn);
			if (tsInLen && !slowSound) tsReset(); /* 早送り・スローが終わった */
			aheadBegin(); /* 2 本目のランアヘッドを別のコアで同時に動かす */
			if (slowSound) {
				/* スロー中も、音の高さを変えずにゆっくり鳴らす（WSOLA で伸ばす） */
				tsCapturing = true;
				runFrameWithRunAhead(false);
				tsCapturing = false;
				tsFlush((double) slowNow / 100.0);
			} else {
				runFrameWithRunAhead(atomic_load(&audioOn) && slowNow >= 100); /* スロー中（音の設定がオフ）は音を止める */
			}
			raFrame(); /* 実績の判定（本当に進めたフレームだけ） */
			guardFrameDone(); /* 止まっていないか見る */
			if (!rbActive) probeStepFrame();
			aheadUpdate();
			drcUpdate();
			audioAutoTuneUpdate();
			fxLoadCheck();
			audioWatchdogCheck();
		}
		printerUpdate();
#if defined(__ANDROID__) && defined(BUILD_GLES3)
		if (hwActive() && atomic_load(&hwReadbackWanted)) {
			hwReadback(); /* 録画中は毎フレーム写す */
		}
#endif
		if (rewindInited && !rw && (++rewindTick & 1) == 0) {
			mCoreRewindAppend(&rewindCtx, core);
			if (rewindEntries < REWIND_CAPACITY) {
				++rewindEntries;
			}
		}
		pthread_mutex_unlock(&coreLock);
		int64_t workNs = nowNs() - workStart;
		perfHintReport(hsFrame(workNs)); /* 重かった場面に入ったら、遅れる前に CPU を上げてもらう */
		udFrame(workNs);
		frameDelayAutoUpdate(workNs);
		atomic_store(&statEmuUs, (int) (workNs / 1000));
#ifdef __linux__
		atomic_store(&emuCpuNow, sched_getcpu());
#endif

		/* フレームスキップ中は描いていないフレームを画面に送らない（電池の節約） */
		if (autoSkip == 0 || ff > 1 || rw || (shown++ % (unsigned) (autoSkip + 1)) == 0) {
			if (ff <= 1 && !rw && extraVideoSync() <= 0 && !swappyActive()) {
				vsyncPaceBeforePresent(period); /* 120Hz などで、出す時刻を切り替わりにそろえる */
			}
			presentFrame();
			inputHookPresented();
			++fpsFrames;
		}
		int64_t now = nowNs();
		if (now - fpsStart >= 1000000000LL) {
			avUpdate(period); /* 音の遅れに絵を合わせる（Bluetooth のとき） */
			audioXrunTune(); /* 音が途切れたら出力のバッファを大きくする */
			atomic_store(&statFps10, (int) (fpsFrames * 10000000000LL / (now - fpsStart)));
			fpsStart = now;
			fpsFrames = 0;
		}

		int slow = atomic_load(&slowPercent);
		if (slow < 100 && ff <= 1 && !rw) {
			/* スローモーション：時計で、ふだんより長い間隔で進める */
			next += period * 100 / (slow < 10 ? 10 : slow);
			now = nowNs();
			if (next < now - period * 4) {
				next = now;
			} else if (next > now) {
				sleepUntil(next);
			}
		} else if (ff <= 1 && !rw && (extraVideoSync() > 0 || swappyActive()) && eglSurfaceReady()) {
			/* 画面同期モード：画面の切り替わり（eglSwapBuffers の待ち）で速さが決まる。音は DRC で合わせる */
			if (vsyncTimed) {
				/* 次の切り替わりの直前に描き終わるよう、描き始めを遅らせる */
				vsyncTimedSleep(workNs);
			} else if (extraFrameDelay() > 0) {
				/* フレーム遅延：切り替わり直後に少し待ってからボタンを読む（入力から表示までが短くなる） */
				struct timespec ts = { 0, (long) extraFrameDelay() * 1000000L };
				nanosleep(&ts, NULL);
			}
			next = nowNs();
		} else if (ff <= 1 && !rw && atomic_load(&audioOn) && atomic_load(&audioReady)) {
			pthread_mutex_lock(&coreLock);
			updateAutoFrameskip();
			pthread_mutex_unlock(&coreLock);
			/*
			 * 音に合わせて進める：音の出力が実際に再生した分だけ次のフレームを作る。
			 * 時計で進めると、音の出力とわずかにずれて途切れ（プチプチ）が出るため。
			 * 音の出力が止まっていても固まらないよう、待つのは 3 フレーム分まで。
			 */
			int64_t limit = nowNs() + period * 3;
			while (ringAvail() > (unsigned) audioSyncFrames && atomic_load(&running) && !atomic_load(&paused) && nowNs() < limit) {
				/* 音の出力が「減った」と起こしてくれるまで眠る（最大 2ms ごとに見直す） */
				audioWaitForRoom(2000000);
			}
			next = nowNs();
		} else {
			if (ff <= 1) {
				pthread_mutex_lock(&coreLock);
				setFrameskip(atomic_load(&powerSave) ? 1 : 0); /* 音なしのときは省電力の分だけ */
				pthread_mutex_unlock(&coreLock);
			}
			next += period;
			now = nowNs();
			if (next < now - period * 4) {
				next = now; /* 大きく遅れたら追いつこうとせず仕切り直す */
			} else if (next > now) {
				sleepUntil(next);
			}
		}
	}
	perfHintStop();
	glShutdown();
	vsyncStop();
#ifdef __ANDROID__
	swappyStop();
#endif
	return NULL;
}


/* ======================================================================
 * 通信ケーブル（1 台の中で 2 本のゲームをつなぐ）
 *   mGBA の lockstep（Qt 版の対戦機能と同じ仕組み）を使う。
 *   1P はいつものスレッド、2P は専用のスレッドで動かし、
 *   通信の途中で相手を待つ必要があれば、そのスレッドを止めて待つ。
 *   2P の画面はソフトウェアで描く（GL は 1P だけ）。音は 1P だけ。
 * ====================================================================== */
#ifdef MGBA_DEV
/* 開発版の名前に合わせる */
#define REG_SIOCNT GBA_REG_SIOCNT
#define REG_SIOMLT_SEND GBA_REG_SIOMLT_SEND
#define REG_SIOMULTI0 GBA_REG_SIOMULTI0
#define REG_SIODATA32_LO GBA_REG_SIODATA32_LO
#define REG_SIODATA32_HI GBA_REG_SIODATA32_HI
#define REG_SIODATA8 GBA_REG_SIODATA8
#define SIO_MULTI GBA_SIO_MULTI
#define SIO_NORMAL_8 GBA_SIO_NORMAL_8
#define SIO_NORMAL_32 GBA_SIO_NORMAL_32
#endif
/* ノーマルモードの送受信の値（通信ケーブル・ネット・開発版でも共通） */
static inline uint32_t linkNormalRead(struct GBA* gba, bool is32) {
	return is32 ? ((uint32_t) gba->memory.io[REG_SIODATA32_LO >> 1] | ((uint32_t) gba->memory.io[REG_SIODATA32_HI >> 1] << 16))
	            : (uint32_t) (gba->memory.io[REG_SIODATA8 >> 1] & 0xFF);
}

#ifndef MGBA_DEV
static void linkNormalWrite(struct GBA* gba, bool is32, uint32_t v) {
	if (is32) {
		gba->memory.io[REG_SIODATA32_LO >> 1] = (uint16_t) v;
		gba->memory.io[REG_SIODATA32_HI >> 1] = (uint16_t) (v >> 16);
	} else {
		gba->memory.io[REG_SIODATA8 >> 1] = (uint16_t) (v & 0xFF);
	}
}
#endif

#ifndef MGBA_DEV
struct LinkPlayer {
	struct mCore* core;
	color_t* video;
	unsigned w, h;
	int awake;          /* 1 = 動いてよい、0 = 待つ */
	unsigned waitMask;  /* 1P：待っている相手 */
	int32_t cyclesPosted;
	bool sync;          /* true = 実時間で動く（通信していない） */
	uint32_t frames;
	struct GBASIOLockstepNode gbaNode;
	struct GBSIOLockstepNode gbNode;
};

#define LINK_MAX 4
static struct LinkPlayer linkP[LINK_MAX];
static int linkCount = 2; /* つないでいる台数（GBA は 4 台まで、GB は 2 台） */
static struct GBASIOLockstep gbaLockstep;
static struct GBSIOLockstep gbLockstep;
static struct mLockstep* lockstepBase = NULL;
static bool linkIsGba = false;
static pthread_mutex_t linkLock = PTHREAD_MUTEX_INITIALIZER;     /* lockstep の lock / unlock */
static pthread_mutex_t linkWaitLock = PTHREAD_MUTEX_INITIALIZER; /* 待ち合わせ用 */
static pthread_cond_t linkCond = PTHREAD_COND_INITIALIZER;
static pthread_t linkThreads[LINK_MAX];
static bool linkThreadStarted[LINK_MAX];
static atomic_bool link2Running = false;
static atomic_uint keysN[LINK_MAX];
static pthread_mutex_t core2Lock = PTHREAD_MUTEX_INITIALIZER; /* 2P〜4P のエミュレーター */
#ifdef __ANDROID__
static pthread_mutex_t win2Lock = PTHREAD_MUTEX_INITIALIZER;
static ANativeWindow* windowN[LINK_MAX];
static unsigned winNW[LINK_MAX], winNH[LINK_MAX];
#endif

static struct LinkPlayer* linkPlayer(int id) {
	return &linkP[id > 0 && id < linkCount ? id : 0];
}

static void linkWake(struct LinkPlayer* p) {
	p->awake = 1;
	pthread_cond_broadcast(&linkCond);
}

static void lsLock(struct mLockstep* l) { (void) l; pthread_mutex_lock(&linkLock); }
static void lsUnlock(struct mLockstep* l) { (void) l; pthread_mutex_unlock(&linkLock); }

static bool lsSignal(struct mLockstep* l, unsigned mask) {
	(void) l;
	pthread_mutex_lock(&linkWaitLock);
	struct LinkPlayer* p = &linkP[0];
	bool woke = false;
	p->waitMask &= ~mask;
	if (!p->waitMask && p->awake < 1) {
		linkWake(p);
		woke = true;
	}
	pthread_mutex_unlock(&linkWaitLock);
	return woke;
}

static bool lsWait(struct mLockstep* l, unsigned mask) {
	(void) l;
	pthread_mutex_lock(&linkWaitLock);
	struct LinkPlayer* p = &linkP[0];
	bool slept = false;
	p->waitMask |= mask;
	if (p->awake > 0) {
		p->awake = 0; /* 次の区切りで止まる */
		slept = true;
	}
	p->sync = true;
	pthread_mutex_unlock(&linkWaitLock);
	return slept;
}

static void lsAddCycles(struct mLockstep* l, int id, int32_t cycles) {
	(void) l;
	if (cycles < 0) {
		return;
	}
	pthread_mutex_lock(&linkWaitLock);
	struct LinkPlayer* p = linkPlayer(id);
	if (!id) {
		for (int i = 1; i < linkCount; ++i) {
			struct LinkPlayer* q = &linkP[i];
			bool syncMode;
			if (linkIsGba) {
				syncMode = q->gbaNode.d.p && q->gbaNode.d.p->mode > SIO_MULTI;
			} else {
				syncMode = false;
			}
			if (syncMode) {
				q->sync = true;
			} else {
				q->sync = false;
				q->cyclesPosted += cycles;
				if (q->awake < 1) {
					if (linkIsGba) {
						q->gbaNode.nextEvent += q->cyclesPosted;
					} else {
						q->gbNode.nextEvent += q->cyclesPosted;
					}
				}
				linkWake(q);
			}
		}
	} else {
		p->sync = true;
		p->cyclesPosted += cycles;
	}
	pthread_mutex_unlock(&linkWaitLock);
}

static int32_t lsUseCycles(struct mLockstep* l, int id, int32_t cycles) {
	(void) l;
	pthread_mutex_lock(&linkWaitLock);
	struct LinkPlayer* p = linkPlayer(id);
	p->cyclesPosted -= cycles;
	if (p->cyclesPosted <= 0) {
		p->awake = 0;
	}
	int32_t c = p->cyclesPosted;
	pthread_mutex_unlock(&linkWaitLock);
	return c;
}

static int32_t lsUnusedCycles(struct mLockstep* l, int id) {
	(void) l;
	pthread_mutex_lock(&linkWaitLock);
	int32_t c = linkPlayer(id)->cyclesPosted;
	pthread_mutex_unlock(&linkWaitLock);
	return c;
}

static bool linkTearingDown = false;

static void lsUnload(struct mLockstep* l, int id) {
	if (linkTearingDown) {
		return; /* 片付け中は何もしない */
	}
	pthread_mutex_lock(&linkWaitLock);
	if (id) {
		struct LinkPlayer* p = linkPlayer(id);
		p->sync = true;
		p->cyclesPosted = 0;
		struct LinkPlayer* m = &linkP[0];
		m->waitMask &= ~(1u << id);
		if (!m->waitMask && m->awake < 1) {
			linkWake(m);
		}
	} else {
		for (int i = 1; i < linkCount; ++i) {
			struct LinkPlayer* p = &linkP[i];
			p->sync = true;
			if (linkIsGba) {
				struct GBASIOLockstepNode* n = ((struct GBASIOLockstep*) l)->players[0];
				if (n) p->cyclesPosted += n->eventDiff;
			} else {
				struct GBSIOLockstepNode* n = ((struct GBSIOLockstep*) l)->players[0];
				if (n) p->cyclesPosted += n->eventDiff;
			}
			if (p->awake < 1) {
				if (linkIsGba) {
					p->gbaNode.nextEvent += p->cyclesPosted;
				} else {
					p->gbNode.nextEvent += p->cyclesPosted;
				}
				linkWake(p);
			}
		}
	}
	pthread_mutex_unlock(&linkWaitLock);
}

/* 止まっている間は待つ（running が false になったら抜ける） */
static void linkWaitAwake(struct LinkPlayer* p, atomic_bool* alive) {
	pthread_mutex_lock(&linkWaitLock);
	while (p->awake < 1 && atomic_load(alive)) {
		struct timespec ts;
		clock_gettime(CLOCK_REALTIME, &ts);
		ts.tv_nsec += 50000000;
		if (ts.tv_nsec >= 1000000000) {
			ts.tv_sec += 1;
			ts.tv_nsec -= 1000000000;
		}
		pthread_cond_timedwait(&linkCond, &linkWaitLock, &ts);
	}
	pthread_mutex_unlock(&linkWaitLock);
}

/* ---- GBA ノーマルモード（8 / 32 ビット）：mGBA 0.10 の仕組みは送る側が値を受け取れないため自前で交換する ---- */
struct LinkNormalBox {
	atomic_bool pending;
	uint32_t value;
};
static struct LinkNormalBox linkNormalBox[2];
static struct GBASIODriver linkNormalDrv[2];


/* 受けた値を入れたあと：送信中の印を消し、割り込みを入れる（通信ケーブル・ネット共通） */
static void linkNormalFinish(struct GBA* gba, struct GBASIO* sio) {
	bool started = GBASIONormalIsStart(sio->siocnt);
	sio->siocnt = GBASIONormalClearStart(sio->siocnt);
	gba->memory.io[REG_SIOCNT >> 1] = sio->siocnt;
	if (started && GBASIONormalIsIrq(sio->siocnt)) {
		GBARaiseIRQ(gba, GBA_IRQ_SIO, 0);
	}
}

static bool linkNormalInit(struct GBASIODriver* d) { (void) d; return true; }
static void linkNormalDeinit(struct GBASIODriver* d) { (void) d; }
static bool linkNormalLoad(struct GBASIODriver* d) { (void) d; return true; }
static bool linkNormalUnload(struct GBASIODriver* d) { (void) d; return true; }

static uint16_t linkNormalWriteRegister(struct GBASIODriver* d, uint32_t address, uint16_t value) {
	if (address != REG_SIOCNT) {
		return value;
	}
	struct GBASIO* sio = d->p;
	struct GBA* gba = sio->p;
	int me = d == &linkNormalDrv[1] ? 1 : 0;
	value |= 0x0004;
	if ((value & 0x0081) == 0x0081) {
		/* 送る側：相手の値をもらい、相手には自分の値を渡す（相手のスレッドで反映） */
		bool is32 = sio->mode == SIO_NORMAL_32;
		uint32_t mine = linkNormalRead(gba, is32);
		uint32_t theirs = is32 ? 0xFFFFFFFFu : 0xFF;
		struct mCore* other = linkP[1 - me].core;
		if (other && !linkTearingDown) {
			struct GBA* og = other->board;
			if (og->sio.mode == SIO_NORMAL_8 || og->sio.mode == SIO_NORMAL_32) {
				theirs = linkNormalRead(og, og->sio.mode == SIO_NORMAL_32);
				linkNormalBox[1 - me].value = mine;
				atomic_store(&linkNormalBox[1 - me].pending, true);
			}
		}
		linkNormalWrite(gba, is32, theirs);
		value &= ~0x0080;
		if (value & 0x4000) {
			GBARaiseIRQ(gba, GBA_IRQ_SIO, 0);
		}
	}
	return value;
}

/* 受ける側：届いた値を自分のスレッドで反映する */
static void linkNormalService(int me) {
	if (me > 1 || !linkIsGba || !atomic_load(&linkNormalBox[me].pending)) {
		return;
	}
	atomic_store(&linkNormalBox[me].pending, false);
	struct mCore* c = linkP[me].core;
	if (!c) {
		return;
	}
	struct GBA* gba = c->board;
	struct GBASIO* sio = &gba->sio;
	if (sio->mode != SIO_NORMAL_8 && sio->mode != SIO_NORMAL_32) {
		return;
	}
	linkNormalWrite(gba, sio->mode == SIO_NORMAL_32, linkNormalBox[me].value);
	linkNormalFinish(gba, sio);
}

/* 1P の 1 フレーム：細かい区切り（runLoop）ごとに、相手を待つ必要があれば待つ */
static void linkRunFrame(void) {
	uint32_t start = core->frameCounter(core);
	while (core->frameCounter(core) == start && atomic_load(&running)) {
		linkWaitAwake(&linkP[0], &running);
		linkNormalService(0);
		core->runLoop(core);
	}
	pthread_mutex_lock(&linkWaitLock);
	linkP[0].frames++;
	pthread_cond_broadcast(&linkCond);
	pthread_mutex_unlock(&linkWaitLock);
}

static void presentN(int idx) {
#ifdef __ANDROID__
	pthread_mutex_lock(&win2Lock);
	ANativeWindow* window2 = windowN[idx];
	if (window2) {
		struct LinkPlayer* p = &linkP[idx];
		if (winNW[idx] != p->w || winNH[idx] != p->h) {
			ANativeWindow_setBuffersGeometry(window2, (int32_t) p->w, (int32_t) p->h, WINDOW_FORMAT_RGBX_8888);
			winNW[idx] = p->w;
			winNH[idx] = p->h;
		}
		ANativeWindow_Buffer buf;
		if (ANativeWindow_lock(window2, &buf, NULL) == 0) {
			if ((unsigned) buf.width == p->w && (unsigned) buf.height == p->h) {
				uint32_t* dst = buf.bits;
				for (unsigned y = 0; y < p->h; ++y) {
					copyRowOpaque(dst + (size_t) y * buf.stride, (const uint32_t*) (p->video + (size_t) y * MAX_W), p->w);
				}
			}
			ANativeWindow_unlockAndPost(window2);
		}
	}
	pthread_mutex_unlock(&win2Lock);
#endif
}

/* 2P のスレッド */
static void* link2Main(void* arg) {
	int idx = (int) (intptr_t) arg;
	struct LinkPlayer* p = &linkP[idx];
	while (atomic_load(&link2Running)) {
		/* 一時停止中（メニューなど） */
		pthread_mutex_lock(&stateLock);
		while (atomic_load(&paused) && atomic_load(&link2Running)) {
			pthread_cond_wait(&stateCond, &stateLock);
		}
		pthread_mutex_unlock(&stateLock);
		if (!atomic_load(&link2Running)) {
			break;
		}
		/* 通信していないときは 1P のフレームに合わせて進む（1P より先に行かない） */
		pthread_mutex_lock(&linkWaitLock);
		while (p->sync && p->frames >= linkP[0].frames && !(linkP[0].awake < 1) && atomic_load(&link2Running) && !atomic_load(&paused)) {
			struct timespec ts;
			clock_gettime(CLOCK_REALTIME, &ts);
			ts.tv_nsec += 20000000;
			if (ts.tv_nsec >= 1000000000) {
				ts.tv_sec += 1;
				ts.tv_nsec -= 1000000000;
			}
			pthread_cond_timedwait(&linkCond, &linkWaitLock, &ts);
		}
		pthread_mutex_unlock(&linkWaitLock);
		linkWaitAwake(p, &link2Running);
		if (!atomic_load(&link2Running)) {
			break;
		}

		pthread_mutex_lock(&core2Lock);
		uint32_t before = p->core->frameCounter(p->core);
		p->core->setKeys(p->core, atomic_load(&keysN[idx]));
		linkNormalService(idx);
		p->core->runLoop(p->core);
		bool newFrame = p->core->frameCounter(p->core) != before;
		if (newFrame) {
			/* 2P の音は使わない（たまらないよう捨てる） */
			blip_t* l = p->core->getAudioChannel(p->core, 0);
			blip_t* r = p->core->getAudioChannel(p->core, 1);
			int n = blip_samples_avail(l);
			if (n > 0) {
				blip_clear(l);
				blip_clear(r);
			}
			unsigned w, h;
			CORE_VIDEO_SIZE(p->core, &w, &h);
			if (w && h && w <= MAX_W && h <= MAX_H) {
				p->w = w;
				p->h = h;
			}
		}
		pthread_mutex_unlock(&core2Lock);
		if (newFrame) {
			pthread_mutex_lock(&linkWaitLock);
			p->frames++;
			pthread_mutex_unlock(&linkWaitLock);
			presentN(idx);
		}
	}
	return NULL;
}

/* 2P のゲームを読み込んで、1P とつなぐ。1P を読み込んだあと、動かし始める前に呼ぶ */
/* 2P〜4P のエミュレーターを用意する */
static bool linkLoadPlayer(int idx, const char* romPath, const char* savePath) {
	struct LinkPlayer* p = &linkP[idx];
	struct VFile* rom = VFileOpen(romPath, O_RDONLY);
	if (!rom) {
		LOGE("%dP の ROM を開けません", idx + 1);
		return false;
	}
	p->core = mCoreFindVF(rom);
	if (!p->core || p->core->platform(p->core) != core->platform(core)) {
		LOGE("%dP の ROM は 1P と同じ機種（GBA どうし / GB・GBC どうし）にしてください", idx + 1);
		p->core = NULL;
		rom->close(rom);
		return false;
	}
	p->core->init(p->core);
	mCoreInitConfig(p->core, NULL);
	struct mCoreOptions opts = { .useBios = true, .skipBios = true, .volume = 0x100 };
	mCoreConfigLoadDefaults(&p->core->config, &opts);
	mCoreLoadForeignConfig(p->core, &p->core->config);
	p->video = calloc(MAX_W * MAX_H, sizeof(color_t));
	p->core->setVideoBuffer(p->core, p->video, MAX_W);
	p->core->setAudioBufferSize(p->core, 0x4000);
	if (!p->core->loadROM(p->core, rom)) {
		LOGE("%dP の ROM を読み込めません", idx + 1);
		mCoreConfigDeinit(&p->core->config);
		p->core->deinit(p->core);
		p->core = NULL;
		free(p->video);
		p->video = NULL;
		return false;
	}
	if (savePath && savePath[0]) {
		struct VFile* save = saveFileOpen(savePath);
		if (save) {
			p->core->loadSave(p->core, save);
		}
	}
	p->core->reset(p->core);
	CORE_VIDEO_SIZE(p->core, &p->w, &p->h);
	return true;
}

static void linkUnloadPlayer(int idx) {
	struct LinkPlayer* p = &linkP[idx];
	if (p->core) {
		p->core->unloadROM(p->core); /* 電池セーブを書き出す */
		mCoreConfigDeinit(&p->core->config);
		p->core->deinit(p->core);
		p->core = NULL;
	}
	free(p->video);
	p->video = NULL;
}

/* roms[0] が 2P、roms[1] が 3P、roms[2] が 4P */
static bool linkStart(const char** roms, const char** saves, int extra) {
	memset(linkP, 0, sizeof(linkP));
	linkIsGba = core->platform(core) == mPLATFORM_GBA;
	if (!linkIsGba && extra > 1) {
		LOGI("GB / GBC の通信ケーブルは 2 人までです（3P・4P は使いません）");
		extra = 1;
	}
	linkCount = 1 + extra;
	for (int i = 0; i < linkCount; ++i) {
		linkP[i].awake = 1;
		linkP[i].sync = true;
		atomic_store(&keysN[i], 0);
	}
	linkP[0].core = core;
	for (int i = 1; i < linkCount; ++i) {
		if (!linkLoadPlayer(i, roms[i - 1], saves[i - 1])) {
			for (int j = 1; j < i; ++j) {
				linkUnloadPlayer(j);
			}
			linkCount = 2;
			return false;
		}
	}

	if (linkIsGba) {
		GBASIOLockstepInit(&gbaLockstep);
		lockstepBase = &gbaLockstep.d;
	} else {
		GBSIOLockstepInit(&gbLockstep);
		lockstepBase = &gbLockstep.d;
	}
	lockstepBase->lock = lsLock;
	lockstepBase->unlock = lsUnlock;
	lockstepBase->signal = lsSignal;
	lockstepBase->wait = lsWait;
	lockstepBase->addCycles = lsAddCycles;
	lockstepBase->useCycles = lsUseCycles;
	lockstepBase->unusedCycles = lsUnusedCycles;
	lockstepBase->unload = lsUnload;
	lockstepBase->context = NULL;

	for (int i = 0; i < linkCount; ++i) {
		struct mCore* c = linkP[i].core;
		if (linkIsGba) {
			GBASIOLockstepNodeCreate(&linkP[i].gbaNode);
			GBASIOLockstepAttachNode(&gbaLockstep, &linkP[i].gbaNode);
			struct GBA* gba = c->board;
			GBASIOSetDriver(&gba->sio, &linkP[i].gbaNode.d, SIO_MULTI);
			if (i < 2) {
				/* ノーマルモードは 2 人のあいだだけ */
				memset(&linkNormalDrv[i], 0, sizeof(linkNormalDrv[i]));
				linkNormalDrv[i].init = linkNormalInit;
				linkNormalDrv[i].deinit = linkNormalDeinit;
				linkNormalDrv[i].load = linkNormalLoad;
				linkNormalDrv[i].unload = linkNormalUnload;
				linkNormalDrv[i].writeRegister = linkNormalWriteRegister;
				atomic_store(&linkNormalBox[i].pending, false);
				GBASIOSetDriver(&gba->sio, &linkNormalDrv[i], SIO_NORMAL_8);
				GBASIOSetDriver(&gba->sio, &linkNormalDrv[i], SIO_NORMAL_32);
			}
		} else {
			GBSIOLockstepNodeCreate(&linkP[i].gbNode);
			GBSIOLockstepAttachNode(&gbLockstep, &linkP[i].gbNode);
			struct GB* gb = c->board;
			GBSIOSetDriver(&gb->sio, &linkP[i].gbNode.d);
		}
	}
	linkActive = true;
	atomic_store(&link2Running, true);
	for (int i = 1; i < linkCount; ++i) {
		linkThreadStarted[i] = pthread_create(&linkThreads[i], NULL, link2Main, (void*) (intptr_t) i) == 0;
	}
	LOGI("通信ケーブルでつなぎました（%s・%d 人）", linkIsGba ? "GBA" : "GB", linkCount);
	return true;
}

static void linkStop(void) {
	if (!linkActive) {
		return;
	}
	atomic_store(&link2Running, false);
	pthread_mutex_lock(&linkWaitLock);
	for (int i = 0; i < linkCount; ++i) {
		linkP[i].awake = 1;
	}
	pthread_cond_broadcast(&linkCond);
	pthread_mutex_unlock(&linkWaitLock);
	pthread_mutex_lock(&stateLock);
	pthread_cond_broadcast(&stateCond);
	pthread_mutex_unlock(&stateLock);
	for (int i = 1; i < linkCount; ++i) {
		if (linkThreadStarted[i]) {
			pthread_join(linkThreads[i], NULL);
			linkThreadStarted[i] = false;
		}
	}
	linkTearingDown = true;
	for (int i = linkCount - 1; i >= 0; --i) {
		struct mCore* c = linkP[i].core;
		if (!c) {
			continue;
		}
		if (linkIsGba) {
			struct GBA* gba = c->board;
			GBASIOSetDriver(&gba->sio, NULL, SIO_MULTI);
			GBASIOSetDriver(&gba->sio, NULL, SIO_NORMAL_8);
			GBASIOSetDriver(&gba->sio, NULL, SIO_NORMAL_32);
			GBASIOLockstepDetachNode(&gbaLockstep, &linkP[i].gbaNode);
		} else {
			struct GB* gb = c->board;
			GBSIOSetDriver(&gb->sio, NULL);
			GBSIOLockstepDetachNode(&gbLockstep, &linkP[i].gbNode);
		}
	}
	for (int i = 1; i < linkCount; ++i) {
		linkUnloadPlayer(i);
	}
	linkActive = false;
	linkTearingDown = false;
}
#else
static void linkRunFrame(void) {
	core->runFrame(core);
}
static bool linkStart(const char** roms, const char** saves, int extra) {
	(void) roms;
	(void) saves;
	(void) extra;
	LOGE("開発版では通信ケーブルにまだ対応していません");
	return false;
}
static void linkStop(void) {}
#endif


#include <poll.h>
#include <netdb.h>
#include <netinet/in.h>
#include <netinet/tcp.h>
#include <arpa/inet.h>
#include <sys/socket.h>
#include "net.c"
#include "rollback.c"
#include "cheevos.c"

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
	audioWorkerStop();
#ifndef MGBA_DEV
	if (linkActive) {
		/* 1P が相手を待っていても抜けられるようにする */
		pthread_mutex_lock(&linkWaitLock);
		linkP[0].awake = 1;
		pthread_cond_broadcast(&linkCond);
		pthread_mutex_unlock(&linkWaitLock);
	}
#endif
	gdbWake(); /* GDB で止まっていても抜けられるようにする */
	stopThread();
	linkStop();
	netStop();
	rbStop();
	raStop();
	if (core) {
		rfSave(); /* ROM の中のセーブを残す（バッテリーレス化した ROM） */
		gbxUnload(); /* SGB の色を書き出す */
		sgbbStop();
		hsSave();    /* 重かった場面を書き出す */
		extrasUnload();
		perfUnload();
		undoForget();
		extraUnload();
	}
	romPrefaultStop();
	audioClose();
	if (core) {
		if (rewindInited) {
			mCoreRewindContextDeinit(&rewindCtx);
			rewindInited = false;
		}
		core->unloadROM(core); /* セーブデータはここで書き出される */
		mCoreConfigDeinit(&core->config);
		core->deinit(core);
		core = NULL;
	}
	free(videoBuffer);
	videoBuffer = NULL;
	free(runAheadState);
	runAheadState = NULL;
	runAheadSize = 0;
	preemptiveReset();
	freezeCount = 0;
	battlechipAttached = false;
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

/* ファイルを丸ごと読む */
static void* readWholeFile(const char* path, size_t* sizeOut) {
	struct VFile* vf = VFileOpen(path, O_RDONLY);
	if (!vf) {
		return NULL;
	}
	ssize_t size = vf->size(vf);
	void* data = NULL;
	if (size > 0) {
		data = malloc((size_t) size);
		vf->seek(vf, 0, SEEK_SET);
		if (data && vf->read(vf, data, (size_t) size) != size) {
			free(data);
			data = NULL;
		}
	}
	vf->close(vf);
	*sizeOut = data ? (size_t) size : 0;
	return data;
}

/* パッチを順番に当てた ROM をメモリ上に作る（複数パッチ対応） */
static struct VFile* buildPatchedRom(const char* romPath, char** patches, int patchCount) {
	size_t size = 0;
	void* rom = readWholeFile(romPath, &size);
	if (!rom) {
		return NULL;
	}
	for (int i = 0; i < patchCount; ++i) {
		struct VFile* pvf = VFileOpen(patches[i], O_RDONLY);
		if (!pvf) {
			LOGE("パッチを開けません: %s", patches[i]);
			continue;
		}
		struct Patch patch;
		if (!loadPatch(pvf, &patch)) {
			LOGE("パッチの形式が分かりません: %s", patches[i]);
			pvf->close(pvf);
			continue;
		}
		size_t outSize = patch.outputSize(&patch, size);
		void* out = malloc(outSize);
		if (out && patch.applyPatch(&patch, rom, size, out, outSize)) {
			free(rom);
			rom = out;
			size = outSize;
			LOGI("パッチを当てました: %s", patches[i]);
		} else {
			LOGE("パッチを当てられませんでした（元の ROM が違う可能性）: %s", patches[i]);
			free(out);
		}
		pvf->close(pvf);
	}
	struct VFile* vf = VFileMemChunk(rom, size);
	free(rom);
	return vf;
}

/* ゲームごとの上書き（セーブ種類・周辺機器）。リセットのたびに mGBA の既定値で上書きされるので毎回かける */
#include "compat2.c"
#include "compat3.c"
#include "gbextra.c"
#include "sgbborder.c" /* ほかの機種でもスーパーゲームボーイの枠を出す */

static void applyUserOverrides(void) {
	compat2Apply(); /* GB：カートリッジの種類（手で選んだもの・ヘッダーが壊れているときの推測） */
	if (core->platform(core) != mPLATFORM_GBA) {
		return;
	}
	struct GBA* gba = core->board;
	struct GBACartridgeOverride ov;
	memset(&ov, 0, sizeof(ov));
	ov.savetype = (enum SavedataType) userSaveType;
	ov.hardware = HW_NO_OVERRIDE;
	ov.idleLoop = IDLE_LOOP_NONE;
	ov.vbaBugCompat = gba->vbaBugCompat;
	int extra = userHardware;
	if (userRtcMode == 1) {
		extra |= HW_RTC;
	}
	if (extra) {
		/* 今ある周辺機器に足す */
		ov.hardware = (gba->memory.hw.devices & (HW_RTC | HW_RUMBLE | HW_LIGHT_SENSOR | HW_GYRO | HW_TILT | HW_GB_PLAYER_DETECTION)) | extra;
		if (gba->memory.ereader.p) {
			ov.hardware |= HW_EREADER;
		}
	}
	if (ov.savetype != SAVEDATA_AUTODETECT || ov.hardware != HW_NO_OVERRIDE) {
		GBAOverrideApply(gba, &ov);
	}
}

static void applyRtc(void) {
	if (userRtcOffsetMs != 0) {
		core->rtc.override = RTC_WALLCLOCK_OFFSET;
		core->rtc.value = userRtcOffsetMs;
	} else {
		core->rtc.override = RTC_NO_OVERRIDE;
	}
	c3RtcApply();
}

static void applyGbPalette(int preset) {
	const struct GBColorPreset* presets;
	size_t count = GBColorPresetList(&presets);
	if (preset < 0 || (size_t) preset >= count) {
		return;
	}
	for (int i = 0; i < 12; ++i) {
		char key[16];
		snprintf(key, sizeof(key), "gb.pal[%d]", i);
		mCoreConfigSetUIntValue(&core->config, key, presets[preset].colors[i] & 0xFFFFFF);
	}
}

/* ---------- JNI ---------- */
#define JNI_FN(name) Java_com_mgba_emulator_NativeLib_##name

static char** stringArray(JNIEnv* env, jobjectArray arr, int* countOut) {
	*countOut = 0;
	if (!arr) {
		return NULL;
	}
	int n = (*env)->GetArrayLength(env, arr);
	char** out = calloc((size_t) n + 1, sizeof(char*));
	for (int i = 0; i < n; ++i) {
		jstring s = (jstring) (*env)->GetObjectArrayElement(env, arr, i);
		out[i] = dupString(env, s);
		(*env)->DeleteLocalRef(env, s);
	}
	*countOut = n;
	return out;
}

static void freeStringArray(char** a, int n) {
	if (!a) {
		return;
	}
	for (int i = 0; i < n; ++i) {
		free(a[i]);
	}
	free(a);
}

/*
 * ゲームを読み込む。
 *   patches : 順番に当てるパッチ（.ips / .ups / .bps）
 *   keys/vals : 設定。mGBA の設定名はそのまま渡す。android. で始まるものはこのアプリ独自
 */
JNIEXPORT jboolean JNICALL JNI_FN(loadGame)(JNIEnv* env, jclass clazz, jstring jRom, jstring jSave, jobjectArray jPatches, jobjectArray jKeys, jobjectArray jVals) {
	(void) clazz;
	unloadCore();
	mLogSetDefaultLogger(&logger);

	char* romPath = dupString(env, jRom);
	char* savePath = dupString(env, jSave);
	int patchCount = 0, keyCount = 0, valCount = 0;
	char** patches = stringArray(env, jPatches, &patchCount);
	char** cfgKeys = stringArray(env, jKeys, &keyCount);
	char** cfgVals = stringArray(env, jVals, &valCount);
	int keyAlloc = keyCount;
	if (valCount < keyCount) {
		keyCount = valCount;
	}
	bool ok = false;
	extraReset();
	extrasReset();
	perfReset();

	/* アプリ独自の設定を先に読む */
	userSaveType = SAVEDATA_AUTODETECT;
	userHardware = 0;
	userRtcMode = 0;
	userRtcOffsetMs = 0;
	runAhead = 0;
	minSyncFrames = 0;
	rewindEnabled = false;
	audioSyncFrames = 2400;
	audioPrefillFrames = 1600;
	preferBigCores = true;
	int gbPalette = -1;
	int cgbColorize = 0;
	const char* link2Rom = NULL;
	const char* link2Save = NULL;
	const char* linkRoms[3] = { NULL, NULL, NULL };
	const char* linkSaves[3] = { NULL, NULL, NULL };
	int netMode = -1; /* -1 = 使わない、0 = 部屋を作る、1 = 入る */
	bool bootBios = false; /* マルチブートで受け取る（ソフトなし） */
	int rbMode = -1;  /* ロールバック通信：-1 = 使わない、0 = 部屋を作る、1 = 入る */
	const char* rbHostCfg = NULL;
	int rbPortCfg = 0;
	rbDelay = 1;
	rbMaxRollback = 10;
	rbPlayers = 2;
	for (int p = 0; p < RB_MAXP; ++p) rbMask[p] = 0x3FF;
	rbLinkRom[0] = 0;
	rbSaveStride = 2;
	rbDelayAuto = true;
	const char* netHost = NULL;
	int netPortCfg = 0;
	netTransport = 0;
	netRoom = 0;
	netSpeculate = true;
	netMultiSpeculate = false;
	netIpv6 = false;
	netDscp = true;
	netSmallSndBuf = true;
	atomic_store(&slowPercent, 100);
	raReset();
	compat2Reset();
	audioExtrasReset();
	audioLearnedFloorGame = 0;
	audioCbBursts = 0;
	audioCbFrames = 0;
	audioSplitCore = true;
	atomic_store(&audioRaMode, false);
	c3Reset();
	guardReset();
	safeSaveEnabled = true;
	afxReset();
	gbxReset();
	sgbbReset();
	latReset();
	gbxSetSavePath(savePath);
	sgbbSetSavePath(savePath);
	c3SetSavePath(savePath);
	hsLoad(savePath);
	vsyncTimed = false;
	vsyncTimeline = true;
	vsyncPacing = true;
	dirtyEnabled = true;
	vkWanted = true;
	scWanted = false;
	vkPresentPref = 0;
	atomic_store(&keepTaps, true);
	atomic_store(&keysTapped, 0);
	atomic_store(&preemptive, false);
	atomic_store(&netRedundant, true);
	atomic_store(&netDualPath, false);
	damageWanted = true;
	atomic_store(&slowSoundOn, true);
	atomic_store(&rewindSound, false);
	atomic_store(&dcCutOn, true);
	atomic_store(&audioStartBoost, true);
	atomic_store(&drcAlways, true);
	atomic_store(&drcClockWanted, true);
	atomic_store(&safeSaveAsync, true);
	atomic_store(&rewindThreaded, true);
	atomic_store(&audioShrinkWanted, true);
	atomic_store(&afxAutoLight, true);
	atomic_store(&udWanted, false);
	audioSameCluster = true;
	rewindCapacity = 900; /* メモリー不足で短くしていたら戻す */
	atomic_store(&audioWatchdog, true);
	atomic_store(&audioWorkerWanted, false);
	atomic_store(&audioDeviceId, 0);
	atomic_store(&audioUsageMedia, false);
	atomic_store(&saveBoostOn, true);
	vkWantPresentWait = false;
	vkWantPresentFence = true;
	presentTimeWanted = false;
	atomic_store(&lcdOverdrive, 0);
	ffAudio = true;
	atomic_store(&ffSoundOn, true);
	avSyncWanted = true;
	audioBursts = 2;
#ifdef __ANDROID__
	audioBackend = 0;
#endif
	audioLearnedBursts = 0;
	audioLearnedFloor = 0;
	atomic_store(&audioStretchEnabled, true);
	atomic_store(&audioPlcEnabled, true);
	atomic_store(&fxAutoLight, true);
	atomic_store(&fxLightLeft, 0);
	audioFloatOut = false;
	audioSpatial = true;
	frameInterp = false;
	threadBoost = true;
	atomic_store(&uclampMin, 512);
	ahbWanted = true;
	int battlechipId = 0;
	int battlechipFlavor = GBA_FLAVOR_BATTLECHIP_GATE;
	for (int i = 0; i < keyCount; ++i) {
		const char* k = cfgKeys[i];
		const char* v = cfgVals[i] ? cfgVals[i] : "";
		if (strncmp(k, "android.", 8) != 0) {
			continue;
		}
		k += 8;
		if (!strcmp(k, "savetype")) {
			userSaveType = atoi(v);
		} else if (!strcmp(k, "hardware")) {
			userHardware = atoi(v);
		} else if (!strcmp(k, "rtcMode")) {
			userRtcMode = atoi(v);
		} else if (!strcmp(k, "rtcOffsetMs")) {
			userRtcOffsetMs = strtoll(v, NULL, 10);
		} else if (!strcmp(k, "runAhead")) {
			runAhead = atoi(v);
			if (runAhead < 0) runAhead = 0;
			if (runAhead > 2) runAhead = 2;
		} else if (!strcmp(k, "minSync")) {
			/* v1.15.1：ミリ秒で受け取る（フレーム数にするのは、出力の周波数が決まったあと） */
			minSyncFrames = atoi(v);
			if (minSyncFrames < 0) minSyncFrames = 0;
			if (minSyncFrames > 250) minSyncFrames = 250;
		} else if (!strcmp(k, "rewind")) {
			rewindEnabled = atoi(v) != 0;
		} else if (!strcmp(k, "lowLatency")) {
			if (atoi(v)) {
				audioSyncFrames = 1200; /* 約 25ms */
				audioPrefillFrames = 800;
			}
		} else if (!strcmp(k, "bigCores")) {
			preferBigCores = atoi(v) != 0;
		} else if (!strcmp(k, "gbPalette")) {
			gbPalette = atoi(v);
		} else if (!strcmp(k, "battlechip")) {
			battlechipId = atoi(v);
		} else if (!strcmp(k, "battlechipFlavor")) {
			battlechipFlavor = atoi(v);
		} else if (!strcmp(k, "link3Rom")) {
			linkRoms[1] = v;
		} else if (!strcmp(k, "link3Save")) {
			linkSaves[1] = v;
		} else if (!strcmp(k, "link4Rom")) {
			linkRoms[2] = v;
		} else if (!strcmp(k, "link4Save")) {
			linkSaves[2] = v;
		} else if (!strcmp(k, "cgbColorize")) {
			cgbColorize = atoi(v);
		} else if (!strcmp(k, "link2Rom")) {
			link2Rom = v;
		} else if (!strcmp(k, "link2Save")) {
			link2Save = v;
		} else if (!strcmp(k, "netMode")) {
			netMode = atoi(v);
		} else if (!strcmp(k, "netTransport")) {
			netTransport = atoi(v);
		} else if (!strcmp(k, "netRoom")) {
			netRoom = (uint32_t) strtoul(v, NULL, 10);
		} else if (!strcmp(k, "netSpeculate")) {
			netSpeculate = atoi(v) != 0;
		} else if (!strcmp(k, "netDscp")) {
			netDscp = atoi(v) != 0;
		} else if (!strcmp(k, "netSmallSndBuf")) {
			netSmallSndBuf = atoi(v) != 0;
		} else if (!strcmp(k, "netIpv6")) {
			netIpv6 = atoi(v) != 0;
		} else if (!strcmp(k, "netMultiSpec")) {
			netMultiSpeculate = atoi(v) != 0;
		} else if (!strcmp(k, "rbMode")) {
			rbMode = atoi(v);
		} else if (!strcmp(k, "rbHost")) {
			rbHostCfg = v;
		} else if (!strcmp(k, "rbPort")) {
			rbPortCfg = atoi(v);
		} else if (!strcmp(k, "rbDelay")) {
			rbDelay = atoi(v);
		} else if (!strcmp(k, "rbMaxRollback")) {
			rbMaxRollback = atoi(v);
		} else if (!strcmp(k, "rbHostMask")) {
			rbMask[0] = (uint16_t) strtoul(v, NULL, 0);
		} else if (!strcmp(k, "rbGuestMask")) {
			rbMask[1] = (uint16_t) strtoul(v, NULL, 0);
		} else if (!strcmp(k, "rbMask3")) {
			rbMask[2] = (uint16_t) strtoul(v, NULL, 0);
		} else if (!strcmp(k, "rbMask4")) {
			rbMask[3] = (uint16_t) strtoul(v, NULL, 0);
		} else if (!strcmp(k, "rbPlayers")) {
			rbPlayers = atoi(v);
		} else if (!strcmp(k, "rbLinkRom")) {
			snprintf(rbLinkRom, sizeof(rbLinkRom), "%s", v);
		} else if (!strcmp(k, "rbSaveStride")) {
			rbSaveStride = atoi(v);
		} else if (!strcmp(k, "rbDelayAuto")) {
			rbDelayAuto = atoi(v) != 0;
		} else if (!strcmp(k, "netHost")) {
			netHost = v;
		} else if (!strcmp(k, "netPort")) {
			netPortCfg = atoi(v);
		} else if (!strcmp(k, "vsyncTimed")) {
			vsyncTimed = atoi(v) != 0;
		} else if (!strcmp(k, "preUseTimestamp")) {
			preUseTimestamp = atoi(v) != 0;
		} else if (!strcmp(k, "hintNoPowerEff")) {
			hintNoPowerEff = atoi(v) != 0;
		} else if (!strcmp(k, "vsyncTimeline")) {
			vsyncTimeline = atoi(v) != 0;
		} else if (!strcmp(k, "vsyncPacing")) {
			vsyncPacing = atoi(v) != 0;
		} else if (!strcmp(k, "ahb")) {
			ahbWanted = atoi(v) != 0;
		} else if (!strcmp(k, "dirtyUpload")) {
			dirtyEnabled = atoi(v) != 0;
		} else if (!strcmp(k, "audioRate")) {
			outRate = atoi(v) >= 8000 && atoi(v) <= 192000 ? atoi(v) : 48000;
		} else if (!strcmp(k, "screenEffect")) {
			atomic_store(&screenEffect, atoi(v)); /* 画面につなぐ前に知っておく（OpenGL で描くか決めるため） */
		} else if (!strcmp(k, "frameInterp")) {
			frameInterp = atoi(v) != 0;
		} else if (!strcmp(k, "audioFloat")) {
			audioFloatOut = atoi(v) != 0;
		} else if (!strcmp(k, "audioSpatial")) {
			audioSpatial = atoi(v) != 0;
		} else if (!strcmp(k, "audioBursts")) {
			audioBursts = atoi(v);
		} else if (!strcmp(k, "audioLearnBursts")) {
			audioLearnedBursts = atoi(v);
		} else if (!strcmp(k, "audioLearnFloorGame")) {
			audioLearnedFloorGame = atoi(v);
		} else if (!strcmp(k, "audioHeavyKeys")) {
			heavyKeysFromString(v);
		} else if (!strcmp(k, "audioExtras")) {
			audioExtrasOn = atoi(v) != 0;
		} else if (!strcmp(k, "audioHeavyLearn")) {
			audioHeavyLearn = atoi(v) != 0;
		} else if (!strcmp(k, "audioCbBursts")) {
			audioCbBursts = atoi(v);
		} else if (!strcmp(k, "audioRaMode")) {
			atomic_store(&audioRaMode, atoi(v) != 0);
		} else if (!strcmp(k, "audioSplitCore")) {
			audioSplitCore = atoi(v) != 0;
		} else if (!strcmp(k, "audioLearnFloor")) {
			audioLearnedFloor = atoi(v);
		} else if (!strcmp(k, "audioBackend")) {
#ifdef __ANDROID__
			audioBackend = atoi(v);
#endif
		} else if (!strcmp(k, "audioStretch")) {
			atomic_store(&audioStretchEnabled, atoi(v) != 0);
		} else if (!strcmp(k, "fxAutoLight")) {
			atomic_store(&fxAutoLight, atoi(v) != 0);
		} else if (!strcmp(k, "audioPlc")) {
			atomic_store(&audioPlcEnabled, atoi(v) != 0);
		} else if (!strcmp(k, "ffAudio")) {
			ffAudio = atoi(v) != 0;
			atomic_store(&ffSoundOn, ffAudio);
		} else if (!strcmp(k, "avSync")) {
			avSyncWanted = atoi(v) != 0;
		} else if (!strcmp(k, "audioBluetooth")) {
			atomic_store(&avBluetooth, atoi(v) != 0);
		} else if (!strcmp(k, "threadBoost")) {
			threadBoost = atoi(v) != 0;
		} else if (!strcmp(k, "uclampMin")) {
			atomic_store(&uclampMin, atoi(v));
		} else if (!strcmp(k, "bootBios")) {
			bootBios = atoi(v) != 0;
		} else if (!strcmp(k, "renderer")) {
			vkWanted = strcmp(v, "gl") != 0; /* 既定は Vulkan（使えなければ自動で OpenGL） */
			scWanted = !strcmp(v, "sc"); /* SurfaceControl で直接出す（使えなければ Vulkan → OpenGL） */
		} else if (!strcmp(k, "slowSound")) {
			atomic_store(&slowSoundOn, atoi(v) != 0);
		} else if (!strcmp(k, "rewindSound")) {
			atomic_store(&rewindSound, atoi(v) != 0);
		} else if (!strcmp(k, "dcCut")) {
			atomic_store(&dcCutOn, atoi(v) != 0);
		} else if (!strcmp(k, "audioStartBoost")) {
			atomic_store(&audioStartBoost, atoi(v) != 0);
		} else if (!strcmp(k, "drcAlways")) {
			atomic_store(&drcAlways, atoi(v) != 0);
		} else if (!strcmp(k, "saveAsync")) {
			atomic_store(&safeSaveAsync, atoi(v) != 0);
			atomic_store(&stateAsync, atoi(v) != 0);
		} else if (!strcmp(k, "audioSameCluster")) {
			audioSameCluster = atoi(v) != 0;
		} else if (!strcmp(k, "exclusiveRetry")) {
			atomic_store(&audioExclusiveRetry, atoi(v) != 0);
		} else if (!strcmp(k, "rbMesh")) {
			atomic_store(&rbMeshWanted, atoi(v) != 0);
		} else if (!strcmp(k, "rbSgbMulti")) {
			atomic_store(&rbSgbMulti, atoi(v) != 0);
		} else if (!strcmp(k, "rbResimSkipDraw")) {
			atomic_store(&rbResimSkipDraw, atoi(v) != 0);
		} else if (!strcmp(k, "rbStallSmooth")) {
			atomic_store(&rbStallSmooth, atoi(v) != 0);
		} else if (!strcmp(k, "volumeRamp")) {
			atomic_store(&volumeRamp, atoi(v) != 0);
		} else if (!strcmp(k, "netQuickAck")) {
			netQuickAckOn = atoi(v) != 0;
		} else if (!strcmp(k, "huc3Beep")) {
			atomic_store(&huc3BeepWanted, atoi(v) != 0);
		} else if (!strcmp(k, "timerSlack")) {
			atomic_store(&timerSlackMin, atoi(v) != 0);
		} else if (!strcmp(k, "audioBackendFallback")) {
			atomic_store(&audioBackendFallback, atoi(v) != 0);
		} else if (!strcmp(k, "audioMlock")) {
			atomic_store(&audioMlockWanted, atoi(v) != 0);
		} else if (!strcmp(k, "hintGpu")) {
			atomic_store(&hintGpuWanted, atoi(v) != 0);
		} else if (!strcmp(k, "fxAutoLightAudio")) {
			atomic_store(&afxFxAutoLight, atoi(v) != 0);
		} else if (!strcmp(k, "badHeaderSkipBios")) {
			atomic_store(&badHeaderSkip, atoi(v) != 0);
		} else if (!strcmp(k, "gfxWarm")) {
			atomic_store(&gfxWarmWanted, atoi(v) != 0);
		} else if (!strcmp(k, "rbTimeSync")) {
			atomic_store(&rbTimeSync, atoi(v) != 0);
		} else if (!strcmp(k, "reopenFade")) {
			atomic_store(&audioReopenFadeWanted, atoi(v) != 0);
		} else if (!strcmp(k, "softLimit")) {
			atomic_store(&afxSoftLimit, atoi(v) != 0);
		} else if (!strcmp(k, "drcOutput")) {
			atomic_store(&drcOutputWanted, atoi(v) != 0);
		} else if (!strcmp(k, "romPrefault")) {
			atomic_store(&romPrefaultWanted, atoi(v) != 0);
		} else if (!strcmp(k, "hintSpike")) {
			atomic_store(&hintSpikeWanted, atoi(v) != 0);
		} else if (!strcmp(k, "audioEarly")) {
			atomic_store(&audioEarlyWanted, atoi(v) != 0);
		} else if (!strcmp(k, "underrunDump")) {
			atomic_store(&udWanted, atoi(v) != 0);
		} else if (!strcmp(k, "reportDir")) {
			snprintf(udDir, sizeof(udDir), "%s", v);
		} else if (!strcmp(k, "interpAutoLight")) {
			atomic_store(&afxAutoLight, atoi(v) != 0);
		} else if (!strcmp(k, "audioShrink")) {
			atomic_store(&audioShrinkWanted, atoi(v) != 0);
		} else if (!strcmp(k, "glBinCache")) {
			atomic_store(&glBinCache, atoi(v) != 0);
		} else if (!strcmp(k, "rewindThread")) {
			atomic_store(&rewindThreaded, atoi(v) != 0);
		} else if (!strcmp(k, "drcClock")) {
			atomic_store(&drcClockWanted, atoi(v) != 0);
		} else if (!strcmp(k, "audioDiag")) {
			atomic_store(&audioDiag, atoi(v) != 0); /* v1.16.11：音の診断ログ（既定オフ） */
		} else if (!strcmp(k, "audioWatchdog")) {
			atomic_store(&audioWatchdog, atoi(v) != 0);
		} else if (!strcmp(k, "audioWorker")) {
			atomic_store(&audioWorkerWanted, atoi(v) != 0);
		} else if (!strcmp(k, "audioDeviceId")) {
			atomic_store(&audioDeviceId, atoi(v));
		} else if (!strcmp(k, "audioUsageMedia")) {
			atomic_store(&audioUsageMedia, atoi(v) != 0);
		} else if (!strcmp(k, "saveBoost")) {
			atomic_store(&saveBoostOn, atoi(v) != 0);
		} else if (!strcmp(k, "netRedundant")) {
			atomic_store(&netRedundant, atoi(v) != 0);
		} else if (!strcmp(k, "damageRegion")) {
			damageWanted = atoi(v) != 0;
		} else if (!strcmp(k, "netDualPath")) {
			atomic_store(&netDualPath, atoi(v) != 0);
		} else if (!strcmp(k, "vkPresentFence")) {
			vkWantPresentFence = atoi(v) != 0;
		} else if (!strcmp(k, "vkCachePath")) {
			snprintf(vkCachePath, sizeof(vkCachePath), "%s", v);
			snprintf(glCacheDir, sizeof(glCacheDir), "%s", v);
			{
				char* slash = strrchr(glCacheDir, '/');
				if (slash) *slash = 0;
				else glCacheDir[0] = 0;
			}
		} else if (!strcmp(k, "vkPresentWait")) {
			vkWantPresentWait = atoi(v) != 0;
		} else if (!strcmp(k, "presentTime")) {
			presentTimeWanted = atoi(v) != 0;
		} else if (!strcmp(k, "preemptive")) {
			atomic_store(&preemptive, atoi(v) != 0);
		} else if (!strcmp(k, "lcdOverdrive")) {
			atomic_store(&lcdOverdrive, atoi(v));
		} else if (!strcmp(k, "keepTaps")) {
			atomic_store(&keepTaps, atoi(v) != 0);
		} else if (!strcmp(k, "vkPresent")) {
			vkPresentPref = atoi(v);
		} else if (!strcmp(k, "safeSave")) {
			safeSaveEnabled = atoi(v) != 0;
		} else if (compat2Parse(k, v) || c3Parse(k, v) || afxParse(k, v) || gbxParse(k, v) || sgbbParse(k, v) || latParse(k, v)) {
			/* カートリッジまわりの互換性 */
		} else if (raParse(k, v)) {
			/* RetroAchievements */
		} else if (!extrasParse(k, v) && !perfParse(k, v)) {
			extraParse(k, v);
		}
	}

	audioEarlyStart(); /* 第29弾：ROM を読み込むあいだに音の出力を開いておく */
	gfxWarmStart();   /* 第29弾：画面（GPU のドライバー）の準備も先に始める */
	struct VFile* rom = NULL;
	if (patchCount > 0) {
		rom = buildPatchedRom(romPath, patches, patchCount);
	} else {
		rom = VFileOpen(romPath, O_RDONLY);
	}
	if (!bootBios) rom = compat2PadRom(rom); /* GBA の ROM の大きさが半端なら埋める（設定） */
	if (!rom) {
		LOGE("ROM を開けません: %s", romPath);
		goto done;
	}
	/* マルチブートで受け取る：ソフトなしで GBA の BIOS から起動する（romPath は BIOS） */
	core = bootBios ? mCoreCreate(mPLATFORM_GBA) : mCoreFindVF(rom);
	if (!core) {
		LOGE("対応していない ROM: %s", romPath);
		rom->close(rom);
		goto done;
	}
	if (!core->init(core)) {
		LOGE("core init failed");
		core = NULL;
		rom->close(rom);
		goto done;
	}
	mCoreInitConfig(core, NULL);
	struct mCoreOptions opts = {
		.useBios = true,
		.skipBios = true,
		/* v1.7.1：ゲームボーイの音は mGBA のままの音量だと大きい音のときに上限を超えて切られ、ブチブチ鳴っていた
		 * （ピカチュウで 50 秒に約 600 回）。少し下げて、切られないようにする */
		.volume = core->platform(core) == mPLATFORM_GB ? 0x98 : 0x100,
		.sampleRate = SAMPLE_RATE,
		.audioBuffers = 0x4000,
	};
	mCoreConfigLoadDefaults(&core->config, &opts);
	mCoreConfigSetDefaultValue(&core->config, "idleOptimization", "detect");
	for (int i = 0; i < keyCount; ++i) {
		if (strncmp(cfgKeys[i], "android.", 8) != 0 && cfgVals[i]) {
			mCoreConfigSetValue(&core->config, cfgKeys[i], cfgVals[i]);
		}
	}
	/* v1.11.12：GBC・GBA の本体で白黒のソフトを遊ぶとき、本物の GBC の起動 ROM と同じ色づけをする。
	 * 起動画面を飛ばすと、mGBA は GBC でも白黒のソフトを白黒の色のまま動かすため「GBC にしても変わらない」状態だった。
	 * ・任天堂のソフト：GBC の起動 ROM に入っている、そのソフト用の色（mGBA の gb.colors = 1 の表）
	 * ・それ以外：GBC の起動 ROM の既定の色（白・黄緑・青・黒、人物は白・桃・赤茶・黒） */
	bool colorized = false;
	if (cgbColorize && core->platform(core) == mPLATFORM_GB && rom) {
		uint8_t hdr[0x50];
		memset(hdr, 0, sizeof(hdr));
		off_t pos = rom->seek(rom, 0, SEEK_CUR);
		bool got = rom->seek(rom, 0x100, SEEK_SET) == 0x100 && rom->read(rom, hdr, sizeof(hdr)) == (ssize_t) sizeof(hdr);
		/* SGB 対応のソフトを本物の SGB で動かすとき（枠を出す設定）は、SGB の色に任せる */
		const char* sgbModelCfg = mCoreConfigGetValue(&core->config, "sgb.model");
		bool sgbRun = hdr[0x46] == 0x03 && hdr[0x4B] == 0x33 && sgbModelCfg && !strncasecmp(sgbModelCfg, "SGB", 3);
		if (got && !(hdr[0x43] & 0x80) && !sgbRun) {
			static const uint32_t cgbDefault[12] = {
				0xFFFFFF, 0x7BFF31, 0x0063C5, 0x000000,
				0xFFFFFF, 0xFF8484, 0x943A3A, 0x000000,
				0xFFFFFF, 0xFF8484, 0x943A3A, 0x000000,
			};
			for (int i = 0; i < 12; ++i) {
				char key[16];
				snprintf(key, sizeof(key), "gb.pal[%d]", i);
				mCoreConfigSetUIntValue(&core->config, key, cgbDefault[i]);
			}
			mCoreConfigSetValue(&core->config, "gb.colors", "1");
			colorized = true;
			atomic_store(&gbxColorized, cgbColorize);
			LOGI("白黒のソフトを GBC の色づけで動かします");
		}
		rom->seek(rom, pos, SEEK_SET);
	}
	if (colorized) {
		/* 上で決めた */
	} else if (gbPalette >= 0) {
		applyGbPalette(gbPalette);
	} else if (core->platform(core) == mPLATFORM_GB) {
		gbxSgbApplyConfig(); /* SGB で遊んだときの色を、GB・GBC でも使う */
	}
	if (!bootBios) romHeaderCheck(rom); /* 第29弾：ヘッダーが壊れた ROM は BIOS の起動画面を飛ばす */
	mCoreLoadForeignConfig(core, &core->config);

	videoBuffer = calloc(MAX_W * MAX_H, sizeof(color_t));
	core->setVideoBuffer(core, videoBuffer, MAX_W);
	core->setAudioBufferSize(core, 0x4000);

	if (bootBios) {
		mCoreConfigSetOverrideIntValue(&core->config, "useBios", 1);
		mCoreConfigSetOverrideIntValue(&core->config, "skipBios", 0);
		mCoreLoadForeignConfig(core, &core->config);
		core->loadBIOS(core, rom, 0); /* ソフトなし：BIOS がケーブルからの受け取りを待つ */
		LOGI("ソフトなしで GBA の BIOS から起動します（マルチブートの受け取り）");
	} else if (!core->loadROM(core, rom)) {
		LOGE("ROM 読み込み失敗: %s", romPath);
		rom->close(rom);
		mCoreConfigDeinit(&core->config);
		core->deinit(core);
		core = NULL;
		goto done;
	}
	if (savePath && savePath[0] && !bootBios) {
		struct VFile* save = saveFileOpen(savePath);
		if (save) {
			core->loadSave(core, save);
		}
	}

	/* 周辺機器 */
	core->setPeripheral(core, mPERIPH_RUMBLE, &rumble);
	core->setPeripheral(core, mPERIPH_ROTATION, &rotation);
	core->setPeripheral(core, mPERIPH_IMAGE_SOURCE, &camSource);
	if (core->platform(core) == mPLATFORM_GBA) {
		core->setPeripheral(core, mPERIPH_GBA_LUMINANCE, &luminance);
		if (battlechipId > 0) {
			GBASIOBattlechipGateCreate(&battlechip);
			battlechip.chipId = (uint16_t) battlechipId;
			battlechip.flavor = battlechipFlavor;
			core->setPeripheral(core, mPERIPH_GBA_BATTLECHIP_GATE, &battlechip);
			battlechipAttached = true;
		}
	}

	core->reset(core);
	applyUserOverrides();
	gbxComboStart(); /* GBC の起動時のボタンで色を選ぶ */
	if (rtcAlign) compat2AlignRtc();
	extraApplyOverrides();
	applyRtc();
	c3AfterLoad();
	audioSetup();
	audioWorkerStart(); /* 設定：音の加工を別のスレッドで */
	CORE_VIDEO_SIZE(core, &vidW, &vidH);
	{
		char title[17] = { 0 };
		coreGetTitle(core, title);
		LOGI("起動: %s（%s）", title, core->platform(core) == mPLATFORM_GBA ? "GBA" : "GB/GBC");
	}

	if (netMode >= 0) {
		rewindEnabled = false;
		runAhead = 0;
		netStart(netMode, netHost, netPortCfg);
	} else if (rbMode >= 0) {
		/* ロールバック通信：巻き戻し・ランアヘッドは使えない（2 台の計算がずれるため） */
		rewindEnabled = false;
		runAhead = 0;
		rbStart(rbMode, rbHostCfg, rbPortCfg);
	} else if (link2Rom && link2Rom[0]) {
		/* 通信ケーブル：巻き戻し・ランアヘッドは使えない（相手とずれるため） */
		rewindEnabled = false;
		runAhead = 0;
		linkRoms[0] = link2Rom;
		linkSaves[0] = link2Save;
		int extraPlayers = 1;
		if (linkRoms[1] && linkRoms[1][0]) {
			extraPlayers = 2;
			if (linkRoms[2] && linkRoms[2][0]) {
				extraPlayers = 3;
			}
		}
		if (!linkStart(linkRoms, linkSaves, extraPlayers)) {
			LOGE("通信ケーブルでつなげませんでした");
		}
	}
	if (!linkActive && !netActive) {
		extraAfterLoad(romPath, patches, patchCount);
		sgbbStart(romPath, patches, patchCount);
		extrasAfterLoad();
		if (!rbActive) latchAttach(); /* ボタンをフレームの途中で差し替えると相手とずれる */
	}
	if (rewindEnabled) {
		/* mGBA は前の状態との差分だけを覚える。第28弾：差分を作るのは別のスレッドで（エミュレーションのスレッドを軽くして音を途切れにくく） */
		mCoreRewindContextInit(&rewindCtx, (size_t) REWIND_CAPACITY, atomic_load(&rewindThreaded));
		rewindInited = true;
		rewindEntries = 0;
	}
	autoSkip = 0;
	autoSkipHold = 0;
	framesSinceClear = 0;
	raStart(); /* RetroAchievements：ログインして、このゲームの実績を読み込む（通信はアプリが行う） */

	ringClear();
	audioEarlyFinish(); /* 第29弾：先に開いていれば待つだけ */
	romPrefaultStart(); /* 第29弾：ROM を先にメモリーへ */
	atomic_store(&paused, true);
	atomic_store(&running, true);
	if (pthread_create(&emuThread, NULL, emuMain, NULL) == 0) {
		threadStarted = true;
		ok = true;
	} else {
		atomic_store(&running, false);
	}

done:
	if (!ok) audioEarlyAbort(); /* 読み込めなかった：先に開いた音を閉じる */
	gfxWarmJoin();
	free(romPath);
	free(savePath);
	freeStringArray(patches, patchCount);
	freeStringArray(cfgKeys, keyAlloc);
	freeStringArray(cfgVals, valCount);
	return ok;
}

JNIEXPORT void JNICALL JNI_FN(unloadGame)(JNIEnv* env, jclass clazz) {
	(void) env;
	(void) clazz;
	unloadCore();
	safeSaveFlush(); /* 別のスレッドで書いているセーブ・ステートを書き終える */
	bcStop();
	tfStop(); /* ターボファイルの中身を書いてから切る */
	gpStop(); /* ソウルドールの中身を書く */
	bgbStop(); /* BGB の通信を切る（エミュレーションのスレッドが止まってから） */
}

JNIEXPORT void JNICALL JNI_FN(setPaused)(JNIEnv* env, jclass clazz, jboolean p) {
	(void) env;
	(void) clazz;
	pthread_mutex_lock(&stateLock);
	bool wasPaused = atomic_exchange(&paused, p ? true : false);
	if (!p) {
		ringClear();
		if (wasPaused) hintSpike("mgba-resume"); /* 第29弾：再開の直後に CPU を上げてもらう */
	}
	pthread_cond_broadcast(&stateCond);
	pthread_mutex_unlock(&stateLock);
	audioUpdateRunning();
	if (p) safeSaveFlush(); /* 止めるときは、別のスレッドで書いているセーブが書き終わるまで待つ（ほかのアプリへ移る前に確定させる） */
}

/* 第28弾：フルチェンジャー（ズックズックヒーローズ）：コズミックキャラクターの番号（1〜70）の光を送る */
JNIEXPORT void JNICALL JNI_FN(fullChangerSend)(JNIEnv* env, jclass clazz, jint id) {
	(void) env;
	(void) clazz;
	if (id < 1 || id > 0x46) return;
	pthread_mutex_lock(&coreLock);
	fcStart = 0;
	atomic_store(&fcPending, id);
	pthread_mutex_unlock(&coreLock);
}

/* 第28弾：マルチプラストオンシステムのプラスターを変える（16 ビットの番号） */
JNIEXPORT void JNICALL JNI_FN(setMposId)(JNIEnv* env, jclass clazz, jint id) {
	(void) env;
	(void) clazz;
#ifndef MGBA_DEV
	mposId = (uint16_t) id;
#else
	(void) id;
#endif
}

/* 第28弾：見えないところで ROM を数秒動かして、止まらないか確かめる（結果の番号は boottest.c） */
JNIEXPORT jint JNICALL JNI_FN(bootTest)(JNIEnv* env, jclass clazz, jstring jpath, jint frames) {
	(void) clazz;
	const char* path = (*env)->GetStringUTFChars(env, jpath, NULL);
	int r = bootTestRun(path, frames);
	(*env)->ReleaseStringUTFChars(env, jpath, path);
	return r;
}

/* 第28弾：VBA-M のステート（.sgm）を取り込む */
JNIEXPORT jboolean JNICALL JNI_FN(importVbaState)(JNIEnv* env, jclass clazz, jstring jpath) {
	(void) clazz;
	const char* path = (*env)->GetStringUTFChars(env, jpath, NULL);
	pthread_mutex_lock(&coreLock);
	bool ok = vbaImportFile(path);
	pthread_mutex_unlock(&coreLock);
	(*env)->ReleaseStringUTFChars(env, jpath, path);
	return ok ? JNI_TRUE : JNI_FALSE;
}

/* 第28弾：ソウルドールのファイルを読み直す・今の中身をファイルに書く */
JNIEXPORT void JNICALL JNI_FN(soulDollReload)(JNIEnv* env, jclass clazz) {
	(void) env;
	(void) clazz;
#ifndef MGBA_DEV
	pthread_mutex_lock(&coreLock);
	if (gpDevice == GP_SOUL_DOLL) { sdaReset(); sdaLoad(); }
	pthread_mutex_unlock(&coreLock);
#endif
}

JNIEXPORT void JNICALL JNI_FN(soulDollFlush)(JNIEnv* env, jclass clazz) {
	(void) env;
	(void) clazz;
#ifndef MGBA_DEV
	pthread_mutex_lock(&coreLock);
	if (gpDevice == GP_SOUL_DOLL) sdaSave();
	pthread_mutex_unlock(&coreLock);
#endif
}

/* 第28弾：AGB-006 でゾイドが受け取った動き（-1 = まだ。0 合わせる・1 撃つ・2 跳ぶ・3 前・6 後ろ。0x100 = ID2） */
JNIEXPORT jint JNICALL JNI_FN(getZoidAction)(JNIEnv* env, jclass clazz) {
	(void) env;
	(void) clazz;
#ifndef MGBA_DEV
	return atomic_exchange(&irgLastAction, -1);
#else
	return -1;
#endif
}

/* 入力が起きた時刻（SystemClock.uptimeMillis = CLOCK_MONOTONIC のミリ秒） */
JNIEXPORT void JNICALL JNI_FN(noteInputTime)(JNIEnv* env, jclass clazz, jlong uptimeMs) {
	(void) env;
	(void) clazz;
	atomic_store(&inputEventNs, (long long) uptimeMs * 1000000LL);
}

/* Android のバッテリーセーバー中か（音の余裕を増やす） */
static atomic_bool powerSaveOn = false;
JNIEXPORT void JNICALL JNI_FN(setOsPowerSave)(JNIEnv* env, jclass clazz, jboolean on) {
	(void) env;
	(void) clazz;
	atomic_store(&powerSaveOn, on ? true : false);
}

JNIEXPORT void JNICALL JNI_FN(setKeys)(JNIEnv* env, jclass clazz, jint k) {
	(void) env;
	(void) clazz;
	unsigned old = atomic_exchange(&keys, (unsigned) k);
	if (atomic_load(&keepTaps)) {
		atomic_fetch_or(&keysTapped, (unsigned) k & ~old); /* 押した瞬間を覚える（次のフレームまでに離しても、1 フレームは押したことにする） */
	}
	if (old != (unsigned) k && k != 0) {
		atomic_store(&inputChangedAt, nowNs());
		atomic_store(&inputPending, true);
	}
}

/* v1.14.3：直前 10 秒の出した音を WAV に書く */
JNIEXPORT jboolean JNICALL JNI_FN(dumpSound)(JNIEnv* env, jclass clazz, jstring jpath) {
	(void) clazz;
	char* path = dupString(env, jpath);
	if (!path) return JNI_FALSE;
	bool ok = udDumpNow(path);
	free(path);
	return ok ? JNI_TRUE : JNI_FALSE;
}

/* v1.11.12：遊んでいる途中で変えた設定のうち、その場で変えても大丈夫なもの（色の式・色の仕上げ・音の加工）を反映する */
JNIEXPORT void JNICALL JNI_FN(applyLive)(JNIEnv* env, jclass clazz, jobjectArray keys, jobjectArray values) {
	(void) clazz;
	int kc = 0, vc = 0;
	char** k = stringArray(env, keys, &kc);
	char** v = stringArray(env, values, &vc);
	for (int i = 0; i < kc && i < vc; ++i) {
		if (!k[i] || !v[i] || strncmp(k[i], "android.", 8) != 0) continue;
		const char* name = k[i] + 8;
		if (!strcmp(name, "colorTarget") || !strcmp(name, "colorFormula") || !strcmp(name, "colorTone")) gbxParse(name, v[i]);
		else afxParse(name, v[i]);
	}
	for (int i = 0; i < kc; ++i) free(k[i]);
	for (int i = 0; i < vc; ++i) free(v[i]);
	free(k);
	free(v);
}

JNIEXPORT void JNICALL JNI_FN(setGhosting)(JNIEnv* env, jclass clazz, jint level) {
	(void) env;
	(void) clazz;
	atomic_store(&ghostLevel, level);
}

JNIEXPORT void JNICALL JNI_FN(setScreenEffect)(JNIEnv* env, jclass clazz, jint fx) {
	(void) env;
	(void) clazz;
	atomic_store(&screenEffect, fx);
}

JNIEXPORT void JNICALL JNI_FN(setFastForward)(JNIEnv* env, jclass clazz, jint speed) {
	(void) env;
	(void) clazz;
	if (speed < 2) {
		speed = 0;
	}
	if (speed > 8 && speed != FF_MAX) {
		speed = 8;
	}
	if (rbActive) {
		speed = 0; /* ロールバック通信中は早送りしない（相手とずれるため） */
	}
	if (atomic_exchange(&fastForward, speed) != speed) hintSpike("mgba-fastforward"); /* 第29弾 */
	if (!speed) {
		ringClear();
	}
}

/* スローモーション（percent：100 = 通常、50 = 半分、25 = 4 分の 1） */
JNIEXPORT void JNICALL JNI_FN(setSlowMotion)(JNIEnv* env, jclass clazz, jint percent) {
	(void) env;
	(void) clazz;
	if (percent <= 0 || percent > 100 || rbActive || netActive || linkActive || raHardcoreBlocks()) {
		percent = 100; /* 通信中はスローにしない（相手とずれるため） */
	}
	atomic_store(&slowPercent, percent);
	ringClear();
}

JNIEXPORT void JNICALL JNI_FN(setRewinding)(JNIEnv* env, jclass clazz, jboolean on) {
	(void) env;
	(void) clazz;
	bool was = atomic_exchange(&rewinding, on && !rbActive && !raHardcoreBlocks() ? true : false);
	if (on && !was) hintSpike("mgba-rewind"); /* 第29弾：巻き戻しは重いので、先に CPU を上げてもらう */
	if (!on || (!was && atomic_load(&rewindSound))) {
		ringClear(); /* 逆再生の音に切り替える・戻すときは、なめらかに入れ替える */
	}
}

JNIEXPORT jboolean JNICALL JNI_FN(isRewindEnabled)(JNIEnv* env, jclass clazz) {
	(void) env;
	(void) clazz;
	return rewindInited;
}

JNIEXPORT void JNICALL JNI_FN(setAudioEnabled)(JNIEnv* env, jclass clazz, jboolean on) {
	(void) env;
	(void) clazz;
	atomic_store(&audioOn, on ? true : false);
	ringClear();
	audioUpdateRunning();
}

/* 共通設定「音の診断を記録する」の即時反映（設定画面から戻ったとき。読み込み時の android.audioDiag と同じ印） */
JNIEXPORT void JNICALL JNI_FN(setAudioDiag)(JNIEnv* env, jclass clazz, jboolean on) {
	(void) env;
	(void) clazz;
	atomic_store(&audioDiag, on ? true : false);
}

JNIEXPORT void JNICALL JNI_FN(setFilterMode)(JNIEnv* env, jclass clazz, jint mode) {
	(void) env;
	(void) clazz;
	atomic_store(&filterMode, mode < 0 || mode > 2 ? 1 : mode);
}

JNIEXPORT void JNICALL JNI_FN(setColorCorrection)(JNIEnv* env, jclass clazz, jboolean on) {
	(void) env;
	(void) clazz;
	atomic_store(&colorMode, on ? 1 : 0);
}

JNIEXPORT void JNICALL JNI_FN(setFrameBlend)(JNIEnv* env, jclass clazz, jboolean on) {
	(void) env;
	(void) clazz;
	atomic_store(&frameBlend, on ? true : false);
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
		applyUserOverrides();
		gbxComboStart();
		extraApplyOverrides();
		applyRtc();
		c3AfterReset();
		aheadValid = false;
		scriptReset();
		raAfterReset();
	}
	pthread_mutex_unlock(&coreLock);
}

JNIEXPORT jboolean JNICALL JNI_FN(saveState)(JNIEnv* env, jclass clazz, jstring jPath) {
	(void) clazz;
	char* path = dupString(env, jPath);
	bool ok = false;
	/* 重い仕事の前に、音を少し多めにためてもらう（最大 100ms 待つ。止まっているときは待たない） */
	if (atomic_load(&saveBoostOn) && core && !atomic_load(&paused) && atomic_load(&audioOn) && !atomic_load(&fastForward)) {
		unsigned want = (unsigned) audioSyncFrames + 1200;
		audioTempBoost(2400, 120);
		int64_t until = nowNs() + 100000000LL;
		while (ringAvail() < want && nowNs() < until) usleep(2000);
	}
	/* メモリーに書いてからファイルへ（ファイルに書くあいだはゲームを止めない） */
	struct VFile* mem = VFileMemChunk(NULL, 0);
	pthread_mutex_lock(&coreLock);
	if (core && path && mem) {
		ok = mCoreSaveStateNamed(core, mem, SAVESTATE_RTC | SAVESTATE_METADATA);
	}
	pthread_mutex_unlock(&coreLock);
	if (ok && atomic_load(&stateAsync)) {
		/* 第28弾：ファイルへの書き込みは書き込み係（別のスレッド）に任せる。一時ファイル → 入れ替えで、途中で落ちても壊れない */
		ssize_t size = mem->size(mem);
		void* data = size > 0 ? mem->map(mem, (size_t) size, MAP_READ) : NULL;
		ok = data && safeSaveQueue(path, data, (size_t) size);
		if (data) mem->unmap(mem, data, (size_t) size);
		if (ok) goto stateQueued;
		ok = true; /* 渡せなかった：ここで書く */
	}
	if (ok) {
		ok = false;
		struct VFile* vf = VFileOpen(path, O_CREAT | O_TRUNC | O_RDWR);
		if (vf) {
			ssize_t size = mem->size(mem);
			void* data = mem->map(mem, (size_t) size, MAP_READ);
			ok = data && vf->write(vf, data, (size_t) size) == size;
			if (data) mem->unmap(mem, data, (size_t) size);
			vf->close(vf);
		}
	}
stateQueued:
	if (mem) mem->close(mem);
	free(path);
	return ok;
}

/* 第28弾：Android からメモリーが足りないと言われたとき（onTrimMemory）。
 *   アプリを止められたり、ほかのアプリのせいで端末全体が重くなって音が途切れたりしないよう、
 *   すぐに作り直せるもの（先読みの状態・記録用の音）を捨て、ひどいときは巻き戻しの長さを 1/4 にする。
 *   level：10 = 少ない、15 = とても少ない、80 = 裏にいて真っ先に止められる */
/* 第31弾：連射のボタンと速さ（rate フレームで 1 往復） */
JNIEXPORT void JNICALL JNI_FN(setTurbo)(JNIEnv* env, jclass clazz, jint mask, jint rate) {
	(void) env;
	(void) clazz;
	atomic_store(&turboRateFrames, rate);
	atomic_store(&turboHeld, (unsigned) mask);
}

/* 第29弾：端末が熱い（Kotlin が熱の余裕を見て知らせる）。高画質の拡大・音の補間・重い音の効果を軽くする */
JNIEXPORT void JNICALL JNI_FN(setThermalLight)(JNIEnv* env, jclass clazz, jboolean on) {
	(void) env;
	(void) clazz;
	atomic_store(&thermalLight, on ? true : false);
}

static atomic_int trimCount = 0;
JNIEXPORT void JNICALL JNI_FN(trimMemory)(JNIEnv* env, jclass clazz, jint level) {
	(void) env;
	(void) clazz;
	if (level < 10) return;
	pthread_mutex_lock(&coreLock);
	preemptiveReset(); /* 次のフレームで作り直す */
	free(runAheadState);
	runAheadState = NULL;
	runAheadSize = 0;
	/* v1.14.3：音の記録（10 秒・約 2MB）はいつも使うので残す */
	if ((level >= 15) && core && rewindInited && rewindCapacity > 225) {
		mCoreRewindContextDeinit(&rewindCtx);
		rewindCapacity = 225; /* 30 秒 → 7.5 秒 */
		mCoreRewindContextInit(&rewindCtx, (size_t) REWIND_CAPACITY, atomic_load(&rewindThreaded));
		rewindEntries = 0;
		LOGI("メモリーが足りないので、巻き戻せる長さを短くしました");
	}
	pthread_mutex_unlock(&coreLock);
	atomic_fetch_add(&trimCount, 1);
	LOGI("メモリーが足りない（%d）：作り直せるものを捨てました", level);
}

/* 第28弾：別のスレッドで書いているセーブ・ステートが書き終わるまで待つ（すぐにファイルを読むとき） */
JNIEXPORT void JNICALL JNI_FN(flushWrites)(JNIEnv* env, jclass clazz) {
	(void) env;
	(void) clazz;
	safeSaveFlush();
}

JNIEXPORT jboolean JNICALL JNI_FN(loadState)(JNIEnv* env, jclass clazz, jstring jPath) {
	(void) clazz;
	char* path = dupString(env, jPath);
	bool ok = false;
	safeSaveFlush(); /* 書きかけのステートを読まないように */
	hintSpike("mgba-loadstate"); /* 第29弾：読み込んだ直後は重いので、先に CPU を上げてもらう */
	pthread_mutex_lock(&coreLock);
	if (core && path && !(rbActive && rbSynced) && !raHardcoreBlocks()) { /* ロールバック通信中・実績のハードコアでは読み込まない */
		struct VFile* vf = VFileOpen(path, O_RDONLY);
		if (vf) {
			undoRemember(); /* 読み込む前の状態を覚えておく（取り消し用） */
			ok = mCoreLoadStateNamed(core, vf, SAVESTATE_RTC);
			vf->close(vf);
			rewindEntries = 0; /* ロード前の時点には巻き戻さない */
			aheadValid = false;
			if (ok) raAfterLoadState();
		}
	}
	pthread_mutex_unlock(&coreLock);
	ringClear();
	free(path);
	return ok;
}

/* 電池セーブを今すぐ書き出したファイルとして別の場所にコピーできるよう、中身を返す */
JNIEXPORT jbyteArray JNICALL JNI_FN(getSaveData)(JNIEnv* env, jclass clazz) {
	(void) clazz;
	jbyteArray arr = NULL;
	pthread_mutex_lock(&coreLock);
	if (core) {
		void* sram = NULL;
		size_t size = core->savedataClone(core, &sram);
		if (sram && size) {
			arr = (*env)->NewByteArray(env, (jsize) size);
			(*env)->SetByteArrayRegion(env, arr, 0, (jsize) size, sram);
		}
		free(sram);
	}
	pthread_mutex_unlock(&coreLock);
	return arr;
}

/* 電池セーブを差し替える（読み込んだ .sav などを反映） */
JNIEXPORT jboolean JNICALL JNI_FN(restoreSaveData)(JNIEnv* env, jclass clazz, jbyteArray data) {
	(void) clazz;
	bool ok = false;
	jsize len = (*env)->GetArrayLength(env, data);
	jbyte* bytes = (*env)->GetByteArrayElements(env, data, NULL);
	pthread_mutex_lock(&coreLock);
	if (core) {
		ok = core->savedataRestore(core, bytes, (size_t) len, true);
		if (ok) {
			core->reset(core);
			applyUserOverrides();
			applyRtc();
		}
	}
	pthread_mutex_unlock(&coreLock);
	(*env)->ReleaseByteArrayElements(env, data, bytes, JNI_ABORT);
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
		coreGetTitle(core, title);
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

JNIEXPORT jstring JNICALL JNI_FN(getGameCode)(JNIEnv* env, jclass clazz) {
	(void) clazz;
	char code[16] = { 0 };
	pthread_mutex_lock(&coreLock);
	if (core) {
		coreGetCode(core, code);
	}
	pthread_mutex_unlock(&coreLock);
	code[sizeof(code) - 1] = 0;
	for (char* c = code; *c; ++c) {
		if ((unsigned char) *c < 0x20 || (unsigned char) *c > 0x7E) {
			*c = ' ';
		}
	}
	return (*env)->NewStringUTF(env, code);
}

/* 今の画面を ARGB 配列で返す（ステートセーブ・一覧のサムネイル用） */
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

/* ---------- チート ---------- */
/* mGBA 形式（.cheats）か libretro 形式（.cht）のファイルを読み込む。空のパスなら全部外す */
JNIEXPORT jboolean JNICALL JNI_FN(loadCheats)(JNIEnv* env, jclass clazz, jstring jPath) {
	(void) clazz;
	char* path = dupString(env, jPath);
	bool ok = false;
	pthread_mutex_lock(&coreLock);
	if (core) {
		struct mCheatDevice* device = core->cheatDevice(core);
		if (device) {
			mCheatDeviceClear(device);
			ok = true;
			if (path && path[0] && !raHardcoreBlocks()) { /* 実績のハードコアではチートを使わない */
				struct VFile* vf = VFileOpen(path, O_RDONLY);
				if (vf) {
					size_t len = strlen(path);
					if (len > 4 && !strcasecmp(path + len - 4, ".cht")) {
						ok = mCheatParseLibretroFile(device, vf);
					} else {
						ok = mCheatParseFile(device, vf);
					}
					vf->close(vf);
				} else {
					ok = false;
				}
			}
			LOGI("チート: %zu 組", mCheatSetsSize(&device->cheats));
		}
	}
	pthread_mutex_unlock(&coreLock);
	free(path);
	return ok;
}

/* コードの形式を見分ける（第26弾）
 *   戻り値：下位 8 ビット = 使える形式（0 = 自動で読める、2 = GameShark、3 = Action Replay など。-1 = だめ）、
 *          0x100 = 1 行目（マスターコード）を外すと読める */
static bool cheatTry(struct mCheatDevice* device, const char* code, int type, bool skipFirst) {
	struct mCheatSet* set = device->createSet(device, "check");
	char* copy = strdup(code);
	bool ok = true, any = false, first = true;
	char* save = NULL;
	for (char* line = strtok_r(copy, "\n", &save); line; line = strtok_r(NULL, "\n", &save)) {
		while (*line == ' ' || *line == '\t' || *line == '\r') ++line;
		if (!*line) continue;
		char* end = line + strlen(line) - 1;
		while (end > line && (*end == ' ' || *end == '\r')) *end-- = 0;
		if (first && skipFirst) {
			first = false;
			continue;
		}
		first = false;
		any = true;
		if (!mCheatAddLine(set, line, type)) {
			ok = false;
			break;
		}
	}
	set->deinit(set);
	free(set);
	free(copy);
	return ok && any;
}

JNIEXPORT jint JNICALL JNI_FN(detectCheatType)(JNIEnv* env, jclass clazz, jstring jCode) {
	(void) clazz;
	char* code = dupString(env, jCode);
	int result = 0; /* ゲームを動かしていない（別のプロセスの開発版で動かしている）ときは確かめられないので、そのまま受け付ける */
	pthread_mutex_lock(&coreLock);
	if (core && code) {
		struct mCheatDevice* device = core->cheatDevice(core);
		if (device) {
			result = -1;
			/* GBA：1 = CodeBreaker、2 = GameShark、3 = Action Replay、4 = VBA ／ GB：1 = GameShark、2 = Game Genie、3 = VBA */
			int types = core->platform(core) == mPLATFORM_GBA ? 4 : 3;
			for (int skip = 0; skip <= 1 && result < 0; ++skip) {
				for (int t = 0; t <= types && result < 0; ++t) {
					if (cheatTry(device, code, t, skip != 0)) {
						result = t | (skip ? 0x100 : 0);
					}
				}
			}
		}
	}
	pthread_mutex_unlock(&coreLock);
	free(code);
	return result;
}

/* ---------- センサー ---------- */
JNIEXPORT void JNICALL JNI_FN(setTilt)(JNIEnv* env, jclass clazz, jint x, jint y) {
	(void) env;
	(void) clazz;
	atomic_store(&sensorTiltX, x);
	atomic_store(&sensorTiltY, y);
}

JNIEXPORT void JNICALL JNI_FN(setGyro)(JNIEnv* env, jclass clazz, jint z) {
	(void) env;
	(void) clazz;
	atomic_store(&sensorGyroZ, z);
}

/* level: 0（真っ暗）〜 255（直射日光）。mGBA 側の値は逆向きなので変換する */
JNIEXPORT void JNICALL JNI_FN(setLight)(JNIEnv* env, jclass clazz, jint level) {
	(void) env;
	(void) clazz;
	if (level < 0) level = 0;
	if (level > 255) level = 255;
	atomic_store(&sensorLight, 0xFF - level);
}

/* 振動：今振動しているか（1 / 0）と、これまでに振動を始めた回数 */
JNIEXPORT jint JNICALL JNI_FN(getRumble)(JNIEnv* env, jclass clazz) {
	(void) env;
	(void) clazz;
	return atomic_load(&rumbleOn) | (jint) (atomic_load(&rumbleCount) << 1);
}

/* 振動：前に読んだときから今までの、振動していた割合（0〜255）。開発版 #3232 の平均の振動 */
JNIEXPORT jint JNICALL JNI_FN(getRumbleDuty)(JNIEnv* env, jclass clazz) {
	(void) env;
	(void) clazz;
	return rumbleDutyRead();
}

/* 周辺機器の有無（HW_* の組み合わせ。GB は振動カートリッジのとき HW_RUMBLE） */
JNIEXPORT jint JNICALL JNI_FN(getHardware)(JNIEnv* env, jclass clazz) {
	(void) env;
	(void) clazz;
	int hw = 0;
	pthread_mutex_lock(&coreLock);
	if (core && core->platform(core) == mPLATFORM_GBA) {
		struct GBA* gba = core->board;
		hw = gba->memory.hw.devices;
		if (gba->memory.ereader.p) {
			hw |= HW_EREADER;
		}
	} else if (core) {
		struct GB* gb = core->board;
		if (gb->memory.mbcType == GB_MBC5_RUMBLE) {
			hw |= HW_RUMBLE;
		}
		if (gb->memory.mbcType == GB_POCKETCAM) {
			hw |= 0x10000; /* ポケットカメラ */
		}
	}
	pthread_mutex_unlock(&coreLock);
	return hw;
}

/* カードeリーダー：カードのデータ（.raw / .bin）を読み取らせる */
JNIEXPORT jboolean JNICALL JNI_FN(scanEReaderCard)(JNIEnv* env, jclass clazz, jbyteArray data) {
	(void) clazz;
	bool ok = false;
	jsize len = (*env)->GetArrayLength(env, data);
	jbyte* bytes = (*env)->GetByteArrayElements(env, data, NULL);
	pthread_mutex_lock(&coreLock);
	if (core && core->platform(core) == mPLATFORM_GBA) {
		GBACartEReaderQueueCard(core->board, bytes, (size_t) len);
		ok = true;
	}
	pthread_mutex_unlock(&coreLock);
	(*env)->ReleaseByteArrayElements(env, data, bytes, JNI_ABORT);
	return ok;
}

/* バトルチップゲート：差し込むチップの番号 */
JNIEXPORT void JNICALL JNI_FN(setBattlechip)(JNIEnv* env, jclass clazz, jint chip) {
	(void) env;
	(void) clazz;
	pthread_mutex_lock(&coreLock);
	if (battlechipAttached) {
		battlechip.chipId = (uint16_t) chip;
	}
	pthread_mutex_unlock(&coreLock);
}

/* ---------- Wi-Fi の通信ケーブル ---------- */
/* 下位 16 ビット：0 = 使っていない、1 = 相手を待っている、2 = つながっている。
 * ビット 8〜11：つながっている人数。上位 16 ビット：やりとりの回数 */
JNIEXPORT jint JNICALL JNI_FN(getNetStatus)(JNIEnv* env, jclass clazz) {
	(void) env;
	(void) clazz;
	if (!netActive) {
		return 0;
	}
	int peers = netConnectedCount();
	return (peers > 0 ? 2 : 1) | (peers << 8) | (jint) ((atomic_load(&netExchanges) & 0x7FFF) << 16);
}

/* 通信の詳しい様子：[往復の時間（マイクロ秒、いちばん遅い相手）, 今のつなぎ方, 選んだつなぎ方,
 *   GBA マルチの先回り：待たずに済んだ回数, 待った回数, 食い違い] */
JNIEXPORT jintArray JNICALL JNI_FN(getNetDetail)(JNIEnv* env, jclass clazz) {
	(void) clazz;
	jint v[6] = { 0 };
	if (netActive) {
		for (int i = 0; i < NET_MAX_PEERS; ++i) {
			int p = atomic_load(&netPingUs[i]);
			if (p > v[0]) v[0] = p;
		}
		v[1] = netPunch ? NET_T_PUNCH : netTransport;
		v[2] = netAskedTransport;
		v[3] = (jint) atomic_load(&netSpecHits);
		v[4] = (jint) atomic_load(&netSpecWaits);
		v[5] = (jint) atomic_load(&netSpecMiss);
	}
	jintArray arr = (*env)->NewIntArray(env, 6);
	if (arr) (*env)->SetIntArrayRegion(env, arr, 0, 6, v);
	return arr;
}

/* [状態（0 = 使っていない、1 = 相手を待っている、2 = 一緒に遊んでいる）, フレーム, 往復（マイクロ秒）,
 *  巻き戻した回数, やり直したフレームの合計, いちばん長い巻き戻し, 待った回数, ずれた回数, 入力の遅れ] */
JNIEXPORT jintArray JNICALL JNI_FN(getRollbackStats)(JNIEnv* env, jclass clazz) {
	(void) clazz;
	jint v[15] = { 0 };
	if (rbActive) {
		v[0] = rbSynced ? 2 : 1;
		v[1] = (jint) rbFrame;
		v[2] = atomic_load(&rbPingUs);
		v[3] = (jint) atomic_load(&rbRollbacks);
		v[4] = (jint) atomic_load(&rbRolledFrames);
		v[5] = (jint) atomic_load(&rbMaxRolled);
		v[6] = (jint) atomic_load(&rbStalls);
		v[7] = (jint) atomic_load(&rbDesyncs);
		v[8] = rbDelay;
		v[9] = rbMe + 1;      /* 自分は何人目か（0 = 観戦） */
		v[10] = rbNumP;       /* 何人で遊んでいるか */
		v[11] = rbRole == 0 ? atomic_load(&rbConnected) : 0; /* 1P：つながっている人（観戦を含む） */
		v[12] = rbLink ? 1 : 0;                       /* 通信ケーブル */
		v[13] = atomic_load(&rbJitterUs);             /* 往復時間の揺れ（µs） */
		v[14] = atomic_load(&rbJoinRefused) ? 1 : 0;  /* 観戦：空いている席がなかった */
	}
	jintArray arr = (*env)->NewIntArray(env, 15);
	if (arr) (*env)->SetIntArrayRegion(env, arr, 0, 15, v);
	return arr;
}

/* 観戦：空いた席に入りたいと頼む */
JNIEXPORT void JNICALL JNI_FN(rbRequestJoin)(JNIEnv* env, jclass clazz) {
	(void) env;
	(void) clazz;
	rbRequestJoin();
}

/* ---------- RetroAchievements ---------- */
/* アプリが送る通信を 1 つ取り出す：[番号, URL, POST の中身（なければ ""）, Content-Type]。なければ null */
JNIEXPORT jobjectArray JNICALL JNI_FN(raPollRequest)(JNIEnv* env, jclass clazz) {
	(void) clazz;
#ifdef APP_CHEEVOS
	char id[16];
	char *url = NULL, *post = NULL, *type = NULL;
	pthread_mutex_lock(&raLock);
	for (int i = 0; i < RA_REQ_MAX; ++i) {
		if (raReqs[i].used && !raReqs[i].sent) {
			raReqs[i].sent = true;
			snprintf(id, sizeof(id), "%d", raReqs[i].id);
			url = raDup(raReqs[i].url);
			post = raDup(raReqs[i].post ? raReqs[i].post : "");
			type = raDup(raReqs[i].type ? raReqs[i].type : "");
			break;
		}
	}
	pthread_mutex_unlock(&raLock);
	if (!url) return NULL;
	jclass str = (*env)->FindClass(env, "java/lang/String");
	jobjectArray arr = (*env)->NewObjectArray(env, 4, str, NULL);
	const char* parts[4] = { id, url, post, type };
	for (int i = 0; i < 4; ++i) {
		jstring js = (*env)->NewStringUTF(env, parts[i] ? parts[i] : "");
		(*env)->SetObjectArrayElement(env, arr, i, js);
		(*env)->DeleteLocalRef(env, js);
	}
	free(url);
	free(post);
	free(type);
	return arr;
#else
	(void) env;
	return NULL;
#endif
}

/* 通信の返事（status：HTTP の番号。つながらなかったら負の数） */
JNIEXPORT void JNICALL JNI_FN(raResponse)(JNIEnv* env, jclass clazz, jint id, jint status, jbyteArray body) {
	(void) clazz;
#ifdef APP_CHEEVOS
	struct RaResponse r = { .id = id, .status = status, .body = NULL, .len = 0 };
	if (body) {
		jsize n = (*env)->GetArrayLength(env, body);
		r.body = malloc((size_t) n + 1);
		if (r.body) {
			(*env)->GetByteArrayRegion(env, body, 0, n, (jbyte*) r.body);
			r.body[n] = 0;
			r.len = (size_t) n;
		}
	}
	pthread_mutex_lock(&raLock);
	if (raRespTail - raRespHead < RA_REQ_MAX) {
		raResps[raRespTail++ % RA_REQ_MAX] = r;
		r.body = NULL;
	}
	pthread_mutex_unlock(&raLock);
	free(r.body);
#else
	(void) env; (void) id; (void) status; (void) body;
#endif
}

/* 一時停止中などに、届いた返事を処理する（アプリが時々呼ぶ） */
JNIEXPORT void JNICALL JNI_FN(raIdle)(JNIEnv* env, jclass clazz) {
	(void) env;
	(void) clazz;
#ifdef APP_CHEEVOS
	/* 第29弾：エミュレーションが 1 フレームを計算中なら待たずに次の回へ（エミュのスレッドを待たせない） */
	if (pthread_mutex_trylock(&coreLock) != 0) return;
	if (raClient && core) {
		raProcessResponses();
		rc_client_idle(raClient);
	}
	pthread_mutex_unlock(&coreLock);
#endif
}

/* 画面に出すお知らせを 1 つ取り出す（なければ null） */
JNIEXPORT jstring JNICALL JNI_FN(raPollEvent)(JNIEnv* env, jclass clazz) {
	(void) clazz;
#ifdef APP_CHEEVOS
	char buf[320];
	bool have = false;
	pthread_mutex_lock(&raLock);
	if (raEvHead != raEvTail) {
		snprintf(buf, sizeof(buf), "%s", raEvents[raEvHead++ % RA_EVENT_MAX]);
		have = true;
	}
	pthread_mutex_unlock(&raLock);
	return have ? (*env)->NewStringUTF(env, buf) : NULL;
#else
	(void) env;
	return NULL;
#endif
}

/* ログインできたときの合い言葉（トークン）。アプリが保存して、次からはパスワードを使わない */
JNIEXPORT jstring JNICALL JNI_FN(raTakeToken)(JNIEnv* env, jclass clazz) {
	(void) clazz;
#ifdef APP_CHEEVOS
	char buf[160];
	bool have = false;
	pthread_mutex_lock(&raLock);
	if (raNewTokenReady) {
		snprintf(buf, sizeof(buf), "%s", raNewToken);
		raNewTokenReady = false;
		have = true;
	}
	pthread_mutex_unlock(&raLock);
	return have ? (*env)->NewStringUTF(env, buf) : NULL;
#else
	(void) env;
	return NULL;
#endif
}

/* 実績の一覧（1 行に 1 つ：達成したら「★」、まだなら「☆」） */
JNIEXPORT jstring JNICALL JNI_FN(raAchievementList)(JNIEnv* env, jclass clazz) {
	(void) clazz;
#ifdef APP_CHEEVOS
	size_t cap = 4096, len = 0;
	char* out = malloc(cap);
	if (!out) return NULL;
	out[0] = 0;
	pthread_mutex_lock(&coreLock);
	if (raClient && rc_client_is_game_loaded(raClient)) {
		const rc_client_game_t* g = rc_client_get_game_info(raClient);
		rc_client_user_game_summary_t sum;
		rc_client_get_user_game_summary(raClient, &sum);
		char rp[256] = "";
		rc_client_get_rich_presence_message(raClient, rp, sizeof(rp));
		len += (size_t) snprintf(out + len, cap - len, "%s\n達成 %u / %u（%u / %u ポイント）%s\n%s\n\n", g ? g->title : "",
		                         sum.num_unlocked_achievements, sum.num_core_achievements, sum.points_unlocked, sum.points_core,
		                         rc_client_get_hardcore_enabled(raClient) ? "・ハードコア" : "", rp);
		rc_client_achievement_list_t* list = rc_client_create_achievement_list(raClient, RC_CLIENT_ACHIEVEMENT_CATEGORY_CORE, RC_CLIENT_ACHIEVEMENT_LIST_GROUPING_LOCK_STATE);
		if (list) {
			for (uint32_t b = 0; b < list->num_buckets; ++b) {
				for (uint32_t i = 0; i < list->buckets[b].num_achievements; ++i) {
					const rc_client_achievement_t* a = list->buckets[b].achievements[i];
					size_t need = strlen(a->title) + strlen(a->description) + 96;
					if (len + need >= cap) {
						cap = (cap + need) * 2;
						char* n = realloc(out, cap);
						if (!n) break;
						out = n;
					}
					len += (size_t) snprintf(out + len, cap - len, "%s %s（%u）%s%s\n　%s\n", a->unlocked ? "★" : "☆", a->title, a->points,
					                         a->measured_progress[0] ? "　" : "", a->measured_progress, a->description);
				}
			}
			rc_client_destroy_achievement_list(list);
		}
	}
	pthread_mutex_unlock(&coreLock);
	jstring js = len ? (*env)->NewStringUTF(env, out) : NULL;
	free(out);
	return js;
#else
	(void) env;
	return NULL;
#endif
}

/* 通信に付ける名前（RetroAchievements の決まり） */
JNIEXPORT jstring JNICALL JNI_FN(raUserAgent)(JNIEnv* env, jclass clazz) {
	(void) clazz;
#ifdef APP_CHEEVOS
	char clause[64] = "";
	if (raClient) rc_client_get_user_agent_clause(raClient, clause, sizeof(clause));
	char buf[160];
	snprintf(buf, sizeof(buf), "mGBAforAndroid/1.0 (Android) %s", clause);
	return (*env)->NewStringUTF(env, buf);
#else
	return (*env)->NewStringUTF(env, "mGBAforAndroid/1.0");
#endif
}

/* 実績が動いている：0 = いいえ、1 = はい、2 = ハードコア */
JNIEXPORT jint JNICALL JNI_FN(raState)(JNIEnv* env, jclass clazz) {
	(void) env;
	(void) clazz;
#ifdef APP_CHEEVOS
	if (!raClient) return 0;
	return raHardcoreBlocks() ? 2 : 1;
#else
	return 0;
#endif
}

/* 音の出力先が変わった（Bluetooth なら true：音の遅れに絵を合わせる） */
JNIEXPORT void JNICALL JNI_FN(setAudioBluetooth)(JNIEnv* env, jclass clazz, jboolean bt) {
	(void) env;
	(void) clazz;
	atomic_store(&avBluetooth, bt ? true : false);
}

/* 遊んでいる途中でセーブの種類を変え、今の中身のまま保存し直す（GBA） */
JNIEXPORT jboolean JNICALL JNI_FN(changeSaveType)(JNIEnv* env, jclass clazz, jint type) {
	(void) env;
	(void) clazz;
	bool ok = false;
	pthread_mutex_lock(&coreLock);
	if (core && core->platform(core) == mPLATFORM_GBA) {
		struct GBA* gba = core->board;
		void* data = NULL;
		size_t size = core->savedataClone(core, &data);
		GBASavedataForceType(&gba->memory.savedata, (enum SavedataType) type);
		if (data && size) {
			core->savedataRestore(core, data, size, true);
		}
		free(data);
		userSaveType = type;
		ok = true;
		LOGI("セーブの種類を変えて保存し直しました（%d）", type);
	}
	pthread_mutex_unlock(&coreLock);
	return ok;
}

/* GB の時計（MBC3）を今の Android の時刻に合わせる */
JNIEXPORT jboolean JNICALL JNI_FN(alignRtc)(JNIEnv* env, jclass clazz) {
	(void) env;
	(void) clazz;
	pthread_mutex_lock(&coreLock);
	bool ok = compat2AlignRtc();
	pthread_mutex_unlock(&coreLock);
	return ok;
}

JNIEXPORT jint JNICALL JNI_FN(getNetPlayerId)(JNIEnv* env, jclass clazz) {
	(void) env;
	(void) clazz;
	return atomic_load(&netMyId);
}

/* ---------- 通信ケーブルの 2P ---------- */
JNIEXPORT jboolean JNICALL JNI_FN(isLinked)(JNIEnv* env, jclass clazz) {
	(void) env;
	(void) clazz;
	return linkActive;
}

/* 2P〜4P のボタン（player は 1〜3） */
JNIEXPORT void JNICALL JNI_FN(setKeysN)(JNIEnv* env, jclass clazz, jint player, jint k) {
	(void) env;
	(void) clazz;
#ifndef MGBA_DEV
	if (player > 0 && player < LINK_MAX) {
		atomic_store(&keysN[player], (unsigned) k);
	}
#else
	(void) player;
	(void) k;
#endif
}

JNIEXPORT jint JNICALL JNI_FN(getVideoSizeN)(JNIEnv* env, jclass clazz, jint player) {
	(void) env;
	(void) clazz;
#ifndef MGBA_DEV
	if (linkActive && player > 0 && player < linkCount) {
		return (jint) ((linkP[player].w << 16) | linkP[player].h);
	}
#else
	(void) player;
#endif
	return 0;
}

JNIEXPORT jint JNICALL JNI_FN(getVideoSize2)(JNIEnv* env, jclass clazz) {
	return JNI_FN(getVideoSizeN)(env, clazz, 1);
}

/* つないでいる台数（つないでいなければ 1） */
JNIEXPORT jint JNICALL JNI_FN(getLinkCount)(JNIEnv* env, jclass clazz) {
	(void) env;
	(void) clazz;
#ifndef MGBA_DEV
	return linkActive ? linkCount : 1;
#else
	return 1;
#endif
}

#ifdef __ANDROID__
JNIEXPORT void JNICALL JNI_FN(setSurfaceN)(JNIEnv* env, jclass clazz, jint player, jobject surface) {
	(void) clazz;
#ifndef MGBA_DEV
	if (player <= 0 || player >= LINK_MAX) {
		return;
	}
	pthread_mutex_lock(&win2Lock);
	if (windowN[player]) {
		ANativeWindow_release(windowN[player]);
		windowN[player] = NULL;
	}
	if (surface) {
		windowN[player] = ANativeWindow_fromSurface(env, surface);
		winNW[player] = winNH[player] = 0;
	}
	pthread_mutex_unlock(&win2Lock);
#else
	(void) env;
	(void) player;
	(void) surface;
#endif
}

#endif

/* ---------- ポケットカメラ ---------- */
/* 要求されている大きさ（幅 << 16 | 高さ）。要求されていなければ 0 */
JNIEXPORT jint JNICALL JNI_FN(getCameraRequest)(JNIEnv* env, jclass clazz) {
	(void) env;
	(void) clazz;
	return (atomic_load(&camW) << 16) | atomic_load(&camH);
}

/* 白黒の明るさ（0〜255）を w×h で渡す */
JNIEXPORT void JNICALL JNI_FN(setCameraImage)(JNIEnv* env, jclass clazz, jbyteArray data, jint w, jint h) {
	(void) clazz;
	int cw = atomic_load(&camW);
	int ch = atomic_load(&camH);
	if (!cw || !ch || w <= 0 || h <= 0) {
		return;
	}
	jsize len = (*env)->GetArrayLength(env, data);
	if (len < w * h) {
		return;
	}
	jbyte* px = (*env)->GetByteArrayElements(env, data, NULL);
	pthread_mutex_lock(&camLock);
	for (int y = 0; y < ch; ++y) {
		for (int x = 0; x < cw; ++x) {
			uint8_t v = (uint8_t) px[(y * h / ch) * w + (x * w / cw)];
			camImage[y * cw + x] = 0xFF000000u | ((uint32_t) v << 16) | ((uint32_t) v << 8) | v;
		}
	}
	pthread_mutex_unlock(&camLock);
	(*env)->ReleaseByteArrayElements(env, data, px, JNI_ABORT);
}

/* ---------- メモリ検索 ---------- */
static uint32_t* searchResults = NULL;
static size_t searchCount = 0;
static uint32_t* searchPrev = NULL; /* 前回の値（「増えた・減った」用） */

static uint32_t readMem(uint32_t address, int size) {
	switch (size) {
	case 1:
		return core->busRead8(core, address);
	case 2:
		return core->busRead16(core, address);
	default:
		return core->busRead32(core, address);
	}
}

/* 検索する範囲（作業用 RAM） */
static int memRanges(uint32_t starts[4], uint32_t ends[4]) {
	if (core->platform(core) == mPLATFORM_GBA) {
		starts[0] = 0x02000000; ends[0] = 0x02040000; /* WRAM 256KB */
		starts[1] = 0x03000000; ends[1] = 0x03008000; /* IWRAM 32KB */
		return 2;
	}
	starts[0] = 0xC000; ends[0] = 0xE000; /* WRAM */
	starts[1] = 0xFF80; ends[1] = 0xFFFF; /* HRAM */
	starts[2] = 0xA000; ends[2] = 0xC000; /* カートリッジ RAM */
	return 3;
}

/*
 * mode: 0 = 値が等しい（新規検索）、1 = 値が等しい（絞り込み）、2 = 前回より増えた、3 = 減った、4 = 変わった、5 = 変わらない
 * 戻り値: 見つかった数
 */
JNIEXPORT jint JNICALL JNI_FN(memSearch)(JNIEnv* env, jclass clazz, jint mode, jint size, jlong value) {
	(void) env;
	(void) clazz;
	if (size != 1 && size != 2 && size != 4) {
		size = 1;
	}
	pthread_mutex_lock(&coreLock);
	if (!core) {
		pthread_mutex_unlock(&coreLock);
		return 0;
	}
	uint32_t mask = size == 4 ? 0xFFFFFFFFu : ((1u << (size * 8)) - 1);
	uint32_t v = (uint32_t) value & mask;
	if (mode == 0 || !searchResults) {
		free(searchResults);
		free(searchPrev);
		uint32_t starts[4], ends[4];
		int nr = memRanges(starts, ends);
		size_t cap = 0;
		for (int r = 0; r < nr; ++r) {
			cap += (ends[r] - starts[r]) / (unsigned) size;
		}
		searchResults = malloc(cap * sizeof(uint32_t));
		searchPrev = malloc(cap * sizeof(uint32_t));
		searchCount = 0;
		for (int r = 0; r < nr; ++r) {
			for (uint32_t a = starts[r]; a + (unsigned) size <= ends[r]; a += (unsigned) size) {
				uint32_t cur = readMem(a, size) & mask;
				if (mode == 0 ? cur == v : true) {
					searchResults[searchCount] = a;
					searchPrev[searchCount] = cur;
					++searchCount;
				}
			}
		}
	} else {
		size_t out = 0;
		for (size_t i = 0; i < searchCount; ++i) {
			uint32_t a = searchResults[i];
			uint32_t cur = readMem(a, size) & mask;
			uint32_t prev = searchPrev[i];
			bool keep;
			switch (mode) {
			case 1: keep = cur == v; break;
			case 2: keep = cur > prev; break;
			case 3: keep = cur < prev; break;
			case 4: keep = cur != prev; break;
			default: keep = cur == prev; break;
			}
			if (keep) {
				searchResults[out] = a;
				searchPrev[out] = cur;
				++out;
			}
		}
		searchCount = out;
	}
	pthread_mutex_unlock(&coreLock);
	return (jint) searchCount;
}

/* 検索結果の先頭 max 件を [アドレス, 今の値, アドレス, 今の値, ...] で返す */
JNIEXPORT jlongArray JNICALL JNI_FN(memResults)(JNIEnv* env, jclass clazz, jint size, jint max) {
	(void) clazz;
	pthread_mutex_lock(&coreLock);
	size_t n = searchCount < (size_t) max ? searchCount : (size_t) max;
	jlong* buf = malloc(sizeof(jlong) * (n * 2 + 1));
	for (size_t i = 0; i < n && core; ++i) {
		buf[i * 2] = searchResults[i];
		buf[i * 2 + 1] = readMem(searchResults[i], size);
	}
	pthread_mutex_unlock(&coreLock);
	jlongArray arr = (*env)->NewLongArray(env, (jsize) (n * 2));
	(*env)->SetLongArrayRegion(env, arr, 0, (jsize) (n * 2), buf);
	free(buf);
	return arr;
}

JNIEXPORT void JNICALL JNI_FN(memWrite)(JNIEnv* env, jclass clazz, jlong address, jint size, jlong value) {
	(void) env;
	(void) clazz;
	pthread_mutex_lock(&coreLock);
	if (core && !raHardcoreBlocks()) {
		switch (size) {
		case 1: core->busWrite8(core, (uint32_t) address, (uint8_t) value); break;
		case 2: core->busWrite16(core, (uint32_t) address, (uint16_t) value); break;
		default: core->busWrite32(core, (uint32_t) address, (uint32_t) value); break;
		}
	}
	pthread_mutex_unlock(&coreLock);
}

/* 値を固定する（enable = false で外す） */
JNIEXPORT void JNICALL JNI_FN(memFreeze)(JNIEnv* env, jclass clazz, jlong address, jint size, jlong value, jboolean enable) {
	(void) env;
	(void) clazz;
	pthread_mutex_lock(&coreLock);
	for (int i = 0; i < freezeCount; ++i) {
		if (freezes[i].address == (uint32_t) address) {
			freezes[i] = freezes[--freezeCount];
			break;
		}
	}
	if (enable && freezeCount < MAX_FREEZE) {
		freezes[freezeCount].address = (uint32_t) address;
		freezes[freezeCount].size = size;
		freezes[freezeCount].value = (uint32_t) value;
		++freezeCount;
	}
	pthread_mutex_unlock(&coreLock);
}

/* 音の補間の方式を変える（温度が上がったら、まず音の計算を軽くする） */
JNIEXPORT void JNICALL JNI_FN(setAudioInterp)(JNIEnv* env, jclass clazz, jint mode) {
	(void) env;
	(void) clazz;
	afxInterp = mode < 0 || mode > 4 ? 0 : mode;
	afxInterpEff = afxInterp;
}

/* ---------- 統計・ログ ---------- */
/* 統計を、用意された配列に書く：[fps×10, 1 フレームの計算時間(µs), 音の遅延(ms), フレームスキップ, 音の途切れ回数, ランアヘッド]
 *   （毎回新しい配列を作らない：ガベージコレクションを起こさない） */
JNIEXPORT void JNICALL JNI_FN(getStatsInto)(JNIEnv* env, jclass clazz, jintArray arr) {
	(void) clazz;
	jint v[6] = {
		atomic_load(&statFps10), atomic_load(&statEmuUs), audioLatencyMs(), autoSkip, (jint) atomic_load(&underruns), runAhead
	};
	jsize n = (*env)->GetArrayLength(env, arr);
	(*env)->SetIntArrayRegion(env, arr, 0, n < 6 ? n : 6, v);
}

/* 覚えておく音の設定：{ 音のたまりの下限, 出力側のバッファ（バースト何回分）, 途切れを埋めた回数, ゆっくり鳴らした回数 } */
JNIEXPORT jintArray JNICALL JNI_FN(getAudioLearned)(JNIEnv* env, jclass clazz) {
	(void) clazz;
	jint bursts = 0;
#ifdef __ANDROID__
	pthread_mutex_lock(&audioLock);
	if (outOpen() && audioBurst > 0) {
		bursts = outBufferSize() / audioBurst;
	}
	pthread_mutex_unlock(&audioLock);
#endif
	jint v[4] = { audioAutoFloorNow(), bursts, atomic_load(&plcCount), atomic_load(&stretchCount) };
	jintArray arr = (*env)->NewIntArray(env, 4);
	(*env)->SetIntArrayRegion(env, arr, 0, 4, v);
	return arr;
}

JNIEXPORT jstring JNICALL JNI_FN(getLog)(JNIEnv* env, jclass clazz) {
	(void) clazz;
	pthread_mutex_lock(&logLock);
	size_t cap = (size_t) logCount * 202 + 1;
	char* out = malloc(cap);
	out[0] = 0;
	size_t len = 0;
	unsigned start = (logHead + LOG_LINES - logCount) % LOG_LINES;
	for (unsigned i = 0; i < logCount; ++i) {
		const char* line = logLines[(start + i) % LOG_LINES];
		size_t l = strlen(line);
		memcpy(out + len, line, l);
		len += l;
		out[len++] = '\n';
	}
	out[len] = 0;
	pthread_mutex_unlock(&logLock);
	/* NewStringUTF は不正な UTF-8 で落ちることがあるので、念のため ASCII 以外の制御文字を除く */
	for (size_t i = 0; i < len; ++i) {
		if ((unsigned char) out[i] < 0x20 && out[i] != '\n') {
			out[i] = ' ';
		}
	}
	jstring s = (*env)->NewStringUTF(env, out);
	free(out);
	return s;
}

/* 7z / zip / gz などの圧縮ファイルから ROM を取り出す（mGBA が対応している形式） */
JNIEXPORT jboolean JNICALL JNI_FN(extractRom)(JNIEnv* env, jclass clazz, jstring jArchive, jstring jOut) {
	(void) clazz;
	char* archivePath = dupString(env, jArchive);
	char* outPath = dupString(env, jOut);
	bool ok = false;
	struct VDir* dir = VDirOpenArchive(archivePath);
	if (dir) {
		struct VDirEntry* e;
		while ((e = dir->listNext(dir))) {
			if (e->type(e) == VFS_DIRECTORY) {
				continue;
			}
			struct VFile* vf = dir->openFile(dir, e->name(e), O_RDONLY);
			if (!vf) {
				continue;
			}
			if (mCoreIsCompatible(vf) != mPLATFORM_NONE) {
				struct VFile* out = VFileOpen(outPath, O_CREAT | O_TRUNC | O_WRONLY);
				if (out) {
					char buf[65536];
					ssize_t n;
					vf->seek(vf, 0, SEEK_SET);
					while ((n = vf->read(vf, buf, sizeof(buf))) > 0) {
						out->write(out, buf, (size_t) n);
					}
					out->close(out);
					ok = true;
				}
			}
			vf->close(vf);
			if (ok) {
				break;
			}
		}
		dir->close(dir);
	}
	free(archivePath);
	free(outPath);
	return ok;
}

#ifdef __ANDROID__
/* Swappy に渡す Activity（ゲーム画面を開いたときに呼ぶ） */
JNIEXPORT void JNICALL JNI_FN(setActivity)(JNIEnv* env, jclass clazz, jobject activity) {
	(void) clazz;
	if (activityRef) {
		(*env)->DeleteGlobalRef(env, activityRef);
		activityRef = NULL;
	}
	if (activity) {
		activityRef = (*env)->NewGlobalRef(env, activity);
	}
}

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

/* テスト用：音声出力の代わりに呼ぶ */
void mgbaTestAudioFill(int16_t* out, unsigned frames);
void mgbaTestAudioFill(int16_t* out, unsigned frames) {
	audioFill(out, frames);
}
void mgbaTestSetAudioReady(bool ready);
void mgbaTestSetAudioReady(bool ready) {
	atomic_store(&audioReady, ready);
}

/* 画面に出るまでの時間：[出してから画面に出るまで（マイクロ秒、-1 = 測れない）, 測った枚数, 今 Vulkan か, 描き始めの自動調整（マイクロ秒）] */
JNIEXPORT jintArray JNICALL JNI_FN(getPresentLatency)(JNIEnv* env, jclass clazz) {
	(void) clazz;
	int64_t l = atomic_load(&presentLatencyNs);
	jint v[4] = { l < 0 ? -1 : (jint) (l / 1000), atomic_load(&presentSamples), vkActive ? 1 : 0, (jint) (atomic_load(&vtAdjustNs) / 1000) };
	jintArray arr = (*env)->NewIntArray(env, 4);
	if (arr) (*env)->SetIntArrayRegion(env, arr, 0, 4, v);
	return arr;
}

/* 第28弾：モバイル回線の Network の番号（0 = なし） */
JNIEXPORT void JNICALL JNI_FN(setCellNetwork)(JNIEnv* env, jclass clazz, jlong handle) {
	(void) env;
	(void) clazz;
	atomic_store(&netCellHandle, (long long) handle);
}

/* Vulkan を使うか（画面を付け直すと切り替わる） */
JNIEXPORT void JNICALL JNI_FN(setRendererVulkan)(JNIEnv* env, jclass clazz, jboolean on) {
	(void) env;
	(void) clazz;
	vkWanted = on ? true : false;
}

/* モノクロ GB の色（パレット）の名前一覧 */
JNIEXPORT jobjectArray JNICALL JNI_FN(getGbPaletteNames)(JNIEnv* env, jclass clazz) {
	(void) clazz;
	const struct GBColorPreset* presets;
	size_t count = GBColorPresetList(&presets);
	jclass strClass = (*env)->FindClass(env, "java/lang/String");
	jobjectArray arr = (*env)->NewObjectArray(env, (jsize) count, strClass, NULL);
	for (size_t i = 0; i < count; ++i) {
		jstring s = (*env)->NewStringUTF(env, presets[i].name);
		(*env)->SetObjectArrayElement(env, arr, (jsize) i, s);
		(*env)->DeleteLocalRef(env, s);
	}
	return arr;
}

/* 追加機能 */
#include "features.c"
#include "extras.c"
#include "perf.c"
#include "latency.c"
#include "compat.c"
#include "guard.c" /* 止まったことを見つける */
#include "uddump.c" /* 音が途切れたときの前後を記録する */
#include "lat29.c"  /* 第29弾：ROM を先に読む・CPU を先に上げる・音を先に開く */
#if defined(__ANDROID__) && defined(BUILD_GLES3)
/* 録画中は GPU の絵を毎フレーム CPU 側に写す */
JNIEXPORT void JNICALL JNI_FN(setFrameReadback)(JNIEnv* env, jclass clazz, jboolean on) {
	(void) env;
	(void) clazz;
	atomic_store(&hwReadbackWanted, on);
}
#else
JNIEXPORT void JNICALL JNI_FN(setFrameReadback)(JNIEnv* env, jclass clazz, jboolean on) {
	(void) env;
	(void) clazz;
	(void) on;
}
#endif

static int extraVideoSync(void) { return extra.videoSync; }
static int extraFrameDelay(void) { return frameDelayAuto ? atomic_load(&fdAutoMs) : extra.frameDelayMs; }
static bool extraBfi(void) { return extra.bfi; }
static bool extraFrontBuffer(void) { return extra.frontBuffer; }
#ifdef __ANDROID__
__attribute__((unused)) static bool extraSwappy(void) { return extra.swappy; }
#endif

/* Bluetooth のコントローラーをつないだ／外した：自動のランアヘッドに、その遅れ（フレーム）を足す */
JNIEXPORT void JNICALL JNI_FN(setPadExtraLag)(JNIEnv* env, jclass clazz, jint frames) {
	(void) env;
	(void) clazz;
	int f = frames < 0 ? 0 : frames > 2 ? 2 : frames;
	if (atomic_exchange(&autoAheadPadLag, f) == f) {
		return;
	}
	pthread_mutex_lock(&coreLock);
	if (core && autoAheadMode && autoAheadLastLag >= 0) {
		autoAheadApply(autoAheadLastLag);
	}
	pthread_mutex_unlock(&coreLock);
}

/* 見つけた待機ループ（GBA）。なければ 0 */
JNIEXPORT jint JNICALL JNI_FN(getIdleLoop)(JNIEnv* env, jclass clazz) {
	(void) env;
	(void) clazz;
	jint r = 0;
	pthread_mutex_lock(&coreLock);
	if (core && core->platform(core) == mPLATFORM_GBA) {
		struct GBA* gba = core->board;
		if (gba->idleLoop != IDLE_LOOP_NONE && gba->idleOptimization == IDLE_LOOP_REMOVE) {
			r = (jint) gba->idleLoop;
		}
	}
	pthread_mutex_unlock(&coreLock);
	return r;
}

/* 眠っているか（画面に「スリープ中」と出すため） */
JNIEXPORT jboolean JNICALL JNI_FN(isSleeping)(JNIEnv* env, jclass clazz) {
	(void) env;
	(void) clazz;
	return atomic_load(&c3Sleeping);
}

/* セーブの種類がゲームの途中で変わった回数 */
JNIEXPORT jint JNICALL JNI_FN(getSaveTypeChanges)(JNIEnv* env, jclass clazz) {
	(void) env;
	(void) clazz;
	return atomic_load(&c3SaveTypeChanges);
}

/* 新しい版の mGBA で作ったステートを、版の印だけ今の版にして読んでみる（知らない部分は使わない。取り消しできる） */
JNIEXPORT jboolean JNICALL JNI_FN(loadStateForce)(JNIEnv* env, jclass clazz, jstring jPath) {
	(void) clazz;
	char* path = dupString(env, jPath);
	bool ok = false;
	pthread_mutex_lock(&coreLock);
	if (core && path && !(rbActive && rbSynced) && !raHardcoreBlocks()) {
		struct VFile* vf = VFileOpen(path, O_RDONLY);
		if (vf) {
			struct mStateExtdata ext;
			mStateExtdataInit(&ext);
			void* state = mCoreExtractState(core, vf, &ext);
			if (state) {
				uint32_t want = core->platform(core) == mPLATFORM_GBA ? GBASavestateMagic + GBASavestateVersion : GBSavestateMagic + GBSavestateVersion;
				uint32_t magic;
				LOAD_32LE(magic, 0, state);
				if (magic > want && (magic & 0xFFF00000) == (want & 0xFFF00000)) {
					STORE_32LE(want, 0, state);
				}
				undoRemember();
				ok = core->loadState(core, state);
				if (ok) {
					struct mStateExtdataItem item;
					if (mStateExtdataGet(&ext, EXTDATA_RTC, &item) && core->rtc.d.deserialize) {
						core->rtc.d.deserialize(&core->rtc.d, &item);
					}
					rewindEntries = 0;
					aheadValid = false;
					raAfterLoadState();
					LOGI("新しい版のステートを読みました（版 %08X）", magic);
				}
				mappedMemoryFree(state, core->stateSize(core));
			}
			mStateExtdataDeinit(&ext);
			vf->close(vf);
		}
	}
	pthread_mutex_unlock(&coreLock);
	ringClear();
	free(path);
	return ok;
}

/* バーコードボーイ：読み取ったバーコード（数字）を送る。つないでいなければ false */
JNIEXPORT jboolean JNICALL JNI_FN(barcodeScan)(JNIEnv* env, jclass clazz, jstring jDigits) {
	(void) clazz;
	char* d = dupString(env, jDigits);
	bool ok = d && bcActive && bcScan(d);
	free(d);
	return ok;
}

/* ゲームがボタンを読む行（フレームの始まりから。-1 = まだ分からない） */
JNIEXPORT jint JNICALL JNI_FN(getInputReadLine)(JNIEnv* env, jclass clazz) {
	(void) env;
	(void) clazz;
	return atomic_load(&inputReadLine);
}

/* 外部ディスプレイに映していて、音はスマホから出ているとき：表示の遅れの分だけ音を遅らせる */
JNIEXPORT void JNICALL JNI_FN(setExternalDisplayAv)(JNIEnv* env, jclass clazz, jboolean on) {
	(void) env;
	(void) clazz;
	atomic_store(&extDisplayAv, on ? true : false);
}

/* 音の出力を開き直す（Bluetooth がつながり直したときなど。別のスレッドで） */
JNIEXPORT void JNICALL JNI_FN(audioReopen)(JNIEnv* env, jclass clazz) {
	(void) env;
	(void) clazz;
#ifdef __ANDROID__
	if (!atomic_load(&audioReady)) return;
	pthread_t t;
	if (pthread_create(&t, NULL, audioRestart, NULL) == 0) pthread_detach(t);
#endif
}

/* 電池が少ないとき：音の出し方を省電力にする（開き直す） */
JNIEXPORT void JNICALL JNI_FN(setAudioPowerSaving)(JNIEnv* env, jclass clazz, jboolean on) {
	bool v = on ? true : false;
	if (atomic_exchange(&audioPowerSaving, v) == v) return;
	JNI_FN(audioReopen)(env, clazz);
}

/* 途切れの原因の回数：{ 計算が間に合わない, 音の出力, 切り替え, そのほか } */
JNIEXPORT jintArray JNICALL JNI_FN(getUnderrunCauses)(JNIEnv* env, jclass clazz) {
	(void) clazz;
	jint v[5];
	for (int i = 0; i < 5; ++i) v[i] = atomic_load(&underrunCause[i]);
	jintArray arr = (*env)->NewIntArray(env, 5);
	(*env)->SetIntArrayRegion(env, arr, 0, 5, v);
	return arr;
}

/* 第27弾：音が途切れやすいとき（0 = バッテリーセーバー（未使用：setOsPowerSave）、1 = 画面の録画、2 = CPU の余裕がない） */
JNIEXPORT void JNICALL JNI_FN(setAudioCondition)(JNIEnv* env, jclass clazz, jint id, jboolean on) {
	(void) env;
	(void) clazz;
	if (id >= 0 && id < AC_COUNT) atomic_store(&audioCond[id], on ? true : false);
}

/* 第27弾：Java の GC の回数（増えた時刻を覚え、途切れの原因に使う） */
JNIEXPORT void JNICALL JNI_FN(setGcCount)(JNIEnv* env, jclass clazz, jint n) {
	(void) env;
	(void) clazz;
	if (atomic_exchange(&gcCountNow, n) != n) atomic_store(&gcChangedAt, nowNs());
}

/* 第27弾：覚えた重い場面（ゲームごとに保存する） */
JNIEXPORT jstring JNICALL JNI_FN(getAudioHeavyKeys)(JNIEnv* env, jclass clazz) {
	(void) clazz;
	char buf[HEAVY_MAX * 9 + 8];
	pthread_mutex_lock(&coreLock);
	heavyKeysToString(buf, sizeof(buf));
	pthread_mutex_unlock(&coreLock);
	return (*env)->NewStringUTF(env, buf);
}

