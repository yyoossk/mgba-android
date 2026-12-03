/*
 * 音まわりの追加
 *   ・早送り中も、音の高さを変えずに速めて鳴らす（WSOLA：波の形が合う所を探して重ねる）
 *   ・Bluetooth のイヤホンなど、音が遅れて届くときは、その分だけ絵を遅らせて合わせる
 *   ・音の出力が MMAP（いちばん遅延の短い出し方）になっているか調べる
 *
 * mgba_jni.c から #include される。
 */
#ifndef AUDIOX_C_INCLUDED
#define AUDIOX_C_INCLUDED

/* ---------- 音の加工を別のスレッドで（第26弾） ----------
 *   設定「音の加工を別のスレッドで」がオンなら、加工（補間・イコライザー・リバーブ・音量）と出力への書き込みを
 *   専用のスレッドで行い、エミュレーションのスレッドを軽くする。オフなら、その場で加工して書く。 */
#define AW_FRAMES 16384
static atomic_bool audioWorkerWanted = false;
static int16_t awBuf[AW_FRAMES * 2];
static atomic_uint awWrite = 0, awRead = 0;
static pthread_t awThread;
static atomic_bool awRunning = false;
static pthread_mutex_t awLock = PTHREAD_MUTEX_INITIALIZER;
static pthread_cond_t awCond = PTHREAD_COND_INITIALIZER;

static void* awMain(void* arg) {
	(void) arg;
	int16_t chunk[1024 * 2];
	/* 第29弾：音の加工のスレッドも急ぎの仕事として動かす（リアルタイム → 高い nice）。速さの目安も付ける */
	timerSlackThisThread();
	{
		struct sched_param sp = { .sched_priority = 1 };
		if (sched_setscheduler(0, SCHED_FIFO, &sp) != 0) {
			for (int nice = -19; nice <= -10; ++nice) {
				if (setpriority(PRIO_PROCESS, 0, nice) == 0) break;
			}
		}
		if (atomic_load(&uclampMin) > 0) uclampThisThread(atomic_load(&uclampMin));
	}
	while (atomic_load(&awRunning)) {
		unsigned r = atomic_load(&awRead), w = atomic_load(&awWrite);
		if (r == w) {
			pthread_mutex_lock(&awLock);
			while (atomic_load(&awRunning) && atomic_load(&awRead) == atomic_load(&awWrite)) {
				pthread_cond_wait(&awCond, &awLock);
			}
			pthread_mutex_unlock(&awLock);
			continue;
		}
		unsigned n = w - r;
		if (n > 1024) n = 1024;
		for (unsigned i = 0; i < n; ++i) {
			unsigned idx = (r + i) % AW_FRAMES;
			chunk[i * 2] = awBuf[idx * 2];
			chunk[i * 2 + 1] = awBuf[idx * 2 + 1];
		}
		atomic_store(&awRead, r + n);
		audioPostProcess(chunk, n);
		ringPush(chunk, n);
	}
	return NULL;
}

static void audioWorkerStart(void) {
	if (atomic_load(&awRunning) || !atomic_load(&audioWorkerWanted)) return;
	atomic_store(&awRead, 0);
	atomic_store(&awWrite, 0);
	atomic_store(&awRunning, true);
	if (pthread_create(&awThread, NULL, awMain, NULL) != 0) {
		atomic_store(&awRunning, false);
		return;
	}
	LOGI("音の加工を別のスレッドで行います");
}

static void audioWorkerStop(void) {
	if (!atomic_load(&awRunning)) return;
	pthread_mutex_lock(&awLock);
	atomic_store(&awRunning, false);
	pthread_cond_broadcast(&awCond);
	pthread_mutex_unlock(&awLock);
	pthread_join(awThread, NULL);
}

/* 加工して出力へ（別のスレッドがあればそちらに渡す） */
static void audioOut(int16_t* s, unsigned frames) {
	if (atomic_load(&awRunning)) {
		unsigned w = atomic_load(&awWrite), r = atomic_load(&awRead);
		unsigned space = AW_FRAMES - (w - r);
		if (frames > space) frames = space;
		for (unsigned i = 0; i < frames; ++i) {
			unsigned idx = (w + i) % AW_FRAMES;
			awBuf[idx * 2] = s[i * 2];
			awBuf[idx * 2 + 1] = s[i * 2 + 1];
		}
		atomic_store(&awWrite, w + frames);
		pthread_mutex_lock(&awLock);
		pthread_cond_signal(&awCond);
		pthread_mutex_unlock(&awLock);
		return;
	}
	audioPostProcess(s, frames);
	ringPush(s, frames);
}

/* ---------- 早送りの音（WSOLA） ---------- */
#define TS_W 1024          /* 1 回に重ねる長さ（約 21ms） */
#define TS_HO (TS_W / 2)   /* 出す側の進み */
#define TS_SEARCH 256      /* 波の形が合う所を探す幅 */
#define TS_IN_MAX (1 << 17)

static bool ffAudio = true;            /* 設定：早送り中も音を出す */
static bool tsCapturing = false;
static float tsIn[TS_IN_MAX * 2];      /* たまった音（ステレオ） */
static int tsInLen = 0;                /* たまったフレーム数 */
static double tsPos = 0;               /* 次に取り出す位置 */
static int tsPrevStart = -1;           /* 前に使った区間の始まり */
static float tsTail[TS_HO * 2];        /* 前の区間の後ろ半分（次と重ねる） */
static bool tsHaveTail = false;
static float tsWin[TS_W];
static bool tsWinReady = false;

static void tsReset(void) {
	tsInLen = 0;
	tsPos = 0;
	tsPrevStart = -1;
	tsHaveTail = false;
}

/* 早送りのあいだの音を集める（drainAudio から呼ばれる） */
static void tsCapture(const int16_t* s, unsigned frames) {
	if (tsInLen + (int) frames > TS_IN_MAX) {
		/* たまりすぎ：古い分を捨てる */
		tsReset();
	}
	for (unsigned i = 0; i < frames * 2; ++i) tsIn[tsInLen * 2 + (int) i] = s[i];
	tsInLen += (int) frames;
}

/* 区間の始まり候補 c の、波の形の合い具合（前の区間の続きと比べる） */
static float tsMatch(int c, int natural) {
	float sum = 0.f;
	for (int i = 0; i < TS_HO; i += 4) {
		float a = tsIn[(c + i) * 2] + tsIn[(c + i) * 2 + 1];
		float b = tsIn[(natural + i) * 2] + tsIn[(natural + i) * 2 + 1];
		sum += a * b;
	}
	return sum;
}

/* 集めた音を speed 倍に縮めて（1 より小さければ伸ばして）、出力に送る */
static void tsFlush(double speed) {
	if (!tsWinReady) {
		for (int i = 0; i < TS_W; ++i) tsWin[i] = 0.5f - 0.5f * cosf(2.f * 3.14159265f * (float) i / (float) TS_W);
		tsWinReady = true;
	}
	int16_t out[TS_HO * 2];
	double ha = (double) TS_HO * (speed < 0.2 ? 0.2 : speed);
	for (;;) {
		int p = (int) tsPos;
		if (p + TS_W + TS_SEARCH >= tsInLen) break;
		/* 前の区間の自然な続き（natural）に、いちばん形が似ている所を探す */
		int best = p;
		if (tsPrevStart >= 0) {
			int natural = tsPrevStart + TS_HO;
			float bestScore = -1e30f;
			int lo = p - TS_SEARCH < 0 ? 0 : p - TS_SEARCH;
			for (int c = lo; c <= p + TS_SEARCH; c += 2) {
				float sc = tsMatch(c, natural);
				if (sc > bestScore) {
					bestScore = sc;
					best = c;
				}
			}
		}
		/* 前の後ろ半分と、今の前半分を重ねて出す */
		for (int i = 0; i < TS_HO; ++i) {
			for (int ch = 0; ch < 2; ++ch) {
				float v = tsIn[(best + i) * 2 + ch] * tsWin[i] + (tsHaveTail ? tsTail[i * 2 + ch] : 0.f);
				if (!tsHaveTail) v = tsIn[(best + i) * 2 + ch];
				out[i * 2 + ch] = (int16_t) (v > 32767.f ? 32767.f : v < -32768.f ? -32768.f : v);
				tsTail[i * 2 + ch] = tsIn[(best + TS_HO + i) * 2 + ch] * tsWin[TS_HO + i];
			}
		}
		tsHaveTail = true;
		tsPrevStart = best;
		audioOut(out, TS_HO);
		tsPos += ha;
	}
	/* 使い終わった分を前に詰める（探す幅の分は残す） */
	int drop = (int) tsPos - TS_SEARCH;
	if (tsPrevStart >= 0 && tsPrevStart < drop) drop = tsPrevStart;
	if (drop > 0) {
		memmove(tsIn, tsIn + drop * 2, (size_t) (tsInLen - drop) * 2 * sizeof(float));
		tsInLen -= drop;
		tsPos -= drop;
		tsPrevStart -= drop;
	}
}

/* 巻き戻しの音：集めた 1 フレーム分を逆向きにして出力へ（第26弾） */
static void tsFlushReversed(void) {
	int16_t out[512 * 2];
	int n = 0;
	for (int i = tsInLen - 1; i >= 0; --i) {
		for (int ch = 0; ch < 2; ++ch) {
			float v = tsIn[i * 2 + ch];
			out[n * 2 + ch] = (int16_t) (v > 32767.f ? 32767.f : v < -32768.f ? -32768.f : v);
		}
		if (++n == 512) {
			audioOut(out, (unsigned) n);
			n = 0;
		}
	}
	if (n) {
		audioOut(out, (unsigned) n);
	}
	tsReset();
}

/* drainAudio の出口：ふつうは出力へ、早送り中は集める */
static void audioSink(int16_t* s, unsigned frames, bool keep) {
	if (keep) {
		audioOut(s, frames);
	} else if (tsCapturing) {
		tsCapture(s, frames);
	}
}

/* ---------- 音の遅れに絵を合わせる（Bluetooth） ---------- */
#define AV_MAX 20
static bool avSyncWanted = true;   /* 設定 */
static atomic_bool avBluetooth = false; /* アプリが知らせる：今の出力は Bluetooth */
static atomic_int avDelayFrames = 0;
static color_t* avRing[AV_MAX];
static int avPos = 0;
static int avFilled = 0;
static const color_t* avLast = NULL;

/* 今の絵を入れて、遅らせた絵を返す（新しいフレームのときだけ呼ぶ） */
static const color_t* avDelay(const color_t* src) {
	int n = atomic_load(&avDelayFrames);
	if (!avSyncWanted || n <= 0) {
		avFilled = 0;
		avLast = NULL;
		return src;
	}
	if (n >= AV_MAX) n = AV_MAX - 1;
	if (!avRing[avPos]) {
		avRing[avPos] = malloc((size_t) MAX_W * MAX_H * sizeof(color_t));
		if (!avRing[avPos]) return src;
	}
	memcpy(avRing[avPos], src, (size_t) MAX_W * MAX_H * sizeof(color_t));
	int cur = avPos;
	avPos = (avPos + 1) % AV_MAX;
	if (avFilled < AV_MAX) ++avFilled;
	if (avFilled <= n) {
		avLast = avRing[(cur - (avFilled - 1) + AV_MAX) % AV_MAX];
	} else {
		avLast = avRing[(cur - n + AV_MAX) % AV_MAX];
	}
	return avLast;
}

/* 同じ絵の描き直しのとき */
static const color_t* avCurrent(const color_t* src) {
	return avLast ? avLast : src;
}

#if defined(__ANDROID__)
/* 音が実際に耳に届くまでの時間（ミリ秒）。分からなければ -1 */
static int audioOutputLatencyMs(void) {
	int ms = -1;
	pthread_mutex_lock(&audioLock);
	if (audioStream) {
		int64_t pos = 0, t = 0;
		if (AAudioStream_getTimestamp(audioStream, CLOCK_MONOTONIC, &pos, &t) == AAUDIO_OK && t > 0) {
			int64_t written = AAudioStream_getFramesWritten(audioStream);
			int64_t now = nowNs();
			int64_t present = t + (written - pos) * 1000000000LL / SAMPLE_RATE;
			ms = (int) ((present - now) / 1000000);
		}
	}
	pthread_mutex_unlock(&audioLock);
	return ms;
}
#else
static int audioOutputLatencyMs(void) { return -1; }
#endif

/* ときどき呼ぶ：遅らせるフレーム数を決める */
static void avUpdate(int64_t period) {
	if (!avSyncWanted || !atomic_load(&avBluetooth)) {
		atomic_store(&avDelayFrames, 0);
		return;
	}
	int ms = audioOutputLatencyMs();
	if (ms < 0) return;
	/* 画面の表示にも 1〜2 フレームかかるので、その分を引く */
	int64_t extra = (int64_t) ms * 1000000LL - period * 3 / 2;
	int n = extra > 0 ? (int) ((extra + period / 2) / period) : 0;
	if (n >= AV_MAX) n = AV_MAX - 1;
	int old = atomic_load(&avDelayFrames);
	if (n != old && abs(n - old) >= 1) {
		atomic_store(&avDelayFrames, n);
		if (n > 0 && old == 0) LOGI("音の遅れ（%dms）に合わせて、絵を %d フレーム遅らせます", ms, n);
	}
}

/* ---------- MMAP（音の出力がいちばん速い出し方か） ---------- */
static void audioReportMmap(void* s) {
#if defined(__ANDROID__)
	typedef bool (*IsMmap)(void*);
	static IsMmap fn = NULL;
	static bool looked = false;
	if (!looked) {
		looked = true;
		void* lib = dlopen("libaaudio.so", RTLD_NOW);
		if (lib) fn = (IsMmap) dlsym(lib, "AAudioStream_isMMapUsed");
	}
	if (fn && s) LOGI("音声出力：MMAP %s", fn(s) ? "を使っています（いちばん遅延が短い）" : "は使えませんでした");
#else
	(void) s;
#endif
}

#endif
