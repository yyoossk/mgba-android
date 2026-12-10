/*
 * 音まわりの追加（出力そのものは raaudio.c。RetroArch の Android 既定と同じ形）
 *   ・Bluetooth のイヤホンなど、音が遅れて届くときは、その分だけ絵を遅らせて合わせる
 *
 * mgba_jni.c から #include される。
 * 旧経路の「音の加工を別のスレッドで」「WSOLA の早送り・スロー・巻き戻しの音」は、
 * RetroArch に対応物が無いため外した（判断は報告に列挙）。
 */
#ifndef AUDIOX_C_INCLUDED
#define AUDIOX_C_INCLUDED

static bool ffAudio = true;            /* 設定：早送り中も音を出す */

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

/* 音が実際に耳に届くまでの時間（ミリ秒）。分からなければ -1。
 * 新しい経路では、端末にたまっている量（まだ再生されていない分）から見積もる */
static int audioOutputLatencyMs(void) {
	if (!raAudioIsOpen() || outRate <= 0) return -1;
	return (int) ((uint64_t) raQueuedFrames() * 1000u / (unsigned) outRate);
}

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

/* MMAP かどうかは AAudio の出力だった頃の調べもの。OpenSL ES では対象外（何もしない） */
static void audioReportMmap(void* s) {
	(void) s;
}

#endif
