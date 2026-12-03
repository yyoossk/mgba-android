/*
 * mGBA for Android - 第29弾：互換性
 *   ヘッダー（ロゴ・チェックサム）が壊れた改造 ROM は、本物の BIOS・起動 ROM が止めてしまうので、
 *   起動画面を自動で飛ばす（BIOS を使う設定のときだけ）。
 *   mgba_jni.c から #include される（loadGame より前）。
 */
#ifndef COMPAT29_C_INCLUDED
#define COMPAT29_C_INCLUDED

static atomic_bool badHeaderSkip = true; /* 設定 */
static atomic_int badHeaderHits = 0;

/* GB の起動 ROM が確かめるロゴ（0x104〜0x133） */
static const uint8_t gbLogo[48] = {
	0xCE, 0xED, 0x66, 0x66, 0xCC, 0x0D, 0x00, 0x0B, 0x03, 0x73, 0x00, 0x83, 0x00, 0x0C, 0x00, 0x0D,
	0x00, 0x08, 0x11, 0x1F, 0x88, 0x89, 0x00, 0x0E, 0xDC, 0xCC, 0x6E, 0xE6, 0xDD, 0xDD, 0xD9, 0x99,
	0xBB, 0xBB, 0x67, 0x63, 0x6E, 0x0E, 0xEC, 0xCC, 0xDD, 0xDC, 0x99, 0x9F, 0xBB, 0xB9, 0x33, 0x3E,
};

/* 壊れていたら理由を返す（壊れていなければ NULL） */
static const char* romHeaderProblem(const uint8_t* h, size_t n, bool gba) {
	if (gba) {
		if (n < 0xC0) return NULL;
		uint8_t chk = 0;
		for (int i = 0xA0; i <= 0xBC; ++i) chk = (uint8_t) (chk - h[i]);
		chk = (uint8_t) (chk - 0x19);
		if (chk != h[0xBD]) return "ヘッダーの補数";
		bool same = true;
		unsigned sum = 0;
		for (int i = 0x04; i < 0xA0; ++i) {
			sum += h[i];
			if (h[i] != h[0x04]) same = false;
		}
		if (sum == 0 || same) return "ロゴ";
		return NULL;
	}
	if (n < 0x150) return NULL;
	if (memcmp(h + 0x104, gbLogo, 0x18) != 0) return "ロゴ"; /* GBC の起動 ROM は前半だけ見る */
	uint8_t x = 0;
	for (int i = 0x134; i <= 0x14C; ++i) x = (uint8_t) (x - h[i] - 1);
	if (x != h[0x14D]) return "ヘッダーのチェックサム";
	return NULL;
}

/* 読み込む前に呼ぶ（ROM の先頭を読んで、壊れていれば BIOS の起動画面を飛ばす設定にする） */
static void romHeaderCheck(struct VFile* rom) {
	if (!atomic_load(&badHeaderSkip) || !rom || !core) return;
	int useBios = 0, skipBios = 0;
	mCoreConfigGetIntValue(&core->config, "useBios", &useBios);
	mCoreConfigGetIntValue(&core->config, "skipBios", &skipBios);
	if (!useBios || skipBios) return;
	uint8_t h[0x150];
	memset(h, 0, sizeof(h));
	off_t pos = rom->seek(rom, 0, SEEK_CUR);
	rom->seek(rom, 0, SEEK_SET);
	ssize_t n = rom->read(rom, h, sizeof(h));
	rom->seek(rom, pos, SEEK_SET);
	if (n <= 0) return;
	const char* why = romHeaderProblem(h, (size_t) n, core->platform(core) == mPLATFORM_GBA);
	if (!why) return;
	mCoreConfigSetOverrideIntValue(&core->config, "skipBios", 1);
	atomic_fetch_add(&badHeaderHits, 1);
	LOGI("ROM の%sが壊れているので（改造 ROM など）、BIOS の起動画面を飛ばします（本物の BIOS では止まるため）", why);
}

#endif
