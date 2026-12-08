/*
 * 色・残像まわり（第18弾）
 *
 *   ・GBC の起動時のボタンで色を選ぶ（本物の GBC と同じく、モノクロのゲームを始めるときに
 *     十字キー（と A・B）を押したままにすると、その組み合わせの色になる。BIOS がなくても使える）
 *   ・SGB の色をゲームごとに覚える（SGB で遊んだときにゲームが決めた色を覚えておき、
 *     GB・GBC で遊ぶときにもその色で表示する）
 *   ・GB の液晶の残像を再現する（点が黒くなるのは速く、白に戻るのは遅い。点ごとに少しずつ追いかける）
 *   ・液晶の色の種類（ゲームの機種に合わせる／GBA の液晶／GBC の液晶）
 *
 * mgba_jni.c から #include される（compat2.c のあと）。
 */
#ifndef GBEXTRA_C_INCLUDED
#define GBEXTRA_C_INCLUDED

#include <mgba/internal/gb/gb.h>
#include <mgba/internal/gb/video.h>
#include <mgba/internal/gb/overrides.h>

static bool gbxBootCombo = true;     /* 設定：起動時のボタンで色を選ぶ */
static bool gbxSgbRemember = false;  /* 設定：SGB の色を覚えて GB・GBC でも使う */
static atomic_int colorTarget = 0;   /* 設定：0 = ゲームの機種に合わせる、1 = GBA の液晶、2 = GBC の液晶 */
static char gbxSgbPath[600];         /* 覚えた SGB の色のファイル */

static int gbxComboFrames = 0;       /* あと何フレーム、ボタンを見るか */
static int gbxComboHeld = 0;         /* 同じ組み合わせを押し続けているフレーム数 */
static unsigned gbxComboLast = 0;
static atomic_bool gbxSuppress = false; /* 色を選んだボタンを、離すまでゲームに渡さない */
static atomic_int gbxComboChosen = -1;

/* ---------- 液晶の色の種類 ---------- */
/* 0 = 補正なし、1 = GBA の液晶、2 = GBC の液晶
 *   GBA のゲーム：GBA の液晶
 *   GB・GBC のゲーム：動かしている機種で決める（v1.9.1）
 *     ゲームボーイカラー（SCGB を含む）→ GBC の液晶、ゲームボーイアドバンス → GBA の液晶
 *     モノクロ・ポケット・スーパーゲームボーイ → 補正なし（白黒の色はもう本物の色。SGB はテレビに映すので液晶ではない）
 *   設定で GBA・GBC の液晶を選んだときは、色のある機種でだけそれを使う */
/* v1.11.12：白黒のソフトを GBC（1）・GBA（2）の色づけで動かしている（mGBA の中では白黒の機種になるため、液晶の色の式を本体に合わせる） */
static atomic_int gbxColorized;

static float colorKindNow(void) {
	if (!atomic_load(&colorMode) || !core) return 0.f;
	int t = atomic_load(&colorTarget);
	if (core->platform(core) == mPLATFORM_GB) {
		struct GB* gb = core->board;
		int cz = atomic_load(&gbxColorized);
		if (gb->model < GB_MODEL_CGB && !cz) return 0.f; /* DMG・MGB・SGB・SGB2 */
		if (gb->model < GB_MODEL_CGB) {
			if (t == 1) return 1.f;
			if (t == 2) return 2.f;
			return cz == 2 ? 1.f : 2.f;
		}
		if (t == 1) return 1.f;
		if (t == 2) return 2.f;
		return gb->model == GB_MODEL_AGB ? 1.f : 2.f;
	}
	if (t == 2) return 2.f;
	return 1.f;
}

/* ---------- モノクロのゲームか ---------- */
static bool gbxIsMonoGame(void) {
	if (!core || core->platform(core) != mPLATFORM_GB) return false;
	struct GB* gb = core->board;
	if (!gb->memory.rom || gb->memory.romSize < 0x150) return false;
	return !(gb->memory.rom[0x143] & 0x80);
}

/* 12 色（RGB888）を今の画面に入れる */
static void gbxApplyColors(const uint32_t* colors) {
	struct GB* gb = core->board;
	struct GBVideo* video = &gb->video;
	for (int i = 0; i < 12; ++i) GBVideoSetPalette(video, (unsigned) i, colors[i]);
	if (gb->model >= GB_MODEL_CGB) {
		/* GBC 本体でモノクロのゲーム：背景の 0 番・スプライトの 0・1 番を使う */
		static const int slot[12] = { 0, 1, 2, 3, 32, 33, 34, 35, 36, 37, 38, 39 };
		for (int i = 0; i < 12; ++i) {
			video->palette[slot[i]] = video->dmgPalette[i];
			video->renderer->writePalette(video->renderer, slot[i], video->palette[slot[i]]);
		}
	} else {
		/* GB 本体：今のパレットのレジスタで色を入れ直す */
		GBVideoWritePalette(video, GB_REG_BGP, gb->memory.io[GB_REG_BGP]);
		GBVideoWritePalette(video, GB_REG_OBP0, gb->memory.io[GB_REG_OBP0]);
		GBVideoWritePalette(video, GB_REG_OBP1, gb->memory.io[GB_REG_OBP1]);
	}
}

/* ---------- 起動時のボタンで色を選ぶ ---------- */
/* 十字キー（↑↓←→）と A・B の組み合わせ → mGBA の色の一覧の番号（GBC 本体と同じ組み合わせ） */
static int gbxComboPreset(unsigned k) {
	int base;
	if (k & 0x40) base = 4;        /* ↑：茶 */
	else if (k & 0x80) base = 7;   /* ↓：淡い黄 */
	else if (k & 0x20) base = 10;  /* ←：青 */
	else if (k & 0x10) base = 13;  /* →：緑 */
	else return -1;
	if (k & 0x01) return base + 1; /* A */
	if (k & 0x02) return base + 2; /* B */
	return base;
}

static void gbxComboStart(void) {
	gbxComboFrames = 0;
	gbxComboHeld = 0;
	gbxComboLast = 0;
	atomic_store(&gbxSuppress, false);
	atomic_store(&gbxComboChosen, -1);
	if (gbxBootCombo && gbxIsMonoGame()) {
		gbxComboFrames = 120; /* 約 2 秒（本物の GBC のロゴが出ている間くらい） */
	}
}

/* ゲームに渡すボタン（色を選んだボタンは、離すまで渡さない） */
static unsigned gbxKeys(unsigned k) {
	if (atomic_load(&gbxSuppress)) return 0;
	return k;
}

/* ---------- SGB の色を覚える ---------- */
#define GBX_SGB_SLOTS 16
static uint16_t gbxSgbPal[GBX_SGB_SLOTS][4];
static unsigned gbxSgbCount[GBX_SGB_SLOTS];
static int gbxSgbTick = 0;

static void gbxSgbSample(void) {
	struct GB* gb = core->board;
	if (!(gb->model & GB_MODEL_SGB)) return;
	const uint16_t* p = gb->video.palette;
	/* まだゲームが色を決めていない（白黒のまま）ときは数えない */
	if (p[0] == 0x7FFF && p[1] == 0x56B5 && p[2] == 0x294A && p[3] == 0x0000) return;
	if (!p[0] && !p[1] && !p[2] && !p[3]) return;
	int empty = -1, least = 0;
	for (int i = 0; i < GBX_SGB_SLOTS; ++i) {
		if (gbxSgbCount[i] && !memcmp(gbxSgbPal[i], p, sizeof(gbxSgbPal[i]))) {
			++gbxSgbCount[i];
			return;
		}
		if (!gbxSgbCount[i] && empty < 0) empty = i;
		if (gbxSgbCount[i] < gbxSgbCount[least]) least = i;
	}
	int slot = empty >= 0 ? empty : least;
	memcpy(gbxSgbPal[slot], p, sizeof(gbxSgbPal[slot]));
	gbxSgbCount[slot] = 1;
}

/* いちばん長く使われていた色を書き出す */
static void gbxSgbSave(void) {
	if (!gbxSgbPath[0]) return;
	int best = -1;
	for (int i = 0; i < GBX_SGB_SLOTS; ++i) {
		if (gbxSgbCount[i] && (best < 0 || gbxSgbCount[i] > gbxSgbCount[best])) best = i;
	}
	if (best < 0 || gbxSgbCount[best] < 4) return; /* 少ししか遊んでいない */
	char tmp[620];
	snprintf(tmp, sizeof(tmp), "%s.tmp", gbxSgbPath);
	FILE* f = fopen(tmp, "w");
	if (!f) return;
	fprintf(f, "%04x %04x %04x %04x\n", gbxSgbPal[best][0], gbxSgbPal[best][1], gbxSgbPal[best][2], gbxSgbPal[best][3]);
	fclose(f);
	rename(tmp, gbxSgbPath);
	LOGI("SGB の色を覚えました（GB・GBC で遊ぶときにも使います）");
}

static uint32_t gbxRgb5To8(uint16_t c) {
	uint32_t r = c & 0x1F, g = (c >> 5) & 0x1F, b = (c >> 10) & 0x1F;
	r = (r << 3) | (r >> 2);
	g = (g << 3) | (g >> 2);
	b = (b << 3) | (b >> 2);
	return (r << 16) | (g << 8) | b;
}

/* 起動前：覚えた SGB の色を、モノクロの色として設定する（読み込めたら true） */
static bool gbxSgbApplyConfig(void) {
	if (!gbxSgbRemember || !gbxSgbPath[0]) return false;
	FILE* f = fopen(gbxSgbPath, "r");
	if (!f) return false;
	unsigned c[4];
	int n = fscanf(f, "%x %x %x %x", &c[0], &c[1], &c[2], &c[3]);
	fclose(f);
	if (n != 4) return false;
	for (int i = 0; i < 12; ++i) {
		char key[16];
		snprintf(key, sizeof(key), "gb.pal[%d]", i);
		mCoreConfigSetUIntValue(&core->config, key, gbxRgb5To8((uint16_t) c[i & 3]));
	}
	return true;
}

/* ---------- GB の液晶の残像 ---------- */
static uint16_t* gbxGhostAcc = NULL;   /* 点ごと・色ごとの今の明るさ（× 256） */
static color_t* gbxGhostOut = NULL;
static bool gbxGhostPrimed = false;

static void gbxGhostReset(void) {
	gbxGhostPrimed = false;
}

static const color_t* lcdGhost(const color_t* src, bool newFrame) {
	if (atomic_load(&ghostLevel) != 4) {
		gbxGhostPrimed = false;
		return src;
	}
	if (!gbxGhostAcc) {
		gbxGhostAcc = calloc((size_t) MAX_W * MAX_H * 3, sizeof(uint16_t));
		gbxGhostOut = calloc((size_t) MAX_W * MAX_H, sizeof(color_t));
		if (!gbxGhostAcc || !gbxGhostOut) {
			free(gbxGhostAcc);
			free(gbxGhostOut);
			gbxGhostAcc = NULL;
			gbxGhostOut = NULL;
			return src;
		}
	}
	if (!newFrame && gbxGhostPrimed) return gbxGhostOut;
	unsigned w = vidW, h = vidH;
	/* 暗くなる（点が付く）のは速く、明るくなる（点が消える）のは遅い */
	const unsigned kDark = 150, kLight = 70; /* 1 フレームで差の何 / 256 を追うか */
	for (unsigned y = 0; y < h; ++y) {
		const uint8_t* s = (const uint8_t*) (src + (size_t) y * MAX_W);
		uint8_t* o = (uint8_t*) (gbxGhostOut + (size_t) y * MAX_W);
		uint16_t* a = gbxGhostAcc + (size_t) y * MAX_W * 3;
		for (unsigned x = 0; x < w; ++x) {
			for (int c = 0; c < 3; ++c) {
				int target = s[x * 4 + c] << 8;
				int cur = a[x * 3 + c];
				if (!gbxGhostPrimed) {
					cur = target;
				} else {
					int d = target - cur;
					cur += d * (int) (d < 0 ? kDark : kLight) / 256;
					if ((d > 0 && cur > target) || (d < 0 && cur < target)) cur = target;
				}
				a[x * 3 + c] = (uint16_t) cur;
				o[x * 4 + c] = (uint8_t) ((cur + 128) >> 8 > 255 ? 255 : (cur + 128) >> 8);
			}
			o[x * 4 + 3] = 0xFF;
		}
	}
	gbxGhostPrimed = true;
	return gbxGhostOut;
}

/* ---------- 毎フレーム（runOneFrame のあと） ---------- */
static void gbxFrame(unsigned rawKeys) {
	if (!core) return;
	if (atomic_load(&gbxSuppress) && !(rawKeys & 0xF3)) {
		atomic_store(&gbxSuppress, false);
	}
	if (gbxComboFrames > 0) {
		--gbxComboFrames;
		if (rbActive || netActive || linkActive) {
			gbxComboFrames = 0; /* 通信中は相手とずれるので使わない */
		} else {
			int preset = gbxComboPreset(rawKeys);
			if (preset >= 0 && rawKeys == gbxComboLast) {
				if (++gbxComboHeld >= 3) {
					const struct GBColorPreset* presets;
					size_t count = GBColorPresetList(&presets);
					if ((size_t) preset < count) {
						uint32_t colors[12];
						for (int i = 0; i < 12; ++i) colors[i] = presets[preset].colors[i] & 0xFFFFFF;
						gbxApplyColors(colors);
						atomic_store(&gbxComboChosen, preset);
						atomic_store(&gbxSuppress, true);
						LOGI("起動時のボタンで色を選びました：%s", presets[preset].name);
					}
					gbxComboFrames = 0;
				}
			} else {
				gbxComboHeld = 0;
			}
			gbxComboLast = rawKeys;
		}
	}
	if (gbxSgbRemember && core->platform(core) == mPLATFORM_GB && ++gbxSgbTick >= 30) {
		gbxSgbTick = 0;
		gbxSgbSample();
	}
}

/* ---------- 設定・読み込み・終わり ---------- */
static bool gbxParse(const char* k, const char* v) {
	if (!strcmp(k, "gbcBootCombo")) {
		gbxBootCombo = atoi(v) != 0;
	} else if (!strcmp(k, "sgbRemember")) {
		gbxSgbRemember = atoi(v) != 0;
	} else if (!strcmp(k, "colorTarget")) {
		atomic_store(&colorTarget, atoi(v));
	} else if (!strcmp(k, "colorFormula")) {
		atomic_store(&colorFormula, atoi(v));
	} else if (!strcmp(k, "colorTone")) {
		atomic_store(&colorTone, atoi(v));
	} else {
		return false;
	}
	return true;
}

static void gbxReset(void) {
	atomic_store(&gbxColorized, 0);
	gbxBootCombo = true;
	gbxSgbRemember = false;
	atomic_store(&colorTarget, 0);
	atomic_store(&colorTone, 0);
	atomic_store(&colorFormula, 0);
	gbxSgbPath[0] = 0;
	memset(gbxSgbCount, 0, sizeof(gbxSgbCount));
	gbxSgbTick = 0;
	gbxGhostReset();
}

static void gbxSetSavePath(const char* savePath) {
	if (savePath && savePath[0]) snprintf(gbxSgbPath, sizeof(gbxSgbPath), "%s.sgbpal", savePath);
	else gbxSgbPath[0] = 0;
}

static void gbxUnload(void) {
	if (gbxSgbRemember && core && core->platform(core) == mPLATFORM_GB) gbxSgbSave();
	memset(gbxSgbCount, 0, sizeof(gbxSgbCount));
	gbxComboFrames = 0;
	atomic_store(&gbxSuppress, false);
}

#endif
