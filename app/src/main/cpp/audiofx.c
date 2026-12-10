/*
 * 音の加工（第18弾）
 *
 *   ・補間の方式：標準（帯域制限。今まで通り）／最も近い（昔の機械のようなざらつき）／線形／3 次／sinc
 *     標準以外のときは、いったん 32768Hz（GB・GBA の音の作られ方に近い周波数）で受け取り、
 *     ここで選んだ方式で端末の周波数に変える。
 *   ・ステレオ／モノラル／左右を入れ替える
 *   ・音量をそろえる（ゲームごとの音の大きさの違いをならす。ゆっくり合わせ、大きすぎる所は抑える）
 *   ・低音を強める（低い音だけを持ち上げる）
 *   ・ヘッドホン向けの広がり（左右の音を少しだけ反対側にも回して、頭の中に音がこもる感じを減らす）
 *
 * mgba_jni.c から #include される（drainAudio の前）。
 */
#ifndef AUDIOFX_C_INCLUDED
#define AUDIOFX_C_INCLUDED

#include <math.h>

#define AFX_SRC_RATE 32768

static int afxInterp = 0;       /* 0 = 標準、1 = 最も近い、2 = 線形、3 = 3 次、4 = sinc */
/* 第28弾：重い場面（前に重かった場面・音が途切れた直後）は、sinc の代わりに軽い 3 次で作る（10 秒） */
static atomic_bool afxAutoLight = true; /* 設定 */
static int afxInterpEff = 0;            /* 今使う方式（0 = afxInterp のまま） */
static int afxLightFrames = 0;
static unsigned afxLastUnder = 0;
static atomic_int afxLightCount = 0;
static atomic_bool afxFxAutoLight = true; /* 設定（第29弾） */
static bool afxFxLight = false;           /* 今、重い効果を外している */

/* 1 フレームごと（エミュレーションのスレッド）。heavy = 前に重かった場面に入った */
static void afxFrameTick(bool heavy) {
	unsigned u = atomic_load(&underruns);
	if (u != afxLastUnder) {
		afxLastUnder = u;
		heavy = true;
	}
	if (atomic_load(&thermalLight)) heavy = true; /* 第29弾：端末が熱いあいだはずっと軽く */
	if (heavy && atomic_load(&afxAutoLight)) {
		if (afxLightFrames <= 0) atomic_fetch_add(&afxLightCount, 1);
		afxLightFrames = 600;
	}
	if (afxLightFrames > 0) --afxLightFrames;
	afxInterpEff = (afxInterp == 4 && afxLightFrames > 0) ? 3 : afxInterp;
	/* 第29弾：重い場面では、音の効果のうち重いもの（リバーブ・広がり）も外す */
	afxFxLight = afxLightFrames > 0 && atomic_load(&afxFxAutoLight);
}
static int afxStereo = 0;       /* 0 = ステレオ、1 = モノラル、2 = 左右を入れ替える */
static bool afxNormalize = false;
static int afxBass = 0;         /* 0〜3 */
static bool afxCrossfeed = false;
/* 第24弾：イコライザー・ノイズ（ヒス）除去・リバーブ */
static int afxEqLow = 0, afxEqMid = 0, afxEqHigh = 0; /* dB（-12〜+12） */
static bool afxDenoise = false;
static int afxReverb = 0;       /* 0 = なし、1〜3 = 響きの量 */

/* ---------- 補間 ---------- */
#define AFX_IN_MAX 0x4000
#define AFX_TAPS 4              /* sinc の片側 */
static float afxIn[(AFX_IN_MAX + 16) * 2];
static int afxInLen = 0;        /* たまったフレーム数（はじめの AFX_TAPS 個は前の残り） */
static double afxPos = AFX_TAPS; /* 次に取り出す位置（afxIn の中） */
static bool afxPrimed = false;

static void afxResampleReset(void) {
	memset(afxIn, 0, sizeof(afxIn));
	afxInLen = AFX_TAPS;
	afxPos = AFX_TAPS;
	afxPrimed = true;
}

static bool afxUsesOwnResampler(void) {
	return afxInterp > 0;
}

static unsigned afxSourceRate(void) {
	return afxUsesOwnResampler() ? AFX_SRC_RATE : (unsigned) SAMPLE_RATE;
}

static inline float afxSinc(float x) {
	if (fabsf(x) < 1e-5f) return 1.f;
	float px = (float) M_PI * x;
	return sinf(px) / px;
}

/* 1 チャンネルぶん：位置 i + f の値 */
static inline float afxSample(const float* in, int i, float f, int ch) {
	switch (afxInterpEff ? afxInterpEff : afxInterp) {
	case 1: /* 最も近い */
		return in[(i + (f >= 0.5f)) * 2 + ch];
	case 2: { /* 線形 */
		float a = in[i * 2 + ch], b = in[(i + 1) * 2 + ch];
		return a + (b - a) * f;
	}
	case 3: { /* 3 次（Catmull-Rom） */
		float p0 = in[(i - 1) * 2 + ch], p1 = in[i * 2 + ch], p2 = in[(i + 1) * 2 + ch], p3 = in[(i + 2) * 2 + ch];
		return p1 + 0.5f * f * (p2 - p0 + f * (2.f * p0 - 5.f * p1 + 4.f * p2 - p3 + f * (3.f * (p1 - p2) + p3 - p0)));
	}
	default: { /* sinc（Lanczos、片側 4 つ） */
		float sum = 0.f, wsum = 0.f;
		for (int k = -AFX_TAPS + 1; k <= AFX_TAPS; ++k) {
			float x = (float) k - f;
			float w = afxSinc(x) * afxSinc(x / AFX_TAPS);
			sum += in[(i + k) * 2 + ch] * w;
			wsum += w;
		}
		return wsum != 0.f ? sum / wsum : 0.f;
	}
	}
}

/* 第29弾：音が大きすぎるとき、いきなり切らず（バリバリ鳴る）なめらかに抑える（ソフトクリップ）。
 *   27000 までは何もしない。そこから上は tanh で 32767 に近づける */
static atomic_bool afxSoftLimit = true; /* 設定 */
static atomic_uint afxLimitHits = 0;
static inline float afxSoft(float v) {
	const float t = 27000.f, room = 32767.f - 27000.f;
	float a = fabsf(v);
	if (a <= t || !atomic_load_explicit(&afxSoftLimit, memory_order_relaxed)) return v;
	atomic_fetch_add_explicit(&afxLimitHits, 1, memory_order_relaxed);
	float y = t + room * tanhf((a - t) / room);
	return v < 0 ? -y : y;
}

static inline int16_t afxClip(float v) {
	v = afxSoft(v);
	if (v > 32767.f) return 32767;
	if (v < -32768.f) return -32768;
	return (int16_t) lrintf(v);
}

/* srcRate の音を受け取り、端末の周波数にして out に書く。書いたフレーム数を返す
 * （従来は AFX_SRC_RATE=32768 固定。v1.16.17 から GB のコア本来の 131072Hz も渡す） */
static unsigned afxResample(const int16_t* s, unsigned frames, int16_t* out, unsigned outMax, unsigned srcRate) {
	if (!afxPrimed) afxResampleReset();
	unsigned written = 0;
	double step = (double) srcRate / (double) SAMPLE_RATE;
	unsigned done = 0;
	while (done < frames) {
		unsigned take = frames - done;
		unsigned room = (unsigned) (AFX_IN_MAX - afxInLen);
		if (take > room) take = room;
		for (unsigned i = 0; i < take; ++i) {
			afxIn[(afxInLen + i) * 2] = s[(done + i) * 2];
			afxIn[(afxInLen + i) * 2 + 1] = s[(done + i) * 2 + 1];
		}
		afxInLen += (int) take;
		done += take;
		/* 右側に AFX_TAPS 個の余裕がある所まで取り出す */
		while (written < outMax && afxPos + AFX_TAPS + 1 < afxInLen) {
			int i = (int) afxPos;
			float f = (float) (afxPos - i);
			out[written * 2] = afxClip(afxSample(afxIn, i, f, 0));
			out[written * 2 + 1] = afxClip(afxSample(afxIn, i, f, 1));
			++written;
			afxPos += step;
		}
		/* 使い終わった所を捨てる（左に AFX_TAPS 個は残す） */
		int keepFrom = (int) afxPos - AFX_TAPS;
		if (keepFrom > 0) {
			memmove(afxIn, afxIn + keepFrom * 2, (size_t) (afxInLen - keepFrom) * 2 * sizeof(float));
			afxInLen -= keepFrom;
			afxPos -= keepFrom;
		}
		if (take == 0) break; /* 入れる所も出す所もない（呼ぶ側で小分けにしているので、ふつうは起きない） */
	}
	return written;
}

/* ---------- 低音・広がり・音量そろえ ---------- */
struct AfxBiquad { float b0, b1, b2, a1, a2; float z1[2], z2[2]; };
static struct AfxBiquad afxBassFilter;
static int afxBassMade = -1;
static int afxBassRate = 0;

/* 低い音だけを持ち上げる（RBJ のローシェルフ） */
static void afxMakeLowShelf(struct AfxBiquad* q, float freq, float gainDb, float rate) {
	float A = powf(10.f, gainDb / 40.f);
	float w0 = 2.f * (float) M_PI * freq / rate;
	float cs = cosf(w0), sn = sinf(w0);
	float alpha = sn / 2.f * sqrtf((A + 1.f / A) * (1.f / 0.8f - 1.f) + 2.f);
	float sq = 2.f * sqrtf(A) * alpha;
	float a0 = (A + 1.f) + (A - 1.f) * cs + sq;
	q->b0 = A * ((A + 1.f) - (A - 1.f) * cs + sq) / a0;
	q->b1 = 2.f * A * ((A - 1.f) - (A + 1.f) * cs) / a0;
	q->b2 = A * ((A + 1.f) - (A - 1.f) * cs - sq) / a0;
	q->a1 = -2.f * ((A - 1.f) + (A + 1.f) * cs) / a0;
	q->a2 = ((A + 1.f) + (A - 1.f) * cs - sq) / a0;
	q->z1[0] = q->z1[1] = q->z2[0] = q->z2[1] = 0.f;
}

static inline float afxBiquadRun(struct AfxBiquad* q, float x, int ch) {
	float y = q->b0 * x + q->z1[ch];
	q->z1[ch] = q->b1 * x - q->a1 * y + q->z2[ch];
	q->z2[ch] = q->b2 * x - q->a2 * y;
	return y;
}

/* 広がり：反対側の音を、こもらせて（低めだけ）少し遅らせて混ぜる */
#define AFX_XF_DELAY_MAX 64
static float afxXfLp[2];
static float afxXfDelay[AFX_XF_DELAY_MAX * 2];
static int afxXfPos = 0;

/* 音量そろえ */
static float afxEnv = 0.f;      /* 音の大きさ（ゆっくり追う） */
static float afxGain = 1.f;

static void afxFxReset(void) {
	afxBassMade = -1;
	afxXfLp[0] = afxXfLp[1] = 0.f;
	memset(afxXfDelay, 0, sizeof(afxXfDelay));
	afxXfPos = 0;
	afxEnv = 0.f;
	afxGain = 1.f;
	afxPrimed = false;
}

static bool afxFxActive(void) {
	return afxStereo != 0 || afxNormalize || afxBass > 0 || afxCrossfeed || afxEqLow || afxEqMid || afxEqHigh || afxDenoise || afxReverb > 0;
}

/* ---------- イコライザー（低音 120Hz・中音 1kHz・高音 6kHz） ---------- */
static struct AfxBiquad afxEqL, afxEqM, afxEqH;
static int afxEqMade[4] = { -999, -999, -999, 0 };

static void afxMakePeak(struct AfxBiquad* q, float freq, float gainDb, float qv, float rate) {
	float A = powf(10.f, gainDb / 40.f);
	float w0 = 2.f * (float) M_PI * freq / rate;
	float alpha = sinf(w0) / (2.f * qv);
	float cs = cosf(w0);
	float a0 = 1.f + alpha / A;
	q->b0 = (1.f + alpha * A) / a0;
	q->b1 = -2.f * cs / a0;
	q->b2 = (1.f - alpha * A) / a0;
	q->a1 = -2.f * cs / a0;
	q->a2 = (1.f - alpha / A) / a0;
	q->z1[0] = q->z1[1] = q->z2[0] = q->z2[1] = 0.f;
}

static void afxMakeHighShelf(struct AfxBiquad* q, float freq, float gainDb, float rate) {
	float A = powf(10.f, gainDb / 40.f);
	float w0 = 2.f * (float) M_PI * freq / rate;
	float cs = cosf(w0), sn = sinf(w0);
	float alpha = sn / 2.f * sqrtf((A + 1.f / A) * (1.f / 0.8f - 1.f) + 2.f);
	float sq = 2.f * sqrtf(A) * alpha;
	float a0 = (A + 1.f) - (A - 1.f) * cs + sq;
	q->b0 = A * ((A + 1.f) + (A - 1.f) * cs + sq) / a0;
	q->b1 = -2.f * A * ((A - 1.f) + (A + 1.f) * cs) / a0;
	q->b2 = A * ((A + 1.f) + (A - 1.f) * cs - sq) / a0;
	q->a1 = 2.f * ((A - 1.f) - (A + 1.f) * cs) / a0;
	q->a2 = ((A + 1.f) - (A - 1.f) * cs - sq) / a0;
	q->z1[0] = q->z1[1] = q->z2[0] = q->z2[1] = 0.f;
}

static void afxEqPrepare(float rate) {
	if (afxEqMade[0] == afxEqLow && afxEqMade[1] == afxEqMid && afxEqMade[2] == afxEqHigh && afxEqMade[3] == (int) rate) return;
	afxMakeLowShelf(&afxEqL, 120.f, (float) afxEqLow, rate);
	afxMakePeak(&afxEqM, 1000.f, (float) afxEqMid, 0.9f, rate);
	afxMakeHighShelf(&afxEqH, 6000.f, (float) afxEqHigh, rate);
	afxEqMade[0] = afxEqLow; afxEqMade[1] = afxEqMid; afxEqMade[2] = afxEqHigh; afxEqMade[3] = (int) rate;
}

/* ---------- ノイズ（ヒス）除去：とても小さい音だけを、ゆっくり下げる（ふつうの音は変えない） ---------- */
static float afxDnEnv = 0.f, afxDnGain = 1.f;

/* ---------- リバーブ（くし形 4 本＋全通過 2 本。部屋の響き） ---------- */
#define AFX_RV_MAX 4096
static float afxRvComb[4][AFX_RV_MAX];
static int afxRvCombLen[4], afxRvCombPos[4];
static float afxRvCombLp[4];
static float afxRvAp[2][1024];
static int afxRvApLen[2], afxRvApPos[2];
static int afxRvRate = 0;

static void afxReverbPrepare(int rate) {
	if (afxRvRate == rate) return;
	static const float combMs[4] = { 29.7f, 37.1f, 41.1f, 43.7f };
	static const float apMs[2] = { 5.0f, 1.7f };
	for (int i = 0; i < 4; ++i) {
		int n = (int) (combMs[i] * rate / 1000.f);
		afxRvCombLen[i] = n < 1 ? 1 : (n >= AFX_RV_MAX ? AFX_RV_MAX - 1 : n);
		afxRvCombPos[i] = 0;
		afxRvCombLp[i] = 0.f;
		memset(afxRvComb[i], 0, sizeof(afxRvComb[i]));
	}
	for (int i = 0; i < 2; ++i) {
		int n = (int) (apMs[i] * rate / 1000.f);
		afxRvApLen[i] = n < 1 ? 1 : (n >= 1024 ? 1023 : n);
		afxRvApPos[i] = 0;
		memset(afxRvAp[i], 0, sizeof(afxRvAp[i]));
	}
	afxRvRate = rate;
}

static inline float afxReverbRun(float x) {
	float out = 0.f;
	for (int i = 0; i < 4; ++i) {
		float* buf = afxRvComb[i];
		int p = afxRvCombPos[i];
		float y = buf[p];
		afxRvCombLp[i] = y * 0.7f + afxRvCombLp[i] * 0.3f; /* 高い音ほど早く消える */
		buf[p] = x + afxRvCombLp[i] * 0.78f;
		afxRvCombPos[i] = (p + 1) % afxRvCombLen[i];
		out += y;
	}
	out *= 0.25f;
	for (int i = 0; i < 2; ++i) {
		float* buf = afxRvAp[i];
		int p = afxRvApPos[i];
		float b = buf[p];
		float y = -out + b;
		buf[p] = out + b * 0.5f;
		afxRvApPos[i] = (p + 1) % afxRvApLen[i];
		out = y;
	}
	return out;
}

static void afxProcess(int16_t* s, unsigned frames) {
	if (!afxFxActive()) return;
	float rate = (float) SAMPLE_RATE;
	if (afxBass > 0 && (afxBassMade != afxBass || afxBassRate != SAMPLE_RATE)) {
		static const float db[4] = { 0.f, 4.f, 8.f, 12.f };
		afxMakeLowShelf(&afxBassFilter, 140.f, db[afxBass & 3], rate);
		afxBassMade = afxBass;
		afxBassRate = SAMPLE_RATE;
	}
	/* 広がり：約 0.3ms 遅らせ、700Hz より上を落として 0.3 倍混ぜる */
	int xfDelay = (int) (rate * 0.0003f);
	if (xfDelay < 1) xfDelay = 1;
	if (xfDelay >= AFX_XF_DELAY_MAX) xfDelay = AFX_XF_DELAY_MAX - 1;
	float xfA = 1.f - expf(-2.f * (float) M_PI * 700.f / rate);
	/* 音量そろえ：大きさは約 3 秒、合わせる速さは約 2 秒 */
	float envA = 1.f - expf(-1.f / (rate * 3.f));
	float gainA = 1.f - expf(-1.f / (rate * 2.f));
	const float target = 6000.f; /* ふつうのゲームの平均くらい */
	if (afxEqLow || afxEqMid || afxEqHigh) afxEqPrepare(rate);
	float dnEnvA = 1.f - expf(-1.f / (rate * 0.05f));
	float dnDownA = 1.f - expf(-1.f / (rate * 0.15f)); /* 下げるのはゆっくり */
	float dnUpA = 1.f - expf(-1.f / (rate * 0.002f));  /* 上げるのはすぐ（音の頭を削らない） */
	if (afxReverb > 0) afxReverbPrepare((int) rate);
	static const float rvMixes[4] = { 0.f, 0.12f, 0.2f, 0.3f };
	float rvMix = rvMixes[afxReverb & 3];
	for (unsigned i = 0; i < frames; ++i) {
		float l = s[i * 2], r = s[i * 2 + 1];
		if (afxStereo == 1) {
			l = r = (l + r) * 0.5f;
		} else if (afxStereo == 2) {
			float t = l; l = r; r = t;
		}
		if (afxBass > 0) {
			l = afxBiquadRun(&afxBassFilter, l, 0);
			r = afxBiquadRun(&afxBassFilter, r, 1);
		}
		if (afxCrossfeed && afxStereo != 1 && !afxFxLight) {
			afxXfLp[0] += xfA * (l - afxXfLp[0]);
			afxXfLp[1] += xfA * (r - afxXfLp[1]);
			afxXfDelay[afxXfPos * 2] = afxXfLp[0];
			afxXfDelay[afxXfPos * 2 + 1] = afxXfLp[1];
			int rd = (afxXfPos - xfDelay + AFX_XF_DELAY_MAX) % AFX_XF_DELAY_MAX;
			float fromL = afxXfDelay[rd * 2], fromR = afxXfDelay[rd * 2 + 1];
			afxXfPos = (afxXfPos + 1) % AFX_XF_DELAY_MAX;
			float nl = l * 0.85f + fromR * 0.3f;
			float nr = r * 0.85f + fromL * 0.3f;
			l = nl;
			r = nr;
		}
		if (afxEqLow || afxEqMid || afxEqHigh) {
			if (afxEqLow) { l = afxBiquadRun(&afxEqL, l, 0); r = afxBiquadRun(&afxEqL, r, 1); }
			if (afxEqMid) { l = afxBiquadRun(&afxEqM, l, 0); r = afxBiquadRun(&afxEqM, r, 1); }
			if (afxEqHigh) { l = afxBiquadRun(&afxEqH, l, 0); r = afxBiquadRun(&afxEqH, r, 1); }
		}
		if (afxDenoise) {
			/* 大きさ（約 50ms で追う）が 1% 未満の所だけ、ゆっくり下げる（GB の「サー」という音を消す） */
			float m = fabsf(l) > fabsf(r) ? fabsf(l) : fabsf(r);
			afxDnEnv += dnEnvA * (m - afxDnEnv);
			float want = afxDnEnv < 120.f ? (afxDnEnv < 40.f ? 0.f : (afxDnEnv - 40.f) / 80.f) : 1.f;
			afxDnGain += (want < afxDnGain ? dnDownA : dnUpA) * (want - afxDnGain);
			l *= afxDnGain;
			r *= afxDnGain;
		}
		if (afxReverb > 0 && !afxFxLight) {
			float wet = afxReverbRun((l + r) * 0.5f) * rvMix;
			l = l * (1.f - rvMix * 0.3f) + wet;
			r = r * (1.f - rvMix * 0.3f) + wet;
		}
		if (afxNormalize) {
			float m = fabsf(l) > fabsf(r) ? fabsf(l) : fabsf(r);
			afxEnv += envA * (m * m - afxEnv);
			float rms = sqrtf(afxEnv);
			if (rms > 300.f) { /* 静かな所（無音）では変えない */
				float want = target / rms;
				if (want > 4.f) want = 4.f;
				if (want < 0.35f) want = 0.35f;
				afxGain += gainA * (want - afxGain);
			}
			l *= afxGain;
			r *= afxGain;
			/* 大きすぎる所はやわらかく抑える（割れないように） */
			if (fabsf(l) > 24000.f) l = (l > 0 ? 1.f : -1.f) * (24000.f + 8767.f * tanhf((fabsf(l) - 24000.f) / 8767.f));
			if (fabsf(r) > 24000.f) r = (r > 0 ? 1.f : -1.f) * (24000.f + 8767.f * tanhf((fabsf(r) - 24000.f) / 8767.f));
		}
		s[i * 2] = afxClip(l);
		s[i * 2 + 1] = afxClip(r);
	}
}

/* ---------- 巻き戻した直後の音のつなぎ目（ロールバック通信） ---------- */
static bool afxSeamPending = false;
static float afxLastOut[2];

/* 出す音の頭を、前に出した最後の音から 2ms ほどでなめらかにつなぐ（プツッと鳴らない） */
static void afxSeam(int16_t* s, unsigned frames) {
	if (afxSeamPending && frames) {
		afxSeamPending = false;
		unsigned n = (unsigned) (SAMPLE_RATE / 500);
		if (n > frames) n = frames;
		for (unsigned i = 0; i < n; ++i) {
			float t = (float) (i + 1) / (float) (n + 1);
			for (int c = 0; c < 2; ++c) s[i * 2 + c] = afxClip(afxLastOut[c] * (1.f - t) + s[i * 2 + c] * t);
		}
	}
	if (frames) {
		afxLastOut[0] = s[(frames - 1) * 2];
		afxLastOut[1] = s[(frames - 1) * 2 + 1];
	}
}

/* 設定 */
static bool afxParse(const char* k, const char* v) {
	if (!strcmp(k, "audioInterp")) {
		afxInterp = atoi(v);
		if (afxInterp < 0 || afxInterp > 4) afxInterp = 0;
		afxInterpEff = afxInterp;
	} else if (!strcmp(k, "audioStereo")) {
		afxStereo = atoi(v);
		if (afxStereo < 0 || afxStereo > 2) afxStereo = 0;
	} else if (!strcmp(k, "audioNormalize")) {
		afxNormalize = atoi(v) != 0;
	} else if (!strcmp(k, "audioBass")) {
		afxBass = atoi(v);
		if (afxBass < 0 || afxBass > 3) afxBass = 0;
	} else if (!strcmp(k, "audioCrossfeed")) {
		afxCrossfeed = atoi(v) != 0;
	} else if (!strcmp(k, "eqLow")) {
		afxEqLow = atoi(v) < -12 ? -12 : atoi(v) > 12 ? 12 : atoi(v);
	} else if (!strcmp(k, "eqMid")) {
		afxEqMid = atoi(v) < -12 ? -12 : atoi(v) > 12 ? 12 : atoi(v);
	} else if (!strcmp(k, "eqHigh")) {
		afxEqHigh = atoi(v) < -12 ? -12 : atoi(v) > 12 ? 12 : atoi(v);
	} else if (!strcmp(k, "denoise")) {
		afxDenoise = atoi(v) != 0;
	} else if (!strcmp(k, "reverb")) {
		afxReverb = atoi(v) < 0 ? 0 : atoi(v) > 3 ? 3 : atoi(v);
	} else {
		return false;
	}
	return true;
}

static void afxReset(void) {
	afxInterp = 0;
	afxStereo = 0;
	afxNormalize = false;
	afxBass = 0;
	afxCrossfeed = false;
	afxEqLow = afxEqMid = afxEqHigh = 0;
	afxEqMade[0] = -999;
	afxDenoise = false;
	afxDnEnv = 0.f;
	afxDnGain = 1.f;
	afxReverb = 0;
	afxRvRate = 0;
	afxFxReset();
}

#endif
