/*
 * mGBA for Android - バッテリーレス化した ROM の「ROM の中のセーブ」を残す（第28弾）
 *   ROM のフラッシュに書いた 4KB ごとを、電池セーブの横の「.romflash」ファイルに残し、次に起動したとき ROM に戻す。
 *   形：[番地 4 バイト][長さ 4 バイト][中身] のくり返し。安定版だけ（backport/src/gba/memory.c）。
 *   compat3.c から #include される。
 */
#ifndef ROMFLASH_C_INCLUDED
#define ROMFLASH_C_INCLUDED

#ifndef MGBA_DEV
extern int mgbaAndroidRomFlashWrites;
extern int mgbaAndroidRomFlashIntel;
int mgbaAndroidRomFlashDirtyPage(int after);
void mgbaAndroidRomFlashReset(void);
void mgbaAndroidRomFlashApply(struct GBA* gba, uint32_t off, const void* data, uint32_t len);

static char rfPath[600];
static int rfSavedWrites = 0;
static int rfQuietFrames = 0;

static void rfLoad(const char* savePath) {
	mgbaAndroidRomFlashReset();
	rfSavedWrites = 0;
	rfPath[0] = 0;
	if (!savePath || !savePath[0] || !core || core->platform(core) != mPLATFORM_GBA) return;
	snprintf(rfPath, sizeof(rfPath), "%s.romflash", savePath);
	FILE* f = fopen(rfPath, "rb");
	if (!f) return;
	uint8_t hdr[8];
	static uint8_t buf[0x10000];
	int n = 0;
	while (fread(hdr, 1, 8, f) == 8) {
		uint32_t off = hdr[0] | (hdr[1] << 8) | (hdr[2] << 16) | ((uint32_t) hdr[3] << 24);
		uint32_t len = hdr[4] | (hdr[5] << 8) | (hdr[6] << 16) | ((uint32_t) hdr[7] << 24);
		if (len == 0 || len > sizeof(buf) || fread(buf, 1, len, f) != len) break;
		/* 番地は無検査で渡さない：off + len は回り込みうるので、len（<= sizeof(buf) <= SIZE_CART0 確定済み）を使い
		 * SIZE_CART0 - len と比べる。範囲外のエントリは中身を読み終えた後なので読み飛ばして次へ進む。
		 * 適用側（memory.c）にも同じ歯止めがある（二重防御）。 */
		if (off > (uint32_t) SIZE_CART0 - len) continue;
		mgbaAndroidRomFlashApply(core->board, off, buf, len);
		++n;
	}
	fclose(f);
	if (n) LOGI("ROM の中のセーブを戻しました（%d か所）", n);
}

static void rfSave(void) {
	if (!rfPath[0] || mgbaAndroidRomFlashWrites == rfSavedWrites || !core || core->platform(core) != mPLATFORM_GBA) return;
	struct GBA* gba = core->board;
	char tmp[620];
	snprintf(tmp, sizeof(tmp), "%s.tmp", rfPath);
	FILE* f = fopen(tmp, "wb");
	if (!f) return;
	int n = 0;
	for (int p = mgbaAndroidRomFlashDirtyPage(-1); p >= 0; p = mgbaAndroidRomFlashDirtyPage(p)) {
		uint32_t off = (uint32_t) p * 0x1000, len = 0x1000;
		if (off + len > gba->memory.romSize) continue;
		uint8_t hdr[8] = { (uint8_t) off, (uint8_t) (off >> 8), (uint8_t) (off >> 16), (uint8_t) (off >> 24), (uint8_t) len, (uint8_t) (len >> 8), 0, 0 };
		fwrite(hdr, 1, 8, f);
		fwrite(((uint8_t*) gba->memory.rom) + off, 1, len, f);
		++n;
	}
	bool ok = fflush(f) == 0;
	fclose(f);
	if (ok && rename(tmp, rfPath) == 0) {
		rfSavedWrites = mgbaAndroidRomFlashWrites;
		LOGI("ROM の中のセーブを残しました（%d KB）", n * 4);
	}
}

/* 毎フレーム：書くのが 1 秒止まったら残す */
static void rfFrame(void) {
	if (mgbaAndroidRomFlashWrites == rfSavedWrites) { rfQuietFrames = 0; return; }
	static int lastWrites = 0;
	if (mgbaAndroidRomFlashWrites != lastWrites) { lastWrites = mgbaAndroidRomFlashWrites; rfQuietFrames = 0; return; }
	if (++rfQuietFrames >= 60) { rfSave(); rfQuietFrames = 0; }
}
#else
static void rfLoad(const char* savePath) { (void) savePath; }
static void rfSave(void) {}
static void rfFrame(void) {}
#endif

#endif
