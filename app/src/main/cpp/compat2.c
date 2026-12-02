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

uint16_t mgbaAndroidFlashId = 0; /* 0 = mGBA の決まり（64KB はパナソニック、128KB は三洋） */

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
	else return false;
	return true;
}

static void compat2Reset(void) {
	userMbc = -1;
	repairHeader = true;
	romPad = 0;
	mgbaAndroidFlashId = 0;
	rtcAlign = false;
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
