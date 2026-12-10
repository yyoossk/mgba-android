/*
 * mGBA for Android - 追加機能（mgba_jni.c の最後で #include する）
 *   互換性：VBA 互換・ミラーリング・待機場所の指定・ポケットプリンター・Dolphin 連動・
 *           eリーダーの画像読み取り・音のチャンネルのミュート・音量・高音カット・
 *           スーパーゲームボーイの 2〜4 人・操作の記録と再生・メモリ / VRAM / IO の読み出し
 *   遅延  ：2 本目のエミュレーターでのランアヘッド（ボタンが変わったときだけ計算し直す）・
 *           音の速さの自動調整（DRC）・音のたまりの自動最小化・画面の切り替わりに合わせるモード・
 *           フレーム遅延・黒挿入・入力から表示までの計測
 */

#ifndef MGBA_DEV
#include <mgba/internal/gb/sio/printer.h>
#include <mgba/internal/gba/sio/dolphin.h>
#include <mgba/internal/gba/cart/ereader.h>
#endif

/* ======================================================================
 * スーパーゲームボーイの 2〜4 人（gb/io.c を少し書き換えたものを使う。CMakeLists.txt 参照）
 * ====================================================================== */
uint8_t mgbaAndroidSgbKeys[4];

JNIEXPORT void JNICALL JNI_FN(setSgbKeys)(JNIEnv* env, jclass clazz, jint player, jint k) {
	(void) env;
	(void) clazz;
	if (player >= 1 && player <= 3) {
		mgbaAndroidSgbKeys[player] = (uint8_t) k;
	}
}

/* mGBA の eリーダー読み取りが使う縮小処理（本来は FFmpeg）。明るさ（1 画素 1 バイト）を面積平均で縮める */
void FFmpegScale(const void* input, int iwidth, int iheight, unsigned istride, void* output, int owidth, int oheight, unsigned ostride, enum mColorFormat format, int quality);
void FFmpegScale(const void* input, int iwidth, int iheight, unsigned istride, void* output, int owidth, int oheight, unsigned ostride, enum mColorFormat format, int quality) {
	(void) format;
	(void) quality;
	const uint8_t* in = input;
	uint8_t* out = output;
	for (int y = 0; y < oheight; ++y) {
		int y0 = y * iheight / oheight;
		int y1 = (y + 1) * iheight / oheight;
		if (y1 <= y0) y1 = y0 + 1;
		for (int x = 0; x < owidth; ++x) {
			int x0 = x * iwidth / owidth;
			int x1 = (x + 1) * iwidth / owidth;
			if (x1 <= x0) x1 = x0 + 1;
			unsigned sum = 0, n = 0;
			for (int yy = y0; yy < y1 && yy < iheight; ++yy) {
				for (int xx = x0; xx < x1 && xx < iwidth; ++xx) {
					sum += in[(size_t) yy * istride + (size_t) xx];
					++n;
				}
			}
			out[(size_t) y * ostride + (size_t) x] = (uint8_t) (n ? sum / n : 0);
		}
	}
}

/* ======================================================================
 * 音の後処理：音量・高音カット
 * ====================================================================== */
static int audioGainPercent = 100; /* 0〜400 */
static int lowPassLevel = 0;       /* 0 = なし、1 = 弱、2 = 強 */
static float lpL = 0.f, lpR = 0.f;

/* 録画用：出した音を写しておく（録画しているときだけ） */
#define CAPTURE_FRAMES 65536
static int16_t captureBuf[CAPTURE_FRAMES * 2];
static atomic_uint captureHead = 0, captureTail = 0;
static atomic_bool captureOn = false;

static void audioCapture(const int16_t* s, unsigned frames) {
	unsigned head = atomic_load(&captureHead);
	unsigned tail = atomic_load(&captureTail);
	for (unsigned i = 0; i < frames; ++i) {
		if (head - tail >= CAPTURE_FRAMES) {
			break; /* 読まれていない：あふれた分は捨てる */
		}
		unsigned p = head % CAPTURE_FRAMES;
		captureBuf[p * 2] = s[i * 2];
		captureBuf[p * 2 + 1] = s[i * 2 + 1];
		++head;
	}
	atomic_store(&captureHead, head);
}

JNIEXPORT void JNICALL JNI_FN(setAudioCapture)(JNIEnv* env, jclass clazz, jboolean on) {
	(void) env;
	(void) clazz;
	atomic_store(&captureTail, atomic_load(&captureHead));
	atomic_store(&captureOn, on);
}

/* 写しておいた音を読む（ステレオ 48kHz。戻り値は読んだフレーム数） */
JNIEXPORT jint JNICALL JNI_FN(readAudioCapture)(JNIEnv* env, jclass clazz, jshortArray out) {
	(void) clazz;
	jsize len = (*env)->GetArrayLength(env, out) / 2;
	unsigned head = atomic_load(&captureHead);
	unsigned tail = atomic_load(&captureTail);
	unsigned n = head - tail;
	if (n > (unsigned) len) {
		n = (unsigned) len;
	}
	jshort* dst = (*env)->GetShortArrayElements(env, out, NULL);
	for (unsigned i = 0; i < n; ++i) {
		unsigned p = (tail + i) % CAPTURE_FRAMES;
		dst[i * 2] = captureBuf[p * 2];
		dst[i * 2 + 1] = captureBuf[p * 2 + 1];
	}
	(*env)->ReleaseShortArrayElements(env, out, dst, 0);
	atomic_store(&captureTail, tail + n);
	return (jint) n;
}

static void audioPostProcessFx(int16_t* s, unsigned frames);
/* 直流を切る（GB の音は直流が乗っていて、鳴り始め・止まりに「プツ」と鳴る。約 10Hz より下を切る） */
static float dcPrevInL = 0, dcPrevInR = 0, dcOutL = 0, dcOutR = 0;
static void audioDcCut(int16_t* s, unsigned frames) {
	if (!atomic_load(&dcCutOn)) return;
	/* 48kHz で約 10Hz。ゲームボーイは約 50Hz（v1.11.3）：本物の GB・GBC は出力にコンデンサーがあり、低すぎる音（5〜15Hz の揺れ）は出ない。
	 * mGBA 0.10 の GB の音にはこの揺れが大きく残っていて（手元の試験で全体の約 2 割）、スピーカーではボコボコ・ノイズのように聞こえていた。
	 * 新しい mGBA（開発版）と同じくらい（約 1.5%）まで減る */
	const float r = (core && core->platform(core) == mPLATFORM_GB) ? 0.9935f : 0.9987f;
	/* v1.5.6：ゲームボーイの音は直流の分だけ片側に寄っていて、直流を切ると、音が鳴り始めた瞬間などに波が
	 * はみ出して、いきなり切られていた（ブチブチ・ビリビリの元）。少し小さくしてゆとりを作り、はみ出す分は
	 * なめらかに抑える */
	const float head = 1.f; /* 音量はコアの側で下げた（v1.7.1） */
	for (unsigned i = 0; i < frames; ++i) {
		float l = s[i * 2], rr = s[i * 2 + 1];
		dcOutL = l - dcPrevInL + r * dcOutL;
		dcOutR = rr - dcPrevInR + r * dcOutR;
		dcPrevInL = l;
		dcPrevInR = rr;
		s[i * 2] = afxClip(dcOutL * head);
		s[i * 2 + 1] = afxClip(dcOutR * head);
	}
}

static void audioPostProcess(int16_t* s, unsigned frames) {
	audioDcCut(s, frames);
	/* 第31弾：HuC3 のブザー */
	int left = atomic_load(&huc3BeepLeft);
	if (left > 0) {
		static const float freq[4] = { 2093.f, 2637.f, 3136.f, 4186.f };
		static float phase = 0;
		float step = freq[atomic_load(&huc3BeepTone) & 3] / (float) SAMPLE_RATE;
		unsigned n = frames < (unsigned) left ? frames : (unsigned) left;
		for (unsigned i = 0; i < n; ++i) {
			phase += step;
			if (phase >= 1.f) phase -= 1.f;
			int v = phase < 0.5f ? 5000 : -5000;
			for (int c = 0; c < 2; ++c) {
				int x = s[i * 2 + c] + v;
				s[i * 2 + c] = (int16_t) (x > 32767 ? 32767 : x < -32768 ? -32768 : x);
			}
		}
		atomic_fetch_sub(&huc3BeepLeft, (int) n);
	}
	afxProcess(s, frames); /* ステレオ・低音・広がり・音量そろえ */
	afxSeam(s, frames);    /* ロールバックで巻き戻した直後のつなぎ目 */
	audioPostProcessFx(s, frames);
	if (atomic_load(&captureOn)) {
		audioCapture(s, frames);
	}
}

static void audioPostProcessFx(int16_t* s, unsigned frames) {
	/* 第31弾：音量を変えたときは、約 10ms かけてなめらかに変える（いきなり変えると「ジジッ」と鳴る） */
	static float gCur = 1.f;
	float gWant = (float) audioGainPercent / 100.f;
	if (!atomic_load(&volumeRamp)) gCur = gWant;
	if (audioGainPercent == 100 && lowPassLevel == 0 && fabsf(gCur - 1.f) < 0.0005f) {
		gCur = 1.f;
		return;
	}
	float a = lowPassLevel == 2 ? 0.35f : lowPassLevel == 1 ? 0.6f : 1.f;
	float gStep = 1.f - expf(-1.f / ((float) SAMPLE_RATE * 0.01f));
	for (unsigned i = 0; i < frames; ++i) {
		gCur += gStep * (gWant - gCur);
		float g = gCur;
		float l = s[i * 2] * g;
		float r = s[i * 2 + 1] * g;
		lpL += a * (l - lpL);
		lpR += a * (r - lpR);
		l = afxSoft(lpL); /* 第29弾：大きすぎる音はなめらかに抑える */
		r = afxSoft(lpR);
		if (l > 32767.f) l = 32767.f;
		if (l < -32768.f) l = -32768.f;
		if (r > 32767.f) r = 32767.f;
		if (r < -32768.f) r = -32768.f;
		s[i * 2] = (int16_t) l;
		s[i * 2 + 1] = (int16_t) r;
	}
}

JNIEXPORT void JNICALL JNI_FN(setAudioChannelEnabled)(JNIEnv* env, jclass clazz, jint channel, jboolean enable) {
	(void) env;
	(void) clazz;
	pthread_mutex_lock(&coreLock);
	if (core && core->enableAudioChannel) {
		core->enableAudioChannel(core, (size_t) channel, enable);
		if (atomic_load(&volumeRamp)) afxSeamPending = true; /* 第31弾：入・切の段差を短くなめらかにつなぐ */
	}
	pthread_mutex_unlock(&coreLock);
}

JNIEXPORT void JNICALL JNI_FN(setAudioFilter)(JNIEnv* env, jclass clazz, jint gainPercent, jint lowPass) {
	(void) env;
	(void) clazz;
	audioGainPercent = gainPercent < 0 ? 0 : gainPercent > 400 ? 400 : gainPercent;
	lowPassLevel = lowPass;
}

/* ======================================================================
 * 音の速さの自動調整（DRC）と、音のたまりの自動最小化
 *   DRC：画面に合わせて進めるモードのとき、音のたまりが目標より多ければ少しだけ速く、
 *        少なければ少しだけ遅く音を作る（最大 ±0.5%、耳では分からない）。
 *   自動最小化：音が途切れたら少し増やし、しばらく途切れなければ少し減らす。
 * ====================================================================== */
static bool drcEnabled = false;
static bool drcGentle = false;
static bool audioAutoTune = false;
static int audioAutoMin = 1200; /* 自動で減らすときの下限（約 25ms） */
static unsigned lastUnderruns = 0;
static int stableFrames = 0;
static double drcRatio = 1.0;

/* 第28弾：音の出口の本当の速さを測る（AAudio の getTimestamp）。
 *   端末の音の時計は 48000Hz ちょうどではなく、少しだけずれていることが多い（±0.1% くらい）。
 *   たまりだけを見て合わせると、ずれの分だけいつも少し足りない／多い状態になり、ゆれて途切れやすい。
 *   本当の速さをかけてから、たまりで細かく合わせる。 */
static double drcClock = 1.0;             /* 本当の速さ ÷ 48000（ならした値） */
static int64_t drcTsPos0 = -1, drcTsTime0 = 0, drcTsLast = 0;

static void drcClockUpdate(void) {
#if defined(__ANDROID__)
	/* v1.16.11：RA 方式（ゲームボーイ）でも測る。ゲーム側の設定では drcClock=0 にしてあるが、
	 *   それは「RetroArch はしていない」という理由だった。実際は RetroArch も出力の本当の速さを測って
	 *   リサンプラ比に少しずつ反映している（sink rate estimate：消費と供給を比べて ppm 単位で直す）。
	 *   測らないと、端末の時計のずれ（±0.1% 級）の分だけ作る速さがずれ続け、ペーシングの余裕を食い潰す */
	if (!atomic_load(&drcClockWanted) && !atomic_load(&audioRaMode)) {
		drcClock = 1.0;
		drcTsPos0 = -1;
		return;
	}
	int64_t now = nowNs();
	if (now - drcTsLast < 500000000LL) return; /* 0.5 秒ごと */
	drcTsLast = now;
	int64_t pos = 0, t = 0;
	bool ok = false;
	pthread_mutex_lock(&audioLock);
	if (audioStream) ok = AAudioStream_getTimestamp(audioStream, CLOCK_MONOTONIC, &pos, &t) == AAUDIO_OK && t > 0;
	pthread_mutex_unlock(&audioLock);
	if (!ok) return;
	if (drcTsPos0 < 0 || pos < drcTsPos0 || t <= drcTsTime0) {
		drcTsPos0 = pos;
		drcTsTime0 = t;
		return;
	}
	int64_t dt = t - drcTsTime0;
	if (dt < 4000000000LL) return; /* 4 秒以上あけて測る（細かいゆれを消す） */
	double rate = (double) (pos - drcTsPos0) * 1e9 / (double) dt / (double) SAMPLE_RATE;
	drcTsPos0 = pos;
	drcTsTime0 = t;
	if (rate < 0.995 || rate > 1.005) return; /* 途切れ・止まりのあいだは使わない */
	drcClock = drcClock * 0.7 + rate * 0.3;
#endif
}

static void drcUpdate(void) {
	if (atomic_load(&audioRaMode) && drcGentle) {
		/* drcGentle = drcAlways で入った場合だけ true（画面同期・明示の DRC 設定があるときは false で、従来どおり使う） */
		/* v1.16.10：RA 方式（ゲームボーイ・音に合わせて進める）では、音の作る速さを固定する。
		 *   RetroArch の DRC は「ドライバのバッファの空き（半分が目標）」を見てフロントエンドのリサンプラ比を
		 *   その場で変える仕組みで、コアの進みを止める役はドライバへの書き込み待ちが担っている。
		 *   このアプリでは、たまりが目標を超えたらエミュレーションを待たせるペーシングが既にその役をしていて、
		 *   たまりは常に目標のすぐ上に張り付く。そのため占有率ベースの DRC（±0.3%）の誤差信号は常にほぼ同じ値に
		 *   潰れ、速さを直す役には立たず、blip の比だけがゆっくり揺れる（音程の揺れと、作る量の周期的な増減）だけになる。
		 *   ゲーム側の設定でも「速さを変える仕組みは止める」意図で drcClock は止めてあったが、こちらが残っていた。
		 *   画面に合わせて進める設定のときは従来どおり DRC を使う
		 * v1.16.11：ただし「出口の本当の速さ（drcClock）」だけは RA 方式でも使う。占有率ベースの項は
		 *   上の理由で使わないが、時計のずれは占有率とは独立に測れる量で、RetroArch も sink rate estimate として
		 *   別に測って比に反映している。ずれたまま（±0.1% 級）だと、速い端末では 1 分ほどで数十ms 分の
		 *   余裕を食い潰し、少しの遅れがそのまま途切れになる。反映は測った値そのまま（±0.5% で頭打ち）で、
		 *   4 秒以上の窓でならしてあるので音程は揺れない */
		drcClockUpdate();
		double want = drcClock;
		if (want > 1.005) want = 1.005;
		if (want < 0.995) want = 0.995;
		if (want - drcRatio > 0.00002 || drcRatio - want > 0.00002) {
			drcRatio = want;
#ifndef MGBA_DEV
			blip_set_rates(core->getAudioChannel(core, 0), core->frequency(core), afxSourceRate() * drcRatio);
			blip_set_rates(core->getAudioChannel(core, 1), core->frequency(core), afxSourceRate() * drcRatio);
#else
			mAudioResamplerSetDestination(&resampler, &resampled, (unsigned) (afxSourceRate() * drcRatio));
#endif
		}
		return;
	}
	if (!drcEnabled) {
		return;
	}
	drcClockUpdate();
	double fill = (double) ringAvail();
#if defined(__ANDROID__)
	/* 第29弾：出力側にまだ残っている音（書いた量 − 読まれた量）が、いつもより多い・少ない分も足して見る */
	if (atomic_load(&drcOutputWanted)) {
		pthread_mutex_lock(&audioLock);
		if (audioStream && !oboeNow) {
			int64_t backlog = AAudioStream_getFramesWritten(audioStream) - AAudioStream_getFramesRead(audioStream);
			int32_t bufSize = AAudioStream_getBufferSizeInFrames(audioStream);
			if (backlog >= 0 && backlog < 48000 && bufSize > 0) {
				static double avgDev = 0;
				double dev = (double) (backlog - bufSize);
				avgDev = avgDev * 0.8 + dev * 0.2;
				fill += avgDev;
			}
		}
		pthread_mutex_unlock(&audioLock);
	}
#endif
	double target = (double) audioSyncFrames;
	double err = (target - fill) / target; /* たまりが少ない → 正（多めに作る） */
	if (err > 1) err = 1;
	if (err < -1) err = -1;
	/* v1.5.2：音の高さがゆれて「実機と違う」に聞こえていたので、変える幅を ±0.5% までにし、ゆっくり合わせる */
	/* 画面に合わせて進めるとき（60Hz の画面と 59.73fps の差が約 0.45%）は ±1% まで、そうでなければ ±0.3%。
	 * 合わせる速さはゆっくりのまま（音の高さがゆれないように） */
	double want = drcClock * (1.0 + err * (drcGentle ? 0.003 : 0.01)); /* 本当の速さ × たまりの調整 */ /* 最大 ±1%（60Hz より少し速い画面でも追いつけるように）。いつも使うときは ±0.3% */
	drcRatio = drcRatio * 0.99 + want * 0.01;
#ifndef MGBA_DEV
	blip_set_rates(core->getAudioChannel(core, 0), core->frequency(core), afxSourceRate() * drcRatio);
	blip_set_rates(core->getAudioChannel(core, 1), core->frequency(core), afxSourceRate() * drcRatio);
#else
	mAudioResamplerSetDestination(&resampler, &resampled, (unsigned) (afxSourceRate() * drcRatio));
#endif
}

static int audioAutoFloor = 1920;      /* v1.11.12：25ms → 40ms（少ない量から始めて途切れ（プツ）を重ねていた）。 これより下げない（途切れた量 + ゆとり。途切れるたびに上がる） */
static unsigned audioMinFill = 0xFFFFFFFFu; /* この 10 秒で、フレームを作る直前にたまっていた量のいちばん少ないとき */

/* 外部ディスプレイ（HDMI・ミラー）の表示が遅れるとき、音もその分遅らせて合わせる（第26弾）
 *   画面に出た時刻から測った「出してから映るまで」が長いぶん、音のたまりを増やす（最大 200ms） */
static atomic_bool extDisplayAv = false;
static int extAvExtra = 0; /* 今足している量（フレーム） */

static void extAvUpdate(void) {
	int want = 0;
	if (atomic_load(&extDisplayAv)) {
		int64_t lat = atomic_load(&presentLatencyNs);
		if (lat > 40000000LL) {
			int64_t ms = (lat - 20000000LL) / 1000000LL;
			if (ms > 200) ms = 200;
			want = (int) (ms * 48);
		}
	}
	if (want == extAvExtra) return;
	/* 音のたまりの下限と目標を、増やした分だけ動かす */
	audioAutoFloor += want - extAvExtra;
	if (audioAutoFloor < 1200) audioAutoFloor = 1200;
	audioSyncFrames += want - extAvExtra;
	if (audioSyncFrames < 600) audioSyncFrames = 600;
	if (audioSyncFrames > 13000) audioSyncFrames = 13000;
	audioPrefillFrames = audioSyncFrames * 2 / 3;
	if (want != 0 || extAvExtra != 0) LOGI("外部ディスプレイの遅れに合わせて、音を %d ms 遅らせます", want / 48);
	extAvExtra = want;
}

static int audioAutoFloorNow(void) {
	return audioAutoFloor;
}

/* ======================================================================
 * 第27弾：音が途切れやすい「とき」を見つけて、その間だけ音を多めにためる
 *   ・バッテリーセーバー中（Android の設定）
 *   ・画面を録画しているとき（Android 15 で分かる）
 *   ・通信プレイで相手を待つことがあるとき
 *   ・CPU に余裕がないとき（Android 16 の CPU の余裕・計算時間）
 *   ・前に重くなった場面に入ったとき（場面を覚える）
 * ====================================================================== */
enum { AC_POWER_SAVE = 0, AC_SCREEN_REC = 1, AC_CPU_LOW = 2, AC_COUNT = 3 };
static atomic_bool audioCond[AC_COUNT];
static int audioExtraNow = 0;        /* 今足している量（フレーム） */
static int64_t netWaitSeenAt = 0;    /* 通信で待った最後の時刻 */
static int64_t netWaitLastTotal = 0;
static int emuUsAvg = 0;             /* 計算時間のならし（マイクロ秒） */
static atomic_int audioExtraReason = 0; /* 足している理由（ビット。表示・テスト用） */

/* 重い場面：場面の印（画面の設定など）を覚え、同じ印が出たら前もってためる */
#define HEAVY_MAX 128
static uint32_t heavyKeys[HEAVY_MAX];
static int heavyCount = 0;
static uint32_t heavyRecent[32];      /* 直近のフレームの印 */
static int heavyRecentPos = 0;
static int heavyBoostLeft = 0;        /* 前もってためている残りフレーム */
static atomic_int heavyHits = 0;

static uint32_t sceneKey(void) {
	if (!core) return 0;
	uint32_t k = 2166136261u;
#define HK(v) do { k ^= (uint32_t) (v); k *= 16777619u; } while (0)
	if (core->platform(core) == mPLATFORM_GBA) {
		HK(core->busRead16(core, 0x04000000)); /* DISPCNT：BG の方式・出しているもの */
		HK(core->busRead16(core, 0x04000050)); /* BLDCNT：半透明 */
		HK(core->busRead16(core, 0x04000048)); /* WININ */
	} else {
		struct GB* gb = core->board;
		HK(core->busRead8(core, 0xFF40)); /* LCDC */
		HK(gb->memory.currentBank);
	}
#undef HK
	return k ? k : 1;
}

static bool heavyKnown(uint32_t key) {
	for (int i = 0; i < heavyCount; ++i) if (heavyKeys[i] == key) return true;
	return false;
}

static void heavyRemember(uint32_t key) {
	if (!key || heavyKnown(key)) return;
	if (heavyCount < HEAVY_MAX) heavyKeys[heavyCount++] = key;
	else { memmove(heavyKeys, heavyKeys + 1, sizeof(heavyKeys[0]) * (HEAVY_MAX - 1)); heavyKeys[HEAVY_MAX - 1] = key; }
}

/* 毎フレーム：場面の印を覚え、重かったら少し前までの印を「重い場面」に入れる */
static void heavyFrame(bool heavyNow) {
	if (!audioHeavyLearn) return;
	uint32_t key = sceneKey();
	heavyRecent[heavyRecentPos] = key;
	heavyRecentPos = (heavyRecentPos + 1) & 31;
	if (heavyNow) {
		/* 重くなる 0.1〜0.5 秒前の場面を覚える（同じ場面に入ったら前もってためる） */
		for (int i = 6; i < 30; i += 6) heavyRemember(heavyRecent[(heavyRecentPos - i + 64) & 31]);
		heavyRemember(key);
	}
	if (key && heavyKnown(key)) {
		if (heavyBoostLeft == 0) atomic_fetch_add(&heavyHits, 1);
		heavyBoostLeft = 180; /* 3 秒 */
	} else if (heavyBoostLeft > 0) {
		--heavyBoostLeft;
	}
}

static void audioExtraUpdate(void) {
	int want = 0, why = 0;
	if (audioExtrasOn) {
		if (atomic_load(&powerSaveOn)) { want += 960; why |= 1; }
		if (atomic_load(&audioCond[AC_SCREEN_REC])) { want += 960; why |= 2; }
		int64_t now = nowNs();
		int64_t wt = atomic_load(&netWaitTotalNs);
		if (wt - netWaitLastTotal > 2000000LL) netWaitSeenAt = now; /* この 1 秒で 2ms 以上待った */
		netWaitLastTotal = wt;
		if (netActive && netWaitSeenAt && now - netWaitSeenAt < 10000000000LL) { want += 1440; why |= 4; }
		if (atomic_load(&audioCond[AC_CPU_LOW]) || emuUsAvg > 13000) { want += 960; why |= 8; }
		if (heavyBoostLeft > 0) { want += 1440; why |= 16; }
	}
	if (want > 3840) want = 3840;
	atomic_store(&audioExtraReason, why);
	if (want == audioExtraNow) return;
	audioAutoFloor += want - audioExtraNow;
	if (audioAutoFloor < 1200) audioAutoFloor = 1200;
	audioSyncFrames += want - audioExtraNow;
	if (audioSyncFrames < 600) audioSyncFrames = 600;
	if (audioSyncFrames > 13000) audioSyncFrames = 13000;
	audioPrefillFrames = audioSyncFrames * 2 / 3;
	LOGI("音のたまりを %+d ms（理由 %x）", (want - audioExtraNow) / 48, why);
	audioExtraNow = want;
}

static void audioExtrasReset(void) {
	audioExtraNow = 0;
	netWaitSeenAt = 0;
	netWaitLastTotal = atomic_load(&netWaitTotalNs);
	emuUsAvg = 0;
	heavyCount = 0;
	heavyRecentPos = 0;
	memset(heavyRecent, 0, sizeof(heavyRecent));
	heavyBoostLeft = 0;
	audioExtrasOn = true;
	audioHeavyLearn = true;
	atomic_store(&audioExtraReason, 0);
}

/* 重い場面の印を、文字にして返す・読み込む（ゲームごとに覚えておく） */
static void heavyKeysToString(char* out, size_t n) {
	size_t pos = 0;
	out[0] = 0;
	for (int i = 0; i < heavyCount && pos + 10 < n; ++i) pos += (size_t) snprintf(out + pos, n - pos, "%s%08x", i ? "," : "", heavyKeys[i]);
}

static void heavyKeysFromString(const char* s) {
	heavyCount = 0;
	while (s && *s && heavyCount < HEAVY_MAX) {
		char* end = NULL;
		unsigned long v = strtoul(s, &end, 16);
		if (end == s) break;
		if (v) heavyKeys[heavyCount++] = (uint32_t) v;
		s = *end == ',' ? end + 1 : end;
	}
}

/* 途切れの原因を数える（第26弾）：0 = 計算が間に合わない、1 = 音の出力（端末）、2 = 切り替え（早送り・スローなど）、3 = そのほか（GC・温度・ほかのアプリ） */
static atomic_int underrunCause[5];
static atomic_int gcCountNow = 0;      /* Kotlin から：Java のゴミ集め（GC）の回数 */
static atomic_llong gcChangedAt = 0;   /* GC の回数が増えた時刻 */
static unsigned ucLastClear = 0;
static int32_t ucLastXruns = 0;

static void underrunClassify(void) {
	int cause = 3;
	unsigned cc = atomic_load(&clearCount);
	if (atomic_load(&statEmuUs) > 15000) cause = 0;
	else if (atomic_load(&audioXrunTotal) != ucLastXruns) cause = 1;
	else if (cc != ucLastClear) cause = 2;
	if (cause == 3 && nowNs() - atomic_load(&gcChangedAt) < 1500000000LL) cause = 4; /* 直前に GC があった */
	ucLastXruns = atomic_load(&audioXrunTotal);
	ucLastClear = cc;
	atomic_fetch_add(&underrunCause[cause], 1);
	static const char* names[5] = { "計算が間に合わない", "音の出力（端末）", "切り替え（早送り・スローなど）", "そのほか（温度・ほかのアプリ）", "Java のゴミ集め（GC）" };
	LOGI("音が途切れました（原因：%s）", names[cause]);
}

/* 起動した直後の数秒は、音を多めにためておく（読み込みで重い時期の途切れを防ぐ） */
static int startBoostLeft = 0;
static int startBoostAmount = 0;

/* 少しのあいだ音を多めにためる（ステートセーブなど、重い仕事の前に） */
static void audioTempBoost(int amount, int frames) {
	if (startBoostAmount) return; /* もう増やしている */
	startBoostAmount = amount;
	startBoostLeft = frames;
	audioSyncFrames += amount;
	audioPrefillFrames = audioSyncFrames * 2 / 3;
}

static void audioAutoTuneUpdate(void) {
	static int extTick = 0;
	{
		int us = atomic_load(&statEmuUs);
		emuUsAvg = emuUsAvg ? (emuUsAvg * 15 + us) / 16 : us;
		heavyFrame(us > 14000);
	}
	if (++extTick >= 60) {
		extTick = 0;
		extAvUpdate();
		audioExtraUpdate();
	} else if (heavyBoostLeft == 180 && audioExtraNow < 1440) {
		audioExtraUpdate(); /* 重い場面に入った：すぐためる */
	}
	if (startBoostLeft > 0 && --startBoostLeft == 0 && startBoostAmount) {
		audioSyncFrames -= startBoostAmount;
		if (audioSyncFrames < audioAutoFloor) audioSyncFrames = audioAutoFloor;
		audioPrefillFrames = audioSyncFrames * 2 / 3;
		startBoostAmount = 0;
	}
	unsigned u = atomic_load(&underruns);
	unsigned fill = ringAvail();
	if (fill < audioMinFill) audioMinFill = fill;
	if (u != lastUnderruns) {
		underrunClassify();
		if (audioHeavyLearn) heavyFrame(true); /* 途切れた場面も「重い場面」として覚える */
		/* 途切れた：すぐに 10ms 増やし、この量より下には二度と下げない（下げては途切れる、のくり返しを防ぐ） */
		lastUnderruns = u;
		stableFrames = 0;
		audioMinFill = 0xFFFFFFFFu;
		if (audioSyncFrames + 480 > audioAutoFloor) audioAutoFloor = audioSyncFrames + 480;
		int cap = minSyncAbsFrames > 4800 ? minSyncAbsFrames + 2400 : 4800; /* ゲームボーイ（128ms〜）はもっと増やせる */
		if (audioAutoFloor > cap) audioAutoFloor = cap;
		if (audioSyncFrames < cap) {
			audioSyncFrames += 480;
			if (audioSyncFrames < audioAutoFloor) audioSyncFrames = audioAutoFloor;
			audioPrefillFrames = audioSyncFrames * 2 / 3;
		}
		return;
	}
	/* v1.16.11：診断ログ（android.audioDiag=1 のときだけ。既定オフ）。
	 *   途切れの内訳を 5 秒ごとに 1 行出す：アプリ側の不足（underruns）か、端末側の枯れ（xruns）か、
	 *   コールバックの最大の遅れ（cbGap）か、時計のずれ（drcClock）かを実機で切り分けるため */
	if (atomic_load(&audioDiag)) {
		static int diagTick = 0;
		if (fill < diagMinFill) diagMinFill = fill; /* v1.16.13：この 5 秒でたまりがいちばん少なかったとき */
		if (++diagTick >= 300) {
			diagTick = 0;
			unsigned diagU = atomic_load(&underruns);
			int diagX = atomic_load(&audioXrunTotal);
			unsigned diagFill = ringAvail();
			int diagOutBuf = (int) outBufferSize();
			LOGI("音の診断：不足 %u 回・端末の枯れ %d 回・たまり %u・出力バッファ %d・出口の速さ %.5f・コールバック最大間隔 %dms",
			     diagU, diagX, diagFill, diagOutBuf, drcClock, diagCbMaxGapMs);
			/* v1.16.13：同じ集計を記録フォルダの audio_diag.txt にも書く（PC が無くても読めるように）。
			 *   開いたときの記録がまだ無ければ（診断を有効にしたのが開いた後だった場合）、現在値で補う */
			if (!diagOpenLogged && outOpen()) diagLogOpen();
			diagFileWrite("音の診断［%lld秒］：不足 %u 回・端末の枯れ %d 回・たまり %u（この5秒の最小 %u）・出力バッファ %d・出口の速さ %.5f（%+.0f ppm）・コールバック最大間隔 %dms\n",
			              diagElapsedSec(), diagU, diagX, diagFill,
			              diagMinFill == 0xFFFFFFFFu ? diagFill : diagMinFill, diagOutBuf, drcClock,
			              (drcClock - 1.0) * 1000000.0, diagCbMaxGapMs);
			diagCbMaxGapMs = 0;
			diagMinFill = 0xFFFFFFFFu;
		}
	}
	if (!audioAutoTune) {
		return; /* 自動調整がオフ：増やすだけ（上）。減らさない */
	}
	if (++stableFrames > 600) {
		/* 10 秒途切れず、そのあいだずっと十分たまっていたときだけ、少し減らす（下限より下げない） */
		int floor = audioAutoFloor > audioAutoMin ? audioAutoFloor : audioAutoMin;
		if (audioMinFill > 960 && audioSyncFrames - 120 >= floor) {
			audioSyncFrames -= 120;
			audioPrefillFrames = audioSyncFrames * 2 / 3;
		}
		stableFrames = 0;
		audioMinFill = 0xFFFFFFFFu;
	}
}

/* ======================================================================
 * 操作の記録と再生（不具合の再現用）
 *   記録：開始時にステートセーブし、以後のフレームごとのボタンを残す
 *   再生：そのステートを読み、記録したボタンを順に入れる
 * ====================================================================== */
static uint16_t* movieKeys = NULL;
static size_t movieLen = 0, movieCap = 0, moviePos = 0;
static atomic_int movieMode = 0; /* 0 = なし、1 = 記録中、2 = 再生中 */

/* 入力から表示までの計測 */
static atomic_llong inputChangedAt = 0;
static atomic_bool inputPending = false;
static atomic_int statInputMs10 = 0;
static unsigned lastKeysSeen = 0;

static unsigned inputHookKeys(unsigned k) {
	int mode = atomic_load(&movieMode);
	if (mode == 1) {
		if (movieLen == movieCap) {
			movieCap = movieCap ? movieCap * 2 : 4096;
			movieKeys = realloc(movieKeys, movieCap * sizeof(uint16_t));
		}
		movieKeys[movieLen++] = (uint16_t) k;
	} else if (mode == 2) {
		if (moviePos < movieLen) {
			k = movieKeys[moviePos++];
		} else {
			atomic_store(&movieMode, 0);
			LOGI("操作の再生が終わりました");
		}
	}
	if (k != lastKeysSeen) {
		lastKeysSeen = k;
	}
	return k;
}

/* このフレームの絵を画面に出したとき（入力から表示までを計る） */
static void inputHookPresented(void) {
	if (atomic_exchange(&inputPending, false)) {
		int64_t dt = nowNs() - atomic_load(&inputChangedAt);
		if (dt > 0 && dt < 1000000000LL) {
			atomic_store(&statInputMs10, (int) (dt / 100000));
		}
	}
}

JNIEXPORT jboolean JNICALL JNI_FN(startRecording)(JNIEnv* env, jclass clazz, jstring jState) {
	(void) clazz;
	char* path = dupString(env, jState);
	bool ok = false;
	pthread_mutex_lock(&coreLock);
	if (core && path) {
		struct VFile* vf = VFileOpen(path, O_CREAT | O_TRUNC | O_RDWR);
		if (vf) {
			ok = mCoreSaveStateNamed(core, vf, SAVESTATE_RTC | SAVESTATE_SAVEDATA);
			vf->close(vf);
		}
		movieLen = 0;
		moviePos = 0;
		if (ok) {
			atomic_store(&movieMode, 1);
		}
	}
	pthread_mutex_unlock(&coreLock);
	free(path);
	return ok;
}

JNIEXPORT jboolean JNICALL JNI_FN(stopRecording)(JNIEnv* env, jclass clazz, jstring jKeys) {
	(void) clazz;
	char* path = dupString(env, jKeys);
	bool ok = false;
	pthread_mutex_lock(&coreLock);
	if (atomic_load(&movieMode) == 1 && path) {
		FILE* f = fopen(path, "wb");
		if (f) {
			uint32_t n = (uint32_t) movieLen;
			fwrite("MGBAKEYS", 1, 8, f);
			fwrite(&n, sizeof(n), 1, f);
			fwrite(movieKeys, sizeof(uint16_t), movieLen, f);
			fclose(f);
			ok = true;
		}
	}
	atomic_store(&movieMode, 0);
	pthread_mutex_unlock(&coreLock);
	free(path);
	return ok;
}

JNIEXPORT jboolean JNICALL JNI_FN(startPlayback)(JNIEnv* env, jclass clazz, jstring jState, jstring jKeys) {
	(void) clazz;
	char* statePath = dupString(env, jState);
	char* keysPath = dupString(env, jKeys);
	bool ok = false;
	pthread_mutex_lock(&coreLock);
	FILE* f = keysPath ? fopen(keysPath, "rb") : NULL;
	if (core && f) {
		char magic[8];
		uint32_t n = 0;
		if (fread(magic, 1, 8, f) == 8 && !memcmp(magic, "MGBAKEYS", 8) && fread(&n, sizeof(n), 1, f) == 1) {
			free(movieKeys);
			movieKeys = malloc((n ? n : 1) * sizeof(uint16_t));
			movieCap = n;
			movieLen = fread(movieKeys, sizeof(uint16_t), n, f);
			moviePos = 0;
			struct VFile* vf = VFileOpen(statePath, O_RDONLY);
			if (vf) {
				ok = mCoreLoadStateNamed(core, vf, SAVESTATE_RTC | SAVESTATE_SAVEDATA);
				vf->close(vf);
			}
			if (ok) {
				atomic_store(&movieMode, 2);
			}
		}
	}
	if (f) {
		fclose(f);
	}
	pthread_mutex_unlock(&coreLock);
	ringClear();
	free(statePath);
	free(keysPath);
	return ok;
}

/* 0 = なし、1 = 記録中、2 = 再生中 */
JNIEXPORT jint JNICALL JNI_FN(getMovieMode)(JNIEnv* env, jclass clazz) {
	(void) env;
	(void) clazz;
	return atomic_load(&movieMode);
}

/* ======================================================================
 * メモリ・VRAM・パレット・IO の読み出し（ビューア用）
 * ====================================================================== */
JNIEXPORT jbyteArray JNICALL JNI_FN(readMemory)(JNIEnv* env, jclass clazz, jlong address, jint size) {
	(void) clazz;
	if (size <= 0 || size > 0x40000) {
		return NULL;
	}
	uint8_t* buf = malloc((size_t) size);
	pthread_mutex_lock(&coreLock);
	if (core) {
		if (core->platform(core) == mPLATFORM_GBA && (address & 1) == 0 && (size & 1) == 0) {
			/* VRAM などは 16 ビット単位で読む */
			for (jint i = 0; i < size; i += 2) {
				uint16_t v = (uint16_t) core->rawRead16(core, (uint32_t) (address + i), -1);
				buf[i] = (uint8_t) v;
				buf[i + 1] = (uint8_t) (v >> 8);
			}
		} else {
			for (jint i = 0; i < size; ++i) {
				buf[i] = (uint8_t) core->rawRead8(core, (uint32_t) (address + i), -1);
			}
		}
	}
	pthread_mutex_unlock(&coreLock);
	jbyteArray arr = (*env)->NewByteArray(env, size);
	(*env)->SetByteArrayRegion(env, arr, 0, size, (const jbyte*) buf);
	free(buf);
	return arr;
}

/* 色（パレット）を ARGB で返す。GBA は 512 色（背景 256 + スプライト 256）、GB は 64 色 */
JNIEXPORT jintArray JNICALL JNI_FN(getPalettes)(JNIEnv* env, jclass clazz) {
	(void) clazz;
	jint out[512];
	int n = 0;
	pthread_mutex_lock(&coreLock);
	if (core && core->platform(core) == mPLATFORM_GBA) {
		for (int i = 0; i < 512; ++i) {
			uint16_t c = (uint16_t) core->rawRead16(core, 0x05000000u + (uint32_t) i * 2, -1);
			out[n++] = (jint) (0xFF000000u | ((uint32_t) ((c & 0x1F) << 3) << 16) | ((uint32_t) (((c >> 5) & 0x1F) << 3) << 8) | ((uint32_t) ((c >> 10) & 0x1F) << 3));
		}
	} else if (core) {
		struct GB* gb = core->board;
		for (int i = 0; i < 64; ++i) {
			uint16_t c = gb->video.palette[i];
			out[n++] = (jint) (0xFF000000u | ((uint32_t) ((c & 0x1F) << 3) << 16) | ((uint32_t) (((c >> 5) & 0x1F) << 3) << 8) | ((uint32_t) ((c >> 10) & 0x1F) << 3));
		}
	}
	pthread_mutex_unlock(&coreLock);
	jintArray arr = (*env)->NewIntArray(env, n);
	(*env)->SetIntArrayRegion(env, arr, 0, n, out);
	return arr;
}

/* IO レジスタ（GBA: 0x04000000〜0x040003FE を 16 ビットで、GB: 0xFF00〜0xFF7F と 0xFFFF を 8 ビットで） */
JNIEXPORT jintArray JNICALL JNI_FN(getIoRegisters)(JNIEnv* env, jclass clazz) {
	(void) clazz;
	jint out[0x200];
	int n = 0;
	pthread_mutex_lock(&coreLock);
	if (core && core->platform(core) == mPLATFORM_GBA) {
		struct GBA* gba = core->board;
		for (int i = 0; i < 0x200; ++i) {
			out[n++] = gba->memory.io[i];
		}
	} else if (core) {
		struct GB* gb = core->board;
		for (int i = 0; i < 0x80; ++i) {
			out[n++] = gb->memory.io[i];
		}
		out[n++] = gb->memory.ie;
	}
	pthread_mutex_unlock(&coreLock);
	jintArray arr = (*env)->NewIntArray(env, n);
	(*env)->SetIntArrayRegion(env, arr, 0, n, out);
	return arr;
}

/* ======================================================================
 * ポケットプリンター（GB）：印刷された絵を ARGB で受け取り、アプリが PNG に保存する
 * ====================================================================== */
#ifndef MGBA_DEV
static struct GBPrinter printer;
static bool printerAttached = false;
static jint* printedPixels = NULL;
static int printedHeight = 0;
static bool printDonePending = false;
static pthread_mutex_t printLock = PTHREAD_MUTEX_INITIALIZER;

static void printerPrint(struct GBPrinter* p, int height, const uint8_t* data) {
	(void) p;
	static const uint32_t shades[4] = { 0xFFF8F8F8u, 0xFFA8A8A8u, 0xFF505050u, 0xFF000000u };
	pthread_mutex_lock(&printLock);
	int oldH = printedHeight;
	printedPixels = realloc(printedPixels, sizeof(jint) * 160 * (size_t) (oldH + height));
	for (int y = 0; y < height; ++y) {
		for (int x = 0; x < 160; x += 4) {
			uint8_t b = data[(x + y * 160) / 4];
			jint* row = &printedPixels[(oldH + y) * 160 + x];
			row[0] = (jint) shades[(b >> 6) & 3];
			row[1] = (jint) shades[(b >> 4) & 3];
			row[2] = (jint) shades[(b >> 2) & 3];
			row[3] = (jint) shades[b & 3];
		}
	}
	printedHeight = oldH + height;
	printDonePending = true;
	pthread_mutex_unlock(&printLock);
	LOGI("ポケットプリンター：%d 行を印刷", height);
}

static void printerAttach(void) {
	if (core->platform(core) != mPLATFORM_GB) {
		return;
	}
	GBPrinterCreate(&printer);
	printer.print = printerPrint;
	struct GB* gb = core->board;
	GBSIOSetDriver(&gb->sio, &printer.d);
	printerAttached = true;
	LOGI("ポケットプリンターをつなぎました");
}

/* 印刷のあと、プリンターを次の印刷を受け付けられる状態に戻す（毎フレーム呼ぶ） */
static void printerUpdate(void) {
	if (!printerAttached) {
		return;
	}
	pthread_mutex_lock(&printLock);
	bool done = printDonePending;
	printDonePending = false;
	pthread_mutex_unlock(&printLock);
	if (done) {
		GBPrinterDonePrinting(&printer);
	}
}

static void printerDetach(void) {
	if (printerAttached && core) {
		struct GB* gb = core->board;
		GBSIOSetDriver(&gb->sio, NULL);
	}
	printerAttached = false;
}

/* 印刷された絵（幅 160）。まだなければ null。受け取ったら消える */
JNIEXPORT jintArray JNICALL JNI_FN(takePrintedImage)(JNIEnv* env, jclass clazz) {
	(void) clazz;
	jintArray arr = NULL;
	pthread_mutex_lock(&printLock);
	if (printedPixels && printedHeight > 0) {
		arr = (*env)->NewIntArray(env, 160 * printedHeight);
		(*env)->SetIntArrayRegion(env, arr, 0, 160 * printedHeight, printedPixels);
		free(printedPixels);
		printedPixels = NULL;
		printedHeight = 0;
	}
	pthread_mutex_unlock(&printLock);
	return arr;
}

/* ======================================================================
 * ゲームキューブとの連動（Dolphin とつなぐ）：GBA の JOY BUS
 * ====================================================================== */
static struct GBASIODolphin dolphin;
static bool dolphinCreated = false;
static atomic_bool dolphinConnected = false;
static char dolphinHost[64];

static void* dolphinConnectMain(void* arg) {
	(void) arg;
	struct Address addr;
	memset(&addr, 0, sizeof(addr));
	addr.version = IPV4;
	struct in_addr in;
	if (inet_pton(AF_INET, dolphinHost, &in) != 1) {
		LOGE("Dolphin の IP アドレスが正しくありません: %s", dolphinHost);
		return NULL;
	}
	addr.ipv4 = ntohl(in.s_addr);
	if (GBASIODolphinConnect(&dolphin, &addr, 0, 0)) {
		pthread_mutex_lock(&coreLock);
		if (core && core->platform(core) == mPLATFORM_GBA) {
			struct GBA* gba = core->board;
			GBASIOSetDriver(&gba->sio, &dolphin.d, SIO_JOYBUS);
			atomic_store(&dolphinConnected, true);
			LOGI("Dolphin（%s）とつながりました", dolphinHost);
		}
		pthread_mutex_unlock(&coreLock);
	} else {
		LOGE("Dolphin（%s）につなげませんでした。Dolphin 側で GBA（TCP）を有効にしてください", dolphinHost);
	}
	return NULL;
}

static void dolphinStart(const char* host) {
	snprintf(dolphinHost, sizeof(dolphinHost), "%s", host);
	GBASIODolphinCreate(&dolphin);
	dolphinCreated = true;
	pthread_t t;
	if (pthread_create(&t, NULL, dolphinConnectMain, NULL) == 0) {
		pthread_detach(t);
	}
}

static void dolphinStop(void) {
	if (!dolphinCreated) {
		return;
	}
	if (atomic_load(&dolphinConnected) && core && core->platform(core) == mPLATFORM_GBA) {
		struct GBA* gba = core->board;
		GBASIOSetDriver(&gba->sio, NULL, SIO_JOYBUS);
	}
	GBASIODolphinDestroy(&dolphin);
	dolphinCreated = false;
	atomic_store(&dolphinConnected, false);
}

/* ======================================================================
 * カードeリーダー：カードの画像（ドットコード）を読み取る
 * ====================================================================== */
JNIEXPORT jboolean JNICALL JNI_FN(scanEReaderImage)(JNIEnv* env, jclass clazz, jintArray argb, jint w, jint h, jstring jTmp) {
	(void) clazz;
	char* tmp = dupString(env, jTmp);
	bool ok = false;
	jint* px = (*env)->GetIntArrayElements(env, argb, NULL);
	/* EReaderScanLoadImageA は 1 画素 4 バイトの 3 番目（Android の ARGB を little endian で並べたときの R）を明るさに使う */
	struct EReaderScan* scan = EReaderScanLoadImageA(px, (unsigned) w, (unsigned) h, (unsigned) w * 4);
	(*env)->ReleaseIntArrayElements(env, argb, px, JNI_ABORT);
	if (scan) {
		if (EReaderScanCard(scan) && EReaderScanSaveRaw(scan, tmp, false)) {
			size_t size = 0;
			void* data = readWholeFile(tmp, &size);
			if (data) {
				pthread_mutex_lock(&coreLock);
				if (core && core->platform(core) == mPLATFORM_GBA) {
					GBACartEReaderQueueCard(core->board, data, size);
					ok = true;
				}
				pthread_mutex_unlock(&coreLock);
				free(data);
			}
		}
		EReaderScanDestroy(scan);
	}
	if (!ok) {
		LOGE("カードの画像を読み取れませんでした（まっすぐ・明るく・ドットコード全体が入るように撮ってください）");
	}
	free(tmp);
	return ok;
}
#else
static void printerAttach(void) {}
static void printerUpdate(void) {}
static void printerDetach(void) {}
static void dolphinStart(const char* host) { (void) host; }
static void dolphinStop(void) {}
JNIEXPORT jintArray JNICALL JNI_FN(takePrintedImage)(JNIEnv* env, jclass clazz) { (void) env; (void) clazz; return NULL; }
JNIEXPORT jboolean JNICALL JNI_FN(scanEReaderImage)(JNIEnv* env, jclass clazz, jintArray argb, jint w, jint h, jstring jTmp) {
	(void) env; (void) clazz; (void) argb; (void) w; (void) h; (void) jTmp;
	return false;
}
#endif

/* ======================================================================
 * 2 本目のエミュレーターでのランアヘッド（先読み）
 *   本体はいつもどおり 1 フレームずつ進め（音も本体から）、
 *   2 本目は「今のボタンのまま N フレーム先」を計算して、その絵を見せる。
 *   ボタンが変わったときだけ本体の状態を写して計算し直す（変わらなければ 1 フレーム進めるだけ）。
 *   本体の状態を戻さないので、音が乱れない。
 * ====================================================================== */
static struct mCore* aheadCore = NULL;
static color_t* aheadVideo = NULL;
static bool aheadValid = false;
static unsigned aheadKeys = 0;
static int aheadFrames = 0;     /* 1〜4 */
static void* aheadState = NULL;
static size_t aheadStateSize = 0;

static bool aheadStart(const char* romPath, char** patches, int patchCount, int frames) {
	struct VFile* rom = patchCount > 0 ? buildPatchedRom(romPath, patches, patchCount) : VFileOpen(romPath, O_RDONLY);
	if (!rom) {
		return false;
	}
	aheadCore = mCoreFindVF(rom);
	if (!aheadCore || !aheadCore->init(aheadCore)) {
		aheadCore = NULL;
		rom->close(rom);
		return false;
	}
	mCoreInitConfig(aheadCore, NULL);
	mCoreConfigCopyValue(&aheadCore->config, &core->config, "gb.model");
	struct mCoreOptions opts = { .useBios = true, .skipBios = true, .volume = 0 };
	mCoreConfigLoadDefaults(&aheadCore->config, &opts);
	mCoreLoadForeignConfig(aheadCore, &core->config);
	aheadVideo = calloc(MAX_W * MAX_H, sizeof(color_t));
	aheadCore->setVideoBuffer(aheadCore, aheadVideo, MAX_W);
	aheadCore->setAudioBufferSize(aheadCore, 0x4000);
	if (!aheadCore->loadROM(aheadCore, rom)) {
		mCoreConfigDeinit(&aheadCore->config);
		aheadCore->deinit(aheadCore);
		aheadCore = NULL;
		free(aheadVideo);
		aheadVideo = NULL;
		return false;
	}
	aheadCore->reset(aheadCore);
	aheadFrames = frames;
	aheadValid = false;
	LOGI("2 本目のエミュレーターで %d フレーム先読みします", frames);
	return true;
}

static void aheadThreadStop(void);
static void aheadStop(void) {
	aheadThreadStop();
	if (aheadCore) {
		aheadCore->unloadROM(aheadCore);
		mCoreConfigDeinit(&aheadCore->config);
		aheadCore->deinit(aheadCore);
		aheadCore = NULL;
	}
	free(aheadVideo);
	aheadVideo = NULL;
	free(aheadState);
	aheadState = NULL;
	aheadStateSize = 0;
	aheadValid = false;
}

static void aheadDropAudio(void) {
#ifndef MGBA_DEV
	blip_clear(aheadCore->getAudioChannel(aheadCore, 0));
	blip_clear(aheadCore->getAudioChannel(aheadCore, 1));
#else
	mAudioBufferClear(aheadCore->getAudioBuffer(aheadCore));
#endif
}

/* 見せない途中の絵は描かない（次の 1 フレームだけ描くのを省く。軽くなる） */
static bool aheadSkipDraw = true;
static void skipNextFrameDraw(struct mCore* c) {
	if (!aheadSkipDraw || !c) return;
	if (c->platform(c) == mPLATFORM_GBA) {
		((struct GBA*) c->board)->video.frameskipCounter = 1;
	} else if (c->platform(c) == mPLATFORM_GB) {
		((struct GB*) c->board)->video.frameskipCounter = 1;
	}
}

/* ---------- 2 本目を別のコアで同時に動かす ----------
 *   本体がフレーム t を計算するのと同時に、2 本目は「フレーム t の始まりの状態」から N + 1 フレーム先を計算する。
 *   （ボタンが変わっていなければ、2 本目は 1 フレーム進めるだけ）。待ち時間は長いほうだけになる */
static bool aheadParallel = true;
static pthread_t aheadThread;
static bool aheadThreadStarted = false;
static pthread_mutex_t aheadMutex = PTHREAD_MUTEX_INITIALIZER;
static pthread_cond_t aheadCond = PTHREAD_COND_INITIALIZER;
static int aheadJobFrames = 0;      /* 0 = 仕事なし */
static bool aheadJobLoad = false;   /* 先に aheadState を読み込む */
static unsigned aheadJobKeys = 0;
static bool aheadJobDone = true;
static bool aheadQuit = false;
static bool aheadPending = false;   /* aheadBegin で仕事を出した */
static int64_t aheadWorkEma = 0;    /* 2 本目の 1 回の計算時間（短いときは、同時に動かすと受け渡しのほうが高くつく） */
static int aheadRecheck = 0;
static void aheadMeasure(int64_t dt) { aheadWorkEma = aheadWorkEma ? (aheadWorkEma * 15 + dt) / 16 : dt; }
static unsigned aheadBeginKeys = 0;

static void aheadRunJob(bool load, int frames, unsigned k) {
	int64_t t0 = nowNs();
	if (load && !aheadCore->loadState(aheadCore, aheadState)) {
		aheadValid = false;
		return;
	}
	for (int i = 0; i < frames; ++i) {
		if (i < frames - 1) skipNextFrameDraw(aheadCore); /* 見せるのは最後の 1 枚だけ */
		aheadCore->setKeys(aheadCore, k);
		aheadCore->runFrame(aheadCore);
	}
	aheadDropAudio();
	aheadMeasure(nowNs() - t0);
}

static void* aheadMain(void* arg) {
	(void) arg;
	boostThisThread();
	pthread_mutex_lock(&aheadMutex);
	for (;;) {
		while (!aheadQuit && aheadJobFrames == 0) pthread_cond_wait(&aheadCond, &aheadMutex);
		if (aheadQuit) break;
		int frames = aheadJobFrames;
		bool load = aheadJobLoad;
		unsigned k = aheadJobKeys;
		pthread_mutex_unlock(&aheadMutex);
		aheadRunJob(load, frames, k);
		pthread_mutex_lock(&aheadMutex);
		aheadJobFrames = 0;
		aheadJobDone = true;
		pthread_cond_broadcast(&aheadCond);
	}
	pthread_mutex_unlock(&aheadMutex);
	return NULL;
}

static void aheadThreadStop(void) {
	aheadWorkEma = 0;
	aheadRecheck = 0;
	if (!aheadThreadStarted) return;
	pthread_mutex_lock(&aheadMutex);
	aheadQuit = true;
	pthread_cond_broadcast(&aheadCond);
	pthread_mutex_unlock(&aheadMutex);
	pthread_join(aheadThread, NULL);
	aheadThreadStarted = false;
	aheadQuit = false;
	aheadPending = false;
	aheadJobFrames = 0;
	aheadJobDone = true;
}

/* 本体の 1 フレームの前に呼ぶ（同時に動かすとき） */
static void aheadBegin(void) {
	aheadPending = false;
	if (!aheadCore || !aheadParallel || atomic_load(&movieMode) != 0) return;
	/* 2 本目の計算が短い（1ms 未満）なら、順番に動かしたほうが速い。ときどき測り直す */
	if (aheadWorkEma > 0 && aheadWorkEma < 1000000 && ++aheadRecheck % 120 != 0) return;
	if (!aheadThreadStarted) {
		aheadQuit = false;
		if (pthread_create(&aheadThread, NULL, aheadMain, NULL) != 0) {
			aheadParallel = false;
			return;
		}
		aheadThreadStarted = true;
	}
	unsigned k = gbxKeys(atomic_load(&keys) | turboNow);
	bool load = !aheadValid || k != aheadKeys;
	int frames = 1;
	if (load) {
		size_t size = core->stateSize(core);
		if (size != aheadStateSize) {
			free(aheadState);
			aheadState = malloc(size);
			aheadStateSize = aheadState ? size : 0;
		}
		if (!aheadState || !core->saveState(core, aheadState)) {
			aheadValid = false;
			return;
		}
		frames = aheadFrames + 1; /* 本体がこれから 1 フレーム進むので、その分も */
	}
	pthread_mutex_lock(&aheadMutex);
	aheadJobLoad = load;
	aheadJobKeys = k;
	aheadJobDone = false;
	aheadJobFrames = frames;
	pthread_cond_broadcast(&aheadCond);
	pthread_mutex_unlock(&aheadMutex);
	aheadBeginKeys = k;
	aheadPending = true;
}

/* 本体の 1 フレームのあとに呼ぶ */
static void aheadUpdate(void) {
	if (!aheadCore) {
		return;
	}
	if (aheadPending) {
		/* 同時に動かした分が終わるのを待つ */
		pthread_mutex_lock(&aheadMutex);
		while (!aheadJobDone) pthread_cond_wait(&aheadCond, &aheadMutex);
		pthread_mutex_unlock(&aheadMutex);
		aheadPending = false;
		aheadKeys = aheadBeginKeys;
		aheadValid = true;
		/* フレームの途中でボタンが変わっていたら、次は計算し直す */
		if (lastKeysSeen != aheadBeginKeys) aheadValid = false;
		return;
	}
	unsigned k = lastKeysSeen;
	int64_t t0 = nowNs();
	if (!aheadValid || k != aheadKeys) {
		size_t size = core->stateSize(core);
		if (size != aheadStateSize) {
			free(aheadState);
			aheadState = malloc(size);
			aheadStateSize = aheadState ? size : 0;
		}
		if (!aheadState || !core->saveState(core, aheadState) || !aheadCore->loadState(aheadCore, aheadState)) {
			aheadValid = false;
			return;
		}
		for (int i = 0; i < aheadFrames; ++i) {
			if (i < aheadFrames - 1) skipNextFrameDraw(aheadCore); /* 見せるのは最後の 1 枚だけ */
			aheadCore->setKeys(aheadCore, k);
			aheadCore->runFrame(aheadCore);
		}
		aheadKeys = k;
		aheadValid = true;
	} else {
		aheadCore->setKeys(aheadCore, k);
		aheadCore->runFrame(aheadCore);
	}
	aheadDropAudio();
	aheadMeasure(nowNs() - t0);
}

/* ======================================================================
 * ゲームの読み込み時の追加の設定（loadGame から呼ぶ）
 * ====================================================================== */
struct ExtraConfig {
	bool vbaBugCompat;
	bool mirroring;
	uint32_t idleLoop;
	bool printer;
	char dolphin[64];
	int aheadFrames; /* 2 本目のランアヘッド */
	int gain;
	int lowPass;
	bool drc;
	bool audioAuto;
	int videoSync;   /* 0 = 音に合わせる、1〜4 = 画面の切り替わり N 回ごとに 1 フレーム */
	int frameDelayMs;
	bool bfi;
	bool frontBuffer;
	bool swappy;
};
static struct ExtraConfig extra;

static void extraParse(const char* k, const char* v) {
	if (!strcmp(k, "vbaBugCompat")) extra.vbaBugCompat = atoi(v) != 0;
	else if (!strcmp(k, "mirroring")) extra.mirroring = atoi(v) != 0;
	else if (!strcmp(k, "idleLoop")) extra.idleLoop = (uint32_t) strtoul(v, NULL, 16);
	else if (!strcmp(k, "printer")) extra.printer = atoi(v) != 0;
	else if (!strcmp(k, "dolphin")) snprintf(extra.dolphin, sizeof(extra.dolphin), "%s", v);
	else if (!strcmp(k, "aheadFrames")) extra.aheadFrames = atoi(v);
	else if (!strcmp(k, "gain")) extra.gain = atoi(v);
	else if (!strcmp(k, "lowPass")) extra.lowPass = atoi(v);
	else if (!strcmp(k, "drc")) extra.drc = atoi(v) != 0;
	else if (!strcmp(k, "audioAuto")) extra.audioAuto = atoi(v) != 0;
	else if (!strcmp(k, "videoSync")) extra.videoSync = atoi(v);
	else if (!strcmp(k, "frameDelay")) extra.frameDelayMs = atoi(v);
	else if (!strcmp(k, "bfi")) extra.bfi = atoi(v) != 0;
	else if (!strcmp(k, "frontBuffer")) extra.frontBuffer = atoi(v) != 0;
	else if (!strcmp(k, "swappy")) extra.swappy = atoi(v) != 0;
}

static void extraReset(void) {
	memset(&extra, 0, sizeof(extra));
	extra.gain = 100;
}

/* GBA の上書き（applyUserOverrides のあとに呼ぶ） */
static void extraApplyOverrides(void) {
	if (core->platform(core) != mPLATFORM_GBA) {
		return;
	}
	struct GBA* gba = core->board;
	if (extra.vbaBugCompat) {
		gba->vbaBugCompat = true;
	}
#ifndef MGBA_DEV
	if (extra.mirroring) {
		gba->memory.mirroring = true;
	}
#endif
	if (extra.idleLoop) {
		gba->idleLoop = extra.idleLoop;
		gba->idleOptimization = IDLE_LOOP_REMOVE;
	}
}

static void extraAfterLoad(const char* romPath, char** patches, int patchCount) {
	/* v1.16.12：診断ログ（android.audioDiag）を実機で有効化する手段を用意する。
	 *   GameConfig はこのキーを送らないため、v1.16.11 のままでは有効化する方法が無かった。
	 *   記録フォルダ（reports）に audio_diag という名前のファイルがあれば有効にする */
	if (!atomic_load(&audioDiag) && udDir[0]) {
		char diagPath[600];
		snprintf(diagPath, sizeof(diagPath), "%s/audio_diag", udDir);
		FILE* diagFile = fopen(diagPath, "r");
		if (diagFile) {
			fclose(diagFile);
			atomic_store(&audioDiag, true);
			LOGI("音の診断ログを有効にしました（記録フォルダの audio_diag ファイル）");
		}
	}
	audioGainPercent = extra.gain;
	lowPassLevel = extra.lowPass;
	drcEnabled = extra.drc || extra.videoSync > 0;
	drcGentle = false;
	drcRatio = 1.0;
	audioAutoTune = extra.audioAuto;
	lastUnderruns = atomic_load(&underruns);
	stableFrames = 0;
	audioAutoFloor = 1920;
	/* v1.14.4：ゲームボーイは 64ms より下げない（RetroArch の既定の遅れと同じ。途切れを防ぐ） */
	int minFrames = (int) ((int64_t) minSyncFrames * (SAMPLE_RATE > 0 ? SAMPLE_RATE : 48000) / 1000);
	if (minFrames > RING_FRAMES / 2) minFrames = RING_FRAMES / 2; /* たまり場（16384）に入りきる量まで */
	minSyncAbsFrames = minFrames;
	if (minFrames > audioAutoFloor) audioAutoFloor = minFrames;
	if (audioSyncFrames < audioAutoFloor) {
		audioSyncFrames = audioAutoFloor;
		audioPrefillFrames = audioSyncFrames * 2 / 3;
	}
	audioMinFill = 0xFFFFFFFFu;
	extAvExtra = 0;
	audioExtraNow = 0;
	for (int i = 0; i < 5; ++i) atomic_store(&underrunCause[i], 0);
	ucLastClear = atomic_load(&clearCount);
	ucLastXruns = atomic_load(&audioXrunTotal);
	if (audioLearnedFloorGame > audioLearnedFloor) audioLearnedFloor = audioLearnedFloorGame; /* このゲームで覚えた量のほうが多ければ、そちら（第27弾） */
	if (audioLearnedFloor > audioAutoFloor && audioLearnedFloor <= 4800) {
		/* この端末・この出力先で、前に途切れなくなった量から始める（最初の数回の途切れをなくす） */
		audioAutoFloor = audioLearnedFloor;
		if (audioSyncFrames < audioAutoFloor) {
			audioSyncFrames = audioAutoFloor;
			audioPrefillFrames = audioSyncFrames * 2 / 3;
		}
	}
	startBoostAmount = 0;
	startBoostLeft = 0;
	if (atomic_load(&audioStartBoost)) {
		audioTempBoost(1440, 300); /* 起動して 5 秒は 30ms 多めに */
	}
	if (atomic_load(&drcAlways) && !drcEnabled) {
		drcEnabled = true; /* 画面同期モード以外でも、音のたまりに合わせて少しだけ速さを変える（±0.3%） */
		drcGentle = true;
	}
	if (extra.printer) {
		printerAttach();
	}
	if (extra.dolphin[0] && core->platform(core) == mPLATFORM_GBA) {
		dolphinStart(extra.dolphin);
	}
	if (extra.aheadFrames > 0) {
		int n = extra.aheadFrames > 4 ? 4 : extra.aheadFrames;
		if (aheadStart(romPath, patches, patchCount, n)) {
			runAhead = 0; /* 本体を戻すランアヘッドは使わない */
		}
	}
}

static void extraUnload(void) {
	printerDetach();
	dolphinStop();
	aheadStop();
	atomic_store(&movieMode, 0);
	memset(mgbaAndroidSgbKeys, 0, sizeof(mgbaAndroidSgbKeys));
}

/* 遊んでいる途中でランアヘッドを変える（端末が熱いときに軽くするなど） */
JNIEXPORT void JNICALL JNI_FN(setRunAhead)(JNIEnv* env, jclass clazz, jint frames) {
	(void) env;
	(void) clazz;
	pthread_mutex_lock(&coreLock);
	if (aheadCore) {
		aheadFrames = frames < 1 ? 1 : frames > 4 ? 4 : frames;
		aheadValid = false;
	} else if (!linkActive && !netActive) {
		runAhead = frames < 0 ? 0 : frames > 2 ? 2 : frames;
	}
	pthread_mutex_unlock(&coreLock);
}

/* 入力から表示まで（ms × 10）。統計の表示用 */
JNIEXPORT jint JNICALL JNI_FN(getInputLatency)(JNIEnv* env, jclass clazz) {
	(void) env;
	(void) clazz;
	return atomic_load(&statInputMs10);
}
