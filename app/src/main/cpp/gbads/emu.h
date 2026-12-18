/* emu.h の当方版（GBA DS 原本 emu.h と同じ API 面を、当方の mCore で提供する）。
 * 原本の Emu は mGBA コアとレンダラ内部を包むが、ここではアプリの mCore と、
 * 下画面用の 240x160 フレームバッファ（原本 emu_fb と同じ pitch 240）を保持する。
 * 画素形式は原本・当方とも R | G<<8 | B<<16（最上位バイトは使わない）。
 * 実装は companion.c の GBA DS shim 節にある。 */
#ifndef GBADS_SHIM_EMU_H
#define GBADS_SHIM_EMU_H

#include <stdbool.h>
#include <stddef.h>
#include <stdint.h>

#define GBA_W 240
#define GBA_H 160

/* 按键 (与原本 emu.h と同じ並び。K_L2/K_R2 は GBA には無く常に 0) */
enum {
	K_A = 1 << 0, K_B = 1 << 1, K_SELECT = 1 << 2, K_START = 1 << 3,
	K_RIGHT = 1 << 4, K_LEFT = 1 << 5, K_UP = 1 << 6, K_DOWN = 1 << 7,
	K_R = 1 << 8, K_L = 1 << 9,
	K_X = 1 << 10, K_Y = 1 << 11, K_L2 = 1 << 12, K_R2 = 1 << 13, K_L3 = 1 << 14, K_R3 = 1 << 15,
};

/* スプライト選択規則（原本 emu.h と同一定義・40 バイト） */
typedef struct SpriteRule {
	int x0, y0, x1, y1;
	int tileMin, tileMax;
	int prio; /* -1: any */
	unsigned palMask; /* the palettes it applies to (bit n: palette n); 0: any */
	unsigned tagged; /* only sprites (not rotated ones) with one of these attr1 bits set */
	unsigned shapes : 16; /* bit shape * 4 + size; 0: any */
	unsigned modes : 3; /* bit 0 normal, 1 semi-transparent, 2 sprite window; 0: any */
	unsigned plain : 1; /* only sprites that aren't rotated or scaled */
} SpriteRule;

struct mCore;

typedef struct Emu {
	struct mCore* core;
	uint32_t* fb; /* GBA_W x GBA_H、この Emu の現在の絵（emu_frame で更新） */
	char gameCode[8];
	uint32_t romCrc;
	long frames; /* この Emu が進めたフレーム数 */
	/* ---- 当方 shim の内部状態（原本の Emu には無い） ---- */
	uint32_t* refreshSrc; /* 非 NULL: emu_frame の後にこのバッファ（refreshStride 幅）から fb へ写す */
	int refreshStride;
	bool ownCore; /* emu_open で開いたコア（emu_close で閉じる） */
	unsigned layersMask;
	bool layersSet;
	SpriteRule hideRules[12];
	int nHideRules;
	bool hideKeepOnly; /* true: hideRules に合うものだけ描く (emu_keep_sprites) */
	bool hideSet;
	uint32_t* blindBuf; /* emu_frame_blind 用の捨て描画先 (GBA_W x GBA_H) */
	uint16_t oamSnap[512];
	uint16_t dispSnap;
	bool oamPatched;
} Emu;

/* ROM ファイルを新しいコアで開く（原本 emu_open と同じ形） */
bool emu_open(Emu* e, const char* romPath, const char* savePath, bool audio);
void emu_close(Emu* e);
void emu_frame(Emu* e, uint32_t keys);
void emu_frame_blind(Emu* e, uint32_t keys);
bool emu_cancelled(const Emu* e);
bool emu_sync_work(void);

static inline bool emu_fb_ready(const Emu* e) { return e && e->fb; }
static inline uint32_t* emu_fb(Emu* e) { return e->fb; }
static inline const uint32_t* emu_fb_rows(Emu* e, int* pitch) {
	*pitch = GBA_W;
	return e->fb;
}
void emu_fb_copy(Emu* e, uint32_t* dst);
bool emu_fb_same(Emu* e, const uint32_t* px);
static inline void emu_fb_put(Emu* e, int x, int y, uint32_t rgb) {
	if (x >= 0 && x < GBA_W && y >= 0 && y < GBA_H) e->fb[y * GBA_W + x] = rgb;
}
static inline void emu_fb_put_run(Emu* e, int x, int y, const uint32_t* px, int n) {
	if (y < 0 || y >= GBA_H) return;
	for (int i = 0; i < n; ++i) {
		int xx = x + i;
		if (xx >= 0 && xx < GBA_W) e->fb[y * GBA_W + xx] = px[i];
	}
}
static inline void emu_fb_set(Emu* e, const uint32_t* px) {
	memcpy(e->fb, px, GBA_W * GBA_H * sizeof(uint32_t));
}
static inline uint32_t emu_pixel(Emu* e, int x, int y) {
	return (x >= 0 && x < GBA_W && y >= 0 && y < GBA_H) ? e->fb[y * GBA_W + x] : 0;
}
static inline uint32_t emu_pixel_n(Emu* e, int i) {
	return e->fb[i];
}

size_t emu_state_size(Emu* e);
bool emu_state_save(Emu* e, void* buf);
bool emu_state_load(Emu* e, const void* buf);

uint8_t emu_read8(Emu* e, uint32_t addr);
uint16_t emu_read16(Emu* e, uint32_t addr);
uint32_t emu_read32(Emu* e, uint32_t addr);
void emu_write8(Emu* e, uint32_t addr, uint8_t v);
void emu_write16(Emu* e, uint32_t addr, uint16_t v);
void emu_write32(Emu* e, uint32_t addr, uint32_t v);
uint16_t emu_io16(Emu* e, uint32_t offset);
void emu_oam_read(Emu* e, uint16_t* out);
uint8_t* emu_memory(Emu* e, int region, size_t* size);

void emu_layers(Emu* e, unsigned mask);
void emu_hide_sprites(Emu* e, const SpriteRule* rules, int n);
void emu_keep_sprites(Emu* e, const SpriteRule* rules, int n);
/* mGBA では原本でも空（emu.h の GBADS_ARMGBA でない側と同じ） */
static inline void emu_mark_backdrop(Emu* e, bool on) {
	(void) e, (void) on;
}
/* ゲーム画面側の HUD 残し位置の通知。当方は上画面を描かないため何もしない */
static inline void emu_hud_place(const uint8_t* how, const uint16_t (*ab)[2]) {
	(void) how, (void) ab;
}

/* bgLive の静止画の部品指定（原本 emu.h の StillPick と同じ） */
typedef struct {
	unsigned layers;
	uint8_t w, h;
	const uint16_t* blk;
	uint8_t colourBank;
	const uint16_t* colours;
} StillPick;

#endif
