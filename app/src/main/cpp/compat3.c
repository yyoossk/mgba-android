/*
 * mGBA for Android - 互換性（第25弾）。mgba_jni.c から #include される
 *
 *   ・スリープ（GBA の L+R+SELECT など）：ゲームが眠ったら止めて、決めたボタンで起こす
 *   ・GBA の先読み（プリフェッチ）を強制的に入・切
 *   ・GB の HALT バグを切る（改造ソフト・自作ソフト向け）
 *   ・GB の電池セーブを最大の大きさに（容量を増やした改造ソフト向け）
 *   ・時計の進み方（速く・止める）
 *   ・自由に使える BIOS・起動 ROM（Cult-of-GBA BIOS・SameBoy の起動 ROM）を本物として扱う
 *   ・見つけた待機ループを渡す（次の起動から最初から軽く動かす）
 */
#ifndef COMPAT3_C_INCLUDED
#define COMPAT3_C_INCLUDED

#include <mgba/internal/gba/memory.h>
#include <mgba/internal/gba/io.h>
#include <mgba/internal/gba/input.h>

#ifndef GBA_REG
#define GBA_REG(R) (REG_ ## R >> 1)
#endif

int mgbaAndroidNoHaltBug = 0; /* gb.c（書き換えた写し）から読む */

/* ---------- 自由に使える起動 ROM を本物のチェックサムとして扱う ----------
 *   mGBA は GB の起動 ROM を CRC で見分けて機種を決めるので、SameBoy の起動 ROM（MIT ライセンス）を
 *   対応する本物の CRC に読み替える（gb.c の書き換えた写しから呼ぶ）。 */
uint32_t mgbaAndroidBiosAlias(uint32_t crc);
uint32_t mgbaAndroidBiosAlias(uint32_t crc) {
	switch (crc) {
	case 0x07A278D0u: return 0x59C8598Eu; /* SameBoy DMG → DMG */
	case 0x08F6FC29u: return 0xE6920754u; /* SameBoy MGB → MGB */
	case 0x4C866029u: return 0xEC8A83B9u; /* SameBoy SGB → SGB */
	case 0x3AD83B6Eu: return 0x53D0DD63u; /* SameBoy SGB2 → SGB2 */
	case 0x8113B4D8u: return 0x41884E46u; /* SameBoy CGB → CGB */
	case 0xE082C15Au: return 0xFFD6B0F1u; /* SameBoy AGB → AGB */
	default: return crc;
	}
}

#include "bgb.c"

static int c3Prefetch = -1;      /* -1 = ゲームのとおり、0 = 切、1 = 入 */
static int c3RtcSpeed = 100;     /* 時計の進み方（100 = ふつう、0 = 止める） */
static bool c3SramMax = false;
static bool c3SleepEnabled = true;
static atomic_bool c3Sleeping = false;
static struct mCoreCallbacks c3Callbacks;
static struct mCore* c3CallbacksCore = NULL;

static bool c3Parse(const char* k, const char* v) {
	if (!strcmp(k, "gbaPrefetch")) c3Prefetch = atoi(v);
	else if (!strcmp(k, "noHaltBug")) mgbaAndroidNoHaltBug = atoi(v) != 0;
	else if (!strcmp(k, "gbSramMax")) c3SramMax = atoi(v) != 0;
	else if (!strcmp(k, "rtcSpeed")) c3RtcSpeed = atoi(v);
	else if (!strcmp(k, "sleepMode")) c3SleepEnabled = atoi(v) != 0;
	else if (!strcmp(k, "bgbLink")) snprintf(bgbTarget, sizeof(bgbTarget), "%s", v);
	else if (!strcmp(k, "gameDebugLog")) atomic_store(&gameDebugLog, atoi(v) != 0);
	else return false;
	return true;
}

/* ---------- 時計の進み方 ---------- */
struct C3Rtc {
	struct mRTCSource d;
	int64_t baseMs;   /* 始めたときのゲームの時計（1970 年からのミリ秒） */
	int64_t startNs;
	int speed;
};
static struct C3Rtc c3Rtc;
static bool c3RtcStarted = false;

static time_t c3RtcUnixTime(struct mRTCSource* s) {
	struct C3Rtc* r = (struct C3Rtc*) s;
	int64_t elapsedMs = (nowNs() - r->startNs) / 1000000;
	return (time_t) ((r->baseMs + elapsedMs * r->speed / 100) / 1000);
}

/* applyRtc のあとに呼ぶ（ステートを読んだあとも呼ばれる） */
static void c3RtcApply(void) {
	if (!core || c3RtcSpeed == 100 || c3RtcSpeed < 0) {
		return;
	}
	if (!c3RtcStarted) {
		struct timespec ts;
		clock_gettime(CLOCK_REALTIME, &ts);
		memset(&c3Rtc, 0, sizeof(c3Rtc));
		c3Rtc.d.unixTime = c3RtcUnixTime;
		c3Rtc.baseMs = (int64_t) ts.tv_sec * 1000 + ts.tv_nsec / 1000000 + userRtcOffsetMs;
		c3Rtc.startNs = nowNs();
		c3Rtc.speed = c3RtcSpeed;
		c3RtcStarted = true;
		if (c3RtcSpeed == 0) {
			LOGI("時計を止めます（ゲームの中の時間が進みません）");
		} else {
			LOGI("時計を %d.%02d 倍の速さで進めます", c3RtcSpeed / 100, c3RtcSpeed % 100);
		}
	}
	core->rtc.custom = &c3Rtc.d;
	core->rtc.override = RTC_CUSTOM_START;
}

/* ---------- スリープ ---------- */
static void c3SleepCallback(void* context) {
	(void) context;
	if (!c3SleepEnabled) {
		return;
	}
	atomic_store(&c3Sleeping, true);
	LOGI("ゲームがスリープしました（起こすボタンを押すと戻ります）");
}

/* 眠っているあいだは true（フレームを進めない）。起こすボタンが押されたら false */
static bool c3SleepWait(void) {
	if (!atomic_load(&c3Sleeping)) {
		return false;
	}
	unsigned k = atomic_load(&keys);
	bool wake = false;
	pthread_mutex_lock(&coreLock);
	if (core && core->platform(core) == mPLATFORM_GBA) {
		struct GBA* gba = core->board;
		uint16_t cnt = gba->memory.io[GBA_REG(KEYCNT)];
		unsigned mask = cnt & 0x3FF;
		if (!mask) {
			mask = (1 << GBA_KEY_L) | (1 << GBA_KEY_R) | (1 << GBA_KEY_SELECT);
			cnt |= 0x8000;
		}
		wake = (cnt & 0x8000) ? (k & mask) == mask : (k & mask) != 0;
	} else {
		wake = k != 0; /* GB：どれかのボタン */
	}
	if (wake && core) {
		core->setKeys(core, k); /* ボタンの割り込みを起こす */
	}
	pthread_mutex_unlock(&coreLock);
	if (wake) {
		atomic_store(&c3Sleeping, false);
		LOGI("スリープから戻りました");
		return false;
	}
	return true;
}

/* ---------- 毎フレーム（runOneFrame の最初） ---------- */
static void c3BeforeFrame(void) {
	bgbPoll();
	if (c3Prefetch < 0 || core->platform(core) != mPLATFORM_GBA) {
		return;
	}
	struct GBA* gba = core->board;
	bool want = c3Prefetch != 0;
	if (gba->memory.prefetch != want) {
		/* ゲームから見える WAITCNT はそのままで、待ち時間の計算だけ変える */
		uint16_t w = gba->memory.io[GBA_REG(WAITCNT)];
		GBAAdjustWaitstates(gba, (uint16_t) ((w & ~0x4000) | (want ? 0x4000 : 0)));
	}
}

/* ---------- 起動したあと ---------- */
static void c3AfterLoad(void) {
	if (c3CallbacksCore != core) {
		memset(&c3Callbacks, 0, sizeof(c3Callbacks));
		c3Callbacks.sleep = c3SleepCallback;
		core->addCoreCallbacks(core, &c3Callbacks);
		c3CallbacksCore = core;
	}
	atomic_store(&c3Sleeping, false);
	if (core->platform(core) == mPLATFORM_GB && c3SramMax) {
		struct GB* gb = core->board;
		size_t want = 0;
		if (gb->memory.mbcType == GB_MBC5) want = 0x20000;      /* 16 バンク */
		else if (gb->memory.mbcType == GB_MBC3 || gb->memory.mbcType == GB_MBC3_RTC) want = 0x10000; /* MBC30 の 8 バンク */
		if (want && gb->sramSize < want) {
			LOGI("電池セーブを %u KB から %u KB に広げます（容量を増やした改造ソフト向け）", (unsigned) (gb->sramSize / 1024), (unsigned) (want / 1024));
			GBResizeSram(gb, want);
		}
	}
	if (mgbaAndroidNoHaltBug && core->platform(core) == mPLATFORM_GB) {
		LOGI("GB の HALT バグを再現しません");
	}
	c3RtcApply();
	if (bgbTarget[0] && !linkActive && !netActive && !rbActive) {
		bgbStart();
	}
}

static void c3Reset(void) {
	bgbStop();
	bgbTarget[0] = 0;
	c3Prefetch = -1;
	c3RtcSpeed = 100;
	c3SramMax = false;
	c3SleepEnabled = true;
	mgbaAndroidNoHaltBug = 0;
	c3RtcStarted = false;
	atomic_store(&c3Sleeping, false);
	c3CallbacksCore = NULL;
}

#endif
