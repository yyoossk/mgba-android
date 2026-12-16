/*
 * 音の出し方を RetroArch（Android 既定）と全く同じにするための新しい音声経路。
 *
 * 出典は RetroArch 本家ソース（libretro/RetroArch、master e6d68fe5、2026-12-10 時点）と
 * mGBA 0.10.5 の libretro ポート（external/mgba/src/platform/libretro/libretro.c）。
 * 数値は全てそちらから写したもので、独自の調整値は入れていない。
 *
 * 構成（RetroArch の Android 既定そのまま）:
 *   コア生産   : libretro 0.10.5 の形（blip を 32768Hz で受け、GBA はフレーム毎に
 *                移動平均で読む量を決め、GBは 512 サンプルずつのバッチ）— mgba_jni.c の
 *                audioSetup/drainAudio 側に実装。
 *   リサンプラ : sinc（Android の既定品質 LOWER: cutoff 0.98、sidelobes 4、taps 8、
 *                phase_bits 12、subphase_bits 10、Lanczos 窓）。
 *                RetroArch config.def.h:2190-2191、libretro-common/audio/resampler/
 *                drivers/sinc_resampler.c の RESAMPLER_QUALITY_LOWER と process_c を写した。
 *   レート制御 : RetroArch の Dynamic Rate Control（audio_driver.c の
 *                audio_driver_compute_rate_adjust）。delta 0.005（config.def.h:1543）、
 *                判定はドライバの write_avail と buffer_size の半分との差、
 *                再計算は入力サンプル数がしきい値（input_rate/fps×2、最小 1024）を超えたとき。
 *   専用スレッド: Threaded Pipeline（既定オン、config.def.h:1514）。
 *                生産側（エミュレーションのスレッド）がリサンプルしてリングへ入れ、
 *                音声スレッドがデバイスへ同期書き込みする。リングは
 *                1 フレーム分×3（audio_driver.c AUDIO_PIPE_RING_FRAMES）。
 *                中身がリサンプル後の出力フレームなので、大きさは出力フレームで
 *                数える（本家のリングは入力のまま流れる前提の input_rate 基準）。
 *                音声スレッドの優先度は Android の thread_elevation と同じ nice -4
 *                （frontend/thread_elevation.c、既定オン config.def.h:1529）。
 *   ドライバ   : OpenSL ES（audio/drivers/opensl.c を写した）。
 *                遅れ 128ms（Android の DEFAULT_OUT_LATENCY、config.def.h:1490）、
 *                ブロックは端末のバースト（AudioManager の OUTPUT_FRAMES_PER_BUFFER。
 *                取れないときは next_pow2(32×latency)/4）、ブロック数は遅れの総量から、
 *                float 形式を先に試し、ダメなら 16bit。全ブロックを先に入れて再生開始、
 *                書き込みは空きが出るまで待つ（上限 256ms で止まったとみなす）。
 *   出力レート : 48000（DEFAULT_OUTPUT_RATE、config.def.h:1470）。
 *                このアプリでは従来どおり端末のレート（android.audioRate）が来ればそれを使う。
 *
 * mgba_jni.c から #include される。
 */
#ifndef RAAUDIO_C_INCLUDED
#define RAAUDIO_C_INCLUDED

#include <math.h>
#include <pthread.h>
#include <sched.h>
#include <sys/resource.h>
#include <sys/syscall.h>
#include <unistd.h>

#ifdef __ANDROID__
#include <SLES/OpenSLES.h>
#include <SLES/OpenSLES_Android.h>
#endif

/* ================= sinc リサンプラ（RetroArch LOWER の写し） ================= */
#define RA_PHASE_BITS 12
#define RA_SUBPHASE_BITS 10
#define RA_PHASES (1 << RA_PHASE_BITS)              /* 4096 */
#define RA_TAPS 8                                   /* sidelobes 4 × 2 */
#define RA_CUTOFF 0.98
#define RA_TIME_ONE (1u << (RA_PHASE_BITS + RA_SUBPHASE_BITS)) /* 入力 1 サンプル分の固定小数点 */

static float raSincTable[RA_PHASES * RA_TAPS];
static bool raSincReady = false;

static double raSincFn(double x) {
	if (x == 0.0) return 1.0;
	return sin(x) / x;
}

/* sinc_init_table_lanczos と同じ式で表を作る */
static void raSincBuild(void) {
	if (raSincReady) return;
	const double sidelobes = RA_TAPS / 2.0;
	for (int i = 0; i < RA_PHASES; ++i) {
		for (int j = 0; j < RA_TAPS; ++j) {
			int n = j * RA_PHASES + i;
			double windowPhase = 2.0 * (double) n / (RA_PHASES * RA_TAPS) - 1.0;
			double sincPhase = sidelobes * windowPhase;
			raSincTable[i * RA_TAPS + j] = (float) (RA_CUTOFF * raSincFn(M_PI * sincPhase * RA_CUTOFF) * raSincFn(M_PI * windowPhase));
		}
	}
	raSincReady = true;
}

/* 入力の履歴（チャンネル別）。process_c の buffer_l/buffer_r に相当 */
#define RA_HIST_MAX 32768
static float raHistL[RA_HIST_MAX], raHistR[RA_HIST_MAX];
static unsigned raHistLen = 0;     /* たまっている入力フレーム数 */
static uint64_t raPosQ = 0;        /* 次に出す位置（入力サンプル単位、固定小数点） */
/* リサンプラ状態（履歴・長さ・位置）の鍵。状態には、エミュレーションスレッドの
 * 投入（raSubmit 経由の Push/Process）のほか、別スレッドからのクリア
 * （raClear → Reset。ステート読み込み・早送り切替など JNI 経由）も触るため、
 * 状態に触る 3 つの入口は全てこの鍵で直列化する。保持中は他の鍵・条件変数を
 * 一切取らない葉の鍵で、呼び出し側もこの鍵を取ったまま他の鍵を取ることは
 * ない（Push/Process は鍵なしの地点から、Reset はパイプ鍵を離した後から
 * 呼ばれる）ため、デッドロックの輪はできない。入口で長さを 1 回だけ読む
 * fortify 対策のスナップショットは、第 2 の防衛線として残す */
static pthread_mutex_t raResamplerLock = PTHREAD_MUTEX_INITIALIZER;

static void raResamplerReset(void) {
	pthread_mutex_lock(&raResamplerLock);
	raHistLen = 0;
	raPosQ = 0;
	pthread_mutex_unlock(&raResamplerLock);
}

/* 入力（16bit インターリーブ）を float にして履歴へ足す。convert_s16_to_float と同じ 1/32768 */
static void raResamplerPush(const int16_t* s, unsigned frames) {
	pthread_mutex_lock(&raResamplerLock);
	if (frames >= RA_HIST_MAX) {
		/* 履歴より多い分は最後の RA_HIST_MAX フレームだけ残す（範囲外書き込み防止。
		 * 通常の呼び出しは最大 0x2000 フレームなので到達しない） */
		s += (size_t) (frames - RA_HIST_MAX) * 2;
		frames = RA_HIST_MAX;
		raHistLen = 0;
		raPosQ = 0;
	}
	/* たまっている量は入口で 1 回だけ読み、以後はこの写しだけで計算する。
	 * raHistLen は別スレッドの raClear（raResamplerReset）が鍵なしで書き換えるため、
	 * 判定の後で大域変数を読み直すと捨てる量より少なくなり得て、長さが負に回り
	 * FORTIFY の memmove 中止（宛先 131072 バイト）になる（2026-12-14 / 2026-12-17 の墜落）。
	 * 写しは RA_HIST_MAX 以下に丸めるので、長さと書き込み位置は常に対象の中に収まる */
	unsigned len = raHistLen;
	if (len > RA_HIST_MAX) len = RA_HIST_MAX;
	if (frames > RA_HIST_MAX - len) {
		/* あふれる分は古い方から捨てる（通常の再生では起きない） */
		unsigned drop = frames - (RA_HIST_MAX - len);
		if (drop > len) drop = len;
		memmove(raHistL, raHistL + drop, (len - drop) * sizeof(float));
		memmove(raHistR, raHistR + drop, (len - drop) * sizeof(float));
		len -= drop;
		if (raPosQ > (uint64_t) drop * RA_TIME_ONE) raPosQ -= (uint64_t) drop * RA_TIME_ONE;
		else raPosQ = 0;
	}
	for (unsigned i = 0; i < frames; ++i) {
		raHistL[len + i] = s[i * 2] * (1.0f / 32768.0f);
		raHistR[len + i] = s[i * 2 + 1] * (1.0f / 32768.0f);
	}
	raHistLen = len + frames;
	pthread_mutex_unlock(&raResamplerLock);
}

/* ratio（出力/入力）で変換し、float インターリーブで out へ。出したフレーム数を返す。
 * process_c と同じ: 位相表を引き、time を ratio から決まる歩幅で進める */
static unsigned raResamplerProcess(float* out, unsigned outMax, double ratio) {
	pthread_mutex_lock(&raResamplerLock);
	uint32_t step = (uint32_t) (RA_TIME_ONE / ratio);
	if (step == 0) step = 1;
	unsigned made = 0;
	while (made < outMax) {
		uint64_t idx = raPosQ >> (RA_PHASE_BITS + RA_SUBPHASE_BITS);
		/* カーネルの右端（idx + 4）が履歴の中にあるときだけ作る */
		if (idx + 4 >= raHistLen) break;
		unsigned phase = (unsigned) ((raPosQ >> RA_SUBPHASE_BITS) & (RA_PHASES - 1));
		const float* row = raSincTable + phase * RA_TAPS;
		float sumL = 0.f, sumR = 0.f;
		/* tap t は入力位置 idx + 4 - t を引く（process_c の buffer[ptr + t] と同じ並び）。
		 * 履歴の先頭より前は、本家では 0 で埋まった領域を読むので、ここでも 0 として扱う
		 * （開始直後・リセット直後は idx が小さく、そのまま引くと範囲外になる） */
		for (int t = 0; t < RA_TAPS; ++t) {
			int64_t rel = (int64_t) idx + 4 - t;
			if (rel < 0) continue;
			unsigned at = (unsigned) rel;
			sumL += raHistL[at] * row[t];
			sumR += raHistR[at] * row[t];
		}
		out[made * 2] = sumL;
		out[made * 2 + 1] = sumR;
		++made;
		raPosQ += step;
	}
	/* 使い終わった履歴を捨てる（左端は少し残す） */
	uint64_t used = raPosQ >> (RA_PHASE_BITS + RA_SUBPHASE_BITS);
	if (used > 4096) {
		/* Push と同じ理由で、たまっている量は 1 回だけ読んだ写しで計算する */
		unsigned len = raHistLen;
		if (len > RA_HIST_MAX) len = RA_HIST_MAX;
		unsigned drop = (unsigned) used - 1024;
		if (drop > len) drop = len;
		memmove(raHistL, raHistL + drop, (len - drop) * sizeof(float));
		memmove(raHistR, raHistR + drop, (len - drop) * sizeof(float));
		raHistLen = len - drop;
		if (raPosQ > (uint64_t) drop * RA_TIME_ONE) raPosQ -= (uint64_t) drop * RA_TIME_ONE;
		else raPosQ = 0;
	}
	pthread_mutex_unlock(&raResamplerLock);
	return made;
}

/* ================= OpenSL ES ドライバ（RetroArch opensl.c の写し） ================= */
#define RA_LATENCY_MS 128          /* Android の DEFAULT_OUT_LATENCY */
#define RA_STALL_US 256000         /* OPENSL_STALL_TIMEOUT_US */

static unsigned raNextPow2(unsigned x) {
	unsigned p = 1;
	while (p < x) p <<= 1;
	return p;
}

static unsigned raBlockFrames = 0;       /* 1 ブロックのフレーム数 */
static atomic_uint raBlockPtr = 0;       /* そのブロックの中で埋めたバイト数（DRC・診断がロックなしで読むため原子変数） */
static unsigned raFrameSize = 0;         /* 1 フレームのバイト数（float なら 8、16bit なら 4） */
static bool raUseFloat = false;
static pthread_mutex_t raSlLock = PTHREAD_MUTEX_INITIALIZER;
static pthread_cond_t raSlCond = PTHREAD_COND_INITIALIZER;

#ifdef __ANDROID__
static SLObjectItf raEngineObj = NULL;
static SLEngineItf raEngine = NULL;
static SLObjectItf raMixObj = NULL;
static SLObjectItf raPlayerObj = NULL;
static SLAndroidSimpleBufferQueueItf raQueue = NULL;
static SLPlayItf raPlay = NULL;
static uint8_t* raBlocks = NULL;         /* 全ブロックを 1 つにまとめた置き場 */
static unsigned raBlockCount = 0;
static unsigned raBlockIndex = 0;        /* 次に埋めるブロック */
static atomic_int raBufferedBlocks = 0;  /* 端末が持っているブロック数 */
static atomic_ullong raConsumed = 0;     /* 端末が再生し終わったフレーム数 */
static atomic_uint raDevUnderruns = 0;   /* 端末のキューが空になった回数 */
static atomic_bool raSlPlaying = false;  /* 音声スレッドが鍵なしで読むため原子変数 */
static unsigned raSlEpoch = 0;           /* 止める/始め直すたびに増える（書き込みの途中判定用） */
static bool raSlStalled = false;
static uint64_t raSlStallMark = 0;

static void raSlCallback(SLAndroidSimpleBufferQueueItf bq, void* ctx) {
	(void) bq;
	(void) ctx;
	if (atomic_fetch_sub(&raBufferedBlocks, 1) == 1) {
		atomic_fetch_add(&raDevUnderruns, 1);
	}
	atomic_fetch_add(&raConsumed, raBlockFrames);
	pthread_mutex_lock(&raSlLock);
	pthread_cond_broadcast(&raSlCond);
	pthread_mutex_unlock(&raSlLock);
}

static size_t raSlBufferSize(void) {
	return (size_t) raBlockFrames * raBlockCount * raFrameSize;
}

static size_t raSlWriteAvail(void) {
	int buffered = atomic_load(&raBufferedBlocks);
	size_t blockBytes = (size_t) raBlockFrames * raFrameSize;
	if (buffered >= (int) raBlockCount) return 0; /* 全部端末が持っている＝空きなし（符号なしの巻き戻し防止） */
	unsigned ptr = atomic_load(&raBlockPtr);
	if (ptr > blockBytes) ptr = (unsigned) blockBytes;
	return (size_t) ((int) raBlockCount - buffered - 1) * blockBytes + (blockBytes - ptr);
}

static bool raSlStillStalled(void) {
	if (!raSlStalled) return false;
	if (atomic_load(&raConsumed) == raSlStallMark) return true;
	raSlStalled = false;
	return false;
}

/* 空きが出るまで待つ。RA_STALL_US 待っても動かなければ「止まった」にする */
static bool raSlWaitRoom(void) {
	int64_t deadline = nowNs() + (int64_t) RA_STALL_US * 1000;
	while (atomic_load(&raBufferedBlocks) >= (int) raBlockCount) {
		int64_t now = nowNs();
		if (now >= deadline) {
			raSlStalled = true;
			raSlStallMark = atomic_load(&raConsumed);
			return false;
		}
		struct timespec ts = { (time_t) (deadline / 1000000000LL), (long) (deadline % 1000000000LL) };
		pthread_cond_timedwait(&raSlCond, &raSlLock, &ts);
	}
	return true;
}

static bool raSlEnqueue(void) {
	SLresult res = (*raQueue)->Enqueue(raQueue, raBlocks + (size_t) raBlockIndex * raBlockFrames * raFrameSize, raBlockFrames * raFrameSize);
	if (res != SL_RESULT_SUCCESS) {
		LOGE("OpenSL: Enqueue に失敗しました (0x%x)", (unsigned) res);
		return false;
	}
	raBlockIndex = (raBlockIndex + 1) % raBlockCount;
	atomic_fetch_add(&raBufferedBlocks, 1);
	return true;
}

/* 同期書き込み（opensl.c の sl_write と同じ形）。raSlLock を持った状態で呼ぶ */
static ssize_t raSlWrite(const void* s, size_t len) {
	const uint8_t* buf = (const uint8_t*) s;
	size_t done = 0;
	if (raSlStalled && raSlStillStalled()) {
		return (ssize_t) len; /* 止まっている間は受け取って捨てる（RA と同じ） */
	}
	size_t blockBytes = (size_t) raBlockFrames * raFrameSize;
	unsigned epoch = raSlEpoch;
	while (len) {
		if (atomic_load(&raBufferedBlocks) >= (int) raBlockCount) {
			if (!raSlWaitRoom()) break;
			/* 空きを待つ間に止める/始め直すがあったら、この書き込みはここで捨てる。
			 * 止まって消されたキューへ入れると再開時に古い音が混ざり、ブロック数の
			 * 勘定もずれる。始め直しまで済んでいると、相手は全ブロックを入れ直した
			 * あとなので、続きを書くと再生中のブロックを壊す */
			if (raSlEpoch != epoch) break;
		}
		unsigned ptr = atomic_load(&raBlockPtr);
		size_t avail = blockBytes - ptr;
		if (avail > len) avail = len;
		if (avail) {
			memcpy(raBlocks + (size_t) raBlockIndex * blockBytes + ptr, buf, avail);
			atomic_store(&raBlockPtr, ptr + (unsigned) avail);
			buf += avail;
			len -= avail;
			done += avail;
		}
		if (atomic_load(&raBlockPtr) >= blockBytes) {
			if (!raSlEnqueue()) return -1;
			atomic_store(&raBlockPtr, 0);
		}
	}
	return (ssize_t) done;
}

/* 少なくとも len バイト書けるまで待つ（RA の sl_wait_writable と同じ。上限は全体の半分） */
static size_t raSlWaitWritable(size_t len) {
	size_t total = raSlBufferSize();
	if (len > total / 2) len = total / 2;
	if (raSlStalled && raSlStillStalled()) return len;
	pthread_mutex_lock(&raSlLock);
	for (;;) {
		size_t avail = raSlWriteAvail();
		if (avail >= len) {
			pthread_mutex_unlock(&raSlLock);
			return avail;
		}
		int before = atomic_load(&raBufferedBlocks);
		int64_t deadline = nowNs() + (int64_t) RA_STALL_US * 1000;
		while (atomic_load(&raBufferedBlocks) == before) {
			int64_t now = nowNs();
			if (now >= deadline) {
				raSlStalled = true;
				raSlStallMark = atomic_load(&raConsumed);
				pthread_mutex_unlock(&raSlLock);
				return 0;
			}
			struct timespec ts = { (time_t) (deadline / 1000000000LL), (long) (deadline % 1000000000LL) };
			pthread_cond_timedwait(&raSlCond, &raSlLock, &ts);
		}
	}
}

static void raSlCloseDevice(void); /* 後方で定義（開く失敗時の後片付けで使う） */

static bool raSlOpenDevice(unsigned rate, unsigned burstFrames) {
	unsigned framesPerBlock = burstFrames ? burstFrames : raNextPow2(32 * RA_LATENCY_MS) / 4;
	if (framesPerBlock < 2) framesPerBlock = 2;
	unsigned bufCount = (RA_LATENCY_MS * rate + 500) / 1000;
	bufCount = (bufCount + framesPerBlock / 2) / framesPerBlock;
	if (bufCount < 2) bufCount = 2;

	SLresult res;
	if (slCreateEngine(&raEngineObj, 0, NULL, 0, NULL, NULL) != SL_RESULT_SUCCESS) return false;
	if ((*raEngineObj)->Realize(raEngineObj, SL_BOOLEAN_FALSE) != SL_RESULT_SUCCESS) { raSlCloseDevice(); return false; }
	if ((*raEngineObj)->GetInterface(raEngineObj, SL_IID_ENGINE, &raEngine) != SL_RESULT_SUCCESS) { raSlCloseDevice(); return false; }
	if ((*raEngine)->CreateOutputMix(raEngine, &raMixObj, 0, NULL, NULL) != SL_RESULT_SUCCESS) { raSlCloseDevice(); return false; }
	if ((*raMixObj)->Realize(raMixObj, SL_BOOLEAN_FALSE) != SL_RESULT_SUCCESS) { raSlCloseDevice(); return false; }

	SLDataLocator_AndroidSimpleBufferQueue locBufq = { SL_DATALOCATOR_ANDROIDSIMPLEBUFFERQUEUE, bufCount };
	SLDataLocator_OutputMix locMix = { SL_DATALOCATOR_OUTPUTMIX, raMixObj };
	SLDataSource src = { &locBufq, NULL };
	SLDataSink sink = { &locMix, NULL };
	const SLInterfaceID ids[1] = { SL_IID_ANDROIDSIMPLEBUFFERQUEUE };
	const SLboolean reqs[1] = { SL_BOOLEAN_TRUE };

	raUseFloat = false;
	raFrameSize = 2 * sizeof(int16_t);
#if defined(__ANDROID_API__) && __ANDROID_API__ >= 21
	{
		/* float を先に試す（opensl.c と同じ） */
		SLAndroidDataFormat_PCM_EX fmt = { 0 };
		fmt.formatType = SL_ANDROID_DATAFORMAT_PCM_EX;
		fmt.numChannels = 2;
		fmt.sampleRate = rate * 1000;
		fmt.bitsPerSample = 32;
		fmt.containerSize = 32;
		fmt.channelMask = SL_SPEAKER_FRONT_LEFT | SL_SPEAKER_FRONT_RIGHT;
		fmt.endianness = SL_BYTEORDER_LITTLEENDIAN;
		fmt.representation = SL_ANDROID_PCM_REPRESENTATION_FLOAT;
		src.pFormat = &fmt;
		res = (*raEngine)->CreateAudioPlayer(raEngine, &raPlayerObj, &src, &sink, 1, ids, reqs);
		if (res == SL_RESULT_SUCCESS) {
			raUseFloat = true;
			raFrameSize = 2 * sizeof(float);
		} else {
			raPlayerObj = NULL;
		}
	}
#endif
	if (!raUseFloat) {
		SLDataFormat_PCM fmt = { 0 };
		fmt.formatType = SL_DATAFORMAT_PCM;
		fmt.numChannels = 2;
		fmt.samplesPerSec = rate * 1000;
		fmt.bitsPerSample = 16;
		fmt.containerSize = 16;
		fmt.channelMask = SL_SPEAKER_FRONT_LEFT | SL_SPEAKER_FRONT_RIGHT;
		fmt.endianness = SL_BYTEORDER_LITTLEENDIAN;
		src.pFormat = &fmt;
		res = (*raEngine)->CreateAudioPlayer(raEngine, &raPlayerObj, &src, &sink, 1, ids, reqs);
		if (res != SL_RESULT_SUCCESS) { raPlayerObj = NULL; /* 作られていないので破棄対象にしない */ raSlCloseDevice(); return false; }
	}
	if ((*raPlayerObj)->Realize(raPlayerObj, SL_BOOLEAN_FALSE) != SL_RESULT_SUCCESS) { raSlCloseDevice(); return false; }
	if ((*raPlayerObj)->GetInterface(raPlayerObj, SL_IID_ANDROIDSIMPLEBUFFERQUEUE, &raQueue) != SL_RESULT_SUCCESS) { raSlCloseDevice(); return false; }
	if ((*raPlayerObj)->GetInterface(raPlayerObj, SL_IID_PLAY, &raPlay) != SL_RESULT_SUCCESS) { raSlCloseDevice(); return false; }

	raBlockFrames = framesPerBlock;
	raBlockCount = bufCount;
	raBlocks = (uint8_t*) calloc(raBlockCount, (size_t) raBlockFrames * raFrameSize);
	if (!raBlocks) { raSlCloseDevice(); return false; }
	(*raQueue)->RegisterCallback(raQueue, raSlCallback, NULL);

	atomic_store(&raBufferedBlocks, 0);
	atomic_store(&raConsumed, 0);
	atomic_store(&raDevUnderruns, 0);
	raBlockIndex = 0;
	atomic_store(&raBlockPtr, 0);
	raSlStalled = false;
	/* 全ブロックを先に入れてから再生を始める（opensl.c と同じ） */
	for (unsigned i = 0; i < raBlockCount; ++i) {
		if (!raSlEnqueue()) { raSlCloseDevice(); return false; }
	}
	if ((*raPlay)->SetPlayState(raPlay, SL_PLAYSTATE_PLAYING) != SL_RESULT_SUCCESS) { raSlCloseDevice(); return false; }
	atomic_store(&raSlPlaying, true);
	LOGI("音声出力（OpenSL ES・RetroArch と同じ形）: %d Hz, ブロック %u フレーム × %u, %s",
	     (int) rate, raBlockFrames, raBlockCount, raUseFloat ? "float" : "16bit");
	return true;
}

static void raSlStopDevice(void) {
	++raSlEpoch;
	if (raPlay) (*raPlay)->SetPlayState(raPlay, SL_PLAYSTATE_STOPPED);
	if (raQueue) (*raQueue)->Clear(raQueue);
	atomic_store(&raBufferedBlocks, 0);
	raBlockIndex = 0;
	atomic_store(&raBlockPtr, 0);
	atomic_store(&raSlPlaying, false);
}

static void raSlStartDevice(void) {
	if (!raPlay || atomic_load(&raSlPlaying)) return;
	++raSlEpoch;
	atomic_store(&raBufferedBlocks, 0);
	raBlockIndex = 0;
	atomic_store(&raBlockPtr, 0);
	raSlStalled = false;
	/* ブロックの中身は止める前の音が残っているので、そのまま入れ直すと
	 * 再開直後に一時停止前の音（最大で遅れの総量分）がもう一度流れる。
	 * 無音にしてから入れ直す（開いた直後と同じ状態にする） */
	if (raBlocks) memset(raBlocks, 0, raSlBufferSize());
	for (unsigned i = 0; i < raBlockCount; ++i) {
		if (!raSlEnqueue()) break;
	}
	(*raPlay)->SetPlayState(raPlay, SL_PLAYSTATE_PLAYING);
	atomic_store(&raSlPlaying, true);
}

static void raSlCloseDevice(void) {
	raSlStopDevice();
	if (raPlayerObj) { (*raPlayerObj)->Destroy(raPlayerObj); raPlayerObj = NULL; }
	if (raMixObj) { (*raMixObj)->Destroy(raMixObj); raMixObj = NULL; }
	if (raEngineObj) { (*raEngineObj)->Destroy(raEngineObj); raEngineObj = NULL; }
	raQueue = NULL;
	raPlay = NULL;
	free(raBlocks);
	raBlocks = NULL;
}
#else /* !__ANDROID__ */
static bool raSlOpenDevice(unsigned rate, unsigned burst) { (void) rate; (void) burst; return false; }
static void raSlStopDevice(void) {}
static void raSlStartDevice(void) {}
static void raSlCloseDevice(void) {}
static size_t raSlBufferSize(void) { return 0; }
static size_t raSlWriteAvail(void) { return 0; }
static size_t raSlWaitWritable(size_t len) { (void) len; return 0; }
static ssize_t raSlWrite(const void* s, size_t len) { (void) s; return (ssize_t) len; }
static bool raSlStillStalled(void) { return false; }
static atomic_bool raSlPlaying = false;
#endif

/* ================= パイプ（Threaded Pipeline のリングと音声スレッド） ================= */
static float* raRing = NULL;             /* float インターリーブ */
static unsigned raRingCap = 0;           /* フレーム数 */
static unsigned raRingRead = 0, raRingWrite = 0; /* フレーム単位（単調増加） */
static unsigned raPassFrames = 0;        /* 音声スレッドが 1 回に運ぶ量 */
static pthread_mutex_t raPipeLock = PTHREAD_MUTEX_INITIALIZER;
static pthread_cond_t raPipeCond = PTHREAD_COND_INITIALIZER;   /* 生産側 → 音声スレッド（音が入った） */
static pthread_cond_t raRoomCond = PTHREAD_COND_INITIALIZER;   /* 音声スレッド → 生産側（空きができた） */
static pthread_t raThread;
static bool raThreadOn = false;
static atomic_bool raOpen = false;
static atomic_bool raPlaying = false;    /* 再生中（止まっているときは音声スレッドは待つ） */
static atomic_bool raWriterHeld = false; /* 音声スレッドが端末の空き待ちで止まっている */
static atomic_uint raPipeUnderruns = 0;  /* 音声スレッドが音を取りに行って空だった回数 */
/* 開始直後の猶予：端末は開いた瞬間から無音を再生し始めるが、コアの生産は
 * 最初のフレーム（Vulkan のパイプライン生成などを含む）より後に始まるため、
 * パイプが初めて満ちるまでの空振りは「途切れ」として数えない。
 * リングが初めて空でなくなったら終わり。長くても 3 秒で通常の数え方に戻るので、
 * ゲーム中の本物の途切れの検出は弱まらない。
 * 以前は端末側のブロック量で終わりを判定していたが、端末は開いた時点で
 * 全ブロックが無音で先に入っているため、最初の判定で即終了して猶予に
 * なっていなかった。測る対象はパイプ（リング）側にする */
static atomic_bool raWarmup = false;
static atomic_llong raWarmupStart = 0;
#define RA_WARMUP_MAX_NS 3000000000LL

static unsigned raRingFill(void); /* 後方で定義（猶予の判定がリング側を見るため） */

static void raWarmupBegin(void) {
	atomic_store(&raWarmupStart, nowNs());
	atomic_store(&raWarmup, true);
}

/* パイプの鍵を持った状態で呼ぶ（リングのたまりで判定する） */
static bool raInWarmup(void) {
	if (!atomic_load(&raWarmup)) return false;
	if (raRingFill() > 0) {
		atomic_store(&raWarmup, false);
		return false;
	}
	if (nowNs() - atomic_load(&raWarmupStart) > RA_WARMUP_MAX_NS) {
		atomic_store(&raWarmup, false);
		return false;
	}
	return true;
}

/* 音声スレッドがリングのたまりを観測した地点から呼ぶ：パイプが初めて満ちた
 * （リングが初めて空でなくなった）ら猶予を終える。raInWarmup は空のときに
 * しか呼ばれないため、満ちへの移行はこちらで観測する */
static void raWarmupFilled(void) {
	if (atomic_load(&raWarmup)) atomic_store(&raWarmup, false);
}

/* プリロール：開く/再開の直後は、最低たまり（出力 1 フレーム分、
 * raSetInputRate が決める）に達するまで音声スレッドはリングから取り出さない。
 * その間、端末は先に入っている無音ブロックを再生しているため聞こえ方は
 * 変わらず、リングが 0 からではなくクッションを持って始まる */
static atomic_bool raPreroll = false;
static unsigned raPrerollTarget = 0;     /* 最低たまり（出力フレーム数） */

static void raPrerollBegin(void) {
	atomic_store(&raPreroll, true);
}
static _Atomic float raGain = 1.0f;      /* 音量（RetroArch の volume gain と同じ掛け算。設定スレッドが書き、音声スレッドが読むため原子変数） */

static void raSetGain(float gain) {
	atomic_store(&raGain, gain);
}

static unsigned raRingFill(void) {
	return raRingWrite - raRingRead;
}

/* 音声スレッド */
static void* raAudioMain(void* arg) {
	(void) arg;
	atomic_store(&raAudioTid, (int) syscall(SYS_gettid));
	/* RetroArch の audio_thread_priority（Android は nice -4。frontend/thread_elevation.c） */
	setpriority(PRIO_PROCESS, 0, -4);
	int16_t s16buf[2048 * 2];
	float fbuf[2048 * 2];
	int lastXrunTotal = 0;
	/* 枯れの区切りの最中か（この音声スレッドだけが触る）。
	 * 空のまま起き直すたびに数えると、枯れが続く間は生産側の合図のたび
	 * （ほぼフレームごと）に増え続け、1 回の枯れが数百回に膨らむ。
	 * 空への移行で 1 回だけ数え、音が戻るか止まるかしたら区切りを解く */
	bool pipeEmpty = false;
	while (atomic_load(&raOpen)) {
		pthread_mutex_lock(&raPipeLock);
		while (atomic_load(&raOpen) && (!atomic_load(&raPlaying) || raRingFill() == 0 ||
		       (atomic_load(&raPreroll) && raRingFill() < raPrerollTarget))) {
			if (!atomic_load(&raPlaying)) {
				pipeEmpty = false; /* 止まっている間は区切りを解く（再開後の空は新しい枯れ） */
			} else if (raRingFill() == 0 && atomic_load(&raSlPlaying)) {
				/* 端末に空きがあるのに出す音が無い＝パイプの枯れ。
				 * 開始直後の猶予区間（パイプが初めて満ちるまで）は数えない */
				if (!pipeEmpty && raSlWriteAvail() > 0 && !raInWarmup()) {
					pipeEmpty = true;
					atomic_fetch_add(&raPipeUnderruns, 1);
					atomic_fetch_add(&underruns, 1); /* 統計の互換 */
				}
			}
			pthread_cond_wait(&raPipeCond, &raPipeLock);
		}
		if (raRingFill() > 0) {
			pipeEmpty = false; /* 音が戻った＝枯れの区切りは終わり */
			raWarmupFilled(); /* パイプが初めて満ちた＝開始直後の猶予も終わり */
			if (raRingFill() >= raPrerollTarget) atomic_store(&raPreroll, false); /* 最低たまり到達＝プリロール終わり */
		}
		if (!atomic_load(&raOpen)) {
			pthread_mutex_unlock(&raPipeLock);
			break;
		}
		unsigned n = raRingFill();
		if (n > raPassFrames) n = raPassFrames;
		if (n > 2048) n = 2048;
		for (unsigned i = 0; i < n; ++i) {
			unsigned idx = (raRingRead + i) % raRingCap;
			fbuf[i * 2] = raRing[idx * 2];
			fbuf[i * 2 + 1] = raRing[idx * 2 + 1];
		}
		raRingRead += n;
		pthread_cond_broadcast(&raRoomCond);
		pthread_mutex_unlock(&raPipeLock);

		/* 音量を掛けて、端末の形式にする（float の端末では float のまま）。
		 * 16bit への変換は convert_float_to_s16 と同じ: ×32768、0.5 を足して切り捨て、範囲で止める */
		float gain = atomic_load(&raGain);
		for (unsigned i = 0; i < n * 2; ++i) {
			float scaled = fbuf[i] * gain * 32768.0f;
			uint32_t bits;
			memcpy(&bits, &scaled, sizeof(bits));
			if ((bits & 0x7FFFFFFFu) > 0x7F800000u) {
				s16buf[i] = 0;
			} else {
				scaled += (scaled >= 0.0f ? 0.5f : -0.5f);
				if (scaled > 32767.0f) s16buf[i] = 32767;
				else if (scaled < -32768.0f) s16buf[i] = -32768;
				else s16buf[i] = (int16_t) (int32_t) scaled;
			}
		}
		const void* srcBuf;
		size_t bytes;
		if (raUseFloat) {
			for (unsigned i = 0; i < n * 2; ++i) fbuf[i] *= gain;
			srcBuf = fbuf;
			bytes = (size_t) n * 2 * sizeof(float);
		} else {
			srcBuf = s16buf;
			bytes = (size_t) n * 2 * sizeof(int16_t);
		}
		/* 端末の空きを待ってから書く（RetroArch の consumer と同じ） */
		atomic_store(&raWriterHeld, true);
		if (raSlWaitWritable(bytes)) {
			pthread_mutex_lock(&raSlLock);
			/* 空きを待っている間に一時停止でデバイスが止められていたら書かない
			 * （止まったデバイスへ入れると、再開時のブロック数がずれる） */
			if (atomic_load(&raSlPlaying)) raSlWrite(srcBuf, bytes);
			pthread_mutex_unlock(&raSlLock);
		}
		atomic_store(&raWriterHeld, false);
		udCapture(s16buf, n);
		/* 録画用キャプチャ（features.c）: 端末へ出した直後の音を、変換後・音量適用後の
		 * 16bit ステレオの形のまま写す。録画していないときは原子変数の確認だけで済ませる */
		if (atomic_load(&captureOn)) {
			audioCapture(s16buf, n);
		}
		/* 出力の途切れカウンタ（診断・統計の互換） */
		int xu = (int) atomic_load(&raDevUnderruns);
		if (xu != lastXrunTotal) {
			atomic_fetch_add(&audioXrunTotal, xu - lastXrunTotal);
			lastXrunTotal = xu;
		}
	}
	return NULL;
}

/* ================= レート制御（Dynamic Rate Control） ================= */
static unsigned raInputRate = 32768;
static double raSrcRatioOrig = 48000.0 / 32768.0;
static double raSrcRatioCurr = 48000.0 / 32768.0;
static double raRateAdjust = 1.0;
static size_t raDrcThreshold = 1024;     /* 入力サンプル数（ステレオ換算） */
static size_t raSamplesSinceDrc = 0;
#define RA_RATE_CONTROL_DELTA 0.005      /* DEFAULT_RATE_CONTROL_DELTA */

/* audio_driver_compute_rate_adjust と同じ計算 */
static double raComputeRateAdjust(size_t samples) {
	size_t avail = raSlWriteAvail();
	size_t bufSize = raSlBufferSize();
	if (bufSize == 0) {
		raRateAdjust = 1.0;
		return 1.0;
	}
	if (avail > bufSize) avail = bufSize;
	int half = (int) (bufSize / 2);
	if (half <= 0) {
		raRateAdjust = 1.0;
		return 1.0;
	}
	double direction = (double) ((int) avail - half) / (double) half;
	/* 音だけで進めているとき、書き込み側が端末待ちで止まっているなら、
	 * 「端末が満ちている」側の補正はしない（RetroArch と同じ） */
	if (direction < 0.0 && !atomic_load(&fastForward) && !atomic_load(&rewinding)) {
		bool held = atomic_load(&raWriterHeld);
		if (held) direction = 0.0;
	}
	double effDelta = raSrcRatioOrig > 1.0 ? RA_RATE_CONTROL_DELTA / raSrcRatioOrig : RA_RATE_CONTROL_DELTA;
	raRateAdjust = 1.0 + effDelta * direction;
	(void) samples;
	return raRateAdjust;
}

/* ================= 公開インタフェース ================= */
static unsigned raDeviceBlockFrames = 0; /* AudioManager の OUTPUT_FRAMES_PER_BUFFER（Kotlin から） */

static void raSetBlockFrames(unsigned frames) {
	raDeviceBlockFrames = frames;
}

/* ゲーム開始時（audioSetup から）: 入力レートと fps を知らせる */
static void raSetInputRate(unsigned rate, double fps) {
	if (rate) raInputRate = rate;
	if (fps <= 1.0) fps = 60.0; /* AUDIO_DRC_FALLBACK_FPS */
	raSrcRatioOrig = (double) outRate / (double) raInputRate;
	raSrcRatioCurr = raSrcRatioOrig;
	raRateAdjust = 1.0;
	raSamplesSinceDrc = 0;
	size_t threshold = (size_t) (raInputRate / fps) * 2;
	if (threshold < 1024) threshold = 1024; /* AUDIO_DRC_MIN_THRESHOLD_INT16S */
	raDrcThreshold = threshold;
	/* リングの大きさ: 1 フレーム分 ×3（audio_driver_pipe_ring_frames）。
	 * リングの中身はリサンプル後の出力フレームなので、大きさも出力フレームで
	 * 数える。入力フレームで数えると、48kHz 出力では実質 2 フレーム分ほど
	 * （約 34ms）しかなく、定常たまりがほぼ 0 に張り付いて「空」が通常動作点に
	 * なっていた。出力フレームで 3 フレーム分は、60fps で 50ms の受け皿になる */
	size_t perFrameOut = (size_t) ((double) outRate / fps);
	unsigned cap = (unsigned) (perFrameOut * 3);
	/* プリロールの最低たまりは出力 1 フレーム分（60fps で約 16.7ms）。
	 * 開く/再開の直後はここまでたまるのを待ってから取り出し始める */
	raPrerollTarget = (unsigned) perFrameOut;
	pthread_mutex_lock(&raPipeLock);
	if (raRingCap != cap) {
		free(raRing);
		raRing = (float*) calloc(cap ? cap : 1, 2 * sizeof(float));
		raRingCap = raRing ? cap : 0;
		raRingRead = raRingWrite = 0;
	}
	size_t pass = perFrameOut;
	if (pass > 1024) pass = 1024; /* AUDIO_PIPE_SLICE_INT16S / 2 */
	if (pass < 64) pass = 64;
	raPassFrames = (unsigned) pass;
	pthread_mutex_unlock(&raPipeLock);
	raResamplerReset();
}

/* 開く・閉じる・止める・始めるを直列化する鍵。再初期化（別スレッド）と一時停止が
 * 重なると、端末オブジェクトの破棄と開始が同時に走って壊れるため */
static pthread_mutex_t raLifecycleLock = PTHREAD_MUTEX_INITIALIZER;

/* 出力を開く（audioOpen から） */
static bool raAudioOpen(void) {
	pthread_mutex_lock(&raLifecycleLock);
	raSincBuild();
	if (!raRing) {
		raSetInputRate(raInputRate, 60.0);
	}
	bool ok = false;
	if (raSlOpenDevice((unsigned) outRate, raDeviceBlockFrames)) {
		atomic_store(&raOpen, true);
		atomic_store(&raPlaying, true);
		raWarmupBegin(); /* 開いた直後：パイプが満ちるまで途切れとして数えない */
		raPrerollBegin(); /* 開いた直後：最低たまりまで消費を待つ */
		if (pthread_create(&raThread, NULL, raAudioMain, NULL) == 0) {
			raThreadOn = true;
			ok = true;
		} else {
			atomic_store(&raOpen, false);
			atomic_store(&raPlaying, false);
			raSlCloseDevice();
		}
	}
	pthread_mutex_unlock(&raLifecycleLock);
	return ok;
}

static void raAudioClose(void) {
	pthread_mutex_lock(&raLifecycleLock);
	atomic_store(&raOpen, false);
	atomic_store(&raPlaying, false);
	pthread_mutex_lock(&raPipeLock);
	pthread_cond_broadcast(&raPipeCond);
	pthread_cond_broadcast(&raRoomCond);
	pthread_mutex_unlock(&raPipeLock);
	if (raThreadOn) {
		pthread_join(raThread, NULL);
		raThreadOn = false;
	}
	raSlCloseDevice();
	pthread_mutex_unlock(&raLifecycleLock);
}

static bool raAudioIsOpen(void) {
	return atomic_load(&raOpen);
}

static bool raAudioIsRunning(void) {
	return atomic_load(&raOpen) && atomic_load(&raPlaying);
}

/* 一時停止・再開（audioUpdateRunning から） */
static void raAudioSetRunning(bool run) {
	pthread_mutex_lock(&raLifecycleLock);
	if (!atomic_load(&raOpen)) {
		pthread_mutex_unlock(&raLifecycleLock);
		return;
	}
	if (run && !atomic_load(&raPlaying)) {
		/* デバイスの開始/停止はブロックポインタ等を触るので、音声スレッドの
		 * raSlWrite と競合しないよう raSlLock で直列化する */
		pthread_mutex_lock(&raSlLock);
		raSlStartDevice();
		pthread_mutex_unlock(&raSlLock);
		atomic_store(&raPlaying, true);
		raWarmupBegin(); /* 再開直後も、開いた直後と同じ満ちるまでの猶予を付ける */
		raPrerollBegin(); /* 再開直後も、開いた直後と同じ最低たまりまで待つ */
		pthread_mutex_lock(&raPipeLock);
		pthread_cond_broadcast(&raPipeCond);
		pthread_mutex_unlock(&raPipeLock);
	} else if (!run && atomic_load(&raPlaying)) {
		atomic_store(&raPlaying, false);
		pthread_mutex_lock(&raSlLock);
		raSlStopDevice();
		pthread_mutex_unlock(&raSlLock);
		pthread_mutex_lock(&raPipeLock);
		pthread_cond_broadcast(&raPipeCond);
		pthread_cond_broadcast(&raRoomCond);
		pthread_mutex_unlock(&raPipeLock);
	}
	pthread_mutex_unlock(&raLifecycleLock);
}

/* 音を捨てる（ステートロード・シーク等。ringClear の置き換え） */
static void raClear(void) {
	pthread_mutex_lock(&raPipeLock);
	raRingRead = raRingWrite;
	pthread_cond_broadcast(&raRoomCond);
	pthread_mutex_unlock(&raPipeLock);
	raResamplerReset();
}

/* 端末より手前にある音の量（出力フレーム数。ringAvail の置き換え） */
static unsigned raQueuedFrames(void) {
	pthread_mutex_lock(&raPipeLock);
	unsigned fill = raRingFill();
	pthread_mutex_unlock(&raPipeLock);
	unsigned dev = 0;
#ifdef __ANDROID__
	if (raFrameSize) {
		/* 端末が持っている分＝満杯のブロック数＋今埋めているブロックの済んだ分。
		 * 以前は埋めた分を引いていたため、最大で 1 ブロック分少なく見積もっていた */
		dev = atomic_load(&raBufferedBlocks) * raBlockFrames + atomic_load(&raBlockPtr) / raFrameSize;
	}
#endif
	return fill + dev;
}

/* スローモーションの倍率（runloop の slowmotion_ratio と同じ役。1.0 = 通常） */
static double raSpeedMul = 1.0;

/* コアが作った音（入力レート、16bit インターリーブ）を送る。drainAudio から呼ぶ。
 * ふだんは、リングに空きが無ければ空くまで待つ（Audio Sync の止め方）。
 * 早送り・巻き戻し中は待たずに、あふれた分は捨てる（RetroArch の早送りと同じ）。
 * 一時停止・終了したら待ちは打ち切られ、残りの音は捨てて戻る（止まっている間に
 * 音声スレッドはリングを消費しないので、待ち続けるとデッドロックになる） */
static void raSubmitImpl(const int16_t* s, unsigned frames, bool blocking) {
	if (!frames || !atomic_load(&raOpen)) return;
	/* レート制御の再計算（しきい値を超えたら） */
	raSamplesSinceDrc += (size_t) frames * 2;
	double ratio = raSrcRatioCurr;
	if (raSamplesSinceDrc >= raDrcThreshold) {
		raSamplesSinceDrc = 0;
		double adjust = raComputeRateAdjust((size_t) frames * 2);
		raSrcRatioCurr = raSrcRatioOrig * adjust;
		ratio = raSrcRatioCurr;
	}
	if (raSpeedMul != 1.0) ratio *= raSpeedMul;
	raResamplerPush(s, frames);
	/* 変換してリングへ。出力バッファは 1 回の投入分より十分大きく取る */
	float out[4096 * 2];
	for (;;) {
		unsigned made = raResamplerProcess(out, 4096, ratio);
		if (!made) break;
		bool aborted = false;
		pthread_mutex_lock(&raPipeLock);
		unsigned done = 0;
		while (done < made) {
			unsigned space = raRingCap - raRingFill();
			if (space == 0) {
				/* 一時停止 (raPlaying=false)・終了 (raOpen=false) でも打ち切る。
				 * raAudioSetRunning / raAudioClose は raRoomCond を broadcast するので、
				 * 待ちに入っていても起きて、ここで再判定される */
				if (!blocking || !atomic_load(&raOpen) || !atomic_load(&raPlaying)) {
					aborted = true; /* 残りは捨てる */
					break;
				}
				pthread_cond_wait(&raRoomCond, &raPipeLock);
				continue;
			}
			unsigned n = made - done;
			if (n > space) n = space;
			for (unsigned i = 0; i < n; ++i) {
				unsigned idx = (raRingWrite + i) % raRingCap;
				raRing[idx * 2] = out[(done + i) * 2];
				raRing[idx * 2 + 1] = out[(done + i) * 2 + 1];
			}
			raRingWrite += n;
			done += n;
			pthread_cond_broadcast(&raPipeCond);
		}
		pthread_mutex_unlock(&raPipeLock);
		if (aborted) {
			/* 打ち切られた分は、変換の残りも捨て切ってから戻る
			 * （止まっている間の音が破棄されるのは RetroArch でも通常動作） */
			while (raResamplerProcess(out, 4096, ratio) > 0) { }
			break;
		}
	}
}

static void raSubmit(const int16_t* s, unsigned frames) {
	raSubmitImpl(s, frames, !atomic_load(&fastForward) && !atomic_load(&rewinding));
}

/* 待たない投入（通信のロールバックで、動かさなかったフレームの無音を入れるとき） */
static void raSubmitDrop(const int16_t* s, unsigned frames) {
	raSubmitImpl(s, frames, false);
}

/* 診断用 */
static unsigned raDiagPipeUnderruns(void) { return atomic_load(&raPipeUnderruns); }
static unsigned raDiagDevUnderruns(void) { return atomic_load(&raDevUnderruns); }
static double raDiagRateAdjust(void) { return raRateAdjust; }
static unsigned raDiagInputRate(void) { return raInputRate; }
static unsigned raDiagBlockFrames(void) { return raBlockFrames; }
static unsigned raDiagBlockCount(void) {
#ifdef __ANDROID__
	return raBlockCount;
#else
	return 0;
#endif
}
static bool raDiagUseFloat(void) { return raUseFloat; }

#endif
