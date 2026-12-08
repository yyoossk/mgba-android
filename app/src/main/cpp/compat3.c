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

/* v1.9.2：改造 ROM の互換性（gba/overrides.c の書き換えた写しから読む）
 *   mgbaAndroidRomOfficial：アプリの索引（No-Intro）で中身が一致した元のままの ROM なら 1
 *   ポケモンのゲームコード（Ruby AXV・Sapphire AXP・Emerald BPE・FireRed BPR・LeafGreen BPG の全地域） */
int mgbaAndroidRomOfficial = 0;
int mgbaAndroidPokemonCode(const char* code);
int mgbaAndroidPokemonCode(const char* code) {
	return !strncmp(code, "AXV", 3) || !strncmp(code, "AXP", 3) || !strncmp(code, "BPE", 3) ||
		!strncmp(code, "BPR", 3) || !strncmp(code, "BPG", 3);
}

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
#include "barcode.c"
#include "turbofile.c"
#include "ir.c"
#include "gbagpio.c"
#include "romflash.c"
#include "vbastate.c"
#include "boottest.c"
static char c3SavePath[512];
static void c3SetSavePath(const char* p) { snprintf(c3SavePath, sizeof(c3SavePath), "%s", p ? p : ""); }

static int c3Prefetch = -1;      /* -1 = ゲームのとおり、0 = 切、1 = 入 */
static int c3RtcSpeed = 100;     /* 時計の進み方（100 = ふつう、0 = 止める） */
static bool c3SramMax = false;
static bool c3SleepEnabled = true;
static int c3GbRamInit = 0;      /* GB の WRAM・HRAM の初期値：0 = mGBA のまま、1 = 00、2 = FF、3 = ランダム、4 = 実機風（00 と FF の縞） */
static int c3GbaRamInit = 0;     /* GBA の EWRAM・IWRAM の初期値：0 = mGBA のまま（00）、2 = FF、3 = ランダム */
static bool c3BiosFast = false;  /* BIOS の起動画面を見えないところで一瞬で走らせる */
static int64_t c3RtcTzFixed = INT64_MIN; /* 時計を固定したときの、最初のタイムゾーン（秒。GBA の時計用） */
static atomic_bool c3Sleeping = false;
static struct mCoreCallbacks c3Callbacks;
static struct mCore* c3CallbacksCore = NULL;

static bool c3Parse(const char* k, const char* v) {
	if (!strcmp(k, "gbaPrefetch")) c3Prefetch = atoi(v);
	else if (!strcmp(k, "noHaltBug")) mgbaAndroidNoHaltBug = atoi(v) != 0;
	else if (!strcmp(k, "romOfficial")) mgbaAndroidRomOfficial = atoi(v) != 0;
	else if (!strcmp(k, "gbSramMax")) c3SramMax = atoi(v) != 0;
	else if (!strcmp(k, "rtcSpeed")) c3RtcSpeed = atoi(v);
	else if (!strcmp(k, "sleepMode")) c3SleepEnabled = atoi(v) != 0;
	else if (!strcmp(k, "gbRamInit")) c3GbRamInit = atoi(v);
	else if (!strcmp(k, "gbaRamInit")) c3GbaRamInit = atoi(v);
	else if (!strcmp(k, "biosFast")) c3BiosFast = atoi(v) != 0;
	else if (!strcmp(k, "rtcTzFixed")) c3RtcTzFixed = strtoll(v, NULL, 10);
	else if (!strcmp(k, "barcodeBoy")) bcEnabled = atoi(v) != 0;
	else if (!strcmp(k, "turboFile")) tfEnabled = atoi(v) != 0;
	else if (!strcmp(k, "dmg07")) d7Enabled = atoi(v) != 0;
	else if (!strcmp(k, "irLink")) irEnabled = atoi(v) != 0;
#ifndef MGBA_DEV
	else if (!strcmp(k, "gbaGpioDevice")) gpDevice = atoi(v);
	else if (!strcmp(k, "soulDollPath")) snprintf(sdaPath, sizeof(sdaPath), "%s", v);
	else if (!strcmp(k, "mposId")) mposId = (uint16_t) strtoul(v, NULL, 0);
	else if (!strcmp(k, "romFlashIntel")) mgbaAndroidRomFlashIntel = atoi(v) != 0;
#endif
	else if (!strcmp(k, "turboFileCard")) tfCard = atoi(v) != 0;
	else if (!strcmp(k, "turboFileProtect")) tfProtect = atoi(v) != 0;
	else if (!strcmp(k, "turboFilePath")) snprintf(tfBase, sizeof(tfBase), "%s", v);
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

/* 今のタイムゾーン（UTC から東へ何秒） */
static int64_t c3TzNow(time_t t) {
	struct tm lt;
	localtime_r(&t, &lt);
	return (int64_t) lt.tm_gmtoff;
}

static time_t c3RtcUnixTime(struct mRTCSource* s) {
	struct C3Rtc* r = (struct C3Rtc*) s;
	int64_t elapsedMs = (nowNs() - r->startNs) / 1000000;
	time_t t = (time_t) ((r->baseMs + elapsedMs * r->speed / 100) / 1000);
	if (c3RtcTzFixed != INT64_MIN) {
		/* タイムゾーン・夏時間が変わっても、ゲームの中の時刻は動かさない（GBA の時計は端末の地域の時刻で数えるため） */
		t += (time_t) (c3RtcTzFixed - c3TzNow(t));
	}
	return t;
}

/* applyRtc のあとに呼ぶ（ステートを読んだあとも呼ばれる） */
static void c3RtcApply(void) {
	if (!core || ((c3RtcSpeed == 100 || c3RtcSpeed < 0) && c3RtcTzFixed == INT64_MIN)) {
		return;
	}
	if (c3RtcSpeed < 0) c3RtcSpeed = 100;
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
		} else if (c3RtcSpeed == 100) {
			LOGI("時計のタイムゾーンを固定します");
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
static int c3LastSaveType = -1;
static atomic_int c3SaveTypeChanges = 0; /* セーブの種類がゲームの途中で変わった回数（アプリがバックアップを取る） */

static void c3BeforeFrame(void) {
	rfFrame();
	bgbPoll();
	if (core->platform(core) == mPLATFORM_GBA) {
		struct GBA* gba = core->board;
		int t = (int) gba->memory.savedata.type;
		if (c3LastSaveType >= 0 && t != c3LastSaveType && c3LastSaveType != (int) SAVEDATA_AUTODETECT) {
			LOGI("セーブの種類がゲームの途中で変わりました（%d → %d）", c3LastSaveType, t);
			atomic_fetch_add(&c3SaveTypeChanges, 1);
		}
		c3LastSaveType = t;
	}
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

/* ---------- メモリーの初期値 ---------- */
#ifdef MGBA_DEV
#define C3_EWRAM_SIZE GBA_SIZE_EWRAM
#define C3_IWRAM_SIZE GBA_SIZE_IWRAM
#else
#define C3_EWRAM_SIZE SIZE_WORKING_RAM
#define C3_IWRAM_SIZE SIZE_WORKING_IRAM
#endif
static void c3Fill(uint8_t* p, size_t n, int mode) {
	uint32_t seed = (uint32_t) nowNs() | 1;
	for (size_t i = 0; i < n; ++i) {
		switch (mode) {
		case 1: p[i] = 0x00; break;
		case 2: p[i] = 0xFF; break;
		case 3: seed ^= seed << 13; seed ^= seed >> 17; seed ^= seed << 5; p[i] = (uint8_t) seed; break;
		case 4: p[i] = ((i >> 3) & 1) ? 0xFF : 0x00; break; /* 8 バイトごとの縞（DMG の実機によくある形） */
		default: return;
		}
	}
}

static void c3MemInit(void) {
	if (core->platform(core) == mPLATFORM_GB && c3GbRamInit > 0) {
		struct GB* gb = core->board;
		c3Fill(gb->memory.wram, GB_SIZE_WORKING_RAM, c3GbRamInit);
		c3Fill(gb->memory.hram, GB_SIZE_HRAM, c3GbRamInit);
		LOGI("GB の WRAM・HRAM の初期値を変えました（%d）", c3GbRamInit);
	} else if (core->platform(core) == mPLATFORM_GBA && c3GbaRamInit > 0) {
		struct GBA* gba = core->board;
		c3Fill((uint8_t*) gba->memory.wram, C3_EWRAM_SIZE, c3GbaRamInit);
		/* IWRAM の最後（割り込みの入口などを BIOS が使う所）は 0 のままにする */
		c3Fill((uint8_t*) gba->memory.iwram, C3_IWRAM_SIZE - 0x100, c3GbaRamInit);
		LOGI("GBA の EWRAM・IWRAM の初期値を変えました（%d）", c3GbaRamInit);
	}
}

/* BIOS の起動画面を見えないところで走らせ、ゲームの始まりまで進める（本物どおりの状態で、待ち時間なし） */
static void c3BiosFastRun(void) {
	if (!c3BiosFast) {
		return;
	}
	bool inBios = false;
	if (core->platform(core) == mPLATFORM_GBA) {
		struct GBA* gba = core->board;
		inBios = gba->memory.fullBios && (uint32_t) gba->cpu->gprs[ARM_PC] < 0x02000000;
	} else {
		struct GB* gb = core->board;
		inBios = gb->biosVf && !(gb->memory.romBase >= gb->memory.rom && gb->memory.romBase < gb->memory.rom + gb->memory.romSize);
	}
	if (!inBios) {
		return;
	}
	int n = 0;
	for (; n < 900; ++n) {
		core->runFrame(core);
		drainAudio(false);
		if (core->platform(core) == mPLATFORM_GBA) {
			struct GBA* gba = core->board;
			if ((uint32_t) gba->cpu->gprs[ARM_PC] >= 0x02000000) break;
		} else {
			struct GB* gb = core->board;
			/* 起動 ROM が外れた（ROM の先頭がカートリッジに戻った） */
			if (gb->memory.romBase >= gb->memory.rom && gb->memory.romBase < gb->memory.rom + gb->memory.romSize) break;
		}
	}
	LOGI("BIOS の起動画面を %d フレームで先に済ませました", n);
}

/* ---------- 第31弾：HuC3 のブザー（ロボポン など）----------
 *   ゲームが鳴らす命令を出したら、短い「ピッ」を音に混ぜる。本物の音の高さ・長さは調べきれていないので、
 *   4 種類の高さの短い音にしている（鳴ったことが分かるように）。 */
static void c3AlarmCallback(void* context) {
	(void) context;
	if (!atomic_load(&huc3BeepWanted) || !core || core->platform(core) != mPLATFORM_GB) return;
	struct GB* gb = core->board;
	int tone = gb->memory.mbcType == GB_HuC3 ? (gb->memory.mbcState.huc3.registers[GBHUC3_SPEAKER_TONE] & 3) : 0;
	atomic_store(&huc3BeepTone, tone);
	atomic_store(&huc3BeepLeft, SAMPLE_RATE / 7); /* 約 0.15 秒 */
	atomic_fetch_add(&huc3Beeps, 1);
}

/* ---------- 起動したあと ---------- */
static void c3AfterLoad(void) {
	if (c3CallbacksCore != core) {
		memset(&c3Callbacks, 0, sizeof(c3Callbacks));
		c3Callbacks.sleep = c3SleepCallback;
		c3Callbacks.alarm = c3AlarmCallback;
		core->addCoreCallbacks(core, &c3Callbacks);
		c3CallbacksCore = core;
	}
	atomic_store(&c3Sleeping, false);
	c3MemInit();
	c3BiosFastRun();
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
	} else if (bcEnabled && !linkActive && !netActive && !rbActive) {
		bcStart();
	} else if (tfEnabled && !linkActive && !netActive && !rbActive) {
		tfStart();
	}
	if (core->platform(core) == mPLATFORM_GBA) {
		gpStart();
		rfLoad(c3SavePath); /* バッテリーレス化した ROM の「ROM の中のセーブ」を戻す */
	}
}

/* 「リセット」のあと */
static void c3AfterReset(void) {
	c3MemInit();
	c3BiosFastRun();
}

static void c3Reset(void) {
	bgbStop();
	bcStop();
	bcEnabled = false;
	tfStop();
	tfEnabled = false;
	irReset();
	gpReset();
#ifndef MGBA_DEV
	mgbaAndroidRomFlashIntel = 0;
#endif
	d7Enabled = false;
	tfCard = true;
	tfProtect = false;
	bgbTarget[0] = 0;
	c3Prefetch = -1;
	c3RtcSpeed = 100;
	c3SramMax = false;
	c3SleepEnabled = true;
	mgbaAndroidNoHaltBug = 0;
	mgbaAndroidRomOfficial = 0;
	c3GbRamInit = 0;
	c3GbaRamInit = 0;
	c3BiosFast = false;
	c3RtcTzFixed = INT64_MIN;
	c3RtcStarted = false;
	c3LastSaveType = -1;
	atomic_store(&c3Sleeping, false);
	c3CallbacksCore = NULL;
}

#endif
