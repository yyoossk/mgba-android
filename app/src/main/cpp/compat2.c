/*
 * 互換性（カートリッジ）の追加
 *   ・GB のカートリッジの種類（MBC）を手で選ぶ（珍しい種類・非公式カートリッジも）
 *   ・ROM のヘッダーが壊れているときに種類を推測する（設定）
 *   ・GBA の ROM の大きさが半端なとき、残りを 0xFF か 0x00 で埋める（設定）
 *   ・Flash のメーカー（ID）を選ぶ、遊んでいる途中でセーブの種類を変えて保存し直す
 *   ・GB の時計（MBC3）を Android の時刻に合わせる
 *
 * mgba_jni.c から #include される。
 */
#ifndef COMPAT2_C_INCLUDED
#define COMPAT2_C_INCLUDED

#include <mgba/internal/defines.h>

uint16_t mgbaAndroidFlashId = 0; /* 0 = mGBA の決まり（64KB はパナソニック、128KB は三洋） */

/* GBA の Flash・EEPROM の書き込みにかかる時間（CMake で savedata.c の決まった値をこれに差し替える。第21弾）
 *   mGBA の決まり：セクター消去 30000 サイクル（約 1.8ms）・全体の消去は一瞬・EEPROM 115000 サイクル（約 6.9ms）
 *   本物どおり　 ：セクター消去 約 25ms・全体の消去 約 100ms（待ち時間を頼りにしているゲーム用） */
int mgbaAndroidFlashEraseCycles = 30000;
int mgbaAndroidFlashChipCycles = 0;
int mgbaAndroidEepromSettleCycles = 115000;

/* ---------- GB の MBC6（ネットでゲット）のフラッシュへの書き込み（第21弾） ----------
 * CMake で mbc.c の「まだない」書き込みをここへ回す。フラッシュは電池セーブの後ろにつながっている。
 * 書き込みの手順（JEDEC）：AA→5555、55→2AAA のあと、A0（1 バイト書く）／80・AA・55 のあと 30（セクター消去）・10（全部消去）／F0（戻す） */
static int mbc6Step = 0;
#define MBC6_SECTOR 0x10000
void mgbaAndroidMbc6Write(struct GB* gb, uint16_t address, uint8_t value);
void mgbaAndroidMbc6Write(struct GB* gb, uint16_t address, uint8_t value) {
	if (address < 0x4000 || address >= 0x8000) return; /* 書き込みを許す・出す側のレジスタ：いつも許すことにする */
	int half = (address & 0x2000) ? 1 : 0;
	bool isFlash = half ? gb->memory.mbcState.mbc6.flashBank1 : gb->memory.mbcState.mbc6.flashBank0;
	if (!isFlash || gb->sramSize < GB_SIZE_MBC6_FLASH) return;
	uint8_t* base = gb->memory.sram + gb->sramSize - GB_SIZE_MBC6_FLASH;
	uint8_t* bank = half ? gb->memory.romBank1 : gb->memory.romBank;
	if (bank < base || bank >= base + GB_SIZE_MBC6_FLASH) return;
	size_t chip = (size_t) (bank - base) + (address & 0x1FFF);
	if (chip >= GB_SIZE_MBC6_FLASH) return;
	unsigned cmd = (unsigned) (chip & 0x7FFF);
	if (value == 0xF0) {
		mbc6Step = 0;
		return;
	}
	switch (mbc6Step) {
	case 0: mbc6Step = (cmd == 0x5555 && value == 0xAA) ? 1 : 0; break;
	case 1: mbc6Step = (cmd == 0x2AAA && value == 0x55) ? 2 : 0; break;
	case 2:
		if (cmd == 0x5555 && value == 0xA0) mbc6Step = 10;
		else if (cmd == 0x5555 && value == 0x80) mbc6Step = 3;
		else mbc6Step = 0;
		break;
	case 3: mbc6Step = (cmd == 0x5555 && value == 0xAA) ? 4 : 0; break;
	case 4: mbc6Step = (cmd == 0x2AAA && value == 0x55) ? 5 : 0; break;
	case 5:
		if (value == 0x10 && cmd == 0x5555) {
			memset(base, 0xFF, GB_SIZE_MBC6_FLASH);
			gb->sramDirty |= mSAVEDATA_DIRT_NEW;
		} else if (value == 0x30) {
			memset(base + (chip & ~(size_t) (MBC6_SECTOR - 1)), 0xFF, MBC6_SECTOR);
			gb->sramDirty |= mSAVEDATA_DIRT_NEW;
		}
		mbc6Step = 0;
		break;
	case 10:
		base[chip] &= value; /* フラッシュは 1 を 0 にしかできない */
		gb->sramDirty |= mSAVEDATA_DIRT_NEW;
		mbc6Step = 0;
		break;
	default:
		mbc6Step = 0;
		break;
	}
}

int mgbaAndroidClockPct = 100;      /* オーバークロック（100 = 実機と同じ） */
int mgbaAndroidClockRest = 0;       /* オーバークロックで割り切れなかった分（次に持ち越す） */
int mgbaAndroidGbLineObj = 10;      /* GB の 1 行に描くスプライトの数（10 = 実機） */
int mgbaAndroidNoSpriteLimit = 0;   /* GBA の 1 行の OBJ の処理時間の上限をなくす */
int mgbaAndroidGbaHiRes = 0;        /* GBA の音をいつも最高の細かさ（262144Hz）で作る */
int mgbaAndroidDsSmooth = 0;        /* GBA の 8bit の音をなめらかにつなぐ */

static int userMbc = -1;          /* -1 = 自動 */
static bool repairHeader = true;  /* 設定：ヘッダーが壊れていたら推測する */
static int romPad = 0;            /* 0 = そのまま、1 = 0xFF で埋める、2 = 0x00 で埋める */
static bool rtcAlign = false;     /* 設定：GB の時計を起動のたびに Android の時刻に合わせる */

static bool compat2Parse(const char* k, const char* v) {
	if (!strcmp(k, "gbMbc")) userMbc = (int) strtol(v, NULL, 0);
	else if (!strcmp(k, "repairHeader")) repairHeader = atoi(v) != 0;
	else if (!strcmp(k, "romPad")) romPad = !strcmp(v, "ff") ? 1 : !strcmp(v, "00") ? 2 : 0;
	else if (!strcmp(k, "flashId")) mgbaAndroidFlashId = (uint16_t) strtoul(v, NULL, 16);
	else if (!strcmp(k, "rtcAlign")) rtcAlign = atoi(v) != 0;
	else if (!strcmp(k, "overclock")) {
		int p = atoi(v);
		mgbaAndroidClockPct = p < 100 ? 100 : p > 400 ? 400 : p;
		mgbaAndroidClockRest = 0;
	}
	else if (!strcmp(k, "noSpriteLimit")) {
		mgbaAndroidNoSpriteLimit = atoi(v) != 0;
		mgbaAndroidGbLineObj = mgbaAndroidNoSpriteLimit ? 40 : 10;
	}
	else if (!strcmp(k, "gbaHiRes")) mgbaAndroidGbaHiRes = atoi(v) != 0;
	else if (!strcmp(k, "dsSmooth")) mgbaAndroidDsSmooth = atoi(v) != 0;
	else if (!strcmp(k, "saveTiming")) {
		bool real = atoi(v) != 0;
		mgbaAndroidFlashEraseCycles = real ? 419430 : 30000;     /* 25ms */
		mgbaAndroidFlashChipCycles = real ? 1677722 : 0;         /* 100ms */
		mgbaAndroidEepromSettleCycles = real ? 140000 : 115000;  /* 約 8.3ms */
	}
	else return false;
	return true;
}

static void compat2Reset(void) {
	userMbc = -1;
	repairHeader = true;
	romPad = 0;
	mgbaAndroidFlashId = 0;
	rtcAlign = false;
	mgbaAndroidFlashEraseCycles = 30000;
	mgbaAndroidFlashChipCycles = 0;
	mgbaAndroidEepromSettleCycles = 115000;
	mbc6Step = 0;
	mgbaAndroidClockPct = 100;
	mgbaAndroidClockRest = 0;
	mgbaAndroidGbLineObj = 10;
	mgbaAndroidNoSpriteLimit = 0;
	mgbaAndroidGbaHiRes = 0;
	mgbaAndroidDsSmooth = 0;
}

/* GBA の ROM の大きさが 2 のべき乗でないとき、残りを埋めた写しを作る（読めなければ元のまま） */
static struct VFile* compat2PadRom(struct VFile* vf) {
	if (!romPad || !vf) return vf;
	ssize_t size = vf->size(vf);
	if (size <= 0xC0 || size > 32 * 1024 * 1024) return vf;
	uint8_t head[0xC0];
	vf->seek(vf, 0, SEEK_SET);
	if (vf->read(vf, head, sizeof(head)) != (ssize_t) sizeof(head) || head[0xB2] != 0x96) {
		vf->seek(vf, 0, SEEK_SET);
		return vf; /* GBA の ROM ではない */
	}
	size_t pow2 = 1;
	while (pow2 < (size_t) size) pow2 <<= 1;
	if (pow2 == (size_t) size) {
		vf->seek(vf, 0, SEEK_SET);
		return vf;
	}
	uint8_t* buf = malloc(pow2);
	if (!buf) {
		vf->seek(vf, 0, SEEK_SET);
		return vf;
	}
	memset(buf, romPad == 1 ? 0xFF : 0x00, pow2);
	vf->seek(vf, 0, SEEK_SET);
	ssize_t got = vf->read(vf, buf, (size_t) size);
	struct VFile* out = got == size ? VFileMemChunk(buf, pow2) : NULL;
	free(buf);
	if (!out) {
		vf->seek(vf, 0, SEEK_SET);
		return vf;
	}
	LOGI("ROM の大きさ（%zd バイト）を %zu バイトに埋めました", size, pow2);
	vf->close(vf);
	return out;
}

/* カートリッジの種類（GB の 0x147）として知られている値か */
static bool compat2KnownCartType(uint8_t t) {
	static const uint8_t known[] = { 0x00, 0x01, 0x02, 0x03, 0x05, 0x06, 0x08, 0x09, 0x0B, 0x0C, 0x0D, 0x0F, 0x10, 0x11, 0x12, 0x13,
	                                 0x19, 0x1A, 0x1B, 0x1C, 0x1D, 0x1E, 0x20, 0x22, 0xFC, 0xFD, 0xFE, 0xFF };
	for (size_t i = 0; i < sizeof(known); ++i) if (known[i] == t) return true;
	return false;
}

/* 読み込んだ直後・リセットのあと */
static void compat2Apply(void) {
	if (!core || core->platform(core) != mPLATFORM_GB) return;
	struct GB* gb = core->board;
	int mbc = userMbc;
	if (mbc < 0 && repairHeader && gb->memory.rom && gb->pristineRomSize > 0x150) {
		uint8_t t = gb->memory.rom[0x147];
		if (!compat2KnownCartType(t) || (t == 0x00 && gb->pristineRomSize > 0x8000)) {
			/* ヘッダーの種類が壊れている：大きさから推測（32KB より大きければバンク切り替えが要る） */
			mbc = gb->pristineRomSize > 0x8000 ? GB_MBC5 : GB_MBC_NONE;
			LOGI("ROM のヘッダーのカートリッジの種類（0x%02X）が正しくないので、%s として動かします", t, mbc == GB_MBC5 ? "MBC5" : "ROM のみ");
		}
	}
	if (mbc >= 0) {
		struct GBCartridgeOverride ov;
		memset(&ov, 0, sizeof(ov));
		ov.model = GB_MODEL_AUTODETECT;
		ov.mbc = (enum GBMemoryBankControllerType) mbc;
		GBOverrideApply(gb, &ov);
		LOGI("カートリッジの種類を 0x%X にしました", mbc);
	}
}

/* GB（MBC3）の時計を今の Android の時刻に合わせる（日の数はそのまま）。合わせたら true */
static bool compat2AlignRtc(void) {
	if (!core || core->platform(core) != mPLATFORM_GB) return false;
	struct GB* gb = core->board;
	if (gb->memory.mbcType != GB_MBC3_RTC && !(gb->memory.mbcType == GB_MBC3 && gb->memory.rom && (gb->memory.rom[0x147] == 0x0F || gb->memory.rom[0x147] == 0x10))) {
		return false;
	}
	time_t now = time(NULL);
	struct tm lt;
	localtime_r(&now, &lt);
	gb->memory.rtcRegs[0] = (uint8_t) lt.tm_sec;
	gb->memory.rtcRegs[1] = (uint8_t) lt.tm_min;
	gb->memory.rtcRegs[2] = (uint8_t) lt.tm_hour;
	gb->memory.rtcLastLatch = now;
	LOGI("GB の時計を %02d:%02d に合わせました", lt.tm_hour, lt.tm_min);
	return true;
}

static void compat2AfterLoad(void) {
	compat2Apply();
	if (rtcAlign) compat2AlignRtc();
}

#endif
