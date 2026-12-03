/*
 * mGBA for Android - バーコードボーイ（GB の通信ポートにつなぐバーコード読み取り機。第26弾）
 *   対応ソフト：バトルスペース・モンスターメーカー バーコードサーガ・ファミスタ3・ファミリージョッキー2・かっとびロード など
 *   スマホのカメラで読んだ（または入れた）13 けたの JAN（EAN-13）を、本物と同じ形でゲームに送る。
 *
 *   やり取り（Shonumi の Dan Docs による）：
 *     ・つないだか確かめる：ゲームが（親として）10 07 10 07 を送り、本体は FF FF 10 07 を返す
 *     ・読み取ったとき：本体が親になって、02・13 けたの数字（ASCII）・03 を、2 回続けて送る
 *   compat3.c から #include される。
 */
#ifndef BARCODE_C_INCLUDED
#define BARCODE_C_INCLUDED

static bool bcEnabled = false;      /* 設定：バーコードボーイをつなぐ */
static bool bcActive = false;
static struct GBSIODriver bcDriver;
static struct mTimingEvent bcEvent;
static int bcHandshake = 0;         /* 確かめのやり取りの何バイト目か */
static uint8_t bcQueue[64];
static atomic_int bcQueueLen = 0;
static int bcQueuePos = 0;
static atomic_int bcSent = 0;       /* ゲームに送ったバイト数（テスト・表示用） */
static pthread_mutex_t bcLock = PTHREAD_MUTEX_INITIALIZER;

static bool bcDrvInit(struct GBSIODriver* d) { (void) d; return true; }
static void bcDrvDeinit(struct GBSIODriver* d) { (void) d; }
static void bcDrvWriteSB(struct GBSIODriver* d, uint8_t v) { (void) d; (void) v; }

/* ゲームが親として送った：確かめのやり取りに答える */
static uint8_t bcDrvWriteSC(struct GBSIODriver* d, uint8_t sc) {
	struct GB* gb = d->p->p;
	if (!GBRegisterSCIsEnable(sc) || !GBRegisterSCIsShiftClock(sc)) {
		return sc; /* 子として待つ：読み取ったバーコードを送る（bcTick） */
	}
	static const uint8_t expect[4] = { 0x10, 0x07, 0x10, 0x07 };
	static const uint8_t reply[4] = { 0xFF, 0xFF, 0x10, 0x07 };
	uint8_t v = gb->memory.io[GB_REG_SB];
	if (v != expect[bcHandshake & 3]) {
		bcHandshake = v == expect[0] ? 0 : -1;
	}
	if (bcHandshake >= 0) {
		d->p->pendingSB = reply[bcHandshake & 3];
		bcHandshake = (bcHandshake + 1) & 3;
	} else {
		d->p->pendingSB = 0xFF;
		bcHandshake = 0;
	}
	return sc;
}

/* 1ms ごと：送るバーコードがあり、ゲームが子として待っていれば、1 バイト送る */
static void bcTick(struct mTiming* timing, void* context, uint32_t cyclesLate) {
	(void) cyclesLate;
	struct GB* gb = context;
	pthread_mutex_lock(&bcLock);
	int len = atomic_load(&bcQueueLen);
	if (bcQueuePos < len) {
		uint8_t sc = gb->memory.io[GB_REG_SC];
		if (GBRegisterSCIsEnable(sc) && !GBRegisterSCIsShiftClock(sc)) {
			gb->memory.io[GB_REG_SB] = bcQueue[bcQueuePos++];
			gb->memory.io[GB_REG_SC] = GBRegisterSCClearEnable(sc);
			gb->memory.io[GB_REG_IF] |= (1 << GB_IRQ_SIO);
			GBUpdateIRQs(gb);
			atomic_fetch_add(&bcSent, 1);
		}
		if (bcQueuePos >= len) {
			atomic_store(&bcQueueLen, 0);
			bcQueuePos = 0;
		}
	}
	pthread_mutex_unlock(&bcLock);
	mTimingSchedule(timing, &bcEvent, 4194); /* 約 1ms（GB の 4MHz） */
}

static void bcStart(void) {
	if (!bcEnabled || core->platform(core) != mPLATFORM_GB || bcActive) return;
	struct GB* gb = core->board;
	memset(&bcDriver, 0, sizeof(bcDriver));
	bcDriver.init = bcDrvInit;
	bcDriver.deinit = bcDrvDeinit;
	bcDriver.writeSB = bcDrvWriteSB;
	bcDriver.writeSC = bcDrvWriteSC;
	GBSIOSetDriver(&gb->sio, &bcDriver);
	memset(&bcEvent, 0, sizeof(bcEvent));
	bcEvent.context = gb;
	bcEvent.name = "Barcode Boy";
	bcEvent.callback = bcTick;
	bcEvent.priority = 0x80;
	mTimingSchedule(&gb->timing, &bcEvent, 4194);
	bcHandshake = 0;
	bcActive = true;
	runAhead = 0; /* 先読みで同じバイトを 2 回送らないようにする */
	LOGI("バーコードボーイをつなぎました");
}

static void bcStop(void) {
	if (bcActive && core && core->platform(core) == mPLATFORM_GB) {
		struct GB* gb = core->board;
		mTimingDeschedule(&gb->timing, &bcEvent);
	}
	bcActive = false;
	atomic_store(&bcQueueLen, 0);
	bcQueuePos = 0;
}

/* 読み取ったバーコード（数字 13 けた。8 けたなら前を 0 で埋める）を送る準備をする */
static bool bcScan(const char* digits) {
	char d[14] = { 0 };
	size_t n = 0;
	for (const char* p = digits; *p && n < 13; ++p) {
		if (*p >= '0' && *p <= '9') d[n++] = *p;
	}
	if (n == 8) {
		memmove(d + 5, d, 8);
		memset(d, '0', 5);
		n = 13;
	}
	if (n != 13) return false;
	pthread_mutex_lock(&bcLock);
	int k = 0;
	for (int rep = 0; rep < 2; ++rep) {
		bcQueue[k++] = 0x02;
		for (int i = 0; i < 13; ++i) bcQueue[k++] = (uint8_t) d[i];
		bcQueue[k++] = 0x03;
	}
	bcQueuePos = 0;
	atomic_store(&bcQueueLen, k);
	pthread_mutex_unlock(&bcLock);
	LOGI("バーコード %s を送ります", d);
	return true;
}

#endif
