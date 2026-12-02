/*
 * 通信ケーブルのロールバック（GB・GBC。第20弾）
 *
 *   ポケモンの交換・対戦のような「通信ケーブルを使うゲーム」を、離れた 2 人でロールバック通信で遊ぶ。
 *   2 台とも「1P のゲーム」と「2P のゲーム」の両方を動かし、ケーブルの代わりに、
 *   2 本のエミュレーターの間でバイトを受け渡す（1 つのスレッドで交互に少しずつ進めるので、毎回同じ結果になる）。
 *   ボタンだけを送り合い、届く前は予想して進め、外れたら両方のゲームを巻き戻して計算し直す。
 *
 *   ・部屋を作る人（1P）：自分のゲーム＋相手のゲーム（相手のセーブは、つないだときに送ってもらう。メモリーの中だけ）
 *   ・入る人（2P）　　　：相手のゲーム＋自分のゲーム（自分のセーブは自分のファイルに書かれる）
 *   どちらの画面・音も、自分のゲームのもの。
 *
 * rollback.c から #include される。
 */
#ifndef RBLINK_C_INCLUDED
#define RBLINK_C_INCLUDED

#include <mgba/internal/gb/gb.h>
#include <mgba/internal/gb/io.h>
#include <mgba/internal/gb/sio.h>
#include <mgba/internal/gb/serialize.h>

static bool rbLink = false;            /* 通信ケーブルのロールバック */
static char rbLinkRom[600];            /* 相手のゲームの ROM */
static struct mCore* rbLinkCore = NULL; /* 相手のゲーム */
static color_t* rbLinkVideo = NULL;
static struct mCore* rbP[2];           /* 0 = 1P のゲーム、1 = 2P のゲーム（どちらの端末でも同じ並び） */

struct RbLinkDrv { struct GBSIODriver d; int idx; };
static struct RbLinkDrv rbLinkDrv[2];

/* 受け渡しの途中（状態に一緒に入れる） */
struct RbLinkExtra {
	int64_t offset;          /* 2P の時刻 − 1P の時刻（はじめにそろえた差。32 ビットで一周） */
	uint8_t xferPending, xferMaster, xferMasterSB, pad;
	struct { uint8_t remainingBits, pendingSB, pad[2]; int32_t period; int32_t eventIn; } sio[2];
};
static struct RbLinkExtra rbLx;

static struct GB* rbGb(int i) { return rbP[i]->board; }
static uint32_t rbLinkTime(int i);

static uint8_t rbLinkWriteSC(struct GBSIODriver* driver, uint8_t value) {
	struct RbLinkDrv* d = (struct RbLinkDrv*) driver;
	int me = d->idx, other = me ^ 1;
#ifdef MGBA_TEST_HOST
	if (getenv("LINKDBG")) printf("SC[%d]=%02x other SC=%02x SB=%02x t=%lld/%lld\n", me, value, rbGb(other)->memory.io[GB_REG_SC], rbGb(other)->memory.io[GB_REG_SB], (long long) rbLinkTime(0), (long long) rbLinkTime(1));
#endif
	if (GBRegisterSCIsEnable(value) && GBRegisterSCIsShiftClock(value)) {
		/* こちらがクロックを出す側：相手が受ける用意をしていれば、相手のバイトを受け取る */
		struct GB* o = rbGb(other);
		uint8_t osc = o->memory.io[GB_REG_SC];
		if (GBRegisterSCIsEnable(osc) && !GBRegisterSCIsShiftClock(osc)) {
			d->d.p->pendingSB = o->memory.io[GB_REG_SB];
			rbLx.xferPending = 1;
			rbLx.xferMaster = (uint8_t) me;
			rbLx.xferMasterSB = rbGb(me)->memory.io[GB_REG_SB];
		} else {
			d->d.p->pendingSB = 0xFF; /* 相手が待っていない：何も来ない */
		}
	}
	return value;
}

static void rbLinkWriteSB(struct GBSIODriver* driver, uint8_t value) {
	(void) driver;
	(void) value;
}

static bool rbLinkDrvInit(struct GBSIODriver* driver) { (void) driver; return true; }
static void rbLinkDrvDeinit(struct GBSIODriver* driver) { (void) driver; }

/* クロックを出した側の 8 ビットが終わったら、受けた側にも届ける */
static void rbLinkCheck(void) {
	if (!rbLx.xferPending) return;
	struct GB* m = rbGb(rbLx.xferMaster);
	if (m->sio.remainingBits || GBRegisterSCIsEnable(m->memory.io[GB_REG_SC])) return;
	struct GB* s = rbGb(rbLx.xferMaster ^ 1);
	s->memory.io[GB_REG_SB] = rbLx.xferMasterSB;
#ifdef MGBA_TEST_HOST
	if (getenv("LINKDBG")) printf("done master=%d sb->%02x slave SC=%02x t=%lld/%lld\n", rbLx.xferMaster, rbLx.xferMasterSB, s->memory.io[GB_REG_SC], (long long) rbLinkTime(0), (long long) rbLinkTime(1));
#endif
	s->memory.io[GB_REG_SC] = GBRegisterSCClearEnable(s->memory.io[GB_REG_SC]);
	s->memory.io[GB_REG_IF] |= (1 << GB_IRQ_SIO);
	GBUpdateIRQs(s);
	rbLx.xferPending = 0;
}

/* その本の今の時刻（32 ビットで一周するので、差は符号つきで比べる。開発版の mGBA は全体の時刻を数えないため） */
static uint32_t rbLinkTime(int i) { return (uint32_t) mTimingCurrentTime(&rbGb(i)->timing); }

/* 1P のゲームの 1 フレームぶん、2 本を交互に少しずつ進める */
static void rbLinkRunFrame(void) {
	struct mCore* a = rbP[0];
	struct mCore* b = rbP[1];
	uint32_t f0 = a->frameCounter(a);
	int guard = 0;
	while (a->frameCounter(a) == f0 && guard++ < 2000000) {
		a->runLoop(a);
		rbLinkCheck();
		int g2 = 0;
		while ((int32_t) (rbLinkTime(1) - (uint32_t) rbLx.offset - rbLinkTime(0)) < 0 && g2++ < 100000) {
			b->runLoop(b);
			rbLinkCheck();
		}
	}
	/* 相手のゲームの音は使わない */
	struct mCore* other = rbLinkCore;
	if (other) {
#ifndef MGBA_DEV
		blip_clear(other->getAudioChannel(other, 0));
		blip_clear(other->getAudioChannel(other, 1));
#else
		mAudioBufferClear(other->getAudioBuffer(other));
#endif
	}
}

/* ---------- 状態（2 本ぶん＋受け渡しの途中） ---------- */
static size_t rbLinkStateSize(void) {
	return rbP[0]->stateSize(rbP[0]) + rbP[1]->stateSize(rbP[1]) + sizeof(struct RbLinkExtra);
}

static bool rbLinkSave(void* buf) {
	uint8_t* p = buf;
	size_t s0 = rbP[0]->stateSize(rbP[0]);
	if (!rbP[0]->saveState(rbP[0], p) || !rbP[1]->saveState(rbP[1], p + s0)) return false;
	struct RbLinkExtra x = rbLx;
	for (int i = 0; i < 2; ++i) {
		struct GB* g = rbGb(i);
		x.sio[i].remainingBits = (uint8_t) g->sio.remainingBits;
		x.sio[i].pendingSB = g->sio.pendingSB;
		x.sio[i].period = g->sio.period;
		x.sio[i].eventIn = mTimingIsScheduled(&g->timing, &g->sio.event) ? mTimingUntil(&g->timing, &g->sio.event) : -1;
	}
	memcpy(p + s0 + rbP[1]->stateSize(rbP[1]), &x, sizeof(x));
	return true;
}

static bool rbLinkLoad(const void* buf) {
	const uint8_t* p = buf;
	size_t s0 = rbP[0]->stateSize(rbP[0]);
	if (!rbP[0]->loadState(rbP[0], p) || !rbP[1]->loadState(rbP[1], p + s0)) return false;
	memcpy(&rbLx, p + s0 + rbP[1]->stateSize(rbP[1]), sizeof(rbLx));
	/* mGBA の GB の状態には、ケーブルの途中のビットが入っていないので、ここで戻す */
	for (int i = 0; i < 2; ++i) {
		struct GB* g = rbGb(i);
		g->sio.remainingBits = rbLx.sio[i].remainingBits;
		g->sio.pendingSB = rbLx.sio[i].pendingSB;
		g->sio.period = rbLx.sio[i].period;
		mTimingDeschedule(&g->timing, &g->sio.event);
		if (rbLx.sio[i].eventIn >= 0) mTimingSchedule(&g->timing, &g->sio.event, rbLx.sio[i].eventIn);
	}
	return true;
}

/* ---------- 準備・片づけ ---------- */
static void rbLinkAttach(void) {
	for (int i = 0; i < 2; ++i) {
		memset(&rbLinkDrv[i], 0, sizeof(rbLinkDrv[i]));
		rbLinkDrv[i].idx = i;
		rbLinkDrv[i].d.init = rbLinkDrvInit;
		rbLinkDrv[i].d.deinit = rbLinkDrvDeinit;
		rbLinkDrv[i].d.writeSB = rbLinkWriteSB;
		rbLinkDrv[i].d.writeSC = rbLinkWriteSC;
		GBSIOSetDriver(&rbGb(i)->sio, &rbLinkDrv[i].d);
	}
}

/* 相手のゲームを用意する（loadGame から。自分のゲームを読み込んだあと） */
static bool rbLinkPrepare(int role) {
	if (!rbLinkRom[0] || !core || core->platform(core) != mPLATFORM_GB) return false;
	struct VFile* rom = VFileOpen(rbLinkRom, O_RDONLY);
	if (!rom) return false;
	struct mCore* c = mCoreFindVF(rom);
	if (!c || c->platform(c) != mPLATFORM_GB || !c->init(c)) {
		rom->close(rom);
		return false;
	}
	mCoreInitConfig(c, NULL);
	/* 音量も本体と同じにする（音の計算の途中の値が状態に入るので、違うと 2 台でずれる） */
	struct mCoreOptions opts = { .useBios = true, .skipBios = true, .volume = 0x100 };
	mCoreConfigLoadDefaults(&c->config, &opts);
	mCoreLoadForeignConfig(c, &core->config);
	rbLinkVideo = calloc(MAX_W * MAX_H, sizeof(color_t));
	c->setVideoBuffer(c, rbLinkVideo, MAX_W);
	c->setAudioBufferSize(c, 0x4000);
	if (!c->loadROM(c, rom)) {
		mCoreConfigDeinit(&c->config);
		c->deinit(c);
		free(rbLinkVideo);
		rbLinkVideo = NULL;
		return false;
	}
	c->loadSave(c, VFileMemChunk(NULL, 0)); /* 相手のセーブはメモリーの中だけ */
	c->reset(c);
	rbLinkCore = c;
	rbP[0] = role == 0 ? core : c;
	rbP[1] = role == 0 ? c : core;
	rbLinkAttach();
	memset(&rbLx, 0, sizeof(rbLx));
	rbLink = true;
	LOGI("ロールバック通信：通信ケーブルでつなぎます（%s）", role == 0 ? "1P" : "2P");
	return true;
}

static void rbLinkStop(void) {
	if (rbLinkCore) {
		GBSIOSetDriver(&((struct GB*) rbLinkCore->board)->sio, NULL);
		rbLinkCore->unloadROM(rbLinkCore);
		mCoreConfigDeinit(&rbLinkCore->config);
		rbLinkCore->deinit(rbLinkCore);
		rbLinkCore = NULL;
	}
	if (rbLink && core && core->platform(core) == mPLATFORM_GB) GBSIOSetDriver(&((struct GB*) core->board)->sio, NULL);
	free(rbLinkVideo);
	rbLinkVideo = NULL;
	rbLink = false;
}

/* 相手のゲームの CRC（同じ組み合わせか確かめる） */
static uint32_t rbLinkCoreCrc(void) {
	uint32_t crc = 0;
	if (rbLinkCore) rbLinkCore->checksum(rbLinkCore, &crc, mCHECKSUM_CRC32);
	return rbLinkCore ? crc ^ ((uint32_t) rbLinkCore->platform(rbLinkCore) << 28) : 0; /* rbRomCrc と同じ形 */
}

/* 2 本の状態を 1 つに（[長さ 4][名前つきの状態] × 2） */
static void* rbNamedStateOf(struct mCore* c, size_t* size) {
	struct VFile* vf = VFileMemChunk(NULL, 0);
	if (!vf) return NULL;
	if (!mCoreSaveStateNamed(c, vf, SAVESTATE_SAVEDATA | SAVESTATE_RTC)) {
		vf->close(vf);
		return NULL;
	}
	*size = (size_t) vf->size(vf);
	void* data = malloc(*size ? *size : 1);
	vf->seek(vf, 0, SEEK_SET);
	if (data) vf->read(vf, data, *size);
	vf->close(vf);
	return data;
}

static bool rbLoadNamedInto(struct mCore* c, const void* data, size_t size, int flags) {
	struct VFile* vf = VFileMemChunk(data, size);
	bool ok = vf && mCoreLoadStateNamed(c, vf, flags);
	if (vf) vf->close(vf);
	return ok;
}

#endif
